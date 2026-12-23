/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写：从模型的输出里找出最可能的几种写法，再把标点和空格理顺。
 */
package org.fcitx.fcitx5.android.ifboard.handwriting

object InkText {
    /** 一种读法，[score] 越大越可能 */
    class Reading(val text: String, val score: Double)

    /** 模型每一步给出的前几名：[ids] 是字的编号（0 表示这一步没有字），[p] 是概率 */
    class Steps(val top: Int, private val raw: FloatArray) {
        val size get() = raw.size / (top * 2)
        fun id(t: Int, i: Int) = raw[(t * top + i) * 2].toInt()
        fun p(t: Int, i: Int) = raw[(t * top + i) * 2 + 1]
    }

    /** 每个认出来的字有多大把握，取平均 */
    fun confidence(s: Steps): Double {
        var sum = 0.0
        var n = 0
        for (t in 0 until s.size) {
            val id = s.id(t, 0)
            if (id != 0 && (t == 0 || id != s.id(t - 1, 0))) {
                sum += s.p(t, 0)
                n++
            }
        }
        return if (n == 0) 0.0 else sum / n
    }

    private class Beam(val ids: IntArray) {
        var blank = 0.0
        var solid = 0.0
        val total get() = blank + solid
        private val hash = ids.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is Beam && other.hash == hash && other.ids.contentEquals(ids)
    }

    /** 前缀束搜索。[char] 把编号换成字 */
    fun decode(s: Steps, width: Int, char: (Int) -> String): List<Reading> {
        var beams = listOf(Beam(IntArray(0)).apply { blank = 1.0 })
        var scale = 0.0
        for (t in 0 until s.size) {
            if (s.id(t, 0) == 0 && s.p(t, 0) > .9995f) {
                beams.forEach { it.blank = it.total; it.solid = 0.0 }
                continue
            }
            val next = HashMap<Beam, Beam>()
            fun at(ids: IntArray) = Beam(ids).let { b -> next.getOrPut(b) { b } }
            for (b in beams) for (i in 0 until s.top) {
                val id = s.id(t, i)
                val p = s.p(t, i).toDouble()
                if (p < 1e-8) continue
                when {
                    id == 0 -> at(b.ids).blank += b.total * p
                    b.ids.isNotEmpty() && b.ids.last() == id -> {
                        at(b.ids).solid += b.solid * p
                        at(b.ids + id).solid += b.blank * p
                    }
                    else -> at(b.ids + id).solid += b.total * p
                }
            }
            beams = next.values.sortedByDescending { it.total }.take(width)
            // 很长的一行会乘到小得存不下，隔一步就放大回来
            val m = beams.firstOrNull()?.total ?: return emptyList()
            scale += kotlin.math.ln(m)
            beams.forEach { it.blank /= m; it.solid /= m }
        }
        return beams.map { b -> Reading(b.ids.joinToString("") { char(it) }.trim(), scale + kotlin.math.ln(b.total)) }
            .filter { it.text.isNotEmpty() }.distinctBy { it.text }
    }

    /** 和英文字母长得一样、中英文里却用不到的字母，如「օ」「ø」 */
    private fun odd(c: Char) = c.isLetter() && c.code >= 0x80 && when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> false
        else -> true
    }

    /** 最像的那个没有这种字母时，后面的也不要。写的本来就是「café」就都留着 */
    fun tidy(list: List<String>) = if (list.isEmpty() || list[0].any(::odd)) list else list.filterNot { it.any(::odd) }

    private fun han(c: Char) = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN || c in "。，？！：；、”’）》」』"

    /** 汉字后面的标点用中文的。[before] 是光标前的那个字 */
    fun polish(text: String, before: Char? = null): String = buildString(text.length) {
        text.forEachIndexed { i, c ->
            val prev = lastOrNull() ?: before
            val next = text.getOrNull(i + 1)
            append(
                if (prev == null || !han(prev)) c else when (c) {
                    ',' -> '，'
                    '?' -> '？'
                    '!' -> '！'
                    ';' -> '；'
                    ':' -> '：'
                    // 「3.5」「a.txt」里的点不动
                    '.' -> if (next == null || han(next)) '。' else c
                    else -> c
                }
            )
        }
    }

    /** 只画了一横：光看样子分不出「一」「-」「_」，看前面是什么。[before] 是光标前的那个字 */
    fun dash(before: Char?): List<String> =
        if (letter(before) || before in '0'..'9') listOf("-", "一", "_", "——") else listOf("一", "——", "-", "_")

    private fun letter(c: Char?) = c != null && (c in 'a'..'z' || c in 'A'..'Z')
    private fun word(s: String) = s.length > 1 || s == "I" || s == "a" || s == "A"

    /** 接着上一段写英文时，中间要不要空一格。一个一个字母分开写的不空 */
    fun needsSpace(last: String, now: String): Boolean {
        if (!letter(now.firstOrNull())) return false
        if (last.lastOrNull().let { it == ',' || it == '?' || it == '!' || it == ';' } && last.length > 1 && letter(last[last.length - 2])) return true
        if (!letter(last.lastOrNull())) return false
        return word(last.takeLastWhile { letter(it) }) && word(now.takeWhile { letter(it) })
    }
}
