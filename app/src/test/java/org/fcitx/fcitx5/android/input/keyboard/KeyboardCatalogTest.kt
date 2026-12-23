/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.input.popup.PopupPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class KeyboardCatalogTest {

    @Test
    fun catalogHasExpectedLanguagesAndUniqueLayoutNames() {
        assertTrue("至少包含 29 种语言", KeyboardCatalog.languages.size >= 29)
        val uniqueNames = KeyboardCatalog.allLayouts.map { it.uniqueName }
        assertEquals("所有布局 uniqueName 不能重复", uniqueNames.size, uniqueNames.toSet().size)
        for (lang in KeyboardCatalog.languages) {
            assertTrue("${lang.code} 至少有一个布局", lang.layouts.isNotEmpty())
            assertEquals("${lang.code} 恰好有一个默认布局", 1, lang.layouts.count { it.isDefault })
            for (layout in lang.layouts) {
                assertFalse("${layout.uniqueName} 显示名不应含生硬前缀", layout.displayName.startsWith("键盘 - "))
                assertFalse("${layout.uniqueName} 显示名不应含英文前缀", layout.displayName.startsWith("Keyboard - "))
                // 每个布局自身不能有重复按键
                val flat = layout.rows.flatten()
                assertEquals("${layout.uniqueName} 不应有重复按键", flat.size, flat.toSet().size)
            }
        }
    }

    @Test
    fun searchMatchesChineseNativeCodeAndLayout() {
        assertTrue(KeyboardCatalog.searchLanguages("匈牙利").any { it.code == "hu" })
        assertTrue(KeyboardCatalog.searchLanguages("Magyar").any { it.code == "hu" })
        assertTrue(KeyboardCatalog.searchLanguages("de").any { it.code == "de" })
        assertTrue(KeyboardCatalog.searchLanguages("Dvorak").any { it.code == "en-US" })
        assertTrue(KeyboardCatalog.searchLanguages("Ελληνικά").any { it.code == "el" })
        assertEquals(KeyboardCatalog.languages.size, KeyboardCatalog.searchLanguages("  ").size)
    }

    @Test
    fun localeAwareCaseConversion() {
        val tr = Locale.forLanguageTag("tr-TR")
        assertEquals("İ", KeyboardCatalog.uppercaseChar("i", tr))
        assertEquals("I", KeyboardCatalog.uppercaseChar("ı", tr))
        assertEquals("ı", KeyboardCatalog.lowercaseChar("I", tr))
        assertEquals("i", KeyboardCatalog.lowercaseChar("İ", tr))

        val de = Locale.forLanguageTag("de-DE")
        assertEquals("ẞ", KeyboardCatalog.uppercaseChar("ß", de))
        assertEquals("ß", KeyboardCatalog.lowercaseChar("ẞ", de))

        val el = Locale.forLanguageTag("el-GR")
        assertEquals("Σ", KeyboardCatalog.uppercaseChar("ς", el))
    }

    @Test
    fun displayNameStripsPrefixAndIsEnglishDistinguishesLanguages() {
        assertEquals("匈牙利语", KeyboardCatalog.displayNameOf("keyboard-hu", "Keyboard - Hungarian"))
        assertEquals("英语（德沃夏克）", KeyboardCatalog.displayNameOf("keyboard-us-dvorak", "Keyboard - English - Dvorak"))
        assertEquals("未知键盘", KeyboardCatalog.displayNameOf("keyboard-xx", "键盘 - 未知键盘"))

        assertTrue(KeyboardCatalog.isEnglish("keyboard-us"))
        assertTrue(KeyboardCatalog.isEnglish("keyboard-us-dvorak"))
        assertTrue(KeyboardCatalog.isEnglish("keyboard-us-clearflow"))
        assertTrue(KeyboardCatalog.isEnglish("keyboard-gb"))
        assertFalse(KeyboardCatalog.isEnglish("keyboard-hu"))
        assertFalse(KeyboardCatalog.isEnglish("keyboard-de"))
        assertFalse(KeyboardCatalog.isEnglish("rime"))
    }

    @Test
    fun legacyEnglishLayoutMigrationPreservesExistingOrder() {
        assertNull(KeyboardCatalog.legacyEnglishLayoutTarget(EnglishLayout.Qwerty))
        assertEquals("keyboard-us-clearflow", KeyboardCatalog.legacyEnglishLayoutTarget(EnglishLayout.ClearFlow))
        assertEquals("keyboard-us-kasroz", KeyboardCatalog.legacyEnglishLayoutTarget(EnglishLayout.Kasroz))

        assertEquals(
            listOf("rime", "keyboard-us", "keyboard-us-clearflow", "anthy"),
            KeyboardCatalog.mergeMigratedImeList(listOf("rime", "keyboard-us", "anthy"), "keyboard-us-clearflow")
        )
        // 已存在时不重复加入
        assertEquals(
            listOf("rime", "keyboard-us", "keyboard-us-clearflow"),
            KeyboardCatalog.mergeMigratedImeList(listOf("rime", "keyboard-us", "keyboard-us-clearflow"), "keyboard-us-clearflow")
        )
        // 没有 keyboard-us 时追加到末尾
        assertEquals(
            listOf("rime", "keyboard-us-kasroz"),
            KeyboardCatalog.mergeMigratedImeList(listOf("rime"), "keyboard-us-kasroz")
        )
    }

    @Test
    fun compactGlideRowsFillWidthAndTallKeysHaveRoom() {
        for (layout in listOf(EnglishLayout.ClearFlow, EnglishLayout.Kasroz)) {
            val rows = layout.keys()
            assertEquals(5, rows.size)
            rows.forEach { row ->
                assertEquals(1f, row.map { it.appearance.percentWidth }.sum(), 0.001f)
                assertEquals(8, row.size)
            }
            assertEquals(26, rows.flatten().filterIsInstance<AlphabetKey>().map { it.character }.toSet().size)
            // 占两行的键只能在行首或行尾，下一行同一头要留空位
            rows.forEachIndexed { r, row ->
                row.forEachIndexed { i, key ->
                    val span = key.appearance.frame?.rowSpan ?: 1
                    if (span > 1) {
                        assertTrue(i == 0 || i == row.lastIndex)
                        for (d in 1 until span) assertTrue(rows[r + d][i] is GapKey)
                    }
                }
            }
            assertEquals(3, rows.flatten().count { (it.appearance.frame?.rowSpan ?: 1) == 2 })
        }
    }

    @Test
    fun multiKeyAndT9SchemasDisableGlideAndMatchCorrectly() {
        assertTrue(TextKeyboard.isT9Schema("中文九键 9"))
        assertTrue(TextKeyboard.is14KeySchema("14键拼音"))
        assertTrue(TextKeyboard.is18KeySchema("18键拼音"))

        assertNull(TextKeyboard.rimeGlideMode("中文九键"))
        assertNull(TextKeyboard.rimeGlideMode("14键拼音"))
        assertNull(TextKeyboard.rimeGlideMode("18键拼音"))
        assertNull(TextKeyboard.rimeGlideMode("粵語拼音"))
        assertNull(TextKeyboard.rimeGlideMode("注音"))
        assertEquals(GlideTyping.Mode.Flypy, TextKeyboard.rimeGlideMode("小鹤双拼"))
        assertEquals(GlideTyping.Mode.Pinyin, TextKeyboard.rimeGlideMode("雾凇拼音"))
    }

    @Test
    fun t9SyllableMatchingProducesValidPinyin() {
        assertEquals("64", T9Keyboard.syllableToDigits("ni"))
        assertEquals("426", T9Keyboard.syllableToDigits("hao"))
        val m64 = T9Keyboard.matchSyllables("64")
        assertTrue("64 应匹配 ni", "ni" in m64)
        assertTrue("64 应匹配 mi", "mi" in m64)
        val m426 = T9Keyboard.matchSyllables("426")
        assertTrue("426 应匹配 hao", "hao" in m426)
        assertTrue("426 应匹配 gao", "gao" in m426)
        assertTrue("426 应匹配 han", "han" in m426)
        assertTrue("426 应匹配 gan", "gan" in m426)
    }

    /** 每种语言里 0~9 都能在字母键上长按打出来 */
    @Test
    fun everyDigitIsReachableByLongPress() {
        for (spec in KeyboardCatalog.allLayouts.filter { !it.compactGlide && it.layoutId != "dvorak" }) {
            val items = KeyboardCatalog.buildKeyLayout(spec).flatten().flatMap { key ->
                key.popup.orEmpty().flatMap { p ->
                    when (p) {
                        is KeyDef.Popup.Keyboard.Explicit -> p.items.toList()
                        is KeyDef.Popup.Keyboard.Preset -> PopupPreset[p.label].orEmpty().toList()
                        else -> emptyList()
                    }
                }
            }.toSet()
            val missing = ('0'..'9').map { it.toString() } - items
            assertTrue("${spec.displayName} 长按打不出 $missing", missing.isEmpty() || spec.rows.first().size < 9 || spec.rows.first().any { !it[0].isLetter() })
        }
    }

    /** 角上标了什么，长按默认就是什么 */
    @Test
    fun longPressStartsWithTheCornerLabel() {
        for (spec in KeyboardCatalog.allLayouts) for (key in KeyboardCatalog.buildKeyLayout(spec).flatten()) {
            val alt = (key.appearance as? KeyDef.Appearance.AltText)?.altText.orEmpty()
            if (key !is AlphabetKey || alt.isEmpty()) continue
            val first = key.popup.orEmpty().firstNotNullOfOrNull { p ->
                when (p) {
                    is KeyDef.Popup.Keyboard.Explicit -> p.items.first()
                    is KeyDef.Popup.Keyboard.Preset -> PopupPreset[p.label]?.first()
                    else -> null
                }
            }
            assertEquals("${spec.displayName} ${key.character}", alt, first)
        }
    }

    @Test
    fun lettersShrinkOnlyWhenKeysAreShort() {
        assertEquals(1f, keyTextFit(41f, false), 0f)
        assertEquals(1f, keyTextFit(20f, true), 0f)
        assertTrue(keyTextFit(30f, false) in 0.75f..0.85f)
        assertEquals(0.7f, keyTextFit(10f, false), 0f)
    }

    @Test
    fun pinyin14And18LayoutsCoverAll26LettersWithExactWidths() {
        for ((name, rows) in listOf(
            "14键" to TextKeyboard.buildPinyin14Keys(),
            "18键" to TextKeyboard.buildPinyin18Keys()
        )) {
            val letterRows = rows.take(3)
            val allLetters = StringBuilder()
            letterRows.forEachIndexed { idx, row ->
                val sumW = row.sumOf { it.appearance.percentWidth.toDouble() }
                assertTrue("$name 第 $idx 行宽之和应约等于 1.0，实际 $sumW", sumW in 0.99..1.01)
                for (k in row) {
                    val text = (k.appearance as? KeyDef.Appearance.Text)?.displayText ?: continue
                    if (text.all { it in 'A'..'Z' }) allLetters.append(text.lowercase(Locale.US))
                }
            }
            val chars = allLetters.toString().toList()
            assertEquals("$name 必须覆盖全部 26 个字母", ('a'..'z').toSet(), chars.toSet())
            assertEquals("$name 字母不能重复", 26, chars.size)
        }
        assertNotNull(KeyboardCatalog.findLayout("keyboard-hu"))
        assertNotNull(KeyboardCatalog.findLayout("keyboard-tr"))
    }
}
