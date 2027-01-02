/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard.translate

import org.fcitx.fcitx5.android.ifboard.ai.AiEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslateTest {
    @Test
    fun everyLanguageHasACompletePack() {
        for (l in TranslateLangs.ALL) {
            val code = TranslateLangs.offline(l.code)
            if (code == "en") continue
            for (d in listOf(OfflineModels.find(code, "en"), OfflineModels.find("en", code))) {
                assertNotNull(l.name, d)
                val types = d!!.files.map { it.type }.toSet()
                assertTrue("${d.id} $types", "model" in types && "lex" in types)
                assertTrue("${d.id} $types", "vocab" in types || ("srcvocab" in types && "trgvocab" in types))
                assertTrue(d.files.all { it.sha256.length == 64 && it.size > 10_000 })
            }
            assertEquals(2, OfflineModels.pack(code).size)
        }
        assertEquals(TranslateLangs.ALL.size, TranslateLangs.ALL.map { it.code }.distinct().size)
        assertEquals(TranslateLangs.ALL.size, TranslateLangs.ALL.map { it.name }.distinct().size)
    }

    @Test
    fun chinesePunctuationOnlyAfterChinese() {
        val f = OfflineTranslate::chinesePunctuation
        assertEquals("你好，世界！", f("你好, 世界!"))
        assertEquals("我用 Python, 3.11 版", f("我用 Python, 3.11 版"))
        assertEquals("时间是 10:30，别迟到。", f("时间是 10:30，别迟到。"))
        assertEquals("他说：“好”，然后走了", f("他说:“好”, 然后走了"))
        assertEquals("", f(""))
    }

    @Test
    fun serviceLanguageCodes() {
        assertEquals("ZH-HANS", Translate.deeplCode("zh-CN"))
        assertEquals("zh-Hant", Translate.azureCode("zh-TW"))
        assertEquals("jp", Translate.baiduCode("ja"))
        assertEquals("hu", Translate.baiduCode("hu"))
        // 百度文档里的例子
        assertEquals("f89f9594663708c1605f3d736d01d2d4", Translate.baiduSign("2015063000000001", "apple", "1435660288", "12345678"))
    }

    @Test
    fun endpointAddress() {
        val f = AiEndpoint::normalizeUrl
        assertEquals("https://api.deepseek.com/v1", f("api.deepseek.com/v1/"))
        assertEquals("https://x.com/v1", f(" https://x.com/v1/chat/completions "))
        assertEquals("http://192.168.1.5:11434/v1", f("192.168.1.5:11434/v1"))
        assertNull("公网地址不许明文", f("http://api.example.com/v1"))
        assertNull(f(""))
        assertNull(f("not a url"))
    }

    /** 回复的解析要用 org.json，这里只有空壳，在真机上用真实接口测 */
    @Test
    fun freeServiceLanguageCodes() {
        assertEquals("zh", Translate.yandexCode("zh-TW"))
        assertEquals("hu", Translate.yandexCode("hu"))
    }

    /** 只给认得的服务关思考；名字不带括号里的说明，也不再写「国内可用」 */
    @Test
    fun aiPresets() {
        assertEquals("enable_thinking" to false, AiEndpoint.noThinking("https://api.siliconflow.cn/v1"))
        assertEquals("reasoning_effort" to "none", AiEndpoint.noThinking("https://api.aiapi.network/v1"))
        assertEquals("AI API", AiEndpoint.shortName("https://api.aiapi.network/v1"))
        assertNull(AiEndpoint.noThinking("http://192.168.1.5:11434/v1"))
        assertNull(AiEndpoint.noThinking("https://api.openai.com/v1"))
        assertTrue(AiEndpoint.PRESETS.none { "国内" in it.name + it.note })
        assertTrue(AiEndpoint.PRESETS.none { '（' in AiEndpoint.shortName(it.url) })
    }

    @Test
    fun aiReplyCleanup() {
        assertEquals("Hello", AiEndpoint.cleanReply("<think>\nhmm\n</think>\n\nHello"))
        assertEquals("Hello", AiEndpoint.cleanReply("\"Hello\"", "你好"))
        assertEquals("\"Hello\"", AiEndpoint.cleanReply("\"Hello\"", "“你好”"))
        assertEquals("\"A\" and \"B\"", AiEndpoint.cleanReply("\"A\" and \"B\"", "甲和乙"))
    }

    /** 词表存成别的扩展名，引擎会认不出来（1.7 测试版因此闪退过） */
    @Test
    fun offlineVocabIsSpm() {
        val types = OfflineModels.directions.flatMap { it.files }.map { it.type }.toSet()
        assertTrue(types.any { it.endsWith("vocab") })
        types.forEach { assertEquals(it.endsWith("vocab"), OfflineTranslate.fileName(it).endsWith(".spm")) }
        OfflineModels.directions.forEach { d -> d.files.forEach { assertTrue(it.url, it.url.endsWith(OfflineTranslate.fileName(it.type).substringAfter('.'))) } }
    }
}
