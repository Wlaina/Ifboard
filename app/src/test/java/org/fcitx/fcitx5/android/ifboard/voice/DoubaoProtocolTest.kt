/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class DoubaoProtocolTest {
    private fun gzip(b: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()
    private fun body(frame: ByteArray): ByteArray {
        val size = ByteBuffer.wrap(frame, 4, 4).getInt()
        assertEquals(frame.size - 8, size)
        return GZIPInputStream(frame.copyOfRange(8, frame.size).inputStream()).use { it.readBytes() }
    }
    private fun head(frame: ByteArray) = frame.take(4).map { it.toInt() and 255 }

    @Test
    fun requestFrame() {
        val f = DoubaoProtocol.request()
        assertEquals(listOf(0x11, 0x10, 0x11, 0), head(f))
        val json = String(body(f))
        assertTrue("\"model_name\":\"bigmodel\"" in json)
        assertTrue("\"enable_nonstream\":true" in json)
    }

    @Test
    fun audioFrames() {
        val f = DoubaoProtocol.audio(listOf(floatArrayOf(0f, 0.5f), floatArrayOf(-1f, 1f)), last = false)
        assertEquals(listOf(0x11, 0x20, 0x01, 0), head(f))
        // 16 位小端：0、16384、-32768、32767
        assertArrayEquals(byteArrayOf(0, 0, 0, 0x40, 0, 0x80.toByte(), 0xff.toByte(), 0x7f), body(f))
        val end = DoubaoProtocol.audio(emptyList(), last = true)
        assertEquals(0x22, end[1].toInt())
        assertEquals(0, body(end).size)
    }

    private fun reply(flags: Int, text: String): ByteArray {
        val z = gzip(text.toByteArray())
        return ByteBuffer.allocate(12 + z.size).put(0x11).put((0x90 or flags).toByte()).put(0x11).put(0).putInt(3).putInt(z.size).put(z).array()
    }

    @Test
    fun parsesReplies() {
        val r = DoubaoProtocol.parse(reply(1, "{\"result\":{}}"))!!
        assertFalse(r.last)
        assertEquals("{\"result\":{}}", r.body)
        assertEquals(0, r.error)
        assertTrue(DoubaoProtocol.parse(reply(3, "{}"))!!.last)
    }

    @Test
    fun parsesErrors() {
        val msg = "{\"error\":\"bad\"}".toByteArray()
        val f = ByteBuffer.allocate(12 + msg.size).put(0x11).put(0xF0.toByte()).put(0x10).put(0).putInt(45000001).putInt(msg.size).put(msg).array()
        val r = DoubaoProtocol.parse(f)!!
        assertEquals(45000001, r.error)
        assertFalse(r.last)
        assertNull(DoubaoProtocol.parse(byteArrayOf(0x11)))
        assertNull(DoubaoProtocol.parse(ByteArray(12)))
    }

    @Test
    fun splitsSentences() {
        val json = """{"result":{"text":"这是字节跳动，今日头条","utterances":[{"definite":true,"text":"这是字节跳动，"},{"definite":false,"text":"今日头条"}]}}"""
        assertEquals(
            listOf(DoubaoProtocol.Sentence("这是字节跳动，", true), DoubaoProtocol.Sentence("今日头条", false)),
            DoubaoProtocol.sentences(json)
        )
        // 文档里 result 也可能是数组；没有分句时整段当作还没定的
        assertEquals(listOf(DoubaoProtocol.Sentence("你好", false)), DoubaoProtocol.sentences("""{"result":[{"text":"你好"}]}"""))
        assertTrue(DoubaoProtocol.sentences("{}").isEmpty())
        assertTrue(DoubaoProtocol.sentences("不是 JSON").isEmpty())
    }

    /** 豆包中途出错时，只把还没认完的那部分交给离线识别 */
    @Test
    fun keepsOnlyWhatWasNotHeard() {
        val u = DoubaoVoice.Unheard()
        repeat(20) { i -> u.add(FloatArray(OfflineAsr.SAMPLE_RATE / 10) { i.toFloat() }) }
        u.done(1000)
        assertEquals(10f, u.take().first()[0])
        repeat(5) { u.add(FloatArray(1600)) }
        u.done(-1)
        assertEquals(0, u.take().size)
    }
}
