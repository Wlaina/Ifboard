import Foundation

/// 英文与字母数字词自学习 + 个人补全词条 + 学词屏蔽表（纯 Foundation，与安卓 `WordLearner.kt` 规则一致）：
/// - 本地学到的词：`ifb_learn_en.txt`（`词\t次数\t时间戳`）
/// - 个人补全词条：`ifb_completions.txt`（每行一条，或 `缩写\t内容` / `缩写 = 内容`）
/// - 学词屏蔽表：`ifb_learn_block.txt`（每行一个词，不区分大小写）
/// - 其他设备学到的词：`sync/<设备>/ifb_learn.userdb.txt`
public final class WordLearner {
    public static let shared = WordLearner()

    public static let learnFile = "ifb_learn_en.txt"
    public static let manualFile = "ifb_completions.txt"
    public static let blockFile = "ifb_learn_block.txt"

    public static let minShow = 2
    public static let minPrefix = 2
    public static let minPrefixManual = 4
    public static let caseWeight = 4
    private static let maxWords = 3000
    private static let trimHysteresis = 200
    private static let maxRemoteWords = 10_000
    private static let reloadCooldownSec: TimeInterval = 30.0

    public static let manualHeader =
        "# Ifboard 个人补全词条（手机与电脑共用，随设置同步）\n" +
        "# 每行一条，打到前 4 个字符就会出现在候选里（支持字母与数字，例如 abc123 或邮箱）。\n" +
        "# 也可以写「缩写 = 内容」（或用 Tab 隔开），打出缩写就提示内容，例如：\n" +
        "# mail = someone@example.com\n"

    public static let blockHeader =
        "# Ifboard 已屏蔽的自学习词（手机与电脑共用，随设置同步）\n" +
        "# 每行一个词（不区分大小写），列入后不再补全，也不会再重新学习。\n"

    public struct LearnedWord: Equatable, Identifiable {
        public var id: String { word.lowercased() }
        public let word: String
        public let count: Int
        public let fromLocal: Bool
        public let fromSync: Bool

        public init(word: String, count: Int, fromLocal: Bool, fromSync: Bool) {
            self.word = word
            self.count = count
            self.fromLocal = fromLocal
            self.fromSync = fromSync
        }
    }

    public struct ManualEntry: Equatable {
        public let trigger: String
        public let value: String
        public let isAlias: Bool

        public init(trigger: String, value: String, isAlias: Bool) {
            self.trigger = trigger
            self.value = value
            self.isAlias = isAlias
        }
    }

    private struct LocalEntry {
        var word: String
        var count: Int
        var lastMs: Int64
    }

    private struct CandidateEntry {
        let key: String
        let word: String
        let count: Int
    }

    private let lock = NSLock()
    private let manualEditLock = NSLock()
    private let ioQueue = DispatchQueue(label: "io.github.wlaina.ifboard.wordlearner", qos: .utility)

    private var rimeDir: URL?
    private var loaded = false
    private var manualLoaded = false
    private var local: [String: LocalEntry] = [:]
    private var remote: [String: (word: String, count: Int)] = [:]
    private var manual: [ManualEntry] = []
    private var blocked: Set<String> = []
    private var prefixBuckets: [String: [CandidateEntry]] = [:]

    private var manualStamp: Int64 = 0
    private var remoteStamp: Int64 = 0
    private var blockStamp: Int64 = 0
    private var lastAsyncReload: Date = .distantPast
    private var asyncReloadPending = false
    private var pendingSaveWorkItem: DispatchWorkItem?

    public init() {}

    // MARK: - 公开纯函数算法（对齐安卓 WordLearner.kt）

    /// 同一个词的几种大小写里该显示哪一种：
    /// 特意打出来的大写（Ifboard、iPhone）更能说明它本来的写法，
    /// 只要大写的次数 × 4 >= 小写的次数，就优先显示大写形式。
    public static func preferredForm(_ forms: [String: Int]) -> String {
        var bestUpper: (word: String, count: Int)?
        var bestLower: (word: String, count: Int)?
        for (word, count) in forms {
            if word.contains(where: { $0.isUppercase }) {
                if let cur = bestUpper {
                    if count > cur.count || (count == cur.count && word < cur.word) {
                        bestUpper = (word, count)
                    }
                } else {
                    bestUpper = (word, count)
                }
            } else {
                if let cur = bestLower {
                    if count > cur.count || (count == cur.count && word < cur.word) {
                        bestLower = (word, count)
                    }
                } else {
                    bestLower = (word, count)
                }
            }
        }
        switch (bestUpper, bestLower) {
        case (nil, let l?): return l.word
        case (let u?, nil): return u.word
        case (let u?, let l?):
            return u.count * caseWeight >= l.count ? u.word : l.word
        case (nil, nil):
            return ""
        }
    }

    /// 判断是否允许被英文自学习收录（3~32 位，首字符为 ASCII 字母，其余为 ASCII 字母/数字/`'`/`-`/`_`）
    public static func isLearnable(_ word: String) -> Bool {
        guard word.count >= 3 && word.count <= 32 else { return false }
        guard let first = word.first, isAsciiLetter(first) else { return false }
        return word.allSatisfy { ch in
            isAsciiLetter(ch) || isAsciiDigit(ch) || ch == "'" || ch == "-" || ch == "_"
        }
    }

    /// 提取光标前含数字或符号的半个词（例如 `abc1`、`wang03`、`someone@ex`）：
    /// 末尾连续 `[A-Za-z0-9][A-Za-z0-9'_@.+-]{2,63}$`，且至少包含一个非字母字符。
    public static func tokenBeforeCursor(_ before: String) -> String? {
        guard !before.isEmpty else { return nil }
        let scan = String(before.suffix(64))
        let scalars = Array(scan.unicodeScalars)
        var end = scalars.count
        var start = end
        while start > 0 && isTokenTailScalar(scalars[start - 1]) {
            start -= 1
        }
        while start < end && !isTokenHeadScalar(scalars[start]) {
            start += 1
        }
        let len = end - start
        guard len >= 3 && len <= 64 else { return nil }
        let token = String(String.UnicodeScalarView(scalars[start..<end]))
        guard token.unicodeScalars.contains(where: { !isAsciiLetterScalar($0) }) else {
            return nil
        }
        return token
    }

    public static func parseBlocked(_ text: String) -> Set<String> {
        var out = Set<String>()
        for raw in text.components(separatedBy: .newlines) {
            let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if s.isEmpty || s.hasPrefix("#") { continue }
            out.insert(s.lowercased())
        }
        return out
    }

    public static func parseManual(_ text: String) -> [ManualEntry] {
        var out: [ManualEntry] = []
        for raw in text.components(separatedBy: .newlines) {
            let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if s.isEmpty || s.hasPrefix("#") { continue }
            if let tabIdx = s.firstIndex(of: "\t"), tabIdx > s.startIndex {
                let trig = String(s[..<tabIdx]).trimmingCharacters(in: .whitespaces)
                let val = String(s[s.index(after: tabIdx)...]).trimmingCharacters(in: .whitespaces)
                if !trig.isEmpty && !val.isEmpty {
                    out.append(ManualEntry(trigger: trig.lowercased(), value: val, isAlias: true))
                }
            } else if let eqRange = s.range(of: " = "), eqRange.lowerBound > s.startIndex {
                let trig = String(s[..<eqRange.lowerBound]).trimmingCharacters(in: .whitespaces)
                let val = String(s[eqRange.upperBound...]).trimmingCharacters(in: .whitespaces)
                if !trig.isEmpty && !val.isEmpty {
                    out.append(ManualEntry(trigger: trig.lowercased(), value: val, isAlias: true))
                }
            } else {
                out.append(ManualEntry(trigger: s.lowercased(), value: s, isAlias: false))
            }
        }
        return out
    }

    public static func parseSyncSnapshots(files: [URL]) -> [String: (word: String, count: Int)] {
        var forms: [String: [String: Int]] = [:]
        for file in files {
            guard let text = try? String(contentsOf: file, encoding: .utf8) else { continue }
            for line in text.components(separatedBy: .newlines) {
                if line.isEmpty || line.hasPrefix("#") { continue }
                let parts = line.split(separator: "\t", omittingEmptySubsequences: false)
                guard parts.count >= 3 else { continue }
                let word = String(parts[1])
                guard !word.isEmpty, let c = parseCountField(String(parts[2])), c > 0 else { continue }
                let key = word.lowercased()
                var bucket = forms[key] ?? [:]
                // 各设备的快照互相合并过，同一种写法取最大值，不能相加
                bucket[word] = max(bucket[word] ?? 0, c)
                forms[key] = bucket
            }
        }
        var map: [String: (word: String, count: Int)] = [:]
        map.reserveCapacity(forms.count)
        for (key, formCounts) in forms {
            let best = preferredForm(formCounts)
            let total = formCounts.values.reduce(0, +)
            map[key] = (best, total)
        }
        if map.count > maxRemoteWords {
            let top = map.sorted { $0.value.count > $1.value.count }.prefix(maxRemoteWords)
            var trimmed: [String: (word: String, count: Int)] = [:]
            trimmed.reserveCapacity(maxRemoteWords)
            for (k, v) in top { trimmed[k] = v }
            return trimmed
        }
        return map
    }

    // MARK: - 生命周期与磁盘加载

    public func prepare(rimeDir: URL) {
        lock.lock()
        let already = loaded && self.rimeDir?.standardizedFileURL == rimeDir.standardizedFileURL
        lock.unlock()
        if already { return }

        ioQueue.async { [weak self] in
            self?.loadSync(rimeDir: rimeDir)
        }
    }

    /// 同步加载（供单测及主 App 管理页使用）
    public func loadSync(rimeDir: URL) {
        let parsedLocal = Self.readLocalEntriesFromDisk(in: rimeDir)
        let manualInfo = Self.readManualWithStamp(in: rimeDir)
        let blockInfo = Self.readBlockedWithStamp(in: rimeDir)
        let remoteInfo = Self.readRemoteWithStamp(in: rimeDir)

        lock.lock()
        self.rimeDir = rimeDir
        self.local = parsedLocal
        self.manual = manualInfo.entries
        self.manualStamp = manualInfo.stamp
        self.blocked = blockInfo.words
        self.blockStamp = blockInfo.stamp
        self.remote = remoteInfo.entries
        self.remoteStamp = remoteInfo.stamp
        self.lastAsyncReload = Date()
        self.loaded = true
        self.manualLoaded = true
        self.rebuildPrefixBucketsLocked()
        lock.unlock()
    }

    /// 键盘每次弹出或重载配置时立即检查 `ifb_completions.txt` 是否变更（无 30 秒冷却，只做一次 stat；变化时立刻重载）
    @discardableResult
    public func reloadManualIfChanged(in rimeDir: URL) -> Bool {
        let url = rimeDir.appendingPathComponent(Self.manualFile)
        let newStamp = Self.fileStamp(url)

        lock.lock()
        let sameDir = self.rimeDir?.standardizedFileURL == rimeDir.standardizedFileURL
        let needsReload = !sameDir || !manualLoaded || (newStamp != manualStamp)
        lock.unlock()

        guard needsReload else { return false }
        let info = Self.readManualWithStamp(in: rimeDir)
        lock.lock()
        if self.rimeDir == nil {
            self.rimeDir = rimeDir
        }
        if self.rimeDir?.standardizedFileURL == rimeDir.standardizedFileURL {
            self.manual = info.entries
            self.manualStamp = info.stamp
            self.manualLoaded = true
        }
        lock.unlock()
        return true
    }

    /// 仅匹配个人补全词条（快捷短语），支持全拼 / 双拼 / 英文（大小写不敏感）以及九键（纯数字或左列锁定音节 + 数字）。
    /// 精确命中触发字母排在前缀命中之前，保留词条原始大小写与格式。
    public func completeManual(code: String, isT9: Bool = false, limit: Int = 3) -> [String] {
        let cleaned = code
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "'", with: "")
            .lowercased()
        guard cleaned.count >= Self.minPrefix else { return [] }

        lock.lock()
        let dirSnap = rimeDir
        let ready = manualLoaded || loaded
        let manualSnap = manual
        lock.unlock()

        let entries: [ManualEntry]
        if ready {
            entries = manualSnap
        } else if let dir = dirSnap {
            _ = reloadManualIfChanged(in: dir)
            lock.lock()
            entries = manual
            lock.unlock()
        } else {
            return []
        }

        var exactHits: [String] = []
        var prefixHits: [String] = []
        var seen = Set<String>()

        func appendHit(_ value: String, exact: Bool) {
            guard seen.insert(value).inserted else { return }
            if exact {
                exactHits.append(value)
            } else {
                prefixHits.append(value)
            }
        }

        for m in entries {
            if isT9 {
                if m.isAlias {
                    if Self.matchesT9(query: cleaned, trigger: m.trigger, exactLength: true) {
                        appendHit(m.value, exact: true)
                    } else if cleaned.count >= 3,
                              cleaned.count < m.trigger.count,
                              Self.matchesT9(query: cleaned, trigger: m.trigger, exactLength: false) {
                        appendHit(m.value, exact: false)
                    }
                } else if cleaned.count >= Self.minPrefixManual,
                          cleaned.count < m.trigger.count,
                          Self.matchesT9(query: cleaned, trigger: m.trigger, exactLength: false) {
                    appendHit(m.value, exact: false)
                }
            } else {
                if m.isAlias {
                    if m.trigger == cleaned {
                        appendHit(m.value, exact: true)
                    } else if cleaned.count >= 3 && m.trigger.hasPrefix(cleaned) {
                        appendHit(m.value, exact: false)
                    }
                } else if cleaned.count >= Self.minPrefixManual,
                          m.trigger.count > cleaned.count,
                          m.trigger.hasPrefix(cleaned) {
                    appendHit(m.value, exact: false)
                }
            }
            if exactHits.count >= limit { break }
        }

        let combined = exactHits + prefixHits
        return Array(combined.prefix(limit))
    }

    /// 光标前正在输入的触发词（含 2 位字母、字母+数字或邮箱前缀）命中个人补全词条时返回 `(触发前缀, 词条列表)`
    public func completeManualBeforeCursor(
        before: String,
        after: String?,
        selected: String?,
        limit: Int = 3
    ) -> (prefix: String, completions: [String])? {
        guard (selected?.isEmpty ?? true) else { return nil }
        if let afterFirst = after?.first, afterFirst.isLetter || afterFirst.isNumber {
            return nil
        }
        guard let token = Self.manualTriggerBeforeCursor(before) else { return nil }
        let hits = completeManual(code: token, isT9: false, limit: limit)
        return hits.isEmpty ? nil : (token, hits)
    }

    /// 把个人补全词条合并进中文候选列表（对齐安卓 `ifb_learn.lua`）：
    /// 有引擎候选时排在首选之后（不抢空格默认首选），无引擎候选时排在首位，并自动去重。
    public static func mergeManualCompletions<T>(
        _ manualValues: [String],
        into base: [T],
        textOf: (T) -> String,
        makeManual: (String) -> T
    ) -> [T] {
        guard !manualValues.isEmpty else { return base }
        if base.isEmpty {
            var seen = Set<String>()
            return manualValues.compactMap { v in seen.insert(v).inserted ? makeManual(v) : nil }
        }
        let first = base[0]
        let firstText = textOf(first)
        var out: [T] = []
        out.reserveCapacity(base.count + manualValues.count)
        out.append(first)
        var injected = Set<String>([firstText])
        for v in manualValues where injected.insert(v).inserted {
            out.append(makeManual(v))
        }
        for item in base.dropFirst() where !injected.contains(textOf(item)) {
            out.append(item)
        }
        return out
    }

    /// 从光标前提取可能触发个人补全的连续词片段（2~32 位，字母或数字开头，含字母/数字及 `' _ @ . + -`）
    public static func manualTriggerBeforeCursor(_ before: String) -> String? {
        guard !before.isEmpty else { return nil }
        let scan = String(before.suffix(32))
        let scalars = Array(scan.unicodeScalars)
        let end = scalars.count
        var start = end
        while start > 0 && isTokenTailScalar(scalars[start - 1]) {
            start -= 1
        }
        while start < end && !isTokenHeadScalar(scalars[start]) {
            start += 1
        }
        let len = end - start
        guard len >= Self.minPrefix && len <= 32 else { return nil }
        return String(String.UnicodeScalarView(scalars[start..<end]))
    }

    /// 判断九键输入串（纯数字如 `6245` 或左列锁定音节 + 数字如 `ma45`）是否匹配触发字母串
    private static func matchesT9(query: String, trigger: String, exactLength: Bool) -> Bool {
        if exactLength {
            guard query.count == trigger.count else { return false }
        } else {
            guard query.count <= trigger.count else { return false }
        }
        for (q, t) in zip(query, trigger) {
            if q == t { continue }
            if q >= "2" && q <= "9", let d = T9Syllables.digit(for: t), d == q {
                continue
            }
            return false
        }
        return true
    }

    // MARK: - 学习与补全

    /// 英文键盘上屏一个词后调用；`sentenceStart` 为 true 时首字母大写视作自动大写，不覆盖本来的写法
    public func learn(_ word: String, sentenceStart: Bool = false) {
        guard Self.isLearnable(word) else { return }
        let key = word.lowercased()
        lock.lock()
        let isBlocked = blocked.contains(key)
        let isLoaded = loaded
        lock.unlock()
        guard isLoaded, !isBlocked else { return }

        ioQueue.async { [weak self] in
            guard let self else { return }
            let changed = self.learnSync(word, sentenceStart: sentenceStart)
            if changed {
                self.scheduleSaveOnIOQueue()
            }
        }
    }

    @discardableResult
    public func learnSync(_ typed: String, sentenceStart: Bool = false, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000.0)) -> Bool {
        guard Self.isLearnable(typed) else { return false }
        let key = typed.lowercased()

        lock.lock()
        defer { lock.unlock() }
        guard !blocked.contains(key) else { return false }

        let tailHasUpper = typed.dropFirst().contains(where: { $0.isUppercase })
        let autoCapped = sentenceStart && !tailHasUpper
        let existing = local[key]
        let word = autoCapped ? (existing?.word ?? remote[key]?.word ?? key) : typed

        if var e = existing {
            e.count = min(9999, e.count + 1)
            e.lastMs = nowMs
            if word != e.word && (word.contains(where: { $0.isUppercase }) || e.count <= 2) {
                e.word = word
            }
            local[key] = e
        } else {
            local[key] = LocalEntry(word: word, count: 1, lastMs: nowMs)
        }

        if local.count > Self.maxWords + Self.trimHysteresis {
            let sortedKeys = local.sorted { lhs, rhs in
                let la = Int64(lhs.value.count) * 1_000_000_000_000 + lhs.value.lastMs / 1000
                let rb = Int64(rhs.value.count) * 1_000_000_000_000 + rhs.value.lastMs / 1000
                return la < rb
            }
            let dropCount = local.count - Self.maxWords
            for item in sortedKeys.prefix(dropCount) {
                local.removeValue(forKey: item.key)
            }
            rebuildPrefixBucketsLocked()
        } else {
            updateSingleBucketLocked(forKey: key)
        }
        return true
    }

    /// 自动纠错前检查：是否为用户常打的词或个人词条
    public func isKnown(_ word: String) -> Bool {
        let key = word.lowercased()
        lock.lock()
        defer { lock.unlock() }
        guard loaded || manualLoaded else { return false }
        if manual.contains(where: { $0.trigger == key }) { return true }
        guard loaded else { return false }
        if blocked.contains(key) { return false }
        let c = max(local[key]?.count ?? 0, remote[key]?.count ?? 0)
        return c >= Self.minShow
    }

    /// 光标前已经上屏、含数字或符号的半个词（如 `abc1`、`wang03`、`someone@ex`）还能补全成什么
    public func completeToken(before: String, limit: Int = 3, asyncReload: Bool = true) -> (token: String, completions: [String])? {
        guard let token = Self.tokenBeforeCursor(before) else { return nil }
        let words = complete(prefix: token, limit: limit, asyncReload: asyncReload)
        return words.isEmpty ? nil : (token, words)
    }

    /// 前缀补全：个人词条在前，学到的词按次数排；不含正在打的词本身
    public func complete(prefix: String, limit: Int = 3, asyncReload: Bool = true) -> [String] {
        guard prefix.count >= Self.minPrefix else { return [] }

        var out: [String] = []
        out.reserveCapacity(limit)
        var seen = Set<String>()

        for value in completeManual(code: prefix, isT9: false, limit: limit) {
            if seen.insert(value.lowercased()).inserted {
                out.append(value)
                if out.count >= limit { return out }
            }
        }

        for word in completeLearned(prefix: prefix, limit: limit, asyncReload: asyncReload) {
            if seen.insert(word.lowercased()).inserted {
                out.append(word)
                if out.count >= limit { break }
            }
        }
        return out
    }

    /// 仅返回自学习词补全（不含个人补全词条），供英文联想区分保留原样的快捷短语与跟随大小写的自学习词
    public func completeLearned(prefix: String, limit: Int = 3, asyncReload: Bool = true) -> [String] {
        guard prefix.count >= 3 else { return [] }

        lock.lock()
        guard loaded else {
            lock.unlock()
            return []
        }
        let dirSnap = rimeDir
        let shouldReload = asyncReload && dirSnap != nil && !asyncReloadPending && Date().timeIntervalSince(lastAsyncReload) >= Self.reloadCooldownSec
        if shouldReload {
            asyncReloadPending = true
        }
        let blockedSnap = blocked
        let p = prefix.lowercased()
        let bucketSnap = prefixBuckets[String(p.prefix(3))]
        lock.unlock()

        if shouldReload, let dir = dirSnap {
            ioQueue.async { [weak self] in
                self?.reloadExternalFilesOnIOQueue(in: dir)
            }
        }

        guard let bucket = bucketSnap else { return [] }
        var out: [String] = []
        out.reserveCapacity(limit)
        var seen = Set<String>()
        for cand in bucket {
            if !blockedSnap.contains(cand.key) && cand.key.count > p.count && cand.key.hasPrefix(p) {
                if seen.insert(cand.word.lowercased()).inserted {
                    out.append(cand.word)
                    if out.count >= limit { break }
                }
            }
        }
        return out
    }

    // MARK: - 个人补全词条 / 学到的词管理 / 共享屏蔽表

    public static func readManualText(in rimeDir: URL) -> String {
        let url = rimeDir.appendingPathComponent(manualFile)
        if let text = try? String(contentsOf: url, encoding: .utf8) {
            return text
        }
        return manualHeader
    }

    public func writeManualText(_ text: String, in rimeDir: URL) throws {
        try FileManager.default.createDirectory(at: rimeDir, withIntermediateDirectories: true)
        let normalized = text.replacingOccurrences(of: "\r\n", with: "\n")
        let body = normalized.hasSuffix("\n") ? normalized : normalized + "\n"
        let url = rimeDir.appendingPathComponent(Self.manualFile)
        try RimeSettingsSync.writeAtomically(data: Data(body.utf8), to: url)

        let entries = Self.parseManual(body)
        let stamp = Self.fileStamp(url)
        lock.lock()
        if self.rimeDir == nil {
            self.rimeDir = rimeDir
        }
        if self.rimeDir?.standardizedFileURL == rimeDir.standardizedFileURL {
            self.manual = entries
            self.manualStamp = stamp
            self.manualLoaded = true
        }
        lock.unlock()
    }

    /// 把从 `before` 到 `after` 的改动合并进磁盘当前内容，避免页面开着时后台同步下来的词条被整份覆盖（对齐安卓 `WordLearner.applyManualEdit`）。
    @discardableResult
    public func applyManualEdit(before: String?, after: String, in rimeDir: URL) throws -> String {
        manualEditLock.lock()
        defer { manualEditLock.unlock() }
        let current = Self.readManualText(in: rimeDir)
        let merged = PersonalCompletionsDocument.merge(base: before, mine: after, current: current)
        try writeManualText(merged, in: rimeDir)
        return merged
    }

    public static func readBlocked(in rimeDir: URL) -> Set<String> {
        let url = rimeDir.appendingPathComponent(blockFile)
        guard let text = try? String(contentsOf: url, encoding: .utf8) else { return [] }
        return parseBlocked(text)
    }

    public func writeBlocked(_ words: Set<String>, in rimeDir: URL) throws {
        try FileManager.default.createDirectory(at: rimeDir, withIntermediateDirectories: true)
        let sorted = words.map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
            .sorted()
        var body = Self.blockHeader
        for w in sorted {
            body += w + "\n"
        }
        let url = rimeDir.appendingPathComponent(Self.blockFile)
        try RimeSettingsSync.writeAtomically(data: Data(body.utf8), to: url)

        let stamp = Self.fileStamp(url)
        let blockedSet = Set(sorted)
        lock.lock()
        if self.rimeDir == nil || self.rimeDir?.standardizedFileURL == rimeDir.standardizedFileURL {
            self.blocked = blockedSet
            self.blockStamp = stamp
        }
        lock.unlock()
    }

    public func listLearned(in rimeDir: URL) -> [LearnedWord] {
        let blockedSet = Self.readBlocked(in: rimeDir)
        let localMap: [String: (word: String, count: Int)]
        lock.lock()
        let sameDir = loaded && self.rimeDir?.standardizedFileURL == rimeDir.standardizedFileURL
        if sameDir {
            localMap = local.mapValues { ($0.word, $0.count) }
        } else {
            localMap = Self.readLocalEntriesFromDisk(in: rimeDir).mapValues { ($0.word, $0.count) }
        }
        lock.unlock()

        let syncFiles = Self.findLearnSyncSnapshots(in: rimeDir)
        let syncMap = Self.parseSyncSnapshots(files: syncFiles)

        lock.lock()
        if self.rimeDir == nil || self.rimeDir?.standardizedFileURL == rimeDir.standardizedFileURL {
            self.blocked = blockedSet
            self.remote = syncMap
            if loaded {
                rebuildPrefixBucketsLocked()
            }
        }
        lock.unlock()

        let keys = Set(localMap.keys).union(syncMap.keys).filter { !blockedSet.contains($0) }
        return keys.map { key in
            let l = localMap[key]
            let s = syncMap[key]
            let count = max(l?.count ?? 0, s?.count ?? 0)
            let word: String
            if let l, let s {
                word = (l.word == s.word)
                    ? l.word
                    : Self.preferredForm([l.word: l.count, s.word: s.count])
            } else if let l {
                word = l.word
            } else {
                word = s!.word
            }
            return LearnedWord(word: word, count: count, fromLocal: l != nil, fromSync: s != nil)
        }.sorted { lhs, rhs in
            if lhs.count != rhs.count { return lhs.count > rhs.count }
            return lhs.word.lowercased() < rhs.word.lowercased()
        }
    }

    /// 候选里要不要藏起这个词：中文词（两个字以上、含汉字）在屏蔽表里就不出现，与安卓 `ifb_learn.lua` 的 is_forgotten 一致。
    /// 单个汉字不会被忘记（免得误点后这个字再也打不出来）。
    public func isForgottenChinese(_ text: String) -> Bool {
        guard text.unicodeScalars.count >= 2, text.count >= 2 else { return false }
        guard text.unicodeScalars.contains(where: { $0.value >= 0x3400 && $0.value <= 0x9FFF || $0.value >= 0x20000 && $0.value <= 0x323AF }) else {
            return false
        }
        lock.lock()
        let hit = !blocked.isEmpty && blocked.contains(text.lowercased())
        lock.unlock()
        return hit
    }

    /// 「已忘记」里点恢复：从屏蔽表里拿掉，之后可以重新打出来、重新学习
    @discardableResult
    public func unblock(word: String, in rimeDir: URL) throws -> Bool {
        let key = word.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        var set = Self.readBlocked(in: rimeDir)
        guard set.remove(key) != nil else { return false }
        try writeBlocked(set, in: rimeDir)
        return true
    }

    @discardableResult
    public func blockAndDelete(words: [String], in rimeDir: URL) throws -> Int {
        let keys = Set(words.map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }.filter { !$0.isEmpty })
        guard !keys.isEmpty else { return 0 }

        var merged = Self.readBlocked(in: rimeDir)
        merged.formUnion(keys)
        try writeBlocked(merged, in: rimeDir)

        lock.lock()
        let sameDir = loaded && self.rimeDir?.standardizedFileURL == rimeDir.standardizedFileURL
        var snapshotToWrite: [LocalEntry]?
        if sameDir {
            for k in keys { local.removeValue(forKey: k) }
            rebuildPrefixBucketsLocked()
            snapshotToWrite = Array(local.values)
        }
        lock.unlock()

        if let snapshot = snapshotToWrite {
            try Self.writeLocalEntriesToDisk(snapshot, in: rimeDir)
        } else {
            var disk = Self.readLocalEntriesFromDisk(in: rimeDir)
            var changed = false
            for k in keys {
                if disk.removeValue(forKey: k) != nil { changed = true }
            }
            if changed {
                try Self.writeLocalEntriesToDisk(Array(disk.values), in: rimeDir)
            }
        }
        return keys.count
    }

    @discardableResult
    public func clearAllLearned(in rimeDir: URL) throws -> Int {
        let all = listLearned(in: rimeDir)
        guard !all.isEmpty else { return 0 }
        _ = try blockAndDelete(words: all.map(\.word), in: rimeDir)

        lock.lock()
        if loaded && self.rimeDir?.standardizedFileURL == rimeDir.standardizedFileURL {
            local.removeAll()
            rebuildPrefixBucketsLocked()
        }
        lock.unlock()

        let learnURL = rimeDir.appendingPathComponent(Self.learnFile)
        if FileManager.default.fileExists(atPath: learnURL.path) {
            try RimeSettingsSync.writeAtomically(data: Data(), to: learnURL)
        }
        return all.count
    }

    // MARK: - 内部索引与磁盘持久化

    private func rebuildPrefixBucketsLocked() {
        var merged: [String: CandidateEntry] = [:]
        merged.reserveCapacity(local.count + remote.count)
        for (k, e) in local where k.count >= 4 {
            merged[k] = CandidateEntry(key: k, word: e.word, count: e.count)
        }
        for (k, v) in remote where k.count >= 4 {
            merged[k] = mergeRemote(key: k, local: merged[k], remote: v)
        }
        var grouped: [String: [CandidateEntry]] = [:]
        for cand in merged.values where cand.count >= Self.minShow {
            let p3 = String(cand.key.prefix(3))
            grouped[p3, default: []].append(cand)
        }
        for (p3, var list) in grouped {
            if list.count > 1 {
                list.sort { $0.count > $1.count }
            }
            grouped[p3] = list
        }
        prefixBuckets = grouped
    }

    private func updateSingleBucketLocked(forKey key: String) {
        guard key.count >= 4 else { return }
        let p3 = String(key.prefix(3))
        var merged: [String: CandidateEntry] = [:]
        for (k, e) in local where k.count >= 4 && k.hasPrefix(p3) {
            merged[k] = CandidateEntry(key: k, word: e.word, count: e.count)
        }
        for (k, v) in remote where k.count >= 4 && k.hasPrefix(p3) {
            merged[k] = mergeRemote(key: k, local: merged[k], remote: v)
        }
        var list = merged.values.filter { $0.count >= Self.minShow }
        if list.isEmpty {
            prefixBuckets.removeValue(forKey: p3)
        } else {
            if list.count > 1 { list.sort { $0.count > $1.count } }
            prefixBuckets[p3] = list
        }
    }

    private func mergeRemote(key: String, local: CandidateEntry?, remote: (word: String, count: Int)) -> CandidateEntry {
        guard let local else {
            return CandidateEntry(key: key, word: remote.word, count: remote.count)
        }
        let form = (local.word == remote.word)
            ? local.word
            : Self.preferredForm([local.word: local.count, remote.word: remote.count])
        return CandidateEntry(key: key, word: form, count: max(local.count, remote.count))
    }

    private func reloadExternalFilesOnIOQueue(in dir: URL) {
        let manualURL = dir.appendingPathComponent(Self.manualFile)
        let blockURL = dir.appendingPathComponent(Self.blockFile)
        let newManualStamp = Self.fileStamp(manualURL)
        let newBlockStamp = Self.fileStamp(blockURL)
        let syncFiles = Self.findLearnSyncSnapshots(in: dir)
        let newRemoteStamp = syncFiles.reduce(Int64(0)) { $0 &+ Self.fileStamp($1) }

        lock.lock()
        let needManual = (newManualStamp != manualStamp)
        let needBlock = (newBlockStamp != blockStamp)
        let needRemote = (newRemoteStamp != remoteStamp)
        lock.unlock()

        let nextManual = needManual ? Self.readManualWithStamp(in: dir) : nil
        let nextBlock = needBlock ? Self.readBlockedWithStamp(in: dir) : nil
        let nextRemote = needRemote ? Self.parseSyncSnapshots(files: syncFiles) : nil

        lock.lock()
        if let nextManual {
            manual = nextManual.entries
            manualStamp = nextManual.stamp
        }
        if let nextBlock {
            blocked = nextBlock.words
            blockStamp = nextBlock.stamp
        }
        if let nextRemote {
            remote = nextRemote
            remoteStamp = newRemoteStamp
            rebuildPrefixBucketsLocked()
        }
        lastAsyncReload = Date()
        asyncReloadPending = false
        lock.unlock()
    }

    private func scheduleSaveOnIOQueue() {
        pendingSaveWorkItem?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.lock.lock()
            let dir = self.rimeDir
            let snapshot = Array(self.local.values)
            self.lock.unlock()
            guard let dir else { return }
            try? Self.writeLocalEntriesToDisk(snapshot, in: dir)
        }
        pendingSaveWorkItem = work
        ioQueue.asyncAfter(deadline: .now() + 3.0, execute: work)
    }

    private static func readLocalEntriesFromDisk(in dir: URL) -> [String: LocalEntry] {
        let url = dir.appendingPathComponent(learnFile)
        guard let text = try? String(contentsOf: url, encoding: .utf8) else { return [:] }
        var map: [String: LocalEntry] = [:]
        for line in text.components(separatedBy: .newlines) {
            let parts = line.split(separator: "\t", omittingEmptySubsequences: false)
            guard parts.count >= 2 else { continue }
            let w = String(parts[0]).trimmingCharacters(in: .whitespaces)
            guard !w.isEmpty, let c = Int(parts[1].trimmingCharacters(in: .whitespaces)), c > 0 else { continue }
            let last = parts.count >= 3 ? (Int64(parts[2].trimmingCharacters(in: .whitespaces)) ?? 0) : 0
            map[w.lowercased()] = LocalEntry(word: w, count: c, lastMs: last)
        }
        return map
    }

    private static func writeLocalEntriesToDisk(_ entries: [LocalEntry], in dir: URL) throws {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let sorted = entries.sorted { $0.count > $1.count }
        var body = ""
        for e in sorted {
            body += "\(e.word)\t\(e.count)\t\(e.lastMs)\n"
        }
        let target = dir.appendingPathComponent(learnFile)
        try RimeSettingsSync.writeAtomically(data: Data(body.utf8), to: target)
    }

    private static func readManualWithStamp(in dir: URL) -> (entries: [ManualEntry], stamp: Int64) {
        let url = dir.appendingPathComponent(manualFile)
        let stamp = fileStamp(url)
        let text = (try? String(contentsOf: url, encoding: .utf8)) ?? ""
        return (parseManual(text), stamp)
    }

    private static func readBlockedWithStamp(in dir: URL) -> (words: Set<String>, stamp: Int64) {
        let url = dir.appendingPathComponent(blockFile)
        let stamp = fileStamp(url)
        let text = (try? String(contentsOf: url, encoding: .utf8)) ?? ""
        return (parseBlocked(text), stamp)
    }

    private static func readRemoteWithStamp(in dir: URL) -> (entries: [String: (word: String, count: Int)], stamp: Int64) {
        let files = findLearnSyncSnapshots(in: dir)
        let stamp = files.reduce(Int64(0)) { $0 &+ fileStamp($1) }
        return (parseSyncSnapshots(files: files), stamp)
    }

    private static func findLearnSyncSnapshots(in dir: URL) -> [URL] {
        let syncDir = dir.appendingPathComponent("sync", isDirectory: true)
        guard let subdirs = try? FileManager.default.contentsOfDirectory(
            at: syncDir,
            includingPropertiesForKeys: [.isDirectoryKey],
            options: [.skipsHiddenFiles]
        ) else {
            return []
        }
        return subdirs.compactMap { sub in
            let f = sub.appendingPathComponent("ifb_learn.userdb.txt")
            return FileManager.default.fileExists(atPath: f.path) ? f : nil
        }
    }

    private static func fileStamp(_ url: URL) -> Int64 {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path) else { return 0 }
        let size = (attrs[.size] as? NSNumber)?.int64Value ?? 0
        let mtime = Int64(((attrs[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0) * 1000.0)
        return mtime ^ size
    }

    private static func parseCountField(_ field: String) -> Int? {
        guard let range = field.range(of: "c=") else { return nil }
        var idx = range.upperBound
        var chars: [Character] = []
        if idx < field.endIndex && field[idx] == "-" {
            chars.append("-")
            idx = field.index(after: idx)
        }
        while idx < field.endIndex && field[idx].isNumber {
            chars.append(field[idx])
            idx = field.index(after: idx)
        }
        return chars.isEmpty ? nil : Int(String(chars))
    }

    private static func isAsciiLetter(_ ch: Character) -> Bool {
        guard ch.unicodeScalars.count == 1, let s = ch.unicodeScalars.first else { return false }
        return isAsciiLetterScalar(s)
    }

    private static func isAsciiDigit(_ ch: Character) -> Bool {
        guard ch.unicodeScalars.count == 1, let s = ch.unicodeScalars.first else { return false }
        return s.value >= 48 && s.value <= 57
    }

    private static func isAsciiLetterScalar(_ s: UnicodeScalar) -> Bool {
        let v = s.value
        return (v >= 65 && v <= 90) || (v >= 97 && v <= 122)
    }

    private static func isTokenHeadScalar(_ s: UnicodeScalar) -> Bool {
        isAsciiLetterScalar(s) || (s.value >= 48 && s.value <= 57)
    }

    private static func isTokenTailScalar(_ s: UnicodeScalar) -> Bool {
        if isTokenHeadScalar(s) { return true }
        switch s.value {
        case 39, 95, 64, 46, 43, 45: // ' _ @ . + -
            return true
        default:
            return false
        }
    }
}

/// 个人补全词条无损编辑文档模型（纯 Foundation，文件格式不变、完整保留 `#` 注释行，供专属编辑页与单测共用）
public struct PersonalCompletionsDocument: Equatable {
    public struct Item: Identifiable, Equatable, Hashable {
        public let id: UUID
        public var value: String
        /// 可选触发字母/缩写（留空则按词条自身前 4 位自动补全）
        public var trigger: String

        public init(id: UUID = UUID(), value: String, trigger: String = "") {
            self.id = id
            self.value = value
            self.trigger = trigger
        }

        public var isAlias: Bool {
            !trigger.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        }

        /// 实时触发预览说明
        public var previewText: String {
            let cleanVal = value.trimmingCharacters(in: .whitespacesAndNewlines)
            let cleanTrig = trigger.trimmingCharacters(in: .whitespacesAndNewlines)
            if !cleanTrig.isEmpty {
                return "打出「\(cleanTrig)」→ 提示「\(cleanVal.isEmpty ? "…" : cleanVal)」"
            }
            if cleanVal.count >= WordLearner.minPrefixManual {
                let prefix = String(cleanVal.prefix(WordLearner.minPrefixManual))
                return "打到「\(prefix)」→ 自动补全「\(cleanVal)」"
            }
            if cleanVal.isEmpty {
                return "输入词条后可预览触发效果"
            }
            return "词条不足 \(WordLearner.minPrefixManual) 位，建议填写触发字母（例如缩写）"
        }

        /// 表单校验：合法返回 `nil`，不合法返回中文原因
        public static func validate(value: String, trigger: String) -> String? {
            let cleanVal = value.trimmingCharacters(in: .whitespacesAndNewlines)
            let cleanTrig = trigger.trimmingCharacters(in: .whitespacesAndNewlines)
            if cleanVal.isEmpty {
                return "词条内容不能为空"
            }
            if cleanVal.contains("\n") || cleanVal.contains("\r") || cleanVal.contains("\t") {
                return "词条内容不能包含换行或制表符"
            }
            if !cleanTrig.isEmpty {
                if cleanTrig.count < WordLearner.minPrefix {
                    return "触发字母至少需要 \(WordLearner.minPrefix) 个字符"
                }
                if cleanTrig.contains(" ") || cleanTrig.contains("\t") || cleanTrig.contains("=") || cleanTrig.contains("\n") {
                    return "触发字母不能包含空格、等号或换行"
                }
            } else if cleanVal.count < WordLearner.minPrefixManual {
                return "未填触发字母时，词条长度至少需要 \(WordLearner.minPrefixManual) 个字符；短词条请填写触发字母"
            }
            return nil
        }

        public func renderLine() -> String {
            let cleanVal = value.trimmingCharacters(in: .whitespacesAndNewlines)
            let cleanTrig = trigger.trimmingCharacters(in: .whitespacesAndNewlines)
            if cleanTrig.isEmpty {
                return cleanVal
            }
            return "\(cleanTrig) = \(cleanVal)"
        }
    }

    public var commentLines: [String]
    public var items: [Item]

    public init(commentLines: [String] = [], items: [Item] = []) {
        self.commentLines = commentLines
        self.items = items
    }

    /// 解析 `ifb_completions.txt`：完整保留所有 `#` 注释行，有效词条转为结构化列表
    public static func parse(_ text: String) -> PersonalCompletionsDocument {
        var comments: [String] = []
        var items: [Item] = []
        for raw in text.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n") {
            let trimmed = raw.trimmingCharacters(in: .whitespaces)
            if trimmed.isEmpty { continue }
            if trimmed.hasPrefix("#") {
                comments.append(raw)
                continue
            }
            if let tabIdx = trimmed.firstIndex(of: "\t"), tabIdx > trimmed.startIndex {
                let trig = String(trimmed[..<tabIdx]).trimmingCharacters(in: .whitespaces)
                let val = String(trimmed[trimmed.index(after: tabIdx)...]).trimmingCharacters(in: .whitespaces)
                if !trig.isEmpty && !val.isEmpty {
                    items.append(Item(value: val, trigger: trig))
                }
            } else if let eqRange = trimmed.range(of: " = "), eqRange.lowerBound > trimmed.startIndex {
                let trig = String(trimmed[..<eqRange.lowerBound]).trimmingCharacters(in: .whitespaces)
                let val = String(trimmed[eqRange.upperBound...]).trimmingCharacters(in: .whitespaces)
                if !trig.isEmpty && !val.isEmpty {
                    items.append(Item(value: val, trigger: trig))
                }
            } else {
                items.append(Item(value: trimmed, trigger: ""))
            }
        }
        return PersonalCompletionsDocument(commentLines: comments, items: items)
    }

    /// 序列化回标准 `ifb_completions.txt` 文本（保留原注释行；若原无注释则补默认说明头）
    public func serialize() -> String {
        var lines: [String] = []
        if commentLines.isEmpty {
            lines.append(contentsOf: WordLearner.manualHeader.trimmingCharacters(in: .newlines).components(separatedBy: "\n"))
        } else {
            lines.append(contentsOf: commentLines)
        }
        for item in items {
            let line = item.renderLine()
            if !line.isEmpty {
                lines.append(line)
            }
        }
        return lines.joined(separator: "\n") + "\n"
    }

    /// 批量导入多行文本（保留现有注释行，自动去重，返回新增条数）
    @discardableResult
    public mutating func mergeImportedText(_ rawText: String) -> Int {
        let imported = Self.parse(rawText)
        var existingKeys = Set(items.map { "\($0.trigger.lowercased())|\($0.value.lowercased())" })
        var added = 0
        for candidate in imported.items {
            guard Item.validate(value: candidate.value, trigger: candidate.trigger) == nil else { continue }
            let key = "\(candidate.trigger.lowercased())|\(candidate.value.lowercased())"
            if existingKeys.insert(key).inserted {
                items.append(candidate)
                added += 1
            }
        }
        return added
    }

    // MARK: - 按行三方合并（严格对齐安卓 CompletionsStore.merge）

    private enum MergeLine {
        case raw(String)
        case item(trigger: String, value: String, separator: String)

        func render() -> String {
            switch self {
            case .raw(let text):
                return text
            case .item(let trigger, let value, let separator):
                return trigger.isEmpty ? value : "\(trigger)\(separator)\(value)"
            }
        }
    }

    private static func parseForMerge(_ text: String) -> [MergeLine] {
        if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            let trimmedHeader = WordLearner.manualHeader.hasSuffix("\n")
                ? String(WordLearner.manualHeader.dropLast())
                : WordLearner.manualHeader
            return trimmedHeader.components(separatedBy: "\n").map { .raw($0) }
        }
        var normalized = text
        if normalized.hasPrefix("\u{FEFF}") {
            normalized = String(normalized.dropFirst())
        }
        normalized = normalized.replacingOccurrences(of: "\r\n", with: "\n")
        if normalized.hasSuffix("\n") {
            normalized = String(normalized.dropLast())
        }

        var out: [MergeLine] = []
        for raw in normalized.components(separatedBy: "\n") {
            let trimmed = raw.trimmingCharacters(in: .whitespaces)
            if trimmed.isEmpty || trimmed.hasPrefix("#") {
                out.append(.raw(raw))
                continue
            }
            if let tabIdx = trimmed.firstIndex(of: "\t") {
                let left = String(trimmed[..<tabIdx]).trimmingCharacters(in: .whitespaces)
                let right = String(trimmed[trimmed.index(after: tabIdx)...]).trimmingCharacters(in: .whitespaces)
                if left.isEmpty || right.isEmpty || right.contains("\t") {
                    out.append(.raw(raw))
                } else {
                    out.append(.item(trigger: left, value: right, separator: "\t"))
                }
                continue
            }
            if let eqRange = trimmed.range(of: " = ") {
                let left = String(trimmed[..<eqRange.lowerBound]).trimmingCharacters(in: .whitespaces)
                let right = String(trimmed[eqRange.upperBound...]).trimmingCharacters(in: .whitespaces)
                if left.isEmpty || right.isEmpty {
                    out.append(.raw(raw))
                } else {
                    out.append(.item(trigger: left, value: right, separator: " = "))
                }
                continue
            }
            if trimmed.hasPrefix("=") || trimmed.hasSuffix(" =") {
                out.append(.raw(raw))
                continue
            }
            out.append(.item(trigger: "", value: trimmed, separator: " = "))
        }
        return out
    }

    private static func mergeKey(_ line: MergeLine) -> String? {
        switch line {
        case .raw(let text):
            let trimmed = text.trimmingCharacters(in: .whitespaces)
            return trimmed.isEmpty ? nil : "#\u{0000}\(trimmed)"
        case .item(let trigger, let value, _):
            return "\(trigger.lowercased())\u{0000}\(value)"
        }
    }

    private static func serializeForMerge(_ lines: [MergeLine]) -> String {
        if lines.isEmpty {
            return WordLearner.manualHeader
        }
        let joined = lines.map { $0.render() }.joined(separator: "\n")
        return joined.hasSuffix("\n") ? joined : joined + "\n"
    }

    /// 三方合并：`base` 是改动前的内容，`mine` 是改动后的，`current` 是磁盘（或云端）上现在的。
    /// 两边各自的新增、删除、修改都保留；同一条两边改得不一样时两条都留下，不替用户丢东西。
    /// `base` 为 `nil` 或空白表示不知道原来是什么样，这时只增不减。
    public static func merge(base: String?, mine: String, current: String) -> String {
        let baseKeys: Set<String>
        if let base, !base.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            baseKeys = Set(parseForMerge(base).compactMap(mergeKey))
        } else {
            baseKeys = []
        }
        let mineLines = parseForMerge(mine)
        let currentLines = parseForMerge(current)
        let mineKeys = Set(mineLines.compactMap(mergeKey))
        let currentKeys = Set(currentLines.compactMap(mergeKey))

        var out: [MergeLine] = []
        out.reserveCapacity(mineLines.count + currentLines.count)
        for line in mineLines {
            guard let k = mergeKey(line) else {
                out.append(line)
                continue
            }
            if currentKeys.contains(k) || !baseKeys.contains(k) {
                out.append(line)
            }
        }
        for line in currentLines {
            guard let k = mergeKey(line) else { continue }
            if !baseKeys.contains(k) && !mineKeys.contains(k) {
                out.append(line)
            }
        }
        return serializeForMerge(out)
    }
}
