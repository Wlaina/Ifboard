/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 后台扫描本机应用空间占用，以及安全清理临时缓存。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.core.data.DataManager
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingEngine
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingModel
import org.fcitx.fcitx5.android.ifboard.translate.OfflineTranslate
import org.fcitx.fcitx5.android.ifboard.voice.OfflineAsr
import org.fcitx.fcitx5.android.ifboard.voice.OfflineVoiceModel
import org.fcitx.fcitx5.android.ifboard.voice.PreciseVoiceModel
import java.io.File
import java.nio.file.Files
import kotlin.coroutines.coroutineContext

object StorageScanner {

    data class CleanResult(
        val freedBytes: Long,
        val skippedActive: Boolean
    )

    private data class ScanTarget(
        val root: StorageRoot,
        val dir: File
    )

    /**
     * 在 IO 线程统计全部空间占用。
     * 跳过符号链接并用规范路径去重，确保每个真实文件只统计一次。
     */
    suspend fun scan(ctx: Context): StorageSummary = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val collected = ArrayList<ScannedFile>(512)
        val seenPaths = HashSet<String>(512)

        // 1. 安装包本体（base APK、split APKs 与已解压的 nativeLibraryDir）
        collectApkFiles(app, collected, seenPaths)

        // 2. 应用数据与缓存根目录
        val targets = buildScanTargets(app)
        for (target in targets) {
            coroutineContext.ensureActive()
            walkDir(target.root, target.dir, collected, seenPaths)
        }

        // 3. 构建已下载清单方案的文件归属映射
        val catalogMap = buildCatalogMap(app)
        val streamingDir = OfflineVoiceModel.dir(app).name
        val preciseDir = PreciseVoiceModel.dir(app).name

        StorageClassifier.aggregate(
            files = collected,
            catalogFileToSchemaId = catalogMap,
            voiceStreamingDir = streamingDir,
            voicePreciseDir = preciseDir
        )
    }

    /**
     * 清理临时缓存：只删除被归类为 [StorageCategory.TEMP_CACHE] 且当前未被下载/传输/识别占用的文件。
     */
    suspend fun cleanTempCache(ctx: Context): CleanResult = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val targets = buildScanTargets(app)
        val catalogMap = buildCatalogMap(app)
        val streamingDir = OfflineVoiceModel.dir(app).name
        val preciseDir = PreciseVoiceModel.dir(app).name

        val seenPaths = HashSet<String>()
        var freedBytes = 0L
        var skippedActive = false
        val touchedDirs = LinkedHashSet<File>()

        for (target in targets) {
            coroutineContext.ensureActive()
            val rootDir = target.dir
            if (!rootDir.exists() || !rootDir.isDirectory) continue
            val stack = ArrayDeque<File>()
            stack.addLast(rootDir)
            while (stack.isNotEmpty()) {
                coroutineContext.ensureActive()
                val cur = stack.removeLast()
                val children = cur.listFiles() ?: continue
                for (child in children) {
                    if (isSymbolicLink(child)) continue
                    if (child.isDirectory) {
                        stack.addLast(child)
                    } else if (child.isFile) {
                        val canonical = safeCanonicalPath(child)
                        if (!seenPaths.add(canonical)) continue
                        val rel = StorageClassifier.normalizePath(child.relativeTo(rootDir).path)
                        val cls = StorageClassifier.classify(
                            root = target.root,
                            relativePath = rel,
                            catalogFileToSchemaId = catalogMap,
                            voiceStreamingDir = streamingDir,
                            voicePreciseDir = preciseDir
                        )
                        if (!cls.isTempCache) continue
                        if (isTempFileBusy(target.root, rel, child)) {
                            skippedActive = true
                            continue
                        }
                        val len = child.length().coerceAtLeast(0L)
                        if (child.delete()) {
                            freedBytes += len
                            child.parentFile?.let { touchedDirs.add(it) }
                        }
                    }
                }
            }
        }

        // 清理已删空的临时子目录（不动根目录、cache/clip_images 等正常目录）
        val protectedDirs = buildProtectedDirs(app)
        for (dir in touchedDirs.sortedByDescending { it.path.length }) {
            var p: File? = dir
            while (p != null && p.isDirectory && safeCanonicalPath(p) !in protectedDirs) {
                val list = p.listFiles()
                if (list != null && list.isEmpty()) {
                    if (!p.delete()) break
                    p = p.parentFile
                } else {
                    break
                }
            }
        }

        CleanResult(freedBytes = freedBytes, skippedActive = skippedActive)
    }

    /** 等待异步删除落盘（如 GrammarModel.delete、VoiceModel.delete 等），避免立即重算时旧文件还没删完 */
    suspend fun waitUntilGone(timeoutMs: Long = 2500L, exists: () -> Boolean) = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (exists() && System.currentTimeMillis() < deadline) {
            delay(80L)
        }
    }

    private fun buildCatalogMap(app: Context): Map<String, String> {
        val catalog = RimeSchemas.loadCatalog(app)
        val rimeDir = RimeSchemas.userDir(app)
        val installed = catalog
            .filter { File(rimeDir, "${it.id}.schema.yaml").isFile }
            .mapTo(HashSet()) { it.id }
        return StorageClassifier.buildCatalogFileMap(
            catalogFilesBySchemaId = catalog.map { it.id to it.files.map { f -> f.path } },
            installedSchemaIds = installed
        )
    }

    private fun buildScanTargets(app: Context): List<ScanTarget> {
        val out = ArrayList<ScanTarget>(4)
        val seenRoots = HashSet<String>()

        fun add(root: StorageRoot, dir: File?) {
            if (dir == null || !dir.exists() || !dir.isDirectory) return
            val canonical = safeCanonicalPath(dir)
            if (seenRoots.add(canonical)) {
                out.add(ScanTarget(root, dir))
            }
        }

        val internalData = runCatching { File(app.applicationInfo.dataDir) }.getOrNull()
        add(StorageRoot.INTERNAL_DATA, internalData)
        add(StorageRoot.EXTERNAL_FILES, app.getExternalFilesDir(null))
        add(StorageRoot.EXTERNAL_CACHE, app.externalCacheDir)
        // API 24+ DataManager.dataDir 位于设备加密存储，与 internalData 不同；若相同会被 seenRoots 自动去重
        add(StorageRoot.DEVICE_PROTECTED, runCatching { DataManager.dataDir }.getOrNull())
        return out
    }

    private fun buildProtectedDirs(app: Context): Set<String> {
        val set = HashSet<String>()
        listOfNotNull(
            runCatching { File(app.applicationInfo.dataDir) }.getOrNull(),
            app.filesDir,
            app.cacheDir,
            File(app.cacheDir, "clip_images"),
            app.getExternalFilesDir(null),
            app.externalCacheDir,
            runCatching { DataManager.dataDir }.getOrNull(),
            runCatching { File(DataManager.dataDir, "cache") }.getOrNull(),
            RimeSchemas.userDir(app),
            File(app.filesDir, "offline_voice"),
            File(app.filesDir, "offline_translate"),
            File(app.filesDir, "handwriting"),
            LanguagePacks.dir(app),
            File(app.getExternalFilesDir(null), "data/anthy")
        ).forEach { set.add(safeCanonicalPath(it)) }
        return set
    }

    private suspend fun collectApkFiles(
        app: Context,
        out: MutableList<ScannedFile>,
        seenPaths: MutableSet<String>
    ) {
        val info = app.applicationInfo ?: return
        val apkPaths = LinkedHashSet<String>()
        info.sourceDir?.takeIf { it.isNotEmpty() }?.let { apkPaths.add(it) }
        info.splitSourceDirs?.forEach { if (!it.isNullOrEmpty()) apkPaths.add(it) }
        for (p in apkPaths) {
            coroutineContext.ensureActive()
            val f = File(p)
            if (!f.isFile || isSymbolicLink(f)) continue
            val canonical = safeCanonicalPath(f)
            if (seenPaths.add(canonical)) {
                out.add(ScannedFile(StorageRoot.APK, f.name, f.length(), canonical))
            }
        }
        val nativeDir = info.nativeLibraryDir?.takeIf { it.isNotEmpty() }?.let { File(it) }
        if (nativeDir != null && nativeDir.isDirectory && !isSymbolicLink(nativeDir)) {
            walkDir(StorageRoot.APK, nativeDir, out, seenPaths)
        }
    }

    private suspend fun walkDir(
        root: StorageRoot,
        rootDir: File,
        out: MutableList<ScannedFile>,
        seenPaths: MutableSet<String>
    ) {
        if (!rootDir.exists() || !rootDir.isDirectory) return
        val stack = ArrayDeque<File>()
        stack.addLast(rootDir)
        while (stack.isNotEmpty()) {
            coroutineContext.ensureActive()
            val cur = stack.removeLast()
            val children = cur.listFiles() ?: continue
            for (child in children) {
                if (isSymbolicLink(child)) continue
                if (child.isDirectory) {
                    stack.addLast(child)
                } else if (child.isFile) {
                    val canonical = safeCanonicalPath(child)
                    if (!seenPaths.add(canonical)) continue
                    val rel = StorageClassifier.normalizePath(child.relativeTo(rootDir).path)
                    out.add(ScannedFile(root, rel, child.length(), canonical))
                }
            }
        }
    }

    /** 判断该临时文件是否正被活跃任务使用（正在下载、正在传输、正在识别） */
    private fun isTempFileBusy(root: StorageRoot, normPath: String, file: File): Boolean {
        val now = System.currentTimeMillis()
        return when (root) {
            StorageRoot.INTERNAL_DATA -> when {
                normPath == "cache/xfer" || normPath.startsWith("cache/xfer/") ->
                    ClipSync.hasActiveTransfers
                normPath == "cache/voice" || normPath.startsWith("cache/voice/") ->
                    OfflineAsr.running
                normPath == "cache/anthy-dict.apk" ->
                    JapaneseDict.busy
                normPath == "cache/wanxiang-dict.zip" ->
                    WanxiangDict.busy
                normPath.startsWith("cache/lang_") && normPath.endsWith(".raw") -> {
                    val code = normPath.removePrefix("cache/lang_").removeSuffix(".raw")
                    LanguagePacks.busy(code)
                }
                normPath.startsWith("cache/catalog_") -> {
                    val rest = normPath.removePrefix("cache/catalog_").substringBefore('/')
                    RimeSchemas.downloads.value.keys.any { id -> rest.startsWith("${id}_") && RimeSchemas.isDownloading(id) }
                }
                normPath.startsWith("files/offline_voice/") ->
                    OfflineVoiceModel.busy || PreciseVoiceModel.busy || OfflineAsr.running
                normPath.startsWith("files/offline_translate/") ->
                    OfflineTranslate.hasActiveDownloads || OfflineTranslate.isTranslating
                normPath.startsWith("files/handwriting/") ->
                    HandwritingModel.busy || HandwritingEngine.recognizing
                normPath == "files/before_import.zip.tmp" ->
                    now - file.lastModified() in 0..60_000L
                else -> false
            }
            StorageRoot.EXTERNAL_FILES -> when {
                normPath == "data/rime/${GrammarModel.FILE}.part" ->
                    GrammarModel.busy
                normPath.startsWith("data/rime/wanxiang_dicts.part") ||
                    normPath.startsWith("data/rime/wanxiang_dicts.bak") ->
                    WanxiangDict.busy
                normPath.startsWith("data/rime/cn_dicts.part") ||
                    normPath.startsWith("data/rime/cn_dicts.bak") ->
                    RimeIceDict.busy
                normPath.startsWith("data/rime/.temp.userdb") ->
                    // Rime 同步/部署时可能正在用，5 分钟内改动过的跳过
                    now - file.lastModified() in 0..5 * 60_000L
                normPath.startsWith("data/libime/") || normPath.startsWith("data/table/") ->
                    FcitxChineseData.busy
                normPath.startsWith("data/anthy/") ->
                    JapaneseDict.busy
                normPath.startsWith("data/lang_dicts/") && normPath.endsWith(".tsv.part") -> {
                    val code = normPath.removePrefix("data/lang_dicts/").removeSuffix(".tsv.part")
                    LanguagePacks.busy(code)
                }
                else -> now - file.lastModified() in 0..5_000L
            }
            StorageRoot.EXTERNAL_CACHE, StorageRoot.DEVICE_PROTECTED ->
                now - file.lastModified() in 0..5_000L
            StorageRoot.APK -> true
        }
    }

    private fun isSymbolicLink(file: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
        }
        return runCatching {
            val parent = file.parentFile ?: return false
            val canonicalParent = parent.canonicalFile
            val expected = File(canonicalParent, file.name)
            expected.canonicalPath != expected.absolutePath
        }.getOrDefault(false)
    }

    private fun safeCanonicalPath(file: File): String =
        runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
}
