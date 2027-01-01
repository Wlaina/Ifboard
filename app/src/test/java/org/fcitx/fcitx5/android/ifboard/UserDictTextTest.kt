/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDictTextTest {
    private val t = UserDictText.from(
        sequenceOf("你\tni\t100", "好\thao\t90", "好\thao4\t1", "西\txi\t5", "安\tan\t5", "先\txian\t9", "绿\tlv\t3", "略\tlve\t3", "嗯\tng\t3")
    )

    private fun read(line: String) = t.parseLine(line)?.let { it.word to it.syllables.joinToString(" ") }

    @Test
    fun readsTheUsualFormats() {
        val want = "你好" to "ni hao"
        listOf("你好 ni'hao 1000", "你好\tni hao\t5", "'ni'hao 你好", "你好 nihao", "你好,ni hao,3", "你好", "你好\tNi Hao\t1e-05", "你好 ni3 hao3")
            .forEach { assertEquals(it, want, read(it)) }
        assertEquals("西安" to "xi an", read("西安 xian 1"))
        assertEquals("绿" to "lv", read("绿 lü"))
        assertEquals("略" to "lve", read("略 lue"))
    }

    @Test
    fun shapeCodesKeepTheirCode() {
        val got = ArrayList<UserDictText.Entry>()
        val codes = ArrayList<UserDictText.Coded>()
        val r = t.convert(sequenceOf("你 nirx", "好\thcnz\t20", "xifk 西 先", "你 ni'xx'y"), codes::add, got::add)
        assertTrue(got.isEmpty())
        assertEquals(4, r.codes)
        assertEquals(1, r.bad)
        assertEquals(listOf("nirx你", "hcnz好", "xifk西", "xifk先"), codes.map { it.code + it.text })
        assertEquals(20.0, codes[1].weight, 0.0)
    }

    /** 小黑盒用户的「小鹤音形单字.ini」（UTF-16）和搜狗的写法 */
    @Test
    fun customPhraseFiles() {
        val text = "[小鹤音形单字]\r\naaod=1,腌\r\naao=1,腌\r\nni=2,你\r\nyx,1=me@example.com\r\n; 注释\r\nsj=1,#\$datetime\r\n"
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        val codes = ArrayList<UserDictText.Coded>()
        val words = ArrayList<UserDictText.Entry>()
        t.convert(UserDictText.decode(bytes).lineSequence(), codes::add, words::add)
        assertEquals(listOf("aaod/1/腌", "aao/1/腌", "ni/2/你", "yx/1/me@example.com"), codes.map { "${it.code}/${it.position}/${it.text}" })
        assertTrue(words.toString(), words.isEmpty())
        assertEquals("#\tauto\naao\t1\t腌\naaod\t1\t腌\nni\t2\t你\nyx\t1\tme@example.com\n", UserDictText.codeTable(codes, "auto"))
        codes.forEach { assertEquals(it, UserDictText.parseCodeLine(UserDictText.codeLine(it))) }
    }

    @Test
    fun yamlHeaderIsSkipped() {
        val got = ArrayList<UserDictText.Entry>()
        val r = t.convert(sequenceOf("# 说明", "---", "name: 你好", "...", "你好\tni hao\t1", "abc 1"), sink = got::add)
        assertEquals(1, r.words)
        assertEquals(0, r.codes)
        assertEquals("你好", got.single().word)
    }

    @Test
    fun decodesOldEncodings() {
        assertEquals("你好", UserDictText.decode("你好".toByteArray(charset("GBK"))))
        assertEquals("你好", UserDictText.decode("你好".toByteArray()))
        assertEquals("你好", UserDictText.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "你好".toByteArray(Charsets.UTF_16LE)))
    }

    private fun drugParser() = UserDictText.from(
        sequenceOf(
            "阿\ta\t100", "莫\tmo\t100", "西\txi\t100", "林\tlin\t100", "胶\tjiao\t100", "囊\tnang\t100",
            "维\twei\t100", "生\tsheng\t100", "素\tsu\t100", "片\tpian\t100",
            "头\ttou\t100", "孢\tbao\t100", "克\tke\t100", "肟\two\t100", "分\tfen\t100", "散\tsan\t100",
            "氯\tlv\t100", "化\thua\t100", "钠\tna\t100", "注\tzhu\t100", "射\tshe\t100", "液\tye\t100",
            "复\tfu\t100", "方\tfang\t100", "甘\tgan\t100", "草\tcao\t100", "含\than\t100",
            "对\tdui\t100", "乙\tyi\t100", "酰\txian\t100", "氨\tan\t100", "基\tji\t100", "酚\tfen\t100",
            "你\tni\t100", "好\thao\t100"
        )
    )

    @Test
    fun drugEntriesKeepOriginalSpecsWithoutStripping() {
        val p = drugParser()
        val got = ArrayList<UserDictText.Entry>()
        val codes = ArrayList<UserDictText.Coded>()
        val lines = sequenceOf(
            "阿莫西林胶囊(0.25g)\ta mo xi lin jiao nang\t100",
            "阿莫西林胶囊（0.25g）",
            "维生素B12片",
            "头孢克肟分散片(100mg*6片)\ttou bao ke wo fen san pian\t10",
            "0.9%氯化钠注射液\tlv hua na zhu she ye",
            "复方甘草片(含阿片)\tfu fang gan cao pian",
            "复方甘草片(含阿片)\tfu fang gan cao pian han a pian"
        )
        val report = p.convert(lines, codes::add, got::add)
        assertEquals(7, report.words)
        assertEquals(0, report.bad)
        assertEquals(0, report.codes)
        assertEquals(
            listOf(
                "阿莫西林胶囊(0.25g)" to "a mo xi lin jiao nang",
                "阿莫西林胶囊（0.25g）" to "a mo xi lin jiao nang",
                "维生素B12片" to "wei sheng su pian",
                "头孢克肟分散片(100mg*6片)" to "tou bao ke wo fen san pian",
                "0.9%氯化钠注射液" to "lv hua na zhu she ye",
                "复方甘草片(含阿片)" to "fu fang gan cao pian",
                "复方甘草片(含阿片)" to "fu fang gan cao pian han a pian"
            ),
            got.map { it.word to it.syllables.joinToString(" ") }
        )
    }

    @Test
    fun unparseableDrugEntriesCountAsBadAndNeverStripSpecs() {
        val p = drugParser()
        val got = ArrayList<UserDictText.Entry>()
        val codes = ArrayList<UserDictText.Coded>()
        val lines = sequenceOf(
            "[药品词库]",
            "# 注释",
            "你好\tni hao\t1",
            "abc 1",
            "sj=1,#\$datetime",
            "维生素B12片\twei sheng su b 12 pian\t50",
            "维生素B12片 wei sheng su 12 pian 50",
            "阿莫西林胶囊(0.25g) a'mo'xx'yy 0",
            "阿莫西林胶囊 (0.25g)",
            "对乙酰氨基酚片 0.5g",
            "阿莫西林胶囊 (0.25g)\ta mo xi lin jiao nang\t10",
            "𠮷胶囊(0.25g)"
        )
        val report = p.convert(lines, codes::add, got::add)
        assertEquals(1, report.words)
        assertEquals(0, report.codes)
        assertEquals(7, report.bad)
        assertEquals(listOf("你好"), got.map { it.word })
    }

    @Test
    fun exportAndReimportPreservesWordsDrugsAndCustomCodes() {
        val p = drugParser()
        val originalWords = listOf(
            UserDictText.Entry("你好", listOf("ni", "hao")),
            UserDictText.Entry("阿莫西林胶囊(0.25g)", listOf("a", "mo", "xi", "lin", "jiao", "nang"))
        )
        val originalCodes = listOf(
            UserDictText.Coded("aaod", "腌", 1, 0.0),
            UserDictText.Coded("yx", "me@example.com", 1, 0.0),
            UserDictText.Coded("hcnz", "好", 0, 20.0)
        )
        val exported = buildString {
            originalWords.forEach { append(it.word).append('\t').append(it.syllables.joinToString(" ")).append('\n') }
            originalCodes.forEach { append(p.exportCodeLine(it)).append('\n') }
        }
        val gotWords = ArrayList<UserDictText.Entry>()
        val gotCodes = ArrayList<UserDictText.Coded>()
        val report = p.convert(exported.lineSequence(), gotCodes::add, gotWords::add)
        assertEquals(2, report.words)
        assertEquals(3, report.codes)
        assertEquals(0, report.bad)
        assertEquals(originalWords, gotWords)
        assertEquals(originalCodes, gotCodes)
    }
}
