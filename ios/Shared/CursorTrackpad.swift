import Foundation

// 移光标用的纯逻辑，不依赖 UIKit，可直接单元测试。

/// 按住空格移光标的一次过程。
///
/// iOS 只让键盘「往前 / 往后挪几个字」，也不告诉键盘一行有多宽，所以上下移动要自己算：
/// 有换行就按换行对齐到同一列；没有换行的长句子是自动折行的，按大概的行宽挪一行的字数。
/// 光标挪动后系统要过一会才更新 `documentContext`，连续滑动时读到的还是旧内容，所以在这里自己记着位置。
public struct CursorPadSession {
    /// 一行大概放得下几个汉字
    private let lineUnits: Double
    private var before: [Character] = []
    private var after: [Character] = []
    private var known = false
    private var column: Double?
    /// 刚跨到系统没告诉过的另一段（-1 是上一段的末尾，1 是下一段的开头），等系统更新内容后还要对齐到原来那一列
    public private(set) var landing = 0
    private var stale: (String?, String?) = (nil, nil)
    private var tries = 0

    public init(lineUnits: Double) {
        self.lineUnits = max(4, lineUnits)
    }

    /// 键盘多宽，一行大概就有几个 17 号汉字；输入框比屏幕窄，两边还有按钮
    public static func lineUnits(forWidth width: Double) -> Double {
        (width * 0.75 / 17).rounded(.down)
    }

    /// 返回要传给 `adjustTextPosition(byCharacterOffset:)` 的偏移（UTF-16）；0 是不用动
    public mutating func move(dx: Int, dy: Int, context: () -> (before: String?, after: String?)) -> Int {
        var total = 0
        if landing != 0 {
            guard let aligned = settle(context: context) else { return 0 }
            total += aligned
        }
        if dx != 0 {
            column = nil
            load(context)
            total += dx < 0 ? back(-dx) : forward(dx)
        }
        for _ in 0..<abs(dy) {
            load(context)
            total += dy < 0 ? up() : down()
            if landing != 0 { break } // 另一段的内容还不知道
        }
        return total
    }

    private mutating func load(_ context: () -> (before: String?, after: String?)) {
        guard !known else { return }
        let c = context()
        stale = c
        before = Array(c.before ?? "")
        after = Array(c.after ?? "")
        known = true
    }

    /// 跨段之后、系统更新了内容再调：对齐到原来那一列。返回 nil 是内容还没更新，过一会再来
    public mutating func settle(context: () -> (before: String?, after: String?)) -> Int? {
        guard landing != 0 else { return 0 }
        let c = context()
        // 一直没变，多半是已经到头了
        if tries < 4, c.before == stale.0, c.after == stale.1 {
            tries += 1
            return nil
        }
        tries = 0
        let up = landing < 0
        landing = 0
        known = false
        load { c }
        // 前面（后面）其实没有别的段了，停在开头（末尾）就好
        guard let col = column, up ? after.first.map(Self.isNewline) ?? true : before.last.map(Self.isNewline) ?? true else { return 0 }
        if up {
            let start = (before.lastIndex(where: Self.isNewline) ?? -1) + 1
            return back(before.count - start - Self.countFromStart(before[start...], width: lastRow(before[start...]) + col))
        }
        let end = after.firstIndex(where: Self.isNewline) ?? after.count
        return forward(Self.countFromStart(after[..<end], width: min(col, lineUnits)))
    }

    /// 这一段折行后，最后一行前面有多宽
    private func lastRow(_ line: ArraySlice<Character>) -> Double {
        let w = Self.width(line)
        return w > 0 && w.truncatingRemainder(dividingBy: lineUnits) == 0
            ? w - lineUnits : (w / lineUnits).rounded(.down) * lineUnits
    }

    private mutating func back(_ count: Int) -> Int {
        let n = min(count, before.count)
        let moved = before.suffix(n)
        before.removeLast(n)
        after.insert(contentsOf: moved, at: 0)
        // 走到已知内容的头上：前面可能还有，照旧往前挪，下次重新读
        if n < count { known = false }
        return -(Self.utf16(moved) + count - n)
    }

    private mutating func forward(_ count: Int) -> Int {
        let n = min(count, after.count)
        let moved = after.prefix(n)
        after.removeFirst(n)
        before.append(contentsOf: moved)
        if n < count { known = false }
        return Self.utf16(moved) + count - n
    }

    private mutating func up() -> Int {
        let start = (before.lastIndex(where: Self.isNewline) ?? -1) + 1
        let x = Self.width(before[start...])
        let col = column ?? x.truncatingRemainder(dividingBy: lineUnits)
        column = col
        if x >= lineUnits {
            return back(Self.countFromEnd(before[start...], width: lineUnits))
        }
        // 系统常常只给当前这一段：多挪一个，跨到上一段去；真是第一行的话就停在开头
        guard start > 0 else {
            landing = -1
            return back(before.count + 1)
        }
        let end = start - 1 // 上一段末尾的换行
        let prev = (before[..<end].lastIndex(where: Self.isNewline) ?? -1) + 1
        let line = before[prev..<end]
        let keep = Self.countFromStart(line, width: lastRow(line) + col)
        return back(before.count - prev - keep)
    }

    private mutating func down() -> Int {
        let start = (before.lastIndex(where: Self.isNewline) ?? -1) + 1
        let x = Self.width(before[start...]).truncatingRemainder(dividingBy: lineUnits)
        let col = column ?? x
        column = col
        let end = after.firstIndex(where: Self.isNewline) ?? after.count
        if x + Self.width(after[..<end]) > lineUnits {
            return forward(Self.countFromStart(after[..<end], width: lineUnits))
        }
        guard end < after.count else {
            landing = 1
            return forward(after.count + 1)
        }
        let next = end + 1
        let nextEnd = after[next...].firstIndex(where: Self.isNewline) ?? after.count
        return forward(next + Self.countFromStart(after[next..<nextEnd], width: min(col, lineUnits)))
    }

    private static func isNewline(_ c: Character) -> Bool { c == "\n" || c == "\r" || c == "\r\n" }
    private static func utf16<S: Sequence>(_ s: S) -> Int where S.Element == Character { s.reduce(0) { $0 + $1.utf16.count } }
    /// 汉字、emoji 占一格，英文数字占半格
    private static func width(_ c: Character) -> Double { (c.unicodeScalars.first?.value ?? 0) < 0x1100 && c.utf16.count < 3 ? 0.5 : 1 }
    private static func width(_ s: ArraySlice<Character>) -> Double { s.reduce(0) { $0 + width($1) } }

    private static func countFromStart(_ s: ArraySlice<Character>, width limit: Double) -> Int {
        var w = 0.0, n = 0
        for c in s {
            w += width(c)
            if w > limit { break }
            n += 1
        }
        return n
    }

    private static func countFromEnd(_ s: ArraySlice<Character>, width limit: Double) -> Int {
        var w = 0.0, n = 0
        for c in s.reversed() {
            w += width(c)
            if w > limit { break }
            n += 1
        }
        return n
    }
}

/// 识别「两根手指一起滑」并换算成光标移动格数（iPad 触控板用，行为对齐安卓 `TwoFingerPad.kt`）。
public final class TwoFingerPad {
    public enum Action {
        case down
        case pointerDown
        case move
        case pointerUp
        case upOrCancel
    }

    public enum Result: Equatable {
        case ignore
        case start
        case move(dx: Int, dy: Int)
        case end
        case swallow
    }

    private enum State {
        case idle
        case watching
        case active
        case ending
    }

    private let slop: Double
    private let stepX: Double
    private let stepY: Double
    private let secondFingerWindowMs: Int64

    /// 开了「按键下滑」：两个拇指一起往下划是在打符号/触发下滑动作，不当成移动光标（先按住再滑不受影响）
    public var downForKeys: Bool = false

    private var state: State = .idle
    private var x0: (Double, Double) = (0, 0)
    private var y0: (Double, Double) = (0, 0)
    private var lastX: Double = 0
    private var lastY: Double = 0

    public init(
        slop: Double = 14.0,
        stepX: Double = 12.0,
        stepY: Double = 26.0,
        secondFingerWindowMs: Int64 = 250
    ) {
        self.slop = slop
        self.stepX = stepX
        self.stepY = stepY
        self.secondFingerWindowMs = secondFingerWindowMs
    }

    public func reset() {
        state = .idle
    }

    public var isActive: Bool {
        state == .active
    }

    public func onEvent(action: Action, xs: [Double], ys: [Double], sinceDownMs: Int64) -> Result {
        guard xs.count == ys.count else { return .ignore }
        switch action {
        case .down:
            state = .idle
        case .pointerDown:
            if state == .active || state == .ending {
                return .swallow
            }
            if xs.count == 2 && sinceDownMs < secondFingerWindowMs {
                state = .watching
                x0 = (xs[0], xs[1])
                y0 = (ys[0], ys[1])
            } else {
                state = .idle
            }
        case .move:
            switch state {
            case .watching:
                if xs.count == 2 && movedTogether(xs: xs, ys: ys) {
                    let ax = xs[0] - x0.0
                    let ay = ys[0] - y0.0
                    let bx = xs[1] - x0.1
                    let by = ys[1] - y0.1
                    if downForKeys && ay > abs(ax) && by > abs(bx) {
                        state = .idle
                        return .ignore
                    }
                    state = .active
                    lastX = (xs[0] + xs[1]) / 2.0
                    lastY = (ys[0] + ys[1]) / 2.0
                    return .start
                }
            case .active:
                guard xs.count >= 2 else { return .swallow }
                let cx = (xs[0] + xs[1]) / 2.0
                let cy = (ys[0] + ys[1]) / 2.0
                let dx = Int((cx - lastX) / stepX)
                let dy = Int((cy - lastY) / stepY)
                lastX += Double(dx) * stepX
                lastY += Double(dy) * stepY
                return (dx != 0 || dy != 0) ? .move(dx: dx, dy: dy) : .swallow
            case .ending:
                return .swallow
            case .idle:
                break
            }
        case .pointerUp:
            switch state {
            case .active:
                state = .ending
                return .end
            case .ending:
                return .swallow
            case .idle, .watching:
                state = .idle
            }
        case .upOrCancel:
            let was = state
            state = .idle
            if was == .active { return .end }
            if was == .ending { return .swallow }
        }
        return .ignore
    }

    /// 两根手指都超过阈值，且移动方向夹角余弦 > 0.7（约 45° 内）
    private func movedTogether(xs: [Double], ys: [Double]) -> Bool {
        let ax = xs[0] - x0.0
        let ay = ys[0] - y0.0
        let bx = xs[1] - x0.1
        let by = ys[1] - y0.1
        let a = hypot(ax, ay)
        let b = hypot(bx, by)
        return a > slop && b > slop && (ax * bx + ay * by) > 0.7 * a * b
    }
}

/// iPad 双指手势统一状态机（纯 Foundation，不依赖 UIKit，供键盘扩展与 SwiftPM 单测共用）：
/// - 双指同向滑动，或双指按住约 0.3 秒后滑动 → 移动光标（`.cursorStart` / `.cursorMove` / `.cursorEnd`）；
/// - 双指反向拉开 → 键盘分成左右两半（`.splitOpen`）；
/// - 双指反向捏合 → 键盘合回（`.splitClose`）；
/// - 先判断方向再触发，光标与分体/捏合严格互斥：一次双指手势只会进入其中一种，绝不会中途串台。
public final class TabletTwoFingerGestureEngine {
    public enum Sensitivity: String, CaseIterable, Equatable, Hashable {
        case low
        case standard
        case high

        public var slop: Double {
            switch self {
            case .low: return 20.0
            case .standard: return 14.0
            case .high: return 9.0
            }
        }

        public var splitDistanceDelta: Double {
            switch self {
            case .low: return 68.0
            case .standard: return 48.0
            case .high: return 32.0
            }
        }

        public var stepX: Double {
            switch self {
            case .low: return 15.0
            case .standard: return 12.0
            case .high: return 9.0
            }
        }

        public var stepY: Double {
            switch self {
            case .low: return 30.0
            case .standard: return 26.0
            case .high: return 21.0
            }
        }
    }

    public enum Action {
        case down
        case pointerDown
        case move
        case tick
        case pointerUp
        case upOrCancel
    }

    public enum Result: Equatable {
        case ignore
        case cursorStart
        case cursorMove(dx: Int, dy: Int)
        case cursorEnd
        case splitOpen
        case splitClose
        case swallow
    }

    private enum State {
        case idle
        case watching
        case cursorActive
        case splitDone
        case ending
    }

    public var cursorEnabled: Bool
    public var splitGestureEnabled: Bool
    public var isCurrentlySplit: Bool
    /// 开了「按键下滑」：两个拇指一起往下划不当成移动光标（先按住再滑仍然可以）
    public var downForKeys: Bool
    public var sensitivity: Sensitivity
    public let secondFingerWindowMs: Int64
    public var holdToCursorMs: Int64

    private var state: State = .idle
    private var x0: (Double, Double) = (0, 0)
    private var y0: (Double, Double) = (0, 0)
    private var initialDistance: Double = 0
    private var twoFingerStartMs: Int64 = 0
    private var lastX: Double = 0
    private var lastY: Double = 0

    public init(
        cursorEnabled: Bool = true,
        splitGestureEnabled: Bool = true,
        isCurrentlySplit: Bool = false,
        downForKeys: Bool = false,
        sensitivity: Sensitivity = .standard,
        secondFingerWindowMs: Int64 = 280,
        holdToCursorMs: Int64 = 300
    ) {
        self.cursorEnabled = cursorEnabled
        self.splitGestureEnabled = splitGestureEnabled
        self.isCurrentlySplit = isCurrentlySplit
        self.downForKeys = downForKeys
        self.sensitivity = sensitivity
        self.secondFingerWindowMs = secondFingerWindowMs
        self.holdToCursorMs = holdToCursorMs
    }

    public func reset() {
        state = .idle
    }

    public var isCursorActive: Bool {
        state == .cursorActive
    }

    public var isWatching: Bool {
        state == .watching
    }

    public func onEvent(
        action: Action,
        xs: [Double],
        ys: [Double],
        sinceFirstDownMs: Int64,
        nowMs: Int64
    ) -> Result {
        guard xs.count == ys.count else { return .ignore }
        switch action {
        case .down:
            state = .idle
            return .ignore

        case .pointerDown:
            if state == .cursorActive || state == .splitDone || state == .ending {
                return .swallow
            }
            if xs.count == 2 && sinceFirstDownMs <= secondFingerWindowMs && (cursorEnabled || splitGestureEnabled) {
                state = .watching
                x0 = (xs[0], xs[1])
                y0 = (ys[0], ys[1])
                initialDistance = hypot(xs[1] - xs[0], ys[1] - ys[0])
                twoFingerStartMs = nowMs
                return .ignore
            } else {
                state = .idle
                return .ignore
            }

        case .tick:
            guard state == .watching, xs.count == 2 else { return .ignore }
            if cursorEnabled && (nowMs - twoFingerStartMs) >= holdToCursorMs {
                let d0 = hypot(xs[0] - x0.0, ys[0] - y0.0)
                let d1 = hypot(xs[1] - x0.1, ys[1] - y0.1)
                let distDelta = abs(hypot(xs[1] - xs[0], ys[1] - ys[0]) - initialDistance)
                // 仅在双指基本静止按住（未做明显反向拉开/捏合）时由长按转入光标模式
                if d0 < sensitivity.slop * 1.4 && d1 < sensitivity.slop * 1.4 && distDelta < sensitivity.splitDistanceDelta * 0.6 {
                    state = .cursorActive
                    lastX = (xs[0] + xs[1]) / 2.0
                    lastY = (ys[0] + ys[1]) / 2.0
                    return .cursorStart
                }
            }
            return .ignore

        case .move:
            switch state {
            case .watching:
                guard xs.count == 2 else { return .ignore }
                let ax = xs[0] - x0.0
                let ay = ys[0] - y0.0
                let bx = xs[1] - x0.1
                let by = ys[1] - y0.1
                let a = hypot(ax, ay)
                let b = hypot(bx, by)
                let curDist = hypot(xs[1] - xs[0], ys[1] - ys[0])
                let distDelta = curDist - initialDistance
                let slop = sensitivity.slop
                let splitThreshold = sensitivity.splitDistanceDelta

                // 先判断方向：计算同向/反向余弦
                let cosAngle: Double = (a > 0.5 && b > 0.5) ? ((ax * bx + ay * by) / (a * b)) : 0.0

                // 1) 双指反向拉开或捏合（优先判断方向，确保与同向光标互斥）
                let isOppositeMotion = (a > slop * 0.6 && b > slop * 0.6 && cosAngle < -0.25)
                    || (abs(distDelta) >= splitThreshold && cosAngle < 0.25)
                if isOppositeMotion && abs(distDelta) >= splitThreshold {
                    if splitGestureEnabled {
                        if distDelta > 0 && !isCurrentlySplit {
                            state = .splitDone
                            isCurrentlySplit = true
                            return .splitOpen
                        }
                        if distDelta < 0 && isCurrentlySplit {
                            state = .splitDone
                            isCurrentlySplit = false
                            return .splitClose
                        }
                    }
                    // 已在目标分体态或关闭分体手势时，消费本次反向手势，避免误判为光标移动
                    state = .splitDone
                    return .swallow
                }

                // 2) 双指按住 >= holdToCursorMs 后开始滑动，或双指明显同向滑动 → 进入光标移动
                let heldEnough = (nowMs - twoFingerStartMs) >= holdToCursorMs && (a > slop * 0.5 || b > slop * 0.5) && cosAngle >= -0.2
                let movedSameDir = a > slop && b > slop && cosAngle > 0.7
                if movedSameDir && !heldEnough && downForKeys && ay > abs(ax) && by > abs(bx) {
                    // 开着「按键下滑」时，两个拇指直接一起往下划是在触发按键下滑，不当成移动光标
                    state = .idle
                    return .ignore
                }
                if cursorEnabled && (movedSameDir || heldEnough) {
                    state = .cursorActive
                    lastX = (xs[0] + xs[1]) / 2.0
                    lastY = (ys[0] + ys[1]) / 2.0
                    return .cursorStart
                }
                return .ignore

            case .cursorActive:
                guard xs.count >= 2 else { return .swallow }
                let cx = (xs[0] + xs[1]) / 2.0
                let cy = (ys[0] + ys[1]) / 2.0
                let stepX = sensitivity.stepX
                let stepY = sensitivity.stepY
                let dx = Int((cx - lastX) / stepX)
                let dy = Int((cy - lastY) / stepY)
                lastX += Double(dx) * stepX
                lastY += Double(dy) * stepY
                return (dx != 0 || dy != 0) ? .cursorMove(dx: dx, dy: dy) : .swallow

            case .splitDone, .ending:
                return .swallow

            case .idle:
                return .ignore
            }

        case .pointerUp:
            switch state {
            case .cursorActive:
                state = .ending
                return .cursorEnd
            case .splitDone, .ending:
                state = .ending
                return .swallow
            case .idle, .watching:
                state = .idle
                return .ignore
            }

        case .upOrCancel:
            let was = state
            state = .idle
            if was == .cursorActive { return .cursorEnd }
            if was == .splitDone || was == .ending { return .swallow }
            return .ignore
        }
    }
}
