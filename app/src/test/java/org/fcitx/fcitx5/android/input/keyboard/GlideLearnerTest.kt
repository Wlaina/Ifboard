/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Random

class GlideLearnerTest {
    private val g = KeyboardGeometryForTest.qwerty()
    private var now = 0L
    private val log = ArrayList<String>()
    private var fit: (String) -> Boolean = { true }
    private val realSink = GlideLearner.sink

    @Before
    fun setUp() {
        GlideLearner.reset()
        GlideLearner.allowed = true
        GlideLearner.clock = { now }
        GlideLearner.sink = object : GlideLearner.Sink {
            override fun fits(g: GlideLearner.Gesture, code: String) = fit(code)
            override fun missed(g: GlideLearner.Gesture, code: String, word: String) { log += "${g.best}→$code$word" }
            override fun typed(mode: GlideTyping.Mode, code: String, word: String) { log += "+$code" }
        }
    }

    @After
    fun tearDown() {
        GlideLearner.reset()
        GlideLearner.sink = realSink
        GlideTyping.resetLearnedForTest()
    }

    private fun glide(best: String, mode: GlideTyping.Mode = GlideTyping.Mode.Flypy) =
        GlideLearner.onGlide(GlideLearner.Gesture(mode, FloatArray(4), 2, g, best, now))

    @Test
    fun deleted_then_typed_word_is_learned() {
        glide("nihc")
        GlideLearner.onDeleted()
        GlideLearner.onDeleted()
        GlideLearner.settle()
        GlideLearner.onTyped(GlideTyping.Mode.Flypy, "nihk", "你好")
        assertEquals(listOf("nihc→nihk你好"), log)
        // 学过一次就完，下一个词只算平时打的
        GlideLearner.onTyped(GlideTyping.Mode.Flypy, "nihk", "你好")
        assertEquals("+nihk", log.last())
    }

    @Test
    fun deleted_then_glided_again() {
        glide("nihc"); GlideLearner.onDeleted()
        glide("nihk"); GlideLearner.settle()
        assertEquals(listOf("nihc→nihk"), log)
    }

    @Test
    fun a_word_that_does_not_match_the_path_or_comes_late_is_not() {
        fit = { false }
        glide("nihc"); GlideLearner.onDeleted()
        GlideLearner.onTyped(GlideTyping.Mode.Flypy, "vsgo", "中国")
        assertEquals(listOf("+vsgo"), log)
        fit = { true }
        now += 60_000
        GlideLearner.onTyped(GlideTyping.Mode.Flypy, "nihk", "你好")
        assertEquals(listOf("+vsgo", "+nihk"), log)
    }

    @Test
    fun accepted_glide_and_private_fields_learn_nothing() {
        glide("nihc"); GlideLearner.settle(); GlideLearner.onDeleted()
        GlideLearner.allowed = false
        glide("abcd"); GlideLearner.onDeleted()
        GlideLearner.onTyped(GlideTyping.Mode.Flypy, "nihk", "你好")
        assertTrue(log.toString(), log.isEmpty())
    }

    @Test
    fun picking_an_alternate() {
        glide("nihc")
        GlideLearner.onPicked(GlideTyping.Mode.Flypy, "nihk", "你好")
        assertEquals(listOf("nihc→nihk你好"), log)
    }

    /** 用真词典合成手势：认错的教一次，再滑同一个词看能不能认对；顺便看不相干的词会不会被误当成想滑的 */
    @Test
    fun teaching_once_fixes_the_next_gesture() {
        val dir = File("src/main/assets/usr/share/rime-data")
        assumeTrue(File(dir, "cn_dicts/base.dict.yaml").exists())
        for (mode in listOf(GlideTyping.Mode.Flypy, GlideTyping.Mode.Pinyin, GlideTyping.Mode.English)) {
            if (!GlideTyping.isReady(mode)) GlideTyping.loadBlocking(mode) { File(dir, it).inputStream() }
            GlideTyping.resetLearnedForTest()
            val d = GlideTyping.dictFor(mode)!!
            val rnd = Random(11)
            val ids = d.freq.indices.sortedByDescending { d.freq[it] }.take(9000).filter { d.codes[it].length in 4..10 }.shuffled(Random(2)).take(400)
            var wrong = 0; var fits = 0; var fixed = 0; var confused = 0; var before = 0; var base = 0; var after = 0; var others = 0
            for (id in ids) {
                val code = d.codes[id]
                val xy = KeyboardGeometryForTest.synthGlide(code, g, rnd, 0.24f) ?: continue
                val best = GlideTyping.decode(xy, xy.size / 2, g, mode).firstOrNull()?.code ?: continue
                if (best == code) continue
                wrong++
                val ge = GlideLearner.Gesture(mode, xy, xy.size / 2, g, best, 0)
                val other = d.codes[ids[rnd.nextInt(ids.size)]]
                if (other != code && realSink.fits(ge, other)) confused++
                if (!realSink.fits(ge, code)) continue
                fits++
                val was = KeyboardGeometryForTest.synthGlide(best, g, rnd, 0.24f)
                if (was != null && GlideTyping.decode(was, was.size / 2, g, mode).firstOrNull()?.code == best) base++
                GlideTyping.learnMissed(ge, code, d.outputs[id])
                GlideTyping.applyUserForTest(mode)
                if (GlideTyping.decode(xy, xy.size / 2, g, mode).firstOrNull()?.code == code) fixed++
                // 换一次手抖再滑同一个词；再滑一次原来那个被压下去的词
                val again = KeyboardGeometryForTest.synthGlide(code, g, rnd, 0.24f)!!
                if (GlideTyping.decode(again, again.size / 2, g, mode).firstOrNull()?.code == code) after++
                if (was != null) { others++; if (GlideTyping.decode(was, was.size / 2, g, mode).firstOrNull()?.code == best) before++ }
            }
            println("[学习] $mode 认错 $wrong 条，路径对得上 $fits，教完原手势认对 $fixed，重滑认对 $after；原来那个词从 $base 变成 $before（共 $others）；不相干的词误配 $confused")
            assertTrue("$mode", fits >= wrong * 0.7f)
            assertTrue("$mode", fixed >= fits * 0.9f)
            assertTrue("$mode", confused <= wrong * 0.03f)
            // 教会一个，不能把路径相近的另一个挤没
            assertTrue("$mode", before >= base * 0.6f)
        }
    }

    @Test
    fun a_word_missing_from_the_dictionary_can_be_glided_after_one_lesson() {
        val dir = File("src/main/assets/usr/share/rime-data")
        assumeTrue(File(dir, "cn_dicts/base.dict.yaml").exists())
        val mode = GlideTyping.Mode.English
        if (!GlideTyping.isReady(mode)) GlideTyping.loadBlocking(mode) { File(dir, it).inputStream() }
        val code = "ifboard"
        assumeTrue(code !in GlideTyping.dictFor(mode)!!.codes)
        val xy = KeyboardGeometryForTest.synthGlide(code, g, Random(3), 0.15f)!!
        val best = GlideTyping.decode(xy, xy.size / 2, g, mode).firstOrNull()?.code.orEmpty()
        GlideTyping.learnMissed(GlideLearner.Gesture(mode, xy, xy.size / 2, g, best, 0), code, "Ifboard")
        GlideTyping.applyUserForTest(mode)
        assertEquals("Ifboard", GlideTyping.decode(xy, xy.size / 2, g, mode).first().output)
    }
}
