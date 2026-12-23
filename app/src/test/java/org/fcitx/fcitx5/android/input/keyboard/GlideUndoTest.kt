package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GlideUndoTest {
    @Test
    fun erasesOnlyTheGlidedPart() {
        assertEquals(4, GlideUndo.keysToErase("ceui", "ce ui", ""))
        assertEquals(4, GlideUndo.keysToErase("ceui", "", "ni hc ce ui"))
        assertEquals(5, GlideUndo.keysToErase("nihao", "ni'hao"))
    }

    @Test
    fun fallsBackWhenCompositionChanged() {
        assertEquals(0, GlideUndo.keysToErase("ceui", "", "")) // 已经上屏了
        assertEquals(0, GlideUndo.keysToErase("ceui", "ce shi")) // 显示的是全拼，数不准就别多删
        assertEquals(0, GlideUndo.keysToErase("ceui", "测 ui"))
    }

    @Test
    fun onlyTheNextKeyCounts() {
        GlideUndo.glidedWord("hello")
        assertEquals("hello", GlideUndo.take()?.text)
        assertNull(GlideUndo.take())
    }
}
