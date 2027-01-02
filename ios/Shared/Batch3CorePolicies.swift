import CryptoKit
import Foundation
#if canImport(Compression)
import Compression
#endif

// MARK: - 符号页中文标点映射策略

/// 1.7.5 符号键盘中文标点策略（纯 Foundation，便于单测）
/// 开启后在中文输入模式且未开启英文标点（`ascii_punct == false`）时，
/// 将符号页高频半角标点自动映射为中文全角标点；默认关闭，不改变老用户习惯。
public enum SymbolChinesePunctuationPolicy {
    public static let mapping: [String: String] = [
        ",": "，",
        ".": "。",
        ":": "：",
        ";": "；",
        "!": "！",
        "?": "？",
        "(": "（",
        ")": "）",
        "$": "¥",
        "<": "《",
        ">": "》",
        "[": "【",
        "]": "】",
        "~": "～",
    ]

    /// 判断当前是否应当在符号页展示并输出中文标点
    public static func shouldUseChinesePunctuation(
        settingEnabled: Bool,
        isAsciiMode: Bool,
        rimeAsciiPunct: Bool
    ) -> Bool {
        settingEnabled && !isAsciiMode && !rimeAsciiPunct
    }

    /// 映射单个符号键（未启用或不在映射表内时原样返回）
    public static func mappedSymbol(_ raw: String, useChinese: Bool) -> String {
        guard useChinese else { return raw }
        return mapping[raw] ?? raw
    }

    /// 批量映射一整行符号键
    public static func mappedRow(_ row: [String], useChinese: Bool) -> [String] {
        guard useChinese else { return row }
        return row.map { mapping[$0] ?? $0 }
    }
}

// MARK: - 邮箱后缀联想策略

/// 1.7.5 邮箱后缀自动补全策略（纯 Foundation，便于单测）
public enum EmailSuffixPolicy {
    public static let defaultDomains: [String] = [
        "qq.com",
        "163.com",
        "gmail.com",
        "outlook.com",
        "icloud.com",
        "126.com",
        "foxmail.com",
        "hotmail.com",
        "sina.com",
        "aliyun.com",
        "yahoo.com",
        "live.com",
    ]

    public struct Suggestion: Equatable {
        /// 域名本体（不含 `@`，例如 `qq.com`）
        public let domain: String
        /// 候选栏展示文本（例如 `@qq.com`）
        public let displayText: String
        /// 需要替换掉光标前的字符数（覆盖 `@` 及已输入的域名前缀）
        public let replaceLength: Int
        /// 替换写入的文本（例如 `@qq.com`）
        public let replacement: String

        public init(domain: String, displayText: String, replaceLength: Int, replacement: String) {
            self.domain = domain
            self.displayText = displayText
            self.replaceLength = replaceLength
            self.replacement = replacement
        }
    }

    public struct Match: Equatable {
        /// 光标前已经打出的 `@...` 片段（包含 `@`）
        public let atFragment: String
        /// `@` 后已经输入的域名前缀（可能为空）
        public let domainPrefix: String
        public let suggestions: [Suggestion]

        public init(atFragment: String, domainPrefix: String, suggestions: [Suggestion]) {
            self.atFragment = atFragment
            self.domainPrefix = domainPrefix
            self.suggestions = suggestions
        }
    }

    /// 解析用户自定义邮箱后缀文本（支持换行、逗号、分号或空格分隔，自动去 `@`、去重并保序）
    public static func parseCustomDomains(_ rawText: String) -> [String] {
        let separators = CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: ",;，；"))
        var out: [String] = []
        var seen = Set<String>()
        for part in rawText.components(separatedBy: separators) {
            var d = part.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            while d.hasPrefix("@") { d.removeFirst() }
            while d.hasPrefix(".") { d.removeFirst() }
            while d.hasSuffix(".") { d.removeLast() }
            guard !d.isEmpty, d.contains("."), d.count <= 64 else { continue }
            let valid = d.unicodeScalars.allSatisfy { s in
                (s.value >= 97 && s.value <= 122) || (s.value >= 48 && s.value <= 57) || s.value == 46 || s.value == 45
            }
            guard valid else { continue }
            if seen.insert(d).inserted {
                out.append(d)
            }
        }
        return out
    }

    /// 合并自定义域名（优先排前）与内置常见域名
    public static func effectiveDomains(customText: String, includeDefaults: Bool = true) -> [String] {
        let custom = parseCustomDomains(customText)
        guard includeDefaults else { return custom }
        if custom.isEmpty { return defaultDomains }
        var seen = Set(custom)
        var merged = custom
        for d in defaultDomains where seen.insert(d).inserted {
            merged.append(d)
        }
        return merged
    }

    /// 检测光标前是否处于邮箱后缀输入位置（例如 `alice@` 或 `alice@gm`），返回匹配候选
    /// - Parameters:
    ///   - beforeCursor: 光标前文本（已上屏部分）
    ///   - composingRaw: 当前未上屏的拼音/英文编码（中文模式下在 `alice@` 后继续按键时传入，可为空）
    ///   - customText: 用户自定义邮箱后缀原文
    ///   - limit: 最多返回的候选条数
    public static func match(
        beforeCursor: String,
        composingRaw: String = "",
        customText: String = "",
        limit: Int = 8
    ) -> Match? {
        let combined = beforeCursor + composingRaw
        guard !combined.isEmpty else { return nil }
        // 只扫描末尾 128 个字符，避免超长输入框开销
        let tail = String(combined.suffix(128))
        guard let atIdx = tail.lastIndex(of: "@") else { return nil }

        let domainPart = String(tail[tail.index(after: atIdx)...])
        // 域名部分只允许字母、数字、点与连字符，遇空格/标点即退出
        guard domainPart.count <= 63,
              domainPart.unicodeScalars.allSatisfy(isDomainScalar) else {
            return nil
        }

        // 检查 `@` 之前是否有合法的邮箱用户名部分（至少 1 位）
        let beforeAt = tail[..<atIdx]
        var localLen = 0
        for scalar in beforeAt.unicodeScalars.reversed() {
            if isLocalScalar(scalar) {
                localLen += 1
                if localLen > 64 { break }
            } else {
                break
            }
        }
        guard localLen >= 1 else { return nil }

        // 若已经出现完整多级邮箱且前缀本身就是完整域名，则不再重复提示自身
        let domainLower = domainPart.lowercased()
        let domains = effectiveDomains(customText: customText)
        let matched: [String]
        if domainLower.isEmpty {
            matched = Array(domains.prefix(max(1, limit)))
        } else {
            matched = domains
                .filter { $0.hasPrefix(domainLower) && $0 != domainLower }
                .prefix(max(1, limit))
                .map { $0 }
        }
        guard !matched.isEmpty else { return nil }

        // 需要删除的已上屏字符数 = `@` 加上 beforeCursor 中已经落在 `@` 之后的部分（不含未上屏 composingRaw）
        let committedAfterAt: Int
        if let committedAtIdx = beforeCursor.lastIndex(of: "@") {
            let committedTail = beforeCursor[committedAtIdx...]
            // 仅当 committedTail 不含非法字符且正是同一个 `@` 时按其长度替换
            if committedTail.dropFirst().unicodeScalars.allSatisfy(isDomainScalar) {
                committedAfterAt = committedTail.count
            } else {
                committedAfterAt = 0
            }
        } else {
            committedAfterAt = 0
        }

        let atFragment = "@" + domainPart
        let suggestions = matched.map { domain in
            Suggestion(
                domain: domain,
                displayText: "@\(domain)",
                replaceLength: committedAfterAt,
                replacement: "@\(domain)"
            )
        }
        return Match(atFragment: atFragment, domainPrefix: domainPart, suggestions: suggestions)
    }

    private static func isLocalScalar(_ s: UnicodeScalar) -> Bool {
        let v = s.value
        return (v >= 65 && v <= 90)
            || (v >= 97 && v <= 122)
            || (v >= 48 && v <= 57)
            || v == 46 || v == 95 || v == 37 || v == 43 || v == 45 // . _ % + -
    }

    private static func isDomainScalar(_ s: UnicodeScalar) -> Bool {
        let v = s.value
        return (v >= 65 && v <= 90)
            || (v >= 97 && v <= 122)
            || (v >= 48 && v <= 57)
            || v == 46 || v == 45 // . -
    }
}

// MARK: - 常用语（支持多行与自由排序）

/// 单条常用语（统一命名：常用语；支持多行内容、可选短标题与自定义顺序）
public struct QuickPhraseItem: Codable, Equatable, Identifiable, Hashable {
    public let id: String
    /// 可选短标题（留空时界面默认取内容首行展示）
    public var title: String
    /// 实际插入的正文内容（支持多行 `\n`）
    public var content: String
    public var updatedAtMs: Int64

    public init(
        id: String = ClipSyncCrypto.hexLower(ClipSyncCrypto.randomBytes(8)),
        title: String = "",
        content: String,
        updatedAtMs: Int64 = ClipboardStore.nowMs()
    ) {
        self.id = id
        self.title = title
        self.content = content
        self.updatedAtMs = updatedAtMs
    }

    /// 供键盘面板和列表展示的标题（无自定义标题时取第一行非空内容）
    public var displayTitle: String {
        let cleanTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        if !cleanTitle.isEmpty { return cleanTitle }
        for line in content.split(separator: "\n", omittingEmptySubsequences: false) {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if !trimmed.isEmpty { return trimmed }
        }
        return content
    }

    /// 内容行数（用于界面提示多行常用语）
    public var lineCount: Int {
        max(1, content.split(separator: "\n", omittingEmptySubsequences: false).count)
    }

    /// 是否包含自定义短标题
    public var hasCustomTitle: Bool {
        !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
}

/// 常用语持久化存储（纯 Foundation，支持 App Group 跨进程共享、多行内容、拖拽/上移排序与 JSON 桥接导出）
public final class QuickPhraseStore {
    public static let fileName = "quick_phrases.json"
    public static let bridgeMaxBytes = 65_536

    public static let shared = QuickPhraseStore(storageDirectory: ClipboardStore.defaultStorageDirectory())

    private let lock = NSLock()
    private let storageDir: URL
    public let fileURL: URL
    private var items: [QuickPhraseItem] = []
    private var lastLoadedModDate: Date?

    public init(storageDirectory: URL) {
        self.storageDir = storageDirectory
        self.fileURL = storageDirectory.appendingPathComponent(Self.fileName)
        try? FileManager.default.createDirectory(at: storageDirectory, withIntermediateDirectories: true)
        reloadFromDiskLocked()
    }

    public func reloadIfChanged() {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked()
    }

    public func allItems() -> [QuickPhraseItem] {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked()
        return items
    }

    /// 新增一条常用语（保留内部换行；全空白拒绝写入）
    @discardableResult
    public func add(title: String = "", content: String, nowMs: Int64 = ClipboardStore.nowMs()) -> QuickPhraseItem? {
        let normalized = Self.normalizeContent(content)
        guard !normalized.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        let cleanTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked()
        let item = QuickPhraseItem(title: cleanTitle, content: normalized, updatedAtMs: nowMs)
        items.append(item)
        saveLocked()
        return item
    }

    /// 更新已有常用语（保留顺序与多行格式）
    @discardableResult
    public func update(id: String, title: String, content: String, nowMs: Int64 = ClipboardStore.nowMs()) -> Bool {
        let normalized = Self.normalizeContent(content)
        guard !normalized.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return false }
        let cleanTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked()
        guard let idx = items.firstIndex(where: { $0.id == id }) else { return false }
        items[idx].title = cleanTitle
        items[idx].content = normalized
        items[idx].updatedAtMs = nowMs
        saveLocked()
        return true
    }

    /// 删除指定常用语
    @discardableResult
    public func delete(id: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked()
        guard let idx = items.firstIndex(where: { $0.id == id }) else { return false }
        items.remove(at: idx)
        saveLocked()
        return true
    }

    /// SwiftUI `.onMove` 风格批量移动排序
    public func move(fromOffsets source: IndexSet, toOffset destination: Int) {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked()
        let validSource = source.filter { $0 >= 0 && $0 < items.count }.sorted()
        guard !validSource.isEmpty else { return }
        let moving = validSource.map { items[$0] }
        let adjustedDestination = max(0, min(items.count, destination)) - validSource.filter { $0 < destination }.count
        for idx in validSource.reversed() {
            items.remove(at: idx)
        }
        let insertAt = max(0, min(items.count, adjustedDestination))
        items.insert(contentsOf: moving, at: insertAt)
        saveLocked()
    }

    /// 上移一位（供键盘内长按快捷排序）
    @discardableResult
    public func moveUp(id: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked()
        guard let idx = items.firstIndex(where: { $0.id == id }), idx > 0 else { return false }
        items.swapAt(idx, idx - 1)
        saveLocked()
        return true
    }

    /// 移到顶部（供键盘内长按快捷排序）
    @discardableResult
    public func moveToTop(id: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked()
        guard let idx = items.firstIndex(where: { $0.id == id }), idx > 0 else { return false }
        let target = items.remove(at: idx)
        items.insert(target, at: 0)
        saveLocked()
        return true
    }

    /// 导出 JSON 文本（供备份与无 App Group 钥匙串桥接）
    public func exportJSONString() -> String? {
        lock.lock()
        defer { lock.unlock() }
        reloadIfChangedLocked()
        guard let data = try? JSONEncoder().encode(items) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    /// 从 JSON 数据整表导入（备份恢复或无 App Group 钥匙串桥接同步）
    @discardableResult
    public func importJSONData(_ data: Data) -> Bool {
        guard let decoded = try? JSONDecoder().decode([QuickPhraseItem].self, from: data) else {
            return false
        }
        let clean = decoded.filter { !$0.content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        lock.lock()
        defer { lock.unlock() }
        if items == clean { return false }
        items = clean
        saveLocked()
        return true
    }

    /// 统一换行符为 `\n`，不破坏多行排版
    public static func normalizeContent(_ raw: String) -> String {
        raw.replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
    }

    private func reloadIfChangedLocked() {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: fileURL.path),
              let mod = attrs[.modificationDate] as? Date else {
            return
        }
        if lastLoadedModDate == nil || mod > lastLoadedModDate! {
            reloadFromDiskLocked()
        }
    }

    private func reloadFromDiskLocked() {
        guard let data = try? Data(contentsOf: fileURL),
              let decoded = try? JSONDecoder().decode([QuickPhraseItem].self, from: data) else {
            return
        }
        items = decoded
        if let attrs = try? FileManager.default.attributesOfItem(atPath: fileURL.path),
           let mod = attrs[.modificationDate] as? Date {
            lastLoadedModDate = mod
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

// MARK: - 扫码配对与搬设置载荷解析

/// 扫码载荷统一识别（对齐既有 `SyncInvite` 配对码规则，并扩展 iOS 端搬设置二维码载荷）
public enum SyncQRPayload: Equatable {
    /// 配对信息（`配对码@中转地址` 或 24 位配对码，直接复用于 SyncWizardView 与 ClipSyncSettingsView）
    case syncInvite(SyncInvite.Parsed)
    /// 搬设置载荷（`ifboard-prefs-v1:<base64url>`，经 `BackupPolicy` 严格过滤，不含密钥与设备号）
    case settingsTransfer(String)

    /// 从二维码文本识别载荷类型；无法识别返回 `nil`
    public static func parse(_ raw: String) -> SyncQRPayload? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        // 1. 搬设置载荷
        if trimmed.hasPrefix(SettingsTransferPayload.prefix) {
            return SettingsTransferPayload.decode(trimmed) != nil ? .settingsTransfer(trimmed) : nil
        }

        // 2. 直接 `配对码@中转地址` 或 24 位配对码（与安卓 / Windows `SyncInvite` 100% 兼容）
        if let parsed = SyncInvite.parse(trimmed) {
            return .syncInvite(parsed)
        }

        // 3. `ifboard://pair?...` 链接形式（支持 `invite=` 或 `code=` + `relay=` 参数）
        if let comps = URLComponents(string: trimmed),
           comps.scheme?.lowercased() == "ifboard",
           let items = comps.queryItems {
            let map = Dictionary(items.compactMap { item -> (String, String)? in
                guard let v = item.value, !v.isEmpty else { return nil }
                return (item.name.lowercased(), v)
            }, uniquingKeysWith: { first, _ in first })

            if let invite = map["invite"], let parsed = SyncInvite.parse(invite) {
                return .syncInvite(parsed)
            }
            if let code = map["code"] {
                let combined = map["relay"].map { "\(code)@\($0)" } ?? code
                if let parsed = SyncInvite.parse(combined) {
                    return .syncInvite(parsed)
                }
            }
        }

        return nil
    }
}

/// 搬设置二维码 / 迁移码编解码（纯 Foundation；严格走 `BackupPolicy.filterBackupPreferences`，绝不携带设备号/密钥/令牌）
public enum SettingsTransferPayload {
    public static let prefix = "ifboard-prefs-v1:"
    /// 单个标准二维码在 M 级容错下可靠扫码的安全字符上限
    public static let maxQRCodeLength = 2200

    public enum TransferError: Error, LocalizedError {
        case emptyPreferences
        case invalidFormat
        case serializationFailed

        public var errorDescription: String? {
            switch self {
            case .emptyPreferences: return "没有可迁移的设置项。"
            case .invalidFormat: return "不是有效的 Ifboard 搬设置二维码或迁移码。"
            case .serializationFailed: return "设置打包失败。"
            }
        }
    }

    public struct EncodedResult: Equatable {
        public let payload: String
        public let keyCount: Int
        public let fitsInQRCode: Bool

        public init(payload: String, keyCount: Int, fitsInQRCode: Bool) {
            self.payload = payload
            self.keyCount = keyCount
            self.fitsInQRCode = fitsInQRCode
        }
    }

    /// 过滤敏感键与大体积桥接文本后编码为 `ifboard-prefs-v1:<base64url>`
    public static func encode(rawPrefs: [String: Any]) throws -> EncodedResult {
        var filtered = BackupPolicy.filterBackupPreferences(rawPrefs)
        // 迁移码不携带大容量文本桥接字段（常用语/补全词条走完整备份包，确保二维码密度可扫）
        filtered.removeValue(forKey: "ifboard.kb.personal_completions_text")
        filtered.removeValue(forKey: "ifboard.kb.quick_phrases_json")
        guard !filtered.isEmpty else { throw TransferError.emptyPreferences }
        guard JSONSerialization.isValidJSONObject(filtered),
              let jsonData = try? JSONSerialization.data(withJSONObject: filtered, options: [.sortedKeys]) else {
            throw TransferError.serializationFailed
        }

        let bodyData: Data
        let modeTag: UInt8
        if let compressed = compressZlib(jsonData), compressed.count < jsonData.count {
            bodyData = compressed
            modeTag = 1 // zlib
        } else {
            bodyData = jsonData
            modeTag = 0 // raw JSON
        }

        var framed = Data(capacity: 1 + bodyData.count)
        framed.append(modeTag)
        framed.append(bodyData)
        let payload = prefix + base64URLEncode(framed)
        return EncodedResult(
            payload: payload,
            keyCount: filtered.count,
            fitsInQRCode: payload.count <= maxQRCodeLength
        )
    }

    /// 解码迁移码并通过 `BackupPolicy` 二次过滤敏感键
    public static func decode(_ raw: String) -> [String: Any]? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix(prefix) else { return nil }
        let encoded = String(trimmed.dropFirst(prefix.count))
        guard let framed = base64URLDecode(encoded), framed.count >= 2 else { return nil }
        let modeTag = framed[framed.startIndex]
        let body = Data(framed.dropFirst())
        let jsonData: Data
        switch modeTag {
        case 0:
            jsonData = body
        case 1:
            guard let decompressed = decompressZlib(body) else { return nil }
            jsonData = decompressed
        default:
            return nil
        }
        guard let obj = try? JSONSerialization.jsonObject(with: jsonData, options: []) as? [String: Any] else {
            return nil
        }
        return BackupPolicy.filterBackupPreferences(obj)
    }

    private static func base64URLEncode(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private static func base64URLDecode(_ s: String) -> Data? {
        var b64 = s
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let rem = b64.count % 4
        if rem > 0 {
            b64.append(String(repeating: "=", count: 4 - rem))
        }
        return Data(base64Encoded: b64)
    }

    private static func compressZlib(_ data: Data) -> Data? {
        #if canImport(Compression)
        guard !data.isEmpty else { return nil }
        let dstCapacity = max(256, data.count + 64)
        var dst = [UInt8](repeating: 0, count: dstCapacity)
        let written = data.withUnsafeBytes { rawBuf -> Int in
            guard let base = rawBuf.bindMemory(to: UInt8.self).baseAddress else { return 0 }
            return compression_encode_buffer(&dst, dstCapacity, base, data.count, nil, COMPRESSION_ZLIB)
        }
        guard written > 0 else { return nil }
        return Data(dst.prefix(written))
        #else
        return nil
        #endif
    }

    private static func decompressZlib(_ data: Data) -> Data? {
        #if canImport(Compression)
        guard !data.isEmpty else { return nil }
        var dstCapacity = max(4096, data.count * 6)
        let maxCapacity = 256 * 1024
        while dstCapacity <= maxCapacity {
            var dst = [UInt8](repeating: 0, count: dstCapacity)
            let written = data.withUnsafeBytes { rawBuf -> Int in
                guard let base = rawBuf.bindMemory(to: UInt8.self).baseAddress else { return 0 }
                return compression_decode_buffer(&dst, dstCapacity, base, data.count, nil, COMPRESSION_ZLIB)
            }
            if written > 0 && written < dstCapacity {
                return Data(dst.prefix(written))
            }
            dstCapacity *= 2
        }
        return nil
        #else
        return nil
        #endif
    }
}

// MARK: - 备份加密封包（PBKDF2-HMAC-SHA256 + AES-256-GCM，纯 CryptoKit）

/// 备份加密封包：
/// 格式 = `"IFBB1"`(5) || `salt`(16) || `iterationsBE`(4) || `nonce`(12) || `ciphertext` || `tag`(16)
/// AAD = `"IFBB1"` || `salt` || `iterationsBE`
/// - 纯 `CryptoKit` 实现（无第三方依赖、无 CommonCrypto 桥接问题），解密失败时绝不触碰本地磁盘文件。
public enum EncryptedBackupEnvelope {
    public static let magic = Data("IFBB1".utf8)
    public static let fileExtension = "ifbbackup"
    public static let defaultIterations: UInt32 = 100_000
    public static let minIterations: UInt32 = 10_000
    public static let maxIterations: UInt32 = 1_000_000
    private static let saltLen = 16
    private static let nonceLen = 12
    private static let tagLen = 16
    private static let headerLen = 5 + 16 + 4 // magic + salt + iterationsBE

    public enum EnvelopeError: Error, LocalizedError, Equatable {
        case emptyPassword
        case invalidFormat
        case wrongPasswordOrCorrupt

        public var errorDescription: String? {
            switch self {
            case .emptyPassword: return "请输入备份密码。"
            case .invalidFormat: return "加密备份格式无效或版本不受支持。"
            case .wrongPasswordOrCorrupt: return "备份密码错误，或备份文件已损坏。"
            }
        }
    }

    /// 检测数据是否为 Ifboard 加密备份封包
    public static func isEncrypted(_ data: Data) -> Bool {
        data.count >= headerLen + nonceLen + tagLen && data.prefix(magic.count) == magic
    }

    /// RFC 2898 PBKDF2-HMAC-SHA256（纯 CryptoKit，32 字节密钥输出）
    public static func pbkdf2SHA256(password: Data, salt: Data, iterations: Int, keyLength: Int = 32) -> Data {
        precondition(iterations > 0 && keyLength > 0)
        let prfKey = SymmetricKey(data: password)
        let hashLen = 32
        let blockCount = (keyLength + hashLen - 1) / hashLen
        var derived = Data(capacity: blockCount * hashLen)

        for blockIndex in 1...blockCount {
            var blockBytes = UInt32(blockIndex).bigEndian
            var saltAndBlock = Data(capacity: salt.count + 4)
            saltAndBlock.append(salt)
            withUnsafeBytes(of: &blockBytes) { saltAndBlock.append(contentsOf: $0) }

            var u = [UInt8](HMAC<SHA256>.authenticationCode(for: saltAndBlock, using: prfKey))
            var t = u
            if iterations > 1 {
                for _ in 2...iterations {
                    u = [UInt8](HMAC<SHA256>.authenticationCode(for: u, using: prfKey))
                    for j in 0..<hashLen {
                        t[j] ^= u[j]
                    }
                }
            }
            derived.append(contentsOf: t)
        }
        return Data(derived.prefix(keyLength))
    }

    /// 加密明文 ZIP 备份字节
    public static func encrypt(
        plainData: Data,
        password: String,
        iterations: UInt32 = defaultIterations
    ) throws -> Data {
        guard !password.isEmpty else { throw EnvelopeError.emptyPassword }
        let clampedIter = min(maxIterations, max(minIterations, iterations))
        let salt = ClipSyncCrypto.randomBytes(saltLen)
        let nonceData = ClipSyncCrypto.randomBytes(nonceLen)
        var iterBE = clampedIter.bigEndian
        var header = Data(capacity: headerLen)
        header.append(magic)
        header.append(salt)
        withUnsafeBytes(of: &iterBE) { header.append(contentsOf: $0) }

        let keyData = pbkdf2SHA256(password: Data(password.utf8), salt: salt, iterations: Int(clampedIter))
        let nonce = try AES.GCM.Nonce(data: nonceData)
        let box = try AES.GCM.seal(plainData, using: SymmetricKey(data: keyData), nonce: nonce, authenticating: header)

        var out = Data(capacity: header.count + nonceLen + box.ciphertext.count + box.tag.count)
        out.append(header)
        out.append(nonceData)
        out.append(box.ciphertext)
        out.append(box.tag)
        return out
    }

    /// 使用密码解密加密备份封包；密码错误或被篡改抛出 `.wrongPasswordOrCorrupt`
    public static func decrypt(encryptedData: Data, password: String) throws -> Data {
        guard !password.isEmpty else { throw EnvelopeError.emptyPassword }
        guard isEncrypted(encryptedData) else { throw EnvelopeError.invalidFormat }

        let bytes = [UInt8](encryptedData)
        let salt = Data(bytes[5..<21])
        let iterations = (UInt32(bytes[21]) << 24)
            | (UInt32(bytes[22]) << 16)
            | (UInt32(bytes[23]) << 8)
            | UInt32(bytes[24])
        guard iterations >= minIterations, iterations <= maxIterations else {
            throw EnvelopeError.invalidFormat
        }

        let header = Data(bytes[0..<headerLen])
        let nonceData = Data(bytes[headerLen..<(headerLen + nonceLen)])
        let cipherStart = headerLen + nonceLen
        let tagStart = bytes.count - tagLen
        guard tagStart >= cipherStart else { throw EnvelopeError.invalidFormat }

        let ciphertext = Data(bytes[cipherStart..<tagStart])
        let tag = Data(bytes[tagStart..<bytes.count])
        let keyData = pbkdf2SHA256(password: Data(password.utf8), salt: salt, iterations: Int(iterations))

        do {
            let nonce = try AES.GCM.Nonce(data: nonceData)
            let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: ciphertext, tag: tag)
            return try AES.GCM.open(box, using: SymmetricKey(data: keyData), authenticating: header)
        } catch {
            throw EnvelopeError.wrongPasswordOrCorrupt
        }
    }
}
