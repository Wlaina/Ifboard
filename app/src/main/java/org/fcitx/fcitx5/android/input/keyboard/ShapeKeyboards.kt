/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 不是按拼音字母打字的方案各自的键盘：注音（大千）、仓颉 / 速成、五笔、笔画。
 *
 * 发给引擎的仍是方案自己认的那个键（注音的ㄅ就是 1），只是键帽换成要打的符号。
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.input.keyboard.KeyDef.Appearance.Variant

internal object ShapeKeyboards {
    const val ZHUYIN = "rime:zhuyin"
    const val CANGJIE = "rime:cangjie"
    const val WUBI = "rime:wubi"
    const val STROKE = "rime:stroke"

    /** 韩语（两套式，두벌식）：引擎的名字就是 hangul */
    const val HANGUL = "hangul"

    /** 按方案名认；都不是返回 null */
    fun layoutFor(schema: String): String? = when {
        // 「五筆畫」里也有「五筆」，要先认笔画
        listOf("笔画", "筆畫", "筆劃").any { it in schema } -> STROKE
        // 倚天、许氏等注音的键位不一样，不套大千的键帽
        listOf("注音", "ㄅㄆㄇ").any { it in schema } &&
            listOf("倚天", "許氏", "许氏", "26", "二十六", "雙拼", "双拼").none { it in schema } -> ZHUYIN
        listOf("仓颉", "倉頡", "速成").any { it in schema } -> CANGJIE
        listOf("五笔", "五筆").any { it in schema } -> WUBI
        else -> null
    }

    /** 键帽上没有字母的键盘，切到英文状态时要换回普通字母键盘 */
    fun hidesLetters(layout: String) = layout == ZHUYIN || layout == CANGJIE || layout == STROKE

    fun rows(layout: String): List<List<KeyDef>> = when (layout) {
        ZHUYIN -> zhuyin()
        CANGJIE -> cangjie()
        HANGUL -> hangul()
        STROKE -> stroke()
        else -> wubi()
    }

    // ------------------------------------------------------------ 注音

    /** 大千键位：符号 to 引擎收到的键；角标（滑出来的内容）和 Gboard 一致 */
    internal val ZhuyinRows: List<List<Triple<String, String, String>>> = listOf(
        listOf(
            Triple("ㄅ", "1", "1"), Triple("ㄉ", "2", "2"), Triple("ˇ", "3", "3"), Triple("ˋ", "4", "4"),
            Triple("ㄓ", "5", "5"), Triple("ˊ", "6", "6"), Triple("˙", "7", "7"), Triple("ㄚ", "8", "8"),
            Triple("ㄞ", "9", "9"), Triple("ㄢ", "0", "0")
        ),
        listOf(
            Triple("ㄆ", "q", "q"), Triple("ㄊ", "w", "w"), Triple("ㄍ", "e", "e"), Triple("ㄐ", "r", "r"),
            Triple("ㄔ", "t", "t"), Triple("ㄗ", "y", "y"), Triple("ㄧ", "u", "u"), Triple("ㄛ", "i", "i"),
            Triple("ㄟ", "o", "o"), Triple("ㄣ", "p", "p")
        ),
        listOf(
            Triple("ㄇ", "a", "a"), Triple("ㄋ", "s", "s"), Triple("ㄎ", "d", "d"), Triple("ㄑ", "f", "f"),
            Triple("ㄕ", "g", "g"), Triple("ㄘ", "h", "h"), Triple("ㄨ", "j", "j"), Triple("ㄜ", "k", "k"),
            Triple("ㄠ", "l", "l"), Triple("ㄤ", ";", "：")
        ),
        listOf(
            Triple("ㄈ", "z", "z"), Triple("ㄌ", "x", "x"), Triple("ㄏ", "c", "c"), Triple("ㄒ", "v", "v"),
            Triple("ㄖ", "b", "b"), Triple("ㄙ", "n", "n"), Triple("ㄩ", "m", "m"), Triple("ㄝ", ",", "……"),
            Triple("ㄡ", ".", "！"), Triple("ㄥ", "/", "？")
        )
    )

    /** 键多又窄，角标会和符号叠在一起，所以不标；滑动、长按照样能打出 [hint] */
    private fun signKey(text: String, key: String, hint: String, width: Float = 0.1f) = KeyDef(
        KeyDef.Appearance.AltText(
            // 声调符号本身很小，放大才看得清
            displayText = text, altText = "", textSize = if (text in "ˇˋˊ˙") 32f else 22f, percentWidth = width
        ),
        setOf(
            KeyDef.Behavior.Press(KeyAction.FcitxKeyAction(key)),
            KeyDef.Behavior.Swipe(KeyAction.CommitAction(hint))
        ),
        arrayOf(
            KeyDef.Popup.AltPreview(text, hint),
            KeyDef.Popup.Keyboard.Explicit(
                if (hint.length == 1 && hint[0] in 'a'..'z') arrayOf(hint, hint.uppercase()) else arrayOf(hint)
            )
        )
    )

    /** 直接上屏的标点 */
    private fun punctuation(text: String, width: Float, variant: Variant = Variant.Alternative) = KeyDef(
        KeyDef.Appearance.Text(displayText = text, textSize = 20f, percentWidth = width, variant = variant),
        setOf(KeyDef.Behavior.Press(KeyAction.CommitAction(text))),
        arrayOf(KeyDef.Popup.Preview(text))
    )

    /** 「，」；滑一下是「。」，长按有更多 */
    private fun commaPeriod(width: Float) = KeyDef(
        KeyDef.Appearance.AltText(
            displayText = "，", altText = "。", textSize = 20f, percentWidth = width,
            variant = Variant.Alternative, alwaysHint = true
        ),
        setOf(
            KeyDef.Behavior.Press(KeyAction.CommitAction("，")),
            KeyDef.Behavior.Swipe(KeyAction.CommitAction("。"))
        ),
        arrayOf(
            KeyDef.Popup.AltPreview("，", "。"),
            KeyDef.Popup.Keyboard.Explicit(arrayOf("。", "，", "、", "；", "？", "！", "「", "」"))
        )
    )

    private fun zhuyin(): List<List<KeyDef>> =
        ZhuyinRows.map { row -> row.map { (text, key, hint) -> signKey(text, key, hint) } } + listOf(
            listOf(
                LayoutSwitchKey("?123", GboardSymbolKeyboard.Page1Name, 0.15f),
                commaPeriod(0.1f),
                LanguageKey(),
                SpaceKey(),
                // 注音的ㄦ在键盘上是减号
                signKey("ㄦ", "-", "-"),
                BackspaceKey(0.12f),
                ReturnKey(0.15f)
            )
        )

    // ------------------------------------------------------------ 仓颉 / 速成

    internal val CangjieRoots: Map<Char, String> =
        ('a'..'z').zip("日月金木水火土竹戈十大中一弓人心手口尸廿山女田難卜重".map { it.toString() }).toMap()

    private fun cangjieRow(letters: String, digits: Boolean = false) = letters.mapIndexed { i, c ->
        val digit = if (digits) ((i + 1) % 10).toString() else null
        KeyDef(
            KeyDef.Appearance.AltText(
                displayText = CangjieRoots.getValue(c), altText = c.toString(), textSize = 20f, alwaysHint = true
            ),
            setOf(
                KeyDef.Behavior.Press(KeyAction.FcitxKeyAction(c.toString())),
                KeyDef.Behavior.Swipe(KeyAction.CommitAction(c.toString()))
            ),
            arrayOf(
                KeyDef.Popup.AltPreview(CangjieRoots.getValue(c), c.toString()),
                KeyDef.Popup.Keyboard.Explicit(listOfNotNull(digit, c.toString(), c.uppercase()).toTypedArray())
            )
        )
    }

    // ------------------------------------------------------------ 韩语

    /** 两套式键位：引擎收到的还是字母 */
    internal val HangulRows = listOf(
        "qwertyuiop" to "ㅂㅈㄷㄱㅅㅛㅕㅑㅐㅔ", "asdfghjkl" to "ㅁㄴㅇㄹㅎㅗㅓㅏㅣ", "zxcvbnm" to "ㅋㅌㅊㅍㅠㅜㅡ"
    )

    /** 按住 Shift 才有的字母：紧音和 ㅒ ㅖ */
    private val HangulShifted =
        mapOf("ㅂ" to "ㅃ", "ㅈ" to "ㅉ", "ㄷ" to "ㄸ", "ㄱ" to "ㄲ", "ㅅ" to "ㅆ", "ㅐ" to "ㅒ", "ㅔ" to "ㅖ")

    fun hangulCap(text: String, shifted: Boolean): String = if (shifted) HangulShifted[text] ?: text else text

    /** 长按选出来的 ㅃ、ㅒ 这类字母，引擎要收到大写的 Q、O 才会拼进音节里 */
    fun hangulKeyOf(text: String): String? {
        val base = HangulShifted.entries.firstOrNull { it.value == text }?.key ?: return null
        return HangulRows.firstNotNullOf { (keys, caps) -> caps.indexOf(base).takeIf { it >= 0 }?.let { keys[it].uppercase() } }
    }

    private fun hangul(): List<List<KeyDef>> {
        // 数字和符号的角标与英文键盘同一套
        val alts = TextKeyboard.Layout.flatten().filterIsInstance<AlphabetKey>()
            .associate { it.character.lowercase() to it.punctuation }
        val rows = HangulRows.map { (keys, caps) ->
            keys.mapIndexed { i, key ->
                val cap = caps[i].toString()
                val alt = alts.getValue(key.toString())
                KeyDef(
                    KeyDef.Appearance.AltText(displayText = cap, altText = alt, textSize = 22f),
                    setOf(
                        KeyDef.Behavior.Press(KeyAction.FcitxKeyAction(key.toString())),
                        KeyDef.Behavior.Swipe(KeyAction.FcitxKeyAction(alt))
                    ),
                    arrayOf(
                        KeyDef.Popup.AltPreview(cap, alt),
                        KeyDef.Popup.Keyboard.Explicit(listOfNotNull(alt, HangulShifted[cap]).toTypedArray())
                    )
                )
            }
        }
        return listOf(rows[0], rows[1], listOf<KeyDef>(CapsKey()) + rows[2] + BackspaceKey(), bottomRow())
    }

    private fun bottomRow() = listOf(
        LayoutSwitchKey("?123", GboardSymbolKeyboard.Page1Name),
        CommaKey(0.1f, Variant.Alternative),
        LanguageKey(),
        SpaceKey(),
        SymbolKey(".", 0.1f, Variant.Alternative),
        ReturnKey()
    )

    private fun cangjie(): List<List<KeyDef>> = listOf(
        cangjieRow("qwertyuiop", digits = true),
        cangjieRow("asdfghjkl"),
        listOf<KeyDef>(CapsKey()) + cangjieRow("zxcvbnm") + BackspaceKey(),
        bottomRow()
    )

    // ------------------------------------------------------------ 五笔

    /** 86 版键名字；z 是拼音反查，没有键名 */
    internal val WubiNames: Map<Char, String> = mapOf(
        'q' to "金", 'w' to "人", 'e' to "月", 'r' to "白", 't' to "禾", 'y' to "言", 'u' to "立", 'i' to "水",
        'o' to "火", 'p' to "之", 'a' to "工", 's' to "木", 'd' to "大", 'f' to "土", 'g' to "王", 'h' to "目",
        'j' to "日", 'k' to "口", 'l' to "田", 'x' to "纟", 'c' to "又", 'v' to "女", 'b' to "子", 'n' to "已",
        'm' to "山"
    )

    /** 字母照旧（混打拼音也要用），下面加上键名字 */
    private fun wubi(): List<List<KeyDef>> = TextKeyboard.Layout.map { row ->
        row.map { def ->
            if (def is AlphabetKey) AlphabetKey(
                def.character, def.punctuation, root = WubiNames[def.character[0].lowercaseChar()].orEmpty()
            ) else def
        }
    }

    // ------------------------------------------------------------ 笔画

    private fun strokeKey(text: String, name: String, key: String, width: Float) = KeyDef(
        KeyDef.Appearance.AltText(
            displayText = text, altText = "", textSize = 24f, percentWidth = width, root = name
        ),
        setOf(KeyDef.Behavior.Press(KeyAction.FcitxKeyAction(key))),
        arrayOf(KeyDef.Popup.Preview(text))
    )

    private fun stroke(): List<List<KeyDef>> {
        val side = 0.16f
        val mid = (1f - side * 2f) / 3f
        return listOf(
            listOf(
                punctuation("，", side),
                strokeKey("一", "横", "h", mid), strokeKey("丨", "竖", "s", mid), strokeKey("丿", "撇", "p", mid),
                BackspaceKey(side)
            ),
            listOf(
                punctuation("。", side),
                strokeKey("丶", "点、捺", "n", mid), strokeKey("乛", "折", "z", mid), punctuation("、", mid, Variant.Normal),
                punctuation("；", side)
            ),
            listOf(
                punctuation("？", side),
                punctuation("“", mid, Variant.Normal), punctuation("”", mid, Variant.Normal),
                punctuation("……", mid, Variant.Normal),
                punctuation("！", side)
            ),
            listOf(
                LayoutSwitchKey("?123", GboardSymbolKeyboard.Page1Name, side),
                LanguageKey(),
                SpaceKey(),
                CommaKey(0.1f, Variant.AltForeground),
                ReturnKey(side)
            )
        )
    }
}
