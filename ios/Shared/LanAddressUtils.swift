import Foundation

/// 局域网地址解析与 IPv4 子网判断工具（纯 Foundation，无 Network/UIKit 依赖，可直接在 SwiftPM 单测中验证）
public struct IPv4SubnetInfo: Equatable {
    public let interfaceName: String
    public let address: String
    public let netmask: String
    public let prefixLength: Int
    public let networkAddress: String
    public let isWiFi: Bool

    public init(
        interfaceName: String,
        address: String,
        netmask: String,
        prefixLength: Int,
        networkAddress: String,
        isWiFi: Bool
    ) {
        self.interfaceName = interfaceName
        self.address = address
        self.netmask = netmask
        self.prefixLength = prefixLength
        self.networkAddress = networkAddress
        self.isWiFi = isWiFi
    }

    /// 例如 `172.29.68.105/24（网段 172.29.68.0/24）`
    public var summary: String {
        "\(address)/\(prefixLength)（网段 \(networkAddress)/\(prefixLength)）"
    }

    /// 判断某个 IPv4 地址是否落在本接口的子网内
    public func contains(ipv4 candidate: String) -> Bool {
        guard let a = LanAddressUtils.parseIPv4(address),
              let m = LanAddressUtils.parseIPv4(netmask),
              let c = LanAddressUtils.parseIPv4(candidate) else {
            return false
        }
        return (a & m) == (c & m)
    }
}

public enum LanAddressUtils {
    public static let defaultPort: UInt16 = 47321

    /// 解析 `host:port`、`[ipv6]:port` 或纯 `host`（默认端口 47321）
    public static func parseHostPort(_ raw: String, defaultPort: UInt16 = defaultPort) -> (host: String, port: UInt16)? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if trimmed.hasPrefix("["), let closeIdx = trimmed.firstIndex(of: "]") {
            let host = String(trimmed[trimmed.index(after: trimmed.startIndex)..<closeIdx])
            guard !host.isEmpty else { return nil }
            let rest = trimmed[trimmed.index(after: closeIdx)...]
            if rest.hasPrefix(":"), let port = UInt16(rest.dropFirst()), port > 0 {
                return (host, port)
            }
            return (host, defaultPort)
        }
        let colonParts = trimmed.split(separator: ":", omittingEmptySubsequences: false)
        if colonParts.count == 2,
           !colonParts[0].isEmpty,
           let port = UInt16(colonParts[1]),
           port > 0 {
            return (String(colonParts[0]), port)
        }
        if colonParts.count == 1 {
            return (trimmed, defaultPort)
        }
        return nil
    }

    /// 规范化 `host:port` 字符串（IPv6 自动加方括号）
    public static func formatHostPort(host: String, port: UInt16) -> String {
        let clean = host.trimmingCharacters(in: .whitespacesAndNewlines)
        if clean.contains(":") && !clean.hasPrefix("[") {
            return "[\(clean)]:\(port)"
        }
        return "\(clean):\(port)"
    }

    /// 解析点分十进制 IPv4 为无符号 32 位主机序整数
    public static func parseIPv4(_ str: String) -> UInt32? {
        let parts = str.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        var result: UInt32 = 0
        for part in parts {
            guard let octet = UInt8(part) else { return nil }
            result = (result << 8) | UInt32(octet)
        }
        return result
    }

    /// 无符号 32 位主机序整数转点分十进制 IPv4
    public static func formatIPv4(_ value: UInt32) -> String {
        let a = (value >> 24) & 0xFF
        let b = (value >> 16) & 0xFF
        let c = (value >> 8) & 0xFF
        let d = value & 0xFF
        return "\(a).\(b).\(c).\(d)"
    }

    /// 由子网掩码计算 CIDR 前缀长度（连续高位 1 的个数）
    public static func prefixLength(netmask: UInt32) -> Int {
        var mask = netmask
        var bits = 0
        while (mask & 0x8000_0000) != 0 {
            bits += 1
            mask <<= 1
        }
        return bits
    }

    /// 根据接口名、IPv4 与掩码构造 `IPv4SubnetInfo`
    public static func makeSubnetInfo(interfaceName: String, address: String, netmask: String) -> IPv4SubnetInfo? {
        guard let ipVal = parseIPv4(address),
              let maskVal = parseIPv4(netmask) else {
            return nil
        }
        let prefix = prefixLength(netmask: maskVal)
        let network = formatIPv4(ipVal & maskVal)
        let isWiFi = (interfaceName == "en0")
        return IPv4SubnetInfo(
            interfaceName: interfaceName,
            address: address,
            netmask: netmask,
            prefixLength: prefix,
            networkAddress: network,
            isWiFi: isWiFi
        )
    }

    /// 判断目标主机（IPv4）是否与任一给定子网处于同一网段
    public static func subnetRelation(forHost host: String, localSubnets: [IPv4SubnetInfo]) -> String {
        guard parseIPv4(host) != nil else { return "非 IPv4 地址" }
        guard !localSubnets.isEmpty else { return "未获取到本机局域网接口" }
        if let matched = localSubnets.first(where: { $0.contains(ipv4: host) }) {
            return "与本机 \(matched.interfaceName) 同网段"
        }
        let wifi = localSubnets.first(where: { $0.isWiFi }) ?? localSubnets.first!
        return "与本机 \(wifi.interfaceName)（\(wifi.networkAddress)/\(wifi.prefixLength)）不同网段"
    }
}
