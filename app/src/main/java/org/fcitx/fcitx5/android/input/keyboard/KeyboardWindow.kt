/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.transition.Slide
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.ifboard.EmailSuffix
import org.fcitx.fcitx5.android.ifboard.LanguagePacks
import org.fcitx.fcitx5.android.ifboard.WordLearner
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.broadcast.ReturnKeyDrawableComponent
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputView
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.picker.PickerWindow
import org.fcitx.fcitx5.android.input.preedit.PreeditComponent
import org.fcitx.fcitx5.android.input.popup.PopupActionListener
import org.fcitx.fcitx5.android.input.popup.PopupComponent
import org.fcitx.fcitx5.android.input.wm.EssentialWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.mechdancer.dependency.manager.must
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent

class KeyboardWindow : InputWindow.SimpleInputWindow<KeyboardWindow>(), EssentialWindow,
    InputBroadcastReceiver {

    private val service by manager.inputMethodService()
    private val horizontalCandidate: org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent by manager.must()
    private val fcitx by manager.fcitx()
    private val inputView by manager.inputView()
    private val theme by manager.theme()
    private val commonKeyActionListener: CommonKeyActionListener by manager.must()
    private val windowManager: InputWindowManager by manager.must()
    private val popup: PopupComponent by manager.must()
    private val bar: KawaiiBarComponent by manager.must()
    private val preedit: PreeditComponent by manager.must()
    private val returnKeyDrawable: ReturnKeyDrawableComponent by manager.must()

    companion object : EssentialWindow.Key

    override val key: EssentialWindow.Key
        get() = KeyboardWindow

    override fun enterAnimation(lastWindow: InputWindow) = androidx.transition.Fade().apply {
        duration = 120
    }.takeIf {
        // disable animation switching between picker
        lastWindow !is PickerWindow
    }

    override fun exitAnimation(nextWindow: InputWindow) =
        super.exitAnimation(nextWindow).takeIf {
            // disable animation switching to the symbol picker
            !(nextWindow is PickerWindow && nextWindow.key == PickerWindow.Key.Symbol)
        }

    override fun animateEnter(lastWindow: InputWindow) =
        !(lastWindow is PickerWindow && lastWindow.key == PickerWindow.Key.Symbol)

    private lateinit var keyboardView: FrameLayout

    private val keyboards: HashMap<String, BaseKeyboard> by lazy {
        hashMapOf(
            GboardSymbolKeyboard.Page1Name to GboardSymbolKeyboard(context, theme, 1),
            GboardSymbolKeyboard.Page2Name to GboardSymbolKeyboard(context, theme, 2)
        )
    }
    /** 九宫格数字键盘：从九键打开的和从字母键盘打开的，按键形状可以不一样 */
    private val numberPads = HashMap<Boolean, NumberKeyboard>()
    private var numberPad: NumberKeyboard? = null
    private var currentKeyboardName = ""
    private var lastSymbolType: String by AppPrefs.getInstance().internal.lastSymbolLayout

    /** 按输入法唯一名或 Rime 方案名缓存对应的文字/专用键盘（用到时才创建） */
    private val textKeyboards = HashMap<String, BaseKeyboard>()
    private var textLayout = KeyboardCatalog.defaultEnglish.uniqueName
    private var punctuationMapping: Map<String, String>? = null

    private fun textLayoutFor(ime: InputMethodEntry): String =
        TextKeyboard.layoutKeyFor(ime)

    /** 相邻两排按键之间的缝，在屏幕上的高度 */
    fun seamsOnScreen(): List<Int> = currentKeyboard?.takeIf { it.isShown }?.seamsOnScreen().orEmpty()

    private val currentKeyboard: BaseKeyboard?
        get() = if (currentKeyboardName == TextKeyboard.Name) {
            textKeyboards.getOrPut(textLayout) { TextKeyboard.createForLayoutKey(context, theme, textLayout) }
        } else if (currentKeyboardName == NumberKeyboard.Name) numberPad else keyboards[currentKeyboardName]

    /** 正在用的九键键盘，别的键盘时是 null */
    val t9Keyboard: T9Keyboard? get() = currentKeyboard as? T9Keyboard

    /** 正在用的带左侧拼音筛选列的键盘（九键、开启左侧选拼音的 14/18 键） */
    val syllablePickerKeyboard: SyllablePickerKeyboard? get() = currentKeyboard as? SyllablePickerKeyboard

    /** 切换输入法或 Rime 方案后，换成对应的文字/九键/多键布局 */
    private fun syncTextLayout(ime: InputMethodEntry) {
        if (currentKeyboardName != TextKeyboard.Name || textLayoutFor(ime) == textLayout) return
        detachCurrentLayout()
        attachLayout(TextKeyboard.Name)
    }

    private val englishAssist by lazy { EnglishAssist(service) }
    private val spanishAssist by lazy { SpanishAssist(service) }
    private val autoCapsHandler = Handler(Looper.getMainLooper())
    private var autoCapsScheduled = false
    private var pendingSelStart = -1
    private var pendingSelEnd = -1
    private val autoCapsRunnable = Runnable {
        autoCapsScheduled = false
        val s = pendingSelStart
        val e = pendingSelEnd
        pendingSelStart = -1
        pendingSelEnd = -1
        (currentKeyboard as? TextKeyboard)?.setAutoCaps(englishAssist.shouldAutoCap(s, e))
    }

    private fun scheduleUpdateAutoCaps(selStart: Int = -1, selEnd: Int = -1) {
        if (selStart >= 0 && selEnd >= 0) {
            pendingSelStart = selStart
            pendingSelEnd = selEnd
        }
        if (!autoCapsScheduled) {
            autoCapsScheduled = true
            autoCapsHandler.post(autoCapsRunnable)
        }
    }

    private val keyActionListener = KeyActionListener { it, source ->
        when (it) {
            is KeyAction.GlidePreviewAction -> {
                preedit.showGlidePreview(it.code)
                bar.showGlideCandidates(it.candidates)
                return@KeyActionListener
            }
            is KeyAction.GlidePreviewClearAction -> {
                preedit.showGlidePreview("")
                bar.clearGlideCandidates()
                return@KeyActionListener
            }
            else -> {}
        }
        // a new key after an English glide: its replacement suggestions are gone
        if (glideAltWord != null) {
            glideAltWord = null
            bar.clearGlideCandidates()
        }
        // 退格键每次松手都先来一个「左滑删了 0 个字」，那不算按了别的键
        val glided = if (it is KeyAction.DeleteSelectionAction && it.totalCnt == 0) null else GlideUndo.take()
        if (glided != null && it is KeyAction.SymAction && it.sym.sym == FcitxKeyMapping.FcitxKey_BackSpace &&
            deleteGlided(glided, it, source)
        ) return@KeyActionListener
        if (englishAssist.beforeKeyAction(it)) return@KeyActionListener
        if (spanishAssist.beforeKeyAction(it, preeditActive) { clearTokenCompletion() }) return@KeyActionListener
        if (it is KeyAction.GlideWordAction) {
            spanishAssist.clearUndo()
            // Gboard: a glided word gets a space in front when it follows another word
            val before = service.currentInputConnection?.getTextBeforeCursor(1, 0)?.lastOrNull()
            val space = before != null && (before.isLetterOrDigit() || before in ".,!?;:")
            commonKeyActionListener.listener.onKeyAction(
                KeyAction.CommitAction(if (space) " ${it.word}" else it.word), source
            )
            GlideUndo.glidedWord(it.word)
            if (it.alternates.isNotEmpty()) {
                glideAltWord = it.word
                bar.showGlideAlternates(it.word, it.alternates) { alt -> replaceGlidedWord(alt) }
            }
            return@KeyActionListener
        }
        val symbols = currentKeyboard as? GboardSymbolKeyboard
        when {
            it is KeyAction.LayoutSwitchAction -> switchLayout(it.act)
            it is KeyAction.CommitAction && symbols?.chinese == true -> {
                // 问应用要一次光标前的字要等它回话，用得着才问
                val before = if (PunctCaps.looksBack(it.text)) service.currentInputConnection?.getTextBeforeCursor(1, 0)?.lastOrNull() else null
                commonKeyActionListener.listener.onKeyAction(
                    it.copy(text = PunctCaps.typedOnSymbolPage(it.text, before, chinese = true)), source
                )
            }
            else -> commonKeyActionListener.listener.onKeyAction(it, source)
        }
    }

    // ---------------------------------------------------------------- 数字 / 符号后的词条补全
    // 打「demo123」时，引擎遇到数字就把 demo 上屏、候选清空；这里改看光标前的整串，接着给出词条

    private var tokenShown: String? = null
    private val tokenRunnable = Runnable { updateTokenCompletion() }

    private fun scheduleTokenCompletion() {
        autoCapsHandler.removeCallbacks(tokenRunnable)
        autoCapsHandler.postDelayed(tokenRunnable, 30)
    }

    private fun clearTokenCompletion() {
        if (tokenShown == null) return
        tokenShown = null
        bar.clearGlideCandidates()
    }

    private fun updateTokenCompletion() {
        if (glideAltWord != null) return
        if (!windowManager.isAttached(this)) return clearTokenCompletion()
        val info = service.currentInputEditorInfo
        val learn = !preeditActive && WordLearner.allowedFor(info)
        val mail = EmailSuffix.enabled
        val before = (if (learn || mail) service.currentInputConnection?.getTextBeforeCursor(64, 0) else null)
            ?: return clearTokenCompletion()
        val ime = fcitx.runImmediately { inputMethodEntryCached }.uniqueName
        val hit = if (!learn) null
        else if (spanishAssist.hasAnyAssistEnabled) spanishAssist.candidatesForCursor(before)
        else LanguagePacks.completeBeforeCursor(context, ime, before) ?: WordLearner.completeToken(before)
        // 中文键盘接着打字母就是在打拼音，候选栏要让出来
        val suffix = EmailSuffix.onText(context, info, before)
            ?.takeIf { !preeditActive || ime.startsWith("keyboard-") }
        if (hit == null && suffix == null) return clearTokenCompletion()
        val words = hit?.second.orEmpty()
        val domains = suffix?.second.orEmpty().filter { d -> words.none { it.endsWith("@$d", ignoreCase = true) } }
        tokenShown = hit?.first ?: suffix?.first
        bar.showCompletions(words + domains) { word ->
            if (hit != null && word in words) replaceToken(hit.first, word)
            else if (suffix != null) finishEmail(suffix.first, word)
        }
    }

    /** 把 @ 后面已经打了的几个字母换成完整的后缀 */
    private fun finishEmail(partial: String, domain: String) {
        clearTokenCompletion()
        val composing = preeditActive
        if (composing) service.finishComposing()
        val ic = service.currentInputConnection ?: return
        if (ic.getTextBeforeCursor(partial.length + 1, 0)?.toString() != "@$partial") return
        ic.beginBatchEdit()
        ic.deleteSurroundingText(partial.length, 0)
        ic.commitText(domain, 1)
        ic.endBatchEdit()
        if (composing) fcitx.launchOnReady { it.reset() }
        EmailSuffix.onPicked(context, domain)
    }

    private fun replaceToken(token: String, word: String) {
        clearTokenCompletion()
        spanishAssist.clearUndo()
        val ic = service.currentInputConnection ?: return
        if (ic.getTextBeforeCursor(token.length, 0)?.toString() != token) return
        ic.beginBatchEdit()
        ic.deleteSurroundingText(token.length, 0)
        ic.commitText("$word ", 1)
        ic.endBatchEdit()
        // 学词本只收英文：别的语言选中的词不记进去，免得混进英文联想
        if (LanguagePacks.dictCodeForIme(fcitx.runImmediately { inputMethodEntryCached }.uniqueName) == null) {
            org.fcitx.fcitx5.android.ifboard.DictLearnManager.onEnglishWordCommitted(context, word, withTrailingSpace = true)
        }
    }

    private var preeditActive = false

    override fun onInputPanelUpdate(data: org.fcitx.fcitx5.android.core.FcitxEvent.InputPanelEvent.Data) {
        (currentKeyboard as? T9Keyboard)?.syncPreedit(data.preedit.toString())
    }

    override fun onClientPreeditUpdate(data: org.fcitx.fcitx5.android.core.FormattedText) {
        (currentKeyboard as? T9Keyboard)?.syncPreedit(data.toString())
    }

    override fun onPreeditEmptyStateUpdate(empty: Boolean) {
        preeditActive = !empty
        (currentKeyboard as? SyllablePickerKeyboard)?.onCompositionState(!empty)
        (currentKeyboard as? TextKeyboard)?.onCompositionState(!empty)
        if (!empty) clearTokenCompletion() else scheduleTokenCompletion()
    }

    // the last English glided word while its alternates are shown in the bar
    private var glideAltWord: String? = null

    /** 滑行后第一下退格：删掉整个滑出来的词。前面自动补的空格留着，接着打正好用得上 */
    private fun deleteGlided(last: GlideUndo.Last, action: KeyAction, source: KeyActionListener.Source): Boolean {
        if (!AppPrefs.getInstance().keyboard.glideDeleteWord.getValue()) return false
        if (last.english) {
            val ic = service.currentInputConnection ?: return false
            if (ic.getTextBeforeCursor(last.text.length, 0)?.toString() != last.text) return false
            val ok = ic.deleteSurroundingText(last.text.length, 0)
            if (ok) org.fcitx.fcitx5.android.ifboard.DictLearnManager.onWordDeleted(context, last.text)
            return ok
        }
        val keys = fcitx.runImmediately {
            GlideUndo.keysToErase(last.text, inputPanelCached.preedit.toString(), clientPreeditCached.toString())
        }
        repeat(keys) { commonKeyActionListener.listener.onKeyAction(action, source) }
        return keys > 0
    }

    private fun replaceGlidedWord(alt: String) {
        val old = glideAltWord ?: return
        GlideUndo.clear()
        glideAltWord = null
        bar.clearGlideCandidates()
        val ic = service.currentInputConnection ?: return
        // only replace when the cursor is still right after the glided word
        if (ic.getTextBeforeCursor(old.length, 0)?.toString() != old) return
        ic.beginBatchEdit()
        ic.deleteSurroundingText(old.length, 0)
        ic.commitText(alt, 1)
        ic.endBatchEdit()
        // 滑行猜错被改选：记住，下次同样的手势更偏向这个词
        GlideLearner.onPicked(GlideTyping.Mode.English, GlideTyping.englishCode(alt), alt)
    }

    private val popupActionListener: PopupActionListener by lazy {
        popup.listener
    }

    // This will be called EXACTLY ONCE
    override fun onCreateView(): View {
        keyboardView = SlideFrame(context).apply { id = R.id.keyboard_view }
        // 键盘马上按现在的设置排，要现在就记下：等到第一次弹出才记，中间改过的就比不出来了
        rowSettings = currentRowSettings()
        attachLayout(TextKeyboard.Name)
        return Rows(context).apply { addView(keyboardView, ViewGroup.LayoutParams(-1, -1)) }
    }

    /**
     * 上面是单独的一排数字（没有就不占地方），剩下的都给键盘。
     * 单手模式恢复全宽时，键盘会停在原来的宽度，所以摆放时总按眼前的大小再量一次
     */
    private class Rows(context: android.content.Context) : ViewGroup(context) {
        init {
            isMotionEventSplittingEnabled = true
        }

        private val keys get() = getChildAt(childCount - 1)
        private val row get() = getChildAt(0).takeIf { childCount > 1 && it.visibility != GONE }

        private fun measureRows(w: Int, h: Int): Int {
            fun exactly(v: Int) = MeasureSpec.makeMeasureSpec(v.coerceAtLeast(0), MeasureSpec.EXACTLY)
            val top = row?.layoutParams?.height ?: 0
            row?.measure(exactly(w), exactly(top))
            keys.measure(exactly(w), exactly(h - top))
            return top
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            measureRows(w, h)
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var top = row?.layoutParams?.height ?: 0
            // 大小对得上就不重量：整个键盘三十多个键，量一遍要几毫秒
            val fits = keys.measuredWidth == r - l && keys.measuredHeight == (b - t - top).coerceAtLeast(0) &&
                row?.let { it.measuredWidth == r - l && it.measuredHeight == top } != false
            if (!fits) top = measureRows(r - l, b - t)
            row?.layout(0, 0, r - l, top)
            keys.layout(0, top, r - l, b - t)
        }
    }

    /** 输入密码时字母上面单独的一排数字；没用到就不建 */
    private var ownRow: org.fcitx.fcitx5.android.input.bar.ui.idle.NumberRow? = null

    /** 「?123」和九宫格自己就有数字，那时收起这一排，按键高一点，键盘总高不变 */
    fun syncOwnRow() {
        val on = bar.wantsOwnRow && currentKeyboardName == TextKeyboard.Name && !hasSidePad
        if (!on) {
            ownRow?.visibility = View.GONE
            return
        }
        val row = ownRow ?: org.fcitx.fcitx5.android.input.bar.ui.idle.NumberRow(context, theme, keys = true).also {
            ownRow = it
            it.keyActionListener = commonKeyActionListener.listener
            it.popupActionListener = popupActionListener
            (keyboardView.parent as ViewGroup).addView(it, 0, ViewGroup.LayoutParams(-1, inputView.ownRowPx))
        }
        val height = inputView.ownRowPx
        if (row.layoutParams.height != height) row.layoutParams = ViewGroup.LayoutParams(-1, height)
        row.visibility = View.VISIBLE
    }

    /** 字母旁边已经有一块数字区，就不用再加一排 */
    val hasSidePad: Boolean
        get() {
            // 切到「?123」时照旧算，键盘的高度才不会跟着变
            val frame = keyboardView as SlideFrame
            if (currentKeyboardName == TextKeyboard.Name) sidePadBeside =
                frame.wantsSidePad(frame.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels)
            return sidePadBeside
        }

    private var sidePadBeside = false

    /** 字母分开、合上时，上面那排数字跟着一起 */
    private fun relayoutOwnRow() {
        ownRow?.let {
            it.invalidateKeyMetrics()
            it.requestLayout()
        }
    }

    private fun detachCurrentLayout() {
        currentKeyboard?.also {
            it.onDetach()
            keyboardView.removeView(it)
            it.keyActionListener = null
            it.popupActionListener = null
        }
    }

    /** 长按地球键弹出的滑选列表：Ifboard 里的每个方案 / 键盘，最后一项「更多…」打开完整面板 */
    private fun showImeSlidePicker(kb: BaseKeyboard, v: KeyView) {
        v.updateBounds()
        val bounds = android.graphics.Rect(v.bounds)
        val ctx = context
        fcitx.launchOnReady { api ->
            val entries = org.fcitx.fcitx5.android.input.dialog.InputMethodData.resolve(api, service).filter { !it.ime }
            val currentEntry = api.inputMethodEntryCached
            val current = currentEntry.uniqueName
            val sw = org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow
            val latinLabel = runCatching { api.translate("Latin Mode", "fcitx5-rime") }.getOrNull()
            val actions = runCatching { api.statusArea() }.getOrElse { api.statusAreaActionsCached }
            val live = sw.extractRimeSchemas(actions, latinLabel)
            val schemas = if (entries.any { it.uniqueName == "rime" })
                sw.pickRimeSchemas(live, WordLearner.rimeDir(ctx), sw.defaultSharedRimeDir()) else emptyList()
            val fromAction = actions.firstOrNull { it.name == sw.RIME_IM_ACTION }?.shortText
            val activeSchema = sw.resolveActiveRimeSchema(
                currentIme = current,
                subModeName = currentEntry.subMode.name,
                actionShortText = fromAction,
                schemas = schemas,
                latinLabel = latinLabel
            )
            val model = sw.buildSlidePickerModel(
                ownEntries = entries,
                currentIme = current,
                activeRimeSchema = activeSchema,
                enabledRimeSchemas = schemas,
                formatRimeName = { org.fcitx.fcitx5.android.ifboard.WanxiangDict.schemaName(ctx, it) },
                formatOtherName = KeyboardCatalog::displayNameOf
            )
            val labels = ArrayList<String>(model.items.size + 1)
            val picks = ArrayList<() -> Unit>(model.items.size + 1)
            model.items.forEach { item ->
                labels += item.displayName
                val pick: () -> Unit = if (item.rimeSchema != null) {
                    { sw.activateRimeSchema(fcitx, current, item.rimeSchema) }
                } else {
                    { fcitx.launchOnReady { it.activateIme(item.uniqueName) } }
                }
                picks.add(pick)
            }
            labels += "更多…"
            picks += { windowManager.attachWindow(org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow()) }
            val selected = model.selectedIndex
            ContextCompat.getMainExecutor(service).execute {
                // 列表还没出来手指就松开了（那时已经打开了完整面板）
                if (!kb.isImeSlideActive(v)) return@execute
                popupActionListener.onPopupAction(
                    org.fcitx.fcitx5.android.input.popup.PopupAction.ShowChoiceAction(v.id, labels, bounds, selected) { i ->
                        picks.getOrNull(i)?.invoke()
                    }
                )
            }
        }
    }

    private fun attachLayout(target: String) {
        val ime = fcitx.runImmediately { inputMethodEntryCached }
        currentKeyboardName = target
        if (target == TextKeyboard.Name) textLayout = textLayoutFor(ime)
        if (target == NumberKeyboard.Name) {
            val besideT9 = textLayoutFor(ime) == TextKeyboard.T9_LAYOUT
            numberPad = numberPads.getOrPut(besideT9) { NumberKeyboard(context, theme, besideT9) }
        }
        currentKeyboard?.let {
            it.keyActionListener = keyActionListener
            it.onCursorPad = service::setCursorPad
            it.candidateSlider = horizontalCandidate.slider
            it.imeSlidePicker = { v -> showImeSlidePicker(it, v) }
            it.holdVoice = inputView.holdVoice
            it.popupActionListener = popupActionListener
            keyboardView.apply { add(it, lParams(matchParent, matchParent)) }
            it.onAttach()
            it.onReturnDrawableUpdate(returnKeyDrawable.resourceId)
            if (it is TextKeyboard) punctuationMapping?.let(it::onPunctuationUpdate)
            it.onInputMethodUpdate(ime)
        }
    }

    private val internalPrefs = AppPrefs.getInstance().internal
    private val rememberNumberPad = AppPrefs.getInstance().keyboard.rememberNumberPad

    fun switchLayout(to: String, remember: Boolean = true) {
        val requested = to.ifEmpty { lastSymbolType }
        ContextCompat.getMainExecutor(service).execute {
            // 「符」键：一定去符号页
            var target = if (requested == BottomRow.Symbols) GboardSymbolKeyboard.Page1Name else requested
            val symbolPages = setOf(GboardSymbolKeyboard.Page1Name, GboardSymbolKeyboard.Page2Name)
            // 从字母键盘按 ?123：上次停在九宫格数字，就直接打开九宫格
            if (requested == GboardSymbolKeyboard.Page1Name && currentKeyboardName == TextKeyboard.Name &&
                rememberNumberPad.getValue() && internalPrefs.lastNumberLayout.getValue() == NumberKeyboard.Name
            ) target = NumberKeyboard.Name
            // 只记用户自己在符号页和九宫格之间的切换（数字输入框自动弹出的九宫格不算）
            if (remember) {
                if (target == NumberKeyboard.Name && currentKeyboardName in symbolPages)
                    internalPrefs.lastNumberLayout.setValue(NumberKeyboard.Name)
                else if (target in symbolPages && currentKeyboardName == NumberKeyboard.Name)
                    internalPrefs.lastNumberLayout.setValue(GboardSymbolKeyboard.Page1Name)
            }
            if (target == TextKeyboard.Name || target == NumberKeyboard.Name || keyboards.containsKey(target)) {
                if (remember && target != TextKeyboard.Name) {
                    lastSymbolType = target
                }
                if (target == currentKeyboardName) return@execute
                detachCurrentLayout()
                attachLayout(target)
                if (windowManager.isAttached(this)) {
                    notifyBarLayoutChanged()
                }
            } else {
                if (remember) {
                    lastSymbolType = PickerWindow.Key.Symbol.name
                }
                windowManager.attachWindow(PickerWindow.Key.Symbol)
            }
        }
    }

    override fun onStartInput(info: EditorInfo, capFlags: CapabilityFlags) {
        val targetLayout = when (info.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER -> NumberKeyboard.Name
            InputType.TYPE_CLASS_PHONE -> NumberKeyboard.Name
            else -> TextKeyboard.Name
        }
        switchLayout(targetLayout, remember = false)
        EmailSuffix.onLeave(context)
        GlideLearner.reset()
        GlideUndo.clear()
        GlideLearner.allowed = GlideLearner.enabled(context) && WordLearner.allowedFor(info)
        if (glideAltWord != null) {
            glideAltWord = null
            bar.clearGlideCandidates()
        }
        englishAssist.onStartInput(info)
        spanishAssist.onStartInput(info)
        SmartTarget.onStartInput(info)
        scheduleUpdateAutoCaps()
    }

    override fun onSelectionUpdate(start: Int, end: Int) {
        scheduleUpdateAutoCaps(start, end)
        spanishAssist.onSelectionUpdate(start, end)
        if (start == end) scheduleTokenCompletion() else clearTokenCompletion()
    }

    private val recentStore = AppPrefs.getInstance().internal.recentInputMethods
    private val recentInputMethods by lazy { RecentInputMethods(recentStore.getValue()) }

    private fun rememberIme(ime: InputMethodEntry) {
        if (ime.uniqueName.isBlank()) return
        val schema = if (ime.uniqueName == "rime") {
            ime.subMode.name.takeUnless { TextKeyboard.isRimeStatusText(it) }
                ?: org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.knownRimeSchema(context).orEmpty()
        } else ""
        if (recentInputMethods.onSwitched(ImeRef(ime.uniqueName, schema), android.os.SystemClock.uptimeMillis())) {
            recentStore.setValue(recentInputMethods.encode())
        }
    }

    private suspend fun org.fcitx.fcitx5.android.core.FcitxAPI.applySwitchTarget(
        current: String,
        target: org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.SwitchTarget,
        showAddPrompt: Boolean
    ) {
        val sw = org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow
        when (target) {
            is org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.SwitchTarget.EnumerateFcitx ->
                enumerateIme()
            is org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.SwitchTarget.ActivateIme ->
                activateIme(target.uniqueName)
            is org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.SwitchTarget.ActivateRimeSchema ->
                sw.activateRimeSchema(fcitx, current, target.schema)
            is org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.SwitchTarget.ShowAddMorePrompt ->
                if (showAddPrompt) {
                    ContextCompat.getMainExecutor(service).execute {
                        service.showDialog(org.fcitx.fcitx5.android.input.dialog.AddMoreInputMethodsPrompt.build(service))
                    }
                }
        }
    }

    /** 按序轮换已启用的输入法 / 已启用的中文方案（绝不轮换未启用方案，其他语言照常） */
    fun enumerateInputMethod(showAddPrompt: Boolean = true) {
        service.postFcitxJob {
            val enabled = enabledIme().map { it.uniqueName }
            val currentEntry = inputMethodEntryCached
            val current = currentEntry.uniqueName
            val sw = org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow
            val rime = "rime" in enabled
            val latinLabel = if (rime) runCatching { translate("Latin Mode", "fcitx5-rime") }.getOrNull() else null
            val actions = if (rime) runCatching { statusArea() }.getOrElse { statusAreaActionsCached } else emptyArray()
            val schemas = if (rime) {
                sw.pickRimeSchemas(sw.extractRimeSchemas(actions, latinLabel), WordLearner.rimeDir(context), sw.defaultSharedRimeDir())
            } else emptyList()
            val fromAction = if (rime) actions.firstOrNull { it.name == sw.RIME_IM_ACTION }?.shortText else null
            val currentSchema = if (rime) {
                sw.resolveActiveRimeSchema(current, currentEntry.subMode.name, fromAction, schemas, latinLabel)
            } else ""
            val target = sw.resolveEnumerateSwitch(
                enabledImes = enabled,
                currentIme = current,
                currentRimeSchema = currentSchema,
                lastEngineRimeSchema = sw.lastRimeSchema,
                enabledRimeSchemas = schemas
            )
            applySwitchTarget(current, target, showAddPrompt)
        }
    }

    /** 在现在用的和上一次用的输入法之间来回切；上一次的已经删掉、或者还没换过，就照常轮换 */
    fun switchToLastUsedIme() {
        val last = recentInputMethods.previous
        service.postFcitxJob {
            val enabled = enabledIme().map { it.uniqueName }
            val currentEntry = inputMethodEntryCached
            val current = currentEntry.uniqueName
            val sw = org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow
            val rime = "rime" in enabled
            val latinLabel = if (rime) runCatching { translate("Latin Mode", "fcitx5-rime") }.getOrNull() else null
            val actions = if (rime) runCatching { statusArea() }.getOrElse { statusAreaActionsCached } else emptyArray()
            val schemas = if (rime) {
                sw.pickRimeSchemas(sw.extractRimeSchemas(actions, latinLabel), WordLearner.rimeDir(context), sw.defaultSharedRimeDir())
            } else emptyList()
            val fromAction = if (rime) actions.firstOrNull { it.name == sw.RIME_IM_ACTION }?.shortText else null
            val currentSchema = if (rime) {
                sw.resolveActiveRimeSchema(current, currentEntry.subMode.name, fromAction, schemas, latinLabel)
            } else ""
            val target = sw.resolveLastUsedSwitch(
                last = last,
                enabledImes = enabled,
                currentIme = current,
                currentRimeSchema = currentSchema,
                lastEngineRimeSchema = sw.lastRimeSchema,
                enabledRimeSchemas = schemas
            )
            applySwitchTarget(current, target, showAddPrompt = true)
        }
    }

    override fun onImeUpdate(ime: InputMethodEntry) {
        WordLearner.prepare(context)
        EmailSuffix.prepare(context)
        rememberIme(ime)
        englishAssist.onImeUpdate(ime)
        spanishAssist.onImeUpdate(ime)
        if (windowManager.isAttached(this)) syncTextLayout(ime)
        currentKeyboard?.onInputMethodUpdate(ime)
        scheduleUpdateAutoCaps()
    }

    override fun onPunctuationUpdate(mapping: Map<String, String>) {
        punctuationMapping = mapping
        currentKeyboard?.onPunctuationUpdate(mapping)
    }

    override fun onReturnKeyDrawableUpdate(resourceId: Int) {
        currentKeyboard?.onReturnDrawableUpdate(resourceId)
    }

    /** 停靠、悬浮切换以后，能不能滑行可能不一样 */
    fun refreshGlide() {
        (currentKeyboard as? TextKeyboard)?.prepareGlide()
    }

    /** 上次排版时用的设置：分不分开、数字区放哪 */
    private var layoutSettings: List<Any>? = null
    private var rowSettings: List<Any>? = null

    private fun currentRowSettings(): List<Any> =
        with(AppPrefs.getInstance().keyboard) {
            listOf(BottomRow.current(), langKeyWords.getValue(), multiLetterPinyinStrip.getValue(),
                org.fcitx.fcitx5.android.data.theme.ThemeManager.prefs.englishCompactLayout.getValue())
        }

    /** 数字键盘是建好就留着的，左边的符号改了要重新建 */
    private var numberStrip = StripSymbols.Number.now()

    /**
     * 键盘视图是缓存着的，尺寸没变系统就不会重新测量。在设置里改了分开、数字区或设备类型，
     * 下次弹出要自己要求重排一遍，不然看着还是老样子
     */
    fun refreshLayoutSettings() {
        val row = currentRowSettings()
        val before = rowSettings
        rowSettings = row
        val strip = StripSymbols.Number.now()
        if (strip != numberStrip) {
            numberStrip = strip
            val showing = currentKeyboardName == NumberKeyboard.Name
            if (showing) detachCurrentLayout()
            numberPads.clear()
            numberPad = null
            if (showing) attachLayout(NumberKeyboard.Name)
        }
        // 底排的键换了，字母键盘要重新建
        if (before != null && before != row) {
            if (currentKeyboardName == TextKeyboard.Name) {
                detachCurrentLayout()
                textKeyboards.clear()
                attachLayout(TextKeyboard.Name)
            } else textKeyboards.clear()
        }
        val now = with(AppPrefs.getInstance().keyboard) {
            listOf(
                DeviceType.isTablet, tabletSplit.getValue(), tabletSplitGap.getValue(),
                landscapeSplit.getValue(), landscapeGap.getValue(), splitTwins.getValue(),
                sidePad.getValue(), sidePadWidth.getValue(), sidePadOrder.getValue()
            )
        }
        if (now == layoutSettings) return
        layoutSettings = now
        currentKeyboard?.requestLayout()
        relayoutOwnRow()
    }

    override fun onAttached() {
        val ime = fcitx.runImmediately { inputMethodEntryCached }
        syncTextLayout(ime)
        spanishAssist.syncIme(ime)
        currentKeyboard?.let {
            it.invalidateKeyMetrics()
            it.keyActionListener = keyActionListener
            it.onCursorPad = service::setCursorPad
            it.candidateSlider = horizontalCandidate.slider
            it.imeSlidePicker = { v -> showImeSlidePicker(it, v) }
            it.holdVoice = inputView.holdVoice
            it.popupActionListener = popupActionListener
            it.onAttach()
        }
        notifyBarLayoutChanged()
        scheduleUpdateAutoCaps()
    }

    override fun onDetached() {
        GlideTyping.flushLearned()
        autoCapsHandler.removeCallbacks(autoCapsRunnable)
        autoCapsHandler.removeCallbacks(tokenRunnable)
        tokenShown = null
        spanishAssist.clearState()
        EmailSuffix.onLeave(context)
        autoCapsScheduled = false
        pendingSelStart = -1
        pendingSelEnd = -1
        preedit.showGlidePreview("")
        glideAltWord = null
        bar.clearGlideCandidates()
        currentKeyboard?.let {
            it.onDetach()
            it.keyActionListener = null
            it.popupActionListener = null
        }
        popup.dismissAll()
    }

    /**
     * Gboard style slide input: press "?123", slide onto a symbol and release to type it,
     * then go back to letters. A plain tap on "?123" just opens the symbol keyboard.
     */
    /** 九宫格数字键（数字、小数点、逗号等）：和符号键一样可以滑过去松手上屏 */
    private fun isNumPadAction(act: KeyAction?) =
        act is KeyAction.SymAction && act.states == NumLockState

    private inner class SlideFrame(ctx: android.content.Context) : FrameLayout(ctx) {
        private var sliding = false
        private var moved = false
        private var downX = 0f
        private var downY = 0f
        private var previewing: KeyView? = null
        private val threshold = ctx.resources.displayMetrics.density * 12
        /** 按住「?123」超过这个时长再松手（没滑动、没用另一只手）也自动回到字母键盘 */
        private val HoldReturnMillis = 450L
        /** 双指按住这么久不动，就当成要移动光标 */
        private val TwoFingerHoldMillis = 300L

        // Gboard: a thick rounded line follows the finger from where "?123" was pressed
        private val linePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeWidth = ctx.resources.displayMetrics.density * 5f
            color = theme.genericActiveBackgroundColor or 0xFF000000.toInt()
        }
        private var lineAlpha = 0f
        private var lineFade: android.animation.ValueAnimator? = null
        private val loc = IntArray(2)
        // 记屏幕上的位置：按下「?123」后上面那排数字收起，这块地方会变高
        private var lineX0 = 0f
        private var lineY0 = 0f
        private var lineX1 = 0f
        private var lineY1 = 0f

        init {
            setWillNotDraw(false)
        }

        // ------------------------------------------------ 键盘够宽时，字母旁边的数字区

        private var sidePad: SideNumberPad? = null

        fun wantsSidePad(widthPx: Int): Boolean {
            val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            return (landscape || DeviceType.isTablet) && !keyboardPrefs.floatingNow &&
                keyboardPrefs.sidePad.getValue() != SidePadPosition.Off &&
                widthPx >= resources.displayMetrics.density * 560 &&
                (currentKeyboard as? TextKeyboard)?.sidePadFits == true
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val show = wantsSidePad(w)
            val order = keyboardPrefs.sidePadOrder.getValue()
            sidePad?.takeIf { show && it.order != order }?.let {
                removeView(it)
                sidePad = null
            }
            val padView = sidePad ?: if (show) SideNumberPad(context, theme, order).also {
                sidePad = it
                addView(it, 0, LayoutParams(0, LayoutParams.MATCH_PARENT))
            } else null
            val right = keyboardPrefs.sidePad.getValue() == SidePadPosition.Right
            val share = keyboardPrefs.sidePadWidth.getValue() / 100f
            padView?.visibility = if (show) VISIBLE else GONE
            if (show && padView != null) {
                padView.keyActionListener = keyActionListener
                padView.popupActionListener = popupActionListener
                (padView.layoutParams as LayoutParams).apply {
                    width = (w * share).toInt()
                    gravity = if (right) android.view.Gravity.RIGHT else android.view.Gravity.LEFT
                }
            }
            val room = if (show) (w * (share + SideNumberPad.GAP)).toInt() else 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child === padView) continue
                (child as? BaseKeyboard)?.besideNumbers = show
                (child.layoutParams as LayoutParams).apply {
                    leftMargin = if (right) 0 else room
                    rightMargin = if (right) room else 0
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        private fun lineTo(rawX: Float, rawY: Float) {
            getLocationOnScreen(loc)
            lineX1 = rawX - loc[0]
            lineY1 = rawY - loc[1]
            lineFade?.cancel()
            lineAlpha = 1f
            invalidate()
        }

        private fun fadeLine() {
            if (lineAlpha <= 0f) return
            lineFade?.cancel()
            lineFade = android.animation.ValueAnimator.ofFloat(lineAlpha, 0f).apply {
                duration = 140
                addUpdateListener { lineAlpha = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun dispatchDraw(canvas: android.graphics.Canvas) {
            super.dispatchDraw(canvas)
            if (lineAlpha <= 0f) return
            linePaint.alpha = (235 * lineAlpha).toInt()
            canvas.drawLine(lineX0 - loc[0], lineY0 - loc[1], lineX1, lineY1, linePaint)
        }

        private fun setPreview(kb: BaseKeyboard?, v: KeyView?) {
            if (v === previewing) return
            previewing?.let { kb?.dismissSlidePreview(it); it.isPressed = false }
            previewing = v
            v?.let { it.isPressed = true; kb?.showSlidePreview(it) }
        }

        // 按住「?123」时另一根手指点击符号键盘：单独转发给键盘的那根手指
        private var slidePointerId = -1
        private var slideFrom = SwipeKey.Symbols
        private var chordPointerId = -1
        private var chordDownTime = 0L
        private var chorded = false
        private var slideDownTime = 0L

        private fun rawXOf(ev: android.view.MotionEvent, i: Int): Float {
            getLocationOnScreen(loc); return ev.getX(i) + loc[0]
        }

        private fun rawYOf(ev: android.view.MotionEvent, i: Int): Float {
            getLocationOnScreen(loc); return ev.getY(i) + loc[1]
        }

        /** 用第二根手指的坐标合成一条单指事件交给键盘（屏幕坐标保留在 raw 里，键盘按 rawX/rawY 命中按键） */
        private fun forwardChord(ev: android.view.MotionEvent, index: Int, action: Int) {
            getLocationOnScreen(loc)
            val synth = android.view.MotionEvent.obtain(
                chordDownTime, ev.eventTime, action,
                ev.getX(index) + loc[0], ev.getY(index) + loc[1], ev.metaState
            )
            synth.offsetLocation(-loc[0].toFloat(), -loc[1].toFloat())
            super.dispatchTouchEvent(synth)
            synth.recycle()
        }

        private fun endChordIfAny(ev: android.view.MotionEvent, commit: Boolean) {
            if (chordPointerId < 0) return
            val i = ev.findPointerIndex(chordPointerId)
            if (i >= 0) forwardChord(ev, i, if (commit) android.view.MotionEvent.ACTION_UP else android.view.MotionEvent.ACTION_CANCEL)
            chordPointerId = -1
        }

        private fun finishSlide(ev: android.view.MotionEvent, released: Boolean) {
            sliding = false
            fadeLine()
            val kb = currentKeyboard
            setPreview(kb, null)
            val i = ev.findPointerIndex(slidePointerId).coerceAtLeast(0)
            if (moved && released && kb?.swipeDownFrom(slideFrom, downY, rawXOf(ev, i) - downX, rawYOf(ev, i) - downY) == true) {
                switchLayout(TextKeyboard.Name, remember = false)
            } else if (moved) {
                // 滑动选符号：松手处是符号键就上屏；无论是否命中（包括滑出键盘范围、被系统取消），都回到字母键盘
                if (released) {
                    val hit = kb?.findKeyAt(rawXOf(ev, i), rawYOf(ev, i))
                    val act = hit?.second
                    if (kb != null && hit != null && act != null &&
                        (act is KeyAction.CommitAction || isNumPadAction(act))
                    ) {
                        org.fcitx.fcitx5.android.data.InputFeedbacks.hapticFeedback(hit.first)
                        kb.dispatchSlideAction(act)
                    }
                }
                switchLayout(TextKeyboard.Name, remember = false)
            } else if (released && (chorded || ev.eventTime - slideDownTime > HoldReturnMillis)) {
                // 按住「?123」期间用另一只手输入了符号（或明显是长按），松手自动回到字母键盘
                switchLayout(TextKeyboard.Name, remember = false)
            }
            slidePointerId = -1
            chorded = false
        }

        // 双指手势：拉开 / 捏拢 = 键盘分开 / 合并（平板、手机横屏）；一起滑 = 移动光标（只有平板）
        private val pad = TwoFingerPad(ctx.resources.displayMetrics.density)
        private var twoFingerOn = false
        private val keyboardPrefs = AppPrefs.getInstance().keyboard
        private val holdRunnable = Runnable {
            if (pad.onHold()) startCursorPad()
        }

        private fun cancelKeys() {
            // 两根手指已经按下的键不能再上屏
            val now = android.os.SystemClock.uptimeMillis()
            val cancel = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            popup.dismissAll()
        }

        private fun startCursorPad() {
            cancelKeys()
            org.fcitx.fcitx5.android.data.InputFeedbacks.hapticFeedback(this)
            currentKeyboard?.setCursorPad(true)
        }

        private fun setSplit(on: Boolean) {
            val pref = if (DeviceType.isTablet) keyboardPrefs.tabletSplit else keyboardPrefs.landscapeSplit
            if (pref.getValue() == on) return
            cancelKeys()
            org.fcitx.fcitx5.android.data.InputFeedbacks.hapticFeedback(this)
            pref.setValue(on)
            val kb = currentKeyboard ?: return
            if (!AppPrefs.getInstance().advanced.disableAnimation.getValue()) {
                android.transition.TransitionManager.beginDelayedTransition(
                    kb, android.transition.ChangeBounds().setDuration(180L)
                )
            }
            kb.invalidateKeyMetrics()
            kb.requestLayout()
            relayoutOwnRow()
        }

        private fun handleTwoFinger(ev: android.view.MotionEvent): Boolean {
            val kb = currentKeyboard
            if (kb == null || kb is NumberKeyboard || sliding) return false
            val xs = FloatArray(ev.pointerCount) { ev.getX(it) }
            val ys = FloatArray(ev.pointerCount) { ev.getY(it) }
            val result = pad.onEvent(ev.actionMasked, xs, ys, ev.eventTime - ev.downTime)
            if (ev.actionMasked == android.view.MotionEvent.ACTION_POINTER_DOWN && pad.watching && pad.cursorEnabled) {
                kb.cancelPendingLongPress()
                // 要赶在第二根手指的长按之前
                val limit = keyboardPrefs.longPressDelay.getValue() - 20L
                postDelayed(holdRunnable, minOf(TwoFingerHoldMillis, limit).coerceAtLeast(160L))
            } else if (!pad.watching) {
                removeCallbacks(holdRunnable)
            }
            when (result) {
                TwoFingerPad.Result.Ignore -> return false
                TwoFingerPad.Result.Start -> startCursorPad()
                TwoFingerPad.Result.Move -> kb.moveCursor(pad.dx, pad.dy)
                TwoFingerPad.Result.End -> kb.setCursorPad(false)
                TwoFingerPad.Result.Split -> setSplit(true)
                TwoFingerPad.Result.Merge -> setSplit(false)
                TwoFingerPad.Result.Swallow -> {}
            }
            return true
        }

        override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                val tablet = DeviceType.isTablet
                pad.cursorEnabled = tablet && keyboardPrefs.tabletCursorPad.getValue()
                pad.splitEnabled = currentKeyboard?.canSplit == true &&
                    (if (tablet) keyboardPrefs.tabletSplitGesture else keyboardPrefs.landscapeSplitGesture).getValue()
                pad.splitActive = currentKeyboard?.isSplit
                pad.downForKeys = AppPrefs.getInstance().internal.keySwipeEnabled.getValue()
                pad.slopDp = keyboardPrefs.twoFingerSensitivity.getValue().slopDp
                twoFingerOn = pad.cursorEnabled || pad.splitEnabled
            }
            if (twoFingerOn && handleTwoFinger(ev)) return true
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    chordPointerId = -1
                    val kb = currentKeyboard
                    // 字母键盘包括九键、多键等（不一定是 TextKeyboard 类），按名字判断
                    val hit = if (currentKeyboardName == TextKeyboard.Name) kb?.findKeyAt(ev.rawX, ev.rawY) else null
                    val act = hit?.second
                    val from = (act as? KeyAction.LayoutSwitchAction)?.let { SwipeKey.ofLayout(it.act) }
                    if (from != null) {
                        sliding = true
                        slideFrom = from
                        moved = false
                        chorded = false
                        slidePointerId = ev.getPointerId(0)
                        slideDownTime = ev.eventTime
                        downX = ev.rawX
                        downY = ev.rawY
                        lineX0 = ev.rawX
                        lineY0 = ev.rawY
                        org.fcitx.fcitx5.android.data.InputFeedbacks.tap(hit.first)
                        switchLayout(act.act)
                        return true
                    }
                }
                android.view.MotionEvent.ACTION_POINTER_DOWN -> if (sliding) {
                    // 已经在滑动选符号时不接第二根手指，避免两种操作冲突；同一时间只转发一根
                    if (!moved && chordPointerId < 0) {
                        val i = ev.actionIndex
                        chordPointerId = ev.getPointerId(i)
                        chordDownTime = ev.eventTime
                        chorded = true
                        forwardChord(ev, i, android.view.MotionEvent.ACTION_DOWN)
                    }
                    return true
                }
                android.view.MotionEvent.ACTION_MOVE -> if (sliding) {
                    if (chordPointerId >= 0) {
                        val ci = ev.findPointerIndex(chordPointerId)
                        if (ci >= 0) forwardChord(ev, ci, android.view.MotionEvent.ACTION_MOVE)
                    }
                    val si = ev.findPointerIndex(slidePointerId)
                    if (si >= 0 && !chorded) {
                        val rx = rawXOf(ev, si)
                        val ry = rawYOf(ev, si)
                        if (!moved && kotlin.math.hypot(rx - downX, ry - downY) > threshold) moved = true
                        if (moved) {
                            lineTo(rx, ry)
                            val kb = currentKeyboard
                            val hit = kb?.findKeyAt(rx, ry)
                            setPreview(kb, hit?.takeIf { it.second is KeyAction.CommitAction || isNumPadAction(it.second) }?.first)
                        }
                    }
                    return true
                }
                android.view.MotionEvent.ACTION_POINTER_UP -> if (sliding) {
                    when (ev.getPointerId(ev.actionIndex)) {
                        chordPointerId -> {
                            forwardChord(ev, ev.actionIndex, android.view.MotionEvent.ACTION_UP)
                            chordPointerId = -1
                        }
                        slidePointerId -> {
                            // 先松开了「?123」：手里那个符号照常上屏，然后回到字母键盘
                            endChordIfAny(ev, commit = true)
                            finishSlide(ev, released = true)
                        }
                    }
                    return true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    val cancel = ev.actionMasked == android.view.MotionEvent.ACTION_CANCEL
                    if (sliding) {
                        endChordIfAny(ev, commit = !cancel)
                        finishSlide(ev, released = !cancel)
                        return true
                    }
                }
                else -> if (sliding) return true
            }
            return super.dispatchTouchEvent(ev)
        }
    }

    // Call this when
    // 1) the keyboard window was newly attached
    // 2) currently keyboard window is attached and switchLayout was used
    private fun notifyBarLayoutChanged() {
        bar.onKeyboardLayoutSwitched(currentKeyboardName == NumberKeyboard.Name)
    }
}
