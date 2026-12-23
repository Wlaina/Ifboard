import Foundation

/// 字母键下滑自定义命令（只保留 iOS 键盘扩展真正可执行的操作，不做假按钮）。
/// `rawValue` 与安卓 `KeySwipeCommand.id` 保持一致，便于序列化格式互通。
public enum KeySwipeCommand: String, CaseIterable, Identifiable, Equatable, Hashable {
    case copy = "copy"
    case cut = "cut"
    case paste = "paste"
    case undo = "undo"
    case redo = "redo"
    case lineStart = "line_start"
    case lineEnd = "line_end"
    case deleteAll = "delete_all"
    case toggleAscii = "toggle_ascii"
    case clipboard = "clipboard"
    case emoji = "emoji"
    case textEditing = "text_editing"
    case translate = "translate"
    case oneHanded = "one_handed"
    case switchInputMethod = "switch_im"
    case hideKeyboard = "hide"
    case settings = "settings"
    /// 滑了也不起作用，不输入符号
    case none = "none"

    public var id: String { rawValue }

    /// 键帽右上角与按键预览气泡里显示的简短名字（2 字）
    public var short: String {
        switch self {
        case .copy: return "复制"
        case .cut: return "剪切"
        case .paste: return "粘贴"
        case .undo: return "撤销"
        case .redo: return "重做"
        case .lineStart: return "行首"
        case .lineEnd: return "行尾"
        case .deleteAll: return "清空"
        case .toggleAscii: return "中英"
        case .clipboard: return "剪贴"
        case .emoji: return "表情"
        case .textEditing: return "编辑"
        case .translate: return "翻译"
        case .oneHanded: return "单手"
        case .switchInputMethod: return "切换"
        case .hideKeyboard: return "收起"
        case .settings: return "设置"
        case .none: return ""
        }
    }

    /// 设置页选项里显示的完整说明名
    public var label: String {
        switch self {
        case .copy: return "复制"
        case .cut: return "剪切"
        case .paste: return "粘贴"
        case .undo: return "撤销"
        case .redo: return "重做"
        case .lineStart: return "光标移到行首"
        case .lineEnd: return "光标移到行尾"
        case .deleteAll: return "清空输入框"
        case .toggleAscii: return "切换中 / 英文"
        case .clipboard: return "打开剪贴板"
        case .emoji: return "打开表情"
        case .textEditing: return "打开文本编辑"
        case .translate: return "打开翻译"
        case .oneHanded: return "开关单手模式"
        case .switchInputMethod: return "切换下一个输入法"
        case .hideKeyboard: return "收起键盘"
        case .settings: return "打开 Ifboard 设置"
        case .none: return "无动作"
        }
    }
}

/// 单个字母键绑定的下滑动作：系统命令或自定义文字
public enum KeySwipeBinding: Equatable, Hashable {
    case command(KeySwipeCommand)
    case text(String)

    /// 键帽小字与气泡中显示的短文本（自定义文字最多取首行前 4 字符）
    public var short: String {
        switch self {
        case .command(let cmd):
            return cmd.short
        case .text(let s):
            let firstLine = s.split(separator: "\n", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? s
            if firstLine.count <= 4 {
                return firstLine
            }
            return String(firstLine.prefix(3)) + "…"
        }
    }

    /// 设置页摘要文案
    public var label: String {
        switch self {
        case .command(let cmd):
            return cmd.label
        case .text(let s):
            return "输入文字：" + s.replacingOccurrences(of: "\n", with: " ")
        }
    }
}

/// 字母键下滑动作序列化、解析与推荐配置（纯 Foundation，与安卓 `KeySwipeActions.kt` 存储格式一致）。
/// 存储格式：每行 `<小写字母>=<命令 id | text:转义文字>`，按字母升序排列，`\n` 分隔。
public enum KeySwipeActions {
    public static let textPrefix = "text:"

    /// 一键套用的推荐配置（均使用 iOS 键盘扩展真实支持的命令）：
    /// Z 撤销、X 剪切、C 复制、V 粘贴、A 光标到行首、E 光标到行尾
    public static let recommended: [Character: KeySwipeBinding] = [
        "a": .command(.lineStart),
        "e": .command(.lineEnd),
        "z": .command(.undo),
        "x": .command(.cut),
        "c": .command(.copy),
        "v": .command(.paste),
    ]

    /// QWERTY 字母键默认下滑输入的符号（供设置页展示「默认：输入 …」）
    public static let defaultSymbols: [Character: String] = [
        "q": "1", "w": "2", "e": "3", "r": "4", "t": "5",
        "y": "6", "u": "7", "i": "8", "o": "9", "p": "0",
        "a": "@", "s": "*", "d": "+", "f": "-", "g": "=",
        "h": "/", "j": "#", "k": "(", "l": ")",
        "z": "'", "x": ":", "c": "\"", "v": "?", "b": "!", "n": "~", "m": "\\",
    ]

    /// 序列化为与安卓 `KeySwipeActions.serialize` 完全一致的文本格式
    public static func serialize(_ map: [Character: KeySwipeBinding]) -> String {
        var normalized: [Character: KeySwipeBinding] = [:]
        for (ch, binding) in map {
            guard let lower = normalizedAsciiLowercase(ch) else { continue }
            if case .text(let t) = binding, t.isEmpty { continue }
            normalized[lower] = binding
        }
        return normalized.keys.sorted().map { letter in
            let encoded: String
            switch normalized[letter]! {
            case .command(let cmd):
                encoded = cmd.rawValue
            case .text(let t):
                let escaped = unixNewlines(t)
                    .replacingOccurrences(of: "\\", with: "\\\\")
                    .replacingOccurrences(of: "\n", with: "\\n")
                encoded = textPrefix + escaped
            }
            return "\(letter)=\(encoded)"
        }.joined(separator: "\n")
    }

    /// 解析序列化文本；遇到不认识的动作（如其他平台专属命令或未来版本命令）与坏行直接忽略，绝不崩溃
    public static func parse(_ raw: String) -> [Character: KeySwipeBinding] {
        guard !raw.isEmpty else { return [:] }
        var out: [Character: KeySwipeBinding] = [:]
        let lines = unixNewlines(raw).split(separator: "\n", omittingEmptySubsequences: false)
        for line in lines {
            guard line.count >= 3 else { continue }
            let firstIdx = line.startIndex
            let secondIdx = line.index(after: firstIdx)
            let letter = line[firstIdx]
            guard isAsciiLowercase(letter), line[secondIdx] == "=" else { continue }

            let valueStart = line.index(after: secondIdx)
            let value = String(line[valueStart...])
            if value.hasPrefix(textPrefix) {
                let rawText = String(value.dropFirst(textPrefix.count))
                let decoded = unescape(rawText)
                guard !decoded.isEmpty else { continue }
                out[letter] = .text(decoded)
            } else if let cmd = KeySwipeCommand(rawValue: value) {
                out[letter] = .command(cmd)
            }
        }
        return out
    }

    /// 键盘上实际生效的动作；总开关关闭时一律返回 nil，字母键照旧输入符号
    public static func effectiveBinding(
        for letter: Character,
        enabled: Bool,
        bindings: [Character: KeySwipeBinding],
        restSilent: Bool = false
    ) -> KeySwipeBinding? {
        guard enabled, let lower = normalizedAsciiLowercase(letter) else { return nil }
        return bindings[lower] ?? (restSilent ? .command(.none) : nil)
    }

    /// Swift 把 `\r\n` 当成一个 Character，按 `\n` 拆分或替换都碰不到它，必须先统一换行
    private static func unixNewlines(_ s: String) -> String {
        s.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
    }

    private static func isAsciiLowercase(_ ch: Character) -> Bool {
        guard let ascii = ch.asciiValue else { return false }
        return ascii >= 97 && ascii <= 122
    }

    private static func normalizedAsciiLowercase(_ ch: Character) -> Character? {
        let s = String(ch).lowercased()
        guard s.count == 1, let c = s.first, isAsciiLowercase(c) else { return nil }
        return c
    }

    private static func unescape(_ s: String) -> String {
        var out = ""
        out.reserveCapacity(s.count)
        var i = s.startIndex
        while i < s.endIndex {
            let c = s[i]
            i = s.index(after: i)
            if c == "\\" && i < s.endIndex {
                let next = s[i]
                i = s.index(after: i)
                out.append(next == "n" ? "\n" : next)
            } else {
                out.append(c)
            }
        }
        return out
    }
}
