/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 自动联想的候选条，盖在菜单栏上。点一下上屏，长按可以不再显示，右边的叉收起。
 */
package org.fcitx.fcitx5.android.input.predict

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.ifboard.predict.NextWords
import org.fcitx.fcitx5.android.input.keyboard.GboardFont
import org.fcitx.fcitx5.android.utils.rippleDrawable
import splitties.dimensions.dp

@SuppressLint("ViewConstructor")
class PredictBar(
    ctx: Context,
    private val theme: Theme,
    private val onPick: (NextWords.Suggestion) -> Unit,
    private val onLongPress: (NextWords.Suggestion, View) -> Unit,
    onClose: () -> Unit
) : FrameLayout(ctx) {

    private val row = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val scroll = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        isFillViewport = true
        addView(row, LayoutParams(-2, -1))
    }

    init {
        isClickable = true
        addView(scroll, LayoutParams(-1, -1).apply { marginStart = dp(4); marginEnd = dp(44) })
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_gb_close)
            imageTintList = ColorStateList.valueOf(theme.altKeyTextColor)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val p = dp(13); setPadding(p, p, p, p)
            background = rippleDrawable(theme.keyPressHighlightColor)
            contentDescription = "收起联想"
            setOnClickListener { onClose() }
        }, LayoutParams(dp(44), -1, Gravity.END))
    }

    private var list: List<NextWords.Suggestion> = emptyList()

    fun show(items: List<NextWords.Suggestion>) {
        list = items
        while (row.childCount > items.size) row.removeViewAt(row.childCount - 1)
        items.forEachIndexed { i, s ->
            val chip = row.getChildAt(i) as TextView? ?: chip(i).also { row.addView(it, LinearLayout.LayoutParams(-2, -1)) }
            chip.text = s.word
        }
        scroll.scrollTo(0, 0)
    }

    /** 去掉一个，别的留着；一个都不剩时返回 false */
    fun drop(s: NextWords.Suggestion): Boolean {
        show(list.filter { it.word != s.word })
        return list.isNotEmpty()
    }

    private fun chip(i: Int) = TextView(context).apply {
        textSize = 18f
        gravity = Gravity.CENTER
        isSingleLine = true
        minWidth = dp(44)
        setPadding(dp(12), 0, dp(12), 0)
        // 比正在打的候选淡一点，看得出只是猜的
        setTextColor(theme.candidateTextColor)
        alpha = 0.78f
        GboardFont.get(context)?.let { typeface = it }
        background = rippleDrawable(theme.keyPressHighlightColor)
        setOnClickListener { v ->
            InputFeedbacks.hapticFeedback(v)
            list.getOrNull(i)?.let(onPick)
        }
        setOnLongClickListener { v ->
            list.getOrNull(i)?.let { onLongPress(it, v) }
            true
        }
    }
}
