/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShapeKeyboardsTest {

    /** 韩语两套式：字母键一个不缺，Shift 出紧音，长按选出来的紧音也能送回引擎 */
    @Test
    fun hangulKeysAreComplete() {
        val caps = ShapeKeyboards.HangulRows.joinToString("") { it.second }
        assertEquals(26, caps.toSet().size)
        assertEquals(('a'..'z').toSet(), ShapeKeyboards.HangulRows.flatMap { it.first.toList() }.toSet())
        assertEquals("ㅃ", ShapeKeyboards.hangulCap("ㅂ", true))
        assertEquals("ㅂ", ShapeKeyboards.hangulCap("ㅂ", false))
        assertEquals("ㅁ", ShapeKeyboards.hangulCap("ㅁ", true))
        assertEquals("Q", ShapeKeyboards.hangulKeyOf("ㅃ"))
        assertEquals("P", ShapeKeyboards.hangulKeyOf("ㅖ"))
        assertEquals(null, ShapeKeyboards.hangulKeyOf("1"))
        assertEquals(4, ShapeKeyboards.rows(ShapeKeyboards.HANGUL).size)
    }
    @Test
    fun zhuyinKeysMatchTheSchema() {
        // bopomofo.schema.yaml 里 preedit 的对照表
        val keys = "1qaz2wsxedcrfv5tgbyhnujm8ik,9ol.0p;/- 6347"
        val signs = "ㄅㄆㄇㄈㄉㄊㄋㄌㄍㄎㄏㄐㄑㄒㄓㄔㄕㄖㄗㄘㄙㄧㄨㄩㄚㄛㄜㄝㄞㄟㄠㄡㄢㄣㄤㄥㄦˉˊˇˋ˙"
        val table = keys.toList().zip(signs.toList()).associate { (k, s) -> s.toString() to k.toString() }
        val rows = ShapeKeyboards.ZhuyinRows
        assertEquals(listOf(10, 10, 10, 10), rows.map { it.size })
        rows.flatten().forEach { (sign, key, _) -> assertEquals(sign, table[sign], key) }
        // 除了底排的ㄦ和空格（一声），每个符号都有键
        assertEquals(table.keys - setOf("ㄦ", "ˉ"), rows.flatten().map { it.first }.toSet())
    }

    @Test
    fun cangjieRootsCoverTheAlphabet() {
        assertEquals(26, ShapeKeyboards.CangjieRoots.size)
        assertEquals("手", ShapeKeyboards.CangjieRoots['q'])
        assertEquals("日", ShapeKeyboards.CangjieRoots['a'])
        assertEquals("一", ShapeKeyboards.CangjieRoots['m'])
        assertEquals(25, ShapeKeyboards.WubiNames.size)
    }

    @Test
    fun schemasGetTheirOwnKeyboard() {
        assertEquals(ShapeKeyboards.ZHUYIN, ShapeKeyboards.layoutFor("注音"))
        assertEquals(ShapeKeyboards.CANGJIE, ShapeKeyboards.layoutFor("倉頡五代"))
        assertEquals(ShapeKeyboards.CANGJIE, ShapeKeyboards.layoutFor("速成"))
        assertEquals(ShapeKeyboards.STROKE, ShapeKeyboards.layoutFor("五筆畫"))
        assertEquals(ShapeKeyboards.WUBI, ShapeKeyboards.layoutFor("五笔86"))
        assertEquals(ShapeKeyboards.WUBI, ShapeKeyboards.layoutFor("五笔·拼音"))
        listOf("雾凇拼音", "小鹤双拼", "粤拼", "中文九键", "注音·倚天").forEach { assertNull(it, ShapeKeyboards.layoutFor(it)) }
    }
}
