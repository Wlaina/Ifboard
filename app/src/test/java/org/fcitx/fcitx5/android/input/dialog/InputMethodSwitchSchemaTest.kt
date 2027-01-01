/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 切换面板 Rime 方案菜单提取、启用过滤与动态切换路径单元测试
 */
package org.fcitx.fcitx5.android.input.dialog

import org.fcitx.fcitx5.android.core.Action
import org.fcitx.fcitx5.android.input.keyboard.ImeRef
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class InputMethodSwitchSchemaTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun setUp() {
        InputMethodSwitchWindow.resetCacheForTest()
    }

    @After
    fun tearDown() {
        InputMethodSwitchWindow.resetCacheForTest()
    }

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

    @Test
    fun pickRimeSchemas_filters_live_menu_to_single_enabled_frost_schema() {
        val rimeDir = tmp.newFolder("frost_single")
        File(rimeDir, "default.yaml").writeText(
            """
            schema_list:
              - schema: rime_frost
              - schema: double_pinyin
              - schema: double_pinyin_flypy
              - schema: double_pinyin_mspy
              - schema: t9
            """.trimIndent()
        )
        File(rimeDir, "default.custom.yaml").writeText(
            """
            patch:
              schema_list:
                - { schema: rime_frost } # 仅启用白霜
                # - { schema: double_pinyin }
                # - { schema: double_pinyin_flypy }
                # - { schema: double_pinyin_mspy }
            """.trimIndent()
        )
        File(rimeDir, "rime_frost.schema.yaml").writeText(
            """
            schema:
              schema_id: rime_frost
              name: 白霜拼音
            """.trimIndent()
        )
        val live = listOf(
            InputMethodSwitchWindow.RimeSchemaOption("白霜拼音", 11, "rime_frost"),
            InputMethodSwitchWindow.RimeSchemaOption("自然码双拼", 12, "double_pinyin"),
            InputMethodSwitchWindow.RimeSchemaOption("小鹤双拼", 13, "double_pinyin_flypy"),
            InputMethodSwitchWindow.RimeSchemaOption("微软双拼", 14, "double_pinyin_mspy"),
            InputMethodSwitchWindow.RimeSchemaOption("九宫格", 15, "t9")
        )

        val pickedOnRime = InputMethodSwitchWindow.pickRimeSchemas(live, rimeDir)
        assertEquals(
            listOf(InputMethodSwitchWindow.RimeSchemaOption("白霜拼音", 11, "rime_frost")),
            pickedOnRime
        )

        // 切到英文键盘（live == null）后仍只列已启用的白霜拼音并保留 actionId
        val pickedOnEnglish = InputMethodSwitchWindow.pickRimeSchemas(null, rimeDir)
        assertEquals(
            listOf(InputMethodSwitchWindow.RimeSchemaOption("白霜拼音", 11, "rime_frost")),
            pickedOnEnglish
        )
    }

    @Test
    fun cacheRimeSchemasFromActions_ignores_disabled_schemas_when_rime_dir_given() {
        val rimeDir = tmp.newFolder("frost_cache")
        File(rimeDir, "default.custom.yaml").writeText(
            """
            patch:
              schema_list:
                - schema: rime_frost
            """.trimIndent()
        )
        File(rimeDir, "rime_frost.schema.yaml").writeText("schema:\n  name: 白霜拼音\n")

        val actions = arrayOf(
            action(
                id = 1,
                name = InputMethodSwitchWindow.RIME_IM_ACTION,
                shortText = "小鹤双拼",
                menu = arrayOf(
                    action(10, shortText = "拉丁文模式"),
                    action(11, name = "fcitx-rime-schema-rime_frost", shortText = "白霜拼音"),
                    action(12, name = "fcitx-rime-schema-double_pinyin_flypy", shortText = "小鹤双拼")
                )
            )
        )
        InputMethodSwitchWindow.cacheRimeSchemasFromActions(actions, rimeDir = rimeDir)
        assertEquals(listOf("白霜拼音"), InputMethodSwitchWindow.cachedRimeSchemas.map { it.name })
        // 引擎当前报的是未启用的「小鹤双拼」，不写入 lastRimeSchema
        assertEquals("", InputMethodSwitchWindow.lastRimeSchema)
    }

    @Test
    fun parseExplicitSchemaIds_supports_flow_mapping_quotes_inline_array_and_bom() {
        assertEquals(
            listOf("rime_frost"),
            InputMethodSwitchWindow.parseExplicitSchemaIds("\uFEFFpatch:\n  \"schema_list\":\n    - { schema: \"rime_frost\" }\n")
        )
        assertEquals(
            listOf("rime_frost", "double_pinyin_flypy"),
            InputMethodSwitchWindow.parseExplicitSchemaIds(
                "patch:\n  schema_list: [ { schema: rime_frost }, { schema: double_pinyin_flypy } ]\n"
            )
        )
        assertEquals(
            listOf("rime_frost"),
            InputMethodSwitchWindow.parseExplicitSchemaIds(
                "patch:\n  schema_list:\n  - schema: rime_frost\n  menu/page_size: 7\n"
            )
        )
        assertEquals(
            listOf("rime_frost"),
            InputMethodSwitchWindow.parseExplicitSchemaIds(
                "patch:\n  schema_list:\n    -\n      schema: rime_frost\n"
            )
        )
    }

    @Test
    fun pickRimeSchemas_reads_shared_dir_and_matches_traditional_name() {
        val rimeDir = tmp.newFolder("user_empty")
        val sharedDir = tmp.newFolder("shared_rime")
        File(sharedDir, "default.yaml").writeText(
            """
            schema_list:
              - schema: luna_pinyin
              - schema: t9
            """.trimIndent()
        )
        File(sharedDir, "luna_pinyin.schema.yaml").writeText("schema:\n  name: 朙月拼音\n")
        File(sharedDir, "t9.schema.yaml").writeText("schema:\n  name: 九键拼音\n")

        val live = listOf(
            InputMethodSwitchWindow.RimeSchemaOption("明月拼音（繁体）", 21),
            InputMethodSwitchWindow.RimeSchemaOption("九键拼音", 22),
            InputMethodSwitchWindow.RimeSchemaOption("雾凇拼音", 23)
        )
        val picked = InputMethodSwitchWindow.pickRimeSchemas(live, rimeDir, sharedDir)
        assertEquals(listOf("luna_pinyin", "t9"), picked.map { it.id })
        assertEquals(listOf(21, 22), picked.map { it.actionId })
    }

    @Test
    fun pickRimeSchemas_handles_dynamic_patch_and_explicit_override_with_include() {
        val dynDir = tmp.newFolder("dyn_patch")
        File(dynDir, "default.custom.yaml").writeText(
            """
            patch:
              schema_list/+:
                - schema: custom_extra
            """.trimIndent()
        )
        val live = listOf(
            InputMethodSwitchWindow.RimeSchemaOption("雾凇拼音", 31),
            InputMethodSwitchWindow.RimeSchemaOption("扩展方案", 32)
        )
        assertEquals(live, InputMethodSwitchWindow.pickRimeSchemas(live, dynDir))

        // 同时写了 __include 和显式 schema_list：以显式 schema_list 为准
        val overrideDir = tmp.newFolder("include_override")
        File(overrideDir, "default.custom.yaml").writeText(
            """
            patch:
              __include: rime_frost_default:/patch
              schema_list:
                - schema: rime_frost
            """.trimIndent()
        )
        File(overrideDir, "rime_frost.schema.yaml").writeText("schema:\n  name: 白霜拼音\n")
        val liveWithFrost = listOf(
            InputMethodSwitchWindow.RimeSchemaOption("白霜拼音", 41),
            InputMethodSwitchWindow.RimeSchemaOption("小鹤双拼", 42)
        )
        val overridden = InputMethodSwitchWindow.pickRimeSchemas(liveWithFrost, overrideDir)
        assertEquals(listOf("白霜拼音"), overridden.map { it.name })
        assertEquals(listOf(41), overridden.map { it.actionId })
    }

    @Test
    fun buildSlidePickerModel_shows_single_enabled_frost_and_keeps_other_languages() {
        val own = listOf(
            InputMethodData("rime", "Rime", false),
            InputMethodData("keyboard-us", "English", false),
            InputMethodData("anthy", "Anthy", false),
            InputMethodData("keyboard-de", "Deutsch", false)
        )
        val frostOnly = listOf(InputMethodSwitchWindow.RimeSchemaOption("白霜拼音", 11, "rime_frost"))
        val model = InputMethodSwitchWindow.buildSlidePickerModel(
            ownEntries = own,
            currentIme = "rime",
            activeRimeSchema = "白霜拼音",
            enabledRimeSchemas = frostOnly,
            formatRimeName = { it },
            formatOtherName = { id, fb ->
                when (id) {
                    "keyboard-us" -> "英语"
                    "anthy" -> "日语"
                    "keyboard-de" -> "德语"
                    else -> fb
                }
            }
        )
        assertEquals(listOf("白霜拼音", "英语", "日语", "德语"), model.items.map { it.displayName })
        assertEquals(0, model.selectedIndex)

        val modelOnJa = InputMethodSwitchWindow.buildSlidePickerModel(
            ownEntries = own,
            currentIme = "anthy",
            activeRimeSchema = "",
            enabledRimeSchemas = frostOnly,
            formatRimeName = { it },
            formatOtherName = { id, fb -> if (id == "anthy") "日语" else fb }
        )
        assertEquals(2, modelOnJa.selectedIndex)
    }

    @Test
    fun resolveEnumerateSwitch_handles_single_and_multi_chinese_without_affecting_other_languages() {
        val frost = InputMethodSwitchWindow.RimeSchemaOption("白霜拼音", 11, "rime_frost")
        val flypy = InputMethodSwitchWindow.RimeSchemaOption("小鹤双拼", 12, "double_pinyin_flypy")
        val t9 = InputMethodSwitchWindow.RimeSchemaOption("九键拼音", 13, "t9")

        // 仅启用中文且只启用 1 个白霜方案：绝不轮换未启用方案，提示添加更多输入法
        assertEquals(
            InputMethodSwitchWindow.SwitchTarget.ShowAddMorePrompt,
            InputMethodSwitchWindow.resolveEnumerateSwitch(
                enabledImes = listOf("rime"),
                currentIme = "rime",
                currentRimeSchema = "白霜拼音",
                lastEngineRimeSchema = "白霜拼音",
                enabledRimeSchemas = listOf(frost)
            )
        )

        // 仅启用中文且启用多个方案：按序轮换已启用中文方案
        assertEquals(
            InputMethodSwitchWindow.SwitchTarget.ActivateRimeSchema(flypy),
            InputMethodSwitchWindow.resolveEnumerateSwitch(
                enabledImes = listOf("rime"),
                currentIme = "rime",
                currentRimeSchema = "白霜拼音",
                lastEngineRimeSchema = "白霜拼音",
                enabledRimeSchemas = listOf(frost, flypy, t9)
            )
        )
        assertEquals(
            InputMethodSwitchWindow.SwitchTarget.ActivateRimeSchema(frost),
            InputMethodSwitchWindow.resolveEnumerateSwitch(
                enabledImes = listOf("rime"),
                currentIme = "rime",
                currentRimeSchema = "九键拼音",
                lastEngineRimeSchema = "九键拼音",
                enabledRimeSchemas = listOf(frost, flypy, t9)
            )
        )

        // 多语言（中/英/日）：非中文切换照常 EnumerateFcitx；切回中文若引擎停在已停用方案则纠偏到已启用白霜
        assertEquals(
            InputMethodSwitchWindow.SwitchTarget.EnumerateFcitx,
            InputMethodSwitchWindow.resolveEnumerateSwitch(
                enabledImes = listOf("rime", "keyboard-us", "anthy"),
                currentIme = "keyboard-us",
                currentRimeSchema = "",
                lastEngineRimeSchema = "小鹤双拼",
                enabledRimeSchemas = listOf(frost)
            )
        )
        assertEquals(
            InputMethodSwitchWindow.SwitchTarget.ActivateRimeSchema(frost),
            InputMethodSwitchWindow.resolveEnumerateSwitch(
                enabledImes = listOf("rime", "keyboard-us", "anthy"),
                currentIme = "anthy",
                currentRimeSchema = "",
                lastEngineRimeSchema = "小鹤双拼",
                enabledRimeSchemas = listOf(frost)
            )
        )
        assertEquals(
            InputMethodSwitchWindow.SwitchTarget.EnumerateFcitx,
            InputMethodSwitchWindow.resolveEnumerateSwitch(
                enabledImes = listOf("rime", "keyboard-us", "anthy"),
                currentIme = "anthy",
                currentRimeSchema = "",
                lastEngineRimeSchema = "白霜拼音",
                enabledRimeSchemas = listOf(frost)
            )
        )
    }

    @Test
    fun resolveLastUsedSwitch_ignores_disabled_chinese_schema_and_keeps_other_languages() {
        val frost = InputMethodSwitchWindow.RimeSchemaOption("白霜拼音", 11, "rime_frost")
        val flypy = InputMethodSwitchWindow.RimeSchemaOption("小鹤双拼", 12, "double_pinyin_flypy")

        // last 是已停用的小鹤双拼，且仅启用中文单方案：绝不切回小鹤双拼
        assertEquals(
            InputMethodSwitchWindow.SwitchTarget.ShowAddMorePrompt,
            InputMethodSwitchWindow.resolveLastUsedSwitch(
                last = ImeRef("rime", "小鹤双拼"),
                enabledImes = listOf("rime"),
                currentIme = "rime",
                currentRimeSchema = "白霜拼音",
                lastEngineRimeSchema = "白霜拼音",
                enabledRimeSchemas = listOf(frost)
            )
        )

        // last 是已停用的小鹤双拼，但启用了英语：忽略已停用方案并轮换到英语
        assertEquals(
            InputMethodSwitchWindow.SwitchTarget.EnumerateFcitx,
            InputMethodSwitchWindow.resolveLastUsedSwitch(
                last = ImeRef("rime", "小鹤双拼"),
                enabledImes = listOf("rime", "keyboard-us"),
                currentIme = "rime",
                currentRimeSchema = "白霜拼音",
                lastEngineRimeSchema = "白霜拼音",
                enabledRimeSchemas = listOf(frost)
            )
        )

        // last 是日语：正常切换日语，不受影响
        assertEquals(
            InputMethodSwitchWindow.SwitchTarget.ActivateIme("anthy"),
            InputMethodSwitchWindow.resolveLastUsedSwitch(
                last = ImeRef("anthy", ""),
                enabledImes = listOf("rime", "keyboard-us", "anthy"),
                currentIme = "rime",
                currentRimeSchema = "白霜拼音",
                lastEngineRimeSchema = "白霜拼音",
                enabledRimeSchemas = listOf(frost)
            )
        )

        // 两个已启用中文方案间正常来回切换
        assertEquals(
            InputMethodSwitchWindow.SwitchTarget.ActivateRimeSchema(flypy),
            InputMethodSwitchWindow.resolveLastUsedSwitch(
                last = ImeRef("rime", "小鹤双拼"),
                enabledImes = listOf("rime", "keyboard-us"),
                currentIme = "rime",
                currentRimeSchema = "白霜拼音",
                lastEngineRimeSchema = "白霜拼音",
                enabledRimeSchemas = listOf(frost, flypy)
            )
        )
    }

    @Test
    fun filterRimeImMenu_keeps_latin_enabled_schemas_and_maintenance_actions() {
        val rimeDir = tmp.newFolder("menu_filter")
        File(rimeDir, "default.custom.yaml").writeText(
            """
            patch:
              schema_list:
                - schema: rime_frost
            """.trimIndent()
        )
        File(rimeDir, "rime_frost.schema.yaml").writeText("schema:\n  name: 白霜拼音\n")

        val menu = arrayOf(
            action(10, name = "fcitx-rime-latin", shortText = "拉丁文模式"),
            action(11, name = "fcitx-rime-schema-rime_frost", shortText = "白霜拼音"),
            action(12, name = "fcitx-rime-schema-double_pinyin_flypy", shortText = "小鹤双拼"),
            action(13, name = "fcitx-rime-schema-t9", shortText = "九键拼音"),
            action(14, name = "fcitx-rime-separator", isSeparator = true),
            action(15, name = "fcitx-rime-deploy", shortText = "部署"),
            action(16, name = "fcitx-rime-sync", shortText = "同步")
        )

        val filtered = InputMethodSwitchWindow.filterRimeImMenu(menu, rimeDir)
        assertEquals(
            listOf("拉丁文模式", "白霜拼音", "", "部署", "同步"),
            filtered.map { it.shortText }
        )
    }
}
