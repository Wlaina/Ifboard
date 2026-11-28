/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.status

import android.content.Context
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.Action
import org.fcitx.fcitx5.android.core.SubtypeManager
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.editorinfo.EditorInfoWindow
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.AutoSpace
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.ClipSync as ClipSyncType
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.FloatingKeyboard
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.InputMethod
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.Keyboard
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.ReloadConfig
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.ThemeList
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.DeviceUtil
import org.fcitx.fcitx5.android.utils.alpha
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import org.fcitx.fcitx5.android.utils.styledColorCompat
import splitties.views.backgroundColor
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.recyclerview.recyclerView
import splitties.views.recyclerview.gridLayoutManager

class StatusAreaWindow : InputWindow.ExtendedInputWindow<StatusAreaWindow>(),
    InputBroadcastReceiver {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val fcitx: FcitxConnection by manager.fcitx()
    private val theme by manager.theme()
    private val windowManager: InputWindowManager by manager.must()

    private val editorInfoInspector by AppPrefs.getInstance().internal.editorInfoInspector
    private val floatingKeyboard = AppPrefs.getInstance().keyboard.floatingKeyboard
    private val autoSpaceAfterPeriod = AppPrefs.getInstance().keyboard.autoSpaceAfterPeriod

    private val orderPrefs by lazy {
        context.getSharedPreferences("ifboard_status_area", Context.MODE_PRIVATE)
    }

    private var lastActions: Array<Action> = arrayOf()

    private fun buildStaticEntries(): Array<StatusAreaEntry> = arrayOf(
        StatusAreaEntry.Android(
            context.getString(R.string.floating_keyboard),
            R.drawable.ic_gb_floating_keyboard,
            FloatingKeyboard,
            active = floatingKeyboard.getValue()
        ),
        StatusAreaEntry.Android(
            context.getString(R.string.theme),
            R.drawable.ic_baseline_palette_24,
            ThemeList
        ),
        StatusAreaEntry.Android(
            context.getString(R.string.input_method_options),
            R.drawable.ic_baseline_language_24,
            InputMethod
        ),
        StatusAreaEntry.Android(
            context.getString(R.string.reload_config),
            R.drawable.ic_baseline_sync_24,
            ReloadConfig
        ),
        StatusAreaEntry.Android(
            "「. ,」后加空格",
            R.drawable.ic_baseline_space_bar_24,
            AutoSpace,
            active = autoSpaceAfterPeriod.getValue()
        ),
        StatusAreaEntry.Android(
            // 菜单里直接显示同步状态：已连电脑 / 网盘中转 / 待机 / 缺账号
            if (ClipSync.isEnabled()) "同步·${ClipSync.shortState()}" else "剪贴板同步",
            R.drawable.ic_gb_content_paste,
            ClipSyncType,
            active = ClipSync.isEnabled()
        ),
        StatusAreaEntry.Android(
            "传输文件",
            R.drawable.ic_baseline_send_24,
            StatusAreaEntry.Android.Type.Transfer
        ),
        StatusAreaEntry.Android(
            context.getString(R.string.virtual_keyboard),
            R.drawable.ic_baseline_keyboard_24,
            Keyboard
        )
    )

    private fun activateAction(action: Action) {
        fcitx.launchOnReady {
            it.activateAction(action.id)
        }
    }

    var popupMenu: PopupMenu? = null

    private val adapter: StatusAreaAdapter by lazy {
        object : StatusAreaAdapter() {
            override fun onItemClick(view: View, entry: StatusAreaEntry) {
                when (entry) {
                    is StatusAreaEntry.Fcitx -> {
                        val actions = entry.action.menu
                        if (actions.isNullOrEmpty()) {
                            activateAction(entry.action)
                            return
                        }
                        val popup = PopupMenu(context, view)
                        val menu = popup.menu
                        val hasDivider =
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !DeviceUtil.isHMOS && !DeviceUtil.isHonorMagicOS) {
                                menu.setGroupDividerEnabled(true)
                                true
                            } else {
                                false
                            }
                        var groupId = 0 // Menu.NONE; ungrouped
                        actions.forEach {
                            if (it.isSeparator) {
                                if (hasDivider) {
                                    groupId++
                                } else {
                                    val dividerString = buildSpannedString {
                                        color(context.styledColorCompat(android.R.attr.colorForeground).alpha(0.4f)) {
                                            append("──────────")
                                        }
                                    }
                                    menu.add(groupId, 0, 0, dividerString).apply {
                                        isEnabled = false
                                    }
                                }
                            } else {
                                menu.add(groupId, 0, 0, it.shortText).apply {
                                    setOnMenuItemClickListener { _ ->
                                        activateAction(it)
                                        true
                                    }
                                }
                            }
                        }
                        popupMenu?.dismiss()
                        popupMenu = popup
                        popup.show()
                    }
                    is StatusAreaEntry.Android -> when (entry.type) {
                        InputMethod -> fcitx.runImmediately { inputMethodEntryCached }.let {
                            AppUtil.launchMainToInputMethodConfig(
                                context, it.uniqueName, it.displayName
                            )
                        }
                        ReloadConfig -> fcitx.launchOnReady { f ->
                            f.reloadConfig()
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                SubtypeManager.syncWith(f.enabledIme())
                            }
                            service.lifecycleScope.launch {
                                Toast.makeText(service, R.string.done, Toast.LENGTH_SHORT).show()
                            }
                        }
                        Keyboard -> AppUtil.launchMainToKeyboard(context)
                        ThemeList -> AppUtil.launchMainToThemeList(context)
                        FloatingKeyboard -> {
                            floatingKeyboard.setValue(!floatingKeyboard.getValue())
                            windowManager.attachWindow(KeyboardWindow)
                        }
                        ClipSyncType -> {
                            val on = !ClipSync.isEnabled()
                            // 开启时由 ClipSync 在连接完成后提示结果（已连接电脑 / 网盘中转 / 缺少账号），避免连弹两条
                            ClipSync.setEnabled(on)
                            onStatusAreaUpdate(lastActions)
                            if (!on) Toast.makeText(service, "剪贴板同步已关闭", Toast.LENGTH_SHORT).show()
                        }
                        StatusAreaEntry.Android.Type.Transfer ->
                            org.fcitx.fcitx5.android.ifboard.clipsync.TransferActivity.open(context)
                        AutoSpace -> {
                            val on = !autoSpaceAfterPeriod.getValue()
                            autoSpaceAfterPeriod.setValue(on)
                            onStatusAreaUpdate(lastActions)
                            Toast.makeText(
                                service,
                                if (on) "已开启：输入「.」「,」后自动加空格" else "已关闭：输入「.」「,」后自动加空格",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }

            override val theme = this@StatusAreaWindow.theme
        }
    }

    private val keyBorder by ThemeManager.prefs.keyBorder

    private var bottomInset = 0

    override val extendBehindNavBar = true

    override fun onBottomInsetChanged(bottomInset: Int) {
        if (this.bottomInset == bottomInset) return
        this.bottomInset = bottomInset
        view.setPadding(context.dp(11), context.dp(10), context.dp(11), context.dp(10) + bottomInset)
    }

    val view by lazy {
        context.recyclerView {
            if (!keyBorder) {
                backgroundColor = theme.barColor
            }
            // Gboard style: two columns of pill tiles
            layoutManager = gridLayoutManager(2)
            adapter = this@StatusAreaWindow.adapter
            setPadding(dp(11), dp(10), dp(11), dp(10) + bottomInset)
            clipToPadding = false
            dragHelper.attachToRecyclerView(this)
        }
    }

    // 长按任意格子拖动即可自由排序，松手后记住顺序
    private val dragHelper by lazy {
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                adapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    popupMenu?.dismiss()
                    viewHolder?.itemView?.apply {
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        animate().scaleX(1.06f).scaleY(1.06f).setDuration(120).start()
                    }
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                saveOrder()
            }
        })
    }

    private fun saveOrder() {
        orderPrefs.edit()
            .putString(OrderKey, adapter.entries.joinToString(",") { it.orderKey })
            .apply()
    }

    private fun applyOrder(entries: Array<StatusAreaEntry>): Array<StatusAreaEntry> {
        val saved = orderPrefs.getString(OrderKey, null)?.split(',') ?: return entries
        val rank = saved.withIndex().associate { it.value to it.index }
        // 新出现的条目（例如新增功能）排在已保存顺序之后，保持原有相对位置
        return entries.withIndex()
            .sortedWith(compareBy({ rank[it.value.orderKey] ?: Int.MAX_VALUE }, { it.index }))
            .map { it.value }
            .toTypedArray()
    }

    override fun onStatusAreaUpdate(actions: Array<Action>) {
        lastActions = actions
        adapter.entries = applyOrder(
            arrayOf(
                *buildStaticEntries(),
                *Array(actions.size) { StatusAreaEntry.fromAction(actions[it]) }
            )
        )
    }

    override fun onCreateView() = view

    // Gboard style: keep the toolbar, the grid button turns into a close button
    override val showTitle = false

    private val editorInfoButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_info_24, theme).apply {
            contentDescription = context.getString(R.string.editor_info_inspector)
            setOnClickListener { windowManager.attachWindow(EditorInfoWindow()) }
        }
    }

    private val settingsButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_settings_24, theme).apply {
            contentDescription = context.getString(R.string.open_input_method_settings)
            setOnClickListener { AppUtil.launchMain(context) }
        }
    }

    private val barExtension by lazy {
        context.horizontalLayout {
            if (editorInfoInspector) {
                add(editorInfoButton, lParams(dp(40), dp(40)))
            }
            add(settingsButton, lParams(dp(40), dp(40)))
        }
    }

    override fun onCreateBarExtension() = barExtension

    override fun onAttached() {
        fcitx.launchOnReady {
            val data = it.statusArea()
            service.lifecycleScope.launch {
                onStatusAreaUpdate(data)
            }
        }
    }

    companion object {
        private const val OrderKey = "order"
    }

    override fun onDetached() {
        popupMenu?.dismiss()
        popupMenu = null
    }
}
