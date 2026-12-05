import Foundation

/// Cloudflare 中转（仓库 cloudflare/relay），与安卓 ClipRelay.kt、Windows Relay.cs 协议相同：
///   wss://<中转地址>/v1/<room>?dev=<设备号>，room = hex(HMAC(root, "room"))
///   二进制帧 = 一条加密消息（与 WebDAV 中转同一个信封）；
///   连上后中转先补发其他设备的最后一条，再发文本 "replayed"；发 "sync" 可要求重新补发；"ping" → "pong" 保活。
/// 两种用法：
/// - 键盘（扩展有内存上限、不能后台运行）：`RelayClient.exchange` 短连接，收完补发、推送本机新内容，随即关闭；
/// - 主 App 前台：实例上的长连接（`connectAndCatchUp`），实时收发，退到后台 `close()`。
final class RelayClient {
    /// 单条密文上限（与中转一致）
    static let maxMessageBytes = 1024 * 1024
    private static let pingInterval: UInt64 = 45 * 1_000_000_000

    /// 用户填的地址（https://… 或 wss://…，可省略协议）→ 规范化的 wss 基址；不合法返回 nil
    static func normalize(_ raw: String?) -> String? {
        guard var s = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !s.isEmpty else { return nil }
        while s.hasSuffix("/") { s.removeLast() }
        let lower = s.lowercased()
        if lower.hasPrefix("https://") {
            s = "wss://" + s.dropFirst(8)
        } else if lower.hasPrefix("http://") {
            s = "ws://" + s.dropFirst(7)
        } else if !lower.hasPrefix("wss://") && !lower.hasPrefix("ws://") {
            s = "wss://" + s
        }
        guard let url = URL(string: s), let host = url.host, !host.isEmpty else { return nil }
        return s
    }

    struct ExchangeResult {
        /// 收到了 "replayed"（中转可用）
        var connected = false
        /// 补发的密文（各设备的最后一条）
        var replayed: [Data] = []
        /// 本机内容已经发出
        var pushed = false
    }

    /// 短连接：连上 → 收补发直到 "replayed" → 推送 outgoing（如有）→ 关闭。整个过程不超过 timeout。
    static func exchange(base: String, room: String, dev: String, outgoing: Data?, timeout: TimeInterval) async -> ExchangeResult {
        var result = ExchangeResult()
        guard let url = URL(string: endpointURL(base: base, room: room, dev: dev)) else { return result }
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = timeout
        config.waitsForConnectivity = false
        let session = URLSession(configuration: config)
        let task = session.webSocketTask(with: url)
        task.maximumMessageSize = maxMessageBytes + 4096
        defer {
            task.cancel(with: .normalClosure, reason: nil)
            session.finishTasksAndInvalidate()
        }
        // 超时就取消任务：挂着的 receive() 会立即抛错
        let watchdog = Task {
            try? await Task.sleep(nanoseconds: UInt64(max(0.2, timeout) * 1_000_000_000))
            if !Task.isCancelled { task.cancel(with: .goingAway, reason: nil) }
        }
        defer { watchdog.cancel() }
        task.resume()
        do {
            var total = 0
            while true {
                let msg = try await task.receive()
                switch msg {
                case .string(let text):
                    if text == "replayed" { result.connected = true }
                case .data(let data):
                    total += data.count
                    if !data.isEmpty && data.count <= maxMessageBytes && total <= 4 * maxMessageBytes {
                        result.replayed.append(data)
                    }
                @unknown default:
                    break
                }
                if result.connected { break }
            }
            if let out = outgoing, !out.isEmpty, out.count <= maxMessageBytes {
                try await task.send(.data(out))
                result.pushed = true
            }
        } catch {
            // 超时、断网或中转拒绝：调用方回落到网盘
        }
        return result
    }

    static func endpointURL(base: String, room: String, dev: String) -> String {
        "\(base)/v1/\(room)?dev=\(dev.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? dev)"
    }

    /// 长连接断开（之前是连着的）：主 App 前台据此重连
    var onDisconnected: (() -> Void)?

    /// 收到一条密文；第二个参数 = 是否为刚连上 / sync 时的补发（调用方据此判断是否比本机剪贴板更新）
    var onMessage: ((Data, Bool) -> Void)?

    private let lock = NSLock()
    private var session: URLSession?
    private var task: URLSessionWebSocketTask?
    private var endpoint: String?
    private var replaying = true
    private var replayDone = false
    private var open = false
    private var pingTask: Task<Void, Never>?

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
        session = s
        task = t
        endpoint = url
        replaying = true
        replayDone = false
        open = true
        lock.unlock()
        t.resume()
        receiveLoop(t)
        startPing(t)
        let ok = await waitReplayDone(timeout: timeout)
        if !ok { close() }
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
                    if text == "replayed" {
                        self.lock.lock()
                        self.replaying = false
                        self.replayDone = true
                        self.lock.unlock()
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
                self.lock.unlock()
                guard current else { return }
                t.send(.string("ping")) { [weak self] error in
                    if error != nil { self?.markClosed(t) }
                }
            }
        }
    }

    private func markClosed(_ t: URLSessionWebSocketTask) {
        lock.lock()
        let wasOpen = task === t && open
        if task === t { open = false }
        lock.unlock()
        if wasOpen { onDisconnected?() }
    }

    /// 发送一条密文；没连上或超过上限返回 false
    func send(_ sealed: Data) async -> Bool {
        guard sealed.count <= Self.maxMessageBytes else { return false }
        lock.lock()
        let t = open ? task : nil
        lock.unlock()
        guard let t else { return false }
        do {
            try await t.send(.data(sealed))
            return true
        } catch {
            markClosed(t)
            return false
        }
    }

    func close() {
        lock.lock()
        let t = task
        let s = session
        task = nil
        session = nil
        endpoint = nil
        open = false
        replayDone = false
        lock.unlock()
        pingTask?.cancel()
        pingTask = nil
        t?.cancel(with: .normalClosure, reason: nil)
        s?.invalidateAndCancel()
    }
}
