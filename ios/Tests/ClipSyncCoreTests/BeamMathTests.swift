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
}
