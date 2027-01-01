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
                "tag_ref": "refs/tags/v19.3.0",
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

    /** CNB 的 releases/latest 直接就是发布信息，外面没有 release 这一层（2026-12-28 实测） */
    @Test
    fun parsesCnbLatestAsActuallyReturned() {
        val sha = "dfbb2b06".repeat(8)
        val r = WanxiangDict.parseCnbRelease(
            """{"id":"2135","tag_ref":"refs/tags/v18.4.2","title":"v18.4.2-Rime","published_at":"2026-12-22T10:35:48Z",
               "assets":[{"path":"/amzxyz/rime-wanxiang/-/releases/download/v18.4.2/rime-wanxiang-base.zip",
               "name":"rime-wanxiang-base.zip","hash_algo":"sha256","hash_value":"$sha","size_in_byte":26349329,"updated_at":"2026-12-22T10:35:50Z"}]}"""
        )
        assertEquals("18.4.2", r.version)
        assertEquals(sha, r.sha256)
        assertEquals("https://cnb.cool/amzxyz/rime-wanxiang/-/releases/download/v18.4.2/rime-wanxiang-base.zip", r.url)
    }

    @Test
    fun readsVersionFromReleasePageOnly() {
        val base = "https://github.com/amzxyz/rime-wanxiang/releases/tag/"
        assertEquals("18.4.2", WanxiangDict.versionFromReleaseUrl(base + "v18.4.2"))
        for (bad in listOf(null, "", "https://github.com/login", base + "v1/../x", "http://github.com/amzxyz/rime-wanxiang/releases/tag/v9", "https://evil.test/v9")) {
            assertEquals(null, WanxiangDict.versionFromReleaseUrl(bad))
        }
    }

    private fun remote(version: String, sha: String? = "a".repeat(64)) =
        WanxiangDict.Remote(version, "", "", 1, sha, WanxiangDict.SOURCE_CNB)

    @Test
    fun fallsBackThroughPageAndMirror() {
        val limited = { throw DictSources.RateLimited() }
        val down = { error("网络无法连接") }
        assertEquals("1.0", WanxiangDict.resolveRemote({ remote("1.0") }, down, down).version)
        assertEquals("18.4.2", WanxiangDict.resolveRemote(limited, { "18.4.2" }, { remote("18.4.2") }).version)
        assertTrue(WanxiangDict.resolveRemote(limited, down, { remote("18.4.2") }).hasTrustedDigest)
        // 镜像没跟上或连不上：知道有新版，但没有摘要就不能下载
        for (cnb in listOf({ remote("18.4.1") }, down)) {
            val r = WanxiangDict.resolveRemote(limited, { "18.4.2" }, cnb)
            assertEquals("18.4.2", r.version)
            assertFalse(r.hasTrustedDigest)
        }
    }

    @Test
    fun allSourcesDownSaysItPlainly() {
        val down = { error("网络请求失败：Unable to resolve host") }
        val limited = runCatching { WanxiangDict.resolveRemote({ throw DictSources.RateLimited() }, down, down) }.exceptionOrNull()!!.message!!
        val offline = runCatching { WanxiangDict.resolveRemote(down, down, down) }.exceptionOrNull()!!.message!!
        assertEquals("GitHub 请求已达上限，备用源不可用，请稍后重试", limited)
        assertEquals("GitHub 和备用源均无法连接，请稍后重试", offline)
        for (code in listOf(403, 404, 429, 500)) {
            assertFalse(runCatching { DictSources.requireOk(code) }.exceptionOrNull()!!.message!!.contains(code.toString()))
        }
    }
}
