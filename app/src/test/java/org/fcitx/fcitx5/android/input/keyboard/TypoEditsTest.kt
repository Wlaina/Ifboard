/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.core.CandidateWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Random

/** 打反、漏打、多打一个字母 */
class TypoEditsTest {
    private val dir = File("src/main/assets/usr/share/rime-data")
    private val g = KeyboardGeometryForTest.qwerty()

    @Before
    fun setUp() {
        assumeTrue(File(dir, "cn_dicts/base.dict.yaml").exists())
        for (m in listOf(GlideTyping.Mode.Pinyin, GlideTyping.Mode.Flypy)) {
            if (!GlideTyping.isReady(m)) GlideTyping.loadBlocking(m) { File(dir, it).inputStream() }
        }
        TypoCorrector.resetOffsets()
    }

    private fun suggest(typed: String, rime: Array<CandidateWord> = emptyArray(), rnd: Random? = null): List<TypoCorrector.Suggestion> {
        TypoCorrector.clear()
        for (c in typed) {
            val (x, y) = KeyboardGeometryForTest.synthTap(c, g, rnd ?: Random(1), if (rnd == null) 0f else 0.12f)
            TypoCorrector.recordTap(c, x, y, g)
        }
        return TypoCorrector.suggest(rime)
    }

    @Test
    fun pinyin_swapped_missing_and_extra_letters() {
        TypoCorrector.setModeForTest(GlideTyping.Mode.Pinyin)
        for ((typed, want) in listOf("zhogngguo" to "zhongguo", "xiexei" to "xiexie", "zhnogguo" to "zhongguo", "zzhongguo" to "zhongguo", "xianzzai" to "xianzai")) {
            val s = suggest(typed)
            assertTrue("$typed → ${s.map { it.code + it.word }}", s.isNotEmpty() && s[0].code == want && s[0].promotePrimary)
        }
    }

    @Test
    fun flypy_swapped_keys() {
        TypoCorrector.setModeForTest(GlideTyping.Mode.Flypy)
        // 小鹤：wo men = womf，men = mf；打成 wofm
        val s = suggest("wofm")
        assertTrue(s.map { it.code + it.word }.toString(), s.any { it.code == "womf" })
    }

    @Test
    fun rimes_own_fix_stays_first() {
        TypoCorrector.setModeForTest(GlideTyping.Mode.Pinyin)
        val s = suggest("zhogngguo", arrayOf(CandidateWord("", "中国", "")))
        assertFalse(s.toString(), s.any { it.promotePrimary })
    }

    @Test
    fun benchmark() {
        val rnd = Random(4)
        for (mode in listOf(GlideTyping.Mode.Pinyin, GlideTyping.Mode.Flypy)) {
            TypoCorrector.setModeForTest(mode)
            val d = GlideTyping.dictFor(mode)!!
            val words = d.freq.indices.sortedByDescending { d.freq[it] }.filter { d.codes[it].length in 4..12 && d.outputs[it].length >= 2 }
                .take(5000).shuffled(Random(3)).take(400).map { d.codes[it] }
            for (kind in if (mode == GlideTyping.Mode.Flypy) listOf("打反") else listOf("打反", "漏打", "多打")) {
                var n = 0; var first = 0; var shown = 0; var t = 0L
                for (w in words) {
                    val i = rnd.nextInt(w.length - 1)
                    val typed = when (kind) {
                        "打反" -> w.substring(0, i) + w[i + 1] + w[i] + w.substring(i + 2)
                        "漏打" -> w.removeRange(i, i + 1)
                        else -> w.substring(0, i + 1) + w[i] + w.substring(i + 1)
                    }
                    if (typed == w || d.codeToIdx!!.containsKey(typed)) continue
                    val valid = if (mode == GlideTyping.Mode.Pinyin) TypoCorrector.pinyinSyllableCount(typed, allowPartialLast = true) >= 0
                    else typed.chunked(2).all { it in d.validSyllables!! }
                    if (valid) continue
                    n++
                    val t0 = System.nanoTime()
                    val s = suggest(typed, rnd = rnd)
                    t += System.nanoTime() - t0
                    if (s.firstOrNull()?.code == w) first++
                    if (s.any { it.code == w }) shown++
                }
                println("[改一处] $mode $kind 共 $n 首位 ${"%.2f".format(first / n.toFloat())} 出现 ${"%.2f".format(shown / n.toFloat())} 平均 ${"%.2f".format(t / 1e6 / n)}ms")
                assertTrue("$mode $kind", first >= n * 0.5f)
            }
        }
    }
}
