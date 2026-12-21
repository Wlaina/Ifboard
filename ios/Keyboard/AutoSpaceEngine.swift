import UIKit

/// 对齐安卓 `FcitxInputMethodService.kt` 的「输入 . 或 , 后自动加空格」引擎：
/// - 开关关闭时直接放行（默认关闭，与安卓一致）
/// - 保护小数点与千分位（3.14、1,000）、行首与空白后（.net）、单字母缩写（e.g.、U.S.）
/// - 排除密码/邮箱/网址/数字/账号类输入框，以及含 @ / : \、www/http 开头、多段域名（mail.google.）的文本
/// - 刚补完空格后紧接再按空格会被吞掉；紧接标点 `.,;:!?)]}'"` 时先收回空格再插入标点
/// - 网址后缀边打边判断（com / org / cn 等 43 个全小写或首字母大写；net / info / tv / cc 仅小写）：
///   一凑成后缀立刻撤回空格并转小写（ab.com）；继续输入不再是后缀（ab.come）立刻补回空格并恢复原大写
final class AutoSpaceEngine {
    /// 判断是否在输入邮箱 / 账号时往前看的字符数
    private static let accountScanChars = 200
    /// 自动空格后紧接这些标点时先收回空格，让标点贴紧前文
    private static let autoSpaceGluePunct = Set<Character>(".,;:!?)]}'\"")

    /// 网址后缀：都不是英文单词，句首大写的「Com」也认
    private static let domainTlds: Set<String> = [
        "com", "org", "edu", "gov", "mil", "io", "cn", "hk", "tw", "jp", "kr", "uk", "de", "fr", "nl", "ru",
        "hu", "pl", "se", "ch", "au", "ca", "eu", "xyz", "icu", "biz", "cz", "sk", "ro", "gr", "pt", "br",
        "mx", "nz", "sg", "vn", "ua", "tr", "dk", "fi", "ie", "il", "za", "ae",
    ]

    /// 也是英文单词的后缀：只认全小写
    private static let domainTldsLowerOnly: Set<String> = ["net", "info", "tv", "cc"]

    /// 刚自动补在 `.` / `,` 后的空格对应的上下文指纹（以 `. ` 或 `, ` 结尾）
    private var autoSpaceFingerprint: String?
    /// 句点自动空格前最多 8 个字符的锚点指纹，用于无绝对光标偏移的 iOS 代理上精准核对光标未挪走
    private var dotAnchorPrefix: String?
    /// 已因为网址后缀撤回了那个空格（`ab.com`）
    private var dotSpaceJoined = false
    /// 撤回时后缀首字母是大写（句首自动大写成的 `Com`）：补回空格时恢复大写
    private var dotSpaceJoinedCap = false

    func reset() {
        autoSpaceFingerprint = nil
        resetDomainTracking()
    }

    func resetDomainTracking() {
        dotAnchorPrefix = nil
        dotSpaceJoined = false
        dotSpaceJoinedCap = false
    }

    /// 退格或光标移动时：清掉“刚补空格”状态；网址追踪仍靠上下文指纹自动校验是否依然吻合
    func onBackspaceOrCursorMove() {
        autoSpaceFingerprint = nil
    }

    /// 检查用户紧接着按下的空格是否应当被吞掉（刚自动补完空格且光标仍在原处）
    func shouldSwallowFollowingSpace(proxy: UITextDocumentProxy, enabled: Bool) -> Bool {
        guard enabled, let fp = autoSpaceFingerprint else {
            autoSpaceFingerprint = nil
            return false
        }
        autoSpaceFingerprint = nil
        resetDomainTracking()
        let before = proxy.documentContextBeforeInput ?? ""
        return before.hasSuffix(fp)
    }

    /// 核心入口：传入即将插入的文本 `text` 与当前是否启用开关；
    /// - 返回 `nil` 表示本次提交被吞掉（紧跟自动空格又输入了空格）
    /// - 返回非空字符串表示最终应调用 `proxy.insertText(...)` 的内容（必要时内部已先调用 `deleteBackward` 收回/改写前文）
    func processCommit(
        _ text: String,
        proxy: UITextDocumentProxy,
        enabled: Bool,
        isAsciiMode: Bool
    ) -> String? {
        let prevFingerprint = autoSpaceFingerprint
        autoSpaceFingerprint = nil

        guard enabled, !text.isEmpty else {
            resetDomainTracking()
            return text
        }

        // 1. 句点自动空格之后正在输入字母：边打边判断网址后缀（仅当光标仍停在锚点处且本次提交为纯 ASCII 字母）
        if dotAnchorPrefix != nil {
            if let rewritten = trackDomainWord(text, proxy: proxy, isAsciiMode: isAsciiMode) {
                return rewritten
            }
            if Self.isAsciiWord(text) && dotAnchorPrefix != nil {
                return text
            }
        }

        // 快路径：前面没有自动空格、这次也不是句点逗号时什么都不用做，免得每打一个字母都跨进程读一次前文
        if prevFingerprint == nil, let last = text.last, last != ".", last != "," {
            return text
        }

        var before = proxy.documentContextBeforeInput ?? ""

        // 2. 紧跟自动空格：吞掉重复空格，或遇到贴紧标点先收回空格
        if let fp = prevFingerprint, before.hasSuffix(fp) {
            if text == " " {
                return nil
            }
            if let first = text.first, Self.autoSpaceGluePunct.contains(first), before.hasSuffix(" ") {
                proxy.deleteBackward()
                before.removeLast()
            }
        }

        guard let mark = text.last, (mark == "." || mark == ",") else {
            return text
        }
        guard editorAllowsAutoSpace(proxy) else {
            return text
        }

        // 3. 取标点前两个字符：光标前文本 + 本次提交去掉末尾标点的前缀
        let prefixInCommit = String(text.dropLast())
        let combinedBeforeMark = before + prefixInCommit
        let tail = Array(combinedBeforeMark.suffix(2))
        let prev = tail.last
        let prev2: Character? = tail.count >= 2 ? tail[0] : nil

        // 小数点 / 千分位（3.14、1,000）、行首或空白后（.net）不加
        guard let prevChar = prev,
              !Self.isDigit(prevChar),
              !prevChar.isWhitespace else {
            return text
        }

        // 正在输入邮箱 / 网址 / 账号时不加
        if looksLikeAccountText(combinedBeforeMark) {
            return text
        }

        // 句点前只有单个 ASCII 字母（e.g. / U.S. / J. K.）不加；逗号不受此限
        if mark == ".",
           Self.isAsciiLetter(prevChar),
           (prev2 == nil || !Self.isLetter(prev2!)) {
            return text
        }

        let result = text + " "
        let afterTail = combinedBeforeMark + result
        autoSpaceFingerprint = String(afterTail.suffix(10))
        resetDomainTracking()
        if mark == "." {
            dotAnchorPrefix = String(combinedBeforeMark.suffix(8))
        }
        return result
    }

    // MARK: 网址后缀边打边撤回 / 非后缀补回

    private func trackDomainWord(
        _ text: String,
        proxy: UITextDocumentProxy,
        isAsciiMode: Bool
    ) -> String? {
        guard let anchor = dotAnchorPrefix, !anchor.isEmpty else { return nil }

        // 输入了字母以外的内容（空格、标点、数字、汉字）：该词结束
        guard Self.isAsciiWord(text) else {
            resetDomainTracking()
            return nil
        }

        // 中文模式仅在英文/直通场景或单词后缀匹配时处理，避免干扰正常拼音上屏
        let before = proxy.documentContextBeforeInput ?? ""
        let existing = extractExistingWord(from: before, anchor: anchor, joined: dotSpaceJoined)
        guard let existingWord = existing else {
            resetDomainTracking()
            return nil
        }

        let word = existingWord + text
        if !dotSpaceJoined {
            // 中文模式下若一次提交整词（如候选词）且不是后缀，也仅在英文模式继续等；单字母可继续等
            if !isAsciiMode && text.count > 1 && !Self.isDomainTld(word) {
                resetDomainTracking()
                return nil
            }
            guard Self.isDomainTld(word) else {
                return nil
            }
            // 凑成后缀：撤回空格并将后缀转小写
            dotSpaceJoinedCap = word.first?.isUppercase == true
            dotSpaceJoined = true
            deleteCharacters(existingWord.count + 1, on: proxy)
            return word.lowercased()
        }

        // 当前已撤回空格（如 ab.com）：若继续打字母后仍是后缀（如 co -> com），保持连接并小写
        if Self.isDomainTld(word.lowercased()) {
            return text.lowercased()
        }

        // 不再是后缀（come / computer）：补回空格并恢复原首字母大写
        dotSpaceJoined = false
        let restored: String
        if dotSpaceJoinedCap, let first = existingWord.first {
            restored = String(first).uppercased() + existingWord.dropFirst()
        } else {
            restored = existingWord
        }
        dotSpaceJoinedCap = false
        deleteCharacters(existingWord.count, on: proxy)
        return " " + restored + text
    }

    /// 核对光标前文本末尾是否严格匹配 `<anchor>. <existing>`（撤回前）或 `<anchor>.<existing>`（撤回后），
    /// 并提取 `existing`（0...12 位 ASCII 字母）；不匹配返回 nil。
    private func extractExistingWord(from before: String, anchor: String, joined: Bool) -> String? {
        let chars = Array(before)
        var wordChars: [Character] = []
        var idx = chars.count - 1
        while idx >= 0 && Self.isAsciiLetter(chars[idx]) && wordChars.count <= 12 {
            wordChars.append(chars[idx])
            idx -= 1
        }
        if wordChars.count > 12 { return nil }
        let existing = String(wordChars.reversed())
        let prefixPart = String(chars[0..<(idx + 1)])

        if joined {
            guard prefixPart.hasSuffix(anchor + ".") else { return nil }
            guard let beforeDot = anchor.last, Self.isLetterOrDigit(beforeDot) else { return nil }
            return existing
        } else {
            guard prefixPart.hasSuffix(anchor + ". ") else { return nil }
            guard let beforeDot = anchor.last, Self.isLetterOrDigit(beforeDot) else { return nil }
            return existing
        }
    }

    private func deleteCharacters(_ count: Int, on proxy: UITextDocumentProxy) {
        guard count > 0 else { return }
        for _ in 0..<count {
            proxy.deleteBackward()
        }
    }

    // MARK: 输入框与文本特征判定

    /// 对齐安卓 `editorAllowsAutoSpace()`：
    /// iOS `UITextDocumentProxy` 不暴露 hintText 与 multiLine 标志，这里结合密码框、键盘类型、
    /// textContentType 以及「同时禁用纠错与大写」特征排除账号/邮箱/密码/网址/数字输入框。
    private func editorAllowsAutoSpace(_ proxy: UITextDocumentProxy) -> Bool {
        if proxy.isSecureTextEntry == true {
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
                contentType == .URL ||
                contentType == .telephoneNumber {
                return false
            }
        }
        // 登录/账号/代码框通常会同时关闭自动纠错与自动大写，而聊天框/备忘录不会同时关闭两项
        if proxy.autocorrectionType == .no && proxy.autocapitalizationType == .none {
            return false
        }
        return true
    }

    /// 对齐安卓 `looksLikeAccountText()` 的 token 级检测：
    /// 当前词（上一个空白之后）含 `@` / `/` / `:` / `\`，或 `www` / `http` 开头，或已含 `.` 且尾段 ≥2 字母/数字/连字符。
    private func looksLikeAccountText(_ beforeMark: String) -> Bool {
        let scan = String(beforeMark.suffix(Self.accountScanChars))
        var tokenChars: [Character] = []
        for ch in scan.reversed() {
            if ch.isWhitespace { break }
            tokenChars.append(ch)
        }
        let token = String(tokenChars.reversed())
        if token.isEmpty { return false }

        if token.contains(where: { $0 == "@" || $0 == "/" || $0 == ":" || $0 == "\\" }) {
            return true
        }
        let lower = token.lowercased()
        if lower.hasPrefix("www") || lower.hasPrefix("http") {
            return true
        }
        if token.count >= 3, let dotIdx = token.lastIndex(of: ".") {
            let afterDot = token[token.index(after: dotIdx)...]
            if afterDot.count >= 2 && afterDot.allSatisfy({ Self.isLetterOrDigit($0) || $0 == "-" }) {
                return true
            }
        }
        return false
    }

    // MARK: 字符工具

    static func isAsciiWord(_ s: String) -> Bool {
        !s.isEmpty && s.allSatisfy(isAsciiLetter)
    }

    static func isDomainTld(_ word: String) -> Bool {
        guard isAsciiWord(word) else { return false }
        let lower = word.lowercased()
        let firstUpper = word.first?.isUppercase == true
        let rest = word.dropFirst()
        let capitalized = firstUpper && String(rest) == String(rest).lowercased()
        if domainTlds.contains(lower) {
            return word == lower || capitalized
        }
        if domainTldsLowerOnly.contains(lower) {
            return word == lower
        }
        return false
    }

    private static func isAsciiLetter(_ c: Character) -> Bool {
        guard let scalar = c.unicodeScalars.first, c.unicodeScalars.count == 1 else { return false }
        let v = scalar.value
        return (v >= 65 && v <= 90) || (v >= 97 && v <= 122)
    }

    private static func isDigit(_ c: Character) -> Bool {
        c.isNumber || (c.asciiValue.map { $0 >= 48 && $0 <= 57 } ?? false)
    }

    private static func isLetter(_ c: Character) -> Bool {
        c.isLetter
    }

    private static func isLetterOrDigit(_ c: Character) -> Bool {
        c.isLetter || isDigit(c)
    }
}
