/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.LruCache
import android.util.Size
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodSubtype
import android.widget.FrameLayout
import android.widget.inline.InlinePresentationSpec
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.core.graphics.ColorUtils
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingEngine
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingPrefs
import org.fcitx.fcitx5.android.input.handwriting.PenBar
import org.fcitx.fcitx5.android.input.handwriting.StylusWriting
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.FormattedText
import org.fcitx.fcitx5.android.core.KeyStates
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.core.ScancodeMapping
import org.fcitx.fcitx5.android.core.SubtypeManager
import org.fcitx.fcitx5.android.core.TextFormatFlag
import org.fcitx.fcitx5.android.core.minus
import org.fcitx.fcitx5.android.core.plus
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.cursor.CursorMover
import org.fcitx.fcitx5.android.input.cursor.CursorRange
import org.fcitx.fcitx5.android.input.cursor.CursorTracker
import org.fcitx.fcitx5.android.input.cursor.InlinePreeditCursor
import org.fcitx.fcitx5.android.input.preedit.PreeditEdit
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.fcitx.fcitx5.android.utils.alpha
import org.fcitx.fcitx5.android.utils.forceShowSelf
import org.fcitx.fcitx5.android.utils.inputMethodManager
import org.fcitx.fcitx5.android.utils.isTypeNull
import org.fcitx.fcitx5.android.utils.monitorCursorAnchor
import org.fcitx.fcitx5.android.utils.styledFloat
import org.fcitx.fcitx5.android.utils.withBatchEdit
import splitties.bitflags.hasFlag
import splitties.dimensions.dp
import timber.log.Timber
import kotlin.math.max

class FcitxInputMethodService : LifecycleInputMethodService() {

    private lateinit var fcitx: FcitxConnection

    private var jobs = Channel<Job>(capacity = Channel.UNLIMITED)

    private val cachedKeyEvents = LruCache<Int, KeyEvent>(78)
    private var cachedKeyEventIndex = 0

    /**
     * Saves MetaState produced by hardware keyboard with "sticky" modifier keys, to clear them in order.
     * See also [InputConnection#clearMetaKeyStates(int)](https://developer.android.com/reference/android/view/inputmethod/InputConnection#clearMetaKeyStates(int))
     */
    private var lastMetaState: Int = 0

    private lateinit var pkgNameCache: PackageNameCache

    private lateinit var decorView: View
    private lateinit var contentView: FrameLayout
    private var inputView: InputView? = null
    private var candidatesView: CandidatesView? = null

    private val navbarMgr = NavigationBarManager()
    private val inputDeviceMgr = InputDeviceManager { isVirtualKeyboard ->
        if (!isVirtualKeyboard) {
            resetPanelPreeditState()
        } else if (!inlinePreedit() && isRimeIme()) {
            syncPanelPreeditIfNeeded(fcitx.runImmediately { inputPanelCached.preedit })
        }
        postFcitxJob {
            setCandidatePagingMode(if (isVirtualKeyboard) 0 else 1)
        }
        currentInputConnection?.monitorCursorAnchor(!isVirtualKeyboard)
        if (isVirtualKeyboard) {
            hideStatusIcon()
        } else {
            showStatusIcon(StatusIconMapping.fromEntry(fcitx.runImmediately { inputMethodEntryCached }))
        }
        // 接上实体键盘、或者用手指点了输入框
        leavePenBar()
        window.window?.let {
            navbarMgr.evaluate(it, isVirtualKeyboard)
        }
    }

    private var capabilityFlags = CapabilityFlags.DefaultFlags

    private val selection = CursorTracker()

    val currentInputSelection: CursorRange
        get() = selection.latest

    private enum class PreeditCursorOwner {
        None,
        HostComposing,
        PanelPreedit
    }

    private val composing = CursorRange()
    private var composingText = FormattedText.Empty
    private val inlineCursor = InlinePreeditCursor()
    @Volatile
    private var preeditCursorOwner = PreeditCursorOwner.None
    private val swallowedInlineKeyCodes = HashSet<Int>()

    private fun resetComposingState() {
        composing.clear()
        composingText = FormattedText.Empty
        inkPlaced = false
        preeditCursorOwner = PreeditCursorOwner.None
        inlineCursor.reset()
    }

    private fun resetHostComposingState() {
        composing.clear()
        composingText = FormattedText.Empty
        inkPlaced = false
        if (preeditCursorOwner == PreeditCursorOwner.HostComposing) {
            preeditCursorOwner = PreeditCursorOwner.None
            inlineCursor.reset()
        }
    }

    private fun resetPanelPreeditState() {
        if (preeditCursorOwner == PreeditCursorOwner.PanelPreedit) {
            preeditCursorOwner = PreeditCursorOwner.None
            inlineCursor.reset()
        }
    }

    /** 输入框里是否正有未落定的组字（行内拼音、英文组字或手写） */
    fun hasActiveComposing(): Boolean = composing.isNotEmpty()

    /** 是否处于「拼音写在输入框里」且当前有未落定拼音的状态 */
    fun hasInlineComposing(): Boolean = inlinePreedit() && !inkPlaced && composing.isNotEmpty()

    private fun canUsePanelPreedit(): Boolean =
        !inlinePreedit() && inputDeviceMgr.isVirtualKeyboard && isRimeIme()

    /** 是否处于「独立拼音栏」且当前有未落定 Rime 拼音的状态（与宿主 composing 区分） */
    fun hasPanelPreedit(): Boolean =
        canUsePanelPreedit() && preeditCursorOwner == PreeditCursorOwner.PanelPreedit && inlineCursor.hasText()

    /** 清掉输入框里正在打的拼音/组字，不碰输入框里的其他文字 */
    fun clearComposing(): Boolean {
        val ic = currentInputConnection
        val hadComposing = composing.isNotEmpty()
        if (ic == null || !hadComposing) {
            resetComposingState()
            return hadComposing
        }
        val start = composing.start
        val cursor = selection.latest
        ic.beginBatchEdit()
        try {
            if (cursor.isEmpty() && composing.contains(cursor.start) &&
                checkHostComposingMatch(ic, cursor.start) == HostComposingMatch.Match
            ) {
                ic.setComposingRegion(composing.start, composing.end)
            }
            selection.predict(start)
            resetComposingState()
            ic.setComposingText("", 1)
        } finally {
            ic.endBatchEdit()
        }
        return true
    }

    // ---------------------------------------------------------------- 手写

    /** 输入框里的组字是手写认出来的，不属于输入法引擎 */
    private var inkPlaced = false

    private fun inkText(text: String) = FormattedText(arrayOf(text), intArrayOf(TextFormatFlag.Underline.flag), text.length)

    /** 手写认出来的字先放进输入框，还可以换 */
    fun placeInk(text: String) {
        textInterceptor?.let { it.onComposing(text); return }
        updateComposingText(inkText(text))
        inkPlaced = true
    }

    /** 换掉刚放进去的那段；已经定下来了就返回 false */
    fun replaceInk(text: String): Boolean {
        textInterceptor?.let { it.onComposing(text); return true }
        if (!inkPlaced || composing.isEmpty()) return false
        updateComposingText(inkText(text))
        return true
    }

    /** [text] 是刚放进去的那段 */
    fun settleInk(text: String) {
        textInterceptor?.let { it.onCommit(text); return }
        settleInk()
    }

    /** 键盘上打到一半，接着去手写：英文字母原样留下，中文取第一个候选，都不弄丢 */
    fun settleTyping() {
        val letters = fcitx.runImmediately { inputMethodEntryCached }.uniqueName.startsWith("keyboard-")
        if (letters && textInterceptor == null && !inkPlaced && !composing.isEmpty()) {
            resetComposingState()
            currentInputConnection?.finishComposingText()
        }
        if (hasPanelPreedit()) clearPanelPreeditDeferred()
        postFcitxJob {
            clearDeferredCursorOnFcitxThread()
            if (isEmpty()) return@postFcitxJob
            if (!letters) select(0)
            if (!isEmpty()) focusOutIn()
        }
    }

    private fun settleInk() {
        if (!inkPlaced) return
        inkPlaced = false
        finishComposing()
    }

    fun charBeforeCursor(): Char? =
        if (textInterceptor != null) null else currentInputConnection?.getTextBeforeCursor(1, 0)?.lastOrNull()

    private val stylusWriting by lazy {
        if (HandwritingPrefs.stylusSupported) StylusWriting(this) {
            if (penBarOn) penBar?.show(it) else inputView?.showInkCandidates(it)
        } else null
    }

    fun pickStylusCandidate(i: Int) {
        if (HandwritingPrefs.stylusSupported) stylusWriting?.pick(i)
    }

    // ---- 键盘没开时用手写笔写字：只浮一个小工具条

    private var penBar: PenBar? = null
    private var penBarOn = false

    /** [y] 是正在写的地方在屏幕上的高度 */
    fun showPenBar(y: Float) {
        if (!HandwritingPrefs.penBar) return
        if (!penBarOn) {
            if (isInputViewShown && inputDeviceMgr.isVirtualKeyboard) return
            penBarOn = true
            inputView?.visibility = View.GONE
        }
        decorView.getLocationOnScreen(inputViewLocation)
        ensurePenBar().showNear(y - inputViewLocation[1])
        evaluateNavbar()
        if (!isInputViewShown) requestShowSelf(0)
    }

    private fun ensurePenBar(): PenBar = penBar ?: PenBar(this, ThemeManager.activeTheme, object : PenBar.Actions {
        override fun pick(i: Int) = pickStylusCandidate(i)
        override fun backspace() {
            if (HandwritingPrefs.stylusSupported && stylusWriting?.backspace() == true) return
            press(FcitxKeyMapping.FcitxKey_BackSpace)
        }
        override fun undo() = finishInk { sendCombinationKeyEvents(KeyEvent.KEYCODE_Z, ctrl = true) }
        override fun enter() = finishInk { press(FcitxKeyMapping.FcitxKey_Return) }
        override fun emoji() = finishInk {
            openKeyboard()
            inputView?.openEmoji()
        }
        override fun keyboard() = finishInk { openKeyboard() }
        override fun moved() = decorView.requestLayout()

        private fun press(sym: Int) = postFcitxJob { sendKey(KeySym(sym), KeyStates.Virtual) }.let { }
        private fun finishInk(then: () -> Unit) {
            if (HandwritingPrefs.stylusSupported) stylusWriting?.finishThen(then) else then()
        }
    }).also {
        it.visibility = View.GONE
        contentView.addView(it, FrameLayout.LayoutParams(-1, -1))
        penBar = it
    }

    /** 收起工具条。实体键盘模式下键盘本来就不显示 */
    private fun leavePenBar(): Boolean {
        if (!penBarOn) return false
        penBarOn = false
        penBar?.show(emptyList())
        penBar?.visibility = View.GONE
        inputView?.visibility = if (inputDeviceMgr.isVirtualKeyboard) View.VISIBLE else View.GONE
        evaluateNavbar()
        return true
    }

    /** 从工具条换成完整的键盘 */
    private fun openKeyboard() {
        inputDeviceMgr.useVirtualKeyboard()
        if (!leavePenBar() || !isInputViewShown) return
        val info = currentInputEditorInfo ?: return
        startKeyboard(info, false)
        inputView?.requestApplyInsets()
        inputView?.playBeam()
        decorView.requestLayout()
    }

    private fun evaluateNavbar() = window.window?.let { navbarMgr.evaluate(it, inputDeviceMgr.isVirtualKeyboard, penBarOn) }

    /** 手写笔还归系统管着的时候，笔点在键盘或工具条上：替它点一下 */
    fun tapSelf(rawX: Float, rawY: Float) {
        val hit = if (penBarOn) penBar?.covers(rawX, rawY) == true
        else inputViewStarted && inputView?.dockedBoundsOnScreen()?.contains(rawX.toInt(), rawY.toInt()) == true
        if (!hit) return
        decorView.getLocationOnScreen(inputViewLocation)
        val t = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(t, t, action, rawX - inputViewLocation[0], rawY - inputViewLocation[1], 0)
            decorView.dispatchTouchEvent(e)
            e.recycle()
        }
    }

    @RequiresApi(33)
    override fun onPrepareStylusHandwriting() {
        if (HandwritingPrefs.stylusSupported) stylusWriting?.prepare()
    }

    @RequiresApi(33)
    override fun onStartStylusHandwriting(): Boolean =
        HandwritingPrefs.stylusSupported && stylusWriting?.start(capabilityFlags.has(CapabilityFlag.Password)) == true

    @RequiresApi(33)
    override fun onStylusHandwritingMotionEvent(motionEvent: MotionEvent) {
        if (HandwritingPrefs.stylusSupported) stylusWriting?.motion(motionEvent)
    }

    @RequiresApi(33)
    override fun onFinishStylusHandwriting() {
        if (HandwritingPrefs.stylusSupported) stylusWriting?.finish()
    }

    private var cursorUpdateIndex: Int = 0

    private var highlightColor: Int = 0x66008577 // material_deep_teal_500 with alpha 0.4

    private val prefs = AppPrefs.getInstance()
    private val inlineSuggestions by prefs.keyboard.inlineSuggestions
    private val ignoreSystemCursor by prefs.advanced.ignoreSystemCursor

    private val recreateInputViewPrefs: Array<ManagedPreference<*>> = arrayOf(
        prefs.keyboard.expandKeypressArea,
        prefs.advanced.disableAnimation,
        prefs.advanced.ignoreSystemWindowInsets,
        // 重建键盘视图，让面板返回键位置、候选字号、拼音显示与已学习标记设置生效
        prefs.keyboard.panelBackButtonRight,
        prefs.keyboard.candidateFontSize,
        prefs.keyboard.candidateWeight,
        prefs.keyboard.candidateShowPinyin,
        prefs.keyboard.candidateLearnedMark,
        // ?123 页只建一次、一直留着，不重建就还是旧的排法
        prefs.keyboard.symbolPagePicker,
    )

    @Keep
    private val learnedMarkListener = ManagedPreference.OnChangeListener<org.fcitx.fcitx5.android.input.candidates.CandidateLearnedMark> { _, v ->
        org.fcitx.fcitx5.android.ifboard.DictLearnManager.syncMarkFlag(this, v)
        replaceCandidateView(ThemeManager.activeTheme)
    }

    /** 设置页里「试打」弹着键盘时，改了这些马上重建键盘；没弹着的话下次弹出自己会按新的来 */
    @Keep
    private val liveLayoutPrefs: Array<ManagedPreference<*>> = arrayOf(
        prefs.internal.bottomRow, prefs.internal.bottomRowT9, prefs.internal.numberStrip, prefs.internal.t9Strip,
        prefs.internal.keySwipeActions, prefs.internal.keySwipeEnabled, prefs.internal.keySwipeRestSilent,
        prefs.keyboard.lettersCase, prefs.keyboard.capsTempEnglish, prefs.keyboard.swipeSymbolDirection,
        prefs.keyboard.splitSymbolKey, prefs.keyboard.splitKeyShape, prefs.keyboard.numberKeyFirst,
        prefs.keyboard.langKeyRight, prefs.keyboard.langKeyWords, prefs.keyboard.showLangSwitchKey,
        prefs.keyboard.passwordRow
    )

    private var inputViewStarted = false

    private val rebuildShown = Runnable { if (inputViewStarted) replaceInputView(ThemeManager.activeTheme) }

    @Keep
    private val liveLayoutListener = ManagedPreference.OnChangeListener<Any> { _, _ ->
        if (!inputViewStarted) return@OnChangeListener
        // 一次可能改好几项，合成一次重建
        contentView.removeCallbacks(rebuildShown)
        contentView.post(rebuildShown)
    }

    private fun replaceInputView(theme: Theme): InputView {
        // 键盘窗口加上去以后系统会把语言换回系统语言，建键盘前再固定一次
        org.fcitx.fcitx5.android.utils.UiLanguage.legacyApply(resources)
        val oldInputView = inputView
        val newInputView = InputView(this, fcitx, theme)
        setInputView(newInputView)
        inputDeviceMgr.setInputView(newInputView)
        inputView = newInputView
        // 键盘开着时重建：新键盘还不知道现在是什么输入框，不补上的话搜索键会变回车、麦克风会消失
        if (inputViewStarted) currentInputEditorInfo?.let { newInputView.startInput(it, capabilityFlags) }
        if (inputViewStarted && oldInputView != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            newInputView.adoptInlineSuggestions(oldInputView)
        }
        if (penBarOn) newInputView.visibility = View.GONE
        return newInputView
    }

    private fun replaceCandidateView(theme: Theme): CandidatesView {
        val newCandidatesView = CandidatesView(this, fcitx, theme)
        // replace CandidatesView manually
        contentView.removeView(candidatesView)
        // put CandidatesView directly under content view
        contentView.addView(newCandidatesView)
        inputDeviceMgr.setCandidatesView(newCandidatesView)
        candidatesView = newCandidatesView
        return newCandidatesView
    }

    private fun replaceInputViews(theme: Theme) {
        navbarMgr.evaluate(window.window!!, inputDeviceMgr.isVirtualKeyboard, penBarOn)
        replaceInputView(theme)
        replaceCandidateView(theme)
        penBar?.let {
            contentView.removeView(it)
            penBar = null
            if (penBarOn) ensurePenBar().showNear(-1f)
        }
    }

    @Keep
    private val recreateInputViewListener = ManagedPreference.OnChangeListener<Any> { _, _ ->
        replaceInputView(ThemeManager.activeTheme)
    }

    @Keep
    private val recreateCandidatesViewListener = ManagedPreferenceProvider.OnChangeListener {
        replaceCandidateView(ThemeManager.activeTheme)
    }

    @Keep
    private val onThemeChangeListener = ThemeManager.OnThemeChangeListener {
        val old = inputView
        val before = if (HostAppearance.switching && old != null && !old.isFloating) PlateFade.snapshot(old.keyboardView, old.theme.backgroundColor.takeIf { old.glass != null }) else null
        val at = old?.boundsOfKeyboard()
        val flip = old != null && old.theme.isDark != it.isDark
        replaceInputViews(it)
        if (before != null && at != null) inputView?.let { v -> PlateFade.run(v, before, at, flip) }
    }

    /** 系统临时开关了跨窗口模糊（省电、发热等）：重建键盘，让玻璃和不透明底板切换过来 */
    fun onBlurAvailabilityChanged() = replaceInputViews(ThemeManager.activeTheme)

    /**
     * Post a fcitx operation to [jobs] to be executed
     *
     * Unlike `fcitx.runOnReady` or `fcitx.launchOnReady` where
     * subsequent operations can start if the prior operation is not finished (suspended),
     * [postFcitxJob] ensures that operations are executed sequentially.
     */
    fun postFcitxJob(block: suspend FcitxAPI.() -> Unit): Job {
        val job = fcitx.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            fcitx.runOnReady(block)
        }
        jobs.trySend(job)
        return job
    }

    /**
     * Ifboard: 键盘开着时锁屏再解锁（例如在微信里），系统有时不会重新下发窗口边距，
     * 键盘就不会再延伸到导航栏后面，底部那条露出透明。亮屏 / 解锁时主动重新请求边距并重设导航栏。
     * 边距本来就正确时不会有任何变化。
     */
    private val screenStateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == android.content.Intent.ACTION_SCREEN_OFF) {
                org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.onScreenOff()
                return
            }
            refreshWindowInsets()
            org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.onScreenOn()
            org.fcitx.fcitx5.android.ifboard.IfboardSync.maybeAutoSync(applicationContext)
        }
    }

    private fun refreshWindowInsets() {
        window.window?.let { navbarMgr.evaluate(it, inputDeviceMgr.isVirtualKeyboard) }
        val v = inputView ?: return
        v.requestApplyInsets()
        // 解锁动画结束后系统才给出最终边距：稍后再请求一次
        v.postDelayed({ if (v.isAttachedToWindow) v.requestApplyInsets() }, 400)
    }

    override fun onCreate() {
        org.fcitx.fcitx5.android.utils.UiLanguage.legacyApply(resources)
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this, screenStateReceiver,
                android.content.IntentFilter().apply {
                    addAction(android.content.Intent.ACTION_USER_PRESENT)
                    addAction(android.content.Intent.ACTION_SCREEN_ON)
                    addAction(android.content.Intent.ACTION_SCREEN_OFF)
                },
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        fcitx = FcitxDaemon.connect(javaClass.name)
        lifecycleScope.launch {
            jobs.consumeEach { it.join() }
        }
        lifecycleScope.launch {
            fcitx.runImmediately { eventFlow }.collect {
                handleFcitxEvent(it)
            }
        }
        pkgNameCache = PackageNameCache(this)
        recreateInputViewPrefs.forEach {
            it.registerOnChangeListener(recreateInputViewListener)
        }
        prefs.keyboard.candidateLearnedMark.registerOnChangeListener(learnedMarkListener)
        liveLayoutPrefs.forEach { it.registerOnChangeListener(liveLayoutListener) }
        prefs.candidates.registerOnChangeListener(recreateCandidatesViewListener)
        ThemeManager.addOnChangedListener(onThemeChangeListener)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            postFcitxJob {
                SubtypeManager.syncWith(enabledIme())
            }
        }
        MiuiBottomBar.prepare(this)
        MiuiBottomBar.listen(this) { inputView?.onMiuiBottomBar(it) }
        super.onCreate()
        decorView = window.window!!.decorView
        contentView = decorView.findViewById(android.R.id.content)
        lastKnownConfig = resources.configuration
        registerQuickPasteObservers()
    }

    private var mediaScreenshotObserver: android.database.ContentObserver? = null
    private var smsOtpObserver: android.database.ContentObserver? = null
    private var screenshotDebounceJob: Job? = null

    private fun registerQuickPasteObservers() {
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        if (mediaScreenshotObserver == null) {
            val obs = object : android.database.ContentObserver(mainHandler) {
                override fun onChange(selfChange: Boolean) {
                    screenshotDebounceJob?.cancel()
                    screenshotDebounceJob = lifecycleScope.launch(Dispatchers.IO) {
                        val before = org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.lastDetectedScreenshot?.uri
                        // MIUI/HyperOS 先写入 IS_PENDING=1 再延后提交，若首次未检测到则短重试两次
                        for (waitMs in longArrayOf(350L, 650L, 1100L)) {
                            delay(waitMs)
                            org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.checkAndNotifyScreenshot(
                                this@FcitxInputMethodService
                            )
                            if (org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.lastDetectedScreenshot?.uri != before) break
                        }
                    }
                }
            }
            val registered = runCatching {
                contentResolver.registerContentObserver(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    true,
                    obs
                )
                true
            }.getOrDefault(false)
            if (registered) mediaScreenshotObserver = obs
        }
        ensureSmsObserverRegistered()
    }

    private fun ensureSmsObserverRegistered() {
        if (smsOtpObserver != null) return
        if (!org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.hasReadSmsPermission(this)) return
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val obs = object : android.database.ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                lifecycleScope.launch(Dispatchers.IO) {
                    delay(200L)
                    org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.queryLatestInboxOtp(
                        this@FcitxInputMethodService
                    )
                }
            }
        }
        val registered = runCatching {
            contentResolver.registerContentObserver(
                android.net.Uri.parse("content://sms"),
                true,
                obs
            )
            true
        }.getOrDefault(false)
        if (registered) smsOtpObserver = obs
    }

    /** Ifboard: inline tools (translation) can capture what the keyboard types */
    var textInterceptor: org.fcitx.fcitx5.android.input.inline.TextInterceptor? = null

    private fun handleFcitxEvent(event: FcitxEvent<*>) {
        when (event) {
            is FcitxEvent.ReadyEvent -> onEngineReady()
            is FcitxEvent.CommitStringEvent -> {
                if (event.data.cursor == -1) commitTyped(event.data.text)
                else commitText(event.data.text, event.data.cursor)
                val tracked = inputDeviceMgr.isVirtualKeyboard && inputView?.onCommitted(event.data.text) == true
                if (!tracked && currentIm == "rime") {
                    org.fcitx.fcitx5.android.ifboard.DictLearnManager.onRimeCommitted(this, event.data.text)
                }
            }
            is FcitxEvent.KeyEvent -> event.data.let event@{
                inputView?.endPredict()
                settleInk()
                if (it.states.virtual) {
                    // KeyEvent from virtual keyboard
                    when (it.sym.sym) {
                        FcitxKeyMapping.FcitxKey_BackSpace ->
                            if (textInterceptor?.onBackspace() != true) {
                                removeEmptyPair()
                                handleBackspaceKey()
                            }
                        FcitxKeyMapping.FcitxKey_Return ->
                            if (textInterceptor?.onReturn() != true) handleReturnKey()
                        FcitxKeyMapping.FcitxKey_Left -> handleArrowKey(KeyEvent.KEYCODE_DPAD_LEFT)
                        FcitxKeyMapping.FcitxKey_Right -> handleArrowKey(KeyEvent.KEYCODE_DPAD_RIGHT)
                        FcitxKeyMapping.FcitxKey_Up -> handleVerticalArrow(KeyEvent.KEYCODE_DPAD_UP)
                        FcitxKeyMapping.FcitxKey_Down -> handleVerticalArrow(KeyEvent.KEYCODE_DPAD_DOWN)
                        else -> if (it.unicode > 0) {
                            org.fcitx.fcitx5.android.ifboard.DictLearnManager.flushPending(this)
                            commitTyped(Character.toString(it.unicode))
                        } else {
                            Timber.w("Unhandled Virtual KeyEvent: $it")
                        }
                    }
                } else {
                    // KeyEvent from physical keyboard (or input method engine forwardKey)
                    // use cached event if available
                    cachedKeyEvents.remove(it.timestamp)?.let { keyEvent ->
                        if (keyEvent.action == KeyEvent.ACTION_DOWN) {
                            if (keyEvent.keyCode == KeyEvent.KEYCODE_DEL && composing.isEmpty()) {
                                org.fcitx.fcitx5.android.ifboard.DictLearnManager.onBackspaceCommitted(this, 1)
                            } else if (!KeyEvent.isModifierKey(keyEvent.keyCode)) {
                                org.fcitx.fcitx5.android.ifboard.DictLearnManager.flushPending(this)
                            }
                        }
                        /**
                         * intercept the KeyEvent which would cause the default [android.text.method.QwertyKeyListener]
                         * to show a Gingerbread-style CharacterPickerDialog
                         */
                        if (keyEvent.unicodeChar == KeyCharacterMap.PICKER_DIALOG_INPUT.code) {
                            currentInputConnection?.sendKeyEvent(
                                KeyEvent(
                                    keyEvent.downTime, keyEvent.eventTime,
                                    keyEvent.action, keyEvent.keyCode,
                                    keyEvent.repeatCount, keyEvent.metaState, -1,
                                    keyEvent.scanCode, keyEvent.flags, keyEvent.source
                                )
                            )
                            return@event
                        }
                        currentInputConnection?.sendKeyEvent(keyEvent)
                        if (KeyEvent.isModifierKey(keyEvent.keyCode)) {
                            when (keyEvent.action) {
                                KeyEvent.ACTION_DOWN -> {
                                    // save current metaState when modifier key down
                                    lastMetaState = keyEvent.metaState
                                }
                                KeyEvent.ACTION_UP -> {
                                    // only clear metaState that would be missing when this modifier key up
                                    currentInputConnection?.clearMetaKeyStates(lastMetaState xor keyEvent.metaState)
                                    lastMetaState = keyEvent.metaState
                                }
                            }
                        }
                        return@event
                    }
                    // Ifboard: 「.」「,」若按模拟按键直接发给应用会绕过自动空格，开启时改为提交文本
                    if (autoSpaceAfterPeriod && (it.unicode == '.'.code || it.unicode == ','.code) &&
                        it.states.metaState == 0
                    ) {
                        if (!it.up) commitText(Character.toString(it.unicode))
                        return@event
                    }
                    // 自动空格之后的空格同理，交给 commitText 吞掉重复空格
                    if (autoSpaceCursor >= 0 && it.unicode == ' '.code && it.states.metaState == 0) {
                        if (!it.up) commitText(" ")
                        return@event
                    }
                    // 括号引号要成对补全，也得走提交文本
                    if (autoPairSymbols && it.unicode in 1..0xffff && AutoPair.concerns(it.unicode.toChar()) &&
                        it.states.metaState == 0
                    ) {
                        if (!it.up) commitTyped(Character.toString(it.unicode))
                        return@event
                    }
                    // simulate key event
                    val keyCode = it.sym.keyCode
                    if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                        // recognized keyCode
                        val eventTime = SystemClock.uptimeMillis()
                        if (it.up) {
                            sendUpKeyEvent(eventTime, keyCode, it.states.metaState)
                        } else {
                            sendDownKeyEvent(eventTime, keyCode, it.states.metaState)
                        }
                    } else {
                        // no matching keyCode, commit character once on key down
                        if (!it.up && it.unicode > 0) {
                            commitTyped(Character.toString(it.unicode))
                        } else {
                            Timber.w("Unhandled Fcitx KeyEvent: $it")
                        }
                    }
                }
            }
            is FcitxEvent.ClientPreeditEvent -> {
                val interceptor = textInterceptor
                if (inkPlaced) {
                    // 引擎自己清空时不能把手写的字带走；真的开始打字了就先定下来
                    if (event.data.isEmpty()) return
                    settleInk()
                }
                if (interceptor != null) interceptor.onComposing(event.data.toString())
                // 拼音由下面的 InputPanelEvent 写进输入框，这里总是空的，别把它清掉
                else if (!event.data.isEmpty() || !inlinePreedit()) updateComposingText(event.data)
            }
            is FcitxEvent.InputPanelEvent -> {
                val p = event.data.preedit
                if (inlinePreedit()) {
                    if (inkPlaced) {
                        if (p.isEmpty()) return
                        settleInk()
                    }
                    if (preeditCursorOwner == PreeditCursorOwner.PanelPreedit) {
                        inlineCursor.reset()
                    }
                    preeditCursorOwner = if (p.isEmpty()) PreeditCursorOwner.None else PreeditCursorOwner.HostComposing
                    val visualCursor = inlineCursor.onInputPanelPreedit(p.toString(), p.cursor)
                    updateComposingText(
                        FormattedText(p.strings, IntArray(p.flags.size) { p.flags[it] or TextFormatFlag.Underline.flag }, visualCursor)
                    )
                } else if (canUsePanelPreedit()) {
                    if (preeditCursorOwner == PreeditCursorOwner.HostComposing) {
                        inlineCursor.reset()
                    }
                    val text = p.toString()
                    val visualCursor = inlineCursor.onInputPanelPreedit(text, p.cursor)
                    preeditCursorOwner = if (text.isEmpty()) PreeditCursorOwner.None else PreeditCursorOwner.PanelPreedit
                    if (text.isNotEmpty() && visualCursor >= 0) {
                        inputView?.updatePanelPreeditCursor(text, visualCursor)
                    }
                } else {
                    resetPanelPreeditState()
                }
            }
            is FcitxEvent.DeleteSurroundingEvent -> {
                val (before, after) = event.data
                handleDeleteSurrounding(before, after)
            }
            is FcitxEvent.IMChangeEvent -> {
                rememberInputMethod(event.data.uniqueName)
                currentIm = event.data.uniqueName
                if (event.data.uniqueName != "rime") {
                    resetPanelPreeditState()
                }
                applyPrivacy()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val im = event.data.uniqueName
                    val subtype = SubtypeManager.subtypeOf(im) ?: return
                    skipNextSubtypeChange = im
                    // [^1]: notify system that input method subtype has changed
                    switchInputMethod(InputMethodUtil.componentName, subtype)
                }
                if (inputDeviceMgr.evaluateOnInputMethodActivate()) {
                    showStatusIcon(StatusIconMapping.fromEntry(event.data))
                }
            }
            is FcitxEvent.SwitchInputMethodEvent -> {
                val (reason) = event.data
                if (reason != FcitxEvent.SwitchInputMethodEvent.Reason.CapabilityChanged &&
                    reason != FcitxEvent.SwitchInputMethodEvent.Reason.Other
                ) {
                    if (inputDeviceMgr.evaluateOnInputMethodSwitch()) {
                        // show inputView for [CandidatesView] when input method switched by user
                        forceShowSelf()
                    }
                }
            }
            else -> {}
        }
    }

    private fun handleDeleteSurrounding(before: Int, after: Int) {
        val ic = currentInputConnection ?: return
        if (before > 0) {
            selection.predictOffset(-before)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ic.deleteSurroundingTextInCodePoints(before, after)
        } else {
            ic.deleteSurroundingText(before, after)
        }
    }

    private fun handleBackspaceKey() {
        val lastSelection = selection.latest
        if (lastSelection.isNotEmpty()) {
            val selected = currentInputConnection?.getSelectedText(0)?.toString().orEmpty()
            if (selected.isNotEmpty()) {
                org.fcitx.fcitx5.android.ifboard.DictLearnManager.onWordDeleted(this, selected)
            } else {
                org.fcitx.fcitx5.android.ifboard.DictLearnManager.onBackspaceCommitted(this, (lastSelection.end - lastSelection.start).coerceAtLeast(1))
            }
            selection.predict(lastSelection.start)
        } else if (lastSelection.start > 0) {
            org.fcitx.fcitx5.android.ifboard.DictLearnManager.onBackspaceCommitted(this, 1)
            selection.predictOffset(-1)
        } else {
            org.fcitx.fcitx5.android.ifboard.DictLearnManager.onBackspaceCommitted(this, 1)
        }
        // In practice nobody (apart from ourselves) would set `privateImeOptions` to our
        // `DeleteSurroundingFlag`, leading to a behavior of simulating backspace key pressing
        // in almost every EditText.
        if (currentInputEditorInfo.privateImeOptions != DeleteSurroundingFlag ||
            currentInputEditorInfo.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL
        ) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return
        }
        if (lastSelection.isEmpty()) {
            if (lastSelection.start <= 0) {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                currentInputConnection.deleteSurroundingTextInCodePoints(1, 0)
            } else {
                currentInputConnection.deleteSurroundingText(1, 0)
            }
        } else {
            currentInputConnection.commitText("", 0)
        }
    }

    private fun handleReturnKey() {
        org.fcitx.fcitx5.android.ifboard.DictLearnManager.flushPending(this)
        currentInputEditorInfo.run {
            if (inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL ||
                imeOptions.hasFlag(EditorInfo.IME_FLAG_NO_ENTER_ACTION)
            ) {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                return
            }
            if (actionLabel?.isNotEmpty() == true && actionId != EditorInfo.IME_ACTION_UNSPECIFIED) {
                currentInputConnection.performEditorAction(actionId)
                return
            }
            when (val action = imeOptions and EditorInfo.IME_MASK_ACTION) {
                EditorInfo.IME_ACTION_UNSPECIFIED,
                EditorInfo.IME_ACTION_NONE -> sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                else -> currentInputConnection.performEditorAction(action)
            }
        }
    }

    private fun handleArrowKey(keyCode: Int) {
        if (handleInlineDirectionKey(keyCode)) return
        org.fcitx.fcitx5.android.ifboard.DictLearnManager.flushPending(this)
        val type = currentInputEditorInfo.inputType and InputType.TYPE_MASK_CLASS
        val variation = currentInputEditorInfo.inputType and InputType.TYPE_MASK_VARIATION
        if (type == InputType.TYPE_NULL ||
            // confirm URL suggestion in browser location bar, see also https://bugzilla.mozilla.org/show_bug.cgi?id=1999915
            type == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_URI
        ) {
            sendDownUpKeyEvents(keyCode)
            return
        }
        cursorMover.move(keyCode)
    }

    /** Ifboard: 触控板上下移动 */
    private fun handleVerticalArrow(keyCode: Int) {
        if (handleInlineDirectionKey(keyCode)) return
        org.fcitx.fcitx5.android.ifboard.DictLearnManager.flushPending(this)
        // 单行输入框没有上下行，发过去只会把光标甩到头尾或把焦点移走
        val type = currentInputEditorInfo.inputType
        if (type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            type and (InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) == 0
        ) return
        cursorMover.move(keyCode)
    }

    private val cursorMover by lazy {
        CursorMover(
            connection = { currentInputConnection },
            position = { currentInputSelection },
            predict = { selection.predict(it) },
            sendKey = { sendDownUpKeyEvents(it) },
            stopMonitor = {
                if (inputDeviceMgr.isVirtualKeyboard) currentInputConnection?.monitorCursorAnchor(false)
            }
        )
    }

    /** 手指开始 / 停止在空格触控板上移动光标 */
    fun setCursorPad(on: Boolean) {
        if (on) cursorMover.begin() else cursorMover.end()
    }

    /** Ifboard: 自动补在「.」「,」后面的空格所在的光标位置（-1 表示没有） */
    private var autoSpaceCursor = -1

    /** Ifboard: 自动加在「.」后面的那个空格的位置（-1 表示没有）；之后边打边判断后面的词是不是网址后缀 */
    private var dotSpaceAt = -1

    /** 已经因为网址后缀撤回了那个空格（x.com），这时 [dotSpaceAt] 是后缀第一个字母的位置 */
    private var dotSpaceJoined = false

    /** 撤回时后缀首字母是大写（句首自动大写成的 Com）：补回空格时恢复大写 */
    private var dotSpaceJoinedCap = false

    private fun resetDomainTracking() {
        dotSpaceAt = -1
        dotSpaceJoined = false
        dotSpaceJoinedCap = false
    }

    private fun isAsciiWord(w: String) = w.isNotEmpty() && w.all { it in 'a'..'z' || it in 'A'..'Z' }

    private val preeditInline by AppPrefs.getInstance().keyboard.preeditInline

    private fun isRimeIme(): Boolean =
        runCatching { fcitx.runImmediately { inputMethodEntryCached }.uniqueName == "rime" }.getOrDefault(false)

    /** 现在的拼音是不是写在应用的输入框里：用户打开了、在打中文、这个输入框也支持 */
    fun inlinePreedit(): Boolean = preeditInline && textInterceptor == null &&
        capabilityFlags.has(CapabilityFlag.Preedit) && isRimeIme()

    private enum class HostComposingMatch { Match, Mismatch, Unknown }

    private fun checkHostComposingMatch(ic: InputConnection, cursor: Int): HostComposingMatch {
        val expected = composingText.toString()
        if (expected.isEmpty()) return HostComposingMatch.Mismatch
        val pos = cursor - composing.start
        if (pos !in 0..expected.length) return HostComposingMatch.Mismatch
        val before = if (pos == 0) "" else ic.getTextBeforeCursor(pos, 0)?.toString() ?: return HostComposingMatch.Unknown
        val afterLen = expected.length - pos
        val after = if (afterLen == 0) "" else ic.getTextAfterCursor(afterLen, 0)?.toString() ?: return HostComposingMatch.Unknown
        return if (before.length == pos && after.length == afterLen && before + after == expected) {
            HostComposingMatch.Match
        } else {
            HostComposingMatch.Mismatch
        }
    }

    private fun moveInlineCursor(direction: InlinePreeditCursor.Move): Boolean {
        if (!hasInlineComposing()) return false
        val ic = currentInputConnection ?: return false
        val cur = selection.latest
        return when (val r = inlineCursor.move(direction, composing.start, composing.end, cur.start, cur.end)) {
            InlinePreeditCursor.MoveResult.Ignored -> false
            InlinePreeditCursor.MoveResult.Clamp -> true
            is InlinePreeditCursor.MoveResult.MoveTo -> {
                selection.predict(r.target)
                ic.setSelection(r.target, r.target)
                true
            }
        }
    }

    private fun movePanelCursor(direction: InlinePreeditCursor.Move): Boolean {
        if (!hasPanelPreedit()) return false
        return when (val r = inlineCursor.move(direction)) {
            InlinePreeditCursor.MoveResult.Ignored -> false
            InlinePreeditCursor.MoveResult.Clamp -> true
            is InlinePreeditCursor.MoveResult.MoveTo -> {
                inputView?.updatePanelPreeditCursor(inlineCursor.currentUiText(), r.offset)
                true
            }
        }
    }

    /** 视图重建或从实体键盘切回虚拟键盘时，把独立拼音栏当前缓存同步给状态机 */
    fun syncPanelPreeditIfNeeded(preedit: FormattedText) {
        if (!canUsePanelPreedit()) return
        val text = preedit.toString()
        if (text.isEmpty()) {
            resetPanelPreeditState()
            return
        }
        if (preeditCursorOwner == PreeditCursorOwner.PanelPreedit && inlineCursor.currentUiText() == text) return
        if (preeditCursorOwner == PreeditCursorOwner.HostComposing) inlineCursor.reset()
        preeditCursorOwner = PreeditCursorOwner.PanelPreedit
        inlineCursor.onInputPanelPreedit(text, preedit.cursor)
    }

    /** 给独立拼音栏渲染使用的视觉光标偏移（不改动引擎光标） */
    fun panelPreeditCursorFor(preedit: FormattedText): Int {
        val text = preedit.toString()
        if (text.isEmpty() || !hasPanelPreedit()) return preedit.cursor
        return inlineCursor.visualCursorFor(text) ?: preedit.cursor
    }

    /** 点击独立拼音栏停放光标：先保留整串候选，不立刻发给引擎；直到实际编辑时再同步光标 */
    fun tapPanelPreedit(offset: Int, preeditText: String) {
        if (!canUsePanelPreedit() || preeditText.isEmpty()) return
        if (preeditCursorOwner != PreeditCursorOwner.PanelPreedit || inlineCursor.currentUiText() != preeditText) {
            val cached = fcitx.runImmediately { inputPanelCached.preedit }
            if (cached.toString() != preeditText) return
            if (preeditCursorOwner == PreeditCursorOwner.HostComposing) inlineCursor.reset()
            preeditCursorOwner = PreeditCursorOwner.PanelPreedit
            inlineCursor.onInputPanelPreedit(preeditText, cached.cursor)
        }
        val clamped = offset.coerceIn(0, preeditText.length)
        if (!inlineCursor.isEngineAtEnd() && clamped == preeditText.length) {
            clearPanelPreeditDeferred()
            postFcitxJob {
                if (inputMethodEntryCached.uniqueName != "rime") return@postFcitxJob
                sendKey(PreeditEdit.caretToEnd(), KeyStates.Virtual)
            }
            return
        }
        inlineCursor.onCursorMoved(clamped)
        inputView?.updatePanelPreeditCursor(preeditText, inlineCursor.activeOffset(preeditText.length))
    }

    /** 按队列顺序安全清理独立拼音栏延迟光标，避免抢先覆盖排在前面的 postInlineEdit */
    fun clearPanelPreeditDeferred() {
        if (preeditCursorOwner != PreeditCursorOwner.PanelPreedit) return
        if (!inlineCursor.hasDeferred()) return
        val text = inlineCursor.currentUiText()
        inlineCursor.beginClearDeferred()
        if (text.isNotEmpty()) {
            inputView?.updatePanelPreeditCursor(text, inlineCursor.activeOffset(text.length))
        }
        postFcitxJob {
            inlineCursor.finishClearDeferred()
        }
    }

    /** 供 Fcitx 队列任务（reset / commitAndReset 等）清理独立拼音栏延迟光标 */
    fun clearDeferredCursorOnFcitxThread() {
        if (preeditCursorOwner != PreeditCursorOwner.HostComposing) {
            inlineCursor.clearDeferred()
        }
    }

    fun handleInlineDirectionKey(keyCode: Int): Boolean {
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> InlinePreeditCursor.Move.Left
            KeyEvent.KEYCODE_DPAD_RIGHT -> InlinePreeditCursor.Move.Right
            KeyEvent.KEYCODE_MOVE_HOME -> InlinePreeditCursor.Move.Home
            KeyEvent.KEYCODE_MOVE_END -> InlinePreeditCursor.Move.End
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> InlinePreeditCursor.Move.Stay
            else -> return false
        }
        return when {
            hasInlineComposing() -> moveInlineCursor(direction)
            hasPanelPreedit() -> movePanelCursor(direction)
            else -> false
        }
    }

    private fun postInlineEdit(
        kind: InlinePreeditCursor.EditKind,
        sendEdit: suspend FcitxAPI.() -> Unit
    ) {
        postFcitxJob {
            val cur = inputPanelCached.preedit
            when (val decision = inlineCursor.prepareEdit(kind, cur.toString(), cur.cursor)) {
                InlinePreeditCursor.EditDecision.Swallow -> return@postFcitxJob
                InlinePreeditCursor.EditDecision.PassThrough -> {
                    sendEdit()
                    return@postFcitxJob
                }
                is InlinePreeditCursor.EditDecision.SyncCaretThenEdit -> {
                    var token: InlinePreeditCursor.AnchorToken? = null
                    var finished = false
                    try {
                        val caretKey = if (decision.caretAtEnd) {
                            PreeditEdit.caretToEnd()
                        } else {
                            PreeditEdit.caret(decision.caretCodePoint)
                        }
                        sendKey(caretKey, KeyStates.Virtual)
                        sendEdit()
                        val edited = inputPanelCached.preedit
                        token = inlineCursor.afterEditBeforeCaretEnd(edited.toString(), edited.cursor)
                        if (token != null) {
                            sendKey(PreeditEdit.caretToEnd(), KeyStates.Virtual)
                            val afterEnd = inputPanelCached.preedit
                            inlineCursor.afterCaretEnd(token, afterEnd.toString(), afterEnd.cursor)
                        }
                        finished = true
                    } finally {
                        if (!finished) inlineCursor.abortEdit(token)
                    }
                }
            }
        }
    }

    /**
     * 行内拼音或独立拼音栏输入时的字母/分隔符按键处理：
     * - 行内模式：宿主正有非空选区时先安全结束 composing，避免替换错位；
     * - 独立拼音栏：不触碰宿主选区与 composing，非编辑键按队列顺序清理延迟光标；
     * - 光标停在拼音中间时先同步挂起光标再编辑，并送回末尾更新整串候选。
     */
    fun handleInlinePreeditKey(act: String, states: KeyStates, code: Int): Boolean {
        if (hasInlineComposing()) {
            if (!InlinePreeditCursor.isInlineEditText(act)) {
                inlineCursor.clearDeferred()
                return false
            }
            if (selection.latest.isNotEmpty()) {
                org.fcitx.fcitx5.android.input.keyboard.TypoCorrector.clear()
                finishComposing()
                postFcitxJob {
                    reset()
                    sendKey(act, states.states, code)
                }
                return true
            }
            if (!inlineCursor.hasDeferred()) return false
            org.fcitx.fcitx5.android.input.keyboard.TypoCorrector.clear()
            postInlineEdit(InlinePreeditCursor.EditKind.Insert) {
                sendKey(act, states.states, code)
            }
            return true
        }
        if (hasPanelPreedit()) {
            if (!InlinePreeditCursor.isInlineEditText(act)) {
                clearPanelPreeditDeferred()
                return false
            }
            if (!inlineCursor.hasDeferred()) return false
            org.fcitx.fcitx5.android.input.keyboard.TypoCorrector.clear()
            postInlineEdit(InlinePreeditCursor.EditKind.Insert) {
                sendKey(act, states.states, code)
            }
            return true
        }
        return false
    }

    /**
     * 行内拼音或独立拼音栏输入时的功能键/方向键处理：
     * - 左右/首尾/触控板上下只在拼音内移动光标，不发给引擎，保持整串候选且边界不提交；
     * - 退格在拼音最前时拦截不删正文；在拼音中间时同步光标后删除并重算整串候选；
     * - 空格/回车/Esc（及独立拼音栏的音节替换键值）清理延迟光标，按引擎末尾整串上屏或取消。
     */
    fun handleInlinePreeditSym(sym: KeySym, states: KeyStates): Boolean {
        if (hasInlineComposing()) {
            return when (sym.sym) {
                FcitxKeyMapping.FcitxKey_Left -> moveInlineCursor(InlinePreeditCursor.Move.Left)
                FcitxKeyMapping.FcitxKey_Right -> moveInlineCursor(InlinePreeditCursor.Move.Right)
                FcitxKeyMapping.FcitxKey_Up, FcitxKeyMapping.FcitxKey_Down -> {
                    if (states.virtual) moveInlineCursor(InlinePreeditCursor.Move.Stay) else false
                }
                FcitxKeyMapping.FcitxKey_BackSpace -> {
                    if (selection.latest.isNotEmpty()) {
                        org.fcitx.fcitx5.android.input.keyboard.TypoCorrector.clear()
                        finishComposing()
                        postFcitxJob { reset() }
                        deleteSelection()
                        return true
                    }
                    if (inlineCursor.isAtStart()) return true
                    if (!inlineCursor.hasDeferred()) return false
                    org.fcitx.fcitx5.android.input.keyboard.TypoCorrector.clear()
                    postInlineEdit(InlinePreeditCursor.EditKind.Backspace) {
                        sendKey(sym, states)
                    }
                    true
                }
                FcitxKeyMapping.FcitxKey_space,
                FcitxKeyMapping.FcitxKey_Return,
                FcitxKeyMapping.FcitxKey_Escape -> {
                    inlineCursor.clearDeferred()
                    false
                }
                else -> false
            }
        }
        if (hasPanelPreedit()) {
            return when (sym.sym) {
                FcitxKeyMapping.FcitxKey_Left -> movePanelCursor(InlinePreeditCursor.Move.Left)
                FcitxKeyMapping.FcitxKey_Right -> movePanelCursor(InlinePreeditCursor.Move.Right)
                FcitxKeyMapping.FcitxKey_Up, FcitxKeyMapping.FcitxKey_Down -> {
                    if (states.virtual) movePanelCursor(InlinePreeditCursor.Move.Stay) else false
                }
                FcitxKeyMapping.FcitxKey_BackSpace -> {
                    if (inlineCursor.isAtStart()) return true
                    if (!inlineCursor.hasDeferred()) return false
                    org.fcitx.fcitx5.android.input.keyboard.TypoCorrector.clear()
                    postInlineEdit(InlinePreeditCursor.EditKind.Backspace) {
                        sendKey(sym, states)
                    }
                    true
                }
                FcitxKeyMapping.FcitxKey_space,
                FcitxKeyMapping.FcitxKey_Return,
                FcitxKeyMapping.FcitxKey_Escape -> {
                    clearPanelPreeditDeferred()
                    false
                }
                else -> {
                    if (PreeditEdit.isEditOp(sym)) {
                        clearPanelPreeditDeferred()
                    }
                    false
                }
            }
        }
        return false
    }

    /** 当前是英文键盘 */
    private fun isEnglishInput(): Boolean = runCatching {
        val entry = fcitx.runImmediately { inputMethodEntryCached }
        org.fcitx.fcitx5.android.input.keyboard.KeyboardCatalog.isEnglish(entry.uniqueName)
    }.getOrDefault(false)

    /** 是不是网址后缀：不是英文单词的后缀（com / org / cn …）全小写或首字母大写都认；net / info 等只认全小写 */
    private fun isDomainTld(word: String): Boolean {
        if (!isAsciiWord(word)) return false
        val lower = word.lowercase()
        val capitalized = word[0].isUpperCase() && word.substring(1) == word.substring(1).lowercase()
        return when {
            lower in DomainTlds -> word == lower || capitalized
            lower in DomainTldsLowerOnly -> word == lower
            else -> false
        }
    }

    /**
     * 组字（英文边打边显示）时的网址后缀判断：组字内容一凑成后缀，就先撤下组字、删掉句点后的自动空格；
     * 组字内容不再是后缀时补回空格。返回 true 表示改动了组字区（调用方需要重新放上组字内容）。
     */
    private fun adjustDomainSpaceForComposing(ic: InputConnection, preedit: String): Boolean {
        val at = dotSpaceAt
        if (at < 0) return false
        // 只在英文输入时判断：拼音的组字（de、ca…）不是网址
        if (!isAsciiWord(preedit) || !isEnglishInput()) {
            resetDomainTracking()
            return false
        }
        val cs = if (composing.isEmpty()) selection.latest.start else composing.start
        val joined = dotSpaceJoined
        if (cs != (if (joined) at else at + 1)) {
            resetDomainTracking()
            return false
        }
        // 核对组字区前面确实是「x. 」（撤回前）或「x.」（撤回后）
        val compLen = (selection.latest.start - cs).coerceAtLeast(0)
        val b = ic.getTextBeforeCursor(compLen + 3, 0)?.toString().orEmpty().dropLast(compLen)
        val n = b.length
        val shapeOk = if (joined) {
            n >= 2 && b[n - 1] == '.' && b[n - 2].isLetterOrDigit()
        } else {
            n >= 3 && b[n - 1] == ' ' && b[n - 2] == '.' && b[n - 3].isLetterOrDigit()
        }
        if (!shapeOk) {
            resetDomainTracking()
            return false
        }
        val tld = isDomainTld(preedit)
        if (!joined && tld) {
            if (composing.isNotEmpty()) ic.setComposingText("", 1)
            ic.deleteSurroundingText(1, 0)
            composing.clear()
            selection.predict(cs - 1)
            dotSpaceJoined = true
            dotSpaceJoinedCap = preedit[0].isUpperCase()
            return true
        }
        if (joined && !tld) {
            if (composing.isNotEmpty()) ic.setComposingText("", 1)
            ic.commitText(" ", 1)
            composing.clear()
            selection.predict(cs + 1)
            dotSpaceJoined = false
            dotSpaceJoinedCap = false
            return true
        }
        return false
    }

    /**
     * 「example. com」→「example.com」，边打边判断：句点后自动加了空格，接着打的字母一凑成网址后缀
     * （com / org / cn …）就立刻撤回那个空格（马上发送也没问题）；之后再打字母使它不再是后缀
     * （come、computer），立刻补回空格并恢复原来的大写。
     * 返回要代替 [text] 提交的文本；null 表示照常提交 [text]。
     */
    private fun trackDomainWord(text: String, ic: InputConnection): String? {
        val at = dotSpaceAt
        if (at < 0) return null
        // 打了字母以外的东西（空格、标点、数字…）：这个词结束，不再跟踪
        if (!isAsciiWord(text) || composing.isNotEmpty()) {
            resetDomainTracking()
            return null
        }
        val cursor = selection.latest.start
        if (selection.latest.end != cursor) {
            resetDomainTracking()
            return null
        }
        val wordStart = if (dotSpaceJoined) at else at + 1
        val existingLen = cursor - wordStart
        if (existingLen !in 0..12) {
            resetDomainTracking()
            return null
        }
        // 撤回前：「x. 词」；撤回后：「x.词」——核对光标前的文字确实是这个样子（防止光标挪走后误改）
        val before = ic.getTextBeforeCursor(existingLen + 3, 0)?.toString().orEmpty()
        val n = before.length
        val shapeOk = when {
            dotSpaceJoined -> n >= existingLen + 2 && before[n - existingLen - 1] == '.' &&
                before[n - existingLen - 2].isLetterOrDigit()
            else -> n >= existingLen + 3 && before[n - existingLen - 1] == ' ' &&
                before[n - existingLen - 2] == '.' && before[n - existingLen - 3].isLetterOrDigit()
        }
        val existing = before.takeLast(existingLen)
        if (!shapeOk || (existingLen > 0 && !isAsciiWord(existing))) {
            resetDomainTracking()
            return null
        }
        val word = existing + text
        if (!dotSpaceJoined) {
            if (!isDomainTld(word)) return null // 还不是后缀：继续等
            // 凑成后缀：撤回空格，后缀改小写
            dotSpaceJoinedCap = word[0].isUpperCase()
            dotSpaceJoined = true
            ic.deleteSurroundingText(existingLen + 1, 0)
            selection.predict(cursor - existingLen - 1)
            return word.lowercase()
        }
        if (isDomainTld(word.lowercase())) return text.lowercase() // 仍是后缀（如 co → com 之类）
        // 不再是后缀（come、computer）：补回空格，恢复原来的大写
        dotSpaceJoined = false
        val restored = if (dotSpaceJoinedCap && existing.isNotEmpty()) {
            existing.replaceFirstChar { it.uppercaseChar() }
        } else {
            existing
        }
        dotSpaceJoinedCap = false
        ic.deleteSurroundingText(existingLen, 0)
        selection.predict(cursor - existingLen)
        return " $restored$text"
    }
    private val autoSpaceAfterPeriod by prefs.keyboard.autoSpaceAfterPeriod

    private fun editorAllowsAutoSpace(): Boolean {
        val type = currentInputEditorInfo?.inputType ?: return false
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_FILTER -> false
            else -> {
                val info = currentInputEditorInfo
                // 登录 / 账号类输入框几乎都会关掉输入建议，而且是单行、不要句首大写和自动更正。
                // Gemini / Google 搜索等聊天框也关了输入建议，但它们是多行、要求句首大写 / 自动更正，照常加空格
                val proseHints = InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_CAP_WORDS or
                    InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
                if (type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0 && type and proseHints == 0) return false
                // 很多 App 与网页的账号框只是普通文本框：按提示文字识别邮箱 / 账号 / 密码 / 网址
                val hint = listOfNotNull(info?.hintText, info?.label).joinToString(" ")
                !AccountFieldHint.containsMatchIn(hint)
            }
        }
    }

    /**
     * 正在输入的内容看起来是邮箱 / 网址 / 账号：当前这串字符（上一个空白之后）里有 @ / : 之类，
     * 或者单行输入框里到目前为止一个空格都没有（john.doe、example.com 这类）。
     */
    private fun looksLikeAccountText(ic: InputConnection, beforeStart: Int, composingLen: Int, text: String): Boolean {
        val existing = ic.getTextBeforeCursor(AccountScanChars + composingLen, 0)
            ?.toString().orEmpty().dropLast(composingLen)
        val all = existing + text.dropLast(1)
        val token = all.takeLastWhile { !it.isWhitespace() }
        if (token.any { it == '@' || it == '/' || it == ':' || it == '\\' }) return true
        // 网址：www. / http 开头，或这串字符里已经有一个点（mail.google. 的第二个点）
        if (token.startsWith("www", ignoreCase = true) || token.startsWith("http", ignoreCase = true)) return true
        if (token.length >= 3 && token.contains('.') &&
            token.substringAfterLast('.').let { it.length >= 2 && it.all { c -> c.isLetterOrDigit() || c == '-' } }
        ) return true
        val type = currentInputEditorInfo?.inputType ?: 0
        val multiLine = type and (InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0
        val reachedStart = existing.length < AccountScanChars && beforeStart <= existing.length
        return !multiLine && reachedStart && all.none { it.isWhitespace() }
    }

    /**
     * 「输入 . 或 , 后自动加空格」：返回实际要提交的文本，null 表示这次提交被吞掉
     * （紧跟自动空格之后用户又按了空格）。
     * 兼容「单词.」「候选.」这类和句点一起提交的情况。
     */
    private fun applyAutoSpaceAfterPeriod(text: String, ic: InputConnection): String? {
        val prevAuto = autoSpaceCursor
        autoSpaceCursor = -1
        if (!autoSpaceAfterPeriod || text.isEmpty()) return text
        if (dotSpaceAt >= 0 && composing.isNotEmpty()) {
            // 组字的词上屏，这个词结束：
            //  · 已撤回空格且上屏的正是网址后缀：统一小写（句首自动大写成的 Com → com）
            //  · 已撤回空格但上屏的是别的词（选了联想词 company、拼音上屏「的」）：把空格补回去
            val joined = dotSpaceJoined
            resetDomainTracking()
            if (joined) return if (isDomainTld(text)) text.lowercase() else " $text"
            if (isAsciiWord(text)) return text
        }
        if (dotSpaceAt >= 0) {
            // 句点后自动空格之后正在打的词：凑成网址后缀就立刻撤回空格，不再是后缀就立刻补回
            trackDomainWord(text, ic)?.let { return it }
            if (isAsciiWord(text) && dotSpaceAt >= 0) return text
        }
        val cursorNow = selection.latest.start
        val justAutoSpaced = composing.isEmpty() && prevAuto >= 0 && prevAuto == cursorNow &&
            selection.latest.end == cursorNow
        if (justAutoSpaced) {
            if (text == " ") return null
            // 自动空格后紧接标点（如「.」「,」「)」）：先收回那个空格，标点贴着前文
            if (text[0] in AutoSpaceGluePunct && ic.getTextBeforeCursor(1, 0)?.toString() == " ") {
                ic.deleteSurroundingText(1, 0)
                selection.predict(cursorNow - 1)
            }
        }
        val mark = text.last()
        if ((mark != '.' && mark != ',') || !editorAllowsAutoSpace()) return text
        // 句点前两个字符：取「输入框里组字区之前的文字 + 本次提交」的末尾
        val beforeStart = if (composing.isEmpty()) selection.latest.start else composing.start
        val composingLen = (selection.latest.start - beforeStart).coerceAtLeast(0)
        val existing = ic.getTextBeforeCursor(2 + composingLen, 0)
            ?.toString().orEmpty().dropLast(composingLen).takeLast(2)
        val tail = (existing + text.dropLast(1)).takeLast(2)
        val prev = tail.lastOrNull()
        val prev2 = if (tail.length >= 2) tail[0] else null
        // 小数点 / 千分位（3.14、1,000）、行首或空格后（.net）不加；连续标点（,, / ...）交给收回空格的逻辑
        if (prev == null || prev.isDigit() || prev.isWhitespace()) return text
        // 正在输入邮箱 / 网址 / 账号时不加
        if (looksLikeAccountText(ic, beforeStart, composingLen, text)) return text
        // 句点前只有单个字母（e.g. / U.S. / J. K.）不加，免得缩写被拆开；逗号不受此限
        if (mark == '.' && prev.isLetter() && prev.code < 0x80 && (prev2 == null || !prev2.isLetter())) return text
        val start = when {
            composing.isNotEmpty() -> composing.start
            else -> minOf(selection.latest.start, selection.latest.end)
        }
        autoSpaceCursor = start + text.length + 1
        resetDomainTracking()
        if (mark == '.') dotSpaceAt = start + text.length
        return "$text "
    }

    private val autoPairSymbols by prefs.keyboard.autoPairSymbols
    private val autoPair = AutoPair()

    /** 用户自己打出来的字符：结尾是括号、引号时按需要成对补全。粘贴、语音等整段的文字不走这里 */
    fun commitTyped(text: String) {
        val mark = text.lastOrNull()
        val ic = currentInputConnection
        if (!autoPairSymbols || mark == null || ic == null || textInterceptor != null || !AutoPair.concerns(mark) ||
            selection.latest.isNotEmpty() && composing.isEmpty() || !editorAllowsAutoSpace()
        ) return commitText(text)
        val composingLen = if (composing.isEmpty()) 0 else (selection.latest.start - composing.start).coerceAtLeast(0)
        val before = ic.getTextBeforeCursor(PAIR_LOOK_BACK + composingLen, 0)?.dropLast(composingLen)?.toString().orEmpty()
        val body = text.dropLast(1)
        val step = autoPair.onType(mark, before + body, ic.getTextAfterCursor(1, 0) ?: "")
        val typed: (String) -> Unit = { commitText(it) }
        ic.withBatchEdit {
            when (step) {
                AutoPair.Step.Plain -> typed(text)
                is AutoPair.Step.Open -> {
                    typed(body + step.open)
                    // 第二个参数 0：光标留在补上去的符号前面
                    ic.commitText(step.close.toString(), 0)
                }
                is AutoPair.Step.Close -> {
                    ic.deleteSurroundingText(0, 1)
                    typed(body + step.close)
                }
            }
        }
    }

    /** 光标夹在刚补好的一对中间时按退格：先去掉右半边，左半边照常删 */
    private fun removeEmptyPair() {
        if (!autoPairSymbols || autoPair.idle || selection.latest.isNotEmpty()) return
        val ic = currentInputConnection ?: return
        if (autoPair.onBackspace(ic.getTextBeforeCursor(1, 0)?.lastOrNull(), ic.getTextAfterCursor(1, 0)?.firstOrNull())) {
            ic.deleteSurroundingText(0, 1)
        }
    }

    /** 另起一行。终端这类不收文字的地方还是送回车键 */
    fun commitNewline() {
        if (textInterceptor == null && currentInputEditorInfo?.inputType == InputType.TYPE_NULL) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        } else commitText("\n")
    }

    fun commitText(text: String, cursor: Int = -1) {
        textInterceptor?.let { it.onCommit(text); return }
        settleInk()
        val ic = currentInputConnection ?: return
        @Suppress("NAME_SHADOWING")
        val text = applyAutoSpaceAfterPeriod(text, ic) ?: return
        // when composing text equals commit content, finish composing text as-is
        if (composing.isNotEmpty() && composingText.toString() == text) {
            val c = if (cursor == -1) text.length else cursor
            val target = composing.start + c
            resetComposingState()
            ic.withBatchEdit {
                if (selection.current.start != target) {
                    selection.predict(target)
                    ic.setSelection(target, target)
                }
                ic.finishComposingText()
            }
            return
        }
        // committed text should replace composing (if any), replace selected range (if any),
        // or simply prepend before cursor
        val start = if (composing.isEmpty()) selection.latest.start else composing.start
        resetComposingState()
        if (cursor == -1) {
            selection.predict(start + text.length)
            ic.commitText(text, 1)
        } else {
            val target = start + cursor
            selection.predict(target)
            ic.withBatchEdit {
                commitText(text, 1)
                setSelection(target, target)
            }
        }
    }

    private fun sendDownKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int = 0) {
        currentInputConnection?.sendKeyEvent(
            KeyEvent(
                eventTime,
                eventTime,
                KeyEvent.ACTION_DOWN,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                ScancodeMapping.keyCodeToScancode(keyEventCode),
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
            )
        )
    }

    private fun sendUpKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int = 0) {
        currentInputConnection?.sendKeyEvent(
            KeyEvent(
                eventTime,
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                ScancodeMapping.keyCodeToScancode(keyEventCode),
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
            )
        )
    }

    /** 清空输入框：选中内容与光标前后全部文字，作为一次批量编辑 */
    fun deleteAllText() {
        org.fcitx.fcitx5.android.ifboard.DictLearnManager.onBackspaceCommitted(this, Int.MAX_VALUE / 2)
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            // 全选后一次性删除：编辑器把它记成一步，误清空时一次撤销就能全部找回
            if (ic.performContextMenuAction(android.R.id.selectAll)) {
                ic.commitText("", 1)
                return
            }
            if (ic.getSelectedText(0)?.isNotEmpty() == true) ic.commitText("", 1)
            // 不支持全选的编辑器：分批删，直到光标前后都没有文字
            for (i in 0 until 50) {
                val before = ic.getTextBeforeCursor(DeleteAllChunk, 0)?.length ?: 0
                val after = ic.getTextAfterCursor(DeleteAllChunk, 0)?.length ?: 0
                if (before == 0 && after == 0) break
                ic.deleteSurroundingText(before, after)
            }
        } finally {
            ic.endBatchEdit()
        }
    }

    fun deleteSelection() {
        val lastSelection = selection.latest
        if (lastSelection.isEmpty()) return
        val selected = currentInputConnection?.getSelectedText(0)?.toString().orEmpty()
        if (selected.isNotEmpty()) {
            org.fcitx.fcitx5.android.ifboard.DictLearnManager.onWordDeleted(this, selected)
        } else {
            org.fcitx.fcitx5.android.ifboard.DictLearnManager.onBackspaceCommitted(this, (lastSelection.end - lastSelection.start).coerceAtLeast(1))
        }
        selection.predict(lastSelection.start)
        currentInputConnection?.commitText("", 1)
    }

    fun sendCombinationKeyEvents(
        keyEventCode: Int,
        alt: Boolean = false,
        ctrl: Boolean = false,
        shift: Boolean = false
    ) {
        var metaState = 0
        if (alt) metaState = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        if (ctrl) metaState = metaState or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        if (shift) metaState = metaState or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        val eventTime = SystemClock.uptimeMillis()
        if (alt) sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT)
        if (ctrl) sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT)
        if (shift) sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT)
        sendDownKeyEvent(eventTime, keyEventCode, metaState)
        sendUpKeyEvent(eventTime, keyEventCode, metaState)
        if (shift) sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT)
        if (ctrl) sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT)
        if (alt) sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT)
    }

    fun applySelectionOffset(offsetStart: Int, offsetEnd: Int = 0) {
        val lastSelection = selection.latest
        currentInputConnection?.also {
            val start = max(lastSelection.start + offsetStart, 0)
            val end = max(lastSelection.end + offsetEnd, 0)
            if (start > end) return
            selection.predict(start, end)
            it.setSelection(start, end)
        }
    }

    fun cancelSelection() {
        val lastSelection = selection.latest
        if (lastSelection.isEmpty()) return
        val end = lastSelection.end
        selection.predict(end)
        currentInputConnection?.setSelection(end, end)
    }

    private lateinit var lastKnownConfig: Configuration

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // 手机内存吃紧：没在用的语音、翻译引擎先放掉，用到时再加载
        if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_BACKGROUND) {
            org.fcitx.fcitx5.android.ifboard.voice.OfflineAsr.onLowMemory()
            HandwritingEngine.onLowMemory()
            BorderBeam.trim()
            org.fcitx.fcitx5.android.ifboard.predict.NextWords.release()
            org.fcitx.fcitx5.android.ifboard.translate.OfflineTranslate.release()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        resetPanelPreeditState()
        postFcitxJob {
            clearDeferredCursorOnFcitxThread()
            reset()
        }
        /**
         * skip keyboard|keyboardHidden changes, because we have [inputDeviceMgr]
         * skip uiMode (system light/dark mode) changes, because we have [onThemeChangeListener]
         * to replace InputView(s) when needed
         * [android.inputmethodservice.InputMethodService.onConfigurationChanged] would call
         * resetStateForNewConfiguration() which calls initViews() causes InputView(s) to be replaced again
         * https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/inputmethodservice/InputMethodService.java#1984
         */
        val f = ActivityInfo.CONFIG_KEYBOARD or
                ActivityInfo.CONFIG_KEYBOARD_HIDDEN or
                ActivityInfo.CONFIG_UI_MODE
        val diff = lastKnownConfig.diff(newConfig)
        Timber.d("onConfigurationChanged diff=$diff")
        /**
         * perform `super.onConfigurationChanged` only when `newConfig` diff fall outside "skipped" flags
         * we have to calculate the mask ourselves because nobody knows how `handledConfigChanges` works
         * https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/inputmethodservice/InputMethodService.java#1876
         */
        if (diff and f != diff) {
            super.onConfigurationChanged(newConfig)
        }
        lastKnownConfig = newConfig
        org.fcitx.fcitx5.android.utils.UiLanguage.legacyApply(resources)
        window.window?.let {
            navbarMgr.evaluate(it, inputDeviceMgr.isVirtualKeyboard)
        }
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        leavePenBar()
        HostAppearance.onWindowVisible(false)
        inputView?.stopBeam()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        HostAppearance.onWindowVisible(true)
        ExactColorKeeper.check(this)
        evaluateNavbar()
        inputView?.let { MiuiBottomBar.applyTheme(it.theme) }
        // 键盘重新显示时也确认一次边距（锁屏 / 分屏切换后可能是旧值）
        inputView?.requestApplyInsets()
        if (!penBarOn) inputView?.playBeam()
        ClipboardManager.syncFromSystemClipboard()
        // 输入框里正在转换的那一段跟着键盘的主色，不用系统自带的粉色、青色
        highlightColor = ThemeManager.activeTheme.genericActiveBackgroundColor.alpha(0.3f)
        InputFeedbacks.syncSystemPrefs()
    }

    override fun onCreateInputView(): View? {
        replaceInputViews(ThemeManager.activeTheme)
        // We will call `setInputView` by ourselves. This is fine.
        return null
    }

    override fun setInputView(view: View) {
        super.setInputView(view)
        // input method layout has not changed in 11 years:
        // https://android.googlesource.com/platform/frameworks/base/+/ae3349e1c34f7aceddc526cd11d9ac44951e97b6/core/res/res/layout/input_method.xml
        // expand inputArea to fullscreen
        contentView.findViewById<FrameLayout>(android.R.id.inputArea)
            .updateLayoutParams<ViewGroup.LayoutParams> {
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
        /**
         * expand InputView to fullscreen, since [android.inputmethodservice.InputMethodService.setInputView]
         * would set InputView's height to [ViewGroup.LayoutParams.WRAP_CONTENT]
         */
        view.updateLayoutParams<ViewGroup.LayoutParams> {
            height = ViewGroup.LayoutParams.MATCH_PARENT
        }
        MiuiBottomBar.attach(contentView.findViewById(android.R.id.inputArea)) {
            inputView?.let {
                it.requestApplyInsets()
                MiuiBottomBar.applyTheme(it.theme)
            }
        }
        (view as? InputView)?.let { MiuiBottomBar.applyTheme(it.theme) }
        fillWidth()
    }

    /** 导航栏「仅换颜色」时系统会给窗口垫出摄像头那么宽的空白：去掉，要让开的地方由 InputView 自己算 */
    private fun fillWidth() {
        var root: View = contentView
        while (root.parent !== decorView) root = root.parent as? View ?: return
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            ViewCompat.onApplyWindowInsets(v, insets).also {
                if (v.paddingLeft != 0 || v.paddingRight != 0) v.setPadding(0, v.paddingTop, 0, v.paddingBottom)
            }
        }
    }

    override fun onConfigureWindow(win: Window, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (win.attributes.layoutInDisplayCutoutMode != mode) {
                win.attributes = win.attributes.apply {
                    layoutInDisplayCutoutMode = mode
                }
            }
        }
        win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private var inputViewLocation = intArrayOf(0, 0)

    fun updateFloatingWindowState() {
        evaluateNavbar()
        if (::decorView.isInitialized) {
            decorView.requestLayout()
        }
    }

    override fun onComputeInsets(outInsets: Insets) {
        val bar = penBar
        if (penBarOn && bar != null) {
            outInsets.apply {
                contentTopInsets = decorView.height
                visibleTopInsets = decorView.height
                touchableInsets = Insets.TOUCHABLE_INSETS_REGION
                touchableRegion.setEmpty()
                bar.collect(touchableRegion)
            }
            return
        }
        if (inputDeviceMgr.isVirtualKeyboard) {
            val view = inputView
            if (view != null && view.isFloating) {
                val n = decorView.findViewById<View>(android.R.id.navigationBarBackground)?.height ?: 0
                val h = decorView.height - n
                outInsets.apply {
                    contentTopInsets = h
                    visibleTopInsets = h
                    touchableInsets = Insets.TOUCHABLE_INSETS_REGION
                    touchableRegion.setEmpty()
                    view.collectTouchableRegions(touchableRegion)
                }
                return
            }
            view?.keyboardView?.let { kv ->
                kv.getLocationInWindow(inputViewLocation)
                // 悬浮 ⇄ 停靠过渡动画期间键盘带着平移量：按最终位置算，免得应用区域被临时压缩露出黑底
                inputViewLocation[1] -= kv.translationY.toInt()
            }
            outInsets.apply {
                val top = inputViewLocation[1] - (view?.bumpRoomPx ?: 0)
                contentTopInsets = top
                visibleTopInsets = top
                // 拼音栏浮在键盘上边，要能点；没有拼音时键盘上面的点按照旧都给应用
                if (view?.preeditShown == true) {
                    touchableInsets = Insets.TOUCHABLE_INSETS_REGION
                    touchableRegion.set(0, inputViewLocation[1], decorView.width, decorView.height)
                    view.collectPreeditRegion(touchableRegion)
                } else {
                    touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE
                }
            }
        } else {
            val n = decorView.findViewById<View>(android.R.id.navigationBarBackground)?.height ?: 0
            val h = decorView.height - n
            outInsets.apply {
                contentTopInsets = h
                visibleTopInsets = h
                touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE
            }
        }
    }

    // always show InputView since we delegate CandidatesView's visibility to it
    @SuppressLint("MissingSuperCall")
    override fun onEvaluateInputViewShown() = true

    fun superEvaluateInputViewShown() = super.onEvaluateInputViewShown()

    override fun onEvaluateFullscreenMode() = false

    private fun forwardKeyEvent(event: KeyEvent): Boolean {
        val up = event.action == KeyEvent.ACTION_UP
        if (up && swallowedInlineKeyCodes.remove(event.keyCode)) {
            return true
        }
        val sym = KeySym.fromKeyEvent(event)
        if (sym != null) {
            val states = KeyStates.fromKeyEvent(event)
            if (!up && hasInlineComposing() && !states.ctrl && !states.alt && !states.meta && !states.shift) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_MOVE_HOME,
                    KeyEvent.KEYCODE_MOVE_END -> {
                        if (handleInlineDirectionKey(event.keyCode)) {
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_DEL -> {
                        if (selection.latest.isNotEmpty()) {
                            finishComposing()
                            postFcitxJob { reset() }
                            deleteSelection()
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                        if (inlineCursor.isAtStart()) {
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                        if (inlineCursor.hasDeferred()) {
                            val timestamp = cachedKeyEventIndex++
                            cachedKeyEvents.put(timestamp, event)
                            postInlineEdit(InlinePreeditCursor.EditKind.Backspace) {
                                sendKey(sym, states, event.scanCode, false, timestamp)
                            }
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_FORWARD_DEL -> {
                        if (selection.latest.isNotEmpty()) {
                            finishComposing()
                            postFcitxJob { reset() }
                            deleteSelection()
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                        if (inlineCursor.isAtEnd()) {
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                        if (inlineCursor.hasDeferred()) {
                            val timestamp = cachedKeyEventIndex++
                            cachedKeyEvents.put(timestamp, event)
                            postInlineEdit(InlinePreeditCursor.EditKind.ForwardDelete) {
                                sendKey(sym, states, event.scanCode, false, timestamp)
                            }
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_SPACE,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_ESCAPE -> inlineCursor.clearDeferred()
                    else -> {
                        val ch = event.unicodeChar
                        if (ch in 1..0xFFFF && InlinePreeditCursor.isInlineEditText(ch.toChar().toString())) {
                            if (selection.latest.isNotEmpty()) {
                                finishComposing()
                                val timestamp = cachedKeyEventIndex++
                                cachedKeyEvents.put(timestamp, event)
                                postFcitxJob {
                                    reset()
                                    sendKey(sym, states, event.scanCode, false, timestamp)
                                }
                                swallowedInlineKeyCodes.add(event.keyCode)
                                return true
                            }
                            if (inlineCursor.hasDeferred()) {
                                val timestamp = cachedKeyEventIndex++
                                cachedKeyEvents.put(timestamp, event)
                                postInlineEdit(InlinePreeditCursor.EditKind.Insert) {
                                    sendKey(sym, states, event.scanCode, false, timestamp)
                                }
                                swallowedInlineKeyCodes.add(event.keyCode)
                                return true
                            }
                        }
                    }
                }
            } else if (!up && hasPanelPreedit() && !states.ctrl && !states.alt && !states.meta && !states.shift) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_MOVE_HOME,
                    KeyEvent.KEYCODE_MOVE_END -> {
                        if (handleInlineDirectionKey(event.keyCode)) {
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_DEL -> {
                        if (inlineCursor.isAtStart()) {
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                        if (inlineCursor.hasDeferred()) {
                            val timestamp = cachedKeyEventIndex++
                            cachedKeyEvents.put(timestamp, event)
                            postInlineEdit(InlinePreeditCursor.EditKind.Backspace) {
                                sendKey(sym, states, event.scanCode, false, timestamp)
                            }
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_FORWARD_DEL -> {
                        if (inlineCursor.isAtEnd()) {
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                        if (inlineCursor.hasDeferred()) {
                            val timestamp = cachedKeyEventIndex++
                            cachedKeyEvents.put(timestamp, event)
                            postInlineEdit(InlinePreeditCursor.EditKind.ForwardDelete) {
                                sendKey(sym, states, event.scanCode, false, timestamp)
                            }
                            swallowedInlineKeyCodes.add(event.keyCode)
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_SPACE,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_ESCAPE -> clearPanelPreeditDeferred()
                    else -> {
                        val ch = event.unicodeChar
                        if (ch in 1..0xFFFF && InlinePreeditCursor.isInlineEditText(ch.toChar().toString())) {
                            if (inlineCursor.hasDeferred()) {
                                val timestamp = cachedKeyEventIndex++
                                cachedKeyEvents.put(timestamp, event)
                                postInlineEdit(InlinePreeditCursor.EditKind.Insert) {
                                    sendKey(sym, states, event.scanCode, false, timestamp)
                                }
                                swallowedInlineKeyCodes.add(event.keyCode)
                                return true
                            }
                        } else if (ch > 0 && inlineCursor.hasDeferred()) {
                            clearPanelPreeditDeferred()
                        }
                    }
                }
            }
            // reason to use a self increment index rather than timestamp:
            // KeyUp and KeyDown events actually can happen on the same time
            val timestamp = cachedKeyEventIndex++
            cachedKeyEvents.put(timestamp, event)
            postFcitxJob {
                sendKey(sym, states, event.scanCode, up, timestamp)
            }
            return true
        }
        Timber.d("Skipped KeyEvent: $event")
        return false
    }

    /** 正在手写：从屏幕边上起笔会被小米、vivo 这些系统当成侧滑返回，别把键盘收走 */
    var holdBack: (() -> Boolean)? = null
    private var backHeld = false

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && isInputViewShown && holdBack?.invoke() == true) {
            backHeld = true
            return true
        }
        backHeld = false
        // request to show floating CandidatesView when pressing physical keyboard
        if (inputDeviceMgr.evaluateOnKeyDown(event, this)) {
            postFcitxJob {
                focus(true)
            }
            forceShowSelf()
        }
        return forwardKeyEvent(event) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && backHeld) {
            backHeld = false
            return true
        }
        return forwardKeyEvent(event) || super.onKeyUp(keyCode, event)
    }

    // Added in API level 14, deprecated in 29
    // it's needed because editors still use it even on API 36
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onViewClicked(focusChanged: Boolean) {
        super.onViewClicked(focusChanged)
        inputDeviceMgr.evaluateOnViewClicked(this)
        // 安卓 17 起，键盘已经露面时系统不再告诉我们是手指还是笔点的：等一下，没等到笔迹就是手指
        if (penBarOn) decorView.postDelayed({
            val now = SystemClock.uptimeMillis()
            val pen = HandwritingPrefs.stylusSupported && now - (stylusWriting?.lastPen ?: 0) < 700
            if (penBarOn && !pen && now - toolTypeAt > 400) openKeyboard()
        }, 150)
    }

    /** 上次系统告诉我们用什么点的 */
    private var toolTypeAt = 0L

    @RequiresApi(34)
    override fun onUpdateEditorToolType(toolType: Int) {
        super.onUpdateEditorToolType(toolType)
        toolTypeAt = SystemClock.uptimeMillis()
        inputDeviceMgr.evaluateOnUpdateEditorToolType(toolType, this)
        when (toolType) {
            // 手指点了输入框，是想要键盘
            MotionEvent.TOOL_TYPE_FINGER -> if (penBarOn) openKeyboard()
            // 用笔点的：键盘没开就只出工具条，别挡着写字的地方
            MotionEvent.TOOL_TYPE_STYLUS -> if (!penBarOn && !isInputViewShown && HandwritingPrefs.penBar &&
                HandwritingPrefs.stylusSupported &&
                stylusWriting?.accepts(capabilityFlags.has(CapabilityFlag.Password)) == true
            ) {
                penBarOn = true
                inputView?.visibility = View.GONE
                ensurePenBar().showNear(-1f)
                evaluateNavbar()
            }
        }
    }

    private var firstBindInput = true

    /** 上次进程结束前在用的键盘，要在引擎启动后报来它自己的默认键盘之前读 */
    private val inputMethodBefore = AppPrefs.getInstance().internal.lastInputMethod.getValue()

    private var currentIm = ""

    /**
     * 引擎自带的拼音和码表看到 Sensitive 就不记词。英文键盘本来就不在引擎里记，看到它反而会关掉补全，所以不给。
     * Rime 不看这个标志，见 [org.fcitx.fcitx5.android.ifboard.PrivateMode]。
     */
    private fun CapabilityFlags.forPrivacy(): CapabilityFlags {
        val on = org.fcitx.fcitx5.android.ifboard.DictLearnManager.learningBlocked && !currentIm.startsWith("keyboard-")
        return CapabilityFlags(if (on) flags + CapabilityFlag.Sensitive else flags - CapabilityFlag.Sensitive)
    }

    /** 隐私模式或词库学习锁定开关了，或者换了输入法 */
    fun applyPrivacy() {
        if (currentInputEditorInfo?.isTypeNull() != false) return
        val flags = capabilityFlags.forPrivacy()
        if (flags == capabilityFlags) return
        capabilityFlags = flags
        postFcitxJob { setCapFlags(flags) }
    }

    /** 通知 Rime Lua 立即处理恢复/取消队列并刷新当前候选 */
    fun notifyRimeLearnSync() {
        postFcitxJob {
            sendKey(org.fcitx.fcitx5.android.ifboard.DictLearnManager.SYNC_KEY_SYM, KeyStates.Virtual)
        }
    }

    private fun rememberInputMethod(im: String) {
        // 还没恢复之前报来的是引擎的默认键盘；密码框里会临时换成英文。都不是用户选的
        if (firstBindInput) return
        if (CapabilityFlags.fromEditorInfo(currentInputEditorInfo).has(CapabilityFlag.Password)) return
        val saved = AppPrefs.getInstance().internal.lastInputMethod
        if (saved.getValue() != im) saved.setValue(im)
    }

    override fun onBindInput() {
        val uid = currentInputBinding.uid
        val pkgName = pkgNameCache.forUid(uid)
        Timber.d("onBindInput: uid=$uid pkg=$pkgName")
        postFcitxJob {
            // ensure InputContext has been created before focusing it
            activate(uid, pkgName)
            engineBound = true
        }
        if (firstBindInput) {
            firstBindInput = false
            // only use input method from subtype for the first `onBindInput`, because
            // 1. fcitx has `ShareInputState` option, thus reading input method from subtype
            //    everytime would ruin `ShareInputState=Program`
            // 2. im from subtype should be read once, when user changes input method from other
            //    app to a subtype of ours via system input method picker (on 34+)
            val chosen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                inputMethodManager.currentInputMethodSubtype?.let(SubtypeManager::inputMethodOf)
            } else null
            // 刚升级过，系统把登记的清掉了；安卓 13 及更早本来就没有登记
            val im = chosen ?: inputMethodBefore.ifEmpty { null } ?: return
            postFcitxJob {
                if (enabledIme().any { it.uniqueName == im }) activateIme(im)
            }
        }
    }

    /** 引擎接上过应用。之后再收到「就绪」，说明引擎中途重启过 */
    @Volatile
    private var engineBound = false

    /**
     * 引擎重启（下载语法模型、删词库、同步失败后重来……）会忘掉正在打字的应用，
     * 而系统只在换应用时才来 [onBindInput]：不自己接回去，留在原来的应用里按键全没反应。
     */
    private fun onEngineReady() {
        if (!engineBound) return
        val uid = currentInputBinding?.uid ?: return
        val pkgName = pkgNameCache.forUid(uid)
        val flags = capabilityFlags
        val typing = currentInputEditorInfo?.isTypeNull() == false
        val im = AppPrefs.getInstance().internal.lastInputMethod.getValue()
        // 没打完的字母引擎已经不记得了，留成普通文字，别让后面打的字把它盖掉
        resetComposingState()
        currentInputConnection?.finishComposingText()
        postFcitxJob {
            activate(uid, pkgName)
            // 重启后引擎回到它自己的默认键盘
            if (!flags.has(CapabilityFlag.Password) && enabledIme().any { it.uniqueName == im }) activateIme(im)
            setCapFlags(flags)
            if (typing) focus(true)
        }
    }

    /**
     * When input method changes internally (eg. via language switch key or keyboard shortcut),
     * we want to notify system that subtype has changed (see [^1]), then ignore the incoming
     * [onCurrentInputMethodSubtypeChanged] callback.
     * Input method should only be changed when user changes subtype in system input method picker
     * manually.
     */
    private var skipNextSubtypeChange: String? = null

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val im = SubtypeManager.inputMethodOf(newSubtype) ?: return
            Timber.d("onCurrentInputMethodSubtypeChanged: im=$im")
            // don't change input method if this "subtype change" was our notify to system
            // see [^1]
            if (skipNextSubtypeChange == im) {
                skipNextSubtypeChange = null
                return
            }
            postFcitxJob {
                activateIme(im)
            }
        }
    }

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        // 换了输入框：不再跟踪上一个框里的网址后缀
        org.fcitx.fcitx5.android.ifboard.DictLearnManager.flushPending(this)
        resetDomainTracking()
        cursorMover.reset()
        swallowedInlineKeyCodes.clear()
        if (!restarting) autoPair.reset()
        // 在键盘显示之前就去要字色，尽量不让人看到换色
        if (!attribute.isTypeNull()) {
            HostAppearance.onStart(attribute, currentInputConnection)
        }
        // update selection as soon as possible
        // sometimes when restarting input, onUpdateSelection happens before onStartInput, and
        // initialSel{Start,End} is outdated. but it's the client app's responsibility to send
        // right cursor position, try to workaround this would simply introduce more bugs.
        selection.resetTo(attribute.initialSelStart, attribute.initialSelEnd)
        resetComposingState()
        org.fcitx.fcitx5.android.ifboard.PrivateMode.onField(attribute)
        if (!restarting) org.fcitx.fcitx5.android.ifboard.ContextSuggest.onField(attribute)
        val flags = CapabilityFlags.fromEditorInfo(attribute).forPrivacy()
        capabilityFlags = flags
        // EditorInfo may change between onStartInput and onStartInputView
        inputDeviceMgr.notifyOnStartInput(attribute)
        Timber.d("onStartInput: initialSel=${selection.current}, restarting=$restarting")
        val isNullType = attribute.isTypeNull()
        // wait until InputContext created/activated
        postFcitxJob {
            if (restarting) {
                // when input restarts in the same editor, focus out to clear previous state
                focus(false)
                // try focus out before changing CapabilityFlags,
                // to avoid confusing state of different text fields
            }
            // EditorInfo can be different in onStartInput and onStartInputView,
            // especially in browsers
            setCapFlags(flags)
            // for hardware keyboard, focus to allow switching input methods before onStartInputView
            if (!isNullType) {
                focus(true)
            }
        }
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        Timber.d("onStartInputView: restarting=$restarting")
        org.fcitx.fcitx5.android.utils.UiLanguage.legacyApply(resources)
        ensureSmsObserverRegistered()
        org.fcitx.fcitx5.android.ifboard.IfboardSync.maybeAutoSync(applicationContext)
        // 剪贴板同步：弹出键盘时连上电脑并取回电脑最新复制的内容（未开启时不做任何事）
        org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.onKeyboardShown()
        // 离线语音：后台预加载模型，按麦克风即可立即开始听（未下载模型时不做任何事）
        org.fcitx.fcitx5.android.ifboard.voice.OfflineAsr.preload(applicationContext)
        org.fcitx.fcitx5.android.ifboard.predict.NextWords.prepare(applicationContext)
        postFcitxJob {
            focus(true)
        }
        if (inputDeviceMgr.evaluateOnStartInputView(info, this, restarting)) {
            // 密码不能手写，跳到密码框就给键盘
            if (penBarOn && capabilityFlags.has(CapabilityFlag.Password)) leavePenBar()
            if (!penBarOn) startKeyboard(info, restarting)
        } else {
            if (currentInputConnection?.monitorCursorAnchor() != true) {
                if (!decorLocationUpdated) {
                    updateDecorLocation()
                }
                // anchor CandidatesView to bottom-left corner in case InputConnection does not
                // support monitoring CursorAnchorInfo
                candidatesView?.updateCursorAnchor(contentSize)
            }
            showStatusIcon(StatusIconMapping.fromEntry(fcitx.runImmediately { inputMethodEntryCached }))
        }
    }

    private fun startKeyboard(info: EditorInfo, restarting: Boolean) {
        // because onStartInputView will always be called after onStartInput,
        // editorInfo and capFlags should be up-to-date
        inputView?.startInput(info, capabilityFlags, restarting)
        inputView?.refreshCorners()
        inputView?.let { v -> v.post { v.refreshBottomInset() } }
        inputViewStarted = true
        val navBar = ViewCompat.getRootWindowInsets(decorView)
            ?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        HostAppearance.onShown(decorView, navBar, resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) { inputView }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        // onUpdateSelection can left behind when user types quickly enough, eg. long press backspace
        cursorUpdateIndex += 1
        HostAppearance.lookSoon()
        Timber.d("onUpdateSelection: old=[$oldSelStart,$oldSelEnd] new=[$newSelStart,$newSelEnd] cand=[$candidatesStart,$candidatesEnd]")
        handleCursorUpdate(
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd,
            cursorUpdateIndex
        )
        inputView?.updateSelection(newSelStart, newSelEnd)
        cursorMover.onSelection(newSelStart, newSelEnd)
    }

    private val contentSize = floatArrayOf(0f, 0f)
    private val decorLocation = floatArrayOf(0f, 0f)
    private val decorLocationInt = intArrayOf(0, 0)
    private var decorLocationUpdated = false

    private fun updateDecorLocation() {
        contentSize[0] = contentView.width.toFloat()
        contentSize[1] = contentView.height.toFloat()
        decorView.getLocationOnScreen(decorLocationInt)
        decorLocation[0] = decorLocationInt[0].toFloat()
        decorLocation[1] = decorLocationInt[1].toFloat()
        // contentSize and decorLocation can be completely wrong,
        // when measuring right after the very first onStartInputView() of an IMS' lifecycle
        if (contentSize[0] > 0 && contentSize[1] > 0) {
            decorLocationUpdated = true
        }
    }

    private val anchorPosition = floatArrayOf(0f, 0f, 0f, 0f)

    override fun onUpdateCursorAnchorInfo(info: CursorAnchorInfo) {
        if (HostAppearance.onCursorAnchorInfo(this, info, currentInputConnection, inputDeviceMgr.isVirtualKeyboard)) inputView?.invalidate()
        cursorMover.onAnchor(info)
        if (inputDeviceMgr.isVirtualKeyboard) return
        val bounds = info.getCharacterBounds(0)
        if (bounds != null) {
            // anchor to start of composing span instead of insertion mark if available
            val horizontal =
                if (candidatesView?.layoutDirection == View.LAYOUT_DIRECTION_RTL) bounds.right else bounds.left
            anchorPosition[0] = horizontal
            anchorPosition[1] = bounds.bottom
            anchorPosition[2] = horizontal
            anchorPosition[3] = bounds.top
        } else {
            anchorPosition[0] = info.insertionMarkerHorizontal
            anchorPosition[1] = info.insertionMarkerBottom
            anchorPosition[2] = info.insertionMarkerHorizontal
            anchorPosition[3] = info.insertionMarkerTop
        }
        // avoid calling `decorView.getLocationOnScreen` repeatedly
        if (!decorLocationUpdated) {
            updateDecorLocation()
        }
        if (anchorPosition.any(Float::isNaN)) {
            // anchor candidates view to bottom-left corner in case CursorAnchorInfo is invalid
            candidatesView?.updateCursorAnchor(contentSize)
            return
        }
        // params of `Matrix.mapPoints` must be [x0, y0, x1, y1]
        info.matrix.mapPoints(anchorPosition)
        val (xOffset, yOffset) = decorLocation
        anchorPosition[0] -= xOffset
        anchorPosition[1] -= yOffset
        anchorPosition[2] -= xOffset
        anchorPosition[3] -= yOffset
        candidatesView?.updateCursorAnchor(anchorPosition, contentSize)
    }

    private fun handleCursorUpdate(
        newSelStart: Int,
        newSelEnd: Int,
        newComposingStart: Int,
        newComposingEnd: Int,
        updateIndex: Int
    ) {
        // Ifboard: 翻译栏工作时编辑框里的 composing 是译文，不属于 fcitx，不能据此 reset 正在输入的拼音
        textInterceptor?.let {
            selection.resetTo(newSelStart, newSelEnd)
            it.onEditorSelectionChanged(newSelStart, newSelEnd, newComposingStart, newComposingEnd)
            return
        }
        if (newSelStart < 0 || newSelEnd < 0) return
        val selStart = minOf(newSelStart, newSelEnd)
        val selEnd = maxOf(newSelStart, newSelEnd)
        val inlineActive = hasInlineComposing()
        val matched = selection.consume(selStart, selEnd)
        if (!matched) {
            // cursor update can't match any prediction: it's treated as a user input
            selection.resetTo(selStart, selEnd)
        }
        if (inlineActive) {
            val decision = inlineCursor.evaluateHostSelection(
                composingStart = composing.start,
                composingEnd = composing.end,
                composingLen = composingText.length,
                rawSelStart = selStart,
                rawSelEnd = selEnd,
                rawCandStart = newComposingStart,
                rawCandEnd = newComposingEnd,
                predictionMatched = matched
            )
            if (decision.calibratedStart != null && decision.calibratedEnd != null) {
                composing.update(decision.calibratedStart, decision.calibratedEnd)
            }
            when (val action = decision.action) {
                InlinePreeditCursor.SelectionAction.Ignore -> return
                InlinePreeditCursor.SelectionAction.RestoreComposingOnly -> {
                    currentInputConnection?.let { ic ->
                        if (checkHostComposingMatch(ic, selStart) == HostComposingMatch.Match) {
                            ic.setComposingRegion(composing.start, composing.end)
                        }
                    }
                    return
                }
                is InlinePreeditCursor.SelectionAction.Park -> {
                    if (ignoreSystemCursor) return
                    if (inputView?.editPreeditT9(action.offset, composingText.toString()) == true) return
                    inlineCursor.onCursorMoved(action.offset)
                    return
                }
                is InlinePreeditCursor.SelectionAction.RestoreComposingAndPark -> {
                    currentInputConnection?.let { ic ->
                        when (checkHostComposingMatch(ic, selStart)) {
                            HostComposingMatch.Match -> ic.setComposingRegion(composing.start, composing.end)
                            HostComposingMatch.Mismatch -> {
                                // 宿主已经改写/清空了输入框内容，不能强行恢复 composing，安全结束组字
                                resetComposingState()
                                postFcitxJob { reset() }
                                return
                            }
                            HostComposingMatch.Unknown -> {}
                        }
                    }
                    if (ignoreSystemCursor) return
                    if (inputView?.editPreeditT9(action.offset, composingText.toString()) == true) return
                    inlineCursor.onCursorMoved(action.offset)
                    return
                }
                InlinePreeditCursor.SelectionAction.FinishComposing -> {
                    Timber.d("handleCursorUpdate: inline cursor outside composing")
                    resetComposingState()
                    currentInputConnection?.finishComposingText()
                    postFcitxJob { reset() }
                    return
                }
            }
        }
        if (matched) {
            // try restore composing range in case it was dropped by InputFilter
            // but only when prediction matches, since InputFilter can also change editor content
            // ref:
            // https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/widget/Editor.java#2083
            // https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/widget/TextView.java#7351
            if (newComposingStart == -1 && newComposingEnd == -1 && composing.isNotEmpty()) {
                currentInputConnection?.setComposingRegion(composing.start, composing.end)
            }
            return // do nothing if prediction matches
        }
        // skip selection range update, we only care about selection cursor (zero width) here
        if (selStart != selEnd) return
        // do reset if composing is empty && input panel is not empty
        if (composing.isEmpty()) {
            if (hasPanelPreedit()) clearPanelPreeditDeferred()
            postFcitxJob {
                if (!isEmpty()) {
                    Timber.d("handleCursorUpdate: reset")
                    clearDeferredCursorOnFcitxThread()
                    reset()
                }
            }
            return
        }
        // check if cursor inside composing text
        if (composing.contains(selStart)) {
            if (ignoreSystemCursor) return
            // fcitx cursor position is relative to client preedit (composing text)
            val position = selStart - composing.start
            // move fcitx cursor when cursor position changed
            if (position != composingText.cursor) {
                // cursor in InvokeActionEvent counts by "UTF-8 characters"
                val codePointPosition = composingText.codePointCountUntil(position)
                postFcitxJob {
                    if (updateIndex != cursorUpdateIndex) return@postFcitxJob
                    Timber.d("handleCursorUpdate: move fcitx cursor to $codePointPosition")
                    moveCursor(codePointPosition)
                }
            }
        } else {
            Timber.d("handleCursorUpdate: focus out/in")
            resetComposingState()
            // cursor outside composing range, finish composing as-is
            currentInputConnection?.finishComposingText()
            // `fcitx.reset()` here would commit preedit after new cursor position
            // since we have `ClientUnfocusCommit`, focus out and in would do the trick
            postFcitxJob {
                focusOutIn()
            }
        }
    }

    // because setComposingText(text, cursor) can only put cursor at end of composing,
    // sometimes onUpdateSelection would receive event with wrong cursor position.
    // those events need to be filtered.
    // because of https://android.googlesource.com/platform/frameworks/base.git/+/refs/tags/android-11.0.0_r45/core/java/android/view/inputmethod/BaseInputConnection.java#851
    // it's not possible to set cursor inside composing text
    private fun updateComposingText(text: FormattedText) {
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        // 英文边打边显示（组字）时：凑成网址后缀就撤回句点后的自动空格，不再是后缀就补回
        val rewrote = !text.isEmpty() && adjustDomainSpaceForComposing(ic, text.toString())
        val lastSelection = selection.latest
        if (!rewrote && composingText.spanEquals(text)) {
            // composing text content is up-to-date
            // update cursor only when it's not empty AND cursor position is valid
            if (text.length > 0 && text.cursor >= 0) {
                val p = text.cursor + composing.start
                if (lastSelection.isEmpty() && p != lastSelection.start) {
                    Timber.d("updateComposingText: set Android selection ($p, $p)")
                    selection.predict(p)
                    ic.setSelection(p, p)
                }
            }
        } else {
            // composing text content changed
            Timber.d("updateComposingText: '$text' lastSelection=$lastSelection")
            if (text.isEmpty()) {
                if (composing.isEmpty()) {
                    // do not reset saved selection range when incoming composing
                    // and saved composing range are both empty:
                    // composing.start is invalid when it's empty.
                    selection.predict(lastSelection.start)
                } else {
                    // clear composing text, put cursor at start of original composing
                    selection.predict(composing.start)
                    composing.clear()
                }
                if (inlinePreedit() || preeditCursorOwner == PreeditCursorOwner.HostComposing) {
                    if (preeditCursorOwner == PreeditCursorOwner.HostComposing) {
                        preeditCursorOwner = PreeditCursorOwner.None
                    }
                    inlineCursor.reset()
                }
                ic.setComposingText("", 1)
            } else {
                val start = if (composing.isEmpty()) lastSelection.start.coerceAtLeast(0) else composing.start
                composing.update(start, start + text.length)
                // skip cursor reposition when:
                // - preedit cursor is at the end
                // - cursor position is invalid
                if (text.cursor == text.length || text.cursor < 0) {
                    selection.predict(composing.end)
                    ic.setComposingText(text.toSpannedString(highlightColor, plainWhole = true), 1)
                } else {
                    val p = text.cursor + composing.start
                    selection.predict(composing.end)
                    selection.predict(p)
                    ic.setComposingText(text.toSpannedString(highlightColor, plainWhole = true), 1)
                    ic.setSelection(p, p)
                }
            }
            Timber.d("updateComposingText: composing=$composing")
        }
        composingText = text
        ic.endBatchEdit()
    }

    /**
     * Finish composing text and leave cursor position as-is.
     * Also updates internal composing state of [FcitxInputMethodService].
     */
    fun finishComposing() {
        val ic = currentInputConnection ?: return
        if (composing.isEmpty()) return
        resetHostComposingState()
        ic.finishComposingText()
    }

    @SuppressLint("RestrictedApi")
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        // ignore inline suggestion when disabled by user || using physical keyboard with floating candidates view
        if (!inlineSuggestions || !inputDeviceMgr.isVirtualKeyboard) return null
        val theme = ThemeManager.activeTheme
        // 样式在这时就定死了，而键盘可能随后才读到页面颜色、换了深浅。底色和文字同时给，怎么换都看得清
        val chipColor = ColorUtils.compositeColors(theme.keyBackgroundColor, ColorUtils.setAlphaComponent(theme.barColor, 255))
        val chipBg = Icon.createWithResource(this, R.drawable.bkg_inline_suggestion).setTint(chipColor)
        val style = InlineSuggestionUi.newStyleBuilder()
            .setSingleIconChipStyle(
                ViewStyle.Builder()
                    .setBackgroundColor(Color.TRANSPARENT)
                    .setPadding(0, 0, 0, 0)
                    .build()
            )
            .setChipStyle(
                ViewStyle.Builder()
                    .setBackground(chipBg)
                    .setPadding(dp(10), 0, dp(10), 0)
                    .build()
            )
            .setTitleStyle(
                TextViewStyle.Builder()
                    .setLayoutMargin(dp(4), 0, dp(4), 0)
                    .setTextColor(theme.keyTextColor)
                    .setTextSize(14f)
                    .build()
            )
            .setSubtitleStyle(
                TextViewStyle.Builder()
                    .setTextColor(theme.altTextOnKey)
                    .setTextSize(12f)
                    .build()
            )
            .setStartIconStyle(
                ImageViewStyle.Builder()
                    .setTintList(ColorStateList.valueOf(theme.altTextOnKey))
                    .build()
            )
            .setEndIconStyle(
                ImageViewStyle.Builder()
                    .setTintList(ColorStateList.valueOf(theme.altTextOnKey))
                    .build()
            )
            .build()
        val styleBundle = UiVersions.newStylesBuilder()
            .addStyle(style)
            .build()
        val spec = InlinePresentationSpec
            .Builder(Size(0, 0), Size(Int.MAX_VALUE, Int.MAX_VALUE))
            .setStyle(styleBundle)
            .build()
        return InlineSuggestionsRequest.Builder(listOf(spec))
            .setMaxSuggestionCount(InlineSuggestionsRequest.SUGGESTION_COUNT_UNLIMITED)
            .build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (!inlineSuggestions || !inputDeviceMgr.isVirtualKeyboard) return false
        return inputView?.handleInlineSuggestions(response) == true
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        Timber.d("onFinishInputView: finishingInput=$finishingInput")
        decorLocationUpdated = false
        inputViewStarted = false
        inputView?.onLeaveField()
        HostAppearance.onFinish()
        inputDeviceMgr.onFinishInputView()
        currentInputConnection?.apply {
            finishComposingText()
            monitorCursorAnchor(false)
        }
        resetComposingState()
        swallowedInlineKeyCodes.clear()
        // 收起键盘时必须停止语音识别，否则识别器会自动续听并一直占用麦克风
        inputView?.stopInlineVoice()
        inputView?.closeClipboardSearch()
        inputView?.showInkCandidates(emptyList())
        penBar?.show(emptyList())
        org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.onKeyboardHidden()
        org.fcitx.fcitx5.android.ifboard.voice.OfflineAsr.onKeyboardHidden()
        inputView?.endPredict()
        org.fcitx.fcitx5.android.ifboard.DictLearnManager.flushPending(this)
        org.fcitx.fcitx5.android.ifboard.predict.NextWords.flush(applicationContext)
        postFcitxJob {
            focusOutIn()
        }
        hideStatusIcon()
        showingDialog?.dismiss()
    }

    override fun onFinishInput() {
        Timber.d("onFinishInput")
        postFcitxJob {
            focus(false)
        }
        capabilityFlags = CapabilityFlags.DefaultFlags
        org.fcitx.fcitx5.android.ifboard.PrivateMode.onLeave()
    }

    override fun onUnbindInput() {
        cachedKeyEvents.evictAll()
        cachedKeyEventIndex = 0
        cursorUpdateIndex = 0
        swallowedInlineKeyCodes.clear()
        // currentInputBinding can be null on some devices under some special Multi-screen mode
        val uid = currentInputBinding?.uid ?: return
        Timber.d("onUnbindInput: uid=$uid")
        postFcitxJob {
            deactivate(uid)
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenStateReceiver) }
        MiuiBottomBar.unlisten(this)
        inputView?.stopInlineVoice()
        inputView?.closeClipboardSearch()
        screenshotDebounceJob?.cancel()
        mediaScreenshotObserver?.let { runCatching { contentResolver.unregisterContentObserver(it) } }
        smsOtpObserver?.let { runCatching { contentResolver.unregisterContentObserver(it) } }
        recreateInputViewPrefs.forEach {
            it.unregisterOnChangeListener(recreateInputViewListener)
        }
        prefs.keyboard.candidateLearnedMark.unregisterOnChangeListener(learnedMarkListener)
        liveLayoutPrefs.forEach { it.unregisterOnChangeListener(liveLayoutListener) }
        prefs.candidates.unregisterOnChangeListener(recreateCandidatesViewListener)
        ThemeManager.removeOnChangedListener(onThemeChangeListener)
        super.onDestroy()
        // Fcitx might be used in super.onDestroy()
        FcitxDaemon.disconnect(javaClass.name)
    }

    private var showingDialog: Dialog? = null

    fun showDialog(dialog: Dialog) {
        showingDialog?.dismiss()
        dialog.window?.also {
            it.attributes.apply {
                token = decorView.windowToken
                type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            }
            it.addFlags(
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_DIM_BEHIND
            )
            it.setDimAmount(styledFloat(android.R.attr.backgroundDimAmount))
        }
        dialog.setOnDismissListener {
            showingDialog = null
        }
        dialog.show()
        showingDialog = dialog
    }

    @Suppress("ConstPropertyName")
    companion object {
        /** 判断是否在输入邮箱 / 账号时往前看的字符数 */
        private const val AccountScanChars = 200

        /** 判断引号有没有关上时往前看的字符数 */
        private const val PAIR_LOOK_BACK = 80
        private val AccountFieldHint = Regex(
            "邮箱|郵箱|电邮|账号|帐号|賬號|用户名|用戶名|登录名|密码|密碼|手机号|手機號|网址|網址|链接|域名|" +
                "e-?mail|mail|user ?name|user ?id|account|login|sign ?in|password|passcode|\\bpin\\b|url|website|domain|phone",
            RegexOption.IGNORE_CASE
        )
        private const val AutoSpaceGluePunct = ".,;:!?)]}'\""

        /** 网址后缀：都不是英文单词，句首大写的「Com」也认 */
        private val DomainTlds = setOf(
            "com", "org", "edu", "gov", "mil", "io", "cn", "hk", "tw", "jp", "kr", "uk", "de", "fr", "nl", "ru",
            "hu", "pl", "se", "ch", "au", "ca", "eu", "xyz", "icu", "biz", "cz", "sk", "ro", "gr", "pt", "br",
            "mx", "nz", "sg", "vn", "ua", "tr", "dk", "fi", "ie", "il", "za", "ae"
        )

        /** 也是英文单词的后缀：只认全小写 */
        private val DomainTldsLowerOnly = setOf("net", "info", "tv", "cc")
        private const val DeleteAllChunk = 100_000
        const val DeleteSurroundingFlag = "org.fcitx.fcitx5.android.DELETE_SURROUNDING"
    }
}
