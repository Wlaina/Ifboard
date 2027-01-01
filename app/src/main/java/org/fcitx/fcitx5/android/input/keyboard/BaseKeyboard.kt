/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.annotation.CallSuper
import androidx.annotation.DrawableRes
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.children
import androidx.core.view.updateLayoutParams
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.KeyStates
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView.GestureType
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView.OnGestureListener
import org.fcitx.fcitx5.android.input.cursor.CursorPad
import org.fcitx.fcitx5.android.input.popup.PopupAction
import org.fcitx.fcitx5.android.input.popup.PopupActionListener
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.above
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.leftOfParent
import splitties.views.dsl.constraintlayout.leftToRightOf
import splitties.views.dsl.constraintlayout.rightOfParent
import splitties.views.dsl.constraintlayout.rightToLeftOf
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.existingOrNewId
import timber.log.Timber
import kotlin.math.absoluteValue
import kotlin.math.hypot
import kotlin.math.roundToInt

abstract class BaseKeyboard(
    context: Context,
    protected val theme: Theme,
    private val keyLayout: List<List<KeyDef>>
) : ConstraintLayout(context) {

    var keyActionListener: KeyActionListener? = null

    private val prefs = AppPrefs.getInstance()

    private val popupOnKeyPress by prefs.keyboard.popupOnKeyPress
    private val expandKeypressArea by prefs.keyboard.expandKeypressArea
    private val swipeSymbolDirection by prefs.keyboard.swipeSymbolDirection

    private val spaceSwipeMoveCursor = prefs.keyboard.spaceSwipeMoveCursor
    private val spaceKeys = mutableListOf<KeyView>()

    private val vivoKeypressWorkaround by prefs.advanced.vivoKeypressWorkaround

    private val hapticOnRepeat by prefs.keyboard.hapticOnRepeat

    var popupActionListener: PopupActionListener? = null

    private val selectionSwipeThreshold = dp(10f)
    /** 删除键上滑清空：松手时至少向上滑过这么远 */
    private val clearSwipeDistance = dp(28f)
    private val clearSwipeStep = dp(16f)
    /** 触控板模式下上下移动一行要滑的距离 */
    private val cursorLineStep = dp(22f)
    private val spaceLongPressBehavior by prefs.keyboard.spaceKeyLongPressBehavior
    private val inputSwipeThreshold get() = dp(prefs.keyboard.swipeDistance.getValue().dp)

    /** 最下面一排往下没多少地方可滑，按离屏幕底边还剩多远缩短 */
    private fun downSwipeThreshold(rawY: Float): Float {
        val room = resources.displayMetrics.heightPixels.coerceAtLeast(rootView.height) - rawY
        return minOf(inputSwipeThreshold, maxOf(dp(14f), room * 0.6f))
    }

    // a rather large threshold effectively disables swipe of the direction
    private val disabledSwipeThreshold = dp(800f)

    private val bounds = Rect()
    private val keyRows: List<ConstraintLayout>

    /** 占多行的键：不属于任何一行，直接盖在这几行留出的空位上 */
    private class SpanKey(val view: KeyView, val row: Int, val atStart: Boolean)

    private val spanKeys = ArrayList<SpanKey>()

    /**
     * HashMap of [PointerId (Int)][MotionEvent.getPointerId] to [KeyView]
     */
    private val touchTarget = hashMapOf<Int, View>()

    // Gboard style slide input (?123 -> symbol): find keys by screen position
    private val pressActions = LinkedHashMap<KeyView, KeyAction>()
    private val tmpLoc = IntArray(2)

    // glide typing: letter keys, filled while the key views are created in init (must be declared before it)
    private val letterKeys = LinkedHashMap<KeyView, Char>()
    private val keyDefs = HashMap<KeyView, KeyDef>()

    /** 分体键盘右半边重复的字母。猜键、纠错只认左边原来那个的位置 */
    private val twinKeys = HashSet<KeyView>()

    /** 能下滑出符号的键；滑动距离在设置里改过后要重新套用 */
    private val symbolSwipeKeys = ArrayList<KeyView>()

    /** 盲打纠正把落点挪到隔壁键时，手指真正按着的键。猜键只管字母，下滑动作要听手指的 */
    private val touchedKeys = HashMap<KeyView, KeyView>()
    private val swipeActions = HashMap<KeyView, KeyAction>()
    private val swipeHints = HashMap<KeyView, String>()

    protected fun refreshSwipeDistance() {
        val d = inputSwipeThreshold
        symbolSwipeKeys.forEach { it.swipeThresholdY = d }
    }

    private fun customSwipe(v: View?, up: Boolean): KeySwipeBinding? =
        letterKeys[v as? KeyView ?: return null]?.let { KeySwipeActions.get(it, up, swipeSymbolDirection) }

    /** 这个键的滑动方向：设了自定义动作的键，即使关掉了「滑动输入符号」也能下滑触发 */
    private fun swipeDirectionOf(v: View?): SwipeSymbolDirection {
        val dir = swipeSymbolDirection
        fun silent(up: Boolean) = customSwipe(v, up) == KeySwipeBinding.Command(KeySwipeCommand.None)
        // 设成「无动作」的方向：不出符号，也不拦着滑行输入
        val noUp = silent(true)
        val noDown = silent(false)
        if (noUp || noDown) return when {
            dir != SwipeSymbolDirection.Both || (noUp && noDown) -> SwipeSymbolDirection.Disabled
            noUp -> SwipeSymbolDirection.Down
            else -> SwipeSymbolDirection.Up
        }
        // 没有下滑符号的键，整个滑动都归滑行输入
        val blank = ((v as? KeyView)?.def as? KeyDef.Appearance.AltText)?.altText?.isEmpty() == true
        if (dir == SwipeSymbolDirection.Both) {
            if (!blank) return dir
            val up = customSwipe(v, true) != null
            val down = customSwipe(v, false) != null
            return when {
                up && down -> dir
                up -> SwipeSymbolDirection.Up
                down -> SwipeSymbolDirection.Down
                else -> SwipeSymbolDirection.Disabled
            }
        }
        return when {
            customSwipe(v, false) != null ->
                if (dir == SwipeSymbolDirection.Disabled) SwipeSymbolDirection.Down else dir
            blank -> SwipeSymbolDirection.Disabled
            else -> dir
        }
    }

    fun findKeyAt(rawX: Float, rawY: Float): Pair<KeyView, KeyAction>? {
        for ((v, a) in pressActions) {
            if (!v.isShown) continue
            v.getLocationOnScreen(tmpLoc)
            if (rawX >= tmpLoc[0] && rawX < tmpLoc[0] + v.width && rawY >= tmpLoc[1] && rawY < tmpLoc[1] + v.height)
                return v to a
        }
        return null
    }

    // ---------------------------------------------------------------- 触控板：长按空格，或平板上双指滑动

    /** 进入 / 离开触控板模式：键面变淡，提示现在滑动是在移动光标 */
    /** 双指手势可能要开始：已经按着的键先别弹气泡、别连删 */
    fun cancelPendingLongPress() {
        keyRows.forEach { row ->
            for (i in 0 until row.childCount) (row.getChildAt(i) as? CustomGestureView)?.cancelPendingLongPress()
        }
        spanKeys.forEach { it.view.cancelPendingLongPress() }
    }

    /** 候选栏：打字时左右滑选词 */
    var candidateSlider: CandidateSlider? = null
    private val candidateSlideArea by prefs.keyboard.candidateSlide
    private val candidateSlide = CandidateSlideTracker(dp(30f), dp(10f))
    private var slideArmed = false

    private fun slideStep(x: Float) {
        val slider = candidateSlider ?: return
        val shown = slider.highlight(candidateSlide.index)
        candidateSlide.clamp(shown, x)
        InputFeedbacks.hapticFeedback(this)
    }

    /** 松手或中断 */
    private fun finishCandidateSlide(cancelled: Boolean): Boolean {
        slideArmed = false
        if (!candidateSlide.active) return false
        candidateSlide.end()
        if (cancelled) candidateSlider?.cancel() else candidateSlider?.pick()
        return true
    }

    private val cursorPad = CursorPad(selectionSwipeThreshold, cursorLineStep)

    /** 开始 / 结束用触控板移光标（开始时要向应用打听光标的位置） */
    var onCursorPad: ((Boolean) -> Unit)? = null

    fun setCursorPad(on: Boolean) {
        onCursorPad?.invoke(on)
        (keyRows + spanKeys.map { it.view }).forEach {
            it.animate().alpha(if (on) 0.35f else 1f).setDuration(120L).start()
        }
    }

    fun moveCursor(dx: Int, dy: Int) {
        fun send(sym: Int, times: Int) = repeat(times) {
            onAction(KeyAction.SymAction(KeySym(sym), KeyStates.Virtual))
            if (hapticOnRepeat) InputFeedbacks.hapticFeedback(this)
        }
        if (dx != 0) send(if (dx > 0) FcitxKeyMapping.FcitxKey_Right else FcitxKeyMapping.FcitxKey_Left, dx.absoluteValue)
        if (dy != 0) send(if (dy > 0) FcitxKeyMapping.FcitxKey_Down else FcitxKeyMapping.FcitxKey_Up, dy.absoluteValue)
    }

    fun showSlidePreview(v: KeyView) {
        val text = (v as? TextKeyView)?.mainText?.text?.toString() ?: return
        v.updateBounds()
        onPopupAction(PopupAction.PreviewAction(System.identityHashCode(v), text, v.bounds))
    }

    fun dismissSlidePreview(v: KeyView) {
        onPopupAction(PopupAction.DismissAction(System.identityHashCode(v)))
    }

    fun dispatchSlideAction(action: KeyAction) = onAction(action)

    init {
        isMotionEventSplittingEnabled = true
        keyRows = keyLayout.mapIndexed { r, row ->
            val keyViews = row.mapIndexed { i, def ->
                if (def is GapKey) return@mapIndexed createKeyView(def).apply { visibility = View.INVISIBLE }
                if ((def.appearance.frame?.rowSpan ?: 1) <= 1) return@mapIndexed createKeyView(def)
                spanKeys.add(SpanKey(createKeyView(def), r, atStart = i == 0))
                createKeyView(GapKey(def.appearance.percentWidth)).apply { visibility = View.INVISIBLE }
            }
            constraintLayout Row@{
                var totalWidth = 0f
                keyViews.forEachIndexed { index, view ->
                    add(view, lParams {
                        centerVertically()
                        if (index == 0) {
                            leftOfParent()
                            horizontalChainStyle = LayoutParams.CHAIN_PACKED
                        } else {
                            leftToRightOf(keyViews[index - 1])
                        }
                        if (index == keyViews.size - 1) {
                            rightOfParent()
                            // for RTL
                            horizontalChainStyle = LayoutParams.CHAIN_PACKED
                        } else {
                            rightToLeftOf(keyViews[index + 1])
                        }
                        val def = row[index]
                        matchConstraintPercentWidth = def.appearance.percentWidth
                    })
                    row[index].appearance.percentWidth.let {
                        // 0f means fill remaining space, thus does not need expanding
                        totalWidth += if (it != 0f) it else 1f
                    }
                }
                if (expandKeypressArea && totalWidth < 1f) {
                    val free = (1f - totalWidth) / 2f
                    keyViews.first().apply {
                        updateLayoutParams<LayoutParams> {
                            matchConstraintPercentWidth += free
                        }
                        layoutMarginLeft = free / (row.first().appearance.percentWidth + free)
                    }
                    keyViews.last().apply {
                        updateLayoutParams<LayoutParams> {
                            matchConstraintPercentWidth += free
                        }
                        layoutMarginRight = free / (row.last().appearance.percentWidth + free)
                    }
                }
            }
        }
        keyRows.forEachIndexed { index, row ->
            add(row, lParams {
                if (index == 0) topOfParent()
                else below(keyRows[index - 1])
                if (index == keyRows.size - 1) bottomOfParent()
                else above(keyRows[index + 1])
                centerHorizontally()
            })
        }
        spanKeys.forEach { s ->
            val last = minOf(s.row + (s.view.def.frame?.rowSpan ?: 1), keyRows.size) - 1
            add(s.view, lParams {
                topToTop = keyRows[s.row].existingOrNewId
                bottomToBottom = keyRows[last].existingOrNewId
                if (s.atStart) leftOfParent() else rightOfParent()
                matchConstraintPercentWidth = s.view.def.percentWidth
            })
        }
    }

    // ---------------------------------------------------------------- 平板、手机横屏：左右分体

    /** 这种键盘能不能分成左右两半（字母和符号键盘可以，数字键盘不分） */
    protected open val splittable: Boolean get() = false

    /** 每个键原本占的宽度；第一次分体时记下，合回去时还原 */
    private var plainWidths: List<FloatArray>? = null

    /** 现在中间空了多宽（占整个键盘的比例），0 是没有分开 */
    private var splitGap = 0f

    /** 相邻两排按键之间的缝在屏幕上的高度；按键挨得没有缝时为空 */
    fun seamsOnScreen(): List<Int> {
        val gap = keyRows.firstOrNull()?.getChildAt(0) as? KeyView
        if (gap == null || gap.vMargin < 2) return emptyList()
        val at = IntArray(2)
        return keyRows.drop(1).map { it.getLocationOnScreen(at); at[1] }
    }

    private var splitWidthPx = 0

    val isSplit: Boolean get() = splitGap > 0f

    /** 旁边放着数字区：字母已经靠到一侧，不再分成两半 */
    var besideNumbers = false

    /** 悬浮、单手或竖屏小平板时键盘本来就窄，再分开就按不准了 */
    private fun wideEnough(widthPx: Int) = splittable && !besideNumbers && widthPx >= dp(560) &&
        (DeviceType.isTablet || phoneLandscape)

    /** 手机只在横屏时分开 */
    private val phoneLandscape: Boolean
        get() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
            !prefs.keyboard.floatingNow

    /** 现在双指拉开能不能分成两半；不能时手势不起作用，也不改开关 */
    val canSplit: Boolean get() = wideEnough(width)

    private fun wantedSplitGap(widthPx: Int): Float {
        val kb = prefs.keyboard
        if (!wideEnough(widthPx)) return 0f
        val (on, gap) = if (DeviceType.isTablet) kb.tabletSplit to kb.tabletSplitGap else kb.landscapeSplit to kb.landscapeGap
        return if (on.getValue()) SplitLayout.limitGap(gap.getValue() / 100f, widthPx / resources.displayMetrics.density) else 0f
    }

    /** 分开后中间的字母（G、V）要不要两边都放 */
    protected open val splitTwins: Boolean get() = false

    /** 右半边重复的那个字母键，按排存；第一次分开时才建 */
    private var twins: List<KeyView?>? = null
    private var twinsShown = false

    /** 多出来的键建好了，子类要给它补上大小写和角标 */
    protected open fun onKeysAdded() {}

    private fun lettersOf(row: ConstraintLayout) = row.children.map { letterKeys[it] }.toList()

    private fun createTwins(): List<KeyView?> = keyRows.map { row ->
        val at = SplitLayout.twinIndex(lettersOf(row))
        val left = row.getChildAt(at) as? KeyView ?: return@map null
        val def = keyDefs[left] ?: return@map null
        val right = row.getChildAt(at + 1)
        createKeyView(def).also { twin ->
            twin.id = View.generateViewId()
            row.addView(twin, at + 1, LayoutParams(0, LayoutParams.MATCH_CONSTRAINT).apply {
                topToTop = LayoutParams.PARENT_ID
                bottomToBottom = LayoutParams.PARENT_ID
                leftToRight = left.existingOrNewId
                rightToLeft = right.existingOrNewId
            })
            left.updateLayoutParams<LayoutParams> { rightToLeft = twin.id }
            right.updateLayoutParams<LayoutParams> { leftToRight = twin.id }
            twin.visibility = View.GONE
            twinKeys.add(twin)
        }
    }

    private fun applySplit(gap: Float, widthPx: Int) {
        val plain = plainWidths ?: keyRows.map { row ->
            FloatArray(row.childCount) { (row.getChildAt(it).layoutParams as LayoutParams).matchConstraintPercentWidth }
        }.also { plainWidths = it }
        val showTwins = gap > 0f && splitTwins
        if (showTwins && twins == null) {
            twins = createTwins()
            lastMetricsKey = null // 新键也要套上现在的边距和圆角
            post { onKeysAdded() }
        }
        twinsShown = showTwins
        twins?.forEach { it?.visibility = if (showTwins) View.VISIBLE else View.GONE }
        keyRows.forEachIndexed { r, row ->
            val twin = twins?.get(r)
            val keys = row.children.filter { it !== twin || showTwins }.toList()
            val widths = if (twin == null || !showTwins) plain[r] else {
                val at = row.indexOfChild(twin) - 1
                SplitLayout.twinWidths(plain[r], lettersOf(row).filterIndexed { i, _ -> i != at + 1 }, at)
            }
            val splitAt = if (gap > 0f) SplitLayout.splitIndex(widths) else -1
            for (i in widths.indices) {
                keys[i].updateLayoutParams<LayoutParams> {
                    matchConstraintPercentWidth = widths[i] * (1f - gap)
                    leftMargin = if (i == splitAt) Math.round(gap * widthPx) else 0
                }
            }
        }
        spanKeys.forEach { s ->
            s.view.updateLayoutParams<LayoutParams> {
                matchConstraintPercentWidth = s.view.def.percentWidth * (1f - gap)
            }
        }
        splitGap = gap
        glideGeometry = null
    }

    /** 上一次逐键应用过的布局参数；键盘重新挂上时清空，保证每次弹出至少刷新一遍 */
    private var lastMetricsKey: LongArray? = null

    /** 这个键盘的按键圆角（dp）；九键用自己的形状设置 */
    protected open fun keyRadiusPrefDp(): Float =
        org.fcitx.fcitx5.android.data.theme.ThemeManager.prefs.letterKeyRadiusDp().toFloat()

    // ---------------------------------------------------------------- 长按地球键滑选键盘

    /** 由 KeyboardWindow 提供：在这个键上方弹出可滑选的键盘列表 */
    var imeSlidePicker: ((KeyView) -> Unit)? = null
    private var imeSlideKey: KeyView? = null

    /** 按住空格说话 */
    var holdVoice: org.fcitx.fcitx5.android.input.inline.HoldVoice? = null
    private var holdingVoice = false

    private fun endHoldVoice() {
        if (!holdingVoice) return
        holdingVoice = false
        holdVoice?.end()
    }

    override fun onDetachedFromWindow() {
        // 说着话键盘换了一套（切语言、开面板），不会再收到松手
        endHoldVoice()
        super.onDetachedFromWindow()
    }
    private var imeSlideMoved = false

    /** 列表还没弹出来手指就松开了，就不用再弹 */
    fun isImeSlideActive(v: KeyView) = imeSlideKey === v

    private fun attachImeSlide(key: KeyView) {
        val old = key.onGestureListener ?: CustomGestureView.OnGestureListener.Empty
        key.onGestureListener = CustomGestureView.OnGestureListener { view, event ->
            if (imeSlideKey !== view) return@OnGestureListener old.onGesture(view, event)
            view as KeyView
            when (event.type) {
                CustomGestureView.GestureType.Move -> {
                    // 手指离开了这个键（往列表上滑），松手时就按选中的那项切换
                    if (event.x < 0 || event.y < 0 || event.x > view.width || event.y > view.height) imeSlideMoved = true
                    onPopupChangeFocus(view.id, event.x, event.y)
                    true
                }
                CustomGestureView.GestureType.Up -> {
                    // 等这次触摸收尾（resetState 要靠 dragAfterLongPress 才会清掉 gestureConsumed）之后再关，
                    // 否则之后点地球键都会被当成「已消费」吞掉
                    view.post { view.dragAfterLongPress = false }
                    imeSlideKey = null
                    val cancelled = view.lastGestureCancelled
                    if (imeSlideMoved && !cancelled) {
                        onPopupAction(PopupAction.TriggerAction(view.id))
                        onPopupAction(PopupAction.DismissAction(view.id))
                    } else {
                        onPopupAction(PopupAction.DismissAction(view.id))
                        // 长按后没滑动就松手：照旧打开完整的「切换输入法」面板
                        if (!cancelled) onAction(KeyAction.ShowInputMethodPickerAction)
                    }
                    true
                }
                else -> old.onGesture(view, event)
            }
        }
    }

    fun invalidateKeyMetrics() {
        lastMetricsKey = null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val specWidthPx = MeasureSpec.getSize(widthMeasureSpec)
        val containerWidthPx = if (specWidthPx > 0) {
            specWidthPx
        } else {
            resources.displayMetrics.widthPixels
        }
        val density = resources.displayMetrics.density
        val landscape =
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
                    !prefs.keyboard.floatingNow
        val prefs = org.fcitx.fcitx5.android.data.theme.ThemeManager.prefs
        val hMarginPrefDp =
            (if (landscape) prefs.keyHorizontalMarginLandscape else prefs.keyHorizontalMargin).getValue().toFloat()
        val vMarginPrefDp =
            (if (landscape) prefs.keyVerticalMarginLandscape else prefs.keyVerticalMargin).getValue().toFloat()
        val radiusPrefDp = keyRadiusPrefDp()
        val metrics = KeyboardLayoutMetrics.resolveKeyMetricsDp(
            containerWidthDp = containerWidthPx / density,
            landscape = landscape,
            rowCount = keyRows.size,
            prefHMarginDp = hMarginPrefDp,
            prefVMarginDp = vMarginPrefDp,
            prefRadiusDp = radiusPrefDp
        )
        val hMarginPx = Math.round(metrics.hMarginDp * density)
        val vMarginPx = Math.round(metrics.vMarginDp * density)
        val radiusPx = metrics.radiusDp * density
        // 键盘的测量很频繁（候选栏、预编辑、弹出层都会触发），参数没变就不必逐键重排：
        // 每个按键改边距会各自 requestLayout，一次就是几十次级联
        val metricsKey = longArrayOf(
            containerWidthPx.toLong(), if (landscape) 1L else 0L,
            resources.configuration.orientation.toLong(),
            hMarginPx.toLong(), vMarginPx.toLong(), radiusPx.toRawBits().toLong()
        )
        val gap = wantedSplitGap(containerWidthPx)
        if (gap != splitGap || (gap > 0f && (containerWidthPx != splitWidthPx || splitTwins != twinsShown))) {
            splitWidthPx = containerWidthPx
            applySplit(gap, containerWidthPx)
        }
        if (lastMetricsKey?.contentEquals(metricsKey) == true) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        lastMetricsKey = metricsKey
        for (row in keyRows) {
            for (i in 0 until row.childCount) {
                (row.getChildAt(i) as? KeyView)?.applyLayoutMetrics(hMarginPx, vMarginPx, radiusPx)
            }
        }
        spanKeys.forEach { it.view.applyLayoutMetrics(hMarginPx, vMarginPx, radiusPx) }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun createKeyView(def: KeyDef): KeyView {
        return when (def.appearance) {
            is KeyDef.Appearance.AltText -> AltTextKeyView(context, theme, def.appearance)
            is KeyDef.Appearance.ImageText -> ImageTextKeyView(context, theme, def.appearance)
            is KeyDef.Appearance.Text -> TextKeyView(context, theme, def.appearance)
            is KeyDef.Appearance.Image -> ImageKeyView(context, theme, def.appearance)
        }.apply {
            if (def is AlphabetKey && def.character.length == 1 && def.character[0].lowercaseChar() in 'a'..'z') {
                letterKeys[this] = def.character[0].lowercaseChar()
                keyDefs[this] = def
            }
            soundEffect = when (def) {
                is SpaceKey -> InputFeedbacks.SoundEffect.SpaceBar
                is MiniSpaceKey -> InputFeedbacks.SoundEffect.SpaceBar
                is BackspaceKey -> InputFeedbacks.SoundEffect.Delete
                is ReturnKey -> InputFeedbacks.SoundEffect.Return
                else -> InputFeedbacks.SoundEffect.Standard
            }
            if (def is SpaceKey) {
                spaceKeys.add(this)
                swipeEnabled = true
                swipeRepeatEnabled = true
                swipeThresholdX = selectionSwipeThreshold
                swipeThresholdY = disabledSwipeThreshold
                onGestureListener = OnGestureListener { view, event ->
                    when (event.type) {
                        GestureType.Down -> {
                            slideArmed = candidateSlideArea != CandidateSlideArea.Off && candidateSlider?.available() == true
                            if (slideArmed) candidateSlide.down(event.x, event.y)
                            false
                        }
                        GestureType.Move -> if (holdingVoice) {
                            holdVoice?.move(-event.y)
                            true
                        } else if (slideArmed && !(view as CustomGestureView).dragAfterLongPress) {
                            if (candidateSlide.move(event.x, event.y)) {
                                view.cancelPendingLongPress()
                                slideStep(event.x)
                            }
                            candidateSlide.active
                        } else {
                            // 没长按时只左右移动；长按进入触控板后上下也能动
                            if ((view as CustomGestureView).dragAfterLongPress) {
                                if (cursorPad.move(event.x, event.y)) {
                                    moveCursor(cursorPad.dx, cursorPad.dy)
                                    true
                                } else false
                            } else {
                                val on = spaceSwipeMoveCursor.getValue()
                                if (on) moveCursor(event.countX, 0)
                                on && event.countX != 0
                            }
                        }
                        GestureType.Up -> {
                            view as CustomGestureView
                            if (finishCandidateSlide(view.lastGestureCancelled)) return@OnGestureListener true
                            slideArmed = false
                            if (holdingVoice) {
                                endHoldVoice()
                                // 同下：等这次触摸处理完再关
                                view.post { view.dragAfterLongPress = false }
                            } else if (view.dragAfterLongPress) {
                                // resetState() 还要用这个标记清计数，等这次触摸处理完再关
                                view.post {
                                    view.dragAfterLongPress = false
                                    view.swipeThresholdY = disabledSwipeThreshold
                                }
                                setCursorPad(false)
                            }
                            false
                        }
                        else -> false
                    }
                }
            } else if (def is BackspaceKey) {
                swipeEnabled = true
                swipeRepeatEnabled = true
                swipeThresholdX = selectionSwipeThreshold
                // 上滑一段距离松手 = 清空输入框（左滑仍是选择删除）；纵向计数只用来屏蔽单击
                swipeThresholdY = clearSwipeStep
                var downX = 0f
                var downY = 0f
                // 按松手 / 当前位置相对按下点的整体方向判断：以向上为主就是清空，手指略歪也不会误判成左滑
                fun isClearSwipe(x: Float, y: Float, minUp: Float): Boolean {
                    val up = downY - y
                    return up >= minUp && up > kotlin.math.abs(x - downX) * 1.2f
                }
                onGestureListener = OnGestureListener { view, event ->
                    when (event.type) {
                        GestureType.Down -> {
                            downX = event.x
                            downY = event.y
                            false
                        }
                        GestureType.Move -> {
                            val count = event.countX
                            // 已明显在往上滑：不再跟着横向抖动去改选区
                            if (count != 0 && !isClearSwipe(event.x, event.y, clearSwipeStep)) {
                                onAction(KeyAction.MoveSelectionAction(count))
                                if (hapticOnRepeat) InputFeedbacks.hapticFeedback(view)
                                true
                            } else false
                        }
                        GestureType.Up -> {
                            if (!(view as CustomGestureView).lastGestureCancelled && isClearSwipe(event.x, event.y, clearSwipeDistance)) {
                                onAction(KeyAction.DeleteAllAction)
                            } else {
                                onAction(KeyAction.DeleteSelectionAction(event.totalX))
                            }
                            false
                        }
                        else -> false
                    }
                }
            }
            def.behaviors.forEach {
                when (it) {
                    is KeyDef.Behavior.Press -> {
                        pressActions[this] = it.action
                        setOnClickListener { _ ->
                            onAction(it.action)
                        }
                    }
                    is KeyDef.Behavior.LongPress -> {
                        if (it.action is KeyAction.ShowInputMethodPickerAction) attachImeSlide(this)
                        setOnLongClickListener { v ->
                            if (def is SpaceKey && spaceLongPressBehavior == SpaceLongPressBehavior.MoveCursor) {
                                (v as CustomGestureView).swipeThresholdY = cursorLineStep
                                v.dragAfterLongPress = true
                                cursorPad.start(v.lastTouchX, v.lastTouchY)
                                setCursorPad(true)
                            } else if (def is SpaceKey && spaceLongPressBehavior == SpaceLongPressBehavior.Voice &&
                                !prefs.keyboard.voiceHoldKeep.getValue() && holdVoice != null
                            ) {
                                // 开不了（密码框、改用别的语音输入法、正在听着）就到此为止，start() 里已经处理
                                holdingVoice = holdVoice?.start() == true
                                (v as CustomGestureView).dragAfterLongPress = holdingVoice
                            } else if (it.action is KeyAction.ShowInputMethodPickerAction && imeSlidePicker != null) {
                                // 长按地球键：弹出键盘列表，不松手上下滑选，松手切换
                                v as KeyView
                                v.dragAfterLongPress = true
                                imeSlideKey = v
                                imeSlideMoved = false
                                imeSlidePicker?.invoke(v)
                            } else {
                                onAction(it.action)
                            }
                            true
                        }
                    }
                    is KeyDef.Behavior.Repeat -> {
                        repeatEnabled = true
                        onRepeatListener = { view ->
                            onAction(it.action)
                            if (hapticOnRepeat) InputFeedbacks.hapticFeedback(view)
                        }
                    }
                    is KeyDef.Behavior.Swipe -> {
                        swipeEnabled = true
                        swipeThresholdX = disabledSwipeThreshold
                        swipeThresholdY = inputSwipeThreshold
                        symbolSwipeKeys.add(this)
                        swipeActions[this] = it.action
                        val oldOnGestureListener = onGestureListener ?: OnGestureListener.Empty
                        onGestureListener = OnGestureListener { view, event ->
                            when (event.type) {
                                GestureType.Up -> {
                                    // 被取消的触摸（如滑行输入接管了这次手势）不能再出下滑符号，
                                    // 否则从首行键往下滑行会先上屏一个数字（o→9、p→0）
                                    if (!event.consumed && !(view as CustomGestureView).lastGestureCancelled &&
                                        swipeDirectionOf(touchedKeys[view] ?: view).checkY(event.totalY)
                                    ) {
                                        val owner = touchedKeys[view] ?: view
                                        when (val custom = customSwipe(owner, event.totalY < 0)) {
                                            null -> onAction(swipeActions[owner] ?: it.action)
                                            is KeySwipeBinding.Command ->
                                                if (custom.command == KeySwipeCommand.Letter) letterKeys[owner]?.let(::onLetterSwipe)
                                                else onAction(KeyAction.KeySwipeCommandAction(custom.command))
                                            is KeySwipeBinding.Text -> onAction(KeyAction.CommitAction(custom.text))
                                            is KeySwipeBinding.Symbol -> runSwipe(custom)
                                        }
                                        true
                                    } else {
                                        false
                                    }
                                }
                                else -> false
                            } || oldOnGestureListener.onGesture(view, event)
                        }
                    }
                    is KeyDef.Behavior.DoubleTap -> {
                        doubleTapEnabled = true
                        onDoubleTapListener = { _ ->
                            onAction(it.action)
                        }
                    }
                }
            }
            def.popup?.forEach {
                when (it) {
                    // TODO: gesture processing middleware
                    is KeyDef.Popup.Menu -> {
                        setOnLongClickListener { view ->
                            view as KeyView
                            // 关掉的功能不出现在长按菜单里
                            val menu = if (def is ReturnKey) prefs.keyboard.returnLongPress.getValue().menu()
                            else if (org.fcitx.fcitx5.android.ifboard.Features.clipboardAvailable) it
                            else KeyDef.Popup.Menu(it.items.filter { m -> m.action !is KeyAction.ClipboardAction }.toTypedArray())
                            onPopupAction(PopupAction.ShowMenuAction(view.id, menu, view.bounds))
                            // do not consume this LongClick gesture
                            false
                        }
                        val oldOnGestureListener = onGestureListener ?: OnGestureListener.Empty
                        swipeEnabled = true
                        onGestureListener = OnGestureListener { view, event ->
                            view as KeyView
                            when (event.type) {
                                GestureType.Move -> {
                                    onPopupChangeFocus(view.id, event.x, event.y)
                                }
                                GestureType.Up -> {
                                    onPopupTrigger(view.id)
                                }
                                else -> false
                            } || oldOnGestureListener.onGesture(view, event)
                        }
                    }
                    is KeyDef.Popup.Keyboard -> {
                        val letter = LetterLongPress.isLetterMenu(it)
                        // 小窗关了，或者里面没东西可选：按多久都当点一下
                        if (letter) longPressGate = { LetterLongPress.enabled && letterMenu(it) != null }
                        setOnLongClickListener { view ->
                            view as KeyView
                            val menu = if (letter) letterMenu(it) else it
                            if (menu != null) onPopupAction(PopupAction.ShowKeyboardAction(view.id, menu, view.bounds))
                            // do not consume this LongClick gesture
                            false
                        }
                        val oldOnGestureListener = onGestureListener ?: OnGestureListener.Empty
                        swipeEnabled = true
                        onGestureListener = OnGestureListener { view, event ->
                            view as KeyView
                            when (event.type) {
                                GestureType.Move -> {
                                    onPopupChangeFocus(view.id, event.x, event.y)
                                }
                                GestureType.Up -> {
                                    onPopupTrigger(view.id)
                                }
                                else -> false
                            } || oldOnGestureListener.onGesture(view, event)
                        }
                    }
                    is KeyDef.Popup.AltPreview -> {
                        swipeHints[this] = it.alternative
                        val oldOnGestureListener = onGestureListener ?: OnGestureListener.Empty
                        onGestureListener = OnGestureListener { view, event ->
                            view as KeyView
                            if (popupOnKeyPress) {
                                when (event.type) {
                                    GestureType.Down -> onPopupAction(
                                        PopupAction.PreviewAction(view.id, it.content, view.bounds)
                                    )
                                    GestureType.Move -> {
                                        val owner = touchedKeys[view] ?: view
                                        val triggered = swipeDirectionOf(owner).checkY(event.totalY)
                                        val custom = if (triggered) customSwipe(owner, event.totalY < 0) else null
                                        val text = when {
                                            !triggered || custom == KeySwipeBinding.Command(KeySwipeCommand.Letter) -> it.content
                                            else -> custom?.short ?: swipeHints[owner] ?: it.alternative
                                        }
                                        onPopupAction(
                                            PopupAction.PreviewUpdateAction(view.id, text)
                                        )
                                    }
                                    GestureType.Up -> {
                                        onPopupAction(PopupAction.DismissAction(view.id))
                                    }
                                }
                            }
                            // never consume gesture in preview popup
                            oldOnGestureListener.onGesture(view, event)
                        }
                    }
                    is KeyDef.Popup.Preview -> {
                        val oldOnGestureListener = onGestureListener ?: OnGestureListener.Empty
                        onGestureListener = OnGestureListener { view, event ->
                            view as KeyView
                            if (popupOnKeyPress) {
                                when (event.type) {
                                    GestureType.Down -> onPopupAction(
                                        PopupAction.PreviewAction(view.id, it.content, view.bounds)
                                    )
                                    GestureType.Up -> {
                                        onPopupAction(PopupAction.DismissAction(view.id))
                                    }
                                    else -> {}
                                }
                            }
                            // never consume gesture in preview popup
                            oldOnGestureListener.onGesture(view, event)
                        }
                    }
                }
            }
            SwipeKey.of(def)?.let { attachKeySwipe(this, it) }
        }
    }

    /** 字母以外的键：在设置里指定了动作时，上滑、下滑去做那件事 */
    private fun attachKeySwipe(key: KeyView, swipe: SwipeKey) {
        if (!key.swipeEnabled) {
            key.swipeEnabled = true
            // 距离在这里自己算，别让手指轻微晃动就取消长按
            key.swipeThresholdX = disabledSwipeThreshold
            key.swipeThresholdY = disabledSwipeThreshold
        }
        val old = key.onGestureListener ?: OnGestureListener.Empty
        var downX = 0f
        var downY = 0f
        fun bindingAt(x: Float, y: Float): KeySwipeBinding? {
            val dy = y - downY
            val far = if (dy > 0) {
                key.getLocationOnScreen(tmpLoc)
                downSwipeThreshold(tmpLoc[1] + downY)
            } else inputSwipeThreshold
            if (kotlin.math.abs(dy) < far || kotlin.math.abs(dy) < kotlin.math.abs(x - downX) * 1.2f) return null
            return KeySwipeActions.get(swipe, up = dy < 0)
        }
        key.onGestureListener = OnGestureListener { view, event ->
            view as CustomGestureView
            when (event.type) {
                GestureType.Down -> {
                    downX = event.x
                    downY = event.y
                    old.onGesture(view, event)
                }
                GestureType.Move -> {
                    // 已经在滑了，就别再弹长按菜单、别开始连删
                    if (!event.consumed && !view.held && bindingAt(event.x, event.y) != null) view.cancelPendingLongPress()
                    old.onGesture(view, event)
                }
                GestureType.Up -> {
                    val free = !event.consumed && !view.lastGestureCancelled && !view.held && !view.dragAfterLongPress
                    val binding = if (free) bindingAt(event.x, event.y) else null
                    // 删除键上滑原本是清空，指定了别的就不清空
                    if (binding != null && swipe == SwipeKey.Backspace) {
                        runSwipe(binding)
                        true
                    } else if (old.onGesture(view, event)) true
                    else if (binding != null) {
                        runSwipe(binding)
                        true
                    } else false
                }
            }
        }
    }

    /** 滑动指定成「直接打出这个字母」 */
    protected open fun onLetterSwipe(letter: Char) = onAction(KeyAction.CommitAction(letter.toString()))

    private fun runSwipe(binding: KeySwipeBinding) = when (binding) {
        is KeySwipeBinding.Command -> onAction(KeyAction.KeySwipeCommandAction(binding.command))
        is KeySwipeBinding.Text -> onAction(KeyAction.CommitAction(binding.text))
        is KeySwipeBinding.Symbol ->
            onAction(if (binding.exact) KeyAction.CommitAction(binding.text) else KeyAction.FcitxKeyAction(binding.text))
    }

    /** 从「?123」「123」往下滑：指定了动作就去做，返回 true */
    fun swipeDownFrom(key: SwipeKey, downY: Float, dx: Float, dy: Float): Boolean {
        if (dy < downSwipeThreshold(downY) || dy < kotlin.math.abs(dx) * 1.2f) return false
        runSwipe(KeySwipeActions.get(key, up = false) ?: return false)
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val (x, y) = intArrayOf(0, 0).also { getLocationInWindow(it) }
        bounds.set(x, y, x + width, y + height)
        glideGeometry = null
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) glideGeometry = null
    }

    // ---------------------------------------------------------------- glide typing

    /** which word list glide typing decodes with; null disables glide typing on this keyboard */
    protected open val glideMode: GlideTyping.Mode? get() = null

    /** called with the finished gesture (points in this view's coordinates) */
    protected open fun onGlideGesture(xy: FloatArray, n: Int, geometry: GlideTyping.Geometry) {}

    /** called throttled during an active glide gesture for live preview */
    protected open fun onGlideProgress(xy: FloatArray, n: Int, geometry: GlideTyping.Geometry) {}

    /** called when a glide gesture finishes or cancels */
    protected open fun onGlideCancel() {}

    private enum class GlideState { Idle, Tracking, Gliding, Rejected }

    private val glideTrail by prefs.keyboard.glideTypingTrail
    private val glideSensitivity by prefs.keyboard.glideSensitivity

    // ---------------------------------------------------------------- 盲打纠正

    private val smartTargetLevel by prefs.keyboard.smartTarget

    /** 前面已经打了哪些字母，用来估计下一个字母；null 表示现在不该猜（密码框、英文大写锁定等） */
    protected open fun smartTargetContext(): String? = null

    /** 每根手指的落点被挪了多少（像素）：整次触摸都按挪过的位置处理，按键看到的始终是一次正常的点按 */
    private val shiftX = FloatArray(MAX_POINTERS)
    private val shiftY = FloatArray(MAX_POINTERS)
    /** 每根手指按下时实际落在哪个字母键上；没开盲打纠正或没按在字母上时为空 */
    private val pointerHit = CharArray(MAX_POINTERS)
    internal val guessMemory = SmartTarget.GuessMemory()
    /** 按着还没松手的字母，按先后排；两个拇指交替快打时，上一个字母常常还没上屏 */
    private val heldLetters = LinkedHashMap<Int, Char>()

    /** 手指刚按下：猜一猜想按的是哪个键，需要换键时记下该挪多少 */
    private fun retarget(id: Int, x: Float, y: Float) {
        shiftX[id] = 0f
        shiftY[id] = 0f
        pointerHit[id] = SmartTarget.NO_HIT
        heldLetters.remove(id)
        val tuning = SmartTarget.tuning(smartTargetLevel) ?: return
        val mode = glideMode ?: return
        val key = letterKeyAt(x, y) ?: return
        val hit = letterKeys[key] ?: return
        heldLetters[id] = hit
        // 按在重复的那个键上，周围的键和它原来的邻居不一样，不猜
        if (key in twinKeys) return
        pointerHit[id] = hit
        if (guessMemory.trusts(hit)) return
        val before = smartTargetContext() ?: return
        val g = glideGeometry() ?: return
        val model = SmartTarget.model(mode) ?: return
        val typed = StringBuilder(before)
        heldLetters.forEach { (p, c) -> if (p != id) typed.append(c) }
        val want = SmartTarget.resolve(hit, x, y, g, typed, model, tuning)
        if (want == hit) return
        val target = letterKeys.entries.firstOrNull { it.value == want && it.key.isShown }?.key ?: return
        // 目标键已经被另一根手指按住：再把新手指挪过去会被 ViewGroup 合并成同键多指而漏掉一次按键
        if (target in pressedLetters.values) return
        heldLetters[id] = want
        letterKeyAt(x, y)?.let { touchedKeys[target] = it }
        keyRectOf(target, glideRect)
        // 挪到目标键里面一点点，离边缘留出抖动的余地
        val inX = minOf(glideRect.width() * 0.2f, dp(6f).toFloat())
        val inY = minOf(glideRect.height() * 0.2f, dp(8f).toFloat())
        shiftX[id] = x.coerceIn(glideRect.left + inX, glideRect.right - inX) - x
        shiftY[id] = y.coerceIn(glideRect.top + inY, glideRect.bottom - inY) - y
    }

    private val shiftProps = Array(MAX_POINTERS) { MotionEvent.PointerProperties() }
    private val shiftCoords = Array(MAX_POINTERS) { MotionEvent.PointerCoords() }

    /** 有手指的落点要挪时返回改过坐标的事件；都不用挪返回 null */
    private fun shifted(ev: MotionEvent): MotionEvent? {
        val n = ev.pointerCount
        if ((0 until n).none { i -> ev.getPointerId(i).let { it < MAX_POINTERS && (shiftX[it] != 0f || shiftY[it] != 0f) } }) return null
        if (n > MAX_POINTERS) return null
        for (i in 0 until n) {
            ev.getPointerProperties(i, shiftProps[i])
            ev.getPointerCoords(i, shiftCoords[i])
            val id = shiftProps[i].id
            if (id < MAX_POINTERS) {
                shiftCoords[i].x += shiftX[id]
                shiftCoords[i].y += shiftY[id]
            }
        }
        return MotionEvent.obtain(
            ev.downTime, ev.eventTime, ev.action, n, shiftProps, shiftCoords, ev.metaState, ev.buttonState,
            ev.xPrecision, ev.yPrecision, ev.deviceId, ev.edgeFlags, ev.source, ev.flags
        )
    }
    private var glideState = GlideState.Idle
    private var glidePointerId = -1
    private var glideDownTime = 0L
    private var glideStartKey: KeyView? = null
    private var glidePressedKey: KeyView? = null
    private var glideLeftStart = false
    private var glideXY = FloatArray(1024)
    private var glideT = LongArray(512)
    private var glideN = 0
    private var glidePathLen = 0f
    private var lastGlidePreviewTime = 0L
    private var lastGlidePreviewN = 0
    private var glideGeometry: GlideTyping.Geometry? = null
    private val glideRect = Rect()
    private val glideSlop = ViewConfiguration.get(context).scaledTouchSlop

    /** 触发这次按键的手指实际按到的字母；和上屏的字母不同说明猜过 */
    protected var lastTapHit = SmartTarget.NO_HIT
        private set
    protected var lastTapX = Float.NaN
        private set
    protected var lastTapY = Float.NaN
        private set
    private val pointerDownX = FloatArray(MAX_POINTERS) { Float.NaN }
    private val pointerDownY = FloatArray(MAX_POINTERS) { Float.NaN }
    private val pointerDownTime = LongArray(MAX_POINTERS)

    protected fun currentGlideGeometry(): GlideTyping.Geometry? = glideGeometry()

    /** 按在右半边重复的字母上时，换算成按在左边原来那个键的同一处，免得纠错以为按偏了很远 */
    private fun twinOffset(x: Float, y: Float): Float {
        if (!twinsShown) return 0f
        val twin = letterKeyAt(x, y)?.takeIf { it in twinKeys } ?: return 0f
        val left = letterKeys.entries.first { it.value == letterKeys[twin] }.key
        keyRectOf(twin, glideRect)
        val from = glideRect.exactCenterX()
        keyRectOf(left, glideRect)
        return glideRect.exactCenterX() - from
    }
    private var trailVisible = false
    private val trailWidth = dp(6.5f)
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        // same accent as the long-press focus circle: clearly visible on light and dark themes
        color = theme.genericActiveBackgroundColor or 0xFF000000.toInt()
    }
    private val trailAlpha = 190
    private val trailPath = android.graphics.Path()
    private var trailL = FloatArray(512)
    private var trailR = FloatArray(512)

    private fun keyRectOf(v: View, out: Rect) {
        out.set(0, 0, v.width, v.height)
        offsetDescendantRectToMyCoords(v, out)
    }

    private fun letterKeyAt(x: Float, y: Float): KeyView? {
        for (v in letterKeys.keys) {
            if (!v.isShown) continue
            keyRectOf(v, glideRect)
            if (glideRect.contains(x.toInt(), y.toInt())) return v
        }
        return null
    }

    private fun glideGeometry(): GlideTyping.Geometry? {
        glideGeometry?.let { return it }
        if (letterKeys.isEmpty()) return null
        val cx = FloatArray(26)
        val cy = FloatArray(26)
        val present = BooleanArray(26)
        val ws = ArrayList<Int>()
        val hs = ArrayList<Int>()
        letterKeys.forEach { (v, c) ->
            if (v.width == 0 || v in twinKeys) return@forEach
            keyRectOf(v, glideRect)
            val i = c - 'a'
            cx[i] = glideRect.exactCenterX()
            cy[i] = glideRect.exactCenterY()
            present[i] = true
            ws.add(glideRect.width())
            hs.add(glideRect.height())
        }
        if (ws.isEmpty()) return null
        ws.sort(); hs.sort()
        return GlideTyping.Geometry(cx, cy, present, ws[ws.size / 2].toFloat(), hs[hs.size / 2].toFloat())
            .also { glideGeometry = it }
    }

    private fun glideAdd(x: Float, y: Float, t: Long) {
        if (glideN > 0) {
            val px = glideXY[2 * glideN - 2]
            val py = glideXY[2 * glideN - 1]
            val d = hypot(x - px, y - py)
            if (d < 1f) return
            glidePathLen += d
        }
        if (2 * glideN + 2 > glideXY.size) glideXY = glideXY.copyOf(glideXY.size * 2)
        if (glideN + 1 > glideT.size) glideT = glideT.copyOf(glideT.size * 2)
        glideXY[2 * glideN] = x
        glideXY[2 * glideN + 1] = y
        glideT[glideN] = t
        glideN++
    }

    private fun glideAddMove(ev: MotionEvent, i: Int) {
        for (h in 0 until ev.historySize) {
            glideAdd(ev.getHistoricalX(i, h), ev.getHistoricalY(i, h), ev.getHistoricalEventTime(h))
        }
        glideAdd(ev.getX(i), ev.getY(i), ev.eventTime)
    }

    private fun glideCheckStart(ev: MotionEvent) {
        val start = glideStartKey ?: return
        val x = glideXY[2 * glideN - 2]
        val y = glideXY[2 * glideN - 1]
        if (!glideLeftStart) {
            // finger stayed on the key long enough for a long press: leave it to the key
            // 这个键长按不弹小窗（关掉了，或者没东西可选），停一下再划也还是滑行
            if (ev.eventTime - glideDownTime >= CustomGestureView.longPressDelay && start.longPressGate?.invoke() != false) {
                glideState = GlideState.Rejected
                return
            }
            keyRectOf(start, glideRect)
            val slop = if (glideSensitivity == GlideSensitivity.High) glideSlop / 2 else glideSlop
            glideRect.inset(-slop, -slop)
            if (glideRect.contains(x.toInt(), y.toInt())) return
            glideLeftStart = true
        }
        val g = glideGeometry() ?: return
        val dx = (x - glideXY[0]).absoluteValue
        val dy = y - glideXY[1]
        val over = letterKeyAt(x, y)
        val along = when (swipeDirectionOf(start)) {
            SwipeSymbolDirection.Down -> dy
            SwipeSymbolDirection.Up -> -dy
            SwipeSymbolDirection.Both -> dy.absoluteValue
            SwipeSymbolDirection.Disabled -> 0f
        }
        val row = letterKeys[start]?.let { g.cy[it - 'a'] } ?: glideXY[1]
        val up = dy < 0f
        val lastRow = when (swipeDirectionOf(start)) {
            SwipeSymbolDirection.Disabled -> false
            else -> (0 until 26).none { g.present[it] && if (up) g.cy[it] < row - 0.5f * g.keyH else g.cy[it] > row + 0.5f * g.keyH }
        }
        // 朝着下滑动作方向的短划留给按键自己；其余跨键、斜向、较长的轨迹进入滑行输入
        // （覆盖 d->e, u->h, e->d 等 2~3 键高频词）
        if (GlideGate.starts(
                dx, along, glidePathLen, ev.eventTime - glideDownTime, over != null && over !== start,
                g.keyW, g.keyH, customSwipe(start, up) != null, glideSensitivity, lastRow, typingBusy
            )
        ) {
            beginGlide(ev)
        }
    }

    private fun beginGlide(ev: MotionEvent) {
        glideState = GlideState.Gliding
        pressedLetters.clear()
        // cancel whatever the key under the finger was doing (preview bubble, long press, swipe)
        val cancel = MotionEvent.obtain(ev)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        trailVisible = glideTrail
        lastGlidePreviewTime = ev.eventTime
        lastGlidePreviewN = glideN
        if (glideN >= 2) {
            glideGeometry()?.let { onGlideProgress(glideXY.copyOf(2 * glideN), glideN, it) }
        }
        invalidate()
    }

    private fun finishGlide(commit: Boolean) {
        glideState = GlideState.Idle
        glidePressedKey = null
        onGlideCancel()
        if (commit && glideN >= 2) {
            glideGeometry()?.let { onGlideGesture(glideXY.copyOf(2 * glideN), glideN, it) }
        }
        invalidate()
    }

    /** 上一次点完字母的时间；快打时手指容易带着滑一下，这时滑行要走得更远才算 */
    private var lastTapUp = 0L
    private var typingBusy = 0f

    private fun applyTapSlack(busy: Float) {
        typingBusy = busy
        val width = glideGeometry()?.keyW ?: return
        val slack = GlideGate.tapSlack(glideSensitivity, busy) * width
        letterKeys.keys.forEach {
            it.letterWidth = width
            // 两指交叠时，第二根手指按下不能缩小第一根手指已有的容差。
            it.tapSlack = if (it.isPressed) maxOf(it.tapSlack, slack) else slack
        }
    }

    private fun beforeDown(ev: MotionEvent) {
        val i = ev.actionIndex
        letterKeyAt(ev.getX(i), ev.getY(i))?.let { touchedKeys.remove(it) }
        val overlapping = ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN && pressedLetters.isNotEmpty()
        applyTapSlack(GlideGate.typingBusy(ev.eventTime, lastTapUp, overlapping))
    }

    private fun obtainSinglePointerDown(ev: MotionEvent, index: Int): MotionEvent {
        ev.getPointerProperties(index, shiftProps[0])
        ev.getPointerCoords(index, shiftCoords[0])
        return MotionEvent.obtain(
            ev.eventTime, ev.eventTime, MotionEvent.ACTION_DOWN, 1,
            shiftProps, shiftCoords, ev.metaState, ev.buttonState,
            ev.xPrecision, ev.yPrecision, ev.deviceId, ev.edgeFlags, ev.source, ev.flags
        )
    }

    /** 刚误进滑行不久即有第二根手指落在别的字母键上：撤销滑行，补发首字母并把第二指作为新按下交给按键 */
    private fun recoverEarlyGlide(ev: MotionEvent, secondIndex: Int, secondId: Int): Boolean {
        val firstKey = glidePressedKey ?: return true
        val firstId = glidePointerId
        trailVisible = false
        finishGlide(false)
        glideState = GlideState.Rejected
        if (firstId in 0 until MAX_POINTERS) {
            lastTapX = pointerDownX[firstId]
            lastTapY = pointerDownY[firstId]
            lastTapHit = pointerHit[firstId]
            heldLetters.remove(firstId)
        }
        firstKey.performClick()
        lastTapUp = ev.eventTime
        applyTapSlack(1f)
        if (secondId in 0 until MAX_POINTERS) {
            lastTapX = pointerDownX[secondId]
            lastTapY = pointerDownY[secondId]
            lastTapHit = pointerHit[secondId]
        }
        val synthDown = obtainSinglePointerDown(ev, secondIndex)
        return try {
            toKeys(synthDown)
        } finally {
            synthDown.recycle()
        }
    }

    /** 「在整个键盘上滑」：字母、九键上横着滑也选词。滑行输入开着时字母要留给滑行 */
    private var boardSlide = false

    private fun handleBoardSlide(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val gliding = glideMode != null && !isSplit && prefs.keyboard.glideNow
                boardSlide = candidateSlideArea == CandidateSlideArea.Keyboard && !gliding &&
                    candidateSlider?.available() == true && slidableAt(ev.x, ev.y)
                if (boardSlide) candidateSlide.down(ev.x, ev.y)
            }
            // 第二根手指落下是在快打，不是在选词
            MotionEvent.ACTION_POINTER_DOWN -> if (boardSlide && !candidateSlide.active) boardSlide = false
            MotionEvent.ACTION_MOVE -> if (boardSlide) {
                val was = candidateSlide.active
                if (candidateSlide.move(ev.x, ev.y)) {
                    if (!was) {
                        // 手指下面那个键不再算按下
                        val cancel = MotionEvent.obtain(ev)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                    }
                    slideStep(ev.x)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (boardSlide) {
                boardSlide = false
                return finishCandidateSlide(ev.actionMasked == MotionEvent.ACTION_CANCEL)
            }
        }
        return boardSlide && candidateSlide.active
    }

    /** 空格、删除键有自己的左右滑 */
    private fun slidableAt(x: Float, y: Float): Boolean {
        for ((v, a) in pressActions) {
            if (!v.isShown) continue
            keyRectOf(v, glideRect)
            if (!glideRect.contains(x.toInt(), y.toInt())) continue
            return v !in spaceKeys && (a as? KeyAction.SymAction)?.sym?.sym != FcitxKeyMapping.FcitxKey_BackSpace
        }
        return true
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (handleBoardSlide(ev)) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> beforeDown(ev)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = ev.getPointerId(ev.actionIndex)
                // 滑行收尾、按空格都不算快打
                if (glideState != GlideState.Gliding && id < MAX_POINTERS &&
                    letterKeyAt(pointerDownX[id], pointerDownY[id]) != null
                ) lastTapUp = ev.eventTime
            }
        }
        val handled = dispatchTouch(ev)
        when (ev.actionMasked) {
            // 按键处理完（字母已经记进编码）才算松手
            MotionEvent.ACTION_POINTER_UP -> heldLetters.remove(ev.getPointerId(ev.actionIndex))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> heldLetters.clear()
        }
        return handled
    }

    /** 按着字母键的手指，按先后排 */
    private val pressedLetters = LinkedHashMap<Int, KeyView>()

    /** 两个拇指快打时常常后按的先松手；这时先让之前按下的字母上屏，免得 ni 打成 in */
    private fun keepOrder(ev: MotionEvent) {
        val i = ev.actionIndex
        val id = ev.getPointerId(i)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) pressedLetters.clear()
                pressedLetters.remove(id)
                if (id !in 0 until MAX_POINTERS) return
                val key = letterKeyAt(ev.getX(i) + shiftX[id], ev.getY(i) + shiftY[id]) ?: return
                if (key !in pressedLetters.values) pressedLetters[id] = key
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (pressedLetters.keys.firstOrNull() != id) {
                    val mine = id in pressedLetters
                    // 松手的不是字母（比如空格）时，按下的先后要看时间；字母键总是先于它按下才会留在这里
                    for ((p, key) in pressedLetters.entries.toList()) {
                        if (p == id) break
                        if (!mine && pointerDownTime[p] > pointerDownTime[id.coerceIn(0, MAX_POINTERS - 1)]) continue
                        lastTapX = pointerDownX[p]
                        lastTapY = pointerDownY[p]
                        lastTapHit = pointerHit[p]
                        if (key.releaseEarly(ev.eventTime)) {
                            pressedLetters.remove(p)
                            heldLetters.remove(p)
                        }
                    }
                    if (id in 0 until MAX_POINTERS) {
                        lastTapX = pointerDownX[id]
                        lastTapY = pointerDownY[id]
                        lastTapHit = pointerHit[id]
                    }
                }
                pressedLetters.remove(id)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pressedLetters.clear()
        }
    }

    /** 交给按键处理；落点被纠正过的手指用挪过的坐标 */
    private fun toKeys(ev: MotionEvent): Boolean {
        keepOrder(ev)
        val moved = shifted(ev) ?: return super.dispatchTouchEvent(ev)
        return super.dispatchTouchEvent(moved).also { moved.recycle() }
    }

    private fun dispatchTouch(ev: MotionEvent): Boolean {
        // 记录每根手指的按下落点；按键在抬起时才触发，双拇指交替快打时
        // 抬起的往往不是最后按下的那根手指，所以要按 pointerId 取回它自己的落点
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = ev.actionIndex
                val id = ev.getPointerId(i)
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) heldLetters.clear()
                if (id in 0 until MAX_POINTERS) {
                    pointerDownX[id] = ev.getX(i) + twinOffset(ev.getX(i), ev.getY(i))
                    pointerDownY[id] = ev.getY(i)
                    pointerDownTime[id] = ev.eventTime
                    retarget(id, ev.getX(i), ev.getY(i))
                }
                lastTapHit = if (id in 0 until MAX_POINTERS) pointerHit[id] else SmartTarget.NO_HIT
                lastTapX = ev.getX(i) + twinOffset(ev.getX(i), ev.getY(i))
                lastTapY = ev.getY(i)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = ev.getPointerId(ev.actionIndex)
                if (id in 0 until MAX_POINTERS) {
                    lastTapX = pointerDownX[id]
                    lastTapY = pointerDownY[id]
                    lastTapHit = pointerHit[id]
                }
            }
        }
        val mode = glideMode
        if (mode == null || (glideState != GlideState.Gliding && (isSplit || !prefs.keyboard.glideNow))) {
            return toKeys(ev)
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                glideN = 0
                glidePathLen = 0f
                glideLeftStart = false
                trailVisible = false
                val key = letterKeyAt(ev.x, ev.y)
                val id0 = ev.getPointerId(0)
                glideStartKey = key
                glidePressedKey = if (key != null && id0 in 0 until MAX_POINTERS) {
                    letterKeyAt(ev.x + shiftX[id0], ev.y + shiftY[id0]) ?: key
                } else {
                    key
                }
                glidePointerId = id0
                glideDownTime = ev.eventTime
                glideState =
                    // the word list may still be loading: the gesture is decoded once it is ready
                    if (key != null) GlideState.Tracking else GlideState.Rejected
                glideAdd(ev.x, ev.y, ev.eventTime)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (glideState == GlideState.Gliding) {
                    val i = ev.actionIndex
                    val id = ev.getPointerId(i)
                    val secondKey = letterKeyAt(ev.getX(i), ev.getY(i))
                    val otherLetter = secondKey != null && secondKey !== glideStartKey && secondKey !== glidePressedKey
                    if (glidePressedKey != null && GlideGate.shouldRecoverAsOverlapTap(
                            glidePathLen, ev.eventTime - glideDownTime, glideGeometry()?.keyW ?: 0f, otherLetter
                        )
                    ) {
                        return recoverEarlyGlide(ev, i, id)
                    }
                    return true
                }
                glideState = GlideState.Rejected
            }
            MotionEvent.ACTION_MOVE -> {
                val i = ev.findPointerIndex(glidePointerId)
                when (glideState) {
                    GlideState.Tracking -> if (i >= 0) {
                        glideAddMove(ev, i)
                        glideCheckStart(ev)
                        if (glideState == GlideState.Gliding) return true
                    }
                    GlideState.Gliding -> {
                        if (i >= 0) glideAddMove(ev, i)
                        val now = ev.eventTime
                        if (glideN >= 2 && glideN != lastGlidePreviewN && now - lastGlidePreviewTime >= 45L) {
                            lastGlidePreviewTime = now
                            lastGlidePreviewN = glideN
                            glideGeometry()?.let { onGlideProgress(glideXY.copyOf(2 * glideN), glideN, it) }
                        }
                        if (trailVisible) invalidate()
                        return true
                    }
                    else -> {}
                }
            }
            MotionEvent.ACTION_POINTER_UP -> if (glideState == GlideState.Gliding) {
                if (ev.getPointerId(ev.actionIndex) == glidePointerId) {
                    glideAdd(ev.getX(ev.actionIndex), ev.getY(ev.actionIndex), ev.eventTime)
                    finishGlide(true)
                }
                return true
            }
            MotionEvent.ACTION_UP -> if (glideState == GlideState.Gliding) {
                glideAdd(ev.x, ev.y, ev.eventTime)
                finishGlide(true)
                return true
            } else {
                glideState = GlideState.Idle
                glidePressedKey = null
            }
            MotionEvent.ACTION_CANCEL -> if (glideState == GlideState.Gliding) {
                finishGlide(false)
                return true
            } else {
                glideState = GlideState.Idle
                glidePressedKey = null
            }
        }
        return toKeys(ev)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!trailVisible || glideN < 2) return
        val now = SystemClock.uptimeMillis()
        // first point that is still visible
        var first = glideN
        for (i in 0 until glideN) if (now - glideT[i] < TrailMillis) { first = i; break }
        val count = glideN - first
        if (count < 2) {
            if (glideState != GlideState.Gliding) trailVisible = false
            else postInvalidateOnAnimation()
            return
        }
        if (trailL.size < 2 * count) {
            trailL = FloatArray(4 * count); trailR = FloatArray(4 * count)
        }
        val xy = glideXY
        // a tapered ribbon: offset every point along its normal by half of its width (older = thinner)
        for (k in 0 until count) {
            val i = first + k
            val a = maxOf(i - 1, first)
            val b = minOf(i + 1, glideN - 1)
            var nx = -(xy[2 * b + 1] - xy[2 * a + 1])
            var ny = xy[2 * b] - xy[2 * a]
            val len = hypot(nx, ny)
            if (len > 0f) { nx /= len; ny /= len } else { nx = 0f; ny = 0f }
            val f = 1f - (now - glideT[i]).toFloat() / TrailMillis
            val half = trailWidth * 0.5f * f.coerceIn(0f, 1f)
            trailL[2 * k] = xy[2 * i] + nx * half; trailL[2 * k + 1] = xy[2 * i + 1] + ny * half
            trailR[2 * k] = xy[2 * i] - nx * half; trailR[2 * k + 1] = xy[2 * i + 1] - ny * half
        }
        trailPath.rewind()
        trailPath.moveTo(trailL[0], trailL[1])
        for (k in 1 until count) trailPath.lineTo(trailL[2 * k], trailL[2 * k + 1])
        for (k in count - 1 downTo 0) trailPath.lineTo(trailR[2 * k], trailR[2 * k + 1])
        trailPath.close()
        val hx = xy[2 * glideN - 2]
        val hy = xy[2 * glideN - 1]
        val headF = (1f - (now - glideT[glideN - 1]).toFloat() / TrailMillis).coerceIn(0f, 1f)
        // draw everything opaque into one layer, then apply the alpha once: no darker joints
        val save = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), trailAlpha)
        canvas.drawPath(trailPath, trailPaint)
        canvas.drawCircle(hx, hy, trailWidth * 0.5f * headF, trailPaint)
        canvas.restoreToCount(save)
        postInvalidateOnAnimation()
    }

    companion object {
        private const val TrailMillis = 320L
        private const val MAX_POINTERS = 32
    }

    private fun findTargetChild(x: Float, y: Float): View? {
        val y0 = y.roundToInt()
        // assume all rows have equal height
        val row = keyRows.getOrNull(y0 * keyRows.size / bounds.height()) ?: return null
        val x1 = x.roundToInt() + bounds.left
        val y1 = y0 + bounds.top
        spanKeys.forEach { if (it.view.bounds.contains(x1, y1)) return it.view }
        return row.children.find {
            if (it !is KeyView || it.visibility != View.VISIBLE) false else it.bounds.contains(x1, y1)
        }
    }

    private fun transformMotionEventToChild(
        child: View,
        event: MotionEvent,
        action: Int,
        pointerIndex: Int
    ): MotionEvent {
        if (child !is KeyView) {
            Timber.w("child view is not KeyView when transforming MotionEvent $event")
            return event
        }
        val childX = event.getX(pointerIndex) + bounds.left - child.bounds.left
        val childY = event.getY(pointerIndex) + bounds.top - child.bounds.top
        return MotionEvent.obtain(
            event.downTime, event.eventTime, action,
            childX, childY, event.getPressure(pointerIndex), event.getSize(pointerIndex),
            event.metaState, event.xPrecision, event.yPrecision,
            event.deviceId, event.edgeFlags
        )
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        // intercept ACTION_DOWN and all following events will go to parent's onTouchEvent
        return if (vivoKeypressWorkaround && ev.actionMasked == MotionEvent.ACTION_DOWN) true
        else super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (vivoKeypressWorkaround) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // 单手模式换边时键盘只移动、不改大小，onSizeChanged 不会来，这里重新量一次
                    getLocationInWindow(tmpLoc)
                    bounds.set(tmpLoc[0], tmpLoc[1], tmpLoc[0] + width, tmpLoc[1] + height)
                    val target = findTargetChild(event.x, event.y) ?: return false
                    touchTarget[event.getPointerId(0)] = target
                    target.dispatchTouchEvent(
                        transformMotionEventToChild(target, event, MotionEvent.ACTION_DOWN, 0)
                    )
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val i = event.actionIndex
                    val target = findTargetChild(event.getX(i), event.getY(i)) ?: return false
                    touchTarget[event.getPointerId(i)] = target
                    target.dispatchTouchEvent(
                        transformMotionEventToChild(target, event, MotionEvent.ACTION_DOWN, i)
                    )
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    for (i in 0 until event.pointerCount) {
                        val target = touchTarget[event.getPointerId(i)] ?: continue
                        target.dispatchTouchEvent(
                            transformMotionEventToChild(target, event, MotionEvent.ACTION_MOVE, i)
                        )
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val i = event.actionIndex
                    val pid = event.getPointerId(i)
                    val target = touchTarget[event.getPointerId(i)] ?: return false
                    target.dispatchTouchEvent(
                        transformMotionEventToChild(target, event, MotionEvent.ACTION_UP, i)
                    )
                    touchTarget.remove(pid)
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val i = event.actionIndex
                    val pid = event.getPointerId(i)
                    val target = touchTarget[event.getPointerId(i)] ?: return false
                    target.dispatchTouchEvent(
                        transformMotionEventToChild(target, event, MotionEvent.ACTION_UP, i)
                    )
                    touchTarget.remove(pid)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    // 整次触摸作废：所有按着的键都要松开，不只是第一根手指的
                    touchTarget.values.toList().forEach { target ->
                        target.dispatchTouchEvent(
                            transformMotionEventToChild(target, event, MotionEvent.ACTION_CANCEL, 0)
                        )
                    }
                    touchTarget.clear()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    @CallSuper
    protected open fun onAction(
        action: KeyAction,
        source: KeyActionListener.Source = KeyActionListener.Source.Keyboard
    ) {
        keyActionListener?.onKeyAction(action, source)
    }

    @CallSuper
    protected open fun onPopupAction(action: PopupAction) {
        popupActionListener?.onPopupAction(action)
    }

    /** 长按字母键时小窗里放什么；null 是不弹 */
    protected open fun letterMenu(menu: KeyDef.Popup.Keyboard): KeyDef.Popup.Keyboard? = menu

    private fun onPopupChangeFocus(viewId: Int, x: Float, y: Float): Boolean {
        val changeFocusAction = PopupAction.ChangeFocusAction(viewId, x, y)
        popupActionListener?.onPopupAction(changeFocusAction)
        return changeFocusAction.outResult
    }

    private fun onPopupTrigger(viewId: Int): Boolean {
        val triggerAction = PopupAction.TriggerAction(viewId)
        // ask popup keyboard whether there's a pending KeyAction
        onPopupAction(triggerAction)
        if (triggerAction.outSelf) {
            // 选的就是这个键自己，和点一下走同一条路，大小写、临时英文都不会错
            pressActions.entries.firstOrNull { it.key.id == viewId }?.let { onAction(it.value) }
            onPopupAction(PopupAction.DismissAction(viewId))
            return true
        }
        val action = triggerAction.outAction ?: return false
        onAction(action, KeyActionListener.Source.Popup)
        onPopupAction(PopupAction.DismissAction(viewId))
        return true
    }

    open fun onAttach() {
        // do nothing by default
    }

    open fun onReturnDrawableUpdate(@DrawableRes returnDrawable: Int) {
        // do nothing by default
    }

    open fun onPunctuationUpdate(mapping: Map<String, String>) {
        // do nothing by default
    }

    open fun onInputMethodUpdate(ime: InputMethodEntry) {
        // do nothing by default
    }

    open fun onDetach() {
        // do nothing by default
    }

}