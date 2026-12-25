/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.fcitx.fcitx5.android.input.keyboard.GlideTyping
import org.fcitx.fcitx5.android.input.keyboard.TextKeyboard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RimeSchemasTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun schema(id: String, name: String) = "schema:\n  schema_id: $id\n  name: $name\n  version: \"1\"\n"

    private fun zip(vararg files: Pair<String, String>): ByteArrayInputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z ->
            files.forEach { (n, c) -> z.putNextEntry(ZipEntry(n)); z.write(c.toByteArray()); z.closeEntry() }
        }
        return ByteArrayInputStream(bytes.toByteArray())
    }

    @Test
    fun schemaListIsCreatedReplacedAndInserted() {
        val ids = listOf("rime_ice", "double_pinyin")
        val created = RimeSchemas.withSchemaList("", ids)!!
        assertEquals(ids, RimeSchemas.parseSchemaList(created))

        val existing = "patch:\n  menu/page_size: 7\n  schema_list:\n    - schema: a  # 旧\n    - {schema: b}\n  switcher/caption: x\n"
        assertEquals(listOf("a", "b"), RimeSchemas.parseSchemaList(existing))
        assertEquals(
            "patch:\n  menu/page_size: 7\n  schema_list:\n    - schema: rime_ice\n    - schema: double_pinyin\n  switcher/caption: x\n",
            RimeSchemas.withSchemaList(existing, ids)
        )

        val inserted = RimeSchemas.withSchemaList("# 我的设置\npatch:\n    menu/page_size: 7\n", ids)!!
        assertEquals(ids, RimeSchemas.parseSchemaList(inserted))
        assertTrue(inserted.contains("\n    schema_list:\n"))
        assertTrue(inserted.endsWith("    menu/page_size: 7\n"))
    }

    @Test
    fun itemsAtSameIndentAreReplacedWhole() {
        val text = "patch:\n  schema_list:\n  - schema: a\n  - schema: b\n  menu/page_size: 5\n"
        assertEquals(listOf("a", "b"), RimeSchemas.parseSchemaList(text))
        assertEquals(
            "patch:\n  schema_list:\n    - schema: c\n  menu/page_size: 5\n",
            RimeSchemas.withSchemaList(text, listOf("c"))
        )
    }

    @Test
    fun unfamiliarConfigIsLeftAlone() {
        assertNull(RimeSchemas.withSchemaList("patch:\n  schema_list/+:\n    - schema: a\n", listOf("b")))
        assertNull(RimeSchemas.withSchemaList("patch:\n  schema_list: [ {schema: a} ]\n", listOf("b")))
        assertNull(RimeSchemas.withSchemaList("patch: { menu/page_size: 5 }\n", listOf("b")))
    }

    @Test
    fun importUnwrapsFolderProtectsDeviceFilesAndBacksUp() {
        val user = tmp.newFolder("user")
        File(user, "lua").mkdirs()
        File(user, "lua/a.lua").writeText("old")
        File(user, "installation.yaml").writeText("mine")
        val staging = tmp.newFolder("staging")
        RimeSchemas.unzip(
            zip(
                "pack-main/xhyx.schema.yaml" to schema("xhyx", "\"小鹤音形\" # 注释"),
                "pack-main/lua/a.lua" to "new",
                "pack-main/installation.yaml" to "theirs",
                "pack-main/default.yaml" to "x",
                "pack-main/run.exe" to "x"
            ), staging
        )
        val r = RimeSchemas.install(staging, user)
        assertEquals(listOf("xhyx"), r.schemas)
        assertEquals(1, r.backedUp)
        assertEquals(2, r.files)
        assertEquals("new", File(user, "lua/a.lua").readText())
        assertEquals("mine", File(user, "installation.yaml").readText())
        assertFalse(File(user, "default.yaml").exists())
        assertFalse(File(user, "run.exe").exists())
        assertEquals("old", user.walkTopDown().first { it.path.contains("ifb_import_backup") && it.name == "a.lua" }.readText())
        val listed = RimeSchemas.list(user, tmp.newFolder("shared"))
        assertEquals(listOf("小鹤音形"), listed.map { it.name })
    }

    @Test
    fun importRejectsPathTraversalAndEmptyPacks() {
        val staging = tmp.newFolder("s1")
        assertThrows(IllegalStateException::class.java) { RimeSchemas.unzip(zip("../evil.yaml" to "x"), staging) }
        assertFalse(File(tmp.root, "evil.yaml").exists())
        assertThrows(IllegalStateException::class.java) { RimeSchemas.install(tmp.newFolder("s2"), tmp.newFolder("u2")) }
    }

    /** 注音装好后点候选就上屏；自己写过配置的不动，没装注音的不多出文件 */
    @Test
    fun zhuyinCommitsOnTapUnlessUserHasOwnConfig() {
        val dir = tmp.newFolder()
        val patch = java.io.File(dir, "bopomofo.custom.yaml")
        assertFalse(ZhuyinScript.ensurePatch(dir))
        assertFalse(patch.exists())
        java.io.File(dir, "bopomofo.schema.yaml").writeText(schema("bopomofo", "注音"))
        assertTrue(ZhuyinScript.ensurePatch(dir))
        assertTrue("express_editor" in patch.readText())
        patch.writeText("patch:\n  mine: 1\n")
        assertFalse(ZhuyinScript.ensurePatch(dir))
        assertEquals("patch:\n  mine: 1\n", patch.readText())
    }

    /** 注音打简体：只改我们自己写的那份配置，方案里没有这个开关就不出现 */
    @Test
    fun zhuyinCanSwitchToSimplified() {
        val dir = tmp.newFolder()
        val schema = java.io.File(dir, "bopomofo.schema.yaml")
        val patch = java.io.File(dir, "bopomofo.custom.yaml")
        assertEquals(null, ZhuyinScript.simplified(dir))
        schema.writeText("schema:\n  schema_id: bopomofo\n\nswitches:\n  - name: ascii_mode\n    reset: 0\n  - name: full_shape\n" +
            "  - options:\n      - zh_hant\n      - zh_hans\n    states:\n      - 傳統漢字\n      - 简化字\n  - name: ascii_punct\n\nengine:\n")
        assertEquals(false, ZhuyinScript.simplified(dir))
        assertTrue(ZhuyinScript.ensurePatch(dir))
        assertTrue(ZhuyinScript.set(dir, true, ZhuyinScript.Form.Common))
        assertEquals(true, ZhuyinScript.simplified(dir))
        assertTrue("express_editor" in patch.readText() && "switches/@2/reset" in patch.readText())
        assertTrue(ZhuyinScript.set(dir, false, ZhuyinScript.Form.Common))
        assertEquals(false, ZhuyinScript.simplified(dir))
        assertTrue("\"switches/@2/reset\": 0" in patch.readText()) // 写明回到繁体，引擎才不会留着简体
        assertTrue(ZhuyinScript.set(dir, false, ZhuyinScript.Form.Taiwan))
        assertTrue("\"switches/@2/reset\": 3" in patch.readText())
        // 1.7.1 写的那份没有去掉简体后面的繁体对照，升级后要补上，选的字形不变
        patch.writeText(patch.readText().replace("  \"zh_hans/tips\": none\n", ""))
        assertTrue(ZhuyinScript.ensurePatch(dir))
        assertTrue("zh_hans/tips" in patch.readText() && "\"switches/@2/reset\": 3" in patch.readText())
        assertFalse(ZhuyinScript.ensurePatch(dir))
        patch.writeText("patch:\n  mine: 1\n")
        assertFalse(ZhuyinScript.set(dir, true, ZhuyinScript.Form.Common))
        assertEquals("patch:\n  mine: 1\n", patch.readText())
        patch.delete()
        schema.writeText("switches:\n  - name: ascii_mode\n\nengine:\n")
        assertEquals(null, ZhuyinScript.simplified(dir))
    }

    @Test
    fun engineCorrectionWeAddedIsTakenBackOnce() {
        val dir = tmp.newFolder()
        val f = java.io.File(dir, "double_pinyin_flypy.custom.yaml")
        val body = "patch:\n  translator/max_homophones: 8\n  translator/enable_correction: true\n  engine/filters/+: [ x ]\n"
        f.writeText(body)
        assertTrue(Bootstrap.dropEngineCorrection(dir))
        assertEquals("patch:\n  translator/max_homophones: 8\n  engine/filters/+: [ x ]\n", f.readText())
        f.writeText(body)
        assertFalse(Bootstrap.dropEngineCorrection(dir)) // 用户自己加回来的
        assertEquals(body, f.readText())
    }

    @Test
    fun traditionalSchemaNamesAreShownLikeInSettings() {
        assertEquals("明月拼音（繁体）", RimeSchemas.plainName("朙月拼音"))
        assertEquals("小鹤双拼", RimeSchemas.plainName("小鹤双拼"))
    }

    @Test
    fun glideModeFollowsSchema() {
        assertEquals(GlideTyping.Mode.Flypy, TextKeyboard.rimeGlideMode("小鹤双拼 小"))
        assertEquals(GlideTyping.Mode.Pinyin, TextKeyboard.rimeGlideMode("雾凇拼音 雾"))
        assertEquals(GlideTyping.Mode.Pinyin, TextKeyboard.rimeGlideMode(" "))
        assertNull(TextKeyboard.rimeGlideMode("小鹤音形 小"))
        assertNull(TextKeyboard.rimeGlideMode("自然码双拼 自"))
        assertNull(TextKeyboard.rimeGlideMode("五筆畫 五"))
    }
}
