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
            let ts = baseTs + Int64(i * 1000)
            store.addText("item-\(i)", timestampMs: ts, nowMs: ts)
        }
        let recent = store.recentItems(nowMs: baseTs + 30_000)
        XCTAssertEqual(recent.count, 20)
        XCTAssertEqual(recent.first?.text, "item-25")
        XCTAssertEqual(recent.last?.text, "item-6")

        // 固定其中 3 条，再写入 25 条新记录，已固定条目必须全部保留
        let pinnedIds = recent.suffix(3).map { $0.id }
        for id in pinnedIds {
            store.setPinned(id: id, pinned: true, nowMs: baseTs + 30_000)
        }
        for i in 26...50 {
            let ts = baseTs + Int64(i * 1000)
            store.addText("item-\(i)", timestampMs: ts, nowMs: ts)
        }
        XCTAssertEqual(store.pinnedItems(nowMs: baseTs + 60_000).count, 3)
        XCTAssertEqual(store.recentItems(nowMs: baseTs + 60_000).count, 20)
    }

    func testRetentionAge1DayAndPinnedExempt() {
        let store = ClipboardStore(storageDirectory: tempDir)
        let nowMs: Int64 = 1_700_100_000_000
        let oneDayMs = ClipboardStore.maxUnpinnedAgeMs

        let oldPinnedTs = nowMs - oneDayMs - 5000
        let oldPinned = store.addText("old-pinned", timestampMs: oldPinnedTs, nowMs: oldPinnedTs)!
        store.setPinned(id: oldPinned.id, pinned: true, nowMs: oldPinnedTs)

        let oldUnpinnedTs = nowMs - oneDayMs - 1000
        store.addText("old-unpinned", timestampMs: oldUnpinnedTs, nowMs: oldUnpinnedTs)
        store.addText("fresh-unpinned", timestampMs: nowMs - 60_000, nowMs: nowMs)

        let recent = store.recentItems(nowMs: nowMs)
        let pinned = store.pinnedItems(nowMs: nowMs)
        XCTAssertEqual(recent.map { $0.text }, ["fresh-unpinned"])
        XCTAssertEqual(pinned.map { $0.text }, ["old-pinned"])
    }

    func testKeepForeverSurvivesNewProcess() {
        let nowMs = ClipboardStore.nowMs()
        let oldTs = nowMs - 3 * ClipboardStore.maxUnpinnedAgeMs
        let first = ClipboardStore(storageDirectory: tempDir)
        first.setKeep(.forever, nowMs: nowMs)
        first.addText("old-but-kept", timestampMs: oldTs, nowMs: nowMs)
        XCTAssertEqual(first.recentItems(nowMs: nowMs).map { $0.text }, ["old-but-kept"])

        // 模拟下一次进程启动：新实例读盘时不能按默认的 1 天把它清掉
        let second = ClipboardStore(storageDirectory: tempDir)
        XCTAssertEqual(second.recentItems(nowMs: nowMs).map { $0.text }, ["old-but-kept"])

        // 改回 1 天：立即清掉
        second.setKeep(.day1, nowMs: nowMs)
        XCTAssertTrue(second.recentItems(nowMs: nowMs).isEmpty)
        let third = ClipboardStore(storageDirectory: tempDir)
        XCTAssertTrue(third.recentItems(nowMs: nowMs).isEmpty)
    }

    func testDeduplicateAndClearUnpinned() {
        let store = ClipboardStore(storageDirectory: tempDir)
        let baseTs: Int64 = 1_700_000_000_000
        let first = store.addText("hello", timestampMs: baseTs, nowMs: baseTs)!
        store.setPinned(id: first.id, pinned: true, nowMs: baseTs)
        store.addText("world", timestampMs: baseTs + 1000, nowMs: baseTs + 1000)
        // 重复内容应更新时间戳而不产生新条目，且保持固定状态
        let dup = store.addText("hello", timestampMs: baseTs + 2000, nowMs: baseTs + 2000)!
        XCTAssertEqual(dup.id, first.id)
        XCTAssertTrue(dup.pinned)
        XCTAssertEqual(dup.timestampMs, baseTs + 2000)

        let removed = store.clearUnpinned()
        XCTAssertEqual(removed, 1)
        XCTAssertTrue(store.recentItems(nowMs: baseTs + 3000).isEmpty)
        XCTAssertEqual(store.pinnedItems(nowMs: baseTs + 3000).count, 1)
    }

    func testConfigurableUnpinnedHistoryLimit() {
        let store = ClipboardStore(storageDirectory: tempDir)
        let baseTs: Int64 = 1_700_000_000_000
        store.setMaxUnpinnedLimit(30, nowMs: baseTs)
        XCTAssertEqual(store.maxUnpinnedLimit, 30)

        for i in 1...35 {
            let ts = baseTs + Int64(i * 1000)
            store.addText("clip-\(i)", timestampMs: ts, nowMs: ts)
        }
        XCTAssertEqual(store.recentItems(nowMs: baseTs + 40_000).count, 30)

        // 调低上限后立刻按新上限裁剪最旧条目
        store.setMaxUnpinnedLimit(12, nowMs: baseTs + 40_000)
        let trimmed = store.recentItems(nowMs: baseTs + 40_000)
        XCTAssertEqual(trimmed.count, 12)
        XCTAssertEqual(trimmed.first?.text, "clip-35")
        XCTAssertEqual(trimmed.last?.text, "clip-24")
    }
}
