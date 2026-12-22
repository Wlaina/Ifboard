import CryptoKit
import Foundation

/// 剪贴板固定条目的同步文档（安卓 `PinDoc.kt`、Windows `PinDoc.cs` 相同）。
///
/// 每条固定的文字记一行：内容、固定还是取消、最后改动时间。两份合并时逐条取较新的一方，
/// 取消固定和删除也留下记号，否则别的设备会把它又带回来。
/// JSON：`{"v":1,"items":{"<键>":{"t":"文字","p":true,"ts":毫秒}, "<键>":{"p":false,"d":true,"ts":毫秒}}}`，
/// 键 = SHA-256(文字) 的前 32 位小写十六进制。存到云端时整份用配对码派生的钥匙加密。
public struct PinDoc: Codable, Equatable {
    public struct Record: Codable, Equatable {
        /// 文字；取消固定后不再保留
        public var t: String?
        /// 固定中
        public var p: Bool
        /// 不只是取消固定，而是删除了
        public var d: Bool?
        public var ts: Int64

        public init(t: String? = nil, p: Bool, d: Bool? = nil, ts: Int64) {
            self.t = t
            self.p = p
            self.d = d
            self.ts = ts
        }

        public var deleted: Bool { d == true }
    }

    /// 太长的不同步（一般是整篇文章），只留在本机
    public static let maxTextBytes = 64 * 1024
    public static let maxLive = 500
    /// 取消 / 删除的记号保留多久
    public static let tombstoneMs: Int64 = 180 * 24 * 60 * 60 * 1000

    public var v: Int = 1
    public var items: [String: Record] = [:]

    public init(items: [String: Record] = [:]) {
        self.items = items
    }

    public static func key(for text: String) -> String {
        let hex = SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
        return String(hex.prefix(32))
    }

    public static func syncable(_ text: String) -> Bool {
        !text.isEmpty && text.utf8.count <= maxTextBytes
    }

    public var liveCount: Int { items.values.reduce(0) { $0 + ($1.p ? 1 : 0) } }

    public mutating func setPinned(_ text: String, nowMs: Int64) {
        guard Self.syncable(text), liveCount < Self.maxLive else { return }
        let k = Self.key(for: text)
        items[k] = Record(t: text, p: true, ts: max(nowMs, (items[k]?.ts ?? 0) + 1))
    }

    /// 没固定过的不用记
    public mutating func setUnpinned(_ text: String, deleted: Bool, nowMs: Int64) {
        let k = Self.key(for: text)
        guard let old = items[k], old.p else { return }
        items[k] = Record(p: false, d: deleted ? true : nil, ts: max(nowMs, old.ts + 1))
    }

    /// 加进本来就固定着、但文档里还没有的（升级前固定的）
    public mutating func adopt(_ text: String, ts: Int64) {
        guard Self.syncable(text), liveCount < Self.maxLive else { return }
        let k = Self.key(for: text)
        if items[k] == nil { items[k] = Record(t: text, p: true, ts: ts) }
    }

    /// 逐条取较新的；时间相同时固定优先。过期的记号顺便丢掉
    public static func merge(_ a: PinDoc, _ b: PinDoc, nowMs: Int64) -> PinDoc {
        var out = a.items
        for (k, rb) in b.items {
            guard let ra = out[k] else { out[k] = rb; continue }
            if rb.ts > ra.ts || (rb.ts == ra.ts && rb.p && !ra.p) { out[k] = rb }
        }
        return PinDoc(items: out.filter { $0.value.p || nowMs - $0.value.ts < tombstoneMs })
    }

    /// 两台设备连上时先比这个，一样就不用再发整份
    public var digest: String {
        let lines = items.keys.sorted().map { k -> String in
            let r = items[k]!
            return "\(k)|\(r.p ? 1 : 0)|\(r.deleted ? 1 : 0)|\(r.ts)"
        }
        let hex = SHA256.hash(data: Data(lines.joined(separator: "\n").utf8)).map { String(format: "%02x", $0) }.joined()
        return String(hex.prefix(16))
    }

    public func encoded() -> Data {
        (try? JSONEncoder().encode(self)) ?? Data("{\"v\":1,\"items\":{}}".utf8)
    }

    public static func decode(_ data: Data?) -> PinDoc? {
        guard let data, let doc = try? JSONDecoder().decode(PinDoc.self, from: data) else { return nil }
        // 固定着却没有文字的是坏数据
        return PinDoc(items: doc.items.filter { !$0.value.p || !($0.value.t ?? "").isEmpty })
    }
}
