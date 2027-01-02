import CryptoKit
import Foundation

/// 外语词典按需下载、SHA-256 校验、本地清洗、后台按需加载与忽略变音前缀补全
/// （纯 Foundation + CryptoKit，词频来源、commit、大小、SHA-256 与清洗规则严格对齐安卓 `LanguagePacks.kt`）。
///
/// 词频来源：hermitdave/FrequencyWords（OpenSubtitles 2018，CC-BY-SA-4.0）。
/// 不随包内置小语种词典；主 App 按需下载到 App Group 共享目录，键盘按当前语言加载并及时释放非活跃词典。
/// 若设备未启用 App Group（如免费账号自签），明确提示限制并回落到无词典模式（不影响打字与布局切换）。
public final class LanguageDictManager {
    public static let shared = LanguageDictManager()

    public static let sourceNotice = "词频来源：hermitdave/FrequencyWords（OpenSubtitles 2018，CC-BY-SA-4.0）"
    public static let commitHash = "525f9b560de45753a5ea01069454e72e9aa541c6"

    public struct Pack: Identifiable, Equatable {
        public var id: String { dictCode }
        public let dictCode: String
        public let size: Int64
        public let sha256: String
        public let script: KeyboardScript

        public var fileName: String { "\(dictCode)_50k.txt" }
        public var primaryURL: String {
            "https://raw.githubusercontent.com/hermitdave/FrequencyWords/\(LanguageDictManager.commitHash)/content/2018/\(dictCode)/\(fileName)"
        }
        public var fallbackURL: String {
            "https://cdn.jsdelivr.net/gh/hermitdave/FrequencyWords@\(LanguageDictManager.commitHash)/content/2018/\(dictCode)/\(fileName)"
        }
        /// 额外备用镜像（Fastly / Gcore jsDelivr 节点；所有源下载后均按固定字节数与 SHA-256 严格校验）
        public var mirrorURLs: [String] {
            [
                "https://fastly.jsdelivr.net/gh/hermitdave/FrequencyWords@\(LanguageDictManager.commitHash)/content/2018/\(dictCode)/\(fileName)",
                "https://gcore.jsdelivr.net/gh/hermitdave/FrequencyWords@\(LanguageDictManager.commitHash)/content/2018/\(dictCode)/\(fileName)",
            ]
        }
        public var urls: [String] { [primaryURL, fallbackURL] + mirrorURLs }

        public init(dictCode: String, size: Int64, sha256: String, script: KeyboardScript) {
            self.dictCode = dictCode
            self.size = size
            self.sha256 = sha256
            self.script = script
        }
    }

    public static let packs: [String: Pack] = Dictionary(uniqueKeysWithValues: [
        Pack(dictCode: "hu", size: 698_652, sha256: "b765780a1277c3b1e326205c972b1ea1631732ec54ab489d13d21618ceab4fec", script: .latin),
        Pack(dictCode: "de", size: 662_497, sha256: "d9e50546fd7e8b6fe6542a2b33c51d1331092b2a3916ec09f80d97856068705b", script: .latin),
        Pack(dictCode: "fr", size: 653_452, sha256: "f81f7c570b6433764da99aa30f4dfb08d81c5926301377b709af23a13b1f9596", script: .latin),
        Pack(dictCode: "es", size: 658_626, sha256: "dcff3ad4316192f4dc4ff7d26e637c6ff314ef1ca0f3f720c5649018a71056c0", script: .latin),
        Pack(dictCode: "pt", size: 652_361, sha256: "f97704382f97273ff59488b1885e7ac90d20f81fd92e5fbad3e3ce43633f495c", script: .latin),
        Pack(dictCode: "it", size: 653_205, sha256: "bb96cdcb56d28342c1e909db6b2525448b7767136b7e86a2ccc649a1be66fc19", script: .latin),
        Pack(dictCode: "nl", size: 650_762, sha256: "099bd0c27b514d54284360ad9ce2b4ef7b6903b22e848b67ab10f6aa2adb4baa", script: .latin),
        Pack(dictCode: "pl", size: 676_499, sha256: "50bf8d30d1ed4f5cedceb3e40e74d793ec6bec0f16d9f3dd0a2c9e313402e10f", script: .latin),
        Pack(dictCode: "cs", size: 656_472, sha256: "1fb0576ef07cf5a543789d394cde1168573fc9e7adf427fd143249fd5547458d", script: .latin),
        Pack(dictCode: "sk", size: 619_553, sha256: "10eddbcd086ff26a814a140e1d5b20a1ba0ee8b0870be1a9a09268ba7aeaa094", script: .latin),
        Pack(dictCode: "ro", size: 654_282, sha256: "af4d7d1fc980ee7f988a5114dd34478dd5c7abd1e66a45c25a5da330f06faba5", script: .latin),
        Pack(dictCode: "sv", size: 623_913, sha256: "566d0614a54f3c243bca4097c9bb824d46275abff31582157e73c166b7089500", script: .latin),
        Pack(dictCode: "no", size: 601_916, sha256: "d5808d8ec04603b765c09c06a03f0273ccf36bb35a3902287e56b7e7d872ca92", script: .latin),
        Pack(dictCode: "da", size: 616_396, sha256: "6a83e4deb5e38d873b1ccfb4be4fb25903878c07c8522af708027ac8b540c6b1", script: .latin),
        Pack(dictCode: "fi", size: 691_168, sha256: "8bc1d43dd54ea0c4432b1f6ae497759a332e984224819cf8a4f2337681c803b4", script: .latin),
        Pack(dictCode: "tr", size: 711_935, sha256: "480192844e7fdfe9591bbf0b9cfbb96ed5751cfbba7024fd45d8cb7508e07d5c", script: .latin),
        Pack(dictCode: "ru", size: 998_861, sha256: "6095f507cc167488ec66ada5a85ac50433503a08ad24a07c6eabdf54352c4e7f", script: .cyrillic),
        Pack(dictCode: "uk", size: 887_259, sha256: "881686fe66a168b79f6a9ee2f6cbbf944cfb12bfb7040913ef535cb29bd86ec9", script: .cyrillic),
        Pack(dictCode: "bg", size: 1_004_107, sha256: "b0faf13173216e0006ba548d57a621ae1df0fb3e888738df1b9ec09d210903c9", script: .cyrillic),
        Pack(dictCode: "el", size: 1_018_575, sha256: "7ec8f6de52c38f36a04add5d1613b116aed576e10c5e3b40d0001e8572de978c", script: .greek),
        Pack(dictCode: "hr", size: 630_560, sha256: "725f57e0bd122f46d8e358c3542a4e1d126e468075c5e4d6644fd0d21c47bbc3", script: .latin),
        Pack(dictCode: "sl", size: 619_289, sha256: "00d9dc7a50726e99ab4d5bb50ce8087ce709a1416afad65a9dec0821c03ba442", script: .latin),
        Pack(dictCode: "et", size: 622_378, sha256: "ede602b6d0569606692e91bdf8fd5fe66cf281547d21640d92b2ed2ef73c4270", script: .latin),
        Pack(dictCode: "lv", size: 584_732, sha256: "22ed7023c0d49d1a79a1ff81ccaec8aeca224cb75f49b43bfb8f89b162f93ad0", script: .latin),
        Pack(dictCode: "lt", size: 610_944, sha256: "e953d15442ceb0a2eefd2910ca1e01e1bbf5cb261dc8ac905c918c8ae3edfe31", script: .latin),
        Pack(dictCode: "id", size: 588_873, sha256: "f2eea0da9735b7040efbfa813f5f875ec931de5a0ec70a6f28213ea60a87bb38", script: .latin),
        Pack(dictCode: "vi", size: 487_058, sha256: "3f5b112e4324136c2ba82d3151038607e3dd1dfa0911c226929d7544cc11adf3", script: .latin),
    ].map { ($0.dictCode, $0) })

    public enum DictError: Error, LocalizedError {
        case unknownPack
        case appGroupUnavailable
        case sizeMismatch
        case checksumMismatch
        case downloadFailed(String)

        public var errorDescription: String? {
            switch self {
            case .unknownPack: return "未找到对应的语言词典"
            case .appGroupUnavailable: return "当前签名未启用 App Group（共享空间），主 App 下载的词典无法传给键盘扩展，已回落为无词典模式"
            case .sizeMismatch: return "词典文件大小校验不符，请重试"
            case .checksumMismatch: return "词典 SHA-256 校验失败，请重试"
            case .downloadFailed(let msg): return "词典下载失败：\(msg)"
            }
        }
    }

    public struct DictEntry: Equatable {
        public let folded: String
        public let word: String
        public let freq: Int64
    }

    public final class LoadedDict {
        public let dictCode: String
        public let buckets2: [String: [DictEntry]]
        public let buckets1: [Character: [DictEntry]]

        public init(dictCode: String, buckets2: [String: [DictEntry]], buckets1: [Character: [DictEntry]]) {
            self.dictCode = dictCode
            self.buckets2 = buckets2
            self.buckets1 = buckets1
        }
    }

    private let lock = NSLock()
    private let loaderQueue = DispatchQueue(label: "io.github.wlaina.ifboard.langdict", qos: .utility)
    private var loadedDicts: [String: LoadedDict] = [:]
    private var loadingCodes: Set<String> = []
    private var desiredDictCode: String?

    public init() {}

    public static func formatSize(_ bytes: Int64) -> String {
        if bytes >= 1024 * 1024 {
            return String(format: "%.1f MB", Double(bytes) / (1024.0 * 1024.0))
        }
        if bytes >= 1024 {
            return "\((bytes + 512) / 1024) KB"
        }
        return "\(bytes) B"
    }

    public static func dictFileURL(dictCode: String, in directory: URL) -> URL {
        directory.appendingPathComponent("\(dictCode).tsv")
    }

    public static func isInstalled(dictCode: String, in directory: URL?) -> Bool {
        guard let directory else { return false }
        let url = dictFileURL(dictCode: dictCode, in: directory)
        let size = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value ?? 0
        return size > 0
    }

    public static func installedSize(dictCode: String, in directory: URL?) -> Int64 {
        guard let directory else { return 0 }
        let url = dictFileURL(dictCode: dictCode, in: directory)
        return (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value ?? 0
    }

    /// 折叠变音符并转小写（对齐安卓 `LanguagePacks.foldDiacritics`：打 `szo` 命中 `szó`，打 `uber` 命中 `über`）
    public static func foldDiacritics(_ text: String) -> String {
        guard !text.isEmpty else { return "" }
        var pre = ""
        pre.reserveCapacity(text.count)
        for ch in text {
            switch ch {
            case "ł", "Ł": pre.append("l")
            case "ø", "Ø": pre.append("o")
            case "đ", "Đ", "ð", "Ð": pre.append("d")
            case "ß", "ẞ": pre.append("ss")
            case "ı", "İ": pre.append("i")
            case "œ", "Œ": pre.append("oe")
            case "æ", "Æ": pre.append("ae")
            case "þ", "Þ": pre.append("th")
            case "ĳ", "Ĳ": pre.append("ij")
            case "ё", "Ё": pre.append("е")
            case "ѝ", "Ѝ": pre.append("и")
            default: pre.append(ch)
            }
        }
        let nfd = pre.decomposedStringWithCanonicalMapping
        var out = ""
        out.reserveCapacity(nfd.count)
        for scalar in nfd.unicodeScalars {
            let cat = scalar.properties.generalCategory
            if cat == .nonspacingMark || cat == .spacingMark { continue }
            out.append(contentsOf: String(scalar).lowercased())
        }
        return out
    }

    /// 校验单个候选词是否属于目标脚本且干净（对齐安卓 `LanguagePacks.isCleanWord`）
    public static func isCleanWord(_ word: String, script: KeyboardScript) -> Bool {
        let chars = Array(word)
        guard chars.count >= 2 && chars.count <= 32 else { return false }
        guard isScriptLetter(chars[0], script: script),
              isScriptLetter(chars[chars.count - 1], script: script) else {
            return false
        }
        var letterCount = 0
        var prevSep = false
        for ch in chars {
            if isScriptLetter(ch, script: script) {
                letterCount += 1
                prevSep = false
            } else if (ch == "'" || ch == "-") && !prevSep {
                prevSep = true
            } else {
                return false
            }
        }
        guard letterCount >= 2 else { return false }
        var run = 1
        for i in 1..<chars.count {
            if chars[i] == chars[i - 1] {
                run += 1
                if run >= 4 { return false }
            } else {
                run = 1
            }
        }
        return true
    }

    private static func isScriptLetter(_ ch: Character, script: KeyboardScript) -> Bool {
        guard ch.isLetter else { return false }
        for s in ch.unicodeScalars {
            let cat = s.properties.generalCategory
            if cat == .nonspacingMark || cat == .spacingMark { continue }
            let v = s.value
            switch script {
            case .latin:
                let ok = (v >= 0x0041 && v <= 0x007A)
                    || (v >= 0x00C0 && v <= 0x024F)
                    || (v >= 0x1E00 && v <= 0x1EFF)
                if !ok { return false }
            case .cyrillic:
                let ok = (v >= 0x0400 && v <= 0x052F)
                if !ok { return false }
            case .greek:
                let ok = (v >= 0x0370 && v <= 0x03FF) || (v >= 0x1F00 && v <= 0x1FFF)
                if !ok { return false }
            }
        }
        return true
    }

    /// 清洗 FrequencyWords `{word} {count}` 原始文本为 `{word}\t{count}` TSV
    public static func cleanFrequencyText(_ rawText: String, script: KeyboardScript, maxWords: Int = 45_000) -> String {
        var raw: [(word: String, freq: Int64)] = []
        raw.reserveCapacity(16_000)
        for line in rawText.components(separatedBy: .newlines) {
            let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            guard let sepIdx = trimmed.lastIndex(of: " ") ?? trimmed.lastIndex(of: "\t"),
                  sepIdx > trimmed.startIndex else { continue }
            let word = String(trimmed[..<sepIdx]).trimmingCharacters(in: .whitespaces)
            let freqStr = String(trimmed[trimmed.index(after: sepIdx)...]).trimmingCharacters(in: .whitespaces)
            guard let freq = Int64(freqStr), freq > 0, isCleanWord(word, script: script) else { continue }
            raw.append((word, freq))
        }
        guard !raw.isEmpty else { return "" }
        let topFreq = raw.map(\.freq).max() ?? 0
        let minFreq: Int64 = topFreq >= 1_000_000 ? 5 : (topFreq >= 200_000 ? 3 : 2)

        var merged: [String: (word: String, freq: Int64)] = [:]
        merged.reserveCapacity(raw.count)
        for item in raw where item.freq >= minFreq {
            let key = item.word.lowercased()
            if let prev = merged[key] {
                let keep = item.freq > prev.freq ? item.word : prev.word
                merged[key] = (keep, prev.freq + item.freq)
            } else {
                merged[key] = (item.word, item.freq)
            }
        }
        let sorted = merged.values.sorted { $0.freq > $1.freq }.prefix(maxWords)
        var out = ""
        out.reserveCapacity(sorted.count * 16)
        for item in sorted {
            out += "\(item.word)\t\(item.freq)\n"
        }
        return out
    }

    public static func parseCleanedTsv(dictCode: String, text: String) -> LoadedDict {
        var b2: [String: [DictEntry]] = [:]
        var b1: [Character: [DictEntry]] = [:]
        let lines = text.split(omittingEmptySubsequences: true, whereSeparator: \.isNewline)
        var idx = 0
        while idx < lines.count {
            let batchEnd = min(idx + 512, lines.count)
            #if canImport(ObjectiveC)
            autoreleasepool {
                for i in idx..<batchEnd {
                    let line = lines[i]
                    guard let tab = line.firstIndex(of: "\t"), tab > line.startIndex else { continue }
                    let word = String(line[..<tab])
                    guard let freq = Int64(line[line.index(after: tab)...]) else { continue }
                    let folded = foldDiacritics(word)
                    guard let first = folded.first else { continue }
                    let entry = DictEntry(folded: folded, word: word, freq: freq)
                    if (b1[first]?.count ?? 0) < 20 {
                        b1[first, default: []].append(entry)
                    }
                    if folded.count >= 2 {
                        let p2 = String(folded.prefix(2))
                        b2[p2, default: []].append(entry)
                    }
                }
            }
            #else
            for i in idx..<batchEnd {
                let line = lines[i]
                guard let tab = line.firstIndex(of: "\t"), tab > line.startIndex else { continue }
                let word = String(line[..<tab])
                guard let freq = Int64(line[line.index(after: tab)...]) else { continue }
                let folded = foldDiacritics(word)
                guard let first = folded.first else { continue }
                let entry = DictEntry(folded: folded, word: word, freq: freq)
                if (b1[first]?.count ?? 0) < 20 {
                    b1[first, default: []].append(entry)
                }
                if folded.count >= 2 {
                    let p2 = String(folded.prefix(2))
                    b2[p2, default: []].append(entry)
                }
            }
            #endif
            idx = batchEnd
        }
        return LoadedDict(dictCode: dictCode, buckets2: b2, buckets1: b1)
    }

    /// 忽略变音符前缀补全（精确折叠匹配优先，再合并学词，再按词频补全，跟随用户输入大小写）
    public static func completeFromDict(
        dict: LoadedDict?,
        prefix: String,
        limit: Int = 5,
        locale: Locale = Locale(identifier: "en_US"),
        learnedWords: [String] = []
    ) -> [String] {
        guard !prefix.isEmpty, limit > 0 else { return [] }
        let foldedPrefix = foldDiacritics(prefix)
        guard !foldedPrefix.isEmpty else { return [] }

        let lettersOnly = prefix.filter(\.isLetter)
        let allUpper = lettersOnly.count >= 2 && lettersOnly.allSatisfy(\.isUppercase)
        let firstUpper = !allUpper && (prefix.first?.isUppercase ?? false)

        func applyCase(_ w: String) -> String {
            if allUpper { return w.uppercased(with: locale) }
            if firstUpper, let first = w.first {
                return KeyboardCatalog.uppercaseChar(String(first), locale: locale) + w.dropFirst()
            }
            return w
        }

        var out: [String] = []
        var seen = Set<String>()

        func emit(_ w: String) -> Bool {
            let formatted = applyCase(w)
            let key = formatted.lowercased(with: locale)
            if seen.insert(key).inserted {
                out.append(formatted)
                return out.count >= limit
            }
            return false
        }

        let pool: [DictEntry]
        if let dict {
            if foldedPrefix.count == 1, let first = foldedPrefix.first {
                pool = dict.buckets1[first] ?? []
            } else {
                pool = dict.buckets2[String(foldedPrefix.prefix(2))] ?? []
            }
        } else {
            pool = []
        }

        for e in pool where e.folded == foldedPrefix {
            if emit(e.word) { return out }
        }
        for lw in learnedWords where foldDiacritics(lw).hasPrefix(foldedPrefix) {
            if emit(lw) { return out }
        }
        for e in pool where e.folded.count > foldedPrefix.count && e.folded.hasPrefix(foldedPrefix) {
            if emit(e.word) { return out }
        }
        return out
    }

    // MARK: - 下载与磁盘管理（仅在 App Group 可用时保存给键盘共享）

    public func downloadAndInstall(
        dictCode: String,
        into directory: URL?,
        onProgress: ((Double) -> Void)? = nil
    ) async throws {
        guard let directory else {
            throw DictError.appGroupUnavailable
        }
        guard let pack = Self.packs[dictCode] else {
            throw DictError.unknownPack
        }

        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 20
        cfg.timeoutIntervalForResource = 60
        let session = URLSession(configuration: cfg)
        defer { session.invalidateAndCancel() }

        var lastError: Error?
        var downloadedData: Data?

        for url in DictionaryMirrorPolicy.sanitizedHTTPSURLs(pack.urls) {
            do {
                let (data, resp) = try await session.data(from: url)
                let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                guard (200...299).contains(code) else {
                    lastError = DictError.downloadFailed("HTTP \(code)")
                    continue
                }
                switch DictionaryMirrorPolicy.verify(data: data, expectedSize: pack.size, expectedSha256: pack.sha256) {
                case .valid:
                    break
                case .sizeMismatch:
                    lastError = DictError.sizeMismatch
                    continue
                case .sha256Mismatch:
                    lastError = DictError.checksumMismatch
                    continue
                }
                downloadedData = data
                onProgress?(0.85)
                break
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                lastError = error
            }
        }

        guard let rawData = downloadedData, let rawText = String(data: rawData, encoding: .utf8) else {
            throw lastError ?? DictError.downloadFailed("所有下载源均不可用")
        }

        let cleaned = Self.cleanFrequencyText(rawText, script: pack.script)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let targetURL = Self.dictFileURL(dictCode: dictCode, in: directory)
        try RimeSettingsSync.writeAtomically(data: Data(cleaned.utf8), to: targetURL)
        release(dictCode)
        onProgress?(1.0)
    }

    public func deleteInstalled(dictCode: String, in directory: URL?) {
        release(dictCode)
        guard let directory else { return }
        let targetURL = Self.dictFileURL(dictCode: dictCode, in: directory)
        try? FileManager.default.removeItem(at: targetURL)
    }

    // MARK: - 键盘扩展内存按需加载与释放

    public func prepareDict(dictCode: String, in directory: URL?) {
        releaseExcept(dictCode)
        guard let directory else { return }
        lock.lock()
        desiredDictCode = dictCode
        let already = loadedDicts[dictCode] != nil || loadingCodes.contains(dictCode)
        if !already {
            loadingCodes.insert(dictCode)
        }
        lock.unlock()
        guard !already else { return }

        let fileURL = Self.dictFileURL(dictCode: dictCode, in: directory)
        loaderQueue.async { [weak self] in
            defer {
                self?.lock.lock()
                self?.loadingCodes.remove(dictCode)
                self?.lock.unlock()
            }
            guard let text = try? String(contentsOf: fileURL, encoding: .utf8), !text.isEmpty else {
                return
            }
            let parsed = Self.parseCleanedTsv(dictCode: dictCode, text: text)
            self?.lock.lock()
            if self?.desiredDictCode == dictCode {
                self?.loadedDicts[dictCode] = parsed
            }
            self?.lock.unlock()
        }
    }

    /// 是否有离线内置基础词典（西班牙语提供轻量离线核心词典，未下载 50k 包或无 App Group 时自动兜底）
    public static func hasBuiltInFallback(dictCode: String) -> Bool {
        dictCode.lowercased() == SpanishDictionaryCore.dictCode
    }

    /// 获取当前可用的词典实例：优先返回已加载的按需下载 50k 词典；西班牙语未加载时回落到内置核心词典
    public func effectiveLoadedDict(for dictCode: String) -> LoadedDict? {
        lock.lock()
        let dict = loadedDicts[dictCode]
        lock.unlock()
        if let dict { return dict }
        if Self.hasBuiltInFallback(dictCode: dictCode) {
            return SpanishDictionaryCore.builtInDict
        }
        return nil
    }

    /// 检查给定词是否属于目标语言的已知词条（已加载 50k 词典 + 西班牙语内置词典）
    public func containsKnownWord(_ word: String, dictCode: String) -> Bool {
        if dictCode.lowercased() == SpanishDictionaryCore.dictCode {
            lock.lock()
            let installed = loadedDicts[dictCode]
            lock.unlock()
            return SpanishDictionaryCore.isKnownWord(word, installedDict: installed)
        }
        guard let dict = effectiveLoadedDict(for: dictCode) else { return false }
        let folded = Self.foldDiacritics(word)
        guard !folded.isEmpty else { return false }
        let pool: [DictEntry]
        if folded.count == 1, let first = folded.first {
            pool = dict.buckets1[first] ?? []
        } else {
            pool = dict.buckets2[String(folded.prefix(2))] ?? []
        }
        let lower = word.lowercased()
        return pool.contains { $0.word.lowercased() == lower }
    }

    public func complete(
        dictCode: String,
        prefix: String,
        limit: Int = 5,
        locale: Locale = Locale(identifier: "en_US"),
        learnedWords: [String] = []
    ) -> [String] {
        let dict = effectiveLoadedDict(for: dictCode)
        return Self.completeFromDict(dict: dict, prefix: prefix, limit: limit, locale: locale, learnedWords: learnedWords)
    }

    public func release(_ dictCode: String) {
        lock.lock()
        if desiredDictCode == dictCode {
            desiredDictCode = nil
        }
        loadedDicts.removeValue(forKey: dictCode)
        lock.unlock()
    }

    public func releaseExcept(_ keepDictCode: String?) {
        lock.lock()
        desiredDictCode = keepDictCode
        for key in Array(loadedDicts.keys) where key != keepDictCode {
            loadedDicts.removeValue(forKey: key)
        }
        lock.unlock()
    }

    /// 供单元测试注入内存词典
    public func putLoadedForTest(_ dict: LoadedDict) {
        lock.lock()
        loadedDicts[dict.dictCode] = dict
        lock.unlock()
    }
}
