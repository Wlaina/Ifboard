/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写：把笔迹变成输入框里的字。手写面板和手写笔直接写共用。
 *
 * 每写一笔就认一次，候选跟着变；停笔一会儿，第一个候选以「组字」（带下划线）放进输入框，笔迹淡掉。
 * 这时点别的候选会替换它，再落笔、按键就定下来。
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingEngine
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingPrefs
import org.fcitx.fcitx5.android.ifboard.handwriting.Ink
import org.fcitx.fcitx5.android.ifboard.handwriting.InkText
import org.fcitx.fcitx5.android.ifboard.handwriting.Stroke
import org.fcitx.fcitx5.android.input.FcitxInputMethodService

class InkWriter(
    private val service: FcitxInputMethodService,
    private val scope: CoroutineScope,
    private val view: InkView,
    private val minHeight: () -> Float,
    private val onCandidates: (List<String>) -> Unit
) {
    private var reading: Job? = null
    private var timer: Job? = null
    private var candidates: List<String> = emptyList()

    /** 已经放进输入框、还可以换的那段；没有就是 null */
    private var placed: String? = null
    private var prefix = ""

    /** 上一段定下来的字，用来决定英文之间要不要空格、标点用中文还是英文 */
    private var last = ""

    /** 停笔时只有一笔：先看是不是笔势，是就做完返回 true */
    var onSingle: (suspend (Stroke) -> Boolean)? = null

    /** 一段写完以后，认没认出字都算 */
    var onPlaced: (() -> Unit)? = null

    val busy get() = !view.isEmpty || placed != null

    /** 写到一半，或者刚停笔一两秒 */
    val writing get() = !view.isEmpty || SystemClock.uptimeMillis() - lastInk < 1500
    private var lastInk = 0L

    fun penDown() {
        timer?.cancel()
        settle()
    }

    /** 又写完一笔，或者撤掉了一笔 */
    fun inkChanged() {
        timer?.cancel()
        reading?.cancel()
        val ink = view.ink
        if (ink.isEmpty()) return show(emptyList())
        reading = scope.launch {
            val before = last.lastOrNull()
            val found = if (ink.size == 1 && Ink.isDash(ink[0])) InkText.dash(before ?: service.charBeforeCursor())
            else HandwritingEngine.recognize(ink, minHeight()).map { InkText.polish(it, before) }.distinct()
            show(found)
        }
        timer = scope.launch {
            delay(HandwritingPrefs.pause)
            place()
        }
    }

    /** 笔被收走，之前写的还在：接着等 */
    fun penCancel() {
        if (!view.isEmpty) inkChanged()
    }

    private fun show(list: List<String>) {
        candidates = list
        onCandidates(list)
    }

    private suspend fun place() {
        reading?.join()
        if (view.writing || view.ink.isEmpty()) return
        val only = view.ink.singleOrNull()
        if (only != null && onSingle?.invoke(only) == true) {
            if (view.ink.firstOrNull() === only) view.clear(fade = true)
            last = ""
            show(emptyList())
            return
        }
        // 问输入框的时候又落笔了
        if (view.writing || view.ink.isEmpty()) return
        val text = candidates.firstOrNull()
        view.clear(fade = true)
        if (text != null) put(text)
        onPlaced?.invoke()
    }

    private fun put(text: String) {
        lastInk = SystemClock.uptimeMillis()
        prefix = if (HandwritingPrefs.autoSpace && InkText.needsSpace(last, text) && service.charBeforeCursor() == last.lastOrNull()) " " else ""
        placed = text
        service.placeInk(prefix + text)
    }

    /** 选了第 [i] 个候选 */
    fun pick(i: Int) {
        val text = candidates.getOrNull(i) ?: return
        timer?.cancel()
        reading?.cancel()
        if (placed == null) {
            view.clear(fade = true)
            put(text)
        } else if (!service.replaceInk(prefix + text)) {
            // 光标已经被点到别处，那段早定下来了
            placed = null
            show(emptyList())
            return
        }
        placed = text
        settle()
    }

    /** 把放进输入框的那段定下来 */
    fun settle() {
        val text = placed ?: return
        service.settleInk(prefix + text)
        last = text
        placed = null
        show(emptyList())
    }

    /** 先把写了一半的认完、定下来，再做 [then]（空格、标点、回车） */
    fun finish(then: () -> Unit) {
        timer?.cancel()
        if (view.ink.isEmpty()) {
            settle()
            last = ""
            return then()
        }
        scope.launch {
            place()
            settle()
            last = ""
            then()
        }
    }

    /** 退格：有笔迹就撤一笔；否则定下来，返回 false 让调用的人去删一个字 */
    fun backspace(): Boolean {
        if (view.undo()) {
            inkChanged()
            return true
        }
        settle()
        last = ""
        return false
    }

    /** 应用重启了输入，或换了输入框：放进去的那段不归我们管了。写到一半的笔迹留着 */
    fun editorChanged() {
        placed = null
        last = ""
        if (view.isEmpty) show(emptyList())
    }

    /** 换了输入框或关掉手写：什么都不再改 */
    fun reset() {
        timer?.cancel()
        reading?.cancel()
        view.clear(fade = false)
        placed = null
        last = ""
        show(emptyList())
    }
}
