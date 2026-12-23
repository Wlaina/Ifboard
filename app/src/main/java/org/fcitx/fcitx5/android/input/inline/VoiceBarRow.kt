/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 语音条中间那一行。「正在听取…」和说出来的话始终在整条菜单栏的正中间，
 * 不管左边的方案标签有多长；话长到正中间放不下时才靠着标签往右写。
 */
package org.fcitx.fcitx5.android.input.inline

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import splitties.dimensions.dp
import kotlin.math.ceil

/** @param sample 标签最多只能长到不挡着这句话居中 */
@SuppressLint("ViewConstructor")
class VoiceBarRow(ctx: Context, private val chip: View, private val text: TextView, private val sample: String) : ViewGroup(ctx) {
    private val start = ctx.dp(44)
    private val end = ctx.dp(52)
    private val gap = ctx.dp(8)

    /** 菜单栏正中间相对这一行正中间的偏移 */
    var shift = 0
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    init {
        addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(text, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val cap = chipRoom(w / 2 + shift, ceil(text.paint.measureText(sample)).toInt(), start, gap)
        // 悬浮小键盘上太窄：标签让开，字还是要在中间
        val chipWidth = if (cap < context.dp(52)) 0 else cap
        if (chip.visibility != GONE) chip.measure(
            MeasureSpec.makeMeasureSpec(chipWidth, if (chipWidth == 0) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST)
        )
        text.measure(
            MeasureSpec.makeMeasureSpec((w - end - textStart()).coerceAtLeast(0), MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        )
        setMeasuredDimension(w, h)
    }

    private fun textStart() = if (chip.visibility == GONE || chip.measuredWidth == 0) start else start + chip.measuredWidth + gap

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val h = b - t
        if (chip.visibility != GONE) {
            val top = (h - chip.measuredHeight) / 2
            chip.layout(start, top, start + chip.measuredWidth, top + chip.measuredHeight)
        }
        val x = textLeft(r - l, (r - l) / 2 + shift, text.measuredWidth, textStart(), end)
        text.layout(x, 0, x + text.measuredWidth, h)
    }

    companion object {
        /** 标签最宽能到多少，[sample] 宽的字才能居中 */
        fun chipRoom(center: Int, sample: Int, start: Int, gap: Int) = (center - sample / 2 - gap - start).coerceAtLeast(0)

        /** 尽量居中；左边碰到 [from] 就不再往左，右边留出 [end] */
        fun textLeft(width: Int, center: Int, textWidth: Int, from: Int, end: Int) =
            (center - textWidth / 2).coerceAtMost(width - end - textWidth).coerceAtLeast(from)
    }
}
