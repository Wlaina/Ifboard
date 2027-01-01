package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideGateTest {
    private val w = 100f
    private val h = 140f

    private fun starts(
        dx: Float, along: Float, path: Float, t: Long = 120, over: Boolean = false, custom: Boolean = false,
        level: GlideSensitivity = GlideSensitivity.Standard
    ) = GlideGate.starts(dx, along, path, t, over, w, h, custom, level)

    @Test
    fun short_straight_flick_is_left_to_the_key() {
        assertFalse(starts(dx = 20f, along = 120f, path = 125f))
        assertFalse(starts(dx = 20f, along = 190f, path = 200f, over = true))
    }

    @Test
    fun sideways_stroke_is_a_glide() {
        assertTrue(starts(dx = 60f, along = 0f, path = 62f))
        assertTrue(starts(dx = 45f, along = 10f, path = 50f, over = true))
    }

    @Test
    fun custom_swipe_wins_over_slanted_glide() {
        // 斜着往下一划，手指已经到了下一行：设了动作的键当成下滑，没设的当成滑行
        assertFalse(starts(dx = 70f, along = 140f, path = 160f, over = true, custom = true))
        assertTrue(starts(dx = 70f, along = 140f, path = 160f, over = true, custom = false))
        // 划了很久、绕了远路：就算设了动作也是滑行
        assertTrue(starts(dx = 70f, along = 140f, path = 400f, over = true, custom = true))
        assertTrue(starts(dx = 60f, along = 140f, path = 180f, t = 600, over = true, custom = true))
    }

    @Test
    fun low_sensitivity_needs_a_longer_stroke() {
        assertTrue(starts(dx = 50f, along = 0f, path = 55f))
        assertFalse(starts(dx = 50f, along = 0f, path = 55f, level = GlideSensitivity.Low))
        assertFalse(starts(dx = 60f, along = 0f, path = 70f, over = true, level = GlideSensitivity.Low))
        assertTrue(starts(dx = 110f, along = 0f, path = 120f, over = true, level = GlideSensitivity.Low))
    }

    @Test
    fun shortFirstTapCanDriftButLongerGlidesStillStart() {
        assertFalse(starts(55f, 0f, 60f, t = 50, over = true))
        assertTrue(GlideGate.quickTapSlack(50, w) >= 60f)
        assertTrue(starts(90f, 0f, 95f, t = 50, over = true))
        assertTrue(starts(55f, 0f, 60f, t = 120, over = true))
        assertTrue(GlideGate.quickTapSlack(120, w) == 0f)
    }

    @Test
    fun firstLetterOverlapRaisesTapSlackPastQuickTapCutoff() {
        // 复现事件链：冷启动(t=1000, lastTapUp=0) 按下首字母 t/y/h/g -> t=1035 第二指按下构成重叠
        // -> t=1085 (>75ms) 第一指回撤 55px 抬手或触发提前释放，不应因 slipped 丢弃首字母
        val downBusy = GlideGate.typingBusy(eventTime = 1000L, lastTapUp = 0L, overlapping = false)
        assertEquals(0f, downBusy, 1e-4f)
        var firstKeySlack = GlideGate.tapSlack(GlideSensitivity.Standard, downBusy) * w
        assertEquals(42f, firstKeySlack, 1e-3f)

        val overlapBusy = GlideGate.typingBusy(eventTime = 1035L, lastTapUp = 0L, overlapping = true)
        assertEquals(1f, overlapBusy, 1e-4f)
        val overlapSlack = GlideGate.tapSlack(GlideSensitivity.Standard, overlapBusy) * w
        firstKeySlack = maxOf(firstKeySlack, overlapSlack)

        val slackAt85ms = maxOf(firstKeySlack, GlideGate.quickTapSlack(85L, w))
        assertTrue("重叠首字母超过 75ms 回撤 55px 仍应保留", 55f <= slackAt85ms)
        assertTrue("重叠首字母短时回撤 75px 仍应保留", 75f <= maxOf(firstKeySlack, GlideGate.quickTapSlack(60L, w)))
        assertFalse("故意大幅拖离键位仍应取消", 130f <= slackAt85ms)
    }

    @Test
    fun earlyFalseGlideRecoversWhenSecondFingerHitsAnotherLetter() {
        // 复现事件链：冷启动按下 t -> t=78ms 略微漂移 52px 进入相邻键触发早期滑行
        // -> t=90ms 第二指迅速落在 h/y/a 等另一字母键，必须撤销滑行并保留首字母
        assertTrue(starts(dx = 52f, along = 0f, path = 52f, t = 78L, over = true))
        assertTrue(
            GlideGate.shouldRecoverAsOverlapTap(
                pathLen = 52f, elapsed = 90L, keyW = w, secondOnOtherLetter = true
            )
        )
        // 正常长距离或长时间单指滑行中途误触第二指，不打断真实滑行
        assertFalse(
            GlideGate.shouldRecoverAsOverlapTap(
                pathLen = 190f, elapsed = 90L, keyW = w, secondOnOtherLetter = true
            )
        )
        assertFalse(
            GlideGate.shouldRecoverAsOverlapTap(
                pathLen = 60f, elapsed = 240L, keyW = w, secondOnOtherLetter = true
            )
        )
        // 第二指落在同一键或非字母区，不触发重叠挽救
        assertFalse(
            GlideGate.shouldRecoverAsOverlapTap(
                pathLen = 52f, elapsed = 90L, keyW = w, secondOnOtherLetter = false
            )
        )
    }
}
