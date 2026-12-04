import Foundation

/// 雾凇拼音支持的输入方案（默认全拼）
enum RimeSchema: String, CaseIterable, Identifiable {
    case rimeIce = "rime_ice"
    case doublePinyinFlypy = "double_pinyin_flypy"

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .rimeIce: return "全拼（雾凇拼音）"
        case .doublePinyinFlypy: return "小鹤双拼"
        }
    }

    var shortName: String {
        switch self {
        case .rimeIce: return "全拼"
        case .doublePinyinFlypy: return "小鹤双拼"
        }
    }

    /// 状态面板里显示的方案名称（对齐安卓 Rime status area）
    var statusLabel: String {
        switch self {
        case .rimeIce: return "雾凇拼音"
        case .doublePinyinFlypy: return "小鹤双拼"
        }
    }

    var toggled: RimeSchema {
        self == .rimeIce ? .doublePinyinFlypy : .rimeIce
    }
}

/// 字母键滑动输入副标符号的方向（对齐安卓 SwipeSymbolDirection，默认向下）
enum SwipeSymbolDirection: String, CaseIterable, Identifiable {
    case down
    case up
    case disabled

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .down: return "向下划（默认）"
        case .up: return "向上划"
        case .disabled: return "禁用"
        }
    }
}

/// 长按空格键行为（对齐安卓 SpaceLongPressBehavior，默认弹出方案选择）
enum SpaceLongPressBehavior: String, CaseIterable, Identifiable {
    case none
    case toggleAscii
    case showPicker

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .none: return "无动作"
        case .toggleAscii: return "切换中 / 英文"
        case .showPicker: return "弹出方案选择（默认）"
        }
    }
}

/// 键盘主题配色风格（默认原生无色）
enum KeyboardThemeStyle: String, CaseIterable, Identifiable {
    case nativeNeutral = "native_neutral"
    case androidMonet = "android_monet"
    case custom = "custom"

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .nativeNeutral: return "原生（无色）"
        case .androidMonet: return "安卓同款"
        case .custom: return "自定义颜色"
        }
    }

    var shortName: String {
        switch self {
        case .nativeNeutral: return "无色"
        case .androidMonet: return "安卓同款"
        case .custom: return "自定义"
        }
    }
}

/// 预设自定义种子色（用于键盘内状态面板与主 App 快捷选色）
struct ThemeColorPreset: Equatable, Identifiable {
    let id: String
    let name: String
    let argb: UInt32

    var hexString: String {
        SharedSettings.formatHexRGB(argb)
    }

    static let presets: [ThemeColorPreset] = [
        ThemeColorPreset(id: "terracotta", name: "陶土", argb: 0xFFD97757),
        ThemeColorPreset(id: "blue", name: "蔚蓝", argb: 0xFF769CDF),
        ThemeColorPreset(id: "green", name: "翠绿", argb: 0xFF4F9A65),
        ThemeColorPreset(id: "purple", name: "薰衣草", argb: 0xFF8B6FD6),
        ThemeColorPreset(id: "pink", name: "樱粉", argb: 0xFFD86C96),
        ThemeColorPreset(id: "amber", name: "琥珀", argb: 0xFFD4913B),
    ]
}

/// 键盘主题外观模式（跟随系统 / 浅色 / 深色）
enum KeyboardThemeAppearance: String, CaseIterable, Identifiable {
    case system
    case light
    case dark

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .system: return "跟随系统"
        case .light: return "浅色"
        case .dark: return "深色"
        }
    }

    var next: KeyboardThemeAppearance {
        switch self {
        case .system: return .light
        case .light: return .dark
        case .dark: return .system
        }
    }
}

/// 设置项中文说明（直接对齐安卓 SettingNotes.kt 原文）
enum SettingDescriptions {
    static let autoSpaceAfterPeriod = "输入半角句点「.」或逗号「,」后自动补一个空格；数字中的小数点和千分位（如 3.14、1,000）、e.g. 这类单字母缩写不受影响；邮箱、账号、密码、网址类输入框，以及正在输入邮箱或网址（含 @ / :）、单行框里还没有空格的内容（如 john.doe、example.com）都不会加；紧接着再按空格不会出现两个空格"
    static let asciiPunct = "中文模式下输入标点时直接输出英文半角符号（如 . , ? ! ( )），对应状态面板里的「¥ → $」开关"
    static let fullShape = "切换全角与半角字符及标点输出，对应状态面板里的「半角 → 全角」开关"
    static let traditionalization = "中文输入时通过 OpenCC 实时将简体候选转换为繁体，对应状态面板里的「简 → 繁」开关"
    static let emoji = "打字时在候选词里附带对应的 Emoji 表情，对应状态面板里的「😄 → 💀」开关"
    static let searchSingleChar = "部件拆字辅码查词时优先显示单字，对应状态面板里的「正常 → 单字」开关"

    static let englishAutoCorrect = "仅英文：按空格时用系统拼写检查自动改正拼错的单词，紧接着按退格可以撤销"
    static let englishAutoCapitalize = "仅英文：在句首自动切换为大写"
    static let englishDoubleSpacePeriod = "仅英文：连按两下空格自动输入句号和空格"

    static let expandToolbarByDefault = "没在打字时，键盘上方一直显示工具栏（翻译、剪贴板、表情等），和 Gboard 一样"
    static let toolbarNumRowOnPassword = "输入密码时在工具栏位置显示一排数字，方便输入数字密码"
    static let resetKeyboardOnFocusChange = "切换到另一个输入框时，自动回到字母键盘（而不是停在符号或表情页）"
    static let popupOnKeyPress = "按下按键时在上方弹出放大的字符气泡"
    static let keepLettersUppercase = "键帽上始终显示大写字母，实际输入仍按大小写状态"
    static let swipeSymbolDirection = "在字母键上向这个方向划一下，输入键帽角上的符号或数字"
    static let longPressDelay = "按住多久算长按（弹出更多字符）。越小越快，太小容易误触"
    static let spaceSwipeMoveCursor = "在空格键上左右划动来移动光标"
    static let spaceLongPressBehavior = "长按空格键要做什么，例如弹出输入法选择"
    static let showLangSwitchKey = "在空格左边显示地球键，用来切换中文 / 英文"
    static let expandKeypressArea = "把每行两端的空白也算进最边上的按键，边缘更好按"

    static let hapticOnKeyPress = "按下按键时手机轻微振动。「跟随系统」会使用系统设置里的触感强度"
    static let hapticOnRepeat = "长按退格连续删除、划动空格移动光标时，每一步都振动"
    static let soundOnKeyPress = "按键时播放按键音"
    static let disableAnimation = "关闭键盘与设置里的动态过渡效果，最省电、最快"
    static let themeStyle = "默认采用与 Apple 原生键盘一致的无色中性配色；也可切换安卓同款 Monet 蓝，或任选种子色按 MD3 算法自动生成浅/深两套色板"
    static let themeAppearance = "手机切换深色 / 浅色模式时，键盘主题自动跟着换，也可以手动固定浅色或深色"
}

/// 主 App 与键盘扩展共用的配置与目录解析。
/// App Group 是可选的：使用免费账号 / Sideloadly 重签拿不到 group 容器时，
/// 会自动退回到各自容器的目录和 UserDefaults.standard，绝不崩溃。
final class SharedSettings {
    static let shared = SharedSettings()

    static let appGroupID = "group.io.github.wlaina.ifboard"

    private enum Key {
        static let schema = "ifboard.rime.schema_id"
        static let asciiMode = "ifboard.rime.ascii_mode"
        static let asciiPunct = "ifboard.rime.ascii_punct"
        static let fullShape = "ifboard.rime.full_shape"
        static let traditionalization = "ifboard.rime.traditionalization"
        static let emoji = "ifboard.rime.emoji"
        static let searchSingleChar = "ifboard.rime.search_single_char"

        static let autoSpaceAfterPeriod = "ifboard.kb.auto_space_after_period"
        static let englishAutoCorrect = "ifboard.kb.gb_auto_correct"
        static let englishAutoCapitalize = "ifboard.kb.gb_auto_capitalize"
        static let englishDoubleSpacePeriod = "ifboard.kb.gb_double_space_period"

        static let expandToolbarByDefault = "ifboard.kb.expand_toolbar_by_default"
        static let toolbarNumRowOnPassword = "ifboard.kb.toolbar_num_row_on_password"
        static let resetKeyboardOnFocusChange = "ifboard.kb.reset_keyboard_on_focus_change"
        static let popupOnKeyPress = "ifboard.kb.popup_on_key_press"
        static let keepLettersUppercase = "ifboard.kb.keep_keyboard_letters_uppercase"
        static let swipeSymbolDirection = "ifboard.kb.swipe_symbol_behavior"
        static let longPressDelayMs = "ifboard.kb.keyboard_long_press_delay"
        static let spaceSwipeMoveCursor = "ifboard.kb.space_swipe_move_cursor"
        static let spaceLongPressBehavior = "ifboard.kb.space_long_press_behavior"
        static let showLangSwitchKey = "ifboard.kb.show_lang_switch_key"
        static let expandKeypressArea = "ifboard.kb.expand_keypress_area"

        static let hapticOnKeyPress = "ifboard.kb.haptic_on_keypress"
        static let hapticOnRepeat = "ifboard.kb.haptic_on_repeat"
        static let soundOnKeyPress = "ifboard.kb.sound_on_keypress"
        static let disableAnimation = "ifboard.adv.disable_animation"
        static let themeAppearance = "ifboard.theme.appearance"
        static let themeStyle = "ifboard.theme.style"
        static let themeCustomSeed = "ifboard.theme.custom_seed"

        static let statusAreaOrder = "ifboard.status_area.order"

        // 剪贴板与剪贴板同步
        static let clipboardListening = "ifboard.clip.listening"
        static let clipSyncEnabled = "ifboard.clip.sync_enabled"
        static let clipSyncDeviceId = "ifboard.clip.device_id"
        static let clipSyncLastPcAddr = "ifboard.clip.last_pc_addr"
        static let clipSyncManualPcAddr = "ifboard.clip.manual_pc_addr"
        static let clipSyncCachedPeerAddrs = "ifboard.clip.cached_peer_addrs"
        static let clipSyncLastPcClipId = "ifboard.clip.last_pc_clip_id"
        static let clipSyncLastPushedHash = "ifboard.clip.last_pushed_hash"
        static let clipSyncLastPeerFetchMs = "ifboard.clip.last_peer_fetch_ms"
        static let clipSyncLastAwayMarkMs = "ifboard.clip.last_away_mark_ms"
        static let clipSyncDavEtags = "ifboard.clip.dav_etags"
        static let clipSyncCloudSeen = "ifboard.clip.cloud_seen"

        // 词库与输入习惯同步（WebDAV）
        static let dictSyncLastTimeMs = "ifboard.dict.last_sync_ms"
        static let dictSyncLastSummary = "ifboard.dict.last_summary"
        static let dictSyncLastAutoAttemptMs = "ifboard.dict.last_auto_attempt_ms"
        static let dictSyncInstallationId = "ifboard.dict.installation_id"
        static let dictSyncPendingInKeyboard = "ifboard.dict.pending_in_keyboard"
        static let rimeDataReloadToken = "ifboard.rime.reload_token"

        // WebDAV 中转配置（密码存 Keychain，不放 UserDefaults）
        static let webDavUrl = "ifboard.webdav.url"
        static let webDavUser = "ifboard.webdav.user"
        static let webDavDir = "ifboard.webdav.dir"

        // OneDrive 中转配置（refresh token 存 Keychain，不放 UserDefaults）
        static let oneDriveClientId = "ifboard.od.client_id"
        static let oneDriveClientIdUsed = "ifboard.od.cid_used"
        static let oneDriveAccount = "ifboard.od.account"
    }

    private init() {}

    /// App Group 容器是否真正可用（仅当签名包含对应 entitlements 时非 nil）
    var appGroupContainerURL: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: Self.appGroupID)
    }

    var isAppGroupAvailable: Bool {
        appGroupContainerURL != nil
    }

    private var defaults: UserDefaults {
        if isAppGroupAvailable, let suite = UserDefaults(suiteName: Self.appGroupID) {
            return suite
        }
        return .standard
    }

    private func bool(forKey key: String, default defaultValue: Bool) -> Bool {
        guard defaults.object(forKey: key) != nil else { return defaultValue }
        return defaults.bool(forKey: key)
    }

    private func integer(forKey key: String, default defaultValue: Int) -> Int {
        guard defaults.object(forKey: key) != nil else { return defaultValue }
        return defaults.integer(forKey: key)
    }

    // MARK: Rime 方案与开关（默认值与安卓公开版一致）

    /// 当前选中的 Rime 方案，默认全拼（rime_ice）
    var selectedSchema: RimeSchema {
        get {
            guard let raw = defaults.string(forKey: Key.schema),
                  let schema = RimeSchema(rawValue: raw) else {
                return .rimeIce
            }
            return schema
        }
        set { defaults.set(newValue.rawValue, forKey: Key.schema) }
    }

    /// 记住中/英状态（默认中文 false）
    var isAsciiMode: Bool {
        get { bool(forKey: Key.asciiMode, default: false) }
        set { defaults.set(newValue, forKey: Key.asciiMode) }
    }

    /// 中/英标点：false = 中文标点（¥ → $），true = 英文半角标点（$ → ¥）；默认 true
    var rimeAsciiPunct: Bool {
        // 用户个人方案 ascii_punct reset: 1：标点默认英文半角（用户确认）
        get { bool(forKey: Key.asciiPunct, default: true) }
        set { defaults.set(newValue, forKey: Key.asciiPunct) }
    }

    /// 全角/半角：false = 半角（半角 → 全角），true = 全角（全角 → 半角）；默认 false
    var rimeFullShape: Bool {
        get { bool(forKey: Key.fullShape, default: false) }
        set { defaults.set(newValue, forKey: Key.fullShape) }
    }

    /// 简繁切换：false = 简体（简 → 繁），true = 繁体（繁 → 简）；默认 false
    var rimeTraditionalization: Bool {
        get { bool(forKey: Key.traditionalization, default: false) }
        set { defaults.set(newValue, forKey: Key.traditionalization) }
    }

    /// Emoji 候选开关：true = 开启（😄 → 💀），false = 关闭（💀 → 😄）；默认 true（对齐 schema reset: 1）
    var rimeEmoji: Bool {
        get { bool(forKey: Key.emoji, default: true) }
        set { defaults.set(newValue, forKey: Key.emoji) }
    }

    /// 辅码单字优先：false = 正常（正常 → 单字），true = 单字（单字 → 正常）；默认 false
    var rimeSearchSingleChar: Bool {
        get { bool(forKey: Key.searchSingleChar, default: false) }
        set { defaults.set(newValue, forKey: Key.searchSingleChar) }
    }

    // MARK: 自动空格与英文辅助（默认值严格对齐安卓 AppPrefs.kt）

    /// 「. ,」后自动加空格（默认 false）
    var autoSpaceAfterPeriod: Bool {
        // 用户在安卓上开着这个功能（状态面板截图里是高亮的），iOS 默认开启
        get { bool(forKey: Key.autoSpaceAfterPeriod, default: true) }
        set { defaults.set(newValue, forKey: Key.autoSpaceAfterPeriod) }
    }

    /// 仅英文：空格自动拼写纠错，退格撤销（默认 true）
    var englishAutoCorrect: Bool {
        get { bool(forKey: Key.englishAutoCorrect, default: true) }
        set { defaults.set(newValue, forKey: Key.englishAutoCorrect) }
    }

    /// 仅英文：句首自动大写（默认 false）
    var englishAutoCapitalize: Bool {
        get { bool(forKey: Key.englishAutoCapitalize, default: false) }
        set { defaults.set(newValue, forKey: Key.englishAutoCapitalize) }
    }

    /// 仅英文：连按两下空格输入句号和空格（默认 false）
    var englishDoubleSpacePeriod: Bool {
        get { bool(forKey: Key.englishDoubleSpacePeriod, default: false) }
        set { defaults.set(newValue, forKey: Key.englishDoubleSpacePeriod) }
    }

    // MARK: 键盘行为与反馈（默认值严格对齐安卓 AppPrefs.kt）

    /// 空闲时默认展开上方工具栏（默认 true）
    var expandToolbarByDefault: Bool {
        get { bool(forKey: Key.expandToolbarByDefault, default: true) }
        set { defaults.set(newValue, forKey: Key.expandToolbarByDefault) }
    }

    /// 密码框在工具栏位置显示快捷数字行（默认 true）
    var toolbarNumRowOnPassword: Bool {
        get { bool(forKey: Key.toolbarNumRowOnPassword, default: true) }
        set { defaults.set(newValue, forKey: Key.toolbarNumRowOnPassword) }
    }

    /// 切换输入框时自动回到字母键盘（默认 true）
    var resetKeyboardOnFocusChange: Bool {
        get { bool(forKey: Key.resetKeyboardOnFocusChange, default: true) }
        set { defaults.set(newValue, forKey: Key.resetKeyboardOnFocusChange) }
    }

    /// 按键时弹出放大字符气泡（默认 true）
    var popupOnKeyPress: Bool {
        get { bool(forKey: Key.popupOnKeyPress, default: true) }
        set { defaults.set(newValue, forKey: Key.popupOnKeyPress) }
    }

    /// 键帽始终显示大写字母（默认 false）
    var keepLettersUppercase: Bool {
        get { bool(forKey: Key.keepLettersUppercase, default: false) }
        set { defaults.set(newValue, forKey: Key.keepLettersUppercase) }
    }

    /// 字母键滑动输入符号方向（默认向下）
    var swipeSymbolDirection: SwipeSymbolDirection {
        get {
            guard let raw = defaults.string(forKey: Key.swipeSymbolDirection),
                  let dir = SwipeSymbolDirection(rawValue: raw) else {
                return .down
            }
            return dir
        }
        set { defaults.set(newValue.rawValue, forKey: Key.swipeSymbolDirection) }
    }

    /// 长按延迟（毫秒，默认 300ms，范围 100...700）
    var longPressDelayMs: Int {
        get {
            let v = integer(forKey: Key.longPressDelayMs, default: 300)
            return min(700, max(100, v))
        }
        set {
            defaults.set(min(700, max(100, newValue)), forKey: Key.longPressDelayMs)
        }
    }

    /// 空格键左右滑动移动光标（默认 true）
    var spaceSwipeMoveCursor: Bool {
        get { bool(forKey: Key.spaceSwipeMoveCursor, default: true) }
        set { defaults.set(newValue, forKey: Key.spaceSwipeMoveCursor) }
    }

    /// 空格键长按行为（默认弹出方案选择）
    var spaceLongPressBehavior: SpaceLongPressBehavior {
        get {
            guard let raw = defaults.string(forKey: Key.spaceLongPressBehavior),
                  let beh = SpaceLongPressBehavior(rawValue: raw) else {
                return .showPicker
            }
            return beh
        }
        set { defaults.set(newValue.rawValue, forKey: Key.spaceLongPressBehavior) }
    }

    /// 全面屏底行显示中/英语言切换键（默认 true）
    var showLangSwitchKey: Bool {
        get { bool(forKey: Key.showLangSwitchKey, default: true) }
        set { defaults.set(newValue, forKey: Key.showLangSwitchKey) }
    }

    /// 将每行两端空白并入最边缘按键（默认 false）
    var expandKeypressArea: Bool {
        get { bool(forKey: Key.expandKeypressArea, default: false) }
        set { defaults.set(newValue, forKey: Key.expandKeypressArea) }
    }

    /// 按键振动反馈（默认 true）
    var hapticOnKeyPress: Bool {
        get { bool(forKey: Key.hapticOnKeyPress, default: true) }
        set { defaults.set(newValue, forKey: Key.hapticOnKeyPress) }
    }

    /// 连续删字/滑移光标每步振动（默认 false）
    var hapticOnRepeat: Bool {
        get { bool(forKey: Key.hapticOnRepeat, default: false) }
        set { defaults.set(newValue, forKey: Key.hapticOnRepeat) }
    }

    /// 按键音效（默认 true）
    var soundOnKeyPress: Bool {
        get { bool(forKey: Key.soundOnKeyPress, default: true) }
        set { defaults.set(newValue, forKey: Key.soundOnKeyPress) }
    }

    /// 关闭过渡动画（默认 false）
    var disableAnimation: Bool {
        get { bool(forKey: Key.disableAnimation, default: false) }
        set { defaults.set(newValue, forKey: Key.disableAnimation) }
    }

    /// 键盘外观模式（默认跟随系统）
    var themeAppearance: KeyboardThemeAppearance {
        get {
            guard let raw = defaults.string(forKey: Key.themeAppearance),
                  let mode = KeyboardThemeAppearance(rawValue: raw) else {
                return .system
            }
            return mode
        }
        set { defaults.set(newValue.rawValue, forKey: Key.themeAppearance) }
    }

    /// 键盘主题配色风格（默认原生无色）
    var themeStyle: KeyboardThemeStyle {
        get {
            guard let raw = defaults.string(forKey: Key.themeStyle),
                  let style = KeyboardThemeStyle(rawValue: raw) else {
                return .nativeNeutral
            }
            return style
        }
        set { defaults.set(newValue.rawValue, forKey: Key.themeStyle) }
    }

    /// 自定义主题种子色（ARGB，默认陶土色 #D97757）
    var themeCustomSeedARGB: UInt32 {
        get {
            guard let raw = defaults.string(forKey: Key.themeCustomSeed),
                  let parsed = Self.parseHexARGB(raw) else {
                return 0xFFD97757
            }
            return parsed
        }
        set {
            defaults.set(Self.formatHexRGB(newValue), forKey: Key.themeCustomSeed)
        }
    }

    static func parseHexARGB(_ hex: String) -> UInt32? {
        let trimmed = hex.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "#", with: "")
        guard trimmed.count == 6 || trimmed.count == 8, let val = UInt32(trimmed, radix: 16) else {
            return nil
        }
        return trimmed.count == 6 ? (0xFF000000 | val) : val
    }

    static func formatHexRGB(_ argb: UInt32) -> String {
        String(format: "#%06X", argb & 0x00FFFFFF)
    }

    /// 状态面板磁贴自定义排序（对齐安卓 ifboard_status_area/order）
    var statusAreaOrder: [String] {
        get { defaults.stringArray(forKey: Key.statusAreaOrder) ?? [] }
        set { defaults.set(newValue, forKey: Key.statusAreaOrder) }
    }

    // MARK: 剪贴板与同步配置

    /// 本地剪贴板历史记录开关（默认开启）
    var clipboardListening: Bool {
        get { bool(forKey: Key.clipboardListening, default: true) }
        set { defaults.set(newValue, forKey: Key.clipboardListening) }
    }

    /// 剪贴板跨设备同步总开关（默认关闭，对齐安卓）
    var clipSyncEnabled: Bool {
        get { bool(forKey: Key.clipSyncEnabled, default: false) }
        set { defaults.set(newValue, forKey: Key.clipSyncEnabled) }
    }

    /// 本机唯一设备号（形如 `is` + 10 位十六进制）
    var clipSyncDeviceId: String {
        if let existing = defaults.string(forKey: Key.clipSyncDeviceId), !existing.isEmpty {
            return existing
        }
        let generated = "is" + ClipSyncCrypto.hexLower(ClipSyncCrypto.randomBytes(5))
        defaults.set(generated, forKey: Key.clipSyncDeviceId)
        return generated
    }

    /// 上次局域网连上的电脑地址（host:port）
    var clipSyncLastPcAddr: String? {
        get { defaults.string(forKey: Key.clipSyncLastPcAddr) }
        set { defaults.set(newValue, forKey: Key.clipSyncLastPcAddr) }
    }

    /// 用户手动填写的电脑局域网地址（可选，host 或 host:port）
    var clipSyncManualPcAddr: String {
        get { defaults.string(forKey: Key.clipSyncManualPcAddr) ?? "" }
        set { defaults.set(newValue.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Key.clipSyncManualPcAddr) }
    }

    /// 最近从 WebDAV `peer-*.dat` 读到的电脑局域网地址缓存（`host:port` 列表）
    var clipSyncCachedPeerAddrs: [String] {
        get { defaults.stringArray(forKey: Key.clipSyncCachedPeerAddrs) ?? [] }
        set { defaults.set(Array(newValue.prefix(16)), forKey: Key.clipSyncCachedPeerAddrs) }
    }

    /// 上次从电脑收到的剪贴板条目 id（用于断线补发）
    var clipSyncLastPcClipId: String {
        get { defaults.string(forKey: Key.clipSyncLastPcClipId) ?? "" }
        set { defaults.set(newValue, forKey: Key.clipSyncLastPcClipId) }
    }

    /// 最近一次已同步或已应用的内容哈希，防止同一条剪贴板内容重复推送
    var clipSyncLastPushedHash: String {
        get { defaults.string(forKey: Key.clipSyncLastPushedHash) ?? "" }
        set { defaults.set(newValue, forKey: Key.clipSyncLastPushedHash) }
    }

    var clipSyncLastPeerFetchMs: Int64 {
        get { Int64(defaults.double(forKey: Key.clipSyncLastPeerFetchMs)) }
        set { defaults.set(Double(newValue), forKey: Key.clipSyncLastPeerFetchMs) }
    }

    var clipSyncLastAwayMarkMs: Int64 {
        get { Int64(defaults.double(forKey: Key.clipSyncLastAwayMarkMs)) }
        set { defaults.set(Double(newValue), forKey: Key.clipSyncLastAwayMarkMs) }
    }

    var clipSyncDavEtags: [String: String] {
        get { (defaults.dictionary(forKey: Key.clipSyncDavEtags) as? [String: String]) ?? [:] }
        set { defaults.set(newValue, forKey: Key.clipSyncDavEtags) }
    }

    var clipSyncCloudSeen: [String] {
        get { defaults.stringArray(forKey: Key.clipSyncCloudSeen) ?? [] }
        set { defaults.set(Array(newValue.suffix(256)), forKey: Key.clipSyncCloudSeen) }
    }

    /// WebDAV 服务器地址（默认 Koofr，对齐安卓 IfboardSync.DEFAULT_WEBDAV_URL）
    static let defaultWebDavURL = "https://app.koofr.net/dav/Koofr"
    static let jianguoyunWebDavURL = "https://dav.jianguoyun.com/dav/"

    var webDavUrl: String {
        get {
            let s = defaults.string(forKey: Key.webDavUrl)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return s.isEmpty ? Self.defaultWebDavURL : s
        }
        set {
            let trimmed = newValue.trimmingCharacters(in: .whitespacesAndNewlines)
            defaults.set(trimmed.isEmpty ? Self.defaultWebDavURL : trimmed, forKey: Key.webDavUrl)
        }
    }

    var webDavUser: String {
        get { defaults.string(forKey: Key.webDavUser) ?? "" }
        set { defaults.set(newValue.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Key.webDavUser) }
    }

    var webDavDir: String {
        get {
            let raw = defaults.string(forKey: Key.webDavDir)?.trimmingCharacters(in: CharacterSet(charactersIn: "/ ")) ?? ""
            return raw.isEmpty ? "Ifboard" : raw
        }
        set {
            let clean = newValue.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
            defaults.set(clean.isEmpty ? "Ifboard" : clean, forKey: Key.webDavDir)
        }
    }

    var oneDriveClientId: String {
        get { defaults.string(forKey: Key.oneDriveClientId) ?? "" }
        set { defaults.set(newValue.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Key.oneDriveClientId) }
    }

    var oneDriveClientIdUsed: String? {
        get { defaults.string(forKey: Key.oneDriveClientIdUsed) }
        set { defaults.set(newValue, forKey: Key.oneDriveClientIdUsed) }
    }

    var oneDriveAccount: String? {
        get { defaults.string(forKey: Key.oneDriveAccount) }
        set { defaults.set(newValue, forKey: Key.oneDriveAccount) }
    }

    // MARK: 词库与输入习惯同步状态

    /// 上次词库同步成功时间戳（毫秒，0 表示尚未同步）
    var dictSyncLastTimeMs: Int64 {
        get { Int64(defaults.double(forKey: Key.dictSyncLastTimeMs)) }
        set { defaults.set(Double(newValue), forKey: Key.dictSyncLastTimeMs) }
    }

    /// 上次词库同步结果摘要
    var dictSyncLastSummary: String {
        get { defaults.string(forKey: Key.dictSyncLastSummary) ?? "尚未同步" }
        set { defaults.set(newValue, forKey: Key.dictSyncLastSummary) }
    }

    /// 键盘空闲自动词库同步上次尝试时间（毫秒，用于 30 分钟限频）
    var dictSyncLastAutoAttemptMs: Int64 {
        get { Int64(defaults.double(forKey: Key.dictSyncLastAutoAttemptMs)) }
        set { defaults.set(Double(newValue), forKey: Key.dictSyncLastAutoAttemptMs) }
    }

    /// 缓存的本机 Rime `installation_id`
    var dictSyncInstallationId: String? {
        get { defaults.string(forKey: Key.dictSyncInstallationId) }
        set { defaults.set(newValue, forKey: Key.dictSyncInstallationId) }
    }

    /// 无 App Group 退回模式下的同步待办标记
    var dictSyncPendingInKeyboard: Bool {
        get { bool(forKey: Key.dictSyncPendingInKeyboard, default: false) }
        set { defaults.set(newValue, forKey: Key.dictSyncPendingInKeyboard) }
    }

    /// Rime 用户词库/短语更新代次号：主 App 同步完成后递增，键盘下次弹出时自动重载会话
    var rimeDataReloadToken: Int {
        get { integer(forKey: Key.rimeDataReloadToken, default: 0) }
        set { defaults.set(newValue, forKey: Key.rimeDataReloadToken) }
    }

    /// Rime 用户目录（存放 user.yaml、installation.yaml、*.userdb、sync/ 与同步的自定义短语）。
    /// - 有 App Group 时优先使用 App Group 共享目录（主 App 与键盘扩展共用同一份词库与学习词频）；
    ///   若旧版本已在本进程私有 Application Support/Rime 写入过用户数据，首次切换时自动无损迁移到 App Group。
    /// - 无 App Group（免费签名 / Sideloadly）时退回到本进程私有 Library/Application Support/Rime。
    func rimeUserDataDirectory() -> URL {
        let fm = FileManager.default
        let privateDir = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first?
            .appendingPathComponent("Rime", isDirectory: true)
        let groupDir = appGroupContainerURL?
            .appendingPathComponent("Library", isDirectory: true)
            .appendingPathComponent("Application Support", isDirectory: true)
            .appendingPathComponent("Rime", isDirectory: true)

        var candidates: [URL] = []
        if let groupDir {
            candidates.append(groupDir)
        }
        if let privateDir {
            candidates.append(privateDir)
        }
        candidates.append(
            URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true)
                .appendingPathComponent("Rime", isDirectory: true)
        )

        for url in candidates {
            do {
                try fm.createDirectory(at: url, withIntermediateDirectories: true)
                if fm.isWritableFile(atPath: url.path) {
                    if let groupDir, url == groupDir, let privateDir, privateDir != groupDir {
                        migrateLegacyRimeUserDataIfNeeded(from: privateDir, to: groupDir)
                    }
                    return url
                }
            } catch {
                continue
            }
        }
        return candidates.last!
    }

    /// 升级迁移：若 App Group Rime 目录中尚无用户词库/配置，将旧版私有目录中的用户数据无损复制过去（不覆盖已有文件）
    private func migrateLegacyRimeUserDataIfNeeded(from oldDir: URL, to newDir: URL) {
        let fm = FileManager.default
        guard fm.fileExists(atPath: oldDir.path) else { return }
        guard let entries = try? fm.contentsOfDirectory(atPath: oldDir.path), !entries.isEmpty else { return }
        let marker = newDir.appendingPathComponent(".migrated_from_private")
        if fm.fileExists(atPath: marker.path) { return }

        var copiedAny = false
        for name in entries {
            guard name != ".DS_Store" else { continue }
            let src = oldDir.appendingPathComponent(name)
            let dst = newDir.appendingPathComponent(name)
            guard !fm.fileExists(atPath: dst.path) else { continue }
            if (try? fm.copyItem(at: src, to: dst)) != nil {
                copiedAny = true
            }
        }
        if copiedAny || !entries.isEmpty {
            try? Data("ok".utf8).write(to: marker)
        }
    }
}
