/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 手动导入拼音词库的云端双向增量同步（独立命名空间、含分类/自定义编码/启停状态）。
 *
 * 远端布局（复用现有 SettingsSync.RemoteStore 与同步通道）：
 *   <base>/_imported_dicts/manifest.json
 *   <base>/_imported_dicts/blobs/<sha256>.bin
 *
 * 设计要点：
 * - 独立开关 ifb_sync_imported_dicts，默认关闭，本地私有，不参与设置同步。
 * - 内容寻址 blob（64 位小写 hex + .bin），天然免疫路径穿越与特殊字符编码问题，改分类/启停零二进制流量。
 * - 优先非破坏性三方双向增量合并：字段级合并 dict / codes / enabled / customCategory。
 * - 墓碑机制防止删除后复活，且支持删除后用户主动重新导入。
 * - 严格防护清空同名库、重复导入（.dict 与 .dict.disable 并存/大小写冲突）、越界写文件与无限下载。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import androidx.preference.PreferenceManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.data.pinyin.dict.LibIMEDictionary
import org.fcitx.fcitx5.android.data.pinyin.dict.PinyinDictionary
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ImportedDictSync {

    /** 独立同步开关（默认 SharedPreferences，默认关闭，本地私有不参与设置同步） */
    const val PREF_ENABLED = "ifb_sync_imported_dicts"
    const val DEFAULT_ENABLED = false

    /** 独立同步状态记录（本地私有，不影响 IfboardSync 的全局上次同步时间） */
    const val PREF_LAST_SYNC = "ifb_sync_imported_dicts_last"
    const val PREF_LAST_VIA = "ifb_sync_imported_dicts_via"

    /** 独立云端命名空间（以 _ 开头，自动避开 Rime 设备目录扫描） */
    const val NAMESPACE_DIR = "_imported_dicts"
    const val MANIFEST_FILE = "manifest.json"
    const val BLOBS_DIR = "blobs"

    /** 明确硬限额：兼顾 Cloudflare 中转单文件 16 MB 限制、内存安全与防无限下载 */
    const val MAX_MANIFEST_BYTES = 2 * 1024 * 1024
    const val MAX_DICT_FILE_BYTES = 12L * 1024 * 1024
    const val MAX_CODES_FILE_BYTES = 4L * 1024 * 1024
    const val MAX_DICT_COUNT = 100
    const val MAX_TOMBSTONE_COUNT = 500
    const val MAX_TOTAL_DOWNLOAD_BYTES = 64L * 1024 * 1024
    const val MAX_TOTAL_UPLOAD_BYTES = 64L * 1024 * 1024
    const val MAX_DOWNLOAD_OPS_PER_SYNC = 80
    const val MAX_BACKUPS_PER_DICT = 3

    private val DICT_EXT = PinyinDictionary.Type.LibIME.ext
    private val DISABLE_SUFFIX = ".${DICT_EXT}.${LibIMEDictionary.DISABLE}"
    private val ENABLE_SUFFIX = ".$DICT_EXT"
    private val CODES_SUFFIX = ".${UserDicts.CODES_EXT}"

    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    private val BLOB_NAME_REGEX = Regex("^[0-9a-f]{64}\\.bin$")
    private val RESERVED_NAMES = setOf(
        "ifb_dict_meta",
        "ifb_dict_meta.json",
        "ifb_dict_bundle",
        "ifb_dict_bundle.json",
        "manifest",
        "manifest.json",
        "blobs"
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    data class Limits(
        val maxManifestBytes: Int = MAX_MANIFEST_BYTES,
        val maxDictFileBytes: Long = MAX_DICT_FILE_BYTES,
        val maxCodesFileBytes: Long = MAX_CODES_FILE_BYTES,
        val maxDictCount: Int = MAX_DICT_COUNT,
        val maxTombstoneCount: Int = MAX_TOMBSTONE_COUNT,
        val maxTotalDownloadBytes: Long = MAX_TOTAL_DOWNLOAD_BYTES,
        val maxTotalUploadBytes: Long = MAX_TOTAL_UPLOAD_BYTES,
        val maxDownloadOpsPerSync: Int = MAX_DOWNLOAD_OPS_PER_SYNC,
        val maxBackupsPerDict: Int = MAX_BACKUPS_PER_DICT
    )

    @Serializable
    data class RemoteManifest(
        val version: Int = 1,
        val updatedAtMs: Long = 0L,
        val dicts: Map<String, RemoteDictEntry> = emptyMap()
    )

    @Serializable
    data class RemoteDictEntry(
        val name: String,
        val revision: Long = 1L,
        val deleted: Boolean = false,
        val deletedAtMs: Long = 0L,
        val deletedBy: String = "",
        /** 词库本体 .dict 的 SHA-256（墓碑也保留删除前的 sha256，便于识别旧副本防复活） */
        val dictSha256: String = "",
        val dictSize: Long = 0L,
        val dictBlob: String = "",
        /** 自定义编码 .codes 的 SHA-256（没有自定义编码时为空字符串） */
        val codesSha256: String = "",
        val codesSize: Long = 0L,
        val codesBlob: String = "",
        val enabled: Boolean = true,
        val customCategory: String? = null,
        val contentUpdatedAtMs: Long = 0L,
        val codesUpdatedAtMs: Long = 0L,
        val enabledUpdatedAtMs: Long = 0L,
        val categoryUpdatedAtMs: Long = 0L,
        val updatedAtMs: Long = 0L,
        val updatedBy: String = ""
    )

    @Serializable
    data class LocalState(
        val version: Int = 1,
        val dicts: Map<String, LocalDictRecord> = emptyMap()
    )

    @Serializable
    data class LocalDictRecord(
        val name: String,
        val revision: Long = 0L,
        val deleted: Boolean = false,
        val deletedAtMs: Long = 0L,
        val dictSha256: String = "",
        val dictSize: Long = 0L,
        val dictMtimeMs: Long = 0L,
        val codesSha256: String = "",
        val codesSize: Long = 0L,
        val codesMtimeMs: Long = 0L,
        val enabled: Boolean = true,
        val customCategory: String? = null,
        val updatedAtMs: Long = 0L
    )

    data class SyncResult(
        val uploaded: Int = 0,
        val downloaded: Int = 0,
        val deleted: Int = 0,
        val metadataUpdated: Int = 0,
        val backedUp: Int = 0,
        val skipped: Int = 0,
        /** 本机磁盘文件或分类元数据是否发生变化 */
        val changedLocal: Boolean = false,
        /** 词库本体、自定义编码或启停是否变化（需要重载 Fcitx/Rime 引擎） */
        val needsEngineReload: Boolean = false,
        val warnings: List<String> = emptyList(),
        val via: String = ""
    ) {
        fun warningSummary(): String? = when {
            warnings.isEmpty() -> null
            warnings.size == 1 -> warnings.first()
            else -> "${warnings.first()}（另有 ${warnings.size - 1} 项提示）"
        }

        fun formatSummary(viaLabel: String = via): String = buildString {
            append("导入词库已同步")
            if (viaLabel.isNotBlank()) append("（经 ").append(viaLabel).append("）")
            append("：")
            val parts = ArrayList<String>(4)
            if (uploaded > 0) parts += "上传 $uploaded 个"
            if (downloaded > 0) parts += "拉取 $downloaded 个"
            if (deleted > 0) parts += "删除 $deleted 个"
            if (metadataUpdated > 0) parts += "更新状态/分类 $metadataUpdated 个"
            if (parts.isEmpty()) append("已是最新") else append(parts.joinToString("，"))
            if (skipped > 0) append("，跳过 $skipped 个")
            warningSummary()?.let { append("；").append(it) }
        }
    }

    internal data class LocalDictSnapshot(
        val name: String,
        val dictFile: File,
        val enabled: Boolean,
        val dictSize: Long,
        val dictMtimeMs: Long,
        val dictSha256: String,
        val codesFile: File,
        val codesPresent: Boolean,
        val codesSize: Long,
        val codesMtimeMs: Long,
        val codesSha256: String,
        val customCategory: String?,
        val metaMtimeMs: Long,
        val hasDuplicateToggleFile: Boolean = false,
        val dictOversized: Boolean = false,
        val codesOversized: Boolean = false
    ) {
        val isDictEmpty: Boolean get() = dictSize <= 0L
        val latestContentMtimeMs: Long
            get() = maxOf(dictMtimeMs, if (codesPresent) codesMtimeMs else 0L)
        val latestMetaMtimeMs: Long
            get() = maxOf(dictMtimeMs, metaMtimeMs)
    }

    // ---------------------------------------------------------------- Android 偏好设置封装（本地私有）

    fun isEnabled(ctx: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(ctx.applicationContext)
            .getBoolean(PREF_ENABLED, DEFAULT_ENABLED)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(ctx.applicationContext)
            .edit().putBoolean(PREF_ENABLED, enabled).apply()
    }

    fun lastSyncTime(ctx: Context): Long =
        PreferenceManager.getDefaultSharedPreferences(ctx.applicationContext)
            .getLong(PREF_LAST_SYNC, 0L)

    fun lastSyncVia(ctx: Context): String? =
        PreferenceManager.getDefaultSharedPreferences(ctx.applicationContext)
            .getString(PREF_LAST_VIA, null)

    fun recordLastSync(ctx: Context, via: String, timeMs: Long = System.currentTimeMillis()) {
        PreferenceManager.getDefaultSharedPreferences(ctx.applicationContext)
            .edit()
            .putLong(PREF_LAST_SYNC, timeMs)
            .putString(PREF_LAST_VIA, via)
            .apply()
    }

    // ---------------------------------------------------------------- 安全校验与基础工具（纯 JVM）

    fun isValidDictName(name: String): Boolean {
        if (name.isEmpty() || name.length > 80) return false
        if (name != name.trim()) return false
        if (name == "." || name == ".." || name.startsWith('.') || name.endsWith('.')) return false
        if (name.contains('/') || name.contains('\\') || name.contains("..") || name.indexOf('\u0000') >= 0) {
            return false
        }
        if (name.lowercase(Locale.ROOT) in RESERVED_NAMES) return false
        return UserDictCatalog.sanitizeFileName(name) == name
    }

    fun isValidSha256(sha: String): Boolean = SHA256_REGEX.matches(sha)

    fun isValidBlobName(blob: String, expectedSha256: String): Boolean =
        BLOB_NAME_REGEX.matches(blob) && blob == "$expectedSha256.bin"

    fun normalizeCategory(category: String?): String? =
        category?.trim()?.takeIf {
            it.isNotEmpty() &&
                it.length <= 40 &&
                it != UserDictCatalog.CATEGORY_ALL &&
                it != UserDictCatalog.CATEGORY_BUILTIN &&
                it.none { ch -> ch.isISOControl() }
        }

    /** 严格校验目标文件必定位于 baseDir 直接子级，阻断路径穿越与符号链接逃逸 */
    internal fun resolveSafeChild(baseDir: File, fileName: String): File? {
        if (fileName.isEmpty() || fileName == "." || fileName == "..") return null
        if (fileName.contains('/') || fileName.contains('\\') || fileName.indexOf('\u0000') >= 0) return null
        val baseCanon = runCatching { baseDir.canonicalFile }.getOrNull() ?: return null
        val target = File(baseCanon, fileName)
        val targetCanon = runCatching { target.canonicalFile }.getOrNull() ?: return null
        if (targetCanon.parentFile != baseCanon) return null
        return target
    }

    internal fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    internal fun formatLimitMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0 && bytes % (1024L * 1024L) == 0L) {
            "${bytes / (1024L * 1024L)} MB"
        } else if (bytes >= 1024L * 1024L) {
            String.format(Locale.US, "%.1f MB", mb)
        } else if (bytes >= 1024L) {
            "${bytes / 1024L} KB"
        } else {
            "$bytes B"
        }
    }

    internal fun loadState(stateFile: File): MutableMap<String, LocalDictRecord> {
        if (!stateFile.isFile) return linkedMapOf()
        val text = runCatching { stateFile.readText(Charsets.UTF_8) }.getOrNull() ?: return linkedMapOf()
        val parsed = runCatching { json.decodeFromString(LocalState.serializer(), text) }.getOrNull()
            ?: return linkedMapOf()
        return parsed.dicts.toMutableMap()
    }

    internal fun saveState(stateFile: File, records: Map<String, LocalDictRecord>) {
        stateFile.parentFile?.mkdirs()
        val sorted = records.toSortedMap()
        val bytes = json.encodeToString(LocalState.serializer(), LocalState(version = 1, dicts = sorted))
            .toByteArray(Charsets.UTF_8)
        SettingsSync.writeAtomically(stateFile, bytes, 0L)
    }

    internal fun parseManifest(bytes: ByteArray, maxBytes: Int): RemoteManifest {
        if (bytes.size > maxBytes) {
            error("云端词库清单过大（超过 ${formatLimitMb(maxBytes.toLong())}），已中止同步")
        }
        val text = bytes.toString(Charsets.UTF_8)
        if (text.isBlank()) return RemoteManifest()
        return runCatching { json.decodeFromString(RemoteManifest.serializer(), text) }
            .getOrElse { error("云端词库清单格式异常，已中止同步，未改动本机词库") }
    }

    internal fun serializeManifest(manifest: RemoteManifest): ByteArray {
        val sorted = manifest.copy(dicts = manifest.dicts.toSortedMap())
        return json.encodeToString(RemoteManifest.serializer(), sorted).toByteArray(Charsets.UTF_8)
    }

    internal fun scanLocalDicts(
        dictDir: File,
        metaFile: File,
        metaStore: UserDictCatalog.MetaStore,
        limits: Limits,
        warnings: MutableList<String>
    ): Map<String, LocalDictSnapshot> {
        check(dictDir.isDirectory) { "无法访问本机词库目录" }
        val metas = metaStore.readAll()
        val metaMtime = if (metaFile.isFile) metaFile.lastModified() else 0L
        val files = dictDir.listFiles() ?: error("无法读取本机词库列表")

        // 按词库名分组，防止 .dict 与 .dict.disable 同时残留导致重复导入
        val grouped = linkedMapOf<String, MutableList<Pair<File, Boolean>>>()
        for (f in files) {
            if (!f.isFile || !f.canRead()) continue
            val fn = f.name
            val parsed: Pair<String, Boolean>? = when {
                fn.endsWith(DISABLE_SUFFIX) -> fn.removeSuffix(DISABLE_SUFFIX) to false
                fn.endsWith(ENABLE_SUFFIX) -> fn.removeSuffix(ENABLE_SUFFIX) to true
                else -> null
            }
            if (parsed == null) continue
            val (name, enabled) = parsed
            if (!isValidDictName(name)) {
                warnings += "跳过非法名称的本机词库「$name」"
                continue
            }
            grouped.getOrPut(name) { ArrayList(1) }.add(f to enabled)
        }

        val out = linkedMapOf<String, LocalDictSnapshot>()
        val seenLower = HashMap<String, String>()

        for ((name, candidates) in grouped.toSortedMap()) {
            val lower = name.lowercase(Locale.ROOT)
            val prevName = seenLower.putIfAbsent(lower, name)
            if (prevName != null && prevName != name) {
                warnings += "跳过本机词库「$name」：与「$prevName」仅大小写不同，避免冲突"
                continue
            }
            // 同名词库同时存在启用/停用文件时，优先选择非空、启用、较新的那份，避免重复
            val chosen = candidates.sortedWith(
                compareByDescending<Pair<File, Boolean>> { it.first.length() > 0L }
                    .thenByDescending { it.second }
                    .thenByDescending { it.first.lastModified() }
            ).first()
            val dictFile = chosen.first
            val enabled = chosen.second
            val dictSize = dictFile.length()
            val dictOversized = dictSize > limits.maxDictFileBytes
            val dictSha = if (dictSize > 0L && !dictOversized) sha256File(dictFile) else ""

            val codesFile = resolveSafeChild(dictDir, "$name$CODES_SUFFIX") ?: File(dictDir, "$name$CODES_SUFFIX")
            val codesPresent = codesFile.isFile && codesFile.canRead() && codesFile.length() > 0L
            val codesSize = if (codesPresent) codesFile.length() else 0L
            val codesOversized = codesPresent && codesSize > limits.maxCodesFileBytes
            val codesSha = if (codesPresent && !codesOversized) sha256File(codesFile) else ""

            out[name] = LocalDictSnapshot(
                name = name,
                dictFile = dictFile,
                enabled = enabled,
                dictSize = dictSize,
                dictMtimeMs = dictFile.lastModified(),
                dictSha256 = dictSha,
                codesFile = codesFile,
                codesPresent = codesPresent,
                codesSize = codesSize,
                codesMtimeMs = if (codesPresent) codesFile.lastModified() else 0L,
                codesSha256 = codesSha,
                customCategory = normalizeCategory(metas[name]?.customCategory),
                metaMtimeMs = metaMtime,
                hasDuplicateToggleFile = candidates.size > 1,
                dictOversized = dictOversized,
                codesOversized = codesOversized
            )
        }
        return out
    }

    // ---------------------------------------------------------------- 核心双向增量同步入口（纯 JVM 可单测）

    fun sync(
        dictDir: File,
        stateFile: File,
        backupDir: File,
        store: SettingsSync.RemoteStore,
        baseDir: String,
        deviceId: String,
        nowMs: Long = System.currentTimeMillis(),
        limits: Limits = Limits()
    ): SyncResult {
        // 整个目录丢失或临时不可用时，不能把空扫描误判成用户逐个删除。
        val hadDirectory = dictDir.isDirectory
        if (!hadDirectory) check(dictDir.mkdirs()) { "无法创建本机词库目录" }
        if (!hadDirectory && stateFile.exists()) check(stateFile.delete()) { "无法重置词库同步记录" }
        val metaFile = File(dictDir, UserDictCatalog.META_FILE)
        val metaStore = UserDictCatalog.MetaStore(metaFile)
        val warnings = ArrayList<String>()

        val rootDir = "$baseDir/$NAMESPACE_DIR"
        val blobsDir = "$rootDir/$BLOBS_DIR"
        val manifestPath = "$rootDir/$MANIFEST_FILE"

        val remoteManifestBlob = store.getWithMeta(manifestPath)
        val remoteManifest = if (remoteManifestBlob != null) {
            parseManifest(remoteManifestBlob.bytes, limits.maxManifestBytes)
        } else {
            RemoteManifest()
        }

        val state = loadState(stateFile)
        val localMap = scanLocalDicts(dictDir, metaFile, metaStore, limits, warnings)

        // 本地与云端均无任何词库且无历史记录时直接返回，不产生额外目录请求
        if (localMap.isEmpty() && remoteManifest.dicts.isEmpty() && state.isEmpty()) {
            return SyncResult(warnings = warnings)
        }

        val nextRemoteDicts = LinkedHashMap<String, RemoteDictEntry>()
        val oldReferencedBlobs = collectReferencedBlobs(remoteManifest.dicts.values)
        val sanitizedRemote = LinkedHashMap<String, RemoteDictEntry>()

        // 校验远端清单中的每一项（阻断非法词库名与非法 blob 路径）
        for ((rawKey, entry) in remoteManifest.dicts) {
            val name = entry.name.ifBlank { rawKey }
            if (rawKey != name || !isValidDictName(name)) {
                warnings += "忽略云端非法名称词库「$rawKey」"
                continue
            }
            if (!entry.deleted) {
                if (!isValidSha256(entry.dictSha256) || !isValidBlobName(entry.dictBlob, entry.dictSha256) || entry.dictSize <= 0L) {
                    warnings += "忽略云端损坏词库「$name」"
                    continue
                }
                if (entry.codesSha256.isNotEmpty() &&
                    (!isValidSha256(entry.codesSha256) || !isValidBlobName(entry.codesBlob, entry.codesSha256) || entry.codesSize <= 0L)
                ) {
                    warnings += "忽略云端编码信息异常的词库「$name」"
                    continue
                }
            }
            val cleaned = entry.copy(
                name = name,
                customCategory = normalizeCategory(entry.customCategory)
            )
            sanitizedRemote[name] = cleaned
            nextRemoteDicts[name] = cleaned
        }

        val allNames = (localMap.keys + sanitizedRemote.keys + state.keys).toSortedSet()
        val localLowerToName = localMap.keys.associateBy { it.lowercase(Locale.ROOT) }
        val acceptedLowerNames = HashSet<String>()

        var uploaded = 0
        var downloaded = 0
        var deleted = 0
        var metadataUpdated = 0
        var backedUp = 0
        var skipped = 0
        var changedLocal = false
        var needsEngineReload = false
        var stateDirty = false
        var manifestDirty = false
        var dirsPrepared = false
        val pendingManifestState = LinkedHashMap<String, LocalDictRecord>()

        var downloadedBytes = 0L
        var uploadedBytes = 0L
        var downloadOps = 0
        var liveProcessedCount = 0
        val downloadedBlobCache = HashMap<String, ByteArray>()
        val uploadedBlobsThisRound = HashSet<String>()
        val cloud = store as? CloudStore

        fun ensureRemoteDirs() {
            if (dirsPrepared) return
            store.mkcol(baseDir)
            store.mkcol(rootDir)
            store.mkcol(blobsDir)
            dirsPrepared = true
        }

        fun uploadBlobIfNeeded(sha256: String, file: File, label: String, maxFileBytes: Long): String? {
            val size = file.length()
            if (size <= 0L) {
                warnings += "跳过空文件「$label」，防止覆盖同名词库"
                return null
            }
            if (size > maxFileBytes) {
                warnings += "「$label」超过单文件上限（${formatLimitMb(maxFileBytes)}），已跳过"
                return null
            }
            val blobName = "$sha256.bin"
            val remotePath = "$blobsDir/$blobName"
            // 已存在相同内容寻址 blob 时免重复上传
            if (blobName in uploadedBlobsThisRound ||
                blobName in oldReferencedBlobs ||
                cloud?.entry(remotePath)?.sha256 == sha256
            ) {
                uploadedBlobsThisRound += blobName
                return blobName
            }
            if (uploadedBytes + size > limits.maxTotalUploadBytes) {
                warnings += "单次同步上传流量已达上限（${formatLimitMb(limits.maxTotalUploadBytes)}），「$label」将在下次同步继续"
                return null
            }
            val bytes = file.readBytes()
            if (bytes.isEmpty() || SettingsSync.sha256Hex(bytes) != sha256) {
                warnings += "「$label」在读取期间发生变化或无效，已跳过本次上传"
                return null
            }
            ensureRemoteDirs()
            store.put(remotePath, bytes, "application/octet-stream")
            uploadedBytes += bytes.size
            uploadedBlobsThisRound += blobName
            return blobName
        }

        fun downloadBlobChecked(
            blobName: String,
            expectedSha256: String,
            expectedSize: Long,
            maxFileBytes: Long,
            label: String
        ): ByteArray? {
            if (!isValidSha256(expectedSha256) || !isValidBlobName(blobName, expectedSha256)) {
                warnings += "「$label」远端路径校验失败，已跳过"
                return null
            }
            if (expectedSize <= 0L) {
                warnings += "「$label」远端文件为空，已拒绝下载"
                return null
            }
            if (expectedSize > maxFileBytes) {
                warnings += "「$label」超过单文件上限（${formatLimitMb(maxFileBytes)}），已跳过"
                return null
            }
            downloadedBlobCache[blobName]?.let { return it }
            if (downloadOps >= limits.maxDownloadOpsPerSync) {
                warnings += "单次同步下载次数已达上限（${limits.maxDownloadOpsPerSync} 次），「$label」将在下次同步继续"
                return null
            }
            if (downloadedBytes + expectedSize > limits.maxTotalDownloadBytes) {
                warnings += "单次同步下载流量已达上限（${formatLimitMb(limits.maxTotalDownloadBytes)}），「$label」将在下次同步继续"
                return null
            }
            downloadOps++
            val blob = store.getWithMeta("$blobsDir/$blobName")
            if (blob == null || blob.bytes.isEmpty()) {
                warnings += "「$label」云端数据缺失或为空，已保留本机状态"
                return null
            }
            if (blob.bytes.size.toLong() > maxFileBytes) {
                warnings += "「$label」实际大小超过单文件上限（${formatLimitMb(maxFileBytes)}），已拒绝写入"
                return null
            }
            if (downloadedBytes + blob.bytes.size.toLong() > limits.maxTotalDownloadBytes) {
                warnings += "单次同步下载流量已达上限（${formatLimitMb(limits.maxTotalDownloadBytes)}），「$label」将在下次同步继续"
                return null
            }
            if (expectedSize > 0L && blob.bytes.size.toLong() != expectedSize) {
                warnings += "「$label」大小校验不一致，已拒绝写入"
                return null
            }
            if (SettingsSync.sha256Hex(blob.bytes) != expectedSha256) {
                warnings += "「$label」完整性校验失败（哈希不匹配），已拒绝写入"
                return null
            }
            downloadedBytes += blob.bytes.size
            downloadedBlobCache[blobName] = blob.bytes
            return blob.bytes
        }

        fun applyLocalWrite(
            name: String,
            dictBytes: ByteArray?,
            codesBytes: ByteArray?,
            removeCodes: Boolean,
            targetEnabled: Boolean,
            targetCategory: String?,
            backupLocalFirst: Boolean,
            existingLocal: LocalDictSnapshot?
        ): Pair<File, File?>? {
            val enableFile = resolveSafeChild(dictDir, "$name$ENABLE_SUFFIX")
            val disableFile = resolveSafeChild(dictDir, "$name$DISABLE_SUFFIX")
            val codesTarget = resolveSafeChild(dictDir, "$name$CODES_SUFFIX")
            if (enableFile == null || disableFile == null || codesTarget == null) {
                warnings += "「$name」本机路径校验失败，已拒绝写入"
                return null
            }
            val activeTarget = if (targetEnabled) enableFile else disableFile
            val inactiveTarget = if (targetEnabled) disableFile else enableFile

            if (backupLocalFirst && existingLocal != null && !existingLocal.isDictEmpty) {
                if (!backupLocalDict(backupDir, name, existingLocal, nowMs, limits.maxBackupsPerDict)) {
                    warnings += "「$name」备份失败，已跳过覆盖"
                    return null
                }
                backedUp++
            }

            if (dictBytes != null) {
                if (dictBytes.isEmpty()) {
                    warnings += "拒绝用空内容覆写词库「$name」"
                    return null
                }
                writeAtomicallySafe(dictDir, activeTarget, dictBytes)
                // 清理相反启停状态的旧文件，严防同名词库双份并存
                if (inactiveTarget.exists()) inactiveTarget.delete()
            } else {
                // 仅切换启停状态，原地重命名并确保不会留双份
                val src = when {
                    activeTarget.isFile -> activeTarget
                    inactiveTarget.isFile -> inactiveTarget
                    else -> existingLocal?.dictFile
                }
                if (src == null || !src.isFile) {
                    warnings += "词库「$name」本机文件不存在，无法切换启停状态"
                    return null
                }
                if (src != activeTarget) {
                    if (activeTarget.exists()) activeTarget.delete()
                    if (!src.renameTo(activeTarget)) {
                        writeAtomicallySafe(dictDir, activeTarget, src.readBytes())
                        src.delete()
                    }
                }
                if (inactiveTarget.exists()) inactiveTarget.delete()
            }

            if (codesBytes != null) {
                if (codesBytes.isEmpty()) {
                    if (codesTarget.exists()) codesTarget.delete()
                } else {
                    writeAtomicallySafe(dictDir, codesTarget, codesBytes)
                }
            } else if (removeCodes && codesTarget.exists()) {
                codesTarget.delete()
            }

            metaStore.setCustomCategory(name, normalizeCategory(targetCategory))
            return activeTarget to codesTarget.takeIf { it.isFile && it.length() > 0L }
        }

        fun deleteLocalDict(name: String, existingLocal: LocalDictSnapshot?): Boolean {
            val enableFile = resolveSafeChild(dictDir, "$name$ENABLE_SUFFIX")
            val disableFile = resolveSafeChild(dictDir, "$name$DISABLE_SUFFIX")
            val codesTarget = resolveSafeChild(dictDir, "$name$CODES_SUFFIX")
            if (enableFile == null || disableFile == null || codesTarget == null) {
                warnings += "「$name」路径校验失败，跳过本机删除"
                return false
            }
            if (existingLocal == null ||
                !backupLocalDict(backupDir, name, existingLocal, nowMs, limits.maxBackupsPerDict)) {
                warnings += "「$name」备份失败，已跳过删除"
                return false
            }
            backedUp++
            for (file in listOf(codesTarget, disableFile, enableFile)) {
                if (file.exists() && !file.delete()) {
                    warnings += "「$name」删除失败，已保留备份"
                    return false
                }
            }
            metaStore.remove(name)
            return true
        }

        try {
            for (name in allNames) {
                val local = localMap[name]
                val remote = sanitizedRemote[name]
                val base = state[name]

                val localLive = local != null && !local.isDictEmpty
                val remoteLive = remote != null && !remote.deleted
                val remoteTombstone = remote != null && remote.deleted
                val baseLive = base != null && !base.deleted
                val baseTombstone = base != null && base.deleted

                // 跳过本机无效/超限文件（但不阻断远端有效词库修复本机 0 字节损坏文件）
                if (local != null && local.dictOversized) {
                    warnings += "本机词库「$name」超过单文件上限（${formatLimitMb(limits.maxDictFileBytes)}），已跳过同步"
                    skipped++
                    continue
                }
                if (local != null && local.codesOversized) {
                    warnings += "本机词库「$name」自定义编码超过上限（${formatLimitMb(limits.maxCodesFileBytes)}），已跳过同步"
                    skipped++
                    continue
                }
                if (local != null && local.isDictEmpty && !remoteLive) {
                    warnings += "本机词库「$name」为空文件，已跳过同步以防清空同名库"
                    skipped++
                    continue
                }

                // 活跃词库数量限额（避免异常海量词库拖垮设备）
                val isPotentiallyLive = localLive || remoteLive
                if (isPotentiallyLive) {
                    val lower = name.lowercase(Locale.ROOT)
                    val collisionLocal = localLowerToName[lower]
                    if (local == null && collisionLocal != null && collisionLocal != name) {
                        warnings += "跳过云端词库「$name」：与本机「$collisionLocal」仅大小写不同，避免覆盖"
                        skipped++
                        continue
                    }
                    if (!acceptedLowerNames.add(lower)) {
                        warnings += "跳过词库「$name」：与其他词库仅大小写不同，避免冲突"
                        skipped++
                        continue
                    }
                    if (liveProcessedCount >= limits.maxDictCount) {
                        warnings += "词库数量超过单次同步上限（${limits.maxDictCount} 个），已跳过「$name」"
                        skipped++
                        continue
                    }
                    liveProcessedCount++
                }

                when {
                    // 情况 A：本机存活，远端不存在 -> 上传（含初次同步或删后重导或远端丢失恢复）
                    localLive && remote == null -> {
                        val d = local!!
                        val dictBlob = uploadBlobIfNeeded(d.dictSha256, d.dictFile, name, limits.maxDictFileBytes)
                        if (dictBlob == null) {
                            skipped++
                            continue
                        }
                        val codesBlob = if (d.codesPresent) {
                            val b = uploadBlobIfNeeded(d.codesSha256, d.codesFile, "$name(编码)", limits.maxCodesFileBytes)
                            if (b == null) {
                                skipped++
                                continue
                            }
                            b
                        } else ""
                        val rev = (base?.revision ?: 0L) + 1L
                        val entry = RemoteDictEntry(
                            name = name,
                            revision = rev,
                            deleted = false,
                            dictSha256 = d.dictSha256,
                            dictSize = d.dictSize,
                            dictBlob = dictBlob,
                            codesSha256 = d.codesSha256,
                            codesSize = d.codesSize,
                            codesBlob = codesBlob,
                            enabled = d.enabled,
                            customCategory = d.customCategory,
                            contentUpdatedAtMs = d.dictMtimeMs.takeIf { it > 0L } ?: nowMs,
                            codesUpdatedAtMs = d.codesMtimeMs.takeIf { it > 0L } ?: nowMs,
                            enabledUpdatedAtMs = d.dictMtimeMs.takeIf { it > 0L } ?: nowMs,
                            categoryUpdatedAtMs = d.metaMtimeMs.takeIf { it > 0L } ?: nowMs,
                            updatedAtMs = nowMs,
                            updatedBy = deviceId
                        )
                        nextRemoteDicts[name] = entry
                        manifestDirty = true
                        // 清理本机重复启停残留文件
                        if (d.hasDuplicateToggleFile) {
                            val other = resolveSafeChild(dictDir, if (d.enabled) "$name$DISABLE_SUFFIX" else "$name$ENABLE_SUFFIX")
                            other?.takeIf { it.exists() }?.delete()
                        }
                        pendingManifestState[name] = recordFromLocal(d, rev, nowMs)
                        uploaded++
                    }

                    // 情况 B：本机不存在（或 0 字节损坏空文件），远端存活
                    !localLive && remoteLive -> {
                        val r = remote!!
                        val localCorruptedEmpty = local != null && local.isDictEmpty
                        val remoteChanged = baseLive && isRemoteChanged(r, base!!)

                        if (baseLive && !localCorruptedEmpty && !remoteChanged) {
                            // 本机曾同步过、远端未改动、现在本机已删除 -> 写入墓碑防止其他设备复活它
                            val rev = maxOf(r.revision, base!!.revision) + 1L
                            val tombstone = RemoteDictEntry(
                                name = name,
                                revision = rev,
                                deleted = true,
                                deletedAtMs = nowMs,
                                deletedBy = deviceId,
                                dictSha256 = r.dictSha256,
                                updatedAtMs = nowMs,
                                updatedBy = deviceId
                            )
                            nextRemoteDicts[name] = tombstone
                            manifestDirty = true
                            pendingManifestState[name] = LocalDictRecord(
                                name = name,
                                revision = rev,
                                deleted = true,
                                deletedAtMs = nowMs,
                                dictSha256 = r.dictSha256,
                                updatedAtMs = nowMs
                            )
                            deleted++
                        } else {
                            // 远端新增、本机是 0 字节损坏空文件、或远端在本机删除后有新更新（非破坏性优先保留新版）-> 下载
                            if (localCorruptedEmpty) {
                                warnings += "本机词库「$name」为空文件，已从云端恢复"
                            }
                            val dictBytes = downloadBlobChecked(
                                r.dictBlob, r.dictSha256, r.dictSize, limits.maxDictFileBytes, name
                            )
                            if (dictBytes == null) {
                                skipped++
                                continue
                            }
                            val codesBytes = if (r.codesSha256.isNotEmpty()) {
                                val cb = downloadBlobChecked(
                                    r.codesBlob, r.codesSha256, r.codesSize, limits.maxCodesFileBytes, "$name(编码)"
                                )
                                if (cb == null) {
                                    skipped++
                                    continue
                                }
                                cb
                            } else null
                            val written = applyLocalWrite(
                                name = name,
                                dictBytes = dictBytes,
                                codesBytes = codesBytes,
                                removeCodes = codesBytes == null,
                                targetEnabled = r.enabled,
                                targetCategory = r.customCategory,
                                backupLocalFirst = false,
                                existingLocal = local
                            )
                            if (written == null) {
                                skipped++
                                continue
                            }
                            val (writtenDict, writtenCodes) = written
                            state[name] = LocalDictRecord(
                                name = name,
                                revision = r.revision,
                                deleted = false,
                                dictSha256 = r.dictSha256,
                                dictSize = dictBytes.size.toLong(),
                                dictMtimeMs = writtenDict.lastModified(),
                                codesSha256 = r.codesSha256,
                                codesSize = writtenCodes?.length() ?: 0L,
                                codesMtimeMs = writtenCodes?.lastModified() ?: 0L,
                                enabled = r.enabled,
                                customCategory = r.customCategory,
                                updatedAtMs = r.updatedAtMs
                            )
                            stateDirty = true
                            changedLocal = true
                            needsEngineReload = true
                            downloaded++
                        }
                    }

                    // 情况 C：远端为墓碑，本机存活
                    localLive && remoteTombstone -> {
                        val d = local!!
                        val r = remote!!
                        val localModifiedSinceBase = baseLive && isLocalChanged(d, base!!)
                        val shouldResurrect = when {
                            // 1) 本机之前已同步过该墓碑，用户后来主动重新导入 -> 允许重生上传
                            baseTombstone -> true
                            // 2) 本机曾同步过、在删除后又本地更新了内容且时间晚于删除 -> 非破坏性保留新版
                            baseLive && localModifiedSinceBase && d.latestContentMtimeMs > r.deletedAtMs -> true
                            // 3) 本机从未同步过该词库，且内容与被删版本不同，或时间明确晚于删除 -> 非破坏性上传
                            base == null && (d.dictSha256 != r.dictSha256 || d.latestContentMtimeMs > r.deletedAtMs) -> true
                            else -> false
                        }

                        if (shouldResurrect) {
                            val dictBlob = uploadBlobIfNeeded(d.dictSha256, d.dictFile, name, limits.maxDictFileBytes)
                            if (dictBlob == null) {
                                skipped++
                                continue
                            }
                            val codesBlob = if (d.codesPresent) {
                                val b = uploadBlobIfNeeded(d.codesSha256, d.codesFile, "$name(编码)", limits.maxCodesFileBytes)
                                if (b == null) {
                                    skipped++
                                    continue
                                }
                                b
                            } else ""
                            val rev = maxOf(r.revision, base?.revision ?: 0L) + 1L
                            val entry = RemoteDictEntry(
                                name = name,
                                revision = rev,
                                deleted = false,
                                dictSha256 = d.dictSha256,
                                dictSize = d.dictSize,
                                dictBlob = dictBlob,
                                codesSha256 = d.codesSha256,
                                codesSize = d.codesSize,
                                codesBlob = codesBlob,
                                enabled = d.enabled,
                                customCategory = d.customCategory,
                                contentUpdatedAtMs = d.dictMtimeMs.takeIf { it > 0L } ?: nowMs,
                                codesUpdatedAtMs = d.codesMtimeMs.takeIf { it > 0L } ?: nowMs,
                                enabledUpdatedAtMs = d.dictMtimeMs.takeIf { it > 0L } ?: nowMs,
                                categoryUpdatedAtMs = d.metaMtimeMs.takeIf { it > 0L } ?: nowMs,
                                updatedAtMs = nowMs,
                                updatedBy = deviceId
                            )
                            nextRemoteDicts[name] = entry
                            manifestDirty = true
                            pendingManifestState[name] = recordFromLocal(d, rev, nowMs)
                            uploaded++
                        } else if (baseLive) {
                            // 本机曾同步过且未发生新修改 -> 跟随远端墓碑删除本机，防复活
                            if (!deleteLocalDict(name, d)) {
                                skipped++
                                continue
                            }
                            changedLocal = true
                            needsEngineReload = true
                            deleted++
                            state[name] = LocalDictRecord(
                                name = name,
                                revision = r.revision,
                                deleted = true,
                                deletedAtMs = r.deletedAtMs,
                                dictSha256 = r.dictSha256,
                                updatedAtMs = r.updatedAtMs
                            )
                            stateDirty = true
                        } else {
                            // 本机从未同步过，但持有与墓碑同哈希的旧副本 -> 不上传复活，也不强删本机
                            warnings += "词库「$name」已在其他设备删除，已跳过上传以防复活"
                            skipped++
                        }
                    }

                    // 情况 D：本机不存在，远端为墓碑 -> 稳态记录墓碑
                    !localLive && remoteTombstone -> {
                        val r = remote!!
                        val rec = LocalDictRecord(
                            name = name,
                            revision = r.revision,
                            deleted = true,
                            deletedAtMs = r.deletedAtMs,
                            dictSha256 = r.dictSha256,
                            updatedAtMs = r.updatedAtMs
                        )
                        if (state[name] != rec) {
                            state[name] = rec
                            stateDirty = true
                        }
                    }

                    // 情况 E：本机与远端均存活 -> 字段级三方双向增量合并
                    localLive && remoteLive -> {
                        val d = local!!
                        val r = remote!!

                        val sameDict = d.dictSha256 == r.dictSha256
                        val sameCodes = d.codesSha256 == r.codesSha256
                        val sameEnabled = d.enabled == r.enabled
                        val sameCategory = d.customCategory == r.customCategory

                        if (sameDict && sameCodes && sameEnabled && sameCategory) {
                            // 清理本机意外残留的双份启停文件
                            if (d.hasDuplicateToggleFile) {
                                val other = resolveSafeChild(dictDir, if (d.enabled) "$name$DISABLE_SUFFIX" else "$name$ENABLE_SUFFIX")
                                other?.takeIf { it.exists() }?.delete()
                            }
                            val rec = recordFromLocal(d, r.revision, r.updatedAtMs)
                            if (state[name] != rec) {
                                state[name] = rec
                                stateDirty = true
                            }
                            continue
                        }

                        // 1) 决策 dict 归属（LOCAL / REMOTE）
                        val localDictChanged = !baseLive || d.dictSha256 != base!!.dictSha256
                        val remoteDictChanged = !baseLive || r.dictSha256 != base!!.dictSha256
                        val dictConflict = !sameDict && localDictChanged && remoteDictChanged
                        val dictFromRemote = when {
                            sameDict -> false
                            !localDictChanged && remoteDictChanged -> true
                            localDictChanged && !remoteDictChanged -> false
                            else -> r.contentUpdatedAtMs.takeIf { it > 0L }?.let { it >= d.dictMtimeMs }
                                ?: (r.updatedAtMs >= d.dictMtimeMs)
                        }

                        // 2) 决策 codes 归属（若 dict 发生双端冲突，codes 随 dict 胜出方保持套件一致）
                        val localCodesChanged = !baseLive || d.codesSha256 != base!!.codesSha256
                        val remoteCodesChanged = !baseLive || r.codesSha256 != base!!.codesSha256
                        val codesFromRemote = when {
                            sameCodes -> false
                            dictConflict -> dictFromRemote
                            !baseLive -> when {
                                d.codesSha256.isEmpty() && r.codesSha256.isNotEmpty() -> true
                                d.codesSha256.isNotEmpty() && r.codesSha256.isEmpty() -> false
                                else -> r.codesUpdatedAtMs.takeIf { it > 0L }?.let { it >= d.codesMtimeMs }
                                    ?: (r.updatedAtMs >= d.codesMtimeMs)
                            }
                            !localCodesChanged && remoteCodesChanged -> true
                            localCodesChanged && !remoteCodesChanged -> false
                            else -> when {
                                // 双端冲突时优先保留非空编码（非破坏性）
                                d.codesSha256.isEmpty() && r.codesSha256.isNotEmpty() -> true
                                d.codesSha256.isNotEmpty() && r.codesSha256.isEmpty() -> false
                                else -> r.codesUpdatedAtMs.takeIf { it > 0L }?.let { it >= d.codesMtimeMs }
                                    ?: (r.updatedAtMs >= d.codesMtimeMs)
                            }
                        }

                        // 3) 决策 enabled 归属
                        val localEnabledChanged = !baseLive || d.enabled != base!!.enabled
                        val remoteEnabledChanged = !baseLive || r.enabled != base!!.enabled
                        val targetEnabled = when {
                            sameEnabled -> d.enabled
                            !localEnabledChanged && remoteEnabledChanged -> r.enabled
                            localEnabledChanged && !remoteEnabledChanged -> d.enabled
                            else -> {
                                val rTs = r.enabledUpdatedAtMs.takeIf { it > 0L } ?: r.updatedAtMs
                                if (rTs >= d.dictMtimeMs) r.enabled else d.enabled
                            }
                        }

                        // 4) 决策 customCategory 归属（首次无基线合并时优先保留非空分类）
                        val localCatChanged = !baseLive || d.customCategory != base!!.customCategory
                        val remoteCatChanged = !baseLive || r.customCategory != base!!.customCategory
                        val targetCategory = when {
                            sameCategory -> d.customCategory
                            !baseLive -> when {
                                d.customCategory == null && r.customCategory != null -> r.customCategory
                                d.customCategory != null && r.customCategory == null -> d.customCategory
                                else -> {
                                    val rTs = r.categoryUpdatedAtMs.takeIf { it > 0L } ?: r.updatedAtMs
                                    if (rTs >= d.latestMetaMtimeMs) r.customCategory else d.customCategory
                                }
                            }
                            !localCatChanged && remoteCatChanged -> r.customCategory
                            localCatChanged && !remoteCatChanged -> d.customCategory
                            else -> {
                                val rTs = r.categoryUpdatedAtMs.takeIf { it > 0L } ?: r.updatedAtMs
                                if (rTs >= d.latestMetaMtimeMs) r.customCategory else d.customCategory
                            }
                        }

                        val needDownloadDict = !sameDict && dictFromRemote
                        val needUploadDict = !sameDict && !dictFromRemote
                        val needDownloadCodes = !sameCodes && codesFromRemote && r.codesSha256.isNotEmpty()
                        val needRemoveLocalCodes = !sameCodes && codesFromRemote && r.codesSha256.isEmpty()
                        val needUploadCodes = !sameCodes && !codesFromRemote && d.codesPresent
                        val needToggleLocal = targetEnabled != d.enabled
                        val needCategoryLocal = targetCategory != d.customCategory

                        // 先完成所需下载，确保校验全部通过后再动本机文件
                        val downloadedDictBytes = if (needDownloadDict) {
                            val b = downloadBlobChecked(
                                r.dictBlob, r.dictSha256, r.dictSize, limits.maxDictFileBytes, name
                            )
                            if (b == null) {
                                skipped++
                                continue
                            }
                            b
                        } else null

                        val downloadedCodesBytes = if (needDownloadCodes) {
                            val b = downloadBlobChecked(
                                r.codesBlob, r.codesSha256, r.codesSize, limits.maxCodesFileBytes, "$name(编码)"
                            )
                            if (b == null) {
                                skipped++
                                continue
                            }
                            b
                        } else null

                        // 再完成所需上传
                        val finalDictSha = if (needDownloadDict) r.dictSha256 else d.dictSha256
                        val finalDictSize = if (needDownloadDict) downloadedDictBytes!!.size.toLong() else d.dictSize
                        val finalDictBlob = if (needUploadDict) {
                            val b = uploadBlobIfNeeded(d.dictSha256, d.dictFile, name, limits.maxDictFileBytes)
                            if (b == null) {
                                skipped++
                                continue
                            }
                            b
                        } else r.dictBlob

                        val finalCodesSha = if (codesFromRemote) r.codesSha256 else d.codesSha256
                        val finalCodesSize = when {
                            needDownloadCodes -> downloadedCodesBytes!!.size.toLong()
                            needRemoveLocalCodes -> 0L
                            codesFromRemote -> r.codesSize
                            else -> d.codesSize
                        }
                        val finalCodesBlob = when {
                            needUploadCodes -> {
                                val b = uploadBlobIfNeeded(d.codesSha256, d.codesFile, "$name(编码)", limits.maxCodesFileBytes)
                                if (b == null) {
                                    skipped++
                                    continue
                                }
                                b
                            }
                            finalCodesSha.isEmpty() -> ""
                            else -> r.codesBlob
                        }

                        // 应用本机变更（若为内容覆盖冲突先备份本地旧版）
                        var finalDictMtime = d.dictMtimeMs
                        var finalCodesMtime = d.codesMtimeMs
                        val localNeedsWrite = needDownloadDict || needDownloadCodes || needRemoveLocalCodes ||
                            needToggleLocal || needCategoryLocal
                        if (localNeedsWrite) {
                            val shouldBackup = (needDownloadDict && localDictChanged) ||
                                ((needDownloadCodes || needRemoveLocalCodes) && localCodesChanged && d.codesPresent)
                            val written = applyLocalWrite(
                                name = name,
                                dictBytes = downloadedDictBytes,
                                codesBytes = downloadedCodesBytes,
                                removeCodes = needRemoveLocalCodes,
                                targetEnabled = targetEnabled,
                                targetCategory = targetCategory,
                                backupLocalFirst = shouldBackup,
                                existingLocal = d
                            )
                            if (written == null) {
                                skipped++
                                continue
                            }
                            finalDictMtime = written.first.lastModified()
                            finalCodesMtime = written.second?.lastModified() ?: 0L
                            changedLocal = true
                            if (needDownloadDict || needDownloadCodes || needRemoveLocalCodes || needToggleLocal) {
                                needsEngineReload = true
                            }
                            if (needDownloadDict || needDownloadCodes) {
                                downloaded++
                            } else {
                                metadataUpdated++
                            }
                        }

                        // 如远端需要更新（内容、编码、启停或分类），更新 manifest
                        val remoteNeedsUpdate = needUploadDict ||
                            (finalCodesSha != r.codesSha256) ||
                            (targetEnabled != r.enabled) ||
                            (targetCategory != r.customCategory)
                        val nextRev = if (remoteNeedsUpdate) maxOf(r.revision, base?.revision ?: 0L) + 1L else r.revision
                        val nextUpdatedAt = if (remoteNeedsUpdate) nowMs else r.updatedAtMs
                        if (remoteNeedsUpdate) {
                            nextRemoteDicts[name] = RemoteDictEntry(
                                name = name,
                                revision = nextRev,
                                deleted = false,
                                dictSha256 = finalDictSha,
                                dictSize = finalDictSize,
                                dictBlob = finalDictBlob,
                                codesSha256 = finalCodesSha,
                                codesSize = finalCodesSize,
                                codesBlob = finalCodesBlob,
                                enabled = targetEnabled,
                                customCategory = targetCategory,
                                contentUpdatedAtMs = if (needUploadDict) (d.dictMtimeMs.takeIf { it > 0L } ?: nowMs) else r.contentUpdatedAtMs,
                                codesUpdatedAtMs = if (finalCodesSha != r.codesSha256) (d.codesMtimeMs.takeIf { it > 0L } ?: nowMs) else r.codesUpdatedAtMs,
                                enabledUpdatedAtMs = if (targetEnabled != r.enabled) nowMs else r.enabledUpdatedAtMs,
                                categoryUpdatedAtMs = if (targetCategory != r.customCategory) nowMs else r.categoryUpdatedAtMs,
                                updatedAtMs = nextUpdatedAt,
                                updatedBy = deviceId
                            )
                            manifestDirty = true
                            if (needUploadDict || needUploadCodes) {
                                uploaded++
                            } else if (!localNeedsWrite) {
                                metadataUpdated++
                            }
                        }

                        val updatedRecord = LocalDictRecord(
                            name = name,
                            revision = nextRev,
                            deleted = false,
                            dictSha256 = finalDictSha,
                            dictSize = finalDictSize,
                            dictMtimeMs = finalDictMtime,
                            codesSha256 = finalCodesSha,
                            codesSize = finalCodesSize,
                            codesMtimeMs = finalCodesMtime,
                            enabled = targetEnabled,
                            customCategory = targetCategory,
                            updatedAtMs = nextUpdatedAt
                        )
                        if (remoteNeedsUpdate) {
                            pendingManifestState[name] = updatedRecord
                        } else {
                            state[name] = updatedRecord
                            stateDirty = true
                        }
                    }

                    // 情况 F：本机与远端都不存在 -> 清理过期本地状态
                    else -> {
                        if (state.remove(name) != null) stateDirty = true
                    }
                }
            }

            if (manifestDirty) {
                pruneTombstones(nextRemoteDicts, limits.maxTombstoneCount)
                val outManifest = RemoteManifest(
                    version = 1,
                    updatedAtMs = nowMs,
                    dicts = nextRemoteDicts
                )
                val manifestBytes = serializeManifest(outManifest)
                if (manifestBytes.size > limits.maxManifestBytes) {
                    error("生成的词库清单超过上限（${formatLimitMb(limits.maxManifestBytes.toLong())}），已中止上传")
                }
                ensureRemoteDirs()
                val latest = store.getWithMeta(manifestPath)?.bytes
                if (!latest.contentEquals(remoteManifestBlob?.bytes)) {
                    error("其他设备已更新词库，请重新同步")
                }
                store.put(manifestPath, manifestBytes, "application/json")
                if (pendingManifestState.isNotEmpty()) {
                    state.putAll(pendingManifestState)
                    stateDirty = true
                }

                // 保守清理仅存在于旧 manifest、已不再被任何存活条目引用的孤立 blob
                val newReferencedBlobs = collectReferencedBlobs(nextRemoteDicts.values)
                for (obsolete in oldReferencedBlobs - newReferencedBlobs) {
                    runCatching { store.delete("$blobsDir/$obsolete") }
                }
            }
        } finally {
            // 中途失败也要落盘已完成同步的进度，避免下次重复下载或误判冲突
            if (stateDirty) saveState(stateFile, state)
        }

        return SyncResult(
            uploaded = uploaded,
            downloaded = downloaded,
            deleted = deleted,
            metadataUpdated = metadataUpdated,
            backedUp = backedUp,
            skipped = skipped,
            changedLocal = changedLocal,
            needsEngineReload = needsEngineReload,
            warnings = warnings
        )
    }

    // ---------------------------------------------------------------- 内部辅助

    private fun recordFromLocal(d: LocalDictSnapshot, revision: Long, updatedAtMs: Long) = LocalDictRecord(
        name = d.name,
        revision = revision,
        deleted = false,
        dictSha256 = d.dictSha256,
        dictSize = d.dictSize,
        dictMtimeMs = d.dictMtimeMs,
        codesSha256 = d.codesSha256,
        codesSize = d.codesSize,
        codesMtimeMs = d.codesMtimeMs,
        enabled = d.enabled,
        customCategory = d.customCategory,
        updatedAtMs = updatedAtMs
    )

    private fun isRemoteChanged(r: RemoteDictEntry, base: LocalDictRecord): Boolean =
        r.dictSha256 != base.dictSha256 ||
            r.codesSha256 != base.codesSha256 ||
            r.enabled != base.enabled ||
            r.customCategory != base.customCategory ||
            r.revision > base.revision

    private fun isLocalChanged(d: LocalDictSnapshot, base: LocalDictRecord): Boolean =
        d.dictSha256 != base.dictSha256 ||
            d.codesSha256 != base.codesSha256 ||
            d.enabled != base.enabled ||
            d.customCategory != base.customCategory

    private fun collectReferencedBlobs(entries: Collection<RemoteDictEntry>): Set<String> {
        val out = HashSet<String>()
        for (e in entries) {
            if (e.deleted) continue
            if (e.dictBlob.isNotEmpty() && isValidBlobName(e.dictBlob, e.dictSha256)) out += e.dictBlob
            if (e.codesBlob.isNotEmpty() && isValidBlobName(e.codesBlob, e.codesSha256)) out += e.codesBlob
        }
        return out
    }

    private fun pruneTombstones(entries: MutableMap<String, RemoteDictEntry>, maxTombstones: Int) {
        val tombstones = entries.values.filter { it.deleted }
        val excess = tombstones.size - maxTombstones
        if (excess <= 0) return
        tombstones.sortedWith(compareBy<RemoteDictEntry> { it.deletedAtMs }.thenBy { it.name })
            .take(excess)
            .forEach { entries.remove(it.name) }
    }

    private fun writeAtomicallySafe(dictDir: File, target: File, bytes: ByteArray) {
        val tmpName = ".${target.name}.ifbsync.tmp"
        val tmp = resolveSafeChild(dictDir, tmpName) ?: error("临时文件路径异常")
        try {
            tmp.writeBytes(bytes)
            if (target.exists() && !target.canWrite()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun backupLocalDict(
        backupDir: File,
        name: String,
        local: LocalDictSnapshot,
        nowMs: Long,
        maxBackups: Int
    ): Boolean {
        if (maxBackups <= 0) return false
        return runCatching {
            backupDir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(nowMs))
            val safe = UserDictCatalog.sanitizeFileName(name)
            val targetDict = File(backupDir, "$safe.$stamp.dict.bak")
            local.dictFile.copyTo(targetDict, overwrite = true)
            if (local.codesPresent) {
                local.codesFile.copyTo(File(backupDir, "$safe.$stamp.codes.bak"), overwrite = true)
            }
            val prefix = "$safe."
            val dictBaks = backupDir.listFiles { f -> f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".dict.bak") }
                ?.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
                ?: return@runCatching
            val excess = dictBaks.size - maxBackups
            if (excess > 0) {
                dictBaks.take(excess).forEach { old ->
                    old.delete()
                    File(backupDir, old.name.removeSuffix(".dict.bak") + ".codes.bak").delete()
                }
            }
        }.isSuccess
    }
}
