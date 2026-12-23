/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写：笔迹，以及把它变成认字模型要的小图。
 */
package org.fcitx.fcitx5.android.ifboard.handwriting

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 一笔。坐标用像素，按写的先后存 x、y */
class Stroke(private var data: FloatArray = FloatArray(64)) {
    var size = 0
        private set

    fun x(i: Int) = data[i * 2]
    fun y(i: Int) = data[i * 2 + 1]

    fun add(x: Float, y: Float) {
        if (size * 2 == data.size) data = data.copyOf(data.size * 2)
        data[size * 2] = x
        data[size * 2 + 1] = y
        size++
        left = min(left, x); right = max(right, x)
        top = min(top, y); bottom = max(bottom, y)
    }

    var left = Float.MAX_VALUE; private set
    var right = -Float.MAX_VALUE; private set
    var top = Float.MAX_VALUE; private set
    var bottom = -Float.MAX_VALUE; private set

    val width get() = right - left
    val height get() = bottom - top

    companion object {
        fun of(vararg xy: Float) = Stroke().apply { for (i in xy.indices step 2) add(xy[i], xy[i + 1]) }
    }
}

object Ink {
    /** 模型看的图固定 48 像素高 */
    const val HEIGHT = 48
    private const val PAD = .12f
    private const val PEN = .05f
    /** 太长的一行缩一缩，免得一次算太久 */
    private const val MAX_WIDTH = 2400

    class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width get() = right - left
        val height get() = bottom - top
    }

    fun box(ink: List<Stroke>) = Box(ink.minOf { it.left }, ink.minOf { it.top }, ink.maxOf { it.right }, ink.maxOf { it.bottom })

    /** 灰度图：-1 是墨，1 是纸，按行存 */
    class Raster(val width: Int, val gray: FloatArray)

    /** @param minHeight 字至少当成这么高：「一」「-」这种扁的不会被放成一整块 */
    fun raster(ink: List<Stroke>, minHeight: Float): Raster {
        val b = box(ink)
        val inner = HEIGHT * (1 - 2 * PAD)
        val edge = PAD * HEIGHT
        val k = min(inner / max(b.height, max(b.width * .12f, max(minHeight, 1f))), (MAX_WIDTH - 2 * edge - 1) / max(b.width, 1f))
        val cy = (b.top + b.bottom) / 2
        val w = max(8, (b.width * k + 2 * edge).toInt() + 1)
        val r = PEN * inner / 2
        val ink01 = FloatArray(w * HEIGHT)
        for (s in ink) {
            if (s.size == 0) continue
            var ax = (s.x(0) - b.left) * k + edge
            var ay = (s.y(0) - cy) * k + HEIGHT / 2f
            segment(ink01, w, ax, ay, ax, ay, r)
            for (i in 1 until s.size) {
                val bx = (s.x(i) - b.left) * k + edge
                val by = (s.y(i) - cy) * k + HEIGHT / 2f
                // 缩小后挤在一起的点跳过去，画出来没差别
                if (i < s.size - 1 && abs(bx - ax) < .3f && abs(by - ay) < .3f) continue
                segment(ink01, w, ax, ay, bx, by, r)
                ax = bx
                ay = by
            }
        }
        for (i in ink01.indices) ink01[i] = 1f - 2f * ink01[i]
        return Raster(w, ink01)
    }

    /** 到线段的距离决定深浅，边缘自然平滑 */
    private fun segment(out: FloatArray, w: Int, ax: Float, ay: Float, bx: Float, by: Float, r: Float) {
        val dx = bx - ax
        val dy = by - ay
        val len = dx * dx + dy * dy
        for (y in max(0, (min(ay, by) - r - 1).toInt())..min(HEIGHT - 1, (max(ay, by) + r + 1).toInt())) {
            for (x in max(0, (min(ax, bx) - r - 1).toInt())..min(w - 1, (max(ax, bx) + r + 1).toInt())) {
                val px = x + .5f - ax
                val py = y + .5f - ay
                val u = if (len > 1e-6f) ((px * dx + py * dy) / len).coerceIn(0f, 1f) else 0f
                val v = (r + .5f - hypot(px - u * dx, py - u * dy)).coerceIn(0f, 1f)
                val at = y * w + x
                if (v > out[at]) out[at] = v
            }
        }
    }

    /**
     * 写成了两行时，下一行从第几笔开始；看着像一行就返回 null。
     * 只是给个可能的断法，要不要断由认出来的把握决定（见 [HandwritingEngine]）。
     */
    fun lineBreak(ink: List<Stroke>): Int? {
        if (ink.size < 3) return null
        val total = box(ink).height
        var best = 0
        var bestGap = -Float.MAX_VALUE
        for (i in 2 until ink.size) {
            val a = box(ink.subList(0, i))
            val b = box(ink.subList(i, ink.size))
            if (a.height < .2f * total || b.height < .12f * total || a.width < 1.4f * a.height) continue
            val gap = b.top - a.bottom
            if (gap < -.25f * min(a.height, b.height)) continue
            // 新的一行要回到左边去写
            if (ink[i].x(0) > a.right - a.height) continue
            if (gap > bestGap) {
                bestGap = gap
                best = i
            }
        }
        return best.takeIf { it > 0 }
    }

    /** 就是一横，没有折返 */
    fun isDash(s: Stroke): Boolean {
        if (s.width < 12f || s.height > s.width * .25f) return false
        var path = 0f
        for (i in 1 until s.size) path += abs(s.x(i) - s.x(i - 1))
        return path < s.width * 1.15f
    }

    /** 来回涂抹：左右折返好几次，整体又扁又满。用来删掉底下的字 */
    fun isScribble(s: Stroke, minWidth: Float): Boolean {
        if (s.size < 8 || s.width < minWidth || s.width < s.height * 1.3f) return false
        // 只数走得够远的折返，手抖不算
        val far = max(s.width * .35f, minWidth * .5f)
        var turns = 0
        var dir = 0
        var extreme = s.x(0)
        var path = 0f
        for (i in 1 until s.size) {
            val x = s.x(i)
            path += hypot(x - s.x(i - 1), s.y(i) - s.y(i - 1))
            when {
                dir >= 0 && x > extreme || dir <= 0 && x < extreme -> {
                    if (dir == 0 && abs(x - extreme) > far) dir = if (x > extreme) 1 else -1
                    if (dir != 0) extreme = x
                }
                dir != 0 && abs(x - extreme) > far -> {
                    dir = -dir
                    extreme = x
                    turns++
                }
            }
        }
        return turns >= 4 && path > s.width * 3.2f
    }
}
