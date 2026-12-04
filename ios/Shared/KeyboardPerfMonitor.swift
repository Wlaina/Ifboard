import Foundation
import os

/// 键盘流畅度埋点与可选性能日志：
/// - 始终向 Instruments 输出极轻量的 `OSSignposter` 区间埋点（无监听时近零开销）；
/// - 当用户打开「性能日志」开关时，在后台串行队列异步批量落盘每次按键、首帧与 Rime 初始化耗时；
/// - 优先写入 App Group 共享日志，App Group 不可用时退回键盘/主 App 各自 `Caches/ifboard_perf.log`。
final class KeyboardPerfMonitor {
    static let shared = KeyboardPerfMonitor()

    private static let logFileName = "ifboard_perf.log"
    private static let maxFileBytes = 180 * 1024

    private let signposter = OSSignposter(subsystem: "io.github.wlaina.ifboard", category: "KeyboardPerf")
    private let ioQueue = DispatchQueue(label: "io.github.wlaina.ifboard.perflog", qos: .utility)

    private var pendingLines: [String] = []
    private var flushScheduled = false

    private let dateFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "HH:mm:ss.SSS"
        return f
    }()

    private init() {}

    // MARK: os_signpost 埋点

    func beginInterval(_ name: StaticString) -> OSSignpostIntervalState {
        let id = signposter.makeSignpostID()
        return signposter.beginInterval(name, id: id)
    }

    func endInterval(_ name: StaticString, _ state: OSSignpostIntervalState) {
        signposter.endInterval(name, state)
    }

    // MARK: 可选落盘性能日志（关闭时完全零 I/O）

    func record(event: String, durationMs: Double, detail: String = "", enabled: Bool) {
        guard enabled else { return }
        let stamp = dateFormatter.string(from: Date())
        let msStr = String(format: "%.2f", durationMs)
        let line = detail.isEmpty
            ? "[\(stamp)] \(event) \(msStr)ms\n"
            : "[\(stamp)] \(event) \(msStr)ms (\(detail))\n"

        ioQueue.async { [weak self] in
            guard let self else { return }
            self.pendingLines.append(line)
            if self.pendingLines.count >= 12 {
                self.flushLocked()
            } else if !self.flushScheduled {
                self.flushScheduled = true
                self.ioQueue.asyncAfter(deadline: .now() + 0.8) { [weak self] in
                    self?.flushLocked()
                }
            }
        }
    }

    func flushNow() {
        ioQueue.async { [weak self] in
            self?.flushLocked()
        }
    }

    func logFileURL(sharedContainerURL: URL? = nil) -> URL {
        let fm = FileManager.default
        if let shared = sharedContainerURL {
            let dir = shared.appendingPathComponent("Logs", isDirectory: true)
            try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
            return dir.appendingPathComponent(Self.logFileName)
        }
        if let caches = fm.urls(for: .cachesDirectory, in: .userDomainMask).first {
            try? fm.createDirectory(at: caches, withIntermediateDirectories: true)
            return caches.appendingPathComponent(Self.logFileName)
        }
        return URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent(Self.logFileName)
    }

    func readLogText(sharedContainerURL: URL? = nil) -> String {
        var result = ""
        ioQueue.sync {
            flushLocked(sharedContainerURL: sharedContainerURL)
            let url = logFileURL(sharedContainerURL: sharedContainerURL)
            if let data = try? Data(contentsOf: url), let s = String(data: data, encoding: .utf8) {
                result = s
            }
        }
        return result
    }

    func clearLog(sharedContainerURL: URL? = nil) {
        ioQueue.async { [weak self] in
            guard let self else { return }
            self.pendingLines.removeAll(keepingCapacity: false)
            self.flushScheduled = false
            let url = self.logFileURL(sharedContainerURL: sharedContainerURL)
            try? FileManager.default.removeItem(at: url)
        }
    }

    private func flushLocked(sharedContainerURL: URL? = nil) {
        flushScheduled = false
        guard !pendingLines.isEmpty else { return }
        let chunk = pendingLines.joined()
        pendingLines.removeAll(keepingCapacity: true)
        guard let data = chunk.data(using: .utf8) else { return }

        let container = sharedContainerURL ?? Self.resolveSharedContainerIfAvailable()
        let url = logFileURL(sharedContainerURL: container)
        let fm = FileManager.default

        if fm.fileExists(atPath: url.path) {
            if let attrs = try? fm.attributesOfItem(atPath: url.path),
               let size = attrs[.size] as? Int,
               size + data.count > Self.maxFileBytes,
               let existing = try? Data(contentsOf: url) {
                let keep = min(existing.count, Self.maxFileBytes / 2)
                var trimmed = existing.suffix(keep)
                if let nl = trimmed.firstIndex(of: UInt8(ascii: "\n")) {
                    trimmed = trimmed[trimmed.index(after: nl)...]
                }
                var merged = Data(trimmed)
                merged.append(data)
                try? merged.write(to: url, options: .atomic)
                return
            }
            if let fh = try? FileHandle(forWritingTo: url) {
                defer { try? fh.close() }
                _ = try? fh.seekToEnd()
                try? fh.write(contentsOf: data)
                return
            }
        }
        try? data.write(to: url, options: .atomic)
    }

    private static func resolveSharedContainerIfAvailable() -> URL? {
        #if canImport(UIKit)
        return SharedSettings.shared.verifiedAppGroupContainerURL
        #else
        return nil
        #endif
    }
}
