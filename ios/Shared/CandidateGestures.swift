import CoreGraphics
import Foundation

/// 按住往左右滑来选候选词（对齐安卓 CandidateSlideArea）
enum CandidateSlideArea: String, CaseIterable, Identifiable {
    case off
    case space
    /// 整个键盘；开着滑行输入时字母区要留给滑行，仍然只认空格
    case keyboard

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .off: return "关闭"
        case .space: return "在空格上滑（默认）"
        case .keyboard: return "在整个键盘上滑"
        }
    }
}

/// 候选词那一行往下滑做什么（对齐安卓 CandidatePullAction）
enum CandidatePullAction: String, CaseIterable, Identifiable {
    case expand
    case hide
    case off

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .expand: return "展开更多候选词（默认）"
        case .hide: return "收起键盘"
        case .off: return "无动作"
        }
    }

    /// 空闲工具栏、联想条、面板标题栏（没有候选可展开的地方）往下滑是否收起键盘：只有「收起键盘」模式才会
    var hidesKeyboardOnIdleSwipeDown: Bool { self == .hide }

    /// 这次上下滑要做的事；nil 表示没有
    func result(down: Bool, expanded: Bool) -> CandidatePullResult? {
        switch self {
        case .expand: return down == expanded ? nil : .toggleExpand
        case .hide: return down ? .hideKeyboard : nil
        case .off: return nil
        }
    }
}

enum CandidatePullResult {
    case toggleExpand
    case hideKeyboard
}

/// 手指横着滑了多远对应第几个候选词。
///
/// 从第一个词开始算：往右滑一格是第二个，再滑一格第三个；滑回来就退回去，
/// 退过了起点再往左是「不选」，松手什么都不发生。
struct CandidateSlideTracker {
    static let cancel = -1

    private let step: CGFloat
    private let slop: CGFloat
    private let downY: CGFloat
    private var originX: CGFloat
    private(set) var active = false
    private(set) var index = 0

    init(start: CGPoint, step: CGFloat = 30, slop: CGFloat = 10) {
        self.step = step
        self.slop = slop
        originX = start.x
        downY = start.y
    }

    /// 返回 true：高亮的位置变了（或刚刚开始）
    mutating func move(to p: CGPoint) -> Bool {
        let dx = p.x - originX
        if !active {
            if abs(dx) < slop || abs(dx) < abs(p.y - downY) * 1.3 { return false }
            active = true
            // 从真正开始滑的地方算起，第一格不会来得太突然
            originX = p.x - (dx > 0 ? step * 0.5 : -step * 0.5)
        }
        let d = p.x - originX
        let next = d >= 0 ? Int(d / step + 0.5) : (d <= -step * 0.5 ? Self.cancel : 0)
        if next == index { return false }
        index = next
        return true
    }

    /// 候选只有这么多：手指多滑出去的距离不算，往回滑立刻有反应
    mutating func clamp(to last: Int, x: CGFloat) {
        guard last >= 0, index > last else { return }
        index = last
        originX = x - CGFloat(last) * step
    }
}

/// 候选栏 / 展开网格点按状态机：
/// - 按下瞬间锁定被点到的候选词，避免异步纠错刷新在按下到抬手之间重建列表把点按吃掉或点错词；
/// - 轻微手指抖动（默认 12pt 内）仍算有效点按，超过阈值转为滚动并取消高亮；
/// - 手指按在候选上期间，后台刷新（如邻键纠错）暂存到松手后再套用，若松手直接上屏则丢弃旧刷新。
public struct CandidateTapGuard<Item: Equatable> {
    public struct ActiveTouch: Equatable {
        public let index: Int
        public let item: Item
        public let startPoint: CGPoint

        public init(index: Int, item: Item, startPoint: CGPoint) {
            self.index = index
            self.item = item
            self.startPoint = startPoint
        }
    }

    public struct DeferredRefresh: Equatable {
        public let items: [Item]
        public let hasMore: Bool
        public let resetScroll: Bool

        public init(items: [Item], hasMore: Bool, resetScroll: Bool) {
            self.items = items
            self.hasMore = hasMore
            self.resetScroll = resetScroll
        }
    }

    public let maxDragDistance: CGFloat
    public private(set) var activeTouch: ActiveTouch?
    public private(set) var deferredRefresh: DeferredRefresh?

    public var isTouching: Bool { activeTouch != nil }

    public init(maxDragDistance: CGFloat = 12) {
        self.maxDragDistance = maxDragDistance
    }

    public mutating func begin(index: Int, item: Item, at point: CGPoint) {
        activeTouch = ActiveTouch(index: index, item: item, startPoint: point)
    }

    /// 手指移动时检查是否超出点按容差；超出返回 false 表示应取消本次点按高亮
    @discardableResult
    public mutating func move(to point: CGPoint, insideBounds cellRect: CGRect?) -> Bool {
        guard let touch = activeTouch else { return false }
        let dist = hypot(point.x - touch.startPoint.x, point.y - touch.startPoint.y)
        if dist > maxDragDistance {
            activeTouch = nil
            return false
        }
        if let rect = cellRect, !rect.insetBy(dx: -12, dy: -12).contains(point) {
            activeTouch = nil
            return false
        }
        return true
    }

    /// 手指抬起：在容差内且未离开对应候选格时返回按下时锁定的候选词（绝不因中途刷新点错词）
    public mutating func end(at point: CGPoint, insideBounds cellRect: CGRect?) -> Item? {
        guard let touch = activeTouch else { return nil }
        activeTouch = nil
        let dist = hypot(point.x - touch.startPoint.x, point.y - touch.startPoint.y)
        guard dist <= maxDragDistance else { return nil }
        if let rect = cellRect, !rect.insetBy(dx: -12, dy: -12).contains(point) {
            return nil
        }
        // 点按成功上屏：之前暂存的后台候选刷新已过时，直接丢弃
        deferredRefresh = nil
        return touch.item
    }

    /// 滚动、长按、下拉手势接管或系统取消触摸时调用
    public mutating func cancel() {
        activeTouch = nil
    }

    /// 决定一次候选刷新是立即应用还是先暂存：
    /// - `deferIfTouching == true`（如后台邻键纠错）且手指正按在候选上：返回 false 并暂存；
    /// - 新按键触发的刷新（`deferIfTouching == false`）：清掉旧暂存并立即应用。
    public mutating func shouldApplyRefreshNow(
        items: [Item],
        hasMore: Bool,
        resetScroll: Bool,
        deferIfTouching: Bool
    ) -> Bool {
        if deferIfTouching && activeTouch != nil {
            deferredRefresh = DeferredRefresh(items: items, hasMore: hasMore, resetScroll: resetScroll)
            return false
        }
        deferredRefresh = nil
        return true
    }

    /// 触摸取消或未选中结束时取出暂存的后台刷新
    public mutating func takeDeferredRefresh() -> DeferredRefresh? {
        guard activeTouch == nil, let pending = deferredRefresh else { return nil }
        deferredRefresh = nil
        return pending
    }
}
