import SwiftUI
import UIKit

/// 主 App 剪贴板同步与配对完整设置页（ObservableObject 驱动）：
/// - 配对码（24 位 Crockford Base32，输入框明文不打码，存 iOS Keychain）
/// - 局域网（Bonjour `_ifboard._tcp` + 缓存地址 + 手动 IP:端口兜底）
/// - WebDAV 云端中转（Koofr / 坚果云 / 自定义 + 测试连接）
/// - OneDrive 云端中转（Azure 设备代码登录流）
/// - 本地剪贴板历史预览与管理
@MainActor
final class ClipSyncSettingsViewModel: ObservableObject {
    @Published var syncEnabled: Bool = ClipSyncManager.shared.isEnabled
    @Published var clipboardListening: Bool = SharedSettings.shared.clipboardListening
    @Published var screenshotToClipboard: Bool = SharedSettings.shared.clipSyncScreenshotToClipboard
    @Published var statusText: String = ClipSyncManager.shared.statusText
    @Published var shortState: String = ClipSyncManager.shared.shortState()
    @Published var isSyncing: Bool = false

    // 配对信息（明文显示与编辑，有中转地址时显示「配对码@中转地址」）
    @Published var pairingCodeInput: String = ClipSyncManager.shared.syncInviteText() ?? ""
    @Published var fingerprint: String? = ClipSyncManager.shared.fingerprint()
    @Published var pairingMessage: String?

    // 局域网
    @Published var lastPcAddr: String = SharedSettings.shared.clipSyncLastPcAddr ?? "尚未连接"
    @Published var manualPcAddr: String = SharedSettings.shared.clipSyncManualPcAddr
    // Cloudflare 中转
    @Published var relayUrl: String = SharedSettings.shared.clipRelayUrl
    @Published var relayMessage: String?
    @Published var isRunningDiagnostics: Bool = false
    @Published var diagnosticSnapshot: LanDiagnosticSnapshot?
    @Published var diagnosticCopiedTip: String?

    // WebDAV
    @Published var webDavPreset: WebDavProviderPreset = WebDavProviderPreset.detect(from: SharedSettings.shared.webDavUrl)
    @Published var webDavUrl: String = SharedSettings.shared.webDavUrl
    @Published var webDavUser: String = SharedSettings.shared.webDavUser
    @Published var webDavPassword: String = PairingKeychain.shared.loadString(for: .webDavPassword) ?? ""
    @Published var webDavDir: String = SharedSettings.shared.webDavDir
    @Published var webDavUrlWarning: String?
    @Published var webDavTestStatus: String?
    @Published var isTestingWebDav: Bool = false

    // 当前主 / 备同步方式
    @Published var syncMethod: SyncMethod = SharedSettings.shared.syncMethod
    @Published var syncBackup: SyncBackupMethod = SharedSettings.shared.syncBackup

    // OneDrive
    @Published var oneDriveLoggedIn: Bool = OneDriveClient.shared.isLoggedIn
    @Published var oneDriveAccount: String = OneDriveClient.shared.account ?? ""
    @Published var oneDriveClientId: String = SharedSettings.shared.oneDriveClientId
    @Published var oneDriveDeviceCode: OneDriveClient.DeviceCode?
    @Published var oneDriveMessage: String?
    @Published var isLoggingInOneDrive: Bool = false
    private var oneDriveLoginTask: Task<Void, Never>?

    // 本地历史预览
    @Published var recentItems: [ClipboardItem] = []
    @Published var pinnedItems: [ClipboardItem] = []

    init() {
        reload()
    }

    func reload() {
        let s = SharedSettings.shared
        let mgr = ClipSyncManager.shared
        syncEnabled = mgr.isEnabled
        clipboardListening = s.clipboardListening
        screenshotToClipboard = s.clipSyncScreenshotToClipboard
        statusText = mgr.statusText
        shortState = mgr.shortState()
        fingerprint = mgr.fingerprint()
        if let invite = mgr.syncInviteText(), pairingCodeInput.isEmpty {
            pairingCodeInput = invite
        }
        lastPcAddr = s.clipSyncLastPcAddr ?? "尚未连接"
        manualPcAddr = s.clipSyncManualPcAddr
        relayUrl = s.clipRelayUrl

        webDavUrl = s.webDavUrl
        webDavPreset = WebDavProviderPreset.detect(from: s.webDavUrl)
        webDavUser = s.webDavUser
        webDavPassword = PairingKeychain.shared.loadString(for: .webDavPassword) ?? ""
        webDavDir = s.webDavDir
        webDavUrlWarning = WebDavUrlValidator.validate(s.webDavUrl).warningMessage

        syncMethod = s.syncMethod
        syncBackup = s.syncBackup

        oneDriveLoggedIn = OneDriveClient.shared.isLoggedIn
        oneDriveAccount = OneDriveClient.shared.account ?? ""
        oneDriveClientId = s.oneDriveClientId

        reloadHistory()
    }

    func reloadHistory() {
        ClipboardStore.shared.reloadIfChanged()
        recentItems = ClipboardStore.shared.recentItems()
        pinnedItems = ClipboardStore.shared.pinnedItems()
    }

    func setSyncEnabled(_ on: Bool) {
        syncEnabled = on
        ClipSyncManager.shared.setEnabled(on)
        refreshStatusFromManager()
        if on && ClipSyncManager.shared.isPaired {
            syncNow(readPasteboard: true)
        }
    }

    func setClipboardListening(_ on: Bool) {
        clipboardListening = on
        SharedSettings.shared.clipboardListening = on
    }

    func setScreenshotToClipboard(_ on: Bool) {
        screenshotToClipboard = on
        SharedSettings.shared.clipSyncScreenshotToClipboard = on
        SettingsBridge.shared.syncInBackground()
    }

    func savePairingCode() {
        guard let res = ClipSyncManager.shared.setPairingInvite(pairingCodeInput) else {
            pairingMessage = "格式不对：请填写 24 位配对码，或「配对码@中转地址」"
            return
        }
        relayUrl = SharedSettings.shared.clipRelayUrl
        syncMethod = SharedSettings.shared.syncMethod
        if let canonical = ClipSyncManager.shared.syncInviteText() {
            pairingCodeInput = canonical
        }
        fingerprint = res.fingerprint
        pairingMessage = res.relaySaved
            ? "已配对并填入中转地址（核对码 \(res.fingerprint)）"
            : "配对成功（核对码 \(res.fingerprint)）"
        if !syncEnabled {
            setSyncEnabled(true)
        } else {
            syncNow(readPasteboard: true)
        }
    }

    func generatePairingCode() {
        _ = ClipSyncManager.shared.generatePairing()
        pairingCodeInput = ClipSyncManager.shared.syncInviteText() ?? ""
        fingerprint = ClipSyncManager.shared.fingerprint()
        let hasRelay = ClipSyncManager.shared.relayBase != nil
        pairingMessage = hasRelay
            ? "已生成新配对信息（核对码 \(fingerprint ?? "-")），在另一台设备粘贴即可一次填好"
            : "已生成新配对码（核对码 \(fingerprint ?? "-")），请在电脑或安卓端输入"
        if !syncEnabled {
            setSyncEnabled(true)
        } else {
            refreshStatusFromManager()
        }
    }

    func copyPairingCode() {
        guard let invite = ClipSyncManager.shared.syncInviteText() else {
            pairingMessage = "尚未设置配对码"
            return
        }
        ClipSyncManager.copySensitiveToPasteboard(invite)
        let hasRelay = invite.contains("@")
        pairingMessage = hasRelay
            ? "已复制完整配对信息（仅本机有效，2 分钟后自动清除）"
            : "已复制配对码（仅本机有效，2 分钟后自动清除）"
    }

    func clearPairing() {
        ClipSyncManager.shared.clearPairing()
        pairingCodeInput = ""
        fingerprint = nil
        pairingMessage = "已清除配对码"
        refreshStatusFromManager()
    }

    func saveManualPcAddr() {
        SharedSettings.shared.clipSyncManualPcAddr = manualPcAddr
    }

    func saveRelayUrl() {
        let v = relayUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        if !v.isEmpty && RelayClient.normalize(v) == nil {
            relayMessage = "地址格式不对"
            return
        }
        if SyncInvite.isSelfHosted(v) {
            relayMessage = "这是自建中继的地址，请点「更换同步方式」选「自建中继服务器」"
            return
        }
        SharedSettings.shared.clipRelayUrl = v
        SettingsBridge.shared.sync() // 经钥匙串同步给键盘
        ClipSyncManager.shared.onRelayConfigChanged()
        if let invite = ClipSyncManager.shared.syncInviteText() {
            pairingCodeInput = invite
        }
        relayMessage = v.isEmpty ? "已清除，不再使用云中转" : "已保存；本 App 在前台时保持连接，键盘弹出时补收一次"
    }

    func runLanDiagnostics() {
        guard !isRunningDiagnostics else { return }
        saveManualPcAddr()
        isRunningDiagnostics = true
        diagnosticCopiedTip = nil
        Task {
            let snap = await LanDiagnosticsRunner.run()
            self.diagnosticSnapshot = snap
            self.isRunningDiagnostics = false
            self.lastPcAddr = SharedSettings.shared.clipSyncLastPcAddr ?? "尚未连接"
        }
    }

    func copyDiagnosticsReport() {
        guard let snap = diagnosticSnapshot else { return }
        UIPasteboard.general.string = snap.formattedPlainText()
        diagnosticCopiedTip = "已复制诊断报告到剪贴板（不含账号、密码或配对码）"
    }

    func openSystemSettings() {
        if let url = URL(string: UIApplication.openSettingsURLString) {
            UIApplication.shared.open(url)
        }
    }

    func selectWebDavPreset(_ preset: WebDavProviderPreset) {
        webDavPreset = preset
        if let u = preset.defaultURL {
            webDavUrl = u
        } else if WebDavProviderPreset.detect(from: webDavUrl) != .custom {
            webDavUrl = ""
        }
        webDavUrlWarning = WebDavUrlValidator.validate(webDavUrl).warningMessage
    }

    func saveWebDav() {
        let validation = WebDavUrlValidator.validate(webDavUrl)
        guard let normalized = validation.normalizedUrl else {
            if case .invalid(let reason) = validation {
                webDavTestStatus = reason
            }
            return
        }
        webDavUrlWarning = validation.warningMessage
        let s = SharedSettings.shared
        s.webDavUrl = normalized
        s.webDavUser = webDavUser
        s.webDavDir = webDavDir
        PairingKeychain.shared.saveString(webDavPassword, for: .webDavPassword)
        webDavUrl = s.webDavUrl
        webDavDir = s.webDavDir
        SettingsBridge.shared.sync()
        webDavTestStatus = "已保存 WebDAV 配置（密码已存入系统钥匙串）"
    }

    func testWebDav() {
        let validation = WebDavUrlValidator.validate(webDavUrl)
        guard validation.isAllowed else {
            if case .invalid(let reason) = validation {
                webDavTestStatus = reason
            }
            return
        }
        saveWebDav()
        guard let creds = ClipSyncManager.shared.webDavCredentials else {
            webDavTestStatus = "请先填写 WebDAV 账号与应用专用密码"
            return
        }
        isTestingWebDav = true
        webDavTestStatus = "正在测试连接…"
        Task {
            defer { self.isTestingWebDav = false }
            let dav = WebDavClient(creds: creds, timeout: 10.0)
            do {
                let msg = try await dav.testConnection()
                self.webDavTestStatus = msg
            } catch {
                self.webDavTestStatus = "连接失败：\(error.localizedDescription)"
            }
        }
    }

    func setBackupMethod(_ backup: SyncBackupMethod) {
        SharedSettings.shared.syncBackup = backup
        syncBackup = SharedSettings.shared.syncBackup
        SettingsBridge.shared.sync()
    }

    func startOneDriveLogin() {
        SharedSettings.shared.oneDriveClientId = oneDriveClientId
        oneDriveLoginTask?.cancel()
        isLoggingInOneDrive = true
        oneDriveMessage = "正在申请微软设备验证码…"
        oneDriveDeviceCode = nil

        oneDriveLoginTask = Task {
            do {
                let dc = try await OneDriveClient.shared.beginLogin()
                self.oneDriveDeviceCode = dc
                self.oneDriveMessage = "请复制验证码并在浏览器打开登录页完成授权"
                let acct = try await OneDriveClient.shared.completeLogin(deviceCode: dc)
                self.oneDriveDeviceCode = nil
                self.oneDriveLoggedIn = true
                self.oneDriveAccount = acct
                self.oneDriveMessage = "已登录 OneDrive：\(acct)"
                self.isLoggingInOneDrive = false
                if self.syncEnabled && ClipSyncManager.shared.isPaired {
                    self.syncNow(readPasteboard: true)
                }
            } catch is CancellationError {
                self.isLoggingInOneDrive = false
                self.oneDriveDeviceCode = nil
                self.oneDriveMessage = "已取消登录"
            } catch {
                self.isLoggingInOneDrive = false
                self.oneDriveDeviceCode = nil
                self.oneDriveMessage = "登录失败：\(error.localizedDescription)"
            }
        }
    }

    func cancelOneDriveLogin() {
        oneDriveLoginTask?.cancel()
        oneDriveLoginTask = nil
        isLoggingInOneDrive = false
        oneDriveDeviceCode = nil
    }

    func logoutOneDrive() {
        cancelOneDriveLogin()
        OneDriveClient.shared.logout()
        oneDriveLoggedIn = false
        oneDriveAccount = ""
        oneDriveMessage = "已退出 OneDrive"
        refreshStatusFromManager()
    }

    func syncNow(readPasteboard: Bool) {
        guard !isSyncing else { return }
        isSyncing = true
        statusText = "正在同步…"
        Task {
            let result = await ClipSyncManager.shared.syncNow(readPasteboard: readPasteboard, timeout: 5.0)
            self.isSyncing = false
            self.statusText = result
            self.shortState = ClipSyncManager.shared.shortState()
            self.lastPcAddr = SharedSettings.shared.clipSyncLastPcAddr ?? "尚未连接"
            self.reloadHistory()
        }
    }

    func togglePin(_ item: ClipboardItem) {
        ClipboardStore.shared.setPinned(id: item.id, pinned: !item.pinned)
        reloadHistory()
    }

    func deleteItem(_ item: ClipboardItem) {
        ClipboardStore.shared.delete(id: item.id)
        reloadHistory()
    }

    func clearUnpinned() {
        _ = ClipboardStore.shared.clearUnpinned()
        reloadHistory()
    }

    private func refreshStatusFromManager() {
        statusText = ClipSyncManager.shared.statusText
        shortState = ClipSyncManager.shared.shortState()
    }
}

struct ClipSyncSettingsView: View {
    @ObservedObject var vm: ClipSyncSettingsViewModel
    var onOpenSyncWizard: (() -> Void)? = nil
    @ObservedObject private var localNetPerm = LocalNetworkPermissionChecker.shared
    private let appGroupAvailable = SharedSettings.shared.isAppGroupAvailable
    @State private var backupExpanded: Bool = false
    @State private var showQRScanner: Bool = false
    @State private var showPairingQR: Bool = false

    var body: some View {
        Form {
            Section {
                HStack {
                    Text("当前主同步")
                    Spacer()
                    Text(vm.syncMethod.displayName)
                        .foregroundStyle(Color.secondary)
                }
                if let openWizard = onOpenSyncWizard {
                    Button {
                        openWizard()
                    } label: {
                        HStack {
                            Label("更换同步方式", systemImage: "arrow.left.arrow.right")
                            Spacer()
                            Image(systemName: "chevron.right")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.tertiary)
                        }
                    }
                }
            } header: {
                Text("同步方式")
            } footer: {
                Text("换方式不会删除其他方式已经填好的配置；这里只显示当前主同步的相关设置。")
            }

            if vm.clipboardListening {
                Section {
                    Toggle("启用剪贴板同步", isOn: Binding(
                        get: { vm.syncEnabled },
                        set: { vm.setSyncEnabled($0) }
                    ))
                    Toggle("其他设备的截图直接放进剪贴板", isOn: Binding(
                        get: { vm.screenshotToClipboard },
                        set: { vm.setScreenshotToClipboard($0) }
                    ))
                    HStack {
                        Text("当前状态")
                        Spacer()
                        Text(vm.shortState)
                            .foregroundStyle(Color.secondary)
                    }
                    Text(vm.statusText)
                        .font(.caption)
                        .foregroundStyle(Color.secondary)

                    Button {
                        vm.syncNow(readPasteboard: true)
                    } label: {
                        HStack {
                            Text(vm.isSyncing ? "正在同步…" : "立即同步")
                            if vm.isSyncing {
                                Spacer()
                                ProgressView()
                            }
                        }
                    }
                    .disabled(vm.isSyncing || !vm.syncEnabled)
                } header: {
                    Text("同步状态")
                } footer: {
                    Text("iOS 不做后台常驻：弹出键盘或切回本 App 前台时自动同步一次。本机设备号：\(ClipSyncManager.shared.deviceId)")
                }
            }

            Section {
                TextField("配对码，或「配对码@中转地址」", text: $vm.pairingCodeInput)
                    .font(.system(.body, design: .monospaced))
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.asciiCapable)

                if let fp = vm.fingerprint {
                    HStack {
                        Text("核对码")
                        Spacer()
                        Text(fp)
                            .font(.system(.body, design: .monospaced))
                            .foregroundStyle(Color.secondary)
                    }
                }

                HStack(spacing: 10) {
                    Button("保存") { vm.savePairingCode() }
                        .buttonStyle(.borderedProminent)
                    Button("扫码") { showQRScanner = true }
                        .buttonStyle(.bordered)
                    Button("生成新码") { vm.generatePairingCode() }
                        .buttonStyle(.bordered)
                    if vm.fingerprint != nil {
                        Button("复制") { vm.copyPairingCode() }
                            .buttonStyle(.bordered)
                    }
                }

                if vm.fingerprint != nil, let invite = ClipSyncManager.shared.syncInviteText() {
                    DisclosureGroup("显示配对二维码", isExpanded: $showPairingQR) {
                        QRCodeCardView(
                            payload: invite,
                            caption: "用另一台设备的 Ifboard 扫描即可填入配对信息；二维码等同加密钥匙，请勿分享给他人"
                        )
                    }
                }

                if vm.fingerprint != nil {
                    Button("清除配对码", role: .destructive) {
                        vm.clearPairing()
                    }
                }

                if let msg = vm.pairingMessage {
                    Text(msg)
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                }
            } header: {
                Text("配对信息（端到端加密）")
            } footer: {
                if appGroupAvailable {
                    Text("直接粘贴另一台设备的「配对码@中转地址」即可一次填好两样，也支持只填 24 位配对码。复制的配对信息仅本机有效并在 2 分钟后自动清除。")
                } else {
                    Text("直接粘贴「配对码@中转地址」可一次填好两样。当前安装方式主 App 与键盘各自保存配对信息，请同时在键盘的「剪贴板面板 → 钥匙图标」里点一次粘贴。")
                }
            }

            // 规格 A8：只显示当前主同步方式的配置区
            switch vm.syncMethod {
            case .cloudflare:
                cloudflareConfigSection
            case .selfhosted:
                selfHostedConfigSection
            case .webdav:
                webDavConfigSection(title: "主同步 · WebDAV")
            case .onedrive:
                oneDriveConfigSection(title: "主同步 · OneDrive")
            case .lan:
                lanSection
            }

            // 非仅局域网模式下，局域网直连仍作为同一 Wi-Fi 下的低延迟通道折叠/提供
            if vm.syncMethod != .lan {
                lanSection
            }

            // 规格 A7 & A8：备用同步折叠成一行，点开才展开
            Section {
                DisclosureGroup(isExpanded: $backupExpanded) {
                    Picker("备用同步", selection: Binding(
                        get: { vm.syncBackup },
                        set: { vm.setBackupMethod($0) }
                    )) {
                        ForEach(SyncBackupMethod.availableOptions(for: vm.syncMethod)) { option in
                            Text(option.displayName).tag(option)
                        }
                    }

                    switch vm.syncBackup {
                    case .none:
                        Text("未设置备用同步。主同步连不上时不会自动切换其他云通道。")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                    case .webdav:
                        webDavFieldsInline
                    case .onedrive:
                        oneDriveFieldsInline
                    }
                } label: {
                    HStack {
                        Text("备用同步")
                        Spacer()
                        Text(vm.syncBackup.displayName)
                            .font(.subheadline)
                            .foregroundStyle(Color.secondary)
                    }
                }
            } header: {
                Text("备用同步（可选）")
            } footer: {
                Text("主同步之外可再选 WebDAV 或 OneDrive 作备用：主通道连不上时自动回落，正常时每 7 天顺带备份一次。")
            }

            if vm.clipboardListening {
                Section {
                    if vm.recentItems.isEmpty && vm.pinnedItems.isEmpty {
                        Text("暂无本地剪贴板历史")
                            .foregroundStyle(Color.secondary)
                    } else {
                        if !vm.pinnedItems.isEmpty {
                            Text("已固定（\(vm.pinnedItems.count)）")
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                            ForEach(vm.pinnedItems) { item in
                                historyRow(item)
                            }
                        }
                        if !vm.recentItems.isEmpty {
                            Text("最近（\(vm.recentItems.count)）")
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                            ForEach(vm.recentItems) { item in
                                historyRow(item)
                            }
                            Button("清空所有未固定条目", role: .destructive) {
                                vm.clearUnpinned()
                            }
                        }
                    }
                } header: {
                    Text("剪贴板历史")
                }
            }
        }
        .warmFormStyle()
        .navigationTitle("同步详情与配对")
        .onAppear {
            vm.reload()
            Task {
                await LocalNetworkPermissionChecker.shared.probe(force: false)
            }
        }
        .sheet(isPresented: $showQRScanner) {
            QRScannerSheetView(
                title: "扫描配对二维码",
                hint: "将其他设备 Ifboard 显示的配对二维码置于框内"
            ) { scanned in
                if case .syncInvite(let parsed) = SyncQRPayload.parse(scanned) {
                    vm.pairingCodeInput = SyncInvite.format(code: parsed.code, relay: parsed.relay)
                    vm.pairingMessage = "已识别配对信息，请核对后点保存"
                } else {
                    vm.pairingMessage = "未识别到有效的配对二维码（需为配对码或「配对码@中转地址」）"
                }
            }
        }
    }

    private var lanSection: some View {
        Section {
            HStack {
                Text("本地网络权限")
                Spacer()
                Text(localNetPerm.state.title)
                    .font(.footnote)
                    .foregroundStyle(localNetPerm.state.isDenied ? .red : .secondary)
            }
            if let guidance = localNetPerm.state.guidanceText {
                Text(guidance)
                    .font(.caption)
                    .foregroundStyle(localNetPerm.state.isDenied ? .red : .secondary)
                    .fixedSize(horizontal: false, vertical: true)
                Button("前往系统设置打开本地网络权限") {
                    vm.openSystemSettings()
                }
            }
            HStack {
                Text("上次连上的电脑")
                Spacer()
                Text(vm.lastPcAddr)
                    .font(.system(.footnote, design: .monospaced))
                    .foregroundStyle(Color.secondary)
            }
            TextField("手动指定电脑地址（可选，如 192.168.1.10:47321）", text: $vm.manualPcAddr)
                .font(.system(.footnote, design: .monospaced))
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .keyboardType(.URL)
                .onSubmit { vm.saveManualPcAddr() }
            HStack(spacing: 12) {
                Button("保存电脑地址") {
                    vm.saveManualPcAddr()
                }
                .buttonStyle(.bordered)
                Button {
                    vm.runLanDiagnostics()
                } label: {
                    HStack(spacing: 6) {
                        Text(vm.isRunningDiagnostics ? "诊断中…" : "局域网诊断")
                        if vm.isRunningDiagnostics {
                            ProgressView()
                                .controlSize(.small)
                        }
                    }
                }
                .buttonStyle(.borderedProminent)
                .disabled(vm.isRunningDiagnostics)
            }

            if let diag = vm.diagnosticSnapshot {
                lanDiagnosticsCard(diag)
            }
        } header: {
            Text("局域网直连（TCP 47321 / Bonjour）")
        } footer: {
            Text("同一 Wi-Fi 下优先直连电脑，速度最快且不走流量。连不上时点「局域网诊断」逐项排查。")
        }
    }

    private var cloudflareConfigSection: some View {
        Section {
            TextField("Cloudflare 中转地址，如 https://xxx.workers.dev", text: $vm.relayUrl)
                .font(.system(.footnote, design: .monospaced))
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .keyboardType(.URL)
                .onSubmit { vm.saveRelayUrl() }
            Button("保存中转地址") { vm.saveRelayUrl() }
                .buttonStyle(.bordered)
            if let msg = vm.relayMessage {
                Text(msg)
                    .font(.footnote)
                    .foregroundStyle(Color.secondary)
            }
        } header: {
            Text("主同步 · Cloudflare 中转")
        } footer: {
            Text("不在同一局域网时，弹出键盘就能补收最新内容，键盘开着时实时收发。内容端到端加密，中转看不到明文。")
        }
    }

    private var selfHostedConfigSection: some View {
        Section {
            HStack {
                Text("服务器")
                Spacer()
                Text(SyncInvite.splitSelfHosted(SharedSettings.shared.selfHostedRelayUrl)?.origin ?? "还没有填写")
                    .foregroundStyle(Color.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }
            if let openWizard = onOpenSyncWizard {
                Button("更换服务器或访问密钥") { openWizard() }
            }
        } header: {
            Text("主同步 · 自建中继服务器")
        } footer: {
            Text("不在同一局域网时，弹出键盘就能补收最新内容，键盘开着时实时收发。内容端到端加密，服务器看不到明文。配对信息里带着访问密钥，请勿发给别人。")
        }
    }

    private func webDavConfigSection(title: String) -> some View {
        Section {
            webDavFieldsInline
        } header: {
            Text(title)
        } footer: {
            Text("支持 Koofr、坚果云、自己搭的 Nextcloud / 群晖等。自定义地址仅允许 HTTPS；局域网 HTTP 会以明文传输密码。")
        }
    }

    @ViewBuilder
    private var webDavFieldsInline: some View {
        Picker("服务商", selection: Binding(
            get: { vm.webDavPreset },
            set: { vm.selectWebDavPreset($0) }
        )) {
            ForEach(WebDavProviderPreset.allCases) { preset in
                Text(preset.displayName).tag(preset)
            }
        }
        .pickerStyle(.segmented)

        TextField("WebDAV 服务器地址", text: $vm.webDavUrl)
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
            .keyboardType(.URL)
            .onChange(of: vm.webDavUrl) { newVal in
                vm.webDavUrlWarning = WebDavUrlValidator.validate(newVal).warningMessage
            }

        if let warn = vm.webDavUrlWarning {
            Label(warn, systemImage: "exclamationmark.triangle.fill")
                .font(.caption)
                .foregroundStyle(AppTheme.amber)
        }

        TextField("WebDAV 账号（邮箱或用户名）", text: $vm.webDavUser)
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
            .keyboardType(.emailAddress)
        SecureField("应用专用密码（存系统钥匙串）", text: $vm.webDavPassword)
        TextField("远程目录（默认 Ifboard）", text: $vm.webDavDir)
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)

        HStack(spacing: 12) {
            Button("保存 WebDAV") { vm.saveWebDav() }
                .buttonStyle(.borderedProminent)
            Button(vm.isTestingWebDav ? "测试中…" : "测试连接") { vm.testWebDav() }
                .buttonStyle(.bordered)
                .disabled(vm.isTestingWebDav)
        }

        if let testMsg = vm.webDavTestStatus {
            Text(testMsg)
                .font(.caption)
                .foregroundStyle(Color.secondary)
        }
    }

    private func oneDriveConfigSection(title: String) -> some View {
        Section {
            oneDriveFieldsInline
        } header: {
            Text(title)
        } footer: {
            Text("仅使用「应用/Ifboard」专属文件夹，剪贴板、文件、词库与设置目录结构与 WebDAV 完全一致。")
        }
    }

    @ViewBuilder
    private var oneDriveFieldsInline: some View {
        if vm.oneDriveLoggedIn {
            HStack {
                Text("已登录账号")
                Spacer()
                Text(vm.oneDriveAccount.isEmpty ? "OneDrive" : vm.oneDriveAccount)
                    .foregroundStyle(Color.secondary)
            }
            Button("退出 OneDrive", role: .destructive) {
                vm.logoutOneDrive()
            }
        } else {
            TextField("Azure 应用 ID（留空用默认）", text: $vm.oneDriveClientId)
                .font(.system(.footnote, design: .monospaced))
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)

            if let dc = vm.oneDriveDeviceCode {
                VStack(alignment: .leading, spacing: 8) {
                    Text("一次性验证码：\(dc.userCode)")
                        .font(.system(.headline, design: .monospaced))
                    HStack(spacing: 10) {
                        Button("复制验证码并打开浏览器") {
                            UIPasteboard.general.string = dc.userCode
                            ClipSyncManager.shared.noteSelfPasteboardWrite()
                            if let url = URL(string: dc.verificationURI) {
                                UIApplication.shared.open(url)
                            }
                        }
                        .buttonStyle(.borderedProminent)
                        Button("取消") {
                            vm.cancelOneDriveLogin()
                        }
                        .buttonStyle(.bordered)
                    }
                }
            } else {
                Button(vm.isLoggingInOneDrive ? "等待授权…" : "登录 OneDrive（浏览器设备码）") {
                    vm.startOneDriveLogin()
                }
                .disabled(vm.isLoggingInOneDrive)
            }
        }

        if let msg = vm.oneDriveMessage {
            Text(msg)
                .font(.caption)
                .foregroundStyle(Color.secondary)
        }
    }

    @ViewBuilder
    private func lanDiagnosticsCard(_ diag: LanDiagnosticSnapshot) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("局域网诊断结果")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Button("一键复制") {
                    vm.copyDiagnosticsReport()
                }
                .font(.caption)
                .buttonStyle(.bordered)
            }

            if let tip = vm.diagnosticCopiedTip {
                Text(tip)
                    .font(.caption2)
                    .foregroundStyle(.green)
            }

            VStack(alignment: .leading, spacing: 4) {
                Text("1. iPhone 当前网络")
                    .font(.caption.weight(.semibold))
                if let wifi = diag.wifiInterface {
                    Text("Wi-Fi（\(wifi.interfaceName)）：\(wifi.summary)")
                        .font(.system(.caption, design: .monospaced))
                } else {
                    Text("Wi-Fi（en0）：未检测到 IPv4 地址")
                        .font(.caption)
                        .foregroundStyle(.orange)
                }
                ForEach(diag.interfaces.filter { !$0.isWiFi }, id: \.interfaceName) { iface in
                    Text("其他（\(iface.interfaceName)）：\(iface.summary)")
                        .font(.system(.caption2, design: .monospaced))
                        .foregroundStyle(Color.secondary)
                }
            }

            Divider()

            VStack(alignment: .leading, spacing: 4) {
                Text("2. 电脑地址列表（WebDAV / OneDrive）")
                    .font(.caption.weight(.semibold))
                if !diag.webDavConfigured {
                    Text("WebDAV：未配置账号/密码")
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                } else if let err = diag.webDavPeerError {
                    Text("WebDAV peer-*.dat 读取失败：\(err)")
                        .font(.caption)
                        .foregroundStyle(.red)
                } else if diag.webDavPeers.isEmpty {
                    Text("WebDAV peer-*.dat：未发现可解密的电脑地址")
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                } else {
                    ForEach(diag.webDavPeers) { rec in
                        let ipList = rec.ips.map { "\($0):\(rec.port)" }.joined(separator: ", ")
                        Text("WebDAV（\(rec.deviceName)）：\(ipList)")
                            .font(.system(.caption, design: .monospaced))
                    }
                }
                Text("OneDrive：\(diag.oneDriveNote)")
                    .font(.caption2)
                    .foregroundStyle(Color.secondary)
            }

            Divider()

            VStack(alignment: .leading, spacing: 6) {
                Text("3. 逐地址 TCP 连接结果")
                    .font(.caption.weight(.semibold))
                if diag.candidates.isEmpty {
                    Text("无可测试的电脑局域网地址")
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                } else {
                    ForEach(diag.candidates) { item in
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(item.address)（\(item.source) · \(item.subnetRelation)）")
                                .font(.system(.caption, design: .monospaced))
                            Text(item.probe.shortStatus)
                                .font(.caption2)
                                .foregroundStyle(probeColor(item.probe.outcome))
                            if !item.probe.waitingReasons.isEmpty {
                                Text(".waiting 原因：\(item.probe.waitingReasons.joined(separator: " ; "))")
                                    .font(.caption2)
                                    .foregroundStyle(Color.secondary)
                            }
                        }
                    }
                }
            }

            Divider()

            VStack(alignment: .leading, spacing: 4) {
                Text("4. Bonjour 浏览（_ifboard._tcp）")
                    .font(.caption.weight(.semibold))
                Text("状态：\(diag.bonjourReport.browserStateDescription)（\(diag.bonjourReport.elapsedMs) ms）")
                    .font(.caption2)
                    .foregroundStyle(diag.bonjourReport.permissionDenied ? .red : .secondary)
                if let wait = diag.bonjourReport.waitingReason {
                    Text(".waiting 原因：\(wait)")
                        .font(.caption2)
                        .foregroundStyle(Color.secondary)
                }
                if diag.bonjourReport.serviceSummaries.isEmpty {
                    Text("发现服务：0 个（Windows 1.3.7 暂未广播 Bonjour，0 个属正常）")
                        .font(.caption2)
                        .foregroundStyle(Color.secondary)
                } else {
                    Text("发现服务：\(diag.bonjourReport.serviceSummaries.joined(separator: ", "))")
                        .font(.system(.caption2, design: .monospaced))
                }
            }
        }
        .padding(.vertical, 4)
    }

    private func probeColor(_ outcome: LanTcpProbeReport.Outcome) -> Color {
        switch outcome {
        case .connected: return .green
        case .permissionDenied, .refused, .unreachable: return .red
        case .waitingTimeout, .timeout, .failed: return .orange
        }
    }

    private func historyRow(_ item: ClipboardItem) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(item.text)
                    .lineLimit(2)
                    .font(.subheadline)
                if let src = item.sourceName, !src.isEmpty {
                    Text("来自 \(src)")
                        .font(.caption2)
                        .foregroundStyle(Color.secondary)
                }
            }
            Spacer()
            if item.pinned {
                Image(systemName: "pin.fill")
                    .font(.caption)
                    .foregroundStyle(Color.secondary)
            }
        }
        .swipeActions(edge: .trailing) {
            Button(role: .destructive) {
                vm.deleteItem(item)
            } label: {
                Label("删除", systemImage: "trash")
            }
            Button {
                vm.togglePin(item)
            } label: {
                Label(item.pinned ? "取消固定" : "固定", systemImage: item.pinned ? "pin.slash" : "pin")
            }
            .tint(.orange)
        }
    }
}
