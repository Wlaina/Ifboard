/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.fcitx.fcitx5.android.ifboard.predict.NextWordMemory
import org.fcitx.fcitx5.android.ifboard.predict.NextWordTable
import org.fcitx.fcitx5.android.ifboard.predict.NextWords
import org.fcitx.fcitx5.android.ifboard.predict.PredictAmount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NextWordsTest {
    private val table = NextWordTable(
        listOf("天\ta气", "你\ta好b们", "今天\ta天气 晚上b有点c上午", "生日\ta快乐 礼物")
            .sortedWith { a, b -> compare(a.toByteArray(), b.toByteArray()) }.joinToString("\n", postfix = "\n").toByteArray()
    )

    private fun compare(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return (a[i].toInt() and 255) - (b[i].toInt() and 255)
        return a.size - b.size
    }

    @Test
    fun findsEveryLine() {
        assertEquals(listOf("天气" to 'a', "晚上" to 'a', "有点" to 'b', "上午" to 'c'), table.find("今天"))
        assertEquals(listOf("好" to 'a', "们" to 'b'), table.find("你"))
        assertEquals(listOf("气" to 'a'), table.find("天"))
        assertEquals(listOf("快乐" to 'a', "礼物" to 'a'), table.find("生日"))
        for (missing in listOf("今", "今天天", "昨天", "一", "龥", "")) assertTrue(table.find(missing).isEmpty())
    }

    @Test
    fun picksHeads() {
        assertEquals(listOf("今天"), NextWords.heads("今天", "今天"))
        assertEquals(listOf("我们今天", "们今天", "今天"), NextWords.heads("我们今天", "今天"))
        // 单独打的一个字可以用
        assertEquals(listOf("你"), NextWords.heads("hi 你", "你"))
        assertEquals(listOf("说你", "你"), NextWords.heads("说你", "你"))
        // 标点、英文后面不猜；什么都没打时更不猜
        assertTrue(NextWords.heads("今天，", "，").isEmpty())
        assertTrue(NextWords.heads("ok", "ok").isEmpty())
        assertTrue(NextWords.heads("", "").isEmpty())
    }

    private fun words(m: NextWordMemory, amount: PredictAmount, vararg heads: String) =
        NextWords.rank(table, m, heads.toList(), amount).map { it.word }

    @Test
    fun ranksByAmountAndMemory() {
        val m = NextWordMemory()
        assertEquals(listOf("天气", "晚上"), words(m, PredictAmount.Few, "今天"))
        assertEquals(listOf("天气", "晚上", "有点"), words(m, PredictAmount.Normal, "今天"))
        assertEquals(listOf("天气", "晚上", "有点", "上午"), words(m, PredictAmount.Many, "今天", "天"))
        m.note("今天", "开会", 1)
        assertEquals(listOf("天气", "晚上"), words(m, PredictAmount.Few, "今天"))
        m.note("今天", "开会", 1)
        assertEquals(listOf("开会", "天气", "晚上"), words(m, PredictAmount.Few, "今天"))
        m.hide("天气")
        assertEquals(listOf("开会", "晚上"), words(m, PredictAmount.Few, "今天"))
        m.hide("开会")
        assertEquals(listOf("晚上"), words(m, PredictAmount.Few, "今天"))
    }

    @Test
    fun remembersAcrossRestart() {
        val m = NextWordMemory()
        repeat(3) { m.note("明天", "上班", 1) }
        m.note("你好", "呀", 1)
        m.hide("快乐")
        val back = NextWordMemory(m.lines().lineSequence())
        assertEquals(listOf("上班"), back.after("明天"))
        assertEquals(listOf("快乐"), back.hiddenWords)
        assertEquals(2, back.learnedCount)
        back.unhide("快乐")
        assertFalse(back.isHidden("快乐"))
        // 坏掉的行跳过
        assertEquals(0, NextWordMemory(sequenceOf("", "乱写", "a\tb\tc")).learnedCount)
    }

    @Test
    fun keepsMemorySmall() {
        val m = NextWordMemory()
        repeat(NextWordMemory.MAX + 50) { m.note("前$it", "后", 1) }
        assertEquals(NextWordMemory.MAX, m.learnedCount)
        assertFalse(m.knows("前0", "后"))
        assertTrue(m.knows("前${NextWordMemory.MAX + 49}", "后"))
    }

    /** 真正随软件带的那份数据：每一行都查得到，顺序没乱 */
    @Test
    fun shippedDataIsSorted() {
        val f = listOf("ifboard/predict/predict.dat", "../ifboard/predict/predict.dat").map(::File).first { it.exists() }
        val real = NextWordTable(f.readBytes())
        val heads = f.readLines().map { it.substringBefore('\t') }
        assertTrue(heads.size > 30_000)
        heads.forEachIndexed { i, h -> if (i % 7 == 0) assertTrue(h, real.find(h).isNotEmpty()) }
        assertEquals("快乐", real.find("生日").first().first)
    }
}
