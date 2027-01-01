/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 可选词库学习管理（锁定词序不记新词、上屏后立即删掉不学习、删除候选恢复）单元测试
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DictLearnManagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun reset() {
        DictLearnManager.resetForTest()
    }

    @Test
    fun defer_off_flushes_immediately_like_existing_behavior() {
        val tracker = DictLearnManager.PendingTracker()
        val flushed = tracker.onCommit(
            text = "你好",
            deferEnabled = false,
            blocked = false,
            nextWordPrev = "嗯",
            nextWordCur = "你好",
            rimeText = "你好"
        )
        assertEquals(1, flushed.size)
        assertEquals("你好", flushed[0].text)
        assertNull(tracker.current)
        assertEquals(DictLearnManager.DeleteOutcome.Ignored, tracker.onBackspace(1))
    }

    @Test
    fun immediate_delete_after_commit_cancels_learning() {
        val tracker = DictLearnManager.PendingTracker()
        // 开启延迟学习：上屏中文词暂不结算
        assertTrue(
            tracker.onCommit(
                text = "拟好",
                deferEnabled = true,
                blocked = false,
                nextWordCur = "拟好",
                rimeText = "拟好"
            ).isEmpty()
        )
        // 立刻按 1 下退格删掉「好」：已破坏核心词，取消学习
        val out = tracker.onBackspace(1)
        assertTrue(out is DictLearnManager.DeleteOutcome.Cancelled)
        assertEquals("拟好", (out as DictLearnManager.DeleteOutcome.Cancelled).commit.rimeText)
        assertNull(tracker.flush())
    }

    @Test
    fun deleting_only_trailing_space_keeps_english_word_for_learning() {
        val tracker = DictLearnManager.PendingTracker()
        assertTrue(
            tracker.onCommit(
                text = "Ifboard ",
                deferEnabled = true,
                blocked = false,
                englishWord = "Ifboard"
            ).isEmpty()
        )
        // 删掉尾随空格（比如改打逗号）：不算删词
        assertEquals(DictLearnManager.DeleteOutcome.TrailingSpaceOnly, tracker.onBackspace(1))
        val committed = tracker.flush()
        assertNotNull(committed)
        assertEquals("Ifboard", committed?.englishWord)
    }

    @Test
    fun deleting_into_english_word_or_glide_delete_cancels_learning() {
        val tracker = DictLearnManager.PendingTracker()
        tracker.attachEnglishWord("tehword", sentenceStart = false, deferEnabled = true, blocked = false)
        assertEquals(DictLearnManager.DeleteOutcome.TrailingSpaceOnly, tracker.onBackspace(1))
        val out = tracker.onBackspace(1)
        assertTrue(out is DictLearnManager.DeleteOutcome.Cancelled)
        assertNull(tracker.flush())

        // 滑行删整词
        tracker.onCommit(text = "wrongword ", deferEnabled = true, blocked = false, englishWord = "wrongword")
        val glideOut = tracker.onDeletedText("wrongword")
        assertTrue(glideOut is DictLearnManager.DeleteOutcome.Cancelled)
        assertNull(tracker.flush())
    }

    @Test
    fun next_commit_flushes_previous_unmodified_word_and_blocked_never_records() {
        val tracker = DictLearnManager.PendingTracker()
        assertTrue(tracker.onCommit(text = "第一", deferEnabled = true, blocked = false, rimeText = "第一").isEmpty())
        val flushed = tracker.onCommit(text = "第二", deferEnabled = true, blocked = false, rimeText = "第二")
        assertEquals(listOf("第一"), flushed.map { it.text })
        assertEquals("第二", tracker.flush()?.text)

        // 锁定/隐私模式下什么都不记
        assertTrue(tracker.onCommit(text = "私密", deferEnabled = true, blocked = true, englishWord = "secret").isEmpty())
        assertNull(tracker.current)
        assertNull(tracker.flush())
    }

    @Test
    fun lock_mode_freezes_word_order_and_blocks_new_words_while_keeping_existing() {
        val rimeDir = tmp.newFolder("rime_lock")
        File(rimeDir, WordLearner.LEARN_FILE).writeText(
            "AlphaWord\t5\t1000\n" +
                "Alphanumeric\t2\t1000\n"
        )
        File(rimeDir, WordLearner.MANUAL_FILE).writeText("myid = me@example.com\n")
        WordLearner.loadForTest(rimeDir)

        // 锁定前确认原有排序和区分 manual vs learned
        val before = WordLearner.completeDetailed("alp", asyncReload = false)
        assertEquals(listOf("AlphaWord", "Alphanumeric"), before.map { it.word })
        assertTrue(before.all { !it.isManual })
        assertTrue(WordLearner.isLearnedWord("AlphaWord"))
        assertFalse(WordLearner.isLearnedWord("me@example.com"))

        // 锁定时：不能学习新词，也不能改变现有词次数与顺序
        assertFalse(WordLearner.learnLocked("BrandNewWord", locked = true))
        repeat(10) { assertFalse(WordLearner.learnLocked("Alphanumeric", locked = true)) }
        assertFalse(WordLearner.isKnown("BrandNewWord"))
        assertEquals(5, WordLearner.learnedCount("AlphaWord"))
        assertEquals(2, WordLearner.learnedCount("Alphanumeric"))
        assertEquals(
            listOf("AlphaWord", "Alphanumeric"),
            WordLearner.complete("alp", asyncReload = false)
        )

        // 标记文件同步
        DictLearnManager.syncFlag(rimeDir, DictLearnManager.FLAG_LOCK, true)
        assertTrue(File(rimeDir, DictLearnManager.FLAG_LOCK).isFile)
        DictLearnManager.syncFlag(rimeDir, DictLearnManager.FLAG_LOCK, false)
        assertFalse(File(rimeDir, DictLearnManager.FLAG_LOCK).exists())
    }

    @Test
    fun deleted_candidate_capture_and_restore_covers_rime_and_english() {
        val rimeDir = tmp.newFolder("rime_restore")
        File(rimeDir, WordLearner.LEARN_FILE).writeText("CustomTerm\t4\t1000\n")
        WordLearner.loadForTest(rimeDir)

        // 1) 英文自学习词删除 -> 恢复后重回词库且保留原次数
        val prevCount = WordLearner.learnedCount("CustomTerm")
        assertEquals(4, prevCount)
        WordLearner.blockAndDelete(rimeDir, listOf("CustomTerm"))
        assertFalse(WordLearner.isLearnedWord("CustomTerm"))
        val enDel = DictLearnManager.recordEnglishDelete(rimeDir, "CustomTerm", prevCount, nowMs = 100L)
        assertEquals(1, DictLearnManager.readDeletedHistory(rimeDir).size)

        assertTrue(DictLearnManager.restoreCandidate(rimeDir, enDel))
        assertTrue(WordLearner.isLearnedWord("CustomTerm"))
        assertEquals(4, WordLearner.learnedCount("CustomTerm"))
        assertTrue(DictLearnManager.readDeletedHistory(rimeDir).isEmpty())

        // 2) Rime userdb 删除快照（带编码）-> 捕获 -> 恢复入队
        File(rimeDir, DictLearnManager.FILE_LAST_DELETED).writeText("1001\tuserdb\t你好世界\tni hao shi jie \t6\n")
        val zhDel = DictLearnManager.captureNewRimeDelete(rimeDir, seqBefore = 1000L, nowMs = 200L)
        assertNotNull(zhDel)
        assertEquals(DictLearnManager.DeletedKind.RIME_USERDB, zhDel!!.kind)
        assertEquals("你好世界", zhDel.text)
        assertEquals("ni hao shi jie ", zhDel.customCode)
        // 相同 seq 不重复捕获
        assertNull(DictLearnManager.captureNewRimeDelete(rimeDir, seqBefore = 1001L, nowMs = 201L))

        assertTrue(DictLearnManager.restoreCandidate(rimeDir, zhDel))
        val queueText = File(rimeDir, DictLearnManager.FILE_RESTORE_QUEUE).readText()
        assertTrue(queueText.contains("userdb\t你好世界\tni hao shi jie \t6"))
        assertTrue(DictLearnManager.readDeletedHistory(rimeDir).isEmpty())

        // 3) 缺少真实编码的 userdb 记录不得被当作可恢复项（不做假功能）
        File(rimeDir, DictLearnManager.FILE_LAST_DELETED).writeText("1002\tuserdb\t整句无码\t\t3\n")
        assertNull(DictLearnManager.captureNewRimeDelete(rimeDir, seqBefore = 1001L, nowMs = 202L))

        // 4) Rime 屏蔽表词删除快照 -> 恢复同时解除屏蔽表并写入 Rime 恢复队列
        WordLearner.writeBlocked(rimeDir, setOf("blockedword"))
        File(rimeDir, DictLearnManager.FILE_LAST_DELETED).writeText("1003\tblock\tBlockedWord\t\t3\n")
        val blkDel = DictLearnManager.captureNewRimeDelete(rimeDir, seqBefore = 1001L, nowMs = 203L)
        assertNotNull(blkDel)
        assertTrue(DictLearnManager.restoreCandidate(rimeDir, blkDel!!))
        assertFalse(WordLearner.readBlocked(rimeDir).contains("blockedword"))
        assertTrue(File(rimeDir, DictLearnManager.FILE_RESTORE_QUEUE).readText().contains("block\tBlockedWord\t\t3"))

        // 5) 取消文件写出格式
        DictLearnManager.writeRimeCancel(rimeDir, "误打词")
        val cancelLine = File(rimeDir, DictLearnManager.FILE_CANCEL).readText().trim()
        assertTrue(cancelLine.endsWith("\t误打词"))
    }
}
