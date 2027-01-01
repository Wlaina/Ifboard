/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 把整份备份存到正在用的同步方式里。每台设备最多留 3 份。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.os.Build
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.data.ImportedDictBackup
import org.fcitx.fcitx5.android.data.UserDataManager
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CloudBackup {
    private const val DIR = "_backups"
    private const val KEEP = 3
    /** 中转单个文件最多 16 MB，留一点余量 */
    private const val MAX_BYTES = 15L * 1024 * 1024

    data class Item(val name: String) {
        private val parts = name.removeSuffix(".zip").split('-')
        val mine: Boolean get() = name.startsWith(prefix())
        /** android-型号-20261219-2310 → 「型号，12月19日 23:10」 */
        val label: String get() {
            if (parts.size < 4) return name
            val at = runCatching { STAMP.parse(parts.takeLast(2).joinToString("-")) }.getOrNull() ?: return name
            return parts.subList(1, parts.size - 2).joinToString("-") + "，" + SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(at)
        }
    }

    private val STAMP get() = SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT)

    private fun prefix() = "android-" + Build.MODEL.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').take(24) + "-"

    fun available(ctx: Context): Boolean = Features.syncEnabled && IfboardSync.configured(ctx)

    private fun store(ctx: Context) = IfboardSync.backupStore(ctx) ?: error("尚未配置支持备份的同步方式")

    /** 返回存到了哪里。[secrets] 与 [includeImportedDicts] 见 [UserDataManager.export] */
    suspend fun save(
        ctx: Context,
        secrets: ByteArray? = null,
        includeImportedDicts: Boolean = UserDataManager.isBackupImportedDictsEnabled(ctx)
    ): String = withContext(org.fcitx.fcitx5.android.ifboard.clipsync.OneDriveStore.io()) {
        val (via, base, store) = store(ctx)
        val tmp = File.createTempFile("ifb-backup", ".zip", ctx.cacheDir)
        try {
            tmp.outputStream().use {
                UserDataManager.export(
                    it,
                    cloud = true,
                    secrets = secrets,
                    includeImportedDicts = includeImportedDicts
                ).getOrThrow()
            }
            check(tmp.length() <= MAX_BYTES) {
                val mb = tmp.length() / 1_048_576
                if (includeImportedDicts) "备份有 $mb MB，超过云端限制，请关闭「备份手动导入词库」或改用「备份到文件」"
                else "备份有 $mb MB，太大了，请改用「备份到文件」"
            }
            store.mkcol("$base/$DIR")
            store.put("$base/$DIR/${prefix()}${STAMP.format(Date())}.zip", tmp.readBytes(), "application/zip")
        } finally {
            tmp.delete()
        }
        runCatching {
            store.list("$base/$DIR")
                .filter { it.startsWith(prefix()) && ImportedDictBackup.isSafeCloudBackupName(it) }
                .sorted()
                .dropLast(KEEP)
                .forEach { store.delete("$base/$DIR/$it") }
        }.onFailure { Timber.w(it, "prune cloud backups failed") }
        via
    }

    /** 从新到旧，只列安卓的（别的平台的备份格式不同） */
    suspend fun list(ctx: Context): List<Item> = withContext(org.fcitx.fcitx5.android.ifboard.clipsync.OneDriveStore.io()) {
        val (_, base, store) = store(ctx)
        store.list("$base/$DIR").filter { ImportedDictBackup.isSafeCloudBackupName(it) }
            .map { Item(it) }.sortedByDescending { it.name.removeSuffix(".zip").split('-').takeLast(2).joinToString("-") }
    }

    suspend fun load(ctx: Context, item: Item): ByteArray = withContext(org.fcitx.fcitx5.android.ifboard.clipsync.OneDriveStore.io()) {
        require(ImportedDictBackup.isSafeCloudBackupName(item.name)) { "云端备份文件名无效" }
        val (_, base, store) = store(ctx)
        store.getWithMeta("$base/$DIR/${item.name}")?.bytes ?: error("云端已经没有这份备份了")
    }
}
