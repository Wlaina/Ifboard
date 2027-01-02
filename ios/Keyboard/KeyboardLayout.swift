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
enum InputModeChoice: Equatable {
    case schema(RimeSchema)
    case english

    var title: String {
        switch self {
        case .schema(let schema): return schema == .rimeIce ? "全拼" : schema.shortName
        case .english: return "英文"
        }
    }

    /// 菜单里的选项：用户勾选的方案（当前正在用的方案总会出现）+ 英文
    static func pickerChoices(enabled: [RimeSchema], active: RimeSchema) -> [InputModeChoice] {
        var list = RimeSchema.allCases.filter { enabled.contains($0) || $0 == active }
        if list.isEmpty { list = [active] }
        return list.map { .schema($0) } + [.english]
    }
}

enum KeyKind: Equatable {
    /// 字母层字母键：点按输入字母（经 Rime/英文），下滑输入 swipe 符号或自定义下滑动作，长按弹候选
    case letter(String, swipe: String)
    /// 键帽和编码不是同一个字的键（九键 / 14 键 / 注音 / 仓颉 / 笔画）：点按把 key 交给 Rime，key 为空时直接上屏键帽；
    /// 下滑直接上屏 swipe（为空则不响应）
    case code(String, key: String, swipe: String)
    /// 九键右列「重输」：清掉没上屏的编码
    case reset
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
    /// 主空格键（短按选首选或输空格，左右滑移光标，长按弹方案选择器）
    case space
    /// 数字层右侧小空格键
    case miniSpace
    case ret
    /// 收起键盘（iPad 系统排法的右下角）
    case dismiss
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
    /// 副标放在字母正上方（iPad 系统排法），不放右上角
    var hintAbove = false
    /// 键面下方的小字：五笔键名、笔画名
    var note: String? = nil
    var variant: KeyVariant = .normal
    /// 对齐安卓 KeyView.isPill：Return 与 ?123 / ABC / 返回 为药丸形状
    var isPill: Bool = false
    /// 对应安卓 KeyDef.Appearance.Text.textSize（可选，未指定则由 KeyboardView 按 kind 取默认字号）
    var textSize: CGFloat? = nil
    /// 不为 nil 时只圆这几个角，也不画底影：滑行布局的字母格紧挨着，只有最外面四个角是圆的
    var roundedCorners: UIRectCorner? = nil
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
    /// 西班牙语布局下句号键长按 8×2 符号面板（补齐西班牙语倒置问号 `¿` 与倒置感叹号 `¡`）
    static let spanishPeriodGridKeys: [String] = [
        "¿", "¡", ":)", ":(", "&", "$", "€", "^",
        "%", "_", ";", ":", ",", "!", "……", "?",
    ]

    /// 数字层左侧可滚动符号条（对齐安卓 NumberKeyboard.stripSymbols）
    /// 显示为 "−" 时实际提交 ASCII "-"
    static let numberStripItems: [(display: String, commit: String)] = [
        ("+", "+"), ("−", "-"), ("*", "*"), ("/", "/"),
        ("%", "%"), ("=", "="), ("(", "("), (")", ")"),
        (",", ","), (":", ":"), ("#", "#"), ("^", "^"), ("~", "~"),
        ("!", "!"), ("×", "×"), ("÷", "÷"),
    ]

    /// 大千注音键位：键帽与引擎收到的键一一对应
    static let zhuyinRows: [(caps: String, keys: String)] = [
        ("ㄅㄉˇˋㄓˊ˙ㄚㄞㄢ", "1234567890"),
        ("ㄆㄊㄍㄐㄔㄗㄧㄛㄟㄣ", "qwertyuiop"),
        ("ㄇㄋㄎㄑㄕㄘㄨㄜㄠㄤ", "asdfghjkl;"),
        ("ㄈㄌㄏㄒㄖㄙㄩㄝㄡㄥ", "zxcvbnm,./"),
    ]
    /// 注音键滑出来的内容，没列的就是键本身
    static let zhuyinSwipes = [";": "：", ",": "……", ".": "！", "/": "？"]

    static let cangjieRoots: [String: String] = Dictionary(uniqueKeysWithValues: zip(
        "abcdefghijklmnopqrstuvwxyz".map(String.init),
        "日月金木水火土竹戈十大中一弓人心手口尸廿山女田難卜重".map(String.init)
    ))

    /// 86 版五笔键名字；z 是拼音反查，没有键名
    static let wubiNames: [String: String] = Dictionary(uniqueKeysWithValues: zip(
        "qwertyuiopasdfghjklxcvbnm".map(String.init),
        "金人月白禾言立水火之工木大土王目日口田纟又女子已山".map(String.init)
    ))

    /// 键帽不是字母的键长按出来的内容（都直接上屏）
    static func codeLongPressItems(cap: String, key: String, swipe: String) -> [String] {
        if key.isEmpty { return ["。", "，", "、", "；", "？", "！", "「", "」"] }
        guard !swipe.isEmpty else { return [] }
        guard swipe.count == 1, let ch = swipe.first, ch.isASCII, ch.isLetter else { return [swipe] }
        // 仓颉第一行还带数字；注音自己有一整行数字键
        let digit = cangjieRoots[key] == cap ? topRowDigits[key].map { [$0] } ?? [] : []
        return digit + [swipe, swipe.uppercased()]
    }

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
        var note: String? = nil
        var variant: KeyVariant = .normal
        var isPill: Bool = false
        var textSize: CGFloat? = nil
        var roundedCorners: UIRectCorner? = nil
    }

    private static func uiRectCorner(from mask: SplitKeyCornerMask) -> UIRectCorner {
        var out: UIRectCorner = []
        if mask.contains(.topLeft) { out.insert(.topLeft) }
        if mask.contains(.topRight) { out.insert(.topRight) }
        if mask.contains(.bottomLeft) { out.insert(.bottomLeft) }
        if mask.contains(.bottomRight) { out.insert(.bottomRight) }
        return out
    }

    private static func splitModeSpecs(
        weight: CGFloat,
        swap: Bool,
        shape: SplitKeyShape,
        symbolTextSize: CGFloat = 18.5,
        numberTextSize: CGFloat = 16.5
    ) -> [Spec] {
        let order = SplitSymbolNumberLayout.order(swapped: swap)
        func makeSpec(_ target: SplitKeyTarget, isLeft: Bool) -> Spec {
            let cornerSpec = shape.cornerSpec(isLeftKey: isLeft)
            let kind: KeyKind = (target == .symbols)
                ? .layer(.symbols1, label: target.label)
                : .layer(.numbers, label: target.label)
            return Spec(
                kind: kind,
                weight: weight,
                variant: .alternative,
                isPill: cornerSpec.isPill,
                textSize: target == .symbols ? symbolTextSize : numberTextSize,
                roundedCorners: cornerSpec.mask.map(uiRectCorner(from:))
            )
        }
        return [makeSpec(order.left, isLeft: true), makeSpec(order.right, isLeft: false)]
    }

    /// iPad 浮动小键盘宽度通常在 320~380pt；宽度低于此阈值时按 iPhone 连续布局显示，不启用分体
    static let minimumWidthForSplit: CGFloat = 480

    /// 计算分体模式下中间空白区的矩形（不分体或宽度不足返回 `.zero`），供命中检测拦截防止误触
    static func splitGapRect(
        width: CGFloat,
        top: CGFloat,
        splitGapRatio: CGFloat,
        metrics: KeyboardMetrics
    ) -> CGRect {
        guard splitGapRatio > 0.01, width >= minimumWidthForSplit else { return .zero }
        let clampedRatio = min(0.40, max(0.14, splitGapRatio))
        let usable = width - 2 * metrics.sideInset
        let gapW = round(usable * clampedRatio)
        let halfW = floor((usable - gapW) / 2.0)
        let gapX = metrics.sideInset + halfW
        let totalH = metrics.keyAreaTotalHeight
        return CGRect(x: gapX, y: top, width: gapW, height: totalH)
    }

    /// 计算给定宽度和顶部起点下的全部按键 frame
    static func keys(
        for layer: Layer,
        board: LetterBoard = .full,
        width: CGFloat,
        top: CGFloat,
        showGlobe: Bool,
        showLangSwitchKey: Bool = true,
        letterLayout: EnglishLayout = .qwerty,
        customLetterRows: [[(letter: String, swipe: String)]]? = nil,
        useSemicolonOnL: Bool = false,
        splitGapRatio: CGFloat = 0,
        splitTwins: Bool = false,
        padNative: Bool = false,
        widePunct: Bool = false,
        t9ReturnPosition: T9ReturnPosition = .bottomRight,
        splitSymbolNumber: Bool = false,
        swapSymbolNumber: Bool = false,
        splitKeyShape: SplitKeyShape = .follow,
        compactEnglish: Bool = false,
        useChinesePunct: Bool = false,
        metrics: KeyboardMetrics = KeyboardLayoutMetrics.metrics(isLandscape: false, heightScalePercent: 100)
    ) -> [Key] {
        guard width > 0 else { return [] }
        let isBoardLayer = (layer == .letters && board != .full)
        let isSplit = (splitGapRatio > 0.01) && (width >= minimumWidthForSplit)
        if isSplit && !(isBoardLayer && !board.hasAllLetters) {
            let keys = splitKeys(
                for: layer,
                width: width,
                top: top,
                showGlobe: showGlobe,
                showLangSwitchKey: showLangSwitchKey,
                customLetterRows: customLetterRows,
                useSemicolonOnL: useSemicolonOnL,
                splitGapRatio: splitGapRatio,
                twins: splitTwins,
                splitSymbolNumber: splitSymbolNumber,
                swapSymbolNumber: swapSymbolNumber,
                splitKeyShape: splitKeyShape,
                useChinesePunct: useChinesePunct,
                metrics: metrics
            )
            return isBoardLayer ? keys.map(withWubiName) : keys
        }
        if padNative, metrics.isPad, !isSplit, !(isBoardLayer && !board.hasAllLetters),
           layer != .numbers, !(layer == .letters && (letterLayout.isFiveRowGlideLayout || (customLetterRows?.count ?? 3) != 3)) {
            let keys = padKeys(
                for: layer,
                width: width,
                top: top,
                showGlobe: showGlobe,
                showLangSwitchKey: showLangSwitchKey,
                customLetterRows: customLetterRows,
                useSemicolonOnL: useSemicolonOnL,
                useChinesePunct: useChinesePunct,
                metrics: metrics
            )
            return isBoardLayer ? keys.map(withWubiName) : keys
        }
        // 九键和数字层用同一套格子（左侧都有跨 3 行的竖条）
        let isNumbers = (layer == .numbers || (isBoardLayer && board == .t9))
        let isZhuyin = isBoardLayer && board == .zhuyin
        let isFiveRowGlide = (layer == .letters && customLetterRows == nil && letterLayout.isFiveRowGlideLayout)
        let isFourRowLetters = (layer == .letters && customLetterRows?.count == 4)
        let rowHeight: CGFloat
        let rowGap: CGFloat
        if isNumbers {
            rowHeight = metrics.numberRowHeight
            rowGap = metrics.numberRowGap
        } else if isFourRowLetters || isZhuyin {
            // 4 字母行外语布局（如匈牙利语）严格保持键盘总高度不变，在 keyAreaTotalHeight 内均分 5 行
            rowGap = min(metrics.rowGap, metrics.isLandscape ? 4.0 : 5.0)
            rowHeight = max(1, (metrics.keyAreaTotalHeight - 4 * rowGap) / 5.0)
        } else {
            rowHeight = metrics.rowHeight
            rowGap = metrics.rowGap
        }
        let useCompactEnglish = (layer == .letters && !isBoardLayer && !isFiveRowGlide && !isFourRowLetters && compactEnglish)
        let baseKeyGap = isNumbers ? metrics.numberKeyGap : metrics.keyGap
        let baseSideInset = isNumbers ? metrics.numberSideInset : metrics.sideInset
        let keyGap = useCompactEnglish ? max(2.0, baseKeyGap * 0.55) : baseKeyGap
        let sideInset = useCompactEnglish ? max(2.0, baseSideInset * 0.5) : baseSideInset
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
                        note: spec.note,
                        variant: spec.variant,
                        isPill: spec.isPill,
                        textSize: spec.textSize,
                        roundedCorners: spec.roundedCorners
                    )
                )
                x += slotW
            }
        }

        /// 语言 / 地球键：两个都有时各占一格
        func modeKeys(weight: CGFloat) -> [Spec] {
            var list: [Spec] = []
            if showGlobe { list.append(Spec(kind: .globe, weight: weight, variant: .altForeground)) }
            if showLangSwitchKey { list.append(Spec(kind: .langSwitch, weight: weight, variant: .altForeground)) }
            return list
        }

        /// 底行：leading + 语言键 + 空格（占满剩下的宽度）+ trailing
        func placeBottomRow(leading: [Spec], modeWeight: CGFloat = 0.10, trailing: [Spec], row: Int) {
            let modes = modeKeys(weight: modeWeight)
            let used = (leading + modes + trailing).reduce(CGFloat(0)) { $0 + $1.weight }
            placeRow(leading + modes + [Spec(kind: .space, weight: 1 - used, textSize: 13)] + trailing, row: row, startWeight: 0)
        }

        func symbolsKey(_ weight: CGFloat) -> Spec {
            Spec(kind: .layer(.symbols1, label: "?123"), weight: weight, variant: .alternative, isPill: true, textSize: 19.5)
        }
        func leadingSwitchKeys(_ singleWeight: CGFloat, splitWeight: CGFloat = 0.10) -> [Spec] {
            if splitSymbolNumber {
                return Self.splitModeSpecs(weight: splitWeight, swap: swapSymbolNumber, shape: splitKeyShape)
            }
            return [symbolsKey(singleWeight)]
        }
        func returnKey(_ weight: CGFloat) -> Spec {
            Spec(kind: .ret, weight: weight, variant: .accent, isPill: true)
        }
        func standardBottomRow(_ row: Int) {
            if splitSymbolNumber {
                let bothModes = showGlobe && showLangSwitchKey
                let pW: CGFloat = bothModes ? 0.08 : 0.09
                let mW: CGFloat = bothModes ? 0.08 : 0.09
                placeBottomRow(
                    leading: leadingSwitchKeys(0.15, splitWeight: 0.10) + [Spec(kind: .punct(",", isComma: true), weight: pW, variant: .alternative, textSize: 26)],
                    modeWeight: mW,
                    trailing: [Spec(kind: .punct(".", isComma: false), weight: pW, variant: .alternative, textSize: 26), returnKey(0.15)],
                    row: row
                )
            } else {
                placeBottomRow(
                    leading: [symbolsKey(0.15), Spec(kind: .punct(",", isComma: true), weight: 0.10, variant: .alternative, textSize: 26)],
                    trailing: [Spec(kind: .punct(".", isComma: false), weight: 0.10, variant: .alternative, textSize: 26), returnKey(0.15)],
                    row: row
                )
            }
        }

        if isBoardLayer && !board.hasAllLetters {
            switch board {
            case .t9:
                let w: CGFloat = 0.70 / 3.0
                func digit(_ d: String, _ letters: String) -> Spec {
                    Spec(kind: .code(letters, key: d, swipe: ""), weight: w, cornerHint: d, textSize: 20)
                }
                let split = Spec(kind: .code("分词", key: "'", swipe: ""), weight: w, cornerHint: "1", textSize: 18)
                let periodSpec = Spec(kind: .punct(".", isComma: false), weight: 0.15, variant: .alternative, textSize: 26)
                let row2Trailing = (t9ReturnPosition == .row3) ? returnKey(0.15) : periodSpec
                let row3Trailing = (t9ReturnPosition == .row3) ? periodSpec : returnKey(0.15)
                placeRow([split, digit("2", "ABC"), digit("3", "DEF"),
                          Spec(kind: .backspace, weight: 0.15, variant: .alternative)], row: 0, startWeight: 0.15)
                placeRow([digit("4", "GHI"), digit("5", "JKL"), digit("6", "MNO"),
                          Spec(kind: .reset, weight: 0.15, variant: .alternative, textSize: 17)], row: 1, startWeight: 0.15)
                placeRow([digit("7", "PQRS"), digit("8", "TUV"), digit("9", "WXYZ"),
                          row2Trailing], row: 2, startWeight: 0.15)
                let t9Leading = leadingSwitchKeys(0.15, splitWeight: 0.10)
                let t9ModeW: CGFloat = splitSymbolNumber ? 0.10 : (0.70 / 6)
                let t9CommaW: CGFloat = splitSymbolNumber ? 0.10 : (0.70 / 6)
                placeBottomRow(
                    leading: t9Leading,
                    modeWeight: t9ModeW,
                    trailing: [Spec(kind: .punct(",", isComma: true), weight: t9CommaW, variant: .altForeground, textSize: 26),
                               row3Trailing],
                    row: 3
                )

            case .pinyin14, .pinyin18:
                // 发给引擎的是每个键的第一个字母（方案里把同键的字母都映射到它）
                let is14 = board == .pinyin14
                let rows = is14
                    ? [["QW", "ER", "TY", "UI", "OP"], ["AS", "DF", "GH", "JK", "L"], ["ZX", "CV", "BN", "M"]]
                    : [["Q", "WE", "RT", "Y", "U", "IO", "P"], ["A", "SD", "FG", "H", "JK", "L"], ["Z", "XC", "V", "BN", "M"]]
                func merged(_ label: String, _ weight: CGFloat) -> Spec {
                    let first = String(label.prefix(1)).lowercased()
                    return Spec(kind: .code(label, key: first, swipe: ""), weight: weight, textSize: label.count > 1 ? 19 : 22)
                }
                placeRow(rows[0].map { merged($0, 1 / CGFloat(rows[0].count)) }, row: 0)
                placeRow(rows[1].map { merged($0, 1 / CGFloat(rows[1].count)) }, row: 1)
                let side: CGFloat = is14 ? 0.14 : 0.13
                let mid = (1 - 2 * side) / CGFloat(rows[2].count)
                placeRow([Spec(kind: .shift, weight: side, variant: .alternative)]
                    + rows[2].map { merged($0, mid) }
                    + [Spec(kind: .backspace, weight: side, variant: .alternative)], row: 2)
                standardBottomRow(3)

            case .zhuyin:
                func sign(_ cap: String, _ key: String, _ swipe: String) -> Spec {
                    // 声调符号本身很小，放大才看得清
                    Spec(kind: .code(cap, key: key, swipe: swipe), weight: 0.10, textSize: "ˇˋˊ˙".contains(cap) ? 30 : 21)
                }
                for (row, item) in KeyboardPresets.zhuyinRows.enumerated() {
                    let caps = Array(item.caps), keys = Array(item.keys)
                    placeRow(caps.indices.map { i in
                        let key = String(keys[i])
                        return sign(String(caps[i]), key, KeyboardPresets.zhuyinSwipes[key] ?? key)
                    }, row: row)
                }
                placeBottomRow(
                    leading: [symbolsKey(0.15),
                              Spec(kind: .code("，", key: "", swipe: "。"), weight: 0.10, cornerHint: "。", variant: .alternative, textSize: 20)],
                    trailing: [sign("ㄦ", "-", "-"),
                               Spec(kind: .backspace, weight: 0.12, variant: .alternative),
                               returnKey(0.15)],
                    row: 4
                )

            case .cangjie:
                func roots(_ letters: String, weight: CGFloat = 0.10) -> [Spec] {
                    letters.map { ch in
                        let key = String(ch)
                        return Spec(kind: .code(KeyboardPresets.cangjieRoots[key] ?? key, key: key, swipe: key),
                                    weight: weight, cornerHint: key, textSize: 20)
                    }
                }
                placeRow(roots("qwertyuiop"), row: 0)
                placeRow(roots("asdfghjkl"), row: 1)
                placeRow([Spec(kind: .shift, weight: 0.15, variant: .alternative)]
                    + roots("zxcvbnm")
                    + [Spec(kind: .backspace, weight: 0.15, variant: .alternative)], row: 2)
                standardBottomRow(3)

            default:
                // 笔画
                let side: CGFloat = 0.16
                let mid = (1 - side * 2) / 3
                func stroke(_ cap: String, _ name: String, _ key: String) -> Spec {
                    Spec(kind: .code(cap, key: key, swipe: ""), weight: mid, note: name, textSize: 24)
                }
                func mark(_ text: String, _ weight: CGFloat) -> Spec {
                    Spec(kind: .commit(text), weight: weight, variant: weight == mid ? .normal : .alternative, textSize: 20)
                }
                placeRow([mark("，", side), stroke("一", "横", "h"), stroke("丨", "竖", "s"), stroke("丿", "撇", "p"),
                          Spec(kind: .backspace, weight: side, variant: .alternative)], row: 0)
                placeRow([mark("。", side), stroke("丶", "点、捺", "n"), stroke("乛", "折", "z"), mark("、", mid), mark("；", side)], row: 1)
                placeRow([mark("？", side), mark("“", mid), mark("”", mid), mark("……", mid), mark("！", side)], row: 2)
                placeBottomRow(
                    leading: [symbolsKey(side)],
                    trailing: [Spec(kind: .punct(",", isComma: true), weight: 0.10, variant: .altForeground, textSize: 26),
                               returnKey(side)],
                    row: 3
                )
            }
            return out
        }

        switch layer {
        case .letters where isFiveRowGlide:
            // 对齐安卓 EnglishLayout.kt（与 Gboard 同样的排法）：字母格紧挨着连成一片，退格和两边的空格占两行高
            let cellW = width * CGFloat(EnglishLayout.letterWeight)
            let sideW = width * CGFloat(EnglishLayout.sideWeight)
            let cellH = metrics.keyAreaTotalHeight / 5

            func cell(_ kind: KeyKind, row: Int, column: Int, corner: UIRectCorner = []) {
                out.append(
                    Key(
                        kind: kind,
                        frame: CGRect(
                            x: sideW + CGFloat(column) * cellW,
                            y: top + CGFloat(row) * cellH,
                            width: cellW,
                            height: cellH
                        ).insetBy(dx: 1, dy: 1),
                        variant: .normal,
                        textSize: 26,
                        roundedCorners: corner
                    )
                )
            }

            func sideKey(_ kind: KeyKind, row: Int, span: Int = 1, left: Bool, variant: KeyVariant = .alternative,
                         isPill: Bool = false, textSize: CGFloat? = nil, bottomInset: CGFloat = 5) {
                out.append(
                    Key(
                        kind: kind,
                        frame: CGRect(
                            x: left ? 10 : width - sideW + 8,
                            y: top + CGFloat(row) * cellH + 1,
                            width: max(1, sideW - 18),
                            height: max(1, CGFloat(span) * cellH - 1 - bottomInset)
                        ),
                        variant: variant,
                        isPill: isPill,
                        textSize: textSize
                    )
                )
            }

            // 左列：Shift、语言/地球（隐藏时留空）、空格、?123；右列：退格、空格、回车
            sideKey(.shift, row: 0, left: true)
            // 有系统地球键位时：地球键（切键盘）和中/英键（切中英文）各占一格，空格让出一格
            if showGlobe && showLangSwitchKey {
                sideKey(.globe, row: 1, left: true)
                sideKey(.langSwitch, row: 2, left: true)
                sideKey(.space, row: 3, left: true)
            } else {
                if showGlobe {
                    sideKey(.globe, row: 1, left: true)
                } else if showLangSwitchKey {
                    sideKey(.langSwitch, row: 1, left: true)
                }
                sideKey(.space, row: 2, span: 2, left: true)
            }
            sideKey(.layer(.symbols1, label: "?123"), row: 4, left: true, isPill: true, textSize: 17)
            sideKey(.backspace, row: 0, span: 2, left: false)
            sideKey(.space, row: 2, span: 2, left: false)
            sideKey(.ret, row: 4, left: false, variant: .accent, isPill: true, bottomInset: 1)

            // 中间 6 列；首行和末行只有 4 个字母，两头是标点
            cell(.commit("!"), row: 0, column: 0, corner: .topLeft)
            cell(.commit("?"), row: 0, column: 5, corner: .topRight)
            cell(.punct(",", isComma: true), row: 4, column: 0, corner: .bottomLeft)
            cell(.punct(".", isComma: false), row: 4, column: 5, corner: .bottomRight)
            for (rowIndex, pairs) in letterLayout.letterRowsWithSwipeSymbols().enumerated() {
                let first = (6 - pairs.count) / 2
                for (i, pair) in pairs.enumerated() {
                    cell(.letter(pair.letter, swipe: pair.swipe), row: rowIndex, column: first + i)
                }
            }

        case .letters:
            let bottomRowIndex: Int
            if let customRows = customLetterRows, (customRows.count == 3 || customRows.count == 4) {
                let isFour = customRows.count == 4
                let rowOffset = isFour ? 1 : 0
                if isFour {
                    let topAccents = customRows[0]
                    let wt = 1.0 / CGFloat(max(1, topAccents.count))
                    placeRow(topAccents.map { pair in
                        Spec(kind: .letter(pair.letter, swipe: pair.swipe), weight: wt, cornerHint: nil, variant: .normal, textSize: 20)
                    }, row: 0)
                }
                let r0 = customRows[rowOffset]
                let r1 = customRows[rowOffset + 1]
                let r2 = customRows[rowOffset + 2]
                let w0 = 1.0 / CGFloat(max(1, r0.count))
                placeRow(r0.map { pair in
                    let hint = (pair.swipe.count == 1 && pair.swipe.first?.isNumber == true) ? pair.swipe : nil
                    return Spec(kind: .letter(pair.letter, swipe: pair.swipe), weight: w0, cornerHint: hint, variant: .normal, textSize: (isFour || r0.count > 10) ? 21 : 25)
                }, row: rowOffset)

                let w1 = useCompactEnglish ? (1.0 / CGFloat(max(1, r1.count))) : min(0.10, 1.0 / CGFloat(max(1, r1.count)))
                placeRow(r1.map { pair in
                    Spec(kind: .letter(pair.letter, swipe: pair.swipe), weight: w1, cornerHint: nil, variant: .normal, textSize: (isFour || r1.count > 10) ? 21 : 25)
                }, row: rowOffset + 1)

                let sideW: CGFloat = (r2.count >= 8 || useCompactEnglish) ? 0.12 : 0.15
                let w2 = (1.0 - 2 * sideW) / CGFloat(max(1, r2.count))
                var row2: [Spec] = [Spec(kind: .shift, weight: sideW, variant: .alternative)]
                row2.append(contentsOf: r2.map { pair in
                    Spec(kind: .letter(pair.letter, swipe: pair.swipe), weight: w2, variant: .normal, textSize: (isFour || r2.count > 8) ? 21 : 25)
                })
                row2.append(Spec(kind: .backspace, weight: sideW, variant: .alternative))
                placeRow(row2, row: rowOffset + 2)
                bottomRowIndex = rowOffset + 3
            } else {
                bottomRowIndex = 3
                // 第 1 行：Q(1)~P(0)，每键 0.10，右上角显示数字提示
                let row0: [(String, String)] = [
                    ("q", "1"), ("w", "2"), ("e", "3"), ("r", "4"), ("t", "5"),
                    ("y", "6"), ("u", "7"), ("i", "8"), ("o", "9"), ("p", "0"),
                ]
                placeRow(row0.map { Spec(kind: .letter($0.0, swipe: $0.1), weight: 0.10, cornerHint: $0.1, variant: .normal, textSize: 25) }, row: 0)

                // 第 2 行：A(@)~L())，普通布局 9 键各 0.10 居中；紧凑英文布局铺满整行加宽按键
                let lSwipe = useSemicolonOnL ? ";" : ")"
                let row1: [(String, String, String?)] = [
                    ("a", "@", nil), ("s", "*", nil), ("d", "+", nil), ("f", "-", nil), ("g", "=", nil),
                    ("h", "/", nil), ("j", "#", nil), ("k", "(", nil), ("l", lSwipe, useSemicolonOnL ? ";" : nil),
                ]
                let row1Weight: CGFloat = useCompactEnglish ? (1.0 / 9.0) : 0.10
                placeRow(row1.map { Spec(kind: .letter($0.0, swipe: $0.1), weight: row1Weight, cornerHint: $0.2, variant: .normal, textSize: 25) }, row: 1)

                // 第 3 行：Shift + Z(')~M(\) + Backspace（紧凑英文收窄两侧功能键让字母更宽）
                let row2Letters: [(String, String)] = [
                    ("z", "'"), ("x", ":"), ("c", "\""), ("v", "?"), ("b", "!"), ("n", "~"), ("m", "\\"),
                ]
                let row2SideW: CGFloat = useCompactEnglish ? 0.12 : 0.15
                let row2LetterW: CGFloat = useCompactEnglish ? ((1.0 - 2 * row2SideW) / 7.0) : 0.10
                var row2: [Spec] = [Spec(kind: .shift, weight: row2SideW, variant: .alternative)]
                row2.append(contentsOf: row2Letters.map { Spec(kind: .letter($0.0, swipe: $0.1), weight: row2LetterW, variant: .normal, textSize: 25) })
                row2.append(Spec(kind: .backspace, weight: row2SideW, variant: .alternative))
                placeRow(row2, row: 2)
            }

            // 底行：未拆分时保持 ?123(0.15)；拆分时为「符」「123」两键（支持互换与 #9 形状）
            standardBottomRow(bottomRowIndex)

        case .symbols1:
            // GboardSymbolKeyboard.Page1（开启符号键盘中文标点且处于中文标点态时自动映射为中文全角标点）
            let r0 = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"]
            let r1 = SymbolChinesePunctuationPolicy.mappedRow(["@", "#", "$", "_", "&", "-", "+", "(", ")", "/"], useChinese: useChinesePunct)
            let r2 = SymbolChinesePunctuationPolicy.mappedRow(["、", "“", "”", ":", ";", "!", "?"], useChinese: useChinesePunct)
            let commaSym = SymbolChinesePunctuationPolicy.mappedSymbol(",", useChinese: useChinesePunct)
            let periodSym = SymbolChinesePunctuationPolicy.mappedSymbol(".", useChinese: useChinesePunct)
            placeRow(r0.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) }, row: 0)
            placeRow(r1.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) }, row: 1)
            var row2: [Spec] = [Spec(kind: .layer(.symbols2, label: "=\\<"), weight: 0.15, variant: .alternative, textSize: 19.5)]
            row2.append(contentsOf: r2.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) })
            row2.append(Spec(kind: .backspace, weight: 0.15, variant: .alternative))
            placeRow(row2, row: 2)
            placeRow([
                Spec(kind: .layer(.letters, label: "返回"), weight: 0.15, variant: .alternative, isPill: true, textSize: 19.5),
                Spec(kind: .commit(commaSym), weight: 0.10, variant: .alternative, textSize: 26),
                Spec(kind: .layer(.numbers, label: "1234", isDigitGrid: true), weight: 0.10, variant: .normal),
                Spec(kind: .space, weight: 0.40, variant: .normal, textSize: 13),
                Spec(kind: .commit(periodSym), weight: 0.10, variant: .alternative, textSize: 26),
                Spec(kind: .ret, weight: 0.15, variant: .accent, isPill: true),
            ], row: 3)

        case .symbols2:
            // GboardSymbolKeyboard.Page2
            let r0 = SymbolChinesePunctuationPolicy.mappedRow(["~", "`", "|", "•", "√", "π", "÷", "×", "*", "§"], useChinese: useChinesePunct)
            let r1 = ["£", "¢", "€", "¥", "^", "°", "=", "「", "」", "\\"]
            let r2 = SymbolChinesePunctuationPolicy.mappedRow(["%", "‘", "’", "™", "✓", "[", "]"], useChinese: useChinesePunct)
            let ltSym = SymbolChinesePunctuationPolicy.mappedSymbol("<", useChinese: useChinesePunct)
            let gtSym = SymbolChinesePunctuationPolicy.mappedSymbol(">", useChinese: useChinesePunct)
            placeRow(r0.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) }, row: 0)
            placeRow(r1.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) }, row: 1)
            var row2: [Spec] = [Spec(kind: .layer(.symbols1, label: "?123"), weight: 0.15, variant: .alternative, isPill: true, textSize: 19.5)]
            row2.append(contentsOf: r2.map { Spec(kind: .commit($0), weight: 0.10, variant: .normal, textSize: 26.8) })
            row2.append(Spec(kind: .backspace, weight: 0.15, variant: .alternative))
            placeRow(row2, row: 2)
            placeRow([
                Spec(kind: .layer(.letters, label: "返回"), weight: 0.15, variant: .alternative, isPill: true, textSize: 19.5),
                Spec(kind: .commit(ltSym), weight: 0.10, variant: .alternative, textSize: 26),
                Spec(kind: .layer(.numbers, label: "1234", isDigitGrid: true), weight: 0.10, variant: .normal),
                Spec(kind: .space, weight: 0.40, variant: .normal, textSize: 13),
                Spec(kind: .commit(gtSym), weight: 0.10, variant: .alternative, textSize: 26),
                Spec(kind: .ret, weight: 0.15, variant: .accent, isPill: true),
            ], row: 3)

        case .numbers:
            // NumberKeyboard：左侧 0.15 为跨 3 行的可滚动符号条（由 NumberStripView 承载）
            if widePunct {
                // 右边一列加宽，中间三列平分剩下的；退格放最上面，不挨着句号和回车
                let sideW: CGFloat = 0.18
                let digitW: CGFloat = (1 - 0.15 - sideW) / 3.0
                placeRow([
                    Spec(kind: .commit("1"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .commit("2"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .commit("3"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .backspace, weight: sideW, variant: .alternative),
                ], row: 0, startWeight: 0.15)

                placeRow([
                    Spec(kind: .commit("4"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .commit("5"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .commit("6"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .miniSpace, weight: sideW, variant: .alternative),
                ], row: 1, startWeight: 0.15)

                placeRow([
                    Spec(kind: .commit("7"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .commit("8"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .commit("9"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .layer(.symbols1, label: "!?#"), weight: sideW, variant: .alternative, textSize: 19.5),
                ], row: 2, startWeight: 0.15)

                // 第 4 行：逗号、句号和数字键一样宽，上下对齐
                placeRow([
                    Spec(kind: .layer(.letters, label: "返回"), weight: 0.15, variant: .alternative, isPill: true, textSize: 19.5),
                    Spec(kind: .commit(","), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .commit("0"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .commit("."), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .ret, weight: sideW, variant: .accent, isPill: true),
                ], row: 3, startWeight: 0)
            } else {
                // 1.7.6 #18：默认九宫格数字页退格统一移至右上角（与九键、加宽标点排法一致），% 移至第三行
                let digitW: CGFloat = 0.70 / 3.0
                placeRow([
                    Spec(kind: .commit("1"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .commit("2"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .commit("3"), weight: digitW, variant: .normal, textSize: 30),
                    Spec(kind: .backspace, weight: 0.15, variant: .alternative),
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
                    Spec(kind: .commit("%"), weight: 0.15, variant: .alternative, textSize: 26),
                ], row: 2, startWeight: 0.15)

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
        }

        // 走到这里的非全键盘只有五笔：字母照旧（混打拼音也要用），下面加上键名字
        return isBoardLayer ? out.map(withWubiName) : out
    }

    /// iPad 和系统键盘一样的排法：退格在第一行末尾，回车在第二行末尾，两边都有大写键，底行右边收起键盘。
    /// 字母、符号三层的退格、回车、切层键都在同一个位置，换层时手不用重新找
    private static func padKeys(
        for layer: Layer,
        width: CGFloat,
        top: CGFloat,
        showGlobe: Bool,
        showLangSwitchKey: Bool,
        customLetterRows: [[(letter: String, swipe: String)]]?,
        useSemicolonOnL: Bool,
        useChinesePunct: Bool = false,
        metrics: KeyboardMetrics
    ) -> [Key] {
        typealias Pair = (letter: String, swipe: String)
        let backspace = Spec(kind: .backspace, weight: 1, variant: .alternative)
        let ret = Spec(kind: .ret, weight: 1, variant: .accent)
        func toLayer(_ target: Layer, _ label: String, _ size: CGFloat = 18) -> Spec {
            Spec(kind: .layer(target, label: label), weight: 1, variant: .alternative, textSize: size)
        }

        var rows: [(lead: CGFloat, keys: [Spec])] = []
        let bottomLeft: Spec
        var bottomMiddle: [Spec] = []
        var above = false

        if layer == .letters {
            let base: [[Pair]] = customLetterRows ?? [
                [("q", "1"), ("w", "2"), ("e", "3"), ("r", "4"), ("t", "5"), ("y", "6"), ("u", "7"), ("i", "8"), ("o", "9"), ("p", "0")],
                [("a", "@"), ("s", "*"), ("d", "+"), ("f", "-"), ("g", "="), ("h", "/"), ("j", "#"), ("k", "("), ("l", useSemicolonOnL ? ";" : ")")],
                [("z", "'"), ("x", ":"), ("c", "\""), ("v", "?"), ("b", "!"), ("n", "~"), ("m", "\\")],
            ]
            above = true
            func letters(_ list: [Pair]) -> [Spec] {
                list.map { Spec(kind: .letter($0.letter, swipe: $0.swipe), weight: 1, cornerHint: $0.swipe.isEmpty ? nil : $0.swipe, variant: .normal, textSize: 25) }
            }
            rows = [
                (0, letters(base[0]) + [backspace]),
                (base[1].count < base[0].count ? 0.5 : 0, letters(base[1]) + [ret]),
                (0, [Spec(kind: .shift, weight: 1, variant: .alternative)] + letters(base[2]) + [
                    Spec(kind: .punct(",", isComma: true), weight: 1, variant: .normal, textSize: 26),
                    Spec(kind: .punct(".", isComma: false), weight: 1, variant: .normal, textSize: 26),
                    Spec(kind: .shift, weight: 1, variant: .alternative),
                ]),
            ]
            bottomLeft = toLayer(.symbols1, "?123")
            if showLangSwitchKey { bottomMiddle.append(Spec(kind: .langSwitch, weight: 1, variant: .alternative)) }
        } else {
            let first = layer == .symbols1
            let texts: [[String]] = (first
                ? ["1234567890", "@#$_&-+()/", "、“”:;!?,."]
                : ["~`|•√π÷×*§", "£¢€¥^°=「」\\", "%‘’™✓[]<>"]).map { line in
                    SymbolChinesePunctuationPolicy.mappedRow(line.map { String($0) }, useChinese: useChinesePunct)
                }
            func signs(_ list: [String]) -> [Spec] {
                list.map { Spec(kind: .commit($0), weight: 1, variant: .normal, textSize: 25) }
            }
            let other = first ? toLayer(.symbols2, "=\\<") : toLayer(.symbols1, "?123")
            rows = [(0, signs(texts[0]) + [backspace]), (0, signs(texts[1]) + [ret]), (0, [other] + signs(texts[2]) + [other])]
            bottomLeft = toLayer(.letters, "返回")
            bottomMiddle.append(Spec(kind: .layer(.numbers, label: "1234", isDigitGrid: true), weight: 1, variant: .alternative))
        }
        if showGlobe { bottomMiddle.insert(Spec(kind: .globe, weight: 1, variant: .alternative), at: 0) }

        // 一行几格：最挤的那一行决定，别的行由最后一个键补满
        let slots = rows.map { $0.lead + CGFloat($0.keys.count) }.max() ?? 11
        rows.append((0, [bottomLeft] + bottomMiddle
            + [Spec(kind: .space, weight: slots - CGFloat(bottomMiddle.count) - 3, variant: .normal, textSize: 13)]
            + [bottomLeft, Spec(kind: .dismiss, weight: 1, variant: .alternative)]))

        let slotW = (width - 2 * metrics.sideInset + metrics.keyGap) / slots
        var out: [Key] = []
        for (row, item) in rows.enumerated() {
            var x = metrics.sideInset + item.lead * slotW
            let y = top + CGFloat(row) * (metrics.rowHeight + metrics.rowGap)
            for (i, spec) in item.keys.enumerated() {
                let isLast = i == item.keys.count - 1
                let w = isLast ? width - metrics.sideInset - x : spec.weight * slotW - metrics.keyGap
                out.append(Key(
                    kind: spec.kind,
                    frame: CGRect(x: x, y: y, width: max(1, w), height: metrics.rowHeight),
                    cornerHint: spec.cornerHint,
                    hintAbove: above && spec.cornerHint != nil,
                    variant: spec.variant,
                    textSize: spec.textSize
                ))
                x += spec.weight * slotW
            }
        }
        return out
    }

    private static func withWubiName(_ key: Key) -> Key {
        guard case .letter(let ch, _) = key.kind else { return key }
        var k = key
        k.note = KeyboardPresets.wubiNames[ch.lowercased()]
        return k
    }

    /// 数字层左侧跨 3 行符号滚动条的 frame（严格对齐数字层第 1~3 行外缘与紧凑间距）
    static func numberStripFrame(
        width: CGFloat,
        top: CGFloat,
        splitGapRatio: CGFloat = 0,
        metrics: KeyboardMetrics = KeyboardLayoutMetrics.metrics(isLandscape: false, heightScalePercent: 100)
    ) -> CGRect {
        guard width > 0 else { return .zero }
        let isSplit = (splitGapRatio > 0.01) && (width >= minimumWidthForSplit)
        let stripH = 3 * metrics.numberRowHeight + 2 * metrics.numberRowGap
        if isSplit {
            let gapRect = splitGapRect(width: width, top: top, splitGapRatio: splitGapRatio, metrics: metrics)
            let leftWidth = max(1, gapRect.minX - metrics.numberSideInset)
            let leftSlots = leftWidth + metrics.numberKeyGap
            let stripW = max(1, 0.28 * leftSlots - metrics.numberKeyGap)
            return CGRect(x: metrics.numberSideInset, y: top, width: stripW, height: stripH)
        }
        let totalSlots = width - 2 * metrics.numberSideInset + metrics.numberKeyGap
        let stripW = max(1, 0.15 * totalSlots - metrics.numberKeyGap)
        return CGRect(x: metrics.numberSideInset, y: top, width: stripW, height: stripH)
    }

    /// iPad 左右分体键盘排布：
    /// - 键位左右各半，中间留出空白区（由 `splitGapRect` 拦截防误触）；
    /// - 标准 QWERTY 严格保持 T G B 在左、Y H N 在右；
    /// - 空格键两侧都有，方便双手拇指打字。
    private static func splitKeys(
        for layer: Layer,
        width: CGFloat,
        top: CGFloat,
        showGlobe: Bool,
        showLangSwitchKey: Bool,
        customLetterRows: [[(letter: String, swipe: String)]]?,
        useSemicolonOnL: Bool,
        splitGapRatio: CGFloat,
        twins: Bool,
        splitSymbolNumber: Bool = false,
        swapSymbolNumber: Bool = false,
        splitKeyShape: SplitKeyShape = .follow,
        useChinesePunct: Bool = false,
        metrics: KeyboardMetrics
    ) -> [Key] {
        let isNumbers = (layer == .numbers)
        let rowHeight = isNumbers ? metrics.numberRowHeight : metrics.rowHeight
        let rowGap = isNumbers ? metrics.numberRowGap : metrics.rowGap
        let keyGap = isNumbers ? metrics.numberKeyGap : metrics.keyGap
        let sideInset = isNumbers ? metrics.numberSideInset : metrics.sideInset

        let gapRect = splitGapRect(width: width, top: top, splitGapRatio: splitGapRatio, metrics: metrics)
        let leftStartX = sideInset
        let leftTotalW = max(1, gapRect.minX - sideInset)
        let rightStartX = gapRect.maxX
        let rightTotalW = max(1, (width - sideInset) - rightStartX)

        var out: [Key] = []

        func y(_ row: Int) -> CGFloat {
            top + CGFloat(row) * (rowHeight + rowGap)
        }

        func placeHalf(_ specs: [Spec], row: Int, isRight: Bool, startWeight: CGFloat? = nil) {
            let originX = isRight ? rightStartX : leftStartX
            let halfSlots = (isRight ? rightTotalW : leftTotalW) + keyGap
            let sumWeight = specs.reduce(CGFloat(0)) { $0 + $1.weight }
            let leadingWeight = startWeight ?? max(0, (1 - sumWeight) / 2)
            var x = originX + leadingWeight * halfSlots
            let rowY = y(row)
            for spec in specs {
                let slotW = spec.weight * halfSlots
                let keyW = max(1, slotW - keyGap)
                out.append(
                    Key(
                        kind: spec.kind,
                        frame: CGRect(x: x, y: rowY, width: keyW, height: rowHeight),
                        cornerHint: spec.cornerHint,
                        note: spec.note,
                        variant: spec.variant,
                        isPill: spec.isPill,
                        textSize: spec.textSize,
                        roundedCorners: spec.roundedCorners
                    )
                )
                x += slotW
            }
        }

        switch layer {
        case .letters:
            let lSwipe = useSemicolonOnL ? ";" : ")"
            let defaultR0: [(letter: String, swipe: String)] = [
                ("q", "1"), ("w", "2"), ("e", "3"), ("r", "4"), ("t", "5"),
                ("y", "6"), ("u", "7"), ("i", "8"), ("o", "9"), ("p", "0"),
            ]
            let defaultR1: [(letter: String, swipe: String)] = [
                ("a", "@"), ("s", "*"), ("d", "+"), ("f", "-"), ("g", "="),
                ("h", "/"), ("j", "#"), ("k", "("), ("l", lSwipe),
            ]
            let defaultR2: [(letter: String, swipe: String)] = [
                ("z", "'"), ("x", ":"), ("c", "\""), ("v", "?"), ("b", "!"), ("n", "~"), ("m", "\\"),
            ]

            let r0: [(letter: String, swipe: String)]
            let r1: [(letter: String, swipe: String)]
            let r2: [(letter: String, swipe: String)]
            if let custom = customLetterRows, custom.count == 4 {
                // 4 字母行外语在分体模式下取主体 3 行（变音字母仍可通过长按对应元音一键输入），保持总高不变
                r0 = custom[1]
                r1 = custom[2]
                r2 = custom[3]
            } else if let custom = customLetterRows, custom.count == 3 {
                r0 = custom[0]
                r1 = custom[1]
                r2 = custom[2]
            } else {
                r0 = defaultR0
                r1 = defaultR1
                r2 = defaultR2
            }

            // Row 0: T 在左 (Q W E R T)，Y 在右 (Y U I O P)
            let r0Split = (r0.count + 1) / 2
            let r0Left = Array(r0.prefix(r0Split))
            let r0Right = Array(r0.dropFirst(r0Split))
            let w0L = 1.0 / CGFloat(max(1, r0Left.count))
            let w0R = 1.0 / CGFloat(max(1, r0Right.count))
            placeHalf(r0Left.map { pair in
                let hint = (pair.swipe.count == 1 && pair.swipe.first?.isNumber == true) ? pair.swipe : nil
                return Spec(kind: .letter(pair.letter, swipe: pair.swipe), weight: w0L, cornerHint: hint, variant: .normal, textSize: 22)
            }, row: 0, isRight: false, startWeight: 0)
            placeHalf(r0Right.map { pair in
                let hint = (pair.swipe.count == 1 && pair.swipe.first?.isNumber == true) ? pair.swipe : nil
                return Spec(kind: .letter(pair.letter, swipe: pair.swipe), weight: w0R, cornerHint: hint, variant: .normal, textSize: 22)
            }, row: 0, isRight: true, startWeight: 0)

            // Row 1: G 在左 (A S D F G)，H 在右 (H J K L)
            let r1Split = (r1.count + 1) / 2
            let r1Left = Array(r1.prefix(r1Split))
            var r1Right = Array(r1.dropFirst(r1Split))
            // 一样的键多放一个在右边，用另一只手也够得着
            if twins, let g = r1Left.last, g.letter == "g" { r1Right.insert(g, at: 0) }
            let w1L = 1.0 / CGFloat(max(1, r1Left.count))
            let w1R = min(0.225, 1.0 / CGFloat(max(1, r1Right.count)))
            placeHalf(r1Left.map { pair in
                Spec(kind: .letter(pair.letter, swipe: pair.swipe), weight: w1L, cornerHint: nil, variant: .normal, textSize: 22)
            }, row: 1, isRight: false, startWeight: 0)
            placeHalf(r1Right.map { pair in
                let hint: String? = (useSemicolonOnL && pair.letter == "l") ? ";" : nil
                return Spec(kind: .letter(pair.letter, swipe: pair.swipe), weight: w1R, cornerHint: hint, variant: .normal, textSize: 22)
            }, row: 1, isRight: true, startWeight: max(0, 1.0 - w1R * CGFloat(r1Right.count)))

            // Row 2: B 在左 (Shift + Z X C V B)，N 在右 (N M , . Backspace)
            // 两边都有 V 时和安卓一样：左边 Z X C V，右边 V B N M，逗号句号挪到最下面一排
            let vTwin = twins && r2.count == 7 && r2[3].letter == "v"
            let r2LeftCount = vTwin ? 4 : (r2.count == 7) ? 5 : (r2.count + 1) / 2
            let r2Left = Array(r2.prefix(r2LeftCount))
            var r2Right = Array(r2.dropFirst(r2LeftCount))
            if vTwin { r2Right.insert(r2[3], at: 0) }
            let shiftW: CGFloat = 0.20
            let w2L = (1.0 - shiftW) / CGFloat(max(1, r2Left.count))
            var row2LeftSpecs: [Spec] = [Spec(kind: .shift, weight: shiftW, variant: .alternative)]
            row2LeftSpecs.append(contentsOf: r2Left.map { pair in
                Spec(kind: .letter(pair.letter, swipe: pair.swipe), weight: w2L, variant: .normal, textSize: 22)
            })
            placeHalf(row2LeftSpecs, row: 2, isRight: false, startWeight: 0)

            let bsW: CGFloat = 0.24
            let punctW: CGFloat = vTwin ? 0 : 0.16
            let w2R = max(0.14, (1.0 - bsW - 2 * punctW) / CGFloat(max(1, r2Right.count)))
            var row2RightSpecs: [Spec] = r2Right.map { pair in
                Spec(kind: .letter(pair.letter, swipe: pair.swipe), weight: w2R, variant: .normal, textSize: 22)
            }
            if !vTwin {
                row2RightSpecs.append(Spec(kind: .punct(",", isComma: true), weight: punctW, variant: .alternative, textSize: 22))
                row2RightSpecs.append(Spec(kind: .punct(".", isComma: false), weight: punctW, variant: .alternative, textSize: 22))
            }
            row2RightSpecs.append(Spec(kind: .backspace, weight: bsW, variant: .alternative))
            placeHalf(row2RightSpecs, row: 2, isRight: true, startWeight: 0)

            // Row 3: 两侧都有空格键
            var row3LeftSpecs: [Spec]
            if splitSymbolNumber {
                row3LeftSpecs = Self.splitModeSpecs(
                    weight: 0.18,
                    swap: swapSymbolNumber,
                    shape: splitKeyShape,
                    symbolTextSize: 16.5,
                    numberTextSize: 15.0
                )
                if showGlobe && showLangSwitchKey {
                    row3LeftSpecs.append(Spec(kind: .globe, weight: 0.16, variant: .altForeground))
                    row3LeftSpecs.append(Spec(kind: .langSwitch, weight: 0.16, variant: .altForeground))
                    row3LeftSpecs.append(Spec(kind: .space, weight: 0.32, variant: .normal, textSize: 12))
                } else if showGlobe {
                    row3LeftSpecs.append(Spec(kind: .globe, weight: 0.18, variant: .altForeground))
                    row3LeftSpecs.append(Spec(kind: .space, weight: 0.46, variant: .normal, textSize: 12))
                } else if showLangSwitchKey {
                    row3LeftSpecs.append(Spec(kind: .langSwitch, weight: 0.18, variant: .altForeground))
                    row3LeftSpecs.append(Spec(kind: .space, weight: 0.46, variant: .normal, textSize: 12))
                } else {
                    row3LeftSpecs.append(Spec(kind: .space, weight: 0.64, variant: .normal, textSize: 12))
                }
            } else {
                row3LeftSpecs = [
                    Spec(kind: .layer(.symbols1, label: "?123"), weight: 0.28, variant: .alternative, isPill: true, textSize: 17.5),
                ]
                if showGlobe && showLangSwitchKey {
                    row3LeftSpecs.append(Spec(kind: .globe, weight: 0.18, variant: .altForeground))
                    row3LeftSpecs.append(Spec(kind: .langSwitch, weight: 0.18, variant: .altForeground))
                    row3LeftSpecs.append(Spec(kind: .space, weight: 0.36, variant: .normal, textSize: 12))
                } else if showGlobe {
                    row3LeftSpecs.append(Spec(kind: .globe, weight: 0.20, variant: .altForeground))
                    row3LeftSpecs.append(Spec(kind: .space, weight: 0.52, variant: .normal, textSize: 12))
                } else if showLangSwitchKey {
                    row3LeftSpecs.append(Spec(kind: .langSwitch, weight: 0.20, variant: .altForeground))
                    row3LeftSpecs.append(Spec(kind: .space, weight: 0.52, variant: .normal, textSize: 12))
                } else {
                    row3LeftSpecs.append(Spec(kind: .space, weight: 0.72, variant: .normal, textSize: 12))
                }
            }
            placeHalf(row3LeftSpecs, row: 3, isRight: false, startWeight: 0)

            if vTwin {
                placeHalf([
                    Spec(kind: .space, weight: 0.36, variant: .normal, textSize: 12),
                    Spec(kind: .punct(",", isComma: true), weight: 0.16, variant: .alternative, textSize: 22),
                    Spec(kind: .punct(".", isComma: false), weight: 0.16, variant: .alternative, textSize: 22),
                    Spec(kind: .ret, weight: 0.32, variant: .accent, isPill: true),
                ], row: 3, isRight: true, startWeight: 0)
            } else {
                placeHalf([
                    Spec(kind: .space, weight: 0.64, variant: .normal, textSize: 12),
                    Spec(kind: .ret, weight: 0.36, variant: .accent, isPill: true),
                ], row: 3, isRight: true, startWeight: 0)
            }

        case .symbols1:
            let r0L = ["1", "2", "3", "4", "5"]
            let r0R = ["6", "7", "8", "9", "0"]
            let r1L = SymbolChinesePunctuationPolicy.mappedRow(["@", "#", "$", "_", "&"], useChinese: useChinesePunct)
            let r1R = SymbolChinesePunctuationPolicy.mappedRow(["-", "+", "(", ")", "/"], useChinese: useChinesePunct)
            let r2L = SymbolChinesePunctuationPolicy.mappedRow(["、", "“", "”", ":"], useChinese: useChinesePunct)
            let r2R = SymbolChinesePunctuationPolicy.mappedRow([";", "!", "?"], useChinese: useChinesePunct)
            let commaSym = SymbolChinesePunctuationPolicy.mappedSymbol(",", useChinese: useChinesePunct)
            let periodSym = SymbolChinesePunctuationPolicy.mappedSymbol(".", useChinese: useChinesePunct)
            placeHalf(r0L.map { Spec(kind: .commit($0), weight: 0.20, variant: .normal, textSize: 23) }, row: 0, isRight: false, startWeight: 0)
            placeHalf(r0R.map { Spec(kind: .commit($0), weight: 0.20, variant: .normal, textSize: 23) }, row: 0, isRight: true, startWeight: 0)
            placeHalf(r1L.map { Spec(kind: .commit($0), weight: 0.20, variant: .normal, textSize: 23) }, row: 1, isRight: false, startWeight: 0)
            placeHalf(r1R.map { Spec(kind: .commit($0), weight: 0.20, variant: .normal, textSize: 23) }, row: 1, isRight: true, startWeight: 0)
            var s2L: [Spec] = [Spec(kind: .layer(.symbols2, label: "=\\<"), weight: 0.24, variant: .alternative, textSize: 17)]
            s2L.append(contentsOf: r2L.map { Spec(kind: .commit($0), weight: 0.19, variant: .normal, textSize: 23) })
            placeHalf(s2L, row: 2, isRight: false, startWeight: 0)
            var s2R = r2R.map { Spec(kind: .commit($0), weight: 0.24, variant: .normal, textSize: 23) }
            s2R.append(Spec(kind: .backspace, weight: 0.28, variant: .alternative))
            placeHalf(s2R, row: 2, isRight: true, startWeight: 0)
            placeHalf([
                Spec(kind: .layer(.letters, label: "返回"), weight: 0.28, variant: .alternative, isPill: true, textSize: 17.5),
                Spec(kind: .layer(.numbers, label: "1234", isDigitGrid: true), weight: 0.22, variant: .normal),
                Spec(kind: .space, weight: 0.50, variant: .normal, textSize: 12),
            ], row: 3, isRight: false, startWeight: 0)
            placeHalf([
                Spec(kind: .space, weight: 0.44, variant: .normal, textSize: 12),
                Spec(kind: .commit(commaSym), weight: 0.12, variant: .alternative, textSize: 22),
                Spec(kind: .commit(periodSym), weight: 0.12, variant: .alternative, textSize: 22),
                Spec(kind: .ret, weight: 0.32, variant: .accent, isPill: true),
            ], row: 3, isRight: true, startWeight: 0)

        case .symbols2:
            let r0L = SymbolChinesePunctuationPolicy.mappedRow(["~", "`", "|", "•", "√"], useChinese: useChinesePunct)
            let r0R = ["π", "÷", "×", "*", "§"]
            let r1L = ["£", "¢", "€", "¥", "^"]
            let r1R = ["°", "=", "「", "」", "\\"]
            let r2L = ["%", "‘", "’", "™"]
            let r2R = SymbolChinesePunctuationPolicy.mappedRow(["✓", "[", "]"], useChinese: useChinesePunct)
            let ltSym = SymbolChinesePunctuationPolicy.mappedSymbol("<", useChinese: useChinesePunct)
            let gtSym = SymbolChinesePunctuationPolicy.mappedSymbol(">", useChinese: useChinesePunct)
            placeHalf(r0L.map { Spec(kind: .commit($0), weight: 0.20, variant: .normal, textSize: 23) }, row: 0, isRight: false, startWeight: 0)
            placeHalf(r0R.map { Spec(kind: .commit($0), weight: 0.20, variant: .normal, textSize: 23) }, row: 0, isRight: true, startWeight: 0)
            placeHalf(r1L.map { Spec(kind: .commit($0), weight: 0.20, variant: .normal, textSize: 23) }, row: 1, isRight: false, startWeight: 0)
            placeHalf(r1R.map { Spec(kind: .commit($0), weight: 0.20, variant: .normal, textSize: 23) }, row: 1, isRight: true, startWeight: 0)
            var s2L: [Spec] = [Spec(kind: .layer(.symbols1, label: "?123"), weight: 0.24, variant: .alternative, isPill: true, textSize: 17)]
            s2L.append(contentsOf: r2L.map { Spec(kind: .commit($0), weight: 0.19, variant: .normal, textSize: 23) })
            placeHalf(s2L, row: 2, isRight: false, startWeight: 0)
            var s2R = r2R.map { Spec(kind: .commit($0), weight: 0.24, variant: .normal, textSize: 23) }
            s2R.append(Spec(kind: .backspace, weight: 0.28, variant: .alternative))
            placeHalf(s2R, row: 2, isRight: true, startWeight: 0)
            placeHalf([
                Spec(kind: .layer(.letters, label: "返回"), weight: 0.28, variant: .alternative, isPill: true, textSize: 17.5),
                Spec(kind: .layer(.numbers, label: "1234", isDigitGrid: true), weight: 0.22, variant: .normal),
                Spec(kind: .space, weight: 0.50, variant: .normal, textSize: 12),
            ], row: 3, isRight: false, startWeight: 0)
            placeHalf([
                Spec(kind: .space, weight: 0.44, variant: .normal, textSize: 12),
                Spec(kind: .commit(ltSym), weight: 0.12, variant: .alternative, textSize: 22),
                Spec(kind: .commit(gtSym), weight: 0.12, variant: .alternative, textSize: 22),
                Spec(kind: .ret, weight: 0.32, variant: .accent, isPill: true),
            ], row: 3, isRight: true, startWeight: 0)

        case .numbers:
            // 左半边：左侧 0.28 为符号条，其余为 1/4/7 与 2/5/8；右半边：退格在右上（1.7.6 #18），3/6/9 与 退格/空格/% =；底行两侧均有空格
            placeHalf([
                Spec(kind: .commit("1"), weight: 0.36, variant: .normal, textSize: 26),
                Spec(kind: .commit("2"), weight: 0.36, variant: .normal, textSize: 26),
            ], row: 0, isRight: false, startWeight: 0.28)
            placeHalf([
                Spec(kind: .commit("3"), weight: 0.42, variant: .normal, textSize: 26),
                Spec(kind: .backspace, weight: 0.58, variant: .alternative),
            ], row: 0, isRight: true, startWeight: 0)

            placeHalf([
                Spec(kind: .commit("4"), weight: 0.36, variant: .normal, textSize: 26),
                Spec(kind: .commit("5"), weight: 0.36, variant: .normal, textSize: 26),
            ], row: 1, isRight: false, startWeight: 0.28)
            placeHalf([
                Spec(kind: .commit("6"), weight: 0.42, variant: .normal, textSize: 26),
                Spec(kind: .miniSpace, weight: 0.58, variant: .alternative),
            ], row: 1, isRight: true, startWeight: 0)

            placeHalf([
                Spec(kind: .commit("7"), weight: 0.36, variant: .normal, textSize: 26),
                Spec(kind: .commit("8"), weight: 0.36, variant: .normal, textSize: 26),
            ], row: 2, isRight: false, startWeight: 0.28)
            placeHalf([
                Spec(kind: .commit("9"), weight: 0.42, variant: .normal, textSize: 26),
                Spec(kind: .commit("%"), weight: 0.29, variant: .alternative, textSize: 22),
                Spec(kind: .commit("="), weight: 0.29, variant: .alternative, textSize: 22),
            ], row: 2, isRight: true, startWeight: 0)

            placeHalf([
                Spec(kind: .layer(.letters, label: "返回"), weight: 0.30, variant: .alternative, isPill: true, textSize: 17.5),
                Spec(kind: .layer(.symbols1, label: "!?#"), weight: 0.24, variant: .altForeground, textSize: 17),
                Spec(kind: .space, weight: 0.46, variant: .normal, textSize: 12),
            ], row: 3, isRight: false, startWeight: 0)
            placeHalf([
                Spec(kind: .commit("0"), weight: 0.34, variant: .normal, textSize: 26),
                Spec(kind: .commit(","), weight: 0.16, variant: .alternative, textSize: 22),
                Spec(kind: .commit("."), weight: 0.16, variant: .alternative, textSize: 22),
                Spec(kind: .ret, weight: 0.34, variant: .accent, isPill: true),
            ], row: 3, isRight: true, startWeight: 0)
        }

        return out
    }
}
