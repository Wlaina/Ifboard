/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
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
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import org.fcitx.fcitx5.android.utils.item
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.FormattedText
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.ifboard.predict.NextWords
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.Plate
import org.fcitx.fcitx5.android.data.theme.PlateColor
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.bar.ui.BumpUi
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcaster
import org.fcitx.fcitx5.android.input.broadcast.PreeditEmptyStateComponent
import org.fcitx.fcitx5.android.input.broadcast.PunctuationComponent
import org.fcitx.fcitx5.android.input.broadcast.ReturnKeyDrawableComponent
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fcitx.fcitx5.android.input.clipboard.ClipboardWindow
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.SideInsets
import org.fcitx.fcitx5.android.input.keyboard.KeyView
import org.fcitx.fcitx5.android.input.keyboard.KeyboardLayoutMetrics
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.picker.PickerWindow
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
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingPrefs
import org.fcitx.fcitx5.android.input.handwriting.HandwritingWindow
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

        /** 和拼音对齐时，第一个候选字离候选栏左边多远；和原来格子里居中的位置差不多 */
        private const val CANDIDATE_LEAD_DP = 14

        /** 拼音是小胶囊时离键盘多高 */
        private const val PREEDIT_LIFT_DP = 6

        /** 单独一排数字的高度，占原来按键区的多少；比字母矮一点，和 Gboard 一样 */
        private const val OWN_ROW_SHARE = 0.2f
        private const val FLOATING_SWITCH_ANIM_MS = 280L
        private const val ONE_HANDED_ANIM_MS = 260L
        private const val FLOATING_HANDLE_HEIGHT_DP = 28
        private const val DOUBLE_TAP_TIMEOUT_MS = 280L
        /** 联想出来后没理它，多久收起 */
        private const val PREDICT_STAY_MS = 8000L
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
        applyGlass()
        glassWatcher.start()
        applyFloatingChrome()
        beam?.resume()
        service.updateFloatingWindowState()
    }

    private val preeditCapsule get() = preedit.place == org.fcitx.fcitx5.android.input.preedit.PreeditPlace.Capsule

    /** 和候选对齐的两种样子紧挨着键盘上沿，颜色要和那里一样 */
    private fun preeditTint(alpha: Float) = when (preedit.place) {
        org.fcitx.fcitx5.android.input.preedit.PreeditPlace.Align,
        org.fcitx.fcitx5.android.input.preedit.PreeditPlace.Attached -> Glass.withSheen(preedit.bkgColor, alpha, theme.isDark)
        else -> preedit.bkgColor to alpha
    }

    private fun applyGlass() {
        glass = null
        // 皮肤自带背景图时，玻璃会把图整个盖掉，底板就用图
        if (customBackground.drawable is android.graphics.drawable.BitmapDrawable) return paintBump()
        // Ifboard liquid glass: blur the app behind the keyboard, keep keys opaque
        val cornerDp = if (isFloating) FLOATING_CORNER_DP else 0f
        val topCornerDp = if (!isFloating && rounded) PanelCorners.RADIUS_DP else null
        val alpha = HostAppearance.glassAlpha(theme.backgroundColor)
        if (Glass.applyBackgroundBlur(keyboardView, theme.backgroundColor, alpha, cornerRadiusDp = cornerDp, topCornerRadiusDp = topCornerDp, host = this)) {
            glass = alpha
            customBackground.imageDrawable = Glass.sheen(theme.isDark, theme.backgroundColor)
            updateGlassFoot()
            if (keyBorder) {
                val (preeditColor, preeditAlpha) = preeditTint(alpha)
                Glass.applyBackgroundBlur(
                    preedit.ui.root,
                    preeditColor,
                    preeditAlpha,
                    cornerRadiusDp = if (preeditCapsule) PreeditComponent.CAPSULE_RADIUS_DP else 0f,
                    topCornerRadiusDp = if (preeditCapsule) null else PreeditComponent.CORNER_RADIUS_DP,
                    host = this
                )
            }
        }
        paintBump()
    }

    /** 模糊会把导航条的颜色往上晕开，所以垫得比导航条高出一截 */
    private fun updateGlassFoot() {
        val sheen = customBackground.drawable as? Glass.Sheen ?: return
        sheen.footPx = if (isFloating || navBarBottomInsetPx == 0) 0 else navBarBottomInsetPx + dp(40)
        val sides = rootWindowInsets?.takeIf { !isFloating }?.let {
            WindowInsetsCompat.toWindowInsetsCompat(it)
                .getInsets(WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.navigationBars())
        }
        fun reach(px: Int?) = if (px == null || px <= 0) 0 else px + dp(40)
        sheen.setSides(reach(sides?.left), reach(sides?.right))
    }

    /** 摄像头在哪一侧：-1 左，1 右，0 不在两侧 */
    private var cutoutSide = 0

    /** 横屏翻面时键盘不重建，圆角外面补的颜色要跟着左右对调 */
    private fun watchFlip() {
        val cut = rootWindowInsets?.let { WindowInsetsCompat.toWindowInsetsCompat(it).displayCutout } ?: return
        val side = (cut.safeInsetRight - cut.safeInsetLeft).coerceIn(-1, 1)
        if (side == cutoutSide) return
        if (side == -cutoutSide) {
            cornerPlate?.let { recolorCorners(it.flipped()) }
            HostAppearance.onFlipped()
        }
        cutoutSide = side
    }

    /** 玻璃现在的浓淡；null 表示底板不透明 */
    var glass: Float? = null
        private set
    private var glassAnimator: ValueAnimator? = null

    /** 把玻璃调浓或调淡。只改一个颜色，不重新布局 */
    fun fadeGlassTo(alpha: Float) {
        val from = glass ?: return
        if (kotlin.math.abs(from - alpha) < 0.03f) return
        glass = alpha
        fun tint(a: Float) {
            Glass.retint(keyboardView, theme.backgroundColor, a)
            if (keyBorder) preeditTint(a).let { (c, t) -> Glass.retint(preedit.ui.root, c, t) }
            bump?.takeIf { keyBorder }?.let {
                val (c, t) = Glass.withSheen(preedit.bkgColor, a, theme.isDark)
                it.setTint(Glass.tint(c, t), solid = false)
                Glass.retint(it.body, c, t)
            }
        }
        glassAnimator?.cancel()
        if (AppPrefs.getInstance().advanced.disableAnimation.getValue()) return tint(alpha)
        glassAnimator = ValueAnimator.ofFloat(from, alpha).apply {
            duration = 220
            addUpdateListener { tint(it.animatedValue as Float) }
            start()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                HostAppearance.onTouch(true)
                BorderBeam.touched()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> HostAppearance.onTouch(false)
        }
        return super.dispatchTouchEvent(ev)
    }

    fun boundsOfKeyboard() = Rect(keyboardView.left, keyboardView.top, keyboardView.right, keyboardView.bottom)

    /** 键盘贴着屏幕底部显示时在屏幕上的位置；悬浮或没显示时返回 null */
    fun dockedBoundsOnScreen(): Rect? {
        if (isFloating || !isShown || keyboardView.width == 0) return null
        val at = IntArray(2)
        keyboardView.getLocationOnScreen(at)
        return Rect(at[0], at[1], at[0] + keyboardView.width, at[1] + keyboardView.height)
    }

    /** 流光亮着时边缘的颜色不能信，玻璃要在两排按键中间的缝里量：这里给出缝在屏幕上的高度。没有流光时为 null */
    fun glassSeams(): List<Int>? = if (beam?.showing != true) null
    else if (windowManager.isAttached(keyboardWindow)) keyboardWindow.seamsOnScreen() else emptyList()

    private val glassWatcher = Glass.Watcher(context) { service.onBlurAvailabilityChanged() }

    val translatePanel by lazy {
        org.fcitx.fcitx5.android.input.inline.TranslatePanel(themedContext, theme, service, service.lifecycleScope).apply {
            popupListener = popup.listener
            voiceHost = object : org.fcitx.fcitx5.android.input.inline.TranslateVoiceHost {
                override fun toggle(
                    output: org.fcitx.fcitx5.android.input.inline.VoiceOutput,
                    languageProvider: () -> String
                ) = voiceBar.toggleFor(output, languageProvider)

                override fun startHeld(
                    output: org.fcitx.fcitx5.android.input.inline.VoiceOutput,
                    languageProvider: () -> String
                ) = voiceBar.startHeldFor(output, languageProvider)

                override fun cancel(output: org.fcitx.fcitx5.android.input.inline.VoiceOutput) {
                    if (voiceBarLazy.isInitialized()) voiceBar.cancelIfTargeting(output)
                }

                override fun abort(output: org.fcitx.fcitx5.android.input.inline.VoiceOutput) {
                    if (voiceBarLazy.isInitialized()) voiceBar.abortIfTargeting(output)
                }

                override fun stop(output: org.fcitx.fcitx5.android.input.inline.VoiceOutput) {
                    if (voiceBarLazy.isInitialized()) voiceBar.stopIfTargeting(output)
                }

                override fun onLanguageChanged(output: org.fcitx.fcitx5.android.input.inline.VoiceOutput) {
                    if (voiceBarLazy.isInitialized()) voiceBar.onLanguageChangedIfTargeting(output)
                }
            }
        }
    }

    /** 输入密码时键盘左上角的凸块；选了那种样式、又进了密码框才建 */
    var bump: BumpUi? = null
        private set

    private val inlinePanelsContainer = android.widget.LinearLayout(themedContext).apply {
        id = View.generateViewId()
        orientation = android.widget.LinearLayout.VERTICAL
    }

    private val clipboardSearchPanelLazy = lazy {
        org.fcitx.fcitx5.android.input.clipboard.ClipboardSearchPanel(
            themedContext,
            theme,
            service,
            service.lifecycleScope,
            onReturnToClipboard = {
                windowManager.attachWindow(ClipboardWindow())
            }
        )
    }

    /** 打开剪贴板内联搜索面板，同时切回主键盘以便输入中文/英文 */
    fun openClipboardSearch() {
        if (translatePanel.active) translatePanel.setActive(false)
        val panel = clipboardSearchPanelLazy.value
        if (panel.root.parent == null) {
            inlinePanelsContainer.addView(
                panel.root,
                android.widget.LinearLayout.LayoutParams(matchParent, wrapContent)
            )
        }
        if (!windowManager.isAttached(keyboardWindow)) {
            windowManager.attachWindow(KeyboardWindow)
        }
        panel.open()
    }

    /** 关闭剪贴板内联搜索面板（未创建过时不触发懒加载） */
    fun closeClipboardSearch(returnToClipboard: Boolean = false) {
        if (clipboardSearchPanelLazy.isInitialized()) {
            clipboardSearchPanelLazy.value.close(returnToClipboard)
        }
    }

    private val voiceBarLazy = lazy {
        org.fcitx.fcitx5.android.input.inline.VoiceBar(themedContext, theme, service) {
            val ime = fcitx.runImmediately { inputMethodEntryCached }
            org.fcitx.fcitx5.android.input.voice.voiceLanguageOf(ime.uniqueName)
        }.apply {
            // hide the toolbar underneath completely while listening (the bar may be translucent)
            onActiveChanged = { on ->
                kawaiiBar.view.animate().cancel()
                kawaiiBar.view.animate().alpha(if (on) 0f else 1f).setDuration(150).start()
                kawaiiBar.setCoveredByVoice(on)
            }
        }
    }
    val voiceBar by voiceBarLazy

    /** 手写笔直接在输入框上写字时，候选盖在菜单栏上 */
    private val inkBarLazy = lazy {
        org.fcitx.fcitx5.android.input.handwriting.InkBar(themedContext, theme) { service.pickStylusCandidate(it) }.apply {
            isClickable = true
            // 一开始就藏着，下面才知道要把菜单栏让出来
            isVisible = false
            val bar = this
            keyboardView.apply {
                add(bar, lParams(matchParent, currentBarHeightPx()) {
                    topToTopOf(kawaiiBar.view)
                    centerHorizontally()
                })
            }
            translationY = kawaiiBar.view.translationY
        }
    }

    /** 从手写笔的小工具条点进来 */
    fun openEmoji() = windowManager.attachWindow(PickerWindow.Key.Emoji)

    fun showInkCandidates(list: List<String>) {
        if (list.isEmpty() && !inkBarLazy.isInitialized()) return
        val bar = inkBarLazy.value
        if (list.isNotEmpty()) bar.show(list)
        val on = list.isNotEmpty()
        if (bar.isVisible != on) {
            bar.isVisible = on
            kawaiiBar.view.animate().cancel()
            kawaiiBar.view.alpha = if (on) 0f else 1f
        }
    }

    // ---------------------------------------------------------------- 自动联想

    private val predictBarLazy = lazy {
        org.fcitx.fcitx5.android.input.predict.PredictBar(
            themedContext, theme, ::pickPredicted, ::showPredictMenu
        ) { endPredict() }.apply {
            isVisible = false
            val bar = this
            keyboardView.apply {
                add(bar, lParams(matchParent, currentBarHeightPx()) {
                    topToTopOf(kawaiiBar.view)
                    centerHorizontally()
                })
            }
        }
    }
    private val predicting get() = predictBarLazy.isInitialized() && predictBarLazy.value.isVisible

    /** 联想出来时光标的位置；光标到了别处就收起 */
    private var predictAt = -1
    private var predictSettleBy = 0L
    /** 上一个上屏的词，用来记住常接着打的词。点了别处、删了字就断开 */
    private var lastCommitted = ""
    private var predictAllowed = false
    private val predictLearns get() = !org.fcitx.fcitx5.android.ifboard.DictLearnManager.learningBlocked
    private val predictTimeout = Runnable { endPredict() }

    /** 一个词上屏了：猜下一个。返回 true 表示已由本方法向 DictLearnManager 登记本次上屏 */
    fun onCommitted(text: String): Boolean {
        val previous = lastCommitted
        endPredict()
        if (!predictAllowed || !NextWords.enabled(context) || service.textInterceptor != null) return false
        if (voiceBarLazy.isInitialized() && voiceBar.active) return false
        lastCommitted = text
        val before = textBefore() ?: return false
        val chainPrev = if (previous.isNotEmpty() && before.endsWith(previous + text)) previous else null
        org.fcitx.fcitx5.android.ifboard.DictLearnManager.onRimeCommitted(
            ctx = context,
            text = text,
            nextWordPrev = chainPrev,
            recordNextWord = predictLearns
        )
        predictAfter(text, before)
        return true
    }

    /** 长句子不用全读回来，够查前文和当前分句语境就行 */
    private fun textBefore() = service.currentInputConnection?.getTextBeforeCursor(24, 0)?.toString()

    private fun predictAfter(text: String, before: String) {
        if (!windowManager.isAttached(keyboardWindow)) return
        val list = NextWords.suggest(context, before, text)
        if (list.isEmpty()) return
        val bar = predictBarLazy.value
        bar.show(list)
        bar.translationY = kawaiiBar.view.translationY
        bar.updateLayoutParams<LayoutParams> { height = currentBarHeightPx() }
        predictAt = service.currentInputSelection.start
        predictSettleBy = SystemClock.uptimeMillis() + 300
        if (!bar.isVisible) {
            bar.isVisible = true
            bar.alpha = 0f
            bar.animate().alpha(1f).setDuration(120).start()
        }
        kawaiiBar.view.animate().cancel()
        kawaiiBar.view.alpha = 0f
        // 半天没理它，就把菜单栏还回来
        removeCallbacks(predictTimeout)
        postDelayed(predictTimeout, PREDICT_STAY_MS)
    }

    /** 接着打字：联想让开，但记着上一个词，下个词上屏时好学 */
    private fun hidePredictKeepingWord() {
        val word = lastCommitted
        endPredict()
        lastCommitted = word
    }

    /** 收起联想；没在联想时什么也不做 */
    fun endPredict() {
        lastCommitted = ""
        if (!predicting) return
        removeCallbacks(predictTimeout)
        predictBarLazy.value.run { animate().cancel(); isVisible = false }
        if (!(voiceBarLazy.isInitialized() && voiceBar.active)) kawaiiBar.view.alpha = 1f
    }

    private fun pickPredicted(s: NextWords.Suggestion) {
        endPredict()
        service.commitText(s.word)
        if (s.punctuation) return
        if (predictLearns) NextWords.onPicked(context, s)
        lastCommitted = s.word
        predictAfter(s.word, textBefore() ?: return)
    }

    private fun showPredictMenu(s: NextWords.Suggestion, anchor: View) {
        InputFeedbacks.hapticFeedback(anchor, longPress = true)
        removeCallbacks(predictTimeout)
        KeyboardPopupMenu(service, anchor).apply {
            menu.add(s.word).isEnabled = false
            if (s.learned) menu.item("忘掉这个接法") {
                NextWords.forget(context, s)
                if (!predictBarLazy.value.drop(s)) endPredict()
            }
            menu.item("以后不再显示") {
                NextWords.hide(context, s)
                if (!predictBarLazy.value.drop(s)) endPredict()
            }
            menu.item("关闭自动联想") {
                NextWords.setEnabled(context, false)
                endPredict()
            }
            setOnDismissListener { if (predicting) postDelayed(predictTimeout, PREDICT_STAY_MS) }
            show()
        }
    }

    /** 长按空格、字母键滑动动作、磁贴：和点麦克风按钮一样。密码框里开不了，返回 false */
    fun startVoiceInput() = kawaiiBar.startVoice()

    fun togglePrivate() {
        org.fcitx.fcitx5.android.ifboard.PrivateMode.toggle()
        service.applyPrivacy()
        kawaiiBar.refreshPrivate()
    }

    private val holdVoiceCard by lazy {
        org.fcitx.fcitx5.android.input.inline.HoldVoiceCard(themedContext, theme).also { card ->
            keyboardView.apply {
                add(card, lParams(0, 0) {
                    topToTopOf(windowManager.view)
                    bottomToBottom = windowManager.view.id
                    startToStartOf(windowManager.view)
                    endToEndOf(windowManager.view)
                })
            }
        }
    }

    /** 按住说话。按的是空格时，卡片盖住字母区，空格那一排露着；按的是菜单栏的麦克风时整个盖住 */
    val holdVoice = object : org.fcitx.fcitx5.android.input.inline.HoldVoice {
        override fun start(fromBar: Boolean): Boolean {
            voiceBar.onLevel = { holdVoiceCard.level(it) }
            voiceBar.onHoldEnd = { holdVoiceCard.hide() }
            if (!kawaiiBar.startHeldVoice()) return false
            val h = windowManager.view.height
            holdVoiceCard.updateLayoutParams<LayoutParams> {
                val m = dp(6)
                setMargins(m, m, m, if (fromBar) m else h / 4 + m)
            }
            holdVoiceCard.show()
            return true
        }

        override fun move(above: Float) {
            // 上滑超过半排键算取消，回来一点就恢复，边上不来回跳
            val on = above > if (holdVoiceCard.cancelling) dp(16) else dp(36)
            if (voiceBar.held && holdVoiceCard.setCancelling(on)) InputFeedbacks.hapticFeedback(holdVoiceCard, true)
        }

        override fun end() {
            val cancel = holdVoiceCard.cancelling
            holdVoiceCard.hide()
            voiceBar.release(cancel)
        }
    }

    /** 小米底部功能条上的按键 */
    fun onMiuiBottomBar(function: MiuiBottomBar.Function) {
        when (function) {
            MiuiBottomBar.Function.Clipboard ->
                if (windowManager.isAttached(keyboardWindow)) windowManager.attachWindow(ClipboardWindow())
                else windowManager.attachWindow(KeyboardWindow)
            MiuiBottomBar.Function.Voice -> startVoiceInput()
            MiuiBottomBar.Function.Language ->
                commonKeyActionListener.listener.onKeyAction(KeyAction.LangSwitchAction, KeyActionListener.Source.Keyboard)
            MiuiBottomBar.Function.Layout ->
                commonKeyActionListener.listener.onKeyAction(KeyAction.ShowInputMethodPickerAction, KeyActionListener.Source.Keyboard)
        }
    }

    /** 键盘收起 / 销毁时彻底停止语音识别，释放麦克风（未创建过语音条时不触发懒加载） */
    fun stopInlineVoice() {
        if (voiceBarLazy.isInitialized()) voiceBar.stopForHide()
    }
    private val horizontalCandidate = HorizontalCandidateComponent()
    val keyboardWindow = KeyboardWindow()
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

    private val floatingPrefs = listOf(
        keyboardPrefs.floatingKeyboard, keyboardPrefs.landscapeFloating, AppPrefs.getInstance().internal.landscapeDocked
    )

    /** 悬浮时能透出多少后面的内容；停靠时不透 */
    private val restAlpha: Float
        get() = if (!isFloating) 1f else
            (if (isLandscape) keyboardPrefs.floatingOpacityLandscape else keyboardPrefs.floatingOpacity).getValue() / 100f

    private val onOpacityChangedListener = ManagedPreference.OnChangeListener<Int> { _, _ ->
        keyboardView.alpha = restAlpha
        bump?.alpha = restAlpha
    }

    val isFloating: Boolean
        get() = keyboardPrefs.floatingNow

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
        keyboardPrefs.flushBottom,
        keyboardHeightPercentBase,
    )

    private val isLandscape: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private val availableWidthPx: Int
        get() = if (width > 0) width else resources.displayMetrics.widthPixels

    private val availableHeightPx: Int
        get() = if (height > 0) height else resources.displayMetrics.heightPixels

    /** 输入密码时字母上面单独那一排数字有多高；没有这一排时是 0 */
    val ownRowPx: Int
        get() = if (!kawaiiBar.wantsOwnRow || keyboardWindow.hasSidePad) 0
        else ((if (isFloating) floatingKeysHeightPx else keysHeightPx) * OWN_ROW_SHARE).toInt()

    /** 数字换了放法：键盘的高度、凸块都要重新摆 */
    fun onPasswordRowChanged() {
        keyboardWindow.syncOwnRow()
        updateKeyboardSize()
    }

    private val keyboardHeightPx get() = keysHeightPx + ownRowPx
    private val floatingKeyboardHeightPx get() = floatingKeysHeightPx + ownRowPx

    private val keysHeightPx: Int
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

    private val floatingKeysHeightPx: Int
        get() {
            val portraitHeightPx = keyboardHeightPercentBase.getValue()
                .computeKeyboardHeightPx(context, keyboardHeightPercent.getValue(), landscape = false, fullWidth = false)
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

    // ---------------------------------------------------------------- 拖动调大小

    private var resizeOverlay: KeyboardResize? = null

    /** 在键盘上显示拖柄，拖着改高度和离底部的距离 */
    fun startResize() {
        stopResize()
        popup.dismissAll()
        val landscape = isLandscape && !isFloating
        val base = keyboardHeightPercentBase.getValue()
        val overlay = KeyboardResize(
            context, theme,
            heightPref = if (landscape) keyboardHeightPercentLandscape else keyboardHeightPercent,
            bottomPref = when {
                isFloating -> null
                landscape -> keyboardBottomPaddingLandscape
                else -> keyboardBottomPadding
            },
            heightPx = { base.computeKeyboardHeightPx(context, it, landscape, fullWidth = !isFloating) },
            maxHeightPx = resources.displayMetrics.heightPixels * (if (isLandscape) 65 else 55) / 100,
            onDone = ::stopResize
        )
        resizeOverlay = overlay
        kawaiiBar.onResizingChanged()
        keyboardView.addView(overlay, LayoutParams(0, 0).apply {
            startOfParent()
            endOfParent()
            topOfParent()
            // 不盖到最底下：贴着屏幕边往上拖会被系统当成回桌面
            bottomToBottom = windowManager.view.id
        })
    }

    private fun stopResize() {
        val overlay = resizeOverlay ?: return
        keyboardView.removeView(overlay)
        resizeOverlay = null
        kawaiiBar.onResizingChanged()
    }

    val resizing get() = resizeOverlay != null

    /** 长按忘记/删除候选后的顶部恢复提示条（按需懒加载） */
    private val deleteRestoreBannerLazy = lazy {
        org.fcitx.fcitx5.android.input.candidates.DeleteRestoreBanner(
            themedContext,
            theme,
            onRestore = { item -> restoreDeletedCandidate(item) },
            onDismiss = { updateKeyboardSize() }
        ).also { banner ->
            inlinePanelsContainer.addView(
                banner,
                android.widget.LinearLayout.LayoutParams(matchParent, wrapContent).apply {
                    val m = dp(6)
                    setMargins(m, dp(4), m, dp(2))
                }
            )
        }
    }

    override fun onCandidateDeleted(item: org.fcitx.fcitx5.android.ifboard.DictLearnManager.DeletedCandidate) {
        notifyCandidateDeleted(item)
    }

    fun notifyCandidateDeleted(item: org.fcitx.fcitx5.android.ifboard.DictLearnManager.DeletedCandidate) {
        if (!org.fcitx.fcitx5.android.ifboard.DictLearnManager.deleteRestoreEnabled) return
        deleteRestoreBannerLazy.value.show(item)
        updateKeyboardSize()
    }

    private fun hideDeleteRestoreBanner() {
        if (deleteRestoreBannerLazy.isInitialized() && deleteRestoreBannerLazy.value.isVisible) {
            deleteRestoreBannerLazy.value.hide()
            updateKeyboardSize()
        }
    }

    private fun restoreDeletedCandidate(item: org.fcitx.fcitx5.android.ifboard.DictLearnManager.DeletedCandidate) {
        updateKeyboardSize()
        service.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = org.fcitx.fcitx5.android.ifboard.DictLearnManager.restoreCandidate(context, item)
            if (!ok) return@launch
            if (item.kind != org.fcitx.fcitx5.android.ifboard.DictLearnManager.DeletedKind.RIME_USERDB) {
                org.fcitx.fcitx5.android.ifboard.IfboardSync.requestLightPush(context)
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                when (item.kind) {
                    org.fcitx.fcitx5.android.ifboard.DictLearnManager.DeletedKind.ENGLISH_LEARNED ->
                        horizontalCandidate.refreshAfterRestore()
                    org.fcitx.fcitx5.android.ifboard.DictLearnManager.DeletedKind.RIME_BLOCK,
                    org.fcitx.fcitx5.android.ifboard.DictLearnManager.DeletedKind.RIME_USERDB ->
                        service.notifyRimeLearnSync()
                }
            }
        }
    }

    /** 离开输入框或收起键盘 */
    fun onLeaveField() {
        hideDeleteRestoreBanner()
        kawaiiBar.onLeaveField()
    }

    @Keep
    private val onKeyboardSizeChangeListener = ManagedPreferenceProvider.OnChangeListener { key ->
        if (keyboardSizePrefs.any { it.key == key }) {
            if (key == keyboardPrefs.flushBottom.key) refreshBottomInset()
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
        animateOneHandedChange { updateKeyboardSize() }
        quickActions.notifyEntriesChanged()
    }

    private val disableAnimation by advancedPrefs.disableAnimation

    private var oneHandedAnimator: android.animation.ValueAnimator? = null

    /**
     * 单手模式开 / 关 / 换边。键盘整体的外框不变，变的只是键区和菜单栏的左右边界，
     * 所以不能走 [animateKeyboardFrom]（它要等外框尺寸变化才把键盘重新显示出来）。
     * 这里只重排一次：新布局第一次绘制之前，把内容缩放 / 平移回旧位置，再平滑过渡到新位置。
     */
    private fun animateOneHandedChange(relayout: () -> Unit) {
        // 动画播到一半又切换：从当前看到的位置继续
        val keysFrom = horizontalSpan(windowManager.view, 0, 0)
        val barFrom = horizontalSpan(kawaiiBar.view, kawaiiBar.view.paddingLeft, kawaiiBar.view.paddingRight)
        oneHandedAnimator?.cancel()
        oneHandedAnimator = null
        val bumpFrom = bump?.takeIf { it.isShown }?.let { it.left + it.body.left + it.translationX }
        relayout()
        if (disableAnimation || !keyboardView.isShown || keysFrom == null || barFrom == null) return
        androidx.core.view.OneShotPreDrawListener.add(keyboardView) {
            val keys = windowManager.view
            val bar = kawaiiBar.view
            val keysTo = horizontalSpan(keys, 0, 0) ?: return@add
            val barTo = horizontalSpan(bar, bar.paddingLeft, bar.paddingRight) ?: return@add
            val panel = oneHandedPanel
            val block = bump?.takeIf { bumpFrom != null && it.isShown }
            val blockShift = if (block != null && bumpFrom != null) bumpFrom - block.left - block.body.left else 0f
            fun frame(t: Float) {
                block?.translationX = blockShift * (1f - t)
                block?.invalidate()
                placeSpan(keys, keysFrom, keysTo, 0, t)
                placeSpan(bar, barFrom, barTo, bar.paddingLeft, t)
                panel.alpha = t
                if (block != null) beam?.reshapeLedge()
            }
            frame(0f)
            oneHandedAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = ONE_HANDED_ANIM_MS
                interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { frame(it.animatedValue as Float) }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        // 取消时也会走到这里：恢复原位，随后的重排才能量到真实位置
                        for (v in arrayOf(keys, bar)) {
                            v.scaleX = 1f
                            v.translationX = 0f
                            v.pivotX = v.width / 2f
                        }
                        panel.alpha = 1f
                        block?.translationX = 0f
                        // 动画途中按下的键会缓存缩放中的位置
                        invalidateKeyBounds(keyboardView)
                    }
                })
                start()
            }
        }
    }

    /** 视图内容区（去掉左右内边距）当前看到的左右边界，相对父视图；未布局时为 null */
    private fun horizontalSpan(v: View, padL: Int, padR: Int): FloatArray? {
        if (v.width - padL - padR <= 0) return null
        fun map(x: Float) = v.left + v.translationX + v.pivotX + (x - v.pivotX) * v.scaleX
        return floatArrayOf(map(padL.toFloat()), map((v.width - padR).toFloat()))
    }

    /** 把内容区摆到 [from] → [to] 的 [t] 处（[to] 是布局后的真实位置） */
    private fun placeSpan(v: View, from: FloatArray, to: FloatArray, padL: Int, t: Float) {
        val l = from[0] + (to[0] - from[0]) * t
        val r = from[1] + (to[1] - from[1]) * t
        v.pivotX = padL.toFloat()
        v.scaleX = (r - l) / (to[1] - to[0])
        v.translationX = l - to[0]
    }

    init {
        // 转回竖屏了：没让记住的话，下次横过来又先悬浮
        if (!isLandscape && !keyboardPrefs.landscapeFloatingRemember.getValue()) AppPrefs.getInstance().internal.landscapeDocked.run { if (getValue()) setValue(false) }
    }

    private var shownFloating = keyboardPrefs.floatingNow

    private val onFloatingChangedListener = ManagedPreference.OnChangeListener<Boolean> { _, _ ->
        // 一次停靠可能动两个设置，只在真的变了时排版
        if (shownFloating == isFloating) return@OnChangeListener
        shownFloating = isFloating
        val from = captureKeyboardRect()
        updateKeyboardSize()
        service.updateFloatingWindowState()
        fadeGlassTo(HostAppearance.glassAlpha(theme.backgroundColor))
        keyboardWindow.refreshGlide()
        // 贴回底部不经过磁贴：面板开着时「悬浮键盘」那格也要跟着变
        quickActions.notifyEntriesChanged()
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
        // 凸块没法跟着缩放，等键盘飞到了再出来
        bump?.alpha = 0f
        beam?.reshapeLedge()
        fun showBump() {
            bump?.animate()?.alpha(restAlpha)?.setDuration(120L)?.withEndAction { beam?.reshapeLedge() }?.start()
        }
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
                    if (to == null) { v.alpha = restAlpha; showBump(); return@postOnAnimation }
                    v.pivotX = 0f
                    v.pivotY = 0f
                    v.scaleX = from.width().toFloat() / to.width()
                    v.scaleY = from.height().toFloat() / to.height()
                    v.translationX = (from.left - to.left).toFloat()
                    v.translationY = (from.top - to.top).toFloat()
                    v.alpha = restAlpha
                    v.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                        .setDuration(FLOATING_SWITCH_ANIM_MS)
                        .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
                        .withEndAction { v.pivotX = v.width / 2f; v.pivotY = v.height / 2f; showBump() }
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
                keyboardView.alpha = restAlpha
                showBump()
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

    private val floatingRim by lazy { rimWithGap(floatingRimDrawable) }

    /** 顶上两个角是圆的；用户可以在设置里关掉 */
    private var rounded = wantsRounded()

    private fun wantsRounded() = ThemeManager.prefs.panelCorners.getValue() && !HostAppearance.squareHere

    /** 换了应用，或者给这个应用改了圆角、直角 */
    fun refreshShape() {
        if (rounded == wantsRounded()) return
        rounded = !rounded
        // 键盘没露面时改玻璃的圆角，有的手机会丢掉颜色层、底变黑，所以整块换新的
        if (glass != null) {
            keyboardView.background = null
            applyGlass()
        }
        updateKeyboardSize()
        invalidate()
    }

    private var cornerPlate = ThemeManager.hostLook.plate

    /** 换了输入框：圆角外面的颜色可能不一样，圆角本身不变 */
    fun refreshCorners() {
        cornerPlate = ThemeManager.hostLook.plate
        invalidate()
    }

    /**
     * 露面后看到的颜色和补在圆角外面的不一样：只重画那两小块，不打断打字
     * @return 有没有变
     */
    fun recolorCorners(plate: Plate): Boolean {
        val old = cornerPlate
        cornerPlate = plate
        invalidate()
        return old == null || !PlateColor.near(old.left, plate.left, 1) || !PlateColor.near(old.right, plate.right, 1)
    }

    private val beam by lazy { if (BorderBeam.enabled) BorderBeam(keyboardView, windowManager.view, theme.isDark).also { b -> bump?.let { b.setLedge(it, ::beamLedge) } } else null }

    /** 流光要绕过去的凸块；没有露出来时为 null */
    private fun beamLedge(): BorderBeam.Ledge? {
        // 悬浮、停靠互相切换时凸块先藏起来，键盘自己在缩放移动，光只绕键盘走
        val b = bump?.takeIf { it.isVisible && it.rise > 0f && it.alpha > 0f } ?: return null
        if (keyboardView.scaleX != 1f || keyboardView.scaleY != 1f) return null
        val r = b.visibleBounds(wings = false)
        val x = b.x - keyboardView.x
        val y = b.y - keyboardView.y
        // 只剩一条线那么高，或者还没排好、没和键盘连着
        if (y > -dp(2f) || y + r.bottom < -dp(2f) || r.width() < dp(16)) return null
        val corner = dp(cornerDp(isFloating))
        return BorderBeam.Ledge(x + r.left, y, x + r.right, y + r.bottom, corner, if (corner > 0f) dp(BumpUi.FLARE_DP).toFloat() else 0f, b.flushLeft)
    }

    /** 键盘弹出时边缘走一圈光 */
    fun playBeam() {
        if (keyboardView.isVisible) beam?.play()
    }

    fun stopBeam() {
        beam?.finish()
    }

    private val panelRim by lazy { rimWithGap(PanelCorners.Rim(keyboardView, theme.isDark)) }

    /** 键盘顶角现在多圆；直角是 0 */
    private fun cornerDp(floating: Boolean) = if (floating) FLOATING_CORNER_DP else if (rounded) PanelCorners.RADIUS_DP else 0f

    private var preeditSpot = org.fcitx.fcitx5.android.input.preedit.PreeditSpot(0, null, 0, 0)

    /** 拼音条贴着圆角时和键盘连成一片，中间不画那条亮边 */
    private fun rimWithGap(rim: android.graphics.drawable.Drawable) = PanelCorners.GapRim(rim, { dp(cornerDp(isFloating)) }) {
        val root = preedit.ui.root
        val b = bump
        if (b != null && b.isVisible && b.rise > 0.15f) {
            // 凸块和键盘连成一片，它下面那一段也不画
            val s = b.visibleBounds(wings = false)
            val x = b.x - keyboardView.x
            // 小弧快贴平时已经到了键盘后面，后半截由键盘自己的亮边接上
            val f = if (cornerDp(isFloating) > 0f) dp(BumpUi.FLARE_DP) * 0.6f else 0f
            (x + s.left - if (b.flushLeft) 0f else f)..(x + s.right + f)
        } else if (preeditSpot.shift <= 0 || !root.isVisible) null
        else (root.left - keyboardView.left).toFloat()..(root.right - keyboardView.left).toFloat()
    }

    private val preeditClip = android.graphics.Path()

    /** 不透明时往里压 1dp，免得接缝露底；玻璃叠在一起会多出一条亮线，要正好接上 */
    private fun keyboardShape(out: android.graphics.Path) {
        // 玻璃叠在一起会有一道线，直边要严丝合缝；圆弧的边是半透明的，要多盖一点点，不然后面的页面会漏出一条细线
        val alpha = glass?.takeIf { keyBorder }
        PanelCorners.shape(
            out, keyboardView, dp(cornerDp(isFloating)), if (alpha != null) 0f else dp(1f),
            if (alpha != null) PanelCorners.seamOverlap(alpha) else 0f
        )
    }

    /** 拼音条伸到圆角后面的那一截只补圆角外面的缺口，不能叠到键盘上：玻璃和半透明的键盘会透出来 */
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val behind = preeditSpot.shift > 0 && child === preedit.ui.root
        if (!behind) return super.drawChild(canvas, child, drawingTime)
        keyboardShape(preeditClip)
        val saved = canvas.save()
        @Suppress("DEPRECATION")
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) canvas.clipOutPath(preeditClip)
        else canvas.clipPath(preeditClip, Region.Op.DIFFERENCE)
        return super.drawChild(canvas, child, drawingTime).also { canvas.restoreToCount(saved) }
    }

    private val outsidePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun dispatchDraw(canvas: Canvas) {
        // 有凸块时，圆角外面和凸块旁边是连着的：要么一起补，要么都不补
        val ledge = bump?.takeIf { it.isShown && !isFloating }?.let {
            val h = it.visibleBounds(wings = false).height()
            // 往下沉时应用已经落回来了，跟着凸块一起收
            if (it.risen) h else (keyboardView.y - it.y).toInt().coerceIn(0, h)
        } ?: 0
        val fill = ledge > 0 && HostAppearance.fillGap
        // 有凸块和没凸块时看的不是同一个高度，不能混着用
        val edges = HostAppearance.edges?.takeIf { (it.whole != null) == (ledge > 0) }
        if (fill && keyboardView.isVisible) {
            val plate = cornerPlate ?: HostAppearance.likelyPage(theme.isDark)
            PanelCorners.drawBeside(canvas, keyboardView, ledge, edges?.whole, plate, outsidePaint)
        }
        if (rounded && !isFloating && keyboardView.isVisible && (ledge == 0 || fill)) {
            edges?.let { PanelCorners.drawOutside(canvas, keyboardView, it, outsidePaint) }
                ?: (cornerPlate ?: HostAppearance.likelyPage(theme.isDark))?.let {
                    PanelCorners.drawOutside(canvas, keyboardView, it.left, it.right, outsidePaint)
                }
        }
        super.dispatchDraw(canvas)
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
    val keyboardView: ViewGroup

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
            // Ifboard inline panels (translation / clipboard search) sit above the toolbar
            inlinePanelsContainer.addView(
                translatePanel.root,
                android.widget.LinearLayout.LayoutParams(matchParent, wrapContent)
            )
            add(inlinePanelsContainer, lParams(matchParent, wrapContent) {
                topOfParent()
                centerHorizontally()
            })
            // 留白放在菜单栏上面：第一排按键自带上边距，这样图标正好在面板上沿和按键中间
            add(topPaddingSpace, lParams(matchParent, currentTopPaddingPx()) {
                below(inlinePanelsContainer)
                centerHorizontally()
            })
            add(kawaiiBar.view, lParams(matchParent, currentBarHeightPx()) {
                below(topPaddingSpace)
                centerHorizontally()
            })
            // Ifboard inline voice bar overlays the toolbar, keys stay usable
            add(voiceBar.root, lParams(matchParent, currentBarHeightPx()) {
                topToTopOf(kawaiiBar.view)
                centerHorizontally()
            })
            add(leftPaddingSpace, lParams {
                below(kawaiiBar.view)
                startOfParent()
                bottomOfParent()
            })
            add(rightPaddingSpace, lParams {
                below(kawaiiBar.view)
                endOfParent()
                bottomOfParent()
            })
            add(windowManager.view, lParams {
                below(kawaiiBar.view)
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
                below(kawaiiBar.view)
                bottomOfParent()
            })
        }

        keyboardView.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (!isFloating) return@addOnLayoutChangeListener
            if (l == oldL && t == oldT && r == oldR && b == oldB) return@addOnLayoutChangeListener
            Glass.invalidateBlur(keyboardView)
            bump?.takeIf { it.isShown }?.let { Glass.invalidateBlur(it.body) }
            if (preedit.ui.root.isShown) {
                Glass.invalidateBlur(preedit.ui.root)
            }
            if (!isDraggingFloating) {
                (keyboardView.layoutParams as? LayoutParams)?.let { lp ->
                    // 以拖好的位置为准：键盘临时变高被挤开后，变回来还回到原处
                    val (cx, cy) = currentClampedFloatingPosition(floatingWidthPx)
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

        windowManager.onWindowAttachedListener = {
            if (it !is KeyboardWindow) endPredict()
            applyBottomInsetMode(it)
            if (it !is KeyboardWindow &&
                it !is org.fcitx.fcitx5.android.input.candidates.expanded.window.BaseExpandedCandidateWindow<*>
            ) {
                closeClipboardSearch()
            }
        }

        preedit.ui.roomWidth = { keyboardView.right - preeditSpot.end - preedit.ui.root.left }
        preedit.onShownChanged = { if (preeditSpot.shift > 0) keyboardView.invalidate() }
        preedit.ui.root.addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
            if (preeditSpot.shift > 0 && (l != oldL || r != oldR)) keyboardView.invalidate()
        }
        preedit.onTap = ::editPreedit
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
        floatingPrefs.forEach { it.registerOnChangeListener(onFloatingChangedListener) }
        listOf(keyboardPrefs.floatingOpacity, keyboardPrefs.floatingOpacityLandscape)
            .forEach { it.registerOnChangeListener(onOpacityChangedListener) }
        oneHandedPref.registerOnChangeListener(onOneHandedChangedListener)
    }

    private var navBarBottomInsetPx = 0

    /** 系统的底部按钮要等窗口显示后才摆好：显示后再算一次 */
    fun refreshBottomInset() {
        if (isFloating) return
        val now = getNavBarBottomInset(rootWindowInsets ?: return)
        if (now == navBarBottomInsetPx) return
        navBarBottomInsetPx = now
        applyBottomInsetMode()
    }

    private fun bottomAreaInsetPx() = keyboardBottomPaddingPx + navBarBottomInsetPx

    private fun applyBottomInsetMode(window: InputWindow? = windowManager.attachedWindow) {
        if (windowManager.view.layoutParams !is LayoutParams ||
            bottomPaddingSpace.layoutParams !is LayoutParams
        ) {
            return
        }
        updateGlassFoot()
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
        // 小米的底部条上有按钮，列表不能铺到它下面
        val edgeToEdge = window?.extendBehindNavBar == true && MiuiBottomBar.height == 0
        val bottomBand = bottomAreaInsetPx()
        if (edgeToEdge && window != null) {
            bottomPaddingSpace.visibility = GONE
            windowManager.view.updateLayoutParams<LayoutParams> {
                bottomToTop = unset
                bottomOfParent()
                height = keyboardHeightPx + bottomBand
            }
            window.onBottomInsetChanged(bottomBand)
        } else {
            if (window?.extendBehindNavBar == true) window.onBottomInsetChanged(0)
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

    private fun currentTopPaddingPx(floating: Boolean = isFloating): Int =
        Math.round(dp(KeyboardLayoutMetrics.topPaddingDp(isLandscape && !floating, portraitVMarginDp(floating))))

    /** 竖屏（或悬浮）时按键实际用的上下边距 */
    private fun portraitVMarginDp(floating: Boolean): Float {
        val sidePadding = currentSidePaddingPx(floating)
        val hostWidthPx = if (floating) floatingWidthPx else availableWidthPx
        val density = resources.displayMetrics.density
        val containerWidthDp = (hostWidthPx - 2 * sidePadding).coerceAtLeast(0) / density
        val prefs = org.fcitx.fcitx5.android.data.theme.ThemeManager.prefs
        return KeyboardLayoutMetrics.resolveKeyMetricsDp(
            containerWidthDp = containerWidthDp,
            landscape = false,
            rowCount = 4,
            prefHMarginDp = prefs.keyHorizontalMargin.getValue().toFloat(),
            prefVMarginDp = prefs.keyVerticalMargin.getValue().toFloat(),
            prefRadiusDp = prefs.letterKeyRadiusDp().toFloat()
        ).vMarginDp
    }

    private var barInsets = SideInsets.NONE
    private var keysInsets = SideInsets.NONE

    /** 菜单栏和按键区左右各要让开多少。底板始终铺满，不留空白 */
    private fun measureSideInsets() {
        barInsets = SideInsets.NONE
        keysInsets = SideInsets.NONE
        if (isFloating || width == 0 || height == 0) return
        val insets = WindowInsetsCompat.toWindowInsetsCompat(rootWindowInsets ?: return)
        val at = IntArray(2)
        getLocationInWindow(at)
        val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
        val nav = SideInsets(
            (navBars.left - at[0]).coerceAtLeast(0),
            (navBars.right - (rootView.width - at[0] - width)).coerceAtLeast(0)
        )
        val holes = insets.displayCutout?.boundingRects.orEmpty().map {
            SideInsets.Hole(it.left - at[0], it.top - at[1], it.right - at[0], it.bottom - at[1])
        }
        val keysTop = height - bottomAreaInsetPx() - keyboardHeightPx
        val barTop = keysTop - currentTopPaddingPx() - currentBarHeightPx()
        barInsets = SideInsets.of(holes, barTop, keysTop, width, nav)
        keysInsets = SideInsets.of(holes, keysTop, height, width, nav)
    }

    /** 挖孔或系统按钮换了边：只在真变了时才重排 */
    private fun refreshSideInsets() {
        val bar = barInsets
        val keys = keysInsets
        measureSideInsets()
        updateGlassFoot()
        watchFlip()
        if (bar != barInsets || keys != keysInsets) updateKeyboardSize()
    }

    private fun updateKeyboardSize() {
        // 转屏、悬浮以后，单独一排可能放不下了
        if (kawaiiBar.settlePasswordRow()) keyboardWindow.syncOwnRow()
        else if (ownRowPx > 0) keyboardWindow.syncOwnRow()
        applyBottomInsetMode()
        measureSideInsets()
        val floating = isFloating
        val sidePadding = currentSidePaddingPx(floating)
        val oneHanded = oneHandedSide
        val leftBase = if (oneHanded == "right") oneHandedGapPx() else sidePadding
        val rightBase = if (oneHanded == "left") oneHandedGapPx() else sidePadding
        val leftPad = leftBase + keysInsets.left
        val rightPad = rightBase + keysInsets.right
        val barHeightPx = currentBarHeightPx(floating)
        kawaiiBar.view.layoutParams?.let { lp ->
            if (lp.height != barHeightPx) {
                lp.height = barHeightPx
                kawaiiBar.view.layoutParams = lp
            }
        }
        voiceBar.root.layoutParams?.let { lp ->
            lp as MarginLayoutParams
            // 和菜单栏一样宽（单手模式缩到一侧）；让开摄像头的那一截不算进去，字才在正中间
            val left = leftBase + barInsets.left
            val right = rightBase + barInsets.right
            if (lp.height != barHeightPx || lp.leftMargin != left || lp.rightMargin != right) {
                lp.height = barHeightPx
                lp.leftMargin = left
                lp.rightMargin = right
                voiceBar.root.layoutParams = lp
            }
            voiceBar.setCenterShift((barInsets.right - barInsets.left) / 2)
        }
        val topPaddingPx = currentTopPaddingPx(floating)
        topPaddingSpace.layoutParams?.let { lp ->
            if (lp.height != topPaddingPx) {
                lp.height = topPaddingPx
                topPaddingSpace.layoutParams = lp
            }
        }
        val barShift = dp(KeyboardLayoutMetrics.barShiftDp(isLandscape && !floating, portraitVMarginDp(floating)))
        kawaiiBar.view.translationY = barShift
        voiceBar.root.translationY = barShift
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
        kawaiiBar.view.setPadding(leftBase + barInsets.left, 0, rightBase + barInsets.right, 0)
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
                    setFloatingMargins(nx, ny)
                }
            } else {
                keyboardView.updateLayoutParams<LayoutParams> {
                    width = matchParent
                    startOfParent()
                    endOfParent()
                    bottomOfParent()
                    setFloatingMargins(0, 0)
                }
            }
            preeditSpot = preedit.place.spot(
                corner = dp(cornerDp(floating).toInt()),
                side = sidePadding,
                barLeft = leftBase + barInsets.left,
                pad = dp(preedit.place.padDp),
                lead = dp(CANDIDATE_LEAD_DP),
                lift = dp(PREEDIT_LIFT_DP)
            )
            preedit.shift(preeditSpot.shift)
            horizontalCandidate.lead = preeditSpot.lead
            preedit.ui.root.updateLayoutParams<LayoutParams> {
                width = wrapContent
                constrainedWidth = true
                horizontalBias = 0f
                startToStartOf(keyboardView, preeditSpot.margin) // 它会写 marginStart，另设 leftMargin 会被盖掉
                endToEndOf(keyboardView, preeditSpot.end)
                above(keyboardView)
            }
        }
        placeBump(leftBase + barInsets.left, topPaddingPx, barHeightPx, barShift)
        applyFloatingChrome()
        keyboardView.post { invalidateKeyBounds(keyboardView) }
    }

    // ---------------------------------------------------------------- 键盘左上角的凸块

    /** 输入密码、又选了这种样式才建；排在键盘前面，沉下去时就到了键盘后面 */
    fun requireBump() = bump ?: BumpUi(themedContext, theme).also {
        it.id = View.generateViewId()
        bump = it
        it.keyboardShape = ::keyboardShape
        it.onShapeChanged = {
            beam?.reshapeLedge()
            // 旁边补的颜色跟着它升降
            invalidate()
            if (rounded || isFloating) keyboardView.invalidate()
            // 按键没有边框时，菜单栏上面那条留白和菜单栏颜色不一样，会在凸块下面留一道缝
            if (!keyBorder) topPaddingSpace.run {
                setBackgroundColor(if (it.rise > 0f) theme.barColor else Color.TRANSPARENT)
                // 菜单栏往下让了一点，也要盖到
                pivotY = 0f
                scaleY = if (height > 0) (height + kawaiiBar.view.translationY) / height else 1f
            }
        }
        addView(it, indexOfChild(keyboardView), LayoutParams(0, 1).apply {
            startToStartOf(keyboardView)
            endToEndOf(keyboardView)
            above(keyboardView)
        })
        beam?.setLedge(it, ::beamLedge)
        paintBump()
    }

    /** @param barLeft 菜单栏从键盘左边多远开始 */
    private fun placeBump(barLeft: Int, topPadding: Int, bar: Int, barShift: Float) {
        val b = bump ?: return
        val corner = dp(cornerDp(isFloating))
        // 菜单栏贴着左边就和键盘的左边连成一条线；单手靠右时跟着菜单栏走
        val flare = if (corner > 0f) dp(BumpUi.FLARE_DP) else 0
        val flush = barLeft <= maxOf(corner, dp(24f)) + flare
        val margin = if (flush) 0 else barLeft - flare
        val tuck = org.fcitx.fcitx5.android.input.preedit.PreeditPlace.arcDepth(corner.toInt(), margin)
        val total = if (isFloating) floatingWidthPx else availableWidthPx
        b.updateLayoutParams<LayoutParams> {
            height = b.heightFor(bar, tuck)
            startToStartOf(keyboardView, margin)
        }
        b.place(
            corner = corner,
            flush = flush,
            menuPad = if (flush) barLeft else 0,
            tuck = tuck,
            maxBody = total - margin - (if (flush) 0 else flare) - corner.toInt() - dp(BumpUi.FLARE_DP + BumpUi.RIGHT_ROOM_DP),
            bar = bar,
            drop = {
                // 翻译、剪贴板搜索开着时，菜单栏上面还多一块
                val panels = (0 until inlinePanelsContainer.childCount).any { inlinePanelsContainer.getChildAt(it).isVisible }
                (bar + topPadding + barShift).toInt() + if (panels) inlinePanelsContainer.height else 0
            }
        )
        paintBump()
    }

    /** 图片皮肤最上面靠左那一带的平均颜色，凸块接在它上面才不突兀；没有图片时是 null */
    private fun pictureTop(): Int? {
        val bitmap = (customBackground.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return null
        val bright = ((theme as? Theme.Custom)?.backgroundImage?.brightness ?: 100) / 100f
        val sum = IntArray(3)
        for (i in 0 until 16) for (j in 0 until 4) {
            val c = bitmap.getPixel(bitmap.width * i / 24, bitmap.height * j / 32)
            sum[0] += Color.red(c)
            sum[1] += Color.green(c)
            sum[2] += Color.blue(c)
        }
        fun mean(k: Int) = (sum[k] / 64f * bright).toInt().coerceIn(0, 255)
        return Color.rgb(mean(0), mean(1), mean(2))
    }

    private fun paintBump() {
        val b = bump ?: return
        val corner = cornerDp(isFloating)
        val alpha = glass
        // 和菜单栏同一个颜色
        val panel = pictureTop() ?: theme.backgroundColor
        // 图片皮肤的菜单栏是半透明的，直接用会变成纯黑
        val base = if (keyBorder) theme.topColor(true) ?: panel else PlateColor.over(theme.barColor, panel)
        val glassy = alpha != null && keyBorder && b.isAttachedToWindow && run {
            val (color, tint) = Glass.withSheen(theme.backgroundColor, alpha, theme.isDark)
            Glass.applyBackgroundBlur(b.body, color, tint, topCornerRadiusDp = corner, host = this)
                .also { if (it) b.setTint(Glass.tint(color, tint), solid = false) }
        }
        if (!glassy) b.setTint(base, solid = true)
        b.setRim(
            when {
                corner == 0f -> Color.TRANSPARENT
                isFloating -> if (theme.isDark) 0x38ffffff else 0x26000000
                theme.isDark -> 0x24ffffff
                else -> 0x99ffffff.toInt()
            }
        )
        b.alpha = restAlpha
        // 和键盘抬得一样高，键盘的影子才不会压在它上面
        b.elevation = if (isFloating) dp(10f) else 0f
    }

    /** 凸块占掉的那一截也算键盘的高度，应用会把输入框再往上挪，不会被它盖住 */
    val bumpRoomPx: Int get() = bump?.takeIf { it.isShown && it.risen && !isFloating }?.visibleBounds(wings = false)?.height() ?: 0

    /** 凸块正在升起来或沉下去 */
    val bumpMoving: Boolean get() = bump?.let { it.isShown && it.rise != (if (it.risen) 1f else 0f) } == true

    /** 从这里往右是凸块旁边露出来的地方 */
    fun bumpRightOnScreen(): Int? {
        val b = bump?.takeIf { it.isShown } ?: return null
        val at = IntArray(2)
        b.getLocationOnScreen(at)
        return at[0] + b.visibleBounds(wings = true).right
    }

    private fun applyFloatingChrome() {
        val floating = isFloating
        keyboardView.alpha = restAlpha
        // 悬浮时键盘抬高了一层，长按的小窗和按键气泡也要跟着抬，不然会被键盘盖住
        popup.root.elevation = if (floating) dp(10f) else 0f
        if (floating) {
            keyboardView.outlineProvider = floatingOutlineProvider
            keyboardView.clipToOutline = true
            keyboardView.elevation = dp(10f)
            keyboardView.foreground = floatingRim
        } else if (rounded) {
            keyboardView.outlineProvider = PanelCorners.TopOutline
            keyboardView.clipToOutline = true
            keyboardView.elevation = 0f
            keyboardView.foreground = panelRim
        } else {
            keyboardView.outlineProvider = ViewOutlineProvider.BACKGROUND
            keyboardView.clipToOutline = false
            keyboardView.elevation = 0f
            keyboardView.foreground = null
        }
        Glass.updateCornerRadius(
            keyboardView,
            if (floating) FLOATING_CORNER_DP else 0f,
            if (floating || !rounded) null else PanelCorners.RADIUS_DP
        )
        // 光贴着键盘真实的边走：圆角就走圆的，直角就走直的
        beam?.setCorners(dp(cornerDp(floating)), floating)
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
                keyboardPrefs.setFloating(false)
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
        // 拖到最上面时给凸块留出地方
        val actualH = estimatedFloatingCardHeightPx(cardW) + (bump?.takeIf { it.risen }?.let { it.visibleBounds(wings = false).height() } ?: 0)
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

    /** 仅刷新独立拼音栏里的视觉光标，不动宿主输入框 */
    fun updatePanelPreeditCursor(preeditText: String, cursor: Int) {
        preedit.updateCursor(preeditText, cursor)
    }

    /** 点了拼音的第 [offset] 个字符：九键/14/18 键换这个音节的拼法，别的键盘先在独立拼音栏停放光标保持整串候选 */
    fun editPreedit(offset: Int, preeditText: String) {
        if (editPreeditT9(offset, preeditText)) return
        service.tapPanelPreedit(offset, preeditText)
    }

    /** 九键/14/18 键下点拼音：选中对应音节并在左侧列出其他拼法；不是这类键盘时返回 false */
    fun editPreeditT9(offset: Int, preeditText: String): Boolean {
        val t9 = keyboardWindow.syllablePickerKeyboard ?: return false
        if (!service.inlinePreedit()) service.clearPanelPreeditDeferred()
        val syllable = org.fcitx.fcitx5.android.input.preedit.PreeditEdit.syllableAt(preeditText, offset)
        t9.onEditingChanged = { s -> preedit.ui.mark(s?.let { it.start until it.end }) }
        t9.editSyllable(syllable)
        return true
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

    /** startOfParent() 会写 marginStart，重新排版时它盖掉 leftMargin，悬浮键盘就跑回最左边；两个一起写 */
    private fun LayoutParams.setFloatingMargins(x: Int, y: Int) {
        marginStart = x
        leftMargin = x
        bottomMargin = y
    }

    private fun applyFloatingMargins(x: Int, y: Int) {
        val lp = keyboardView.layoutParams as? LayoutParams ?: return
        if (lp.leftMargin != x || lp.bottomMargin != y) {
            lp.setFloatingMargins(x, y)
            keyboardView.layoutParams = lp
            Glass.invalidateBlur(keyboardView)
            bump?.takeIf { it.isShown }?.let { Glass.invalidateBlur(it.body) }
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
        collectPreeditRegion(region)
        popup.collectTouchableRegions(region)
    }

    /** 键盘上面还伸出去一块要能点：拼音，或者密码框的凸块 */
    val preeditShown: Boolean get() = preedit.ui.root.isShown || bump?.isShown == true

    fun collectPreeditRegion(region: Region) {
        bump?.takeIf { it.isShown }?.let {
            it.getLocationInWindow(touchLoc)
            val b = it.touchBounds().apply { offset(touchLoc[0], touchLoc[1]) }
            region.op(b, Region.Op.UNION)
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
            refreshSideInsets()
        }
        return insets
    }

    /**
     * called when [InputView] is about to show, or restart
     */
    fun startInput(info: EditorInfo, capFlags: CapabilityFlags, restarting: Boolean = false) {
        if (!restarting) endPredict()
        predictAllowed = !capFlags.has(CapabilityFlag.Password)
        broadcaster.onStartInput(info, capFlags)
        returnKeyDrawable.updateDrawableOnEditorInfo(info)
        keyboardWindow.refreshLayoutSettings()
        if (focusChangeResetKeyboard || !restarting) {
            if (HandwritingPrefs.shouldStay && !capFlags.has(CapabilityFlag.Password)) {
                if (windowManager.attachedWindow !is HandwritingWindow) windowManager.attachWindow(HandwritingWindow())
            } else windowManager.attachWindow(KeyboardWindow)
        }
        if (KeyboardResize.requested) {
            KeyboardResize.requested = false
            startResize()
        } else if (!restarting) {
            stopResize()
        }
    }

    override fun onStartHandleFcitxEvent() {
        val inputPanelData = fcitx.runImmediately { inputPanelCached }
        val inputMethodEntry = fcitx.runImmediately { inputMethodEntryCached }
        val statusAreaActions = fcitx.runImmediately { statusAreaActionsCached }
        service.syncPanelPreeditIfNeeded(inputPanelData.preedit)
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
            is FcitxEvent.ReadyEvent -> {
                // 引擎中途重启：没打完的拼音和候选已经作废，不清掉会一直停在栏上点不动
                handleFcitxEvent(FcitxEvent.CandidateListEvent(FcitxEvent.CandidateListEvent.Data(0)))
                handleFcitxEvent(FcitxEvent.ClientPreeditEvent(FormattedText.Empty))
                handleFcitxEvent(FcitxEvent.InputPanelEvent(FcitxEvent.InputPanelEvent.Data()))
            }
            is FcitxEvent.CandidateListEvent -> {
                // 又开始打字了，候选要用这块地方
                if (it.data.candidates.isNotEmpty() && predicting) hidePredictKeepingWord()
                broadcaster.onCandidateUpdate(it.data)
            }
            is FcitxEvent.ClientPreeditEvent -> {
                preeditEmptyState.updatePreeditEmptyState(clientPreedit = it.data)
                broadcaster.onClientPreeditUpdate(it.data)
            }
            is FcitxEvent.InputPanelEvent -> {
                if (it.data.preedit.isNotEmpty() && predicting) hidePredictKeepingWord()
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
                org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.cacheRimeSchemasFromActions(
                    it.data.actions,
                    rimeDir = org.fcitx.fcitx5.android.ifboard.WordLearner.rimeDir(context),
                    sharedDir = org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow.defaultSharedRimeDir()
                )
                org.fcitx.fcitx5.android.input.status.PunctSwitch.onStatus(it.data.actions) { id ->
                    fcitx.launchOnReady { f -> f.activateAction(id) }
                }
                broadcaster.onStatusAreaUpdate(it.data.actions)
            }
            else -> {}
        }
    }

    fun updateSelection(start: Int, end: Int) {
        broadcaster.onSelectionUpdate(start, end)
        if (!predicting) return
        // 刚转过屏时键盘不知道光标在哪，自己算的位置不对：刚出联想那一下以系统报的为准
        if (start == end && SystemClock.uptimeMillis() < predictSettleBy) predictAt = start
        if (start != end || start != predictAt) endPredict()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun handleInlineSuggestions(response: InlineSuggestionsResponse): Boolean {
        return kawaiiBar.handleInlineSuggestions(response)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun adoptInlineSuggestions(old: InputView) = kawaiiBar.adoptInlineSuggestions(old.kawaiiBar)

    override fun onDetachedFromWindow() {
        oneHandedAnimator?.cancel()
        glassAnimator?.cancel()
        beam?.stop()
        glassWatcher.stop()
        floatingPrefs.forEach { it.unregisterOnChangeListener(onFloatingChangedListener) }
        listOf(keyboardPrefs.floatingOpacity, keyboardPrefs.floatingOpacityLandscape)
            .forEach { it.unregisterOnChangeListener(onOpacityChangedListener) }
        oneHandedPref.unregisterOnChangeListener(onOneHandedChangedListener)
        advancedPrefs.unregisterOnChangeListener(onKeyboardSizeChangeListener)
        keyboardPrefs.unregisterOnChangeListener(onKeyboardSizeChangeListener)
        // clear DynamicScope, implies that InputView should not be attached again after detached.
        scope.clear()
        super.onDetachedFromWindow()
    }

}
