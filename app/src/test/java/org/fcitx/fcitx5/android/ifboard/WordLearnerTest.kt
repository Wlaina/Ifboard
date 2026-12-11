/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 自学习新词管理与共享屏蔽表单元测试
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WordLearnerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun blocked_words_are_excluded_from_complete_learn_isKnown_and_listing() {
        val rimeDir = tmp.newFolder("rime_learn")
        File(rimeDir, WordLearner.LEARN_FILE).writeText(
            "Ifboard\t5\t1000\n" +
                "Kotlin\t3\t2000\n"
        )
        val syncDev = File(rimeDir, "sync/PC-01").apply { mkdirs() }
        File(syncDev, "ifb_learn.userdb.txt").writeText(
            "# Rime user dictionary\n" +
                "ifboard \tIfboard\tc=7 d=1 t=1\n" +
                "weasel \tWeasel\tc=4 d=1 t=1\n"
        )
        File(rimeDir, WordLearner.MANUAL_FILE).writeText(
            "# manual\n" +
                "CustomMail@example.com\n"
        )

        WordLearner.loadForTest(rimeDir)

        // 未屏蔽时：能列出来、能补全、isKnown 为 true
        val initial = WordLearner.listLearned(rimeDir)
        assertEquals(listOf("Ifboard", "Weasel", "Kotlin"), initial.map { it.word })
        assertEquals(listOf(7, 4, 3), initial.map { it.count })
        assertTrue(WordLearner.isKnown("ifboard"))
        assertTrue(WordLearner.complete("ifb", asyncReload = false).contains("Ifboard"))
        assertTrue(WordLearner.complete("wea", asyncReload = false).contains("Weasel"))

        // 删除 Ifboard（不区分大小写）
        WordLearner.blockAndDelete(rimeDir, listOf("IFBOARD"))

        assertFalse(WordLearner.isKnown("Ifboard"))
        assertFalse(WordLearner.isKnown("ifboard"))
        assertFalse(WordLearner.complete("ifb", asyncReload = false).contains("Ifboard"))
        // 不再重新学习
        assertFalse(WordLearner.learnLocked("Ifboard"))
        assertFalse(WordLearner.learnLocked("ifboard"))
        // 本机 ifb_learn_en.txt 已移除 Ifboard，仍保留 Kotlin
        val enText = File(rimeDir, WordLearner.LEARN_FILE).readText()
        assertFalse(enText.contains("Ifboard", ignoreCase = true))
        assertTrue(enText.contains("Kotlin"))
        // 屏蔽表文件已写入
        assertTrue(WordLearner.readBlocked(rimeDir).contains("ifboard"))
        // 列表不再显示 Ifboard
        assertEquals(listOf("Weasel", "Kotlin"), WordLearner.listLearned(rimeDir).map { it.word })

        // 全部清除
        val cleared = WordLearner.clearAllLearned(rimeDir)
        assertEquals(2, cleared)
        assertTrue(WordLearner.listLearned(rimeDir).isEmpty())
        assertFalse(WordLearner.isKnown("Weasel"))
        assertFalse(WordLearner.isKnown("Kotlin"))
        assertTrue(WordLearner.complete("wea", asyncReload = false).isEmpty())
        assertTrue(WordLearner.complete("kot", asyncReload = false).isEmpty())
        // 个人补全词条不受屏蔽表影响
        assertTrue(WordLearner.isKnown("custommail@example.com"))
    }
}
