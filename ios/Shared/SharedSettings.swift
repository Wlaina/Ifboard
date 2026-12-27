import Foundation
#if canImport(UIKit)
import UIKit
#endif

/// 方案分组（与安卓「输入方案」页一致）
enum RimeSchemaCategory: String, CaseIterable, Identifiable {
    case pinyin = "拼音"
    case doublePinyin = "双拼"
    case shape = "形码与笔画"
    case dialect = "注音与方言"

    var id: String { rawValue }
    var schemas: [RimeSchema] { RimeSchema.allCases.filter { $0.category == self } }
}

/// 方案对应的字母键盘
enum LetterBoard: Equatable {
    case full, t9, pinyin14, pinyin18, stroke, zhuyin, cangjie, wubi

    /// 几个字母合在一个键上：编码不是拼音本身，要借候选的拼音显示
    var mergesLetters: Bool { self == .t9 || self == .pinyin14 || self == .pinyin18 }
    /// 26 个字母各有一个键（分体键盘、滑行只认这种）
    var hasAllLetters: Bool { self == .full || self == .wubi }
}

/// 中文输入方案（默认全拼）
/// 全拼、双拼、九键共用的中文词库。两份都编译好随安装包带着，切换只是换引擎读的目录，学过的词不变
enum PinyinDict: String, CaseIterable, Identifiable {
    case ice, wanxiang

    var id: String { rawValue }

    var displayName: String { self == .wanxiang ? "万象拼音" : "雾凇拼音" }

    /// `RimeSharedData` 里盖在 `build` 上面的目录；雾凇就是 `build` 本身
    var overlay: String? { self == .wanxiang ? "build_wanxiang" : nil }
}

enum RimeSchema: String, CaseIterable, Identifiable {
    case rimeIce = "rime_ice"
    case t9
    case pinyin14 = "ifb_pinyin_14"
    case pinyin18 = "ifb_pinyin_18"
    case lunaPinyin = "luna_pinyin"
    case doublePinyinFlypy = "double_pinyin_flypy"
    case doublePinyin = "double_pinyin"
    case doublePinyinMspy = "double_pinyin_mspy"
    case doublePinyinSogou = "double_pinyin_sogou"
    case doublePinyinAbc = "double_pinyin_abc"
    case doublePinyinZiguang = "double_pinyin_ziguang"
    case doublePinyinJiajia = "double_pinyin_jiajia"
    case moqi = "ifb_moqi_xh"
    case wubi86
    case wubiPinyin = "wubi_pinyin"
    case cangjie5
    case quick5
    case stroke
    case bopomofo
    case jyutping = "jyut6ping3"

    var id: String { rawValue }

    var category: RimeSchemaCategory {
        switch self {
        case .rimeIce, .t9, .pinyin14, .pinyin18, .lunaPinyin: return .pinyin
        case .moqi, .wubi86, .wubiPinyin, .cangjie5, .quick5, .stroke: return .shape
        case .bopomofo, .jyutping: return .dialect
        default: return .doublePinyin
        }
    }

    var board: LetterBoard {
        switch self {
        case .t9: return .t9
        case .pinyin14: return .pinyin14
        case .pinyin18: return .pinyin18
        case .stroke: return .stroke
        case .bopomofo: return .zhuyin
        case .cangjie5, .quick5: return .cangjie
        case .wubi86, .wubiPinyin: return .wubi
        default: return .full
        }
    }

    /// 是否为双拼方案
    var isDoublePinyin: Bool { category == .doublePinyin }

    /// 是否支持中文滑行输入与邻键纠错（目前仅全拼和小鹤双拼有对应滑行/纠错字典）
    var supportsChineseGlideAndTypo: Bool {
        self == .rimeIce || self == .doublePinyinFlypy
    }

    /// 本来就出繁体字的方案：转简体要打开的那个引擎开关；其他方案为 nil
    var simplifyOption: String? {
        switch self {
        case .lunaPinyin, .bopomofo: return "zh_hans"
        case .cangjie5, .quick5, .jyutping: return "simplification"
        default: return nil
        }
    }

    /// 方案的 `speller/alphabet` 是否包含分号 `;`（微软 / 搜狗 / 紫光双拼均用 `;` 作为 `ing` 韵母键）
    var usesSemicolonInAlphabet: Bool {
        self == .doublePinyinMspy || self == .doublePinyinSogou || self == .doublePinyinZiguang
    }

    var displayName: String {
        switch self {
        case .rimeIce: return "全拼（\(statusLabel)）"
        case .doublePinyinAbc: return "智能 ABC 双拼"
        case .lunaPinyin: return "明月拼音（繁体）"
        default: return statusLabel
        }
    }

    var shortName: String {
        switch self {
        case .rimeIce: return "全拼"
        case .lunaPinyin: return "明月拼音"
        case .doublePinyin: return "自然码"
        case .doublePinyinAbc: return "智能ABC"
        case .doublePinyinJiajia: return "拼音加加"
        default: return statusLabel
        }
    }

    /// 状态面板磁贴与主 App 概览里显示的方案名称（对齐安卓 Rime status area）
    var statusLabel: String {
        switch self {
        case .rimeIce: return SharedSettings.shared.pinyinDict.displayName
        case .t9: return "中文九键"
        case .pinyin14: return "14 键拼音"
        case .pinyin18: return "18 键拼音"
        case .lunaPinyin: return "明月拼音"
        case .doublePinyinFlypy: return "小鹤双拼"
        case .doublePinyin: return "自然码双拼"
        case .doublePinyinMspy: return "微软双拼"
        case .doublePinyinSogou: return "搜狗双拼"
        case .doublePinyinAbc: return "智能 ABC 双拼"
        case .doublePinyinZiguang: return "紫光双拼"
        case .doublePinyinJiajia: return "拼音加加双拼"
        case .moqi: return "墨奇音形"
        case .wubi86: return "五笔 86"
        case .wubiPinyin: return "五笔拼音"
        case .cangjie5: return "仓颉五代"
        case .quick5: return "速成"
        case .stroke: return "五笔画"
        case .bopomofo: return "注音"
        case .jyutping: return "粤语拼音"
        }
    }

    /// 设置页简要说明
    var note: String {
        switch self {
        case .rimeIce: return "标准 26 键全拼，推荐大多数人使用；可以滑行输入，按错邻键会纠正"
        case .t9: return "九宫格大键，单手打字顺手；左边一列可以点选拼音"
        case .pinyin14: return "两个字母一个键，键更大、不容易按错"
        case .pinyin18: return "键比 26 键宽，重码比 14 键少"
        case .lunaPinyin: return "直接打繁体字的全拼"
        case .doublePinyinFlypy: return "用的人最多的双拼；可以滑行输入，按错邻键会纠正"
        case .doublePinyinMspy, .doublePinyinSogou, .doublePinyinZiguang:
            return "分号也是一个编码键：下滑或长按 L 键打出 ;"
        case .doublePinyin, .doublePinyinAbc, .doublePinyinJiajia:
            return "双拼"
        case .moqi: return "小鹤双拼加形码，打满四码自动上屏"
        case .wubi86: return "86 版五笔，先按 z 可以用拼音查编码"
        case .wubiPinyin: return "五笔和拼音混着打，候选后面提示五笔编码"
        case .cangjie5: return "按字形拆字，默认出繁体"
        case .quick5: return "只打仓颉的首码和尾码，默认出繁体"
        case .stroke: return "按横、竖、撇、点、折的笔顺打字，不会拼音也能用"
        case .bopomofo: return "大千键位，默认出繁体"
        case .jyutping: return "用粤语拼音打字，默认出繁体"
        }
    }

    /// 在「上次使用的双拼方案」与全拼之间切换（默认小鹤）
    func toggled(lastDoublePinyin: RimeSchema = .doublePinyinFlypy) -> RimeSchema {
        if self == .rimeIce {
            return lastDoublePinyin.isDoublePinyin ? lastDoublePinyin : .doublePinyinFlypy
        }
        return .rimeIce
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

/// 按键振动的手感（对齐安卓 HapticStyle）
enum HapticStyle: String, CaseIterable, Identifiable {
    case light, soft, crisp, solid

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .light: return "标准（默认）"
        case .soft: return "轻柔"
        case .crisp: return "清脆"
        case .solid: return "厚实"
        }
    }

    var impact: UIImpactFeedbackGenerator.FeedbackStyle {
        switch self {
        case .light: return .light
        case .soft: return .soft
        case .crisp: return .rigid
        case .solid: return .heavy
        }
    }
}

/// 盲打纠正的强度（对齐安卓 SmartTargetLevel）
enum SmartTargetLevel: String, CaseIterable, Identifiable {
    case off, standard, strong

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .off: return "关闭"
        case .standard: return "标准（默认）"
        case .strong: return "强"
        }
    }
}

/// 长按空格键行为（对齐安卓 SpaceLongPressBehavior，默认长按进入触控板移动光标）
enum SpaceLongPressBehavior: String, CaseIterable, Identifiable {
    case moveCursor = "move_cursor"
    case none
    case toggleAscii
    case showPicker

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .moveCursor: return "移动光标（默认）"
        case .none: return "无动作"
        case .toggleAscii: return "切换中 / 英文"
        case .showPicker: return "弹出方案选择"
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

    static let presets: [ThemeColorPreset] = [
        ThemeColorPreset(id: "terracotta", name: "陶土", argb: 0xFFD97757),
        ThemeColorPreset(id: "blue", name: "蔚蓝", argb: 0xFF769CDF),
        ThemeColorPreset(id: "green", name: "翠绿", argb: 0xFF4F9A65),
        ThemeColorPreset(id: "purple", name: "薰衣草", argb: 0xFF8B6FD6),
        ThemeColorPreset(id: "pink", name: "樱粉", argb: 0xFFD86C96),
        ThemeColorPreset(id: "amber", name: "琥珀", argb: 0xFFD4913B),
        ThemeColorPreset(id: "crimson", name: "绯红", argb: 0xFFD34A53),
        ThemeColorPreset(id: "coral", name: "珊瑚", argb: 0xFFE36B5B),
        ThemeColorPreset(id: "tangerine", name: "橘橙", argb: 0xFFE07E3E),
        ThemeColorPreset(id: "ochre", name: "姜黄", argb: 0xFFCFA23A),
        ThemeColorPreset(id: "olive", name: "橄榄", argb: 0xFF869E45),
        ThemeColorPreset(id: "mint", name: "薄荷", argb: 0xFF4AA88C),
        ThemeColorPreset(id: "teal", name: "青碧", argb: 0xFF39959E),
        ThemeColorPreset(id: "cyan", name: "天青", argb: 0xFF45A1C9),
        ThemeColorPreset(id: "cobalt", name: "钴蓝", argb: 0xFF4B75C9),
        ThemeColorPreset(id: "indigo", name: "靛蓝", argb: 0xFF5D65C8),
        ThemeColorPreset(id: "violet", name: "紫罗兰", argb: 0xFFA265D4),
        ThemeColorPreset(id: "magenta", name: "洋红", argb: 0xFFC95DA8),
        ThemeColorPreset(id: "rose", name: "玫瑰", argb: 0xFFD45B7A),
        ThemeColorPreset(id: "peach", name: "蜜桃", argb: 0xFFE58C77),
        ThemeColorPreset(id: "sage", name: "鼠尾草", argb: 0xFF6B8E78),
        ThemeColorPreset(id: "ocean", name: "深海", argb: 0xFF3D6F8E),
        ThemeColorPreset(id: "cocoa", name: "可可", argb: 0xFF9C715B),
        ThemeColorPreset(id: "slate", name: "石板", argb: 0xFF667788),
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

/// 单手模式状态（默认关闭；开启后键区缩窄至约 82% 靠左或靠右）
enum OneHandedMode: String, CaseIterable, Identifiable {
    case off
    case left
    case right

    var id: String { rawValue }

    var isEnabled: Bool { self != .off }

    var displayName: String {
        switch self {
        case .off: return "关闭"
        case .left: return "靠左"
        case .right: return "靠右"
        }
    }
}

/// 设置项中文说明（直接对齐安卓 SettingNotes.kt 原文）
enum SettingDescriptions {
    static let autoSpaceAfterPeriod = "小数、网址、邮箱和密码框里不会加"
    static let asciiPunct = "逗号、句号打成「,」「.」。和键盘面板里的「标点」是同一个开关"
    static let fullShape = "字母和标点打成全角。和键盘面板里的开关是同一个"
    static let traditionalization = "拼音、双拼默认出简体，打开后候选转成繁体；明月拼音、仓颉、速成、注音、粤语默认就是繁体，关掉后转成简体。键盘菜单里也能切换。"
    static let pinyinDict = "全拼、双拼和九键都用它，学过的词换了也在。万象词多，配上下面的语法模型打长句更准"
    static let emoji = "打字时候选里带上对应的表情。和键盘面板里的开关是同一个"
    static let searchSingleChar = "用部件拆字查词时，单字排在前面"

    static let englishAutoCorrect = "按空格时改正拼错的词，紧接着按退格撤销"
    static let englishAutoCapitalize = "句首自动大写"
    static let englishDoubleSpacePeriod = "连按两下空格输入句号"

    static let expandToolbarByDefault = "没打字时也显示翻译、剪贴板等按钮"
    static let translateShowScheme = "翻译框右边写着现在用的是哪家，如「谷歌翻译」"
    static let toolbarNumRowOnPassword = "输入密码时键盘顶部多一排数字"
    static let resetKeyboardOnFocusChange = "换输入框时从符号、表情页回到字母键盘"
    static let popupOnKeyPress = "按下时在上方放大显示这个字符"
    static let keepLettersUppercase = "只改键帽样子，打出来的大小写不变"
    static let swipeSymbolDirection = "在字母键上往这个方向滑一下，输入键帽上的符号或数字"
    static let longPressDelay = "按住多久算长按。太短容易误触"
    static let spaceSwipeMoveCursor = "没在打字时，在空格上左右划动"
    static let spaceLongPressBehavior = "选「移动光标」后，按住空格再滑动就能移动光标"
    static let showLangSwitchKey = "空格左边的切换键。长按后上下滑可以直接选输入方案"
    static let expandKeypressArea = "每行两端的空白也算最边上的键"

    static let hapticOnKeyPress = "按下按键时轻轻振动"
    static let hapticOnRepeat = "连续删除、移动光标时每一步都振"
    static let soundOnKeyPress = "按键时有声音"
    static let disableAnimation = "键盘和设置都不做过渡动画"
    static let themeStyle = "默认和 iPhone 自带键盘一样没有颜色；也可以用安卓版的蓝色，或自己挑一种"
    static let themeAppearance = "手机切换深浅色时，键盘主题一起换"
    static let clipboardSuggestion = "刚复制的内容显示在菜单栏，点一下粘贴"
    static let defaultEmojiSkinTone = "带肤色的表情默认使用哪种肤色"
    static let perfLogging = "记录每次按键花了多久，排查卡顿时再打开"
    static let glideTyping = "手指划过字母连成词，支持全拼、小鹤和英文"
    static let glideTypingTrail = "滑行时显示一条渐隐的线"
    static let glideDeleteWord = "滑错了按一次退格就全删掉。关掉就一个字母一个字母地删"
    static let glideLearn = "滑出来不对，删掉改成想要的词，下次同样滑就先出它"
    static let oneHandedMode = "键盘缩窄靠到一边，另一边有「换边」和「恢复」"
}

/// 主 App 与键盘扩展共用的配置与目录解析。
/// App Group 是可选的：使用免费账号 / Sideloadly 重签拿不到 group 容器时，
/// 会自动退回到各自容器的目录和 UserDefaults.standard，绝不崩溃。
final class SharedSettings {
    static let shared = SharedSettings()

    /// 自签重签后组名可能被改写：从描述文件里读实际授权的组名（见 SigningInfo）
    static let appGroupID = SigningInfo.resolvedAppGroupID

    private enum Key {
        static let schema = "ifboard.rime.schema_id"
        static let asciiMode = "ifboard.rime.ascii_mode"
        static let asciiPunct = "ifboard.rime.ascii_punct"
        static let fullShape = "ifboard.rime.full_shape"
        static let traditionalization = "ifboard.rime.traditionalization"
        static let emoji = "ifboard.rime.emoji"
        static let pinyinDict = "ifboard.rime.pinyin_dict"
        static let grammarWanted = "ifboard.rime.grammar_wanted"
        static let grammarProgress = "ifboard.rime.grammar_progress"
        static let searchSingleChar = "ifboard.rime.search_single_char"

        static let autoSpaceAfterPeriod = "ifboard.kb.auto_space_after_period"
        static let englishAutoCorrect = "ifboard.kb.gb_auto_correct"
        static let englishAutoCapitalize = "ifboard.kb.gb_auto_capitalize"
        static let englishDoubleSpacePeriod = "ifboard.kb.gb_double_space_period"

        static let expandToolbarByDefault = "ifboard.kb.expand_toolbar_by_default"
        static let translateShowScheme = "ifboard.translate.show_scheme"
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
        static let clipboardSuggestionEnabled = "ifboard.clip.suggestion_enabled"
        static let defaultEmojiSkinTone = "ifboard.emoji.default_skin_tone"
        static let recentEmojis = "ifboard.picker.recent_emoji"
        static let recentEmoticons = "ifboard.picker.recent_emoticon"
        static let recentSymbols = "ifboard.picker.recent_symbol"
        static let translateSourceLang = "ifboard.translate.src"
        static let translateTargetLang = "ifboard.translate.dst"
        static let perfLoggingEnabled = "ifboard.perf.logging_enabled"
        static let glideTyping = "ifboard.kb.glide_typing"
        static let glideTypingTrail = "ifboard.kb.glide_typing_trail"
        static let glideDeleteWord = "ifboard.kb.glide_delete_word"
        static let glideLearn = "ifboard.kb.glide_learn"
        static let oneHandedMode = "ifboard.kb.one_handed_mode"
        static let oneHandedLastSide = "ifboard.kb.one_handed_last_side"

        // 剪贴板与剪贴板同步
        static let clipboardListening = "ifboard.clip.listening"
        static let clipSyncEnabled = "ifboard.clip.sync_enabled"
        static let clipSyncDeviceId = "ifboard.clip.device_id"
        static let clipSyncLastPcAddr = "ifboard.clip.last_pc_addr"
        static let clipSyncManualPcAddr = "ifboard.clip.manual_pc_addr"
        static let clipSyncCachedPeerAddrs = "ifboard.clip.cached_peer_addrs"
        static let clipSyncLastPcClipId = "ifboard.clip.last_pc_clip_id"
        static let clipSyncLastPushedHash = "ifboard.clip.last_pushed_hash"
        static let clipRelayUrl = "ifboard.clip.relay_url"
        static let selfHostedRelayUrl = "ifboard.clip.self_hosted_url"
        static let clipLastClipTs = "ifboard.clip.last_clip_ts"
        static let clipDevApp = "ifboard.clip.dev_app"
        static let clipDevKb = "ifboard.clip.dev_kb"
        static let clipSyncLastPeerFetchMs = "ifboard.clip.last_peer_fetch_ms"
        static let clipLastPasteboardChangeCount = "ifboard.clip.last_pasteboard_change_count"
        static let clipLastSuggestedClipId = "ifboard.clip.last_suggested_clip_id"
        static let clipSyncLanFailMs = "ifboard.clip.lan_fail_ms"
        static let clipSyncPendingOutbox = "ifboard.clip.pending_outbox"
        static let clipSyncLastAwayMarkMs = "ifboard.clip.last_away_mark_ms"
        static let clipSyncDavEtags = "ifboard.clip.dav_etags"
        static let clipSyncCloudSeen = "ifboard.clip.cloud_seen"
        static let clipSyncPeersJSON = "ifboard.clip.peers_json"
        static let clipSyncCloudFileSeen = "ifboard.clip.cloud_file_seen"
        static let featureTransferEnabled = "ifboard.feature.transfer_enabled"
        /// 1.7.0 到 1.7.4 build 30 误把说明文字当成了存储名，键盘读不到；只用来接回旧值
        static let featureTransferMisnamed = "关闭后不收发文件，菜单里也不再显示"

        // 词库与输入习惯同步（Cloudflare 文件存储 / WebDAV）
        static let dictSyncLastTimeMs = "ifboard.dict.last_sync_ms"
        static let dictSyncLastSummary = "ifboard.dict.last_summary"
        static let dictSyncLastVia = "ifboard.dict.last_via"
        static let dictSyncLastBackupMs = "ifboard.dict.last_backup_ms"
        static let dictSyncLastAutoAttemptMs = "ifboard.dict.last_auto_attempt_ms"
        static let rimeLastSnapshotMs = "ifboard.dict.last_snapshot_ms"
        static let dictSyncInstallationId = "ifboard.dict.installation_id"
        static let dictSyncPendingInKeyboard = "ifboard.dict.pending_in_keyboard"
        static let dictSyncCfMigrated = "ifboard.dict.cf_migrated"
        static let rimeDataReloadToken = "ifboard.rime.reload_token"
        static let onboardingSyncCompleted = "ifboard.onboarding.sync_done"

        // WebDAV 中转配置（密码存 Keychain，不放 UserDefaults）
        static let webDavUrl = "ifboard.webdav.url"
        static let webDavUser = "ifboard.webdav.user"
        static let webDavDir = "ifboard.webdav.dir"

        // OneDrive 中转配置（refresh token 存 Keychain，不放 UserDefaults）
        static let oneDriveClientId = "ifboard.od.client_id"
        static let oneDriveClientIdUsed = "ifboard.od.cid_used"
        static let oneDriveAccount = "ifboard.od.account"
    }

    private struct HotCache {
        var autoSpaceAfterPeriod: Bool = false
        var englishAutoCorrect: Bool = true
        var englishAutoCapitalize: Bool = false
        var englishDoubleSpacePeriod: Bool = false
        var hapticOnKeyPress: Bool = true
        var hapticOnRepeat: Bool = false
        var soundOnKeyPress: Bool = true
        var disableAnimation: Bool = false
        var themeAppearance: KeyboardThemeAppearance = .system
        var themeStyle: KeyboardThemeStyle = .nativeNeutral
        var themeCustomSeedARGB: UInt32 = 0xFFD97757
        var perfLoggingEnabled: Bool = false
        var clipboardSuggestionEnabled: Bool = true
        var defaultEmojiSkinTone: EmojiSkinTone = .default
        var glideTyping: Bool = true
        var glideTypingTrail: Bool = true
        var oneHandedMode: OneHandedMode = .off
    }

    private let cacheLock = NSLock()
    private var hotCache = HotCache()
    private var cachedAppGroupAvailable: Bool = false
    private var cachedAppGroupContainerURL: URL?
    private var resolvedDefaults: UserDefaults = .standard

    private init() {
        _ = reverifyAppGroupAvailability()
        reloadHotCache()
    }

    /// 运行时设备形态判断（`UIDevice.current.userInterfaceIdiom == .pad`）
    static var isPadDevice: Bool {
        #if canImport(UIKit)
        return UIDevice.current.userInterfaceIdiom == .pad
        #else
        return false
        #endif
    }

    /// 原始系统返回的 App Group 容器路径（仅用于排查，不做可用性结论）
    var appGroupContainerURL: URL? {
        cacheLock.lock()
        let url = cachedAppGroupContainerURL
        cacheLock.unlock()
        return url
    }

    /// 经写入并回读验证通过的 App Group 容器目录；不可用时为 nil
    var verifiedAppGroupContainerURL: URL? {
        cacheLock.lock()
        let ok = cachedAppGroupAvailable
        let url = cachedAppGroupContainerURL
        cacheLock.unlock()
        return ok ? url : nil
    }

    /// App Group 是否真正可用（已写入共享容器并回读校验通过）
    var isAppGroupAvailable: Bool {
        cacheLock.lock()
        let ok = cachedAppGroupAvailable
        cacheLock.unlock()
        return ok
    }

    /// 实测 App Group 共享容器：向共享目录写入探针文件再回读比对，同时校验 suite UserDefaults 读写。
    /// 避免仅依赖 `containerURL != nil` 在自签/重签环境下出现假阳性。
    @discardableResult
    func reverifyAppGroupAvailability() -> Bool {
        let fm = FileManager.default
        guard let url = fm.containerURL(forSecurityApplicationGroupIdentifier: Self.appGroupID) else {
            applyAppGroupCheckResult(available: false, containerURL: nil)
            return false
        }

        let probeFile = url.appendingPathComponent(".ifboard_appgroup_probe_\(ProcessInfo.processInfo.processIdentifier)")
        let token = UUID().uuidString
        var containerOK = false
        do {
            try token.write(to: probeFile, atomically: true, encoding: .utf8)
            let readBack = try String(contentsOf: probeFile, encoding: .utf8)
            containerOK = (readBack == token)
            try? fm.removeItem(at: probeFile)
        } catch {
            containerOK = false
        }

        var suiteOK = false
        if containerOK, let suite = UserDefaults(suiteName: Self.appGroupID) {
            let probeKey = "ifboard.internal.appgroup_probe"
            suite.set(token, forKey: probeKey)
            suiteOK = (suite.string(forKey: probeKey) == token)
            suite.removeObject(forKey: probeKey)
        }

        let available = containerOK && suiteOK
        applyAppGroupCheckResult(available: available, containerURL: available ? url : nil)
        return available
    }

    private func applyAppGroupCheckResult(available: Bool, containerURL: URL?) {
        let suite: UserDefaults
        if available, let s = UserDefaults(suiteName: Self.appGroupID) {
            suite = s
        } else {
            suite = .standard
        }
        cacheLock.lock()
        cachedAppGroupAvailable = available
        cachedAppGroupContainerURL = containerURL
        resolvedDefaults = suite
        cacheLock.unlock()
        decideUnifiedColor(suite, appGroup: available)
    }

    /// 只在还没定过时写一次；要赶在别的设置写进去之前，所以跟着存储位置一起定
    private func decideUnifiedColor(_ d: UserDefaults, appGroup: Bool) {
        // 启动参数里带的不算存过
        let passed = d.volatileDomain(forName: UserDefaults.argumentDomain)
        let keys = Set(d.dictionaryRepresentation().keys).subtracting(passed.keys)
        guard !keys.contains(UnifiedColorRule.key) else { return }
        let shared = appGroup ? [:] : SettingsBridge.shared.sharedValues()
        d.set(UnifiedColorRule.initialValue(localKeys: keys, shared: shared), forKey: UnifiedColorRule.key)
    }

    var defaults: UserDefaults {
        cacheLock.lock()
        let d = resolvedDefaults
        cacheLock.unlock()
        return d
    }

    #if DEBUG
    /// 云端自动测试改设置用
    func debugSet(_ key: String, _ value: Any) { defaults.set(value, forKey: key) }
    /// 所有用户设置回到默认
    func debugReset() {
        for key in defaults.dictionaryRepresentation().keys where SettingsBridge.isBridged(key) {
            defaults.removeObject(forKey: key)
        }
    }
    #endif

    /// 键盘几何诊断记录（键盘写、主 App 读；有 App Group 时走共享容器，没有时经 SettingsBridge 钥匙串同步）
    static let keyboardLayoutDiagnosticsKey = "ifboard.diag.layout"
    var keyboardLayoutDiagnostics: [String] {
        get { defaults.stringArray(forKey: Self.keyboardLayoutDiagnosticsKey) ?? [] }
        set {
            if newValue.isEmpty {
                defaults.removeObject(forKey: Self.keyboardLayoutDiagnosticsKey)
            } else {
                defaults.set(newValue, forKey: Self.keyboardLayoutDiagnosticsKey)
            }
        }
    }

    /// 键盘至少弹出过一次（主 App 读不到系统键盘列表时，用它判断键盘是否已启用）
    static let keyboardSeenKey = "ifboard.kb.seen"
    var keyboardHasBeenSeen: Bool {
        get { defaults.bool(forKey: Self.keyboardSeenKey) }
        set { defaults.set(newValue, forKey: Self.keyboardSeenKey) }
    }

    /// 在 `viewWillAppear`、主 App 回到前台或「重载配置」时批量同步热路径内存缓存，
    /// 避免打字热路径每次按键同步访问 `UserDefaults` / `FileManager`。
    func reloadHotCache() {
        let d = defaults
        var next = HotCache()
        next.autoSpaceAfterPeriod = readBool(d, key: Key.autoSpaceAfterPeriod, default: false)
        next.englishAutoCorrect = readBool(d, key: Key.englishAutoCorrect, default: true)
        next.englishAutoCapitalize = readBool(d, key: Key.englishAutoCapitalize, default: false)
        next.englishDoubleSpacePeriod = readBool(d, key: Key.englishDoubleSpacePeriod, default: false)
        next.hapticOnKeyPress = readBool(d, key: Key.hapticOnKeyPress, default: true)
        next.hapticOnRepeat = readBool(d, key: Key.hapticOnRepeat, default: false)
        next.soundOnKeyPress = readBool(d, key: Key.soundOnKeyPress, default: true)
        next.disableAnimation = readBool(d, key: Key.disableAnimation, default: false)
        if let raw = d.string(forKey: Key.themeAppearance), let m = KeyboardThemeAppearance(rawValue: raw) {
            next.themeAppearance = m
        }
        if let raw = d.string(forKey: Key.themeStyle), let st = KeyboardThemeStyle(rawValue: raw) {
            next.themeStyle = st
        }
        if let raw = d.string(forKey: Key.themeCustomSeed), let parsed = Self.parseHexARGB(raw) {
            next.themeCustomSeedARGB = parsed
        }
        next.perfLoggingEnabled = readBool(d, key: Key.perfLoggingEnabled, default: false)
        next.clipboardSuggestionEnabled = readBool(d, key: Key.clipboardSuggestionEnabled, default: true)
        if let raw = d.string(forKey: Key.defaultEmojiSkinTone), let tone = EmojiSkinTone(rawValue: raw) {
            next.defaultEmojiSkinTone = tone
        }
        next.glideTyping = readBool(d, key: Key.glideTyping, default: !Self.isPadDevice)
        next.glideTypingTrail = readBool(d, key: Key.glideTypingTrail, default: true)
        if let raw = d.string(forKey: Key.oneHandedMode), let om = OneHandedMode(rawValue: raw) {
            next.oneHandedMode = om
        }
        cacheLock.lock()
        hotCache = next
        cacheLock.unlock()
    }

    private func readBool(_ d: UserDefaults, key: String, default defaultValue: Bool) -> Bool {
        guard d.object(forKey: key) != nil else { return defaultValue }
        return d.bool(forKey: key)
    }

    private func bool(forKey key: String, default defaultValue: Bool) -> Bool {
        readBool(defaults, key: key, default: defaultValue)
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
        set {
            // 换过来的方案留在长按菜单里，不然切走以后菜单里就没有它了；换走的不加回去——不在列表里就是用户关掉的
            if newValue != selectedSchema, !pickerSchemas.contains(newValue) {
                pickerSchemas += [newValue]
            }
            defaults.set(newValue.rawValue, forKey: Key.schema)
            if newValue.isDoublePinyin {
                lastDoublePinyinSchema = newValue
            }
        }
    }

    /// 上次使用的双拼方案（用于全拼 / 双拼快捷切换，默认小鹤双拼）
    var lastDoublePinyinSchema: RimeSchema {
        get {
            guard let raw = defaults.string(forKey: PolishSettingsKey.lastDoublePinyinSchema),
                  let schema = RimeSchema(rawValue: raw),
                  schema.isDoublePinyin else {
                return .doublePinyinFlypy
            }
            return schema
        }
        set {
            guard newValue.isDoublePinyin else { return }
            defaults.set(newValue.rawValue, forKey: PolishSettingsKey.lastDoublePinyinSchema)
        }
    }

    /// 长按中/英键（iPad 上的地球键位旁）、空格键时可选的中文方案（与安卓「启用的方案」对应）。
    /// 没设置过时是「全拼、九键、上次用的双拼」；用过的方案会自动加进来。钥匙串桥按 `ifboard.rime.` 前缀同步。
    var pickerSchemas: [RimeSchema] {
        get {
            if let raw = defaults.string(forKey: PolishSettingsKey.pickerSchemas) {
                let list = raw.split(separator: ",").compactMap { RimeSchema(rawValue: String($0)) }
                if !list.isEmpty { return RimeSchema.allCases.filter { list.contains($0) } }
            }
            return [.rimeIce, .t9, lastDoublePinyinSchema]
        }
        set {
            let list = RimeSchema.allCases.filter { newValue.contains($0) }
            guard !list.isEmpty else { return }
            defaults.set(list.map(\.rawValue).joined(separator: ","), forKey: PolishSettingsKey.pickerSchemas)
        }
    }

    /// 候选词后面显示拼音（与安卓「候选词后面显示拼音」对应，默认关）；关着时只藏纯拼音的注释，其他提示照常显示
    var candidateShowPinyin: Bool {
        get { defaults.object(forKey: PolishSettingsKey.candidateShowPinyin) as? Bool ?? false }
        set { defaults.set(newValue, forKey: PolishSettingsKey.candidateShowPinyin) }
    }

    /// 左右滑动选候选词
    var candidateSlideArea: CandidateSlideArea {
        get { defaults.string(forKey: PolishSettingsKey.candidateSlideArea).flatMap(CandidateSlideArea.init(rawValue:)) ?? .space }
        set { defaults.set(newValue.rawValue, forKey: PolishSettingsKey.candidateSlideArea) }
    }

    /// 候选词那一行往下滑
    var candidatePullAction: CandidatePullAction {
        get { defaults.string(forKey: PolishSettingsKey.candidatePullAction).flatMap(CandidatePullAction.init(rawValue:)) ?? .expand }
        set { defaults.set(newValue.rawValue, forKey: PolishSettingsKey.candidatePullAction) }
    }

    /// 成对符号自动补全
    var autoPairSymbols: Bool {
        get { defaults.object(forKey: PolishSettingsKey.autoPairSymbols) as? Bool ?? false }
        set { defaults.set(newValue, forKey: PolishSettingsKey.autoPairSymbols) }
    }

    /// 打拼音时大写键当分词键
    var capsSeparator: Bool {
        get { defaults.object(forKey: PolishSettingsKey.capsSeparator) as? Bool ?? true }
        set { defaults.set(newValue, forKey: PolishSettingsKey.capsSeparator) }
    }

    /// 面板返回键放在右边
    var panelBackRight: Bool {
        get { defaults.object(forKey: PolishSettingsKey.panelBackRight) as? Bool ?? false }
        set { defaults.set(newValue, forKey: PolishSettingsKey.panelBackRight) }
    }

    /// 记住上次用的数字键盘
    var rememberNumberPad: Bool {
        get { defaults.object(forKey: PolishSettingsKey.rememberNumberPad) as? Bool ?? true }
        set { defaults.set(newValue, forKey: PolishSettingsKey.rememberNumberPad) }
    }

    /// 上次在 ?123 里用的是不是九宫格数字（键盘自己记）
    var lastNumberPad: Bool {
        get { defaults.object(forKey: PolishSettingsKey.lastNumberPad) as? Bool ?? false }
        set { defaults.set(newValue, forKey: PolishSettingsKey.lastNumberPad) }
    }

    /// 翻译方式
    var translateSource: TranslateSource {
        get { defaults.string(forKey: PolishSettingsKey.translateSource).flatMap(TranslateSource.init(rawValue:)) ?? .auto }
        set { defaults.set(newValue.rawValue, forKey: PolishSettingsKey.translateSource) }
    }

    /// 自己的接口用哪一家
    var translateService: TranslateService {
        get { defaults.string(forKey: PolishSettingsKey.translateService).flatMap(TranslateService.init(rawValue:)) ?? .ai }
        set { defaults.set(newValue.rawValue, forKey: PolishSettingsKey.translateService) }
    }

    /// 翻译栏里的语言，逗号隔开；空着用默认的
    var translateLangs: String {
        get { defaults.string(forKey: PolishSettingsKey.translateLangs) ?? "" }
        set { defaults.set(newValue, forKey: PolishSettingsKey.translateLangs) }
    }

    /// AI 接口地址（密钥在钥匙串里）
    var aiUrl: String {
        get { defaults.string(forKey: PolishSettingsKey.aiUrl) ?? "" }
        set { defaults.set(newValue, forKey: PolishSettingsKey.aiUrl) }
    }

    /// AI 模型名
    var aiModel: String {
        get { defaults.string(forKey: PolishSettingsKey.aiModel) ?? "" }
        set { defaults.set(newValue, forKey: PolishSettingsKey.aiModel) }
    }

    /// AI 翻译的风格要求
    var translateAiStyle: String {
        get { defaults.string(forKey: PolishSettingsKey.translateAiStyle) ?? "" }
        set { defaults.set(newValue, forKey: PolishSettingsKey.translateAiStyle) }
    }

    /// DeepLX 地址；空着用官方接口
    var translateDeepLUrl: String {
        get { defaults.string(forKey: PolishSettingsKey.translateDeepLUrl) ?? "" }
        set { defaults.set(newValue, forKey: PolishSettingsKey.translateDeepLUrl) }
    }

    /// Azure 区域
    var translateAzureRegion: String {
        get { defaults.string(forKey: PolishSettingsKey.translateAzureRegion) ?? "" }
        set { defaults.set(newValue, forKey: PolishSettingsKey.translateAzureRegion) }
    }

    /// 百度翻译 APP ID
    var translateBaiduId: String {
        get { defaults.string(forKey: PolishSettingsKey.translateBaiduId) ?? "" }
        set { defaults.set(newValue, forKey: PolishSettingsKey.translateBaiduId) }
    }

    /// 盲打纠正
    var smartTarget: SmartTargetLevel {
        get { defaults.string(forKey: PolishSettingsKey.smartTarget).flatMap(SmartTargetLevel.init(rawValue:)) ?? .standard }
        set { defaults.set(newValue.rawValue, forKey: PolishSettingsKey.smartTarget) }
    }

    /// 振动手感
    var hapticStyle: HapticStyle {
        get { defaults.string(forKey: PolishSettingsKey.hapticStyle).flatMap(HapticStyle.init(rawValue:)) ?? .light }
        set { defaults.set(newValue.rawValue, forKey: PolishSettingsKey.hapticStyle) }
    }

    /// 字母大小
    var letterScalePercent: Int {
        get { min(130, max(70, defaults.object(forKey: PolishSettingsKey.letterScalePercent) as? Int ?? 100)) }
        set { defaults.set(newValue, forKey: PolishSettingsKey.letterScalePercent) }
    }

    /// 回车和 ?123 画成胶囊
    var appAccent: AppAccent {
        get { defaults.string(forKey: PolishSettingsKey.appAccent).flatMap(AppAccent.init) ?? .coral }
        set { defaults.set(newValue.rawValue, forKey: PolishSettingsKey.appAccent) }
    }

    /// 「自己调」的主色
    var appAccentCustomARGB: UInt32 {
        get { UInt32(truncatingIfNeeded: defaults.object(forKey: PolishSettingsKey.appAccentCustom) as? Int ?? 0xFFCC785C) }
        set { defaults.set(Int(newValue), forKey: PolishSettingsKey.appAccentCustom) }
    }

    /// 软件和键盘用同一个颜色。新装的开着，从旧版更新上来的关着，见 `decideUnifiedColor`
    var unifiedColor: Bool {
        get { defaults.object(forKey: PolishSettingsKey.unifiedColor) as? Bool ?? true }
        set { defaults.set(newValue, forKey: PolishSettingsKey.unifiedColor) }
    }

    /// 键盘实际用的配色；跟着主色时，自己挑的那套留着不用
    var effectiveThemeStyle: KeyboardThemeStyle { unifiedColor ? .custom : themeStyle }
    var effectiveSeedARGB: UInt32 { unifiedColor ? appAccent.seed : themeCustomSeedARGB }

    var accentOnKeyboard: Bool {
        get { defaults.object(forKey: PolishSettingsKey.accentOnKeyboard) as? Bool ?? true }
        set { defaults.set(newValue, forKey: PolishSettingsKey.accentOnKeyboard) }
    }

    var keyPillShape: Bool {
        get { defaults.object(forKey: PolishSettingsKey.keyPillShape) as? Bool ?? true }
        set { defaults.set(newValue, forKey: PolishSettingsKey.keyPillShape) }
    }

    /// 键盘两侧留白
    var keyboardSidePadding: Int {
        get { min(40, max(0, defaults.object(forKey: PolishSettingsKey.keyboardSidePadding) as? Int ?? 0)) }
        set { defaults.set(newValue, forKey: PolishSettingsKey.keyboardSidePadding) }
    }

    /// iPhone 横屏时左右分开
    var landscapeSplit: Bool {
        get { defaults.object(forKey: PolishSettingsKey.landscapeSplit) as? Bool ?? false }
        set { defaults.set(newValue, forKey: PolishSettingsKey.landscapeSplit) }
    }

    /// 横屏时中间空多宽
    var landscapeSplitGap: Int {
        get { min(38, max(16, defaults.object(forKey: PolishSettingsKey.landscapeSplitGap) as? Int ?? 30)) }
        set { defaults.set(newValue, forKey: PolishSettingsKey.landscapeSplitGap) }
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

    /// 这个方案现在出繁体吗。注音、仓颉这类本来就出繁体的方案单独记，不受拼音「简体转繁体」影响
    func outputsTraditional(_ schema: RimeSchema) -> Bool {
        schema.simplifyOption == nil ? rimeTraditionalization : !bool(forKey: "ifboard.rime.simplify_native", default: false)
    }

    func setOutputsTraditional(_ on: Bool, for schema: RimeSchema) {
        if schema.simplifyOption == nil {
            rimeTraditionalization = on
        } else {
            defaults.set(!on, forKey: "ifboard.rime.simplify_native")
        }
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

    var pinyinDict: PinyinDict {
        get { defaults.string(forKey: Key.pinyinDict).flatMap(PinyinDict.init(rawValue:)) ?? .ice }
        set { defaults.set(newValue.rawValue, forKey: Key.pinyinDict) }
    }

    /// 免费签名时 App 下的文件键盘看不到：App 里记下「要」或「不要」，键盘照着自己下载或删除
    var grammarWanted: Bool {
        get { bool(forKey: Key.grammarWanted, default: false) }
        set { defaults.set(newValue, forKey: Key.grammarWanted) }
    }

    /// 键盘那边做到哪一步了，写给 App 显示：空、「done」，或一句说明
    var grammarProgress: String {
        get { defaults.string(forKey: Key.grammarProgress) ?? "" }
        set { defaults.set(newValue, forKey: Key.grammarProgress) }
    }

    /// 辅码单字优先：false = 正常（正常 → 单字），true = 单字（单字 → 正常）；默认 false
    var rimeSearchSingleChar: Bool {
        get { bool(forKey: Key.searchSingleChar, default: false) }
        set { defaults.set(newValue, forKey: Key.searchSingleChar) }
    }

    // MARK: 自动空格与英文辅助（默认值严格对齐安卓 AppPrefs.kt）

    /// 「. ,」后自动加空格（热路径读内存缓存）
    var autoSpaceAfterPeriod: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.autoSpaceAfterPeriod
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.autoSpaceAfterPeriod = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.autoSpaceAfterPeriod)
        }
    }

    /// 仅英文：空格自动拼写纠错，退格撤销（默认 true）
    var englishAutoCorrect: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.englishAutoCorrect
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.englishAutoCorrect = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.englishAutoCorrect)
        }
    }

    /// 仅英文：句首自动大写（默认 false）
    var englishAutoCapitalize: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.englishAutoCapitalize
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.englishAutoCapitalize = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.englishAutoCapitalize)
        }
    }

    /// 仅英文：连按两下空格输入句号和空格（默认 false）
    var englishDoubleSpacePeriod: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.englishDoubleSpacePeriod
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.englishDoubleSpacePeriod = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.englishDoubleSpacePeriod)
        }
    }

    // MARK: 键盘行为与反馈（默认值严格对齐安卓 AppPrefs.kt）

    /// 空闲时默认展开上方工具栏（默认 true）
    var expandToolbarByDefault: Bool {
        get { bool(forKey: Key.expandToolbarByDefault, default: true) }
        set { defaults.set(newValue, forKey: Key.expandToolbarByDefault) }
    }

    /// 密码框在工具栏位置显示快捷数字行（默认 true）
    var translateShowScheme: Bool {
        get { bool(forKey: Key.translateShowScheme, default: true) }
        set { defaults.set(newValue, forKey: Key.translateShowScheme) }
    }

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

    /// 空格键长按行为（默认进入触控板移动光标）
    var spaceLongPressBehavior: SpaceLongPressBehavior {
        get {
            guard let raw = defaults.string(forKey: Key.spaceLongPressBehavior),
                  let beh = SpaceLongPressBehavior(rawValue: raw) else {
                return .moveCursor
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

    /// 按键振动反馈（默认 true，热路径读内存缓存）
    var hapticOnKeyPress: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.hapticOnKeyPress
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.hapticOnKeyPress = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.hapticOnKeyPress)
        }
    }

    /// 连续删字/滑移光标每步振动（默认 false）
    var hapticOnRepeat: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.hapticOnRepeat
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.hapticOnRepeat = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.hapticOnRepeat)
        }
    }

    /// 按键音效（默认 true）
    var soundOnKeyPress: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.soundOnKeyPress
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.soundOnKeyPress = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.soundOnKeyPress)
        }
    }

    /// 关闭过渡动画（默认 false）
    var disableAnimation: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.disableAnimation
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.disableAnimation = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.disableAnimation)
        }
    }

    /// 键盘外观模式（默认跟随系统）
    var themeAppearance: KeyboardThemeAppearance {
        get {
            cacheLock.lock()
            let v = hotCache.themeAppearance
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.themeAppearance = newValue
            cacheLock.unlock()
            defaults.set(newValue.rawValue, forKey: Key.themeAppearance)
        }
    }

    /// 键盘主题配色风格（默认原生无色）
    var themeStyle: KeyboardThemeStyle {
        get {
            cacheLock.lock()
            let v = hotCache.themeStyle
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.themeStyle = newValue
            cacheLock.unlock()
            defaults.set(newValue.rawValue, forKey: Key.themeStyle)
        }
    }

    /// 自定义主题种子色（ARGB，默认陶土色 #D97757）
    var themeCustomSeedARGB: UInt32 {
        get {
            cacheLock.lock()
            let v = hotCache.themeCustomSeedARGB
            cacheLock.unlock()
            return v
        }
        set {
            let opaque = newValue | 0xFF000000
            cacheLock.lock()
            hotCache.themeCustomSeedARGB = opaque
            cacheLock.unlock()
            defaults.set(Self.formatHexRGB(opaque), forKey: Key.themeCustomSeed)
        }
    }

    /// 性能日志开关（默认关闭）
    var perfLoggingEnabled: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.perfLoggingEnabled
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.perfLoggingEnabled = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.perfLoggingEnabled)
        }
    }

    /// 工具栏剪贴板快捷粘贴胶囊开关（默认开启）
    var clipboardSuggestionEnabled: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.clipboardSuggestionEnabled
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.clipboardSuggestionEnabled = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.clipboardSuggestionEnabled)
        }
    }

    /// 表情默认肤色（默认黄色）
    var defaultEmojiSkinTone: EmojiSkinTone {
        get {
            cacheLock.lock()
            let v = hotCache.defaultEmojiSkinTone
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.defaultEmojiSkinTone = newValue
            cacheLock.unlock()
            defaults.set(newValue.rawValue, forKey: Key.defaultEmojiSkinTone)
        }
    }

    /// 滑行输入总开关（默认开启，对齐安卓 AppPrefs.keyboard.glideTyping = true；热路径读内存缓存）
    var glideTyping: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.glideTyping
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.glideTyping = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.glideTyping)
        }
    }

    /// 滑行后第一下退格删掉整个词（默认开启）
    var glideDeleteWord: Bool {
        get { bool(forKey: Key.glideDeleteWord, default: true) }
        set { defaults.set(newValue, forKey: Key.glideDeleteWord) }
    }

    /// 记住滑错的词（默认开启）
    var glideLearn: Bool {
        get { bool(forKey: Key.glideLearn, default: true) }
        set { defaults.set(newValue, forKey: Key.glideLearn) }
    }

    /// 滑行输入拖尾开关（默认开启，对齐安卓 AppPrefs.keyboard.glideTypingTrail = true；热路径读内存缓存）
    var glideTypingTrail: Bool {
        get {
            cacheLock.lock()
            let v = hotCache.glideTypingTrail
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.glideTypingTrail = newValue
            cacheLock.unlock()
            defaults.set(newValue, forKey: Key.glideTypingTrail)
        }
    }

    /// 单手模式（默认关闭，热路径读内存缓存）
    var oneHandedMode: OneHandedMode {
        get {
            cacheLock.lock()
            let v = hotCache.oneHandedMode
            cacheLock.unlock()
            return v
        }
        set {
            cacheLock.lock()
            hotCache.oneHandedMode = newValue
            cacheLock.unlock()
            defaults.set(newValue.rawValue, forKey: Key.oneHandedMode)
            if newValue == .left || newValue == .right {
                defaults.set(newValue.rawValue, forKey: Key.oneHandedLastSide)
            }
        }
    }

    /// 上次使用的单手停靠侧（默认靠右，便于右手拇指）
    var oneHandedPreferredSide: OneHandedMode {
        if let raw = defaults.string(forKey: Key.oneHandedLastSide),
           let side = OneHandedMode(rawValue: raw),
           side == .left || side == .right {
            return side
        }
        return .right
    }

    /// HSB (0...1) 转不透明 ARGB
    static func argbFromHSB(h: Double, s: Double, b: Double) -> UInt32 {
        let hh = ((h.truncatingRemainder(dividingBy: 1.0)) + 1.0).truncatingRemainder(dividingBy: 1.0)
        let ss = min(1.0, max(0.0, s))
        let bb = min(1.0, max(0.0, b))
        let c = bb * ss
        let x = c * (1.0 - abs((hh * 6.0).truncatingRemainder(dividingBy: 2.0) - 1.0))
        let m = bb - c
        let (r1, g1, b1): (Double, Double, Double)
        switch hh * 6.0 {
        case 0..<1: (r1, g1, b1) = (c, x, 0)
        case 1..<2: (r1, g1, b1) = (x, c, 0)
        case 2..<3: (r1, g1, b1) = (0, c, x)
        case 3..<4: (r1, g1, b1) = (0, x, c)
        case 4..<5: (r1, g1, b1) = (x, 0, c)
        default:    (r1, g1, b1) = (c, 0, x)
        }
        let ri = UInt32(min(255, max(0, Int(((r1 + m) * 255.0).rounded()))))
        let gi = UInt32(min(255, max(0, Int(((g1 + m) * 255.0).rounded()))))
        let bi = UInt32(min(255, max(0, Int(((b1 + m) * 255.0).rounded()))))
        return 0xFF000000 | (ri << 16) | (gi << 8) | bi
    }

    /// ARGB 转 HSB (0...1)
    static func hsbFromARGB(_ argb: UInt32) -> (h: Double, s: Double, b: Double) {
        let r = Double((argb >> 16) & 0xFF) / 255.0
        let g = Double((argb >> 8) & 0xFF) / 255.0
        let b = Double(argb & 0xFF) / 255.0
        let maxV = max(r, max(g, b))
        let minV = min(r, min(g, b))
        let delta = maxV - minV
        var h: Double = 0
        if delta > 1e-6 {
            if maxV == r {
                h = ((g - b) / delta).truncatingRemainder(dividingBy: 6.0) / 6.0
            } else if maxV == g {
                h = ((b - r) / delta + 2.0) / 6.0
            } else {
                h = ((r - g) / delta + 4.0) / 6.0
            }
            if h < 0 { h += 1.0 }
        }
        let s = maxV > 1e-6 ? (delta / maxV) : 0
        return (h, s, maxV)
    }

    /// 表情 / 颜文字 / 符号最近使用记录（上限 32 项）
    var recentEmojis: [String] {
        get { defaults.stringArray(forKey: Key.recentEmojis) ?? [] }
        set { defaults.set(Array(newValue.prefix(32)), forKey: Key.recentEmojis) }
    }

    var recentEmoticons: [String] {
        get { defaults.stringArray(forKey: Key.recentEmoticons) ?? [] }
        set { defaults.set(Array(newValue.prefix(32)), forKey: Key.recentEmoticons) }
    }

    var recentSymbols: [String] {
        get { defaults.stringArray(forKey: Key.recentSymbols) ?? [] }
        set { defaults.set(Array(newValue.prefix(32)), forKey: Key.recentSymbols) }
    }

    var translateSourceLang: String {
        get { defaults.string(forKey: Key.translateSourceLang) ?? "zh-CN" }
        set { defaults.set(newValue, forKey: Key.translateSourceLang) }
    }

    var translateTargetLang: String {
        get { defaults.string(forKey: Key.translateTargetLang) ?? "en" }
        set { defaults.set(newValue, forKey: Key.translateTargetLang) }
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
        set {
            defaults.set(newValue, forKey: Key.clipboardListening)
            if !newValue {
                // 关掉剪贴板记录时立刻清掉磁盘里的文字待发条目，避免残留原文
                defaults.removeObject(forKey: Key.clipSyncPendingOutbox)
            }
        }
    }

    /// 剪贴板跨设备同步总开关（默认关闭，对齐安卓）
    var clipSyncEnabled: Bool {
        get { bool(forKey: Key.clipSyncEnabled, default: false) }
        set { defaults.set(newValue, forKey: Key.clipSyncEnabled) }
    }

    /// 文件传输总开关（默认开启，对齐安卓 Features.PREF_TRANSFER；关闭后不发也不收）
    var featureTransferEnabled: Bool {
        get { bool(forKey: Key.featureTransferEnabled, default: bool(forKey: Key.featureTransferMisnamed, default: true)) }
        set { defaults.set(newValue, forKey: Key.featureTransferEnabled) }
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
    /// Cloudflare 中转地址（自己部署的 cloudflare/relay），留空不用
    var clipRelayUrl: String {
        get { defaults.string(forKey: Key.clipRelayUrl) ?? "" }
        set { defaults.set(newValue.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Key.clipRelayUrl) }
    }

    /// 自建中继的完整地址（带访问密钥）。和 Cloudflare 的分开存，切回去时原来的还在
    var selfHostedRelayUrl: String {
        get { defaults.string(forKey: Key.selfHostedRelayUrl) ?? "" }
        set { defaults.set(newValue.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Key.selfHostedRelayUrl) }
    }

    /// 存下中转地址并换成对应的同步方式：带 `/ifboard/<密钥>` 的是自建，其余是 Cloudflare
    func selectRelay(_ url: String) {
        let selfHosted = SyncInvite.isSelfHosted(url)
        if selfHosted { selfHostedRelayUrl = url } else { clipRelayUrl = url }
        syncMethod = selfHosted ? .selfhosted : .cloudflare
    }

    /// 主 App 和键盘各有一个设备号（没有 App Group，UserDefaults 不互通）。各自把自己的写进经钥匙串同步的键，
    /// 这样中转补发时能认出「本机另一半」发出的内容，不当成别的设备的新内容再收一遍。
    func registerClipProcessDeviceId(isExtension: Bool) {
        let key = isExtension ? Key.clipDevKb : Key.clipDevApp
        let id = clipSyncDeviceId
        if defaults.string(forKey: key) != id { defaults.set(id, forKey: key) }
    }

    /// 对外代表这台 iPhone 的设备号：主 App 的号（键盘读经钥匙串同步过来的那份；主 App 还没打开过就用自己的）。
    /// 握手时作为 host 发给电脑，电脑把主 App 和键盘两条连接合并成一台设备显示，发文件也只发给这个号。
    var clipHostDeviceId: String {
        if let v = defaults.string(forKey: Key.clipDevApp), !v.isEmpty { return v }
        return clipSyncDeviceId
    }

    /// 本机（主 App + 键盘）用过的设备号
    var clipOwnDeviceIds: Set<String> {
        var ids: Set<String> = [clipSyncDeviceId]
        for k in [Key.clipDevApp, Key.clipDevKb] {
            if let v = defaults.string(forKey: k), !v.isEmpty { ids.insert(v) }
        }
        return ids
    }

    /// 本机剪贴板上最新一条的时间（本机复制或收到的）：中转补发的旧内容不能盖掉它
    var clipLastClipTs: Int64 {
        get { Int64(defaults.double(forKey: Key.clipLastClipTs)) }
        set { defaults.set(Double(newValue), forKey: Key.clipLastClipTs) }
    }

    var clipSyncLastPushedHash: String {
        get { defaults.string(forKey: Key.clipSyncLastPushedHash) ?? "" }
        set { defaults.set(newValue, forKey: Key.clipSyncLastPushedHash) }
    }

    /// 上次已读取过的系统剪贴板 changeCount。跨键盘进程保留，避免每次弹出键盘都重新读剪贴板（会触发 iOS「允许粘贴」弹窗）
    var clipLastPasteboardChangeCount: Int {
        get { defaults.object(forKey: Key.clipLastPasteboardChangeCount) as? Int ?? -1 }
        set { defaults.set(newValue, forKey: Key.clipLastPasteboardChangeCount) }
    }

    /// 已经在快捷粘贴条上提示过的剪贴板条目 id（同一条只提示一次，对齐安卓）
    var clipLastSuggestedClipId: String? {
        get { defaults.string(forKey: Key.clipLastSuggestedClipId) }
        set { defaults.set(newValue, forKey: Key.clipLastSuggestedClipId) }
    }

    /// 上次局域网全部连不上的时间；键盘弹出时在退避期内直接走云端，不再白等局域网超时
    var clipSyncLanFailMs: Int64 {
        get { Int64(defaults.double(forKey: Key.clipSyncLanFailMs)) }
        set { defaults.set(Double(newValue), forKey: Key.clipSyncLanFailMs) }
    }

    /// 键盘进程容易被系统回收：开启剪贴板记录时将 ≤ 64 KB 的文字待发条目暂存这里，送达/过期/关同步时删除
    var clipSyncPendingOutboxData: Data? {
        get { defaults.data(forKey: Key.clipSyncPendingOutbox) }
        set {
            if let newValue {
                defaults.set(newValue, forKey: Key.clipSyncPendingOutbox)
            } else {
                defaults.removeObject(forKey: Key.clipSyncPendingOutbox)
            }
        }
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

    /// 电脑下发的设备表 JSON（含本机与各设备改名后名称，离线时亦用于展示可发送目标）
    var clipSyncPeersJSON: String? {
        get { defaults.string(forKey: Key.clipSyncPeersJSON) }
        set { defaults.set(newValue, forKey: Key.clipSyncPeersJSON) }
    }

    /// OneDrive 已处理过的文件事件名集合（独立于剪贴板事件，避免剪贴板拉取吞掉待下载文件）
    var clipSyncCloudFileSeen: [String] {
        get { defaults.stringArray(forKey: Key.clipSyncCloudFileSeen) ?? [] }
        set { defaults.set(Array(newValue.suffix(256)), forKey: Key.clipSyncCloudFileSeen) }
    }

    /// 主 App 收到的文件保存目录：`Documents/`（配合 `UIFileSharingEnabled` 与 `LSSupportsOpeningDocumentsInPlace`，直接出现在「文件 → 我的 iPhone → Ifboard」）
    func receivedFilesDirectory() -> URL {
        let fm = FileManager.default
        let docs = fm.urls(for: .documentDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true).appendingPathComponent("IfboardReceived", isDirectory: true)
        try? fm.createDirectory(at: docs, withIntermediateDirectories: true)
        return docs
    }

    /// 断点续传与云端加解密临时目录（`Caches/xfer/`，不污染用户可见的 `Documents/`）
    func transferCacheDirectory() -> URL {
        let fm = FileManager.default
        let cache = fm.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true)
        let dir = cache.appendingPathComponent("xfer", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    /// App Group 跨进程待发送暂存目录（仅在 App Group 验证可用时非 nil）
    func sharedPendingTransfersDirectory() -> URL? {
        guard let root = verifiedAppGroupContainerURL else { return nil }
        let dir = root.appendingPathComponent("PendingTransfers", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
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

    /// 上次词库同步实际走的通道（"Cloudflare" / "网盘" / "备用网盘"）
    var dictSyncLastVia: String? {
        get { defaults.string(forKey: Key.dictSyncLastVia) }
        set { defaults.set(newValue, forKey: Key.dictSyncLastVia) }
    }

    /// 上次同步备用网盘的时间戳（毫秒，用于每 7 天顺带同步一次）
    var dictSyncLastBackupMs: Int64 {
        get { Int64(defaults.double(forKey: Key.dictSyncLastBackupMs)) }
        set { defaults.set(Double(newValue), forKey: Key.dictSyncLastBackupMs) }
    }

    /// 键盘上次在收起后导出词库快照的时间
    var rimeLastSnapshotMs: Int64 {
        get { Int64(defaults.double(forKey: Key.rimeLastSnapshotMs)) }
        set { defaults.set(Double(newValue), forKey: Key.rimeLastSnapshotMs) }
    }

    /// 首次安装引导里的同步设置向导是否已完成或跳过
    var onboardingSyncCompleted: Bool {
        get { bool(forKey: Key.onboardingSyncCompleted, default: false) }
        set { defaults.set(newValue, forKey: Key.onboardingSyncCompleted) }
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

    /// 首次改走 Cloudflare 文件存储时是否已把旧 WebDAV 数据合并迁移
    var dictSyncCfMigrated: Bool {
        get { bool(forKey: Key.dictSyncCfMigrated, default: false) }
        set { defaults.set(newValue, forKey: Key.dictSyncCfMigrated) }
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

// MARK: - 收尾打磨追加设置项（只追加，不修改既有设置项与行为）

/// 语言切换键点击行为（对齐安卓 LangSwitchBehavior）
enum LangSwitchKeyBehavior: String, CaseIterable, Identifiable {
    case toggleAscii = "toggle_ascii"
    case toggleSchema = "toggle_schema"
    case nextInputMethod = "next_ime"

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .toggleAscii: return "切换中 / 英文（默认）"
        case .toggleSchema: return "切换全拼 / 双拼"
        case .nextInputMethod: return "切换下一个系统输入法"
        }
    }
}

/// 字母键第 1 行数字副标显示位置（对齐安卓 PunctuationPosition）
enum PunctuationPosition: String, CaseIterable, Identifiable {
    case topRight = "top_right"
    case topRightAll = "top_right_all"
    case bottom = "bottom"
    case none = "none"

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .topRight: return "右上（只显示数字）"
        case .topRightAll: return "右上"
        case .bottom: return "底部（仅限竖屏）"
        case .none: return "无"
        }
    }
}

extension SettingDescriptions {
    static let flypyShowRawCode = "打字时显示按下的字母（ks jm），关掉就显示完整拼音（kong jian）"
    static let fuzzyZhChSh = "平翘舌不分"
    static let fuzzyEnEng = "前后鼻音不分"
    static let fuzzyInIng = "前后鼻音不分"
    static let keySwipeEnabled = "默认关闭。打开后，设置过的字母键滑动时执行对应动作（如复制、粘贴、撤销或输入自定义文字）；没设置的键照旧输入符号；关闭时会保留已设置好的动作"
    static let englishLayout = "ClearFlow 和 KASROZ 是为滑行输入重排的 5×6 字母布局，手指移动更少，但要重新熟悉键位；只影响英文键盘，中文仍用 QWERTY"
    static let clipboardItemTimeout = "粘贴提示显示多久"
    static let clipboardReturnAfterPaste = "从剪贴板粘贴后自动回到键盘"
    static let hapticOnKeyUp = "松开手指时再振一下"
    static let hapticIntensity = "拖动时会振一下，按手感调"
    static let langSwitchKeyBehavior = "点一下切换键时做什么"
    static let punctuationPosition = "隐藏以后，上下滑照样能打出数字和符号"
    static let keyCornerRadius = "选「自动」时跟着屏幕宽度变"
    static let keyboardHeightScale = "竖屏和横屏一起变"
    static let candidateShowPinyin = "九键等方案在候选词后面写上拼音"
    static let candidateSlideArea = "打字时按住往右滑，候选词跟着往后选，松手上屏；滑回起点左边就不选。选「整个键盘」时，开着滑行输入的字母上仍是滑行"
    static let candidatePullAction = "在候选词那一行往下滑；展开后往上滑收回去"
    static let autoPairSymbols = "打「（」自动补上「）」，光标停在中间；再打右半边会跳过去，刚补上就退格会一起删"
    static let capsSeparator = "全拼打字途中，大写键先当分词键用，把 xian 分成 xi an"
    static let panelBackRight = "剪贴板、表情等面板的返回键换到右边，右手更好按"
    static let rememberNumberPad = "上次用九宫格数字，下次按 ?123 就直接打开它"
    static let smartTarget = "点在两个键中间时，按前面的字母猜是哪个键"
    static let hapticStyle = "选的时候会振一下"
    static let letterScalePercent = "只改按键上的字，不改键盘高度"
    static let keyPillShape = "两头是圆的；关掉就和别的键一样的圆角"
    static let keyboardSidePadding = "键盘左右两侧的空白"
    static let landscapeSplit = "按键分到两边，拇指更好够。分开时不能滑行"
    static let landscapeSplitGap = "左右两半之间空出的宽度"
    static let hideUnsupportedEmojis = "不显示这台手机画不出来的表情"
    static let expandedCandidateGridSpan = "展开候选时每行放几个"
    static let keyBorder = "按键显示成独立的小块，关掉就没有底色"
    static let keyBorderStroke = "按键边缘加一圈细线"
    static let keyRippleEffect = "按下时出现水波纹"
    static let clipboardListening = "关掉后不再记录，相关按钮和同步一起收起"
    static let clipboardHistoryLimit = "最多留多少条，固定的不算"
    static let clipboardKeep = "过期的自动清理，固定的除外"
    static let featureTransferEnabled = "在手机和电脑之间互相发送文件与照片。关闭后不发也不收，相关入口会隐藏"
    static let featureSyncEnabled = "关掉后停止一切同步，相关按钮也会收起。填好的内容会留着"
    static let ipadTwoFingerCursor = "两根手指在键盘上一起滑，光标跟着走"
    static let accentScope = "设置界面用的颜色。键盘的颜色在下面的「键盘皮肤」里换"
    static let accentScopeAll = "设置界面和整块键盘都用它"
    static let unifiedColor = "打开：换主色，键盘跟着变。关掉：键盘用下面选的皮肤，也能选和 iPhone 自带键盘一样的无色"
    static let accentOnKeyboard = "菜单里打开的磁贴和开关用主色。自己挑了键盘颜色时不变"
    static let ipadNativeLayout = "退格在第一行末尾，回车在第二行末尾，两边都有大写键，右下角收起键盘。关掉就是放大的手机排法"
    static let ipadSplitKeyboard = "双手拿平板时用拇指打字。也可以在键盘上双指左右拉开，捏拢合回去"
    static let ipadSplitGap = "占整个键盘的比例"
    static let ipadGestureSensitivity = "打字时老是误触就选「低」，滑了没反应就选「高」"
    static let ipadGlideNote = "平板首次安装默认关闭滑行输入；分体状态下不启用滑行输入，合并键盘后生效"
    static let swipeTriggerDistance = "容易误触选「长」，觉得费力选「短」"
    static let glideStartSensitivity = "老是误触选「低」，滑了没反应选「高」"
    static let glideBlocksKeySwipe = "滑行输入进行中不会触发按键下滑动作，避免连滑时误执行复制、粘贴或清空"
    static let autoSyncIosNote = "iOS 后台不能保证准时运行：到点未触发时，会在下次打开键盘或主 App 时自动补同步一次（错过多个时间点也只补一次）"
}

private enum PolishSettingsKey {
    static let flypyShowRawCode = "ifboard.rime.flypy_show_raw_code"
    static let fuzzyZhChSh = "ifboard.rime.fuzzy_zh_ch_sh"
    static let fuzzyEnEng = "ifboard.rime.fuzzy_en_eng"
    static let fuzzyInIng = "ifboard.rime.fuzzy_in_ing"

    static let clipboardItemTimeoutSec = "ifboard.clip.suggestion_timeout_sec"
    static let clipboardReturnAfterPaste = "ifboard.clip.return_after_paste"

    static let hapticOnKeyUp = "ifboard.kb.haptic_on_keyup"
    static let hapticIntensity = "ifboard.kb.haptic_intensity"
    static let langSwitchKeyBehavior = "ifboard.kb.lang_switch_behavior"
    static let punctuationPosition = "ifboard.theme.punctuation_position"
    static let keyCornerRadiusOverride = "ifboard.theme.key_corner_radius"
    static let keyboardHeightScalePercent = "ifboard.kb.height_scale_percent"
    static let hideUnsupportedEmojis = "ifboard.emoji.hide_unsupported"
    static let expandedCandidateGridSpanPortrait = "ifboard.kb.expanded_grid_span_portrait"
    static let expandedCandidateGridSpanLandscape = "ifboard.kb.expanded_grid_span_landscape"
    static let keyBorder = "ifboard.theme.key_border"
    static let keyBorderStroke = "ifboard.theme.key_border_stroke"
    static let keyRippleEffect = "ifboard.theme.key_ripple_effect"
    static let lastPickerModeRaw = "ifboard.picker.last_mode"
    static let clipboardHistoryLimit = "ifboard.clip.history_limit"
    static let clipboardKeep = "ifboard.clip.keep"
    static let lastDoublePinyinSchema = "ifboard.rime.last_double_pinyin_schema"
    static let pickerSchemas = "ifboard.rime.picker_schemas"
    static let candidateShowPinyin = "ifboard.kb.candidate_show_pinyin"
    static let landscapeSplitGap = "ifboard.kb.landscape_split_gap"
    static let landscapeSplit = "ifboard.kb.landscape_split"
    static let keyboardSidePadding = "ifboard.kb.side_padding"
    static let keyPillShape = "ifboard.theme.key_pill"
    static let appAccent = "ifboard.theme.accent"
    static let appAccentCustom = "ifboard.theme.accent_custom"
    static let accentOnKeyboard = "ifboard.theme.accent_on_keyboard"
    static let unifiedColor = UnifiedColorRule.key
    static let ipadNativeLayout = "ifboard.ipad.native_layout"
    static let letterScalePercent = "ifboard.kb.letter_scale"
    static let hapticStyle = "ifboard.kb.haptic_style"
    static let smartTarget = "ifboard.kb.smart_target"
    static let translateBaiduId = "ifboard.translate.baidu_id"
    static let translateAzureRegion = "ifboard.translate.azure_region"
    static let translateDeepLUrl = "ifboard.translate.deepl_url"
    static let translateAiStyle = "ifboard.translate.ai_style"
    static let aiModel = "ifboard.translate.ai_model"
    static let aiUrl = "ifboard.translate.ai_url"
    static let translateLangs = "ifboard.translate.langs"
    static let translateService = "ifboard.translate.service"
    static let translateSource = "ifboard.translate.source"
    static let lastNumberPad = "ifboard.kb.last_number_pad"
    static let rememberNumberPad = "ifboard.kb.remember_number_pad"
    static let panelBackRight = "ifboard.kb.panel_back_right"
    static let capsSeparator = "ifboard.kb.caps_separator"
    static let autoPairSymbols = "ifboard.kb.auto_pair"
    static let candidatePullAction = "ifboard.kb.candidate_pull"
    static let candidateSlideArea = "ifboard.kb.candidate_slide"
    static let keySwipeEnabled = "ifboard.kb.key_swipe_enabled"
    static let keySwipeRestSilent = "ifboard.kb.key_swipe_rest_silent"
    static let keySwipeActions = "ifboard.kb.key_swipe_actions"
    static let englishLayout = "ifboard.kb.english_layout"

    // 第 4 批新增键（严格对齐三端共同规格）
    static let syncMethod = "ifb_sync_method"
    static let syncBackup = "ifb_sync_backup"
    static let featureSync = "ifb_feature_sync"
    static let autoSyncDaily = "ifb_auto_sync_daily"
    static let autoSyncMode = "ifb_auto_sync_mode"
    static let autoSyncIntervalMin = "ifb_auto_sync_interval_min"
    static let autoSyncTimes = "ifb_auto_sync_times"
    static let autoSyncWifiOnly = "ifb_auto_sync_wifi_only"
    static let backupPendingConflict = "ifb_backup_pending_conflict"

    static let ipadTwoFingerCursor = "ifboard.ipad.two_finger_cursor"
    static let ipadSplitKeyboard = "ifboard.ipad.split_keyboard"
    static let ipadSplitGapPercent = "ifboard.ipad.split_gap_percent"
    static let ipadGestureSensitivity = "ifboard.ipad.gesture_sensitivity"

    static let swipeTriggerDistance = "ifboard.kb.swipe_trigger_distance"
    static let glideStartSensitivity = "ifboard.kb.glide_start_sensitivity"

    static let enabledKeyboardLayouts = "ifboard.lang.enabled_layouts"
    static let activeKeyboardLayoutId = "ifboard.lang.active_layout_id"
    static let downloadedDictLanguages = "ifboard.lang.downloaded_dicts"
}

private final class PolishHotCacheBox {
    static let shared = PolishHotCacheBox()

    struct Values {
        var flypyShowRawCode: Bool = true
        var fuzzyZhChSh: Bool = false
        var fuzzyEnEng: Bool = true
        var fuzzyInIng: Bool = true
        var clipboardItemTimeoutSec: Int = 60
        var clipboardReturnAfterPaste: Bool = true
        var hapticOnKeyUp: Bool = false
        var hapticIntensity: Double = 0.75
        var langSwitchKeyBehavior: LangSwitchKeyBehavior = .toggleAscii
        var punctuationPosition: PunctuationPosition = .topRight
        var keyCornerRadiusOverride: Int = 0
        var keyboardHeightScalePercent: Int = 100
        var hideUnsupportedEmojis: Bool = true
        var expandedCandidateGridSpanPortrait: Int = 6
        var expandedCandidateGridSpanLandscape: Int = 8
        var keyBorder: Bool = true
        var keyBorderStroke: Bool = false
        var keyRippleEffect: Bool = true
        var lastPickerModeRaw: Int = 0
        var clipboardHistoryLimit: Int = 20
        var keySwipeEnabled: Bool = false
        var keySwipeRestSilent: Bool = false
        var keySwipeActionsRaw: String = ""
        var keySwipeBindings: [Character: KeySwipeBinding] = [:]
        var englishLayout: EnglishLayout = .qwerty
        var ipadTwoFingerCursor: Bool = true
        var ipadSplitKeyboard: Bool = false
        var ipadSplitGapPercent: Int = 26
        var ipadGestureSensitivity: TabletTwoFingerGestureEngine.Sensitivity = .standard
        var swipeTriggerDistance: SwipeTriggerDistance = .standard
        var glideStartSensitivity: GlideStartSensitivity = .standard
        var enabledKeyboardLayouts: [String] = []
        var activeKeyboardLayoutId: String = "en_qwerty"
    }

    let lock = NSLock()
    var loaded = false
    var values = Values()
}

extension SharedSettings {
    /// 批量刷新追加设置项的内存缓存（在 viewWillAppear / 主 App 回到前台 / 重载配置时调用）
    func reloadPolishHotCache() {
        let d = defaults
        var next = PolishHotCacheBox.Values()
        next.flypyShowRawCode = (d.object(forKey: PolishSettingsKey.flypyShowRawCode) != nil)
            ? d.bool(forKey: PolishSettingsKey.flypyShowRawCode) : true
        next.fuzzyZhChSh = (d.object(forKey: PolishSettingsKey.fuzzyZhChSh) != nil)
            ? d.bool(forKey: PolishSettingsKey.fuzzyZhChSh) : false
        next.fuzzyEnEng = (d.object(forKey: PolishSettingsKey.fuzzyEnEng) != nil)
            ? d.bool(forKey: PolishSettingsKey.fuzzyEnEng) : true
        next.fuzzyInIng = (d.object(forKey: PolishSettingsKey.fuzzyInIng) != nil)
            ? d.bool(forKey: PolishSettingsKey.fuzzyInIng) : true
        if d.object(forKey: PolishSettingsKey.clipboardItemTimeoutSec) != nil {
            next.clipboardItemTimeoutSec = d.integer(forKey: PolishSettingsKey.clipboardItemTimeoutSec)
        }
        next.clipboardReturnAfterPaste = (d.object(forKey: PolishSettingsKey.clipboardReturnAfterPaste) != nil)
            ? d.bool(forKey: PolishSettingsKey.clipboardReturnAfterPaste) : true
        next.hapticOnKeyUp = (d.object(forKey: PolishSettingsKey.hapticOnKeyUp) != nil)
            ? d.bool(forKey: PolishSettingsKey.hapticOnKeyUp) : false
        if d.object(forKey: PolishSettingsKey.hapticIntensity) != nil {
            next.hapticIntensity = min(1.0, max(0.2, d.double(forKey: PolishSettingsKey.hapticIntensity)))
        }
        if let raw = d.string(forKey: PolishSettingsKey.langSwitchKeyBehavior),
           let beh = LangSwitchKeyBehavior(rawValue: raw) {
            next.langSwitchKeyBehavior = beh
        }
        if let raw = d.string(forKey: PolishSettingsKey.punctuationPosition),
           let pos = PunctuationPosition(rawValue: raw) {
            next.punctuationPosition = pos
        }
        if d.object(forKey: PolishSettingsKey.keyCornerRadiusOverride) != nil {
            next.keyCornerRadiusOverride = min(22, max(-1, d.integer(forKey: PolishSettingsKey.keyCornerRadiusOverride)))
        }
        if d.object(forKey: PolishSettingsKey.keyboardHeightScalePercent) != nil {
            next.keyboardHeightScalePercent = min(115, max(85, d.integer(forKey: PolishSettingsKey.keyboardHeightScalePercent)))
        }
        next.hideUnsupportedEmojis = (d.object(forKey: PolishSettingsKey.hideUnsupportedEmojis) != nil)
            ? d.bool(forKey: PolishSettingsKey.hideUnsupportedEmojis) : true
        if d.object(forKey: PolishSettingsKey.expandedCandidateGridSpanPortrait) != nil {
            next.expandedCandidateGridSpanPortrait = min(12, max(4, d.integer(forKey: PolishSettingsKey.expandedCandidateGridSpanPortrait)))
        }
        if d.object(forKey: PolishSettingsKey.expandedCandidateGridSpanLandscape) != nil {
            next.expandedCandidateGridSpanLandscape = min(12, max(4, d.integer(forKey: PolishSettingsKey.expandedCandidateGridSpanLandscape)))
        }
        next.keyBorder = (d.object(forKey: PolishSettingsKey.keyBorder) != nil)
            ? d.bool(forKey: PolishSettingsKey.keyBorder) : true
        next.keyBorderStroke = (d.object(forKey: PolishSettingsKey.keyBorderStroke) != nil)
            ? d.bool(forKey: PolishSettingsKey.keyBorderStroke) : false
        next.keyRippleEffect = (d.object(forKey: PolishSettingsKey.keyRippleEffect) != nil)
            ? d.bool(forKey: PolishSettingsKey.keyRippleEffect) : true
        if d.object(forKey: PolishSettingsKey.lastPickerModeRaw) != nil {
            next.lastPickerModeRaw = min(2, max(0, d.integer(forKey: PolishSettingsKey.lastPickerModeRaw)))
        }
        if d.object(forKey: PolishSettingsKey.clipboardHistoryLimit) != nil {
            next.clipboardHistoryLimit = min(100, max(10, d.integer(forKey: PolishSettingsKey.clipboardHistoryLimit)))
        }
        next.keySwipeEnabled = (d.object(forKey: PolishSettingsKey.keySwipeEnabled) != nil)
            ? d.bool(forKey: PolishSettingsKey.keySwipeEnabled) : false
        next.keySwipeRestSilent = d.bool(forKey: PolishSettingsKey.keySwipeRestSilent)
        let rawSwipe = d.string(forKey: PolishSettingsKey.keySwipeActions) ?? ""
        next.keySwipeActionsRaw = rawSwipe
        next.keySwipeBindings = KeySwipeActions.parse(rawSwipe)
        if let rawLayout = d.string(forKey: PolishSettingsKey.englishLayout),
           let layout = EnglishLayout(rawValue: rawLayout) {
            next.englishLayout = layout
        }
        next.ipadTwoFingerCursor = (d.object(forKey: PolishSettingsKey.ipadTwoFingerCursor) != nil)
            ? d.bool(forKey: PolishSettingsKey.ipadTwoFingerCursor) : true
        next.ipadSplitKeyboard = (d.object(forKey: PolishSettingsKey.ipadSplitKeyboard) != nil)
            ? d.bool(forKey: PolishSettingsKey.ipadSplitKeyboard) : false
        if d.object(forKey: PolishSettingsKey.ipadSplitGapPercent) != nil {
            next.ipadSplitGapPercent = min(38, max(16, d.integer(forKey: PolishSettingsKey.ipadSplitGapPercent)))
        }
        if let rawSens = d.string(forKey: PolishSettingsKey.ipadGestureSensitivity),
           let sens = TabletTwoFingerGestureEngine.Sensitivity(rawValue: rawSens) {
            next.ipadGestureSensitivity = sens
        }
        if let rawDist = d.string(forKey: PolishSettingsKey.swipeTriggerDistance),
           let dist = SwipeTriggerDistance(rawValue: rawDist) {
            next.swipeTriggerDistance = dist
        }
        if let rawGlide = d.string(forKey: PolishSettingsKey.glideStartSensitivity),
           let gs = GlideStartSensitivity(rawValue: rawGlide) {
            next.glideStartSensitivity = gs
        }
        if let savedLayouts = d.stringArray(forKey: PolishSettingsKey.enabledKeyboardLayouts), !savedLayouts.isEmpty {
            next.enabledKeyboardLayouts = savedLayouts
        } else {
            let legacyId: String
            switch next.englishLayout {
            case .qwerty: legacyId = "en_qwerty"
            case .clearFlow: legacyId = "en_clearflow"
            case .kasroz: legacyId = "en_kasroz"
            }
            next.enabledKeyboardLayouts = [legacyId]
        }
        if let activeId = d.string(forKey: PolishSettingsKey.activeKeyboardLayoutId),
           next.enabledKeyboardLayouts.contains(activeId) {
            next.activeKeyboardLayoutId = activeId
        } else {
            next.activeKeyboardLayoutId = next.enabledKeyboardLayouts.first ?? "en_qwerty"
        }

        let box = PolishHotCacheBox.shared
        box.lock.lock()
        box.values = next
        box.loaded = true
        box.lock.unlock()
    }

    private func ensurePolishCacheLoaded() {
        let box = PolishHotCacheBox.shared
        box.lock.lock()
        let isLoaded = box.loaded
        box.lock.unlock()
        if !isLoaded {
            reloadPolishHotCache()
        }
    }

    /// 双拼显示原始字母（默认开；关掉后展开为完整全拼）
    var flypyShowRawCode: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.flypyShowRawCode
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.flypyShowRawCode = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.flypyShowRawCode)
        }
    }

    /// 模糊音：z = zh · c = ch · s = sh（默认关）
    var fuzzyZhChSh: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.fuzzyZhChSh
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.fuzzyZhChSh = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.fuzzyZhChSh)
        }
    }

    /// 模糊音：en = eng（默认开）
    var fuzzyEnEng: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.fuzzyEnEng
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.fuzzyEnEng = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.fuzzyEnEng)
        }
    }

    /// 模糊音：in = ing（默认开）
    var fuzzyInIng: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.fuzzyInIng
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.fuzzyInIng = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.fuzzyInIng)
        }
    }

    /// 当前模糊音选项汇总
    var fuzzyPinyinOptions: FuzzyPinyinOptions {
        FuzzyPinyinOptions(zhChSh: fuzzyZhChSh, enEng: fuzzyEnEng, inIng: fuzzyInIng)
    }

    /// 实际交给 Rime 引擎的预编译方案 ID（已组合模糊音与双拼原始显示设置）
    var resolvedRimeSchemaId: String {
        RimeSchemaVariant.resolveSchemaId(
            baseSchemaId: selectedSchema.rawValue,
            fuzzy: fuzzyPinyinOptions,
            flypyShowRawCode: flypyShowRawCode
        )
    }

    /// 剪贴板快捷粘贴胶囊超时（秒，默认 60；-1 表示永不自动隐藏）
    var clipboardItemTimeoutSec: Int {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.clipboardItemTimeoutSec
            box.lock.unlock()
            return v
        }
        set {
            let clamped = newValue < 0 ? -1 : min(600, max(5, newValue))
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.clipboardItemTimeoutSec = clamped
            box.lock.unlock()
            defaults.set(clamped, forKey: PolishSettingsKey.clipboardItemTimeoutSec)
        }
    }

    /// 剪贴板面板点击粘贴后自动返回字母键盘（默认开）
    var clipboardReturnAfterPaste: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.clipboardReturnAfterPaste
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.clipboardReturnAfterPaste = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.clipboardReturnAfterPaste)
        }
    }

    /// 松手时二次轻振（默认关）
    var hapticOnKeyUp: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.hapticOnKeyUp
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.hapticOnKeyUp = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.hapticOnKeyUp)
        }
    }

    /// 按键触感强度（0.2 ~ 1.0，默认 0.75）
    var hapticIntensity: Double {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.hapticIntensity
            box.lock.unlock()
            return v
        }
        set {
            let clamped = min(1.0, max(0.2, newValue))
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.hapticIntensity = clamped
            box.lock.unlock()
            defaults.set(clamped, forKey: PolishSettingsKey.hapticIntensity)
        }
    }

    /// 语言切换键点击行为（默认切换中/英）
    var langSwitchKeyBehavior: LangSwitchKeyBehavior {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.langSwitchKeyBehavior
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.langSwitchKeyBehavior = newValue
            box.lock.unlock()
            defaults.set(newValue.rawValue, forKey: PolishSettingsKey.langSwitchKeyBehavior)
        }
    }

    /// 字母第 1 行数字副标显示位置（默认右上角）
    var punctuationPosition: PunctuationPosition {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.punctuationPosition
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.punctuationPosition = newValue
            box.lock.unlock()
            defaults.set(newValue.rawValue, forKey: PolishSettingsKey.punctuationPosition)
        }
    }

    /// 按键圆角覆盖值（0 = 自动按屏幕宽度适配，4/6/8/12/22 等为固定圆角）
    var keyCornerRadiusOverride: Int {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.keyCornerRadiusOverride
            box.lock.unlock()
            return v
        }
        set {
            let clamped = min(22, max(-1, newValue))
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.keyCornerRadiusOverride = clamped
            box.lock.unlock()
            defaults.set(clamped, forKey: PolishSettingsKey.keyCornerRadiusOverride)
        }
    }

    /// 键盘高度缩放百分比（85 ~ 115，默认 100）
    var keyboardHeightScalePercent: Int {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.keyboardHeightScalePercent
            box.lock.unlock()
            return v
        }
        set {
            let clamped = min(115, max(85, newValue))
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.keyboardHeightScalePercent = clamped
            box.lock.unlock()
            defaults.set(clamped, forKey: PolishSettingsKey.keyboardHeightScalePercent)
        }
    }

    /// 隐藏当前系统不支持单字形渲染的 Emoji（默认开）
    var hideUnsupportedEmojis: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.hideUnsupportedEmojis
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.hideUnsupportedEmojis = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.hideUnsupportedEmojis)
        }
    }

    /// 展开多行候选词网格竖屏每行列数（默认 6，对齐安卓 `AppPrefs`，范围 4...12）
    var expandedCandidateGridSpanPortrait: Int {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.expandedCandidateGridSpanPortrait
            box.lock.unlock()
            return v
        }
        set {
            let clamped = min(12, max(4, newValue))
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.expandedCandidateGridSpanPortrait = clamped
            box.lock.unlock()
            defaults.set(clamped, forKey: PolishSettingsKey.expandedCandidateGridSpanPortrait)
        }
    }

    /// 展开多行候选词网格横屏每行列数（默认 8，对齐安卓 `AppPrefs`，范围 4...12）
    var expandedCandidateGridSpanLandscape: Int {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.expandedCandidateGridSpanLandscape
            box.lock.unlock()
            return v
        }
        set {
            let clamped = min(12, max(4, newValue))
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.expandedCandidateGridSpanLandscape = clamped
            box.lock.unlock()
            defaults.set(clamped, forKey: PolishSettingsKey.expandedCandidateGridSpanLandscape)
        }
    }

    /// 按键边框底色开关（默认开；关闭后隐藏字母/符号键独立底色，对齐安卓 `key_border`）
    var keyBorder: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.keyBorder
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.keyBorder = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.keyBorder)
        }
    }

    /// 按键边缘细描边（默认关，仅开启按键边框时生效，对齐安卓 `key_border_stroke`）
    var keyBorderStroke: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.keyBorderStroke
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.keyBorderStroke = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.keyBorderStroke)
        }
    }

    /// 按键水波纹动效开关（默认开，对齐安卓 `key_ripple_effect`）
    var keyRippleEffect: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.keyRippleEffect
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.keyRippleEffect = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.keyRippleEffect)
        }
    }

    /// 上次使用的表情/颜文字/符号子面板（0 = Emoji, 1 = 颜文字, 2 = 符号；对齐安卓 `lastPickerType`）
    var lastPickerModeRaw: Int {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.lastPickerModeRaw
            box.lock.unlock()
            return v
        }
        set {
            let clamped = min(2, max(0, newValue))
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.lastPickerModeRaw = clamped
            box.lock.unlock()
            defaults.set(clamped, forKey: PolishSettingsKey.lastPickerModeRaw)
        }
    }

    /// 未固定剪贴板历史上限（默认 20，范围 10...100，对齐安卓 `clipboard_limit`）
    var clipboardHistoryLimit: Int {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.clipboardHistoryLimit
            box.lock.unlock()
            return v
        }
        set {
            let clamped = min(100, max(10, newValue))
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.clipboardHistoryLimit = clamped
            box.lock.unlock()
            defaults.set(clamped, forKey: PolishSettingsKey.clipboardHistoryLimit)
        }
    }

    /// 剪贴板记录保留多久（没固定的文字和截图，默认 1 天，与安卓一致）
    var clipboardKeep: ClipboardKeep {
        get { defaults.string(forKey: PolishSettingsKey.clipboardKeep).flatMap(ClipboardKeep.init(rawValue:)) ?? .day1 }
        set { defaults.set(newValue.rawValue, forKey: PolishSettingsKey.clipboardKeep) }
    }

    /// 触摸习惯模型上次同步时的远端 `updatedAt` 时间戳（毫秒，用于判断三方合并）
    /// 自建中继按服务器和房间各记各的，换服务器才不会把那边学到的盖掉。
    private func touchModelRemoteKey(_ stateFile: String) -> String {
        let base = BackupPolicy.touchModelRemoteTsKey
        return stateFile.hasPrefix(BackupPolicy.selfHostedStatePrefix) ? "\(base).\(stateFile)" : base
    }

    func touchModelRemoteAt(_ stateFile: String) -> Int64 {
        Int64(defaults.double(forKey: touchModelRemoteKey(stateFile)))
    }

    func setTouchModelRemoteAt(_ ts: Int64, _ stateFile: String) {
        defaults.set(Double(ts), forKey: touchModelRemoteKey(stateFile))
    }

    /// 启用字母键下滑动作总开关（默认关闭；关闭时保留已设置的动作，字母键照旧输入符号）
    var keySwipeEnabled: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.keySwipeEnabled
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.keySwipeEnabled = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.keySwipeEnabled)
        }
    }

    /// 打开下滑动作后，没指定动作的键什么都不做，而不是照旧输入符号（默认关闭）
    var keySwipeRestSilent: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.keySwipeRestSilent
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.keySwipeRestSilent = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.keySwipeRestSilent)
        }
    }

    /// 字母键下滑动作原始配置文本（格式与安卓 `KeySwipeActions.serialize` 一致）
    var keySwipeActionsRaw: String {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.keySwipeActionsRaw
            box.lock.unlock()
            return v
        }
        set {
            let parsed = KeySwipeActions.parse(newValue)
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.keySwipeActionsRaw = newValue
            box.values.keySwipeBindings = parsed
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.keySwipeActions)
        }
    }

    /// 已设置的字母键下滑动作映射（不受总开关影响；供设置页读写和键盘读取）
    var keySwipeBindings: [Character: KeySwipeBinding] {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.keySwipeBindings
            box.lock.unlock()
            return v
        }
        set {
            let serialized = KeySwipeActions.serialize(newValue)
            let normalized = KeySwipeActions.parse(serialized)
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.keySwipeActionsRaw = serialized
            box.values.keySwipeBindings = normalized
            box.lock.unlock()
            defaults.set(serialized, forKey: PolishSettingsKey.keySwipeActions)
        }
    }

    /// 英文键盘布局（QWERTY / ClearFlow / KASROZ；默认 QWERTY，仅影响英文模式）
    var englishLayout: EnglishLayout {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.englishLayout
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.englishLayout = newValue
            box.lock.unlock()
            defaults.set(newValue.rawValue, forKey: PolishSettingsKey.englishLayout)
        }
    }

    // MARK: - 1.6 第四批新增设置（同步方式、总开关、自动同步、iPad、下滑防误触、多布局）

    /// 「同步」总开关（规格 B1，存储键 `ifb_feature_sync`，默认开）
    var featureSyncEnabled: Bool {
        get {
            guard defaults.object(forKey: PolishSettingsKey.featureSync) != nil else { return true }
            return defaults.bool(forKey: PolishSettingsKey.featureSync)
        }
        set {
            defaults.set(newValue, forKey: PolishSettingsKey.featureSync)
        }
    }

    /// 主同步方式五选一（规格 A1，存储键 `ifb_sync_method`；老用户按现状自动推断，不覆盖已有配置）
    var syncMethod: SyncMethod {
        get {
            if let raw = defaults.string(forKey: PolishSettingsKey.syncMethod),
               let m = SyncMethod(rawValue: raw) {
                return m
            }
            let hasRelay = !clipRelayUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                && (PairingKeychain.shared.loadPairingSecret() != nil)
            let hasDav = !webDavUser.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                && !(PairingKeychain.shared.loadString(for: .webDavPassword) ?? "").isEmpty
            let hasOd = !(PairingKeychain.shared.loadString(for: .oneDriveRefreshToken) ?? "").isEmpty
            return SyncMethod.inferLegacy(
                hasRelayAndPaired: hasRelay,
                hasWebDav: hasDav,
                hasOneDrive: hasOd
            )
        }
        set {
            defaults.set(newValue.rawValue, forKey: PolishSettingsKey.syncMethod)
            // 主备冲突时自动清理备用选择（不删底层凭证，只改选择键）
            let normalizedBackup = syncBackup.normalized(for: newValue)
            if normalizedBackup != syncBackup {
                defaults.set(normalizedBackup.rawValue, forKey: PolishSettingsKey.syncBackup)
            }
        }
    }

    /// 备用同步方式（规格 A7，存储键 `ifb_sync_backup`）
    var syncBackup: SyncBackupMethod {
        get {
            let primary = syncMethod
            if let raw = defaults.string(forKey: PolishSettingsKey.syncBackup),
               let b = SyncBackupMethod(rawValue: raw) {
                return b.normalized(for: primary)
            }
            // 兼容第三批老用户：主同步为 Cloudflare 且已配 WebDAV 时默认识别为备用 WebDAV
            if primary == .cloudflare {
                let hasDav = !webDavUser.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    && !(PairingKeychain.shared.loadString(for: .webDavPassword) ?? "").isEmpty
                if hasDav { return .webdav }
            }
            return .none
        }
        set {
            let normalized = newValue.normalized(for: syncMethod)
            defaults.set(normalized.rawValue, forKey: PolishSettingsKey.syncBackup)
        }
    }

    /// 自动同步开关（规格 C，存储键 `ifb_auto_sync_daily`，默认开）
    var autoSyncEnabled: Bool {
        get {
            guard defaults.object(forKey: PolishSettingsKey.autoSyncDaily) != nil else { return true }
            return defaults.bool(forKey: PolishSettingsKey.autoSyncDaily)
        }
        set {
            defaults.set(newValue, forKey: PolishSettingsKey.autoSyncDaily)
        }
    }

    /// 自动同步模式（规格 C，`interval` / `times`，默认 `interval`）
    var autoSyncMode: AutoSyncMode {
        get {
            if let raw = defaults.string(forKey: PolishSettingsKey.autoSyncMode),
               let m = AutoSyncMode(rawValue: raw) {
                return m
            }
            return .interval
        }
        set {
            defaults.set(newValue.rawValue, forKey: PolishSettingsKey.autoSyncMode)
        }
    }

    /// 自动同步间隔分钟数（规格 C，默认 1440）
    var autoSyncIntervalMin: Int {
        get {
            guard defaults.object(forKey: PolishSettingsKey.autoSyncIntervalMin) != nil else {
                return AutoSyncScheduleConfig.defaultIntervalMin
            }
            return AutoSyncScheduleConfig.sanitizeInterval(defaults.integer(forKey: PolishSettingsKey.autoSyncIntervalMin))
        }
        set {
            defaults.set(AutoSyncScheduleConfig.sanitizeInterval(newValue), forKey: PolishSettingsKey.autoSyncIntervalMin)
        }
    }

    /// 自动同步固定时间列表（规格 C，`HH:mm` 逗号隔开，1~6 个）
    var autoSyncTimesRaw: String {
        get {
            defaults.string(forKey: PolishSettingsKey.autoSyncTimes) ?? "09:00,21:00"
        }
        set {
            let parsed = AutoSyncScheduleConfig.parseTimes(newValue)
            defaults.set(AutoSyncScheduleConfig.formatTimes(parsed), forKey: PolishSettingsKey.autoSyncTimes)
        }
    }

    /// 只在 Wi-Fi 下自动同步（规格 C，默认关）
    var autoSyncWifiOnly: Bool {
        get {
            guard defaults.object(forKey: PolishSettingsKey.autoSyncWifiOnly) != nil else { return false }
            return defaults.bool(forKey: PolishSettingsKey.autoSyncWifiOnly)
        }
        set {
            defaults.set(newValue, forKey: PolishSettingsKey.autoSyncWifiOnly)
        }
    }

    /// 汇总的自动同步计划配置
    var autoSyncScheduleConfig: AutoSyncScheduleConfig {
        AutoSyncScheduleConfig(
            enabled: autoSyncEnabled,
            mode: autoSyncMode,
            intervalMin: autoSyncIntervalMin,
            timesRaw: autoSyncTimesRaw,
            wifiOnly: autoSyncWifiOnly
        )
    }

    /// 导入备份后待首次同步前询问「以备份为准 / 以云端为准（推荐）」（规格 D）
    var backupPendingSyncConflict: Bool {
        get { defaults.bool(forKey: PolishSettingsKey.backupPendingConflict) }
        set { defaults.set(newValue, forKey: PolishSettingsKey.backupPendingConflict) }
    }

    /// 导入备份后清空本机同步进度记录（不触碰本机设备号、配对密钥与账号凭证）
    func clearSyncProgressForBackupImport() {
        dictSyncLastTimeMs = 0
        dictSyncLastBackupMs = 0
        dictSyncLastAutoAttemptMs = 0
        dictSyncLastSummary = "已导入备份，等待首次同步确认"
        clipSyncLastPcClipId = ""
        clipSyncDavEtags = [:]
        clipSyncCloudSeen = []
        clipSyncCloudFileSeen = []
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix(BackupPolicy.touchModelRemoteTsKey) {
            defaults.removeObject(forKey: key)
        }
        backupPendingSyncConflict = true

        let rimeDir = rimeUserDataDirectory()
        for name in ["ifboard_settings_sync.json", "ifboard_settings_sync_cf.json", "ifboard_settings_sync_od.json"] {
            try? FileManager.default.removeItem(at: rimeDir.appendingPathComponent(name))
        }
        let all = (try? FileManager.default.contentsOfDirectory(at: rimeDir, includingPropertiesForKeys: nil)) ?? []
        for url in all where url.lastPathComponent.hasPrefix(BackupPolicy.selfHostedStatePrefix) {
            try? FileManager.default.removeItem(at: url)
        }
    }

    /// iPad：双指移动光标开关（默认开）
    var ipadTwoFingerCursorEnabled: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.ipadTwoFingerCursor
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.ipadTwoFingerCursor = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.ipadTwoFingerCursor)
        }
    }

    /// iPad：左右分体键盘开关（默认关）
    var ipadSplitKeyboardEnabled: Bool {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.ipadSplitKeyboard
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.ipadSplitKeyboard = newValue
            box.lock.unlock()
            defaults.set(newValue, forKey: PolishSettingsKey.ipadSplitKeyboard)
        }
    }

    /// iPad：退格在第一行末尾、回车在第二行末尾、底行右边能收起键盘，和系统键盘一样（默认开）；关了就是放大的手机排法
    var ipadNativeLayout: Bool {
        get { defaults.object(forKey: PolishSettingsKey.ipadNativeLayout) as? Bool ?? true }
        set { defaults.set(newValue, forKey: PolishSettingsKey.ipadNativeLayout) }
    }

    /// iPad：分体中间空白宽度百分比（16~38，默认 26）
    var ipadSplitGapPercent: Int {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.ipadSplitGapPercent
            box.lock.unlock()
            return v
        }
        set {
            let clamped = min(38, max(16, newValue))
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.ipadSplitGapPercent = clamped
            box.lock.unlock()
            defaults.set(clamped, forKey: PolishSettingsKey.ipadSplitGapPercent)
        }
    }

    /// iPad：双指手势灵敏度（低 / 标准 / 高）
    var ipadGestureSensitivity: TabletTwoFingerGestureEngine.Sensitivity {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.ipadGestureSensitivity
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.ipadGestureSensitivity = newValue
            box.lock.unlock()
            defaults.set(newValue.rawValue, forKey: PolishSettingsKey.ipadGestureSensitivity)
        }
    }

    /// 下滑触发距离（短 / 标准 / 长）
    var swipeTriggerDistance: SwipeTriggerDistance {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.swipeTriggerDistance
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.swipeTriggerDistance = newValue
            box.lock.unlock()
            defaults.set(newValue.rawValue, forKey: PolishSettingsKey.swipeTriggerDistance)
        }
    }

    /// 滑行启动灵敏度（低 / 标准 / 高）
    var glideStartSensitivity: GlideStartSensitivity {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.glideStartSensitivity
            box.lock.unlock()
            return v
        }
        set {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.glideStartSensitivity = newValue
            box.lock.unlock()
            defaults.set(newValue.rawValue, forKey: PolishSettingsKey.glideStartSensitivity)
        }
    }

    /// 已启用的多语言/英文布局 ID 列表（有序，至少保留 1 项）
    var enabledKeyboardLayouts: [String] {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.enabledKeyboardLayouts
            box.lock.unlock()
            return v.isEmpty ? ["en_qwerty"] : v
        }
        set {
            var deduped: [String] = []
            for item in newValue where !item.isEmpty && !deduped.contains(item) {
                deduped.append(item)
            }
            if deduped.isEmpty { deduped = ["en_qwerty"] }
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            var resetActiveId: String?
            box.lock.lock()
            box.values.enabledKeyboardLayouts = deduped
            if !deduped.contains(box.values.activeKeyboardLayoutId) {
                box.values.activeKeyboardLayoutId = deduped[0]
                resetActiveId = deduped[0]
            }
            box.lock.unlock()
            if let resetActiveId {
                defaults.set(resetActiveId, forKey: PolishSettingsKey.activeKeyboardLayoutId)
            }
            defaults.set(deduped, forKey: PolishSettingsKey.enabledKeyboardLayouts)
        }
    }

    /// 当前英文/外语模式选中的布局 ID
    var activeKeyboardLayoutId: String {
        get {
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            let v = box.values.activeKeyboardLayoutId
            box.lock.unlock()
            return v
        }
        set {
            let valid = newValue.isEmpty ? "en_qwerty" : newValue
            ensurePolishCacheLoaded()
            let box = PolishHotCacheBox.shared
            box.lock.lock()
            box.values.activeKeyboardLayoutId = valid
            box.lock.unlock()
            defaults.set(valid, forKey: PolishSettingsKey.activeKeyboardLayoutId)
        }
    }

    /// 已下载的外语词典语言代码列表（如 `["hu", "de", "fr"]`）
    var downloadedDictLanguages: [String] {
        get { defaults.stringArray(forKey: PolishSettingsKey.downloadedDictLanguages) ?? [] }
        set {
            let clean = Array(Set(newValue.map { $0.lowercased() }.filter { !$0.isEmpty })).sorted()
            defaults.set(clean, forKey: PolishSettingsKey.downloadedDictLanguages)
        }
    }

    /// 按需下载的语言词典目录（优先 App Group 共享目录；无 App Group 时返回 nil）
    func sharedLanguageDictDirectory() -> URL? {
        guard let root = verifiedAppGroupContainerURL else { return nil }
        let dir = root
            .appendingPathComponent("Library", isDirectory: true)
            .appendingPathComponent("Application Support", isDirectory: true)
            .appendingPathComponent("LanguageDicts", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    /// 导出可备份的偏好设置字典（严格排除设备号、配对密钥、密码、登录令牌与同步进度，规格 D）
    func exportBackupPreferences() -> [String: Any] {
        let excludedExact: Set<String> = [
            "ifboard.rime.grammar_wanted",
            "ifboard.rime.grammar_progress",
            "ifboard.clip.device_id",
            "ifboard.clip.dev_app",
            "ifboard.clip.dev_kb",
            "ifboard.clip.last_pc_addr",
            "ifboard.clip.cached_peer_addrs",
            "ifboard.clip.last_pc_clip_id",
            "ifboard.clip.last_pushed_hash",
            "ifboard.clip.last_clip_ts",
            "ifboard.clip.last_peer_fetch_ms",
            "ifboard.clip.last_pasteboard_change_count",
            "ifboard.clip.last_suggested_clip_id",
            "ifboard.clip.lan_fail_ms",
            "ifboard.clip.last_away_mark_ms",
            "ifboard.clip.dav_etags",
            "ifboard.clip.cloud_seen",
            "ifboard.clip.peers_json",
            "ifboard.clip.cloud_file_seen",
            "ifboard.dict.installation_id",
            "ifboard.dict.last_sync_ms",
            "ifboard.dict.last_summary",
            "ifboard.dict.last_via",
            "ifboard.dict.last_backup_ms",
            "ifboard.dict.last_auto_attempt_ms",
            "ifboard.dict.pending_in_keyboard",
            "ifboard.dict.cf_migrated",
            "ifboard.dict.touch_model_remote_ts",
            "ifboard.rime.reload_token",
            "ifboard.od.cid_used",
            "ifboard.od.account",
            "ifboard.bridge.snapshot",
            "ifboard.bridge.key_ts",
            "ifboard.diag.layout",
            "ifboard.kb.seen",
            "ifb_backup_pending_conflict",
        ]
        var result: [String: Any] = [:]
        for (k, v) in defaults.dictionaryRepresentation() {
            guard k.hasPrefix("ifboard.") || k.hasPrefix("ifb_") else { continue }
            if excludedExact.contains(k) { continue }
            // 只保留 JSON 安全的基础类型
            if v is String || v is Bool || v is Int || v is Double || v is [String] {
                result[k] = v
            }
        }
        return result
    }

    /// 恢复备份偏好设置（保留本机设备号、同步进度；本机已设置过同步时整组保留本机同步方式、中转地址与 WebDAV 账号）
    @discardableResult
    func applyBackupPreferences(_ dict: [String: Any], hasLocalSyncCredentials: Bool = false) -> Int {
        let protectedKeys: Set<String> = [
            "ifboard.rime.grammar_wanted",
            "ifboard.rime.grammar_progress",
            "ifboard.clip.device_id",
            "ifboard.clip.dev_app",
            "ifboard.clip.dev_kb",
            "ifboard.dict.installation_id",
            "ifboard.dict.last_sync_ms",
            "ifboard.dict.last_backup_ms",
            "ifboard.dict.last_auto_attempt_ms",
            "ifboard.od.cid_used",
            "ifboard.od.account",
            "ifboard.bridge.snapshot",
            "ifboard.bridge.key_ts",
            "ifboard.rime.reload_token",
        ]
        let localSnapshot = defaults.dictionaryRepresentation()
        let effective = BackupPolicy.preferencesToApplyOnRestore(
            backupPrefs: dict,
            localPrefs: localSnapshot,
            hasLocalSyncCredentials: hasLocalSyncCredentials
        )
        var applied = 0
        for (k, v) in effective {
            guard k.hasPrefix("ifboard.") || k.hasPrefix("ifb_") else { continue }
            if protectedKeys.contains(k) { continue }
            defaults.set(v, forKey: k)
            applied += 1
        }
        // 旧版的备份里没有这一项：按旧版的样子恢复，不拿主色盖掉备份里的键盘颜色
        if effective[UnifiedColorRule.key] == nil { unifiedColor = false }
        reloadHotCache()
        reloadPolishHotCache()
        return applied
    }
}
