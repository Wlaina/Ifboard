import Foundation

/// 中继（Cloudflare 的 cloudflare/relay，或自己部署的 server），与安卓 ClipRelay.kt、Windows Relay.cs 协议相同：
///   wss://<中转地址>/v1/<room>?dev=<设备号>，room = hex(HMAC(root, "room"))
///   二进制帧 = 一条加密消息（与 WebDAV 中转同一个信封）；
///   连上后中转先补发其他设备的最后一条，再发文本 "replayed"；发 "sync" 可要求重新补发；"ping" → "pong" 保活。
/// 只在「主 App 在前台」或「键盘开着」时保持连接（实时收发），退到后台 / 键盘收起即 `close()`。
/// 一条 WebSocket 只占几十 KB，不会碰到键盘扩展的内存上限。
final class RelayClient {
    /// 单条密文上限（与中转一致）
    static let maxMessageBytes = 1024 * 1024
    static let confirmBaseTimeout: TimeInterval = 8.0
    static let confirmBytesPerSecond: Double = 50_000.0
    private static let pingInterval: UInt64 = 45 * 1_000_000_000

    /// 发送后等 "pong" 确认的超时：8 秒 + 数据大小 / 50KB 每秒
    static func confirmTimeout(bytes: Int) -> TimeInterval {
        confirmBaseTimeout + Double(max(0, bytes)) / confirmBytesPerSecond
    }

    /// 中转发送确认结果：键盘预算较短时可返回 `.pending`，后台继续等完整确认超时
    enum SendResult: Sendable {
        case confirmed
        case failed
        case pending(Task<Bool, Never>)
    }

    private final class ConfirmGate: @unchecked Sendable {
        private let lock = NSLock()
        private var continuation: CheckedContinuation<SendResult, Never>?

        init(_ continuation: CheckedContinuation<SendResult, Never>) {
            self.continuation = continuation
        }

        func finish(_ result: SendResult) {
            lock.lock()
            let cont = continuation
            continuation = nil
            lock.unlock()
            cont?.resume(returning: result)
        }
    }

    private struct PongWaiter {
        let id: UInt64
        let targetPong: UInt64
        let resolve: (Bool) -> Void
    }

    /// 用户填的地址（https://… 或 wss://…，可省略协议）→ 规范化的 wss 基址；不合法返回 nil
    static func normalize(_ raw: String?) -> String? {
        guard var s = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !s.isEmpty else { return nil }
        var scheme = "wss://"
        if let r = s.range(of: "://") {
            switch s[..<r.lowerBound].lowercased() {
            case "https", "wss": break
            case "http", "ws": scheme = "ws://"
            default: return nil
            }
            s = String(s[r.upperBound...])
        }
        while s.hasSuffix("/") { s.removeLast() }
        // 从浏览器复制时常带着 /health：检查页不是地址的一部分
        if s.hasSuffix("/health") { s.removeLast(7) }
        while s.hasSuffix("/") { s.removeLast() }
        guard !s.isEmpty else { return nil }
        s = scheme + s
        guard !s.contains(where: { $0.isWhitespace }),
              let url = URLComponents(string: s), let host = url.host, !host.isEmpty,
              url.user == nil, url.query == nil, url.fragment == nil else { return nil }
        // 不加密的地址只许是局域网里的
        if s.hasPrefix("ws://"), !WebDavUrlValidator.isLocalNetworkHost(host) { return nil }
        // 自建地址的密钥不完整时，不能当成 Cloudflare 地址
        if url.path.contains("/ifboard/"), !SyncInvite.isSelfHosted(url.path) { return nil }
        return s
    }

    static func endpointURL(base: String, room: String, dev: String) -> String {
        "\(base)/v1/\(room)?dev=\(dev.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? dev)"
    }

    /// 解析中转文本帧：`"xfer <xid>"` 返回 `<xid>`，其余返回 `nil`
    static func parseXferNotice(_ text: String) -> String? {
        guard text.hasPrefix("xfer ") else { return nil }
        let xid = text.dropFirst(5).trimmingCharacters(in: .whitespacesAndNewlines)
        return xid.isEmpty ? nil : xid
    }

    /// 长连接建立成功（收到首次 `"replayed"`）：调用方据此立即补查待收文件等
    var onConnected: (() -> Void)?

    /// 长连接断开（之前是连着的）：调用方据此重连
    var onDisconnected: (() -> Void)?

    /// 收到一条密文；第二个参数 = 是否为刚连上 / sync 时的补发（调用方据此判断是否比本机剪贴板更新）
    var onMessage: ((Data, Bool) -> Void)?

    /// 收到中转文本帧 `"files"`：别的设备刚写入了 Cloudflare 文件存储（词库 / 设置）
    var onFilesChanged: (() -> Void)?

    /// 收到中转文本帧 `"pins"`：别的设备改了剪贴板的固定条目
    var onPinsChanged: (() -> Void)?

    /// 收到中转文本帧 `"xfer <xid>"`：有设备经云中转给本机发了文件
    var onXferNotice: ((String) -> Void)?

    private let lock = NSLock()
    private var session: URLSession?
    private var task: URLSessionWebSocketTask?
    private var endpoint: String?
    private var replaying = true
    private var replayDone = false
    private var open = false
    private var pingTask: Task<Void, Never>?
    private var sentPings: UInt64 = 0
    private var recvPongs: UInt64 = 0
    private var nextWaiterId: UInt64 = 0
    private var pongWaiters: [PongWaiter] = []

    deinit {
        close()
    }

    var isConnected: Bool {
        lock.lock(); defer { lock.unlock() }
        return open && task != nil
    }

    /// 连上中转并等补发结束（收到 "replayed"）。已连着时发 "sync" 重新补发，超时说明连接已死则重连一次。
    /// 返回 true = 中转可用（已补收完）。
    func connectAndCatchUp(base: String, room: String, dev: String, timeout: TimeInterval) async -> Bool {
        let url = Self.endpointURL(base: base, room: room, dev: dev)
        lock.lock()
        let reuse = task != nil && open && endpoint == url
        lock.unlock()

        if reuse {
            if await requestSync(timeout: timeout) { return true }
            close() // 连接已死（键盘在后台被挂起过等）：重连
        } else {
            close()
        }
        return await openAndWait(url: url, timeout: timeout)
    }

    private func requestSync(timeout: TimeInterval) async -> Bool {
        lock.lock()
        replaying = true
        replayDone = false
        let t = task
        lock.unlock()
        guard let t else { return false }
        do {
            try await t.send(.string("sync"))
        } catch {
            return false
        }
        return await waitReplayDone(timeout: timeout)
    }

    private func openAndWait(url: String, timeout: TimeInterval) async -> Bool {
        guard let u = URL(string: url) else { return false }
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = timeout
        let s = URLSession(configuration: config)
        let t = s.webSocketTask(with: u)
        t.maximumMessageSize = Self.maxMessageBytes + 4096
        lock.lock()
        let oldWaiters = pongWaiters
        session = s
        task = t
        endpoint = url
        replaying = true
        replayDone = false
        open = true
        sentPings = 0
        recvPongs = 0
        pongWaiters.removeAll()
        lock.unlock()
        for w in oldWaiters { w.resolve(false) }
        t.resume()
        receiveLoop(t)
        startPing(t)
        let ok = await waitReplayDone(timeout: timeout)
        if !ok {
            close()
        } else {
            onConnected?()
        }
        return ok
    }

    private func waitReplayDone(timeout: TimeInterval) async -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            lock.lock()
            let done = replayDone
            let alive = open
            lock.unlock()
            if done { return true }
            if !alive { return false }
            try? await Task.sleep(nanoseconds: 50_000_000)
        }
        return false
    }

    private func receiveLoop(_ t: URLSessionWebSocketTask) {
        t.receive { [weak self] result in
            guard let self else { return }
            self.lock.lock()
            let current = self.task === t
            self.lock.unlock()
            guard current else { return }
            switch result {
            case .failure:
                self.markClosed(t)
            case .success(let message):
                switch message {
                case .string(let text):
                    if text == "pong" {
                        self.handlePong(for: t)
                    } else if text == "replayed" {
                        self.lock.lock()
                        self.replaying = false
                        self.replayDone = true
                        self.lock.unlock()
                    } else if text == "files" {
                        self.onFilesChanged?()
                        self.onPinsChanged?() // 旧版中转没有单独的 "pins" 通知
                    } else if text == "pins" {
                        self.onPinsChanged?()
                    } else if let xid = Self.parseXferNotice(text) {
                        self.onXferNotice?(xid)
                    }
                case .data(let data):
                    self.lock.lock()
                    let replay = self.replaying
                    self.lock.unlock()
                    if !data.isEmpty && data.count <= Self.maxMessageBytes {
                        self.onMessage?(data, replay)
                    }
                @unknown default:
                    break
                }
                self.receiveLoop(t)
            }
        }
    }

    private func startPing(_ t: URLSessionWebSocketTask) {
        pingTask?.cancel()
        pingTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: Self.pingInterval)
                guard let self, !Task.isCancelled else { return }
                self.lock.lock()
                let current = self.task === t && self.open
                if current {
                    // 保活 ping 同样计入序号，防止它的 pong 提前满足后面发数据的确认等待
                    self.sentPings += 1
                }
                self.lock.unlock()
                guard current else { return }
                t.send(.string("ping")) { [weak self] error in
                    if error != nil { self?.markClosed(t) }
                }
            }
        }
    }

    private func handlePong(for t: URLSessionWebSocketTask) {
        var ready: [PongWaiter] = []
        lock.lock()
        guard task === t else {
            lock.unlock()
            return
        }
        recvPongs += 1
        let nowPongs = recvPongs
        var remain: [PongWaiter] = []
        for w in pongWaiters {
            if w.targetPong <= nowPongs {
                ready.append(w)
            } else {
                remain.append(w)
            }
        }
        pongWaiters = remain
        lock.unlock()
        for w in ready { w.resolve(true) }
    }

    private func markClosed(_ t: URLSessionWebSocketTask) {
        lock.lock()
        let wasOpen = task === t && open
        var waiters: [PongWaiter] = []
        if task === t {
            open = false
            waiters = pongWaiters
            pongWaiters.removeAll()
        }
        lock.unlock()
        for w in waiters { w.resolve(false) }
        if wasOpen { onDisconnected?() }
    }

    /// 确认超时或写入失败：关闭半死连接并通知上层重连
    private func failAndDisconnect(_ t: URLSessionWebSocketTask) {
        lock.lock()
        guard task === t else {
            lock.unlock()
            return
        }
        let s = session
        let wasOpen = open
        let waiters = pongWaiters
        let pt = pingTask
        task = nil
        session = nil
        endpoint = nil
        open = false
        replayDone = false
        sentPings = 0
        recvPongs = 0
        pongWaiters.removeAll()
        pingTask = nil
        lock.unlock()

        pt?.cancel()
        t.cancel(with: .goingAway, reason: nil)
        s?.invalidateAndCancel()
        for w in waiters { w.resolve(false) }
        if wasOpen { onDisconnected?() }
    }

    /// 发送一条密文并紧接着发 "ping" 等 "pong" 确认连接活着。
    /// `waitLimit` 短于完整确认超时时，到期返回 `.pending(task)`，后台继续等待直到收到 pong 或超时断连。
    func sendAndConfirm(_ sealed: Data, waitLimit: TimeInterval? = nil) async -> SendResult {
        guard sealed.count <= Self.maxMessageBytes else { return .failed }
        lock.lock()
        let t = open ? task : nil
        lock.unlock()
        guard let t else { return .failed }
        do {
            try await t.send(.data(sealed))
        } catch {
            failAndDisconnect(t)
            return .failed
        }

        lock.lock()
        guard task === t && open else {
            lock.unlock()
            return .failed
        }
        sentPings += 1
        let targetPong = sentPings
        lock.unlock()

        do {
            try await t.send(.string("ping"))
        } catch {
            failAndDisconnect(t)
            return .failed
        }

        let fullTimeout = Self.confirmTimeout(bytes: sealed.count)
        let confirmTask = Task<Bool, Never> { [weak self] in
            guard let self else { return false }
            return await self.waitForPong(task: t, target: targetPong, timeout: fullTimeout)
        }

        if let limit = waitLimit, limit < fullTimeout {
            return await awaitConfirm(confirmTask, limit: limit)
        }
        return await confirmTask.value ? .confirmed : .failed
    }

    private func waitForPong(task t: URLSessionWebSocketTask, target: UInt64, timeout: TimeInterval) async -> Bool {
        await withCheckedContinuation { cont in
            lock.lock()
            guard self.task === t && self.open else {
                lock.unlock()
                cont.resume(returning: false)
                return
            }
            if self.recvPongs >= target {
                lock.unlock()
                cont.resume(returning: true)
                return
            }
            let wid = nextWaiterId
            nextWaiterId += 1
            let timer = Task { [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(max(0.1, timeout) * 1_000_000_000))
                guard let self, !Task.isCancelled else { return }
                self.lock.lock()
                let stillWaiting = self.pongWaiters.contains(where: { $0.id == wid })
                self.lock.unlock()
                if stillWaiting {
                    self.failAndDisconnect(t)
                }
            }
            pongWaiters.append(PongWaiter(id: wid, targetPong: target) { ok in
                timer.cancel()
                cont.resume(returning: ok)
            })
            lock.unlock()
        }
    }

    private func awaitConfirm(_ confirmTask: Task<Bool, Never>, limit: TimeInterval) async -> SendResult {
        guard limit > 0 else { return .pending(confirmTask) }
        return await withCheckedContinuation { cont in
            let gate = ConfirmGate(cont)
            let timerTask = Task {
                try? await Task.sleep(nanoseconds: UInt64(limit * 1_000_000_000))
                gate.finish(.pending(confirmTask))
            }
            Task {
                let ok = await confirmTask.value
                timerTask.cancel()
                gate.finish(ok ? .confirmed : .failed)
            }
        }
    }

    /// 发送一条密文并等到 "pong" 确认；没连上、超过上限或确认超时返回 false
    func send(_ sealed: Data) async -> Bool {
        if case .confirmed = await sendAndConfirm(sealed, waitLimit: nil) {
            return true
        }
        return false
    }

    func close() {
        lock.lock()
        let t = task
        let s = session
        let waiters = pongWaiters
        let pt = pingTask
        task = nil
        session = nil
        endpoint = nil
        open = false
        replayDone = false
        sentPings = 0
        recvPongs = 0
        pongWaiters.removeAll()
        pingTask = nil
        lock.unlock()
        pt?.cancel()
        t?.cancel(with: .normalClosure, reason: nil)
        s?.invalidateAndCancel()
        for w in waiters { w.resolve(false) }
    }
}
