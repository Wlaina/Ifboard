/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「平板」分类页 —— 只在平板上出现：双指移动光标、左右分体键盘，以及和它们冲突的滑行输入。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute

class CategoryTabletFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryTablet>()

    override val canTryKeyboard get() = true

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        screen.addSection("双指手势") {
            addManaged(kb, "ifb_tablet_cursor_pad", "ifb_tablet_split_gesture", "ifb_two_finger_sensitivity")
        }
        screen.addSection("分体键盘") {
            addManaged(kb, "ifb_tablet_split", "ifb_tablet_split_gap", "ifb_split_twins")
        }
        screen.addSection("数字区") {
            addManaged(kb, "ifb_side_pad", "ifb_side_pad_width", "ifb_side_pad_order")
        }
        screen.addSection("滑行输入") {
            addManaged(kb, "glide_typing", "ifb_glide_floating", "glide_sensitivity")
        }
    }
}
