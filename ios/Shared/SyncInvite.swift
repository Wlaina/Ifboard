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

        if rawRelay.contains("://") {
            var url = rawRelay
            while url.hasSuffix("/") {
                url.removeLast()
            }
            guard url.contains("://"), RelayClient.normalize(url) != nil else { return nil }
            return Parsed(code: code, relay: url)
        }

        var relay = rawRelay
        while relay.hasSuffix("/") {
            relay.removeLast()
        }
        if relay.isEmpty {
            return Parsed(code: code, relay: nil)
        }

        let url = "https://\(relay)"
        guard RelayClient.normalize(url) != nil else { return nil }
        return Parsed(code: code, relay: url)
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
