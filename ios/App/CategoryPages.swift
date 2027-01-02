import SwiftUI
import UIKit

/// 分类详情路由分发器：自动处理搜索跳转后的锚点滚动与短暂暖橙高亮
struct CategoryDetailRouter: View {
    let route: CategoryRoute
    @ObservedObject var store: SettingsStore
    @ObservedObject var clipSyncVM: ClipSyncSettingsViewModel
    @ObservedObject var dictSyncVM: DictSyncViewModel
    let isKeyboardEnabled: Bool
    let onOpenSyncWizard: () -> Void
    let onOpenGuide: () -> Void
    let onRefreshAll: () -> Void

    /// 这些设置在下一级页面里，或者要先选了别的才出现，搜索时定位到能找到它的那一行
    private static let entry = [
        "pickerSchemas": "schema", "rimeFullShape": "schema", "rimeTraditionalization": "schema",
        "keyCornerRadiusOverride": "letterKeyShape", "keyPillShape": "letterKeyShape",
        "swapSymbolNumberKey": "splitSymbolNumberKey", "splitKeyShape": "splitSymbolNumberKey",
        "fuzzyZhChSh": "fuzzy", "fuzzyEnEng": "fuzzy", "fuzzyInIng": "fuzzy", "fuzzyExactFirst": "fuzzy",
    ]

    @State private var highlightedId: String?
    @State private var didApplyHighlight = false

    var body: some View {
        ScrollViewReader { proxy in
            destinationContent
                .navigationTitle(route.category.title)
                .navigationBarTitleDisplayMode(.large)
                .onAppear {
                    // 从下级页面返回时不再重复滚动和闪烁
                    guard !didApplyHighlight, let targetId = route.highlightSettingId.map({ Self.entry[$0] ?? $0 }) else { return }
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
        case .common, .languages, .dictionary, .candidates, .translate, .gestures, .keys, .feedback:
            inputContent
        default:
            otherContent
        }
    }

    @ViewBuilder
    private var inputContent: some View {
        switch route.category {
        case .languages: LanguagesSettingsView(store: store, highlightedId: highlightedId)
        case .dictionary: DictionarySettingsView(store: store, dictSyncVM: dictSyncVM, highlightedId: highlightedId)
        case .candidates: CandidatesSettingsView(store: store, highlightedId: highlightedId)
        case .translate: TranslateSettingsView(store: store, highlightedId: highlightedId)
        case .gestures: GesturesSettingsView(store: store, highlightedId: highlightedId)
        case .keys: KeysSettingsView(store: store, highlightedId: highlightedId)
        case .feedback: FeedbackSettingsView(store: store, highlightedId: highlightedId)
        default: CommonSettingsView(isKeyboardEnabled: isKeyboardEnabled, highlightedId: highlightedId)
        }
    }

    @ViewBuilder
    private var otherContent: some View {
        switch route.category {
        case .toolbar: ToolbarSettingsView(store: store, highlightedId: highlightedId)
        case .autofill: AutofillSettingsView(store: store, highlightedId: highlightedId)
        case .tablet: TabletSettingsView(store: store, highlightedId: highlightedId)
        case .appearance: AppearanceSettingsView(store: store, highlightedId: highlightedId)
        case .keyStyle: KeyStyleSettingsView(store: store, highlightedId: highlightedId)
        case .size: SizeSettingsView(store: store, highlightedId: highlightedId)
        case .clipboard, .sync: sharingContent
        default: dataContent
        }
    }

    @ViewBuilder
    private var sharingContent: some View {
        if route.category == .clipboard {
            ClipboardSettingsView(store: store, clipSyncVM: clipSyncVM, onOpenSyncWizard: onOpenSyncWizard, highlightedId: highlightedId)
        } else {
            SyncTransferSettingsView(
                store: store,
                clipSyncVM: clipSyncVM,
                dictSyncVM: dictSyncVM,
                onOpenSyncWizard: onOpenSyncWizard,
                highlightedId: highlightedId
            )
        }
    }

    @ViewBuilder
    private var dataContent: some View {
        switch route.category {
        case .backup: BackupRestoreView(store: store, onRestored: onRefreshAll)
        case .advanced: AdvancedSettingsView(store: store, highlightedId: highlightedId, onRefreshAll: onRefreshAll)
        default:
            AboutSettingsView(
                store: store,
                dictSyncVM: dictSyncVM,
                onOpenGuide: onOpenGuide,
                onRefreshAll: onRefreshAll,
                highlightedId: highlightedId
            )
        }
    }
}

// MARK: - 启用与权限

struct CommonSettingsView: View {
    let isKeyboardEnabled: Bool
    let highlightedId: String?

    @ObservedObject private var localNetPerm = LocalNetworkPermissionChecker.shared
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
                            .font(.footnote)
                            .foregroundStyle(AppTheme.muted)
                    }
                }
                .settingAnchor("enableKeyboard", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 6) {
                    Text("1. 打开「设置 → 通用 → 键盘 → 键盘 → 添加新键盘」，选择 Ifboard。")
                        .font(.subheadline)
                    Text("2. 点进 Ifboard，打开「允许完全访问」（触感反馈、跳转设置、多设备同步需要）。")
                        .font(.subheadline)
                }
                .warmCardRow()

                Button {
                    if let url = URL(string: UIApplication.openSettingsURLString) {
                        UIApplication.shared.open(url)
                    }
                } label: {
                    Label("打开本 App 的系统设置", systemImage: "gear")
                        .font(.body.weight(.medium))
                }
                .warmCardRow()
            } header: {
                SectionTitle("启用键盘")
            }

            Section {
                TextField("普通输入测试（试试 hi.there / ab.com / 3.14）", text: $sample)
                    .settingAnchor("tryInput", highlightedId: highlightedId)
                SecureField("密码框测试（顶部自动显示数字行）", text: $samplePassword)
                    .warmCardRow()
            } header: {
                SectionTitle("试一试")
            }

            Section(header: SectionTitle("系统权限")) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("本地网络")
                        Spacer()
                        Text(localNetPerm.state.title)
                            .font(.footnote)
                            .foregroundStyle(localNetPerm.state.isDenied ? .red : .secondary)
                    }
                    Text(localNetPerm.state.guidanceText ?? "在同一个 Wi-Fi 下和电脑直接传剪贴板、文件时要用")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .settingAnchor("localNetworkPerm", highlightedId: highlightedId)
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 输入方案与语言

struct LanguagesSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    private var enabledLayoutsSummary: String {
        let names = store.enabledKeyboardLayouts.compactMap { KeyboardCatalog.findLayout($0)?.spaceLabel }
        if names.isEmpty { return "English" }
        return names.prefix(3).joined(separator: "、") + (names.count > 3 ? " 等 \(names.count) 个" : "")
    }

    private var fuzzySummary: String {
        let on = [store.fuzzyZhChSh ? "zh / z" : nil, store.fuzzyInIng ? "in / ing" : nil, store.fuzzyEnEng ? "en / eng" : nil].compactMap { $0 }
        return on.isEmpty ? "分不清 zh / z、in / ing、en / eng 时开启" : "已打开：" + on.joined(separator: "、")
    }

    var body: some View {
        Form {
            Section(header: SectionTitle("中文")) {
                NavigationLink {
                    SchemaSettingsView(store: store, highlightedId: highlightedId)
                } label: {
                    SettingLinkLabel(title: "输入方案", note: "正在用：\(store.schema.displayName)")
                }
                .settingAnchor("schema", highlightedId: highlightedId)

                NavigationLink {
                    FuzzySettingsView(store: store, highlightedId: highlightedId)
                } label: {
                    SettingLinkLabel(title: "模糊音", note: fuzzySummary)
                }
                .settingAnchor("fuzzy", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("语言和键盘")) {
                NavigationLink {
                    LanguageLayoutsView(store: store)
                } label: {
                    SettingLinkLabel(title: "添加语言和键盘", note: "已启用 \(store.enabledKeyboardLayouts.count) 个：\(enabledLayoutsSummary)")
                }
                .settingAnchor("englishLayout", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("标点")) {
                SettingToggleRow(
                    title: "打中文时用英文标点",
                    note: SettingDescriptions.asciiPunct,
                    isOn: $store.rimeAsciiPunct
                )
                .settingAnchor("rimeAsciiPunct", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "成对符号自动补全",
                    note: SettingDescriptions.autoPairSymbols,
                    isOn: $store.autoPairSymbols
                )
                .settingAnchor("autoPairSymbols", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("英文辅助")) {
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

            Section(header: SectionTitle("切换语言")) {
                SettingToggleRow(
                    title: "显示语言切换键",
                    note: SettingDescriptions.showLangSwitchKey,
                    isOn: $store.showLangSwitchKey
                )
                .settingAnchor("showLangSwitchKey", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 4) {
                    Picker("语言切换键行为", selection: $store.langSwitchKeyBehavior) {
                        ForEach(LangSwitchKeyBehavior.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.langSwitchKeyBehavior)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("langSwitchKeyBehavior", highlightedId: highlightedId)
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 输入方案

struct SchemaSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    @State private var expandedCategories: Set<RimeSchemaCategory> = [SharedSettings.shared.selectedSchema.category]
    @State private var pickerSchemasExpanded = false

    private func schemaRow(_ item: RimeSchema) -> some View {
        Button {
            store.schema = item
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.displayName)
                        .foregroundStyle(Color.primary)
                    Text(item.note)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                Spacer()
                if store.schema == item {
                    Image(systemName: "checkmark")
                        .font(.body.weight(.semibold))
                        .foregroundStyle(AppTheme.brand)
                }
            }
        }
    }

    var body: some View {
        Form {
            Section(header: SectionTitle("输入方案")) {
                ForEach(RimeSchemaCategory.pinyin.schemas) { item in
                    if item == .rimeIce {
                        schemaRow(item).settingAnchor("schema", highlightedId: highlightedId)
                    } else {
                        schemaRow(item).warmCardRow()
                    }
                }
                ForEach(RimeSchemaCategory.allCases.filter { $0 != .pinyin }) { category in
                    DisclosureGroup(isExpanded: Binding(
                        get: { expandedCategories.contains(category) },
                        set: { if $0 { expandedCategories.insert(category) } else { expandedCategories.remove(category) } }
                    )) {
                        ForEach(category.schemas) { schemaRow($0) }
                    } label: {
                        HStack {
                            Text(category.rawValue)
                            Spacer()
                            Text(store.schema.category == category ? store.schema.shortName : "\(category.schemas.count) 种")
                                .font(.footnote)
                                .foregroundStyle(store.schema.category == category ? AppTheme.brandInk : AppTheme.muted)
                        }
                    }
                    .warmCardRow()
                }

                // 长按中/英键（iPad 是地球键旁的中/英键）或空格键时弹出的方案（对应安卓「启用的方案」）
                DisclosureGroup(isExpanded: $pickerSchemasExpanded) {
                    ForEach(RimeSchema.allCases) { item in
                        Toggle(isOn: Binding(
                            get: { store.pickerSchemas.contains(item) },
                            set: { on in
                                var list = store.pickerSchemas
                                if on {
                                    if !list.contains(item) { list.append(item) }
                                } else {
                                    list.removeAll { $0 == item }
                                }
                                // 至少留一个
                                guard !list.isEmpty else { return }
                                store.pickerSchemas = list
                                // 关掉的正好是正在用的：换成还开着的，不然菜单里还会有它
                                if !list.contains(store.schema) {
                                    let last = SharedSettings.shared.lastDoublePinyinSchema
                                    store.schema = list.contains(last) ? last : list[0]
                                }
                            }
                        )) {
                            Text(item == .rimeIce ? "全拼" : item.displayName)
                        }
                        .disabled(store.pickerSchemas == [item])
                    }
                    Text("长按中/英键或空格键时，只列出这里打开的方案，另有「英文」。上面选用的方案会自动打开；关掉正在用的，会换成还开着的那个。中/英键设成「切换方案」时也只在这些方案之间切换。")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                        .fixedSize(horizontal: false, vertical: true)
                } label: {
                    HStack {
                        Text("长按时可选的方案")
                        Spacer()
                        Text("\(store.pickerSchemas.count) 个")
                            .font(.footnote)
                            .foregroundStyle(AppTheme.muted)
                    }
                }
                .settingAnchor("pickerSchemas", highlightedId: highlightedId)
            }

            Section {
                SettingToggleRow(
                    title: "输出繁体字",
                    note: SettingDescriptions.traditionalization,
                    isOn: $store.rimeTraditionalization
                )
                .settingAnchor("rimeTraditionalization", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "全角模式",
                    note: SettingDescriptions.fullShape,
                    isOn: $store.rimeFullShape
                )
                .settingAnchor("rimeFullShape", highlightedId: highlightedId)
            } header: {
                SectionTitle("输出的字")
            } footer: {
                Text("重新弹出键盘后生效。")
            }
        }
        .warmFormStyle()
        .navigationTitle("输入方案")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - 模糊音

struct FuzzySettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Form {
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

                SettingToggleRow(
                    title: "原音优先（模糊音不抢首位）",
                    note: SettingDescriptions.fuzzyExactFirst,
                    isOn: $store.fuzzyExactFirst
                )
                .settingAnchor("fuzzyExactFirst", highlightedId: highlightedId)
            } header: {
                SectionTitle("模糊音")
            } footer: {
                Text("选中后两边互通，全拼和全部双拼方案都生效。")
            }
        }
        .warmFormStyle()
        .navigationTitle("模糊音")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - 词库与联想

struct DictionarySettingsView: View {
    @ObservedObject var store: SettingsStore
    @ObservedObject var dictSyncVM: DictSyncViewModel
    let highlightedId: String?

    var body: some View {
        Form {
            Section(header: SectionTitle("拼音词库")) {
                NavigationLink {
                    DictionaryManagerView(store: store, dictSyncVM: dictSyncVM)
                } label: {
                    SettingLinkLabel(
                        title: "词库管理",
                        note: "统一查看用户词库占用、编辑自定义短语及管理外语词典（含西班牙语）"
                    )
                }
                .settingAnchor("dictionaryManager", highlightedId: highlightedId)

                PickerRow(
                    title: "当前拼音词库",
                    note: SettingDescriptions.pinyinDict,
                    selection: $store.pinyinDict,
                    options: PinyinDict.allCases.map { ($0, $0 == .ice ? "雾凇拼音（默认）" : $0.displayName) }
                )
                .settingAnchor("pinyinDict", highlightedId: highlightedId)

                GrammarModelRow()
                    .settingAnchor("grammarModel", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("联想与短语")) {
                NavigationLink {
                    QuickPhrasesView()
                } label: {
                    SettingLinkLabel(
                        title: "常用语",
                        note: "常用回复、地址或模板，支持多行文本与拖拽排序"
                    )
                }
                .settingAnchor("quickPhrases", highlightedId: highlightedId)

                NavigationLink {
                    EmailSuffixSettingsView(store: store)
                } label: {
                    SettingLinkLabel(
                        title: "邮箱后缀",
                        note: store.emailSuffixEnabled ? "输入 @ 自动提示常用及自定义邮箱后缀" : "已关闭"
                    )
                }
                .settingAnchor("emailSuffix", highlightedId: highlightedId)

                NavigationLink {
                    PersonalCompletionsView()
                } label: {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("个人补全词条")
                            Text("常用邮箱、带数字的词条或缩写，打前 4 位自动提示")
                                .font(.footnote)
                                .foregroundStyle(AppTheme.muted)
                        }
                    }
                }
                .settingAnchor("personalCompletions", highlightedId: highlightedId)

                NavigationLink {
                    LearnedWordsView()
                } label: {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("学到的词")
                            Text("分「中文」「英文」查看和删除自动学到的词")
                                .font(.footnote)
                                .foregroundStyle(AppTheme.muted)
                        }
                    }
                }
                .settingAnchor("learnedWords", highlightedId: highlightedId)
            }

            Section {
                NavigationLink {
                    CustomPhraseEditorView(kind: .fullPinyin) {
                        dictSyncVM.reload()
                    }
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("全拼自定义短语")
                                .foregroundStyle(Color.primary)
                            Text("custom_phrase.txt")
                                .font(.system(.caption, design: .monospaced))
                                .foregroundStyle(AppTheme.muted)
                        }
                        Spacer()
                        Text(dictSyncVM.fullPhraseLineCount > 0 ? "\(dictSyncVM.fullPhraseLineCount) 条" : "未添加 / 空")
                            .font(.footnote)
                            .foregroundStyle(AppTheme.muted)
                    }
                }
                .settingAnchor("localCustomPhrases", highlightedId: highlightedId)

                NavigationLink {
                    CustomPhraseEditorView(kind: .doublePinyin) {
                        dictSyncVM.reload()
                    }
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("双拼自定义短语")
                                .foregroundStyle(Color.primary)
                            Text("custom_phrase_double.txt")
                                .font(.system(.caption, design: .monospaced))
                                .foregroundStyle(AppTheme.muted)
                        }
                        Spacer()
                        Text(dictSyncVM.doublePhraseLineCount > 0 ? "\(dictSyncVM.doublePhraseLineCount) 条" : "未添加 / 空")
                            .font(.footnote)
                            .foregroundStyle(AppTheme.muted)
                    }
                }
                .warmCardRow()
            } header: {
                SectionTitle("自定义短语")
            } footer: {
                Text("可直接点进编辑、导入与导出，也可在电脑或安卓端编辑后通过「同步与传输」合并到本机。")
            }
        }
        .warmFormStyle()
        .onAppear {
            dictSyncVM.reload()
        }
    }
}

// MARK: - 候选与表情

struct CandidatesSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Form {
            Section(header: SectionTitle("候选栏")) {
                SettingToggleRow(
                    title: "候选词后面显示拼音",
                    note: SettingDescriptions.candidateShowPinyin,
                    isOn: $store.candidateShowPinyin
                )
                .settingAnchor("candidateShowPinyin", highlightedId: highlightedId)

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
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("expandedCandidateGridSpan", highlightedId: highlightedId)

                PickerRow(title: "展开候选词样式", note: SettingDescriptions.expandedCandidateStyle, selection: $store.expandedCandidateStyle, options: ExpandedCandidateStyle.allCases.map { ($0, $0.displayName) })
                    .settingAnchor("expandedCandidateStyle", highlightedId: highlightedId)

                PickerRow(title: "横向候选词样式", note: SettingDescriptions.candidateFill, selection: $store.candidateFill, options: CandidateFill.allCases.map { ($0, $0.displayName) })
                    .settingAnchor("candidateFill", highlightedId: highlightedId)

                SliderRow(
                    title: "候选词字号",
                    note: SettingDescriptions.candidateFontSize,
                    value: $store.candidateFontSize,
                    range: Double(CandidateFontMetrics.minSize)...Double(CandidateFontMetrics.maxSize),
                    step: 1,
                    unit: " pt"
                )
                .settingAnchor("candidateFontSize", highlightedId: highlightedId)

                PickerRow(
                    title: "候选词粗细",
                    note: SettingDescriptions.candidateFontWeight,
                    selection: $store.candidateFontWeight,
                    options: CandidateFontWeight.allCases.map { ($0, $0.displayName) }
                )
                .settingAnchor("candidateFontWeight", highlightedId: highlightedId)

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
            }

            Section(header: SectionTitle("表情与符号")) {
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
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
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
    }
}

// MARK: - 滑行与手势

struct GesturesSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    @State private var showClearGlideAlert = false
    @State private var glideLearnedCount = 0

    var body: some View {
        Form {
            Section(header: SectionTitle("滑行输入")) {
                SettingToggleRow(
                    title: "滑行输入",
                    note: SettingDescriptions.glideTyping,
                    isOn: $store.glideTyping
                )
                .settingAnchor("glideTyping", highlightedId: highlightedId)

                GlideSensitivityRow(store: store)
                    .settingAnchor("glideStartSensitivity", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "显示滑行轨迹",
                    note: SettingDescriptions.glideTypingTrail,
                    isOn: $store.glideTypingTrail
                )
                .disabled(!store.glideTyping)
                .opacity(store.glideTyping ? 1.0 : 0.45)
                .settingAnchor("glideTypingTrail", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "退格删掉整个滑行词",
                    note: SettingDescriptions.glideDeleteWord,
                    isOn: $store.glideDeleteWord
                )
                .disabled(!store.glideTyping)
                .opacity(store.glideTyping ? 1.0 : 0.45)
                .settingAnchor("glideDeleteWord", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "记住滑错的词",
                    note: SettingDescriptions.glideLearn,
                    isOn: $store.glideLearn
                )
                .disabled(!store.glideTyping)
                .opacity(store.glideTyping ? 1.0 : 0.45)
                .settingAnchor("glideLearn", highlightedId: highlightedId)

                Button("清空滑行学习记录") {
                    glideLearnedCount = store.glideLearnedCount()
                    showClearGlideAlert = true
                }
                .disabled(!store.glideTyping)
                .settingAnchor("glideLearnClear", highlightedId: highlightedId)
                .alert("清空滑行学习记录", isPresented: $showClearGlideAlert) {
                    if glideLearnedCount > 0 {
                        Button("清空", role: .destructive) { store.clearGlideLearned() }
                    }
                    Button(glideLearnedCount > 0 ? "取消" : "好", role: .cancel) {}
                } message: {
                    Text(glideLearnedCount > 0 ? "已经记住 \(glideLearnedCount) 个词的滑法，清空后重新学。" : "还没有学到。滑错时删掉，再打出想要的词，就会记住。")
                }
            }

            Section(header: SectionTitle("候选词")) {
                VStack(alignment: .leading, spacing: 4) {
                    Picker("候选栏下滑", selection: $store.candidatePullAction) {
                        ForEach(CandidatePullAction.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.candidatePullAction)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("candidatePullAction", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 4) {
                    Picker("左右滑动选候选词", selection: $store.candidateSlideArea) {
                        ForEach(CandidateSlideArea.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.candidateSlideArea)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("candidateSlideArea", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("空格键")) {
                VStack(alignment: .leading, spacing: 4) {
                    Picker("长按空格键行为", selection: $store.spaceLongPressBehavior) {
                        ForEach(SpaceLongPressBehavior.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.spaceLongPressBehavior)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("spaceLongPressBehavior", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "在空格键上滑动移动光标",
                    note: SettingDescriptions.spaceSwipeMoveCursor,
                    isOn: $store.spaceSwipeMoveCursor
                )
                .settingAnchor("spaceSwipeMoveCursor", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("字母键")) {
                NavigationLink {
                    KeySwipeSettingsView(store: store)
                } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        HStack {
                            Text("字母键上滑 / 下滑")
                            Spacer()
                            Text(store.keySwipeEnabled ? "已开启" : "已关闭")
                                .font(.footnote)
                                .foregroundStyle(AppTheme.muted)
                        }
                        Text(store.keySwipeSummaryText)
                            .font(.footnote)
                            .foregroundStyle(AppTheme.muted)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(.vertical, 2)
                }
                .settingAnchor("keySwipeActions", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 4) {
                    Picker("往哪个方向滑", selection: $store.swipeSymbolDirection) {
                        ForEach(SwipeSymbolDirection.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.swipeSymbolDirection)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("swipeSymbolDirection", highlightedId: highlightedId)
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 按键与纠错

struct KeysSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    @State private var showTouchModelAlert = false

    var body: some View {
        Form {
            Section(header: SectionTitle("防误触")) {
                VStack(alignment: .leading, spacing: 4) {
                    Picker("盲打纠正", selection: $store.smartTarget) {
                        ForEach(SmartTargetLevel.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.smartTarget)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("smartTarget", highlightedId: highlightedId)

                Button {
                    showTouchModelAlert = true
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("触摸习惯（邻键纠错）")
                                .foregroundStyle(Color.primary)
                            Text(store.touchModelSummaryText)
                                .font(.footnote)
                                .foregroundStyle(AppTheme.muted)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        Spacer()
                        Image(systemName: "chevron.right")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.tertiary)
                    }
                }
                .settingAnchor("touchModel", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "26 键快打纠错优化",
                    note: SettingDescriptions.fastTypingCorrection,
                    isOn: $store.fastTypingCorrection
                )
                .settingAnchor("fastTypingCorrection", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "边缘空白并入边缘按键",
                    note: SettingDescriptions.expandKeypressArea,
                    isOn: $store.expandKeypressArea
                )
                .settingAnchor("expandKeypressArea", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("按键")) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("长按延迟")
                        Spacer()
                        Text("\(Int(store.longPressDelayMs.rounded())) ms")
                            .foregroundStyle(AppTheme.muted)
                            .monospacedDigit()
                    }
                    Slider(value: $store.longPressDelayMs, in: 100...700, step: 10)
                    Text(SettingDescriptions.longPressDelay)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("longPressDelayMs", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "键帽始终显示大写字母",
                    note: SettingDescriptions.keepLettersUppercase,
                    isOn: $store.keepLettersUppercase
                )
                .settingAnchor("keepLettersUppercase", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "打拼音时大写键变成「分词」",
                    note: SettingDescriptions.capsSeparator,
                    isOn: $store.capsSeparator
                )
                .settingAnchor("capsSeparator", highlightedId: highlightedId)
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

// MARK: - 声音与振动

struct FeedbackSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Form {
            Section(header: SectionTitle("振动")) {
                SettingToggleRow(
                    title: "按键振动反馈",
                    note: SettingDescriptions.hapticOnKeyPress,
                    isOn: $store.hapticOnKeyPress
                )
                .settingAnchor("hapticOnKeyPress", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("按键振动强度")
                        Spacer()
                        Text("\(Int((store.hapticIntensity * 100.0).rounded()))%")
                            .foregroundStyle(AppTheme.muted)
                            .monospacedDigit()
                    }
                    Slider(value: $store.hapticIntensity, in: 0.2...1.0, step: 0.05)
                    Text(SettingDescriptions.hapticIntensity)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .disabled(!store.hapticOnKeyPress)
                .opacity(store.hapticOnKeyPress ? 1.0 : 0.45)
                .settingAnchor("hapticIntensity", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 4) {
                    Picker("振动手感", selection: $store.hapticStyle) {
                        ForEach(HapticStyle.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.hapticStyle)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .onChange(of: store.hapticStyle) { style in
                    UIImpactFeedbackGenerator(style: style.impact).impactOccurred(intensity: CGFloat(store.hapticIntensity))
                }
                .disabled(!store.hapticOnKeyPress)
                .opacity(store.hapticOnKeyPress ? 1.0 : 0.45)
                .settingAnchor("hapticStyle", highlightedId: highlightedId)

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
            }

            Section(header: SectionTitle("按键音")) {
                SettingToggleRow(
                    title: "按键音",
                    note: SettingDescriptions.soundOnKeyPress,
                    isOn: $store.soundOnKeyPress
                )
                .settingAnchor("soundOnKeyPress", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("按键气泡")) {
                SettingToggleRow(
                    title: "按键时弹出字符气泡",
                    note: SettingDescriptions.popupOnKeyPress,
                    isOn: $store.popupOnKeyPress
                )
                .settingAnchor("popupOnKeyPress", highlightedId: highlightedId)
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 菜单栏与面板

struct ToolbarSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Form {
            Section {
                NavigationLink {
                    MenuTilesView(store: store)
                } label: {
                    SettingLinkLabel(title: "调整菜单里的磁贴", note: "拖动换位置，不用的可以藏起来")
                }
                .settingAnchor("menuTiles", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "默认展开工具栏",
                    note: SettingDescriptions.expandToolbarByDefault,
                    isOn: $store.expandToolbarByDefault
                )
                .settingAnchor("expandToolbarByDefault", highlightedId: highlightedId)
            } header: {
                SectionTitle("菜单栏")
            } footer: {
                Text("也可以直接打开键盘上的菜单，按住磁贴拖动。")
            }

            Section(header: SectionTitle("面板")) {
                SettingToggleRow(
                    title: "面板返回键放在右边",
                    note: SettingDescriptions.panelBackRight,
                    isOn: $store.panelBackRight
                )
                .settingAnchor("panelBackRight", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "记住上次用的数字键盘",
                    note: SettingDescriptions.rememberNumberPad,
                    isOn: $store.rememberNumberPad
                )
                .settingAnchor("rememberNumberPad", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "切换输入框时重置到字母键盘",
                    note: SettingDescriptions.resetKeyboardOnFocusChange,
                    isOn: $store.resetKeyboardOnFocusChange
                )
                .settingAnchor("resetKeyboardOnFocusChange", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("键盘形态")) {
                VStack(alignment: .leading, spacing: 4) {
                    Picker("单手模式", selection: $store.oneHandedMode) {
                        ForEach(OneHandedMode.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.oneHandedMode)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("oneHandedMode", highlightedId: highlightedId)
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 密码与自动填充

struct AutofillSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Form {
            Section {
                SettingToggleRow(
                    title: "密码框工具栏显示数字行",
                    note: SettingDescriptions.toolbarNumRowOnPassword,
                    isOn: $store.toolbarNumRowOnPassword
                )
                .settingAnchor("toolbarNumRowOnPassword", highlightedId: highlightedId)
            } header: {
                SectionTitle("密码框")
            } footer: {
                Text("账号和密码的自动填充由 iPhone 自己负责，会显示在系统键盘上，第三方键盘拿不到。")
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 平板（仅 iPad 出现）

struct TabletSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Form {
            Section(header: SectionTitle("排法")) {
                SettingToggleRow(
                    title: "和系统键盘一样的排法",
                    note: SettingDescriptions.ipadNativeLayout,
                    isOn: $store.ipadNativeLayout
                )
                .settingAnchor("ipadNativeLayout", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("双指手势")) {
                SettingToggleRow(
                    title: "双指滑动移动光标",
                    note: SettingDescriptions.ipadTwoFingerCursor,
                    isOn: $store.ipadTwoFingerCursorEnabled
                )
                .settingAnchor("ipadTwoFingerCursor", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 4) {
                    Picker("双指手势灵敏度", selection: $store.ipadGestureSensitivity) {
                        Text("低（更防误触）").tag(TabletTwoFingerGestureEngine.Sensitivity.low)
                        Text("标准（默认）").tag(TabletTwoFingerGestureEngine.Sensitivity.standard)
                        Text("高（更灵敏）").tag(TabletTwoFingerGestureEngine.Sensitivity.high)
                    }
                    Text(SettingDescriptions.ipadGestureSensitivity)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("ipadGestureSensitivity", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("左右分体键盘")) {
                SettingToggleRow(
                    title: "左右分体键盘",
                    note: SettingDescriptions.ipadSplitKeyboard,
                    isOn: $store.ipadSplitKeyboardEnabled
                )
                .settingAnchor("ipadSplitKeyboard", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("中间空多宽")
                        Spacer()
                        Text("\(Int(store.ipadSplitGapPercent.rounded()))%")
                            .foregroundStyle(AppTheme.muted)
                            .monospacedDigit()
                    }
                    Slider(value: $store.ipadSplitGapPercent, in: 16...38, step: 2)
                    Text(SettingDescriptions.ipadSplitGap)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .disabled(!store.ipadSplitKeyboardEnabled)
                .opacity(store.ipadSplitKeyboardEnabled ? 1.0 : 0.45)
                .settingAnchor("ipadSplitGap", highlightedId: highlightedId)

                SettingToggleRow(title: "分开后两边都有 G 和 V", note: SettingDescriptions.splitTwins, isOn: $store.splitTwins)
                    .settingAnchor("splitTwins", highlightedId: highlightedId)
            }

            Section {
                SettingToggleRow(
                    title: "滑行输入",
                    note: SettingDescriptions.ipadGlideNote,
                    isOn: $store.glideTyping
                )
                .settingAnchor("ipadGlideTyping", highlightedId: highlightedId)
            } header: {
                SectionTitle("滑行输入")
            } footer: {
                Text("和「滑行与手势」里的是同一个开关。左右分开时先停用，合起来后恢复。")
            }

            Section(header: SectionTitle("手势怎么用")) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("• 双指同向滑动，或双指按住约 0.3 秒后滑动：上下左右移动光标。")
                    Text("• 双指反向拉开：把键盘分成左右两半（T G B 在左，Y H N 在右，空格两侧都有）。")
                    Text("• 双指捏合：合回完整键盘。光标与分体手势先判方向再触发，互不干扰。")
                    Text("• 当系统将键盘切换为窄宽浮动小键盘时，自动按手机连续布局显示。")
                }
                .font(.footnote)
                .foregroundStyle(AppTheme.muted)
                .padding(.vertical, 2)
                .warmCardRow()
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 主题与颜色

struct AppearanceSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Form {
            Section(header: SectionTitle("颜色")) {
                AccentPickerRow(store: store)
                    .settingAnchor("appAccent", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "软件和键盘用同一个颜色",
                    note: SettingDescriptions.unifiedColor,
                    isOn: $store.unifiedColor
                )
                .settingAnchor("unifiedColor", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("键盘皮肤")) {
                ThemePalettePreviewStrip(
                    style: store.unifiedColor ? .custom : store.themeStyle,
                    seedARGB: store.unifiedColor ? store.accentSeedARGB : store.customSeedARGB
                )
                .warmCardRow()

                if store.unifiedColor {
                    Text("键盘现在跟着主色，上面是预览。想单独选皮肤，先关掉「软件和键盘用同一个颜色」")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                        .warmCardRow()
                }

                if !store.unifiedColor {
                VStack(alignment: .leading, spacing: 6) {
                    Picker("皮肤", selection: $store.themeStyle) {
                        ForEach(KeyboardThemeStyle.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    .pickerStyle(.segmented)
                    Text(SettingDescriptions.themeStyle)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("themeStyle", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 8) {
                    Text("预设颜色")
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
                                        .font(.footnote)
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
                        "自定义颜色",
                        selection: store.customSeedColorBinding,
                        supportsOpacity: false
                    )
                    Text(SharedSettings.formatHexRGB(store.customSeedARGB))
                        .font(.caption.monospaced())
                        .foregroundStyle(AppTheme.muted)
                }
                .warmCardRow()

                SettingToggleRow(
                    title: "键盘菜单用主色",
                    note: SettingDescriptions.accentOnKeyboard,
                    isOn: $store.accentOnKeyboard
                )
                .settingAnchor("accentOnKeyboard", highlightedId: highlightedId)
                }

                VStack(alignment: .leading, spacing: 4) {
                    Picker("深浅外观", selection: $store.themeAppearance) {
                        ForEach(KeyboardThemeAppearance.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.themeAppearance)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("themeAppearance", highlightedId: highlightedId)
            }

            BorderBeamSection(store: store, highlightedId: highlightedId)

            Section {
                SettingToggleRow(
                    title: "关闭过渡动画",
                    note: SettingDescriptions.disableAnimation,
                    isOn: $store.disableAnimation
                )
                .settingAnchor("disableAnimation", highlightedId: highlightedId)
            } header: {
                SectionTitle("动画")
            } footer: {
                Text("改完重新弹出键盘就生效。")
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 按键样式

struct KeyStyleSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Form {
            Section(header: SectionTitle("形状")) {
                PickerRow(title: "字母键盘按键形状", note: SettingDescriptions.letterKeyShape, selection: $store.letterKeyShape, options: LetterKeyShape.allCases.map { ($0, $0.displayName) })
                    .settingAnchor("letterKeyShape", highlightedId: highlightedId)

                if store.letterKeyShape == .custom {
                VStack(alignment: .leading, spacing: 4) {
                    Picker("按键圆角大小", selection: $store.keyCornerRadiusOverride) {
                        Text("自动（6~7pt）").tag(0)
                        Text("方角").tag(-1)
                        Text("4 pt（偏方）").tag(4)
                        Text("6 pt（紧凑）").tag(6)
                        Text("8 pt（圆润）").tag(8)
                        Text("12 pt（大圆角）").tag(12)
                        Text("22 pt（药丸）").tag(22)
                    }
                    Text(SettingDescriptions.keyCornerRadius)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("keyCornerRadiusOverride", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "回车和 ?123 用胶囊形",
                    note: SettingDescriptions.keyPillShape,
                    isOn: $store.keyPillShape
                )
                .settingAnchor("keyPillShape", highlightedId: highlightedId)
                }

                PickerRow(title: "九键按键形状", note: SettingDescriptions.gridKeyShape, selection: $store.gridKeyShape, options: GridKeyShape.allCases.map { ($0, $0.displayName) })
                    .settingAnchor("gridKeyShape", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("符号键与数字键")) {
                SettingToggleRow(
                    title: "拆分「?123」为「符」和「123」",
                    note: SettingDescriptions.splitSymbolNumberKey,
                    isOn: $store.splitSymbolNumberKey
                )
                .settingAnchor("splitSymbolNumberKey", highlightedId: highlightedId)

                if store.splitSymbolNumberKey {
                    SettingToggleRow(
                        title: "互换「符」和「123」位置",
                        note: SettingDescriptions.swapSymbolNumberKey,
                        isOn: $store.swapSymbolNumberKey
                    )
                    .settingAnchor("swapSymbolNumberKey", highlightedId: highlightedId)

                    PickerRow(
                        title: "「符」「123」形状",
                        note: SettingDescriptions.splitKeyShape,
                        selection: $store.splitKeyShape,
                        options: SplitKeyShape.allCases.map { ($0, $0.displayName) }
                    )
                    .settingAnchor("splitKeyShape", highlightedId: highlightedId)
                }

                SettingToggleRow(
                    title: "点「?123」或「符」打开分类符号面板",
                    note: SettingDescriptions.symbolKeyOpensPicker,
                    isOn: $store.symbolKeyOpensPicker
                )
                .settingAnchor("symbolKeyOpensPicker", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "符号键盘中文标点",
                    note: SettingDescriptions.symbolChinesePunctuation,
                    isOn: $store.symbolChinesePunctuation
                )
                .settingAnchor("symbolChinesePunctuation", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("九键与数字键盘")) {
                PickerRow(
                    title: "中文九键回车键位置",
                    note: SettingDescriptions.t9ReturnPosition,
                    selection: $store.t9ReturnPosition,
                    options: T9ReturnPosition.allCases.map { ($0, $0.displayName) }
                )
                .settingAnchor("t9ReturnPosition", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "九宫格数字键盘：逗号、句号加宽",
                    note: SettingDescriptions.numberPadWidePunct,
                    isOn: $store.numberPadWidePunct
                )
                .settingAnchor("numberPadWidePunct", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("边框与间距")) {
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

                SliderRow(title: "按键水平间距", note: SettingDescriptions.keyMargin, value: $store.keyHorizontalMargin, range: 0...8, step: 1, unit: "")
                    .settingAnchor("keyHorizontalMargin", highlightedId: highlightedId)

                SliderRow(title: "按键垂直间距", note: "", value: $store.keyVerticalMargin, range: 0...12, step: 1, unit: "")
                    .settingAnchor("keyVerticalMargin", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("按键上的字")) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("字母大小")
                        Spacer()
                        Text("\(store.letterScalePercent)%")
                            .foregroundStyle(AppTheme.muted)
                            .monospacedDigit()
                    }
                    Slider(
                        value: Binding(get: { Double(store.letterScalePercent) }, set: { store.letterScalePercent = Int($0.rounded()) }),
                        in: 70...130, step: 5
                    )
                    Text(SettingDescriptions.letterScalePercent)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("letterScalePercent", highlightedId: highlightedId)

                PickerRow(title: "字母字体", note: SettingDescriptions.keyFont, selection: $store.keyFont, options: KeyFontChoice.allCases.map { ($0, $0.displayName) })
                    .settingAnchor("keyFont", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("角标与效果")) {
                VStack(alignment: .leading, spacing: 4) {
                    Picker("滑动的内容标在键上哪里", selection: $store.punctuationPosition) {
                        ForEach(PunctuationPosition.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.punctuationPosition)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("punctuationPosition", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "按键水波纹",
                    note: SettingDescriptions.keyRippleEffect,
                    isOn: $store.keyRippleEffect
                )
                .settingAnchor("keyRippleEffect", highlightedId: highlightedId)
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 键盘大小

struct SizeSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Form {
            Section(header: SectionTitle("高度")) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("键盘高度")
                        Spacer()
                        Text("\(Int(store.keyboardHeightScalePercent.rounded()))%")
                            .foregroundStyle(AppTheme.muted)
                            .monospacedDigit()
                    }
                    Slider(value: $store.keyboardHeightScalePercent, in: 85...115, step: 5)
                    Text(SettingDescriptions.keyboardHeightScale)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("keyboardHeightScalePercent", highlightedId: highlightedId)
            }

            if !SharedSettings.isPadDevice {
            Section(header: SectionTitle("手机横过来时")) {
                SettingToggleRow(
                    title: "左右分开",
                    note: SettingDescriptions.landscapeSplit,
                    isOn: $store.landscapeSplit
                )
                .settingAnchor("landscapeSplit", highlightedId: highlightedId)

                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("中间空多宽")
                        Spacer()
                        Text("\(store.landscapeSplitGap)%")
                            .foregroundStyle(AppTheme.muted)
                            .monospacedDigit()
                    }
                    Slider(
                        value: Binding(get: { Double(store.landscapeSplitGap) }, set: { store.landscapeSplitGap = Int($0.rounded()) }),
                        in: 16...38, step: 2
                    )
                    Text(SettingDescriptions.landscapeSplitGap)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .disabled(!store.landscapeSplit)
                .opacity(store.landscapeSplit ? 1.0 : 0.45)
                .settingAnchor("landscapeSplitGap", highlightedId: highlightedId)

                SettingToggleRow(title: "分开后两边都有 G 和 V", note: SettingDescriptions.splitTwins, isOn: $store.splitTwins)
                    .settingAnchor("splitTwins", highlightedId: highlightedId)
            }
            }

            Section(header: SectionTitle("留白")) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("键盘左右边距")
                        Spacer()
                        Text("\(store.keyboardSidePadding) pt")
                            .foregroundStyle(AppTheme.muted)
                            .monospacedDigit()
                    }
                    Slider(
                        value: Binding(get: { Double(store.keyboardSidePadding) }, set: { store.keyboardSidePadding = Int($0.rounded()) }),
                        in: 0...40, step: 2
                    )
                    Text(SettingDescriptions.keyboardSidePadding)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .settingAnchor("keyboardSidePadding", highlightedId: highlightedId)
            }
        }
        .warmFormStyle()
    }
}

// MARK: - 剪贴板

struct ClipboardSettingsView: View {
    @ObservedObject var store: SettingsStore
    @ObservedObject var clipSyncVM: ClipSyncSettingsViewModel
    let onOpenSyncWizard: () -> Void
    let highlightedId: String?

    @State private var showClearClipboardConfirm = false
    @State private var clipboardClearedNotice = false

    var body: some View {
        Form {
            Section {
                SettingToggleRow(
                    title: "剪贴板",
                    note: SettingDescriptions.clipboardListening,
                    isOn: $store.clipboardListening
                )
                .settingAnchor("clipboardListening", highlightedId: highlightedId)
            } header: {
                SectionTitle("剪贴板")
            } footer: {
                Text("关闭后，键盘工具栏剪贴板按钮、键盘菜单入口、逗号长按剪贴板项、快捷粘贴条与剪贴板同步入口都会消失；重新打开即可恢复。")
            }

            if store.clipboardListening {
                Section {
                    Toggle("剪贴板同步", isOn: Binding(
                        get: { clipSyncVM.syncEnabled },
                        set: { on in
                            clipSyncVM.setSyncEnabled(on)
                            // 还没和别的设备连上，光打开没用，直接带去设置
                            if on && !ClipSyncManager.shared.isPaired { onOpenSyncWizard() }
                        }
                    ))
                    .settingAnchor("clipSyncHere", highlightedId: highlightedId)

                    SettingToggleRow(
                        title: "其他设备的截图直接放进剪贴板",
                        note: SettingDescriptions.clipSyncScreenshotToClipboard,
                        isOn: $store.clipSyncScreenshotToClipboard
                    )
                    .settingAnchor("clipSyncScreenshotToClipboard", highlightedId: highlightedId)
                } footer: {
                    Text("和电脑、其他手机共用剪贴板。与「同步与传输」里的是同一个开关，同步方式在那边改。")
                }

                Section(header: SectionTitle("历史记录")) {
                    VStack(alignment: .leading, spacing: 4) {
                        Picker("剪贴板历史保留条数", selection: $store.clipboardHistoryLimit) {
                            Text("10 条").tag(10)
                            Text("20 条（默认）").tag(20)
                            Text("30 条").tag(30)
                            Text("50 条").tag(50)
                            Text("100 条").tag(100)
                        }
                        Text(SettingDescriptions.clipboardHistoryLimit)
                            .font(.footnote)
                            .foregroundStyle(AppTheme.muted)
                    }
                    .settingAnchor("clipboardHistoryLimit", highlightedId: highlightedId)

                    VStack(alignment: .leading, spacing: 4) {
                        Picker("剪贴板记录保留多久", selection: $store.clipboardKeep) {
                            ForEach(ClipboardKeep.allCases) { item in
                                Text(item.displayName).tag(item)
                            }
                        }
                        Text(SettingDescriptions.clipboardKeep)
                            .font(.footnote)
                            .foregroundStyle(AppTheme.muted)
                    }
                    .settingAnchor("clipboardKeep", highlightedId: highlightedId)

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
                            .font(.footnote)
                            .foregroundStyle(AppTheme.muted)
                    }
                    .settingAnchor("clipboardItemTimeoutSec", highlightedId: highlightedId)

                    SettingToggleRow(
                        title: "剪贴板粘贴后自动返回键盘",
                        note: SettingDescriptions.clipboardReturnAfterPaste,
                        isOn: $store.clipboardReturnAfterPaste
                    )
                    .settingAnchor("clipboardReturnAfterPaste", highlightedId: highlightedId)

                    PickerRow(
                        title: "剪贴板列表显示",
                        note: SettingDescriptions.clipboardListMode,
                        selection: $store.clipboardListMode,
                        options: ClipboardListMode.allCases.map { ($0, $0.displayName) }
                    )
                    .settingAnchor("clipboardListMode", highlightedId: highlightedId)

                SettingToggleRow(title: "键盘剪贴板里显示连接信息", note: SettingDescriptions.clipboardShowsLink, isOn: $store.clipboardShowsLink)
                    .settingAnchor("clipboardShowsLink", highlightedId: highlightedId)

                    Button(role: .destructive) {
                        showClearClipboardConfirm = true
                    } label: {
                        Text(clipboardClearedNotice ? "已清空未固定剪贴板记录" : "清空未固定剪贴板记录")
                    }
                    .settingAnchor("clearClipboard", highlightedId: highlightedId)
                }
            }
        }
        .warmFormStyle()
        .onAppear {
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

// MARK: - 同步与传输

struct SyncTransferSettingsView: View {
    @ObservedObject var store: SettingsStore
    @ObservedObject var clipSyncVM: ClipSyncSettingsViewModel
    @ObservedObject var dictSyncVM: DictSyncViewModel
    @ObservedObject private var localNetPerm = LocalNetworkPermissionChecker.shared
    @ObservedObject private var transferManager = FileTransferManager.shared
    let onOpenSyncWizard: () -> Void
    let highlightedId: String?

    @State private var showSwitchMethodSheet = false
    @State private var backupFoldExpanded = false
    @State private var showAddTimePicker = false
    @State private var newTimeDate = Calendar.current.date(bySettingHour: 12, minute: 0, second: 0, of: Date()) ?? Date()
    @State private var showBackupConflictDialog = false

    private var parsedTimes: [AutoSyncScheduleConfig.TimeOfDay] {
        AutoSyncScheduleConfig.parseTimes(store.autoSyncTimesRaw)
    }

    var body: some View {
        Form {
            Section {
                SettingToggleRow(
                    title: "启用同步",
                    note: SettingDescriptions.featureSyncEnabled,
                    isOn: $store.featureSyncEnabled
                )
                .settingAnchor("featureSyncEnabled", highlightedId: highlightedId)
            } header: {
                SectionTitle("同步")
            }

            // 规格 B1：关掉「同步」总开关后，同步页只剩上面这个开关，配置保留、重开即恢复
            if store.featureSyncEnabled {
                primarySyncSection
                autoSyncSection
                fileTransferSection
                dictSyncSection
            }
        }
        .warmFormStyle()
        .onAppear {
            clipSyncVM.reload()
            dictSyncVM.reload()
        }
        .sheet(isPresented: $showSwitchMethodSheet) {
            SyncWizardView(
                isOnboarding: false,
                isKeyboardEnabled: KeyboardEnableStatus.isEnabled(),
                startAtMethodPicker: true
            ) {
                store.reload()
                clipSyncVM.reload()
                dictSyncVM.reload()
            }
        }
        .confirmationDialog(
            "导入备份后的首次同步",
            isPresented: $showBackupConflictDialog,
            titleVisibility: .visible
        ) {
            Button("以云端为准（推荐）") {
                dictSyncVM.syncNow(conflictResolution: .preferCloud)
            }
            Button("以备份为准（用本机备份覆盖云端）", role: .destructive) {
                dictSyncVM.syncNow(conflictResolution: .preferBackup)
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("为了防止较旧的备份盖掉云端里更新的词条和设置，请选择本次同步的合并策略。")
        }
    }

    @ViewBuilder
    private var primarySyncSection: some View {
        Section {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("当前主同步")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                    Text(store.syncMethod.displayName)
                        .font(.body.weight(.semibold))
                    Text(store.syncMethod.subtitle)
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                Spacer()
                StatusPillBadge(
                    text: store.syncMethod.shortName,
                    tint: AppTheme.sage,
                    background: AppTheme.sageSoft
                )
            }
            .padding(.vertical, 2)
            .settingAnchor("syncMethod", highlightedId: highlightedId)

            NavigationLink {
                ClipSyncSettingsView(vm: clipSyncVM, onOpenSyncWizard: {
                    showSwitchMethodSheet = true
                })
            } label: {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("当前方式设置与配对信息")
                        Text(dictSyncVM.syncChannelHint)
                            .font(.footnote)
                            .foregroundStyle(AppTheme.muted)
                            .lineLimit(1)
                    }
                    Spacer()
                    if store.clipboardListening {
                        Text(clipSyncVM.shortState)
                            .font(.footnote)
                            .foregroundStyle(AppTheme.muted)
                    }
                }
            }
            .settingAnchor("clipSyncEntry", highlightedId: highlightedId)

            if store.clipboardListening && clipSyncVM.syncEnabled {
                DisclosureGroup {
                    ControlCenterGuide()
                } label: {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("控制中心按钮")
                            Text("自动同步没触发时，下滑点一下就传")
                                .font(.footnote)
                                .foregroundStyle(AppTheme.muted)
                        }
                    }
                }
                .settingAnchor("clipControlCenter", highlightedId: highlightedId)
            }

            // 规格 A8：只显示当前主同步，其余方式不铺开，只给一行「更换同步方式」
            Button {
                showSwitchMethodSheet = true
            } label: {
                HStack {
                    Label("更换同步方式", systemImage: "arrow.left.arrow.right")
                        .foregroundStyle(Color.primary)
                    Spacer()
                    Text("五选一")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                    Image(systemName: "chevron.right")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.tertiary)
                }
            }
            .settingAnchor("syncWizard", highlightedId: highlightedId)

            // 规格 A7 & A8：备用同步折叠成一行，点开才展开
            DisclosureGroup(isExpanded: $backupFoldExpanded) {
                Picker("备用同步方式", selection: $store.syncBackup) {
                    ForEach(SyncBackupMethod.availableOptions(for: store.syncMethod)) { opt in
                        Text(opt.displayName).tag(opt)
                    }
                }
                Text("主同步连不上时自动改走备用同步；正常时每 7 天顺带备份一次。具体账号可在上方「当前方式设置与配对信息」的备用同步栏填写。")
                    .font(.footnote)
                    .foregroundStyle(AppTheme.muted)
            } label: {
                HStack {
                    Text("备用同步")
                    Spacer()
                    Text(store.syncBackup.displayName)
                        .font(.subheadline)
                        .foregroundStyle(AppTheme.muted)
                }
            }
            .settingAnchor("syncBackup", highlightedId: highlightedId)

            if localNetPerm.state.isDenied, let guide = localNetPerm.state.guidanceText {
                Text(guide)
                    .font(.footnote)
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
        } header: {
            SectionTitle("主同步与备用同步")
        }
    }

    // 规格 C：自动同步时间
    @ViewBuilder
    private var autoSyncSection: some View {
        Section {
            SettingToggleRow(
                title: "自动同步",
                note: "按下方计划自动同步词库与设置；手动「立即同步」不受限制",
                isOn: $store.autoSyncEnabled
            )
            .settingAnchor("autoSyncSchedule", highlightedId: highlightedId)

            if store.autoSyncEnabled {
                Picker("自动同步方式", selection: $store.autoSyncMode) {
                    ForEach(AutoSyncMode.allCases) { m in
                        Text(m.displayName).tag(m)
                    }
                }
                .pickerStyle(.segmented)
                .warmCardRow()

                if store.autoSyncMode == .interval {
                    Picker("同步间隔", selection: $store.autoSyncIntervalMin) {
                        ForEach(AutoSyncScheduleConfig.allowedIntervalsMin, id: \.self) { mins in
                            Text(AutoSyncScheduleConfig.intervalLabel(mins)).tag(mins)
                        }
                    }
                    .warmCardRow()
                } else {
                    ForEach(parsedTimes, id: \.self) { tod in
                        HStack {
                            Text(tod.formatted)
                                .font(.system(.body, design: .monospaced))
                            Spacer()
                            if parsedTimes.count > 1 {
                                Button(role: .destructive) {
                                    removeFixedTime(tod)
                                } label: {
                                    Image(systemName: "minus.circle")
                                        .foregroundStyle(.red)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .warmCardRow()
                    }

                    if parsedTimes.count < AutoSyncScheduleConfig.maxFixedTimesCount {
                        if showAddTimePicker {
                            DatePicker("选择时间", selection: $newTimeDate, displayedComponents: .hourAndMinute)
                                .warmCardRow()
                            HStack {
                                Button("添加该时间") {
                                    addFixedTime(from: newTimeDate)
                                    showAddTimePicker = false
                                }
                                .buttonStyle(.borderedProminent)
                                Button("取消") {
                                    showAddTimePicker = false
                                }
                                .buttonStyle(.bordered)
                            }
                            .warmCardRow()
                        } else {
                            Button {
                                showAddTimePicker = true
                            } label: {
                                Label("添加固定时间（最多 \(AutoSyncScheduleConfig.maxFixedTimesCount) 个）", systemImage: "plus.circle")
                            }
                            .warmCardRow()
                        }
                    }
                }

                SettingToggleRow(
                    title: "只在 Wi-Fi 下自动同步",
                    note: "开启后使用移动数据时跳过自动同步（手动「立即同步」仍可用）",
                    isOn: $store.autoSyncWifiOnly
                )
                .warmCardRow()
            }
        } header: {
            SectionTitle("自动同步时间")
        } footer: {
            Text(SettingDescriptions.autoSyncIosNote)
        }
    }

    @ViewBuilder
    private var fileTransferSection: some View {
        Section {
            SettingToggleRow(
                title: "文件传输",
                note: SettingDescriptions.featureTransferEnabled,
                isOn: $store.featureTransferEnabled
            )
            .settingAnchor("featureTransferEnabled", highlightedId: highlightedId)

            if store.featureTransferEnabled && clipSyncVM.fingerprint != nil {
                NavigationLink {
                    TransferView()
                } label: {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("传输文件")
                            Text(transferManager.isLanConnected
                                 ? "已连 \(transferManager.connectedHubName ?? "电脑") · 前台接收中"
                                 : "与电脑、安卓设备端到端加密互传文件与照片")
                                .font(.footnote)
                                .foregroundStyle(AppTheme.muted)
                                .lineLimit(1)
                        }
                        Spacer()
                        if !transferManager.stagedFiles.isEmpty {
                            Text("待发 \(transferManager.stagedFiles.count)")
                                .font(.footnote)
                                .foregroundStyle(AppTheme.brandInk)
                        } else if !transferManager.receivedFiles.isEmpty {
                            Text("已收 \(transferManager.receivedFiles.count)")
                                .font(.footnote)
                                .foregroundStyle(AppTheme.muted)
                        }
                    }
                }
                .settingAnchor("transferFiles", highlightedId: highlightedId)
            } else if store.featureTransferEnabled {
                Text("完成设备配对后即可在这里互相发送文件与照片。")
                    .font(.footnote)
                    .foregroundStyle(AppTheme.muted)
                    .settingAnchor("transferFiles", highlightedId: highlightedId)
            }
        } header: {
            SectionTitle("文件传输")
        }
    }

    @ViewBuilder
    private var dictSyncSection: some View {
        Section {
            HStack {
                VStack(alignment: .leading, spacing: 3) {
                    Text("词库与设置同步")
                    Text("通道：\(dictSyncVM.syncChannelHint)")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                        .lineLimit(1)
                    Text("上次：\(dictSyncVM.lastSyncTimeText)（经 \(dictSyncVM.lastViaLabel)）")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                        .lineLimit(1)
                }
                Spacer()
                Button(dictSyncVM.isSyncing ? "同步中…" : "立即同步") {
                    triggerManualDictSync()
                }
                .font(.subheadline.weight(.medium))
                .buttonStyle(.bordered)
                .disabled(dictSyncVM.isSyncing || !dictSyncVM.syncConfigured)
            }
            .settingAnchor("dictSyncNow", highlightedId: highlightedId)

            if SharedSettings.shared.backupPendingSyncConflict {
                Label("已导入备份：点击「立即同步」时会先询问以云端为准还是以备份为准。", systemImage: "exclamationmark.triangle.fill")
                    .font(.footnote)
                    .foregroundStyle(AppTheme.amber)
                    .warmCardRow()
            }

            if !dictSyncVM.syncConfigured {
                Text("当前同步方式无需或尚未配置云端通道：点上方「更换同步方式」即可切换或配置。")
                    .font(.footnote)
                    .foregroundStyle(AppTheme.muted)
                    .warmCardRow()
            } else if !dictSyncVM.lastSyncSummary.isEmpty {
                Text(dictSyncVM.lastSyncSummary)
                    .font(.footnote)
                    .foregroundStyle(AppTheme.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .warmCardRow()
            }

            Button {
                UIPasteboard.general.string = dictSyncVM.installationId
                ClipSyncManager.shared.noteSelfPasteboardWrite()
            } label: {
                SettingLinkLabel(title: "本机设备号", note: "\(dictSyncVM.installationId)。排查问题时才用得到，不是配对码。点这里复制")
            }
            .settingAnchor("dictDeviceId", highlightedId: highlightedId)
        } header: {
            SectionTitle("词库与配置同步")
        }
    }

    private func triggerManualDictSync() {
        if SharedSettings.shared.backupPendingSyncConflict {
            showBackupConflictDialog = true
        } else {
            dictSyncVM.syncNow()
        }
    }

    private func addFixedTime(from date: Date) {
        let comps = Calendar.current.dateComponents([.hour, .minute], from: date)
        let tod = AutoSyncScheduleConfig.TimeOfDay(hour: comps.hour ?? 9, minute: comps.minute ?? 0)
        var list = parsedTimes
        if !list.contains(tod) && list.count < AutoSyncScheduleConfig.maxFixedTimesCount {
            list.append(tod)
            store.autoSyncTimesRaw = AutoSyncScheduleConfig.formatTimes(list)
        }
    }

    private func removeFixedTime(_ tod: AutoSyncScheduleConfig.TimeOfDay) {
        var list = parsedTimes
        list.removeAll { $0 == tod }
        if !list.isEmpty {
            store.autoSyncTimesRaw = AutoSyncScheduleConfig.formatTimes(list)
        }
    }
}

// MARK: - 兼容与排查

struct AdvancedSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?
    let onRefreshAll: () -> Void

    @State private var signingCopiedNotice = false
    @State private var perfLogPreview = ""
    @State private var showPerfLogSheet = false
    @State private var showPerfShare = false
    @State private var perfCopiedNotice = false
    @State private var reloadedNotice = false

    var body: some View {
        Form {
            Section(header: SectionTitle("运行状态与共享空间")) {
                HStack {
                    Image(systemName: store.appGroupAvailable ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                        .foregroundStyle(store.appGroupAvailable ? AppTheme.sage : AppTheme.amber)
                    Text("共享空间（App Group）：\(store.appGroupAvailable ? "可用" : "不可用")")
                        .fontWeight(.medium)
                    Spacer()
                    Text(store.appGroupAvailable ? "已互通" : "独立容器")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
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
                    Text("当前自签安装没有共享空间，已自动改用系统钥匙串在主 App 和键盘之间传递设置：改完设置切回输入框重弹键盘即可生效。词库等大文件仍由键盘自动同步。")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                        .warmCardRow()
                }
            }

            Section(header: SectionTitle("性能日志")) {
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
                    Text("没有共享空间时，键盘的按键耗时保存在键盘自己的容器里，这里看不到。")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                        .warmCardRow()
                }
            }

            Section(header: SectionTitle("排查问题")) {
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
            CompatNavigationStack {
                Group {
                    if perfLogPreview.isEmpty {
                        Text("暂无性能日志。打开「性能日志」开关并在键盘中打字后再回到此处查看。")
                            .foregroundStyle(AppTheme.muted)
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
                            Button {
                                showPerfShare = true
                            } label: {
                                Image(systemName: "square.and.arrow.up")
                            }
                            .accessibilityLabel("分享")
                            Button(perfCopiedNotice ? "已复制" : "复制") {
                                UIPasteboard.general.string = perfLogPreview
                                ClipSyncManager.shared.noteSelfPasteboardWrite()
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
            .sheet(isPresented: $showPerfShare) {
                ActivityShareSheet(items: [perfLogPreview])
            }
        }
    }
}

// MARK: - 关于与帮助

struct AboutSettingsView: View {
    @ObservedObject var store: SettingsStore
    @ObservedObject var dictSyncVM: DictSyncViewModel
    let onOpenGuide: () -> Void
    let onRefreshAll: () -> Void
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
                        Text("Ifboard")
                            .font(.title3.weight(.semibold))
                        Text("版本 \(shortVersion)（Build \(buildVersion)）")
                            .font(.system(.caption, design: .monospaced))
                            .foregroundStyle(AppTheme.muted)
                        Text("支持拼音、双拼、九键、五笔、注音等方案，滑行输入，跨设备加密同步。")
                            .font(.footnote)
                            .foregroundStyle(AppTheme.muted)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.vertical, 6)
                .settingAnchor("aboutVersion", highlightedId: highlightedId)

                NavigationLink {
                    OneClickCheckView(dictSyncVM: dictSyncVM, onRefreshAll: onRefreshAll)
                } label: {
                    SettingLinkLabel(title: "检查更新", note: UpdateCheck.newVersion.map { "有新版本 \($0)" } ?? "软件、语言词典一起查，查完顺便同步一次")
                }
                .settingAnchor("oneClickCheck", highlightedId: highlightedId)

                SettingToggleRow(title: "自动检查更新", note: SettingDescriptions.autoCheckUpdate, isOn: $store.autoCheckUpdate)
                    .settingAnchor("autoCheckUpdate", highlightedId: highlightedId)
            }

            Section(header: SectionTitle("帮助与文档")) {
                Button(action: onOpenGuide) {
                    SettingLinkLabel(title: "新手引导", note: "重新走一遍：启用键盘、连上电脑和其他手机")
                }
                .settingAnchor("guide", highlightedId: highlightedId)

                NavigationLink {
                    FaqView()
                } label: {
                    SettingLinkLabel(title: "常见问题", note: "权限开启、双拼滑行、手势与同步指引")
                }
                .settingAnchor("faq", highlightedId: highlightedId)

                NavigationLink {
                    PrivacyView()
                } label: {
                    SettingLinkLabel(title: "隐私政策", note: "哪些内容留在手机里，什么时候会联网")
                }
                .settingAnchor("privacy", highlightedId: highlightedId)

                if let url = URL(string: "https://github.com/Wlaina/Ifboard") {
                    Link(destination: url) {
                        HStack {
                            Label("GitHub 开源仓库", systemImage: "safari")
                            Spacer()
                            Image(systemName: "arrow.up.right")
                                .font(.footnote)
                                .foregroundStyle(.tertiary)
                        }
                    }
                    .warmCardRow()
                }
            }

            Section(header: SectionTitle("常用手势速查")) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("• 长按空格键：进入触控板，上下左右移动光标（iPad 也支持双指直接滑动）。")
                    Text("• 空格左右滑：快速左右微调光标。")
                    Text("• 退格键左滑 / 上滑：连续选删 / 一键清空输入框。")
                    Text("• 打字时在空格上左右滑：选候选词，松手上屏。")
                    Text("• 候选词那一行往下滑：展开更多候选词，再往上滑收起。")
                    Text("• 打全拼时点大写键：插入分词符。")
                    Text("• 字母键下滑：快速输入数字与常用符号，也可以在「按键与手势」里改成复制粘贴等动作。")
                }
                .font(.footnote)
                .foregroundStyle(AppTheme.muted)
                .padding(.vertical, 4)
                .warmCardRow()
            }

            Section(header: SectionTitle("开源许可")) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("输入引擎：Rime / librime（BSD-3-Clause）")
                    Text("词库与方案：雾凇拼音 rime-ice（全拼、多种双拼与英文混输）")
                    Text("词库：万象拼音 rime-wanxiang（amzxyz，CC BY 4.0，已去掉声调）")
                    Text("五笔、仓颉、速成、注音、笔画、明月拼音：Rime 官方方案（LGPL-3.0）")
                    Text("粤语拼音：rime-cantonese（CC BY 4.0）；墨奇音形：墨奇码")
                    Text("动态配色：Material Color Utilities HCT 色板算法")
                }
                .font(.footnote)
                .foregroundStyle(AppTheme.muted)
                .padding(.vertical, 4)
                .warmCardRow()
            }
        }
        .warmFormStyle()
    }
}
