import Combine
import SwiftUI
import UIKit

@main
struct IfboardApp: App {
    @UIApplicationDelegateAdaptor(IfboardAppDelegate.self) private var appDelegate

    init() {
        // iOS 15 的列表是 UITableView，自带灰底会盖住暖纸底色
        if #unavailable(iOS 16.0) {
            UITableView.appearance().backgroundColor = .clear
        }
        #if DEBUG
        DebugTyping.applySettings()
        #endif
    }

    var body: some Scene {
        WindowGroup {
            // 界面统一显示简体中文，不跟系统语言变（与安卓、Windows 1.6.0 一致）；
            // 系统控件的文字由 Info.plist 的 CFBundleLocalizations = zh-Hans 决定
            root
                .environment(\.locale, Locale(identifier: "zh_Hans_CN"))
        }
    }

    @ViewBuilder
    private var root: some View {
        #if DEBUG
        if let kind = DebugTyping.kind {
            DebugTypingView(kind: kind)
        } else {
            mainView
        }
        #else
        mainView
        #endif
    }

    private var mainView: some View {
        ContentView()
            .overlay(ManualClipSyncCard(model: ManualClipSync.shared))
    }
}

private enum AppRoute: Hashable {
    case category(CategoryRoute)
    case transfer
}

struct ContentView: View {
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @StateObject private var store = SettingsStore()
    @StateObject private var clipSyncVM = ClipSyncSettingsViewModel()
    @StateObject private var dictSyncVM = DictSyncViewModel()
    @ObservedObject private var transferManager = FileTransferManager.shared

    @State private var navPath: [AppRoute] = []
    @State private var selectedPadRoute: AppRoute? = .category(CategoryRoute(.inputSchema))
    @State private var searchText = ""
    @State private var isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
    /// 首页 onAppear 在每次从分类页返回时都会触发：网络与回调初始化只做一次
    @State private var didBootstrap = false
    @State private var showSyncWizard = false
    @State private var syncWizardIsOnboarding = false

    private var isPad: Bool { SharedSettings.isPadDevice }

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
        Group {
            if isPad {
                padSplitBody
            } else {
                phoneStackBody
            }
        }
        .tint(AppTheme.brand)
        .onAppear {
            bootstrapIfNeeded()
        }
        .onOpenURL { url in
            handleOpenURL(url)
        }
        .onReceive(NotificationCenter.default.publisher(for: ClipActionInbox.notification)) { _ in
            ManualClipSync.shared.runPending()
        }
        .onReceive(ManualClipSync.shared.$phase) { phase in
            if case .done = phase { clipSyncVM.reload() }
        }
        .onChange(of: scenePhase) { newPhase in
            handleScenePhaseChange(newPhase)
        }
        // 在主 App 里改了设置后马上写进钥匙串：用「输入方案与语言 → 试一试」直接弹键盘也能用上新设置
        .onReceive(store.objectWillChange.debounce(for: .milliseconds(400), scheduler: RunLoop.main)) { _ in
            // 合并时若拉到了键盘那边改过的值（回调只在有变化时触发），刷新界面
            SettingsBridge.shared.syncInBackground { [weak settingsStore = store] in
                settingsStore?.reload()
            }
        }
        .sheet(isPresented: $showSyncWizard) {
            SyncWizardView(
                isOnboarding: syncWizardIsOnboarding,
                isKeyboardEnabled: isKeyboardEnabled
            ) {
                store.reload()
                clipSyncVM.reload()
                dictSyncVM.reload()
                isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
            }
        }
    }

    @ViewBuilder
    private var phoneStackBody: some View {
        if #available(iOS 16.0, *) {
            NavigationStack(path: $navPath) {
                homeListView
                    .navigationDestination(for: AppRoute.self) { appRoute in
                        destinationView(for: appRoute)
                    }
            }
        } else {
            legacyStack(
                homeListView,
                route: Binding(get: { navPath.last }, set: { navPath = $0.map { [$0] } ?? [] })
            )
        }
    }

    @ViewBuilder
    private var padSplitBody: some View {
        if #available(iOS 16.0, *) {
            NavigationSplitView {
                padSidebar
            } detail: {
                NavigationStack {
                    padDetail
                }
                .id(selectedPadRoute)
            }
            .navigationSplitViewStyle(.balanced)
        } else if horizontalSizeClass == .compact {
            // 分屏或侧拉时太窄，放不下两栏
            legacyStack(padSidebar, route: $selectedPadRoute)
        } else {
            // iPadOS 15 的 NavigationView 竖屏会把侧栏藏起来，这里自己并排两栏
            HStack(spacing: 0) {
                CompatNavigationStack { padSidebar }
                    .frame(width: 320)
                Divider().ignoresSafeArea()
                CompatNavigationStack { padDetail }
                    .id(selectedPadRoute)
            }
            .background(AppTheme.canvas.ignoresSafeArea())
        }
    }

    /// iOS 15：用一个看不见的链接打开 `route` 指向的页面，返回时把它清空
    private func legacyStack<Root: View>(_ root: Root, route: Binding<AppRoute?>) -> some View {
        NavigationView {
            root.background(
                NavigationLink(
                    isActive: Binding(
                        get: { route.wrappedValue != nil },
                        set: { if !$0 { route.wrappedValue = nil } }
                    )
                ) {
                    if let current = route.wrappedValue {
                        destinationView(for: current)
                    }
                } label: {
                    EmptyView()
                }
                .hidden()
            )
        }
        .navigationViewStyle(.stack)
    }

    private var padSidebar: some View {
        List {
            if isSearching {
                searchResultsSection
            } else {
                if !isKeyboardEnabled {
                    keyboardSetupBannerSection
                }
                brandSummarySection
                padCategoriesSection
            }
        }
        .listStyle(.insetGrouped)
        .warmFormStyle(applyPadMaxWidth: false)
        .navigationTitle("Ifboard")
        .searchable(
            text: $searchText,
            placement: .navigationBarDrawer(displayMode: .always),
            prompt: "搜索设置，例如 模糊音 / 分体 / 皮肤"
        )
    }

    private var padDetail: some View {
        destinationView(for: selectedPadRoute ?? .category(CategoryRoute(.inputSchema)))
    }

    private var homeListView: some View {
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
        .warmFormStyle(applyPadMaxWidth: false)
        .navigationTitle("Ifboard")
        .searchable(
            text: $searchText,
            placement: .navigationBarDrawer(displayMode: .always),
            prompt: "搜索设置，例如 模糊音 / mhy / 皮肤"
        )
    }

    @ViewBuilder
    private func destinationView(for appRoute: AppRoute) -> some View {
        switch appRoute {
        case .category(let route):
            CategoryDetailRouter(
                route: route,
                store: store,
                clipSyncVM: clipSyncVM,
                dictSyncVM: dictSyncVM,
                isKeyboardEnabled: isKeyboardEnabled,
                onOpenSyncWizard: {
                    syncWizardIsOnboarding = false
                    showSyncWizard = true
                },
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

    private func openRoute(_ route: AppRoute) {
        if isPad {
            selectedPadRoute = route
        } else {
            navPath.append(route)
        }
    }

    private func bootstrapIfNeeded() {
        guard !didBootstrap else {
            isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
            return
        }
        didBootstrap = true
        PinSyncManager.shared.start()
        PinSyncManager.shared.onChanged = { [weak vm = clipSyncVM] in vm?.reloadHistory() }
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
        // 首次安装且尚未配置过任何同步时自动弹出引导向导；已配置过的老用户不弹
        if !SharedSettings.shared.onboardingSyncCompleted
            && !ClipSyncManager.shared.isPaired
            && !RimeDictSyncManager.shared.isSyncConfigured {
            syncWizardIsOnboarding = true
            showSyncWizard = true
        }
        Task {
            await LocalNetworkPermissionChecker.shared.probe(force: false)
            FileTransferManager.shared.onAppBecameActive()
            ClipSyncManager.shared.onAppBecameActive()
            PinSyncManager.shared.sync(minGapMs: 0)
            await RimeDictSyncManager.shared.runAutoSyncIfDueFromMainApp()
        }
        ManualClipSync.shared.runPending()
        ClipQuickActions.refresh()
        #if DEBUG
        // 自动验证用：启动参数 -ifboard.debug.url 直接打开某一页，避开系统的「要打开吗」弹窗
        if let raw = UserDefaults.standard.string(forKey: "ifboard.debug.url"), let url = URL(string: raw) {
            DispatchQueue.main.asyncAfter(deadline: .now() + 1) { handleOpenURL(url) }
        }
        #endif
    }

    private func handleOpenURL(_ url: URL) {
        SettingsBridge.shared.sync()
        store.reload()
        clipSyncVM.reload()
        dictSyncVM.reload()
        isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
        let host = url.host?.lowercased() ?? ""
        let path = url.path.lowercased()
        if host == "transfer" || path.hasPrefix("/transfer") {
            if FeatureAvailability.transferEnabled {
                FileTransferManager.shared.handleOpenTransferURL(url)
            }
            if isPad {
                selectedPadRoute = .transfer
            } else {
                navPath = [.transfer]
            }
        } else if host == "clip" {
            // ifboard://clip/sync：给旧系统的快捷指令「打开 URL」用
            ClipActionInbox.post(String(path.drop(while: { $0 == "/" })))
        } else if host == "keyboard" || path.hasPrefix("/keyboard") {
            if isPad {
                selectedPadRoute = .category(CategoryRoute(.keys))
            } else {
                navPath = [.category(CategoryRoute(.keys))]
            }
        } else if host == "settings" || path.hasPrefix("/settings") {
            navPath = []
            searchText = ""
        }
    }

    private func handleScenePhaseChange(_ newPhase: ScenePhase) {
        switch newPhase {
        case .active:
            SettingsBridge.shared.sync()
            store.reload()
            clipSyncVM.reload()
            dictSyncVM.reload()
            isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
            Task {
                // 从控制中心按钮打开的：先让那个动作做，免得「只下载」时自动同步抢着把本机的发出去
                try? await Task.sleep(nanoseconds: 400_000_000)
                while ManualClipSync.shared.isBusy {
                    try? await Task.sleep(nanoseconds: 200_000_000)
                }
                await LocalNetworkPermissionChecker.shared.probe(force: false)
                PinSyncManager.shared.sync(minGapMs: 60_000)
                if FeatureAvailability.syncEnabled && ClipSyncManager.shared.isEnabled && ClipSyncManager.shared.isPaired {
                    if !FileTransferManager.shared.isLanConnected {
                        _ = await ClipSyncManager.shared.syncNow(readPasteboard: true)
                        clipSyncVM.reload()
                    }
                    FileTransferManager.shared.onAppBecameActive()
                } else {
                    FileTransferManager.shared.onAppBecameActive()
                }
                ClipSyncManager.shared.onAppBecameActive()
                await RimeDictSyncManager.shared.runAutoSyncIfDueFromMainApp()
            }
        case .background:
            SettingsBridge.shared.sync()
            ClipQuickActions.refresh()
            RimeDictSyncManager.shared.onAppEnteredBackground()
            FileTransferManager.shared.onAppEnteredBackground()
            ClipSyncManager.shared.onAppEnteredBackground()
        case .inactive:
            SettingsBridge.shared.sync()
        default:
            break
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
                            .foregroundStyle(Color.primary)
                        Text("前往「设置 → 通用 → 键盘 → 添加新键盘」勾选 Ifboard，并打开「允许完全访问」。")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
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
                        openRoute(.category(CategoryRoute(.inputSchema, highlightSettingId: "enableKeyboard")))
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
                            text: store.schema.statusLabel,
                            tint: AppTheme.brandInk,
                            background: AppTheme.brandSoft
                        )
                    }
                    HStack(spacing: 8) {
                        // 不用 Label：在列表里它会给图标留一整列，对勾和文字隔得很远
                        HStack(spacing: 4) {
                            Image(systemName: isKeyboardEnabled ? "checkmark.circle.fill" : "exclamationmark.circle.fill")
                                .accessibilityHidden(true)
                            Text(isKeyboardEnabled ? "键盘已启用" : "待启用键盘")
                        }
                        .font(.caption)
                        .foregroundStyle(isKeyboardEnabled ? AppTheme.sage : AppTheme.amber)

                        if clipSyncVM.syncEnabled {
                            Text("· 同步\(clipSyncVM.shortState)")
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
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
            ForEach(SettingsCategory.visibleCases) { category in
                categoryLink(category)
                    .warmCardRow()
            }
        }
    }

    @ViewBuilder
    private func categoryLink(_ category: SettingsCategory) -> some View {
        let route = AppRoute.category(CategoryRoute(category))
        if #available(iOS 16.0, *) {
            NavigationLink(value: route) {
                categoryRowContent(category)
            }
        } else {
            NavigationLink {
                destinationView(for: route)
            } label: {
                categoryRowContent(category)
            }
        }
    }

    private var padCategoriesSection: some View {
        Section("设置分类") {
            ForEach(SettingsCategory.visibleCases) { category in
                let isSelected: Bool = {
                    if case .category(let r) = selectedPadRoute {
                        return r.category == category
                    }
                    return false
                }()
                Button {
                    selectedPadRoute = .category(CategoryRoute(category))
                } label: {
                    categoryRowContent(category)
                }
                .listRowBackground(isSelected ? AppTheme.brandSoft : AppTheme.card)
            }
        }
    }

    private func categoryRowContent(_ category: SettingsCategory) -> some View {
        HStack(spacing: 12) {
            CategoryIconBadge(systemName: category.systemImage)
            VStack(alignment: .leading, spacing: 2) {
                Text(category.title)
                    .font(.body.weight(.medium))
                    .foregroundStyle(Color.primary)
                Text(subtitle(for: category))
                    .font(.caption)
                    .foregroundStyle(Color.secondary)
                    .lineLimit(1)
            }
            Spacer(minLength: 4)
            if category == .syncTransfer && store.featureSyncEnabled && store.featureTransferEnabled && !transferManager.stagedFiles.isEmpty {
                StatusPillBadge(
                    text: "待发 \(transferManager.stagedFiles.count)",
                    tint: AppTheme.brandInk,
                    background: AppTheme.brandSoft
                )
            }
        }
        .padding(.vertical, 3)
    }

    private func subtitle(for category: SettingsCategory) -> String {
        switch category {
        case .inputSchema:
            return "\(store.schema.statusLabel) · \(store.enabledKeyboardLayouts.count) 个外语布局"
        case .dictionary:
            var fuzzyCount = 0
            if store.fuzzyZhChSh { fuzzyCount += 1 }
            if store.fuzzyEnEng { fuzzyCount += 1 }
            if store.fuzzyInIng { fuzzyCount += 1 }
            return "学到的词 · 补全词条 · 模糊音（\(fuzzyCount) 项开）"
        case .candidates:
            return "双拼编码 · 候选网格 · 表情与默认肤色"
        case .keys:
            let glide = store.glideTyping ? "滑行开" : "滑行关"
            return "空格触控板 · 按键手势 · \(glide) · 单手模式"
        case .translate:
            let n = TranslateLang.shown(saved: store.translateLangs).count
            return "\(store.translateSource.displayName) · \(n) 种语言"
        case .tablet:
            let split = store.ipadSplitKeyboardEnabled ? "分体开" : "分体关"
            let cursor = store.ipadTwoFingerCursorEnabled ? "双指光标开" : "双指光标关"
            return "\(cursor) · \(split) · 分体宽度 \(Int(store.ipadSplitGapPercent.rounded()))%"
        case .appearance:
            return "\(store.themeStyle.shortName) · \(store.themeAppearance.displayName) · 高度 \(Int(store.keyboardHeightScalePercent.rounded()))%"
        case .soundHaptic:
            let haptic = store.hapticOnKeyPress ? "振动开" : "振动关"
            let sound = store.soundOnKeyPress ? "按键音开" : "按键音关"
            return "\(haptic) · \(sound)"
        case .clipboard:
            return store.clipboardListening ? "已开启剪贴板（保留 \(store.clipboardHistoryLimit) 条）" : "已关闭剪贴板"
        case .syncTransfer:
            if !store.featureSyncEnabled {
                return "同步已关闭"
            }
            if store.featureTransferEnabled && transferManager.isLanConnected {
                return "\(store.syncMethod.shortName) · 已连 \(transferManager.connectedHubName ?? "电脑")"
            }
            return "主同步：\(store.syncMethod.displayName) · \(store.autoSyncEnabled ? "自动同步开" : "仅手动")"
        case .advanced:
            return "本地与云端备份 · 一键检查更新 · 诊断"
        case .about:
            return "版本 \(appShortVersion) · 手势速查与开源许可"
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
                        .foregroundStyle(Color.secondary)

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
                        openRoute(.category(CategoryRoute(item.category, highlightSettingId: item.id)))
                    } label: {
                        HStack(spacing: 12) {
                            CategoryIconBadge(systemName: item.category.systemImage, size: 30)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(item.title)
                                    .font(.subheadline.weight(.medium))
                                    .foregroundStyle(Color.primary)
                                Text(item.subtitle)
                                    .font(.caption)
                                    .foregroundStyle(Color.secondary)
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
