import Foundation
import Network

/// 局域网剪贴板同步客户端（iOS 端 = 客户端，Windows IfboardWin = 服务端）：
/// - 严格遵循 v3 协议（`IFS3` / `IFC3` / `IFK3` + P-256 ECDH + `SecureChannel` 计数器 nonce + `IFBS3` AAD）；
/// - 发现方式：① 上次成功连上的 IP:端口直连 ② Bonjour/mDNS (`NWBrowser` 浏览 `_ifboard._tcp`) ③ 外部传入的地址（如手动 IP 或 WebDAV 里的 `peer-*.dat`）；
/// - 每次同步均为短连接（拉取电脑补发条目 → 推送本机新内容并等 ack → 发送 `bye` 关闭），所有步骤均有严格超时，绝不阻塞键盘。
enum LanClipError: Error {
    case pcTooOld
    case handshakeFailed
    case timeout
    case disconnected
    case invalidFrame
}

struct LanOutgoingClip {
    let id: String
    let mime: String
    let timestampMs: Int64
    let data: Data
}

struct LanSyncResult {
    let peerName: String
    let peerId: String
    let resolvedAddress: String?
    let receivedClips: [ClipMessage]
    let pushedAcked: Bool
}

enum LanClipClient {
    static let defaultPort: UInt16 = 47321
    static let bonjourServiceType = "_ifboard._tcp"
    static let maxFrameLen = 24 * 1024 * 1024

    enum Target {
        case hostPort(host: String, port: UInt16)
        case bonjour(NWEndpoint)

        var cacheKey: String {
            switch self {
            case .hostPort(let h, let p): return "\(h):\(p)"
            case .bonjour(let ep): return ep.debugDescription
            }
        }
    }

    /// 使用 `NWBrowser` 在局域网内发现广播 `_ifboard._tcp` 的 Windows 电脑（有严格超时，默认 1.2 秒）
    static func browseBonjour(timeout: TimeInterval = 1.2) async -> [NWEndpoint] {
        let queue = DispatchQueue(label: "io.github.wlaina.ifboard.bonjour")
        let descriptor = NWBrowser.Descriptor.bonjourWithTXTRecord(type: bonjourServiceType, domain: "local.")
        let params = NWParameters.tcp
        params.includePeerToPeer = false
        let browser = NWBrowser(for: descriptor, using: params)

        return await withCheckedContinuation { cont in
            let lock = NSLock()
            var finished = false
            var found: [NWEndpoint] = []

            func finish() {
                lock.lock()
                guard !finished else {
                    lock.unlock()
                    return
                }
                finished = true
                let result = found
                lock.unlock()
                browser.cancel()
                cont.resume(returning: result)
            }

            let overallTimer = DispatchSource.makeTimerSource(queue: queue)
            overallTimer.schedule(deadline: .now() + timeout)
            overallTimer.setEventHandler {
                overallTimer.cancel()
                finish()
            }
            overallTimer.resume()

            var earlySettleTimer: DispatchSourceTimer?

            browser.browseResultsChangedHandler = { results, _ in
                var endpoints: [NWEndpoint] = []
                for res in results {
                    endpoints.append(res.endpoint)
                }
                lock.lock()
                found = endpoints
                let hasResults = !endpoints.isEmpty
                lock.unlock()

                if hasResults && earlySettleTimer == nil {
                    // 找到第一台电脑后短等 200ms 收集同网段可能存在的其他电脑，然后立刻返回
                    let t = DispatchSource.makeTimerSource(queue: queue)
                    t.schedule(deadline: .now() + 0.2)
                    t.setEventHandler {
                        t.cancel()
                        overallTimer.cancel()
                        finish()
                    }
                    earlySettleTimer = t
                    t.resume()
                }
            }

            browser.stateUpdateHandler = { state in
                if case .failed = state {
                    overallTimer.cancel()
                    earlySettleTimer?.cancel()
                    finish()
                }
            }

            browser.start(queue: queue)
        }
    }

    /// 解析 `host:port` 或纯 `host`（默认端口 47321）
    static func parseHostPort(_ raw: String) -> (host: String, port: UInt16)? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if trimmed.hasPrefix("["), let closeIdx = trimmed.firstIndex(of: "]") {
            let host = String(trimmed[trimmed.index(after: trimmed.startIndex)..<closeIdx])
            let rest = trimmed[trimmed.index(after: closeIdx)...]
            if rest.hasPrefix(":"), let port = UInt16(rest.dropFirst()), port > 0 {
                return (host, port)
            }
            return (host, defaultPort)
        }
        let colonParts = trimmed.split(separator: ":")
        if colonParts.count == 2, let port = UInt16(colonParts[1]), port > 0 {
            return (String(colonParts[0]), port)
        }
        if colonParts.count == 1 {
            return (trimmed, defaultPort)
        }
        return nil
    }

    /// 对单个目标执行一次完整的 v3 握手 + 拉取补发 + 可选推送本机新内容 + bye
    static func syncOnce(
        target: Target,
        keys: ClipSyncKeys,
        deviceId: String,
        deviceName: String,
        lastPcClipId: String,
        outgoing: LanOutgoingClip?,
        connectTimeout: TimeInterval = 2.0,
        stepTimeout: TimeInterval = 2.5
    ) async throws -> LanSyncResult {
        let endpoint: NWEndpoint
        switch target {
        case .hostPort(let host, let port):
            guard let nwPort = NWEndpoint.Port(rawValue: port) else {
                throw LanClipError.disconnected
            }
            endpoint = .hostPort(host: NWEndpoint.Host(host), port: nwPort)
        case .bonjour(let ep):
            endpoint = ep
        }

        let conn = try await FramedNWConnection.connect(to: endpoint, timeout: connectTimeout)
        defer { conn.close() }

        // 1. v3 认证 + ECDH 握手
        let channel = try await clientHandshake(conn: conn, keys: keys, timeout: stepTimeout)

        // 2. 收服务端 hello
        guard let serverHello = try await readMessage(conn: conn, channel: channel, timeout: stepTimeout),
              serverHello.op == "hello",
              let sNonce = serverHello.str("s"), !sNonce.isEmpty else {
            throw LanClipError.handshakeFailed
        }
        let peerName = serverHello.str("name") ?? "电脑"
        let peerId = serverHello.str("from") ?? ""
        let cNonce = ClipSyncCrypto.randomBytes(16).base64EncodedString()

        // 3. 发客户端 hello（xfer = 0：iOS 暂不接收大文件主动传输，ver = 3，plat = "ios"）
        let clientHello = ClipMessage.of(
            "hello",
            fields: [
                "s": sNonce,
                "c": cNonce,
                "from": deviceId,
                "name": deviceName,
                "last": lastPcClipId,
                "xfer": 0,
                "plat": "ios",
                "ver": 3,
            ]
        )
        try await writeMessage(conn: conn, channel: channel, message: clientHello, timeout: stepTimeout)

        // 4. 接收电脑在 hello 后主动补发的 clip（最多等一小段空闲窗口）
        var receivedClips: [ClipMessage] = []
        var firstRead = true
        while receivedClips.count < 16 {
            let waitSec: TimeInterval = firstRead ? 0.55 : 0.25
            firstRead = false
            do {
                guard let msg = try await readMessage(conn: conn, channel: channel, timeout: waitSec) else {
                    break
                }
                guard msg.str("s") == sNonce && msg.str("c") == cNonce else { break }
                if msg.op == "clip" {
                    if let clipId = msg.str("id") {
                        let ack = ClipMessage.of("ack", fields: ["s": sNonce, "c": cNonce, "id": clipId])
                        try? await writeMessage(conn: conn, channel: channel, message: ack, timeout: 1.5)
                    }
                    receivedClips.append(msg)
                }
                // peers / pong 等消息静默跳过继续等下一条
            } catch LanClipError.timeout {
                break
            }
        }

        // 5. 若本机有新内容需要推送：发 clip 并等待对应 id 的 ack
        var pushedAcked = false
        if let out = outgoing {
            let clipMsg = ClipMessage.of(
                "clip",
                fields: [
                    "s": sNonce,
                    "c": cNonce,
                    "id": out.id,
                    "mime": out.mime,
                    "ts": out.timestampMs,
                    "from": deviceId,
                    "name": deviceName,
                ],
                body: out.data
            )
            try await writeMessage(conn: conn, channel: channel, message: clipMsg, timeout: stepTimeout)

            let ackDeadline = Date().addingTimeInterval(min(stepTimeout, 2.5))
            while Date() < ackDeadline {
                let remaining = max(0.1, ackDeadline.timeIntervalSinceNow)
                do {
                    guard let msg = try await readMessage(conn: conn, channel: channel, timeout: remaining) else {
                        break
                    }
                    guard msg.str("s") == sNonce && msg.str("c") == cNonce else { break }
                    if msg.op == "ack" && msg.str("id") == out.id {
                        pushedAcked = true
                        break
                    } else if msg.op == "clip" {
                        if let clipId = msg.str("id") {
                            let ack = ClipMessage.of("ack", fields: ["s": sNonce, "c": cNonce, "id": clipId])
                            try? await writeMessage(conn: conn, channel: channel, message: ack, timeout: 1.5)
                        }
                        receivedClips.append(msg)
                    }
                } catch LanClipError.timeout {
                    break
                }
            }
        }

        // 6. 优雅发送 bye
        let bye = ClipMessage.of("bye", fields: ["s": sNonce, "c": cNonce])
        try? await writeMessage(conn: conn, channel: channel, message: bye, timeout: 0.6)

        return LanSyncResult(
            peerName: peerName,
            peerId: peerId,
            resolvedAddress: conn.resolvedRemoteAddress(),
            receivedClips: receivedClips,
            pushedAcked: pushedAcked
        )
    }

    // MARK: v3 握手与加密帧收发

    private static func clientHandshake(
        conn: FramedNWConnection,
        keys: ClipSyncKeys,
        timeout: TimeInterval
    ) async throws -> SecureChannel {
        let a = try await conn.readFrame(maxLen: 64 * 1024, timeout: timeout)
        if a.count != ClipHandshake.aLen || Data(a.prefix(4)) != ClipHandshake.magicS {
            // 旧版电脑（≤1.3.6）一上来发的是用旧钥匙加密的 hello，长度与魔数均不是 IFS3
            throw LanClipError.pcTooOld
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
            throw LanClipError.handshakeFailed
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

    private static func writeMessage(
        conn: FramedNWConnection,
        channel: SecureChannel,
        message: ClipMessage,
        timeout: TimeInterval
    ) async throws {
        let sealed = try channel.seal(message.encode())
        try await conn.writeFrame(sealed, timeout: timeout)
    }

    private static func readMessage(
        conn: FramedNWConnection,
        channel: SecureChannel,
        timeout: TimeInterval
    ) async throws -> ClipMessage? {
        let sealed = try await conn.readFrame(maxLen: maxFrameLen, timeout: timeout)
        guard sealed.count >= 16, let plain = channel.open(sealed) else {
            return nil
        }
        return ClipMessage.decode(plain)
    }
}

/// 带严格超时与 4 字节大端长度帧封装的 `NWConnection` 包装器
private final class FramedNWConnection {
    private let connection: NWConnection
    private let queue: DispatchQueue

    private init(connection: NWConnection, queue: DispatchQueue) {
        self.connection = connection
        self.queue = queue
    }

    static func connect(to endpoint: NWEndpoint, timeout: TimeInterval) async throws -> FramedNWConnection {
        let queue = DispatchQueue(label: "io.github.wlaina.ifboard.lan.tcp")
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.connectionTimeout = max(1, Int(ceil(timeout)))
        let params = NWParameters(tls: nil, tcp: tcp)
        let conn = NWConnection(to: endpoint, using: params)

        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            let lock = NSLock()
            var finished = false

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
                case .success: cont.resume()
                case .failure(let err):
                    conn.cancel()
                    cont.resume(throwing: err)
                }
            }

            let timer = DispatchSource.makeTimerSource(queue: queue)
            timer.schedule(deadline: .now() + timeout)
            timer.setEventHandler {
                timer.cancel()
                finish(.failure(LanClipError.timeout))
            }
            timer.resume()

            conn.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    timer.cancel()
                    finish(.success(()))
                case .failed:
                    timer.cancel()
                    finish(.failure(LanClipError.disconnected))
                case .cancelled:
                    timer.cancel()
                    finish(.failure(LanClipError.disconnected))
                default:
                    break
                }
            }
            conn.start(queue: queue)
        }
        return FramedNWConnection(connection: conn, queue: queue)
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
            // IPv4-mapped IPv6 (::ffff:192.168.1.x) 转回纯 IPv4 方便展示与缓存
            if raw.lowercased().hasPrefix("::ffff:") {
                let v4 = String(raw.dropFirst(7))
                return "\(v4):\(portVal)"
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
            throw LanClipError.invalidFrame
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
                finish(.failure(LanClipError.timeout))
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
                    if error != nil || isComplete {
                        finish(.failure(LanClipError.disconnected))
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
                finish(.failure(LanClipError.timeout))
            }
            timer.resume()

            connection.send(content: data, completion: .contentProcessed { error in
                if error != nil {
                    finish(.failure(LanClipError.disconnected))
                } else {
                    finish(.success(()))
                }
            })
        }
    }
}
