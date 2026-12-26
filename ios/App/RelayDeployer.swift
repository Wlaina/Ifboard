import Foundation

/// 把云中转（仓库 `cloudflare/relay/src/index.js`）一键部署到用户自己的 Cloudflare 账号。
///
/// 行为与接口顺序严格对齐安卓 `RelayDeployer.kt`：
/// - 令牌仅存活在内存中的这次部署会话里，绝不写入 UserDefaults、钥匙串或任何日志；
/// - 同名中转已存在时执行原地更新（不再附带 `migrations`），已有数据不动。
final class RelayDeployer {
    struct Account: Identifiable, Equatable {
        let id: String
        let name: String
    }

    enum DeployError: Error, LocalizedError, Equatable {
        case missingScript
        case network
        case authFailed
        case noAccounts
        case api(status: Int, code: Int, message: String)

        var errorDescription: String? {
            switch self {
            case .missingScript:
                return "当前安装包未内置中转程序，可选择「填写已有地址」或更新完整安装包"
            case .network:
                return "连不上 Cloudflare，请检查网络后再试"
            case .authFailed:
                return "令牌不对或权限不够，请按步骤重新创建一个"
            case .noAccounts:
                return "这个令牌看不到任何账号，请按步骤重新创建一个"
            case .api(_, _, let message):
                return "Cloudflare 返回错误：\(message)"
            }
        }
    }

    static let workerName = "ifboard-relay"
    static let bundledResourceName = "relay"
    static let bundledResourceExtension = "js"
    /// 与 `cloudflare/relay/wrangler.toml` 及安卓 `RelayDeployer.kt` 保持一致
    private static let compatDate = "2026-11-01"

    static let signUpURL = URL(string: "https://dash.cloudflare.com/sign-up")!
    /// 打开即为预填好权限的「创建令牌」页：编辑 Workers、读取账号名
    static let tokenURL = URL(
        string: "https://dash.cloudflare.com/profile/api-tokens?permissionGroupKeys=" +
            "%5B%7B%22key%22%3A%22workers_scripts%22%2C%22type%22%3A%22edit%22%7D%2C" +
            "%7B%22key%22%3A%22account_settings%22%2C%22type%22%3A%22read%22%7D%5D" +
            "&accountId=*&zoneId=all&name=Ifboard"
    )!

    private let authHeader: String
    private let script: Data
    private let apiBase: String
    private let session: URLSession

    init(
        token: String,
        script: Data,
        apiBase: String = "https://api.cloudflare.com/client/v4",
        timeout: TimeInterval = 25.0
    ) {
        self.authHeader = "Bearer " + token.trimmingCharacters(in: .whitespacesAndNewlines)
        self.script = script
        var base = apiBase
        while base.hasSuffix("/") { base.removeLast() }
        self.apiBase = base

        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = timeout
        cfg.timeoutIntervalForResource = max(timeout * 2.0, 45.0)
        cfg.httpCookieStorage = nil
        cfg.urlCredentialStorage = nil
        cfg.urlCache = nil
        self.session = URLSession(configuration: cfg)
    }

    deinit {
        session.invalidateAndCancel()
    }

    /// 从主 App Bundle 读取随构建打入的 `relay.js`（源头为仓库 `cloudflare/relay/src/index.js`）
    static func loadBundledScript() -> Data? {
        guard let url = Bundle.main.url(forResource: bundledResourceName, withExtension: bundledResourceExtension) else {
            return nil
        }
        guard let data = try? Data(contentsOf: url), !data.isEmpty else {
            return nil
        }
        return data
    }

    func accounts() async throws -> [Account] {
        let raw = try await call(method: "GET", path: "/accounts?per_page=50")
        let arr = (raw as? [[String: Any]]) ?? []
        let list: [Account] = arr.compactMap { obj in
            guard let id = obj["id"] as? String, !id.isEmpty else { return nil }
            let name = (obj["name"] as? String) ?? ""
            return Account(id: id, name: name)
        }
        guard !list.isEmpty else {
            throw DeployError.noAccounts
        }
        return list
    }

    /// 上传中转程序并打开 workers.dev 访问地址，返回 `https://ifboard-relay.<子域名>.workers.dev`
    func deploy(account: Account, progress: @escaping (String) -> Void) async throws -> String {
        let base = "/accounts/\(account.id)/workers"
        progress("正在检查账号…")

        let scripts = (try await call(method: "GET", path: "\(base)/scripts") as? [[String: Any]]) ?? []
        let existing = scripts.first { ($0["id"] as? String) == Self.workerName }
        let tag = (existing?["migration_tag"] as? String) ?? ""
        let sub = try await resolveSubdomain(base: base)

        progress("正在上传中转程序…")
        let multipart = try buildUploadMultipart(withMigration: tag.isEmpty)
        _ = try await call(
            method: "PUT",
            path: "\(base)/scripts/\(Self.workerName)",
            body: multipart.body,
            contentType: "multipart/form-data; boundary=\(multipart.boundary)"
        )

        progress("正在打开访问地址…")
        let enableBody = try JSONSerialization.data(
            withJSONObject: ["enabled": true, "previews_enabled": false],
            options: []
        )
        _ = try await call(
            method: "POST",
            path: "\(base)/scripts/\(Self.workerName)/subdomain",
            body: enableBody,
            contentType: "application/json"
        )
        return "https://\(Self.workerName).\(sub).workers.dev"
    }

    /// 检查新部署的中转地址是否已生效
    func isUp(url: String) async -> Bool {
        var clean = url.trimmingCharacters(in: .whitespacesAndNewlines)
        while clean.hasSuffix("/") { clean.removeLast() }
        guard let target = URL(string: "\(clean)/health") else { return false }
        var req = URLRequest(url: target)
        req.httpMethod = "GET"
        req.timeoutInterval = 6.0
        do {
            let (data, resp) = try await session.data(for: req)
            guard let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
                return false
            }
            let text = String(decoding: data, as: UTF8.self)
            return text.hasPrefix("ifboard relay ok")
        } catch {
            return false
        }
    }

    /// 检查一个已有的中继。`serverOnly`：只认服务器（还没填密钥），否则连同密钥一起验证
    static func probe(url: String, serverOnly: Bool = false) async -> Bool {
        var base = url
        while base.hasSuffix("/") { base.removeLast() }
        guard let target = URL(string: base + (serverOnly ? "/ifboard/health" : "/health")) else { return false }
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 8
        cfg.timeoutIntervalForResource = 10
        // 自建地址带着密钥，不跟着跳转走，免得送到别的服务器
        let strict = serverOnly || SyncInvite.isSelfHosted(base)
        let session = URLSession(configuration: cfg, delegate: strict ? NoRedirect() : nil, delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        guard let (data, resp) = try? await session.data(from: target),
              let code = (resp as? HTTPURLResponse)?.statusCode, (200...299).contains(code) else { return false }
        let body = String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
        return serverOnly ? body == "ifboard relay ready" : body.hasPrefix("ifboard relay ok")
    }

    private final class NoRedirect: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    // MARK: - 内部请求与构造

    private func resolveSubdomain(base: String) async throws -> String {
        do {
            if let obj = try await call(method: "GET", path: "\(base)/subdomain") as? [String: Any],
               let current = obj["subdomain"] as? String,
               !current.isEmpty {
                return current
            }
        } catch DeployError.api(let status, let code, _) where status == 404 || code == 10007 {
            // 新账号还没有 workers.dev 子域名，下面随机注册一个
        }

        let name = Self.randomSubdomainName()
        let body = try JSONSerialization.data(withJSONObject: ["subdomain": name], options: [])
        _ = try await call(
            method: "PUT",
            path: "\(base)/subdomain",
            body: body,
            contentType: "application/json"
        )
        return name
    }

    private static func randomSubdomainName() -> String {
        let alphabet = Array("abcdefghijkmnpqrstuvwxyz23456789")
        let bytes = ClipSyncCrypto.randomBytes(10)
        let suffix = String(bytes.map { alphabet[Int($0) % alphabet.count] })
        return "ifb-" + suffix
    }

    private func buildUploadMultipart(withMigration: Bool) throws -> (boundary: String, body: Data) {
        var meta: [String: Any] = [
            "main_module": "index.js",
            "compatibility_date": Self.compatDate,
            "bindings": [
                [
                    "type": "durable_object_namespace",
                    "name": "ROOMS",
                    "class_name": "Room",
                ]
            ],
        ]
        // 迁移只能做一次：已经部署过的更新时不再带
        if withMigration {
            meta["migrations"] = [
                "new_tag": "v1",
                "new_sqlite_classes": ["Room"],
            ]
        }
        let metaData = try JSONSerialization.data(withJSONObject: meta, options: [])

        let boundary = "IfboardBoundary-\(UUID().uuidString.replacingOccurrences(of: "-", with: ""))"
        var body = Data()
        func appendStr(_ s: String) {
            body.append(Data(s.utf8))
        }

        appendStr("--\(boundary)\r\n")
        appendStr("Content-Disposition: form-data; name=\"metadata\"\r\n")
        appendStr("Content-Type: application/json\r\n\r\n")
        body.append(metaData)
        appendStr("\r\n")

        appendStr("--\(boundary)\r\n")
        appendStr("Content-Disposition: form-data; name=\"index.js\"; filename=\"index.js\"\r\n")
        appendStr("Content-Type: application/javascript+module\r\n\r\n")
        body.append(script)
        appendStr("\r\n")

        appendStr("--\(boundary)--\r\n")
        return (boundary, body)
    }

    private func call(
        method: String,
        path: String,
        body: Data? = nil,
        contentType: String? = nil
    ) async throws -> Any? {
        guard let url = URL(string: apiBase + path) else {
            throw DeployError.network
        }
        var req = URLRequest(url: url)
        req.httpMethod = method
        req.setValue(authHeader, forHTTPHeaderField: "Authorization")
        if let contentType {
            req.setValue(contentType, forHTTPHeaderField: "Content-Type")
        }
        req.httpBody = body

        let data: Data
        let resp: URLResponse
        do {
            (data, resp) = try await session.data(for: req)
        } catch {
            if SyncFailoverCoordinator.isCancellation(error) {
                throw CancellationError()
            }
            throw DeployError.network
        }

        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        let json = (try? JSONSerialization.jsonObject(with: data, options: [])) as? [String: Any]
        if (200...299).contains(status), let json {
            return json["result"]
        }

        let errors = json?["errors"] as? [[String: Any]]
        let firstErr = errors?.first
        let code: Int
        if let n = firstErr?["code"] as? Int {
            code = n
        } else if let n = firstErr?["code"] as? NSNumber {
            code = n.intValue
        } else if let s = firstErr?["code"] as? String, let parsed = Int(s) {
            code = parsed
        } else {
            code = 0
        }

        if (status == 400 && code == 6003) || status == 401 || status == 403 {
            throw DeployError.authFailed
        }
        let message = (firstErr?["message"] as? String) ?? "HTTP \(status)"
        throw DeployError.api(status: status, code: code, message: message)
    }
}
