/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写：候选条。
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.utils.rippleDrawable
import splitties.dimensions.dp

@SuppressLint("ViewConstructor")
class InkBar(ctx: Context, private val theme: Theme, private val onPick: (Int) -> Unit) : FrameLayout(ctx) {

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
    private val hint = TextView(ctx).apply {
        textSize = 15f
        gravity = Gravity.CENTER_VERTICAL
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(theme.candidateCommentColor)
        setPadding(dp(8), 0, dp(8), 0)
    }

    init {
        addView(hint, LayoutParams(-1, -1))
        addView(scroll, LayoutParams(-1, -1))
    }

    /** 没有候选时显示的话 */
    fun setHint(text: String) {
        hint.text = text
    }

    fun show(list: List<String>) {
        hint.isVisible = list.isEmpty()
        scroll.isVisible = list.isNotEmpty()
        while (row.childCount > list.size) row.removeViewAt(row.childCount - 1)
        list.forEachIndexed { i, text ->
            val chip = row.getChildAt(i) as TextView? ?: chip(i).also { row.addView(it, LinearLayout.LayoutParams(-2, -1)) }
            chip.text = text
        }
        scroll.scrollTo(0, 0)
    }

    private fun chip(i: Int) = TextView(context).apply {
        textSize = 20f
        gravity = Gravity.CENTER
        isSingleLine = true
        minWidth = dp(44)
        setPadding(dp(12), 0, dp(12), 0)
        setTextColor(theme.candidateTextColor)
        background = rippleDrawable(theme.keyPressHighlightColor)
        setOnClickListener {
            InputFeedbacks.hapticFeedback(it)
            onPick(i)
        }
    }
}
