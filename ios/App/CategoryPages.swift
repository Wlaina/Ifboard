import SwiftUI
import UIKit

/// 分类详情路由分发器：自动处理搜索跳转后的锚点滚动与短暂暖橙高亮
struct CategoryDetailRouter: View {
    let route: CategoryRoute
    @ObservedObject var store: SettingsStore
    @ObservedObject var clipSyncVM: ClipSyncSettingsViewModel
    @ObservedObject var dictSyncVM: DictSyncViewModel
    let isKeyboardEnabled: Bool
    let onRefreshAll: () -> Void

    @State private var highlightedId: String?
    @State private var didApplyHighlight = false

    var body: some View {
        ScrollViewReader { proxy in
            destinationContent
                .navigationTitle(route.category.title)
                .navigationBarTitleDisplayMode(.large)
                .onAppear {
                    // 从下级页面返回时不再重复滚动和闪烁
                    guard !didApplyHighlight, let targetId = route.highlightSettingId else { return }
                    didApplyHighlight = true
                    highlightedId = targetId
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) {
                        withAnimation(.easeInOut(duration: 0.3)) {
                            proxy.scrollTo(targetId, anchor: .center)
                        }
                    }
                    DispatchQueue.main.asyncAfter(deadline: .now() + 1.8) {
                        withAnimation(.easeOut(duration: 0.45)) {
                            if highlightedId == targetId {
                                highlightedId = nil
                            }
                        }
                    }
                }
        }
    }

    @ViewBuilder
    private var destinationContent: some View {
        switch route.category {
        case .common:
            CommonSettingsView(
                store: store,
                isKeyboardEnabled: isKeyboardEnabled,
                highlightedId: highlightedId
            )
        case .keys:
            KeysSettingsView(store: store, highlightedId: highlightedId)
        case .candidates:
            CandidatesSettingsView(store: store, highlightedId: highlightedId)
        case .appearance:
            AppearanceSettingsView(store: store, highlightedId: highlightedId)
        case .sync:
            SyncSettingsView(
                store: store,
                clipSyncVM: clipSyncVM,
                dictSyncVM: dictSyncVM,
                highlightedId: highlightedId
            )
        case .dictionary:
            DictionarySettingsView(
                dictSyncVM: dictSyncVM,
                clipSyncVM: clipSyncVM,
                highlightedId: highlightedId
            )
        case .advanced:
            AdvancedSettingsView(
                store: store,
                highlightedId: highlightedId,
                onRefreshAll: onRefreshAll
            )
        case .about:
            AboutSettingsView(highlightedId: highlightedId)
        }
    }
}

// MARK: - 1. 常用

struct CommonSettingsView: View {
    @ObservedObject var store: SettingsStore
    let isKeyboardEnabled: Bool
    let highlightedId: String?

    @State private var sample = ""
    @State private var samplePassword = ""

    var body: some View {
        Form {
            Section {
                HStack(spacing: 10) {
                    Image(systemName: isKeyboardEnabled ? "checkmark.circle.fill" : "exclamationmark.circle.fill")
                        .font(.title3)
                        .foregroundStyle(isKeyboardEnabled ? AppTheme.sage : AppTheme.brand)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(isKeyboardEnabled ? "Ifboard 键盘已启用" : "尚未启用 Ifboard 键盘")
                            .font(.subheadline.weight(.semibold))
                        Text(isKeyboardEnabled ? "长按键盘左下角地球键可切换至 Ifboard。" : "按下方步骤在系统设置中开启后即可使用。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                .settingAnchor("enableKeyboard", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 6) {
                    Text("1. 打开「设置 → 通用 → 键盘 → 键盘 → 添加新键盘」，选择 Ifboard。")
                        .font(.subheadline)
                    Text("2. 点进 Ifboard，打开「允许完全访问」（触感反馈、跳转设置、跨设备同步需要）。")
                        .font(.subheadline)
                }
                .warmCardRow()

                Button {
                    if let url = URL(string: UIApplication.openSettingsURLString) {
                        UIApplication.shared.open(url)
                    }
                } label: {
                    Label("打开本 App 的系统设置", systemImage: "gear")
                        .fontWeight(.medium)
                }
                .warmCardRow()
            } header: {
                Text("启用键盘")
            }

            Section {
                TextField("普通输入测试（试试 hi.there / ab.com / 3.14）", text: $sample)
                    .settingAnchor("tryInput", highlightedId: highlightedId)
                SecureField("密码框测试（顶部自动显示数字行）", text: $samplePassword)
                    .warmCardRow()
            } header: {
                Text("试一试")
            }

            Section {
                VStack(alignment: .leading, spacing: 6) {
                    Picker("默认中文方案", selection: $store.schema) {
                        ForEach(RimeSchema.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(store.schema.note)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                .padding(.vertical, 2)
                .settingAnchor("schema", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "中文输入默认用英文标点",
                    note: SettingDescriptions.asciiPunct,
                    isOn: $store.rimeAsciiPunct
                )
                .settingAnchor("rimeAsciiPunct", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "全角模式",
                    note: SettingDescriptions.fullShape,
                    isOn: $store.rimeFullShape
                )
                .settingAnchor("rimeFullShape", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "简体转繁体",
                    note: SettingDescriptions.traditionalization,
                    isOn: $store.rimeTraditionalization
                )
                .settingAnchor("rimeTraditionalization", highlightedId: highlightedId)
            } header: {
                Text("输入方案")
            } footer: {
                Text("修改后重新弹出键盘或点击状态面板「重载配置」即可生效。")
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 2. 按键

struct KeysSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Form {
            Section("英文与智能空格") {
                SettingToggleRow(
                    title: "英文模式下「.」「,」后自动加空格",
                    note: SettingDescriptions.autoSpaceAfterPeriod,
                    isOn: $store.autoSpaceAfterPeriod
                )
                .settingAnchor("autoSpaceAfterPeriod", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "英文拼写自动更正",
                    note: SettingDescriptions.englishAutoCorrect,
                    isOn: $store.englishAutoCorrect
                )
                .settingAnchor("englishAutoCorrect", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "英文句首自动大写",
                    note: SettingDescriptions.englishAutoCapitalize,
                    isOn: $store.englishAutoCapitalize
                )
                .settingAnchor("englishAutoCapitalize", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "连按两下空格输入句号",
                    note: SettingDescriptions.englishDoubleSpacePeriod,
                    isOn: $store.englishDoubleSpacePeriod
                )
                .settingAnchor("englishDoubleSpacePeriod", highlightedId: highlightedId)
            }

            Section("按键与手势") {
                SettingToggleRow(
                    title: "显示中/英切换键",
                    note: SettingDescriptions.showLangSwitchKey,
                    isOn: $store.showLangSwitchKey
                )
                .settingAnchor("showLangSwitchKey", highlightedId: highlightedId)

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
                .settingAnchor("langSwitchKeyBehavior", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "空格键左右滑动移动光标",
                    note: SettingDescriptions.spaceSwipeMoveCursor,
                    isOn: $store.spaceSwipeMoveCursor
                )
                .settingAnchor("spaceSwipeMoveCursor", highlightedId: highlightedId)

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
                .settingAnchor("spaceLongPressBehavior", highlightedId: highlightedId)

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
                .settingAnchor("swipeSymbolDirection", highlightedId: highlightedId)

                NavigationLink {
                    KeySwipeSettingsView(store: store)
                } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        HStack {
                            Text("按键下滑动作")
                            Spacer()
                            Text(store.keySwipeEnabled ? "已开启" : "已关闭")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Text(store.keySwipeSummaryText)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(.vertical, 2)
                }
                .settingAnchor("keySwipeActions", highlightedId: highlightedId)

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
                .settingAnchor("longPressDelayMs", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "边缘空白并入边缘按键",
                    note: SettingDescriptions.expandKeypressArea,
                    isOn: $store.expandKeypressArea
                )
                .settingAnchor("expandKeypressArea", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "滑行输入",
                    note: SettingDescriptions.glideTyping,
                    isOn: $store.glideTyping
                )
                .settingAnchor("glideTyping", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "显示滑行轨迹",
                    note: SettingDescriptions.glideTypingTrail,
                    isOn: $store.glideTypingTrail
                )
                .disabled(!store.glideTyping)
                .opacity(store.glideTyping ? 1.0 : 0.45)
                .settingAnchor("glideTypingTrail", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 4) {
                    Picker("英文键盘布局", selection: $store.englishLayout) {
                        ForEach(EnglishLayout.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.englishLayout)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                .settingAnchor("englishLayout", highlightedId: highlightedId)
            }

            Section("键盘行为") {
                SettingToggleRow(
                    title: "默认展开工具栏",
                    note: SettingDescriptions.expandToolbarByDefault,
                    isOn: $store.expandToolbarByDefault
                )
                .settingAnchor("expandToolbarByDefault", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "密码框工具栏显示数字行",
                    note: SettingDescriptions.toolbarNumRowOnPassword,
                    isOn: $store.toolbarNumRowOnPassword
                )
                .settingAnchor("toolbarNumRowOnPassword", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "切换输入框时重置到字母键盘",
                    note: SettingDescriptions.resetKeyboardOnFocusChange,
                    isOn: $store.resetKeyboardOnFocusChange
                )
                .settingAnchor("resetKeyboardOnFocusChange", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "按键时弹出字符气泡",
                    note: SettingDescriptions.popupOnKeyPress,
                    isOn: $store.popupOnKeyPress
                )
                .settingAnchor("popupOnKeyPress", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "键帽始终显示大写字母",
                    note: SettingDescriptions.keepLettersUppercase,
                    isOn: $store.keepLettersUppercase
                )
                .settingAnchor("keepLettersUppercase", highlightedId: highlightedId)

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
                .settingAnchor("oneHandedMode", highlightedId: highlightedId)
            }

            Section("触感与音效") {
                SettingToggleRow(
                    title: "按键触感反馈",
                    note: SettingDescriptions.hapticOnKeyPress,
                    isOn: $store.hapticOnKeyPress
                )
                .settingAnchor("hapticOnKeyPress", highlightedId: highlightedId)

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
                .settingAnchor("hapticIntensity", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "松手时二次轻振",
                    note: SettingDescriptions.hapticOnKeyUp,
                    isOn: $store.hapticOnKeyUp
                )
                .disabled(!store.hapticOnKeyPress)
                .opacity(store.hapticOnKeyPress ? 1.0 : 0.45)
                .settingAnchor("hapticOnKeyUp", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "连续操作步进振动",
                    note: SettingDescriptions.hapticOnRepeat,
                    isOn: $store.hapticOnRepeat
                )
                .settingAnchor("hapticOnRepeat", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "按键音",
                    note: SettingDescriptions.soundOnKeyPress,
                    isOn: $store.soundOnKeyPress
                )
                .settingAnchor("soundOnKeyPress", highlightedId: highlightedId)
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 3. 候选

struct CandidatesSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    @State private var showTouchModelAlert = false

    var body: some View {
        Form {
            Section("候选与编码") {
                SettingToggleRow(
                    title: "双拼显示按下的字母",
                    note: SettingDescriptions.flypyShowRawCode,
                    isOn: $store.flypyShowRawCode
                )
                .settingAnchor("flypyShowRawCode", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "辅码查词单字优先",
                    note: SettingDescriptions.searchSingleChar,
                    isOn: $store.rimeSearchSingleChar
                )
                .settingAnchor("rimeSearchSingleChar", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 6) {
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
                .settingAnchor("expandedCandidateGridSpan", highlightedId: highlightedId)

                Button {
                    showTouchModelAlert = true
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("触摸习惯（邻键纠错）")
                                .foregroundStyle(.primary)
                            Text(store.touchModelSummaryText)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        Spacer()
                        Image(systemName: "chevron.right")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.tertiary)
                    }
                }
                .settingAnchor("touchModel", highlightedId: highlightedId)
            }

            Section {
                SettingToggleRow(
                    title: "z = zh · c = ch · s = sh",
                    note: SettingDescriptions.fuzzyZhChSh,
                    isOn: $store.fuzzyZhChSh
                )
                .settingAnchor("fuzzyZhChSh", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "en = eng",
                    note: SettingDescriptions.fuzzyEnEng,
                    isOn: $store.fuzzyEnEng
                )
                .settingAnchor("fuzzyEnEng", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "in = ing",
                    note: SettingDescriptions.fuzzyInIng,
                    isOn: $store.fuzzyInIng
                )
                .settingAnchor("fuzzyInIng", highlightedId: highlightedId)
            } header: {
                Text("模糊音")
            } footer: {
                Text("选中后两边互通，全拼与全部双拼方案均生效。")
            }

            Section("表情与符号") {
                SettingToggleRow(
                    title: "候选词显示 Emoji",
                    note: SettingDescriptions.emoji,
                    isOn: $store.rimeEmoji
                )
                .settingAnchor("rimeEmoji", highlightedId: highlightedId)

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
                .settingAnchor("defaultEmojiSkinTone", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "隐藏系统不支持的表情",
                    note: SettingDescriptions.hideUnsupportedEmojis,
                    isOn: $store.hideUnsupportedEmojis
                )
                .settingAnchor("hideUnsupportedEmojis", highlightedId: highlightedId)
            }
        }
        .warmFormStyle()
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
    }
}

// MARK: - 4. 外观

struct AppearanceSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Form {
            Section("实时配色预览") {
                ThemePalettePreviewStrip(
                    style: store.themeStyle,
                    seedARGB: store.customSeedARGB
                )
                .warmCardRow()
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
                .settingAnchor("themeStyle", highlightedId: highlightedId)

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
                                        .lineLimit(1)
                                }
                                .frame(maxWidth: .infinity)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
                .padding(.vertical, 2)
                .settingAnchor("themePresets", highlightedId: highlightedId)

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
                .warmCardRow()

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
                .settingAnchor("themeAppearance", highlightedId: highlightedId)
            } header: {
                Text("主题与配色")
            }

            Section("按键样式与尺寸") {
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
                .settingAnchor("keyboardHeightScalePercent", highlightedId: highlightedId)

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
                .settingAnchor("punctuationPosition", highlightedId: highlightedId)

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
                .settingAnchor("keyCornerRadiusOverride", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "按键边框",
                    note: SettingDescriptions.keyBorder,
                    isOn: $store.keyBorder
                )
                .settingAnchor("keyBorder", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "按键边缘细描边",
                    note: SettingDescriptions.keyBorderStroke,
                    isOn: $store.keyBorderStroke
                )
                .disabled(!store.keyBorder)
                .opacity(store.keyBorder ? 1.0 : 0.45)
                .settingAnchor("keyBorderStroke", highlightedId: highlightedId)
            }

            Section {
                SettingToggleRow(
                    title: "按键水波纹",
                    note: SettingDescriptions.keyRippleEffect,
                    isOn: $store.keyRippleEffect
                )
                .settingAnchor("keyRippleEffect", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "关闭过渡动画",
                    note: SettingDescriptions.disableAnimation,
                    isOn: $store.disableAnimation
                )
                .settingAnchor("disableAnimation", highlightedId: highlightedId)
            } header: {
                Text("动效")
            } footer: {
                Text("修改后重新弹出键盘即可生效；也可以在键盘的状态面板 → 主题里直接选色。")
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 5. 同步

struct SyncSettingsView: View {
    @ObservedObject var store: SettingsStore
    @ObservedObject var clipSyncVM: ClipSyncSettingsViewModel
    @ObservedObject var dictSyncVM: DictSyncViewModel
    @ObservedObject private var localNetPerm = LocalNetworkPermissionChecker.shared
    @ObservedObject private var transferManager = FileTransferManager.shared
    let highlightedId: String?

    @State private var showClearClipboardConfirm = false
    @State private var clipboardClearedNotice = false

    var body: some View {
        Form {
            Section("跨设备同步与文件") {
                NavigationLink {
                    ClipSyncSettingsView(vm: clipSyncVM)
                } label: {
                    HStack(spacing: 12) {
                        CategoryIconBadge(systemName: "doc.on.clipboard", size: 32)
                        VStack(alignment: .leading, spacing: 3) {
                            Text("剪贴板同步与配对")
                            Text(clipSyncVM.syncEnabled ? clipSyncVM.statusText : "配对码、局域网、Cloudflare、WebDAV 与 OneDrive")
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
                .settingAnchor("clipSyncEntry", highlightedId: highlightedId)

                NavigationLink {
                    TransferView()
                } label: {
                    HStack(spacing: 12) {
                        CategoryIconBadge(systemName: "paperplane.fill", size: 32)
                        VStack(alignment: .leading, spacing: 3) {
                            Text("传输文件")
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
                                .foregroundStyle(AppTheme.brandInk)
                        } else if !transferManager.receivedFiles.isEmpty {
                            Text("已收 \(transferManager.receivedFiles.count)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                .settingAnchor("transferFiles", highlightedId: highlightedId)

                HStack {
                    Text("本地网络权限")
                    Spacer()
                    Text(localNetPerm.state.title)
                        .font(.caption)
                        .foregroundStyle(localNetPerm.state.isDenied ? .red : .secondary)
                }
                .settingAnchor("localNetworkPerm", highlightedId: highlightedId)

                if localNetPerm.state.isDenied, let guide = localNetPerm.state.guidanceText {
                    Text(guide)
                        .font(.caption)
                        .foregroundStyle(.red)
                        .fixedSize(horizontal: false, vertical: true)
                        .warmCardRow()
                    Button("打开系统设置授权本地网络") {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                    .warmCardRow()
                }
            }

            Section {
                HStack {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("词库与设置同步")
                        Text("通道：\(dictSyncVM.syncChannelHint) · 上次：\(dictSyncVM.lastSyncTimeText)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    Spacer()
                    Button(dictSyncVM.isSyncing ? "同步中…" : "立即同步") {
                        dictSyncVM.syncNow()
                    }
                    .font(.subheadline.weight(.medium))
                    .buttonStyle(.bordered)
                    .disabled(dictSyncVM.isSyncing || !dictSyncVM.syncConfigured)
                }
                .warmCardRow()
                if !dictSyncVM.syncConfigured {
                    Text("还没有配置同步：先在上方「剪贴板同步与配对」里完成配对并开启云中转或 WebDAV。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .warmCardRow()
                } else if !dictSyncVM.lastSyncSummary.isEmpty {
                    Text(dictSyncVM.lastSyncSummary)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .warmCardRow()
                }
            } header: {
                Text("词库与配置")
            } footer: {
                Text("完整的 Rime 设备号、同步结果与自定义短语状态可在首页「词库」分类中查看。")
            }

            Section("本地剪贴板") {
                SettingToggleRow(
                    title: "记录剪贴板历史",
                    note: SettingDescriptions.clipboardListening,
                    isOn: $store.clipboardListening
                )
                .settingAnchor("clipboardListening", highlightedId: highlightedId)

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
                .settingAnchor("clipboardHistoryLimit", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "工具栏显示剪贴板快捷粘贴",
                    note: SettingDescriptions.clipboardSuggestion,
                    isOn: $store.clipboardSuggestionEnabled
                )
                .settingAnchor("clipboardSuggestionEnabled", highlightedId: highlightedId)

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
                .settingAnchor("clipboardItemTimeoutSec", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "剪贴板粘贴后自动返回键盘",
                    note: SettingDescriptions.clipboardReturnAfterPaste,
                    isOn: $store.clipboardReturnAfterPaste
                )
                .settingAnchor("clipboardReturnAfterPaste", highlightedId: highlightedId)

                Button(role: .destructive) {
                    showClearClipboardConfirm = true
                } label: {
                    Text(clipboardClearedNotice ? "已清空未固定剪贴板记录" : "清空未固定剪贴板记录")
                }
                .settingAnchor("clearClipboard", highlightedId: highlightedId)
            }
        }
        .warmFormStyle()
        .onAppear {
            // 从「剪贴板同步与配对」返回时刷新：配对 / 同步通道 / 剪贴板历史开关可能在那边改过
            clipSyncVM.reload()
            dictSyncVM.reload()
            if store.clipboardListening != SharedSettings.shared.clipboardListening {
                store.clipboardListening = SharedSettings.shared.clipboardListening
            }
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
    }
}

// MARK: - 6. 词库

struct DictionarySettingsView: View {
    @ObservedObject var dictSyncVM: DictSyncViewModel
    @ObservedObject var clipSyncVM: ClipSyncSettingsViewModel
    let highlightedId: String?

    var body: some View {
        Form {
            Section {
                HStack {
                    Text("同步通道")
                    Spacer()
                    Text(dictSyncVM.syncChannelHint)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
                .warmCardRow()

                HStack {
                    Text("上次同步时间")
                    Spacer()
                    Text(dictSyncVM.lastSyncTimeText)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
                .warmCardRow()

                HStack {
                    Text("本机 Rime 设备号")
                    Spacer()
                    Text(dictSyncVM.installationId)
                        .font(.system(.caption, design: .monospaced))
                        .foregroundStyle(.secondary)
                }
                .settingAnchor("dictDeviceId", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 3) {
                    Text("同步结果")
                        .font(.subheadline)
                    Text(dictSyncVM.lastSyncSummary)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .warmCardRow()

                Button {
                    dictSyncVM.syncNow()
                } label: {
                    HStack {
                        Label(dictSyncVM.isSyncing ? "正在同步词库…" : "立即同步词库与设置", systemImage: "arrow.triangle.2.circlepath")
                            .fontWeight(.medium)
                        if dictSyncVM.isSyncing {
                            Spacer()
                            ProgressView()
                        }
                    }
                }
                .disabled(dictSyncVM.isSyncing || !dictSyncVM.syncConfigured)
                .settingAnchor("dictSyncNow", highlightedId: highlightedId)

                if !dictSyncVM.syncConfigured {
                    NavigationLink {
                        ClipSyncSettingsView(vm: clipSyncVM)
                    } label: {
                        Label("前往配置云中转或 WebDAV", systemImage: "link")
                    }
                    .warmCardRow()
                }
            } header: {
                Text("词库与短语同步")
            } footer: {
                if dictSyncVM.usesCloudStore {
                    Text("将经云中转端到端加密同步用户词频（*.userdb.txt）、iOS 个人设置（_settings/ios/）与跨端共享自定义短语（_settings/shared/）。当前模式：\(RimeDictSyncManager.shared.currentMode.displayName)。")
                } else if dictSyncVM.syncConfigured {
                    Text("将经 WebDAV 同步用户词频（*.userdb.txt）、iOS 个人设置（_settings/ios/）与跨端共享自定义短语（_settings/shared/）。当前模式：\(RimeDictSyncManager.shared.currentMode.displayName)。")
                } else {
                    Text("请先在「同步 → 剪贴板同步与配对」中填写云中转地址并完成配对，或配置 WebDAV 账号与密码，即可与安卓、电脑小狼毫双向合并词库与自定义短语。")
                }
            }

            Section {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("全拼自定义短语")
                        Text("custom_phrase.txt")
                            .font(.system(.caption, design: .monospaced))
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Text(dictSyncVM.fullPhraseLineCount > 0 ? "\(dictSyncVM.fullPhraseLineCount) 条" : "未同步 / 空")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
                .settingAnchor("localCustomPhrases", highlightedId: highlightedId)

                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("双拼自定义短语")
                        Text("custom_phrase_double.txt")
                            .font(.system(.caption, design: .monospaced))
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Text(dictSyncVM.doublePhraseLineCount > 0 ? "\(dictSyncVM.doublePhraseLineCount) 条" : "未同步 / 空")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
                .warmCardRow()
            } header: {
                Text("自定义短语")
            } footer: {
                Text("在电脑或安卓端编辑自定义短语并同步后，点上方「立即同步词库与设置」即可自动合入本机 Rime 词库。")
            }
        }
        .warmFormStyle()
        .onAppear {
            dictSyncVM.reload()
        }
    }
}

// MARK: - 7. 高级

struct AdvancedSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?
    let onRefreshAll: () -> Void

    @State private var signingCopiedNotice = false
    @State private var perfLogPreview = ""
    @State private var showPerfLogSheet = false
    @State private var perfCopiedNotice = false
    @State private var reloadedNotice = false

    var body: some View {
        Form {
            Section("运行状态与签名") {
                HStack {
                    Image(systemName: store.appGroupAvailable ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                        .foregroundStyle(store.appGroupAvailable ? AppTheme.sage : AppTheme.amber)
                    Text("App Group：\(store.appGroupAvailable ? "可用" : "不可用")")
                        .fontWeight(.medium)
                    Spacer()
                    Text(store.appGroupAvailable ? "跨进程已互通" : "独立容器")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                .settingAnchor("appGroupStatus", highlightedId: highlightedId)

                Button {
                    UIPasteboard.general.string = SigningInfo.report(processName: "主 App")
                    ClipSyncManager.shared.noteSelfPasteboardWrite()
                    signingCopiedNotice = true
                    DispatchQueue.main.asyncAfter(deadline: .now() + 2.0) {
                        signingCopiedNotice = false
                    }
                } label: {
                    Label(signingCopiedNotice ? "签名诊断已复制" : "复制签名诊断", systemImage: "doc.on.doc")
                }
                .warmCardRow()

                if !store.appGroupAvailable {
                    Text("自签描述文件里没有 App Group，已改用钥匙串在主 App 与键盘之间同步设置：在这里改完后切回任意输入框、重新弹出键盘即可生效。词库等大文件仍由键盘自己同步。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .warmCardRow()
                }
            }

            Section("性能日志") {
                SettingToggleRow(
                    title: "性能日志（记录按键耗时）",
                    note: SettingDescriptions.perfLogging,
                    isOn: $store.perfLoggingEnabled
                )
                .settingAnchor("perfLogging", highlightedId: highlightedId)

                Button("查看 / 导出性能日志") {
                    perfLogPreview = KeyboardPerfMonitor.shared.readLogText(
                        sharedContainerURL: SharedSettings.shared.verifiedAppGroupContainerURL
                    )
                    showPerfLogSheet = true
                }
                .warmCardRow()

                Button("清空性能日志", role: .destructive) {
                    KeyboardPerfMonitor.shared.clearLog(
                        sharedContainerURL: SharedSettings.shared.verifiedAppGroupContainerURL
                    )
                    perfLogPreview = ""
                }
                .warmCardRow()

                if !store.appGroupAvailable {
                    Text("自签安装（没有 App Group）时，键盘的按键耗时记录在键盘自己的容器里，这里看不到。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .warmCardRow()
                }
            }

            Section("故障排查") {
                NavigationLink {
                    KeyboardDiagnosticsView()
                } label: {
                    Label("键盘几何诊断（菜单栏顶部问题）", systemImage: "ruler")
                }
                .settingAnchor("keyboardLayoutDiagnostics", highlightedId: highlightedId)

                Button {
                    onRefreshAll()
                    reloadedNotice = true
                    DispatchQueue.main.asyncAfter(deadline: .now() + 1.8) {
                        reloadedNotice = false
                    }
                } label: {
                    Label(reloadedNotice ? "已重新读取设置" : "重新读取本机设置", systemImage: "arrow.clockwise")
                }
                .settingAnchor("reloadSettings", highlightedId: highlightedId)
            }
        }
        .warmFormStyle()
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
            .tint(AppTheme.brand)
        }
    }
}

// MARK: - 8. 关于

struct AboutSettingsView: View {
    let highlightedId: String?

    private var shortVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?"
    }

    private var buildVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "?"
    }

    var body: some View {
        Form {
            Section {
                HStack(spacing: 14) {
                    IfboardLogoBadge(size: 56)
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Ifboard for iOS")
                            .font(.title3.weight(.semibold))
                        Text("版本 \(shortVersion)（Build \(buildVersion)）")
                            .font(.system(.caption, design: .monospaced))
                            .foregroundStyle(.secondary)
                        Text("内置 Rime 引擎、雾凇拼音、小鹤双拼与跨设备端到端加密同步。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.vertical, 6)
                .settingAnchor("aboutVersion", highlightedId: highlightedId)

                if let url = URL(string: "https://github.com/Wlaina/Ifboard") {
                    Link(destination: url) {
                        HStack {
                            Label("GitHub 开源仓库", systemImage: "safari")
                            Spacer()
                            Image(systemName: "arrow.up.right")
                                .font(.caption)
                                .foregroundStyle(.tertiary)
                        }
                    }
                    .warmCardRow()
                }
            }

            Section("开源许可") {
                VStack(alignment: .leading, spacing: 8) {
                    Text("输入引擎：Rime / librime（BSD-3-Clause）")
                    Text("词库与方案：雾凇拼音 rime-ice（全拼、小鹤双拼、英文混输）")
                    Text("动态配色：Material Color Utilities HCT 色板算法")
                }
                .font(.caption)
                .foregroundStyle(.secondary)
                .padding(.vertical, 4)
                .warmCardRow()
            }
        }
        .warmFormStyle()
    }
}
