/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.status

import android.content.Context
import android.content.Intent
import android.os.Build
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
import org.fcitx.fcitx5.android.input.handwriting.HandwritingWindow
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.picker.PickerWindow
import org.fcitx.fcitx5.android.ifboard.ZhuyinScript
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.input.HostAppearance
import org.fcitx.fcitx5.android.input.KeyboardPopupMenu
import org.fcitx.fcitx5.android.input.keyboardMenuContext
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.toast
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

    /** 当前所有可用的 Ifboard 功能，按默认顺序 */
    private fun androidEntries() =
        QuickActionCatalog.androidEntries(context, inputView.translatePanel.active, syncing.get())

    /** Ifboard 功能 + Rime/Fcitx 状态动作，按 key 索引 */
    fun allEntries(actions: Array<Action>): LinkedHashMap<String, StatusAreaEntry> {
        val map = LinkedHashMap<String, StatusAreaEntry>()
        androidEntries().forEach { map[it.orderKey] = it }
        actions.forEach { a ->
            val e = StatusAreaEntry.fromAction(a)
            map[e.orderKey] = e
        }
        QuickActionLayout.remember(actions.map(QuickActionCatalog::knownOf))
        return map
    }

    fun cachedActions(): Array<Action> = runCatching { fcitx.runImmediately { statusAreaActionsCached } }
        .getOrDefault(emptyArray())

    // ---------------------------------------------------------------- 执行

    fun perform(entry: StatusAreaEntry, anchor: View) {
        when (entry) {
            is StatusAreaEntry.Fcitx -> performFcitx(entry.action, anchor)
            is StatusAreaEntry.Android -> performAndroid(entry.type, anchor)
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
        val actions = if (action.name == org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.RIME_IM_ACTION) {
            val raw = action.menu
            if (raw.isNullOrEmpty()) null else org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.filterRimeImMenu(
                raw,
                org.fcitx.fcitx5.android.ifboard.WordLearner.rimeDir(context),
                org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.defaultSharedRimeDir()
            ).toTypedArray()
        } else {
            action.menu
        }
        if (actions.isNullOrEmpty()) {
            activateAction(action)
            return
        }
        RimeSwitch.nextScript(action.shortText, actions.map { it.name to it.shortText }, ZhuyinScript.form(context).option)?.let {
            activateAction(actions[it])
            return
        }
        val menuContext = context.keyboardMenuContext()
        val popup = KeyboardPopupMenu(context, anchor)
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
                        color(menuContext.styledColorCompat(android.R.attr.colorForeground).alpha(0.4f)) {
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

    private fun performAndroid(type: Type, anchor: View) {
        when (type) {
            Type.Translate -> {
                inputView.translatePanel.toggle()
                // 从磁贴里打开时盖着字母键盘，不收起来没法打字
                windowManager.attachWindow(KeyboardWindow)
            }
            Type.Undo -> commonKeyActionListener.listener.onKeyAction(
                KeyAction.UndoAction, KeyActionListener.Source.Keyboard
            )
            Type.Clipboard -> windowManager.attachWindow(ClipboardWindow())
            Type.Emoji -> windowManager.attachWindow(PickerWindow.Key.Emoji)
            Type.Settings -> AppUtil.launchMain(context)
            Type.TextEditing -> windowManager.attachWindow(TextEditingWindow())
            Type.Handwriting -> windowManager.attachWindow(HandwritingWindow())
            Type.Symbols -> windowManager.attachWindow(org.fcitx.fcitx5.android.input.picker.PickerWindow.Key.Symbol)
            Type.Phrases -> windowManager.attachWindow(org.fcitx.fcitx5.android.input.phrase.PhraseWindow())
            Type.Voice -> {
                // 说话时要能看到、能用字母键盘
                windowManager.attachWindow(KeyboardWindow)
                if (!inputView.startVoiceInput()) toast("密码框不支持语音输入")
            }
            Type.HideKeyboard -> service.requestHideSelf(0)
            Type.EditLayout -> windowManager.attachWindow(QuickActionEditWindow())
            Type.OneHanded -> {
                OneHanded.toggle(context)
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
            Type.AppColor -> chooseAppColor(anchor)
            Type.AppSquare -> {
                val square = HostAppearance.toggleSquare()
                notifyEntriesChanged()
                toast(if (square) "在这个应用里，键盘顶部用直角了" else "在这个应用里，键盘顶部变回圆角了")
            }
            Type.Resize -> {
                windowManager.attachWindow(KeyboardWindow)
                inputView.startResize()
            }
            Type.ThemeList -> AppUtil.launchMainToThemeList(context)
            Type.FloatingKeyboard -> {
                val on = !prefs.keyboard.floatingNow
                if (on && oneHandedMode.getValue() != OneHanded.OFF) oneHandedMode.setValue(OneHanded.OFF)
                prefs.keyboard.setFloating(on)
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
            Type.Private -> {
                inputView.togglePrivate()
                notifyEntriesChanged()
                toast(if (org.fcitx.fcitx5.android.ifboard.PrivateMode.active) "隐私模式已打开：不记词、不记剪贴板，也不同步" else "隐私模式已关闭")
            }
            Type.PasswordManager -> openPasswordManager()
            Type.SwitchInputMethod -> windowManager.attachWindow(
                org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow()
            )
        }
    }

    private fun chooseAppColor(anchor: View) {
        val popup = KeyboardPopupMenu(context, anchor)
        popup.menu.add("只改这个应用里的键盘颜色").isEnabled = false
        HostAppearance.Choice.entries.forEach { c ->
            val mark = if (c == HostAppearance.choice) "✓ " else "　"
            popup.menu.add(mark + c.label).setOnMenuItemClickListener {
                // 换色会重建键盘，等菜单先收起来
                anchor.post {
                    HostAppearance.choice = c
                    notifyEntriesChanged()
                }
                true
            }
        }
        dismissMenus()
        popupMenu = popup
        popup.show()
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
                    val via = IfboardSync.lastVia(appCtx)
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
        val intents = QuickActionCatalog.passwordManagerIntents(context)
        if (intents.isEmpty()) {
            toast("未选择密码管理器，请前往「系统设置 → 密码与自动填充」")
            return
        }
        // 前一种打不开就试下一种
        val opened = intents.any {
            runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        }
        if (!opened) toast("打不开系统默认的密码软件")
    }

    object OneHanded {
        const val OFF = "off"
        const val LEFT = "left"
        const val RIGHT = "right"

        fun available(context: Context): Boolean =
            context.resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE

        /** 关 → 开（回到上次用的那一侧，默认右手）；开 → 关。横屏时不生效，说一声就好，别留到竖屏才突然变 */
        fun toggle(context: Context) {
            if (!available(context)) return context.toast("单手模式仅支持竖屏")
            val prefs = AppPrefs.getInstance()
            val mode = prefs.internal.oneHandedMode
            if (mode.getValue() != OFF) return mode.setValue(OFF)
            if (prefs.keyboard.floatingNow) prefs.keyboard.setFloating(false)
            mode.setValue(prefs.internal.oneHandedLastSide.getValue().takeIf { it == LEFT } ?: RIGHT)
        }
    }

}
