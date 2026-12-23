/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.status

/**
 * Rime 方案里的开关（简繁、全半角、中英标点……）。引擎只给一串「当前 → 另一个」的字，没有图标，
 * 名字里还带着方案名。这里把它变成看得懂的名字和一眼能看出状态的字。
 */
object RimeSwitch {

    /** @param glyph 当图标用的字，显示现在的状态 */
    data class Look(val name: String, val label: String, val glyph: String, val active: Boolean)

    private const val PREFIX = "fcitx-rime-"

    fun isRime(action: String) = action.startsWith(PREFIX)

    /**
     * 每个方案的同一个开关名字都不一样（fcitx-rime-t9-full_shape、fcitx-rime-rime_ice-full_shape）。
     * 只留开关本身，换了方案，放在菜单栏里的按钮才不会消失
     */
    fun stableName(action: String) = if (isRime(action)) "rime-" + action.substringAfterLast('-') else action

    /** @return null 表示不是认得的开关，照引擎给的字显示 */
    fun lookOf(action: String, shortText: String): Look? {
        if (!isRime(action)) return null
        val now = shortText.substringBefore(" → ").trim()
        fun two(name: String, on: Boolean, yes: String, no: String, glyph: String) =
            Look(name, if (now.isNotEmpty()) "$name · ${if (on) yes else no}" else name, glyph, on && now.isNotEmpty())
        return when (action.substringAfterLast('-')) {
            "ascii_mode" -> now.any { it in "AＡ英" }.let { two("中英文", it, "英文", "中文", if (it) "英" else "中") }
            "ascii_punct" -> now.any { it in "$.．英" }.let { two("标点", it, "英文", "中文", if (it) ",." else "，。") }
            "full_shape" -> ('全' in now).let { two("全半角", it, "全角", "半角", if (it) "全" else "半") }
            "traditionalization", "traditional", "zh_trad" ->
                now.any { it in "繁漢傳" }.let { two("简繁", it, "繁体", "简体", if (it) "繁" else "简") }
            "simplification", "zh_simp" ->
                now.any { it in "简汉" }.let { two("简繁", !it, "繁体", "简体", if (it) "简" else "繁") }
            // 一组里选一个的字形开关，引擎给的就是现在用的那种（注音、朙月等官方方案）
            "zh_hant", "zh_hans", "zh_cn", "zh_tw", "zh_hant_hk", "zh_hant_tw" ->
                Look("简繁", if (now.isEmpty()) "简繁" else "简繁 · $now", StatusAreaEntry.firstGlyph(now.ifEmpty { "繁" }), false)
            "emoji", "emoji_suggestion" ->
                // 雾凇词库用骷髅头表示关
                (now.none { it in "关无" } && "\uD83D\uDC80" !in now).let { two("表情候选", it, "开", "关", "表") }
            "search_single_char" -> ('单' in now).let { two("单字优先", it, "开", "关", "单") }
            "im" -> Look("输入方案", now.ifEmpty { "输入方案" }, StatusAreaEntry.firstGlyph(now.ifEmpty { "方" }), false)
            else -> null
        }
    }
}
