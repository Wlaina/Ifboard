import CoreGraphics
import Foundation

// MARK: - #10–#12 更新提醒策略（GitHub Releases + 红点/横幅 + 跳过此版本）

/// 更新检查与提醒策略（纯 Foundation，便于单测；iOS 不做应用内自动安装，仅跳转 Release 页）
public enum UpdateReminderPolicy {
    public static let releasesPageURL = "https://github.com/Wlaina/Ifboard/releases"
    public static let latestReleaseAPIURL = "https://api.github.com/repos/Wlaina/Ifboard/releases/latest"

    /// 去掉版本号前后的空白及前缀 `v` / `V`
    public static func normalizeVersion(_ raw: String) -> String {
        raw.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "vV"))
    }

    /// 语义化版本比较：`a > b` 返回 true（兼容 `1.7.7`、`v1.7.8`、`1.7.8-beta1` 等格式）
    public static func compareSemVer(_ a: String, isNewerThan b: String) -> Bool {
        let na = normalizeVersion(a)
        let nb = normalizeVersion(b)
        guard !na.isEmpty else { return false }
        let pa = na.split(separator: ".").compactMap { Int($0.prefix(while: \.isNumber)) }
        let pb = nb.split(separator: ".").compactMap { Int($0.prefix(while: \.isNumber)) }
        let n = max(pa.count, pb.count)
        guard n > 0 else { return false }
        for i in 0..<n {
            let va = i < pa.count ? pa[i] : 0
            let vb = i < pb.count ? pb[i] : 0
            if va != vb { return va > vb }
        }
        return false
    }

    /// 返回当前应当展示红点/横幅提醒的新版本号；无新版本、已关闭自动检查或已被用户跳过时返回 nil
    public static func visibleVersion(
        foundVersion: String,
        currentVersion: String,
        skippedVersion: String,
        autoCheckEnabled: Bool
    ) -> String? {
        guard autoCheckEnabled else { return nil }
        let found = normalizeVersion(foundVersion)
        let current = normalizeVersion(currentVersion)
        let skipped = normalizeVersion(skippedVersion)
        guard !found.isEmpty, compareSemVer(found, isNewerThan: current) else { return nil }
        if !skipped.isEmpty && found == skipped {
            return nil
        }
        return found
    }

    /// 对应版本的 GitHub Release 页面地址
    public static func releaseURLString(for version: String) -> String {
        let clean = normalizeVersion(version)
        guard !clean.isEmpty else { return releasesPageURL }
        return "\(releasesPageURL)/tag/v\(clean)"
    }
}

// MARK: - 候选字号与粗细

/// 候选词字重（默认标准，与老用户视觉一致）
public enum CandidateFontWeight: String, CaseIterable, Identifiable, Equatable {
    case light
    case regular
    case medium
    case semibold

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .light: return "细体"
        case .regular: return "标准（默认）"
        case .medium: return "中等"
        case .semibold: return "粗体"
        }
    }
}

/// 候选字号及联动尺寸计算（纯计算，便于单测）
public enum CandidateFontMetrics {
    public static let defaultSize: Int = 20
    public static let minSize: Int = 14
    public static let maxSize: Int = 28

    public static func clampedSize(_ raw: Int) -> Int {
        min(maxSize, max(minSize, raw))
    }

    /// 拼音/错音注释字号随主字号温和缩放，默认 20pt 时保持 11pt
    public static func commentSize(for mainSize: Int) -> CGFloat {
        let s = clampedSize(mainSize)
        if s == defaultSize { return 11 }
        return max(9, min(15, round(CGFloat(s) * 0.55)))
    }

    /// 展开候选网格行高，默认 20pt 时保持 42pt，放大字号时避免上下裁切
    public static func gridRowHeight(for mainSize: Int) -> CGFloat {
        let s = clampedSize(mainSize)
        return max(42, ceil(CGFloat(s) * 2.1))
    }
}

// MARK: - 拆分符号/数字键与 #9 形状选项

/// 拆分后的符号键 / 数字键角色
public enum SplitKeyTarget: Equatable {
    case symbols
    case numbers

    public var label: String {
        switch self {
        case .symbols: return "符"
        case .numbers: return "123"
        }
    }
}

/// 纯 Foundation 圆角位掩码（键盘侧映射到 UIRectCorner）
public struct SplitKeyCornerMask: OptionSet, Equatable {
    public let rawValue: UInt

    public init(rawValue: UInt) {
        self.rawValue = rawValue
    }

    public static let topLeft = SplitKeyCornerMask(rawValue: 1 << 0)
    public static let topRight = SplitKeyCornerMask(rawValue: 1 << 1)
    public static let bottomLeft = SplitKeyCornerMask(rawValue: 1 << 2)
    public static let bottomRight = SplitKeyCornerMask(rawValue: 1 << 3)
    public static let all: SplitKeyCornerMask = [.topLeft, .topRight, .bottomLeft, .bottomRight]
}

/// 拆分后「符」「123」两键的圆角形状（对齐 1.7.5 + 1.7.6 #9）
public enum SplitKeyShape: String, CaseIterable, Identifiable, Equatable {
    /// 跟随普通字母键圆角
    case follow
    /// 胶囊形（全圆角）
    case pill
    /// 仅左侧圆角（#9）
    case leftRounded = "left_rounded"
    /// 仅外侧底角圆（#9）
    case outerBottomRounded = "outer_bottom_rounded"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .follow: return "跟随按键圆角（默认）"
        case .pill: return "胶囊形"
        case .leftRounded: return "仅左圆"
        case .outerBottomRounded: return "仅外侧底角圆"
        }
    }

    /// 返回拆分键中左侧键或右侧键的 `(isPill, cornerMask)`；`cornerMask == nil` 表示四角按常规圆角绘制
    public func cornerSpec(isLeftKey: Bool) -> (isPill: Bool, mask: SplitKeyCornerMask?) {
        switch self {
        case .follow:
            return (false, nil)
        case .pill:
            return (true, nil)
        case .leftRounded:
            return isLeftKey ? (false, [.topLeft, .bottomLeft]) : (false, [])
        case .outerBottomRounded:
            return isLeftKey ? (false, [.bottomLeft]) : (false, [])
        }
    }
}

public enum SplitSymbolNumberLayout {
    /// 默认左「符」右「123」；开启互换后左「123」右「符」
    public static func order(swapped: Bool) -> (left: SplitKeyTarget, right: SplitKeyTarget) {
        swapped ? (.numbers, .symbols) : (.symbols, .numbers)
    }
}

// MARK: - 模糊音「原音优先」判定辅助（与 Rime Lua 滤镜保持一致规则）

/// 模糊音「原音优先」匹配规则（供单测核验，规则与 `RimeData/lua/fuzzy_exact_first_filter.lua` 对齐）
public enum FuzzyExactFirstPolicy {
    public struct Candidate: Equatable {
        public let text: String
        public let fullPinyin: String

        public init(text: String, fullPinyin: String) {
            self.text = text
            self.fullPinyin = fullPinyin
        }
    }

    /// 将拼音串规范化为连续小写纯字母（去掉空格、分词符与方括号）
    public static func normalizePinyin(_ raw: String) -> String {
        raw.lowercased().filter { ch in
            ch >= "a" && ch <= "z"
        }
    }

    /// 全拼场景下判断候选拼音是否精确命中用户输入（无模糊音改写）
    public static func isExactFullPinyinMatch(typedRaw: String, candidatePinyin: String) -> Bool {
        let typed = normalizePinyin(typedRaw)
        let cand = normalizePinyin(candidatePinyin)
        guard !typed.isEmpty, !cand.isEmpty else { return false }
        return typed == cand
    }

    /// 在开启「原音优先」时，把顶部窗口内精确命中原音的候选提到模糊音候选之前（保持各自内部相对顺序）
    public static func reorderFullPinyin(
        _ candidates: [Candidate],
        typedRaw: String,
        enabled: Bool,
        windowSize: Int = 24
    ) -> [Candidate] {
        guard enabled, !candidates.isEmpty, !normalizePinyin(typedRaw).isEmpty else {
            return candidates
        }
        let splitAt = min(candidates.count, max(1, windowSize))
        let head = candidates[..<splitAt]
        var exact: [Candidate] = []
        var fuzzy: [Candidate] = []
        exact.reserveCapacity(splitAt)
        fuzzy.reserveCapacity(splitAt)
        for item in head {
            if isExactFullPinyinMatch(typedRaw: typedRaw, candidatePinyin: item.fullPinyin) {
                exact.append(item)
            } else {
                fuzzy.append(item)
            }
        }
        guard !exact.isEmpty, !fuzzy.isEmpty else { return candidates }
        return exact + fuzzy + Array(candidates[splitAt...])
    }
}
