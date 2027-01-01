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
    fun numberFirstSwapsBothLabelsAndTargets() {
        val options = BottomRow.Options(split = true, numberFirst = true)

        for (layout in listOf(text, T9Keyboard.Layout)) {
            val keys = BottomRow.apply(layout, options).last().take(2)

            assertEquals(listOf("123", "符"), keys.map { (it.appearance as KeyDef.Appearance.Text).displayText })
            assertEquals(listOf(NumberKeyboard.Name, BottomRow.Symbols), targets(keys))
        }
    }

    @Test
    fun numberFirstKeepsCombinedKeyWhenSplitIsOff() {
        assertEquals(text.last(), last(BottomRow.Options(numberFirst = true)))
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

    /** 放到右边时左右都是功能键，颜色跟着它们；放左边的不动，宽度都不变 */
    @Test
    fun languageKeyOnTheRightLooksLikeItsNeighbours() {
        for (layout in listOf(text, T9Keyboard.Layout)) {
            fun lang(o: BottomRow.Options) = BottomRow.apply(layout, o).last().single { it is LanguageKey }.appearance
            val left = lang(BottomRow.Options(split = true))
            val right = lang(BottomRow.Options(split = true, langRight = true))
            assertEquals(KeyDef.Appearance.Variant.AltForeground, left.variant)
            assertEquals(KeyDef.Appearance.Variant.Alternative, right.variant)
            assertEquals(left.percentWidth, right.percentWidth, 0f)
        }
    }

    /** 两种顺序里「符」和「123」都认得出来，合着的「?123」不算 */
    @Test
    fun bothSplitKeysShareTheShapeSetting() {
        for (first in listOf(false, true)) {
            val row = last(BottomRow.Options(split = true, numberFirst = first))
            assertEquals(row.filterIsInstance<LayoutSwitchKey>(), row.filter { it.appearance.splitKey })
        }
        assertTrue(last(BottomRow.Options(langRight = true)).none { it.appearance.splitKey })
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

    @Test
    fun t9SwapRespectsCustomOrderAndWidths() {
        val layout = T9Keyboard.Layout
        assertSame(layout, BottomRow.t9Layout(layout, BottomRow.Options(), false))
        val options = BottomRow.Options(orderT9 = BottomRow.DefaultT9.reversed())
        val original = BottomRow.t9Layout(layout, options, false)
        val changed = BottomRow.t9Layout(layout, options, true)
        assertTrue(changed[2].last() is SymbolKey)
        assertEquals(".", (changed[2].last() as SymbolKey).symbol)
        assertTrue(changed.last().first() is ReturnKey)
        assertEquals(1, changed.flatten().count { it is ReturnKey })
        assertEquals(original.flatten().map { it.appearance.percentWidth }, changed.flatten().map { it.appearance.percentWidth })
    }

    @Test
    fun splitCornerFollowsPositionRatherThanLabel() {
        for (reverse in listOf(false, true)) {
            val pair = last(BottomRow.Options(split = true, numberFirst = reverse,
                shape = BottomRow.Shape.OuterBottom)).filter { it.appearance.splitKey }
            assertEquals(listOf(KeyFrame.BOTTOM_LEFT, KeyFrame.BOTTOM_RIGHT), pair.map { it.appearance.splitCorner })
            assertEquals(listOf(true, false), pair.map { it.appearance.leftSplit })
        }
    }
}
