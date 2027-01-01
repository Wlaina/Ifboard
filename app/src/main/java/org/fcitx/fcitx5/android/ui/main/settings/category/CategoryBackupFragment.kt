/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「备份与恢复」分类页
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.BackupSecrets
import org.fcitx.fcitx5.android.data.ImportedDictBackup
import org.fcitx.fcitx5.android.data.UserDataManager
import org.fcitx.fcitx5.android.ifboard.CloudBackup
import org.fcitx.fcitx5.android.ifboard.Redownload
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.common.withLoadingDialog
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.buildDocumentsProviderIntent
import org.fcitx.fcitx5.android.utils.buildPrimaryStorageIntent
import org.fcitx.fcitx5.android.utils.formatDateTime
import org.fcitx.fcitx5.android.utils.importErrorDialog
import org.fcitx.fcitx5.android.utils.iso8601UTCDateTime
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.queryFileName
import org.fcitx.fcitx5.android.utils.toast

class CategoryBackupFragment : CategoryPreferenceFragment() {

    private val args by lazyRoute<SettingsRoute.CategoryBackup>()
    private val viewModel: MainViewModel by activityViewModels()

    private var exportTimestamp = System.currentTimeMillis()
    /** 本次导出是否包含手动导入词库，在选文件路径期间保持一致 */
    private var exportIncludeImportedDicts = ImportedDictBackup.DEFAULT_BACKUP_IMPORTED_DICTS
    /** 已经用备份密码加密好的那部分，等用户选好存到哪里再写进去 */
    private var sealed: ByteArray? = null
    private lateinit var exportLauncher: ActivityResultLauncher<String>
    private lateinit var importLauncher: ActivityResultLauncher<String>

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sealed = savedInstanceState?.getByteArray(STATE_SEALED)
        exportIncludeImportedDicts = savedInstanceState?.getBoolean(
            STATE_INCLUDE_IMPORTED_DICTS,
            ImportedDictBackup.DEFAULT_BACKUP_IMPORTED_DICTS
        ) ?: ImportedDictBackup.DEFAULT_BACKUP_IMPORTED_DICTS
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
                    unpack(ctx) { cr.openInputStream(uri)!! }
                }
            }
        exportLauncher =
            registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                val includeImportedDicts = exportIncludeImportedDicts
                lifecycleScope.withLoadingDialog(ctx) {
                    try {
                        withContext(Dispatchers.IO) {
                            val outputStream = ctx.contentResolver.openOutputStream(uri)!!
                            UserDataManager.export(
                                outputStream,
                                exportTimestamp,
                                secrets = sealed,
                                includeImportedDicts = includeImportedDicts
                            ).getOrThrow()
                        }
                        ctx.toast("已备份")
                    } catch (e: Exception) {
                        e.printStackTrace()
                        ctx.toast(e)
                    }
                }
            }
    }

    /** 选存到哪里时，这一页可能被系统收走，回来要接着用 */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putByteArray(STATE_SEALED, sealed)
        outState.putBoolean(STATE_INCLUDE_IMPORTED_DICTS, exportIncludeImportedDicts)
    }

    /** 先把备份取下来看看：里面有加密的那部分就要密码，都问清楚了才停引擎 */
    private suspend fun unpack(ctx: Context, open: suspend () -> InputStream) {
        val tmp = File.createTempFile("ifb-restore", ".zip", ctx.cacheDir)
        val inspection = try {
            withContext(Dispatchers.IO) {
                open().use { src -> tmp.outputStream().use { src.copyTo(it) } }
                UserDataManager.inspectBackup(tmp)
            }
        } catch (e: Exception) {
            tmp.delete()
            if (e is CancellationException) throw e
            return ctx.importErrorDialog(e)
        }
        val blob = inspection.secrets
        if (blob == null) restore(ctx, tmp, null)
        else BackupDialogs.askPassword(
            ctx,
            lifecycleScope,
            blob,
            includesImportedDicts = inspection.includesImportedDicts,
            onCancel = { tmp.delete() }
        ) { restore(ctx, tmp, it) }
    }

    /** 恢复备份并重启应用；失败时把引擎重新开起来。[from] 为空是换回恢复之前的样子 */
    private fun restore(ctx: Context, from: File?, secrets: BackupSecrets.Payload?) {
        val app = ctx.applicationContext
        lifecycleScope.withLoadingDialog(ctx, R.string.ifb_restoring) {
            // 开始了就要做完：中途转屏或退出这一页，不能停在换到一半的样子
            withContext(NonCancellable) {
                try {
                    FcitxDaemon.stopForRestore()
                    val metadata = withContext(Dispatchers.IO) {
                        (from ?: UserDataManager.undoFile).inputStream()
                            .use { UserDataManager.import(it, keepUndo = from != null, secrets = secrets).getOrThrow() }
                    }
                    from?.delete()
                    AppUtil.showRestartNotification(app)
                    app.toast(app.getString(R.string.user_data_imported, formatDateTime(metadata.exportTime)))
                    delay(400L)
                    AppUtil.exit()
                } catch (e: UserDataManager.HalfwayException) {
                    from?.delete()
                    AppUtil.showRestartNotification(app)
                    app.toast(e.message.orEmpty())
                    delay(2000L)
                    AppUtil.exit()
                } catch (e: Exception) {
                    from?.delete()
                    FcitxDaemon.startFcitx()
                    if (isAdded) ctx.importErrorDialog(e) else app.toast(e)
                }
            }
        }
    }

    private fun confirmUndo(ctx: Context) {
        AlertDialog.Builder(ctx)
            .setTitle("撤销上次恢复？")
            .setMessage("将还原至 ${formatDateTime(UserDataManager.undoFile.lastModified())} 的自动备份，丢弃之后的设置变更和新学习的词条。")
            .setPositiveButton("撤销恢复") { _, _ -> restore(ctx, null, null) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .showWarm()
    }

    private fun confirmRestore(ctx: Context, onYes: () -> Unit) {
        AlertDialog.Builder(ctx)
            .setTitle("用备份恢复？")
            .setMessage(
                "将覆盖本机设置、主题和词库。若备份未包含手动导入词库，将保留本机现有词库。操作前自动备份（含现有词库），支持撤销。\n\n" +
                    "恢复加密的密码、配对和登录信息需输入备份密码。未备份的凭据保留本机原值。\n\n" +
                    "如已启用同步，恢复后将逐项比对并保留较新版本。"
            )
            .setPositiveButton("继续") { _, _ -> onYes() }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .showWarm()
    }

    private fun restoreFromCloud(ctx: Context) {
        lifecycleScope.withLoadingDialog(ctx) {
            val items = runCatching { CloudBackup.list(ctx) }.getOrElse {
                ctx.toast(it.message ?: "读取失败")
                return@withLoadingDialog
            }
            if (items.isEmpty()) {
                ctx.toast("暂无云端备份")
                return@withLoadingDialog
            }
            AlertDialog.Builder(ctx)
                .setTitle("选一份备份")
                .setItems(items.map { (if (it.mine) "本机 " else "") + it.label }.toTypedArray()) { _, i ->
                    confirmRestore(ctx) {
                        lifecycleScope.withLoadingDialog(ctx) { unpack(ctx) { CloudBackup.load(ctx, items[i]).inputStream() } }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .create()
                .showWarm()
        }
    }

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context

        val missing = Redownload.missing(ctx)
        if (missing.isNotEmpty()) screen.addSection("恢复之后") {
            addKeyedPreference(
                key = "ifb_adv_redownload",
                title = "下载缺的词库和模型",
                summary = "有 ${missing.size} 项需另行下载"
            ) {
                val left = Redownload.missing(ctx)
                if (left.isEmpty()) ctx.toast("都已经有了") else BackupDialogs.offerDownloads(ctx, left)
            }
        }

        screen.addSection("备份内容") {
            addPreference(
                SwitchPreferenceCompat(ctx).apply {
                    key = UserDataManager.PREF_BACKUP_IMPORTED_DICTS
                    title = "备份手动导入词库"
                    summary = "适用于本地和云端备份"
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setDefaultValue(ImportedDictBackup.DEFAULT_BACKUP_IMPORTED_DICTS)
                }
            )
        }

        screen.addSection("文件") {
            addKeyedPreference(
                key = "ifb_adv_export_data",
                title = "备份到文件",
                summary = "密码与配对信息可选，需加密保存"
            ) {
                val includeImportedDicts = UserDataManager.isBackupImportedDictsEnabled(ctx)
                BackupDialogs.askSecrets(
                    ctx,
                    lifecycleScope,
                    includeImportedDicts = includeImportedDicts,
                    cloud = false
                ) { secrets ->
                    sealed = secrets
                    exportIncludeImportedDicts = includeImportedDicts
                    lifecycleScope.withLoadingDialog(ctx) {
                        viewModel.fcitx.runOnReady { save() }
                        exportTimestamp = System.currentTimeMillis()
                        exportLauncher.launch("Ifboard_${iso8601UTCDateTime(exportTimestamp)}.zip")
                    }
                }
            }
            addKeyedPreference(
                key = "ifb_adv_import_data",
                title = "从文件恢复",
                summary = "选择备份压缩包"
            ) { confirmRestore(ctx) { importLauncher.launch("application/zip") } }
            if (UserDataManager.undoFile.isFile) addKeyedPreference(
                key = "ifb_adv_undo_restore",
                title = "撤销上次恢复",
                summary = "撤销上一次恢复，" + formatDateTime(UserDataManager.undoFile.lastModified()) + " 自动存的"
            ) { confirmUndo(ctx) }
        }

        if (CloudBackup.available(ctx)) screen.addSection("云端") {
            addKeyedPreference(
                key = "ifb_adv_cloud_backup",
                title = "备份到云端",
                summary = "每台设备保留最近 3 份备份"
            ) {
                val includeImportedDicts = UserDataManager.isBackupImportedDictsEnabled(ctx)
                BackupDialogs.askSecrets(
                    ctx,
                    lifecycleScope,
                    includeImportedDicts = includeImportedDicts,
                    cloud = true
                ) { secrets ->
                    lifecycleScope.withLoadingDialog(ctx) {
                        viewModel.fcitx.runOnReady { save() }
                        runCatching { CloudBackup.save(ctx, secrets, includeImportedDicts = includeImportedDicts) }
                            .onSuccess { ctx.toast("已备份到 $it") }
                            .onFailure { ctx.toast(it.message ?: "备份失败") }
                    }
                }
            }
            addKeyedPreference(
                key = "ifb_adv_cloud_restore",
                title = "从云端恢复",
                summary = "本机及其他安卓设备的备份"
            ) { restoreFromCloud(ctx) }
        }

        screen.addSection("数据文件夹") {
            addKeyedLongClickPreference(
                key = "ifb_adv_browse_data",
                titleRes = R.string.browse_user_data_dir,
                summary = "在文件管理器里打开词典和配置",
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
        }
    }

    private companion object {
        const val STATE_SEALED = "backup_sealed"
        const val STATE_INCLUDE_IMPORTED_DICTS = "backup_include_imported_dicts"
    }
}
