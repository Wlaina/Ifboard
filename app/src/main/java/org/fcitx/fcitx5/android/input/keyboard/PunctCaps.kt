/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.graphics.Rect
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.input.status.PunctSwitch

/** 逗号、句号键上写的，就是按下去真正打出来的：中文「，。」，英文「, .」 */
object PunctCaps {

    fun chinese(ime: InputMethodEntry) =
        ime.uniqueName == "rime" && LangGlyph.stateOf(ime) == true && !PunctSwitch.english

    fun of(p: String, chinese: Boolean) = if (!chinese) p else when (p) {
        "," -> "，"
        "." -> "。"
        else -> p
    }

    private val ink = Rect()

    /** 全角标点的墨迹偏在格子左下角，按墨迹居中，看着才不歪 */
    fun show(key: TextKeyView, text: String) {
        val v = key.mainText
        v.text = text
        val wide = text == "，" || text == "。"
        v.translationX = if (!wide) 0f else {
            v.paint.getTextBounds(text, 0, 1, ink)
            v.paint.measureText(text) / 2f - ink.exactCenterX()
        }
    }
}
