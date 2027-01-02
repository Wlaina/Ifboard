import SwiftUI
import UIKit

/// 多设备同步设置 / 更换同步方式向导（严格对齐三端共同规格 A）：
/// - 主同步五选一：Cloudflare / 自建中继 / WebDAV / OneDrive / 仅局域网；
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
        case configureSelfHosted
        case configureSelfHostedKey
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

    // 自建中继（密钥只在内存里，验证通过才保存）
    @Published var selfHostedServer: String = ""
    @Published var selfHostedKey: String = ""
    @Published var selfHostedError: String?
    @Published private(set) var verifiedServer: String?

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
        guard let parsed = SyncInvite.parse(trimmed) else {
            joinError = "格式不对：请粘贴另一台设备的配对信息（配对码@中转地址）或 24 位配对码"
            return
        }
        guard let relay = parsed.relay else {
            applyJoinInvite(trimmed)
            return
        }
        // 地址连得上才换，免得把正在用的同步弄丢
        joinError = nil
        isTestingRelay = true
        activeTask?.cancel()
        activeTask = Task { [weak self] in
            let ok = await RelayDeployer.probe(url: relay)
            guard !Task.isCancelled, let self else { return }
            self.isTestingRelay = false
            if ok {
                self.applyJoinInvite(trimmed)
            } else {
                self.joinError = "连不上配对信息里的中转地址，什么都没有改。检查网络后再试一次"
            }
        }
    }

    private func applyJoinInvite(_ invite: String) {
        guard let res = ClipSyncManager.shared.setPairingInvite(invite) else { return }
        SharedSettings.shared.featureSyncEnabled = true
        ClipSyncManager.shared.setEnabled(true)
        if res.relaySaved {
            manualRelayUrl = SharedSettings.shared.clipRelayUrl
            committedMethod = SharedSettings.shared.syncMethod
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
        case .selfhosted:
            verifiedServer = nil
            selfHostedKey = ""
            selfHostedServer = SyncInvite.splitSelfHosted(SharedSettings.shared.selfHostedRelayUrl)?.origin ?? ""
            step = .configureSelfHosted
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
                self.commitRelay(url: relayUrl)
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
        guard !SyncInvite.isSelfHosted(wss) else {
            manualRelayError = "这是自建中继的地址，请返回上一步选「自建中继服务器」"
            return
        }
        manualRelayError = nil
        isTestingRelay = true
        let httpsBase = CloudStoreAccess.httpsBase(fromRelayBase: wss)
        activeTask?.cancel()
        activeTask = Task { [weak self] in
            guard let self else { return }
            let ok = await RelayDeployer.probe(url: httpsBase)
            guard !Task.isCancelled else { return }
            self.isTestingRelay = false
            if ok {
                self.clearSensitiveToken()
                self.commitRelay(url: httpsBase)
            } else {
                self.manualRelayError = "无法连上该中转地址的 /health 接口，请检查地址或网络后重试（当前同步方式未被修改）"
            }
        }
    }

    /// 地址里带不带 `/ifboard/<密钥>` 决定是自建还是 Cloudflare；另一种的地址原样留着
    private func commitRelay(url: String) {
        let s = SharedSettings.shared
        s.featureSyncEnabled = true
        s.selectRelay(url)
        if !ClipSyncManager.shared.isPaired {
            _ = ClipSyncManager.shared.generatePairing()
        }
        ClipSyncManager.shared.setEnabled(true)
        SettingsBridge.shared.sync()
        ClipSyncManager.shared.onSyncMethodChanged()
        committedMethod = s.syncMethod
        step = .done
    }

    // MARK: - 自建中继（先验证服务器，再验证密钥，都通过才保存）

    /// 这台服务器以前存过密钥，留空就接着用
    var savedKeyForVerifiedServer: String {
        guard let saved = SyncInvite.splitSelfHosted(SharedSettings.shared.selfHostedRelayUrl),
              saved.origin == verifiedServer else { return "" }
        return saved.key
    }

    func verifySelfHostedServer() {
        guard let origin = SyncInvite.serverOrigin(selfHostedServer) else {
            selfHostedError = "请只填写服务器域名，可带端口，不要附加路径或密钥。公网服务器必须用 HTTPS"
            return
        }
        runSelfHostedCheck {
            guard await RelayDeployer.probe(url: origin, serverOnly: true) else {
                return "未能验证 Ifboard 中继，请检查域名、网络和服务器版本"
            }
            guard !Task.isCancelled else { return nil }
            self.verifiedServer = origin
            self.step = .configureSelfHostedKey
            return nil
        }
    }

    func verifySelfHostedKey() {
        let typed = selfHostedKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let server = verifiedServer,
              let url = SyncInvite.selfHostedUrl(origin: server, key: typed.isEmpty ? savedKeyForVerifiedServer : typed) else {
            selfHostedError = "请输入 64 位访问密钥，只包含数字和小写字母 a 到 f"
            return
        }
        runSelfHostedCheck {
            guard await RelayDeployer.probe(url: url) else {
                return "密钥验证失败，请检查密钥和网络（当前同步方式未被修改）"
            }
            guard !Task.isCancelled else { return nil }
            self.selfHostedKey = ""
            self.commitRelay(url: url)
            return nil
        }
    }

    private func runSelfHostedCheck(_ check: @escaping @MainActor () async -> String?) {
        selfHostedError = nil
        isTestingRelay = true
        activeTask?.cancel()
        activeTask = Task { [weak self] in
            let error = await check()
            guard !Task.isCancelled, let self else { return }
            self.isTestingRelay = false
            self.selfHostedError = error
        }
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
        selfHostedKey = ""
    }

    func clearTransientMessages() {
        deployError = nil
        deployProgress = nil
        manualRelayError = nil
        selfHostedError = nil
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
    @State private var showQRScanner = false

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
                case .configureSelfHosted:
                    configureSelfHostedView
                case .configureSelfHostedKey:
                    configureSelfHostedKeyView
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
        .sheet(isPresented: $showQRScanner) {
            QRScannerSheetView(
                title: "扫描配对二维码",
                hint: "将其他设备 Ifboard 显示的配对二维码置于框内"
            ) { scanned in
                handleScannedInvite(scanned)
            }
        }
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
        case .configureSelfHosted: return "自建中继服务器"
        case .configureSelfHostedKey: return "填写访问密钥"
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
        case .configureCloudflare, .configureSelfHosted, .configureWebDav, .configureOneDrive, .configureLan:
            vm.step = .chooseMethod
        case .configureSelfHostedKey:
            vm.selfHostedError = nil
            vm.step = .configureSelfHosted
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
                    Text("跨设备同步词库、剪贴板和文件")
                        .font(.headline)
                    Text("端到端加密传输；暂不需要同步可直接点左上角跳过，之后随时在「关于与帮助」里重开引导或检查更新。")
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
                    Button("扫码填入") {
                        showQRScanner = true
                    }
                    .buttonStyle(.bordered)

                    Button("从剪贴板粘贴") {
                        vm.pasteJoinInvite()
                    }
                    .buttonStyle(.bordered)

                    Button(vm.isTestingRelay ? "正在检查…" : "下一步") {
                        vm.submitJoinInvite()
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(vm.isTestingRelay || vm.joinInviteInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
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

    // MARK: - 步骤 2：五选一主同步方式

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
                Text("选择主同步方式（五选一）")
            } footer: {
                Text("切换方式不会删除其他方式已经填好的地址、账号或登录状态。只有测试并保存成功后才会切换；直接退出则保持原状。")
            }
        }
        .warmFormStyle()
    }

    private func icon(for method: SyncMethod) -> String {
        switch method {
        case .cloudflare: return "bolt.horizontal.icloud"
        case .selfhosted: return "server.rack"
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

    // MARK: - 配置自建中继

    private var configureSelfHostedView: some View {
        Form {
            Section {
                TextField("服务器域名，例如 relay.example.com", text: $vm.selfHostedServer)
                    .font(.system(.footnote, design: .monospaced))
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.URL)
                    .disabled(vm.isTestingRelay)
                    .accessibilityIdentifier("selfHostedServer")
                    .warmCardRow()

                selfHostedButton("验证服务器", busy: "正在验证服务器…", id: "selfHostedVerify",
                                 empty: vm.selfHostedServer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
                    vm.verifySelfHostedServer()
                }
            } header: {
                Text("服务器")
            } footer: {
                Text("只填域名，可带端口，默认使用 HTTPS；局域网里的服务器可以填 http://。验证通过后再填访问密钥。部署方法见 GitHub 仓库里的 server/README.md。")
            }
        }
        .warmFormStyle()
    }

    private var configureSelfHostedKeyView: some View {
        let hasSaved = !vm.savedKeyForVerifiedServer.isEmpty
        return Form {
            Section {
                SecureField(hasSaved ? "留空使用此服务器已保存的密钥" : "访问密钥", text: $vm.selfHostedKey)
                    .font(.system(.footnote, design: .monospaced))
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .disabled(vm.isTestingRelay)
                    .accessibilityIdentifier("selfHostedKey")
                    .warmCardRow()

                selfHostedButton("验证密钥并保存", busy: "正在验证密钥…", id: "selfHostedSave",
                                 empty: !hasSaved && vm.selfHostedKey.isEmpty) {
                    vm.verifySelfHostedKey()
                }
            } header: {
                Text("访问密钥")
            } footer: {
                Text("已验证 \(vm.verifiedServer ?? "")。请输入服务器上的 IFBOARD_KEY 值，密钥验证通过后才会保存；不会删除 Cloudflare、WebDAV 或 OneDrive 的配置。")
            }
        }
        .warmFormStyle()
    }

    @ViewBuilder
    private func selfHostedButton(
        _ title: String, busy: String, id: String, empty: Bool, action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack {
                Text(vm.isTestingRelay ? busy : title)
                    .fontWeight(.semibold)
                if vm.isTestingRelay {
                    Spacer()
                    ProgressView()
                }
            }
        }
        .buttonStyle(.borderedProminent)
        .disabled(vm.isTestingRelay || empty)
        .accessibilityIdentifier(id)
        .warmCardRow()

        if let err = vm.selfHostedError {
            Text(err)
                .font(.caption)
                .foregroundStyle(.red)
                .accessibilityIdentifier("selfHostedError")
                .warmCardRow()
        }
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
                    QRCodeCardView(
                        payload: invite,
                        caption: "用另一台设备的 Ifboard 扫描此二维码即可直接填入配对信息"
                    )
                    .warmCardRow()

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

    private func handleScannedInvite(_ scanned: String) {
        if case .syncInvite(let parsed) = SyncQRPayload.parse(scanned) {
            vm.joinInviteInput = SyncInvite.format(code: parsed.code, relay: parsed.relay)
            vm.joinError = nil
        } else {
            vm.joinError = "未识别到有效的配对二维码（需包含配对码或「配对码@中转地址」）"
        }
    }
}
