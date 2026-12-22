import Foundation
import XCTest
@testable import ClipSyncCore

/// 固定条目同步：键、摘要和合并规则要和安卓 `PinDocTest.kt`、Windows `PinDocTests.cs` 一致
final class PinDocTests: XCTestCase {
    private var dir: URL!

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("IfboardPins-\(UUID().uuidString)", isDirectory: true)
    }

    override func tearDownWithError() throws { try? FileManager.default.removeItem(at: dir) }

    private func store(_ name: String) -> ClipboardStore { ClipboardStore(storageDirectory: dir.appendingPathComponent(name)) }

    func testSharedVectors() {
        XCTAssertEqual(PinDoc.key(for: "你好"), "670d9743542cae3ea7ebe36af56bd536")
        let doc = PinDoc(items: [
            PinDoc.key(for: "你好"): .init(t: "你好", p: true, ts: 1000),
            PinDoc.key(for: "abc"): .init(p: false, d: true, ts: 2000),
        ])
        XCTAssertEqual(doc.digest, "f30b90f743c7ea3b")
        XCTAssertEqual(PinDoc.decode(doc.encoded()), doc)
    }

    func testDecodeOtherPlatformJson() {
        let json = "{\"v\":1,\"items\":{\"\(PinDoc.key(for: "x"))\":{\"t\":\"x\",\"p\":true,\"ts\":5}}}"
        XCTAssertEqual(PinDoc.decode(Data(json.utf8))?.items.values.first?.t, "x")
        XCTAssertNil(PinDoc.decode(Data("oops".utf8)))
    }

    func testNewerWins() {
        let k = PinDoc.key(for: "a")
        let pinned = PinDoc(items: [k: .init(t: "a", p: true, ts: 10)])
        let removed = PinDoc(items: [k: .init(p: false, d: true, ts: 20)])
        XCTAssertEqual(PinDoc.merge(pinned, removed, nowMs: 30), removed)
        XCTAssertEqual(PinDoc.merge(removed, pinned, nowMs: 30), removed)
        XCTAssertTrue(PinDoc.merge(removed, pinned, nowMs: 20 + PinDoc.tombstoneMs).items.isEmpty)
    }

    func testTwoDevicesConverge() {
        let a = store("a"), b = store("b")
        let now = ClipboardStore.nowMs()
        let item = a.addText("地址", timestampMs: now)!
        a.setPinned(id: item.id, pinned: true, nowMs: now)

        XCTAssertTrue(b.mergePins(a.pinDoc()).changed)
        XCTAssertEqual(b.pinnedItems().map(\.text), ["地址"])
        XCTAssertFalse(b.mergePins(a.pinDoc()).changed)
        XCTAssertEqual(a.pinDoc().digest, b.pinDoc().digest)

        // 在 b 上删掉，a 也跟着没了，而且不会被 a 带回来
        b.delete(id: b.pinnedItems()[0].id)
        XCTAssertTrue(a.mergePins(b.pinDoc()).changed)
        XCTAssertTrue(a.pinnedItems().isEmpty)
        XCTAssertFalse(b.mergePins(a.pinDoc()).changed)

        // 再固定一次又能传过去
        let again = a.addText("地址", timestampMs: now + 5)!
        a.setPinned(id: again.id, pinned: true)
        b.mergePins(a.pinDoc())
        XCTAssertEqual(b.pinnedItems().count, 1)
    }

    func testUnpinKeepsTheText() {
        let a = store("a"), b = store("b")
        let item = a.addText("留着")!
        a.setPinned(id: item.id, pinned: true)
        b.mergePins(a.pinDoc())
        a.setPinned(id: item.id, pinned: false)
        b.mergePins(a.pinDoc())
        XCTAssertTrue(b.pinnedItems().isEmpty)
        XCTAssertEqual(b.recentItems().map(\.text), ["留着"])
    }
}
