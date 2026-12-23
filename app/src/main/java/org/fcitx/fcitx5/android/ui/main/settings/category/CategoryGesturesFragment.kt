/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「滑行与手势」分类页 —— 滑行输入、空格键和字母键上的滑动
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryGesturesFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryGestures>()

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        screen.addSection("滑行输入") {
            addManaged(kb, "glide_typing", "glide_sensitivity", "glide_typing_trail")
        }
        screen.addSection("候选词") {
            addManaged(kb, "ifb_candidate_slide")
        }
        screen.addSection("空格键") {
            addManaged(kb, "space_long_press_behavior", "space_swipe_move_cursor")
        }
        screen.addSection("字母键") {
            // 「往哪边滑」和「每个键滑出什么」在同一页里调
            addKeyedPreference(
                key = "ifb_keys_swipe_actions",
                title = "字母键上滑 / 下滑",
                summary = "滑出符号，或改成复制、粘贴、自己的文字"
            ) {
                navigateWithAnim(SettingsRoute.KeySwipe)
            }
        }
    }
}
