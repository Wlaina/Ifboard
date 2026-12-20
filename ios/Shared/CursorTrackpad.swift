import Foundation

/// 空格触控板与平板双指触控板的纯逻辑（不依赖 UIKit，可直接做 SwiftPM 单元测试）：
/// 1. 纵向光标推算：iOS 键盘扩展只有 `adjustTextPosition(byCharacterOffset:)`，
///    按 `documentContextBeforeInput / AfterInput` 里的换行推算同一视觉列的 UTF-16 偏移；
///    取不到上下文换行时返回 nil（退回为不动，不乱跳）。
/// 2. 横向光标字符簇对齐：按扩展字素簇（Swift Character）跨越 emoji / 组合字符，避免停在 UTF-16 代理对中间。
/// 3. 双指触控板状态机（对齐安卓 `TwoFingerPad.kt`）。
public enum CursorTrackpadCalculator {
    public struct VerticalMoveResult: Equatable {
        /// 传给 `UITextDocumentProxy.adjustTextPosition(byCharacterOffset:)` 的 UTF-16 偏移
        public let utf16Offset: Int
        /// 记忆的期望视觉列（以扩展字素簇计数），连续上下移动经过短行后再回长行时保持列对齐
        public let preferredColumn: Int

        public init(utf16Offset: Int, preferredColumn: Int) {
            self.utf16Offset = utf16Offset
            self.preferredColumn = preferredColumn
        }
    }

    private struct LineSegment {
        let chars: [Character]
        let utf16Length: Int
        let trailingNewlineUtf16: Int
    }

    private static func isNewline(_ ch: Character) -> Bool {
        ch == "\n" || ch == "\r" || ch == "\r\n"
    }

    /// 按换行符拆分文本，保留每行字素簇列表与行尾换行符的 UTF-16 长度（支持 LF / CR / CRLF）
    private static func splitLines(_ text: String) -> [LineSegment] {
        var result: [LineSegment] = []
        var chars: [Character] = []
        var utf16Len = 0

        for ch in text {
            if isNewline(ch) {
                result.append(LineSegment(
                    chars: chars,
                    utf16Length: utf16Len,
                    trailingNewlineUtf16: ch.utf16.count
                ))
                chars = []
                utf16Len = 0
            } else {
                chars.append(ch)
                utf16Len += ch.utf16.count
            }
        }
        result.append(LineSegment(chars: chars, utf16Length: utf16Len, trailingNewlineUtf16: 0))
        return result
    }

    /// 推算纵向移动 `deltaY` 行（负数为向上、正数为向下）所需的 UTF-16 偏移。
    /// - Returns: 若上下文中没有对应方向的换行符（取不到上一行或下一行），返回 `nil`（不动，不乱跳）。
    public static func verticalOffset(
        before: String?,
        after: String?,
        deltaY: Int,
        preferredColumn: Int? = nil
    ) -> VerticalMoveResult? {
        guard deltaY != 0 else { return nil }

        if deltaY < 0 {
            guard let before, !before.isEmpty else { return nil }
            let lines = splitLines(before)
            guard lines.count >= 2 else { return nil }

            let currentLine = lines[lines.count - 1]
            let col = preferredColumn ?? currentLine.chars.count
            let steps = -deltaY
            let targetIdx = max(0, lines.count - 1 - steps)

            var backUtf16 = currentLine.utf16Length
            var idx = lines.count - 2
            while idx >= targetIdx {
                backUtf16 += lines[idx].trailingNewlineUtf16
                if idx > targetIdx {
                    backUtf16 += lines[idx].utf16Length
                } else {
                    let targetLine = lines[idx]
                    let clampedCol = min(max(0, col), targetLine.chars.count)
                    if clampedCol < targetLine.chars.count {
                        for ch in targetLine.chars[clampedCol..<targetLine.chars.count] {
                            backUtf16 += ch.utf16.count
                        }
                    }
                }
                idx -= 1
            }

            guard backUtf16 > 0 else { return nil }
            return VerticalMoveResult(utf16Offset: -backUtf16, preferredColumn: col)
        } else {
            guard let after, !after.isEmpty else { return nil }
            let afterLines = splitLines(after)
            guard afterLines.count >= 2 else { return nil }

            let currentCol: Int
            if let preferredColumn {
                currentCol = max(0, preferredColumn)
            } else if let before, !before.isEmpty {
                let beforeLines = splitLines(before)
                currentCol = beforeLines.last?.chars.count ?? 0
            } else {
                currentCol = 0
            }

            let targetIdx = min(afterLines.count - 1, deltaY)
            var forwardUtf16 = afterLines[0].utf16Length + afterLines[0].trailingNewlineUtf16
            if targetIdx > 1 {
                for idx in 1..<targetIdx {
                    forwardUtf16 += afterLines[idx].utf16Length + afterLines[idx].trailingNewlineUtf16
                }
            }
            let targetLine = afterLines[targetIdx]
            let clampedCol = min(currentCol, targetLine.chars.count)
            if clampedCol > 0 {
                for ch in targetLine.chars[0..<clampedCol] {
                    forwardUtf16 += ch.utf16.count
                }
            }

            guard forwardUtf16 > 0 else { return nil }
            return VerticalMoveResult(utf16Offset: forwardUtf16, preferredColumn: currentCol)
        }
    }

    /// 推算横向移动 `deltaX` 个字符簇（负数为向左、正数为向右）所需的 UTF-16 偏移。
    /// 正确跨越 emoji / 代理对 / 组合字符簇；上下文不足时按每步 1 单位兜底，兼容长文本滚动。
    public static func horizontalOffset(
        before: String?,
        after: String?,
        deltaX: Int
    ) -> Int {
        guard deltaX != 0 else { return 0 }
        let steps = abs(deltaX)

        if deltaX < 0 {
            guard let before, !before.isEmpty else { return deltaX }
            var remaining = steps
            var totalUtf16 = 0
            var idx = before.endIndex
            while remaining > 0 && idx > before.startIndex {
                idx = before.index(before: idx)
                totalUtf16 += before[idx].utf16.count
                remaining -= 1
            }
            totalUtf16 += remaining
            return -totalUtf16
        } else {
            guard let after, !after.isEmpty else { return deltaX }
            var remaining = steps
            var totalUtf16 = 0
            var idx = after.startIndex
            while remaining > 0 && idx < after.endIndex {
                totalUtf16 += after[idx].utf16.count
                idx = after.index(after: idx)
                remaining -= 1
            }
            totalUtf16 += remaining
            return totalUtf16
        }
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
