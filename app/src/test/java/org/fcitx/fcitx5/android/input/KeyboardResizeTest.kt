package org.fcitx.fcitx5.android.input

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardResizeTest {
    private val px = { p: Int -> 100 + p * 20 }

    @Test
    fun picksTheClosestPercent() {
        assertEquals(27, KeyboardResize.percentFor(px(27), 18, 90, px))
        assertEquals(27, KeyboardResize.percentFor(px(27) + 9, 18, 90, px))
        assertEquals(28, KeyboardResize.percentFor(px(27) + 11, 18, 90, px))
    }

    @Test
    fun staysInRange() {
        assertEquals(18, KeyboardResize.percentFor(0, 18, 90, px))
        assertEquals(90, KeyboardResize.percentFor(99999, 18, 90, px))
    }
}
