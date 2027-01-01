/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 多语言与键盘布局目录。
 * 每种「语言 + 布局」对应一个独立的 fcitx 输入法（如 keyboard-us、keyboard-us-dvorak、keyboard-hu），
 * 可同时启用多个并用地球键轮换。字母行严格参照 CLDR / 各国标准移动键盘布局。
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.keyboard.KeyDef.Appearance.Variant
import org.fcitx.fcitx5.android.input.popup.PopupPreset
import java.util.Locale

enum class KeyboardScript {
    Latin,
    Cyrillic,
    Greek
}

data class KeyboardLanguage(
    val code: String,
    val fcitxLang: String,
    val zhName: String,
    val nativeName: String,
    val localeTag: String,
    val script: KeyboardScript = KeyboardScript.Latin,
    val rtl: Boolean = false,
    /** FrequencyWords 2018 目录代码；英语已随包内置拼写词典，故为 null */
    val dictCode: String? = null,
    val note: String = "",
    val layouts: List<KeyboardLayoutSpec>
) {
    val locale: Locale get() = Locale.forLanguageTag(localeTag)
}

data class KeyboardLayoutSpec(
    /** fcitx 输入法唯一名，例如 keyboard-us、keyboard-us-dvorak、keyboard-hu */
    val uniqueName: String,
    /** 所属语言代码（KeyboardLanguage.code） */
    val languageCode: String,
    /** 布局短代号（qwerty / qwertz / azerty / dvorak / clearflow / ...） */
    val layoutId: String,
    /** 布局中文名（显示在语言详情页） */
    val layoutZhName: String,
    /** 界面统一显示名（无「键盘 - 」生硬前缀） */
    val displayName: String,
    /** 空格键上显示的短名称 */
    val spaceLabel: String,
    /** 字母行（小写字符）；普通布局 3~4 行，ClearFlow / KASROZ 为 5×6 滑行专用布局 */
    val rows: List<List<String>>,
    /** 各小写字母的长按候选（变音字母等） */
    val longPress: Map<String, List<String>> = emptyMap(),
    /** 是否为 5×6 专用滑行布局（ClearFlow / KASROZ） */
    val compactGlide: Boolean = false,
    /** 是否为该语言的默认布局 */
    val isDefault: Boolean = false
) {
    /** 预览时用于绘制小键盘的行（过滤非展示占位） */
    val previewRows: List<List<String>> get() = rows
}

object KeyboardCatalog {

    private const val PREF_MIGRATED_ENGLISH_LAYOUT = "ifb_migrated_english_layout_v1"

    // ---------------------------------------------------------------- 基础通用字母行

    private val ROW_QWERTY = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
        listOf("z", "x", "c", "v", "b", "n", "m")
    )

    private val ROW_QWERTZ = listOf(
        listOf("q", "w", "e", "r", "t", "z", "u", "i", "o", "p"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
        listOf("y", "x", "c", "v", "b", "n", "m")
    )

    private val ROW_AZERTY = listOf(
        listOf("a", "z", "e", "r", "t", "y", "u", "i", "o", "p"),
        listOf("q", "s", "d", "f", "g", "h", "j", "k", "l", "m"),
        listOf("w", "x", "c", "v", "b", "n", "'")
    )

    private val ROW_DVORAK = listOf(
        listOf("'", ",", ".", "p", "y", "f", "g", "c", "r", "l"),
        listOf("a", "o", "e", "u", "i", "d", "h", "t", "n", "s"),
        listOf("q", "j", "k", "x", "b", "m", "w", "v", "z")
    )

    private val ROW_COLEMAK = listOf(
        listOf("q", "w", "f", "p", "g", "j", "l", "u", "y", ";"),
        listOf("a", "r", "s", "t", "d", "h", "n", "e", "i", "o"),
        listOf("z", "x", "c", "v", "b", "k", "m")
    )

    private val ROW_COLEMAK_DH = listOf(
        listOf("q", "w", "f", "p", "b", "j", "l", "u", "y", ";"),
        listOf("a", "r", "s", "t", "g", "m", "n", "e", "i", "o"),
        listOf("z", "x", "c", "d", "v", "k", "h")
    )

    private val ROW_WORKMAN = listOf(
        listOf("q", "d", "r", "w", "b", "j", "f", "u", "p", ";"),
        listOf("a", "s", "h", "t", "g", "y", "n", "e", "o", "i"),
        listOf("z", "x", "m", "c", "v", "k", "l")
    )

    private val ROW_CLEARFLOW = listOf(
        listOf("q", "w", "c", "j"),
        listOf("y", "o", "h", "e", "v", "u"),
        listOf("x", "r", "t", "a", "l", "b"),
        listOf("f", "s", "i", "n", "d", "z"),
        listOf("p", "m", "g", "k")
    )

    private val ROW_KASROZ = listOf(
        listOf("g", "d", "n", "m"),
        listOf("k", "a", "s", "r", "o", "z"),
        listOf("h", "e", "t", "i", "u", "f"),
        listOf("y", "c", "l", "p", "b", "q"),
        listOf("w", "v", "x", "j")
    )

    // ---------------------------------------------------------------- 各语言长按变音表

    private val LP_EN = mapOf(
        "a" to listOf("à", "á", "â", "ä", "æ", "ã", "å", "ā"),
        "c" to listOf("ç", "ć", "č"),
        "e" to listOf("è", "é", "ê", "ë", "ē", "ė", "ę"),
        "i" to listOf("î", "ï", "í", "ī", "į", "ì"),
        "n" to listOf("ñ", "ń"),
        "o" to listOf("ô", "ö", "ò", "ó", "œ", "ø", "ō", "õ"),
        "s" to listOf("ß", "ś", "š"),
        "u" to listOf("û", "ü", "ù", "ú", "ū"),
        "y" to listOf("ÿ")
    )

    private val LP_HU = mapOf(
        "a" to listOf("á", "ä", "â", "à"),
        "e" to listOf("é", "ë", "ê", "è"),
        "i" to listOf("í", "î", "ï", "ì"),
        "o" to listOf("ó", "ö", "ő", "ô", "ò"),
        "u" to listOf("ú", "ü", "ű", "û", "ù")
    )

    private val LP_DE = mapOf(
        "a" to listOf("ä", "à", "á", "â", "æ"),
        "e" to listOf("é", "è", "ê", "ë"),
        "o" to listOf("ö", "ó", "ò", "ô", "œ"),
        "s" to listOf("ß", "ś", "š"),
        "u" to listOf("ü", "ú", "ù", "û")
    )

    private val LP_FR = mapOf(
        "a" to listOf("à", "â", "æ", "ä", "á"),
        "c" to listOf("ç"),
        "e" to listOf("é", "è", "ê", "ë"),
        "i" to listOf("î", "ï", "í", "ì"),
        "o" to listOf("ô", "œ", "ö", "ó", "ò"),
        "u" to listOf("ù", "û", "ü", "ú"),
        "y" to listOf("ÿ")
    )

    private val LP_ES = mapOf(
        "a" to listOf("á", "à", "â", "ä"),
        "e" to listOf("é", "è", "ê", "ë"),
        "i" to listOf("í", "ì", "î", "ï"),
        "n" to listOf("ñ"),
        "o" to listOf("ó", "ò", "ô", "ö"),
        "u" to listOf("ú", "ü", "ù", "û")
    )

    private val LP_PT = mapOf(
        "a" to listOf("ã", "á", "â", "à", "ª"),
        "c" to listOf("ç"),
        "e" to listOf("é", "ê", "è", "ë"),
        "i" to listOf("í", "ì", "î", "ï"),
        "o" to listOf("õ", "ó", "ô", "ò", "º"),
        "u" to listOf("ú", "ü", "ù", "û")
    )

    private val LP_IT = mapOf(
        "a" to listOf("à", "á", "â", "ä"),
        "e" to listOf("è", "é", "ê", "ë"),
        "i" to listOf("ì", "í", "î", "ï"),
        "o" to listOf("ò", "ó", "ô", "ö"),
        "u" to listOf("ù", "ú", "û", "ü")
    )

    private val LP_NL = mapOf(
        "a" to listOf("á", "à", "ä", "â"),
        "e" to listOf("é", "ë", "è", "ê"),
        "i" to listOf("ï", "í", "ì", "î"),
        "o" to listOf("ó", "ö", "ò", "ô"),
        "u" to listOf("ú", "ü", "ù", "û"),
        "y" to listOf("ĳ", "ÿ")
    )

    private val LP_PL = mapOf(
        "a" to listOf("ą", "á", "à", "ä"),
        "c" to listOf("ć", "č", "ç"),
        "e" to listOf("ę", "é", "è", "ë"),
        "l" to listOf("ł"),
        "n" to listOf("ń", "ñ"),
        "o" to listOf("ó", "ö", "ò", "ô"),
        "s" to listOf("ś", "š", "ß"),
        "z" to listOf("ż", "ź", "ž")
    )

    private val LP_CS = mapOf(
        "a" to listOf("á", "ä", "à", "â"),
        "c" to listOf("č", "ć", "ç"),
        "d" to listOf("ď"),
        "e" to listOf("é", "ě", "è", "ë"),
        "i" to listOf("í", "î", "ï"),
        "n" to listOf("ň", "ń"),
        "o" to listOf("ó", "ö", "ô"),
        "r" to listOf("ř"),
        "s" to listOf("š", "ś", "ß"),
        "t" to listOf("ť"),
        "u" to listOf("ů", "ú", "ü"),
        "y" to listOf("ý"),
        "z" to listOf("ž", "ź", "ż")
    )

    private val LP_SK = mapOf(
        "a" to listOf("á", "ä", "à", "â"),
        "c" to listOf("č", "ć", "ç"),
        "d" to listOf("ď"),
        "e" to listOf("é", "ě", "è"),
        "i" to listOf("í"),
        "l" to listOf("ĺ", "ľ", "ł"),
        "n" to listOf("ň", "ń"),
        "o" to listOf("ó", "ô", "ö"),
        "r" to listOf("ŕ", "ř"),
        "s" to listOf("š", "ś"),
        "t" to listOf("ť"),
        "u" to listOf("ú", "ů", "ü"),
        "y" to listOf("ý"),
        "z" to listOf("ž", "ź", "ż")
    )

    private val LP_RO = mapOf(
        "a" to listOf("ă", "â", "á", "à"),
        "i" to listOf("î", "í", "ì"),
        "s" to listOf("ș", "ş", "ß"),
        "t" to listOf("ț", "ţ")
    )

    private val LP_SV_FI = mapOf(
        "a" to listOf("å", "ä", "á", "à", "æ"),
        "e" to listOf("é", "è", "ê", "ë"),
        "o" to listOf("ö", "ø", "ó", "ò", "ô"),
        "u" to listOf("ü", "ú", "ù")
    )

    private val LP_NB_DA = mapOf(
        "a" to listOf("å", "æ", "ä", "á", "à"),
        "e" to listOf("é", "è", "ê"),
        "o" to listOf("ø", "ö", "ó", "ò", "ô"),
        "u" to listOf("ü", "ú", "ù")
    )

    private val LP_TR = mapOf(
        "a" to listOf("â", "á", "à", "ä"),
        "c" to listOf("ç"),
        "g" to listOf("ğ"),
        "i" to listOf("ı", "î", "í", "ï"),
        "ı" to listOf("i", "î"),
        "o" to listOf("ö", "ô", "ó"),
        "s" to listOf("ş", "ß"),
        "u" to listOf("ü", "û", "ú")
    )

    private val LP_RU = mapOf(
        "е" to listOf("ё"),
        "ь" to listOf("ъ"),
        "и" to listOf("й")
    )

    private val LP_UK = mapOf(
        "г" to listOf("ґ"),
        "і" to listOf("ї"),
        "е" to listOf("є"),
        "ь" to listOf("ъ")
    )

    private val LP_BG = mapOf(
        "и" to listOf("ѝ")
    )

    private val LP_EL = mapOf(
        "α" to listOf("ά"),
        "ε" to listOf("έ"),
        "η" to listOf("ή"),
        "ι" to listOf("ί", "ϊ", "ΐ"),
        "ο" to listOf("ό"),
        "υ" to listOf("ύ", "ϋ", "ΰ"),
        "ω" to listOf("ώ"),
        // 首行只有 9 个键，0 放在 9 的后面
        "π" to listOf("0")
    )

    private val LP_HR = mapOf(
        "c" to listOf("č", "ć"),
        "d" to listOf("đ"),
        "s" to listOf("š"),
        "z" to listOf("ž")
    )

    private val LP_SL = mapOf(
        "c" to listOf("č", "ć"),
        "d" to listOf("đ"),
        "s" to listOf("š"),
        "z" to listOf("ž")
    )

    private val LP_ET = mapOf(
        "a" to listOf("ä", "å"),
        "o" to listOf("õ", "ö", "ø"),
        "s" to listOf("š"),
        "u" to listOf("ü"),
        "z" to listOf("ž")
    )

    private val LP_LV = mapOf(
        "a" to listOf("ā"),
        "c" to listOf("č"),
        "e" to listOf("ē"),
        "g" to listOf("ģ"),
        "i" to listOf("ī"),
        "k" to listOf("ķ"),
        "l" to listOf("ļ"),
        "n" to listOf("ņ"),
        "s" to listOf("š"),
        "u" to listOf("ū"),
        "z" to listOf("ž")
    )

    private val LP_LT = mapOf(
        "a" to listOf("ą"),
        "c" to listOf("č"),
        "e" to listOf("ė", "ę"),
        "i" to listOf("į"),
        "s" to listOf("š"),
        "u" to listOf("ų", "ū"),
        "z" to listOf("ž")
    )

    private val LP_VI = mapOf(
        "a" to listOf("ă", "â", "á", "à", "ả", "ã", "ạ", "ắ", "ằ", "ẳ", "ẵ", "ặ", "ấ", "ầ", "ẩ", "ẫ", "ậ"),
        "d" to listOf("đ"),
        "e" to listOf("ê", "é", "è", "ẻ", "ẽ", "ẹ", "ế", "ề", "ể", "ễ", "ệ"),
        "i" to listOf("í", "ì", "ỉ", "ĩ", "ị"),
        "o" to listOf("ô", "ơ", "ó", "ò", "ỏ", "õ", "ọ", "ố", "ồ", "ổ", "ỗ", "ộ", "ớ", "ờ", "ở", "ỡ", "ợ"),
        "u" to listOf("ư", "ú", "ù", "ủ", "ũ", "ụ", "ứ", "ừ", "ử", "ữ", "ự"),
        "y" to listOf("ý", "ỳ", "ỷ", "ỹ", "ỵ")
    )

    // ---------------------------------------------------------------- 各国标准扩展行

    /** 匈牙利移动标准：顶部独立变音行 + QWERTZ（全部 9 个变音字母一键直达，每行 ≤ 10 列） */
    private val ROW_HU_STD = listOf(
        listOf("á", "é", "í", "ó", "ö", "ő", "ú", "ü", "ű"),
        listOf("q", "w", "e", "r", "t", "z", "u", "i", "o", "p"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
        listOf("y", "x", "c", "v", "b", "n", "m")
    )

    /** 德语 QWERTZ + ü ö ä ß */
    private val ROW_DE_STD = listOf(
        listOf("q", "w", "e", "r", "t", "z", "u", "i", "o", "p", "ü"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ö", "ä"),
        listOf("y", "x", "c", "v", "b", "n", "m", "ß")
    )

    /** 西班牙语 QWERTY + ñ */
    private val ROW_ES_STD = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ñ"),
        listOf("z", "x", "c", "v", "b", "n", "m")
    )

    /** 瑞典语 / 芬兰语 QWERTY + å ö ä */
    private val ROW_SV_FI_STD = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "å"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ö", "ä"),
        listOf("z", "x", "c", "v", "b", "n", "m")
    )

    /** 挪威语 QWERTY + å ø æ */
    private val ROW_NB_STD = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "å"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ø", "æ"),
        listOf("z", "x", "c", "v", "b", "n", "m")
    )

    /** 丹麦语 QWERTY + å æ ø */
    private val ROW_DA_STD = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "å"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "æ", "ø"),
        listOf("z", "x", "c", "v", "b", "n", "m")
    )

    /** 土耳其语标准 Q 布局（含 ı ğ ü ş i ö ç） */
    private val ROW_TR_Q = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "ı", "o", "p", "ğ", "ü"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ş", "i"),
        listOf("z", "x", "c", "v", "b", "n", "m", "ö", "ç")
    )

    /** 爱沙尼亚语 QWERTY + ü õ ö ä */
    private val ROW_ET_STD = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "ü", "õ"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ö", "ä"),
        listOf("z", "x", "c", "v", "b", "n", "m")
    )

    /** 俄语 ЙЦУКЕН（ё 在 е 长按，ъ 在 ь 长按） */
    private val ROW_RU_JCUKEN = listOf(
        listOf("й", "ц", "у", "к", "е", "н", "г", "ш", "щ", "з", "х"),
        listOf("ф", "ы", "в", "а", "п", "р", "о", "л", "д", "ж", "э"),
        listOf("я", "ч", "с", "м", "и", "т", "ь", "б", "ю")
    )

    /** 乌克兰语 ЙЦУКЕН（完整 33 字母） */
    private val ROW_UK_JCUKEN = listOf(
        listOf("й", "ц", "у", "к", "е", "н", "г", "ш", "щ", "з", "х", "ї"),
        listOf("ф", "і", "в", "а", "п", "р", "о", "л", "д", "ж", "є"),
        listOf("я", "ч", "с", "м", "и", "т", "ь", "б", "ю", "ґ")
    )

    /** 保加利亚语国家标准 БДС（30 字母，ѝ 在 и 长按） */
    private val ROW_BG_BDS = listOf(
        listOf("у", "е", "и", "ш", "щ", "к", "с", "д", "з", "ц", "б"),
        listOf("ь", "я", "а", "о", "ж", "г", "т", "н", "в", "м", "ч"),
        listOf("ю", "й", "ъ", "ф", "х", "п", "р", "л")
    )

    /** 保加利亚语语音布局（Фонетична，30 字母） */
    private val ROW_BG_PHONETIC = listOf(
        listOf("я", "в", "е", "р", "т", "ъ", "у", "и", "о", "п", "ч"),
        listOf("а", "с", "д", "ф", "г", "х", "й", "к", "л", "ш", "щ"),
        listOf("з", "ь", "ц", "ж", "б", "н", "м", "ю")
    )

    /** 希腊语标准移动键盘（24 字母 + 词尾 ς） */
    private val ROW_EL_STD = listOf(
        listOf("ς", "ε", "ρ", "τ", "υ", "θ", "ι", "ο", "π"),
        listOf("α", "σ", "δ", "φ", "γ", "η", "ξ", "κ", "λ"),
        listOf("ζ", "χ", "ψ", "ω", "β", "ν", "μ")
    )

    // ---------------------------------------------------------------- 构建辅助

    /**
     * 为拉丁字母语言生成：默认布局 + 其余可选的 QWERTY / QWERTZ / AZERTY 变体。
     * @param baseUniqueName 默认输入法唯一名（如 keyboard-de）
     * @param defaultKind 默认布局属于哪个通用家族（避免重复列同一套无扩展变体）
     */
    private fun latinLanguage(
        code: String,
        fcitxLang: String,
        xkbBase: String,
        zhName: String,
        nativeName: String,
        localeTag: String,
        dictCode: String?,
        defaultLayoutId: String,
        defaultLayoutZhName: String,
        defaultRows: List<List<String>>,
        longPress: Map<String, List<String>>,
        includeQwertyVariant: Boolean = defaultLayoutId != "qwerty",
        includeQwertzVariant: Boolean = defaultLayoutId != "qwertz",
        includeAzertyVariant: Boolean = defaultLayoutId != "azerty",
        extraLayouts: List<KeyboardLayoutSpec> = emptyList(),
        note: String = ""
    ): KeyboardLanguage {
        val list = ArrayList<KeyboardLayoutSpec>()
        list += KeyboardLayoutSpec(
            uniqueName = "keyboard-$xkbBase",
            languageCode = code,
            layoutId = defaultLayoutId,
            layoutZhName = defaultLayoutZhName,
            displayName = zhName,
            spaceLabel = nativeName,
            rows = defaultRows,
            longPress = longPress,
            isDefault = true
        )
        list += extraLayouts
        if (includeQwertyVariant) {
            list += KeyboardLayoutSpec(
                uniqueName = "keyboard-$xkbBase-qwerty",
                languageCode = code,
                layoutId = "qwerty",
                layoutZhName = "QWERTY",
                displayName = "$zhName（QWERTY）",
                spaceLabel = "$nativeName (QWERTY)",
                rows = ROW_QWERTY,
                longPress = longPress
            )
        }
        if (includeQwertzVariant) {
            list += KeyboardLayoutSpec(
                uniqueName = "keyboard-$xkbBase-qwertz",
                languageCode = code,
                layoutId = "qwertz",
                layoutZhName = "QWERTZ",
                displayName = "$zhName（QWERTZ）",
                spaceLabel = "$nativeName (QWERTZ)",
                rows = ROW_QWERTZ,
                longPress = longPress
            )
        }
        if (includeAzertyVariant) {
            list += KeyboardLayoutSpec(
                uniqueName = "keyboard-$xkbBase-azerty",
                languageCode = code,
                layoutId = "azerty",
                layoutZhName = "AZERTY",
                displayName = "$zhName（AZERTY）",
                spaceLabel = "$nativeName (AZERTY)",
                rows = ROW_AZERTY,
                longPress = longPress
            )
        }
        return KeyboardLanguage(
            code = code,
            fcitxLang = fcitxLang,
            zhName = zhName,
            nativeName = nativeName,
            localeTag = localeTag,
            script = KeyboardScript.Latin,
            rtl = false,
            dictCode = dictCode,
            note = note,
            layouts = list
        )
    }

    // ---------------------------------------------------------------- 完整目录

    val languages: List<KeyboardLanguage> = listOf(
        // 英语（美式）
        latinLanguage(
            code = "en-US",
            fcitxLang = "en",
            xkbBase = "us",
            zhName = "英语（美式）",
            nativeName = "English (US)",
            localeTag = "en-US",
            dictCode = null,
            defaultLayoutId = "qwerty",
            defaultLayoutZhName = "QWERTY",
            defaultRows = ROW_QWERTY,
            longPress = LP_EN,
            extraLayouts = listOf(
                KeyboardLayoutSpec(
                    uniqueName = "keyboard-us-dvorak",
                    languageCode = "en-US",
                    layoutId = "dvorak",
                    layoutZhName = "德沃夏克 (Dvorak)",
                    displayName = "英语（德沃夏克）",
                    spaceLabel = "Dvorak",
                    rows = ROW_DVORAK,
                    longPress = LP_EN
                ),
                KeyboardLayoutSpec(
                    uniqueName = "keyboard-us-colemak",
                    languageCode = "en-US",
                    layoutId = "colemak",
                    layoutZhName = "Colemak",
                    displayName = "英语（Colemak）",
                    spaceLabel = "Colemak",
                    rows = ROW_COLEMAK,
                    longPress = LP_EN
                ),
                KeyboardLayoutSpec(
                    uniqueName = "keyboard-us-colemak_dh",
                    languageCode = "en-US",
                    layoutId = "colemak_dh",
                    layoutZhName = "Colemak-DH",
                    displayName = "英语（Colemak-DH）",
                    spaceLabel = "Colemak-DH",
                    rows = ROW_COLEMAK_DH,
                    longPress = LP_EN
                ),
                KeyboardLayoutSpec(
                    uniqueName = "keyboard-us-workman",
                    languageCode = "en-US",
                    layoutId = "workman",
                    layoutZhName = "Workman",
                    displayName = "英语（Workman）",
                    spaceLabel = "Workman",
                    rows = ROW_WORKMAN,
                    longPress = LP_EN
                ),
                KeyboardLayoutSpec(
                    uniqueName = "keyboard-us-clearflow",
                    languageCode = "en-US",
                    layoutId = "clearflow",
                    layoutZhName = "ClearFlow（滑行专用）",
                    displayName = "英语（ClearFlow）",
                    spaceLabel = "ClearFlow",
                    rows = ROW_CLEARFLOW,
                    longPress = LP_EN,
                    compactGlide = true
                ),
                KeyboardLayoutSpec(
                    uniqueName = "keyboard-us-kasroz",
                    languageCode = "en-US",
                    layoutId = "kasroz",
                    layoutZhName = "KASROZ（滑行专用）",
                    displayName = "英语（KASROZ）",
                    spaceLabel = "KASROZ",
                    rows = ROW_KASROZ,
                    longPress = LP_EN,
                    compactGlide = true
                )
            )
        ).let { us ->
            // 默认美式英语空格键保持简洁的 "English"
            us.copy(layouts = us.layouts.map {
                if (it.uniqueName == "keyboard-us") it.copy(spaceLabel = "English") else it
            })
        },
        // 英语（英式）
        latinLanguage(
            code = "en-GB",
            fcitxLang = "en",
            xkbBase = "gb",
            zhName = "英语（英式）",
            nativeName = "English (UK)",
            localeTag = "en-GB",
            dictCode = null,
            defaultLayoutId = "qwerty",
            defaultLayoutZhName = "QWERTY",
            defaultRows = ROW_QWERTY,
            longPress = LP_EN
        ),
        // 匈牙利语
        latinLanguage(
            code = "hu",
            fcitxLang = "hu",
            xkbBase = "hu",
            zhName = "匈牙利语",
            nativeName = "Magyar",
            localeTag = "hu-HU",
            dictCode = "hu",
            defaultLayoutId = "hu_qwertz",
            defaultLayoutZhName = "匈牙利标准 (QWERTZ)",
            defaultRows = ROW_HU_STD,
            longPress = LP_HU
        ),
        // 德语
        latinLanguage(
            code = "de",
            fcitxLang = "de",
            xkbBase = "de",
            zhName = "德语",
            nativeName = "Deutsch",
            localeTag = "de-DE",
            dictCode = "de",
            defaultLayoutId = "de_qwertz",
            defaultLayoutZhName = "德语标准 (QWERTZ)",
            defaultRows = ROW_DE_STD,
            longPress = LP_DE
        ),
        // 法语
        latinLanguage(
            code = "fr",
            fcitxLang = "fr",
            xkbBase = "fr",
            zhName = "法语",
            nativeName = "Français",
            localeTag = "fr-FR",
            dictCode = "fr",
            defaultLayoutId = "azerty",
            defaultLayoutZhName = "AZERTY",
            defaultRows = ROW_AZERTY,
            longPress = LP_FR
        ),
        // 西班牙语
        latinLanguage(
            code = "es",
            fcitxLang = "es",
            xkbBase = "es",
            zhName = "西班牙语",
            nativeName = "Español",
            localeTag = "es-ES",
            dictCode = "es",
            defaultLayoutId = "es_qwerty",
            defaultLayoutZhName = "西班牙语标准 (QWERTY + ñ)",
            defaultRows = ROW_ES_STD,
            longPress = LP_ES
        ),
        // 葡萄牙语
        latinLanguage(
            code = "pt",
            fcitxLang = "pt",
            xkbBase = "pt",
            zhName = "葡萄牙语",
            nativeName = "Português",
            localeTag = "pt-PT",
            dictCode = "pt",
            defaultLayoutId = "qwerty",
            defaultLayoutZhName = "QWERTY",
            defaultRows = ROW_QWERTY,
            longPress = LP_PT
        ),
        // 意大利语
        latinLanguage(
            code = "it",
            fcitxLang = "it",
            xkbBase = "it",
            zhName = "意大利语",
            nativeName = "Italiano",
            localeTag = "it-IT",
            dictCode = "it",
            defaultLayoutId = "qwerty",
            defaultLayoutZhName = "QWERTY",
            defaultRows = ROW_QWERTY,
            longPress = LP_IT
        ),
        // 荷兰语
        latinLanguage(
            code = "nl",
            fcitxLang = "nl",
            xkbBase = "nl",
            zhName = "荷兰语",
            nativeName = "Nederlands",
            localeTag = "nl-NL",
            dictCode = "nl",
            defaultLayoutId = "qwerty",
            defaultLayoutZhName = "QWERTY",
            defaultRows = ROW_QWERTY,
            longPress = LP_NL
        ),
        // 波兰语
        latinLanguage(
            code = "pl",
            fcitxLang = "pl",
            xkbBase = "pl",
            zhName = "波兰语",
            nativeName = "Polski",
            localeTag = "pl-PL",
            dictCode = "pl",
            defaultLayoutId = "qwerty",
            defaultLayoutZhName = "QWERTY",
            defaultRows = ROW_QWERTY,
            longPress = LP_PL
        ),
        // 捷克语
        latinLanguage(
            code = "cs",
            fcitxLang = "cs",
            xkbBase = "cz",
            zhName = "捷克语",
            nativeName = "Čeština",
            localeTag = "cs-CZ",
            dictCode = "cs",
            defaultLayoutId = "qwertz",
            defaultLayoutZhName = "QWERTZ",
            defaultRows = ROW_QWERTZ,
            longPress = LP_CS
        ),
        // 斯洛伐克语
        latinLanguage(
            code = "sk",
            fcitxLang = "sk",
            xkbBase = "sk",
            zhName = "斯洛伐克语",
            nativeName = "Slovenčina",
            localeTag = "sk-SK",
            dictCode = "sk",
            defaultLayoutId = "qwertz",
            defaultLayoutZhName = "QWERTZ",
            defaultRows = ROW_QWERTZ,
            longPress = LP_SK
        ),
        // 罗马尼亚语
        latinLanguage(
            code = "ro",
            fcitxLang = "ro",
            xkbBase = "ro",
            zhName = "罗马尼亚语",
            nativeName = "Română",
            localeTag = "ro-RO",
            dictCode = "ro",
            defaultLayoutId = "qwerty",
            defaultLayoutZhName = "QWERTY",
            defaultRows = ROW_QWERTY,
            longPress = LP_RO
        ),
        // 瑞典语
        latinLanguage(
            code = "sv",
            fcitxLang = "sv",
            xkbBase = "se",
            zhName = "瑞典语",
            nativeName = "Svenska",
            localeTag = "sv-SE",
            dictCode = "sv",
            defaultLayoutId = "sv_qwerty",
            defaultLayoutZhName = "瑞典语标准 (QWERTY + åöä)",
            defaultRows = ROW_SV_FI_STD,
            longPress = LP_SV_FI
        ),
        // 挪威语
        latinLanguage(
            code = "nb",
            fcitxLang = "nb",
            xkbBase = "no",
            zhName = "挪威语",
            nativeName = "Norsk bokmål",
            localeTag = "nb-NO",
            dictCode = "no",
            defaultLayoutId = "nb_qwerty",
            defaultLayoutZhName = "挪威语标准 (QWERTY + åøæ)",
            defaultRows = ROW_NB_STD,
            longPress = LP_NB_DA
        ),
        // 丹麦语
        latinLanguage(
            code = "da",
            fcitxLang = "da",
            xkbBase = "dk",
            zhName = "丹麦语",
            nativeName = "Dansk",
            localeTag = "da-DK",
            dictCode = "da",
            defaultLayoutId = "da_qwerty",
            defaultLayoutZhName = "丹麦语标准 (QWERTY + åæø)",
            defaultRows = ROW_DA_STD,
            longPress = LP_NB_DA
        ),
        // 芬兰语
        latinLanguage(
            code = "fi",
            fcitxLang = "fi",
            xkbBase = "fi",
            zhName = "芬兰语",
            nativeName = "Suomi",
            localeTag = "fi-FI",
            dictCode = "fi",
            defaultLayoutId = "fi_qwerty",
            defaultLayoutZhName = "芬兰语标准 (QWERTY + åöä)",
            defaultRows = ROW_SV_FI_STD,
            longPress = LP_SV_FI
        ),
        // 土耳其语
        latinLanguage(
            code = "tr",
            fcitxLang = "tr",
            xkbBase = "tr",
            zhName = "土耳其语",
            nativeName = "Türkçe",
            localeTag = "tr-TR",
            dictCode = "tr",
            defaultLayoutId = "tr_q",
            defaultLayoutZhName = "土耳其语 Q 布局",
            defaultRows = ROW_TR_Q,
            longPress = LP_TR
        ),
        // 俄语
        KeyboardLanguage(
            code = "ru",
            fcitxLang = "ru",
            zhName = "俄语",
            nativeName = "Русский",
            localeTag = "ru-RU",
            script = KeyboardScript.Cyrillic,
            dictCode = "ru",
            layouts = listOf(
                KeyboardLayoutSpec(
                    uniqueName = "keyboard-ru",
                    languageCode = "ru",
                    layoutId = "jcuken",
                    layoutZhName = "俄语标准 (ЙЦУКЕН)",
                    displayName = "俄语",
                    spaceLabel = "Русский",
                    rows = ROW_RU_JCUKEN,
                    longPress = LP_RU,
                    isDefault = true
                )
            )
        ),
        // 乌克兰语
        KeyboardLanguage(
            code = "uk",
            fcitxLang = "uk",
            zhName = "乌克兰语",
            nativeName = "Українська",
            localeTag = "uk-UA",
            script = KeyboardScript.Cyrillic,
            dictCode = "uk",
            layouts = listOf(
                KeyboardLayoutSpec(
                    uniqueName = "keyboard-ua",
                    languageCode = "uk",
                    layoutId = "jcuken",
                    layoutZhName = "乌克兰语标准 (ЙЦУКЕН)",
                    displayName = "乌克兰语",
                    spaceLabel = "Українська",
                    rows = ROW_UK_JCUKEN,
                    longPress = LP_UK,
                    isDefault = true
                )
            )
        ),
        // 保加利亚语
        KeyboardLanguage(
            code = "bg",
            fcitxLang = "bg",
            zhName = "保加利亚语",
            nativeName = "Български",
            localeTag = "bg-BG",
            script = KeyboardScript.Cyrillic,
            dictCode = "bg",
            layouts = listOf(
                KeyboardLayoutSpec(
                    uniqueName = "keyboard-bg",
                    languageCode = "bg",
                    layoutId = "bds",
                    layoutZhName = "保加利亚标准 (БДС)",
                    displayName = "保加利亚语",
                    spaceLabel = "Български",
                    rows = ROW_BG_BDS,
                    longPress = LP_BG,
                    isDefault = true
                ),
                KeyboardLayoutSpec(
                    uniqueName = "keyboard-bg-phonetic",
                    languageCode = "bg",
                    layoutId = "phonetic",
                    layoutZhName = "语音布局 (Фонетична)",
                    displayName = "保加利亚语（语音）",
                    spaceLabel = "Български (Фон.)",
                    rows = ROW_BG_PHONETIC,
                    longPress = LP_BG
                )
            )
        ),
        // 希腊语
        KeyboardLanguage(
            code = "el",
            fcitxLang = "el",
            zhName = "希腊语",
            nativeName = "Ελληνικά",
            localeTag = "el-GR",
            script = KeyboardScript.Greek,
            dictCode = "el",
            layouts = listOf(
                KeyboardLayoutSpec(
                    uniqueName = "keyboard-gr",
                    languageCode = "el",
                    layoutId = "standard",
                    layoutZhName = "希腊语标准",
                    displayName = "希腊语",
                    spaceLabel = "Ελληνικά",
                    rows = ROW_EL_STD,
                    longPress = LP_EL,
                    isDefault = true
                )
            )
        ),
        // 克罗地亚语
        latinLanguage(
            code = "hr",
            fcitxLang = "hr",
            xkbBase = "hr",
            zhName = "克罗地亚语",
            nativeName = "Hrvatski",
            localeTag = "hr-HR",
            dictCode = "hr",
            defaultLayoutId = "qwertz",
            defaultLayoutZhName = "QWERTZ",
            defaultRows = ROW_QWERTZ,
            longPress = LP_HR
        ),
        // 斯洛文尼亚语
        latinLanguage(
            code = "sl",
            fcitxLang = "sl",
            xkbBase = "si",
            zhName = "斯洛文尼亚语",
            nativeName = "Slovenščina",
            localeTag = "sl-SI",
            dictCode = "sl",
            defaultLayoutId = "qwertz",
            defaultLayoutZhName = "QWERTZ",
            defaultRows = ROW_QWERTZ,
            longPress = LP_SL
        ),
        // 爱沙尼亚语
        latinLanguage(
            code = "et",
            fcitxLang = "et",
            xkbBase = "ee",
            zhName = "爱沙尼亚语",
            nativeName = "Eesti",
            localeTag = "et-EE",
            dictCode = "et",
            defaultLayoutId = "et_qwerty",
            defaultLayoutZhName = "爱沙尼亚语标准 (QWERTY + üõöä)",
            defaultRows = ROW_ET_STD,
            longPress = LP_ET
        ),
        // 拉脱维亚语
        latinLanguage(
            code = "lv",
            fcitxLang = "lv",
            xkbBase = "lv",
            zhName = "拉脱维亚语",
            nativeName = "Latviešu",
            localeTag = "lv-LV",
            dictCode = "lv",
            defaultLayoutId = "qwerty",
            defaultLayoutZhName = "QWERTY",
            defaultRows = ROW_QWERTY,
            longPress = LP_LV
        ),
        // 立陶宛语
        latinLanguage(
            code = "lt",
            fcitxLang = "lt",
            xkbBase = "lt",
            zhName = "立陶宛语",
            nativeName = "Lietuvių",
            localeTag = "lt-LT",
            dictCode = "lt",
            defaultLayoutId = "qwerty",
            defaultLayoutZhName = "QWERTY",
            defaultRows = ROW_QWERTY,
            longPress = LP_LT
        ),
        // 印尼语
        latinLanguage(
            code = "id",
            fcitxLang = "id",
            xkbBase = "id",
            zhName = "印尼语",
            nativeName = "Bahasa Indonesia",
            localeTag = "id-ID",
            dictCode = "id",
            defaultLayoutId = "qwerty",
            defaultLayoutZhName = "QWERTY",
            defaultRows = ROW_QWERTY,
            longPress = LP_EN
        ),
        // 越南语
        latinLanguage(
            code = "vi",
            fcitxLang = "vi",
            xkbBase = "vn",
            zhName = "越南语",
            nativeName = "Tiếng Việt",
            localeTag = "vi-VN",
            dictCode = "vi",
            defaultLayoutId = "qwerty",
            defaultLayoutZhName = "QWERTY（长按输入声调）",
            defaultRows = ROW_QWERTY,
            longPress = LP_VI,
            note = "声调靠长按字母选。习惯用 Telex 的，添加下面的「越南语（Telex）」"
        )
    )

    // ---------------------------------------------------------------- 索引与查询

    val allLayouts: List<KeyboardLayoutSpec> = languages.flatMap { it.layouts }

    private val languageByCode: Map<String, KeyboardLanguage> = languages.associateBy { it.code }
    private val layoutByUniqueName: Map<String, KeyboardLayoutSpec> = allLayouts.associateBy { it.uniqueName }

    val defaultEnglish: KeyboardLayoutSpec = layoutByUniqueName.getValue("keyboard-us")

    fun findLayout(uniqueName: String): KeyboardLayoutSpec? = layoutByUniqueName[uniqueName]

    fun findLanguageByCode(code: String): KeyboardLanguage? = languageByCode[code]

    fun findLanguageByUniqueName(uniqueName: String): KeyboardLanguage? =
        findLayout(uniqueName)?.let { languageByCode[it.languageCode] }

    fun localeOf(uniqueName: String): Locale =
        findLanguageByUniqueName(uniqueName)?.locale ?: Locale.US

    /** 是否属于英语键盘（美式 / 英式及各种英语布局变体） */
    fun isEnglish(uniqueName: String): Boolean =
        uniqueName == "keyboard-us" || uniqueName.startsWith("keyboard-us-") ||
            uniqueName == "keyboard-gb" || uniqueName.startsWith("keyboard-gb-")

    /** 是否属于西班牙语键盘（西班牙语标准及 QWERTY / QWERTZ / AZERTY 变体） */
    fun isSpanish(uniqueName: String): Boolean =
        uniqueName == "keyboard-es" || uniqueName.startsWith("keyboard-es-")

    /** 是否属于目录里的键盘布局类输入法 */
    fun isCatalogKeyboard(uniqueName: String): Boolean = uniqueName in layoutByUniqueName

    /** 界面统一显示名：去掉 fcitx 可能带上的「键盘 - 」生硬前缀 */
    fun displayNameOf(uniqueName: String, fallback: String): String {
        layoutByUniqueName[uniqueName]?.let { return it.displayName }
        // 引擎自己的名字（中州韵、Anthy）普通人看不懂
        if (uniqueName == "rime") return "中文"
        if (uniqueName == "anthy") return "日语"
        if (uniqueName == HANGUL_IME) return "韩语"
        if (uniqueName == TELEX_IME) return "越南语（Telex）"
        return fallback
            .removePrefix("键盘 - ")
            .removePrefix("Keyboard - ")
            .trim()
            .ifEmpty { fallback }
    }

    /** 空格键上显示的简短名 */
    fun spaceLabelOf(uniqueName: String): String? = when (uniqueName) {
        HANGUL_IME -> "한국어"
        TELEX_IME -> "Tiếng Việt"
        else -> layoutByUniqueName[uniqueName]?.spaceLabel
    }

    /** 自带引擎、不用下载词典的语言（引擎随主程序带着，各 100 KB 左右） */
    const val HANGUL_IME = "hangul"
    const val TELEX_IME = "unikey"

    /** 按关键词搜索语言（匹配中文名、本族语名、语言代码、布局名） */
    fun searchLanguages(query: String): List<KeyboardLanguage> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return languages
        return languages.filter { lang ->
            lang.zhName.lowercase(Locale.ROOT).contains(q) ||
                lang.nativeName.lowercase(Locale.ROOT).contains(q) ||
                lang.code.lowercase(Locale.ROOT).contains(q) ||
                lang.fcitxLang.lowercase(Locale.ROOT).contains(q) ||
                lang.layouts.any {
                    it.layoutZhName.lowercase(Locale.ROOT).contains(q) ||
                        it.displayName.lowercase(Locale.ROOT).contains(q) ||
                        it.uniqueName.lowercase(Locale.ROOT).contains(q)
                }
        }
    }

    // ---------------------------------------------------------------- Locale 大小写转换

    fun uppercaseChar(s: String, locale: Locale): String = when (s) {
        "ß" -> "ẞ"
        "ς" -> "Σ"
        else -> s.uppercase(locale)
    }

    fun lowercaseChar(s: String, locale: Locale): String = when (s) {
        "ẞ" -> "ß"
        else -> s.lowercase(locale)
    }

    // ---------------------------------------------------------------- 构造 KeyDef 键盘行

    private val ROW0_ALT = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
    private val ROW1_ALT = listOf("@", "*", "+", "-", "=", "/", "#", "(", ")", ";", ":", "_")
    private val ROW2_ALT = listOf("'", ":", "\"", "?", "!", "~", "\\", "&", "%", "$")

    /**
     * 按 [KeyboardLayoutSpec] 生成虚拟键盘的按键网格。
     * - 字母行超过 10 列时按键宽自动按 `1f / count` 收窄，键盘总高度（行数与总高）不变。
     * - ClearFlow / KASROZ 沿用 5×6 专用滑行布局。
     */
    fun buildKeyLayout(spec: KeyboardLayoutSpec): List<List<KeyDef>> {
        if (spec.compactGlide) {
            return EnglishLayout.buildCompactGlideKeys(spec.rows.map { it.joinToString("").uppercase(Locale.US) })
        }
        // 默认美式 QWERTY 直接复用现有 TextKeyboard.Layout，保持完全一致的像素级手感
        if (spec.uniqueName == "keyboard-us") {
            return TextKeyboard.Layout
        }
        val letterRows = spec.rows
        val result = ArrayList<List<KeyDef>>(letterRows.size + 1)
        val digitRowIdx = if (letterRows.size == 4) 1 else 0
        val secondRowIdx = digitRowIdx + 1
        val lastLetterRowIdx = letterRows.lastIndex

        letterRows.forEachIndexed { rowIdx, row ->
            val count = row.size
            val isLastLetterRow = rowIdx == lastLetterRowIdx
            if (isLastLetterRow) {
                val sideW = when {
                    count <= 7 -> 0.15f
                    count == 8 -> 0.12f
                    count == 9 -> 0.11f
                    else -> 0.10f
                }
                val keyW = if (count <= 7) 0.1f else (1f - sideW * 2f) / count
                val keys = ArrayList<KeyDef>(count + 2)
                keys += CapsKey(sideW)
                row.forEachIndexed { colIdx, ch ->
                    val alt = if (rowIdx == secondRowIdx + 1) ROW2_ALT.getOrNull(colIdx).orEmpty() else ""
                    keys += buildLetterKey(ch, alt, keyW, spec)
                }
                keys += BackspaceKey(sideW)
                result += keys
            } else {
                val keyW = if (count <= 10) 0.1f else 1f / count
                val keys = row.mapIndexed { colIdx, ch ->
                    val alt = when (rowIdx) {
                        digitRowIdx -> ROW0_ALT.getOrNull(colIdx).orEmpty()
                        secondRowIdx -> ROW1_ALT.getOrNull(colIdx).orEmpty()
                        else -> ""
                    }
                    buildLetterKey(ch, alt, keyW, spec)
                }
                result += keys
            }
        }
        // 底栏（?123、逗号、地球键、空格、句号、回车）与标准布局一致
        result += listOf(
            LayoutSwitchKey("?123", GboardSymbolKeyboard.Page1Name),
            CommaKey(0.1f, Variant.Alternative),
            LanguageKey(),
            SpaceKey(),
            SymbolKey(".", 0.1f, Variant.Alternative),
            ReturnKey()
        )
        return result
    }

    private fun buildLetterKey(
        ch: String,
        alt: String,
        percentWidth: Float,
        spec: KeyboardLayoutSpec
    ): KeyDef {
        // 标点键（如 Dvorak 的 , . ' 或 Colemak 的 ;）
        if (ch.length == 1 && !ch[0].isLetter()) {
            return SymbolKey(ch, percentWidth = percentWidth)
        }
        val extras = spec.longPress[ch].orEmpty()
        val popup: Array<KeyDef.Popup> = if (extras.isNotEmpty()) {
            // 和其他键一样：默认选中角上标的那个，带重音的字母紧挨着它
            val items = buildList {
                if (alt.isNotEmpty()) add(alt)
                addAll(extras)
                add(ch)
            }.distinct().toTypedArray()
            if (alt.isNotEmpty()) {
                arrayOf(KeyDef.Popup.AltPreview(ch, alt), KeyDef.Popup.Keyboard.Explicit(items, ch))
            } else {
                arrayOf(KeyDef.Popup.Preview(ch), KeyDef.Popup.Keyboard.Explicit(items, ch))
            }
        } else if (alt.isNotEmpty()) {
            // 俄语、希腊语等没有现成长按表的字母：长按至少要能打出角上标的那个
            val preset = PopupPreset[ch].orEmpty()
            val menu = if (alt in preset) KeyDef.Popup.Keyboard.Preset(ch)
            // 键角上标的不是这个数字，就别混进来（法语布局的 Q 不在第一排）
            else KeyDef.Popup.Keyboard.Explicit((listOf(alt, ch) + preset.filterNot(LetterLongPress::isDigit)).distinct().toTypedArray(), ch)
            arrayOf(KeyDef.Popup.AltPreview(ch, alt), menu)
        } else {
            arrayOf(KeyDef.Popup.Preview(ch))
        }

        return if (alt.isNotEmpty()) {
            AlphabetKey(
                character = ch,
                punctuation = alt,
                popup = popup,
                percentWidth = percentWidth
            )
        } else {
            KeyDef(
                KeyDef.Appearance.AltText(
                    displayText = ch,
                    altText = "",
                    textSize = if (percentWidth < 0.088f) 22f else 25f,
                    percentWidth = percentWidth,
                    variant = Variant.Normal
                ),
                setOf(KeyDef.Behavior.Press(KeyAction.FcitxKeyAction(ch))),
                popup
            )
        }
    }

    // ---------------------------------------------------------------- 老用户 english_layout 迁移

    /** 计算迁移目标输入法唯一名（纯函数，方便单元测试） */
    internal fun legacyEnglishLayoutTarget(layout: EnglishLayout): String? = when (layout) {
        EnglishLayout.Qwerty -> null
        EnglishLayout.ClearFlow -> "keyboard-us-clearflow"
        EnglishLayout.Kasroz -> "keyboard-us-kasroz"
    }

    /** 将老版本已选的 ClearFlow / KASROZ 迁移为独立输入法并加入已启用列表，仅执行一次 */
    internal fun mergeMigratedImeList(enabled: List<String>, target: String?): List<String> {
        if (target == null || target in enabled) return enabled
        val idx = enabled.indexOf("keyboard-us")
        return if (idx >= 0) {
            enabled.toMutableList().apply { add(idx + 1, target) }
        } else {
            enabled + target
        }
    }

    suspend fun migrateLegacyEnglishLayoutOnce(ctx: Context, fcitx: FcitxAPI) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx.applicationContext)
        if (prefs.getBoolean(PREF_MIGRATED_ENGLISH_LAYOUT, false)) return
        val legacy = AppPrefs.getInstance().keyboard.englishLayout.getValue()
        val target = legacyEnglishLayoutTarget(legacy)
        if (target != null) {
            val available = fcitx.availableIme().mapTo(HashSet()) { it.uniqueName }
            if (target in available) {
                val now = fcitx.enabledIme().map { it.uniqueName }
                val next = mergeMigratedImeList(now, target)
                if (next != now) {
                    fcitx.setEnabledIme(next.toTypedArray())
                }
            }
        }
        prefs.edit { putBoolean(PREF_MIGRATED_ENGLISH_LAYOUT, true) }
    }
}
