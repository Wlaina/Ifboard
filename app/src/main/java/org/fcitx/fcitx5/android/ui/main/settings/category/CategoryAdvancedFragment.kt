/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「兼容与排查」分类页 —— 兼容开关、引擎模块、日志
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceScreen
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.LogActivity
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import org.fcitx.fcitx5.android.utils.startActivity
import org.fcitx.fcitx5.android.utils.toast

class CategoryAdvancedFragment : CategoryPreferenceFragment(AppPrefs.getInstance().advanced) {

    private val args by lazyRoute<SettingsRoute.CategoryAdvanced>()
    private val viewModel: MainViewModel by activityViewModels()

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context
        val adv = AppPrefs.getInstance().advanced

        screen.addSection("兼容") {
            addManaged(
                adv,
                "ignore_system_cursor",
                "hide_key_config",
                "vivo_keypress_workaround",
                "ignore_system_window_insets"
            )
        }

        screen.addSection("引擎模块") {
            addKeyedPreference(
                key = "ifb_adv_addons",
                titleRes = R.string.addons,
                summary = "Fcitx 各模块的开关"
            ) { navigateWithAnim(SettingsRoute.AddonList) }
            addKeyedPreference(
                key = "ifb_adv_plugins",
                titleRes = R.string.plugins,
                summary = "已安装的扩展插件"
            ) { navigateWithAnim(SettingsRoute.Plugin) }
        }

        screen.addSection("排查问题") {
            addKeyedPreference(
                key = "ifb_adv_log",
                titleRes = R.string.real_time_logs,
                summary = "查看运行日志"
            ) {
                ctx.startActivity<LogActivity>()
            }
            addKeyedPreference(
                key = "ifb_adv_restart_fcitx",
                titleRes = R.string.restart_fcitx_instance,
                summary = "保留设置和词库"
            ) {
                AlertDialog.Builder(ctx)
                    .setTitle(R.string.restart_fcitx_instance)
                    .setMessage(R.string.restart_fcitx_instance_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        lifecycleScope.launch {
                            FcitxDaemon.restartFcitx()
                            this@CategoryAdvancedFragment.context?.toast(R.string.done)
                        }
                    }
                    .create()
                    .showWarm()
            }
            addKeyedPreference(
                key = "ifb_adv_developer",
                titleRes = R.string.developer,
                summary = "详细日志、重置运行数据等"
            ) {
                navigateWithAnim(SettingsRoute.Developer)
            }
        }
    }
}
