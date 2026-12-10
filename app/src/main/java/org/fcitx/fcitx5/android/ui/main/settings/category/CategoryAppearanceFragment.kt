/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「外观」分类页 —— 主题皮肤预览库、深浅色主题、键盘尺寸边距、按键样式圆角与动效。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreference
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryAppearanceFragment : CategoryPreferenceFragment(
    ThemeManager.prefs,
    AppPrefs.getInstance().keyboard,
    AppPrefs.getInstance().advanced
) {

    private val args by lazyRoute<SettingsRoute.CategoryAppearance>()

    private val followSystemDayNightTheme = ThemeManager.prefs.followSystemDayNightTheme
    private var followSwitchPref: SwitchPreference? = null
    private var themeGalleryPref: Preference? = null
    private var resumed = false

    private val followListener = ManagedPreference.OnChangeListener<Boolean> { _, v ->
        if (!resumed) {
            followSwitchPref?.isChecked = v
        }
    }

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        followSystemDayNightTheme.registerOnChangeListener(followListener)
    }

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val themePrefs = ThemeManager.prefs
        val kb = AppPrefs.getInstance().keyboard
        val adv = AppPrefs.getInstance().advanced

        screen.addSection("主题与配色") {
            themeGalleryPref = addKeyedPreference(
                key = "ifb_look_theme_gallery",
                title = "键盘主题皮肤与实时预览",
                summary = currentThemeSummary()
            ) {
                navigateWithAnim(SettingsRoute.Theme)
            }
            addManaged(
                themePrefs,
                "follow_system_dark_mode",
                "light_mode_theme",
                "dark_mode_theme"
            )
            followSwitchPref = findPreference(followSystemDayNightTheme.key)
        }

        screen.addSection("键盘尺寸与边距") {
            addManaged(kb, "keyboard_height_percent")
            addManaged(adv, "keyboard_height_percent_base")
            addManaged(
                kb,
                "keyboard_side_padding",
                "keyboard_bottom_padding"
            )
        }

        screen.addSection("按键样式与圆角") {
            addManaged(
                themePrefs,
                "key_border",
                "key_border_stroke",
                "ifb_glass_effect",
                "key_horizontal_margin",
                "key_vertical_margin",
                "key_radius",
                "text_editing_button_radius",
                "clipboard_entry_radius",
                "punctuation_position",
                "navbar_background"
            )
        }

        screen.addSection("动效") {
            addManaged(themePrefs, "key_ripple_effect")
            addManaged(adv, "disable_animation")
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        themeGalleryPref?.summary = currentThemeSummary()
        followSwitchPref?.isChecked = followSystemDayNightTheme.getValue()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
    }

    override fun onDestroy() {
        followSystemDayNightTheme.unregisterOnChangeListener(followListener)
        super.onDestroy()
    }

    private fun currentThemeSummary(): String {
        val active = ThemeManager.activeTheme.name
        val mode = if (followSystemDayNightTheme.getValue()) "跟随系统深浅色" else "固定主题"
        return "当前：$active（$mode）· 点此浏览皮肤库或自定义背景皮肤"
    }
}
