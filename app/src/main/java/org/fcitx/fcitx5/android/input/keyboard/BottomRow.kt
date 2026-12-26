/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 底排怎么摆 —— 「?123」拆不拆成「符」和「123」，地球键放在空格左边还是句号右边。
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.data.prefs.AppPrefs

object BottomRow {

    /** 按下「符」一定去符号页，不管上次停在九宫格数字 */
    const val Symbols = "Symbols"

    data class Options(val split: Boolean = false, val langRight: Boolean = false)

    fun current() = with(AppPrefs.getInstance().keyboard) {
        Options(splitSymbolKey.getValue(), langKeyRight.getValue() && showLangSwitchKey.getValue())
    }

    /** 只动有「?123」的那一排，别的排原样 */
    fun apply(rows: List<List<KeyDef>>, o: Options): List<List<KeyDef>> {
        if (o == Options()) return rows
        return rows.map { row -> if (row.any(::isSymbolSwitch)) arrange(row, o) else row }
    }

    private fun isSymbolSwitch(d: KeyDef) = d is LayoutSwitchKey && d.to == GboardSymbolKeyboard.Page1Name

    private fun arrange(row: List<KeyDef>, o: Options): List<KeyDef> {
        val out = ArrayList<KeyDef>(row.size + 1)
        // 多出来的一个键，从原来的「?123」和回车上匀出宽度，空格才不会太窄
        val five = row.lastOrNull() is ReturnKey
        for (d in row) when {
            !o.split || d.appearance.frame != null -> out += d
            isSymbolSwitch(d) -> {
                out += LayoutSwitchKey("符", Symbols, if (five) 0.12f else 0.13f)
                out += LayoutSwitchKey("123", NumberKeyboard.Name, if (five) 0.11f else 0.13f)
            }
            five && d is ReturnKey && d.appearance.percentWidth > 0.13f -> out += ReturnKey(0.13f)
            else -> out += d
        }
        if (o.langRight) {
            val lang = out.indexOfFirst { it is LanguageKey }
            if (lang >= 0) {
                val key = out.removeAt(lang)
                // 回车在这一排就放在它左边；九键的回车在上面一排，放到最后
                val at = out.indexOfLast { it is ReturnKey }
                out.add(if (at >= 0) at else out.size, key)
            }
        }
        return out
    }
}
