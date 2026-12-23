/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.candidates.horizontal

import android.view.MotionEvent
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import kotlin.math.abs

/** 在候选栏上往下滑做什么 */
enum class CandidatePullAction(override val stringRes: Int) : ManagedPreferenceEnum {
    Expand(R.string.ifb_candidate_pull_expand),
    HideKeyboard(R.string.ifb_candidate_pull_hide),
    Off(R.string.ifb_candidate_pull_off)
}

/** 认出候选栏上的上下滑：先明显是竖着走的才算，不和左右拖抢 */
class CandidatePull(private val slop: Float, private val distance: Float) {
    private var x = 0f
    private var y = 0f
    private var fired = false

    /** 先横着走了一段：这次就是左右拖，之后再怎么往下都不算 */
    private var sideways = false

    /** 已经认定是上下滑，这次触摸不再给候选词和左右拖 */
    var active = false
        private set

    fun down(x: Float, y: Float) {
        this.x = x
        this.y = y
        active = false
        fired = false
        sideways = false
    }

    /**
     * @param can 这个方向（true 是往下）现在有没有事可做
     * @return 滑够了，该动作了：true 往下，false 往上；null 还没到或已经做过
     */
    fun move(x: Float, y: Float, can: (Boolean) -> Boolean): Boolean? {
        val dy = y - this.y
        if (!active) {
            val dx = abs(x - this.x)
            if (dx > slop * 1.5f && dx > abs(dy)) sideways = true
            if (sideways || abs(dy) < slop || abs(dy) < dx * 1.5f || !can(dy > 0)) return null
            active = true
        }
        if (fired || abs(dy) < distance || !can(dy > 0)) return null
        fired = true
        return dy > 0
    }

    fun handle(e: MotionEvent, can: (Boolean) -> Boolean, act: (Boolean) -> Unit) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(e.rawX, e.rawY)
            MotionEvent.ACTION_MOVE -> move(e.rawX, e.rawY, can)?.let(act)
        }
    }
}
