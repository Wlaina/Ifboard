/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.cursor

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.InputConnection

/**
 * 在编辑框里按方向移动光标。上下要靠应用自己换行，结果是异步回来的，所以排队一步一步走：
 * 上一步还没落定就发下一步，会拿旧位置去算，光标就跳回去了。
 */
class CursorMover(
    private val connection: () -> InputConnection?,
    private val position: () -> CursorRange,
    /** 知道光标会停在哪时先记下来，免得回报时被当成用户自己点了别处 */
    private val predict: (Int) -> Unit,
    private val sendKey: (Int) -> Unit,
    private val stopMonitor: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Int>()

    /** 正在等结果的那一步 */
    private class Step(val key: Int, val from: Int, val before: String, val after: String, val x: Float?)

    private var step: Step? = null
    private var landed = -1

    /** 光标的横坐标（应用肯告诉时才有） */
    private var markerX: Float? = null

    /** 已经顶到第一行 / 最后一行：同方向的不再发，免得光标来回闪 */
    private var blockedKey = 0

    private val settle = Runnable { finish() }

    private val stopWatching = Runnable { stopMonitor() }

    fun begin() {
        handler.removeCallbacks(stopWatching)
        markerX = null
        blockedKey = 0
        connection()?.requestCursorUpdates(
            InputConnection.CURSOR_UPDATE_IMMEDIATE or InputConnection.CURSOR_UPDATE_MONITOR
        )
    }

    fun end() {
        // 最后几步可能还在路上，晚一点再停止打听位置
        handler.removeCallbacks(stopWatching)
        handler.postDelayed(stopWatching, 400L)
    }

    fun reset() {
        handler.removeCallbacks(stopWatching)
        handler.removeCallbacks(settle)
        queue.clear()
        step = null
        markerX = null
        blockedKey = 0
    }

    fun move(key: Int) {
        if (step != null) {
            if (queue.size < 12) queue.add(key)
            return
        }
        run(key)
    }

    private fun run(key: Int) {
        val ic = connection() ?: return
        when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                blockedKey = 0
                val (start, end) = position()
                val target = when {
                    start != end -> if (key == KeyEvent.KEYCODE_DPAD_LEFT) start else end
                    key == KeyEvent.KEYCODE_DPAD_LEFT ->
                        start - (ic.getTextBeforeCursor(16, 0)?.let(CursorStep::left) ?: 1)
                    else -> end + (ic.getTextAfterCursor(16, 0)?.let(CursorStep::right) ?: 1)
                }
                if (target < 0 || (start == end && target == start)) return
                predict(target)
                ic.setSelection(target, target)
            }
            else -> {
                if (key == blockedKey) return
                val (start, end) = position()
                val before = ic.getTextBeforeCursor(LOOK, 0)?.toString()
                val after = ic.getTextAfterCursor(LOOK, 0)?.toString()
                // 已经在最前 / 最后时不再发方向键，否则焦点会跳到别的控件上
                if ((if (key == KeyEvent.KEYCODE_DPAD_UP) before else after)?.isEmpty() == true) return
                if (start == end && before != null && after != null) {
                    step = Step(key, start, before, after, markerX)
                    landed = -1
                    handler.postDelayed(settle, WAIT_MS)
                }
                sendKey(key)
            }
        }
    }

    fun onSelection(start: Int, end: Int) {
        val s = step ?: return
        if (start != end) return finish()
        landed = start
        handler.removeCallbacks(settle)
        // 横坐标要等应用重画以后才报，只有可能被甩到头时才需要等
        val edge = if (s.key == KeyEvent.KEYCODE_DPAD_UP) start == 0 else start == s.from + s.after.length
        if (edge && s.x != null) handler.postDelayed(settle, WAIT_X_MS) else finish()
    }

    fun onAnchor(info: CursorAnchorInfo) {
        val x = info.insertionMarkerHorizontal
        markerX = if (x.isNaN()) null else x
        val s = step ?: return
        if (landed >= 0 && s.x != null && info.selectionStart == landed) {
            handler.removeCallbacks(settle)
            finish()
        }
    }

    private fun finish() {
        handler.removeCallbacks(settle)
        val s = step ?: return
        step = null
        if (landed >= 0) {
            val x1 = if (s.x != null) markerX else null
            val thrown = if (s.key == KeyEvent.KEYCODE_DPAD_UP) {
                LineEdge.thrownToStart(s.before, landed == 0, s.x, x1)
            } else {
                LineEdge.thrownToEnd(s.before, s.after, landed == s.from + s.after.length, s.x, x1)
            }
            if (thrown) {
                blockedKey = s.key
                predict(s.from)
                connection()?.setSelection(s.from, s.from)
            } else {
                blockedKey = 0
            }
        }
        while (step == null) run(queue.removeFirstOrNull() ?: break)
    }

    companion object {
        /** 看光标前后多少字：够判断在不在第一行 / 最后一行就行 */
        private const val LOOK = 4000
        private const val WAIT_MS = 90L
        private const val WAIT_X_MS = 50L
    }
}
