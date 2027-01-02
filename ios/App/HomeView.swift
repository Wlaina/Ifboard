import SwiftUI

/// 设置首页，样子和安卓 `MainFragment` 一样：大标题、搜索框、「键盘已就绪」、分组卡片。
/// iPad 上当左边那一栏用，没有卡片和说明，选中的分类有底色
struct HomeView: View {
    @ObservedObject var store: SettingsStore
    @ObservedObject var clipSyncVM: ClipSyncSettingsViewModel
    @ObservedObject var transferManager: FileTransferManager
    @Binding var searchText: String
    let isKeyboardEnabled: Bool
    var inSidebar = false
    var selected: SettingsCategory?
    let open: (CategoryRoute) -> Void
    let openGuide: () -> Void

    @Environment(\.accentToken) private var accentToken
    @FocusState private var searching: Bool

    private var query: String { searchText.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("Ifboard")
                    .font(Font(AppTheme.serif(inSidebar ? 28 : 36)))
                    .foregroundColor(AppTheme.text)
                    .padding(.horizontal, 4)
                    .padding(.top, 6)
                    .accessibilityAddTraits(.isHeader)
                searchBar
                if query.isEmpty {
                    content
                } else {
                    results
                }
            }
            .padding(.horizontal, inSidebar ? 12 : 16)
            .padding(.bottom, 24)
        }
        .background(ground.ignoresSafeArea())
        // 往下翻时内容别和状态栏的时间叠在一起
        .overlay(alignment: .top) { Color.clear.frame(height: 0).background(ground.ignoresSafeArea(edges: .top)) }
        .navigationTitle("Ifboard")
        .navigationBarHidden(true)
    }

    /// 左栏比右边深一点点，看得出是一整条
    private var ground: some View {
        ZStack {
            AppTheme.canvas
            if inSidebar { AppTheme.card.opacity(0.4) }
        }
    }

    private var searchBar: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass")
                .foregroundColor(AppTheme.muted)
                .accessibilityHidden(true)
            TextField("搜索设置，例如 模糊音 / mhy / 皮肤", text: $searchText)
                .font(.system(size: 15))
                .foregroundColor(AppTheme.text)
                .focused($searching)
                .submitLabel(.search)
                .autocapitalization(.none)
                .disableAutocorrection(true)
            if !searchText.isEmpty {
                Button {
                    searchText = ""
                    searching = false
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundColor(AppTheme.muted)
                        .frame(width: 32, height: 32)
                }
                .accessibilityLabel("清空")
            }
        }
        .padding(.leading, 14)
        .padding(.trailing, 10)
        .frame(minHeight: 48)
        .background(AppTheme.card, in: RoundedRectangle(cornerRadius: AppTheme.cardRadius, style: .continuous))
    }

    // MARK: 分类

    private var visibleUpdateVersion: String? {
        UpdateReminderPolicy.visibleVersion(
            foundVersion: SharedSettings.shared.foundVersion,
            currentVersion: UpdateCheck.currentVersion,
            skippedVersion: store.skippedUpdateVersion,
            autoCheckEnabled: store.autoCheckUpdate
        )
    }

    private var content: some View {
        VStack(alignment: .leading, spacing: 0) {
            if isKeyboardEnabled {
                row(title: "键盘已就绪", note: readyNote, category: .common) { IfboardLogoBadge(size: badgeSize) }
                    .background(cardFill, in: cardShape)
            } else {
                setupCard
            }
            if !inSidebar, let found = visibleUpdateVersion {
                updateBannerCard(version: found)
                    .padding(.top, 12)
            }
            ForEach(SettingsCategory.Group.allCases) { group in
                Text(group.rawValue)
                    .font(.system(size: 14, weight: .medium))
                    .foregroundColor(AppTheme.brandInk)
                    .padding(.leading, inSidebar ? 12 : 4)
                    .padding(.top, inSidebar ? 14 : 22)
                    .padding(.bottom, inSidebar ? 4 : 8)
                    .accessibilityAddTraits(.isHeader)
                groupCard(group.categories)
            }
        }
    }

    private var badgeSize: CGFloat { inSidebar ? 32 : 36 }
    private var cardShape: RoundedRectangle { RoundedRectangle(cornerRadius: AppTheme.cardRadius, style: .continuous) }
    private var cardFill: Color { inSidebar ? .clear : AppTheme.card }

    private var readyNote: String {
        clipSyncVM.syncEnabled ? "剪贴板同步：\(clipSyncVM.shortState)" : "点这里试打、检查系统权限"
    }

    private func groupCard(_ categories: [SettingsCategory]) -> some View {
        VStack(spacing: 0) {
            ForEach(categories) { category in
                if !inSidebar && category != categories.first {
                    AppTheme.border
                        .frame(height: 0.6)
                        .padding(.leading, 66)
                        .padding(.trailing, 16)
                }
                row(title: category.title, note: subtitle(for: category), category: category) {
                    CategoryBadge(category: category, size: badgeSize)
                }
            }
        }
        .background(cardFill, in: cardShape)
    }

    private func row<Badge: View>(
        title: String, note: String, category: SettingsCategory, @ViewBuilder badge: () -> Badge
    ) -> some View {
        Button {
            searching = false
            open(CategoryRoute(category))
        } label: {
            HStack(spacing: inSidebar ? 12 : 14) {
                badge()
                VStack(alignment: .leading, spacing: 1) {
                    Text(title)
                        .font(.system(size: inSidebar ? 16 : 17, weight: .medium))
                        .foregroundColor(AppTheme.text)
                    if !inSidebar {
                        Text(note)
                            .font(.system(size: 14))
                            .foregroundColor(AppTheme.muted)
                    }
                }
                .lineLimit(1)
                Spacer(minLength: 4)
                if !inSidebar { chevron }
            }
            .padding(.leading, inSidebar ? 12 : 16)
            .padding(.trailing, 12)
            .padding(.vertical, inSidebar ? 7 : 10)
            .frame(minHeight: inSidebar ? 48 : 66)
            .contentShape(Rectangle())
        }
        .buttonStyle(HomeRowStyle(selected: inSidebar && selected == category))
        .accessibilityElement(children: .combine)
    }

    private var chevron: some View {
        Image(systemName: "chevron.right")
            .font(.system(size: 13, weight: .semibold))
            .foregroundColor(AppTheme.muted)
            .frame(width: 20)
            .accessibilityHidden(true)
    }

    /// 能一眼看出当前状态的分类显示状态，其余显示里面有什么
    private func subtitle(for category: SettingsCategory) -> String {
        switch category {
        case .sync:
            guard store.featureSyncEnabled else { return "已关闭" }
            if store.featureTransferEnabled && !transferManager.stagedFiles.isEmpty {
                return "有 \(transferManager.stagedFiles.count) 个文件等着发送"
            }
            let last = SharedSettings.shared.dictSyncLastTimeMs
            if last > 0 {
                let format = DateFormatter()
                format.locale = Locale(identifier: "zh_CN")
                format.dateFormat = "M月d日 HH:mm"
                return "上次同步 " + format.string(from: Date(timeIntervalSince1970: TimeInterval(last) / 1000))
            }
            return clipSyncVM.syncEnabled ? category.shortDesc : "还没设置 · \(category.shortDesc)"
        case .about:
            let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?"
            if let found = visibleUpdateVersion { return "v\(version) · 有新版本 \(found)" }
            return "v\(version) · 新手引导、常见问题"
        default:
            return category.shortDesc
        }
    }

    // MARK: 更新提醒横幅（#10–#12）

    private func updateBannerCard(version: String) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                CategoryIconBadge(systemName: "arrow.down.circle.fill", tint: AppTheme.onBrand, background: AppTheme.brand, size: 34)
                VStack(alignment: .leading, spacing: 2) {
                    Text("发现新版本 v\(version)")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundColor(AppTheme.text)
                    Text("前往 GitHub 发布页查看更新说明与安装包")
                        .font(.system(size: 13))
                        .foregroundColor(AppTheme.muted)
                }
            }
            HStack(spacing: 8) {
                Button {
                    searching = false
                    open(CategoryRoute(.about, highlightSettingId: "oneClickCheck"))
                } label: {
                    Text("查看更新")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundColor(AppTheme.onBrand)
                        .frame(maxWidth: .infinity, minHeight: 36)
                        .background(AppTheme.brand, in: Capsule())
                }
                Button {
                    store.skippedUpdateVersion = version
                    SettingsBridge.shared.syncInBackground()
                } label: {
                    Text("跳过此版本")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundColor(AppTheme.brandInk)
                        .padding(.horizontal, 14)
                        .frame(minHeight: 36)
                        .background(AppTheme.canvas, in: Capsule())
                        .overlay(Capsule().strokeBorder(AppTheme.brand.opacity(0.4), lineWidth: 1))
                }
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(AppTheme.brandSoft, in: cardShape)
    }

    // MARK: 还没启用键盘

    private var setupCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                CategoryIconBadge(systemName: "keyboard", tint: AppTheme.onBrand, background: AppTheme.brand, size: 38)
                VStack(alignment: .leading, spacing: 3) {
                    Text("启用 Ifboard 键盘")
                        .font(.system(size: 17, weight: .medium))
                        .foregroundColor(AppTheme.text)
                    Text("在「设置 → 通用 → 键盘 → 添加新键盘」里选 Ifboard，再打开「允许完全访问」")
                        .font(.system(size: 14))
                        .foregroundColor(AppTheme.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            HStack(spacing: 8) {
                Button {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                } label: {
                    Text("去系统设置")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundColor(AppTheme.onBrand)
                        .frame(maxWidth: .infinity, minHeight: 38)
                        .background(AppTheme.brand, in: Capsule())
                }
                Button(action: openGuide) {
                    Text("新手引导")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundColor(AppTheme.brandInk)
                        .padding(.horizontal, 14)
                        .frame(minHeight: 38)
                        .background(AppTheme.canvas, in: Capsule())
                        .overlay(Capsule().strokeBorder(AppTheme.brand.opacity(0.4), lineWidth: 1))
                }
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .background(AppTheme.brandSoft, in: cardShape)
    }

    // MARK: 搜索结果

    @ViewBuilder
    private var results: some View {
        let items = SettingsSearchCatalog.search(query)
        if items.isEmpty {
            VStack(spacing: 14) {
                Text("没有找到「\(query)」")
                    .font(.system(size: 17, weight: .medium))
                    .foregroundColor(AppTheme.text)
                Text("试试中文关键词或拼音首字母，例如：")
                    .font(.system(size: 14))
                    .foregroundColor(AppTheme.muted)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 74), spacing: 8)], spacing: 8) {
                    ForEach(SettingsSearchCatalog.quickSuggestions, id: \.self) { term in
                        Button {
                            searchText = term
                        } label: {
                            Text(term)
                                .font(.system(size: 14, weight: .medium))
                                .foregroundColor(AppTheme.brandInk)
                                .frame(maxWidth: .infinity, minHeight: 34)
                                .background(AppTheme.brandSoft, in: Capsule())
                        }
                    }
                }
            }
            .multilineTextAlignment(.center)
            .padding(16)
            .frame(maxWidth: .infinity)
            .background(AppTheme.card, in: cardShape)
        } else {
            Text("找到 \(items.count) 项")
                .font(.system(size: 16, weight: .medium))
                .foregroundColor(AppTheme.text)
                .padding(.horizontal, 6)
            LazyVStack(spacing: 0) {
                ForEach(items) { item in
                    if item.id != items.first?.id {
                        AppTheme.border.frame(height: 0.6).padding(.horizontal, 16)
                    }
                    resultRow(item)
                }
            }
            .background(AppTheme.card, in: cardShape)
        }
    }

    private func resultRow(_ item: SearchableSettingItem) -> some View {
        Button {
            searching = false
            open(CategoryRoute(item.category, highlightSettingId: item.id))
        } label: {
            HStack(spacing: 12) {
                CategoryBadge(category: item.category, size: 32)
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.title)
                        .font(.system(size: 17, weight: .medium))
                        .foregroundColor(AppTheme.text)
                    Text(item.subtitle)
                        .font(.system(size: 13.5))
                        .foregroundColor(AppTheme.muted)
                }
                .lineLimit(2)
                .multilineTextAlignment(.leading)
                Spacer(minLength: 8)
                if !inSidebar {
                    Text(item.category.title)
                        .font(.system(size: 12.5))
                        .foregroundColor(AppTheme.brandInk)
                        .lineLimit(1)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .frame(minHeight: 60)
            .contentShape(Rectangle())
        }
        .buttonStyle(HomeRowStyle(selected: false))
    }
}

private struct HomeRowStyle: ButtonStyle {
    let selected: Bool

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(
                RoundedRectangle(cornerRadius: AppTheme.cardRadius, style: .continuous)
                    .fill(selected || configuration.isPressed ? AppTheme.brandSoft : Color.clear)
            )
    }
}
