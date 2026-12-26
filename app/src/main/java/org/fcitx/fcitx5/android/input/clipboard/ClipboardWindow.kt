/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.recyclerview.widget.ConcatAdapter
import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.annotation.Keep
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.BaseTransientBottomBar.BaseCallback
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.snackbar.SnackbarContentLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.paging.CombinedLoadStates
import androidx.paging.LoadState
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ifboard.BackgroundStart
import org.fcitx.fcitx5.android.ifboard.Features
import org.fcitx.fcitx5.android.ifboard.SyncPlan
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ifboard.clipsync.CloudDrive
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.ui.setup.SyncSetupActivity
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.BooleanKey.ClipboardDbEmpty
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.BooleanKey.ClipboardListeningEnabled
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.State.AddMore
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.State.EnableListening
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.State.Normal
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.TransitionEvent.ClipboardDbUpdated
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.TransitionEvent.ClipboardListeningUpdated
import org.fcitx.fcitx5.android.input.InputView
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputView
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.input.KeyboardPopupMenu
import org.fcitx.fcitx5.android.input.keyboardMenuContext
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.EventStateMachine
import org.fcitx.fcitx5.android.utils.item
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import org.fcitx.fcitx5.android.utils.styledColorCompat
import splitties.views.dsl.core.withTheme

class ClipboardWindow : InputWindow.ExtendedInputWindow<ClipboardWindow>() {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val inputView: InputView by manager.inputView()
    private val windowManager: InputWindowManager by manager.must()
    private val quickActions: org.fcitx.fcitx5.android.input.status.QuickActionComponent by manager.must()
    private val theme by manager.theme()

    private val snackbarCtx by lazy {
        context.withTheme(R.style.InputViewSnackbarTheme)
    }
    private var snackbarInstance: Snackbar? = null

    private lateinit var stateMachine: EventStateMachine<ClipboardStateMachine.State, ClipboardStateMachine.TransitionEvent, ClipboardStateMachine.BooleanKey>

    private var ignoreSwitchChange = false
    private var manualSyncing = false
    private var manualSyncJob: Job? = null
    private var moreMenu: PopupMenu? = null

    private val defaultSp by lazy { PreferenceManager.getDefaultSharedPreferences(context) }


    @Keep
    private val syncPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in SYNC_WATCHED_KEYS) {
            refreshSyncBar()
        }
    }

    private fun syncListeningSwitch(checked: Boolean) {
        if (ui.listeningSwitch.isChecked == checked) return
        ignoreSwitchChange = true
        ui.listeningSwitch.isChecked = checked
        ui.listeningSwitch.jumpDrawablesToCurrentState()
        ignoreSwitchChange = false
    }

    private fun isPanelSyncBarEnabled(): Boolean =
        defaultSp.getBoolean(ClipboardSyncBarState.PREF_SHOW_PANEL_SYNC, true)

    private fun readSyncSnapshotNoDecrypt(): ClipboardSyncBarState.Snapshot {
        val sp = defaultSp
        val paired = !sp.getString(ClipboardSyncBarState.PREF_PAIR_V3, null).isNullOrEmpty()
        val method = ClipboardSyncBarState.inferMethodNoDecrypt(
            savedMethodKey = sp.getString(SyncPlan.PREF_METHOD, null),
            relayUrlFilled = !sp.getString(ClipSync.PREF_RELAY_URL, null).isNullOrBlank(),
            webdavUserFilled = !sp.getString("ifb_webdav_user", null).isNullOrBlank(),
            oneDriveLoggedIn = CloudDrive.isLoggedIn()
        )
        val onlinePeers = ClipSync.peers().filter { it.online }.map { it.name }
        return ClipboardSyncBarState.Snapshot(
            syncFeatureEnabled = Features.syncEnabled && Features.clipboardAvailable,
            panelSyncEnabled = isPanelSyncBarEnabled(),
            clipSyncEnabled = ClipSync.isEnabled(),
            paired = paired,
            connectedHubName = ClipSync.connectedHubName(),
            onlinePeerNames = onlinePeers,
            relayConnected = ClipSync.isRelayConnected(),
            pcTooOld = ClipSync.pcTooOld,
            configuredMethod = method,
            syncing = manualSyncing
        )
    }

    private fun refreshSyncBar() {
        ui.moreButton.visibility =
            if (Features.syncEnabled && Features.clipboardAvailable) View.VISIBLE else View.GONE
        ui.renderSyncChip(ClipboardSyncBarState.render(readSyncSnapshotNoDecrypt()))
    }

    private fun openSyncSetup() {
        val intent = SyncSetupActivity.intent(context).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        BackgroundStart.startFromIme(context, intent, ownPage = true)
    }

    private fun triggerManualSync() {
        if (manualSyncing) return
        val paired = !defaultSp.getString(ClipboardSyncBarState.PREF_PAIR_V3, null).isNullOrEmpty()
        if (!paired) {
            openSyncSetup()
            return
        }
        if (!ClipSync.isEnabled()) {
            ClipSync.setEnabled(true)
        }
        manualSyncing = true
        refreshSyncBar()
        manualSyncJob?.cancel()
        manualSyncJob = service.lifecycleScope.launch {
            val result = try {
                ClipSync.syncNow()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // 面板关了，不用再提示
            } catch (e: Exception) {
                e.message ?: "同步失败"
            } finally {
                manualSyncing = false
            }
            refreshSyncBar()
            Toast.makeText(context, result, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showMoreMenu() {
        if (!Features.syncEnabled) return
        moreMenu?.dismiss()
        moreMenu = KeyboardPopupMenu(context, ui.moreButton).apply {
            val showSync = isPanelSyncBarEnabled()
            if (!defaultSp.getString(ClipboardSyncBarState.PREF_PAIR_V3, null).isNullOrEmpty()) {
                val on = ClipSync.isEnabled()
                if (on) menu.add(0, 3, 0, "立即同步").setOnMenuItemClickListener {
                    triggerManualSync()
                    true
                }
                menu.add(0, 4, 1, if (on) "暂停剪贴板同步" else "继续剪贴板同步").setOnMenuItemClickListener {
                    ClipSync.setEnabled(!on)
                    refreshSyncBar()
                    true
                }
            }
            menu.add(0, 1, 2, "显示连接信息").apply {
                isCheckable = true
                isChecked = showSync
                setOnMenuItemClickListener {
                    defaultSp.edit()
                        .putBoolean(ClipboardSyncBarState.PREF_SHOW_PANEL_SYNC, !showSync)
                        .apply()
                    refreshSyncBar()
                    true
                }
            }
            menu.add(0, 2, 3, "同步设置向导").setOnMenuItemClickListener {
                openSyncSetup()
                true
            }
            setOnDismissListener {
                if (it === moreMenu) moreMenu = null
            }
            show()
        }
    }

    @Keep
    private val clipboardEnabledListener = ManagedPreference.OnChangeListener<Boolean> { _, it ->
        syncListeningSwitch(it)
        // 和设置页里的开关一样：剪贴板同步、菜单栏图标跟着开关走
        ClipSync.applyEnabled()
        quickActions.notifyEntriesChanged()
        refreshSyncBar()
        stateMachine.push(
            ClipboardListeningUpdated, ClipboardListeningEnabled to it
        )
    }

    private val prefs = AppPrefs.getInstance().clipboard

    private val clipboardEnabledPref = prefs.clipboardListening
    private val clipboardReturnAfterPaste by prefs.clipboardReturnAfterPaste
    private val clipboardMaskSensitive by prefs.clipboardMaskSensitive

    private val clipboardEntryRadius by ThemeManager.prefs.clipboardEntryRadius

    private val clipboardEntriesPager by lazy {
        Pager(PagingConfig(pageSize = 16)) { ClipboardManager.recentEntries() }
    }

    private val pinnedPager by lazy {
        Pager(PagingConfig(pageSize = 16)) { ClipboardManager.pinnedEntries() }
    }
    private var adapterSubmitJob: Job? = null

    // Separate left/right columns: text (最近 / 已固定) + screenshots (截图)
    private val recentHeader by lazy { SectionHeaderAdapter(theme, "最近") }
    private val pinnedHeader by lazy { SectionHeaderAdapter(theme, "已固定") }
    private val screenshotHeader by lazy {
        SectionHeaderAdapter(
            theme,
            title = "图片",
            actionText = context.getString(R.string.delete_all),
            actionIconRes = R.drawable.ic_baseline_delete_sweep_24,
            actionContentDescription = context.getString(R.string.clear_all_images),
            onActionClick = { dismissAllImagesWithUndo() }
        )
    }
    private val adapter: ClipboardAdapter by lazy { newEntryAdapter() }
    private val pinnedAdapter: ClipboardAdapter by lazy { newEntryAdapter() }
    private var pinnedSubmitJob: Job? = null

    override val extendBehindNavBar: Boolean = true

    override fun onBottomInsetChanged(bottomInset: Int) {
        ui.bottomInset = bottomInset
    }

    private fun updateSections() {
        val hasText = adapter.itemCount > 0 || pinnedAdapter.itemCount > 0
        recentHeader.visible = adapter.itemCount > 0
        pinnedHeader.visible = pinnedAdapter.itemCount > 0
        screenshotHeader.visible = imageAdapter.itemCount > 0
        ui.hasText = hasText
    }

    private var recentStates: CombinedLoadStates? = null
    private var pinnedStates: CombinedLoadStates? = null

    private fun refreshSectionsAndState() {
        updateSections()
        val hasText = adapter.itemCount > 0 || pinnedAdapter.itemCount > 0
        val recentLoaded = recentStates?.let {
            it.refresh !is LoadState.Loading && it.append.endOfPaginationReached
        } == true
        val pinnedLoaded = pinnedStates?.let {
            it.refresh !is LoadState.Loading && it.append.endOfPaginationReached
        } == true
        if (hasText) {
            stateMachine.push(ClipboardDbUpdated, ClipboardDbEmpty to false)
        } else if (recentLoaded && pinnedLoaded) {
            stateMachine.push(ClipboardDbUpdated, ClipboardDbEmpty to true)
        }
    }

    private val recentLoadStateListener: (CombinedLoadStates) -> Unit = {
        recentStates = it
        refreshSectionsAndState()
    }

    private val pinnedLoadStateListener: (CombinedLoadStates) -> Unit = {
        pinnedStates = it
        refreshSectionsAndState()
    }

    private fun newEntryAdapter(): ClipboardAdapter =
        object : ClipboardAdapter(
            theme,
            context.dp(clipboardEntryRadius.toFloat()),
            clipboardMaskSensitive
        ) {
            override fun onPin(id: Int) {
                service.lifecycleScope.launch { ClipboardManager.pin(id) }
            }

            override fun onUnpin(id: Int) {
                service.lifecycleScope.launch { ClipboardManager.unpin(id) }
            }

            override fun onCopy(entry: ClipboardEntry) {
                val ok = ClipboardManager.copyEntry(entry)
                Toast.makeText(context, if (ok) "已复制" else "复制失败", Toast.LENGTH_SHORT).show()
            }

            override fun onEdit(id: Int) {
                AppUtil.launchClipboardEdit(context, id)
            }

            override fun onShare(entry: ClipboardEntry) {
                val target = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, entry.text)
                }
                val chooser = Intent.createChooser(target, null).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                service.startActivity(chooser)
            }

            override fun onDelete(id: Int) {
                service.lifecycleScope.launch {
                    ClipboardManager.delete(id)
                    showUndoSnackbar(id)
                }
            }

            override fun onPaste(entry: ClipboardEntry) {
                service.commitText(entry.text)
                if (clipboardReturnAfterPaste) windowManager.attachWindow(KeyboardWindow)
            }
        }

    private val imageAdapter: ClipboardImageAdapter by lazy {
        ClipboardImageAdapter(
            theme,
            context.dp(clipboardEntryRadius.toFloat()),
            service.lifecycleScope,
            onClick = { image ->
                ClipboardImages.send(service, service.lifecycleScope, image) {
                    if (clipboardReturnAfterPaste) windowManager.attachWindow(KeyboardWindow)
                }
            },
            onCopy = { image ->
                ClipboardImages.copyToClipboard(context, service.lifecycleScope, image)
            },
            onDelete = { image -> dismissSingleImageWithUndo(image) }
        )
    }

    private var imageLoadJob: Job? = null

    /** 没有照片权限时，问一句要不要；选「不用了」就关掉截图，以后在设置里打开 */
    private val screenshotHint: ScreenshotHintAdapter by lazy {
        ScreenshotHintAdapter(
            theme,
            context.dp(clipboardEntryRadius.toFloat()),
            onAllow = { runCatching { org.fcitx.fcitx5.android.ui.main.PhotoPermissionActivity.launch(service) } },
            onDismiss = {
                Screenshots.setWanted(context, false)
                Toast.makeText(context, "想用时到「设置 › 剪贴板」里打开", Toast.LENGTH_SHORT).show()
                showImages(imageAdapter.items)
            }
        )
    }

    private fun showImages(images: List<ClipboardImage>) {
        screenshotHint.visible = Screenshots.needsPermission(context)
        ui.hintOnly = images.isEmpty() && screenshotHint.visible
        ui.hasImages = images.isNotEmpty() || screenshotHint.visible
    }

    private val ui by lazy {
        ClipboardUi(context, theme).apply {
            textRecyclerView.apply {
                adapter = ConcatAdapter(
                    recentHeader, this@ClipboardWindow.adapter, pinnedHeader, pinnedAdapter
                )
                // item animations + view transitions crash RecyclerView ("Scrapped or attached views")
                itemAnimator = null
            }
            imageRecyclerView.apply {
                adapter = ConcatAdapter(screenshotHeader, screenshotHint, imageAdapter)
                itemAnimator = null
            }
            syncColumnLayoutManagers()
            ItemTouchHelper(object : ItemTouchHelper.Callback() {
                override fun getMovementFlags(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder
                ): Int {
                    if (viewHolder.bindingAdapter !is ClipboardAdapter) return 0
                    return makeMovementFlags(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT)
                }

                override fun onMove(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder,
                    target: RecyclerView.ViewHolder
                ): Boolean {
                    return false
                }

                override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                    val entry = (viewHolder.bindingAdapter as? ClipboardAdapter)
                        ?.getEntryAt(viewHolder.bindingAdapterPosition) ?: return
                    service.lifecycleScope.launch {
                        ClipboardManager.delete(entry.id)
                        showUndoSnackbar(entry.id)
                    }
                }
            }).attachToRecyclerView(textRecyclerView)
            enableUi.enableButton.setOnClickListener {
                clipboardEnabledPref.setValue(true)
                syncListeningSwitch(true)
            }
            listeningSwitch.isChecked = clipboardEnabledPref.getValue()
            listeningSwitch.setOnCheckedChangeListener { _, checked ->
                if (!ignoreSwitchChange) clipboardEnabledPref.setValue(checked)
            }
            searchButton.setOnClickListener {
                inputView.openClipboardSearch()
            }
            deleteAllButton.setOnClickListener {
                service.lifecycleScope.launch {
                    val skipPinned = ClipboardManager.haveUnpinned() || imageAdapter.itemCount > 0
                    promptDeleteAll(skipPinned)
                }
            }
            moreButton.setOnClickListener {
                showMoreMenu()
            }
            syncChip.setOnClickListener {
                triggerManualSync()
            }
            syncChip.setOnLongClickListener {
                openSyncSetup()
                true
            }
        }
    }

    override fun onCreateView(): View = ui.root

    private var promptMenu: PopupMenu? = null

    private fun promptDeleteAll(skipPinned: Boolean) {
        promptMenu?.dismiss()
        val menuContext = context.keyboardMenuContext()
        promptMenu = KeyboardPopupMenu(context, ui.deleteAllButton).apply {
            menu.add(buildSpannedString {
                bold {
                    color(menuContext.styledColorCompat(android.R.attr.colorAccent)) {
                        append(context.getString(if (skipPinned) R.string.delete_all_except_pinned else R.string.delete_all_pinned_items))
                    }
                }
            }).isEnabled = false
            menu.add(android.R.string.cancel)
            menu.item(android.R.string.ok) {
                service.lifecycleScope.launch {
                    val ids = ClipboardManager.deleteAll(skipPinned)
                    if (skipPinned && imageAdapter.itemCount > 0) {
                        dismissAllImagesWithUndo(triggerSnackbar = false)
                    }
                    showUndoSnackbar(*ids)
                }
            }
            setOnDismissListener {
                if (it === promptMenu) promptMenu = null
            }
            show()
        }
    }

    private val pendingDeleteIds = arrayListOf<Int>()
    private var pendingImageDismissState: ClipboardImages.DismissState? = null
    private var pendingImagesBaseline: List<ClipboardImage> = emptyList()
    private val pendingDismissedImageUris = linkedSetOf<String>()

    private fun clearPendingImageDismiss() {
        pendingImageDismissState = null
        pendingImagesBaseline = emptyList()
        pendingDismissedImageUris.clear()
    }

    private fun applyDismissedImages(
        prevState: ClipboardImages.DismissState,
        baselineBeforeDelete: List<ClipboardImage>,
        removed: List<ClipboardImage>,
        remaining: List<ClipboardImage>
    ) {
        if (pendingImageDismissState == null) {
            pendingImageDismissState = prevState
            pendingImagesBaseline = baselineBeforeDelete
        }
        pendingDismissedImageUris.addAll(removed.map { it.uri.toString() })
        imageAdapter.submit(remaining)
        showImages(remaining)
        updateSections()
    }

    private fun dismissSingleImageWithUndo(image: ClipboardImage) {
        val baseline = imageAdapter.items
        val removed = baseline.filter { it.uri == image.uri }
        if (removed.isEmpty()) return
        val prevState = ClipboardImages.dismissOne(context, image)
        val remaining = baseline.filterNot { it.uri == image.uri }
        applyDismissedImages(prevState, baseline, removed, remaining)
        showUndoSnackbar()
    }

    private fun dismissAllImagesWithUndo(triggerSnackbar: Boolean = true) {
        val baseline = imageAdapter.items
        if (baseline.isEmpty()) return
        val prevState = ClipboardImages.dismissAll(context, baseline)
        applyDismissedImages(prevState, baseline, baseline, emptyList())
        if (triggerSnackbar) showUndoSnackbar()
    }

    private var snackbarSeq = 0

    @SuppressLint("RestrictedApi")
    private fun showUndoSnackbar(vararg id: Int) {
        id.forEach { pendingDeleteIds.add(it) }
        val total = pendingDeleteIds.size + pendingDismissedImageUris.size
        if (total == 0) return
        val seq = ++snackbarSeq
        val str = context.resources.getString(R.string.num_items_deleted, total)
        snackbarInstance = Snackbar.make(snackbarCtx, ui.root, str, Snackbar.LENGTH_LONG)
            .setBackgroundTint(theme.popupBackgroundColor)
            .setTextColor(theme.popupTextColor)
            .setActionTextColor(theme.genericActiveBackgroundColor)
            .setAction(R.string.undo) {
                service.lifecycleScope.launch {
                    if (pendingDeleteIds.isNotEmpty()) {
                        ClipboardManager.undoDelete(*pendingDeleteIds.toIntArray())
                        pendingDeleteIds.clear()
                    }
                    pendingImageDismissState?.let { prevState ->
                        ClipboardImages.restoreDismiss(context, prevState)
                        val restored = pendingImagesBaseline
                        clearPendingImageDismiss()
                        imageAdapter.submit(restored)
                        showImages(restored)
                        updateSections()
                    }
                }
            }
            .addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar, event: Int) {
                    if (snackbarInstance === transientBottomBar) {
                        snackbarInstance = null
                    }
                    // 忽略已被新一次删除触发的 Snackbar 替代的旧回调，避免覆盖新生成的待撤销状态
                    if (seq != snackbarSeq) return
                    when (event) {
                        BaseCallback.DISMISS_EVENT_SWIPE,
                        BaseCallback.DISMISS_EVENT_MANUAL,
                        BaseCallback.DISMISS_EVENT_TIMEOUT -> {
                            service.lifecycleScope.launch {
                                ClipboardManager.realDelete()
                                pendingDeleteIds.clear()
                                clearPendingImageDismiss()
                            }
                        }
                        BaseCallback.DISMISS_EVENT_ACTION,
                        BaseCallback.DISMISS_EVENT_CONSECUTIVE -> {
                            // user clicked "undo" or deleted more items which makes a new snackbar
                        }
                    }
                }
            }).apply {
                val hMargin = snackbarCtx.dp(24)
                val vMargin = snackbarCtx.dp(16)
                view.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    leftMargin = hMargin
                    rightMargin = hMargin
                    bottomMargin = vMargin + ui.bottomInset
                }
                ((view as FrameLayout).getChildAt(0) as SnackbarContentLayout).apply {
                    messageView.letterSpacing = 0f
                    actionView.letterSpacing = 0f
                }
                show()
            }
    }

    override fun onAttached() {
        clearPendingImageDismiss()
        ClipboardManager.pruneExpired()
        org.fcitx.fcitx5.android.ifboard.clipsync.PinSync.check(20_000L) // 打开面板就想看到别处刚固定的
        val isEmpty = ClipboardManager.itemCount == 0
        val isListening = clipboardEnabledPref.getValue()
        val initialState = when {
            !isListening -> EnableListening
            isEmpty -> AddMore
            else -> Normal
        }
        stateMachine = ClipboardStateMachine.new(initialState, isEmpty, isListening) {
            ui.switchUiByState(it)
        }
        // manually switch to initial ui & sync switch state
        syncListeningSwitch(isListening)
        ui.switchUiByState(initialState)
        ClipboardManager.syncFromSystemClipboard()
        pinnedAdapter.addLoadStateListener(pinnedLoadStateListener)
        pinnedSubmitJob = service.lifecycleScope.launch {
            pinnedPager.flow.collectLatest { pinnedAdapter.submitData(it) }
        }
        adapter.addLoadStateListener(recentLoadStateListener)
        adapterSubmitJob = service.lifecycleScope.launch {
            clipboardEntriesPager.flow.collectLatest {
                adapter.submitData(it)
            }
        }
        clipboardEnabledPref.registerOnChangeListener(clipboardEnabledListener)
        defaultSp.registerOnSharedPreferenceChangeListener(syncPrefListener)
        ClipSync.onPanelChanged = { refreshSyncBar() }
        refreshSyncBar()
        Screenshots.onChanged = { service.lifecycleScope.launch { loadImages() } }
        ClipboardImages.addOnScreenshotListener(screenshotListener)
        loadImages()
    }

    /** 面板开着时截的图也马上出现 */
    private val screenshotListener = ClipboardImages.OnScreenshotListener {
        service.lifecycleScope.launch { loadImages() }
    }

    private fun loadImages() {
        imageLoadJob?.cancel()
        imageLoadJob = service.lifecycleScope.launch {
            val images = withContext(Dispatchers.IO) { ClipboardImages.load(context) }
            imageAdapter.submit(images)
            showImages(images)
            updateSections()
        }
    }

    override fun onDetached() {
        Screenshots.onChanged = null
        ClipboardImages.removeOnScreenshotListener(screenshotListener)
        imageLoadJob?.cancel()
        manualSyncJob?.cancel()
        manualSyncing = false
        clipboardEnabledPref.unregisterOnChangeListener(clipboardEnabledListener)
        defaultSp.unregisterOnSharedPreferenceChangeListener(syncPrefListener)
        ClipSync.onPanelChanged = null
        adapter.removeLoadStateListener(recentLoadStateListener)
        pinnedAdapter.removeLoadStateListener(pinnedLoadStateListener)
        recentStates = null
        pinnedStates = null
        adapter.onDetached()
        pinnedAdapter.onDetached()
        imageAdapter.onDetached()
        pinnedSubmitJob?.cancel()
        adapterSubmitJob?.cancel()
        promptMenu?.dismiss()
        moreMenu?.dismiss()
        snackbarInstance?.dismiss()
    }

    companion object {
        private val SYNC_WATCHED_KEYS = setOf(
            Features.PREF_SYNC,
            ClipboardSyncBarState.PREF_SHOW_PANEL_SYNC,
            ClipboardSyncBarState.PREF_PAIR_V3,
            SyncPlan.PREF_METHOD,
            ClipSync.PREF_RELAY_URL,
            "ifb_clip_sync",
            "ifb_webdav_user",
            "ifb_od_refresh"
        )
    }

    override val title: String by lazy {
        context.getString(R.string.clipboard)
    }

    override fun onCreateBarExtension(): View = ui.extension

    override fun onCreateTitleBadge(): View = ui.syncChip
}