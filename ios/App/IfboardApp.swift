import Combine
import SwiftUI
import UIKit

@main
struct IfboardApp: App {
    @UIApplicationDelegateAdaptor(IfboardAppDelegate.self) private var appDelegate

    init() {
        AppTheme.applyTitleFont()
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

/// 系统默认在竖屏时把侧栏收起来，一打开只看到某一页，找不到首页；这里竖屏也并排显示
@available(iOS 16.0, *)
private struct PadSplit<Sidebar: View, Detail: View>: View {
    let sidebar: Sidebar
    let detail: Detail
    @State private var columns = NavigationSplitViewVisibility.all

    var body: some View {
        NavigationSplitView(columnVisibility: $columns) { sidebar } detail: { detail }
            .navigationSplitViewStyle(.balanced)
    }
}

struct ContentView: View {
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @StateObject private var store = SettingsStore()
    @StateObject private var clipSyncVM = ClipSyncSettingsViewModel()
    @StateObject private var dictSyncVM = DictSyncViewModel()
    @ObservedObject private var transferManager = FileTransferManager.shared

    @State private var navPath: [AppRoute] = []
    @State private var selectedPadRoute: AppRoute? = .category(CategoryRoute(.common))
    @State private var searchText = ""
    @State private var isKeyboardEnabled = KeyboardEnableStatus.isEnabled()
    /// 首页 onAppear 在每次从分类页返回时都会触发：网络与回调初始化只做一次
    @State private var didBootstrap = false
    @State private var showSyncWizard = false
    @State private var syncWizardIsOnboarding = false

    private var isPad: Bool { SharedSettings.isPadDevice }

    var body: some View {
        Group {
            if isPad {
                padSplitBody
            } else {
                phoneStackBody
            }
        }
        .tint(AppTheme.brand)
        .environment(\.accentToken, store.appAccent.tones(dark: false).fill)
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
        // 在主 App 里改了设置后马上写进钥匙串：用「启用与权限 → 试一试」直接弹键盘也能用上新设置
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
                home()
                    .navigationDestination(for: AppRoute.self) { appRoute in
                        destinationView(for: appRoute)
                    }
            }
        } else {
            legacyStack(
                home(),
                route: Binding(get: { navPath.last }, set: { navPath = $0.map { [$0] } ?? [] })
            )
        }
    }

    @ViewBuilder
    private var padSplitBody: some View {
        if #available(iOS 16.0, *) {
            PadSplit(sidebar: padSidebar, detail: NavigationStack { padDetail }.id(selectedPadRoute))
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
        var selected: SettingsCategory?
        if case .category(let route)? = selectedPadRoute { selected = route.category }
        return home(inSidebar: true, selected: selected)
    }

    private func home(inSidebar: Bool = false, selected: SettingsCategory? = nil) -> some View {
        HomeView(
            store: store,
            clipSyncVM: clipSyncVM,
            transferManager: transferManager,
            searchText: $searchText,
            isKeyboardEnabled: isKeyboardEnabled,
            inSidebar: inSidebar,
            selected: selected,
            open: { openRoute(.category($0)) },
            openGuide: openGuide
        )
    }

    private func openGuide() {
        syncWizardIsOnboarding = true
        showSyncWizard = true
    }

    private var padDetail: some View {
        destinationView(for: selectedPadRoute ?? .category(CategoryRoute(.common)))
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
                onOpenGuide: openGuide,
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
        if SettingsBridge.shared.sync() {
            applyBridgedPersonalCompletionsToDisk()
        } else {
            seedPersonalCompletionsBridgeIfNeeded()
        }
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
        Task {
            if await UpdateCheck.runIfDue() {
                await MainActor.run { store.reload() }
            }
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
        } else if host == "update" || path.hasPrefix("/update") {
            let route = CategoryRoute(.about, highlightSettingId: "oneClickCheck")
            if isPad {
                selectedPadRoute = .category(route)
            } else {
                navPath = [.category(route)]
            }
        } else if host == "quickphrase" || path.hasPrefix("/quickphrase") {
            let route = CategoryRoute(.dictionary, highlightSettingId: "quickPhrases")
            if isPad {
                selectedPadRoute = .category(route)
            } else {
                navPath = [.category(route)]
            }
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
            if SettingsBridge.shared.sync() {
                applyBridgedPersonalCompletionsToDisk()
                applyBridgedQuickPhrasesToDisk()
            }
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

    private func applyBridgedPersonalCompletionsToDisk() {
        guard !SharedSettings.shared.isAppGroupAvailable,
              let bridged = SharedSettings.shared.personalCompletionsBridgeText else { return }
        let dir = SharedSettings.shared.rimeUserDataDirectory()
        if WordLearner.readManualText(in: dir) != bridged {
            try? WordLearner.shared.writeManualText(bridged, in: dir)
        }
    }

    private func applyBridgedQuickPhrasesToDisk() {
        guard !SharedSettings.shared.isAppGroupAvailable,
              let bridged = SharedSettings.shared.quickPhrasesBridgeJSON,
              let data = bridged.data(using: .utf8) else { return }
        QuickPhraseStore.shared.importJSONData(data)
    }

    private func seedPersonalCompletionsBridgeIfNeeded() {
        guard !SharedSettings.shared.isAppGroupAvailable,
              SharedSettings.shared.personalCompletionsBridgeText == nil else { return }
        let dir = SharedSettings.shared.rimeUserDataDirectory()
        let raw = WordLearner.readManualText(in: dir)
        guard !WordLearner.parseManual(raw).isEmpty else { return }
        SharedSettings.shared.personalCompletionsBridgeText = raw
        SettingsBridge.shared.syncInBackground()
    }
}
