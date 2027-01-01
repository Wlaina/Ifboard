/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.cursor

/**
 * 拼音写在输入框里（inline preedit）时的延迟光标状态机。
 *
 * 1. 只移动光标（点输入框、拖光标、空格滑动、方向键）时，不立刻把光标发给引擎，
 *    避免引擎重算候选而丢掉整串候选（如 `an jisn` 光标移到 `s` 前仍保持整串候选）。
 * 2. 直到发生实际编辑（输入字母/分隔符、退格、前删）时，才把挂起的光标同步给引擎；
 *    编辑完成后把引擎光标送回末尾以更新整串候选，同时把输入框里的视觉光标留在编辑处。
 * 3. 严格保护边界（`0` / `length`）与宿主选区，避免移动光标时直接提交拼音或破坏宿主文字。
 */
class InlinePreeditCursor {

    enum class Move {
        Left,
        Right,
        Home,
        End,
        Stay
    }

    enum class EditKind {
        Insert,
        Backspace,
        ForwardDelete
    }

    sealed class MoveResult {
        data object Ignored : MoveResult()
        data object Clamp : MoveResult()
        data class MoveTo(val target: Int, val offset: Int) : MoveResult()
    }

    sealed class SelectionAction {
        data object Ignore : SelectionAction()
        data object RestoreComposingOnly : SelectionAction()
        data class Park(val offset: Int) : SelectionAction()
        data class RestoreComposingAndPark(val offset: Int) : SelectionAction()
        data object FinishComposing : SelectionAction()
    }

    data class SelectionDecision(
        val calibratedStart: Int? = null,
        val calibratedEnd: Int? = null,
        val action: SelectionAction
    )

    sealed class EditDecision {
        /** 边界安全拦截（如在拼音最前按退格、在拼音最后按前删），不发给引擎也不删正文 */
        data object Swallow : EditDecision()

        /** 光标与引擎已同步，走原有快路径即可 */
        data object PassThrough : EditDecision()

        /** 需要先发 [PreeditEdit.caret] / [PreeditEdit.caretToEnd] 同步光标，再执行实际编辑 */
        data class SyncCaretThenEdit(val caretCodePoint: Int, val caretAtEnd: Boolean) : EditDecision()
    }

    data class AnchorToken(val id: Long, val anchor: String)

    private var uiText: String = ""
    private var uiEngineCursor: Int = 0
    private var uiDeferredCursor: Int? = null

    private var fcitxDeferredCursor: Int? = null
    private var nextAnchorId: Long = 1L
    private val pendingEndAnchors = ArrayDeque<AnchorToken>()
    private var editInFlight: Int = 0
    private var pendingClears: Int = 0

    @Synchronized
    fun reset() {
        uiText = ""
        uiEngineCursor = 0
        uiDeferredCursor = null
        fcitxDeferredCursor = null
        pendingEndAnchors.clear()
        editInFlight = 0
        pendingClears = 0
    }

    @Synchronized
    fun clearDeferred() {
        uiDeferredCursor = null
        fcitxDeferredCursor = null
        pendingEndAnchors.clear()
        pendingClears = 0
    }

    /**
     * 主线程准备通过 Fcitx 队列执行非编辑键（空格/回车/取消/点选/音节替换等）前调用：
     * 先清掉 UI 侧延迟光标并标记待清理，保留 `fcitxDeferredCursor`，
     * 避免抢先覆盖排在队列前面的 `postInlineEdit`；随后在 Fcitx 队列中调用 [finishClearDeferred]。
     */
    @Synchronized
    fun beginClearDeferred() {
        uiDeferredCursor = null
        pendingClears++
    }

    /** Fcitx 队列中与 [beginClearDeferred] 配对执行：安全清理 Fcitx 侧延迟光标与锚点 */
    @Synchronized
    fun finishClearDeferred() {
        fcitxDeferredCursor = null
        pendingEndAnchors.clear()
        pendingClears = (pendingClears - 1).coerceAtLeast(0)
    }

    @Synchronized
    fun hasDeferred(): Boolean = uiDeferredCursor != null || fcitxDeferredCursor != null

    @Synchronized
    fun hasText(): Boolean = uiText.isNotEmpty()

    @Synchronized
    fun currentUiText(): String = uiText

    @Synchronized
    fun currentDeferredOffset(): Int? = uiDeferredCursor

    @Synchronized
    fun activeOffset(length: Int = uiText.length): Int =
        (uiDeferredCursor ?: uiEngineCursor).coerceIn(0, length.coerceAtLeast(0))

    @Synchronized
    fun isEngineAtEnd(): Boolean = uiText.isNotEmpty() && uiEngineCursor >= uiText.length

    /** 当 [text] 与当前状态机记录的拼音一致时，返回应显示的视觉光标偏移；不一致或为空返回 null */
    @Synchronized
    fun visualCursorFor(text: String): Int? =
        if (text.isNotEmpty() && text == uiText) activeOffset(text.length) else null

    @Synchronized
    fun isAtStart(): Boolean = uiText.isNotEmpty() && activeOffset() == 0

    @Synchronized
    fun isAtEnd(): Boolean = uiText.isNotEmpty() && activeOffset() >= uiText.length

    /** 用户在输入框里把光标移到了 composing 内的 [offset]（UTF-16 字符偏移） */
    @Synchronized
    fun onCursorMoved(offset: Int) {
        if (uiText.isEmpty()) {
            uiDeferredCursor = null
            fcitxDeferredCursor = null
            return
        }
        val clamped = offset.coerceIn(0, uiText.length)
        val deferred = clamped.takeIf { it != uiEngineCursor }
        uiDeferredCursor = deferred
        fcitxDeferredCursor = deferred
    }

    /**
     * 在独立拼音栏内移动光标（不依赖宿主 composing 与选区，坐标范围始终为 `0..uiText.length`）。
     * 到达首尾边界时安全停在边界内（[MoveResult.Clamp]），不会越界提交或动到宿主正文。
     */
    @Synchronized
    fun move(direction: Move): MoveResult {
        if (uiText.isEmpty()) return MoveResult.Ignored
        val cur = activeOffset()
        return move(direction, 0, uiText.length, cur, cur)
    }

    /**
     * 通过方向键 / 空格滑动 / 触控板在行内拼音里移动光标。
     * 到达首尾边界时停在边界内（[MoveResult.Clamp]），不会越界触发提交拼音。
     */
    @Synchronized
    fun move(
        direction: Move,
        composingStart: Int,
        composingEnd: Int,
        selStart: Int,
        selEnd: Int
    ): MoveResult {
        if (uiText.isEmpty() || composingStart < 0 || composingEnd - composingStart != uiText.length) {
            return MoveResult.Ignored
        }
        if (selStart < 0 || selEnd < 0) return MoveResult.Ignored
        val s = minOf(selStart, selEnd)
        val e = maxOf(selStart, selEnd)

        if (s != e) {
            if (s !in composingStart..composingEnd || e !in composingStart..composingEnd) {
                return MoveResult.Ignored
            }
            val next = when (direction) {
                Move.Left -> s - composingStart
                Move.Right -> e - composingStart
                Move.Home -> 0
                Move.End -> uiText.length
                Move.Stay -> return MoveResult.Clamp
            }
            onCursorMoved(next)
            return MoveResult.MoveTo(composingStart + next, next)
        }

        val cur = if (s in composingStart..composingEnd) s - composingStart else activeOffset()
        val next = when (direction) {
            Move.Left -> {
                if (cur <= 0) return MoveResult.Clamp
                val step = CursorStep.left(uiText.substring(0, cur)).coerceAtLeast(1)
                (cur - step).coerceAtLeast(0)
            }
            Move.Right -> {
                if (cur >= uiText.length) return MoveResult.Clamp
                val step = CursorStep.right(uiText.substring(cur)).coerceAtLeast(1)
                (cur + step).coerceAtMost(uiText.length)
            }
            Move.Home -> {
                if (cur <= 0) return MoveResult.Clamp
                0
            }
            Move.End -> {
                if (cur >= uiText.length) return MoveResult.Clamp
                uiText.length
            }
            Move.Stay -> return MoveResult.Clamp
        }
        onCursorMoved(next)
        return MoveResult.MoveTo(composingStart + next, next)
    }

    /**
     * 评估宿主 `onUpdateSelection` 回调，保证边界与宿主选区安全：
     * - 负数选区直接忽略，避免误提交。
     * - 宿主给出有效且等长的 composing 区间时先校准，防止偏移导致误判“点到拼音外面”。
     * - 宿主选区在 composing 内部时不强行塌缩，仅清除点状延迟光标；跨出/在外部时安全结束 composing。
     * - 光标落在 composing 内部（含首尾边界）时只挂起光标，不通知引擎重算；若宿主丢掉了 composing 标记则要求校验文本后恢复。
     */
    @Synchronized
    fun evaluateHostSelection(
        composingStart: Int,
        composingEnd: Int,
        composingLen: Int,
        rawSelStart: Int,
        rawSelEnd: Int,
        rawCandStart: Int,
        rawCandEnd: Int,
        predictionMatched: Boolean
    ): SelectionDecision {
        if (rawSelStart < 0 || rawSelEnd < 0) {
            return SelectionDecision(action = SelectionAction.Ignore)
        }
        val selStart = minOf(rawSelStart, rawSelEnd)
        val selEnd = maxOf(rawSelStart, rawSelEnd)
        val hasHostComposing = rawCandStart >= 0 && rawCandEnd > rawCandStart

        var cStart = composingStart
        var cEnd = composingEnd
        var calStart: Int? = null
        var calEnd: Int? = null
        if (composingLen > 0 && hasHostComposing && rawCandEnd - rawCandStart == composingLen) {
            if (rawCandStart != cStart || rawCandEnd != cEnd) {
                cStart = rawCandStart
                cEnd = rawCandEnd
                calStart = cStart
                calEnd = cEnd
            }
        }

        if (predictionMatched) {
            val action = if (composingLen > 0 && !hasHostComposing && selStart == selEnd && selStart in cStart..cEnd) {
                SelectionAction.RestoreComposingOnly
            } else {
                SelectionAction.Ignore
            }
            return SelectionDecision(calStart, calEnd, action)
        }

        if (selStart != selEnd) {
            clearDeferred()
            if (composingLen <= 0) {
                return SelectionDecision(calStart, calEnd, SelectionAction.Ignore)
            }
            val inside = selStart in cStart..cEnd && selEnd in cStart..cEnd
            val action = if (inside) SelectionAction.Ignore else SelectionAction.FinishComposing
            return SelectionDecision(calStart, calEnd, action)
        }

        if (composingLen <= 0) {
            return SelectionDecision(calStart, calEnd, SelectionAction.Ignore)
        }

        if (selStart in cStart..cEnd) {
            val offset = (selStart - cStart).coerceIn(0, composingLen)
            val action = if (!hasHostComposing) {
                SelectionAction.RestoreComposingAndPark(offset)
            } else {
                SelectionAction.Park(offset)
            }
            return SelectionDecision(calStart, calEnd, action)
        }

        return SelectionDecision(calStart, calEnd, SelectionAction.FinishComposing)
    }

    /**
     * Fcitx 线程上即将执行实际编辑前调用：决定拦截、直通，还是先同步挂起的光标。
     */
    @Synchronized
    fun prepareEdit(kind: EditKind, engineText: String, engineCursor: Int): EditDecision {
        if (engineText.isEmpty()) {
            reset()
            return EditDecision.PassThrough
        }
        val normEngineCursor = engineCursor.takeIf { it in 0..engineText.length } ?: engineText.length
        val target = (fcitxDeferredCursor ?: normEngineCursor).coerceIn(0, engineText.length)
        if (kind == EditKind.Backspace && target == 0) {
            return EditDecision.Swallow
        }
        if (kind == EditKind.ForwardDelete && target >= engineText.length) {
            return EditDecision.Swallow
        }
        if (fcitxDeferredCursor == null && target == normEngineCursor) {
            return EditDecision.PassThrough
        }
        editInFlight++
        val cp = engineText.codePointCount(0, target)
        return EditDecision.SyncCaretThenEdit(cp, caretAtEnd = target >= engineText.length)
    }

    /**
     * Fcitx 线程执行完实际编辑键后、发送 `caretToEnd()` 之前调用。
     * 若编辑后引擎光标仍落在拼音中间，返回非空 [AnchorToken]，调用方应紧接着发送 `caretToEnd()`。
     */
    @Synchronized
    fun afterEditBeforeCaretEnd(editedText: String, editedCursor: Int): AnchorToken? {
        if (editedText.isEmpty() || editedCursor !in 0 until editedText.length) {
            fcitxDeferredCursor = null
            editInFlight = (editInFlight - 1).coerceAtLeast(0)
            return null
        }
        val token = AnchorToken(nextAnchorId++, nonSpacePrefix(editedText, editedCursor))
        pendingEndAnchors.addLast(token)
        return token
    }

    /**
     * Fcitx 线程发送 `caretToEnd()` 之后调用：同步更新下一次连打会看到的 `fcitxDeferredCursor`。
     */
    @Synchronized
    fun afterCaretEnd(token: AnchorToken, finalText: String, finalCursor: Int) {
        editInFlight = (editInFlight - 1).coerceAtLeast(0)
        val atEnd = finalCursor < 0 || finalCursor >= finalText.length
        if (finalText.isEmpty() || !atEnd) {
            pendingEndAnchors.removeAll { it.id == token.id }
            fcitxDeferredCursor = null
            return
        }
        val mapped = mapAnchor(token.anchor, finalText)
        fcitxDeferredCursor = mapped.takeIf { it != finalText.length }
    }

    /** 异常/取消时的兜底回收，避免 `editInFlight` 或锚点泄漏 */
    @Synchronized
    fun abortEdit(token: AnchorToken? = null) {
        editInFlight = (editInFlight - 1).coerceAtLeast(0)
        if (token != null) pendingEndAnchors.removeAll { it.id == token.id }
    }

    /**
     * 主线程收到 `InputPanelEvent` 时调用：返回应显示在输入框里的视觉光标偏移（空拼音返回 -1）。
     */
    @Synchronized
    fun onInputPanelPreedit(incomingText: String, incomingCursor: Int): Int {
        if (incomingText.isEmpty()) {
            uiText = ""
            uiEngineCursor = 0
            uiDeferredCursor = null
            if (editInFlight == 0) {
                fcitxDeferredCursor = null
                pendingEndAnchors.clear()
            }
            return -1
        }
        val atEnd = incomingCursor < 0 || incomingCursor >= incomingText.length
        val normCursor = if (atEnd) incomingText.length else incomingCursor.coerceIn(0, incomingText.length)

        if (atEnd && pendingEndAnchors.isNotEmpty()) {
            val token = pendingEndAnchors.removeFirst()
            if (pendingClears > 0) {
                uiText = incomingText
                uiEngineCursor = incomingText.length
                uiDeferredCursor = null
                return incomingText.length
            }
            val mapped = mapAnchor(token.anchor, incomingText)
            uiText = incomingText
            uiEngineCursor = incomingText.length
            uiDeferredCursor = mapped.takeIf { it != incomingText.length }
            return mapped
        }

        if (!atEnd) {
            uiText = incomingText
            uiEngineCursor = normCursor
            uiDeferredCursor = null
            return normCursor
        }

        if (incomingText == uiText && uiDeferredCursor != null) {
            uiEngineCursor = incomingText.length
            return uiDeferredCursor!!.coerceIn(0, incomingText.length)
        }

        uiText = incomingText
        uiEngineCursor = incomingText.length
        uiDeferredCursor = null
        if (editInFlight == 0) {
            fcitxDeferredCursor = null
        }
        return incomingText.length
    }

    companion object {
        /** 在行内拼音中间触发实际编辑的文本键（字母和音节分隔符） */
        fun isInlineEditText(act: String): Boolean {
            if (act.length != 1) return false
            val c = act[0]
            return c in 'a'..'z' || c in 'A'..'Z' || c == '\''
        }

        /** 提取光标前去掉引擎分词空格的前缀，用于 `caretToEnd()` 重新分词后定位视觉光标 */
        fun nonSpacePrefix(text: String, cursor: Int): String =
            text.substring(0, cursor.coerceIn(0, text.length)).filter { it != ' ' }

        /** 把 [anchor] 映射回重新分词后的 [target] 中的 UTF-16 偏移 */
        fun mapAnchor(anchor: String, target: String): Int {
            if (anchor.isEmpty()) return 0
            var ai = 0
            var ti = 0
            while (ai < anchor.length && ti < target.length) {
                if (target[ti] == ' ') {
                    ti++
                    continue
                }
                ai++
                ti++
            }
            return ti
        }
    }
}

/**
 * 退格键上滑删除策略：有正在打的拼音/组字时先只清拼音，再次上滑才清空整个输入框。
 */
object DeleteAllPolicy {
    enum class Action {
        ClearPreeditOnly,
        ClearAllText
    }

    fun decide(preeditEmpty: Boolean, hasComposing: Boolean): Action =
        if (!preeditEmpty || hasComposing) Action.ClearPreeditOnly else Action.ClearAllText
}
