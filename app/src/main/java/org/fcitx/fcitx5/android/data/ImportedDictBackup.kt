/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 手动导入词库独立可选备份的纯逻辑与备份包安全校验（无 Android 依赖，可 JVM 单测）。
 */
package org.fcitx.fcitx5.android.data

import org.fcitx.fcitx5.android.ifboard.SecretStore
import org.fcitx.fcitx5.android.ifboard.UserDictCatalog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

object ImportedDictBackup {

    /** 本地导出与云备份是否包含手动导入词库（默认 SharedPreferences，默认关闭） */
    const val PREF_BACKUP_IMPORTED_DICTS = "ifb_backup_imported_dicts"

    /** 同步是否包含手动导入词库（默认 SharedPreferences，不得被备份导出或恢复覆盖） */
    const val PREF_SYNC_IMPORTED_DICTS = "ifb_sync_imported_dicts"

    /** 本机手动导入词库派生包签名缓存（含词库文件名与时间戳，不得导出泄漏） */
    const val PREF_USER_DICTS_SIGNATURE = "ifb_user_dicts_signature"

    const val DEFAULT_BACKUP_IMPORTED_DICTS = false

    /** 仅属于本机、绝不导出也不被备份/恢复覆盖的词库相关偏好键 */
    val LOCAL_ONLY_PREF_KEYS: Set<String> = setOf(
        PREF_BACKUP_IMPORTED_DICTS,
        PREF_SYNC_IMPORTED_DICTS,
        "ifb_sync_imported_dicts_last",
        "ifb_sync_imported_dicts_via",
        PREF_USER_DICTS_SIGNATURE
    )

    /** 手动导入词库目录（相对 external/）：包含 .dict / .dict.disable / .codes / ifb_dict_meta.json */
    const val DICT_DIR_REL = "data/pinyin/dictionaries"

    /** 由手动导入词库生成的 Rime 派生包（相对 external/） */
    val DERIVED_FILES_REL: Set<String> = setOf(
        "data/rime/ifb_user.dict.yaml",
        "data/rime/ifb_codes.txt"
    )

    /** 派生包写入时的临时文件（相对 external/，任何时候都不进备份、不恢复） */
    val DERIVED_TEMP_FILES_REL: Set<String> = setOf(
        "data/rime/ifb_user.ifbtmp",
        "data/rime/ifb_codes.txt.ifbtmp"
    )

    val ALL_DERIVED_REL: Set<String> = DERIVED_FILES_REL + DERIVED_TEMP_FILES_REL

    const val MAX_ZIP_ENTRIES = 10_000
    const val MAX_UNPACKED_BYTES = 512L * 1024 * 1024
    const val MAX_METADATA_BYTES = 64 * 1024
    const val MAX_SECRETS_BYTES = 256 * 1024
    const val MAX_PREFS_XML_BYTES = 10 * 1024 * 1024

    private const val SECRETS_PREFS_FILE = "${SecretStore.FILE}.xml"

    private val ALLOWED_TOP_PREFIXES = setOf(
        "shared_prefs/",
        "databases/",
        "external/",
        "files/",
        "recently_used/"
    )

    private val ALLOWED_TOP_FILES = setOf(
        "metadata.json",
        BackupSecrets.ENTRY
    )

    enum class RestoreMode {
        /** 备份显式包含手动导入词库（新版 includesImportedDicts=true 或撤销快照）：完整替换本机手动导入词库及派生包 */
        REPLACE_ALL,
        /** 老备份（includesImportedDicts=null）且包内确实含有手动导入词库或派生包：兼容恢复并替换旧词库 */
        RESTORE_LEGACY,
        /** 未包含手动导入词库（includesImportedDicts=false，或老备份无有效词库文件）：保留本机现有词库并忽略包内夹带 */
        PRESERVE_LOCAL
    }

    fun normalizeRelPath(raw: String): String =
        raw.replace('\\', '/').trim('/').replace(Regex("/+"), "/")

    /** 是否属于手动导入词库源文件、分类或派生包（相对 external/ 的路径） */
    fun isImportedDictExternalPath(relPath: String): Boolean {
        val p = normalizeRelPath(relPath)
        return p == DICT_DIR_REL ||
            p.startsWith("$DICT_DIR_REL/") ||
            p in ALL_DERIVED_REL
    }

    /** 是否是手动导入词库或其派生包的写入临时文件（相对 external/） */
    fun isImportedDictTempPath(relPath: String): Boolean {
        val p = normalizeRelPath(relPath)
        if (p in DERIVED_TEMP_FILES_REL) return true
        if (p.startsWith("$DICT_DIR_REL/")) {
            val name = p.substringAfterLast('/')
            return name.endsWith(".ifbtmp") || name.endsWith(".tmp")
        }
        return false
    }

    /**
     * 导出 external/ 时是否应因手动导入词库策略而跳过该路径。
     * - 关闭时：跳过全部源文件、分类元文件与派生包，避免任何泄漏；
     * - 开启时：仅跳过写入临时文件。
     */
    private val generatedNames = ALL_DERIVED_REL.map { it.substringAfterLast('/') }.toSet()

    // Rime 同步时会将派生文件再复制到每台设备的快照目录。它们不参与恢复。
    private fun isSnapshotCopy(path: String): Boolean {
        val p = normalizeRelPath(path)
        return (p.startsWith("data/rime/sync/") || p.startsWith("data/rime/ifb_import_backup/")) &&
            p.substringAfterLast('/') in generatedNames
    }

    fun shouldSkipExternalForImportedDicts(relPath: String, includeImportedDicts: Boolean): Boolean {
        if (isSnapshotCopy(relPath)) return true
        if (!includeImportedDicts) return isImportedDictExternalPath(relPath)
        return isImportedDictTempPath(relPath)
    }

    /** 相对 external/ 的文件是否代表真实存在的手动导入词库产物（排除空目录、临时文件和孤立的元数据文件） */
    private fun isMeaningfulImportedDictFileRel(relPath: String, sizeBytes: Long): Boolean {
        val p = normalizeRelPath(relPath)
        if (isImportedDictTempPath(p)) return false
        if (p.startsWith("$DICT_DIR_REL/")) {
            val name = p.substringAfterLast('/')
            if (name.isEmpty() || name == UserDictCatalog.META_FILE) return false
            return true
        }
        if (p in DERIVED_FILES_REL) {
            return sizeBytes != 0L
        }
        return false
    }

    /** 检查已解压的 external/ 目录中是否确实存在手动导入词库产物（用于老备份兼容判定） */
    fun hasImportedDictArtifacts(externalDir: File): Boolean {
        if (!externalDir.isDirectory) return false
        val dictDir = File(externalDir, DICT_DIR_REL)
        if (dictDir.isDirectory) {
            val found = dictDir.walkTopDown().any { f ->
                if (!f.isFile) return@any false
                val rel = f.relativeTo(externalDir).invariantSeparatorsPath
                isMeaningfulImportedDictFileRel(rel, f.length())
            }
            if (found) return true
        }
        return DERIVED_FILES_REL.any { rel ->
            val f = File(externalDir, rel)
            f.isFile && f.length() > 0L
        }
    }

    /** 不解压直接检查 ZIP 备份包内是否含有手动导入词库产物（用于老备份 inspect 预览） */
    fun zipHasImportedDictArtifacts(zip: ZipFile): Boolean {
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (e.isDirectory) continue
            val norm = normalizeRelPath(e.name)
            if (!norm.startsWith("external/")) continue
            val rel = norm.removePrefix("external/")
            if (isMeaningfulImportedDictFileRel(rel, e.size)) return true
        }
        return false
    }

    /** 判定本次恢复对手动导入词库的处理策略 */
    fun resolveRestoreMode(includesImportedDicts: Boolean?, extractedExternalDir: File): RestoreMode = when (includesImportedDicts) {
        true -> RestoreMode.REPLACE_ALL
        false -> RestoreMode.PRESERVE_LOCAL
        null -> if (hasImportedDictArtifacts(extractedExternalDir)) RestoreMode.RESTORE_LEGACY else RestoreMode.PRESERVE_LOCAL
    }

    /** 从解压出的 external/ 目录剥离全部手动导入词库与派生包（未包含时防止夹带覆盖本机） */
    fun stripImportedDicts(extractedExternalDir: File) {
        File(extractedExternalDir, DICT_DIR_REL).deleteRecursively()
        ALL_DERIVED_REL.forEach { File(extractedExternalDir, it).delete() }
    }

    /** 从解压出的 external/ 目录清理手动导入词库相关的半成品临时文件 */
    fun stripImportedDictTemps(extractedExternalDir: File) {
        DERIVED_TEMP_FILES_REL.forEach { File(extractedExternalDir, it).delete() }
        val dictDir = File(extractedExternalDir, DICT_DIR_REL)
        if (dictDir.isDirectory) {
            dictDir.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(extractedExternalDir).invariantSeparatorsPath
                if (isImportedDictTempPath(rel)) f.delete()
            }
        }
    }

    /** 清理本机 external/ 下现有的手动导入词库源文件、分类与派生包（仅在需要替换/撤销恢复时调用） */
    fun clearImportedDicts(targetExternalDir: File) {
        val dictDir = File(targetExternalDir, DICT_DIR_REL)
        if (dictDir.exists()) {
            dictDir.deleteRecursively()
        }
        ALL_DERIVED_REL.forEach { File(targetExternalDir, it).delete() }
    }

    // ---------------------------------------------------------------- 安全校验与防 Zip Slip / Zip Bomb 解压

    /** 检查单个 ZIP 条目路径是否安全（禁止路径穿越、绝对路径、反斜杠、控制字符） */
    fun isSafeZipEntryPath(rawName: String): Boolean {
        if (rawName.isEmpty()) return false
        if ('\\' in rawName || '\u0000' in rawName) return false
        if (rawName.startsWith("/") || rawName.contains(':')) return false
        val trimmed = rawName.trimEnd('/')
        if (trimmed.isEmpty()) return false
        val segments = trimmed.split('/')
        return segments.none { seg ->
            seg.isEmpty() || seg == "." || seg == ".." || seg.any { it.code < 0x20 }
        }
    }

    /** 检查条目是否位于安卓备份包允许的白名单路径内 */
    fun isAllowedBackupTopEntry(rawName: String): Boolean {
        if (!isSafeZipEntryPath(rawName)) return false
        if (rawName in ALLOWED_TOP_FILES) return true
        val trimmed = rawName.trimEnd('/')
        if ("$trimmed/" in ALLOWED_TOP_PREFIXES) return true
        return ALLOWED_TOP_PREFIXES.any { rawName.startsWith(it) }
    }

    /** 备份还原前校验 ZIP 全部条目路径安全与条目数上限（允许先识别电脑备份） */
    fun validateZipEntryPaths(zip: ZipFile, maxEntries: Int = MAX_ZIP_ENTRIES) {
        var count = 0
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            count++
            if (count > maxEntries) throw SecurityException("备份包内文件数量过多")
            if (!isSafeZipEntryPath(e.name)) throw SecurityException("备份包包含不安全路径：${e.name}")
        }
    }

    /** 校验安卓备份 ZIP 的条目白名单与声明总大小上限 */
    fun validateAndroidBackupEntries(
        zip: ZipFile,
        maxEntries: Int = MAX_ZIP_ENTRIES,
        maxUnpackedBytes: Long = MAX_UNPACKED_BYTES
    ) {
        var count = 0
        var totalDeclared = 0L
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            count++
            if (count > maxEntries) throw SecurityException("备份包内文件数量过多")
            if (!isAllowedBackupTopEntry(e.name)) {
                throw SecurityException("备份包包含未授权路径：${e.name}")
            }
            if (!e.isDirectory && e.size > 0L) {
                totalDeclared += e.size
                if (totalDeclared > maxUnpackedBytes) {
                    throw SecurityException("备份包解压体积超出安全上限")
                }
            }
        }
    }

    /** 限长读取 ZIP 中的单个条目，防止超大 metadata / secrets 耗尽内存 */
    fun readZipEntryBounded(zip: ZipFile, entry: ZipEntry, maxBytes: Int): ByteArray {
        if (entry.size > maxBytes.toLong()) {
            throw SecurityException("备份包条目超出大小限制：${entry.name}")
        }
        return zip.getInputStream(entry).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > maxBytes) {
                    throw SecurityException("备份包条目超出大小限制：${entry.name}")
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    /** 判断 shared_prefs/ 下条目是否属于应直接跳过的敏感或临时文件 */
    private fun shouldSkipExtractedEntry(entryName: String): Boolean {
        if (entryName.startsWith("external/") && isSnapshotCopy(entryName.removePrefix("external/"))) return true
        if (!entryName.startsWith("shared_prefs/")) return false
        val rel = entryName.removePrefix("shared_prefs/")
        return rel == SECRETS_PREFS_FILE || rel.endsWith(".bak")
    }

    private fun perEntryLimit(entryName: String): Long = when {
        entryName == "metadata.json" -> MAX_METADATA_BYTES.toLong()
        entryName == BackupSecrets.ENTRY -> MAX_SECRETS_BYTES.toLong()
        entryName.startsWith("shared_prefs/") -> MAX_PREFS_XML_BYTES.toLong()
        else -> MAX_UNPACKED_BYTES
    }

    /**
     * 安全解压安卓备份 ZIP：
     * - 校验路径无穿越、无反斜杠、无非法前缀，canonicalPath 严格以 `destDir/` 开头；
     * - 校验条目总数、单文件敏感上限与总解压字节数（防 Zip Bomb）；
     * - 跳过 shared_prefs 下的密钥文件与 .bak 临时文件；
     * - 保留文件 mtime，返回顶层文件列表。
     */
    fun extractZipSafely(
        input: InputStream,
        destDir: File,
        maxEntries: Int = MAX_ZIP_ENTRIES,
        maxTotalBytes: Long = MAX_UNPACKED_BYTES
    ): List<File> {
        destDir.mkdirs()
        val canonicalDest = destDir.canonicalPath
        val canonicalDestWithSep = if (canonicalDest.endsWith(File.separator)) canonicalDest else canonicalDest + File.separator
        val buffer = ByteArray(64 * 1024)
        var entryCount = 0
        var totalWritten = 0L

        val zipStream = input as? ZipInputStream ?: ZipInputStream(input.buffered())
        while (true) {
            val entry = zipStream.nextEntry ?: break
            try {
                entryCount++
                if (entryCount > maxEntries) throw SecurityException("备份包内文件数量过多")
                val name = entry.name
                if (!isAllowedBackupTopEntry(name)) {
                    throw SecurityException("备份包包含不安全路径：$name")
                }
                if (shouldSkipExtractedEntry(name)) continue
                val target = File(destDir, name)
                val targetCanonical = target.canonicalPath
                if (!targetCanonical.startsWith(canonicalDestWithSep)) {
                    throw SecurityException("备份包路径越界：$name")
                }
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    val entryLimit = perEntryLimit(name)
                    var entryWritten = 0L
                    target.outputStream().use { out ->
                        while (true) {
                            val n = zipStream.read(buffer)
                            if (n < 0) break
                            entryWritten += n
                            totalWritten += n
                            if (entryWritten > entryLimit || totalWritten > maxTotalBytes) {
                                throw SecurityException("备份包解压体积超出安全上限")
                            }
                            out.write(buffer, 0, n)
                        }
                    }
                    val time = entry.time
                    if (time > 0L) target.setLastModified(time)
                }
            } finally {
                zipStream.closeEntry()
            }
        }
        return destDir.listFiles()?.toList().orEmpty()
    }

    /** 校验云端备份文件名是否安全（纯文件名，禁止路径穿越） */
    fun isSafeCloudBackupName(name: String): Boolean {
        if (name.isEmpty() || !name.startsWith("android-") || !name.endsWith(".zip")) return false
        if ('/' in name || '\\' in name || '\u0000' in name || ".." in name) return false
        return name.none { it.code < 0x20 }
    }

    /** 备份弹窗内关于手动导入词库的提示文案 */
    fun exportDictNotice(includeImportedDicts: Boolean, cloud: Boolean): String = when {
        !includeImportedDicts ->
            "本次备份不包含导入的词库。"
        cloud ->
            "包含导入的词库。超过 15 MB 请改用本地备份。"
        else ->
            "包含导入的词库及分类。"
    }

    /** 恢复弹窗内关于手动导入词库的提示文案 */
    fun restoreDictNotice(includesImportedDicts: Boolean): String =
        if (includesImportedDicts) "恢复将替换本机导入的词库。"
        else "将保留本机导入的词库。"
}
