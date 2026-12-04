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
        case server(String)

        var errorDescription: String? {
            switch self {
            case .notLoggedIn: return "未登录 OneDrive"
            case .loginExpired: return "验证码已过期，请重新登录"
            case .loginDeclined: return "登录被取消"
            case .authInvalidated: return "OneDrive 登录已失效，请重新登录"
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

    /// 剪贴板事件小文件直接 PUT（≤ 4 MB）
    func upload(path: String, data: Data, timeout: TimeInterval = 3.0) async throws {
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

    func delete(itemId: String, timeout: TimeInterval = 3.0) async throws {
        let session = makeSession(timeout: timeout)
        defer { session.invalidateAndCancel() }
        guard let url = URL(string: "\(Self.graph)/items/\(itemId)") else { return }
        let (_, code) = try await authedRequest(session: session, url: url, method: "DELETE", body: nil)
        if code != 404 && !(200...299).contains(code) {
            throw OneDriveError.server("OneDrive 删除失败（\(code)）")
        }
    }

    // MARK: Token 刷新与认证请求

    private func authedRequest(
        session: URLSession,
        url: URL,
        method: String,
        body: Data?,
        contentType: String? = nil
    ) async throws -> (Data, Int) {
        for attempt in 0..<2 {
            let token = try await accessToken(session: session)
            var req = URLRequest(url: url)
            req.httpMethod = method
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            if let contentType {
                req.setValue(contentType, forHTTPHeaderField: "Content-Type")
            }
            req.httpBody = body
            let (data, resp) = try await session.data(for: req)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            if code == 401 && attempt == 0 {
                tokenLock.lock()
                cachedAccessToken = nil
                cachedAccessExpiry = .distantPast
                tokenLock.unlock()
                continue
            }
            return (data, code)
        }
        throw OneDriveError.authInvalidated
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
