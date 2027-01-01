/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 平板上的双指手势。一起滑（或先按住再滑）= 移动光标；往两边拉开 = 键盘分成左右两半；捏拢 = 合回去。
 * 先看清两根手指的方向再触发，同一次触摸只会是其中一种。
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.view.MotionEvent
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import kotlin.math.abs
import kotlin.math.hypot

/** [slopDp] 两根手指各要移动多远才算数 */
enum class TwoFingerSensitivity(override val stringRes: Int, val slopDp: Float) : ManagedPreferenceEnum {
    Low(R.string.ifb_level_low, 24f),
    Standard(R.string.ifb_level_standard, 14f),
    High(R.string.ifb_level_high, 9f)
}

internal class TwoFingerPad(private val density: Float) {

    /** Start 起是移动光标；Split / Merge 是分开与合并键盘，之后这次触摸不再有别的作用 */
    enum class Result { Ignore, Start, Move, End, Swallow, Split, Merge }

    private enum class State { Idle, Watching, Active, Ending }

    private val stepX = 12f * density
    private val stepY = 26f * density

    var slopDp = TwoFingerSensitivity.Standard.slopDp
    var cursorEnabled = true
    var splitEnabled = true
    /** 当前是否已分体；null 表示不限制（保持纯手势测试兼容） */
    var splitActive: Boolean? = null

    /** 开了「按键下滑」：两个拇指一起往下划是在打符号，不当成移动光标（先按住再滑仍然可以） */
    var downForKeys = false

    private var state = State.Idle
    private val x0 = FloatArray(2)
    private val y0 = FloatArray(2)
    private val xn = FloatArray(2)
    private val yn = FloatArray(2)
    private val pad = org.fcitx.fcitx5.android.input.cursor.CursorPad(stepX, stepY)

    /** 这一次移动了几格（右、下为正），仅在返回 [Result.Move] 时有效 */
    var dx = 0
        private set
    var dy = 0
        private set

    /** 两根手指已经落下、还没看出要做什么 */
    val watching: Boolean get() = state == State.Watching

    fun onEvent(action: Int, xs: FloatArray, ys: FloatArray, sinceDown: Long): Result {
        when (action) {
            MotionEvent.ACTION_DOWN -> state = State.Idle
            MotionEvent.ACTION_POINTER_DOWN -> when {
                state == State.Active || state == State.Ending -> return Result.Swallow
                // 第二根手指要紧跟着落下；正在滑行输入时另一只手碰到屏幕不算
                xs.size == 2 && sinceDown < 250L -> {
                    state = State.Watching
                    xs.copyInto(x0); ys.copyInto(y0)
                    xs.copyInto(xn); ys.copyInto(yn)
                }
                else -> state = State.Idle
            }
            MotionEvent.ACTION_MOVE -> when (state) {
                State.Watching -> if (xs.size == 2) {
                    xs.copyInto(xn); ys.copyInto(yn)
                    return decide()
                }
                State.Active -> {
                    if (xs.size < 2) return Result.Swallow
                    val cx = (xs[0] + xs[1]) / 2
                    val cy = (ys[0] + ys[1]) / 2
                    if (!pad.move(cx, cy)) return Result.Swallow
                    dx = pad.dx
                    dy = pad.dy
                    return Result.Move
                }
                State.Ending -> return Result.Swallow
                State.Idle -> {}
            }
            MotionEvent.ACTION_POINTER_UP -> when (state) {
                State.Active -> {
                    state = State.Ending
                    return Result.End
                }
                State.Ending -> return Result.Swallow
                else -> state = State.Idle
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val was = state
                state = State.Idle
                if (was == State.Active) return Result.End
                if (was == State.Ending) return Result.Swallow
            }
        }
        return Result.Ignore
    }

    /** 两根手指按住一会儿没动：直接进入移动光标。返回 true 表示进入了 */
    fun onHold(): Boolean {
        if (state != State.Watching || !cursorEnabled) return false
        val slop = slopDp * density
        if ((0..1).any { hypot(xn[it] - x0[it], yn[it] - y0[it]) > slop }) return false
        activate()
        return true
    }

    private fun activate() {
        state = State.Active
        pad.start((xn[0] + xn[1]) / 2, (yn[0] + yn[1]) / 2)
    }

    private fun decide(): Result {
        val slop = slopDp * density
        val ax = xn[0] - x0[0]; val ay = yn[0] - y0[0]
        val bx = xn[1] - x0[1]; val by = yn[1] - y0[1]
        val a = hypot(ax, ay); val b = hypot(bx, by)
        if (a <= slop || b <= slop) return Result.Ignore
        val dot = ax * bx + ay * by
        // 方向大致相同
        if (dot > 0.7f * a * b) {
            if (!cursorEnabled || (downForKeys && ay > abs(ax) && by > abs(bx))) return give()
            activate()
            return Result.Start
        }
        // 一左一右
        if (dot < -0.7f * a * b && abs(ax) > abs(ay) && abs(bx) > abs(by)) {
            if (!splitEnabled) return give()
            val wantSplit = abs(xn[1] - xn[0]) > abs(x0[1] - x0[0])
            if (splitActive == wantSplit) return give()
            state = State.Ending
            return if (wantSplit) Result.Split else Result.Merge
        }
        return Result.Ignore
    }

    private fun give(): Result {
        state = State.Idle
        return Result.Ignore
    }
}
