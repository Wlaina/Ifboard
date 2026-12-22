import Foundation

/// 剪贴板固定条目的多设备同步：在主同步的存储里放一份加密的 `<根目录>/_pins/pins.dat`，
/// 取回来和本机逐条合并，有不同就写回去。和安卓、Windows 用同一份文件。
/// 目录以下划线开头，各端的词库同步都会跳过它。
final class PinSyncManager {
    static let shared = PinSyncManager()

    private static let dir = "_pins"
    private static let file = "pins.dat"
    private static let pushDelayNs: UInt64 = 1_500_000_000

    private let lock = NSLock()
    private var running = false
    private var again = false
    private var lastMs: Int64 = 0
    private var pushTask: Task<Void, Never>?

    /// 收到别的设备的改动，本机列表变了（主线程）
    var onChanged: (() -> Void)?

    private init() {}

    /// 接好各处的通知；重复调用没关系
    func start() {
        ClipboardStore.shared.onPinsChanged = { [weak self] in self?.schedulePush() }
        ClipSyncManager.shared.onPinsNotice = { [weak self] in self?.sync(minGapMs: 0) }
    }

    /// 本机改了：稍等一下，把连续几次改动并成一次
    private func schedulePush() {
        lock.lock()
        pushTask?.cancel()
        pushTask = Task.detached(priority: .utility) { [weak self] in
            try? await Task.sleep(nanoseconds: Self.pushDelayNs)
            guard !Task.isCancelled else { return }
            await self?.syncNow()
        }
        lock.unlock()
    }

    /// 打开键盘剪贴板、主 App 回到前台时调用；离上次不到 `minGapMs` 就不做
    func sync(minGapMs: Int64) {
        lock.lock()
        let due = ClipboardStore.nowMs() - lastMs >= minGapMs
        lock.unlock()
        guard due else { return }
        Task.detached(priority: .utility) { [weak self] in await self?.syncNow() }
    }

    func syncNow() async {
        guard ClipSyncManager.shared.isEnabled, let keys = ClipSyncManager.shared.currentKeys() else { return }
        lock.lock()
        if running {
            again = true
            lock.unlock()
            return
        }
        running = true
        lastMs = ClipboardStore.nowMs()
        lock.unlock()

        while true {
            do {
                try await pass(keys: keys)
            } catch {
                // 网络不通：本机的改动都记在文档里，下次一起补上
            }
            lock.lock()
            let more = again
            again = false
            if !more { running = false }
            lock.unlock()
            if !more { break }
        }
    }

    private func pass(keys: ClipSyncKeys) async throws {
        guard let place = RimeDictSyncManager.shared.activePrimaryBackupHandle(notice: "pins") else { return }
        let folder = "\(place.baseDir)/\(Self.dir)"
        let path = "\(folder)/\(Self.file)"
        let blob = try await place.store.getWithMeta(path)
        let remote = blob.flatMap { ClipSyncCrypto.open(key: keys.enc, sealed: $0.data) }.flatMap { PinDoc.decode($0) }
        let result = apply(remote ?? PinDoc())
        guard result != remote, !(remote == nil && result.items.isEmpty) else { return }
        let sealed = try ClipSyncCrypto.seal(key: keys.enc, plain: result.encoded())
        if blob == nil { try? await place.store.mkcol(folder) }
        try await place.store.put(path, data: sealed, contentType: "application/octet-stream")
    }

    /// 并进本机（云端和局域网来的都走这里）
    @discardableResult
    func apply(_ remote: PinDoc) -> PinDoc {
        let r = ClipboardStore.shared.mergePins(remote)
        if r.changed {
            DispatchQueue.main.async { [weak self] in self?.onChanged?() }
        }
        return r.doc
    }
}
