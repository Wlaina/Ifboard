/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「菜单栏与面板」分类页
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryToolbarFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryToolbar>()

    override val canTryKeyboard get() = true

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        screen.addSection("菜单栏") {
            addKeyedPreference(
                key = "ifb_quick_actions",
                title = "菜单栏与磁贴",
                summary = "调整按钮顺序和可见性"
            ) {
                navigateWithAnim(SettingsRoute.QuickActions)
            }
            addManaged(kb, "ifb_toolbar_end_button", "expand_toolbar_by_default")
        }
        screen.addSection("面板") {
            addManaged(kb, "ifb_panel_back_right", "ifb_remember_number_pad", "reset_keyboard_on_focus_change")
        }
        screen.addSection("键盘形态") {
            addManaged(kb, "floating_keyboard", "ifb_floating_opacity", "ifb_landscape_floating", "ifb_landscape_floating_remember")
        }
    }
}
