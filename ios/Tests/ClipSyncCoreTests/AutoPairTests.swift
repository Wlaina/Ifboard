import XCTest
@testable import ClipSyncCore

final class AutoPairTests: XCTestCase {
    /// 一个最简单的输入框，| 是光标
    private struct Field {
        var pair = AutoPair()
        var before: String
        var after: String

        init(_ text: String = "|") {
            let parts = text.split(separator: "|", omittingEmptySubsequences: false)
            before = String(parts[0])
            after = String(parts[1])
        }

        mutating func type(_ s: String) {
            for c in s {
                switch AutoPair.concerns(c) ? pair.onType(c, before: before, next: after.first) : .plain {
                case .plain: before.append(c)
                case .open(let open, let close):
                    before.append(open)
                    after = String(close) + after
                case .close: before.append(after.removeFirst())
                }
            }
        }

        mutating func backspace() {
            if pair.onBackspace(before: before.last, after: after.first) { after.removeFirst() }
            _ = before.popLast()
        }

        var text: String { before + "|" + after }
    }

    private func check(_ expected: String, _ typed: String, start: String = "|", line: UInt = #line) {
        var f = Field(start)
        f.type(typed)
        XCTAssertEqual(f.text, expected, line: line)
    }

    func testOpensAndPutsCursorInside() {
        check("（|）", "（")
        check("他说（好|）", "他说（好")
        check("([{|}])", "([{")
        check("《|》", "《")
    }

    func testTypingTheRightHalfStepsOver() {
        check("（好）|", "（好）")
        check("f(a[1])|", "f(a[1])")
        check("say \"hi\"|", "say \"hi\"")
        check(")|)", ")", start: "|)")
    }

    func testWrappingExistingTextIsLeftAlone() {
        check("（|你好", "（", start: "|你好")
        check("“|你好", "“", start: "|你好")
    }

    func testQuotesFollowTheText() {
        check("“好”|", "“好”")
        check("“好”说“|”", "”", start: "“好”说|")
        check("“好”|", "“好“")
    }

    func testApostrophesInchesAndFacesAreNotPairs() {
        check("don’|", "don’")
        check("27\"|", "27\"")
        check(":(|", ":(")
    }

    func testBackspaceRemovesAnEmptyPair() {
        for (typed, expected) in [("（", "|"), ("（（", "（|）"), ("（好", "（|）")] {
            var f = Field()
            f.type(typed)
            f.backspace()
            XCTAssertEqual(f.text, expected)
        }
        var own = Field("（|）")
        own.backspace()
        XCTAssertEqual(own.text, "|）")
    }

    func testForgetsAfterChangingField() {
        var f = Field()
        f.type("（")
        f.pair.reset()
        f.type("）")
        XCTAssertEqual(f.text, "（）|）")
    }
}

final class CandidateGesturesTests: XCTestCase {
    private func tracker() -> CandidateSlideTracker { CandidateSlideTracker(start: CGPoint(x: 100, y: 50)) }

    func testWobbleAndVerticalMovesAreNotSlides() {
        var t = tracker()
        XCTAssertFalse(t.move(to: CGPoint(x: 106, y: 52)))
        XCTAssertFalse(t.active)
        _ = t.move(to: CGPoint(x: 112, y: 80))
        XCTAssertFalse(t.active)
    }

    func testSlidingRightWalksThroughCandidatesAndBack() {
        var t = tracker()
        var seen: [Int] = []
        var x: CGFloat = 100
        while x < 210 { x += 3; if t.move(to: CGPoint(x: x, y: 50)) { seen.append(t.index) } }
        XCTAssertEqual(seen, [1, 2, 3, 4])
        seen.removeAll()
        while x > 60 { x -= 3; if t.move(to: CGPoint(x: x, y: 50)) { seen.append(t.index) } }
        XCTAssertEqual(seen, [3, 2, 1, 0, CandidateSlideTracker.cancel])
    }

    func testSlidingLeftFirstPicksNothing() {
        var t = tracker()
        XCTAssertTrue(t.move(to: CGPoint(x: 85, y: 50)))
        XCTAssertEqual(t.index, CandidateSlideTracker.cancel)
    }

    func testGoingPastTheLastWordComesBackAtOnce() {
        var t = tracker()
        _ = t.move(to: CGPoint(x: 115, y: 50))
        _ = t.move(to: CGPoint(x: 400, y: 50))
        t.clamp(to: 2, x: 400)
        XCTAssertEqual(t.index, 2)
        XCTAssertTrue(t.move(to: CGPoint(x: 375, y: 50)))
        XCTAssertEqual(t.index, 1)
    }

    func testPull() {
        XCTAssertEqual(CandidatePullAction.expand.result(down: true, expanded: false), .toggleExpand)
        XCTAssertNil(CandidatePullAction.expand.result(down: true, expanded: true))
        XCTAssertEqual(CandidatePullAction.expand.result(down: false, expanded: true), .toggleExpand)
        XCTAssertEqual(CandidatePullAction.hide.result(down: true, expanded: false), .hideKeyboard)
        XCTAssertNil(CandidatePullAction.hide.result(down: false, expanded: false))
        XCTAssertNil(CandidatePullAction.off.result(down: true, expanded: false))
    }

    func testIdleAreaSwipeDownOnlyHidesInHideMode() {
        XCTAssertTrue(CandidatePullAction.hide.hidesKeyboardOnIdleSwipeDown)
        XCTAssertFalse(CandidatePullAction.expand.hidesKeyboardOnIdleSwipeDown)
        XCTAssertFalse(CandidatePullAction.off.hidesKeyboardOnIdleSwipeDown)
    }
}
