package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateSlideTest {
    private fun tracker() = CandidateSlideTracker(30f, 10f).apply { down(100f, 50f) }

    @Test
    fun a_tap_with_a_little_wobble_is_not_a_slide() {
        val t = tracker()
        assertFalse(t.move(106f, 52f))
        assertFalse(t.active)
    }

    @Test
    fun vertical_moves_are_left_to_the_key() {
        val t = tracker()
        t.move(112f, 80f)
        assertFalse(t.active)
    }

    @Test
    fun sliding_right_walks_through_candidates_and_back() {
        val t = tracker()
        val seen = ArrayList<Int>()
        var x = 100f
        while (x < 210f) { x += 3f; if (t.move(x, 50f)) seen.add(t.index) }
        assertEquals(listOf(1, 2, 3, 4), seen)
        seen.clear()
        while (x > 60f) { x -= 3f; if (t.move(x, 50f)) seen.add(t.index) }
        assertEquals(listOf(3, 2, 1, 0, CandidateSlideTracker.CANCEL), seen)
    }

    @Test
    fun sliding_left_first_picks_nothing() {
        val t = tracker()
        t.move(85f, 50f)
        assertTrue(t.active)
        assertEquals(CandidateSlideTracker.CANCEL, t.index)
    }

    @Test
    fun going_past_the_last_word_comes_back_at_once() {
        val t = tracker()
        t.move(115f, 50f)
        t.move(400f, 50f)
        t.clamp(2, 400f)
        assertEquals(2, t.index)
        assertTrue(t.move(375f, 50f))
        assertEquals(1, t.index)
    }
}
