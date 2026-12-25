/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.data.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateColorTest {
    private fun c(argb: Long) = argb.toInt()

    @Test
    fun dominantPicksTheExactMostCommonColor() {
        // 微信输入栏：大片 1e1e1e，中间夹着图标和文字
        val row = IntArray(300) { if (it % 5 == 0) c(0xffe0e0e0) else c(0xff1e1e1e) }
        assertEquals(c(0xff1e1e1e), PlateColor.dominant(row))
    }

    @Test
    fun dominantRejectsPictures() {
        assertNull(PlateColor.dominant(IntArray(256) { c(0xff000000) or (it shl 16) or (it shl 8) or it }))
        assertNull(PlateColor.dominant(IntArray(0)))
    }

    @Test
    fun appHintWinsOnlyWhenReadable() {
        assertTrue("蓝底白字", PlateColor.isDark(c(0xff1e90ff), true))
        assertFalse("白底不能配白字", PlateColor.isDark(c(0xffffffff), true))
        assertTrue("黑底不能配黑字", PlateColor.isDark(c(0xff000000), false))
        assertFalse(PlateColor.isDark(c(0xffededed), null))
        assertTrue(PlateColor.isDark(c(0xff1f2732), null))
    }

    private val sample = Theme.Monet(
        isDark = true, surfaceContainer = c(0xff221714), surfaceContainerHigh = 0, surfaceBright = c(0xff352a25),
        onSurface = c(0xfff9e0d9), primary = 0, onPrimary = 0, secondaryContainer = c(0xff503529), onSurfaceVariant = c(0xffbca6a0)
    )

    /** 半透明的 [top] 盖在 [under] 上 */
    private fun over(top: Int, under: Int) = PlateColor.blend(under, top, (top ushr 24) / 255.0)

    @Test
    fun panelStaysNeutralAndReadableOnAnyPage() {
        for (page in listOf(0xff000000, 0xff101112, 0xff1f2732, 0xff1e90ff, 0xff7a1fa2, 0xff808080, 0xffededed, 0xffffffff, 0xffffe0ea).map(::c)) {
            for (hint in listOf(null, true, false)) {
                val dark = PlateColor.isDark(page, hint)
                val t = sample.copy(isDark = dark).onPlate(Plate(page), keepKeys = false)
                val name = Integer.toHexString(page) + " hint=" + hint
                val panel = t.backgroundColor
                val rgb = listOf(panel ushr 16 and 0xff, panel ushr 8 and 0xff, panel and 0xff)
                assertTrue("面板该深就深该浅就浅 $name", if (dark) rgb.max() < 90 else rgb.min() > 160)
                assertFalse("按键和面板分得开 $name", PlateColor.near(over(t.keyBackgroundColor, panel), panel, 8))
                for (key in listOf(t.keyBackgroundColor, t.altKeyBackgroundColor, t.accentKeyBackgroundColor)) {
                    val a = PlateColor.luminance(t.keyTextColor) + 0.05
                    val b = PlateColor.luminance(over(key, panel)) + 0.05
                    assertTrue("按键上的字看得清 $name", maxOf(a, b) / minOf(a, b) >= 4.0)
                }
            }
        }
    }

    @Test
    fun themeColorStaysOnFunctionKeysByDefault() {
        val blue = Plate(c(0xff1f2732))
        val kept = sample.onPlate(blue)
        val all = sample.onPlate(blue, keepKeys = false)
        for (page in listOf(0xff1f2732, 0xff111111, 0xff1a1110, 0xff10301a)) {
            val t = sample.onPlate(Plate(c(page)))
            val key = t.accentKeyBackgroundColor
            val (r, g, b) = Triple(key ushr 16 and 0xff, key ushr 8 and 0xff, key and 0xff)
            assertTrue("还是主题的橙棕色 $r $g $b", r > g && g > b)
            assertFalse("和面板分得开", PlateColor.near(key, t.backgroundColor, 12))
        }
        assertEquals("面板照样跟着页面", all.backgroundColor, kept.backgroundColor)
        assertFalse(sample.accentKeyBackgroundColor == all.accentKeyBackgroundColor)
    }

    @Test
    fun glassStaysClearOnlyWhenWhatsBehindFits() {
        val panel = c(0xffe4e5e9)
        fun alpha(behind: Long) = PlateColor.glassAlpha(c(behind), panel, 0.7f, 0.96f)
        assertEquals("后面就是页面：照平时那么透", 0.7f, alpha(0xfff8f8f8), 0.001f)
        assertTrue("后面是黑的：盖浓，不能透成脏灰", alpha(0xff000000) > 0.9f)
        for (behind in listOf(0xffffffff, 0xff808080, 0xff202020)) for (a in listOf(0.7f, 0.85f)) {
            val own = PlateColor.blend(c(behind), panel, a.toDouble())
            assertTrue(PlateColor.isPanel(own, panel, a))
            assertTrue("能从画面倒推出来", PlateColor.near(PlateColor.behind(own, panel, a), c(behind), 6))
        }
        assertFalse("还没滑到位，读到的是白页面", PlateColor.isPanel(c(0xffffffff), c(0xffe0e0e0), 0.7f))
        assertFalse("不透明时必须一样", PlateColor.isPanel(c(0xfff0f0f0), panel, 1f))
    }

    @Test
    fun sheenDoesNotHideThePanel() {
        // 2026-12-22 小米微信：玻璃盖 0.92，最上沿有高光，截图里是 f1f2f4，曾被当成「还没停稳」
        val panel = c(0xffe4e5e9)
        assertFalse(PlateColor.isPanel(c(0xfff1f2f4), panel, 0.92f))
        assertTrue(PlateColor.isPanel(c(0xfff1f2f4), panel, 0.92f, 0.35f))
        assertFalse("微信输入栏的白不是面板", PlateColor.isPanel(c(0xffffffff), panel, 0.92f, 0.35f))
        assertTrue("深色", PlateColor.isPanel(c(0xff39393a), c(0xff242425), 0.98f, 0.07f))
    }

    @Test
    fun functionKeysCalmDownOnGrayPages() {
        fun chroma(key: Int) = listOf(key ushr 16 and 0xff, key ushr 8 and 0xff, key and 0xff).let { it.max() - it.min() }
        val pink = c(0xfff6d9cf)
        assertTrue(chroma(PlateColor.settle(pink, c(0xffe9e9eb))) < chroma(PlateColor.settle(pink, c(0xfff3e4dd))))
        assertTrue("色相还在", chroma(PlateColor.settle(pink, c(0xffe9e9eb))) > 10)
    }

    @Test
    fun panelTakesThePagesHue() {
        fun rgb(c: Int) = Triple(c ushr 16 and 0xff, c ushr 8 and 0xff, c and 0xff)
        // 谷歌翻译浅色 / 深色、Google Photos 深色：淡淡的暖色，面板不能是冷灰
        for ((page, dark) in listOf(0xfff8e8e3 to false, 0xfffdf8f6 to false, 0xff1a1110 to true, 0xff271d1a to true)) {
            val (r, g, b) = rgb(PlateColor.panel(Plate(c(page)), dark))
            assertTrue("$r $g $b", r > g && g >= b)
        }
        val (r, _, b) = rgb(PlateColor.panel(Plate(c(0xff1f2732)), true))
        assertTrue("冷色页面跟着偏冷", b > r)
        // 黑白灰页面还是中性的
        for ((page, dark) in listOf(0xff000000 to true, 0xffffffff to false, 0xffededed to false, 0xff1e1e1e to true)) {
            val (x, y, z) = rgb(PlateColor.panel(Plate(c(page)), dark))
            assertTrue("$x $y $z", maxOf(x, y, z) - minOf(x, y, z) <= 6)
        }
    }

    @Test
    fun whiteIconsDoNotGrayOutADarkWallpaper() {
        // 真机桌面：深棕壁纸上有几个白图标
        val wallpaper = c(0xff1f1714)
        val edge = IntArray(300) { if (it in 40..130 || it in 160..260) c(0xffececec) else wallpaper }
        val plate = PlateColor.plateOf(listOf(edge)) { edge + IntArray(600) { wallpaper } }
        assertEquals("两头都是壁纸，就认壁纸", Plate(wallpaper), plate)
        val panel = PlateColor.panel(plate, true)
        assertTrue("深色面板不能发灰", (panel ushr 16 and 0xff) < 45)
    }

    @Test
    fun floatingBarIsNotSolid() {
        // 中间是输入条，两头露着壁纸：圆角外面不能用输入条的颜色补
        val row = IntArray(300) { if (it in 20..280) c(0xff1f1f1f) else c(0xff3d261e) }
        for (framed in listOf(true, false)) {
            val plate = PlateColor.plateOf(listOf(row), framed)
            assertEquals(c(0xff3d261e), plate.left)
            assertEquals(c(0xff3d261e), plate.right)
        }
        assertFalse(PlateColor.plateOf(listOf(row), framed = false).solid)
    }

    @Test
    fun panelsMatchTheApprovedPalette() {
        // 用户 2026-12-22 选定的样板：页面、深浅、面板
        for ((page, dark, want) in listOf(
            Triple(0xff0f1112, true, 0xff212023), Triple(0xff312016, true, 0xff272322), Triple(0xffffffff, false, 0xffe8eaec),
            Triple(0xff1e90ff, true, 0xff203348), Triple(0xff7b1fa2, true, 0xff3d2249), Triple(0xffeeeeee, false, 0xffe6e8ea),
            Triple(0xff1e2833, true, 0xff242529), Triple(0xff8f925a, true, 0xff383934), Triple(0xffffdfea, false, 0xffebe4e9)
        )) {
            val got = PlateColor.panel(Plate(c(page)), dark)
            assertTrue("${Integer.toHexString(c(page))} -> ${Integer.toHexString(got)}", PlateColor.near(got, c(want), 16))
        }
    }

    @Test
    fun floatingAssistantOverTheHomeScreen() {
        // 2026-12-22 用户录屏：桌面上叫出小爱，两头是深棕壁纸，中间是图标和白色输入框，键盘却闪成浅色
        val icons = listOf(0xffdeccb7, 0xffffffff, 0xffc06335, 0xff1a73e8, 0xffe8eef4).map(::c)
        val row = IntArray(1200) { if (it in 90..1110) icons[it / 37 % icons.size] else c(0xff1f1612) }
        val plate = PlateColor.plateOf(listOf(row, row, row)) { IntArray(3000) { c(0xffffffff) } }
        assertEquals(Plate(c(0xff1f1612)), plate)
        assertTrue("框里是黑字也不能变浅", PlateColor.isDark(plate.color, false))
    }

    @Test
    fun cornersKeepTheirOwnColors() {
        val two = IntArray(1200) { if (it < 600) c(0xffffffff) else c(0xff304050) }
        val plate = PlateColor.plateOf(listOf(two))
        assertEquals(c(0xffffffff) to c(0xff304050), plate.left to plate.right)
        assertEquals(plate, Plate.decode(plate.encode()))
        assertEquals("以前多记的一项不影响", plate, Plate.decode(plate.encode() + ",1"))
    }

    @Test
    fun landscapeCornersTakeThePageNotTheCard() {
        // vivo 横屏设置页实测：2376 宽，右边只有约 50 像素是页面，再往里是卡片
        val row = IntArray(594) { if (it < 220) c(0xff1e1d1a) else if (it < 581) c(0xff282623) else c(0xff181715) }
        val plate = PlateColor.plateOf(listOf(row, row, row), side = 9)
        assertEquals(c(0xff1e1d1a), plate.left)
        assertEquals(c(0xff181715), plate.right)
        // 竖屏卡片离屏幕边 36 像素：两头都是页面，就认页面
        val card = IntArray(270) { if (it in 9..260) c(0xff282623) else c(0xff181715) }
        assertEquals(Plate(c(0xff181715)), PlateColor.plateOf(listOf(card, card, card), side = 9))
    }

    @Test
    fun glassKnowsAPictureFromAWindowBackground() {
        val panel = c(0xff29231f)
        val wallpaper = listOf(0xff1f1612, 0xffc06335, 0xffdeccb7, 0xff1f1612, 0xffc06335).map(::c)
        fun flat(n: Int, behind: Long, a: Float) = IntArray(n) { PlateColor.blend(c(behind), panel, a.toDouble()) }
        for (a in listOf(0.7f, 0.92f)) {
            val picture = IntArray(150) { PlateColor.blend(wallpaper[it / 30], panel, a.toDouble()) }
            assertTrue("桌面壁纸 $a", PlateColor.showsPicture(picture, flat(50, 0xff1f1612, a), flat(50, 0xff1f1612, a), panel, a))
            assertTrue("底边一个颜色，左右不同 $a", PlateColor.showsPicture(flat(150, 0xff1f1612, a), flat(50, 0xff1f1612, a), flat(50, 0xffdeccb7, a), panel, a))
            // 小米上的深色网页：窗口底色是白的，导航条是黑的
            val side = flat(35, 0xffffffff, a) + flat(15, 0xff000000, a)
            assertFalse("上白下黑不是图片 $a", PlateColor.showsPicture(flat(150, 0xff000000, a), side, side, panel, a))
        }
        val keys = IntArray(150) { c(0xffffffff) }
        assertFalse("全是按键，看不到玻璃", PlateColor.showsPicture(keys, keys, keys, panel, 0.92f))
    }

    @Test
    fun rimIsNotMistakenForThePage() {
        // 微信实测：1749～1751 是键盘的亮边，1748 往上才是输入栏
        val rows = { y: Int -> if (y >= 1752) c(0xffe3e6e2) else if (y >= 1749) c(0xfff4f5f4) else c(0xffffffff) }
        assertEquals(1749, PlateColor.aboveRim(1752, rows))
        assertEquals("没有亮边就不动", 1752, PlateColor.aboveRim(1752) { if (it >= 1752) c(0xffe3e6e2) else c(0xffffffff) })
    }

    @Test
    fun wechatInputBoxDoesNotTurnTheKeyboardGreen() {
        // 2026-12-22 小米微信：中间白色输入框占大半，两头是输入栏的 f7f7f7，上面是花哨的聊天背景
        val row = IntArray(1200) { if (it in 145..935) c(0xffffffff) else c(0xfff7f7f7) }
        val plate = PlateColor.plateOf(listOf(row, row, row)) { IntArray(3000) { c(0xffa0ad88) } }
        assertEquals(Plate(c(0xfff7f7f7)), plate)
        val panel = PlateColor.panel(plate, false)
        val rgb = listOf(panel ushr 16 and 0xff, panel ushr 8 and 0xff, panel and 0xff)
        assertTrue("中性灰", rgb.max() - rgb.min() <= 3)
        // 两头颜色不一样的才是真图片
        val picture = IntArray(1200) { if (it in 145..935) c(0xffffffff) else if (it < 145) c(0xfff7f7f7) else c(0xff304050) }
        assertFalse(PlateColor.plateOf(listOf(picture)).solid)
    }

    @Test
    fun busyPicturesDoNotMuddyThePanel() {
        val panel = PlateColor.panel(Plate(c(0xff37a835), 0 to 0), true)
        val rgb = listOf(panel ushr 16 and 0xff, panel ushr 8 and 0xff, panel and 0xff)
        assertTrue(rgb.max() - rgb.min() <= 12)
        assertTrue(rgb.max() < 56)
    }

    @Test
    fun solidRowsStayExact() {
        val row = IntArray(300) { c(0xff101112) }
        assertEquals(Plate(c(0xff101112)), PlateColor.plateOf(listOf(row, row)))
        assertEquals(Plate(c(0xff101112)), Plate.decode(Plate(c(0xff101112)).encode()))
        val picture = Plate(c(0xff101112), c(0xffaabbcc) to c(0xff030201))
        assertEquals(picture, Plate.decode(picture.encode()))
        assertNull(Plate.decode("ff101112,picture"))
        assertNull(Plate.decode("乱写的"))
    }

    @Test
    fun accentTextStaysReadable() {
        for ((panel, text) in listOf(0xffe4e5e9 to 0xff1a1a1a, 0xff242425 to 0xffffffff)) for (c in listOf(0xffcc785c, 0xff4f7cac, 0xffb0742a)) {
            val got = PlateColor.luminance(PlateColor.legible(c.toInt(), panel.toInt(), text.toInt()))
            val on = PlateColor.luminance(panel.toInt())
            assertTrue((maxOf(got, on) + 0.05) / (minOf(got, on) + 0.05) >= 4.5)
        }
    }
}
