/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「剪贴板」分类页 —— 本机剪贴板历史与短信验证码。跨设备同步在「同步与传输」
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import org.fcitx.fcitx5.android.input.clipboard.Screenshots
import org.fcitx.fcitx5.android.ui.main.PhotoPermissionActivity
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.utils.toast
import android.Manifest
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.BackgroundStart
import org.fcitx.fcitx5.android.ifboard.Features
import org.fcitx.fcitx5.android.ifboard.SmsCodeHelper
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSyncTile
import org.fcitx.fcitx5.android.ifboard.clipsync.PinSync
import org.fcitx.fcitx5.android.input.clipboard.ClipboardSyncBarState
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.setup.SyncSetupActivity
import org.fcitx.fcitx5.android.utils.lazyRoute

class CategoryClipboardFragment : CategoryPreferenceFragment(AppPrefs.getInstance().clipboard) {

    private val args by lazyRoute<SettingsRoute.CategoryClipboard>()

    private var smsOtpPref: SwitchPreferenceCompat? = null
    private var smsXiaomiPref: androidx.preference.Preference? = null
    private var historySection: PreferenceCategory? = null
    private var syncSection: PreferenceCategory? = null
    private var syncPref: SwitchPreferenceCompat? = null
    private val syncExtras = ArrayList<androidx.preference.Preference>()
    private var panelSyncPref: SwitchPreferenceCompat? = null
    private var shotsPref: SwitchPreferenceCompat? = null
    private var syncShotsPref: SwitchPreferenceCompat? = null
    private var masterPref: SwitchPreferenceCompat? = null

    private val smsPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val ctx = context
            if (ctx != null && !SmsCodeHelper.hasSmsPermission(ctx)) {
                // 没有权限就用不了，开关不能停在打开；系统不再弹窗询问时带去权限页
                SmsCodeHelper.setEnabled(ctx, false)
                if (!shouldShowRequestPermissionRationale(Manifest.permission.RECEIVE_SMS)) AlertDialog.Builder(ctx)
                    .setTitle("需要短信权限")
                    .setMessage("没有「短信」权限就读不到验证码。在应用的权限页里打开它，再回来打开这个开关。")
                    .setPositiveButton("去设置") { _, _ ->
                        runCatching {
                            startActivity(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    android.net.Uri.fromParts("package", ctx.packageName, null)
                                )
                            )
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()
                    .showWarm()
            }
            refreshSmsSummary()
        }

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context

        screen.addSection("剪贴板") {
            masterPref = SwitchPreferenceCompat(ctx).apply {
                key = AppPrefs.getInstance().clipboard.clipboardListening.key
                title = "剪贴板"
                summary = "关闭后停止记录并隐藏相关入口"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                isPersistent = false
                isChecked = Features.clipboardAvailable
                setOnPreferenceChangeListener { _, on ->
                    AppPrefs.getInstance().clipboard.clipboardListening.setValue(on as Boolean)
                    ClipSync.applyEnabled()
                    render()
                    true
                }
            }.also { addPreference(it) }
        }

        syncSection = screen.addSection("和其他设备同步") {
            // 和「同步与传输」里的「剪贴板」是同一个开关
            syncPref = SwitchPreferenceCompat(ctx).apply {
                key = "ifb_clip_sync_here"
                title = "剪贴板同步"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                isPersistent = false
                setOnPreferenceChangeListener { _, on ->
                    if (on == true && !ClipSync.isPaired()) {
                        // 还没连过别的设备，光打开开关没有用，带去向导
                        startActivity(SyncSetupActivity.intent(ctx))
                        false
                    } else {
                        if (on == true && !Features.syncEnabled) Features.setSyncEnabled(true)
                        ClipSync.setEnabled(on == true)
                        render()
                        view?.postDelayed({ if (isAdded) render() }, 1200L)
                        true
                    }
                }
            }.also { addPreference(it) }
            fun switch(prefKey: String, name: String, note: String, default: Boolean = true) = SwitchPreferenceCompat(ctx).apply {
                key = prefKey
                title = name
                summary = note
                setDefaultValue(default)
                isIconSpaceReserved = false
                isSingleLineTitle = false
            }.also { addPreference(it); syncExtras += it }
            syncShotsPref = switch(ClipSync.PREF_SHOTS, "同步截图", SYNC_SHOTS_NOTE)
            if (ClipSync.canSaveImages) switch(
                ClipSync.PREF_SAVE_IMAGES, "接收的图片保存至相册",
                "保存至「下载/Ifboard」。关闭后仍可粘贴和发送。", default = false
            )
            switch(PinSync.PREF_ON, "同步固定内容", "固定、取消固定和删除都会同步，只限文字").setOnPreferenceChangeListener { _, on ->
                if (on == true) view?.post { PinSync.check() } // 等开关存好再查
                true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) addKeyedPreference(
                key = "ifb_clip_tiles",
                titleRes = R.string.ifb_tile_settings,
                summary = "在控制中心手动同步"
            ) { addTile() }.also { syncExtras += it }
        }

        historySection = screen.addSection("历史记录") {
            shotsPref = SwitchPreferenceCompat(ctx).apply {
                key = "ifb_clip_screenshots_here"
                title = "将截图加入剪贴板"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                isPersistent = false
                setOnPreferenceChangeListener { _, on ->
                    Screenshots.setWanted(ctx, on == true)
                    val ask = on == true && Screenshots.needsPermission(ctx)
                    // 权限还没给，开关先不拨过去；给了以后回到这一页会自己变成打开
                    if (ask) PhotoPermissionActivity.ask(requireActivity())
                    view?.post { if (isAdded) render() }
                    !ask
                }
            }.also { addPreference(it) }
            val clip = AppPrefs.getInstance().clipboard
            addManaged(clip, *clip.managedPreferencesUi.map { it.key }
                .filter { it != clip.clipboardListening.key }.toTypedArray())
            panelSyncPref = SwitchPreferenceCompat(ctx).apply {
                key = ClipboardSyncBarState.PREF_SHOW_PANEL_SYNC
                title = "在剪贴板中显示连接状态"
                summary = "点击设备名称立即同步"
                setDefaultValue(true)
                isIconSpaceReserved = false
                isSingleLineTitle = false
            }.also { addPreference(it) }
            addKeyedPreference(
                key = "ifb_sync_clear_clipboard",
                titleRes = R.string.clear_clb_db,
                summary = "永久删除本机全部历史记录"
            ) {
                AlertDialog.Builder(ctx)
                    .setTitle(R.string.clear_clb_db)
                    .setMessage(
                        getString(R.string.clear_clp_db_confirm) +
                            if (PinSync.on) "\n\n固定的内容会一起从其他设备删掉。" else ""
                    )
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) { ClipboardManager.nukeTable() }
                            this@CategoryClipboardFragment.context?.toast(R.string.done)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()
                    .showWarm(destructive = true)
            }
        }

        screen.addSection("短信验证码") {
            smsOtpPref = SwitchPreferenceCompat(ctx).apply {
                key = "ifb_sms_otp_ctrl"
                title = "自动复制短信验证码"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                isPersistent = false
                isChecked = SmsCodeHelper.isEnabled(ctx)
                setOnPreferenceChangeListener { _, newValue ->
                    val on = newValue == true
                    SmsCodeHelper.setEnabled(ctx, on)
                    if (on && !SmsCodeHelper.hasSmsPermission(ctx)) {
                        smsPermissionLauncher.launch(
                            arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                        )
                    }
                    refreshSmsSummary()
                    true
                }
            }.also { addPreference(it) }
            smsXiaomiPref = addKeyedPreference(
                key = "ifb_sms_otp_xiaomi",
                title = "去打开「通知类短信」权限",
                summary = "小米设备需授予「通知类短信」权限。" +
                    "位置：权限管理 → 其他权限 → 设置相关 → 通知类短信"
            ) {
                BackgroundStart.openPermissionPage(requireActivity())
            }
        }

        refreshSmsSummary()
        render()
    }

    /** 总开关关着时只留开关本身；短信验证码不靠剪贴板历史，一直在 */
    private fun render() {
        val on = Features.clipboardAvailable
        masterPref?.isChecked = on // 键盘的剪贴板面板里也能改
        historySection?.isVisible = on
        panelSyncPref?.isVisible = on && Features.syncEnabled
        syncSection?.isVisible = on
        val syncing = Features.clipSyncAvailable && ClipSync.isEnabled()
        syncPref?.isChecked = syncing
        syncPref?.summary = when {
            !ClipSync.isPaired() -> "暂无设备，开启后进入同步向导"
            syncing -> "状态：${ClipSync.displayStatus}"
            !Features.syncEnabled -> "将同时启用「同步与传输」"
            else -> "复制的文字和图片与其他设备互通"
        }
        syncExtras.forEach { it.isVisible = syncing }
        val ctx = context ?: return
        val access = Screenshots.access(ctx)
        shotsPref?.isChecked = Screenshots.wanted(ctx) && access == Screenshots.Access.Full
        shotsPref?.summary = when (access) {
            Screenshots.Access.Full -> "截图后可从剪贴板或菜单栏发送"
            Screenshots.Access.Partial -> "现在只允许了选中的几张，看不到新截图。打开时请选允许全部照片"
            Screenshots.Access.None -> "需授予照片读取权限${Screenshots.pickAll}"
        }
        val readable = access == Screenshots.Access.Full
        syncShotsPref?.isEnabled = readable
        syncShotsPref?.summary = if (readable) SYNC_SHOTS_NOTE else "未授予照片权限。请先启用「将截图加入剪贴板」。"
    }

    private companion object {
        const val SYNC_SHOTS_NOTE = "加入其他设备的历史记录，保留当前剪贴板内容"
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.N)
    private fun addTile() {
        val ctx = context ?: return
        val byHand = "下拉控制中心，点编辑，把「${getString(R.string.ifb_tile_sync)}」拖进去"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            AlertDialog.Builder(ctx).setTitle(R.string.ifb_tile_settings).setMessage("$byHand。")
                .setPositiveButton(android.R.string.ok, null).create().showWarm()
            return
        }
        runCatching {
            ctx.getSystemService(android.app.StatusBarManager::class.java).requestAddTileService(
                android.content.ComponentName(ctx, ClipSyncTile::class.java), getString(R.string.ifb_tile_sync),
                android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_baseline_sync_24), ctx.mainExecutor
            ) { code ->
                when (code) {
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> ctx.toast("已经在控制中心里了")
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> ctx.toast("已加到控制中心")
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> {}
                    else -> ctx.toast(byHand)
                }
            }
        }.onFailure { ctx.toast(byHand) }
    }

    override fun onResume() {
        super.onResume()
        render()
        refreshSmsSummary()
    }

    private fun refreshSmsSummary() {
        val ctx = context ?: return
        val enabled = SmsCodeHelper.isEnabled(ctx)
        val granted = SmsCodeHelper.hasSmsPermission(ctx)
        val xiaomiBlocked = enabled && granted && SmsCodeHelper.isNotificationSmsBlocked(ctx)
        smsXiaomiPref?.isVisible = xiaomiBlocked
        smsOtpPref?.isChecked = enabled
        smsOtpPref?.summary = when {
            !enabled -> "已关闭；开启后可自动提取短信验证码并显示在工具栏"
            xiaomiBlocked -> "请授予小米「通知类短信」权限"
            granted -> "已就绪 · 收到验证码短信将自动复制并在工具栏一键粘贴"
            else -> "已开启，等待授予「读取/接收短信」权限（重新开关一次或前往系统权限页授权）"
        }
    }
}
