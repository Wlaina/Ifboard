import SwiftUI
import UIKit

@main
struct IfboardApp: App {
    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}

private final class SettingsStore: ObservableObject {
    private let settings = SharedSettings.shared

    @Published var schema: RimeSchema { didSet { settings.selectedSchema = schema } }
    @Published var flypyShowRawCode: Bool { didSet { settings.flypyShowRawCode = flypyShowRawCode } }
    @Published var fuzzyZhChSh: Bool { didSet { settings.fuzzyZhChSh = fuzzyZhChSh } }
    @Published var fuzzyEnEng: Bool { didSet { settings.fuzzyEnEng = fuzzyEnEng } }
    @Published var fuzzyInIng: Bool { didSet { settings.fuzzyInIng = fuzzyInIng } }
    @Published var rimeAsciiPunct: Bool { didSet { settings.rimeAsciiPunct = rimeAsciiPunct } }
    @Published var rimeFullShape: Bool { didSet { settings.rimeFullShape = rimeFullShape } }
    @Published var rimeTraditionalization: Bool { didSet { settings.rimeTraditionalization = rimeTraditionalization } }
    @Published var rimeEmoji: Bool { didSet { settings.rimeEmoji = rimeEmoji } }
    @Published var rimeSearchSingleChar: Bool { didSet { settings.rimeSearchSingleChar = rimeSearchSingleChar } }

    @Published var autoSpaceAfterPeriod: Bool { didSet { settings.autoSpaceAfterPeriod = autoSpaceAfterPeriod } }
    @Published var englishAutoCorrect: Bool { didSet { settings.englishAutoCorrect = englishAutoCorrect } }
    @Published var englishAutoCapitalize: Bool { didSet { settings.englishAutoCapitalize = englishAutoCapitalize } }
    @Published var englishDoubleSpacePeriod: Bool { didSet { settings.englishDoubleSpacePeriod = englishDoubleSpacePeriod } }

    @Published var expandToolbarByDefault: Bool { didSet { settings.expandToolbarByDefault = expandToolbarByDefault } }
    @Published var toolbarNumRowOnPassword: Bool { didSet { settings.toolbarNumRowOnPassword = toolbarNumRowOnPassword } }
    @Published var resetKeyboardOnFocusChange: Bool { didSet { settings.resetKeyboardOnFocusChange = resetKeyboardOnFocusChange } }
    @Published var popupOnKeyPress: Bool { didSet { settings.popupOnKeyPress = popupOnKeyPress } }
    @Published var keepLettersUppercase: Bool { didSet { settings.keepLettersUppercase = keepLettersUppercase } }
    @Published var swipeSymbolDirection: SwipeSymbolDirection { didSet { settings.swipeSymbolDirection = swipeSymbolDirection } }
    @Published var longPressDelayMs: Double { didSet { settings.longPressDelayMs = Int(longPressDelayMs.rounded()) } }
    @Published var spaceSwipeMoveCursor: Bool { didSet { settings.spaceSwipeMoveCursor = spaceSwipeMoveCursor } }
    @Published var spaceLongPressBehavior: SpaceLongPressBehavior { didSet { settings.spaceLongPressBehavior = spaceLongPressBehavior } }
    @Published var showLangSwitchKey: Bool { didSet { settings.showLangSwitchKey = showLangSwitchKey } }
    @Published var expandKeypressArea: Bool { didSet { settings.expandKeypressArea = expandKeypressArea } }
    @Published var glideTyping: Bool { didSet { settings.glideTyping = glideTyping } }
    @Published var glideTypingTrail: Bool { didSet { settings.glideTypingTrail = glideTypingTrail } }
    @Published var oneHandedMode: OneHandedMode { didSet { settings.oneHandedMode = oneHandedMode } }
    @Published var touchModelSnapshot: TypoCorrector.TouchModelSnapshot

    @Published var hapticOnKeyPress: Bool { didSet { settings.hapticOnKeyPress = hapticOnKeyPress } }
    @Published var hapticOnRepeat: Bool { didSet { settings.hapticOnRepeat = hapticOnRepeat } }
    @Published var soundOnKeyPress: Bool { didSet { settings.soundOnKeyPress = soundOnKeyPress } }
    @Published var disableAnimation: Bool { didSet { settings.disableAnimation = disableAnimation } }
    @Published var themeAppearance: KeyboardThemeAppearance { didSet { settings.themeAppearance = themeAppearance } }
    @Published var themeStyle: KeyboardThemeStyle { didSet { settings.themeStyle = themeStyle } }
    @Published var customSeedARGB: UInt32 { didSet { settings.themeCustomSeedARGB = customSeedARGB } }
    @Published var clipboardSuggestionEnabled: Bool { didSet { settings.clipboardSuggestionEnabled = clipboardSuggestionEnabled } }
    @Published var clipboardListening: Bool { didSet { settings.clipboardListening = clipboardListening } }
    @Published var clipboardHistoryLimit: Int {
        didSet {
            settings.clipboardHistoryLimit = clipboardHistoryLimit
            ClipboardStore.shared.setMaxUnpinnedLimit(clipboardHistoryLimit)
        }
    }
    @Published var clipboardItemTimeoutSec: Int { didSet { settings.clipboardItemTimeoutSec = clipboardItemTimeoutSec } }
    @Published var clipboardReturnAfterPaste: Bool { didSet { settings.clipboardReturnAfterPaste = clipboardReturnAfterPaste } }
    @Published var defaultEmojiSkinTone: EmojiSkinTone { didSet { settings.defaultEmojiSkinTone = defaultEmojiSkinTone } }
    @Published var hideUnsupportedEmojis: Bool { didSet { settings.hideUnsupportedEmojis = hideUnsupportedEmojis } }
    @Published var hapticOnKeyUp: Bool { didSet { settings.hapticOnKeyUp = hapticOnKeyUp } }
    @Published var hapticIntensity: Double { didSet { settings.hapticIntensity = hapticIntensity } }
    @Published var langSwitchKeyBehavior: LangSwitchKeyBehavior { didSet { settings.langSwitchKeyBehavior = langSwitchKeyBehavior } }
    @Published var punctuationPosition: PunctuationPosition { didSet { settings.punctuationPosition = punctuationPosition } }
    @Published var keyCornerRadiusOverride: Int { didSet { settings.keyCornerRadiusOverride = keyCornerRadiusOverride } }
    @Published var keyBorder: Bool { didSet { settings.keyBorder = keyBorder } }
    @Published var keyBorderStroke: Bool { didSet { settings.keyBorderStroke = keyBorderStroke } }
    @Published var keyRippleEffect: Bool { didSet { settings.keyRippleEffect = keyRippleEffect } }
    @Published var expandedCandidateGridSpanPortrait: Int { didSet { settings.expandedCandidateGridSpanPortrait = expandedCandidateGridSpanPortrait } }
    @Published var expandedCandidateGridSpanLandscape: Int { didSet { settings.expandedCandidateGridSpanLandscape = expandedCandidateGridSpanLandscape } }
    @Published var keyboardHeightScalePercent: Double { didSet { settings.keyboardHeightScalePercent = Int(keyboardHeightScalePercent.rounded()) } }
    @Published var perfLoggingEnabled: Bool { didSet { settings.perfLoggingEnabled = perfLoggingEnabled } }
    @Published var appGroupAvailable: Bool

    var customSeedColorBinding: Binding<Color> {
        Binding<Color>(
            get: { Self.swiftUIColor(fromARGB: self.customSeedARGB) },
            set: { newColor in
                let argb = Self.argb(from: newColor)
                if self.customSeedARGB != argb {
                    self.customSeedARGB = argb
                }
                if self.themeStyle != .custom {
                    self.themeStyle = .custom
                }
            }
        )
    }

    static func swiftUIColor(fromARGB argb: UInt32) -> Color {
        let r = Double((argb >> 16) & 0xFF) / 255.0
        let g = Double((argb >> 8) & 0xFF) / 255.0
        let b = Double(argb & 0xFF) / 255.0
        return Color(.sRGB, red: r, green: g, blue: b, opacity: 1.0)
    }

    static func argb(from color: Color) -> UInt32 {
        let uiColor = UIColor(color)
        if let srgbSpace = CGColorSpace(name: CGColorSpace.sRGB),
           let converted = uiColor.cgColor.converted(to: srgbSpace, intent: .defaultIntent, options: nil),
           let comps = converted.components,
           comps.count >= 3 {
            let ri = UInt32(min(255, max(0, Int((comps[0] * 255.0).rounded()))))
            let gi = UInt32(min(255, max(0, Int((comps[1] * 255.0).rounded()))))
            let bi = UInt32(min(255, max(0, Int((comps[2] * 255.0).rounded()))))
            return 0xFF000000 | (ri << 16) | (gi << 8) | bi
        }
        var r: CGFloat = 0
        var g: CGFloat = 0
        var b: CGFloat = 0
        var a: CGFloat = 0
        if uiColor.getRed(&r, green: &g, blue: &b, alpha: &a) {
            let ri = UInt32(min(255, max(0, Int((r * 255.0).rounded()))))
            let gi = UInt32(min(255, max(0, Int((g * 255.0).rounded()))))
            let bi = UInt32(min(255, max(0, Int((b * 255.0).rounded()))))
            return 0xFF000000 | (ri << 16) | (gi << 8) | bi
        }
        return 0xFFD97757
    }

    init() {
        settings.reloadPolishHotCache()
        schema = settings.selectedSchema
        flypyShowRawCode = settings.flypyShowRawCode
        fuzzyZhChSh = settings.fuzzyZhChSh
        fuzzyEnEng = settings.fuzzyEnEng
        fuzzyInIng = settings.fuzzyInIng
        rimeAsciiPunct = settings.rimeAsciiPunct
        rimeFullShape = settings.rimeFullShape
        rimeTraditionalization = settings.rimeTraditionalization
        rimeEmoji = settings.rimeEmoji
        rimeSearchSingleChar = settings.rimeSearchSingleChar

        autoSpaceAfterPeriod = settings.autoSpaceAfterPeriod
        englishAutoCorrect = settings.englishAutoCorrect
        englishAutoCapitalize = settings.englishAutoCapitalize
        englishDoubleSpacePeriod = settings.englishDoubleSpacePeriod

        expandToolbarByDefault = settings.expandToolbarByDefault
        toolbarNumRowOnPassword = settings.toolbarNumRowOnPassword
        resetKeyboardOnFocusChange = settings.resetKeyboardOnFocusChange
        popupOnKeyPress = settings.popupOnKeyPress
        keepLettersUppercase = settings.keepLettersUppercase
        swipeSymbolDirection = settings.swipeSymbolDirection
        longPressDelayMs = Double(settings.longPressDelayMs)
        spaceSwipeMoveCursor = settings.spaceSwipeMoveCursor
        spaceLongPressBehavior = settings.spaceLongPressBehavior
        showLangSwitchKey = settings.showLangSwitchKey
        expandKeypressArea = settings.expandKeypressArea
        glideTyping = settings.glideTyping
        glideTypingTrail = settings.glideTypingTrail
        oneHandedMode = settings.oneHandedMode
        TypoCorrector.shared.reloadFromStorage(baseDirectory: settings.rimeUserDataDirectory())
        touchModelSnapshot = TypoCorrector.shared.snapshot()

        hapticOnKeyPress = settings.hapticOnKeyPress
        hapticOnRepeat = settings.hapticOnRepeat
        soundOnKeyPress = settings.soundOnKeyPress
        disableAnimation = settings.disableAnimation
        themeAppearance = settings.themeAppearance
        themeStyle = settings.themeStyle
        customSeedARGB = settings.themeCustomSeedARGB
        clipboardSuggestionEnabled = settings.clipboardSuggestionEnabled
        clipboardListening = settings.clipboardListening
        clipboardHistoryLimit = settings.clipboardHistoryLimit
        ClipboardStore.shared.setMaxUnpinnedLimit(settings.clipboardHistoryLimit)
        clipboardItemTimeoutSec = settings.clipboardItemTimeoutSec
        clipboardReturnAfterPaste = settings.clipboardReturnAfterPaste
        defaultEmojiSkinTone = settings.defaultEmojiSkinTone
        hideUnsupportedEmojis = settings.hideUnsupportedEmojis
        hapticOnKeyUp = settings.hapticOnKeyUp
        hapticIntensity = settings.hapticIntensity
        langSwitchKeyBehavior = settings.langSwitchKeyBehavior
        punctuationPosition = settings.punctuationPosition
        keyCornerRadiusOverride = settings.keyCornerRadiusOverride
        keyBorder = settings.keyBorder
        keyBorderStroke = settings.keyBorderStroke
        keyRippleEffect = settings.keyRippleEffect
        expandedCandidateGridSpanPortrait = settings.expandedCandidateGridSpanPortrait
        expandedCandidateGridSpanLandscape = settings.expandedCandidateGridSpanLandscape
        keyboardHeightScalePercent = Double(settings.keyboardHeightScalePercent)
        perfLoggingEnabled = settings.perfLoggingEnabled
        appGroupAvailable = settings.isAppGroupAvailable
    }

    func reload() {
        appGroupAvailable = settings.reverifyAppGroupAvailability()
        settings.reloadHotCache()
        settings.reloadPolishHotCache()
        schema = settings.selectedSchema
        flypyShowRawCode = settings.flypyShowRawCode
        fuzzyZhChSh = settings.fuzzyZhChSh
        fuzzyEnEng = settings.fuzzyEnEng
        fuzzyInIng = settings.fuzzyInIng
        rimeAsciiPunct = settings.rimeAsciiPunct
        rimeFullShape = settings.rimeFullShape
        rimeTraditionalization = settings.rimeTraditionalization
        rimeEmoji = settings.rimeEmoji
        rimeSearchSingleChar = settings.rimeSearchSingleChar

        autoSpaceAfterPeriod = settings.autoSpaceAfterPeriod
        englishAutoCorrect = settings.englishAutoCorrect
        englishAutoCapitalize = settings.englishAutoCapitalize
        englishDoubleSpacePeriod = settings.englishDoubleSpacePeriod

        expandToolbarByDefault = settings.expandToolbarByDefault
        toolbarNumRowOnPassword = settings.toolbarNumRowOnPassword
        resetKeyboardOnFocusChange = settings.resetKeyboardOnFocusChange
        popupOnKeyPress = settings.popupOnKeyPress
        keepLettersUppercase = settings.keepLettersUppercase
        swipeSymbolDirection = settings.swipeSymbolDirection
        longPressDelayMs = Double(settings.longPressDelayMs)
        spaceSwipeMoveCursor = settings.spaceSwipeMoveCursor
        spaceLongPressBehavior = settings.spaceLongPressBehavior
        showLangSwitchKey = settings.showLangSwitchKey
        expandKeypressArea = settings.expandKeypressArea
        glideTyping = settings.glideTyping
        glideTypingTrail = settings.glideTypingTrail
        oneHandedMode = settings.oneHandedMode
        TypoCorrector.shared.reloadFromStorage(baseDirectory: settings.rimeUserDataDirectory())
        touchModelSnapshot = TypoCorrector.shared.snapshot()

        hapticOnKeyPress = settings.hapticOnKeyPress
        hapticOnRepeat = settings.hapticOnRepeat
        soundOnKeyPress = settings.soundOnKeyPress
        disableAnimation = settings.disableAnimation
        themeAppearance = settings.themeAppearance
        themeStyle = settings.themeStyle
        customSeedARGB = settings.themeCustomSeedARGB
        clipboardSuggestionEnabled = settings.clipboardSuggestionEnabled
        clipboardListening = settings.clipboardListening
        clipboardHistoryLimit = settings.clipboardHistoryLimit
        ClipboardStore.shared.setMaxUnpinnedLimit(settings.clipboardHistoryLimit)
        clipboardItemTimeoutSec = settings.clipboardItemTimeoutSec
        clipboardReturnAfterPaste = settings.clipboardReturnAfterPaste
        defaultEmojiSkinTone = settings.defaultEmojiSkinTone
        hideUnsupportedEmojis = settings.hideUnsupportedEmojis
        hapticOnKeyUp = settings.hapticOnKeyUp
        hapticIntensity = settings.hapticIntensity
        langSwitchKeyBehavior = settings.langSwitchKeyBehavior
        punctuationPosition = settings.punctuationPosition
        keyCornerRadiusOverride = settings.keyCornerRadiusOverride
        keyBorder = settings.keyBorder
        keyBorderStroke = settings.keyBorderStroke
        keyRippleEffect = settings.keyRippleEffect
        expandedCandidateGridSpanPortrait = settings.expandedCandidateGridSpanPortrait
        expandedCandidateGridSpanLandscape = settings.expandedCandidateGridSpanLandscape
        keyboardHeightScalePercent = Double(settings.keyboardHeightScalePercent)
        perfLoggingEnabled = settings.perfLoggingEnabled
    }

    func resetTouchModel() {
        TypoCorrector.shared.configureStorage(baseDirectory: settings.rimeUserDataDirectory())
        TypoCorrector.shared.resetTouchModel()
        touchModelSnapshot = TypoCorrector.shared.snapshot()
    }

    var touchModelSummaryText: String {
        if touchModelSnapshot.samples == 0 {
            return "还没有学到。用拼音（全拼或小鹤双拼）打字时，邻键纠错会学习你在每个键上的实际落点，只保存在本机。"
        }
        let pct = Int((touchModelSnapshot.averageOffsetRatio * 100.0).rounded())
        return "已学习 \(touchModelSnapshot.samples) 次输入 · 平均偏移 \(pct)% 键宽"
    }

    var touchModelDetailText: String {
        let m = touchModelSnapshot
        if m.samples == 0 {
            return "还没有学到。用拼音（全拼或小鹤双拼）打字时，邻键纠错会学习你在每个键上的实际落点，只保存在本机。"
        }
        var entries: [(Character, Int, Int, Float)] = []
        for i in 0..<26 {
            let ox = m.offX[i]
            let oy = m.offY[i]
            let mag = sqrt(ox * ox + oy * oy)
            let px = Int((ox * 100.0).rounded())
            let py = Int((oy * 100.0).rounded())
            if abs(px) >= 3 || abs(py) >= 3 {
                entries.append((Character(UnicodeScalar(65 + i)!), px, py, mag))
            }
        }
        entries.sort { $0.3 > $1.3 }
        if entries.isEmpty {
            return "你的落点基本在键中心，暂时没有需要补偿的偏移。"
        }
        var lines = ["落点偏离中心最多的键（占键宽 / 键高的比例）："]
        for (ch, px, py, _) in entries.prefix(10) {
            var parts: [String] = []
            if abs(px) >= 3 {
                parts.append(px > 0 ? "偏右 \(abs(px))%" : "偏左 \(abs(px))%")
            }
            if abs(py) >= 3 {
                parts.append(py > 0 ? "偏下 \(abs(py))%" : "偏上 \(abs(py))%")
            }
            lines.append("\(ch)：\(parts.joined(separator: "、"))")
        }
        return lines.joined(separator: "\n")
    }
}

private struct ThemePalettePreviewStrip: View {
    let style: KeyboardThemeStyle
    let seedARGB: UInt32

    private struct PreviewColors {
        let panel: Color
        let key: Color
        let keyText: Color
        let altKey: Color
        let altText: Color
        let accentKey: Color
        let accentText: Color
        let active: Color
        let activeText: Color
    }

    private func colors(dark: Bool) -> PreviewColors {
        switch style {
        case .nativeNeutral:
            if dark {
                return PreviewColors(
                    panel: SettingsStore.swiftUIColor(fromARGB: 0xFF212121),
                    key: SettingsStore.swiftUIColor(fromARGB: 0xFF454545),
                    keyText: .white,
                    altKey: SettingsStore.swiftUIColor(fromARGB: 0xFF303030),
                    altText: SettingsStore.swiftUIColor(fromARGB: 0xFFE5E5E5),
                    accentKey: SettingsStore.swiftUIColor(fromARGB: 0xFF5C5C5C),
                    accentText: .white,
                    active: SettingsStore.swiftUIColor(fromARGB: 0xFFE5E5E5),
                    activeText: SettingsStore.swiftUIColor(fromARGB: 0xFF1C1C1C)
                )
            } else {
                return PreviewColors(
                    panel: SettingsStore.swiftUIColor(fromARGB: 0xFFE1E2E6),
                    key: .white,
                    keyText: .black,
                    altKey: SettingsStore.swiftUIColor(fromARGB: 0xFFD4D4D4),
                    altText: SettingsStore.swiftUIColor(fromARGB: 0xFF2C2C2C),
                    accentKey: SettingsStore.swiftUIColor(fromARGB: 0xFFC8C8C8),
                    accentText: SettingsStore.swiftUIColor(fromARGB: 0xFF1C1C1C),
                    active: SettingsStore.swiftUIColor(fromARGB: 0xFF3A3A3A),
                    activeText: .white
                )
            }
        case .androidMonet, .custom:
            let seed: UInt32 = (style == .androidMonet) ? 0xFF769CDF : seedARGB
            let p = MaterialColorHct.monetPalette(seedARGB: seed, isDark: dark)
            return PreviewColors(
                panel: SettingsStore.swiftUIColor(fromARGB: p.surfaceContainer),
                key: SettingsStore.swiftUIColor(fromARGB: p.surfaceBright),
                keyText: SettingsStore.swiftUIColor(fromARGB: p.onSurface),
                altKey: SettingsStore.swiftUIColor(fromARGB: p.secondaryContainer),
                altText: SettingsStore.swiftUIColor(fromARGB: p.onSurfaceVariant),
                accentKey: SettingsStore.swiftUIColor(fromARGB: p.secondaryContainer),
                accentText: SettingsStore.swiftUIColor(fromARGB: p.onSurfaceVariant),
                active: SettingsStore.swiftUIColor(fromARGB: p.primary),
                activeText: SettingsStore.swiftUIColor(fromARGB: p.onPrimary)
            )
        }
    }

    private func card(title: String, dark: Bool) -> some View {
        let c = colors(dark: dark)
        return VStack(spacing: 5) {
            HStack(spacing: 4) {
                Text("A")
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(c.keyText)
                    .frame(maxWidth: .infinity, minHeight: 24)
                    .background(c.key, in: RoundedRectangle(cornerRadius: 5))
                Text("?123")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(c.altText)
                    .frame(maxWidth: .infinity, minHeight: 24)
                    .background(c.altKey, in: Capsule())
                Text("↵")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(c.accentText)
                    .frame(width: 28, height: 24)
                    .background(c.accentKey, in: Capsule())
                Circle()
                    .fill(c.active)
                    .frame(width: 22, height: 22)
                    .overlay(
                        Text("1")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(c.activeText)
                    )
            }
            Text(title)
                .font(.caption2)
                .foregroundStyle(c.keyText.opacity(0.75))
        }
        .padding(8)
        .frame(maxWidth: .infinity)
        .background(c.panel, in: RoundedRectangle(cornerRadius: 10))
    }

    var body: some View {
        HStack(spacing: 10) {
            card(title: "浅色预览", dark: false)
            card(title: "深色预览", dark: true)
        }
        .padding(.vertical, 2)
    }
}

private struct SettingToggleRow: View {
    let title: String
    let note: String
    @Binding var isOn: Bool

    var body: some View {
        Toggle(isOn: $isOn) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                Text(note)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}

@MainActor
private final class DictSyncViewModel: ObservableObject {
    @Published var lastSyncTimeText: String = "尚未同步"
    @Published var lastSyncSummary: String = SharedSettings.shared.dictSyncLastSummary
    @Published var installationId: String = "未生成"
    @Published var isSyncing: Bool = false
    @Published var syncConfigured: Bool = false
    @Published var usesCloudStore: Bool = false
    @Published var syncChannelHint: String = "未配置"

    init() {
        RimeDictSyncManager.shared.onSyncStateChanged = { [weak self] in
            Task { @MainActor [weak self] in
                self?.reload()
            }
        }
        reload()
    }

    func reload() {
        let s = SharedSettings.shared
        let mgr = RimeDictSyncManager.shared
        let id = mgr.ensureInstallationId() ?? s.dictSyncInstallationId ?? "未生成"
        installationId = id
        lastSyncSummary = s.dictSyncLastSummary
        usesCloudStore = mgr.usesCloudStore
        syncConfigured = mgr.isSyncConfigured
        syncChannelHint = mgr.syncChannelHint
        if s.dictSyncLastTimeMs > 0 {
            let date = Date(timeIntervalSince1970: TimeInterval(s.dictSyncLastTimeMs) / 1000.0)
            let df = DateFormatter()
            df.dateFormat = "yyyy-MM-dd HH:mm:ss"
            lastSyncTimeText = df.string(from: date)
        } else {
            lastSyncTimeText = "尚未同步"
        }
    }

    func syncNow() {
        guard !isSyncing else { return }
        isSyncing = true
        lastSyncSummary = "正在同步词库、个人设置与自定义短语…"
        Task {
            defer { self.isSyncing = false }
            do {
                let res = try await RimeDictSyncManager.shared.syncFromMainApp()
                self.lastSyncSummary = "同步成功：\(res.summaryText)"
                self.reload()
            } catch {
                self.lastSyncSummary = error.localizedDescription
                self.reload()
                // 若捕获到错误且未覆盖用户可见提示，保留本次错误文案
                if !error.localizedDescription.isEmpty {
                    self.lastSyncSummary = error.localizedDescription
                }
            }
        }
    }
}

struct ContentView: View {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var store = SettingsStore()
    @StateObject private var clipSyncVM = ClipSyncSettingsViewModel()
    @StateObject private var dictSyncVM = DictSyncViewModel()
    @ObservedObject private var localNetPerm = LocalNetworkPermissionChecker.shared
    @ObservedObject private var transferManager = FileTransferManager.shared
    @State private var showTransferPage = false
    @State private var sample = ""
    @State private var samplePassword = ""
    @State private var perfLogPreview = ""
    @State private var showPerfLogSheet = false
    @State private var perfCopiedNotice = false
    @State private var signingCopiedNotice = false
    @State private var showTouchModelAlert = false
    @State private var showClearClipboardConfirm = false
    @State private var clipboardClearedNotice = false

    var body: some View {
        NavigationStack {
            Form {
                Section("运行状态") {
                    HStack {
                        Image(systemName: store.appGroupAvailable ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                            .foregroundStyle(store.appGroupAvailable ? .green : .orange)
                        Text("App Group：\(store.appGroupAvailable ? "可用" : "不可用")")
                            .fontWeight(.medium)
                        Spacer()
                        Text(store.appGroupAvailable ? "跨进程已互通" : "独立容器")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Button {
                        UIPasteboard.general.string = SigningInfo.report(processName: "主 App")
                        ClipSyncManager.shared.noteSelfPasteboardWrite()
                        signingCopiedNotice = true
                    } label: {
                        Label(signingCopiedNotice ? "签名诊断已复制" : "复制签名诊断", systemImage: "doc.on.doc")
                    }
                    if !store.appGroupAvailable {
                        Text("自签描述文件里没有 App Group，已改用钥匙串在主 App 与键盘之间同步设置：在这里改完后切回任意输入框、重新弹出键盘即可生效。词库等大文件仍由键盘自己同步。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }

                Section("剪贴板与跨设备同步") {
                    NavigationLink {
                        ClipSyncSettingsView(vm: clipSyncVM)
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text("剪贴板同步与配对")
                                Text(clipSyncVM.syncEnabled ? clipSyncVM.statusText : "与电脑（Windows）/ 安卓端加密互通")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                            }
                            Spacer()
                            Text(clipSyncVM.shortState)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Button {
                        showTransferPage = true
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text("传输文件")
                                    .foregroundStyle(.primary)
                                Text(transferManager.isLanConnected
                                     ? "已连 \(transferManager.connectedHubName ?? "电脑") · 前台接收中"
                                     : "与电脑、安卓设备端到端加密互传文件")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                            }
                            Spacer()
                            if !transferManager.stagedFiles.isEmpty {
                                Text("待发 \(transferManager.stagedFiles.count)")
                                    .font(.caption)
                                    .foregroundStyle(.orange)
                            } else if !transferManager.receivedFiles.isEmpty {
                                Text("已收 \(transferManager.receivedFiles.count)")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Image(systemName: "chevron.right")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.tertiary)
                        }
                    }

                    HStack {
                        Text("本地网络权限")
                        Spacer()
                        Text(localNetPerm.state.title)
                            .font(.caption)
                            .foregroundStyle(localNetPerm.state.isDenied ? .red : .secondary)
                    }

                    if localNetPerm.state.isDenied, let guide = localNetPerm.state.guidanceText {
                        Text(guide)
                            .font(.caption)
                            .foregroundStyle(.red)
                            .fixedSize(horizontal: false, vertical: true)
                        Button("打开系统设置授权本地网络") {
                            if let url = URL(string: UIApplication.openSettingsURLString) {
                                UIApplication.shared.open(url)
                            }
                        }
                    }
                }

                Section {
                    HStack {
                        Text("同步通道")
                        Spacer()
                        Text(dictSyncVM.syncChannelHint)
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                    HStack {
                        Text("上次同步时间")
                        Spacer()
                        Text(dictSyncVM.lastSyncTimeText)
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                    HStack {
                        Text("本机 Rime 设备号")
                        Spacer()
                        Text(dictSyncVM.installationId)
                            .font(.system(.caption, design: .monospaced))
                            .foregroundStyle(.secondary)
                    }
                    VStack(alignment: .leading, spacing: 3) {
                        Text("同步结果")
                            .font(.subheadline)
                        Text(dictSyncVM.lastSyncSummary)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Button {
                        dictSyncVM.syncNow()
                    } label: {
                        HStack {
                            Text(dictSyncVM.isSyncing ? "正在同步词库…" : "立即同步")
                            if dictSyncVM.isSyncing {
                                Spacer()
                                ProgressView()
                            }
                        }
                    }
                    .disabled(dictSyncVM.isSyncing || !dictSyncVM.syncConfigured)
                } header: {
                    Text("词库同步")
                } footer: {
                    if dictSyncVM.usesCloudStore {
                        Text("将经云中转端到端加密同步用户词频（*.userdb.txt）、iOS 个人设置（_settings/ios/）与跨端共享自定义短语（_settings/shared/）。当前模式：\(RimeDictSyncManager.shared.currentMode.displayName)。")
                    } else if dictSyncVM.syncConfigured {
                        Text("将经 WebDAV 同步用户词频（*.userdb.txt）、iOS 个人设置（_settings/ios/）与跨端共享自定义短语（_settings/shared/）。当前模式：\(RimeDictSyncManager.shared.currentMode.displayName)。")
                    } else {
                        Text("请先在上方「剪贴板同步与配对」中填写云中转地址并完成配对，或配置 WebDAV 账号与密码，即可与安卓、电脑小狼毫双向合并词库与自定义短语。")
                    }
                }

                Section {
                    Picker("拼音方案", selection: $store.schema) {
                        ForEach(RimeSchema.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    .pickerStyle(.inline)

                    SettingToggleRow(
                        title: "双拼显示原始字母",
                        note: SettingDescriptions.flypyShowRawCode,
                        isOn: $store.flypyShowRawCode
                    )
                    SettingToggleRow(
                        title: "模糊音：z = zh · c = ch · s = sh",
                        note: SettingDescriptions.fuzzyZhChSh,
                        isOn: $store.fuzzyZhChSh
                    )
                    SettingToggleRow(
                        title: "模糊音：en = eng",
                        note: SettingDescriptions.fuzzyEnEng,
                        isOn: $store.fuzzyEnEng
                    )
                    SettingToggleRow(
                        title: "模糊音：in = ing",
                        note: SettingDescriptions.fuzzyInIng,
                        isOn: $store.fuzzyInIng
                    )

                    SettingToggleRow(
                        title: "中文模式输出英文半角标点（$）",
                        note: SettingDescriptions.asciiPunct,
                        isOn: $store.rimeAsciiPunct
                    )
                    SettingToggleRow(
                        title: "全角模式",
                        note: SettingDescriptions.fullShape,
                        isOn: $store.rimeFullShape
                    )
                    SettingToggleRow(
                        title: "简体转繁体",
                        note: SettingDescriptions.traditionalization,
                        isOn: $store.rimeTraditionalization
                    )
                    SettingToggleRow(
                        title: "候选词显示 Emoji",
                        note: SettingDescriptions.emoji,
                        isOn: $store.rimeEmoji
                    )
                    SettingToggleRow(
                        title: "辅码查词单字优先",
                        note: SettingDescriptions.searchSingleChar,
                        isOn: $store.rimeSearchSingleChar
                    )
                } header: {
                    Text("雾凇拼音与标点（Rime）")
                } footer: {
                    Text("修改后重新弹出键盘或点击状态面板「重载配置」即可生效。")
                }

                Section("智能空格与英文辅助") {
                    SettingToggleRow(
                        title: "「. ,」后自动加空格",
                        note: SettingDescriptions.autoSpaceAfterPeriod,
                        isOn: $store.autoSpaceAfterPeriod
                    )
                    SettingToggleRow(
                        title: "英文拼写自动更正",
                        note: SettingDescriptions.englishAutoCorrect,
                        isOn: $store.englishAutoCorrect
                    )
                    SettingToggleRow(
                        title: "英文句首自动大写",
                        note: SettingDescriptions.englishAutoCapitalize,
                        isOn: $store.englishAutoCapitalize
                    )
                    SettingToggleRow(
                        title: "连按两下空格输入句号",
                        note: SettingDescriptions.englishDoubleSpacePeriod,
                        isOn: $store.englishDoubleSpacePeriod
                    )
                }

                Section("虚拟键盘 · 行为") {
                    SettingToggleRow(
                        title: "默认展开工具栏",
                        note: SettingDescriptions.expandToolbarByDefault,
                        isOn: $store.expandToolbarByDefault
                    )
                    SettingToggleRow(
                        title: "密码框工具栏显示数字行",
                        note: SettingDescriptions.toolbarNumRowOnPassword,
                        isOn: $store.toolbarNumRowOnPassword
                    )
                    SettingToggleRow(
                        title: "切换输入框时重置到字母键盘",
                        note: SettingDescriptions.resetKeyboardOnFocusChange,
                        isOn: $store.resetKeyboardOnFocusChange
                    )
                    SettingToggleRow(
                        title: "按键时弹出字符气泡",
                        note: SettingDescriptions.popupOnKeyPress,
                        isOn: $store.popupOnKeyPress
                    )
                    SettingToggleRow(
                        title: "键帽始终显示大写字母",
                        note: SettingDescriptions.keepLettersUppercase,
                        isOn: $store.keepLettersUppercase
                    )

                    VStack(alignment: .leading, spacing: 4) {
                        Picker("字母键滑动输入符号", selection: $store.swipeSymbolDirection) {
                            ForEach(SwipeSymbolDirection.allCases) { item in
                                Text(item.displayName).tag(item)
                            }
                        }
                        Text(SettingDescriptions.swipeSymbolDirection)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }

                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            Text("长按延迟")
                            Spacer()
                            Text("\(Int(store.longPressDelayMs.rounded())) ms")
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                        }
                        Slider(value: $store.longPressDelayMs, in: 100...700, step: 10)
                        Text(SettingDescriptions.longPressDelay)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }

                    SettingToggleRow(
                        title: "空格键左右滑动移动光标",
                        note: SettingDescriptions.spaceSwipeMoveCursor,
                        isOn: $store.spaceSwipeMoveCursor
                    )

                    VStack(alignment: .leading, spacing: 4) {
                        Picker("长按空格键行为", selection: $store.spaceLongPressBehavior) {
                            ForEach(SpaceLongPressBehavior.allCases) { item in
                                Text(item.displayName).tag(item)
                            }
                        }
                        Text(SettingDescriptions.spaceLongPressBehavior)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }

                    SettingToggleRow(
                        title: "显示中/英切换键",
                        note: SettingDescriptions.showLangSwitchKey,
                        isOn: $store.showLangSwitchKey
                    )
                    VStack(alignment: .leading, spacing: 4) {
                        Picker("语言切换键点击行为", selection: $store.langSwitchKeyBehavior) {
                            ForEach(LangSwitchKeyBehavior.allCases) { item in
                                Text(item.displayName).tag(item)
                            }
                        }
                        Text(SettingDescriptions.langSwitchKeyBehavior)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        Picker("第 1 行数字副标显示", selection: $store.punctuationPosition) {
                            ForEach(PunctuationPosition.allCases) { item in
                                Text(item.displayName).tag(item)
                            }
                        }
                        Text(SettingDescriptions.punctuationPosition)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            Text("键盘高度缩放")
                            Spacer()
                            Text("\(Int(store.keyboardHeightScalePercent.rounded()))%")
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                        }
                        Slider(value: $store.keyboardHeightScalePercent, in: 85...115, step: 5)
                        Text(SettingDescriptions.keyboardHeightScale)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        Picker("展开候选网格列数（竖屏）", selection: $store.expandedCandidateGridSpanPortrait) {
                            ForEach(4...10, id: \.self) { n in
                                Text(n == 6 ? "6 列（默认）" : "\(n) 列").tag(n)
                            }
                        }
                        Picker("展开候选网格列数（横屏）", selection: $store.expandedCandidateGridSpanLandscape) {
                            ForEach(4...12, id: \.self) { n in
                                Text(n == 8 ? "8 列（默认）" : "\(n) 列").tag(n)
                            }
                        }
                        Text(SettingDescriptions.expandedCandidateGridSpan)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    SettingToggleRow(
                        title: "记录剪贴板历史",
                        note: SettingDescriptions.clipboardListening,
                        isOn: $store.clipboardListening
                    )
                    VStack(alignment: .leading, spacing: 4) {
                        Picker("剪贴板历史保留条数", selection: $store.clipboardHistoryLimit) {
                            Text("10 条").tag(10)
                            Text("20 条（默认）").tag(20)
                            Text("30 条").tag(30)
                            Text("50 条").tag(50)
                            Text("100 条").tag(100)
                        }
                        Text(SettingDescriptions.clipboardHistoryLimit)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .disabled(!store.clipboardListening)
                    .opacity(store.clipboardListening ? 1.0 : 0.45)
                    SettingToggleRow(
                        title: "工具栏显示剪贴板快捷粘贴",
                        note: SettingDescriptions.clipboardSuggestion,
                        isOn: $store.clipboardSuggestionEnabled
                    )
                    Button(role: .destructive) {
                        showClearClipboardConfirm = true
                    } label: {
                        Text(clipboardClearedNotice ? "已清空未固定剪贴板记录" : "清空未固定剪贴板记录")
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        Picker("快捷粘贴提示保留时间", selection: $store.clipboardItemTimeoutSec) {
                            Text("15 秒").tag(15)
                            Text("30 秒").tag(30)
                            Text("60 秒（默认）").tag(60)
                            Text("120 秒").tag(120)
                            Text("300 秒").tag(300)
                            Text("永不自动隐藏").tag(-1)
                        }
                        Text(SettingDescriptions.clipboardItemTimeout)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    SettingToggleRow(
                        title: "剪贴板粘贴后自动返回键盘",
                        note: SettingDescriptions.clipboardReturnAfterPaste,
                        isOn: $store.clipboardReturnAfterPaste
                    )
                    VStack(alignment: .leading, spacing: 4) {
                        Picker("表情默认肤色", selection: $store.defaultEmojiSkinTone) {
                            ForEach(EmojiSkinTone.allCases) { tone in
                                Text(tone.displayName).tag(tone)
                            }
                        }
                        Text(SettingDescriptions.defaultEmojiSkinTone)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    SettingToggleRow(
                        title: "隐藏系统不支持的表情",
                        note: SettingDescriptions.hideUnsupportedEmojis,
                        isOn: $store.hideUnsupportedEmojis
                    )
                    SettingToggleRow(
                        title: "边缘空白并入边缘按键",
                        note: SettingDescriptions.expandKeypressArea,
                        isOn: $store.expandKeypressArea
                    )
                    SettingToggleRow(
                        title: "滑行输入",
                        note: SettingDescriptions.glideTyping,
                        isOn: $store.glideTyping
                    )
                    SettingToggleRow(
                        title: "显示滑行轨迹",
                        note: SettingDescriptions.glideTypingTrail,
                        isOn: $store.glideTypingTrail
                    )
                    .disabled(!store.glideTyping)
                    .opacity(store.glideTyping ? 1.0 : 0.45)

                    Button {
                        showTouchModelAlert = true
                    } label: {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("触摸习惯（邻键纠错）")
                                .foregroundStyle(.primary)
                            Text(store.touchModelSummaryText)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }

                    VStack(alignment: .leading, spacing: 4) {
                        Picker("单手模式", selection: $store.oneHandedMode) {
                            ForEach(OneHandedMode.allCases) { item in
                                Text(item.displayName).tag(item)
                            }
                        }
                        Text(SettingDescriptions.oneHandedMode)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }

                Section {
                    VStack(alignment: .leading, spacing: 6) {
                        Picker("配色方案", selection: $store.themeStyle) {
                            ForEach(KeyboardThemeStyle.allCases) { item in
                                Text(item.displayName).tag(item)
                            }
                        }
                        .pickerStyle(.segmented)
                        Text(SettingDescriptions.themeStyle)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }

                    VStack(alignment: .leading, spacing: 8) {
                        Text("预设种子色")
                            .font(.subheadline)
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 6), spacing: 10) {
                            ForEach(ThemeColorPreset.presets) { preset in
                                let selected = (store.themeStyle == .custom) &&
                                    ((store.customSeedARGB & 0x00FFFFFF) == (preset.argb & 0x00FFFFFF))
                                Button {
                                    store.customSeedARGB = preset.argb
                                    store.themeStyle = .custom
                                } label: {
                                    VStack(spacing: 4) {
                                        ZStack {
                                            Circle()
                                                .strokeBorder(
                                                    selected ? Color.primary : Color.clear,
                                                    lineWidth: 2
                                                )
                                                .frame(width: 32, height: 32)
                                            Circle()
                                                .fill(SettingsStore.swiftUIColor(fromARGB: preset.argb))
                                                .frame(width: 24, height: 24)
                                            if selected {
                                                Image(systemName: "checkmark")
                                                    .font(.system(size: 11, weight: .bold))
                                                    .foregroundStyle(.white)
                                            }
                                        }
                                        Text(preset.name)
                                            .font(.caption2)
                                            .foregroundStyle(selected ? .primary : .secondary)
                                    }
                                    .frame(maxWidth: .infinity)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                    .padding(.vertical, 2)

                    Group {
                        HStack {
                            ColorPicker(
                                "自定义种子色",
                                selection: store.customSeedColorBinding,
                                supportsOpacity: false
                            )
                            Text(SharedSettings.formatHexRGB(store.customSeedARGB))
                                .font(.caption.monospaced())
                                .foregroundStyle(.secondary)
                        }
                    }

                    ThemePalettePreviewStrip(
                        style: store.themeStyle,
                        seedARGB: store.customSeedARGB
                    )

                    VStack(alignment: .leading, spacing: 4) {
                        Picker("深浅外观", selection: $store.themeAppearance) {
                            ForEach(KeyboardThemeAppearance.allCases) { item in
                                Text(item.displayName).tag(item)
                            }
                        }
                        Text(SettingDescriptions.themeAppearance)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        Picker("按键圆角大小", selection: $store.keyCornerRadiusOverride) {
                            Text("自动（6~7pt）").tag(0)
                            Text("4 pt（偏方）").tag(4)
                            Text("6 pt（紧凑）").tag(6)
                            Text("8 pt（圆润）").tag(8)
                            Text("12 pt（大圆角）").tag(12)
                            Text("22 pt（药丸）").tag(22)
                        }
                        Text(SettingDescriptions.keyCornerRadius)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    SettingToggleRow(
                        title: "按键边框",
                        note: SettingDescriptions.keyBorder,
                        isOn: $store.keyBorder
                    )
                    SettingToggleRow(
                        title: "按键边缘细描边",
                        note: SettingDescriptions.keyBorderStroke,
                        isOn: $store.keyBorderStroke
                    )
                    .disabled(!store.keyBorder)
                    .opacity(store.keyBorder ? 1.0 : 0.45)
                    SettingToggleRow(
                        title: "按键水波纹",
                        note: SettingDescriptions.keyRippleEffect,
                        isOn: $store.keyRippleEffect
                    )
                } header: {
                    Text("主题与配色")
                } footer: {
                    Text("修改后重新弹出键盘即可生效；也可以在键盘的状态面板 → 主题里直接选色。")
                }

                Section("反馈与动画") {
                    SettingToggleRow(
                        title: "按键触感反馈",
                        note: SettingDescriptions.hapticOnKeyPress,
                        isOn: $store.hapticOnKeyPress
                    )
                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            Text("按键触感强度")
                            Spacer()
                            Text("\(Int((store.hapticIntensity * 100.0).rounded()))%")
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                        }
                        Slider(value: $store.hapticIntensity, in: 0.2...1.0, step: 0.05)
                        Text(SettingDescriptions.hapticIntensity)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .disabled(!store.hapticOnKeyPress)
                    .opacity(store.hapticOnKeyPress ? 1.0 : 0.45)
                    SettingToggleRow(
                        title: "松手时二次轻振",
                        note: SettingDescriptions.hapticOnKeyUp,
                        isOn: $store.hapticOnKeyUp
                    )
                    .disabled(!store.hapticOnKeyPress)
                    .opacity(store.hapticOnKeyPress ? 1.0 : 0.45)
                    SettingToggleRow(
                        title: "连续操作步进振动",
                        note: SettingDescriptions.hapticOnRepeat,
                        isOn: $store.hapticOnRepeat
                    )
                    SettingToggleRow(
                        title: "按键音",
                        note: SettingDescriptions.soundOnKeyPress,
                        isOn: $store.soundOnKeyPress
                    )
                    SettingToggleRow(
                        title: "关闭过渡动画",
                        note: SettingDescriptions.disableAnimation,
                        isOn: $store.disableAnimation
                    )
                }

                Section("诊断与性能日志") {
                    SettingToggleRow(
                        title: "性能日志（记录按键耗时）",
                        note: SettingDescriptions.perfLogging,
                        isOn: $store.perfLoggingEnabled
                    )
                    Button("查看 / 导出性能日志") {
                        perfLogPreview = KeyboardPerfMonitor.shared.readLogText(
                            sharedContainerURL: SharedSettings.shared.verifiedAppGroupContainerURL
                        )
                        showPerfLogSheet = true
                    }
                    Button("清空性能日志", role: .destructive) {
                        KeyboardPerfMonitor.shared.clearLog(
                            sharedContainerURL: SharedSettings.shared.verifiedAppGroupContainerURL
                        )
                        perfLogPreview = ""
                    }
                    if !store.appGroupAvailable {
                        Text("App Group 不可用时，键盘的按键耗时保存在键盘自身容器，可在键盘状态面板点击「性能日志」一键开启并复制到剪贴板导出。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }

                Section("启用键盘") {
                    Text("1. 打开「设置 → 通用 → 键盘 → 键盘 → 添加新键盘」，选择 Ifboard。")
                    Text("2. 点进 Ifboard，打开「允许完全访问」（触感反馈、跳转设置、后续同步需要）。")
                    Button("打开本 App 的设置页") {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                }

                Section("试一试") {
                    TextField("普通输入测试（试试 hi.there / ab.com / 3.14）", text: $sample)
                    SecureField("密码框测试（顶部自动显示数字行）", text: $samplePassword)
                }

                Section {
                    Text("版本 \(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?")（iOS 移植预览版）")
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Ifboard")
            .navigationDestination(isPresented: $showTransferPage) {
                TransferView()
            }
            .onAppear {
                ClipSyncManager.shared.onCloudFilesChanged = {
                    RimeDictSyncManager.shared.onCloudFilesChanged()
                }
                ClipSyncManager.shared.onCloudXferNotice = { xid in
                    Task { @MainActor in
                        FileTransferManager.shared.onCloudXferNotice(xid)
                    }
                }
                ClipSyncManager.shared.onRelayConnected = {
                    Task { @MainActor in
                        FileTransferManager.shared.onRelayConnected()
                    }
                }
                store.reload()
                clipSyncVM.reload()
                dictSyncVM.reload()
                Task {
                    await LocalNetworkPermissionChecker.shared.probe(force: false)
                    FileTransferManager.shared.onAppBecameActive()
                    ClipSyncManager.shared.onAppBecameActive()
                }
            }
            .onOpenURL { url in
                store.reload()
                clipSyncVM.reload()
                dictSyncVM.reload()
                let host = url.host?.lowercased() ?? ""
                let path = url.path.lowercased()
                if host == "transfer" || path.hasPrefix("/transfer") {
                    FileTransferManager.shared.handleOpenTransferURL(url)
                    showTransferPage = true
                }
            }
            .alert("触摸习惯（邻键纠错）", isPresented: $showTouchModelAlert) {
                if store.touchModelSnapshot.samples > 0 {
                    Button("重置", role: .destructive) {
                        store.resetTouchModel()
                    }
                }
                Button("关闭", role: .cancel) {}
            } message: {
                Text(store.touchModelDetailText)
            }
            .alert("清空未固定剪贴板记录？", isPresented: $showClearClipboardConfirm) {
                Button("清空", role: .destructive) {
                    _ = ClipboardStore.shared.clearUnpinned()
                    clipboardClearedNotice = true
                    DispatchQueue.main.asyncAfter(deadline: .now() + 2.0) {
                        clipboardClearedNotice = false
                    }
                }
                Button("取消", role: .cancel) {}
            } message: {
                Text("将删除所有未固定的本机剪贴板历史，已固定条目会保留。")
            }
            .sheet(isPresented: $showPerfLogSheet) {
                NavigationStack {
                    Group {
                        if perfLogPreview.isEmpty {
                            Text("暂无性能日志。打开「性能日志」开关并在键盘中打字后再回到此处查看。")
                                .foregroundStyle(.secondary)
                                .padding()
                        } else {
                            ScrollView {
                                Text(perfLogPreview)
                                    .font(.system(.caption2, design: .monospaced))
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .padding()
                                    .textSelection(.enabled)
                            }
                        }
                    }
                    .navigationTitle("性能日志")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .navigationBarLeading) {
                            Button("关闭") { showPerfLogSheet = false }
                        }
                        ToolbarItemGroup(placement: .navigationBarTrailing) {
                            if !perfLogPreview.isEmpty {
                                ShareLink(item: perfLogPreview) {
                                    Image(systemName: "square.and.arrow.up")
                                }
                                Button(perfCopiedNotice ? "已复制" : "复制") {
                                    UIPasteboard.general.string = perfLogPreview
                                    perfCopiedNotice = true
                                    DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
                                        perfCopiedNotice = false
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .onChange(of: scenePhase) { newPhase in
                switch newPhase {
                case .active:
                    SettingsBridge.shared.sync()
                    store.reload()
                    clipSyncVM.reload()
                    dictSyncVM.reload()
                    Task {
                        await LocalNetworkPermissionChecker.shared.probe(force: false)
                        if ClipSyncManager.shared.isEnabled && ClipSyncManager.shared.isPaired {
                            // 若文件传输长连接尚未建立，先完成一次剪贴板同步再建立前台 xfer=1 长连接，避免同 deviceId 连接互踢
                            if !FileTransferManager.shared.isLanConnected {
                                _ = await ClipSyncManager.shared.syncNow(readPasteboard: true)
                                clipSyncVM.reload()
                            }
                            FileTransferManager.shared.onAppBecameActive()
                        } else {
                            FileTransferManager.shared.onAppBecameActive()
                        }
                        // 中转前台长连接（设备号与键盘不同，不会互踢；与 xfer=1 局域网长连接也互不影响）
                        ClipSyncManager.shared.onAppBecameActive()
                    }
                case .background:
                    SettingsBridge.shared.sync()
                    RimeDictSyncManager.shared.onAppEnteredBackground()
                    FileTransferManager.shared.onAppEnteredBackground()
                    ClipSyncManager.shared.onAppEnteredBackground()
                case .inactive:
                    // 切到键盘所在 App 之前先把刚改的设置写进钥匙串
                    SettingsBridge.shared.sync()
                default:
                    break
                }
            }
        }
    }
}
