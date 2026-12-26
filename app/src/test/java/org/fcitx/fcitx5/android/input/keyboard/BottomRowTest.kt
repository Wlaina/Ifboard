/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomRowTest {

    private val text = TextKeyboard.Layout
    private fun last(o: BottomRow.Options) = BottomRow.apply(text, o).last()
    private fun targets(row: List<KeyDef>) = row.filterIsInstance<LayoutSwitchKey>().map { it.to }

    @Test
    fun defaultsLeaveEverythingAlone() = assertSame(text, BottomRow.apply(text, BottomRow.Options()))

    @Test
    fun splitGivesTwoKeysAndKeepsRoomForSpace() {
        val row = last(BottomRow.Options(split = true))
        assertEquals(listOf(BottomRow.Symbols, NumberKeyboard.Name), targets(row))
        assertTrue(row.last() is ReturnKey)
        // 空格宽度是 0，占剩下的
        assertTrue(row.sumOf { it.appearance.percentWidth.toDouble() } <= 0.68)
    }

    @Test
    fun languageKeyMovesBetweenPeriodAndReturn() {
        val row = last(BottomRow.Options(langRight = true))
        assertEquals(1, row.count { it is LanguageKey })
        assertTrue(row[row.size - 2] is LanguageKey)
        assertTrue(row.last() is ReturnKey)
        assertEquals(text.last().size, row.size)
    }

    /** 九键的回车不在最下面一排：地球键放到最后 */
    @Test
    fun rowWithoutReturnPutsLanguageLast() {
        val row = BottomRow.apply(T9Keyboard.Layout, BottomRow.Options(split = true, langRight = true)).last()
        assertTrue(row.last() is LanguageKey)
        assertEquals(6, row.size)
        assertEquals(T9Keyboard.Layout.dropLast(1), BottomRow.apply(T9Keyboard.Layout, BottomRow.Options(split = true)).dropLast(1))
    }

    /** 滑行专用布局的格子是对齐的，不拆 */
    @Test
    fun framedRowsStayWhole() {
        val rows = EnglishLayout.buildCompactGlideKeys(listOf("abcde", "abcdefg", "abcdefg", "abcdefg", "abcde"))
        assertEquals(rows.last(), BottomRow.apply(rows, BottomRow.Options(split = true, langRight = true)).last())
    }

    @Test
    fun everySwipeKeyHasItsOwnCode() {
        assertEquals(SwipeKey.entries.size, SwipeKey.entries.map { it.code }.toSet().size)
        assertTrue(SwipeKey.entries.all { it.code.isUpperCase() })
        assertEquals(SwipeKey.Period, SwipeKey.of(SymbolKey(".")))
        assertEquals(null, SwipeKey.of(SymbolKey("!")))
        assertEquals(SwipeKey.Symbols, SwipeKey.ofLayout(BottomRow.Symbols))
    }

    @Test
    fun otherKeysAreStoredNextToLetters() {
        val map = mapOf(
            'a' to KeySwipeBinding.Command(KeySwipeCommand.Copy),
            'B' to KeySwipeBinding.Command(KeySwipeCommand.None),
            'N' to KeySwipeBinding.Command(KeySwipeCommand.Emoji)
        )
        assertEquals(map, KeySwipeActions.parse(KeySwipeActions.serialize(map)))
        assertTrue(KeySwipeActions.parse("Z=copy").isEmpty())
    }

    @Test
    fun punctuationFollowsWhatIsTyped() {
        assertEquals("，", PunctCaps.of(",", true))
        assertEquals("。", PunctCaps.of(".", true))
        assertEquals(",", PunctCaps.of(",", false))
        assertEquals("?", PunctCaps.of("?", true))
    }
}
