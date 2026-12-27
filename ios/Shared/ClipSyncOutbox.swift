import Foundation

/// 等待重发的剪贴板条目（重发时保留原 id 和时间戳，接收方按 id 去重）
public struct PendingOutgoingClip: Equatable, Codable {
    public static let maxMemoryBytes = 4 * 1024 * 1024
    public static let maxPersistTextBytes = 64 * 1024

    public let id: String
    public let mime: String
    public let data: Data
    public let hash: String
    public let timestampMs: Int64

    public init(id: String, mime: String, data: Data, hash: String, timestampMs: Int64) {
        self.id = id
        self.mime = mime
        self.data = data
        self.hash = hash
        self.timestampMs = timestampMs
    }

    /// 键盘扩展容易被系统回收，小体积纯文本才持久化到 SharedSettings
    public var isPersistableText: Bool {
        mime == "text/plain" && data.count <= Self.maxPersistTextBytes
    }

    public func encoded() -> Data? {
        try? JSONEncoder().encode(self)
    }

    public static func decode(_ raw: Data) -> PendingOutgoingClip? {
        try? JSONDecoder().decode(PendingOutgoingClip.self, from: raw)
    }
}

/// 剪贴板待发箱与局域网阶梯退避状态机（纯 Foundation，时间与网络标识由外部传入）
public struct ClipSyncOutbox: Equatable {
    public static let defaultFreshWindowMs: Int64 = 30 * 60 * 1000
    public static let retryStepsMs: [Int64] = [15_000, 30_000, 60_000, 120_000]
    public static let sameCopyWindowMs: Int64 = 10_000
    public static let maxMemoryBytes: Int = PendingOutgoingClip.maxMemoryBytes

    public private(set) var pending: PendingOutgoingClip?
    public private(set) var pendingFailCount: Int = 0
    public private(set) var pendingNextRetryMs: Int64 = 0
    public private(set) var pendingNetworkKey: String?

    public private(set) var lanFailCount: Int = 0
    public private(set) var lanLastFailMs: Int64 = 0
    public private(set) var lanFailNetworkKey: String?

    public init() {}

    /// 阶梯退避：15 → 30 → 60 → 120 秒封顶
    public static func backoffDelayMs(failCount: Int) -> Int64 {
        guard failCount > 0 else { return 0 }
        let idx = min(failCount - 1, retryStepsMs.count - 1)
        return retryStepsMs[idx]
    }

    /// 由活跃 IPv4 接口列表计算网段指纹与是否存在局域网接口（纯移动数据时 hasLan 为 false）
    public static func networkSnapshot(from interfaces: [IPv4SubnetInfo]) -> (networkKey: String, hasLan: Bool) {
        var keyParts: [String] = []
        var hasLan = false
        for iface in interfaces {
            let name = iface.interfaceName
            // 忽略苹果内部点对点接口，避免干扰网段指纹和局域网判断
            if name.hasPrefix("awdl") || name.hasPrefix("llw") { continue }
            keyParts.append("\(name):\(iface.networkAddress)/\(iface.prefixLength)")
            if !name.hasPrefix("pdp_ip") && !iface.address.hasPrefix("169.254.") {
                hasLan = true
            }
        }
        keyParts.sort()
        return (keyParts.joined(separator: ","), hasLan)
    }

    /// 放入最新待发条目：新复制的替换旧的；超过 4 MB 不常驻内存但仍清掉旧待发，避免旧内容覆盖新内容
    @discardableResult
    public mutating func enqueue(
        id: String,
        mime: String,
        data: Data,
        hash: String,
        timestampMs: Int64
    ) -> PendingOutgoingClip? {
        guard data.count <= Self.maxMemoryBytes else {
            clearPending()
            return nil
        }
        // 读剪贴板和开始同步时会各放一次，算同一条；隔久了再复制同样的内容是新的一条，要用新时间
        if let existing = pending, existing.hash == hash, abs(timestampMs - existing.timestampMs) <= Self.sameCopyWindowMs {
            pendingFailCount = 0
            pendingNextRetryMs = 0
            pendingNetworkKey = nil
            return existing
        }
        let item = PendingOutgoingClip(id: id, mime: mime, data: data, hash: hash, timestampMs: timestampMs)
        pending = item
        pendingFailCount = 0
        pendingNextRetryMs = 0
        pendingNetworkKey = nil
        return item
    }

    /// 从持久化恢复小文本待发条目；已过期或已有更新内容时拒绝恢复
    @discardableResult
    public mutating func restorePersisted(
        _ item: PendingOutgoingClip,
        nowMs: Int64,
        latestClipTs: Int64,
        freshWindowMs: Int64 = defaultFreshWindowMs
    ) -> Bool {
        guard item.isPersistableText else { return false }
        guard nowMs - item.timestampMs <= freshWindowMs else { return false }
        guard !(latestClipTs > item.timestampMs) else { return false }
        if let existing = pending, existing.timestampMs >= item.timestampMs {
            return false
        }
        pending = item
        pendingFailCount = 0
        pendingNextRetryMs = 0
        pendingNetworkKey = nil
        return true
    }

    /// 取出当前待发条目（原 id 和原 ts 不变）；超过 30 分钟或已有更新内容时丢弃
    public mutating func pendingForSend(
        nowMs: Int64,
        latestClipTs: Int64,
        freshWindowMs: Int64 = defaultFreshWindowMs
    ) -> PendingOutgoingClip? {
        guard let item = pending else { return nil }
        if nowMs - item.timestampMs > freshWindowMs || latestClipTs > item.timestampMs {
            clearPending()
            return nil
        }
        return item
    }

    /// 供每秒轮询纯内存判断是否到点重试（不做任何网络枚举或读盘）
    public mutating func shouldAutoRetryPending(
        nowMs: Int64,
        latestClipTs: Int64,
        freshWindowMs: Int64 = defaultFreshWindowMs
    ) -> Bool {
        guard let item = pending else { return false }
        if nowMs - item.timestampMs > freshWindowMs || latestClipTs > item.timestampMs {
            clearPending()
            return false
        }
        let maxStep = Self.retryStepsMs.last ?? 120_000
        // 时钟往回调过时不至于长时间卡住不重试
        if pendingNextRetryMs - nowMs > maxStep {
            return true
        }
        return nowMs >= pendingNextRetryMs
    }

    /// 送达后清理待发；只清匹配 id 的条目，避免旧条目的异步回调误清更新的待发
    @discardableResult
    public mutating func markDelivered(id: String) -> Bool {
        guard pending?.id == id else { return false }
        clearPending()
        return true
    }

    /// 记录发送失败并推进重试间隔；旧条目的失败结果不影响更新的待发
    public mutating func recordSendFailure(id: String, nowMs: Int64, networkKey: String?) {
        guard pending?.id == id else { return }
        if let networkKey, let prev = pendingNetworkKey, prev != networkKey {
            pendingFailCount = 1
        } else {
            pendingFailCount = min(pendingFailCount + 1, Self.retryStepsMs.count)
        }
        pendingNetworkKey = networkKey
        pendingNextRetryMs = nowMs + Self.backoffDelayMs(failCount: pendingFailCount)
    }

    /// 收到远端非 quiet 条目时调用：严格更新则丢掉旧待发
    @discardableResult
    public mutating func onRemoteReceived(ts: Int64) -> Bool {
        guard let item = pending, ts > item.timestampMs else { return false }
        clearPending()
        return true
    }

    /// 网络标识变化时清零待发与局域网退避，立刻重试
    @discardableResult
    public mutating func noteNetwork(networkKey: String) -> Bool {
        var changed = false
        if let prev = lanFailNetworkKey, prev != networkKey {
            lanFailCount = 0
            lanLastFailMs = 0
            lanFailNetworkKey = nil
            changed = true
        }
        if let prev = pendingNetworkKey, prev != networkKey {
            pendingFailCount = 0
            pendingNextRetryMs = 0
            pendingNetworkKey = nil
            changed = true
        }
        return changed
    }

    /// 刚连上通道时立刻允许重发
    public mutating func onConnected() {
        pendingFailCount = 0
        pendingNextRetryMs = 0
        pendingNetworkKey = nil
    }

    /// 判断当前是否应尝试局域网：纯移动数据直接跳过；换网或到期立即放行
    public func shouldAttemptLan(
        nowMs: Int64,
        force: Bool,
        networkKey: String,
        hasLanInterface: Bool
    ) -> Bool {
        guard hasLanInterface else { return false }
        if force { return true }
        guard lanFailCount > 0, lanLastFailMs > 0 else { return true }
        if let prev = lanFailNetworkKey, prev != networkKey { return true }
        if nowMs < lanLastFailMs { return true }
        return (nowMs - lanLastFailMs) >= Self.backoffDelayMs(failCount: lanFailCount)
    }

    /// 记录局域网连接结果，维护阶梯退避
    public mutating func recordLanResult(connected: Bool, nowMs: Int64, networkKey: String) {
        if connected {
            lanFailCount = 0
            lanLastFailMs = 0
            lanFailNetworkKey = nil
            return
        }
        if let prev = lanFailNetworkKey, prev != networkKey {
            lanFailCount = 1
        } else {
            lanFailCount = min(lanFailCount + 1, Self.retryStepsMs.count)
        }
        lanLastFailMs = nowMs
        lanFailNetworkKey = networkKey
    }

    public mutating func clearPending() {
        pending = nil
        pendingFailCount = 0
        pendingNextRetryMs = 0
        pendingNetworkKey = nil
    }

    /// 关闭同步或更换配对码时清空全部待发与退避状态
    public mutating func clearAll() {
        clearPending()
        lanFailCount = 0
        lanLastFailMs = 0
        lanFailNetworkKey = nil
    }
}
