/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: VaultCore 纯 JVM 单元测试
 */
package org.fcitx.fcitx5.android.ifboard.vault

import app.keemobile.kotpass.constants.BasicField
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

class VaultCoreTest {

    @Test
    fun extractHost_handlesUrlsCredentialsPortsAndRejectsNonDomains() {
        assertEquals("login.github.com", VaultCore.extractHost("HTTPS://User:pw@Login.GitHub.com:8443/a/b?x=1#f"))
        assertEquals("example.com", VaultCore.extractHost("https://example.com./path"))
        assertEquals("192.168.1.10", VaultCore.extractHost("http://192.168.1.10:8080/kdbx"))
        assertEquals("", VaultCore.extractHost("https://[2001:db8::1]:443/x")) // IPv6 字面量无 '.'，按当前规则不识别
        assertEquals("", VaultCore.extractHost("androidapp://com.github.android"))
        assertEquals("", VaultCore.extractHost("localhost"))
        assertEquals("", VaultCore.extractHost(""))
    }

    @Test
    fun registrableDomain_handlesMultiPartSuffixes() {
        assertEquals("github.com", VaultCore.registrableDomain("login.github.com"))
        assertEquals("github.com", VaultCore.registrableDomain("www.github.com"))
        assertEquals("example.co.uk", VaultCore.registrableDomain("a.b.example.co.uk"))
        assertEquals("example.com.cn", VaultCore.registrableDomain("mail.example.com.cn"))
    }

    @Test
    fun firstHttpUrl_and_detectUrlFromCandidates_extractCleanUrls() {
        assertEquals(
            "https://github.com/login",
            VaultCore.firstHttpUrl("GitHub 登录页：https://github.com/login，快来登录。")
        )
        assertEquals("", VaultCore.detectUrlFromCandidates(listOf("普通提示文字", "")))
        assertEquals(
            "https://accounts.google.com",
            VaultCore.detectUrlFromCandidates(listOf("accounts.google.com/signin"))
        )
    }

    @Test
    fun search_supportsMultiTokenAndChineseTitles() {
        val items = listOf(
            VaultItem("1", "GitHub 工作账号", "alice@corp.example", "p1", "https://github.com"),
            VaultItem("2", "GitHub 个人", "bob", "p2", "https://github.com"),
            VaultItem("3", "Google 邮箱", "alice@gmail.com", "p3", "https://accounts.google.com")
        )
        assertEquals(listOf("1"), VaultCore.search(items, "github alice").map { it.uuid })
        assertEquals(listOf("3"), VaultCore.search(items, "邮箱 alice").map { it.uuid })
        assertEquals(3, VaultCore.search(items, "").size)
        assertEquals(1, VaultCore.search(items, "", limit = 1).size)
    }

    @Test
    fun matchForContext_matchesExactHostSubdomainPackageAndTitleFallback() {
        val items = listOf(
            VaultItem("exact", "GitHub exact", "u1", "p1", "https://github.com/login"),
            VaultItem("sub", "GitHub api", "u2", "p2", "https://api.github.com"),
            VaultItem("app", "GitHub Android", "u3", "p3", "androidapp://com.github.android"),
            VaultItem("other", "Other", "u4", "p4", "https://unrelated.example.com")
        )
        // 具体分数断言：包名精确 110 > 精确 host 100 > 同主域 85
        val ranked = VaultCore.scoreMatches(items, "com.github.android", "https://github.com/login")
        assertEquals(listOf("app", "exact", "sub"), ranked.map { it.first.uuid })
        val onlyScored = VaultCore.scoreMatches(items, "com.github.android", "https://github.com/login")
            .associate { it.first.uuid to it.second }
        assertEquals(110, onlyScored["app"])
        assertEquals(100, onlyScored["exact"])
        assertEquals(85, onlyScored["sub"])
        assertEquals(3, onlyScored.size)

        // 无直接 URL 匹配时，域名主词长度 >=3 触发标题兜底
        val fallback = VaultCore.matchForContext(items, "", "https://nonexistentbank.org", limit = 5)
        assertTrue(fallback.isEmpty())
        val fallbackGitlab = VaultCore.matchForContext(
            listOf(VaultItem("gl", "GitLab 内网", "u", "p", "")),
            "",
            "https://gitlab.com/login"
        )
        assertEquals(listOf("gl"), fallbackGitlab.map { it.uuid })
    }

    @Test
    fun openDatabase_roundTripPreservesSecretsAndSkipsRecycleBin() {
        val master = "master-pass-123"
        val credentials = Credentials.from(EncryptedValue.fromString(master))
        var db: KeePassDatabase = KeePassDatabase.Ver4x.create("Root", meta = app.keemobile.kotpass.models.Meta(), credentials = credentials)

        val binUuid = UUID.randomUUID()
        fun entry(title: String, user: String, pass: String, url: String) = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of(
                BasicField.Title() to EntryValue.Plain(title),
                BasicField.UserName() to EntryValue.Plain(user),
                BasicField.Password() to EntryValue.Encrypted(EncryptedValue.fromString(pass)),
                BasicField.Url() to EntryValue.Plain(url),
                BasicField.Notes() to EntryValue.Plain("")
            )
        )

        val normal = entry("GitHub", "octocat", "P@ss.with.dots.", "https://github.com")
        val trailingDot = entry("Web 登录", "用户A", "纯文本密码.", "https://mail.example.com.cn/login")
        val inBin = entry("Deleted", "nobody", "deleted-pw", "https://github.com")
        val subGroup = Group(uuid = UUID.randomUUID(), name = "Sub", entries = listOf(trailingDot))
        val recycleBin = Group(uuid = binUuid, name = "Recycle Bin", entries = listOf(inBin))

        db = (db as KeePassDatabase.Ver4x).copy(
            content = db.content.copy(
                meta = db.content.meta.copy(recycleBinUuid = binUuid),
                group = db.content.group.copy(
                    entries = listOf(normal),
                    groups = listOf(subGroup, recycleBin)
                )
            )
        )
        val bytes = ByteArrayOutputStream().use { out ->
            db.encode(out)
            out.toByteArray()
        }

        // 错误主密码必须失败
        assertFalse(
            runCatching {
                VaultCore.openDatabase(ByteArrayInputStream(bytes), "wrong-password".toCharArray())
            }.isSuccess
        )

        val opened = VaultCore.openDatabase(ByteArrayInputStream(bytes), master.toCharArray())
        val extracted = VaultCore.extractItems(opened)
        assertEquals(2, extracted.size)
        val byTitle = extracted.associateBy { it.title }
        assertEquals("P@ss.with.dots.", byTitle["GitHub"]?.password)
        assertEquals("纯文本密码.", byTitle["Web 登录"]?.password)
        assertFalse(extracted.any { it.title == "Deleted" })
    }
}
