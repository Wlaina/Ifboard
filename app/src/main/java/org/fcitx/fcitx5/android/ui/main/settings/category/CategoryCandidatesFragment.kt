/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「候选」分类页 —— 虚拟键盘候选栏、实体键盘悬浮候选窗与表情符号。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute

class CategoryCandidatesFragment : CategoryPreferenceFragment(
    AppPrefs.getInstance().keyboard,
    AppPrefs.getInstance().symbols
) {

    private val args by lazyRoute<SettingsRoute.CategoryCandidates>()

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val prefs = AppPrefs.getInstance()

        screen.addSection("候选栏") {
            addManaged(
                prefs.keyboard,
                "horizontal_candidate_style",
                "ifb_candidate_show_pinyin",
                "ifb_preedit_inline",
                "expanded_candidate_style",
                "expanded_candidate_grid_span_count_portrait"
            )
        }

        // 和「滑行与手势」里的是同一份设置：找候选栏怎么用的人会先来这页
        screen.addSection("候选栏手势") {
            addManaged(prefs.keyboard, "ifb_candidate_bar_scroll", "ifb_candidate_pull", "ifb_candidate_slide")
        }

        screen.addSection("表情与符号") {
            addManaged(
                prefs.symbols,
                "default_emoji_skin_tone",
                "hide_unsupported_emojis"
            )
        }
    }
}
