import XCTest
@testable import GlideTypoCore

final class SmartTargetTests: XCTestCase {
    func testDeletedGuessIsNotMadeAgain() {
        var m = SmartTarget.GuessMemory()
        XCTAssertFalse(m.trusts("b"))
        m.typed("n", hit: "b")
        XCTAssertFalse(m.trusts("b"))
        m.erased()
        XCTAssertTrue(m.trusts("b"))
        XCTAssertFalse(m.trusts("n"))
        m.typed("b", hit: "b") // 只认这一次
        XCTAssertFalse(m.trusts("b"))
        m.reset()
        m.typed("n", hit: "b")
        m.typed("i", hit: "i")
        m.erased()
        XCTAssertFalse(m.trusts("b") || m.trusts("i"), "删掉的是没猜过的字母")
        m.erased()
        XCTAssertTrue(m.trusts("b"))
        m.erased()
        XCTAssertFalse(m.trusts("b"))
    }

    /// 在常用词上模拟手指落点：错键要变少，正中按下的一个都不能改
    func testFewerMistypedLetters() throws {
        let glide = GlideTypoCoreTests.realGlide
        try XCTSkipUnless(glide.isReady(.flypy), "RimeData flypy dict not found")
        let corrector = TypoCorrector(glide: glide)
        corrector.resetOffsetsForTest()
        let g = GlideTypoCoreTests.makeQwertyGeometry()
        for mode in GlideTyping.Mode.allCases where glide.isReady(mode) {
            let d = try XCTUnwrap(glide.dict(for: mode))
            let model = SmartTarget.Model(flypy: mode == .flypy, codes: d.codes, freq: d.freq)
            var rnd = SeededRandom(11)
            let words = d.freq.indices.sorted { d.freq[$0] != d.freq[$1] ? d.freq[$0] > d.freq[$1] : d.codes[$0] < d.codes[$1] }
                .filter { d.codes[$0].count >= 2 }.prefix(4000).shuffled(using: &rnd).prefix(800).map { d.codes[$0] }
            for (label, tuning) in [("标准", SmartTarget.Tuning.standard), ("强", .strong)] {
                var n = 0, raw = 0, smart = 0, broken = 0
                for code in words {
                    var typed = ""
                    for u in code.utf8 {
                        guard let want = SmartTarget.letter(u) else { break }
                        XCTAssertEqual(SmartTarget.resolve(hit: want, x: g.cx[want], y: g.cy[want], geometry: g, typed: typed,
                                                           model: model, tuning: tuning, corrector: corrector), want)
                        let x = g.cx[want] + rnd.gaussian() * 0.26 * g.keyW
                        let y = g.cy[want] + rnd.gaussian() * 0.26 * 0.8 * g.keyH
                        let hit = (0..<26).filter { g.present[$0] }.min {
                            hypot((x - g.cx[$0]) / g.keyW, (y - g.cy[$0]) / g.keyH) < hypot((x - g.cx[$1]) / g.keyW, (y - g.cy[$1]) / g.keyH)
                        }!
                        let got = SmartTarget.resolve(hit: hit, x: x, y: y, geometry: g, typed: typed,
                                                      model: model, tuning: tuning, corrector: corrector)
                        n += 1
                        if hit != want { raw += 1 }
                        if got != want { smart += 1 }
                        if hit == want && got != want { broken += 1 }
                        typed.append(Character(UnicodeScalar(UInt8(got + 97))))
                    }
                }
                print("[盲打纠正] \(mode.rawValue) \(label)：\(n) 键，按到哪算哪错 \(raw)，猜键后错 \(smart)，改坏 \(broken)")
                XCTAssertLessThan(Float(smart), Float(raw) * 0.8, "\(mode.rawValue) \(label)")
            }
        }
    }
}
