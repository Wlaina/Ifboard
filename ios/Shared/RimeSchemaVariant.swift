import Foundation

/// 模糊音三项配置（与 Windows 端 `MainWindow.xaml` 及用户习惯对齐）：
/// - `zhChSh`: z = zh · c = ch · s = sh（默认关）
/// - `enEng`: en = eng（默认开）
/// - `inIng`: in = ing（默认开）
public struct FuzzyPinyinOptions: Equatable, Hashable {
    public var zhChSh: Bool
    public var enEng: Bool
    public var inIng: Bool

    public init(zhChSh: Bool = false, enEng: Bool = true, inIng: Bool = true) {
        self.zhChSh = zhChSh
        self.enEng = enEng
        self.inIng = inIng
    }

    public static let `default` = FuzzyPinyinOptions(zhChSh: false, enEng: true, inIng: true)
    public static let none = FuzzyPinyinOptions(zhChSh: false, enEng: false, inIng: false)

    public var isAnyEnabled: Bool {
        zhChSh || enEng || inIng
    }

    /// 3 位二进制编码后缀：全关时返回空串，否则返回 `_f<z><e><i>`（如默认 `_f011`）
    public var variantSuffix: String {
        guard isAnyEnabled else { return "" }
        return "_f\(zhChSh ? "1" : "0")\(enEng ? "1" : "0")\(inIng ? "1" : "0")"
    }

    /// 状态面板磁贴/摘要的简短中文描述
    public var shortSummary: String {
        var parts: [String] = []
        if zhChSh { parts.append("z/zh") }
        if enEng { parts.append("en/eng") }
        if inIng { parts.append("in/ing") }
        return parts.isEmpty ? "关" : parts.joined(separator: "·")
    }
}

/// Rime 预编译方案变体解析器：
/// - 键盘扩展禁止运行时部署（易 OOM），CI 在 `prepare-rime.sh` 中预编译 8 种模糊音组合；
/// - `double_pinyin_flypy` 默认采用原始双拼字母 `preedit_format`（仅保留消除大写间距）；
///   关闭「双拼显示原始字母」时切换至共享同一 `.prism.bin` 的 `_exp` 展开全拼变体，零额外 prism 体积与零额外内存；
/// - 所有变体共享唯一 `rime_ice.table.bin` 与唯一 `rime_ice.userdb`，切换模糊音或双拼显示不丢词频。
public enum RimeSchemaVariant {
    public static let baseRimeIce = "rime_ice"
    public static let baseFlypy = "double_pinyin_flypy"
    /// 首次冷启动默认首选变体（与默认全拼 + en/eng + in/ing 一致，避免首次启动加载两套方案）
    public static let defaultFirstSchemaId = "rime_ice_f011"

    /// 根据用户选择的逻辑方案、模糊音开关与「双拼显示原始字母」开关，返回实际交给 librime 的预编译 schema ID
    public static func resolveSchemaId(
        baseSchemaId: String,
        fuzzy: FuzzyPinyinOptions,
        flypyShowRawCode: Bool
    ) -> String {
        let base = normalizedBaseSchemaId(fromVariant: baseSchemaId)
        let suffix = fuzzy.variantSuffix
        if base == baseFlypy {
            let prefix = flypyShowRawCode ? baseFlypy : "\(baseFlypy)_exp"
            return prefix + suffix
        }
        return baseRimeIce + suffix
    }

    /// 将任意预编译变体 ID 还原为逻辑方案 ID（供状态面板与设置页展示，方案名始终不变）
    public static func normalizedBaseSchemaId(fromVariant schemaId: String) -> String {
        if schemaId.hasPrefix(baseFlypy) {
            return baseFlypy
        }
        return baseRimeIce
    }

    /// 列出全部 24 个预编译 schema ID（8 全拼 + 8 原始双拼 + 8 展开全拼双拼）
    public static var allPrecompiledSchemaIds: [String] {
        var ids: [String] = []
        let combos: [FuzzyPinyinOptions] = [
            FuzzyPinyinOptions(zhChSh: false, enEng: false, inIng: false),
            FuzzyPinyinOptions(zhChSh: false, enEng: false, inIng: true),
            FuzzyPinyinOptions(zhChSh: false, enEng: true, inIng: false),
            FuzzyPinyinOptions(zhChSh: false, enEng: true, inIng: true),
            FuzzyPinyinOptions(zhChSh: true, enEng: false, inIng: false),
            FuzzyPinyinOptions(zhChSh: true, enEng: false, inIng: true),
            FuzzyPinyinOptions(zhChSh: true, enEng: true, inIng: false),
            FuzzyPinyinOptions(zhChSh: true, enEng: true, inIng: true),
        ]
        for opt in combos {
            ids.append(resolveSchemaId(baseSchemaId: baseRimeIce, fuzzy: opt, flypyShowRawCode: true))
        }
        for opt in combos {
            ids.append(resolveSchemaId(baseSchemaId: baseFlypy, fuzzy: opt, flypyShowRawCode: true))
        }
        for opt in combos {
            ids.append(resolveSchemaId(baseSchemaId: baseFlypy, fuzzy: opt, flypyShowRawCode: false))
        }
        return ids
    }
}

/// 小鹤双拼编码显示格式化器（确保滑行输入预览与 Rime `preedit_format` 及输入框 `markedText` 保持一致）：
/// - `showRawCode == true`：按双拼两键音节分隔显示原始字母（如 `"ksjm"` → `"ks jm"`）；
/// - `showRawCode == false`：按 `double_pinyin_flypy.schema.yaml` 的 `preedit_format` 规则展开为完整全拼（如 `"ksjm"` → `"kong jian"`）。
public enum FlypyPreeditFormatter {
    private static let zeroInitialMap: [String: String] = [
        "aa": "a", "ee": "e", "oo": "o",
        "ai": "ai", "ei": "ei", "ao": "ao", "ou": "ou",
        "an": "an", "en": "en", "er": "er",
        "ah": "ang", "eg": "eng",
    ]

    /// 格式化滑行预览编码串（小鹤双拼）
    public static func formatGlidePreview(code: String, showRawCode: Bool) -> String {
        let lower = code.lowercased()
        guard !lower.isEmpty else { return "" }
        let chars = Array(lower)
        var syllables: [String] = []
        syllables.reserveCapacity((chars.count + 1) / 2)
        var idx = 0
        while idx < chars.count {
            if idx + 1 < chars.count {
                let pair = String([chars[idx], chars[idx + 1]])
                if showRawCode {
                    syllables.append(pair)
                } else {
                    syllables.append(expandSyllable(pair))
                }
                idx += 2
            } else {
                syllables.append(String(chars[idx]))
                idx += 1
            }
        }
        return syllables.joined(separator: " ")
    }

    /// 单个小鹤双拼 2 键音节展开为全拼（严格对齐 `double_pinyin_flypy.schema.yaml` 的 `translator/preedit_format`）
    public static func expandSyllable(_ pair: String) -> String {
        guard pair.count == 2 else { return pair }
        if let zero = zeroInitialMap[pair] {
            return zero
        }
        let chars = Array(pair)
        let iCh = chars[0]
        let fCh = chars[1]

        let initial: String
        switch iCh {
        case "v": initial = "zh"
        case "i": initial = "ch"
        case "u": initial = "sh"
        default: initial = String(iCh)
        }

        let finalPart: String
        switch fCh {
        case "q": finalPart = "iu"
        case "w": finalPart = "ei"
        case "e": finalPart = "e"
        case "r":
            finalPart = "dtnlgkhjqxyvuirzcs".contains(iCh) ? "uan" : "r"
        case "t":
            finalPart = "jqxy".contains(iCh) ? "ue" : "ve"
        case "y": finalPart = "un"
        case "u": finalPart = "u"
        case "i": finalPart = "i"
        case "o":
            finalPart = "dtnlgkhvuirzcs".contains(iCh) ? "uo" : "o"
        case "p": finalPart = "ie"
        case "a": finalPart = "a"
        case "s":
            finalPart = "jqx".contains(iCh) ? "iong" : "ong"
        case "d": finalPart = "ai"
        case "f": finalPart = "en"
        case "g": finalPart = "eng"
        case "h": finalPart = "ang"
        case "j": finalPart = "an"
        case "k":
            finalPart = "gkhvuirzcs".contains(iCh) ? "uai" : "ing"
        case "l":
            finalPart = "jqxnlb".contains(iCh) ? "iang" : "uang"
        case "z": finalPart = "ou"
        case "x":
            finalPart = "gkhvuirzcs".contains(iCh) ? "ua" : "ia"
        case "c": finalPart = "ao"
        case "v":
            if "dtgkhvuirzcs".contains(iCh) {
                finalPart = "ui"
            } else if "jqxy".contains(iCh) {
                finalPart = "u"
            } else {
                finalPart = "v"
            }
        case "b": finalPart = "in"
        case "n":
            finalPart = "bpmfdtnljqx".contains(iCh) ? "iao" : "n"
        case "m": finalPart = "ian"
        default:
            finalPart = String(fCh)
        }
        return initial + finalPart
    }
}
