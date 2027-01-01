/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.data

import org.fcitx.fcitx5.android.ifboard.UserDictCatalog
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsCategory
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsSearchCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ImportedDictBackupTest {
    @Test
    fun skipRimeSnapshotsWithoutDroppingLearnedWords() {
        for (include in listOf(false, true)) {
            val dir = "data/rime/sync/Android-test/"
            assertTrue(ImportedDictBackup.shouldSkipExternalForImportedDicts(dir + "ifb_user.dict.yaml", include))
            assertTrue(ImportedDictBackup.shouldSkipExternalForImportedDicts(dir + "ifb_codes.txt", include))
            assertFalse(ImportedDictBackup.shouldSkipExternalForImportedDicts(dir + "pinyin.userdb.txt", include))
        }
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private fun putFile(root: File, rel: String, content: String = "data"): File =
        File(root, rel).apply {
            parentFile?.mkdirs()
            writeText(content)
        }

    private fun buildZipFile(entries: Map<String, ByteArray?>): File {
        val file = tmp.newFile("test-${System.nanoTime()}.zip")
        ZipOutputStream(file.outputStream().buffered()).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                if (bytes != null) z.write(bytes)
                z.closeEntry()
            }
        }
        return file
    }

    private fun buildZipBytes(entries: Map<String, ByteArray?>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                if (bytes != null) z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** 模拟 UserDataManager 导出 external/ 目录到 ZIP，验证本地与云备份都遵守词库过滤策略 */
    private fun exportExternalToZip(srcExternal: File, includeImportedDicts: Boolean, cloud: Boolean): File {
        val out = tmp.newFile("export-${includeImportedDicts}-${cloud}-${System.nanoTime()}.zip")
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            z.putNextEntry(ZipEntry("external/"))
            z.closeEntry()
            val skip: (String) -> Boolean = { rel ->
                ImportedDictBackup.shouldSkipExternalForImportedDicts(rel, includeImportedDicts) ||
                    rel == "data/rime/build" ||
                    (cloud && rel == "data/rime/sync")
            }
            srcExternal.walkTopDown()
                .onEnter { !skip(it.relativeTo(srcExternal).invariantSeparatorsPath) }
                .forEach { f ->
                    val rel = f.relativeTo(srcExternal).invariantSeparatorsPath
                    if (rel.isEmpty() || skip(rel)) return@forEach
                    if (f.isDirectory) {
                        z.putNextEntry(ZipEntry("external/$rel/"))
                        z.closeEntry()
                    } else if (f.isFile) {
                        z.putNextEntry(ZipEntry("external/$rel").apply { time = f.lastModified() })
                        f.inputStream().use { it.copyTo(z) }
                        z.closeEntry()
                    }
                }
            val meta = """{"packageName":"org.fcitx.fcitx5.android","versionCode":1,"versionName":"1.0","exportTime":1234,"includesImportedDicts":$includeImportedDicts}"""
            z.putNextEntry(ZipEntry("metadata.json"))
            z.write(meta.toByteArray())
            z.closeEntry()
        }
        return out
    }

    /** 模拟 UserDataManager 恢复 external/ 的核心流程 */
    private fun simulateRestoreExternal(
        zipFile: File,
        includesImportedDicts: Boolean?,
        targetExternal: File
    ): ImportedDictBackup.RestoreMode {
        val workDir = tmp.newFolder("extract-${System.nanoTime()}")
        zipFile.inputStream().use { ImportedDictBackup.extractZipSafely(it, workDir) }
        val extractedExternal = File(workDir, "external")
        val mode = ImportedDictBackup.resolveRestoreMode(includesImportedDicts, extractedExternal)
        if (mode == ImportedDictBackup.RestoreMode.PRESERVE_LOCAL) {
            ImportedDictBackup.stripImportedDicts(extractedExternal)
        } else {
            ImportedDictBackup.stripImportedDictTemps(extractedExternal)
            ImportedDictBackup.clearImportedDicts(targetExternal)
        }
        if (extractedExternal.isDirectory) {
            extractedExternal.copyRecursively(targetExternal, overwrite = true)
        }
        return mode
    }

    @Test
    fun defaults_and_pref_keys_match_contract() {
        assertEquals("ifb_backup_imported_dicts", ImportedDictBackup.PREF_BACKUP_IMPORTED_DICTS)
        assertEquals("ifb_sync_imported_dicts", ImportedDictBackup.PREF_SYNC_IMPORTED_DICTS)
        assertFalse(ImportedDictBackup.DEFAULT_BACKUP_IMPORTED_DICTS)
        assertTrue(ImportedDictBackup.PREF_BACKUP_IMPORTED_DICTS in ImportedDictBackup.LOCAL_ONLY_PREF_KEYS)
        assertTrue(ImportedDictBackup.PREF_SYNC_IMPORTED_DICTS in ImportedDictBackup.LOCAL_ONLY_PREF_KEYS)
        assertTrue(ImportedDictBackup.PREF_USER_DICTS_SIGNATURE in ImportedDictBackup.LOCAL_ONLY_PREF_KEYS)
    }

    @Test
    fun disabled_export_skips_sources_categories_and_derived_packs_for_both_local_and_cloud() {
        val ext = tmp.newFolder("ext-disabled")
        putFile(ext, "data/pinyin/dictionaries/medical.dict", "bin-dict")
        putFile(ext, "data/pinyin/dictionaries/off.dict.disable", "disabled-dict")
        putFile(ext, "data/pinyin/dictionaries/medical.codes", "code-lines")
        putFile(ext, "data/pinyin/dictionaries/${UserDictCatalog.META_FILE}", """{"version":1,"dicts":{"medical":{"customCategory":"医学"}}}""")
        putFile(ext, "data/rime/ifb_user.dict.yaml", "derived-yaml")
        putFile(ext, "data/rime/ifb_user.ifbtmp", "tmp-yaml")
        putFile(ext, "data/rime/ifb_codes.txt", "derived-codes")
        putFile(ext, "data/rime/ifb_codes.txt.ifbtmp", "tmp-codes")
        // 普通非导入词库文件必须照常保留
        putFile(ext, "data/pinyin/user.dict", "fcitx-native-user-dict")
        putFile(ext, "data/rime/custom_phrase.txt", "phrase")
        putFile(ext, "data/rime/rime_ice.custom.yaml", "patch:")
        putFile(ext, "data/rime/sync/dev1/rime_ice.userdb.txt", "sync-snap")

        for (cloud in listOf(false, true)) {
            val zip = exportExternalToZip(ext, includeImportedDicts = false, cloud = cloud)
            ZipFile(zip).use { z ->
                ImportedDictBackup.validateAndroidBackupEntries(z)
                val names = z.entries().asSequence().map { it.name }.toSet()
                assertFalse("cloud=$cloud 不得包含词库目录", names.any { "data/pinyin/dictionaries" in it })
                assertFalse("cloud=$cloud 不得泄漏词库文件", names.any { "medical" in it || "off.dict" in it })
                assertFalse("cloud=$cloud 不得泄漏分类文件", names.any { UserDictCatalog.META_FILE in it })
                assertFalse("cloud=$cloud 不得泄漏派生词库包", names.any { "ifb_user" in it || "ifb_codes" in it })
                assertFalse("cloud=$cloud zipHasImportedDictArtifacts 应为 false", ImportedDictBackup.zipHasImportedDictArtifacts(z))
                assertTrue(names.contains("external/data/pinyin/user.dict"))
                assertTrue(names.contains("external/data/rime/custom_phrase.txt"))
                assertTrue(names.contains("external/data/rime/rime_ice.custom.yaml"))
                assertEquals(!cloud, names.contains("external/data/rime/sync/dev1/rime_ice.userdb.txt"))
            }
        }
    }

    @Test
    fun enabled_export_includes_sources_categories_and_derived_packs_but_skips_temps() {
        val ext = tmp.newFolder("ext-enabled")
        putFile(ext, "data/pinyin/dictionaries/law.dict", "law-bin")
        putFile(ext, "data/pinyin/dictionaries/law.codes", "law-codes")
        putFile(ext, "data/pinyin/dictionaries/${UserDictCatalog.META_FILE}", """{"version":1,"dicts":{"law":{"customCategory":"法律"}}}""")
        putFile(ext, "data/pinyin/dictionaries/${UserDictCatalog.META_FILE}.ifbtmp", "partial")
        putFile(ext, "data/rime/ifb_user.dict.yaml", "derived-yaml")
        putFile(ext, "data/rime/ifb_user.ifbtmp", "partial-yaml")
        putFile(ext, "data/rime/ifb_codes.txt", "derived-codes")
        putFile(ext, "data/rime/ifb_codes.txt.ifbtmp", "partial-codes")

        val zip = exportExternalToZip(ext, includeImportedDicts = true, cloud = false)
        ZipFile(zip).use { z ->
            val names = z.entries().asSequence().map { it.name }.toSet()
            assertTrue(names.contains("external/data/pinyin/dictionaries/law.dict"))
            assertTrue(names.contains("external/data/pinyin/dictionaries/law.codes"))
            assertTrue(names.contains("external/data/pinyin/dictionaries/${UserDictCatalog.META_FILE}"))
            assertTrue(names.contains("external/data/rime/ifb_user.dict.yaml"))
            assertTrue(names.contains("external/data/rime/ifb_codes.txt"))
            assertFalse(names.any { it.endsWith(".ifbtmp") })
            assertTrue(ImportedDictBackup.zipHasImportedDictArtifacts(z))
        }
    }

    @Test
    fun restoring_backup_without_imported_dicts_preserves_existing_local_dicts_even_if_tampered() {
        val localExt = tmp.newFolder("local-keep")
        putFile(localExt, "data/pinyin/dictionaries/mine.dict", "my-dict")
        putFile(localExt, "data/pinyin/dictionaries/mine.codes", "my-codes")
        putFile(localExt, "data/pinyin/dictionaries/${UserDictCatalog.META_FILE}", "my-meta")
        putFile(localExt, "data/rime/ifb_user.dict.yaml", "my-derived")
        putFile(localExt, "data/rime/ifb_codes.txt", "my-derived-codes")
        putFile(localExt, "data/rime/custom_phrase.txt", "old-phrase")

        // 构造一份声称 includesImportedDicts=false、但恶意夹带了词库文件的备份包
        val tamperedZip = buildZipFile(
            mapOf(
                "metadata.json" to """{"packageName":"p","versionCode":1,"versionName":"1","exportTime":1,"includesImportedDicts":false}""".toByteArray(),
                "external/data/rime/custom_phrase.txt" to "new-phrase".toByteArray(),
                "external/data/pinyin/dictionaries/injected.dict" to "bad".toByteArray(),
                "external/data/pinyin/dictionaries/mine.dict" to "overwritten".toByteArray(),
                "external/data/pinyin/dictionaries/${UserDictCatalog.META_FILE}" to "bad-meta".toByteArray(),
                "external/data/rime/ifb_user.dict.yaml" to "bad-derived".toByteArray(),
                "external/data/rime/ifb_codes.txt" to "bad-codes".toByteArray()
            )
        )

        val mode = simulateRestoreExternal(tamperedZip, includesImportedDicts = false, targetExternal = localExt)
        assertEquals(ImportedDictBackup.RestoreMode.PRESERVE_LOCAL, mode)
        assertEquals("new-phrase", File(localExt, "data/rime/custom_phrase.txt").readText())
        assertEquals("my-dict", File(localExt, "data/pinyin/dictionaries/mine.dict").readText())
        assertEquals("my-codes", File(localExt, "data/pinyin/dictionaries/mine.codes").readText())
        assertEquals("my-meta", File(localExt, "data/pinyin/dictionaries/${UserDictCatalog.META_FILE}").readText())
        assertEquals("my-derived", File(localExt, "data/rime/ifb_user.dict.yaml").readText())
        assertEquals("my-derived-codes", File(localExt, "data/rime/ifb_codes.txt").readText())
        assertFalse(File(localExt, "data/pinyin/dictionaries/injected.dict").exists())
    }

    @Test
    fun legacy_backup_compatibility_restores_when_dicts_present_and_preserves_when_absent() {
        // 1. 老备份（无 includesImportedDicts 字段）且包内只有空目录与空元数据 -> 不得丢本机现有词库
        val localExt = tmp.newFolder("local-legacy-empty")
        putFile(localExt, "data/pinyin/dictionaries/keep.dict", "keep-me")
        putFile(localExt, "data/rime/ifb_user.dict.yaml", "keep-yaml")

        val legacyWithoutDicts = buildZipFile(
            mapOf(
                "metadata.json" to """{"packageName":"p","versionCode":1,"versionName":"1","exportTime":1}""".toByteArray(),
                "external/data/pinyin/dictionaries/" to null,
                "external/data/pinyin/dictionaries/${UserDictCatalog.META_FILE}" to """{"version":1,"dicts":{}}""".toByteArray(),
                "external/data/rime/custom_phrase.txt" to "legacy-phrase".toByteArray()
            )
        )
        ZipFile(legacyWithoutDicts).use { assertFalse(ImportedDictBackup.zipHasImportedDictArtifacts(it)) }
        val modeEmpty = simulateRestoreExternal(legacyWithoutDicts, includesImportedDicts = null, targetExternal = localExt)
        assertEquals(ImportedDictBackup.RestoreMode.PRESERVE_LOCAL, modeEmpty)
        assertEquals("keep-me", File(localExt, "data/pinyin/dictionaries/keep.dict").readText())
        assertEquals("keep-yaml", File(localExt, "data/rime/ifb_user.dict.yaml").readText())
        assertEquals("legacy-phrase", File(localExt, "data/rime/custom_phrase.txt").readText())

        // 2. 老备份含有真实词库文件 -> 兼容恢复，替换为老备份词库并清除旧派生包避免残留
        val legacyWithDicts = buildZipFile(
            mapOf(
                "metadata.json" to """{"packageName":"p","versionCode":1,"versionName":"1","exportTime":1}""".toByteArray(),
                "external/data/pinyin/dictionaries/old_dict.dict" to "old-bin".toByteArray(),
                "external/data/pinyin/dictionaries/${UserDictCatalog.META_FILE}" to """{"version":1,"dicts":{"old_dict":{"customCategory":"专业术语"}}}""".toByteArray()
            )
        )
        ZipFile(legacyWithDicts).use { assertTrue(ImportedDictBackup.zipHasImportedDictArtifacts(it)) }
        val modeWith = simulateRestoreExternal(legacyWithDicts, includesImportedDicts = null, targetExternal = localExt)
        assertEquals(ImportedDictBackup.RestoreMode.RESTORE_LEGACY, modeWith)
        assertFalse(File(localExt, "data/pinyin/dictionaries/keep.dict").exists())
        assertFalse(File(localExt, "data/rime/ifb_user.dict.yaml").exists())
        assertEquals("old-bin", File(localExt, "data/pinyin/dictionaries/old_dict.dict").readText())
        assertTrue(File(localExt, "data/pinyin/dictionaries/${UserDictCatalog.META_FILE}").readText().contains("专业术语"))
    }

    @Test
    fun undo_snapshot_fully_restores_both_populated_and_empty_dict_states() {
        // 场景 A：恢复前有词库 A（哪怕备份开关默认关闭，撤销快照也强制包含词库 A）
        val phoneA = tmp.newFolder("phone-a")
        putFile(phoneA, "data/pinyin/dictionaries/dictA.dict", "contentA")
        putFile(phoneA, "data/pinyin/dictionaries/dictA.codes", "codesA")
        putFile(phoneA, "data/pinyin/dictionaries/${UserDictCatalog.META_FILE}", "metaA")
        putFile(phoneA, "data/rime/ifb_user.dict.yaml", "yamlA")
        putFile(phoneA, "data/rime/ifb_codes.txt", "codesOutA")

        val undoSnapA = exportExternalToZip(phoneA, includeImportedDicts = true, cloud = false)

        val incomingB = buildZipFile(
            mapOf(
                "metadata.json" to """{"packageName":"p","versionCode":1,"versionName":"1","exportTime":2,"includesImportedDicts":true}""".toByteArray(),
                "external/data/pinyin/dictionaries/dictB.dict" to "contentB".toByteArray(),
                "external/data/rime/ifb_user.dict.yaml" to "yamlB".toByteArray()
            )
        )
        simulateRestoreExternal(incomingB, includesImportedDicts = true, targetExternal = phoneA)
        assertTrue(File(phoneA, "data/pinyin/dictionaries/dictB.dict").isFile)
        assertFalse(File(phoneA, "data/pinyin/dictionaries/dictA.dict").exists())

        // 撤销恢复 -> 回到词库 A，词库 B 彻底清除
        simulateRestoreExternal(undoSnapA, includesImportedDicts = true, targetExternal = phoneA)
        assertFalse(File(phoneA, "data/pinyin/dictionaries/dictB.dict").exists())
        assertEquals("contentA", File(phoneA, "data/pinyin/dictionaries/dictA.dict").readText())
        assertEquals("codesA", File(phoneA, "data/pinyin/dictionaries/dictA.codes").readText())
        assertEquals("metaA", File(phoneA, "data/pinyin/dictionaries/${UserDictCatalog.META_FILE}").readText())
        assertEquals("yamlA", File(phoneA, "data/rime/ifb_user.dict.yaml").readText())
        assertEquals("codesOutA", File(phoneA, "data/rime/ifb_codes.txt").readText())

        // 场景 B：恢复前原本没有手动导入词库，恢复了词库 B 后撤销 -> 干净回到 0 词库且无派生包残留
        val phoneEmpty = tmp.newFolder("phone-empty")
        putFile(phoneEmpty, "data/rime/custom_phrase.txt", "only-phrase")
        val undoSnapEmpty = exportExternalToZip(phoneEmpty, includeImportedDicts = true, cloud = false)

        simulateRestoreExternal(incomingB, includesImportedDicts = true, targetExternal = phoneEmpty)
        assertTrue(File(phoneEmpty, "data/pinyin/dictionaries/dictB.dict").isFile)
        assertTrue(File(phoneEmpty, "data/rime/ifb_user.dict.yaml").isFile)

        simulateRestoreExternal(undoSnapEmpty, includesImportedDicts = true, targetExternal = phoneEmpty)
        assertFalse(File(phoneEmpty, "data/pinyin/dictionaries/dictB.dict").exists())
        assertFalse(File(phoneEmpty, "data/rime/ifb_user.dict.yaml").exists())
        assertFalse(File(phoneEmpty, "data/rime/ifb_codes.txt").exists())
        assertEquals("only-phrase", File(phoneEmpty, "data/rime/custom_phrase.txt").readText())
    }

    @Test
    fun zip_security_rejects_traversal_prefix_bypass_backslash_unauthorized_paths_and_bombs() {
        // 路径穿越与同名目录前缀绕过检查
        assertFalse(ImportedDictBackup.isSafeZipEntryPath("../evil.txt"))
        assertFalse(ImportedDictBackup.isSafeZipEntryPath("external/../../evil.txt"))
        assertFalse(ImportedDictBackup.isSafeZipEntryPath("/etc/passwd"))
        assertFalse(ImportedDictBackup.isSafeZipEntryPath("external\\data\\a.txt"))
        assertFalse(ImportedDictBackup.isSafeZipEntryPath("external/a\u0000.txt"))
        assertFalse(ImportedDictBackup.isAllowedBackupTopEntry("evil/payload.txt"))
        assertTrue(ImportedDictBackup.isAllowedBackupTopEntry("metadata.json"))
        assertTrue(ImportedDictBackup.isAllowedBackupTopEntry("external/data/rime/custom_phrase.txt"))

        // 电脑备份路径能通过基础路径安全校验（供 inspect 给出友好提示），但不能通过安卓备份白名单
        val pcZip = buildZipFile(
            mapOf(
                "manifest.json" to "{}".toByteArray(),
                "app/settings.json" to "{}".toByteArray()
            )
        )
        ZipFile(pcZip).use { z ->
            ImportedDictBackup.validateZipEntryPaths(z)
            assertThrows(SecurityException::class.java) { ImportedDictBackup.validateAndroidBackupEntries(z) }
        }

        // 同名目录前缀绕过（dest 与 dest_evil）
        val parent = tmp.newFolder("prefix-parent")
        val dest = File(parent, "dest").apply { mkdirs() }
        val evilZipBytes = buildZipBytes(mapOf("../dest_evil/pwn.txt" to "pwn".toByteArray()))
        assertThrows(SecurityException::class.java) {
            ImportedDictBackup.extractZipSafely(ByteArrayInputStream(evilZipBytes), dest)
        }
        assertFalse(File(parent, "dest_evil/pwn.txt").exists())

        // 超出条目数上限
        val manyEntries = (1..10).associate { "external/f$it.txt" to "x".toByteArray() }
        val manyBytes = buildZipBytes(manyEntries)
        assertThrows(SecurityException::class.java) {
            ImportedDictBackup.extractZipSafely(ByteArrayInputStream(manyBytes), tmp.newFolder("lim-e"), maxEntries = 5)
        }

        // 超出总解压字节上限（Zip Bomb 防护）
        val bigBytes = buildZipBytes(mapOf("external/big.bin" to ByteArray(2048)))
        assertThrows(SecurityException::class.java) {
            ImportedDictBackup.extractZipSafely(ByteArrayInputStream(bigBytes), tmp.newFolder("lim-b"), maxTotalBytes = 1024L)
        }

        // 解压时自动跳过 shared_prefs 下的密钥与 .bak 文件
        val skippedZip = buildZipBytes(
            mapOf(
                "shared_prefs/main.xml" to "<map/>".toByteArray(),
                "shared_prefs/main.xml.bak" to "<map/>".toByteArray(),
                "shared_prefs/ifboard_secrets.xml" to "<map/>".toByteArray()
            )
        )
        val outDir = tmp.newFolder("skip-prefs")
        ImportedDictBackup.extractZipSafely(ByteArrayInputStream(skippedZip), outDir)
        assertTrue(File(outDir, "shared_prefs/main.xml").isFile)
        assertFalse(File(outDir, "shared_prefs/main.xml.bak").exists())
        assertFalse(File(outDir, "shared_prefs/ifboard_secrets.xml").exists())

        // 限长读取 metadata / secrets
        val hugeMetaZip = buildZipFile(mapOf("metadata.json" to ByteArray(ImportedDictBackup.MAX_METADATA_BYTES + 1)))
        ZipFile(hugeMetaZip).use { z ->
            val e = z.getEntry("metadata.json")
            assertThrows(SecurityException::class.java) {
                ImportedDictBackup.readZipEntryBounded(z, e, ImportedDictBackup.MAX_METADATA_BYTES)
            }
        }
    }

    @Test
    fun cloud_backup_file_name_validation_blocks_traversal() {
        assertTrue(ImportedDictBackup.isSafeCloudBackupName("android-Pixel_8-20261219-2310.zip"))
        assertFalse(ImportedDictBackup.isSafeCloudBackupName("android-../evil-20261219-2310.zip"))
        assertFalse(ImportedDictBackup.isSafeCloudBackupName("android-a/b-20261219-2310.zip"))
        assertFalse(ImportedDictBackup.isSafeCloudBackupName("android-a\\b-20261219-2310.zip"))
        assertFalse(ImportedDictBackup.isSafeCloudBackupName("windows-PC-20261219-2310.zip"))
        assertFalse(ImportedDictBackup.isSafeCloudBackupName("android-Pixel.txt"))
    }

    @Test
    fun settings_search_catalog_and_dialog_notices_cover_imported_dict_backup() {
        val item = SettingsSearchCatalog.allItems.firstOrNull {
            it.targetKey == ImportedDictBackup.PREF_BACKUP_IMPORTED_DICTS
        }
        assertNotNull("SettingsSearchCatalog 应包含 ifb_backup_imported_dicts", item)
        assertEquals(SettingsCategory.Backup, item!!.category)
        assertTrue(item.title.isNotBlank() && item.title != item.subtitle)
        assertTrue("手动导入词库" in item.searchBlob)
        assertTrue("imported" in item.searchBlob)

        assertTrue(ImportedDictBackup.exportDictNotice(includeImportedDicts = false, cloud = false).contains("不包含"))
        assertTrue(ImportedDictBackup.exportDictNotice(includeImportedDicts = true, cloud = true).contains("15 MB"))
        assertTrue(ImportedDictBackup.restoreDictNotice(includesImportedDicts = false).contains("保留"))
        assertTrue(ImportedDictBackup.restoreDictNotice(includesImportedDicts = true).contains("替换"))
    }
}
