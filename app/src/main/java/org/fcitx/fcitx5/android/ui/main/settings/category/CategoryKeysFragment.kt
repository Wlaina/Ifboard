/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「按键」分类页 —— 英文辅助、按键手势、滑行输入、键盘行为、触感音效与实体键盘快捷键。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryKeysFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryKeys>()

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard

        screen.addSection("英文与智能空格") {
            addManaged(
                kb,
                "auto_space_after_period",
                "gb_auto_correct",
                "gb_auto_capitalize",
                "gb_double_space_period"
            )
        }

        screen.addSection("按键与手势") {
            addManaged(
                kb,
                "show_lang_switch_key",
                "lang_switch_key_behavior",
                "space_swipe_move_cursor",
                "space_long_press_behavior",
                "swipe_symbol_behavior",
                "keyboard_long_press_delay",
                "expand_keypress_area",
                "glide_typing",
                "glide_typing_trail"
            )
        }

        screen.addSection("键盘行为") {
            addManaged(
                kb,
                "expand_toolbar_by_default",
                "toolbar_num_row_on_password",
                "inline_suggestions",
                "reset_keyboard_on_focus_change",
                "popup_on_key_press",
                "keep_keyboard_letters_uppercase",
                "floating_keyboard"
            )
        }

        screen.addSection("触感与音效") {
            addManaged(
                kb,
                "haptic_on_keypress",
                "haptic_on_keyup",
                "haptic_on_repeat",
                "button_vibration_press_milliseconds",
                "button_vibration_press_amplitude",
                "sound_on_keypress",
                "button_sound_volume"
            )
        }

        screen.addSection("实体键盘与快捷键") {
            addKeyedPreference(
                key = "ifb_keys_global_config",
                title = "全局选项与实体键盘快捷键",
                summary = "外接键盘的中英切换、翻页快捷键与默认输入状态"
            ) {
                navigateWithAnim(SettingsRoute.GlobalConfig)
            }
        }
    }
}
