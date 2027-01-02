import SwiftUI

/// 语言与多键盘布局管理页（第 9、12 条）：
/// - 支持英语同时启用多个布局（QWERTY、Dvorak、Colemak、Colemak-DH、Workman、ClearFlow、KASROZ）
///   以及匈牙利、德、法、西等 29 种语言布局（iOS 无日语引擎，绝不出现日语）；
/// - 已启用列表支持添加、删除与拖动排序，键盘语言切换键依次在它们之间轮切；
/// - 外语词典按需从 FrequencyWords 2018 下载并 SHA-256 校验，存入 App Group；
///   无 App Group（免费自签）时诚实写明限制并回落为无词典，仍可正常切换布局打字。
struct LanguageLayoutsView: View {
    @ObservedObject var store: SettingsStore
    @State private var showAddLanguageSheet = false
    @State private var editMode: EditMode = .inactive
    @State private var downloadingCodes: Set<String> = []
    @State private var dictMessage: String?

    private var appGroupAvailable: Bool {
        SharedSettings.shared.isAppGroupAvailable
    }

    private var dictDir: URL? {
        SharedSettings.shared.sharedLanguageDictDirectory()
    }

    private var enabledSpecs: [KeyboardLayoutSpec] {
        store.enabledKeyboardLayouts.compactMap { KeyboardCatalog.findLayout($0) }
    }

    var body: some View {
        List {
            Section {
                ForEach(enabledSpecs) { spec in
                    HStack(spacing: 10) {
                        VStack(alignment: .leading, spacing: 3) {
                            HStack(spacing: 6) {
                                Text(spec.displayName)
                                    .font(.body.weight(.medium))
                                if spec.id == store.activeKeyboardLayoutId {
                                    StatusPillBadge(text: "当前", tint: AppTheme.sage, background: AppTheme.sageSoft)
                                }
                            }
                            Text("空格键：\(spec.spaceLabel) · \(spec.layoutZhName)")
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                        }
                        Spacer()
                        if enabledSpecs.count > 1 && editMode == .inactive {
                            Button(role: .destructive) {
                                removeLayout(spec.id)
                            } label: {
                                Image(systemName: "minus.circle")
                                    .foregroundStyle(.red)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .contentShape(Rectangle())
                    .onTapGesture {
                        store.activeKeyboardLayoutId = spec.id
                        if let legacy = spec.legacyEnglishLayout {
                            store.englishLayout = legacy
                        }
                    }
                    .warmCardRow()
                }
                .onDelete { offsets in
                    var next = store.enabledKeyboardLayouts
                    for idx in offsets.sorted(by: >) {
                        if next.count > 1 && idx < next.count {
                            next.remove(at: idx)
                        }
                    }
                    applyEnabledLayouts(next)
                }
                .onMove { from, to in
                    var next = store.enabledKeyboardLayouts
                    next.move(fromOffsets: from, toOffset: to)
                    applyEnabledLayouts(next)
                }

                Button {
                    showAddLanguageSheet = true
                } label: {
                    Label("添加语言或键盘布局", systemImage: "plus.circle.fill")
                        .font(.body.weight(.medium))
                }
                .warmCardRow()
            } header: {
                Text("已启用的键盘布局（拖动可排序）")
            } footer: {
                Text("英文可同时添加 QWERTY、Dvorak、Colemak、Workman、ClearFlow、KASROZ 等多个布局；按键盘左下角语言键会按此处顺序轮流切换。")
            }

            Section {
                if !appGroupAvailable {
                    VStack(alignment: .leading, spacing: 6) {
                        Label("当前签名未启用 App Group（共享空间）", systemImage: "info.circle")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(AppTheme.amber)
                        Text("通过免费账号自签安装时，主 App 无法把下载的 50k 外语词典传给键盘扩展。你依然可以添加并切换全部语言布局正常打字（英语使用系统词典，西班牙语已内置基础重音与高频词典及系统西语辅助）。")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(.vertical, 4)
                    .warmCardRow()
                } else {
                    let neededCodes = uniqueDictCodesForEnabledLayouts()
                    if neededCodes.isEmpty {
                        Text("当前只启用了英语布局，英语使用系统词典与自学习补全，无需额外下载词典。添加匈牙利、德、法、西等语言后可在此按需下载词典。")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                            .warmCardRow()
                    } else {
                        ForEach(neededCodes, id: \.self) { code in
                            dictRow(dictCode: code)
                        }
                    }
                }

                if let msg = dictMessage {
                    Text(msg)
                        .font(.caption)
                        .foregroundStyle(AppTheme.brandInk)
                        .warmCardRow()
                }
            } header: {
                Text("语言词典（按需下载）")
            } footer: {
                Text(LanguageDictManager.sourceNotice)
            }
        }
        .listStyle(.insetGrouped)
        .warmFormStyle()
        .environment(\.editMode, $editMode)
        .navigationTitle("语言与键盘布局")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Button(editMode == .active ? "完成" : "排序") {
                    withAnimation {
                        editMode = (editMode == .active) ? .inactive : .active
                    }
                }
            }
        }
        .sheet(isPresented: $showAddLanguageSheet) {
            AddLanguageLayoutSheet(store: store)
        }
    }

    private func uniqueDictCodesForEnabledLayouts() -> [String] {
        var seen = Set<String>()
        var out: [String] = []
        for id in store.enabledKeyboardLayouts {
            if let lang = KeyboardCatalog.findLanguage(forLayoutId: id),
               let code = lang.dictCode,
               seen.insert(code).inserted {
                out.append(code)
            }
        }
        return out
    }

    @ViewBuilder
    private func dictRow(dictCode: String) -> some View {
        let lang = KeyboardCatalog.languages.first(where: { $0.dictCode == dictCode })
        let pack = LanguageDictManager.packs[dictCode]
        let installed = LanguageDictManager.isInstalled(dictCode: dictCode, in: dictDir)
        let isBusy = downloadingCodes.contains(dictCode)
        let hasBuiltIn = LanguageDictManager.hasBuiltInFallback(dictCode: dictCode)

        HStack {
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(lang?.zhName ?? dictCode)
                        .font(.subheadline.weight(.medium))
                    if hasBuiltIn {
                        StatusPillBadge(
                            text: installed ? "50k 完整" : "内置基础",
                            tint: AppTheme.sage,
                            background: AppTheme.sageSoft
                        )
                    }
                }
                if installed {
                    let sz = LanguageDictManager.installedSize(dictCode: dictCode, in: dictDir)
                    Text("已下载 50k 词典（\(LanguageDictManager.formatSize(sz))）")
                        .font(.caption)
                        .foregroundStyle(AppTheme.sage)
                } else if let pack {
                    Text(hasBuiltIn
                         ? "已内置基础西语词典 · 可选下载 50k 完整包（约 \(LanguageDictManager.formatSize(pack.size))）"
                         : "未下载（约 \(LanguageDictManager.formatSize(pack.size))）")
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                }
            }
            Spacer()
            if isBusy {
                ProgressView()
                    .controlSize(.small)
            } else if installed {
                Button("删除", role: .destructive) {
                    LanguageDictManager.shared.deleteInstalled(dictCode: dictCode, in: dictDir)
                    var list = SharedSettings.shared.downloadedDictLanguages
                    list.removeAll { $0 == dictCode }
                    SharedSettings.shared.downloadedDictLanguages = list
                    dictMessage = "已删除 \(lang?.zhName ?? dictCode) 词典"
                }
                .font(.caption)
                .buttonStyle(.bordered)
            } else {
                Button("下载") {
                    downloadDict(dictCode: dictCode, title: lang?.zhName ?? dictCode)
                }
                .font(.caption)
                .buttonStyle(.borderedProminent)
            }
        }
        .warmCardRow()
    }

    private func downloadDict(dictCode: String, title: String) {
        guard !downloadingCodes.contains(dictCode) else { return }
        downloadingCodes.insert(dictCode)
        dictMessage = "正在下载 \(title) 词典并校验…"
        let targetDir = dictDir
        Task { @MainActor in
            do {
                try await LanguageDictManager.shared.downloadAndInstall(dictCode: dictCode, into: targetDir)
                var list = SharedSettings.shared.downloadedDictLanguages
                if !list.contains(dictCode) { list.append(dictCode) }
                SharedSettings.shared.downloadedDictLanguages = list
                downloadingCodes.remove(dictCode)
                dictMessage = "\(title) 词典已下载完成，切到该语言即可获得补全"
            } catch {
                downloadingCodes.remove(dictCode)
                dictMessage = error.localizedDescription
            }
        }
    }

    private func removeLayout(_ id: String) {
        var next = store.enabledKeyboardLayouts
        guard next.count > 1 else { return }
        next.removeAll { $0 == id }
        applyEnabledLayouts(next)
    }

    private func applyEnabledLayouts(_ next: [String]) {
        store.enabledKeyboardLayouts = next
        if !next.contains(store.activeKeyboardLayoutId), let first = next.first {
            store.activeKeyboardLayoutId = first
        }
        SettingsBridge.shared.sync()
    }
}

/// 添加语言与布局弹窗（支持搜索 29 种语言与各变体布局，不含日语）
private struct AddLanguageLayoutSheet: View {
    @ObservedObject var store: SettingsStore
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    private var filteredLanguages: [KeyboardLanguage] {
        KeyboardCatalog.searchLanguages(query)
    }

    var body: some View {
        CompatNavigationStack {
            List {
                ForEach(filteredLanguages) { lang in
                    Section {
                        ForEach(lang.layouts) { spec in
                            let enabled = store.enabledKeyboardLayouts.contains(spec.id)
                            Button {
                                toggleLayout(spec)
                            } label: {
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(spec.layoutZhName)
                                            .font(.subheadline.weight(.medium))
                                            .foregroundStyle(Color.primary)
                                        Text(spec.rows.prefix(3).map { $0.joined(separator: " ") }.joined(separator: " · "))
                                            .font(.system(.caption2, design: .monospaced))
                                            .foregroundStyle(Color.secondary)
                                            .lineLimit(1)
                                    }
                                    Spacer()
                                    if enabled {
                                        Image(systemName: "checkmark.circle.fill")
                                            .foregroundStyle(AppTheme.brand)
                                    } else {
                                        Image(systemName: "plus.circle")
                                            .foregroundStyle(Color.secondary)
                                    }
                                }
                            }
                            .warmCardRow()
                        }
                        if !lang.note.isEmpty {
                            Text(lang.note)
                                .font(.caption2)
                                .foregroundStyle(Color.secondary)
                                .warmCardRow()
                        }
                    } header: {
                        HStack {
                            Text("\(lang.zhName) · \(lang.nativeName)")
                            Spacer()
                            if lang.dictCode != nil {
                                Text("支持词典")
                                    .font(.caption2)
                                    .foregroundStyle(Color.secondary)
                            }
                        }
                    }
                }
            }
            .listStyle(.insetGrouped)
            .warmFormStyle()
            .navigationTitle("添加语言与布局")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, prompt: "搜索语言或布局，如 匈牙利 / Dvorak / 德语")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { dismiss() }
                }
            }
        }
        .tint(AppTheme.brand)
    }

    private func toggleLayout(_ spec: KeyboardLayoutSpec) {
        var next = store.enabledKeyboardLayouts
        if let idx = next.firstIndex(of: spec.id) {
            if next.count > 1 {
                next.remove(at: idx)
            }
        } else {
            next.append(spec.id)
        }
        store.enabledKeyboardLayouts = next
        if !next.contains(store.activeKeyboardLayoutId), let first = next.first {
            store.activeKeyboardLayoutId = first
        }
        SettingsBridge.shared.sync()
    }
}
