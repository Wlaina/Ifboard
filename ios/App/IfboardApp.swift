import Combine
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

private enum AppRoute: Hashable {
    case category(CategoryRoute)
    case transfer
}

struct ContentView: View {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var store = SettingsStore()
    @StateObject private var clipSyncVM = ClipSyncSettingsViewModel()
    @StateObject private var dictSyncVM = DictSyncViewModel()
    @ObservedObject private var transferManager = FileTransferManager.shared

    @State private var navPath = NavigationPath()
    @State private var searchText = ""
    @State private var isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
    /// 首页 onAppear 在每次从分类页返回时都会触发：网络与回调初始化只做一次
    @State private var didBootstrap = false

    private var searchResults: [SearchableSettingItem] {
        SettingsSearchCatalog.search(searchText)
    }

    private var isSearching: Bool {
        !searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private var appShortVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?"
    }

    var body: some View {
        NavigationStack(path: $navPath) {
            List {
                if isSearching {
                    searchResultsSection
                } else {
                    if !isKeyboardEnabled {
                        keyboardSetupBannerSection
                    }
                    brandSummarySection
                    categoriesSection
                }
            }
            .listStyle(.insetGrouped)
            .warmFormStyle()
            .navigationTitle("Ifboard")
            .searchable(
                text: $searchText,
                placement: .navigationBarDrawer(displayMode: .always),
                prompt: "搜索设置，例如 模糊音 / mhy / 皮肤"
            )
            .navigationDestination(for: AppRoute.self) { appRoute in
                switch appRoute {
                case .category(let route):
                    CategoryDetailRouter(
                        route: route,
                        store: store,
                        clipSyncVM: clipSyncVM,
                        dictSyncVM: dictSyncVM,
                        isKeyboardEnabled: isKeyboardEnabled,
                        onRefreshAll: {
                            SettingsBridge.shared.sync()
                            store.reload()
                            clipSyncVM.reload()
                            dictSyncVM.reload()
                            isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
                        }
                    )
                case .transfer:
                    TransferView()
                }
            }
            .onAppear {
                guard !didBootstrap else {
                    isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
                    return
                }
                didBootstrap = true
                // 冷启动不会触发 scenePhase 的 .active 变化：先把键盘写回钥匙串的设置拉过来再读
                SettingsBridge.shared.sync()
                let settingsStore = store
                dictSyncVM.onSettingsSynced = { [weak settingsStore] in
                    // 词库同步会顺带拉回云端的个人设置与触摸习惯，刷新界面上的值
                    settingsStore?.reload()
                }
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
                isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
                Task {
                    await LocalNetworkPermissionChecker.shared.probe(force: false)
                    FileTransferManager.shared.onAppBecameActive()
                    ClipSyncManager.shared.onAppBecameActive()
                }
            }
            .onOpenURL { url in
                SettingsBridge.shared.sync()
                store.reload()
                clipSyncVM.reload()
                dictSyncVM.reload()
                isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
                let host = url.host?.lowercased() ?? ""
                let path = url.path.lowercased()
                if host == "transfer" || path.hasPrefix("/transfer") {
                    FileTransferManager.shared.handleOpenTransferURL(url)
                    // 回到首页再进传输页：从键盘反复点「传输文件」不会一层层叠出好几个传输页
                    var newPath = NavigationPath()
                    newPath.append(AppRoute.transfer)
                    navPath = newPath
                } else if host == "keyboard" || path.hasPrefix("/keyboard") {
                    // 键盘状态面板「虚拟键盘」→「按键」分类
                    var newPath = NavigationPath()
                    newPath.append(AppRoute.category(CategoryRoute(.keys)))
                    navPath = newPath
                } else if host == "settings" || path.hasPrefix("/settings") {
                    // 键盘工具栏「设置」→ 设置首页
                    navPath = NavigationPath()
                    searchText = ""
                }
            }
            .onChange(of: scenePhase) { newPhase in
                switch newPhase {
                case .active:
                    SettingsBridge.shared.sync()
                    store.reload()
                    clipSyncVM.reload()
                    dictSyncVM.reload()
                    isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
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
        .tint(AppTheme.brand)
        // 在主 App 里改了设置后马上写进钥匙串：用「常用 → 试一试」直接弹键盘也能用上新设置
        .onReceive(store.objectWillChange.debounce(for: .milliseconds(400), scheduler: RunLoop.main)) { _ in
            // 合并时若拉到了键盘那边改过的值（回调只在有变化时触发），刷新界面
            SettingsBridge.shared.syncInBackground { [weak settingsStore = store] in
                settingsStore?.reload()
            }
        }
    }

    // MARK: - 键盘未启用引导卡片

    private var keyboardSetupBannerSection: some View {
        Section {
            VStack(alignment: .leading, spacing: 12) {
                HStack(alignment: .top, spacing: 12) {
                    CategoryIconBadge(
                        systemName: "keyboard.badge.ellipsis",
                        tint: .white,
                        background: AppTheme.brand,
                        size: 38
                    )
                    VStack(alignment: .leading, spacing: 4) {
                        Text("启用 Ifboard 键盘")
                            .font(.headline)
                            .foregroundStyle(.primary)
                        Text("前往「设置 → 通用 → 键盘 → 添加新键盘」勾选 Ifboard，并打开「允许完全访问」。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                HStack(spacing: 10) {
                    Button {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    } label: {
                        Label("前往系统设置", systemImage: "gear")
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(AppTheme.brand)

                    Button {
                        navPath.append(AppRoute.category(CategoryRoute(.common, highlightSettingId: "enableKeyboard")))
                    } label: {
                        Text("详细引导")
                            .font(.subheadline.weight(.medium))
                    }
                    .buttonStyle(.bordered)
                }
            }
            .padding(.vertical, 6)
            .listRowBackground(AppTheme.brandSoft)
        }
    }

    // MARK: - 顶部概览卡片

    private var brandSummarySection: some View {
        Section {
            HStack(spacing: 12) {
                IfboardLogoBadge(size: 42)
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        Text("Ifboard 控制中心")
                            .font(.subheadline.weight(.semibold))
                        StatusPillBadge(
                            text: store.schema == .rimeIce ? "雾凇全拼" : "小鹤双拼",
                            tint: AppTheme.brandInk,
                            background: AppTheme.brandSoft
                        )
                    }
                    HStack(spacing: 8) {
                        Label(
                            isKeyboardEnabled ? "键盘已启用" : "待启用键盘",
                            systemImage: isKeyboardEnabled ? "checkmark.circle.fill" : "exclamationmark.circle.fill"
                        )
                        .font(.caption)
                        .foregroundStyle(isKeyboardEnabled ? AppTheme.sage : AppTheme.amber)

                        if clipSyncVM.syncEnabled {
                            Text("· 同步\(clipSyncVM.shortState)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                }
                Spacer(minLength: 0)
            }
            .padding(.vertical, 2)
            .warmCardRow()
        }
    }

    // MARK: - 8 个分类列表（严格对齐 Windows 顺序）

    private var categoriesSection: some View {
        Section("设置分类") {
            ForEach(SettingsCategory.allCases) { category in
                NavigationLink(value: AppRoute.category(CategoryRoute(category))) {
                    HStack(spacing: 12) {
                        CategoryIconBadge(systemName: category.systemImage)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(category.title)
                                .font(.body.weight(.medium))
                                .foregroundStyle(.primary)
                            Text(subtitle(for: category))
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                        Spacer(minLength: 4)
                        if category == .sync && !transferManager.stagedFiles.isEmpty {
                            StatusPillBadge(
                                text: "待发 \(transferManager.stagedFiles.count)",
                                tint: AppTheme.brandInk,
                                background: AppTheme.brandSoft
                            )
                        }
                    }
                    .padding(.vertical, 3)
                }
                .warmCardRow()
            }
        }
    }

    private func subtitle(for category: SettingsCategory) -> String {
        switch category {
        case .common:
            return "\(store.schema == .rimeIce ? "雾凇全拼" : "小鹤双拼") · 启用引导与试打"
        case .keys:
            let glide = store.glideTyping ? "滑行开" : "滑行关"
            let haptic = store.hapticOnKeyPress ? "触感开" : "触感关"
            return "英文辅助 · 手势 · \(glide) · \(haptic)"
        case .candidates:
            var fuzzyCount = 0
            if store.fuzzyZhChSh { fuzzyCount += 1 }
            if store.fuzzyEnEng { fuzzyCount += 1 }
            if store.fuzzyInIng { fuzzyCount += 1 }
            return "模糊音（\(fuzzyCount) 项开）· 双拼编码 · 网格与表情"
        case .appearance:
            return "\(store.themeStyle.shortName) · \(store.themeAppearance.displayName) · 高度 \(Int(store.keyboardHeightScalePercent.rounded()))%"
        case .sync:
            if transferManager.isLanConnected {
                return "已连 \(transferManager.connectedHubName ?? "电脑") · 剪贴板与文件传输"
            }
            return clipSyncVM.syncEnabled
                ? "剪贴板\(clipSyncVM.shortState) · 文件传输与历史"
                : "剪贴板同步、文件传输与本地历史"
        case .dictionary:
            return dictSyncVM.syncConfigured
                ? "上次同步：\(dictSyncVM.lastSyncTimeText)"
                : "词库、个人设置与自定义短语同步"
        case .advanced:
            return "App Group \(store.appGroupAvailable ? "可用" : "独立容器") · 签名诊断与性能日志"
        case .about:
            return "版本 \(appShortVersion) · 开源许可"
        }
    }

    // MARK: - 搜索结果列表

    @ViewBuilder
    private var searchResultsSection: some View {
        let results = searchResults
        if results.isEmpty {
            Section {
                VStack(spacing: 14) {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 30))
                        .foregroundStyle(AppTheme.brand.opacity(0.7))
                    Text("没有找到「\(searchText.trimmingCharacters(in: .whitespacesAndNewlines))」相关设置")
                        .font(.subheadline.weight(.medium))
                        .multilineTextAlignment(.center)
                    Text("试试中文关键词或拼音首字母，例如：")
                        .font(.caption)
                        .foregroundStyle(.secondary)

                    LazyVGrid(
                        columns: [GridItem(.adaptive(minimum: 74), spacing: 8)],
                        spacing: 8
                    ) {
                        ForEach(SettingsSearchCatalog.quickSuggestions, id: \.self) { term in
                            Button {
                                searchText = term
                            } label: {
                                Text(term)
                                    .font(.caption.weight(.medium))
                                    .foregroundStyle(AppTheme.brandInk)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 6)
                                    .frame(maxWidth: .infinity)
                                    .background(AppTheme.brandSoft, in: Capsule())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.top, 2)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 20)
                .warmCardRow()
            }
        } else {
            Section("搜索结果（\(results.count)）") {
                ForEach(results) { item in
                    Button {
                        navPath.append(AppRoute.category(CategoryRoute(item.category, highlightSettingId: item.id)))
                    } label: {
                        HStack(spacing: 12) {
                            CategoryIconBadge(systemName: item.category.systemImage, size: 30)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(item.title)
                                    .font(.subheadline.weight(.medium))
                                    .foregroundStyle(.primary)
                                Text(item.subtitle)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(2)
                            }
                            Spacer(minLength: 6)
                            StatusPillBadge(
                                text: item.category.title,
                                tint: AppTheme.brandInk,
                                background: AppTheme.brandSoft
                            )
                        }
                        .padding(.vertical, 2)
                    }
                    .warmCardRow()
                }
            }
        }
    }
}
