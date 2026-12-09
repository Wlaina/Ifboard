import CryptoKit
import Foundation
import Network

/// 局域网文件互传双工会话错误
enum LanFileSessionError: Error, LocalizedError {
    case pcTooOld
    case handshakeFailed
    case permissionDenied(String)
    case connectFailed(String)
    case disconnected
    case timeout(String)
    case rejected(String)
    case verifyFailed
    case cancelled
    case oldHubCannotRelay
    case ioFailed(String)

    var errorDescription: String? {
        switch self {
        case .pcTooOld:
            return "电脑端 Ifboard 版本过旧（需 ≥ 1.3.7）"
        case .handshakeFailed:
            return "v3 握手校验失败（请核对配对码指纹）"
        case .permissionDenied(let detail):
            return "本地网络权限被拒（\(detail)）"
        case .connectFailed(let detail):
            return detail
        case .disconnected:
            return "连接已断开"
        case .timeout(let detail):
            return detail
        case .rejected(let why):
            return why
        case .verifyFailed:
            return "对方校验失败，请重新发送"
        case .cancelled:
            return "已取消"
        case .oldHubCannotRelay:
            return "电脑上的 Ifboard 版本太旧，不能转发给其他设备，请先更新电脑端"
        case .ioFailed(let detail):
            return detail
        }
    }
}

/// 局域网接收文件事件（推给 `FileTransferManager` 更新 UI）
struct LanIncomingProgressEvent {
    enum Phase {
        case running
        case done(savedURL: URL, finalName: String)
        case failed(reason: String, resumable: Bool)
    }

    let transferId: String
    let fileName: String
    let peerName: String
    let receivedBytes: Int64
    let totalBytes: Int64
    let bytesPerSecond: Double
    let phase: Phase
}

/// 局域网发送单文件结果
struct LanFileSendOutcome {
    let relayed: Bool
    let targetOnline: Bool
    let remoteFileName: String?
}

/// v3 局域网全双工文件传输长连接：
/// - 严格复用 `IFS3` / `IFC3` / `IFK3` + P-256 ECDH + `SecureChannel` 计数器 nonce；
/// - `hello` 中按 `allowReceiveFiles` 如实声明 `xfer=1`（主 App 前台）或 `xfer=0`（Share Extension 独立直发）；
/// - 发送方流式 512 KiB 读块 + 6 块滑动窗口流控 + 断点续传 + 整文件 SHA-256；
/// - 接收方流式写 `Caches/xfer/<id>.part` + 7 天过期清理 + 断点续传 + 整文件 SHA-256 校验 + 原子移入主 App `Documents/`。
final class LanFileSession {
    let peerId: String
    let peerName: String
    let peerVer: Int
    let resolvedAddress: String?
    let allowReceiveFiles: Bool

    private let connection: DuplexFramedConnection
    private let channel: SecureChannel
    private let sNonce: String
    private let cNonce: String
    private let receivedDir: URL
    private let cacheDir: URL

    private let writeSerializer = FrameWriteSerializer()
    private let stateLock = NSLock()
    private var alive: Bool = true
    private var lastRecvDate: Date = Date()
    private var outgoingWaits: [String: OutgoingWaitState] = [:]
    private var incomingMap: [String: IncomingFileState] = [:]

    private var readerTask: Task<Void, Never>?
    private var keepAliveTask: Task<Void, Never>?

    var onPeersUpdated: (([FileTransferProtocol.Peer], String) -> Void)?
    var onClipReceived: ((ClipMessage, String) -> Void)?
    var onIncomingEvent: ((LanIncomingProgressEvent) -> Void)?
    var onDisconnected: ((String?) -> Void)?

    var isAlive: Bool {
        stateLock.lock()
        let ok = alive
        stateLock.unlock()
        return ok
    }

    private init(
        connection: DuplexFramedConnection,
        channel: SecureChannel,
        sNonce: String,
        cNonce: String,
        peerId: String,
        peerName: String,
        peerVer: Int,
        resolvedAddress: String?,
        allowReceiveFiles: Bool,
        receivedDir: URL,
        cacheDir: URL
    ) {
        self.connection = connection
        self.channel = channel
        self.sNonce = sNonce
        self.cNonce = cNonce
        self.peerId = peerId
        self.peerName = peerName
        self.peerVer = peerVer
        self.resolvedAddress = resolvedAddress
        self.allowReceiveFiles = allowReceiveFiles
        self.receivedDir = receivedDir
        self.cacheDir = cacheDir
    }

    deinit {
        close(sendBye: false)
    }

    // MARK: 建立连接与 v3 握手

    static func connect(
        target: LanClipClient.Target,
        keys: ClipSyncKeys,
        deviceId: String,
        deviceName: String,
        lastPcClipId: String,
        allowReceiveFiles: Bool,
        receivedDir: URL,
        cacheDir: URL,
        connectTimeout: TimeInterval = 2.5,
        stepTimeout: TimeInterval = 5.0
    ) async throws -> LanFileSession {
        let endpoint: NWEndpoint
        switch target {
        case .hostPort(let host, let port):
            guard let nwPort = NWEndpoint.Port(rawValue: port) else {
                throw LanFileSessionError.connectFailed("无效端口 \(port)")
            }
            endpoint = .hostPort(host: NWEndpoint.Host(host), port: nwPort)
        case .bonjour(let ep):
            endpoint = ep
        }

        let conn: DuplexFramedConnection
        do {
            conn = try await DuplexFramedConnection.connect(to: endpoint, timeout: connectTimeout)
        } catch let err as LanClipError {
            switch err {
            case .permissionDenied(let d): throw LanFileSessionError.permissionDenied(d)
            default: throw LanFileSessionError.connectFailed(err.localizedDescription)
            }
        }

        do {
            let channel = try await performHandshake(conn: conn, keys: keys, timeout: stepTimeout)

            guard let serverHello = try await readEncryptedMessage(conn: conn, channel: channel, timeout: stepTimeout),
                  serverHello.op == "hello",
                  let sNonce = serverHello.str("s"), !sNonce.isEmpty else {
                throw LanFileSessionError.handshakeFailed
            }

            let peerName = serverHello.str("name") ?? "电脑"
            let peerId = serverHello.str("from") ?? ""
            let peerVer = Int(serverHello.long("ver"))
            let cNonce = ClipSyncCrypto.randomBytes(16).base64EncodedString()

            let clientHello = ClipMessage.of(
                "hello",
                fields: [
                    "s": sNonce,
                    "c": cNonce,
                    "from": deviceId,
                    "host": SharedSettings.shared.clipHostDeviceId,
                    "name": deviceName,
                    "last": lastPcClipId,
                    "xfer": allowReceiveFiles ? 1 : 0,
                    "plat": "ios",
                    "ver": 3,
                ]
            )
            let sealedHello = try channel.seal(clientHello.encode())
            try await conn.writeFrame(sealedHello, timeout: stepTimeout)

            let resolved = conn.resolvedRemoteAddress() ?? target.fallbackHostPortString
            return LanFileSession(
                connection: conn,
                channel: channel,
                sNonce: sNonce,
                cNonce: cNonce,
                peerId: peerId,
                peerName: peerName,
                peerVer: peerVer,
                resolvedAddress: resolved,
                allowReceiveFiles: allowReceiveFiles,
                receivedDir: receivedDir,
                cacheDir: cacheDir
            )
        } catch {
            conn.close()
            throw error
        }
    }

    /// 绑定回调后启动后台读循环与心跳（避免 `hello` 后立刻到来的 `peers` / `fbeg` 错过回调）
    func startLoops() {
        readerTask = Task.detached(priority: .userInitiated) { [weak self] in
            await self?.runReadLoop()
        }
        keepAliveTask = Task.detached(priority: .utility) { [weak self] in
            await self?.runKeepAliveLoop()
        }
    }

    func close(sendBye: Bool = true) {
        stateLock.lock()
        let wasAlive = alive
        alive = false
        stateLock.unlock()

        readerTask?.cancel()
        keepAliveTask?.cancel()

        if wasAlive && sendBye {
            let bye = ClipMessage.of("bye", fields: ["s": sNonce, "c": cNonce])
            Task.detached(priority: .utility) { [weak self] in
                guard let self else { return }
                try? await self.sendEncrypted(bye, timeout: 0.5)
                self.connection.close()
            }
        } else {
            connection.close()
        }
        if wasAlive {
            cleanupTransfers(reason: "连接已断开", deletePartIds: [])
        }
    }

    /// 取消某个正在接收的文件（删除其半截 `.part` 并断开连接以立即通知对端停止推送）
    func cancelIncoming(transferId: String) {
        stateLock.lock()
        let wasAlive = alive
        alive = false
        stateLock.unlock()

        readerTask?.cancel()
        keepAliveTask?.cancel()
        connection.close()
        if wasAlive {
            cleanupTransfers(reason: "已取消接收", deletePartIds: [transferId])
            onDisconnected?("已取消接收")
        }
    }

    // MARK: 公开业务操作（发送文件 / 改名）

    func sendRename(deviceId: String, newName: String) async throws {
        guard isAlive else { throw LanFileSessionError.disconnected }
        guard peerVer >= 2 else {
            throw LanFileSessionError.rejected("电脑上的 Ifboard 版本太旧，不支持设备改名同步")
        }
        let msg = FileTransferProtocol.makeRenameMessage(
            sNonce: sNonce,
            cNonce: cNonce,
            deviceId: deviceId,
            newName: newName
        )
        try await sendEncrypted(msg, timeout: 5.0)
    }

    /// 流式发送单个文件（512 KiB 分块、6 块滑动窗口、断点续传、整文件 SHA-256 校验、支持随时取消）
    func sendFile(
        fileURL: URL,
        displayName: String,
        mimeType: String,
        targetDeviceId: String?,
        onProgress: @escaping (_ sentBytes: Int64, _ totalBytes: Int64, _ bytesPerSec: Double, _ note: String?) -> Void,
        isCancelled: @escaping () -> Bool
    ) async throws -> LanFileSendOutcome {
        guard isAlive else { throw LanFileSessionError.disconnected }

        let targetTo: String? = {
            guard let t = targetDeviceId, !t.isEmpty, t != peerId else { return nil }
            return t
        }()
        if targetTo != nil && peerVer < 2 {
            throw LanFileSessionError.oldHubCannotRelay
        }

        let safeName = FileTransferProtocol.safeFileName(displayName)
        let effectiveMime = mimeType.isEmpty ? FileTransferProtocol.mimeType(forFileName: safeName) : mimeType

        onProgress(0, 0, 0, "正在计算校验…")

        // 1. 流式扫描计算 SHA-256 与真实大小（绝不把整个文件读进内存）
        let (totalSize, shaHex) = try computeSha256Streaming(fileURL: fileURL, isCancelled: isCancelled)
        let xferId = FileTransferProtocol.transferId(fromSha256: shaHex)
        onProgress(0, totalSize, 0, "等待对方确认…")

        let wait = OutgoingWaitState()
        stateLock.lock()
        guard alive else {
            stateLock.unlock()
            throw LanFileSessionError.disconnected
        }
        outgoingWaits[xferId] = wait
        stateLock.unlock()

        defer {
            stateLock.lock()
            outgoingWaits.removeValue(forKey: xferId)
            stateLock.unlock()
        }

        // 2. 发送 fbeg 并等待 fok
        let fbeg = FileTransferProtocol.FileBeginMessage(
            id: xferId,
            name: safeName,
            size: totalSize,
            sha: shaHex,
            mime: effectiveMime,
            to: targetTo
        ).toClipMessage(sNonce: sNonce, cNonce: cNonce)

        try await sendEncrypted(fbeg, timeout: FileTransferProtocol.stepTimeoutSec)

        let okMsg = try await wait.waitReady(timeout: FileTransferProtocol.stepTimeoutSec)
        if okMsg.offset < 0 {
            throw LanFileSessionError.rejected(okMsg.why ?? "对方拒收")
        }
        let resumeOffset = min(max(0, okMsg.offset), totalSize)
        await wait.setInitialAcked(resumeOffset)

        // 3. 流式分块读取并按 6 块窗口发送 fdat
        let handle: FileHandle
        do {
            handle = try FileHandle(forReadingFrom: fileURL)
        } catch {
            throw LanFileSessionError.ioFailed("无法读取 \(safeName)：\(error.localizedDescription)")
        }
        defer { try? handle.close() }

        if resumeOffset > 0 {
            do {
                try handle.seek(toOffset: UInt64(resumeOffset))
            } catch {
                throw LanFileSessionError.ioFailed("定位续传偏移失败：\(error.localizedDescription)")
            }
        }

        var sent = resumeOffset
        let windowBytes = Int64(FileTransferProtocol.windowChunks * FileTransferProtocol.chunkSize)
        var speed = FileTransferProtocol.SpeedEstimator(windowSec: 2.0)
        speed.record(bytes: sent, at: Date().timeIntervalSinceReferenceDate)
        var lastUiDate = Date.distantPast
        if resumeOffset > 0 {
            onProgress(sent, totalSize, 0, "断点续传中…")
        }

        while sent < totalSize {
            if isCancelled() || Task.isCancelled {
                close(sendBye: false)
                throw LanFileSessionError.cancelled
            }
            if !isAlive {
                throw LanFileSessionError.disconnected
            }

            try await wait.waitWindow(
                sent: sent,
                windowBytes: windowBytes,
                timeout: FileTransferProtocol.stepTimeoutSec,
                isCancelled: isCancelled
            )

            let want = Int(min(Int64(FileTransferProtocol.chunkSize), totalSize - sent))
            var chunk = Data()
            do {
                try autoreleasepool {
                    while chunk.count < want {
                        guard let piece = try handle.read(upToCount: want - chunk.count), !piece.isEmpty else {
                            break
                        }
                        chunk.append(piece)
                    }
                }
            } catch {
                throw LanFileSessionError.ioFailed("读取文件失败：\(error.localizedDescription)")
            }
            guard !chunk.isEmpty else {
                throw LanFileSessionError.ioFailed("读取文件意外提前结束")
            }

            let fdat = FileTransferProtocol.FileDataMessage(
                id: xferId,
                offset: sent,
                data: chunk
            ).toClipMessage(sNonce: sNonce, cNonce: cNonce)
            try await sendEncrypted(fdat, timeout: FileTransferProtocol.stepTimeoutSec)
            sent += Int64(chunk.count)

            let now = Date()
            let rate = speed.record(bytes: sent, at: now.timeIntervalSinceReferenceDate)
            if now.timeIntervalSince(lastUiDate) >= 0.25 || sent == totalSize {
                lastUiDate = now
                onProgress(sent, totalSize, rate, nil)
            }
        }

        if isCancelled() || Task.isCancelled {
            close(sendBye: false)
            throw LanFileSessionError.cancelled
        }

        // 4. 发送 fend 并等待 fdone（最多 120 秒）
        onProgress(totalSize, totalSize, 0, "等待对方校验…")
        let fend = FileTransferProtocol.FileEndMessage(id: xferId).toClipMessage(sNonce: sNonce, cNonce: cNonce)
        try await sendEncrypted(fend, timeout: FileTransferProtocol.stepTimeoutSec)

        let doneMsg = try await wait.waitDone(timeout: FileTransferProtocol.doneTimeoutSec)
        guard doneMsg.ok else {
            throw LanFileSessionError.verifyFailed
        }
        return LanFileSendOutcome(
            relayed: doneMsg.relayed,
            targetOnline: doneMsg.targetOnline,
            remoteFileName: doneMsg.file
        )
    }

    // MARK: 后台读循环与心跳

    private func runReadLoop() async {
        var disconnectNote: String? = nil
        do {
            while isAlive && !Task.isCancelled {
                guard let msg = try await Self.readEncryptedMessage(
                    conn: connection,
                    channel: channel,
                    timeout: 80.0
                ) else {
                    disconnectNote = "连接已关闭"
                    break
                }
                guard msg.str("s") == sNonce && msg.str("c") == cNonce else {
                    disconnectNote = "会话随机数校验失败"
                    break
                }
                stateLock.lock()
                lastRecvDate = Date()
                stateLock.unlock()

                switch msg.op {
                case "pong":
                    break
                case "ping":
                    let pong = ClipMessage.of("pong", fields: ["s": sNonce, "c": cNonce])
                    try? await sendEncrypted(pong, timeout: 5.0)
                case "bye":
                    disconnectNote = "对方主动断开"
                    stateLock.lock()
                    alive = false
                    stateLock.unlock()
                    break
                case "clip":
                    if let cid = msg.str("id") {
                        let ack = ClipMessage.of("ack", fields: ["s": sNonce, "c": cNonce, "id": cid])
                        try? await sendEncrypted(ack, timeout: 5.0)
                    }
                    onClipReceived?(msg, peerName)
                case "peers":
                    let peers = FileTransferProtocol.parsePeersJSON(msg.body)
                    if !peers.isEmpty, let raw = String(data: msg.body, encoding: .utf8) {
                        onPeersUpdated?(peers, raw)
                    }
                case "fok", "fack", "fdone", "fbeg", "fdat", "fend":
                    await handleXferMessage(msg)
                default:
                    break
                }
            }
        } catch {
            disconnectNote = error.localizedDescription
        }

        stateLock.lock()
        let wasAlive = alive
        alive = false
        stateLock.unlock()

        keepAliveTask?.cancel()
        connection.close()
        if wasAlive {
            cleanupTransfers(reason: disconnectNote ?? "连接已断开", deletePartIds: [])
            onDisconnected?(disconnectNote)
        }
    }

    private func runKeepAliveLoop() async {
        while isAlive && !Task.isCancelled {
            do {
                try await Task.sleep(nanoseconds: 25_000_000_000)
            } catch {
                break
            }
            guard isAlive else { break }
            stateLock.lock()
            let idleSec = Date().timeIntervalSince(lastRecvDate)
            stateLock.unlock()
            if idleSec > 75.0 {
                close(sendBye: false)
                onDisconnected?("心跳超时")
                break
            }
            let ping = ClipMessage.of("ping", fields: ["s": sNonce, "c": cNonce])
            do {
                try await sendEncrypted(ping, timeout: 8.0)
            } catch {
                close(sendBye: false)
                onDisconnected?("心跳发送失败")
                break
            }
        }
    }

    // MARK: 文件消息分发（发送方回执 + 接收方写入）

    private func handleXferMessage(_ msg: ClipMessage) async {
        switch msg.op {
        case "fok":
            guard let ok = FileTransferProtocol.FileOkMessage.parse(msg) else { return }
            stateLock.lock()
            let wait = outgoingWaits[ok.id]
            stateLock.unlock()
            await wait?.completeReady(ok)

        case "fack":
            guard let ack = FileTransferProtocol.FileAckMessage.parse(msg) else { return }
            stateLock.lock()
            let wait = outgoingWaits[ack.id]
            stateLock.unlock()
            await wait?.updateAcked(ack.offset)

        case "fdone":
            guard let done = FileTransferProtocol.FileDoneMessage.parse(msg) else { return }
            stateLock.lock()
            let wait = outgoingWaits[done.id]
            stateLock.unlock()
            await wait?.completeDone(done)

        case "fbeg":
            await handleIncomingBegin(msg)

        case "fdat":
            await handleIncomingData(msg)

        case "fend":
            await handleIncomingEnd(msg)

        default:
            break
        }
    }

    private func handleIncomingBegin(_ msg: ClipMessage) async {
        guard let beg = FileTransferProtocol.FileBeginMessage.parse(msg) else { return }
        func reject(_ why: String) async {
            let reply = FileTransferProtocol.FileOkMessage(id: beg.id, offset: -1, why: why)
                .toClipMessage(sNonce: sNonce, cNonce: cNonce)
            try? await sendEncrypted(reply, timeout: 10.0)
        }

        guard allowReceiveFiles else {
            await reject("当前不在 Ifboard 主 App，无法接收文件")
            return
        }
        guard FileTransferProtocol.validateIncomingBegin(id: beg.id, sha: beg.sha, size: beg.size) else {
            await reject("参数错误")
            return
        }

        // 若同一文件重试，先收尾旧句柄
        stateLock.lock()
        let old = incomingMap.removeValue(forKey: beg.id)
        stateLock.unlock()
        old?.closeHandle()

        do {
            let fm = FileManager.default
            try fm.createDirectory(at: cacheDir, withIntermediateDirectories: true)
            cleanupExpiredParts()

            let partURL = cacheDir.appendingPathComponent("\(beg.id).part")
            let rawExistingSize: Int64
            if fm.fileExists(atPath: partURL.path),
               let attrs = try? fm.attributesOfItem(atPath: partURL.path) {
                rawExistingSize = (attrs[.size] as? NSNumber)?.int64Value ?? 0
            } else {
                rawExistingSize = 0
            }

            let (have, shouldReset) = FileTransferProtocol.resolveResumeOffset(
                existingPartSize: rawExistingSize,
                expectedTotalSize: beg.size
            )
            if shouldReset && fm.fileExists(atPath: partURL.path) {
                try? fm.removeItem(at: partURL)
            }

            if let avail = availableDiskSpaceBytes(at: receivedDir),
               !FileTransferProtocol.hasSufficientDiskSpace(
                    availableBytes: avail,
                    totalSize: beg.size,
                    resumeOffset: have,
                    requiresCopyToFinal: false
               ) {
                await reject("手机存储空间不足")
                return
            }

            var hasher = SHA256()
            if have > 0 {
                let reader = try FileHandle(forReadingFrom: partURL)
                defer { try? reader.close() }
                while true {
                    var shouldStop = false
                    try autoreleasepool {
                        guard let chunk = try reader.read(upToCount: FileTransferProtocol.chunkSize),
                              !chunk.isEmpty else {
                            shouldStop = true
                            return
                        }
                        hasher.update(data: chunk)
                    }
                    if shouldStop { break }
                }
            } else if !fm.fileExists(atPath: partURL.path) {
                fm.createFile(atPath: partURL.path, contents: nil)
            }

            let writer = try FileHandle(forWritingTo: partURL)
            try writer.seek(toOffset: UInt64(have))

            let fromLabel = (beg.fromName?.isEmpty == false) ? beg.fromName! : peerName
            let state = IncomingFileState(
                id: beg.id,
                name: beg.name,
                mime: beg.mime,
                size: beg.size,
                sha: beg.sha,
                partURL: partURL,
                handle: writer,
                hasher: hasher,
                got: have,
                peerName: fromLabel
            )
            stateLock.lock()
            incomingMap[beg.id] = state
            stateLock.unlock()

            let reply = FileTransferProtocol.FileOkMessage(id: beg.id, offset: have)
                .toClipMessage(sNonce: sNonce, cNonce: cNonce)
            try await sendEncrypted(reply, timeout: 15.0)

            onIncomingEvent?(LanIncomingProgressEvent(
                transferId: beg.id,
                fileName: beg.name,
                peerName: fromLabel,
                receivedBytes: have,
                totalBytes: beg.size,
                bytesPerSecond: 0,
                phase: .running
            ))
        } catch {
            await reject("手机无法保存：\(error.localizedDescription)")
        }
    }

    private func handleIncomingData(_ msg: ClipMessage) async {
        guard let dat = FileTransferProtocol.FileDataMessage.parse(msg) else { return }

        stateLock.lock()
        let inc = incomingMap[dat.id]
        stateLock.unlock()

        var ackOffset: Int64 = -1
        if let inc {
            if dat.offset == inc.got {
                do {
                    try inc.handle.write(contentsOf: dat.data)
                    inc.hasher.update(data: dat.data)
                    inc.got += Int64(dat.data.count)
                    let now = Date()
                    let rate = inc.speed.record(bytes: inc.got, at: now.timeIntervalSinceReferenceDate)
                    if now.timeIntervalSince(inc.lastUiDate) >= 0.3 || inc.got == inc.size {
                        inc.lastUiDate = now
                        onIncomingEvent?(LanIncomingProgressEvent(
                            transferId: inc.id,
                            fileName: inc.name,
                            peerName: inc.peerName,
                            receivedBytes: inc.got,
                            totalBytes: inc.size,
                            bytesPerSecond: rate,
                            phase: .running
                        ))
                    }
                } catch {
                    // 写入出错：移除该接收任务并回 -1
                    stateLock.lock()
                    incomingMap.removeValue(forKey: dat.id)
                    stateLock.unlock()
                    inc.closeHandle()
                    onIncomingEvent?(LanIncomingProgressEvent(
                        transferId: inc.id,
                        fileName: inc.name,
                        peerName: inc.peerName,
                        receivedBytes: inc.got,
                        totalBytes: inc.size,
                        bytesPerSecond: 0,
                        phase: .failed(reason: "写入文件失败：\(error.localizedDescription)", resumable: true)
                    ))
                    let failAck = FileTransferProtocol.FileAckMessage(id: dat.id, offset: -1)
                        .toClipMessage(sNonce: sNonce, cNonce: cNonce)
                    try? await sendEncrypted(failAck, timeout: 10.0)
                    return
                }
            }
            ackOffset = inc.got
        }

        let ack = FileTransferProtocol.FileAckMessage(id: dat.id, offset: ackOffset)
            .toClipMessage(sNonce: sNonce, cNonce: cNonce)
        try? await sendEncrypted(ack, timeout: 15.0)
    }

    private func handleIncomingEnd(_ msg: ClipMessage) async {
        guard let end = FileTransferProtocol.FileEndMessage.parse(msg) else { return }

        stateLock.lock()
        let inc = incomingMap.removeValue(forKey: end.id)
        stateLock.unlock()

        guard let inc else {
            let reply = FileTransferProtocol.FileDoneMessage(id: end.id, ok: false)
                .toClipMessage(sNonce: sNonce, cNonce: cNonce)
            try? await sendEncrypted(reply, timeout: 10.0)
            return
        }

        inc.closeHandle()
        let actualSha = inc.hasher.finalize().map { String(format: "%02x", $0) }.joined()
        if inc.got != inc.size || actualSha != inc.sha {
            try? FileManager.default.removeItem(at: inc.partURL)
            let reply = FileTransferProtocol.FileDoneMessage(id: end.id, ok: false)
                .toClipMessage(sNonce: sNonce, cNonce: cNonce)
            try? await sendEncrypted(reply, timeout: 15.0)
            onIncomingEvent?(LanIncomingProgressEvent(
                transferId: inc.id,
                fileName: inc.name,
                peerName: inc.peerName,
                receivedBytes: 0,
                totalBytes: inc.size,
                bytesPerSecond: 0,
                phase: .failed(reason: "校验不通过，请重新发送", resumable: false)
            ))
            return
        }

        do {
            let fm = FileManager.default
            try fm.createDirectory(at: receivedDir, withIntermediateDirectories: true)
            let finalURL = FileTransferProtocol.uniqueTargetURL(in: receivedDir, fileName: inc.name)
            do {
                try fm.moveItem(at: inc.partURL, to: finalURL)
            } catch {
                try fm.copyItem(at: inc.partURL, to: finalURL)
                try? fm.removeItem(at: inc.partURL)
            }
            let finalName = finalURL.lastPathComponent
            let reply = FileTransferProtocol.FileDoneMessage(id: end.id, ok: true, file: finalName)
                .toClipMessage(sNonce: sNonce, cNonce: cNonce)
            try? await sendEncrypted(reply, timeout: 15.0)
            onIncomingEvent?(LanIncomingProgressEvent(
                transferId: inc.id,
                fileName: finalName,
                peerName: inc.peerName,
                receivedBytes: inc.size,
                totalBytes: inc.size,
                bytesPerSecond: 0,
                phase: .done(savedURL: finalURL, finalName: finalName)
            ))
        } catch {
            let reply = FileTransferProtocol.FileDoneMessage(id: end.id, ok: false)
                .toClipMessage(sNonce: sNonce, cNonce: cNonce)
            try? await sendEncrypted(reply, timeout: 15.0)
            onIncomingEvent?(LanIncomingProgressEvent(
                transferId: inc.id,
                fileName: inc.name,
                peerName: inc.peerName,
                receivedBytes: inc.got,
                totalBytes: inc.size,
                bytesPerSecond: 0,
                phase: .failed(reason: "文件保存失败：\(error.localizedDescription)", resumable: true)
            ))
        }
    }

    private func cleanupTransfers(reason: String, deletePartIds: Set<String>) {
        stateLock.lock()
        let pendingOut = Array(outgoingWaits.values)
        outgoingWaits.removeAll()
        let pendingIn = Array(incomingMap.values)
        incomingMap.removeAll()
        stateLock.unlock()

        for inc in pendingIn {
            inc.closeHandle()
            let deleted = deletePartIds.contains(inc.id)
            if deleted {
                try? FileManager.default.removeItem(at: inc.partURL)
            }
            onIncomingEvent?(LanIncomingProgressEvent(
                transferId: inc.id,
                fileName: inc.name,
                peerName: inc.peerName,
                receivedBytes: inc.got,
                totalBytes: inc.size,
                bytesPerSecond: 0,
                phase: .failed(
                    reason: deleted ? reason : "\(reason)，下次连上后自动续传",
                    resumable: !deleted
                )
            ))
        }

        Task.detached(priority: .utility) {
            for w in pendingOut {
                await w.failAll(LanFileSessionError.disconnected)
            }
        }
    }

    private func cleanupExpiredParts() {
        let fm = FileManager.default
        guard let urls = try? fm.contentsOfDirectory(
            at: cacheDir,
            includingPropertiesForKeys: [.contentModificationDateKey]
        ) else { return }
        let cutoff = Date().addingTimeInterval(-FileTransferProtocol.partExpireSec)
        for url in urls where url.pathExtension == "part" {
            if let values = try? url.resourceValues(forKeys: [.contentModificationDateKey]),
               let mod = values.contentModificationDate,
               mod < cutoff {
                try? fm.removeItem(at: url)
            }
        }
    }

    private func availableDiskSpaceBytes(at url: URL) -> Int64? {
        guard let values = try? url.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey, .volumeAvailableCapacityKey]) else {
            return nil
        }
        if let important = values.volumeAvailableCapacityForImportantUsage, important > 0 {
            return important
        }
        if let normal = values.volumeAvailableCapacity, normal > 0 {
            return Int64(normal)
        }
        return nil
    }

    // MARK: 串行加密写帧 & 工具函数

    private func sendEncrypted(_ msg: ClipMessage, timeout: TimeInterval) async throws {
        try await writeSerializer.enqueue { [channel, connection] in
            let sealed = try channel.seal(msg.encode())
            try await connection.writeFrame(sealed, timeout: timeout)
        }
    }

    private func computeSha256Streaming(fileURL: URL, isCancelled: () -> Bool) throws -> (Int64, String) {
        let handle: FileHandle
        do {
            handle = try FileHandle(forReadingFrom: fileURL)
        } catch {
            throw LanFileSessionError.ioFailed("无法打开文件：\(error.localizedDescription)")
        }
        defer { try? handle.close() }

        var sha = SHA256()
        var total: Int64 = 0
        while true {
            if isCancelled() || Task.isCancelled {
                throw LanFileSessionError.cancelled
            }
            var eof = false
            try autoreleasepool {
                guard let chunk = try handle.read(upToCount: FileTransferProtocol.chunkSize), !chunk.isEmpty else {
                    eof = true
                    return
                }
                sha.update(data: chunk)
                total += Int64(chunk.count)
            }
            if eof { break }
        }
        let hex = sha.finalize().map { String(format: "%02x", $0) }.joined()
        return (total, hex)
    }

    private static func performHandshake(
        conn: DuplexFramedConnection,
        keys: ClipSyncKeys,
        timeout: TimeInterval
    ) async throws -> SecureChannel {
        let a = try await conn.readFrame(maxLen: 64 * 1024, timeout: timeout)
        if a.count != ClipHandshake.aLen || Data(a.prefix(4)) != ClipHandshake.magicS {
            throw LanFileSessionError.pcTooOld
        }
        let kp = ClipHandshake.newKeyPair()
        var bPrefix = Data(capacity: ClipHandshake.aLen)
        bPrefix.append(ClipHandshake.magicC)
        bPrefix.append(ClipHandshake.encodePub(kp))
        bPrefix.append(ClipSyncCrypto.randomBytes(16))

        var b = Data(capacity: ClipHandshake.bLen)
        b.append(bPrefix)
        b.append(ClipHandshake.macC(auth: keys.auth, a: a, bPrefix: bPrefix))
        try await conn.writeFrame(b, timeout: timeout)

        let k = try await conn.readFrame(maxLen: 64 * 1024, timeout: timeout)
        guard k.count == ClipHandshake.kLen,
              Data(k.prefix(4)) == ClipHandshake.magicK,
              ClipHandshake.constantTimeEqual(Data(k[4..<36]), ClipHandshake.macS(auth: keys.auth, a: a, b: b)) else {
            throw LanFileSessionError.handshakeFailed
        }

        let serverPub = Data(a[4..<(4 + ClipHandshake.pubLen)])
        var z = try ClipHandshake.agree(privateKey: kp, peerPub: serverPub)
        defer { z.resetBytes(in: 0..<z.count) }
        var (c2s, s2c) = ClipHandshake.sessionKeys(auth: keys.auth, z: z, a: a, b: b)
        defer {
            c2s.resetBytes(in: 0..<c2s.count)
            s2c.resetBytes(in: 0..<s2c.count)
        }
        return SecureChannel(sendKey: c2s, recvKey: s2c)
    }

    private static func readEncryptedMessage(
        conn: DuplexFramedConnection,
        channel: SecureChannel,
        timeout: TimeInterval
    ) async throws -> ClipMessage? {
        let sealed = try await conn.readFrame(maxLen: LanClipClient.maxFrameLen, timeout: timeout)
        guard sealed.count >= 16, let plain = channel.open(sealed) else {
            return nil
        }
        return ClipMessage.decode(plain)
    }
}

// MARK: 内部并发原语（严格串行写帧 + 流控等待）

private final class IncomingFileState {
    let id: String
    let name: String
    let mime: String
    let size: Int64
    let sha: String
    let partURL: URL
    let handle: FileHandle
    var hasher: SHA256
    var got: Int64
    let peerName: String
    var lastUiDate: Date = .distantPast
    var speed = FileTransferProtocol.SpeedEstimator(windowSec: 2.0)

    init(
        id: String,
        name: String,
        mime: String,
        size: Int64,
        sha: String,
        partURL: URL,
        handle: FileHandle,
        hasher: SHA256,
        got: Int64,
        peerName: String
    ) {
        self.id = id
        self.name = name
        self.mime = mime
        self.size = size
        self.sha = sha
        self.partURL = partURL
        self.handle = handle
        self.hasher = hasher
        self.got = got
        self.peerName = peerName
        self.speed.record(bytes: got, at: Date().timeIntervalSinceReferenceDate)
    }

    func closeHandle() {
        try? handle.synchronize()
        try? handle.close()
    }
}

/// 保证 `SecureChannel.seal` 与 `writeFrame` 严格按 FIFO 顺序串行执行，杜绝计数器乱序
private actor FrameWriteSerializer {
    private var tail: Task<Void, Never>?

    func enqueue(_ work: @escaping () async throws -> Void) async throws {
        let previous = tail
        let current = Task<Result<Void, Error>, Never> {
            _ = await previous?.value
            do {
                try await work()
                return .success(())
            } catch {
                return .failure(error)
            }
        }
        tail = Task { _ = await current.value }
        switch await current.value {
        case .success:
            return
        case .failure(let error):
            throw error
        }
    }
}

/// 发送单文件时的 `fok` / `fack` 窗口 / `fdone` 协调器
private actor OutgoingWaitState {
    private var readyResult: Result<FileTransferProtocol.FileOkMessage, Error>?
    private var readyWaiters: [CheckedContinuation<FileTransferProtocol.FileOkMessage, Error>] = []

    private var doneResult: Result<FileTransferProtocol.FileDoneMessage, Error>?
    private var doneWaiters: [CheckedContinuation<FileTransferProtocol.FileDoneMessage, Error>] = []

    private var ackedOffset: Int64 = 0
    private var fatalError: Error?
    private var ackWaiters: [CheckedContinuation<Void, Error>] = []

    func setInitialAcked(_ offset: Int64) {
        ackedOffset = offset
    }

    func completeReady(_ msg: FileTransferProtocol.FileOkMessage) {
        guard readyResult == nil else { return }
        readyResult = .success(msg)
        let waiters = readyWaiters
        readyWaiters.removeAll()
        for w in waiters { w.resume(returning: msg) }
    }

    func updateAcked(_ offset: Int64) {
        if offset > ackedOffset {
            ackedOffset = offset
        }
        let waiters = ackWaiters
        ackWaiters.removeAll()
        for w in waiters { w.resume() }
    }

    func completeDone(_ msg: FileTransferProtocol.FileDoneMessage) {
        guard doneResult == nil else { return }
        doneResult = .success(msg)
        let waiters = doneWaiters
        doneWaiters.removeAll()
        for w in waiters { w.resume(returning: msg) }
    }

    func failAll(_ error: Error) {
        if fatalError == nil { fatalError = error }
        if readyResult == nil {
            readyResult = .failure(error)
            let waiters = readyWaiters
            readyWaiters.removeAll()
            for w in waiters { w.resume(throwing: error) }
        }
        if doneResult == nil {
            doneResult = .failure(error)
            let waiters = doneWaiters
            doneWaiters.removeAll()
            for w in waiters { w.resume(throwing: error) }
        }
        let aw = ackWaiters
        ackWaiters.removeAll()
        for w in aw { w.resume(throwing: error) }
    }

    func waitReady(timeout: TimeInterval) async throws -> FileTransferProtocol.FileOkMessage {
        if let readyResult { return try readyResult.get() }
        if let fatalError { throw fatalError }
        return try await withTimeout(seconds: timeout, error: LanFileSessionError.timeout("对方没有回应（等待确认超时）")) {
            try await self.awaitReady()
        }
    }

    private func awaitReady() async throws -> FileTransferProtocol.FileOkMessage {
        if let readyResult { return try readyResult.get() }
        if let fatalError { throw fatalError }
        return try await withCheckedThrowingContinuation { cont in
            readyWaiters.append(cont)
        }
    }

    func waitWindow(
        sent: Int64,
        windowBytes: Int64,
        timeout: TimeInterval,
        isCancelled: () -> Bool
    ) async throws {
        while sent - ackedOffset >= windowBytes {
            if isCancelled() || Task.isCancelled {
                throw LanFileSessionError.cancelled
            }
            if let fatalError { throw fatalError }
            try await withTimeout(seconds: timeout, error: LanFileSessionError.timeout("对方没有回应（等待分块确认超时）")) {
                try await self.awaitNextAck()
            }
        }
    }

    private func awaitNextAck() async throws {
        if let fatalError { throw fatalError }
        try await withCheckedThrowingContinuation { cont in
            ackWaiters.append(cont)
        }
    }

    func waitDone(timeout: TimeInterval) async throws -> FileTransferProtocol.FileDoneMessage {
        if let doneResult { return try doneResult.get() }
        if let fatalError { throw fatalError }
        return try await withTimeout(seconds: timeout, error: LanFileSessionError.timeout("对方没有确认完成（校验超时）")) {
            try await self.awaitDone()
        }
    }

    private func awaitDone() async throws -> FileTransferProtocol.FileDoneMessage {
        if let doneResult { return try doneResult.get() }
        if let fatalError { throw fatalError }
        return try await withCheckedThrowingContinuation { cont in
            doneWaiters.append(cont)
        }
    }

    private func withTimeout<T>(
        seconds: TimeInterval,
        error timeoutError: Error,
        operation: @escaping () async throws -> T
    ) async throws -> T {
        try await withThrowingTaskGroup(of: T.self) { group in
            group.addTask {
                try await operation()
            }
            group.addTask {
                try await Task.sleep(nanoseconds: UInt64(max(0.1, seconds) * 1_000_000_000))
                await self.failAll(timeoutError)
                throw timeoutError
            }
            guard let first = try await group.next() else {
                throw timeoutError
            }
            group.cancelAll()
            return first
        }
    }
}

/// 面向双工长连接的 4 字节大端帧 `NWConnection` 封装
private final class DuplexFramedConnection {
    private let connection: NWConnection
    private let queue: DispatchQueue

    private init(connection: NWConnection, queue: DispatchQueue) {
        self.connection = connection
        self.queue = queue
    }

    static func connect(to endpoint: NWEndpoint, timeout: TimeInterval) async throws -> DuplexFramedConnection {
        let queue = DispatchQueue(label: "io.github.wlaina.ifboard.lan.xfer")
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.connectionTimeout = max(1, Int(ceil(timeout)))
        let params = NWParameters(tls: nil, tcp: tcp)
        let conn = NWConnection(to: endpoint, using: params)

        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            let lock = NSLock()
            var finished = false
            var lastWaitingDesc: String? = nil

            func finish(_ result: Result<Void, Error>) {
                lock.lock()
                guard !finished else {
                    lock.unlock()
                    return
                }
                finished = true
                lock.unlock()
                conn.stateUpdateHandler = nil
                switch result {
                case .success:
                    cont.resume()
                case .failure(let err):
                    conn.cancel()
                    cont.resume(throwing: err)
                }
            }

            let timer = DispatchSource.makeTimerSource(queue: queue)
            timer.schedule(deadline: .now() + timeout)
            timer.setEventHandler {
                timer.cancel()
                lock.lock()
                let reason = lastWaitingDesc
                lock.unlock()
                if let reason {
                    finish(.failure(LanClipError.waitingTimeout(reason)))
                } else {
                    finish(.failure(LanClipError.timeout))
                }
            }
            timer.resume()

            conn.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    timer.cancel()
                    finish(.success(()))
                case .waiting(let err):
                    let desc = LanClipClient.describeNWError(err)
                    lock.lock()
                    lastWaitingDesc = desc
                    lock.unlock()
                    if let fatal = LanClipClient.classifyWaitingError(err) {
                        timer.cancel()
                        finish(.failure(fatal))
                    }
                case .failed(let err):
                    timer.cancel()
                    finish(.failure(LanClipClient.classifyFailedError(err)))
                case .cancelled:
                    timer.cancel()
                    finish(.failure(LanClipError.disconnected))
                default:
                    break
                }
            }
            conn.start(queue: queue)
        }
        return DuplexFramedConnection(connection: conn, queue: queue)
    }

    func resolvedRemoteAddress() -> String? {
        guard case .hostPort(let host, let port)? = connection.currentPath?.remoteEndpoint else {
            return nil
        }
        let portVal = port.rawValue
        switch host {
        case .ipv4(let addr):
            let s = addr.debugDescription.split(separator: "%").first.map(String.init) ?? addr.debugDescription
            return "\(s):\(portVal)"
        case .ipv6(let addr):
            let raw = addr.debugDescription.split(separator: "%").first.map(String.init) ?? addr.debugDescription
            if raw.lowercased().hasPrefix("::ffff:") {
                return "\(String(raw.dropFirst(7))):\(portVal)"
            }
            return "[\(raw)]:\(portVal)"
        case .name(let name, _):
            return "\(name):\(portVal)"
        @unknown default:
            return nil
        }
    }

    func close() {
        connection.stateUpdateHandler = nil
        connection.cancel()
    }

    func readFrame(maxLen: Int, timeout: TimeInterval) async throws -> Data {
        let lenBytes = try await readExact(count: 4, timeout: timeout)
        let n = (Int(lenBytes[0]) << 24)
            | (Int(lenBytes[1]) << 16)
            | (Int(lenBytes[2]) << 8)
            | Int(lenBytes[3])
        guard n >= 4 && n <= maxLen else {
            throw LanFileSessionError.disconnected
        }
        return try await readExact(count: n, timeout: timeout)
    }

    func writeFrame(_ payload: Data, timeout: TimeInterval) async throws {
        var frame = Data(capacity: 4 + payload.count)
        var be = UInt32(payload.count).bigEndian
        withUnsafeBytes(of: &be) { frame.append(contentsOf: $0) }
        frame.append(payload)
        try await sendAll(frame, timeout: timeout)
    }

    private func readExact(count: Int, timeout: TimeInterval) async throws -> Data {
        guard count > 0 else { return Data() }
        return try await withCheckedThrowingContinuation { cont in
            let lock = NSLock()
            var finished = false
            var buffer = Data(capacity: count)

            let timer = DispatchSource.makeTimerSource(queue: queue)
            func finish(_ result: Result<Data, Error>) {
                lock.lock()
                guard !finished else {
                    lock.unlock()
                    return
                }
                finished = true
                lock.unlock()
                timer.cancel()
                switch result {
                case .success(let d): cont.resume(returning: d)
                case .failure(let e): cont.resume(throwing: e)
                }
            }

            timer.schedule(deadline: .now() + timeout)
            timer.setEventHandler {
                finish(.failure(LanFileSessionError.timeout("读取超时")))
            }
            timer.resume()

            func receiveNext() {
                let remaining = count - buffer.count
                guard remaining > 0 else {
                    finish(.success(buffer))
                    return
                }
                connection.receive(minimumIncompleteLength: 1, maximumLength: remaining) { data, _, isComplete, error in
                    lock.lock()
                    let alreadyDone = finished
                    lock.unlock()
                    if alreadyDone { return }

                    if let data, !data.isEmpty {
                        buffer.append(data)
                        if buffer.count >= count {
                            finish(.success(buffer))
                            return
                        }
                    }
                    if let error {
                        finish(.failure(LanClipClient.classifyFailedError(error)))
                        return
                    }
                    if isComplete {
                        finish(.failure(LanFileSessionError.disconnected))
                        return
                    }
                    receiveNext()
                }
            }
            receiveNext()
        }
    }

    private func sendAll(_ data: Data, timeout: TimeInterval) async throws {
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            let lock = NSLock()
            var finished = false

            let timer = DispatchSource.makeTimerSource(queue: queue)
            func finish(_ result: Result<Void, Error>) {
                lock.lock()
                guard !finished else {
                    lock.unlock()
                    return
                }
                finished = true
                lock.unlock()
                timer.cancel()
                switch result {
                case .success: cont.resume()
                case .failure(let e): cont.resume(throwing: e)
                }
            }

            timer.schedule(deadline: .now() + timeout)
            timer.setEventHandler {
                finish(.failure(LanFileSessionError.timeout("发送超时")))
            }
            timer.resume()

            connection.send(content: data, completion: .contentProcessed { error in
                if let error {
                    finish(.failure(LanClipClient.classifyFailedError(error)))
                } else {
                    finish(.success(()))
                }
            })
        }
    }
}
