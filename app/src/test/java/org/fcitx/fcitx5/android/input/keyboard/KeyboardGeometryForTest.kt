/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import java.util.Random
import kotlin.math.hypot
import kotlin.math.max

/** standard phone QWERTY geometry plus synthetic noisy gestures / taps for offline benchmarks */
object KeyboardGeometryForTest {

    const val KEY_W = 120f
    const val KEY_H = 165f

    private val rows = arrayOf(
        Triple("qwertyuiop", 0.5f, 0),
        Triple("asdfghjkl", 1.0f, 1),
        Triple("zxcvbnm", 2.0f, 2)
    )

    fun qwerty(): GlideTyping.Geometry {
        val cx = FloatArray(26)
        val cy = FloatArray(26)
        val present = BooleanArray(26)
        for ((letters, startX, row) in rows) {
            letters.forEachIndexed { i, ch ->
                val k = ch - 'a'
                cx[k] = (startX + i) * KEY_W
                cy[k] = (row + 0.5f) * KEY_H
                present[k] = true
            }
        }
        return GlideTyping.Geometry(cx, cy, present, KEY_W, KEY_H)
    }

    /** a tap aimed at [ch], with gaussian scatter of [noise] key widths / heights */
    fun synthTap(ch: Char, g: GlideTyping.Geometry, rnd: Random, noise: Float): Pair<Float, Float> {
        val k = ch - 'a'
        return (g.cx[k] + rnd.nextGaussian().toFloat() * noise * g.keyW) to
            (g.cy[k] + rnd.nextGaussian().toFloat() * noise * 0.85f * g.keyH)
    }

    /**
     * A gesture for [code]: aim points scattered around the key centers by [noise] key widths, corners
     * partly cut (people do not reach every key center), joined with a Catmull-Rom spline sampled every
     * ~9 px plus a little touch jitter.
     */
    /** IFB_HUMAN=1：更像真手的合成轨迹（直线路过的中间键不抖、急转弯冲过头），用真实轨迹校准过 */
    val human = System.getenv("IFB_HUMAN") == "1"

    fun synthGlide(code: String, g: GlideTyping.Geometry, rnd: Random, noise: Float): FloatArray? =
        if (human) synthHuman(code, g, rnd, noise) else synthGlideOld(code, g, rnd, noise)

    private fun synthHuman(code: String, g: GlideTyping.Geometry, rnd: Random, noise: Float): FloatArray? {
        val keys = ArrayList<Int>()
        for (c in code) {
            val k = c - 'a'
            if (k !in 0..25) return null
            if (keys.isEmpty() || keys.last() != k) keys.add(k)
        }
        if (keys.size < 2) return null
        val L = keys.size
        val kx = FloatArray(L) { g.cx[keys[it]] }; val ky = FloatArray(L) { g.cy[keys[it]] }
        // 哪些键是拐点：和解码器同一个口径（纵向按键高归一，夹角 ≥ 45°）
        val hr = g.keyH / g.keyW
        val turn = BooleanArray(L) { it == 0 || it == L - 1 }
        val ang = FloatArray(L)
        for (j in 1 until L - 1) {
            val ax = kx[j] - kx[j - 1]; val ay = (ky[j] - ky[j - 1]) / hr
            val bx = kx[j + 1] - kx[j]; val by = (ky[j + 1] - ky[j]) / hr
            val la = hypot(ax, ay); val lb = hypot(bx, by)
            if (la < 1e-3f || lb < 1e-3f) continue
            val c = ((ax * bx + ay * by) / (la * lb)).coerceIn(-1f, 1f)
            ang[j] = Math.toDegrees(kotlin.math.acos(c).toDouble()).toFloat()
            turn[j] = ang[j] >= 45f
        }
        val px = FloatArray(L); val py = FloatArray(L)
        for (j in 0 until L) if (turn[j]) {
            px[j] = kx[j] + rnd.nextGaussian().toFloat() * noise * g.keyW
            py[j] = ky[j] + rnd.nextGaussian().toFloat() * noise * 0.8f * g.keyH
        }
        // 直线路过的键：落在前后两个拐点的连线上（只有很小的横向偏移）
        var a = 0
        while (a < L - 1) {
            var b = a + 1
            while (!turn[b]) b++
            for (j in a + 1 until b) {
                val t = (j - a).toFloat() / (b - a)
                px[j] = px[a] + t * (px[b] - px[a]) + rnd.nextGaussian().toFloat() * 0.06f * g.keyW
                py[j] = py[a] + t * (py[b] - py[a]) + rnd.nextGaussian().toFloat() * 0.06f * g.keyH
            }
            a = b
        }
        // 急转（折返）时手指冲过头：沿进入方向多走 0.15～0.75 键宽（真实「神了」五条量出来 0.2～0.8）
        val ox = FloatArray(L); val oy = FloatArray(L)
        for (j in 1 until L - 1) if (ang[j] > 100f) {
            val dx = px[j] - px[j - 1]; val dy = py[j] - py[j - 1]
            val l = hypot(dx, dy).coerceAtLeast(1f)
            val o = (0.15f + rnd.nextFloat() * 0.6f) * g.keyW
            ox[j] = dx / l * o; oy[j] = dy / l * o
        }
        val qx = FloatArray(L) { px[it] + ox[it] }; val qy = FloatArray(L) { py[it] + oy[it] }
        val out = ArrayList<Float>(256)
        fun at(i: Int, arr: FloatArray) = arr[i.coerceIn(0, L - 1)]
        for (s in 0 until L - 1) {
            val segLen = hypot(qx[s + 1] - qx[s], qy[s + 1] - qy[s])
            val steps = max(3, (segLen / 9f).toInt())
            for (t in 0 until steps) {
                val u = t.toFloat() / steps
                val u2 = u * u
                val u3 = u2 * u
                fun cr(arr: FloatArray): Float {
                    val p0 = at(s - 1, arr); val p1 = at(s, arr); val p2 = at(s + 1, arr); val p3 = at(s + 2, arr)
                    return 0.5f * ((2 * p1) + (-p0 + p2) * u + (2 * p0 - 5 * p1 + 4 * p2 - p3) * u2 +
                        (-p0 + 3 * p1 - 3 * p2 + p3) * u3)
                }
                out.add(cr(qx) + rnd.nextGaussian().toFloat() * 1.5f)
                out.add(cr(qy) + rnd.nextGaussian().toFloat() * 1.5f)
            }
        }
        out.add(qx[L - 1]); out.add(qy[L - 1])
        return out.toFloatArray()
    }

    private fun synthGlideOld(code: String, g: GlideTyping.Geometry, rnd: Random, noise: Float): FloatArray? {
        val keys = ArrayList<Int>()
        for (c in code) {
            val k = c - 'a'
            if (k !in 0..25) return null
            if (keys.isEmpty() || keys.last() != k) keys.add(k)
        }
        if (keys.size < 2) return null
        val L = keys.size
        val px = FloatArray(L)
        val py = FloatArray(L)
        for (j in 0 until L) {
            px[j] = g.cx[keys[j]] + rnd.nextGaussian().toFloat() * noise * g.keyW
            py[j] = g.cy[keys[j]] + rnd.nextGaussian().toFloat() * noise * 0.8f * g.keyH
        }
        // corner cutting: interior points move towards the middle of their neighbours
        for (j in 1 until L - 1) {
            val u = rnd.nextFloat() * 0.30f
            px[j] += u * ((px[j - 1] + px[j + 1]) / 2 - px[j])
            py[j] += u * ((py[j - 1] + py[j + 1]) / 2 - py[j])
        }
        val out = ArrayList<Float>(256)
        fun at(i: Int, arr: FloatArray) = arr[i.coerceIn(0, L - 1)]
        for (s in 0 until L - 1) {
            val segLen = hypot(px[s + 1] - px[s], py[s + 1] - py[s])
            val steps = max(3, (segLen / 9f).toInt())
            for (t in 0 until steps) {
                val u = t.toFloat() / steps
                val u2 = u * u
                val u3 = u2 * u
                fun cr(arr: FloatArray): Float {
                    val p0 = at(s - 1, arr); val p1 = at(s, arr); val p2 = at(s + 1, arr); val p3 = at(s + 2, arr)
                    return 0.5f * ((2 * p1) + (-p0 + p2) * u + (2 * p0 - 5 * p1 + 4 * p2 - p3) * u2 +
                        (-p0 + 3 * p1 - 3 * p2 + p3) * u3)
                }
                out.add(cr(px) + rnd.nextGaussian().toFloat() * 1.5f)
                out.add(cr(py) + rnd.nextGaussian().toFloat() * 1.5f)
            }
        }
        out.add(px[L - 1]); out.add(py[L - 1])
        return out.toFloatArray()
    }
}
