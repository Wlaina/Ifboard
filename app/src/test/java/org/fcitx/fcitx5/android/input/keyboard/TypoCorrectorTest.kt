/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.core.CandidateWord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class TypoCorrectorTest {

    private val dataDir = File("src/main/assets/usr/share/rime-data")
    private val g = KeyboardGeometryForTest.qwerty()

    @Before
    fun setUp() {
        TypoCorrector.isPrivateMode = { org.fcitx.fcitx5.android.ifboard.PrivateMode.active }
        TypoCorrector.fuzzyEnabled = false
        TypoCorrector.setModeForTest(GlideTyping.Mode.Flypy)
        TypoCorrector.clear()
        TypoCorrector.resetOffsets()
        TypoCorrector.resetDeclinedForTest()
    }

    @After
    fun tearDown() {
        TypoCorrector.isPrivateMode = { org.fcitx.fcitx5.android.ifboard.PrivateMode.active }
        TypoCorrector.fuzzyEnabled = false
        TypoCorrector.clear()
        TypoCorrector.resetOffsets()
        TypoCorrector.resetDeclinedForTest()
    }

    private fun loadDict() {
        assumeTrue(File(dataDir, "cn_dicts/base.dict.yaml").exists())
        if (!GlideTyping.isReady(GlideTyping.Mode.Flypy)) {
            GlideTyping.loadBlocking(GlideTyping.Mode.Flypy) { File(dataDir, it).inputStream() }
        }
    }

    /** tap on [ch], shifted by (dx, dy) key widths / heights from its center */
    private fun tap(ch: Char, dx: Float = 0f, dy: Float = 0f) {
        val k = ch - 'a'
        TypoCorrector.recordTap(ch, g.cx[k] + dx * g.keyW, g.cy[k] + dy * g.keyH, g)
    }

    @Test
    fun invalid_syllable_near_key_border_is_corrected_first() {
        loadDict()
        // 谷歌 = guge; the "u" press landed on the left edge of "i", and "gi" is not a 小鹤 syllable
        tap('g'); tap('i', dx = -0.42f); tap('g'); tap('e')
        val s = TypoCorrector.suggest(emptyArray())
        assertTrue(s.isNotEmpty())
        assertEquals("guge", s[0].code)
        assertTrue(s[0].promotePrimary)
    }

    @Test
    fun correction_is_promoted_even_when_rime_lists_it_lower() {
        loadDict()
        // device case: Rime's own corrector shows 或个 | 谷歌 | ... for "gige"; 谷歌 must still go first
        tap('g'); tap('i', dx = -0.42f); tap('g'); tap('e')
        val word = GlideTyping.flypyDict!!.let { it.outputs[it.codeToIdx!!["guge"]!!] }
        val s = TypoCorrector.suggest(arrayOf(CandidateWord("", "或个", ""), CandidateWord("", word, "")))
        assertEquals(word, s.firstOrNull()?.word)
        assertTrue(s[0].promotePrimary)
    }

    @Test
    fun two_slips_in_one_word_are_both_corrected() {
        loadDict()
        // 谷歌 typed as "gihe": i for u and h for g, both near the shared key border
        tap('g'); tap('i', dx = -0.40f); tap('h', dx = -0.42f); tap('e')
        val s = TypoCorrector.suggest(emptyArray())
        assertTrue(s.any { it.code == "guge" })
    }

    @Test
    fun clean_centered_taps_get_no_corrections() {
        loadDict()
        tap('g'); tap('u'); tap('g'); tap('e')
        val word = GlideTyping.flypyDict!!.let { it.outputs[it.codeToIdx!!["guge"]!!] }
        val s = TypoCorrector.suggest(arrayOf(CandidateWord("", word, "")))
        assertTrue(s.isEmpty())
    }

    @Test
    fun single_valid_character_is_never_touched() {
        loadDict()
        tap('n'); tap('i', dx = 0.45f)
        assertTrue(TypoCorrector.suggest(emptyArray()).isEmpty())
    }

    @Test
    fun correction_teaches_the_touch_model() {
        loadDict()
        val before = TypoCorrector.dumpOffsets()
        repeat(5) {
            tap('g'); tap('i', dx = -0.40f); tap('g'); tap('e')
            TypoCorrector.onCorrectionSelected("guge")
        }
        val after = TypoCorrector.dumpOffsets().split(',').map { it.toFloat() }
        // the "u" key learned that this user hits it towards its right side (offset > 0)
        assertTrue(after['u' - 'a'] > 0.05f)
        assertFalse(before == TypoCorrector.dumpOffsets())
        // and the stored model round-trips
        val dumped = TypoCorrector.dumpOffsets()
        TypoCorrector.resetOffsets()
        TypoCorrector.loadOffsets(dumped)
        assertEquals(dumped, TypoCorrector.dumpOffsets())
    }

    private fun loadPinyin() {
        assumeTrue(File(dataDir, "cn_dicts/base.dict.yaml").exists())
        if (!GlideTyping.isReady(GlideTyping.Mode.Pinyin)) {
            GlideTyping.loadBlocking(GlideTyping.Mode.Pinyin) { File(dataDir, it).inputStream() }
        }
        TypoCorrector.setModeForTest(GlideTyping.Mode.Pinyin)
    }

    private fun pinyinWord(code: String) =
        GlideTyping.dictFor(GlideTyping.Mode.Pinyin)!!.let { it.outputs[it.codeToIdx!![code]!!] }

    @Test
    fun full_pinyin_slip_that_breaks_the_syllables_is_corrected_first() {
        loadPinyin()
        // 你好 = nihao, the "a" press landed on the left edge of "s": "nihso" cannot be split into pinyin
        for (c in "nih") tap(c)
        tap('s', dx = -0.42f)
        tap('o')
        val s = TypoCorrector.suggest(emptyArray())
        assertEquals("nihao", s.firstOrNull()?.code)
        assertTrue(s[0].promotePrimary)
    }

    @Test
    fun full_pinyin_long_word_with_two_slips() {
        loadPinyin()
        // 中国 = zhongguo typed as "zhonfgui": the first g hit near the right edge of f, the last o near the right edge of i
        for (c in "zhon") tap(c)
        tap('f', dx = 0.42f)
        for (c in "gu") tap(c)
        tap('i', dx = 0.42f)
        val s = TypoCorrector.suggest(emptyArray())
        assertTrue(s.any { it.code == "zhongguo" })
    }

    @Test
    fun full_pinyin_clean_word_and_unfinished_syllable_are_left_alone() {
        loadPinyin()
        for (c in "nihao") tap(c)
        assertTrue(TypoCorrector.suggest(arrayOf(CandidateWord("", pinyinWord("nihao"), ""))).isEmpty())
        TypoCorrector.clear()
        // still typing the second syllable of 中国
        for (c in "zhongg") tap(c)
        assertTrue(TypoCorrector.suggest(arrayOf(CandidateWord("", "中", ""))).isEmpty())
    }

    @Test
    fun full_pinyin_segmentation() {
        loadPinyin()
        assertEquals(2, TypoCorrector.pinyinSyllableCount("zhongguo"))
        assertEquals(-1, TypoCorrector.pinyinSyllableCount("nihso"))
        assertEquals(0, TypoCorrector.pinyinSyllableCount("zhongg", allowPartialLast = true))
        assertEquals(-1, TypoCorrector.pinyinSyllableCount("nihso", allowPartialLast = true))
    }

    @Test
    fun fullPinyinCenteredNeighborCanRecoverOneMistap() {
        loadPinyin()
        for (c in "nihso") tap(c)
        assertTrue(TypoCorrector.suggest(emptyArray()).any { it.code == "nihao" })
    }

    @Test
    fun full_pinyin_row_adjacent_mistaps_recover_real_words() {
        loadPinyin()
        // 你好 = nihao，小屏上下交错排误点 q 中心略偏外侧（dx=-0.10, dy=-0.12）
        for (c in "nih") tap(c)
        tap('q', dx = -0.10f, dy = -0.12f)
        tap('o')
        val nihao = TypoCorrector.suggest(emptyArray())
        assertEquals("nihao", nihao.firstOrNull()?.code)
        assertTrue(nihao[0].promotePrimary)

        // 我们 = women，e 误点到下排交错邻键 d 中心略偏外侧（dx=+0.10, dy=+0.12）
        TypoCorrector.clear()
        for (c in "wom") tap(c)
        tap('d', dx = 0.10f, dy = 0.12f)
        tap('n')
        val women = TypoCorrector.suggest(emptyArray())
        assertEquals("women", women.firstOrNull()?.code)
        assertTrue(women[0].promotePrimary)

        // 中国 = zhongguo，n 误点到上排垂直邻键 j 中心略偏上（dy=-0.20）
        TypoCorrector.clear()
        for (c in "zho") tap(c)
        tap('j', dy = -0.20f)
        for (c in "gguo") tap(c)
        val zhongguo = TypoCorrector.suggest(emptyArray())
        assertEquals("zhongguo", zhongguo.firstOrNull()?.code)
        assertTrue(zhongguo[0].promotePrimary)
    }

    @Test
    fun full_pinyin_negative_far_edge_non_adjacent_and_short_jianpin_are_not_overcorrected() {
        loadPinyin()
        // 负例 1：q 远角（远离 a）不应硬纠成 nihao
        for (c in "nih") tap(c)
        tap('q', dx = -0.35f, dy = -0.35f)
        tap('o')
        assertTrue(TypoCorrector.suggest(emptyArray()).none { it.code == "nihao" })

        // 负例 2：s 远离 a 的右侧边缘（靠向 d）不应纠成 nihao
        TypoCorrector.clear()
        for (c in "nih") tap(c)
        tap('s', dx = 0.42f)
        tap('o')
        assertTrue(TypoCorrector.suggest(emptyArray()).none { it.code == "nihao" })

        // 负例 3：非邻键误触（p 远离 a）不应凭空替换
        TypoCorrector.clear()
        for (c in "nihpo") tap(c)
        assertTrue(TypoCorrector.suggest(emptyArray()).none { it.code == "nihao" })

        // 负例 4：3 键简拼（sji -> 手机）居中敲击不应被单字「是」顶掉
        TypoCorrector.clear()
        for (c in "sji") tap(c)
        assertTrue(TypoCorrector.suggest(arrayOf(CandidateWord("", "手机", ""))).isEmpty())
    }

    @Test
    fun full_pinyin_existing_valid_primary_candidate_is_preserved() {
        loadPinyin()
        // 已有合法词典全拼（即使单个键偏到边缘），不得抢占 Rime 首选
        for (c in "nih") tap(c)
        tap('a', dx = 0.42f)
        tap('o')
        val validWord = TypoCorrector.suggest(arrayOf(CandidateWord("", pinyinWord("nihao"), "")))
        assertTrue(validWord.none { it.promotePrimary })

        // 居中敲击合法双音节拼音（ni+hai），保留原首选，不抢纠为 nihao
        TypoCorrector.clear()
        for (c in "nihai") tap(c)
        assertTrue(TypoCorrector.suggest(arrayOf(CandidateWord("", "你海", ""))).isEmpty())

        // 末尾仍是合法声母前缀（nihap = ni + ha + p），视为仍在输入，不打扰
        TypoCorrector.clear()
        for (c in "nihap") tap(c)
        assertTrue(TypoCorrector.suggest(arrayOf(CandidateWord("", "你哈", ""))).isEmpty())
    }

    @Test
    fun flypy_row_adjacent_mistap_and_fuzzy_boundary_are_preserved() {
        loadDict()
        // 小鹤双拼：我们 = womf，f 误点到上排交错邻键 r（mr 非合法音节）
        for (c in "wom") tap(c)
        tap('r', dx = 0.08f, dy = -0.12f)
        val womf = TypoCorrector.suggest(emptyArray())
        assertEquals("womf", womf.firstOrNull()?.code)
        assertTrue(womf[0].promotePrimary)

        // 开启模糊音且 Rime 已给出完整词长时，不把居中敲击强行当错码纠偏
        TypoCorrector.clear()
        TypoCorrector.fuzzyEnabled = true
        for (c in "gige") tap(c)
        assertTrue(TypoCorrector.suggest(arrayOf(CandidateWord("", "或个", ""))).isEmpty())
    }

    @Test
    fun t9_and_absent_key_geometry_boundaries_are_respected() {
        // 九键与多键方案不得进入 26 键邻键纠错
        assertNull(TextKeyboard.rimeGlideMode("九键拼音"))
        assertNull(TextKeyboard.rimeGlideMode("T9"))
        assertNull(TextKeyboard.rimeGlideMode("14键拼音"))
        assertNull(TextKeyboard.rimeGlideMode("18键拼音"))

        // 键盘几何中缺席的字母不得被邻键纠错凭空生成
        loadPinyin()
        val present = g.present.copyOf().apply { this['a' - 'a'] = false }
        val partialGeometry = GlideTyping.Geometry(g.cx.copyOf(), g.cy.copyOf(), present, g.keyW, g.keyH)
        for (c in "nihso") {
            val k = c - 'a'
            TypoCorrector.recordTap(c, partialGeometry.cx[k], partialGeometry.cy[k], partialGeometry)
        }
        assertTrue(TypoCorrector.suggest(emptyArray(), partialGeometry).none { it.code == "nihao" })
    }

    @Test
    fun private_mode_keeps_correction_usable_without_recording_offsets_or_declined() {
        loadDict()
        TypoCorrector.isPrivateMode = { true }
        val beforeOffsets = TypoCorrector.dumpOffsets()

        // 隐私模式下纠错照常可用，但选中纠错不更新个人触摸偏移
        repeat(5) {
            tap('g'); tap('i', dx = -0.40f); tap('g'); tap('e')
            val s = TypoCorrector.suggest(arrayOf(CandidateWord("", "或个", "")))
            assertEquals("guge", s.firstOrNull()?.code)
            assertTrue(s[0].promotePrimary)
            TypoCorrector.onCorrectionSelected("guge")
        }
        assertEquals(beforeOffsets, TypoCorrector.dumpOffsets())

        // 隐私模式下改选引擎候选，不应把被否决记录写入 declined
        loadPinyin()
        for (c in "nih") tap(c)
        tap('s', dx = -0.40f)
        tap('o')
        val promotedInPrivate = TypoCorrector.suggest(arrayOf(CandidateWord("", "你还是哦", "")))
        assertEquals("nihao", promotedInPrivate.firstOrNull()?.code)
        assertTrue(promotedInPrivate[0].promotePrimary)
        TypoCorrector.onEngineCandidateSelected("你还是哦")

        for (c in "nih") tap(c)
        tap('s', dx = -0.40f)
        tap('o')
        val retryInPrivate = TypoCorrector.suggest(arrayOf(CandidateWord("", "你还是哦", "")))
        assertEquals("nihao", retryInPrivate.firstOrNull()?.code)
        assertTrue(retryInPrivate[0].promotePrimary)

        // 退出隐私模式后，否决置顶纠错应当正常生效，再次输入不再抢首位
        TypoCorrector.isPrivateMode = { false }
        TypoCorrector.onEngineCandidateSelected("你还是哦")

        for (c in "nih") tap(c)
        tap('s', dx = -0.40f)
        tap('o')
        val afterDeclined = TypoCorrector.suggest(arrayOf(CandidateWord("", "你还是哦", "")))
        assertEquals("nihao", afterDeclined.firstOrNull()?.code)
        assertFalse(afterDeclined[0].promotePrimary)
    }
}
