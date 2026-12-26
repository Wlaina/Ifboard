/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 按住空格或麦克风说话。松开上屏，往上滑再松开就取消；说话时字母区盖一张小卡片，声波跟着声音动。
 */
package org.fcitx.fcitx5.android.input.inline

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.keyboard.GboardFont
import splitties.dimensions.dp
import kotlin.math.PI
import kotlin.math.sin

/** 空格键、麦克风按住以后的几件事，由 [org.fcitx.fcitx5.android.input.InputView] 实现 */
interface HoldVoice {
    /**
     * @param fromBar 按的是菜单栏上的麦克风
     * @return 真的开始按住说话了；false 表示不用管后面的手指动作
     */
    fun start(fromBar: Boolean = false): Boolean
    /** 手指离按着的那个键的上沿有多高（像素，在键里面是负数） */
    fun move(above: Float)
    fun end()
}

@SuppressLint("ViewConstructor")
class HoldVoiceCard(ctx: Context, theme: Theme) : FrameLayout(ctx) {
    private val base = ColorUtils.compositeColors(theme.keyBackgroundColor, ColorUtils.setAlphaComponent(theme.backgroundColor, 255))
    private val accent = theme.genericActiveBackgroundColor
    private val textColor = theme.keyTextColor
    private val card = GradientDrawable().apply {
        cornerRadius = ctx.dp(20).toFloat()
        setColor(base)
    }

    private val label = TextView(ctx).apply {
        textSize = 16f
        gravity = Gravity.CENTER
        setTextColor(textColor)
        GboardFont.get(ctx)?.let { typeface = it }
    }
    private val hint = TextView(ctx).apply {
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(textColor)
        alpha = 0.65f
        GboardFont.get(ctx)?.let { typeface = it }
    }
    private val wave = Wave(ctx)

    var cancelling = false
        private set

    init {
        background = card
        elevation = ctx.dp(2).toFloat()
        isClickable = true
        visibility = View.GONE
        addView(android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(wave, android.widget.LinearLayout.LayoutParams(ctx.dp(168), 0, 1f).apply {
                topMargin = ctx.dp(8)
                bottomMargin = ctx.dp(4)
            })
            addView(label)
            addView(hint, android.widget.LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = ctx.dp(2)
                bottomMargin = ctx.dp(10)
            })
        }, LayoutParams(-1, -1))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    fun show() {
        paint(cancel = false)
        wave.level = 0f
        animate().cancel()
        visibility = View.VISIBLE
        alpha = 0f
        scaleX = 0.94f; scaleY = 0.94f
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(170).setInterpolator(DecelerateInterpolator()).start()
    }

    /** 取消时往上飘走，上屏时原地收起 */
    fun hide() {
        if (visibility != View.VISIBLE) return
        animate().cancel()
        animate().alpha(0f).translationY(if (cancelling) -dp(18).toFloat() else 0f).setDuration(140).withEndAction {
            visibility = View.GONE
            translationY = 0f
        }.start()
    }

    fun level(v: Float) { wave.level = (v / 10f).coerceIn(0f, 1f) }

    /** @return 状态变了 */
    fun setCancelling(on: Boolean): Boolean {
        if (on == cancelling) return false
        paint(on)
        return true
    }

    private fun paint(cancel: Boolean) {
        cancelling = cancel
        label.setText(if (cancel) R.string.ifb_hold_voice_cancel else R.string.ifb_hold_voice_release)
        hint.setText(if (cancel) R.string.ifb_hold_voice_back else R.string.ifb_hold_voice_up)
        card.setColor(if (cancel) ColorUtils.blendARGB(base, CancelColor, 0.18f) else base)
        wave.color = if (cancel) CancelColor else accent
    }

    /** 一排圆头竖条。只在显示时一帧帧画，藏起来就停 */
    private inner class Wave(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        private var shown = 0f
        var level = 0f
        var color: Int
            get() = paint.color
            set(v) { paint.color = v; invalidate() }

        override fun onDraw(canvas: Canvas) {
            // 变大跟得快，变小慢慢落
            shown += (level - shown) * if (level > shown) 0.35f else 0.10f
            val t = android.os.SystemClock.uptimeMillis() / 1000f
            val step = width / Bars.toFloat()
            paint.strokeWidth = step * 0.46f
            val most = height / 2f - paint.strokeWidth
            for (i in 0 until Bars) {
                val x = step * (i + 0.5f)
                // 中间高、两头低
                val bell = sin(PI * (i + 0.5) / Bars).toFloat()
                val sway = 0.5f + 0.5f * sin(t * 6.5f + i * 0.85f) * sin(t * 3.1f + i * 1.7f)
                val h = (most * bell * (0.05f + shown * (0.35f + 0.65f * sway))).coerceAtLeast(paint.strokeWidth * 0.05f)
                canvas.drawLine(x, height / 2f - h, x, height / 2f + h, paint)
            }
            if (this@HoldVoiceCard.visibility == VISIBLE && isAttachedToWindow) postInvalidateOnAnimation()
        }
    }

    private companion object {
        const val Bars = 21
        const val CancelColor = 0xFFD9544D.toInt()
    }
}
