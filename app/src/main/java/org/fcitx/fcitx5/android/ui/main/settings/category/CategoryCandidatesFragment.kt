/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「候选」分类页 —— 虚拟键盘候选栏、邻键纠错、模糊音入口、实体键盘悬浮候选窗与表情符号。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryCandidatesFragment : CategoryPreferenceFragment(
    AppPrefs.getInstance().keyboard,
    AppPrefs.getInstance().candidates,
    AppPrefs.getInstance().symbols
) {

    private val args by lazyRoute<SettingsRoute.CategoryCandidates>()

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val prefs = AppPrefs.getInstance()

        screen.addSection("虚拟键盘候选栏") {
            addManaged(
                prefs.keyboard,
                "horizontal_candidate_style",
                "expanded_candidate_style",
                "expanded_candidate_grid_span_count_portrait"
            )
        }

        screen.addSection("纠错与模糊音") {
            addManaged(prefs.keyboard, "ifb_touch_model")
            addKeyedPreference(
                key = "ifb_cand_rime_fuzzy",
                title = "模糊音与 Rime 方案配置",
                summary = "前往输入法列表查看或配置中文 Rime 方案；模糊音规则由 Rime 用户配置控制，同步后与电脑端保持一致"
            ) {
                navigateWithAnim(SettingsRoute.InputMethodList)
            }
        }

        screen.addSection("实体键盘悬浮候选窗") {
            addAllManaged(prefs.candidates)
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
