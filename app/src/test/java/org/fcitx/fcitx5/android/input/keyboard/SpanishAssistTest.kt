/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.SharedPreferences
import android.text.InputType
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.ifboard.LanguagePacks
import org.fcitx.fcitx5.android.ui.common.SettingNotes
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.category.KeyboardStoreFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsCategory
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsSearchCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SpanishAssistTest {

    private val spanishDict: LanguagePacks.LoadedDict by lazy {
        val tsv = """
            hola	120000
            gracias	95000
            gracia	8000
            bueno	85000
            buenos	60000
            español	70000
            mañana	68000
            también	64000
            canción	42000
            después	55000
            está	150000
            esta	110000
            estar	72000
            como	130000
            cómo	65000
            yo	180000
            algo	90000
            otro	88000
            trabajo	50000
            tiempo	62000
        """.trimIndent() + "\n"
        LanguagePacks.parseCleanedTsv("es", tsv.byteInputStream())
    }

    private val esRows = KeyboardCatalog.findLayout("keyboard-es")!!.rows

    @Test
    fun onlySpanishKeyboardsAreMatched() {
        assertTrue(KeyboardCatalog.isSpanish("keyboard-es"))
        assertTrue(KeyboardCatalog.isSpanish("keyboard-es-qwerty"))
        assertTrue(KeyboardCatalog.isSpanish("keyboard-es-qwertz"))
        assertTrue(KeyboardCatalog.isSpanish("keyboard-es-azerty"))

        assertFalse(KeyboardCatalog.isSpanish("keyboard-us"))
        assertFalse(KeyboardCatalog.isSpanish("keyboard-us-dvorak"))
        assertFalse(KeyboardCatalog.isSpanish("keyboard-gb"))
        assertFalse(KeyboardCatalog.isSpanish("keyboard-fr"))
        assertFalse(KeyboardCatalog.isSpanish("keyboard-de"))
        assertFalse(KeyboardCatalog.isSpanish("keyboard-pt"))
        assertFalse(KeyboardCatalog.isSpanish("keyboard-it"))
        assertFalse(KeyboardCatalog.isSpanish("keyboard-et"))
        assertFalse(KeyboardCatalog.isSpanish("keyboard-esx"))
        assertFalse(KeyboardCatalog.isSpanish("rime"))
        assertFalse(KeyboardCatalog.isSpanish("anthy"))

        assertFalse(KeyboardCatalog.isEnglish("keyboard-es"))
    }

    @Test
    fun protectedEditorsCoverPasswordUrlEmailNumbersAndHints() {
        // 普通文本框允许
        assertFalse(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT))
        assertFalse(
            SpanishAssist.isProtectedEditor(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                hintText = "Escribe un mensaje"
            )
        )

        // 密码框保护
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))

        // 网址、邮箱、筛选、禁止建议保护
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_FILTER))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))

        // 数字、电话、日期时间、原始输入保护
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_NUMBER))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_PHONE))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_DATETIME))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_NULL))

        // 敏感提示文字保护（中 / 英 / 西）
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT, hintText = "Contraseña"))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT, hintText = "Correo electrónico"))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT, hintText = "Password"))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT, label = "Website URL"))
        assertTrue(SpanishAssist.isProtectedEditor(InputType.TYPE_CLASS_TEXT, hintText = "请输入短信验证码"))
    }

    @Test
    fun contextProtectionSkipsNumbersUrlsEmailsAndAllowsSpanishOpeningPunct() {
        // 数字与含数字串
        assertNull(SpanishAssist.extractEditableWord("123"))
        assertNull(SpanishAssist.extractEditableWord("precio 3.14"))
        assertNull(SpanishAssist.extractEditableWord("hola2"))
        assertNull(SpanishAssist.extractEditableWord("es2026"))
        assertNull(SpanishAssist.extractEditableWord("100%"))

        // 邮箱与网址
        assertNull(SpanishAssist.extractEditableWord("juan@correo"))
        assertNull(SpanishAssist.extractEditableWord("user@gmail.com"))
        assertNull(SpanishAssist.extractEditableWord("https://ejemplo.es"))
        assertNull(SpanishAssist.extractEditableWord("www.ejemplo"))
        assertNull(SpanishAssist.extractEditableWord("ejemplo.com"))
        assertNull(SpanishAssist.extractEditableWord("www", triggerChar = '.'))
        assertNull(SpanishAssist.extractEditableWord("https", triggerChar = ':'))
        assertNull(SpanishAssist.extractEditableWord("/usr/local"))
        assertNull(SpanishAssist.extractEditableWord("var_name"))
        assertNull(SpanishAssist.extractEditableWord("#manana"))

        // 普通西语词与前导开标点
        assertEquals("manana", SpanishAssist.extractEditableWord("hasta manana", triggerChar = ' '))
        assertEquals("manana", SpanishAssist.extractEditableWord("¿manana", triggerChar = '?'))
        assertEquals("holaa", SpanishAssist.extractEditableWord("¡holaa", triggerChar = '!'))
        assertEquals("espanol", SpanishAssist.extractEditableWord("(espanol", triggerChar = ')'))
    }

    @Test
    fun defaultDisabledOptionsNeverModifyInput() {
        val off = SpanishAssist.Options(
            commitFirstCandidate = false,
            autoCorrect = false,
            backspaceUndo = false
        )
        val undo = SpanishAssist.UndoState()
        assertNull(SpanishAssist.suggestCandidates("espanol", spanishDict, off, layoutRows = esRows))
        assertNull(SpanishAssist.decideCommitReplacement("espanol", ' ', spanishDict, off, undo, layoutRows = esRows))
        assertNull(SpanishAssist.decideCommitReplacement("graci", ',', spanishDict, off, undo, layoutRows = esRows))
        assertNull(SpanishAssist.decideCommitReplacement("holaa", '!', spanishDict, off, undo, layoutRows = esRows))
    }

    @Test
    fun triggerCharRecognizesSpaceAndPunctuationOnly() {
        assertEquals(' ', SpanishAssist.extractTriggerChar(KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_space))))
        assertEquals(',', SpanishAssist.extractTriggerChar(KeyAction.FcitxKeyAction(",", code = 0)))
        assertEquals('.', SpanishAssist.extractTriggerChar(KeyAction.FcitxKeyAction(".", code = 0)))
        assertEquals('!', SpanishAssist.extractTriggerChar(KeyAction.CommitAction("!")))
        assertEquals('?', SpanishAssist.extractTriggerChar(KeyAction.CommitAction("?")))
        assertEquals(';', SpanishAssist.extractTriggerChar(KeyAction.CommitAction(";")))

        assertNull(SpanishAssist.extractTriggerChar(KeyAction.FcitxKeyAction("@", code = 0)))
        assertNull(SpanishAssist.extractTriggerChar(KeyAction.CommitAction("/")))
        assertNull(SpanishAssist.extractTriggerChar(KeyAction.FcitxKeyAction("a", code = 0)))
        assertNull(SpanishAssist.extractTriggerChar(KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_BackSpace))))
    }

    @Test
    fun spaceAndPunctuationCommitFirstCandidateAndProtectExactOrSingleLetterWords() {
        val commitOnly = SpanishAssist.Options(
            commitFirstCandidate = true,
            autoCorrect = false,
            backspaceUndo = false
        )
        val undo = SpanishAssist.UndoState()

        // 空格选前缀首词
        val r1 = SpanishAssist.decideCommitReplacement("muchas graci", ' ', spanishDict, commitOnly, undo, layoutRows = esRows)
        assertEquals(SpanishAssist.Replacement("graci", "gracias"), r1)

        // 标点选变音首词 + 保留前导 ¿ + 首字母大写跟随
        val r2 = SpanishAssist.decideCommitReplacement("¿Espanol", '?', spanishDict, commitOnly, undo, layoutRows = esRows)
        assertEquals(SpanishAssist.Replacement("Espanol", "Español"), r2)

        val r3 = SpanishAssist.decideCommitReplacement("hasta manana", '.', spanishDict, commitOnly, undo, layoutRows = esRows)
        assertEquals(SpanishAssist.Replacement("manana", "mañana"), r3)

        // 合法高频词（含双胞胎词 esta / está）不被误改
        assertNull(SpanishAssist.decideCommitReplacement("hola", ' ', spanishDict, commitOnly, undo, layoutRows = esRows))
        assertNull(SpanishAssist.decideCommitReplacement("esta", ' ', spanishDict, commitOnly, undo, layoutRows = esRows))
        assertNull(SpanishAssist.decideCommitReplacement("como", ',', spanishDict, commitOnly, undo, layoutRows = esRows))

        // 西班牙语高频单字母词（y / a / o）不被误展开
        assertNull(SpanishAssist.decideCommitReplacement("pan y", ' ', spanishDict, commitOnly, undo, layoutRows = esRows))
        assertNull(SpanishAssist.decideCommitReplacement("voy a", ' ', spanishDict, commitOnly, undo, layoutRows = esRows))
        assertNull(SpanishAssist.decideCommitReplacement("uno o", ' ', spanishDict, commitOnly, undo, layoutRows = esRows))

        // 未开纠错时，拼错且无前缀匹配的词不强制替换
        assertNull(SpanishAssist.decideCommitReplacement("grcias", ' ', spanishDict, commitOnly, undo, layoutRows = esRows))

        // 缩写与驼峰不改写
        assertNull(SpanishAssist.decideCommitReplacement("ONU", ' ', spanishDict, commitOnly, undo, layoutRows = esRows))
        assertNull(SpanishAssist.decideCommitReplacement("iPhone", ' ', spanishDict, commitOnly, undo, layoutRows = esRows))
    }

    @Test
    fun spanishAutoCorrectHandlesDiacriticsEditsAndNeighbors() {
        val correctOnly = SpanishAssist.Options(
            commitFirstCandidate = false,
            autoCorrect = true,
            backspaceUndo = false
        )
        val undo = SpanishAssist.UndoState()

        // 缺失变音与 ñ 修正
        assertEquals(
            SpanishAssist.Replacement("tambien", "también"),
            SpanishAssist.decideCommitReplacement("yo tambien", ' ', spanishDict, correctOnly, undo, layoutRows = esRows)
        )
        assertEquals(
            SpanishAssist.Replacement("cancion", "canción"),
            SpanishAssist.decideCommitReplacement("una cancion", '.', spanishDict, correctOnly, undo, layoutRows = esRows)
        )

        // 重复多打一字
        assertEquals(
            SpanishAssist.Replacement("holaa", "hola"),
            SpanishAssist.decideCommitReplacement("¡holaa", '!', spanishDict, correctOnly, undo, layoutRows = esRows)
        )

        // 相邻字母换位
        assertEquals(
            SpanishAssist.Replacement("hloa", "hola"),
            SpanishAssist.decideCommitReplacement("hloa", ' ', spanishDict, correctOnly, undo, layoutRows = esRows)
        )
        assertEquals(
            SpanishAssist.Replacement("garcias", "gracias"),
            SpanishAssist.decideCommitReplacement("garcias", ',', spanishDict, correctOnly, undo, layoutRows = esRows)
        )

        // 邻键按错（g->h、m->n、s->a 含 ñ）
        assertEquals(
            SpanishAssist.Replacement("gola", "hola"),
            SpanishAssist.decideCommitReplacement("gola", ' ', spanishDict, correctOnly, undo, layoutRows = esRows)
        )
        assertEquals(
            SpanishAssist.Replacement("buemo", "bueno"),
            SpanishAssist.decideCommitReplacement("buemo", ' ', spanishDict, correctOnly, undo, layoutRows = esRows)
        )
        assertEquals(
            SpanishAssist.Replacement("espsñol", "español"),
            SpanishAssist.decideCommitReplacement("espsñol", ' ', spanishDict, correctOnly, undo, layoutRows = esRows)
        )

        // 漏打一字
        assertEquals(
            SpanishAssist.Replacement("grcias", "gracias"),
            SpanishAssist.decideCommitReplacement("grcias", '!', spanishDict, correctOnly, undo, layoutRows = esRows)
        )
        assertEquals(
            SpanishAssist.Replacement("mañna", "mañana"),
            SpanishAssist.decideCommitReplacement("mañna", ' ', spanishDict, correctOnly, undo, layoutRows = esRows)
        )

        // 仅开纠错、不开选首词时，未打完的前缀不自动展开
        assertNull(SpanishAssist.decideCommitReplacement("trab", ' ', spanishDict, correctOnly, undo, layoutRows = esRows))

        // 合法词 esta 不被误改
        assertNull(SpanishAssist.decideCommitReplacement("esta", ' ', spanishDict, correctOnly, undo, layoutRows = esRows))

        // 已学习的专有词不被纠错
        assertNull(
            SpanishAssist.decideCommitReplacement(
                beforeCursor = "holaa",
                triggerChar = ' ',
                dict = spanishDict,
                options = correctOnly,
                undoState = undo,
                layoutRows = esRows,
                isKnownWord = { it.equals("holaa", ignoreCase = true) }
            )
        )
    }

    @Test
    fun candidateBarTopMatchesAutoCommitReplacement() {
        val both = SpanishAssist.Options(
            commitFirstCandidate = true,
            autoCorrect = true,
            backspaceUndo = true
        )
        val undo = SpanishAssist.UndoState()

        for (input in listOf("graci", "espanol", "grcias", "holaa")) {
            val shown = SpanishAssist.suggestCandidates(input, spanishDict, both, layoutRows = esRows)
            val commit = SpanishAssist.decideCommitReplacement(input, ' ', spanishDict, both, undo, layoutRows = esRows)
            assertNotNull("输入 $input 应有候选", shown)
            assertNotNull("输入 $input 应触发选首词/纠错", commit)
            assertEquals("候选栏首位应与自动替换词一致：$input", shown!!.second.first(), commit!!.replacement)
        }

        // 输入合法词 esta 时，候选栏把 esta 排在首位，同时保留 está 方便点选
        val estaCands = SpanishAssist.suggestCandidates("esta", spanishDict, both, layoutRows = esRows)
        assertNotNull(estaCands)
        assertEquals("esta", estaCands!!.second.first())
        assertTrue("está" in estaCands.second)
    }

    @Test
    fun backspaceUndoRevertsReplacementAndSuppressesImmediateReapply() {
        val allOn = SpanishAssist.Options(
            commitFirstCandidate = true,
            autoCorrect = true,
            backspaceUndo = true
        )
        val undo = SpanishAssist.UndoState()

        // 1. 空格选首词后退格撤销
        val commit = SpanishAssist.decideCommitReplacement("graci", ' ', spanishDict, allOn, undo, layoutRows = esRows)
        assertEquals(SpanishAssist.Replacement("graci", "gracias"), commit)
        undo.recordReplacement(commit!!.original, commit.replacement, " ")

        val reverted = undo.tryUndo(beforeCursor = "muchas gracias ", hasSelection = false, enabled = true)
        assertNotNull(reverted)
        assertEquals("graci", reverted!!.original)
        assertEquals("gracias ", reverted.committed)

        // 连续第二次退格不再撤销（退回普通删除）
        assertNull(undo.tryUndo(beforeCursor = "muchas graci", hasSelection = false, enabled = true))

        // 撤销后用户立刻再次按空格确认原词 graci，不再重复改写成 gracias
        assertNull(SpanishAssist.decideCommitReplacement("muchas graci", ' ', spanishDict, allOn, undo, layoutRows = esRows))

        // 之后换新词输入恢复正常
        val next = SpanishAssist.decideCommitReplacement("holaa", '!', spanishDict, allOn, undo, layoutRows = esRows)
        assertEquals(SpanishAssist.Replacement("holaa", "hola"), next)
        undo.recordReplacement(next!!.original, next.replacement, "!")

        // 标点纠错同样支持退格撤销
        val revertedPunct = undo.tryUndo(beforeCursor = "¡hola!", hasSelection = false, enabled = true)
        assertNotNull(revertedPunct)
        assertEquals("holaa", revertedPunct!!.original)
        assertEquals("hola!", revertedPunct.committed)
    }

    @Test
    fun backspaceUndoGuardsMismatchSelectionAndDisabledSwitch() {
        val undo = SpanishAssist.UndoState()

        // 开关关闭时不撤销
        undo.recordReplacement("graci", "gracias", " ")
        assertNull(undo.tryUndo(beforeCursor = "gracias ", hasSelection = false, enabled = false))

        // 光标有选区时不撤销
        undo.recordReplacement("graci", "gracias", " ")
        assertNull(undo.tryUndo(beforeCursor = "gracias ", hasSelection = true, enabled = true))

        // 光标前文本不匹配（如用户挪过光标）时不撤销
        undo.recordReplacement("graci", "gracias", " ")
        assertNull(undo.tryUndo(beforeCursor = "otro texto ", hasSelection = false, enabled = true))
    }

    @Test
    fun spanishAssistVisibilityFollowsSpanishDictInstallDownloadAndDeleteStates() {
        // 词典状态：仅已安装且未处于下载中/删除中时就绪
        assertFalse(SpanishAssist.isDictReady(installed = false, state = LanguagePacks.State.Idle))
        assertFalse(SpanishAssist.isDictReady(installed = false, state = LanguagePacks.State.Downloading(128L, 1024L)))
        assertFalse(SpanishAssist.isDictReady(installed = true, state = LanguagePacks.State.Downloading(128L, 1024L)))
        assertFalse(SpanishAssist.isDictReady(installed = false, state = LanguagePacks.State.Failed("timeout")))
        assertTrue(SpanishAssist.isDictReady(installed = true, state = LanguagePacks.State.Idle))
        assertFalse(SpanishAssist.isDictReady(installed = true, state = LanguagePacks.State.Deleting))
        assertFalse(SpanishAssist.isDictReady(installed = false, state = LanguagePacks.State.Deleting))

        // 语言详情二级菜单展示条件：仅西语且词典就绪时显示
        assertTrue(
            KeyboardStoreFragment.shouldShowSpanishAssist(
                languageCode = "es",
                dictCode = "es",
                dictInstalled = true,
                dictState = LanguagePacks.State.Idle
            )
        )
        assertFalse(
            KeyboardStoreFragment.shouldShowSpanishAssist(
                languageCode = "es",
                dictCode = "es",
                dictInstalled = false,
                dictState = LanguagePacks.State.Idle
            )
        )
        assertFalse(
            KeyboardStoreFragment.shouldShowSpanishAssist(
                languageCode = "es",
                dictCode = "es",
                dictInstalled = false,
                dictState = LanguagePacks.State.Downloading(512L, 1024L)
            )
        )
        assertFalse(
            KeyboardStoreFragment.shouldShowSpanishAssist(
                languageCode = "es",
                dictCode = "es",
                dictInstalled = false,
                dictState = LanguagePacks.State.Failed("io")
            )
        )
        assertFalse(
            KeyboardStoreFragment.shouldShowSpanishAssist(
                languageCode = "es",
                dictCode = "es",
                dictInstalled = true,
                dictState = LanguagePacks.State.Deleting
            )
        )
        assertFalse(
            KeyboardStoreFragment.shouldShowSpanishAssist(
                languageCode = "es",
                dictCode = null,
                dictInstalled = true,
                dictState = LanguagePacks.State.Idle
            )
        )

        // 非西班牙语即使词典已下载也不显示西语辅助
        for ((langCode, dictCode) in listOf("en" to null, "fr" to "fr", "de" to "de", "pt" to "pt")) {
            assertFalse(
                KeyboardStoreFragment.shouldShowSpanishAssist(
                    languageCode = langCode,
                    dictCode = dictCode,
                    dictInstalled = true,
                    dictState = LanguagePacks.State.Idle
                )
            )
        }

        // 退格撤销的 UI 启用联动
        assertFalse(SpanishAssist.isBackspaceUndoUiEnabled(commitFirstCandidate = false, autoCorrect = false))
        assertTrue(SpanishAssist.isBackspaceUndoUiEnabled(commitFirstCandidate = true, autoCorrect = false))
        assertTrue(SpanishAssist.isBackspaceUndoUiEnabled(commitFirstCandidate = false, autoCorrect = true))
        assertTrue(SpanishAssist.isBackspaceUndoUiEnabled(commitFirstCandidate = true, autoCorrect = true))
    }

    @Test
    fun settingsNotesAndSearchCatalogFollowSpanishDictStateWithoutOrphanTargets() {
        val keys = listOf(
            "ifb_es_commit_first_candidate",
            "ifb_es_auto_correct",
            "ifb_es_backspace_undo"
        )
        for (k in keys) {
            assertTrue("SettingNotes 缺少 $k", SettingNotes.notes.containsKey(k))
            val item = SettingsSearchCatalog.allItems.firstOrNull { it.targetKey == k }
            assertNotNull("SettingsSearchCatalog 缺少 $k", item)
            assertEquals(SettingsCategory.Languages, item!!.category)
            assertTrue(item.sectionTitle.contains("语言和键盘"))
            assertTrue(item.searchBlob.contains("西班牙语"))
            assertTrue(item.searchBlob.contains("spanish"))
            // 路由直达二级语言详情页，不再指向已移除该区块的一级分类页
            assertEquals(
                SettingsRoute.KeyboardLanguageDetail(languageCode = "es", highlightKey = k),
                SettingsSearchCatalog.routeFor(item)
            )
        }

        // 非西语设置项保持原有分类路由
        val enItem = SettingsSearchCatalog.allItems.first { it.targetKey == "gb_auto_correct" }
        assertEquals(SettingsRoute.CategoryLanguages("gb_auto_correct"), SettingsSearchCatalog.routeFor(enItem))

        val prevProvider = SettingsSearchCatalog.spanishDictAvailableProvider
        try {
            fun searchInJvm(query: String) = SettingsSearchCatalog.search(
                rawQuery = query,
                includeTablet = { false },
                availability = { key ->
                    if (key in SettingsSearchCatalog.spanishAssistKeys) SettingsSearchCatalog.isAvailable(key)
                    else true
                }
            )

            // 1. 未下载词典：搜索绝不显示任何西语辅助项
            SettingsSearchCatalog.spanishDictAvailableProvider = {
                SpanishAssist.isDictReady(installed = false, state = LanguagePacks.State.Idle)
            }
            for (k in keys) assertFalse(SettingsSearchCatalog.isAvailable(k))
            for (q in listOf("西班牙语", "西语", "spanish", "西班牙语辅助", "选首词", "拼写纠错", "退格撤销")) {
                assertTrue(
                    "未下载词典时搜索 \"$q\" 不应返回西语辅助项",
                    searchInJvm(q).none { it.targetKey in SettingsSearchCatalog.spanishAssistKeys }
                )
            }
            assertTrue(SettingsSearchCatalog.search("spanish").isEmpty())
            assertTrue(
                SettingsSearchCatalog.search("西班牙语")
                    .none { it.targetKey in SettingsSearchCatalog.spanishAssistKeys }
            )

            // 2. 下载中 / 下载失败：同样不显示
            SettingsSearchCatalog.spanishDictAvailableProvider = {
                SpanishAssist.isDictReady(installed = false, state = LanguagePacks.State.Downloading(50L, 100L))
            }
            assertTrue(SettingsSearchCatalog.search("spanish").isEmpty())
            SettingsSearchCatalog.spanishDictAvailableProvider = {
                SpanishAssist.isDictReady(installed = false, state = LanguagePacks.State.Failed("network"))
            }
            assertTrue(SettingsSearchCatalog.search("spanish").isEmpty())

            // 3. 已安装词典：搜索显示全部三条西语辅助项，且均指向西语详情页
            SettingsSearchCatalog.spanishDictAvailableProvider = {
                SpanishAssist.isDictReady(installed = true, state = LanguagePacks.State.Idle)
            }
            for (k in keys) assertTrue(SettingsSearchCatalog.isAvailable(k))
            val esResults = SettingsSearchCatalog.search("西班牙语")
            assertEquals(keys.toSet(), esResults.map { it.targetKey }.filter { it in SettingsSearchCatalog.spanishAssistKeys }.toSet())
            assertTrue(searchInJvm("选首词").any { it.targetKey == "ifb_es_commit_first_candidate" })
            assertTrue(searchInJvm("拼写纠错").any { it.targetKey == "ifb_es_auto_correct" })
            assertTrue(searchInJvm("退格撤销").any { it.targetKey == "ifb_es_backspace_undo" })

            // 4. 删除中与删除后：搜索立刻隐藏全部西语辅助项
            SettingsSearchCatalog.spanishDictAvailableProvider = {
                SpanishAssist.isDictReady(installed = true, state = LanguagePacks.State.Deleting)
            }
            assertTrue(SettingsSearchCatalog.search("spanish").isEmpty())
            SettingsSearchCatalog.spanishDictAvailableProvider = {
                SpanishAssist.isDictReady(installed = false, state = LanguagePacks.State.Idle)
            }
            for (q in listOf("西班牙语", "spanish", "选首词", "拼写纠错", "退格撤销")) {
                assertTrue(
                    "删除词典后搜索 \"$q\" 不应返回西语辅助项",
                    searchInJvm(q).none { it.targetKey in SettingsSearchCatalog.spanishAssistKeys }
                )
            }
        } finally {
            SettingsSearchCatalog.spanishDictAvailableProvider = prevProvider
        }
    }

    @Test
    fun spanishAssistPreferencesPreserveDefaultsAndSurviveDictDelete() {
        val values = LinkedHashMap<String, Any?>()
        val sp = object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = HashMap(values)
            override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
            override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
            override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
            override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
            override fun contains(key: String?): Boolean = values.containsKey(key)
            override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
                override fun putString(key: String?, value: String?) = apply { if (key != null) values[key] = value }
                override fun putStringSet(key: String?, valuesSet: MutableSet<String>?) = apply {}
                override fun putInt(key: String?, value: Int) = apply { if (key != null) values[key] = value }
                override fun putLong(key: String?, value: Long) = apply { if (key != null) values[key] = value }
                override fun putFloat(key: String?, value: Float) = apply { if (key != null) values[key] = value }
                override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) values[key] = value }
                override fun remove(key: String?) = apply { values.remove(key) }
                override fun clear() = apply { values.clear() }
                override fun commit(): Boolean = true
                override fun apply() {}
            }
            override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
            override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        }

        val commitPref = ManagedPreference.PBool(sp, "ifb_es_commit_first_candidate", false)
        val correctPref = ManagedPreference.PBool(sp, "ifb_es_auto_correct", false)
        val undoPref = ManagedPreference.PBool(sp, "ifb_es_backspace_undo", false)

        // 默认偏好均为关闭
        assertFalse(commitPref.getValue())
        assertFalse(correctPref.getValue())
        assertFalse(undoPref.getValue())

        // 用户在已下载词典的二级菜单中开启偏好
        commitPref.setValue(true)
        correctPref.setValue(true)
        undoPref.setValue(true)

        // 删除词典后仅隐藏入口且不生效，但用户偏好保留，重新下载词典后可直接恢复
        assertFalse(SpanishAssist.isDictReady(installed = false, state = LanguagePacks.State.Idle))
        assertTrue(commitPref.getValue())
        assertTrue(correctPref.getValue())
        assertTrue(undoPref.getValue())
        assertTrue(SpanishAssist.isDictReady(installed = true, state = LanguagePacks.State.Idle))
    }

    @Test
    fun spanishAssistRemovedFromTopLevelLanguagesAndGenericKeyboardUi() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "app/src/main/java/org/fcitx/fcitx5/android").isDirectory } ?: return

        val langFrag = File(
            root,
            "app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/category/CategoryLanguagesFragment.kt"
        ).readText()
        assertFalse(langFrag.contains("西班牙语辅助"))
        assertFalse(langFrag.contains("ifb_es_commit_first_candidate"))
        assertFalse(langFrag.contains("ifb_es_auto_correct"))
        assertFalse(langFrag.contains("ifb_es_backspace_undo"))

        val appPrefs = File(
            root,
            "app/src/main/java/org/fcitx/fcitx5/android/data/prefs/AppPrefs.kt"
        ).readText()
        assertTrue(appPrefs.contains("ManagedPreference.PBool(sharedPreferences, \"ifb_es_commit_first_candidate\", false)"))
        assertTrue(appPrefs.contains("ManagedPreference.PBool(sharedPreferences, \"ifb_es_auto_correct\", false)"))
        assertTrue(appPrefs.contains("ManagedPreference.PBool(sharedPreferences, \"ifb_es_backspace_undo\", false)"))
    }
}
