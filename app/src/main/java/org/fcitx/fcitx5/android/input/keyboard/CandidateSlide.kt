/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import kotlin.math.abs

/** 打字时在哪里左右滑可以选候选词 */
enum class CandidateSlideArea(override val stringRes: Int) : ManagedPreferenceEnum {
    Off(R.string.ifb_candidate_slide_off),
    Space(R.string.ifb_candidate_slide_space),
    /** 整个键盘；开着滑行输入时字母区要留给滑行，仍然只认空格 */
    Keyboard(R.string.ifb_candidate_slide_keyboard)
}

/** 候选栏给键盘用的接口 */
interface CandidateSlider {
    /** 候选栏里现在有词可选 */
    fun available(): Boolean

    /** 高亮第 [index] 个；-1 表示什么都不选。返回实际高亮的位置（不会超出候选数） */
    fun highlight(index: Int): Int

    /** 松手：选中高亮的词 */
    fun pick()

    fun cancel()
}

/**
 * 手指横着滑了多远对应第几个候选词。
 *
 * 从第一个词开始算：往右滑一格是第二个，再滑一格第三个；滑回来就退回去，
 * 退过了起点再往左是「不选」，松手什么都不发生。
 */
class CandidateSlideTracker(private val step: Float, private val slop: Float) {
    private var originX = 0f
    private var downY = 0f

    var active = false
        private set
    var index = 0
        private set

    fun down(x: Float, y: Float) {
        originX = x
        downY = y
        active = false
        index = 0
    }

    /** @return 高亮的位置变了（或刚刚开始） */
    fun move(x: Float, y: Float): Boolean {
        val dx = x - originX
        if (!active) {
            if (abs(dx) < slop || abs(dx) < abs(y - downY) * 1.3f) return false
            active = true
            // 从真正开始滑的地方算起，第一格不会来得太突然
            originX = x - if (dx > 0) step * 0.5f else -step * 0.5f
        }
        val d = x - originX
        val next = if (d >= 0) (d / step + 0.5f).toInt() else if (d <= -step * 0.5f) CANCEL else 0
        if (next == index) return false
        index = next
        return true
    }

    /** 候选只有这么多：手指多滑出去的距离不算，往回滑立刻有反应 */
    fun clamp(max: Int, x: Float) {
        if (index <= max || max < 0) return
        index = max
        originX = x - max * step
    }

    fun end() {
        active = false
        index = 0
    }

    companion object {
        const val CANCEL = -1
    }
}
