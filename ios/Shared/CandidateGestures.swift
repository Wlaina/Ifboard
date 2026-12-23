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
