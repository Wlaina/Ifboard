import Foundation
#if canImport(UIKit)
import UIKit
#endif

/// 剪贴板同步统一协调器（主 App 与键盘扩展共用）：
/// - 遵循 v3 协议，与安卓、Windows 完全互通；
/// - iOS 限制：不做后台常驻，在键盘 `viewWillAppear` 或主 App 回到前台时执行一次短连接同步（先拉取电脑/云端，再推送本机新内容）；
/// - 所有网络步骤均设严格超时（键盘默认 3 秒），失败静默跳过，绝不卡住键盘。
final class ClipSyncManager {
    static let shared = ClipSyncManager()

    private static let maxLanItemBytes = 16 * 1024 * 1024
    private static let maxDavItemBytes = 20 * 1024 * 1024
    private static let freshWindowMs: Int64 = 30 * 60 * 1000
    private static let peerRefreshMs: Int64 = 60 * 1000
    private static let awayMarkIntervalMs: Int64 = 10 * 60 * 1000
    private static let keyboardSyncMinGapSec: TimeInterval = 1.5
    private static let cloudCleanupIntervalMs: Int64 = 3_600_000

    enum Transport: Equatable {
        case none
        case lan(String)
        case oneDrive
        case webDav
        case relay
    }

    private struct LocalSnapshot {
        let mime: String
        let data: Data
        let hash: String
        let text: String?
    }

    private struct HistoryRecord {
        let id: String
        let mime: String
        let ts: Int64
        let data: Data
    }

    private let stateLock = NSLock()
    private var cachedKeys: ClipSyncKeys?
    private var seenIds: [String: Int64] = [:]
    private var recentOutgoing: [HistoryRecord] = []
    private var lastSyncStartDate: Date = .distantPast
    private var lastCloudCleanupMs: Int64 = 0
    private var lastPasteboardChangeCount: Int = SharedSettings.shared.clipLastPasteboardChangeCount
    private var cachedLastClipTs: Int64 = SharedSettings.shared.clipLastClipTs
    private var outbox = ClipSyncOutbox()
    /// 正在后台等待中转 "pong" 确认的条目 id，避免确认未完成前重复触发重发
    private var inFlightRelayConfirmId: String?
    private var isSyncing: Bool = false

    private(set) var lastTransport: Transport = .none
    private(set) var pcTooOld: Bool = false
    /// 状态文字：后台同步任务写、主线程界面读，统一在 stateLock 里读写（读的时候不要已经拿着 stateLock）
    private var _statusText: String = "未开启"
    var statusText: String {
        stateLock.lock()
        defer { stateLock.unlock() }
        return _statusText
    }

    /// 状态或剪贴板历史变更回调（始终在主线程派发）
    var onStatusChanged: ((String) -> UnitVoid)?
    var onHistoryChanged: (() -> Void)?
    /// 中转收到文本帧 `"files"` 时触发（仅主 App 在前台时回调；键盘扩展绝不触发）
    var onCloudFilesChanged: (() -> Void)?
    /// 别的设备改了固定条目时触发（主 App 在前台或键盘开着）
    var onPinsNotice: (() -> Void)?
    /// 中转收到文本帧 `"xfer <xid>"` 时触发（仅主 App 在前台时回调；键盘扩展绝不触发）
    var onCloudXferNotice: ((String) -> Void)?
    /// 中转长连接新建立成功时触发（仅主 App 在前台时回调；键盘扩展绝不触发）
    var onRelayConnected: (() -> Void)?

    typealias UnitVoid = Void

    /// 当前进程是键盘扩展（.appex）还是主 App
    static let isExtension = Bundle.main.bundlePath.hasSuffix(".appex")

    /// 中转长连接：主 App 在前台、键盘开着时保持，实时收发
    private let relay = RelayClient()
    /// 中转实时收到内容时能否写系统剪贴板（主 App 前台、键盘有完全访问时为 true）
    /// 中转实时收到的内容能不能写进系统剪贴板：主线程设置、中转回调的后台任务读取，统一在 stateLock 里
    private var _relayAllowWritePasteboard = false
    private var relayAllowWritePasteboard: Bool {
        get {
            stateLock.lock()
            defer { stateLock.unlock() }
            return _relayAllowWritePasteboard
        }
        set {
            stateLock.lock()
            _relayAllowWritePasteboard = newValue
            stateLock.unlock()
        }
    }
    /// 刚连上 / sync 时中转补发的密文，补发结束后统一判断、应用
    private var relayReplayBuffer: [Data] = []
    /// 主 App 在前台 / 键盘开着：想要中转长连接（断了就退避重连）
    private var foregroundRelayWanted = false
    private var foregroundRelayConnecting = false
    private var foregroundRelayAttempts = 0

    private init() {
        // 先按设置定好剪贴板保留时长：本进程第一次往剪贴板记录里加东西前就要生效，
        // 否则会按默认 1 天清理，选了「一直保留」的旧记录会被误删
        ClipboardStore.shared.setKeep(SharedSettings.shared.clipboardKeep)
        restorePersistedOutboxOnLaunch()
        refreshInitialStatus()
        SharedSettings.shared.registerClipProcessDeviceId(isExtension: Self.isExtension)
        relay.onDisconnected = { [weak self] in
            self?.scheduleForegroundRelayReconnect()
        }
        relay.onFilesChanged = { [weak self] in
            guard let self, !Self.isExtension else { return }
            self.stateLock.lock()
            let inForeground = self.foregroundRelayWanted
            self.stateLock.unlock()
            guard inForeground else { return }
            self.onCloudFilesChanged?()
        }
        relay.onPinsChanged = { [weak self] in self?.onPinsNotice?() }
        relay.onXferNotice = { [weak self] xid in
            guard let self, !Self.isExtension else { return }
            self.stateLock.lock()
            let inForeground = self.foregroundRelayWanted
            self.stateLock.unlock()
            guard inForeground else { return }
            self.onCloudXferNotice?(xid)
        }
        relay.onConnected = { [weak self] in
            guard let self, !Self.isExtension else { return }
            self.stateLock.lock()
            let inForeground = self.foregroundRelayWanted
            self.stateLock.unlock()
            guard inForeground else { return }
            self.onRelayConnected?()
        }
        relay.onMessage = { [weak self] sealed, replay in
            guard let self else { return }
            if replay {
                self.stateLock.lock()
                self.relayReplayBuffer.append(sealed)
                self.stateLock.unlock()
                return
            }
            // 主 App 前台长连接实时收到的
            Task.detached(priority: .utility) { [weak self] in
                guard let self, let keys = self.keys() else { return }
                let msgs = self.decodeRelayClips([sealed], keys: keys, replay: false)
                guard !msgs.isEmpty else { return }
                let n = await self.applyRemoteClips(msgs, via: "云中转", defaultPeerName: "电脑", allowWritePasteboard: self.relayAllowWritePasteboard)
                if n > 0 { self.updateStatus("已收到新内容（云中转）") }
            }
        }
    }

    // MARK: 中继（规格 A3 & B1：仅当同步总开关开启且主同步是 Cloudflare 或自建中继时生效）

    var relayBase: String? {
        let s = SharedSettings.shared
        guard s.featureSyncEnabled else { return nil }
        // 两种中继各存各的地址，只连当前选的那个
        switch s.syncMethod {
        case .cloudflare: return RelayClient.normalize(s.clipRelayUrl)
        case .selfhosted: return RelayClient.normalize(s.selfHostedRelayUrl)
        case .webdav, .onedrive, .lan: return nil
        }
    }

    var isRelayConnected: Bool { relay.isConnected }

    /// 关闭「同步」总开关时立刻断开一切连接与轮询（配置保留，重开即恢复）
    func onFeatureSyncDisabled() {
        clearOutbox()
        stateLock.lock()
        foregroundRelayWanted = false
        lastTransport = .none
        pcTooOld = false
        stateLock.unlock()
        relay.close()
        updateStatus("同步已关闭")
    }

    /// 重新打开「同步」总开关时恢复状态并按需重连
    func onFeatureSyncEnabled() {
        refreshInitialStatus()
        if !Self.isExtension {
            onAppBecameActive()
        }
    }

    /// 切换主同步方式后按新方式断开/重连（不删除任何其他方式已填好的配置）
    func onSyncMethodChanged() {
        relay.close()
        if SharedSettings.shared.featureSyncEnabled && SharedSettings.shared.syncMethod.isRelay {
            startForegroundRelay()
        } else {
            stateLock.lock()
            if case .relay = lastTransport { lastTransport = .none }
            stateLock.unlock()
            refreshInitialStatus()
        }
    }

    /// 键盘收起：键盘不能在后台运行，断开中转
    func onKeyboardWillDisappear() {
        stateLock.lock()
        foregroundRelayWanted = false
        stateLock.unlock()
        relay.close()
    }

    /// 设置里改了中转地址：断开，（主 App 前台 / 键盘开着时）按新地址重连
    func onRelayConfigChanged() {
        relay.close()
        startForegroundRelay()
    }

    /// 主 App 回到前台：保持一条中转长连接，实时收发；退到后台断开（与 FileTransferManager 的前台长连接同一生命周期）
    func onAppBecameActive() {
        guard !Self.isExtension else { return }
        stateLock.lock()
        foregroundRelayWanted = true
        foregroundRelayAttempts = 0
        stateLock.unlock()
        startForegroundRelay()
    }

    func onAppEnteredBackground() {
        guard !Self.isExtension else { return }
        stateLock.lock()
        foregroundRelayWanted = false
        stateLock.unlock()
        relay.close()
    }

    private func startForegroundRelay() {
        Task.detached(priority: .utility) { [weak self] in
            await self?.ensureForegroundRelay()
        }
    }

    private func scheduleForegroundRelayReconnect() {
        stateLock.lock()
        let wanted = foregroundRelayWanted
        foregroundRelayAttempts += 1
        let attempt = foregroundRelayAttempts
        stateLock.unlock()
        guard wanted else { return }
        let delay = min(60.0, 2.0 * pow(2.0, Double(min(attempt - 1, 5))))
        Task.detached(priority: .utility) { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            await self?.ensureForegroundRelay()
        }
    }

    /// 主 App 前台 / 键盘开着：没连着就连上，应用补发的内容；待发箱有东西则顺带补发
    private func ensureForegroundRelay() async {
        stateLock.lock()
        let go = foregroundRelayWanted && !foregroundRelayConnecting && !isSyncing
        if go { foregroundRelayConnecting = true }
        stateLock.unlock()
        guard go else { return }
        defer {
            stateLock.lock()
            foregroundRelayConnecting = false
            stateLock.unlock()
        }
        guard isEnabled, let keys = keys(), relayBase != nil, !relay.isConnected else { return }
        let pending = validPendingForSend()
        let outgoing = pending.map { LanOutgoingClip(id: $0.id, mime: $0.mime, timestampMs: $0.timestampMs, data: $0.data) }
        let r = await relayExchange(keys: keys, outgoing: outgoing, allowWritePasteboard: true, timeout: 8, waitFullConfirm: false)
        guard r.connected else {
            if let pending {
                recordPendingFailure(id: pending.id, nowMs: ClipboardStore.nowMs(), networkKey: nil)
            }
            scheduleForegroundRelayReconnect()
            return
        }
        stateLock.lock()
        foregroundRelayAttempts = 0
        if case .none = lastTransport { lastTransport = .relay }
        if pending == nil {
            outbox.onConnected()
        }
        stateLock.unlock()

        var pushed = false
        var keepBlockingPasteboard = false
        if let pending {
            let remoteNewer = r.superseded || Self.maxRemoteNonQuietTs(r.clips) > pending.timestampMs
            if remoteNewer {
                dropPendingIfMatching(id: pending.id)
            } else {
                switch r.sendState {
                case .confirmed:
                    pushed = true
                    markPendingDelivered(id: pending.id, hash: pending.hash)
                case .pending(let confirmTask):
                    keepBlockingPasteboard = true
                    observeRelayConfirm(task: confirmTask, id: pending.id, hash: pending.hash, networkKey: nil)
                case .failed:
                    keepBlockingPasteboard = true
                    recordPendingFailure(id: pending.id, nowMs: ClipboardStore.nowMs(), networkKey: nil)
                }
            }
        }

        let n = r.clips.isEmpty ? 0 : await applyRemoteClips(
            r.clips,
            via: "云中转",
            defaultPeerName: "电脑",
            allowWritePasteboard: !keepBlockingPasteboard,
            isReplay: true
        )
        if n > 0 {
            updateStatus("已收到新内容（云中转）")
        } else if pushed {
            updateStatus("已经云中转同步")
        } else {
            let cur = statusText
            updateStatus(cur.isEmpty || cur == "待机" ? "已连接云中转" : cur)
        }
    }

    /// 解密中转收到的消息：过期（超过 30 分钟）的忽略；
    /// 补发里的旧内容（ts <= lastTs）不再丢弃，交给 `applyRemoteClips` 按 `RemoteClipApplyPolicy` 只进面板不覆写剪贴板
    private func decodeRelayClips(_ sealed: [Data], keys: ClipSyncKeys, replay: Bool) -> [ClipMessage] {
        _ = replay
        // 主 App 和键盘设备号不同：两个都算「自己」
        let ownIds = SharedSettings.shared.clipOwnDeviceIds
        let nowMs = ClipboardStore.nowMs()
        var out: [ClipMessage] = []
        for data in sealed {
            guard let plain = ClipSyncCrypto.open(key: keys.enc, sealed: data),
                  let m = ClipMessage.decode(plain), m.op == "clip",
                  let from = m.str("from"), !ownIds.contains(from) else { continue }
            let ts = m.long("ts")
            if nowMs - ts > Self.freshWindowMs { continue }
            out.append(m)
        }
        return out
    }

    private func noteClipTs(_ ts: Int64) {
        stateLock.lock()
        if ts > cachedLastClipTs { cachedLastClipTs = ts }
        stateLock.unlock()
        if ts > SharedSettings.shared.clipLastClipTs { SharedSettings.shared.clipLastClipTs = ts }
    }

    private func currentLastClipTs() -> Int64 {
        let persisted = SharedSettings.shared.clipLastClipTs
        stateLock.lock()
        if persisted > cachedLastClipTs { cachedLastClipTs = persisted }
        let latest = cachedLastClipTs
        stateLock.unlock()
        return latest
    }

    private static func maxRemoteNonQuietTs(_ clips: [ClipMessage]) -> Int64 {
        clips.reduce(Int64(0)) { best, msg in
            guard msg.long("quiet") != 1 else { return best }
            return max(best, msg.long("ts"))
        }
    }

    private struct RelayOutcome {
        var connected = false
        var sendState: RelayClient.SendResult = .failed
        /// 收到 "replayed" 后发现已有更新内容，跳过本次发送
        var superseded = false
        /// 补发里比本机剪贴板新的条目（尚未应用）
        var clips: [ClipMessage] = []

        var pushedConfirmed: Bool {
            if case .confirmed = sendState { return true }
            return false
        }

        var isConfirmPending: Bool {
            if case .pending = sendState { return true }
            return false
        }
    }

    /// 与中转交换一次：连上（或在已有连接上发 "sync"）补收各设备的最后一条，确认没有更新的内容后再把本机内容发出去并等 "pong"。
    /// 只解密、不应用（调用方和局域网结果一起处理）。连接保持：主 App 前台 / 键盘开着期间实时收发。
    private func relayExchange(
        keys: ClipSyncKeys,
        outgoing: LanOutgoingClip?,
        allowWritePasteboard: Bool,
        timeout: TimeInterval,
        waitFullConfirm: Bool = false
    ) async -> RelayOutcome {
        guard let base = relayBase else { return RelayOutcome() }
        var sealedOut: Data? = nil
        if let out = outgoing, let fit = Self.fitForRelay(mime: out.mime, data: out.data) {
            let m = ClipMessage.of(
                "clip",
                fields: ["id": out.id, "mime": fit.mime, "ts": out.timestampMs, "from": deviceId, "name": deviceName],
                body: fit.data
            )
            sealedOut = try? ClipSyncCrypto.seal(key: keys.enc, plain: m.encode())
        }

        relayAllowWritePasteboard = allowWritePasteboard
        stateLock.lock()
        relayReplayBuffer.removeAll()
        stateLock.unlock()
        let ok = await relay.connectAndCatchUp(base: base, room: keys.room, dev: deviceId, timeout: timeout)
        stateLock.lock()
        let replayed = relayReplayBuffer
        relayReplayBuffer.removeAll()
        stateLock.unlock()
        guard ok else { return RelayOutcome() }
        let clips = decodeRelayClips(replayed, keys: keys, replay: true)
        var outcome = RelayOutcome(connected: true, clips: clips)
        if let out = outgoing {
            // 补发前先检查收完的内容和本机最新时间：已有更新内容就丢弃旧待发
            if Self.maxRemoteNonQuietTs(clips) > out.timestampMs || currentLastClipTs() > out.timestampMs {
                outcome.superseded = true
            } else if let sealedOut {
                let waitLimit: TimeInterval? = waitFullConfirm ? nil : timeout
                outcome.sendState = await relay.sendAndConfirm(sealedOut, waitLimit: waitLimit)
            }
        }
        return outcome
    }

    /// 云中转单条上限约 1 MB：大图（多半是截图）压成 JPEG 再发，压不下去就不走中转
    private static func fitForRelay(mime: String, data: Data) -> (mime: String, data: Data)? {
        let limit = RelayClient.maxMessageBytes - 4096
        if data.count <= limit { return (mime, data) }
        #if canImport(UIKit)
        guard mime.hasPrefix("image/"), let img = UIImage(data: data) else { return nil }
        for (side, quality) in [(2400.0, 0.82), (1800.0, 0.75), (1280.0, 0.7)] {
            let px = CGSize(width: img.size.width * img.scale, height: img.size.height * img.scale)
            let k = min(1, side / max(px.width, px.height, 1))
            let size = CGSize(width: max(1, (px.width * k).rounded()), height: max(1, (px.height * k).rounded()))
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            format.opaque = true
            let jpeg = UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: quality) { _ in
                img.draw(in: CGRect(origin: .zero, size: size))
            }
            if jpeg.count <= limit { return ("image/jpeg", jpeg) }
        }
        #endif
        return nil
    }

    // MARK: 公开状态与配对 API

    var isEnabled: Bool {
        SharedSettings.shared.featureSyncEnabled
            && SharedSettings.shared.clipboardListening
            && SharedSettings.shared.clipSyncEnabled
    }

    func setEnabled(_ on: Bool) {
        SharedSettings.shared.clipSyncEnabled = on
        if !on {
            clearOutbox()
            stateLock.lock()
            lastTransport = .none
            pcTooOld = false
            stateLock.unlock()
            updateStatus("未开启")
        } else {
            refreshInitialStatus()
        }
    }

    var isPaired: Bool {
        keys() != nil
    }

    func fingerprint() -> String? {
        keys()?.fingerprint
    }

    func pairingCode() -> String? {
        guard let secret = PairingKeychain.shared.loadPairingSecret() else { return nil }
        return PairingCode.format(secret)
    }

    /// 完整配对信息：仅在当前主同步为 Cloudflare 且中转地址有效时拼接 `配对码@中转地址`，否则只有配对码
    func syncInviteText() -> String? {
        guard let code = pairingCode() else { return nil }
        return SyncInvite.format(code: code, relay: relayBase.map(CloudStoreAccess.httpsBase(fromRelayBase:)))
    }

    /// 复制配对信息等敏感内容到系统剪贴板：自动过期，不进入 Ifboard 历史与同步。
    /// 不设 localOnly：配对信息本来就是拿到另一台设备上粘贴的，同一 Apple ID 的 iPad / Mac 要能经「通用剪贴板」收到
    /// （以前设了 localOnly，iPad 上粘贴拿到的是通用剪贴板里早先的别的内容）。
    static func copySensitiveToPasteboard(_ text: String, expireAfter seconds: TimeInterval = 120) {
        #if canImport(UIKit)
        let options: [UIPasteboard.OptionsKey: Any] = [
            .expirationDate: Date().addingTimeInterval(seconds),
        ]
        UIPasteboard.general.setItems([["public.utf8-plain-text": text]], options: options)
        ClipSyncManager.shared.noteSelfPasteboardWrite()
        #endif
    }

    @discardableResult
    func generatePairing() -> String {
        var secret = PairingCode.generate()
        let formatted = PairingCode.format(secret)
        applyPairingSecret(secret)
        secret.resetBytes(in: 0..<secret.count)
        return formatted
    }

    /// 输入另一台设备上的配对码或配对信息（`配对码@中转地址`）；成功返回钥匙指纹与是否一并写入了中转地址，格式不对返回 nil
    @discardableResult
    func setPairingInvite(_ input: String) -> (fingerprint: String, relaySaved: Bool)? {
        guard let parsed = SyncInvite.parse(input),
              var secret = PairingCode.parse(parsed.code) else {
            return nil
        }
        applyPairingSecret(secret)
        secret.resetBytes(in: 0..<secret.count)
        var relaySaved = false
        if let relay = parsed.relay, !relay.isEmpty {
            SharedSettings.shared.selectRelay(relay)
            SettingsBridge.shared.sync()
            onRelayConfigChanged()
            relaySaved = true
        }
        guard let fp = keys()?.fingerprint else { return nil }
        return (fp, relaySaved)
    }

    /// 输入另一台设备上的配对码（也兼容 `配对码@中转地址`）；成功返回钥匙指纹，格式不对返回 nil
    @discardableResult
    func setPairingCode(_ input: String) -> String? {
        setPairingInvite(input)?.fingerprint
    }

    func clearPairing() {
        PairingKeychain.shared.deletePairingSecret()
        clearOutbox()
        stateLock.lock()
        cachedKeys = nil
        lastTransport = .none
        pcTooOld = false
        stateLock.unlock()
        relay.close() // 房间号随配对码变化，解锁后关闭避免锁序交叉
        SharedSettings.shared.clipSyncLastPcAddr = nil
        SharedSettings.shared.clipSyncCachedPeerAddrs = []
        SharedSettings.shared.clipSyncDavEtags = [:]
        refreshInitialStatus()
    }

    private func applyPairingSecret(_ secret: Data) {
        _ = PairingKeychain.shared.savePairingSecret(secret)
        clearOutbox()
        stateLock.lock()
        cachedKeys = nil
        lastTransport = .none
        pcTooOld = false
        stateLock.unlock()
        relay.close() // 房间号随配对码变化，解锁后关闭避免锁序交叉
        SharedSettings.shared.clipSyncLastPcAddr = nil
        SharedSettings.shared.clipSyncCachedPeerAddrs = []
        SharedSettings.shared.clipSyncDavEtags = [:]
        SharedSettings.shared.clipSyncLastPcClipId = ""
        refreshInitialStatus()
    }

    /// 状态面板磁贴显示的简短状态（严格对齐安卓 `ClipSync.shortState()` 文案）
    func shortState() -> String {
        guard isEnabled else { return "未开启" }
        guard keys() != nil else { return "未配对" }
        stateLock.lock()
        let tooOld = pcTooOld
        let transport = lastTransport
        stateLock.unlock()
        if tooOld { return "电脑需升级" }
        switch transport {
        case .lan: return "已连电脑"
        case .oneDrive: return "OneDrive"
        case .webDav: return "WebDAV"
        case .relay: return SharedSettings.shared.syncMethod.shortName
        case .none: return "待机"
        }
    }

    var webDavCredentials: WebDavCredentials? {
        let s = SharedSettings.shared
        let user = s.webDavUser.trimmingCharacters(in: .whitespacesAndNewlines)
        // 没填用户名就不去查钥匙串（每次查都是一次跨进程调用，收起键盘时会走到这里）
        guard !user.isEmpty else { return nil }
        let pass = PairingKeychain.shared.loadString(for: .webDavPassword) ?? ""
        guard !pass.isEmpty else { return nil }
        return WebDavCredentials(url: s.webDavUrl, user: user, password: pass, dir: s.webDavDir)
    }

    var deviceId: String {
        SharedSettings.shared.clipSyncDeviceId
    }

    var deviceName: String {
        if let raw = SharedSettings.shared.clipSyncPeersJSON,
           let data = raw.data(using: .utf8),
           let selfPeer = FileTransferProtocol.parsePeersJSON(data).first(where: { $0.id == deviceId }),
           !selfPeer.name.isEmpty {
            return selfPeer.name
        }
        return rawSystemDeviceName
    }

    var rawSystemDeviceName: String {
        #if canImport(UIKit)
        let name = UIDevice.current.name.trimmingCharacters(in: .whitespacesAndNewlines)
        return name.isEmpty ? "iPhone" : name
        #else
        return "iPhone"
        #endif
    }

    /// 供文件互传模块复用已派生的 v3 密钥
    func currentKeys() -> ClipSyncKeys? {
        keys()
    }

    /// 供主 App 文件传输长连接收到 `clip` 时复用剪贴板去重与应用逻辑
    func applyIncomingLanClips(
        _ messages: [ClipMessage],
        defaultPeerName: String,
        allowWritePasteboard: Bool
    ) async -> Int {
        await applyRemoteClips(
            messages,
            via: "局域网",
            defaultPeerName: defaultPeerName,
            allowWritePasteboard: allowWritePasteboard
        )
    }

    /// 供文件传输模块复用局域网目标地址收集（手动地址 → 上次成功地址 → 缓存 peer → WebDAV peer-*.dat → Bonjour）
    func collectLanTargets(
        keys: ClipSyncKeys,
        refreshWebDavPeers: Bool = true,
        timeout: TimeInterval = 3.0
    ) async -> (targets: [LanClipClient.Target], permissionDeniedDetail: String?) {
        var targets: [LanClipClient.Target] = []
        var seenKeys = Set<String>()

        func appendUnique(_ t: LanClipClient.Target) {
            if seenKeys.insert(t.cacheKey).inserted {
                targets.append(t)
            }
        }

        if let manual = LanClipClient.parseHostPort(SharedSettings.shared.clipSyncManualPcAddr) {
            appendUnique(.hostPort(host: manual.host, port: manual.port))
        }
        if let last = SharedSettings.shared.clipSyncLastPcAddr,
           let parsed = LanClipClient.parseHostPort(last) {
            appendUnique(.hostPort(host: parsed.host, port: parsed.port))
        }
        for cached in SharedSettings.shared.clipSyncCachedPeerAddrs {
            if let parsed = LanClipClient.parseHostPort(cached) {
                appendUnique(.hostPort(host: parsed.host, port: parsed.port))
            }
        }

        if refreshWebDavPeers, let creds = webDavCredentials {
            let fetchRes = await fetchWebDavPeerRecords(creds: creds, keys: keys, timeout: max(2.5, min(timeout, 4.0)))
            if fetchRes.errorMessage == nil {
                SharedSettings.shared.clipSyncLastPeerFetchMs = ClipboardStore.nowMs()
            }
            var addrsToCache: [String] = []
            for rec in fetchRes.records {
                for ip in rec.ips {
                    let formatted = LanAddressUtils.formatHostPort(host: ip, port: rec.port)
                    addrsToCache.append(formatted)
                    appendUnique(.hostPort(host: ip, port: rec.port))
                }
            }
            if !addrsToCache.isEmpty {
                SharedSettings.shared.clipSyncCachedPeerAddrs = addrsToCache
            }
        }

        let bonjourReport = await LanClipClient.browseBonjourDetailed(timeout: min(1.2, max(0.6, timeout * 0.35)))
        if bonjourReport.permissionDenied {
            return (targets, bonjourReport.waitingReason ?? bonjourReport.browserStateDescription)
        }
        for ep in bonjourReport.endpoints {
            appendUnique(.bonjour(ep))
        }
        return (targets, nil)
    }

    /// 兜底：连不上电脑且未登录 OneDrive 时，若已配置 WebDAV 且文件总大小 ≤ 20 MiB，按安卓 `fallbackDav` 以带 `file` 字段的 `clip` 打包上传
    func sendFilesViaWebDavFallback(
        files: [(url: URL, name: String, mime: String)],
        timeout: TimeInterval = 30.0
    ) async -> (ok: Int, message: String) {
        guard let keys = keys() else {
            return (0, "需要先设置配对码")
        }
        guard let creds = webDavCredentials else {
            return (0, "没找到电脑：请确认手机和电脑在同一局域网，或登录 OneDrive 跨网络发送")
        }

        var loaded: [(name: String, mime: String, data: Data)] = []
        var total: Int64 = 0
        for item in files {
            do {
                let attrs = try FileManager.default.attributesOfItem(atPath: item.url.path)
                let fsize = (attrs[.size] as? NSNumber)?.int64Value ?? 0
                if total + fsize > FileTransferProtocol.davFallbackMaxTotalBytes {
                    return (0, "没找到电脑，文件合计超过 20 MB，无法经 WebDAV 中转：请连同一局域网或登录 OneDrive")
                }
                let data = try Data(contentsOf: item.url)
                if total + Int64(data.count) > FileTransferProtocol.davFallbackMaxTotalBytes {
                    return (0, "没找到电脑，文件合计超过 20 MB，无法经 WebDAV 中转：请连同一局域网或登录 OneDrive")
                }
                total += Int64(data.count)
                loaded.append((FileTransferProtocol.safeFileName(item.name), item.mime, data))
            } catch {
                return (0, "无法读取文件：\(item.name)")
            }
        }

        let nowMs = ClipboardStore.nowMs()
        let clipMessages: [ClipMessage] = loaded.map { rec in
            let id = ClipSyncCrypto.hexLower(ClipSyncCrypto.randomBytes(8))
            rememberSeen(id)
            return ClipMessage.of(
                "clip",
                fields: [
                    "id": id,
                    "mime": rec.mime,
                    "ts": nowMs,
                    "from": deviceId,
                    "name": deviceName,
                    "file": rec.name,
                ],
                body: rec.data
            )
        }
        let batchMsg = ClipMessage.of(
            "batch",
            fields: ["ts": nowMs, "from": deviceId, "n": clipMessages.count],
            body: ClipMessage.encodeBatch(clipMessages)
        )
        guard let sealed = try? ClipSyncCrypto.seal(key: keys.enc, plain: batchMsg.encode()) else {
            return (0, "加密失败")
        }
        let dav = WebDavClient(creds: creds, timeout: timeout)
        do {
            try await dav.putClipWithFallback(fileName: "clip-\(deviceId).dat", data: sealed)
            return (loaded.count, "没找到电脑，已经 WebDAV 中转 \(loaded.count) 个文件（电脑会存到「下载\\Ifboard」）")
        } catch {
            return (0, "WebDAV 上传失败：\(error.localizedDescription)")
        }
    }

    // MARK: 触发入口（键盘弹出 / 主 App 前台 / 手动同步）

    /// 键盘 `viewWillAppear` 时调用：
    /// 1. 有完全访问且开启本地剪贴板记录时，先读一次 `UIPasteboard.general` 收入本地历史；
    /// 2. 若开启同步且已配对，异步执行一次带超时的双向同步（先拉取电脑/云端，再推送本机新内容）；
    /// 3. 键盘开着期间保持中转长连接，实时收到电脑/安卓复制的内容；收起时断开。
    func onKeyboardWillAppear(hasFullAccess: Bool) {
        let syncing = hasFullAccess && isEnabled && keys() != nil
        stateLock.lock()
        foregroundRelayWanted = syncing
        foregroundRelayAttempts = 0
        stateLock.unlock()
        runKeyboardSync(hasFullAccess: hasFullAccess, minGap: Self.keyboardSyncMinGapSec)
    }

    /// 键盘开着时每秒调用：只做内存判断，绝不枚举网络或读盘。
    /// 系统剪贴板 changeCount 变化或待发箱到重试时间时触发同步。
    func pollLocalPasteboard(hasFullAccess: Bool) {
        guard hasFullAccess, isEnabled else { return }
        #if canImport(UIKit)
        let cc = UIPasteboard.general.changeCount
        let nowMs = ClipboardStore.nowMs()
        stateLock.lock()
        let busy = isSyncing
        let changed = cc != lastPasteboardChangeCount
        let waitingConfirm = inFlightRelayConfirmId != nil && inFlightRelayConfirmId == outbox.pending?.id
        let retryDue: Bool
        let droppedPending: Bool
        if !busy && !changed && !waitingConfirm {
            let hadPending = outbox.pending != nil
            retryDue = outbox.shouldAutoRetryPending(
                nowMs: nowMs,
                latestClipTs: cachedLastClipTs,
                freshWindowMs: Self.freshWindowMs
            )
            droppedPending = hadPending && outbox.pending == nil
        } else {
            retryDue = false
            droppedPending = false
        }
        stateLock.unlock()
        if droppedPending {
            Self.pasteboardQueue.async { [weak self] in
                self?.clearPersistedOutboxIfEmpty()
            }
        }
        guard !busy && (changed || retryDue) else { return }
        runKeyboardSync(hasFullAccess: hasFullAccess, minGap: 0)
        #endif
    }

    /// 读本机剪贴板（变了才读），开启同步时把新内容发出去。正在同步时先不读，留给下一次（不会丢）。
    private func runKeyboardSync(hasFullAccess: Bool, minGap: TimeInterval) {
        guard hasFullAccess, isEnabled, keys() != nil else {
            if hasFullAccess {
                Self.pasteboardQueue.async { _ = self.captureSystemPasteboardIfChanged(allowed: true) }
            }
            if hasFullAccess && isEnabled { updateStatus("未配对（请在主 App 或剪贴板面板输入配对码）") }
            return
        }
        stateLock.lock()
        let now = Date()
        if isSyncing || now.timeIntervalSince(lastSyncStartDate) < minGap {
            stateLock.unlock()
            return
        }
        isSyncing = true
        lastSyncStartDate = now
        stateLock.unlock()

        Task.detached(priority: .utility) { [weak self] in
            guard let self else { return }
            let snapshot: LocalSnapshot? = await withCheckedContinuation { cont in
                Self.pasteboardQueue.async {
                    cont.resume(returning: self.captureSystemPasteboardIfChanged(allowed: hasFullAccess))
                }
            }
            await self.performSync(
                localSnapshot: snapshot,
                allowWritePasteboard: hasFullAccess,
                timeout: 3.0,
                force: false
            )
            self.finishSyncFlag()
        }
    }

    /// 主 App 进入前台或用户点「立即同步」时调用
    @discardableResult
    func syncNow(readPasteboard: Bool = true, timeout: TimeInterval = 5.0) async -> String {
        let snapshot: LocalSnapshot?
        if readPasteboard {
            snapshot = await MainActor.run {
                self.captureSystemPasteboard(forceRead: false)
            }
        } else {
            snapshot = nil
        }

        guard isEnabled else {
            updateStatus("未开启")
            return "剪贴板同步未开启"
        }
        guard keys() != nil else {
            updateStatus("需要先设置配对码")
            return "请先生成或输入配对码"
        }

        stateLock.lock()
        if isSyncing {
            stateLock.unlock()
            return statusText
        }
        isSyncing = true
        lastSyncStartDate = Date()
        stateLock.unlock()

        defer { finishSyncFlag() }

        await performSync(
            localSnapshot: snapshot,
            allowWritePasteboard: true,
            timeout: timeout,
            force: true
        )
        return statusText
    }

    // MARK: 手动动作（控制中心按钮、快捷指令、主 App 里的按钮）

    enum ManualAction: String, CaseIterable {
        case sync

        var title: String { "同步剪贴板" }
        var runningTitle: String { "正在同步剪贴板…" }
        var systemImage: String { "arrow.triangle.2.circlepath" }
    }

    struct ManualResult: Equatable {
        let ok: Bool
        let title: String
        var preview: String? = nil
        var detail: String? = nil
    }

    /// 用户亲手点的：刚复制过还没发的就发出去，否则取回其他设备最新的一条放进剪贴板
    func runManual(_ action: ManualAction) async -> ManualResult {
        guard SharedSettings.shared.featureSyncEnabled else {
            return ManualResult(ok: false, title: "同步没开", detail: "到「同步与传输」里打开「启用同步」。")
        }
        guard keys() != nil else {
            return ManualResult(ok: false, title: "还没有配对", detail: "到「同步与传输」里填好配对码，再试一次。")
        }
        guard isEnabled else {
            return ManualResult(ok: false, title: "剪贴板同步没开", detail: "到「同步与传输 → 当前方式设置与配对信息」里打开。")
        }
        guard await acquireSync(timeout: 8) else {
            return ManualResult(ok: false, title: "正在同步", detail: "稍等几秒再试。")
        }
        defer { finishSyncFlag() }
        // 只有刚复制、还没发过的才发；没有新内容但待发箱里有时，先补发待发箱
        let snapshot = await MainActor.run { self.captureSystemPasteboard(forceRead: false) }
        if let snapshot, snapshot.hash != SharedSettings.shared.clipSyncLastPushedHash {
            return await push(snapshot)
        }
        if let pending = validPendingForSend() {
            return await pushPending(pending)
        }
        return await manualDownload()
    }

    /// 等正在做的同步结束，再占住
    private func acquireSync(timeout: TimeInterval) async -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            stateLock.lock()
            if !isSyncing {
                isSyncing = true
                lastSyncStartDate = Date()
                stateLock.unlock()
                return true
            }
            stateLock.unlock()
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        return false
    }

    private func push(_ snapshot: LocalSnapshot) async -> ManualResult {
        let pushed = await performSync(
            localSnapshot: snapshot,
            allowWritePasteboard: false,
            timeout: 6,
            force: true,
            resend: true,
            waitFullRelayConfirm: true
        )
        let preview = Self.preview(mime: snapshot.mime, data: snapshot.data)
        return pushed
            ? ManualResult(ok: true, title: "已同步", preview: preview, detail: "其他设备现在就能粘贴。")
            : ManualResult(ok: false, title: "没能同步", preview: preview, detail: statusText)
    }

    private func pushPending(_ pending: PendingOutgoingClip) async -> ManualResult {
        let pushed = await performSync(
            localSnapshot: nil,
            allowWritePasteboard: true,
            timeout: 6,
            force: true,
            resend: false,
            waitFullRelayConfirm: true
        )
        let preview = Self.preview(mime: pending.mime, data: pending.data)
        if pushed {
            return ManualResult(ok: true, title: "已同步", preview: preview, detail: "其他设备现在就能粘贴。")
        }
        stateLock.lock()
        let stillPending = outbox.pending?.id == pending.id
        stateLock.unlock()
        if !stillPending {
            return ManualResult(ok: true, title: "已同步", detail: statusText)
        }
        return ManualResult(ok: false, title: "没能同步", preview: preview, detail: statusText)
    }

    /// 并行探测已配置的网盘（OneDrive / WebDAV），供手动同步与中转/局域网一起跑
    private func pullConfiguredCloudForManual(keys: ClipSyncKeys, timeout: TimeInterval) async -> (reached: Bool, pulled: Int) {
        let s = SharedSettings.shared
        if (s.syncMethod == .onedrive || s.syncBackup == .onedrive), OneDriveClient.shared.isLoggedIn {
            let n = await pullFromOneDrive(keys: keys, allowWritePasteboard: true, timeout: timeout)
            return (true, n)
        }
        if (s.syncMethod == .webdav || s.syncBackup == .webdav), let creds = webDavCredentials {
            let n = await pullFromWebDav(creds: creds, keys: keys, allowWritePasteboard: true, timeout: timeout)
            return (true, n)
        }
        return (false, 0)
    }

    /// 手动同步拉取：并行探测云中转、局域网与已配置的网盘（OneDrive / WebDAV），
    /// 死连接会在 `connectAndCatchUp` 内自动重连；补发旧内容只进面板，较新内容写入剪贴板
    private func manualDownload() async -> ManualResult {
        guard let keys = keys() else { return ManualResult(ok: false, title: "还没有配对") }
        let lastTsBefore = currentLastClipTs()

        async let relayPart = relayExchange(keys: keys, outgoing: nil, allowWritePasteboard: false, timeout: 5)
        async let lanPart = trySyncViaLan(keys: keys, outgoing: nil, timeout: 5, lastId: nil)
        async let cloudPart = pullConfiguredCloudForManual(keys: keys, timeout: 6)

        let relayResult = await relayPart
        let lanResult = await lanPart
        let cloudResult = await cloudPart

        var reached = relayResult.connected || cloudResult.reached
        var lanClips: [ClipMessage] = []
        if case .connected(let r) = lanResult {
            reached = true
            lanClips = r.receivedClips
        }

        // 先把中转补发与局域网收到的条目按统一策略入库（旧补发只进面板，不覆写剪贴板）
        if !relayResult.clips.isEmpty {
            _ = await applyRemoteClips(relayResult.clips, via: "手动", defaultPeerName: "电脑", allowWritePasteboard: true, isReplay: true)
        }
        if !lanClips.isEmpty {
            _ = await applyRemoteClips(lanClips, via: "手动", defaultPeerName: "电脑", allowWritePasteboard: true, isReplay: false)
        }

        // 挑出比本机同步前更新、且非静默的最新一条用于结果卡片展示（判定与 applyRemoteClips 完全一致）
        let allDirect: [(msg: ClipMessage, isReplay: Bool)] =
            relayResult.clips.map { ($0, true) } + lanClips.map { ($0, false) }
        if let newestEntry = allDirect.filter({
            let m = $0.msg
            return (m.str("file") == nil || m.str("mime")?.hasPrefix("image/") == true)
                && m.long("quiet") != 1
                && !m.body.isEmpty
                && m.long("ts") > lastTsBefore
        }).max(by: { $0.msg.long("ts") < $1.msg.long("ts") }) {
            let newest = newestEntry.msg
            let action = RemoteClipApplyPolicy.decide(
                isScreenshot: newest.str("hist") == "1",
                isReplay: newestEntry.isReplay,
                isQuiet: false,
                clipTs: newest.long("ts"),
                lastClipTs: lastTsBefore,
                nowMs: ClipboardStore.nowMs(),
                freshWindowMs: Self.freshWindowMs,
                screenshotToClipboardEnabled: SharedSettings.shared.clipSyncScreenshotToClipboard,
                allowWritePasteboard: true
            )
            if action == .panelAndPasteboard {
                return Self.received(mime: newest.str("mime") ?? "text/plain", data: newest.body, from: newest.str("name"))
            }
            let source = (newest.str("name") ?? "").isEmpty ? "其他设备" : newest.str("name")!
            return ManualResult(
                ok: true,
                title: "已收入剪贴板面板",
                preview: Self.preview(mime: newest.str("mime") ?? "image/png", data: newest.body),
                detail: "来自 \(source)"
            )
        }

        if cloudResult.pulled > 0,
           let last = ClipboardStore.shared.recentItems().first(where: { !($0.sourceName ?? "").isEmpty }) {
            if last.isImage, let data = ClipboardStore.shared.imageData(for: last) {
                return Self.received(mime: last.mime, data: data, from: last.sourceName)
            } else if !last.isImage {
                let data = Data(last.text.utf8)
                return Self.received(mime: "text/plain", data: data, from: last.sourceName)
            }
        }
        guard reached else {
            return ManualResult(ok: false, title: "连不上其他设备", detail: "看看网络，或者检查同步方式有没有填好。")
        }
        return ManualResult(ok: true, title: "已经是最新的")
    }

    private static func received(mime: String, data: Data, from: String?) -> ManualResult {
        let source = (from ?? "").isEmpty ? "其他设备" : from!
        return ManualResult(ok: true, title: "已放进剪贴板", preview: preview(mime: mime, data: data), detail: "来自 \(source)，切回去就能粘贴。")
    }

    private static func preview(mime: String, data: Data) -> String {
        if mime.hasPrefix("image/") { return "一张图片" }
        let text = String(decoding: data.prefix(1200), as: UTF8.self)
            .split(whereSeparator: \.isNewline).joined(separator: " ")
            .trimmingCharacters(in: .whitespaces)
        return text.count > 120 ? String(text.prefix(120)) + "…" : text
    }

    /// 写系统剪贴板，并记下来，免得又当成本机新复制的发出去
    private func writePasteboard(mime: String, data: Data) async {
        #if canImport(UIKit)
        let hash = ClipSyncCrypto.contentHash(mime: mime, data: data)
        await MainActor.run {
            if mime.hasPrefix("image/") {
                guard let img = UIImage(data: data) else { return }
                UIPasteboard.general.image = img
            } else {
                UIPasteboard.general.string = String(decoding: data, as: UTF8.self)
            }
            SharedSettings.shared.clipSyncLastPushedHash = hash
            self.noteSelfPasteboardWrite()
        }
        #endif
    }

    private func finishSyncFlag() {
        stateLock.lock()
        isSyncing = false
        stateLock.unlock()
    }

    // MARK: 系统剪贴板读取

    /// 键盘里读系统剪贴板的内容一律走这条队列：内容是大图、或来自同一 Apple ID 的另一台设备时，
    /// 读一次可能要一两秒，放在主线程会让刚弹出的键盘卡住
    private static let pasteboardQueue = DispatchQueue(label: "io.github.wlaina.ifboard.pasteboard", qos: .utility)

    /// 仅刷新本机系统剪贴板到历史列表（供打开剪贴板面板时调用）
    /// 本进程自己写了系统剪贴板（例如复制诊断文本）：记下 changeCount，避免下次被当成用户新复制的内容收进历史或同步出去
    func noteSelfPasteboardWrite() {
        #if canImport(UIKit)
        let cc = UIPasteboard.general.changeCount
        stateLock.lock()
        lastPasteboardChangeCount = cc
        stateLock.unlock()
        SharedSettings.shared.clipLastPasteboardChangeCount = cc
        #endif
    }

    /// 打开剪贴板面板时：读入本机新复制的内容，开启同步时顺手发出去（以前只收进历史，导致这条永远不同步）
    func refreshLocalClipboard(hasFullAccess: Bool) {
        runKeyboardSync(hasFullAccess: hasFullAccess, minGap: 0)
    }

    /// 读取 `UIPasteboard.general`：仅在 `changeCount` 变化时读取，减少重复访问
    private func captureSystemPasteboardIfChanged(allowed: Bool) -> LocalSnapshot? {
        guard allowed else { return nil }
        #if canImport(UIKit)
        let pb = UIPasteboard.general
        let cc = pb.changeCount
        stateLock.lock()
        let unchanged = (cc == lastPasteboardChangeCount)
        stateLock.unlock()
        if unchanged { return nil }
        return captureSystemPasteboard(forceRead: false)
        #else
        return nil
        #endif
    }

    private func captureSystemPasteboard(forceRead: Bool) -> LocalSnapshot? {
        #if canImport(UIKit)
        let pb = UIPasteboard.general
        let cc = pb.changeCount
        stateLock.lock()
        let changed = forceRead || (cc != lastPasteboardChangeCount)
        lastPasteboardChangeCount = cc
        stateLock.unlock()
        SharedSettings.shared.clipLastPasteboardChangeCount = cc
        guard changed else { return nil }

        if pb.hasStrings, let text = pb.string, !text.isEmpty {
            let data = Data(text.utf8)
            guard data.count <= Self.maxLanItemBytes else { return nil }
            let hash = ClipSyncCrypto.contentHash(mime: "text/plain", data: data)
            if SharedSettings.shared.clipboardListening {
                ClipboardStore.shared.addText(text)
                notifyHistoryChanged()
            }
            let snap = LocalSnapshot(mime: "text/plain", data: data, hash: hash, text: text)
            if isEnabled && snap.data.count <= ClipSyncOutbox.maxMemoryBytes && snap.hash != SharedSettings.shared.clipSyncLastPushedHash {
                _ = enqueueSnapshot(snap)
            }
            return snap
        }
        // 本来就是 PNG 时直接取原始数据，不必解码再重新压缩一遍
        if pb.hasImages, let png = pb.data(forPasteboardType: "public.png") ?? pb.image?.pngData(), !png.isEmpty {
            guard png.count <= Self.maxLanItemBytes else { return nil }
            let hash = ClipSyncCrypto.contentHash(mime: "image/png", data: png)
            let snap = LocalSnapshot(mime: "image/png", data: png, hash: hash, text: nil)
            if isEnabled && snap.data.count <= ClipSyncOutbox.maxMemoryBytes && snap.hash != SharedSettings.shared.clipSyncLastPushedHash {
                _ = enqueueSnapshot(snap)
            }
            return snap
        }
        return nil
        #else
        return nil
        #endif
    }

    // MARK: 待发箱持久化与状态同步

    private func restorePersistedOutboxOnLaunch() {
        guard isEnabled, SharedSettings.shared.clipboardListening else {
            if SharedSettings.shared.clipSyncPendingOutboxData != nil {
                SharedSettings.shared.clipSyncPendingOutboxData = nil
            }
            return
        }
        guard let raw = SharedSettings.shared.clipSyncPendingOutboxData else { return }
        guard let item = PendingOutgoingClip.decode(raw) else {
            SharedSettings.shared.clipSyncPendingOutboxData = nil
            return
        }
        let nowMs = ClipboardStore.nowMs()
        let latestTs = currentLastClipTs()
        stateLock.lock()
        let restored = outbox.restorePersisted(
            item,
            nowMs: nowMs,
            latestClipTs: latestTs,
            freshWindowMs: Self.freshWindowMs
        )
        stateLock.unlock()
        if restored {
            rememberSeen(item.id)
            addOutgoingHistory(HistoryRecord(id: item.id, mime: item.mime, ts: item.timestampMs, data: item.data))
        } else {
            SharedSettings.shared.clipSyncPendingOutboxData = nil
        }
    }

    private func syncPersistedOutbox(_ pending: PendingOutgoingClip?) {
        guard isEnabled,
              SharedSettings.shared.clipboardListening,
              let pending,
              pending.isPersistableText,
              let encoded = pending.encoded() else {
            if SharedSettings.shared.clipSyncPendingOutboxData != nil {
                SharedSettings.shared.clipSyncPendingOutboxData = nil
            }
            return
        }
        SharedSettings.shared.clipSyncPendingOutboxData = encoded
    }

    private func clearPersistedOutboxIfEmpty() {
        stateLock.lock()
        let isEmpty = outbox.pending == nil
        stateLock.unlock()
        if isEmpty && SharedSettings.shared.clipSyncPendingOutboxData != nil {
            SharedSettings.shared.clipSyncPendingOutboxData = nil
        }
    }

    private func enqueueSnapshot(_ snap: LocalSnapshot) -> (out: LanOutgoingClip, hash: String) {
        let newId = ClipSyncCrypto.hexLower(ClipSyncCrypto.randomBytes(8))
        let ts = ClipboardStore.nowMs()
        stateLock.lock()
        let stored = outbox.enqueue(id: newId, mime: snap.mime, data: snap.data, hash: snap.hash, timestampMs: ts)
        if let stored, inFlightRelayConfirmId != stored.id {
            inFlightRelayConfirmId = nil
        } else if stored == nil {
            inFlightRelayConfirmId = nil
        }
        stateLock.unlock()

        let effectiveId = stored?.id ?? newId
        let effectiveTs = stored?.timestampMs ?? ts
        rememberSeen(effectiveId)
        addOutgoingHistory(HistoryRecord(id: effectiveId, mime: snap.mime, ts: effectiveTs, data: snap.data))
        noteClipTs(effectiveTs)
        syncPersistedOutbox(stored)
        return (LanOutgoingClip(id: effectiveId, mime: snap.mime, timestampMs: effectiveTs, data: snap.data), snap.hash)
    }

    private func validPendingForSend() -> PendingOutgoingClip? {
        let nowMs = ClipboardStore.nowMs()
        let latestTs = currentLastClipTs()
        stateLock.lock()
        let had = outbox.pending != nil
        let item = outbox.pendingForSend(nowMs: nowMs, latestClipTs: latestTs, freshWindowMs: Self.freshWindowMs)
        let dropped = had && item == nil
        if dropped { inFlightRelayConfirmId = nil }
        stateLock.unlock()
        if dropped {
            syncPersistedOutbox(nil)
        }
        return item
    }

    private func markPendingDelivered(id: String, hash: String) {
        stateLock.lock()
        let hadPending = outbox.pending != nil
        let matched = outbox.markDelivered(id: id)
        if inFlightRelayConfirmId == id { inFlightRelayConfirmId = nil }
        let currentPending = outbox.pending
        stateLock.unlock()
        // 若待发箱已换成更新条目，旧条目的送达结果不能覆盖最新 hash，也不能清掉新待发
        if matched || !hadPending {
            SharedSettings.shared.clipSyncLastPushedHash = hash
        }
        syncPersistedOutbox(currentPending)
    }

    private func dropPendingIfMatching(id: String) {
        stateLock.lock()
        let matched = outbox.markDelivered(id: id)
        if inFlightRelayConfirmId == id { inFlightRelayConfirmId = nil }
        let currentPending = outbox.pending
        stateLock.unlock()
        if matched {
            syncPersistedOutbox(currentPending)
        }
    }

    private func recordPendingFailure(id: String, nowMs: Int64, networkKey: String?) {
        stateLock.lock()
        outbox.recordSendFailure(id: id, nowMs: nowMs, networkKey: networkKey)
        if inFlightRelayConfirmId == id { inFlightRelayConfirmId = nil }
        stateLock.unlock()
    }

    private func handleRemoteClipTimestamp(_ ts: Int64) {
        stateLock.lock()
        let dropped = outbox.onRemoteReceived(ts: ts)
        if dropped { inFlightRelayConfirmId = nil }
        let currentPending = outbox.pending
        stateLock.unlock()
        if dropped {
            syncPersistedOutbox(currentPending)
        }
    }

    private func clearOutbox() {
        stateLock.lock()
        outbox.clearAll()
        inFlightRelayConfirmId = nil
        stateLock.unlock()
        SharedSettings.shared.clipSyncPendingOutboxData = nil
        SharedSettings.shared.clipSyncLanFailMs = 0
    }

    /// 键盘总超时较短时，中转发送在返回后继续等完整 "pong" 确认；确认前不清待发箱、不写 lastPushedHash
    private func observeRelayConfirm(task: Task<Bool, Never>, id: String, hash: String, networkKey: String?) {
        stateLock.lock()
        inFlightRelayConfirmId = id
        stateLock.unlock()
        Task.detached(priority: .utility) { [weak self] in
            let ok = await task.value
            guard let self else { return }
            if ok {
                self.markPendingDelivered(id: id, hash: hash)
            } else {
                self.recordPendingFailure(id: id, nowMs: ClipboardStore.nowMs(), networkKey: networkKey)
            }
        }
    }

    // MARK: 核心单次同步流程（先拉取电脑与云端，再推送本机新内容）

    /// 返回本机这次的内容有没有发出去；`resend`：发过的也再发一次
    @discardableResult
    private func performSync(
        localSnapshot: LocalSnapshot?,
        allowWritePasteboard: Bool,
        timeout: TimeInterval,
        force: Bool,
        resend: Bool = false,
        waitFullRelayConfirm: Bool = false
    ) async -> Bool {
        guard let keys = keys() else {
            updateStatus("未配对")
            return false
        }
        var sent = false

        // 有新内容就放进待发箱；没有新内容但待发箱里有，就取出来用同一个 id 和 ts 发
        var pendingOut: LanOutgoingClip? = nil
        var pendingHash: String? = nil
        if let snap = localSnapshot, resend || snap.hash != SharedSettings.shared.clipSyncLastPushedHash {
            let enqueued = enqueueSnapshot(snap)
            pendingOut = enqueued.out
            pendingHash = enqueued.hash
        } else if let pending = validPendingForSend() {
            pendingOut = LanOutgoingClip(id: pending.id, mime: pending.mime, timestampMs: pending.timestampMs, data: pending.data)
            pendingHash = pending.hash
            rememberSeen(pending.id)
            addOutgoingHistory(HistoryRecord(id: pending.id, mime: pending.mime, ts: pending.timestampMs, data: pending.data))
        }

        // 在后台检查网络接口：换网自动清零退避，纯移动数据跳过局域网
        let interfaces = LocalNetworkInterfaceReader.activeIPv4Interfaces()
        let net = ClipSyncOutbox.networkSnapshot(from: interfaces)
        let nowMs = ClipboardStore.nowMs()
        stateLock.lock()
        _ = outbox.noteNetwork(networkKey: net.networkKey)
        let shouldTryLan = outbox.shouldAttemptLan(
            nowMs: nowMs,
            force: force,
            networkKey: net.networkKey,
            hasLanInterface: net.hasLan
        )
        stateLock.unlock()

        // 0. 云中转（设置了地址时）与局域网并行：两路都先收完远端内容再决定是否推送；发送用同一个 id，各设备按 id 去重
        let relayOut = pendingOut
        let relayTimeout = Self.isExtension ? min(timeout, 2.5) : min(timeout, 4.0)
        let relayTask = Task { [keys] in
            await self.relayExchange(
                keys: keys,
                outgoing: relayOut,
                allowWritePasteboard: allowWritePasteboard,
                timeout: relayTimeout,
                waitFullConfirm: waitFullRelayConfirm
            )
        }

        // 1. 局域网直连（缓存地址 / 手动地址 / 已缓存 peer → WebDAV peer-*.dat → Bonjour）
        let lanOutcome: LanOutcome = shouldTryLan
            ? await trySyncViaLan(keys: keys, outgoing: pendingOut, timeout: timeout)
            : .unreachable

        let relayResult = await relayTask.value
        if shouldTryLan {
            switch lanOutcome {
            case .connected:
                stateLock.lock()
                outbox.recordLanResult(connected: true, nowMs: ClipboardStore.nowMs(), networkKey: net.networkKey)
                stateLock.unlock()
            case .unreachable, .permissionDenied:
                stateLock.lock()
                outbox.recordLanResult(connected: false, nowMs: ClipboardStore.nowMs(), networkKey: net.networkKey)
                stateLock.unlock()
            default:
                break
            }
        }

        // 先判断远端是否发来了比待发更新的内容：更新则放弃旧待发，让远端新内容能写进剪贴板
        if let out = pendingOut {
            var lanSuperseded = false
            if case .connected(let lanRes) = lanOutcome {
                lanSuperseded = lanRes.supersededOutgoing || Self.maxRemoteNonQuietTs(lanRes.receivedClips) > out.timestampMs
            }
            let relaySuperseded = relayResult.superseded || Self.maxRemoteNonQuietTs(relayResult.clips) > out.timestampMs
            if relaySuperseded || lanSuperseded {
                dropPendingIfMatching(id: out.id)
                pendingOut = nil
                pendingHash = nil
            }
        }

        if !relayResult.clips.isEmpty {
            _ = await applyRemoteClips(
                relayResult.clips,
                via: "云中转",
                defaultPeerName: "电脑",
                allowWritePasteboard: allowWritePasteboard && pendingOut == nil,
                isReplay: true
            )
        }

        var relayConfirmPending = false
        if let out = pendingOut, let hash = pendingHash {
            switch relayResult.sendState {
            case .confirmed:
                sent = true
                markPendingDelivered(id: out.id, hash: hash)
                pendingOut = nil // 已经由中转送达：网盘不再重复推送
                pendingHash = nil
            case .pending(let confirmTask):
                relayConfirmPending = true
                observeRelayConfirm(task: confirmTask, id: out.id, hash: hash, networkKey: net.networkKey)
            case .failed:
                break
            }
        }

        switch lanOutcome {
        case .pcTooOld:
            stateLock.lock()
            pcTooOld = true
            lastTransport = .none
            stateLock.unlock()
            if !sent, !relayConfirmPending, let out = pendingOut {
                recordPendingFailure(id: out.id, nowMs: ClipboardStore.nowMs(), networkKey: net.networkKey)
            }
            updateStatus("电脑端 Ifboard 版本太旧，请升级到 1.3.7 或更新")
            return sent

        case .permissionDenied(let detail):
            await MainActor.run {
                LocalNetworkPermissionChecker.shared.markDeniedIfNeeded(detail)
            }
            // 本地网络权限被拒时不要白耗其余局域网重试，直接回退云端通道

        case .connected(let result):
            stateLock.lock()
            pcTooOld = false
            lastTransport = .lan(result.peerName)
            stateLock.unlock()

            await MainActor.run {
                LocalNetworkPermissionChecker.shared.markGranted()
            }

            if let addr = result.resolvedAddress, !addr.isEmpty {
                SharedSettings.shared.clipSyncLastPcAddr = addr
            }
            if let pins = result.pins, ClipboardStore.shared.mergePins(pins).changed { notifyHistoryChanged() }
            if result.pushedAcked {
                sent = true
                if let out = pendingOut, let hash = pendingHash {
                    markPendingDelivered(id: out.id, hash: hash)
                    pendingOut = nil
                    pendingHash = nil
                    relayConfirmPending = false
                }
            }

            let appliedCount = await applyRemoteClips(
                result.receivedClips,
                via: "局域网",
                defaultPeerName: result.peerName,
                allowWritePasteboard: allowWritePasteboard && !result.pushedAcked && pendingOut == nil
            )

            if !sent, !relayConfirmPending, let out = pendingOut {
                recordPendingFailure(id: out.id, nowMs: ClipboardStore.nowMs(), networkKey: net.networkKey)
            }

            if result.pushedAcked && appliedCount > 0 {
                updateStatus("已与 \(result.peerName) 双向同步（局域网）")
            } else if result.pushedAcked {
                updateStatus("已同步到 \(result.peerName)（局域网）")
            } else if appliedCount > 0 {
                updateStatus("已收到 \(result.peerName) 的内容（局域网）")
            } else {
                updateStatus("已连接 \(result.peerName)（局域网）")
            }

            // 如果同时配置了 OneDrive 且当前主/备启用了 OneDrive，主动同步时顺手拉一眼跨网设备发来的新条目
            let curMethod = SharedSettings.shared.syncMethod
            let curBackup = SharedSettings.shared.syncBackup
            let allowsOneDrive = (curMethod == .onedrive || curBackup == .onedrive)
            if force && allowsOneDrive && OneDriveClient.shared.isLoggedIn {
                _ = await pullFromOneDrive(keys: keys, allowWritePasteboard: allowWritePasteboard, timeout: timeout)
            }
            return sent

        case .unreachable:
            break
        }

        // 2. 局域网连不上：主同步为中继且中转已连上时就够了
        if relayResult.connected {
            stateLock.lock()
            lastTransport = .relay
            stateLock.unlock()
            if !sent, !relayConfirmPending, let out = pendingOut {
                recordPendingFailure(id: out.id, nowMs: ClipboardStore.nowMs(), networkKey: net.networkKey)
            }
            updateStatus(relayResult.pushedConfirmed ? "已经云中转同步" : "不在电脑的局域网，经云中转同步")
            return sent
        }

        // 3. 按当前主同步方式 + 备用同步方式顺序尝试云端通道（规格 A1 / A3 / A7）
        let method = SharedSettings.shared.syncMethod
        let backup = SharedSettings.shared.syncBackup
        var cloudChannels: [SyncMethod] = []
        if method == .onedrive || method == .webdav {
            cloudChannels.append(method)
        }
        switch backup {
        case .onedrive:
            if !cloudChannels.contains(.onedrive) { cloudChannels.append(.onedrive) }
        case .webdav:
            if !cloudChannels.contains(.webdav) { cloudChannels.append(.webdav) }
        case .none:
            break
        }

        for channel in cloudChannels {
            switch channel {
            case .onedrive:
                guard OneDriveClient.shared.isLoggedIn else { continue }
                let pulled = await pullFromOneDrive(keys: keys, allowWritePasteboard: allowWritePasteboard, timeout: timeout)
                var pushed = false
                if let out = pendingOut, let hash = pendingHash {
                    if currentLastClipTs() > out.timestampMs {
                        dropPendingIfMatching(id: out.id)
                        pendingOut = nil
                        pendingHash = nil
                    } else {
                        pushed = await pushToOneDrive(keys: keys, outgoing: out, timeout: timeout)
                        if pushed {
                            markPendingDelivered(id: out.id, hash: hash)
                            pendingOut = nil
                            pendingHash = nil
                        } else if !relayConfirmPending {
                            recordPendingFailure(id: out.id, nowMs: ClipboardStore.nowMs(), networkKey: net.networkKey)
                        }
                    }
                }
                stateLock.lock()
                lastTransport = .oneDrive
                stateLock.unlock()
                if pushed && pulled > 0 {
                    updateStatus("已通过 OneDrive 双向同步")
                } else if pushed {
                    updateStatus("已通过 OneDrive 同步")
                } else if pulled > 0 {
                    updateStatus("已从 OneDrive 收到新内容")
                } else {
                    updateStatus("不在电脑的局域网，经 OneDrive 同步")
                }
                return sent || pushed

            case .webdav:
                guard let creds = webDavCredentials else { continue }
                await markAwayOnWebDavIfNeeded(creds: creds, keys: keys, timeout: timeout)
                let pulled = await pullFromWebDav(creds: creds, keys: keys, allowWritePasteboard: allowWritePasteboard, timeout: timeout)
                var pushed = false
                if let out = pendingOut, let hash = pendingHash {
                    if currentLastClipTs() > out.timestampMs {
                        dropPendingIfMatching(id: out.id)
                        pendingOut = nil
                        pendingHash = nil
                    } else {
                        pushed = await pushToWebDav(creds: creds, keys: keys, outgoing: out, timeout: timeout)
                        if pushed {
                            markPendingDelivered(id: out.id, hash: hash)
                            pendingOut = nil
                            pendingHash = nil
                        } else if !relayConfirmPending {
                            recordPendingFailure(id: out.id, nowMs: ClipboardStore.nowMs(), networkKey: net.networkKey)
                        }
                    }
                }
                stateLock.lock()
                lastTransport = .webDav
                stateLock.unlock()
                if pushed && pulled > 0 {
                    updateStatus("已通过 WebDAV 双向同步")
                } else if pushed {
                    updateStatus("已通过 WebDAV 同步（未找到电脑）")
                } else if pulled > 0 {
                    updateStatus("已从 WebDAV 收到新内容")
                } else {
                    updateStatus("不在电脑的局域网，经 WebDAV 中转")
                }
                return sent || pushed

            case .cloudflare, .selfhosted, .lan:
                break
            }
        }

        if !sent, !relayConfirmPending, let out = pendingOut {
            recordPendingFailure(id: out.id, nowMs: ClipboardStore.nowMs(), networkKey: net.networkKey)
        }

        stateLock.lock()
        lastTransport = .none
        stateLock.unlock()
        if method == .lan && backup == .none {
            updateStatus("仅局域网模式：未找到同一 Wi-Fi 下的电脑")
        } else {
            updateStatus("未找到电脑（请确认同一网络或检查当前同步配置）")
        }
        return sent
    }

    // MARK: 局域网发现与直连

    private enum LanOutcome {
        case connected(LanSyncResult)
        case pcTooOld
        case permissionDenied(String)
        case unreachable
    }

    private func trySyncViaLan(
        keys: ClipSyncKeys,
        outgoing: LanOutgoingClip?,
        timeout: TimeInterval,
        lastId: String? = nil
    ) async -> LanOutcome {
        let pins = ClipboardStore.shared.pinDoc()
        // 键盘和主 App 均保证单个局域网地址至少有 2.0 秒完整连接预算（主 App 给到 2.5 秒），
        // 绝不被前面 Bonjour 或 WebDAV 拉取消耗掉。
        let connectTimeout = max(2.0, min(timeout, 2.5))
        let stepTimeout = max(2.0, min(timeout, 2.5))
        var tried = Set<String>()

        func attemptTargets(_ targets: [LanClipClient.Target]) async -> LanOutcome? {
            for target in targets {
                let key = target.cacheKey
                guard tried.insert(key).inserted else { continue }
                do {
                    let result = try await LanClipClient.syncOnce(
                        target: target,
                        keys: keys,
                        deviceId: deviceId,
                        deviceName: deviceName,
                        lastPcClipId: lastId ?? SharedSettings.shared.clipSyncLastPcClipId,
                        outgoing: outgoing,
                        pins: pins,
                        connectTimeout: connectTimeout,
                        stepTimeout: stepTimeout
                    )
                    return .connected(result)
                } catch LanClipError.pcTooOld {
                    return .pcTooOld
                } catch LanClipError.permissionDenied(let detail) {
                    return .permissionDenied(detail)
                } catch {
                    continue
                }
            }
            return nil
        }

        // ① 零延迟直连：手动填写地址 → 上次成功缓存地址 → 本地已缓存的 WebDAV peer 地址
        var directTargets: [LanClipClient.Target] = []
        if let manual = LanClipClient.parseHostPort(SharedSettings.shared.clipSyncManualPcAddr) {
            directTargets.append(.hostPort(host: manual.host, port: manual.port))
        }
        if let last = SharedSettings.shared.clipSyncLastPcAddr,
           let parsed = LanClipClient.parseHostPort(last) {
            directTargets.append(.hostPort(host: parsed.host, port: parsed.port))
        }
        for cached in SharedSettings.shared.clipSyncCachedPeerAddrs {
            if let parsed = LanClipClient.parseHostPort(cached) {
                directTargets.append(.hostPort(host: parsed.host, port: parsed.port))
            }
        }
        if let outcome = await attemptTargets(directTargets) {
            return outcome
        }

        // ② 若配置了 WebDAV，优先于 Bonjour 读取 peer-*.dat（Windows 1.3.7 持续发布 peer-*.dat 到 WebDAV）
        if let creds = webDavCredentials {
            let nowMs = ClipboardStore.nowMs()
            let cacheEmpty = SharedSettings.shared.clipSyncCachedPeerAddrs.isEmpty
            if cacheEmpty || nowMs - SharedSettings.shared.clipSyncLastPeerFetchMs >= Self.peerRefreshMs {
                let peerFetchTimeout = max(2.5, min(timeout, 4.0))
                let fetchRes = await fetchWebDavPeerRecords(creds: creds, keys: keys, timeout: peerFetchTimeout)
                if fetchRes.errorMessage == nil {
                    SharedSettings.shared.clipSyncLastPeerFetchMs = nowMs
                }
                var peerTargets: [LanClipClient.Target] = []
                var addrsToCache: [String] = []
                for rec in fetchRes.records {
                    for ip in rec.ips {
                        let formatted = LanAddressUtils.formatHostPort(host: ip, port: rec.port)
                        addrsToCache.append(formatted)
                        peerTargets.append(.hostPort(host: ip, port: rec.port))
                    }
                }
                if !addrsToCache.isEmpty {
                    SharedSettings.shared.clipSyncCachedPeerAddrs = addrsToCache
                }
                if let outcome = await attemptTargets(peerTargets) {
                    return outcome
                }
            }
        }

        // ③ Bonjour / mDNS 发现（兜底支持广播 _ifboard._tcp 的服务端，并能检测本地网络权限）
        let bonjourTimeout = min(1.0, max(0.6, timeout * 0.3))
        let bonjourReport = await LanClipClient.browseBonjourDetailed(timeout: bonjourTimeout)
        if bonjourReport.permissionDenied {
            return .permissionDenied(bonjourReport.waitingReason ?? bonjourReport.browserStateDescription)
        }
        if !bonjourReport.endpoints.isEmpty {
            let bonjourTargets = bonjourReport.endpoints.map { LanClipClient.Target.bonjour($0) }
            if let outcome = await attemptTargets(bonjourTargets) {
                return outcome
            }
        }

        return .unreachable
    }

    /// 读取并解密 WebDAV `_clipboard/peer-*.dat`（同时供局域网直连和诊断页使用）
    func fetchWebDavPeerRecords(
        creds: WebDavCredentials,
        keys: ClipSyncKeys? = nil,
        timeout: TimeInterval
    ) async -> (records: [WebDavPeerRecord], errorMessage: String?) {
        guard let effectiveKeys = keys ?? self.keys() else {
            return ([], "未设置配对码，无法解密 peer-*.dat")
        }
        let dav = WebDavClient(creds: creds, timeout: timeout)
        let files: [String]
        do {
            files = try await dav.list(creds.clipDir)
        } catch {
            return ([], error.localizedDescription)
        }
        let peerFiles = files.filter { $0.hasPrefix("peer-") && !$0.hasSuffix("/") }
        var records: [WebDavPeerRecord] = []
        for name in peerFiles {
            guard let bytes = try? await dav.get("\(creds.clipDir)/\(name)"),
                  let plain = ClipSyncCrypto.open(key: effectiveKeys.enc, sealed: bytes),
                  let msg = ClipMessage.decode(plain),
                  msg.op == "peer" else {
                continue
            }
            let portNum = msg.long("port")
            let port: UInt16 = (portNum >= 1 && portNum <= 65535) ? UInt16(portNum) : LanClipClient.defaultPort
            let ips = (msg.str("ips") ?? "")
                .split(separator: ",")
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            guard !ips.isEmpty else { continue }
            records.append(WebDavPeerRecord(
                id: name,
                fileName: name,
                deviceName: msg.str("name") ?? "电脑",
                deviceId: msg.str("from") ?? "",
                port: port,
                ips: ips,
                timestampMs: msg.long("ts")
            ))
        }
        records.sort { $0.timestampMs > $1.timestampMs }
        return (records, nil)
    }

    // MARK: WebDAV 中转（与安卓 ClipSync.kt & Windows ClipboardSyncService.cs 逐字节兼容）

    private func markAwayOnWebDavIfNeeded(creds: WebDavCredentials, keys: ClipSyncKeys, timeout: TimeInterval) async {
        let nowMs = ClipboardStore.nowMs()
        guard nowMs - SharedSettings.shared.clipSyncLastAwayMarkMs >= Self.awayMarkIntervalMs else { return }
        SharedSettings.shared.clipSyncLastAwayMarkMs = nowMs

        let msg = ClipMessage.of("away", fields: ["ts": nowMs, "from": deviceId])
        guard let sealed = try? ClipSyncCrypto.seal(key: keys.enc, plain: msg.encode()) else { return }
        let dav = WebDavClient(creds: creds, timeout: timeout)
        do {
            try await dav.putClipWithFallback(fileName: "away-\(deviceId).dat", data: sealed)
        } catch {
            SharedSettings.shared.clipSyncLastAwayMarkMs = 0
        }
    }

    private func pullFromWebDav(
        creds: WebDavCredentials,
        keys: ClipSyncKeys,
        allowWritePasteboard: Bool,
        timeout: TimeInterval
    ) async -> Int {
        let dav = WebDavClient(creds: creds, timeout: timeout)
        guard let names = try? await dav.list(creds.clipDir) else { return 0 }
        let minePrefix = "clip-\(deviceId)"
        let nowMs = ClipboardStore.nowMs()
        var etags = SharedSettings.shared.clipSyncDavEtags
        var etagsChanged = false
        var collected: [ClipMessage] = []

        for name in names {
            guard name.hasPrefix("clip-"), !name.hasSuffix("/"), !name.hasPrefix(minePrefix) else { continue }
            let knownEtag = etags[name]
            guard let (bytes, newEtag) = try? await dav.getIfChanged("\(creds.clipDir)/\(name)", etag: knownEtag) else {
                continue
            }
            if let newEtag, newEtag != knownEtag {
                etags[name] = newEtag
                etagsChanged = true
            }
            guard let bytes,
                  let plain = ClipSyncCrypto.open(key: keys.enc, sealed: bytes),
                  let msg = ClipMessage.decode(plain) else {
                continue
            }
            let items: [ClipMessage]
            switch msg.op {
            case "batch":
                items = ClipMessage.decodeBatch(msg.body)
            case "clip":
                items = [msg]
            default:
                items = []
            }
            for item in items {
                guard item.op == "clip" else { continue }
                if nowMs - item.long("ts") > Self.freshWindowMs { continue }
                collected.append(item)
            }
        }

        if etagsChanged {
            SharedSettings.shared.clipSyncDavEtags = etags
        }
        return await applyRemoteClips(collected, via: "WebDAV", defaultPeerName: "电脑", allowWritePasteboard: allowWritePasteboard)
    }

    private func pushToWebDav(
        creds: WebDavCredentials,
        keys: ClipSyncKeys,
        outgoing: LanOutgoingClip,
        timeout: TimeInterval
    ) async -> Bool {
        guard outgoing.data.count <= Self.maxDavItemBytes else { return false }
        let nowMs = ClipboardStore.nowMs()
        let cutoff = nowMs - Self.freshWindowMs

        stateLock.lock()
        var recent = recentOutgoing.filter { $0.id != outgoing.id && $0.ts >= cutoff && $0.data.count <= Self.maxDavItemBytes }
        stateLock.unlock()
        recent.append(HistoryRecord(id: outgoing.id, mime: outgoing.mime, ts: outgoing.timestampMs, data: outgoing.data))
        while recent.count > 1 && recent.reduce(0, { $0 + $1.data.count }) > Self.maxDavItemBytes {
            recent.removeFirst()
        }

        let clipMessages = recent.map { rec in
            ClipMessage.of(
                "clip",
                fields: [
                    "id": rec.id,
                    "mime": rec.mime,
                    "ts": rec.ts,
                    "from": deviceId,
                    "name": deviceName,
                ],
                body: rec.data
            )
        }
        let batchMsg = ClipMessage.of(
            "batch",
            fields: ["ts": nowMs, "from": deviceId, "n": recent.count],
            body: ClipMessage.encodeBatch(clipMessages)
        )
        guard let sealed = try? ClipSyncCrypto.seal(key: keys.enc, plain: batchMsg.encode()) else { return false }

        let dav = WebDavClient(creds: creds, timeout: timeout)
        do {
            try await dav.putClipWithFallback(fileName: "clip-\(deviceId).dat", data: sealed)
            return true
        } catch {
            return false
        }
    }

    // MARK: OneDrive 中转（与安卓 CloudDrive.kt & Windows Cloud.cs 逐字节兼容）

    private static func oneDriveEventName(ts: Int64, from: String, id: String) -> String {
        String(format: "%014lld_%@_%@.ifb", ts, from, id)
    }

    private func pullFromOneDrive(
        keys: ClipSyncKeys,
        allowWritePasteboard: Bool,
        timeout: TimeInterval
    ) async -> Int {
        guard let events = try? await OneDriveClient.shared.list(folder: "ev", timeout: timeout) else {
            return 0
        }
        let me = deviceId
        let nowMs = ClipboardStore.nowMs()
        var seenSet = Set(SharedSettings.shared.clipSyncCloudSeen)
        var seenChanged = false
        var collected: [ClipMessage] = []

        for ev in events.sorted(by: { $0.name < $1.name }) {
            guard !seenSet.contains(ev.name) else { continue }
            guard ev.name.hasSuffix(".ifb") else { continue }
            let stem = String(ev.name.dropLast(4))
            let parts = stem.split(separator: "_")
            guard parts.count == 3, let ts = Int64(parts[0]) else { continue }
            let from = String(parts[1])
            let clipId = String(parts[2])
            if from == me {
                seenSet.insert(ev.name)
                seenChanged = true
                continue
            }
            if isAlreadySeen(clipId) {
                seenSet.insert(ev.name)
                seenChanged = true
                continue
            }
            guard nowMs - ts <= Self.freshWindowMs else {
                seenSet.insert(ev.name)
                seenChanged = true
                continue
            }
            guard ev.size <= Int64(Self.maxLanItemBytes) else { continue }
            guard let bytes = try? await OneDriveClient.shared.download(itemId: ev.id, timeout: timeout) else {
                continue
            }
            guard let plain = ClipSyncCrypto.open(key: keys.enc, sealed: bytes),
                  let msg = ClipMessage.decode(plain) else {
                seenSet.insert(ev.name)
                seenChanged = true
                continue
            }
            // 文件事件留给 FileTransferManager 下载与删除，不在此处吞掉
            if msg.op == "file" {
                continue
            }
            seenSet.insert(ev.name)
            seenChanged = true
            guard msg.op == "clip" else {
                continue
            }
            collected.append(msg)
        }

        // 只保留云端仍存在的事件名
        let liveNames = Set(events.map { $0.name })
        let prunedSeen = seenSet.intersection(liveNames)
        if seenChanged || prunedSeen.count != seenSet.count {
            SharedSettings.shared.clipSyncCloudSeen = Array(prunedSeen)
        }

        // 每小时顺手清理自己 48 小时前的旧事件
        if nowMs - lastCloudCleanupMs > Self.cloudCleanupIntervalMs {
            lastCloudCleanupMs = nowMs
            let cutoff = nowMs - 48 * 3_600_000
            for ev in events {
                guard ev.name.hasSuffix(".ifb") else { continue }
                let parts = String(ev.name.dropLast(4)).split(separator: "_")
                if parts.count == 3, String(parts[1]) == me, let ts = Int64(parts[0]), ts < cutoff {
                    try? await OneDriveClient.shared.delete(itemId: ev.id, timeout: timeout)
                }
            }
        }

        return await applyRemoteClips(collected, via: "OneDrive", defaultPeerName: "电脑", allowWritePasteboard: allowWritePasteboard)
    }

    private func pushToOneDrive(
        keys: ClipSyncKeys,
        outgoing: LanOutgoingClip,
        timeout: TimeInterval
    ) async -> Bool {
        // 小文件直传上限 4 MB（对齐安卓 CloudDrive.upload）
        guard outgoing.data.count <= 3_900_000 else { return false }
        let nowMs = ClipboardStore.nowMs()
        let msg = ClipMessage.of(
            "clip",
            fields: [
                "id": outgoing.id,
                "mime": outgoing.mime,
                "ts": outgoing.timestampMs,
                "from": deviceId,
                "name": deviceName,
            ],
            body: outgoing.data
        )
        guard let sealed = try? ClipSyncCrypto.seal(key: keys.enc, plain: msg.encode()) else { return false }
        let path = "ev/" + Self.oneDriveEventName(ts: nowMs, from: deviceId, id: outgoing.id)
        do {
            try await OneDriveClient.shared.upload(path: path, data: sealed, timeout: timeout)
            return true
        } catch {
            return false
        }
    }

    // MARK: 应用远端收到的剪贴板内容

    private func applyRemoteClips(
        _ messages: [ClipMessage],
        via: String,
        defaultPeerName: String,
        allowWritePasteboard: Bool,
        isReplay: Bool = false
    ) async -> Int {
        var appliedCount = 0
        var latestTextToPasteboard: (text: String, hash: String)? = nil
        var latestImageToPasteboard: (data: Data, hash: String)? = nil
        let nowMs = ClipboardStore.nowMs()
        let lastClipTsBefore = currentLastClipTs()
        let screenshotToClipboard = SharedSettings.shared.clipSyncScreenshotToClipboard

        for msg in messages {
            guard let id = msg.str("id"), !id.isEmpty else { continue }
            let body = msg.body
            guard !body.isEmpty, body.count <= Self.maxLanItemBytes else { continue }
            guard rememberSeen(id) else { continue }
            // 电脑一次复制了好几个文件，这个不是最后一个：收好就行，剪贴板留给最后一个
            let quiet = msg.long("quiet") == 1
            let rawTs = msg.long("ts")
            let ts = rawTs > 0 ? rawTs : nowMs

            let from = msg.str("from")
            if let from, from != deviceId {
                SharedSettings.shared.clipSyncLastPcClipId = id
            }
            let mime = msg.str("mime") ?? "text/plain"
            // 在电脑的文件夹里复制的图片带着文件名，和截图一样收下；别的文件走「传输文件」，不进剪贴板
            if msg.str("file") != nil && !mime.hasPrefix("image/") { continue }

            let isScreenshot = msg.str("hist") == "1"
            let action = RemoteClipApplyPolicy.decide(
                isScreenshot: isScreenshot,
                isReplay: isReplay,
                isQuiet: quiet,
                clipTs: ts,
                lastClipTs: lastClipTsBefore,
                nowMs: nowMs,
                freshWindowMs: Self.freshWindowMs,
                screenshotToClipboardEnabled: screenshotToClipboard,
                allowWritePasteboard: allowWritePasteboard
            )
            if action == .ignore { continue }

            if !quiet && action == .panelAndPasteboard {
                noteClipTs(ts)
                handleRemoteClipTimestamp(ts)
            } else if !quiet && !isScreenshot && ts > lastClipTsBefore {
                noteClipTs(ts)
                handleRemoteClipTimestamp(ts)
            }

            let peerName = msg.str("name") ?? defaultPeerName
            let hash = ClipSyncCrypto.contentHash(mime: mime, data: body)
            let canWritePasteboard = (action == .panelAndPasteboard)

            if mime.hasPrefix("image/") {
                ClipboardStore.shared.addImage(data: body, mime: mime, id: id, timestampMs: ts, sourceName: peerName)
                if canWritePasteboard {
                    latestImageToPasteboard = (body, hash)
                    latestTextToPasteboard = nil
                }
                appliedCount += 1
            } else if !isScreenshot, let text = String(data: body, encoding: .utf8), !text.isEmpty {
                ClipboardStore.shared.addText(text, id: id, timestampMs: ts, sourceName: peerName)
                if canWritePasteboard {
                    latestTextToPasteboard = (text, hash)
                    latestImageToPasteboard = nil
                }
                appliedCount += 1
            }
        }

        if appliedCount > 0 {
            notifyHistoryChanged()
        }

        // 将最新一条远端内容同步写入系统剪贴板，方便直接粘贴，同时记录 hash 避免回环推送。
        // 若待发箱仍留有更新的本机未发内容（未被本次远端条目取代），则只收入历史不覆盖剪贴板。
        stateLock.lock()
        let hasNewerLocalPending = outbox.pending != nil
        stateLock.unlock()
        if allowWritePasteboard && !hasNewerLocalPending {
            #if canImport(UIKit)
            if let latestText = latestTextToPasteboard {
                await MainActor.run {
                    SharedSettings.shared.clipSyncLastPushedHash = latestText.hash
                    UIPasteboard.general.string = latestText.text
                    let cc = UIPasteboard.general.changeCount
                    self.stateLock.lock()
                    self.lastPasteboardChangeCount = cc
                    self.stateLock.unlock()
                    SharedSettings.shared.clipLastPasteboardChangeCount = cc
                }
            } else if let latestImage = latestImageToPasteboard, let img = UIImage(data: latestImage.data) {
                await MainActor.run {
                    SharedSettings.shared.clipSyncLastPushedHash = latestImage.hash
                    UIPasteboard.general.image = img
                    let cc = UIPasteboard.general.changeCount
                    self.stateLock.lock()
                    self.lastPasteboardChangeCount = cc
                    self.stateLock.unlock()
                    SharedSettings.shared.clipLastPasteboardChangeCount = cc
                }
            }
            #endif
        }

        return appliedCount
    }

    // MARK: 内部辅助

    private func keys() -> ClipSyncKeys? {
        stateLock.lock()
        if let cached = cachedKeys {
            stateLock.unlock()
            return cached
        }
        stateLock.unlock()

        guard var secret = PairingKeychain.shared.loadPairingSecret() else { return nil }
        defer { secret.resetBytes(in: 0..<secret.count) }
        guard let derived = try? ClipSyncKeys.fromSecret(secret) else { return nil }
        stateLock.lock()
        cachedKeys = derived
        stateLock.unlock()
        return derived
    }

    private func rememberSeen(_ id: String) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        if seenIds[id] != nil { return false }
        seenIds[id] = ClipboardStore.nowMs()
        if seenIds.count > 256 {
            let sorted = seenIds.sorted { $0.value < $1.value }
            for (k, _) in sorted.prefix(64) {
                seenIds.removeValue(forKey: k)
            }
        }
        return true
    }

    private func isAlreadySeen(_ id: String) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return seenIds[id] != nil
    }

    private func addOutgoingHistory(_ rec: HistoryRecord) {
        stateLock.lock()
        defer { stateLock.unlock() }
        recentOutgoing.removeAll { $0.id == rec.id }
        recentOutgoing.append(rec)
        if recentOutgoing.count > 5 {
            recentOutgoing.removeFirst(recentOutgoing.count - 5)
        }
    }

    private func refreshInitialStatus() {
        if !isEnabled {
            updateStatus("未开启")
        } else if keys() == nil {
            updateStatus("未配对")
        } else {
            updateStatus("待机（弹出键盘或进入主 App 时同步）")
        }
    }

    private func updateStatus(_ text: String) {
        stateLock.lock()
        _statusText = text
        stateLock.unlock()
        DispatchQueue.main.async { [weak self] in
            self?.onStatusChanged?(text)
        }
    }

    private func notifyHistoryChanged() {
        DispatchQueue.main.async { [weak self] in
            self?.onHistoryChanged?()
        }
    }
}
