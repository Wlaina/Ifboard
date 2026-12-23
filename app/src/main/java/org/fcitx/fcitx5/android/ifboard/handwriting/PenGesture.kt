/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写笔：一笔画出来的是不是笔势。画法和 Gboard 一样：
 * 来回涂抹删除、画圈选中、画「^」插入、画竖线连接或分开、向下再向左换行。
 *
 * 这里只看形状。圈和「0」、竖线和「1」本来就一样，画在字上才算笔势，由输入框来判断（见 StylusWriting）。
 */
package org.fcitx.fcitx5.android.ifboard.handwriting

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

enum class PenGesture {
    Delete, Select, Insert, Split, NewLine;

    companion object {
        /** @param line 一行字大概多高（像素） */
        fun of(s: Stroke, line: Float): PenGesture? = when {
            s.size < 4 -> null
            Ink.isScribble(s, line * .6f) -> Delete
            isWave(s, line) -> Delete
            isBar(s, line) -> Split
            isCaret(s, line) -> Insert
            isNewLine(s, line) -> NewLine
            isCircle(s, line) -> Select
            else -> null
        }

        private fun path(s: Stroke, from: Int = 0, to: Int = s.size - 1): Float {
            var sum = 0f
            for (i in from + 1..to) sum += hypot(s.x(i) - s.x(i - 1), s.y(i) - s.y(i - 1))
            return sum
        }

        /** 两点间是不是差不多一条直线 */
        private fun straight(s: Stroke, from: Int, to: Int): Boolean {
            val d = hypot(s.x(to) - s.x(from), s.y(to) - s.y(from))
            return d > 0 && path(s, from, to) < d * 1.18f
        }

        /** 一路往右（或往左）的波浪线，至少三个起伏。华为、荣耀平板上也是用它删字 */
        private fun isWave(s: Stroke, line: Float): Boolean {
            if (s.width < line * .8f || s.height > line * 1.1f || s.width < s.height * 2.2f) return false
            val right = s.x(s.size - 1) > s.x(0)
            val swing = max(s.height * .4f, line * .12f)
            var turns = 0
            var dir = 0
            var extreme = s.y(0)
            var far = s.x(0)
            for (i in 1 until s.size) {
                val x = if (right) s.x(i) - far else far - s.x(i)
                if (x < -line * .15f) return false
                if (x > 0) far = s.x(i)
                val y = s.y(i)
                when {
                    dir == 0 -> if (abs(y - extreme) > swing) { dir = if (y > extreme) 1 else -1; extreme = y }
                    (y - extreme) * dir > 0 -> extreme = y
                    abs(y - extreme) > swing -> { dir = -dir; extreme = y; turns++ }
                }
            }
            // 只有四段的像「w」，要画得够扁才算
            return turns >= 4 || turns == 3 && s.width > s.height * 2.6f
        }

        private fun isBar(s: Stroke, line: Float) =
            s.height > line * .6f && s.height < line * 4 && s.width < s.height * .22f && straight(s, 0, s.size - 1)

        /** 尖朝上，两边差不多长 */
        private fun isCaret(s: Stroke, line: Float): Boolean {
            val tip = (0 until s.size).minBy { s.y(it) }
            if (tip < 1 || tip > s.size - 2) return false
            val last = s.size - 1
            val l = s.y(0) - s.y(tip)
            val r = s.y(last) - s.y(tip)
            if (l < line * .3f || r < line * .3f || max(l, r) > line * 4 || l > r * 2.2f || r > l * 2.2f) return false
            val a = abs(s.x(tip) - s.x(0))
            val b = abs(s.x(last) - s.x(tip))
            val opposite = (s.x(0) < s.x(tip)) != (s.x(last) < s.x(tip))
            return opposite && a > l * .2f && b > r * .2f && a < l * 2 && b < r * 2 && straight(s, 0, tip) && straight(s, tip, last)
        }

        /** 向下再向左，转角是直的 */
        private fun isNewLine(s: Stroke, line: Float): Boolean {
            val last = s.size - 1
            // 离起点、终点连线最远的那一点就是转角
            val dx = s.x(last) - s.x(0)
            val dy = s.y(last) - s.y(0)
            val corner = (1 until last).maxByOrNull { abs(dy * (s.x(it) - s.x(0)) - dx * (s.y(it) - s.y(0))) } ?: return false
            val down = s.y(corner) - s.y(0)
            val left = s.x(corner) - s.x(last)
            return down > line * .5f && left > line * .5f && down < line * 5 &&
                    abs(s.x(corner) - s.x(0)) < down * .3f && abs(s.y(last) - s.y(corner)) < left * .35f &&
                    straight(s, 0, corner) && straight(s, corner, last)
        }

        /** 转了差不多一整圈，头尾接得上 */
        private fun isCircle(s: Stroke, line: Float): Boolean {
            if (s.width < line * .5f || s.height < line * .5f) return false
            val last = s.size - 1
            if (hypot(s.x(last) - s.x(0), s.y(last) - s.y(0)) > max(s.width, s.height) * .4f) return false
            var turn = 0.0
            val cx = (s.left + s.right) / 2
            val cy = (s.top + s.bottom) / 2
            var back = 0.0
            for (i in 1..last) {
                var d = atan2(s.y(i) - cy, s.x(i) - cx).toDouble() - atan2(s.y(i - 1) - cy, s.x(i - 1) - cx)
                if (d > PI) d -= 2 * PI
                if (d < -PI) d += 2 * PI
                turn += d
                back += abs(d)
            }
            // 绕着中心走了一圈左右，而且没有来回走
            return abs(turn) in 1.6 * PI..2.7 * PI && back < abs(turn) * 1.15
        }
    }
}
