/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 个人 Rime 设置与自定义短语 WebDAV 同步策略及端到端单测
 */
package org.fcitx.fcitx5.android.ifboard

import com.sun.net.httpserver.HttpServer
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

class SettingsSyncTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class InMemoryRemoteStore : SettingsSync.RemoteStore {
        val dirs = mutableSetOf<String>()
        val files = linkedMapOf<String, SettingsSync.RemoteBlob>()
        val contentTypes = linkedMapOf<String, String>()

        override fun mkcol(path: String) {
            dirs += path.trim('/')
        }

        override fun getWithMeta(path: String): SettingsSync.RemoteBlob? = files[path.trim('/')]

        override fun put(path: String, bytes: ByteArray, contentType: String) {
            val clean = path.trim('/')
            files[clean] = SettingsSync.RemoteBlob(bytes.copyOf(), System.currentTimeMillis())
            contentTypes[clean] = contentType
        }

        override fun delete(path: String) {
            files.remove(path.trim('/'))
        }

        override fun list(path: String): List<String> {
            val prefix = path.trim('/') + "/"
            return files.keys
                .filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix) }
                .filter { !it.contains('/') }
        }
    }

    @Test
    fun light_sync_touches_only_completions_and_blocklist() {
        val rimeDir = tmp.newFolder("rimeLight")
        val stateFile = File(tmp.root, "stateLight.json")
        val store = InMemoryRemoteStore()
        File(rimeDir, "default.custom.yaml").writeText("patch:\n  menu/page_size: 7\n")
        File(rimeDir, "custom_phrase.txt").writeText("# header\n你好\tnihao\t10\n")
        File(rimeDir, WordLearner.MANUAL_FILE).writeText("# 模板\nsomeone@example.com\n")

        val out = SettingsSync.syncAll(
            rimeDir, stateFile, store, "Ifboard", "Android-light", nowMs = 1000L,
            only = setOf(WordLearner.MANUAL_FILE, WordLearner.BLOCK_FILE)
        )
        assertEquals(1, out.uploaded)
        assertEquals(listOf(WordLearner.MANUAL_FILE), out.changedFiles)
        assertTrue(store.files.containsKey("Ifboard/_settings/shared/${WordLearner.MANUAL_FILE}"))
        assertFalse(store.files.containsKey("Ifboard/_settings/shared/custom_phrase.txt"))
        assertFalse(store.files.keys.any { it.startsWith("Ifboard/_settings/android/") })

        // 另一台设备只有空模板：轻量同步把词条拉下来，模板不会反过来盖掉云端
        val otherDir = tmp.newFolder("rimeLight2")
        File(otherDir, WordLearner.MANUAL_FILE).writeText("# 只有注释的模板\n")
        val out2 = SettingsSync.syncAll(
            otherDir, File(tmp.root, "stateLight2.json"), store, "Ifboard", "PC-light", nowMs = 5000L,
            only = setOf(WordLearner.MANUAL_FILE, WordLearner.BLOCK_FILE)
        )
        assertEquals(0, out2.uploaded)
        assertEquals(1, out2.downloaded)
        assertTrue(File(otherDir, WordLearner.MANUAL_FILE).readText().contains("someone@example.com"))
    }

    @Test
    fun empty_cloud_uploads_only_non_default_non_empty_files() {
        val rimeDir = tmp.newFolder("rime1")
        val stateFile = File(tmp.root, "state1.json")
        val store = InMemoryRemoteStore()

        // default.custom.yaml：个人设置（非默认）
        File(rimeDir, "default.custom.yaml").writeText("patch:\n  menu/page_size: 7\n")
        // double_pinyin_flypy.custom.yaml：带新标记的公开默认
        File(rimeDir, "double_pinyin_flypy.custom.yaml").writeText(
            "${SettingsSync.ANDROID_DEFAULT_MARKER}\npatch:\n  translator/max_homophones: 8\n"
        )
        // rime_ice.custom.yaml：旧版无标记公开默认
        File(rimeDir, "rime_ice.custom.yaml").writeText(
            "patch:\n  grammar:\n    language: wanxiang-lts-zh-hans\n  translator/enable_correction: true\n"
        )
        // custom_phrase.txt：有效短语
        File(rimeDir, "custom_phrase.txt").writeText("# header\n你好\tnihao\t10\n")
        // custom_phrase_double.txt：仅注释占位符
        File(rimeDir, "custom_phrase_double.txt").writeText("# Rime table\n# encoding: utf-8\n")

        val out = SettingsSync.syncAll(rimeDir, stateFile, store, "Ifboard", "Android-test", nowMs = 1000L)
        assertEquals(2, out.uploaded)
        assertEquals(0, out.downloaded)
        assertEquals(5, out.skipped) // 含不存在的 ifb_completions.txt 与 ifb_learn_block.txt
        assertTrue(store.files.containsKey("Ifboard/_settings/android/default.custom.yaml"))
        assertFalse(store.files.containsKey("Ifboard/_settings/android/double_pinyin_flypy.custom.yaml"))
        assertFalse(store.files.containsKey("Ifboard/_settings/android/rime_ice.custom.yaml"))
        assertTrue(store.files.containsKey("Ifboard/_settings/shared/custom_phrase.txt"))
        assertFalse(store.files.containsKey("Ifboard/_settings/shared/custom_phrase_double.txt"))
        assertEquals(2, SettingsSync.countCloudSettings(store, "Ifboard"))
    }

    @Test
    fun fresh_device_public_default_never_overwrites_cloud_even_with_newer_mtime() {
        val store = InMemoryRemoteStore()
        val cloudDefault = "patch:\n  schema_list:\n    - schema: double_pinyin_flypy\n".toByteArray()
        val cloudFlypy = "patch:\n  speller/algebra:\n    - erase/^xx$/\n".toByteArray()
        val cloudPhrase = "# header\n常用词\tcyci\t1\n".toByteArray()

        store.put("Ifboard/_settings/android/default.custom.yaml", cloudDefault)
        store.put("Ifboard/_settings/android/double_pinyin_flypy.custom.yaml", cloudFlypy)
        store.put("Ifboard/_settings/shared/custom_phrase.txt", cloudPhrase)
        store.put(
            "Ifboard/_settings/android/meta.json",
            SettingsSync.serializeMeta(
                mapOf(
                    "default.custom.yaml" to SettingsSync.MetaEntry(SettingsSync.sha256Hex(cloudDefault), 1000L, cloudDefault.size, "old"),
                    "double_pinyin_flypy.custom.yaml" to SettingsSync.MetaEntry(SettingsSync.sha256Hex(cloudFlypy), 1000L, cloudFlypy.size, "old")
                )
            ).toByteArray()
        )
        store.put(
            "Ifboard/_settings/shared/meta.json",
            SettingsSync.serializeMeta(
                mapOf("custom_phrase.txt" to SettingsSync.MetaEntry(SettingsSync.sha256Hex(cloudPhrase), 1000L, cloudPhrase.size, "old"))
            ).toByteArray()
        )

        val newRimeDir = tmp.newFolder("rime_fresh")
        val stateFile = File(tmp.root, "state_fresh.json")
        // 新设备上的公开默认（带有比云端更新的 mtime = 9_999_999_000）
        val localFlypy = File(newRimeDir, "double_pinyin_flypy.custom.yaml").apply {
            writeText("${SettingsSync.ANDROID_DEFAULT_MARKER}\npatch:\n  translator/max_homophones: 8\n")
            setLastModified(9_999_999_000L)
        }
        // 旧版无标记公开默认
        val localRimeIce = File(newRimeDir, "rime_ice.custom.yaml").apply {
            writeText("patch:\n  grammar:\n    language: wanxiang-lts-zh-hans\n  translator/enable_correction: true\n")
            setLastModified(9_999_999_000L)
        }
        // 仅注释的占位短语文件
        File(newRimeDir, "custom_phrase.txt").apply {
            writeText("# Rime table\n# empty\n")
            setLastModified(9_999_999_000L)
        }
        // 同时测试 windows 默认标记识别
        assertTrue(SettingsSync.isPublicDefault("default.custom.yaml", "${SettingsSync.WINDOWS_DEFAULT_MARKER}\npatch:\n".toByteArray()))
        assertNotNull(localRimeIce)

        val out = SettingsSync.syncAll(newRimeDir, stateFile, store, "Ifboard", "Android-new", nowMs = 2000L)
        assertEquals(0, out.uploaded)
        assertEquals(3, out.downloaded)
        assertArrayEquals(cloudDefault, File(newRimeDir, "default.custom.yaml").readBytes())
        assertArrayEquals(cloudFlypy, localFlypy.readBytes())
        assertArrayEquals(cloudPhrase, File(newRimeDir, "custom_phrase.txt").readBytes())
    }

    @Test
    fun empty_or_comment_only_file_never_overwrites_non_empty_remote_or_local() {
        val localEmptyPhrase = "# comment only\n\n".toByteArray()
        val remoteNonEmpty = "# header\n词条\tct\t5\n".toByteArray()

        val d1 = SettingsSync.decide(
            fileName = "custom_phrase.txt",
            localBytes = localEmptyPhrase,
            localMtimeMs = 999999L,
            remoteBytes = remoteNonEmpty,
            remoteEffectiveMtimeMs = 1000L,
            lastSync = SettingsSync.LocalSyncRecord(SettingsSync.sha256Hex(remoteNonEmpty), 1000L, 1000L)
        )
        assertEquals(SettingsSync.Decision.DOWNLOAD, d1)

        val d2 = SettingsSync.decide(
            fileName = "custom_phrase.txt",
            localBytes = remoteNonEmpty,
            localMtimeMs = 1000L,
            remoteBytes = ByteArray(0),
            remoteEffectiveMtimeMs = 999999L,
            lastSync = SettingsSync.LocalSyncRecord(SettingsSync.sha256Hex(remoteNonEmpty), 1000L, 1000L)
        )
        assertEquals(SettingsSync.Decision.UPLOAD, d2)

        assertTrue(SettingsSync.isEffectivelyEmpty(WordLearner.BLOCK_FILE, WordLearner.BLOCK_HEADER.toByteArray()))
        assertFalse(SettingsSync.isEffectivelyEmpty(WordLearner.BLOCK_FILE, "${WordLearner.BLOCK_HEADER}ifboard\n".toByteArray()))
    }

    @Test
    fun three_way_sync_handles_single_side_edit_even_when_fuse_mtime_drifts() {
        val base = "# header\n基础\tjc\t1\n".toByteArray()
        val editedRemote = "# header\n基础\tjc\t1\n新增\txz\t2\n".toByteArray()
        val editedLocal = "# header\n基础\tjc\t1\n本地\tbd\t3\n".toByteArray()
        val baseRec = SettingsSync.LocalSyncRecord(SettingsSync.sha256Hex(base), 5000L, 1000L)

        // 本地未改内容，但因为 FUSE setLastModified 失败本地 mtime=9000 > 云端 2000：仍应拉取云端
        val pull = SettingsSync.decide("custom_phrase.txt", base, 9000L, editedRemote, 2000L, baseRec)
        assertEquals(SettingsSync.Decision.DOWNLOAD_WITH_BACKUP, pull)

        // 仅本地改内容，云端未改（即使云端时间较新）：仍应上传本地
        val push = SettingsSync.decide("custom_phrase.txt", editedLocal, 1500L, base, 9000L, baseRec)
        assertEquals(SettingsSync.Decision.UPLOAD, push)
    }

    @Test
    fun bidirectional_conflict_uses_newer_mtime_and_rotates_backups_to_five() {
        val rimeDir = tmp.newFolder("rime_conflict")
        val stateFile = File(tmp.root, "state_conflict.json")
        val store = InMemoryRemoteStore()

        val base = "# header\nbase\tba\t1\n".toByteArray()
        val remoteNewer = "# header\nremote\tre\t2\n".toByteArray()
        val localOlder = "# header\nlocal\tlo\t3\n".toByteArray()

        SettingsSync.saveState(
            stateFile,
            mapOf("shared/custom_phrase.txt" to SettingsSync.LocalSyncRecord(SettingsSync.sha256Hex(base), 1000L, 1000L))
        )

        val localFile = File(rimeDir, "custom_phrase.txt").apply {
            writeBytes(localOlder)
            setLastModified(2000L)
        }
        store.put("Ifboard/_settings/shared/custom_phrase.txt", remoteNewer)
        store.put(
            "Ifboard/_settings/shared/meta.json",
            SettingsSync.serializeMeta(
                mapOf("custom_phrase.txt" to SettingsSync.MetaEntry(SettingsSync.sha256Hex(remoteNewer), 5000L, remoteNewer.size, "pc"))
            ).toByteArray()
        )

        val out1 = SettingsSync.syncAll(rimeDir, stateFile, store, "Ifboard", "Android-1", nowMs = 6000L)
        assertEquals(0, out1.uploaded)
        assertEquals(1, out1.downloaded)
        assertEquals(1, out1.backedUp)
        assertArrayEquals(remoteNewer, localFile.readBytes())

        // 验证本地更新更晚时上传并备份被覆盖的云端旧版
        val localEvenNewer = "# header\nlocal2\tlo\t4\n".toByteArray()
        val remoteOlder = "# header\nremote2\tre\t5\n".toByteArray()
        localFile.writeBytes(localEvenNewer)
        localFile.setLastModified(9000L)
        store.put("Ifboard/_settings/shared/custom_phrase.txt", remoteOlder)
        store.put(
            "Ifboard/_settings/shared/meta.json",
            SettingsSync.serializeMeta(
                mapOf("custom_phrase.txt" to SettingsSync.MetaEntry(SettingsSync.sha256Hex(remoteOlder), 7000L, remoteOlder.size, "pc"))
            ).toByteArray()
        )

        val out2 = SettingsSync.syncAll(rimeDir, stateFile, store, "Ifboard", "Android-1", nowMs = 9500L)
        assertEquals(1, out2.uploaded)
        assertEquals(0, out2.downloaded)
        assertEquals(1, out2.backedUp)
        assertArrayEquals(localEvenNewer, store.getWithMeta("Ifboard/_settings/shared/custom_phrase.txt")!!.bytes)

        // 连续备份 8 次，只保留最近 5 份
        for (i in 1..6) {
            SettingsSync.backupBytes(rimeDir, "custom_phrase.txt", "b$i".toByteArray(), "local", nowMs = 10000L + i * 100L)
        }
        val baks = File(rimeDir, SettingsSync.BACKUP_DIR).listFiles { f -> f.name.startsWith("custom_phrase.txt.") }!!
        assertEquals(5, baks.size)
    }

    @Test
    fun meta_sha_mismatch_falls_back_to_http_last_modified() {
        val bytes = "patch:\n  menu/page_size: 9\n".toByteArray()
        val staleMeta = SettingsSync.MetaEntry("0000", 999999L, bytes.size, "other")
        val resolved = SettingsSync.resolveRemoteEffectiveMtimeMs(SettingsSync.sha256Hex(bytes), 4321L, staleMeta)
        assertEquals(4321L, resolved)
    }

    @Test
    fun real_http_webdav_sync_and_error_handling() {
        val storage = ConcurrentHashMap<String, Pair<ByteArray, String>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var force503 = false
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            if (force503) {
                ex.sendResponseHeaders(503, -1)
                ex.close()
                return@createContext
            }
            when (ex.requestMethod) {
                "MKCOL" -> {
                    ex.sendResponseHeaders(201, -1)
                }
                "PUT" -> {
                    val body = ex.requestBody.readBytes()
                    storage[path] = body to "Sat, 29 Nov 2026 01:00:00 GMT"
                    ex.sendResponseHeaders(201, -1)
                }
                "GET" -> {
                    val entry = storage[path]
                    if (entry == null) {
                        ex.sendResponseHeaders(404, -1)
                    } else {
                        ex.responseHeaders.add("Last-Modified", entry.second)
                        ex.sendResponseHeaders(200, entry.first.size.toLong())
                        ex.responseBody.write(entry.first)
                    }
                }
                else -> ex.sendResponseHeaders(405, -1)
            }
            ex.close()
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}/dav"
            val dav = IfboardSync.Dav(baseUrl, "u", "p")
            val rimeDir = tmp.newFolder("rime_http")
            val stateFile = File(tmp.root, "state_http.json")
            val customDefault = "patch:\n  menu/page_size: 7\n"
            File(rimeDir, "default.custom.yaml").writeText(customDefault)
            File(rimeDir, "custom_phrase.txt").writeText("# header\n测试\tcs\t1\n")

            val out = SettingsSync.syncAll(rimeDir, stateFile, dav, "Ifboard", "Android-http", nowMs = 1795914000000L)
            assertEquals(2, out.uploaded)
            assertEquals(0, out.downloaded)
            assertNotNull(storage["/dav/Ifboard/_settings/android/default.custom.yaml"])
            assertNotNull(storage["/dav/Ifboard/_settings/android/meta.json"])

            // 验证 404 返回 null
            assertNull(dav.getWithMeta("Ifboard/_settings/android/missing.yaml"))

            // 验证 503 必须抛异常而不是当成云端不存在
            force503 = true
            var threw = false
            try {
                dav.getWithMeta("Ifboard/_settings/android/default.custom.yaml")
            } catch (e: IllegalStateException) {
                threw = true
            }
            assertTrue("HTTP 503 必须抛出异常，绝不能当成文件不存在", threw)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun switching_self_hosted_servers_merges_completions_on_first_sync() {
        val key = "a".repeat(64)
        val a = ClipSync.CloudAccess("https://a.example.org/ifboard/$key", "room", byteArrayOf(), "token", "dev")
        val b = a.copy(baseUrl = "https://b.example.org/ifboard/$key")
        val stateA = File(tmp.root, IfboardSync.relayState(a))
        val stateB = File(tmp.root, IfboardSync.relayState(b))
        assertFalse(stateA.name.contains(key))
        assertFalse(stateA.name == IfboardSync.relayState(a.copy(room = "other")))
        assertEquals("ifboard_settings_sync_cf.json", IfboardSync.relayState(a.copy(baseUrl = "https://a.workers.dev")))

        val dir = tmp.newFolder("rime")
        val file = File(dir, WordLearner.MANUAL_FILE)
        file.writeText("local = 本机\n")
        SettingsSync.syncAll(dir, stateA, InMemoryRemoteStore(), "Ifboard", "dev")
        val previous = stateA.readText()

        val second = InMemoryRemoteStore()
        val path = "Ifboard/_settings/shared/${file.name}"
        second.put(path, "remote = 远端\n".toByteArray())
        SettingsSync.syncAll(dir, stateB, second, "Ifboard", "dev", only = setOf(file.name))

        assertEquals(setOf("local = 本机", "remote = 远端"), file.readLines().toSet())
        assertArrayEquals(file.readBytes(), second.getWithMeta(path)!!.bytes)
        assertEquals(previous, stateA.readText())
    }

    @Test
    fun completions_edited_on_two_devices_are_merged_line_by_line() {
        val store = InMemoryRemoteStore()
        val a = tmp.newFolder("devA"); val b = tmp.newFolder("devB")
        val sa = File(tmp.newFolder("stA"), "s.json"); val sb = File(tmp.newFolder("stB"), "s.json")
        val name = WordLearner.MANUAL_FILE
        val only = setOf(name)
        fun sync(dir: File, st: File, id: String) = SettingsSync.syncAll(dir, st, store, "Ifb", id, only = only)
        File(a, name).writeText("mail = one@x.com\naddr = 上海\n")
        sync(a, sa, "A"); sync(b, sb, "B")
        // A 删掉 addr 并加一条，B 同时加另一条
        File(a, name).writeText("mail = one@x.com\nfromA = aaa\n")
        File(b, name).writeText("mail = one@x.com\naddr = 上海\nfromB = bbb\n")
        sync(a, sa, "A"); sync(b, sb, "B"); sync(a, sa, "A")
        val want = setOf("mail = one@x.com", "fromA = aaa", "fromB = bbb")
        assertEquals(want, File(b, name).readLines().filter { it.isNotBlank() }.toSet())
        assertEquals(want, File(a, name).readLines().filter { it.isNotBlank() }.toSet())
    }

    @Test
    fun imported_dict_sync_and_backup_prefs_are_marked_local_only() {
        assertTrue(SettingsSync.isLocalOnlyPrefKey(ImportedDictSync.PREF_ENABLED))
        assertTrue(SettingsSync.isLocalOnlyPrefKey("ifb_sync_imported_dicts"))
        assertTrue(SettingsSync.isLocalOnlyPrefKey("ifb_backup_imported_dicts"))
        val syncedFiles = SettingsSync.Scope.entries.flatMap { it.files }
        assertFalse(syncedFiles.any { it.contains("ifb_sync_imported_dicts") || it.contains("ifb_backup_imported_dicts") })
    }
}
