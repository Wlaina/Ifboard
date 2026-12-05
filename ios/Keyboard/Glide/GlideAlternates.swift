/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard iOS: 中文滑行手势的次优备选词列表，逐条移植自安卓 `GlideAlternates.kt`。
 *
 * 全拼 / 小鹤双拼滑行结束后，最佳编码送入 Rime 选字；
 * 其余高分备选词插入在 Rime 首选之后，点击即可一键替换上屏，直到下一次按键或上屏。
 */
import Foundation

public final class GlideAlternates {
    public static let shared = GlideAlternates()

    public struct Alt: Equatable {
        public let word: String
        public let code: String

        public init(word: String, code: String) {
            self.word = word
            self.code = code
        }
    }

    private let lock = NSLock()
    private var _current: [Alt] = []
    private var _bestCode: String = ""
    private var _composing: Bool = false

    public init() {}

    public var current: [Alt] {
        lock.lock()
        defer { lock.unlock() }
        return _current
    }

    public var bestCode: String {
        lock.lock()
        defer { lock.unlock() }
        return _bestCode
    }

    public var composing: Bool {
        get {
            lock.lock()
            defer { lock.unlock() }
            return _composing
        }
        set {
            lock.lock()
            _composing = newValue
            lock.unlock()
        }
    }

    public func set(best: GlideTyping.Result, results: [GlideTyping.Result], max: Int = 3) {
        lock.lock()
        defer { lock.unlock() }
        // 选择备选词会替换整段组字：仅在全新组字时提供备选
        if _composing {
            _current = []
            _bestCode = ""
            return
        }
        var seen = Set<String>()
        seen.insert(best.output)
        var alts: [Alt] = []
        alts.reserveCapacity(max)
        for r in results {
            if r.code == best.code || !seen.insert(r.output).inserted {
                continue
            }
            alts.append(Alt(word: r.output, code: r.code))
            if alts.count >= max { break }
        }
        _bestCode = best.code
        _current = alts
    }

    public func clear() {
        lock.lock()
        if !_current.isEmpty { _current = [] }
        _bestCode = ""
        lock.unlock()
    }
}
