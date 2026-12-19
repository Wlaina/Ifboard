import Foundation
import XCTest
@testable import ClipSyncCore

/// 校验英文滑行布局（QWERTY / ClearFlow / KASROZ）键位完整性：26 个字母各出现一次，无重复无遗漏
final class EnglishLayoutTests: XCTestCase {
    func testEveryLayoutContainsAll26LettersExactlyOnce() {
        let expected = Set("abcdefghijklmnopqrstuvwxyz")

        for layout in EnglishLayout.allCases {
            let flattened = layout.letterRows.joined()
            XCTAssertEqual(flattened.count, 26, "\(layout.rawValue) should have exactly 26 letters")
            XCTAssertEqual(Set(flattened), expected, "\(layout.rawValue) should contain a-z once each")

            let pairs = layout.letterRowsWithSwipeSymbols().flatMap { $0 }
            XCTAssertEqual(pairs.count, 26, "\(layout.rawValue) letterPairs count mismatch")
            let pairLetters = pairs.map { $0.letter }
            XCTAssertEqual(Set(pairLetters).count, 26, "\(layout.rawValue) has duplicate letter keys")
            for pair in pairs {
                XCTAssertEqual(pair.letter.count, 1)
                XCTAssertFalse(pair.swipe.isEmpty, "\(layout.rawValue) missing swipe symbol for \(pair.letter)")
            }
        }
    }

    func testRowShapesAndWeightsMatchAndroidEnglishLayout() {
        XCTAssertFalse(EnglishLayout.qwerty.isFiveRowGlideLayout)
        XCTAssertEqual(EnglishLayout.qwerty.letterRows.map(\.count), [10, 9, 7])

        for layout in [EnglishLayout.clearFlow, EnglishLayout.kasroz] {
            XCTAssertTrue(layout.isFiveRowGlideLayout)
            XCTAssertEqual(layout.letterRows.count, 5)
            XCTAssertEqual(layout.letterRows.map(\.count), [4, 6, 6, 6, 4])
        }

        // 两侧 0.14 + 中间 6 列各 0.12 = 1.00
        XCTAssertEqual(EnglishLayout.sideWeight * 2 + EnglishLayout.letterWeight * 6, 1.0, accuracy: 1e-6)
        // 5×6 滑行布局默认副标共 26 个，前 10 个依次为数字 1..0
        XCTAssertEqual(EnglishLayout.glideSwipeSymbols.count, 26)
        XCTAssertEqual(EnglishLayout.glideSwipeSymbols.prefix(10).joined(), "1234567890")
    }
}
