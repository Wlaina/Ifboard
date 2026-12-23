/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「按键样式」分类页 —— 形状、边框、间距和角标
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute

class CategoryKeyStyleFragment : CategoryPreferenceFragment(ThemeManager.prefs) {

    private val args by lazyRoute<SettingsRoute.CategoryKeyStyle>()

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val theme = ThemeManager.prefs
        screen.addSection("形状") {
            addManaged(theme, "ifb_letter_key_shape", "ifb_grid_key_shape", "key_radius", "ifb_key_pill_shape")
        }
        screen.addSection("边框与间距") {
            addManaged(theme, "key_border", "key_border_stroke", "key_horizontal_margin", "key_vertical_margin")
        }
        screen.addSection("按键上的字") {
            addManaged(theme, "ifb_key_text_scale", "ifb_key_font")
        }
        screen.addSection("角标与效果") {
            addManaged(theme, "punctuation_position", "key_ripple_effect")
        }
        screen.addSection("面板圆角") {
            addManaged(theme, "text_editing_button_radius", "clipboard_entry_radius")
        }
    }
}
