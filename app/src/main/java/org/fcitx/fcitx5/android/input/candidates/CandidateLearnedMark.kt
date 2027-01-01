/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 候选词已学习标记（关闭 / 点 / 笔）及 Rime Lua 哨兵字符解析与绘制。
 */
package org.fcitx.fcitx5.android.input.candidates

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.style.ReplacementSpan
import androidx.core.content.ContextCompat
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import kotlin.math.roundToInt

enum class CandidateLearnedMark(override val stringRes: Int) : ManagedPreferenceEnum {
    Off(R.string.ifb_learned_mark_off),
    Dot(R.string.ifb_learned_mark_dot),
    Pen(R.string.ifb_learned_mark_pen);

    companion object {
        /** 私有区不可见哨兵字符（与 ifb_learn.lua 的 "\238\128\129" 一致） */
        const val SENTINEL: Char = '\uE001'
        const val SENTINEL_STR: String = "\uE001"

        fun isMarked(comment: String): Boolean = comment.indexOf(SENTINEL) >= 0

        /** 去掉 comment 中的哨兵，避免界面漏出不可见/豆腐块字符 */
        fun strip(comment: String): String =
            if (comment.indexOf(SENTINEL) < 0) comment else comment.replace(SENTINEL_STR, "")

        /** 给 comment 附带已学习哨兵（幂等） */
        fun attach(comment: String): String =
            if (isMarked(comment)) comment else comment + SENTINEL_STR

        /** 创建紧贴候选词末尾绘制的小点或小笔 Span；[style] 为 Off 时返回 null */
        fun createSpan(
            ctx: Context,
            style: CandidateLearnedMark,
            color: Int,
            textSizePx: Float
        ): ReplacementSpan? = when (style) {
            Off -> null
            Dot -> DotBadgeSpan(color, textSizePx)
            Pen -> PenBadgeSpan(ctx, color, textSizePx)
        }
    }

    private class DotBadgeSpan(color: Int, textSizePx: Float) : ReplacementSpan() {
        private val radius = (textSizePx * 0.11f).coerceIn(2.5f, 7f)
        private val gap = (textSizePx * 0.14f).coerceAtLeast(2f)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = withAlpha(color, 0.78f)
            style = Paint.Style.FILL
        }

        override fun getSize(
            paint: Paint,
            text: CharSequence?,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?
        ): Int = (gap + radius * 2f).roundToInt()

        override fun draw(
            canvas: Canvas,
            text: CharSequence?,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint
        ) {
            val fm = paint.fontMetrics
            val cx = x + gap + radius
            // 摆在文字右上角偏上位置，不喧宾夺主
            val cy = y + fm.ascent * 0.62f
            canvas.drawCircle(cx, cy, radius, this.paint)
        }
    }

    private class PenBadgeSpan(ctx: Context, color: Int, textSizePx: Float) : ReplacementSpan() {
        private val iconSize = (textSizePx * 0.52f).roundToInt().coerceAtLeast(10)
        private val gap = (textSizePx * 0.12f).roundToInt().coerceAtLeast(2)
        private val drawable: Drawable? = ContextCompat.getDrawable(ctx, R.drawable.ic_baseline_edit_24)
            ?.mutate()
            ?.apply {
                setTint(withAlpha(color, 0.78f))
                setBounds(0, 0, iconSize, iconSize)
            }

        override fun getSize(
            paint: Paint,
            text: CharSequence?,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?
        ): Int = if (drawable == null) 0 else gap + iconSize

        override fun draw(
            canvas: Canvas,
            text: CharSequence?,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint
        ) {
            val d = drawable ?: return
            val fm = paint.fontMetrics
            val midY = y + (fm.ascent + fm.descent) * 0.5f
            val dy = (midY - iconSize * 0.55f).roundToInt()
            canvas.save()
            canvas.translate(x + gap, dy.toFloat())
            d.draw(canvas)
            canvas.restore()
        }
    }
}

private fun withAlpha(color: Int, factor: Float): Int {
    val a = (Color.alpha(color) * factor).roundToInt().coerceIn(0, 255)
    return (color and 0x00FFFFFF) or (a shl 24)
}
