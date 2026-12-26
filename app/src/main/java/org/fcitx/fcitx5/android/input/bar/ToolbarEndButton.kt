/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.bar

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum

/** 菜单栏最右边放什么 */
enum class ToolbarEndButton(override val stringRes: Int) : ManagedPreferenceEnum {
    Voice(R.string.ifb_toolbar_end_voice),
    HideKeyboard(R.string.ifb_toolbar_end_hide)
}
