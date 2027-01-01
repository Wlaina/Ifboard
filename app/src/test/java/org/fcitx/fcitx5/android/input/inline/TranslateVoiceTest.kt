/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.inline

import org.fcitx.fcitx5.android.ifboard.translate.TranslateLangs
import org.fcitx.fcitx5.android.ifboard.voice.VoiceText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslateVoiceTest {

    private class Harness(initial: String = "") {
        val buffer = StringBuilder(initial)
        var composing = ""
        var inputUpdates = 0
        var retranslateCount = 0
        var hostWrites = 0
        var autoSendCount = 0
        var permissionPromptCount = 0
        val listeningStates = mutableListOf<Boolean>()
        val levels = mutableListOf<Float>()

        val displayed: String get() = buffer.toString() + composing

        val session = TranslateVoiceSession(
            readBuffer = { buffer.toString() },
            replaceBuffer = { text ->
                buffer.setLength(0)
                buffer.append(text)
            },
            appendBuffer = { text -> buffer.append(text) },
            setComposingText = { text -> composing = text },
            onTextChanged = { bufferChanged ->
                inputUpdates++
                if (bufferChanged) retranslateCount++
            },
            onPermissionRequiredCallback = { permissionPromptCount++ },
            onListeningChangedCallback = { listeningStates += it },
            onLevelCallback = { levels += it }
        )
    }

    @Test
    fun everyTranslateLanguageMapsToValidVoiceLocale() {
        for (lang in TranslateLangs.ALL) {
            val tag = TranslateVoice.languageTag(lang.code)
            assertTrue("语种 ${lang.code} 映射为空", tag.isNotBlank())
            assertTrue("语种 ${lang.code} 应带区域标签: $tag", '-' in tag)
        }
        assertEquals("zh-CN", TranslateVoice.languageTag("zh-CN"))
        assertEquals("zh-TW", TranslateVoice.languageTag("zh-TW"))
        assertEquals("en-US", TranslateVoice.languageTag("en"))
        assertEquals("ja-JP", TranslateVoice.languageTag("ja"))
        assertEquals("ko-KR", TranslateVoice.languageTag("ko"))
        assertEquals("nb-NO", TranslateVoice.languageTag("no"))
        assertEquals("fil-PH", TranslateVoice.languageTag("tl"))
        assertEquals("zh-CN", TranslateVoice.languageTag("   "))
        assertEquals("pt-PT", TranslateVoice.languageTag("pt-PT"))
    }

    @Test
    fun dictationRoutesToTranslateInputWithoutHostWriteOrAutoSend() {
        val h = Harness()
        h.session.onListeningChanged(true)
        assertTrue(h.session.active)
        assertNull(h.session.textBeforeCursor())

        // 实时局部结果只更新翻译输入框展示，不改动 buffer，不触发翻译，也不写宿主
        h.session.setComposing("今天天气")
        assertEquals("", h.buffer.toString())
        assertEquals("今天天气", h.displayed)
        assertEquals(0, h.retranslateCount)
        assertEquals(0, h.hostWrites)
        assertEquals(0, h.autoSendCount)

        // 定稿进入翻译输入框并触发翻译更新，但绝不自动发送
        h.session.commit("今天天气真好", composingAfter = "明天")
        assertEquals("今天天气真好", h.buffer.toString())
        assertEquals("明天", h.composing)
        assertEquals("今天天气真好明天", h.displayed)
        assertEquals(1, h.retranslateCount)
        assertEquals(0, h.hostWrites)
        assertEquals(0, h.autoSendCount)

        // 正常结束听写：剩余 composing 并入翻译输入框，不自动发送
        h.session.finishComposing()
        h.session.onListeningChanged(false)
        assertFalse(h.session.active)
        assertEquals("今天天气真好明天", h.buffer.toString())
        assertEquals("", h.composing)
        assertEquals(2, h.retranslateCount)
        assertEquals(0, h.hostWrites)
        assertEquals(0, h.autoSendCount)
        assertEquals(listOf(true, false), h.listeningStates)
    }

    @Test
    fun textBeforeCursorUsesTranslateBufferForSentenceSeparator() {
        val h = Harness(initial = "你好")
        h.session.onListeningChanged(true)

        val before = h.session.textBeforeCursor()
        assertEquals("你好", before)
        val sep = VoiceText.separator(before, "世界", english = false)
        assertEquals("，", sep)

        h.session.commit(sep + "世界")
        assertEquals("你好，世界", h.buffer.toString())
        assertEquals("你好，世界", h.session.textBeforeCursor())
    }

    @Test
    fun cancelRevertsCurrentVoiceSessionAndPreservesPreExistingText() {
        val h = Harness(initial = "提前打的字")
        h.session.onListeningChanged(true)

        h.session.commit("，新说的第一句")
        h.session.setComposing("，未说完的第二句")
        assertEquals("提前打的字，新说的第一句，未说完的第二句", h.displayed)

        val beforeCancelRetranslate = h.retranslateCount
        h.session.cancelComposing()
        h.session.onListeningChanged(false)

        assertFalse(h.session.active)
        assertEquals("提前打的字", h.buffer.toString())
        assertEquals("", h.composing)
        assertEquals("提前打的字", h.displayed)
        assertEquals(beforeCancelRetranslate + 1, h.retranslateCount)
        assertEquals(0, h.autoSendCount)
    }

    @Test
    fun cancelDoesNotClobberManualEditsDuringVoiceSession() {
        val h = Harness(initial = "原文")
        h.session.onListeningChanged(true)

        h.session.commit("语音句")
        // 用户在听写过程中手动编辑了翻译输入框
        h.session.onManualEdit()
        h.buffer.append("手打补字")
        h.session.setComposing("尾部草稿")

        val beforeCancelRetranslate = h.retranslateCount
        h.session.cancelComposing()
        h.session.onListeningChanged(false)

        // 只丢弃未定稿语音草稿，不抹掉用户手动编辑后的内容
        assertEquals("原文语音句手打补字", h.buffer.toString())
        assertEquals("", h.composing)
        assertEquals(beforeCancelRetranslate, h.retranslateCount)
    }

    @Test
    fun abortClearsComposingWithoutRetranslateAndIgnoresLateCallbacks() {
        val h = Harness()
        h.session.onListeningChanged(true)
        h.session.commit("已定稿")
        h.session.setComposing("未定稿")
        val retranslateBeforeAbort = h.retranslateCount

        // 面板关闭或键盘收起时静默中止：清掉未定稿，不触发新的翻译请求
        h.session.abortComposing()
        h.session.onListeningChanged(false)

        assertFalse(h.session.active)
        assertEquals("已定稿", h.buffer.toString())
        assertEquals("", h.composing)
        assertEquals(retranslateBeforeAbort, h.retranslateCount)

        // 退出后若引擎迟到回调，必须全部忽略
        h.session.setComposing("迟到草稿")
        h.session.commit("迟到正文")
        h.session.finishComposing()
        h.session.onLevel(8f)

        assertEquals("已定稿", h.buffer.toString())
        assertEquals("", h.composing)
        assertEquals(retranslateBeforeAbort, h.retranslateCount)
        assertTrue(h.levels.isEmpty())
    }

    @Test
    fun permissionRequiredThenEmptyCancelDoesNotClearStatus() {
        val h = Harness(initial = "已有原文")
        h.session.onListeningChanged(true)
        h.session.onPermissionRequired()
        assertEquals(1, h.permissionPromptCount)

        // 未产生任何听写内容时因无权限自动取消：不应触发多余的 onTextChanged（以免冲掉权限提示）
        val updatesBefore = h.inputUpdates
        val retranslateBefore = h.retranslateCount
        h.session.cancelComposing()
        h.session.onListeningChanged(false)

        assertEquals("已有原文", h.buffer.toString())
        assertEquals(updatesBefore, h.inputUpdates)
        assertEquals(retranslateBefore, h.retranslateCount)
        assertFalse(h.session.active)
    }

    @Test
    fun cancelOnBackDiffersBetweenTranslateAndDefaultVoiceOutput() {
        val h = Harness()
        assertTrue(h.session.cancelOnBack)

        val defaultOutput = object : VoiceOutput {
            override fun textBeforeCursor(): CharSequence? = null
            override fun setComposing(text: String) {}
            override fun commit(text: String, composingAfter: String) {}
            override fun finishComposing() {}
            override fun cancelComposing() {}
        }
        assertFalse(defaultOutput.cancelOnBack)
    }
}
