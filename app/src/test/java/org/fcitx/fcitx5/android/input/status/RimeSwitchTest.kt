/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.status

import org.fcitx.fcitx5.android.input.status.QuickActionLayout.Known
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RimeSwitchTest {
    private fun look(option: String, text: String) = RimeSwitch.lookOf("fcitx-rime-rime_ice-$option", text)!!

    @Test
    fun showsTheCurrentState() {
        assertEquals("简", look("traditionalization", "简 → 繁").glyph)
        assertEquals("繁", look("traditionalization", "繁 → 简").glyph)
        assertEquals("半", look("full_shape", "半角 → 全角").glyph)
        assertEquals("全", look("full_shape", "全角 → 半角").glyph)
        assertEquals("，。", look("ascii_punct", "¥ → $").glyph)
        assertEquals(",.", look("ascii_punct", "$ → ¥").glyph)
        assertEquals("，。", look("ascii_punct", "。， → ．，").glyph)
        assertEquals("英", look("ascii_mode", "Ａ → 中").glyph)
        assertEquals("汉字标点不算繁体", "简", look("simplification", "汉字 → 漢字").glyph)
        assertEquals("标点 · 英文", look("ascii_punct", "$ → ¥").label)
        assertEquals("表情候选 · 关", look("emoji", "\uD83D\uDC80 → \uD83D\uDE04").label)
        assertEquals("表情候选 · 开", look("emoji", "\uD83D\uDE04 → \uD83D\uDC80").label)
    }

    @Test
    fun noSessionYetIsNotShownAsOn() {
        assertEquals("简繁", look("simplification", "").label)
        assertEquals(false, look("emoji", "").active)
        assertNull(RimeSwitch.lookOf("fcitx-rime-rime_ice-something", "甲 → 乙"))
        assertNull(RimeSwitch.lookOf("spell", "拼写"))
    }

    /** 注音等官方方案：几种字形里选一个 */
    @Test
    fun scriptGroup() {
        val l = RimeSwitch.lookOf("fcitx-rime-bopomofo-select-zh_hant", "简化字")!!
        assertEquals("简", l.glyph)
        assertEquals("简繁 · 简化字", l.label)
    }

    @Test
    fun sameSwitchKeepsItsPlaceAcrossSchemas() {
        assertEquals(
            RimeSwitch.stableName("fcitx-rime-t9-full_shape"), RimeSwitch.stableName("fcitx-rime-double_pinyin_flypy-full_shape")
        )
        // 1.6.1 保存的布局
        assertEquals("f:rime-full_shape", QuickActionLayout.stableKey("f:fcitx-rime-rime_ice-full_shape"))
        assertEquals("f:rime-full_shape", QuickActionLayout.stableKey("f:rime-full_shape"))
        assertEquals("a:Undo", QuickActionLayout.stableKey("a:Undo"))
    }

    @Test
    fun remembersSwitchesOfOtherInputMethods() {
        val a = Known("f:rime-a", "a", "a", "")
        val b = Known("f:rime-b", "b", "b", "")
        val spell = Known("f:spell", "s", "s", "")
        assertEquals(listOf(b, spell), QuickActionLayout.mergeKnown(listOf(a, spell), listOf(b)))
        assertEquals(listOf(spell, a), QuickActionLayout.mergeKnown(listOf(a), listOf(spell)))
    }
}
