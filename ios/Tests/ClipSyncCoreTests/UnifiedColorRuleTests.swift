import XCTest
@testable import ClipSyncCore

final class UnifiedColorRuleTests: XCTestCase {
    private func value(_ keys: Set<String>, _ shared: [String: Any] = [:]) -> Bool {
        UnifiedColorRule.initialValue(localKeys: keys, shared: shared)
    }

    func testFreshInstallIsOn() {
        XCTAssertTrue(value([]))
        XCTAssertTrue(value(["AppleLanguages", "NSInterfaceStyle"]), "系统自己的键不算")
        XCTAssertTrue(value(["ifboard.diag.launch_trace"]), "键盘载入时写的足迹不算")
    }

    func testUpdateIsOffWhetherOrNotASkinWasPicked() {
        XCTAssertFalse(value(["ifboard.kb.seen"]))
        XCTAssertFalse(value(["ifboard.theme.style", "ifboard.theme.custom_seed"]))
        XCTAssertFalse(value(["ifb_sync_method"]))
    }

    /// 没有 App Group 时主 App 和键盘各存各的：后启动的那边跟先定下来的走
    func testBothSidesAgree() {
        XCTAssertTrue(value([], [UnifiedColorRule.key: true, "ifboard.kb.seen": true]))
        XCTAssertFalse(value([], [UnifiedColorRule.key: false]))
        XCTAssertFalse(value([], ["ifboard.kb.seen": true]), "另一边是旧版留下的设置")
    }
}
