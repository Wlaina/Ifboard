import SwiftUI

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

    @Published var hapticOnKeyPress: Bool { didSet { settings.hapticOnKeyPress = hapticOnKeyPress } }
    @Published var hapticOnRepeat: Bool { didSet { settings.hapticOnRepeat = hapticOnRepeat } }
    @Published var soundOnKeyPress: Bool { didSet { settings.soundOnKeyPress = soundOnKeyPress } }
    @Published var disableAnimation: Bool { didSet { settings.disableAnimation = disableAnimation } }
    @Published var themeAppearance: KeyboardThemeAppearance { didSet { settings.themeAppearance = themeAppearance } }

    init() {
        schema = settings.selectedSchema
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

        hapticOnKeyPress = settings.hapticOnKeyPress
        hapticOnRepeat = settings.hapticOnRepeat
        soundOnKeyPress = settings.soundOnKeyPress
        disableAnimation = settings.disableAnimation
        themeAppearance = settings.themeAppearance
    }

    func reload() {
        schema = settings.selectedSchema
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

        hapticOnKeyPress = settings.hapticOnKeyPress
        hapticOnRepeat = settings.hapticOnRepeat
        soundOnKeyPress = settings.soundOnKeyPress
        disableAnimation = settings.disableAnimation
        themeAppearance = settings.themeAppearance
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

struct ContentView: View {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var store = SettingsStore()
    @StateObject private var clipSyncVM = ClipSyncSettingsViewModel()
    @State private var sample = ""
    @State private var samplePassword = ""
    private let appGroupAvailable = SharedSettings.shared.isAppGroupAvailable

    var body: some View {
        NavigationStack {
            Form {
                if !appGroupAvailable {
                    Section {
                        Text("当前签名未启用 App Group，主 App 的改动无法跨进程同步到键盘扩展。键盘扩展会自动退回自身默认配置，可在键盘顶部工具栏最左侧九宫格状态面板中实时切换常用开关。")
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
                }

                Section {
                    Picker("拼音方案", selection: $store.schema) {
                        ForEach(RimeSchema.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    .pickerStyle(.inline)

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
                    if appGroupAvailable {
                        Text("已启用 App Group，修改后重新弹出键盘或点击状态面板「重载配置」即可生效。")
                    }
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
                    SettingToggleRow(
                        title: "边缘空白并入边缘按键",
                        note: SettingDescriptions.expandKeypressArea,
                        isOn: $store.expandKeypressArea
                    )
                }

                Section("反馈与外观") {
                    VStack(alignment: .leading, spacing: 4) {
                        Picker("主题外观", selection: $store.themeAppearance) {
                            ForEach(KeyboardThemeAppearance.allCases) { item in
                                Text(item.displayName).tag(item)
                            }
                        }
                        Text(SettingDescriptions.themeAppearance)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }

                    SettingToggleRow(
                        title: "按键触感反馈",
                        note: SettingDescriptions.hapticOnKeyPress,
                        isOn: $store.hapticOnKeyPress
                    )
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
            .onAppear {
                store.reload()
                clipSyncVM.reload()
            }
            .onOpenURL { _ in
                store.reload()
                clipSyncVM.reload()
            }
            .onChange(of: scenePhase) { newPhase in
                if newPhase == .active {
                    store.reload()
                    clipSyncVM.reload()
                    if ClipSyncManager.shared.isEnabled && ClipSyncManager.shared.isPaired {
                        clipSyncVM.syncNow(readPasteboard: true)
                    }
                }
            }
        }
    }
}
