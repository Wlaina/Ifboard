import CryptoKit
import Foundation

/// Cloudflare 中转跨网络传文件（`cloudflare/relay` 的 `/v1/<room>/x` 接口）。
/// 必须与安卓 `CloudXfer.kt`、Windows `CloudXfer.cs` 逐字节兼容：
///
/// - `xid` = 16 字节随机数的 32 位小写十六进制
/// - 第 `n` 块 = `seal(store, "IFBX1:" + xid + ":" + n, 明文第 n 个 4 MiB)`（`n` 从 0 起；空文件也有 1 块空明文）
/// - 清单 = `seal(store, "IFBX0", JSON{v:1, xid, name, size, sha, mime, chunks, from, fromName, to:[设备号], ts})`
/// - `seal` = `nonce(12) | AES-256-GCM 密文 | tag(16)`（与 `CloudStore` 相同）
/// - 鉴权 = `Authorization: Bearer <token>`；每个请求都带 `X-Ifb-Dev: <本机设备号>`
///
/// 发送：PUT 各块（5xx / 429 / 网络错误重试 3 次）→ POST 清单（`X-Ifb-To`、`X-Ifb-Chunks`）；失败则 DELETE 撤回。
/// 接收：GET `/x` 列出待收 → GET `/x/<xid>` 清单 → 逐块 GET、解密、写盘、核对大小与 SHA-256 → DELETE `/x/<xid>` 确认。
public final class CloudXfer {
    public static let chunkSize: Int = 4 * 1024 * 1024
    public static let maxChunks: Int = 25
    /// 单个文件上限（100 MiB，与中转一致）；更大的走 OneDrive / WebDAV
    public static let maxFileBytes: Int64 = Int64(chunkSize) * Int64(maxChunks)
    public static let aadManifest = Data("IFBX0".utf8)

    public struct Manifest: Equatable {
        public let xid: String
        public let name: String
        public let size: Int64
        public let sha: String
        public let mime: String
        public let chunks: Int
        public let from: String
        public let fromName: String
        public let to: [String]
        public let ts: Int64

        public init(
            xid: String,
            name: String,
            size: Int64,
            sha: String,
            mime: String,
            chunks: Int,
            from: String,
            fromName: String,
            to: [String],
            ts: Int64
        ) {
            self.xid = xid
            self.name = name
            self.size = size
            self.sha = sha
            self.mime = mime
            self.chunks = chunks
            self.from = from
            self.fromName = fromName
            self.to = to
            self.ts = ts
        }
    }

    public struct Pending: Equatable {
        public let xid: String
        public let ts: Int64
        public let chunks: Int
        public let size: Int64

        public init(xid: String, ts: Int64, chunks: Int, size: Int64) {
            self.xid = xid
            self.ts = ts
            self.chunks = chunks
            self.size = size
        }
    }

    public enum CloudXferError: Error, LocalizedError, Equatable {
        /// 中转拒绝（413 空间满或单文件超过上限）：调用方应回落到 OneDrive / WebDAV
        case rejected(String)
        /// 不必重试的错误（鉴权失败、4xx 请求被拒、地址无效等）
        case noRetry(String)
        /// 用户主动取消
        case cancelled
        /// 网络抖动耗尽重试、解密失败、校验失败或本地 IO 异常
        case io(String)

        public var errorDescription: String? {
            switch self {
            case .rejected(let msg): return msg
            case .noRetry(let msg): return msg
            case .cancelled: return "已取消"
            case .io(let msg): return msg
            }
        }
    }

    // MARK: - 纯协议函数（单测直接调用）

    public static func chunkAad(xid: String, index: Int) -> Data {
        Data("IFBX1:\(xid):\(index)".utf8)
    }

    public static func chunkCount(size: Int64) -> Int {
        if size <= 0 { return 1 }
        return Int((size + Int64(chunkSize) - 1) / Int64(chunkSize))
    }

    public static func newXid() -> String {
        ClipSyncCrypto.hexLower(ClipSyncCrypto.randomBytes(16))
    }

    public static func sealManifest(store: Data, manifest: Manifest) throws -> Data {
        let obj: [String: Any] = [
            "v": 1,
            "xid": manifest.xid,
            "name": manifest.name,
            "size": manifest.size,
            "sha": manifest.sha,
            "mime": manifest.mime,
            "chunks": manifest.chunks,
            "from": manifest.from,
            "fromName": manifest.fromName,
            "to": manifest.to,
            "ts": manifest.ts,
        ]
        let jsonData = try JSONSerialization.data(withJSONObject: obj, options: [])
        return try CloudStore.seal(key: store, aad: aadManifest, plain: jsonData)
    }

    public static func openManifest(store: Data, sealed: Data) -> Manifest? {
        guard let plain = CloudStore.open(key: store, aad: aadManifest, sealed: sealed),
              let obj = try? JSONSerialization.jsonObject(with: plain, options: []) as? [String: Any],
              let xid = obj["xid"] as? String,
              let size = int64Value(obj["size"]),
              let rawSha = obj["sha"] as? String,
              let chunksInt64 = int64Value(obj["chunks"]) else {
            return nil
        }
        let name = (obj["name"] as? String) ?? "file"
        let mime = (obj["mime"] as? String) ?? "application/octet-stream"
        let from = (obj["from"] as? String) ?? ""
        let fromName = (obj["fromName"] as? String) ?? "设备"
        let to = (obj["to"] as? [Any])?.compactMap { $0 as? String } ?? []
        let ts = int64Value(obj["ts"]) ?? 0
        return Manifest(
            xid: xid,
            name: name,
            size: size,
            sha: rawSha.lowercased(),
            mime: mime,
            chunks: Int(chunksInt64),
            from: from,
            fromName: fromName,
            to: to,
            ts: ts
        )
    }

    public static func parsePendingResponse(data: Data) throws -> (xfers: [Pending], used: Int64, quota: Int64) {
        guard let root = try JSONSerialization.jsonObject(with: data, options: []) as? [String: Any] else {
            throw CloudXferError.io("读取待收列表失败：返回数据格式异常")
        }
        let used = int64Value(root["used"]) ?? 0
        let quota = int64Value(root["quota"]) ?? 0
        var list: [Pending] = []
        if let arr = root["xfers"] as? [[String: Any]] {
            for item in arr {
                guard let xid = item["xid"] as? String else { continue }
                let ts = int64Value(item["ts"]) ?? 0
                let chunks = Int(int64Value(item["chunks"]) ?? 0)
                let size = int64Value(item["size"]) ?? 0
                list.append(Pending(xid: xid, ts: ts, chunks: chunks, size: size))
            }
        }
        return (list, used, quota)
    }

    private static func int64Value(_ raw: Any?) -> Int64? {
        if let v = raw as? Int64 { return v }
        if let v = raw as? Int { return Int64(v) }
        if let n = raw as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() { return nil }
            return n.int64Value
        }
        if let s = raw as? String { return Int64(s) }
        return nil
    }

    // MARK: - HTTP 客户端

    private let access: CloudStoreAccess
    private let rootURLString: String
    private let session: URLSession

    public init(access: CloudStoreAccess, requestTimeout: TimeInterval = 120.0) {
        self.access = access
        var base = access.baseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        while base.hasSuffix("/") { base.removeLast() }
        self.rootURLString = "\(base)/v1/\(access.room)/x"

        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = requestTimeout
        cfg.timeoutIntervalForResource = max(requestTimeout * 2.0, 240.0)
        cfg.waitsForConnectivity = false
        self.session = URLSession(configuration: cfg)
    }

    deinit {
        session.invalidateAndCancel()
    }

    private func makeRequest(urlString: String, method: String) throws -> URLRequest {
        guard let url = URL(string: urlString) else {
            throw CloudXferError.noRetry("云中转地址无效")
        }
        var req = URLRequest(url: url)
        req.httpMethod = method
        req.setValue("Bearer \(access.token)", forHTTPHeaderField: "Authorization")
        req.setValue(access.dev, forHTTPHeaderField: "X-Ifb-Dev")
        req.setValue("Ifboard-iOS", forHTTPHeaderField: "User-Agent")
        return req
    }

    private func failStatus(_ code: Int, what: String) -> CloudXferError {
        switch code {
        case 413:
            return .rejected("云中转空间已满或文件过大")
        case 401:
            return .noRetry("云中转拒绝访问（配对码不一致？）")
        default:
            return .noRetry("\(what)（\(code)）")
        }
    }

    private func retry<T>(
        times: Int = 3,
        isCancelled: (() -> Bool)? = nil,
        block: () async throws -> T
    ) async throws -> T {
        var lastError: Error?
        for attempt in 0..<times {
            if isCancelled?() == true || Task.isCancelled {
                throw CloudXferError.cancelled
            }
            do {
                return try await block()
            } catch let err as CloudXferError {
                switch err {
                case .rejected, .noRetry, .cancelled:
                    throw err
                case .io:
                    lastError = err
                }
            } catch is CancellationError {
                throw CloudXferError.cancelled
            } catch {
                lastError = error
            }
            if attempt + 1 < times {
                let waitNs = UInt64(800 * (attempt + 1)) * 1_000_000
                try? await Task.sleep(nanoseconds: waitNs)
            }
        }
        if let err = lastError {
            throw err
        }
        throw CloudXferError.io("未知网络错误")
    }

    private static func readChunk(_ handle: FileHandle, maxBytes: Int) throws -> Data {
        var buf = Data()
        buf.reserveCapacity(min(maxBytes, 256 * 1024))
        while buf.count < maxBytes {
            let part = try handle.read(upToCount: maxBytes - buf.count) ?? Data()
            if part.isEmpty { break }
            buf.append(part)
        }
        return buf
    }

    /// 扫描本地文件，计算大小与 SHA-256；超过单文件上限直接抛出 `.rejected`
    private static func measureFile(url: URL, isCancelled: (() -> Bool)?) throws -> (size: Int64, sha: String) {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }

        var hasher = SHA256()
        var size: Int64 = 0
        while true {
            if isCancelled?() == true || Task.isCancelled {
                throw CloudXferError.cancelled
            }
            let part = try handle.read(upToCount: 1024 * 1024) ?? Data()
            if part.isEmpty { break }
            hasher.update(data: part)
            size += Int64(part.count)
            if size > maxFileBytes {
                throw CloudXferError.rejected("文件超过 \(maxFileBytes / 1024 / 1024) MB，云中转放不下")
            }
        }
        let digest = hasher.finalize()
        let sha = digest.map { String(format: "%02x", $0) }.joined()
        return (size, sha)
    }

    /// 发送一个文件：分块加密 PUT，全部成功后 POST 加密清单；失败（含取消）自动 DELETE 撤回。
    /// - Returns: 本次传输的 `xid`
    @discardableResult
    public func send(
        fileURL: URL,
        name: String,
        mime: String,
        to: [String],
        fromName: String,
        onProgress: ((Int64, Int64) -> Void)? = nil,
        isCancelled: (() -> Bool)? = nil
    ) async throws -> String {
        let (size, sha) = try await Task.detached(priority: .userInitiated) {
            try Self.measureFile(url: fileURL, isCancelled: isCancelled)
        }.value

        let chunks = Self.chunkCount(size: size)
        let xid = Self.newXid()
        onProgress?(0, size)

        do {
            var sent: Int64 = 0
            let readHandle = try FileHandle(forReadingFrom: fileURL)
            defer { try? readHandle.close() }

            for i in 0..<chunks {
                if isCancelled?() == true || Task.isCancelled {
                    throw CloudXferError.cancelled
                }
                let plain = try Self.readChunk(readHandle, maxBytes: Self.chunkSize)
                let sealed = try CloudStore.seal(
                    key: access.store,
                    aad: Self.chunkAad(xid: xid, index: i),
                    plain: plain
                )

                try await retry(isCancelled: isCancelled) {
                    var req = try self.makeRequest(urlString: "\(self.rootURLString)/\(xid)/\(i)", method: "PUT")
                    req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
                    let (_, resp) = try await self.session.upload(for: req, from: sealed)
                    let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                    if (200...299).contains(code) {
                        return
                    }
                    if code >= 500 || code == 429 {
                        throw CloudXferError.io("HTTP \(code)")
                    }
                    throw self.failStatus(code, what: "上传失败")
                }

                sent += Int64(plain.count)
                onProgress?(sent, size)
            }

            let nowMs = Int64((Date().timeIntervalSince1970 * 1000.0).rounded())
            let manifestData = try Self.sealManifest(
                store: access.store,
                manifest: Manifest(
                    xid: xid,
                    name: name,
                    size: size,
                    sha: sha,
                    mime: mime,
                    chunks: chunks,
                    from: access.dev,
                    fromName: fromName,
                    to: to,
                    ts: nowMs
                )
            )

            try await retry(isCancelled: isCancelled) {
                var req = try self.makeRequest(urlString: "\(self.rootURLString)/\(xid)", method: "POST")
                req.setValue(to.joined(separator: ","), forHTTPHeaderField: "X-Ifb-To")
                req.setValue("\(chunks)", forHTTPHeaderField: "X-Ifb-Chunks")
                req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
                let (_, resp) = try await self.session.upload(for: req, from: manifestData)
                let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                if (200...299).contains(code) {
                    return
                }
                if code >= 500 || code == 429 {
                    throw CloudXferError.io("HTTP \(code)")
                }
                throw self.failStatus(code, what: "提交失败")
            }

            return xid
        } catch {
            // 没发完：撤回已上传的部分，免得占着房间空间
            await ack(xid: xid)
            throw error
        }
    }

    /// 列出待本机接收的云中转传输
    public func pending() async throws -> [Pending] {
        try await retry {
            let req = try self.makeRequest(urlString: self.rootURLString, method: "GET")
            let (data, resp) = try await self.session.data(for: req)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            if !(200...299).contains(code) {
                if code >= 500 || code == 429 {
                    throw CloudXferError.io("HTTP \(code)")
                }
                throw self.failStatus(code, what: "读取待收列表失败")
            }
            return try Self.parsePendingResponse(data: data).xfers
        }
    }

    private func getBytes(urlString: String, what: String, isCancelled: (() -> Bool)? = nil) async throws -> Data {
        try await retry(isCancelled: isCancelled) {
            let req = try self.makeRequest(urlString: urlString, method: "GET")
            let (data, resp) = try await self.session.data(for: req)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            if !(200...299).contains(code) {
                if code >= 500 || code == 429 {
                    throw CloudXferError.io("HTTP \(code)")
                }
                throw self.failStatus(code, what: what)
            }
            return data
        }
    }

    /// 取清单；解不开（别的钥匙）或与 `xid` 对不上时返回 `nil`
    public func manifest(xid: String) async throws -> Manifest? {
        let data = try await getBytes(urlString: "\(rootURLString)/\(xid)", what: "读取清单失败")
        guard let m = Self.openManifest(store: access.store, sealed: data), m.xid == xid else {
            return nil
        }
        return m
    }

    /// 逐块下载、解密到 `outputURL`，核对总大小与 SHA-256。
    /// 校验失败或中途异常时抛出错误（`outputURL` 里的半成品由调用方删除）。
    public func download(
        manifest: Manifest,
        to outputURL: URL,
        onProgress: ((Int64, Int64) -> Void)? = nil,
        isCancelled: (() -> Bool)? = nil
    ) async throws {
        guard (1...Self.maxChunks).contains(manifest.chunks), manifest.size >= 0 else {
            throw CloudXferError.io("清单格式错误")
        }

        let fm = FileManager.default
        if fm.fileExists(atPath: outputURL.path) {
            try fm.removeItem(at: outputURL)
        }
        guard fm.createFile(atPath: outputURL.path, contents: nil) else {
            throw CloudXferError.io("无法创建临时文件")
        }
        let outHandle = try FileHandle(forWritingTo: outputURL)
        var handleClosed = false
        defer {
            if !handleClosed { try? outHandle.close() }
        }

        var hasher = SHA256()
        var got: Int64 = 0
        for i in 0..<manifest.chunks {
            if isCancelled?() == true || Task.isCancelled {
                throw CloudXferError.cancelled
            }
            let sealed = try await getBytes(
                urlString: "\(rootURLString)/\(manifest.xid)/\(i)",
                what: "下载失败",
                isCancelled: isCancelled
            )
            guard let plain = CloudStore.open(
                key: access.store,
                aad: Self.chunkAad(xid: manifest.xid, index: i),
                sealed: sealed
            ) else {
                throw CloudXferError.io("解密失败（钥匙不同？）")
            }
            hasher.update(data: plain)
            if !plain.isEmpty {
                try outHandle.write(contentsOf: plain)
            }
            got += Int64(plain.count)
            onProgress?(got, manifest.size)
        }
        try outHandle.close()
        handleClosed = true

        guard got == manifest.size else {
            throw CloudXferError.io("大小不符")
        }
        let actualSha = hasher.finalize().map { String(format: "%02x", $0) }.joined()
        guard actualSha == manifest.sha.lowercased() else {
            throw CloudXferError.io("校验不通过")
        }
    }

    /// 收完确认（所有目标都确认后中转删除）；发送方调用则为撤回
    public func ack(xid: String) async {
        guard let req = try? makeRequest(urlString: "\(rootURLString)/\(xid)", method: "DELETE") else {
            return
        }
        _ = try? await session.data(for: req)
    }
}
