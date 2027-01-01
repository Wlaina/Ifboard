/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RimeIceDictTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun extractsAndNormalizesHeaderDates() {
        val header = """
            # Rime dictionary
            ---
            name: base
            version: "2026.11.05"
            sort: by_weight
            ...
        """.trimIndent()
        assertEquals("2026.11.05", RimeIceDict.extractVersionFromHeader(header))
        assertEquals("2026-11-05", RimeIceDict.normalizeDate("2026.11.05"))
        assertEquals("2026-03-09", RimeIceDict.normalizeDate("2026-3-9"))
        assertTrue(RimeIceDict.compareVersionDates("2026-12-01", "2026-11-30") > 0)
        assertTrue(RimeIceDict.compareVersionDates("2026.11.01", "2026-11-01") == 0)
        // 非标准文案（如回退的“内置”）绝不能被误判为比有效日期更新
        assertTrue(RimeIceDict.compareVersionDates("内置", "2026-11-01") < 0)
        assertTrue(RimeIceDict.compareVersionDates("2026-11-01", "内置") > 0)
    }

    @Test
    fun computesStandardGitBlobSha1() {
        // `printf "hello\n" | git hash-object --stdin` == ce013625030ba8dba906f756967f9e9ca394464a
        val sha = RimeIceDict.gitBlobSha1("hello\n".toByteArray(Charsets.UTF_8))
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", sha)
    }

    @Test
    fun validatesDictContentStructure() {
        val valid = (
            "---\nname: base\nversion: \"2026-11-01\"\nsort: by_weight\n...\n" +
                "中国\tzhong guo\t1000\n"
            ).toByteArray(Charsets.UTF_8)
        assertTrue(RimeIceDict.isValidDictContent("base.dict.yaml", valid))
        assertFalse(RimeIceDict.isValidDictContent("ext.dict.yaml", valid))
        assertFalse(RimeIceDict.isValidDictContent("base.dict.yaml", "<html>404 Not Found</html>".toByteArray()))
        assertFalse(RimeIceDict.isValidDictContent("base.dict.yaml", "---\nname: base\n...\n".toByteArray()))
    }

    @Test
    fun scansMaxVersionAcrossRimeDir() {
        val rimeDir = tmp.newFolder("rime")
        File(rimeDir, "rime_ice.dict.yaml").writeText("---\nname: rime_ice\nversion: \"2026-09-01\"\n...\n")
        val cn = File(rimeDir, "cn_dicts").apply { mkdirs() }
        File(cn, "base.dict.yaml").writeText("---\nname: base\nversion: \"2026-11-20\"\n...\n")
        File(cn, "ext.dict.yaml").writeText("---\nname: ext\nversion: \"2026.10.15\"\n...\n")
        assertEquals("2026-11-20", RimeIceDict.scanDirVersion(rimeDir))
    }

    @Test
    fun applyWithRollbackReplacesOfficialDictsWithoutTouchingUserDict() {
        val cn = tmp.newFolder("cn_dicts")
        val staging = tmp.newFolder("staging")
        val backup = tmp.newFolder("backup")

        val userCustom = File(cn, "my_user_custom.dict.yaml").apply { writeText("custom-content") }
        for (name in RimeIceDict.DICT_FILES) {
            File(cn, name).writeText("old-$name")
            File(staging, name).writeText("new-$name")
        }

        RimeIceDict.applyWithRollback(staging, cn, backup)

        for (name in RimeIceDict.DICT_FILES) {
            assertEquals("new-$name", File(cn, name).readText())
        }
        assertEquals("custom-content", userCustom.readText())
    }

    @Test
    fun applyWithRollbackRestoresOldFilesWhenStagingIncomplete() {
        val cn = tmp.newFolder("cn_dicts_fail")
        val staging = tmp.newFolder("staging_fail")
        val backup = tmp.newFolder("backup_fail")

        // 先放部分旧词典，并让最后一个词典在 staging 中缺失触发失败
        val existing = RimeIceDict.DICT_FILES.take(3)
        for (name in existing) {
            File(cn, name).writeText("old-$name")
        }
        for (name in RimeIceDict.DICT_FILES.dropLast(1)) {
            File(staging, name).writeText("new-$name")
        }

        var failed = false
        try {
            RimeIceDict.applyWithRollback(staging, cn, backup)
        } catch (_: IllegalStateException) {
            failed = true
        }
        assertTrue(failed)

        // 原有文件必须完整回滚，原本不存在的新增文件必须清理掉
        for (name in existing) {
            assertEquals("old-$name", File(cn, name).readText())
        }
        for (name in RimeIceDict.DICT_FILES.drop(3)) {
            assertFalse("unexpected leftover $name", File(cn, name).exists())
        }
    }

    /** 雾凇 2026-12 起 base.dict.yaml 头部前有约 150 KB 注释：校验和版本读取都要能越过它 */
    @Test
    fun readsHeaderAfterLongLeadingComments() {
        val comments = buildString { repeat(4000) { append("# 很长的说明注释，第 ").append(it).append(" 行\n") } }
        val text = comments + "---\nname: base\nversion: \"2026-12-14\"\nsort: by_weight\n...\n" +
            "中国\tzhong guo\t1000\n".repeat(50000)
        assertTrue(comments.toByteArray().size > 100_000)
        val head = RimeIceDict.readDictHead(text.byteInputStream())
        assertTrue(head.length < text.length / 2)
        assertTrue(RimeIceDict.isValidDictContent("base.dict.yaml", head.toByteArray()))
        assertEquals("2026-12-14", RimeIceDict.extractVersionFromHeader(head))
        val rimeDir = tmp.newFolder("rime-long")
        File(rimeDir, "cn_dicts").mkdirs()
        File(rimeDir, "cn_dicts/base.dict.yaml").writeText(text)
        assertEquals("2026-12-14", RimeIceDict.scanDirVersion(rimeDir))
    }

    @Test
    fun readsNewestCommitFromFeed() {
        val atom = """<feed><updated>2026-12-24T00:00:00Z</updated><entry>
            <id>tag:github.com,2008:Grit::Commit/1b6b7d8f02889df9a7fb17e6597bcb4b3835c8f9</id><title>x</title>
            <updated>2026-12-23T09:49:14Z</updated></entry><entry>
            <id>tag:github.com,2008:Grit::Commit/a324536f15d62f0f46315c4ee93f58d01d294342</id><updated>2026-12-14T05:27:59Z</updated></entry></feed>"""
        assertEquals("1b6b7d8f02889df9a7fb17e6597bcb4b3835c8f9" to "2026-12-23", RimeIceDict.parseCommitFeed(atom))
        assertTrue(runCatching { RimeIceDict.parseCommitFeed("<html>") }.isFailure)
    }

    @Test
    fun jsDelivrListingIsCheckedBySha256() {
        val text = "hello\n".toByteArray()
        // sha256("hello\n") 的 base64
        val hash = java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(text))
        val json = RimeIceDict.DICT_FILES.joinToString(",", """{"files":[""", "]}") { """{"name":"/cn_dicts/$it","hash":"$hash","size":6}""" }
        val files = RimeIceDict.parseJsDelivrFiles(json)
        assertEquals(RimeIceDict.DICT_FILES, files.map { it.name })
        val good = tmp.newFile("good").apply { writeBytes(text) }
        val bad = tmp.newFile("bad").apply { writeBytes("hellO\n".toByteArray()) }
        assertTrue(RimeIceDict.digestMatches(files[0], good))
        assertFalse(RimeIceDict.digestMatches(files[0], bad))
        val remote = RimeIceDict.Remote("2026-12-23", "2026-12-23", "x", 36, "", files)
        assertTrue(RimeIceDict.changedFiles(remote) { good }.isEmpty())
        assertEquals(6, RimeIceDict.changedFiles(remote) { bad }.size)
        // 缺词典、没摘要都不认
        assertTrue(runCatching { RimeIceDict.parseJsDelivrFiles(json.replaceFirst("/cn_dicts/ext", "/cn_dicts/no")) }.isFailure)
        assertTrue(runCatching { RimeIceDict.parseJsDelivrFiles(json.replaceFirst(hash, "")) }.isFailure)
    }

    @Test
    fun tagFallbackNeverGoesBackOrPretendsUpToDate() {
        val limited = { throw DictSources.RateLimited() }
        val down = { error("x") }
        fun at(date: String) = { RimeIceDict.Remote(date, date, date, 1, "", emptyList()) }
        assertEquals("2026.12.20", RimeIceDict.latestTag("""{"versions":[{"version":"2026.06.30"},{"version":"2026.12.20"},{"version":"nightly"}]}"""))
        assertEquals("2026-12-23", RimeIceDict.resolveRemote(limited, at("2026-12-23"), down, "2026-12-12").date)
        assertEquals("2026-12-20", RimeIceDict.resolveRemote(limited, down, at("2026-12-20"), "2026-12-12").date)
        val stale = runCatching { RimeIceDict.resolveRemote(limited, down, at("2026-06-30"), "2026-12-12") }.exceptionOrNull()!!.message!!
        assertTrue(stale.startsWith("GitHub 请求已达上限，备用源暂无更新版本"))
        val none = runCatching { RimeIceDict.resolveRemote(down, down, down, "2026-12-12") }.exceptionOrNull()!!.message!!
        assertTrue(none.startsWith("GitHub 和备用源均无法连接"))
    }

    @Test
    fun downloadChecksEverySourceAndRemembersWinner() = kotlinx.coroutines.runBlocking {
        val bytes = "---\nname: base\nversion: 2026-12-01\nsort: by_weight\n...\n词典\tci dian\t100\n".toByteArray()
        val rf = RimeIceDict.RemoteFile("base.dict.yaml", bytes.size.toLong(), RimeIceDict.gitBlobSha1(bytes))
        val out = tmp.newFile()
        val urls = mutableListOf<String>()
        val (winner, date) = RimeIceDict.downloadVerified("ref", rf, out, 0) { url ->
            urls += url
            when (urls.size) {
                1 -> throw java.net.SocketException("Connection reset")
                2 -> out.writeBytes(ByteArray(bytes.size))
                else -> out.writeBytes(bytes)
            }
        }
        assertEquals(3, urls.distinct().size)
        assertEquals("2026-12-01", date)
        RimeIceDict.downloadVerified("ref", rf, out, winner) {
            assertEquals(urls.last(), it)
            out.writeBytes(bytes)
        }
        Unit
    }

    @Test
    fun downloadStopsOnCancelAndRejectsBadFiles() = kotlinx.coroutines.runBlocking {
        val rf = RimeIceDict.RemoteFile("base.dict.yaml", 3, "a".repeat(40))
        val out = tmp.newFile()
        var calls = 0
        val error = runCatching {
            RimeIceDict.downloadVerified("ref", rf, out, 0) {
                calls++
                throw kotlinx.coroutines.CancellationException()
            }
        }.exceptionOrNull()
        assertTrue(error is kotlinx.coroutines.CancellationException)
        assertEquals(1, calls)
        assertTrue(runCatching {
            RimeIceDict.downloadVerified("ref", rf, out, 1) { out.writeText("bad") }
        }.isFailure)
        assertFalse(out.exists())
    }
}
