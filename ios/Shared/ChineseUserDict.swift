import Foundation

/// 查看与删除中文里打过的词（纯 Foundation，行为对齐安卓 `ChineseUserDict.kt`）：
/// - 读：`<rimeDir>/sync/<installation_id>/*.userdb.txt`（跳过 `ifb_learn.userdb.txt`）；
/// - 删：写入次数为负数的墓碑快照到 `sync/ifboard-delete/`，由 librime `syncUserData()` 合并生效。
public enum ChineseUserDict {
    public struct Word: Equatable, Identifiable {
        public var id: String { text }
        public let text: String
        public let count: Int

        public init(text: String, count: Int) {
            self.text = text
            self.count = count
        }
    }

    public struct Row: Equatable {
        public let db: String
        public let code: String
        public let text: String
        public let count: Int

        public init(db: String, code: String, text: String, count: Int) {
            self.db = db
            self.code = code
            self.text = text
            self.count = count
        }
    }

    public static let suffix = ".userdb.txt"
    public static let deleteDirName = "ifboard-delete"

    /// 本机快照目录：`<rimeDir>/sync/<installation_id>`
    public static func ownSyncDir(rimeDir: URL, installationId: String?) -> URL? {
        let resolvedId: String?
        if let installationId, !installationId.isEmpty {
            resolvedId = installationId
        } else {
            let yamlURL = rimeDir.appendingPathComponent(RimeInstallation.installationFileName)
            let yamlText = (try? String(contentsOf: yamlURL, encoding: .utf8)) ?? ""
            resolvedId = RimeInstallation.parseInstallationId(from: yamlText)
        }
        guard let id = resolvedId, !id.isEmpty else { return nil }
        return rimeDir
            .appendingPathComponent(RimeInstallation.defaultSyncSubdirName, isDirectory: true)
            .appendingPathComponent(id, isDirectory: true)
    }

    /// 检查本机中文词库快照是否缺失或滞后于 `.userdb` 目录修改时间
    public static func isStale(rimeDir: URL, installationId: String?) -> Bool {
        guard let ownDir = ownSyncDir(rimeDir: rimeDir, installationId: installationId) else { return false }
        let fm = FileManager.default
        guard let entries = try? fm.contentsOfDirectory(
            at: rimeDir,
            includingPropertiesForKeys: [.isDirectoryKey],
            options: [.skipsHiddenFiles]
        ) else {
            return false
        }
        let dbs = entries.filter { url in
            let name = url.lastPathComponent
            let isDir = (try? url.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) ?? false
            return isDir && name.hasSuffix(".userdb") && name != "ifb_learn.userdb"
        }
        for db in dbs {
            let snap = ownDir.appendingPathComponent(db.lastPathComponent + ".txt")
            guard fm.fileExists(atPath: snap.path) else { return true }
            let snapAttrs = try? fm.attributesOfItem(atPath: snap.path)
            let snapMod = (snapAttrs?[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0
            let dbFiles = (try? fm.contentsOfDirectory(at: db, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
            let latestDbMod: TimeInterval = dbFiles.compactMap { url -> TimeInterval? in
                guard let vals = try? url.resourceValues(forKeys: [.contentModificationDateKey]) else { return nil }
                return vals.contentModificationDate?.timeIntervalSince1970
            }.max() ?? 0
            if snapMod + 60.0 < latestDbMod {
                return true
            }
        }
        return false
    }

    /// 列出指定快照目录中的中文学词（2 字以上含汉字、c > 0，按次数降序）
    public static func list(in snapshotDir: URL) -> [Word] {
        var counts: [String: Int] = [:]
        for row in rows(in: snapshotDir) where row.count > 0 {
            counts[row.text] = max(counts[row.text] ?? 0, row.count)
        }
        return counts.map { Word(text: $0.key, count: $0.value) }
            .sorted { lhs, rhs in
                if lhs.count != rhs.count { return lhs.count > rhs.count }
                return lhs.text < rhs.text
            }
    }

    public static func rows(in snapshotDir: URL) -> [Row] {
        let fm = FileManager.default
        guard let files = try? fm.contentsOfDirectory(at: snapshotDir, includingPropertiesForKeys: nil) else {
            return []
        }
        var out: [Row] = []
        for file in files {
            let name = file.lastPathComponent
            guard name.hasSuffix(suffix), name != "ifb_learn\(suffix)" else { continue }
            let db = String(name.dropLast(suffix.count))
            guard let text = try? String(contentsOf: file, encoding: .utf8) else { continue }
            for line in text.components(separatedBy: .newlines) {
                if line.isEmpty || line.hasPrefix("#") { continue }
                let parts = line.split(separator: "\t", omittingEmptySubsequences: false)
                guard parts.count >= 3 else { continue }
                let word = String(parts[1])
                guard isChineseWord(word) else { continue }
                let c = parseCountField(String(parts[2])) ?? 0
                out.append(Row(db: db, code: String(parts[0]), text: word, count: c))
            }
        }
        return out
    }

    /// 写入负数次数墓碑文件到 `targetDir`（如 `sync/ifboard-delete/`），供后续 `syncUserData()` 合并删除
    @discardableResult
    public static func writeTombstones(ownDir: URL, targetDir: URL, text: String) throws -> Int {
        let hits = rows(in: ownDir).filter { $0.text == text && $0.count > 0 }
        guard !hits.isEmpty else { return 0 }
        try FileManager.default.createDirectory(at: targetDir, withIntermediateDirectories: true)

        let grouped = Dictionary(grouping: hits, by: \.db)
        for (db, dbRows) in grouped {
            let srcURL = ownDir.appendingPathComponent(db + suffix)
            let srcText = (try? String(contentsOf: srcURL, encoding: .utf8)) ?? ""
            var headerLines: [String] = []
            for line in srcText.components(separatedBy: .newlines) {
                if line.hasPrefix("#") {
                    headerLines.append(line)
                } else {
                    break
                }
            }
            let tick = headerLines
                .first { $0.hasPrefix("#@/tick\t") }
                .map { String($0.dropFirst("#@/tick\t".count)).trimmingCharacters(in: .whitespaces) }
                ?? "1"
            let tombstoneLines = dbRows.map { row in
                "\(row.code)\t\(row.text)\tc=\(-(row.count + 1)) d=0 t=\(tick)"
            }
            let body = (headerLines + tombstoneLines).joined(separator: "\n") + "\n"
            let dstURL = targetDir.appendingPathComponent(db + suffix)
            try RimeSettingsSync.writeAtomically(data: Data(body.utf8), to: dstURL)
        }
        return hits.count
    }

    /// 单字不算「学到的词」，仅列 2 个字符以上且包含汉字的词
    public static func isChineseWord(_ s: String) -> Bool {
        guard s.unicodeScalars.count >= 2 else { return false }
        return s.unicodeScalars.contains(where: isHanIdeograph)
    }

    private static func isHanIdeograph(_ scalar: UnicodeScalar) -> Bool {
        let v = scalar.value
        return (v >= 0x4E00 && v <= 0x9FFF)
            || (v >= 0x3400 && v <= 0x4DBF)
            || (v >= 0xF900 && v <= 0xFAFF)
            || (v >= 0x20000 && v <= 0x2CEAF)
    }

    private static func parseCountField(_ field: String) -> Int? {
        guard let range = field.range(of: "c=") else { return nil }
        var idx = range.upperBound
        var chars: [Character] = []
        if idx < field.endIndex && field[idx] == "-" {
            chars.append("-")
            idx = field.index(after: idx)
        }
        while idx < field.endIndex && field[idx].isNumber {
            chars.append(field[idx])
            idx = field.index(after: idx)
        }
        return chars.isEmpty ? nil : Int(String(chars))
    }
}
