/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 切换面板 Rime 方案菜单提取与磁盘兜底解析单元测试
 */
package org.fcitx.fcitx5.android.input.dialog

import org.fcitx.fcitx5.android.core.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class InputMethodSwitchSchemaTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun action(
        id: Int,
        name: String = "",
        shortText: String = "",
        isSeparator: Boolean = false,
        menu: Array<Action>? = null
    ) = Action(
        id = id,
        isSeparator = isSeparator,
        isCheckable = false,
        isChecked = false,
        name = name,
        icon = "",
        shortText = shortText,
        longText = "",
        menu = menu
    )

    @Test
    fun extractRimeSchemas_filters_latin_mode_and_stops_at_separator() {
        val rimeMenu = arrayOf(
            action(10, shortText = "拉丁文模式"),
            action(11, shortText = "小鹤双拼"),
            action(12, shortText = "雾凇拼音"),
            action(13, name = "fcitx-rime-separator", isSeparator = true),
            action(14, name = "fcitx-rime-deploy", shortText = "部署"),
            action(15, name = "fcitx-rime-sync", shortText = "同步")
        )
        val actions = arrayOf(
            action(1, name = InputMethodSwitchWindow.RIME_IM_ACTION, shortText = "小鹤双拼", menu = rimeMenu)
        )

        val schemas = InputMethodSwitchWindow.extractRimeSchemas(actions)
        assertEquals(
            listOf(
                InputMethodSwitchWindow.RimeSchemaOption("小鹤双拼", 11),
                InputMethodSwitchWindow.RimeSchemaOption("雾凇拼音", 12)
            ),
            schemas
        )
    }

    @Test
    fun extractRimeSchemas_returns_null_when_rime_action_absent() {
        val nonRime = arrayOf(action(1, name = "punctuation", shortText = "标点"))
        assertNull(InputMethodSwitchWindow.extractRimeSchemas(nonRime))
    }

    @Test
    fun fallbackRimeSchemasFromDisk_reads_schema_list_and_display_names() {
        val rimeDir = tmp.newFolder("rime_schemas")
        File(rimeDir, "default.custom.yaml").writeText(
            """
            patch:
              schema_list:
                - schema: double_pinyin_flypy
                - schema: rime_ice
                - schema: custom_wubi
            """.trimIndent()
        )
        File(rimeDir, "custom_wubi.schema.yaml").writeText(
            """
            schema:
              schema_id: custom_wubi
              name: "极点五笔"
            """.trimIndent()
        )

        val schemas = InputMethodSwitchWindow.fallbackRimeSchemasFromDisk(rimeDir)
        assertEquals(listOf("小鹤双拼", "雾凇拼音", "极点五笔"), schemas.map { it.name })
        assertEquals(listOf(-1, -1, -1), schemas.map { it.actionId })
    }
}
