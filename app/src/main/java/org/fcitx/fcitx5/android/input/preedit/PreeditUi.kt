/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.preedit

import android.content.Context
import android.graphics.Paint
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.text.Spanned
import android.text.SpannedString
import android.text.style.BackgroundColorSpan
import android.text.style.DynamicDrawableSpan
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.core.text.buildSpannedString
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.LocalLayout
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.verticalLayout

open class PreeditUi(
    override val ctx: Context,
    private val theme: Theme,
    private val setupTextView: (TextView.() -> Unit)? = null,
    /** 贴在键盘上边、左下角不动的拼音条：字变了只重排自己 */
    private val localLayout: Boolean = false
) : Ui {

    class CursorSpan(ctx: Context, @ColorInt color: Int, metrics: Paint.FontMetricsInt) :
        DynamicDrawableSpan() {
        private val drawable = ShapeDrawable(RectShape()).apply {
            paint.color = color
            setBounds(0, metrics.ascent, ctx.dp(1), metrics.bottom)
        }

        override fun getDrawable() = drawable
    }

    private val cursorSpan by lazy {
        CursorSpan(ctx, theme.keyTextColor, upView.paint.fontMetricsInt)
    }

    private fun createTextView() = textView {
        setTextColor(theme.keyTextColor)
        textSize = 16f
        setupTextView?.invoke(this)
    }

    private val upView = createTextView()

    private val downView = createTextView()

    var visible = false
        private set

    /** 拼音条最多能有多宽；悬浮、单手时不能超出键盘右边 */
    var roomWidth: () -> Int = { (root.parent as View).width - root.left }

    private inner class LocalBox(ctx: Context) : LinearLayout(ctx) {
        private val local = LocalLayout(this) {
            val max = roomWidth().coerceAtLeast(0)
            measure(
                MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            layout(left, bottom - measuredHeight, left + measuredWidth, bottom)
        }

        override fun requestLayout() {
            // 父类构造时就会调用 requestLayout，那时 local 还没建好；判空会被 R8 当成多余的删掉，所以先看有没有挂到界面上
            if (!isAttachedToWindow || !local.request()) super.requestLayout()
        }

        override fun onDetachedFromWindow() {
            local.cancel()
            super.onDetachedFromWindow()
        }
    }

    override val root: View =
        (if (localLayout) LocalBox(ctx).apply { orientation = LinearLayout.VERTICAL } else verticalLayout()).apply {
            add(upView, lParams())
            add(downView, lParams())
        }

    private fun updateTextView(view: TextView, str: CharSequence, visible: Boolean) {
        view.text = str
        view.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /** 现在显示的拼音（不含光标和前面的提示），给点按定位用 */
    private var shownPreedit = ""
    private var shownPrefix = 0
    private var shownCursor = -1

    /** 正在改的音节在拼音里的范围，加个底色 */
    private var marked: IntRange? = null

    /**
     * 手指点在拼音栏的 [x]（相对 [root]）：返回对应拼音的第几个字符；点在最后面的空白处返回拼音的长度。
     * 没有拼音（只有提示文字、滑行预览）时返回 null
     */
    fun offsetAt(x: Float, y: Float): Int? {
        if (shownPreedit.isEmpty() || upView.visibility != View.VISIBLE) return null
        var i = upView.getOffsetForPosition(x - upView.left, (y - upView.top).coerceIn(0f, upView.height - 1f))
        if (shownCursor in 0 until i) i--
        return (i - shownPrefix).coerceIn(0, shownPreedit.length)
    }

    fun preeditText(): String = shownPreedit

    /** 当前视觉光标在拼音串里的 UTF-16 偏移（无拼音时返回 -1） */
    fun cursorOffset(): Int = when {
        shownPreedit.isEmpty() -> -1
        shownCursor < 0 -> shownPreedit.length
        else -> (shownCursor - shownPrefix).coerceIn(0, shownPreedit.length)
    }

    /** 给第 [range] 个字符加底色，null 是去掉 */
    fun mark(range: IntRange?) {
        if (marked == range) return
        marked = range
        val text = android.text.SpannableString(upView.text)
        text.getSpans(0, text.length, MarkSpan::class.java).forEach(text::removeSpan)
        if (range != null) {
            fun shift(i: Int) = (shownPrefix + i).let { if (shownCursor in 0 until it) it + 1 else it }
            val a = shift(range.first).coerceIn(0, text.length)
            val b = shift(range.last + 1).coerceIn(a, text.length)
            text.setSpan(MarkSpan(theme.genericActiveBackgroundColor), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        upView.text = text
    }

    private class MarkSpan(color: Int) : BackgroundColorSpan(androidx.core.graphics.ColorUtils.setAlphaComponent(color, 96))

    fun updateOverride(text: String) {
        shownPreedit = ""
        shownPrefix = 0
        shownCursor = -1
        marked = null
        visible = text.isNotEmpty()
        updateTextView(upView, text, visible)
        updateTextView(downView, "", false)
    }

    fun update(inputPanel: FcitxEvent.InputPanelEvent.Data) {
        val activeBkg = theme.genericActiveBackgroundColor
        val upString: SpannedString
        val upCursor: Int
        if (inputPanel.auxUp.isEmpty()) {
            upString = inputPanel.preedit.toSpannedString(activeBkg)
            upCursor = inputPanel.preedit.cursor
        } else {
            upString = buildSpannedString {
                append(inputPanel.auxUp.toSpannedString(activeBkg))
                append(inputPanel.preedit.toSpannedString(activeBkg))
            }
            upCursor = inputPanel.preedit.cursor.let {
                if (it < 0) it
                else inputPanel.auxUp.length + it
            }
        }
        val downString = inputPanel.auxDown.toSpannedString(activeBkg)
        shownPreedit = inputPanel.preedit.toString()
        shownPrefix = if (inputPanel.auxUp.isEmpty()) 0 else inputPanel.auxUp.length
        shownCursor = if (upCursor < 0 || upCursor == upString.length) -1 else upCursor
        marked = null
        val hasUp = upString.isNotEmpty()
        val hasDown = downString.isNotEmpty()
        visible = hasUp || hasDown
        if (!visible) {
            updateTextView(upView, "", false)
            updateTextView(downView, "", false)
            return
        }
        val upStringWithCursor = if (upCursor < 0 || upCursor == upString.length) {
            upString
        } else buildSpannedString {
            if (upCursor > 0) append(upString, 0, upCursor)
            append('|')
            setSpan(cursorSpan, upCursor, upCursor + 1, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
            append(upString, upCursor, upString.length)
        }
        updateTextView(upView, upStringWithCursor, hasUp)
        updateTextView(downView, downString, hasDown)
    }
}
