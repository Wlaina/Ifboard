import Combine
import Darwin
import Foundation
import Network

/// 本地网络授权状态（主 App 启动时主动触发并持续反映在 UI 上）
enum LocalNetworkPermissionState: Equatable {
    case unknown
    case checking
    case granted
    case denied(String)
    case indeterminate(String)

    var title: String {
        switch self {
        case .unknown: return "尚未检测"
        case .checking: return "正在检测…"
        case .granted: return "已授权"
        case .denied: return "未授权（被系统拒绝）"
        case .indeterminate: return "状态未明"
        }
    }

    var isDenied: Bool {
        if case .denied = self { return true }
        return false
    }

    var guidanceText: String? {
        switch self {
        case .denied(let detail):
            return "请在系统「设置 → 隐私与安全性 → 本地网络 → Ifboard」中打开开关，否则局域网直连电脑会被系统拦截。（\(detail)）"
        case .indeterminate(let detail):
            return "若局域网始终连不上，请检查「设置 → 隐私与安全性 → 本地网络 → Ifboard」是否已打开。（\(detail)）"
        default:
            return nil
        }
    }
}

/// 主 App 启动时主动触发 iOS「本地网络」授权弹窗并监测授权结果
final class LocalNetworkPermissionChecker: ObservableObject {
    static let shared = LocalNetworkPermissionChecker()

    @Published private(set) var state: LocalNetworkPermissionState = .unknown
    @Published private(set) var lastBrowserReport: BonjourBrowseReport?

    private var isProbing = false

    private init() {}

    /// 主动触发一次短时 `NWBrowser` 浏览 `_ifboard._tcp`（首次调用会弹出系统本地网络授权对话框）
    @MainActor
    func probe(force: Bool = false) async {
        if isProbing { return }
        if !force, case .granted = state { return }
        isProbing = true
        state = .checking
        defer { isProbing = false }

        // 先发起一次极短 Bonjour 浏览：这是 iOS 触发并检测本地网络权限（kDNSServiceErr_PolicyDenied / -65570）最可靠的方式
        let report = await LanClipClient.browseBonjourDetailed(timeout: 0.9)
        lastBrowserReport = report

        if report.permissionDenied {
            state = .denied(report.waitingReason ?? report.browserStateDescription)
            return
        }

        if report.browserStateDescription == "ready" {
            state = .granted
            return
        }

        if let wait = report.waitingReason {
            state = .indeterminate(wait)
        } else {
            state = .indeterminate(report.browserStateDescription)
        }
    }

    /// 如果局域网直连或诊断里明确遇到 PolicyDenied / EPERM，同步更新全局状态
    @MainActor
    func markDeniedIfNeeded(_ detail: String) {
        state = .denied(detail)
    }

    /// 如果局域网直连成功，立即更新为已授权
    @MainActor
    func markGranted() {
        state = .granted
    }
}

/// 读取本机当前活跃的 IPv4 网络接口（Wi-Fi `en0` / 蜂窝 / VPN 等）
enum LocalNetworkInterfaceReader {
    static func activeIPv4Interfaces() -> [IPv4SubnetInfo] {
        var ifaddrPtr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddrPtr) == 0, let firstAddr = ifaddrPtr else {
            return []
        }
        defer { freeifaddrs(ifaddrPtr) }

        var results: [IPv4SubnetInfo] = []
        var cursor: UnsafeMutablePointer<ifaddrs>? = firstAddr
        while let current = cursor {
            let flags = Int32(current.pointee.ifa_flags)
            let isUp = (flags & IFF_UP) != 0
            let isRunning = (flags & IFF_RUNNING) != 0
            let isLoopback = (flags & IFF_LOOPBACK) != 0

            if isUp && isRunning && !isLoopback,
               let addr = current.pointee.ifa_addr,
               addr.pointee.sa_family == UInt8(AF_INET) {
                let name = String(cString: current.pointee.ifa_name)
                if let ipStr = ipv4String(from: addr) {
                    let maskStr = current.pointee.ifa_netmask.flatMap { ipv4String(from: $0) } ?? "255.255.255.0"
                    if let info = LanAddressUtils.makeSubnetInfo(interfaceName: name, address: ipStr, netmask: maskStr) {
                        results.append(info)
                    }
                }
            }
            cursor = current.pointee.ifa_next
        }

        // Wi-Fi (en0) 优先排在最前
        results.sort { lhs, rhs in
            if lhs.isWiFi != rhs.isWiFi { return lhs.isWiFi }
            return lhs.interfaceName < rhs.interfaceName
        }
        return results
    }

    private static func ipv4String(from sockaddrPtr: UnsafeMutablePointer<sockaddr>) -> String? {
        var addrCopy = sockaddrPtr.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr }
        var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
        guard inet_ntop(AF_INET, &addrCopy, &buf, socklen_t(INET_ADDRSTRLEN)) != nil else {
            return nil
        }
        return String(cString: buf)
    }
}

/// WebDAV `peer-*.dat` 解密后的电脑地址记录
struct WebDavPeerRecord: Identifiable {
    let id: String
    let fileName: String
    let deviceName: String
    let deviceId: String
    let port: UInt16
    let ips: [String]
    let timestampMs: Int64
}

/// 完整局域网诊断结果（脱敏，不含账号、密码、配对码、token）
struct LanDiagnosticSnapshot {
    struct CandidateAddress: Identifiable {
        let id: String
        let address: String
        let host: String
        let port: UInt16
        let source: String
        let subnetRelation: String
        let probe: LanTcpProbeReport
    }

    let generatedAt: Date
    let interfaces: [IPv4SubnetInfo]
    let permissionState: LocalNetworkPermissionState
    let webDavConfigured: Bool
    let webDavPeerError: String?
    let webDavPeers: [WebDavPeerRecord]
    let oneDriveLoggedIn: Bool
    let oneDriveNote: String
    let candidates: [CandidateAddress]
    let bonjourReport: BonjourBrowseReport

    var wifiInterface: IPv4SubnetInfo? {
        interfaces.first(where: { $0.isWiFi })
    }

    /// 生成脱敏纯文本诊断报告，供用户一键复制发给排障人员
    func formattedPlainText() -> String {
        let df = DateFormatter()
        df.dateFormat = "yyyy-MM-dd HH:mm:ss"
        var lines: [String] = []
        lines.append("=== Ifboard iOS 局域网诊断报告 ===")
        lines.append("时间: \(df.string(from: generatedAt))")
        lines.append("App Group: \(SharedSettings.shared.isAppGroupAvailable ? "已启用" : "未启用")")
        lines.append("")

        lines.append("[1. 本机网络接口]")
        if let wifi = wifiInterface {
            lines.append("Wi-Fi (\(wifi.interfaceName)): \(wifi.summary)")
        } else {
            lines.append("Wi-Fi (en0): 未检测到 IPv4 地址（可能未连 Wi-Fi）")
        }
        for iface in interfaces where !iface.isWiFi {
            lines.append("其他接口 (\(iface.interfaceName)): \(iface.summary)")
        }
        if interfaces.isEmpty {
            lines.append("未找到任何活跃非回环 IPv4 接口")
        }
        lines.append("")

        lines.append("[2. 本地网络权限]")
        lines.append("状态: \(permissionState.title)")
        if let guide = permissionState.guidanceText {
            lines.append("说明: \(guide)")
        }
        lines.append("")

        lines.append("[3. 电脑地址来源]")
        if !webDavConfigured {
            lines.append("WebDAV: 未配置账号/密码（未读取 peer-*.dat）")
        } else if let err = webDavPeerError {
            lines.append("WebDAV peer-*.dat: 读取失败（\(err)）")
        } else if webDavPeers.isEmpty {
            lines.append("WebDAV peer-*.dat: 未发现任何可解密的电脑地址文件（请确认电脑已开剪贴板同步且配对码指纹一致）")
        } else {
            for rec in webDavPeers {
                let tsStr = rec.timestampMs > 0
                    ? df.string(from: Date(timeIntervalSince1970: TimeInterval(rec.timestampMs) / 1000.0))
                    : "未知时间"
                let ipList = rec.ips.map { "\($0):\(rec.port)" }.joined(separator: ", ")
                lines.append("WebDAV (\(rec.fileName)): \(rec.deviceName) | \(ipList) | 发布时间 \(tsStr)")
            }
        }
        lines.append("OneDrive: \(oneDriveNote)")
        lines.append("")

        lines.append("[4. 逐地址 TCP 连通性测试]")
        if candidates.isEmpty {
            lines.append("无可测试的电脑局域网地址")
        } else {
            for c in candidates {
                lines.append("- \(c.address) [来源: \(c.source)] (\(c.subnetRelation))")
                lines.append("  结果: \(c.probe.shortStatus)")
                if !c.probe.waitingReasons.isEmpty {
                    let uniqueWaiting = Array(NSOrderedSet(array: c.probe.waitingReasons)) as? [String] ?? c.probe.waitingReasons
                    lines.append("  .waiting 原因: \(uniqueWaiting.joined(separator: " ; "))")
                }
            }
        }
        lines.append("")

        lines.append("[5. Bonjour 浏览 (_ifboard._tcp)]")
        lines.append("浏览器状态: \(bonjourReport.browserStateDescription)（耗时 \(bonjourReport.elapsedMs) ms）")
        if let wait = bonjourReport.waitingReason {
            lines.append(".waiting 原因: \(wait)")
        }
        if bonjourReport.serviceSummaries.isEmpty {
            lines.append("发现服务: 0 个（注：Windows IfboardWin 1.3.7 暂未广播 Bonjour，0 个属正常，连电脑依赖 WebDAV/缓存/手动地址）")
        } else {
            lines.append("发现服务 (\(bonjourReport.serviceSummaries.count) 个): \(bonjourReport.serviceSummaries.joined(separator: ", "))")
        }

        return lines.joined(separator: "\n")
    }
}

/// 局域网诊断执行器
enum LanDiagnosticsRunner {
    static func run() async -> LanDiagnosticSnapshot {
        let interfaces = LocalNetworkInterfaceReader.activeIPv4Interfaces()

        // 1. 主动做一次 Bonjour 浏览，既测 Bonjour 又测本地网络权限
        let bonjourReport = await LanClipClient.browseBonjourDetailed(timeout: 1.5)
        var permState: LocalNetworkPermissionState
        if bonjourReport.permissionDenied {
            permState = .denied(bonjourReport.waitingReason ?? bonjourReport.browserStateDescription)
        } else if bonjourReport.browserStateDescription == "ready" {
            permState = .granted
        } else {
            permState = .indeterminate(bonjourReport.waitingReason ?? bonjourReport.browserStateDescription)
        }

        // 2. 收集全部候选地址（手动、上次缓存、WebDAV peer-*.dat）
        var rawCandidates: [(host: String, port: UInt16, source: String)] = []
        var seen = Set<String>()

        func appendCandidate(host: String, port: UInt16, source: String) {
            let key = LanAddressUtils.formatHostPort(host: host, port: port)
            guard seen.insert(key).inserted else { return }
            rawCandidates.append((host, port, source))
        }

        let s = SharedSettings.shared
        if let manual = LanAddressUtils.parseHostPort(s.clipSyncManualPcAddr) {
            appendCandidate(host: manual.host, port: manual.port, source: "手动指定")
        }
        if let last = s.clipSyncLastPcAddr, let parsed = LanAddressUtils.parseHostPort(last) {
            appendCandidate(host: parsed.host, port: parsed.port, source: "上次成功缓存")
        }

        let creds = ClipSyncManager.shared.webDavCredentials
        var webDavPeers: [WebDavPeerRecord] = []
        var webDavErr: String? = nil

        if let creds {
            let fetchRes = await ClipSyncManager.shared.fetchWebDavPeerRecords(creds: creds, timeout: 6.0)
            webDavPeers = fetchRes.records
            webDavErr = fetchRes.errorMessage
            var peerAddrsToCache: [String] = []
            for rec in webDavPeers {
                for ip in rec.ips {
                    let formatted = LanAddressUtils.formatHostPort(host: ip, port: rec.port)
                    peerAddrsToCache.append(formatted)
                    appendCandidate(host: ip, port: rec.port, source: "WebDAV (\(rec.fileName))")
                }
            }
            if !peerAddrsToCache.isEmpty {
                s.clipSyncCachedPeerAddrs = peerAddrsToCache
            }
        }

        for cached in s.clipSyncCachedPeerAddrs {
            if let parsed = LanAddressUtils.parseHostPort(cached) {
                appendCandidate(host: parsed.host, port: parsed.port, source: "本地缓存 WebDAV 地址")
            }
        }

        let oneDriveLoggedIn = OneDriveClient.shared.isLoggedIn
        let oneDriveNote = oneDriveLoggedIn
            ? "已登录 OneDrive，但 Windows 端仅把 peer-*.dat 发布到 WebDAV，不向 OneDrive 写入电脑局域网地址"
            : "未登录 OneDrive（且 Windows 端不向 OneDrive 写入电脑局域网地址）"

        // 3. 逐个地址独立执行 TCP 探测（每个地址独立 2.5 秒预算）
        var probed: [LanDiagnosticSnapshot.CandidateAddress] = []
        for item in rawCandidates {
            let formatted = LanAddressUtils.formatHostPort(host: item.host, port: item.port)
            let relation = LanAddressUtils.subnetRelation(forHost: item.host, localSubnets: interfaces)
            let probe = await LanClipClient.probeTcp(host: item.host, port: item.port, timeout: 2.5)
            switch probe.outcome {
            case .permissionDenied(let detail):
                permState = .denied(detail)
            case .connected:
                permState = .granted
            default:
                break
            }
            probed.append(LanDiagnosticSnapshot.CandidateAddress(
                id: formatted,
                address: formatted,
                host: item.host,
                port: item.port,
                source: item.source,
                subnetRelation: relation,
                probe: probe
            ))
        }

        await MainActor.run {
            switch permState {
            case .denied(let detail):
                LocalNetworkPermissionChecker.shared.markDeniedIfNeeded(detail)
            case .granted:
                LocalNetworkPermissionChecker.shared.markGranted()
            default:
                break
            }
        }

        return LanDiagnosticSnapshot(
            generatedAt: Date(),
            interfaces: interfaces,
            permissionState: permState,
            webDavConfigured: creds != nil,
            webDavPeerError: webDavErr,
            webDavPeers: webDavPeers,
            oneDriveLoggedIn: oneDriveLoggedIn,
            oneDriveNote: oneDriveNote,
            candidates: probed,
            bonjourReport: bonjourReport
        )
    }
}
