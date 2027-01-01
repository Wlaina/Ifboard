// SPDX-License-Identifier: LGPL-2.1-or-later
package org.fcitx.fcitx5.android.input.keyboard

/** 当前未上屏段的原始数字。锁定只移动分界，不丢弃按键。 */
internal class T9Composition {
    companion object {
        fun digit(c: Char): Char =
            "22233344455566677778889999".getOrNull(c.lowercaseChar() - 'a') ?: '0'
    }

    private var digits = ""
    private var locked = 0
    private var afterDelete = false
    val pending get() = digits.substring(locked)

    fun clear() {
        digits = ""
        locked = 0
        afterDelete = false
    }

    fun append(digit: Char) {
        afterDelete = false
        digits += digit
    }

    fun lock(length: Int) {
        afterDelete = false
        locked = (locked + length).coerceAtMost(digits.length)
    }

    fun edit(lettersAfter: Int, remainder: Int) {
        afterDelete = false
        locked = maxOf(locked, digits.length - lettersAfter - remainder)
    }

    /** 非空返回值是要替换回引擎的完整数字串，不能再发送退格。 */
    fun backspace(): String? {
        if (locked > 0) {
            locked = 0
            afterDelete = false
            return digits
        }
        digits = digits.dropLast(1)
        afterDelete = true
        return null
    }

    /** 部分选词后只处理尾部拼音，不把已选汉字或应用输入框内容还原成数字。 */
    fun syncPreedit(text: String): Boolean {
        if (text.isEmpty()) return false
        val tail = text.takeLastWhile { it in 'a'..'z' || it in '2'..'9' || it == ' ' || it == '\'' }
        val partial = tail.length != text.length
        if (!partial && !afterDelete) return false
        val raw = buildString {
            for (c in tail) when (c) {
                in '2'..'9' -> append(c)
                in 'a'..'z' -> append(digit(c))
            }
        }
        val before = pending
        // 显示的拼音可能经过纠错，能复用按键记录时优先用原码。
        val keep = digits.endsWith(raw)
        locked = if (keep) (locked - (digits.length - raw.length)).coerceAtLeast(0) else 0
        digits = raw
        afterDelete = false
        return before != pending
    }
}
