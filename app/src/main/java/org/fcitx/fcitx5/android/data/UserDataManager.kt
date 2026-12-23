/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.ifboard.WanxiangDict
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.ifboard.SecretStore
import org.fcitx.fcitx5.android.utils.Const
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.errorRuntime
import org.fcitx.fcitx5.android.utils.extract
import org.fcitx.fcitx5.android.utils.versionCodeCompat
import org.fcitx.fcitx5.android.utils.withTempDir
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object UserDataManager {

    private val json = Json { prettyPrint = true }

    private val SYNC_STATES = listOf("ifboard_settings_sync.json", "ifboard_settings_sync_cf.json", "ifboard_settings_sync_od.json")

    @Serializable
    data class Metadata(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val exportTime: Long
    )

    private fun writeFileTree(srcDir: File, destPrefix: String, dest: ZipOutputStream, skip: (String) -> Boolean = { false }) {
        dest.putNextEntry(ZipEntry("$destPrefix/"))
        srcDir.walkTopDown().onEnter { !skip(it.relativeTo(srcDir).invariantSeparatorsPath) }.forEach { f ->
            val related = f.relativeTo(srcDir).invariantSeparatorsPath
            if (related.isEmpty() || skip(related)) return@forEach
            if (f.isDirectory) {
                dest.putNextEntry(ZipEntry("$destPrefix/$related/"))
            } else if (f.isFile) {
                // 带上文件原来的修改时间：恢复后和云端比新旧时才不会把旧内容当成新的
                dest.putNextEntry(ZipEntry("$destPrefix/$related").apply { time = f.lastModified() })
                f.inputStream().use { it.copyTo(dest) }
            }
        }
    }

    /** 能重新下载或重新生成的、只属于这台设备的，都不放进备份 */
    private fun skipExternal(cloud: Boolean): (String) -> Boolean = { path ->
        path == "data/rime/build" || path == "data/rime/installation.yaml" || path == "data/rime/.temp.userdb" ||
            path.endsWith(".gram") || path.endsWith(".part") ||
            path in downloadedDirs ||
            File(externalDir, path).let { it.isFile && it.length() > MAX_FILE } ||
            // 云端本来就有各设备的词库快照
            (cloud && path == "data/rime/sync")
    }

    /** 按需下载的词典，换手机后重新下载即可 */
    private val downloadedDirs = setOf("data/rime/cn_dicts", "data/rime/wanxiang_dicts", "data/lang_dicts")

    private const val MAX_FILE = 30L * 1024 * 1024

    private val sharedPrefsDir = File(appContext.applicationInfo.dataDir, "shared_prefs")
    private val dataBasesDir = File(appContext.applicationInfo.dataDir, "databases")
    private val externalDir = appContext.getExternalFilesDir(null)!!
    private val recentlyUsedDir = appContext.filesDir.resolve(RecentlyUsed.DIR_NAME)

    /** 接口密钥用这台手机的钥匙加密，带到别处也解不开：不导出，恢复时也不动它 */
    private const val SECRETS = "${SecretStore.FILE}.xml"

    private val mainPrefs get() = File(sharedPrefsDir, "${appContext.packageName}_preferences.xml")

    /** 导入之前自动存的一份，后悔了可以换回去 */
    val undoFile: File get() = File(appContext.filesDir, "before_import.zip")

    /** [cloud]：存到云端的那份，不含剪贴板历史和云端已有的词库快照 */
    @OptIn(ExperimentalSerializationApi::class)
    fun export(dest: OutputStream, timestamp: Long = System.currentTimeMillis(), cloud: Boolean = false) = runCatching {
        ZipOutputStream(dest.buffered()).use { zipStream ->
            // shared_prefs
            writeFileTree(sharedPrefsDir, "shared_prefs", zipStream) { it == mainPrefs.name || it == SECRETS }
            if (mainPrefs.isFile) {
                zipStream.putNextEntry(ZipEntry("shared_prefs/${mainPrefs.name}"))
                zipStream.write(PrefsBackup.withoutPrivate(mainPrefs.readBytes()))
            }
            // databases
            if (!cloud) writeFileTree(dataBasesDir, "databases", zipStream)
            // external
            writeFileTree(externalDir, "external", zipStream, skipExternal(cloud))
            // recently_used moved to SharedPreference and shoud not be exported
            // metadata
            zipStream.putNextEntry(ZipEntry("metadata.json"))
            val pkgInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            val metadata = Metadata(
                pkgInfo.packageName,
                pkgInfo.versionCodeCompat,
                Const.versionName,
                timestamp
            )
            json.encodeToStream(metadata, zipStream)
            zipStream.closeEntry()
        }
    }

    private fun copyDir(source: File, target: File) {
        val exists = source.exists()
        val isDir = source.isDirectory
        if (exists && isDir) {
            // 词库是一组互相对应的文件，新旧混在一起会坏：先清掉原来的再放进去
            source.walkTopDown().filter { it.isDirectory && it.name.endsWith(".userdb") }.forEach {
                File(target, it.relativeTo(source).path).deleteRecursively()
            }
            source.copyRecursively(target, overwrite = true)
            source.walkTopDown().filter { it.isFile }.forEach {
                File(target, it.relativeTo(source).path).setLastModified(it.lastModified())
            }
        } else {
            Timber.w("Cannot import user data: path='${source.path}', exists=$exists, isDir=$isDir")
        }
    }

    /**
     * 恢复备份。本机的设备号、配对、密码和登录都保留自己的，不会变成备份里那台设备。
     * 调用前引擎要先停下，之后要重启应用。
     */
    fun import(src: InputStream, keepUndo: Boolean = true): Result<Metadata> {
        var replacing = false
        return importFrom(src, keepUndo) { replacing = true }.onFailure {
            // 换到一半失败（多半是空间不够）：原来的词库已经清掉了，马上用恢复前那份还原
            if (replacing && keepUndo) runCatching { importFrom(undoFile.inputStream(), false) {}.getOrThrow() }
                .onFailure { e -> Timber.w(e, "roll back failed import") }
        }
    }

    private fun importFrom(src: InputStream, keepUndo: Boolean, onReplace: () -> Unit) = runCatching {
        if (keepUndo) {
            // 先写到旁边，完整了再换上：中途失败不会把上一份也弄坏
            val tmp = File(undoFile.parentFile, undoFile.name + ".tmp")
            try {
                tmp.outputStream().use { export(it).getOrThrow() }
                if (!tmp.renameTo(undoFile)) error("无法保存恢复前的备份")
            } finally {
                tmp.delete()
            }
        }
        ZipInputStream(src).use { zipStream ->
            withTempDir { tempDir ->
                val extracted = zipStream.extract(tempDir)
                val metadataFile = extracted.find { it.name == "metadata.json" }
                    ?: errorRuntime(R.string.exception_user_data_metadata)
                val metadata = json.decodeFromString<Metadata>(metadataFile.readText())
                if (metadata.packageName != BuildConfig.APPLICATION_ID)
                    errorRuntime(R.string.exception_user_data_package_name_mismatch)
                val external = File(tempDir, "external")
                // 旧版备份里可能带着设备号和编译结果
                File(external, "data/rime/installation.yaml").delete()
                File(external, "data/rime/build").deleteRecursively()
                File(tempDir, "shared_prefs/${mainPrefs.name}").takeIf { it.isFile }?.let { f ->
                    f.writeBytes(PrefsBackup.merge(f.readBytes(), mainPrefs.takeIf { it.isFile }?.readBytes()))
                }
                // 放不下就一个字节都不动，比换到一半再退回来安全
                val need = tempDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } + 32L * 1024 * 1024
                if (externalDir.usableSpace < need || dataBasesDir.usableSpace < need) {
                    error("手机剩余空间不足，需要约 ${need / 1024 / 1024} MB")
                }
                File(tempDir, "shared_prefs/$SECRETS").delete()
                onReplace()
                val databases = File(tempDir, "databases")
                if (File(databases, "clbdb").isFile) {
                    // 数据库和它的日志文件要一起换，留下旧日志会把新的弄坏
                    ClipboardManager.closeForRestore()
                    dataBasesDir.listFiles { f -> f.name.startsWith("clbdb") }?.forEach { it.delete() }
                }
                copyDir(databases, dataBasesDir)
                copyDir(external, externalDir)
                WanxiangDict.dropIfMissing(appContext)
                // 恢复的配置可能比编译结果旧，删掉编译结果让引擎重新准备
                File(externalDir, "data/rime/build").deleteRecursively()
                // 忘掉「上次同步到哪里」：下次同步时逐个文件比新旧，新的留下
                SYNC_STATES.forEach { File(appContext.filesDir, it).delete() }
                // keep importing recently_used for backwords compatibility
                copyDir(File(tempDir, "recently_used"), recentlyUsedDir)
                // 设置最后才换：进程里还是旧设置，中间只要有谁保存一次，就会把刚恢复的整份盖掉
                copyDir(File(tempDir, "shared_prefs"), sharedPrefsDir)
                metadata
            }
        }
    }
}