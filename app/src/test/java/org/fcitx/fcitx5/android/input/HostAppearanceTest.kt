/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input

import org.fcitx.fcitx5.android.data.theme.Plate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 颜色都是 2026-12-21 在小米 14 上各应用实际报来的 */
class HostAppearanceTest {
    private fun dark(argb: Long) = HostAppearance.isDarkFromTextColor(argb.toInt())

    @Test
    fun lightTextMeansDarkBackground() {
        assertEquals(true, dark(0xffe1e2e3)) // 小黑盒深色
        assertEquals(true, dark(0xccffffff)) // 微信深色，半透明白
        assertEquals(true, dark(0xfff9e0d9)) // 系统设置深色
    }

    @Test
    fun darkTextMeansLightBackground() {
        assertEquals(false, dark(0xff14191e)) // 小黑盒浅色
        assertEquals(false, dark(0xe6000000)) // 微信浅色，半透明黑
        assertEquals(false, dark(0xff18191c)) // B 站浅色
    }

    @Test
    fun midToneIsUndecided() {
        assertEquals(null, dark(0xff888888))
        assertEquals(null, dark(0x00000000))
    }

    @Test
    fun wallpaperColorNeedsExactTintedMatch() {
        val palette = listOf(0xfff9e0d9, 0xffffffff, 0xff3e2f2b).map { it.toInt() }
        assertTrue(HostAppearance.isWallpaperColor(0xfff9e0d9.toInt(), palette))
        assertTrue("透明度不影响", HostAppearance.isWallpaperColor(0xccf9e0d9.toInt(), palette))
        assertFalse("纯白谁都会用", HostAppearance.isWallpaperColor(0xffffffff.toInt(), palette))
        assertFalse(HostAppearance.isWallpaperColor(0xffe1e2e3.toInt(), palette))
    }

    private val white = Plate(0xffffffff.toInt())
    private val gray = Plate(0xfff3f3f3.toInt())
    private val black = Plate(0xff101010.toInt())

    private fun pick(learned: String?, saved: Plate?, line: Plate?, bottom: Plate?, text: Boolean? = null) =
        HostAppearance.pickGuess(learned, saved, HostColorService.Guess(bottom = bottom, line = line), text)

    @Test
    fun firstVisitTrustsThePageUnderTheKeyboard() {
        assertEquals("底部工具栏会被键盘盖住", white, pick(null, null, line = white, bottom = black))
        assertEquals("聊天气泡挡住时看输入栏", gray, pick(null, null, line = null, bottom = gray))
        assertEquals("和字色配不上的不要", black, pick(null, null, line = white, bottom = black, text = true))
    }

    @Test
    fun vividColourFromAnotherPageIsDropped() {
        val green = Plate(0xff07c160.toInt())
        assertEquals(white, pick(null, green, line = white, bottom = white))
        assertEquals(white, pick(HostAppearance.GUESS_NONE, green, line = white, bottom = white))
        assertNull("这页真的是绿的", pick(null, green, line = green, bottom = green))
        assertEquals("输入栏和页面不一个颜色", white, pick(null, green, line = white, bottom = gray))
        val picture = Plate(0xffaabbcc.toInt(), 0xff889988.toInt() to 0xffccaaaa.toInt())
        fun look(vararg p: Plate) = HostAppearance.pickGuess(null, green, HostColorService.Guess(null, null, p.toList()), null)
        assertEquals("新页面是图片", picture, look(picture))
        assertNull("绿的那条就在屏幕底下，会被顶上来", look(picture, green))
        assertNull("没截到，看不准", look())
    }

    @Test
    fun learnedMethodWinsOverMemory() {
        assertEquals("同一个浏览器换到深色网页", black, pick(HostAppearance.GUESS_LINE, white, line = black, bottom = gray))
        assertEquals(gray, pick(HostAppearance.GUESS_BOTTOM, white, line = white, bottom = gray))
        assertEquals("两种猜法都不准的应用用记住的", null, pick(HostAppearance.GUESS_NONE, white, line = black, bottom = black))
    }

    @Test
    fun memoryStaysUnlessWholePageFlipped() {
        assertEquals(null, pick(null, white, line = gray, bottom = gray))
        assertEquals(null, pick(null, white, line = white, bottom = black))
        assertEquals(black, pick(null, white, line = black, bottom = black))
    }

    @Test
    fun invisibleDifferenceIsNotWorthRebuilding() {
        assertTrue(Plate(0xff1c1c1e.toInt()).near(Plate(0xff1c1c1e.toInt(), 0xff1c1c1a.toInt() to 0xff1c1c1e.toInt())))
        assertTrue(Plate(0xfff2f2f6.toInt()).near(gray))
        assertFalse(white.near(gray))
        assertFalse(white.near(Plate(0xffffffff.toInt(), 0xffff5f8f.toInt() to 0xff3fa7ff.toInt())))
    }
}
