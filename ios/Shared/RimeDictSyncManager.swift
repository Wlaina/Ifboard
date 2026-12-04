import Foundation

/// 词库与输入习惯同步结果
struct RimeDictSyncResult {
    let installationId: String
    let uploadedDicts: Int
    let downloadedDicts: Int
    let otherDevices: [String]
    let settingsUploaded: Int
    let settingsDownloaded: Int
    let modeDescription: String

    var summaryText: String {
        var parts: [String] = []
        parts.append("上传词库 \(uploadedDicts) 份")
        parts.append("拉取 \(downloadedDicts) 份")
        if !otherDevices.isEmpty {
            parts.append("其他设备 \(otherDevices.count) 台（\(otherDevices.joined(separator: "、"))）")
        }
        if settingsUploaded > 0 || settingsDownloaded > 0 {
            parts.append("设置/短语 ↑\(settingsUploaded) ↓\(settingsDownloaded)")
        }
        return parts.joined(separator: "，")
    }
}

enum RimeDictSyncError: Error, LocalizedError {
    case missingWebDavCredentials
    case missingSharedRimeData
    case rimeStartFailed
    case rimeSyncFailed
    case busy
    case requiresKeyboardFallback(cloudDevices: [String], cloudSettingsCount: Int)

    var errorDescription: String? {
        switch self {
        case .missingWebDavCredentials:
            return "请先在「剪贴板同步与配对」中配置并保存 WebDAV 账号与应用专用密码"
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

/// 将 `WebDavClient` 适配为 `RemoteSettingsStore` 供 `RimeSettingsSync` 使用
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
/// - 自动按 App Group 是否可用选择执行策略：
///   1. **App Group 可用**：主 App 直接操作共享 `Rime` 用户目录并执行同步，完成后关闭主 App 侧引擎释放 LevelDB 锁并递增重载代次号，键盘扩展下次弹出自动加载合并结果；
///   2. **无 App Group（免费签名 / Sideloadly）**：退回到键盘扩展在收起后的空闲时间执行同步，且严格限频（最多每 30 分钟一次），兼顾扩展内存安全。
final class RimeDictSyncManager {
    static let shared = RimeDictSyncManager()

    /// 键盘退回模式自动同步最小间隔：30 分钟
    static let keyboardAutoSyncMinIntervalMs: Int64 = 30 * 60 * 1000
    /// 键盘收起时用户词频快照最小刷新间隔：2 分钟
    static let dismissFlushMinIntervalSec: TimeInterval = 120.0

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

    private let syncLock = NSLock()
    private var isSyncing = false

    private init() {}

    var currentMode: ExecutionMode {
        SharedSettings.shared.isAppGroupAvailable ? .mainAppSharedGroup : .keyboardFallback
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
        let version = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "0.7.0"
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
        guard let creds = ClipSyncManager.shared.webDavCredentials else {
            throw RimeDictSyncError.missingWebDavCredentials
        }

        // 若未启用 App Group：主 App 无法读写键盘扩展的私有 Rime 目录，改为探测云端状态并提示用户退回键盘空闲同步
        guard SharedSettings.shared.isAppGroupAvailable else {
            let dav = WebDavClient(creds: creds, timeout: 15.0)
            let entries = (try? await dav.list(creds.baseDir)) ?? []
            let selfId = SharedSettings.shared.dictSyncInstallationId ?? ""
            let devices = RimeSyncLayout.filterOtherDeviceDirs(from: entries, selfId: selfId)
            let adapter = WebDavSettingsStoreAdapter(client: dav)
            let settingsCount = (try? await RimeSettingsSync.countCloudSettings(store: adapter, baseDir: creds.baseDir)) ?? 0
            SharedSettings.shared.dictSyncPendingInKeyboard = true
            throw RimeDictSyncError.requiresKeyboardFallback(cloudDevices: devices, cloudSettingsCount: settingsCount)
        }

        guard let sharedDataURL = resolveSharedRimeDataURL() else {
            throw RimeDictSyncError.missingSharedRimeData
        }
        let userDataURL = SharedSettings.shared.rimeUserDataDirectory()

        return try await performFullSync(
            creds: creds,
            sharedDataURL: sharedDataURL,
            userDataURL: userDataURL,
            rime: RimeBridge.sharedInstance(),
            shutdownRimeAfterSync: true,
            incrementReloadToken: true,
            modeDescription: "主 App 同步"
        )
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
        // 第一步：防 Jetsam 词频落盘（无论是否开启同步都执行）
        rimeQueue.async {
            if rime.isReady {
                _ = rime.flushUserDataOnDismiss(withMinInterval: Self.dismissFlushMinIntervalSec)
            }
        }

        // 第二步：仅在无 App Group（退回键盘模式）且有完全访问且配置了 WebDAV 时做空闲限频同步
        guard !SharedSettings.shared.isAppGroupAvailable else { return }
        guard hasFullAccess else { return }
        guard let creds = ClipSyncManager.shared.webDavCredentials else { return }
        guard let sharedDataPath else { return }

        let nowMs = ClipboardStore.nowMs()
        let lastAttempt = SharedSettings.shared.dictSyncLastAutoAttemptMs
        let pending = SharedSettings.shared.dictSyncPendingInKeyboard
        if !pending && lastAttempt > 0 && (nowMs - lastAttempt) < Self.keyboardAutoSyncMinIntervalMs {
            return
        }
        SharedSettings.shared.dictSyncLastAutoAttemptMs = nowMs

        Task.detached(priority: .utility) { [weak self] in
            guard let self else { return }
            do {
                _ = try await self.performFullSync(
                    creds: creds,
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
        creds: WebDavCredentials,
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

        let version = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "0.7.0"
        let instInfo = try RimeInstallation.ensureInstallationYaml(
            in: userDataURL,
            preferredId: SharedSettings.shared.dictSyncInstallationId,
            distributionVersion: version
        )
        let deviceId = instInfo.installationId
        SharedSettings.shared.dictSyncInstallationId = deviceId

        let dav = WebDavClient(creds: creds, timeout: 25.0)
        let base = creds.baseDir
        try await dav.mkcol(base)
        let remoteSelfDir = RimeSyncLayout.remoteDeviceDir(baseDir: base, installationId: deviceId)
        try await dav.mkcol(remoteSelfDir)

        // 1. 扫描并下载其他设备的 `.userdb.txt` 到 `<userDataDir>/sync/<other_id>/`
        let topEntries = try await dav.list(base)
        let otherDevices = RimeSyncLayout.filterOtherDeviceDirs(from: topEntries, selfId: deviceId)
        var downloadedDicts = 0

        for otherId in otherDevices {
            let remoteOtherDir = RimeSyncLayout.remoteDeviceDir(baseDir: base, installationId: otherId)
            let files = (try? await dav.list(remoteOtherDir)) ?? []
            let snapshotFiles = files.filter { RimeSyncLayout.isUserDbSnapshotFile($0) }
            guard !snapshotFiles.isEmpty else { continue }

            let localOtherDir = RimeSyncLayout.localDeviceSyncDir(userDataDir: userDataURL, installationId: otherId)
            try FileManager.default.createDirectory(at: localOtherDir, withIntermediateDirectories: true)

            for fileName in snapshotFiles {
                let remotePath = RimeSyncLayout.remoteUserDbPath(baseDir: base, installationId: otherId, fileName: fileName)
                guard let data = try await dav.get(remotePath), !data.isEmpty else { continue }
                let targetURL = localOtherDir.appendingPathComponent(fileName)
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
                if shutdownRimeAfterSync {
                    // 主 App 同步完立即关闭引擎释放 LevelDB 锁，避免与键盘扩展冲突
                    rime.shutdown()
                }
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
                try await dav.put(remotePath, data: data, contentType: "text/plain; charset=utf-8")
                uploadedDicts += 1
            }
        }

        // 4. 同步个人设置（`_settings/ios/`）与跨平台共享自定义短语（`_settings/shared/`）
        let stateFile = userDataURL.appendingPathComponent("ifboard_settings_sync.json")
        let settingsAdapter = WebDavSettingsStoreAdapter(client: dav)
        let settingsOutcome = try await RimeSettingsSync.syncAll(
            rimeDir: userDataURL,
            stateFile: stateFile,
            store: settingsAdapter,
            baseDir: base,
            deviceId: deviceId
        )

        // 5. 若是在键盘内直接同步且下载了新的自定义短语或设置，重启引擎会话使其立即生效
        if !shutdownRimeAfterSync && settingsOutcome.downloaded > 0 {
            await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
                DispatchQueue.global(qos: .utility).async {
                    _ = rime.restart(withSharedDataDir: sharedDataURL.path, userDataDir: userDataURL.path)
                    cont.resume()
                }
            }
        }

        if incrementReloadToken {
            SharedSettings.shared.rimeDataReloadToken += 1
        }

        let result = RimeDictSyncResult(
            installationId: deviceId,
            uploadedDicts: uploadedDicts,
            downloadedDicts: downloadedDicts,
            otherDevices: otherDevices,
            settingsUploaded: settingsOutcome.uploaded,
            settingsDownloaded: settingsOutcome.downloaded,
            modeDescription: modeDescription
        )

        SharedSettings.shared.dictSyncLastTimeMs = ClipboardStore.nowMs()
        SharedSettings.shared.dictSyncLastSummary = result.summaryText
        return result
    }
}
