/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「高级」分类页 —— 系统兼容、数据导入导出、底层 Fcitx 专家选项与故障排查。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.os.Build
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.UserDataManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.BackgroundStart
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.common.withLoadingDialog
import org.fcitx.fcitx5.android.ui.main.LogActivity
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.buildDocumentsProviderIntent
import org.fcitx.fcitx5.android.utils.buildPrimaryStorageIntent
import org.fcitx.fcitx5.android.utils.formatDateTime
import org.fcitx.fcitx5.android.utils.importErrorDialog
import org.fcitx.fcitx5.android.utils.iso8601UTCDateTime
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import org.fcitx.fcitx5.android.utils.queryFileName
import org.fcitx.fcitx5.android.utils.startActivity
import org.fcitx.fcitx5.android.utils.toast

class CategoryAdvancedFragment : CategoryPreferenceFragment(AppPrefs.getInstance().advanced) {

    private val args by lazyRoute<SettingsRoute.CategoryAdvanced>()
    private val viewModel: MainViewModel by activityViewModels()

    private var exportTimestamp = System.currentTimeMillis()
    private lateinit var exportLauncher: ActivityResultLauncher<String>
    private lateinit var importLauncher: ActivityResultLauncher<String>

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        importLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                val cr = ctx.contentResolver
                lifecycleScope.withLoadingDialog(ctx) {
                    val name = cr.queryFileName(uri) ?: return@withLoadingDialog
                    if (!name.endsWith(".zip")) {
                        ctx.importErrorDialog(R.string.exception_user_data_filename, name)
                        return@withLoadingDialog
                    }
                    try {
                        FcitxDaemon.stopFcitx()
                        val metadata = withContext(Dispatchers.IO) {
                            val inputStream = cr.openInputStream(uri)!!
                            UserDataManager.import(inputStream).getOrThrow()
                        }
                        AppUtil.showRestartNotification(ctx)
                        val exportTime = formatDateTime(metadata.exportTime)
                        ctx.toast(getString(R.string.user_data_imported, exportTime))
                        lifecycleScope.launch {
                            delay(400L)
                            AppUtil.exit()
                        }
                    } catch (e: Exception) {
                        FcitxDaemon.startFcitx()
                        ctx.importErrorDialog(e)
                    }
                }
            }
        exportLauncher =
            registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                lifecycleScope.withLoadingDialog(ctx) {
                    try {
                        withContext(Dispatchers.IO) {
                            val outputStream = ctx.contentResolver.openOutputStream(uri)!!
                            UserDataManager.export(outputStream, exportTimestamp).getOrThrow()
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        ctx.toast(e)
                    }
                }
            }
    }

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context
        val adv = AppPrefs.getInstance().advanced

        screen.addSection("兼容与系统集成") {
            addManaged(
                adv,
                "ignore_system_cursor",
                "hide_key_config",
                "vivo_keypress_workaround",
                "ignore_system_window_insets"
            )
            addKeyedPreference(
                key = "ifb_adv_bg_start",
                title = "后台弹出界面权限",
                summary = "允许键盘拉起设置、剪贴板编辑与麦克风授权页（小米 / vivo 机型必需）"
            ) {
                BackgroundStart.openPermissionPage(requireActivity())
            }
        }

        screen.addSection("数据备份与恢复") {
            addKeyedLongClickPreference(
                key = "ifb_adv_browse_data",
                titleRes = R.string.browse_user_data_dir,
                summary = "用系统文件管理器打开 Rime 词典与配置目录",
                onClick = {
                    try {
                        ctx.startActivity(buildDocumentsProviderIntent())
                    } catch (e: Exception) {
                        ctx.toast(e)
                    }
                },
                onLongClick = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ({
                    try {
                        ctx.startActivity(buildPrimaryStorageIntent())
                    } catch (e: Exception) {
                        ctx.toast(e)
                    }
                }) else null
            )
            addKeyedPreference(
                key = "ifb_adv_export_data",
                titleRes = R.string.export_user_data,
                summary = "将词库、主题和配置完整打包导出为压缩包"
            ) {
                lifecycleScope.withLoadingDialog(ctx) {
                    viewModel.fcitx.runOnReady { save() }
                    exportTimestamp = System.currentTimeMillis()
                    exportLauncher.launch("Ifboard_${iso8601UTCDateTime(exportTimestamp)}.zip")
                }
            }
            addKeyedPreference(
                key = "ifb_adv_import_data",
                titleRes = R.string.import_user_data,
                summary = "从备份压缩包恢复设置与个人词库"
            ) {
                AlertDialog.Builder(ctx)
                    .setIconAttribute(android.R.attr.alertDialogIcon)
                    .setTitle(R.string.import_user_data)
                    .setMessage(R.string.confirm_import_user_data)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        importLauncher.launch("application/zip")
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()
                    .showWarm(destructive = true)
            }
        }

        screen.addSection("专家选项（Fcitx 引擎）") {
            addKeyedPreference(
                key = "ifb_adv_global",
                titleRes = R.string.global_options,
                summary = "Fcitx 引擎的快捷键与默认状态，一般不用改"
            ) { navigateWithAnim(SettingsRoute.GlobalConfig) }
            addKeyedPreference(
                key = "ifb_adv_im_list",
                titleRes = R.string.input_methods,
                summary = "增删输入法（中文 Rime、英文）"
            ) { navigateWithAnim(SettingsRoute.InputMethodList) }
            addKeyedPreference(
                key = "ifb_adv_addons",
                titleRes = R.string.addons,
                summary = "Fcitx 各个模块的开关与设置"
            ) { navigateWithAnim(SettingsRoute.AddonList) }
            addKeyedPreference(
                key = "ifb_adv_plugins",
                titleRes = R.string.plugins,
                summary = "已安装的扩展插件"
            ) { navigateWithAnim(SettingsRoute.Plugin) }
        }

        screen.addSection("故障排查与开发者") {
            addKeyedPreference(
                key = "ifb_adv_log",
                titleRes = R.string.real_time_logs,
                summary = "查看运行日志，排查分词、滑行与同步问题"
            ) {
                ctx.startActivity<LogActivity>()
            }
            addKeyedPreference(
                key = "ifb_adv_restart_fcitx",
                titleRes = R.string.restart_fcitx_instance,
                summary = "重新加载底层输入引擎（保留个人配置与词库）"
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
                summary = "详细日志、EditorInfo 检查器、重置运行数据与堆内存转储"
            ) {
                navigateWithAnim(SettingsRoute.Developer)
            }
        }
    }
}
