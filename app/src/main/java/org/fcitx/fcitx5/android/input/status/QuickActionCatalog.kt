/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.status

import android.content.Context
import android.provider.Settings
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.Action
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.Features
import org.fcitx.fcitx5.android.ifboard.PrivateMode
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingEngine
import org.fcitx.fcitx5.android.input.HostAppearance
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type

/** 能放进菜单栏和磁贴的全部功能：名字、图标、现在开没开。键盘和设置页共用 */
object QuickActionCatalog {

    private val keyboardPrefs = AppPrefs.getInstance().keyboard
    private val autoSpaceAfterPeriod = AppPrefs.getInstance().keyboard.autoSpaceAfterPeriod
    private val oneHandedMode = AppPrefs.getInstance().internal.oneHandedMode

    private fun entry(type: Type, label: String, icon: Int, active: Boolean = false) =
        StatusAreaEntry.Android(label, icon, type, active)

    /** 当前所有可用的 Ifboard 功能，按默认顺序 */
    fun androidEntries(context: Context, translating: Boolean, syncing: Boolean): List<StatusAreaEntry.Android> = buildList {
        add(entry(Type.Translate, "翻译", R.drawable.ic_gb_g_translate, translating))
        add(entry(Type.Undo, "撤销", R.drawable.ic_gb_undo))
        if (Features.clipboardAvailable) add(entry(Type.Clipboard, context.getString(R.string.clipboard), R.drawable.ic_gb_content_paste))
        add(entry(Type.Emoji, "表情", R.drawable.ic_gb_sentiment_satisfied))
        add(entry(Type.Settings, "设置", R.drawable.ic_gb_settings))
        if (Features.dictSyncAvailable) add(
            entry(
                Type.SyncDict,
                if (syncing) "正在同步…" else "同步词库",
                R.drawable.ic_baseline_sync_24,
                syncing
            )
        )
        add(entry(Type.OneHanded, "单手模式", R.drawable.ic_gb_one_handed, QuickActionComponent.OneHanded.available(context) && oneHandedMode.getValue() != QuickActionComponent.OneHanded.OFF))
        add(entry(Type.TextEditing, "文本编辑", R.drawable.ic_gb_text_select))
        add(entry(Type.SwitchInputMethod, "切换输入法", R.drawable.ic_baseline_language_24))
        add(
            entry(
                Type.FloatingKeyboard, context.getString(R.string.floating_keyboard),
                R.drawable.ic_gb_floating_keyboard, keyboardPrefs.floatingNow
            )
        )
        if (Features.clipSyncAvailable) add(
            entry(
                // 菜单里直接显示同步状态：已连电脑 / 网盘中转 / 待机 / 缺账号
                Type.ClipSync,
                if (ClipSync.isEnabled()) "同步·${if (PrivateMode.active) "已暂停" else ClipSync.shortState()}" else "剪贴板同步",
                R.drawable.ic_gb_devices,
                ClipSync.isEnabled()
            )
        )
        if (Features.transferAvailable) add(entry(Type.Transfer, "传输文件", R.drawable.ic_baseline_send_24))
        add(entry(Type.AutoSpace, "「. ,」后加空格", R.drawable.ic_baseline_space_bar_24, autoSpaceAfterPeriod.getValue()))
        add(entry(Type.ThemeList, context.getString(R.string.theme), R.drawable.ic_baseline_palette_24))
        if (HostAppearance.canChoose) {
            val choice = HostAppearance.choice
            add(
                entry(
                    Type.AppColor, "配色·${choice.label}", R.drawable.ic_baseline_dark_mode_24,
                    choice != HostAppearance.Choice.Auto
                )
            )
        }
        add(entry(Type.Resize, "键盘大小", R.drawable.ic_gb_height))
        if (HandwritingEngine.supported) add(entry(Type.Handwriting, "手写", R.drawable.ic_ifb_handwriting))
        add(entry(Type.Private, "隐私模式", R.drawable.ic_view_private, PrivateMode.active))
        add(entry(Type.Voice, "语音输入", R.drawable.ic_gb_mic))
        add(entry(Type.Phrases, "快捷短语", R.drawable.ic_baseline_format_quote_24))
        add(entry(Type.HideKeyboard, "收起键盘", R.drawable.ic_baseline_keyboard_arrow_down_24))
        // 地球图标留给「切换输入法」，这里用调节图标，免得两个一样
        add(entry(Type.InputMethod, context.getString(R.string.input_method_options), R.drawable.ic_baseline_tune_24))
        add(entry(Type.Keyboard, context.getString(R.string.virtual_keyboard), R.drawable.ic_baseline_keyboard_24))
        add(entry(Type.ReloadConfig, context.getString(R.string.reload_config), R.drawable.ic_gb_refresh))
        if (org.fcitx.fcitx5.android.ifboard.vault.VaultSettings.isEnabled(context)) {
            add(entry(Type.PasswordManager, context.getString(R.string.ifb_vault_title), R.drawable.ic_gb_key))
        } else {
            passwordManagerLabel(context)?.let { add(entry(Type.PasswordManager, it, R.drawable.ic_gb_key)) }
        }
    }

    // ---------------------------------------------------------------- 编辑布局时用

    /** 编辑时只看这是什么功能，名字里不带状态 */
    data class Item(val key: String, val label: String, val icon: Int, val glyph: String)

    fun knownOf(a: Action): QuickActionLayout.Known {
        val e = StatusAreaEntry.fromAction(a)
        val label = RimeSwitch.lookOf(a.name, a.shortText)?.name ?: a.shortText.ifBlank { a.name }
        return QuickActionLayout.Known(e.orderKey, label, e.glyph, a.icon)
    }

    fun editorItems(ctx: Context): LinkedHashMap<String, Item> {
        val map = LinkedHashMap<String, Item>()
        androidEntries(ctx, translating = false, syncing = false).forEach {
            val label = when (it.type) {
                Type.ClipSync -> "剪贴板同步"
                Type.AppColor -> "应用配色"
                else -> it.label
            }
            map[it.orderKey] = Item(it.orderKey, label, it.icon, "")
        }
        // 刚打开设置、还没在哪个应用里打过字时也要能摆
        val color = QuickActionLayout.key(Type.AppColor)
        if (color !in map && HostAppearance.usable) map[color] = Item(color, "应用配色", R.drawable.ic_baseline_dark_mode_24, "")
        QuickActionLayout.known().forEach {
            map[it.key] = Item(it.key, it.label, StatusAreaEntry.drawableFromIconName(it.icon), it.glyph)
        }
        return map
    }

    // ---------------------------------------------------------------- 密码管理器

    private var passwordPackageCache: String? = null
    private var passwordCheckedAt = 0L

    /** 系统设置的自动填充服务。没有设置时不显示这个功能 */
    fun passwordManagerPackage(context: Context): String? {
        val now = System.currentTimeMillis()
        if (now - passwordCheckedAt < 30_000L) return passwordPackageCache
        passwordCheckedAt = now
        val component = runCatching {
            Settings.Secure.getString(context.contentResolver, "autofill_service")
        }.getOrNull()
        val pkg = component?.substringBefore('/')?.takeIf { it.isNotBlank() && it != "null" }
        passwordPackageCache = pkg
        return pkg
    }

    /** 名字不写死是哪个软件：各人选的不一样 */
    private fun passwordManagerLabel(context: Context): String? {
        passwordManagerPackage(context) ?: return null
        return "密码"
    }

    /** 打开系统默认的密码自动填充软件要试的几种办法，从最直接的开始 */
    fun passwordManagerIntents(context: Context): List<android.content.Intent> {
        val pkg = passwordManagerPackage(context) ?: return emptyList()
        val out = ArrayList<android.content.Intent>()
        context.packageManager.getLaunchIntentForPackage(pkg)?.let { out += it }
        if (pkg == "com.google.android.gms") {
            // Google 密码管理工具藏在 Play 服务里，没有桌面图标
            out += android.content.Intent("com.google.android.gms.autofill.ACTION_MANAGE_PASSWORDS").setPackage(pkg)
            out += android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://passwords.google.com/"))
        }
        // 有的软件没有桌面图标，但自动填充服务带着自己的设置页
        if (android.os.Build.VERSION.SDK_INT >= 28) autofillSettings(context, pkg)?.let {
            out += android.content.Intent().setClassName(pkg, it)
        }
        out += android.content.Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", pkg, null)
        )
        return out
    }

    private fun autofillSettings(context: Context, pkg: String): String? = runCatching {
        val pm = context.packageManager
        val service = pm.queryIntentServices(
            android.content.Intent("android.service.autofill.AutofillService").setPackage(pkg),
            android.content.pm.PackageManager.GET_META_DATA
        ).firstOrNull()?.serviceInfo ?: return null
        service.loadXmlMetaData(pm, "android.autofill")?.use { xml ->
            while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != org.xmlpull.v1.XmlPullParser.START_TAG) continue
                return xml.getAttributeValue("http://schemas.android.com/apk/res/android", "settingsActivity")
            }
            null
        }
    }.getOrNull()
}
