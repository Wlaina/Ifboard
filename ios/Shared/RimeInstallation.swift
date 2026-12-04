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
