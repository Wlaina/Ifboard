/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard.voice

import org.junit.Assert.assertEquals
import org.junit.Test

/** 说出来的字，标点跟着「打中文时用英文标点」走 */
class VoicePunctTest {
    private fun zh(s: String) = VoiceText.tidy(s, english = false)
    private fun en(s: String) = VoiceText.tidy(s, english = true)

    @Test
    fun followsTheSwitch() {
        val heard = "明天开会， 记得带电脑 。 你 觉得 怎么样？"
        assertEquals("明天开会，记得带电脑。你觉得怎么样？", zh(heard))
        assertEquals("明天开会, 记得带电脑. 你觉得怎么样?", en(heard))
    }

    @Test
    fun keepsEnglishAndNumbers() {
        val heard = "打开 GitHub, 看 v1.7.3 的 issue. 好吗?"
        assertEquals("打开 GitHub, 看 v1.7.3 的 issue. 好吗？", zh(heard))
        assertEquals("打开 GitHub, 看 v1.7.3 的 issue. 好吗?", en(heard))
        assertEquals("Hello, world.", zh("Hello, world."))
        assertEquals("下午3:30见。", zh("下午3:30见."))
    }

    @Test
    fun joinsTheNextSentence() {
        assertEquals("，", VoiceText.separator("好", "我来了", english = false))
        assertEquals(", ", VoiceText.separator("好", "我来了", english = true))
        assertEquals("", VoiceText.separator("好。", "我来了", english = false))
        assertEquals(" ", VoiceText.separator("ok.", "我来了", english = true))
    }

    @Test
    fun punctuationBecomesOneSpaceInEitherMode() {
        val heard = "你好，明天见！"
        assertEquals("你好 明天见", VoiceText.replacePunctuation(zh(heard)))
        assertEquals("你好 明天见", VoiceText.replacePunctuation(en(heard)))
        assertEquals("你好 明天见", VoiceText.replacePunctuation("  “你好？！”……  明天见！  "))
        assertEquals("Hello world 好吗", VoiceText.replacePunctuation("Hello, world... 好吗?"))
        assertEquals("", VoiceText.replacePunctuation("？！……"))
    }

    @Test
    fun spacesKeepNumbersTimesAndVersions() {
        val heard = "下午3:30，更新到 v1.7.3，下载 1,024.5 MB。"
        assertEquals("下午3:30 更新到 v1.7.3 下载 1,024.5 MB", VoiceText.replacePunctuation(heard))
    }

    @Test
    fun spacesKeepApostrophesInsideEnglishWords() {
        val heard = "‘Don’t go’，那是 John’s book。‘你好’"
        val expected = "Don’t go 那是 John’s book 你好"
        assertEquals(expected, VoiceText.replacePunctuation(zh(heard)))
        assertEquals(expected, VoiceText.replacePunctuation(en(heard)))
    }

    @Test
    fun spacesKeepTimeColonsInEitherMode() {
        val heard = "他说：下午3：30见，晚上20:15再聊。"
        assertEquals("他说 下午3：30见 晚上20:15再聊", VoiceText.replacePunctuation(zh(heard)))
        assertEquals("他说 下午3:30见 晚上20:15再聊", VoiceText.replacePunctuation(en(heard)))
        assertEquals("9:05到23:59", VoiceText.replacePunctuation("9: 05到23: 59"))
        assertEquals("24 30 1 60 123 45 1 234", VoiceText.replacePunctuation("24: 30，1: 60，123: 45，1: 234"))
    }

    @Test
    fun spacesAlsoSeparateSuccessiveSentences() {
        for (english in listOf(false, true)) {
            assertEquals(" ", VoiceText.separator("你好", "明天见", english, punctSpace = true))
            assertEquals(" ", VoiceText.separator("涨了20%", "明天见", english, punctSpace = true))
            assertEquals(" ", VoiceText.separator("学习C++", "很有意思", english, punctSpace = true))
            assertEquals("", VoiceText.separator("你好 ", "明天见", english, punctSpace = true))
            assertEquals("", VoiceText.separator("你好", " 明天见", english, punctSpace = true))
            assertEquals("", VoiceText.separator("", "明天见", english, punctSpace = true))
            assertEquals("", VoiceText.separator("你好", "", english, punctSpace = true))
        }
    }

    @Test
    fun spacesRespectExistingEditorText() {
        assertEquals("", VoiceText.separator("（", "你好", false, punctSpace = true, afterExistingText = true))
        assertEquals("", VoiceText.separator("20%", "你好", false, punctSpace = true, afterExistingText = true))
        assertEquals(" ", VoiceText.separator("你好", "明天见", false, punctSpace = true, afterExistingText = true))
        assertEquals("", VoiceText.separator("学习C++", "很有意思", english = false))
    }

    @Test
    fun addressesAndSpanishPunctuation() {
        assertEquals("见 example.com 或 a.b@example.org", VoiceText.replacePunctuation("见 example.com，或 a.b@example.org。"))
        assertEquals("https://example.com/p?q=1 好", VoiceText.replacePunctuation("https://example.com/p?q=1，好！"))
        assertEquals("Qué tal Bien", VoiceText.replacePunctuation("¿Qué tal? ¡Bien!"))
    }
}
