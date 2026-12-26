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
}
