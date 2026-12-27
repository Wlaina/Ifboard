import Foundation

/// 词库与输入习惯同步结果
struct RimeDictSyncResult {
    let installationId: String
    let uploadedDicts: Int
    let downloadedDicts: Int
    let otherDevices: [String]
    let settingsUploaded: Int
    let settingsDownloaded: Int
    let touchSynced: Bool
    let modeDescription: String
    let viaLabel: String

    var summaryText: String {
        var parts: [String] = []
        if !viaLabel.isEmpty {
            parts.append(viaLabel)
        }
        parts.append("上传词库 \(uploadedDicts) 份")
        parts.append("拉取 \(downloadedDicts) 份")
        if !otherDevices.isEmpty {
            parts.append("其他设备 \(otherDevices.count) 台（\(otherDevices.joined(separator: "、"))）")
        }
        if settingsUploaded > 0 || settingsDownloaded > 0 {
            parts.append("设置/短语 ↑\(settingsUploaded) ↓\(settingsDownloaded)")
        }
        if touchSynced {
            parts.append("触摸习惯已同步")
        }
        return parts.joined(separator: "，")
    }
}

/// 键盘现在是否开着。词库合并要独占引擎一两秒，只在键盘收起时做。
/// 切换 App 时新键盘可能先弹出、旧键盘后收起，所以记住是谁打开的
enum KeyboardPresence {
    private static let lock = NSLock()
    private static var current: ObjectIdentifier?

    static func show(_ owner: AnyObject) {
        lock.lock()
        current = ObjectIdentifier(owner)
        lock.unlock()
    }

    static func hide(_ owner: AnyObject) {
        lock.lock()
        if current == ObjectIdentifier(owner) { current = nil }
        lock.unlock()
    }

    static var isVisible: Bool {
        lock.lock()
        defer { lock.unlock() }
        return current != nil
    }
}

enum RimeDictSyncError: Error, LocalizedError {
    case syncFeatureDisabled
    case lanOnlyNoCloudBackend
    case missingSyncBackend
    case requiresFullAccess
    case missingSharedRimeData
    case rimeStartFailed
    case rimeSyncFailed
    case busy
    case requiresKeyboardFallback(cloudDevices: [String], cloudSettingsCount: Int)

    var errorDescription: String? {
        switch self {
        case .syncFeatureDisabled:
            return "「同步」总开关已关闭，打开后即可继续同步"
        case .lanOnlyNoCloudBackend:
            return "当前为「仅局域网」模式且未设备用云同步，不会上传词库到云端"
        case .missingSyncBackend:
            return "请先在「同步与传输」中配置当前同步方式（Cloudflare、自建中继、WebDAV 或 OneDrive）"
        case .requiresFullAccess:
            return "请先在系统设置中开启「允许完全访问」以进行云端词库同步"
        case .missingSharedRimeData:
            return "未找到内置预编译 RimeSharedData 目录"
        case .rimeStartFailed:
            return "Rime 引擎初始化失败"
        case .rimeSyncFailed:
            return "librime 词库同步（sync_user_data）执行失败"
        case .busy:
            return "词库同步正在进行中，请稍候"
        case .requiresKeyboardFallback(let devices, let settingsCount):
            let devText = devices.isEmpty ? "暂无其他设备词库" : "云端已有 \(devices.count) 台设备（\(devices.joined(separator: "、"))）"
            return "当前签名未启用 App Group，主 App 无法直接读写键盘词库（\(devText)，云端设置 \(settingsCount) 项）。已切换为键盘空闲自动同步模式：下次收起键盘时自动补同步。"
        }
    }
}

/// 导入备份后首次同步前的冲突处理方式（规格 D）
enum BackupSyncResolution: Equatable {
    case preferCloud
    case preferBackup
}

/// 键盘内状态面板展示的词库同步实时快照
struct DictSyncStatusSnapshot {
    let modeTitle: String
    let installationId: String
    let hasFullAccess: Bool
    /// 是否已配置任一可用同步通道（云中转已配对 或 WebDAV 已配置）
    let webDavConfigured: Bool
    /// 通道展示文案（例如「Cloudflare（备用网盘已就绪）」「网盘（host）」或未配置提示）
    let webDavHint: String
    /// 上一次同步实际走的通道（Cloudflare / 网盘 / 备用网盘）
    let lastVia: String
    let lastSuccessTimeText: String
    let lastAttemptTimeText: String?
    let lastSummary: String
    let isSyncing: Bool
    let nextAutoSyncRemainingSec: Int
}

/// 将 `WebDavClient` 适配为 `RemoteSettingsStore`，与 `CloudStore`、`OneDriveClient` 共用同一套同步流程
private struct WebDavSettingsStoreAdapter: RemoteSettingsStore {
    let client: WebDavClient

    func mkcol(_ path: String) async throws {
        try await client.mkcol(path)
    }

    func getWithMeta(_ path: String) async throws -> RemoteSettingsBlob? {
        guard let res = try await client.getWithMeta(path) else { return nil }
        return RemoteSettingsBlob(data: res.data, lastModifiedMs: res.lastModifiedMs)
    }

    func put(_ path: String, data: Data, contentType: String) async throws {
        try await client.put(path, data: data, contentType: contentType)
    }

    func list(_ path: String) async throws -> [String] {
        try await client.list(path)
    }
}

/// 将 `OneDriveClient` 适配为 `RemoteSettingsStore`（规格 A6：根目录 `Ifboard`，目录结构与 WebDAV 完全一致）
private struct OneDriveSettingsStoreAdapter: RemoteSettingsStore {
    let client: OneDriveClient
    let timeout: TimeInterval

    func mkcol(_ path: String) async throws {
        try await client.ensureFolder(path: path, timeout: timeout)
    }

    func getWithMeta(_ path: String) async throws -> RemoteSettingsBlob? {
        guard let res = try await client.downloadWithMeta(path: path, timeout: timeout) else { return nil }
        return RemoteSettingsBlob(data: res.data, lastModifiedMs: res.lastModifiedMs)
    }

    func put(_ path: String, data: Data, contentType: String) async throws {
        try await client.upload(path: path, data: data, timeout: max(timeout, 25.0))
    }

    func list(_ path: String) async throws -> [String] {
        try await client.listEntries(folder: path, timeout: timeout)
    }
}

/// 云端备份远程句柄（复用当前主同步的 Cloudflare / WebDAV / OneDrive 后端，规格 D）
struct CloudBackupRemoteHandle {
    let label: String
    let baseDir: String
    let store: RemoteSettingsStore
    let deletePath: (String) async throws -> Void
}

/// Rime 用户词库（`.userdb.txt`）与个人设置/自定义短语（`_settings/ios/` + `_settings/shared/`）同步协调器：
/// - 后端选择：中转地址已填且已配对 → Cloudflare 文件存储；否则 → WebDAV；
/// - 首次切到 Cloudflare 时若已配 WebDAV，先完整跑一次 WebDAV 同步合并旧数据再上传 Cloudflare；
/// - 自动按 App Group 是否可用选择执行策略：
///   1. **App Group 可用**：主 App 直接操作共享 `Rime` 用户目录并执行同步，完成后关闭主 App 侧引擎释放 LevelDB 锁并递增重载代次号，键盘扩展下次弹出自动加载合并结果；
///   2. **无 App Group（免费签名 / Sideloadly）**：退回到键盘扩展在收起后的空闲时间执行同步，且严格限频（最多每 30 分钟一次），兼顾扩展内存安全。
final class RimeDictSyncManager {
    static let shared = RimeDictSyncManager()

    /// 键盘退回模式自动同步最小间隔：30 分钟
    static let keyboardAutoSyncMinIntervalMs: Int64 = 30 * 60 * 1000
    /// 键盘收起时用户词频快照最小刷新间隔：10 分钟
    /// 词频本来就实时写在词库里，快照只是多一份备份；导出要占用引擎一两秒，所以半天一次就够
    static let dismissFlushMinIntervalMs: Int64 = 12 * 60 * 60 * 1000
    /// 收起后再等几秒才导出：在输入框之间切换时键盘马上又会弹出来
    static let dismissFlushDelaySec: TimeInterval = 4.0
    /// 为 true 时（键盘自动同步）合并词库要等键盘收起
    @TaskLocal static var mergeOnlyWhenHidden = false
    /// 收到云中转 `"files"` 通知后的等待与限频参数
    static let notifySyncDelayMs: Int64 = RimeSyncSchedule.defaultNotifyDelayMs
    static let notifySyncCooldownMs: Int64 = RimeSyncSchedule.defaultNotifyCooldownMs

    private static let webDavSettingsStateFile = "ifboard_settings_sync.json"
    private static let oneDriveSettingsStateFile = "ifboard_settings_sync_od.json"

    enum ExecutionMode {
        case mainAppSharedGroup
        case keyboardFallback

        var displayName: String {
            switch self {
            case .mainAppSharedGroup: return "主 App 同步（App Group 共享目录）"
            case .keyboardFallback: return "键盘空闲自动同步（未启用 App Group，每 30 分钟限频）"
            }
        }
    }

    private struct SyncPassOutcome {
        let deviceId: String
        let uploadedDicts: Int
        let downloadedDicts: Int
        let otherDevices: [String]
        let settingsUploaded: Int
        let settingsDownloaded: Int
        let touchSynced: Bool
    }

    private let syncLock = NSLock()
    private var isSyncing = false
    private var notifyTask: Task<Void, Never>?
    private var lastNotifySyncMs: Int64 = 0

    /// 后台同步完成后通知主 App 界面刷新（主线程派发）
    var onSyncStateChanged: (() -> Void)?

    private init() {}

    var currentMode: ExecutionMode {
        SharedSettings.shared.isAppGroupAvailable ? .mainAppSharedGroup : .keyboardFallback
    }

    var isCurrentlySyncing: Bool {
        syncLock.lock()
        let v = isSyncing
        syncLock.unlock()
        return v
    }

    /// 中转地址已填并且已配对、且当前主同步走中继时为 true
    var usesCloudStore: Bool {
        ClipSyncManager.shared.cloudAccess() != nil
    }

    /// 备用同步是否已配置就绪
    var backupConfigured: Bool {
        switch SharedSettings.shared.syncBackup {
        case .webdav:
            return ClipSyncManager.shared.webDavCredentials != nil
        case .onedrive:
            return OneDriveClient.shared.isLoggedIn
        case .none:
            return false
        }
    }

    /// 只要同步总开关开启，且当前主同步或备用同步具备可用后端即可同步
    var isSyncConfigured: Bool {
        FeatureAvailability.dictSyncAvailable
    }

    /// 构造供云端备份使用的当前主同步后端句柄（仅局域网或未配好时返回 nil）
    func activePrimaryBackupHandle(notice: String? = nil) -> CloudBackupRemoteHandle? {
        guard FeatureAvailability.syncEnabled else { return nil }
        switch SharedSettings.shared.syncMethod {
        case .cloudflare, .selfhosted:
            guard let access = ClipSyncManager.shared.cloudAccess() else { return nil }
            let cloud = CloudStore(access: access, timeout: 30.0, notice: notice)
            return CloudBackupRemoteHandle(
                label: SharedSettings.shared.syncMethod.shortName,
                baseDir: CloudStore.rootBaseDir,
                store: cloud,
                deletePath: { path in try await cloud.delete(path) }
            )
        case .webdav:
            guard let creds = ClipSyncManager.shared.webDavCredentials else { return nil }
            let dav = WebDavClient(creds: creds, timeout: 30.0)
            return CloudBackupRemoteHandle(
                label: "WebDAV",
                baseDir: creds.baseDir,
                store: WebDavSettingsStoreAdapter(client: dav),
                deletePath: { path in try await dav.delete(path) }
            )
        case .onedrive:
            guard OneDriveClient.shared.isLoggedIn else { return nil }
            let od = OneDriveClient.shared
            return CloudBackupRemoteHandle(
                label: "OneDrive",
                baseDir: CloudStore.rootBaseDir,
                store: OneDriveSettingsStoreAdapter(client: od, timeout: 30.0),
                deletePath: { path in try await od.deleteByPath(path: path, timeout: 20.0) }
            )
        case .lan:
            return nil
        }
    }

    /// 上一次同步实际走的通道（未同步过时按当前主方式兜底）
    var lastViaLabel: String {
        if let saved = SharedSettings.shared.dictSyncLastVia, !saved.isEmpty {
            if saved == "网盘" { return "WebDAV" }
            if saved == "备用网盘" { return "备用 WebDAV" }
            return saved
        }
        return SharedSettings.shared.syncMethod.shortName
    }

    /// 界面展示的当前同步通道文案
    var syncChannelHint: String {
        guard FeatureAvailability.syncEnabled else {
            return "同步已关闭"
        }
        let s = SharedSettings.shared
        let primaryText: String
        switch s.syncMethod {
        case .cloudflare, .selfhosted:
            let name = s.syncMethod.shortName
            if let access = ClipSyncManager.shared.cloudAccess() {
                let host = URL(string: access.baseUrl)?.host ?? ""
                primaryText = host.isEmpty ? name : "\(name)（\(host)）"
            } else {
                primaryText = "\(name)（未完成配对）"
            }
        case .webdav:
            if let creds = ClipSyncManager.shared.webDavCredentials {
                let host = URL(string: creds.url)?.host ?? ""
                primaryText = host.isEmpty ? "WebDAV（\(creds.user)）" : "WebDAV（\(host)）"
            } else {
                primaryText = "WebDAV（未填写账号）"
            }
        case .onedrive:
            if OneDriveClient.shared.isLoggedIn {
                let acct = OneDriveClient.shared.account ?? ""
                primaryText = acct.isEmpty ? "OneDrive" : "OneDrive（\(acct)）"
            } else {
                primaryText = "OneDrive（未登录）"
            }
        case .lan:
            primaryText = "仅局域网（不经云端）"
        }

        if backupConfigured {
            return "\(primaryText) · 备用 \(s.syncBackup.displayName) 已就绪"
        }
        return primaryText
    }

    /// 供键盘内「词库同步」状态卡片展示的当前状态快照
    func currentStatusSnapshot(hasFullAccess: Bool) -> DictSyncStatusSnapshot {
        let s = SharedSettings.shared
        let instId = ensureInstallationId() ?? s.dictSyncInstallationId ?? "未生成"

        let lastSuccessMs = s.dictSyncLastTimeMs
        let lastAttemptMs = s.dictSyncLastAutoAttemptMs
        let nowMs = ClipboardStore.nowMs()
        let remainSec = s.isAppGroupAvailable
            ? 0
            : RimeSyncSchedule.nextAutoSyncRemainingSeconds(
                lastAttemptMs: lastAttemptMs,
                nowMs: nowMs,
                minIntervalMs: Self.keyboardAutoSyncMinIntervalMs
            )

        let attemptText: String? = (lastAttemptMs > 0 && lastAttemptMs != lastSuccessMs)
            ? RimeSyncSchedule.formatSyncTimestamp(ms: lastAttemptMs)
            : nil

        return DictSyncStatusSnapshot(
            modeTitle: currentMode.displayName,
            installationId: instId,
            hasFullAccess: hasFullAccess,
            webDavConfigured: isSyncConfigured,
            webDavHint: syncChannelHint,
            lastVia: lastViaLabel,
            lastSuccessTimeText: RimeSyncSchedule.formatSyncTimestamp(ms: lastSuccessMs),
            lastAttemptTimeText: attemptText,
            lastSummary: s.dictSyncLastSummary,
            isSyncing: isCurrentlySyncing,
            nextAutoSyncRemainingSec: remainSec
        )
    }

    /// 键盘内状态面板手动点击「立即同步词库」（不受 30 分钟限频约束）
    func syncFromKeyboardManually(
        rime: RimeBridge,
        sharedDataPath: String?,
        userDataURL: URL,
        hasFullAccess: Bool
    ) async throws -> RimeDictSyncResult {
        guard hasFullAccess else {
            throw RimeDictSyncError.requiresFullAccess
        }
        guard isSyncConfigured else {
            throw RimeDictSyncError.missingSyncBackend
        }
        guard let sharedDataPath else {
            throw RimeDictSyncError.missingSharedRimeData
        }
        SharedSettings.shared.dictSyncLastAutoAttemptMs = ClipboardStore.nowMs()
        do {
            let res = try await performFullSync(
                sharedDataURL: URL(fileURLWithPath: sharedDataPath, isDirectory: true),
                userDataURL: userDataURL,
                rime: rime,
                shutdownRimeAfterSync: false,
                incrementReloadToken: false,
                modeDescription: "键盘手动同步"
            )
            SharedSettings.shared.dictSyncPendingInKeyboard = false
            return res
        } catch {
            SharedSettings.shared.dictSyncLastSummary = "键盘手动同步失败：\(error.localizedDescription)"
            throw error
        }
    }

    /// 查找预编译 `RimeSharedData` 目录（同时兼容主 App 和键盘扩展）
    func resolveSharedRimeDataURL() -> URL? {
        let fm = FileManager.default
        // 1. 当前 Bundle 直接包含（键盘扩展）
        if let direct = Bundle.main.url(forResource: "RimeSharedData", withExtension: nil),
           fm.fileExists(atPath: direct.appendingPathComponent("build").path) {
            return direct
        }
        // 2. 主 App 读取内嵌键盘扩展里的 RimeSharedData（零重复打包体积）
        if let plugIns = Bundle.main.builtInPlugInsURL {
            let inAppex = plugIns
                .appendingPathComponent("IfboardKeyboard.appex", isDirectory: true)
                .appendingPathComponent("RimeSharedData", isDirectory: true)
            if fm.fileExists(atPath: inAppex.appendingPathComponent("build").path) {
                return inAppex
            }
        }
        return nil
    }

    /// 获取或初始化当前进程的 `installation_id`（不启动 Rime 引擎即可调用）
    @discardableResult
    func ensureInstallationId() -> String? {
        let userDir = SharedSettings.shared.rimeUserDataDirectory()
        let version = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "1.2.0"
        if let info = try? RimeInstallation.ensureInstallationYaml(
            in: userDir,
            preferredId: SharedSettings.shared.dictSyncInstallationId,
            distributionVersion: version
        ) {
            SharedSettings.shared.dictSyncInstallationId = info.installationId
            return info.installationId
        }
        return SharedSettings.shared.dictSyncInstallationId
    }

    /// 主 App 点击「立即同步」入口（支持导入备份后的首次同步冲突处理）；`quiet` 用于收到通知后上传时避免再广播 "files"
    func syncFromMainApp(conflictResolution: BackupSyncResolution? = nil, quiet: Bool = false) async throws -> RimeDictSyncResult {
        guard FeatureAvailability.syncEnabled else {
            throw RimeDictSyncError.syncFeatureDisabled
        }
        guard isSyncConfigured else {
            if SharedSettings.shared.syncMethod == .lan && SharedSettings.shared.syncBackup == .none {
                throw RimeDictSyncError.lanOnlyNoCloudBackend
            }
            throw RimeDictSyncError.missingSyncBackend
        }

        // 若未启用 App Group：主 App 无法读写键盘扩展的私有 Rime 目录，改为探测云端状态并提示用户退回键盘空闲同步
        guard SharedSettings.shared.isAppGroupAvailable else {
            let probeHandle = activePrimaryBackupHandle() ?? fallbackBackupHandle()
            guard let handle = probeHandle else {
                throw RimeDictSyncError.missingSyncBackend
            }
            let entries = (try? await handle.store.list(handle.baseDir)) ?? []
            let selfId = SharedSettings.shared.dictSyncInstallationId ?? ""
            let devices = RimeSyncLayout.filterOtherDeviceDirs(from: entries, selfId: selfId)
            let settingsCount = (try? await RimeSettingsSync.countCloudSettings(store: handle.store, baseDir: handle.baseDir)) ?? 0
            SharedSettings.shared.dictSyncPendingInKeyboard = true
            if conflictResolution != nil {
                SharedSettings.shared.backupPendingSyncConflict = false
            }
            throw RimeDictSyncError.requiresKeyboardFallback(cloudDevices: devices, cloudSettingsCount: settingsCount)
        }

        guard let sharedDataURL = resolveSharedRimeDataURL() else {
            throw RimeDictSyncError.missingSharedRimeData
        }
        let userDataURL = SharedSettings.shared.rimeUserDataDirectory()

        let res = try await performFullSync(
            sharedDataURL: sharedDataURL,
            userDataURL: userDataURL,
            rime: RimeBridge.sharedInstance(),
            shutdownRimeAfterSync: true,
            incrementReloadToken: true,
            modeDescription: "主 App 同步",
            preferLocalBackup: conflictResolution == .preferBackup,
            quiet: quiet
        )
        SharedSettings.shared.backupPendingSyncConflict = false
        return res
    }

    /// 规格 C：主 App 启动或回到前台时检查自动同步计划，到点未跑则在后台补同步一次（错过多次只补一次）
    func runAutoSyncIfDueFromMainApp() async {
        guard !ClipSyncManager.isExtension,
              FeatureAvailability.syncEnabled,
              isSyncConfigured,
              SharedSettings.shared.isAppGroupAvailable,
              !SharedSettings.shared.backupPendingSyncConflict,
              !isCurrentlySyncing else {
            return
        }
        let schedule = SharedSettings.shared.autoSyncScheduleConfig
        let onWiFi = Self.isLikelyOnWiFi()
        guard schedule.isDue(lastSuccessMs: SharedSettings.shared.dictSyncLastTimeMs, now: Date(), isOnWiFi: onWiFi) else {
            return
        }
        if (try? await syncFromMainApp()) != nil {
            DispatchQueue.main.async { [weak self] in
                self?.onSyncStateChanged?()
            }
        }
    }

    private func fallbackBackupHandle() -> CloudBackupRemoteHandle? {
        switch SharedSettings.shared.syncBackup {
        case .webdav:
            guard let creds = ClipSyncManager.shared.webDavCredentials else { return nil }
            let dav = WebDavClient(creds: creds, timeout: 15.0)
            return CloudBackupRemoteHandle(
                label: "备用 WebDAV",
                baseDir: creds.baseDir,
                store: WebDavSettingsStoreAdapter(client: dav),
                deletePath: { path in try await dav.delete(path) }
            )
        case .onedrive:
            guard OneDriveClient.shared.isLoggedIn else { return nil }
            let od = OneDriveClient.shared
            return CloudBackupRemoteHandle(
                label: "备用 OneDrive",
                baseDir: CloudStore.rootBaseDir,
                store: OneDriveSettingsStoreAdapter(client: od, timeout: 15.0),
                deletePath: { path in try await od.deleteByPath(path: path, timeout: 15.0) }
            )
        case .none:
            return nil
        }
    }

    /// 判断当前是否处于 Wi-Fi 连接（检查 en0 接口是否有 IPv4 地址，无外部依赖）
    static func isLikelyOnWiFi() -> Bool {
        let ifaces = LocalNetworkInterfaceReader.activeIPv4Interfaces()
        return ifaces.contains(where: { $0.isWiFi })
    }

    /// 中转 WebSocket 收到文本 `"files"`：仅主 App 在前台时触发一次同步（先等 15 秒，两次之间至少隔 4 小时）。
    /// 键盘扩展内存受限，绝不由此触发。
    func onCloudFilesChanged() {
        guard !ClipSyncManager.isExtension else { return }
        guard FeatureAvailability.syncEnabled, usesCloudStore else { return }
        // 关了自动同步或选了仅 Wi-Fi 且当前不在 Wi-Fi 时不触发
        let schedule = SharedSettings.shared.autoSyncScheduleConfig
        guard schedule.enabled else { return }
        guard !schedule.wifiOnly || Self.isLikelyOnWiFi() else { return }

        // 无 App Group 时主 App 无法直接操作键盘词库，只记待办交由键盘下次收起时同步
        guard SharedSettings.shared.isAppGroupAvailable else {
            SharedSettings.shared.dictSyncPendingInKeyboard = true
            return
        }

        syncLock.lock()
        if notifyTask != nil {
            syncLock.unlock()
            return
        }
        let nowMs = ClipboardStore.nowMs()
        let waitMs = RimeSyncSchedule.notifySyncWaitMs(
            lastNotifySyncMs: lastNotifySyncMs,
            nowMs: nowMs,
            delayMs: Self.notifySyncDelayMs,
            cooldownMs: Self.notifySyncCooldownMs
        )
        let task = Task.detached(priority: .utility) { [weak self] in
            guard let self else { return }
            defer {
                self.syncLock.lock()
                self.notifyTask = nil
                self.syncLock.unlock()
            }
            if waitMs > 0 {
                do {
                    try await Task.sleep(nanoseconds: UInt64(waitMs) * 1_000_000)
                } catch {
                    return
                }
            }
            guard !Task.isCancelled else { return }
            let latestSchedule = SharedSettings.shared.autoSyncScheduleConfig
            guard !ClipSyncManager.isExtension,
                  FeatureAvailability.syncEnabled,
                  self.usesCloudStore,
                  SharedSettings.shared.isAppGroupAvailable,
                  latestSchedule.enabled,
                  (!latestSchedule.wifiOnly || Self.isLikelyOnWiFi()) else {
                return
            }
            self.syncLock.lock()
            let busyNow = self.isSyncing
            if !busyNow {
                self.lastNotifySyncMs = ClipboardStore.nowMs()
            }
            self.syncLock.unlock()
            guard !busyNow else { return }

            if (try? await self.syncFromMainApp(quiet: true)) != nil {
                DispatchQueue.main.async { [weak self] in
                    self?.onSyncStateChanged?()
                }
            }
        }
        notifyTask = task
        syncLock.unlock()
    }

    /// 主 App 退到后台时取消尚未开始的 `"files"` 延迟同步任务
    func onAppEnteredBackground() {
        syncLock.lock()
        let task = notifyTask
        notifyTask = nil
        syncLock.unlock()
        task?.cancel()
    }

    /// 键盘收起（`viewWillDisappear`）入口：
    /// 1. 在后台串行队列确保用户词频落盘（防 Jetsam 丢数据）；
    /// 2. 若未启用 App Group 且满足限频（每 30 分钟最多一次），在空闲时自动执行一次词库与设置同步。
    func onKeyboardWillDisappear(
        rime: RimeBridge,
        rimeQueue: DispatchQueue,
        sharedDataPath: String?,
        userDataURL: URL,
        hasFullAccess: Bool
    ) {
        let s = SharedSettings.shared
        let hasBackend = FeatureAvailability.syncEnabled && isSyncConfigured && !s.backupPendingSyncConflict
        let nowMs = ClipboardStore.nowMs()
        let schedule = s.autoSyncScheduleConfig
        let scheduleDue = schedule.isDue(
            lastSuccessMs: s.dictSyncLastTimeMs,
            now: Date(),
            isOnWiFi: Self.isLikelyOnWiFi()
        )
        let cooldownPassed = (s.dictSyncLastAutoAttemptMs <= 0)
            || ((nowMs - s.dictSyncLastAutoAttemptMs) >= Self.keyboardAutoSyncMinIntervalMs)
        let shouldAutoSync = sharedDataPath != nil
            && hasFullAccess
            && hasBackend
            && (s.dictSyncPendingInKeyboard || (scheduleDue && cooldownPassed))

        if !shouldAutoSync {
            // 仅在不触发云端完整同步时做本地防 Jetsam 词频落盘，避免同一次收起连续跑两次 sync_user_data()
            guard nowMs - s.rimeLastSnapshotMs > Self.dismissFlushMinIntervalMs else { return }
            rimeQueue.asyncAfter(deadline: .now() + Self.dismissFlushDelaySec) {
                guard !KeyboardPresence.isVisible, rime.isReady, rime.hasPendingUserDictChanges() else { return }
                if rime.flushUserDataOnDismiss(withMinInterval: 0) {
                    SharedSettings.shared.rimeLastSnapshotMs = ClipboardStore.nowMs()
                }
            }
            return
        }

        guard hasBackend, let sharedDataPath else { return }
        s.dictSyncLastAutoAttemptMs = nowMs

        Task.detached(priority: .utility) { [weak self] in
            guard let self else { return }
            do {
                _ = try await Self.$mergeOnlyWhenHidden.withValue(true) {
                    try await self.performFullSync(
                        sharedDataURL: URL(fileURLWithPath: sharedDataPath, isDirectory: true),
                        userDataURL: userDataURL,
                        rime: rime,
                        shutdownRimeAfterSync: false,
                        incrementReloadToken: false,
                        modeDescription: "键盘自动同步"
                    )
                }
                SharedSettings.shared.dictSyncPendingInKeyboard = false
                SharedSettings.shared.rimeLastSnapshotMs = ClipboardStore.nowMs()
            } catch {
                if KeyboardPresence.isVisible {
                    // 用户又开始打字了：让路，下次收起再同步
                    SharedSettings.shared.dictSyncPendingInKeyboard = true
                    return
                }
                // 键盘扩展内静默记录错误摘要，绝不崩溃或打扰用户
                SharedSettings.shared.dictSyncLastSummary = "键盘自动同步失败：\(error.localizedDescription)"
            }
        }
    }

    // MARK: 核心双向同步流程（下载其他设备快照 → librime sync_user_data 合并导出 → 上传本机快照 → 同步设置与共享短语）

    private func performFullSync(
        sharedDataURL: URL,
        userDataURL: URL,
        rime: RimeBridge,
        shutdownRimeAfterSync: Bool,
        incrementReloadToken: Bool,
        modeDescription: String,
        preferLocalBackup: Bool = false,
        quiet: Bool = false
    ) async throws -> RimeDictSyncResult {
        guard FeatureAvailability.syncEnabled else {
            throw RimeDictSyncError.syncFeatureDisabled
        }

        syncLock.lock()
        if isSyncing {
            syncLock.unlock()
            throw RimeDictSyncError.busy
        }
        isSyncing = true
        syncLock.unlock()

        defer {
            syncLock.lock()
            isSyncing = false
            syncLock.unlock()
        }

        var totalSettingsDownloaded = 0

        func makeWebDavRunner() -> (() async throws -> SyncPassOutcome)? {
            guard let creds = ClipSyncManager.shared.webDavCredentials else { return nil }
            return {
                let dav = WebDavClient(creds: creds, timeout: 25.0)
                let adapter = WebDavSettingsStoreAdapter(client: dav)
                let pass = try await self.runSyncPass(
                    store: adapter,
                    cloudStore: nil,
                    base: creds.baseDir,
                    settingsStateFileName: Self.webDavSettingsStateFile,
                    sharedDataURL: sharedDataURL,
                    userDataURL: userDataURL,
                    rime: rime,
                    preferLocalBackup: preferLocalBackup
                )
                totalSettingsDownloaded += pass.settingsDownloaded
                return pass
            }
        }

        func makeOneDriveRunner() -> (() async throws -> SyncPassOutcome)? {
            guard OneDriveClient.shared.isLoggedIn else { return nil }
            return {
                let adapter = OneDriveSettingsStoreAdapter(client: OneDriveClient.shared, timeout: 25.0)
                let pass = try await self.runSyncPass(
                    store: adapter,
                    cloudStore: nil,
                    base: CloudStore.rootBaseDir,
                    settingsStateFileName: Self.oneDriveSettingsStateFile,
                    sharedDataURL: sharedDataURL,
                    userDataURL: userDataURL,
                    rime: rime,
                    preferLocalBackup: preferLocalBackup
                )
                totalSettingsDownloaded += pass.settingsDownloaded
                return pass
            }
        }

        func makeRelayRunner() -> (() async throws -> SyncPassOutcome)? {
            guard let access = ClipSyncManager.shared.cloudAccess() else { return nil }
            return {
                // 从 WebDAV 搬旧数据只在第一次换到 Cloudflare 时做，自建中继从空的开始
                let selfHosted = SyncInvite.isSelfHosted(access.baseUrl)
                var migrated = selfHosted || SharedSettings.shared.dictSyncCfMigrated
                if !migrated, let davRunner = makeWebDavRunner() {
                    do {
                        _ = try await davRunner()
                        migrated = true
                    } catch {
                        if SyncFailoverCoordinator.isCancellation(error) { throw error }
                    }
                } else {
                    migrated = true
                }
                let cloud = CloudStore(access: access, timeout: 25.0, quiet: quiet)
                let pass = try await self.runSyncPass(
                    store: cloud,
                    cloudStore: cloud,
                    base: CloudStore.rootBaseDir,
                    settingsStateFileName: access.settingsStateFileName,
                    sharedDataURL: sharedDataURL,
                    userDataURL: userDataURL,
                    rime: rime,
                    preferLocalBackup: preferLocalBackup
                )
                totalSettingsDownloaded += pass.settingsDownloaded
                if migrated && !selfHosted {
                    SharedSettings.shared.dictSyncCfMigrated = true
                }
                return pass
            }
        }

        let primaryMethod = SharedSettings.shared.syncMethod
        let backupMethod = SharedSettings.shared.syncBackup

        let primaryBackend: (label: String, run: () async throws -> SyncPassOutcome)?
        switch primaryMethod {
        case .cloudflare, .selfhosted:
            primaryBackend = makeRelayRunner().map { (primaryMethod.shortName, $0) }
        case .webdav:
            primaryBackend = makeWebDavRunner().map { ("WebDAV", $0) }
        case .onedrive:
            primaryBackend = makeOneDriveRunner().map { ("OneDrive", $0) }
        case .lan:
            primaryBackend = nil
        }

        let backupBackend: (label: String, run: () async throws -> SyncPassOutcome)?
        switch backupMethod {
        case .webdav:
            backupBackend = makeWebDavRunner().map { ("备用 WebDAV", $0) }
        case .onedrive:
            backupBackend = makeOneDriveRunner().map { ("备用 OneDrive", $0) }
        case .none:
            backupBackend = nil
        }

        guard primaryBackend != nil || backupBackend != nil else {
            if primaryMethod == .lan {
                throw RimeDictSyncError.lanOnlyNoCloudBackend
            }
            throw RimeDictSyncError.missingSyncBackend
        }

        // 主方式成功后备用那一趟仍可能抛取消，编译器会认为下面的 catch 里是第二次赋值，所以不能用 let
        var outcome: SyncPassOutcome
        var usedVia: String
        let nowMs = ClipboardStore.nowMs()
        do {
            if let primary = primaryBackend {
                do {
                    outcome = try await primary.run()
                    usedVia = primary.label
                    if let backup = backupBackend,
                       (nowMs - SharedSettings.shared.dictSyncLastBackupMs) > SyncFailoverCoordinator.backupIntervalMs {
                        do {
                            _ = try await backup.run()
                            SharedSettings.shared.dictSyncLastBackupMs = ClipboardStore.nowMs()
                        } catch {
                            if SyncFailoverCoordinator.isCancellation(error) { throw error }
                        }
                    }
                } catch {
                    if SyncFailoverCoordinator.isCancellation(error) { throw error }
                    guard let backup = backupBackend else { throw error }
                    outcome = try await backup.run()
                    usedVia = backup.label
                    SharedSettings.shared.dictSyncLastBackupMs = ClipboardStore.nowMs()
                }
            } else {
                let backup = backupBackend!
                outcome = try await backup.run()
                usedVia = backup.label
                SharedSettings.shared.dictSyncLastBackupMs = ClipboardStore.nowMs()
            }
            SharedSettings.shared.dictSyncLastVia = usedVia
        } catch {
            if shutdownRimeAfterSync {
                await shutdownRimeIfReady(rime)
            }
            throw error
        }
        let viaLabel = "经 \(usedVia)"

        if shutdownRimeAfterSync {
            // 主 App 同步完立即关闭引擎释放 LevelDB 锁，避免与键盘扩展冲突
            await shutdownRimeIfReady(rime)
        } else if totalSettingsDownloaded > 0 {
            // 键盘内直接同步且下载了新的自定义短语或设置，重启引擎会话并恢复用户当前方案与模糊音变体
            let targetSchemaId = SharedSettings.shared.resolvedRimeSchemaId
            await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
                DispatchQueue.global(qos: .utility).async {
                    if rime.restart(withSharedDataDir: sharedDataURL.path, userDataDir: userDataURL.path) {
                        _ = rime.selectSchema(targetSchemaId)
                    }
                    cont.resume()
                }
            }
        }

        if incrementReloadToken {
            SharedSettings.shared.rimeDataReloadToken += 1
        }

        let result = RimeDictSyncResult(
            installationId: outcome.deviceId,
            uploadedDicts: outcome.uploadedDicts,
            downloadedDicts: outcome.downloadedDicts,
            otherDevices: outcome.otherDevices,
            settingsUploaded: outcome.settingsUploaded,
            settingsDownloaded: outcome.settingsDownloaded,
            touchSynced: outcome.touchSynced,
            modeDescription: modeDescription,
            viaLabel: viaLabel
        )

        SharedSettings.shared.dictSyncLastTimeMs = ClipboardStore.nowMs()
        SharedSettings.shared.dictSyncLastSummary = result.summaryText
        return result
    }

    // MARK: 主 App 学到的中文词快照导出与删除（仅 App Group 可用时可安全操作共享 Rime 目录）

    /// 当 App Group 可用且本机中文词库快照缺失或过旧时，触发一次本地 `sync_user_data` 导出快照并立即关闭主 App 侧引擎
    func refreshLocalChineseSnapshotIfPossible() async -> Bool {
        guard !ClipSyncManager.isExtension,
              SharedSettings.shared.isAppGroupAvailable,
              let sharedDataURL = resolveSharedRimeDataURL() else {
            return false
        }
        let userDataURL = SharedSettings.shared.rimeUserDataDirectory()
        _ = ensureInstallationId()
        return await runLocalRimeSyncPass(sharedDataURL: sharedDataURL, userDataURL: userDataURL)
    }

    /// 删除指定中文词：写入负数次数墓碑快照 → 触发本地 `sync_user_data` 合并 → 清理临时墓碑目录
    func deleteChineseLearnedWord(_ text: String) async -> Bool {
        guard !ClipSyncManager.isExtension,
              SharedSettings.shared.isAppGroupAvailable,
              let sharedDataURL = resolveSharedRimeDataURL() else {
            return false
        }
        let userDataURL = SharedSettings.shared.rimeUserDataDirectory()
        let instId = ensureInstallationId()
        guard let ownDir = ChineseUserDict.ownSyncDir(rimeDir: userDataURL, installationId: instId) else {
            return false
        }
        let deleteDir = ownDir.deletingLastPathComponent()
            .appendingPathComponent(ChineseUserDict.deleteDirName, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: deleteDir) }

        // 用户词库里可能还有没写进快照的次数，合并后比快照大，这时按新次数再删一次
        for round in 0..<2 {
            guard let written = try? ChineseUserDict.writeTombstones(ownDir: ownDir, targetDir: deleteDir, text: text) else {
                return false
            }
            if written == 0 {
                if round == 0 { return false }
                break
            }
            guard await runLocalRimeSyncPass(sharedDataURL: sharedDataURL, userDataURL: userDataURL) else { return false }
            try? FileManager.default.removeItem(at: deleteDir)
        }
        SharedSettings.shared.rimeDataReloadToken += 1
        return !ChineseUserDict.list(in: ownDir).contains(where: { $0.text == text })
    }

    private func runLocalRimeSyncPass(sharedDataURL: URL, userDataURL: URL) async -> Bool {
        syncLock.lock()
        if isSyncing {
            syncLock.unlock()
            return false
        }
        isSyncing = true
        syncLock.unlock()
        defer {
            syncLock.lock()
            isSyncing = false
            syncLock.unlock()
        }

        let rime = RimeBridge.sharedInstance()
        let ok: Bool = await withCheckedContinuation { cont in
            DispatchQueue.global(qos: .userInitiated).async {
                if !rime.isReady {
                    guard rime.start(withSharedDataDir: sharedDataURL.path, userDataDir: userDataURL.path) else {
                        cont.resume(returning: false)
                        return
                    }
                }
                let synced = rime.syncUserData()
                if rime.isReady {
                    rime.shutdown()
                }
                cont.resume(returning: synced)
            }
        }
        return ok
    }

    private func shutdownRimeIfReady(_ rime: RimeBridge) async {
        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            DispatchQueue.global(qos: .userInitiated).async {
                if rime.isReady {
                    rime.shutdown()
                }
                cont.resume()
            }
        }
    }

    /// 键盘开着就等它收起，最多等 20 秒
    private static func waitUntilKeyboardHidden() async throws {
        var waited = 0
        while KeyboardPresence.isVisible {
            guard waited < 40 else { throw RimeDictSyncError.busy }
            waited += 1
            try await Task.sleep(nanoseconds: 500_000_000)
        }
    }

    /// 单趟存储同步（WebDAV、OneDrive 与 Cloudflare 共用同一套流程）
    private func runSyncPass(
        store: RemoteSettingsStore,
        cloudStore: CloudStore?,
        base: String,
        settingsStateFileName: String,
        sharedDataURL: URL,
        userDataURL: URL,
        rime: RimeBridge,
        preferLocalBackup: Bool = false
    ) async throws -> SyncPassOutcome {
        let version = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "1.2.0"
        let instInfo = try RimeInstallation.ensureInstallationYaml(
            in: userDataURL,
            preferredId: SharedSettings.shared.dictSyncInstallationId,
            distributionVersion: version
        )
        let deviceId = instInfo.installationId
        SharedSettings.shared.dictSyncInstallationId = deviceId

        try await store.mkcol(base)
        let remoteSelfDir = RimeSyncLayout.remoteDeviceDir(baseDir: base, installationId: deviceId)
        try await store.mkcol(remoteSelfDir)

        // 1. 扫描并下载其他设备的 `.userdb.txt` 到 `<userDataDir>/sync/<other_id>/`
        let topEntries = try await store.list(base)
        let otherDevices = RimeSyncLayout.filterOtherDeviceDirs(from: topEntries, selfId: deviceId)
        var downloadedDicts = 0

        for otherId in otherDevices {
            let remoteOtherDir = RimeSyncLayout.remoteDeviceDir(baseDir: base, installationId: otherId)
            let files = (try? await store.list(remoteOtherDir)) ?? []
            let snapshotFiles = files.filter { RimeSyncLayout.isUserDbSnapshotFile($0) }
            guard !snapshotFiles.isEmpty else { continue }

            let localOtherDir = RimeSyncLayout.localDeviceSyncDir(userDataDir: userDataURL, installationId: otherId)

            for fileName in snapshotFiles {
                let remotePath = RimeSyncLayout.remoteUserDbPath(baseDir: base, installationId: otherId, fileName: fileName)
                let targetURL = localOtherDir.appendingPathComponent(fileName)
                // Cloudflare 上内容与本地快照 SHA-256 一致时跳过下载
                if let cloudStore,
                   let remoteSha = try await cloudStore.entry(remotePath)?.sha256,
                   !remoteSha.isEmpty,
                   let localData = try? Data(contentsOf: targetURL),
                   CloudStore.sha256Hex(localData) == remoteSha {
                    continue
                }
                guard let data = try await store.get(remotePath), !data.isEmpty else { continue }
                try FileManager.default.createDirectory(at: localOtherDir, withIntermediateDirectories: true)
                try RimeSettingsSync.writeAtomically(data: data, to: targetURL)
                downloadedDicts += 1
            }
        }

        if Self.mergeOnlyWhenHidden {
            try await Self.waitUntilKeyboardHidden()
        }
        // 2. 调用 librime `sync_user_data()`：一次性完成合并其他设备词频快照 + 导出本机最新 `.userdb.txt`
        let syncOk: Bool = try await withCheckedThrowingContinuation { cont in
            DispatchQueue.global(qos: .userInitiated).async {
                if !rime.isReady {
                    let started = rime.start(withSharedDataDir: sharedDataURL.path, userDataDir: userDataURL.path)
                    guard started else {
                        cont.resume(throwing: RimeDictSyncError.rimeStartFailed)
                        return
                    }
                }
                let ok = rime.syncUserData()
                cont.resume(returning: ok)
            }
        }
        guard syncOk else {
            throw RimeDictSyncError.rimeSyncFailed
        }

        // 3. 上传本机导出的非空 `.userdb.txt` 到 `<baseDir>/<installation_id>/`
        let localSelfDir = RimeSyncLayout.localDeviceSyncDir(userDataDir: userDataURL, installationId: deviceId)
        var uploadedDicts = 0
        if let localFiles = try? FileManager.default.contentsOfDirectory(
            at: localSelfDir,
            includingPropertiesForKeys: [.fileSizeKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) {
            for fileURL in localFiles {
                let name = fileURL.lastPathComponent
                guard RimeSyncLayout.isUserDbSnapshotFile(name) else { continue }
                guard let data = try? Data(contentsOf: fileURL), !data.isEmpty else { continue }
                let remotePath = RimeSyncLayout.remoteUserDbPath(baseDir: base, installationId: deviceId, fileName: name)
                // Cloudflare 上内容未变时跳过上传
                if let cloudStore,
                   let remoteSha = try await cloudStore.entry(remotePath)?.sha256,
                   !remoteSha.isEmpty,
                   remoteSha == CloudStore.sha256Hex(data) {
                    continue
                }
                try await store.put(remotePath, data: data, contentType: "text/plain; charset=utf-8")
                uploadedDicts += 1
            }
        }

        // 4. 同步触摸习惯模型（`_touch_model/touch_model.json`，对齐安卓 IfboardSync.kt）
        var touchSynced = false
        do {
            TypoCorrector.shared.reloadFromStorage(baseDirectory: userDataURL)
            let touchDir = RimeSyncLayout.remoteTouchModelDir(baseDir: base)
            let touchPath = RimeSyncLayout.remoteTouchModelPath(baseDir: base)
            try await store.mkcol(touchDir)
            let remoteBlob = try await store.getWithMeta(touchPath)
            if let remoteData = remoteBlob?.data,
               !remoteData.isEmpty,
               let remoteStr = String(data: remoteData, encoding: .utf8) {
                let merged = TypoCorrector.shared.mergeFromSyncJson(
                    remoteStr,
                    lastSyncedRemoteAt: SharedSettings.shared.touchModelRemoteAt(settingsStateFileName)
                )
                if let pushJson = merged.toPushJson, let pushData = pushJson.data(using: .utf8) {
                    var skipPut = false
                    if let cloudStore,
                       let remoteSha = try await cloudStore.entry(touchPath)?.sha256,
                       !remoteSha.isEmpty,
                       remoteSha == CloudStore.sha256Hex(pushData) {
                        skipPut = true
                    }
                    if !skipPut {
                        try await store.put(touchPath, data: pushData, contentType: "application/json; charset=utf-8")
                    }
                    if let ts = merged.syncedRemoteAt {
                        SharedSettings.shared.setTouchModelRemoteAt(ts, settingsStateFileName)
                    }
                    touchSynced = true
                } else if merged.outcome == .updatedLocal {
                    if let ts = merged.syncedRemoteAt {
                        SharedSettings.shared.setTouchModelRemoteAt(ts, settingsStateFileName)
                    }
                    touchSynced = true
                }
            } else if TypoCorrector.shared.snapshot().samples > 0 {
                let json = TypoCorrector.shared.exportSyncJson()
                if let pushData = json.data(using: .utf8) {
                    try await store.put(touchPath, data: pushData, contentType: "application/json; charset=utf-8")
                    if let ts = TypoCorrector.parsePayload(json)?.updatedAt {
                        SharedSettings.shared.setTouchModelRemoteAt(ts, settingsStateFileName)
                    }
                    touchSynced = true
                }
            }
        } catch {
            // 触摸习惯同步失败不阻断词库与设置主同步流程
        }

        // 5. 同步个人设置（`_settings/ios/`）与跨平台共享自定义短语（`_settings/shared/`）
        let stateFile = userDataURL.appendingPathComponent(settingsStateFileName)
        if preferLocalBackup {
            // 「以备份为准」：把本地同步文件 mtime 刷新为当前时间并清掉旧状态，让本地备份覆盖云端旧设置
            try? FileManager.default.removeItem(at: stateFile)
            let now = Date()
            for scope in [RimeSettingsSync.Scope.ios, RimeSettingsSync.Scope.shared] {
                for fileName in scope.files {
                    let localURL = userDataURL.appendingPathComponent(fileName)
                    if FileManager.default.fileExists(atPath: localURL.path) {
                        try? FileManager.default.setAttributes([.modificationDate: now], ofItemAtPath: localURL.path)
                    }
                }
            }
        }
        let settingsOutcome = try await RimeSettingsSync.syncAll(
            rimeDir: userDataURL,
            stateFile: stateFile,
            store: store,
            baseDir: base,
            deviceId: deviceId
        )
        if settingsOutcome.downloaded > 0 || settingsOutcome.uploaded > 0 {
            _ = WordLearner.shared.reloadManualIfChanged(in: userDataURL)
            if !SharedSettings.shared.isAppGroupAvailable {
                let manualText = WordLearner.readManualText(in: userDataURL)
                if !WordLearner.parseManual(manualText).isEmpty || SharedSettings.shared.personalCompletionsBridgeText != nil {
                    SharedSettings.shared.personalCompletionsBridgeText = manualText
                    SettingsBridge.shared.syncInBackground()
                }
            }
        }

        return SyncPassOutcome(
            deviceId: deviceId,
            uploadedDicts: uploadedDicts,
            downloadedDicts: downloadedDicts,
            otherDevices: otherDevices,
            settingsUploaded: settingsOutcome.uploaded,
            settingsDownloaded: settingsOutcome.downloaded,
            touchSynced: touchSynced
        )
    }
}
