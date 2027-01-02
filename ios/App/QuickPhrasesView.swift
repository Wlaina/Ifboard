import SwiftUI

/// 常用语管理页（统一命名「常用语」，支持多行编辑、可选短标题、搜索、拖拽排序与跨进程桥接）
struct QuickPhrasesView: View {
    @State private var items: [QuickPhraseItem] = []
    @State private var query: String = ""
    @State private var editingItem: QuickPhraseItem?
    @State private var isCreatingNew: Bool = false
    @State private var editMode: EditMode = .inactive

    private var isSearching: Bool {
        !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private var displayedItems: [QuickPhraseItem] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return items }
        return items.filter {
            $0.title.localizedCaseInsensitiveContains(q) || $0.content.localizedCaseInsensitiveContains(q)
        }
    }

    var body: some View {
        List {
            Section {
                if displayedItems.isEmpty {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(items.isEmpty ? "还没有常用语" : "没有找到匹配的常用语")
                            .font(.subheadline.weight(.medium))
                        Text(items.isEmpty
                             ? "点右上角「+」添加常用回复、收货地址或代码片段，支持多行文本，也可拖动调整顺序。"
                             : "换个关键词试试。")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                    }
                    .padding(.vertical, 6)
                    .warmCardRow()
                } else {
                    ForEach(displayedItems) { item in
                        Button {
                            isCreatingNew = false
                            editingItem = item
                        } label: {
                            HStack(alignment: .top, spacing: 10) {
                                VStack(alignment: .leading, spacing: 4) {
                                    HStack(spacing: 6) {
                                        Text(item.displayTitle)
                                            .font(.body.weight(.medium))
                                            .foregroundStyle(Color.primary)
                                            .lineLimit(1)
                                        if item.lineCount > 1 {
                                            Text("\(item.lineCount) 行")
                                                .font(.caption2.weight(.medium))
                                                .foregroundStyle(AppTheme.brandInk)
                                                .padding(.horizontal, 6)
                                                .padding(.vertical, 2)
                                                .background(AppTheme.brandSoft, in: Capsule())
                                        }
                                    }
                                    Text(item.content)
                                        .font(.caption)
                                        .foregroundStyle(Color.secondary)
                                        .lineLimit(3)
                                        .multilineTextAlignment(.leading)
                                }
                                Spacer(minLength: 4)
                                Image(systemName: "chevron.right")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(.tertiary)
                                    .padding(.top, 4)
                            }
                            .padding(.vertical, 2)
                        }
                        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                            Button(role: .destructive) {
                                deleteItem(item)
                            } label: {
                                Label("删除", systemImage: "trash")
                            }
                        }
                        .warmCardRow()
                    }
                    .onMove(perform: isSearching ? nil : moveItems)
                }
            } header: {
                Text(items.isEmpty ? "常用语列表" : "共 \(displayedItems.count) / \(items.count) 条")
            } footer: {
                if !SharedSettings.shared.isAppGroupAvailable {
                    Text("在键盘的「菜单 → 常用语」或「剪贴板顶栏 → 常用语」中一键输入。保存后会通过钥匙串自动同步给键盘，下次弹出键盘即生效。")
                } else {
                    Text("在键盘的「菜单 → 常用语」或「剪贴板顶栏 → 常用语」中一键输入。支持多行文本与拖拽排序，也会随备份一起导出恢复。")
                }
            }
        }
        .listStyle(.insetGrouped)
        .warmFormStyle()
        .environment(\.editMode, $editMode)
        .navigationTitle("常用语")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "搜索标题或内容")
        .toolbar {
            ToolbarItemGroup(placement: .navigationBarTrailing) {
                if !items.isEmpty && !isSearching {
                    Button(editMode.isEditing ? "完成" : "排序") {
                        withAnimation {
                            editMode = editMode.isEditing ? .inactive : .active
                        }
                    }
                }
                Button {
                    isCreatingNew = true
                    editingItem = QuickPhraseItem(title: "", content: "")
                } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("添加常用语")
            }
        }
        .onAppear {
            reloadFromStore()
        }
        .sheet(item: $editingItem) { item in
            QuickPhraseEditorSheet(
                initialTitle: item.title,
                initialContent: item.content,
                isNew: isCreatingNew
            ) { title, content in
                if isCreatingNew {
                    QuickPhraseStore.shared.add(title: title, content: content)
                } else {
                    QuickPhraseStore.shared.update(id: item.id, title: title, content: content)
                }
                syncBridgeAndReload()
            }
        }
    }

    private func reloadFromStore() {
        if !SharedSettings.shared.isAppGroupAvailable,
           let bridged = SharedSettings.shared.quickPhrasesBridgeJSON,
           let data = bridged.data(using: .utf8),
           QuickPhraseStore.shared.allItems().isEmpty {
            QuickPhraseStore.shared.importJSONData(data)
        }
        QuickPhraseStore.shared.reloadIfChanged()
        items = QuickPhraseStore.shared.allItems()
    }

    private func moveItems(from source: IndexSet, to destination: Int) {
        QuickPhraseStore.shared.move(fromOffsets: source, toOffset: destination)
        syncBridgeAndReload()
    }

    private func deleteItem(_ item: QuickPhraseItem) {
        QuickPhraseStore.shared.delete(id: item.id)
        syncBridgeAndReload()
    }

    private func syncBridgeAndReload() {
        items = QuickPhraseStore.shared.allItems()
        if !SharedSettings.shared.isAppGroupAvailable,
           let json = QuickPhraseStore.shared.exportJSONString() {
            SharedSettings.shared.quickPhrasesBridgeJSON = json
            SettingsBridge.shared.syncInBackground()
        }
    }
}

private struct QuickPhraseEditorSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var title: String
    @State private var content: String
    let isNew: Bool
    let onSave: (String, String) -> Void

    init(initialTitle: String, initialContent: String, isNew: Bool, onSave: @escaping (String, String) -> Void) {
        _title = State(initialValue: initialTitle)
        _content = State(initialValue: initialContent)
        self.isNew = isNew
        self.onSave = onSave
    }

    private var canSave: Bool {
        !content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private var lineCount: Int {
        max(1, QuickPhraseStore.normalizeContent(content).split(separator: "\n", omittingEmptySubsequences: false).count)
    }

    var body: some View {
        CompatNavigationStack {
            Form {
                Section {
                    TextField("标题 / 备注（可选，留空默认显示首行）", text: $title)
                        .warmCardRow()
                } header: {
                    Text("标题（可选）")
                }

                Section {
                    TextEditor(text: $content)
                        .frame(minHeight: 150)
                        .font(.body)
                        .warmCardRow()
                } header: {
                    HStack {
                        Text("常用语内容（支持多行）")
                        Spacer()
                        Text("\(lineCount) 行 · \(content.count) 字")
                            .font(.caption2)
                            .foregroundStyle(Color.secondary)
                    }
                } footer: {
                    Text("点击键盘里的常用语卡片会完整插入此处的多行内容。")
                }
            }
            .warmFormStyle()
            .navigationTitle(isNew ? "新建常用语" : "编辑常用语")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        onSave(title, content)
                        dismiss()
                    }
                    .disabled(!canSave)
                }
            }
        }
    }
}

/// 邮箱后缀设置与自定义域名编辑页
struct EmailSuffixSettingsView: View {
    @ObservedObject var store: SettingsStore
    @State private var newDomainInput: String = ""
    @State private var inputError: String?

    private var customDomains: [String] {
        EmailSuffixPolicy.parseCustomDomains(store.customEmailSuffixes)
    }

    var body: some View {
        Form {
            Section {
                SettingToggleRow(
                    title: "输入 @ 时提示邮箱后缀",
                    note: SettingDescriptions.emailSuffixEnabled,
                    isOn: $store.emailSuffixEnabled
                )
            } header: {
                SectionTitle("邮箱后缀补全")
            }

            if store.emailSuffixEnabled {
                Section {
                    HStack(spacing: 8) {
                        TextField("添加自定义后缀，如 company.com", text: $newDomainInput)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .keyboardType(.URL)
                        Button("添加") {
                            addCustomDomain()
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(newDomainInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                    .warmCardRow()

                    if let err = inputError {
                        Text(err)
                            .font(.caption)
                            .foregroundStyle(.red)
                            .warmCardRow()
                    }

                    if customDomains.isEmpty {
                        Text("还没有自定义后缀，添加后会自动排在内置后缀前面。")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                            .warmCardRow()
                    } else {
                        ForEach(customDomains, id: \.self) { domain in
                            HStack {
                                Text("@\(domain)")
                                    .font(.system(.body, design: .monospaced))
                                Spacer()
                                Button(role: .destructive) {
                                    removeCustomDomain(domain)
                                } label: {
                                    Image(systemName: "trash")
                                        .font(.footnote)
                                }
                                .buttonStyle(.plain)
                                .foregroundStyle(.red)
                            }
                            .warmCardRow()
                        }
                    }
                } header: {
                    SectionTitle("自定义后缀（优先显示）")
                } footer: {
                    Text(SettingDescriptions.customEmailSuffixes)
                }

                Section {
                    Text(EmailSuffixPolicy.defaultDomains.map { "@\($0)" }.joined(separator: "  "))
                        .font(.system(.footnote, design: .monospaced))
                        .foregroundStyle(Color.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .warmCardRow()
                } header: {
                    SectionTitle("内置常见后缀")
                }
            }
        }
        .warmFormStyle()
        .navigationTitle("邮箱后缀")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func addCustomDomain() {
        let parsed = EmailSuffixPolicy.parseCustomDomains(newDomainInput)
        guard !parsed.isEmpty else {
            inputError = "请输入合法域名（需包含点号，例如 company.com 或 edu.cn）"
            return
        }
        var existing = customDomains
        for d in parsed where !existing.contains(d) {
            existing.insert(d, at: 0)
        }
        store.customEmailSuffixes = existing.joined(separator: "\n")
        newDomainInput = ""
        inputError = nil
    }

    private func removeCustomDomain(_ domain: String) {
        let next = customDomains.filter { $0 != domain }
        store.customEmailSuffixes = next.joined(separator: "\n")
    }
}
