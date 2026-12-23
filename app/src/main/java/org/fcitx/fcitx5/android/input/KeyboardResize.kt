/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 直接在键盘上拖着调大小。
 *
 * 盖在键盘上的一层：上边的拖柄改高度，下边的拖柄改离屏幕底部的距离，一边拖一边生效。
 * 改的就是「键盘大小」设置页里那两项，横屏、竖屏各记各的。
 */
package org.fcitx.fcitx5.android.input

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.Theme
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor", "ClickableViewAccessibility", "SetTextI18n")
class KeyboardResize(
    context: Context,
    theme: Theme,
    private val heightPref: ManagedPreference.PInt,
    /** 悬浮键盘没有「离底部多远」，传 null */
    private val bottomPref: ManagedPreference.PInt?,
    /** 某个百分比对应多少像素 */
    private val heightPx: (Int) -> Int,
    /** 键区最高能到多少像素，再高就挡住输入框了 */
    private val maxHeightPx: Int,
    private val onDone: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).roundToInt()

    private val value = TextView(context).apply {
        setTextColor(theme.keyTextColor)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
        gravity = Gravity.CENTER
    }

    init {
        id = View.generateViewId()
        // 底下的按键隐约看得见，拖的时候好比较大小
        setBackgroundColor(ColorUtils.setAlphaComponent(theme.backgroundColor, 0xB4))
        isClickable = true

        val accent = theme.genericActiveBackgroundColor
        fun grip() = View(context).apply {
            background = GradientDrawable().apply {
                setColor(accent)
                cornerRadius = dp(3f).toFloat()
            }
        }
        fun band(label: String, edge: Int, onDrag: (start: Int, up: Float) -> Unit, start: () -> Int) = FrameLayout(context).apply {
            contentDescription = label
            // 拖柄贴着边，不压住图标和按键；能按住的范围比它大得多
            addView(grip(), LayoutParams(dp(56f), dp(6f), edge or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(5f)
                bottomMargin = dp(5f)
            })
            var downY = 0f
            var from = 0
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downY = ev.rawY
                        from = start()
                        InputFeedbacks.hapticFeedback(v)
                    }
                    MotionEvent.ACTION_MOVE -> onDrag(from, downY - ev.rawY)
                }
                true
            }
        }
        addView(
            band("上下拖动改高度", Gravity.TOP, { from, up -> setHeight(from, up) }) { heightPref.getValue() },
            LayoutParams(LayoutParams.MATCH_PARENT, dp(BAND_DP), Gravity.TOP)
        )
        bottomPref?.let { pref ->
            addView(
                band("上下拖动改离底部的距离", Gravity.BOTTOM, { from, up -> set(pref, (from + up / density).roundToInt().coerceIn(0, MAX_BOTTOM_DP)) }) { pref.getValue() },
                LayoutParams(LayoutParams.MATCH_PARENT, dp(BAND_DP), Gravity.BOTTOM)
            )
        }

        fun button(text: String, filled: Boolean, onClick: () -> Unit) = TextView(context).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            setTextColor(if (filled) theme.genericActiveForegroundColor else theme.keyTextColor)
            background = GradientDrawable().apply {
                setColor(if (filled) accent else theme.keyBackgroundColor)
                cornerRadius = dp(20f).toFloat()
            }
            setPadding(dp(20f), 0, dp(20f), 0)
            setOnClickListener {
                InputFeedbacks.hapticFeedback(it)
                onClick()
            }
        }
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            addView(button("恢复默认", false) {
                set(heightPref, heightPref.defaultValue)
                bottomPref?.let { set(it, it.defaultValue) }
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(40f)))
            addView(button("完成", true, onDone), LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(40f)).apply { marginStart = dp(12f) })
        }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(theme.backgroundColor)
                cornerRadius = dp(24f).toFloat()
            }
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            addView(value)
            addView(row, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) })
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        showValue()
    }

    private fun setHeight(from: Int, up: Float) {
        val target = (heightPx(from) + up).coerceAtMost(maxHeightPx.toFloat())
        set(heightPref, percentFor(target.roundToInt(), heightPref.defaultValue * 2 / 3, MAX_PERCENT, heightPx))
    }

    private fun set(pref: ManagedPreference.PInt, v: Int) {
        if (pref.getValue() == v) return
        pref.setValue(v)
        showValue()
    }

    private fun showValue() {
        value.text = "高度 ${heightPref.getValue()}%" + (bottomPref?.let { "　离底部 ${it.getValue()}" } ?: "")
    }

    companion object {
        private const val BAND_DP = 48f
        private const val MAX_BOTTOM_DP = 100
        private const val MAX_PERCENT = 90

        /** 设置页里点了「拖动调整」：键盘下次弹出来就进入调整 */
        @Volatile
        var requested = false

        /** 高度最接近 [target] 像素的百分比。高度随百分比只增不减 */
        internal fun percentFor(target: Int, min: Int, max: Int, heightPx: (Int) -> Int): Int {
            var lo = min
            var hi = max
            while (lo < hi) {
                val mid = (lo + hi) / 2
                if (heightPx(mid) >= target) hi = mid else lo = mid + 1
            }
            return if (lo > min && target - heightPx(lo - 1) < heightPx(lo) - target) lo - 1 else lo
        }
    }
}
