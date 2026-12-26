import Foundation

/// 给其他设备用的「配对信息」= `配对码@中转地址`，一次填好两样；只有配对码也认。
/// 与安卓端 `SyncInvite.kt`、Windows 端 `SyncInvite.cs` 规则完全一致。
public enum SyncInvite {
    public struct Parsed: Equatable {
        public let code: String
        public let relay: String?

        public init(code: String, relay: String?) {
            self.code = code
            self.relay = relay
        }
    }

    /// 自建中继的地址是 `https://域名/ifboard/<64 位密钥>`，固定路径随配对信息一起传给其他设备
    public static func isSelfHosted(_ url: String) -> Bool {
        url.range(of: "/ifboard/[0-9a-f]{64}/?$", options: .regularExpression) != nil
    }

    /// 只填域名（可带端口）→ `https://域名`；带了路径、密钥或公网 `http://` 返回 `nil`
    public static func serverOrigin(_ input: String) -> String? {
        let raw = input.trimmingCharacters(in: .whitespacesAndNewlines)
        var host = raw.range(of: "://").map { String(raw[$0.upperBound...]) } ?? raw
        while host.hasSuffix("/") { host.removeLast() }
        guard !host.isEmpty, !host.contains(where: { $0.isWhitespace || "/\\@?#".contains($0) }),
              let wss = RelayClient.normalize(raw) else { return nil }
        let origin = CloudStoreAccess.httpsBase(fromRelayBase: wss).lowercased()
        let defaultPort = origin.hasPrefix("https://") ? ":443" : ":80"
        return origin.hasSuffix(defaultPort) ? String(origin.dropLast(defaultPort.count)) : origin
    }

    public static func selfHostedUrl(origin: String, key: String) -> String? {
        let url = "\(origin)/ifboard/\(key)"
        return key.count == 64 && isSelfHosted(url) ? url : nil
    }

    /// 拆成服务器和密钥；不是自建地址返回 `nil`
    public static func splitSelfHosted(_ url: String) -> (origin: String, key: String)? {
        guard isSelfHosted(url), let r = url.range(of: "/ifboard/", options: .backwards) else { return nil }
        return (String(url[..<r.lowerBound]), url[r.upperBound...].filter { $0 != "/" })
    }

    /// 界面上显示用，不露出密钥
    public static func masked(_ url: String) -> String {
        splitSelfHosted(url).map { "\($0.origin)/ifboard/…" } ?? url
    }

    /// 格式化配对信息：有中转地址时去掉协议前缀与末尾斜杠，输出 `配对码@中转地址`；否则只返回配对码。
    public static func format(code: String, relay: String?) -> String {
        let host = stripRelayPrefix(relay)
        return host.isEmpty ? code : "\(code)@\(host)"
    }

    /// 解析配对码或 `配对码@中转地址`；格式不对返回 `nil`。
    public static func parse(_ input: String) -> Parsed? {
        let compact = String(input.filter { !$0.isWhitespace })
        let code: String
        let rawRelay: String
        if let atIdx = compact.firstIndex(of: "@") {
            code = String(compact[..<atIdx])
            rawRelay = String(compact[compact.index(after: atIdx)...])
        } else {
            code = compact
            rawRelay = ""
        }

        guard PairingCode.parse(code) != nil else { return nil }

        if rawRelay.allSatisfy({ $0 == "/" }) {
            return Parsed(code: code, relay: nil)
        }
        guard let wss = RelayClient.normalize(rawRelay) else { return nil }
        return Parsed(code: code, relay: CloudStoreAccess.httpsBase(fromRelayBase: wss))
    }

    private static func stripRelayPrefix(_ relay: String?) -> String {
        guard var s = relay?.trimmingCharacters(in: .whitespacesAndNewlines), !s.isEmpty else {
            return ""
        }
        while s.hasSuffix("/") {
            s.removeLast()
        }
        let lower = s.lowercased()
        if lower.hasPrefix("wss://") {
            s = String(s.dropFirst(6))
        } else if lower.hasPrefix("https://") {
            s = String(s.dropFirst(8))
        }
        while s.hasSuffix("/") {
            s.removeLast()
        }
        return s
    }
}
