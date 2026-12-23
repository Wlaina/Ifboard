package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.input.cursor.CursorPad
import org.fcitx.fcitx5.android.input.cursor.CursorStep
import org.fcitx.fcitx5.android.input.cursor.LineEdge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CursorPadTest {

    /** 一路走完，数出左右、上下各走了几格 */
    private fun walk(vararg points: Pair<Float, Float>): Pair<Int, Int> {
        val pad = CursorPad(10f, 22f)
        pad.start(points[0].first, points[0].second)
        var x = 0
        var y = 0
        for (i in 1 until points.size) {
            val (ax, ay) = points[i - 1]
            val (bx, by) = points[i]
            for (k in 1..20) if (pad.move(ax + (bx - ax) * k / 20, ay + (by - ay) * k / 20)) {
                x += pad.dx
                y += pad.dy
            }
        }
        return x to y
    }

    @Test
    fun straight_lines_count_steps() {
        assertEquals(10 to 0, walk(0f to 0f, 105f to 0f))
        assertEquals(0 to -4, walk(0f to 0f, 0f to -90f))
    }

    @Test
    fun wobble_while_changing_lines_does_not_move_sideways() {
        assertEquals(0 to 4, walk(0f to 0f, 9f to 45f, 0f to 90f))
        assertEquals(0 to -3, walk(0f to 0f, 12f to -70f))
    }

    @Test
    fun drift_while_moving_sideways_does_not_change_lines() {
        assertEquals(0, walk(0f to 0f, 200f to 26f).second)
    }

    @Test
    fun a_clear_turn_changes_direction() {
        val (x, y) = walk(0f to 0f, 60f to 0f, 60f to 70f, 0f to 70f)
        assertTrue("x=$x", x in -1..2)
        assertTrue("y=$y", y in 2..3)
    }

    @Test
    fun top_line_keeps_the_cursor() {
        assertTrue(LineEdge.thrownToStart("第一行的字", true, 100f, 0f))
        assertTrue(LineEdge.thrownToStart("第一行的字", true, null, null))
        // 折行的第二行开头，上一行的开头是真的
        assertFalse(LineEdge.thrownToStart("很长的一段自动折行", true, 0f, 0f))
        // 前面有换行：不在第一行
        assertFalse(LineEdge.thrownToStart("\n第二行", true, 60f, 0f))
        assertFalse(LineEdge.thrownToStart("第一行的字", false, 100f, 50f))
    }

    @Test
    fun last_line_keeps_the_cursor() {
        assertTrue(LineEdge.thrownToEnd("上一行\n前", "后面", true, 20f, 60f))
        // 最后一行比较短，落在它的末尾是对的
        assertFalse(LineEdge.thrownToEnd("很长", "的一段折行", true, 200f, 40f))
        assertFalse(LineEdge.thrownToEnd("第一行", "剩下\n短", true, 200f, 40f))
        assertTrue(LineEdge.thrownToEnd("你", "好", true, null, null))
        assertFalse(LineEdge.thrownToEnd("字".repeat(30), "尾", true, null, null))
    }

    @Test
    fun emoji_is_one_step() {
        assertEquals(2, CursorStep.left("a😀"))
        assertEquals(2, CursorStep.right("😀a"))
        assertEquals(1, CursorStep.left("你好"))
        assertEquals(0, CursorStep.right(""))
    }
}
