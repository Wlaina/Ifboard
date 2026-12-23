/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard.handwriting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class HandwritingTest {
    private class Sample(val name: String, val ink: List<Stroke>, val n: Int, val columns: List<Int>)

    private val samples = javaClass.getResource("/handwriting_ink.tsv")!!.readText().lines().map { l ->
        val (name, ink, n, cols) = l.split('\t')
        Sample(name, ink.split(';').map { s -> Stroke.of(*s.split(' ').map { it.toFloat() }.toFloatArray()) }, n.toInt(),
            cols.split(' ').filter { it.isNotEmpty() }.map { it.toInt() })
    }

    /** 和测准确率用的那套画法一致（逐列比墨量） */
    @Test
    fun rasterMatchesReference() {
        samples.filter { it.columns.isNotEmpty() }.forEach { s ->
            val r = Ink.raster(s.ink, 30f)
            assertEquals(s.name, s.n, r.width)
            s.columns.forEachIndexed { x, want ->
                val got = (0 until Ink.HEIGHT).sumOf { y -> ((r.gray[y * r.width + x] + 1) * 127.5).toInt() }
                assertTrue("${s.name} 第 $x 列 $got / $want", abs(got - want) < 260)
            }
            val all = r.gray.sumOf { ((it + 1) * 127.5) }
            assertEquals(s.name, 1.0, all / s.columns.sum(), 0.004)
        }
    }

    @Test
    fun rasterHandlesDotsAndHugeInk() {
        assertEquals(8, Ink.raster(listOf(Stroke.of(5f, 5f)), 40f).width.coerceAtMost(8))
        assertTrue(Ink.raster(listOf(Stroke.of(0f, 0f, 90000f, 20f)), 20f).width <= 2400)
        // 「一」不能被放大到顶天立地
        val r = Ink.raster(listOf(Stroke.of(0f, 50f, 100f, 52f)), 40f)
        assertTrue(r.gray[24 * r.width + r.width / 2] < 0f)
        assertEquals(1f, r.gray[8 * r.width + r.width / 2], 0.01f)
    }

    @Test
    fun findsLineBreak() {
        val two = samples.first { it.name == "两行" }
        assertEquals(two.n, Ink.lineBreak(two.ink))
        samples.filter { it.name != "两行" }.forEach { assertNull(it.name, Ink.lineBreak(it.ink)) }
    }

    private fun zigzag(turns: Int, w: Float, h: Float) = Stroke().apply {
        for (t in 0..turns) for (i in 0..10) {
            val x = if (t % 2 == 0) i / 10f else 1 - i / 10f
            add(x * w, h * (t + i / 10f) / turns)
        }
    }

    @Test
    fun scribble() {
        assertTrue(Ink.isScribble(zigzag(7, 200f, 40f), 90f))
        assertFalse("太小", Ink.isScribble(zigzag(7, 60f, 20f), 90f))
        assertFalse("「三」连笔只折两次", Ink.isScribble(zigzag(3, 200f, 100f), 90f))
        // m、w 这种波浪很窄，不算
        val wave = Stroke().apply { for (i in 0..100) add(i * 3f, 40 * sin(i / 5f)) }
        assertFalse(Ink.isScribble(wave, 90f))
        samples.forEach { s -> s.ink.forEach { assertFalse(s.name, Ink.isScribble(it, 30f)) } }
    }

    private fun steps(vararg t: List<Pair<Int, Float>>): InkText.Steps {
        val top = t.maxOf { it.size }
        return InkText.Steps(top, FloatArray(t.size * top * 2).also { a ->
            t.forEachIndexed { i, l -> l.forEachIndexed { j, (id, p) -> a[(i * top + j) * 2] = id.toFloat(); a[(i * top + j) * 2 + 1] = p } }
        })
    }

    private val chars = listOf("", "口", "日", "你", " ")

    @Test
    fun decodesRepeatsAndAlternatives() {
        val s = steps(
            listOf(1 to .6f, 2 to .4f), listOf(1 to .6f, 2 to .4f), listOf(0 to .9999f, 1 to .0001f),
            listOf(1 to .9f, 0 to .1f), listOf(0 to 1f, 1 to 0f)
        )
        val r = InkText.decode(s, 8) { chars[it] }
        assertEquals("口口", r[0].text)
        assertTrue(r.any { it.text == "日口" })
        assertEquals(r.map { it.text }.distinct(), r.map { it.text })
        assertTrue(r.zipWithNext().all { (a, b) -> a.score >= b.score })
        assertEquals(.75, InkText.confidence(s), .001)
        assertTrue(InkText.decode(steps(listOf(0 to 1f), listOf(0 to 1f)), 8) { chars[it] }.isEmpty())
    }

    @Test
    fun decodesVeryLongLine() {
        val t = Array(4000) { if (it % 2 == 0) listOf(3 to .5f, 1 to .5f) else listOf(0 to .99f, 1 to .01f) }
        assertEquals(2000, InkText.decode(steps(*t), 4) { chars[it] }[0].text.length)
    }

    @Test
    fun polishesPunctuation() {
        assertEquals("你好，在吗？", InkText.polish("你好,在吗?"))
        assertEquals("好。", InkText.polish("好."))
        assertEquals("3.5, ok?", InkText.polish("3.5, ok?"))
        assertEquals("，", InkText.polish(",", '好'))
        assertEquals(",", InkText.polish(",", 'k'))
        assertEquals("版本1.7", InkText.polish("版本1.7"))
    }

    @Test
    fun spacesBetweenWords() {
        assertTrue(InkText.needsSpace("hello", "world"))
        assertTrue(InkText.needsSpace("I", "am"))
        assertTrue(InkText.needsSpace("hello,", "world"))
        assertFalse(InkText.needsSpace("h", "e"))
        assertFalse(InkText.needsSpace("你好", "ok"))
        assertFalse(InkText.needsSpace("ok", "你好"))
        assertFalse(InkText.needsSpace("", "ok"))
        assertFalse(InkText.needsSpace("好,", "ok"))
    }

    @Test
    fun hidesLookalikeLetters() {
        assertEquals(listOf("dog", "好"), InkText.tidy(listOf("dog", "d\u0585g", "d\u00f8g", "好")))
        assertEquals(listOf("caf\u00e9", "cafe"), InkText.tidy(listOf("caf\u00e9", "cafe")))
        assertEquals(emptyList<String>(), InkText.tidy(emptyList()))
    }

    /** 折线，每段插 12 个点；手会抖一点。[d] 的单位是一行字高的百分之一 */
    private fun draw(d: String, seed: Int, scale: Float = .72f): Stroke {
        val r = kotlin.random.Random(seed)
        val p = d.split(' ').map { q -> q.split(',').map { it.toFloat() * scale } }
        return Stroke().apply {
            p.zipWithNext().forEach { (a, b) ->
                for (i in 0 until 12) add(a[0] + (b[0] - a[0]) * i / 12 + r.nextFloat() * 1.6f, a[1] + (b[1] - a[1]) * i / 12 + r.nextFloat() * 1.6f)
            }
            add(p.last()[0], p.last()[1])
        }
    }

    private fun arc(from: Double, to: Double, w: Float, h: Float, seed: Int) = Stroke().apply {
        val r = kotlin.random.Random(seed)
        for (i in 0..40) {
            val a = Math.toRadians(from + (to - from) * i / 40)
            add(100 + w / 2 * Math.cos(a).toFloat() + r.nextFloat(), 100 + h / 2 * Math.sin(a).toFloat() + r.nextFloat())
        }
    }

    @Test
    fun singleDash() {
        assertTrue(Ink.isDash(Stroke.of(0f, 50f, 50f, 46f, 100f, 40f)))
        assertTrue(Ink.isDash(Stroke.of(100f, 50f, 0f, 52f)))
        assertFalse(Ink.isDash(Stroke.of(0f, 0f, 4f, 1f)))
        assertFalse(Ink.isDash(Stroke.of(0f, 60f, 50f, 0f)))
        assertFalse(Ink.isDash(Stroke.of(0f, 0f, 100f, 0f, 20f, 4f)))
        assertEquals("一", InkText.dash('好')[0])
        assertEquals("一", InkText.dash(null)[0])
        assertEquals("-", InkText.dash('8')[0])
        assertEquals("-", InkText.dash('a')[0])
    }

    @Test
    fun penGestures() {
        val line = 72f
        for (seed in 1..20) {
            fun of(d: String) = PenGesture.of(draw(d, seed), line)
            assertEquals(PenGesture.Split, of("50,0 52,110"))
            assertEquals(PenGesture.Split, of("50,110 44,0"))
            assertEquals(PenGesture.Insert, of("0,60 35,0 70,60"))
            assertEquals(PenGesture.Insert, of("70,50 35,0 0,70"))
            assertEquals(PenGesture.NewLine, of("90,0 90,90 0,92"))
            assertEquals(PenGesture.NewLine, of("90,0 86,80 10,72"))
            assertEquals(PenGesture.Delete, of("0,40 90,50 0,56 90,62 0,70 90,74"))
            assertEquals(PenGesture.Select, PenGesture.of(arc(-90.0, 265.0, 150f, 80f, seed), line))
            assertEquals(PenGesture.Select, PenGesture.of(arc(-60.0, -430.0, 60f, 60f, seed), line))
            assertEquals(PenGesture.Select, PenGesture.of(arc(0.0, 340.0, 400f, 90f, seed), line))
            assertEquals(PenGesture.Delete, of("0,30 15,0 30,30 45,0 60,30 75,0 90,30 105,0 120,30"))
            assertEquals(PenGesture.Delete, of("160,10 140,40 118,12 96,40 74,10 52,38 30,12 8,36"))
            assertEquals(PenGesture.Delete, of("0,0 21,28 42,0 63,28 84,0"))
            // 一笔写成的字母和汉字不是笔势
            assertEquals(null, of("0,90 0,30 25,10 45,30 45,90 45,30 70,10 90,30 90,90")) // m
            assertEquals(null, of("0,20 40,0 80,20 120,0"))           // ~
            assertEquals(null, of("0,50 90,50"))                      // 一
            assertEquals(null, of("0,0 80,0 0,90 90,90"))             // Z
            assertEquals(null, of("0,0 0,90 80,90"))                  // L
            assertEquals(null, of("0,0 25,80 50,20 75,80 100,0"))     // W
            assertEquals(null, of("0,0 20,40 40,8 60,40 80,0"))       // w
            assertEquals(null, of("0,90 0,0 80,90 80,0"))             // N
            assertEquals(null, of("0,0 40,90 80,0"))                  // V
            assertEquals(null, of("0,0 70,0 30,90"))                  // 7
            assertEquals(null, of("50,0 0,80"))                       // 撇
            assertEquals(null, PenGesture.of(arc(-45.0, -315.0, 70f, 80f, seed), line)) // C
        }
    }
}
