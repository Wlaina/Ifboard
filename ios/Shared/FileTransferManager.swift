import Combine
import Foundation
#if canImport(UIKit)
import UIKit
#endif

/// 待发送的本地文件描述
struct TransferOutgoingFile: Identifiable, Equatable {
    let id: String
    let url: URL
    let fileName: String
    let mimeType: String
    let sizeBytes: Int64
    /// 是否由本 App/扩展临时复制生成（发送完成或移除后自动清理）
    let isTemporaryCopy: Bool
    /// 是否需要 `startAccessingSecurityScopedResource()`
    let needsSecurityScope: Bool

    init(
        id: String = UUID().uuidString,
        url: URL,
        fileName: String,
        mimeType: String? = nil,
        sizeBytes: Int64? = nil,
        isTemporaryCopy: Bool = false,
        needsSecurityScope: Bool = false
    ) {
        self.id = id
        self.url = url
        let clean = FileTransferProtocol.safeFileName(fileName)
        self.fileName = clean
        self.mimeType = (mimeType?.isEmpty == false) ? mimeType! : FileTransferProtocol.mimeType(forFileName: clean)
        if let sizeBytes {
            self.sizeBytes = sizeBytes
        } else {
            let attrs = try? FileManager.default.attributesOfItem(atPath: url.path)
            self.sizeBytes = (attrs?[.size] as? NSNumber)?.int64Value ?? 0
        }
        self.isTemporaryCopy = isTemporaryCopy
        self.needsSecurityScope = needsSecurityScope
    }
}

/// 线程安全取消标记（供流式 I/O 与网络任务跨线程检查）
final class TransferCancellationToken {
    private let lock = NSLock()
    private var cancelled = false
    private var handlers: [() -> Void] = []

    var isCancelled: Bool {
        lock.lock()
        let v = cancelled
        lock.unlock()
        return v
    }

    func onCancel(_ handler: @escaping () -> Void) {
        lock.lock()
        if cancelled {
            lock.unlock()
            handler()
            return
        }
        handlers.append(handler)
        lock.unlock()
    }

    func cancel() {
        lock.lock()
        guard !cancelled else {
            lock.unlock()
            return
        }
        cancelled = true
        let cbs = handlers
        handlers.removeAll()
        lock.unlock()
        for cb in cbs {
            cb()
        }
    }
}

/// 单条收发任务状态（驱动「传输文件」页实时进度条、速度与取消按钮）
struct TransferTaskItem: Identifiable, Equatable {
    enum State: Equatable {
        case running
        case done
        case relayed
        case failed
        case cancelled
    }

    enum Channel: String, Equatable {
        case lan = "局域网"
        case lanRelay = "经电脑转发"
        case cloudRelay = "经云中转"
        case oneDrive = "OneDrive"
        case webDav = "WebDAV"
    }

    let id: String
    let fileName: String
    let peerName: String
    let outgoing: Bool
    var channel: Channel
    var transferredBytes: Int64
    var totalBytes: Int64
    var bytesPerSecond: Double
    var state: State
    var note: String?
    var savedURL: URL?
    let updatedAt: Date

    var progress: Double {
        guard totalBytes > 0 else {
            return (state == .done || state == .relayed) ? 1.0 : 0.0
        }
        return min(1.0, max(0.0, Double(transferredBytes) / Double(totalBytes)))
    }

    var isActive: Bool {
        state == .running
    }
}

/// 保存在主 App `Documents/` 中已收到的文件条目
struct ReceivedFileItem: Identifiable, Equatable {
    let id: String
    let url: URL
    let fileName: String
    let sizeBytes: Int64
    let modifiedAt: Date
}

/// 主 App 文件互传统一协调器：
/// - 主 App 在前台且已开启剪贴板同步并配对时，维持一条声明 `xfer=1` 的局域网加密长连接，自动接收电脑发来/转发的文件；
/// - 主 App 退到后台时，主动发 `bye` 断开长连接（Windows 侧识别为离线并自动排队或走 OneDrive）；
/// - 未连上局域网且登录 OneDrive 时，自动走 OneDrive 加密 `blob/` + `ev/` 收发文件；
/// - 管理目标设备列表、进度/速度/取消、Share Extension 交接批次与 `Documents/` 已收文件列表。
@MainActor
final class FileTransferManager: ObservableObject {
    static let shared = FileTransferManager()

    @Published private(set) var isLanConnected: Bool = false
    @Published private(set) var connectedHubName: String? = nil
    @Published private(set) var connectedHubId: String? = nil
    @Published private(set) var statusMessage: String = "未连接"
    @Published private(set) var pcTooOld: Bool = false
    @Published private(set) var peers: [FileTransferProtocol.Peer] = []
    @Published private(set) var myDisplayName: String = ClipSyncManager.shared.deviceName
    @Published private(set) var tasks: [TransferTaskItem] = []
    @Published private(set) var receivedFiles: [ReceivedFileItem] = []
    @Published var stagedFiles: [TransferOutgoingFile] = []
    @Published var selectedTargetId: String? = nil
    @Published var bannerNotice: String? = nil

    private var activeSession: LanFileSession?
    private var foregroundActive: Bool = false
    /// 传输页可见计数：两个传输页切换时（新页 onAppear 可能早于旧页 onDisappear），用计数而不是布尔，避免误判为不可见
    private var transferPageVisibleCount: Int = 0
    private var transferPageVisible: Bool { transferPageVisibleCount > 0 }
    private var connectTask: Task<Void, Never>?
    private var cloudPollTimerTask: Task<Void, Never>?
    private var cfPollTimerTask: Task<Void, Never>?
    private var isCloudPolling: Bool = false
    private var isCfPolling: Bool = false
    private var cfPendingRepoll: Bool = false
    private var lastCfPollDate: Date = .distantPast
    private var cfBusyXids: Set<String> = []
    private var cloudDiscoveredPeers: [String: FileTransferProtocol.Peer] = [:]
    private var activeCancelTokens: [String: TransferCancellationToken] = [:]
    private var activeStagedBatchIds: [String] = []

    /// 是否已配置 Cloudflare 云中转（已配对且已填写中转地址）
    var hasCloudRelay: Bool {
        ClipSyncManager.shared.cloudAccess() != nil
    }

    private init() {
        reloadCachedPeers()
        refreshReceivedFiles()
        refreshStatusMessage()
    }

    // MARK: 前台生命周期（主 App 前台 `xfer=1`，退后台断开）

    /// 文件传输总开关变化时立即联动：关闭时停掉连接、取消轮询并不再收发；开启时若在前台且已配对则恢复
    func onFeatureTransferSettingChanged(enabled: Bool) {
        guard !ClipSyncManager.isExtension else { return }
        if !enabled {
            stopAllConnectionsForDisabledFeature()
        } else if foregroundActive {
            onAppBecameActive()
        }
    }

    private func stopAllConnectionsForDisabledFeature() {
        connectTask?.cancel()
        connectTask = nil
        cloudPollTimerTask?.cancel()
        cloudPollTimerTask = nil
        cfPollTimerTask?.cancel()
        cfPollTimerTask = nil
        for (_, token) in activeCancelTokens {
            token.cancel()
        }
        activeCancelTokens.removeAll()
        if let session = activeSession {
            activeSession = nil
            session.close(sendBye: true)
        }
        isLanConnected = false
        connectedHubName = nil
        connectedHubId = nil
        reloadCachedPeers()
        statusMessage = "文件传输已关闭"
    }

    func onAppBecameActive() {
        guard !ClipSyncManager.isExtension else { return }
        foregroundActive = true
        reloadCachedPeers()
        refreshReceivedFiles()
        guard FeatureAvailability.transferEnabled else {
            stopAllConnectionsForDisabledFeature()
            return
        }
        importAvailableHandoffBatches(preferredBatchId: nil)

        guard ClipSyncManager.shared.isPaired else {
            refreshStatusMessage()
            return
        }
        ensureForegroundSession(forceReconnect: false)
        startCloudPollingLoopIfNeeded()
        startCfPollingLoopIfNeeded()
        Task {
            await pollCloudXfer(force: true)
        }
    }

    func onAppEnteredBackground() {
        foregroundActive = false
        connectTask?.cancel()
        connectTask = nil
        cloudPollTimerTask?.cancel()
        cloudPollTimerTask = nil
        cfPollTimerTask?.cancel()
        cfPollTimerTask = nil

        if let session = activeSession {
            activeSession = nil
            session.close(sendBye: true)
        }
        isLanConnected = false
        connectedHubName = nil
        connectedHubId = nil
        reloadCachedPeers()
        refreshStatusMessage()
    }

    func onTransferPageAppear() {
        guard !ClipSyncManager.isExtension else { return }
        transferPageVisibleCount += 1
        foregroundActive = true
        reloadCachedPeers()
        refreshReceivedFiles()
        guard FeatureAvailability.transferEnabled else {
            stopAllConnectionsForDisabledFeature()
            return
        }
        importAvailableHandoffBatches(preferredBatchId: nil)

        guard ClipSyncManager.shared.isPaired else {
            refreshStatusMessage()
            return
        }
        ensureForegroundSession(forceReconnect: false)
        startCloudPollingLoopIfNeeded()
        startCfPollingLoopIfNeeded()
        Task {
            await pollCloudXfer(force: true)
            await pollOneDriveFiles(force: true)
        }
    }

    func onTransferPageDisappear() {
        guard !ClipSyncManager.isExtension else { return }
        transferPageVisibleCount = max(0, transferPageVisibleCount - 1)
    }

    func refreshConnectionAndCloud() {
        guard !ClipSyncManager.isExtension else { return }
        reloadCachedPeers()
        refreshReceivedFiles()
        guard FeatureAvailability.transferEnabled else {
            stopAllConnectionsForDisabledFeature()
            return
        }
        guard ClipSyncManager.shared.isPaired else {
            refreshStatusMessage()
            return
        }
        ensureForegroundSession(forceReconnect: true)
        startCfPollingLoopIfNeeded()
        Task {
            await pollCloudXfer(force: true)
            await pollOneDriveFiles(force: true)
        }
    }

    /// 中转收到文本帧 `"xfer <xid>"` 时由主 App 回调：立即查待收文件
    func onCloudXferNotice(_ xid: String) {
        guard !ClipSyncManager.isExtension, foregroundActive, FeatureAvailability.transferEnabled else { return }
        Task {
            await pollCloudXfer(force: true)
        }
    }

    /// 中转长连接建立成功时由主 App 回调：立即查待收文件并刷新状态
    func onRelayConnected() {
        guard !ClipSyncManager.isExtension, foregroundActive, FeatureAvailability.transferEnabled else { return }
        refreshStatusMessage()
        startCfPollingLoopIfNeeded()
        Task {
            await pollCloudXfer(force: true)
        }
    }

    // MARK: Share Extension 跨进程交接（App Group）

    func handleOpenTransferURL(_ url: URL) {
        var batchId: String? = nil
        if let comps = URLComponents(url: url, resolvingAgainstBaseURL: false),
           let q = comps.queryItems?.first(where: { $0.name == "batch" })?.value,
           !q.isEmpty {
            batchId = q
        }
        importAvailableHandoffBatches(preferredBatchId: batchId)
    }

    func importAvailableHandoffBatches(preferredBatchId: String?) {
        var idsToLoad: [String] = []
        if let preferredBatchId, !preferredBatchId.isEmpty {
            idsToLoad.append(preferredBatchId)
        }
        for id in ShareHandoffStore.listBatchIds() where !idsToLoad.contains(id) {
            idsToLoad.append(id)
        }
        guard !idsToLoad.isEmpty else { return }

        var importedCount = 0
        for bid in idsToLoad {
            guard let loaded = ShareHandoffStore.loadBatch(bid) else { continue }
            if let target = loaded.batch.targetDeviceId, !target.isEmpty {
                selectedTargetId = target
            }
            for (entry, fileURL) in loaded.fileURLs {
                if stagedFiles.contains(where: { $0.url == fileURL }) { continue }
                stagedFiles.append(TransferOutgoingFile(
                    id: entry.id,
                    url: fileURL,
                    fileName: entry.fileName,
                    mimeType: entry.mimeType,
                    sizeBytes: entry.sizeBytes,
                    isTemporaryCopy: true,
                    needsSecurityScope: false
                ))
                importedCount += 1
            }
            if !activeStagedBatchIds.contains(bid) {
                activeStagedBatchIds.append(bid)
            }
        }
        if importedCount > 0 {
            bannerNotice = "已从分享菜单导入 \(importedCount) 个文件，选择目标设备后点击「立即发送」"
        }
    }

    func removeStagedFile(id: String) {
        guard let idx = stagedFiles.firstIndex(where: { $0.id == id }) else { return }
        let removed = stagedFiles.remove(at: idx)
        if removed.isTemporaryCopy {
            try? FileManager.default.removeItem(at: removed.url)
        }
    }

    func clearStagedFiles() {
        for f in stagedFiles where f.isTemporaryCopy {
            try? FileManager.default.removeItem(at: f.url)
        }
        stagedFiles.removeAll()
        for bid in activeStagedBatchIds {
            ShareHandoffStore.removeBatch(bid)
        }
        activeStagedBatchIds.removeAll()
    }

    // MARK: 局域网长连接（xfer = 1）

    private func ensureForegroundSession(forceReconnect: Bool) {
        guard foregroundActive, FeatureAvailability.transferEnabled else { return }
        guard let keys = ClipSyncManager.shared.currentKeys() else {
            refreshStatusMessage()
            return
        }
        if !forceReconnect, let s = activeSession, s.isAlive {
            return
        }
        if forceReconnect, let old = activeSession {
            activeSession = nil
            old.close(sendBye: true)
            isLanConnected = false
            connectedHubName = nil
            connectedHubId = nil
        }

        connectTask?.cancel()
        statusMessage = "正在连接局域网电脑…"
        connectTask = Task { [weak self] in
            guard let self else { return }
            let connected = await self.connectLanSessionInternal(keys: keys)
            if !connected {
                self.refreshStatusMessage()
            }
        }
    }

    @discardableResult
    private func connectLanSessionInternal(keys: ClipSyncKeys) async -> Bool {
        let mgr = ClipSyncManager.shared
        let discovery = await mgr.collectLanTargets(keys: keys, refreshWebDavPeers: true, timeout: 3.0)
        if let denied = discovery.permissionDeniedDetail {
            LocalNetworkPermissionChecker.shared.markDeniedIfNeeded(denied)
        }

        let receivedDir = SharedSettings.shared.receivedFilesDirectory()
        let cacheDir = SharedSettings.shared.transferCacheDirectory()

        for target in discovery.targets {
            if Task.isCancelled || !foregroundActive { return false }
            do {
                let session = try await LanFileSession.connect(
                    target: target,
                    keys: keys,
                    deviceId: mgr.deviceId,
                    deviceName: mgr.deviceName,
                    lastPcClipId: SharedSettings.shared.clipSyncLastPcClipId,
                    allowReceiveFiles: true,
                    receivedDir: receivedDir,
                    cacheDir: cacheDir,
                    connectTimeout: 2.5,
                    stepTimeout: 5.0
                )
                if Task.isCancelled || !foregroundActive {
                    session.close(sendBye: true)
                    return false
                }
                bindAndActivate(session: session)
                return true
            } catch LanFileSessionError.pcTooOld {
                pcTooOld = true
                statusMessage = "电脑端 Ifboard 版本太旧（需升级到 1.3.7 或更新）"
                return false
            } catch LanFileSessionError.permissionDenied(let detail) {
                LocalNetworkPermissionChecker.shared.markDeniedIfNeeded(detail)
                return false
            } catch {
                continue
            }
        }
        return false
    }

    private func bindAndActivate(session: LanFileSession) {
        if let old = activeSession {
            old.close(sendBye: true)
        }
        activeSession = session
        pcTooOld = false
        isLanConnected = true
        connectedHubName = session.peerName
        connectedHubId = session.peerId
        LocalNetworkPermissionChecker.shared.markGranted()

        if let addr = session.resolvedAddress, !addr.isEmpty {
            SharedSettings.shared.clipSyncLastPcAddr = addr
        }

        // 先确保电脑出现在设备列表里（随后收到 `peers` 广播时会覆盖为完整设备表）
        if !session.peerId.isEmpty {
            let hubPeer = FileTransferProtocol.Peer(
                id: session.peerId,
                name: session.peerName,
                plat: "windows",
                online: true,
                seen: ClipboardStore.nowMs(),
                hub: true
            )
            if !peers.contains(where: { $0.id == hubPeer.id }) {
                peers.insert(hubPeer, at: 0)
            }
            if selectedTargetId == nil {
                selectedTargetId = hubPeer.id
            }
        }

        session.onPeersUpdated = { [weak self] parsed, rawJSON in
            Task { @MainActor [weak self] in
                guard let self else { return }
                SharedSettings.shared.clipSyncPeersJSON = rawJSON
                self.reloadCachedPeers()
                self.myDisplayName = ClipSyncManager.shared.deviceName
            }
        }

        session.onClipReceived = { msg, peerName in
            Task.detached(priority: .utility) {
                _ = await ClipSyncManager.shared.applyIncomingLanClips(
                    [msg],
                    defaultPeerName: peerName,
                    allowWritePasteboard: true
                )
            }
        }

        session.onIncomingEvent = { [weak self] event in
            Task { @MainActor [weak self] in
                self?.handleLanIncomingEvent(event)
            }
        }

        session.onDisconnected = { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if self.activeSession === session {
                    self.activeSession = nil
                    self.isLanConnected = false
                    self.connectedHubName = nil
                    self.connectedHubId = nil
                    self.reloadCachedPeers()
                    self.refreshStatusMessage()
                    // 传输页仍然打开且在前台时，3 秒后尝试自动重连
                    if self.foregroundActive && self.transferPageVisible && FeatureAvailability.transferEnabled {
                        Task { @MainActor [weak self] in
                            try? await Task.sleep(nanoseconds: 3_000_000_000)
                            guard let self, self.foregroundActive, self.transferPageVisible, FeatureAvailability.transferEnabled, !self.isLanConnected else { return }
                            self.ensureForegroundSession(forceReconnect: false)
                        }
                    }
                }
            }
        }

        session.startLoops()
        reloadCachedPeers()
        refreshStatusMessage()
    }

    private func handleLanIncomingEvent(_ event: LanIncomingProgressEvent) {
        let taskId = "lan-in-\(event.transferId)"
        switch event.phase {
        case .running:
            if activeCancelTokens[taskId] == nil {
                let token = TransferCancellationToken()
                token.onCancel { [weak self] in
                    Task { @MainActor [weak self] in
                        self?.activeSession?.cancelIncoming(transferId: event.transferId)
                    }
                }
                activeCancelTokens[taskId] = token
            }
            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: event.fileName,
                peerName: event.peerName,
                outgoing: false,
                channel: .lan,
                transferredBytes: event.receivedBytes,
                totalBytes: event.totalBytes,
                bytesPerSecond: event.bytesPerSecond,
                state: .running,
                note: event.receivedBytes > 0 ? "正在接收" : "开始接收",
                savedURL: nil,
                updatedAt: Date()
            ))

        case .done(let savedURL, let finalName):
            activeCancelTokens.removeValue(forKey: taskId)
            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: finalName,
                peerName: event.peerName,
                outgoing: false,
                channel: .lan,
                transferredBytes: event.totalBytes,
                totalBytes: event.totalBytes,
                bytesPerSecond: 0,
                state: .done,
                note: "已保存到「文件 → 我的 iPhone → Ifboard」",
                savedURL: savedURL,
                updatedAt: Date()
            ))
            refreshReceivedFiles()

        case .failed(let reason, _):
            let wasCancelled = activeCancelTokens[taskId]?.isCancelled == true
            activeCancelTokens.removeValue(forKey: taskId)
            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: event.fileName,
                peerName: event.peerName,
                outgoing: false,
                channel: .lan,
                transferredBytes: event.receivedBytes,
                totalBytes: event.totalBytes,
                bytesPerSecond: 0,
                state: wasCancelled ? .cancelled : .failed,
                note: wasCancelled ? "已取消接收" : reason,
                savedURL: nil,
                updatedAt: Date()
            ))
        }
    }

    // MARK: 发送文件（自动选路：局域网 → OneDrive → WebDAV 小文件兜底）

    func sendStagedFiles() {
        let items = stagedFiles
        guard !items.isEmpty else { return }
        let target = peers.first(where: { $0.id == selectedTargetId }) ?? peers.first(where: { $0.hub }) ?? peers.first
        let batchesToClean = activeStagedBatchIds
        stagedFiles.removeAll()
        activeStagedBatchIds.removeAll()
        sendFiles(items, to: target, cleanupBatchIds: batchesToClean)
    }

    func sendFiles(
        _ files: [TransferOutgoingFile],
        to target: FileTransferProtocol.Peer?,
        cleanupBatchIds: [String] = []
    ) {
        guard !files.isEmpty else { return }
        guard FeatureAvailability.transferEnabled else {
            bannerNotice = "文件传输已关闭，请在「设置 → 同步与传输」中开启"
            return
        }
        guard let keys = ClipSyncManager.shared.currentKeys() else {
            bannerNotice = "尚未配对：请先在「同步与传输」中输入配对信息"
            return
        }

        Task { [weak self] in
            guard let self else { return }
            defer {
                for f in files where f.isTemporaryCopy {
                    try? FileManager.default.removeItem(at: f.url)
                }
                for bid in cleanupBatchIds {
                    ShareHandoffStore.removeBatch(bid)
                }
            }

            // 1. 若当前局域网未连接，尝试立刻连一次电脑
            if self.activeSession?.isAlive != true {
                _ = await self.connectLanSessionInternal(keys: keys)
            }

            // 2. 局域网可用 → 走局域网（目标为电脑直发，目标为其他手机经电脑转发）
            if let session = self.activeSession, session.isAlive {
                await self.sendViaLan(session: session, files: files, target: target)
                return
            }

            // 3. 局域网不可用、又填了云中转地址 → 走 Cloudflare 云中转（413 / 超限时自动回落 OneDrive / WebDAV）
            let effectiveTarget = target ?? self.peers.first(where: { $0.hub }) ?? self.peers.first
            if let access = ClipSyncManager.shared.cloudAccess() {
                if let resolvedTarget = effectiveTarget {
                    await self.sendViaCloudXfer(access: access, keys: keys, files: files, target: resolvedTarget)
                    return
                }
                if !OneDriveClient.shared.isLoggedIn,
                   (target == nil || target?.hub == true),
                   ClipSyncManager.shared.webDavCredentials != nil {
                    await self.sendViaWebDavFallback(files: files, targetName: target?.name ?? "电脑")
                    return
                }
                self.bannerNotice = "还不知道要发给哪台设备：请先在同一网络下连上电脑一次，或等待云端发现设备"
                return
            }

            // 4. 未填中转地址但已登录 OneDrive → 走 OneDrive 跨网络加密传输
            if OneDriveClient.shared.isLoggedIn {
                guard let resolvedTarget = effectiveTarget else {
                    self.bannerNotice = "还不知道要发给哪台设备：请先在同一网络下连上电脑一次，或等待云端发现设备"
                    return
                }
                await self.sendViaOneDrive(keys: keys, files: files, target: resolvedTarget)
                return
            }

            // 5. 目标是电脑且配置了 WebDAV → 尝试 ≤ 20 MiB 兜底
            let targetingHub = (target == nil || target?.hub == true)
            if targetingHub, ClipSyncManager.shared.webDavCredentials != nil {
                await self.sendViaWebDavFallback(files: files, targetName: target?.name ?? "电脑")
                return
            }

            let errMsg = targetingHub
                ? "没连上电脑：请确认同一局域网并开启电脑端 Ifboard，或配置云中转 / 登录 OneDrive 跨网络发送"
                : "没连上电脑：发给其他手机需经电脑转发，请连同一局域网，或配置云中转 / 登录 OneDrive 跨网络发送"
            self.bannerNotice = errMsg
            for f in files {
                self.upsertTask(TransferTaskItem(
                    id: "out-fail-\(f.id)",
                    fileName: f.fileName,
                    peerName: target?.name ?? "电脑",
                    outgoing: true,
                    channel: .lan,
                    transferredBytes: 0,
                    totalBytes: f.sizeBytes,
                    bytesPerSecond: 0,
                    state: .failed,
                    note: errMsg,
                    savedURL: nil,
                    updatedAt: Date()
                ))
            }
        }
    }

    private func sendViaLan(
        session: LanFileSession,
        files: [TransferOutgoingFile],
        target: FileTransferProtocol.Peer?
    ) async {
        let isRelay = (target != nil && !target!.id.isEmpty && target!.id != session.peerId)
        let targetName = isRelay ? (target?.name ?? "设备") : session.peerName
        let channel: TransferTaskItem.Channel = isRelay ? .lanRelay : .lan

        for item in files {
            let taskId = "lan-out-\(item.id)"
            let token = TransferCancellationToken()
            activeCancelTokens[taskId] = token

            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: item.fileName,
                peerName: targetName,
                outgoing: true,
                channel: channel,
                transferredBytes: 0,
                totalBytes: item.sizeBytes,
                bytesPerSecond: 0,
                state: .running,
                note: "准备发送…",
                savedURL: nil,
                updatedAt: Date()
            ))

            let scoped = item.needsSecurityScope ? item.url.startAccessingSecurityScopedResource() : false
            defer {
                if scoped { item.url.stopAccessingSecurityScopedResource() }
                activeCancelTokens.removeValue(forKey: taskId)
            }

            do {
                let outcome = try await session.sendFile(
                    fileURL: item.url,
                    displayName: item.fileName,
                    mimeType: item.mimeType,
                    targetDeviceId: isRelay ? target?.id : nil,
                    onProgress: { [weak self] sent, total, rate, note in
                        Task { @MainActor [weak self] in
                            self?.upsertTask(TransferTaskItem(
                                id: taskId,
                                fileName: item.fileName,
                                peerName: targetName,
                                outgoing: true,
                                channel: channel,
                                transferredBytes: sent,
                                totalBytes: total > 0 ? total : item.sizeBytes,
                                bytesPerSecond: rate,
                                state: .running,
                                note: note,
                                savedURL: nil,
                                updatedAt: Date()
                            ))
                        }
                    },
                    isCancelled: { token.isCancelled }
                )

                let finalState: TransferTaskItem.State = outcome.relayed ? .relayed : .done
                let finalNote: String
                if outcome.relayed {
                    finalNote = outcome.targetOnline ? "已交给电脑，正在转发" : "电脑已收下，对方上线后转发"
                } else {
                    finalNote = "已送达（电脑「下载\\Ifboard」）"
                }
                upsertTask(TransferTaskItem(
                    id: taskId,
                    fileName: item.fileName,
                    peerName: targetName,
                    outgoing: true,
                    channel: channel,
                    transferredBytes: item.sizeBytes,
                    totalBytes: item.sizeBytes,
                    bytesPerSecond: 0,
                    state: finalState,
                    note: finalNote,
                    savedURL: nil,
                    updatedAt: Date()
                ))
            } catch LanFileSessionError.cancelled {
                upsertTask(TransferTaskItem(
                    id: taskId,
                    fileName: item.fileName,
                    peerName: targetName,
                    outgoing: true,
                    channel: channel,
                    transferredBytes: 0,
                    totalBytes: item.sizeBytes,
                    bytesPerSecond: 0,
                    state: .cancelled,
                    note: "已取消发送",
                    savedURL: nil,
                    updatedAt: Date()
                ))
                // 取消后若连接已断，退出批量循环并在前台自动重连
                if !session.isAlive {
                    ensureForegroundSession(forceReconnect: false)
                    break
                }
            } catch {
                upsertTask(TransferTaskItem(
                    id: taskId,
                    fileName: item.fileName,
                    peerName: targetName,
                    outgoing: true,
                    channel: channel,
                    transferredBytes: 0,
                    totalBytes: item.sizeBytes,
                    bytesPerSecond: 0,
                    state: .failed,
                    note: error.localizedDescription,
                    savedURL: nil,
                    updatedAt: Date()
                ))
                if !session.isAlive {
                    break
                }
            }
        }
    }

    private func sendViaCloudXfer(
        access: CloudStoreAccess,
        keys: ClipSyncKeys,
        files: [TransferOutgoingFile],
        target: FileTransferProtocol.Peer
    ) async {
        let xfer = CloudXfer(access: access)
        let myName = ClipSyncManager.shared.deviceName
        var rejected: [TransferOutgoingFile] = []

        for item in files {
            let taskId = "cf-out-\(item.id)"
            let token = TransferCancellationToken()
            activeCancelTokens[taskId] = token

            let scoped = item.needsSecurityScope ? item.url.startAccessingSecurityScopedResource() : false
            defer {
                if scoped { item.url.stopAccessingSecurityScopedResource() }
                activeCancelTokens.removeValue(forKey: taskId)
            }

            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: item.fileName,
                peerName: target.name,
                outgoing: true,
                channel: .cloudRelay,
                transferredBytes: 0,
                totalBytes: item.sizeBytes,
                bytesPerSecond: 0,
                state: .running,
                note: "正在加密…",
                savedURL: nil,
                updatedAt: Date()
            ))

            var speed = FileTransferProtocol.SpeedEstimator(windowSec: 2.0)
            speed.record(bytes: 0, at: Date().timeIntervalSinceReferenceDate)
            var totalSentBytes = item.sizeBytes

            do {
                _ = try await xfer.send(
                    fileURL: item.url,
                    name: item.fileName,
                    mime: item.mimeType,
                    to: [target.id],
                    fromName: myName,
                    onProgress: { [weak self] done, size in
                        totalSentBytes = size
                        let rate = speed.record(bytes: done, at: Date().timeIntervalSinceReferenceDate)
                        Task { @MainActor [weak self] in
                            self?.upsertTask(TransferTaskItem(
                                id: taskId,
                                fileName: item.fileName,
                                peerName: target.name,
                                outgoing: true,
                                channel: .cloudRelay,
                                transferredBytes: done,
                                totalBytes: size,
                                bytesPerSecond: rate,
                                state: .running,
                                note: "经云中转上传",
                                savedURL: nil,
                                updatedAt: Date()
                            ))
                        }
                    },
                    isCancelled: { token.isCancelled }
                )

                upsertTask(TransferTaskItem(
                    id: taskId,
                    fileName: item.fileName,
                    peerName: target.name,
                    outgoing: true,
                    channel: .cloudRelay,
                    transferredBytes: totalSentBytes,
                    totalBytes: totalSentBytes,
                    bytesPerSecond: 0,
                    state: .relayed,
                    note: "已经云中转送出，对方联网后自动接收",
                    savedURL: nil,
                    updatedAt: Date()
                ))
            } catch CloudXfer.CloudXferError.rejected(let reason) {
                rejected.append(item)
                let willFallbackOneDrive = OneDriveClient.shared.isLoggedIn
                let willFallbackDav = !willFallbackOneDrive && target.hub && ClipSyncManager.shared.webDavCredentials != nil
                let note: String
                if willFallbackOneDrive {
                    note = "云中转：\(reason)，已自动回落到 OneDrive"
                } else if willFallbackDav {
                    note = "云中转：\(reason)，已自动回落到 WebDAV"
                } else {
                    note = "云中转：\(reason)"
                }
                upsertTask(TransferTaskItem(
                    id: taskId,
                    fileName: item.fileName,
                    peerName: target.name,
                    outgoing: true,
                    channel: .cloudRelay,
                    transferredBytes: 0,
                    totalBytes: item.sizeBytes,
                    bytesPerSecond: 0,
                    state: .failed,
                    note: note,
                    savedURL: nil,
                    updatedAt: Date()
                ))
            } catch CloudXfer.CloudXferError.cancelled {
                markTaskCancelled(taskId: taskId, item: item, peerName: target.name, channel: .cloudRelay)
            } catch {
                upsertTask(TransferTaskItem(
                    id: taskId,
                    fileName: item.fileName,
                    peerName: target.name,
                    outgoing: true,
                    channel: .cloudRelay,
                    transferredBytes: 0,
                    totalBytes: item.sizeBytes,
                    bytesPerSecond: 0,
                    state: .failed,
                    note: "云中转发送失败：\(error.localizedDescription)",
                    savedURL: nil,
                    updatedAt: Date()
                ))
            }
        }

        if !rejected.isEmpty {
            if OneDriveClient.shared.isLoggedIn {
                await sendViaOneDrive(keys: keys, files: rejected, target: target)
            } else if target.hub, ClipSyncManager.shared.webDavCredentials != nil {
                await sendViaWebDavFallback(files: rejected, targetName: target.name)
            }
        }
    }

    private func sendViaOneDrive(
        keys: ClipSyncKeys,
        files: [TransferOutgoingFile],
        target: FileTransferProtocol.Peer
    ) async {
        let cacheDir = SharedSettings.shared.transferCacheDirectory()
        let myId = ClipSyncManager.shared.deviceId
        let myName = ClipSyncManager.shared.deviceName

        for item in files {
            let taskId = "od-out-\(item.id)"
            let token = TransferCancellationToken()
            activeCancelTokens[taskId] = token

            let scoped = item.needsSecurityScope ? item.url.startAccessingSecurityScopedResource() : false
            let fileId = ClipSyncCrypto.hexLower(ClipSyncCrypto.randomBytes(8))
            let encURL = cacheDir.appendingPathComponent("\(fileId).cloudout")

            defer {
                if scoped { item.url.stopAccessingSecurityScopedResource() }
                try? FileManager.default.removeItem(at: encURL)
                activeCancelTokens.removeValue(forKey: taskId)
            }

            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: item.fileName,
                peerName: target.name,
                outgoing: true,
                channel: .oneDrive,
                transferredBytes: 0,
                totalBytes: item.sizeBytes,
                bytesPerSecond: 0,
                state: .running,
                note: "正在流式加密…",
                savedURL: nil,
                updatedAt: Date()
            ))

            do {
                let (plainSize, shaHex) = try await Task.detached(priority: .userInitiated) {
                    try FileTransferProtocol.encryptFileToCloudBlob(
                        inputURL: item.url,
                        outputURL: encURL,
                        encKey: keys.enc,
                        isCancelled: { token.isCancelled }
                    )
                }.value

                var speed = FileTransferProtocol.SpeedEstimator(windowSec: 2.0)
                speed.record(bytes: 0, at: Date().timeIntervalSinceReferenceDate)

                try await OneDriveClient.shared.uploadFile(
                    path: "blob/\(fileId).bin",
                    fileURL: encURL,
                    onProgress: { [weak self] done, total in
                        let mappedDone = total > 0 ? (done * plainSize / total) : plainSize
                        let rate = speed.record(bytes: mappedDone, at: Date().timeIntervalSinceReferenceDate)
                        Task { @MainActor [weak self] in
                            self?.upsertTask(TransferTaskItem(
                                id: taskId,
                                fileName: item.fileName,
                                peerName: target.name,
                                outgoing: true,
                                channel: .oneDrive,
                                transferredBytes: mappedDone,
                                totalBytes: plainSize,
                                bytesPerSecond: rate,
                                state: .running,
                                note: "经 OneDrive 上传",
                                savedURL: nil,
                                updatedAt: Date()
                            ))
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
                let sealedEvent = try ClipSyncCrypto.seal(key: keys.enc, plain: event.toClipMessage().encode())
                let evPath = "ev/" + FileTransferProtocol.oneDriveEventName(timestampMs: nowMs, from: myId, id: fileId)
                try await OneDriveClient.shared.upload(path: evPath, data: sealedEvent, timeout: 20.0)

                upsertTask(TransferTaskItem(
                    id: taskId,
                    fileName: item.fileName,
                    peerName: target.name,
                    outgoing: true,
                    channel: .oneDrive,
                    transferredBytes: plainSize,
                    totalBytes: plainSize,
                    bytesPerSecond: 0,
                    state: .relayed,
                    note: "已经 OneDrive 送出，对方联网后自动下载",
                    savedURL: nil,
                    updatedAt: Date()
                ))
            } catch let err as FileTransferProtocol.CloudBlobError where err == .cancelled {
                markTaskCancelled(taskId: taskId, item: item, peerName: target.name, channel: .oneDrive)
            } catch OneDriveClient.OneDriveError.cancelled {
                markTaskCancelled(taskId: taskId, item: item, peerName: target.name, channel: .oneDrive)
            } catch {
                upsertTask(TransferTaskItem(
                    id: taskId,
                    fileName: item.fileName,
                    peerName: target.name,
                    outgoing: true,
                    channel: .oneDrive,
                    transferredBytes: 0,
                    totalBytes: item.sizeBytes,
                    bytesPerSecond: 0,
                    state: .failed,
                    note: "OneDrive 发送失败：\(error.localizedDescription)",
                    savedURL: nil,
                    updatedAt: Date()
                ))
            }
        }
    }

    private func sendViaWebDavFallback(files: [TransferOutgoingFile], targetName: String) async {
        var scopedURLs: [URL] = []
        defer {
            for u in scopedURLs { u.stopAccessingSecurityScopedResource() }
        }
        var payload: [(url: URL, name: String, mime: String)] = []
        for f in files {
            if f.needsSecurityScope && f.url.startAccessingSecurityScopedResource() {
                scopedURLs.append(f.url)
            }
            payload.append((f.url, f.fileName, f.mimeType))
            upsertTask(TransferTaskItem(
                id: "dav-out-\(f.id)",
                fileName: f.fileName,
                peerName: targetName,
                outgoing: true,
                channel: .webDav,
                transferredBytes: 0,
                totalBytes: f.sizeBytes,
                bytesPerSecond: 0,
                state: .running,
                note: "经 WebDAV 中转…",
                savedURL: nil,
                updatedAt: Date()
            ))
        }
        let res = await ClipSyncManager.shared.sendFilesViaWebDavFallback(files: payload)
        for f in files {
            upsertTask(TransferTaskItem(
                id: "dav-out-\(f.id)",
                fileName: f.fileName,
                peerName: targetName,
                outgoing: true,
                channel: .webDav,
                transferredBytes: res.ok > 0 ? f.sizeBytes : 0,
                totalBytes: f.sizeBytes,
                bytesPerSecond: 0,
                state: res.ok > 0 ? .relayed : .failed,
                note: res.message,
                savedURL: nil,
                updatedAt: Date()
            ))
        }
    }

    private func markTaskCancelled(
        taskId: String,
        item: TransferOutgoingFile,
        peerName: String,
        channel: TransferTaskItem.Channel
    ) {
        upsertTask(TransferTaskItem(
            id: taskId,
            fileName: item.fileName,
            peerName: peerName,
            outgoing: true,
            channel: channel,
            transferredBytes: 0,
            totalBytes: item.sizeBytes,
            bytesPerSecond: 0,
            state: .cancelled,
            note: "已取消",
            savedURL: nil,
            updatedAt: Date()
        ))
    }

    // MARK: Cloudflare 云中转跨网络接收（仅主 App 前台）

    private func startCfPollingLoopIfNeeded() {
        cfPollTimerTask?.cancel()
        cfPollTimerTask = nil
        guard !ClipSyncManager.isExtension,
              foregroundActive,
              FeatureAvailability.transferEnabled,
              ClipSyncManager.shared.cloudAccess() != nil else {
            return
        }
        cfPollTimerTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, self.foregroundActive else { break }
                // 在线期间主要靠 WebSocket 推送 "xfer <xid>" 触发；此处低频补查一次
                let intervalSec: UInt64 = self.transferPageVisible ? 30 : 60
                try? await Task.sleep(nanoseconds: intervalSec * 1_000_000_000)
                guard !Task.isCancelled, self.foregroundActive else { break }
                await self.pollCloudXfer(force: false)
            }
        }
    }

    private var lastCardReadDate: Date = .distantPast
    private static let cardDir = "\(CloudStore.rootBaseDir)/_devices"
    private static let cardStampKey = "ifboard.xfer.card_stamp"

    /// 名片内容（字段与安卓 `ClipSync.syncCloudCards`、Windows `Relay.PublishDeviceCardAsync` 相同：id / name / plat / hub）
    nonisolated static func deviceCardJSON(id: String, name: String) -> String {
        func q(_ v: String) -> String {
            guard let d = try? JSONSerialization.data(withJSONObject: v, options: [.fragmentsAllowed]),
                  let s = String(data: d, encoding: .utf8) else { return "\"\"" }
            return s
        }
        return "{\"id\":\(q(id)),\"name\":\(q(name)),\"plat\":\"ios\",\"hub\":false}"
    }

    /// 在 Cloudflare 文件存储里放本机的「设备名片」（与其他文件一样加密），并读回其他设备的名片补进设备列表。
    /// 内容没变时一周才重写；读回 30 分钟最多一次。名片目录以下划线开头，词库同步会跳过它。
    private func syncCloudCards(access: CloudStoreAccess, force: Bool) async {
        let now = Date()
        if !force, now.timeIntervalSince(lastCardReadDate) < 30 * 60 { return }
        lastCardReadDate = now
        let store = CloudStore(access: access)
        let me = access.dev
        let card = Self.deviceCardJSON(id: me, name: ClipSyncManager.shared.deviceName)
        let hash = CloudStore.sha256Hex(Data(card.utf8))
        let nowMs = ClipboardStore.nowMs()
        let stamp = UserDefaults.standard.string(forKey: Self.cardStampKey)?.split(separator: "|").map(String.init) ?? []
        let fresh = stamp.count == 2 && stamp[0] == hash && nowMs - (Int64(stamp[1]) ?? 0) < 7 * 24 * 3600 * 1000
        if !fresh {
            do {
                try await store.put("\(Self.cardDir)/\(me).json", data: Data(card.utf8), contentType: "application/json")
                UserDefaults.standard.set("\(hash)|\(nowMs)", forKey: Self.cardStampKey)
            } catch {
                return
            }
        }
        var ownIds = Set(SharedSettings.shared.clipOwnDeviceIds)
        ownIds.insert(me)
        let known = Set(peers.map(\.id))
        guard let names = try? await store.list(Self.cardDir) else { return }
        var learned = 0
        for name in names where name.hasSuffix(".json") {
            let id = String(name.dropLast(5))
            guard !ownIds.contains(id), !known.contains(id), cloudDiscoveredPeers[id] == nil else { continue }
            guard let blob = try? await store.getWithMeta("\(Self.cardDir)/\(name)"),
                  let obj = (try? JSONSerialization.jsonObject(with: blob.data)) as? [String: Any],
                  (obj["id"] as? String) == id else { continue }
            let plat = (obj["plat"] as? String) ?? "android"
            let devName = (obj["name"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "设备"
            let hub = (obj["hub"] as? Bool) ?? (plat == "windows")
            cloudDiscoveredPeers[id] = FileTransferProtocol.Peer(
                id: id, name: devName, plat: plat, online: false, seen: blob.lastModifiedMs, hub: hub
            )
            learned += 1
        }
        if learned > 0 { reloadCachedPeers() }
    }

    /// 查一次发给本机的云中转待收文件并逐个接收；`force = true` 表示收到 `xfer` 推送、刚连上中转或回到前台
    func pollCloudXfer(force: Bool) async {
        guard !ClipSyncManager.isExtension,
              foregroundActive,
              FeatureAvailability.transferEnabled,
              ClipSyncManager.shared.cloudAccess() != nil else {
            return
        }
        let now = Date()
        if !force, now.timeIntervalSince(lastCfPollDate) < 20.0 {
            return
        }
        if isCfPolling {
            if force { cfPendingRepoll = true }
            return
        }
        isCfPolling = true
        defer { isCfPolling = false }

        // 设备名片：只走云中转、没在局域网连上过的设备也能出现在列表里（设备表空着时不等 30 分钟）
        if let access = ClipSyncManager.shared.cloudAccess() {
            await syncCloudCards(access: access, force: peers.isEmpty)
        }

        while foregroundActive {
            cfPendingRepoll = false
            lastCfPollDate = Date()
            guard let currentAccess = ClipSyncManager.shared.cloudAccess() else { return }
            // 主 App 和键盘各有一个设备号，电脑的设备表里两个都可能出现：别的设备按哪个号发来都要收。
            // 主 App 的号排第一（中转推送 "xfer" 只发给在线的主 App 连接）。
            var ownIds = [currentAccess.dev]
            for id in SharedSettings.shared.clipOwnDeviceIds.sorted() where id != currentAccess.dev { ownIds.append(id) }
            for dev in ownIds {
                guard foregroundActive else { break }
                let access = CloudStoreAccess(
                    baseUrl: currentAccess.baseUrl, room: currentAccess.room,
                    store: currentAccess.store, token: currentAccess.token, dev: dev
                )
                let xfer = CloudXfer(access: access)
                guard let list = try? await xfer.pending(), !list.isEmpty else { continue }
                for pending in list {
                    guard foregroundActive else { break }
                    guard !cfBusyXids.contains(pending.xid) else { continue }
                    cfBusyXids.insert(pending.xid)
                    await receiveCloudXfer(xfer: xfer, pending: pending)
                    cfBusyXids.remove(pending.xid)
                }
            }
            if !cfPendingRepoll {
                break
            }
        }
    }

    private func receiveCloudXfer(xfer: CloudXfer, pending: CloudXfer.Pending) async {
        guard let manifest = (try? await xfer.manifest(xid: pending.xid)) ?? nil else {
            return
        }

        // 顺手记录云中转上发现的发送方设备，便于尚未连过局域网时也能选到对方
        let myId = ClipSyncManager.shared.deviceId
        if !manifest.from.isEmpty, manifest.from != myId {
            let guessedPlat = manifest.from.hasPrefix("pc") || manifest.from.hasPrefix("win") ? "windows"
                : (manifest.from.hasPrefix("is") ? "ios" : "android")
            let peer = FileTransferProtocol.Peer(
                id: manifest.from,
                name: manifest.fromName.isEmpty ? "设备" : manifest.fromName,
                plat: guessedPlat,
                online: false,
                seen: manifest.ts,
                hub: guessedPlat == "windows"
            )
            if cloudDiscoveredPeers[peer.id] == nil {
                cloudDiscoveredPeers[peer.id] = peer
                reloadCachedPeers()
            }
        }

        let safeName = FileTransferProtocol.safeFileName(manifest.name)
        let fromName = manifest.fromName.isEmpty ? "设备" : manifest.fromName
        let taskId = "cf-in-\(manifest.xid)"
        let token = TransferCancellationToken()
        activeCancelTokens[taskId] = token

        let cacheDir = SharedSettings.shared.transferCacheDirectory()
        let partURL = cacheDir.appendingPathComponent("\(manifest.xid).cfpart")
        defer {
            try? FileManager.default.removeItem(at: partURL)
            activeCancelTokens.removeValue(forKey: taskId)
        }

        upsertTask(TransferTaskItem(
            id: taskId,
            fileName: safeName,
            peerName: fromName,
            outgoing: false,
            channel: .cloudRelay,
            transferredBytes: 0,
            totalBytes: manifest.size,
            bytesPerSecond: 0,
            state: .running,
            note: "经云中转下载",
            savedURL: nil,
            updatedAt: Date()
        ))

        do {
            var speed = FileTransferProtocol.SpeedEstimator(windowSec: 2.0)
            speed.record(bytes: 0, at: Date().timeIntervalSinceReferenceDate)

            try await xfer.download(
                manifest: manifest,
                to: partURL,
                onProgress: { [weak self] got, total in
                    let rate = speed.record(bytes: got, at: Date().timeIntervalSinceReferenceDate)
                    Task { @MainActor [weak self] in
                        self?.upsertTask(TransferTaskItem(
                            id: taskId,
                            fileName: safeName,
                            peerName: fromName,
                            outgoing: false,
                            channel: .cloudRelay,
                            transferredBytes: got,
                            totalBytes: total,
                            bytesPerSecond: rate,
                            state: .running,
                            note: "经云中转下载",
                            savedURL: nil,
                            updatedAt: Date()
                        ))
                    }
                },
                isCancelled: { token.isCancelled }
            )

            let fm = FileManager.default
            let docs = SharedSettings.shared.receivedFilesDirectory()
            let finalURL = FileTransferProtocol.uniqueTargetURL(in: docs, fileName: safeName)
            do {
                try fm.moveItem(at: partURL, to: finalURL)
            } catch {
                try fm.copyItem(at: partURL, to: finalURL)
                try? fm.removeItem(at: partURL)
            }

            await xfer.ack(xid: manifest.xid)
            let finalName = finalURL.lastPathComponent
            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: finalName,
                peerName: fromName,
                outgoing: false,
                channel: .cloudRelay,
                transferredBytes: manifest.size,
                totalBytes: manifest.size,
                bytesPerSecond: 0,
                state: .done,
                note: "经云中转收到，已保存到「文件 → 我的 iPhone → Ifboard」",
                savedURL: finalURL,
                updatedAt: Date()
            ))
            refreshReceivedFiles()
        } catch CloudXfer.CloudXferError.cancelled {
            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: safeName,
                peerName: fromName,
                outgoing: false,
                channel: .cloudRelay,
                transferredBytes: 0,
                totalBytes: manifest.size,
                bytesPerSecond: 0,
                state: .cancelled,
                note: "已取消下载",
                savedURL: nil,
                updatedAt: Date()
            ))
        } catch {
            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: safeName,
                peerName: fromName,
                outgoing: false,
                channel: .cloudRelay,
                transferredBytes: 0,
                totalBytes: manifest.size,
                bytesPerSecond: 0,
                state: .failed,
                note: "云中转下载失败：\(error.localizedDescription)",
                savedURL: nil,
                updatedAt: Date()
            ))
        }
    }

    // MARK: OneDrive 跨网络接收轮询

    private func startCloudPollingLoopIfNeeded() {
        cloudPollTimerTask?.cancel()
        guard FeatureAvailability.transferEnabled, OneDriveClient.shared.isLoggedIn else { return }
        cloudPollTimerTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, self.foregroundActive, FeatureAvailability.transferEnabled else { break }
                if OneDriveClient.shared.isLoggedIn {
                    await self.pollOneDriveFiles(force: false)
                }
                let intervalSec: UInt64 = self.transferPageVisible ? 12 : 30
                try? await Task.sleep(nanoseconds: intervalSec * 1_000_000_000)
            }
        }
    }

    func pollOneDriveFiles(force: Bool) async {
        guard FeatureAvailability.transferEnabled,
              OneDriveClient.shared.isLoggedIn,
              let keys = ClipSyncManager.shared.currentKeys() else {
            return
        }
        guard !isCloudPolling else { return }
        isCloudPolling = true
        defer { isCloudPolling = false }

        let me = ClipSyncManager.shared.deviceId
        guard let events = try? await OneDriveClient.shared.list(folder: "ev", timeout: force ? 15.0 : 8.0) else {
            return
        }

        var seenSet = Set(SharedSettings.shared.clipSyncCloudFileSeen)
        var seenChanged = false
        var discoveredPeerChanged = false

        for ev in events.sorted(by: { $0.name < $1.name }) {
            guard !seenSet.contains(ev.name) else { continue }
            guard let parsedName = FileTransferProtocol.parseOneDriveEventName(ev.name) else { continue }
            if parsedName.from == me { continue }
            // 事件元数据本身很小（file 事件 < 4 KB）；剪贴板大图可能更大，但这里不跳过小事件
            guard ev.size <= 256 * 1024 else { continue }
            guard let bytes = try? await OneDriveClient.shared.download(itemId: ev.id, timeout: 15.0) else {
                continue
            }
            guard let plain = ClipSyncCrypto.open(key: keys.enc, sealed: bytes),
                  let msg = ClipMessage.decode(plain) else {
                seenSet.insert(ev.name)
                seenChanged = true
                continue
            }

            // 顺手记录 OneDrive 上活跃过的其他设备，方便尚未连过局域网时也能选到对方
            if !parsedName.from.isEmpty {
                let nameFromMsg = msg.str("fromName") ?? msg.str("name")
                if let nameFromMsg, !nameFromMsg.isEmpty {
                    let guessedPlat = parsedName.from.hasPrefix("pc") || parsedName.from.hasPrefix("win") ? "windows"
                        : (parsedName.from.hasPrefix("is") ? "ios" : "android")
                    let p = FileTransferProtocol.Peer(
                        id: parsedName.from,
                        name: nameFromMsg,
                        plat: guessedPlat,
                        online: false,
                        seen: parsedName.timestampMs,
                        hub: guessedPlat == "windows"
                    )
                    if cloudDiscoveredPeers[p.id] == nil {
                        cloudDiscoveredPeers[p.id] = p
                        discoveredPeerChanged = true
                    }
                }
            }

            guard msg.op == "file", let fileEvent = FileTransferProtocol.CloudFileEvent.parse(msg) else {
                seenSet.insert(ev.name)
                seenChanged = true
                continue
            }
            guard fileEvent.to == me else {
                // 发给其他设备的事件：跳过并不删除
                seenSet.insert(ev.name)
                seenChanged = true
                continue
            }

            let ok = await receiveOneDriveFile(ev: ev, fileEvent: fileEvent, keys: keys)
            if ok {
                seenSet.insert(ev.name)
                seenChanged = true
            }
        }

        let liveNames = Set(events.map { $0.name })
        let pruned = seenSet.intersection(liveNames)
        if seenChanged || pruned.count != seenSet.count {
            SharedSettings.shared.clipSyncCloudFileSeen = Array(pruned)
        }
        if discoveredPeerChanged {
            reloadCachedPeers()
        }
    }

    private func receiveOneDriveFile(
        ev: OneDriveClient.DriveItem,
        fileEvent: FileTransferProtocol.CloudFileEvent,
        keys: ClipSyncKeys
    ) async -> Bool {
        let taskId = "od-in-\(fileEvent.id)"
        let token = TransferCancellationToken()
        activeCancelTokens[taskId] = token

        let cacheDir = SharedSettings.shared.transferCacheDirectory()
        let encURL = cacheDir.appendingPathComponent("\(fileEvent.id).cloud")
        let partURL = cacheDir.appendingPathComponent("\(fileEvent.id).cloudpart")
        defer {
            try? FileManager.default.removeItem(at: encURL)
            try? FileManager.default.removeItem(at: partURL)
            activeCancelTokens.removeValue(forKey: taskId)
        }

        upsertTask(TransferTaskItem(
            id: taskId,
            fileName: fileEvent.name,
            peerName: fileEvent.fromName,
            outgoing: false,
            channel: .oneDrive,
            transferredBytes: 0,
            totalBytes: fileEvent.size,
            bytesPerSecond: 0,
            state: .running,
            note: "经 OneDrive 下载",
            savedURL: nil,
            updatedAt: Date()
        ))

        do {
            let blobs = try await OneDriveClient.shared.list(folder: "blob", timeout: 20.0)
            guard let blobItem = blobs.first(where: { $0.name == fileEvent.blob }) else {
                upsertTask(TransferTaskItem(
                    id: taskId,
                    fileName: fileEvent.name,
                    peerName: fileEvent.fromName,
                    outgoing: false,
                    channel: .oneDrive,
                    transferredBytes: 0,
                    totalBytes: fileEvent.size,
                    bytesPerSecond: 0,
                    state: .failed,
                    note: "云端文件已过期",
                    savedURL: nil,
                    updatedAt: Date()
                ))
                return true // 已过期，标记为已处理避免死循环
            }

            var speed = FileTransferProtocol.SpeedEstimator(windowSec: 2.0)
            speed.record(bytes: 0, at: Date().timeIntervalSinceReferenceDate)

            try await OneDriveClient.shared.downloadToFile(
                itemId: blobItem.id,
                destinationURL: encURL,
                onProgress: { [weak self] got, total in
                    let mapped = total > 0 ? (got * fileEvent.size / total) : got
                    let rate = speed.record(bytes: mapped, at: Date().timeIntervalSinceReferenceDate)
                    Task { @MainActor [weak self] in
                        self?.upsertTask(TransferTaskItem(
                            id: taskId,
                            fileName: fileEvent.name,
                            peerName: fileEvent.fromName,
                            outgoing: false,
                            channel: .oneDrive,
                            transferredBytes: mapped,
                            totalBytes: fileEvent.size,
                            bytesPerSecond: rate,
                            state: .running,
                            note: "经 OneDrive 下载",
                            savedURL: nil,
                            updatedAt: Date()
                        ))
                    }
                },
                isCancelled: { token.isCancelled }
            )

            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: fileEvent.name,
                peerName: fileEvent.fromName,
                outgoing: false,
                channel: .oneDrive,
                transferredBytes: fileEvent.size,
                totalBytes: fileEvent.size,
                bytesPerSecond: 0,
                state: .running,
                note: "正在解密并校验…",
                savedURL: nil,
                updatedAt: Date()
            ))

            _ = try await Task.detached(priority: .userInitiated) {
                try FileTransferProtocol.decryptCloudBlobToFile(
                    inputURL: encURL,
                    outputURL: partURL,
                    encKey: keys.enc,
                    expectedSha256: fileEvent.sha,
                    expectedSize: fileEvent.size,
                    isCancelled: { token.isCancelled }
                )
            }.value

            let fm = FileManager.default
            let docs = SharedSettings.shared.receivedFilesDirectory()
            let finalURL = FileTransferProtocol.uniqueTargetURL(in: docs, fileName: fileEvent.name)
            do {
                try fm.moveItem(at: partURL, to: finalURL)
            } catch {
                try fm.copyItem(at: partURL, to: finalURL)
                try? fm.removeItem(at: partURL)
            }

            let finalName = finalURL.lastPathComponent
            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: finalName,
                peerName: fileEvent.fromName,
                outgoing: false,
                channel: .oneDrive,
                transferredBytes: fileEvent.size,
                totalBytes: fileEvent.size,
                bytesPerSecond: 0,
                state: .done,
                note: "经 OneDrive 收到，已保存到「文件 → 我的 iPhone → Ifboard」",
                savedURL: finalURL,
                updatedAt: Date()
            ))
            refreshReceivedFiles()

            // 收件方下载并校验通过后删除云端 blob 与事件（与安卓/Windows 一致）
            try? await OneDriveClient.shared.delete(itemId: blobItem.id, timeout: 10.0)
            try? await OneDriveClient.shared.delete(itemId: ev.id, timeout: 10.0)
            return true
        } catch OneDriveClient.OneDriveError.cancelled {
            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: fileEvent.name,
                peerName: fileEvent.fromName,
                outgoing: false,
                channel: .oneDrive,
                transferredBytes: 0,
                totalBytes: fileEvent.size,
                bytesPerSecond: 0,
                state: .cancelled,
                note: "已取消下载",
                savedURL: nil,
                updatedAt: Date()
            ))
            return false
        } catch let err as FileTransferProtocol.CloudBlobError {
            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: fileEvent.name,
                peerName: fileEvent.fromName,
                outgoing: false,
                channel: .oneDrive,
                transferredBytes: 0,
                totalBytes: fileEvent.size,
                bytesPerSecond: 0,
                state: err == .cancelled ? .cancelled : .failed,
                note: err == .cancelled ? "已取消下载" : "OneDrive 接收失败：\(err.localizedDescription)",
                savedURL: nil,
                updatedAt: Date()
            ))
            return err != .cancelled
        } catch {
            upsertTask(TransferTaskItem(
                id: taskId,
                fileName: fileEvent.name,
                peerName: fileEvent.fromName,
                outgoing: false,
                channel: .oneDrive,
                transferredBytes: 0,
                totalBytes: fileEvent.size,
                bytesPerSecond: 0,
                state: .failed,
                note: "OneDrive 下载失败：\(error.localizedDescription)",
                savedURL: nil,
                updatedAt: Date()
            ))
            return false // 网络错误下次轮询重试
        }
    }

    // MARK: 取消、改名、已收文件管理

    func cancelTask(id: String) {
        activeCancelTokens[id]?.cancel()
    }

    func clearFinishedTasks() {
        tasks.removeAll { !$0.isActive }
    }

    func renameDevice(id: String, newName: String) async -> String? {
        guard FeatureAvailability.transferEnabled else {
            return "请先开启同步与文件传输"
        }
        guard let session = activeSession, session.isAlive else {
            return "没连上电脑：改名要经电脑同步给所有设备"
        }
        do {
            try await session.sendRename(deviceId: id, newName: newName)
            return nil
        } catch {
            return error.localizedDescription
        }
    }

    func refreshReceivedFiles() {
        let fm = FileManager.default
        let docs = SharedSettings.shared.receivedFilesDirectory()
        guard let urls = try? fm.contentsOfDirectory(
            at: docs,
            includingPropertiesForKeys: [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey],
            options: [.skipsHiddenFiles]
        ) else {
            receivedFiles = []
            return
        }
        var items: [ReceivedFileItem] = []
        for url in urls {
            guard let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey]),
                  values.isRegularFile == true else {
                continue
            }
            let size = Int64(values.fileSize ?? 0)
            let mod = values.contentModificationDate ?? Date.distantPast
            items.append(ReceivedFileItem(
                id: url.path,
                url: url,
                fileName: url.lastPathComponent,
                sizeBytes: size,
                modifiedAt: mod
            ))
        }
        items.sort { $0.modifiedAt > $1.modifiedAt }
        receivedFiles = items
    }

    func deleteReceivedFile(_ item: ReceivedFileItem) {
        try? FileManager.default.removeItem(at: item.url)
        refreshReceivedFiles()
    }

    // MARK: 设备列表与状态文案

    func reloadCachedPeers() {
        let myId = ClipSyncManager.shared.deviceId
        var merged: [FileTransferProtocol.Peer] = []
        if let raw = SharedSettings.shared.clipSyncPeersJSON,
           let data = raw.data(using: .utf8) {
            let parsed = FileTransferProtocol.parsePeersJSON(data)
            for p in parsed where p.id != myId {
                merged.append(isLanConnected ? p : p.withOnline(false))
            }
        }
        if isLanConnected, let hubId = connectedHubId, !hubId.isEmpty,
           !merged.contains(where: { $0.id == hubId }) {
            merged.insert(FileTransferProtocol.Peer(
                id: hubId,
                name: connectedHubName ?? "电脑",
                plat: "windows",
                online: true,
                seen: ClipboardStore.nowMs(),
                hub: true
            ), at: 0)
        }
        // 合并云中转 / OneDrive 发现但尚未出现在局域网缓存里的设备
        if hasCloudRelay || OneDriveClient.shared.isLoggedIn {
            for (_, cloudPeer) in cloudDiscoveredPeers where cloudPeer.id != myId {
                if !merged.contains(where: { $0.id == cloudPeer.id }) {
                    merged.append(cloudPeer)
                }
            }
        }

        peers = merged
        myDisplayName = ClipSyncManager.shared.deviceName
        if selectedTargetId == nil || !peers.contains(where: { $0.id == selectedTargetId }) {
            selectedTargetId = peers.first(where: { $0.hub })?.id ?? peers.first?.id
        }
    }

    private func refreshStatusMessage() {
        if !FeatureAvailability.transferEnabled {
            statusMessage = "文件传输已关闭：请在「同步与传输」中开启同步与文件传输"
        } else if !ClipSyncManager.shared.isPaired {
            statusMessage = "尚未配对：请先在「同步与传输」输入配对信息"
        } else if pcTooOld {
            statusMessage = "电脑端 Ifboard 版本太旧，请升级到 1.3.7 或更新"
        } else if isLanConnected {
            statusMessage = "已连上 \(connectedHubName ?? "电脑")（局域网 · 前台保持接收中）"
        } else if hasCloudRelay {
            statusMessage = "不在电脑的局域网：已启用经云中转加密收发（前台自动接收）"
        } else if OneDriveClient.shared.isLoggedIn {
            statusMessage = "不在电脑的局域网：已启用 OneDrive 加密收发"
        } else {
            statusMessage = "未连上电脑：请确认同一局域网，或配置云中转 / 登录 OneDrive 跨网络收发"
        }
    }

    private func upsertTask(_ task: TransferTaskItem) {
        if let idx = tasks.firstIndex(where: { $0.id == task.id }) {
            tasks[idx] = task
        } else {
            tasks.insert(task, at: 0)
            if tasks.count > 50 {
                tasks = Array(tasks.prefix(50))
            }
        }
    }
}
