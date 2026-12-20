import Foundation

/// OneDrive（Microsoft Graph）跨网络通道（严格对齐安卓 `CloudDrive.kt` 与 Windows `OneDriveService.cs`）：
/// - 只使用「应用/Ifboard」文件夹（`Files.ReadWrite.AppFolder`），不访问用户其他文件；
/// - 设备代码登录（Device Code Flow），与安卓/Windows 共用同一 Azure 公共客户端 ID；
/// - 刷新令牌保存在 iOS Keychain 中，云端仅存端到端加密后的 `.ifb` 事件密文。
final class OneDriveClient {
    static let shared = OneDriveClient()

    /// Ifboard 在 Azure 注册的公共客户端 ID（与安卓、Windows 端相同；不是密码）
    static let defaultClientId = "824c62da-264e-4801-a499-44c524e5b8eb"

    private static let authority = "https://login.microsoftonline.com/consumers/oauth2/v2.0"
    private static let scopes = "Files.ReadWrite.AppFolder offline_access openid profile"
    private static let graph = "https://graph.microsoft.com/v1.0/me/drive"
    private static let appRoot = "\(graph)/special/approot"

    struct DeviceCode {
        let userCode: String
        let deviceCode: String
        let verificationURI: String
        let interval: Int
        let expiresAt: Date
    }

    struct DriveItem {
        let id: String
        let name: String
        let size: Int64
    }

    enum OneDriveError: Error, LocalizedError {
        case notLoggedIn
        case loginExpired
        case loginDeclined
        case authInvalidated
        case cancelled
        case server(String)

        var errorDescription: String? {
            switch self {
            case .notLoggedIn: return "未登录 OneDrive"
            case .loginExpired: return "验证码已过期，请重新登录"
            case .loginDeclined: return "登录被取消"
            case .authInvalidated: return "OneDrive 登录已失效，请重新登录"
            case .cancelled: return "已取消"
            case .server(let msg): return msg
            }
        }
    }

    private let tokenLock = NSLock()
    private var cachedAccessToken: String?
    private var cachedAccessExpiry: Date = .distantPast

    private init() {}

    var clientId: String {
        let custom = SharedSettings.shared.oneDriveClientId.trimmingCharacters(in: .whitespacesAndNewlines)
        return custom.isEmpty ? Self.defaultClientId : custom
    }

    var isLoggedIn: Bool {
        guard let refresh = PairingKeychain.shared.loadString(for: .oneDriveRefreshToken) else { return false }
        return !refresh.isEmpty
    }

    var account: String? {
        SharedSettings.shared.oneDriveAccount
    }

    func logout() {
        PairingKeychain.shared.deleteString(for: .oneDriveRefreshToken)
        SharedSettings.shared.oneDriveAccount = nil
        SharedSettings.shared.oneDriveClientIdUsed = nil
        tokenLock.lock()
        cachedAccessToken = nil
        cachedAccessExpiry = .distantPast
        tokenLock.unlock()
    }

    // MARK: Device Code 登录（主 App 调用）

    func beginLogin() async throws -> DeviceCode {
        let cid = clientId
        guard !cid.isEmpty else { throw OneDriveError.server("还没有填 OneDrive 应用 ID") }
        let session = makeSession(timeout: 15)
        defer { session.invalidateAndCancel() }

        var req = URLRequest(url: URL(string: "\(Self.authority)/devicecode")!)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.httpBody = formBody(["client_id": cid, "scope": Self.scopes])

        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        let json = parseJSONObject(data)
        guard (200...299).contains(code),
              let userCode = json["user_code"] as? String,
              let deviceCode = json["device_code"] as? String else {
            let desc = (json["error_description"] as? String)?.split(separator: "\n").first.map(String.init)
            throw OneDriveError.server(desc ?? "申请验证码失败（HTTP \(code)）")
        }
        let uri = (json["verification_uri"] as? String) ?? "https://microsoft.com/devicelogin"
        let interval = max(2, intValue(json["interval"]) ?? 5)
        let expiresIn = TimeInterval(intValue(json["expires_in"]) ?? 900)
        return DeviceCode(
            userCode: userCode,
            deviceCode: deviceCode,
            verificationURI: uri,
            interval: interval,
            expiresAt: Date().addingTimeInterval(expiresIn)
        )
    }

    func completeLogin(deviceCode dc: DeviceCode) async throws -> String {
        let cid = clientId
        let session = makeSession(timeout: 15)
        defer { session.invalidateAndCancel() }

        var interval = dc.interval
        while Date() < dc.expiresAt {
            try Task.checkCancellation()
            try await Task.sleep(nanoseconds: UInt64(interval) * 1_000_000_000)

            var req = URLRequest(url: URL(string: "\(Self.authority)/token")!)
            req.httpMethod = "POST"
            req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
            req.httpBody = formBody([
                "grant_type": "urn:ietf:params:oauth:grant-type:device_code",
                "client_id": cid,
                "device_code": dc.deviceCode,
            ])

            let (data, resp) = try await session.data(for: req)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            let json = parseJSONObject(data)
            if (200...299).contains(code),
               let access = json["access_token"] as? String,
               let refresh = json["refresh_token"] as? String {
                let acct = accountFromIdToken(json["id_token"] as? String)
                let expIn = TimeInterval(max(60, (intValue(json["expires_in"]) ?? 3600) - 120))
                tokenLock.lock()
                cachedAccessToken = access
                cachedAccessExpiry = Date().addingTimeInterval(expIn)
                tokenLock.unlock()

                PairingKeychain.shared.saveString(refresh, for: .oneDriveRefreshToken)
                SharedSettings.shared.oneDriveAccount = acct
                SharedSettings.shared.oneDriveClientIdUsed = cid
                return acct
            }
            let err = json["error"] as? String
            switch err {
            case "authorization_pending":
                continue
            case "slow_down":
                interval += 5
            case "authorization_declined":
                throw OneDriveError.loginDeclined
            case "expired_token":
                throw OneDriveError.loginExpired
            default:
                let desc = (json["error_description"] as? String)?.split(separator: "\n").first.map(String.init)
                throw OneDriveError.server(desc ?? "登录失败")
            }
        }
        throw OneDriveError.loginExpired
    }

    // MARK: Graph 文件操作（带超时）

    func list(folder: String, timeout: TimeInterval = 3.0) async throws -> [DriveItem] {
        let session = makeSession(timeout: timeout)
        defer { session.invalidateAndCancel() }

        var out: [DriveItem] = []
        var nextURL: String? = "\(Self.appRoot):/\(escapePath(folder)):/children?$select=id,name,size,file&$top=200"
        while let current = nextURL {
            guard let url = URL(string: current) else { break }
            let (data, code) = try await authedRequest(session: session, url: url, method: "GET", body: nil)
            if code == 404 { return out }
            guard (200...299).contains(code) else {
                throw OneDriveError.server("OneDrive 列目录失败（\(code)）")
            }
            let json = parseJSONObject(data)
            if let arr = json["value"] as? [[String: Any]] {
                for obj in arr {
                    guard obj["file"] != nil,
                          let id = obj["id"] as? String,
                          let name = obj["name"] as? String else { continue }
                    let size = Int64(intValue(obj["size"]) ?? 0)
                    out.append(DriveItem(id: id, name: name, size: size))
                }
            }
            nextURL = json["@odata.nextLink"] as? String
        }
        return out
    }

    func download(itemId: String, timeout: TimeInterval = 3.0) async throws -> Data {
        let session = makeSession(timeout: timeout)
        defer { session.invalidateAndCancel() }
        guard let url = URL(string: "\(Self.graph)/items/\(itemId)/content") else {
            throw OneDriveError.server("无效下载链接")
        }
        let (data, code) = try await authedRequest(session: session, url: url, method: "GET", body: nil)
        guard (200...299).contains(code) else {
            throw OneDriveError.server("OneDrive 下载失败（\(code)）")
        }
        return data
    }

    /// 流式下载大文件到本地路径：基于 `URLSessionDataDelegate` 分块写盘，不整文件载入内存，支持实时进度与取消。
    func downloadToFile(
        itemId: String,
        destinationURL: URL,
        requestTimeout: TimeInterval = 60.0,
        onProgress: ((Int64, Int64) -> Void)? = nil,
        isCancelled: (() -> Bool)? = nil
    ) async throws {
        guard let url = URL(string: "\(Self.graph)/items/\(itemId)/content") else {
            throw OneDriveError.server("无效下载链接")
        }
        let tokenSession = makeSession(timeout: 20.0)
        defer { tokenSession.invalidateAndCancel() }

        var attempt = 0
        while true {
            if isCancelled?() == true || Task.isCancelled {
                throw OneDriveError.cancelled
            }
            let token = try await accessToken(session: tokenSession)
            let status = try await streamDownloadOnce(
                url: url,
                bearerToken: token,
                destinationURL: destinationURL,
                requestTimeout: requestTimeout,
                onProgress: onProgress,
                isCancelled: isCancelled
            )
            if status.code == 401 && attempt == 0 {
                invalidateCachedAccessToken()
                attempt += 1
                continue
            }
            if (status.code == 429 || status.code == 503) && attempt < 3 {
                let waitSec = min(60, max(1, status.retryAfterSeconds ?? (5 * (attempt + 1))))
                try await Task.sleep(nanoseconds: UInt64(waitSec) * 1_000_000_000)
                attempt += 1
                continue
            }
            guard (200...299).contains(status.code) else {
                throw OneDriveError.server("OneDrive 下载失败（\(status.code)）")
            }
            return
        }
    }

    /// 剪贴板事件小文件直接 PUT（≤ 4 MB）
    func upload(path: String, data: Data, timeout: TimeInterval = 3.0) async throws {
        if data.count > FileTransferProtocol.cloudSimpleUploadMaxBytes {
            let tmp = FileManager.default.temporaryDirectory
                .appendingPathComponent("ifb-up-\(UUID().uuidString).bin")
            try data.write(to: tmp, options: .atomic)
            defer { try? FileManager.default.removeItem(at: tmp) }
            try await uploadFile(path: path, fileURL: tmp)
            return
        }
        let session = makeSession(timeout: timeout)
        defer { session.invalidateAndCancel() }
        guard let url = URL(string: "\(Self.appRoot):/\(escapePath(path)):/content") else {
            throw OneDriveError.server("无效上传路径")
        }
        let (_, code) = try await authedRequest(
            session: session,
            url: url,
            method: "PUT",
            body: data,
            contentType: "application/octet-stream"
        )
        guard (200...299).contains(code) else {
            throw OneDriveError.server("OneDrive 上传失败（\(code)）")
        }
    }

    /// 流式上传文件到 OneDrive：
    /// - ≤ 4 MB（含 0 字节文件）直接 PUT `/content`；
    /// - > 4 MB 通过 `createUploadSession` 分片上传（每片默认 2.5 MiB，320 KiB 整数倍，单片失败重试 3 次，不向 `uploadUrl` 附带 Bearer 头）。
    func uploadFile(
        path: String,
        fileURL: URL,
        uploadChunkSize: Int = FileTransferProtocol.cloudUploadChunkSize,
        requestTimeout: TimeInterval = 60.0,
        onProgress: ((Int64, Int64) -> Void)? = nil,
        isCancelled: (() -> Bool)? = nil
    ) async throws {
        let attrs = try FileManager.default.attributesOfItem(atPath: fileURL.path)
        let totalSize = (attrs[.size] as? NSNumber)?.int64Value ?? 0

        if totalSize <= Int64(FileTransferProtocol.cloudSimpleUploadMaxBytes) {
            if isCancelled?() == true || Task.isCancelled {
                throw OneDriveError.cancelled
            }
            let data = try Data(contentsOf: fileURL)
            try await upload(path: path, data: data, timeout: max(requestTimeout, 30.0))
            onProgress?(totalSize, totalSize)
            return
        }

        // 确保分片大小为 320 KiB 的整数倍
        let unit = 327_680
        let alignedChunk = max(unit, (uploadChunkSize / unit) * unit)

        let session = makeSession(timeout: requestTimeout)
        defer { session.invalidateAndCancel() }

        guard let createURL = URL(string: "\(Self.appRoot):/\(escapePath(path)):/createUploadSession") else {
            throw OneDriveError.server("无效上传路径")
        }
        let createBody = Data("{\"item\":{\"@microsoft.graph.conflictBehavior\":\"replace\"}}".utf8)
        let (createData, createCode) = try await authedRequest(
            session: session,
            url: createURL,
            method: "POST",
            body: createBody,
            contentType: "application/json"
        )
        guard (200...299).contains(createCode),
              let uploadUrlStr = parseJSONObject(createData)["uploadUrl"] as? String,
              let uploadURL = URL(string: uploadUrlStr) else {
            let msg = ((parseJSONObject(createData)["error"] as? [String: Any])?["message"] as? String) ?? ""
            throw OneDriveError.server("OneDrive 创建上传失败（\(createCode)）\(msg)")
        }

        let handle = try FileHandle(forReadingFrom: fileURL)
        defer { try? handle.close() }

        var offset: Int64 = 0
        while offset < totalSize {
            if isCancelled?() == true || Task.isCancelled {
                throw OneDriveError.cancelled
            }
            let want = Int(min(Int64(alignedChunk), totalSize - offset))
            try handle.seek(toOffset: UInt64(offset))
            var chunk = Data()
            chunk.reserveCapacity(want)
            while chunk.count < want {
                guard let piece = try handle.read(upToCount: want - chunk.count), !piece.isEmpty else {
                    break
                }
                chunk.append(piece)
            }
            guard !chunk.isEmpty else {
                throw OneDriveError.server("读取待上传文件失败")
            }

            let rangeEnd = offset + Int64(chunk.count) - 1
            var attempt = 1
            while true {
                if isCancelled?() == true || Task.isCancelled {
                    throw OneDriveError.cancelled
                }
                do {
                    // 上传会话地址自带授权，不能再带 Authorization: Bearer 头
                    var req = URLRequest(url: uploadURL)
                    req.httpMethod = "PUT"
                    req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
                    req.setValue("bytes \(offset)-\(rangeEnd)/\(totalSize)", forHTTPHeaderField: "Content-Range")
                    req.httpBody = chunk
                    let (_, resp) = try await session.data(for: req)
                    let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                    if (200...299).contains(code) {
                        break
                    }
                    throw OneDriveError.server("分片上传失败（\(code)）")
                } catch {
                    if attempt >= 3 || isCancelled?() == true || Task.isCancelled {
                        throw (isCancelled?() == true || Task.isCancelled) ? OneDriveError.cancelled : error
                    }
                    try await Task.sleep(nanoseconds: UInt64(2 * attempt) * 1_000_000_000)
                    attempt += 1
                }
            }

            offset += Int64(chunk.count)
            onProgress?(offset, totalSize)
        }
    }

    func delete(itemId: String, timeout: TimeInterval = 3.0) async throws {
        let session = makeSession(timeout: timeout)
        defer { session.invalidateAndCancel() }
        guard let url = URL(string: "\(Self.graph)/items/\(itemId)") else { return }
        let (_, code) = try await authedRequest(session: session, url: url, method: "DELETE", body: nil)
        if code != 404 && !(200...299).contains(code) {
            throw OneDriveError.server("OneDrive 删除失败（\(code)）")
        }
    }

    // MARK: - 主同步 / 备用同步用目录与路径操作（规格 A6，根目录 Ifboard，结构与 WebDAV 一致）

    /// 列出指定应用文件夹下直接子项（子文件夹以 `"/"` 结尾，文件不含 `"/"`，供词库/设置/备份同步使用）
    func listEntries(folder: String, timeout: TimeInterval = 15.0) async throws -> [String] {
        let session = makeSession(timeout: timeout)
        defer { session.invalidateAndCancel() }

        let clean = folder.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        let baseURL = clean.isEmpty
            ? "\(Self.appRoot)/children?$select=id,name,folder,file&$top=200"
            : "\(Self.appRoot):/\(escapePath(clean)):/children?$select=id,name,folder,file&$top=200"

        var out: [String] = []
        var seen = Set<String>()
        var nextURL: String? = baseURL
        while let current = nextURL {
            guard let url = URL(string: current) else { break }
            let (data, code) = try await authedRequest(session: session, url: url, method: "GET", body: nil)
            if code == 404 { return out }
            guard (200...299).contains(code) else {
                throw OneDriveError.server("OneDrive 列目录失败（\(code)）")
            }
            let json = parseJSONObject(data)
            if let arr = json["value"] as? [[String: Any]] {
                for obj in arr {
                    guard let name = obj["name"] as? String, !name.isEmpty else { continue }
                    let entry = (obj["folder"] != nil) ? "\(name)/" : name
                    if seen.insert(entry).inserted {
                        out.append(entry)
                    }
                }
            }
            nextURL = json["@odata.nextLink"] as? String
        }
        return out
    }

    /// 逐级确保目录存在（已存在返回 409 视为成功）
    func ensureFolder(path: String, timeout: TimeInterval = 15.0) async throws {
        let clean = path.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        guard !clean.isEmpty else { return }
        let session = makeSession(timeout: timeout)
        defer { session.invalidateAndCancel() }

        var parent = ""
        for seg in clean.split(separator: "/") {
            let name = String(seg)
            let parentURLStr = parent.isEmpty
                ? "\(Self.appRoot)/children"
                : "\(Self.appRoot):/\(escapePath(parent)):/children"
            guard let url = URL(string: parentURLStr) else {
                throw OneDriveError.server("无效目录路径")
            }
            let payload: [String: Any] = [
                "name": name,
                "folder": [String: Any](),
                "@microsoft.graph.conflictBehavior": "fail",
            ]
            let body = try JSONSerialization.data(withJSONObject: payload, options: [])
            let (_, code) = try await authedRequest(
                session: session,
                url: url,
                method: "POST",
                body: body,
                contentType: "application/json"
            )
            // 409 Conflict 表示目录已存在，正常继续下一级
            if code != 409 && !(200...299).contains(code) {
                throw OneDriveError.server("OneDrive 创建目录失败（\(code)）")
            }
            parent = parent.isEmpty ? name : "\(parent)/\(name)"
        }
    }

    /// 按路径下载文件并附带 `lastModifiedDateTime`（毫秒）；404 返回 nil
    func downloadWithMeta(path: String, timeout: TimeInterval = 20.0) async throws -> (data: Data, lastModifiedMs: Int64)? {
        let clean = path.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        guard !clean.isEmpty else { return nil }
        let session = makeSession(timeout: timeout)
        defer { session.invalidateAndCancel() }

        var lmMs: Int64 = 0
        if let metaURL = URL(string: "\(Self.appRoot):/\(escapePath(clean))?$select=id,lastModifiedDateTime") {
            let (metaData, metaCode) = try await authedRequest(session: session, url: metaURL, method: "GET", body: nil)
            if metaCode == 404 { return nil }
            if (200...299).contains(metaCode) {
                let json = parseJSONObject(metaData)
                if let lmStr = json["lastModifiedDateTime"] as? String {
                    lmMs = Self.parseIso8601Ms(lmStr)
                }
            }
        }

        guard let contentURL = URL(string: "\(Self.appRoot):/\(escapePath(clean)):/content") else {
            throw OneDriveError.server("无效下载路径")
        }
        let (data, code) = try await authedRequest(session: session, url: contentURL, method: "GET", body: nil)
        if code == 404 { return nil }
        guard (200...299).contains(code) else {
            throw OneDriveError.server("OneDrive 下载失败（\(code)）")
        }
        return (data, lmMs)
    }

    /// 按相对路径删除文件（404 视为已删除）
    func deleteByPath(path: String, timeout: TimeInterval = 15.0) async throws {
        let clean = path.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        guard !clean.isEmpty else { return }
        let session = makeSession(timeout: timeout)
        defer { session.invalidateAndCancel() }
        guard let url = URL(string: "\(Self.appRoot):/\(escapePath(clean)):") else { return }
        let (_, code) = try await authedRequest(session: session, url: url, method: "DELETE", body: nil)
        if code != 404 && !(200...299).contains(code) {
            throw OneDriveError.server("OneDrive 删除失败（\(code)）")
        }
    }

    private static func parseIso8601Ms(_ raw: String) -> Int64 {
        let fmtWithFrac = ISO8601DateFormatter()
        fmtWithFrac.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let d = fmtWithFrac.date(from: raw) {
            return Int64((d.timeIntervalSince1970 * 1000.0).rounded())
        }
        let fmt = ISO8601DateFormatter()
        fmt.formatOptions = [.withInternetDateTime]
        if let d = fmt.date(from: raw) {
            return Int64((d.timeIntervalSince1970 * 1000.0).rounded())
        }
        return 0
    }

    // MARK: Token 刷新与认证请求

    private func invalidateCachedAccessToken() {
        tokenLock.lock()
        cachedAccessToken = nil
        cachedAccessExpiry = .distantPast
        tokenLock.unlock()
    }

    private func authedRequest(
        session: URLSession,
        url: URL,
        method: String,
        body: Data?,
        contentType: String? = nil
    ) async throws -> (Data, Int) {
        var attempt = 0
        while true {
            let token = try await accessToken(session: session)
            var req = URLRequest(url: url)
            req.httpMethod = method
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            if let contentType {
                req.setValue(contentType, forHTTPHeaderField: "Content-Type")
            }
            req.httpBody = body
            let (data, resp) = try await session.data(for: req)
            let http = resp as? HTTPURLResponse
            let code = http?.statusCode ?? 0
            if code == 401 && attempt == 0 {
                invalidateCachedAccessToken()
                attempt += 1
                continue
            }
            if (code == 429 || code == 503) && attempt < 3 {
                let retryAfter = http?.value(forHTTPHeaderField: "Retry-After").flatMap { Int($0) }
                let waitSec = min(60, max(1, retryAfter ?? (5 * (attempt + 1))))
                try await Task.sleep(nanoseconds: UInt64(waitSec) * 1_000_000_000)
                attempt += 1
                continue
            }
            return (data, code)
        }
    }

    private struct StreamDownloadStatus {
        let code: Int
        let retryAfterSeconds: Int?
    }

    private func streamDownloadOnce(
        url: URL,
        bearerToken: String,
        destinationURL: URL,
        requestTimeout: TimeInterval,
        onProgress: ((Int64, Int64) -> Void)?,
        isCancelled: (() -> Bool)?
    ) async throws -> StreamDownloadStatus {
        let fm = FileManager.default
        if fm.fileExists(atPath: destinationURL.path) {
            try fm.removeItem(at: destinationURL)
        }
        fm.createFile(atPath: destinationURL.path, contents: nil)
        let writer = try FileHandle(forWritingTo: destinationURL)

        let delegate = StreamDownloadDelegate(
            writer: writer,
            onProgress: onProgress,
            isCancelled: isCancelled
        )
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = requestTimeout
        cfg.timeoutIntervalForResource = max(600.0, requestTimeout * 10)
        cfg.waitsForConnectivity = false
        let session = URLSession(configuration: cfg, delegate: delegate, delegateQueue: nil)

        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { cont in
                delegate.onComplete = { result in
                    try? writer.close()
                    session.finishTasksAndInvalidate()
                    cont.resume(with: result)
                }
                var req = URLRequest(url: url)
                req.httpMethod = "GET"
                req.setValue("Bearer \(bearerToken)", forHTTPHeaderField: "Authorization")
                let task = session.dataTask(with: req)
                delegate.bind(task: task)
                task.resume()
            }
        } onCancel: {
            delegate.cancel()
        }
    }

    private final class StreamDownloadDelegate: NSObject, URLSessionDataDelegate {
        private let writer: FileHandle
        private let onProgress: ((Int64, Int64) -> Void)?
        private let isCancelled: (() -> Bool)?
        private let lock = NSLock()
        private weak var task: URLSessionDataTask?
        private var finished = false
        private var statusCode: Int = 0
        private var retryAfter: Int? = nil
        private var expectedBytes: Int64 = 0
        private var receivedBytes: Int64 = 0
        private var lastProgressDate: Date = .distantPast
        private var writeError: Error? = nil

        var onComplete: ((Result<StreamDownloadStatus, Error>) -> Void)?

        init(
            writer: FileHandle,
            onProgress: ((Int64, Int64) -> Void)?,
            isCancelled: (() -> Bool)?
        ) {
            self.writer = writer
            self.onProgress = onProgress
            self.isCancelled = isCancelled
        }

        func bind(task: URLSessionDataTask) {
            lock.lock()
            self.task = task
            lock.unlock()
        }

        func cancel() {
            lock.lock()
            let t = task
            lock.unlock()
            t?.cancel()
        }

        private func finish(_ result: Result<StreamDownloadStatus, Error>) {
            lock.lock()
            guard !finished else {
                lock.unlock()
                return
            }
            finished = true
            let cb = onComplete
            onComplete = nil
            lock.unlock()
            cb?(result)
        }

        func urlSession(
            _ session: URLSession,
            task: URLSessionTask,
            willPerformHTTPRedirection response: HTTPURLResponse,
            newRequest request: URLRequest,
            completionHandler: @escaping (URLRequest?) -> Void
        ) {
            var next = request
            if let host = next.url?.host?.lowercased(), host != "graph.microsoft.com" {
                next.setValue(nil, forHTTPHeaderField: "Authorization")
            }
            completionHandler(next)
        }

        func urlSession(
            _ session: URLSession,
            dataTask: URLSessionDataTask,
            didReceive response: URLResponse,
            completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
        ) {
            if let http = response as? HTTPURLResponse {
                statusCode = http.statusCode
                retryAfter = http.value(forHTTPHeaderField: "Retry-After").flatMap { Int($0) }
                expectedBytes = max(0, http.expectedContentLength)
            }
            if isCancelled?() == true {
                completionHandler(.cancel)
                return
            }
            if (200...299).contains(statusCode) {
                completionHandler(.allow)
            } else {
                completionHandler(.cancel)
            }
        }

        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
            if isCancelled?() == true {
                dataTask.cancel()
                return
            }
            do {
                try writer.write(contentsOf: data)
                receivedBytes += Int64(data.count)
                let now = Date()
                if now.timeIntervalSince(lastProgressDate) >= 0.35 {
                    lastProgressDate = now
                    onProgress?(receivedBytes, expectedBytes)
                }
            } catch {
                writeError = error
                dataTask.cancel()
            }
        }

        func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
            if let writeError {
                finish(.failure(writeError))
                return
            }
            if isCancelled?() == true {
                finish(.failure(OneDriveError.cancelled))
                return
            }
            if let error {
                let nsErr = error as NSError
                if nsErr.domain == NSURLErrorDomain && nsErr.code == NSURLErrorCancelled {
                    if statusCode > 0 && !(200...299).contains(statusCode) {
                        finish(.success(StreamDownloadStatus(code: statusCode, retryAfterSeconds: retryAfter)))
                        return
                    }
                    finish(.failure(OneDriveError.cancelled))
                    return
                }
                finish(.failure(error))
                return
            }
            onProgress?(receivedBytes, max(expectedBytes, receivedBytes))
            finish(.success(StreamDownloadStatus(code: statusCode, retryAfterSeconds: retryAfter)))
        }
    }

    private func accessToken(session: URLSession) async throws -> String {
        tokenLock.lock()
        if let cached = cachedAccessToken, Date() < cachedAccessExpiry {
            tokenLock.unlock()
            return cached
        }
        tokenLock.unlock()

        guard let refresh = PairingKeychain.shared.loadString(for: .oneDriveRefreshToken), !refresh.isEmpty else {
            throw OneDriveError.notLoggedIn
        }
        let cid = SharedSettings.shared.oneDriveClientIdUsed ?? clientId
        var req = URLRequest(url: URL(string: "\(Self.authority)/token")!)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.httpBody = formBody([
            "grant_type": "refresh_token",
            "client_id": cid,
            "refresh_token": refresh,
            "scope": Self.scopes,
        ])

        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        let json = parseJSONObject(data)
        guard (200...299).contains(code), let access = json["access_token"] as? String else {
            if (json["error"] as? String) == "invalid_grant" {
                logout()
                throw OneDriveError.authInvalidated
            }
            throw OneDriveError.server("OneDrive 令牌刷新失败（\(code)）")
        }
        let expIn = TimeInterval(max(60, (intValue(json["expires_in"]) ?? 3600) - 120))
        tokenLock.lock()
        cachedAccessToken = access
        cachedAccessExpiry = Date().addingTimeInterval(expIn)
        tokenLock.unlock()

        if let newRefresh = json["refresh_token"] as? String, !newRefresh.isEmpty, newRefresh != refresh {
            PairingKeychain.shared.saveString(newRefresh, for: .oneDriveRefreshToken)
        }
        return access
    }

    // MARK: Helpers

    private func makeSession(timeout: TimeInterval) -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = timeout
        cfg.timeoutIntervalForResource = max(timeout * 1.5, timeout + 1.0)
        cfg.waitsForConnectivity = false
        return URLSession(configuration: cfg)
    }

    private func formBody(_ params: [String: String]) -> Data {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        let encoded = params.map { k, v in
            let ek = k.addingPercentEncoding(withAllowedCharacters: allowed) ?? k
            let ev = v.addingPercentEncoding(withAllowedCharacters: allowed) ?? v
            return "\(ek)=\(ev)"
        }.joined(separator: "&")
        return Data(encoded.utf8)
    }

    private func escapePath(_ path: String) -> String {
        path.split(separator: "/").map { seg in
            String(seg).addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? String(seg)
        }.joined(separator: "/")
    }

    private func parseJSONObject(_ data: Data) -> [String: Any] {
        (try? JSONSerialization.jsonObject(with: data, options: [])) as? [String: Any] ?? [:]
    }

    private func intValue(_ raw: Any?) -> Int? {
        if let i = raw as? Int { return i }
        if let s = raw as? String { return Int(s) }
        if let n = raw as? NSNumber { return n.intValue }
        return nil
    }

    private func accountFromIdToken(_ token: String?) -> String {
        guard let token else { return "OneDrive" }
        let parts = token.split(separator: ".")
        guard parts.count >= 2 else { return "OneDrive" }
        var b64 = String(parts[1])
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let rem = b64.count % 4
        if rem != 0 { b64 += String(repeating: "=", count: 4 - rem) }
        guard let data = Data(base64Encoded: b64) else { return "OneDrive" }
        let json = parseJSONObject(data)
        return (json["email"] as? String)
            ?? (json["preferred_username"] as? String)
            ?? (json["name"] as? String)
            ?? "OneDrive"
    }
}
