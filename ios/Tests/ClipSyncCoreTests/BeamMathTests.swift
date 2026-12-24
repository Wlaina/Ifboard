import XCTest
@testable import ClipSyncCore

final class BeamMathTests: XCTestCase {
    func testFadesInAndSettles() {
        for mode in BeamMode.allCases {
            XCTAssertEqual(BeamMath.strength(0, mode), 0, accuracy: 1e-9)
            XCTAssertEqual(BeamMath.strength(BeamMath.introSeconds, mode), BeamMath.rest(mode), accuracy: 1e-9)
        }
        XCTAssertEqual(BeamMath.strength(1.5, .once), 1, accuracy: 1e-9)
    }

    /// 减速要平滑：每一小步都往前走，前后两步相差不大
    func testNeverStopsOrJumps() {
        for mode in BeamMode.allCases {
            var last = BeamMath.laps(0, mode), step: Double?
            for i in 1...500 {
                let now = BeamMath.laps(Double(i) * 0.01, mode)
                let moved = now - last
                XCTAssertGreaterThan(moved, 0)
                if let step { XCTAssertLessThan(abs(moved - step), 0.001) }
                step = moved
                last = now
            }
        }
    }

    func testHeadingsGoAroundOnce() {
        let path = BeamMath.headings(width: 390, height: 249)
        XCTAssertEqual(path.last! - path.first!, 2 * .pi, accuracy: 1e-6)
        XCTAssertEqual(path, path.sorted())
        XCTAssertEqual(BeamMath.heading(path, laps: 1.25) - BeamMath.heading(path, laps: 0.25), 2 * .pi, accuracy: 1e-9)
        XCTAssertTrue(BeamMath.headings(width: 0, height: 10).isEmpty)
    }

    func testGrayStaysGray() {
        XCTAssertTrue(BeamMath.colors(hue: 0.5, saturation: 0.05, rainbow: false, dark: false).allSatisfy { $0.saturation == 0.05 })
        XCTAssertTrue(BeamMath.colors(hue: 0.5, saturation: 0.05, rainbow: true, dark: false).allSatisfy { $0.alpha > 0.2 })
    }

    func testKeyMarginsKeepTotalHeight() {
        let base = KeyboardLayoutMetrics.metrics(isLandscape: false)
        for v in [0, 3, 6, 9, 12] {
            let m = KeyboardLayoutMetrics.metrics(isLandscape: false, horizontalMargin: 0, verticalMargin: v)
            XCTAssertEqual(m.totalHeight, base.totalHeight, accuracy: 0.001)
            XCTAssertEqual(m.keyGap, 0)
            XCTAssertGreaterThan(m.rowHeight, 30)
        }
        XCTAssertEqual(KeyboardLayoutMetrics.metrics(isLandscape: false, horizontalMargin: 3, verticalMargin: 6), base)
    }

    /// 候选栏第一排：按需填充时词少靠左，词多正好填满
    func testCandidateRowFill() {
        func fill(_ widths: [CGFloat], min: CGFloat, from: Int, more: Bool = false) -> (count: Int, extra: CGFloat) {
            KeyboardLayoutMetrics.candidateRowFill(widths: widths, available: 360, minWidth: min, fillFrom: from, hasMore: more)
        }
        XCTAssertEqual(fill([50, 50], min: 60, from: 6).extra, 0)
        XCTAssertEqual(fill([50, 50], min: 0, from: 0).extra, 130)
        let many = fill([50, 80, 50, 50, 90, 50, 50, 50], min: 60, from: 6)
        XCTAssertEqual(many.count, 5)
        XCTAssertEqual(60 + 80 + 60 + 60 + 90 + many.extra * 5, 360, accuracy: 0.001)
        XCTAssertEqual(fill([50, 50], min: 60, from: 6, more: true).extra, 120)
        XCTAssertEqual(fill([], min: 60, from: 6).count, 0)
        XCTAssertEqual(fill([400], min: 60, from: 6).count, 0)
    }
}
