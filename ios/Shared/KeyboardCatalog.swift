import Foundation

/// 键盘文字脚本类型（对齐安卓 `KeyboardCatalog.kt`）
public enum KeyboardScript: String, Equatable, Hashable {
    case latin
    case cyrillic
    case greek
}

/// 单个「语言 + 布局」定义（严格对齐安卓 `KeyboardCatalog.kt`，不含日语）
public struct KeyboardLayoutSpec: Identifiable, Equatable, Hashable {
    /// 稳定唯一标识（如 `en_qwerty`、`en_dvorak`、`hu_qwertz`、`de_qwertz`）
    public let id: String
    /// 所属语言代码（如 `en-US`、`hu`、`de`）
    public let languageCode: String
    /// 布局短代号（如 `qwerty`、`dvorak`、`colemak`、`workman`、`clearflow`、`kasroz`）
    public let layoutId: String
    /// 布局中文名（显示在语言详情页）
    public let layoutZhName: String
    /// 界面统一显示名
    public let displayName: String
    /// 空格键上显示的短名称
    public let spaceLabel: String
    /// 字母行（小写字符）；普通布局 3~4 行，ClearFlow / KASROZ 为 5×6 滑行专用布局
    public let rows: [[String]]
    /// 各小写字母的长按变音候选
    public let longPress: [String: [String]]
    /// 是否为 5×6 滑行专用布局（ClearFlow / KASROZ）
    public let compactGlide: Bool
    /// 是否为紧凑英文布局（收紧水平间距并铺满第二行，键面更宽，对应 1.7.6 #21）
    public let isCompact: Bool
    /// 是否为该语言的默认布局
    public let isDefault: Bool

    public init(
        id: String,
        languageCode: String,
        layoutId: String,
        layoutZhName: String,
        displayName: String,
        spaceLabel: String,
        rows: [[String]],
        longPress: [String: [String]] = [:],
        compactGlide: Bool = false,
        isCompact: Bool = false,
        isDefault: Bool = false
    ) {
        self.id = id
        self.languageCode = languageCode
        self.layoutId = layoutId
        self.layoutZhName = layoutZhName
        self.displayName = displayName
        self.spaceLabel = spaceLabel
        self.rows = rows
        self.longPress = longPress
        self.compactGlide = compactGlide
        self.isCompact = isCompact
        self.isDefault = isDefault
    }

    /// 对应的旧版 `EnglishLayout`（仅用于 5×6 ClearFlow / KASROZ 滑行布局复用与英文滑行判断）
    public var legacyEnglishLayout: EnglishLayout? {
        switch id {
        case "en_qwerty": return .qwerty
        case "en_clearflow": return .clearFlow
        case "en_kasroz": return .kasroz
        default: return nil
        }
    }
}

/// 单个语言条目（可包含多个可选布局）
public struct KeyboardLanguage: Identifiable, Equatable, Hashable {
    public var id: String { code }
    public let code: String
    public let zhName: String
    public let nativeName: String
    public let localeTag: String
    public let script: KeyboardScript
    /// FrequencyWords 2018 目录代码；英语走系统拼写与内置滑行词典，为 nil
    public let dictCode: String?
    public let note: String
    public let layouts: [KeyboardLayoutSpec]

    public var locale: Locale {
        Locale(identifier: localeTag)
    }

    public init(
        code: String,
        zhName: String,
        nativeName: String,
        localeTag: String,
        script: KeyboardScript = .latin,
        dictCode: String? = nil,
        note: String = "",
        layouts: [KeyboardLayoutSpec]
    ) {
        self.code = code
        self.zhName = zhName
        self.nativeName = nativeName
        self.localeTag = localeTag
        self.script = script
        self.dictCode = dictCode
        self.note = note
        self.layouts = layouts
    }
}

/// 多语言与多英文键盘布局目录（纯 Foundation，数据严格对齐安卓 `KeyboardCatalog.kt`；
/// iOS 无日语引擎，目录中不包含日语）。
public enum KeyboardCatalog {

    // MARK: - 通用字母行

    private static let rowQwerty: [[String]] = [
        ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p"],
        ["a", "s", "d", "f", "g", "h", "j", "k", "l"],
        ["z", "x", "c", "v", "b", "n", "m"],
    ]

    private static let rowQwertz: [[String]] = [
        ["q", "w", "e", "r", "t", "z", "u", "i", "o", "p"],
        ["a", "s", "d", "f", "g", "h", "j", "k", "l"],
        ["y", "x", "c", "v", "b", "n", "m"],
    ]

    private static let rowAzerty: [[String]] = [
        ["a", "z", "e", "r", "t", "y", "u", "i", "o", "p"],
        ["q", "s", "d", "f", "g", "h", "j", "k", "l", "m"],
        ["w", "x", "c", "v", "b", "n", "'"],
    ]

    private static let rowDvorak: [[String]] = [
        ["'", ",", ".", "p", "y", "f", "g", "c", "r", "l"],
        ["a", "o", "e", "u", "i", "d", "h", "t", "n", "s"],
        ["q", "j", "k", "x", "b", "m", "w", "v", "z"],
    ]

    private static let rowColemak: [[String]] = [
        ["q", "w", "f", "p", "g", "j", "l", "u", "y", ";"],
        ["a", "r", "s", "t", "d", "h", "n", "e", "i", "o"],
        ["z", "x", "c", "v", "b", "k", "m"],
    ]

    private static let rowColemakDH: [[String]] = [
        ["q", "w", "f", "p", "b", "j", "l", "u", "y", ";"],
        ["a", "r", "s", "t", "g", "m", "n", "e", "i", "o"],
        ["z", "x", "c", "d", "v", "k", "h"],
    ]

    private static let rowWorkman: [[String]] = [
        ["q", "d", "r", "w", "b", "j", "f", "u", "p", ";"],
        ["a", "s", "h", "t", "g", "y", "n", "e", "o", "i"],
        ["z", "x", "m", "c", "v", "k", "l"],
    ]

    private static let rowClearFlow: [[String]] = [
        ["q", "w", "c", "j"],
        ["y", "o", "h", "e", "v", "u"],
        ["x", "r", "t", "a", "l", "b"],
        ["f", "s", "i", "n", "d", "z"],
        ["p", "m", "g", "k"],
    ]

    private static let rowKasroz: [[String]] = [
        ["g", "d", "n", "m"],
        ["k", "a", "s", "r", "o", "z"],
        ["h", "e", "t", "i", "u", "f"],
        ["y", "c", "l", "p", "b", "q"],
        ["w", "v", "x", "j"],
    ]

    // MARK: - 各国扩展字母行

    private static let rowHuStd: [[String]] = [
        ["á", "é", "í", "ó", "ö", "ő", "ú", "ü", "ű"],
        ["q", "w", "e", "r", "t", "z", "u", "i", "o", "p"],
        ["a", "s", "d", "f", "g", "h", "j", "k", "l"],
        ["y", "x", "c", "v", "b", "n", "m"],
    ]

    private static let rowDeStd: [[String]] = [
        ["q", "w", "e", "r", "t", "z", "u", "i", "o", "p", "ü"],
        ["a", "s", "d", "f", "g", "h", "j", "k", "l", "ö", "ä"],
        ["y", "x", "c", "v", "b", "n", "m", "ß"],
    ]

    private static let rowEsStd: [[String]] = [
        ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p"],
        ["a", "s", "d", "f", "g", "h", "j", "k", "l", "ñ"],
        ["z", "x", "c", "v", "b", "n", "m"],
    ]

    private static let rowSvFiStd: [[String]] = [
        ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "å"],
        ["a", "s", "d", "f", "g", "h", "j", "k", "l", "ö", "ä"],
        ["z", "x", "c", "v", "b", "n", "m"],
    ]

    private static let rowNbStd: [[String]] = [
        ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "å"],
        ["a", "s", "d", "f", "g", "h", "j", "k", "l", "ø", "æ"],
        ["z", "x", "c", "v", "b", "n", "m"],
    ]

    private static let rowDaStd: [[String]] = [
        ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "å"],
        ["a", "s", "d", "f", "g", "h", "j", "k", "l", "æ", "ø"],
        ["z", "x", "c", "v", "b", "n", "m"],
    ]

    private static let rowTrQ: [[String]] = [
        ["q", "w", "e", "r", "t", "y", "u", "ı", "o", "p", "ğ", "ü"],
        ["a", "s", "d", "f", "g", "h", "j", "k", "l", "ş", "i"],
        ["z", "x", "c", "v", "b", "n", "m", "ö", "ç"],
    ]

    private static let rowEtStd: [[String]] = [
        ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "ü", "õ"],
        ["a", "s", "d", "f", "g", "h", "j", "k", "l", "ö", "ä"],
        ["z", "x", "c", "v", "b", "n", "m"],
    ]

    private static let rowRuJcuken: [[String]] = [
        ["й", "ц", "у", "к", "е", "н", "г", "ш", "щ", "з", "х"],
        ["ф", "ы", "в", "а", "п", "р", "о", "л", "д", "ж", "э"],
        ["я", "ч", "с", "м", "и", "т", "ь", "б", "ю"],
    ]

    private static let rowUkJcuken: [[String]] = [
        ["й", "ц", "у", "к", "е", "н", "г", "ш", "щ", "з", "х", "ї"],
        ["ф", "і", "в", "а", "п", "р", "о", "л", "д", "ж", "є"],
        ["я", "ч", "с", "м", "и", "т", "ь", "б", "ю", "ґ"],
    ]

    private static let rowBgBds: [[String]] = [
        ["у", "е", "и", "ш", "щ", "к", "с", "д", "з", "ц", "б"],
        ["ь", "я", "а", "о", "ж", "г", "т", "н", "в", "м", "ч"],
        ["ю", "й", "ъ", "ф", "х", "п", "р", "л"],
    ]

    private static let rowBgPhonetic: [[String]] = [
        ["я", "в", "е", "р", "т", "ъ", "у", "и", "о", "п", "ч"],
        ["а", "с", "д", "ф", "г", "х", "й", "к", "л", "ш", "щ"],
        ["з", "ь", "ц", "ж", "б", "н", "м", "ю"],
    ]

    private static let rowElStd: [[String]] = [
        ["ς", "ε", "ρ", "τ", "υ", "θ", "ι", "ο", "π"],
        ["α", "σ", "δ", "φ", "γ", "η", "ξ", "κ", "λ"],
        ["ζ", "χ", "ψ", "ω", "β", "ν", "μ"],
    ]

    // MARK: - 各语言长按变音表

    private static let lpEn: [String: [String]] = [
        "a": ["à", "á", "â", "ä", "æ", "ã", "å", "ā"],
        "c": ["ç", "ć", "č"],
        "e": ["è", "é", "ê", "ë", "ē", "ė", "ę"],
        "i": ["î", "ï", "í", "ī", "į", "ì"],
        "n": ["ñ", "ń"],
        "o": ["ô", "ö", "ò", "ó", "œ", "ø", "ō", "õ"],
        "s": ["ß", "ś", "š"],
        "u": ["û", "ü", "ù", "ú", "ū"],
        "y": ["ÿ"],
    ]

    private static let lpHu: [String: [String]] = [
        "a": ["á", "ä", "â", "à"],
        "e": ["é", "ë", "ê", "è"],
        "i": ["í", "î", "ï", "ì"],
        "o": ["ó", "ö", "ő", "ô", "ò"],
        "u": ["ú", "ü", "ű", "û", "ù"],
    ]

    private static let lpDe: [String: [String]] = [
        "a": ["ä", "à", "á", "â", "æ"],
        "e": ["é", "è", "ê", "ë"],
        "o": ["ö", "ó", "ò", "ô", "œ"],
        "s": ["ß", "ś", "š"],
        "u": ["ü", "ú", "ù", "û"],
    ]

    private static let lpFr: [String: [String]] = [
        "a": ["à", "â", "æ", "ä", "á"],
        "c": ["ç"],
        "e": ["é", "è", "ê", "ë"],
        "i": ["î", "ï", "í", "ì"],
        "o": ["ô", "œ", "ö", "ó", "ò"],
        "u": ["ù", "û", "ü", "ú"],
        "y": ["ÿ"],
    ]

    private static let lpEs: [String: [String]] = [
        "a": ["á", "à", "â", "ä"],
        "e": ["é", "è", "ê", "ë"],
        "i": ["í", "ì", "î", "ï"],
        "n": ["ñ"],
        "o": ["ó", "ò", "ô", "ö"],
        "u": ["ú", "ü", "ù", "û"],
    ]

    private static let lpPt: [String: [String]] = [
        "a": ["á", "à", "â", "ã", "ª"],
        "c": ["ç"],
        "e": ["é", "ê", "è", "ë"],
        "i": ["í", "ì", "î", "ï"],
        "o": ["ó", "ô", "õ", "ò", "º"],
        "u": ["ú", "ü", "ù", "û"],
    ]

    private static let lpIt: [String: [String]] = [
        "a": ["à", "á", "â", "ä"],
        "e": ["è", "é", "ê", "ë"],
        "i": ["ì", "í", "î", "ï"],
        "o": ["ò", "ó", "ô", "ö"],
        "u": ["ù", "ú", "û", "ü"],
    ]

    private static let lpNl: [String: [String]] = [
        "a": ["á", "à", "ä", "â"],
        "e": ["é", "ë", "è", "ê"],
        "i": ["ï", "í", "ì", "î"],
        "o": ["ó", "ö", "ò", "ô"],
        "u": ["ú", "ü", "ù", "û"],
        "y": ["ĳ", "ÿ"],
    ]

    private static let lpPl: [String: [String]] = [
        "a": ["ą", "á", "à", "ä"],
        "c": ["ć", "č", "ç"],
        "e": ["ę", "é", "è", "ë"],
        "l": ["ł"],
        "n": ["ń", "ñ"],
        "o": ["ó", "ö", "ò", "ô"],
        "s": ["ś", "š", "ß"],
        "z": ["ż", "ź", "ž"],
    ]

    private static let lpCs: [String: [String]] = [
        "a": ["á", "ä", "à", "â"],
        "c": ["č", "ć", "ç"],
        "d": ["ď"],
        "e": ["é", "ě", "è", "ë"],
        "i": ["í", "î", "ï"],
        "n": ["ň", "ń"],
        "o": ["ó", "ö", "ô"],
        "r": ["ř"],
        "s": ["š", "ś", "ß"],
        "t": ["ť"],
        "u": ["ů", "ú", "ü"],
        "y": ["ý"],
        "z": ["ž", "ź", "ż"],
    ]

    private static let lpSk: [String: [String]] = [
        "a": ["á", "ä", "à", "â"],
        "c": ["č", "ć", "ç"],
        "d": ["ď"],
        "e": ["é", "ě", "è", "ë"],
        "i": ["í"],
        "l": ["ĺ", "ľ", "ł"],
        "n": ["ň", "ń"],
        "o": ["ó", "ô", "ö"],
        "r": ["ŕ", "ř"],
        "s": ["š", "ś"],
        "t": ["ť"],
        "u": ["ú", "ů", "ü"],
        "y": ["ý"],
        "z": ["ž", "ź", "ż"],
    ]

    private static let lpRo: [String: [String]] = [
        "a": ["ă", "â", "á", "à"],
        "i": ["î", "í", "ì"],
        "s": ["ș", "ş", "ß"],
        "t": ["ț", "ţ"],
    ]

    private static let lpSvFi: [String: [String]] = [
        "a": ["å", "ä", "á", "à", "æ"],
        "e": ["é", "è", "ê", "ë"],
        "o": ["ö", "ø", "ó", "ò", "ô"],
        "u": ["ü", "ú", "ù"],
    ]

    private static let lpNbDa: [String: [String]] = [
        "a": ["å", "æ", "ä", "á", "à"],
        "e": ["é", "è", "ê"],
        "o": ["ø", "ö", "ó", "ò", "ô"],
        "u": ["ü", "ú", "ù"],
    ]

    private static let lpTr: [String: [String]] = [
        "a": ["â", "á", "à", "ä"],
        "c": ["ç"],
        "g": ["ğ"],
        "i": ["ı", "î", "í", "ï"],
        "ı": ["i", "î"],
        "o": ["ö", "ô", "ó"],
        "s": ["ş", "ß"],
        "u": ["ü", "û", "ú"],
    ]

    private static let lpRu: [String: [String]] = [
        "е": ["ё"], "ь": ["ъ"], "и": ["й"],
    ]

    private static let lpUk: [String: [String]] = [
        "г": ["ґ"], "і": ["ї"], "е": ["є"], "ь": ["ъ"],
    ]

    private static let lpBg: [String: [String]] = [
        "и": ["ѝ"],
    ]

    private static let lpEl: [String: [String]] = [
        "α": ["ά"], "ε": ["έ"], "η": ["ή"],
        "ι": ["ί", "ϊ", "ΐ"], "ο": ["ό"],
        "υ": ["ύ", "ϋ", "ΰ"], "ω": ["ώ"],
    ]

    private static let lpHrSl: [String: [String]] = [
        "c": ["č", "ć"], "d": ["đ"], "s": ["š"], "z": ["ž"],
    ]

    private static let lpEt: [String: [String]] = [
        "a": ["ä", "å"], "o": ["õ", "ö", "ø"], "s": ["š"], "u": ["ü"], "z": ["ž"],
    ]

    private static let lpLv: [String: [String]] = [
        "a": ["ā"], "c": ["č"], "e": ["ē"], "g": ["ģ"],
        "i": ["ī"], "k": ["ķ"], "l": ["ļ"], "n": ["ņ"],
        "s": ["š"], "u": ["ū"], "z": ["ž"],
    ]

    private static let lpLt: [String: [String]] = [
        "a": ["ą"], "c": ["č"], "e": ["ė", "ę"], "i": ["į"],
        "s": ["š"], "u": ["ų", "ū"], "z": ["ž"],
    ]

    private static let lpVi: [String: [String]] = [
        "a": ["ă", "â", "á", "à", "ả", "ã", "ạ", "ắ", "ằ", "ẳ", "ẵ", "ặ", "ấ", "ầ", "ẩ", "ẫ", "ậ"],
        "d": ["đ"],
        "e": ["ê", "é", "è", "ẻ", "ẽ", "ẹ", "ế", "ề", "ể", "ễ", "ệ"],
        "i": ["í", "ì", "ỉ", "ĩ", "ị"],
        "o": ["ô", "ơ", "ó", "ò", "ỏ", "õ", "ọ", "ố", "ồ", "ổ", "ỗ", "ộ", "ớ", "ờ", "ở", "ỡ", "ợ"],
        "u": ["ư", "ú", "ù", "ủ", "ũ", "ụ", "ứ", "ừ", "ử", "ữ", "ự"],
        "y": ["ý", "ỳ", "ỷ", "ỹ", "ỵ"],
    ]

    // MARK: - 构造辅助

    private static func latinLanguage(
        code: String,
        idPrefix: String,
        zhName: String,
        nativeName: String,
        localeTag: String,
        dictCode: String?,
        defaultLayoutId: String,
        defaultLayoutZhName: String,
        defaultRows: [[String]],
        defaultSpaceLabel: String? = nil,
        longPress: [String: [String]],
        extraLayouts: [KeyboardLayoutSpec] = [],
        note: String = ""
    ) -> KeyboardLanguage {
        var list: [KeyboardLayoutSpec] = [
            KeyboardLayoutSpec(
                id: "\(idPrefix)_\(defaultLayoutId)",
                languageCode: code,
                layoutId: defaultLayoutId,
                layoutZhName: defaultLayoutZhName,
                displayName: zhName,
                spaceLabel: defaultSpaceLabel ?? nativeName,
                rows: defaultRows,
                longPress: longPress,
                isDefault: true
            ),
        ]
        list.append(contentsOf: extraLayouts)
        if defaultLayoutId != "qwerty" {
            list.append(KeyboardLayoutSpec(
                id: "\(idPrefix)_qwerty",
                languageCode: code,
                layoutId: "qwerty",
                layoutZhName: "QWERTY",
                displayName: "\(zhName)（QWERTY）",
                spaceLabel: "\(nativeName) (QWERTY)",
                rows: rowQwerty,
                longPress: longPress
            ))
        }
        if defaultLayoutId != "qwertz" {
            list.append(KeyboardLayoutSpec(
                id: "\(idPrefix)_qwertz",
                languageCode: code,
                layoutId: "qwertz",
                layoutZhName: "QWERTZ",
                displayName: "\(zhName)（QWERTZ）",
                spaceLabel: "\(nativeName) (QWERTZ)",
                rows: rowQwertz,
                longPress: longPress
            ))
        }
        if defaultLayoutId != "azerty" {
            list.append(KeyboardLayoutSpec(
                id: "\(idPrefix)_azerty",
                languageCode: code,
                layoutId: "azerty",
                layoutZhName: "AZERTY",
                displayName: "\(zhName)（AZERTY）",
                spaceLabel: "\(nativeName) (AZERTY)",
                rows: rowAzerty,
                longPress: longPress
            ))
        }
        return KeyboardLanguage(
            code: code,
            zhName: zhName,
            nativeName: nativeName,
            localeTag: localeTag,
            script: .latin,
            dictCode: dictCode,
            note: note,
            layouts: list
        )
    }

    // MARK: - 完整 29 语言目录（严格对齐安卓 KeyboardCatalog.kt；不含日语）

    public static let languages: [KeyboardLanguage] = [
        latinLanguage(
            code: "en-US",
            idPrefix: "en",
            zhName: "英语（美式）",
            nativeName: "English (US)",
            localeTag: "en-US",
            dictCode: nil,
            defaultLayoutId: "qwerty",
            defaultLayoutZhName: "QWERTY",
            defaultRows: rowQwerty,
            defaultSpaceLabel: "English",
            longPress: lpEn,
            extraLayouts: [
                KeyboardLayoutSpec(
                    id: "en_compact",
                    languageCode: "en-US",
                    layoutId: "compact",
                    layoutZhName: "紧凑布局 (Compact)",
                    displayName: "英语（美式·紧凑）",
                    spaceLabel: "US Compact",
                    rows: rowQwerty,
                    longPress: lpEn,
                    isCompact: true
                ),
                KeyboardLayoutSpec(
                    id: "en_dvorak",
                    languageCode: "en-US",
                    layoutId: "dvorak",
                    layoutZhName: "德沃夏克 (Dvorak)",
                    displayName: "英语（德沃夏克）",
                    spaceLabel: "Dvorak",
                    rows: rowDvorak,
                    longPress: lpEn
                ),
                KeyboardLayoutSpec(
                    id: "en_colemak",
                    languageCode: "en-US",
                    layoutId: "colemak",
                    layoutZhName: "Colemak",
                    displayName: "英语（Colemak）",
                    spaceLabel: "Colemak",
                    rows: rowColemak,
                    longPress: lpEn
                ),
                KeyboardLayoutSpec(
                    id: "en_colemak_dh",
                    languageCode: "en-US",
                    layoutId: "colemak_dh",
                    layoutZhName: "Colemak-DH",
                    displayName: "英语（Colemak-DH）",
                    spaceLabel: "Colemak-DH",
                    rows: rowColemakDH,
                    longPress: lpEn
                ),
                KeyboardLayoutSpec(
                    id: "en_workman",
                    languageCode: "en-US",
                    layoutId: "workman",
                    layoutZhName: "Workman",
                    displayName: "英语（Workman）",
                    spaceLabel: "Workman",
                    rows: rowWorkman,
                    longPress: lpEn
                ),
                KeyboardLayoutSpec(
                    id: "en_clearflow",
                    languageCode: "en-US",
                    layoutId: "clearflow",
                    layoutZhName: "ClearFlow（滑行专用）",
                    displayName: "英语（ClearFlow）",
                    spaceLabel: "ClearFlow",
                    rows: rowClearFlow,
                    longPress: lpEn,
                    compactGlide: true
                ),
                KeyboardLayoutSpec(
                    id: "en_kasroz",
                    languageCode: "en-US",
                    layoutId: "kasroz",
                    layoutZhName: "KASROZ（滑行专用）",
                    displayName: "英语（KASROZ）",
                    spaceLabel: "KASROZ",
                    rows: rowKasroz,
                    longPress: lpEn,
                    compactGlide: true
                ),
            ]
        ),
        latinLanguage(
            code: "en-GB",
            idPrefix: "en_gb",
            zhName: "英语（英式）",
            nativeName: "English (UK)",
            localeTag: "en-GB",
            dictCode: nil,
            defaultLayoutId: "qwerty",
            defaultLayoutZhName: "QWERTY",
            defaultRows: rowQwerty,
            longPress: lpEn,
            extraLayouts: [
                KeyboardLayoutSpec(
                    id: "en_gb_compact",
                    languageCode: "en-GB",
                    layoutId: "compact",
                    layoutZhName: "紧凑布局 (Compact)",
                    displayName: "英语（英式·紧凑）",
                    spaceLabel: "UK Compact",
                    rows: rowQwerty,
                    longPress: lpEn,
                    isCompact: true
                ),
            ]
        ),
        latinLanguage(
            code: "hu",
            idPrefix: "hu",
            zhName: "匈牙利语",
            nativeName: "Magyar",
            localeTag: "hu-HU",
            dictCode: "hu",
            defaultLayoutId: "hu_qwertz",
            defaultLayoutZhName: "匈牙利标准 (QWERTZ)",
            defaultRows: rowHuStd,
            longPress: lpHu
        ),
        latinLanguage(
            code: "de",
            idPrefix: "de",
            zhName: "德语",
            nativeName: "Deutsch",
            localeTag: "de-DE",
            dictCode: "de",
            defaultLayoutId: "de_qwertz",
            defaultLayoutZhName: "德语标准 (QWERTZ)",
            defaultRows: rowDeStd,
            longPress: lpDe
        ),
        latinLanguage(
            code: "fr",
            idPrefix: "fr",
            zhName: "法语",
            nativeName: "Français",
            localeTag: "fr-FR",
            dictCode: "fr",
            defaultLayoutId: "azerty",
            defaultLayoutZhName: "AZERTY",
            defaultRows: rowAzerty,
            longPress: lpFr
        ),
        latinLanguage(
            code: "es",
            idPrefix: "es",
            zhName: "西班牙语",
            nativeName: "Español",
            localeTag: "es-ES",
            dictCode: "es",
            defaultLayoutId: "es_qwerty",
            defaultLayoutZhName: "西班牙语标准 (QWERTY + ñ)",
            defaultRows: rowEsStd,
            longPress: lpEs
        ),
        latinLanguage(
            code: "pt",
            idPrefix: "pt",
            zhName: "葡萄牙语",
            nativeName: "Português",
            localeTag: "pt-PT",
            dictCode: "pt",
            defaultLayoutId: "qwerty",
            defaultLayoutZhName: "QWERTY",
            defaultRows: rowQwerty,
            longPress: lpPt
        ),
        latinLanguage(
            code: "it",
            idPrefix: "it",
            zhName: "意大利语",
            nativeName: "Italiano",
            localeTag: "it-IT",
            dictCode: "it",
            defaultLayoutId: "qwerty",
            defaultLayoutZhName: "QWERTY",
            defaultRows: rowQwerty,
            longPress: lpIt
        ),
        latinLanguage(
            code: "nl",
            idPrefix: "nl",
            zhName: "荷兰语",
            nativeName: "Nederlands",
            localeTag: "nl-NL",
            dictCode: "nl",
            defaultLayoutId: "qwerty",
            defaultLayoutZhName: "QWERTY",
            defaultRows: rowQwerty,
            longPress: lpNl
        ),
        latinLanguage(
            code: "pl",
            idPrefix: "pl",
            zhName: "波兰语",
            nativeName: "Polski",
            localeTag: "pl-PL",
            dictCode: "pl",
            defaultLayoutId: "qwerty",
            defaultLayoutZhName: "QWERTY",
            defaultRows: rowQwerty,
            longPress: lpPl
        ),
        latinLanguage(
            code: "cs",
            idPrefix: "cs",
            zhName: "捷克语",
            nativeName: "Čeština",
            localeTag: "cs-CZ",
            dictCode: "cs",
            defaultLayoutId: "qwertz",
            defaultLayoutZhName: "QWERTZ",
            defaultRows: rowQwertz,
            longPress: lpCs
        ),
        latinLanguage(
            code: "sk",
            idPrefix: "sk",
            zhName: "斯洛伐克语",
            nativeName: "Slovenčina",
            localeTag: "sk-SK",
            dictCode: "sk",
            defaultLayoutId: "qwertz",
            defaultLayoutZhName: "QWERTZ",
            defaultRows: rowQwertz,
            longPress: lpSk
        ),
        latinLanguage(
            code: "ro",
            idPrefix: "ro",
            zhName: "罗马尼亚语",
            nativeName: "Română",
            localeTag: "ro-RO",
            dictCode: "ro",
            defaultLayoutId: "qwerty",
            defaultLayoutZhName: "QWERTY",
            defaultRows: rowQwerty,
            longPress: lpRo
        ),
        latinLanguage(
            code: "sv",
            idPrefix: "sv",
            zhName: "瑞典语",
            nativeName: "Svenska",
            localeTag: "sv-SE",
            dictCode: "sv",
            defaultLayoutId: "sv_qwerty",
            defaultLayoutZhName: "瑞典语标准 (QWERTY + åöä)",
            defaultRows: rowSvFiStd,
            longPress: lpSvFi
        ),
        latinLanguage(
            code: "nb",
            idPrefix: "nb",
            zhName: "挪威语",
            nativeName: "Norsk bokmål",
            localeTag: "nb-NO",
            dictCode: "no",
            defaultLayoutId: "nb_qwerty",
            defaultLayoutZhName: "挪威语标准 (QWERTY + åøæ)",
            defaultRows: rowNbStd,
            longPress: lpNbDa
        ),
        latinLanguage(
            code: "da",
            idPrefix: "da",
            zhName: "丹麦语",
            nativeName: "Dansk",
            localeTag: "da-DK",
            dictCode: "da",
            defaultLayoutId: "da_qwerty",
            defaultLayoutZhName: "丹麦语标准 (QWERTY + åæø)",
            defaultRows: rowDaStd,
            longPress: lpNbDa
        ),
        latinLanguage(
            code: "fi",
            idPrefix: "fi",
            zhName: "芬兰语",
            nativeName: "Suomi",
            localeTag: "fi-FI",
            dictCode: "fi",
            defaultLayoutId: "fi_qwerty",
            defaultLayoutZhName: "芬兰语标准 (QWERTY + åöä)",
            defaultRows: rowSvFiStd,
            longPress: lpSvFi
        ),
        latinLanguage(
            code: "tr",
            idPrefix: "tr",
            zhName: "土耳其语",
            nativeName: "Türkçe",
            localeTag: "tr-TR",
            dictCode: "tr",
            defaultLayoutId: "tr_q",
            defaultLayoutZhName: "土耳其语 Q 布局",
            defaultRows: rowTrQ,
            longPress: lpTr
        ),
        KeyboardLanguage(
            code: "ru",
            zhName: "俄语",
            nativeName: "Русский",
            localeTag: "ru-RU",
            script: .cyrillic,
            dictCode: "ru",
            layouts: [
                KeyboardLayoutSpec(
                    id: "ru_jcuken",
                    languageCode: "ru",
                    layoutId: "jcuken",
                    layoutZhName: "俄语标准 (ЙЦУКЕН)",
                    displayName: "俄语",
                    spaceLabel: "Русский",
                    rows: rowRuJcuken,
                    longPress: lpRu,
                    isDefault: true
                ),
            ]
        ),
        KeyboardLanguage(
            code: "uk",
            zhName: "乌克兰语",
            nativeName: "Українська",
            localeTag: "uk-UA",
            script: .cyrillic,
            dictCode: "uk",
            layouts: [
                KeyboardLayoutSpec(
                    id: "uk_jcuken",
                    languageCode: "uk",
                    layoutId: "jcuken",
                    layoutZhName: "乌克兰语标准 (ЙЦУКЕН)",
                    displayName: "乌克兰语",
                    spaceLabel: "Українська",
                    rows: rowUkJcuken,
                    longPress: lpUk,
                    isDefault: true
                ),
            ]
        ),
        KeyboardLanguage(
            code: "bg",
            zhName: "保加利亚语",
            nativeName: "Български",
            localeTag: "bg-BG",
            script: .cyrillic,
            dictCode: "bg",
            layouts: [
                KeyboardLayoutSpec(
                    id: "bg_bds",
                    languageCode: "bg",
                    layoutId: "bds",
                    layoutZhName: "保加利亚标准 (БДС)",
                    displayName: "保加利亚语",
                    spaceLabel: "Български",
                    rows: rowBgBds,
                    longPress: lpBg,
                    isDefault: true
                ),
                KeyboardLayoutSpec(
                    id: "bg_phonetic",
                    languageCode: "bg",
                    layoutId: "phonetic",
                    layoutZhName: "语音布局 (Фонетична)",
                    displayName: "保加利亚语（语音）",
                    spaceLabel: "Български (Фон.)",
                    rows: rowBgPhonetic,
                    longPress: lpBg
                ),
            ]
        ),
        KeyboardLanguage(
            code: "el",
            zhName: "希腊语",
            nativeName: "Ελληνικά",
            localeTag: "el-GR",
            script: .greek,
            dictCode: "el",
            layouts: [
                KeyboardLayoutSpec(
                    id: "el_standard",
                    languageCode: "el",
                    layoutId: "standard",
                    layoutZhName: "希腊语标准",
                    displayName: "希腊语",
                    spaceLabel: "Ελληνικά",
                    rows: rowElStd,
                    longPress: lpEl,
                    isDefault: true
                ),
            ]
        ),
        latinLanguage(
            code: "hr",
            idPrefix: "hr",
            zhName: "克罗地亚语",
            nativeName: "Hrvatski",
            localeTag: "hr-HR",
            dictCode: "hr",
            defaultLayoutId: "qwertz",
            defaultLayoutZhName: "QWERTZ",
            defaultRows: rowQwertz,
            longPress: lpHrSl
        ),
        latinLanguage(
            code: "sl",
            idPrefix: "sl",
            zhName: "斯洛文尼亚语",
            nativeName: "Slovenščina",
            localeTag: "sl-SI",
            dictCode: "sl",
            defaultLayoutId: "qwertz",
            defaultLayoutZhName: "QWERTZ",
            defaultRows: rowQwertz,
            longPress: lpHrSl
        ),
        latinLanguage(
            code: "et",
            idPrefix: "et",
            zhName: "爱沙尼亚语",
            nativeName: "Eesti",
            localeTag: "et-EE",
            dictCode: "et",
            defaultLayoutId: "et_qwerty",
            defaultLayoutZhName: "爱沙尼亚语标准 (QWERTY + üõöä)",
            defaultRows: rowEtStd,
            longPress: lpEt
        ),
        latinLanguage(
            code: "lv",
            idPrefix: "lv",
            zhName: "拉脱维亚语",
            nativeName: "Latviešu",
            localeTag: "lv-LV",
            dictCode: "lv",
            defaultLayoutId: "qwerty",
            defaultLayoutZhName: "QWERTY",
            defaultRows: rowQwerty,
            longPress: lpLv
        ),
        latinLanguage(
            code: "lt",
            idPrefix: "lt",
            zhName: "立陶宛语",
            nativeName: "Lietuvių",
            localeTag: "lt-LT",
            dictCode: "lt",
            defaultLayoutId: "qwerty",
            defaultLayoutZhName: "QWERTY",
            defaultRows: rowQwerty,
            longPress: lpLt
        ),
        latinLanguage(
            code: "id",
            idPrefix: "id",
            zhName: "印尼语",
            nativeName: "Bahasa Indonesia",
            localeTag: "id-ID",
            dictCode: "id",
            defaultLayoutId: "qwerty",
            defaultLayoutZhName: "QWERTY",
            defaultRows: rowQwerty,
            longPress: lpEn
        ),
        latinLanguage(
            code: "vi",
            idPrefix: "vi",
            zhName: "越南语",
            nativeName: "Tiếng Việt",
            localeTag: "vi-VN",
            dictCode: "vi",
            defaultLayoutId: "qwerty",
            defaultLayoutZhName: "QWERTY（长按输入声调）",
            defaultRows: rowQwerty,
            longPress: lpVi,
            note: "提供拉丁字母与长按声调，暂不支持 Telex 输入法"
        ),
    ]

    public static let allLayouts: [KeyboardLayoutSpec] = languages.flatMap(\.layouts)
    private static let layoutById: [String: KeyboardLayoutSpec] = Dictionary(uniqueKeysWithValues: allLayouts.map { ($0.id, $0) })
    private static let languageByCode: [String: KeyboardLanguage] = Dictionary(uniqueKeysWithValues: languages.map { ($0.code, $0) })

    public static let defaultEnglish: KeyboardLayoutSpec = layoutById["en_qwerty"]!

    public static func findLayout(_ id: String) -> KeyboardLayoutSpec? {
        layoutById[id]
    }

    public static func findLanguage(code: String) -> KeyboardLanguage? {
        languageByCode[code]
    }

    public static func findLanguage(forLayoutId id: String) -> KeyboardLanguage? {
        guard let spec = layoutById[id] else { return nil }
        return languageByCode[spec.languageCode]
    }

    public static func isEnglishLayout(_ id: String) -> Bool {
        guard let spec = layoutById[id] else { return true }
        return spec.languageCode == "en-US" || spec.languageCode == "en-GB"
    }

    public static func searchLanguages(_ query: String) -> [KeyboardLanguage] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !q.isEmpty else { return languages }
        return languages.filter { lang in
            lang.zhName.lowercased().contains(q)
                || lang.nativeName.lowercased().contains(q)
                || lang.code.lowercased().contains(q)
                || lang.layouts.contains(where: {
                    $0.layoutZhName.lowercased().contains(q)
                        || $0.displayName.lowercased().contains(q)
                        || $0.id.lowercased().contains(q)
                })
        }
    }

    /// 供键盘地球键 / 语言键在中文与多个已启用外语/英文布局之间循环切换（纯函数）
    /// 返回 `(nextIsAscii, nextLayoutId)`
    public static func cycleNextInputMode(
        isAscii: Bool,
        currentLayoutId: String,
        enabledLayoutIds: [String]
    ) -> (isAscii: Bool, layoutId: String) {
        let list = enabledLayoutIds.isEmpty ? [defaultEnglish.id] : enabledLayoutIds
        if !isAscii {
            return (true, list[0])
        }
        guard let idx = list.firstIndex(of: currentLayoutId) else {
            return (false, list[0])
        }
        if idx + 1 < list.count {
            return (true, list[idx + 1])
        }
        return (false, list[0])
    }

    private static let row0Alt = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"]
    private static let row1Alt = ["@", "*", "+", "-", "=", "/", "#", "(", ")", ";", ":", "_"]
    private static let row2Alt = ["'", ":", "\"", "?", "!", "~", "\\", "&", "%", "$"]

    /// 将非 5×6 布局的 `rows` 转为带默认下滑符号的键位数组（供 `KeyboardLayout` 渲染）
    public static func swipeRows(for spec: KeyboardLayoutSpec) -> [[(letter: String, swipe: String)]] {
        guard !spec.compactGlide else { return [] }
        let digitRowIdx = (spec.rows.count == 4) ? 1 : 0
        let secondRowIdx = digitRowIdx + 1
        let thirdRowIdx = digitRowIdx + 2
        return spec.rows.enumerated().map { rowIdx, row in
            row.enumerated().map { colIdx, ch in
                let swipe: String
                if rowIdx == digitRowIdx {
                    swipe = colIdx < row0Alt.count ? row0Alt[colIdx] : ""
                } else if rowIdx == secondRowIdx {
                    swipe = colIdx < row1Alt.count ? row1Alt[colIdx] : ""
                } else if rowIdx == thirdRowIdx {
                    swipe = colIdx < row2Alt.count ? row2Alt[colIdx] : ""
                } else {
                    swipe = ""
                }
                return (ch, swipe)
            }
        }
    }

    /// 兼容特殊字母大小写（德语 ß → ẞ，希腊语 ς → Σ）
    public static func uppercaseChar(_ s: String, locale: Locale = Locale(identifier: "en_US")) -> String {
        switch s {
        case "ß": return "ẞ"
        case "ς": return "Σ"
        default: return s.uppercased(with: locale)
        }
    }
}
