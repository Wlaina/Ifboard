/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.dialog

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.GboardFont
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.alpha
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import splitties.resources.drawable

/**
 * 长按语言键 / 空格弹出的「切换输入法」面板（取代原来的系统对话框）。
 * 就在键盘里展开，背景沿用键盘本身的透光玻璃；上面是 Ifboard 里的输入法，下面是系统里的其他键盘。
 */
class InputMethodSwitchWindow : InputWindow.ExtendedInputWindow<InputMethodSwitchWindow>() {

    private val service by manager.inputMethodService()
    private val fcitx by manager.fcitx()
    private val theme by manager.theme()
    private val windowManager: InputWindowManager by manager.must()

    override val title = "切换输入法"

    private val list by lazy {
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(12))
        }
    }

    private val root by lazy {
        ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            // 透明：直接透出键盘的玻璃背景
            addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    override fun onCreateView(): View = root

    override val extendBehindNavBar = true

    override fun onBottomInsetChanged(bottomInset: Int) {
        root.setPadding(0, 0, 0, bottomInset)
    }

    private fun sectionTitle(text: String) = TextView(context).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(theme.altKeyTextColor)
        letterSpacing = 0.04f
        setPadding(dp(8), dp(10), dp(8), dp(6))
    }

    /** 一行：圆角卡片，左边图标，中间名称和说明，选中的那项右边打勾、底色高亮 */
    private fun row(name: String, subtitle: String?, selected: Boolean, icon: Int, onClick: () -> Unit): View {
        val fg = if (selected) theme.genericActiveForegroundColor else theme.keyTextColor
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(54)
            setPadding(dp(16), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(20f)
                setColor(if (selected) theme.genericActiveBackgroundColor else theme.keyBackgroundColor.alpha(0.82f))
            }
            isClickable = true
            setOnClickListener { onClick() }
            addView(ImageView(context).apply {
                setImageDrawable(context.drawable(icon)?.mutate())
                imageTintList = ColorStateList.valueOf(fg)
            }, LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = name
                    textSize = 15.5f
                    setTextColor(fg)
                    isSingleLine = true
                    GboardFont.get(context)?.let { typeface = Typeface.create(it, if (selected) Typeface.BOLD else Typeface.NORMAL) }
                })
                if (!subtitle.isNullOrBlank()) addView(TextView(context).apply {
                    text = subtitle
                    textSize = 12f
                    setTextColor(fg.alpha(0.7f))
                    isSingleLine = true
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
            if (selected) addView(ImageView(context).apply {
                setImageDrawable(context.drawable(R.drawable.ic_gb_check)?.mutate())
                imageTintList = ColorStateList.valueOf(fg)
            }, LinearLayout.LayoutParams(dp(22), dp(22)))
        }
    }

    private fun addRow(v: View) {
        list.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(6)
        })
    }

    private fun pill(text: String, onClick: () -> Unit) = TextView(context).apply {
        this.text = text
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(theme.keyTextColor)
        setPadding(dp(14), 0, dp(14), 0)
        background = GradientDrawable().apply {
            cornerRadius = dp(20f)
            setStroke(dp(1), theme.keyTextColor.alpha(0.22f))
        }
        setOnClickListener { onClick() }
    }

    private fun build(entries: List<InputMethodData>, current: String) {
        list.removeAllViews()
        val own = entries.filter { !it.ime }
        val others = entries.filter { it.ime }
        list.addView(sectionTitle("Ifboard"))
        own.forEach { e ->
            val isEnglish = e.uniqueName.startsWith("keyboard-")
            val isRime = e.uniqueName == "rime"
            addRow(
                row(
                    if (isRime) "中文" else e.name,
                    when {
                        isEnglish -> "英文键盘"
                        isRime -> lastRimeSchema.ifBlank { "拼音" }
                        else -> null
                    },
                    e.uniqueName == current,
                    if (isEnglish) R.drawable.ic_baseline_keyboard_24 else R.drawable.ic_baseline_language_24
                ) {
                    fcitx.launchOnReady { it.activateIme(e.uniqueName) }
                    windowManager.attachWindow(KeyboardWindow)
                }
            )
        }
        if (others.isNotEmpty()) {
            list.addView(sectionTitle("其他键盘"))
            others.forEach { e ->
                addRow(row(e.name, null, false, R.drawable.ic_baseline_keyboard_24) {
                    windowManager.attachWindow(KeyboardWindow)
                    service.switchInputMethod(e.uniqueName)
                })
            }
        }
        // 底部两个设置入口
        list.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(pill("Ifboard 输入法设置") {
                windowManager.attachWindow(KeyboardWindow)
                AppUtil.launchMainToInputMethodList(context)
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(6) })
            addView(pill("系统键盘设置") {
                windowManager.attachWindow(KeyboardWindow)
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { leftMargin = dp(6) })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(14)
        })
    }

    override fun onAttached() {
        fcitx.launchOnReady { api ->
            val entries = InputMethodData.resolve(api, service)
            val current = api.inputMethodEntryCached.uniqueName
            service.lifecycleScope.launch { build(entries, current) }
        }
    }

    override fun onDetached() {}

    companion object {
        /** 最近一次的 Rime 方案名（雾凇拼音 / 小鹤双拼），由键盘在切换输入法时记下 */
        @Volatile
        var lastRimeSchema: String = ""
    }
}
