/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「关于」分类页 —— 版本与更新、常见问题、隐私政策与开源许可。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.input.keyboard.DeviceType
import androidx.appcompat.app.AlertDialog
import android.content.Intent
import android.net.Uri
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ifboard.UpdateCenterActivity
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.Const
import org.fcitx.fcitx5.android.utils.formatDateTime
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryAboutFragment : CategoryPreferenceFragment() {

    private val args by lazyRoute<SettingsRoute.CategoryAbout>()

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context

        screen.addSection("版本与更新") {
            addKeyedPreference(
                key = "ifb_about_version",
                titleRes = R.string.current_version,
                summary = Const.versionName
            )
            addKeyedPreference(
                key = "ifb_check_update",
                title = "检查更新",
                summary = "软件、词库和模型一起查，查完顺便同步一次"
            ) { startActivity(Intent(requireContext(), UpdateCenterActivity::class.java)) }
            addPreference(SwitchPreferenceCompat(ctx).apply {
                key = "ifb_auto_check_update"
                title = "自动检查更新"
                summary = "在后台检查，点了「以后再说」三天内不再提醒这一版"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                setDefaultValue(true)
            })
            addKeyedPreference(
                key = "ifb_about_git_hash",
                titleRes = R.string.build_git_hash,
                summary = BuildConfig.BUILD_GIT_HASH
            ) {
                val commit = BuildConfig.BUILD_GIT_HASH.substringBefore('-')
                val uri = Uri.parse("${Const.githubRepo}/commit/$commit")
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            }
            addKeyedPreference(
                key = "ifb_about_build_time",
                titleRes = R.string.build_time,
                summary = formatDateTime(BuildConfig.BUILD_TIME)
            )
        }

        screen.addSection("存储") {
            addKeyedPreference(
                key = "ifb_storage_usage",
                title = "空间占用",
                summary = "查看词库、模型和缓存各占多少，可按需清理"
            ) {
                navigateWithAnim(SettingsRoute.StorageUsage)
            }
        }

        screen.addSection("帮助与文档") {
            addKeyedPreference(
                key = "ifb_about_setup_guide",
                title = "新手引导",
                summary = "重新走一遍：打字习惯、词库与模型、小偏好和同步"
            ) {
                startActivity(android.content.Intent(requireContext(), org.fcitx.fcitx5.android.ui.setup.SetupActivity::class.java))
            }
            addKeyedPreference(key = DeviceType.PREF, title = "设备类型", summary = deviceSummary()) { pref ->
                val keys = DeviceType.Choices.map { it.first }
                AlertDialog.Builder(ctx)
                    .setTitle("设备类型")
                    .setSingleChoiceItems(
                        DeviceType.Choices.map { it.second }.toTypedArray(), keys.indexOf(DeviceType.choice())
                    ) { dialog, which ->
                        dialog.dismiss()
                        DeviceType.choose(ctx, keys[which])
                        pref.summary = deviceSummary()
                    }
                    .setNegativeButton("取消", null)
                    .create()
                    .showWarm()
            }
            addKeyedPreference(
                key = "ifb_about_faq",
                titleRes = R.string.faq,
                summary = "权限开启、双拼滑行、工具栏手势与同步指引"
            ) {
                navigateWithAnim(SettingsRoute.Faq)
            }
            addKeyedPreference(
                key = "ifb_about_privacy",
                titleRes = R.string.privacy_policy,
                summary = "哪些内容留在手机里，什么时候会联网"
            ) {
                navigateWithAnim(SettingsRoute.Privacy)
            }
            addKeyedPreference(
                key = "ifb_about_source",
                titleRes = R.string.source_code,
                summary = ctx.getString(R.string.github_repo)
            ) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Const.githubRepo)))
            }
        }

        screen.addSection("开源许可") {
            addKeyedPreference(
                key = "ifb_about_spdx",
                titleRes = R.string.license,
                summary = Const.licenseSpdxId
            ) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Const.licenseUrl)))
            }
            addKeyedPreference(
                key = "ifb_about_licenses",
                titleRes = R.string.open_source_licenses,
                summary = ctx.getString(R.string.licenses_of_third_party_libraries)
            ) {
                navigateWithAnim(SettingsRoute.License)
            }
        }
    }

    private fun deviceSummary(): String {
        val now = if (DeviceType.isTablet) "平板" else "手机"
        return if (DeviceType.choice() == "auto") "自动识别为$now。平板会多出双指手势和分体键盘" else "已指定为$now"
    }
}
