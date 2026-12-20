import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// 系统「分享 → Ifboard」扩展入口（`IfboardShare.appex`）：
/// - 严格流式读取分享的文件/照片/视频（使用 `loadFileRepresentation` + `FileManager.copyItem`，不把大文件整块载入内存）；
/// - 有 App Group 时：可直接交给主 App 发送（推荐大文件），也可在扩展内直接流式发送；
/// - 无 App Group 时（免费签名 / Sideloadly）：支持在扩展内保存一次配对码后直接通过局域网流式发送（512 KiB 分块，低内存峰值），
///   并在扩展 `hello` 中声明 `xfer=0` 避免抢收电脑排队文件。
final class ShareViewController: UIViewController {
    private let viewModel = ShareExtensionViewModel()

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemGroupedBackground

        viewModel.onClose = { [weak self] in
            self?.finishExtension()
        }
        viewModel.onOpenHostURL = { [weak self] url, completion in
            guard let self else {
                completion(false)
                return
            }
            self.openHostApp(url: url, completion: completion)
        }

        let rootView = ShareExtensionRootView(vm: viewModel)
        let host = UIHostingController(rootView: rootView)
        addChild(host)
        host.view.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(host.view)
        NSLayoutConstraint.activate([
            host.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            host.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            host.view.topAnchor.constraint(equalTo: view.topAnchor),
            host.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        host.didMove(toParent: self)

        let items = (extensionContext?.inputItems as? [NSExtensionItem]) ?? []
        viewModel.startLoading(extensionItems: items)
    }

    private func finishExtension() {
        viewModel.cleanupAndCancel()
        extensionContext?.completeRequest(returningItems: nil, completionHandler: nil)
    }

    /// 通过 Responder Chain 尝试打开主 App（严格遵守 `APPLICATION_EXTENSION_API_ONLY: YES`，不引用 `UIApplication.shared`）
    /// 与键盘扩展同一写法：只对响应链上的 UIApplication 调用，完成回调按 block 类型传，
    /// 不再把 Swift 的 `Any?` 当 C 指针传（ABI 不符会崩溃）；iOS 18 起单参数 openURL: 在扩展里是空操作，不再兜底。
    /// `completion` 在主线程回调系统是否真的打开了主 App；找不到可用的 UIApplication 时立即回调 false
    private func openHostApp(url: URL, completion: @escaping (Bool) -> Void) {
        guard let appClass = NSClassFromString("UIApplication") else {
            completion(false)
            return
        }
        let openOptionsSelector = NSSelectorFromString("openURL:options:completionHandler:")
        var responder: UIResponder? = self
        while let current = responder {
            if current.isKind(of: appClass),
               current.responds(to: openOptionsSelector),
               let method = class_getInstanceMethod(type(of: current), openOptionsSelector) {
                typealias Completion = @convention(block) (Bool) -> Void
                typealias OpenWithOptionsIMP = @convention(c) (AnyObject, Selector, NSURL, NSDictionary, Completion?) -> Void
                let fn = unsafeBitCast(method_getImplementation(method), to: OpenWithOptionsIMP.self)
                let done: Completion = { ok in
                    DispatchQueue.main.async { completion(ok) }
                }
                fn(current, openOptionsSelector, url as NSURL, NSDictionary(), done)
                return
            }
            responder = current.next
        }
        completion(false)
    }
}

// MARK: ViewModel

@MainActor
private final class ShareExtensionViewModel: ObservableObject {
    struct SharedFileItem: Identifiable {
        let id = UUID().uuidString
        let url: URL
        let fileName: String
        let mimeType: String
        let sizeBytes: Int64
    }

    enum Phase: Equatable {
        case disabledBySetting
        case loadingAttachments
        case ready
        case sending
        case finished(String)
        case failed(String)
    }

    @Published var phase: Phase = .loadingAttachments
    @Published var files: [SharedFileItem] = []
    @Published var sharedText: String? = nil
    @Published var peers: [FileTransferProtocol.Peer] = []
    @Published var selectedTargetId: String? = nil
    @Published var lanConnected: Bool = false
    @Published var connectedHubName: String? = nil
    @Published var statusLine: String = "正在读取分享内容…"

    // 进度与速度
    @Published var currentFileName: String = ""
    @Published var sentBytes: Int64 = 0
    @Published var totalBytes: Int64 = 0
    @Published var bytesPerSecond: Double = 0
    @Published var progressNote: String = ""

    // 无 App Group 时的独立配对与手动地址
    @Published var appGroupAvailable: Bool = SharedSettings.shared.reverifyAppGroupAvailability()
    @Published var isPaired: Bool = ClipSyncManager.shared.isPaired
    @Published var showStandaloneConfig: Bool = false
    @Published var pairingCodeInput: String = ClipSyncManager.shared.syncInviteText() ?? ""
    @Published var manualPcAddrInput: String = SharedSettings.shared.clipSyncManualPcAddr
    @Published var configMessage: String? = nil

    var onClose: (() -> Void)?
    var onOpenHostURL: ((URL, @escaping (Bool) -> Void) -> Void)?

    private let stagingDir: URL
    private var session: LanFileSession?
    private var cancelToken: TransferCancellationToken?
    private var activeTask: Task<Void, Never>?

    /// 超过 50 MB 时提示优先交给主 App（有 App Group 时）
    static let handoffRecommendedBytes: Int64 = 50 * 1024 * 1024

    var totalFilesSizeBytes: Int64 {
        files.reduce(0) { $0 + $1.sizeBytes }
    }

    var shouldRecommendMainAppHandoff: Bool {
        appGroupAvailable && totalFilesSizeBytes >= Self.handoffRecommendedBytes
    }

    var selectedTarget: FileTransferProtocol.Peer? {
        peers.first(where: { $0.id == selectedTargetId })
            ?? peers.first(where: { $0.hub })
            ?? peers.first
    }

    init() {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("ifb-share-\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        stagingDir = dir
        loadCachedPeers()
    }

    func startLoading(extensionItems: [NSExtensionItem]) {
        appGroupAvailable = SharedSettings.shared.reverifyAppGroupAvailability()
        SettingsBridge.shared.sync()
        guard FeatureAvailability.transferEnabled else {
            phase = .disabledBySetting
            statusLine = FeatureAvailability.syncEnabled ? "文件传输已关闭" : "同步已关闭"
            return
        }

        phase = .loadingAttachments
        isPaired = ClipSyncManager.shared.isPaired
        if !isPaired && !appGroupAvailable {
            showStandaloneConfig = true
        }

        activeTask = Task { [weak self] in
            guard let self else { return }
            let extracted = await Self.extractAttachmentsStreaming(from: extensionItems, into: self.stagingDir)
            self.files = extracted.files
            self.sharedText = extracted.text

            if self.files.isEmpty && (self.sharedText?.isEmpty ?? true) {
                self.phase = .failed("没有检测到可发送的文件、照片、视频或文字")
                return
            }

            self.phase = .ready
            if self.isPaired {
                await self.connectLanForDiscovery()
            } else if self.appGroupAvailable {
                self.statusLine = "尚未配对：请先在 Ifboard 主 App 中输入配对码"
            } else {
                self.statusLine = "App Group 不可用：请在下方输入一次 24 位配对码即可直接流式发送"
            }
        }
    }

    func saveStandaloneConfig() {
        SharedSettings.shared.clipSyncManualPcAddr = manualPcAddrInput
        if !pairingCodeInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            if let res = ClipSyncManager.shared.setPairingInvite(pairingCodeInput) {
                ClipSyncManager.shared.setEnabled(true)
                isPaired = true
                configMessage = res.relaySaved
                    ? "已保存配对码与中转地址（核对码 \(res.fingerprint)），正在发现局域网设备…"
                    : "已保存配对码（核对码 \(res.fingerprint)），正在发现局域网设备…"
                showStandaloneConfig = false
                Task {
                    await connectLanForDiscovery()
                }
                return
            } else {
                configMessage = "格式不对：请填写 24 位配对码，或「配对码@中转地址」"
                return
            }
        }
        if isPaired {
            configMessage = "已更新手动电脑地址，正在重连…"
            Task { await connectLanForDiscovery() }
        }
    }

    func connectLanForDiscovery() async {
        guard let keys = ClipSyncManager.shared.currentKeys() else {
            isPaired = false
            statusLine = "尚未配对"
            return
        }
        isPaired = true
        statusLine = "正在搜索局域网电脑…"
        session?.close(sendBye: true)
        session = nil
        lanConnected = false
        connectedHubName = nil

        let mgr = ClipSyncManager.shared
        let discovery = await mgr.collectLanTargets(keys: keys, refreshWebDavPeers: true, timeout: 2.5)
        if let denied = discovery.permissionDeniedDetail {
            statusLine = "本地网络权限受限：\(denied)"
            return
        }

        let receivedDir = SharedSettings.shared.receivedFilesDirectory()
        let cacheDir = SharedSettings.shared.transferCacheDirectory()

        for target in discovery.targets {
            if Task.isCancelled { return }
            do {
                // Share Extension 只负责发文件，hello 声明 xfer=0，避免抢收电脑排队文件
                let s = try await LanFileSession.connect(
                    target: target,
                    keys: keys,
                    deviceId: mgr.deviceId,
                    deviceName: mgr.deviceName,
                    lastPcClipId: SharedSettings.shared.clipSyncLastPcClipId,
                    allowReceiveFiles: false,
                    receivedDir: receivedDir,
                    cacheDir: cacheDir,
                    connectTimeout: 2.0,
                    stepTimeout: 4.0
                )
                session = s
                lanConnected = true
                connectedHubName = s.peerName
                if let addr = s.resolvedAddress, !addr.isEmpty {
                    SharedSettings.shared.clipSyncLastPcAddr = addr
                }
                if !s.peerId.isEmpty {
                    let hub = FileTransferProtocol.Peer(
                        id: s.peerId,
                        name: s.peerName,
                        plat: "windows",
                        online: true,
                        seen: ClipboardStore.nowMs(),
                        hub: true
                    )
                    if !peers.contains(where: { $0.id == hub.id }) {
                        peers.insert(hub, at: 0)
                    }
                    if selectedTargetId == nil {
                        selectedTargetId = hub.id
                    }
                }
                s.onPeersUpdated = { [weak self] _, rawJSON in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        SharedSettings.shared.clipSyncPeersJSON = rawJSON
                        self.loadCachedPeers()
                    }
                }
                s.onDisconnected = { [weak self] _ in
                    Task { @MainActor [weak self] in
                        guard let self, self.session === s else { return }
                        self.session = nil
                        self.lanConnected = false
                        self.connectedHubName = nil
                        self.loadCachedPeers()
                    }
                }
                s.startLoops()
                statusLine = "已连上 \(s.peerName)（局域网 · 流式直发）"
                return
            } catch LanFileSessionError.pcTooOld {
                statusLine = "电脑端 Ifboard 版本过旧（需 ≥ 1.3.7）"
                return
            } catch {
                continue
            }
        }

        if OneDriveClient.shared.isLoggedIn {
            statusLine = "不在电脑的局域网：可经 OneDrive 加密发送"
        } else {
            statusLine = "未发现局域网电脑：请确认同一网络，或在上方展开填写电脑 IP:端口"
        }
    }

    /// 有 App Group 时：将文件流式复制到共享目录并打开主 App `ifboard://transfer?batch=...`
    func handoffToMainApp() {
        guard FeatureAvailability.transferEnabled else {
            phase = .disabledBySetting
            return
        }
        guard appGroupAvailable else {
            statusLine = "App Group 不可用，请点击「直接发送」或在 Ifboard 主 App 内选择文件发送"
            return
        }
        let payload = files.map { ($0.url, $0.fileName, $0.mimeType) }
        guard let batchId = ShareHandoffStore.stageBatch(files: payload, targetDeviceId: selectedTarget?.id) else {
            statusLine = "无法写入共享暂存目录，请尝试直接发送"
            return
        }
        let manualHint = "文件已放入待发队列，请手动切换到 Ifboard 主 App → 传输文件发送"
        guard let url = URL(string: "ifboard://transfer?batch=\(batchId)"), let open = onOpenHostURL else {
            statusLine = manualHint
            return
        }
        // 等系统确认主 App 已被拉起再关闭扩展；打不开时留在扩展里提示手动切换
        open(url) { [weak self] ok in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if ok {
                    self.onClose?()
                } else {
                    self.statusLine = manualHint
                }
            }
        }
    }

    func sendDirectly() {
        guard FeatureAvailability.transferEnabled else {
            phase = .disabledBySetting
            return
        }
        if files.isEmpty, let text = sharedText, !text.isEmpty {
            sendSharedText(text)
            return
        }
        guard !files.isEmpty else { return }
        guard let keys = ClipSyncManager.shared.currentKeys() else {
            phase = .failed("请先输入 24 位配对码")
            return
        }

        let token = TransferCancellationToken()
        cancelToken = token
        phase = .sending
        sentBytes = 0
        totalBytes = files.first?.sizeBytes ?? 0
        bytesPerSecond = 0
        progressNote = "准备发送…"

        activeTask = Task { [weak self] in
            guard let self else { return }
            if self.session?.isAlive != true {
                await self.connectLanForDiscovery()
            }
            if let s = self.session, s.isAlive {
                await self.sendFilesViaLan(session: s, token: token)
                return
            }
            if OneDriveClient.shared.isLoggedIn {
                guard let target = self.selectedTarget else {
                    self.phase = .failed("还不知道目标设备：请先在局域网连上电脑一次")
                    return
                }
                await self.sendFilesViaOneDrive(keys: keys, target: target, token: token)
                return
            }
            if (self.selectedTarget == nil || self.selectedTarget?.hub == true),
               ClipSyncManager.shared.webDavCredentials != nil {
                let res = await ClipSyncManager.shared.sendFilesViaWebDavFallback(
                    files: self.files.map { ($0.url, $0.fileName, $0.mimeType) }
                )
                if res.ok == self.files.count {
                    self.phase = .finished(res.message)
                } else {
                    self.phase = .failed(res.message)
                }
                return
            }
            self.phase = .failed("未连上局域网电脑，且未登录 OneDrive。请确认同一网络，或检查电脑 IP 与配对码。")
        }
    }

    func cancelCurrentTransfer() {
        cancelToken?.cancel()
        session?.close(sendBye: false)
        session = nil
        lanConnected = false
        phase = .failed("已取消发送")
    }

    func cleanupAndCancel() {
        cancelToken?.cancel()
        activeTask?.cancel()
        session?.close(sendBye: true)
        session = nil
        try? FileManager.default.removeItem(at: stagingDir)
    }

    // MARK: 内部发送逻辑

    private func sendSharedText(_ text: String) {
        guard let keys = ClipSyncManager.shared.currentKeys() else {
            phase = .failed("请先输入 24 位配对码")
            return
        }
        phase = .sending
        progressNote = "正在发送文字到剪贴板…"
        activeTask = Task { [weak self] in
            guard let self else { return }
            let mgr = ClipSyncManager.shared
            let id = ClipSyncCrypto.hexLower(ClipSyncCrypto.randomBytes(8))
            let data = Data(text.utf8)
            let out = LanOutgoingClip(id: id, mime: "text/plain", timestampMs: ClipboardStore.nowMs(), data: data)
            let discovery = await mgr.collectLanTargets(keys: keys, refreshWebDavPeers: false, timeout: 2.5)
            for target in discovery.targets {
                if let res = try? await LanClipClient.syncOnce(
                    target: target,
                    keys: keys,
                    deviceId: mgr.deviceId,
                    deviceName: mgr.deviceName,
                    lastPcClipId: SharedSettings.shared.clipSyncLastPcClipId,
                    outgoing: out,
                    connectTimeout: 2.0,
                    stepTimeout: 3.0
                ), res.pushedAcked {
                    self.phase = .finished("文字已发送到 \(res.peerName) 的剪贴板")
                    return
                }
            }
            if OneDriveClient.shared.isLoggedIn, data.count <= 3_900_000 {
                let nowMs = ClipboardStore.nowMs()
                let msg = ClipMessage.of(
                    "clip",
                    fields: [
                        "id": id,
                        "mime": "text/plain",
                        "ts": nowMs,
                        "from": mgr.deviceId,
                        "name": mgr.deviceName,
                    ],
                    body: data
                )
                if let sealed = try? ClipSyncCrypto.seal(key: keys.enc, plain: msg.encode()) {
                    let path = "ev/" + FileTransferProtocol.oneDriveEventName(timestampMs: nowMs, from: mgr.deviceId, id: id)
                    if (try? await OneDriveClient.shared.upload(path: path, data: sealed, timeout: 15.0)) != nil {
                        self.phase = .finished("文字已通过 OneDrive 发送")
                        return
                    }
                }
            }
            self.phase = .failed("未能连上电脑发送文字，请确认同一局域网或登录 OneDrive")
        }
    }

    private func sendFilesViaLan(session: LanFileSession, token: TransferCancellationToken) async {
        let target = selectedTarget
        let isRelay = (target != nil && !target!.id.isEmpty && target!.id != session.peerId)
        let targetName = isRelay ? (target?.name ?? "设备") : session.peerName

        var okCount = 0
        var relayedCount = 0
        var relayOffline = false

        for (idx, item) in files.enumerated() {
            if token.isCancelled {
                phase = .failed("已取消发送")
                return
            }
            currentFileName = item.fileName
            sentBytes = 0
            totalBytes = item.sizeBytes
            bytesPerSecond = 0
            progressNote = "正在发送 (\(idx + 1)/\(files.count))…"

            do {
                let outcome = try await session.sendFile(
                    fileURL: item.url,
                    displayName: item.fileName,
                    mimeType: item.mimeType,
                    targetDeviceId: isRelay ? target?.id : nil,
                    onProgress: { [weak self] sent, total, rate, note in
                        Task { @MainActor [weak self] in
                            guard let self else { return }
                            self.sentBytes = sent
                            self.totalBytes = total > 0 ? total : item.sizeBytes
                            self.bytesPerSecond = rate
                            if let note { self.progressNote = note }
                        }
                    },
                    isCancelled: { token.isCancelled }
                )
                okCount += 1
                if outcome.relayed {
                    relayedCount += 1
                    if !outcome.targetOnline { relayOffline = true }
                }
            } catch LanFileSessionError.cancelled {
                phase = .failed("已取消发送")
                return
            } catch {
                phase = .failed("发送失败（已完成 \(okCount)/\(files.count)）：\(error.localizedDescription)")
                return
            }
        }

        if relayedCount > 0 {
            let msg = relayOffline
                ? "电脑已收下 \(okCount) 个文件，\(targetName) 上线后自动转发"
                : "已发送 \(okCount) 个文件到 \(targetName)（经电脑转发）"
            phase = .finished(msg)
        } else {
            phase = .finished("已发送 \(okCount) 个文件到 \(session.peerName)（电脑「下载\\Ifboard」）")
        }
    }

    private func sendFilesViaOneDrive(
        keys: ClipSyncKeys,
        target: FileTransferProtocol.Peer,
        token: TransferCancellationToken
    ) async {
        // Share Extension 内存受限：加密块使用 1 MiB（兼容 ≤ 4 MiB 解密端），上传分片使用 1.25 MiB（320 KiB × 4）
        let extEncryptChunk = 1024 * 1024
        let extUploadChunk = 327_680 * 4
        let myId = ClipSyncManager.shared.deviceId
        let myName = ClipSyncManager.shared.deviceName
        var okCount = 0

        for (idx, item) in files.enumerated() {
            if token.isCancelled {
                phase = .failed("已取消发送")
                return
            }
            currentFileName = item.fileName
            sentBytes = 0
            totalBytes = item.sizeBytes
            bytesPerSecond = 0
            progressNote = "正在流式加密 (\(idx + 1)/\(files.count))…"

            let fileId = ClipSyncCrypto.hexLower(ClipSyncCrypto.randomBytes(8))
            let encURL = stagingDir.appendingPathComponent("\(fileId).cloudout")
            defer { try? FileManager.default.removeItem(at: encURL) }

            do {
                let (plainSize, shaHex) = try await Task.detached(priority: .userInitiated) {
                    try FileTransferProtocol.encryptFileToCloudBlob(
                        inputURL: item.url,
                        outputURL: encURL,
                        encKey: keys.enc,
                        chunkSize: extEncryptChunk,
                        isCancelled: { token.isCancelled }
                    )
                }.value

                var speed = FileTransferProtocol.SpeedEstimator(windowSec: 2.0)
                speed.record(bytes: 0, at: Date().timeIntervalSinceReferenceDate)
                progressNote = "经 OneDrive 上传 (\(idx + 1)/\(files.count))…"

                try await OneDriveClient.shared.uploadFile(
                    path: "blob/\(fileId).bin",
                    fileURL: encURL,
                    uploadChunkSize: extUploadChunk,
                    onProgress: { [weak self] done, total in
                        let mapped = total > 0 ? (done * plainSize / total) : plainSize
                        let rate = speed.record(bytes: mapped, at: Date().timeIntervalSinceReferenceDate)
                        Task { @MainActor [weak self] in
                            self?.sentBytes = mapped
                            self?.totalBytes = plainSize
                            self?.bytesPerSecond = rate
                        }
                    },
                    isCancelled: { token.isCancelled }
                )

                let nowMs = ClipboardStore.nowMs()
                let event = FileTransferProtocol.CloudFileEvent(
                    id: fileId,
                    name: item.fileName,
                    size: plainSize,
                    sha: shaHex,
                    mime: item.mimeType,
                    from: myId,
                    fromName: myName,
                    to: target.id,
                    blob: "\(fileId).bin",
                    timestampMs: nowMs
                )
                let sealed = try ClipSyncCrypto.seal(key: keys.enc, plain: event.toClipMessage().encode())
                let evPath = "ev/" + FileTransferProtocol.oneDriveEventName(timestampMs: nowMs, from: myId, id: fileId)
                try await OneDriveClient.shared.upload(path: evPath, data: sealed, timeout: 20.0)
                okCount += 1
            } catch {
                phase = .failed("OneDrive 发送失败（已完成 \(okCount)/\(files.count)）：\(error.localizedDescription)")
                return
            }
        }
        phase = .finished("已经 OneDrive 发送 \(okCount) 个文件给 \(target.name)（对方联网后自动下载）")
    }

    private func loadCachedPeers() {
        let myId = ClipSyncManager.shared.deviceId
        var list: [FileTransferProtocol.Peer] = []
        if let raw = SharedSettings.shared.clipSyncPeersJSON,
           let data = raw.data(using: .utf8) {
            for p in FileTransferProtocol.parsePeersJSON(data) where p.id != myId {
                list.append(lanConnected ? p : p.withOnline(false))
            }
        }
        if lanConnected, let s = session, !s.peerId.isEmpty,
           !list.contains(where: { $0.id == s.peerId }) {
            list.insert(FileTransferProtocol.Peer(
                id: s.peerId,
                name: s.peerName,
                plat: "windows",
                online: true,
                seen: ClipboardStore.nowMs(),
                hub: true
            ), at: 0)
        }
        peers = list
        if selectedTargetId == nil || !peers.contains(where: { $0.id == selectedTargetId }) {
            selectedTargetId = peers.first(where: { $0.hub })?.id ?? peers.first?.id
        }
    }

    // MARK: 流式附件提取（绝不整块载入内存）

    private static func extractAttachmentsStreaming(
        from items: [NSExtensionItem],
        into directory: URL
    ) async -> (files: [SharedFileItem], text: String?) {
        var collectedFiles: [SharedFileItem] = []
        var collectedTexts: [String] = []
        var index = 0

        for item in items {
            let providers = item.attachments ?? []
            for provider in providers {
                index += 1
                if let file = await loadSingleFileProvider(provider, index: index, directory: directory) {
                    collectedFiles.append(file)
                } else if let text = await loadTextProvider(provider) {
                    collectedTexts.append(text)
                }
            }
        }

        let joinedText = collectedTexts.isEmpty ? nil : collectedTexts.joined(separator: "\n")
        return (collectedFiles, joinedText)
    }

    private static func loadSingleFileProvider(
        _ provider: NSItemProvider,
        index: Int,
        directory: URL
    ) async -> SharedFileItem? {
        let preferredTypes: [UTType] = [.movie, .image, .pdf, .archive, .audio, .fileURL, .item, .data]
        var chosenType: UTType? = nil
        for t in preferredTypes {
            if provider.hasItemConformingToTypeIdentifier(t.identifier) {
                // 纯文本或纯网页 URL 不当作二进制文件下载
                if t == .item || t == .data {
                    if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) &&
                       !provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
                        return nil
                    }
                    if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) &&
                       !provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
                        return nil
                    }
                }
                chosenType = t
                break
            }
        }
        guard let utType = chosenType else { return nil }

        // 若直接是本地 fileURL，仍优先走 loadFileRepresentation（系统统一处理沙盒授权与转码），失败再回退 loadItem
        return await withCheckedContinuation { cont in
            provider.loadFileRepresentation(forTypeIdentifier: utType.identifier) { tempURL, _ in
                guard let tempURL else {
                    cont.resume(returning: nil)
                    return
                }
                let fm = FileManager.default
                let suggested = provider.suggestedName
                let rawName: String
                if let suggested, !suggested.isEmpty {
                    let ext = tempURL.pathExtension
                    if !ext.isEmpty && !suggested.lowercased().hasSuffix(".\(ext.lowercased())") {
                        rawName = "\(suggested).\(ext)"
                    } else {
                        rawName = suggested
                    }
                } else if !tempURL.lastPathComponent.isEmpty {
                    rawName = tempURL.lastPathComponent
                } else {
                    let ext = utType.preferredFilenameExtension ?? "bin"
                    rawName = "shared_\(index).\(ext)"
                }

                let safeName = FileTransferProtocol.safeFileName(rawName)
                let dst = directory.appendingPathComponent("\(index)_\(UUID().uuidString)_\(safeName)")
                do {
                    try fm.copyItem(at: tempURL, to: dst)
                    let attrs = try fm.attributesOfItem(atPath: dst.path)
                    let size = (attrs[.size] as? NSNumber)?.int64Value ?? 0
                    let mime = FileTransferProtocol.mimeType(forFileName: safeName)
                    cont.resume(returning: SharedFileItem(
                        url: dst,
                        fileName: safeName,
                        mimeType: mime,
                        sizeBytes: size
                    ))
                } catch {
                    cont.resume(returning: nil)
                }
            }
        }
    }

    private static func loadTextProvider(_ provider: NSItemProvider) async -> String? {
        if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
            let urlStr: String? = await withCheckedContinuation { cont in
                provider.loadItem(forTypeIdentifier: UTType.url.identifier, options: nil) { item, _ in
                    if let url = item as? URL {
                        cont.resume(returning: url.absoluteString)
                    } else if let data = item as? Data, let s = String(data: data, encoding: .utf8) {
                        cont.resume(returning: s)
                    } else {
                        cont.resume(returning: nil)
                    }
                }
            }
            if let urlStr, !urlStr.isEmpty { return urlStr }
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
            return await withCheckedContinuation { cont in
                provider.loadItem(forTypeIdentifier: UTType.plainText.identifier, options: nil) { item, _ in
                    if let s = item as? String {
                        cont.resume(returning: s)
                    } else if let data = item as? Data, let s = String(data: data, encoding: .utf8) {
                        cont.resume(returning: s)
                    } else {
                        cont.resume(returning: nil)
                    }
                }
            }
        }
        return nil
    }
}

// MARK: SwiftUI View

private struct ShareExtensionRootView: View {
    @ObservedObject var vm: ShareExtensionViewModel

    var body: some View {
        CompatNavigationStack {
            Form {
                if vm.phase == .disabledBySetting {
                    Section {
                        VStack(alignment: .leading, spacing: 10) {
                            Label("文件传输已关闭", systemImage: "slash.circle")
                                .font(.headline)
                                .foregroundStyle(Color.secondary)
                            Text("你已在 Ifboard 设置中关闭了「文件传输」。关闭后不发送也不接收文件。\n\n如需继续使用，请打开 Ifboard 主 App，在「同步与传输」中重新开启。")
                                .font(.subheadline)
                                .foregroundStyle(Color.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                            Button("关闭") {
                                vm.onClose?()
                            }
                            .buttonStyle(.borderedProminent)
                            .padding(.top, 4)
                        }
                        .padding(.vertical, 6)
                    }
                } else {
                if !vm.appGroupAvailable {
                    Section {
                        DisclosureGroup(isExpanded: $vm.showStandaloneConfig) {
                            TextField("配对码，或「配对码@中转地址」", text: $vm.pairingCodeInput)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .font(.system(.footnote, design: .monospaced))
                            TextField("可选：电脑局域网地址（如 192.168.1.5:47321）", text: $vm.manualPcAddrInput)
                                .keyboardType(.URL)
                                .autocorrectionDisabled()
                                .font(.footnote)
                            Button("保存并搜索电脑") {
                                vm.saveStandaloneConfig()
                            }
                            if let msg = vm.configMessage {
                                Text(msg)
                                    .font(.caption)
                                    .foregroundStyle(Color.secondary)
                            }
                        } label: {
                            HStack(spacing: 6) {
                                Image(systemName: vm.isPaired ? "checkmark.shield" : "exclamationmark.triangle.fill")
                                    .foregroundStyle(vm.isPaired ? .green : .orange)
                                Text(vm.isPaired ? "独立容器已配对（点此修改配对码或电脑 IP）" : "App Group 不可用 · 点此输入配对码")
                                    .font(.caption)
                            }
                        }
                    } footer: {
                        Text("通过 Sideloadly / 免费账号自签时，分享扩展与主 App 各自独立，需在此填写一次配对码即可直接流式发送；发送超大视频或跨网络走 OneDrive 建议直接打开 Ifboard 主 App。")
                    }
                }

                Section("发送内容") {
                    if vm.phase == .loadingAttachments {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text("正在流式准备分享文件…")
                                .font(.subheadline)
                        }
                    } else if !vm.files.isEmpty {
                        ForEach(vm.files) { item in
                            HStack {
                                Image(systemName: "doc")
                                    .foregroundStyle(Color.accentColor)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(item.fileName)
                                        .font(.subheadline)
                                        .lineLimit(1)
                                    Text(FileTransferProtocol.formatByteCount(item.sizeBytes))
                                        .font(.caption2)
                                        .foregroundStyle(Color.secondary)
                                }
                                Spacer()
                            }
                        }
                        HStack {
                            Text("合计")
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                            Spacer()
                            Text("\(vm.files.count) 个文件 · \(FileTransferProtocol.formatByteCount(vm.totalFilesSizeBytes))")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(Color.secondary)
                        }
                    } else if let text = vm.sharedText {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("纯文本（将直接同步到对方剪贴板）")
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                            Text(text)
                                .font(.footnote)
                                .lineLimit(4)
                        }
                    }
                }

                if !vm.files.isEmpty {
                    Section("发给谁") {
                        HStack(spacing: 8) {
                            Circle()
                                .fill(vm.lanConnected ? Color.green : Color.orange)
                                .frame(width: 8, height: 8)
                            Text(vm.statusLine)
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                            Spacer()
                            if vm.isPaired && vm.phase == .ready {
                                Button("重连") {
                                    Task { await vm.connectLanForDiscovery() }
                                }
                                .font(.caption)
                            }
                        }

                        if !vm.peers.isEmpty {
                            ForEach(vm.peers) { peer in
                                let selected = (vm.selectedTarget?.id == peer.id)
                                HStack {
                                    Circle()
                                        .fill(peer.online ? Color.green : Color.secondary.opacity(0.45))
                                        .frame(width: 8, height: 8)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(peer.name)
                                            .font(.subheadline)
                                            .fontWeight(selected ? .semibold : .regular)
                                        Text("\(peer.platformLabel) · \(peer.online ? "在线" : "离线")")
                                            .font(.caption2)
                                            .foregroundStyle(Color.secondary)
                                    }
                                    Spacer()
                                    if selected {
                                        Image(systemName: "checkmark.circle.fill")
                                            .foregroundStyle(Color.accentColor)
                                    }
                                }
                                .contentShape(Rectangle())
                                .onTapGesture {
                                    vm.selectedTargetId = peer.id
                                }
                            }
                        }
                    }
                }

                switch vm.phase {
                case .sending:
                    Section("传输进度") {
                        VStack(alignment: .leading, spacing: 6) {
                            Text(vm.currentFileName.isEmpty ? vm.progressNote : vm.currentFileName)
                                .font(.subheadline)
                                .lineLimit(1)
                            let fraction: Double = vm.totalBytes > 0
                                ? min(1.0, max(0.0, Double(vm.sentBytes) / Double(vm.totalBytes)))
                                : 0
                            ProgressView(value: fraction)
                            HStack {
                                Text("\(FileTransferProtocol.formatByteCount(vm.sentBytes)) / \(FileTransferProtocol.formatByteCount(vm.totalBytes))")
                                    .font(.caption2.monospacedDigit())
                                    .foregroundStyle(Color.secondary)
                                Spacer()
                                let speed = FileTransferProtocol.formatSpeed(vm.bytesPerSecond)
                                Text(speed.isEmpty ? vm.progressNote : speed)
                                    .font(.caption2.monospacedDigit())
                                    .foregroundStyle(Color.secondary)
                            }
                            Button("取消发送", role: .destructive) {
                                vm.cancelCurrentTransfer()
                            }
                            .padding(.top, 4)
                        }
                    }

                case .finished(let message):
                    Section {
                        Label(message, systemImage: "checkmark.circle.fill")
                            .foregroundStyle(.green)
                            .font(.subheadline)
                        Button("完成") {
                            vm.onClose?()
                        }
                    }

                case .failed(let message):
                    Section {
                        Label(message, systemImage: "xmark.octagon.fill")
                            .foregroundStyle(.red)
                            .font(.subheadline)
                        if !vm.files.isEmpty || vm.sharedText != nil {
                            Button("重试发送") {
                                vm.sendDirectly()
                            }
                        }
                    }

                case .ready:
                    Section {
                        if vm.shouldRecommendMainAppHandoff {
                            Button {
                                vm.handoffToMainApp()
                            } label: {
                                Label("在 Ifboard 主 App 中发送（推荐大文件）", systemImage: "arrow.up.forward.app.fill")
                            }
                            .font(.body.weight(.semibold))
                        }

                        Button {
                            vm.sendDirectly()
                        } label: {
                            HStack {
                                Spacer()
                                Label(
                                    vm.files.isEmpty
                                        ? "发送到剪贴板"
                                        : "直接发送到 \(vm.selectedTarget?.name ?? "电脑")",
                                    systemImage: "paperplane.fill"
                                )
                                .font(.body.weight(.semibold))
                                Spacer()
                            }
                        }
                        .disabled(!vm.isPaired)

                        if vm.appGroupAvailable && !vm.files.isEmpty && !vm.shouldRecommendMainAppHandoff {
                            Button {
                                vm.handoffToMainApp()
                            } label: {
                                Label("交给 Ifboard 主 App 发送", systemImage: "arrow.up.forward.app")
                            }
                        }
                    }

                case .loadingAttachments, .disabledBySetting:
                    EmptyView()
                }
                }
            }
            .navigationTitle("Ifboard 传输")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("关闭") {
                        vm.onClose?()
                    }
                }
            }
        }
    }
}
