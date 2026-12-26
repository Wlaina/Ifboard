/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 中文九键（T9 九宫格）键盘。
 * - 继承 BaseKeyboard，不启用滑行输入与盲打纠正（单键对应多字母）
 * - 左侧可滚动竖列：空闲时显示常用中文标点，输入数字串时实时列出可选拼音音节，
 *   点击音节后以精确字母 + 分词符替换对应数字前缀以缩小候选范围（依赖 t9.schema.yaml 的 derive 规则）
 * - 中间 3×3 大键（数字小、字母大），右侧退格 / 重输 / 回车，底部 ?123 / 语言 / 空格 / 逗号（长按表情）/ 句号
 *   语言键和逗号键各占半个数字键宽，空格正好从第一列中间到第三列中间，和上面的格子对齐
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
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
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.KeyStates
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.keyboard.KeyDef.Appearance.Variant
import org.fcitx.fcitx5.android.input.popup.PopupAction
import org.fcitx.fcitx5.android.input.preedit.PreeditEdit
import splitties.dimensions.dp
import splitties.views.imageResource

@SuppressLint("ViewConstructor")
class T9Keyboard(
    context: Context,
    theme: Theme
) : BaseKeyboard(context, theme, BottomRow.apply(Layout, BottomRow.current()).also {
    KeyMarginOverride.dp = 2.4f
    KeyMarginOverride.noPill = true
    KeyMarginOverride.radiusDp = ThemeManager.prefs.gridKeyRadiusDp().toFloat()
}) {

    init {
        KeyMarginOverride.dp = null
        KeyMarginOverride.noPill = false
        KeyMarginOverride.radiusDp = null
    }

    override fun keyRadiusPrefDp(): Float = ThemeManager.prefs.gridKeyRadiusDp().toFloat()

    /** 多字母按键不走滑行输入与盲打纠正 */
    override val glideMode: GlideTyping.Mode? get() = null
    override val splittable: Boolean get() = false
    override fun smartTargetContext(): String? = null

    val backspace: ImageKeyView by lazy { findViewById(R.id.button_backspace) }
    val lang: ImageKeyView by lazy { findViewById(R.id.button_lang) }
    val space: TextKeyView by lazy { findViewById(R.id.button_space) }
    val `return`: ImageKeyView by lazy { findViewById(R.id.button_return) }

    private val showLangSwitchKey = AppPrefs.getInstance().keyboard.showLangSwitchKey

    @Keep
    private val showLangSwitchKeyListener = ManagedPreference.OnChangeListener<Boolean> { _, v ->
        lang.visibility = if (v) View.VISIBLE else View.GONE
    }

    /** 当前尚未通过左列锁定的九键数字序列（用于实时计算左列可选音节） */
    private val pendingDigits = StringBuilder()

    private val stripColumn by lazy {
        LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    }

    private val strip by lazy {
        val radius = dp(ThemeManager.prefs.gridKeyRadiusDp()).toFloat()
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
            // 滚动时才出现，停下来一会儿自己淡出
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = true
            scrollBarDefaultDelayBeforeFade = 600
            // 浮在内容上面，不占宽度；INSIDE_INSET 会在右边留出滚动条的位置，把整列文字挤得偏左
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

    init {
        lang.visibility = if (showLangSwitchKey.getValue()) View.VISIBLE else View.GONE
        showLangSwitchKey.registerOnChangeListener(showLangSwitchKeyListener)
        rebuildLeftStrip()
    }

    override fun onAttach() {
        editing = null
        pendingDigits.setLength(0)
        rebuildLeftStrip()
    }

    override fun onDetach() {
        pendingDigits.setLength(0)
        super.onDetach()
    }

    override fun onReturnDrawableUpdate(returnDrawable: Int) {
        `return`.img.imageResource = returnDrawable
    }

    override fun onInputMethodUpdate(ime: InputMethodEntry) {
        pendingDigits.setLength(0)
        rebuildLeftStrip()
        space.mainText.text = TextKeyboard.spaceLabel(ime)
        space.setSignatureDot(0xB3D97757.toInt(), 3f)
        lang.showLanguage(ime, theme)
        shownIme = ime
        updatePunct()
    }

    private var shownIme: InputMethodEntry? = null
    private var chinesePunct = false

    /** 逗号、句号写成真正打出来的样子 */
    private fun updatePunct() {
        chinesePunct = shownIme?.let(PunctCaps::chinese) == true
        punctKeys.forEach { PunctCaps.show(it, PunctCaps.of((it.def as KeyDef.Appearance.Text).displayText, chinesePunct)) }
    }

    private val punctKeys by lazy {
        allViews.filterIsInstance<TextKeyView>().filter { (it.def as? KeyDef.Appearance.Text)?.displayText in setOf(",", ".") }.toList()
    }

    @Keep
    private val punctListener = ManagedPreference.OnChangeListener<Boolean> { _, _ -> updatePunct() }

    init {
        AppPrefs.getInstance().internal.punctEnglish.registerOnChangeListener(punctListener)
    }

    override fun onAction(action: KeyAction, source: KeyActionListener.Source) {
        editSyllable(null)
        when (action) {
            is KeyAction.FcitxKeyAction -> {
                val ch = action.act.singleOrNull()
                if (ch != null && ch in '2'..'9') {
                    pendingDigits.append(ch)
                    rebuildLeftStrip()
                } else if (ch == '1') {
                    // 1 键在 Rime t9 中用于分词；有输入时清空当前段前缀缓冲
                    if (pendingDigits.isNotEmpty()) {
                        pendingDigits.setLength(0)
                        rebuildLeftStrip()
                    }
                } else {
                    if (pendingDigits.isNotEmpty()) {
                        pendingDigits.setLength(0)
                        rebuildLeftStrip()
                    }
                }
            }
            is KeyAction.SymAction -> when (action.sym.sym) {
                FcitxKeyMapping.FcitxKey_BackSpace -> {
                    if (pendingDigits.isNotEmpty()) {
                        pendingDigits.setLength(pendingDigits.length - 1)
                        rebuildLeftStrip()
                    }
                }
                FcitxKeyMapping.FcitxKey_Escape,
                FcitxKeyMapping.FcitxKey_space,
                FcitxKeyMapping.FcitxKey_Return -> {
                    if (pendingDigits.isNotEmpty()) {
                        pendingDigits.setLength(0)
                        rebuildLeftStrip()
                    }
                }
            }
            is KeyAction.DeleteAllAction -> {
                if (pendingDigits.isNotEmpty()) {
                    pendingDigits.setLength(0)
                    rebuildLeftStrip()
                }
            }
            else -> {}
        }
        super.onAction(action, source)
    }

    /** 正在改前面的哪个音节（点了拼音栏）；左侧列出它的其他拼法 */
    private var editing: PreeditEdit.Syllable? = null

    /** 改完或打了别的键，拼音栏上的底色要去掉 */
    var onEditingChanged: ((PreeditEdit.Syllable?) -> Unit)? = null

    /** 点了拼音栏里的一个音节；再点同一个就不改了 */
    fun editSyllable(syllable: PreeditEdit.Syllable?) {
        val next = syllable?.takeIf { it != editing }
        if (next == editing) return
        editing = next
        onEditingChanged?.invoke(next)
        rebuildLeftStrip()
    }

    private fun send(keys: List<KeySym>) = keys.forEach {
        super.onAction(KeyAction.SymAction(it, KeyStates.Virtual), KeyActionListener.Source.Keyboard)
    }

    /** 还有没有没上屏的编码。候选点掉、上屏以后左侧的音节就过时了，留着再点会删到已经上屏的字 */
    private var composing = false

    fun onCompositionState(active: Boolean) {
        composing = active
        if (!active) editSyllable(null)
        if (active || pendingDigits.isEmpty()) return
        pendingDigits.setLength(0)
        rebuildLeftStrip()
    }

    /** 左侧点了一种拼法：换掉正在改的那个音节，后面没锁定的照样能接着选 */
    private fun replaceEditing(target: PreeditEdit.Syllable, syllable: String) {
        val rest = syllableToDigits(target.text).substring(syllable.length)
        send(PreeditEdit.replaceAt(target.start, if (rest.isEmpty()) syllable else "$syllable'$rest"))
        if (target.lettersAfter < pendingDigits.length) {
            val tail = pendingDigits.substring(pendingDigits.length - target.lettersAfter)
            pendingDigits.setLength(0)
            pendingDigits.append(rest).append(tail)
        }
        editSyllable(null)
        rebuildLeftStrip()
    }

    /** 点击左侧音节：把还没锁定的数字换成选中的精确拼音 + 分词符 + 剩余数字，一次换完 */
    private fun pickSyllable(syllable: String) {
        editing?.let { return replaceEditing(it, syllable) }
        val raw = pendingDigits.toString()
        if (raw.isEmpty() || syllable.length > raw.length) return
        if (!composing) {
            pendingDigits.setLength(0)
            rebuildLeftStrip()
            return
        }
        val remainder = raw.substring(syllable.length)
        send(PreeditEdit.replaceTail(raw.length, if (remainder.isEmpty()) syllable else "$syllable'$remainder"))
        pendingDigits.setLength(0)
        pendingDigits.append(remainder)
        rebuildLeftStrip()
    }

    private fun rebuildLeftStrip() {
        stripColumn.removeAllViews()
        val cellH = (strip.height / 4.3f).toInt().coerceAtLeast(dp(38))
        val digits = editing?.let { syllableToDigits(it.text) } ?: pendingDigits.toString()
        val syllables = if (digits.isNotEmpty()) matchSyllables(digits) else emptyList()
        if (syllables.isNotEmpty()) {
            for (syl in syllables) {
                stripColumn.addView(makeStripCell(syl, 16f) {
                    pickSyllable(syl)
                }, LinearLayout.LayoutParams(-1, cellH))
            }
        } else {
            for (sym in DEFAULT_PUNCTUATION) {
                stripColumn.addView(makeStripCell(sym, 20f) {
                    super.onAction(KeyAction.CommitAction(sym), KeyActionListener.Source.Keyboard)
                }, LinearLayout.LayoutParams(-1, cellH))
            }
        }
        strip.scrollTo(0, 0)
    }

    private fun makeStripCell(label: String, textSizeSp: Float, onTap: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, textSizeSp)
            gravity = Gravity.CENTER
            setTextColor(theme.altKeyTextColor)
            GboardFont.get(context)?.let { typeface = it }
            // 全角标点（，。？！）的字形在字框里偏左，按字框居中看起来整列偏左；按笔画实际范围居中
            val ink = Rect().also { paint.getTextBounds(label, 0, label.length, it) }
            val shift = (paint.measureText(label) / 2f - ink.exactCenterX()).toInt()
            setPadding(maxOf(0, shift * 2), 0, maxOf(0, -shift * 2), 0)
            background = RippleDrawable(
                ColorStateList.valueOf(theme.keyPressHighlightColor), null, null
            )
            isClickable = true
            setOnClickListener { v ->
                InputFeedbacks.hapticFeedback(v)
                onTap()
            }
        }

    private fun layoutStrip() {
        val firstRowKey = (getChildAt(0) as? ViewGroup)?.getChildAt(0) as? KeyView ?: return
        val thirdRowKey = (getChildAt(2) as? ViewGroup)?.getChildAt(0) as? KeyView ?: return
        val me = IntArray(2).also { getLocationInWindow(it) }
        val a = IntArray(2).also { firstRowKey.getLocationInWindow(it) }
        val b = IntArray(2).also { thirdRowKey.getLocationInWindow(it) }
        val left = a[0] - me[0] + firstRowKey.hMargin
        val top = a[1] - me[1] + firstRowKey.vMargin
        val right = a[0] - me[0] + firstRowKey.width - firstRowKey.hMargin
        val bottom = b[1] - me[1] + thirdRowKey.height - thirdRowKey.vMargin
        if (right <= left || bottom <= top) return
        stripRect.set(left, top, right, bottom)
        // 和旁边按键的圆角保持一致（按键圆角可能随键盘大小调整过，不一定等于设置值）
        (strip.background as? GradientDrawable)?.let { bg ->
            if (bg.cornerRadius != firstRowKey.radius) {
                bg.cornerRadius = firstRowKey.radius
                strip.invalidateOutline()
            }
        }
        val lp = LayoutParams(right - left, bottom - top).apply {
            topToTop = LayoutParams.PARENT_ID
            startToStart = LayoutParams.PARENT_ID
            leftMargin = left
            topMargin = top
        }
        if (strip.parent == null) addView(strip, lp) else strip.layoutParams = lp
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed || strip.parent == null) post { layoutStrip() }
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

    override fun onPopupAction(action: PopupAction) {
        // 九键大键不弹按键气泡；长按菜单（逗号键的表情 / 设置 / 剪贴板）照常
        if (action is PopupAction.PreviewAction || action is PopupAction.PreviewUpdateAction) return
        super.onPopupAction(action)
    }

    private class SpacerKey : KeyDef(
        Appearance.Text(
            displayText = "",
            textSize = 1f,
            percentWidth = 0.15f,
            variant = Variant.Alternative,
            border = Appearance.Border.Off
        ),
        emptySet()
    )

    private class T9DigitKey(
        digit: String,
        letters: String
    ) : KeyDef(
        // 字母大（主字）、数字小（右上角副标）
        Appearance.AltText(
            displayText = letters,
            altText = digit,
            textSize = 20f,
            percentWidth = 0f,
            variant = Variant.Normal
        ),
        setOf(Behavior.Press(KeyAction.FcitxKeyAction(digit)))
    )

    private class ResetKey : KeyDef(
        Appearance.Text(
            displayText = "重输",
            textSize = 15.5f,
            percentWidth = 0.15f,
            variant = Variant.Alternative
        ),
        setOf(Behavior.Press(KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_Escape))))
    )

    companion object {
        const val Name = "T9"

        /** 半个数字键宽：(1 - 左列 0.15 - 右列 0.15) / 3 / 2 */
        private const val HALF_COLUMN = 0.7f / 6

        private val DEFAULT_PUNCTUATION = listOf("，", "。", "？", "！", "、", "：", "；", "“", "”", "……", "～", "@")

        val Layout: List<List<KeyDef>> = listOf(
            listOf(
                SpacerKey(),
                T9DigitKey("1", "分词"),
                T9DigitKey("2", "ABC"),
                T9DigitKey("3", "DEF"),
                BackspaceKey(0.15f)
            ),
            listOf(
                SpacerKey(),
                T9DigitKey("4", "GHI"),
                T9DigitKey("5", "JKL"),
                T9DigitKey("6", "MNO"),
                ResetKey()
            ),
            listOf(
                SpacerKey(),
                T9DigitKey("7", "PQRS"),
                T9DigitKey("8", "TUV"),
                T9DigitKey("9", "WXYZ"),
                ReturnKey(0.15f)
            ),
            listOf(
                LayoutSwitchKey("?123", GboardSymbolKeyboard.Page1Name, 0.15f),
                LanguageKey(HALF_COLUMN),
                SpaceKey(0f),
                CommaKey(HALF_COLUMN, Variant.Alternative),
                SymbolKey(".", 0.15f, Variant.Alternative)
            )
        )

        /** 字母 -> T9 数字 */
        fun letterToDigit(c: Char): Char = when (c.lowercaseChar()) {
            'a', 'b', 'c' -> '2'
            'd', 'e', 'f' -> '3'
            'g', 'h', 'i' -> '4'
            'j', 'k', 'l' -> '5'
            'm', 'n', 'o' -> '6'
            'p', 'q', 'r', 's' -> '7'
            't', 'u', 'v' -> '8'
            'w', 'x', 'y', 'z' -> '9'
            else -> '0'
        }

        fun syllableToDigits(syllable: String): String =
            buildString(syllable.length) { for (c in syllable) append(letterToDigit(c)) }

        /** 标准汉语拼音音节表（用于九键左侧实时音节筛选） */
        private val PINYIN_SYLLABLES: List<String> = (
            "a ai an ang ao " +
                "ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu " +
                "ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo " +
                "da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo " +
                "e ei en eng er " +
                "fa fan fang fei fen feng fo fou fu " +
                "ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo " +
                "ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo " +
                "ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun " +
                "ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo " +
                "la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lue lun luo lv " +
                "ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu " +
                "na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nue nun nuo nv " +
                "o ou " +
                "pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu " +
                "qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun " +
                "ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo " +
                "sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo " +
                "ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo " +
                "wa wai wan wang wei wen weng wo wu " +
                "xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun " +
                "ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun " +
                "za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo"
            ).split(' ')

        private val SYLLABLES_BY_DIGITS: Map<String, List<String>> =
            PINYIN_SYLLABLES.groupBy { syllableToDigits(it) }

        /**
         * 根据当前九键数字串，列出开头可切出的合法拼音音节（优先匹配最长音节，方便一键缩小范围）。
         */
        fun matchSyllables(digits: String): List<String> {
            if (digits.isEmpty()) return emptyList()
            val maxLen = minOf(digits.length, 6)
            val out = ArrayList<String>()
            // 优先匹配更长的前缀音节，同时保留单/双音节短切分
            for (len in maxLen downTo 1) {
                val list = SYLLABLES_BY_DIGITS[digits.substring(0, len)] ?: continue
                for (s in list) {
                    if (s !in out) out.add(s)
                }
            }
            return out
        }
    }
}
