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
}

extension SettingDescriptions {
    static let letterKeyShape = "26 键、符号页等。选「自定义」后可以调圆角和胶囊形"
    static let gridKeyShape = "数字键盘从九键打开时用这个，从字母键盘打开时和字母键盘一样"
    static let numberPadWidePunct = "只管打数字的 1–9 九宫格，不影响九键拼音。打开后逗号、句号和数字键一样宽，退格移到右上角"
    static let keyFont = "换成系统字体后，粗细和样子跟手机一致"
    static let keyMargin = "键盘总高度不变，间距大了按键就小一点"
    static let borderBeam = "键盘边缘走一圈淡淡的光。关闭过渡动画时不显示"
    static let expandedCandidateStyle = "按 ↓ 或往下滑展开以后的排法"
    static let candidateFill = "按需：词多时每排拉满，词少时靠左"
    static let clipboardShowsLink = "剪贴板最上面显示同步连着哪台设备"
    static let splitTwins = "中间的字母左右手都够得着"
    static let autoCheckUpdate = "每天看一次有没有新版本，有的话在「关于与帮助」里提示"
}
