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
    @Published var statusText: String = ClipSyncManager.shared.statusText
    @Published var shortState: String = ClipSyncManager.shared.shortState()
    @Published var isSyncing: Bool = false

    // 配对码（明文显示与编辑，绝不打码）
    @Published var pairingCodeInput: String = ClipSyncManager.shared.pairingCode() ?? ""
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
    @Published var webDavUrl: String = SharedSettings.shared.webDavUrl
    @Published var webDavUser: String = SharedSettings.shared.webDavUser
    @Published var webDavPassword: String = PairingKeychain.shared.loadString(for: .webDavPassword) ?? ""
    @Published var webDavDir: String = SharedSettings.shared.webDavDir
    @Published var webDavTestStatus: String?
    @Published var isTestingWebDav: Bool = false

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
        statusText = mgr.statusText
        shortState = mgr.shortState()
        fingerprint = mgr.fingerprint()
        if let code = mgr.pairingCode(), pairingCodeInput.isEmpty {
            pairingCodeInput = code
        }
        lastPcAddr = s.clipSyncLastPcAddr ?? "尚未连接"
        manualPcAddr = s.clipSyncManualPcAddr

        webDavUrl = s.webDavUrl
        webDavUser = s.webDavUser
        webDavPassword = PairingKeychain.shared.loadString(for: .webDavPassword) ?? ""
        webDavDir = s.webDavDir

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

    func savePairingCode() {
        guard let fp = ClipSyncManager.shared.setPairingCode(pairingCodeInput) else {
            pairingMessage = "配对码格式不对：需要 24 位 Crockford 字符（不含 I / L / O / U）"
            return
        }
        if let canonical = ClipSyncManager.shared.pairingCode() {
            pairingCodeInput = canonical
        }
        fingerprint = fp
        pairingMessage = "配对成功（钥匙指纹 \(fp)）"
        if !syncEnabled {
            setSyncEnabled(true)
        } else {
            syncNow(readPasteboard: true)
        }
    }

    func generatePairingCode() {
        let code = ClipSyncManager.shared.generatePairing()
        pairingCodeInput = code
        fingerprint = ClipSyncManager.shared.fingerprint()
        pairingMessage = "已生成新配对码（指纹 \(fingerprint ?? "-")），请在电脑或安卓端输入"
        if !syncEnabled {
            setSyncEnabled(true)
        } else {
            refreshStatusFromManager()
        }
    }

    func copyPairingCode() {
        guard let code = ClipSyncManager.shared.pairingCode() else {
            pairingMessage = "尚未设置配对码"
            return
        }
        UIPasteboard.general.string = code
        pairingMessage = "已复制配对码到剪贴板"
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
        SharedSettings.shared.clipRelayUrl = v
        SettingsBridge.shared.sync() // 经钥匙串同步给键盘
        ClipSyncManager.shared.onRelayConfigChanged()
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

    func saveWebDav() {
        let s = SharedSettings.shared
        s.webDavUrl = webDavUrl
        s.webDavUser = webDavUser
        s.webDavDir = webDavDir
        PairingKeychain.shared.saveString(webDavPassword, for: .webDavPassword)
        webDavUrl = s.webDavUrl
        webDavDir = s.webDavDir
        webDavTestStatus = "已保存 WebDAV 配置（密码已存入系统 Keychain）"
    }

    func testWebDav() {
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
    @ObservedObject private var localNetPerm = LocalNetworkPermissionChecker.shared
    private let appGroupAvailable = SharedSettings.shared.isAppGroupAvailable

    var body: some View {
        Form {
            Section {
                Toggle("启用剪贴板同步", isOn: Binding(
                    get: { vm.syncEnabled },
                    set: { vm.setSyncEnabled($0) }
                ))
                Toggle("记录本地剪贴板历史", isOn: Binding(
                    get: { vm.clipboardListening },
                    set: { vm.setClipboardListening($0) }
                ))
                HStack {
                    Text("当前状态")
                    Spacer()
                    Text(vm.shortState)
                        .foregroundStyle(.secondary)
                }
                Text(vm.statusText)
                    .font(.caption)
                    .foregroundStyle(.secondary)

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
                Text("iOS 不做后台常驻：弹出键盘或切回本 App 前台时自动同步一次（网络请求带短超时，失败静默跳过，不卡键盘）。本机设备号：\(ClipSyncManager.shared.deviceId)")
            }

            Section {
                TextField("输入 24 位配对码（如 0CA2-ADJ7-...）", text: $vm.pairingCodeInput)
                    .font(.system(.body, design: .monospaced))
                    .textInputAutocapitalization(.characters)
                    .autocorrectionDisabled()
                    .keyboardType(.asciiCapable)

                if let fp = vm.fingerprint {
                    HStack {
                        Text("钥匙指纹")
                        Spacer()
                        Text(fp)
                            .font(.system(.body, design: .monospaced))
                            .foregroundStyle(.secondary)
                    }
                }

                HStack(spacing: 10) {
                    Button("保存配对码") { vm.savePairingCode() }
                        .buttonStyle(.borderedProminent)
                    Button("生成新码") { vm.generatePairingCode() }
                        .buttonStyle(.bordered)
                    if vm.fingerprint != nil {
                        Button("复制") { vm.copyPairingCode() }
                            .buttonStyle(.bordered)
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
                        .foregroundStyle(.secondary)
                }
            } header: {
                Text("配对码（v3 端到端加密）")
            } footer: {
                if appGroupAvailable {
                    Text("配对码采用 120 位 Crockford Base32 编码，明文输入不打码，保存在共享 Keychain 中，主 App 与键盘自动互通。请与电脑端 / 安卓端核对 8 位钥匙指纹一致。")
                } else {
                    Text("当前签名未启用 App Group，主 App 与键盘各自独立保存 Keychain。请同时在键盘的「剪贴板面板 → 钥匙图标」里粘贴同一配对码。")
                }
            }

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
                        .foregroundStyle(.secondary)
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
                Text("优先直连手动地址、上次连上的电脑 IP 与 WebDAV 里的电脑地址（peer-*.dat），也兼容 Bonjour 发现。若连不上，点「局域网诊断」可逐项排查并一键复制报告。")
            }

            Section {
                TextField("云中转地址，如 https://xxx.workers.dev", text: $vm.relayUrl)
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
                        .foregroundStyle(.secondary)
                }
            } header: {
                Text("云中转（Cloudflare）")
            } footer: {
                Text("填自己部署的 Ifboard 中转（仓库 cloudflare/relay）。不在同一局域网时，弹出键盘就能补收电脑和其他手机的最新内容，键盘开着时实时收发。内容端到端加密，中转看不到。留空则不用。")
            }

            Section {
                HStack(spacing: 8) {
                    Button("Koofr（默认）") {
                        vm.webDavUrl = SharedSettings.defaultWebDavURL
                    }
                    .buttonStyle(.bordered)
                    Button("坚果云") {
                        vm.webDavUrl = SharedSettings.jianguoyunWebDavURL
                    }
                    .buttonStyle(.bordered)
                }
                TextField("WebDAV 服务器地址", text: $vm.webDavUrl)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .keyboardType(.URL)
                TextField("WebDAV 账号（邮箱）", text: $vm.webDavUser)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .keyboardType(.emailAddress)
                SecureField("应用专用密码（存 Keychain）", text: $vm.webDavPassword)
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
                        .foregroundStyle(.secondary)
                }
            } header: {
                Text("云端中转 · WebDAV")
            } footer: {
                Text("手机离开电脑局域网时自动加密写入 <目录>/_clipboard/（使用配对码派生密钥，与 WebDAV 密码彻底隔离）。")
            }

            Section {
                if vm.oneDriveLoggedIn {
                    HStack {
                        Text("已登录账号")
                        Spacer()
                        Text(vm.oneDriveAccount.isEmpty ? "OneDrive" : vm.oneDriveAccount)
                            .foregroundStyle(.secondary)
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
                        .foregroundStyle(.secondary)
                }
            } header: {
                Text("云端中转 · OneDrive（可选）")
            } footer: {
                Text("仅使用「应用/Ifboard」专属目录，与安卓、Windows 共用同一事件通道（登录 OneDrive 后优先走 OneDrive，未登录时走 WebDAV）。")
            }

            Section {
                if vm.recentItems.isEmpty && vm.pinnedItems.isEmpty {
                    Text("暂无本地剪贴板历史")
                        .foregroundStyle(.secondary)
                } else {
                    if !vm.pinnedItems.isEmpty {
                        Text("已固定（\(vm.pinnedItems.count)）")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        ForEach(vm.pinnedItems) { item in
                            historyRow(item)
                        }
                    }
                    if !vm.recentItems.isEmpty {
                        Text("最近（\(vm.recentItems.count)，1 天 / 最多 20 条）")
                            .font(.caption)
                            .foregroundStyle(.secondary)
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
        .warmFormStyle()
        .navigationTitle("剪贴板同步")
        .onAppear {
            vm.reload()
            Task {
                await LocalNetworkPermissionChecker.shared.probe(force: false)
            }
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
                        .foregroundStyle(.secondary)
                }
            }

            Divider()

            VStack(alignment: .leading, spacing: 4) {
                Text("2. 电脑地址列表（WebDAV / OneDrive）")
                    .font(.caption.weight(.semibold))
                if !diag.webDavConfigured {
                    Text("WebDAV：未配置账号/密码")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                } else if let err = diag.webDavPeerError {
                    Text("WebDAV peer-*.dat 读取失败：\(err)")
                        .font(.caption)
                        .foregroundStyle(.red)
                } else if diag.webDavPeers.isEmpty {
                    Text("WebDAV peer-*.dat：未发现可解密的电脑地址")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(diag.webDavPeers) { rec in
                        let ipList = rec.ips.map { "\($0):\(rec.port)" }.joined(separator: ", ")
                        Text("WebDAV（\(rec.deviceName)）：\(ipList)")
                            .font(.system(.caption, design: .monospaced))
                    }
                }
                Text("OneDrive：\(diag.oneDriveNote)")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }

            Divider()

            VStack(alignment: .leading, spacing: 6) {
                Text("3. 逐地址 TCP 连接结果")
                    .font(.caption.weight(.semibold))
                if diag.candidates.isEmpty {
                    Text("无可测试的电脑局域网地址")
                        .font(.caption)
                        .foregroundStyle(.secondary)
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
                                    .foregroundStyle(.secondary)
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
                        .foregroundStyle(.secondary)
                }
                if diag.bonjourReport.serviceSummaries.isEmpty {
                    Text("发现服务：0 个（Windows 1.3.7 暂未广播 Bonjour，0 个属正常）")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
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
                        .foregroundStyle(.secondary)
                }
            }
            Spacer()
            if item.pinned {
                Image(systemName: "pin.fill")
                    .font(.caption)
                    .foregroundStyle(.secondary)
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
