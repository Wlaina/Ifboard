/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 候选已学习标记哨兵解析、拼音注释兼容性与设置搜索目录单元测试
 */
package org.fcitx.fcitx5.android.input.candidates

import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.ifboard.DictLearnManager
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsSearchCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateLearnedMarkTest {

    @Test
    fun sentinel_attach_detect_and_strip_are_clean_and_idempotent() {
        val markedEmpty = CandidateLearnedMark.attach("")
        assertTrue(CandidateLearnedMark.isMarked(markedEmpty))
        assertEquals("", CandidateLearnedMark.strip(markedEmpty))
        // 幂等，不重复追加
        assertEquals(markedEmpty, CandidateLearnedMark.attach(markedEmpty))

        val markedPinyin = CandidateLearnedMark.attach("nǐ hǎo")
        assertTrue(CandidateLearnedMark.isMarked(markedPinyin))
        assertEquals("nǐ hǎo", CandidateLearnedMark.strip(markedPinyin))
    }

    @Test
    fun learned_sentinel_does_not_break_pinyin_comment_hiding_or_width_measurement() {
        val learnedOnly = CandidateWord("", "你好", CandidateLearnedMark.SENTINEL_STR, true)
        assertFalse(CandidateItemUi.showsComment(learnedOnly, showPinyin = false))
        assertFalse(CandidateItemUi.showsComment(learnedOnly, showPinyin = true))
        // 默认 Off 不泄露哨兵字符、不加占位
        assertEquals("你好", CandidateItemUi.visibleText(learnedOnly, showPinyin = false, learnedMark = CandidateLearnedMark.Off))
        // 点 / 笔模式为标记预留测量宽度
        assertEquals("你好·", CandidateItemUi.visibleText(learnedOnly, showPinyin = false, learnedMark = CandidateLearnedMark.Dot))
        assertEquals("你好·", CandidateItemUi.visibleText(learnedOnly, showPinyin = false, learnedMark = CandidateLearnedMark.Pen))

        // 带拼音注释的已学习候选：仍能识别为纯拼音并在关闭拼音提示时隐藏
        val withPinyin = CandidateWord("", "你好", CandidateLearnedMark.attach("nǐ hǎo"), true)
        assertTrue(CandidateItemUi.looksLikePinyin(withPinyin.comment))
        assertFalse(CandidateItemUi.showsComment(withPinyin, showPinyin = false))
        assertTrue(CandidateItemUi.showsComment(withPinyin, showPinyin = true))
        assertEquals("你好", CandidateItemUi.visibleText(withPinyin, showPinyin = false, learnedMark = CandidateLearnedMark.Off))
        assertEquals("你好 nǐ hǎo", CandidateItemUi.visibleText(withPinyin, showPinyin = true, learnedMark = CandidateLearnedMark.Off))
        assertEquals("你好· nǐ hǎo", CandidateItemUi.visibleText(withPinyin, showPinyin = true, learnedMark = CandidateLearnedMark.Dot))

        // 非拼音注释（错音提示）依然保留且不泄露哨兵
        val withHint = CandidateWord("", "角色", CandidateLearnedMark.attach("(jué sè)"), true)
        assertTrue(CandidateItemUi.showsComment(withHint, showPinyin = false))
        assertEquals("角色 (jué sè)", CandidateItemUi.visibleText(withHint, showPinyin = false, learnedMark = CandidateLearnedMark.Off))
    }

    @Test
    fun learn_management_settings_are_indexed_in_search_catalog() {
        val byKey = SettingsSearchCatalog.allItems.associateBy { it.targetKey }
        assertTrue(DictLearnManager.PREF_SKIP_ON_DELETE in byKey)
        assertTrue(DictLearnManager.PREF_LOCK in byKey)
        assertTrue("ifb_candidate_learned_mark" in byKey)
        assertTrue(DictLearnManager.PREF_DELETE_RESTORE in byKey)

        assertTrue(byKey.getValue(DictLearnManager.PREF_LOCK).searchBlob.contains("锁定"))
        assertTrue(byKey.getValue(DictLearnManager.PREF_SKIP_ON_DELETE).searchBlob.contains("删掉"))
        assertTrue(byKey.getValue("ifb_candidate_learned_mark").searchBlob.contains("已学习"))
        assertTrue(byKey.getValue(DictLearnManager.PREF_DELETE_RESTORE).searchBlob.contains("恢复"))
    }
}
