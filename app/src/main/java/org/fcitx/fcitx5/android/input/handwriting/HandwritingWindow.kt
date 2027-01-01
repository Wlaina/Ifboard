/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写面板：上面写字，下面一排常用键。手指和手写笔都能写。
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ifboard.UpdateUi
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingEngine
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingModel
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingPrefs
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.broadcast.ReturnKeyDrawableComponent
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.editing.TextEditingButton
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.AppUtil
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp

class HandwritingWindow : InputWindow.ExtendedInputWindow<HandwritingWindow>(), InputBroadcastReceiver {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val windowManager: InputWindowManager by manager.must()
    private val keys: CommonKeyActionListener by manager.must()
    private val returnKey: ReturnKeyDrawableComponent by manager.must()
    private val theme by manager.theme()

    private val hapticOnRepeat by AppPrefs.getInstance().keyboard.hapticOnRepeat
    private val backOnRight by AppPrefs.getInstance().keyboard.panelBackButtonRight
    private val ripple by ThemeManager.prefs.keyRippleEffect
    private val border by ThemeManager.prefs.keyBorder

    private var watching: Job? = null

    override val title = "手写"
    override val showTitle = false

    private val bar by lazy { InkBar(context, theme) { writer.pick(it) } }

    private val ink by lazy { InkView(context, theme.keyTextColor, penDp) }

    private val penDp get() = 4f * HandwritingPrefs.pen

    private val writer: InkWriter by lazy {
        InkWriter(service, service.lifecycleScope, ink, { ink.height * .3f }) { list ->
            bar.show(list)
        }
    }

    private val hint by lazy {
        TextView(context).apply {
            text = if (HandwritingPrefs.showHints) "请在此手写，支持连续输入" else ""
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(theme.candidateCommentColor)
        }
    }

    private fun button(alt: Boolean = false, onClick: () -> Unit) =
        TextEditingButton(context, theme, ripple, border, context.dp(ThemeManager.prefs.letterKeyRadiusDp().toFloat()), alt).apply { setOnClickListener { onClick() } }

    private fun TextEditingButton.label(s: String) = apply {
        setText(R.string.app_name)
        textView.text = s
        textView.textSize = 18f
        // 全角标点的墨迹偏在格子左边，和键盘上的逗号、句号一样左右居中，高度不动
        val ink = Rect()
        textView.paint.getTextBounds(s, 0, s.length, ink)
        textView.translationX = textView.paint.measureText(s) / 2 - ink.exactCenterX()
        contentDescription = s
    }

    private fun symbol(s: String) = button { writer.finish { service.commitText(s) } }.label(s)

    private fun sym(code: Int) = keys.listener.onKeyAction(KeyAction.SymAction(KeySym(code)), KeyActionListener.Source.Keyboard)

    private val returnButton by lazy {
        button(alt = true) { writer.finish { sym(FcitxKeyMapping.FcitxKey_Return) } }.apply {
            setIcon(R.drawable.ic_baseline_keyboard_return_24)
            contentDescription = "回车"
        }
    }

    /** 没下载认字文件时盖在写字区上 */
    private val setupText by lazy {
        TextView(context).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(theme.keyTextColor)
        }
    }
    private val setupButton by lazy {
        TextView(context).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(theme.genericActiveForegroundColor)
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(theme.genericActiveBackgroundColor)
            }
            setPadding(dp(24), 0, dp(24), 0)
            setOnClickListener {
                InputFeedbacks.hapticFeedback(it)
                when {
                    !HandwritingEngine.supported -> {
                        HandwritingPrefs.lastUsed = false
                        windowManager.attachWindow(KeyboardWindow)
                    }
                    HandwritingModel.busy -> HandwritingModel.cancel()
                    else -> HandwritingModel.start()
                }
            }
        }
    }
    private val setup by lazy {
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            // 挡住下面的写字区
            isClickable = true
            setPadding(dp(24), dp(8), dp(24), dp(8))
            addView(setupText, LinearLayout.LayoutParams(-1, -2))
            addView(setupButton, LinearLayout.LayoutParams(-2, dp(40)).apply { topMargin = dp(14) })
        }
    }

    private val canvas by lazy {
        FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(theme.keyBackgroundColor)
            }
            clipToOutline = true
            addView(hint, FrameLayout.LayoutParams(-1, -1))
            addView(ink, FrameLayout.LayoutParams(-1, -1))
            addView(setup, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private val root by lazy {
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(canvas, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(dp(6), dp(2), dp(6), dp(4)) })
            addView(LinearLayout(context).apply {
                fun key(v: View, weight: Float) = addView(v, LinearLayout.LayoutParams(0, -1, weight))
                key(symbol("，"), 1f)
                key(symbol("。"), 1f)
                key(symbol("？"), 1f)
                key(button { writer.finish { service.commitText(" ") } }.apply {
                    setIcon(R.drawable.ic_gb_space_bar)
                    contentDescription = "空格"
                }, 2.6f)
                key(button(alt = true) { erase() }.apply {
                    setIcon(R.drawable.ic_gb_backspace)
                    contentDescription = "退格，有笔迹时撤掉一笔"
                    repeatEnabled = true
                    onRepeatListener = {
                        erase()
                        if (hapticOnRepeat) InputFeedbacks.hapticFeedback(it)
                    }
                }, 1.3f)
                key(returnButton, 1.3f)
            }, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
    }

    private fun erase() {
        if (!writer.backspace()) sym(FcitxKeyMapping.FcitxKey_BackSpace)
    }

    override fun onCreateView(): View {
        ink.onPenDown = {
            hint.isVisible = false
            writer.penDown()
        }
        ink.onStroke = { writer.inkChanged() }
        ink.onPenCancel = { writer.penCancel() }
        // 从屏幕边上开始写横，不能被当成「侧滑返回」
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ink.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            v.systemGestureExclusionRects = listOf(Rect(0, 0, v.width, v.height))
        }
        return root
    }

    override fun onCreateBarExtension(): View = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        val back = ToolButton(context, R.drawable.ic_baseline_arrow_back_24, theme).apply {
            contentDescription = context.getString(R.string.back_to_keyboard)
            setOnClickListener {
                HandwritingPrefs.lastUsed = false
                writer.finish { windowManager.attachWindow(KeyboardWindow) }
            }
        }
        val more = ToolButton(context, R.drawable.ic_gb_settings, theme).apply {
            contentDescription = "手写设置"
            setOnClickListener { AppUtil.launchMainToHandwriting(context) }
        }
        val side = LinearLayout.LayoutParams(dp(40), dp(40))
        val all = listOf(back to side, bar to LinearLayout.LayoutParams(0, -1, 1f), more to side)
        for ((v, lp) in if (backOnRight) all.reversed() else all) addView(v, lp)
    }

    private fun render(s: HandwritingModel.State) {
        val ok = HandwritingEngine.supported && s == HandwritingModel.State.Ready
        setup.isVisible = !ok
        hint.isVisible = ok && ink.isEmpty
        bar.setHint(if (!ok) "手写" else if (HandwritingPrefs.showHints) "停笔就会认字" else "")
        if (ok) {
            HandwritingEngine.preload()
            return
        }
        val size = HandwritingModel.sizeText
        when {
            !HandwritingEngine.supported -> {
                setupText.text = "这个安装包不带手写"
                setupButton.text = "回到键盘"
            }
            s is HandwritingModel.State.Downloading -> {
                setupText.text = "正在下载 ${HandwritingModel.mb(s.done)} / $size"
                setupButton.text = "取消"
            }
            s is HandwritingModel.State.Failed -> {
                setupText.text = "下载失败：${s.message}"
                setupButton.text = "重试"
            }
            else -> {
                val flow = if (UpdateUi.isMeteredNetwork(context)) "现在用的是流量。" else ""
                setupText.text = "首次使用需下载手写识别模型（$size）。${flow}笔迹仅在本机识别，不上传"
                setupButton.text = "下载"
            }
        }
    }

    override fun onAttached() {
        service.settleTyping()
        returnButton.imageView.setImageResource(returnKey.resourceId)
        HandwritingPrefs.lastUsed = true
        bar.show(emptyList())
        service.holdBack = { writer.writing }
        watching = service.lifecycleScope.launch { HandwritingModel.state.collect(::render) }
    }

    override fun onDetached() {
        service.holdBack = null
        watching?.cancel()
        writer.settle()
        writer.reset()
    }

    override fun onReturnKeyDrawableUpdate(@DrawableRes resourceId: Int) {
        returnButton.imageView.setImageResource(resourceId)
    }

    override fun onStartInput(info: EditorInfo, capFlags: CapabilityFlags) {
        // 可能刚从设置里回来
        ink.penDp = penDp
        writer.editorChanged()
    }
}
