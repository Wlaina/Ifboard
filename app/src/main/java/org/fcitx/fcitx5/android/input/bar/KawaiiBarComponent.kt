/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.bar

import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.util.Size
import android.view.Gravity
import android.view.KeyEvent
import android.text.InputType
import android.view.View
import android.widget.Toast
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputMethodSubtype
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ViewAnimator
import android.widget.inline.InlineContentView
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxEvent.CandidateListEvent
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ifboard.Features
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.bar.ExpandButtonStateMachine.State.ClickToAttachWindow
import org.fcitx.fcitx5.android.input.bar.ExpandButtonStateMachine.State.ClickToDetachWindow
import org.fcitx.fcitx5.android.input.bar.ExpandButtonStateMachine.State.Hidden
import org.fcitx.fcitx5.android.input.bar.KawaiiBarStateMachine.BooleanKey.CandidateEmpty
import org.fcitx.fcitx5.android.input.bar.KawaiiBarStateMachine.BooleanKey.PreeditEmpty
import org.fcitx.fcitx5.android.input.bar.KawaiiBarStateMachine.TransitionEvent.CandidatesUpdated
import org.fcitx.fcitx5.android.input.bar.KawaiiBarStateMachine.TransitionEvent.ExtendedWindowAttached
import org.fcitx.fcitx5.android.input.bar.KawaiiBarStateMachine.TransitionEvent.PreeditUpdated
import org.fcitx.fcitx5.android.input.bar.KawaiiBarStateMachine.TransitionEvent.WindowDetached
import android.content.Intent
import android.net.Uri
import org.fcitx.fcitx5.android.input.picker.PickerWindow
import org.fcitx.fcitx5.android.input.inline.VoiceBar
import org.fcitx.fcitx5.android.input.bar.ui.CandidateUi
import org.fcitx.fcitx5.android.input.bar.ui.IdleUi
import org.fcitx.fcitx5.android.input.bar.ui.TitleUi
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.candidates.expanded.ExpandedCandidateStyle
import org.fcitx.fcitx5.android.input.candidates.horizontal.CandidatePullAction
import org.fcitx.fcitx5.android.input.candidates.expanded.window.FlexboxExpandedCandidateWindow
import org.fcitx.fcitx5.android.input.candidates.expanded.window.GridExpandedCandidateWindow
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fcitx.fcitx5.android.input.clipboard.ClipboardWindow
import org.fcitx.fcitx5.android.input.dependency.UniqueViewComponent
import org.fcitx.fcitx5.android.input.dependency.context
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputView
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.editing.TextEditingWindow
import org.fcitx.fcitx5.android.input.status.QuickActionComponent
import org.fcitx.fcitx5.android.input.status.QuickActionLayout
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyDef
import org.fcitx.fcitx5.android.input.keyboard.KeyboardLayoutMetrics
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.popup.PopupAction
import org.fcitx.fcitx5.android.input.popup.PopupComponent
import org.fcitx.fcitx5.android.input.status.StatusAreaWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.must
import splitties.bitflags.hasFlag
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.horizontalPadding
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

class KawaiiBarComponent : UniqueViewComponent<KawaiiBarComponent, FrameLayout>(),
    InputBroadcastReceiver {

    private val context by manager.context()
    private val theme by manager.theme()
    private val service by manager.inputMethodService()
    private val windowManager: InputWindowManager by manager.must()
    private val horizontalCandidate: HorizontalCandidateComponent by manager.must()
    private val commonKeyActionListener: CommonKeyActionListener by manager.must()
    private val popup: PopupComponent by manager.must()

    private val prefs = AppPrefs.getInstance()

    private val clipboardSuggestion = prefs.clipboard.clipboardSuggestion
    private val clipboardItemTimeout = prefs.clipboard.clipboardItemTimeout
    private val clipboardMaskSensitive by prefs.clipboard.clipboardMaskSensitive
    private val clipboardPasteOnce by prefs.clipboard.clipboardPasteOnce
    private val expandedCandidateStyle by prefs.keyboard.expandedCandidateStyle
    private val expandToolbarByDefault by prefs.keyboard.expandToolbarByDefault
    private val passwordRowPref by prefs.keyboard.passwordRow
    private val toolbarEndButton by prefs.keyboard.toolbarEndButton
    private val preferredVoiceInput by prefs.keyboard.preferredVoiceInput

    private var clipboardTimeoutJob: Job? = null

    private var isClipboardFresh: Boolean = false
    private var quickPasteImage: org.fcitx.fcitx5.android.input.clipboard.ClipboardImage? = null
    private var quickPasteOtp: org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.OtpEntry? = null
    private var lastShownScreenshotUri: String? = null
    private var lastShownClipboardImgUri: String? = null
    private var isInlineSuggestionPresent: Boolean = false

    /** 设置里选了「把自动填充缩成一个图标」：先只显示图标，点了才展开 */
    private val inlineCompact by prefs.keyboard.inlineSuggestionsCompact

    /** 在当前这个输入框里点开（true）或划走（false）过；null 表示还没动过，按设置来 */
    private var inlineChoice: Boolean? = null
    private var inlineField: String? = null

    private val autofillFace get() = AutofillFace.of(isInlineSuggestionPresent, inlineCompact, inlineChoice)

    /** 建议画在菜单栏里，还是画在键盘左上角的凸块里 */
    private val suggestionsUi get() = bump?.accounts?.takeIf { bumpMode && !isKeyboardLayoutNumber } ?: idleUi.inlineSuggestionsBar

    /**
     * 有的应用每打一个字就重启一次输入，密码管理器也跟着先撤掉再送一遍。
     * 图标马上跟着消失又冒出来，旁边的按钮就会在手指底下换来换去，所以等一等再收
     */
    private val dropLater = Runnable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) dropSuggestions()
        evalIdleUiState()
    }
    private var dropPending = false

    /** 送来的建议要在后台画好才放上去；这期间换了输入框、又送来新的，旧的就作废 */
    private var inlineTicket = 0

    @RequiresApi(Build.VERSION_CODES.R)
    private fun dropSuggestions() {
        keepSuggestions()
        isInlineSuggestionPresent = false
        suggestionsUi.clear()
    }

    /** 内容先留着，过一会儿还没有新的送来再收 */
    private fun dropSuggestionsLater(ms: Long) {
        keepSuggestions()
        if (!isInlineSuggestionPresent) return
        dropPending = true
        view.postDelayed(dropLater, ms)
    }

    private fun keepSuggestions() {
        dropPending = false
        view.removeCallbacks(dropLater)
    }

    /** 图标一闪，旁边的按钮就换了位置，要多等一会儿；长条和凸块收得快一点 */
    private val stayMs get() = if (suggestionsUi !== bump?.accounts && autofillFace == AutofillFace.Icon) ICON_STAY_MS else STRIP_STAY_MS

    /** 键盘收起，或者去了别的输入框：划走、点开过的都不算了，下次重新来 */
    fun onLeaveField() {
        inlineField = null
        inlineTicket++
        if (dropPending) view.removeCallbacks(dropLater).also { dropLater.run() }
    }

    // ---------------------------------------------------------------- 输入密码时的那排数字

    private var isPasswordField = false

    /** 这个输入框里数字放在哪；不是密码框时是 [PasswordRow.Off] */
    var passwordRow = PasswordRow.Off
        private set

    /** 数字单独占一排，键盘要高出这一排 */
    val wantsOwnRow get() = passwordRow == PasswordRow.OwnRow

    private val bumpMode get() = passwordRow == PasswordRow.Bump

    /** 第一次用到才有 */
    private val bump get() = inputView.bump

    /** 换了输入框、横竖屏或悬浮时重新定一次。@return 变了没有 */
    fun settlePasswordRow(): Boolean {
        fun low() = context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
            !inputView.isFloating && !org.fcitx.fcitx5.android.input.keyboard.DeviceType.isTablet
        val row = if (isPasswordField) passwordRowPref.fitting(low()) else PasswordRow.Off
        if (row == passwordRow) return false
        passwordRow = row
        numbersChoice = NumbersChoice.Auto
        if (row == PasswordRow.Bump) connectBump(inputView.requireBump())
        evalIdleUiState()
        return true
    }

    private var bumpConnected = false

    private fun connectBump(b: org.fcitx.fcitx5.android.input.bar.ui.BumpUi) {
        if (bumpConnected) return
        bumpConnected = true
        b.menuButton.setOnClickListener {
            // 长按打开磁贴后它已经变成叉，还没沉到底就又点了：是要关掉磁贴
            if (!b.risen) windowManager.attachWindow(KeyboardWindow)
            else {
                b.folded = !b.folded
                // 手滑把账号划走了：收回再展开就能找回来
                if (!b.folded && inlineChoice == false) {
                    inlineChoice = null
                    evalIdleUiState()
                }
                describeBump(b)
            }
        }
        b.menuButton.setOnLongClickListener {
            windowManager.attachWindow(StatusAreaWindow())
            true
        }
        b.clipboardButton.setOnClickListener { if (b.risen) windowManager.attachWindow(ClipboardWindow()) }
        b.accounts.onSwipedAway = { setInlineShown(false) }
        b.onRise = { rise, drop ->
            val flying = rise > 0f && rise < 1f
            view.clipChildren = !flying
            animator.clipChildren = !flying
            idleUi.blendNumbers(rise, drop)
        }
        idleUi.onMenuIcon = b.menuButton::setIcon
        describeBump(b)
    }

    private fun describeBump(b: org.fcitx.fcitx5.android.input.bar.ui.BumpUi) {
        b.menuButton.contentDescription = if (b.folded) "展开，长按打开菜单" else "收起，长按打开菜单"
    }

    /** 凸块只跟着字母键盘：打开磁贴、剪贴板这些面板时沉下去，回来再升起来 */
    private fun syncBump(look: BarLook = currentLook()) {
        val b = bump ?: return
        b.hasAccounts = look.bumpAccounts
        val up = bumpMode && !isKeyboardLayoutNumber && windowManager.attachedWindow === inputView.keyboardWindow &&
            barStateMachine.currentState == KawaiiBarStateMachine.State.Idle && !inputView.resizing
        b.setRisen(up, animate = inputView.isShown)
    }

    /** 开始、结束拖动调大小 */
    fun onResizingChanged() = syncBump()

    /** 图标要问系统要，放后台；第一次还没拿到时先显示小钥匙 */
    private fun loadAutofillApp() {
        service.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val app = AutofillApp.load(context)
            if (app === shownAutofillApp) return@launch
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                shownAutofillApp = app
                idleUi.setAutofillApp(app)
            }
        }
    }

    @Volatile
    private var shownAutofillApp: AutofillApp? = null

    private fun setInlineShown(shown: Boolean) {
        inlineChoice = shown
        evalIdleUiState()
    }

    private var isKeyboardLayoutNumber: Boolean = false
    private var isToolbarManuallyToggled: Boolean = false

    private var numbersChoice = NumbersChoice.Auto

    @Keep
    private val onClipboardUpdateListener =
        ClipboardManager.OnClipboardUpdateListener {
            if (!clipboardSuggestion.getValue()) return@OnClipboardUpdateListener
            service.lifecycleScope.launch {
                if (it.text.isEmpty()) { // 提示着的那条被删掉了
                    if (quickPasteImage != null) return@launch
                    quickPasteOtp = null
                    isClipboardFresh = false
                } else {
                    quickPasteImage = null
                    val trimmed = it.text.trim()
                    if (org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.wasRecentlyConsumed(context, trimmed)) {
                        return@launch
                    }
                    val otpNow = org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.activePendingOtp(context)
                    if (otpNow != null && otpNow.code == trimmed) {
                        quickPasteOtp = otpNow
                        idleUi.clipboardUi.showText("验证码 ${otpNow.code}")
                        idleUi.clipboardUi.showPasteOnce(clipboardPasteOnce)
                    } else {
                        quickPasteOtp = null
                        val display = if (it.sensitive && clipboardMaskSensitive) {
                            ClipboardEntry.BULLET.repeat(min(42, it.text.length))
                        } else {
                            it.text.take(42)
                        }
                        idleUi.clipboardUi.showText(display)
                        idleUi.clipboardUi.showPasteOnce(clipboardPasteOnce && !it.pinned)
                    }
                    isClipboardFresh = true
                    launchClipboardTimeoutJob()
                }
                evalIdleUiState()
            }
        }

    @Keep
    private val onClipboardImageListener =
        ClipboardManager.OnClipboardImageListener { uri, mime, ts ->
            if (!clipboardSuggestion.getValue() || !Features.clipboardAvailable) return@OnClipboardImageListener
            val uriStr = uri.toString()
            if (uriStr == lastShownClipboardImgUri && isClipboardFresh && quickPasteImage?.uri == uri) {
                return@OnClipboardImageListener
            }
            lastShownClipboardImgUri = uriStr
            val img = org.fcitx.fcitx5.android.input.clipboard.ClipboardImage(uri, mime, fromClipboard = true, ts)
            showImageSuggestion(img, "图片 · 点击发送")
        }

    @Keep
    private val onScreenshotListener =
        org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.OnScreenshotListener { img ->
            if (!clipboardSuggestion.getValue() || !Features.clipboardAvailable) return@OnScreenshotListener
            val uriStr = img.uri.toString()
            if (uriStr == lastShownScreenshotUri) return@OnScreenshotListener
            lastShownScreenshotUri = uriStr
            showImageSuggestion(img, "截图 · 点击发送")
        }

    @Keep
    private val onOtpListener =
        org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.OnOtpListener { entry ->
            service.lifecycleScope.launch {
                quickPasteImage = null
                quickPasteOtp = entry
                idleUi.clipboardUi.showText("验证码 ${entry.code}")
                idleUi.clipboardUi.showPasteOnce(clipboardPasteOnce)
                isClipboardFresh = true
                launchClipboardTimeoutJob()
                evalIdleUiState()
            }
        }

    private fun showImageSuggestion(
        image: org.fcitx.fcitx5.android.input.clipboard.ClipboardImage,
        label: String
    ) {
        service.lifecycleScope.launch {
            val bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.loadThumbnailBitmap(context, image.uri, context.dp(48))
            }
            quickPasteOtp = null
            quickPasteImage = image
            idleUi.clipboardUi.showImage(bmp, label)
            idleUi.clipboardUi.showPasteOnce(false)
            isClipboardFresh = true
            launchClipboardTimeoutJob()
            evalIdleUiState()
        }
    }

    @Keep
    private val onClipboardSuggestionUpdateListener =
        ManagedPreference.OnChangeListener<Boolean> { _, it ->
            if (!it) {
                isClipboardFresh = false
                evalIdleUiState()
                clipboardTimeoutJob?.cancel()
                clipboardTimeoutJob = null
            }
        }

    @Keep
    private val onClipboardTimeoutUpdateListener =
        ManagedPreference.OnChangeListener<Int> { _, _ ->
            when (idleUi.currentState) {
                IdleUi.State.Clipboard -> {
                    // renew timeout when clipboard suggestion is present
                    launchClipboardTimeoutJob()
                }
                else -> {}
            }
        }

    private fun launchClipboardTimeoutJob() {
        clipboardTimeoutJob?.cancel()
        val timeout = clipboardItemTimeout.getValue() * 1000L
        // never transition to ClipboardTimedOut state when timeout < 0
        if (timeout < 0L) return
        clipboardTimeoutJob = service.lifecycleScope.launch {
            delay(timeout)
            isClipboardFresh = false
            clipboardTimeoutJob = null
            // the suggestion used to stay until something else refreshed the bar
            evalIdleUiState()
        }
    }

    private fun evalIdleUiState(fromUser: Boolean = false) {
        val look = currentLook()
        idleUi.setAutofillKeyVisible(look.icon, look.state)
        idleUi.setArrowVisible(look.arrow, room = passwordRow == PasswordRow.Arrow && !isKeyboardLayoutNumber)
        idleUi.arrow.dot = look.dot
        // 右滑收起数字只有左边小箭头那种才有，别的样式里会把按下的数字吞掉
        idleUi.numberRow.onCollapseListener = if (look.arrow) collapseNumbers else null
        if (look.state != idleUi.currentState) idleUi.updateState(look.state, fromUser)
        // 要排在后面：凸块升起、沉下去时，数字和菜单栏怎么摆看的是换好以后的样子
        syncBump(look)
    }

    private val collapseNumbers = {
        numbersChoice = NumbersChoice.Hide
        evalIdleUiState(fromUser = true)
    }

    private fun currentLook() = BarLook.of(
        row = passwordRow,
        numberPad = isKeyboardLayoutNumber,
        choice = numbersChoice,
        copied = isClipboardFresh,
        present = isInlineSuggestionPresent,
        compact = inlineCompact,
        picked = inlineChoice,
        /**
         * state matrix:
         *                               expandToolbarByDefault
         *                          |   \   |    true |   false
         * isToolbarManuallyToggled |  true |   Empty | Toolbar
         *                          | false | Toolbar |   Empty
         */
        empty = expandToolbarByDefault == isToolbarManuallyToggled,
        menuOpen = statusPanelShown
    )

    private val hideKeyboardCallback = View.OnClickListener {
        service.requestHideSelf(0)
    }

    private val candidatePull by prefs.keyboard.candidatePull

    /** 候选面板是不是展开着 */
    val candidatesExpanded get() = expandButtonStateMachine.currentState == ClickToDetachWindow

    /** 候选栏上往下（[down]）或往上滑，现在有没有事可做 */
    fun canPullCandidates(down: Boolean): Boolean = when {
        !down -> candidatePull == CandidatePullAction.Expand && candidatesExpanded
        candidatePull == CandidatePullAction.Expand -> expandButtonStateMachine.currentState == ClickToAttachWindow
        else -> candidatePull == CandidatePullAction.HideKeyboard
    }

    fun onCandidatesPulled(down: Boolean) {
        if (down && candidatePull == CandidatePullAction.HideKeyboard) service.requestHideSelf(0)
        else candidateUi.expandButton.performClick()
    }

    // 箭头上下滑和候选栏上下滑一样
    private val swipeExpandButtonCallback = CustomGestureView.OnGestureListener { _, e ->
        if (e.type == CustomGestureView.GestureType.Up && e.totalY != 0 && canPullCandidates(e.totalY > 0)) {
            onCandidatesPulled(e.totalY > 0)
            true
        } else false
    }

    // Combined gesture: determine primary direction by comparing totalX and totalY.
    // - If horizontal is dominant and left, show number row (when allowed).
    // - If vertical is dominant and down, hide keyboard.
    private val swipeHideKeyboardCallback = CustomGestureView.OnGestureListener { v, e ->
        require(v is ToolButton)
        val numberRowAvailable = currentLook().arrow
        if (numberRowAvailable) {
            val dir = if (context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_LTR) 1 else -1
            // `e.x` and `e.y` are relative to the view's top-left corner
            val centerX = e.x - v.width / 2f
            val centerY = e.y - v.height / 2f

            val distance = hypot(centerX, centerY)
            // the button is ↓, so apply -90 degrees offset
            var angle = atan2(-centerX, centerY) * (180f / PI.toFloat())

            when (e.type) {
                CustomGestureView.GestureType.Move -> {
                    angle = if (angle in -45f..45f) {
                        angle.coerceIn(-10f, 10f)
                    } else abs(angle).coerceIn(90f - 10f, 90f + 10f) * dir
                    v.iconRotation = angle
                }
                CustomGestureView.GestureType.Up -> {
                    val handled = when (angle) {
                        in -45f..45f if distance > v.swipeThresholdX -> {
                            service.requestHideSelf(0)
                            true
                        }
                        !in -45f..45f if distance > v.swipeThresholdY -> {
                            v.iconRotation = 90f * dir
                            numbersChoice = NumbersChoice.Show
                            evalIdleUiState(fromUser = true)
                            true
                        }
                        else -> false
                    }
                    v.iconRotation = 0f
                    return@OnGestureListener handled
                }
                else -> {}
            }
        }

        if (e.type == CustomGestureView.GestureType.Up && abs(e.totalY) > abs(e.totalX) && e.totalY > 0) {
            service.requestHideSelf(0)
            true
        } else false
    }

    private val inputView by manager.inputView()

    private var voiceInputSubtype: Pair<String, InputMethodSubtype>? = null

    /** 该切到别的语音输入法去；false 表示用键盘自带的语音 */
    private fun voiceGoesOut() = VoiceRoute.goesOut(preferredVoiceInput, voiceInputSubtype?.first, builtinVoiceCached == true)

    /** 切到别的语音输入法。那边刚被停用或卸载时切不过去，返回 false */
    private fun switchToVoiceInput(): Boolean {
        val (id, subtype) = voiceInputSubtype ?: return false
        return runCatching { InputMethodUtil.switchInputMethod(service, id, subtype) }
            .onFailure { timber.log.Timber.w(it, "cannot switch to $id") }.isSuccess
    }

    private fun launchTranslate() {
        val ic = service.currentInputConnection
        val text = ic?.getSelectedText(0)?.toString()?.takeIf { it.isNotBlank() }
            ?: ic?.getTextBeforeCursor(2000, 0)?.toString()?.takeIf { it.isNotBlank() }
            ?: ""
        val pkg = "com.google.android.apps.translate"
        val intent = if (text.isNotEmpty()) Intent(Intent.ACTION_PROCESS_TEXT).apply {
            type = "text/plain"
            setPackage(pkg)
            putExtra(Intent.EXTRA_PROCESS_TEXT, text)
            putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
        } else context.packageManager.getLaunchIntentForPackage(pkg)
        val fallback = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://translate.google.com/?sl=auto&tl=en&text=" + Uri.encode(text))
        )
        runCatching {
            service.startActivity((intent ?: fallback).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            runCatching { service.startActivity(fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    // ---------------------------------------------------------------- 可编辑的菜单栏

    private val quickActions: QuickActionComponent by manager.must()

    private var lastStatusActions: Array<org.fcitx.fcitx5.android.core.Action> = emptyArray()

    /** 按 [QuickActionLayout] 重新生成菜单栏按钮（顺序没变时只刷新图标和开关状态） */
    private fun refreshToolbar() {
        if (lastStatusActions.isEmpty()) lastStatusActions = quickActions.cachedActions()
        val all = quickActions.allEntries(lastStatusActions)
        val layout = QuickActionLayout.resolve(all.keys.toList())
        idleUi.buttonsUi.setEntries(layout.toolbar.mapNotNull { all[it] }) { btn, entry ->
            if (entry is StatusAreaEntry.Android && entry.type == StatusAreaEntry.Android.Type.Undo) {
                bindUndoButton(btn)
            } else if (entry is StatusAreaEntry.Android && entry.type == StatusAreaEntry.Android.Type.Voice) {
                btn.setOnClickListener { v -> quickActions.perform(entry, v) }
                bindHoldToTalk(btn)
            } else {
                btn.setOnClickListener { v ->
                    // 按当前条目执行（开关类条目的状态可能已经变了）
                    val current = quickActions.allEntries(lastStatusActions)[entry.orderKey] ?: entry
                    quickActions.perform(current, v)
                }
                // 只有图标，不认得时按住看名字
                btn.setOnLongClickListener {
                    val current = quickActions.allEntries(lastStatusActions)[entry.orderKey] ?: entry
                    Toast.makeText(context, current.label, Toast.LENGTH_SHORT).show()
                    true
                }
            }
        }
        // 菜单栏最右边的按钮可能变了，图标要换地方
        currentLook().let { idleUi.setAutofillKeyVisible(it.icon, it.state) }
    }

    private val onQuickLayoutChanged: () -> Unit = { refreshToolbar() }

    /** 换了最右边的按钮：键盘开着时也马上变，能放几个也跟着变 */
    private val onEndButtonChange = ManagedPreference.OnChangeListener<ToolbarEndButton> { _, _ ->
        applyVoiceButton(lastCapFlags ?: CapabilityFlags.DefaultFlags)
        refreshToolbar()
    }

    override fun onStatusAreaUpdate(actions: Array<org.fcitx.fcitx5.android.core.Action>) {
        lastStatusActions = actions
        refreshToolbar()
    }

    /** 麦克风：点一下开始听、说完自己停；按住说话，松手就停并上屏，往上滑再松手是取消 */
    private fun bindHoldToTalk(btn: ToolButton) {
        var talking = false
        fun end() {
            if (!talking) return
            talking = false
            inputView.holdVoice.end()
            // 控件还要用这个标记收尾，等这次触摸处理完再关
            btn.post { btn.dragAfterLongPress = false }
        }
        val usual = btn.onGestureListener
        btn.setOnLongClickListener {
            talking = inputView.holdVoice.start(fromBar = true)
            btn.dragAfterLongPress = talking
            true
        }
        btn.onGestureListener = CustomGestureView.OnGestureListener { v, e ->
            when {
                !talking -> usual?.onGesture(v, e) ?: false
                e.type == CustomGestureView.GestureType.Move -> {
                    inputView.holdVoice.move(-e.y)
                    true
                }
                e.type == CustomGestureView.GestureType.Up -> {
                    end()
                    true
                }
                else -> false
            }
        }
        // 说着话键盘换了一套，不会再收到松手
        btn.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) = end()
        })
    }

    /** 撤销键：点按撤销，长按弹出「回退 / 前进」菜单并可滑动选择 */
    private fun bindUndoButton(btn: ToolButton) = btn.apply {
        if (id == View.NO_ID) id = View.generateViewId()
        val undoMenu = KeyDef.Popup.Menu(
            arrayOf(
                KeyDef.Popup.Menu.Item("回退", R.drawable.ic_gb_undo, KeyAction.UndoAction),
                KeyDef.Popup.Menu.Item("前进", R.drawable.ic_gb_redo, KeyAction.RedoAction)
            )
        )
        var menuShown = false
        var menuWasShown = false
        val triggerRect = Rect()
        val loc = intArrayOf(0, 0)
        setOnClickListener {
            commonKeyActionListener.listener.onKeyAction(
                KeyAction.UndoAction, KeyActionListener.Source.Keyboard
            )
        }
        longPressEnabled = true
        swipeEnabled = true
        setOnLongClickListener { v ->
            v.getLocationInWindow(loc)
            triggerRect.set(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
            menuShown = true
            menuWasShown = true
            popup.listener.onPopupAction(PopupAction.ShowMenuAction(v.id, undoMenu, triggerRect))
            false
        }
        onGestureListener = CustomGestureView.OnGestureListener { v, event ->
            when (event.type) {
                CustomGestureView.GestureType.Down -> {
                    menuShown = false
                    menuWasShown = false
                    false
                }
                CustomGestureView.GestureType.Move -> if (menuShown) {
                    val dismissed = PopupAction.ChangeFocusAction(v.id, event.x, event.y)
                        .also { popup.listener.onPopupAction(it) }.outResult
                    if (dismissed) menuShown = false
                    true
                } else false
                CustomGestureView.GestureType.Up -> if (menuWasShown) {
                    if (menuShown) {
                        val trigger = PopupAction.TriggerAction(v.id).also {
                            popup.listener.onPopupAction(it)
                        }
                        popup.listener.onPopupAction(PopupAction.DismissAction(v.id))
                        trigger.outAction?.let { act ->
                            commonKeyActionListener.listener.onKeyAction(
                                act, KeyActionListener.Source.Popup
                            )
                        }
                    }
                    menuShown = false
                    menuWasShown = false
                    true
                } else false
            }
        }
    }

    /** 语音条盖住工具栏时，连自动填充建议（系统图层）一起藏起来 */
    fun setCoveredByVoice(covered: Boolean) = idleUi.setCoveredByVoice(covered)

    private val idleUi: IdleUi by lazy {
        IdleUi(context, theme, popup, commonKeyActionListener).apply {
            menuButton.setOnClickListener {
                // Gboard style: grid button toggles the feature panel
                if (statusPanelShown) windowManager.attachWindow(KeyboardWindow)
                else windowManager.attachWindow(StatusAreaWindow())
            }
            hideKeyboardButton.apply {
                setOnClickListener(hideKeyboardCallback)
                swipeEnabled = true
                swipeThresholdY = dp(HEIGHT.toFloat())
                swipeThresholdX = swipeThresholdY
                onGestureListener = swipeHideKeyboardCallback
                bindHoldToTalk(this)
            }
            inlineSuggestionsBar.onSwipedAway = { setInlineShown(false) }
            arrow.setOnClickListener {
                numbersChoice = if (currentState == IdleUi.State.NumberRow) NumbersChoice.Hide else NumbersChoice.Show
                evalIdleUiState(fromUser = true)
            }
            for (b in listOf(autofillKey, autofillSlot)) b.setOnClickListener {
                // 刚复制的内容提示排在前面，点了就让位
                isClipboardFresh = false
                setInlineShown(true)
            }
            // 它占着别的按钮的位置，长按仍然是那个按钮的功能
            autofillSlot.setOnLongClickListener { v ->
                buttonsUi.standInKey?.let { quickActions.allEntries(lastStatusActions)[it] }
                    ?.let { quickActions.perform(it, v) }
                true
            }
            autofillKey.setOnLongClickListener {
                if (hideKeyboardButton.visibility != View.VISIBLE && endButton != ToolbarEndButton.None) hideKeyboardButton.performClick()
                true
            }
            // 中间的功能按钮按用户编辑的布局生成，见 refreshToolbar()
            clipboardUi.onDismiss = {
                quickPasteOtp?.let { org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.markConsumed(context) }
                quickPasteImage?.let { org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.markQuickSuggestedUsed(it.uri) }
                quickPasteOtp = null
                quickPasteImage = null
                clipboardTimeoutJob?.cancel()
                clipboardTimeoutJob = null
                isClipboardFresh = false
                evalIdleUiState()
            }
            clipboardUi.onPasteOnce = {
                (quickPasteOtp?.code ?: ClipboardManager.lastEntry?.takeIf { !it.pinned }?.text)?.let { text ->
                    service.commitText(text)
                    quickPasteOtp?.let { org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.markConsumed(context) }
                    ClipboardManager.eraseEverywhere(text)
                }
                quickPasteOtp = null
                clipboardTimeoutJob?.cancel()
                clipboardTimeoutJob = null
                isClipboardFresh = false
                evalIdleUiState()
            }
            clipboardUi.suggestionView.apply {
                setOnClickListener {
                    val otp = quickPasteOtp
                    val img = quickPasteImage
                    if (otp != null) {
                        service.commitText(otp.code)
                        org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.markConsumed(context)
                        quickPasteOtp = null
                    } else if (img != null) {
                        quickPasteImage = null
                        org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.markQuickSuggestedUsed(img.uri)
                        org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.send(
                            service, service.lifecycleScope, img
                        ) {}
                    } else {
                        ClipboardManager.lastEntry?.let {
                            service.commitText(it.text)
                        }
                    }
                    clipboardTimeoutJob?.cancel()
                    clipboardTimeoutJob = null
                    isClipboardFresh = false
                    evalIdleUiState()
                }
                setOnLongClickListener {
                    if (quickPasteImage != null) {
                        windowManager.attachWindow(ClipboardWindow())
                    } else {
                        ClipboardManager.lastEntry?.let {
                            AppUtil.launchClipboardEdit(context, it.id, true)
                        }
                    }
                    true
                }
            }
        }
    }

    private val candidateUi by lazy {
        CandidateUi(context, theme, horizontalCandidate.view).apply {
            expandButton.apply {
                swipeEnabled = true
                swipeThresholdY = dp(HEIGHT.toFloat())
                onGestureListener = swipeExpandButtonCallback
            }
        }
    }

    private val titleUi by lazy {
        TitleUi(context, theme)
    }

    private val barStateMachine = KawaiiBarStateMachine.new {
        switchUiByState(it)
    }

    val expandButtonStateMachine = ExpandButtonStateMachine.new {
        when (it) {
            ClickToAttachWindow -> {
                setExpandButtonToAttach()
                setExpandButtonEnabled(true)
            }
            ClickToDetachWindow -> {
                setExpandButtonToDetach()
                setExpandButtonEnabled(true)
            }
            Hidden -> {
                setExpandButtonEnabled(false)
            }
        }
    }

    private fun rotateExpandButton(targetRotation: Float) {
        val btn = candidateUi.expandButton
        val iconView = (0 until btn.childCount).firstNotNullOfOrNull {
            btn.getChildAt(it) as? android.widget.ImageView
        } ?: btn
        if (btn.visibility != View.VISIBLE) {
            iconView.rotation = targetRotation
        } else {
            iconView.animate().cancel()
            iconView.animate().rotation(targetRotation).setDuration(150L).start()
        }
    }

    // set expand candidate button to create expand candidate
    private fun setExpandButtonToAttach() {
        candidateUi.expandButton.setOnClickListener {
            // 面板从第一排后面接着，栏里拖过的要回到开头
            horizontalCandidate.resetScroll()
            windowManager.attachWindow(
                when (expandedCandidateStyle) {
                    ExpandedCandidateStyle.Grid -> GridExpandedCandidateWindow()
                    ExpandedCandidateStyle.Flexbox -> FlexboxExpandedCandidateWindow()
                }
            )
        }
        candidateUi.expandButton.setIcon(R.drawable.ic_baseline_expand_more_24)
        rotateExpandButton(0f)
        candidateUi.expandButton.contentDescription = context.getString(R.string.expand_candidates_list)
    }

    // set expand candidate button to close expand candidate
    private fun setExpandButtonToDetach() {
        candidateUi.expandButton.setOnClickListener {
            windowManager.attachWindow(KeyboardWindow)
        }
        candidateUi.expandButton.setIcon(R.drawable.ic_baseline_expand_more_24)
        rotateExpandButton(180f)
        candidateUi.expandButton.contentDescription = context.getString(R.string.hide_candidates_list)
    }

    // should be used with setExpandButtonToAttach or setExpandButtonToDetach
    private fun setExpandButtonEnabled(enabled: Boolean) {
        candidateUi.expandButton.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
    }

    private val animator by lazy {
        ViewAnimator(context).apply {
            inAnimation = android.view.animation.AlphaAnimation(0f, 1f).apply { duration = 120L }
            outAnimation = android.view.animation.AlphaAnimation(1f, 0f).apply { duration = 90L }
            add(idleUi.root, lParams(matchParent, matchParent))
            add(candidateUi.root, lParams(matchParent, matchParent))
            add(titleUi.root, lParams(matchParent, matchParent))
        }
    }

    private val glidePreviewRow by lazy {
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            horizontalPadding = dp(8)
        }
    }

    private val glidePreviewBar by lazy {
        HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(glidePreviewRow, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
    }

    fun showGlideCandidates(candidates: List<String>) {
        val fontSize = prefs.keyboard.candidateFontSize.getValue().toFloat()
        val weight = prefs.keyboard.candidateWeight.getValue()
        glidePreviewRow.removeAllViews()

        candidates.forEachIndexed { i, word ->
            glidePreviewRow.addView(AutoScaleTextView(context).apply {
                scaleMode = AutoScaleTextView.Mode.Fit
                text = org.fcitx.fcitx5.android.ifboard.CompletionsStore.singleLine(word)
                textSize = fontSize
                typeface = if (i == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                weight.applyTo(this)
                setTextColor(
                    if (i == 0) (theme.genericActiveBackgroundColor or 0xFF000000.toInt())
                    else theme.candidateTextColor
                )
                gravity = Gravity.CENTER
                horizontalPadding = dp(12)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val show = candidates.isNotEmpty()
        glidePreviewBar.scrollTo(0, 0)
        glidePreviewBar.visibility = if (show) View.VISIBLE else View.GONE
        animator.visibility = if (show) View.INVISIBLE else View.VISIBLE
    }

    /** after an English glide: [current] highlighted, tapping one of [alternates] replaces it */
    fun showGlideAlternates(current: String, alternates: List<String>, onPick: (String) -> Unit) {
        showGlideCandidates(listOf(current) + alternates)
        for (i in 1 until glidePreviewRow.childCount) {
            val v = glidePreviewRow.getChildAt(i)
            val word = alternates[i - 1]
            v.isClickable = true
            v.setOnClickListener { onPick(word) }
        }
        glidePreviewRow.getChildAt(0)?.setOnClickListener { clearGlideCandidates() }
    }

    /** 词条补全：每一项都可以点，点了替换光标前正在打的那一串 */
    fun showCompletions(words: List<String>, onPick: (String) -> Unit) {
        showGlideCandidates(words)
        words.forEachIndexed { i, word ->
            glidePreviewRow.getChildAt(i)?.apply {
                isClickable = true
                setOnClickListener { onPick(word) }
            }
        }
    }

    fun clearGlideCandidates() {
        glidePreviewBar.visibility = View.GONE
        animator.visibility = View.VISIBLE
        glidePreviewRow.removeAllViews()
    }

    private fun switchUiByState(state: KawaiiBarStateMachine.State) {
        val index = state.ordinal
        if (animator.displayedChild == index) return
        val new = animator.getChildAt(index)
        if (new != titleUi.root) {
            titleUi.setReturnButtonOnClickListener { }
            titleUi.setTitle("")
            titleUi.removeExtension()
        }
        animator.displayedChild = index
        syncBump()
    }

    override val view by lazy {
        FrameLayout(context).apply {
            backgroundColor =
                if (ThemeManager.prefs.keyBorder.getValue()) Color.TRANSPARENT
                else theme.barColor
            add(animator, lParams(matchParent, matchParent))
            add(glidePreviewBar, lParams(matchParent, matchParent))
        }
    }

    override fun onScopeSetupFinished(scope: DynamicScope) {
        val now = System.currentTimeMillis()
        val rawTimeoutSec = clipboardItemTimeout.getValue()
        val clipboardTimeout = if (rawTimeoutSec < 0) Long.MAX_VALUE else rawTimeoutSec * 1000L
        val pendingOtp = org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.activePendingOtp(context)
        val lastEntry = ClipboardManager.lastEntry
        val imgUri = ClipboardManager.lastImageUri
        val imgMime = ClipboardManager.lastImageMime
        val imgTs = ClipboardManager.lastImageTimestamp
        val detectedShot = org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.lastDetectedScreenshot

        if (pendingOtp != null) {
            onOtpListener.onOtpDetected(pendingOtp)
        } else if (imgUri != null && imgMime != null && now - imgTs < clipboardTimeout &&
            imgTs >= (lastEntry?.timestamp ?: 0L) &&
            org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.isQuickSuggestionAvailable(imgUri)
        ) {
            if (clipboardSuggestion.getValue()) {
                lastShownClipboardImgUri = imgUri.toString()
                showImageSuggestion(
                    org.fcitx.fcitx5.android.input.clipboard.ClipboardImage(imgUri, imgMime, true, imgTs),
                    "图片 · 点击发送"
                )
            }
        } else if (detectedShot != null && now - detectedShot.timestamp < clipboardTimeout &&
            detectedShot.timestamp >= (lastEntry?.timestamp ?: 0L) &&
            detectedShot.uri.toString() != lastShownScreenshotUri &&
            org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.isQuickSuggestionAvailable(detectedShot.uri)
        ) {
            if (clipboardSuggestion.getValue()) {
                lastShownScreenshotUri = detectedShot.uri.toString()
                showImageSuggestion(detectedShot, "截图 · 点击发送")
            }
        } else {
            lastEntry?.let {
                if (rawTimeoutSec < 0 || now - it.timestamp < clipboardTimeout) {
                    onClipboardUpdateListener.onUpdate(it)
                }
            }
        }
        ClipboardManager.addOnUpdateListener(onClipboardUpdateListener)
        ClipboardManager.addOnImageListener(onClipboardImageListener)
        org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.addOnScreenshotListener(onScreenshotListener)
        org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.addListener(onOtpListener)
        clipboardSuggestion.registerOnChangeListener(onClipboardSuggestionUpdateListener)
        clipboardItemTimeout.registerOnChangeListener(onClipboardTimeoutUpdateListener)
        prefs.keyboard.toolbarEndButton.registerOnChangeListener(onEndButtonChange)
        QuickActionLayout.addListener(onQuickLayoutChanged)
        quickActions.addEntriesListener(onQuickLayoutChanged)
        refreshToolbar()
    }

    override fun onStartInput(info: EditorInfo, capFlags: CapabilityFlags) {
        // Ifboard: inline tools never carry over to another input field
        inputView.translatePanel.setActive(false)
        inputView.closeClipboardSearch()
        inputView.stopInlineVoice() // 没用过语音就不创建语音条
        inputView.translatePanel.onActiveChanged = { on ->
            if (on) inputView.closeClipboardSearch()
            quickActions.notifyEntriesChanged()
        }
        // 自动填充服务、剪贴板同步状态等可能在键盘收起期间变了
        refreshToolbar()
        // 异步补查最新截屏与短信验证码，防止未在键盘展开时错过系统事件
        service.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            org.fcitx.fcitx5.android.ifboard.SmsCodeHelper.queryLatestInboxOtp(context, 90_000L)
            if (clipboardSuggestion.getValue()) {
                val maxAge = clipboardItemTimeout.getValue().let { if (it > 0) (it * 1000L).coerceAtLeast(60_000L) else 5 * 60_000L }
                org.fcitx.fcitx5.android.input.clipboard.ClipboardImages.checkAndNotifyScreenshot(context, maxAge)
            }
        }
        refreshPrivate()
        // 同一个输入框被应用重启输入时，划走的不再弹回来。网页里的框编号都一样，再看看别的
        val visible = info.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            info.inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        // 点小眼睛看密码还是同一个框，数字不能跟着没了
        val type = if (visible || capFlags.has(CapabilityFlag.Password)) "password" else "${info.inputType}"
        val field = "${info.packageName}/${info.fieldId}/$type/${info.imeOptions}/${info.hintText}"
        val same = field == inlineField
        isPasswordField = capFlags.has(CapabilityFlag.Password) || visible && same && isPasswordField
        inlineTicket++
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (same) dropSuggestionsLater(stayMs) else dropSuggestions()
        }
        if (!same) {
            inlineChoice = null
            numbersChoice = NumbersChoice.Auto
            bump?.folded = false
        }
        inlineField = field
        if (settlePasswordRow()) inputView.onPasswordRowChanged()
        lastCapFlags = capFlags
        // Ifboard: these lookups are several binder calls; doing them on every keyboard show delayed the
        // first frame. Use cached results and refresh them in background.
        if (builtinVoiceCached == null || voicePicked != preferredVoiceInput) refreshVoiceAvailabilityNow()
        applyVoiceButton(capFlags)
        val now = android.os.SystemClock.uptimeMillis()
        if (now - voiceCheckedAt > VoiceRecheckMillis) {
            voiceCheckedAt = now
            service.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) {
                val builtin = VoiceBar.isAvailable(service)
                val subtype = InputMethodUtil.findVoiceSubtype(preferredVoiceInput)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    builtinVoiceCached = builtin
                    voiceInputSubtype = subtype
                }
            }
        }
        evalIdleUiState()
    }

    private var builtinVoiceCached: Boolean? = null

    /** 上次查的时候选的是哪个语音输入；在设置里换了就马上重查 */
    private var voicePicked: String? = null
    private var voiceCheckedAt = 0L
    private var lastCapFlags: CapabilityFlags? = null

    private fun refreshVoiceAvailabilityNow() {
        builtinVoiceCached = VoiceBar.isAvailable(service)
        voicePicked = preferredVoiceInput
        voiceInputSubtype = InputMethodUtil.findVoiceSubtype(preferredVoiceInput)
        voiceCheckedAt = android.os.SystemClock.uptimeMillis()
    }

    /** 菜单按钮换成隐私模式的图标 */
    fun refreshPrivate() = idleUi.privateMode(org.fcitx.fcitx5.android.ifboard.PrivateMode.active)

    /** 不靠麦克风按钮，直接开始语音输入。密码框里不开，返回 false */
    fun startVoice(): Boolean {
        if (lastCapFlags?.has(CapabilityFlag.Password) == true) return false
        if (inputView.translatePanel.active) {
            inputView.translatePanel.toggleVoice()
            return true
        }
        checkVoiceRoute()
        if (!voiceGoesOut() || !switchToVoiceInput()) inputView.voiceBar.start()
        return true
    }

    /** 按住空格或麦克风说话。@return 真的开始听了；换成别的语音输入法时松手就管不着了 */
    fun startHeldVoice(): Boolean {
        if (lastCapFlags?.has(CapabilityFlag.Password) == true) return false
        if (inputView.translatePanel.active) return inputView.translatePanel.startHeldVoice()
        checkVoiceRoute()
        if (voiceGoesOut() && switchToVoiceInput()) return false
        return inputView.voiceBar.startHeld()
    }

    /** 要切出去之前现查一遍：选的那个可能刚被卸载或停用 */
    private fun checkVoiceRoute() {
        if (builtinVoiceCached == null || voicePicked != preferredVoiceInput || voiceGoesOut()) refreshVoiceAvailabilityNow()
    }

    private fun applyVoiceButton(capFlags: CapabilityFlags) {
        // Gboard always shows the mic; when this phone has no usable recognizer the voice bar says so
        val button = toolbarEndButton.let {
            if (it == ToolbarEndButton.Voice && capFlags.has(CapabilityFlag.Password)) ToolbarEndButton.HideKeyboard else it
        }
        val shouldShowVoiceInput = button == ToolbarEndButton.Voice
        idleUi.setEndButton(
            button,
            if (shouldShowVoiceInput) View.OnClickListener { startVoice() } else hideKeyboardCallback
        )
        // 换成「收起键盘」时没有长按
        idleUi.hideKeyboardButton.longPressEnabled = shouldShowVoiceInput
    }

    override fun onPreeditEmptyStateUpdate(empty: Boolean) {
        barStateMachine.push(PreeditUpdated, PreeditEmpty to empty)
    }

    override fun onCandidateUpdate(data: CandidateListEvent.Data) {
        barStateMachine.push(CandidatesUpdated, CandidateEmpty to data.candidates.isEmpty())
    }

    private var statusPanelShown = false

    override fun onWindowAttached(window: InputWindow) {
        if (window !is StatusAreaWindow) syncBump()
        else {
            // keep the toolbar like Gboard; grid icon becomes a close icon
            statusPanelShown = true
            idleUi.menuOpen = true
            // opening the menu brings the normal toolbar back (the copied text is still in the clipboard panel)
            if (isClipboardFresh) {
                isClipboardFresh = false
                clipboardTimeoutJob?.cancel()
                clipboardTimeoutJob = null
            }
            evalIdleUiState(fromUser = true)
            return
        }
        when (window) {
            is InputWindow.ExtendedInputWindow<*> -> {
                titleUi.setBackOnRight(AppPrefs.getInstance().keyboard.panelBackButtonRight.getValue())
                titleUi.setTitle(window.title)
                window.onCreateBarExtension()?.let { titleUi.addExtension(it, window.showTitle) }
                window.onCreateTitleBadge()?.let { titleUi.addBadge(it) }
                titleUi.setReturnButtonOnClickListener {
                    windowManager.attachWindow(KeyboardWindow)
                }
                barStateMachine.push(ExtendedWindowAttached)
            }
            else -> {}
        }
    }

    override fun onWindowDetached(window: InputWindow) {
        if (window is StatusAreaWindow) {
            statusPanelShown = false
            idleUi.menuOpen = false
            evalIdleUiState()
            return
        }
        barStateMachine.push(WindowDetached)
    }

    private val suggestionSize by lazy {
        Size(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(HEIGHT))
    }

    private val directExecutor by lazy {
        Executor { it.run() }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun handleInlineSuggestions(response: InlineSuggestionsResponse): Boolean {
        val suggestions = response.inlineSuggestions
        val ticket = ++inlineTicket
        if (suggestions.isEmpty()) {
            dropSuggestionsLater(stayMs)
            return true
        }
        // 新的画好之前旧的先留着；万一一直画不出来，也不能永远留着
        if (dropPending) dropSuggestionsLater(INFLATE_WAIT_MS)
        var pinned: InlineSuggestion? = null
        val scrollable = mutableListOf<InlineSuggestion>()
        var extraPinnedCount = 0
        suggestions.forEach {
            if (it.info.isPinned) {
                if (pinned == null) {
                    pinned = it
                } else {
                    scrollable.add(extraPinnedCount++, it)
                }
            } else {
                scrollable.add(it)
            }
        }
        loadAutofillApp()
        service.lifecycleScope.launch {
            val views = (listOfNotNull(pinned) + scrollable).map { s ->
                service.lifecycleScope.async { inflateInlineContentView(s) }
            }.awaitAll()
            val bar = current()
            if (bar.inlineTicket == ticket) bar.showSuggestions(if (pinned != null) views[0] else null, if (pinned != null) views.drop(1) else views)
        }
        return true
    }

    /** 全部画好了才算有建议，不然菜单栏会先空着一条 */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun showSuggestions(pinned: InlineContentView?, views: List<InlineContentView?>) {
        if (pinned == null && views.all { it == null }) {
            dropSuggestions()
        } else {
            keepSuggestions()
            suggestionsUi.setPinnedView(pinned)
            suggestionsUi.setScrollableViews(views)
            isInlineSuggestionPresent = true
        }
        evalIdleUiState()
    }

    /** 键盘重建后接替这一个的菜单栏；建议还在路上时重建了，要送到新的那边 */
    private var successor: KawaiiBarComponent? = null

    private fun current(): KawaiiBarComponent {
        var bar = this
        while (true) bar = bar.successor ?: return bar
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun adoptInlineSuggestions(old: KawaiiBarComponent) {
        old.successor = this
        old.bump?.let { bump?.folded = it.folded }
        // 还是那个输入框：点开、划走、换到菜单栏，都照旧
        inlineTicket = old.inlineTicket
        inlineField = old.inlineField
        inlineChoice = old.inlineChoice
        if (passwordRow == old.passwordRow) numbersChoice = old.numbersChoice
        val leaving = old.dropPending
        old.keepSuggestions()
        if (old.isInlineSuggestionPresent) {
            suggestionsUi.adopt(old.suggestionsUi)
            isInlineSuggestionPresent = true
            loadAutofillApp()
            if (leaving) dropSuggestionsLater(stayMs)
        }
        evalIdleUiState()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun inflateInlineContentView(suggestion: InlineSuggestion): InlineContentView? {
        return suspendCancellableCoroutine { c ->
            // callback view might be null
            suggestion.inflate(context, suggestionSize, directExecutor) { v ->
                c.resume(v)
            }
        }
    }

    companion object {
        private const val VoiceRecheckMillis = 15_000L

        /** 建议撤掉后图标再留多久；真撤了和「撤掉马上又送来」要分得开 */
        private const val ICON_STAY_MS = 600L
        private const val STRIP_STAY_MS = 350L
        private const val INFLATE_WAIT_MS = 1500L
        const val HEIGHT = KeyboardLayoutMetrics.BAR_HEIGHT_LANDSCAPE_DP
        const val HEIGHT_PORTRAIT = KeyboardLayoutMetrics.BAR_HEIGHT_PORTRAIT_DP
        const val HEIGHT_LANDSCAPE = KeyboardLayoutMetrics.BAR_HEIGHT_LANDSCAPE_DP

        fun heightDp(landscape: Boolean): Int = KeyboardLayoutMetrics.barHeightDp(landscape)
    }

    fun onKeyboardLayoutSwitched(isNumber: Boolean) {
        val from = suggestionsUi
        isKeyboardLayoutNumber = isNumber
        val to = suggestionsUi
        if (to !== from && isInlineSuggestionPresent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) to.adopt(from)
        inputView.keyboardWindow.syncOwnRow()
        evalIdleUiState()
    }

}
