package org.fcitx.fcitx5.android.ui.main.settings.category

import android.view.MotionEvent
import org.fcitx.fcitx5.android.ui.main.settings.category.OutsideTouchGate.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class TryKeyboardBarTest {

    private fun gate() = OutsideTouchGate(touchSlop = 10f)

    @Test
    fun inactive_bar_passes_entire_gesture_through() {
        val g = gate()
        assertEquals(Decision.ForwardSuper, g.onTouch(MotionEvent.ACTION_DOWN, 100f, 200f, active = false, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.ForwardSuper, g.onTouch(MotionEvent.ACTION_MOVE, 100f, 205f, active = false, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.ForwardSuper, g.onTouch(MotionEvent.ACTION_UP, 100f, 205f, active = false, inControls = false, canScrollAtDown = true))
    }

    @Test
    fun touch_inside_controls_passes_through_even_if_dragged_outside() {
        val g = gate()
        assertEquals(Decision.ForwardSuper, g.onTouch(MotionEvent.ACTION_DOWN, 50f, 800f, active = true, inControls = true, canScrollAtDown = false))
        assertEquals(Decision.ForwardSuper, g.onTouch(MotionEvent.ACTION_MOVE, 200f, 200f, active = true, inControls = false, canScrollAtDown = false))
        assertEquals(Decision.ForwardSuper, g.onTouch(MotionEvent.ACTION_UP, 200f, 200f, active = true, inControls = false, canScrollAtDown = false))
    }

    @Test
    fun first_outside_tap_closes_and_second_tap_passes_through() {
        val g = gate()
        assertEquals(Decision.BufferDown, g.onTouch(MotionEvent.ACTION_DOWN, 100f, 200f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.Consume, g.onTouch(MotionEvent.ACTION_MOVE, 106f, 204f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.CloseAndConsume, g.onTouch(MotionEvent.ACTION_UP, 106f, 204f, active = true, inControls = false, canScrollAtDown = true))

        // 键盘收起后第二次点击正常放行给下方开关或设置项
        assertEquals(Decision.ForwardSuper, g.onTouch(MotionEvent.ACTION_DOWN, 100f, 200f, active = false, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.ForwardSuper, g.onTouch(MotionEvent.ACTION_UP, 100f, 200f, active = false, inControls = false, canScrollAtDown = true))
    }

    @Test
    fun outside_tap_on_non_scrollable_area_closes_and_consumes() {
        val g = gate()
        assertEquals(Decision.BufferDown, g.onTouch(MotionEvent.ACTION_DOWN, 40f, 40f, active = true, inControls = false, canScrollAtDown = false))
        assertEquals(Decision.CloseAndConsume, g.onTouch(MotionEvent.ACTION_UP, 40f, 40f, active = true, inControls = false, canScrollAtDown = false))
    }

    @Test
    fun vertical_drag_on_scrollable_list_forwards_to_scroll_without_closing() {
        val g = gate()
        assertEquals(Decision.BufferDown, g.onTouch(MotionEvent.ACTION_DOWN, 100f, 400f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.StartScroll, g.onTouch(MotionEvent.ACTION_MOVE, 102f, 360f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.ForwardScroll, g.onTouch(MotionEvent.ACTION_MOVE, 104f, 300f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.ForwardScroll, g.onTouch(MotionEvent.ACTION_UP, 104f, 300f, active = true, inControls = false, canScrollAtDown = true))
    }

    @Test
    fun horizontal_drag_closes_and_consumes_rest_of_gesture() {
        val g = gate()
        assertEquals(Decision.BufferDown, g.onTouch(MotionEvent.ACTION_DOWN, 100f, 400f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.CloseAndConsume, g.onTouch(MotionEvent.ACTION_MOVE, 150f, 405f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.Consume, g.onTouch(MotionEvent.ACTION_MOVE, 200f, 405f, active = false, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.Consume, g.onTouch(MotionEvent.ACTION_UP, 200f, 405f, active = false, inControls = false, canScrollAtDown = true))
    }

    @Test
    fun drag_on_non_scrollable_area_closes_and_consumes() {
        val g = gate()
        assertEquals(Decision.BufferDown, g.onTouch(MotionEvent.ACTION_DOWN, 100f, 400f, active = true, inControls = false, canScrollAtDown = false))
        assertEquals(Decision.CloseAndConsume, g.onTouch(MotionEvent.ACTION_MOVE, 100f, 340f, active = true, inControls = false, canScrollAtDown = false))
        assertEquals(Decision.Consume, g.onTouch(MotionEvent.ACTION_UP, 100f, 340f, active = false, inControls = false, canScrollAtDown = false))
    }

    @Test
    fun pointer_down_during_pending_closes_and_consumes_until_up() {
        val g = gate()
        assertEquals(Decision.BufferDown, g.onTouch(MotionEvent.ACTION_DOWN, 100f, 400f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.CloseAndConsume, g.onTouch(MotionEvent.ACTION_POINTER_DOWN, 200f, 400f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.Consume, g.onTouch(MotionEvent.ACTION_POINTER_UP, 200f, 400f, active = false, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.Consume, g.onTouch(MotionEvent.ACTION_UP, 100f, 400f, active = false, inControls = false, canScrollAtDown = true))
    }

    @Test
    fun cancel_during_pending_discards_without_closing() {
        val g = gate()
        assertEquals(Decision.BufferDown, g.onTouch(MotionEvent.ACTION_DOWN, 100f, 400f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.DiscardAndConsume, g.onTouch(MotionEvent.ACTION_CANCEL, 100f, 400f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.BufferDown, g.onTouch(MotionEvent.ACTION_DOWN, 100f, 400f, active = true, inControls = false, canScrollAtDown = true))
    }

    @Test
    fun becoming_inactive_mid_pending_discards_and_eats_rest_of_gesture() {
        val g = gate()
        assertEquals(Decision.BufferDown, g.onTouch(MotionEvent.ACTION_DOWN, 100f, 400f, active = true, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.DiscardAndConsume, g.onTouch(MotionEvent.ACTION_MOVE, 100f, 360f, active = false, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.Consume, g.onTouch(MotionEvent.ACTION_UP, 100f, 360f, active = false, inControls = false, canScrollAtDown = true))
        assertEquals(Decision.ForwardSuper, g.onTouch(MotionEvent.ACTION_DOWN, 100f, 400f, active = false, inControls = false, canScrollAtDown = true))
    }
}
