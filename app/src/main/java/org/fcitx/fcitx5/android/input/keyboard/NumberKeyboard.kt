/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePrefs
import org.fcitx.fcitx5.android.input.popup.PopupAction
import org.fcitx.fcitx5.android.utils.setVerticalScrollbarThumbColor
import splitties.dimensions.dp
import splitties.views.imageResource
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
class NumberKeyboard(
    context: Context,
    theme: Theme,
    /** 从九键打开的：按键形状跟九键；否则跟字母键盘，两边放在一起才协调 */
    private val besideT9: Boolean,
) : BaseKeyboard(context, theme, layoutFor(ThemeManager.prefs.numberPadWidePunct.getValue()).also {
    KeyMarginOverride.dp = 2.4f
    if (besideT9) {
        val grid = ThemeManager.prefs.gridKeyShape.getValue()
        // 方角时返回、回车也是方的；圆角时保留胶囊
        KeyMarginOverride.noPill = grid == ThemePrefs.GridKeyShape.Square
        KeyMarginOverride.radiusDp = grid.radiusDp.toFloat()
    }
}) {

    init {
        KeyMarginOverride.dp = null
        KeyMarginOverride.noPill = false
        KeyMarginOverride.radiusDp = null
    }

    override fun keyRadiusPrefDp(): Float =
        if (besideT9) ThemeManager.prefs.gridKeyRadiusDp().toFloat() else super.keyRadiusPrefDp()

    companion object {
        const val Name = "Number"

        /** 左边符号条、右边一列的宽度；中间三列平分剩下的 */
        private const val LEFT = 0.15f
        private const val SIDE = 0.18f

        /** 左侧符号栏：浮层滚动条不挤占宽度（居中）、细滚动条、适当加大符号字号 */
        internal const val STRIP_SCROLLBAR_STYLE = View.SCROLLBARS_INSIDE_OVERLAY
        internal const val STRIP_SCROLLBAR_WIDTH_DP = 2f
        internal const val STRIP_SYMBOL_TEXT_SIZE_DP = 28f
        private const val STRIP_SCROLLBAR_ALPHA = 0x55

        internal fun stripInkHorizontalPadding(advanceWidth: Float, inkLeft: Int, inkRight: Int): Pair<Int, Int> {
            if (inkRight <= inkLeft || advanceWidth <= 0f) return 0 to 0
            val shift = (advanceWidth / 2f - (inkLeft + inkRight) / 2f).toInt()
            return maxOf(0, shift * 2) to maxOf(0, -shift * 2)
        }

        internal fun stripScrollbarThumbColor(textColor: Int): Int =
            (textColor and 0x00FFFFFF) or (STRIP_SCROLLBAR_ALPHA shl 24)

        fun layoutFor(widePunct: Boolean) = if (widePunct) WideLayout else ClassicLayout

        /** 逗号、句号和数字键一样宽；退格在右上角，不挨着句号和回车 */
        val WideLayout: List<List<KeyDef>> = listOf(
            listOf(
                SpacerKey(),
                NumPadKey("1", 0xffb1, 30f, 0f),
                NumPadKey("2", 0xffb2, 30f, 0f),
                NumPadKey("3", 0xffb3, 30f, 0f),
                BackspaceKey(SIDE),
            ),
            listOf(
                SpacerKey(),
                NumPadKey("4", 0xffb4, 30f, 0f),
                NumPadKey("5", 0xffb5, 30f, 0f),
                NumPadKey("6", 0xffb6, 30f, 0f),
                MiniSpaceKey(SIDE)
            ),
            listOf(
                SpacerKey(),
                NumPadKey("7", 0xffb7, 30f, 0f),
                NumPadKey("8", 0xffb8, 30f, 0f),
                NumPadKey("9", 0xffb9, 30f, 0f),
                LayoutSwitchKey("!?#", GboardSymbolKeyboard.Page1Name, SIDE, KeyDef.Appearance.Variant.Alternative)
            ),
            listOf(
                LayoutSwitchKey("返回", TextKeyboard.Name, LEFT, KeyDef.Appearance.Variant.Alternative),
                NumPadKey(",", 0xffac, 30f, 0f),
                NumPadKey("0", 0xffb0, 30f, 0f),
                NumPadKey(".", 0xffae, 30f, 0f),
                ReturnKey(SIDE)
            )
        )

        /** Gboard 的排法：底排多放「!?#」和「=」，逗号句号窄一些；退格放在右上角，和宽标点布局一致 */
        val ClassicLayout: List<List<KeyDef>> = listOf(
            listOf(
                SpacerKey(),
                NumPadKey("1", 0xffb1, 30f, 0f),
                NumPadKey("2", 0xffb2, 30f, 0f),
                NumPadKey("3", 0xffb3, 30f, 0f),
                BackspaceKey(),
            ),
            listOf(
                SpacerKey(),
                NumPadKey("4", 0xffb4, 30f, 0f),
                NumPadKey("5", 0xffb5, 30f, 0f),
                NumPadKey("6", 0xffb6, 30f, 0f),
                MiniSpaceKey()
            ),
            listOf(
                SpacerKey(),
                NumPadKey("7", 0xffb7, 30f, 0f),
                NumPadKey("8", 0xffb8, 30f, 0f),
                NumPadKey("9", 0xffb9, 30f, 0f),
                NumPadKey("%", 0x25, 26f, 0.15f, KeyDef.Appearance.Variant.Alternative)
            ),
            listOf(
                LayoutSwitchKey("返回", TextKeyboard.Name, LEFT, KeyDef.Appearance.Variant.Alternative),
                NumPadKey(",", 0xffac, 26f, 0.1f, KeyDef.Appearance.Variant.Alternative),
                LayoutSwitchKey("!?#", GboardSymbolKeyboard.Page1Name, 0.13333f, KeyDef.Appearance.Variant.AltForeground),
                NumPadKey("0", 0xffb0, 30f, 0.23334f),
                NumPadKey("=", 0xffbd, 26f, 0.13333f, KeyDef.Appearance.Variant.AltForeground),
                NumPadKey(".", 0xffae, 26f, 0.1f, KeyDef.Appearance.Variant.Alternative),
                ReturnKey()
            )
        )
    }

    val backspace: ImageKeyView by lazy { findViewById(R.id.button_backspace) }
    val space: TextKeyView by lazy { findViewById(R.id.button_mini_space) }
    val `return`: ImageKeyView by lazy { findViewById(R.id.button_return) }

    override fun onReturnDrawableUpdate(returnDrawable: Int) {
        `return`.img.imageResource = returnDrawable
    }

    /** invisible placeholder occupying the left column; the scrollable strip is drawn over it */
    class SpacerKey : KeyDef(
        Appearance.Text(
            displayText = "",
            textSize = 1f,
            percentWidth = LEFT,
            variant = Appearance.Variant.Alternative,
            border = Appearance.Border.Off
        ),
        emptySet()
    )

    // ---- Gboard style scrollable operator strip on the left (spans 3 rows) ----
    private val stripSymbols = StripSymbols.Number.now()

    private val strip by lazy {
        val radius = dp(keyRadiusPrefDp())
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val scroll = object : ScrollView(context) {
            var cellHeight = 0
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                // like Gboard, a little of the next symbol peeks out to hint that it scrolls
                val ch = (h / 4.4f).toInt()
                if (ch != cellHeight) {
                    cellHeight = ch
                    for (i in 0 until column.childCount) column.getChildAt(i).layoutParams.height = ch
                    column.requestLayout()
                }
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            // 浮在内容上面不占宽度，避免右侧留白把整列符号挤偏左
            scrollBarStyle = STRIP_SCROLLBAR_STYLE
            scrollBarSize = dp(STRIP_SCROLLBAR_WIDTH_DP).roundToInt().coerceAtLeast(1)
            setVerticalScrollbarThumbColor(stripScrollbarThumbColor(theme.altKeyTextColor))
            overScrollMode = View.OVER_SCROLL_NEVER
            background = GradientDrawable().apply {
                cornerRadius = radius
                setColor(theme.altKeyBackgroundColor)
            }
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            addView(column, FrameLayout.LayoutParams(-1, -2))
        }
        stripSymbols.forEach { sym ->
            column.addView(StripCell(context, theme) {
                onAction(KeyAction.CommitAction(StripSymbols.typed(sym)))
            }.apply {
                text = sym
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, STRIP_SYMBOL_TEXT_SIZE_DP)
                val ink = Rect().also { paint.getTextBounds(sym, 0, sym.length, it) }
                val (padLeft, padRight) = stripInkHorizontalPadding(paint.measureText(sym), ink.left, ink.right)
                setPadding(padLeft, 0, padRight, 0)
                shrinkLong()
            }, LinearLayout.LayoutParams(-1, dp(40)))
        }
        scroll
    }

    private val stripRect = Rect()
    private var stripTouch = false

    private fun layoutStrip() {
        val firstRowKey = (getChildAt(0) as? ViewGroup)?.getChildAt(0) as? KeyView ?: return
        val thirdRowKey = (getChildAt(2) as? ViewGroup)?.getChildAt(0) as? KeyView ?: return
        val me = IntArray(2).also { getLocationInWindow(it) }
        val a = IntArray(2).also { firstRowKey.getLocationInWindow(it) }
        val b = IntArray(2).also { thirdRowKey.getLocationInWindow(it) }
        val left = a[0] - me[0] + firstRowKey.hMargin
        val top = a[1] - me[1] + firstRowKey.vMargin
        val right = a[0] - me[0] + firstRowKey.width - firstRowKey.hMargin
        val bottom = b[1] - me[1] + thirdRowKey.height - thirdRowKey.vMargin
        if (right <= left || bottom <= top) return
        stripRect.set(left, top, right, bottom)
        val lp = LayoutParams(right - left, bottom - top).apply {
            topToTop = LayoutParams.PARENT_ID
            startToStart = LayoutParams.PARENT_ID
            leftMargin = left
            topMargin = top
        }
        if (strip.parent == null) addView(strip, lp) else strip.layoutParams = lp
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed || strip.parent == null) post { layoutStrip() }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            stripTouch = strip.parent != null && stripRect.contains(ev.x.toInt(), ev.y.toInt())
        }
        if (stripTouch) {
            // hand the whole gesture to the strip: drag scrolls, tap types
            val e = MotionEvent.obtain(ev)
            e.offsetLocation(-stripRect.left.toFloat(), -stripRect.top.toFloat())
            strip.dispatchTouchEvent(e)
            e.recycle()
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL)
                stripTouch = false
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    @SuppressLint("MissingSuperCall")
    override fun onPopupAction(action: PopupAction) {
        // leave empty on purpose to disable popup in NumberKeyboard
    }

}