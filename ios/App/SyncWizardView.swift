import SwiftUI
import UIKit

/// 多设备同步设置 / 更换同步方式向导（严格对齐三端共同规格 A）：
/// - 主同步四选一：Cloudflare / WebDAV / OneDrive / 仅局域网；
/// - 换方式绝不删除另一种方式已经填好的配置（地址、账号、登录状态都保留）；
/// - 只有「测试并保存成功」才写入 `ifb_sync_method`；点进去看看再退出什么都不变；
/// - WebDAV 支持 Koofr、坚果云、自定义（自定义仅允许 https，局域网 http 给明文传输提醒）；
/// - OneDrive 可作为主同步或备用同步；
/// - Cloudflare API 令牌仅存于内存，部署完成、返回上一步或页面关闭即刻清零。
@MainActor
final class SyncWizardViewModel: ObservableObject {
    enum Step: Equatable {
        case role
        case joinDevice
        case chooseMethod
        case configureCloudflare
        case configureWebDav
        case configureOneDrive
        case configureLan
        case done
    }

    enum CloudflareTab: Equatable {
        case oneClickDeploy
        case existingAddress
    }

    @Published var step: Step = .role
    @Published var isFirstDevice: Bool = true
    @Published var cloudflareTab: CloudflareTab = .oneClickDeploy

    // 加入已有设备
    @Published var joinInviteInput: String = ""
    @Published var joinError: String?

    // Cloudflare 一键部署（令牌仅保存在内存，部署后或离开页面立即清空）
    @Published var cfToken: String = ""
    @Published var cfAccounts: [RelayDeployer.Account] = []
    @Published var selectedAccountId: String?
    @Published var deployProgress: String?
    @Published var deployError: String?
    @Published var isDeploying: Bool = false

    // 已有中转地址
    @Published var manualRelayUrl: String = SharedSettings.shared.clipRelayUrl
    @Published var manualRelayError: String?
    @Published var isTestingRelay: Bool = false

    // WebDAV（Koofr / 坚果云 / 自定义）
    @Published var webDavPreset: WebDavProviderPreset = WebDavProviderPreset.detect(from: SharedSettings.shared.webDavUrl)
    @Published var webDavUrl: String = SharedSettings.shared.webDavUrl
    @Published var webDavUser: String = SharedSettings.shared.webDavUser
    @Published var webDavPassword: String = PairingKeychain.shared.loadString(for: .webDavPassword) ?? ""
    @Published var webDavDir: String = SharedSettings.shared.webDavDir
    @Published var webDavStatus: String?
    @Published var webDavError: String?
    @Published var webDavUrlWarning: String?
    @Published var isTestingWebDav: Bool = false

    // OneDrive
    @Published var oneDriveClientId: String = SharedSettings.shared.oneDriveClientId
    @Published var oneDriveLoggedIn: Bool = OneDriveClient.shared.isLoggedIn
    @Published var oneDriveAccount: String = OneDriveClient.shared.account ?? ""
    @Published var oneDriveDeviceCode: OneDriveClient.DeviceCode?
    @Published var oneDriveStatus: String?
    @Published var oneDriveError: String?
    @Published var isLoggingInOneDrive: Bool = false

    // 完成页
    @Published var copiedNotice: String?
    @Published var committedMethod: SyncMethod?

    private var activeTask: Task<Void, Never>?

    var hasBundledRelayScript: Bool {
        RelayDeployer.loadBundledScript() != nil
    }

    var currentInviteText: String? {
        ClipSyncManager.shared.syncInviteText()
    }

    var currentFingerprint: String? {
        ClipSyncManager.shared.fingerprint()
    }

    init(startAtMethodPicker: Bool = false) {
        if startAtMethodPicker {
            step = .chooseMethod
            isFirstDevice = true
        }
        if RelayDeployer.loadBundledScript() == nil {
            cloudflareTab = .existingAddress
        }
        refreshWebDavValidationHint()
    }

    func chooseFirstDevice() {
        isFirstDevice = true
        step = .chooseMethod
    }

    func chooseJoinDevice() {
        isFirstDevice = false
        joinError = nil
        step = .joinDevice
    }

    func pasteJoinInvite() {
        guard let raw = UIPasteboard.general.string?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty else {
            joinError = "剪贴板里还没有内容"
            return
        }
        joinInviteInput = raw
        joinError = SyncInvite.parse(raw) == nil
            ? "剪贴板里的不是配对信息。请在另一台设备上点「复制配对信息」后，2 分钟内再来粘贴（两台设备要登录同一个 Apple ID 并打开「接力」才能互通剪贴板，否则请手动输入）"
            : nil
    }

    func submitJoinInvite() {
        let trimmed = joinInviteInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let res = ClipSyncManager.shared.setPairingInvite(trimmed) else {
            joinError = "格式不对：请粘贴另一台设备的配对信息（配对码@中转地址）或 24 位配对码"
            return
        }
        SharedSettings.shared.featureSyncEnabled = true
        ClipSyncManager.shared.setEnabled(true)
        if res.relaySaved {
            SharedSettings.shared.syncMethod = .cloudflare
            manualRelayUrl = SharedSettings.shared.clipRelayUrl
            committedMethod = .cloudflare
            SettingsBridge.shared.sync()
            step = .done
        } else {
            // 仅填了配对码，让用户选择或确认主同步方式
            SettingsBridge.shared.sync()
            step = .chooseMethod
        }
        joinError = nil
    }

    func selectMethodToConfigure(_ method: SyncMethod) {
        // 规格 A2：点进去看看什么都不改，也不清空任何其他方式的已有配置
        clearTransientMessages()
        switch method {
        case .cloudflare:
            manualRelayUrl = SharedSettings.shared.clipRelayUrl
            step = .configureCloudflare
        case .webdav:
            webDavUrl = SharedSettings.shared.webDavUrl
            webDavPreset = WebDavProviderPreset.detect(from: webDavUrl)
            webDavUser = SharedSettings.shared.webDavUser
            webDavPassword = PairingKeychain.shared.loadString(for: .webDavPassword) ?? ""
            webDavDir = SharedSettings.shared.webDavDir
            refreshWebDavValidationHint()
            step = .configureWebDav
        case .onedrive:
            oneDriveLoggedIn = OneDriveClient.shared.isLoggedIn
            oneDriveAccount = OneDriveClient.shared.account ?? ""
            oneDriveClientId = SharedSettings.shared.oneDriveClientId
            step = .configureOneDrive
        case .lan:
            step = .configureLan
        }
    }

    // MARK: - Cloudflare 配置（测试成功才切换主同步方式）

    func startOneClickDeploy() {
        guard !isDeploying else { return }
        let rawToken = cfToken.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !rawToken.isEmpty else {
            deployError = "请先粘贴刚创建的 Cloudflare 令牌"
            return
        }
        guard let script = RelayDeployer.loadBundledScript() else {
            deployError = RelayDeployer.DeployError.missingScript.localizedDescription
            return
        }

        deployError = nil
        deployProgress = "正在读取 Cloudflare 账号…"
        isDeploying = true

        activeTask?.cancel()
        activeTask = Task { [weak self] in
            guard let self else { return }
            let deployer = RelayDeployer(token: rawToken, script: script)
            do {
                let targetAccount: RelayDeployer.Account
                if let pickedId = self.selectedAccountId,
                   let found = self.cfAccounts.first(where: { $0.id == pickedId }) {
                    targetAccount = found
                } else {
                    let accounts = try await deployer.accounts()
                    if accounts.count > 1 {
                        self.cfAccounts = accounts
                        self.selectedAccountId = accounts.first?.id
                        self.isDeploying = false
                        self.deployProgress = "找到多个账号，请选择一个后再点「一键部署」"
                        return
                    }
                    targetAccount = accounts[0]
                }

                let relayUrl = try await deployer.deploy(account: targetAccount) { status in
                    Task { @MainActor [weak self] in
                        self?.deployProgress = status
                    }
                }

                self.deployProgress = "正在等待地址生效…"
                for _ in 0..<4 {
                    if Task.isCancelled { break }
                    if await deployer.isUp(url: relayUrl) { break }
                    try? await Task.sleep(nanoseconds: 1_500_000_000)
                }

                self.clearSensitiveToken()
                self.cfAccounts = []
                self.selectedAccountId = nil
                self.isDeploying = false
                self.deployProgress = nil
                self.commitCloudflareMethod(url: relayUrl)
            } catch is CancellationError {
                self.isDeploying = false
                self.deployProgress = nil
            } catch {
                self.isDeploying = false
                self.deployProgress = nil
                self.deployError = error.localizedDescription
            }
        }
    }

    func testAndSaveManualRelay() {
        let trimmed = manualRelayUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let wss = RelayClient.normalize(trimmed) else {
            manualRelayError = "地址格式不对，例如 https://ifboard-relay.xxx.workers.dev"
            return
        }
        manualRelayError = nil
        isTestingRelay = true
        let httpsBase = CloudStoreAccess.httpsBase(fromRelayBase: wss)
        activeTask?.cancel()
        activeTask = Task { [weak self] in
            guard let self else { return }
            let ok = await Self.probeRelayHealth(httpsBase: httpsBase)
            guard !Task.isCancelled else { return }
            self.isTestingRelay = false
            if ok {
                self.clearSensitiveToken()
                self.commitCloudflareMethod(url: trimmed)
            } else {
                self.manualRelayError = "无法连上该中转地址的 /health 接口，请检查地址或网络后重试（当前同步方式未被修改）"
            }
        }
    }

    private static func probeRelayHealth(httpsBase: String) async -> Bool {
        var base = httpsBase
        while base.hasSuffix("/") { base.removeLast() }
        guard let url = URL(string: "\(base)/health") else { return false }
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 8
        cfg.timeoutIntervalForResource = 10
        let session = URLSession(configuration: cfg)
        defer { session.invalidateAndCancel() }
        do {
            let (data, resp) = try await session.data(from: url)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            let body = String(data: data, encoding: .utf8) ?? ""
            return (200...299).contains(code) && body.lowercased().contains("ok")
        } catch {
            return false
        }
    }

    private func commitCloudflareMethod(url: String) {
        let s = SharedSettings.shared
        s.featureSyncEnabled = true
        s.clipRelayUrl = url
        s.syncMethod = .cloudflare
        if !ClipSyncManager.shared.isPaired {
            _ = ClipSyncManager.shared.generatePairing()
        }
        ClipSyncManager.shared.setEnabled(true)
        SettingsBridge.shared.sync()
        ClipSyncManager.shared.onSyncMethodChanged()
        committedMethod = .cloudflare
        step = .done
    }

    // MARK: - WebDAV 配置（测试成功才切换主同步方式，不删除 Cloudflare / OneDrive 配置）

    func selectWebDavPreset(_ preset: WebDavProviderPreset) {
        webDavPreset = preset
        if let presetURL = preset.defaultURL {
            webDavUrl = presetURL
        } else if WebDavProviderPreset.detect(from: webDavUrl) != .custom {
            webDavUrl = ""
        }
        refreshWebDavValidationHint()
    }

    func refreshWebDavValidationHint() {
        let validation = WebDavUrlValidator.validate(webDavUrl)
        webDavUrlWarning = validation.warningMessage
    }

    func testAndSaveWebDav() {
        let validation = WebDavUrlValidator.validate(webDavUrl)
        guard let validUrl = validation.normalizedUrl else {
            if case .invalid(let reason) = validation {
                webDavError = reason
            }
            return
        }
        webDavUrlWarning = validation.warningMessage
        let user = webDavUser.trimmingCharacters(in: .whitespacesAndNewlines)
        let pass = webDavPassword
        guard !user.isEmpty, !pass.isEmpty else {
            webDavError = "请填写 WebDAV 账号和应用专用密码"
            return
        }
        let dir = webDavDir.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        let effectiveDir = dir.isEmpty ? "Ifboard" : dir
        let creds = WebDavCredentials(url: validUrl, user: user, password: pass, dir: effectiveDir)

        isTestingWebDav = true
        webDavError = nil
        webDavStatus = "正在测试 WebDAV 连接…"

        activeTask?.cancel()
        activeTask = Task { [weak self] in
            guard let self else { return }
            let client = WebDavClient(creds: creds, timeout: 12.0)
            do {
                _ = try await client.testConnection()
                guard !Task.isCancelled else { return }
                // 仅在测试成功后才保存并切换主同步方式，绝不清空 Cloudflare 或 OneDrive 配置
                let s = SharedSettings.shared
                s.featureSyncEnabled = true
                s.webDavUrl = validUrl
                s.webDavUser = user
                s.webDavDir = effectiveDir
                PairingKeychain.shared.saveString(pass, for: .webDavPassword)
                s.syncMethod = .webdav
                if !ClipSyncManager.shared.isPaired {
                    _ = ClipSyncManager.shared.generatePairing()
                }
                ClipSyncManager.shared.setEnabled(true)
                SettingsBridge.shared.sync()
                ClipSyncManager.shared.onSyncMethodChanged()
                self.isTestingWebDav = false
                self.webDavStatus = "WebDAV 连接成功"
                self.committedMethod = .webdav
                self.step = .done
            } catch is CancellationError {
                self.isTestingWebDav = false
                self.webDavStatus = nil
            } catch {
                self.isTestingWebDav = false
                self.webDavStatus = nil
                self.webDavError = "连接失败：\(error.localizedDescription)（当前同步方式未被修改）"
            }
        }
    }

    // MARK: - OneDrive 配置（登录/验证成功后切换主同步方式）

    func startOneDriveLogin() {
        SharedSettings.shared.oneDriveClientId = oneDriveClientId
        activeTask?.cancel()
        isLoggingInOneDrive = true
        oneDriveError = nil
        oneDriveStatus = "正在申请微软设备验证码…"
        oneDriveDeviceCode = nil

        activeTask = Task { [weak self] in
            guard let self else { return }
            do {
                let dc = try await OneDriveClient.shared.beginLogin()
                self.oneDriveDeviceCode = dc
                self.oneDriveStatus = "请复制验证码并在浏览器打开登录页完成授权"
                let acct = try await OneDriveClient.shared.completeLogin(deviceCode: dc)
                self.oneDriveDeviceCode = nil
                self.oneDriveLoggedIn = true
                self.oneDriveAccount = acct
                self.isLoggingInOneDrive = false
                self.oneDriveStatus = "已登录 OneDrive：\(acct)"
                self.commitOneDriveMethod()
            } catch is CancellationError {
                self.isLoggingInOneDrive = false
                self.oneDriveDeviceCode = nil
                self.oneDriveStatus = nil
            } catch {
                self.isLoggingInOneDrive = false
                self.oneDriveDeviceCode = nil
                self.oneDriveStatus = nil
                self.oneDriveError = "登录失败：\(error.localizedDescription)"
            }
        }
    }

    func verifyAndUseExistingOneDrive() {
        guard OneDriveClient.shared.isLoggedIn else {
            oneDriveError = "尚未登录 OneDrive"
            return
        }
        isLoggingInOneDrive = true
        oneDriveError = nil
        oneDriveStatus = "正在验证 OneDrive 连接…"
        activeTask?.cancel()
        activeTask = Task { [weak self] in
            guard let self else { return }
            do {
                try await OneDriveClient.shared.ensureFolder(path: CloudStore.rootBaseDir, timeout: 12.0)
                guard !Task.isCancelled else { return }
                self.isLoggingInOneDrive = false
                self.oneDriveStatus = "OneDrive 连接正常"
                self.commitOneDriveMethod()
            } catch is CancellationError {
                self.isLoggingInOneDrive = false
                self.oneDriveStatus = nil
            } catch {
                self.isLoggingInOneDrive = false
                self.oneDriveStatus = nil
                self.oneDriveError = "验证失败：\(error.localizedDescription)（当前同步方式未被修改）"
            }
        }
    }

    private func commitOneDriveMethod() {
        let s = SharedSettings.shared
        s.featureSyncEnabled = true
        s.syncMethod = .onedrive
        if !ClipSyncManager.shared.isPaired {
            _ = ClipSyncManager.shared.generatePairing()
        }
        ClipSyncManager.shared.setEnabled(true)
        SettingsBridge.shared.sync()
        ClipSyncManager.shared.onSyncMethodChanged()
        committedMethod = .onedrive
        step = .done
    }

    // MARK: - 仅局域网（保存切换，不删除任何云端配置）

    func confirmLanOnly() {
        let s = SharedSettings.shared
        s.featureSyncEnabled = true
        s.syncMethod = .lan
        if !ClipSyncManager.shared.isPaired {
            _ = ClipSyncManager.shared.generatePairing()
        }
        ClipSyncManager.shared.setEnabled(true)
        SettingsBridge.shared.sync()
        ClipSyncManager.shared.onSyncMethodChanged()
        committedMethod = .lan
        step = .done
    }

    // MARK: - 完成与清理

    func copyInvite() {
        guard let text = currentInviteText else { return }
        ClipSyncManager.copySensitiveToPasteboard(text)
        copiedNotice = text.contains("@")
            ? "已复制完整配对信息（仅本机有效，2 分钟后自动清除）"
            : "已复制配对码（仅本机有效，2 分钟后自动清除）"
    }

    func clearSensitiveToken() {
        cfToken = ""
    }

    func clearTransientMessages() {
        deployError = nil
        deployProgress = nil
        manualRelayError = nil
        webDavError = nil
        webDavStatus = nil
        oneDriveError = nil
        oneDriveStatus = nil
    }

    func cancelAndCleanup() {
        activeTask?.cancel()
        activeTask = nil
        isDeploying = false
        isTestingRelay = false
        isTestingWebDav = false
        isLoggingInOneDrive = false
        oneDriveDeviceCode = nil
        clearSensitiveToken()
    }
}

struct SyncWizardView: View {
    let isOnboarding: Bool
    let isKeyboardEnabled: Bool
    var startAtMethodPicker: Bool = false
    let onFinish: () -> Void

    @Environment(\.dismiss) private var dismiss
    @StateObject private var vm: SyncWizardViewModel

    init(
        isOnboarding: Bool,
        isKeyboardEnabled: Bool,
        startAtMethodPicker: Bool = false,
        onFinish: @escaping () -> Void
    ) {
        self.isOnboarding = isOnboarding
        self.isKeyboardEnabled = isKeyboardEnabled
        self.startAtMethodPicker = startAtMethodPicker
        self.onFinish = onFinish
        _vm = StateObject(wrappedValue: SyncWizardViewModel(startAtMethodPicker: startAtMethodPicker))
    }

    var body: some View {
        CompatNavigationStack {
            Group {
                switch vm.step {
                case .role:
                    roleStepView
                case .joinDevice:
                    joinDeviceStepView
                case .chooseMethod:
                    chooseMethodStepView
                case .configureCloudflare:
                    configureCloudflareView
                case .configureWebDav:
                    configureWebDavView
                case .configureOneDrive:
                    configureOneDriveView
                case .configureLan:
                    configureLanView
                case .done:
                    doneStepView
                }
            }
            .navigationTitle(navigationTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    if vm.step == .role || (startAtMethodPicker && vm.step == .chooseMethod) {
                        Button(isOnboarding ? "以后再说" : "取消") {
                            cancelAndDismiss()
                        }
                    } else if vm.step != .done {
                        Button("上一步") {
                            goBack()
                        }
                        .disabled(vm.isDeploying || vm.isTestingRelay || vm.isTestingWebDav || vm.isLoggingInOneDrive)
                    }
                }
            }
        }
        .tint(AppTheme.brand)
        .onDisappear {
            vm.cancelAndCleanup()
        }
    }

    private var navigationTitle: String {
        switch vm.step {
        case .role: return isOnboarding ? "欢迎使用 Ifboard" : "同步设置向导"
        case .joinDevice: return "加入已有设备"
        case .chooseMethod: return "选择同步方式"
        case .configureCloudflare: return "配置 Cloudflare 中转"
        case .configureWebDav: return "配置 WebDAV"
        case .configureOneDrive: return "配置 OneDrive"
        case .configureLan: return "仅局域网同步"
        case .done: return "同步已就绪"
        }
    }

    private func goBack() {
        vm.cancelAndCleanup()
        switch vm.step {
        case .role:
            break
        case .joinDevice:
            vm.step = .role
        case .chooseMethod:
            vm.step = startAtMethodPicker ? .chooseMethod : .role
        case .configureCloudflare, .configureWebDav, .configureOneDrive, .configureLan:
            vm.step = .chooseMethod
        case .done:
            vm.step = .chooseMethod
        }
    }

    /// 退出但未提交新方式：保留原 `ifb_sync_method` 和所有配置不变（规格 A2）
    private func cancelAndDismiss() {
        vm.cancelAndCleanup()
        if isOnboarding {
            SharedSettings.shared.onboardingSyncCompleted = true
            SettingsBridge.shared.sync()
        }
        onFinish()
        dismiss()
    }

    private func completeAndDismiss() {
        vm.cancelAndCleanup()
        SharedSettings.shared.onboardingSyncCompleted = true
        SettingsBridge.shared.sync()
        onFinish()
        dismiss()
    }

    // MARK: - 步骤 1：角色选择

    private var roleStepView: some View {
        Form {
            if isOnboarding && !isKeyboardEnabled {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        Label("第一步：先在系统设置里启用键盘", systemImage: "keyboard.badge.ellipsis")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(AppTheme.brandInk)
                        Text("前往「设置 → 通用 → 键盘 → 添加新键盘」选择 Ifboard，并开启「允许完全访问」。")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                        Button {
                            if let url = URL(string: UIApplication.openSettingsURLString) {
                                UIApplication.shared.open(url)
                            }
                        } label: {
                            Label("前往系统设置", systemImage: "gear")
                                .font(.subheadline.weight(.medium))
                        }
                        .buttonStyle(.bordered)
                    }
                    .padding(.vertical, 4)
                    .listRowBackground(AppTheme.brandSoft)
                }
            }

            Section {
                VStack(alignment: .leading, spacing: 6) {
                    Text("在手机、平板与电脑之间同步词库、剪贴板和文件")
                        .font(.headline)
                    Text("所有内容都在你自己的设备上端到端加密，中转和云盘都看不到明文。")
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                }
                .padding(.vertical, 4)
                .warmCardRow()
            }

            Section("请选择这台设备的情况") {
                Button {
                    vm.chooseFirstDevice()
                } label: {
                    HStack(spacing: 12) {
                        CategoryIconBadge(systemName: "plus.circle.fill", size: 36)
                        VStack(alignment: .leading, spacing: 3) {
                            Text("这是我的第一台设备")
                                .font(.body.weight(.semibold))
                                .foregroundStyle(Color.primary)
                            Text("选择一种主同步方式，完成后会生成配对信息给其他设备用")
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                        }
                        Spacer()
                        Image(systemName: "chevron.right")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.tertiary)
                    }
                    .padding(.vertical, 4)
                }
                .warmCardRow()

                Button {
                    vm.chooseJoinDevice()
                } label: {
                    HStack(spacing: 12) {
                        CategoryIconBadge(systemName: "qrcode.viewfinder", size: 36)
                        VStack(alignment: .leading, spacing: 3) {
                            Text("加入已有设备")
                                .font(.body.weight(.semibold))
                                .foregroundStyle(Color.primary)
                            Text("在电脑或其他设备上已经配好，粘贴配对信息即可连上")
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                        }
                        Spacer()
                        Image(systemName: "chevron.right")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.tertiary)
                    }
                    .padding(.vertical, 4)
                }
                .warmCardRow()
            }

            Section {
                Button("暂时不用同步，先本地打字") {
                    completeAndDismiss()
                }
                .foregroundStyle(Color.secondary)
                .warmCardRow()
            }
        }
        .warmFormStyle()
    }

    // MARK: - 步骤 1b：加入已有设备

    private var joinDeviceStepView: some View {
        Form {
            Section {
                Text("在已经配置好的电脑或手机上打开「同步与传输」，复制完整配对信息后粘贴到下面。")
                    .font(.caption)
                    .foregroundStyle(Color.secondary)
                    .warmCardRow()

                TextField("粘贴配对信息（配对码@中转地址）", text: $vm.joinInviteInput)
                    .font(.system(.body, design: .monospaced))
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.asciiCapable)
                    .warmCardRow()

                HStack(spacing: 10) {
                    Button("从剪贴板粘贴") {
                        vm.pasteJoinInvite()
                    }
                    .buttonStyle(.bordered)

                    Button("下一步") {
                        vm.submitJoinInvite()
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(vm.joinInviteInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                .warmCardRow()

                if let err = vm.joinError {
                    Text(err)
                        .font(.caption)
                        .foregroundStyle(.red)
                        .warmCardRow()
                }
            } header: {
                Text("填写配对信息")
            } footer: {
                Text("支持「配对码@中转地址」一次填好两样，也支持只填 24 位配对码。")
            }
        }
        .warmFormStyle()
    }

    // MARK: - 步骤 2：四选一主同步方式

    private var chooseMethodStepView: some View {
        let current = SharedSettings.shared.syncMethod
        return Form {
            Section {
                ForEach(SyncMethod.allCases) { method in
                    Button {
                        vm.selectMethodToConfigure(method)
                    } label: {
                        HStack(spacing: 12) {
                            CategoryIconBadge(systemName: icon(for: method), size: 34)
                            VStack(alignment: .leading, spacing: 3) {
                                HStack(spacing: 6) {
                                    Text(method.displayName)
                                        .font(.body.weight(.medium))
                                        .foregroundStyle(Color.primary)
                                    if method == current {
                                        StatusPillBadge(text: "当前", tint: AppTheme.sage, background: AppTheme.sageSoft)
                                    }
                                }
                                Text(method.subtitle)
                                    .font(.caption)
                                    .foregroundStyle(Color.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            Spacer()
                            Image(systemName: "chevron.right")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.tertiary)
                        }
                        .padding(.vertical, 3)
                    }
                    .warmCardRow()
                }
            } header: {
                Text("选择主同步方式（四选一）")
            } footer: {
                Text("切换方式不会删除其他方式已经填好的地址、账号或登录状态。只有测试并保存成功后才会切换；直接退出则保持原状。")
            }
        }
        .warmFormStyle()
    }

    private func icon(for method: SyncMethod) -> String {
        switch method {
        case .cloudflare: return "bolt.horizontal.icloud"
        case .webdav: return "externaldrive.connected.to.line.below"
        case .onedrive: return "cloud"
        case .lan: return "wifi"
        }
    }

    // MARK: - 配置 Cloudflare

    private var configureCloudflareView: some View {
        Form {
            Section {
                Picker("配置方式", selection: $vm.cloudflareTab) {
                    Text("一键部署").tag(SyncWizardViewModel.CloudflareTab.oneClickDeploy)
                    Text("填已有地址").tag(SyncWizardViewModel.CloudflareTab.existingAddress)
                }
                .pickerStyle(.segmented)
                .warmCardRow()
            }

            switch vm.cloudflareTab {
            case .oneClickDeploy:
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("1. 如果还没有 Cloudflare 免费账号，先点下方按钮注册并验证邮箱。")
                        Text("2. 点「打开创建令牌页」，页面已经选好所需权限，直接拉到底部生成并复制令牌。")
                        Text("3. 把令牌粘贴到下面，点「一键部署并启用」即可自动完成。")
                    }
                    .font(.caption)
                    .foregroundStyle(Color.secondary)
                    .padding(.vertical, 2)
                    .warmCardRow()

                    HStack(spacing: 10) {
                        Link(destination: RelayDeployer.signUpURL) {
                            Label("注册 Cloudflare", systemImage: "safari")
                                .font(.footnote.weight(.medium))
                        }
                        .buttonStyle(.bordered)

                        Link(destination: RelayDeployer.tokenURL) {
                            Label("打开创建令牌页", systemImage: "key.fill")
                                .font(.footnote.weight(.medium))
                        }
                        .buttonStyle(.borderedProminent)
                    }
                    .warmCardRow()

                    SecureField("粘贴 Cloudflare API 令牌", text: $vm.cfToken)
                        .font(.system(.footnote, design: .monospaced))
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .disabled(vm.isDeploying)
                        .warmCardRow()

                    if vm.cfAccounts.count > 1 {
                        Picker("选择 Cloudflare 账号", selection: Binding(
                            get: { vm.selectedAccountId ?? vm.cfAccounts.first?.id ?? "" },
                            set: { vm.selectedAccountId = $0 }
                        )) {
                            ForEach(vm.cfAccounts) { acc in
                                Text(acc.name.isEmpty ? acc.id : acc.name).tag(acc.id)
                            }
                        }
                        .warmCardRow()
                    }

                    Button {
                        vm.startOneClickDeploy()
                    } label: {
                        HStack {
                            Text(vm.isDeploying ? (vm.deployProgress ?? "正在部署…") : "一键部署并启用 Cloudflare")
                                .fontWeight(.semibold)
                            if vm.isDeploying {
                                Spacer()
                                ProgressView()
                            }
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(vm.isDeploying || vm.cfToken.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .warmCardRow()

                    if let progress = vm.deployProgress, !vm.isDeploying {
                        Text(progress)
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                            .warmCardRow()
                    }
                    if let err = vm.deployError {
                        Text(err)
                            .font(.caption)
                            .foregroundStyle(.red)
                            .warmCardRow()
                    }
                } header: {
                    Text("Cloudflare 一键部署")
                } footer: {
                    Text("令牌仅在本次部署时暂存在内存，部署完成或离开页面后立即清空，不会保存在设备里。")
                }

            case .existingAddress:
                Section {
                    TextField("中转地址，例如 https://ifboard-relay.xxx.workers.dev", text: $vm.manualRelayUrl)
                        .font(.system(.footnote, design: .monospaced))
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .warmCardRow()

                    Button {
                        vm.testAndSaveManualRelay()
                    } label: {
                        HStack {
                            Text(vm.isTestingRelay ? "正在测试中转连接…" : "测试并保存")
                                .fontWeight(.semibold)
                            if vm.isTestingRelay {
                                Spacer()
                                ProgressView()
                            }
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(vm.isTestingRelay || vm.manualRelayUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .warmCardRow()

                    if let err = vm.manualRelayError {
                        Text(err)
                            .font(.caption)
                            .foregroundStyle(.red)
                            .warmCardRow()
                    }
                } header: {
                    Text("使用已部署的中转地址")
                } footer: {
                    Text("测试通过后才会把主同步方式切换为 Cloudflare；不会删除你之前填好的 WebDAV 或 OneDrive 配置。")
                }
            }
        }
        .warmFormStyle()
    }

    // MARK: - 配置 WebDAV（Koofr / 坚果云 / 自定义）

    private var configureWebDavView: some View {
        Form {
            Section {
                Picker("服务商", selection: Binding(
                    get: { vm.webDavPreset },
                    set: { vm.selectWebDavPreset($0) }
                )) {
                    ForEach(WebDavProviderPreset.allCases) { preset in
                        Text(preset.displayName).tag(preset)
                    }
                }
                .pickerStyle(.segmented)
                .warmCardRow()

                TextField("服务器地址（https://...）", text: $vm.webDavUrl)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .keyboardType(.URL)
                    .onChange(of: vm.webDavUrl) { _ in
                        vm.refreshWebDavValidationHint()
                    }
                    .warmCardRow()

                if let warn = vm.webDavUrlWarning {
                    Label(warn, systemImage: "exclamationmark.triangle.fill")
                        .font(.caption)
                        .foregroundStyle(AppTheme.amber)
                        .warmCardRow()
                }

                TextField("账号（邮箱或用户名）", text: $vm.webDavUser)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .keyboardType(.emailAddress)
                    .warmCardRow()

                SecureField("应用专用密码（存系统钥匙串）", text: $vm.webDavPassword)
                    .warmCardRow()

                TextField("同步文件夹（默认 Ifboard）", text: $vm.webDavDir)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .warmCardRow()

                Button {
                    vm.testAndSaveWebDav()
                } label: {
                    HStack {
                        Text(vm.isTestingWebDav ? "正在测试连接…" : "测试并保存")
                            .fontWeight(.semibold)
                        if vm.isTestingWebDav {
                            Spacer()
                            ProgressView()
                        }
                    }
                }
                .buttonStyle(.borderedProminent)
                .disabled(vm.isTestingWebDav)
                .warmCardRow()

                if let st = vm.webDavStatus {
                    Text(st)
                        .font(.caption)
                        .foregroundStyle(AppTheme.sage)
                        .warmCardRow()
                }
                if let err = vm.webDavError {
                    Text(err)
                        .font(.caption)
                        .foregroundStyle(.red)
                        .warmCardRow()
                }
            } header: {
                Text("WebDAV")
            } footer: {
                Text("支持 Koofr、坚果云、自己搭的 Nextcloud / 群晖等。自定义地址仅允许 HTTPS；局域网 HTTP 允许使用但会以明文传输密码。测试成功后才切换主同步方式，不删除其他方式的已有配置。")
            }
        }
        .warmFormStyle()
    }

    // MARK: - 配置 OneDrive

    private var configureOneDriveView: some View {
        Form {
            Section {
                Text("OneDrive 可以作为主同步使用：剪贴板、文件、词库和设置都会存到你个人 OneDrive 的「应用/Ifboard」文件夹里，目录结构与 WebDAV 完全一致。")
                    .font(.caption)
                    .foregroundStyle(Color.secondary)
                    .warmCardRow()

                if vm.oneDriveLoggedIn {
                    HStack {
                        Text("已登录账号")
                        Spacer()
                        Text(vm.oneDriveAccount.isEmpty ? "OneDrive" : vm.oneDriveAccount)
                            .foregroundStyle(Color.secondary)
                    }
                    .warmCardRow()

                    Button {
                        vm.verifyAndUseExistingOneDrive()
                    } label: {
                        HStack {
                            Text(vm.isLoggingInOneDrive ? "正在验证…" : "测试并设为主同步")
                                .fontWeight(.semibold)
                            if vm.isLoggingInOneDrive {
                                Spacer()
                                ProgressView()
                            }
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(vm.isLoggingInOneDrive)
                    .warmCardRow()
                } else {
                    TextField("Azure 应用 ID（留空用默认）", text: $vm.oneDriveClientId)
                        .font(.system(.footnote, design: .monospaced))
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .warmCardRow()

                    if let dc = vm.oneDriveDeviceCode {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("一次性验证码：\(dc.userCode)")
                                .font(.system(.headline, design: .monospaced))
                            Button("复制验证码并打开浏览器授权") {
                                UIPasteboard.general.string = dc.userCode
                                ClipSyncManager.shared.noteSelfPasteboardWrite()
                                if let url = URL(string: dc.verificationURI) {
                                    UIApplication.shared.open(url)
                                }
                            }
                            .buttonStyle(.borderedProminent)
                        }
                        .padding(.vertical, 4)
                        .warmCardRow()
                    } else {
                        Button {
                            vm.startOneDriveLogin()
                        } label: {
                            HStack {
                                Text(vm.isLoggingInOneDrive ? "等待浏览器授权…" : "登录 OneDrive 并设为主同步")
                                    .fontWeight(.semibold)
                                if vm.isLoggingInOneDrive {
                                    Spacer()
                                    ProgressView()
                                }
                            }
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(vm.isLoggingInOneDrive)
                        .warmCardRow()
                    }
                }

                if let st = vm.oneDriveStatus {
                    Text(st)
                        .font(.caption)
                        .foregroundStyle(AppTheme.sage)
                        .warmCardRow()
                }
                if let err = vm.oneDriveError {
                    Text(err)
                        .font(.caption)
                        .foregroundStyle(.red)
                        .warmCardRow()
                }
            } header: {
                Text("OneDrive 主同步")
            }
        }
        .warmFormStyle()
    }

    // MARK: - 配置 仅局域网

    private var configureLanView: some View {
        Form {
            Section {
                Text("只在同一 Wi-Fi 下和电脑互传剪贴板与文件，不上传词库或设置到任何云端。")
                    .font(.caption)
                    .foregroundStyle(Color.secondary)
                    .warmCardRow()

                Text("切换为仅局域网后，你之前填好的 Cloudflare、WebDAV 和 OneDrive 配置都会保留，以后随时可以切回。")
                    .font(.caption)
                    .foregroundStyle(Color.secondary)
                    .warmCardRow()

                Button("保存并切换为仅局域网") {
                    vm.confirmLanOnly()
                }
                .buttonStyle(.borderedProminent)
                .warmCardRow()
            } header: {
                Text("仅局域网")
            }
        }
        .warmFormStyle()
    }

    // MARK: - 步骤 4：完成页

    private var doneStepView: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 8) {
                    Label("同步方式已生效", systemImage: "checkmark.circle.fill")
                        .font(.headline)
                        .foregroundStyle(AppTheme.sage)
                    if let method = vm.committedMethod {
                        Text("当前主同步：\(method.displayName)")
                            .font(.subheadline.weight(.medium))
                    }
                    Text("把下面的配对信息填到电脑或其他设备的 Ifboard 里，就能自动同步。配对信息就是加密钥匙，请勿发给别人。")
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                }
                .padding(.vertical, 4)
                .warmCardRow()

                if let invite = vm.currentInviteText {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(invite.contains("@") ? "完整配对信息（配对码@中转地址）" : "本机配对码")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                        Text(invite)
                            .font(.system(.callout, design: .monospaced))
                            .textSelection(.enabled)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(.vertical, 4)
                    .warmCardRow()

                    if let fp = vm.currentFingerprint {
                        HStack {
                            Text("核对码")
                            Spacer()
                            Text(fp)
                                .font(.system(.body, design: .monospaced))
                                .foregroundStyle(Color.secondary)
                        }
                        .warmCardRow()
                    }

                    Button {
                        vm.copyInvite()
                    } label: {
                        Label("复制配对信息", systemImage: "doc.on.doc")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .warmCardRow()

                    if let notice = vm.copiedNotice {
                        Text(notice)
                            .font(.caption)
                            .foregroundStyle(AppTheme.sage)
                            .warmCardRow()
                    }
                }
            } header: {
                Text("给其他设备用的配对信息")
            }

            Section {
                Button("完成") {
                    completeAndDismiss()
                }
                .font(.body.weight(.semibold))
                .frame(maxWidth: .infinity)
                .warmCardRow()
            }
        }
        .warmFormStyle()
    }
}
