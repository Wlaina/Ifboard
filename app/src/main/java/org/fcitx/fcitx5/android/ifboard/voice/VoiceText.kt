/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 识别出来的字怎么排：空格、标点、两句之间怎么接。
 */
package org.fcitx.fcitx5.android.ifboard.voice

import org.fcitx.fcitx5.android.input.status.PunctSwitch

object VoiceText {
    const val PREF_PUNCT_SPACE = "ifb_voice_punct_space"

    private val spaceAroundCjkPunct = Regex("\\s*([，。！？、；：“”‘’（）《》])\\s*")
    private val spaceBetweenCjk = Regex("(?<=[\\u3400-\\u9fff])\\s+(?=[\\u3400-\\u9fff])")

    private val multiSpace = Regex(" {2,}")
    // tidy 使用英文标点时会把「3：30」写成「3: 30」，只合并合法时分之间的空格。
    private val spacedTime = Regex("""(?<!\d)([01]?\d|2[0-3]): ([0-5]\d)(?!\d)""")
    // 优先匹配网址和邮箱，保留内部标点，末尾的句号仍然参与断句。
    private val sentencePunct = Regex(
        """((?i:https?://|www\.|[a-z0-9._%+-]{1,128}@|[a-z0-9-]{1,63}\.(?=[a-z]{2}))[a-zA-Z0-9._~:/?#@!$&%*+=-]+[a-zA-Z0-9/#%])|""" +
        """[，。！？、；…—“”‘（）《》【】「」『』!?¿¡;"()\[\]]""" +
            """|(?<![A-Za-z])’|’(?![A-Za-z])""" +
            """|(?<!\d)[.,:：]|[.,:：](?!\d)"""
    )

    /** 只处理要显示的文字，保留英文单词内的撇号和数字之间的小数点、千分位逗号、时间冒号。 */
    fun replacePunctuation(text: String): String =
        text.replace(spacedTime, "$1:$2").replace(sentencePunct) { it.groups[1]?.value ?: " " }.replace(multiSpace, " ").trim()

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
     * 英文、数字之间补空格，汉字后面默认补逗号。开启 [punctSpace] 时，连续听写的两句用空格隔开，
     * 接在输入框原文后面时仍要看前一个字符，避免在左括号等符号后多加空格。
     */
    fun separator(
        before: CharSequence?,
        next: String,
        english: Boolean = PunctSwitch.english,
        punctSpace: Boolean = false,
        afterExistingText: Boolean = false
    ): String {
        val prev = before?.lastOrNull() ?: return ""
        val first = next.firstOrNull() ?: return ""
        return when {
            prev.isWhitespace() || (punctSpace && first.isWhitespace()) -> ""
            punctSpace && (!afterExistingText || prev.isLetterOrDigit()) -> " "
            isWordChar(prev) && isWordChar(first) -> " "
            isCjk(prev) && !(first in "，。！？、；：,.!?;:") -> if (english) ", " else "，"
            prev in ",.!?;:" && !first.isWhitespace() -> " "
            isWordChar(prev) && isCjk(first) -> " "
            else -> ""
        }
    }
}
