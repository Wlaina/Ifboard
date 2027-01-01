/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MoveSettingsTest {
    @Test
    fun onlyKnownPathsAreAccepted() {
        listOf("pc-1/rime_ice.userdb.txt", "_settings/shared/custom_phrase.txt", "_settings/shared/meta.json")
            .forEach { assertTrue(it, MoveSettings.accepts(it)) }
        listOf("../x/a.userdb.txt", "a/../b.userdb.txt", "_settings/pc/x.yaml", "a/b.exe", "/a/b.userdb.txt", "a/b.userdb.txt\n", "a\\b.userdb.txt")
            .forEach { assertFalse(it, MoveSettings.accepts(it)) }
    }

    @Test
    fun zipRoundTripDropsEverythingElse() {
        val f = File.createTempFile("ifb-move", ".zip")
        try {
            MoveSettings.zip(
                MoveSettings.Prefs(fuzzy = listOf("z_zh"), layout = "rime_ice", accent = "coral"),
                mapOf(
                    "phone/rime_ice.userdb.txt" to SettingsSync.RemoteBlob("词".toByteArray(), 1_700_000_000_000),
                    "_touch_model/touch_model.json" to SettingsSync.RemoteBlob(byteArrayOf(1), 1)
                ), f
            )
            val (p, files) = MoveSettings.unzip(f.inputStream())
            assertEquals(listOf("z_zh"), p.fuzzy)
            assertEquals("rime_ice", p.layout)
            assertNull(p.auto)
            assertEquals(setOf("phone/rime_ice.userdb.txt"), files.keys)
            assertEquals("词", files.values.single().bytes.toString(Charsets.UTF_8))
        } finally {
            f.delete()
        }
    }

    /** 引擎把上次用的方案写在 user.yaml 里 */
    @Test
    fun selectedSchemaIsReplacedInPlace() {
        val yaml = "var:\n  last_build_time: 1\n  previously_selected_schema: rime_ice\n  schema_access_time:\n    rime_ice: 5\n"
        assertEquals("rime_ice", MoveSettings.selectedSchema(yaml))
        val out = MoveSettings.withSelected(yaml, "double_pinyin_flypy")
        assertEquals("double_pinyin_flypy", MoveSettings.selectedSchema(out))
        assertTrue(out.endsWith("schema_access_time:\n    rime_ice: 5\n"))
        assertNull(MoveSettings.selectedSchema("var:\n  last_build_time: 1\n"))
    }

    @Test
    fun newPhoneGetsAPlaceForTheWordsItReceives() {
        val dir = kotlin.io.path.createTempDirectory("ifb-dict").toFile()
        try {
            MoveSettings.prepareDict(dir, "rime_ice.userdb.txt")
            val db = File(dir, "rime_ice.userdb")
            assertTrue(db.isDirectory)
            // 已经有词库的不动它
            File(db, "CURRENT").writeText("x")
            MoveSettings.prepareDict(dir, "rime_ice.userdb.txt")
            assertEquals("x", File(db, "CURRENT").readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun memoryStoreListsLikeACloudFolder() {
        val s = MoveSettings.MemStore()
        s.put("m/phone/a.userdb.txt", byteArrayOf(1), "text/plain")
        s.put("m/phone/b.userdb.txt", byteArrayOf(1), "text/plain")
        s.put("m/_settings/shared/meta.json", byteArrayOf(1), "text/plain")
        assertEquals(listOf("phone/", "_settings/"), s.list("m"))
        assertEquals(listOf("a.userdb.txt", "b.userdb.txt"), s.list("m/phone"))
    }

    @Test
    fun fuzzyPreferOriginalRoundTripAndLegacyPrefsMigration() {
        // 新版导出（开启 / 关闭）往返保留精确值
        for (prefer in listOf(false, true)) {
            val f = File.createTempFile("ifb-move-fuzzy", ".zip")
            try {
                MoveSettings.zip(
                    MoveSettings.Prefs(
                        fuzzy = listOf("z_zh", "en_eng"),
                        layout = "rime_ice",
                        fuzzyPreferOriginal = prefer
                    ),
                    emptyMap(),
                    f
                )
                val (p, _) = MoveSettings.unzip(f.inputStream())
                assertEquals(listOf("z_zh", "en_eng"), p.fuzzy)
                assertEquals(prefer, p.fuzzyPreferOriginal)
            } finally {
                f.delete()
            }
        }

        // 旧版 prefs.json（不含 fuzzyPreferOriginal 字段）兼容反序列化为 null，不误开启
        val legacy = File.createTempFile("ifb-move-legacy", ".zip")
        try {
            ZipOutputStream(legacy.outputStream().buffered()).use { z ->
                z.putNextEntry(ZipEntry("prefs.json"))
                z.write("""{"v":1,"fuzzy":["z_zh","n_l"],"layout":"rime_ice"}""".toByteArray(Charsets.UTF_8))
            }
            val (p, _) = MoveSettings.unzip(legacy.inputStream())
            assertEquals(listOf("z_zh", "n_l"), p.fuzzy)
            assertNull(p.fuzzyPreferOriginal)
        } finally {
            legacy.delete()
        }
    }
}
