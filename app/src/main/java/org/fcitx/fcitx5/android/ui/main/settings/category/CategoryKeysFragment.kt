/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「按键与纠错」分类页 —— 点偏了怎么猜、按住多久算长按、键帽写什么
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute

class CategoryKeysFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryKeys>()

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        screen.addSection("防误触") {
            addManaged(kb, "ifb_smart_target", "ifb_touch_model", "expand_keypress_area")
        }
        screen.addSection("按键") {
            addManaged(kb, "keyboard_long_press_delay", "keep_keyboard_letters_uppercase", "ifb_caps_separator")
        }
        screen.addSection("最下面一排") {
            addManaged(kb, "ifb_split_symbol_key", "ifb_return_long_press")
        }
    }
}
