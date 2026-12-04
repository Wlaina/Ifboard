import Foundation

/// 键盘扩展内部的轻量撤销 / 重做栈：
/// iOS 的 `UITextDocumentProxy` 无法向宿主 App 发送 `Ctrl+Z` / `Ctrl+Shift+Z`，
/// 因此由 Ifboard 记录本次输入会话中自身执行的插入、删除与替换操作，支持点按撤销与长按重做。
/// 若宿主光标被用户手动移走或前文不再匹配，安全放弃而不破坏输入框内容。
final class InputUndoManager {
    enum EditOp: Equatable {
        /// 光标处插入了 `text`
        case insert(String)
        /// 光标前删除了 `text`（按正常顺序存储，例如删掉 "你好" 时存储 "你好"）
        case delete(String)
        /// 将光标前 `old` 替换为 `new`（例如自动更正、域名后缀撤回空格）
        case replace(old: String, new: String)
    }

    struct Action: Equatable {
        /// 需要先调用 `deleteBackward()` 的字符数（Swift Character 计数）
        let deleteCount: Int
        /// 随后需要调用 `insertText(_:)` 插入的文本（可为空）
        let insertText: String
    }

    private let maxEntries: Int
    private var undoStack: [EditOp] = []
    private var redoStack: [EditOp] = []

    init(maxEntries: Int = 40) {
        self.maxEntries = max(4, maxEntries)
    }

    var canUndo: Bool { !undoStack.isEmpty }
    var canRedo: Bool { !redoStack.isEmpty }

    func reset() {
        undoStack.removeAll(keepingCapacity: true)
        redoStack.removeAll(keepingCapacity: true)
    }

    func recordInsert(_ text: String) {
        guard !text.isEmpty else { return }
        push(.insert(text))
    }

    func recordDelete(_ deletedText: String) {
        guard !deletedText.isEmpty else { return }
        push(.delete(deletedText))
    }

    func recordReplace(old: String, new: String) {
        guard old != new else { return }
        push(.replace(old: old, new: new))
    }

    private func push(_ op: EditOp) {
        redoStack.removeAll(keepingCapacity: true)
        undoStack.append(op)
        if undoStack.count > maxEntries {
            undoStack.removeFirst(undoStack.count - maxEntries)
        }
    }

    /// 尝试计算并弹出一步撤销动作；若光标前文本与记录不符则返回 nil（同时清空失效栈，防止误删）
    func popUndo(documentBeforeCursor: String?) -> Action? {
        guard let op = undoStack.last else { return nil }
        let before = documentBeforeCursor ?? ""
        switch op {
        case .insert(let inserted):
            guard before.hasSuffix(inserted) else {
                undoStack.removeAll(keepingCapacity: true)
                return nil
            }
            undoStack.removeLast()
            redoStack.append(op)
            return Action(deleteCount: inserted.count, insertText: "")

        case .delete(let deleted):
            undoStack.removeLast()
            redoStack.append(op)
            return Action(deleteCount: 0, insertText: deleted)

        case .replace(let old, let new):
            guard before.hasSuffix(new) else {
                undoStack.removeAll(keepingCapacity: true)
                return nil
            }
            undoStack.removeLast()
            redoStack.append(op)
            return Action(deleteCount: new.count, insertText: old)
        }
    }

    /// 尝试计算并弹出一步重做动作；若光标前文本与记录不符则返回 nil
    func popRedo(documentBeforeCursor: String?) -> Action? {
        guard let op = redoStack.last else { return nil }
        let before = documentBeforeCursor ?? ""
        switch op {
        case .insert(let inserted):
            redoStack.removeLast()
            undoStack.append(op)
            return Action(deleteCount: 0, insertText: inserted)

        case .delete(let deleted):
            guard before.hasSuffix(deleted) else {
                redoStack.removeAll(keepingCapacity: true)
                return nil
            }
            redoStack.removeLast()
            undoStack.append(op)
            return Action(deleteCount: deleted.count, insertText: "")

        case .replace(let old, let new):
            guard before.hasSuffix(old) else {
                redoStack.removeAll(keepingCapacity: true)
                return nil
            }
            redoStack.removeLast()
            undoStack.append(op)
            return Action(deleteCount: old.count, insertText: new)
        }
    }
}
