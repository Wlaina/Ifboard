/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 手动导入拼音词库云同步纯 JVM 单测（双向增量合并、墓碑防复活、防清空、防重复、防越界与限额）。
 */
package org.fcitx.fcitx5.android.ifboard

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
import java.io.IOException

class ImportedDictSyncTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class MemoryStore : SettingsSync.RemoteStore {
        val dirs = linkedSetOf<String>()
        val files = linkedMapOf<String, SettingsSync.RemoteBlob>()
        var getCount = 0
        var binaryReads = 0
        var putCount = 0
        var beforePut: (String) -> Unit = {}

        override fun mkcol(path: String) {
            dirs += path.trim('/')
        }

        override fun getWithMeta(path: String): SettingsSync.RemoteBlob? {
            getCount++
            if (path.endsWith(".bin")) binaryReads++
            return files[path.trim('/')]
        }

        override fun put(path: String, bytes: ByteArray, contentType: String) {
            val clean = path.trim('/')
            beforePut(clean)
            putCount++
            files[clean] = SettingsSync.RemoteBlob(bytes.copyOf(), System.currentTimeMillis())
        }

        override fun delete(path: String) {
            files.remove(path.trim('/'))
        }

        override fun list(path: String): List<String> {
            val prefix = path.trim('/') + "/"
            return files.keys
                .filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix) }
                .map { if ('/' in it) it.substringBefore('/') + "/" else it }
                .distinct()
        }
    }

    private inner class Device(val id: String) {
        val dictDir: File = tmp.newFolder("dicts_$id")
        val stateFile: File = File(tmp.root, "state_${id}_imported_dicts.json")
        val backupDir: File = File(tmp.root, "backup_$id")
        val metaStore: UserDictCatalog.MetaStore
            get() = UserDictCatalog.MetaStore(File(dictDir, UserDictCatalog.META_FILE))

        fun writeDict(
            name: String,
            content: ByteArray,
            enabled: Boolean = true,
            codes: String? = null,
            category: String? = null,
            mtimeMs: Long = 10_000L
        ) {
            File(dictDir, "$name.dict").delete()
            File(dictDir, "$name.dict.disable").delete()
            val target = File(dictDir, if (enabled) "$name.dict" else "$name.dict.disable")
            target.writeBytes(content)
            target.setLastModified(mtimeMs)
            val codesFile = File(dictDir, "$name.${UserDicts.CODES_EXT}")
            if (codes != null) {
                codesFile.writeText(codes, Charsets.UTF_8)
                codesFile.setLastModified(mtimeMs)
            } else {
                codesFile.delete()
            }
            if (category != null) {
                metaStore.setCustomCategory(name, category)
                File(dictDir, UserDictCatalog.META_FILE).setLastModified(mtimeMs)
            }
        }

        fun deleteDict(name: String) {
            File(dictDir, "$name.dict").delete()
            File(dictDir, "$name.dict.disable").delete()
            File(dictDir, "$name.${UserDicts.CODES_EXT}").delete()
            metaStore.remove(name)
        }

        fun sync(
            store: SettingsSync.RemoteStore,
            nowMs: Long = 20_000L,
            limits: ImportedDictSync.Limits = ImportedDictSync.Limits()
        ): ImportedDictSync.SyncResult = ImportedDictSync.sync(
            dictDir = dictDir,
            stateFile = stateFile,
            backupDir = backupDir,
            store = store,
            baseDir = "Ifboard",
            deviceId = id,
            nowMs = nowMs,
            limits = limits
        )
    }

    @Test
    fun preference_defaults_and_local_only_keys_are_isolated() {
        assertEquals("ifb_sync_imported_dicts", ImportedDictSync.PREF_ENABLED)
        assertFalse(ImportedDictSync.DEFAULT_ENABLED)
        assertTrue(SettingsSync.isLocalOnlyPrefKey("ifb_sync_imported_dicts"))
        assertTrue(SettingsSync.isLocalOnlyPrefKey("ifb_backup_imported_dicts"))
        assertTrue(SettingsSync.isLocalOnlyPrefKey(ImportedDictSync.PREF_LAST_SYNC))
        assertTrue(SettingsSync.isLocalOnlyPrefKey(ImportedDictSync.PREF_LAST_VIA))
        assertFalse(SettingsSync.isLocalOnlyPrefKey("custom_phrase.txt"))
    }

    @Test
    fun missingDirectoryDoesNotPropagateDeletion() {
        val store = MemoryStore()
        val a = Device("A")
        val b = Device("B")
        a.writeDict("测试", byteArrayOf(1, 2, 3))
        a.sync(store)
        assertTrue(a.dictDir.deleteRecursively())
        assertEquals(1, a.sync(store).downloaded)
        assertEquals(1, b.sync(store).downloaded)
    }

    @Test
    fun concurrentUpdateRequiresRetryAndKeepsBothDictionaries() {
        val store = MemoryStore()
        val a = Device("A")
        val b = Device("B")
        a.writeDict("词库甲", byteArrayOf(1))
        b.writeDict("词库乙", byteArrayOf(2))
        store.beforePut = { path ->
            if (path.endsWith(".bin")) {
                store.beforePut = {}
                b.sync(store)
            }
        }
        assertTrue(runCatching { a.sync(store) }.exceptionOrNull()?.message?.contains("其他设备") == true)
        assertEquals(1, a.sync(store).downloaded)
        assertEquals(1, b.sync(store).downloaded)
    }

    @Test
    fun sync_transfers_dict_codes_category_and_enabled_state_in_isolated_namespace() {
        val store = MemoryStore()
        val devA = Device("A")
        val devB = Device("B")

        val dictBytes = "LIBIME_DICT_MEDICAL_V1".toByteArray()
        val codesText = "amxl\t1\t0.0\t阿莫西林\n"
        devA.writeDict(
            name = "药品词库",
            content = dictBytes,
            enabled = false,
            codes = codesText,
            category = "专业术语",
            mtimeMs = 10_000L
        )

        val resA = devA.sync(store, nowMs = 15_000L)
        assertEquals(1, resA.uploaded)
        assertEquals(0, resA.downloaded)
        assertFalse(resA.changedLocal)
        assertFalse(resA.needsEngineReload)

        // 验证独立命名空间，不污染 _settings 或设备根目录
        assertTrue(store.files.keys.all { it.startsWith("Ifboard/_imported_dicts/") })
        assertTrue(store.files.containsKey("Ifboard/_imported_dicts/manifest.json"))

        // 设备 B 拉取完整内容、分类、自定义编码和停用状态
        val resB = devB.sync(store, nowMs = 16_000L)
        assertEquals(0, resB.uploaded)
        assertEquals(1, resB.downloaded)
        assertTrue(resB.changedLocal)
        assertTrue(resB.needsEngineReload)

        assertFalse(File(devB.dictDir, "药品词库.dict").exists())
        val pulledDict = File(devB.dictDir, "药品词库.dict.disable")
        assertTrue(pulledDict.isFile)
        assertArrayEquals(dictBytes, pulledDict.readBytes())
        assertEquals(codesText, File(devB.dictDir, "药品词库.codes").readText(Charsets.UTF_8))
        assertEquals("专业术语", devB.metaStore.get("药品词库")?.customCategory)

        // 再次同步幂等：零下载、零上传、不触发重载
        val getsBefore = store.getCount
        val putsBefore = store.putCount
        val resB2 = devB.sync(store, nowMs = 17_000L)
        assertEquals(0, resB2.uploaded)
        assertEquals(0, resB2.downloaded)
        assertFalse(resB2.changedLocal)
        assertFalse(resB2.needsEngineReload)
        assertEquals(getsBefore + 1, store.getCount) // 仅读取 manifest.json
        assertEquals(putsBefore, store.putCount)
    }

    @Test
    fun bidirectional_non_destructive_merge_combines_distinct_dicts_and_field_edits() {
        val store = MemoryStore()
        val devA = Device("A")
        val devB = Device("B")

        devA.writeDict("基础库", "BASE_DICT".toByteArray(), enabled = true, category = null, mtimeMs = 10_000L)
        devA.writeDict("设备A独有", "ONLY_A".toByteArray(), enabled = true, mtimeMs = 10_000L)
        devB.writeDict("设备B独有", "ONLY_B".toByteArray(), enabled = true, mtimeMs = 10_000L)

        devA.sync(store, nowMs = 11_000L)
        devB.sync(store, nowMs = 12_000L)
        devA.sync(store, nowMs = 13_000L)

        // 两台设备都非破坏性保留全部 3 个词库
        for (d in listOf(devA, devB)) {
            assertTrue(File(d.dictDir, "基础库.dict").isFile)
            assertTrue(File(d.dictDir, "设备A独有.dict").isFile)
            assertTrue(File(d.dictDir, "设备B独有.dict").isFile)
        }

        // 字段级三方合并：A 把「基础库」停用，同时 B 把「基础库」分类改为「工作学习」
        val fA = File(devA.dictDir, "基础库.dict")
        assertTrue(fA.renameTo(File(devA.dictDir, "基础库.dict.disable")))
        devB.metaStore.setCustomCategory("基础库", "工作学习")

        val binaryReadsBefore = store.binaryReads
        devA.sync(store, nowMs = 20_000L)
        val resB = devB.sync(store, nowMs = 21_000L)
        val resA2 = devA.sync(store, nowMs = 22_000L)

        // 两边都同时拥有「停用 + 工作学习」，且纯元数据合并不重复下载二进制 blob
        assertTrue(File(devA.dictDir, "基础库.dict.disable").isFile)
        assertFalse(File(devA.dictDir, "基础库.dict").exists())
        assertEquals("工作学习", devA.metaStore.get("基础库")?.customCategory)

        assertTrue(File(devB.dictDir, "基础库.dict.disable").isFile)
        assertFalse(File(devB.dictDir, "基础库.dict").exists())
        assertEquals("工作学习", devB.metaStore.get("基础库")?.customCategory)

        // B 改变了启停需要重载引擎；A 只变了分类不需要重载引擎
        assertTrue(resB.needsEngineReload)
        assertTrue(resA2.changedLocal)
        assertFalse(resA2.needsEngineReload)
        // 提交前需要复查清单，但只改分类和启用状态不应重新下载词库。
        assertEquals(binaryReadsBefore, store.binaryReads)
    }

    @Test
    fun delete_creates_tombstone_prevents_resurrection_and_allows_explicit_reimport() {
        val store = MemoryStore()
        val devA = Device("A")
        val devB = Device("B")
        val devC = Device("C")

        val payload = "DICT_TO_DELETE".toByteArray()
        devA.writeDict("临时词库", payload, enabled = true, codes = "ls\t1\t0.0\t临时\n", category = "测试", mtimeMs = 10_000L)
        devA.sync(store, nowMs = 11_000L)
        devB.sync(store, nowMs = 12_000L)
        assertTrue(File(devB.dictDir, "临时词库.dict").isFile)

        // A 删除该词库并同步 -> 写入墓碑
        devA.deleteDict("临时词库")
        val resDelA = devA.sync(store, nowMs = 20_000L)
        assertEquals(1, resDelA.deleted)

        // 备份路径被普通文件占用时，不能删除或推进同步状态。
        devB.backupDir.writeText("blocked")
        val failed = devB.sync(store, nowMs = 20_500L)
        assertEquals(0, failed.deleted)
        assertEquals(0, failed.backedUp)
        assertTrue(File(devB.dictDir, "临时词库.dict").readBytes().contentEquals(payload))
        assertTrue(File(devB.dictDir, "临时词库.codes").isFile)
        assertTrue(devB.backupDir.delete())
        // B 同步 -> 跟随墓碑删除本机文件与元数据，不复活
        val resDelB = devB.sync(store, nowMs = 21_000L)
        assertEquals(1, resDelB.backedUp)
        assertTrue(devB.backupDir.listFiles()!!.single { it.name.endsWith(".dict.bak") }.readBytes().contentEquals(payload))
        assertTrue(devB.backupDir.listFiles()!!.any { it.name.endsWith(".codes.bak") })
        assertEquals(1, resDelB.deleted)
        assertTrue(resDelB.needsEngineReload)
        assertFalse(File(devB.dictDir, "临时词库.dict").exists())
        assertFalse(File(devB.dictDir, "临时词库.codes").exists())
        assertNull(devB.metaStore.get("临时词库"))

        // C 从未同步过，但持有早于删除且同哈希的旧副本 -> 跳过上传防止复活，且不破坏性删 C 本地
        devC.writeDict("临时词库", payload, enabled = true, mtimeMs = 9_000L)
        val resC = devC.sync(store, nowMs = 22_000L)
        assertEquals(0, resC.uploaded)
        assertEquals(1, resC.skipped)
        assertTrue(File(devC.dictDir, "临时词库.dict").isFile)
        assertTrue(resC.warnings.any { it.contains("已跳过上传以防复活") })

        // A 与 B 再同步仍保持已删除，绝不复活
        devA.sync(store, nowMs = 23_000L)
        devB.sync(store, nowMs = 24_000L)
        assertFalse(File(devA.dictDir, "临时词库.dict").exists())
        assertFalse(File(devB.dictDir, "临时词库.dict").exists())

        // A 后来主动重新导入同名词库 -> 允许重生并同步到 B
        val newPayload = "DICT_REIMPORTED_V2".toByteArray()
        devA.writeDict("临时词库", newPayload, enabled = true, mtimeMs = 30_000L)
        val resReA = devA.sync(store, nowMs = 31_000L)
        assertEquals(1, resReA.uploaded)
        val resReB = devB.sync(store, nowMs = 32_000L)
        assertEquals(1, resReB.downloaded)
        assertArrayEquals(newPayload, File(devB.dictDir, "临时词库.dict").readBytes())
    }

    @Test
    fun prevents_emptying_same_name_dict_and_backs_up_on_conflict() {
        val store = MemoryStore()
        val devA = Device("A")
        val devB = Device("B")

        val validV1 = "VALID_CONTENT_V1".toByteArray()
        devA.writeDict("同名词库", validV1, mtimeMs = 10_000L)
        devA.sync(store, nowMs = 11_000L)

        // B 存在 0 字节空文件：绝不上传覆盖云端，反而从云端恢复有效内容
        devB.writeDict("同名词库", ByteArray(0), mtimeMs = 99_000L)
        val resRecover = devB.sync(store, nowMs = 12_000L)
        assertEquals(0, resRecover.uploaded)
        assertEquals(1, resRecover.downloaded)
        assertArrayEquals(validV1, File(devB.dictDir, "同名词库.dict").readBytes())
        assertTrue(resRecover.warnings.any { it.contains("为空文件") })

        // 破坏远端 blob 使其哈希不匹配：绝不清空或覆盖本机有效词库
        val manifest = ImportedDictSync.parseManifest(
            store.files["Ifboard/_imported_dicts/manifest.json"]!!.bytes,
            ImportedDictSync.MAX_MANIFEST_BYTES
        )
        val entry = manifest.dicts["同名词库"]!!
        val badBytes = "CORRUPTED_BYTES".toByteArray()
        val fakeSha = SettingsSync.sha256Hex("DIFFERENT_EXPECTED".toByteArray())
        val brokenManifest = manifest.copy(
            dicts = mapOf(
                "同名词库" to entry.copy(
                    revision = entry.revision + 1,
                    dictSha256 = fakeSha,
                    dictSize = badBytes.size.toLong(),
                    dictBlob = "$fakeSha.bin",
                    contentUpdatedAtMs = 50_000L,
                    updatedAtMs = 50_000L
                )
            )
        )
        store.put("Ifboard/_imported_dicts/blobs/$fakeSha.bin", badBytes)
        store.put("Ifboard/_imported_dicts/manifest.json", ImportedDictSync.serializeManifest(brokenManifest))

        val resBroken = devB.sync(store, nowMs = 51_000L)
        assertEquals(0, resBroken.downloaded)
        assertEquals(1, resBroken.skipped)
        assertArrayEquals(validV1, File(devB.dictDir, "同名词库.dict").readBytes())
        assertTrue(resBroken.warnings.any { it.contains("完整性校验失败") })

        // 双端真实冲突：A 上传更新版 V2，同时 B 改成本地旧版 V1_B；B 拉取覆盖前应把旧版备份到独立 backupDir
        val validV2 = "VALID_CONTENT_V2_NEWER".toByteArray()
        devA.writeDict("同名词库", validV2, mtimeMs = 80_000L)
        // 先恢复正常云端状态再上传 A 的新版
        store.put("Ifboard/_imported_dicts/manifest.json", ImportedDictSync.serializeManifest(manifest))
        devA.sync(store, nowMs = 81_000L)

        val localConflict = "LOCAL_CONFLICT_OLDER".toByteArray()
        devB.writeDict("同名词库", localConflict, mtimeMs = 70_000L)
        val resConflict = devB.sync(store, nowMs = 82_000L)
        assertEquals(1, resConflict.downloaded)
        assertEquals(1, resConflict.backedUp)
        assertArrayEquals(validV2, File(devB.dictDir, "同名词库.dict").readBytes())
        // 备份必须落在独立 backupDir，绝不留在 dictDir 内
        val bakFiles = devB.backupDir.listFiles { f -> f.name.endsWith(".dict.bak") }.orEmpty()
        assertEquals(1, bakFiles.size)
        assertArrayEquals(localConflict, bakFiles[0].readBytes())
        assertEquals(1, devB.dictDir.listFiles { f -> f.name.startsWith("同名词库.dict") }!!.size)
    }

    @Test
    fun prevents_duplicate_toggle_files_and_case_collision() {
        val store = MemoryStore()
        val devA = Device("A")
        val devB = Device("B")

        // A 磁盘上意外同时存在启用和停用两份同名词库
        File(devA.dictDir, "双份测试.dict").writeBytes("ENABLED_COPY".toByteArray())
        File(devA.dictDir, "双份测试.dict.disable").writeBytes("DISABLED_COPY".toByteArray())

        val resA = devA.sync(store, nowMs = 10_000L)
        assertEquals(1, resA.uploaded)
        assertTrue(File(devA.dictDir, "双份测试.dict").isFile)
        assertFalse(File(devA.dictDir, "双份测试.dict.disable").exists())

        // 大小写碰撞保护：B 本机有 MyDict，云端来 mydict 时跳过避免覆盖
        val store2 = MemoryStore()
        val dev1 = Device("Case1")
        val dev2 = Device("Case2")
        dev1.writeDict("mydict", "LOWER_CASE".toByteArray(), mtimeMs = 10_000L)
        dev2.writeDict("MyDict", "MIXED_CASE".toByteArray(), mtimeMs = 10_000L)
        dev1.sync(store2, nowMs = 11_000L)
        val resCase = dev2.sync(store2, nowMs = 12_000L)
        assertEquals(1, resCase.skipped)
        assertTrue(resCase.warnings.any { it.contains("仅大小写不同") })
        assertArrayEquals("MIXED_CASE".toByteArray(), File(dev2.dictDir, "MyDict.dict").readBytes())
    }

    @Test
    fun blocks_path_traversal_and_malicious_manifest_entries() {
        assertFalse(ImportedDictSync.isValidDictName("../escape"))
        assertFalse(ImportedDictSync.isValidDictName("sub/name"))
        assertFalse(ImportedDictSync.isValidDictName("sub\\name"))
        assertFalse(ImportedDictSync.isValidDictName(".hidden"))
        assertFalse(ImportedDictSync.isValidDictName("ifb_dict_meta"))
        assertFalse(ImportedDictSync.isValidDictName("a".repeat(81)))
        assertTrue(ImportedDictSync.isValidDictName("药品词库 (常用)"))

        val store = MemoryStore()
        val dev = Device("Safe")
        val payload = "EVIL_DATA".toByteArray()
        val sha = SettingsSync.sha256Hex(payload)

        val evilManifest = ImportedDictSync.RemoteManifest(
            version = 1,
            updatedAtMs = 10_000L,
            dicts = mapOf(
                "../escape" to ImportedDictSync.RemoteDictEntry(
                    name = "../escape",
                    dictSha256 = sha,
                    dictSize = payload.size.toLong(),
                    dictBlob = "$sha.bin"
                ),
                "bad_blob" to ImportedDictSync.RemoteDictEntry(
                    name = "bad_blob",
                    dictSha256 = sha,
                    dictSize = payload.size.toLong(),
                    dictBlob = "../../outside.bin"
                )
            )
        )
        store.put("Ifboard/_imported_dicts/blobs/$sha.bin", payload)
        store.put("Ifboard/_imported_dicts/manifest.json", ImportedDictSync.serializeManifest(evilManifest))

        val res = dev.sync(store, nowMs = 12_000L)
        assertEquals(0, res.downloaded)
        assertFalse(res.changedLocal)
        assertFalse(File(dev.dictDir.parentFile, "escape.dict").exists())
        assertTrue(res.warnings.any { it.contains("非法名称") })
        assertTrue(res.warnings.any { it.contains("损坏词库") })
    }

    @Test
    fun enforces_explicit_limits_and_prevents_unbounded_downloads() {
        val store = MemoryStore()
        val devA = Device("LimA")
        val devB = Device("LimB")

        // A 放 4 个词库：1 个超大（200 B > 100 B），3 个合法（各 40 B）
        devA.writeDict("超大库", ByteArray(200) { 1 }, mtimeMs = 10_000L)
        devA.writeDict("词库1", ByteArray(40) { 2 }, mtimeMs = 10_000L)
        devA.writeDict("词库2", ByteArray(40) { 3 }, mtimeMs = 10_000L)
        devA.writeDict("词库3", ByteArray(40) { 4 }, mtimeMs = 10_000L)

        val smallLimits = ImportedDictSync.Limits(
            maxDictFileBytes = 100L,
            maxCodesFileBytes = 100L,
            maxDictCount = 10,
            maxTotalDownloadBytes = 90L,
            maxTotalUploadBytes = 500L,
            maxDownloadOpsPerSync = 2
        )

        val resA = devA.sync(store, nowMs = 11_000L, limits = smallLimits)
        assertEquals(3, resA.uploaded)
        assertEquals(1, resA.skipped)
        assertTrue(resA.warnings.any { it.contains("超过单文件上限") })

        // B 同步受 maxTotalDownloadBytes=90L & maxDownloadOpsPerSync=2 限制：最多下 2 个，第 3 个跳过并给提示
        val resB1 = devB.sync(store, nowMs = 12_000L, limits = smallLimits)
        assertEquals(2, resB1.downloaded)
        assertEquals(1, resB1.skipped)
        assertTrue(resB1.warnings.any { it.contains("已达上限") })

        // 下一次同步增量拉取剩余第 3 个，且不重复下载前 2 个
        val getsBefore = store.getCount
        val resB2 = devB.sync(store, nowMs = 13_000L, limits = smallLimits)
        assertEquals(1, resB2.downloaded)
        assertEquals(0, resB2.skipped)
        assertEquals(getsBefore + 2, store.getCount) // 1 次 manifest + 1 次第 3 个 blob

        // 损坏的远端 manifest 必须抛出明确中文错误，且不改动本机文件
        store.put("Ifboard/_imported_dicts/manifest.json", "{broken-json".toByteArray())
        val err = runCatching { devB.sync(store, nowMs = 14_000L) }.exceptionOrNull()
        assertNotNull(err)
        assertTrue(err!!.message!!.contains("清单格式异常"))
    }

    @Test
    fun failed_manifest_upload_does_not_advance_local_state_or_revert_local_edit() {
        val store = MemoryStore()
        val devA = Device("NetA")

        devA.writeDict("网络恢复测试", "VERSION_1".toByteArray(), mtimeMs = 10_000L)
        devA.sync(store, nowMs = 11_000L)

        // 本机升级到 V2，但写 manifest.json 时模拟断网
        val v2 = "VERSION_2_LOCAL_EDIT".toByteArray()
        devA.writeDict("网络恢复测试", v2, mtimeMs = 20_000L)
        store.beforePut = { path ->
            if (path.endsWith("/manifest.json")) throw IOException("simulated offline")
        }
        val failed = runCatching { devA.sync(store, nowMs = 21_000L) }
        assertTrue(failed.isFailure)

        // 网络恢复后重新同步：V2 应成功上传，绝不能被旧远端 V1 倒灌覆盖
        store.beforePut = {}
        val recovered = devA.sync(store, nowMs = 22_000L)
        assertEquals(1, recovered.uploaded)
        assertEquals(0, recovered.downloaded)
        assertArrayEquals(v2, File(devA.dictDir, "网络恢复测试.dict").readBytes())
    }
}
