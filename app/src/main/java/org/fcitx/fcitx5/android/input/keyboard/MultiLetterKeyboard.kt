/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 14 键 / 18 键拼音键盘（开启左侧选拼音时使用）。
 * - 左侧可滚动竖列：空闲时显示常用中文标点，输入代表字母串时实时列出可选拼音音节，
 *   点击音节后通过 PreeditEdit.pinTail / pinAt 通知引擎锁定精确拼音并筛选候选
 * - 左侧列采用相对父容器的物理坐标与 leftToLeft 约束，兼容 RTL、左右单手模式及悬浮缩放
 * - 底排沿用标准字母键盘底排，完整兼容底排自定义与语言键靠右等左右布局设置
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.Keep
import androidx.core.view.allViews
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.KeyStates
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.preedit.PreeditEdit
import splitties.dimensions.dp
import splitties.views.imageResource

@SuppressLint("ViewConstructor")
class MultiLetterKeyboard(
    context: Context,
    theme: Theme,
    val schema: MultiLetterPinyin.Schema
) : BaseKeyboard(
    context,
    theme,
    BottomRow.apply(MultiLetterPinyin.buildLayout(schema, withStrip = true), BottomRow.current())
), SyllablePickerKeyboard {

    /** 多字母按键不走滑行输入、分体键盘与盲打纠正 */
    override val glideMode: GlideTyping.Mode? get() = null
    override val splittable: Boolean get() = false
    override fun smartTargetContext(): String? = null

    val backspace: ImageKeyView by lazy { findViewById(R.id.button_backspace) }
    val lang: ImageKeyView by lazy { findViewById(R.id.button_lang) }
    val space: TextKeyView by lazy { findViewById(R.id.button_space) }
    val `return`: ImageKeyView by lazy { findViewById(R.id.button_return) }

    private val state = MultiLetterStripState(schema)

    private val showLangSwitchKey = AppPrefs.getInstance().keyboard.showLangSwitchKey

    @Keep
    private val showLangSwitchKeyListener = ManagedPreference.OnChangeListener<Boolean> { _, v ->
        lang.visibility = if (v) View.VISIBLE else View.GONE
    }

    private var shownIme: InputMethodEntry? = null
    private var chinesePunct = false

    private val punctKeys by lazy {
        allViews.filterIsInstance<TextKeyView>()
            .filter { (it.def as? KeyDef.Appearance.Text)?.displayText in setOf(",", ".") }
            .toList()
    }

    @Keep
    private val punctListener = ManagedPreference.OnChangeListener<Boolean> { _, _ -> updatePunct() }

    private fun updatePunct() {
        chinesePunct = shownIme?.let(PunctCaps::chinese) == true
        KeySwipeActions.english = shownIme?.let(LangGlyph::stateOf) == false
        punctKeys.forEach {
            PunctCaps.show(it, PunctCaps.of((it.def as KeyDef.Appearance.Text).displayText, chinesePunct))
        }
    }

    private val stripColumn by lazy {
        LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    }

    private val strip by lazy {
        val radius = dp(keyRadiusPrefDp())
        object : ScrollView(context) {
            var cellHeight = 0
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                val ch = (h / 4.3f).toInt().coerceAtLeast(dp(34))
                if (ch != cellHeight) {
                    cellHeight = ch
                    for (i in 0 until stripColumn.childCount) {
                        stripColumn.getChildAt(i).layoutParams.height = ch
                    }
                    stripColumn.requestLayout()
                }
            }
        }.apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = true
            scrollBarDefaultDelayBeforeFade = 600
            scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
            overScrollMode = View.OVER_SCROLL_NEVER
            background = GradientDrawable().apply {
                cornerRadius = radius
                setColor(theme.altKeyBackgroundColor)
            }
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            addView(stripColumn, FrameLayout.LayoutParams(-1, -2))
        }
    }

    private val stripRect = Rect()
    private var stripTouch = false

    override var onEditingChanged: ((PreeditEdit.Syllable?) -> Unit)? = null

    init {
        lang.visibility = if (showLangSwitchKey.getValue()) View.VISIBLE else View.GONE
        showLangSwitchKey.registerOnChangeListener(showLangSwitchKeyListener)
        AppPrefs.getInstance().internal.punctEnglish.registerOnChangeListener(punctListener)
        rebuildLeftStrip()
    }

    override fun onAttach() {
        state.reset()
        onEditingChanged?.invoke(null)
        rebuildLeftStrip()
    }

    override fun onDetach() {
        state.reset()
        onEditingChanged?.invoke(null)
        super.onDetach()
    }

    override fun onReturnDrawableUpdate(returnDrawable: Int) {
        `return`.img.imageResource = returnDrawable
    }

    override fun onInputMethodUpdate(ime: InputMethodEntry) {
        state.reset()
        onEditingChanged?.invoke(null)
        rebuildLeftStrip()
        space.mainText.text = TextKeyboard.spaceLabel(ime)
        space.setSignatureDot(0xB3D97757.toInt(), 3f)
        lang.showLanguage(ime)
        shownIme = ime
        updatePunct()
    }

    override fun editSyllable(syllable: PreeditEdit.Syllable?) {
        val before = state.editing
        val next = state.editSyllable(syllable)
        if (next == before) return
        onEditingChanged?.invoke(next)
        rebuildLeftStrip()
    }

    override fun onCompositionState(active: Boolean) {
        val hadEditing = state.editing != null
        val changed = state.onCompositionState(active)
        if (hadEditing && state.editing == null) onEditingChanged?.invoke(null)
        if (changed) rebuildLeftStrip()
    }

    override fun onAction(action: KeyAction, source: KeyActionListener.Source) {
        val hadEditing = state.editing != null
        val typingChinese = shownIme?.let(LangGlyph::stateOf) != false
        val changed = state.onKey(action, trackLetters = typingChinese)
        if (hadEditing && state.editing == null) onEditingChanged?.invoke(null)
        if (changed) rebuildLeftStrip()
        super.onAction(action, source)
    }

    private fun send(keys: List<KeySym>) = keys.forEach {
        super.onAction(KeyAction.SymAction(it, KeyStates.Virtual), KeyActionListener.Source.Keyboard)
    }

    private fun pickSyllable(syllable: String) {
        val hadEditing = state.editing != null
        val keys = state.pickSyllable(syllable)
        if (hadEditing && state.editing == null) onEditingChanged?.invoke(null)
        if (keys != null) send(keys)
        rebuildLeftStrip()
    }

    private fun rebuildLeftStrip() {
        stripColumn.removeAllViews()
        val cellH = (strip.height / 4.3f).toInt().coerceAtLeast(dp(38))
        val syllables = state.currentSyllables()
        if (syllables.isNotEmpty()) {
            for (syl in syllables) {
                stripColumn.addView(makeStripCell(syl, 16f) {
                    pickSyllable(syl)
                }, LinearLayout.LayoutParams(-1, cellH))
            }
        } else {
            for (sym in StripSymbols.T9.now()) {
                stripColumn.addView(makeStripCell(sym, 20f) {
                    super.onAction(KeyAction.CommitAction(StripSymbols.typed(sym)), KeyActionListener.Source.Keyboard)
                }, LinearLayout.LayoutParams(-1, cellH))
            }
        }
        strip.scrollTo(0, 0)
    }

    private fun makeStripCell(label: String, textSizeSp: Float, onTap: () -> Unit): TextView =
        StripCell(context, theme, onTap).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, textSizeSp)
            val ink = Rect().also { paint.getTextBounds(label, 0, label.length, it) }
            val shift = (paint.measureText(label) / 2f - ink.exactCenterX()).toInt()
            setPadding(maxOf(0, shift * 2), 0, maxOf(0, -shift * 2), 0)
            shrinkLong()
        }

    private fun computeStripRect(out: Rect): Boolean {
        val firstRow = getChildAt(0) as? ViewGroup ?: return false
        val thirdRow = getChildAt(2) as? ViewGroup ?: return false
        val firstRowKey = firstRow.getChildAt(0) as? KeyView ?: return false
        val thirdRowKey = thirdRow.getChildAt(0) as? KeyView ?: return false
        val left = firstRow.left + firstRowKey.left + firstRowKey.hMargin
        val top = firstRow.top + firstRowKey.top + firstRowKey.vMargin
        val right = firstRow.left + firstRowKey.right - firstRowKey.hMargin
        val bottom = thirdRow.top + thirdRowKey.bottom - thirdRowKey.vMargin
        if (right <= left || bottom <= top) return false
        out.set(left, top, right, bottom)
        return true
    }

    private fun layoutStrip() {
        val target = Rect()
        if (!computeStripRect(target)) return
        val firstRowKey = (getChildAt(0) as? ViewGroup)?.getChildAt(0) as? KeyView ?: return
        stripRect.set(target)
        (strip.background as? GradientDrawable)?.let { bg ->
            if (bg.cornerRadius != firstRowKey.radius) {
                bg.cornerRadius = firstRowKey.radius
                strip.invalidateOutline()
            }
        }
        val lp = LayoutParams(target.width(), target.height()).apply {
            topToTop = LayoutParams.PARENT_ID
            leftToLeft = LayoutParams.PARENT_ID
            leftMargin = target.left
            topMargin = target.top
        }
        if (strip.parent == null) addView(strip, lp) else strip.layoutParams = lp
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val probe = Rect()
        if (changed || strip.parent == null || (computeStripRect(probe) && probe != stripRect)) {
            post { layoutStrip() }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            stripTouch = strip.parent != null && stripRect.contains(ev.x.toInt(), ev.y.toInt())
        }
        if (stripTouch) {
            val e = MotionEvent.obtain(ev)
            e.offsetLocation(-stripRect.left.toFloat(), -stripRect.top.toFloat())
            strip.dispatchTouchEvent(e)
            e.recycle()
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                stripTouch = false
            }
            return true
        }
        return super.dispatchTouchEvent(ev)
    }
}
