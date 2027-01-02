import Foundation

/// 零第三方依赖的标准 ZIP 归档器（Store 模式 + 标准 IEEE CRC32，纯 Foundation，iOS / Android / Windows / macOS 通用）
public enum SimpleZipArchive {
    public struct Entry: Equatable {
        public let path: String
        public let data: Data

        public init(path: String, data: Data) {
            self.path = path
            self.data = data
        }
    }

    public enum ZipError: Error, LocalizedError {
        case invalidArchive
        case unsupportedCompression(UInt16)
        case corruptEntry(String)

        public var errorDescription: String? {
            switch self {
            case .invalidArchive: return "备份文件格式无效（不是合法的 ZIP 归档）"
            case .unsupportedCompression(let method): return "暂不支持的 ZIP 压缩算法（method=\(method)）"
            case .corruptEntry(let name): return "备份内文件校验失败：\(name)"
            }
        }
    }

    private static let crcTable: [UInt32] = {
        (0..<256).map { i -> UInt32 in
            var c = UInt32(i)
            for _ in 0..<8 {
                c = (c & 1) != 0 ? (0xEDB88320 ^ (c >> 1)) : (c >> 1)
            }
            return c
        }
    }()

    public static func crc32(_ data: Data) -> UInt32 {
        var crc: UInt32 = 0xFFFFFFFF
        for b in data {
            let idx = Int((crc ^ UInt32(b)) & 0xFF)
            crc = crcTable[idx] ^ (crc >> 8)
        }
        return crc ^ 0xFFFFFFFF
    }

    public static func pack(_ entries: [Entry]) -> Data {
        var out = Data()
        var central = Data()
        var count: UInt16 = 0

        for entry in entries {
            let nameData = Data(entry.path.utf8)
            let data = entry.data
            let crc = crc32(data)
            let localOffset = UInt32(out.count)
            let size32 = UInt32(data.count)
            let nameLen = UInt16(nameData.count)

            // Local file header
            appendUInt32(&out, 0x04034B50)
            appendUInt16(&out, 20) // version needed
            appendUInt16(&out, 0x0800) // UTF-8 flag
            appendUInt16(&out, 0) // Store
            appendUInt16(&out, 0) // mod time
            appendUInt16(&out, 0) // mod date
            appendUInt32(&out, crc)
            appendUInt32(&out, size32)
            appendUInt32(&out, size32)
            appendUInt16(&out, nameLen)
            appendUInt16(&out, 0) // extra len
            out.append(nameData)
            out.append(data)

            // Central directory header
            appendUInt32(&central, 0x02014B50)
            appendUInt16(&central, 20)
            appendUInt16(&central, 20)
            appendUInt16(&central, 0x0800)
            appendUInt16(&central, 0)
            appendUInt16(&central, 0)
            appendUInt16(&central, 0)
            appendUInt32(&central, crc)
            appendUInt32(&central, size32)
            appendUInt32(&central, size32)
            appendUInt16(&central, nameLen)
            appendUInt16(&central, 0) // extra
            appendUInt16(&central, 0) // comment
            appendUInt16(&central, 0) // disk
            appendUInt16(&central, 0) // internal attr
            appendUInt32(&central, 0) // external attr
            appendUInt32(&central, localOffset)
            central.append(nameData)

            count &+= 1
        }

        let centralOffset = UInt32(out.count)
        let centralSize = UInt32(central.count)
        out.append(central)

        // End of central directory
        appendUInt32(&out, 0x06054B50)
        appendUInt16(&out, 0)
        appendUInt16(&out, 0)
        appendUInt16(&out, count)
        appendUInt16(&out, count)
        appendUInt32(&out, centralSize)
        appendUInt32(&out, centralOffset)
        appendUInt16(&out, 0)
        return out
    }

    public static func unpack(_ zipData: Data) throws -> [Entry] {
        let bytes = [UInt8](zipData)
        guard bytes.count >= 22 else { throw ZipError.invalidArchive }

        // 从尾部查找 End of Central Directory 签名 0x06054B50
        let minPos = max(0, bytes.count - 65_557)
        var eocdPos: Int?
        var pos = bytes.count - 22
        while pos >= minPos {
            if readUInt32(bytes, pos) == 0x06054B50 {
                eocdPos = pos
                break
            }
            pos -= 1
        }
        guard let eocd = eocdPos else { throw ZipError.invalidArchive }

        let totalEntries = Int(readUInt16(bytes, eocd + 10))
        let centralSize = Int(readUInt32(bytes, eocd + 12))
        let centralOffset = Int(readUInt32(bytes, eocd + 16))
        guard centralOffset >= 0, centralOffset + centralSize <= bytes.count else {
            throw ZipError.invalidArchive
        }

        var entries: [Entry] = []
        var cursor = centralOffset
        for _ in 0..<totalEntries {
            guard cursor + 46 <= bytes.count, readUInt32(bytes, cursor) == 0x02014B50 else {
                throw ZipError.invalidArchive
            }
            let method = readUInt16(bytes, cursor + 10)
            let expectedCRC = readUInt32(bytes, cursor + 16)
            let compSize = Int(readUInt32(bytes, cursor + 20))
            let uncompSize = Int(readUInt32(bytes, cursor + 24))
            let nameLen = Int(readUInt16(bytes, cursor + 28))
            let extraLen = Int(readUInt16(bytes, cursor + 30))
            let commentLen = Int(readUInt16(bytes, cursor + 32))
            let localOffset = Int(readUInt32(bytes, cursor + 42))

            guard cursor + 46 + nameLen <= bytes.count else { throw ZipError.invalidArchive }
            let name = String(bytes: bytes[(cursor + 46)..<(cursor + 46 + nameLen)], encoding: .utf8) ?? ""
            cursor += 46 + nameLen + extraLen + commentLen

            if name.hasSuffix("/") { continue }
            guard method == 0 else { throw ZipError.unsupportedCompression(method) }
            guard localOffset >= 0, localOffset + 30 <= bytes.count,
                  readUInt32(bytes, localOffset) == 0x04034B50 else {
                throw ZipError.invalidArchive
            }
            let localNameLen = Int(readUInt16(bytes, localOffset + 26))
            let localExtraLen = Int(readUInt16(bytes, localOffset + 28))
            let dataStart = localOffset + 30 + localNameLen + localExtraLen
            let dataEnd = dataStart + compSize
            guard dataEnd <= bytes.count, compSize == uncompSize else {
                throw ZipError.invalidArchive
            }
            let payload = Data(bytes[dataStart..<dataEnd])
            guard crc32(payload) == expectedCRC else {
                throw ZipError.corruptEntry(name)
            }
            entries.append(Entry(path: name, data: payload))
        }
        return entries
    }

    private static func appendUInt16(_ d: inout Data, _ v: UInt16) {
        var le = v.littleEndian
        withUnsafeBytes(of: &le) { d.append(contentsOf: $0) }
    }

    private static func appendUInt32(_ d: inout Data, _ v: UInt32) {
        var le = v.littleEndian
        withUnsafeBytes(of: &le) { d.append(contentsOf: $0) }
    }

    private static func readUInt16(_ b: [UInt8], _ o: Int) -> UInt16 {
        UInt16(b[o]) | (UInt16(b[o + 1]) << 8)
    }

    private static func readUInt32(_ b: [UInt8], _ o: Int) -> UInt32 {
        UInt32(b[o])
            | (UInt32(b[o + 1]) << 8)
            | (UInt32(b[o + 2]) << 16)
            | (UInt32(b[o + 3]) << 24)
    }
}

/// 备份包命名、容量校验、敏感键过滤与每台设备最多保留 3 份规则（纯 Foundation，严格对齐规格 D）
public enum BackupPolicy {
    /// 云端备份上限：20 MB（规格 D）
    public static let maxCloudBackupBytes: Int = 20 * 1024 * 1024
    /// 每台设备在云端最多保留份数（规格 D）
    public static let maxCloudBackupsPerDevice: Int = 3
    /// 云端备份目录名
    public static let cloudBackupsDirName = "_backups"

    /// 备份内禁止出现的文件或偏好键关键词（双重防护：设备号、密钥、密码、令牌、同步进度、大模型）
    public static let forbiddenFileNames: Set<String> = [
        "installation.yaml",
        "ifboard_settings_sync.json",
        "ifboard_settings_sync_cf.json",
        "ifboard_settings_sync_od.json",
    ]

    /// 自建中继的同步进度，每个服务器和房间一份
    public static let selfHostedStatePrefix = "ifboard_settings_sync_self_"
    /// 触摸习惯同步到哪里；自建中继在后面加上进度文件名，各记各的
    public static let touchModelRemoteTsKey = "ifboard.dict.touch_model_remote_ts"

    public static let forbiddenPreferenceKeys: Set<String> = [
        // 地址里带着访问密钥（安卓、Windows 同样不进备份）
        "ifboard.clip.self_hosted_url",
        "ifboard.rime.grammar_wanted",
        "ifboard.rime.grammar_progress",
        "ifboard.clip.device_id",
        "ifboard.clip.dev_app",
        "ifboard.clip.dev_kb",
        "ifboard.dict.installation_id",
        "ifboard.dict.last_sync_ms",
        "ifboard.dict.last_backup_ms",
        "ifboard.dict.last_auto_attempt_ms",
        "ifboard.clip.last_pc_clip_id",
        // 刚复制、还没发出去的原文
        "ifboard.clip.pending_outbox",
        "ifboard.clip.dav_etags",
        "ifboard.clip.cloud_seen",
        "ifboard.clip.cloud_file_seen",
        "ifboard.od.cid_used",
        "ifboard.od.account",
        "ifboard.kb.personal_completions_text",
        "ifboard.kb.quick_phrases_json",
    ]

    /// 同步方式、中转地址、WebDAV 账号与 OneDrive 应用 ID 需与本机钥匙串密码/令牌匹配，恢复备份时作为一整组处理（对齐安卓 `PrefsBackup.syncKeys`）
    public static let syncGroupPreferenceKeys: Set<String> = [
        "ifb_sync_method",
        "ifb_sync_backup",
        "ifboard.clip.relay_url",
        "ifboard.webdav.url",
        "ifboard.webdav.user",
        "ifboard.webdav.dir",
        "ifboard.od.client_id",
    ]

    /// 本机存在其中任一非空项即视为已设置过同步（对齐安卓 `PrefsBackup.syncMarks`）
    public static let syncConfiguredMarkKeys: Set<String> = [
        "ifb_sync_method",
        "ifboard.clip.relay_url",
        "ifboard.clip.self_hosted_url",
        "ifboard.webdav.user",
        "ifboard.od.account",
    ]

    /// 判断本机是否已设置过同步（用户偏好中任一同步标记非空，或本机钥匙串已有 WebDAV/OneDrive 凭证）
    public static func hasConfiguredSync(
        localPrefs: [String: Any],
        hasLocalCredentials: Bool = false
    ) -> Bool {
        if hasLocalCredentials { return true }
        for key in syncConfiguredMarkKeys {
            if let s = localPrefs[key] as? String,
               !s.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return true
            }
        }
        return false
    }

    /// 计算恢复备份时实际应写入的偏好键：
    /// 1. 过滤所有设备私有与敏感键；
    /// 2. 若本机已设置过同步，整组保留本机的同步方式、中转地址、WebDAV 账号与 OneDrive 应用 ID，防止地址丢失或账号密码不匹配；
    ///    若本机从未设置过同步，则允许采用备份里的这组同步配置（不含密码/令牌）。
    public static func preferencesToApplyOnRestore(
        backupPrefs: [String: Any],
        localPrefs: [String: Any],
        hasLocalSyncCredentials: Bool = false
    ) -> [String: Any] {
        var filtered = filterBackupPreferences(backupPrefs)
        if hasConfiguredSync(localPrefs: localPrefs, hasLocalCredentials: hasLocalSyncCredentials) {
            for key in syncGroupPreferenceKeys {
                filtered.removeValue(forKey: key)
            }
        }
        return filtered
    }

    /// 判断是否为受支持的备份文件名（明文 `.zip` 或加密 `.ifbbackup`）
    public static func isBackupFileName(_ name: String) -> Bool {
        let lower = name.lowercased()
        return !lower.hasSuffix("/") && (lower.hasSuffix(".zip") || lower.hasSuffix(".\(EncryptedBackupEnvelope.fileExtension)"))
    }

    /// 生成符合规格 D 的备份文件名：`<平台>-<设备名简称>-<yyyyMMdd-HHmm>.zip`（加密时为 `.ifbbackup`）
    public static func makeBackupFileName(
        platform: String,
        deviceName: String,
        date: Date = Date(),
        timeZone: TimeZone = .current,
        encrypted: Bool = false
    ) -> String {
        let shortPlat = sanitizeToken(platform, fallback: "ios", maxLen: 12).lowercased()
        let shortDev = sanitizeToken(deviceName, fallback: "device", maxLen: 18)
        let df = DateFormatter()
        df.locale = Locale(identifier: "en_US_POSIX")
        df.timeZone = timeZone
        df.dateFormat = "yyyyMMdd-HHmm"
        let ext = encrypted ? EncryptedBackupEnvelope.fileExtension : "zip"
        return "\(shortPlat)-\(shortDev)-\(df.string(from: date)).\(ext)"
    }

    public static func devicePrefix(platform: String, deviceName: String) -> String {
        let shortPlat = sanitizeToken(platform, fallback: "ios", maxLen: 12).lowercased()
        let shortDev = sanitizeToken(deviceName, fallback: "device", maxLen: 18)
        return "\(shortPlat)-\(shortDev)-"
    }

    /// 找出同一台设备超出 `maxKeep`（默认 3 份）应删除的旧备份文件名（明文 `.zip` 与加密 `.ifbbackup` 统一计数）
    public static func filesToPrune(
        allNames: [String],
        devicePrefix: String,
        maxKeep: Int = maxCloudBackupsPerDevice
    ) -> [String] {
        let matching = allNames
            .filter { $0.hasPrefix(devicePrefix) && isBackupFileName($0) }
            .sorted(by: >) // yyyyMMdd-HHmm 字典倒序即时间倒序
        guard matching.count > maxKeep else { return [] }
        return Array(matching.dropFirst(maxKeep))
    }

    /// 过滤不应进入备份的偏好键（兜底校验）
    public static func filterBackupPreferences(_ raw: [String: Any]) -> [String: Any] {
        var clean: [String: Any] = [:]
        for (k, v) in raw {
            if forbiddenPreferenceKeys.contains(k) || k.hasPrefix(touchModelRemoteTsKey) { continue }
            let lower = k.lowercased()
            if lower.contains("password") || lower.contains("token") || lower.contains("secret") || lower.contains("keychain") {
                continue
            }
            clean[k] = v
        }
        return clean
    }

    /// 判断备份文件是否安全允许打包（排除设备配置、同步进度、`.gram` 大模型、`.tsv` 外语词典）
    public static func isAllowedBackupRimeFile(_ fileName: String) -> Bool {
        if forbiddenFileNames.contains(fileName) || fileName.hasPrefix(selfHostedStatePrefix) { return false }
        if fileName.hasSuffix(".gram") || fileName.hasSuffix(".tsv") || fileName.hasSuffix(".bin") { return false }
        return true
    }

    private static func sanitizeToken(_ raw: String, fallback: String, maxLen: Int) -> String {
        let allowed = CharacterSet.alphanumerics
        var out = ""
        for scalar in raw.unicodeScalars {
            if allowed.contains(scalar) {
                out.unicodeScalars.append(scalar)
            }
            if out.count >= maxLen { break }
        }
        return out.isEmpty ? fallback : out
    }
}
