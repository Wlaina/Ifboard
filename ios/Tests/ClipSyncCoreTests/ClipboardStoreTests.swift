import Foundation
import XCTest
@testable import ClipSyncCore

/// 校验剪贴板历史保留规则（与安卓一致）：未固定条目 1 天 / 20 条上限，已固定条目不受限制
final class ClipboardStoreTests: XCTestCase {
    private var tempDir: URL!

    override func setUpWithError() throws {
        tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("IfboardClipboardStoreTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: tempDir)
    }

    func testRetentionLimit20AndPinnedExempt() {
        let store = ClipboardStore(storageDirectory: tempDir)
        let baseTs: Int64 = 1_700_000_000_000

        // 插入 25 条未固定记录，应仅保留最新的 20 条
        for i in 1...25 {
            store.addText("item-\(i)", timestampMs: baseTs + Int64(i * 1000))
        }
        let recent = store.recentItems(nowMs: baseTs + 30_000)
        XCTAssertEqual(recent.count, 20)
        XCTAssertEqual(recent.first?.text, "item-25")
        XCTAssertEqual(recent.last?.text, "item-6")

        // 固定其中 3 条，再写入 25 条新记录，已固定条目必须全部保留
        let pinnedIds = recent.suffix(3).map { $0.id }
        for id in pinnedIds {
            store.setPinned(id: id, pinned: true)
        }
        for i in 26...50 {
            store.addText("item-\(i)", timestampMs: baseTs + Int64(i * 1000))
        }
        XCTAssertEqual(store.pinnedItems(nowMs: baseTs + 60_000).count, 3)
        XCTAssertEqual(store.recentItems(nowMs: baseTs + 60_000).count, 20)
    }

    func testRetentionAge1DayAndPinnedExempt() {
        let store = ClipboardStore(storageDirectory: tempDir)
        let nowMs: Int64 = 1_700_100_000_000
        let oneDayMs = ClipboardStore.maxUnpinnedAgeMs

        let oldPinned = store.addText("old-pinned", timestampMs: nowMs - oneDayMs - 5000)!
        store.setPinned(id: oldPinned.id, pinned: true)
        store.addText("old-unpinned", timestampMs: nowMs - oneDayMs - 1000)
        store.addText("fresh-unpinned", timestampMs: nowMs - 60_000)

        let recent = store.recentItems(nowMs: nowMs)
        let pinned = store.pinnedItems(nowMs: nowMs)
        XCTAssertEqual(recent.map { $0.text }, ["fresh-unpinned"])
        XCTAssertEqual(pinned.map { $0.text }, ["old-pinned"])
    }

    func testDeduplicateAndClearUnpinned() {
        let store = ClipboardStore(storageDirectory: tempDir)
        let baseTs: Int64 = 1_700_000_000_000
        let first = store.addText("hello", timestampMs: baseTs)!
        store.setPinned(id: first.id, pinned: true)
        store.addText("world", timestampMs: baseTs + 1000)
        // 重复内容应更新时间戳而不产生新条目，且保持固定状态
        let dup = store.addText("hello", timestampMs: baseTs + 2000)!
        XCTAssertEqual(dup.id, first.id)
        XCTAssertTrue(dup.pinned)
        XCTAssertEqual(dup.timestampMs, baseTs + 2000)

        let removed = store.clearUnpinned()
        XCTAssertEqual(removed, 1)
        XCTAssertTrue(store.recentItems(nowMs: baseTs + 3000).isEmpty)
        XCTAssertEqual(store.pinnedItems(nowMs: baseTs + 3000).count, 1)
    }
}
