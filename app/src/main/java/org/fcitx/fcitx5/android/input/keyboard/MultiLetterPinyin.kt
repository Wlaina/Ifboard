/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 14 键与 18 键拼音映射、左侧音节匹配、布局构建与筛选状态机（纯 Kotlin，无 Android 依赖）。
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.input.keyboard.KeyDef.Appearance.Variant
import org.fcitx.fcitx5.android.input.preedit.PreeditEdit

/** 带左侧拼音筛选列的键盘（九键、开启左侧选拼音的 14/18 键） */
interface SyllablePickerKeyboard {
    var onEditingChanged: ((PreeditEdit.Syllable?) -> Unit)?
    fun editSyllable(syllable: PreeditEdit.Syllable?)
    fun onCompositionState(active: Boolean)
}

object MultiLetterPinyin {

    /** 左侧拼音/标点列宽度，与九键、数字键盘左侧列保持一致 */
    const val STRIP_WIDTH = 0.15f

    /** 左侧拼音列占用的空占位键，由悬浮在上面的可滚动列表覆盖 */
    class StripSpacerKey(percentWidth: Float = STRIP_WIDTH) : KeyDef(
        Appearance.Text(
            displayText = "",
            textSize = 1f,
            percentWidth = percentWidth,
            variant = Variant.Alternative,
            border = Appearance.Border.Off
        ),
        emptySet()
    )

    enum class Schema(
        val layoutKey: String,
        val rows: List<List<String>>
    ) {
        Keys14(
            layoutKey = "rime:14",
            rows = listOf(
                listOf("qw", "er", "ty", "ui", "op"),
                listOf("as", "df", "gh", "jk", "l"),
                listOf("zx", "cv", "bn", "m")
            )
        ),
        Keys18(
            layoutKey = "rime:18",
            rows = listOf(
                listOf("q", "we", "rt", "y", "u", "io", "p"),
                listOf("a", "sd", "fg", "h", "jk", "l"),
                listOf("z", "xc", "v", "bn", "m")
            )
        );

        private val charToRep: Map<Char, Char> = buildMap {
            for (row in rows) {
                for (key in row) {
                    val rep = key[0]
                    for (c in key) put(c, rep)
                }
            }
        }

        /** 该布局每个按键发出的代表字母集合 */
        val representativeKeys: Set<Char> = rows.flatten().mapTo(LinkedHashSet()) { it[0] }

        /** 字母 -> 该布局发出的代表字母 */
        fun letterToKey(c: Char): Char {
            val low = c.lowercaseChar()
            return charToRep[low] ?: low
        }

        /** 拼音音节 -> 对应的代表字母序列 */
        fun encode(syllable: String): String = buildString(syllable.length) {
            for (c in syllable) append(letterToKey(c))
        }

        private val syllablesByCode: Map<String, List<String>> =
            PINYIN_SYLLABLES.groupBy { encode(it) }

        /**
         * 根据当前未锁定的代表字母串，列出开头可切出的合法拼音音节（优先匹配最长音节）。
         */
        fun matchSyllables(codes: String): List<String> {
            if (codes.isEmpty()) return emptyList()
            val normalized = codes.lowercase()
            val maxLen = minOf(normalized.length, 6)
            val out = ArrayList<String>()
            for (len in maxLen downTo 1) {
                val list = syllablesByCode[normalized.substring(0, len)] ?: continue
                for (s in list) {
                    if (s !in out) out.add(s)
                }
            }
            return out
        }
    }

    /** 标准汉语拼音音节表（与九键左侧筛选使用同一份标准音节表） */
    val PINYIN_SYLLABLES: List<String> = (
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

    private fun multiKey(
        rawLetters: String,
        percentWidth: Float,
        compactMultiSize: Float = 19f,
        singleSize: Float = 22f
    ): KeyDef {
        val label = rawLetters.uppercase()
        val representative = rawLetters[0].toString()
        return KeyDef(
            KeyDef.Appearance.Text(
                displayText = label,
                textSize = if (label.length > 1) compactMultiSize else singleSize,
                percentWidth = percentWidth,
                variant = Variant.Normal
            ),
            setOf(KeyDef.Behavior.Press(KeyAction.FcitxKeyAction(representative))),
            arrayOf(KeyDef.Popup.Preview(label))
        )
    }

    private fun standardBottomRow(): List<KeyDef> = listOf(
        LayoutSwitchKey("?123", GboardSymbolKeyboard.Page1Name),
        CommaKey(0.1f, Variant.Alternative),
        LanguageKey(),
        SpaceKey(),
        SymbolKey(".", 0.1f, Variant.Alternative),
        ReturnKey()
    )

    /**
     * 构建 14 键或 18 键布局：
     * - [withStrip] = false 时保持原有无左侧栏布局完全不变
     * - [withStrip] = true 时在前三行最左侧加入 [STRIP_WIDTH] 占位列，右侧列等宽对齐，底排保持标准字母键盘底排（兼容左右底排自定义）
     */
    fun buildLayout(schema: Schema, withStrip: Boolean): List<List<KeyDef>> = when (schema) {
        Schema.Keys14 -> if (!withStrip) {
            listOf(
                schema.rows[0].map { multiKey(it, 0.2f) },
                schema.rows[1].map { multiKey(it, 0.2f) },
                listOf(CapsKey(0.14f)) + schema.rows[2].map { multiKey(it, 0.18f) } + listOf(BackspaceKey(0.14f)),
                standardBottomRow()
            )
        } else {
            // 0.15 + 5 × 0.17 = 1.00，三行 5 列垂直完全对齐
            val colWidth = (1f - STRIP_WIDTH) / 5f
            listOf(
                listOf(StripSpacerKey()) + schema.rows[0].map { multiKey(it, 0f) },
                listOf(StripSpacerKey()) + schema.rows[1].map { multiKey(it, 0f) },
                listOf(StripSpacerKey()) + schema.rows[2].map { multiKey(it, 0f) } + listOf(BackspaceKey(colWidth)),
                standardBottomRow()
            )
        }
        Schema.Keys18 -> if (!withStrip) {
            val w0 = 1f / 7f
            val w1 = 1f / 6f
            val w2 = (1f - 0.13f * 2f) / 5f
            listOf(
                schema.rows[0].map { multiKey(it, w0) },
                schema.rows[1].map { multiKey(it, w1) },
                listOf(CapsKey(0.13f)) + schema.rows[2].map { multiKey(it, w2) } + listOf(BackspaceKey(0.13f)),
                standardBottomRow()
            )
        } else {
            // 第一行 7 键平分 0.85；第二、三行 6 列（5 键 + 退格）各占 0.85/6，垂直对齐
            val colWidth = (1f - STRIP_WIDTH) / 6f
            listOf(
                listOf(StripSpacerKey()) + schema.rows[0].map { multiKey(it, 0f, compactMultiSize = 17.5f, singleSize = 21f) },
                listOf(StripSpacerKey()) + schema.rows[1].map { multiKey(it, 0f, compactMultiSize = 18.5f, singleSize = 21.5f) },
                listOf(StripSpacerKey()) + schema.rows[2].map { multiKey(it, 0f, compactMultiSize = 18.5f, singleSize = 21.5f) } +
                    listOf(BackspaceKey(colWidth)),
                standardBottomRow()
            )
        }
    }
}

/**
 * 14/18 键左侧拼音筛选栏的状态机（纯 Kotlin，便于直接单元测试）。
 */
class MultiLetterStripState(val schema: MultiLetterPinyin.Schema) {

    private val pendingCodes = StringBuilder()

    /** 当前正在编辑的拼音栏音节（点击顶部拼音栏触发） */
    var editing: PreeditEdit.Syllable? = null
        private set

    /** 引擎当前是否处于组字状态 */
    var composing: Boolean = false
        private set

    val pending: String get() = pendingCodes.toString()

    fun reset() {
        editing = null
        pendingCodes.setLength(0)
    }

    /** 切换要改写的拼音栏音节；再点同一个退出编辑态。返回更新后的编辑目标 */
    fun editSyllable(syllable: PreeditEdit.Syllable?): PreeditEdit.Syllable? {
        val next = syllable?.takeIf { it != editing }
        editing = next
        return next
    }

    /** @return 左侧列表是否需要刷新 */
    fun onCompositionState(active: Boolean): Boolean {
        composing = active
        var changed = false
        if (!active && editing != null) {
            editing = null
            changed = true
        }
        if (!active && pendingCodes.isNotEmpty()) {
            pendingCodes.setLength(0)
            changed = true
        }
        return changed
    }

    /**
     * 处理一次按键事件，更新未锁定编码缓冲。
     * @param trackLetters 当前是否处于中文拼音输入态（英文态不累计拼音缓冲）
     * @return 左侧列表是否需要刷新
     */
    fun onKey(action: KeyAction, trackLetters: Boolean = true): Boolean {
        var changed = false
        if (editing != null) {
            editing = null
            changed = true
        }
        when (action) {
            is KeyAction.FcitxKeyAction -> {
                val ch = action.act.singleOrNull()
                if (trackLetters && ch != null && ch in schema.representativeKeys) {
                    pendingCodes.append(ch)
                    changed = true
                } else if (pendingCodes.isNotEmpty()) {
                    pendingCodes.setLength(0)
                    changed = true
                }
            }
            is KeyAction.SymAction -> when (action.sym.sym) {
                FcitxKeyMapping.FcitxKey_BackSpace -> {
                    if (pendingCodes.isNotEmpty()) {
                        pendingCodes.setLength(pendingCodes.length - 1)
                        changed = true
                    }
                }
                FcitxKeyMapping.FcitxKey_Escape,
                FcitxKeyMapping.FcitxKey_space,
                FcitxKeyMapping.FcitxKey_Return -> {
                    if (pendingCodes.isNotEmpty()) {
                        pendingCodes.setLength(0)
                        changed = true
                    }
                }
            }
            is KeyAction.DeleteAllAction -> {
                if (pendingCodes.isNotEmpty()) {
                    pendingCodes.setLength(0)
                    changed = true
                }
            }
            else -> {}
        }
        return changed
    }

    /** 当前左侧应显示的候选拼音音节列表；为空时界面回退显示常用标点 */
    fun currentSyllables(): List<String> {
        val codes = editing?.let { schema.encode(it.text) } ?: pendingCodes.toString()
        return if (codes.isNotEmpty()) schema.matchSyllables(codes) else emptyList()
    }

    /**
     * 用户点击左侧某个精确拼音音节：返回要发给引擎（ifb_caret.lua）的虚拟键值序列。
     * 返回 null 表示当前无法锁定（如已不在组字中或音节超长）。
     */
    fun pickSyllable(syllable: String): List<KeySym>? {
        val target = editing
        if (target != null) {
            val encoded = schema.encode(target.text)
            if (syllable.isEmpty() || syllable.length > encoded.length) return null
            val rep = schema.encode(syllable)
            val rest = encoded.substring(syllable.length)
            val replacement = if (rest.isEmpty()) rep else "$rep'$rest"
            if (target.lettersAfter <= pendingCodes.length) {
                val tail = pendingCodes.substring(pendingCodes.length - target.lettersAfter)
                pendingCodes.setLength(0)
                pendingCodes.append(rest).append(tail)
            }
            editing = null
            return PreeditEdit.pinAt(target.start, replacement, syllable)
        }
        val raw = pendingCodes.toString()
        if (raw.isEmpty() || syllable.isEmpty() || syllable.length > raw.length) return null
        if (!composing) {
            pendingCodes.setLength(0)
            return null
        }
        val rep = schema.encode(syllable)
        val remainder = raw.substring(syllable.length)
        val replacement = if (remainder.isEmpty()) rep else "$rep'$remainder"
        pendingCodes.setLength(0)
        pendingCodes.append(remainder)
        return PreeditEdit.pinTail(raw.length, replacement, syllable)
    }
}
