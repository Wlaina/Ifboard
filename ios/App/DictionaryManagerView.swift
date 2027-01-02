import SwiftUI
import UIKit

/// 词库管理总览页（1.7.7 Batch 4 / build 38）：
/// - 集中管理拼音主词库（雾凇 / 万象 + 语法模型）、自定义短语（全拼 / 双拼可直接在 iOS 编辑与导入导出）、
///   外语词典（重点支持西班牙语内置基础词典 + 50k 完整词典按需下载）以及用户词库只读体积盘点；
/// - 严禁自动清理或删除任何 `.userdb` 用户词库，所有用户词库盘点均为纯只读扫描。
struct DictionaryManagerView: View {
    @ObservedObject var store: SettingsStore
    @ObservedObject var dictSyncVM: DictSyncViewModel

    @State private var inventory = DictionaryInventory.Snapshot()
    @State private var isLoadingInventory = false
    @State private var showAllLanguageDicts = false
    @State private var downloadingCodes: Set<String> = []
    @State private var statusBanner: String?

    private var appGroupAvailable: Bool {
        SharedSettings.shared.isAppGroupAvailable
    }

    private var dictDir: URL? {
        SharedSettings.shared.sharedLanguageDictDirectory()
    }

    var body: some View {
        List {
            if let banner = statusBanner {
                Section {
                    Text(banner)
                        .font(.caption)
                        .foregroundStyle(AppTheme.brandInk)
                        .warmCardRow()
                }
            }

            chineseBaseDictSection
            userDictReadOnlySection
            customPhraseSection
            languageDictsSection
        }
        .listStyle(.insetGrouped)
        .warmFormStyle()
        .navigationTitle("词库管理")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Button {
                    refreshInventory()
                } label: {
                    if isLoadingInventory {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: "arrow.clockwise")
                    }
                }
                .accessibilityLabel("刷新词库状态")
            }
        }
        .onAppear {
            refreshInventory()
        }
    }

    private var chineseBaseDictSection: some View {
        Section {
            PickerRow(
                title: "当前拼音词库",
                note: SettingDescriptions.pinyinDict,
                selection: $store.pinyinDict,
                options: PinyinDict.allCases.map { ($0, $0 == .ice ? "雾凇拼音（默认）" : $0.displayName) }
            )
            .warmCardRow()

            GrammarModelRow()
                .warmCardRow()
        } header: {
            SectionTitle("内置拼音词库与语法模型")
        } footer: {
            Text("雾凇与万象词库均已预编译内置；受 iOS 键盘扩展内存限制，暂不支持在手机端动态编译任意第三方 .dict.yaml 词库。")
        }
    }

    private var userDictReadOnlySection: some View {
        Section {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("本机用户词库（.userdb）")
                    Text(inventory.userDbNames.isEmpty
                         ? (appGroupAvailable ? "尚未生成用户词库" : "当前未启用 App Group，主 App 仅扫描本容器目录")
                         : inventory.userDbNames.joined(separator: "、"))
                        .font(.caption)
                        .foregroundStyle(AppTheme.muted)
                        .lineLimit(2)
                }
                Spacer()
                Text(inventory.userDbCount > 0
                     ? "\(inventory.userDbCount) 份 · \(LanguageDictManager.formatSize(inventory.userDbTotalBytes))"
                     : "0 份")
                    .font(.footnote)
                    .foregroundStyle(AppTheme.muted)
            }
            .warmCardRow()

            HStack {
                Text("已同步快照与学词")
                Spacer()
                Text("中文 \(inventory.chineseLearnedWordCount) · 英文 \(inventory.englishLearnedWordCount) · 已忘 \(inventory.forgottenWordCount)")
                    .font(.footnote)
                    .foregroundStyle(AppTheme.muted)
            }
            .warmCardRow()

            NavigationLink {
                LearnedWordsView()
            } label: {
                SettingLinkLabel(
                    title: "查看与管理学到的词",
                    note: "按中文、英文、已忘记分别查看或手动删除单个词条"
                )
            }
            .warmCardRow()

            NavigationLink {
                PersonalCompletionsView()
            } label: {
                SettingLinkLabel(
                    title: "个人补全词条（ifb_completions.txt）",
                    note: "共 \(inventory.personalCompletionCount) 条，支持缩写触发与多端三方合并"
                )
            }
            .warmCardRow()
        } header: {
            SectionTitle("用户词库概览（只读保护）")
        } footer: {
            Text("本机用户词库与个人设置永久保留，应用启动或更新时绝不会自动清理或清空你的用户词库。")
        }
    }

    private var customPhraseSection: some View {
        Section {
            NavigationLink {
                CustomPhraseEditorView(kind: .fullPinyin) {
                    refreshInventory()
                    dictSyncVM.reload()
                }
            } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("全拼自定义短语")
                            .foregroundStyle(Color.primary)
                        Text("custom_phrase.txt · 编辑、导入与导出")
                            .font(.caption)
                            .foregroundStyle(AppTheme.muted)
                    }
                    Spacer()
                    Text("\(inventory.fullCustomPhraseCount) 条")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
            }
            .warmCardRow()

            NavigationLink {
                CustomPhraseEditorView(kind: .doublePinyin) {
                    refreshInventory()
                    dictSyncVM.reload()
                }
            } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("双拼自定义短语")
                            .foregroundStyle(Color.primary)
                        Text("custom_phrase_double.txt · 编辑、导入与导出")
                            .font(.caption)
                            .foregroundStyle(AppTheme.muted)
                    }
                    Spacer()
                    Text("\(inventory.doubleCustomPhraseCount) 条")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
            }
            .warmCardRow()
        } header: {
            SectionTitle("Rime 自定义短语")
        } footer: {
            if appGroupAvailable {
                Text("保存后保留原文件注释，键盘下次弹出自动生效，并可通过「同步与传输」与安卓/电脑端共用。")
            } else {
                Text("当前安装方式未启用 App Group：此处编辑保存在主 App 目录，需同步一次词库后在键盘内生效。")
            }
        }
    }

    private var languageDictsSection: some View {
        Section {
            if !appGroupAvailable {
                VStack(alignment: .leading, spacing: 6) {
                    Label("西班牙语已内置基础离线词典", systemImage: "checkmark.seal.fill")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(AppTheme.sage)
                    Text("当前签名未启用 App Group，无法将下载的 50k 大词典共享给键盘扩展；西班牙语仍会自动使用内置高频与重音词典（如 manana → mañana、espanol → español）及系统西语辅助。")
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 4)
                .warmCardRow()
            } else {
                HStack {
                    Text("已安装外语词典")
                    Spacer()
                    let count = inventory.installedLanguageDicts.count
                    Text(count > 0
                         ? "\(count) 份 · \(LanguageDictManager.formatSize(inventory.totalInstalledLanguageDictBytes))"
                         : "尚未下载（西班牙语已内置基础词典）")
                        .font(.footnote)
                        .foregroundStyle(AppTheme.muted)
                }
                .warmCardRow()

                ForEach(prioritizedDictCodes(), id: \.self) { code in
                    languageDictRow(dictCode: code)
                }

                DisclosureGroup(isExpanded: $showAllLanguageDicts) {
                    ForEach(remainingDictCodes(), id: \.self) { code in
                        languageDictRow(dictCode: code)
                    }
                } label: {
                    Text("更多外语词典（共 \(remainingDictCodes().count) 种）")
                        .font(.subheadline)
                }
                .warmCardRow()
            }
        } header: {
            SectionTitle("外语词典（含西班牙语）")
        } footer: {
            Text("\(LanguageDictManager.sourceNotice)。所有词典支持多路 HTTPS 备用镜像与 SHA-256 严格校验。")
        }
    }

    private func prioritizedDictCodes() -> [String] {
        var out: [String] = [SpanishDictionaryCore.dictCode]
        var seen = Set(out)
        for id in store.enabledKeyboardLayouts {
            if let lang = KeyboardCatalog.findLanguage(forLayoutId: id),
               let code = lang.dictCode,
               seen.insert(code).inserted {
                out.append(code)
            }
        }
        for installed in inventory.installedLanguageDicts where seen.insert(installed.dictCode).inserted {
            out.append(installed.dictCode)
        }
        return out
    }

    private func remainingDictCodes() -> [String] {
        let prioritized = Set(prioritizedDictCodes())
        return LanguageDictManager.packs.keys.sorted().filter { !prioritized.contains($0) }
    }

    @ViewBuilder
    private func languageDictRow(dictCode: String) -> some View {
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
                         ? "未下载完整包（约 \(LanguageDictManager.formatSize(pack.size))，当前已启用内置基础西语词典）"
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
                    statusBanner = hasBuiltIn
                        ? "已删除 \(lang?.zhName ?? dictCode) 50k 词典，已回退到内置基础词典"
                        : "已删除 \(lang?.zhName ?? dictCode) 词典"
                    refreshInventory()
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
        statusBanner = "正在从多路备用源下载 \(title) 词典并校验 SHA-256…"
        let targetDir = dictDir
        Task { @MainActor in
            do {
                try await LanguageDictManager.shared.downloadAndInstall(dictCode: dictCode, into: targetDir)
                var list = SharedSettings.shared.downloadedDictLanguages
                if !list.contains(dictCode) { list.append(dictCode) }
                SharedSettings.shared.downloadedDictLanguages = list
                downloadingCodes.remove(dictCode)
                statusBanner = "\(title) 词典已通过校验并安装完成"
                refreshInventory()
            } catch {
                downloadingCodes.remove(dictCode)
                statusBanner = error.localizedDescription
            }
        }
    }

    private func refreshInventory() {
        let rimeDir = SharedSettings.shared.rimeUserDataDirectory()
        let langDir = dictDir
        let instId = RimeDictSyncManager.shared.ensureInstallationId() ?? SharedSettings.shared.dictSyncInstallationId
        isLoadingInventory = true
        Task {
            let snap = await Task.detached(priority: .userInitiated) {
                DictionaryInventory.inspect(
                    rimeDir: rimeDir,
                    languageDictDir: langDir,
                    installationId: instId
                )
            }.value
            await MainActor.run {
                self.inventory = snap
                self.isLoadingInventory = false
            }
        }
    }
}

/// Rime 自定义短语编辑页（全拼 `custom_phrase.txt` / 双拼 `custom_phrase_double.txt`）
struct CustomPhraseEditorView: View {
    let kind: CustomPhraseDocument.Kind
    var onChanged: (() -> Void)?

    @State private var doc = CustomPhraseDocument()
    @State private var loadedBytes: Data?
    @State private var loadedFile: URL?
    @State private var query: String = ""
    @State private var editingItem: CustomPhraseDocument.Item?
    @State private var isCreatingNew: Bool = false
    @State private var showBatchImportSheet: Bool = false
    @State private var showShareSheet: Bool = false
    @State private var batchImportText: String = ""
    @State private var undoDeleted: (item: CustomPhraseDocument.Item, index: Int)?
    @State private var statusBanner: String?

    private var filteredItems: [CustomPhraseDocument.Item] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return doc.items }
        return doc.items.filter {
            $0.text.localizedCaseInsensitiveContains(q)
                || $0.code.localizedCaseInsensitiveContains(q)
        }
    }

    var body: some View {
        ZStack(alignment: .bottom) {
            List {
                if let banner = statusBanner {
                    Section {
                        Text(banner)
                            .font(.caption)
                            .foregroundStyle(AppTheme.brandInk)
                            .warmCardRow()
                    }
                }

                Section {
                    if filteredItems.isEmpty {
                        VStack(alignment: .leading, spacing: 6) {
                            Text(doc.items.isEmpty ? "还没有\(kind.displayName)" : "没有找到匹配的短语")
                                .font(.subheadline.weight(.medium))
                            Text(doc.items.isEmpty
                                 ? "点击右上角「+」添加常用固定词条（格式：文本 + 编码 + 可选权重），或在右上角菜单批量导入。"
                                 : "换个关键词试试。")
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                        }
                        .padding(.vertical, 6)
                        .warmCardRow()
                    } else {
                        ForEach(filteredItems) { item in
                            Button {
                                isCreatingNew = false
                                editingItem = item
                            } label: {
                                HStack {
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(item.text)
                                            .font(.body.weight(.medium))
                                            .foregroundStyle(Color.primary)
                                            .lineLimit(2)
                                        Text(item.weight.map { "编码：\(item.code) · 权重 \($0)" } ?? "编码：\(item.code)")
                                            .font(.caption)
                                            .foregroundStyle(Color.secondary)
                                    }
                                    Spacer()
                                    StatusPillBadge(
                                        text: item.code,
                                        tint: AppTheme.brandInk,
                                        background: AppTheme.brandSoft
                                    )
                                    Image(systemName: "chevron.right")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(.tertiary)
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
                    }
                } header: {
                    Text(doc.items.isEmpty ? kind.fileName : "共 \(filteredItems.count) / \(doc.items.count) 条 · \(kind.fileName)")
                } footer: {
                    Text("自定义短语会在匹配编码时优先置顶。建议用非完整拼音作编码（如 `yx`、`dz`），避免影响正常造词。原有文件注释会自动保留。")
                }
            }
            .listStyle(.insetGrouped)
            .warmFormStyle()

            if let undo = undoDeleted {
                HStack(spacing: 12) {
                    Text("已删除「\(undo.item.text)」")
                        .font(.subheadline)
                        .lineLimit(1)
                    Spacer()
                    Button("撤销") {
                        undoDelete()
                    }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(AppTheme.brand)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .shadow(color: .black.opacity(0.12), radius: 8, y: 4)
                .padding(.horizontal, 16)
                .padding(.bottom, 14)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .navigationTitle(kind.displayName)
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "搜索短语内容或编码")
        .toolbar {
            ToolbarItemGroup(placement: .navigationBarTrailing) {
                Menu {
                    Button {
                        batchImportText = ""
                        showBatchImportSheet = true
                    } label: {
                        Label("批量导入", systemImage: "square.and.arrow.down")
                    }

                    Button {
                        showShareSheet = true
                    } label: {
                        Label("导出 / 分享", systemImage: "square.and.arrow.up")
                    }

                    Button {
                        UIPasteboard.general.string = doc.serialize(kind: kind)
                        ClipSyncManager.shared.noteSelfPasteboardWrite()
                        statusBanner = "已复制 \(doc.items.count) 条短语到剪贴板"
                    } label: {
                        Label("复制全部文本", systemImage: "doc.on.doc")
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }

                Button {
                    isCreatingNew = true
                    editingItem = CustomPhraseDocument.Item(text: "", code: "", weight: nil)
                } label: {
                    Image(systemName: "plus")
                }
            }
        }
        .onAppear {
            loadDocument()
        }
        .sheet(isPresented: $showShareSheet) {
            ActivityShareSheet(items: [doc.serialize(kind: kind)])
        }
        .sheet(item: $editingItem) { item in
            CustomPhraseItemEditorSheet(
                initialItem: item,
                isNew: isCreatingNew
            ) { saved in
                upsertItem(saved)
            }
        }
        .sheet(isPresented: $showBatchImportSheet) {
            CompatNavigationStack {
                Form {
                    Section {
                        Text("每行一条，使用 Tab 分隔：文本<Tab>编码（可选 <Tab>权重）。# 开头的注释行会自动忽略，已存在相同文本与编码的条目会自动去重。")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                            .warmCardRow()

                        TextEditor(text: $batchImportText)
                            .font(.system(.callout, design: .monospaced))
                            .frame(minHeight: 200)
                            .autocorrectionDisabled()
                            .textInputAutocapitalization(.never)
                            .warmCardRow()

                        Button("从剪贴板粘贴") {
                            if let str = UIPasteboard.general.string {
                                batchImportText = str
                            }
                        }
                        .warmCardRow()
                    } header: {
                        Text("粘贴 Rime 自定义短语")
                    }
                }
                .warmFormStyle()
                .navigationTitle("批量导入短语")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("取消") { showBatchImportSheet = false }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("导入") {
                            let added = doc.mergeImportedText(batchImportText)
                            persist(notice: added > 0 ? "已导入 \(added) 条自定义短语" : "没有新增有效短语（可能已存在或缺少 Tab 分隔）")
                            showBatchImportSheet = false
                        }
                        .disabled(batchImportText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            }
            .tint(AppTheme.brand)
        }
    }

    private func loadDocument() {
        let dir = SharedSettings.shared.rimeUserDataDirectory()
        let url = dir.appendingPathComponent(kind.fileName)
        loadedFile = nil
        loadedBytes = nil
        undoDeleted = nil
        do {
            let bytes = try Data(contentsOf: url)
            guard let text = String(data: bytes, encoding: .utf8) else {
                throw CocoaError(.fileReadInapplicableStringEncoding)
            }
            doc = CustomPhraseDocument.parse(text, kind: kind)
            loadedBytes = bytes
        } catch CocoaError.fileReadNoSuchFile {
            doc = CustomPhraseDocument()
        } catch {
            doc = CustomPhraseDocument()
            statusBanner = "无法读取原文件，已暂停保存，请检查文件后重新打开。"
            return
        }
        loadedFile = url
    }

    private func upsertItem(_ saved: CustomPhraseDocument.Item) {
        if let idx = doc.items.firstIndex(where: { $0.id == saved.id }) {
            doc.items[idx] = saved
            persist(notice: "已更新「\(saved.text)」")
        } else {
            doc.items.insert(saved, at: 0)
            persist(notice: "已添加「\(saved.text)」")
        }
    }

    private func deleteItem(_ item: CustomPhraseDocument.Item) {
        guard let idx = doc.items.firstIndex(where: { $0.id == item.id }) else { return }
        let removed = doc.items.remove(at: idx)
        withAnimation {
            undoDeleted = (removed, idx)
        }
        persist(notice: nil)
    }

    private func undoDelete() {
        guard let undo = undoDeleted else { return }
        withAnimation {
            undoDeleted = nil
        }
        let targetIdx = min(undo.index, doc.items.count)
        doc.items.insert(undo.item, at: targetIdx)
        persist(notice: "已撤销删除「\(undo.item.text)」")
    }

    private func persist(notice: String?) {
        let dir = SharedSettings.shared.rimeUserDataDirectory()
        do {
            let url = dir.appendingPathComponent(kind.fileName)
            let current: Data?
            do { current = try Data(contentsOf: url) }
            catch CocoaError.fileReadNoSuchFile { current = nil }
            guard loadedFile == url, current == loadedBytes else {
                statusBanner = "原文件已变化或未成功读取，未覆盖原文件。请重新打开。"
                return
            }
            try CustomPhraseDocument.save(doc, kind: kind, in: dir)
            loadedBytes = Data(doc.serialize(kind: kind).utf8)
            SharedSettings.shared.rimeDataReloadToken += 1
            onChanged?()
            statusBanner = notice
        } catch {
            statusBanner = "保存失败：\(error.localizedDescription)"
        }
    }
}

private struct CustomPhraseItemEditorSheet: View {
    let initialItem: CustomPhraseDocument.Item
    let isNew: Bool
    let onSave: (CustomPhraseDocument.Item) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var text: String
    @State private var code: String
    @State private var weightText: String

    init(
        initialItem: CustomPhraseDocument.Item,
        isNew: Bool,
        onSave: @escaping (CustomPhraseDocument.Item) -> Void
    ) {
        self.initialItem = initialItem
        self.isNew = isNew
        self.onSave = onSave
        _text = State(initialValue: initialItem.text)
        _code = State(initialValue: initialItem.code)
        _weightText = State(initialValue: initialItem.weight.map(String.init) ?? "")
    }

    private var validationError: String? {
        CustomPhraseDocument.Item.validate(text: text, code: code, weightText: weightText)
    }

    private var previewItem: CustomPhraseDocument.Item {
        let w = Int(weightText.trimmingCharacters(in: .whitespacesAndNewlines))
        return CustomPhraseDocument.Item(
            id: initialItem.id,
            text: text.trimmingCharacters(in: .whitespacesAndNewlines),
            code: code.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
            weight: w
        )
    }

    var body: some View {
        CompatNavigationStack {
            Form {
                Section("短语内容") {
                    TextField("例如：示例邮箱或固定短语", text: $text)
                        .autocorrectionDisabled()
                        .warmCardRow()
                }

                Section {
                    TextField("例如：yx 或 dz", text: $code)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .keyboardType(.asciiCapable)
                        .warmCardRow()

                    TextField("权重（可选，数字越大越靠前，留空默认）", text: $weightText)
                        .keyboardType(.numberPad)
                        .warmCardRow()
                } header: {
                    Text("编码与权重")
                }

                Section("实时预览") {
                    Text(previewItem.renderLine().isEmpty ? "（空）" : previewItem.renderLine())
                        .font(.system(.caption, design: .monospaced))
                        .foregroundStyle(Color.secondary)
                        .warmCardRow()

                    if let err = validationError {
                        Label(err, systemImage: "exclamationmark.circle")
                            .font(.caption)
                            .foregroundStyle(.red)
                            .warmCardRow()
                    }
                }
            }
            .warmFormStyle()
            .navigationTitle(isNew ? "添加自定义短语" : "编辑自定义短语")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        onSave(previewItem)
                        dismiss()
                    }
                    .disabled(validationError != nil)
                }
            }
        }
        .tint(AppTheme.brand)
    }
}
