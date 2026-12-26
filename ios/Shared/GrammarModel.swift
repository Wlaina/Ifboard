import CryptoKit
import Foundation

/// 万象语法模型：长句更准。约 384 MB，不随包带，下载到引擎的用户目录（对齐安卓 `GrammarModel.kt`）。
/// 先从 GitHub 官方发布页下，连不上换作者自己的 CNB 国内镜像，两边都带 SHA-256，下完逐字节核对。
/// 没有这个文件时引擎会跳过打分，照常能打字。
final class GrammarModel: NSObject {
    static let shared = GrammarModel()

    static let fileName = "wanxiang-lts-zh-hans.gram"
    static let approximateSize = "384 MB"
    static let githubAPI = "https://api.github.com/repos/amzxyz/rime-wanxiang-data/releases/tags/LTS"
    static let cnbWeb = "https://cnb.cool"
    static let cnbAPI = cnbWeb + "/amzxyz/rime-wanxiang/-/releases/tags/model"
    private static let magic = Data("Rime::Grammar/".utf8)
    private static let maxAttempts = 6

    struct Remote: Equatable {
        let url: URL
        let size: Int64
        let sha256: String
        let updated: String
    }

    enum State: Equatable {
        case checking
        case downloading(done: Int64, total: Int64)
        case verifying
    }

    enum ModelError: Error, LocalizedError, Equatable {
        case busy, needsWifi, unavailable(String), noSpace(Int64), broken, interrupted(Int64)

        var errorDescription: String? {
            switch self {
            case .busy: return "正在下载"
            case .needsWifi: return "等连上 Wi-Fi 再下载"
            case .unavailable(let why): return "GitHub 和国内镜像都连不上（\(why)）"
            case .noSpace(let mb): return "手机空间不够，还需要约 \(mb) MB"
            case .broken: return "下载的文件不完整，已删除，请再试一次"
            case .interrupted(let done): return "下载中断，已保留 \(GrammarModel.megabytes(done))，再点一次接着下"
            }
        }
    }

    static func megabytes(_ bytes: Int64) -> String { "\(bytes / 1_000_000) MB" }

    // MARK: 磁盘

    static func file(in dir: URL) -> URL { dir.appendingPathComponent(fileName) }
    private static func part(in dir: URL) -> URL { dir.appendingPathComponent(fileName + ".part") }
    private static func info(in dir: URL) -> URL { dir.appendingPathComponent(fileName + ".json") }

    static func size(of url: URL) -> Int64 {
        ((try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? NSNumber)?.int64Value ?? 0
    }

    static func isInstalled(in dir: URL) -> Bool { size(of: file(in: dir)) > 0 }

    /// 装了哪一份；没装是空的。变了就要重启引擎才会用上
    static func stamp(in dir: URL) -> String {
        guard let a = try? FileManager.default.attributesOfItem(atPath: file(in: dir).path),
              let size = (a[.size] as? NSNumber)?.int64Value, size > 0 else { return "" }
        return "\(size)-\(Int((a[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0))"
    }

    /// 正在用的引擎还映射着旧文件，删掉不影响它；下次启动引擎就没有了
    static func delete(in dir: URL) {
        for url in [file(in: dir), part(in: dir), part(in: dir).appendingPathExtension("sha"), info(in: dir)] {
            try? FileManager.default.removeItem(at: url)
        }
    }

    private struct Info: Codable {
        var sha256: String
        var updated: String
        var installed: Bool
    }

    private static func readInfo(in dir: URL) -> Info? {
        (try? Data(contentsOf: info(in: dir))).flatMap { try? JSONDecoder().decode(Info.self, from: $0) }
    }

    private static func writeInfo(_ value: Info, in dir: URL) {
        try? JSONEncoder().encode(value).write(to: info(in: dir), options: .atomic)
    }

    /// 已装的就是这一份（官方会更新这个文件）
    static func isCurrent(_ remote: Remote, in dir: URL) -> Bool {
        guard size(of: file(in: dir)) == remote.size, let info = readInfo(in: dir) else { return false }
        return info.installed && info.sha256 == remote.sha256
    }

    // MARK: 官方发布页

    static func parseGitHub(_ data: Data) -> Remote? {
        guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let assets = root["assets"] as? [[String: Any]],
              let a = assets.first(where: { $0["name"] as? String == fileName }),
              let url = (a["browser_download_url"] as? String).flatMap(URL.init(string:)),
              let size = (a["size"] as? NSNumber)?.int64Value,
              let digest = a["digest"] as? String, digest.hasPrefix("sha256:") else { return nil }
        return Remote(url: url, size: size, sha256: String(digest.dropFirst(7)), updated: a["updated_at"] as? String ?? "")
    }

    static func parseCNB(_ data: Data) -> Remote? {
        guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let assets = (root["release"] as? [String: Any])?["assets"] as? [[String: Any]],
              let a = assets.first(where: { $0["name"] as? String == fileName }),
              let url = (a["path"] as? String).flatMap({ URL(string: cnbWeb + $0) }),
              let size = (a["size_in_byte"] as? NSNumber)?.int64Value,
              a["hash_algo"] as? String == "sha256",
              let sha = a["hash_value"] as? String, sha.count == 64 else { return nil }
        return Remote(url: url, size: size, sha256: sha, updated: a["updated_at"] as? String ?? "")
    }

    private static func fetch(_ api: String, accept: String, session: URLSession, parse: (Data) -> Remote?) async throws -> Remote {
        var req = URLRequest(url: URL(string: api)!)
        req.setValue(accept, forHTTPHeaderField: "Accept")
        req.setValue("Ifboard-iOS", forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard code == 200, let remote = parse(data) else { throw ModelError.unavailable("\(code)") }
        return remote
    }

    // MARK: 下载

    private let lock = NSLock()
    private var running = false

    private func claim() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        if running { return false }
        running = true
        return true
    }

    private func release() {
        lock.lock()
        running = false
        lock.unlock()
    }

    /// 下载或更新到 `dir`，断了接着下。已经是最新的就直接返回 false。取消时抛 `CancellationError`，下到一半的留着
    @discardableResult
    func download(into dir: URL, wifiOnly: Bool, onState: @escaping (State) -> Void) async throws -> Bool {
        guard claim() else { throw ModelError.busy }
        defer { release() }
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 30
        cfg.timeoutIntervalForResource = 6 * 3600
        cfg.urlCache = nil
        cfg.allowsExpensiveNetworkAccess = !wifiOnly
        cfg.allowsConstrainedNetworkAccess = !wifiOnly
        let session = URLSession(configuration: cfg)
        defer { session.invalidateAndCancel() }

        let sources: [() async throws -> Remote] = [
            { try await Self.fetch(Self.githubAPI, accept: "application/vnd.github+json", session: session, parse: Self.parseGitHub) },
            { try await Self.fetch(Self.cnbAPI, accept: "application/vnd.cnb.web+json", session: session, parse: Self.parseCNB) },
        ]
        var last: Error = ModelError.broken
        for source in sources {
            do {
                onState(.checking)
                let remote = try await source()
                if Self.isCurrent(remote, in: dir) { return false }
                try await transfer(remote, into: dir, configuration: cfg, onState: onState)
                return true
            } catch {
                try Task.checkCancellation()
                if case ModelError.noSpace = error { throw error }
                if let e = error as? URLError, wifiOnly, e.networkUnavailableReason != nil { throw ModelError.needsWifi }
                last = error
            }
        }
        if last is ModelError { throw last }
        throw ModelError.unavailable(last.localizedDescription)
    }

    private func transfer(_ remote: Remote, into dir: URL, configuration: URLSessionConfiguration,
                          onState: @escaping (State) -> Void) async throws {
        let fm = FileManager.default
        try fm.createDirectory(at: dir, withIntermediateDirectories: true)
        let part = Self.part(in: dir)
        // 半截文件得是同一份才能接着下
        let partInfo = Self.part(in: dir).appendingPathExtension("sha")
        if (try? String(contentsOf: partInfo, encoding: .utf8)) != remote.sha256 || Self.size(of: part) > remote.size {
            try? fm.removeItem(at: part)
        }
        try Data(remote.sha256.utf8).write(to: partInfo, options: .atomic)

        let need = remote.size - Self.size(of: part) + 32_000_000
        if let free = (try? fm.attributesOfFileSystem(forPath: dir.path))?[.systemFreeSize] as? NSNumber, free.int64Value < need {
            throw ModelError.noSpace((need - free.int64Value) / 1_000_000 + 1)
        }

        var attempt = 0
        var failure: Error?
        while Self.size(of: part) < remote.size, attempt < Self.maxAttempts {
            try Task.checkCancellation()
            attempt += 1
            do {
                try await PartDownload(remote: remote, part: part, onState: onState).run(configuration)
            } catch {
                try Task.checkCancellation()
                if let e = error as? URLError, e.networkUnavailableReason != nil { throw error }
                failure = error
                try await Task.sleep(nanoseconds: UInt64(attempt) * 1_500_000_000)
            }
        }
        guard Self.size(of: part) == remote.size else {
            if let failure, !(failure is URLError) { throw failure }
            throw ModelError.interrupted(Self.size(of: part))
        }

        onState(.verifying)
        guard try Self.verify(part, sha256: remote.sha256) else {
            try? fm.removeItem(at: part)
            throw ModelError.broken
        }
        var target = Self.file(in: dir)
        // 引擎可能正映射着旧文件：先删后移，旧的那份等它关掉才真正消失
        try? fm.removeItem(at: target)
        try fm.moveItem(at: part, to: target)
        try? fm.removeItem(at: partInfo)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? target.setResourceValues(values)
        Self.writeInfo(Info(sha256: remote.sha256, updated: remote.updated, installed: true), in: dir)
    }

    static func verify(_ url: URL, sha256: String) throws -> Bool {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        guard try handle.read(upToCount: magic.count) == magic else { return false }
        try handle.seek(toOffset: 0)
        var hash = SHA256()
        // 一兆一兆地读，读完就放：键盘能用的内存很少
        while try autoreleasepool(invoking: { () throws -> Bool in
            guard let chunk = try handle.read(upToCount: 1 << 20), !chunk.isEmpty else { return false }
            hash.update(data: chunk)
            return true
        }) {}
        return hash.finalize().map { String(format: "%02x", $0) }.joined() == sha256
    }
}

/// 收到一块写一块，不在内存里攒着
private final class PartDownload: NSObject, URLSessionDataDelegate {
    private let remote: GrammarModel.Remote
    private let part: URL
    private let onState: (GrammarModel.State) -> Void
    private var handle: FileHandle?
    private var done: Int64 = 0
    private var reported: Int64 = 0
    private var failure: Error?
    private var continuation: CheckedContinuation<Void, Error>?

    init(remote: GrammarModel.Remote, part: URL, onState: @escaping (GrammarModel.State) -> Void) {
        self.remote = remote
        self.part = part
        self.onState = onState
    }

    func run(_ configuration: URLSessionConfiguration) async throws {
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 1
        let session = URLSession(configuration: configuration, delegate: self, delegateQueue: queue)
        defer { session.finishTasksAndInvalidate() }
        done = GrammarModel.size(of: part)
        onState(.downloading(done: done, total: remote.size))
        var req = URLRequest(url: remote.url)
        if done > 0 { req.setValue("bytes=\(done)-", forHTTPHeaderField: "Range") }
        let task = session.dataTask(with: req)
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
                queue.addOperation {
                    self.continuation = c
                    task.resume()
                }
            }
        } onCancel: {
            task.cancel()
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        var next = request
        if done > 0 { next.setValue("bytes=\(done)-", forHTTPHeaderField: "Range") }
        completionHandler(next)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        do {
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            guard code == 200 || code == 206 else { throw GrammarModel.ModelError.unavailable("\(code)") }
            if !FileManager.default.fileExists(atPath: part.path) {
                FileManager.default.createFile(atPath: part.path, contents: nil)
            }
            let h = try FileHandle(forWritingTo: part)
            handle = h
            if code == 206 {
                try h.seek(toOffset: UInt64(done))
            } else {
                // 服务器不认断点，从头来
                try h.truncate(atOffset: 0)
                done = 0
            }
            reported = done
            completionHandler(.allow)
        } catch {
            failure = error
            completionHandler(.cancel)
        }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard failure == nil else { return }
        do {
            guard done + Int64(data.count) <= remote.size else { throw GrammarModel.ModelError.broken }
            try handle?.write(contentsOf: data)
            done += Int64(data.count)
            if done - reported >= 2_000_000 {
                reported = done
                onState(.downloading(done: done, total: remote.size))
            }
        } catch {
            failure = error
            dataTask.cancel()
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        try? handle?.close()
        handle = nil
        let c = continuation
        continuation = nil
        if let e = failure ?? error { c?.resume(throwing: e) } else { c?.resume() }
    }
}
