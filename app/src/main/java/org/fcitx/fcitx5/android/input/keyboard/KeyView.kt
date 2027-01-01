/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.View
import android.widget.ImageView
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.annotation.FloatRange
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.updateLayoutParams
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePrefs.PunctuationPosition
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.keyboard.KeyDef.Appearance.Border
import org.fcitx.fcitx5.android.input.keyboard.KeyDef.Appearance.Variant
import org.fcitx.fcitx5.android.utils.styledFloat
import org.fcitx.fcitx5.android.utils.unset
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerInParent
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.parentId
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.existingOrNewId
import splitties.views.imageResource
import splitties.views.padding
import kotlin.math.min
import kotlin.math.roundToInt

abstract class KeyView(ctx: Context, val theme: Theme, val def: KeyDef.Appearance) :
    CustomGestureView(ctx) {

    val bordered: Boolean
    val borderStroke: Boolean
    val rippled: Boolean
    var radius: Float
        private set
    var hMargin: Int
        private set
    var vMargin: Int
        private set
    private val isPill: Boolean

    /** 功能键字色：键没有自己的底色时，直接写在字母键底色或面板上 */
    val altTextColor: Int = when {
        !ThemeManager.prefs.keyBorder.getValue() || def.border == Border.Off -> theme.altTextOnPanel
        def.variant == Variant.AltForeground -> theme.altTextOnKey
        else -> theme.altKeyTextColor
    }
    private val hasExplicitMarginOverride: Boolean

    protected fun isLandscapeFor(orientation: Int = resources.configuration.orientation): Boolean =
        orientation == Configuration.ORIENTATION_LANDSCAPE &&
                !AppPrefs.getInstance().keyboard.floatingNow

    protected val isLandscapeMode: Boolean
        get() = isLandscapeFor()

    init {
        val prefs = ThemeManager.prefs
        bordered = prefs.keyBorder.getValue()
        borderStroke = prefs.keyBorderStroke.getValue()
        rippled = prefs.keyRippleEffect.getValue()
        // Gboard style: return / layout switch keys are pill shaped (GradientDrawable clamps radius to half height)
        // 九键的「ABC」是字母键（AltText），不是切回字母键盘的键，不能当胶囊画
        val pillStyle = if (!def.splitKey) prefs.letterKeyPill() else when (val shape = BottomRow.shapeNow()) {
            BottomRow.Shape.LeftRound -> def.leftSplit
            else -> shape.pill ?: prefs.letterKeyPill()
        }
        isPill = !KeyMarginOverride.noPill && pillStyle && (def.splitKey || def.frame?.pill == true || def.viewId == R.id.button_return ||
                (def is KeyDef.Appearance.Text && def !is KeyDef.Appearance.AltText &&
                        def.displayText in setOf("?123", "ABC", "返回")))
        radius = if (isPill) dp(100f) else dp(KeyMarginOverride.radiusDp ?: prefs.letterKeyRadiusDp().toFloat())
        val landscape = isLandscapeMode
        val hMarginPref =
            if (landscape) prefs.keyHorizontalMarginLandscape else prefs.keyHorizontalMargin
        val vMarginPref =
            if (landscape) prefs.keyVerticalMarginLandscape else prefs.keyVerticalMargin
        val override = KeyMarginOverride.dp
        hasExplicitMarginOverride = override != null
        hMargin = if (!def.margin || def.frame != null) 0 else if (override != null) dp(override).toInt() else dp(hMarginPref.getValue())
        vMargin = if (!def.margin || def.frame != null) 0 else if (override != null) dp(override).toInt() else dp(vMarginPref.getValue())
    }

    private val cachedLocation = intArrayOf(0, 0)
    private val cachedBounds = Rect()
    private var boundsValid = false
    val bounds: Rect
        get() = cachedBounds.also {
            if (!boundsValid) updateBounds()
        }

    /**
     * KeyView content left margin, in percentage of parent width
     */
    @FloatRange(0.0, 1.0)
    var layoutMarginLeft = 0f

    /**
     * KeyView content right margin, in percentage of parent width
     */
    @FloatRange(0.0, 1.0)
    var layoutMarginRight = 0f

    /**
     * [KeyView] contains 2 parts: `TouchEventView` and `AppearanceView`.
     *
     * `TouchEventView` is the outer [CustomGestureView] that handles touch events.
     *
     * `AppearanceView` in the inner [ConstraintLayout], it can be smaller than its parent,
     * and holds the [bounds] for popup.
     */
    protected val appearanceView = constraintLayout {
        // sync any state from parent
        isDuplicateParentStateEnabled = true
    }

    init {
        // trigger setEnabled(true)
        isEnabled = true
        isClickable = true
        isHapticFeedbackEnabled = false
        if (def.viewId > 0) {
            id = def.viewId
        }
        applyBackgroundAndHighlight()
        add(appearanceView, lParams(matchParent, matchParent))
    }

    private fun applyBackgroundAndHighlight() {
        // key border
        if ((bordered && def.border != Border.Off) || def.border == Border.On) {
            val bkgColor = when (def.variant) {
                Variant.Normal, Variant.AltForeground -> theme.keyBackgroundColor
                Variant.Alternative -> theme.altKeyBackgroundColor
                Variant.Accent -> theme.accentKeyBackgroundColor
            }
            val frame = def.frame
            if (frame != null) {
                appearanceView.background = frameDrawable(frame, bkgColor)
                setupPressHighlight()
                return
            }
            val borderOrShadowWidth = dp(1)
            // background: key border
            appearanceView.background = if (borderStroke) borderedKeyBackgroundDrawable(
                bkgColor, theme.keyShadowColor,
                radius, borderOrShadowWidth, hMargin, vMargin, def.splitCorner
            ) else shadowedKeyBackgroundDrawable(
                bkgColor, theme.keyShadowColor,
                radius, borderOrShadowWidth, hMargin, vMargin, def.splitCorner
            )
            // foreground: press highlight or ripple
            setupPressHighlight()
        } else {
            // normal press highlight for keys without special background
            // special background is handled in `onSizeChanged()`
            if (def.border != Border.Special) {
                setupPressHighlight()
            }
        }
    }

    fun applyLayoutMetrics(hMarginPx: Int, vMarginPx: Int, radiusPx: Float) {
        if (def.frame != null) {
            if (!isPill && radius != radiusPx) {
                radius = radiusPx
                applyBackgroundAndHighlight()
            }
            onMarginsUpdated()
            return
        }
        val targetH = if (!def.margin) 0 else if (hasExplicitMarginOverride) hMargin else hMarginPx
        val targetV = if (!def.margin) 0 else if (hasExplicitMarginOverride) vMargin else vMarginPx
        val targetR = if (isPill) dp(100f) else radiusPx
        if (targetH == hMargin && targetV == vMargin && targetR == radius) {
            // 横屏切换悬浮模式时边距配置可能碰巧相等，仍需刷新副标与上下间距布局
            onMarginsUpdated()
            return
        }
        hMargin = targetH
        vMargin = targetV
        radius = targetR
        applyBackgroundAndHighlight()
        onMarginsUpdated()
    }

    protected open fun onMarginsUpdated() {}

    /** @param shape 高亮的形状，和键面一致；不传就按这个键的边距和圆角 */
    private fun setupPressHighlight(mask: Drawable? = null, shape: ((Path, Rect) -> Unit)? = null) {
        appearanceView.foreground = if (rippled) {
            PressRipple(
                theme.keyPressHighlightColor,
                !AppPrefs.getInstance().advanced.disableAnimation.getValue(),
                shape ?: highlightShape()
            )
        } else if (bordered && borderStroke && def.frame == null) {
            StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    borderedKeyBackgroundDrawable(
                        Color.TRANSPARENT, theme.keyShadowColor,
                        radius, dp(2), hMargin, vMargin, def.splitCorner
                    )
                )
            }
        } else {
            StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    // use mask drawable as highlight directly
                    mask ?: highlightMaskDrawable(theme.keyPressHighlightColor)
                )
            }
        }
    }

    private fun frameDrawable(f: KeyFrame, @ColorInt color: Int): Drawable = frameDrawable(
        dp(f.left).roundToInt(), dp(f.top).roundToInt(), dp(f.right).roundToInt(), dp(f.bottom).roundToInt(),
        radius, f.corners, color
    )

    private fun highlightShape(): (Path, Rect) -> Unit {
        val r = radius
        if (bordered && def.splitCorner != KeyFrame.ALL) {
            val h = hMargin
            val v = vMargin
            return { path, b -> path.addRound(b.left + h, b.top + v, b.right - h, b.bottom - v, r, def.splitCorner) }
        }
        val f = def.frame ?: return insetRoundShape(hMargin, vMargin, if (bordered) r else 0f)
        val l = dp(f.left).roundToInt()
        val t = dp(f.top).roundToInt()
        val rt = dp(f.right).roundToInt()
        val bt = dp(f.bottom).roundToInt()
        return { path, b -> path.addRound(b.left + l, b.top + t, b.right - rt, b.bottom - bt, r, f.corners) }
    }

    private fun highlightMaskDrawable(@ColorInt color: Int): Drawable {
        def.frame?.let { return frameDrawable(it, color) }
        return if (bordered) frameDrawable(hMargin, vMargin, hMargin, vMargin, radius, def.splitCorner, color)
        else InsetDrawable(ColorDrawable(color), hMargin, vMargin, hMargin, vMargin)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        appearanceView.alpha = if (enabled) 1f else styledFloat(android.R.attr.disabledAlpha)
    }

    fun invalidateBounds() {
        boundsValid = false
    }

    fun updateBounds() {
        val (x, y) = cachedLocation.also { appearanceView.getLocationInWindow(it) }
        cachedBounds.set(x, y, x + appearanceView.width, y + appearanceView.height)
        boundsValid = true
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        boundsValid = false
        if (layoutMarginLeft != 0f || layoutMarginRight != 0f) {
            val w = right - left
            val h = bottom - top
            val layoutWidth = (w * (1f - layoutMarginLeft - layoutMarginRight)).roundToInt()
            appearanceView.updateLayoutParams<LayoutParams> {
                leftMargin = (w * layoutMarginLeft).roundToInt()
                rightMargin = (w * layoutMarginRight).roundToInt()
            }
            // sets `measuredWidth` and `measuredHeight` of `AppearanceView`
            // https://developer.android.com/guide/topics/ui/how-android-draws#measure
            appearanceView.measure(
                MeasureSpec.makeMeasureSpec(layoutWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            )
        }
        super.onLayout(changed, left, top, right, bottom)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (bordered) return
        when (def.viewId) {
            R.id.button_space -> {
                val bkgRadius = dp(3f)
                val minHeight = dp(26)
                val hInset = dp(10)
                val vInset = if (h < minHeight) 0 else min((h - minHeight) / 2, dp(16))
                appearanceView.background = insetRadiusDrawable(
                    hInset, vInset, bkgRadius, theme.spaceBarColor
                )
                // InsetDrawable sets padding to container view; remove padding to prevent text from bing clipped
                appearanceView.padding = 0
                // apply press highlight for background area
                setupPressHighlight(
                    insetRadiusDrawable(hInset, vInset, bkgRadius, theme.keyPressHighlightColor),
                    insetRoundShape(hInset, vInset, bkgRadius)
                )
            }
            R.id.button_return -> {
                val drawableSize = min(min(w, h), dp(35))
                val hInset = (w - drawableSize) / 2
                val vInset = (h - drawableSize) / 2
                appearanceView.background = insetOvalDrawable(
                    hInset, vInset, theme.accentKeyBackgroundColor
                )
                appearanceView.padding = 0
                setupPressHighlight(
                    insetOvalDrawable(hInset, vInset, theme.keyPressHighlightColor)
                ) { path, b ->
                    path.addOval(
                        (b.left + hInset).toFloat(), (b.top + vInset).toFloat(),
                        (b.right - hInset).toFloat(), (b.bottom - vInset).toFloat(), Path.Direction.CW
                    )
                }
            }
        }
    }
}

@SuppressLint("ViewConstructor")
open class TextKeyView(ctx: Context, theme: Theme, def: KeyDef.Appearance.Text) :
    KeyView(ctx, theme, def) {
    val mainText = view(::AutoScaleTextView) {
        isClickable = false
        isFocusable = false
        background = null
        text = def.displayText
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, def.textSize)
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
        // 使用 Google Sans 常规字重绘制；Paint.Style.FILL_AND_STROKE 会导致部分自相交字形（如大写 Q 与数字 4）内部被填实
        setTypeface(GboardFont.get(context) ?: typeface, def.textStyle)
        setTextColor(
            when (def.variant) {
                Variant.Normal -> theme.keyTextColor
                Variant.AltForeground, Variant.Alternative -> altTextColor
                Variant.Accent -> theme.accentKeyTextColor
            }
        )
    }

    init {
        appearanceView.apply {
            add(mainText, lParams(wrapContent, wrapContent) {
                centerInParent()
            })
        }
    }

    /** 用户自己调的字母大小；空格上的方案名、「?123」这类功能键不跟着变 */
    private val userScale =
        if (def.viewId == R.id.button_space || def.variant != KeyDef.Appearance.Variant.Normal) 1f else ThemeManager.prefs.keyTextScale.getValue() / 100f

    /** 排版决定的字母大小，和 [fit]、[userScale] 相乘后才是真正的缩放 */
    protected var mainScale = 1f
        set(value) {
            field = value
            mainText.scaleX = value * fit * userScale
            mainText.scaleY = mainText.scaleX
        }

    /** 键太矮（匈牙利语五行、键盘高度调得很低）时按比例缩小，字母才不会和角上的小字叠在一起 */
    protected var fit = 1f
        private set

    init {
        if (userScale != 1f) mainScale = 1f
    }

    protected open fun onFitChanged() {
        mainScale = mainScale
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val now = keyTextFit(
            (h - vMargin * 2) / resources.displayMetrics.density,
            isLandscapeFor(resources.configuration.orientation)
        )
        if (now == fit) return
        fit = now
        onFitChanged()
    }

    private var signatureDot: View? = null

    /** A tiny dot right after the label (used as a subtle signature on the space bar) */
    fun setSignatureDot(@ColorInt color: Int?, sizeDp: Float = 3f) {
        if (color == null || (def as? KeyDef.Appearance.ImageText)?.iconOnly == true) {
            signatureDot?.visibility = View.GONE
            return
        }
        val dot = signatureDot ?: View(context).also { v ->
            signatureDot = v
            appearanceView.addView(v, ConstraintLayout.LayoutParams(dp(sizeDp).toInt(), dp(sizeDp).toInt()).apply {
                startToEnd = mainText.existingOrNewId
                topToTop = mainText.existingOrNewId
                bottomToBottom = mainText.existingOrNewId
                marginStart = dp(5)
            })
        }
        dot.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(color)
        }
        dot.visibility = View.VISIBLE
    }
}

/** 键面高 [heightDp] 时文字缩到几成；横屏的键本来就矮，另有排版，不动 */
internal fun keyTextFit(heightDp: Float, landscape: Boolean): Float =
    if (landscape || heightDp <= 0f) 1f else (heightDp / 37f).coerceIn(0.7f, 1f)

private val KeyDef.Appearance.ImageText.iconOnly get() = iconOnlyDp > 0

@SuppressLint("ViewConstructor")
class AltTextKeyView(ctx: Context, theme: Theme, def: KeyDef.Appearance.AltText) :
    TextKeyView(ctx, theme, def) {

    val altText = view(::AutoScaleTextView) {
        isClickable = false
        isFocusable = false
        // Gboard style hint: crisp numeric hint weight
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
        setTypeface(GboardFont.get(context) ?: typeface, Typeface.NORMAL)
        text = def.altText
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
        setTextColor(
            when (def.variant) {
                Variant.Normal, Variant.AltForeground, Variant.Alternative -> theme.candidateCommentColor
                Variant.Accent -> theme.accentKeyTextColor
            }
        )
    }

    /** 用户给下滑指定的动作（「复制」等），比数字宽，单独排版以免压到字母 */
    private var actionHint = false

    // 要写在 init 前面：init 里排版时就会用到
    /** 上滑、下滑各不相同时，标在字母下面的那一个；没用到就不创建 */
    private var lowerText: AutoScaleTextView? = null
    private var lowerHint = ""

    /** 上下都有小字时字母留在中间，见 [org.fcitx.fcitx5.android.data.theme.ThemePrefs.DualHintLetter] */
    private var centered = false
    private var symbolHint = false
    private val altDef get() = def as KeyDef.Appearance.AltText

    init {
        appearanceView.apply {
            add(altText, lParams(wrapContent, wrapContent))
        }
        // 声调符号在字体里都贴着顶，挪到键的中间
        if (def.displayText in "ˇˋˊ˙") mainText.translationY = dp(9).toFloat()
        applyLayout(resources.configuration.orientation)
    }

    /** 写在字母下面的小字：下滑的内容，没有就写键名 */
    private val lower get() = lowerHint.ifEmpty { altDef.root }

    /**
     * [lower] 非空：[text] 是上滑的内容（空的就不标），[lower] 是下滑的内容
     * @param center 字母留在键的正中间，同一排的都一样高
     * @param symbol 用户换上来的符号：一直标着，和自带的数字一样大
     */
    fun setHint(text: String, action: Boolean, lower: String = "", center: Boolean = false, symbol: Boolean = false) {
        altText.text = text
        if (action == actionHint && lower == lowerHint && center == centered && symbol == symbolHint) return
        symbolHint = symbol
        actionHint = action
        lowerHint = lower
        centered = center
        applyLayout(resources.configuration.orientation)
    }

    /** 横屏的键又宽又矮：下面的小字放到右下角，不和字母抢高度 */
    private val lowerInCorner get() = isLandscapeFor(resources.configuration.orientation)

    private fun applyLowerText(show: Boolean) {
        if (!show) {
            lowerText?.visibility = View.GONE
            return
        }
        val view = lowerText ?: view(::AutoScaleTextView) {
            isClickable = false
            isFocusable = false
            setTypeface(GboardFont.get(context) ?: typeface, Typeface.NORMAL)
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
            setTextColor(altText.textColors)
        }.also {
            lowerText = it
            appearanceView.addView(it, ConstraintLayout.LayoutParams(wrapContent, wrapContent).apply {
                leftToLeft = parentId
                rightToRight = parentId
                bottomToBottom = parentId
            })
        }
        val corner = lowerInCorner
        view.text = lower
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (lower.length > 1) 8.5f else 10.5f)
        view.updateLayoutParams<ConstraintLayout.LayoutParams> {
            bottomMargin = vMargin + if (corner) dp(2) else dp(1)
            leftToLeft = if (corner) unset else parentId
            rightMargin = if (corner) hMargin + dp(4) else 0
        }
        view.visibility = View.VISIBLE
    }

    /** @param above 小字放在字母正上方，而不是右上角 */
    private fun applyUpperAltTextPosition(digitsOnly: Boolean, above: Boolean = false) {
        val hint = (def as KeyDef.Appearance.AltText).altText
        val hasDigitHint = hint.length == 1 && hint[0].isDigit()
        val both = lower.isNotEmpty()
        // 「粘贴」这样的词要排小一点；换上来的单个符号和数字一样大
        val word = actionHint && !symbolHint
        // 横屏的键太矮，字母上面放不下，照旧靠右上
        val top = above && !lowerInCorner
        val middle = !lowerInCorner && (centered || top && both)
        val shown = hasDigitHint || actionHint || !digitsOnly || lowerHint.isNotEmpty() || altDef.alwaysHint
        mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
            // reset
            topMargin = 0
            bottomToTop = unset
            // set
            topToTop = parentId
            bottomToBottom = parentId
            // 给右上角数字提示留出安全间距，避免开启大写锁定时与大写字母（如 Q/W/O/U）撞在一起
            verticalBias = when {
                middle -> 0.5f
                // 上下都有小字：字母往上让一点
                both && !lowerInCorner -> 0.15f
                top && shown -> 0.62f
                word -> 0.65f
                shown -> 0.57f
                else -> 0.5f
            }
        }
        // Gboard style: only show digit hints (number row); symbols stay reachable by swipe / long press
        altText.visibility = if (shown) View.VISIBLE else View.GONE
        applyLowerText(both)
        // 下面还要写一行小字：字母缩一点，q、g、y 的尾巴才不会压到
        // 选了「居中」时整个键盘一起缩，同一排才一样大
        mainScale = if ((both || centered) && !lowerInCorner) 0.84f else 1f
        altText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (word) 8.5f else 10.5f)
        altText.updateLayoutParams<ConstraintLayout.LayoutParams> {
            // reset
            bottomToBottom = unset; bottomMargin = 0
            // set
            // 圆角大的时候角标往里收，免得数字跑到圆角外面（离角 0.3 倍半径以内会被圆弧切到）
            val cornerInset = 0.3f * minOf(radius, dp(28f).toFloat())
            topToTop = parentId
            rightToRight = parentId
            // 「粘贴」这种两个字的放正上方，不然会压到字母
            if (top || middle && word) {
                topMargin = vMargin + if (word) 0 else dp(1)
                leftToLeft = parentId
                rightMargin = 0
            } else {
                topMargin = vMargin + maxOf(if (word) 0f else dp(1.5f).toFloat(), cornerInset - dp(1.5f)).toInt()
                leftToLeft = unset
                rightMargin = hMargin + maxOf(dp(4).toFloat(), cornerInset).toInt()
            }
        }
    }

    private fun applyBottomAltTextPosition() {
        applyLowerText(false)
        mainScale = if (centered) 0.84f else 1f
        mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
            verticalBias = 0.5f
            topToTop = parentId
            // 选了「居中」：和上下都有小字的键一样高
            topMargin = if (centered) 0 else vMargin
            bottomToTop = if (centered) unset else altText.existingOrNewId
            bottomToBottom = if (centered) parentId else unset
        }
        altText.visibility = View.VISIBLE
        // 选了「居中」时字母低一些，小字也缩小放低，免得碰到 y、j 的尾巴
        altText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (centered) 10.5f else 11.5f)
        altText.updateLayoutParams<ConstraintLayout.LayoutParams> {
            // reset
            topToTop = unset; topMargin = 0
            rightMargin = 0
            // set
            leftToLeft = parentId
            rightToRight = parentId
            bottomToBottom = parentId; bottomMargin = vMargin + if (centered) dp(1) else dp(2)
        }
    }

    private fun applyNoAltTextPosition() {
        val named = altDef.root.isNotEmpty()
        applyLowerText(named)
        mainScale = 1f
        mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
            // reset
            topMargin = 0
            bottomToTop = unset
            verticalBias = if (named && !lowerInCorner) 0.2f else 0.5f
            // set
            topToTop = parentId
            bottomToBottom = parentId
        }
        altText.visibility = View.GONE
    }

    private fun applyLayout(orientation: Int) {
        if (!actionHint && lowerHint.isEmpty() && (def as KeyDef.Appearance.AltText).altText.isEmpty()) {
            applyNoAltTextPosition()
            return
        }
        when (ThemeManager.prefs.punctuationPosition.getValue()) {
            PunctuationPosition.Bottom -> if (isLandscapeFor(orientation) || lower.isNotEmpty()) {
                applyUpperAltTextPosition(digitsOnly = false)
            } else {
                applyBottomAltTextPosition()
            }
            PunctuationPosition.TopRight -> applyUpperAltTextPosition(digitsOnly = false)
            PunctuationPosition.TopRightDigits -> applyUpperAltTextPosition(digitsOnly = true)
            PunctuationPosition.Top -> applyUpperAltTextPosition(digitsOnly = false, above = true)
            PunctuationPosition.None -> applyNoAltTextPosition()
        }
    }

    override fun onFitChanged() {
        super.onFitChanged()
        altText.scaleX = fit
        altText.scaleY = fit
        altText.translationY = -dp(6) * (1f - fit)
    }

    override fun onMarginsUpdated() {
        applyLayout(resources.configuration.orientation)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        val place = ThemeManager.prefs.punctuationPosition.getValue()
        // 放右上角的横竖屏一样，不用重排
        if (lower.isEmpty() && !centered && place != PunctuationPosition.Bottom && place != PunctuationPosition.Top) return
        applyLayout(newConfig.orientation)
    }
}

@SuppressLint("ViewConstructor")
class ImageKeyView(ctx: Context, theme: Theme, def: KeyDef.Appearance.Image) :
    KeyView(ctx, theme, def) {
    val img = imageView { configure(theme, def.src, def.variant, altTextColor) }

    init {
        // Gboard style icon sizes
        val size = when (def.viewId) {
            R.id.button_return -> dp(30)
            R.id.button_caps -> dp(29)
            R.id.button_backspace -> dp(36)
            R.id.button_lang -> dp(25)
            else -> wrapContent
        }
        appearanceView.apply {
            add(img, lParams(size, size) {
                centerInParent()
            })
        }
    }
}

private fun ImageView.configure(theme: Theme, @DrawableRes src: Int, variant: Variant, @ColorInt altColor: Int) = apply {
    isClickable = false
    isFocusable = false
    imageTintList = ColorStateList.valueOf(
        when (variant) {
            Variant.Normal -> theme.keyTextColor
            Variant.AltForeground, Variant.Alternative -> altColor
            Variant.Accent -> theme.accentKeyTextColor
        }
    )
    imageResource = src
}

@SuppressLint("ViewConstructor")
class ImageTextKeyView(ctx: Context, theme: Theme, private val imageDef: KeyDef.Appearance.ImageText) :
    TextKeyView(ctx, theme, imageDef) {
    val img = imageView {
        configure(theme, imageDef.src, imageDef.variant, altTextColor)
    }

    init {
        if (imageDef.iconOnly) {
            val size = dp(imageDef.iconOnlyDp)
            appearanceView.apply { add(img, lParams(size, size) { centerInParent() }) }
            mainText.visibility = View.GONE
        } else {
            placeIconAboveText()
        }
    }

    private fun placeIconAboveText() {
        appearanceView.apply {
            add(img, lParams(dp(13), dp(13)))
        }
        mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
            centerHorizontally()
            bottomToBottom = parentId
            bottomMargin = vMargin + dp(4)
            topToTop = unset
        }
        img.updateLayoutParams<ConstraintLayout.LayoutParams> {
            centerHorizontally()
            topToTop = parentId
        }
        updateMargins(resources.configuration.orientation)
    }

    private fun updateMargins(orientation: Int) {
        if (imageDef.iconOnly) return
        if (isLandscapeFor(orientation)) {
            mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
                bottomMargin = vMargin + dp(2)
            }
            img.updateLayoutParams<ConstraintLayout.LayoutParams> {
                topMargin = vMargin + dp(4)
            }
        } else {
            mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
                bottomMargin = vMargin + dp(4)
            }
            img.updateLayoutParams<ConstraintLayout.LayoutParams> {
                topMargin = vMargin + dp(8)
            }
        }
    }

    override fun onFitChanged() {
        super.onFitChanged()
        if (imageDef.iconOnly) return
        img.scaleX = fit
        img.scaleY = fit
        img.translationY = -dp(16) * (1f - fit)
        mainText.translationY = dp(24) * (1f - fit)
    }

    override fun onMarginsUpdated() {
        updateMargins(resources.configuration.orientation)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        updateMargins(newConfig.orientation)
    }
}
