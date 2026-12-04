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
}
