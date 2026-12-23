import XCTest
@testable import ClipSyncCore

final class T9SyllablesTests: XCTestCase {
    func testMatchListsLongestSyllablesFirst() {
        let list = T9Syllables.match("64426")
        XCTAssertTrue(list.contains("ni"))
        XCTAssertTrue(list.contains("mi"))
        XCTAssertEqual(list.map(\.count), list.map(\.count).sorted(by: >))
        for s in list { XCTAssertTrue("64426".hasPrefix(T9Syllables.digits(for: s)), s) }
        XCTAssertEqual(T9Syllables.match(""), [])
        XCTAssertTrue(T9Syllables.match("94824").contains("zhuai"))
    }

    func testPendingDigitsAreTheUnlockedTail() {
        XCTAssertEqual(T9Syllables.pendingDigits(in: "64426"), "64426")
        XCTAssertEqual(T9Syllables.pendingDigits(in: "ni'426"), "426")
        XCTAssertEqual(T9Syllables.pendingDigits(in: "ni"), "")
        XCTAssertEqual(T9Syllables.pendingDigits(in: "64'"), "")
        XCTAssertEqual(T9Syllables.pendingDigits(in: ""), "")
    }

    func testMergedKeyPreeditShowsPinyinOfFirstCandidate() {
        XCTAssertEqual(MergedKeyPreedit.display(preedit: "64 426", comment: "ni hao"), "ni hao")
        XCTAssertEqual(MergedKeyPreedit.display(preedit: "你426", comment: "hao"), "你hao")
        // 首选只管第一个音节，后面的编码照旧
        XCTAssertEqual(MergedKeyPreedit.display(preedit: "64 426 9", comment: "ni"), "ni 426 9")
        // 没有拼音可借（英文候选、注释是别的说明）就显示原来的编码
        XCTAssertEqual(MergedKeyPreedit.display(preedit: "64", comment: nil), "64")
        XCTAssertEqual(MergedKeyPreedit.display(preedit: "64", comment: "〔拆字〕"), "64")
        XCTAssertNil(MergedKeyPreedit.display(preedit: nil, comment: "ni"))
    }
}
