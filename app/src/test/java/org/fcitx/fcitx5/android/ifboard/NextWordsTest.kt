/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.fcitx.fcitx5.android.ifboard.predict.NextWordMemory
import org.fcitx.fcitx5.android.ifboard.predict.NextWordTable
import org.fcitx.fcitx5.android.ifboard.predict.NextWords
import org.fcitx.fcitx5.android.ifboard.predict.PredictAmount
import org.fcitx.fcitx5.android.ifboard.predict.PunctPredict
import org.fcitx.fcitx5.android.ifboard.predict.TypedWords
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
        assertEquals(listOf("上班" to 3), back.after("明天"))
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

    private val single = NextWordTable("神\ta秘 经 奇b情\n".toByteArray())
    private fun mine(m: NextWordMemory, typed: TypedWords, amount: PredictAmount, vararg heads: String) =
        NextWords.rank(single, m, heads.toList(), amount, typed)

    /** 打过的词排在自带的前面，打得多的更前；重复的、只是多了个尾巴的不再出 */
    @Test
    fun typedWordsComeFirst() {
        val typed = TypedWords(mapOf("神了" to 26.8f, "神秘" to 4.1f, "神秘的" to 2f, "神树" to 3.8f, "神人" to 1.3f, "神久远" to 0.1f, "天神" to 9f, "神" to 9f))
        assertEquals(listOf("了", "秘", "树"), mine(NextWordMemory(), typed, PredictAmount.Few, "神").map { it.word })
        assertEquals(listOf("了", "秘", "树", "人", "经", "奇", "情"), mine(NextWordMemory(), typed, PredictAmount.Many, "神").map { it.word })
        // 没打过的照旧
        assertEquals(listOf("秘", "经", "奇"), mine(NextWordMemory(), TypedWords.None, PredictAmount.Few, "神").map { it.word })
        assertTrue(mine(NextWordMemory(), typed, PredictAmount.Few, "鬼").isEmpty())
    }

    /** 刚打的词，引擎还没导出时也算数；导出过就以导出的为准，删掉的才不会又冒出来 */
    @Test
    fun freshWordsCountUntilExported() {
        val m = NextWordMemory()
        val typed = TypedWords(mapOf("神树" to 1.5f))
        m.typed("神机", 1000)
        assertEquals(listOf("树", "秘", "经"), mine(m, typed, PredictAmount.Few, "神").map { it.word })
        m.typed("神机", 2000)
        m.typed("神树", 2000)
        assertEquals(listOf("树", "机", "秘"), mine(m, typed, PredictAmount.Few, "神").map { it.word })
        val back = NextWordMemory(m.lines().lineSequence())
        assertEquals(listOf("机" to 2, "树" to 1), back.freshAfter("神").sortedByDescending { it.second })
        assertFalse(back.dropFreshBefore(1999))
        assertTrue(back.dropFreshBefore(2000))
        assertTrue(back.freshAfter("神").isEmpty())
    }

    /** 半截的词连前文一起藏：不想看到「神经」，不能把别处的「经」也藏了 */
    @Test
    fun hidesWholeWordNotHalf() {
        val m = NextWordMemory()
        val jing = mine(m, TypedWords.None, PredictAmount.Few, "神").first { it.word == "经" }
        assertEquals("神经", jing.hideKey)
        m.hide(jing.hideKey)
        assertEquals(listOf("秘", "奇"), mine(m, TypedWords.None, PredictAmount.Few, "神").map { it.word })
        assertFalse(m.isHidden("经"))
        // 「忘掉」只给忘得掉的
        m.note("神", "奇妙", 2)
        assertEquals(listOf("奇妙" to true), mine(m, TypedWords.None, PredictAmount.Few, "神").take(1).map { it.word to it.learned })
        assertEquals(listOf("奇妙" to false), mine(m, TypedWords(mapOf("神奇妙" to 3f)), PredictAmount.Few, "神").take(1).map { it.word to it.learned })
        m.forget("神", "奇妙")
        // 自己打过的词也一样藏得住
        assertEquals(listOf("秘", "奇"), mine(m, TypedWords(mapOf("神经" to 5f)), PredictAmount.Few, "神").map { it.word })
    }

    /** 引擎导出的快照：只要打过两次以上的中文词，久不用的分量会变小 */
    @Test
    fun readsEngineSnapshot() {
        val dir = java.nio.file.Files.createTempDirectory("ifb").toFile()
        try {
            File(dir, "rime_ice.userdb.txt").writeText(
                "# Rime user dictionary\n#@/tick\t1000\n" +
                    "shen mi \t神秘\tc=5 d=4 t=1000\nshen mi \t神谜\tc=1 d=1 t=1000\nshen shu \t神树\tc=3 d=4 t=800\n" +
                    "shen jing \t神经\tc=-4 d=0 t=1000\na shen mi \tA神秘\tc=9 d=9 t=1000\n坏行\n"
            )
            File(dir, "ifb_learn.userdb.txt").writeText("x \t英文\tc=9 d=9 t=1\n")
            val h = ChineseUserDict.habits(dir)
            assertEquals(setOf("神秘", "神树"), h.keys)
            assertEquals(4f, h.getValue("神秘"), 0.01f)
            assertEquals(4f / Math.E.toFloat(), h.getValue("神树"), 0.01f)
            assertEquals(5, ChineseUserDict.list(dir).first { it.text == "神秘" }.count)
        } finally {
            dir.deleteRecursively()
        }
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

    /** 符合中文语境时给出对应标点候选，并保留原有文字联想 */
    @Test
    fun predictsContextualChinesePunctuation() {
        val punctTable = NextWordTable(
            listOf("怎么了\ta啊 呀 呢", "太好了\ta吧 呀", "例如\ta说 这样")
                .sortedWith { a, b -> compare(a.toByteArray(), b.toByteArray()) }
                .joinToString("\n", postfix = "\n").toByteArray()
        )
        val m = NextWordMemory()

        val askFew = NextWords.rank(
            punctTable, m, NextWords.heads("怎么了", "怎么了"), PredictAmount.Few,
            before = "怎么了", committed = "怎么了", englishPunct = false
        )
        assertEquals(listOf("啊", "呀", "？"), askFew.map { it.word })
        assertTrue(askFew.last().punctuation)
        assertFalse(askFew.last().learned)

        val askNormal = NextWords.rank(
            punctTable, m, NextWords.heads("你怎么了", "怎么了"), PredictAmount.Normal,
            before = "你怎么了", committed = "怎么了", englishPunct = false
        )
        assertEquals(listOf("啊", "呀", "？", "呢", "，"), askNormal.map { it.word })

        val exclaim = NextWords.rank(
            punctTable, m, NextWords.heads("太好了", "太好了"), PredictAmount.Few,
            before = "太好了", committed = "太好了", englishPunct = false
        )
        assertEquals(listOf("吧", "呀", "！"), exclaim.map { it.word })

        val colon = NextWords.rank(
            punctTable, m, NextWords.heads("例如", "例如"), PredictAmount.Few,
            before = "例如", committed = "例如", englishPunct = false
        )
        assertEquals(listOf("说", "这样", "："), colon.map { it.word })

        // 无文字联想命中时也能单独给出标点候选
        val onlyPunct = NextWords.rank(
            table, m, NextWords.heads("你在吗", "在吗"), PredictAmount.Few,
            before = "你在吗", committed = "在吗", englishPunct = false
        )
        assertEquals(listOf("？"), onlyPunct.map { it.word })
        assertTrue(onlyPunct.single().punctuation)
    }

    /** 英文标点设定开启时，联想标点切换为英文标点，且屏蔽状态互通 */
    @Test
    fun respectsEnglishPunctuationSettingAndHide() {
        val m = NextWordMemory()
        val enQuestion = NextWords.rank(
            table, m, NextWords.heads("怎么了", "怎么了"), PredictAmount.Normal,
            before = "怎么了", committed = "怎么了", englishPunct = true
        )
        assertEquals(listOf("?", ","), enQuestion.map { it.word })
        assertTrue(enQuestion.all { it.punctuation })

        val enExclaim = NextWords.rank(
            table, m, NextWords.heads("太好了", "太好了"), PredictAmount.Few,
            before = "太好了", committed = "太好了", englishPunct = true
        )
        assertEquals(listOf("!"), enExclaim.map { it.word })

        val enColon = NextWords.rank(
            table, m, NextWords.heads("例如", "例如"), PredictAmount.Normal,
            before = "例如", committed = "例如", englishPunct = true
        )
        assertEquals(listOf(":", ","), enColon.map { it.word })

        // 屏蔽中文问号后，中英文标点模式下都不再出现问号
        m.hide("？")
        assertTrue(
            NextWords.rank(
                table, m, NextWords.heads("怎么了", "怎么了"), PredictAmount.Few,
                before = "怎么了", committed = "怎么了", englishPunct = false
            ).isEmpty()
        )
        assertTrue(
            NextWords.rank(
                table, m, NextWords.heads("怎么了", "怎么了"), PredictAmount.Few,
                before = "怎么了", committed = "怎么了", englishPunct = true
            ).isEmpty()
        )
    }

    /** 语境规则应隔离前一句，避免把非疑问陈述句误判成问号 */
    @Test
    fun handlesClauseBoundariesAndNonQuestions() {
        assertEquals("？", PunctPredict.suggest("你买iPhone了吗", "了吗").first().chinese)
        assertEquals("？", PunctPredict.suggest("明天去不去", "去不去").first().chinese)
        assertEquals("？", PunctPredict.suggest("你喜不喜欢", "喜欢").first().chinese)
        assertEquals("？", PunctPredict.suggest("你不知道吗", "吗").first().chinese)
        assertEquals("！", PunctPredict.suggest("太好吃了", "好吃了").first().chinese)
        assertEquals("，", PunctPredict.suggest("对了", "对了").first().chinese)

        // 上一句的问号不会污染当前陈述句
        assertEquals("。", PunctPredict.suggest("你怎么了？我没事", "没事").first().chinese)
        // 含否定/任指成分的陈述句不推问号
        assertFalse(PunctPredict.suggest("我不知道怎么回事", "怎么回事").any { it.chinese == "？" })
        assertFalse(PunctPredict.suggest("今天不怎么冷", "冷").any { it.chinese == "？" })
        assertFalse(PunctPredict.suggest("什么都行", "都行").any { it.chinese == "？" })
        assertFalse(PunctPredict.suggest("不太清楚了", "清楚了").any { it.chinese == "！" })
        // 未说完的短词、非汉字和标点后不出标点
        assertTrue(PunctPredict.suggest("那么", "那么").isEmpty())
        assertTrue(PunctPredict.suggest("今天", "今天").isEmpty())
        assertTrue(PunctPredict.suggest("怎么了？", "？").isEmpty())
        assertTrue(PunctPredict.suggest("hello", "hello").isEmpty())
    }

    /** 选中标点候选不会污染学习词库，正常文字联想照常学习 */
    @Test
    fun punctuationDoesNotPolluteLearnedMemory() {
        val m = NextWordMemory()
        val punct = NextWords.rank(
            table, m, NextWords.heads("怎么了", "怎么了"), PredictAmount.Few,
            before = "怎么了", committed = "怎么了", englishPunct = false
        ).single()
        assertTrue(punct.punctuation)
        assertFalse(NextWords.recordPicked(m, punct))
        assertFalse(NextWords.recordPicked(m, NextWords.Suggestion("怎么了", "？", learned = false, punctuation = false)))
        assertEquals(0, m.learnedCount)
        assertEquals("", m.lines())

        val word = NextWords.Suggestion("今天", "天气", learned = false)
        assertTrue(NextWords.recordPicked(m, word))
        assertEquals(1, m.learnedCount)
        assertEquals(listOf("天气" to 2), m.after("今天"))
    }
}
