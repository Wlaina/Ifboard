/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.data.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ThemePackTest {
    private fun theme(name: String, image: String) = ThemePreset.MaterialLight.deriveCustomNoBackground(name)
        .copy(backgroundImage = Theme.Custom.CustomBackground(image, image, cropRect = null))

    /** 别人分享的皮肤包不能把文件写到皮肤文件夹外面 */
    @Test
    fun packsCannotReachOutsideTheThemeFolder() {
        val t = plainNames(theme("../../files/config/x", "../../databases/clip"))
        assertEquals("x", t.name)
        assertEquals("clip", t.backgroundImage!!.srcFilePath)
        assertEquals("clip", plainNames(theme("a", "C:\\pic\\clip")).backgroundImage!!.croppedFilePath)
        assertEquals("ab12-cropped.png", plainNames(theme("a", "ab12-cropped.png")).backgroundImage!!.croppedFilePath)
        assertThrows(IllegalArgumentException::class.java) { plainNames(theme("..", "a")) }
    }

    /** 截图里靠最上面那条的颜色认出键盘；图片皮肤没有固定颜色 */
    @Test
    fun topStripColorMatchesWhatIsDrawn() {
        val skin = ThemePreset.MaterialLight
        assertEquals(skin.backgroundColor, skin.topColor(keyBorder = true))
        assertEquals(skin.barColor, skin.topColor(keyBorder = false))
        assertEquals(null, theme("a", "x.png").topColor(keyBorder = true))
        assertEquals(skin.barColor, skin.deriveCustomNoBackground("b").topColor(keyBorder = false))
    }

    /** 素净皮肤：所有键一个颜色，菜单栏和底板没有接缝 */
    @Test
    fun plainSkinsHaveNoSeams() {
        for (t in listOf(ThemePreset.PlainLight, ThemePreset.PlainDark)) {
            assertEquals(t.backgroundColor, t.barColor)
            assertEquals(t.backgroundColor, t.keyboardColor)
            assertEquals(t.keyBackgroundColor, t.altKeyBackgroundColor)
            assertEquals(t.keyBackgroundColor, t.accentKeyBackgroundColor)
        }
    }
}
