import Foundation
import XCTest
@testable import GlideTypoCore

/// 可重复的随机数，单测每次结果一样
private struct SeededRandom: RandomNumberGenerator {
    var state: UInt64
    init(_ seed: UInt64) { state = seed }
    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
    mutating func gaussian() -> Float {
        let u = Double.random(in: 1e-9..<1, using: &self)
        let v = Double.random(in: 0..<1, using: &self)
        return Float((-2 * log(u)).squareRoot() * cos(2 * .pi * v))
    }
}

private final class RecordingSink: GlideLearnerSink {
    var log: [String] = []
    var fit = true
    func fits(_ g: GlideLearner.Gesture, code: String) -> Bool { fit }
    func missed(_ g: GlideLearner.Gesture, code: String, word: String) { log.append("\(g.best)→\(code)\(word)") }
    func typed(mode: GlideTyping.Mode, code: String, word: String) { log.append("+\(code)") }
}

final class GlideLearnerTests: XCTestCase {
    private let g = GlideTypoCoreTests.makeQwertyGeometry()
    private var now: TimeInterval = 0
    private let sink = RecordingSink()
    private lazy var learner = GlideLearner(sink: sink, clock: { [unowned self] in self.now })

    private func glide(_ best: String) {
        learner.onGlide(mode: .flypy, xy: [0, 0, 0, 0], count: 2, geometry: g, best: best)
    }

    func testDeletedThenTypedWordIsLearned() {
        glide("nihc")
        learner.onDeleted()
        learner.onDeleted()
        learner.settle()
        learner.onTyped(mode: .flypy, code: "nihk", word: "你好")
        XCTAssertEqual(sink.log, ["nihc→nihk你好"])
        // 学过一次就完，下一个词只算平时打的
        learner.onTyped(mode: .flypy, code: "nihk", word: "你好")
        XCTAssertEqual(sink.log.last, "+nihk")
    }

    func testDeletedThenGlidedAgain() {
        glide("nihc")
        learner.onDeleted()
        glide("nihk")
        learner.settle()
        XCTAssertEqual(sink.log, ["nihc→nihk"])
    }

    func testOtherPathOrLateWordIsNotLearned() {
        sink.fit = false
        glide("nihc")
        learner.onDeleted()
        learner.onTyped(mode: .flypy, code: "vsgo", word: "中国")
        XCTAssertEqual(sink.log, ["+vsgo"])
        sink.fit = true
        now += 60
        learner.onTyped(mode: .flypy, code: "nihk", word: "你好")
        XCTAssertEqual(sink.log, ["+vsgo", "+nihk"])
    }

    func testAcceptedGlideAndPrivateFieldsLearnNothing() {
        glide("nihc")
        learner.settle()
        learner.onDeleted()
        learner.allowed = false
        glide("abcd")
        learner.onDeleted()
        learner.onTyped(mode: .flypy, code: "nihk", word: "你好")
        XCTAssertEqual(sink.log, [])
    }

    func testPickingAnAlternate() {
        glide("nihc")
        learner.onPicked(mode: .flypy, code: "nihk", word: "你好")
        XCTAssertEqual(sink.log, ["nihc→nihk你好"])
    }

    func testUndoErasesOnlyTheGlidedPart() {
        XCTAssertEqual(GlideUndo.keysToErase(code: "ceui", composing: "ceui"), 4)
        XCTAssertEqual(GlideUndo.keysToErase(code: "ceui", composing: "nihcceui"), 4)
        XCTAssertEqual(GlideUndo.keysToErase(code: "nihao", composing: "ni'hao"), 5)
        XCTAssertEqual(GlideUndo.keysToErase(code: "ceui", composing: ""), 0)
        XCTAssertEqual(GlideUndo.keysToErase(code: "ceui", composing: "ceuia"), 0)
        var undo = GlideUndo()
        undo.glided(.word("hello"))
        XCTAssertEqual(undo.take(), .word("hello"))
        XCTAssertNil(undo.take())
    }

    // MARK: - 真词典

    private func hand(_ code: String, _ rnd: inout SeededRandom, noise: Float) -> [Float] {
        let keys = GlideTyping.keysOf(code, geometry: g) ?? []
        guard keys.count >= 2 else { return [] }
        let pts = keys.map { k in
            (g.cx[k] + rnd.gaussian() * noise * g.keyW, g.cy[k] + rnd.gaussian() * noise * 0.8 * g.keyH)
        }
        var out: [Float] = []
        for s in 0..<(pts.count - 1) {
            for step in 0..<10 {
                let t = Float(step) / 10
                out.append(pts[s].0 + (pts[s + 1].0 - pts[s].0) * t)
                out.append(pts[s].1 + (pts[s + 1].1 - pts[s].1) * t)
            }
        }
        out.append(pts[pts.count - 1].0)
        out.append(pts[pts.count - 1].1)
        return out
    }

    private func top(_ glide: GlideTyping, _ xy: [Float], _ mode: GlideTyping.Mode) -> GlideTyping.Result? {
        glide.decode(xy: xy, count: xy.count / 2, geometry: g, mode: mode).first
    }

    private func withStore(_ body: (GlideTyping, GlideUserStore, URL) throws -> Void) rethrows {
        let glide = GlideTypoCoreTests.realGlide
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        glide.learned.configureBlocking(baseDirectory: dir)
        defer {
            glide.learned.clear()
            try? FileManager.default.removeItem(at: dir)
        }
        try body(glide, glide.learned, dir)
    }

    /// 认错的教一次，再滑同一个词看能不能认对；路径相近的另一个词不能被挤没
    func testTeachingOnceFixesTheNextGesture() throws {
        try XCTSkipUnless(GlideTypoCoreTests.realGlide.isReady(.flypy), "RimeData flypy dict not found")
        try withStore { glide, store, _ in
            for mode in GlideTyping.Mode.allCases where glide.isReady(mode) {
                let d = try XCTUnwrap(glide.dict(for: mode))
                var rnd = SeededRandom(11)
                // 词频相同时按编码排，每次跑抽到的都是同一批词；英文认错得少，多抽一些比例才有意义
                let ids = d.freq.indices
                    .sorted { d.freq[$0] != d.freq[$1] ? d.freq[$0] > d.freq[$1] : d.codes[$0] < d.codes[$1] }
                    .prefix(9000)
                    .filter { (4...10).contains(d.codes[$0].count) }.shuffled(using: &rnd).prefix(600)
                var right = 0
                var wrong = 0
                var fits = 0
                var fixed = 0
                var base = 0
                var kept = 0
                for id in ids {
                    let code = d.codes[id]
                    let xy = hand(code, &rnd, noise: 0.24)
                    guard let best = top(glide, xy, mode)?.code else { continue }
                    if best == code { right += 1; continue }
                    wrong += 1
                    let ge = GlideLearner.Gesture(mode: mode, xy: xy, count: xy.count / 2, geometry: g, best: best, at: 0)
                    guard store.fits(ge, code: code) else { continue }
                    fits += 1
                    let was = hand(best, &rnd, noise: 0.24)
                    let wasRight = top(glide, was, mode)?.code == best
                    if wasRight { base += 1 }
                    store.missed(ge, code: code, word: d.outputs[id])
                    store.waitUntilIdle()
                    if top(glide, xy, mode)?.code == code { fixed += 1 }
                    if wasRight, top(glide, was, mode)?.code == best { kept += 1 }
                }
                print("[滑行学习] \(mode.rawValue) 首位 \(right)/\(ids.count)，认错 \(wrong)，路径对得上 \(fits)，教完认对 \(fixed)，原来那个词 \(base) → \(kept)")
                XCTAssertGreaterThanOrEqual(Float(right), Float(ids.count) * 0.6, mode.rawValue)
                XCTAssertGreaterThanOrEqual(Float(fixed), Float(fits) * 0.8, mode.rawValue)
                XCTAssertGreaterThanOrEqual(Float(kept), Float(base) * 0.6, mode.rawValue)
            }
        }
    }

    /// 词典里没有的词教一次就能滑出来；存盘后重新读回来还在，主 App 清空后就忘掉
    func testMissingWordIsLearnedSavedAndCleared() throws {
        try XCTSkipUnless(GlideTypoCoreTests.realGlide.isReady(.english), "RimeData english dict not found")
        try withStore { glide, store, dir in
            let code = "ifboard"
            try XCTSkipIf(glide.dict(for: .english)?.codes.contains(code) == true, "词典里已有")
            var rnd = SeededRandom(3)
            let xy = hand(code, &rnd, noise: 0.15)
            let best = top(glide, xy, .english)?.code ?? ""
            store.missed(.init(mode: .english, xy: xy, count: xy.count / 2, geometry: g, best: best, at: 0), code: code, word: "Ifboard")
            store.waitUntilIdle()
            XCTAssertEqual(top(glide, xy, .english)?.output, "Ifboard")
            XCTAssertEqual(store.learnedCount, 2)

            let other = dir.appendingPathComponent("empty", isDirectory: true)
            store.configureBlocking(baseDirectory: other)
            XCTAssertNotEqual(top(glide, xy, .english)?.output, "Ifboard")
            store.configureBlocking(baseDirectory: dir)
            XCTAssertEqual(top(glide, xy, .english)?.output, "Ifboard")

            try FileManager.default.removeItem(at: dir.appendingPathComponent(GlideUserStore.directoryName))
            store.configureBlocking(baseDirectory: dir)
            XCTAssertEqual(store.learnedCount, 0)
            XCTAssertNotEqual(top(glide, xy, .english)?.output, "Ifboard")
        }
    }

    // MARK: - 打反、漏打、多打；否掉的不再抢首位

    private func corrector(_ mode: GlideTyping.Mode) -> TypoCorrector {
        let tc = TypoCorrector(glide: GlideTypoCoreTests.realGlide)
        tc.learner = learner
        tc.setMode(mode)
        tc.resetOffsetsForTest()
        return tc
    }

    private func suggest(_ tc: TypoCorrector, _ typed: String, rime: [String] = []) -> [TypoCorrector.Suggestion] {
        tc.clear()
        for ch in typed {
            let k = Int(ch.asciiValue! - 97)
            tc.recordTap(ch: ch, rawX: g.cx[k], rawY: g.cy[k], geometry: g)
        }
        return tc.suggest(rimeCandidateTexts: rime, geometry: g)
    }

    func testPinyinSwappedMissingAndExtraLetters() throws {
        try XCTSkipUnless(GlideTypoCoreTests.realGlide.isReady(.pinyin), "RimeData pinyin dict not found")
        let tc = corrector(.pinyin)
        for (typed, want) in [("zhogngguo", "zhongguo"), ("xiexei", "xiexie"), ("zhnogguo", "zhongguo"), ("zzhongguo", "zhongguo"), ("xianzzai", "xianzai")] {
            let s = suggest(tc, typed)
            XCTAssertEqual(s.first?.code, want, typed)
            XCTAssertEqual(s.first?.promotePrimary, true, typed)
        }
        // Rime 自己已经给对了，就不去顶它
        XCTAssertFalse(suggest(tc, "zhogngguo", rime: ["中国"]).contains { $0.promotePrimary })
    }

    func testFlypySwappedKeys() throws {
        try XCTSkipUnless(GlideTypoCoreTests.realGlide.isReady(.flypy), "RimeData flypy dict not found")
        XCTAssertTrue(suggest(corrector(.flypy), "wofm").contains { $0.code == "womf" })
    }

    func testDeclinedCorrectionStopsJumpingFirst() throws {
        try XCTSkipUnless(GlideTypoCoreTests.realGlide.isReady(.pinyin), "RimeData pinyin dict not found")
        let tc = corrector(.pinyin)
        let word = try XCTUnwrap(suggest(tc, "xiexei").first).word
        tc.onEngineCandidateSelected(word: "写")
        // 不再抢首位，但还列在后面
        XCTAssertEqual(suggest(tc, "xiexei").first { $0.word == word }?.promotePrimary, false)
        // 又主动选了它，就恢复
        tc.onCorrectionSelected(code: "xiexie")
        XCTAssertEqual(suggest(tc, "xiexei").first?.promotePrimary, true)
    }
}
