import Foundation
import XCTest
@testable import ClipSyncCore

/// 覆盖任务 8 新增的核心纯逻辑：Emoji 肤色变体（EmojiModifier）与键盘内部撤销/重做栈（InputUndoManager）
final class UiLogicTests: XCTestCase {

    // MARK: - EmojiModifier

    func testSimpleSkinToneVariants() {
        let variants = EmojiModifier.produceSkinTones(for: "👍")
        XCTAssertNotNil(variants)
        XCTAssertEqual(variants?.count, 6)
        XCTAssertEqual(variants?.first, "👍")
        XCTAssertEqual(variants?[1], "👍🏻")
        XCTAssertEqual(variants?[5], "👍🏿")

        XCTAssertEqual(EmojiModifier.preferredTone(for: "👍", tone: .type4), "👍🏽")
        XCTAssertEqual(EmojiModifier.preferredTone(for: "👍", tone: .default), "👍")
    }

    func testSpecialCase1DropsVS16WhenApplyingTone() {
        // ☝️ (U+261D U+FE0F) 无 EMOJI_PRESENTATION，加肤色时应去掉 U+FE0F
        let toned = EmojiModifier.preferredTone(for: "☝️", tone: .type3)
        XCTAssertFalse(toned.unicodeScalars.contains(Unicode.Scalar(0xFE0F)!))
        XCTAssertEqual(toned, "☝🏼")
    }

    func testSpecialCase2PeopleHoldingHandsSkipsHandshakeTone() {
        // 🧑‍🤝‍🧑 中仅两侧人物可套用肤色，中间 U+1F91D 握手不修饰
        let toned = EmojiModifier.preferredTone(for: "🧑‍🤝‍🧑", tone: .type5)
        let toneCount = toned.unicodeScalars.filter { $0.value == 0x1F3FE }.count
        XCTAssertEqual(toneCount, 2)
    }

    func testNonModifiableAndCrowdedFamilyEmojisReturnNil() {
        XCTAssertNil(EmojiModifier.produceSkinTones(for: "😀"))
        XCTAssertNil(EmojiModifier.produceSkinTones(for: "❤️"))
        // 4 人家庭超过 2 个可修饰基字符，按安卓逻辑不提供肤色变体
        XCTAssertNil(EmojiModifier.produceSkinTones(for: "👨‍👩‍👧‍👦"))
    }

    // MARK: - InputUndoManager

    func testInsertUndoRedoCycle() {
        let mgr = InputUndoManager()
        mgr.recordInsert("你好")
        XCTAssertTrue(mgr.canUndo)
        XCTAssertFalse(mgr.canRedo)

        let undo = mgr.popUndo(documentBeforeCursor: "说你好")
        XCTAssertEqual(undo, InputUndoManager.Action(deleteCount: 2, insertText: ""))
        XCTAssertTrue(mgr.canRedo)

        let redo = mgr.popRedo(documentBeforeCursor: "说")
        XCTAssertEqual(redo, InputUndoManager.Action(deleteCount: 0, insertText: "你好"))
        XCTAssertFalse(mgr.canRedo)
    }

    func testDeleteUndoRedoCycle() {
        let mgr = InputUndoManager()
        mgr.recordDelete("world")

        let undo = mgr.popUndo(documentBeforeCursor: "hello ")
        XCTAssertEqual(undo, InputUndoManager.Action(deleteCount: 0, insertText: "world"))

        let redo = mgr.popRedo(documentBeforeCursor: "hello world")
        XCTAssertEqual(redo, InputUndoManager.Action(deleteCount: 5, insertText: ""))
    }

    func testUndoAbortsSafelyWhenCursorContextMismatch() {
        let mgr = InputUndoManager()
        mgr.recordInsert("abc")
        // 光标被用户手动挪到了其他位置，末尾不再是 "abc"
        let undo = mgr.popUndo(documentBeforeCursor: "xyz")
        XCTAssertNil(undo)
        XCTAssertFalse(mgr.canUndo)
    }

    func testReplaceUndoRedoAndRingBufferCapacity() {
        let mgr = InputUndoManager(maxEntries: 4)
        for i in 1...6 {
            mgr.recordInsert("\(i)")
        }
        // 只保留最近 4 条 (3, 4, 5, 6)
        XCTAssertEqual(mgr.popUndo(documentBeforeCursor: "123456"), InputUndoManager.Action(deleteCount: 1, insertText: ""))
        XCTAssertEqual(mgr.popUndo(documentBeforeCursor: "12345"), InputUndoManager.Action(deleteCount: 1, insertText: ""))
        XCTAssertEqual(mgr.popUndo(documentBeforeCursor: "1234"), InputUndoManager.Action(deleteCount: 1, insertText: ""))
        XCTAssertEqual(mgr.popUndo(documentBeforeCursor: "123"), InputUndoManager.Action(deleteCount: 1, insertText: ""))
        XCTAssertNil(mgr.popUndo(documentBeforeCursor: "12"))

        mgr.recordReplace(old: "teh ", new: "the ")
        XCTAssertEqual(mgr.popUndo(documentBeforeCursor: "in the "), InputUndoManager.Action(deleteCount: 4, insertText: "teh "))
        XCTAssertEqual(mgr.popRedo(documentBeforeCursor: "in teh "), InputUndoManager.Action(deleteCount: 4, insertText: "the "))
    }

    // MARK: - CandidateTapGuard（候选点按即时响应与防异步刷新吞触控/点错词）

    func testCandidateTapGuardLocksItemAndDefersBackgroundRefreshWhileTouching() {
        var guardState = CandidateTapGuard<String>(maxDragDistance: 12)
        let cellRect = CGRect(x: 4, y: 0, width: 64, height: 40)

        // 手指按下第 0 个候选「你好」
        guardState.begin(index: 0, item: "你好", at: CGPoint(x: 32, y: 20))
        XCTAssertTrue(guardState.isTouching)

        // 按下到抬手之间，后台邻键纠错试图把「拟好」顶到第 0 位：必须暂存，不能打断当前点按
        let applyNow = guardState.shouldApplyRefreshNow(
            items: ["拟好", "你好"],
            hasMore: true,
            resetScroll: false,
            deferIfTouching: true
        )
        XCTAssertFalse(applyNow)
        XCTAssertEqual(guardState.deferredRefresh?.items, ["拟好", "你好"])

        // 手指轻微抖动 5pt 仍在点按容差内，抬手必须立刻上屏按下时锁定的「你好」
        XCTAssertTrue(guardState.move(to: CGPoint(x: 36, y: 23), insideBounds: cellRect))
        let picked = guardState.end(at: CGPoint(x: 36, y: 23), insideBounds: cellRect)
        XCTAssertEqual(picked, "你好")
        XCTAssertFalse(guardState.isTouching)
        // 已成功上屏，过时的后台纠错刷新应被丢弃
        XCTAssertNil(guardState.takeDeferredRefresh())
    }

    func testCandidateTapGuardCancelsOnDragAndFlushesDeferredRefresh() {
        var guardState = CandidateTapGuard<String>(maxDragDistance: 12)
        let cellRect = CGRect(x: 4, y: 0, width: 64, height: 40)

        guardState.begin(index: 0, item: "你好", at: CGPoint(x: 32, y: 20))
        XCTAssertFalse(
            guardState.shouldApplyRefreshNow(
                items: ["拟好", "你好"],
                hasMore: false,
                resetScroll: false,
                deferIfTouching: true
            )
        )

        // 横向滑动超过 12pt：视为滚动，取消本次点按并在松手后补刷暂存的候选
        XCTAssertFalse(guardState.move(to: CGPoint(x: 52, y: 20), insideBounds: cellRect))
        XCTAssertNil(guardState.end(at: CGPoint(x: 52, y: 20), insideBounds: cellRect))
        XCTAssertEqual(guardState.takeDeferredRefresh()?.items, ["拟好", "你好"])
        XCTAssertNil(guardState.takeDeferredRefresh())
    }

    func testCandidateTapGuardNewKeypressRefreshOverridesDeferred() {
        var guardState = CandidateTapGuard<String>()
        guardState.begin(index: 0, item: "你", at: CGPoint(x: 20, y: 20))
        XCTAssertFalse(
            guardState.shouldApplyRefreshNow(
                items: ["拟", "你"],
                hasMore: false,
                resetScroll: false,
                deferIfTouching: true
            )
        )
        // 新按键触发的刷新（deferIfTouching = false）应立即应用并清掉旧暂存
        XCTAssertTrue(
            guardState.shouldApplyRefreshNow(
                items: ["你好"],
                hasMore: false,
                resetScroll: true,
                deferIfTouching: false
            )
        )
        guardState.cancel()
        XCTAssertNil(guardState.takeDeferredRefresh())
    }
}
