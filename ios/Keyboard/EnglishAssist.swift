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

    func clearLastCorrection() {
        lastCorrection = nil
    }

    /// 任意非空格/非退格输入后重置双击空格计时与撤销记录
    func onOtherKeyInput() {
        lastSpaceTimestamp = 0
        lastCorrection = nil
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

    func handleSpace(proxy: UITextDocumentProxy, isAsciiMode: Bool) -> SpaceResult {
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

        // 2. 空格自动拼写更正（对齐安卓 EnglishAssist.kt:98-169）
        if SharedSettings.shared.englishAutoCorrect, allows {
            if let word = extractTrailingEnglishWord(from: before),
               let fixed = spellCorrect(word: word) {
                for _ in 0..<word.count {
                    proxy.deleteBackward()
                }
                proxy.insertText(fixed + " ")
                lastCorrection = (word, fixed)
                return .handledAutoCorrect
            }
        }

        return .passThrough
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

    private func spellCorrect(word: String) -> String? {
        let nsWord = word as NSString
        let fullRange = NSRange(location: 0, length: nsWord.length)
        let misspelled = textChecker.rangeOfMisspelledWord(
            in: word,
            range: fullRange,
            startingAt: 0,
            wrap: false,
            language: "en_US"
        )
        guard misspelled.location != NSNotFound, misspelled.length == nsWord.length else {
            return nil
        }
        guard var fixed = textChecker.guesses(forWordRange: misspelled, in: word, language: "en_US")?.first else {
            return nil
        }
        if fixed.caseInsensitiveCompare(word) == .orderedSame || fixed.contains(" ") {
            return nil
        }
        if let first = word.first, first.isUppercase, let fixedFirst = fixed.first {
            fixed = String(fixedFirst).uppercased() + fixed.dropFirst()
        }
        return fixed
    }

    private func isWordChar(_ c: Character) -> Bool {
        isAsciiLetter(c) || c == "'"
    }

    private func isAsciiLetter(_ c: Character) -> Bool {
        guard let scalar = c.unicodeScalars.first, c.unicodeScalars.count == 1 else { return false }
        let v = scalar.value
        return (v >= 65 && v <= 90) || (v >= 97 && v <= 122)
    }
}
