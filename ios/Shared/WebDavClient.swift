import Foundation

/// 轻量 WebDAV 客户端（对齐安卓 `IfboardSync.Dav` 与 Windows `WebDavService`）：
/// - 支持 Koofr / 坚果云 / 自定义 WebDAV；
/// - 剪贴板中转目录固定为 `<dir>/_clipboard`；
/// - 支持 `PROPFIND` 列目录、条件 `GET`（`If-None-Match` / 304）、`MKCOL` 逐级建目录、`PUT` 遇 HTTP 423 自动回退 `-2.dat` / `-3.dat`；
/// - 所有请求严格应用调用方指定的超时时间（键盘扩展默认 3 秒）。
struct WebDavCredentials: Equatable {
    let url: String
    let user: String
    let password: String
    let dir: String

    /// 规范化后的远程基础目录（去首尾斜杠，空则默认 `Ifboard`）
    var baseDir: String {
        let base = dir.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        return base.isEmpty ? "Ifboard" : base
    }

    var clipDir: String {
        baseDir + "/_clipboard"
    }
}

enum WebDavError: Error, LocalizedError {
    case invalidURL
    case unauthorized
    case locked
    case httpStatus(Int, String)

    var errorDescription: String? {
        switch self {
        case .invalidURL: return "WebDAV 地址无效"
        case .unauthorized: return "账号或密码不对（401）"
        case .locked: return "WebDAV 文件被锁定（423）"
        case .httpStatus(let code, let action): return "\(action)失败（HTTP \(code)）"
        }
    }
}

final class WebDavClient {
    private let creds: WebDavCredentials
    private let root: String
    private let authHeader: String
    private let session: URLSession

    init(creds: WebDavCredentials, timeout: TimeInterval = 3.0) {
        self.creds = creds
        let trimmed = creds.url.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        self.root = trimmed + "/"
        let raw = "\(creds.user):\(creds.password)"
        self.authHeader = "Basic " + Data(raw.utf8).base64EncodedString()

        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = timeout
        cfg.timeoutIntervalForResource = max(timeout * 1.5, timeout + 1.0)
        cfg.waitsForConnectivity = false
        self.session = URLSession(configuration: cfg)
    }

    deinit {
        session.invalidateAndCancel()
    }

    private func buildURL(_ relativePath: String, trailingSlash: Bool = false) throws -> URL {
        let clean = relativePath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let encodedSegments = clean
            .split(separator: "/")
            .map { seg -> String in
                String(seg).addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? String(seg)
            }
        var full = root + encodedSegments.joined(separator: "/")
        if trailingSlash && !full.hasSuffix("/") {
            full += "/"
        }
        guard let url = URL(string: full) else { throw WebDavError.invalidURL }
        return url
    }

    private func makeRequest(url: URL, method: String) -> URLRequest {
        var req = URLRequest(url: url)
        req.httpMethod = method
        req.setValue(authHeader, forHTTPHeaderField: "Authorization")
        req.setValue("Ifboard-iOS", forHTTPHeaderField: "User-Agent")
        return req
    }

    /// 逐级创建目录（已存在 405 视为成功）
    func mkcol(_ path: String) async throws {
        let clean = path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard !clean.isEmpty else { return }
        var current = ""
        for seg in clean.split(separator: "/") {
            current = current.isEmpty ? String(seg) : "\(current)/\(seg)"
            let url = try buildURL(current, trailingSlash: true)
            let req = makeRequest(url: url, method: "MKCOL")
            let (_, resp) = try await session.data(for: req)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            if code == 401 { throw WebDavError.unauthorized }
            if !((200...399).contains(code) || code == 405) {
                throw WebDavError.httpStatus(code, "创建目录")
            }
        }
    }

    /// 列出直接子项；文件夹以 "/" 结尾
    func list(_ path: String) async throws -> [String] {
        let url = try buildURL(path, trailingSlash: true)
        var req = makeRequest(url: url, method: "PROPFIND")
        req.setValue("1", forHTTPHeaderField: "Depth")
        req.setValue("application/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data("""
            <?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>
            """.utf8)
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 401 { throw WebDavError.unauthorized }
        if code == 404 { return [] }
        guard (200...299).contains(code) else {
            throw WebDavError.httpStatus(code, "列目录")
        }
        let selfPath = (url.path.removingPercentEncoding ?? url.path)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        return PropFindParser.parse(data: data, selfTrimmedPath: selfPath)
    }

    func get(_ path: String) async throws -> Data? {
        let url = try buildURL(path, trailingSlash: false)
        let req = makeRequest(url: url, method: "GET")
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 404 { return nil }
        if code == 401 { throw WebDavError.unauthorized }
        guard (200...299).contains(code) else { return nil }
        return data
    }

    /// 下载文件并解析 HTTP `Last-Modified` 头为毫秒时间戳（404 返回 nil，401 抛出 unauthorized）
    func getWithMeta(_ path: String) async throws -> (data: Data, lastModifiedMs: Int64)? {
        let url = try buildURL(path, trailingSlash: false)
        let req = makeRequest(url: url, method: "GET")
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { return nil }
        if http.statusCode == 404 { return nil }
        if http.statusCode == 401 { throw WebDavError.unauthorized }
        guard (200...299).contains(http.statusCode) else {
            throw WebDavError.httpStatus(http.statusCode, "下载")
        }
        let lmMs: Int64
        if let lmStr = http.value(forHTTPHeaderField: "Last-Modified"), !lmStr.isEmpty {
            lmMs = Self.parseHttpDateMs(lmStr)
        } else {
            lmMs = 0
        }
        return (data, lmMs)
    }

    private static func parseHttpDateMs(_ raw: String) -> Int64 {
        let formats = [
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
            "EEEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy",
        ]
        for fmt in formats {
            let df = DateFormatter()
            df.locale = Locale(identifier: "en_US_POSIX")
            df.timeZone = TimeZone(secondsFromGMT: 0)
            df.dateFormat = fmt
            if let date = df.date(from: raw) {
                return Int64((date.timeIntervalSince1970 * 1000.0).rounded())
            }
        }
        return 0
    }

    /// 条件下载：304 返回 `(nil, 原 etag)`，节省流量
    func getIfChanged(_ path: String, etag: String?) async throws -> (data: Data?, etag: String?) {
        let url = try buildURL(path, trailingSlash: false)
        var req = makeRequest(url: url, method: "GET")
        if let etag, !etag.isEmpty {
            req.setValue(etag, forHTTPHeaderField: "If-None-Match")
        }
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { return (nil, nil) }
        if http.statusCode == 304 { return (nil, etag) }
        if http.statusCode == 401 { throw WebDavError.unauthorized }
        guard (200...299).contains(http.statusCode) else { return (nil, nil) }
        let newEtag = http.value(forHTTPHeaderField: "ETag")
        return (data, newEtag)
    }

    func put(_ path: String, data: Data, contentType: String = "application/octet-stream") async throws {
        let url = try buildURL(path, trailingSlash: false)
        var req = makeRequest(url: url, method: "PUT")
        req.setValue(contentType, forHTTPHeaderField: "Content-Type")
        req.httpBody = data
        let (_, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 401 { throw WebDavError.unauthorized }
        if code == 423 { throw WebDavError.locked }
        guard (200...299).contains(code) else {
            throw WebDavError.httpStatus(code, "上传")
        }
    }

    func delete(_ path: String) async throws {
        let url = try buildURL(path, trailingSlash: false)
        let req = makeRequest(url: url, method: "DELETE")
        let (_, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 401 { throw WebDavError.unauthorized }
        if code == 404 { return }
        guard (200...299).contains(code) else {
            throw WebDavError.httpStatus(code, "删除")
        }
    }

    /// 写入 `_clipboard/<name>`；目录不存在时自动建目录，遇 423 残留锁时改写 `-2.dat` / `-3.dat`（与安卓/Windows 一致）
    func putClipWithFallback(fileName: String, data: Data) async throws {
        let stem = fileName.hasSuffix(".dat") ? String(fileName.dropLast(4)) : fileName
        let candidates = [fileName, "\(stem)-2.dat", "\(stem)-3.dat"]
        let dir = creds.clipDir
        var lastError: Error?
        for candidate in candidates {
            let fullPath = "\(dir)/\(candidate)"
            do {
                try await put(fullPath, data: data)
                return
            } catch WebDavError.unauthorized {
                throw WebDavError.unauthorized
            } catch WebDavError.locked {
                lastError = WebDavError.locked
                continue
            } catch {
                // 可能是目录尚未创建，尝试建目录后重试一次
                do {
                    try await mkcol(dir)
                    try await put(fullPath, data: data)
                    return
                } catch WebDavError.locked {
                    lastError = WebDavError.locked
                    continue
                } catch {
                    lastError = error
                }
            }
        }
        throw lastError ?? WebDavError.httpStatus(0, "上传")
    }

    /// 主 App「测试连接」按钮使用
    func testConnection() async throws -> String {
        _ = try await list("")
        let baseDir = creds.dir.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        let effectiveDir = baseDir.isEmpty ? "Ifboard" : baseDir
        let children = try await list(effectiveDir)
        let clipFiles = (try? await list(creds.clipDir))?.filter { !$0.hasSuffix("/") } ?? []
        let peerCount = clipFiles.filter { $0.hasPrefix("peer-") }.count
        return "连接成功（目录 \(effectiveDir)，\(children.count) 项，剪贴板中转文件 \(clipFiles.count) 个，电脑地址 \(peerCount) 条）"
    }
}

/// 解析 WebDAV PROPFIND 多状态 XML 响应，兼容带/不带命名空间前缀（`d:`、`D:`、默认命名空间等）
private final class PropFindParser: NSObject, XMLParserDelegate {
    private let selfTrimmedPath: String
    private var inResponse = false
    private var inHref = false
    private var hrefBuf = ""
    private var isCollection = false
    private var results: [String] = []
    private var seen = Set<String>()

    private init(selfTrimmedPath: String) {
        self.selfTrimmedPath = selfTrimmedPath
    }

    static func parse(data: Data, selfTrimmedPath: String) -> [String] {
        let delegate = PropFindParser(selfTrimmedPath: selfTrimmedPath)
        let parser = XMLParser(data: data)
        parser.shouldProcessNamespaces = true
        parser.delegate = delegate
        parser.parse()
        return delegate.results
    }

    private func localName(_ elementName: String) -> String {
        if let idx = elementName.lastIndex(of: ":") {
            return String(elementName[elementName.index(after: idx)...]).lowercased()
        }
        return elementName.lowercased()
    }

    func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        switch localName(elementName) {
        case "response":
            inResponse = true
            inHref = false
            hrefBuf = ""
            isCollection = false
        case "href":
            if inResponse {
                inHref = true
                hrefBuf = ""
            }
        case "collection":
            if inResponse {
                isCollection = true
            }
        default:
            break
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if inHref {
            hrefBuf += string
        }
    }

    func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        switch localName(elementName) {
        case "href":
            inHref = false
        case "response":
            guard inResponse else { return }
            inResponse = false
            let raw = hrefBuf.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !raw.isEmpty else { return }
            let pathOnly: String
            if raw.lowercased().hasPrefix("http://") || raw.lowercased().hasPrefix("https://"),
               let parsedURL = URL(string: raw) {
                pathOnly = parsedURL.path
            } else {
                pathOnly = raw
            }
            let decoded = pathOnly.removingPercentEncoding ?? pathOnly
            let trimmed = decoded.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            guard !trimmed.isEmpty, trimmed != selfTrimmedPath else { return }
            let name = trimmed.split(separator: "/").last.map(String.init) ?? ""
            guard !name.isEmpty else { return }
            let entry = (isCollection || decoded.hasSuffix("/")) ? "\(name)/" : name
            if seen.insert(entry).inserted {
                results.append(entry)
            }
        default:
            break
        }
    }
}
