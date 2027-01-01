package org.fcitx.fcitx5.android.input.keyboard

import android.view.MotionEvent
import org.fcitx.fcitx5.android.input.keyboard.TwoFingerPad.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabletGestureTest {

    private fun pad() = TwoFingerPad(1f).apply {
        onEvent(MotionEvent.ACTION_DOWN, floatArrayOf(300f), floatArrayOf(100f), 0)
        onEvent(MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(300f, 500f), floatArrayOf(100f, 100f), 60)
    }

    private fun TwoFingerPad.move(x1: Float, y1: Float, x2: Float, y2: Float) =
        onEvent(MotionEvent.ACTION_MOVE, floatArrayOf(x1, x2), floatArrayOf(y1, y2), 120)

    @Test
    fun same_direction_moves_cursor() {
        val p = pad()
        assertEquals(Result.Ignore, p.move(305f, 100f, 505f, 100f))
        assertEquals(Result.Start, p.move(320f, 100f, 520f, 100f))
        assertEquals(Result.Move, p.move(350f, 100f, 550f, 100f))
        assertEquals(2, p.dx)
        assertEquals(Result.End, p.onEvent(MotionEvent.ACTION_POINTER_UP, floatArrayOf(350f, 550f), floatArrayOf(100f, 100f), 300))
        assertEquals(Result.Swallow, p.onEvent(MotionEvent.ACTION_UP, floatArrayOf(350f), floatArrayOf(100f), 320))
    }

    @Test
    fun spreading_splits_and_pinching_merges() {
        assertEquals(Result.Split, pad().move(270f, 102f, 530f, 98f))
        assertEquals(Result.Merge, pad().move(330f, 102f, 470f, 98f))
    }

    @Test
    fun noop_split_or_merge_does_not_cancel_overlapping_typing() {
        // 未分体时双拇指相向靠拢去够中间 t/y/h/g，不应触发无效 Merge 取消按键
        val unsplit = pad().apply { splitActive = false }
        assertEquals(Result.Ignore, unsplit.move(330f, 102f, 470f, 98f))
        // 未分体时双指向外拉开仍正常分体
        val unsplitSpread = pad().apply { splitActive = false }
        assertEquals(Result.Split, unsplitSpread.move(270f, 102f, 530f, 98f))
        // 已分体时双指向外拉开不应触发无效 Split 取消按键，向内捏拢仍正常合并
        val split = pad().apply { splitActive = true }
        assertEquals(Result.Ignore, split.move(270f, 102f, 530f, 98f))
        val splitPinch = pad().apply { splitActive = true }
        assertEquals(Result.Merge, splitPinch.move(330f, 102f, 470f, 98f))
    }

    @Test
    fun after_split_the_same_touch_does_nothing_else() {
        val p = pad()
        assertEquals(Result.Split, p.move(270f, 100f, 530f, 100f))
        assertEquals(Result.Swallow, p.move(200f, 100f, 460f, 100f))
        assertFalse(p.onHold())
    }

    @Test
    fun disabled_gestures_are_left_to_the_keys() {
        val a = pad().apply { splitEnabled = false }
        assertEquals(Result.Ignore, a.move(270f, 100f, 530f, 100f))
        val b = pad().apply { cursorEnabled = false }
        assertEquals(Result.Ignore, b.move(330f, 100f, 530f, 100f))
        assertFalse(b.onHold())
    }

    @Test
    fun holding_two_fingers_starts_the_cursor() {
        val p = pad()
        p.move(302f, 101f, 499f, 100f)
        assertTrue(p.onHold())
        assertEquals(Result.Move, p.move(330f, 100f, 530f, 100f))
    }

    @Test
    fun late_second_finger_is_typing() {
        val p = TwoFingerPad(1f)
        p.onEvent(MotionEvent.ACTION_DOWN, floatArrayOf(300f), floatArrayOf(100f), 0)
        p.onEvent(MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(300f, 500f), floatArrayOf(100f, 100f), 400)
        assertEquals(Result.Ignore, p.move(330f, 100f, 530f, 100f))
    }

    @Test
    fun split_falls_between_t_and_y() {
        assertEquals(5, SplitLayout.splitIndex(FloatArray(10) { 0.1f }))
        assertEquals("大平板横屏想空多宽都行", 0.7f, SplitLayout.limitGap(0.7f, 1280f), 1e-3f)
        assertEquals("竖屏两半也不会比手机窄", 0.6f, SplitLayout.limitGap(0.7f, 800f), 1e-3f)
        assertEquals(0.24f, SplitLayout.limitGap(0.24f, 800f), 1e-3f)
        assertEquals(5, SplitLayout.splitIndex(FloatArray(9) { 0.1f })) // A S D F G | H J K L
        assertEquals(5, SplitLayout.splitIndex(floatArrayOf(.15f, .1f, .1f, .1f, .1f, .1f, .1f, .1f, .15f))) // ⇧ Z X C V | B N M ⌫
        assertEquals(-1, SplitLayout.splitIndex(floatArrayOf(.15f, .1f, .1f, 0f, .1f, .15f)))
    }

    /** 分开后 G、V 两边都有：三排都是左五右五，上下对齐 */
    @Test
    fun split_repeats_the_middle_letter() {
        val top: List<Char?> = "qwertyuiop".toList()
        val home: List<Char?> = "asdfghjkl".toList()
        val bottom = listOf(null) + "zxcvbnm".toList() + listOf(null)
        assertEquals(-1, SplitLayout.twinIndex(top))
        assertEquals('g', home[SplitLayout.twinIndex(home)])
        assertEquals('v', bottom[SplitLayout.twinIndex(bottom)])
        assertEquals(-1, SplitLayout.twinIndex(listOf(null, null, null, null, null)))

        val h = SplitLayout.twinWidths(FloatArray(9) { .1f }, home, 4)
        assertEquals(10, h.size)
        assertEquals(5, SplitLayout.splitIndex(h))
        val b = SplitLayout.twinWidths(floatArrayOf(.15f, .1f, .1f, .1f, .1f, .1f, .1f, .1f, .15f), bottom, 4)
        assertEquals(1f, b.sum(), 1e-4f)
        assertEquals(.1f, b.first(), 1e-4f)
        assertEquals(5, SplitLayout.splitIndex(b))
    }
}
