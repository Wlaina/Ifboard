/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data

import android.content.Context
import androidx.preference.PreferenceManager
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.ifboard.EmailSuffix
import org.fcitx.fcitx5.android.ifboard.FcitxChineseData
import org.fcitx.fcitx5.android.ifboard.Redownload
import org.fcitx.fcitx5.android.ifboard.WanxiangDict
import org.fcitx.fcitx5.android.ifboard.predict.NextWords
import org.fcitx.fcitx5.android.input.keyboard.GlideTyping
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.ifboard.SecretStore
import org.fcitx.fcitx5.android.utils.Const
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.errorRuntime
import org.fcitx.fcitx5.android.utils.versionCodeCompat
import org.fcitx.fcitx5.android.utils.withTempDir
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object UserDataManager {

    const val PREF_BACKUP_IMPORTED_DICTS = ImportedDictBackup.PREF_BACKUP_IMPORTED_DICTS

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    private val SYNC_STATES = listOf("ifboard_settings_sync.json", "ifboard_settings_sync_cf.json", "ifboard_settings_sync_od.json")

    @Serializable
    data class Metadata(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val exportTime: Long,
        val includesImportedDicts: Boolean? = null
    )

    data class Inspection(
        val metadata: Metadata,
        val secrets: ByteArray?,
        val includesImportedDicts: Boolean
    )

    /** 本地导出与云端备份是否包含手动导入词库（默认关闭） */
    fun isBackupImportedDictsEnabled(ctx: Context = appContext): Boolean =
        PreferenceManager.getDefaultSharedPreferences(ctx)
            .getBoolean(PREF_BACKUP_IMPORTED_DICTS, ImportedDictBackup.DEFAULT_BACKUP_IMPORTED_DICTS)

    private fun writeFileTree(srcDir: File, destPrefix: String, dest: ZipOutputStream, skip: (String) -> Boolean = { false }) {
        dest.putNextEntry(ZipEntry("$destPrefix/"))
        dest.closeEntry()
        if (!srcDir.isDirectory) return
        val canonicalRoot = runCatching { srcDir.canonicalPath }.getOrNull() ?: return
        val canonicalRootWithSep = if (canonicalRoot.endsWith(File.separator)) canonicalRoot else canonicalRoot + File.separator
        fun withinRoot(f: File): Boolean {
            val c = runCatching { f.canonicalPath }.getOrNull() ?: return false
            return c == canonicalRoot || c.startsWith(canonicalRootWithSep)
        }
        srcDir.walkTopDown().onEnter { dir ->
            withinRoot(dir) && !skip(dir.relativeTo(srcDir).invariantSeparatorsPath)
        }.forEach { f ->
            val related = f.relativeTo(srcDir).invariantSeparatorsPath
            if (related.isEmpty() || !withinRoot(f) || skip(related)) return@forEach
            if (f.isDirectory) {
                dest.putNextEntry(ZipEntry("$destPrefix/$related/"))
                dest.closeEntry()
            } else if (f.isFile) {
                // 带上文件原来的修改时间：恢复后和云端比新旧时才不会把旧内容当成新的
                dest.putNextEntry(ZipEntry("$destPrefix/$related").apply { time = f.lastModified() })
                f.inputStream().use { it.copyTo(dest) }
                dest.closeEntry()
            }
        }
    }

    /** 能重新下载或重新生成的、只属于这台设备的，都不放进备份 */
    private fun skipExternal(cloud: Boolean, includeImportedDicts: Boolean): (String) -> Boolean = { path ->
        ImportedDictBackup.shouldSkipExternalForImportedDicts(path, includeImportedDicts) ||
            path == "data/rime/build" || path == "data/rime/installation.yaml" || path == "data/rime/.temp.userdb" ||
            path.endsWith(".gram") || path.endsWith(".part") ||
            path in downloadedDirs || path == "data/anthy/anthy.dic" ||
            (path.startsWith("data/") && FcitxChineseData.owns(path.removePrefix("data/"))) ||
            (!ImportedDictBackup.isImportedDictExternalPath(path) &&
                File(externalDir, path).let { it.isFile && it.length() > MAX_FILE }) ||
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

    /** 用着用着学到的，存在内部目录里：联想记住的下一个词、滑行学到的、邮箱后缀 */
    private val learnedFiles = listOf(NextWords.MEMORY, GlideTyping.USER_FILE, GlideTyping.WORDS_FILE, EmailSuffix.FILE)

    /** 恢复时换掉了配对和登录，就把原来的留在这里，「换回恢复之前的样子」时用。不进任何备份 */
    private val undoPrivateDir get() = File(appContext.filesDir, "before_import_private")

    /** 有这个文件：恢复之前没设过同步，现在的同步方式是备份带来的，换回去时要一起拿掉 */
    private val undoNoSync get() = File(appContext.filesDir, "before_import_nosync")

    /** 导入之前自动存的一份，后悔了可以换回去 */
    val undoFile: File get() = File(appContext.filesDir, "before_import.zip")

    /** 正在换的标记，换完或退回去了就删掉。启动时还在，说明上次换到一半被关掉了 */
    private val halfwayMark get() = File(appContext.filesDir, "before_import.busy")

    /** 上次恢复停在了一半：词库可能新旧混着，[undoFile] 是换之前的样子 */
    val halfway get() = halfwayMark.isFile && undoFile.isFile

    /** 已经动过数据才失败的。剪贴板数据库已经关了，要重启应用 */
    class HalfwayException(message: String, cause: Throwable) : Exception(message, cause)

    /** 导入以后才有的设置文件：[undoFile] 里没有它们，换回去时要拿掉 */
    val newFiles by lazy { NewFiles(File(externalDir, "data/rime"), appContext.filesDir) }

    /**
     * [cloud]：存到云端的那份，不含剪贴板历史和云端已有的词库快照。
     * [secrets]：用备份密码加密好的密码、配对、登录和接口密钥，用户选了要带才有。
     * [includeImportedDicts]：是否包含手动导入词库源文件、分类与派生包（默认读取本机开关，默认关闭；撤销快照强制开启）
     */
    @OptIn(ExperimentalSerializationApi::class)
    fun export(
        dest: OutputStream,
        timestamp: Long = System.currentTimeMillis(),
        cloud: Boolean = false,
        secrets: ByteArray? = null,
        includeImportedDicts: Boolean = isBackupImportedDictsEnabled()
    ) = runCatching {
        ZipOutputStream(dest.buffered()).use { zipStream ->
            // shared_prefs
            // .bak 是正在写设置时系统临时留的旧样子，里面的密码没有去掉
            writeFileTree(sharedPrefsDir, "shared_prefs", zipStream) { it == mainPrefs.name || it == SECRETS || it.endsWith(".bak") }
            if (mainPrefs.isFile) {
                zipStream.putNextEntry(ZipEntry("shared_prefs/${mainPrefs.name}"))
                zipStream.write(PrefsBackup.withoutPrivate(mainPrefs.readBytes()))
                zipStream.closeEntry()
            }
            // databases
            if (!cloud) writeFileTree(dataBasesDir, "databases", zipStream)
            // external
            writeFileTree(externalDir, "external", zipStream, skipExternal(cloud, includeImportedDicts))
            // 有这个目录，恢复时才知道「没有某个文件」是原来就没有，不是旧版备份漏了
            zipStream.putNextEntry(ZipEntry("files/"))
            zipStream.closeEntry()
            learnedFiles.map { File(appContext.filesDir, it) }.filter { it.isFile }.forEach { f ->
                zipStream.putNextEntry(ZipEntry("files/${f.name}").apply { time = f.lastModified() })
                f.inputStream().use { it.copyTo(zipStream) }
                zipStream.closeEntry()
            }
            zipStream.putNextEntry(ZipEntry("files/${Redownload.FILE}"))
            // 只是一张清单，看漏了也不该让备份失败
            zipStream.write(runCatching { Redownload.toBackup(appContext) }.getOrDefault(emptyList()).joinToString("\n").toByteArray())
            zipStream.closeEntry()
            if (secrets != null) {
                zipStream.putNextEntry(ZipEntry(BackupSecrets.ENTRY))
                zipStream.write(secrets)
                zipStream.closeEntry()
            }
            // recently_used moved to SharedPreference and shoud not be exported
            // metadata
            zipStream.putNextEntry(ZipEntry("metadata.json"))
            val pkgInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            val metadata = Metadata(
                pkgInfo.packageName,
                pkgInfo.versionCodeCompat,
                Const.versionName,
                timestamp,
                includesImportedDicts = includeImportedDicts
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
     * 恢复备份。本机的设备号总是留自己的；配对、密码和登录也留自己的，除非给了 [secrets]。
     * 调用前引擎要先停下，之后要重启应用：设置文件要到下次启动时才换上，见 [PendingRestore]。
     */
    fun import(src: InputStream, keepUndo: Boolean = true, secrets: BackupSecrets.Payload? = null): Result<Metadata> {
        var replacing = false
        val result = if (keepUndo) importFrom(src, true, secrets) { replacing = true }.also { newFiles.finish() }
        else importFrom(src, false, secrets) { replacing = true; newFiles.setAside() }
        val e = result.exceptionOrNull() ?: return result
        // 换到一半失败（多半是空间不够）：原来的词库已经清掉了，马上用恢复前那份还原
        val back = replacing && keepUndo && runCatching { undoFile.inputStream() }
            .mapCatching { importFrom(it, false, null) { newFiles.setAside() }.getOrThrow() }
            .onFailure { Timber.w(it, "roll back failed import") }.isSuccess
        // 设置还没换过，不能等下次启动时才突然变
        PendingRestore.clear(appContext.filesDir)
        if (!replacing) return result
        val why = e.message ?: "出错了"
        return Result.failure(
            HalfwayException(if (back) "恢复没有成功，已经退回原来的样子：$why" else "恢复没有做完：$why", e)
        )
    }

    /** 把现在的样子存成 [undoFile] */
    fun saveUndo() = runCatching { saveUndo {} }

    /** [check] 看过没问题才换掉上一份，不行就抛错 */
    private fun saveUndo(check: (File) -> Unit) {
        // 上次换到一半，现在的样子是坏的，要留着的是换之前那份
        if (halfway) return check(undoFile).also { newFiles.resume() }
        // 先写到旁边，完整了再换上：中途失败不会把上一份也弄坏。撤销快照强制完整包含手动导入词库
        val tmp = File(undoFile.parentFile, undoFile.name + ".tmp")
        try {
            tmp.outputStream().use { export(it, includeImportedDicts = true).getOrThrow() }
            check(tmp)
            if (!tmp.renameTo(undoFile)) error("无法保存恢复前的备份")
            undoPrivateDir.deleteRecursively()
            undoNoSync.delete()
            newFiles.start()
        } finally {
            tmp.delete()
        }
    }

    private fun requireSpace(bytes: Long) {
        val need = bytes + 32L * 1024 * 1024
        if (externalDir.usableSpace < need || dataBasesDir.usableSpace < need) {
            error("手机剩余空间不足，需要约 ${need / 1024 / 1024} MB")
        }
    }

    /** 看看选的是不是 Ifboard 的备份，不是就抛错。返回里面加密的那部分，没有就是 null */
    fun inspect(zip: File): ByteArray? = inspectBackup(zip).secrets

    /** 校验备份包结构、路径安全与元数据，返回加密凭据及是否包含手动导入词库 */
    fun inspectBackup(zip: File): Inspection {
        val file = try {
            ZipFile(zip)
        } catch (e: IOException) {
            Timber.w(e, "not a zip")
            errorRuntime(R.string.exception_user_data_metadata)
        }
        return file.use { z ->
            ImportedDictBackup.validateZipEntryPaths(z)
            fun read(name: String, maxBytes: Int) =
                z.getEntry(name)?.let { e -> ImportedDictBackup.readZipEntryBounded(z, e, maxBytes) }
            val metadataBytes = read("metadata.json", ImportedDictBackup.MAX_METADATA_BYTES)
            // 电脑的备份里是 manifest.json 和 app/settings.json
            if (metadataBytes == null && z.getEntry("manifest.json") != null && z.getEntry("app/settings.json") != null)
                errorRuntime(R.string.ifb_backup_from_pc)
            if (metadataBytes == null) errorRuntime(R.string.exception_user_data_metadata)
            val metadata = runCatching { json.decodeFromString<Metadata>(metadataBytes.decodeToString()) }
                .getOrElse { errorRuntime(R.string.exception_user_data_metadata) }
            if (metadata.packageName != BuildConfig.APPLICATION_ID)
                errorRuntime(R.string.exception_user_data_package_name_mismatch)
            ImportedDictBackup.validateAndroidBackupEntries(z)
            val secrets = read(BackupSecrets.ENTRY, ImportedDictBackup.MAX_SECRETS_BYTES)
            val includesDicts = metadata.includesImportedDicts ?: ImportedDictBackup.zipHasImportedDictArtifacts(z)
            Inspection(metadata = metadata, secrets = secrets, includesImportedDicts = includesDicts)
        }
    }

    private fun importFrom(
        src: InputStream, keepUndo: Boolean, secrets: BackupSecrets.Payload?, onReplace: () -> Unit
    ) = runCatching {
        val fresh = secrets?.takeIf { !it.isEmpty }?.let { BackupSecrets.forThisPhone(it) }
        val secretsFile = File(sharedPrefsDir, SECRETS)
        // 换回去时，上次恢复要是动过配对和登录，也一起换回来
        val undoPrivate = undoPrivateDir.takeIf { !keepUndo && it.isDirectory }
        val local = (undoPrivate?.let { File(it, mainPrefs.name) } ?: mainPrefs).takeIf { it.isFile }?.readBytes()
        val secretXml = when {
            fresh != null && fresh.keys.isNotEmpty() ->
                PrefsBackup.withStrings(secretsFile.takeIf { it.isFile }?.readBytes(), fresh.keys)
            undoPrivate != null -> File(undoPrivate, SECRETS).takeIf { it.isFile }?.readBytes() ?: PrefsBackup.withStrings(null, emptyMap())
            else -> null
        }
        ZipInputStream(src).use { zipStream ->
            withTempDir { tempDir ->
                val extracted = ImportedDictBackup.extractZipSafely(zipStream, tempDir)
                val metadataFile = extracted.find { it.name == "metadata.json" && it.isFile }
                    ?: errorRuntime(R.string.exception_user_data_metadata)
                val metadata = runCatching { json.decodeFromString<Metadata>(metadataFile.readText()) }
                    .getOrElse { errorRuntime(R.string.exception_user_data_metadata) }
                if (metadata.packageName != BuildConfig.APPLICATION_ID)
                    errorRuntime(R.string.exception_user_data_package_name_mismatch)
                val external = File(tempDir, "external")
                // 旧版备份里可能带着设备号和编译结果
                File(external, "data/rime/installation.yaml").delete()
                File(external, "data/rime/build").deleteRecursively()
                val restoreMode = ImportedDictBackup.resolveRestoreMode(metadata.includesImportedDicts, external)
                if (restoreMode == ImportedDictBackup.RestoreMode.PRESERVE_LOCAL) {
                    // 未包含手动导入词库：忽略并移除任何夹带项，保护本机现有词库、分类与派生包
                    ImportedDictBackup.stripImportedDicts(external)
                } else {
                    ImportedDictBackup.stripImportedDictTemps(external)
                }
                File(tempDir, "shared_prefs/${mainPrefs.name}").takeIf { it.isFile }?.let { f ->
                    f.writeBytes(PrefsBackup.merge(f.readBytes(), local, fresh?.sync, dropSync = !keepUndo && undoNoSync.isFile))
                }
                // 放不下就一个字节都不动，比换到一半再退回来安全
                val size = tempDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                requireSpace(size)
                File(tempDir, "shared_prefs/$SECRETS").delete()
                // 备份没问题、也放得下，才存现在的样子：选错了文件不能把上一份冲掉
                if (keepUndo) {
                    val again = halfway
                    // 万一要退回去，那份也得解得开
                    saveUndo { f -> requireSpace(size + ZipFile(f).use { z -> z.entries().asSequence().sumOf { maxOf(it.size, 0L) } }) }
                    if (fresh != null && !(again && undoPrivateDir.isDirectory)) {
                        undoPrivateDir.mkdirs()
                        if (mainPrefs.isFile) mainPrefs.copyTo(File(undoPrivateDir, mainPrefs.name), overwrite = true)
                        if (secretsFile.isFile) secretsFile.copyTo(File(undoPrivateDir, SECRETS), overwrite = true)
                    }
                    if (!again && fresh == null && (local == null || !PrefsBackup.hasSync(local))) undoNoSync.createNewFile()
                }
                halfwayMark.createNewFile()
                onReplace()
                val databases = File(tempDir, "databases")
                if (File(databases, "clbdb").isFile) {
                    // 数据库和它的日志文件要一起换，留下旧日志会把新的弄坏
                    ClipboardManager.closeForRestore()
                    dataBasesDir.listFiles { f -> f.name.startsWith("clbdb") }?.forEach { it.delete() }
                }
                copyDir(databases, dataBasesDir)
                if (restoreMode != ImportedDictBackup.RestoreMode.PRESERVE_LOCAL) {
                    // 恢复会替换整个目录，旧同步记录不能把备份中缺少的词库当成主动删除。
                    appContext.filesDir.listFiles { _, name ->
                        name.startsWith("ifboard_settings_sync") && name.endsWith("_imported_dicts.json")
                    }?.forEach { check(it.delete()) { "无法重置词库同步记录" } }
                    ImportedDictBackup.clearImportedDicts(externalDir)
                }
                copyDir(external, externalDir)
                WanxiangDict.dropIfMissing(appContext)
                // 恢复的配置可能比编译结果旧，删掉编译结果让引擎重新准备
                File(externalDir, "data/rime/build").deleteRecursively()
                // 忘掉「上次同步到哪里」：下次同步时逐个文件比新旧，新的留下
                val drop = SYNC_STATES + appContext.filesDir.listFiles { _, name -> name.startsWith("ifboard_settings_sync_self_") }
                    .orEmpty().map { it.name }
                drop.forEach { File(appContext.filesDir, it).delete() }
                // keep importing recently_used for backwords compatibility
                copyDir(File(tempDir, "recently_used"), recentlyUsedDir)
                PendingRestore.prepare(appContext.filesDir) { dir ->
                    val prefs = File(dir, PendingRestore.PREFS).apply { mkdirs() }
                    copyDir(File(tempDir, "shared_prefs"), prefs)
                    if (secretXml != null) File(prefs, SECRETS).writeBytes(secretXml)
                    putLearned(File(tempDir, "files"), dir, drop, offerDownloads = keepUndo)
                }
                // 换回去了就用完了。留着的话，以后重新配对过、再点一次「换回」会把配对也冲掉
                if (!keepUndo) {
                    undoPrivateDir.deleteRecursively()
                    undoNoSync.delete()
                }
                halfwayMark.delete()
                metadata
            }
        }
    }

    /** 联想、滑行这些也等启动时再换：旧进程收起键盘时会把它手上的存一遍 */
    private fun putLearned(from: File, dir: File, drop: List<String>, offerDownloads: Boolean) {
        val gone = drop.toMutableList()
        val files = File(dir, PendingRestore.FILES).apply { mkdirs() }
        gone += listOf(Redownload.FILE, Redownload.FRESH)
        if (from.isDirectory) for (name in learnedFiles) {
            val f = File(from, name)
            if (f.isFile) f.copyTo(File(files, name)) else gone += name
        }
        val list = File(from, Redownload.FILE)
        if (offerDownloads && list.isFile && list.length() > 0) {
            list.copyTo(File(files, Redownload.FILE))
            File(files, Redownload.FRESH).createNewFile()
        }
        File(dir, PendingRestore.DROP).writeText(gone.joinToString("\n"))
    }
}
