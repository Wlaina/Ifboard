/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 和键盘有关的设置页右下角的「试打」：点一下弹出键盘，边改边看
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import java.util.WeakHashMap
import kotlin.math.abs

@SuppressLint("ViewConstructor", "SetTextI18n")
class TryKeyboardBar(
    private val activity: Activity,
    private val scrollTarget: View? = null
) : LinearLayout(activity) {

    private val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private val p = WarmPaperUi.palette(activity)

    /** 用户想让键盘开着：中途弹了选项框，关掉以后要接着弹出来 */
    private var wanted = false
    private var seen = false

    private val field = EditText(activity).apply {
        hint = "试打"
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        isSingleLine = true
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(p.text)
        setHintTextColor(p.muted)
        setPadding(dp(18f), 0, dp(18f), 0)
        background = GradientDrawable().apply {
            cornerRadius = dp(24f).toFloat()
            setColor(p.surface)
            setStroke(maxOf(1, dp(1f)), p.borderStrong)
        }
        elevation = dp(3f).toFloat()
        isVisible = false
    }

    private val button = TextView(activity).apply {
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = WarmPaperUi.MEDIUM
        setPadding(dp(22f), 0, dp(22f), 0)
        elevation = dp(3f).toFloat()
        WarmPaperUi.pressScale(this, 0.96f)
        setOnClickListener { if (wanted) close() else open() }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        clipToPadding = false
        // 留出阴影的位置
        setPadding(0, dp(SHADOW_DP), 0, dp(SHADOW_DP))
        addView(field, LayoutParams(0, dp(48f), 1f).apply { marginEnd = dp(8f) })
        addView(button, LayoutParams(-2, dp(48f)))
        render()
    }

    private fun dp(v: Float) = WarmPaperUi.dp(activity, v)

    private fun render() {
        button.text = if (wanted) "收起" else "试打"
        button.setTextColor(if (wanted) p.surface else p.onBrand)
        button.background = WarmPaperUi.pillRipple(activity, if (wanted) p.textSecondary else p.brand)
        field.isVisible = wanted
    }

    private fun open() {
        if (!org.fcitx.fcitx5.android.utils.InputMethodUtil.isSelected()) {
            Toast.makeText(activity, "请先切换至 Ifboard", Toast.LENGTH_SHORT).show()
            return
        }
        wanted = true
        seen = false
        render()
        show()
    }

    private fun show() {
        field.requestFocus()
        field.post { if (wanted) imm.showSoftInput(field, 0) }
    }

    fun close() {
        if (!wanted) return
        wanted = false
        imm.hideSoftInputFromWindow(windowToken, 0)
        field.clearFocus()
        field.setText("")
        render()
    }

    private val onWindowFocus = ViewTreeObserver.OnWindowFocusChangeListener { has ->
        if (has && wanted) {
            // 关掉选项框时键盘可能一直没收，那就不会再通知一次「弹出来了」
            seen = ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            show()
        }
    }

    private val isActive: Boolean
        get() = wanted && isAttachedToWindow && isShown && hasWindowFocus()

    private fun containsPoint(view: View, x: Float, y: Float): Boolean {
        if (!view.isShown) return false
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        val left = loc[0].toFloat()
        val top = loc[1].toFloat()
        return x >= left && x < left + view.width && y >= top && y < top + view.height
    }

    private fun containsControl(x: Float, y: Float): Boolean =
        containsPoint(field, x, y) || containsPoint(button, x, y)

    private fun canScrollAt(x: Float, y: Float): Boolean {
        val target = scrollTarget ?: return false
        return target.isAttachedToWindow &&
            (target.canScrollVertically(-1) || target.canScrollVertically(1)) &&
            containsPoint(target, x, y)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 键盘弹出时页面不整个往上推，自己让出位置，才能一边看键盘一边滚设置
        val use = users.getOrPut(activity) { intArrayOf(0, activity.window.attributes.softInputMode) }
        use[0]++
        sessions.getOrPut(activity) { TouchSession(activity) }.bars.add(this)
        activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        viewTreeObserver.addOnWindowFocusChangeListener(onWindowFocus)
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            lift(insets)
            insets
        }
        ViewCompat.requestApplyInsets(this)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnWindowFocusChangeListener(onWindowFocus)
        sessions[activity]?.let { session ->
            session.resetFor(this)
            session.bars.remove(this)
            if (session.bars.isEmpty()) sessions.remove(activity)
        }
        if (wanted) imm.hideSoftInputFromWindow(windowToken, 0)
        // 翻页时新的一页先来、旧的后走，最后一个走了才还原
        users[activity]?.let {
            if (--it[0] == 0) {
                activity.window.setSoftInputMode(it[1])
                users.remove(activity)
            }
        }
        super.onDetachedFromWindow()
    }

    private fun lift(insets: WindowInsetsCompat) {
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        val bars = maxOf(
            insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom,
            insets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures()).bottom
        )
        val shown = insets.isVisible(WindowInsetsCompat.Type.ime())
        if (shown) seen = true
        // 用返回键收起了键盘：按钮也回到「试打」。弹着选项框时窗口没有焦点，不算
        else if (wanted && seen && hasWindowFocus()) close()
        val bottom = maxOf(ime, bars) + dp(14f - SHADOW_DP)
        updateLayoutParams<FrameLayout.LayoutParams> { if (bottomMargin != bottom) bottomMargin = bottom }
    }

    private class TouchSession(activity: Activity) {
        val bars = mutableListOf<TryKeyboardBar>()
        private val gate = OutsideTouchGate(ViewConfiguration.get(activity).scaledTouchSlop.toFloat())
        private val location = IntArray(2)
        private var pendingDown: MotionEvent? = null
        private var target: TryKeyboardBar? = null
        private var scrollOffsetX = 0f
        private var scrollOffsetY = 0f

        fun resetFor(bar: TryKeyboardBar) {
            if (target === bar) {
                clearPending()
                target = null
                gate.reset()
            }
        }

        fun dispatch(ev: MotionEvent): Boolean {
            val action = ev.actionMasked
            val activeBar = if (action == MotionEvent.ACTION_DOWN) {
                clearPending()
                target = null
                bars.asReversed().firstOrNull { it.isActive }
            } else {
                target?.takeIf { it.isActive }
            }
            val inControls = action == MotionEvent.ACTION_DOWN && activeBar != null && activeBar.containsControl(ev.x, ev.y)
            val canScroll = action == MotionEvent.ACTION_DOWN && activeBar != null && !inControls && activeBar.canScrollAt(ev.x, ev.y)

            return when (gate.onTouch(action, ev.x, ev.y, activeBar != null, inControls, canScroll)) {
                OutsideTouchGate.Decision.ForwardSuper -> false
                OutsideTouchGate.Decision.BufferDown -> {
                    pendingDown = MotionEvent.obtain(ev)
                    target = activeBar
                    true
                }
                OutsideTouchGate.Decision.Consume -> {
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) target = null
                    true
                }
                OutsideTouchGate.Decision.CloseAndConsume -> {
                    clearPending()
                    target?.close()
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) target = null
                    true
                }
                OutsideTouchGate.Decision.DiscardAndConsume -> {
                    clearPending()
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) target = null
                    true
                }
                OutsideTouchGate.Decision.StartScroll -> {
                    val scrollView = target?.scrollTarget
                    val down = pendingDown
                    pendingDown = null
                    if (scrollView != null && scrollView.isAttachedToWindow && scrollView.isShown && down != null) {
                        scrollView.getLocationInWindow(location)
                        scrollOffsetX = -location[0].toFloat()
                        scrollOffsetY = -location[1].toFloat()
                        forwardToScroll(scrollView, down)
                        forwardToScroll(scrollView, ev)
                    } else {
                        target?.close()
                    }
                    down?.recycle()
                    true
                }
                OutsideTouchGate.Decision.ForwardScroll -> {
                    val scrollView = target?.scrollTarget
                    if (scrollView != null && scrollView.isAttachedToWindow && scrollView.isShown) {
                        forwardToScroll(scrollView, ev)
                    }
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) target = null
                    true
                }
            }
        }

        private fun forwardToScroll(view: View, ev: MotionEvent) {
            val copy = MotionEvent.obtain(ev)
            try {
                copy.offsetLocation(scrollOffsetX, scrollOffsetY)
                view.onTouchEvent(copy)
            } finally {
                copy.recycle()
            }
        }

        private fun clearPending() {
            pendingDown?.recycle()
            pendingDown = null
        }
    }

    companion object {
        /** 列表底下要多空出来的，免得最后一项被按钮挡住 */
        const val ROOM_DP = 62f
        private const val SHADOW_DP = 8f

        /** 这个窗口里有几页带着「试打」，和原来的键盘弹出方式 */
        private val users = WeakHashMap<Activity, IntArray>()

        /** 窗口内挂载的「试打」条及其触摸拦截状态 */
        private val sessions = WeakHashMap<Activity, TouchSession>()

        /** 在宿主 Activity 的 dispatchTouchEvent 中调用；返回 true 表示事件已拦截处理 */
        fun dispatchOutsideTouch(activity: Activity, ev: MotionEvent): Boolean =
            sessions[activity]?.dispatch(ev) == true
    }
}

/** 试打键盘打开时，判断窗口内的触摸是放行给试打控件、收起键盘并拦截，还是直接交给列表竖向滚动 */
internal class OutsideTouchGate(private val touchSlop: Float) {

    enum class Decision {
        ForwardSuper,
        BufferDown,
        Consume,
        CloseAndConsume,
        DiscardAndConsume,
        StartScroll,
        ForwardScroll
    }

    private enum class State {
        Idle,
        PassThrough,
        Pending,
        Scrolling,
        Consuming
    }

    private var state = State.Idle
    private var downX = 0f
    private var downY = 0f
    private var canScroll = false

    fun reset() {
        state = State.Idle
        canScroll = false
    }

    fun onTouch(
        action: Int,
        x: Float,
        y: Float,
        active: Boolean,
        inControls: Boolean,
        canScrollAtDown: Boolean
    ): Decision {
        if (action == MotionEvent.ACTION_DOWN) {
            return if (!active || inControls) {
                state = State.PassThrough
                canScroll = false
                Decision.ForwardSuper
            } else {
                state = State.Pending
                downX = x
                downY = y
                canScroll = canScrollAtDown
                Decision.BufferDown
            }
        }

        val end = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        return when (state) {
            State.Idle -> Decision.ForwardSuper
            State.PassThrough -> {
                if (end) reset()
                Decision.ForwardSuper
            }
            State.Pending -> when (action) {
                MotionEvent.ACTION_MOVE -> {
                    if (!active) {
                        state = State.Consuming
                        canScroll = false
                        Decision.DiscardAndConsume
                    } else {
                        val dx = abs(x - downX)
                        val dy = abs(y - downY)
                        if (dx <= touchSlop && dy <= touchSlop) {
                            Decision.Consume
                        } else if (canScroll && dy > dx) {
                            state = State.Scrolling
                            Decision.StartScroll
                        } else {
                            state = State.Consuming
                            canScroll = false
                            Decision.CloseAndConsume
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    state = State.Consuming
                    canScroll = false
                    if (active) Decision.CloseAndConsume else Decision.DiscardAndConsume
                }
                MotionEvent.ACTION_UP -> {
                    val wasActive = active
                    reset()
                    if (wasActive) Decision.CloseAndConsume else Decision.DiscardAndConsume
                }
                MotionEvent.ACTION_CANCEL -> {
                    reset()
                    Decision.DiscardAndConsume
                }
                else -> Decision.Consume
            }
            State.Scrolling -> {
                if (end) reset()
                Decision.ForwardScroll
            }
            State.Consuming -> {
                if (end) reset()
                Decision.Consume
            }
        }
    }
}
