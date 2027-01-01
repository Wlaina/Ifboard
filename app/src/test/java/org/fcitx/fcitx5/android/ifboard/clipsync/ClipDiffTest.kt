package org.fcitx.fcitx5.android.ifboard.clipsync

import org.fcitx.fcitx5.android.ifboard.clipsync.ClipDiff.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipDiffTest {

    @Test
    fun nothingToDoWhenBothSidesMatch() {
        val p = ClipDiff.plan(listOf(Entry("a", 1)), listOf(Entry("a", 1)), Entry("a", 1), emptySet())
        assertTrue(p.pull.isEmpty() && p.push.isEmpty() && !p.useRemote)
    }

    @Test
    fun pullsAndPushesOnlyWhatIsMissing() {
        val p = ClipDiff.plan(
            remote = listOf(Entry("old", 1), Entry("r", 5)),
            local = listOf(Entry("l2", 4), Entry("l1", 3), Entry("sent", 2)),
            clip = Entry("l2", 4), known = setOf("old", "sent")
        )
        assertEquals(listOf(1), p.pull)
        assertEquals(listOf(1, 0), p.push) // 从旧到新
        assertTrue(p.useRemote)
    }

    @Test
    fun keepsNewerLocalClip() {
        val p = ClipDiff.plan(listOf(Entry("r", 5)), listOf(Entry("l", 9)), Entry("l", 9), emptySet())
        assertEquals(listOf(0), p.pull)
        assertEquals(listOf(0), p.push)
        assertFalse(p.useRemote)
    }

    @Test
    fun doesNotBringBackWhatWasReceivedBefore() {
        val p = ClipDiff.plan(listOf(Entry("r", 5)), emptyList(), null, setOf("r"))
        assertTrue(p.pull.isEmpty() && !p.useRemote)
    }

    @Test
    fun sameContentCountsOnce() {
        val p = ClipDiff.plan(emptyList(), listOf(Entry("a", 1), Entry("a", 2)), Entry("a", 2), emptySet())
        assertEquals(1, p.push.size)
    }

    @Test
    fun summaryText() {
        assertEquals("收到 2 条，传出 1 条", ClipDiff.summary(2, 1))
        assertEquals("同步完成", ClipDiff.summary(0, 0))
    }
}
