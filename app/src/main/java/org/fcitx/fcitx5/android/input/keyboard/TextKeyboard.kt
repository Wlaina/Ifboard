/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import java.util.Locale
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ifboard.LanguagePacks
import org.fcitx.fcitx5.android.ifboard.WanxiangDict
import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import androidx.annotation.Keep
import androidx.core.view.allViews
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.core.KeyState
import org.fcitx.fcitx5.android.core.KeyStates
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.popup.PopupAction
import splitties.views.imageResource

@SuppressLint("ViewConstructor")
class TextKeyboard(
    context: Context,
    theme: Theme,
    private val layoutSpec: KeyboardLayoutSpec = KeyboardCatalog.defaultEnglish,
    customKeys: List<List<KeyDef>>? = null,
    private val fixedLayoutId: String? = null
) : BaseKeyboard(
    context, theme, BottomRow.apply(customKeys ?: KeyboardCatalog.buildKeyLayout(layoutSpec), BottomRow.current())
) {

    constructor(
        context: Context,
        theme: Theme,
        layout: EnglishLayout
    ) : this(
        context,
        theme,
        when (layout) {
            EnglishLayout.Qwerty -> KeyboardCatalog.defaultEnglish
            EnglishLayout.ClearFlow -> KeyboardCatalog.findLayout("keyboard-us-clearflow") ?: KeyboardCatalog.defaultEnglish
            EnglishLayout.Kasroz -> KeyboardCatalog.findLayout("keyboard-us-kasroz") ?: KeyboardCatalog.defaultEnglish
        }
    )

    private val layoutLocale: Locale =
        KeyboardCatalog.findLanguageByCode(layoutSpec.languageCode)?.locale ?: Locale.US

    enum class CapsState { None, Once, Lock }

    companion object {
        const val Name = "Text"

        @Volatile
        private var legacyMigrationTriggered = false

        private fun triggerLegacyMigrationOnce(context: Context) {
            if (legacyMigrationTriggered) return
            legacyMigrationTriggered = true
            val app = context.applicationContext
            FcitxApplication.getInstance().coroutineScope.launch {
                val fcitx = org.fcitx.fcitx5.android.daemon.FcitxDaemon.connect("LegacyLayoutMigration")
                try {
                    fcitx.runOnReady {
                        KeyboardCatalog.migrateLegacyEnglishLayoutOnce(app, this)
                    }
                } finally {
                    org.fcitx.fcitx5.android.daemon.FcitxDaemon.disconnect("LegacyLayoutMigration")
                }
            }
        }

        /** 根据当前输入法（及 Rime 方案名）决定 TextKeyboard / 专用键盘的缓存键 */
        fun layoutKeyFor(ime: InputMethodEntry): String {
            if (ime.uniqueName == "rime") {
                // 部署途中引擎只报「⌛」：按空格上显示的同一个方案来选布局，免得出现「九键的名字、26 键的键盘」
                val mode = if (isRimeStatusText(ime.subMode.name))
                    org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow
                        .knownRimeSchema(FcitxApplication.getInstance()).orEmpty()
                else ime.subMode.run { "$name $label" }
                val shape = ShapeKeyboards.layoutFor(mode)
                // 切到英文状态时注音、仓颉的键帽就不对了，换成普通字母键盘
                val latin = ime.subMode.name.let { isRimeStatusText(it) && it.isNotBlank() && it != "\u231B" }
                return when {
                    shape != null -> if (latin && ShapeKeyboards.hidesLetters(shape)) "keyboard-us" else shape
                    isT9Schema(mode) -> "rime:t9"
                    is14KeySchema(mode) -> "rime:14"
                    is18KeySchema(mode) -> "rime:18"
                    else -> "keyboard-us"
                }
            }
            if (ime.uniqueName == ShapeKeyboards.HANGUL) return ShapeKeyboards.HANGUL
            return KeyboardCatalog.findLayout(ime.uniqueName)?.uniqueName ?: "keyboard-us"
        }

        internal fun isT9Schema(schema: String): Boolean =
            schema.contains("九键") || schema.contains("九鍵") || schema.contains("t9", ignoreCase = true)

        internal fun is14KeySchema(schema: String): Boolean =
            schema.contains("14键") || schema.contains("14鍵") || schema.contains("十四键")

        internal fun is18KeySchema(schema: String): Boolean =
            schema.contains("18键") || schema.contains("18鍵") || schema.contains("十八键")

        private fun multiLetterKey(label: String, representative: String, percentWidth: Float): KeyDef =
            KeyDef(
                KeyDef.Appearance.Text(
                    displayText = label,
                    textSize = if (label.length > 1) 19f else 22f,
                    percentWidth = percentWidth,
                    variant = KeyDef.Appearance.Variant.Normal
                ),
                setOf(KeyDef.Behavior.Press(KeyAction.FcitxKeyAction(representative))),
                arrayOf(KeyDef.Popup.Preview(label))
            )

        /** 14 键拼音键盘：QW ER TY UI OP / AS DF GH JK L / ZX CV BN M */
        fun buildPinyin14Keys(): List<List<KeyDef>> = listOf(
            listOf(
                multiLetterKey("QW", "q", 0.2f),
                multiLetterKey("ER", "e", 0.2f),
                multiLetterKey("TY", "t", 0.2f),
                multiLetterKey("UI", "u", 0.2f),
                multiLetterKey("OP", "o", 0.2f)
            ),
            listOf(
                multiLetterKey("AS", "a", 0.2f),
                multiLetterKey("DF", "d", 0.2f),
                multiLetterKey("GH", "g", 0.2f),
                multiLetterKey("JK", "j", 0.2f),
                multiLetterKey("L", "l", 0.2f)
            ),
            listOf(
                CapsKey(0.14f),
                multiLetterKey("ZX", "z", 0.18f),
                multiLetterKey("CV", "c", 0.18f),
                multiLetterKey("BN", "b", 0.18f),
                multiLetterKey("M", "m", 0.18f),
                BackspaceKey(0.14f)
            ),
            listOf(
                LayoutSwitchKey("?123", GboardSymbolKeyboard.Page1Name),
                CommaKey(0.1f, KeyDef.Appearance.Variant.Alternative),
                LanguageKey(),
                SpaceKey(),
                SymbolKey(".", 0.1f, KeyDef.Appearance.Variant.Alternative),
                ReturnKey()
            )
        )

        /** 18 键拼音键盘：Q WE RT Y U IO P / A SD FG H JK L / Z XC V BN M */
        fun buildPinyin18Keys(): List<List<KeyDef>> {
            val w0 = 1f / 7f
            val w1 = 1f / 6f
            val w2 = (1f - 0.13f * 2f) / 5f
            return listOf(
                listOf(
                    multiLetterKey("Q", "q", w0),
                    multiLetterKey("WE", "w", w0),
                    multiLetterKey("RT", "r", w0),
                    multiLetterKey("Y", "y", w0),
                    multiLetterKey("U", "u", w0),
                    multiLetterKey("IO", "i", w0),
                    multiLetterKey("P", "p", w0)
                ),
                listOf(
                    multiLetterKey("A", "a", w1),
                    multiLetterKey("SD", "s", w1),
                    multiLetterKey("FG", "f", w1),
                    multiLetterKey("H", "h", w1),
                    multiLetterKey("JK", "j", w1),
                    multiLetterKey("L", "l", w1)
                ),
                listOf(
                    CapsKey(0.13f),
                    multiLetterKey("Z", "z", w2),
                    multiLetterKey("XC", "x", w2),
                    multiLetterKey("V", "v", w2),
                    multiLetterKey("BN", "b", w2),
                    multiLetterKey("M", "m", w2),
                    BackspaceKey(0.13f)
                ),
                listOf(
                    LayoutSwitchKey("?123", GboardSymbolKeyboard.Page1Name),
                    CommaKey(0.1f, KeyDef.Appearance.Variant.Alternative),
                    LanguageKey(),
                    SpaceKey(),
                    SymbolKey(".", 0.1f, KeyDef.Appearance.Variant.Alternative),
                    ReturnKey()
                )
            )
        }

        fun createForLayoutKey(context: Context, theme: Theme, key: String): BaseKeyboard = when (key) {
            "rime:t9" -> T9Keyboard(context, theme)
            "rime:14" -> TextKeyboard(context, theme, customKeys = buildPinyin14Keys(), fixedLayoutId = key)
            "rime:18" -> TextKeyboard(context, theme, customKeys = buildPinyin18Keys(), fixedLayoutId = key)
            ShapeKeyboards.ZHUYIN, ShapeKeyboards.CANGJIE, ShapeKeyboards.WUBI, ShapeKeyboards.STROKE,
            ShapeKeyboards.HANGUL ->
                TextKeyboard(context, theme, customKeys = ShapeKeyboards.rows(key), fixedLayoutId = key)
            else -> TextKeyboard(context, theme, KeyboardCatalog.findLayout(key) ?: KeyboardCatalog.defaultEnglish)
        }

        /** 空格键上显示的输入法名字（字母键盘与符号键盘共用） */
        fun spaceLabel(ime: InputMethodEntry): String = when {
            // 显示当前方案自己的名字；部署途中还没有方案名时沿用刚才在用的方案
            ime.uniqueName == "rime" -> WanxiangDict.schemaName(
                FcitxApplication.getInstance(),
                ime.subMode.name.takeUnless { isRimeStatusText(it) }
                    ?: org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.knownRimeSchema(FcitxApplication.getInstance())
                    ?: WanxiangDict.RIME_ICE_NAME
            )
            ime.uniqueName == "pinyin" -> "拼音"
            KeyboardCatalog.spaceLabelOf(ime.uniqueName) != null ->
                KeyboardCatalog.spaceLabelOf(ime.uniqueName)!!
            else -> buildString {
                append(KeyboardCatalog.displayNameOf(ime.uniqueName, ime.displayName))
                ime.subMode.run { label.ifEmpty { name.ifEmpty { null } } }?.let { append(" ($it)") }
            }
        }

        /** 按 Rime 方案名判断滑行 / 邻键纠错用哪套编码；不是拼音的方案（音形、五笔、多键等）一律不启用 */
        internal fun rimeGlideMode(schema: String): GlideTyping.Mode? = when {
            isT9Schema(schema) || is14KeySchema(schema) || is18KeySchema(schema) -> null
            schema.contains("形") || schema.contains("五笔") || schema.contains("五筆") ||
                schema.contains("笔画") || schema.contains("筆畫") || schema.contains("仓颉") ||
                schema.contains("倉頡") || schema.contains("速成") || schema.contains("注音") ||
                schema.contains("粵") || schema.contains("粤") -> null
            schema.contains("小鹤双拼") || schema.contains("flypy", ignoreCase = true) -> GlideTyping.Mode.Flypy
            // 其他双拼的键位不同，暂不支持
            schema.contains("双拼") || schema.contains("雙拼") -> null
            // 其余（全拼方案、部署途中的空名字、英文状态）照旧按全拼处理
            else -> GlideTyping.Mode.Pinyin
        }

        /** Rime 上报的不是方案名：部署中（⌛）或英文状态 */
        internal fun isRimeStatusText(mode: String) =
            mode.isBlank() || mode == "\u231B" || mode in setOf("Latin Mode", "拉丁文模式", "西文模式", "拉丁模式", "英文模式")

        val Layout: List<List<KeyDef>> = listOf(
            listOf(
                AlphabetKey("Q", "1"),
                AlphabetKey("W", "2"),
                AlphabetKey("E", "3"),
                AlphabetKey("R", "4"),
                AlphabetKey("T", "5"),
                AlphabetKey("Y", "6"),
                AlphabetKey("U", "7"),
                AlphabetKey("I", "8"),
                AlphabetKey("O", "9"),
                AlphabetKey("P", "0")
            ),
            listOf(
                AlphabetKey("A", "@"),
                AlphabetKey("S", "*"),
                AlphabetKey("D", "+"),
                AlphabetKey("F", "-"),
                AlphabetKey("G", "="),
                AlphabetKey("H", "/"),
                AlphabetKey("J", "#"),
                AlphabetKey("K", "("),
                AlphabetKey("L", ")")
            ),
            listOf(
                CapsKey(),
                AlphabetKey("Z", "'"),
                AlphabetKey("X", ":"),
                AlphabetKey("C", "\""),
                AlphabetKey("V", "?"),
                AlphabetKey("B", "!"),
                AlphabetKey("N", "~"),
                AlphabetKey("M", "\\"),
                BackspaceKey()
            ),
            listOf(
                LayoutSwitchKey("?123", GboardSymbolKeyboard.Page1Name),
                CommaKey(0.1f, KeyDef.Appearance.Variant.Alternative),
                LanguageKey(),
                SpaceKey(),
                SymbolKey(".", 0.1f, KeyDef.Appearance.Variant.Alternative),
                ReturnKey()
            )
        )
    }

    /** 注音、笔画键盘没有大写键 */
    val caps: ImageKeyView? by lazy { findViewById(R.id.button_caps) }
    val backspace: ImageKeyView by lazy { findViewById(R.id.button_backspace) }
    val quickphrase: ImageKeyView by lazy { findViewById(R.id.button_quickphrase) }
    val lang: ImageKeyView by lazy { findViewById(R.id.button_lang) }
    val space: TextKeyView by lazy { findViewById(R.id.button_space) }
    val `return`: ImageKeyView by lazy { findViewById(R.id.button_return) }

    private val showLangSwitchKey = AppPrefs.getInstance().keyboard.showLangSwitchKey

    @Keep
    private val showLangSwitchKeyListener = ManagedPreference.OnChangeListener<Boolean> { _, v ->
        updateLangSwitchKey(v)
    }

    private val keepLettersUppercase by AppPrefs.getInstance().keyboard.keepLettersUppercase

    init {
        updateLangSwitchKey(showLangSwitchKey.getValue())
        showLangSwitchKey.registerOnChangeListener(showLangSwitchKeyListener)
    }

    private var textKeysCache: List<TextKeyView>? = null
    private val textKeys: List<TextKeyView>
        get() = textKeysCache ?: allViews.filterIsInstance(TextKeyView::class.java).toList().also { textKeysCache = it }

    override fun onKeysAdded() {
        textKeysCache = null
        updateAlphabetKeys()
        updatePunctuationKeys()
    }

    private var capsState: CapsState = CapsState.None

    // whether current CapsState.Once was set automatically (Gboard-like auto capitalization)
    private var autoCapped = false

    fun setAutoCaps(on: Boolean) {
        if (on && capsState == CapsState.None) {
            capsState = CapsState.Once
            autoCapped = true
            updateCapsButtonIcon()
            updateAlphabetKeys()
        } else if (!on && capsState == CapsState.Once && autoCapped) {
            capsState = CapsState.None
            autoCapped = false
            updateCapsButtonIcon()
            updateAlphabetKeys()
        }
    }

    private fun transformAlphabet(c: String): String {
        if (hangul) return ShapeKeyboards.hangulCap(c, capsState != CapsState.None)
        return when (capsState) {
            CapsState.None -> KeyboardCatalog.lowercaseChar(c, layoutLocale)
            else -> KeyboardCatalog.uppercaseChar(c, layoutLocale)
        }
    }

    // ---- glide typing
    private var imeName = ""
    private var imeSubMode = ""

    /** 非英语拉丁语种且已下载词典时，返回其 dictCode 以启用多语言滑行；否则返回 null */
    private fun activeLatinGlideDict(): String? {
        if (fixedLayoutId != null || imeName == "rime" || KeyboardCatalog.isEnglish(imeName)) return null
        val lang = KeyboardCatalog.findLanguageByUniqueName(imeName) ?: return null
        if (lang.script != KeyboardScript.Latin) return null
        val code = lang.dictCode ?: return null
        return code.takeIf { LanguagePacks.installed(context, it) }
    }

    override val glideMode: GlideTyping.Mode?
        get() = when {
            // 多键中文布局（14/18 键）不走 26 键滑行
            fixedLayoutId != null -> null
            // Rime reports the current schema name as sub mode
            imeName == "rime" -> rimeGlideMode(imeSubMode)
            KeyboardCatalog.isEnglish(imeName) -> GlideTyping.Mode.English
            // 已下载词典的拉丁小语种复用 26 键滑行采集
            activeLatinGlideDict() != null -> GlideTyping.Mode.English
            else -> null
        }

    private val hangul get() = fixedLayoutId == ShapeKeyboards.HANGUL

    private val splitTwinsPref by AppPrefs.getInstance().keyboard.splitTwins
    override val splitTwins get() = splitTwinsPref && fixedLayoutId == null

    override val splittable
        get() = fixedLayoutId == null || fixedLayoutId == ShapeKeyboards.ZHUYIN ||
            fixedLayoutId == ShapeKeyboards.CANGJIE || fixedLayoutId == ShapeKeyboards.WUBI || hangul

    /** 键帽不是字母的键盘 */
    private val signKeys = fixedLayoutId != null && ShapeKeyboards.hidesLetters(fixedLayoutId)

    /** 横屏时左边能不能再放一块数字键（注音自己就有数字，行数也对不上） */
    val sidePadFits get() = splittable && fixedLayoutId != ShapeKeyboards.ZHUYIN

    /** 英文：这次连着打的字母。只看按键，不去读输入框里的内容 */
    private val englishTyped = StringBuilder()

    /** 同上，保留大小写，给滑行学新词用 */
    private val englishCased = StringBuilder()

    /** 英文整词纠错要用的落点：在空格清空 [englishTyped] 之前单独留一份 */
    private fun trackEnglishTap(action: KeyAction, source: KeyActionListener.Source) {
        when {
            glideMode != GlideTyping.Mode.English || fixedLayoutId != null -> EnglishTapCorrector.reset()
            action is KeyAction.FcitxKeyAction && action.act.length == 1 && action.act[0].lowercaseChar() in 'a'..'z' -> {
                val real = source == KeyActionListener.Source.Keyboard
                EnglishTapCorrector.tap(
                    action.act[0].lowercaseChar(),
                    if (real) lastTapX else Float.NaN, lastTapY, currentGlideGeometry()
                )
            }
            action is KeyAction.SymAction && action.sym == KeySym(FcitxKeyMapping.FcitxKey_BackSpace) ->
                EnglishTapCorrector.erase()
            action is KeyAction.SymAction && action.sym == KeySym(FcitxKeyMapping.FcitxKey_space) ->
                EnglishTapCorrector.seal()
            action is KeyAction.CapsAction -> {}
            else -> EnglishTapCorrector.reset()
        }
    }

    private fun trackEnglish(action: KeyAction, source: KeyActionListener.Source) {
        trackEnglishTap(action, source)
        trackGlide(action)
        when {
            action is KeyAction.FcitxKeyAction && action.act.length == 1 && action.act[0].lowercaseChar() in 'a'..'z' -> {
                val c = action.act[0].lowercaseChar()
                englishTyped.append(c)
                englishCased.append(action.act)
                guessMemory.typed(c, lastTapHit)
            }
            action is KeyAction.SymAction && action.sym == KeySym(FcitxKeyMapping.FcitxKey_BackSpace) -> {
                if (englishTyped.isNotEmpty()) englishTyped.setLength(englishTyped.length - 1)
                if (englishCased.isNotEmpty()) englishCased.setLength(englishCased.length - 1)
                guessMemory.erased()
            }
            action is KeyAction.CapsAction -> {}
            else -> {
                englishTyped.setLength(0)
                englishCased.setLength(0)
                guessMemory.reset()
            }
        }
    }

    /** 告诉 [GlideLearner]：刚滑出来的词被删了、被接受了，还是改用点打了 */
    private fun trackGlide(action: KeyAction) {
        when {
            action is KeyAction.SymAction && action.sym == KeySym(FcitxKeyMapping.FcitxKey_BackSpace) ||
                action is KeyAction.DeleteSelectionAction && action.totalCnt < 0 || action is KeyAction.DeleteAllAction ->
                GlideLearner.onDeleted()
            action is KeyAction.CapsAction || action is KeyAction.DeleteSelectionAction || action is KeyAction.MoveSelectionAction -> {}
            action is KeyAction.FcitxKeyAction && action.act.length == 1 && action.act[0].lowercaseChar() in 'a'..'z' ->
                GlideLearner.settle()
            else -> {
                GlideLearner.settle()
                if (KeyboardCatalog.isEnglish(imeName) && englishTyped.length >= 2 && glideMode != null) {
                    GlideLearner.onTyped(GlideTyping.Mode.English, englishTyped.toString(), englishCased.toString())
                }
            }
        }
    }

    override fun smartTargetContext(): String? = when {
        // 大写锁定多半在打缩写，不猜；多键布局和非英语键盘不用英语/拼音盲打纠正
        fixedLayoutId != null || !SmartTarget.allowed || capsState == CapsState.Lock -> null
        glideMode == null -> null
        KeyboardCatalog.isEnglish(imeName) -> englishTyped.toString()
        imeName == "rime" && !isRimeStatusText(imeSubMode.trim()) -> TypoCorrector.typedLetters()
        else -> null
    }

    private val glidePreviewSeq = java.util.concurrent.atomic.AtomicInteger(0)
    private val glidePreviewExecutor = java.util.concurrent.Executors.newSingleThreadExecutor {
        Thread(it, "glide-preview").apply { isDaemon = true }
    }

    private fun applyCapsToEnglishWord(word: String, caps: CapsState) = when (caps) {
        CapsState.None -> word
        CapsState.Once -> word.replaceFirstChar { KeyboardCatalog.uppercaseChar(it.toString(), layoutLocale) }
        CapsState.Lock -> word.uppercase(layoutLocale)
    }

    override fun onGlideProgress(xy: FloatArray, n: Int, geometry: GlideTyping.Geometry) {
        val mode = glideMode ?: return
        val latinDict = activeLatinGlideDict()
        if (latinDict != null) {
            if (!GlideTyping.isLanguageReady(latinDict)) return
        } else if (!GlideTyping.isReady(mode)) return
        val seq = glidePreviewSeq.incrementAndGet()
        val caps = capsState
        glidePreviewExecutor.execute {
            if (seq != glidePreviewSeq.get()) return@execute
            val results = if (latinDict != null) {
                GlideTyping.decodeLanguage(xy, n, geometry, latinDict, limit = 5)
            } else {
                GlideTyping.decode(xy, n, geometry, mode, limit = 5)
            }
            val best = results.firstOrNull() ?: return@execute
            val codeText = when (mode) {
                GlideTyping.Mode.Pinyin, GlideTyping.Mode.Flypy -> best.code
                GlideTyping.Mode.English -> applyCapsToEnglishWord(best.output, caps)
            }
            val cands = results.map { r ->
                if (mode == GlideTyping.Mode.English) applyCapsToEnglishWord(r.output, caps) else r.output
            }.filter { it.isNotEmpty() }.distinct()
            post {
                if (seq == glidePreviewSeq.get()) {
                    keyActionListener?.onKeyAction(
                        KeyAction.GlidePreviewAction(codeText, cands),
                        KeyActionListener.Source.Keyboard
                    )
                }
            }
        }
    }

    override fun onGlideCancel() {
        glidePreviewSeq.incrementAndGet()
        keyActionListener?.onKeyAction(KeyAction.GlidePreviewClearAction, KeyActionListener.Source.Keyboard)
    }

    override fun onGlideGesture(xy: FloatArray, n: Int, geometry: GlideTyping.Geometry) {
        val mode = glideMode ?: return
        val latinDict = activeLatinGlideDict()
        if (latinDict != null) {
            if (!GlideTyping.isLanguageReady(latinDict)) {
                GlideTyping.whenLanguageReady(context, latinDict) {
                    post { if (activeLatinGlideDict() == latinDict) commitGlide(xy, n, geometry, mode, latinDict) }
                }
                return
            }
            commitGlide(xy, n, geometry, mode, latinDict)
            return
        }
        if (!GlideTyping.isReady(mode)) {
            // first gesture right after the keyboard started: decode it as soon as the words are loaded
            GlideTyping.whenReady(context, mode) { post { if (glideMode == mode) commitGlide(xy, n, geometry, mode, null) } }
            return
        }
        commitGlide(xy, n, geometry, mode, null)
    }

    private fun commitGlide(
        xy: FloatArray,
        n: Int,
        geometry: GlideTyping.Geometry,
        mode: GlideTyping.Mode,
        latinDict: String?
    ) {
        TypoCorrector.clear()
        GlideAlternates.clear()
        val results = if (latinDict != null) {
            GlideTyping.decodeLanguage(xy, n, geometry, latinDict, limit = 6)
        } else {
            GlideTyping.decode(xy, n, geometry, mode, limit = 6)
        }
        if (latinDict == null) GlideTrace.record(context, mode, xy, n, geometry, results)
        val best = results.firstOrNull() ?: return
        GlideLearner.onGlide(
            if (latinDict != null) null
            else GlideLearner.Gesture(mode, xy.copyOf(2 * n), n, geometry, best.code, android.os.SystemClock.elapsedRealtime())
        )
        when (mode) {
            GlideTyping.Mode.Pinyin, GlideTyping.Mode.Flypy -> {
                // runner-ups are merged into Rime's candidates once it has the best code
                GlideAlternates.set(best, results, mode = mode)
                best.code.forEach {
                    // bypass caps handling: Rime always gets lowercase key presses
                    super.onAction(KeyAction.FcitxKeyAction(it.toString()), KeyActionListener.Source.Keyboard)
                }
                GlideUndo.glidedCode(best.code)
            }
            GlideTyping.Mode.English -> {
                val caps = capsState
                val word = applyCapsToEnglishWord(best.output, caps)
                val alts = results.asSequence().drop(1)
                    .map { applyCapsToEnglishWord(it.output, caps) }
                    .filter { !it.equals(word, ignoreCase = true) }
                    .distinct().take(3).toList()
                if (caps == CapsState.Once) switchCapsState()
                super.onAction(KeyAction.GlideWordAction(word, alts), KeyActionListener.Source.Keyboard)
            }
        }
    }

    /** 能不能滑行变了也要叫一次：词典只在用得上时才加载 */
    fun prepareGlide() {
        val dictCode = LanguagePacks.dictCodeForIme(imeName)
        if (dictCode != null && LanguagePacks.installed(context, dictCode)) {
            LanguagePacks.prepareDict(context, dictCode)
        } else {
            LanguagePacks.releaseExcept(null)
        }
        val latinDict = activeLatinGlideDict()
        val kb = AppPrefs.getInstance().keyboard
        if (latinDict != null) {
            if (kb.glideNow) GlideTyping.prepareLanguage(context, latinDict)
            else GlideTyping.releaseLanguagesExcept(null)
            return
        }
        GlideTyping.releaseLanguagesExcept(null)
        val mode = glideMode
        if (mode == GlideTyping.Mode.Flypy || mode == GlideTyping.Mode.Pinyin) {
            TypoCorrector.prepare(context, mode)
        }
        // 盲打纠正和滑行输入用同一份词典，两个都关了才不用加载
        if (!kb.glideNow && kb.smartTarget.getValue() == SmartTargetLevel.Off) return
        mode?.let { GlideTyping.prepare(context, it) }
    }

    private var punctuationMapping: Map<String, String> = mapOf()
    private fun transformPunctuation(p: String) = if (signKeys) p else punctuationMapping.getOrDefault(p, p)

    /** 逗号、句号键现在打出来的是不是中文标点 */
    private var chinesePunct = false
    private var shownIme: InputMethodEntry? = null

    @Keep
    private val punctListener = ManagedPreference.OnChangeListener<Boolean> { _, _ -> shownIme?.let(::updatePunct) }

    init {
        AppPrefs.getInstance().internal.punctEnglish.registerOnChangeListener(punctListener)
    }

    private fun updatePunct(ime: InputMethodEntry) {
        val on = PunctCaps.chinese(ime)
        if (on == chinesePunct) return
        chinesePunct = on
        updatePunctuationKeys()
    }

    override fun onAction(action: KeyAction, source: KeyActionListener.Source) {
        // any key typed after a glide: its runner-up words are no longer relevant
        GlideAlternates.clear()
        var transformed = action
        when (action) {
            is KeyAction.FcitxKeyAction -> when (source) {
                KeyActionListener.Source.Keyboard -> {
                    when (capsState) {
                        CapsState.None -> {
                            val low = KeyboardCatalog.lowercaseChar(action.act, layoutLocale)
                            transformed = if (low.codePointCount(0, low.length) > 1) {
                                KeyAction.CommitAction(low)
                            } else {
                                action.copy(act = low)
                            }
                        }
                        CapsState.Once -> {
                            val up = KeyboardCatalog.uppercaseChar(action.act, layoutLocale)
                            transformed = if (up.codePointCount(0, up.length) > 1) {
                                KeyAction.CommitAction(up)
                            } else {
                                action.copy(
                                    act = up,
                                    states = KeyStates(KeyState.Virtual, KeyState.Shift)
                                )
                            }
                            switchCapsState()
                        }
                        CapsState.Lock -> {
                            val up = KeyboardCatalog.uppercaseChar(action.act, layoutLocale)
                            transformed = if (up.codePointCount(0, up.length) > 1) {
                                KeyAction.CommitAction(up)
                            } else {
                                action.copy(
                                    act = up,
                                    // 韩语引擎见到大写锁定会把字母换回小写，锁定时也按 Shift 送
                                    states = KeyStates(KeyState.Virtual, if (hangul) KeyState.Shift else KeyState.CapsLock)
                                )
                            }
                        }
                    }
                }
                KeyActionListener.Source.Popup -> {
                    if (capsState == CapsState.Once) {
                        switchCapsState()
                    }
                    // 长按选出来的数字、字母直接上屏；交给引擎会被当成注音或字根
                    if (signKeys) transformed = KeyAction.CommitAction(action.act)
                    if (hangul) ShapeKeyboards.hangulKeyOf(action.act)?.let {
                        transformed = action.copy(act = it, states = KeyStates(KeyState.Virtual, KeyState.Shift))
                    }
                }
            }
            is KeyAction.CapsAction ->
                if (separating) transformed = KeyAction.FcitxKeyAction("'") else switchCapsState(action.lock)
            else -> {}
        }
        trackEnglish(transformed, source)
        val typoMode = glideMode
        if ((typoMode == GlideTyping.Mode.Flypy || typoMode == GlideTyping.Mode.Pinyin) &&
            transformed is KeyAction.FcitxKeyAction
        ) {
            if (source == KeyActionListener.Source.Keyboard &&
                transformed.act.length == 1 &&
                transformed.act[0] in 'a'..'z'
            ) {
                TypoCorrector.recordTap(
                    transformed.act[0],
                    lastTapX,
                    lastTapY,
                    currentGlideGeometry(),
                    lastTapHit
                )
            } else {
                TypoCorrector.clear()
            }
        }
        super.onAction(transformed, source)
    }

    override fun onAttach() {
        triggerLegacyMigrationOnce(context)
        englishTyped.setLength(0)
        englishCased.setLength(0)
        prepareGlide()
        capsState = CapsState.None
        updateCapsButtonIcon()
        updateAlphabetKeys()
        // 下滑动作可能刚在设置里改过
        refreshSwipeDistance()
        updatePunctuationKeys()
    }

    override fun onReturnDrawableUpdate(returnDrawable: Int) {
        `return`.img.imageResource = returnDrawable
    }

    override fun onPunctuationUpdate(mapping: Map<String, String>) {
        punctuationMapping = mapping
        updatePunctuationKeys()
    }

    override fun onInputMethodUpdate(ime: InputMethodEntry) {
        imeName = ime.uniqueName
        imeSubMode = ime.subMode.run { "$name $label" }
        if (ime.uniqueName == "rime" && !isRimeStatusText(ime.subMode.name)) {
            org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.lastRimeSchema = ime.subMode.name
        }
        TypoCorrector.clear()
        prepareGlide()
        // Gboard style space bar label, plus a small signature so it is not mistaken for Gboard:
        // "雾凇拼音" and a tiny terracotta dot (same accent as the PC Weasel theme)
        space.mainText.text = spaceLabel(ime)
        // subtle terracotta dot, only noticeable when looking closely
        space.setSignatureDot(0xB3D97757.toInt(), 3f)
        shownIme = ime
        updatePunct(ime)
        lang.showLanguage(ime, theme)
        if (capsState != CapsState.None) {
            switchCapsState()
        }
    }

    private fun transformPopupPreview(c: String): String {
        if (c.length != 1) return c
        if (c[0].isLetter()) return transformAlphabet(c)
        return PunctCaps.of(transformPunctuation(c), chinesePunct)
    }

    /** 滑动能打出来的，长按菜单里也放一份：键帽上的小符号、用户自己设的文字 */
    private fun swipeExtras(label: String): List<String> {
        val symbol = textKeys.firstNotNullOfOrNull { k ->
            (k.def as? KeyDef.Appearance.AltText)?.takeIf { it.displayText.equals(label, true) }?.altText
        }
        return listOfNotNull(symbol?.takeIf { it.isNotBlank() }) + KeySwipeActions.textsOf(label[0].lowercaseChar())
    }

    override fun onPopupAction(action: PopupAction) {
        val newAction = when (action) {
            is PopupAction.PreviewAction -> action.copy(content = transformPopupPreview(action.content))
            is PopupAction.PreviewUpdateAction -> action.copy(content = transformPopupPreview(action.content))
            is PopupAction.ShowKeyboardAction -> {
                when (action.keyboard) {
                    is KeyDef.Popup.Keyboard.Preset -> {
                        val label = action.keyboard.label
                        if (label.length == 1 && label[0].isLetter())
                            action.copy(
                                keyboard = action.keyboard.copy(
                                    label = transformAlphabet(label),
                                    extra = swipeExtras(label)
                                )
                            )
                        else action
                    }
                    is KeyDef.Popup.Keyboard.Explicit -> {
                        if (capsState == CapsState.None) action
                        else action.copy(
                            keyboard = KeyDef.Popup.Keyboard.Explicit(
                                action.keyboard.items.map { item ->
                                    if (item.length == 1 && item[0].isLetter()) transformAlphabet(item)
                                    else item
                                }.toTypedArray()
                            )
                        )
                    }
                }
            }
            else -> action
        }
        super.onPopupAction(newAction)
    }

    private fun switchCapsState(lock: Boolean = false) {
        autoCapped = false
        capsState =
            if (lock) {
                when (capsState) {
                    CapsState.Lock -> CapsState.None
                    else -> CapsState.Lock
                }
            } else {
                when (capsState) {
                    CapsState.None -> CapsState.Once
                    else -> CapsState.None
                }
            }
        updateCapsButtonIcon()
        updateAlphabetKeys()
    }

    private fun updateCapsButtonIcon() {
        caps?.img?.apply {
            if (separating) {
                setImageDrawable(separatorIcon)
                caps?.contentDescription = "分词"
                return
            }
            imageResource = when (capsState) {
                CapsState.None -> R.drawable.ic_capslock_none
                CapsState.Once -> R.drawable.ic_capslock_once
                CapsState.Lock -> R.drawable.ic_capslock_lock
            }
            caps?.contentDescription = null
        }
    }

    // ---- 全拼打字途中，大写键临时变成「分词」
    private val capsSeparator by AppPrefs.getInstance().keyboard.capsSeparator
    private var separating = false
    private val separatorIcon by lazy {
        org.fcitx.fcitx5.android.input.status.GlyphDrawable("分词", resources.displayMetrics.density)
    }

    /** @param composing 正在打、还没上屏 */
    fun onCompositionState(composing: Boolean) {
        val on = composing && capsSeparator && capsState == CapsState.None && fixedLayoutId == null &&
            (imeName == "pinyin" || imeName == "rime" && rimeGlideMode(imeSubMode) == GlideTyping.Mode.Pinyin)
        if (on == separating) return
        separating = on
        updateCapsButtonIcon()
    }

    private fun updateLangSwitchKey(visible: Boolean) {
        // 滑行布局的列要对齐，隐藏语言键时留出空位
        val hidden = if (layoutSpec.compactGlide) View.INVISIBLE else View.GONE
        lang.visibility = if (visible) View.VISIBLE else hidden
    }

    private fun updateAlphabetKeys() {
        textKeys.forEach {
            val def = it.def as? KeyDef.Appearance.AltText ?: return@forEach
            val str = def.displayText
            if (str.length != 1 || !str[0].isLetter()) return@forEach
            val displayed = if (keepLettersUppercase && !hangul) {
                KeyboardCatalog.uppercaseChar(str, layoutLocale)
            } else {
                transformAlphabet(str)
            }
            it.mainText.text = displayed
            // 大写字形占满升部高度，略微收小字号即可与右上角数字保持与 Gboard 一致的留白；超过 10 列的窄键同步微缩
            val narrow = def.percentWidth > 0f && def.percentWidth < 0.088f
            val isUpper = displayed.firstOrNull()?.isUpperCase() == true
            val sizeSp = when {
                narrow && isUpper -> 19.5f
                narrow -> 22f
                isUpper -> 21.5f
                else -> def.textSize
            }
            it.mainText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, sizeSp)
        }
    }

    private fun updatePunctuationKeys() {
        textKeys.forEach {
            if (it is AltTextKeyView) {
                it.def as KeyDef.Appearance.AltText
                val dir = AppPrefs.getInstance().keyboard.swipeSymbolDirection.getValue()
                val letter = it.def.displayText.singleOrNull()?.lowercaseChar()
                val symbol = transformPunctuation(it.def.altText)
                val down = letter?.let { c -> KeySwipeActions.get(c, false, dir) }
                val up = if (dir == SwipeSymbolDirection.Both) letter?.let { c -> KeySwipeActions.get(c, true, dir) } else down
                if (dir == SwipeSymbolDirection.Both && up?.short != down?.short) {
                    // 上滑和下滑不一样：上滑的标在上面，下滑的标在下面
                    it.setHint(up?.short ?: symbol, up != null, down?.short ?: symbol)
                } else {
                    it.setHint(down?.short ?: symbol, down != null)
                }
            } else {
                it.def as KeyDef.Appearance.Text
                val str = it.def.displayText
                if (str.length != 1 || str[0].run { isLetter() || isWhitespace() }) return@forEach
                PunctCaps.show(it, PunctCaps.of(transformPunctuation(str), chinesePunct))
            }
        }
    }

}