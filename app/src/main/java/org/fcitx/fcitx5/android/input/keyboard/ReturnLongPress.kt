/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum

/** 长按回车松手就做的那件事；另一件在旁边，滑过去选 */
enum class ReturnLongPress(override val stringRes: Int) : ManagedPreferenceEnum {
    Newline(R.string.ifb_return_newline),
    Floating(R.string.ifb_return_floating);

    fun menu(): KeyDef.Popup.Menu {
        val newline = KeyDef.Popup.Menu.Item("换行", R.drawable.ic_baseline_keyboard_return_24, KeyAction.NewlineAction)
        val floating = KeyDef.Popup.Menu.Item(
            "悬浮键盘", R.drawable.ic_gb_floating_keyboard, KeyAction.FloatingKeyboardToggleAction
        )
        return KeyDef.Popup.Menu(if (this == Newline) arrayOf(newline, floating) else arrayOf(floating, newline))
    }
}
