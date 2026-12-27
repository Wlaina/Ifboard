import Compression
import CryptoKit
import Foundation

/// 中继文件存储（Cloudflare 或自建服务器）的访问凭证（纯数据，可在 SwiftPM 单测中直接使用）
public struct CloudStoreAccess: Equatable {
    public let baseUrl: String
    public let room: String
    public let store: Data
    public let token: String
    public let dev: String

    public init(baseUrl: String, room: String, store: Data, token: String, dev: String) {
        self.baseUrl = baseUrl
        self.room = room
        self.store = store
        self.token = token
        self.dev = dev
    }

    /// 记「上次同步到哪里」的文件名。换服务器或换配对后必须从头比，否则会把别处删过的当成这里也要删；
    /// 所以自建中继按服务器和房间各存一份，文件名里只有摘要，看不出密钥（对齐安卓 `IfboardSync.relayState`）
    public var settingsStateFileName: String {
        guard SyncInvite.isSelfHosted(baseUrl) else { return "ifboard_settings_sync_cf.json" }
        let id = CloudStore.sha256Hex(Data("\(baseUrl)/v1/\(room)".utf8))
        return "\(BackupPolicy.selfHostedStatePrefix)\(id).json"
    }

    /// 将规范化后的中转 WebSocket 基址（`wss://...` / `ws://...`）转为 HTTPS/HTTP 基址
    public static func httpsBase(fromRelayBase relayBase: String) -> String {
        var s = relayBase.trimmingCharacters(in: .whitespacesAndNewlines)
        while s.hasSuffix("/") { s.removeLast() }
        let lower = s.lowercased()
        if lower.hasPrefix("wss://") {
            return "https://" + s.dropFirst(6)
        }
        if lower.hasPrefix("ws://") {
            return "http://" + s.dropFirst(5)
        }
        return s
    }
}

/// 解密后的文件元信息（`X-Ifb-Meta` JSON）
public struct CloudStoreMeta: Equatable {
    public let path: String
    public let sha256: String
    public let mtime: Int64
    public let device: String
    public let size: Int

    public init(path: String, sha256: String, mtime: Int64, device: String, size: Int) {
        self.path = path
        self.sha256 = sha256
        self.mtime = mtime
        self.device = device
        self.size = size
    }
}

/// 云端文件列表中的单条已验证记录
public struct CloudStoreEntry: Equatable {
    public let id: String
    public let path: String
    public let ver: Int64
    public let ts: Int64
    public let sha256: String
    public let device: String

    public init(id: String, path: String, ver: Int64, ts: Int64, sha256: String, device: String) {
        self.id = id
        self.path = path
        self.ver = ver
        self.ts = ts
        self.sha256 = sha256
        self.device = device
    }
}

public enum CloudStoreError: Error, LocalizedError, Equatable {
    case invalidURL
    case unauthorized
    case quotaOrSizeExceeded
    case rateLimited
    case httpStatus(Int, String)
    case invalidResponse

    public var errorDescription: String? {
        switch self {
        case .invalidURL:
            return "云中转地址无效"
        case .unauthorized:
            return "云中转拒绝访问：这个房间已被别的口令占用（请重新生成配对码）"
        case .quotaOrSizeExceeded:
            return "云端空间已满或文件过大"
        case .rateLimited:
            return "云中转请求过多，请稍后再试"
        case .httpStatus(let code, let action):
            return "\(action)失败（HTTP \(code)）"
        case .invalidResponse:
            return "云中转返回数据格式异常"
        }
    }
}

/// Cloudflare 文件存储（`cloudflare/relay` 的 `/v1/<room>/f` 接口），供词库 / 设置同步使用。
/// 与安卓 `CloudStore.kt`、Windows `CloudStore.cs` 逐字节兼容：
///   id    = hex(HMAC(store, "f:" + 路径)) 前 16 字节（32 位小写十六进制）
///   meta  = base64(seal(store, "IFBM1", JSON{p, s, m, d, z}))
///   内容  = seal(store, "IFBF1", 标志(1) + 数据)，标志 0 = 原样，1 = raw DEFLATE（RFC 1951）
///   seal  = nonce(12) | AES-256-GCM 密文 | tag(16)
///   鉴权  = Authorization: Bearer <token>，附带 X-Ifb-Dev: <设备号>
public final class CloudStore: RemoteSettingsStore {
    public static let rootBaseDir = "Ifboard"
    public static let aadFile = Data("IFBF1".utf8)
    public static let aadMeta = Data("IFBM1".utf8)
    private static let nonceLen = 12
    private static let tagLen = 16

    // MARK: - 格式与加解密（纯函数）

    /// 去掉首尾斜杠
    public static func normPath(_ path: String) -> String {
        path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    }

    /// 文件 id：`hex(HMAC-SHA256(store, "f:" + normPath(path)))` 前 16 字节（32 位小写十六进制）
    public static func fileId(store: Data, path: String) -> String {
        let mac = ClipSyncKeys.hmac(key: store, data: Data("f:\(normPath(path))".utf8))
        return ClipSyncCrypto.hexLower(mac.prefix(16))
    }

    public static func sha256Hex(_ data: Data) -> String {
        let digest = SHA256.hash(data: data)
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    /// `nonce(12) | AES-256-GCM 密文 | tag(16)`
    public static func seal(key: Data, aad: Data, plain: Data) throws -> Data {
        let nonceData = ClipSyncCrypto.randomBytes(nonceLen)
        let nonce = try AES.GCM.Nonce(data: nonceData)
        let box = try AES.GCM.seal(plain, using: SymmetricKey(data: key), nonce: nonce, authenticating: aad)
        if let combined = box.combined {
            return combined
        }
        var out = Data(capacity: nonceLen + box.ciphertext.count + box.tag.count)
        out.append(nonceData)
        out.append(box.ciphertext)
        out.append(box.tag)
        return out
    }

    public static func open(key: Data, aad: Data, sealed: Data) -> Data? {
        guard sealed.count >= nonceLen + tagLen else { return nil }
        do {
            let box = try AES.GCM.SealedBox(combined: sealed)
            return try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: aad)
        } catch {
            return nil
        }
    }

    /// raw DEFLATE 压缩（RFC 1951，不带 zlib/gzip 头）
    private static func deflateRaw(_ plain: Data) -> Data? {
        guard !plain.isEmpty else { return nil }
        let dstBufSize = 64 * 1024
        let dstBuf = UnsafeMutablePointer<UInt8>.allocate(capacity: dstBufSize)
        defer { dstBuf.deallocate() }

        var stream = compression_stream(
            dst_ptr: dstBuf,
            dst_size: 0,
            src_ptr: dstBuf,
            src_size: 0,
            state: nil
        )
        guard compression_stream_init(&stream, COMPRESSION_STREAM_ENCODE, COMPRESSION_ZLIB) != COMPRESSION_STATUS_ERROR else {
            return nil
        }
        defer { compression_stream_destroy(&stream) }

        return plain.withUnsafeBytes { rawBuf -> Data? in
            guard let srcBase = rawBuf.bindMemory(to: UInt8.self).baseAddress else { return nil }
            stream.src_ptr = srcBase
            stream.src_size = plain.count
            var out = Data()
            let flags = Int32(COMPRESSION_STREAM_FINALIZE.rawValue)
            while true {
                stream.dst_ptr = dstBuf
                stream.dst_size = dstBufSize
                let status = compression_stream_process(&stream, flags)
                let produced = dstBufSize - stream.dst_size
                if produced > 0 {
                    out.append(dstBuf, count: produced)
                }
                switch status {
                case COMPRESSION_STATUS_OK:
                    continue
                case COMPRESSION_STATUS_END:
                    return out
                default:
                    return nil
                }
            }
        }
    }

    /// raw DEFLATE 解压（RFC 1951，不带 zlib/gzip 头）
    private static func inflateRaw(_ compressed: Data) -> Data? {
        guard !compressed.isEmpty else { return nil }
        let dstBufSize = 64 * 1024
        let dstBuf = UnsafeMutablePointer<UInt8>.allocate(capacity: dstBufSize)
        defer { dstBuf.deallocate() }

        var stream = compression_stream(
            dst_ptr: dstBuf,
            dst_size: 0,
            src_ptr: dstBuf,
            src_size: 0,
            state: nil
        )
        guard compression_stream_init(&stream, COMPRESSION_STREAM_DECODE, COMPRESSION_ZLIB) != COMPRESSION_STATUS_ERROR else {
            return nil
        }
        defer { compression_stream_destroy(&stream) }

        return compressed.withUnsafeBytes { rawBuf -> Data? in
            guard let srcBase = rawBuf.bindMemory(to: UInt8.self).baseAddress else { return nil }
            stream.src_ptr = srcBase
            stream.src_size = compressed.count
            var out = Data()
            let flags = Int32(COMPRESSION_STREAM_FINALIZE.rawValue)
            while true {
                let prevSrcRemaining = stream.src_size
                stream.dst_ptr = dstBuf
                stream.dst_size = dstBufSize
                let status = compression_stream_process(&stream, flags)
                let produced = dstBufSize - stream.dst_size
                if produced > 0 {
                    out.append(dstBuf, count: produced)
                }
                switch status {
                case COMPRESSION_STATUS_END:
                    return out
                case COMPRESSION_STATUS_OK:
                    if produced == 0 && stream.src_size == prevSrcRemaining {
                        return nil
                    }
                    continue
                default:
                    return nil
                }
            }
        }
    }

    /// 标志(1 字节) + 数据：压缩后严格更小用标志 1（raw DEFLATE），否则用标志 0（原样）
    public static func pack(_ plain: Data) -> Data {
        if !plain.isEmpty, let compressed = deflateRaw(plain), compressed.count < plain.count {
            var out = Data(capacity: 1 + compressed.count)
            out.append(1)
            out.append(compressed)
            return out
        }
        var out = Data(capacity: 1 + plain.count)
        out.append(0)
        out.append(plain)
        return out
    }

    public static func unpack(_ packed: Data) -> Data? {
        guard let flag = packed.first else { return nil }
        let payload = Data(packed.dropFirst())
        switch flag {
        case 0:
            return payload
        case 1:
            return inflateRaw(payload)
        default:
            return nil
        }
    }

    public static func sealContent(store: Data, plain: Data) throws -> Data {
        try seal(key: store, aad: aadFile, plain: pack(plain))
    }

    public static func openContent(store: Data, sealed: Data) -> Data? {
        guard let packed = open(key: store, aad: aadFile, sealed: sealed) else { return nil }
        return unpack(packed)
    }

    public static func sealMeta(
        store: Data,
        path: String,
        sha256: String,
        mtime: Int64,
        device: String,
        size: Int
    ) throws -> String {
        let obj: [String: Any] = [
            "p": normPath(path),
            "s": sha256,
            "m": mtime,
            "d": device,
            "z": size,
        ]
        let jsonData = try JSONSerialization.data(withJSONObject: obj, options: [])
        let sealed = try seal(key: store, aad: aadMeta, plain: jsonData)
        return sealed.base64EncodedString()
    }

    public static func openMeta(store: Data, b64: String) -> CloudStoreMeta? {
        guard let raw = Data(base64Encoded: b64),
              let plain = open(key: store, aad: aadMeta, sealed: raw),
              let obj = try? JSONSerialization.jsonObject(with: plain, options: []) as? [String: Any],
              let path = obj["p"] as? String else {
            return nil
        }
        let sha = (obj["s"] as? String) ?? ""
        let mtime = int64Value(obj["m"]) ?? 0
        let dev = (obj["d"] as? String) ?? ""
        let size = Int(int64Value(obj["z"]) ?? 0)
        return CloudStoreMeta(path: path, sha256: sha, mtime: mtime, device: dev, size: size)
    }

    /// 解析 `GET /v1/<room>/f` 列表 JSON，解开并校验每条 meta；解不开或 `fileId(p) != id` 的忽略
    public static func parseListResponse(
        store: Data,
        data: Data
    ) throws -> (entries: [String: CloudStoreEntry], used: Int64, quota: Int64) {
        guard let root = try JSONSerialization.jsonObject(with: data, options: []) as? [String: Any] else {
            throw CloudStoreError.invalidResponse
        }
        let used = int64Value(root["used"]) ?? 0
        let quota = int64Value(root["quota"]) ?? 0
        var out: [String: CloudStoreEntry] = [:]
        if let files = root["files"] as? [[String: Any]] {
            for item in files {
                guard let id = item["id"] as? String,
                      let metaB64 = item["meta"] as? String,
                      let meta = openMeta(store: store, b64: metaB64) else {
                    continue
                }
                let p = normPath(meta.path)
                guard !p.isEmpty, fileId(store: store, path: p) == id else { continue }
                let ver = int64Value(item["ver"]) ?? 0
                let ts = int64Value(item["ts"]) ?? 0
                out[p] = CloudStoreEntry(
                    id: id,
                    path: p,
                    ver: ver,
                    ts: ts,
                    sha256: meta.sha256,
                    device: meta.device
                )
            }
        }
        return (out, used, quota)
    }

    /// 从全量路径集合提取某目录的直接子项；子文件夹以 `/` 结尾（与 `WebDavClient.list` 一致）
    public static func listDirectChildren<S: Sequence>(paths: S, in dir: String) -> [String] where S.Element == String {
        let cleanDir = normPath(dir)
        let prefix = cleanDir.isEmpty ? "" : "\(cleanDir)/"
        var seen = Set<String>()
        var result: [String] = []
        for rawPath in paths {
            let p = normPath(rawPath)
            guard p.hasPrefix(prefix), p.count > prefix.count else { continue }
            let rest = String(p.dropFirst(prefix.count))
            let child: String
            if let slashIdx = rest.firstIndex(of: "/") {
                child = String(rest[..<slashIdx]) + "/"
            } else {
                child = rest
            }
            if !child.isEmpty, seen.insert(child).inserted {
                result.append(child)
            }
        }
        return result.sorted()
    }

    private static func int64Value(_ raw: Any?) -> Int64? {
        if let v = raw as? Int64 { return v }
        if let v = raw as? Int { return Int64(v) }
        if let v = raw as? NSNumber { return v.int64Value }
        if let s = raw as? String { return Int64(s) }
        return nil
    }

    // MARK: - 网络存储实现（RemoteSettingsStore）

    private let access: CloudStoreAccess
    private let rootURLString: String
    private let session: URLSession
    private let lock = NSLock()
    private var listing: [String: CloudStoreEntry]?

    public private(set) var used: Int64 = 0
    public private(set) var quota: Int64 = 0

    /// 为 true 时写入和删除带 X-Ifb-Quiet: 1，避免通知触发的同步再次广播 "files" 引起多设备互相触发
    private let quiet: Bool
    /// 写入后让中转只通知这一件事（如 `"pins"`），不让别的设备以为词库也变了；旧版中转不认识，照常通知 `"files"`
    private let notice: String?

    public init(access: CloudStoreAccess, timeout: TimeInterval = 30.0, quiet: Bool = false, notice: String? = nil) {
        self.access = access
        self.quiet = quiet
        self.notice = notice
        var base = access.baseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        while base.hasSuffix("/") { base.removeLast() }
        self.rootURLString = "\(base)/v1/\(access.room)/f"

        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = timeout
        cfg.timeoutIntervalForResource = max(timeout * 2.0, timeout + 10.0)
        cfg.waitsForConnectivity = false
        self.session = URLSession(configuration: cfg)
    }

    deinit {
        session.invalidateAndCancel()
    }

    func makeRequest(urlString: String, method: String) throws -> URLRequest {
        guard let url = URL(string: urlString) else { throw CloudStoreError.invalidURL }
        var req = URLRequest(url: url)
        req.httpMethod = method
        req.setValue("Bearer \(access.token)", forHTTPHeaderField: "Authorization")
        req.setValue(access.dev, forHTTPHeaderField: "X-Ifb-Dev")
        if quiet {
            req.setValue("1", forHTTPHeaderField: "X-Ifb-Quiet")
        }
        req.setValue("Ifboard-iOS", forHTTPHeaderField: "User-Agent")
        return req
    }

    private func mapError(code: Int, action: String) -> CloudStoreError {
        switch code {
        case 401: return .unauthorized
        case 413: return .quotaOrSizeExceeded
        case 429: return .rateLimited
        default: return .httpStatus(code, action)
        }
    }

    /// 拉取一次完整文件列表并缓存
    @discardableResult
    public func refresh() async throws -> [String: CloudStoreEntry] {
        let req = try makeRequest(urlString: rootURLString, method: "GET")
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else {
            throw mapError(code: code, action: "读取云端列表")
        }
        let parsed = try Self.parseListResponse(store: access.store, data: data)
        lock.lock()
        listing = parsed.entries
        used = parsed.used
        quota = parsed.quota
        lock.unlock()
        return parsed.entries
    }

    public func entries() async throws -> [String: CloudStoreEntry] {
        lock.lock()
        let cached = listing
        lock.unlock()
        if let cached { return cached }
        return try await refresh()
    }

    public func entry(_ path: String) async throws -> CloudStoreEntry? {
        let map = try await entries()
        return map[Self.normPath(path)]
    }

    public func mkcol(_ path: String) async throws {
        // Cloudflare 文件存储按完整路径哈希扁平存储，无需建目录
    }

    public func list(_ path: String) async throws -> [String] {
        let map = try await entries()
        return Self.listDirectChildren(paths: map.keys, in: path)
    }

    public func getWithMeta(_ path: String) async throws -> RemoteSettingsBlob? {
        guard let e = try await entry(path) else { return nil }
        let req = try makeRequest(urlString: "\(rootURLString)/\(e.id)", method: "GET")
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { return nil }
        if http.statusCode == 404 { return nil }
        guard (200...299).contains(http.statusCode) else {
            throw mapError(code: http.statusCode, action: "下载")
        }
        guard let plain = Self.openContent(store: access.store, sealed: data) else {
            return nil
        }
        let tsHeader = http.value(forHTTPHeaderField: "X-Ifb-Ts").flatMap { Int64($0) }
        return RemoteSettingsBlob(data: plain, lastModifiedMs: tsHeader ?? e.ts)
    }

    public func put(_ path: String, data: Data, contentType: String = "application/octet-stream") async throws {
        let p = Self.normPath(path)
        let id = Self.fileId(store: access.store, path: p)
        let sha = Self.sha256Hex(data)
        let nowMs = Int64((Date().timeIntervalSince1970 * 1000.0).rounded())
        let meta = try Self.sealMeta(
            store: access.store,
            path: p,
            sha256: sha,
            mtime: nowMs,
            device: access.dev,
            size: data.count
        )
        let body = try Self.sealContent(store: access.store, plain: data)

        var req = try makeRequest(urlString: "\(rootURLString)/\(id)", method: "PUT")
        req.setValue(meta, forHTTPHeaderField: "X-Ifb-Meta")
        req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        if let notice { req.setValue(notice, forHTTPHeaderField: "X-Ifb-Notice") }
        req.httpBody = body

        let (respData, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else {
            throw mapError(code: code, action: "上传")
        }

        var ver: Int64 = 0
        var ts: Int64 = nowMs
        if let json = try? JSONSerialization.jsonObject(with: respData, options: []) as? [String: Any] {
            if let v = Self.int64Value(json["ver"]) { ver = v }
            if let t = Self.int64Value(json["ts"]) { ts = t }
        }
        lock.lock()
        if listing != nil {
            listing?[p] = CloudStoreEntry(id: id, path: p, ver: ver, ts: ts, sha256: sha, device: access.dev)
        }
        lock.unlock()
    }

    public func delete(_ path: String) async throws {
        let p = Self.normPath(path)
        let id = Self.fileId(store: access.store, path: p)
        let req = try makeRequest(urlString: "\(rootURLString)/\(id)", method: "DELETE")
        let (_, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code != 404 && !(200...299).contains(code) {
            throw mapError(code: code, action: "删除")
        }
        lock.lock()
        listing?.removeValue(forKey: p)
        lock.unlock()
    }
}
