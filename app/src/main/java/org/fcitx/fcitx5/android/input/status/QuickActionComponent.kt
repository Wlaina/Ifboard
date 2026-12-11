/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.status

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.Action
import org.fcitx.fcitx5.android.core.SubtypeManager
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.input.clipboard.ClipboardWindow
import org.fcitx.fcitx5.android.input.dependency.context
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputView
import org.fcitx.fcitx5.android.input.editing.TextEditingWindow
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.picker.PickerWindow
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.DeviceUtil
import org.fcitx.fcitx5.android.utils.alpha
import org.fcitx.fcitx5.android.utils.styledColorCompat
import org.mechdancer.dependency.Dependent
import org.mechdancer.dependency.UniqueComponent
import org.mechdancer.dependency.manager.ManagedHandler
import org.mechdancer.dependency.manager.managedHandler
import org.mechdancer.dependency.manager.must
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 菜单栏按钮和磁贴共用的「功能」：生成条目（名称、图标、开关状态）并执行。
 * 菜单栏和磁贴放哪些、什么顺序由 [QuickActionLayout] 决定。
 */
class QuickActionComponent : UniqueComponent<QuickActionComponent>(), Dependent,
    ManagedHandler by managedHandler() {

    private val context: Context by manager.context()
    private val service by manager.inputMethodService()
    private val fcitx by manager.fcitx()
    private val inputView by manager.inputView()
    private val windowManager: InputWindowManager by manager.must()
    private val commonKeyActionListener: CommonKeyActionListener by manager.must()

    private val prefs = AppPrefs.getInstance()
    private val floatingKeyboard = prefs.keyboard.floatingKeyboard
    private val autoSpaceAfterPeriod = prefs.keyboard.autoSpaceAfterPeriod
    private val oneHandedMode = prefs.internal.oneHandedMode

    /** 状态变了（开关切换、同步结束）时通知菜单栏和磁贴刷新 */
    private val entriesListeners = mutableSetOf<() -> Unit>()

    fun addEntriesListener(l: () -> Unit) {
        entriesListeners.add(l)
    }

    fun removeEntriesListener(l: () -> Unit) {
        entriesListeners.remove(l)
    }

    fun notifyEntriesChanged() {
        entriesListeners.toList().forEach { it() }
    }

    private val syncing = AtomicBoolean(false)

    private fun entry(type: Type, label: String, icon: Int, active: Boolean = false) =
        StatusAreaEntry.Android(label, icon, type, active)

    /** 当前所有可用的 Ifboard 功能，按默认顺序 */
    fun androidEntries(): List<StatusAreaEntry.Android> = buildList {
        add(entry(Type.Translate, "翻译", R.drawable.ic_gb_g_translate, inputView.translatePanel.active))
        add(entry(Type.Undo, "撤销", R.drawable.ic_gb_undo))
        add(entry(Type.Clipboard, context.getString(R.string.clipboard), R.drawable.ic_gb_content_paste))
        add(entry(Type.Emoji, "表情", R.drawable.ic_gb_sentiment_satisfied))
        add(entry(Type.Settings, "设置", R.drawable.ic_gb_settings))
        add(
            entry(
                Type.SyncDict,
                if (syncing.get()) "正在同步…" else "同步词库",
                R.drawable.ic_baseline_sync_24,
                syncing.get()
            )
        )
        add(entry(Type.OneHanded, "单手模式", R.drawable.ic_gb_one_handed, oneHandedMode.getValue() != OneHanded.OFF))
        add(entry(Type.TextEditing, "文本编辑", R.drawable.ic_gb_text_select))
        add(
            entry(
                Type.FloatingKeyboard, context.getString(R.string.floating_keyboard),
                R.drawable.ic_gb_floating_keyboard, floatingKeyboard.getValue()
            )
        )
        add(
            entry(
                // 菜单里直接显示同步状态：已连电脑 / 网盘中转 / 待机 / 缺账号
                Type.ClipSync,
                if (ClipSync.isEnabled()) "同步·${ClipSync.shortState()}" else "剪贴板同步",
                R.drawable.ic_gb_content_paste,
                ClipSync.isEnabled()
            )
        )
        add(entry(Type.Transfer, "传输文件", R.drawable.ic_baseline_send_24))
        add(entry(Type.AutoSpace, "「. ,」后加空格", R.drawable.ic_baseline_space_bar_24, autoSpaceAfterPeriod.getValue()))
        add(entry(Type.ThemeList, context.getString(R.string.theme), R.drawable.ic_baseline_palette_24))
        add(entry(Type.InputMethod, context.getString(R.string.input_method_options), R.drawable.ic_baseline_language_24))
        add(entry(Type.Keyboard, context.getString(R.string.virtual_keyboard), R.drawable.ic_baseline_keyboard_24))
        add(entry(Type.ReloadConfig, context.getString(R.string.reload_config), R.drawable.ic_gb_refresh))
        passwordManagerLabel()?.let { add(entry(Type.PasswordManager, it, R.drawable.ic_gb_key)) }
    }

    /** Ifboard 功能 + Rime/Fcitx 状态动作，按 key 索引 */
    fun allEntries(actions: Array<Action>): LinkedHashMap<String, StatusAreaEntry> {
        val map = LinkedHashMap<String, StatusAreaEntry>()
        androidEntries().forEach { map[it.orderKey] = it }
        actions.forEach { a ->
            val e = StatusAreaEntry.fromAction(a)
            map[e.orderKey] = e
        }
        return map
    }

    fun cachedActions(): Array<Action> = runCatching { fcitx.runImmediately { statusAreaActionsCached } }
        .getOrDefault(emptyArray())

    // ---------------------------------------------------------------- 密码管理器

    private var passwordPackageCache: String? = null
    private var passwordLabelCache: String? = null
    private var passwordCheckedAt = 0L

    /** 系统设置的自动填充服务（例如 Bitwarden）。没有设置时不显示这个功能 */
    private fun passwordManagerPackage(): String? {
        val now = System.currentTimeMillis()
        if (now - passwordCheckedAt < 30_000L) return passwordPackageCache
        passwordCheckedAt = now
        val component = runCatching {
            Settings.Secure.getString(context.contentResolver, "autofill_service")
        }.getOrNull()
        val pkg = component?.substringBefore('/')?.takeIf { it.isNotBlank() && it != "null" }
        passwordPackageCache = pkg
        passwordLabelCache = pkg?.let {
            runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString()
            }.getOrNull()
        }
        return pkg
    }

    private fun passwordManagerLabel(): String? {
        passwordManagerPackage() ?: return null
        return passwordLabelCache?.let { "打开 $it" } ?: "密码管理器"
    }

    // ---------------------------------------------------------------- 执行

    fun perform(entry: StatusAreaEntry, anchor: View) {
        when (entry) {
            is StatusAreaEntry.Fcitx -> performFcitx(entry.action, anchor)
            is StatusAreaEntry.Android -> performAndroid(entry.type)
        }
    }

    private var popupMenu: PopupMenu? = null

    fun dismissMenus() {
        popupMenu?.dismiss()
        popupMenu = null
    }

    private fun activateAction(action: Action) {
        fcitx.launchOnReady { it.activateAction(action.id) }
    }

    private fun performFcitx(action: Action, anchor: View) {
        val actions = action.menu
        if (actions.isNullOrEmpty()) {
            activateAction(action)
            return
        }
        val popup = PopupMenu(context, anchor)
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
                    menu.add(groupId, 0, 0, dividerString).apply { isEnabled = false }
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
        dismissMenus()
        popupMenu = popup
        popup.show()
    }

    private fun toast(text: String, long: Boolean = false) {
        Toast.makeText(service, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    private fun performAndroid(type: Type) {
        when (type) {
            Type.Translate -> inputView.translatePanel.toggle()
            Type.Undo -> commonKeyActionListener.listener.onKeyAction(
                KeyAction.UndoAction, KeyActionListener.Source.Keyboard
            )
            Type.Clipboard -> windowManager.attachWindow(ClipboardWindow())
            Type.Emoji -> windowManager.attachWindow(PickerWindow.Key.Emoji)
            Type.Settings -> AppUtil.launchMain(context)
            Type.TextEditing -> windowManager.attachWindow(TextEditingWindow())
            Type.EditLayout -> windowManager.attachWindow(QuickActionEditWindow())
            Type.OneHanded -> {
                val cur = oneHandedMode.getValue()
                // 关 → 开（回到上次用的那一侧，默认右手）；开 → 关
                val next = if (cur == OneHanded.OFF) prefs.internal.oneHandedLastSide.getValue()
                    .takeIf { it == OneHanded.LEFT || it == OneHanded.RIGHT } ?: OneHanded.RIGHT
                else OneHanded.OFF
                if (next != OneHanded.OFF && floatingKeyboard.getValue()) floatingKeyboard.setValue(false)
                oneHandedMode.setValue(next)
                windowManager.attachWindow(KeyboardWindow)
            }
            Type.SyncDict -> syncDict()
            Type.InputMethod -> fcitx.runImmediately { inputMethodEntryCached }.let {
                AppUtil.launchMainToInputMethodConfig(context, it.uniqueName, it.displayName)
            }
            Type.ReloadConfig -> fcitx.launchOnReady { f ->
                f.reloadConfig()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    SubtypeManager.syncWith(f.enabledIme())
                }
                service.lifecycleScope.launch { toast(context.getString(R.string.done)) }
            }
            Type.Keyboard -> AppUtil.launchMainToKeyboard(context)
            Type.ThemeList -> AppUtil.launchMainToThemeList(context)
            Type.FloatingKeyboard -> {
                val on = !floatingKeyboard.getValue()
                if (on && oneHandedMode.getValue() != OneHanded.OFF) oneHandedMode.setValue(OneHanded.OFF)
                floatingKeyboard.setValue(on)
                windowManager.attachWindow(KeyboardWindow)
            }
            Type.ClipSync -> {
                val on = !ClipSync.isEnabled()
                // 开启时由 ClipSync 在连接完成后提示结果（已连接电脑 / 网盘中转 / 缺少账号），避免连弹两条
                ClipSync.setEnabled(on)
                notifyEntriesChanged()
                if (!on) toast("剪贴板同步已关闭")
            }
            Type.Transfer -> org.fcitx.fcitx5.android.ifboard.clipsync.TransferActivity.open(context)
            Type.AutoSpace -> {
                val on = !autoSpaceAfterPeriod.getValue()
                autoSpaceAfterPeriod.setValue(on)
                notifyEntriesChanged()
                toast(if (on) "已开启：输入「.」「,」后自动加空格" else "已关闭：输入「.」「,」后自动加空格")
            }
            Type.PasswordManager -> openPasswordManager()
        }
    }

    private fun syncDict() {
        if (!syncing.compareAndSet(false, true)) {
            toast("词库正在同步中…")
            return
        }
        notifyEntriesChanged()
        toast("正在同步词库…")
        val appCtx = context.applicationContext
        service.lifecycleScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { runCatching { IfboardSync.syncNow(appCtx) } }
                r.onSuccess {
                    androidx.preference.PreferenceManager.getDefaultSharedPreferences(appCtx).edit()
                        .putLong("ifb_webdav_last", System.currentTimeMillis()).apply()
                    val via = if (IfboardSync.usesCloud()) "经云中转" else "经 WebDAV"
                    toast("词库已同步（$via）：上传 ${it.uploaded} 个，合并 ${it.downloaded} 个（${it.devices.size} 台其他设备）", long = true)
                }.onFailure {
                    toast(it.message ?: "同步失败", long = true)
                }
            } finally {
                syncing.set(false)
                notifyEntriesChanged()
            }
        }
    }

    private fun openPasswordManager() {
        val pkg = passwordManagerPackage()
        val intent = pkg?.let { context.packageManager.getLaunchIntentForPackage(it) }
        if (intent == null) {
            toast("没有找到自动填充服务（系统设置 → 密码与自动填充）")
            return
        }
        runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { toast("无法打开 ${passwordLabelCache ?: pkg}") }
    }

    object OneHanded {
        const val OFF = "off"
        const val LEFT = "left"
        const val RIGHT = "right"
    }

}
