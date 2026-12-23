/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.candidates

import org.fcitx.fcitx5.android.input.candidates.horizontal.CandidatePull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidatePullTest {
    private val pull = CandidatePull(10f, 22f).apply { down(100f, 50f) }

    @Test
    fun a_downward_drag_fires_once() {
        assertNull(pull.move(101f, 55f) { true })
        assertFalse(pull.active)
        assertNull(pull.move(102f, 62f) { true })
        assertTrue(pull.active)
        assertEquals(true, pull.move(103f, 75f) { true })
        assertNull(pull.move(103f, 120f) { true })
        assertTrue(pull.active)
    }

    @Test
    fun sideways_and_diagonal_drags_are_left_to_scrolling() {
        assertNull(pull.move(140f, 52f) { true })
        assertNull(pull.move(125f, 70f) { true })
        assertFalse(pull.active)
    }

    /** 左右拖到一半手指往下掉，不能突然展开 */
    @Test
    fun a_sideways_drag_never_turns_into_a_pull() {
        assertNull(pull.move(130f, 52f) { true })
        assertNull(pull.move(130f, 160f) { true })
        assertFalse(pull.active)
        assertNull(pull.apply { down(100f, 50f) }.move(100f, 62f) { true })
        assertEquals(true, pull.move(100f, 80f) { true })
    }

    @Test
    fun nothing_to_do_in_that_direction() {
        assertNull(pull.move(100f, 10f) { it })
        assertFalse(pull.active)
        assertEquals(false, pull.apply { down(100f, 50f) }.move(100f, 20f) { !it })
    }
}
