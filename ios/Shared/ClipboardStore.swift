import Foundation

/// 单条剪贴板历史条目（支持文字及同步过来的图片引用）
public struct ClipboardItem: Codable, Equatable, Identifiable {
    public let id: String
    public var text: String
    public var timestampMs: Int64
    public var pinned: Bool
    public var mime: String
    public var sourceName: String?
    public var imageFileName: String?

    public var isImage: Bool {
        mime.hasPrefix("image/") && imageFileName != nil
    }

    public init(
        id: String,
        text: String,
        timestampMs: Int64,
        pinned: Bool = false,
        mime: String = "text/plain",
        sourceName: String? = nil,
        imageFileName: String? = nil
    ) {
        self.id = id
        self.text = text
        self.timestampMs = timestampMs
        self.pinned = pinned
        self.mime = mime
        self.sourceName = sourceName
        self.imageFileName = imageFileName
    }
}

/// 剪贴板历史存储（纯 Foundation，支持 App Group 跨进程共享与单元测试）。
/// 保留规则严格对齐安卓：未固定条目最多保留 20 条且最长保留 1 天（24 小时）；已固定条目不受限制。
/// 剪贴板记录（没固定的文字和截图）保留多久，超过就自动清理；与安卓 `ClipboardKeep.kt` 一致，默认 1 天
public enum ClipboardKeep: String, CaseIterable, Identifiable {
    case hour1 = "hour1"
    case day1 = "day1"
    case day3 = "day3"
    case day7 = "day7"
    case day30 = "day30"
    case forever = "forever"

    public var id: String { rawValue }

    /// 0 表示一直保留
    public var ms: Int64 {
        switch self {
        case .hour1: return 60 * 60 * 1000
        case .day1: return 24 * 60 * 60 * 1000
        case .day3: return 3 * 24 * 60 * 60 * 1000
        case .day7: return 7 * 24 * 60 * 60 * 1000
        case .day30: return 30 * 24 * 60 * 60 * 1000
        case .forever: return 0
        }
    }

    public var displayName: String {
        switch self {
        case .hour1: return "1 小时"
        case .day1: return "1 天（默认）"
        case .day3: return "3 天"
        case .day7: return "7 天"
        case .day30: return "30 天"
        case .forever: return "一直保留"
        }
    }
}

public final class ClipboardStore {
    public static let maxUnpinnedCount = 20
    public static let maxUnpinnedAgeMs: Int64 = 24 * 60 * 60 * 1000

    public static let shared = ClipboardStore(storageDirectory: ClipboardStore.defaultStorageDirectory())

    private let lock = NSLock()
    private let storageDir: URL
    private let fileURL: URL
    private let imagesDir: URL
    private var items: [ClipboardItem] = []
    private var lastLoadedModDate: Date?
    private var unpinnedLimit: Int = ClipboardStore.maxUnpinnedCount
    /// 用户在本机固定、取消固定或删除了固定条目（任意线程）
    public var onPinsChanged: (() -> Void)?
    /// 未固定记录保留多久（毫秒，0 = 一直保留）
    private var unpinnedMaxAgeMs: Int64 = ClipboardStore.maxUnpinnedAgeMs

    /// 改「剪贴板记录保留多久」：立即按新时间清一次
    public func setKeep(_ keep: ClipboardKeep, nowMs: Int64 = ClipboardStore.nowMs()) {
        lock.lock()
        defer { lock.unlock() }
        guard unpinnedMaxAgeMs != keep.ms else { return }
        unpinnedMaxAgeMs = keep.ms
        try? Data(String(keep.ms).utf8).write(to: keepFileURL, options: .atomic)
        reloadIfChangedLocked(nowMs: nowMs)
        if pruneLocked(nowMs: nowMs) {
            saveLocked()
        }
    }

    /// 当前生效的未固定条目数量上限（默认 20，范围 10...100，对齐安卓 `clipboard_limit`）
    public var maxUnpinnedLimit: Int {
        lock.lock()
        let v = unpinnedLimit
        lock.unlock()
        return v
    }

    public func setMaxUnpinnedLimit(_ limit: Int, nowMs: Int64 = ClipboardStore.nowMs()) {
        let clamped = min(100, max(10, limit))
        lock.lock()
        defer { lock.unlock() }
        guard unpinnedLimit != clamped else { return }
        unpinnedLimit = clamped
        reloadIfChangedLocked(nowMs: nowMs)
        if pruneLocked(nowMs: nowMs) {
            saveLocked()
        }
    }

    public init(storageDirectory: URL) {
        self.storageDir = storageDirectory
        self.fileURL = storageDirectory.appendingPathComponent("clipboard_history.json")
        self.imagesDir = storageDirectory.appendingPathComponent("clip_images", isDirectory: true)
        try? FileManager.default.createDirectory(at: storageDirectory, withIntermediateDirectories: true)
        try? FileManager.default.createDirectory(at: imagesDir, withIntermediateDirectories: true)
        // 保留时长要在读记录之前定好：读的时候就会按它清理（连截图文件一起删），
        // 用默认的 1 天会把选了「一直保留」的旧记录误删
        if let raw = try? String(contentsOf: keepFileURL, encoding: .utf8),
           let v = Int64(raw.trimmingCharacters(in: .whitespacesAndNewlines)), v >= 0 {
            unpinnedMaxAgeMs = v
        }
        reloadFromDiskLocked(nowMs: Self.nowMs())
    }

    /// 「剪贴板记录保留多久」另存一份在记录旁边（毫秒，0 = 一直保留），进程一启动就能用上
    private var keepFileURL: URL { storageDir.appendingPathComponent("clipboard_keep.txt") }

    public static func defaultStorageDirectory() -> URL {
        let fm = FileManager.default
        if let groupURL = fm.containerURL(forSecurityApplicationGroupIdentifier: SigningInfo.resolvedAppGroupID) {
            let dir = groupURL
                .appendingPathComponent("Library", isDirectory: true)
                .appendingPathComponent("Application Support", isDirectory: true)
                .appendingPathComponent("Ifboard", isDirectory: true)
            if (try? fm.createDirectory(at: dir, withIntermediateDirectories: true)) != nil {
                return dir
            }
        }
        if let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first {
            let dir = appSupport.appendingPathComponent("Ifboard", isDirectory: true)
            if (try? fm.createDirectory(at: dir, withIntermediateDirectories: true)) != nil {
                return dir
            }
        }
        return URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true)
            .appendingPathComponent("Ifboard", isDirectory: true)
    }

    public static func nowMs() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1000)
    }

    /// 跨进程同步：若磁盘文件被另一进程修改过，自动重新载入
    public func reloadIfChanged(nowMs: Int64 = ClipboardStore.nowMs()) {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: nowMs)
    }

    public func recentItems(nowMs: Int64 = ClipboardStore.nowMs()) -> [ClipboardItem] {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: nowMs)
        if pruneLocked(nowMs: nowMs) {
            saveLocked()
        }
        return items
            .filter { !$0.pinned }
            .sorted { $0.timestampMs > $1.timestampMs }
    }

    public func pinnedItems(nowMs: Int64 = ClipboardStore.nowMs()) -> [ClipboardItem] {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: nowMs)
        return items
            .filter { $0.pinned }
            .sorted { $0.timestampMs > $1.timestampMs }
    }

    public var hasUnpinned: Bool {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: Self.nowMs())
        return items.contains { !$0.pinned }
    }

    @discardableResult
    public func addText(
        _ text: String,
        id: String? = nil,
        timestampMs: Int64 = ClipboardStore.nowMs(),
        sourceName: String? = nil,
        nowMs: Int64? = nil
    ) -> ClipboardItem? {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        let effectiveNow = nowMs ?? max(timestampMs, Self.nowMs())
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: effectiveNow)

        if let existingIdx = items.firstIndex(where: { !$0.isImage && $0.text == text }) {
            var existing = items[existingIdx]
            if timestampMs > existing.timestampMs {
                existing.timestampMs = timestampMs
            }
            if let sourceName, !sourceName.isEmpty {
                existing.sourceName = sourceName
            }
            items[existingIdx] = existing
            _ = pruneLocked(nowMs: effectiveNow)
            saveLocked()
            return existing
        }

        let item = ClipboardItem(
            id: id ?? ClipSyncCrypto.hexLower(ClipSyncCrypto.randomBytes(8)),
            text: text,
            timestampMs: timestampMs,
            pinned: false,
            mime: "text/plain",
            sourceName: sourceName,
            imageFileName: nil
        )
        items.append(item)
        _ = pruneLocked(nowMs: effectiveNow)
        saveLocked()
        return item
    }

    @discardableResult
    public func addImage(
        data: Data,
        mime: String,
        id: String,
        timestampMs: Int64 = ClipboardStore.nowMs(),
        sourceName: String? = nil,
        nowMs: Int64? = nil
    ) -> ClipboardItem? {
        guard !data.isEmpty else { return nil }
        let effectiveNow = nowMs ?? max(timestampMs, Self.nowMs())
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: effectiveNow)

        if let existing = items.first(where: { $0.id == id }) {
            return existing
        }

        let ext: String
        switch mime.lowercased() {
        case "image/jpeg", "image/jpg": ext = "jpg"
        case "image/gif": ext = "gif"
        case "image/webp": ext = "webp"
        default: ext = "png"
        }
        let fileName = "img_\(id).\(ext)"
        let target = imagesDir.appendingPathComponent(fileName)
        do {
            try FileManager.default.createDirectory(at: imagesDir, withIntermediateDirectories: true)
            try data.write(to: target, options: .atomic)
        } catch {
            return nil
        }

        let label = sourceName.map { "[图片 · 来自 \($0)]" } ?? "[图片]"
        let item = ClipboardItem(
            id: id,
            text: label,
            timestampMs: timestampMs,
            pinned: false,
            mime: mime,
            sourceName: sourceName,
            imageFileName: fileName
        )
        items.append(item)
        _ = pruneLocked(nowMs: effectiveNow)
        saveLocked()
        return item
    }

    public func imageData(for item: ClipboardItem) -> Data? {
        guard let fileName = item.imageFileName else { return nil }
        let url = imagesDir.appendingPathComponent(fileName)
        return try? Data(contentsOf: url)
    }

    public func setPinned(id: String, pinned: Bool, nowMs: Int64 = ClipboardStore.nowMs()) {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: nowMs)
        guard let idx = items.firstIndex(where: { $0.id == id }) else { return }
        let target = items[idx]
        items[idx].pinned = pinned
        if !target.isImage, target.pinned != pinned {
            updatePinsLocked { doc in
                if pinned { doc.setPinned(target.text, nowMs: nowMs) } else { doc.setUnpinned(target.text, deleted: false, nowMs: nowMs) }
            }
        }
        if !pinned {
            _ = pruneLocked(nowMs: nowMs)
        }
        saveLocked()
    }

    public func delete(id: String) {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: Self.nowMs())
        if let idx = items.firstIndex(where: { $0.id == id }) {
            let removed = items.remove(at: idx)
            deleteImageFileIfNeeded(removed)
            if removed.pinned, !removed.isImage {
                updatePinsLocked { $0.setUnpinned(removed.text, deleted: true, nowMs: Self.nowMs()) }
            }
            saveLocked()
        }
    }

    /// 原子「粘贴并删除」：取出条目文本（或图片数据）并立即从剪贴板历史中删除该条目
    @discardableResult
    public func consumeText(id: String) -> String? {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: Self.nowMs())
        guard let idx = items.firstIndex(where: { $0.id == id && !$0.isImage }) else { return nil }
        let removed = items.remove(at: idx)
        if removed.pinned {
            updatePinsLocked { $0.setUnpinned(removed.text, deleted: true, nowMs: Self.nowMs()) }
        }
        saveLocked()
        return removed.text
    }

    // MARK: 固定条目同步

    private var pinsFileURL: URL { storageDir.appendingPathComponent("clipboard_pins.json") }

    private func loadPinsLocked() -> PinDoc {
        PinDoc.decode(try? Data(contentsOf: pinsFileURL)) ?? PinDoc()
    }

    private func updatePinsLocked(_ change: (inout PinDoc) -> Void) {
        let old = loadPinsLocked()
        var doc = old
        change(&doc)
        guard doc != old else { return }
        try? doc.encoded().write(to: pinsFileURL, options: .atomic)
        if let notify = onPinsChanged { DispatchQueue.global(qos: .utility).async { notify() } }
    }

    /// 本机的固定条目文档；升级前就固定着的也算进来
    public func pinDoc(nowMs: Int64 = ClipboardStore.nowMs()) -> PinDoc {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: nowMs)
        return pinDocLocked()
    }

    private func pinDocLocked() -> PinDoc {
        var doc = loadPinsLocked()
        for item in items where item.pinned && !item.isImage { doc.adopt(item.text, ts: item.timestampMs) }
        return doc
    }

    /// 和别的设备发来的合并，把变动应用到本机记录。返回合并后的文档，以及本机的列表有没有变
    @discardableResult
    public func mergePins(_ remote: PinDoc, nowMs: Int64 = ClipboardStore.nowMs()) -> (doc: PinDoc, changed: Bool) {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: nowMs)
        let mine = pinDocLocked()
        let merged = PinDoc.merge(mine, remote, nowMs: nowMs)
        var changed = false
        for (k, rec) in merged.items where mine.items[k] != rec {
            let idx = items.firstIndex { !$0.isImage && PinDoc.key(for: $0.text) == k }
            if rec.p {
                guard let text = rec.t else { continue }
                if let idx {
                    guard !items[idx].pinned else { continue }
                    items[idx].pinned = true
                } else {
                    items.append(ClipboardItem(
                        id: ClipSyncCrypto.hexLower(ClipSyncCrypto.randomBytes(8)), text: text, timestampMs: rec.ts, pinned: true
                    ))
                }
                changed = true
            } else if let idx, items[idx].pinned {
                if rec.deleted { items.remove(at: idx) } else { items[idx].pinned = false }
                changed = true
            }
        }
        if merged != loadPinsLocked() {
            try? merged.encoded().write(to: pinsFileURL, options: .atomic)
        }
        if changed {
            _ = pruneLocked(nowMs: nowMs)
            saveLocked()
        }
        return (merged, changed)
    }

    /// 一键清空未固定条目，返回删除数量
    @discardableResult
    public func clearUnpinned() -> Int {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked(nowMs: Self.nowMs())
        let removed = items.filter { !$0.pinned }
        guard !removed.isEmpty else { return 0 }
        items.removeAll { !$0.pinned }
        for item in removed {
            deleteImageFileIfNeeded(item)
        }
        saveLocked()
        return removed.count
    }

    // MARK: 内部工具（调用方持有 lock）

    private func pruneLocked(nowMs: Int64) -> Bool {
        let cutoff = unpinnedMaxAgeMs > 0 ? nowMs - unpinnedMaxAgeMs : Int64.min
        let pinned = items.filter { $0.pinned }
        let unpinned = items
            .filter { !$0.pinned }
            .sorted { $0.timestampMs > $1.timestampMs }

        var keptUnpinned: [ClipboardItem] = []
        var dropped: [ClipboardItem] = []
        for item in unpinned {
            if item.timestampMs >= cutoff && keptUnpinned.count < unpinnedLimit {
                keptUnpinned.append(item)
            } else {
                dropped.append(item)
            }
        }
        guard !dropped.isEmpty else { return false }
        for item in dropped {
            deleteImageFileIfNeeded(item)
        }
        items = pinned + keptUnpinned
        return true
    }

    private func deleteImageFileIfNeeded(_ item: ClipboardItem) {
        guard let fileName = item.imageFileName else { return }
        let url = imagesDir.appendingPathComponent(fileName)
        try? FileManager.default.removeItem(at: url)
    }

    private func reloadIfChangedLocked(nowMs: Int64) {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: fileURL.path),
              let mod = attrs[.modificationDate] as? Date else {
            return
        }
        if lastLoadedModDate == nil || mod > lastLoadedModDate! {
            reloadFromDiskLocked(nowMs: nowMs)
        }
    }

    private func reloadFromDiskLocked(nowMs: Int64) {
        guard let data = try? Data(contentsOf: fileURL) else {
            return
        }
        if let decoded = try? JSONDecoder().decode([ClipboardItem].self, from: data) {
            items = decoded
            _ = pruneLocked(nowMs: nowMs)
            if let attrs = try? FileManager.default.attributesOfItem(atPath: fileURL.path),
               let mod = attrs[.modificationDate] as? Date {
                lastLoadedModDate = mod
            }
        }
    }

    private func saveLocked() {
        guard let data = try? JSONEncoder().encode(items) else { return }
        try? FileManager.default.createDirectory(at: storageDir, withIntermediateDirectories: true)
        try? data.write(to: fileURL, options: .atomic)
        if let attrs = try? FileManager.default.attributesOfItem(atPath: fileURL.path),
           let mod = attrs[.modificationDate] as? Date {
            lastLoadedModDate = mod
        }
    }
}
