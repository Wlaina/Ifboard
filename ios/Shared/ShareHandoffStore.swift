import Foundation

/// App Group 跨进程待发文件暂存仓库：
/// Share Extension 内存上限严格（约 120 MB），当 App Group 可用时，可将分享的大文件流式复制到共享容器，
/// 再通过 `ifboard://transfer?batch=<id>` 唤醒主 App 接力发送。
struct PendingTransferBatch: Codable, Equatable {
    struct Entry: Codable, Equatable, Identifiable {
        let id: String
        let fileName: String
        let relativePath: String
        let mimeType: String
        let sizeBytes: Int64
    }

    let batchId: String
    let createdAtMs: Int64
    let targetDeviceId: String?
    let entries: [Entry]
}

enum ShareHandoffStore {
    private static let manifestName = "manifest.json"
    private static let expireMs: Int64 = 24 * 60 * 60 * 1000

    /// 将一组文件流式复制到 App Group 的 `PendingTransfers/<batchId>/` 中，返回批次 ID。
    /// 若 App Group 不可用或没有任何可复制的文件，返回 nil。
    static func stageBatch(
        files: [(url: URL, name: String, mime: String)],
        targetDeviceId: String?
    ) -> String? {
        guard !files.isEmpty,
              let root = SharedSettings.shared.sharedPendingTransfersDirectory() else {
            return nil
        }
        cleanupExpiredBatches(in: root)

        let fm = FileManager.default
        let batchId = UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()
        let batchDir = root.appendingPathComponent(batchId, isDirectory: true)
        do {
            try fm.createDirectory(at: batchDir, withIntermediateDirectories: true)
        } catch {
            return nil
        }

        var entries: [PendingTransferBatch.Entry] = []
        var usedNames = Set<String>()
        for (idx, item) in files.enumerated() {
            let cleanName = FileTransferProtocol.safeFileName(item.name)
            let localName = FileTransferProtocol.uniqueFileName(desired: cleanName) { usedNames.contains($0) }
            usedNames.insert(localName)
            let dst = batchDir.appendingPathComponent(localName)
            do {
                // copyItem 走内核级拷贝/APFS 克隆，不把大文件读进内存
                try fm.copyItem(at: item.url, to: dst)
                let attrs = try fm.attributesOfItem(atPath: dst.path)
                let size = (attrs[.size] as? NSNumber)?.int64Value ?? 0
                entries.append(PendingTransferBatch.Entry(
                    id: "\(batchId)-\(idx)",
                    fileName: cleanName,
                    relativePath: localName,
                    mimeType: item.mime.isEmpty ? FileTransferProtocol.mimeType(forFileName: cleanName) : item.mime,
                    sizeBytes: size
                ))
            } catch {
                continue
            }
        }

        guard !entries.isEmpty else {
            try? fm.removeItem(at: batchDir)
            return nil
        }

        let batch = PendingTransferBatch(
            batchId: batchId,
            createdAtMs: ClipboardStore.nowMs(),
            targetDeviceId: targetDeviceId,
            entries: entries
        )
        let manifestURL = batchDir.appendingPathComponent(manifestName)
        do {
            let data = try JSONEncoder().encode(batch)
            try data.write(to: manifestURL, options: .atomic)
            return batchId
        } catch {
            try? fm.removeItem(at: batchDir)
            return nil
        }
    }

    /// 读取指定批次及其文件 URL 列表
    static func loadBatch(_ batchId: String) -> (batch: PendingTransferBatch, fileURLs: [(entry: PendingTransferBatch.Entry, url: URL)])? {
        guard !batchId.isEmpty,
              let root = SharedSettings.shared.sharedPendingTransfersDirectory() else {
            return nil
        }
        let batchDir = root.appendingPathComponent(batchId, isDirectory: true)
        let manifestURL = batchDir.appendingPathComponent(manifestName)
        guard let data = try? Data(contentsOf: manifestURL),
              let batch = try? JSONDecoder().decode(PendingTransferBatch.self, from: data) else {
            return nil
        }
        let fm = FileManager.default
        var list: [(PendingTransferBatch.Entry, URL)] = []
        for entry in batch.entries {
            let url = batchDir.appendingPathComponent(entry.relativePath)
            if fm.fileExists(atPath: url.path) {
                list.append((entry, url))
            }
        }
        guard !list.isEmpty else {
            removeBatch(batchId)
            return nil
        }
        return (batch, list)
    }

    /// 扫描所有待处理的批次（当 URL 未带具体 batchId 但共享目录里有未消费批次时）
    static func listBatchIds() -> [String] {
        guard let root = SharedSettings.shared.sharedPendingTransfersDirectory() else { return [] }
        cleanupExpiredBatches(in: root)
        let fm = FileManager.default
        guard let names = try? fm.contentsOfDirectory(atPath: root.path) else { return [] }
        return names.filter { name in
            let manifest = root.appendingPathComponent(name, isDirectory: true).appendingPathComponent(manifestName)
            return fm.fileExists(atPath: manifest.path)
        }.sorted()
    }

    static func removeBatch(_ batchId: String) {
        guard !batchId.isEmpty,
              let root = SharedSettings.shared.sharedPendingTransfersDirectory() else {
            return
        }
        let batchDir = root.appendingPathComponent(batchId, isDirectory: true)
        try? FileManager.default.removeItem(at: batchDir)
    }

    static func cleanupExpiredBatches(in root: URL? = SharedSettings.shared.sharedPendingTransfersDirectory()) {
        guard let root else { return }
        let fm = FileManager.default
        let nowMs = ClipboardStore.nowMs()
        guard let dirs = try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: [.contentModificationDateKey]) else {
            return
        }
        for dir in dirs {
            let manifestURL = dir.appendingPathComponent(manifestName)
            if let data = try? Data(contentsOf: manifestURL),
               let batch = try? JSONDecoder().decode(PendingTransferBatch.self, from: data) {
                if nowMs - batch.createdAtMs > expireMs {
                    try? fm.removeItem(at: dir)
                }
            } else if let values = try? dir.resourceValues(forKeys: [.contentModificationDateKey]),
                      let mdate = values.contentModificationDate,
                      Date().timeIntervalSince(mdate) > 3600 {
                try? fm.removeItem(at: dir)
            }
        }
    }
}
