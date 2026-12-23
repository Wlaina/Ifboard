/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class WanxiangDictTest {
    private fun convert(text: String, dedupe: Boolean) = ByteArrayOutputStream().also {
        WanxiangDict.convert("zi", text.byteInputStream(), it, dedupe)
    }.toString("UTF-8").substringAfter("...\n")

    @Test
    fun tonesAreRemovedLikeRimeIce() {
        assertEquals("ni hao", WanxiangDict.stripTone("nǐ hǎo"))
        assertEquals("lv nve lve ju", WanxiangDict.stripTone("lǜ nüè lüè jū"))
        assertEquals("m ng hm", WanxiangDict.stripTone("m̄ ňg hm"))
    }

    @Test
    fun mergesReadingsThatOnlyDifferInTone() {
        val src = "# 注释\n---\nname: zi\n...\n啊\ta\t759839\n啊\tā\t11024\n阿\tā\t11249\n#x\ty\t1\n宜乎\tyí hū\t10s\n鼻塞\tbí sāi\t100\t鼻塞(sè)\n"
        assertEquals("啊\ta\t759839\n阿\ta\t11249\n宜乎\tyi hu\t10\n鼻塞\tbi sai\t100\n", convert(src, true))
        assertTrue(convert(src, false).contains("啊\ta\t11024\n"))
    }

    @Test
    fun syllablesWithoutVowelsAreSpelledLikeRimeIce() {
        val src = "---\n...\n嗯\tń\t7\n嗯\tńg\t4\n嗯嗯\tńg ń\t3\n哼\thèng\t9\n哼\thng\t1\n呣\tḿ\t2\n能\tnéng\t5\n"
        val once = convert(src, true)
        assertEquals("嗯\ten\t7\n嗯嗯\ten en\t3\n哼\theng\t9\n呣\tmu\t2\n能\tneng\t5\n", once)
        // 旧词典就地再转一遍，结果要一样
        assertEquals(once, convert("---\n...\n$once", true))
    }

    @Test
    fun mainDictOnlyReplacesImportTables() {
        val src = "# Rime dictionary\n---\nname: rime_ice\nversion: \"1\"\nimport_tables:\n  - cn_dicts/8105 # 字表\n  # - mydict\n...\n\nA\tA\n"
        val out = WanxiangDict.mainDict(src)
        assertTrue(out.startsWith(WanxiangDict.MARKER))
        assertTrue(out.contains("name: rime_ice\n"))
        assertTrue(out.contains("import_tables:\n  - wanxiang_dicts/zi\n  - wanxiang_dicts/jichu\n"))
        assertTrue(out.endsWith("  - wanxiang_dicts/yiren\n...\n\nA\tA\n"))
        assertTrue(!out.contains("cn_dicts"))
    }

    @Test
    fun comparesSemanticVersionsCorrectly() {
        assertTrue(WanxiangDict.compareVersions("18.5.0", "18.4.1") > 0)
        assertTrue(WanxiangDict.compareVersions("v19.0.0", "18.12.3") > 0)
        assertEquals(0, WanxiangDict.compareVersions("v18.4.1", "18.4.1"))
        assertTrue(WanxiangDict.compareVersions("18.4.0", "18.4.1") < 0)
    }

    @Test
    fun parsesGithubReleaseWithAndWithoutTrustedDigest() {
        val sha = "a".repeat(64)
        val withDigest = """
            {
              "tag_name": "v19.2.0",
              "published_at": "2026-12-18T10:00:00Z",
              "assets": [
                {
                  "name": "rime-wanxiang-base.zip",
                  "browser_download_url": "https://example.com/rime-wanxiang-base.zip",
                  "size": 27000000,
                  "updated_at": "2026-12-19T08:00:00Z",
                  "digest": "sha256:$sha"
                }
              ]
            }
        """.trimIndent()
        val r1 = WanxiangDict.parseGithubRelease(withDigest)
        assertEquals("19.2.0", r1.version)
        assertEquals("2026-12-19", r1.date)
        assertEquals(27_000_000L, r1.size)
        assertEquals(sha, r1.sha256)
        assertTrue(r1.hasTrustedDigest)

        val noDigest = """
            {
              "tag_name": "v19.2.1",
              "published_at": "2026-12-19T10:00:00Z",
              "assets": [
                {
                  "name": "rime-wanxiang-base.zip",
                  "browser_download_url": "https://example.com/rime-wanxiang-base.zip",
                  "size": 27000000
                }
              ]
            }
        """.trimIndent()
        val r2 = WanxiangDict.parseGithubRelease(noDigest)
        assertNull(r2.sha256)
        assertFalse(r2.hasTrustedDigest)
    }

    @Test
    fun parsesCnbMirrorReleaseDigest() {
        val sha = "0123456789abcdef".repeat(4)
        val json = """
            {
              "release": {
                "tag_name": "v19.3.0",
                "published_at": "2026-12-19T12:00:00Z",
                "assets": [
                  {
                    "name": "rime-wanxiang-base.zip",
                    "path": "/amzxyz/rime-wanxiang/-/releases/download/v19.3.0/rime-wanxiang-base.zip",
                    "size_in_byte": 26500000,
                    "hash_algo": "sha256",
                    "hash_value": "$sha"
                  }
                ]
              }
            }
        """.trimIndent()
        val r = WanxiangDict.parseCnbRelease(json)
        assertEquals("19.3.0", r.version)
        assertEquals(WanxiangDict.SOURCE_CNB, r.source)
        assertTrue(r.url.startsWith("https://cnb.cool/"))
        assertTrue(r.hasTrustedDigest)
        assertEquals(sha, r.sha256)
    }
}
