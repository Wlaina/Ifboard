/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RimeSchemasPackTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun schema(id: String, name: String, extra: String = "") =
        "schema:\n  schema_id: $id\n  name: $name\n  version: \"1\"\n$extra"

    private fun zip(vararg files: Pair<String, String>): ByteArrayInputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z ->
            files.forEach { (n, c) ->
                z.putNextEntry(ZipEntry(n))
                z.write(c.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        return ByteArrayInputStream(bytes.toByteArray())
    }

    private fun writeFile(root: File, rel: String, content: String): File {
        val f = File(root, rel)
        f.parentFile?.mkdirs()
        f.writeText(content, Charsets.UTF_8)
        return f
    }

    @Test
    fun defaultSchemaToEnablePicksSinglePrimarySchema() {
        val frostIds = listOf(
            "bopomofo",
            "cangjie5",
            "rime_frost",
            "rime_frost_14key",
            "rime_frost_double_pinyin_flypy",
            "rime_frost_t9",
            "stroke"
        )
        assertEquals("rime_frost", RimeSchemas.defaultSchemaToEnable(frostIds, "rime-frost-main.zip"))
        assertEquals("rime_frost", RimeSchemas.defaultSchemaToEnable(frostIds, "custom_archive.zip"))
        assertEquals("my_only", RimeSchemas.defaultSchemaToEnable(listOf("my_only"), "a.zip"))
        assertEquals("wanxiang", RimeSchemas.defaultSchemaToEnable(listOf("alpha", "wanxiang"), "wanxiang-v1.2.zip"))
        assertNull(RimeSchemas.defaultSchemaToEnable(emptyList(), "empty.zip"))
    }

    @Test
    fun applyPackSelectionUpdatesPackSchemasAndPreservesOthers() {
        val packSchemas = listOf("rime_frost", "rime_frost_double_pinyin_flypy", "rime_frost_t9")
        // 保留非本包方案顺序，同时更新本包勾选
        assertEquals(
            listOf("rime_ice", "rime_frost_double_pinyin_flypy", "rime_frost_t9"),
            RimeSchemas.applyPackSelection(
                currentEnabled = listOf("rime_ice", "rime_frost"),
                packSchemas = packSchemas,
                chosenFromPack = setOf("rime_frost_double_pinyin_flypy", "rime_frost_t9")
            )
        )
        // 一键停用本包内所有方案时，包外方案完好保留
        assertEquals(
            listOf("rime_ice"),
            RimeSchemas.applyPackSelection(
                currentEnabled = listOf("rime_ice", "rime_frost", "rime_frost_t9"),
                packSchemas = packSchemas,
                chosenFromPack = emptySet()
            )
        )
        // 若停用后会一个方案都不剩，返回 null 阻止提交
        assertNull(
            RimeSchemas.applyPackSelection(
                currentEnabled = listOf("rime_frost"),
                packSchemas = packSchemas,
                chosenFromPack = emptySet()
            )
        )
    }

    @Test
    fun importRecordsPackManifestAndDoesNotAutoEnableSchemas() {
        val user = tmp.newFolder("user")
        val shared = tmp.newFolder("shared")
        val defaultCustom = writeFile(user, "default.custom.yaml", "patch:\n  schema_list:\n    - schema: rime_ice\n")
        val staging = tmp.newFolder("staging")
        RimeSchemas.unzip(
            zip(
                "rime-frost-main/rime_frost.schema.yaml" to schema("rime_frost", "白霜拼音"),
                "rime-frost-main/rime_frost_double_pinyin_flypy.schema.yaml" to schema("rime_frost_double_pinyin_flypy", "白霜小鹤"),
                "rime-frost-main/rime_frost_t9.schema.yaml" to schema("rime_frost_t9", "白霜九键"),
                "rime-frost-main/rime_frost.dict.yaml" to "name: rime_frost\n"
            ),
            staging
        )

        val result = RimeSchemas.install(staging, user, "rime-frost-main.zip")
        assertEquals(listOf("rime_frost", "rime_frost_double_pinyin_flypy", "rime_frost_t9"), result.schemas)
        assertEquals("rime_frost", result.defaultSchema)
        assertNotNull(result.pack)
        assertEquals(RimeSchemas.LEGACY_RIME_FROST_NAME, result.pack!!.name)
        assertFalse(result.pack!!.legacy)
        // 导入过程绝不自动启用全部方案，default.custom.yaml 原样不变
        assertEquals(listOf("rime_ice"), RimeSchemas.parseSchemaList(defaultCustom.readText()))

        val packs = RimeSchemas.listImportedPacks(user, shared)
        assertEquals(1, packs.size)
        assertEquals(result.pack!!.id, packs[0].id)
        assertEquals(3, packs[0].schemas.size)
    }

    @Test
    fun removePackDeletesOwnFilesRestoresBackupAndKeepsSharedModifiedPersonalAndNonPackFiles() {
        val user = tmp.newFolder("user")
        val shared = tmp.newFolder("shared")
        writeFile(shared, "rime_ice.schema.yaml", schema("rime_ice", "雾凇拼音"))
        // 导入前已有文件、个人数据与非本包文件
        writeFile(user, "lua/shared_before.lua", "orig")
        writeFile(user, "opencc/same.json", "same")
        writeFile(user, "custom_phrase.txt", "my\tphrase")
        writeFile(user, "pack_a.userdb/LOCK", "userdb")
        writeFile(user, "pack_a.custom.yaml", "patch:\n  menu/page_size: 9\n")
        writeFile(user, "unrelated_user_file.txt", "keep-me")
        writeFile(user, "default.custom.yaml", "patch:\n  schema_list:\n    - schema: rime_ice\n    - schema: pack_a\n    - schema: pack_b\n")

        // 导入包 A
        val stagingA = tmp.newFolder("stagingA")
        RimeSchemas.unzip(
            zip(
                "packA/pack_a.schema.yaml" to schema("pack_a", "方案A"),
                "packA/pack_a_sub.schema.yaml" to schema("pack_a_sub", "方案A子项"),
                "packA/pack_a.dict.yaml" to "name: pack_a\n",
                "packA/lua/shared_before.lua" to "newA",
                "packA/opencc/same.json" to "same",
                "packA/opencc/shared_two_packs.json" to "shared-v1",
                "packA/lua/edited_later.lua" to "v1",
                "packA/cn_dicts_common/user.dict.yaml" to "name: user\n"
            ),
            stagingA
        )
        val resA = RimeSchemas.install(stagingA, user, "pack-a.zip")
        val packA = resA.pack!!

        // 导入后用户编辑了其中一个文件
        writeFile(user, "lua/edited_later.lua", "user-edited")

        // 再导入另一个共享 opencc/shared_two_packs.json 的包 B
        val stagingB = tmp.newFolder("stagingB")
        RimeSchemas.unzip(
            zip(
                "packB/pack_b.schema.yaml" to schema("pack_b", "方案B"),
                "packB/opencc/shared_two_packs.json" to "shared-v1"
            ),
            stagingB
        )
        val resB = RimeSchemas.install(stagingB, user, "pack-b.zip")
        val packB = resB.pack!!

        val defaultCustom = File(user, "default.custom.yaml")
        var enabledNow = listOf("rime_ice", "pack_a", "pack_b")
        val outcome = RimeSchemas.removeImportedPack(
            userDir = user,
            sharedDir = shared,
            catalog = emptyList(),
            packId = packA.id,
            currentEnabled = enabledNow,
            saveEnabled = { next ->
                val updated = RimeSchemas.withSchemaList(defaultCustom.readText(), next) ?: return@removeImportedPack false
                defaultCustom.writeText(updated)
                enabledNow = next
                true
            }
        )

        assertTrue(outcome.error ?: "", outcome.ok)
        assertEquals(listOf("pack_a"), outcome.disabledSchemas)
        assertEquals(listOf("rime_ice", "pack_b"), enabledNow)
        assertEquals(3, outcome.deletedFiles)
        assertEquals(1, outcome.restoredFiles)
        assertEquals(4, outcome.keptFiles)

        // 本包独有且未修改的文件被删除
        assertFalse(File(user, "pack_a.schema.yaml").exists())
        assertFalse(File(user, "pack_a_sub.schema.yaml").exists())
        assertFalse(File(user, "pack_a.dict.yaml").exists())

        // 导入前被覆盖的旧文件安全回滚恢复
        assertEquals("orig", File(user, "lua/shared_before.lua").readText())
        // 导入前已存在（同内容未覆盖）的文件保留
        assertEquals("same", File(user, "opencc/same.json").readText())
        // 包 B 共享的文件保留
        assertEquals("shared-v1", File(user, "opencc/shared_two_packs.json").readText())
        // 导入后用户修改过的文件保留
        assertEquals("user-edited", File(user, "lua/edited_later.lua").readText())
        // 个人数据与自定义配置全部保留
        assertTrue(File(user, "cn_dicts_common/user.dict.yaml").isFile)
        assertEquals("my\tphrase", File(user, "custom_phrase.txt").readText())
        assertTrue(File(user, "pack_a.userdb/LOCK").isFile)
        assertEquals("patch:\n  menu/page_size: 9\n", File(user, "pack_a.custom.yaml").readText())
        // 非本包文件保留
        assertEquals("keep-me", File(user, "unrelated_user_file.txt").readText())

        // 列表中仅剩包 B
        val remainingPacks = RimeSchemas.listImportedPacks(user, shared)
        assertEquals(listOf(packB.id), remainingPacks.map { it.id })
    }

    @Test
    fun legacyRimeFrostPackDetectedFromPackTxtAndRemovedSafely() {
        val user = tmp.newFolder("user")
        val shared = tmp.newFolder("shared")

        // 内置共享目录文件
        writeFile(shared, "rime_ice.schema.yaml", schema("rime_ice", "雾凇拼音"))
        writeFile(shared, "stroke.schema.yaml", schema("stroke", "五笔画"))
        writeFile(shared, "opencc/s2t.json", "{\"name\":\"s2t\"}")
        writeFile(shared, "lua/date_translator.lua", "-- builtin date")

        // 官方可下载清单包含 bopomofo
        val catalog = listOf(
            RimeSchemas.CatalogEntry(
                id = "bopomofo",
                name = "注音",
                category = "bopomofo",
                files = listOf(
                    RimeSchemas.CatalogFile("bopomofo.schema.yaml", "https://example.invalid/bopomofo.schema.yaml", null, "0".repeat(64), 10)
                )
            )
        )

        // 模拟老版本直接导入的旧白霜包（无 ifb_imported_packs.json）
        writeFile(user, "rime_frost.schema.yaml", schema("rime_frost", "白霜拼音"))
        writeFile(user, "rime_frost_double_pinyin_flypy.schema.yaml", schema("rime_frost_double_pinyin_flypy", "白霜小鹤"))
        writeFile(user, "rime_frost.dict.yaml", "name: rime_frost\n")
        writeFile(user, "cn_dicts_cell/food.dict.yaml", "name: food\n")
        writeFile(user, "cn_dicts_common/user.dict.yaml", "name: user\n---\n私房词\tsi fang ci\n")
        writeFile(user, "cn_dicts_common/word.dict.yaml", "name: word\n")
        writeFile(user, "cn_dicts/base.dict.yaml", "name: base\n")
        writeFile(user, "opencc/s2t.json", "{\"name\":\"s2t-frost\"}")
        writeFile(user, "opencc/moqi_chaifen.json", "{\"segmentation\":{\"dict\":{\"type\":\"text\",\"file\":\"moqi_chaifen.txt\"}}}")
        writeFile(user, "opencc/moqi_chaifen.txt", "a\tb\n")
        writeFile(user, "lua/date_translator.lua", "-- frost date")
        writeFile(user, "lua/moqi_stroke.lua", "-- frost only")
        writeFile(user, "stroke.schema.yaml", schema("stroke", "五笔画"))
        writeFile(user, "bopomofo.schema.yaml", schema("bopomofo", "注音"))
        writeFile(user, "zh-moqi.gram", "gram")

        // 非白霜的独立方案，引用了 cn_dicts_common/word 和 opencc/moqi_chaifen.json（传递依赖 moqi_chaifen.txt）
        writeFile(
            user,
            "my_other.schema.yaml",
            schema(
                "my_other",
                "我的方案",
                "translator:\n  dictionary: cn_dicts_common/word\nchaifen:\n  opencc_config: moqi_chaifen.json\n"
            )
        )
        // 个人数据与非本包文件
        writeFile(user, "rime_frost.userdb/LOCK", "userdb")
        writeFile(user, "custom_phrase.txt", "abc\t测试")
        writeFile(user, "rime_frost.custom.yaml", "patch:\n  menu/page_size: 7\n")
        writeFile(user, "my_notes.txt", "personal note")
        val defaultCustom = writeFile(
            user,
            "default.custom.yaml",
            "patch:\n  schema_list:\n    - schema: rime_ice\n    - schema: rime_frost\n    - schema: stroke\n"
        )

        val packs = RimeSchemas.listImportedPacks(user, shared, catalog)
        assertEquals(1, packs.size)
        val legacyPack = packs[0]
        assertEquals(RimeSchemas.LEGACY_RIME_FROST_ID, legacyPack.id)
        assertTrue(legacyPack.legacy)
        assertTrue("rime_frost" in legacyPack.schemas)
        // 模拟旧版安装介质的文件摘要。真实包的摘要不应匹配这里手写的简化文件。
        val fixture = legacyPack.copy(files = legacyPack.files.map { record ->
            val hash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(File(user, record.path).readBytes()).joinToString("") { "%02x".format(it) }
            assertTrue(record.sha256.isNotBlank())
            record.copy(sha256 = hash)
        })
        RimeSchemas.saveStoredPacks(user, listOf(fixture))

        var enabledNow = listOf("rime_ice", "rime_frost", "stroke")
        val outcome = RimeSchemas.removeImportedPack(
            userDir = user,
            sharedDir = shared,
            catalog = catalog,
            packId = legacyPack.id,
            currentEnabled = enabledNow,
            saveEnabled = { next ->
                val updated = RimeSchemas.withSchemaList(defaultCustom.readText(), next) ?: return@removeImportedPack false
                defaultCustom.writeText(updated)
                enabledNow = next
                true
            }
        )

        assertTrue(outcome.error ?: "", outcome.ok)
        assertEquals(listOf("rime_frost"), outcome.disabledSchemas)
        assertEquals(listOf("rime_ice", "stroke"), enabledNow)

        // 白霜独有文件被删除
        assertFalse(File(user, "rime_frost.schema.yaml").exists())
        assertFalse(File(user, "rime_frost_double_pinyin_flypy.schema.yaml").exists())
        assertFalse(File(user, "rime_frost.dict.yaml").exists())
        assertFalse(File(user, "cn_dicts_cell/food.dict.yaml").exists())
        assertFalse(File(user, "lua/moqi_stroke.lua").exists())
        assertFalse(File(user, "zh-moqi.gram").exists())

        // 雾凇词库、内置共享文件与 catalog 文件保留
        assertTrue(File(user, "cn_dicts/base.dict.yaml").isFile)
        assertTrue(File(user, "opencc/s2t.json").isFile)
        assertTrue(File(user, "lua/date_translator.lua").isFile)
        assertTrue(File(user, "stroke.schema.yaml").isFile)
        assertTrue(File(user, "bopomofo.schema.yaml").isFile)

        // 被非白霜方案直接及传递引用的共享文件全部保留
        assertTrue(File(user, "cn_dicts_common/word.dict.yaml").isFile)
        assertTrue(File(user, "opencc/moqi_chaifen.json").isFile)
        assertTrue(File(user, "opencc/moqi_chaifen.txt").isFile)

        // 个人数据与非本包文件全部保留
        assertTrue(File(user, "cn_dicts_common/user.dict.yaml").isFile)
        assertTrue(File(user, "rime_frost.userdb/LOCK").isFile)
        assertTrue(File(user, "custom_phrase.txt").isFile)
        assertTrue(File(user, "rime_frost.custom.yaml").isFile)
        assertTrue(File(user, "my_other.schema.yaml").isFile)
        assertTrue(File(user, "my_notes.txt").isFile)

        // 清理完成后不再识别出旧白霜包
        assertTrue(RimeSchemas.listImportedPacks(user, shared, catalog).isEmpty())
    }

    @Test
    fun legacyFrostChecklistCoversAllImportableEntriesInPackTxt() {
        val candidates = listOf(File("pack.txt"), File("../pack.txt"))
        val packTxt = candidates.firstOrNull { it.isFile }
        if (packTxt == null) {
            assertTrue("rime_frost.schema.yaml" in RimeSchemas.LEGACY_RIME_FROST_FILES)
            assertFalse("default.yaml" in RimeSchemas.LEGACY_RIME_FROST_FILES)
            return
        }
        val allowedExt = setOf("yaml", "txt", "lua", "json", "ocd2", "db", "gram", "bin")
        val expected = packTxt.readLines()
            .map { it.trim().replace('\\', '/') }
            .filter { it.isNotEmpty() }
            .filter { it.substringAfterLast('.', "").lowercase() in allowedExt }
            .filterNot { RimeSchemas.isProtected(it) }
            .toSet()
        assertEquals(expected, RimeSchemas.LEGACY_RIME_FROST_FILES)
    }

    @Test
    fun removePackBlockedWhenItWouldLeaveZeroEnabledSchemas() {
        val user = tmp.newFolder("user")
        val shared = tmp.newFolder("shared")
        val staging = tmp.newFolder("staging")
        RimeSchemas.unzip(zip("only/only_one.schema.yaml" to schema("only_one", "唯一方案")), staging)
        val pack = RimeSchemas.install(staging, user, "only.zip").pack!!

        val outcome = RimeSchemas.removeImportedPack(
            userDir = user,
            sharedDir = shared,
            catalog = emptyList(),
            packId = pack.id,
            currentEnabled = listOf("only_one"),
            saveEnabled = { true }
        )

        assertFalse(outcome.ok)
        assertNotNull(outcome.error)
        assertTrue(File(user, "only_one.schema.yaml").isFile)
        assertEquals(1, RimeSchemas.listImportedPacks(user, shared).size)
    }

    @Test
    fun removePackBlockedWhenDefaultCustomYamlIsCustomSyntax() {
        val user = tmp.newFolder("user")
        val shared = tmp.newFolder("shared")
        writeFile(user, "default.custom.yaml", "patch:\n  schema_list/+:\n    - schema: demo\n")
        val staging = tmp.newFolder("staging")
        RimeSchemas.unzip(zip("demo/demo.schema.yaml" to schema("demo", "示例")), staging)
        val pack = RimeSchemas.install(staging, user, "demo.zip").pack!!

        val outcome = RimeSchemas.removeImportedPack(
            userDir = user,
            sharedDir = shared,
            catalog = emptyList(),
            packId = pack.id,
            currentEnabled = listOf("rime_ice", "demo"),
            saveEnabled = { true }
        )

        assertFalse(outcome.ok)
        assertTrue(File(user, "demo.schema.yaml").isFile)
        assertEquals(1, RimeSchemas.listImportedPacks(user, shared).size)
    }

    @Test
    fun importRollsBackSafelyOnMidwayFailure() {
        val user = tmp.newFolder("user")
        val shared = tmp.newFolder("shared")
        writeFile(user, "lua/existing.lua", "original-content")
        val staging = tmp.newFolder("staging")
        RimeSchemas.unzip(
            zip(
                "broken/lua/existing.lua" to "overwritten-content",
                "broken/sub/new_file.txt" to "new-file",
                "broken/z_last.schema.yaml" to schema("z_last", "失败方案")
            ),
            staging
        )

        assertThrows(IOException::class.java) {
            RimeSchemas.install(staging, user, "broken.zip") { rel ->
                if (rel == "z_last.schema.yaml") throw IOException("simulated disk full")
            }
        }

        // 原文件恢复、新建文件与目录清理、无脏清单与残留备份
        assertEquals("original-content", File(user, "lua/existing.lua").readText())
        assertFalse(File(user, "sub/new_file.txt").exists())
        assertFalse(File(user, "sub").exists())
        assertFalse(File(user, "z_last.schema.yaml").exists())
        assertFalse(File(user, RimeSchemas.PACKS_MANIFEST).exists())
        assertTrue(RimeSchemas.listImportedPacks(user, shared).isEmpty())
    }

    @Test
    fun removePackRollsBackSafelyOnMidwayFailureAndSaveEnabledFailure() {
        val user = tmp.newFolder("user")
        val shared = tmp.newFolder("shared")
        writeFile(user, "lua/base.lua", "before-pack")
        val defaultCustom = writeFile(
            user,
            "default.custom.yaml",
            "patch:\n  schema_list:\n    - schema: rime_ice\n    - schema: roll_demo\n"
        )
        val staging = tmp.newFolder("staging")
        RimeSchemas.unzip(
            zip(
                "roll/roll_demo.schema.yaml" to schema("roll_demo", "回滚测试"),
                "roll/roll_demo.dict.yaml" to "dict-content",
                "roll/lua/base.lua" to "pack-version"
            ),
            staging
        )
        val pack = RimeSchemas.install(staging, user, "roll.zip").pack!!

        // 场景 A：删完第一个文件后中途抛出 IOException，全部回滚
        var step = 0
        val failedIo = RimeSchemas.removeImportedPack(
            userDir = user,
            sharedDir = shared,
            catalog = emptyList(),
            packId = pack.id,
            currentEnabled = listOf("rime_ice", "roll_demo"),
            saveEnabled = { true },
            onBeforeApplyOp = {
                if (++step == 2) throw IOException("simulated unlink failure")
            }
        )
        assertFalse(failedIo.ok)
        assertTrue(File(user, "roll_demo.schema.yaml").isFile)
        assertEquals("dict-content", File(user, "roll_demo.dict.yaml").readText())
        assertEquals("pack-version", File(user, "lua/base.lua").readText())
        assertEquals(listOf("rime_ice", "roll_demo"), RimeSchemas.parseSchemaList(defaultCustom.readText()))
        assertEquals(1, RimeSchemas.listImportedPacks(user, shared).size)

        // 场景 B：文件删改完成后 saveEnabled 失败，同样全部回滚
        val failedSave = RimeSchemas.removeImportedPack(
            userDir = user,
            sharedDir = shared,
            catalog = emptyList(),
            packId = pack.id,
            currentEnabled = listOf("rime_ice", "roll_demo"),
            saveEnabled = { false }
        )
        assertFalse(failedSave.ok)
        assertTrue(File(user, "roll_demo.schema.yaml").isFile)
        assertEquals("dict-content", File(user, "roll_demo.dict.yaml").readText())
        assertEquals("pack-version", File(user, "lua/base.lua").readText())
        assertEquals(1, RimeSchemas.listImportedPacks(user, shared).size)
    }

    @Test
    fun initialSelectionKeepsSharedSchemasAndPreservesReimportChoice() {
        val fly = "rime_frost_double_pinyin_flypy"
        val ids = listOf("rime_frost", fly, "stroke")
        val first = RimeSchemas.ImportResult(ids, 3, 0, emptyList())
        assertEquals(setOf("rime_frost", "stroke"), first.initialSelection(listOf("stroke", "t9")))
        val again = RimeSchemas.ImportResult(ids, 3, 0, emptyList(), reimport = true)
        assertEquals(setOf(fly), again.initialSelection(listOf(fly, "t9")))
    }

    @Test
    fun reimportingSamePackUpdatesManifestWithoutLosingOriginalBackup() {
        val user = tmp.newFolder("user")
        val shared = tmp.newFolder("shared")
        writeFile(user, "lua/x.lua", "orig")

        val s1 = tmp.newFolder("s1")
        RimeSchemas.unzip(
            zip(
                "mypack/my_pack.schema.yaml" to schema("my_pack", "我的包"),
                "mypack/lua/x.lua" to "v1"
            ),
            s1
        )
        val p1 = RimeSchemas.install(s1, user, "my-pack-v1.zip").pack!!
        assertEquals("v1", File(user, "lua/x.lua").readText())

        val s2 = tmp.newFolder("s2")
        RimeSchemas.unzip(
            zip(
                "mypack/my_pack.schema.yaml" to schema("my_pack", "我的包"),
                "mypack/lua/x.lua" to "v2"
            ),
            s2
        )
        val second = RimeSchemas.install(s2, user, "my-pack-v2.zip")
        assertTrue(second.reimport)
        val p2 = second.pack!!
        assertEquals("v2", File(user, "lua/x.lua").readText())
        assertEquals(p1.id, p2.id)
        assertEquals(1, RimeSchemas.listImportedPacks(user, shared).size)

        // 移除更新后的包时，lua/x.lua 应恢复为最原始的 "orig" 而非 "v1"
        val outcome = RimeSchemas.removeImportedPack(
            userDir = user,
            sharedDir = shared,
            catalog = emptyList(),
            packId = p2.id,
            currentEnabled = listOf("rime_ice"),
            saveEnabled = { true }
        )
        assertTrue(outcome.error ?: "", outcome.ok)
        assertFalse(File(user, "my_pack.schema.yaml").exists())
        assertEquals("orig", File(user, "lua/x.lua").readText())
        assertTrue(RimeSchemas.listImportedPacks(user, shared).isEmpty())
    }
}
