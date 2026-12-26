import SwiftUI
import UIKit

/// 学到的词管理页（分「中文」「英文」两个标签，对齐安卓 `LearnedWordsActivity.kt`）：
/// - 中文来自本机 Rime 词库快照（`sync/<本机>/*.userdb.txt`）；
/// - 英文来自 `WordLearner`（`ifb_learn_en.txt` + 其他设备同步快照，排除共享屏蔽表）；
/// - 若因免费/自签未启用 App Group 导致主 App 无法读取键盘扩展内的本机词库快照，如实说明原因，不做假页面。
@MainActor
final class LearnedWordsViewModel: ObservableObject {
    enum Tab: String, CaseIterable, Identifiable {
        case chinese = "中文"
        case english = "英文"
        case forgotten = "已忘记"
        var id: String { rawValue }
    }

    struct DisplayItem: Identifiable, Equatable {
        let id: String
        let word: String
        let meta: String
    }

    @Published var selectedTab: Tab = .chinese
    @Published var query: String = ""
    @Published var items: [DisplayItem] = []
    @Published var isLoading: Bool = false
    @Published var statusNote: String?
    @Published var toastMessage: String?

    var appGroupAvailable: Bool {
        SharedSettings.shared.isAppGroupAvailable
    }

    var filteredItems: [DisplayItem] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return items }
        return items.filter { $0.word.localizedCaseInsensitiveContains(q) }
    }

    func reload() {
        let tab = selectedTab
        let rimeDir = SharedSettings.shared.rimeUserDataDirectory()
        let instId = RimeDictSyncManager.shared.ensureInstallationId() ?? SharedSettings.shared.dictSyncInstallationId
        isLoading = true
        statusNote = nil

        Task { [weak self] in
            guard let self else { return }
            switch tab {
            case .chinese:
                let initial = await Task.detached(priority: .userInitiated) {
                    Self.loadChineseItems(rimeDir: rimeDir, installationId: instId)
                }.value
                guard self.selectedTab == .chinese else { return }
                self.items = initial

                // App Group 可用且快照过期或缺失时，主动让 Rime 导出一次最新快照
                if SharedSettings.shared.isAppGroupAvailable {
                    let needsRefresh = initial.isEmpty || ChineseUserDict.isStale(rimeDir: rimeDir, installationId: instId)
                    if needsRefresh {
                        self.statusNote = "正在整理最近打的词…"
                        _ = await RimeDictSyncManager.shared.refreshLocalChineseSnapshotIfPossible()
                        let refreshed = await Task.detached(priority: .userInitiated) {
                            Self.loadChineseItems(rimeDir: rimeDir, installationId: instId)
                        }.value
                        guard self.selectedTab == .chinese else { return }
                        self.items = refreshed
                        self.statusNote = nil
                    }
                }
                self.isLoading = false

            case .english:
                let loaded = await Task.detached(priority: .userInitiated) {
                    WordLearner.shared.listLearned(in: rimeDir).map { w in
                        let meta = "用过 \(w.count) 次" + (w.fromSync ? " · 已同步" : "")
                        return DisplayItem(id: w.id, word: w.word, meta: meta)
                    }
                }.value
                guard self.selectedTab == .english else { return }
                self.items = loaded
                self.isLoading = false

            case .forgotten:
                // 与安卓、电脑共用的屏蔽表（ifb_learn_block.txt，随词库同步）：长按候选忘掉的词都在这里
                let loaded = await Task.detached(priority: .userInitiated) {
                    WordLearner.readBlocked(in: rimeDir).sorted().map { w in
                        DisplayItem(id: w, word: w, meta: "不再出现在候选里")
                    }
                }.value
                guard self.selectedTab == .forgotten else { return }
                self.items = loaded
                self.isLoading = false
            }
        }
    }

    func deleteItem(_ item: DisplayItem) {
        let tab = selectedTab
        let rimeDir = SharedSettings.shared.rimeUserDataDirectory()
        Task { [weak self] in
            guard let self else { return }
            switch tab {
            case .chinese:
                guard SharedSettings.shared.isAppGroupAvailable else {
                    self.toastMessage = "当前安装方式未启用 App Group，主 App 无法修改键盘词库"
                    return
                }
                self.statusNote = "正在删除「\(item.word)」…"
                let ok = await RimeDictSyncManager.shared.deleteChineseLearnedWord(item.word)
                self.statusNote = nil
                if ok {
                    self.items.removeAll { $0.id == item.id }
                    self.toastMessage = "已删除「\(item.word)」"
                } else {
                    self.toastMessage = "删除失败，请稍后再试"
                }

            case .forgotten:
                do {
                    _ = try WordLearner.shared.unblock(word: item.word, in: rimeDir)
                    self.items.removeAll { $0.id == item.id }
                    self.toastMessage = SharedSettings.shared.isAppGroupAvailable
                        ? "「\(item.word)」可以重新打出来了"
                        : "「\(item.word)」已恢复，同步一次词库后键盘里也会生效"
                } catch {
                    self.toastMessage = "恢复失败：\(error.localizedDescription)"
                }

            case .english:
                do {
                    _ = try WordLearner.shared.blockAndDelete(words: [item.word], in: rimeDir)
                    self.items.removeAll { $0.id == item.id }
                    self.toastMessage = "已删除「\(item.word)」，以后不再自动学习"
                } catch {
                    self.toastMessage = "删除失败：\(error.localizedDescription)"
                }
            }
        }
    }

    func clearAllEnglish() {
        let rimeDir = SharedSettings.shared.rimeUserDataDirectory()
        Task { [weak self] in
            guard let self else { return }
            do {
                let removed = try WordLearner.shared.clearAllLearned(in: rimeDir)
                self.items = []
                self.toastMessage = "已清除 \(removed) 个英文词"
            } catch {
                self.toastMessage = "清除失败：\(error.localizedDescription)"
            }
        }
    }

    private nonisolated static func loadChineseItems(rimeDir: URL, installationId: String?) -> [DisplayItem] {
        guard let ownDir = ChineseUserDict.ownSyncDir(rimeDir: rimeDir, installationId: installationId) else {
            return []
        }
        return ChineseUserDict.list(in: ownDir).map { w in
            DisplayItem(id: w.id, word: w.text, meta: "用过 \(w.count) 次")
        }
    }
}

struct LearnedWordsView: View {
    @StateObject private var vm = LearnedWordsViewModel()
    @State private var showClearAllConfirm = false

    var body: some View {
        List {
            introSection
            noticeSections
            wordsSection
        }
        .listStyle(.insetGrouped)
        .warmFormStyle()
        .navigationTitle("学到的词")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $vm.query, prompt: "搜索词条")
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                if vm.selectedTab == .english && !vm.items.isEmpty {
                    Button("全部清除", role: .destructive) {
                        showClearAllConfirm = true
                    }
                }
            }
        }
        .onAppear {
            vm.reload()
        }
        .onChange(of: vm.selectedTab) { _ in
            vm.toastMessage = nil
            vm.reload()
        }
        .alert("清除全部英文词？", isPresented: $showClearAllConfirm) {
            Button("全部清除", role: .destructive) {
                vm.clearAllEnglish()
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("这 \(vm.items.count) 个词以后都不再学习和补全，同步后其他设备也一样。中文词不受影响。")
        }
    }

    private var tabNote: String {
        if vm.selectedTab == .forgotten {
            return "这些词不会再出现在候选里。打字时长按候选词就能忘记它（单个字不能忘）；点「恢复」可以重新打出来。"
        }
        if vm.selectedTab == .chinese {
            return "打过的中文词会越用越靠前。删掉以后不再优先出现，同步后其他设备也会跟着删；以后再打会重新学。"
        }
        return "英文和字母数字词打过 2 次就会出现在补全里。删掉以后不再学习，同步后其他设备也一样。"
    }

    private var introSection: some View {
        Section {
            Picker("词库分类", selection: $vm.selectedTab) {
                ForEach(LearnedWordsViewModel.Tab.allCases) { tab in
                    Text(tab.rawValue).tag(tab)
                }
            }
            .pickerStyle(.segmented)
            .warmCardRow()

            Text(tabNote)
                .font(.caption)
                .foregroundStyle(Color.secondary)
                .warmCardRow()
        }
    }

    @ViewBuilder
    private var noticeSections: some View {
        if !vm.appGroupAvailable && vm.selectedTab == .chinese {
            Section {
                VStack(alignment: .leading, spacing: 6) {
                    Label("当前安装方式无法读取键盘内的中文词库快照", systemImage: "info.circle")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(AppTheme.amber)
                    Text("通过免费账号或自签安装时，系统未启用 App Group，主 App 无法直接访问键盘扩展的 Rime 用户词库目录（sync/*.userdb.txt），因此无法在此列出或删除本机中文学词。")
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 4)
                .warmCardRow()
            }
        }

        if let note = vm.statusNote {
            Section {
                HStack(spacing: 8) {
                    ProgressView()
                        .controlSize(.small)
                    Text(note)
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                }
                .warmCardRow()
            }
        }

        if let toast = vm.toastMessage {
            Section {
                Text(toast)
                    .font(.caption)
                    .foregroundStyle(AppTheme.brandInk)
                    .warmCardRow()
            }
        }
    }

    private var wordsSection: some View {
        Section(listHeader) {
            if vm.isLoading && vm.items.isEmpty {
                HStack(spacing: 8) {
                    ProgressView()
                        .controlSize(.small)
                    Text("正在读取…")
                        .font(.subheadline)
                        .foregroundStyle(Color.secondary)
                }
                .warmCardRow()
            } else if vm.filteredItems.isEmpty {
                Text(emptyMessage)
                    .font(.subheadline)
                    .foregroundStyle(Color.secondary)
                    .padding(.vertical, 8)
                    .warmCardRow()
            } else {
                ForEach(vm.filteredItems) { item in
                    itemRow(item)
                }
            }
        }
    }

    private func itemRow(_ item: LearnedWordsViewModel.DisplayItem) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(item.word)
                    .font(.body.weight(.medium))
                Text(item.meta)
                    .font(.caption)
                    .foregroundStyle(Color.secondary)
            }
            Spacer()
            if vm.selectedTab == .forgotten {
                Button("恢复") {
                    vm.deleteItem(item)
                }
                .font(.caption)
                .buttonStyle(.bordered)
            } else {
                Button("删除", role: .destructive) {
                    vm.deleteItem(item)
                }
                .font(.caption)
                .buttonStyle(.bordered)
            }
        }
        .warmCardRow()
    }

    private var listHeader: String {
        let count = vm.filteredItems.count
        if vm.selectedTab == .forgotten {
            return count > 0 ? "共 \(count) 个词" : "词条列表"
        }
        return count > 0 ? "共 \(count) 个词，常用的在前" : "词条列表"
    }

    private var emptyMessage: String {
        if !vm.items.isEmpty {
            return "没有找到匹配的词"
        }
        if vm.selectedTab == .forgotten {
            return "没有忘记过的词"
        }
        if vm.selectedTab == .chinese {
            return vm.appGroupAvailable
                ? "还没有中文词，打几句话后再回来看看"
                : "主 App 暂不可读取键盘的中文词库快照"
        }
        if !vm.appGroupAvailable {
            return "还没有同步下来的英文词（当前未启用 App Group，主 App 仅可查看已同步到本容器的英文词）"
        }
        return "还没有英文词，常打的新词（如 Ifboard）会自动记在这里"
    }
}

/// 个人补全词条专属编辑页（第 15 条）：
/// 列表 + 搜索 + 添加按钮 + 专属编辑表单（词条、触发字母、实时预览、校验）+ 滑动删除可撤销 + 批量导入导出；
/// 文件格式与 `ifb_completions.txt` 完全兼容，完整保留注释行。
struct PersonalCompletionsView: View {
    @State private var doc = PersonalCompletionsDocument()
    @State private var lastPersistedText: String = ""
    @State private var query: String = ""
    @State private var editingItem: PersonalCompletionsDocument.Item?
    @State private var isCreatingNew: Bool = false
    @State private var showBatchImportSheet: Bool = false
    @State private var showShareSheet = false
    @State private var batchImportText: String = ""
    @State private var undoDeleted: (item: PersonalCompletionsDocument.Item, beforeText: String, afterText: String)?
    @State private var statusBanner: String?

    private var filteredItems: [PersonalCompletionsDocument.Item] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return doc.items }
        return doc.items.filter {
            $0.value.localizedCaseInsensitiveContains(q)
                || $0.trigger.localizedCaseInsensitiveContains(q)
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
                            Text(doc.items.isEmpty ? "还没有个人补全词条" : "没有找到匹配的词条")
                                .font(.subheadline.weight(.medium))
                            Text(doc.items.isEmpty
                                 ? "点击右上角「+」添加常用邮箱、账号或带数字的词条（如 abc123），打字时自动在候选栏提示。"
                                 : "试试换个关键词搜索。")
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
                                        Text(item.value)
                                            .font(.body.weight(.medium))
                                            .foregroundStyle(Color.primary)
                                            .lineLimit(2)
                                        Text(item.previewText)
                                            .font(.caption)
                                            .foregroundStyle(Color.secondary)
                                            .lineLimit(1)
                                    }
                                    Spacer()
                                    if item.isAlias {
                                        StatusPillBadge(
                                            text: item.trigger,
                                            tint: AppTheme.brandInk,
                                            background: AppTheme.brandSoft
                                        )
                                    }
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
                    Text(doc.items.isEmpty ? "词条列表" : "共 \(filteredItems.count) / \(doc.items.count) 条")
                } footer: {
                    if !SharedSettings.shared.isAppGroupAvailable {
                        Text("保存后会通过钥匙串自动同步给键盘，下次弹出键盘即生效。原文件注释行会自动保留。")
                    } else {
                        Text("保存后在键盘里立刻生效，并会随设置同步到你的其他设备。原文件注释行会自动保留。")
                    }
                }
            }
            .listStyle(.insetGrouped)
            .warmFormStyle()

            if let undo = undoDeleted {
                HStack(spacing: 12) {
                    Text("已删除「\(undo.item.value)」")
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
        .navigationTitle("个人补全词条")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "搜索词条或触发字母")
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
                        Label("批量导出 / 分享", systemImage: "square.and.arrow.up")
                    }

                    Button {
                        UIPasteboard.general.string = doc.serialize()
                        ClipSyncManager.shared.noteSelfPasteboardWrite()
                        statusBanner = "已复制全部词条（共 \(doc.items.count) 条）到剪贴板"
                    } label: {
                        Label("复制全部导出文本", systemImage: "doc.on.doc")
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }

                Button {
                    isCreatingNew = true
                    editingItem = PersonalCompletionsDocument.Item(value: "", trigger: "")
                } label: {
                    Image(systemName: "plus")
                }
            }
        }
        .onAppear {
            loadDocument()
        }
        .sheet(isPresented: $showShareSheet) {
            ActivityShareSheet(items: [doc.serialize()])
        }
        .sheet(item: $editingItem) { item in
            PersonalCompletionEditorSheet(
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
                        Text("每行一条，支持直接写词条（如 abc123 或邮箱），也支持「触发字母 = 词条」（或 Tab 分隔）。# 开头的注释行会被自动忽略，不会覆盖已有词条。")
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
                        Text("粘贴要导入的词条")
                    }
                }
                .warmFormStyle()
                .navigationTitle("批量导入词条")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("取消") { showBatchImportSheet = false }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("导入") {
                            let added = doc.mergeImportedText(batchImportText)
                            persistDocument(notice: added > 0 ? "已导入 \(added) 条新词条" : "没有新增有效词条（可能已存在或格式不符）")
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
        if !SharedSettings.shared.isAppGroupAvailable,
           SettingsBridge.shared.sync(),
           let bridged = SharedSettings.shared.personalCompletionsBridgeText {
            let current = WordLearner.readManualText(in: dir)
            if current != bridged {
                try? WordLearner.shared.writeManualText(bridged, in: dir)
            }
        }
        let raw = WordLearner.readManualText(in: dir)
        lastPersistedText = raw
        doc = PersonalCompletionsDocument.parse(raw)
        if !SharedSettings.shared.isAppGroupAvailable,
           SharedSettings.shared.personalCompletionsBridgeText == nil,
           !doc.items.isEmpty {
            mirrorManualCompletionsToBridgeIfNeeded(raw)
        }
    }

    private func upsertItem(_ saved: PersonalCompletionsDocument.Item) {
        if let idx = doc.items.firstIndex(where: { $0.id == saved.id }) {
            doc.items[idx] = saved
            persistDocument(notice: "已更新「\(saved.value)」")
        } else {
            doc.items.insert(saved, at: 0)
            persistDocument(notice: "已添加「\(saved.value)」")
        }
    }

    private func deleteItem(_ item: PersonalCompletionsDocument.Item) {
        guard let idx = doc.items.firstIndex(where: { $0.id == item.id }) else { return }
        let beforeText = doc.serialize()
        let removed = doc.items.remove(at: idx)
        let afterText = doc.serialize()
        withAnimation {
            undoDeleted = (removed, beforeText, afterText)
        }
        persistDocument(notice: nil)
    }

    private func undoDelete() {
        guard let undo = undoDeleted else { return }
        let dir = SharedSettings.shared.rimeUserDataDirectory()
        withAnimation {
            undoDeleted = nil
        }
        do {
            // 只把刚删掉的词条合并回磁盘当前内容，不覆盖这几秒内外部同步下来的新词条
            let merged = try WordLearner.shared.applyManualEdit(
                before: undo.afterText,
                after: undo.beforeText,
                in: dir
            )
            lastPersistedText = merged
            doc = PersonalCompletionsDocument.parse(merged)
            mirrorManualCompletionsToBridgeIfNeeded(merged)
            statusBanner = "已撤销删除「\(undo.item.value)」"
        } catch {
            statusBanner = "撤销失败：\(error.localizedDescription)"
        }
    }

    private func persistDocument(notice: String?) {
        let dir = SharedSettings.shared.rimeUserDataDirectory()
        let before = lastPersistedText.isEmpty ? nil : lastPersistedText
        let after = doc.serialize()
        do {
            // 先重读磁盘文件再按行三方合并，避免覆盖页面打开期间同步进来的词条
            let merged = try WordLearner.shared.applyManualEdit(before: before, after: after, in: dir)
            lastPersistedText = merged
            doc = PersonalCompletionsDocument.parse(merged)
            mirrorManualCompletionsToBridgeIfNeeded(merged)
            statusBanner = notice
        } catch {
            statusBanner = "保存失败：\(error.localizedDescription)"
        }
    }

    /// 无 App Group 时把最新词条原文写入钥匙串桥并立刻同步，让键盘扩展无需云端同步也能立即读到
    private func mirrorManualCompletionsToBridgeIfNeeded(_ text: String) {
        guard !SharedSettings.shared.isAppGroupAvailable else { return }
        SharedSettings.shared.personalCompletionsBridgeText = text
        SettingsBridge.shared.syncInBackground()
    }
}

private struct PersonalCompletionEditorSheet: View {
    let initialItem: PersonalCompletionsDocument.Item
    let isNew: Bool
    let onSave: (PersonalCompletionsDocument.Item) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var value: String
    @State private var trigger: String

    init(
        initialItem: PersonalCompletionsDocument.Item,
        isNew: Bool,
        onSave: @escaping (PersonalCompletionsDocument.Item) -> Void
    ) {
        self.initialItem = initialItem
        self.isNew = isNew
        self.onSave = onSave
        _value = State(initialValue: initialItem.value)
        _trigger = State(initialValue: initialItem.trigger)
    }

    private var validationError: String? {
        PersonalCompletionsDocument.Item.validate(value: value, trigger: trigger)
    }

    private var previewItem: PersonalCompletionsDocument.Item {
        PersonalCompletionsDocument.Item(id: initialItem.id, value: value, trigger: trigger)
    }

    var body: some View {
        CompatNavigationStack {
            Form {
                Section("词条内容") {
                    TextField("例如 user01@example.com 或 abc123", text: $value)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .warmCardRow()
                }

                Section {
                    TextField("可选，例如 mail 或 addr（留空按前 4 位触发）", text: $trigger)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .keyboardType(.asciiCapable)
                        .warmCardRow()
                } header: {
                    Text("触发字母（可选）")
                } footer: {
                    Text("填了触发字母后，打这几个字母就会立刻提示上面的词条；留空则按词条自身前 4 个字符自动提示。")
                }

                Section("实时预览") {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack(spacing: 6) {
                            Image(systemName: "sparkles")
                                .foregroundStyle(AppTheme.brand)
                            Text(previewItem.previewText)
                                .font(.subheadline.weight(.medium))
                        }
                        Text("保存格式：\(previewItem.renderLine().isEmpty ? "（空）" : previewItem.renderLine())")
                            .font(.system(.caption, design: .monospaced))
                            .foregroundStyle(Color.secondary)
                    }
                    .padding(.vertical, 2)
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
            .navigationTitle(isNew ? "添加补全词条" : "编辑补全词条")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        let cleaned = PersonalCompletionsDocument.Item(
                            id: initialItem.id,
                            value: value.trimmingCharacters(in: .whitespacesAndNewlines),
                            trigger: trigger.trimmingCharacters(in: .whitespacesAndNewlines)
                        )
                        onSave(cleaned)
                        dismiss()
                    }
                    .disabled(validationError != nil)
                }
            }
        }
        .tint(AppTheme.brand)
    }
}
