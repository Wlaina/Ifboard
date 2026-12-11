/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input

import androidx.lifecycle.lifecycleScope
import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Region
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcaster
import org.fcitx.fcitx5.android.input.broadcast.PreeditEmptyStateComponent
import org.fcitx.fcitx5.android.input.broadcast.PunctuationComponent
import org.fcitx.fcitx5.android.input.broadcast.ReturnKeyDrawableComponent
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyView
import org.fcitx.fcitx5.android.input.keyboard.KeyboardLayoutMetrics
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.picker.emojiPicker
import org.fcitx.fcitx5.android.input.picker.emoticonPicker
import org.fcitx.fcitx5.android.input.picker.symbolPicker
import org.fcitx.fcitx5.android.input.popup.PopupComponent
import org.fcitx.fcitx5.android.input.preedit.PreeditComponent
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.unset
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.wrapToUniqueComponent
import org.mechdancer.dependency.plusAssign
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.above
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.endToEndOf
import splitties.views.dsl.constraintlayout.endToStartOf
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.matchConstraints
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.startToEndOf
import splitties.views.dsl.constraintlayout.startToStartOf
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.constraintlayout.topToTopOf
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.imageDrawable
import timber.log.Timber
import kotlin.math.abs

@SuppressLint("ViewConstructor")
class InputView(
    service: FcitxInputMethodService,
    fcitx: FcitxConnection,
    theme: Theme
) : BaseInputView(service, fcitx, theme) {

    companion object {
        const val FLOATING_CORNER_DP = 18f
        private const val FLOATING_SWITCH_ANIM_MS = 280L
        private const val FLOATING_HANDLE_HEIGHT_DP = 28
        private const val DOUBLE_TAP_TIMEOUT_MS = 280L
    }

    private val keyBorder by ThemeManager.prefs.keyBorder
    private val internalPrefs = AppPrefs.getInstance().internal

    private val customBackground = imageView {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }

    private val placeholderOnClickListener = OnClickListener { }

    // use clickable view as padding, so MotionEvent can be split to padding view and keyboard view
    private val topPaddingSpace = view(::View) {
        setOnClickListener(placeholderOnClickListener)
    }
    private val leftPaddingSpace = view(::View) {
        setOnClickListener(placeholderOnClickListener)
    }
    private val rightPaddingSpace = view(::View) {
        setOnClickListener(placeholderOnClickListener)
    }
    private val bottomPaddingSpace = view(::View) {
        // height as keyboardBottomPadding
        // bottomMargin as WindowInsets (Navigation Bar) offset
        setOnClickListener(placeholderOnClickListener)
    }

    private val scope = DynamicScope()
    private val broadcaster = InputBroadcaster()
    private val popup = PopupComponent()
    private val punctuation = PunctuationComponent()
    private val returnKeyDrawable = ReturnKeyDrawableComponent()
    private val preeditEmptyState = PreeditEmptyStateComponent()
    private val preedit = PreeditComponent()
    private val commonKeyActionListener = CommonKeyActionListener()
    private val windowManager = InputWindowManager()
    private val quickActions = org.fcitx.fcitx5.android.input.status.QuickActionComponent()
    private val kawaiiBar = KawaiiBarComponent()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Ifboard liquid glass: blur the app behind the keyboard, keep keys opaque
        val cornerDp = if (isFloating) FLOATING_CORNER_DP else 0f
        if (Glass.applyBackgroundBlur(keyboardView, theme.backgroundColor, cornerRadiusDp = cornerDp, host = this)) {
            customBackground.alpha = 0f
            if (keyBorder) {
                Glass.applyBackgroundBlur(
                    preedit.ui.root,
                    preedit.bkgColor,
                    topCornerRadiusDp = PreeditComponent.CORNER_RADIUS_DP,
                    host = this
                )
            }
        }
        applyFloatingChrome()
        service.updateFloatingWindowState()
    }

    val translatePanel by lazy {
        org.fcitx.fcitx5.android.input.inline.TranslatePanel(themedContext, theme, service, service.lifecycleScope).apply {
            popupListener = popup.listener
        }
    }

    private val voiceBarLazy = lazy {
        org.fcitx.fcitx5.android.input.inline.VoiceBar(themedContext, theme, service) {
            val ime = fcitx.runImmediately { inputMethodEntryCached }
            if (ime.uniqueName.startsWith("keyboard-")) "en-US" else "zh-CN"
        }.apply {
            // hide the toolbar underneath completely while listening (the bar may be translucent)
            onActiveChanged = { on ->
                kawaiiBar.view.animate().cancel()
                kawaiiBar.view.animate().alpha(if (on) 0f else 1f).setDuration(150).start()
            }
        }
    }
    val voiceBar by voiceBarLazy

    /** 键盘收起 / 销毁时彻底停止语音识别，释放麦克风（未创建过语音条时不触发懒加载） */
    fun stopInlineVoice() {
        if (voiceBarLazy.isInitialized()) voiceBar.stop()
    }
    private val horizontalCandidate = HorizontalCandidateComponent()
    private val keyboardWindow = KeyboardWindow()
    private val symbolPicker = symbolPicker()
    private val emojiPicker = emojiPicker()
    private val emoticonPicker = emoticonPicker()

    private fun setupScope() {
        scope += this@InputView.wrapToUniqueComponent()
        scope += service.wrapToUniqueComponent()
        scope += fcitx.wrapToUniqueComponent()
        scope += theme.wrapToUniqueComponent()
        scope += themedContext.wrapToUniqueComponent()
        scope += broadcaster
        scope += popup
        scope += punctuation
        scope += returnKeyDrawable
        scope += preeditEmptyState
        scope += preedit
        scope += commonKeyActionListener
        scope += windowManager
        scope += quickActions
        scope += kawaiiBar
        scope += horizontalCandidate
        broadcaster.onScopeSetupFinished(scope)
    }

    private val keyboardPrefs = AppPrefs.getInstance().keyboard

    private val focusChangeResetKeyboard by keyboardPrefs.focusChangeResetKeyboard

    private val floatingKeyboardPref = keyboardPrefs.floatingKeyboard
    val isFloating: Boolean
        get() = floatingKeyboardPref.getValue()

    private val keyboardHeightPercent = keyboardPrefs.keyboardHeightPercent
    private val keyboardHeightPercentLandscape = keyboardPrefs.keyboardHeightPercentLandscape
    private val keyboardSidePadding = keyboardPrefs.keyboardSidePadding
    private val keyboardSidePaddingLandscape = keyboardPrefs.keyboardSidePaddingLandscape
    private val keyboardBottomPadding = keyboardPrefs.keyboardBottomPadding
    private val keyboardBottomPaddingLandscape = keyboardPrefs.keyboardBottomPaddingLandscape

    private val advancedPrefs = AppPrefs.getInstance().advanced
    private val keyboardHeightPercentBase = advancedPrefs.keyboardHeightPercentBase

    private val keyboardSizePrefs = listOf(
        keyboardHeightPercent,
        keyboardHeightPercentLandscape,
        keyboardSidePadding,
        keyboardSidePaddingLandscape,
        keyboardBottomPadding,
        keyboardBottomPaddingLandscape,
        keyboardHeightPercentBase,
    )

    private val isLandscape: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private val availableWidthPx: Int
        get() = if (width > 0) width else resources.displayMetrics.widthPixels

    private val availableHeightPx: Int
        get() = if (height > 0) height else resources.displayMetrics.heightPixels

    private val keyboardHeightPx: Int
        get() {
            val baseType = keyboardHeightPercentBase.getValue()
            val landscape = isLandscape
            val percent = (if (landscape) keyboardHeightPercentLandscape else keyboardHeightPercent).getValue()
            Timber.d("keyboardHeightPx get(): baseType=$baseType, percent=$percent, landscape=$landscape")
            return baseType.computeKeyboardHeightPx(context, percent, landscape)
        }

    private val floatingWidthPx: Int
        get() {
            val dm = resources.displayMetrics
            return KeyboardLayoutMetrics.computeFloatingWidthPx(
                availableWidthPx = availableWidthPx,
                displayWidthPx = dm.widthPixels,
                displayHeightPx = dm.heightPixels,
                dp280Px = dp(280),
                dp344Px = dp(344)
            )
        }

    private val floatingKeyboardHeightPx: Int
        get() {
            val portraitHeightPx = keyboardHeightPercentBase.getValue()
                .computeKeyboardHeightPx(context, keyboardHeightPercent.getValue(), landscape = false)
            return KeyboardLayoutMetrics.computeFloatingKeyboardHeightPx(portraitHeightPx, dp(150))
        }

    private val keyboardSidePaddingPx: Int
        get() {
            val value = when (resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> keyboardSidePaddingLandscape
                else -> keyboardSidePadding
            }.getValue()
            return dp(value)
        }

    private val keyboardBottomPaddingPx: Int
        get() {
            val value = when (resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> keyboardBottomPaddingLandscape
                else -> keyboardBottomPadding
            }.getValue()
            return dp(value)
        }

    @Keep
    private val onKeyboardSizeChangeListener = ManagedPreferenceProvider.OnChangeListener { key ->
        if (keyboardSizePrefs.any { it.key == key }) {
            updateKeyboardSize()
        }
    }

    // ---------------------------------------------------------------- 单手模式（Gboard 式）

    private val oneHandedPref = internalPrefs.oneHandedMode

    /** 当前生效的单手模式：left / right；悬浮键盘和横屏时不生效 */
    private val oneHandedSide: String?
        get() {
            if (isFloating || isLandscape) return null
            return oneHandedPref.getValue().takeIf { it == "left" || it == "right" }
        }

    /** 单手模式下空出来那一侧的宽度（放「展开」「换边」两个按钮） */
    private fun oneHandedGapPx(): Int = maxOf(dp(56), (availableWidthPx * 0.17f).toInt())

    private fun oneHandedButton(icon: Int, desc: String, onClick: () -> Unit) =
        org.fcitx.fcitx5.android.input.bar.ui.ToolButton(context, icon, theme).apply {
            contentDescription = desc
            setOnClickListener { onClick() }
        }

    private val oneHandedExpandButton by lazy {
        oneHandedButton(R.drawable.ic_gb_open_in_full, "退出单手模式") {
            oneHandedPref.setValue("off")
        }
    }

    private val oneHandedSwapButton by lazy {
        oneHandedButton(R.drawable.ic_baseline_keyboard_arrow_left_24, "移到另一侧") {
            val next = if (oneHandedPref.getValue() == "left") "right" else "left"
            internalPrefs.oneHandedLastSide.setValue(next)
            oneHandedPref.setValue(next)
        }
    }

    private val oneHandedPanel by lazy {
        android.widget.LinearLayout(context).apply {
            id = View.generateViewId()
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            visibility = GONE
            // 吃掉空白处的点按，免得误触到旁边的按键
            isClickable = true
            addView(oneHandedExpandButton, android.widget.LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(oneHandedSwapButton, android.widget.LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                topMargin = dp(20)
            })
        }
    }

    private fun applyOneHandedPanel(side: String?, leftW: Int, rightW: Int) {
        val panel = oneHandedPanel
        if (side == null) {
            panel.visibility = GONE
            return
        }
        // 键盘靠右时空白在左边，换边箭头指向左；反之亦然
        oneHandedSwapButton.setIcon(
            if (side == "right") R.drawable.ic_baseline_keyboard_arrow_left_24
            else R.drawable.ic_baseline_keyboard_arrow_right_24
        )
        panel.visibility = VISIBLE
        panel.updateLayoutParams<LayoutParams> {
            width = if (side == "right") leftW else rightW
            startToStart = unset
            endToEnd = unset
            if (side == "right") startOfParent() else endOfParent()
            // 和键区上下对齐
            topToBottom = unset
            bottomToTop = unset
            topToTop = windowManager.view.id
            bottomToBottom = windowManager.view.id
        }
    }

    @Keep
    private val onOneHandedChangedListener = ManagedPreference.OnChangeListener<String> { _, _ ->
        val from = captureKeyboardRect()
        updateKeyboardSize()
        if (from != null) animateKeyboardFrom(from)
    }

    @Keep
    private val onFloatingChangedListener = ManagedPreference.OnChangeListener<Boolean> { _, _ ->
        val from = captureKeyboardRect()
        updateKeyboardSize()
        service.updateFloatingWindowState()
        if (from != null) animateKeyboardFrom(from)
    }

    /** 键盘当前在屏幕上的位置与大小（未显示时为 null） */
    private fun captureKeyboardRect(): android.graphics.Rect? {
        if (!keyboardView.isAttachedToWindow || keyboardView.width == 0 || keyboardView.height == 0) return null
        val loc = IntArray(2)
        keyboardView.getLocationOnScreen(loc)
        return android.graphics.Rect(loc[0], loc[1], loc[0] + keyboardView.width, loc[1] + keyboardView.height)
    }

    /**
     * Ifboard：常规键盘 ⇄ 悬浮键盘的过渡动画。等新尺寸真正布局完成后，
     * 先把键盘摆回切换前的位置和大小，再平滑缩放 / 平移到新位置。
     */
    private fun animateKeyboardFrom(from: android.graphics.Rect) {
        keyboardView.animate().cancel()
        // 新尺寸布局完成前先隐藏，避免键盘在终点先闪出一帧空白
        keyboardView.alpha = 0f
        var done = false
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, l: Int, t: Int, r: Int, b: Int, oldL: Int, oldT: Int, oldR: Int, oldB: Int
            ) {
                if (done || (r - l == from.width() && b - t == from.height())) return
                done = true
                v.removeOnLayoutChangeListener(this)
                // 输入法窗口本身也会随之改变大小：再等两帧，让位置稳定后再量终点
                v.post { v.postOnAnimation {
                    val to = captureKeyboardRect()
                    if (to == null) { v.alpha = 1f; return@postOnAnimation }
                    v.pivotX = 0f
                    v.pivotY = 0f
                    v.scaleX = from.width().toFloat() / to.width()
                    v.scaleY = from.height().toFloat() / to.height()
                    v.translationX = (from.left - to.left).toFloat()
                    v.translationY = (from.top - to.top).toFloat()
                    v.alpha = 1f
                    v.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                        .setDuration(FLOATING_SWITCH_ANIM_MS)
                        .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
                        .withEndAction { v.pivotX = v.width / 2f; v.pivotY = v.height / 2f }
                        .start()
                    if (isFloating) {
                        floatingHandleBar.alpha = 0f
                        floatingHandleBar.animate().alpha(1f).setStartDelay(FLOATING_SWITCH_ANIM_MS / 2)
                            .setDuration(FLOATING_SWITCH_ANIM_MS / 2).start()
                    }
                } }
            }
        }
        keyboardView.addOnLayoutChangeListener(listener)
        // 布局没有变化（例如尺寸恰好相同）时不留下监听
        keyboardView.postDelayed({
            if (!done) {
                done = true
                keyboardView.removeOnLayoutChangeListener(listener)
                keyboardView.alpha = 1f
            }
        }, 600)
    }

    private val floatingOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, dp(FLOATING_CORNER_DP))
        }
    }

    private val floatingRimDrawable by lazy {
        GradientDrawable().apply {
            cornerRadius = dp(FLOATING_CORNER_DP)
            setStroke(dp(1), if (theme.isDark) 0x38FFFFFF else 0x26000000)
        }
    }

    private var statusBarTopInsetPx = 0
    private var navSafeBottomInsetPx = 0
    private var isDraggingFloating = false
    private var lastParentW = 0
    private var lastParentH = 0

    private val floatingXPref
        get() = if (isLandscape) internalPrefs.floatingXLandscape else internalPrefs.floatingX

    private val floatingYPref
        get() = if (isLandscape) internalPrefs.floatingYLandscape else internalPrefs.floatingY

    private val floatingHandleBar: FrameLayout = buildFloatingHandleBar()
    val keyboardView: View

    init {
        // MUST call before any operation
        setupScope()

        // restore punctuation mapping in case of InputView recreation
        fcitx.launchOnReady {
            punctuation.updatePunctuationMapping(it.statusAreaActionsCached)
        }

        // make sure KeyboardWindow's view has been created before it receives any broadcast
        windowManager.addEssentialWindow(keyboardWindow, createView = true)
        windowManager.addEssentialWindow(symbolPicker)
        windowManager.addEssentialWindow(emojiPicker)
        windowManager.addEssentialWindow(emoticonPicker)
        // show KeyboardWindow by default
        windowManager.attachWindow(KeyboardWindow)

        broadcaster.onImeUpdate(fcitx.runImmediately { inputMethodEntryCached })

        customBackground.imageDrawable = theme.backgroundDrawable(keyBorder)

        keyboardView = constraintLayout {
            id = View.generateViewId()
            // allow MotionEvent to be delivered to keyboard while pressing on padding views.
            // although it should be default for apps targeting Honeycomb (3.0, API 11) and higher,
            // but it's not the case on some devices ... just set it here
            isMotionEventSplittingEnabled = true
            add(customBackground, lParams {
                centerVertically()
                centerHorizontally()
            })
            // Ifboard inline translation panel sits above the toolbar
            add(translatePanel.root, lParams(matchParent, wrapContent) {
                topOfParent()
                centerHorizontally()
            })
            add(kawaiiBar.view, lParams(matchParent, currentBarHeightPx()) {
                below(translatePanel.root)
                centerHorizontally()
            })
            // Ifboard inline voice bar overlays the toolbar, keys stay usable
            add(voiceBar.root, lParams(matchParent, currentBarHeightPx()) {
                topToTopOf(kawaiiBar.view)
                centerHorizontally()
            })
            add(topPaddingSpace, lParams(matchParent, currentTopPaddingPx()) {
                below(kawaiiBar.view)
                centerHorizontally()
            })
            add(leftPaddingSpace, lParams {
                below(topPaddingSpace)
                startOfParent()
                bottomOfParent()
            })
            add(rightPaddingSpace, lParams {
                below(topPaddingSpace)
                endOfParent()
                bottomOfParent()
            })
            add(windowManager.view, lParams {
                below(topPaddingSpace)
                above(bottomPaddingSpace)
                /**
                 * set start and end constrain in [updateKeyboardSize]
                 */
            })
            add(bottomPaddingSpace, lParams {
                startToEndOf(leftPaddingSpace)
                endToStartOf(rightPaddingSpace)
                bottomOfParent()
            })
            add(floatingHandleBar, lParams(matchParent, dp(FLOATING_HANDLE_HEIGHT_DP)) {
                startOfParent()
                endOfParent()
                bottomOfParent()
            })
            add(oneHandedPanel, lParams(dp(56), 0) {
                startOfParent()
                below(topPaddingSpace)
                bottomOfParent()
            })
        }

        keyboardView.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (!isFloating) return@addOnLayoutChangeListener
            if (l == oldL && t == oldT && r == oldR && b == oldB) return@addOnLayoutChangeListener
            Glass.invalidateBlur(keyboardView)
            if (preedit.ui.root.isShown) {
                Glass.invalidateBlur(preedit.ui.root)
            }
            if (!isDraggingFloating) {
                (keyboardView.layoutParams as? LayoutParams)?.let { lp ->
                    val (cx, cy) = clampFloatingPosition(lp.leftMargin, lp.bottomMargin)
                    if (cx != lp.leftMargin || cy != lp.bottomMargin) {
                        keyboardView.post {
                            if (isFloating && !isDraggingFloating && keyboardView.isAttachedToWindow) {
                                applyFloatingMargins(cx, cy)
                                invalidateKeyBounds(keyboardView)
                            }
                        }
                    }
                }
            }
        }

        windowManager.onWindowAttachedListener = { applyBottomInsetMode(it) }

        add(preedit.ui.root, lParams(wrapContent, wrapContent) {
            above(keyboardView)
            startToStartOf(keyboardView)
            endToEndOf(keyboardView)
            constrainedWidth = true
            horizontalBias = 0f
        })
        add(keyboardView, lParams(matchParent, wrapContent) {
            centerHorizontally()
            bottomOfParent()
        })
        add(popup.root, lParams(matchParent, matchParent) {
            centerVertically()
            centerHorizontally()
        })

        updateKeyboardSize()

        keyboardPrefs.registerOnChangeListener(onKeyboardSizeChangeListener)
        advancedPrefs.registerOnChangeListener(onKeyboardSizeChangeListener)
        floatingKeyboardPref.registerOnChangeListener(onFloatingChangedListener)
        oneHandedPref.registerOnChangeListener(onOneHandedChangedListener)
    }

    private var navBarBottomInsetPx = 0

    private fun bottomAreaInsetPx() = keyboardBottomPaddingPx + navBarBottomInsetPx

    private fun applyBottomInsetMode(window: InputWindow? = windowManager.attachedWindow) {
        if (windowManager.view.layoutParams !is LayoutParams ||
            bottomPaddingSpace.layoutParams !is LayoutParams
        ) {
            return
        }
        if (isFloating) {
            floatingHandleBar.visibility = VISIBLE
            bottomPaddingSpace.visibility = GONE
            windowManager.view.updateLayoutParams<LayoutParams> {
                bottomToBottom = unset
                bottomToTop = unset
                above(floatingHandleBar)
                height = floatingKeyboardHeightPx
            }
            if (window?.extendBehindNavBar == true) {
                window.onBottomInsetChanged(0)
            }
            return
        }
        floatingHandleBar.visibility = GONE
        val edgeToEdge = window?.extendBehindNavBar == true
        val bottomBand = bottomAreaInsetPx()
        if (edgeToEdge) {
            bottomPaddingSpace.visibility = GONE
            windowManager.view.updateLayoutParams<LayoutParams> {
                bottomToTop = unset
                bottomOfParent()
                height = keyboardHeightPx + bottomBand
            }
            window.onBottomInsetChanged(bottomBand)
        } else {
            bottomPaddingSpace.visibility = VISIBLE
            bottomPaddingSpace.updateLayoutParams<LayoutParams> {
                height = keyboardBottomPaddingPx
                bottomMargin = navBarBottomInsetPx
            }
            windowManager.view.updateLayoutParams<LayoutParams> {
                bottomToBottom = unset
                bottomToTop = unset
                above(bottomPaddingSpace)
                height = keyboardHeightPx
            }
        }
    }

    private fun currentSidePaddingPx(floating: Boolean = isFloating): Int =
        if (floating) {
            KeyboardLayoutMetrics.computeFloatingSidePaddingPx(dp(keyboardSidePadding.getValue()), dp(5), dp(7))
        } else {
            keyboardSidePaddingPx
        }

    private fun currentBarHeightPx(floating: Boolean = isFloating): Int =
        dp(KeyboardLayoutMetrics.barHeightDp(isLandscape && !floating))

    private fun currentTopPaddingPx(floating: Boolean = isFloating): Int {
        if (isLandscape && !floating) return 0
        val sidePadding = currentSidePaddingPx(floating)
        val hostWidthPx = if (floating) floatingWidthPx else availableWidthPx
        val density = resources.displayMetrics.density
        val containerWidthDp = (hostWidthPx - 2 * sidePadding).coerceAtLeast(0) / density
        val prefs = org.fcitx.fcitx5.android.data.theme.ThemeManager.prefs
        val effectiveMetrics = KeyboardLayoutMetrics.resolveKeyMetricsDp(
            containerWidthDp = containerWidthDp,
            landscape = false,
            rowCount = 4,
            prefHMarginDp = prefs.keyHorizontalMargin.getValue().toFloat(),
            prefVMarginDp = prefs.keyVerticalMargin.getValue().toFloat(),
            prefRadiusDp = prefs.keyRadius.getValue().toFloat()
        )
        val topDp = KeyboardLayoutMetrics.topPaddingDp(false, effectiveMetrics.vMarginDp)
        return Math.round(topDp * density)
    }

    private fun updateKeyboardSize() {
        applyBottomInsetMode()
        val floating = isFloating
        val sidePadding = currentSidePaddingPx(floating)
        val oneHanded = oneHandedSide
        val leftPad = if (oneHanded == "right") oneHandedGapPx() else sidePadding
        val rightPad = if (oneHanded == "left") oneHandedGapPx() else sidePadding
        val barHeightPx = currentBarHeightPx(floating)
        kawaiiBar.view.layoutParams?.let { lp ->
            if (lp.height != barHeightPx) {
                lp.height = barHeightPx
                kawaiiBar.view.layoutParams = lp
            }
        }
        voiceBar.root.layoutParams?.let { lp ->
            if (lp.height != barHeightPx) {
                lp.height = barHeightPx
                voiceBar.root.layoutParams = lp
            }
        }
        val topPaddingPx = currentTopPaddingPx(floating)
        topPaddingSpace.layoutParams?.let { lp ->
            if (lp.height != topPaddingPx) {
                lp.height = topPaddingPx
                topPaddingSpace.layoutParams = lp
            }
        }
        if (leftPad == 0 && rightPad == 0) {
            // hide side padding space views when unnecessary
            leftPaddingSpace.visibility = GONE
            rightPaddingSpace.visibility = GONE
            windowManager.view.updateLayoutParams<LayoutParams> {
                startToEnd = unset
                endToStart = unset
                startOfParent()
                endOfParent()
            }
        } else {
            leftPaddingSpace.visibility = VISIBLE
            rightPaddingSpace.visibility = VISIBLE
            leftPaddingSpace.updateLayoutParams {
                width = leftPad
            }
            rightPaddingSpace.updateLayoutParams {
                width = rightPad
            }
            windowManager.view.updateLayoutParams<LayoutParams> {
                startToStart = unset
                endToEnd = unset
                startToEndOf(leftPaddingSpace)
                endToStartOf(rightPaddingSpace)
            }
        }
        // 单手模式下菜单栏也跟着键盘缩到同一侧（和 Gboard 一样）
        kawaiiBar.view.setPadding(leftPad, 0, rightPad, 0)
        applyOneHandedPanel(oneHanded, leftPad, rightPad)

        if (keyboardView.layoutParams is LayoutParams && preedit.ui.root.layoutParams is LayoutParams) {
            if (floating) {
                val targetW = floatingWidthPx
                val (nx, ny) = currentClampedFloatingPosition(targetW)
                keyboardView.updateLayoutParams<LayoutParams> {
                    width = targetW
                    endToEnd = unset
                    startOfParent()
                    bottomOfParent()
                    leftMargin = nx
                    bottomMargin = ny
                }
            } else {
                keyboardView.updateLayoutParams<LayoutParams> {
                    width = matchParent
                    startOfParent()
                    endOfParent()
                    bottomOfParent()
                    leftMargin = 0
                    bottomMargin = 0
                }
            }
            val preeditLeftMargin =
                if (floating) maxOf(sidePadding, dp(FLOATING_CORNER_DP.toInt())) else sidePadding
            preedit.ui.root.updateLayoutParams<LayoutParams> {
                width = wrapContent
                constrainedWidth = true
                horizontalBias = 0f
                startToStartOf(keyboardView)
                endToEndOf(keyboardView)
                above(keyboardView)
                leftMargin = preeditLeftMargin
            }
        }
        applyFloatingChrome()
        keyboardView.post { invalidateKeyBounds(keyboardView) }
    }

    private fun applyFloatingChrome() {
        val floating = isFloating
        if (floating) {
            keyboardView.outlineProvider = floatingOutlineProvider
            keyboardView.clipToOutline = true
            keyboardView.elevation = dp(10f)
            keyboardView.foreground = floatingRimDrawable
        } else {
            keyboardView.outlineProvider = ViewOutlineProvider.BACKGROUND
            keyboardView.clipToOutline = false
            keyboardView.elevation = 0f
            keyboardView.foreground = null
        }
        Glass.updateCornerRadius(keyboardView, if (floating) FLOATING_CORNER_DP else 0f)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildFloatingHandleBar(): FrameLayout {
        val gripView = View(context).apply {
            background = GradientDrawable().apply {
                setColor(ColorUtils.setAlphaComponent(theme.keyTextColor, 0x66))
                cornerRadius = dp(2f)
            }
        }
        val dockButton = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                dp(40),
                dp(FLOATING_HANDLE_HEIGHT_DP),
                Gravity.END or Gravity.CENTER_VERTICAL
            ).apply {
                marginEnd = dp(12)
            }
            scaleType = ImageView.ScaleType.CENTER
            setImageDrawable(
                ContextCompat.getDrawable(context, R.drawable.ic_gb_dock_keyboard)?.mutate()?.apply {
                    setTint(ColorUtils.setAlphaComponent(theme.keyTextColor, 0x99))
                }
            )
            contentDescription = context.getString(R.string.dock_keyboard)
            setOnClickListener {
                InputFeedbacks.hapticFeedback(it)
                floatingKeyboardPref.setValue(false)
            }
        }
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var lastTapUpTime = 0L

        return FrameLayout(context).apply {
            id = View.generateViewId()
            visibility = GONE
            addView(
                gripView,
                FrameLayout.LayoutParams(dp(42), dp(4), Gravity.CENTER)
            )
            addView(dockButton)
            setOnTouchListener { v, ev ->
                val lp = keyboardView.layoutParams as? LayoutParams ?: return@setOnTouchListener false
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = ev.rawX
                        downRawY = ev.rawY
                        startX = lp.leftMargin
                        startY = lp.bottomMargin
                        dragging = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - downRawX
                        val dy = downRawY - ev.rawY
                        if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                            dragging = true
                            isDraggingFloating = true
                            popup.dismissAll()
                        }
                        if (dragging) {
                            val (nx, ny) = clampFloatingPosition((startX + dx).toInt(), (startY + dy).toInt())
                            applyFloatingMargins(nx, ny)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (dragging) {
                            isDraggingFloating = false
                            saveFloatingPosition(lp.leftMargin, lp.bottomMargin)
                            invalidateKeyBounds(keyboardView)
                        } else {
                            val now = SystemClock.uptimeMillis()
                            if (now - lastTapUpTime <= DOUBLE_TAP_TIMEOUT_MS) {
                                lastTapUpTime = 0L
                                InputFeedbacks.hapticFeedback(v)
                                resetFloatingPosition()
                            } else {
                                lastTapUpTime = now
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        if (dragging) {
                            isDraggingFloating = false
                            saveFloatingPosition(lp.leftMargin, lp.bottomMargin)
                            invalidateKeyBounds(keyboardView)
                        }
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun estimatedFloatingCardHeightPx(cardW: Int = floatingWidthPx): Int =
        if (keyboardView.height > 0 && keyboardView.width == cardW) {
            keyboardView.height
        } else {
            floatingKeyboardHeightPx + currentBarHeightPx(floating = true) + currentTopPaddingPx(floating = true) + dp(FLOATING_HANDLE_HEIGHT_DP)
        }

    private fun clampFloatingPosition(x: Int, y: Int, cardW: Int = floatingWidthPx): Pair<Int, Int> {
        val actualH = estimatedFloatingCardHeightPx(cardW)
        val pad = dp(4)
        val maxX = (availableWidthPx - cardW - pad).coerceAtLeast(pad)
        val minY = maxOf(navSafeBottomInsetPx, pad)
        val topInset = if (isAttachedToWindow) {
            getLocationOnScreen(touchLoc)
            (statusBarTopInsetPx - touchLoc[1]).coerceAtLeast(0)
        } else {
            statusBarTopInsetPx
        }
        val maxY = (availableHeightPx - actualH - topInset - dp(8)).coerceAtLeast(minY)
        return x.coerceIn(pad, maxX) to y.coerceIn(minY, maxY)
    }

    private fun currentClampedFloatingPosition(cardW: Int): Pair<Int, Int> {
        val rawX = floatingXPref.getValue()
        val rawY = floatingYPref.getValue()
        val defaultX = ((availableWidthPx - cardW) / 2).coerceAtLeast(dp(4))
        val defaultY = maxOf(navSafeBottomInsetPx + dp(12), dp(24))
        val targetX = if (rawX < 0) defaultX else rawX
        val targetY = if (rawY < 0) defaultY else rawY
        return clampFloatingPosition(targetX, targetY, cardW)
    }

    private fun applyFloatingMargins(x: Int, y: Int) {
        val lp = keyboardView.layoutParams as? LayoutParams ?: return
        if (lp.leftMargin != x || lp.bottomMargin != y) {
            lp.leftMargin = x
            lp.bottomMargin = y
            keyboardView.layoutParams = lp
            Glass.invalidateBlur(keyboardView)
            if (preedit.ui.root.isShown) {
                Glass.invalidateBlur(preedit.ui.root)
            }
        }
    }

    private fun saveFloatingPosition(x: Int, y: Int) {
        floatingXPref.setValue(x)
        floatingYPref.setValue(y)
    }

    private fun resetFloatingPosition() {
        val cardW = floatingWidthPx
        val defaultX = ((availableWidthPx - cardW) / 2).coerceAtLeast(dp(4))
        val defaultY = maxOf(navSafeBottomInsetPx + dp(12), dp(24))
        val (nx, ny) = clampFloatingPosition(defaultX, defaultY, cardW)
        applyFloatingMargins(nx, ny)
        saveFloatingPosition(nx, ny)
        invalidateKeyBounds(keyboardView)
    }

    private fun invalidateKeyBounds(view: View) {
        if (view is KeyView) {
            view.invalidateBounds()
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                invalidateKeyBounds(view.getChildAt(i))
            }
        }
    }

    private val touchLoc = IntArray(2)

    fun collectTouchableRegions(region: Region) {
        if (keyboardView.isShown && keyboardView.width > 0 && keyboardView.height > 0) {
            keyboardView.getLocationInWindow(touchLoc)
            region.op(
                touchLoc[0],
                touchLoc[1],
                touchLoc[0] + keyboardView.width,
                touchLoc[1] + keyboardView.height,
                Region.Op.UNION
            )
        }
        val preeditRoot = preedit.ui.root
        if (preeditRoot.isShown && preeditRoot.width > 0 && preeditRoot.height > 0) {
            preeditRoot.getLocationInWindow(touchLoc)
            region.op(
                touchLoc[0],
                touchLoc[1],
                touchLoc[0] + preeditRoot.width,
                touchLoc[1] + preeditRoot.height,
                Region.Op.UNION
            )
        }
        popup.collectTouchableRegions(region)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && (w != lastParentW || h != lastParentH)) {
            lastParentW = w
            lastParentH = h
            post { if (isAttachedToWindow) updateKeyboardSize() }
        }
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        navBarBottomInsetPx = getNavBarBottomInset(insets)
        val compat = WindowInsetsCompat.toWindowInsetsCompat(insets)
        val sysBars = compat.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val mandatory = compat.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
        statusBarTopInsetPx = sysBars.top
        navSafeBottomInsetPx = maxOf(sysBars.bottom, mandatory.bottom)
        if (isFloating) {
            updateKeyboardSize()
        } else {
            applyBottomInsetMode()
        }
        return insets
    }

    /**
     * called when [InputView] is about to show, or restart
     */
    fun startInput(info: EditorInfo, capFlags: CapabilityFlags, restarting: Boolean = false) {
        broadcaster.onStartInput(info, capFlags)
        returnKeyDrawable.updateDrawableOnEditorInfo(info)
        if (focusChangeResetKeyboard || !restarting) {
            windowManager.attachWindow(KeyboardWindow)
        }
    }

    override fun onStartHandleFcitxEvent() {
        val inputPanelData = fcitx.runImmediately { inputPanelCached }
        val inputMethodEntry = fcitx.runImmediately { inputMethodEntryCached }
        val statusAreaActions = fcitx.runImmediately { statusAreaActionsCached }
        arrayOf(
            FcitxEvent.InputPanelEvent(inputPanelData),
            FcitxEvent.IMChangeEvent(inputMethodEntry),
            FcitxEvent.StatusAreaEvent(
                FcitxEvent.StatusAreaEvent.Data(statusAreaActions, inputMethodEntry)
            )
        ).forEach { handleFcitxEvent(it) }
    }

    override fun handleFcitxEvent(it: FcitxEvent<*>) {
        when (it) {
            is FcitxEvent.CandidateListEvent -> {
                broadcaster.onCandidateUpdate(it.data)
            }
            is FcitxEvent.ClientPreeditEvent -> {
                preeditEmptyState.updatePreeditEmptyState(clientPreedit = it.data)
                broadcaster.onClientPreeditUpdate(it.data)
            }
            is FcitxEvent.InputPanelEvent -> {
                preeditEmptyState.updatePreeditEmptyState(preedit = it.data.preedit)
                broadcaster.onInputPanelUpdate(it.data)
            }
            is FcitxEvent.IMChangeEvent -> {
                broadcaster.onImeUpdate(it.data)
                // 语音输入中切换键盘语言：按新语言重启识别
                if (voiceBarLazy.isInitialized() && voiceBar.active) post { voiceBar.onLanguageChanged() }
            }
            is FcitxEvent.StatusAreaEvent -> {
                punctuation.updatePunctuationMapping(it.data.actions)
                org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.cacheRimeSchemasFromActions(it.data.actions)
                broadcaster.onStatusAreaUpdate(it.data.actions)
            }
            else -> {}
        }
    }

    fun updateSelection(start: Int, end: Int) {
        broadcaster.onSelectionUpdate(start, end)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun handleInlineSuggestions(response: InlineSuggestionsResponse): Boolean {
        return kawaiiBar.handleInlineSuggestions(response)
    }

    override fun onDetachedFromWindow() {
        floatingKeyboardPref.unregisterOnChangeListener(onFloatingChangedListener)
        oneHandedPref.unregisterOnChangeListener(onOneHandedChangedListener)
        advancedPrefs.unregisterOnChangeListener(onKeyboardSizeChangeListener)
        keyboardPrefs.unregisterOnChangeListener(onKeyboardSizeChangeListener)
        // clear DynamicScope, implies that InputView should not be attached again after detached.
        scope.clear()
        super.onDetachedFromWindow()
    }

}
