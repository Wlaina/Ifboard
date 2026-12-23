package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.input.keyboard.KeyboardHeightPercentBase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardHeightTest {

    @Test
    fun `portrait matches Gboard physical height across different ydpi at same 480dpi`() {
        // 高密度屏 (460.407 ydpi, density=3.0)：Gboard Header 132 + Body 732 = 864px；扣除工具栏与上下留白 156px -> 708px
        val highDpiKeyArea = KeyboardHeightPercentBase.computeGboardHeightPx(
            density = 3.0f,
            ydpi = 460.407f,
            percent = 27,
            landscape = false
        )
        assertEquals(708, highDpiKeyArea)

        // 常规屏 (397.042 ydpi, density=3.0)：Gboard Header 132 + Body 633 = 765px；扣除 156px -> 608px
        val stdDpiKeyArea = KeyboardHeightPercentBase.computeGboardHeightPx(
            density = 3.0f,
            ydpi = 397.042f,
            percent = 27,
            landscape = false
        )
        assertEquals(608, stdDpiKeyArea)
        assertTrue(highDpiKeyArea > stdDpiKeyArea)
    }

    @Test
    fun `landscape matches Gboard physical height`() {
        // 高密度屏横屏：Gboard Header 123 + Body 516 = 639px；扣除工具栏 120px -> 519px
        assertEquals(
            519,
            KeyboardHeightPercentBase.computeGboardHeightPx(
                density = 3.0f,
                ydpi = 459.728f,
                percent = 49,
                landscape = true
            )
        )
        assertEquals(
            449,
            KeyboardHeightPercentBase.computeGboardHeightPx(
                density = 3.0f,
                ydpi = 397.565f,
                percent = 49,
                landscape = true
            )
        )
    }

    @Test
    fun `invalid ydpi falls back cleanly to logical density`() {
        val fromZero = KeyboardHeightPercentBase.computeGboardHeightPx(2.0f, 0f, 27, landscape = false)
        val fromNaN = KeyboardHeightPercentBase.computeGboardHeightPx(2.0f, Float.NaN, 27, landscape = false)
        val fromNominal = KeyboardHeightPercentBase.computeGboardHeightPx(2.0f, 320f, 27, landscape = false)
        assertEquals(493, fromNominal)
        assertEquals(fromNominal, fromZero)
        assertEquals(fromNominal, fromNaN)
    }

    @Test
    fun `percent scaling remains linear`() {
        val base = KeyboardHeightPercentBase.computeGboardHeightPx(2.0f, 320f, 27, landscape = false)
        val taller = KeyboardHeightPercentBase.computeGboardHeightPx(2.0f, 320f, 54, landscape = false)
        assertEquals(base * 2, taller)
    }

    @Test
    fun `tablet keys are tall enough for wide keys`() {
        // 11 寸平板 1280x800dp（密度 2）：横屏每行约 72dp，手机算法只有 45dp 左右
        val land = KeyboardHeightPercentBase.computeTabletHeightPx(1600, 49, landscape = true)
        assertEquals(576, land)
        val phone = KeyboardHeightPercentBase.computeGboardHeightPx(2.0f, 320f, 49, landscape = true)
        assert(land > phone)
        // 竖屏不超过屏幕的四分之一
        val port = KeyboardHeightPercentBase.computeTabletHeightPx(2560, 27, landscape = false)
        assertEquals(589, port)
    }

    @Test
    fun `tablet reporting a wrong physical dpi does not get a giant keyboard`() {
        // 正常平板：物理 DPI 和显示密度接近，照用
        assertEquals(280f, KeyboardHeightPercentBase.saneTabletYdpi(280f, 2.0f), 0f)
        assertEquals(224f, KeyboardHeightPercentBase.saneTabletYdpi(224f, 1.5f), 0f)
        // 报高了一大截的，改用显示密度
        assertEquals(216f, KeyboardHeightPercentBase.saneTabletYdpi(397f, 1.35f), 0.01f)
    }
}
