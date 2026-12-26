/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「输入方案与语言」分类页 —— 中文方案、添加语言和键盘、英文辅助，以及怎么切换
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.RimeSchemas
import org.fcitx.fcitx5.android.input.keyboard.KeyboardCatalog
import org.fcitx.fcitx5.android.input.status.PunctSwitch
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryLanguagesFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryLanguages>()
    private val viewModel: MainViewModel by activityViewModels()

    private var schemaPref: Preference? = null
    private var storePref: Preference? = null
    private var punctPref: SwitchPreferenceCompat? = null

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard

        screen.addSection("中文") {
            schemaPref = addKeyedPreference(
                key = "ifb_dict_schemas",
                title = "输入方案"
            ) {
                navigateWithAnim(SettingsRoute.Schemas)
            }
            addKeyedPreference(
                key = "ifb_cand_rime_fuzzy",
                title = "模糊音",
                summary = "分不清 zh / z、in / ing、en / eng 时开启"
            ) {
                navigateWithAnim(SettingsRoute.Fuzzy)
            }
        }

        screen.addSection("语言和键盘") {
            storePref = addKeyedPreference(
                key = "ifb_keyboard_store",
                title = "添加语言和键盘",
                summary = "匈牙利语、日语等 30 种语言和多种英文布局，要用哪种下载哪种"
            ) {
                navigateWithAnim(SettingsRoute.KeyboardStore)
            }
        }

        screen.addSection("标点") {
            punctPref = SwitchPreferenceCompat(context).apply {
                key = "ifb_punct_english"
                title = "打中文时用英文标点"
                summary = "逗号、句号打成「,」「.」。和键盘面板里的「标点」是同一个开关"
                isPersistent = false
                isIconSpaceReserved = false
                isSingleLineTitle = false
                isChecked = PunctSwitch.english
                setOnPreferenceChangeListener { _, on ->
                    PunctSwitch.set(on as Boolean)
                    true
                }
            }.also { addPreference(it) }
            addManaged(kb, "ifb_auto_pair")
        }

        screen.addSection("英文辅助") {
            addManaged(
                kb,
                "gb_auto_correct",
                "gb_auto_capitalize",
                "gb_double_space_period",
                "auto_space_after_period"
            )
        }

        screen.addSection("切换语言") {
            addKeyedPreference(
                key = "ifb_common_im_list",
                title = "已启用的输入法",
                summary = "增加、删除和排序；按地球键会在它们之间切换"
            ) {
                navigateWithAnim(SettingsRoute.InputMethodList)
            }
            addManaged(
                kb,
                "show_lang_switch_key",
                "ifb_lang_key_words",
                "ifb_lang_key_right",
                "lang_switch_key_behavior"
            )
        }
    }

    override fun onResume() {
        super.onResume()
        punctPref?.isChecked = PunctSwitch.english
        val ctx = context ?: return
        val names = RimeSchemas.list(ctx).associate { it.id to it.name }
        schemaPref?.summary = "正在用：" + RimeSchemas.enabled(ctx).joinToString("、") { names[it] ?: it }
        viewLifecycleOwner.lifecycleScope.launch {
            val enabled = viewModel.fcitx.runOnReady {
                KeyboardCatalog.migrateLegacyEnglishLayoutOnce(ctx, this)
                enabledIme().toList()
            }
            if (!isAdded) return@launch
            if (enabled.isNotEmpty()) {
                val labels = enabled.joinToString("、") {
                    KeyboardCatalog.displayNameOf(it.uniqueName, it.displayName)
                }
                storePref?.summary = "已启用（${enabled.size}）：$labels"
            }
        }
    }
}
