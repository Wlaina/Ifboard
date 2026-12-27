import Foundation

/// Rime `installation.yaml` 管理与词库同步路径布局工具（纯 Foundation，可在 SwiftPM 单测中验证）
public struct RimeInstallationInfo: Equatable {
    public let installationId: String
    public let syncDir: String
    public let yamlURL: URL

    public init(installationId: String, syncDir: String, yamlURL: URL) {
        self.installationId = installationId
        self.syncDir = syncDir
        self.yamlURL = yamlURL
    }
}

public enum RimeInstallation {
    public static let installationFileName = "installation.yaml"
    public static let defaultSyncSubdirName = "sync"
    public static let idPrefix = "ifboard-ios-"

    /// 从 `installation.yaml` 文本中提取 `installation_id`（支持双引号、单引号或无引号，忽略行尾注释）
    public static func parseInstallationId(from yamlText: String) -> String? {
        parseScalarValue(key: "installation_id", from: yamlText)
    }

    /// 从 `installation.yaml` 文本中提取 `sync_dir`
    public static func parseSyncDir(from yamlText: String) -> String? {
        parseScalarValue(key: "sync_dir", from: yamlText)
    }

    private static func parseScalarValue(key: String, from yamlText: String) -> String? {
        let prefix = "\(key):"
        for rawLine in yamlText.components(separatedBy: .newlines) {
            let trimmed = rawLine.trimmingCharacters(in: .whitespaces)
            guard !trimmed.isEmpty, !trimmed.hasPrefix("#") else { continue }
            guard trimmed.hasPrefix(prefix) else { continue }
            var value = String(trimmed.dropFirst(prefix.count)).trimmingCharacters(in: .whitespaces)
            if value.isEmpty { return nil }

            if value.hasPrefix("\"") {
                if let endQuote = value.dropFirst().firstIndex(of: "\"") {
                    let inner = String(value[value.index(after: value.startIndex)..<endQuote])
                    return inner.isEmpty ? nil : inner
                }
            } else if value.hasPrefix("'") {
                if let endQuote = value.dropFirst().firstIndex(of: "'") {
                    let inner = String(value[value.index(after: value.startIndex)..<endQuote])
                    return inner.isEmpty ? nil : inner
                }
            } else {
                if let hashIdx = value.firstIndex(of: "#") {
                    value = String(value[..<hashIdx]).trimmingCharacters(in: .whitespaces)
                }
                return value.isEmpty ? nil : value
            }
        }
        return nil
    }

    /// 生成 iOS 唯一设备号：`ifboard-ios-<8位随机小写十六进制>`
    public static func generateInstallationId() -> String {
        let bytes = ClipSyncCrypto.randomBytes(4)
        return idPrefix + ClipSyncCrypto.hexLower(bytes)
    }

    /// 确保 `userDataDir/installation.yaml` 存在且包含有效的 `installation_id` 与当前沙盒有效的 `sync_dir`。
    /// - 若已有合法 `installation_id`，保持不变；
    /// - 每次更新 `sync_dir` 为当前 `userDataDir/sync` 绝对路径，防止 iOS 容器路径 UUID 变化导致同步写错路径；
    /// - 保留文件中用户可能写入的其他键（如 `distribution_code_name` 等）。
    @discardableResult
    public static func ensureInstallationYaml(
        in userDataDir: URL,
        preferredId: String? = nil,
        distributionVersion: String = "0.7.0"
    ) throws -> RimeInstallationInfo {
        let fm = FileManager.default
        try fm.createDirectory(at: userDataDir, withIntermediateDirectories: true)
        let syncURL = userDataDir.appendingPathComponent(defaultSyncSubdirName, isDirectory: true)
        try fm.createDirectory(at: syncURL, withIntermediateDirectories: true)

        let yamlURL = userDataDir.appendingPathComponent(installationFileName)
        let existingText = (try? String(contentsOf: yamlURL, encoding: .utf8)) ?? ""
        let existingId = parseInstallationId(from: existingText)
        let existingSyncDir = parseSyncDir(from: existingText)

        let finalId: String
        if let existingId, !existingId.isEmpty {
            finalId = existingId
        } else if let preferredId, !preferredId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            finalId = preferredId.trimmingCharacters(in: .whitespacesAndNewlines)
        } else {
            finalId = generateInstallationId()
        }

        let desiredSyncDir = syncURL.path
        let needsWrite = !fm.fileExists(atPath: yamlURL.path)
            || existingId != finalId
            || existingSyncDir != desiredSyncDir

        if needsWrite {
            let updatedText = renderInstallationYaml(
                existingText: existingText,
                installationId: finalId,
                syncDir: desiredSyncDir,
                distributionVersion: distributionVersion
            )
            let tmpURL = userDataDir.appendingPathComponent("\(installationFileName).tmp")
            try Data(updatedText.utf8).write(to: tmpURL, options: .atomic)
            if fm.fileExists(atPath: yamlURL.path) {
                _ = try fm.replaceItemAt(yamlURL, withItemAt: tmpURL)
            } else {
                try fm.moveItem(at: tmpURL, to: yamlURL)
            }
        }

        return RimeInstallationInfo(
            installationId: finalId,
            syncDir: desiredSyncDir,
            yamlURL: yamlURL
        )
    }

    /// 构造或原地更新 `installation.yaml` 文本内容（保留其他已有字段）
    public static func renderInstallationYaml(
        existingText: String,
        installationId: String,
        syncDir: String,
        distributionVersion: String = "0.7.0"
    ) -> String {
        let escapedId = yamlEscapeDoubleQuoted(installationId)
        let escapedSyncDir = yamlEscapeDoubleQuoted(syncDir)
        let idLine = "installation_id: \"\(escapedId)\""
        let syncLine = "sync_dir: \"\(escapedSyncDir)\""

        if existingText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return [
                "distribution_code_name: Ifboard",
                "distribution_name: Ifboard",
                "distribution_version: \"\(yamlEscapeDoubleQuoted(distributionVersion))\"",
                idLine,
                syncLine,
                "",
            ].joined(separator: "\n")
        }

        var lines = existingText.components(separatedBy: .newlines)
        // 去掉末尾连续空行，最后统一补一个换行
        while lines.last?.isEmpty == true {
            lines.removeLast()
        }

        var replacedId = false
        var replacedSyncDir = false
        for i in 0..<lines.count {
            let trimmed = lines[i].trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("installation_id:") {
                lines[i] = idLine
                replacedId = true
            } else if trimmed.hasPrefix("sync_dir:") {
                lines[i] = syncLine
                replacedSyncDir = true
            }
        }
        if !replacedId {
            lines.append(idLine)
        }
        if !replacedSyncDir {
            lines.append(syncLine)
        }
        return lines.joined(separator: "\n") + "\n"
    }

    private static func yamlEscapeDoubleQuoted(_ s: String) -> String {
        s.replacingOccurrences(of: "\\", with: "\\\\")
            .replacingOccurrences(of: "\"", with: "\\\"")
    }
}

/// 词库 WebDAV 同步路径布局与过滤规则（严格对齐安卓 `IfboardSync.kt` & Windows `WebDavService.cs`）
public enum RimeSyncLayout {
    /// 规范化 WebDAV 根目录（去首尾斜杠，空则默认 `"Ifboard"`）
    public static func normalizedBaseDir(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        return trimmed.isEmpty ? "Ifboard" : trimmed
    }

    /// 某台设备在 WebDAV 上的目录：`<baseDir>/<installationId>`
    public static func remoteDeviceDir(baseDir: String, installationId: String) -> String {
        "\(normalizedBaseDir(baseDir))/\(installationId)"
    }

    /// 某台设备的 `.userdb.txt` 在 WebDAV 上的完整相对路径：`<baseDir>/<installationId>/<fileName>`
    public static func remoteUserDbPath(baseDir: String, installationId: String, fileName: String) -> String {
        "\(remoteDeviceDir(baseDir: baseDir, installationId: installationId))/\(fileName)"
    }

    /// 触摸习惯模型云端目录：`<baseDir>/_touch_model`
    public static func remoteTouchModelDir(baseDir: String) -> String {
        "\(normalizedBaseDir(baseDir))/_touch_model"
    }

    /// 触摸习惯模型云端路径：`<baseDir>/_touch_model/touch_model.json`
    public static func remoteTouchModelPath(baseDir: String) -> String {
        "\(remoteTouchModelDir(baseDir: baseDir))/touch_model.json"
    }

    /// 本地某台设备的同步快照目录：`<userDataDir>/sync/<installationId>`
    public static func localDeviceSyncDir(userDataDir: URL, installationId: String) -> URL {
        userDataDir
            .appendingPathComponent(RimeInstallation.defaultSyncSubdirName, isDirectory: true)
            .appendingPathComponent(installationId, isDirectory: true)
    }

    /// 过滤 WebDAV 根目录下的其他设备文件夹（与安卓一致：跳过本机目录、`_` 开头内部目录和 `.` 开头隐藏目录）
    public static func filterOtherDeviceDirs(from entries: [String], selfId: String) -> [String] {
        var result: [String] = []
        var seen = Set<String>()
        for entry in entries {
            guard entry.hasSuffix("/") else { continue }
            let name = String(entry.dropLast()).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            guard !name.isEmpty,
                  name != selfId,
                  !name.hasPrefix("_"),
                  !name.hasPrefix(".") else {
                continue
            }
            if seen.insert(name).inserted {
                result.append(name)
            }
        }
        return result.sorted()
    }

    /// 判断是否是合法的用户词典文本快照文件（排除 `.temp.userdb.txt` 等临时文件）
    public static func isUserDbSnapshotFile(_ entryName: String) -> Bool {
        guard !entryName.hasSuffix("/") else { return false }
        guard entryName.hasSuffix(".userdb.txt") else { return false }
        if entryName.hasPrefix(".") { return false }
        return true
    }
}

/// 键盘退回模式（无 App Group）下的词库自动同步调度与状态格式化（纯 Foundation，供单元测试验证）
public enum RimeSyncSchedule {
    public static let defaultMinIntervalMs: Int64 = 30 * 60 * 1000
    public static let defaultNotifyDelayMs: Int64 = 15 * 1000
    public static let defaultNotifyCooldownMs: Int64 = 4 * 60 * 60 * 1000

    /// 收到云中转 `"files"` 通知后应等待的毫秒数：先等 `delayMs`（默认 15 秒），且距上次通知同步至少间隔 `cooldownMs`（默认 4 小时），上限封顶避免系统时间往回调时等太久
    public static func notifySyncWaitMs(
        lastNotifySyncMs: Int64,
        nowMs: Int64,
        delayMs: Int64 = defaultNotifyDelayMs,
        cooldownMs: Int64 = defaultNotifyCooldownMs
    ) -> Int64 {
        guard lastNotifySyncMs > 0 else { return delayMs }
        let remainCooldown = (lastNotifySyncMs + cooldownMs) - nowMs
        let upper = max(delayMs, cooldownMs)
        return min(upper, max(delayMs, remainCooldown))
    }

    /// 判断键盘收起时是否应触发一次空闲自动同步：
    /// - 仅在无 App Group、已开启「允许完全访问」且已配置 WebDAV 时启用；
    /// - 若有待执行标记（`pending == true`）则放行；否则距上次尝试需间隔至少 `minIntervalMs`（默认 30 分钟）。
    public static func shouldTriggerKeyboardIdleSync(
        appGroupAvailable: Bool,
        hasFullAccess: Bool,
        hasWebDav: Bool,
        pending: Bool,
        lastAttemptMs: Int64,
        nowMs: Int64,
        minIntervalMs: Int64 = defaultMinIntervalMs
    ) -> Bool {
        guard !appGroupAvailable, hasFullAccess, hasWebDav else {
            return false
        }
        if pending {
            return true
        }
        if lastAttemptMs <= 0 {
            return true
        }
        return (nowMs - lastAttemptMs) >= minIntervalMs
    }

    /// 距离下一次键盘空闲自动同步允许执行的剩余秒数（0 表示随时可触发）
    public static func nextAutoSyncRemainingSeconds(
        lastAttemptMs: Int64,
        nowMs: Int64,
        minIntervalMs: Int64 = defaultMinIntervalMs
    ) -> Int {
        guard lastAttemptMs > 0 else { return 0 }
        let elapsed = nowMs - lastAttemptMs
        if elapsed >= minIntervalMs { return 0 }
        let remainMs = max(0, minIntervalMs - elapsed)
        return Int((remainMs + 999) / 1000)
    }

    /// 格式化毫秒时间戳供键盘内状态卡片展示
    public static func formatSyncTimestamp(
        ms: Int64,
        timeZone: TimeZone = .current
    ) -> String {
        guard ms > 0 else { return "尚未同步" }
        let date = Date(timeIntervalSince1970: TimeInterval(ms) / 1000.0)
        let df = DateFormatter()
        df.locale = Locale(identifier: "en_US_POSIX")
        df.timeZone = timeZone
        df.dateFormat = "yyyy-MM-dd HH:mm:ss"
        return df.string(from: date)
    }
}

/// 主同步（Cloudflare）+ 备用同步（WebDAV 网盘）协调器（纯逻辑，行为对齐安卓 `IfboardSync.syncNow`）：
/// - 优先走 Cloudflare；失败且网盘已配好时改走备用网盘；
/// - 取消（`CancellationError` 或 `URLError.cancelled`）绝不触发回落；
/// - 主同步成功且距上次网盘同步超过 7 天时，顺带同步一次网盘（顺带同步失败不影响主同步结果）。
public enum SyncFailoverCoordinator {
    /// 顺带同步备用网盘的间隔：7 天（毫秒）
    public static let backupIntervalMs: Int64 = 7 * 24 * 60 * 60 * 1000

    public enum SyncVia: String, Equatable {
        case cloudflare = "Cloudflare"
        case webdav = "网盘"
        case backupWebdav = "备用网盘"
    }

    public struct Outcome<T> {
        public let value: T
        public let via: SyncVia
        public let didBackupSync: Bool

        public init(value: T, via: SyncVia, didBackupSync: Bool) {
            self.value = value
            self.via = via
            self.didBackupSync = didBackupSync
        }
    }

    public static func isCancellation(_ error: Error) -> Bool {
        if error is CancellationError { return true }
        if let urlError = error as? URLError, urlError.code == .cancelled { return true }
        let ns = error as NSError
        return ns.domain == NSURLErrorDomain && ns.code == NSURLErrorCancelled
    }

    public static func run<T>(
        hasCloud: Bool,
        hasBackup: Bool,
        lastBackupMs: Int64,
        nowMs: Int64,
        runCloud: () async throws -> T,
        runBackup: () async throws -> T
    ) async throws -> Outcome<T> {
        if !hasCloud {
            let value = try await runBackup()
            return Outcome(value: value, via: .webdav, didBackupSync: true)
        }

        let cloudValue: T
        do {
            cloudValue = try await runCloud()
        } catch {
            if isCancellation(error) {
                throw error
            }
            guard hasBackup else {
                throw error
            }
            let backupValue = try await runBackup()
            return Outcome(value: backupValue, via: .backupWebdav, didBackupSync: true)
        }

        var didWeeklyBackup = false
        if hasBackup && (nowMs - lastBackupMs > backupIntervalMs) {
            do {
                _ = try await runBackup()
                didWeeklyBackup = true
            } catch {
                if isCancellation(error) {
                    throw error
                }
                // 每周顺带备份网盘失败不影响主同步结果
            }
        }
        return Outcome(value: cloudValue, via: .cloudflare, didBackupSync: didWeeklyBackup)
    }
}

