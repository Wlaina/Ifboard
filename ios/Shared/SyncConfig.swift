import Foundation

/// 主同步方式五选一（严格对齐三端规格 A，存储键 `ifb_sync_method`）
public enum SyncMethod: String, CaseIterable, Identifiable, Equatable, Hashable {
    case cloudflare = "cloudflare"
    case selfhosted = "selfhosted"
    case webdav = "webdav"
    case onedrive = "onedrive"
    case lan = "lan"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .cloudflare: return "Cloudflare 中转"
        case .selfhosted: return "自建中继服务器"
        case .webdav: return "WebDAV"
        case .onedrive: return "OneDrive"
        case .lan: return "仅局域网"
        }
    }

    public var shortName: String {
        switch self {
        case .cloudflare: return "Cloudflare"
        case .selfhosted: return "自建中继"
        case .webdav: return "WebDAV"
        case .onedrive: return "OneDrive"
        case .lan: return "局域网"
        }
    }

    /// 走中继的两种方式：协议相同，只是服务器不同
    public var isRelay: Bool { self == .cloudflare || self == .selfhosted }

    public var subtitle: String {
        switch self {
        case .cloudflare: return "端到端加密云中转，跨网络实时同步剪贴板、词库和文件"
        case .selfhosted: return "用自己部署的 Ifboard 中继，跨网络实时同步剪贴板、词库和文件"
        case .webdav: return "Koofr、坚果云、自己搭的 Nextcloud / 群晖等"
        case .onedrive: return "微软个人 OneDrive 应用文件夹（Ifboard），免额外服务器"
        case .lan: return "只在同一 Wi-Fi 下和电脑互传剪贴板与文件，不经云端"
        }
    }

    /// 无 `ifb_sync_method` 键的老用户按现状推断（规格 A1）
    public static func inferLegacy(
        hasRelayAndPaired: Bool,
        hasWebDav: Bool,
        hasOneDrive: Bool
    ) -> SyncMethod {
        if hasRelayAndPaired { return .cloudflare }
        if hasWebDav { return .webdav }
        if hasOneDrive { return .onedrive }
        return .lan
    }
}

/// 备用同步方式（规格 A7，存储键 `ifb_sync_backup`）
public enum SyncBackupMethod: String, CaseIterable, Identifiable, Equatable, Hashable {
    case none = "none"
    case webdav = "webdav"
    case onedrive = "onedrive"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .none: return "不设备用"
        case .webdav: return "WebDAV"
        case .onedrive: return "OneDrive"
        }
    }

    /// 给定主同步方式，返回可选的备用同步列表（主同步之外可以再选一个）
    public static func availableOptions(for primary: SyncMethod) -> [SyncBackupMethod] {
        switch primary {
        case .webdav:
            return [.none, .onedrive]
        case .onedrive:
            return [.none, .webdav]
        case .cloudflare, .selfhosted, .lan:
            return [.none, .webdav, .onedrive]
        }
    }

    /// 如果备用方式和主方式撞车，自动退回 `.none`
    public func normalized(for primary: SyncMethod) -> SyncBackupMethod {
        switch (primary, self) {
        case (.webdav, .webdav), (.onedrive, .onedrive):
            return .none
        default:
            return self
        }
    }
}

/// WebDAV 服务商预设（规格 A5）
public enum WebDavProviderPreset: String, CaseIterable, Identifiable, Equatable {
    case koofr
    case jianguoyun
    case custom

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .koofr: return "Koofr"
        case .jianguoyun: return "坚果云"
        case .custom: return "自定义"
        }
    }

    public var defaultURL: String? {
        switch self {
        case .koofr: return "https://app.koofr.net/dav/Koofr"
        case .jianguoyun: return "https://dav.jianguoyun.com/dav/"
        case .custom: return nil
        }
    }

    public static func detect(from urlString: String) -> WebDavProviderPreset {
        let lower = urlString.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if lower.contains("app.koofr.net") { return .koofr }
        if lower.contains("dav.jianguoyun.com") { return .jianguoyun }
        return .custom
    }
}

/// 自定义 WebDAV 地址校验（规格 A5）：
/// - 允许 https；
/// - http 仅允许局域网地址，并给出「密码会明文传输」提醒；
/// - 公网 http 或非法地址直接拒绝。
public enum WebDavUrlValidation: Equatable {
    case validHttps(normalized: String)
    case validLanHttp(normalized: String, warning: String)
    case invalid(reason: String)

    public var isAllowed: Bool {
        switch self {
        case .validHttps, .validLanHttp: return true
        case .invalid: return false
        }
    }

    public var normalizedUrl: String? {
        switch self {
        case .validHttps(let u), .validLanHttp(let u, _): return u
        case .invalid: return nil
        }
    }

    public var warningMessage: String? {
        if case .validLanHttp(_, let w) = self { return w }
        return nil
    }
}

public enum WebDavUrlValidator {
    public static let lanHttpWarning = "当前使用 HTTP 明文连接，账号密码会以明文在局域网内传输，建议条件允许时改用 HTTPS。"

    public static func validate(_ raw: String) -> WebDavUrlValidation {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            return .invalid(reason: "请输入 WebDAV 服务器地址")
        }
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              let host = url.host?.lowercased(),
              !host.isEmpty else {
            return .invalid(reason: "服务器地址格式不对，例如 https://dav.example.com/dav/")
        }
        if scheme == "https" {
            return .validHttps(normalized: trimmed)
        }
        if scheme == "http" {
            if isLocalNetworkHost(host) {
                return .validLanHttp(normalized: trimmed, warning: lanHttpWarning)
            }
            return .invalid(reason: "为保护账号安全，公网服务器只允许 HTTPS；HTTP 仅限局域网地址（如 192.168.x.x、10.x.x.x、*.local）")
        }
        return .invalid(reason: "只支持 https://（或局域网 http://）协议")
    }

    public static func isLocalNetworkHost(_ rawHost: String) -> Bool {
        let host = rawHost
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
            .lowercased()
        if host.isEmpty { return false }
        if host.contains(":") {
            return host == "::1" || host.hasPrefix("fe80:") || host.hasPrefix("fc") || host.hasPrefix("fd")
        }
        // 不带点的是本地网络里的主机名（安卓端 `isLanHost` 同）
        if (!host.contains(".") && host.first?.isLetter == true) || [".local", ".lan", ".home", ".internal", ".home.arpa"].contains(where: { host.hasSuffix($0) }) {
            return true
        }
        let parts = host.split(separator: ".")
        if parts.count == 4, let a = Int(parts[0]), let b = Int(parts[1]), let c = Int(parts[2]), let d = Int(parts[3]),
           (0...255).contains(a), (0...255).contains(b), (0...255).contains(c), (0...255).contains(d) {
            if a == 10 { return true }
            if a == 127 { return true }
            if a == 192 && b == 168 { return true }
            if a == 172 && (16...31).contains(b) { return true }
            if a == 169 && b == 254 { return true }
            if a == 100 && (64...127).contains(b) { return true } // Tailscale 等
        }
        return false
    }
}

/// 自动同步时间模式（规格 C）
public enum AutoSyncMode: String, CaseIterable, Identifiable, Equatable, Hashable {
    case interval = "interval"
    case times = "times"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .interval: return "按间隔"
        case .times: return "固定时间"
        }
    }
}

/// 自动同步时间配置与到期判定（纯 Foundation，严格对齐规格 C）
public struct AutoSyncScheduleConfig: Equatable {
    public static let allowedIntervalsMin: [Int] = [30, 60, 180, 360, 720, 1440, 4320, 10080]
    public static let defaultIntervalMin: Int = 1440
    public static let maxFixedTimesCount: Int = 6

    public var enabled: Bool
    public var mode: AutoSyncMode
    public var intervalMin: Int
    public var timesRaw: String
    public var wifiOnly: Bool

    public init(
        enabled: Bool = true,
        mode: AutoSyncMode = .interval,
        intervalMin: Int = defaultIntervalMin,
        timesRaw: String = "09:00,21:00",
        wifiOnly: Bool = false
    ) {
        self.enabled = enabled
        self.mode = mode
        self.intervalMin = Self.sanitizeInterval(intervalMin)
        self.timesRaw = timesRaw
        self.wifiOnly = wifiOnly
    }

    public static func sanitizeInterval(_ minutes: Int) -> Int {
        if allowedIntervalsMin.contains(minutes) { return minutes }
        return allowedIntervalsMin.min(by: { abs($0 - minutes) < abs($1 - minutes) }) ?? defaultIntervalMin
    }

    public static func intervalLabel(_ minutes: Int) -> String {
        switch minutes {
        case 30: return "每 30 分钟"
        case 60: return "每 1 小时"
        case 180: return "每 3 小时"
        case 360: return "每 6 小时"
        case 720: return "每 12 小时"
        case 1440: return "每天一次（默认）"
        case 4320: return "每 3 天"
        case 10080: return "每周一次"
        default: return "每 \(minutes) 分钟"
        }
    }

    public struct TimeOfDay: Equatable, Comparable, Hashable {
        public let hour: Int
        public let minute: Int

        public init(hour: Int, minute: Int) {
            self.hour = hour
            self.minute = minute
        }

        public var totalMinutes: Int { hour * 60 + minute }

        public var formatted: String {
            String(format: "%02d:%02d", hour, minute)
        }

        public static func < (lhs: TimeOfDay, rhs: TimeOfDay) -> Bool {
            lhs.totalMinutes < rhs.totalMinutes
        }
    }

    /// 解析 `HH:mm` 逗号列表（去重排序，最多 6 个）
    public static func parseTimes(_ raw: String) -> [TimeOfDay] {
        var result: [TimeOfDay] = []
        var seen = Set<Int>()
        for piece in raw.split(separator: ",") {
            let trimmed = piece.trimmingCharacters(in: .whitespacesAndNewlines)
            let parts = trimmed.split(separator: ":")
            guard parts.count == 2,
                  let h = Int(parts[0]), let m = Int(parts[1]),
                  (0...23).contains(h), (0...59).contains(m) else {
                continue
            }
            let total = h * 60 + m
            if seen.insert(total).inserted {
                result.append(TimeOfDay(hour: h, minute: m))
            }
        }
        return Array(result.sorted().prefix(maxFixedTimesCount))
    }

    public static func formatTimes(_ times: [TimeOfDay]) -> String {
        Array(Set(times)).sorted().prefix(maxFixedTimesCount).map(\.formatted).joined(separator: ",")
    }

    /// 判定在 `now` 时刻是否应当触发一次自动同步（错过多个固定时间点也只补一次，不连补多次）。
    public func isDue(
        lastSuccessMs: Int64,
        now: Date = Date(),
        isOnWiFi: Bool = true,
        calendar: Calendar = .current
    ) -> Bool {
        guard enabled else { return false }
        if wifiOnly && !isOnWiFi { return false }

        let nowMs = Int64((now.timeIntervalSince1970 * 1000.0).rounded())
        if lastSuccessMs <= 0 {
            return true
        }

        switch mode {
        case .interval:
            let intervalMs = Int64(Self.sanitizeInterval(intervalMin)) * 60 * 1000
            return (nowMs - lastSuccessMs) >= intervalMs

        case .times:
            let times = Self.parseTimes(timesRaw)
            guard !times.isEmpty else {
                let fallbackMs = Int64(Self.defaultIntervalMin) * 60 * 1000
                return (nowMs - lastSuccessMs) >= fallbackMs
            }
            // 找到 <= now 的最近一个计划时间点（今天或昨天），若它晚于上次同步时间，说明至少错过了一次，补同步一次即可
            guard let latestScheduled = Self.latestScheduledDate(atOrBefore: now, times: times, calendar: calendar) else {
                return false
            }
            let scheduledMs = Int64((latestScheduled.timeIntervalSince1970 * 1000.0).rounded())
            return scheduledMs > lastSuccessMs
        }
    }

    public static func latestScheduledDate(
        atOrBefore now: Date,
        times: [TimeOfDay],
        calendar: Calendar = .current
    ) -> Date? {
        let sorted = times.sorted()
        guard !sorted.isEmpty else { return nil }
        let dayStart = calendar.startOfDay(for: now)
        var latestToday: Date?
        for t in sorted {
            if let d = calendar.date(bySettingHour: t.hour, minute: t.minute, second: 0, of: dayStart),
               d <= now {
                latestToday = d
            }
        }
        if let latestToday {
            return latestToday
        }
        guard let yesterday = calendar.date(byAdding: .day, value: -1, to: dayStart),
              let lastTime = sorted.last else {
            return nil
        }
        return calendar.date(bySettingHour: lastTime.hour, minute: lastTime.minute, second: 0, of: yesterday)
    }

    public var summaryText: String {
        guard enabled else { return "已关闭（仅手动同步）" }
        let base: String
        switch mode {
        case .interval:
            base = Self.intervalLabel(intervalMin)
        case .times:
            let parsed = Self.parseTimes(timesRaw)
            if parsed.isEmpty {
                base = "未设置时间"
            } else {
                base = "每天 \(parsed.map(\.formatted).joined(separator: "、"))"
            }
        }
        return wifiOnly ? "\(base) · 仅 Wi-Fi" : base
    }
}

/// 按键下滑触发距离（第 4 条：短 / 标准 / 长）
public enum SwipeTriggerDistance: String, CaseIterable, Identifiable, Equatable, Hashable {
    case short = "short"
    case standard = "standard"
    case long = "long"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .short: return "短（更容易触发）"
        case .standard: return "标准（默认）"
        case .long: return "长（更防误触）"
        }
    }

    public var triggerThresholdPt: Double {
        switch self {
        case .short: return 26.0
        case .standard: return 36.0
        case .long: return 48.0
        }
    }

    public var revertThresholdPt: Double {
        triggerThresholdPt * 0.67
    }
}

/// 滑行启动灵敏度（第 4 条：低 / 标准 / 高）
public enum GlideStartSensitivity: String, CaseIterable, Identifiable, Equatable, Hashable {
    case low = "low"
    case standard = "standard"
    case high = "high"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .low: return "低（更防误触）"
        case .standard: return "标准（默认）"
        case .high: return "高（更快起滑）"
        }
    }

    /// 滑行启动时相对标准阈值的系数（低灵敏度需要划更远才开始滑行，减少和下滑动作冲突）
    public var thresholdMultiplier: Double {
        switch self {
        case .low: return 1.35
        case .standard: return 1.0
        case .high: return 0.72
        }
    }
}
