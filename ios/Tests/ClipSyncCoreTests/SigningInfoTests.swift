import XCTest
@testable import ClipSyncCore

final class SigningInfoTests: XCTestCase {
    private let base = SigningInfo.defaultAppGroupID

    func testUsesTheGroupTheProfileGrants() {
        XCTAssertEqual(SigningInfo.pickAppGroup(profileGroups: ["group.x", base], teamID: "T") { _ in true }, base)
        XCTAssertEqual(SigningInfo.pickAppGroup(profileGroups: ["group.x", base + ".T"], teamID: "T") { _ in true }, base + ".T")
        XCTAssertEqual(SigningInfo.pickAppGroup(profileGroups: ["group.x"], teamID: nil) { _ in false }, "group.x")
    }

    func testFallsBackToWhicheverContainerExists() {
        XCTAssertEqual(SigningInfo.pickAppGroup(profileGroups: [], teamID: "T") { $0.hasSuffix(".T") }, base + ".T")
        XCTAssertEqual(SigningInfo.pickAppGroup(profileGroups: [], teamID: "T") { _ in false }, base)
        XCTAssertEqual(SigningInfo.pickAppGroup(profileGroups: [], teamID: nil) { _ in true }, base)
    }
}
