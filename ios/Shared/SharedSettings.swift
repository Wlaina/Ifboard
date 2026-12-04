import Foundation

/// 雾凇拼音支持的输入方案（默认全拼）
enum RimeSchema: String, CaseIterable, Identifiable {
    case rimeIce = "rime_ice"
    case doublePinyinFlypy = "double_pinyin_flypy"

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .rimeIce: return "全拼（雾凇拼音）"
        case .doublePinyinFlypy: return "小鹤双拼"
        }
    }

    var shortName: String {
        switch self {
        case .rimeIce: return "全拼"
        case .doublePinyinFlypy: return "小鹤双拼"
        }
    }

    var toggled: RimeSchema {
        self == .rimeIce ? .doublePinyinFlypy : .rimeIce
    }
}

/// 主 App 与键盘扩展共用的配置与目录解析。
/// App Group 是可选的：使用免费账号 / Sideloadly 重签拿不到 group 容器时，
/// 会自动退回到各自容器的目录和 UserDefaults.standard，绝不崩溃。
final class SharedSettings {
    static let shared = SharedSettings()

    static let appGroupID = "group.io.github.wlaina.ifboard"
    private static let schemaKey = "ifboard.rime.schema_id"
    private static let asciiModeKey = "ifboard.rime.ascii_mode"

    private init() {}

    /// App Group 容器是否真正可用（仅当签名包含对应 entitlements 时非 nil）
    var appGroupContainerURL: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: Self.appGroupID)
    }

    var isAppGroupAvailable: Bool {
        appGroupContainerURL != nil
    }

    private var defaults: UserDefaults {
        if isAppGroupAvailable, let suite = UserDefaults(suiteName: Self.appGroupID) {
            return suite
        }
        return .standard
    }

    /// 当前选中的 Rime 方案，默认全拼（rime_ice）
    var selectedSchema: RimeSchema {
        get {
            guard let raw = defaults.string(forKey: Self.schemaKey),
                  let schema = RimeSchema(rawValue: raw) else {
                return .rimeIce
            }
            return schema
        }
        set {
            defaults.set(newValue.rawValue, forKey: Self.schemaKey)
        }
    }

    /// 记住中/英状态（仅当前进程或 App Group 可用时共享）
    var isAsciiMode: Bool {
        get { defaults.bool(forKey: Self.asciiModeKey) }
        set { defaults.set(newValue, forKey: Self.asciiModeKey) }
    }

    /// Rime 用户目录（存放 user.yaml 与用户词频 *.userdb）。
    /// 优先使用扩展自身容器的 Library/Application Support/Rime；
    /// 若不可用再尝试兜底目录，确保目录一定存在且可写。
    func rimeUserDataDirectory() -> URL {
        let fm = FileManager.default
        var candidates: [URL] = []

        if let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first {
            candidates.append(appSupport.appendingPathComponent("Rime", isDirectory: true))
        }
        if let groupURL = appGroupContainerURL {
            candidates.append(
                groupURL
                    .appendingPathComponent("Library", isDirectory: true)
                    .appendingPathComponent("Application Support", isDirectory: true)
                    .appendingPathComponent("Rime", isDirectory: true)
            )
        }
        candidates.append(
            URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true)
                .appendingPathComponent("Rime", isDirectory: true)
        )

        for url in candidates {
            do {
                try fm.createDirectory(at: url, withIntermediateDirectories: true)
                if fm.isWritableFile(atPath: url.path) {
                    return url
                }
            } catch {
                continue
            }
        }
        return candidates.last!
    }
}
