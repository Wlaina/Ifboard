package org.fcitx.fcitx5.android.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BorderBeamTest {
    /** 「一直很淡」：任何时候都不会亮起来，转得也匀 */
    @Test
    fun dimModeNeverFlares() {
        val dim = BorderBeam.Mode.Dim
        var t = 0f
        while (t < 20_000f) {
            assertTrue(BorderBeam.strength(t, dim) <= dim.rest + 1e-4f)
            t += 50f
        }
        assertEquals(dim.rest, BorderBeam.strength(10_000f, dim), 1e-4f)
        assertEquals(360f, BorderBeam.angle(dim.lapMs, dim), 0.1f)
    }

    @Test
    fun fadesInAndOutWithoutJumps() {
        val end = BorderBeam.DURATION_MS.toFloat()
        assertEquals(0f, BorderBeam.strength(0f), 0f)
        assertEquals(0f, BorderBeam.strength(end), 0f)
        assertEquals(1f, BorderBeam.strength(end / 2), 0f)
        var last = 0f
        var ms = 0f
        while (ms <= end) {
            val now = BorderBeam.strength(ms)
            assertTrue("jump at $ms", kotlin.math.abs(now - last) < 0.05f)
            last = now
            ms += 8f
        }
    }

    @Test
    fun goesAroundOnceOrTwice() {
        assertTrue(BorderBeam.angle(BorderBeam.DURATION_MS.toFloat()) in 360f..720f)
    }

    @Test
    fun alwaysOnSettlesSmoothly() {
        for (mode in listOf(BorderBeam.Mode.Always, BorderBeam.Mode.Faint)) {
            assertEquals(1f, BorderBeam.strength(1500f, mode), 0f)
            assertEquals(mode.rest, BorderBeam.strength(3_600_000f, mode), 1e-4f)
            var angle = BorderBeam.angle(0f, mode)
            var light = 0f
            var step = Float.NaN
            var ms = 8f
            while (ms <= 8000f) {
                val a = BorderBeam.angle(ms, mode)
                val s = BorderBeam.strength(ms, mode)
                assertTrue("backwards at $ms", a > angle)
                if (!step.isNaN()) assertTrue("speed jumps at $ms", kotlin.math.abs(a - angle - step) < 0.03f)
                assertTrue("light jumps at $ms", kotlin.math.abs(s - light) < 0.05f)
                step = a - angle
                angle = a
                light = s
                ms += 8f
            }
        }
    }

    @Test
    fun followsTheEdgeWithoutTurningBack() {
        // 从右上角起的一圈，每 10 度一段，中间跨过 180 / -180
        val raw = FloatArray(36) { ((-45f + it * 10f + 180f) % 360f) - 180f }
        val h = BorderBeam.unwrap(raw, 135f)
        assertEquals(135f, h[0], 0.01f)
        assertEquals("正好一圈", 360f, h.last() - h[0], 0.01f)
        for (i in 1 until h.size) assertTrue(h[i] > h[i - 1])
        assertEquals(h[0], BorderBeam.heading(h, 2f), 0.01f)
        assertEquals(h[0] + 180f, BorderBeam.heading(h, 1.5f), 0.01f)
    }

    @Test
    fun lightHasASharpHeadAndALongTail() {
        val head = BorderBeam.HEAD
        assertEquals(1f, BorderBeam.band(head, head, 0.38f), 1e-4f)
        assertTrue(BorderBeam.band(head - 0.1f, head, 0.38f) > BorderBeam.band(head + 0.04f, head, 0.38f))
        assertEquals("颜色圈首尾接得上", BorderBeam.band(0f, head, 0.38f), BorderBeam.band(1f, head, 0.38f), 1e-4f)
    }

    @Test
    fun greyPagesHaveNoColorToTake() {
        assertTrue(!BorderBeam.colorful(0xff101113.toInt()))
        assertTrue(!BorderBeam.colorful(0xffffffff.toInt()))
        assertTrue(BorderBeam.colorful(0xff2f6fe0.toInt()))
    }

    @Test
    fun cornerFollowsTheScreen() {
        assertEquals(134, BorderBeam.cornerAbove(134, 0))
        assertEquals("直角屏", 0, BorderBeam.cornerAbove(0, 0))
        assertEquals("手势条垫高一点", 74, BorderBeam.cornerAbove(134, 60))
        assertEquals("三键导航栏在下面", 0, BorderBeam.cornerAbove(100, 144))
        assertEquals("键盘还没排好时位置可能是负的", 134, BorderBeam.cornerAbove(134, -20))
    }
}
