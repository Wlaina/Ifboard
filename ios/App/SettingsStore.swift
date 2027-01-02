import SwiftUI
import UIKit

/// 主 App 设置状态仓库：直接桥接 `SharedSettings.shared`，不改变任何存储键与默认值。
final class SettingsStore: ObservableObject {
    private let settings = SharedSettings.shared

    @Published var schema: RimeSchema {
        didSet {
            settings.selectedSchema = schema
            if pickerSchemas != settings.pickerSchemas { pickerSchemas = settings.pickerSchemas }
            // 注音、仓颉这类本来就出繁体，开关状态和拼音分开记
            let traditional = settings.outputsTraditional(schema)
            if rimeTraditionalization != traditional { rimeTraditionalization = traditional }
        }
    }
    /// 长按中/英键、空格键时可选的方案（至少一个）
    @Published var pickerSchemas: [RimeSchema] { didSet { settings.pickerSchemas = pickerSchemas } }
    @Published var flypyShowRawCode: Bool { didSet { settings.flypyShowRawCode = flypyShowRawCode } }
    @Published var fuzzyZhChSh: Bool { didSet { settings.fuzzyZhChSh = fuzzyZhChSh } }
    @Published var fuzzyEnEng: Bool { didSet { settings.fuzzyEnEng = fuzzyEnEng } }
    @Published var fuzzyInIng: Bool { didSet { settings.fuzzyInIng = fuzzyInIng } }
    @Published var fuzzyExactFirst: Bool { didSet { settings.fuzzyExactFirst = fuzzyExactFirst } }
    @Published var rimeAsciiPunct: Bool { didSet { settings.rimeAsciiPunct = rimeAsciiPunct } }
    @Published var rimeFullShape: Bool { didSet { settings.rimeFullShape = rimeFullShape } }
    @Published var rimeTraditionalization: Bool { didSet { settings.setOutputsTraditional(rimeTraditionalization, for: schema) } }
    @Published var pinyinDict: PinyinDict { didSet { settings.pinyinDict = pinyinDict } }
    @Published var rimeEmoji: Bool { didSet { settings.rimeEmoji = rimeEmoji } }
    @Published var rimeSearchSingleChar: Bool { didSet { settings.rimeSearchSingleChar = rimeSearchSingleChar } }

    @Published var autoSpaceAfterPeriod: Bool { didSet { settings.autoSpaceAfterPeriod = autoSpaceAfterPeriod } }
    @Published var englishAutoCorrect: Bool { didSet { settings.englishAutoCorrect = englishAutoCorrect } }
    @Published var englishAutoCapitalize: Bool { didSet { settings.englishAutoCapitalize = englishAutoCapitalize } }
    @Published var englishDoubleSpacePeriod: Bool { didSet { settings.englishDoubleSpacePeriod = englishDoubleSpacePeriod } }

    @Published var expandToolbarByDefault: Bool { didSet { settings.expandToolbarByDefault = expandToolbarByDefault } }
    @Published var translateShowScheme: Bool { didSet { settings.translateShowScheme = translateShowScheme } }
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
    @Published var glideDeleteWord: Bool { didSet { settings.glideDeleteWord = glideDeleteWord } }
    @Published var glideLearn: Bool { didSet { settings.glideLearn = glideLearn } }
    @Published var englishLayout: EnglishLayout { didSet { settings.englishLayout = englishLayout } }
    @Published var keySwipeEnabled: Bool { didSet { settings.keySwipeEnabled = keySwipeEnabled } }
    @Published var keySwipeRestSilent: Bool { didSet { settings.keySwipeRestSilent = keySwipeRestSilent } }
    @Published var keySwipeBindings: [Character: KeySwipeBinding] { didSet { settings.keySwipeBindings = keySwipeBindings } }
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
    @Published var featureSyncEnabled: Bool {
        didSet {
            settings.featureSyncEnabled = featureSyncEnabled
            if !featureSyncEnabled {
                ClipSyncManager.shared.onFeatureSyncDisabled()
                Task { @MainActor in
                    FileTransferManager.shared.onFeatureTransferSettingChanged(enabled: false)
                }
            } else {
                ClipSyncManager.shared.onFeatureSyncEnabled()
                Task { @MainActor in
                    FileTransferManager.shared.onFeatureTransferSettingChanged(enabled: featureTransferEnabled)
                }
            }
        }
    }
    @Published var syncMethod: SyncMethod {
        didSet {
            settings.syncMethod = syncMethod
            let normalizedBackup = settings.syncBackup
            if syncBackup != normalizedBackup {
                syncBackup = normalizedBackup
            }
            ClipSyncManager.shared.onSyncMethodChanged()
        }
    }
    @Published var syncBackup: SyncBackupMethod {
        didSet {
            let normalized = syncBackup.normalized(for: syncMethod)
            if normalized != syncBackup {
                syncBackup = normalized
                return
            }
            settings.syncBackup = normalized
        }
    }
    @Published var autoSyncEnabled: Bool { didSet { settings.autoSyncEnabled = autoSyncEnabled } }
    @Published var autoSyncMode: AutoSyncMode { didSet { settings.autoSyncMode = autoSyncMode } }
    @Published var autoSyncIntervalMin: Int { didSet { settings.autoSyncIntervalMin = autoSyncIntervalMin } }
    @Published var autoSyncTimesRaw: String { didSet { settings.autoSyncTimesRaw = autoSyncTimesRaw } }
    @Published var autoSyncWifiOnly: Bool { didSet { settings.autoSyncWifiOnly = autoSyncWifiOnly } }

    @Published var swipeTriggerDistance: SwipeTriggerDistance { didSet { settings.swipeTriggerDistance = swipeTriggerDistance } }
    @Published var glideStartSensitivity: GlideStartSensitivity { didSet { settings.glideStartSensitivity = glideStartSensitivity } }

    @Published var ipadTwoFingerCursorEnabled: Bool { didSet { settings.ipadTwoFingerCursorEnabled = ipadTwoFingerCursorEnabled } }
    @Published var letterKeyShape: LetterKeyShape { didSet { settings.letterKeyShape = letterKeyShape } }
    @Published var gridKeyShape: GridKeyShape { didSet { settings.gridKeyShape = gridKeyShape } }
    @Published var numberPadWidePunct: Bool { didSet { settings.numberPadWidePunct = numberPadWidePunct } }
    @Published var t9ReturnPosition: T9ReturnPosition { didSet { settings.t9ReturnPosition = t9ReturnPosition } }
    @Published var splitSymbolNumberKey: Bool { didSet { settings.splitSymbolNumberKey = splitSymbolNumberKey } }
    @Published var swapSymbolNumberKey: Bool { didSet { settings.swapSymbolNumberKey = swapSymbolNumberKey } }
    @Published var splitKeyShape: SplitKeyShape { didSet { settings.splitKeyShape = splitKeyShape } }
    @Published var symbolKeyOpensPicker: Bool { didSet { settings.symbolKeyOpensPicker = symbolKeyOpensPicker } }
    @Published var symbolChinesePunctuation: Bool { didSet { settings.symbolChinesePunctuation = symbolChinesePunctuation } }
    @Published var emailSuffixEnabled: Bool { didSet { settings.emailSuffixEnabled = emailSuffixEnabled } }
    @Published var customEmailSuffixes: String { didSet { settings.customEmailSuffixes = customEmailSuffixes } }
    @Published var candidateFontSize: Int { didSet { settings.candidateFontSize = candidateFontSize } }
    @Published var candidateFontWeight: CandidateFontWeight { didSet { settings.candidateFontWeight = candidateFontWeight } }
    @Published var fastTypingCorrection: Bool { didSet { settings.fastTypingCorrection = fastTypingCorrection } }
    @Published var keyFont: KeyFontChoice { didSet { settings.keyFont = keyFont } }
    @Published var keyHorizontalMargin: Int { didSet { settings.keyHorizontalMargin = keyHorizontalMargin } }
    @Published var keyVerticalMargin: Int { didSet { settings.keyVerticalMargin = keyVerticalMargin } }
    @Published var borderBeam: Bool { didSet { settings.borderBeam = borderBeam } }
    @Published var borderBeamMode: BeamMode { didSet { settings.borderBeamMode = borderBeamMode } }
    @Published var borderBeamTint: BeamTint { didSet { settings.borderBeamTint = borderBeamTint } }
    @Published var borderBeamLevel: Int { didSet { settings.borderBeamLevel = borderBeamLevel } }
    @Published var borderBeamCustomARGB: UInt32 { didSet { settings.borderBeamCustomARGB = borderBeamCustomARGB } }
    @Published var expandedCandidateStyle: ExpandedCandidateStyle { didSet { settings.expandedCandidateStyle = expandedCandidateStyle } }
    @Published var candidateFill: CandidateFill { didSet { settings.candidateFill = candidateFill } }
    @Published var hiddenStatusTiles: [String] { didSet { settings.hiddenStatusTiles = hiddenStatusTiles } }
    @Published var clipboardShowsLink: Bool { didSet { settings.clipboardShowsLink = clipboardShowsLink } }
    @Published var clipboardListMode: ClipboardListMode { didSet { settings.clipboardListMode = clipboardListMode } }
    @Published var clipSyncScreenshotToClipboard: Bool { didSet { settings.clipSyncScreenshotToClipboard = clipSyncScreenshotToClipboard } }
    @Published var splitTwins: Bool { didSet { settings.splitTwins = splitTwins } }
    @Published var autoCheckUpdate: Bool { didSet { settings.autoCheckUpdate = autoCheckUpdate } }
    @Published var skippedUpdateVersion: String { didSet { settings.skippedUpdateVersion = skippedUpdateVersion } }
    @Published var statusAreaOrder: [String] { didSet { settings.statusAreaOrder = statusAreaOrder } }
    @Published var appAccent: AppAccent { didSet { settings.appAccent = appAccent } }
    @Published var appAccentCustomARGB: UInt32 { didSet { settings.appAccentCustomARGB = appAccentCustomARGB } }
    /// 主色的种子色；「自己调」时跟着取色器走
    var accentSeedARGB: UInt32 { appAccent == .custom ? appAccentCustomARGB : appAccent.seed }
    @Published var unifiedColor: Bool { didSet { settings.unifiedColor = unifiedColor } }
    @Published var accentOnKeyboard: Bool { didSet { settings.accentOnKeyboard = accentOnKeyboard } }
    @Published var ipadNativeLayout: Bool { didSet { settings.ipadNativeLayout = ipadNativeLayout } }
    @Published var ipadSplitKeyboardEnabled: Bool { didSet { settings.ipadSplitKeyboardEnabled = ipadSplitKeyboardEnabled } }
    @Published var ipadSplitGapPercent: Double { didSet { settings.ipadSplitGapPercent = Int(ipadSplitGapPercent.rounded()) } }
    @Published var ipadGestureSensitivity: TabletTwoFingerGestureEngine.Sensitivity { didSet { settings.ipadGestureSensitivity = ipadGestureSensitivity } }

    @Published var enabledKeyboardLayouts: [String] { didSet { settings.enabledKeyboardLayouts = enabledKeyboardLayouts } }
    @Published var activeKeyboardLayoutId: String { didSet { settings.activeKeyboardLayoutId = activeKeyboardLayoutId } }

    @Published var featureTransferEnabled: Bool {
        didSet {
            settings.featureTransferEnabled = featureTransferEnabled
            Task { @MainActor in
                FileTransferManager.shared.onFeatureTransferSettingChanged(enabled: featureTransferEnabled && featureSyncEnabled)
            }
        }
    }
    @Published var clipboardKeep: ClipboardKeep {
        didSet {
            settings.clipboardKeep = clipboardKeep
            ClipboardStore.shared.setKeep(clipboardKeep)
        }
    }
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
    @Published var candidateShowPinyin: Bool { didSet { settings.candidateShowPinyin = candidateShowPinyin } }
    @Published var landscapeSplitGap: Int { didSet { settings.landscapeSplitGap = landscapeSplitGap } }
    @Published var landscapeSplit: Bool { didSet { settings.landscapeSplit = landscapeSplit } }
    @Published var keyboardSidePadding: Int { didSet { settings.keyboardSidePadding = keyboardSidePadding } }
    @Published var keyPillShape: Bool { didSet { settings.keyPillShape = keyPillShape } }
    @Published var letterScalePercent: Int { didSet { settings.letterScalePercent = letterScalePercent } }
    @Published var hapticStyle: HapticStyle { didSet { settings.hapticStyle = hapticStyle } }
    @Published var smartTarget: SmartTargetLevel { didSet { settings.smartTarget = smartTarget } }
    @Published var translateBaiduId: String { didSet { settings.translateBaiduId = translateBaiduId } }
    @Published var translateAzureRegion: String { didSet { settings.translateAzureRegion = translateAzureRegion } }
    @Published var translateDeepLUrl: String { didSet { settings.translateDeepLUrl = translateDeepLUrl } }
    @Published var translateAiStyle: String { didSet { settings.translateAiStyle = translateAiStyle } }
    @Published var aiModel: String { didSet { settings.aiModel = aiModel } }
    @Published var aiUrl: String { didSet { settings.aiUrl = aiUrl } }
    @Published var translateLangs: String { didSet { settings.translateLangs = translateLangs } }
    @Published var translateService: TranslateService { didSet { settings.translateService = translateService } }
    @Published var translateSource: TranslateSource { didSet { settings.translateSource = translateSource } }
    @Published var rememberNumberPad: Bool { didSet { settings.rememberNumberPad = rememberNumberPad } }
    @Published var panelBackRight: Bool { didSet { settings.panelBackRight = panelBackRight } }
    @Published var capsSeparator: Bool { didSet { settings.capsSeparator = capsSeparator } }
    @Published var autoPairSymbols: Bool { didSet { settings.autoPairSymbols = autoPairSymbols } }
    @Published var candidatePullAction: CandidatePullAction { didSet { settings.candidatePullAction = candidatePullAction } }
    @Published var candidateSlideArea: CandidateSlideArea { didSet { settings.candidateSlideArea = candidateSlideArea } }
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
        pickerSchemas = settings.pickerSchemas
        flypyShowRawCode = settings.flypyShowRawCode
        fuzzyZhChSh = settings.fuzzyZhChSh
        fuzzyEnEng = settings.fuzzyEnEng
        fuzzyInIng = settings.fuzzyInIng
        fuzzyExactFirst = settings.fuzzyExactFirst
        rimeAsciiPunct = settings.rimeAsciiPunct
        rimeFullShape = settings.rimeFullShape
        rimeTraditionalization = settings.outputsTraditional(settings.selectedSchema)
        pinyinDict = settings.pinyinDict
        rimeEmoji = settings.rimeEmoji
        rimeSearchSingleChar = settings.rimeSearchSingleChar

        autoSpaceAfterPeriod = settings.autoSpaceAfterPeriod
        englishAutoCorrect = settings.englishAutoCorrect
        englishAutoCapitalize = settings.englishAutoCapitalize
        englishDoubleSpacePeriod = settings.englishDoubleSpacePeriod

        expandToolbarByDefault = settings.expandToolbarByDefault
        translateShowScheme = settings.translateShowScheme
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
        glideDeleteWord = settings.glideDeleteWord
        glideLearn = settings.glideLearn
        englishLayout = settings.englishLayout
        keySwipeEnabled = settings.keySwipeEnabled
        keySwipeRestSilent = settings.keySwipeRestSilent
        keySwipeBindings = settings.keySwipeBindings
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
        featureSyncEnabled = settings.featureSyncEnabled
        syncMethod = settings.syncMethod
        syncBackup = settings.syncBackup
        autoSyncEnabled = settings.autoSyncEnabled
        autoSyncMode = settings.autoSyncMode
        autoSyncIntervalMin = settings.autoSyncIntervalMin
        autoSyncTimesRaw = settings.autoSyncTimesRaw
        autoSyncWifiOnly = settings.autoSyncWifiOnly
        swipeTriggerDistance = settings.swipeTriggerDistance
        glideStartSensitivity = settings.glideStartSensitivity
        ipadTwoFingerCursorEnabled = settings.ipadTwoFingerCursorEnabled
        letterKeyShape = settings.letterKeyShape
        gridKeyShape = settings.gridKeyShape
        numberPadWidePunct = settings.numberPadWidePunct
        t9ReturnPosition = settings.t9ReturnPosition
        splitSymbolNumberKey = settings.splitSymbolNumberKey
        swapSymbolNumberKey = settings.swapSymbolNumberKey
        splitKeyShape = settings.splitKeyShape
        symbolKeyOpensPicker = settings.symbolKeyOpensPicker
        symbolChinesePunctuation = settings.symbolChinesePunctuation
        emailSuffixEnabled = settings.emailSuffixEnabled
        customEmailSuffixes = settings.customEmailSuffixes
        candidateFontSize = settings.candidateFontSize
        candidateFontWeight = settings.candidateFontWeight
        fastTypingCorrection = settings.fastTypingCorrection
        keyFont = settings.keyFont
        keyHorizontalMargin = settings.keyHorizontalMargin
        keyVerticalMargin = settings.keyVerticalMargin
        borderBeam = settings.borderBeam
        borderBeamMode = settings.borderBeamMode
        borderBeamTint = settings.borderBeamTint
        borderBeamLevel = settings.borderBeamLevel
        borderBeamCustomARGB = settings.borderBeamCustomARGB
        expandedCandidateStyle = settings.expandedCandidateStyle
        candidateFill = settings.candidateFill
        hiddenStatusTiles = settings.hiddenStatusTiles
        clipboardShowsLink = settings.clipboardShowsLink
        clipboardListMode = settings.clipboardListMode
        clipSyncScreenshotToClipboard = settings.clipSyncScreenshotToClipboard
        splitTwins = settings.splitTwins
        autoCheckUpdate = settings.autoCheckUpdate
        skippedUpdateVersion = settings.skippedUpdateVersion
        statusAreaOrder = settings.statusAreaOrder
        appAccent = settings.appAccent
        appAccentCustomARGB = settings.appAccentCustomARGB
        unifiedColor = settings.unifiedColor
        accentOnKeyboard = settings.accentOnKeyboard
        ipadNativeLayout = settings.ipadNativeLayout
        ipadSplitKeyboardEnabled = settings.ipadSplitKeyboardEnabled
        ipadSplitGapPercent = Double(settings.ipadSplitGapPercent)
        ipadGestureSensitivity = settings.ipadGestureSensitivity
        enabledKeyboardLayouts = settings.enabledKeyboardLayouts
        activeKeyboardLayoutId = settings.activeKeyboardLayoutId
        featureTransferEnabled = settings.featureTransferEnabled
        clipboardHistoryLimit = settings.clipboardHistoryLimit
        ClipboardStore.shared.setMaxUnpinnedLimit(settings.clipboardHistoryLimit)
        clipboardKeep = settings.clipboardKeep
        ClipboardStore.shared.setKeep(settings.clipboardKeep)
        clipboardItemTimeoutSec = settings.clipboardItemTimeoutSec
        clipboardReturnAfterPaste = settings.clipboardReturnAfterPaste
        defaultEmojiSkinTone = settings.defaultEmojiSkinTone
        hideUnsupportedEmojis = settings.hideUnsupportedEmojis
        candidateShowPinyin = settings.candidateShowPinyin
        landscapeSplitGap = settings.landscapeSplitGap
        landscapeSplit = settings.landscapeSplit
        keyboardSidePadding = settings.keyboardSidePadding
        keyPillShape = settings.keyPillShape
        letterScalePercent = settings.letterScalePercent
        hapticStyle = settings.hapticStyle
        smartTarget = settings.smartTarget
        translateBaiduId = settings.translateBaiduId
        translateAzureRegion = settings.translateAzureRegion
        translateDeepLUrl = settings.translateDeepLUrl
        translateAiStyle = settings.translateAiStyle
        aiModel = settings.aiModel
        aiUrl = settings.aiUrl
        translateLangs = settings.translateLangs
        translateService = settings.translateService
        translateSource = settings.translateSource
        rememberNumberPad = settings.rememberNumberPad
        panelBackRight = settings.panelBackRight
        capsSeparator = settings.capsSeparator
        autoPairSymbols = settings.autoPairSymbols
        candidatePullAction = settings.candidatePullAction
        candidateSlideArea = settings.candidateSlideArea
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
        pickerSchemas = settings.pickerSchemas
        flypyShowRawCode = settings.flypyShowRawCode
        fuzzyZhChSh = settings.fuzzyZhChSh
        fuzzyEnEng = settings.fuzzyEnEng
        fuzzyInIng = settings.fuzzyInIng
        fuzzyExactFirst = settings.fuzzyExactFirst
        rimeAsciiPunct = settings.rimeAsciiPunct
        rimeFullShape = settings.rimeFullShape
        rimeTraditionalization = settings.outputsTraditional(settings.selectedSchema)
        pinyinDict = settings.pinyinDict
        rimeEmoji = settings.rimeEmoji
        rimeSearchSingleChar = settings.rimeSearchSingleChar

        autoSpaceAfterPeriod = settings.autoSpaceAfterPeriod
        englishAutoCorrect = settings.englishAutoCorrect
        englishAutoCapitalize = settings.englishAutoCapitalize
        englishDoubleSpacePeriod = settings.englishDoubleSpacePeriod

        expandToolbarByDefault = settings.expandToolbarByDefault
        translateShowScheme = settings.translateShowScheme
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
        glideDeleteWord = settings.glideDeleteWord
        glideLearn = settings.glideLearn
        englishLayout = settings.englishLayout
        keySwipeEnabled = settings.keySwipeEnabled
        keySwipeRestSilent = settings.keySwipeRestSilent
        keySwipeBindings = settings.keySwipeBindings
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
        featureSyncEnabled = settings.featureSyncEnabled
        syncMethod = settings.syncMethod
        syncBackup = settings.syncBackup
        autoSyncEnabled = settings.autoSyncEnabled
        autoSyncMode = settings.autoSyncMode
        autoSyncIntervalMin = settings.autoSyncIntervalMin
        autoSyncTimesRaw = settings.autoSyncTimesRaw
        autoSyncWifiOnly = settings.autoSyncWifiOnly
        swipeTriggerDistance = settings.swipeTriggerDistance
        glideStartSensitivity = settings.glideStartSensitivity
        ipadTwoFingerCursorEnabled = settings.ipadTwoFingerCursorEnabled
        letterKeyShape = settings.letterKeyShape
        gridKeyShape = settings.gridKeyShape
        numberPadWidePunct = settings.numberPadWidePunct
        t9ReturnPosition = settings.t9ReturnPosition
        splitSymbolNumberKey = settings.splitSymbolNumberKey
        swapSymbolNumberKey = settings.swapSymbolNumberKey
        splitKeyShape = settings.splitKeyShape
        symbolKeyOpensPicker = settings.symbolKeyOpensPicker
        symbolChinesePunctuation = settings.symbolChinesePunctuation
        emailSuffixEnabled = settings.emailSuffixEnabled
        customEmailSuffixes = settings.customEmailSuffixes
        candidateFontSize = settings.candidateFontSize
        candidateFontWeight = settings.candidateFontWeight
        fastTypingCorrection = settings.fastTypingCorrection
        keyFont = settings.keyFont
        keyHorizontalMargin = settings.keyHorizontalMargin
        keyVerticalMargin = settings.keyVerticalMargin
        borderBeam = settings.borderBeam
        borderBeamMode = settings.borderBeamMode
        borderBeamTint = settings.borderBeamTint
        borderBeamLevel = settings.borderBeamLevel
        borderBeamCustomARGB = settings.borderBeamCustomARGB
        expandedCandidateStyle = settings.expandedCandidateStyle
        candidateFill = settings.candidateFill
        hiddenStatusTiles = settings.hiddenStatusTiles
        clipboardShowsLink = settings.clipboardShowsLink
        clipboardListMode = settings.clipboardListMode
        clipSyncScreenshotToClipboard = settings.clipSyncScreenshotToClipboard
        splitTwins = settings.splitTwins
        autoCheckUpdate = settings.autoCheckUpdate
        skippedUpdateVersion = settings.skippedUpdateVersion
        statusAreaOrder = settings.statusAreaOrder
        appAccent = settings.appAccent
        appAccentCustomARGB = settings.appAccentCustomARGB
        unifiedColor = settings.unifiedColor
        accentOnKeyboard = settings.accentOnKeyboard
        ipadNativeLayout = settings.ipadNativeLayout
        ipadSplitKeyboardEnabled = settings.ipadSplitKeyboardEnabled
        ipadSplitGapPercent = Double(settings.ipadSplitGapPercent)
        ipadGestureSensitivity = settings.ipadGestureSensitivity
        enabledKeyboardLayouts = settings.enabledKeyboardLayouts
        activeKeyboardLayoutId = settings.activeKeyboardLayoutId
        featureTransferEnabled = settings.featureTransferEnabled
        clipboardHistoryLimit = settings.clipboardHistoryLimit
        ClipboardStore.shared.setMaxUnpinnedLimit(settings.clipboardHistoryLimit)
        clipboardKeep = settings.clipboardKeep
        ClipboardStore.shared.setKeep(settings.clipboardKeep)
        clipboardItemTimeoutSec = settings.clipboardItemTimeoutSec
        clipboardReturnAfterPaste = settings.clipboardReturnAfterPaste
        defaultEmojiSkinTone = settings.defaultEmojiSkinTone
        hideUnsupportedEmojis = settings.hideUnsupportedEmojis
        candidateShowPinyin = settings.candidateShowPinyin
        landscapeSplitGap = settings.landscapeSplitGap
        landscapeSplit = settings.landscapeSplit
        keyboardSidePadding = settings.keyboardSidePadding
        keyPillShape = settings.keyPillShape
        letterScalePercent = settings.letterScalePercent
        hapticStyle = settings.hapticStyle
        smartTarget = settings.smartTarget
        translateBaiduId = settings.translateBaiduId
        translateAzureRegion = settings.translateAzureRegion
        translateDeepLUrl = settings.translateDeepLUrl
        translateAiStyle = settings.translateAiStyle
        aiModel = settings.aiModel
        aiUrl = settings.aiUrl
        translateLangs = settings.translateLangs
        translateService = settings.translateService
        translateSource = settings.translateSource
        rememberNumberPad = settings.rememberNumberPad
        panelBackRight = settings.panelBackRight
        capsSeparator = settings.capsSeparator
        autoPairSymbols = settings.autoPairSymbols
        candidatePullAction = settings.candidatePullAction
        candidateSlideArea = settings.candidateSlideArea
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

    func setKeySwipeBinding(_ binding: KeySwipeBinding?, for letter: Character) {
        var next = keySwipeBindings
        if let binding {
            next[letter] = binding
        } else {
            next.removeValue(forKey: letter)
        }
        keySwipeBindings = next
    }

    func applyRecommendedKeySwipeBindings() {
        var next = keySwipeBindings
        for (letter, binding) in KeySwipeActions.recommended {
            next[letter] = binding
        }
        keySwipeBindings = next
    }

    func clearAllKeySwipeBindings() {
        keySwipeBindings = [:]
        keySwipeRestSilent = false
    }

    var keySwipeSummaryText: String {
        if !keySwipeEnabled {
            return keySwipeBindings.isEmpty
                ? "默认关闭。开启后可自定义字母键下滑执行命令或输入文字"
                : "已关闭（保留已设置的 \(keySwipeBindings.count) 个键）"
        }
        if keySwipeBindings.isEmpty {
            return "已开启 · 尚未设置任何键（点击配置或套用推荐配置）"
        }
        return "已开启 · 已设置 \(keySwipeBindings.count) 个字母键"
    }

    func resetTouchModel() {
        TypoCorrector.shared.configureStorage(baseDirectory: settings.rimeUserDataDirectory())
        TypoCorrector.shared.resetTouchModel()
        touchModelSnapshot = TypoCorrector.shared.snapshot()
    }

    /// 滑行学到了多少个词；没有 App Group 时主 App 看不到键盘那边的记录
    func glideLearnedCount() -> Int {
        GlideTyping.shared.learned.configureBlocking(baseDirectory: settings.rimeUserDataDirectory())
        return GlideTyping.shared.learned.learnedCount
    }

    func clearGlideLearned() {
        GlideTyping.shared.learned.configureBlocking(baseDirectory: settings.rimeUserDataDirectory())
        GlideTyping.shared.learned.clear()
    }

    var touchModelSummaryText: String {
        if touchModelSnapshot.samples == 0 {
            return "还没有学到。用拼音（全拼或小鹤双拼）打字时，邻键纠错会学习你在每个键上的实际落点，会随词库同步到你的其他设备。"
        }
        let pct = Int((touchModelSnapshot.averageOffsetRatio * 100.0).rounded())
        return "已学习 \(touchModelSnapshot.samples) 次输入 · 平均偏移 \(pct)% 键宽"
    }

    var touchModelDetailText: String {
        let m = touchModelSnapshot
        if m.samples == 0 {
            return "还没有学到。用拼音（全拼或小鹤双拼）打字时，邻键纠错会学习你在每个键上的实际落点，会随词库同步到你的其他设备。"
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

/// 键盘配色浅色 / 深色双预览条（实时跟随所选方案与种子色）
struct ThemePalettePreviewStrip: View {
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

/// 词库与自定义短语同步 ViewModel
@MainActor
final class DictSyncViewModel: ObservableObject {
    @Published var lastSyncTimeText: String = "尚未同步"
    @Published var lastSyncSummary: String = SharedSettings.shared.dictSyncLastSummary
    @Published var installationId: String = "未生成"
    @Published var isSyncing: Bool = false
    @Published var syncConfigured: Bool = false
    @Published var usesCloudStore: Bool = false
    @Published var backupConfigured: Bool = false
    @Published var lastViaLabel: String = "WebDAV"
    @Published var syncChannelHint: String = "未配置"
    @Published var fullPhraseLineCount: Int = 0
    @Published var doublePhraseLineCount: Int = 0

    /// 词库同步完成后通知外层刷新设置（同步会顺带拉回云端个人设置）
    var onSettingsSynced: (() -> Void)?

    init() {
        RimeDictSyncManager.shared.onSyncStateChanged = { [weak self] in
            Task { @MainActor [weak self] in
                self?.reload()
                self?.onSettingsSynced?()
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
        backupConfigured = mgr.backupConfigured
        lastViaLabel = mgr.lastViaLabel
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

        let userDir = s.rimeUserDataDirectory()
        fullPhraseLineCount = Self.countActivePhraseEntries(at: userDir.appendingPathComponent("custom_phrase.txt"))
        doublePhraseLineCount = Self.countActivePhraseEntries(at: userDir.appendingPathComponent("custom_phrase_double.txt"))
    }

    private static func countActivePhraseEntries(at url: URL) -> Int {
        guard let text = try? String(contentsOf: url, encoding: .utf8) else { return 0 }
        return text.components(separatedBy: .newlines).reduce(0) { acc, raw in
            let line = raw.trimmingCharacters(in: .whitespaces)
            guard !line.isEmpty, !line.hasPrefix("#") else { return acc }
            return acc + (line.contains("\t") ? 1 : 0)
        }
    }

    func syncNow(conflictResolution: BackupSyncResolution? = nil) {
        guard !isSyncing else { return }
        isSyncing = true
        lastSyncSummary = "正在同步词库、个人设置与自定义短语…"
        Task {
            defer { self.isSyncing = false }
            do {
                let res = try await RimeDictSyncManager.shared.syncFromMainApp(conflictResolution: conflictResolution)
                self.lastSyncSummary = "同步成功：\(res.summaryText)"
                self.reload()
                self.onSettingsSynced?()
            } catch {
                self.lastSyncSummary = error.localizedDescription
                self.reload()
                if !error.localizedDescription.isEmpty {
                    self.lastSyncSummary = error.localizedDescription
                }
            }
        }
    }
}
