/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 认各种来源的词库文本（纯逻辑，可单测）。
 *
 * 网上的词库写法很多：「词 pin'yin 词频」「词<Tab>pin yin<Tab>词频」「'pin'yin 词」、Rime 的 .dict.yaml、
 * 只有词没有拼音的词表。都整理成「词 + 一个个音节」。
 * 编码不是拼音的（音形、五笔码表），和别家输入法的自定义短语（「aaod=1,腌」「aaod,1=腌」），单独交出去，按原来的编码打。
 */
package org.fcitx.fcitx5.android.ifboard

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** @param readings 每个字最常用的读音；只有词没有拼音时用它注音 */
class UserDictText(private val readings: Map<Int, String>, syllables: Set<String>) {

    data class Entry(val word: String, val syllables: List<String>)

    /** 要按原样打出 [code] 才出来的字词。[position] 是词库指定的候选位置，没写为 0 */
    data class Coded(val code: String, val text: String, val position: Int, val weight: Double = 0.0)

    /** @param words 能用的拼音词数；[codes] 是自带编码的字词数；[bad] 是编码认不出来的条数 */
    data class Report(val words: Int, val bad: Int, val codes: Int = 0)

    /** 不带元音的「音节」（m、ng 等）两边引擎认法不同，不用 */
    private val valid = syllables.filterTo(HashSet()) { s -> s.any { it in "aeiouv" } }

    fun isSyllable(s: String) = s in valid

    private fun fix(raw: String): String? {
        val s = raw.lowercase().replace("ü", "v").replace("u:", "v").trimEnd('0', '1', '2', '3', '4', '5')
        return when {
            s in valid -> s
            s == "lue" -> "lve"
            s == "nue" -> "nve"
            else -> null
        }
    }

    /** 没有分隔的「nihao」：按字数切成一个个音节 */
    private fun split(code: String, count: Int): List<String>? {
        if (count == 0) return if (code.isEmpty()) emptyList() else null
        for (n in minOf(6, code.length) downTo 1) {
            val head = fix(code.substring(0, n)) ?: continue
            split(code.substring(n), count - 1)?.let { return listOf(head) + it }
        }
        return null
    }

    private fun parseCode(tokens: List<String>, chars: Int): List<String>? {
        val parts = tokens.flatMap { it.split('\'') }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        if (parts.size == chars) parts.map { fix(it) ?: return null }.let { return it }
        return if (parts.size == 1) split(parts[0].lowercase(), chars) else null
    }

    private fun guess(word: String): List<String>? {
        val out = ArrayList<String>()
        word.codePoints().forEach { out += readings[it].orEmpty() }
        return out.takeIf { r -> r.all { it in valid } }
    }

    /** 一行里没有能认的词返回 null；有词但编码不是拼音，音节为空 */
    fun parseLine(line: String): Entry? {
        val tokens = line.trim().split(SPACES).filter { it.isNotEmpty() }
        val word = tokens.firstOrNull { isWord(it) } ?: return null
        val chars = word.codePointCount(0, word.length)
        // 数字（词频，可能写成 1e-05）不是编码
        val codes = tokens.filter { it !== word && (it[0].isLetter() || it[0] == '\'') && it.none { c -> c.code > 0x2E80 } }
        if (codes.isEmpty()) return Entry(word, guess(word).orEmpty())
        return Entry(word, parseCode(codes, chars).orEmpty())
    }

    /** 编码不是拼音的一行：「腌 aaod 100」「aaod 腌 腌臜」 */
    private fun parseTable(line: String): List<Coded> {
        val tokens = line.trim().split(SPACES).filter { it.isNotEmpty() }
        val code = tokens.filter { CODE.matches(it) }.singleOrNull()?.lowercase() ?: return emptyList()
        if (tokens.any { it != code && it.none { c -> c.isDigit() } && !isWord(it) && !it.equals(code, true) }) return emptyList()
        val weight = tokens.lastOrNull { it[0].isDigit() }?.toDoubleOrNull() ?: 0.0
        return tokens.filter { isWord(it) }.map { Coded(code, it, 0, weight) }
    }

    /** 逐行整理：拼音词交给 [sink]，自带编码的交给 [codeSink] */
    fun convert(lines: Sequence<String>, codeSink: (Coded) -> Unit = {}, sink: (Entry) -> Unit): Report {
        var ok = 0
        var codes = 0
        var bad = 0
        var header = false
        for ((i, raw) in lines.withIndex()) {
            val line = raw.removePrefix("\uFEFF").trimEnd()
            // Rime 词典开头的 --- … ... 是说明，不是词
            if (line == "---" && i < 200) header = true
            else if (line == "...") header = false
            else if (!header && line.isNotEmpty() && line[0] != '#' && line[0] != ';') {
                val phrase = parsePhrase(line)
                if (phrase != null) {
                    codes++
                    codeSink(phrase)
                    continue
                }
                val entry = parseLine(line) ?: continue
                if (entry.syllables.isEmpty()) {
                    val table = parseTable(line)
                    if (table.isEmpty()) bad++
                    codes += table.size
                    table.forEach(codeSink)
                } else {
                    ok++
                    sink(entry)
                }
            }
        }
        return Report(ok, bad, codes)
    }

    companion object {
        private val SPACES = Regex("[\\s,]+")

        /** 码表里的编码：一串不分隔的字母，五笔、音形最多也就几码 */
        private val CODE = Regex("[A-Za-z;]{1,8}")

        // 百度、小鹤、手心等「编码=位置,内容」；搜狗「编码,位置=内容」
        private val PHRASES = listOf(
            Regex("""\s*([A-Za-z][A-Za-z0-9;']{0,31})\s*=\s*(\d{1,3})\s*[,，]\s*(\S.*)"""),
            Regex("""\s*([A-Za-z][A-Za-z0-9;']{0,31})\s*[,，]\s*(\d{1,3})\s*=\s*(\S.*)""")
        )
        private const val MAX_PHRASE = 200

        /** 自定义短语里的一行。内容可以是任何文字；#$ 开头的是对方输入法的函数，用不了 */
        fun parsePhrase(line: String): Coded? {
            if ('=' !in line) return null
            val (code, position, text) = PHRASES.firstNotNullOfOrNull { it.matchEntire(line) }?.destructured ?: return null
            if (text.startsWith("#$") || text.length > MAX_PHRASE || '\t' in text) return null
            return Coded(code.lowercase(), text.trimEnd(), position.toInt())
        }

        /** 排成 ifb_codes.txt 的样子：按编码、位置、词频排好，引擎在文件里直接二分查找 */
        fun codeTable(entries: List<Coded>, place: String): String = buildString {
            append("#\t").append(place).append('\n')
            entries.sortedWith(compareBy<Coded> { it.code }.thenBy { if (it.position == 0) 2 else it.position }.thenByDescending { it.weight })
                .distinctBy { it.code to it.text }
                .forEach { append(it.code).append('\t').append(it.position).append('\t').append(it.text).append('\n') }
        }

        /** 存在词库旁边的那份：「编码<Tab>位置<Tab>词频<Tab>内容」 */
        fun codeLine(c: Coded) = "${c.code}\t${c.position}\t${c.weight}\t${c.text}"

        fun parseCodeLine(line: String): Coded? {
            val p = line.split('\t', limit = 4)
            if (p.size != 4) return null
            return Coded(p[0], p[3], p[1].toIntOrNull() ?: return null, p[2].toDoubleOrNull() ?: 0.0)
        }

        private fun isHan(cp: Int) = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN

        /** 全是汉字的才算词 */
        internal fun isWord(s: String): Boolean = s.isNotEmpty() && s.codePoints().allMatch { isHan(it) }

        /** 从雾凇字表读「字 → 最常用的读音」和全部音节 */
        fun from(charTable: Sequence<String>): UserDictText {
            val best = HashMap<Int, Pair<String, Long>>()
            val syllables = HashSet<String>()
            for (line in charTable) {
                val cols = line.split('\t')
                if (cols.size < 2 || !isWord(cols[0]) || cols[0].codePointCount(0, cols[0].length) != 1) continue
                val code = cols[1].trim()
                val weight = cols.getOrNull(2)?.trim()?.toLongOrNull() ?: 0L
                syllables += code
                val cp = cols[0].codePointAt(0)
                val old = best[cp]
                if (old == null || weight > old.second) best[cp] = code to weight
            }
            return UserDictText(best.mapValues { it.value.first }, syllables)
        }

        /** 老词库常是 GBK 或 UTF-16，按内容认编码 */
        fun decode(bytes: ByteArray): String {
            if (bytes.size >= 2) {
                val a = bytes[0].toInt() and 0xFF
                val b = bytes[1].toInt() and 0xFF
                if (a == 0xFF && b == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
                if (a == 0xFE && b == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            }
            return try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                String(bytes, Charset.forName("GB18030"))
            }
        }
    }
}
