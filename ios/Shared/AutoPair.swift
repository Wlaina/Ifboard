import Foundation

/// 成对符号自动补全：打「（」补上「）」，光标停在中间。规则与安卓 AutoPair.kt 相同。
/// 只管该不该补、该补什么，不碰输入框，方便测试。
struct AutoPair {
    enum Step: Equatable {
        /// 照原样输入
        case plain
        /// 输入 `open`，后面补上 `close`，光标停在中间
        case open(Character, Character)
        /// 右半边已经替用户补过了：光标跳到它后面
        case close
    }

    private static let maxDepth = 16
    private static let curly: [(Character, Character)] = [("“", "”"), ("‘", "’")]
    private static let brackets: [Character: Character] = [
        "(": ")", "[": "]", "{": "}",
        "（": "）", "［": "］", "｛": "｝", "【": "】", "〔": "〕",
        "《": "》", "〈": "〉", "「": "」", "『": "』",
    ]
    private static let closers: Set<Character> = Set(brackets.values).union(["”", "’", "\""])
    private static let all: Set<Character> = Set(brackets.keys).union(closers).union(["“", "‘"])

    /// 替用户补上、还没走出去的右半边，最里层的在最后
    private var pending: [Character] = []

    var idle: Bool { pending.isEmpty }

    static func concerns(_ c: Character) -> Bool { all.contains(c) }

    mutating func reset() { pending.removeAll() }

    /// - Parameters:
    ///   - before: 光标前面的文字
    ///   - next: 光标后面的第一个字
    mutating func onType(_ mark: Character, before: String, next: Character?) -> Step {
        let step = decide(mark, before: before, next: next)
        switch step {
        case .open(_, let close):
            if pending.count >= Self.maxDepth { pending.removeFirst() }
            pending.append(close)
        case .close:
            pending.removeLast()
        case .plain:
            break
        }
        return step
    }

    /// 光标正夹在刚补好的一对中间：退格要把两个一起删掉
    mutating func onBackspace(before: Character?, after: Character?) -> Bool {
        guard let close = pending.last, after == close, let before, Self.closer(of: before) == close else { return false }
        pending.removeLast()
        return true
    }

    private func decide(_ mark: Character, before: String, next: Character?) -> Step {
        let line = before.split(separator: "\n", omittingEmptySubsequences: false).last ?? ""
        let prev = line.last
        let filled = next != nil && next == pending.last
        if let (open, close) = Self.curly.first(where: { mark == $0.0 || mark == $0.1 }) {
            // don’t：夹在英文字母后面的是撇号
            if open == "‘", Self.isAsciiWord(prev) { return .plain }
            if filled, next == close { return .close }
            // 中文方案轮流给出左右引号，补全以后会对不上号，按前面有没有没关上的来定
            let unclosed = line.filter { $0 == open }.count > line.filter { $0 == close }.count
            return unclosed || !Self.roomy(next) ? .plain : .open(open, close)
        }
        if mark == "\"" {
            if filled, next == "\"" { return .close }
            // 27" 是英寸；前面有没关上的，这个就是来关的
            if Self.isAsciiWord(prev) || line.filter({ $0 == "\"" }).count % 2 == 1 || !Self.roomy(next) { return .plain }
            return .open("\"", "\"")
        }
        if let close = Self.brackets[mark] {
            // :( 和 =( 是表情
            let face = mark == "(" && prev.map { ":;=".contains($0) } == true
            return face || !Self.roomy(next) ? .plain : .open(mark, close)
        }
        return filled && next == mark ? .close : .plain
    }

    /// 后面紧跟着字，多半是想把已有的文字括起来，不替他补
    private static func roomy(_ next: Character?) -> Bool {
        guard let next else { return true }
        return next.isWhitespace || closers.contains(next) || "，。、；：？！…—,.;:?!".contains(next)
    }

    private static func isAsciiWord(_ c: Character?) -> Bool {
        guard let c else { return false }
        return c.isASCII && (c.isLetter || c.isNumber)
    }

    private static func closer(of open: Character) -> Character? {
        brackets[open] ?? curly.first { $0.0 == open }?.1 ?? (open == "\"" ? "\"" : nil)
    }
}
