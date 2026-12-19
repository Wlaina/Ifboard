import UIKit

/// 键盘层定义，对齐安卓版 Ifboard 四层结构：
/// - letters：TextKeyboard（字母层）
/// - symbols1：GboardSymbolKeyboard.Page1（?123 第一页）
/// - symbols2：GboardSymbolKeyboard.Page2（=\< 第二页）
/// - numbers：NumberKeyboard（数字层，含左侧可滚动符号条）
enum Layer: Equatable {
    case letters
    case symbols1
    case symbols2
    case numbers
}

/// 逗号键长按菜单项（对齐安卓 CommaKey 的 Popup.Menu）
enum CommaMenuAction: Equatable {
    case clipboard
    case emoji
    case settings
}

/// 空格键 / 语言键长按弹出的输入模式与方案选项
enum InputModeChoice: Int, CaseIterable, Equatable {
    case rimeIce = 0
    case doublePinyin = 1
    case english = 2

    func title(lastDoublePinyin: RimeSchema = .doublePinyinFlypy) -> String {
        switch self {
        case .rimeIce: return "全拼"
        case .doublePinyin:
            let dp = lastDoublePinyin.isDoublePinyin ? lastDoublePinyin : .doublePinyinFlypy
            return dp.shortName
        case .english: return "英文"
        }
    }
}

enum KeyKind: Equatable {
    /// 字母层字母键：点按输入字母（经 Rime/英文），下滑输入 swipe 符号或自定义下滑动作，长按弹候选
    case letter(String, swipe: String)
    /// 字母层底行标点键（, 或 .）：点按经 Rime，逗号长按弹功能菜单，句号长按弹 8×2 符号面板
    case punct(String, isComma: Bool)
    /// 符号层 / 数字层 / 滑行布局边角直接上屏字符键（对齐安卓 GbSymKey / NumPadKey）
    case commit(String)
    case shift
    case backspace
    /// 层切换键（?123 / =\< / 返回 / 12/34 / !?#）
    case layer(Layer, label: String, isDigitGrid: Bool = false)
    /// 全面屏底行语言切换键（短按切中英，长按弹方案选择器）
    case langSwitch
    /// 非全面屏系统地球键（短按切系统输入法，长按弹方案选择器）
    case globe
    /// 5×6 英文滑行布局右侧表情切换键（对齐安卓 EnglishLayout ImagePickerSwitchKey）
    case emoji
    /// 主空格键（短按选首选或输空格，左右滑移光标，长按弹方案选择器）
    case space
    /// 数字层右侧小空格键
    case miniSpace
    case ret
}

/// 按键外观变体（严格对齐安卓 KeyDef.Appearance.Variant）
enum KeyVariant: Equatable {
    case normal
    case altForeground
    case alternative
    case accent
}

struct Key {
    let kind: KeyKind
    var frame: CGRect = .zero
    /// 仅第 1 行数字副标显示右上角提示（对齐安卓 AltTextKeyView 的 TopRight 逻辑）
    var cornerHint: String? = nil
    var variant: KeyVariant = .normal
    /// 对齐安卓 KeyView.isPill：Return 与 ?123 / ABC / 返回 为药丸形状
    var isPill: Bool = false
    /// 对应安卓 KeyDef.Appearance.Text.textSize（可选，未指定则由 KeyboardView 按 kind 取默认字号）
    var textSize: CGFloat? = nil
}

/// 长按候选与标点映射预设（严格对齐安卓 PopupComponent.kt / PopupPreset.kt / default.yaml）
enum KeyboardPresets {
    /// Gboard 拼音声调扩展（对应安卓 PopupComponent.GboardTones）
    static let pinyinTones: [String: [String]] = [
        "a": ["ā", "á", "ǎ", "à"],
        "e": ["ê", "é", "ě", "ē", "è"],
        "i": ["ī", "í", "ǐ", "ì"],
        "o": ["ō", "ó", "ǒ", "ò"],
        "u": ["ü", "ú", "ǔ", "ū", "ù"],
        "v": ["ü", "ǘ", "ǚ", "ǖ", "ǜ"],
    ]

    /// 字母第一行对应的数字（对应安卓 TextKeyboard.Layout 第 1 行）
    static let topRowDigits: [String: String] = [
        "q": "1", "w": "2", "e": "3", "r": "4", "t": "5",
        "y": "6", "u": "7", "i": "8", "o": "9", "p": "0",
    ]

    /// 字母长按候选顺序：对齐安卓 PopupComponent.gboardOrder
    /// 第一行：[数字, 小写, 大写, 声调...]；第 2/3 行：[小写, 大写, 声调...]
    /// 当当前双拼方案把 `;` 作为韵母编码键（微软 / 搜狗 / 紫光双拼）时，L 键长按首位额外提供 `;`
    static func letterLongPressItems(for letter: String, includeSemicolon: Bool = false) -> [String] {
        let lower = letter.lowercased()
        let upper = letter.uppercased()
        var items: [String] = []
        if includeSemicolon && lower == "l" {
            items.append(";")
        }
        if let digit = topRowDigits[lower] {
            items.append(digit)
        }
        items.append(lower)
        items.append(upper)
        if let tones = pinyinTones[lower] {
            items.append(contentsOf: tones)
        }
        return items
    }

    /// 句号键长按 8×2 符号面板（对齐安卓 PopupComponent.GboardSymbolGrid["."]）
    static let periodGridColumns = 8
    static let periodGridInitialFocus = 14 // "……"
    static let periodGridKeys: [String] = [
        "^_^", ":)", ":(", ":D", ":P", "&", "$", "^",
        "%", "_", ";", ":", "、", "!", "……", "?",
    ]

    /// 数字层左侧可滚动符号条（对齐安卓 NumberKeyboard.stripSymbols）
    /// 显示为 "−" 时实际提交 ASCII "-"
    static let numberStripItems: [(display: String, commit: String)] = [
        ("+", "+"), ("−", "-"), ("*", "*"), ("/", "/"),
        ("(", "("), (")", ")"), (",", ","), (":", ":"),
        ("=", "="), ("#", "#"), ("^", "^"), ("~", "~"),
        ("!", "!"), ("×", "×"), ("÷", "÷"),
    ]

    /// 键面/气泡标点显示：对齐安卓 Rime 输入法（PunctuationComponent.enabled == false），
    /// 句号键/逗号键与下滑符号预览在中文模式下同样保持半角符号 `.` `,` 等，
    /// 实际输出全角/半角标点由 Rime 的 `ascii_punct` / `full_shape` 开关控制。
    static func displayPunctuation(_ raw: String, isAsciiMode: Bool) -> String {
        _ = isAsciiMode
        return raw
    }
}

/// 按安卓版 Ifboard 的相对宽度比例（percentWidth）与按键外观变体排布四层键盘。
enum KeyboardLayout {
    private struct Spec {
        let kind: KeyKind
        let weight: CGFloat
        var cornerHint: String? = nil
        var variant: KeyVariant = .normal
        var isPill: Bool = false
        var textSize: CGFloat? = nil
    }

    /// 计算给定宽度和顶部起点下的全部按键 frame
    static func keys(
        for layer: Layer,
        width: CGFloat,
        top: CGFloat,
        showGlobe: Bool,
        showLangSwitchKey: Bool = true,
        letterLayout: EnglishLayout = .qwerty,
        useSemicolonOnL: Bool = false,
        metrics: KeyboardMetrics = KeyboardLayoutMetrics.metrics(isLandscape: false, heightScalePercent: 100)
    ) -> [Key] {
        guard width > 0 else { return [] }
        let isNumbers = (layer == .numbers)
        let isFiveRowGlide = (layer == .letters && letterLayout.isFiveRowGlideLayout)
        let rowHeight: CGFloat
        let rowGap: CGFloat
        if isNumbers {
            rowHeight = metrics.numberRowHeight
            rowGap = metrics.numberRowGap
        } else if isFiveRowGlide {
            // 5×6 英文滑行布局严格保持键盘总高度不变，在 keyAreaTotalHeight 内均分 5 行
            rowGap = min(metrics.rowGap, metrics.isLandscape ? 4.0 : 5.0)
            rowHeight = max(1, (metrics.keyAreaTotalHeight - 4 * rowGap) / 5.0)
        } else {
            rowHeight = metrics.rowHeight
            rowGap = metrics.rowGap
        }
        let keyGap = isNumbers ? metrics.numberKeyGap : metrics.keyGap
        let sideInset = isNumbers ? metrics.numberSideInset : metrics.sideInset
        let totalSlots = width - 2 * sideInset + keyGap
        var out: [Key] = []

        func y(_ row: Int) -> CGFloat {
            top + CGFloat(row) * (rowHeight + rowGap)
        }

        /// 按安卓 percentWidth 排一行键；若行权重总和 < 1.0（如第 2 行 0.90），水平居中。
        func placeRow(_ specs: [Spec], row: Int, startWeight: CGFloat? = nil) {
            let sumWeight = specs.reduce(CGFloat(0)) { $0 + $1.weight }
            let leadingWeight = startWeight ?? ((1 - sumWeight) / 2)
            var x = sideInset + leadingWeight * totalSlots
            let rowY = y(row)
            for spec in specs {
                let slotW = spec.weight * totalSlots
                let keyW = max(1, slotW - keyGap)
                out.append(
                    Key(
                        kind: spec.kind,
                        frame: CGRect(x: x, y: rowY, width: keyW, height: rowHeight),
                        cornerHint: spec.cornerHint,
                        variant: spec.variant,
                        isPill: spec.isPill,
                        textSize: spec.textSize
                    )
                )
                x += slotW
            }
        }

        switch layer {
        case .letters where letterLayout.isFiveRowGlideLayout:
            // 对齐安卓 EnglishLayout.kt：5×6 滑行布局，两侧功能键/空格 0.14，中间 6 列字母/标点各 0.12
            let side = CGFloat(EnglishLayout.sideWeight)
            let letter = CGFloat(EnglishLayout.letterWeight)
            let rows = letterLayout.letterRowsWithSwipeSymbols()
            func letterSpecs(for rowIndex: Int) -> [Spec] {
                rows[rowIndex].map { pair in
                    let isDigitHint = pair.swipe.count == 1 && pair.swipe.first?.isNumber == true
                    return Spec(
                        kind: .letter(pair.letter, swipe: pair.swipe),
                        weight: letter,
                        cornerHint: isDigitHint ? pair.swipe : nil,
                        variant: .normal,
                        textSize: 22
                    )
                }
            }

            // 第 1 行：Shift + ! + 4 字母 + ? + Backspace
            var r0: [Spec] = [
                Spec(kind: .shift, weight: side, variant: .alternative),
                Spec(kind: .commit("!"), weight: letter, variant: .alternative, textSize: 22),
            ]
            r0.append(contentsOf: letterSpecs(for: 0))
            r0.append(Spec(kind: .commit("?"), weight: letter, variant: .alternative, textSize: 22))
            r0.append(Spec(kind: .backspace, weight: side, variant: .alternative))
            placeRow(r0, row: 0, startWeight: 0)

            // 第 2 行：语言/地球（隐藏时留出 0.14 空位保证列对齐）+ 6 字母 + 表情键
            var r1: [Spec] = []
            let r1StartWeight: CGFloat
            if showGlobe {
                r1.append(Spec(kind: .globe, weight: side, variant: .altForeground))
                r1StartWeight = 0
            } else if showLangSwitchKey {
                r1.append(Spec(kind: .langSwitch, weight: side, variant: .altForeground))
                r1StartWeight = 0
            } else {
                r1StartWeight = side
            }
            r1.append(contentsOf: letterSpecs(for: 1))
            r1.append(Spec(kind: .emoji, weight: side, variant: .alternative))
            placeRow(r1, row: 1, startWeight: r1StartWeight)

            // 第 3 行：Space + 6 字母 + Space
            var r2: [Spec] = [Spec(kind: .space, weight: side, variant: .normal, textSize: 12)]
            r2.append(contentsOf: letterSpecs(for: 2))
            r2.append(Spec(kind: .space, weight: side, variant: .normal, textSize: 12))
            placeRow(r2, row: 2, startWeight: 0)

            // 第 4 行：Space + 6 字母 + Space
            var r3: [Spec] = [Spec(kind: .space, weight: side, variant: .normal, textSize: 12)]
            r3.append(contentsOf: letterSpecs(for: 3))
            r3.append(Spec(kind: .space, weight: side, variant: .normal, textSize: 12))
            placeRow(r3, row: 3, startWeight: 0)

            // 第 5 行：?123 + , + 4 字母 + . + Return
            var r4: [Spec] = [
                Spec(kind: .layer(.symbols1, label: "?123"), weight: side, variant: .alternative, isPill: true, textSize: 17),
                Spec(kind: .punct(",", isComma: true), weight: letter, variant: .alternative, textSize: 22),
            ]
            r4.append(contentsOf: letterSpecs(for: 4))
            r4.append(Spec(kind: .punct(".", isComma: false), weight: letter, variant: .alternative, textSize: 22))
            r4.append(Spec(kind: .ret, weight: side, variant: .accent, isPill: true))
            placeRow(r4, row: 4, startWeight: 0)

        case .letters:
            // 第 1 行：Q(1)~P(0)，每键 0.10，右上角显示数字提示
            let row0: [(String, String)] = [
                ("q", "1"), ("w", "2"), ("e", "3"), ("r", "4"), ("t", "5"),
                ("y", "6"), ("u", "7"), ("i", "8"), ("o", "9"), ("p", "0"),
            ]
            placeRow(row0.map { Spec(kind: .letter($0.0, swipe: $0.1), weight: 0.10, cornerHint: $0.1, variant: .normal, textSize: 25) }, row: 0)

            // 第 2 行：A(@)~L())，9 键各 0.10，合计 0.90 水平居中；
            // 微软 / 搜狗 / 紫光双拼中文模式下 L 键下滑输出 `;`（ing 韵母）并显示 `;` 右上角提示
            let lSwipe = useSemicolonOnL ? ";" : ")"
            let row1: [(String, String, String?)] = [
                ("a", "@", nil), ("s", "*", nil), ("d", "+", nil), ("f", "-", nil), ("g", "=", nil),
                ("h", "/", nil), ("j", "#", nil), ("k", "(", nil), ("l", lSwipe, useSemicolonOnL ? ";" : nil),
            ]
            placeRow(row1.map { Spec(kind: .letter($0.0, swipe: $0.1), weight: 0.10, cornerHint: $0.2, variant: .normal, textSize: 25) }, row: 1)

            // 第 3 行：Shift(0.15) + Z(')~M(\)(各 0.10) + Backspace(0.15)
            let row2Letters: [(String, String)] = [
                ("z", "'"), ("x", ":"), ("c", "\""), ("v", "?"), ("b", "!"), ("n", "~"), ("m", "\\"),
            ]
            var row2: [Spec] = [Spec(kind: .shift, weight: 0.15, variant: .alternative)]
            row2.append(contentsOf: row2Letters.map { Spec(kind: .letter($0.0, swipe: $0.1), weight: 0.10, variant: .normal, textSize: 25) })
            row2.append(Spec(kind: .backspace, weight: 0.15, variant: .alternative))
            placeRow(row2, row: 2)

            // 第 4 行：?123(0.15, pill) ,(0.10, alt) 语言/地球(0.10, altFg) Space(0.40) .(0.10, alt) Return(0.15, pill+accent)
            // 当全面屏关闭 showLangSwitchKey 时隐藏中/英键，空格自动扩宽至 0.50（对齐安卓 TextKeyboard.updateLangSwitchKey）
            var bottomRow: [Spec] = [
                Spec(kind: .layer(.symbols1, label: "?123"), weight: 0.15, variant: .alternative, isPill: true, textSize: 19.5),
                Spec(kind: .punct(",", isComma: true), weight: 0.10, variant: .alternative, textSize: 26),
            ]
            if showGlobe {
                bottomRow.append(Spec(kind: .globe, weight: 0.10, variant: .altForeground))
                bottomRow.append(Spec(kind: .space, weight: 0.40, variant: .normal, textSize: 13))
            } else if showLangSwitchKey {
                bottomRow.append(Spec(kind: .langSwitch, weight: 0.10, variant: .altForeground))
                bottomRow.append(Spec(kind: .space, weight: 0.40, variant: .normal, textSize: 13))
            } else {
                bottomRow.append(Spec(kind: .space, weight: 0.50, variant: .normal, textSize: 13))
            }
            bottomRow.append(Spec(kind: .punct(".", isComma: false), weight: 0.10, variant: .alternative, textSize: 26))
            bottomRow.append(Spec(kind: .ret, weight: 0.15, variant: .accent, isPill: true))
            placeRow(bottomRow, row: 3)

        case .symbols1:
            // GboardSymbolKeyboard.Page1
            let r0 = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"]
            let r1 = ["@", "#", "$", "_", "&", "-", "+", "(", ")", "/"]
            let r2 = ["、", "“", "”", ":", ";", "!", "?"]
            placeRow(r0.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) }, row: 0)
            placeRow(r1.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) }, row: 1)
            var row2: [Spec] = [Spec(kind: .layer(.symbols2, label: "=\\<"), weight: 0.15, variant: .alternative, textSize: 19.5)]
            row2.append(contentsOf: r2.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) })
            row2.append(Spec(kind: .backspace, weight: 0.15, variant: .alternative))
            placeRow(row2, row: 2)
            placeRow([
                Spec(kind: .layer(.letters, label: "返回"), weight: 0.15, variant: .alternative, isPill: true, textSize: 19.5),
                Spec(kind: .commit(","), weight: 0.10, variant: .alternative, textSize: 26),
                Spec(kind: .layer(.numbers, label: "1234", isDigitGrid: true), weight: 0.10, variant: .normal),
                Spec(kind: .space, weight: 0.40, variant: .normal, textSize: 13),
                Spec(kind: .commit("."), weight: 0.10, variant: .alternative, textSize: 26),
                Spec(kind: .ret, weight: 0.15, variant: .accent, isPill: true),
            ], row: 3)

        case .symbols2:
            // GboardSymbolKeyboard.Page2
            let r0 = ["~", "`", "|", "•", "√", "π", "÷", "×", "*", "§"]
            let r1 = ["£", "¢", "€", "¥", "^", "°", "=", "「", "」", "\\"]
            let r2 = ["%", "‘", "’", "™", "✓", "[", "]"]
            placeRow(r0.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) }, row: 0)
            placeRow(r1.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) }, row: 1)
            var row2: [Spec] = [Spec(kind: .layer(.symbols1, label: "?123"), weight: 0.15, variant: .alternative, isPill: true, textSize: 19.5)]
            row2.append(contentsOf: r2.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) })
            row2.append(Spec(kind: .backspace, weight: 0.15, variant: .alternative))
            placeRow(row2, row: 2)
            placeRow([
                Spec(kind: .layer(.letters, label: "返回"), weight: 0.15, variant: .alternative, isPill: true, textSize: 19.5),
                Spec(kind: .commit("<"), weight: 0.10, variant: .alternative, textSize: 26),
                Spec(kind: .layer(.numbers, label: "1234", isDigitGrid: true), weight: 0.10, variant: .normal),
                Spec(kind: .space, weight: 0.40, variant: .normal, textSize: 13),
                Spec(kind: .commit(">"), weight: 0.10, variant: .alternative, textSize: 26),
                Spec(kind: .ret, weight: 0.15, variant: .accent, isPill: true),
            ], row: 3)

        case .numbers:
            // NumberKeyboard：左侧 0.15 为跨 3 行的可滚动符号条（由 NumberStripView 承载）
            let digitW: CGFloat = 0.70 / 3.0
            placeRow([
                Spec(kind: .commit("1"), weight: digitW, variant: .normal, textSize: 30),
                Spec(kind: .commit("2"), weight: digitW, variant: .normal, textSize: 30),
                Spec(kind: .commit("3"), weight: digitW, variant: .normal, textSize: 30),
                Spec(kind: .commit("%"), weight: 0.15, variant: .alternative, textSize: 26),
            ], row: 0, startWeight: 0.15)

            placeRow([
                Spec(kind: .commit("4"), weight: digitW, variant: .normal, textSize: 30),
                Spec(kind: .commit("5"), weight: digitW, variant: .normal, textSize: 30),
                Spec(kind: .commit("6"), weight: digitW, variant: .normal, textSize: 30),
                Spec(kind: .miniSpace, weight: 0.15, variant: .alternative),
            ], row: 1, startWeight: 0.15)

            placeRow([
                Spec(kind: .commit("7"), weight: digitW, variant: .normal, textSize: 30),
                Spec(kind: .commit("8"), weight: digitW, variant: .normal, textSize: 30),
                Spec(kind: .commit("9"), weight: digitW, variant: .normal, textSize: 30),
                Spec(kind: .backspace, weight: 0.15, variant: .alternative),
            ], row: 2, startWeight: 0.15)

            // 第 4 行：返回(0.15, pill) ,(0.10, alt) !?#(0.13333, altFg) 0(0.23334) =(0.13333, altFg) .(0.10, alt) Return(0.15, pill+accent)
            placeRow([
                Spec(kind: .layer(.letters, label: "返回"), weight: 0.15, variant: .alternative, isPill: true, textSize: 19.5),
                Spec(kind: .commit(","), weight: 0.10, variant: .alternative, textSize: 26),
                Spec(kind: .layer(.symbols1, label: "!?#"), weight: 0.13333, variant: .altForeground, textSize: 19.5),
                Spec(kind: .commit("0"), weight: 0.23334, variant: .normal, textSize: 30),
                Spec(kind: .commit("="), weight: 0.13333, variant: .altForeground, textSize: 26),
                Spec(kind: .commit("."), weight: 0.10, variant: .alternative, textSize: 26),
                Spec(kind: .ret, weight: 0.15, variant: .accent, isPill: true),
            ], row: 3, startWeight: 0)
        }

        return out
    }

    /// 数字层左侧跨 3 行符号滚动条的 frame（严格对齐数字层第 1~3 行外缘与紧凑间距）
    static func numberStripFrame(
        width: CGFloat,
        top: CGFloat,
        metrics: KeyboardMetrics = KeyboardLayoutMetrics.metrics(isLandscape: false, heightScalePercent: 100)
    ) -> CGRect {
        guard width > 0 else { return .zero }
        let totalSlots = width - 2 * metrics.numberSideInset + metrics.numberKeyGap
        let stripW = max(1, 0.15 * totalSlots - metrics.numberKeyGap)
        let stripH = 3 * metrics.numberRowHeight + 2 * metrics.numberRowGap
        return CGRect(x: metrics.numberSideInset, y: top, width: stripW, height: stripH)
    }
}
