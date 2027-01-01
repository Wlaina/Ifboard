/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 自己调主色 —— 上面选浓淡明暗，下面选色相，也可以直接填色号
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.widget.doAfterTextChanged
import org.fcitx.fcitx5.android.ui.common.AppAccent
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm

object AccentPicker {

    /** @return 写得不对时为 null。前面的 # 可有可无 */
    internal fun parse(text: String): Int? =
        text.trim().removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)?.let { it or (0xff shl 24) }

    internal fun format(color: Int) = "#%06X".format(color and 0xffffff)

    fun show(ctx: Context, start: Int, onPicked: (Int) -> Unit) {
        val p = WarmPaperUi.palette(ctx)
        val dark = WarmPaperUi.isDark(ctx)
        fun dp(v: Float) = WarmPaperUi.dp(ctx, v)
        var color = start or (0xff shl 24)

        val field = ColorField(ctx)
        val sample = TextView(ctx).apply {
            text = "按钮"
            gravity = Gravity.CENTER
            setPadding(dp(18f), dp(8f), dp(18f), dp(8f))
        }
        val switch = SwitchCompat(ctx).apply {
            isChecked = true
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val hex = EditText(ctx).apply {
            isSingleLine = true
            textSize = 15.5f
            gravity = Gravity.CENTER
            contentDescription = "色号"
            hint = "#CC785C"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(7))
            setTextColor(p.text)
            setHintTextColor(p.muted)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = GradientDrawable().apply {
                cornerRadius = WarmPaperUi.dpf(ctx, 8f)
                setColor(p.cardBg)
                setStroke(dp(1f), p.borderStrong)
            }
        }
        fun preview() {
            val t = AppAccent.tonesOf(color, dark)
            sample.background = WarmPaperUi.pillDrawable(ctx, t.fill)
            sample.setTextColor(t.on)
            WarmPaperUi.tintSwitch(switch, t.fill, t.on)
        }

        var typing = false
        field.onChange = {
            color = it
            hex.error = null
            typing = true
            hex.setText(format(it))
            typing = false
            preview()
        }
        hex.doAfterTextChanged {
            if (typing) return@doAfterTextChanged
            val c = parse(it.toString()) ?: return@doAfterTextChanged
            color = c
            field.setColor(c)
            preview()
        }
        field.setColor(color)
        typing = true
        hex.setText(format(color))
        typing = false
        preview()

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(sample)
            addView(switch, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(14f) })
            addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            addView(hex, LinearLayout.LayoutParams(dp(112f), -2))
        }
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24f), dp(16f), dp(24f), dp(4f))
            addView(field, LinearLayout.LayoutParams(-1, dp(236f)))
            addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16f) })
        }
        AlertDialog.Builder(ctx)
            .setTitle("自定义颜色")
            .setView(content)
            .setPositiveButton("用这个颜色") { _, _ -> onPicked(color) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .showWarm()
    }

    /** 上面一块横向浓淡、纵向明暗，下面一条色相 */
    private class ColorField(context: Context) : View(context) {
        var onChange: ((Int) -> Unit)? = null

        private val hsv = floatArrayOf(0f, 0f, 0f)
        private fun dp(v: Float) = WarmPaperUi.dpf(context, v)
        private val box = RectF()
        private val bar = RectF()
        private val satPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val valPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val huePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(3f)
            color = Color.WHITE
            setShadowLayer(dp(2f), 0f, 0f, 0x66000000)
        }
        private var onBar = false

        init {
            contentDescription = "选择颜色或输入色号"
        }

        fun setColor(color: Int) {
            val old = hsv[0]
            Color.colorToHSV(color, hsv)
            // 黑白灰没有色相，留着原来的，不让滑块跳到红色
            if (hsv[1] == 0f || hsv[2] == 0f) hsv[0] = old
            shadeBox()
            invalidate()
        }

        private fun shadeBox() {
            if (box.isEmpty) return
            satPaint.shader = LinearGradient(
                box.left, 0f, box.right, 0f, Color.WHITE, Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)), Shader.TileMode.CLAMP
            )
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            bar.set(0f, h - dp(28f), w.toFloat(), h.toFloat())
            box.set(0f, 0f, w.toFloat(), bar.top - dp(16f))
            valPaint.shader = LinearGradient(0f, box.top, 0f, box.bottom, 0, 0xff shl 24, Shader.TileMode.CLAMP)
            val r = bar.height() / 2
            huePaint.shader = LinearGradient(
                bar.left + r, 0f, bar.right - r, 0f,
                IntArray(7) { Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f)) }, null, Shader.TileMode.CLAMP
            )
            shadeBox()
        }

        override fun onDraw(canvas: Canvas) {
            val r = dp(12f)
            canvas.drawRoundRect(box, r, r, satPaint)
            canvas.drawRoundRect(box, r, r, valPaint)
            val half = bar.height() / 2
            canvas.drawRoundRect(bar, half, half, huePaint)
            val knob = dp(11f)
            val x = (box.left + box.width() * hsv[1]).coerceIn(box.left + knob, box.right - knob)
            val y = (box.top + box.height() * (1 - hsv[2])).coerceIn(box.top + knob, box.bottom - knob)
            knobPaint.color = Color.HSVToColor(hsv)
            canvas.drawCircle(x, y, knob, knobPaint)
            canvas.drawCircle(x, y, knob - ringPaint.strokeWidth / 2, ringPaint)
            val hx = bar.left + half + (bar.width() - 2 * half) * hsv[0] / 360f
            knobPaint.color = Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f))
            canvas.drawCircle(hx, bar.centerY(), half, knobPaint)
            canvas.drawCircle(hx, bar.centerY(), half - ringPaint.strokeWidth / 2, ringPaint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    onBar = event.y > (box.bottom + bar.top) / 2
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {}
                else -> return true
            }
            if (onBar) {
                val half = bar.height() / 2
                hsv[0] = ((event.x - bar.left - half) / (bar.width() - 2 * half)).coerceIn(0f, 1f) * 360f
                shadeBox()
            } else {
                hsv[1] = ((event.x - box.left) / box.width()).coerceIn(0f, 1f)
                hsv[2] = 1 - ((event.y - box.top) / box.height()).coerceIn(0f, 1f)
            }
            invalidate()
            onChange?.invoke(Color.HSVToColor(hsv))
            return true
        }
    }
}
