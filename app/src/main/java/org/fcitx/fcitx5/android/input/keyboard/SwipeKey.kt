/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard


/**
 * 字母以外能指定滑动动作的键。[code] 用大写字母存，和字母键的小写分开；旧版本不认识，会跳过。
 * @param up 能不能往上滑：按住「?123」往上滑是去选符号的
 */
enum class SwipeKey(val code: Char, val label: String, val up: Boolean = true, val upNote: String? = null) {
    Symbols('N', "?123 键（符号键）", up = false),
    Numbers('D', "123 键（数字键）", up = false),
    Comma('C', "逗号键"),
    Period('P', "句号键"),
    Language('L', "地球键（中英键）"),
    Space('W', "空格键"),
    Return('E', "回车键"),
    Backspace('B', "删除键", upNote = "先清除未上屏内容，再次上滑清空输入框"),
    Caps('S', "大写键");

    companion object {
        fun ofCode(c: Char) = entries.firstOrNull { it.code == c }

        /** 这些键一按下就换了键盘，滑动在 KeyboardWindow 里处理 */
        fun ofLayout(target: String) = when (target) {
            GboardSymbolKeyboard.Page1Name, BottomRow.Symbols -> Symbols
            NumberKeyboard.Name -> Numbers
            else -> null
        }

        fun of(def: KeyDef): SwipeKey? = when (def) {
            is CommaKey -> Comma
            is LanguageKey -> Language
            is SpaceKey, is MiniSpaceKey -> Space
            is ReturnKey -> Return
            is BackspaceKey -> Backspace
            is CapsKey -> Caps
            is SymbolKey -> if (def.symbol == ".") Period else null
            is NumPadKey -> when (def.sym) {
                0xffac -> Comma
                0xffae -> Period
                else -> null
            }
            else -> null
        }
    }
}
