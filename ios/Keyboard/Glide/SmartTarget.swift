import Foundation

/// 盲打纠正：手指落在两个键的交界附近时，按「落点离哪个键近 × 接下来打哪个字母更可能」猜真正想按的键；
/// 落在键的中间一带时从不改。按下的瞬间就定下来，气泡和上屏的字母一致。规则与参数同安卓 SmartTarget.kt。
public enum SmartTarget {
    public struct Tuning {
        let coreX: Float
        let coreY: Float
        let weight: Float
        let margin: Float

        public static let standard = Tuning(coreX: 0.26, coreY: 0.28, weight: 0.80, margin: 0.30)
        public static let strong = Tuning(coreX: 0.22, coreY: 0.24, weight: 0.90, margin: 0.15)
    }

    /// 四份统计各占多少：前两个字母、前一个字母、这个位置的总体、词首
    private typealias Mix = (tri: Float, bi: Float, uni: Float, first: Float)
    private static let initialMix: Mix = (0.56, 0.34, 0.05, 0.0499)
    private static let finalMix: Mix = (0.30, 0.60, 0.0999, 0)
    private static let letterMix: Mix = (0.58, 0.32, 0.05, 0.0499)

    /// 只和紧挨着的键比：中心相距超过这么多就不考虑
    private static let reachX: Float = 0.95
    private static let reachY: Float = 0.90

    static func letter(_ c: UInt8) -> Int? { c >= 97 && c <= 122 ? Int(c) - 97 : nil }

    /// 字母接续概率：前面两个字母（小鹤还分声母位 / 韵母位）→ 下一个字母。由滑行输入同一份词典统计得来
    public final class Model {
        private static let n = 27
        private static let start = 26
        private let flypy: Bool
        private var tri: [Float]
        private var bi: [Float]
        private var uni: [Float]

        public init(flypy: Bool, codes: [String], freq: [Float]) {
            let n = Self.n
            self.flypy = flypy
            tri = [Float](repeating: 0, count: 2 * n * n * 26)
            bi = [Float](repeating: 0, count: 2 * n * 26)
            uni = [Float](repeating: 0, count: 2 * 26)
            for i in codes.indices {
                let w = exp(0.6 * freq[i])
                var a = Self.start
                var b = Self.start
                for (p, u) in codes[i].utf8.enumerated() {
                    guard let c = SmartTarget.letter(u) else { break }
                    let s = flypy ? p % 2 : 0
                    tri[((s * n + a) * n + b) * 26 + c] += w
                    bi[(s * n + b) * 26 + c] += w
                    uni[s * 26 + c] += w
                    a = b
                    b = c
                }
            }
            Self.normalize(&tri)
            Self.normalize(&bi)
            Self.normalize(&uni)
        }

        private static func normalize(_ t: inout [Float]) {
            for r in stride(from: 0, to: t.count, by: 26) {
                var sum: Float = 0
                for c in 0..<26 { sum += t[r + c] }
                if sum > 0 { for c in 0..<26 { t[r + c] /= sum } }
            }
        }

        /// ln P(c | 已经打的字母)；typed 是这一串编码里前面的字母
        func lnP(_ typed: [UInt8], _ c: Int) -> Float {
            let n = Self.n
            let s = flypy ? typed.count % 2 : 0
            let b = typed.last.flatMap(SmartTarget.letter) ?? Self.start
            let a = typed.count >= 2 ? SmartTarget.letter(typed[typed.count - 2]) ?? Self.start : Self.start
            let m = !flypy ? SmartTarget.letterMix : s == 0 ? SmartTarget.initialMix : SmartTarget.finalMix
            let first = s == 0 ? uni[c] : 0 // 词首只可能出现在声母位
            var p = m.tri * tri[((s * n + a) * n + b) * 26 + c]
            p += m.bi * bi[(s * n + b) * 26 + c]
            p += m.uni * uni[s * 26 + c] + m.first * first + 1e-4 / 26
            return log(p)
        }
    }

    /// 记住最近哪些字母是猜的。猜错了退格重打时，手指多半还落在同一个地方，
    /// 这时就照手指按到的键来，不再猜第二次，否则永远打不出想要的字母。
    public struct GuessMemory {
        private var hits: [Character?] = []
        private var trusted: Character?

        public init() {}

        /// 打出了字母 ch，手指实际按在 hit 上（没有猜键时传 nil）
        public mutating func typed(_ ch: Character, hit: Character?) {
            hits.append(hit == ch ? nil : hit)
            if hits.count > 32 { hits.removeFirst() }
            trusted = nil
        }

        /// 退格删掉了最后一个字母
        public mutating func erased() {
            trusted = hits.popLast() ?? nil
        }

        public mutating func reset() {
            hits.removeAll()
            trusted = nil
        }

        public func trusts(_ hit: Character) -> Bool { trusted == hit }
    }

    private static let lock = NSLock()
    private static var cache: (mode: GlideTyping.Mode, dict: GlideTyping.Dict, model: Model)?
    private static var building = false

    /// 词典还没加载好时返回 nil；第一次在后台算表，不耽误这次按键
    public static func model(for mode: GlideTyping.Mode, glide: GlideTyping = .shared) -> Model? {
        guard let dict = glide.dict(for: mode) else { return nil }
        lock.lock()
        defer { lock.unlock() }
        if let c = cache, c.mode == mode, c.dict === dict { return c.model }
        if !building {
            building = true
            DispatchQueue.global(qos: .utility).async {
                let m = Model(flypy: mode == .flypy, codes: dict.codes, freq: dict.freq)
                lock.lock()
                cache = (mode, dict, m)
                building = false
                lock.unlock()
            }
        }
        return nil
    }

    /// 内存紧张时丢掉，下次再算
    public static func releaseCache() {
        lock.lock()
        cache = nil
        lock.unlock()
    }

    /// 这一下真正想按的字母（0...25）。
    /// - Parameters:
    ///   - hit: 手指实际落在哪个键上
    ///   - typed: 前面已经打的字母（含还没松手的）
    public static func resolve(hit h: Int, x: Float, y: Float, geometry g: GlideTyping.Geometry, typed: String,
                               model: Model, tuning t: Tuning, corrector: TypoCorrector = .shared) -> Int {
        guard (0..<26).contains(h), g.present[h], g.keyW > 0, g.keyH > 0 else { return h }
        if abs(x - g.cx[h]) <= t.coreX * g.keyW && abs(y - g.cy[h]) <= t.coreY * g.keyH { return h }
        let before = Array(typed.utf8)
        var best = h
        var bestScore = corrector.tapScore(x: x, y: y, key: h, geometry: g) + t.weight * model.lnP(before, h) + t.margin
        for k in 0..<26 where k != h && g.present[k] {
            if abs(x - g.cx[k]) > reachX * g.keyW || abs(y - g.cy[k]) > reachY * g.keyH { continue }
            let s = corrector.tapScore(x: x, y: y, key: k, geometry: g) + t.weight * model.lnP(before, k)
            if s > bestScore {
                bestScore = s
                best = k
            }
        }
        return best
    }
}
