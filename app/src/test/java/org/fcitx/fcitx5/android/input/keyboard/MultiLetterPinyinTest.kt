/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.input.preedit.PreeditEdit
import org.fcitx.fcitx5.android.ui.common.SettingNotes
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsCategory
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsSearchCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 14 键 / 18 键左侧选拼音：映射完整性、音节匹配、锁定状态机、左右布局兼容、九键确认键不变与设置搜索 */
class MultiLetterPinyinTest {

    @Test
    fun `14键与18键覆盖全部26字母且代表键数量正确`() {
        val k14 = MultiLetterPinyin.Schema.Keys14
        val k18 = MultiLetterPinyin.Schema.Keys18
        assertEquals(14, k14.representativeKeys.size)
        assertEquals(18, k18.representativeKeys.size)
        assertEquals(('a'..'z').toSet(), k14.rows.flatten().flatMap { it.toList() }.toSet())
        assertEquals(('a'..'z').toSet(), k18.rows.flatten().flatMap { it.toList() }.toSet())

        // 抽样校验关键合键字母映射
        assertEquals("bu", k14.encode("ni"))
        assertEquals("bu", k14.encode("bu"))
        assertEquals("gao", k14.encode("hao"))
        assertEquals("bi", k18.encode("ni"))
        assertEquals("hai", k18.encode("hao"))
        assertEquals("hai", k18.encode("hai"))
    }

    @Test
    fun `14键与18键音节匹配优先长音节并去重`() {
        val k14 = MultiLetterPinyin.Schema.Keys14
        // 14 键：b(BN) + u(UI) + g(GH) + a(AS) + o(OP) -> 开头可切 bi/bu/ni/nu
        val m14 = k14.matchSyllables("bugao")
        assertTrue(m14.containsAll(listOf("bi", "bu", "ni", "nu")))

        // 14 键：guab 应优先给出 4 字母 guan/huan，再给出 2 字母 gu/hu
        val long14 = k14.matchSyllables("guab")
        assertTrue(long14.indexOf("huan") in 0 until long14.indexOf("hu"))
        assertTrue(long14.indexOf("guan") in 0 until long14.indexOf("gu"))

        // 18 键：h(H) + a(A) + i(IO) -> 优先 3 字母 hai/hao，再 2 字母 ha
        val m18 = MultiLetterPinyin.Schema.Keys18.matchSyllables("hai")
        assertEquals(listOf("hai", "hao", "ha"), m18)
        assertEquals(m18.distinct(), m18)
    }

    @Test
    fun `默认关闭左侧栏时14与18键布局保持原样`() {
        val plain14 = MultiLetterPinyin.buildLayout(MultiLetterPinyin.Schema.Keys14, withStrip = false)
        assertEquals(4, plain14.size)
        assertTrue(plain14[0].none { it is MultiLetterPinyin.StripSpacerKey })
        assertTrue(plain14[2].first() is CapsKey)
        assertTrue(plain14[2].last() is BackspaceKey)
        assertEquals(5, plain14[0].size)
        assertEquals(5, plain14[1].size)
        assertEquals(6, plain14[2].size)

        val plain18 = MultiLetterPinyin.buildLayout(MultiLetterPinyin.Schema.Keys18, withStrip = false)
        assertEquals(4, plain18.size)
        assertTrue(plain18[0].none { it is MultiLetterPinyin.StripSpacerKey })
        assertTrue(plain18[2].first() is CapsKey)
        assertTrue(plain18[2].last() is BackspaceKey)
        assertEquals(7, plain18[0].size)
        assertEquals(6, plain18[1].size)
        assertEquals(7, plain18[2].size)
    }

    @Test
    fun `开启左侧栏时前三行左侧占位且与底排左右布局兼容`() {
        for (schema in MultiLetterPinyin.Schema.entries) {
            val layout = MultiLetterPinyin.buildLayout(schema, withStrip = true)
            assertEquals(4, layout.size)
            for (r in 0..2) {
                val first = layout[r].first()
                assertTrue("第 $r 行首键应为左侧占位", first is MultiLetterPinyin.StripSpacerKey)
                assertEquals(MultiLetterPinyin.STRIP_WIDTH, first.appearance.percentWidth, 0f)
                // 所有多字母键使用 0f 平分剩余宽度
                val letterKeys = layout[r].drop(1).filter { it !is BackspaceKey }
                assertTrue(letterKeys.all { it.appearance.percentWidth == 0f })
            }
            assertTrue(layout[2].last() is BackspaceKey)
            assertTrue(layout[3].last() is ReturnKey)

            // 兼容底排左右配置：拆分符号/数字键 + 地球键靠右
            val arranged = BottomRow.apply(layout, BottomRow.Options(split = true, langRight = true))
            val bottom = arranged.last()
            assertTrue(bottom[0] is LayoutSwitchKey && bottom[1] is LayoutSwitchKey)
            assertTrue(bottom[bottom.size - 2] is LanguageKey)
            assertTrue(bottom.last() is ReturnKey)
            // 前三行不受底排重排影响
            assertEquals(layout.dropLast(1), arranged.dropLast(1))

            // 兼容用户自定义字母底排顺序
            val custom = BottomRow.apply(layout, BottomRow.Options(order = BottomRow.centered(showLang = true)))
            assertTrue(custom.last().any { it is SpaceKey })
            assertTrue(custom.last().last() is ReturnKey)
        }
    }

    @Test
    fun `九键确认键保持不变`() {
        val t9 = T9Keyboard.Layout
        assertEquals(4, t9.size)
        assertTrue(t9[2].last() is ReturnKey)
        assertEquals(0.15f, t9[2].last().appearance.percentWidth, 0f)
        assertTrue(t9[3].none { it is ReturnKey })
    }

    @Test
    fun `状态机支持连续锁定音节与退格和上屏清空`() {
        val state = MultiLetterStripState(MultiLetterPinyin.Schema.Keys14)
        state.onCompositionState(true)
        for (c in "bugao") {
            assertTrue(state.onKey(KeyAction.FcitxKeyAction(c.toString())))
        }
        assertEquals("bugao", state.pending)
        assertTrue("ni" in state.currentSyllables())

        // 点选第一个音节 "ni"：发送代表码 "bu'gao" + 精确拼音 "ni"，剩余未锁定为 "gao"
        val firstPick = state.pickSyllable("ni")
        assertEquals(PreeditEdit.pinTail(5, "bu'gao", "ni"), firstPick)
        assertEquals("gao", state.pending)
        assertTrue("hao" in state.currentSyllables())

        // 再点选第二个音节 "hao"：发送代表码 "gao" + 精确拼音 "hao"，未锁定缓冲清空
        val secondPick = state.pickSyllable("hao")
        assertEquals(PreeditEdit.pinTail(3, "gao", "hao"), secondPick)
        assertEquals("", state.pending)
        assertTrue(state.currentSyllables().isEmpty())

        // 输入后再退格应正确回退缓冲
        state.onKey(KeyAction.FcitxKeyAction("b"))
        state.onKey(KeyAction.FcitxKeyAction("u"))
        assertEquals("bu", state.pending)
        state.onKey(KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_BackSpace)))
        assertEquals("b", state.pending)

        // 结束组字（上屏）后清空缓冲，防止误删已上屏文字
        assertTrue(state.onCompositionState(false))
        assertEquals("", state.pending)
        assertNull(state.pickSyllable("ni"))
    }

    @Test
    fun `状态机支持点击拼音栏回改前面音节及缩短拆分`() {
        val state = MultiLetterStripState(MultiLetterPinyin.Schema.Keys14)
        state.onCompositionState(true)
        for (c in "bugao") state.onKey(KeyAction.FcitxKeyAction(c.toString()))

        // 点击顶部拼音栏 "ni hao" 的第一个音节 "ni"
        val syl = PreeditEdit.syllableAt("ni hao", 1)
        assertNotNull(syl)
        assertEquals(syl, state.editSyllable(syl))
        assertTrue("bu" in state.currentSyllables())

        // 改选为 "bu"，应发出 pinAt(0, "bu", "bu")，且剩余未锁定保留后面的 "gao"
        val replace = state.pickSyllable("bu")
        assertEquals(PreeditEdit.pinAt(0, "bu", "bu"), replace)
        assertNull(state.editing)
        assertEquals("gao", state.pending)

        // 拆分缩短末音节：把 4 字母 "huan" 改选为 2 字母 "hu"，余下 2 字母代表码 "ab" 回到未锁定缓冲
        state.reset()
        state.onCompositionState(true)
        val lastSyl = PreeditEdit.syllableAt("ni huan", 4)!!
        state.editSyllable(lastSyl)
        val split = state.pickSyllable("hu")
        assertEquals(PreeditEdit.pinAt(3, "gu'ab", "hu"), split)
        assertEquals("ab", state.pending)
        assertTrue("an" in state.currentSyllables())
    }

    @Test
    fun `英文输入态不累计拼音缓冲且不在组字中时拒绝锁定`() {
        val state = MultiLetterStripState(MultiLetterPinyin.Schema.Keys18)
        state.onCompositionState(true)
        assertFalse(state.onKey(KeyAction.FcitxKeyAction("b"), trackLetters = false))
        assertEquals("", state.pending)

        // 非组字态点选左侧音节不发送键值并清空过期缓冲
        state.onCompositionState(false)
        state.onKey(KeyAction.FcitxKeyAction("b"))
        state.onKey(KeyAction.FcitxKeyAction("i"))
        assertNull(state.pickSyllable("ni"))
        assertEquals("", state.pending)
    }

    @Test
    fun `新增开关已接入设置说明与设置搜索目录`() {
        val key = "ifb_multi_letter_pinyin_strip"
        assertNotNull(SettingNotes.notes[key])
        val item = SettingsSearchCatalog.allItems.firstOrNull { it.targetKey == key }
        assertNotNull("设置搜索目录应包含 $key", item)
        assertEquals(SettingsCategory.Keys, item!!.category)
        assertTrue(item.searchBlob.contains("14键"))
        assertTrue(item.searchBlob.contains("18键"))
        assertTrue(item.searchBlob.contains("左侧"))
        assertTrue(item.searchBlob.contains("拼音"))
    }

    @Test
    fun `Lua脚本具备14与18键音节锁定与真实候选筛选协议`() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "ifboard/data/lua").isDirectory } ?: return
        val caret = File(root, "ifboard/data/lua/ifb_caret.lua").readText()
        val spell = File(root, "ifboard/data/lua/ifb_spell.lua").readText()

        assertTrue(caret.contains("PIN_PROP = \"ifb_pins\""))
        assertTrue(caret.contains("op == 5"))
        assertTrue(caret.contains("op == 6"))
        assertTrue(caret.contains("refresh_non_confirmed_composition"))
        assertTrue(caret.contains("commit_notifier"))

        assertTrue(spell.contains("PIN_PROP = \"ifb_pins\""))
        assertTrue(spell.contains("matches_pins"))
        assertTrue(spell.contains("filter_pinned"))
    }
}
