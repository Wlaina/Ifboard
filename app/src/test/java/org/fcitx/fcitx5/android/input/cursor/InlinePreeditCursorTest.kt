/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.cursor

import org.fcitx.fcitx5.android.input.cursor.InlinePreeditCursor.EditDecision
import org.fcitx.fcitx5.android.input.cursor.InlinePreeditCursor.EditKind
import org.fcitx.fcitx5.android.input.cursor.InlinePreeditCursor.Move
import org.fcitx.fcitx5.android.input.cursor.InlinePreeditCursor.MoveResult
import org.fcitx.fcitx5.android.input.cursor.InlinePreeditCursor.SelectionAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InlinePreeditCursorTest {

    @Test
    fun moving_cursor_before_s_in_an_jisn_keeps_whole_candidates_until_edit() {
        val c = InlinePreeditCursor()
        // 输入 an jisn，光标在末尾 7
        assertEquals(7, c.onInputPanelPreedit("an jisn", 7))
        assertFalse(c.hasDeferred())

        // 点输入框把光标移到 s 前（composing=[2, 9]，s 前是 7，相对偏移 5）
        val tap = c.evaluateHostSelection(
            composingStart = 2,
            composingEnd = 9,
            composingLen = 7,
            rawSelStart = 7,
            rawSelEnd = 7,
            rawCandStart = 2,
            rawCandEnd = 9,
            predictionMatched = false
        )
        assertEquals(SelectionAction.Park(5), tap.action)
        c.onCursorMoved(5)
        assertTrue(c.hasDeferred())
        assertEquals(5, c.currentDeferredOffset())

        // 引擎此时若因翻页/刷新再次推来相同的整串 preedit，不能把视觉光标拉回末尾
        assertEquals(5, c.onInputPanelPreedit("an jisn", 7))

        // 实际输入字母 a：此时才同步光标到 s 前（第 5 个码点）
        val plan = c.prepareEdit(EditKind.Insert, "an jisn", 7)
        assertEquals(EditDecision.SyncCaretThenEdit(5, caretAtEnd = false), plan)

        // 模拟引擎先移光标、再插字母 a（an jia sn，光标在 a 后 6），随后 caretToEnd 重算整串 an jiasn
        assertEquals(5, c.onInputPanelPreedit("an jisn", 5))
        assertEquals(6, c.onInputPanelPreedit("an jia sn", 6))
        val token = c.afterEditBeforeCaretEnd("an jia sn", 6)!!
        c.afterCaretEnd(token, "an jiasn", 8)

        // 主线程收到 caretToEnd 后的整串事件：整串候选已更新，视觉光标停在 a 后（偏移 6：an jia|sn）
        assertEquals(6, c.onInputPanelPreedit("an jiasn", 8))
        assertEquals(6, c.currentDeferredOffset())
    }

    @Test
    fun delete_s_then_type_a_in_an_jisn_rapidly_tracks_both_edits() {
        val c = InlinePreeditCursor()
        assertEquals(7, c.onInputPanelPreedit("an jisn", 7))

        // 空格滑移左移一格到 s 后（an jis|n，偏移 6）
        val move = c.move(Move.Left, composingStart = 0, composingEnd = 7, selStart = 7, selEnd = 7)
        assertEquals(MoveResult.MoveTo(target = 6, offset = 6), move)
        assertEquals(6, c.currentDeferredOffset())

        // 连续两个编辑任务（退格删 s + 打 a）在 Fcitx 线程连续执行，主线程稍后才消费全部 InputPanelEvent
        val plan1 = c.prepareEdit(EditKind.Backspace, "an jisn", 7)
        assertEquals(EditDecision.SyncCaretThenEdit(6, caretAtEnd = false), plan1)
        val token1 = c.afterEditBeforeCaretEnd("an ji n", 5)!!
        c.afterCaretEnd(token1, "an jin", 6)

        // 第二个任务立即读取到同步更新后的 fcitxDeferredCursor = 5（an ji|n）
        val plan2 = c.prepareEdit(EditKind.Insert, "an jin", 6)
        assertEquals(EditDecision.SyncCaretThenEdit(5, caretAtEnd = false), plan2)
        val token2 = c.afterEditBeforeCaretEnd("an jia n", 6)!!
        c.afterCaretEnd(token2, "an jian", 7)

        // 主线程按 FIFO 依次收到两次编辑产生的 6 条事件
        assertEquals(6, c.onInputPanelPreedit("an jisn", 6))
        assertEquals(5, c.onInputPanelPreedit("an ji n", 5))
        assertEquals(5, c.onInputPanelPreedit("an jin", 6))
        assertEquals(5, c.onInputPanelPreedit("an jin", 5))
        assertEquals(6, c.onInputPanelPreedit("an jia n", 6))
        assertEquals(6, c.onInputPanelPreedit("an jian", 7))
        assertEquals(6, c.currentDeferredOffset())
    }

    @Test
    fun arrow_and_touchpad_moves_clamp_at_boundaries_without_committing() {
        val c = InlinePreeditCursor()
        c.onInputPanelPreedit("an jisn", 7)

        // 在末尾再右移：安全停在末尾
        assertEquals(MoveResult.Clamp, c.move(Move.Right, 10, 17, 17, 17))
        assertEquals(MoveResult.Clamp, c.move(Move.End, 10, 17, 17, 17))
        // 触控板上下抖动（Stay）：安全拦截不跳出 composing
        assertEquals(MoveResult.Clamp, c.move(Move.Stay, 10, 17, 17, 17))

        // Home 移到开头（偏移 0）
        assertEquals(MoveResult.MoveTo(10, 0), c.move(Move.Home, 10, 17, 17, 17))
        assertTrue(c.isAtStart())
        // 在开头再左移：安全停在开头
        assertEquals(MoveResult.Clamp, c.move(Move.Left, 10, 17, 10, 10))
        // 在开头按退格：安全拦截，不删前面正文也不清空候选
        assertEquals(EditDecision.Swallow, c.prepareEdit(EditKind.Backspace, "an jisn", 7))

        // 移回末尾后延迟状态清零，前删在末尾安全拦截
        assertEquals(MoveResult.MoveTo(17, 7), c.move(Move.End, 10, 17, 10, 10))
        assertFalse(c.hasDeferred())
        assertTrue(c.isAtEnd())
        assertEquals(EditDecision.Swallow, c.prepareEdit(EditKind.ForwardDelete, "an jisn", 7))
    }

    @Test
    fun deleting_first_character_at_offset_one_keeps_cursor_at_start() {
        val c = InlinePreeditCursor()
        c.onInputPanelPreedit("an jisn", 7)
        c.onCursorMoved(1) // a|n jisn

        val plan = c.prepareEdit(EditKind.Backspace, "an jisn", 7)
        assertEquals(EditDecision.SyncCaretThenEdit(1, caretAtEnd = false), plan)
        val token = c.afterEditBeforeCaretEnd("n jisn", 0)!!
        c.afterCaretEnd(token, "n jisn", 6)

        assertEquals(0, c.onInputPanelPreedit("n jisn", 6))
        assertTrue(c.isAtStart())
        assertEquals(EditDecision.Swallow, c.prepareEdit(EditKind.Backspace, "n jisn", 6))
    }

    @Test
    fun host_dropped_composing_and_shifted_composing_are_handled_safely() {
        val c = InlinePreeditCursor()
        c.onInputPanelPreedit("an jisn", 7)

        // 宿主点选时丢掉 composing span（cand=-1,-1），但光标仍在 [2, 9] 内：要求校验文本后恢复并挂起光标
        val dropped = c.evaluateHostSelection(
            composingStart = 2,
            composingEnd = 9,
            composingLen = 7,
            rawSelStart = 7,
            rawSelEnd = 7,
            rawCandStart = -1,
            rawCandEnd = -1,
            predictionMatched = false
        )
        assertEquals(SelectionAction.RestoreComposingAndPark(5), dropped.action)

        // 宿主实际 composing 区间整体偏移到 [5, 12]（长度一致为 7），用户点在 10：先校准再挂起，不误判为点到外面
        val shifted = c.evaluateHostSelection(
            composingStart = 0,
            composingEnd = 7,
            composingLen = 7,
            rawSelStart = 10,
            rawSelEnd = 10,
            rawCandStart = 5,
            rawCandEnd = 12,
            predictionMatched = false
        )
        assertEquals(5, shifted.calibratedStart)
        assertEquals(12, shifted.calibratedEnd)
        assertEquals(SelectionAction.Park(5), shifted.action)

        // 预测命中但宿主丢掉 composing span：只恢复 composing
        val predictedDropped = c.evaluateHostSelection(
            composingStart = 5,
            composingEnd = 12,
            composingLen = 7,
            rawSelStart = 10,
            rawSelEnd = 10,
            rawCandStart = -1,
            rawCandEnd = -1,
            predictionMatched = true
        )
        assertEquals(SelectionAction.RestoreComposingOnly, predictedDropped.action)
    }

    @Test
    fun host_selection_ranges_and_invalid_offsets_are_safe() {
        val c = InlinePreeditCursor()
        c.onInputPanelPreedit("an jisn", 7)
        c.onCursorMoved(5)

        // 非法负数选区：忽略，保留状态
        val neg = c.evaluateHostSelection(2, 9, 7, -1, -1, -1, -1, false)
        assertEquals(SelectionAction.Ignore, neg.action)
        assertEquals(5, c.currentDeferredOffset())

        // 选区完全落在 composing 内部（包括反向选区 7..5）：不强行塌缩，不提交，仅清除点状延迟光标
        val insideRange = c.evaluateHostSelection(2, 9, 7, 7, 5, 2, 9, false)
        assertEquals(SelectionAction.Ignore, insideRange.action)
        assertNull(c.currentDeferredOffset())

        // 内部选区按左/右键安全折叠到选区左/右端
        assertEquals(MoveResult.MoveTo(5, 3), c.move(Move.Left, 2, 9, 7, 5))
        assertEquals(MoveResult.MoveTo(7, 5), c.move(Move.Right, 2, 9, 5, 7))

        // 选区跨出 composing 边界（[0, 5]）：安全结束 composing，不破坏宿主选区
        val crossing = c.evaluateHostSelection(2, 9, 7, 0, 5, -1, -1, false)
        assertEquals(SelectionAction.FinishComposing, crossing.action)

        // 选区完全在 composing 外部（[0, 1]）：安全结束 composing
        val outsideRange = c.evaluateHostSelection(2, 9, 7, 0, 1, -1, -1, false)
        assertEquals(SelectionAction.FinishComposing, outsideRange.action)

        // 点状光标移到 composing 外部（位置 1）：正常结束 composing
        val outsidePoint = c.evaluateHostSelection(2, 9, 7, 1, 1, 2, 9, false)
        assertEquals(SelectionAction.FinishComposing, outsidePoint.action)
    }

    @Test
    fun unicode_and_confirmed_prefix_map_codepoints_and_anchors() {
        val c = InlinePreeditCursor()
        // 带代理对 emoji 和已选汉字前缀
        val preedit = "😀按 jisn" // UTF-16: 😀(0..1) 按(2) ' '(3) j(4) i(5) s(6) n(7), length=8
        assertEquals(8, c.onInputPanelPreedit(preedit, 8))

        // 移到 s 前（UTF-16 偏移 6，对应 Unicode 码点 5）
        c.onCursorMoved(6)
        val plan = c.prepareEdit(EditKind.Insert, preedit, 8)
        assertEquals(EditDecision.SyncCaretThenEdit(5, caretAtEnd = false), plan)

        // 插字母 a 后重新分词
        val token = c.afterEditBeforeCaretEnd("😀按 jia sn", 7)!!
        c.afterCaretEnd(token, "😀按 jiasn", 9)
        assertEquals(7, c.onInputPanelPreedit("😀按 jiasn", 9))

        // 按字素跨过 emoji，不把代理对拆开
        c.onInputPanelPreedit("😀a", 3)
        assertEquals(MoveResult.MoveTo(2, 2), c.move(Move.Left, 0, 3, 3, 3))
        assertEquals(MoveResult.MoveTo(0, 0), c.move(Move.Left, 0, 3, 2, 2))
        assertEquals(MoveResult.MoveTo(2, 2), c.move(Move.Right, 0, 3, 0, 0))
    }

    @Test
    fun fallback_when_caret_to_end_is_not_supported_does_not_leak_anchor() {
        val c = InlinePreeditCursor()
        c.onInputPanelPreedit("an jisn", 7)
        c.onCursorMoved(5)

        val plan = c.prepareEdit(EditKind.Backspace, "an jisn", 7)
        assertEquals(EditDecision.SyncCaretThenEdit(5, caretAtEnd = false), plan)
        val token = c.afterEditBeforeCaretEnd("an j sn", 4)!!
        // 假设某些方案未接住 caretToEnd，光标未回到末尾
        c.afterCaretEnd(token, "an j sn", 4)

        // 锚点已被清理，后续正常打字不会错位
        assertEquals(6, c.onInputPanelPreedit("an jsn", 6))
        assertFalse(c.hasDeferred())
    }

    @Test
    fun inline_edit_text_classification() {
        assertTrue(InlinePreeditCursor.isInlineEditText("a"))
        assertTrue(InlinePreeditCursor.isInlineEditText("Z"))
        assertTrue(InlinePreeditCursor.isInlineEditText("'"))
        assertFalse(InlinePreeditCursor.isInlineEditText("1"))
        assertFalse(InlinePreeditCursor.isInlineEditText(","))
        assertFalse(InlinePreeditCursor.isInlineEditText(" "))
        assertFalse(InlinePreeditCursor.isInlineEditText("ab"))
    }

    @Test
    fun swipe_up_delete_clears_preedit_first_then_input_field() {
        // 正在打行内拼音：第一次只清拼音
        assertEquals(
            DeleteAllPolicy.Action.ClearPreeditOnly,
            DeleteAllPolicy.decide(preeditEmpty = false, hasComposing = true)
        )
        // 正在悬浮拼音栏打拼音（输入框无 composing）：第一次也只清拼音
        assertEquals(
            DeleteAllPolicy.Action.ClearPreeditOnly,
            DeleteAllPolicy.decide(preeditEmpty = false, hasComposing = false)
        )
        // 输入框仍有未落定组字（如手写）：第一次只清组字
        assertEquals(
            DeleteAllPolicy.Action.ClearPreeditOnly,
            DeleteAllPolicy.decide(preeditEmpty = true, hasComposing = true)
        )
        // 拼音已清完，第二次上滑删除才清空输入框
        assertEquals(
            DeleteAllPolicy.Action.ClearAllText,
            DeleteAllPolicy.decide(preeditEmpty = true, hasComposing = false)
        )
    }

    @Test
    fun standalone_panel_tap_keeps_whole_candidates_and_recomputes_on_edit() {
        val c = InlinePreeditCursor()
        // 独立拼音栏显示整串 an jisn，光标在末尾 7
        assertEquals(7, c.onInputPanelPreedit("an jisn", 7))
        assertTrue(c.hasText())
        assertTrue(c.isEngineAtEnd())
        assertEquals(7, c.visualCursorFor("an jisn"))
        assertNull(c.visualCursorFor("stale"))
        assertNull(c.visualCursorFor(""))

        // 点击独立拼音栏将光标停在 s 前（偏移 5），不通知引擎移动光标
        c.onCursorMoved(5)
        assertTrue(c.hasDeferred())
        assertEquals(5, c.visualCursorFor("an jisn"))

        // 引擎刷新相同整串（如翻页）时，独立拼音栏仍保持视觉光标在 5
        assertEquals(5, c.onInputPanelPreedit("an jisn", 7))
        assertEquals(5, c.visualCursorFor("an jisn"))

        // 点回末尾（偏移 7）时清掉延迟光标，不触发引擎重算
        c.onCursorMoved(7)
        assertFalse(c.hasDeferred())
        assertEquals(7, c.visualCursorFor("an jisn"))

        // 再次点到 s 前并输入 a，实际编辑时才同步光标并 caretToEnd 重算整串候选
        c.onCursorMoved(5)
        val plan = c.prepareEdit(EditKind.Insert, "an jisn", 7)
        assertEquals(EditDecision.SyncCaretThenEdit(5, caretAtEnd = false), plan)
        assertEquals(5, c.onInputPanelPreedit("an jisn", 5))
        assertEquals(6, c.onInputPanelPreedit("an jia sn", 6))
        val token = c.afterEditBeforeCaretEnd("an jia sn", 6)!!
        c.afterCaretEnd(token, "an jiasn", 8)
        assertEquals(6, c.onInputPanelPreedit("an jiasn", 8))
        assertEquals(6, c.visualCursorFor("an jiasn"))
        assertEquals("an jiasn", c.currentUiText())
    }

    @Test
    fun standalone_panel_move_without_host_composing_clamps_and_steps_graphemes() {
        val c = InlinePreeditCursor()
        // 空拼音时忽略方向移动
        assertEquals(MoveResult.Ignored, c.move(Move.Left))

        c.onInputPanelPreedit("😀an", 4)
        // 末尾右移/End/触控板上下（Stay）均安全钳位
        assertEquals(MoveResult.Clamp, c.move(Move.Right))
        assertEquals(MoveResult.Clamp, c.move(Move.End))
        assertEquals(MoveResult.Clamp, c.move(Move.Stay))

        // 左移一步步跨过 n、a、emoji 代理对
        assertEquals(MoveResult.MoveTo(3, 3), c.move(Move.Left))
        assertEquals(3, c.visualCursorFor("😀an"))
        assertEquals(MoveResult.MoveTo(2, 2), c.move(Move.Left))
        assertEquals(MoveResult.MoveTo(0, 0), c.move(Move.Left))
        assertTrue(c.isAtStart())
        assertEquals(MoveResult.Clamp, c.move(Move.Left))
        assertEquals(MoveResult.Clamp, c.move(Move.Home))
        assertEquals(EditDecision.Swallow, c.prepareEdit(EditKind.Backspace, "😀an", 4))

        // End 回到末尾并清掉延迟状态，前删被安全拦截
        assertEquals(MoveResult.MoveTo(4, 4), c.move(Move.End))
        assertFalse(c.hasDeferred())
        assertTrue(c.isAtEnd())
        assertEquals(EditDecision.Swallow, c.prepareEdit(EditKind.ForwardDelete, "😀an", 4))
    }

    @Test
    fun queued_clear_preserves_in_flight_edit_and_prevents_stale_repark() {
        val c = InlinePreeditCursor()
        c.onInputPanelPreedit("an jisn", 7)
        c.onCursorMoved(5)

        // 模拟：用户先输入 a（postInlineEdit 入队），紧接着按空格/取消（beginClearDeferred 先于队列执行）
        c.beginClearDeferred()
        assertNull(c.currentDeferredOffset())
        assertEquals(7, c.visualCursorFor("an jisn"))
        // Fcitx 侧延迟光标尚未被抢先清空，排在前面的 postInlineEdit 仍按 5 编辑
        assertTrue(c.hasDeferred())
        val plan = c.prepareEdit(EditKind.Insert, "an jisn", 7)
        assertEquals(EditDecision.SyncCaretThenEdit(5, caretAtEnd = false), plan)
        val token = c.afterEditBeforeCaretEnd("an jia sn", 6)!!
        c.afterCaretEnd(token, "an jiasn", 8)

        // 即使主线程在 finishClearDeferred 执行前就收到了 caretToEnd 事件，也不会把 UI 光标重新停回中间
        assertEquals(8, c.onInputPanelPreedit("an jiasn", 8))
        assertNull(c.currentDeferredOffset())

        // 队列执行到空格前的 finishClearDeferred：Fcitx 侧延迟光标与待清理计数全部归零
        c.finishClearDeferred()
        assertFalse(c.hasDeferred())

        // 后续在空拼音或新拼音上输入，直通不误同步
        assertEquals(EditDecision.PassThrough, c.prepareEdit(EditKind.Insert, "", -1))
    }

    @Test
    fun rapid_space_then_next_letter_does_not_leak_deferred_caret() {
        val c = InlinePreeditCursor()
        c.onInputPanelPreedit("an jisn", 7)
        c.onCursorMoved(5)

        // 按空格：UI 侧先清理，Fcitx 队列稍后执行 finishClearDeferred + sendKey(space)
        c.beginClearDeferred()
        assertTrue(c.hasDeferred())

        // 空格提交完后执行 finishClearDeferred，随后新的字母任务进入 prepareEdit
        c.finishClearDeferred()
        assertFalse(c.hasDeferred())
        assertEquals(EditDecision.PassThrough, c.prepareEdit(EditKind.Insert, "", -1))

        // 若空格只部分上屏（剩余 jisn），新的字母也直通末尾
        c.onInputPanelPreedit("jisn", 4)
        assertEquals(EditDecision.PassThrough, c.prepareEdit(EditKind.Insert, "jisn", 4))
    }

    @Test
    fun engine_in_middle_reports_not_at_end_until_caret_returns() {
        val c = InlinePreeditCursor()
        assertEquals(3, c.onInputPanelPreedit("an jisn", 3))
        assertFalse(c.isEngineAtEnd())
        assertEquals(3, c.visualCursorFor("an jisn"))

        assertEquals(7, c.onInputPanelPreedit("an jisn", 7))
        assertTrue(c.isEngineAtEnd())
        assertEquals(7, c.visualCursorFor("an jisn"))

        // 重置彻底清空文本、延迟与待清理计数
        c.onCursorMoved(2)
        c.beginClearDeferred()
        c.reset()
        assertFalse(c.hasText())
        assertFalse(c.hasDeferred())
        assertFalse(c.isEngineAtEnd())
        assertNull(c.visualCursorFor("an jisn"))
    }
}
