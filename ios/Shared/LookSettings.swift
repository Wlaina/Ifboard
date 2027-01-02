import CoreGraphics
import Foundation

/// 字母键盘的按键形状（和安卓 `ThemePrefs.KeyShape` 一样）：「自定义」才用圆角大小和胶囊开关
enum LetterKeyShape: String, CaseIterable, Identifiable {
    case gboard, square, round, custom

    var id: String { rawValue }
    var displayName: String {
        switch self {
        case .gboard: return "圆角（Gboard 样式）"
        case .square: return "方角"
        case .round: return "大圆角"
        case .custom: return "自定义"
        }
    }
}

/// 九键的按键形状。数字键盘从九键打开时跟它，从字母键盘打开时跟字母键盘
enum GridKeyShape: String, CaseIterable, Identifiable {
    case square, rounded, round

    var id: String { rawValue }
    var displayName: String {
        switch self {
        case .square: return "方角"
        case .rounded: return "圆角"
        case .round: return "大圆角"
        }
    }
    /// 0 表示跟着屏幕宽度变，-1 是方角
    var radius: Int {
        switch self {
        case .square: return -1
        case .rounded: return 0
        case .round: return 12
        }
    }
}

enum KeyFontChoice: String, CaseIterable, Identifiable {
    case builtIn = "built_in"
    case system

    var id: String { rawValue }
    var displayName: String { self == .builtIn ? "自带（圆润）" : "系统字体" }
}

enum BeamTint: String, CaseIterable, Identifiable {
    case accent, rainbow, custom

    var id: String { rawValue }
    var displayName: String {
        switch self {
        case .accent: return "跟随主色"
        case .rainbow: return "彩虹"
        case .custom: return "自己调"
        }
    }
}

/// 展开候选以后怎么排
enum ExpandedCandidateStyle: String, CaseIterable, Identifiable {
    case grid, flow

    var id: String { rawValue }
    var displayName: String { self == .grid ? "表格" : "按词的长短排" }
}

/// 候选栏第一排要不要拉宽填满（和安卓 `HorizontalCandidateMode` 一样）
enum CandidateFill: String, CaseIterable, Identifiable {
    case never, auto, always

    var id: String { rawValue }
    var displayName: String {
        switch self {
        case .never: return "从不填充宽度"
        case .auto: return "按需填充宽度"
        case .always: return "总是填充宽度"
        }
    }
}

private enum LookKey {
    static let clipListMode = "ifboard.clip.list_mode"
    static let clipScreenshotToClipboard = "ifboard.clip.screenshot_to_clipboard"
    static let t9ReturnPosition = "ifboard.kb.t9_return_position"
    static let splitSymbolNumberKey = "ifboard.kb.split_symbol_number_key"
    static let swapSymbolNumberKey = "ifboard.kb.swap_symbol_number_key"
    static let splitKeyShape = "ifboard.theme.split_key_shape"
    static let symbolKeyOpensPicker = "ifboard.kb.symbol_key_opens_picker"
    static let symbolChinesePunctuation = "ifboard.kb.symbol_chinese_punct"
    static let emailSuffixEnabled = "ifboard.kb.email_suffix_enabled"
    static let customEmailSuffixes = "ifboard.kb.custom_email_suffixes"
    static let quickPhrasesBridge = "ifboard.kb.quick_phrases_json"
    static let candidateFontSize = "ifboard.kb.candidate_font_size"
    static let candidateFontWeight = "ifboard.kb.candidate_font_weight"
    static let fastTypingCorrection = "ifboard.kb.fast_typing_correction"
    static let fuzzyExactFirst = "ifboard.rime.fuzzy_exact_first"
    static let letterShape = "ifboard.theme.letter_key_shape"
    static let gridShape = "ifboard.theme.grid_key_shape"
    static let numberPadWidePunct = "ifboard.theme.number_pad_wide_punct"
    static let font = "ifboard.theme.key_font"
    static let hMargin = "ifboard.theme.key_h_margin"
    static let vMargin = "ifboard.theme.key_v_margin"
    static let beam = "ifboard.theme.beam"
    static let beamMode = "ifboard.theme.beam_mode"
    static let beamTint = "ifboard.theme.beam_color"
    static let beamLevel = "ifboard.theme.beam_level"
    static let beamCustom = "ifboard.theme.beam_custom"
    static let expandedStyle = "ifboard.kb.expanded_candidate_style"
    static let candidateFill = "ifboard.kb.candidate_fill"
    static let hiddenTiles = "ifboard.status_area.hidden"
    static let clipLink = "ifboard.clip.show_link"
    static let twins = "ifboard.kb.split_twins"
    static let personalCompletionsBridge = "ifboard.kb.personal_completions_text"
    static let autoCheck = "ifboard.adv.auto_check_update"
    static let skippedUpdateVersion = "ifboard.adv.skipped_update_version"
    static let lastCheck = "ifboard_last_update_check"
    static let foundVersion = "ifboard_found_version"
}

extension SharedSettings {
    private func choice<T: RawRepresentable>(_ key: String, _ fallback: T) -> T where T.RawValue == String {
        defaults.string(forKey: key).flatMap(T.init(rawValue:)) ?? fallback
    }

    private func number(_ key: String, _ fallback: Int, _ range: ClosedRange<Int>) -> Int {
        min(range.upperBound, max(range.lowerBound, defaults.object(forKey: key) as? Int ?? fallback))
    }

    private func flag(_ key: String, _ fallback: Bool) -> Bool {
        defaults.object(forKey: key) as? Bool ?? fallback
    }

    /// 以前自己调过圆角或胶囊的，算「自定义」
    var letterKeyShape: LetterKeyShape {
        get { choice(LookKey.letterShape, keyCornerRadiusOverride == 0 && keyPillShape ? .gboard : .custom) }
        set { defaults.set(newValue.rawValue, forKey: LookKey.letterShape) }
    }

    /// 字母键盘实际用的圆角：0 跟着屏幕宽度变，-1 方角
    var effectiveKeyRadius: Int {
        switch letterKeyShape {
        case .gboard: return 0
        case .square: return -1
        case .round: return 12
        case .custom: return keyCornerRadiusOverride
        }
    }

    var effectiveKeyPill: Bool {
        switch letterKeyShape {
        case .gboard, .round: return true
        case .square: return false
        case .custom: return keyPillShape
        }
    }

    var gridKeyShape: GridKeyShape {
        get { choice(LookKey.gridShape, .square) }
        set { defaults.set(newValue.rawValue, forKey: LookKey.gridShape) }
    }

    /// 九宫格数字键盘：逗号、句号和数字键一样宽。默认关
    var numberPadWidePunct: Bool {
        get { flag(LookKey.numberPadWidePunct, false) }
        set { defaults.set(newValue, forKey: LookKey.numberPadWidePunct) }
    }

    /// 中文九键回车键位置（默认右下角，可与第三行句号互换）
    var t9ReturnPosition: T9ReturnPosition {
        get { choice(LookKey.t9ReturnPosition, .bottomRight) }
        set { defaults.set(newValue.rawValue, forKey: LookKey.t9ReturnPosition) }
    }

    /// 把左下角 `?123` 拆成「符」和「123」两个独立按键（仅非 iPad 原生排法生效，默认关）
    var splitSymbolNumberKey: Bool {
        get { flag(LookKey.splitSymbolNumberKey, false) }
        set { defaults.set(newValue, forKey: LookKey.splitSymbolNumberKey) }
    }

    /// 拆分后互换「符」和「123」的位置（默认左「符」右「123」）
    var swapSymbolNumberKey: Bool {
        get { flag(LookKey.swapSymbolNumberKey, false) }
        set { defaults.set(newValue, forKey: LookKey.swapSymbolNumberKey) }
    }

    /// 拆分后「符」「123」两键的圆角形状（含 #9 仅左圆 / 仅外侧底角圆）
    var splitKeyShape: SplitKeyShape {
        get { choice(LookKey.splitKeyShape, .follow) }
        set { defaults.set(newValue.rawValue, forKey: LookKey.splitKeyShape) }
    }

    /// 点「?123」或拆分后的「符」键时，直接打开分类符号面板（默认关，保持老用户经典两页符号键盘）
    var symbolKeyOpensPicker: Bool {
        get { flag(LookKey.symbolKeyOpensPicker, false) }
        set { defaults.set(newValue, forKey: LookKey.symbolKeyOpensPicker) }
    }

    /// 符号键盘中文标点：中文模式且未开英文标点时，符号页常用标点自动切换为中文标点（默认关）
    var symbolChinesePunctuation: Bool {
        get { flag(LookKey.symbolChinesePunctuation, false) }
        set { defaults.set(newValue, forKey: LookKey.symbolChinesePunctuation) }
    }

    /// 输入 `@` 后在候选栏提示常见邮箱后缀（默认开）
    var emailSuffixEnabled: Bool {
        get { flag(LookKey.emailSuffixEnabled, true) }
        set { defaults.set(newValue, forKey: LookKey.emailSuffixEnabled) }
    }

    /// 用户自定义邮箱后缀列表原文（每行一个，优先排在内置常见后缀之前）
    var customEmailSuffixes: String {
        get { defaults.string(forKey: LookKey.customEmailSuffixes) ?? "" }
        set { defaults.set(newValue, forKey: LookKey.customEmailSuffixes) }
    }

    /// 无 App Group 时经钥匙串桥（`SettingsBridge`）在主 App 与键盘之间同步 `quick_phrases.json`
    var quickPhrasesBridgeJSON: String? {
        get { defaults.string(forKey: LookKey.quickPhrasesBridge) }
        set {
            if let newValue, newValue.utf8.count <= QuickPhraseStore.bridgeMaxBytes {
                defaults.set(newValue, forKey: LookKey.quickPhrasesBridge)
            } else if newValue == nil {
                defaults.removeObject(forKey: LookKey.quickPhrasesBridge)
            }
        }
    }

    /// 候选词字号（默认 20pt，范围 14...28pt）
    var candidateFontSize: Int {
        get { number(LookKey.candidateFontSize, CandidateFontMetrics.defaultSize, CandidateFontMetrics.minSize...CandidateFontMetrics.maxSize) }
        set { defaults.set(CandidateFontMetrics.clampedSize(newValue), forKey: LookKey.candidateFontSize) }
    }

    /// 候选词粗细（默认标准）
    var candidateFontWeight: CandidateFontWeight {
        get { choice(LookKey.candidateFontWeight, .regular) }
        set { defaults.set(newValue.rawValue, forKey: LookKey.candidateFontWeight) }
    }

    /// 26 键快打纠错优化（默认开）：支持快速交替打反/误连击挽救，以及快打空格直出防漏纠
    var fastTypingCorrection: Bool {
        get { flag(LookKey.fastTypingCorrection, true) }
        set { defaults.set(newValue, forKey: LookKey.fastTypingCorrection) }
    }

    /// 模糊音「原音优先」：开启后精准匹配所按拼音的词优先排在模糊音词前面（默认关）
    var fuzzyExactFirst: Bool {
        get { flag(LookKey.fuzzyExactFirst, false) }
        set { defaults.set(newValue, forKey: LookKey.fuzzyExactFirst) }
    }

    var keyFont: KeyFontChoice {
        get { choice(LookKey.font, .builtIn) }
        set { defaults.set(newValue.rawValue, forKey: LookKey.font) }
    }

    /// 按键左右各空多少，3 是默认
    var keyHorizontalMargin: Int {
        get { number(LookKey.hMargin, KeyboardLayoutMetrics.defaultHorizontalMargin, 0...8) }
        set { defaults.set(newValue, forKey: LookKey.hMargin) }
    }

    /// 按键上下各空多少，6 是默认
    var keyVerticalMargin: Int {
        get { number(LookKey.vMargin, KeyboardLayoutMetrics.defaultVerticalMargin, 0...12) }
        set { defaults.set(newValue, forKey: LookKey.vMargin) }
    }

    var borderBeam: Bool {
        get { flag(LookKey.beam, false) }
        set { defaults.set(newValue, forKey: LookKey.beam) }
    }

    var borderBeamMode: BeamMode {
        get { choice(LookKey.beamMode, .once) }
        set { defaults.set(newValue.rawValue, forKey: LookKey.beamMode) }
    }

    var borderBeamTint: BeamTint {
        get { choice(LookKey.beamTint, .accent) }
        set { defaults.set(newValue.rawValue, forKey: LookKey.beamTint) }
    }

    var borderBeamLevel: Int {
        get { number(LookKey.beamLevel, 100, 20...100) }
        set { defaults.set(newValue, forKey: LookKey.beamLevel) }
    }

    var borderBeamCustomARGB: UInt32 {
        get { UInt32(truncatingIfNeeded: defaults.object(forKey: LookKey.beamCustom) as? Int ?? 0xFF5B8DEF) }
        set { defaults.set(Int(newValue), forKey: LookKey.beamCustom) }
    }

    var expandedCandidateStyle: ExpandedCandidateStyle {
        get { choice(LookKey.expandedStyle, .grid) }
        set { defaults.set(newValue.rawValue, forKey: LookKey.expandedStyle) }
    }

    var candidateFill: CandidateFill {
        get { choice(LookKey.candidateFill, .auto) }
        set { defaults.set(newValue.rawValue, forKey: LookKey.candidateFill) }
    }

    /// 菜单里不显示的磁贴
    var hiddenStatusTiles: [String] {
        get { defaults.stringArray(forKey: LookKey.hiddenTiles) ?? [] }
        set { defaults.set(newValue, forKey: LookKey.hiddenTiles) }
    }

    var clipboardShowsLink: Bool {
        get { flag(LookKey.clipLink, true) }
        set { defaults.set(newValue, forKey: LookKey.clipLink) }
    }

    /// 键盘剪贴板列表怎么排；没设过（老用户）就是自动瀑布流
    var clipboardListMode: ClipboardListMode {
        get { choice(LookKey.clipListMode, .auto) }
        set { defaults.set(newValue.rawValue, forKey: LookKey.clipListMode) }
    }

    /// 其他设备同步过来的截图是否直接放进本机系统剪贴板（默认开；仅非补发、2 分钟内且较新时写入）
    var clipSyncScreenshotToClipboard: Bool {
        get { flag(LookKey.clipScreenshotToClipboard, true) }
        set { defaults.set(newValue, forKey: LookKey.clipScreenshotToClipboard) }
    }

    /// 左右分开后，G 和 V 两边都有
    var splitTwins: Bool {
        get { flag(LookKey.twins, true) }
        set { defaults.set(newValue, forKey: LookKey.twins) }
    }

    /// 无 App Group 时经钥匙串桥（`SettingsBridge`）在主 App 与键盘扩展之间同步 `ifb_completions.txt` 原文
    static let personalCompletionsBridgeMaxBytes = 65_536
    var personalCompletionsBridgeText: String? {
        get { defaults.string(forKey: LookKey.personalCompletionsBridge) }
        set {
            if let newValue, newValue.utf8.count <= Self.personalCompletionsBridgeMaxBytes {
                defaults.set(newValue, forKey: LookKey.personalCompletionsBridge)
            } else if newValue == nil {
                defaults.removeObject(forKey: LookKey.personalCompletionsBridge)
            }
        }
    }

    var autoCheckUpdate: Bool {
        get { flag(LookKey.autoCheck, true) }
        set { defaults.set(newValue, forKey: LookKey.autoCheck) }
    }

    /// 上次自动检查更新的时间（秒），只记在本机
    var lastUpdateCheck: TimeInterval {
        get { defaults.double(forKey: LookKey.lastCheck) }
        set { defaults.set(newValue, forKey: LookKey.lastCheck) }
    }

    /// 自动检查时看到的最新版本号
    var foundVersion: String {
        get { defaults.string(forKey: LookKey.foundVersion) ?? "" }
        set { defaults.set(newValue, forKey: LookKey.foundVersion) }
    }

    /// 用户选择「跳过此版本」的版本号
    var skippedUpdateVersion: String {
        get { defaults.string(forKey: LookKey.skippedUpdateVersion) ?? "" }
        set { defaults.set(newValue, forKey: LookKey.skippedUpdateVersion) }
    }
}

extension SettingDescriptions {
    static let letterKeyShape = "26 键、符号页等。选「自定义」后可以调圆角和胶囊形"
    static let gridKeyShape = "数字键盘从九键打开时用这个，从字母键盘打开时和字母键盘一样"
    static let numberPadWidePunct = "只管打数字的 1–9 九宫格，不影响九键拼音。打开后逗号、句号和数字键一样宽"
    static let t9ReturnPosition = "只管中文九键。默认回车在右下角，和 26 键、数字键盘一致；习惯老排法可以和第三行句号互换"
    static let splitSymbolNumberKey = "把左下角的「?123」拆成「符」和「123」两个键，点一下直接进符号页或九宫格数字（iPad 系统排法保持原样）"
    static let swapSymbolNumberKey = "默认左边「符」、右边「123」，打开后互换位置"
    static let splitKeyShape = "控制拆分后的「符」和「123」的圆角样子，可选胶囊、仅左圆或仅外侧底角圆"
    static let symbolKeyOpensPicker = "打开后，点「?123」或「符」直接进分类符号面板（含中文标点、英文、括号、数学等，底栏可随时切回 123 数字键盘）"
    static let symbolChinesePunctuation = "中文输入且未开英文标点时，符号键盘里的逗号、句号、冒号、分号、括号等自动换为中文标点"
    static let emailSuffixEnabled = "输入 @ 后在候选栏提示 @qq.com、@163.com、@gmail.com 等常用邮箱后缀，一键补全"
    static let customEmailSuffixes = "每行一个自定义后缀（如 company.com），会自动排在最前面"
    static let candidateFontSize = "调整候选栏和展开候选网格里的字号（默认 20）"
    static let candidateFontWeight = "调整候选词的字体粗细"
    static let fastTypingCorrection = "快速连打时放宽双拇指打反与同键误连击纠错，并在快打按空格前即时补算，减少漏纠（支持全拼与小鹤双拼）"
    static let fuzzyExactFirst = "开启后，模糊音候选不会抢占原音的首位（默认关闭）"
    static let keyFont = "换成系统字体后，粗细和样子跟手机一致"
    static let keyMargin = "键盘总高度不变，间距大了按键就小一点"
    static let borderBeam = "键盘边缘走一圈淡淡的光。关闭过渡动画时不显示"
    static let expandedCandidateStyle = "按 ↓ 或往下滑展开以后的排法"
    static let candidateFill = "按需：词多时每排拉满，词少时靠左"
    static let clipboardShowsLink = "剪贴板最上面显示同步连着哪台设备"
    static let clipboardListMode = "自动瀑布流是两列、高度跟着内容；紧凑列表每条最多 2 行；紧凑多列手机竖屏 3 列 3 行"
    static let clipSyncScreenshotToClipboard = "收到其他设备刚截的图（2 分钟内且比本机剪贴板新）时，顺手放进系统剪贴板直接粘贴；旧补发仍只留在剪贴板面板里"
    static let splitTwins = "中间的字母左右手都够得着"
    static let autoCheckUpdate = "每天看一次有没有新版本，有的话在键盘菜单和「关于与帮助」里提示，可跳过当前版本"
}
