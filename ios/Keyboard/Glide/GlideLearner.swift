/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard iOS: 从滑错的词里学习，移植自安卓 `GlideLearner.kt`、`GlideUndo.kt`。
 *
 * 滑出来不对、删掉、再点打或重滑出想要的词：那条手势就记到想要的词上，下次同样滑先出它。
 * 点了备选词同理。所有方法都在主线程或纠错的后台队列调用，内部加锁。
 */
import Foundation

public protocol GlideLearnerSink: AnyObject {
    /// `code` 和这条手势的路径对得上吗
    func fits(_ g: GlideLearner.Gesture, code: String) -> Bool
    func missed(_ g: GlideLearner.Gesture, code: String, word: String)
    func typed(mode: GlideTyping.Mode, code: String, word: String)
}

public final class GlideLearner {
    public static let shared = GlideLearner(sink: GlideTyping.shared.learned)

    public struct Gesture {
        public let mode: GlideTyping.Mode
        public let xy: [Float]
        public let count: Int
        public let geometry: GlideTyping.Geometry
        /// 这条手势当时给出的编码
        public let best: String
        public let at: TimeInterval

        public init(mode: GlideTyping.Mode, xy: [Float], count: Int, geometry: GlideTyping.Geometry, best: String, at: TimeInterval) {
            self.mode = mode
            self.xy = xy
            self.count = count
            self.geometry = geometry
            self.best = best
            self.at = at
        }
    }

    /// 删掉之后多久内打出来的词还算是在改刚才那次滑行
    private static let window: TimeInterval = 25
    private static let keep = 2

    private let lock = NSRecursiveLock()
    private let sink: GlideLearnerSink
    private let clock: () -> TimeInterval
    private var pending: Gesture?
    private var missedGestures: [Gesture] = []
    private var _allowed = true

    public init(sink: GlideLearnerSink, clock: @escaping () -> TimeInterval = { ProcessInfo.processInfo.systemUptime }) {
        self.sink = sink
        self.clock = clock
    }

    /// 当前输入框允许学习吗：开关关着、密码、网址里不学
    public var allowed: Bool {
        get { lock.lock(); defer { lock.unlock() }; return _allowed }
        set { lock.lock(); _allowed = newValue; lock.unlock() }
    }

    public func onGlide(mode: GlideTyping.Mode, xy: [Float], count: Int, geometry: GlideTyping.Geometry, best: String) {
        lock.lock()
        defer { lock.unlock() }
        settle()
        pending = _allowed ? Gesture(mode: mode, xy: xy, count: count, geometry: geometry, best: best, at: clock()) : nil
    }

    /// 退格、左滑删除：刚滑出来的词不对
    public func onDeleted() {
        lock.lock()
        defer { lock.unlock() }
        guard let g = pending else { return }
        pending = nil
        if missedGestures.count >= Self.keep { missedGestures.removeFirst() }
        missedGestures.append(g)
    }

    /// 接着打别的了：上一次滑行没被删，就是对的。如果它是重滑，前一次没认出来的手势也学会了
    public func settle() {
        lock.lock()
        defer { lock.unlock() }
        guard let g = pending else { return }
        pending = nil
        _ = resolve(mode: g.mode, code: g.best, word: "")
    }

    /// 用户在同一条手势的备选里点了 `code`
    public func onPicked(mode: GlideTyping.Mode, code: String, word: String) {
        lock.lock()
        defer { lock.unlock() }
        let g = pending ?? missedGestures.last
        pending = nil
        missedGestures.removeAll()
        guard _allowed, let g, g.mode == mode else { return }
        sink.missed(g, code: code, word: word)
    }

    /// 一个键一个键打出来并上屏的词
    public func onTyped(mode: GlideTyping.Mode, code: String, word: String) {
        lock.lock()
        defer { lock.unlock() }
        pending = nil
        guard _allowed, code.count >= 2 else { return }
        if !resolve(mode: mode, code: code, word: word) {
            sink.typed(mode: mode, code: code, word: word)
        }
    }

    /// 换了输入框或键盘收起
    public func reset() {
        lock.lock()
        pending = nil
        missedGestures.removeAll()
        lock.unlock()
    }

    private func resolve(mode: GlideTyping.Mode, code: String, word: String) -> Bool {
        if missedGestures.isEmpty { return false }
        let now = clock()
        missedGestures.removeAll { now - $0.at > Self.window }
        let hits = missedGestures.filter { $0.mode == mode && $0.best != code && sink.fits($0, code: code) }
        if hits.isEmpty { return false }
        missedGestures.removeAll()
        for g in hits { sink.missed(g, code: code, word: word) }
        return true
    }
}

/// 刚滑出来的词：紧接着按退格就整个删掉。按了别的键就忘掉
public struct GlideUndo {
    public enum Last: Equatable {
        case code(String)
        case word(String)
    }

    private var last: Last?

    public init() {}

    public mutating func glided(_ last: Last) { self.last = last }
    public mutating func clear() { last = nil }
    public mutating func take() -> Last? {
        defer { last = nil }
        return last
    }

    /// 正在打的编码 `composing` 末尾就是滑出来的 `code` 时，要按几下退格才能删掉它；对不上返回 0
    public static func keysToErase(code: String, composing: String) -> Int {
        guard code.count >= 2 else { return 0 }
        return composing.filter { $0 >= "a" && $0 <= "z" }.hasSuffix(code) ? code.count : 0
    }
}
