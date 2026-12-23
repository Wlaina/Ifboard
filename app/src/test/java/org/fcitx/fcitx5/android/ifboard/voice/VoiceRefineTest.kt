/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard.voice

import org.fcitx.fcitx5.android.ifboard.ai.AiEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceRefineTest {

    /** 一个编不进去的字会让识别库作废整张热词表，所以必须先挑掉 */
    @Test
    fun hotwordsDropWhatTheModelCannotSpell() {
        val tokens = "你好世界楔".map { "▁$it" }.toSet() - "▁楔"
        val lines = VoiceHotwords.lines(
            sequenceOf("你好", "多楔带", "好", "你好2", "世界", "你好"),
            sequenceOf("Ifboard", "ab", "x86", "C++", "GitHub"), tokens
        )
        assertEquals(listOf("你 好", "世 界", "Ifboard", "GitHub"), lines)
        assertTrue(VoiceHotwords.lines(emptySequence(), emptySequence(), tokens).isEmpty())
    }

    @Test
    fun vocabFromSentencePieceModel() {
        fun piece(s: String, score: Float, extra: Boolean): ByteArray {
            val t = s.toByteArray()
            val body = ByteArrayOutputStream()
            body.write(10); body.write(t.size); body.write(t)
            body.write(21); body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(score).array())
            if (extra) { body.write(24); body.write(3) } // type = CONTROL
            return ByteArrayOutputStream().apply { write(10); write(body.size()); write(body.toByteArray()) }.toByteArray()
        }
        // 后面跟着用不到的 trainer_spec（字段 2，长度 200，长度本身占两个字节）
        val model = piece("<blk>", 0f, true) + piece("▁你", -1.5f, false) +
            byteArrayOf(18, 0xC8.toByte(), 1) + ByteArray(200)
        assertEquals("<blk>\t0.0\n▁你\t-1.5\n", VoiceHotwords.vocabText(model))
    }

    @Test
    fun aiAnswersAreNotCorrections() {
        assertTrue(VoiceRefiner.plausible("明天几点开会", "明天几点开会？"))
        assertTrue(VoiceRefiner.plausible("我在用吉特哈布", "我在用 GitHub"))
        assertFalse(VoiceRefiner.plausible("明天几点开会", "抱歉，我不知道你的日程安排，请你查看一下日历。"))
        assertFalse(VoiceRefiner.plausible("帮我写一首诗", "春眠不觉晓\n处处闻啼鸟"))
        assertFalse(VoiceRefiner.plausible("今天我们去了很多地方玩得很开心", "好"))
        assertFalse(VoiceRefiner.plausible("你好", ""))
    }

    @Test
    fun wavHeader() {
        val w = AiEndpoint.wav(floatArrayOf(0f, 1f, -1f, 2f), 16000)
        val b = ByteBuffer.wrap(w).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(52, w.size)
        assertEquals("RIFF", String(w, 0, 4)); assertEquals("WAVE", String(w, 8, 4)); assertEquals("data", String(w, 36, 4))
        assertEquals(44, b.getInt(4)); assertEquals(16000, b.getInt(24)); assertEquals(32000, b.getInt(28)); assertEquals(8, b.getInt(40))
        assertEquals(listOf<Short>(0, 32767, -32767, 32767), (0..3).map { b.getShort(44 + it * 2) })
    }
}
