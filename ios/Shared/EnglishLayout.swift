import Foundation

/// 英文键盘可选布局（对齐安卓 `EnglishLayout.kt`）：
/// - `qwerty`：标准 4 行 QWERTY（默认）
/// - `clearFlow`：ClearFlow 5×6 英文滑行优化布局（Public Domain）
/// - `kasroz`：KASROZ 5×6 英文滑行优化布局（FUTO，Apache-2.0，仅取字母排列）
/// 只影响英文模式，中文（全拼 / 各双拼方案）始终保持 QWERTY。
public enum EnglishLayout: String, CaseIterable, Identifiable, Equatable, Hashable {
    case qwerty = "qwerty"
    case clearFlow = "clearflow"
    case kasroz = "kasroz"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .qwerty: return "QWERTY（默认）"
        case .clearFlow: return "ClearFlow（适合滑行）"
        case .kasroz: return "KASROZ（适合滑行）"
        }
    }

    public var shortName: String {
        switch self {
        case .qwerty: return "QWERTY"
        case .clearFlow: return "ClearFlow"
        case .kasroz: return "KASROZ"
        }
    }

    /// 是否为 5×6 英文滑行专用布局
    public var isFiveRowGlideLayout: Bool {
        self != .qwerty
    }

    /// 字母行排列（小写，按行从上到下、行内从左到右）
    public var letterRows: [String] {
        switch self {
        case .qwerty:
            return ["qwertyuiop", "asdfghjkl", "zxcvbnm"]
        case .clearFlow:
            return ["qwcj", "yohevu", "xrtalb", "fsindz", "pmgk"]
        case .kasroz:
            return ["gdnm", "kasroz", "hetiuf", "yclpbq", "wvxj"]
        }
    }

    /// 5×6 滑行布局下两侧功能键与字母键的宽度比例（对齐安卓 `EnglishLayout.SIDE / LETTER`）
    public static let sideWeight: Double = 0.14
    public static let letterWeight: Double = 0.12

    /// 5×6 滑行布局的 26 个默认下滑符号（按从左到右、从上到下顺序先给数字 1~0 再给符号，对齐安卓 `EnglishLayout.SwipeSymbols`）
    public static let glideSwipeSymbols: [String] = Array("1234567890@#*+-=/()':\"&_~\\").map(String.init)

    /// 返回每一行的 `(字母, 默认下滑符号)` 列表
    public func letterRowsWithSwipeSymbols() -> [[(letter: String, swipe: String)]] {
        switch self {
        case .qwerty:
            return [
                [("q", "1"), ("w", "2"), ("e", "3"), ("r", "4"), ("t", "5"),
                 ("y", "6"), ("u", "7"), ("i", "8"), ("o", "9"), ("p", "0")],
                [("a", "@"), ("s", "*"), ("d", "+"), ("f", "-"), ("g", "="),
                 ("h", "/"), ("j", "#"), ("k", "("), ("l", ")")],
                [("z", "'"), ("x", ":"), ("c", "\""), ("v", "?"), ("b", "!"), ("n", "~"), ("m", "\\")],
            ]
        case .clearFlow, .kasroz:
            var symIdx = 0
            return letterRows.map { row in
                row.map { ch in
                    let sym = symIdx < Self.glideSwipeSymbols.count ? Self.glideSwipeSymbols[symIdx] : ""
                    symIdx += 1
                    return (String(ch), sym)
                }
            }
        }
    }
}
