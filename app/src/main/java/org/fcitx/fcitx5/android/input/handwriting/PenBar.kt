/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写笔：键盘没打开时浮着的小工具条。候选、退格、回车、表情、打开键盘，按住左边可以拖走。
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Region
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.content.edit
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import splitties.dimensions.dp
import kotlin.math.max
import kotlin.math.min

@SuppressLint("ViewConstructor")
class PenBar(ctx: Context, private val theme: Theme, private val actions: Actions) : FrameLayout(ctx) {

    interface Actions {
        fun pick(i: Int)
        fun undo()
        fun backspace()
        fun enter()
        fun emoji()
        fun keyboard()
        /** 工具条换了位置或大小，能点的区域要重算 */
        fun moved()
    }

    private val hapticOnRepeat by AppPrefs.getInstance().keyboard.hapticOnRepeat

    private val candidates = InkBar(ctx, theme) { actions.pick(it) }

    private fun tool(icon: Int, label: String, onClick: () -> Unit) = ToolButton(context, icon, theme).apply {
        contentDescription = label
        setOnClickListener { onClick() }
    }

    /** 笔势难免画错。有候选时让位给候选 */
    private val undo = tool(R.drawable.ic_gb_undo, "撤销") { actions.undo() }

    private val pill = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // 有的主题面板是半透明的，浮在别的应用上要看得清
        background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(theme.popupBackgroundColor or 0xff000000.toInt())
        }
        elevation = dp(6).toFloat()
        clipToOutline = true
        setPadding(dp(4), 0, dp(4), 0)
        isClickable = true
    }

    init {
        clipChildren = false
        clipToPadding = false
        val handle = ToolButton(ctx, R.drawable.ic_baseline_drag_handle_24, theme).apply {
            rotation = 90f
            contentDescription = "拖动工具条"
            alpha = .55f
        }
        val size = { w: Int -> LinearLayout.LayoutParams(dp(w), dp(44)) }
        pill.addView(handle, size(32))
        pill.addView(candidates, size(0))
        pill.addView(undo, size(44))
        pill.addView(tool(R.drawable.ic_gb_backspace, "退格") { actions.backspace() }.apply {
            repeatEnabled = true
            onRepeatListener = {
                actions.backspace()
                if (hapticOnRepeat) InputFeedbacks.hapticFeedback(it)
            }
        }, size(44))
        pill.addView(tool(R.drawable.ic_baseline_keyboard_return_24, "回车") { actions.enter() }, size(44))
        pill.addView(tool(R.drawable.ic_gb_sentiment_satisfied, "表情") { actions.emoji() }, size(44))
        pill.addView(tool(R.drawable.ic_baseline_keyboard_24, "打开键盘") { actions.keyboard() }, size(44))
        candidates.isVisible = false
        addView(pill, LayoutParams(-2, dp(48)))
        drag(handle)
        pill.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) post { place() } }
    }

    private val sp get() = PreferenceManager.getDefaultSharedPreferences(context)

    /** 正在写的地方（这个视图里的高度），工具条别盖住它；-1 是不用管 */
    private var writingAt = -1f

    /** 开始写了。已经露面、又没挡着，就不乱动 */
    fun showNear(y: Float) {
        val fresh = !isVisible
        isVisible = true
        // 刚露面时还没排好位置，等排好再看挡没挡着
        post {
            val blocking = y >= 0 && y in pill.y - dp(24)..pill.y + pill.height + dp(24)
            if (fresh || blocking || pill.width == 0) {
                writingAt = y
                place()
            }
        }
    }

    /** 本来要放在 [y]，会盖住正在写的那行就挪到它下面，下面放不下就挪到上面 */
    private fun dodge(y: Float): Float {
        val w = writingAt
        if (w < 0 || w < y - dp(32) || w > y + pill.height + dp(32)) return y
        val below = w + dp(48)
        return if (below + pill.height < height - safe().bottom - dp(8)) below else w - dp(56) - pill.height
    }

    fun show(list: List<String>) {
        candidates.isVisible = list.isNotEmpty()
        undo.isVisible = list.isEmpty()
        candidates.show(list)
        if (list.isEmpty()) return
        // 能放下就多放几个
        val rest = dp(32 + 44 * 4 + 8 + 16)
        candidates.updateWidth(min(dp(320), max(dp(120), width - rest)))
    }

    private fun View.updateWidth(w: Int) {
        if (layoutParams.width != w) layoutParams = layoutParams.apply { width = w }
    }

    private fun safe(): Insets = ViewCompat.getRootWindowInsets(this)
        ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()) ?: Insets.NONE

    private fun move(x: Float, y: Float) {
        val s = safe()
        val m = dp(8).toFloat()
        val maxX = width - s.right - pill.width - m
        val maxY = height - s.bottom - pill.height - m
        pill.x = x.coerceIn(min(s.left + m, maxX), max(s.left + m, maxX))
        pill.y = y.coerceIn(min(s.top + m, maxY), max(s.top + m, maxY))
    }

    /** 拖过就放回上次的地方，没拖过放在底部中间 */
    private fun place() {
        if (width == 0 || pill.width == 0) return
        val cx = sp.getFloat(PREF_X, -1f)
        if (cx >= 0) {
            move(cx * width - pill.width / 2f, dodge(sp.getFloat(PREF_Y, 1f) * height - pill.height / 2f))
        } else {
            move((width - pill.width) / 2f, dodge(height - safe().bottom - pill.height - dp(20f)))
        }
        actions.moved()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun drag(handle: View) {
        var dx = 0f
        var dy = 0f
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dx = pill.x - e.rawX
                    dy = pill.y - e.rawY
                }
                MotionEvent.ACTION_MOVE -> move(e.rawX + dx, e.rawY + dy)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    writingAt = -1f
                    sp.edit {
                        putFloat(PREF_X, (pill.x + pill.width / 2f) / width)
                        putFloat(PREF_Y, (pill.y + pill.height / 2f) / height)
                    }
                    actions.moved()
                }
            }
            true
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        writingAt = -1f
        post { place() }
    }

    private val at = IntArray(2)

    fun collect(region: Region) {
        pill.getLocationInWindow(at)
        region.op(at[0], at[1], at[0] + pill.width, at[1] + pill.height, Region.Op.UNION)
    }

    fun covers(rawX: Float, rawY: Float): Boolean {
        if (!isShown) return false
        pill.getLocationOnScreen(at)
        return rawX >= at[0] && rawY >= at[1] && rawX < at[0] + pill.width && rawY < at[1] + pill.height
    }

    companion object {
        private const val PREF_X = "ifb_pen_bar_x"
        private const val PREF_Y = "ifb_pen_bar_y"
    }
}
