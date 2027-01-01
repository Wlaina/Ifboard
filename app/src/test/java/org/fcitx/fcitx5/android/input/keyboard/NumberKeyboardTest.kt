/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberKeyboardTest {
    private val rows = NumberKeyboard.layoutFor(true)
    private fun label(k: KeyDef) = (k.appearance as? KeyDef.Appearance.Text)?.displayText

    /** 逗号、句号和数字键一样宽，上下对齐 */
    @Test
    fun punctuationLinesUpWithDigits() {
        assertEquals(listOf("1", "4", "7", ","), rows.map { label(it[1]) })
        assertEquals(listOf("2", "5", "8", "0"), rows.map { label(it[2]) })
        assertEquals(listOf("3", "6", "9", "."), rows.map { label(it[3]) })
        rows.forEach { row ->
            assertEquals(5, row.size)
            assertEquals(rows[0][0].appearance.percentWidth, row[0].appearance.percentWidth, 0f)
            assertEquals(rows[0][4].appearance.percentWidth, row[4].appearance.percentWidth, 0f)
            // 0 是平分剩下的宽度
            assertTrue(row.subList(1, 4).all { it.appearance.percentWidth == 0f })
        }
    }

    /** 经典布局：退格移到右第一行，% 移到右第三行，其余按键与宽度保持占满 */
    @Test
    fun classicLayoutHasBackspaceAtTopRight() {
        val classic = NumberKeyboard.layoutFor(false)
        assertEquals(listOf("1", "4", "7"), classic.take(3).map { label(it[1]) })
        assertEquals(listOf("2", "5", "8"), classic.take(3).map { label(it[2]) })
        assertEquals(listOf("3", "6", "9"), classic.take(3).map { label(it[3]) })
        assertEquals(listOf("返回", ",", "!?#", "0", "=", ".", null), classic[3].map(::label))
        assertTrue(classic[0].last() is BackspaceKey)
        assertTrue(classic[1].last() is MiniSpaceKey)
        assertEquals("%", label(classic[2].last()))
        assertTrue(classic[3].last() is ReturnKey)
        assertEquals(0.15f, classic[0].last().appearance.percentWidth, 0f)
        assertEquals(0.15f, classic[1].last().appearance.percentWidth, 0f)
        assertEquals(0.15f, classic[2].last().appearance.percentWidth, 0f)
        assertEquals(0.15f, classic[3].last().appearance.percentWidth, 0f)
        val bottom = classic[3].dropLast(1).sumOf { it.appearance.percentWidth.toDouble() }
        assertEquals(0.85, bottom, 0.001)
    }

    /** 两种布局的退格均在右第一行，远离底排回车 */
    @Test
    fun backspaceIsAwayFromReturnInBothLayouts() {
        for (widePunct in listOf(true, false)) {
            val layout = NumberKeyboard.layoutFor(widePunct)
            assertTrue(layout[0].last() is BackspaceKey)
            assertTrue(layout[1].last() is MiniSpaceKey)
            assertFalse(layout[2].last() is BackspaceKey)
            assertTrue(layout[3].last() is ReturnKey)
        }
        assertTrue(rows[2].last() is LayoutSwitchKey)
        assertEquals("%", label(NumberKeyboard.layoutFor(false)[2].last()))
    }

    /** 左侧符号栏：浮层细滚动条不挤偏文字，符号字号适当加大 */
    @Test
    fun stripAppearanceConfigIsCenteredThinAndLarger() {
        assertEquals(View.SCROLLBARS_INSIDE_OVERLAY, NumberKeyboard.STRIP_SCROLLBAR_STYLE)
        assertTrue(NumberKeyboard.STRIP_SCROLLBAR_WIDTH_DP in 1f..2.5f)
        assertTrue(NumberKeyboard.STRIP_SYMBOL_TEXT_SIZE_DP > 25.5f)
        assertTrue(NumberKeyboard.STRIP_SYMBOL_TEXT_SIZE_DP <= 30f)
        assertEquals(0x55123456, NumberKeyboard.stripScrollbarThumbColor(0xFF123456.toInt()))
    }

    /** 左侧符号墨迹水平居中补偿 */
    @Test
    fun stripInkPaddingCentersGlyphs() {
        assertEquals(0 to 0, NumberKeyboard.stripInkHorizontalPadding(40f, 6, 34))
        assertEquals(30 to 0, NumberKeyboard.stripInkHorizontalPadding(60f, 6, 24))
        assertEquals(0 to 16, NumberKeyboard.stripInkHorizontalPadding(40f, 20, 36))
        assertEquals(0 to 0, NumberKeyboard.stripInkHorizontalPadding(0f, 0, 10))
        assertEquals(0 to 0, NumberKeyboard.stripInkHorizontalPadding(40f, 10, 10))
    }
}
