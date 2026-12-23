/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.cursor

import java.text.BreakIterator
import kotlin.math.abs

/**
 * 空格触控板：把手指的移动换算成光标走几格。
 *
 * 手指很难走直线，所以按「主要方向」走：上下移动时忽略左右的小抖动，左右移动时忽略上下的漂移，
 * 明显拐弯才换方向。否则换行途中的抖动会把刚记住的列位置冲掉，光标看起来就在行尾、行首乱跳。
 */
class CursorPad(private val stepX: Float, private val stepY: Float) {

    private enum class Axis { None, Horizontal, Vertical }

    private var axis = Axis.None
    private var lastX = 0f
    private var lastY = 0f
    private var accX = 0f
    private var accY = 0f

    var dx = 0
        private set
    var dy = 0
        private set

    fun start(x: Float, y: Float) {
        axis = Axis.None
        lastX = x
        lastY = y
        accX = 0f
        accY = 0f
    }

    /** @return 这一下有没有走格，走了几格看 [dx] / [dy]（一次只会有一个方向） */
    fun move(x: Float, y: Float): Boolean {
        dx = 0
        dy = 0
        accX += x - lastX
        accY += y - lastY
        lastX = x
        lastY = y
        // 换方向要比继续原方向多滑一点，并且新方向明显占优
        val needX = if (axis == Axis.Vertical) stepX * TURN else stepX
        val needY = if (axis == Axis.Horizontal) stepY * TURN else stepY
        val goX = abs(accX) >= needX && (axis != Axis.Vertical || abs(accX) > abs(accY) * 1.5f)
        val goY = abs(accY) >= needY && (axis != Axis.Horizontal || abs(accY) > abs(accX) * 1.5f)
        when {
            goY && (!goX || abs(accY) / stepY >= abs(accX) / stepX) -> {
                dy = if (axis == Axis.Horizontal) sign(accY) else (accY / stepY).toInt()
                accY = if (axis == Axis.Horizontal) 0f else accY - dy * stepY
                accX = 0f
                axis = Axis.Vertical
            }
            goX -> {
                dx = if (axis == Axis.Vertical) sign(accX) else (accX / stepX).toInt()
                accX = if (axis == Axis.Vertical) 0f else accX - dx * stepX
                // 一路横着滑时，上下的漂移慢慢忘掉
                accY *= 0.5f
                axis = Axis.Horizontal
            }
            else -> return false
        }
        return dx != 0 || dy != 0
    }

    private fun sign(v: Float) = if (v > 0) 1 else -1

    companion object {
        private const val TURN = 1.4f
    }
}

/**
 * 判断一次「上 / 下」之后，光标是真的换了行，还是已经在第一行 / 最后一行、被系统甩到了开头 / 末尾。
 * 后一种要把光标放回去。
 */
object LineEdge {

    /**
     * @param before 按键之前光标前面的文字（可以只取一段）
     * @param reachedStart 光标现在在全文开头
     * @param x0 按键之前光标的横坐标，[x1] 是之后的；不知道时是 null
     */
    fun thrownToStart(before: String, reachedStart: Boolean, x0: Float?, x1: Float?): Boolean {
        if (!reachedStart || before.isEmpty()) return false
        // 前面还有换行，说明本来就不在第一行
        if ('\n' in before) return false
        // 同一段里自动折行：真的上一行的开头，横坐标不会往左跑
        return x0 == null || x1 == null || x1 < x0 - 1f
    }

    fun thrownToEnd(before: String, after: String, reachedEnd: Boolean, x0: Float?, x1: Float?): Boolean {
        if (!reachedEnd || after.isEmpty()) return false
        if ('\n' in after) return false
        // 落到更短的最后一行时，横坐标只会变小或不变；往右跑就是在同一行里被甩到行尾
        if (x0 != null && x1 != null) return x1 > x0 + 1f
        // 不知道坐标：整段很短，肯定只有一行
        return '\n' !in before && before.length + after.length <= 16
    }
}

/** 左右移动一格走几个字符：表情、带声调的字母、家庭表情这类由多个字符拼成的，要当成一个走 */
object CursorStep {
    fun left(before: CharSequence): Int {
        if (before.isEmpty()) return 0
        val it = BreakIterator.getCharacterInstance()
        val s = before.toString()
        it.setText(s)
        it.last()
        val p = it.previous()
        return if (p == BreakIterator.DONE) s.length else s.length - p
    }

    fun right(after: CharSequence): Int {
        if (after.isEmpty()) return 0
        val it = BreakIterator.getCharacterInstance()
        it.setText(after.toString())
        it.first()
        val n = it.next()
        return if (n == BreakIterator.DONE) after.length else n
    }
}
