import Foundation
import Network

/// 局域网剪贴板同步客户端（iOS 端 = 客户端，Windows IfboardWin = 服务端）：
/// - 严格遵循 v3 协议（`IFS3` / `IFC3` / `IFK3` + P-256 ECDH + `SecureChannel` 计数器 nonce + `IFBS3` AAD）；
/// - 发现方式：① 手动地址 / 上次成功连上的 IP:端口 / 本地缓存的 WebDAV peer 地址直连 ② WebDAV `peer-*.dat` ③ Bonjour/mDNS (`_ifboard._tcp`)；
/// - 每次同步均为短连接（拉取电脑补发条目 → 推送本机新内容并等 ack → 发送 `bye` 关闭），对 `.waiting(NWError)` 与失败错误精确分类并及时放弃，绝不白白拖死超时预算。
enum LanClipError: Error, LocalizedError {
    case pcTooOld
    case handshakeFailed
    case timeout
    case waitingTimeout(String)
    case permissionDenied(String)
    case refused(String)
    case unreachable(String)
    case networkError(String)
    case disconnected
    case invalidFrame

    var errorDescription: String? {
        switch self {
        case .pcTooOld:
            return "电脑端 Ifboard 版本过旧（需 ≥ 1.3.7）"
        case .handshakeFailed:
            return "v3 握手校验失败（请核对配对码指纹）"
        case .timeout:
            return "连接超时"
        case .waitingTimeout(let detail):
            return "连接一直处于 waiting 状态直至超时（\(detail)）"
        case .permissionDenied(let detail):
            return "本地网络权限被拒或受限（\(detail)）"
        case .refused(let detail):
            return "连接被电脑拒绝（\(detail)）"
        case .unreachable(let detail):
            return "目标网络/主机不可达（\(detail)）"
        case .networkError(let detail):
            return "网络错误（\(detail)）"
        case .disconnected:
            return "连接已断开"
        case .invalidFrame:
            return "收到非法帧"
        }
    }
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
    /// 电脑发来的较新内容取代了本次待发条目，因此跳过发送
    var supersededOutgoing: Bool = false
    /// 电脑那边的固定条目（和本机不一样时才会发来）
    var pins: PinDoc? = nil
}

/// Bonjour 浏览详细结果（供权限检测与局域网诊断使用）
struct BonjourBrowseReport {
    let endpoints: [NWEndpoint]
    let serviceSummaries: [String]
    let browserStateDescription: String
    let waitingReason: String?
    let permissionDenied: Bool
    let elapsedMs: Int
}

/// 单地址 TCP 探测详细结果（供局域网诊断使用）
struct LanTcpProbeReport {
    enum Outcome {
        case connected(ifboardV3Detected: Bool, serverNote: String)
        case permissionDenied(String)
        case refused(String)
        case unreachable(String)
        case waitingTimeout(String)
        case timeout
        case failed(String)
    }

    let address: String
    let outcome: Outcome
    let waitingReasons: [String]
    let elapsedMs: Int

    var shortStatus: String {
        switch outcome {
        case .connected(let isV3, let note):
            return isV3 ? "TCP 成功，已检测到 Ifboard v3 服务端（\(elapsedMs) ms）" : "TCP 成功（\(elapsedMs) ms，\(note)）"
        case .permissionDenied(let detail):
            return "本地网络权限被拒（\(elapsedMs) ms）：\(detail)"
        case .refused(let detail):
            return "连接被拒（\(elapsedMs) ms）：\(detail)"
        case .unreachable(let detail):
            return "不可达（\(elapsedMs) ms）：\(detail)"
        case .waitingTimeout(let detail):
            return "等待超时（.waiting，\(elapsedMs) ms）：\(detail)"
        case .timeout:
            return "连接超时（\(elapsedMs) ms）"
        case .failed(let detail):
            return "连接失败（\(elapsedMs) ms）：\(detail)"
        }
    }
}

enum LanClipClient {
    static let defaultPort: UInt16 = LanAddressUtils.defaultPort
    static let bonjourServiceType = "_ifboard._tcp"
    static let maxFrameLen = 24 * 1024 * 1024

    /// `kDNSServiceErr_PolicyDenied`（iOS 本地网络权限被系统策略拒绝时的 DNS 错误码）
    static let dnsPolicyDeniedCode: Int32 = -65570

    enum Target {
        case hostPort(host: String, port: UInt16)
        case bonjour(NWEndpoint)

        var cacheKey: String {
            switch self {
            case .hostPort(let h, let p):
                return LanAddressUtils.formatHostPort(host: h, port: p)
            case .bonjour(let ep):
                return ep.debugDescription
            }
        }

        var fallbackHostPortString: String? {
            switch self {
            case .hostPort(let h, let p):
                return LanAddressUtils.formatHostPort(host: h, port: p)
            case .bonjour:
                return nil
            }
        }
    }

    /// 格式化 `NWError` 为可读中文+原始错误码说明
    static func describeNWError(_ error: NWError) -> String {
        switch error {
        case .posix(let code):
            let name = String(describing: code)
            return "POSIX \(name) (\(code.rawValue)): \(error.localizedDescription)"
        case .dns(let code):
            if code == dnsPolicyDeniedCode {
                return "DNS PolicyDenied (-65570，本地网络权限未授予)"
            }
            return "DNS error (\(code)): \(error.localizedDescription)"
        case .tls(let status):
            return "TLS OSStatus (\(status)): \(error.localizedDescription)"
        @unknown default:
            return "\(error) (\(error.localizedDescription))"
        }
    }

    /// 判断 `NWConnection` 的 `.waiting(error)` 是否属于确定性错误，应立即放弃而不是干等超时
    static func classifyWaitingError(_ error: NWError) -> LanClipError? {
        let desc = describeNWError(error)
        switch error {
        case .dns(let code):
            if code == dnsPolicyDeniedCode {
                return .permissionDenied(desc)
            }
            return nil
        case .posix(let code):
            switch code {
            case .EPERM, .EACCES:
                return .permissionDenied(desc)
            case .ECONNREFUSED:
                return .refused(desc)
            case .EHOSTUNREACH, .ENETUNREACH, .ENETDOWN, .EHOSTDOWN, .EADDRNOTAVAIL:
                return .unreachable(desc)
            default:
                return nil
            }
        case .tls:
            return .networkError(desc)
        @unknown default:
            return nil
        }
    }

    static func classifyFailedError(_ error: NWError) -> LanClipError {
        if let classified = classifyWaitingError(error) {
            return classified
        }
        return .networkError(describeNWError(error))
    }

    /// 使用 `NWBrowser` 浏览 `_ifboard._tcp`（返回详细状态、错误与本地网络权限检测结论）
    static func browseBonjourDetailed(timeout: TimeInterval = 1.2) async -> BonjourBrowseReport {
        let start = Date()
        let queue = DispatchQueue(label: "io.github.wlaina.ifboard.bonjour")
        let descriptor = NWBrowser.Descriptor.bonjourWithTXTRecord(type: bonjourServiceType, domain: "local.")
        let params = NWParameters.tcp
        params.includePeerToPeer = false
        let browser = NWBrowser(for: descriptor, using: params)

        return await withCheckedContinuation { cont in
            let lock = NSLock()
            var finished = false
            var found: [NWEndpoint] = []
            var stateDesc = "setup"
            var waitingReason: String? = nil
            var denied = false

            func finish() {
                lock.lock()
                guard !finished else {
                    lock.unlock()
                    return
                }
                finished = true
                let endpoints = found
                let finalState = stateDesc
                let waitStr = waitingReason
                let isDenied = denied
                lock.unlock()

                browser.stateUpdateHandler = nil
                browser.browseResultsChangedHandler = nil
                browser.cancel()

                let summaries = endpoints.map { ep -> String in
                    switch ep {
                    case .service(let name, let type, let domain, _):
                        return "\(name) (\(type).\(domain))"
                    default:
                        return ep.debugDescription
                    }
                }
                let elapsed = max(1, Int(Date().timeIntervalSince(start) * 1000))
                cont.resume(returning: BonjourBrowseReport(
                    endpoints: endpoints,
                    serviceSummaries: summaries,
                    browserStateDescription: finalState,
                    waitingReason: waitStr,
                    permissionDenied: isDenied,
                    elapsedMs: elapsed
                ))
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
                switch state {
                case .setup:
                    lock.lock(); stateDesc = "setup"; lock.unlock()
                case .ready:
                    lock.lock(); stateDesc = "ready"; lock.unlock()
                case .waiting(let err):
                    let desc = describeNWError(err)
                    let isPolicyDenied: Bool
                    if case .dns(let code) = err, code == dnsPolicyDeniedCode {
                        isPolicyDenied = true
                    } else if case .posix(let code) = err, code == .EPERM || code == .EACCES {
                        isPolicyDenied = true
                    } else {
                        isPolicyDenied = false
                    }
                    lock.lock()
                    stateDesc = "waiting(\(desc))"
                    waitingReason = desc
                    if isPolicyDenied { denied = true }
                    lock.unlock()
                    if isPolicyDenied {
                        overallTimer.cancel()
                        earlySettleTimer?.cancel()
                        finish()
                    }
                case .failed(let err):
                    let desc = describeNWError(err)
                    lock.lock()
                    stateDesc = "failed(\(desc))"
                    if case .dns(let code) = err, code == dnsPolicyDeniedCode {
                        denied = true
                    }
                    lock.unlock()
                    overallTimer.cancel()
                    earlySettleTimer?.cancel()
                    finish()
                case .cancelled:
                    lock.lock(); if stateDesc == "setup" { stateDesc = "cancelled" }; lock.unlock()
                @unknown default:
                    break
                }
            }

            browser.start(queue: queue)
        }
    }

    /// 解析 `host:port` 或纯 `host`（默认端口 47321）
    static func parseHostPort(_ raw: String) -> (host: String, port: UInt16)? {
        LanAddressUtils.parseHostPort(raw, defaultPort: defaultPort)
    }

    /// 诊断专用：向单个 `host:port` 建立 TCP 连接并探测首帧是否为 Ifboard v3 (`IFS3`)
    static func probeTcp(host: String, port: UInt16, timeout: TimeInterval = 2.5) async -> LanTcpProbeReport {
        let addrLabel = LanAddressUtils.formatHostPort(host: host, port: port)
        let start = Date()
        guard let nwPort = NWEndpoint.Port(rawValue: port) else {
            return LanTcpProbeReport(
                address: addrLabel,
                outcome: .failed("无效端口 \(port)"),
                waitingReasons: [],
                elapsedMs: 0
            )
        }
        let endpoint = NWEndpoint.hostPort(host: NWEndpoint.Host(host), port: nwPort)
        var waitingLog: [String] = []
        do {
            let conn = try await FramedNWConnection.connect(
                to: endpoint,
                timeout: timeout,
                onWaiting: { reason in waitingLog.append(reason) }
            )
            defer { conn.close() }
            let elapsed = max(1, Int(Date().timeIntervalSince(start) * 1000))
            // 读首帧验证是否为 IfboardWin v3（服务端 accept 后会主动发 IFS3 帧）
            do {
                let firstFrame = try await conn.readFrame(maxLen: 64 * 1024, timeout: 1.2)
                if firstFrame.count == ClipHandshake.aLen && Data(firstFrame.prefix(4)) == ClipHandshake.magicS {
                    return LanTcpProbeReport(
                        address: addrLabel,
                        outcome: .connected(ifboardV3Detected: true, serverNote: "收到 IFS3 握手帧"),
                        waitingReasons: waitingLog,
                        elapsedMs: elapsed
                    )
                } else {
                    return LanTcpProbeReport(
                        address: addrLabel,
                        outcome: .connected(ifboardV3Detected: false, serverNote: "收到非 v3 首帧（\(firstFrame.count) 字节，可能是旧版电脑端）"),
                        waitingReasons: waitingLog,
                        elapsedMs: elapsed
                    )
                }
            } catch {
                return LanTcpProbeReport(
                    address: addrLabel,
                    outcome: .connected(ifboardV3Detected: false, serverNote: "端口连通但未收到 IFS3 帧（\(error.localizedDescription)）"),
                    waitingReasons: waitingLog,
                    elapsedMs: elapsed
                )
            }
        } catch let err as LanClipError {
            let elapsed = max(1, Int(Date().timeIntervalSince(start) * 1000))
            let outcome: LanTcpProbeReport.Outcome
            switch err {
            case .permissionDenied(let d): outcome = .permissionDenied(d)
            case .refused(let d): outcome = .refused(d)
            case .unreachable(let d): outcome = .unreachable(d)
            case .waitingTimeout(let d): outcome = .waitingTimeout(d)
            case .timeout: outcome = .timeout
            default: outcome = .failed(err.localizedDescription)
            }
            return LanTcpProbeReport(
                address: addrLabel,
                outcome: outcome,
                waitingReasons: waitingLog,
                elapsedMs: elapsed
            )
        } catch {
            let elapsed = max(1, Int(Date().timeIntervalSince(start) * 1000))
            return LanTcpProbeReport(
                address: addrLabel,
                outcome: .failed(error.localizedDescription),
                waitingReasons: waitingLog,
                elapsedMs: elapsed
            )
        }
    }

    /// 对单个目标执行一次完整的 v3 握手 + 拉取补发 + 可选推送本机新内容 + bye
    static func syncOnce(
        target: Target,
        keys: ClipSyncKeys,
        deviceId: String,
        deviceName: String,
        lastPcClipId: String,
        outgoing: LanOutgoingClip?,
        pins: PinDoc? = nil,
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
        // 固定条目：两边先在 hello 里比摘要，不一样才各发一份。旧版电脑没有这个字段，就不发
        let peerPins = serverHello.str("pins")
        let myPins = peerPins == nil ? nil : pins?.digest
        let exchangePins = myPins != nil && myPins != peerPins
        let clientHello = ClipMessage.of(
            "hello",
            fields: [
                "pins": myPins,
                "s": sNonce,
                "c": cNonce,
                "from": deviceId,
                "host": SharedSettings.shared.clipHostDeviceId,
                "name": deviceName,
                "last": lastPcClipId,
                "xfer": 0,
                "plat": "ios",
                "ver": 3,
            ]
        )
        try await writeMessage(conn: conn, channel: channel, message: clientHello, timeout: stepTimeout)
        var receivedPins: PinDoc? = nil
        if exchangePins, let pins {
            let m = ClipMessage.of("pins", fields: ["s": sNonce, "c": cNonce], body: pins.encoded())
            try await writeMessage(conn: conn, channel: channel, message: m, timeout: stepTimeout)
        }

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
                } else if msg.op == "pins" {
                    receivedPins = PinDoc.decode(msg.body)
                }
            } catch LanClipError.timeout {
                break
            }
        }

        // 5. 若本机有新内容需要推送：先看第 4 步收到的非 quiet 条目是否比待发更新，更新就跳过发送
        var pushedAcked = false
        var supersededOutgoing = false
        if let out = outgoing {
            let hasNewerRemote = receivedClips.contains { msg in
                msg.long("quiet") != 1 && msg.long("ts") > out.timestampMs
            }
            if hasNewerRemote {
                // 电脑已有更新的剪贴板内容，不再用旧待发覆盖它
                supersededOutgoing = true
            } else {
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
                        } else if msg.op == "pins" {
                            receivedPins = PinDoc.decode(msg.body)
                        }
                    } catch LanClipError.timeout {
                        break
                    }
                }
            }
        }

        // 6. 优雅发送 bye
        let bye = ClipMessage.of("bye", fields: ["s": sNonce, "c": cNonce])
        try? await writeMessage(conn: conn, channel: channel, message: bye, timeout: 0.6)

        // 若 currentPath 拿不到解析后的地址，回退使用目标本身的 host:port，确保成功地址必被缓存
        let resolvedAddr = conn.resolvedRemoteAddress() ?? target.fallbackHostPortString

        return LanSyncResult(
            peerName: peerName,
            peerId: peerId,
            resolvedAddress: resolvedAddr,
            receivedClips: receivedClips,
            pushedAcked: pushedAcked,
            supersededOutgoing: supersededOutgoing,
            pins: receivedPins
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

/// 带严格超时、`.waiting(NWError)` 精确检测与 4 字节大端长度帧封装的 `NWConnection` 包装器
private final class FramedNWConnection {
    private let connection: NWConnection
    private let queue: DispatchQueue

    private init(connection: NWConnection, queue: DispatchQueue) {
        self.connection = connection
        self.queue = queue
    }

    static func connect(
        to endpoint: NWEndpoint,
        timeout: TimeInterval,
        onWaiting: ((String) -> Void)? = nil
    ) async throws -> FramedNWConnection {
        let queue = DispatchQueue(label: "io.github.wlaina.ifboard.lan.tcp")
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
                let waitReason = lastWaitingDesc
                lock.unlock()
                if let waitReason {
                    finish(.failure(LanClipError.waitingTimeout(waitReason)))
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
                    onWaiting?(desc)
                    // 遇到权限被拒、连接被拒、主机/网络不可达等确定性错误时立刻放弃，不再空等超时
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
                    if let error {
                        finish(.failure(LanClipClient.classifyFailedError(error)))
                        return
                    }
                    if isComplete {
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
                if let error {
                    finish(.failure(LanClipClient.classifyFailedError(error)))
                } else {
                    finish(.success(()))
                }
            })
        }
    }
}
