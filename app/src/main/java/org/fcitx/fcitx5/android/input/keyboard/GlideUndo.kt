/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 滑行后的第一下退格删掉整个滑出来的词，不用一个字母一个字母地删。
 *
 * 只记最近一次滑行，按了别的键就作废。退格时再核对一遍现状（还没上屏的编码、光标前的字），
 * 对不上就当普通退格，绝不多删。只在主线程调用。
 */
package org.fcitx.fcitx5.android.input.keyboard

object GlideUndo {
    class Last(val text: String, val english: Boolean)

    private var last: Last? = null

    fun glidedCode(code: String) {
        last = Last(code, false)
    }

    fun glidedWord(word: String) {
        last = Last(word, true)
    }

    fun clear() {
        last = null
    }

    fun take(): Last? = last.also { last = null }

    /** 正在打的编码 [composing] 末尾就是滑出来的 [code] 时，要按几下退格才能删掉它；对不上返回 0 */
    fun keysToErase(code: String, vararg composing: String): Int {
        if (code.length < 2) return 0
        return if (composing.any { p -> p.filter { it in 'a'..'z' }.endsWith(code) }) code.length else 0
    }
}
