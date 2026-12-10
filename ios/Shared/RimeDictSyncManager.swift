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

enum RimeDictSyncError: Error, LocalizedError {
    case missingSyncBackend
    case requiresFullAccess
    case missingSharedRimeData
    case rimeStartFailed
    case rimeSyncFailed
    case busy
    case requiresKeyboardFallback(cloudDevices: [String], cloudSettingsCount: Int)

    var errorDescription: String? {
        switch self {
        case .missingSyncBackend:
            return "请先在「剪贴板同步与配对」中填写云中转地址并完成配对，或配置 WebDAV 账号与应用专用密码"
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
            return "当前签名未启用 App Group，主 App 无法直接读写键盘词库（\(devText)，云端设置 \(settingsCount) 项）。已切换为键盘空闲自动同步模式：收起键盘后将自动同步（每 30 分钟最多一次）。"
        }
    }
}

/// 键盘内状态面板展示的词库同步实时快照
struct DictSyncStatusSnapshot {
    let modeTitle: String
    let installationId: String
    let hasFullAccess: Bool
    /// 是否已配置任一可用同步通道（云中转已配对 或 WebDAV 已配置）
    let webDavConfigured: Bool
    /// 通道展示文案（例如「经云中转」「经 WebDAV（host）」或未配置提示）
    let webDavHint: String
    let lastSuccessTimeText: String
    let lastAttemptTimeText: String?
    let lastSummary: String
    let isSyncing: Bool
    let nextAutoSyncRemainingSec: Int
}

/// 将 `WebDavClient` 适配为 `RemoteSettingsStore`，与 `CloudStore` 共用同一套同步流程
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
    static let dismissFlushMinIntervalSec: TimeInterval = 600.0
    /// 收到云中转 `"files"` 通知后的等待与限频参数
    static let notifySyncDelayMs: Int64 = RimeSyncSchedule.defaultNotifyDelayMs
    static let notifySyncCooldownMs: Int64 = RimeSyncSchedule.defaultNotifyCooldownMs

    private static let webDavSettingsStateFile = "ifboard_settings_sync.json"
    private static let cloudSettingsStateFile = "ifboard_settings_sync_cf.json"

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

    /// 中转地址已填并且已配对时走 Cloudflare 文件存储
    var usesCloudStore: Bool {
        ClipSyncManager.shared.cloudAccess() != nil
    }

    /// 只要能走 Cloudflare 或已配置 WebDAV 即可同步
    var isSyncConfigured: Bool {
        usesCloudStore || ClipSyncManager.shared.webDavCredentials != nil
    }

    /// 界面展示的当前同步通道文案
    var syncChannelHint: String {
        if let access = ClipSyncManager.shared.cloudAccess() {
            let host = URL(string: access.baseUrl)?.host ?? ""
            return host.isEmpty ? "经云中转" : "经云中转（\(host)）"
        }
        if let creds = ClipSyncManager.shared.webDavCredentials {
            let host = URL(string: creds.url)?.host ?? ""
            return host.isEmpty ? "经 WebDAV（\(creds.user)）" : "经 WebDAV（\(host)）"
        }
        return "未配置（请在主 App 配置云中转或 WebDAV）"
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

    /// 主 App 点击「立即同步」入口
    func syncFromMainApp() async throws -> RimeDictSyncResult {
        let cloudAccess = ClipSyncManager.shared.cloudAccess()
        let webDavCreds = ClipSyncManager.shared.webDavCredentials
        guard cloudAccess != nil || webDavCreds != nil else {
            throw RimeDictSyncError.missingSyncBackend
        }

        // 若未启用 App Group：主 App 无法读写键盘扩展的私有 Rime 目录，改为探测云端状态并提示用户退回键盘空闲同步
        guard SharedSettings.shared.isAppGroupAvailable else {
            let probeStore: RemoteSettingsStore
            let probeBase: String
            if let cloudAccess {
                probeStore = CloudStore(access: cloudAccess, timeout: 15.0)
                probeBase = CloudStore.rootBaseDir
            } else {
                let creds = webDavCreds!
                probeStore = WebDavSettingsStoreAdapter(client: WebDavClient(creds: creds, timeout: 15.0))
                probeBase = creds.baseDir
            }
            let entries = (try? await probeStore.list(probeBase)) ?? []
            let selfId = SharedSettings.shared.dictSyncInstallationId ?? ""
            let devices = RimeSyncLayout.filterOtherDeviceDirs(from: entries, selfId: selfId)
            let settingsCount = (try? await RimeSettingsSync.countCloudSettings(store: probeStore, baseDir: probeBase)) ?? 0
            SharedSettings.shared.dictSyncPendingInKeyboard = true
            throw RimeDictSyncError.requiresKeyboardFallback(cloudDevices: devices, cloudSettingsCount: settingsCount)
        }

        guard let sharedDataURL = resolveSharedRimeDataURL() else {
            throw RimeDictSyncError.missingSharedRimeData
        }
        let userDataURL = SharedSettings.shared.rimeUserDataDirectory()

        return try await performFullSync(
            sharedDataURL: sharedDataURL,
            userDataURL: userDataURL,
            rime: RimeBridge.sharedInstance(),
            shutdownRimeAfterSync: true,
            incrementReloadToken: true,
            modeDescription: "主 App 同步"
        )
    }

    /// 中转 WebSocket 收到文本 `"files"`：仅主 App 在前台时触发一次同步（先等 15 秒，两次之间至少隔 30 分钟）。
    /// 键盘扩展内存受限，绝不由此触发。
    func onCloudFilesChanged() {
        guard !ClipSyncManager.isExtension else { return }
        guard usesCloudStore else { return }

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
            guard !ClipSyncManager.isExtension, self.usesCloudStore, SharedSettings.shared.isAppGroupAvailable else {
                return
            }
            self.syncLock.lock()
            let busyNow = self.isSyncing
            if !busyNow {
                self.lastNotifySyncMs = ClipboardStore.nowMs()
            }
            self.syncLock.unlock()
            guard !busyNow else { return }

            if (try? await self.syncFromMainApp()) != nil {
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
        let hasBackend = isSyncConfigured
        let nowMs = ClipboardStore.nowMs()
        let shouldAutoSync = sharedDataPath != nil && RimeSyncSchedule.shouldTriggerKeyboardIdleSync(
            appGroupAvailable: s.isAppGroupAvailable,
            hasFullAccess: hasFullAccess,
            hasWebDav: hasBackend,
            pending: s.dictSyncPendingInKeyboard,
            lastAttemptMs: s.dictSyncLastAutoAttemptMs,
            nowMs: nowMs,
            minIntervalMs: Self.keyboardAutoSyncMinIntervalMs
        )

        if !shouldAutoSync {
            // 仅在不触发云端完整同步时做本地防 Jetsam 词频落盘，避免同一次收起连续跑两次 sync_user_data()
            rimeQueue.async {
                if rime.isReady {
                    _ = rime.flushUserDataOnDismiss(withMinInterval: Self.dismissFlushMinIntervalSec)
                }
            }
            return
        }

        guard hasBackend, let sharedDataPath else { return }
        s.dictSyncLastAutoAttemptMs = nowMs

        Task.detached(priority: .utility) { [weak self] in
            guard let self else { return }
            do {
                _ = try await self.performFullSync(
                    sharedDataURL: URL(fileURLWithPath: sharedDataPath, isDirectory: true),
                    userDataURL: userDataURL,
                    rime: rime,
                    shutdownRimeAfterSync: false,
                    incrementReloadToken: false,
                    modeDescription: "键盘空闲同步"
                )
                SharedSettings.shared.dictSyncPendingInKeyboard = false
            } catch {
                // 键盘扩展内静默记录错误摘要，绝不崩溃或打扰用户
                SharedSettings.shared.dictSyncLastSummary = "键盘空闲同步失败：\(error.localizedDescription)"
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
        modeDescription: String
    ) async throws -> RimeDictSyncResult {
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

        let cloudAccess = ClipSyncManager.shared.cloudAccess()
        let webDavCreds = ClipSyncManager.shared.webDavCredentials
        guard cloudAccess != nil || webDavCreds != nil else {
            throw RimeDictSyncError.missingSyncBackend
        }

        let outcome: SyncPassOutcome
        let viaLabel: String
        var totalSettingsDownloaded = 0

        do {
            if let cloudAccess {
                viaLabel = "经云中转"
                // 第一次走 Cloudflare 时，如果配了 WebDAV，先按旧逻辑完整跑一次 WebDAV 同步合并旧数据，再上传到 Cloudflare
                var migrated = SharedSettings.shared.dictSyncCfMigrated
                if !migrated, let webDavCreds {
                    let dav = WebDavClient(creds: webDavCreds, timeout: 25.0)
                    let adapter = WebDavSettingsStoreAdapter(client: dav)
                    do {
                        let mig = try await runSyncPass(
                            store: adapter,
                            cloudStore: nil,
                            base: webDavCreds.baseDir,
                            settingsStateFileName: Self.webDavSettingsStateFile,
                            sharedDataURL: sharedDataURL,
                            userDataURL: userDataURL,
                            rime: rime
                        )
                        totalSettingsDownloaded += mig.settingsDownloaded
                        migrated = true
                    } catch {
                        // WebDAV 迁移失败：继续同步 Cloudflare，但不记「已迁移」，下次再试
                    }
                } else {
                    migrated = true
                }

                let cloud = CloudStore(access: cloudAccess, timeout: 25.0)
                outcome = try await runSyncPass(
                    store: cloud,
                    cloudStore: cloud,
                    base: CloudStore.rootBaseDir,
                    settingsStateFileName: Self.cloudSettingsStateFile,
                    sharedDataURL: sharedDataURL,
                    userDataURL: userDataURL,
                    rime: rime
                )
                totalSettingsDownloaded += outcome.settingsDownloaded
                if migrated {
                    SharedSettings.shared.dictSyncCfMigrated = true
                }
            } else {
                viaLabel = "经 WebDAV"
                let creds = webDavCreds!
                let dav = WebDavClient(creds: creds, timeout: 25.0)
                let adapter = WebDavSettingsStoreAdapter(client: dav)
                outcome = try await runSyncPass(
                    store: adapter,
                    cloudStore: nil,
                    base: creds.baseDir,
                    settingsStateFileName: Self.webDavSettingsStateFile,
                    sharedDataURL: sharedDataURL,
                    userDataURL: userDataURL,
                    rime: rime
                )
                totalSettingsDownloaded += outcome.settingsDownloaded
            }
        } catch {
            if shutdownRimeAfterSync {
                await shutdownRimeIfReady(rime)
            }
            throw error
        }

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

    /// 单趟存储同步（WebDAV 与 Cloudflare 共用同一套流程）
    private func runSyncPass(
        store: RemoteSettingsStore,
        cloudStore: CloudStore?,
        base: String,
        settingsStateFileName: String,
        sharedDataURL: URL,
        userDataURL: URL,
        rime: RimeBridge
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
                    lastSyncedRemoteAt: SharedSettings.shared.touchModelLastSyncedRemoteAt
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
                        SharedSettings.shared.touchModelLastSyncedRemoteAt = ts
                    }
                    touchSynced = true
                } else if merged.outcome == .updatedLocal {
                    if let ts = merged.syncedRemoteAt {
                        SharedSettings.shared.touchModelLastSyncedRemoteAt = ts
                    }
                    touchSynced = true
                }
            } else if TypoCorrector.shared.snapshot().samples > 0 {
                let json = TypoCorrector.shared.exportSyncJson()
                if let pushData = json.data(using: .utf8) {
                    try await store.put(touchPath, data: pushData, contentType: "application/json; charset=utf-8")
                    if let ts = TypoCorrector.parsePayload(json)?.updatedAt {
                        SharedSettings.shared.touchModelLastSyncedRemoteAt = ts
                    }
                    touchSynced = true
                }
            }
        } catch {
            // 触摸习惯同步失败不阻断词库与设置主同步流程
        }

        // 5. 同步个人设置（`_settings/ios/`）与跨平台共享自定义短语（`_settings/shared/`）
        let stateFile = userDataURL.appendingPathComponent(settingsStateFileName)
        let settingsOutcome = try await RimeSettingsSync.syncAll(
            rimeDir: userDataURL,
            stateFile: stateFile,
            store: store,
            baseDir: base,
            deviceId: deviceId
        )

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
