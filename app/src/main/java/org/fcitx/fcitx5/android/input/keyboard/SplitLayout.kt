/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 分体键盘从哪个键开始算右半边。
 */
package org.fcitx.fcitx5.android.input.keyboard

internal object SplitLayout {
    /**
     * 分开后右半边开头重复哪个字母：一排字母是奇数个时，正中间那个两边都放（G、V），
     * 左右手谁去按都不用跨过去。[letters] 是这一排每个键的字母，不是字母的为 null
     * @return 这个键的位置；-1 表示不用重复
     */
    fun twinIndex(letters: List<Char?>): Int {
        val at = letters.indices.filter { letters[it] != null }
        return if (at.size < 5 || at.size % 2 == 0 || at.last() - at.first() != at.size - 1) -1 else at[at.size / 2]
    }

    /** 多放一个字母后各键的宽度：字母和别的排对齐，两头的功能键（大写、退格）让出地方 */
    fun twinWidths(widths: FloatArray, letters: List<Char?>, twin: Int): FloatArray {
        val out = widths.toMutableList().apply { add(twin + 1, widths[twin]) }
        val over = out.sum() - 1f
        val sides = letters.indices.filter { letters[it] == null }
        if (over > 0f && sides.isNotEmpty()) sides.forEach { i ->
            val j = if (i > twin) i + 1 else i
            out[j] = out[j] - over / sides.size
        }
        return out.toFloatArray()
    }

    /**
     * @param widths 一行里每个键占键盘宽度的比例；0 表示「剩下的都归它」（空格）
     * @return 右半边第一个键的位置；-1 表示这一行不用留空（空格会自己把中间填满）
     */
    fun splitIndex(widths: FloatArray): Int {
        if (widths.size < 2) return -1
        val sum = widths.sum()
        var x = if (widths.any { it == 0f }) 0f else (1f - sum) / 2f
        for (i in widths.indices) {
            if (widths[i] == 0f) return -1
            // 偶数个键正好从中间分；奇数个时中间那个键归左边（T G B 在左，Y H N 在右）
            if (i > 0 && x >= 0.5f - 1e-3f) return i
            x += widths[i]
        }
        return -1
    }
}
