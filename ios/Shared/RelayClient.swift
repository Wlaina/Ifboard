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
    private static let pingInterval: UInt64 = 45 * 1_000_000_000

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
                    if text == "replayed" {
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
