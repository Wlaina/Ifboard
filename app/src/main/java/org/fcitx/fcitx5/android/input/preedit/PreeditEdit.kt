/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard：点拼音栏改前面的拼音。键盘发一段没人用的键值给引擎，由 ifb_caret.lua 接住。
 */
package org.fcitx.fcitx5.android.input.preedit

import org.fcitx.fcitx5.android.core.KeySym

object PreeditEdit {
    private const val BASE = 0x0F000000

    private const val CARET = 0
    private const val CARET_END = 1
    private const val TYPE = 2
    private const val REPLACE_AT = 3
    private const val REPLACE_TAIL = 4
    private const val PIN_AT = 5
    private const val PIN_TAIL = 6

    private fun op(op: Int, arg: Int = 0) = KeySym(BASE + (op shl 16) + arg.coerceIn(0, 0xFFFF))

    /** 是否属于 Ifboard 拼音编辑扩展键值（ifb_caret.lua） */
    fun isEditOp(sym: KeySym): Boolean = sym.sym in BASE until (BASE + (7 shl 16))

    /** 光标放到拼音栏第 [offset] 个字符处 */
    fun caret(offset: Int) = op(CARET, offset)

    fun caretToEnd() = op(CARET_END)

    /** 拼音栏第 [offset] 个字符所在的音节换成 [text] */
    fun replaceAt(offset: Int, text: String): List<KeySym> = text.map { op(TYPE, it.code) } + op(REPLACE_AT, offset)

    /** 末尾 [count] 个字母换成 [text] */
    fun replaceTail(count: Int, text: String): List<KeySym> = text.map { op(TYPE, it.code) } + op(REPLACE_TAIL, count)

    /** 14/18 键：拼音栏第 [offset] 个字符所在的音节换成代表码 [text]，并把开头锁定为精确拼音 [syllable] */
    fun pinAt(offset: Int, text: String, syllable: String): List<KeySym> =
        "$text|$syllable".map { op(TYPE, it.code) } + op(PIN_AT, offset)

    /** 14/18 键：末尾 [count] 个代表字母换成 [text]，并把开头锁定为精确拼音 [syllable] */
    fun pinTail(count: Int, text: String, syllable: String): List<KeySym> =
        "$text|$syllable".map { op(TYPE, it.code) } + op(PIN_TAIL, count)

    /** 拼音栏里的一个音节：[start, end) 是在 [text] 里的位置 */
    data class Syllable(val text: String, val start: Int, val end: Int, /** 后面还有几个字母 */ val lettersAfter: Int)

    private fun Char.isDelimiter() = this == ' ' || this == '\''

    /** 第 [offset] 个字符落在哪个音节里；前面已经选好的字、数字编码不算 */
    fun syllableAt(preedit: String, offset: Int): Syllable? {
        if (preedit.isEmpty()) return null
        var a = offset.coerceIn(0, preedit.length)
        var b = a
        while (a > 0 && !preedit[a - 1].isDelimiter()) a--
        while (b < preedit.length && !preedit[b].isDelimiter()) b++
        val text = preedit.substring(a, b)
        if (text.isEmpty() || !text.all { it in 'a'..'z' }) return null
        return Syllable(text, a, b, preedit.substring(b).count { !it.isDelimiter() })
    }
}
