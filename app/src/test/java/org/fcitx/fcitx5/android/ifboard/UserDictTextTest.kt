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
}
