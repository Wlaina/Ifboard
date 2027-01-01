/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「按键与纠错」分类页 —— 点偏了怎么猜、按住多久算长按、键帽写什么
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryKeysFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryKeys>()

    override val canTryKeyboard get() = true

    private val split = AppPrefs.getInstance().keyboard.splitSymbolKey

    /** 形状只有分成两个键才用得上：开关打开才出现，关掉就收起来，选过的留着 */
    private val splitListener = ManagedPreference.OnChangeListener<Boolean> { _, on ->
        findPreference<Preference>(SHAPE)?.isVisible = on
    }

    /** 搜索能搜到形状；它收着的时候，带人去看让它出现的那个开关 */
    override fun highlightTargetKey(): String? = args.highlightKey.let {
        if (it == SHAPE && !split.getValue()) split.key else it
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        split.registerOnChangeListener(splitListener)
    }

    override fun onDestroy() {
        split.unregisterOnChangeListener(splitListener)
        super.onDestroy()
    }

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        screen.addSection("防误触") {
            addManaged(kb, "ifb_smart_target", "ifb_touch_model", "expand_keypress_area")
        }
        screen.addSection("按键") {
            addKeyedPreference(
                key = "ifb_keys_long_press", titleRes = R.string.ifb_route_long_press,
                summary = "设置弹窗内容与自定义符号"
            ) { navigateWithAnim(SettingsRoute.LongPress) }
            addManaged(
                kb,
                "keyboard_long_press_delay",
                "ifb_letters_case",
                "ifb_caps_separator",
                "ifb_caps_temp_english",
                "ifb_multi_letter_pinyin_strip"
            )
        }
        screen.addSection("最下面一排") {
            addKeyedPreference(
                key = "ifb_keys_bottom_row", titleRes = R.string.ifb_route_bottom_row,
                summary = "调整顺序与键宽"
            ) { navigateWithAnim(SettingsRoute.BottomRow) }
            addManaged(kb, "ifb_split_symbol_key", SHAPE, "ifb_symbol_page_picker", "ifb_return_long_press")
            findPreference<Preference>(SHAPE)?.isVisible = split.getValue()
        }
    }

    private companion object {
        const val SHAPE = "ifb_split_key_shape"
    }
}
