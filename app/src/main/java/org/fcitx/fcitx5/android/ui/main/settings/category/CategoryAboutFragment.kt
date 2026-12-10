/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「关于」分类页 —— 版本与更新、常见问题、隐私政策与开源许可。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ifboard.IfboardActivity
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
                summary = "当前版本 ${BuildConfig.VERSION_NAME}（仅匹配 Android 安装包）"
            ) {
                (activity as? AppCompatActivity)?.let {
                    IfboardActivity.checkUpdate(it, verbose = true)
                }
            }
            addPreference(SwitchPreferenceCompat(ctx).apply {
                key = "ifb_auto_check_update"
                title = "自动检查更新"
                summary = "每次打开主界面时自动在后台检查一次新版本"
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

        screen.addSection("帮助与文档") {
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
                summary = "离线存储机制与按需网络权限说明"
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
}
