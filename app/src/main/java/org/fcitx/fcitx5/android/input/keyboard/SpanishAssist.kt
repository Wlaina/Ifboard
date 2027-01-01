/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 西班牙语键盘输入辅助（可选、默认全部关闭）：
 *  - 空格或标点自动选用首个候选词
 *  - 基于已有拉丁语词典（LanguagePacks）的变音修正与拼写纠错
 *  - 自动选词 / 纠错后，按一次退格撤销恢复原输入
 * 仅作用于西班牙语键盘，并严格保护密码、网址、邮箱与数字输入。
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.LanguagePacks
import org.fcitx.fcitx5.android.ifboard.WordLearner
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import java.util.Locale
import kotlin.math.ln

class SpanishAssist(private val service: FcitxInputMethodService) {

    data class Options(
        val commitFirstCandidate: Boolean,
        val autoCorrect: Boolean,
        val backspaceUndo: Boolean
    ) {
        val anyCommitAssist: Boolean get() = commitFirstCandidate || autoCorrect
    }

    data class Replacement(
        val original: String,
        val replacement: String
    )

    data class UndoRecord(
        val original: String,
        val replacement: String,
        val trigger: String
    ) {
        val committed: String get() = replacement + trigger
    }

    /** 退格撤销与撤销后同词抑制状态机（纯逻辑，方便单元测试） */
    internal class UndoState {
        var lastUndo: UndoRecord? = null
            private set
        var suppressedWord: String? = null
            private set

        fun recordReplacement(original: String, replacement: String, trigger: String) {
            lastUndo = UndoRecord(original, replacement, trigger)
            suppressedWord = null
        }

        fun tryUndo(beforeCursor: CharSequence?, hasSelection: Boolean, enabled: Boolean): UndoRecord? {
            val record = lastUndo
            lastUndo = null
            if (!enabled || hasSelection || record == null) return null
            val text = beforeCursor?.toString() ?: return null
            if (!text.endsWith(record.committed)) return null
            suppressedWord = record.original
            return record
        }

        fun consumeSuppressed(word: String): Boolean {
            if (suppressedWord == word) {
                suppressedWord = null
                return true
            }
            return false
        }

        fun clearUndo() {
            lastUndo = null
        }

        fun clearAll() {
            lastUndo = null
            suppressedWord = null
        }
    }

    var enabled = false
        private set

    private var currentIme: String = ""
    private var currentLayoutRows: List<List<String>>? = null
    private val undoState = UndoState()
    private val prefs = AppPrefs.getInstance().keyboard

    private fun currentOptions(): Options = Options(
        commitFirstCandidate = prefs.spanishCommitFirstCandidate.getValue(),
        autoCorrect = prefs.spanishAutoCorrect.getValue(),
        backspaceUndo = prefs.spanishBackspaceUndo.getValue()
    )

    val hasAnyAssistEnabled: Boolean
        get() = enabled && isDictReady(service) && currentOptions().anyCommitAssist

    fun onStartInput(@Suppress("UNUSED_PARAMETER") info: EditorInfo) {
        undoState.clearAll()
    }

    fun onImeUpdate(ime: InputMethodEntry) {
        currentIme = ime.uniqueName
        enabled = KeyboardCatalog.isSpanish(ime.uniqueName)
        currentLayoutRows = if (enabled) KeyboardCatalog.findLayout(ime.uniqueName)?.rows else null
        undoState.clearAll()
        ensureDictPrepared()
    }

    /** 视图重新附着时兜底同步当前输入法（输入法未变时保留状态） */
    fun syncIme(ime: InputMethodEntry) {
        if (ime.uniqueName != currentIme) {
            onImeUpdate(ime)
        } else if (enabled) {
            ensureDictPrepared()
        }
    }

    private fun ensureDictPrepared() {
        if (enabled && isDictReady(service) && !LanguagePacks.isLoaded(DICT_CODE)) {
            LanguagePacks.prepareDict(service, DICT_CODE)
        }
    }

    fun onSelectionUpdate(start: Int, end: Int) {
        if (start != end) undoState.clearUndo()
    }

    fun clearUndo() {
        undoState.clearUndo()
    }

    fun clearState() {
        undoState.clearAll()
    }

    /**
     * 为西班牙语候选栏生成候选词：
     * - 未开启任何西班牙语辅助开关时返回 null，交由原有拉丁语候选路径处理；
     * - 开启后若当前为受保护字段（密码/网址/邮箱/数字），返回 null 且不提供自动改写候选。
     */
    fun candidatesForCursor(beforeCursor: CharSequence, limit: Int = 5): Pair<String, List<String>>? {
        if (!enabled || !isDictReady(service)) return null
        val options = currentOptions()
        if (!options.anyCommitAssist) return null
        if (!isEditorAllowed(service.currentInputEditorInfo)) return null
        val dict = LanguagePacks.loadedDict(DICT_CODE) ?: run {
            ensureDictPrepared()
            return null
        }
        return suggestCandidates(
            beforeCursor = beforeCursor,
            dict = dict,
            options = options,
            locale = SPANISH_LOCALE,
            layoutRows = currentLayoutRows,
            isKnownWord = WordLearner::isKnown,
            limit = limit
        )
    }

    /**
     * 拦截西班牙语键盘上的空格、标点与退格键。
     * @return true 表示该动作已在此完全处理，不再继续下发给输入法引擎
     */
    fun beforeKeyAction(action: KeyAction, preeditActive: Boolean, onReplaced: () -> Unit = {}): Boolean {
        if (!enabled) return false
        if (!isDictReady(service)) {
            undoState.clearAll()
            return false
        }
        // 退格松手附带的 0 字节选区事件、大小写切换、切换符号页不打断撤销状态
        if ((action is KeyAction.DeleteSelectionAction && action.totalCnt == 0) ||
            action is KeyAction.CapsAction ||
            action is KeyAction.LayoutSwitchAction
        ) {
            return false
        }

        val options = currentOptions()

        // 1. 退格撤销
        if (action is KeyAction.SymAction && action.sym.sym == FcitxKeyMapping.FcitxKey_BackSpace) {
            val ic = service.currentInputConnection ?: run {
                undoState.clearAll()
                return false
            }
            val pending = undoState.lastUndo
            val hasSelection = !ic.getSelectedText(0).isNullOrEmpty()
            val before = pending?.let { ic.getTextBeforeCursor(it.committed.length, 0) }
            val undone = undoState.tryUndo(before, hasSelection, options.backspaceUndo)
            if (undone != null) {
                ic.beginBatchEdit()
                try {
                    if (!ic.deleteSurroundingText(undone.committed.length, 0)) return false
                    if (!ic.commitText(undone.original, 1)) {
                        ic.commitText(undone.committed, 1)
                        return false
                    }
                } finally {
                    ic.endBatchEdit()
                }
                onReplaced()
                return true
            }
            undoState.clearAll()
            return false
        }

        // 2. 空格或标点触发选首词 / 纠错
        val trigger = extractTriggerChar(action)
        if (trigger != null) {
            undoState.clearUndo()
            if (preeditActive || !options.anyCommitAssist) return false
            if (!isEditorAllowed(service.currentInputEditorInfo)) return false
            val ic = service.currentInputConnection ?: return false
            if (!ic.getSelectedText(0).isNullOrEmpty()) return false
            val dict = LanguagePacks.loadedDict(DICT_CODE) ?: run {
                ensureDictPrepared()
                return false
            }
            val before = ic.getTextBeforeCursor(LOOK_BACK_CHARS, 0) ?: return false
            val decision = decideCommitReplacement(
                beforeCursor = before,
                triggerChar = trigger,
                dict = dict,
                options = options,
                undoState = undoState,
                locale = SPANISH_LOCALE,
                layoutRows = currentLayoutRows,
                isKnownWord = WordLearner::isKnown
            ) ?: return false

            val triggerText = trigger.toString()
            ic.beginBatchEdit()
            try {
                if (!ic.deleteSurroundingText(decision.original.length, 0)) return false
                if (!ic.commitText(decision.replacement + triggerText, 1)) {
                    ic.commitText(decision.original, 1)
                    return false
                }
            } finally {
                ic.endBatchEdit()
            }
            undoState.recordReplacement(decision.original, decision.replacement, triggerText)
            onReplaced()
            return true
        }

        // 3. 其他任意按键清空撤销与抑制状态
        undoState.clearAll()
        return false
    }

    companion object {
        internal const val DICT_CODE = "es"
        internal val SPANISH_LOCALE: Locale = Locale.forLanguageTag("es-ES")
        private const val LOOK_BACK_CHARS = 64
        private const val MAX_WORD_LEN = 32
        private const val MAX_EDIT_WORD_LEN = 24

        /** 仅当西班牙语词典已安装且未处于下载中 / 删除中状态时，才允许展示设置或启用辅助 */
        internal fun isDictReady(installed: Boolean, state: LanguagePacks.State): Boolean =
            installed &&
                state !is LanguagePacks.State.Downloading &&
                state !is LanguagePacks.State.Deleting

        internal fun isDictReady(ctx: Context): Boolean =
            isDictReady(LanguagePacks.installed(ctx, DICT_CODE), LanguagePacks.stateOf(DICT_CODE))

        /** 仅当空格/标点选首词或拼写纠错至少开启一项时，退格撤销开关才允许交互 */
        internal fun isBackspaceUndoUiEnabled(commitFirstCandidate: Boolean, autoCorrect: Boolean): Boolean =
            commitFirstCandidate || autoCorrect
        private const val EXACT_PROTECT_RATIO = 20L

        /** 可触发选首词或纠错的标点（不包含 @ / \ _ - ' 等邮箱/网址/路径/缩写符号） */
        internal val TRIGGER_PUNCTUATION: Set<Char> = setOf(
            '.', ',', '!', '?', ';', ':', ')', ']', '}', '»'
        )

        /** 词前允许出现的合法开标点（如西班牙语倒问号 ¿、倒感叹号 ¡ 与括号引号） */
        private val LEADING_OPEN_PUNCT: Set<Char> = setOf(
            '¿', '¡', '(', '[', '{', '"', '\'', '«', '“', '‘'
        )

        /** 出现即判定为邮箱、网址、路径或代码标识符的字符 */
        private val PROTECTED_TOKEN_CHARS: Set<Char> = setOf(
            '@', '/', '\\', ':', '.', '?', '=', '&', '#', '~', '%', '$', '_', '+', '*'
        )

        private val URL_DOT_PREFIXES: Set<String> = setOf("www", "http", "https", "ftp")
        private val URL_COLON_PREFIXES: Set<String> = setOf("http", "https", "ftp", "mailto", "tel", "file", "ws", "wss")

        private val SENSITIVE_FIELD_HINT = Regex(
            "密码|密碼|口令|邮箱|郵箱|电邮|電郵|网址|網址|域名|链接|鏈接|手机号|手機號|验证码|驗證碼|" +
                "password|passcode|\\bpin\\b|e-?mail|url|website|domain|phone|" +
                "contraseñ[ao]|correo|tel[eé]fono|sitio web|direcci[oó]n web",
            RegexOption.IGNORE_CASE
        )

        private val DEFAULT_ES_ROWS: List<List<String>> by lazy {
            KeyboardCatalog.findLayout("keyboard-es")?.rows ?: listOf(
                listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
                listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ñ"),
                listOf("z", "x", "c", "v", "b", "n", "m")
            )
        }

        private val ASCII_LETTERS = 'a'..'z'

        /** 提取可触发选首词 / 纠错的空格或标点字符 */
        internal fun extractTriggerChar(action: KeyAction): Char? = when (action) {
            is KeyAction.SymAction ->
                if (action.sym.sym == FcitxKeyMapping.FcitxKey_space) ' ' else null
            is KeyAction.FcitxKeyAction ->
                action.act.singleOrNull()?.takeIf { it in TRIGGER_PUNCTUATION }
            is KeyAction.CommitAction ->
                action.text.singleOrNull()?.takeIf { it in TRIGGER_PUNCTUATION }
            else -> null
        }

        /** 判断输入框是否为受保护字段（密码、网址、邮箱、数字、电话、日期时间、禁建议框） */
        internal fun isProtectedEditor(
            inputType: Int,
            hintText: CharSequence? = null,
            label: CharSequence? = null
        ): Boolean {
            if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return true
            if (inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0) return true
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_FILTER
            ) {
                return true
            }
            val hint = listOfNotNull(hintText, label).joinToString(" ")
            return hint.isNotBlank() && SENSITIVE_FIELD_HINT.containsMatchIn(hint)
        }

        fun isEditorAllowed(info: EditorInfo?): Boolean {
            if (info == null) return false
            return !isProtectedEditor(info.inputType, info.hintText, info.label)
        }

        /**
         * 从光标前文本提取可参与西班牙语选首词 / 纠错的词。
         * 若光标前属于数字、含数字串、网址、域名、邮箱、路径或代码标识符，则返回 null。
         */
        internal fun extractEditableWord(beforeCursor: CharSequence, triggerChar: Char? = null): String? {
            if (beforeCursor.isEmpty()) return null
            val last = beforeCursor[beforeCursor.length - 1]
            if (last.isWhitespace()) return null

            var tokenStart = beforeCursor.length
            while (tokenStart > 0 && !beforeCursor[tokenStart - 1].isWhitespace()) {
                tokenStart--
            }
            val rawToken = beforeCursor.subSequence(tokenStart, beforeCursor.length).toString()
            if (rawToken.isEmpty()) return null

            // 保护数字与含数字串（例如 123、3.14、2026、hola2、es123）
            if (rawToken.any { it.isDigit() }) return null

            // 剥离词首合法开标点（如 ¿como、¡manana、(hola）
            var lead = 0
            while (lead < rawToken.length && rawToken[lead] in LEADING_OPEN_PUNCT) {
                lead++
            }
            val core = rawToken.substring(lead)
            if (core.isEmpty() || core.length > MAX_WORD_LEN) return null

            // 保护邮箱、网址、域名、路径、变量名等（如 a@b.com、https://a.es、ejemplo.com、foo_bar）
            if (core.any { it in PROTECTED_TOKEN_CHARS }) return null
            if (!core.all { LanguagePacks.isScriptLetter(it, KeyboardScript.Latin) }) return null

            val low = core.lowercase(Locale.ROOT)
            if (triggerChar == '.' && low in URL_DOT_PREFIXES) return null
            if (triggerChar == ':' && low in URL_COLON_PREFIXES) return null

            return core
        }

        /** 当前词本身是否是词典中的合法高频精确词（如 esta 与 está 均为高频合法词，不应互相误改） */
        internal fun isStrongExactWord(
            word: String,
            dict: LanguagePacks.LoadedDict,
            locale: Locale = SPANISH_LOCALE
        ): Boolean {
            val exactFreq = dict.exactFreq(word, locale)
            if (exactFreq <= 0L) return false
            val folded = LanguagePacks.foldDiacritics(word)
            val best = dict.bestFolded(folded) ?: return true
            return exactFreq * EXACT_PROTECT_RATIO >= best.freq
        }

        private fun buildKeyCoords(rows: List<List<String>>): Map<Char, Pair<Float, Float>> {
            val map = HashMap<Char, Pair<Float, Float>>(48)
            val rowOffsets = floatArrayOf(0f, 0.25f, 0.75f, 0.5f)
            rows.forEachIndexed { r, row ->
                val xOffset = rowOffsets.getOrElse(r) { 0f }
                row.forEachIndexed { c, label ->
                    val ch = label.singleOrNull()?.lowercaseChar() ?: return@forEachIndexed
                    map[ch] = (c + xOffset) to r.toFloat()
                }
            }
            return map
        }

        private fun isNeighborKey(a: Char, b: Char, coords: Map<Char, Pair<Float, Float>>): Boolean {
            if (a == b) return true
            val pa = coords[a] ?: return false
            val pb = coords[b] ?: return false
            val dx = pa.first - pb.first
            val dy = pa.second - pb.second
            return dx * dx + dy * dy <= 2.56f
        }

        private fun isAllUpperOrCamel(word: String): Boolean {
            if (word.length >= 2 && word.all { it.isUpperCase() }) return true
            return word.length >= 2 && word.drop(1).any { it.isUpperCase() }
        }

        /**
         * 基于已有拉丁语词典（[LanguagePacks.LoadedDict]）对西班牙语词做变音修正与 1 步拼写纠错。
         * 返回按置信度降序排列的纠错候选列表（已应用大小写跟随）。
         */
        internal fun correctWord(
            word: String,
            dict: LanguagePacks.LoadedDict,
            locale: Locale = SPANISH_LOCALE,
            layoutRows: List<List<String>>? = null,
            isKnownWord: (String) -> Boolean = { false },
            limit: Int = 3
        ): List<String> {
            if (limit <= 0 || word.length < 2 || word.length > MAX_EDIT_WORD_LEN) return emptyList()
            if (isAllUpperOrCamel(word) || isKnownWord(word)) return emptyList()
            if (isStrongExactWord(word, dict, locale)) return emptyList()

            val folded = LanguagePacks.foldDiacritics(word)
            if (folded.length < 2 || !folded.all { it in ASCII_LETTERS }) return emptyList()

            val out = ArrayList<String>(limit)
            val seen = HashSet<String>()

            fun emit(rawWord: String): Boolean {
                val formatted = LanguagePacks.applyCase(rawWord, word, locale)
                if (formatted == word) return false
                if (seen.add(formatted.lowercase(locale))) {
                    out.add(formatted)
                    return out.size >= limit
                }
                return false
            }

            // 1. 优先：纯变音 / ñ 修正（如 espanol -> español、manana -> mañana、tambien -> también）
            val foldedHit = dict.bestFolded(folded)
            if (foldedHit != null && !foldedHit.word.equals(word, ignoreCase = true)) {
                if (emit(foldedHit.word)) return out
                // 已存在精确折叠的变音修正时，不再发散猜测完全不同的词
                return out
            }

            // 长度 2 仅做变音修正，不做增删改，避免误改短词或缩写
            if (folded.length < 3) return out

            val coords = buildKeyCoords(layoutRows ?: DEFAULT_ES_ROWS)
            val bestCostByWord = HashMap<String, Pair<LanguagePacks.DictEntry, Float>>()

            fun consider(candidateFolded: String, cost: Float) {
                val entry = dict.bestFolded(candidateFolded) ?: return
                if (entry.word.equals(word, ignoreCase = true)) return
                // 短词（长度 3）收紧门槛，只采纳高置信度且高频的修正
                if (folded.length == 3 && (cost > 1.3f || entry.freq < 50L)) return
                if (cost > 2.2f && !(cost <= 2.6f && entry.freq >= 5000L)) return
                val key = entry.word.lowercase(locale)
                val prev = bestCostByWord[key]
                if (prev == null || cost < prev.second) {
                    bestCostByWord[key] = entry to cost
                }
            }

            val n = folded.length

            // 2a. 多打 1 字符（重复按键或蹭到邻键，如 holaa -> hola、hoila -> hola）
            for (i in 0 until n) {
                val deleted = folded.removeRange(i, i + 1)
                val ch = folded[i]
                val isDup = (i > 0 && folded[i - 1] == ch) || (i + 1 < n && folded[i + 1] == ch)
                val nearAdj = (i > 0 && isNeighborKey(folded[i - 1], ch, coords)) ||
                    (i + 1 < n && isNeighborKey(folded[i + 1], ch, coords))
                val cost = when {
                    isDup -> 0.7f
                    nearAdj -> 1.2f
                    else -> 1.9f
                }
                consider(deleted, cost)
            }

            // 2b. 相邻 2 字符换位（如 hloa -> hola、garcias -> gracias、esapnol -> español）
            for (i in 0 until n - 1) {
                if (folded[i] == folded[i + 1]) continue
                val chars = folded.toCharArray()
                val tmp = chars[i]
                chars[i] = chars[i + 1]
                chars[i + 1] = tmp
                consider(String(chars), 0.95f)
            }

            // 2c. 替换 1 字符（优先邻键替换，如 gola -> hola、buemo -> bueno）
            val replaceBuf = folded.toCharArray()
            for (i in 0 until n) {
                val orig = replaceBuf[i]
                for (c in ASCII_LETTERS) {
                    if (c == orig) continue
                    replaceBuf[i] = c
                    val neighbor = isNeighborKey(orig, c, coords)
                    val cost = when {
                        neighbor -> 1.05f
                        i == 0 -> 3.2f
                        else -> 2.6f
                    }
                    consider(String(replaceBuf), cost)
                }
                replaceBuf[i] = orig
            }

            // 2d. 漏打 1 字符（如 grcias -> gracias、buno -> bueno、mañna -> mañana）
            val insertBuf = CharArray(n + 1)
            for (i in 0..n) {
                for (k in 0 until i) insertBuf[k] = folded[k]
                for (k in i until n) insertBuf[k + 1] = folded[k]
                for (c in ASCII_LETTERS) {
                    insertBuf[i] = c
                    val cost = when {
                        n == 3 -> 2.0f
                        i == 0 -> 2.1f
                        else -> 1.35f
                    }
                    consider(String(insertBuf), cost)
                }
            }

            if (bestCostByWord.isEmpty()) return out

            val ranked = bestCostByWord.values.sortedByDescending { (entry, cost) ->
                ln(entry.freq.toFloat() + 1f) - cost * 2.2f
            }
            for ((entry, _) in ranked) {
                if (emit(entry.word)) break
            }
            return out
        }

        /** 为候选栏生成西班牙语候选（纠错优先 / 合法精确词保序 + 沿用 LanguagePacks 前缀补全） */
        internal fun suggestCandidates(
            beforeCursor: CharSequence,
            dict: LanguagePacks.LoadedDict,
            options: Options,
            locale: Locale = SPANISH_LOCALE,
            layoutRows: List<List<String>>? = null,
            isKnownWord: (String) -> Boolean = { false },
            limit: Int = 5
        ): Pair<String, List<String>>? {
            if (!options.anyCommitAssist || limit <= 0) return null
            val word = extractEditableWord(beforeCursor, triggerChar = null) ?: return null

            val out = ArrayList<String>(limit)
            val seen = HashSet<String>()

            fun addAll(items: List<String>) {
                for (item in items) {
                    if (seen.add(item.lowercase(locale))) {
                        out.add(item)
                        if (out.size >= limit) return
                    }
                }
            }

            val strongExact = isStrongExactWord(word, dict, locale)
            val completions = LanguagePacks.completeFromDict(
                dict = dict,
                prefix = word,
                limit = limit,
                locale = locale,
                learnedWords = emptyList()
            )
            val folded = LanguagePacks.foldDiacritics(word)
            val foldedExact = dict.bestFolded(folded)
            val hasAccentFix = !strongExact && foldedExact != null &&
                !foldedExact.word.equals(word, ignoreCase = true)

            if (strongExact) {
                val exactMatch = completions.firstOrNull { it.equals(word, ignoreCase = true) }
                if (exactMatch != null) addAll(listOf(exactMatch))
                if (out.size < limit) addAll(completions)
            } else if (options.commitFirstCandidate && completions.isNotEmpty()) {
                // 优先：折叠精确变音修正 > 前缀补全首词 > 拼写纠错候选
                if (hasAccentFix) {
                    addAll(listOf(LanguagePacks.applyCase(foldedExact!!.word, word, locale)))
                }
                if (out.size < limit) addAll(completions)
                if (options.autoCorrect && out.size < limit) {
                    addAll(correctWord(word, dict, locale, layoutRows, isKnownWord, limit = minOf(3, limit)))
                }
            } else {
                if (options.autoCorrect) {
                    addAll(correctWord(word, dict, locale, layoutRows, isKnownWord, limit = minOf(3, limit)))
                }
                if (out.size < limit) addAll(completions)
            }
            return if (out.isEmpty()) null else word to out
        }

        /** 决定按空格或标点时是否替换光标前的词，以及替换为哪个词 */
        internal fun decideCommitReplacement(
            beforeCursor: CharSequence,
            triggerChar: Char,
            dict: LanguagePacks.LoadedDict?,
            options: Options,
            undoState: UndoState,
            locale: Locale = SPANISH_LOCALE,
            layoutRows: List<List<String>>? = null,
            isKnownWord: (String) -> Boolean = { false }
        ): Replacement? {
            if (!options.anyCommitAssist || dict == null) return null
            if (triggerChar != ' ' && triggerChar !in TRIGGER_PUNCTUATION) return null
            val word = extractEditableWord(beforeCursor, triggerChar) ?: return null
            if (undoState.consumeSuppressed(word)) return null
            // 单字母词（如西班牙语常见词 y / a / o / e / u）不自动替换，避免误展开
            if (word.length < 2) return null
            if (isStrongExactWord(word, dict, locale)) return null

            val folded = LanguagePacks.foldDiacritics(word)
            val foldedExact = dict.bestFolded(folded)
            var target: String? = null

            // 1. 折叠精确变音修正（如 espanol -> español、manana -> mañana）
            if (foldedExact != null && !foldedExact.word.equals(word, ignoreCase = true) &&
                !isAllUpperOrCamel(word) && !isKnownWord(word)
            ) {
                target = LanguagePacks.applyCase(foldedExact.word, word, locale)
            }

            // 2. 开启「空格或标点选首词」时，优先选用候选栏前缀首词（保证所见即所得）
            if (target == null && options.commitFirstCandidate && !isAllUpperOrCamel(word) && !isKnownWord(word)) {
                target = LanguagePacks.completeFromDict(
                    dict = dict,
                    prefix = word,
                    limit = 1,
                    locale = locale,
                    learnedWords = emptyList()
                ).firstOrNull()
            }

            // 3. 开启「拼写纠错」时，对无法前缀命中的拼写错误给出 1 步编辑距离纠错
            if (target == null && options.autoCorrect) {
                target = correctWord(word, dict, locale, layoutRows, isKnownWord, limit = 1).firstOrNull()
            }

            if (target == null || target == word) return null
            return Replacement(original = word, replacement = target)
        }
    }
}
