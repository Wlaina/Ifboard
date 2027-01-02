import CoreGraphics
import Foundation

/// 键盘剪贴板面板里的列表怎么排（和安卓 1.7.7「剪贴板列表显示」4 档一致）。
/// 默认「自动瀑布流」，老用户的样子不变
public enum ClipboardListMode: String, CaseIterable, Identifiable, Equatable {
    /// 自动瀑布流：两列，卡片高度跟着内容走（以前的样子）
    case auto
    /// 单列列表：一条一行，铺满整行
    case single
    /// 紧凑列表：一条一行，最多 2 行，图钉在右侧居中
    case compact
    /// 紧凑多列：手机竖屏 3 列、每条最多 3 行
    case compactGrid = "compact_grid"

    public var id: String { rawValue }
    public var displayName: String {
        switch self {
        case .auto: return "自动瀑布流（默认）"
        case .single: return "单列列表"
        case .compact: return "紧凑列表"
        case .compactGrid: return "紧凑多列"
        }
    }
}

/// 一种列表模式在某个面板宽度下的排法（纯计算，不碰界面，方便单测）
public struct ClipboardListLayout: Equatable {
    /// 左右内边距、列间距：与面板 `UICollectionViewFlowLayout` 保持一致
    public static let sideInset: CGFloat = 8
    public static let spacing: CGFloat = 6

    public let columns: Int
    /// 文字卡片最多显示几行
    public let textLines: Int
    /// 图钉放在右侧垂直居中（紧凑列表）；否则在右下角
    public let pinCentered: Bool
    /// 卡片高度固定（紧凑类），否则按内容在下限和上限之间变
    public let fixedHeight: Bool
    /// 紧凑类文字卡片固定高度（pt）；非固定模式为 nil
    public let fixedTextHeight: CGFloat?
    /// 图片卡片高度（pt）
    public let imageHeight: CGFloat

    public static func make(mode: ClipboardListMode, panelWidth: CGFloat) -> ClipboardListLayout {
        switch mode {
        case .auto:
            return ClipboardListLayout(
                columns: 2,
                textLines: 4,
                pinCentered: false,
                fixedHeight: false,
                fixedTextHeight: nil,
                imageHeight: 74
            )
        case .single:
            return ClipboardListLayout(
                columns: 1,
                textLines: 4,
                pinCentered: false,
                fixedHeight: false,
                fixedTextHeight: nil,
                imageHeight: 86
            )
        case .compact:
            return ClipboardListLayout(
                columns: 1,
                textLines: 2,
                pinCentered: true,
                fixedHeight: true,
                fixedTextHeight: 52,
                imageHeight: 56
            )
        case .compactGrid:
            // 手机竖屏 3 列；横屏、平板更宽，按每列约 150pt 多排几列，最多 6 列
            let columns = panelWidth < 500 ? 3 : min(6, max(4, Int(panelWidth / 150)))
            return ClipboardListLayout(
                columns: columns,
                textLines: 3,
                pinCentered: false,
                fixedHeight: true,
                fixedTextHeight: 66,
                imageHeight: 66
            )
        }
    }

    /// 单个卡片的宽度（最窄按 140pt 的可用宽度算，避免面板还没布局时出现负数）
    public func itemWidth(panelWidth: CGFloat) -> CGFloat {
        let gaps = Self.spacing * CGFloat(columns - 1)
        let available = max(140, panelWidth - Self.sideInset * 2 - gaps)
        return floor(available / CGFloat(columns))
    }
}

/// 中文九键回车键位置（对齐安卓 1.7.6 #18：默认右下角，可与第三行句号互换）
public enum T9ReturnPosition: String, CaseIterable, Identifiable, Equatable {
    /// 回车在右下角，句号在第三行末尾（默认，与 26 键、数字键盘一致）
    case bottomRight = "bottom_right"
    /// 回车在第三行末尾，句号在右下角（1.7.4 旧排法）
    case row3 = "row3"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .bottomRight: return "右下角（默认）"
        case .row3: return "第三行末尾（与句号互换）"
        }
    }
}

/// 退格键上滑清除动作判定（对齐安卓 1.7.6：正在打拼音时先清拼音，不误删输入框已上屏文字）
public enum BackspaceSwipeUpAction: Equatable {
    case clearPendingKeys
    case clearComposing
    case clearTranslate
    case clearField

    public static func decide(
        hasPendingKeys: Bool,
        isComposing: Bool,
        hasTranslateContent: Bool
    ) -> BackspaceSwipeUpAction {
        if hasPendingKeys { return .clearPendingKeys }
        if isComposing { return .clearComposing }
        if hasTranslateContent { return .clearTranslate }
        return .clearField
    }
}

/// 远端收到的剪贴板条目处理决策（含 #14 截图直入剪贴板与旧补发只进面板不丢弃，纯计算便于单测）
public enum RemoteClipApplyPolicy {
    /// 截图直接写入系统剪贴板的新鲜度窗口：2 分钟
    public static let screenshotFreshWindowMs: Int64 = 2 * 60 * 1000
    /// 允许的设备时钟正向偏差上限：1 分钟
    public static let maxFutureSkewMs: Int64 = 60 * 1000

    public enum Action: Equatable {
        /// 超过全局有效期（30 分钟）等，丢弃
        case ignore
        /// 只收入剪贴板历史面板，不覆写系统剪贴板
        case panelOnly
        /// 收入面板，且允许作为最新条目写入系统剪贴板
        case panelAndPasteboard
    }

    /// 决定单条远端内容（文字、复制图片或截图）的落点：
    /// - 超过 `freshWindowMs`（30 分钟）忽略；
    /// - 补发旧内容（`isReplay && clipTs <= lastClipTs`）只进面板不丢弃，不覆写剪贴板；
    /// - 截图（`isScreenshot == true`，即协议字段 `hist == "1"`）：
    ///   只有开着开关、非补发、2 分钟内且比当前剪贴板更新、且允许写系统剪贴板时才写入系统剪贴板；其余情况照旧进入面板；
    /// - `isQuiet == true`（批量复制里的非最后一张）只进面板。
    public static func decide(
        isScreenshot: Bool,
        isReplay: Bool,
        isQuiet: Bool,
        clipTs: Int64,
        lastClipTs: Int64,
        nowMs: Int64,
        freshWindowMs: Int64 = 30 * 60 * 1000,
        screenshotToClipboardEnabled: Bool,
        allowWritePasteboard: Bool
    ) -> Action {
        if nowMs - clipTs > freshWindowMs {
            return .ignore
        }
        // 补发旧内容只进面板不丢弃，绝不覆写更新的本机剪贴板
        if isReplay && clipTs <= lastClipTs {
            return .panelOnly
        }
        if isQuiet {
            return .panelOnly
        }
        if isScreenshot {
            guard allowWritePasteboard,
                  screenshotToClipboardEnabled,
                  !isReplay,
                  clipTs > lastClipTs else {
                return .panelOnly
            }
            let ageMs = nowMs - clipTs
            guard ageMs <= screenshotFreshWindowMs, -ageMs <= maxFutureSkewMs else {
                return .panelOnly
            }
            return .panelAndPasteboard
        }
        return allowWritePasteboard ? .panelAndPasteboard : .panelOnly
    }
}
