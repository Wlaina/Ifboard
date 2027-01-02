import UIKit

/// 对齐安卓 `EnglishAssist.kt` 的英文辅助（仅英文模式 `isAsciiMode == true` 生效）：
/// - 英文句首自动大写（`gb_auto_capitalize`，默认关）
/// - 连按两下空格输入 `". "`（`gb_double_space_period`，默认关）
/// - 按空格时使用 iOS 内置 `UITextChecker` 自动更正拼错单词（`gb_auto_correct`，默认开），紧接着按退格可撤销恢复原词
final class EnglishAssist {
    private let textChecker = UITextChecker()
    private var lastSpaceTimestamp: TimeInterval = 0
    private var lastCorrection: (original: String, fixed: String)?

    func reset() {
        lastSpaceTimestamp = 0
        lastCorrection = nil
    }

    /// 任意非空格/非退格输入后重置双击空格计时与撤销记录
    func onOtherKeyInput() {
        lastSpaceTimestamp = 0
        lastCorrection = nil
    }

    /// 仅密码 / 验证码等敏感框禁止个人补全词条；邮箱、网址、搜索框及关闭自动更正的输入框仍应提示个人快捷短语
    func isSecurePasswordEditor(_ proxy: UITextDocumentProxy) -> Bool {
        if proxy.isSecureTextEntry == true {
            return true
        }
        if let contentType = proxy.textContentType ?? nil {
            if contentType == .password || contentType == .newPassword || contentType == .oneTimeCode {
                return true
            }
        }
        return false
    }

    /// 判断当前输入框是否允许英文自动更正与双击空格转句号（对齐安卓 `editorAllowsCorrection`）
    func editorAllowsCorrection(_ proxy: UITextDocumentProxy) -> Bool {
        if proxy.isSecureTextEntry == true {
            return false
        }
        if proxy.autocorrectionType == .no {
            return false
        }
        switch proxy.keyboardType ?? .default {
        case .URL, .emailAddress, .webSearch,
             .numberPad, .phonePad, .decimalPad, .asciiCapableNumberPad, .namePhonePad:
            return false
        default:
            break
        }
        if let contentType = proxy.textContentType ?? nil {
            if contentType == .username ||
                contentType == .password ||
                contentType == .newPassword ||
                contentType == .oneTimeCode ||
                contentType == .emailAddress ||
                contentType == .URL {
                return false
            }
        }
        return true
    }

    /// 判断当前光标位置是否应当自动大写（对齐安卓 `EnglishAssist.shouldAutoCap`）
    func shouldAutoCap(proxy: UITextDocumentProxy, isAsciiMode: Bool) -> Bool {
        guard isAsciiMode, SharedSettings.shared.englishAutoCapitalize else { return false }
        if proxy.isSecureTextEntry == true { return false }

        switch proxy.keyboardType ?? .default {
        case .URL, .emailAddress:
            return false
        default:
            break
        }

        let capType = proxy.autocapitalizationType ?? .sentences
        switch capType {
        case .none:
            return false
        case .allCharacters:
            return true
        case .words:
            guard let before = proxy.documentContextBeforeInput, !before.isEmpty else {
                return true
            }
            return before.last?.isWhitespace == true
        case .sentences:
            guard let before = proxy.documentContextBeforeInput, !before.isEmpty else {
                return true
            }
            if before.last == "\n" || before.last == "\r" {
                return true
            }
            // 句末标点后跟至少一个空格（例如 ". " / "! " / "? "）
            var idx = before.endIndex
            var sawSpace = false
            while idx > before.startIndex {
                idx = before.index(before: idx)
                let ch = before[idx]
                if ch == " " || ch == "\t" {
                    sawSpace = true
                } else {
                    return sawSpace && (ch == "." || ch == "!" || ch == "?" || ch == "。" || ch == "！" || ch == "？")
                }
            }
            // 前面全是空白也视作句首
            return true
        @unknown default:
            return false
        }
    }

    /// 英文模式下处理空格键：
    /// - 若触发双击空格转 `". "`，直接改写并返回 `.handledDoubleSpacePeriod`
    /// - 若触发自动拼写更正，直接替换单词并加空格，返回 `.handledAutoCorrect`
    /// - 否则返回 `.passThrough`，由调用方正常插入空格
    enum SpaceResult {
        case passThrough
        case handledDoubleSpacePeriod
        case handledAutoCorrect
    }

    func handleSpace(
        proxy: UITextDocumentProxy,
        isAsciiMode: Bool,
        languageCode: String? = "en-US"
    ) -> SpaceResult {
        guard isAsciiMode else {
            reset()
            return .passThrough
        }

        let now = ProcessInfo.processInfo.systemUptime
        let before = proxy.documentContextBeforeInput ?? ""
        let allows = editorAllowsCorrection(proxy)

        // 1. 600ms 内连按两下空格转 ". "（对齐安卓 EnglishAssist.kt:85-95）
        if SharedSettings.shared.englishDoubleSpacePeriod,
           allows,
           (now - lastSpaceTimestamp) < 0.60,
           before.count >= 2,
           before.last == " " {
            let prevChar = before[before.index(before.endIndex, offsetBy: -2)]
            if prevChar.isLetter || prevChar.isNumber {
                proxy.deleteBackward()
                proxy.insertText(". ")
                lastSpaceTimestamp = 0
                lastCorrection = nil
                return .handledDoubleSpacePeriod
            }
        }

        lastSpaceTimestamp = now
        lastCorrection = nil

        let langLower = (languageCode ?? "en-US").lowercased()
        let isEnglish = langLower.hasPrefix("en")
        let isSpanish = langLower.hasPrefix("es")

        // 2. 空格自动拼写更正：英语走 en_US；西班牙语优先走西语词典重音还原与 es_* 拼写检查，绝不用 en_US 误改外语词
        if allows {
            if isEnglish, let word = extractTrailingEnglishWord(from: before) {
                let sentenceStart = isWordAtSentenceStart(before: before, word: word)
                if SharedSettings.shared.englishAutoCorrect,
                   !WordLearner.shared.isKnown(word),
                   let fixed = spellCorrect(word: word, language: "en_US") {
                    for _ in 0..<word.count {
                        proxy.deleteBackward()
                    }
                    proxy.insertText(fixed + " ")
                    lastCorrection = (word, fixed)
                    return .handledAutoCorrect
                }
                WordLearner.shared.learn(word, sentenceStart: sentenceStart)
            } else if isSpanish, let word = extractTrailingLatinWord(from: before) {
                if SharedSettings.shared.englishAutoCorrect,
                   !WordLearner.shared.isKnown(word),
                   !LanguageDictManager.shared.containsKnownWord(word, dictCode: SpanishDictionaryCore.dictCode) {
                    let installedEs = LanguageDictManager.shared.effectiveLoadedDict(for: SpanishDictionaryCore.dictCode)
                    let fixed: String?
                    if let restored = SpanishDictionaryCore.unambiguousAccentRestoration(for: word, installedDict: installedEs) {
                        fixed = restored
                    } else if let esLang = Self.resolveSpellCheckLanguage(forLanguageCode: languageCode) {
                        fixed = spellCorrect(word: word, language: esLang)
                    } else {
                        fixed = nil
                    }
                    if let fixed, fixed != word {
                        for _ in 0..<word.count {
                            proxy.deleteBackward()
                        }
                        proxy.insertText(fixed + " ")
                        lastCorrection = (word, fixed)
                        return .handledAutoCorrect
                    }
                }
            }
        }

        return .passThrough
    }

    /// 英文标点提交前顺手记录刚打完的单词，供自学习补全（不碰密码或禁用联想的输入框）
    func learnTrailingWordBeforePunctuation(proxy: UITextDocumentProxy, isAsciiMode: Bool) {
        guard isAsciiMode, editorAllowsCorrection(proxy) else { return }
        let before = proxy.documentContextBeforeInput ?? ""
        guard let word = extractTrailingEnglishWord(from: before) else { return }
        let sentenceStart = isWordAtSentenceStart(before: before, word: word)
        WordLearner.shared.learn(word, sentenceStart: sentenceStart)
    }

    /// 判断 `before` 末尾的 `word` 是否位于句首（句首自动大写不应覆盖词原本的大小写）
    private func isWordAtSentenceStart(before: String, word: String) -> Bool {
        guard before.count >= word.count else { return true }
        let prefixBeforeWord = before.dropLast(word.count)
        let trimmed = prefixBeforeWord.trimmingCharacters(in: .whitespaces)
        if trimmed.isEmpty { return true }
        guard let last = trimmed.last else { return true }
        return last == "\n" || last == "\r" || last == "." || last == "!" || last == "?" || last == "。" || last == "！" || last == "？"
    }

    /// 英文模式下处理退格键：若刚刚发生过自动更正且光标紧跟 `"\(fixed) "`，撤销更正并恢复原词
    func handleBackspace(proxy: UITextDocumentProxy, isAsciiMode: Bool) -> Bool {
        guard isAsciiMode, let corr = lastCorrection else {
            lastCorrection = nil
            return false
        }
        lastCorrection = nil

        let expected = corr.fixed + " "
        guard let before = proxy.documentContextBeforeInput, before.hasSuffix(expected) else {
            return false
        }
        for _ in 0..<expected.count {
            proxy.deleteBackward()
        }
        proxy.insertText(corr.original)
        return true
    }

    // MARK: 内部辅助

    /// 提取光标前紧邻的 2~31 位英文单词（只含 A-Z / a-z / '，且首字符为字母，前面不是字母或撇号）
    private func extractTrailingEnglishWord(from before: String) -> String? {
        guard !before.isEmpty else { return nil }
        let tail = String(before.suffix(40))
        var chars: [Character] = []
        for ch in tail.reversed() {
            if isWordChar(ch) {
                chars.append(ch)
            } else {
                break
            }
        }
        guard chars.count >= 2, chars.count <= 31 else { return nil }
        let word = String(chars.reversed())
        guard let first = word.first, isAsciiLetter(first) else { return nil }
        return word
    }

    /// 提取光标前紧邻的 2~31 位拉丁单词（含西班牙语重音与 ñ/ü，供西语拼写与重音还原使用）
    private func extractTrailingLatinWord(from before: String) -> String? {
        guard !before.isEmpty else { return nil }
        let tail = String(before.suffix(40))
        var chars: [Character] = []
        for ch in tail.reversed() {
            if ch.isLetter || ch == "'" {
                chars.append(ch)
            } else {
                break
            }
        }
        guard chars.count >= 2, chars.count <= 31 else { return nil }
        let word = String(chars.reversed())
        guard let first = word.first, first.isLetter else { return nil }
        return word
    }

    private func spellCorrect(word: String, language: String = "en_US") -> String? {
        let nsWord = word as NSString
        let fullRange = NSRange(location: 0, length: nsWord.length)
        let misspelled = textChecker.rangeOfMisspelledWord(
            in: word,
            range: fullRange,
            startingAt: 0,
            wrap: false,
            language: language
        )
        guard misspelled.location != NSNotFound, misspelled.length == nsWord.length else {
            return nil
        }
        guard var fixed = textChecker.guesses(forWordRange: misspelled, in: word, language: language)?.first else {
            return nil
        }
        if fixed.caseInsensitiveCompare(word) == .orderedSame || fixed.contains(" ") {
            return nil
        }
        let locale = Locale(identifier: language)
        if let first = word.first, first.isUppercase, let fixedFirst = fixed.first {
            fixed = KeyboardCatalog.uppercaseChar(String(fixedFirst), locale: locale) + fixed.dropFirst()
        }
        return fixed
    }

    private func isWordChar(_ c: Character) -> Bool {
        Self.isWordChar(c)
    }

    private func isAsciiLetter(_ c: Character) -> Bool {
        Self.isAsciiLetter(c)
    }

    // MARK: 英文单词联想公共辅助（纯函数）

    /// 按当前输入模式主语言解析 `UITextChecker` 可用的英文语言标识（优先匹配 `en-*`，默认回退 `"en_US"`）
    /// 系统拼写词典的语言表在进程里不会变，只取一次（以前英文每打一个字母都要重新取）
    private static let cachedAvailableLanguages: [String] = UITextChecker.availableLanguages

    static func resolveEnglishLanguage(from primaryLanguage: String?) -> String {
        let available = cachedAvailableLanguages
        if let raw = primaryLanguage, !raw.isEmpty {
            let normalized = raw.replacingOccurrences(of: "-", with: "_")
            if normalized.lowercased().hasPrefix("en") {
                if let exact = available.first(where: { $0.caseInsensitiveCompare(normalized) == .orderedSame }) {
                    return exact
                }
            }
        }
        if available.contains("en_US") {
            return "en_US"
        }
        return available.first(where: { $0.lowercased().hasPrefix("en") }) ?? "en_US"
    }

    /// 按当前布局语言代码解析 `UITextChecker` 支持的语言标识（如 `es` → `es_ES` / `es_MX` / `es`）。
    /// 非英语语言若系统未安装对应拼写词典则返回 `nil`，绝不错误回退到 `en_US`。
    static func resolveSpellCheckLanguage(forLanguageCode code: String?) -> String? {
        guard let raw = code, !raw.isEmpty else { return resolveEnglishLanguage(from: nil) }
        let normalized = raw.replacingOccurrences(of: "-", with: "_")
        let lower = normalized.lowercased()
        if lower.hasPrefix("en") {
            return resolveEnglishLanguage(from: normalized)
        }
        let available = cachedAvailableLanguages
        if let exact = available.first(where: { $0.caseInsensitiveCompare(normalized) == .orderedSame }) {
            return exact
        }
        let baseLang = lower.split(separator: "_").first.map(String.init) ?? lower
        if baseLang == "es" {
            for pref in ["es_ES", "es_MX", "es_419", "es"] {
                if let hit = available.first(where: { $0.caseInsensitiveCompare(pref) == .orderedSame }) {
                    return hit
                }
            }
        }
        return available.first(where: {
            let l = $0.lowercased()
            return l == baseLang || l.hasPrefix(baseLang + "_")
        })
    }

    /// 提取光标前正在输入的英文单词前缀（1~31 字符，仅含 ASCII 字母与撇号，首字符为字母）：
    /// - 存在选区、光标位于单词中间、或当前 token 像邮箱/URL/域名/路径时返回 `nil`。
    static func extractActiveEnglishPrefix(before: String?, after: String?, selected: String?) -> String? {
        if let selected, !selected.isEmpty {
            return nil
        }
        if let afterFirst = after?.first, isWordChar(afterFirst) {
            return nil
        }
        guard let before, !before.isEmpty else { return nil }

        let scan = String(before.suffix(64))
        // 检查当前空白后 token 是否像邮箱、URL 或路径
        var tokenChars: [Character] = []
        for ch in scan.reversed() {
            if ch.isWhitespace { break }
            tokenChars.append(ch)
        }
        let token = String(tokenChars.reversed())
        if token.contains(where: { $0 == "@" || $0 == "/" || $0 == ":" || $0 == "\\" }) {
            return nil
        }
        let lowerToken = token.lowercased()
        if lowerToken.hasPrefix("www.") || lowerToken.hasPrefix("http") {
            return nil
        }

        // 从末尾收集当前单词
        let chars = Array(scan)
        var wordChars: [Character] = []
        var idx = chars.count - 1
        while idx >= 0 && isWordChar(chars[idx]) {
            wordChars.append(chars[idx])
            if wordChars.count > 31 {
                return nil
            }
            idx -= 1
        }
        guard !wordChars.isEmpty else { return nil }

        // 若当前单词紧跟在 `<字母/数字>.` 之后（如 `example.com`），跳过英文词联想，避免与域名输入打架
        if idx >= 0 {
            let prev = chars[idx]
            if prev == "." && idx >= 1 && (chars[idx - 1].isLetter || chars[idx - 1].isNumber) {
                return nil
            }
            if prev.isNumber || prev == "_" {
                return nil
            }
        }

        let word = String(wordChars.reversed())
        guard let first = word.first, isAsciiLetter(first) else { return nil }
        return word
    }

    /// 按用户输入的大小写风格格式化候选词（保留 `iPhone` / `iOS` / `URL` 等词典专有大小写）
    static func matchCase(of candidate: String, to prefix: String) -> String {
        guard !candidate.isEmpty, !prefix.isEmpty else { return candidate }
        let lettersOnly = prefix.filter { isAsciiLetter($0) }
        guard !lettersOnly.isEmpty else { return candidate }

        // 若候选词自身已含非首字母大写（如 iPhone / iOS / McDonald's），保留原样
        let tailHasUpper = candidate.dropFirst().contains { $0.isUppercase }
        if tailHasUpper && !lettersOnly.allSatisfy({ $0.isUppercase }) {
            return candidate
        }

        if lettersOnly.count >= 2 && lettersOnly.allSatisfy({ $0.isUppercase }) {
            return candidate.uppercased()
        }
        if let firstPrefix = prefix.first, firstPrefix.isUppercase,
           let firstCand = candidate.first, firstCand.isLowercase {
            return String(firstCand).uppercased() + candidate.dropFirst()
        }
        return candidate
    }

    /// 判断两个词是否为等长换位错（如 `teh` ↔ `the`、`adn` ↔ `and`）
    private static func isSameLengthTransposition(_ a: String, _ b: String) -> Bool {
        let la = a.lowercased()
        let lb = b.lowercased()
        guard la.count == lb.count, la.count >= 2, la != lb else { return false }
        return la.sorted() == lb.sorted()
    }

    /// 组装原生 3 槽位英文联想结果（左槽原样输入，中槽最可能候选，右槽次优候选）。
    /// 无任何有效补全/纠错词时返回空数组，候选栏自动退回快捷栏。
    static func assembleSlots(
        prefix: String,
        completions: [String],
        guesses: [String],
        lexiconExact: [String],
        lexiconPrefixes: [String],
        isMisspelled: Bool,
        learnedCompletions: [String] = [],
        manualCompletions: [String] = []
    ) -> [EnglishSuggestionItem] {
        var ranked: [(text: String, appendSpace: Bool)] = []
        var seenExact = Set<String>([prefix])
        var seenLower = Set<String>()

        func appendCandidate(
            _ raw: String,
            allowSameLower: Bool = false,
            preserveExactCase: Bool = false,
            appendSpace: Bool = true
        ) {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty, trimmed.count <= 80, !trimmed.contains("\n") else { return }
            let formatted = preserveExactCase ? trimmed : matchCase(of: trimmed, to: prefix)
            guard !seenExact.contains(formatted) else { return }
            let lower = formatted.lowercased()
            if !allowSameLower && lower == prefix.lowercased() && formatted == prefix {
                return
            }
            if preserveExactCase || seenLower.insert(lower).inserted {
                seenLower.insert(lower)
                seenExact.insert(formatted)
                ranked.append((formatted, appendSpace))
            }
        }

        // -1. 个人补全词条（快捷短语）：最高优先级，原样保留设定大小写，上屏时不强行追加空格
        for item in manualCompletions {
            appendCandidate(item, allowSameLower: true, preserveExactCase: true, appendSpace: false)
            if ranked.count >= 2 { break }
        }

        // 0. 自学习词（已按 preferredForm 选好大小写）
        if ranked.count < 2 {
            for item in learnedCompletions {
                appendCandidate(item, allowSameLower: true)
                if ranked.count >= 2 { break }
            }
        }

        // 1. 文本替换（Text Replacement）精确匹配最高优先级（如 omw -> On my way!）
        if ranked.count < 2 {
            for item in lexiconExact {
                appendCandidate(item, allowSameLower: true)
                if ranked.count >= 2 { break }
            }
        }

        // 2. 换位拼错（如 teh -> the）或无任何前缀补全时，优先把拼写纠错首选放中槽
        let preferGuessFirst = isMisspelled && !guesses.isEmpty && (
            completions.isEmpty || isSameLengthTransposition(prefix, guesses[0])
        )
        if preferGuessFirst {
            for g in guesses {
                appendCandidate(g, allowSameLower: true)
                if ranked.count >= 2 { break }
            }
        }

        // 3. 系统 UITextChecker 前缀补全（按系统词频排序）
        if ranked.count < 2 {
            for c in completions {
                appendCandidate(c, allowSameLower: true)
                if ranked.count >= 2 { break }
            }
        }

        // 4. 通讯录/补充词库前缀匹配
        if ranked.count < 2 {
            for l in lexiconPrefixes {
                appendCandidate(l, allowSameLower: true)
                if ranked.count >= 2 { break }
            }
        }

        // 5. 拼写纠错兜底补位
        if ranked.count < 2 && isMisspelled {
            for g in guesses {
                appendCandidate(g, allowSameLower: true)
                if ranked.count >= 2 { break }
            }
        }

        guard let primary = ranked.first else {
            return []
        }

        var items: [EnglishSuggestionItem] = [
            EnglishSuggestionItem(
                word: prefix,
                displayText: "\"\(prefix)\"",
                isVerbatim: true,
                isPrimary: false
            ),
            EnglishSuggestionItem(
                word: primary.text,
                displayText: primary.text,
                isVerbatim: false,
                isPrimary: true,
                appendSpaceOnCommit: primary.appendSpace
            ),
        ]
        if ranked.count >= 2 {
            let secondary = ranked[1]
            items.append(
                EnglishSuggestionItem(
                    word: secondary.text,
                    displayText: secondary.text,
                    isVerbatim: false,
                    isPrimary: false,
                    appendSpaceOnCommit: secondary.appendSpace
                )
            )
        }
        return items
    }

    static func isWordChar(_ c: Character) -> Bool {
        isAsciiLetter(c) || c == "'"
    }

    static func isAsciiLetter(_ c: Character) -> Bool {
        guard let scalar = c.unicodeScalars.first, c.unicodeScalars.count == 1 else { return false }
        let v = scalar.value
        return (v >= 65 && v <= 90) || (v >= 97 && v <= 122)
    }
}

/// 英文联想单个槽位数据（左原词 / 中最可能 / 右次优）
struct EnglishSuggestionItem: Equatable {
    let word: String
    let displayText: String
    let isVerbatim: Bool
    let isPrimary: Bool
    let appendSpaceOnCommit: Bool

    init(
        word: String,
        displayText: String,
        isVerbatim: Bool,
        isPrimary: Bool,
        appendSpaceOnCommit: Bool = true
    ) {
        self.word = word
        self.displayText = displayText
        self.isVerbatim = isVerbatim
        self.isPrimary = isPrimary
        self.appendSpaceOnCommit = appendSpaceOnCommit
    }
}

/// 英文联想一次异步查询结果
struct EnglishSuggestionResult: Equatable {
    let prefix: String
    let items: [EnglishSuggestionItem]
}

/// 轻量级补充词库条目（来自 `UIInputViewController.requestSupplementaryLexicon`，内存占用极低）
struct SupplementaryLexiconEntry: Equatable {
    let userInput: String
    let documentText: String
    let userInputLower: String
    let documentTextLower: String
}

/// 后台异步英文单词补全/联想引擎：
/// - 仅在专属后台串行队列内持有并访问独立 `UITextChecker` 实例（避免跨线程竞争且不常驻大词库）；
/// - 结合 `requestSupplementaryLexicon`（通讯录人名、用户文本替换短语，上限 2000 条轻量缓存）；
/// - 单调递增序列号丢弃快速连打产生的过期查询，保证零卡键。
final class EnglishSuggestionProvider {
    private static let maxLexiconEntries = 2000

    private let queue = DispatchQueue(label: "io.github.wlaina.ifboard.english.suggest", qos: .userInitiated)
    private let stateLock = NSLock()
    private var requestSeq: Int = 0
    private var lexiconEntries: [SupplementaryLexiconEntry] = []

    // 仅在 `queue` 内惰性创建与访问，保证 UITextChecker 线程安全
    private var bgTextChecker: UITextChecker?

    func updateSupplementaryLexicon(_ lexicon: UILexicon) {
        var collected: [SupplementaryLexiconEntry] = []
        collected.reserveCapacity(min(lexicon.entries.count, Self.maxLexiconEntries))
        for entry in lexicon.entries {
            let doc = entry.documentText.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !doc.isEmpty, doc.count <= 40, !doc.contains("\n") else { continue }
            let input = entry.userInput.trimmingCharacters(in: .whitespacesAndNewlines)
            let effectiveInput = input.isEmpty ? doc : input
            collected.append(
                SupplementaryLexiconEntry(
                    userInput: effectiveInput,
                    documentText: doc,
                    userInputLower: effectiveInput.lowercased(),
                    documentTextLower: doc.lowercased()
                )
            )
            if collected.count >= Self.maxLexiconEntries {
                break
            }
        }
        stateLock.lock()
        lexiconEntries = collected
        stateLock.unlock()
    }

    func clearLexiconCache() {
        stateLock.lock()
        lexiconEntries.removeAll(keepingCapacity: false)
        stateLock.unlock()
    }

    func cancelPending() {
        stateLock.lock()
        requestSeq &+= 1
        stateLock.unlock()
    }

    private func isCurrentSeq(_ seq: Int) -> Bool {
        stateLock.lock()
        let ok = (requestSeq == seq)
        stateLock.unlock()
        return ok
    }

    func requestSuggestions(
        prefix: String,
        language: String,
        learnedCompletions: [String] = [],
        manualCompletions: [String] = [],
        completion: @escaping (EnglishSuggestionResult) -> Void
    ) {
        stateLock.lock()
        requestSeq &+= 1
        let seq = requestSeq
        let lexiconSnapshot = lexiconEntries
        stateLock.unlock()

        queue.async { [weak self] in
            guard let self, self.isCurrentSeq(seq) else { return }

            let checker: UITextChecker
            if let existing = self.bgTextChecker {
                checker = existing
            } else {
                let created = UITextChecker()
                self.bgTextChecker = created
                checker = created
            }

            let nsPrefix = prefix as NSString
            let fullRange = NSRange(location: 0, length: nsPrefix.length)

            // 1. 系统词库补全
            let rawCompletions = checker.completions(
                forPartialWordRange: fullRange,
                in: prefix,
                language: language
            ) ?? []
            let completions = Array(rawCompletions.prefix(6))

            guard self.isCurrentSeq(seq) else { return }

            // 2. 补充词库（文本替换精确匹配 + 通讯录前缀/大小写修正匹配）
            let lowerPrefix = prefix.lowercased()
            var lexiconExact: [String] = []
            var lexiconPrefixes: [String] = []
            if !lexiconSnapshot.isEmpty {
                for entry in lexiconSnapshot {
                    if lexiconExact.count < 2 &&
                       entry.userInputLower == lowerPrefix &&
                       entry.documentText != entry.userInput {
                        lexiconExact.append(entry.documentText)
                    } else if lexiconPrefixes.count < 3 &&
                              lowerPrefix.count >= 2 &&
                              entry.documentTextLower.hasPrefix(lowerPrefix) &&
                              entry.documentText != prefix {
                        lexiconPrefixes.append(entry.documentText)
                    }
                    if lexiconExact.count >= 2 && lexiconPrefixes.count >= 3 {
                        break
                    }
                }
            }

            // 3. 拼写纠错候选（仅在 >= 2 字符时检查，兼顾拼错词纠偏与补位）
            var isMisspelled = false
            var guesses: [String] = []
            if prefix.count >= 2 {
                let misspelledRange = checker.rangeOfMisspelledWord(
                    in: prefix,
                    range: fullRange,
                    startingAt: 0,
                    wrap: false,
                    language: language
                )
                if misspelledRange.location != NSNotFound && misspelledRange.length == nsPrefix.length {
                    isMisspelled = true
                    if let rawGuesses = checker.guesses(
                        forWordRange: misspelledRange,
                        in: prefix,
                        language: language
                    ) {
                        guesses = Array(rawGuesses.prefix(3))
                    }
                }
            }

            guard self.isCurrentSeq(seq) else { return }

            let items = EnglishAssist.assembleSlots(
                prefix: prefix,
                completions: completions,
                guesses: guesses,
                lexiconExact: lexiconExact,
                lexiconPrefixes: lexiconPrefixes,
                isMisspelled: isMisspelled,
                learnedCompletions: learnedCompletions,
                manualCompletions: manualCompletions
            )
            let result = EnglishSuggestionResult(prefix: prefix, items: items)

            DispatchQueue.main.async { [weak self] in
                guard let self, self.isCurrentSeq(seq) else { return }
                completion(result)
            }
        }
    }

    /// 外语（如西班牙语未下载 50k 词典时）异步补充系统 `UITextChecker` 候选词，与本地词典结果无缝合并
    func requestForeignSupplement(
        prefix: String,
        language: String,
        existingWords: [String],
        manualSet: Set<String>,
        completion: @escaping (EnglishSuggestionResult) -> Void
    ) {
        stateLock.lock()
        requestSeq &+= 1
        let seq = requestSeq
        stateLock.unlock()

        queue.async { [weak self] in
            guard let self, self.isCurrentSeq(seq) else { return }
            let checker: UITextChecker
            if let existing = self.bgTextChecker {
                checker = existing
            } else {
                let created = UITextChecker()
                self.bgTextChecker = created
                checker = created
            }

            let nsPrefix = prefix as NSString
            let fullRange = NSRange(location: 0, length: nsPrefix.length)
            let rawCompletions = checker.completions(
                forPartialWordRange: fullRange,
                in: prefix,
                language: language
            ) ?? []

            guard self.isCurrentSeq(seq) else { return }

            let locale = Locale(identifier: language)
            var merged: [String] = []
            var seen = Set<String>([prefix.lowercased(with: locale)])

            for w in existingWords {
                let key = w.lowercased(with: locale)
                if seen.insert(key).inserted {
                    merged.append(w)
                }
            }
            for cand in rawCompletions.prefix(6) where merged.count < 2 {
                let formatted = EnglishAssist.matchCase(of: cand, to: prefix)
                let key = formatted.lowercased(with: locale)
                if seen.insert(key).inserted {
                    merged.append(formatted)
                }
            }
            guard !merged.isEmpty else { return }

            var items: [EnglishSuggestionItem] = [
                EnglishSuggestionItem(
                    word: prefix,
                    displayText: "\"\(prefix)\"",
                    isVerbatim: true,
                    isPrimary: false
                ),
            ]
            for (idx, w) in merged.prefix(2).enumerated() {
                items.append(EnglishSuggestionItem(
                    word: w,
                    displayText: w,
                    isVerbatim: false,
                    isPrimary: idx == 0,
                    appendSpaceOnCommit: !manualSet.contains(w)
                ))
            }
            let result = EnglishSuggestionResult(prefix: prefix, items: items)
            DispatchQueue.main.async { [weak self] in
                guard let self, self.isCurrentSeq(seq) else { return }
                completion(result)
            }
        }
    }
}
