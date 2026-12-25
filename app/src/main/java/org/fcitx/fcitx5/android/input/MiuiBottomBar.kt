/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Ifboard Contributors
 */
package org.fcitx.fcitx5.android.input

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.utils.getSystemProperty
import org.lsposed.hiddenapibypass.HiddenApiBypass
import timber.log.Timber

/**
 * 小米「全面屏键盘优化」：键盘最底下那一条由系统画，左右放什么在系统设置里选。
 *
 * 系统只给写死的几个包名画，但判断和画图都发生在输入法自己的进程里，结果记在静态变量上，
 * 建窗口之前把它改成「支持」就行，不用 root。思路来自 github.com/RC1844/MIUI_IME_Unlock（MIT）。
 * 都是系统内部的东西，哪个版本改了名字就当没有这项功能，不能影响打字。
 */
object MiuiBottomBar {

    private const val PLUGIN_PACKAGE = "com.miui.phrase"
    private const val PLUGIN_CLASS = "com.miui.inputmethod.InputMethodBottomManager"

    /** 这台手机有没有这项功能；开不开、左右放什么都由系统设置决定，Ifboard 不另设开关 */
    private val available: Boolean by lazy {
        getSystemProperty("ro.miui.support_miui_ime_bottom") == "1" && injector != null
    }

    private val injector: Class<*>? by lazy {
        unlockHiddenApi()
        listOf("InputMethodServiceInjector", "InputMethodServiceStubImpl").firstNotNullOfOrNull {
            runCatching { Class.forName("android.inputmethodservice.$it") }.getOrNull()
        }
    }

    enum class Function(internal val setting: String, internal val action: String) {
        Clipboard("clipboard_phrase", ""),
        Voice("voice_input", "miui.intent.action.START_IME_VOICE_INPUT"),
        Language("switch_keyboard_language", "miui.intent.action.SWITCH_KEYBOARD_LANGUAGE"),
        Layout("switch_keyboard_type", "miui.intent.action.SWITCH_KEYBOARD_TYPE")
    }

    private var onFunction: ((Function) -> Unit)? = null

    /** 语音、切语言、切键盘：那一条给输入法自己发广播 */
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            Function.entries.firstOrNull { it.action == intent.action }?.let { onFunction?.invoke(it) }
        }
    }

    fun listen(service: InputMethodService, onFunction: (Function) -> Unit) {
        if (!available) return
        this.onFunction = onFunction
        runCatching {
            ContextCompat.registerReceiver(
                service, receiver,
                IntentFilter().apply { Function.entries.forEach { if (it.action.isNotEmpty()) addAction(it.action) } },
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
    }

    fun unlisten(service: InputMethodService) {
        onFunction = null
        runCatching { service.unregisterReceiver(receiver) }
    }

    private class ClipboardClick(val side: String, val default: String, val system: View.OnClickListener?) : View.OnClickListener {
        override fun onClick(v: View) {
            val function = Settings.Secure.getString(v.context.contentResolver, side) ?: default
            if (function == Function.Clipboard.setting) onFunction?.invoke(Function.Clipboard)
            else system?.onClick(v)
        }
    }

    /** 小米的剪贴板只给它认的输入法看，在这里永远是空的：那个键改成打开 Ifboard 的剪贴板 */
    private fun takeClipboardKey(bar: ViewGroup) {
        fun take(name: String, side: String, default: String) {
            val key = bar.findByName(name) ?: return
            val info = View::class.java.getDeclaredMethod("getListenerInfo").apply { isAccessible = true }.invoke(key)
            val old = info.javaClass.getDeclaredField("mOnClickListener").apply { isAccessible = true }
                .get(info) as? View.OnClickListener
            if (old !is ClipboardClick) key.setOnClickListener(ClipboardClick(side, default, old))
        }
        runCatching {
            take("input_bottom_layout_left", "full_screen_keyboard_left_function", "switch_input_method")
            take("input_bottom_layout_right", "full_screen_keyboard_right_function", Function.Clipboard.setting)
        }.onFailure { Timber.w(it, "Failed to take over the clipboard key") }
    }

    private fun View.findByName(name: String): View? {
        if (id != View.NO_ID && runCatching { resources.getResourceEntryName(id) }.getOrNull() == name) return this
        if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).findByName(name)?.let { return it }
        return null
    }

    /** 留着它，系统随后建的就是同一个类加载器 */
    private var pluginContext: Context? = null
    private var allowed = false
    private var area: ViewGroup? = null

    /** 那一条现在占多高（含手势条），没显示时是 0 */
    var height = 0
        private set

    private fun unlockHiddenApi() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) runCatching {
            HiddenApiBypass.addHiddenApiExemptions("Landroid/inputmethodservice/", "Landroid/view/View")
        }
    }

    private fun Class<*>.static(name: String) = getDeclaredField(name).apply { isAccessible = true }

    /** 必须在系统建键盘窗口之前调用 */
    fun prepare(service: InputMethodService) {
        if (!available) return
        runCatching {
            val context = pluginContext ?: service.createPackageContext(PLUGIN_PACKAGE, 0).also { pluginContext = it }
            val modules = Class.forName("android.inputmethodservice.InputMethodModuleManager")
            val path = modules.getDeclaredMethod("getApkPath", Context::class.java, String::class.java)
                .apply { isAccessible = true }.invoke(null, service, PLUGIN_PACKAGE)
            modules.getDeclaredMethod("loadDex", ClassLoader::class.java, String::class.java)
                .apply { isAccessible = true }.invoke(null, context.classLoader, path)
            val plugin = Class.forName(PLUGIN_CLASS, true, context.classLoader)
            plugin.static("sIsImeSupport").setInt(null, 1)
            // 「切换输入法」的列表也只留白名单里的，把已启用的都加进去
            runCatching {
                @Suppress("UNCHECKED_CAST")
                val list = plugin.static("sImeMinVersionSupport").get(null) as MutableMap<String, Int>
                service.getSystemService(InputMethodManager::class.java).enabledInputMethodList
                    .forEach { list.putIfAbsent(it.packageName, 0) }
            }
            injector!!.static("sIsImeSupport").setInt(null, 1)
            allowed = true
        }.onFailure { Timber.w(it, "MIUI bottom bar is not available") }
    }

    /**
     * 键盘铺到那一条的后面，让背景、玻璃和流光连成一片，那一条自己透明。
     * @param inputArea 系统放键盘的格子，那一条紧跟在它后面
     */
    fun attach(inputArea: View, onChange: () -> Unit) {
        if (!allowed) return
        val root = inputArea.parent as? LinearLayout ?: return
        val bar = root.getChildAt(root.indexOfChild(inputArea) + 1) as? ViewGroup ?: return
        fit(inputArea, bar)
        if (area === bar) return
        area = bar
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (area === bar && measure(bar) != height) root.post {
                fit(inputArea, bar)
                onChange()
            }
        }
    }

    private fun measure(bar: ViewGroup): Int {
        if (!bar.isShownInRoot() || bar.childCount == 0) return 0
        if (bar.height > 0) return bar.height
        bar.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        return bar.measuredHeight
    }

    private fun View.isShownInRoot() = visibility == View.VISIBLE

    private fun fit(inputArea: View, bar: ViewGroup) {
        height = measure(bar)
        val lp = inputArea.layoutParams as? LinearLayout.LayoutParams ?: return
        lp.height = 0
        lp.weight = 1f
        inputArea.layoutParams = lp
        // 往上叠的负边距只能放在后面这一格：放在键盘那一格，LinearLayout 算总高时会把负数当成 0，整块就短一截
        (bar.layoutParams as? LinearLayout.LayoutParams)?.let {
            it.topMargin = -height
            bar.layoutParams = it
        }
    }

    /** 底色交给键盘，图标跟着键盘主题 */
    fun applyTheme(theme: Theme) {
        if (!allowed || height == 0) return
        area?.let(::takeClipboardKey)
        val int = Int::class.javaPrimitiveType
        runCatching {
            injector!!.getDeclaredMethod("customizeBottomViewColor", Boolean::class.javaPrimitiveType, int, int, int)
                .apply { isAccessible = true }
                .invoke(null, true, Color.TRANSPARENT, theme.altKeyTextColor, theme.altKeyTextColor and 0x00FFFFFF or 0x66000000)
        }.onFailure { Timber.w(it, "Failed to color the bottom bar") }
    }
}
