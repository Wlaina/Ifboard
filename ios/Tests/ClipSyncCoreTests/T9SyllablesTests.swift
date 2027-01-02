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

    func testSingleKeyListsOnlyLegalPinyinInitials() {
        XCTAssertEqual(T9Syllables.initials(for: "2"), ["a", "b", "c"])
        XCTAssertEqual(T9Syllables.initials(for: "3"), ["d", "e", "f"])
        XCTAssertEqual(T9Syllables.initials(for: "4"), ["g", "h"])
        XCTAssertEqual(T9Syllables.initials(for: "5"), ["j", "k", "l"])
        XCTAssertEqual(T9Syllables.initials(for: "6"), ["m", "n", "o"])
        XCTAssertEqual(T9Syllables.initials(for: "7"), ["p", "q", "r", "s"])
        XCTAssertEqual(T9Syllables.initials(for: "8"), ["t"])
        XCTAssertEqual(T9Syllables.initials(for: "9"), ["w", "x", "y", "z"])
        // 中文九键没有 i / u / v 起头的拼音
        let all = "23456789".flatMap { T9Syllables.initials(for: $0) }
        for bad in ["i", "u", "v"] { XCTAssertFalse(all.contains(bad), bad) }
        XCTAssertEqual(T9Syllables.initials(for: "1"), [])
    }

    func testSideListSingleKeyAndLockedPrefix() {
        // 只按了一个键：列起头字母
        XCTAssertEqual(T9Syllables.sideList(forPending: "4"), ["g", "h"])
        // 锁了前缀「ni」再按 7：同样列 p/q/r/s
        let pending = T9Syllables.pendingDigits(in: "ni'7")
        XCTAssertEqual(T9Syllables.sideList(forPending: pending), ["p", "q", "r", "s"])
        // 多键保持不变，仍是长音节在前
        XCTAssertEqual(T9Syllables.sideList(forPending: "64426"), T9Syllables.match("64426"))
        XCTAssertEqual(T9Syllables.sideList(forPending: ""), [])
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
