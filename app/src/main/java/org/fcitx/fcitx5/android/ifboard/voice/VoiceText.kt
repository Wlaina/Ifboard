/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 识别出来的字怎么排：空格、标点、两句之间怎么接。
 */
package org.fcitx.fcitx5.android.ifboard.voice

import org.fcitx.fcitx5.android.input.status.PunctSwitch

object VoiceText {
    private val spaceAroundCjkPunct = Regex("\\s*([，。！？、；：“”‘’（）《》])\\s*")
    private val spaceBetweenCjk = Regex("(?<=[\\u3400-\\u9fff])\\s+(?=[\\u3400-\\u9fff])")

    private val multiSpace = Regex(" {2,}")

    /**
     * 去掉中文标点前后、汉字之间多余的空格（模型输出常带空格）。
     * 标点跟着「打中文时用英文标点」走：[english] 时换成英文标点加一个空格，否则汉字后面都用中文标点。
     */
    fun tidy(text: String, english: Boolean = PunctSwitch.english): String {
        val s = text.trim().replace(spaceAroundCjkPunct, "$1").replace(spaceBetweenCjk, "")
        return if (english) buildString {
            for (c in s) when (val i = "，。？！；：、".indexOf(c)) {
                -1 -> append(c)
                else -> append(",.?!;:,"[i]).append(' ')
            }
        }.replace(multiSpace, " ").trim()
        else s.replace(asciiPunctAfterCjk) { m -> "，。？！；："[",.?!;:".indexOf(m.value[0])].toString() }
    }

    private val asciiPunctAfterCjk = Regex("(?<=[\\u3400-\\u9fff])[,.?!;:](?=\\s|$|[\\u3400-\\u9fff])\\s*")

    private fun isCjk(c: Char) = c in '\u3400'..'\u9fff'
    private fun isWordChar(c: Char) = c.isLetterOrDigit() && !isCjk(c)

    /**
     * 新一句接在已有文字后面时用的分隔：英文/数字之间补空格，汉字后面补逗号，
     * 已有标点或空白时不补。
     */
    fun separator(before: CharSequence?, next: String, english: Boolean = PunctSwitch.english): String {
        val prev = before?.lastOrNull() ?: return ""
        val first = next.firstOrNull() ?: return ""
        return when {
            prev.isWhitespace() -> ""
            isWordChar(prev) && isWordChar(first) -> " "
            isCjk(prev) && !(first in "，。！？、；：,.!?;:") -> if (english) ", " else "，"
            prev in ",.!?;:" && !first.isWhitespace() -> " "
            isWordChar(prev) && isCjk(first) -> " "
            else -> ""
        }
    }
}
