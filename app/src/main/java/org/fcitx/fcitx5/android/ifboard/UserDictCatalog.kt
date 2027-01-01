/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 用户导入词库的分类展示、搜索过滤、条数缓存与导入导出纯逻辑（可单测）。
 */
package org.fcitx.fcitx5.android.ifboard

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object UserDictCatalog {

    const val CATEGORY_ALL = "全部"
    const val CATEGORY_PINYIN = "拼音词库"
    const val CATEGORY_CUSTOM_CODE = "自定义编码"
    const val CATEGORY_MIXED = "混合词库"
    const val CATEGORY_PROFESSIONAL = "专业术语"
    const val CATEGORY_WORK = "工作学习"
    const val CATEGORY_LIFE = "生活与兴趣"
    const val CATEGORY_BUILTIN = "内置词库"

    const val META_FILE = "ifb_dict_meta.json"
    const val BUNDLE_META_ENTRY = "ifb_dict_bundle.json"

    val PRESET_CATEGORIES: List<String> = listOf(
        CATEGORY_PINYIN,
        CATEGORY_CUSTOM_CODE,
        CATEGORY_PROFESSIONAL,
        CATEGORY_WORK,
        CATEGORY_LIFE
    )

    private val CATEGORY_ORDER: Map<String, Int> = mapOf(
        CATEGORY_PINYIN to 0,
        CATEGORY_CUSTOM_CODE to 1,
        CATEGORY_MIXED to 2,
        CATEGORY_PROFESSIONAL to 3,
        CATEGORY_WORK to 4,
        CATEGORY_LIFE to 5,
        CATEGORY_BUILTIN to 100
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        prettyPrint = true
    }

    @Serializable
    data class DictMeta(
        val wordCount: Int? = null,
        val codeCount: Int? = null,
        val dictSize: Long = -1L,
        val dictMtime: Long = -1L,
        val codesSize: Long = -1L,
        val codesMtime: Long = -1L,
        val customCategory: String? = null
    )

    @Serializable
    private data class MetaRoot(
        val version: Int = 1,
        val dicts: Map<String, DictMeta> = emptyMap()
    )

    @Serializable
    data class BundleEntryMeta(
        val fileName: String,
        val name: String,
        val customCategory: String? = null,
        val enabled: Boolean = true
    )

    @Serializable
    private data class BundleRoot(
        val version: Int = 1,
        val dicts: List<BundleEntryMeta> = emptyList()
    )

    data class DictItem(
        val name: String,
        val isBuiltin: Boolean,
        val enabled: Boolean,
        val wordCount: Int,
        val codeCount: Int,
        val customCategory: String? = null,
        val countsLoaded: Boolean = true
    ) {
        val totalCount: Int get() = wordCount + codeCount
        val category: String get() = resolveCategory(isBuiltin, wordCount, codeCount, customCategory)
        val hasCustomCodes: Boolean get() = codeCount > 0
    }

    data class DictGroup(
        val category: String,
        val items: List<DictItem>
    ) {
        val enabledCount: Int get() = items.count { it.enabled }
        val totalEntries: Int get() = items.sumOf { it.totalCount }
    }

    class ExportSource(
        val name: String,
        val customCategory: String?,
        val enabled: Boolean,
        val writeContent: (OutputStream) -> UserDictText.Report
    )

    data class ExtractedBundleEntry(
        val dictName: String,
        val fileName: String,
        val customCategory: String?,
        val file: File,
        val enabled: Boolean = true
    )

    /** 自动分类 + 用户自定义分类；内置词库固定归入「内置词库」 */
    fun resolveCategory(
        isBuiltin: Boolean,
        wordCount: Int,
        codeCount: Int,
        customCategory: String?
    ): String {
        if (isBuiltin) return CATEGORY_BUILTIN
        val custom = customCategory?.trim()
        if (!custom.isNullOrEmpty() && custom != CATEGORY_ALL && custom != CATEGORY_BUILTIN) {
            return custom
        }
        return when {
            codeCount > 0 && wordCount == 0 -> CATEGORY_CUSTOM_CODE
            wordCount > 0 && codeCount > 0 -> CATEGORY_MIXED
            else -> CATEGORY_PINYIN
        }
    }

    private fun categoryRank(category: String): Int = CATEGORY_ORDER[category] ?: 50

    /** 可选分类筛选标签（含「全部」，仅列出当前实际存在的分类） */
    fun availableCategories(items: List<DictItem>): List<String> {
        if (items.isEmpty()) return emptyList()
        val cats = items.map { it.category }.distinct()
            .sortedWith(compareBy<String> { categoryRank(it) }.thenBy { it.lowercase(Locale.ROOT) })
        return listOf(CATEGORY_ALL) + cats
    }

    /** 按搜索关键词与分类筛选，并按分类分组 */
    fun filterAndGroup(
        items: List<DictItem>,
        query: String = "",
        selectedCategory: String? = null
    ): List<DictGroup> {
        val tokens = query.trim().lowercase(Locale.ROOT)
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        val catFilter = selectedCategory?.takeIf { it.isNotBlank() && it != CATEGORY_ALL }
        val matched = items.filter { item ->
            if (catFilter != null && item.category != catFilter) return@filter false
            if (tokens.isEmpty()) return@filter true
            val blob = buildSearchBlob(item)
            tokens.all { it in blob }
        }
        return matched.groupBy { it.category }
            .entries
            .sortedWith(compareBy<Map.Entry<String, List<DictItem>>> { categoryRank(it.key) }
                .thenBy { it.key.lowercase(Locale.ROOT) })
            .map { (cat, list) ->
                DictGroup(
                    category = cat,
                    items = list.sortedBy { it.name.lowercase(Locale.ROOT) }
                )
            }
    }

    private fun buildSearchBlob(item: DictItem): String = buildString {
        append(item.name).append(' ')
        append(item.category).append(' ')
        append(if (item.enabled) "已启用 启用 开启 on" else "已停用 停用 关闭 off").append(' ')
        if (item.isBuiltin) append("内置 内置词库 builtin ")
        if (item.wordCount > 0) append("拼音 拼音词库 pinyin ")
        if (item.codeCount > 0) append("自定义编码 编码 码表 短语 code ")
    }.lowercase(Locale.ROOT)

    fun formatCount(n: Int): String = String.format(Locale.US, "%,d", n.coerceAtLeast(0))

    fun formatCountSummary(wordCount: Int, codeCount: Int, countsLoaded: Boolean = true): String {
        if (!countsLoaded) return "正在统计条数…"
        return when {
            wordCount > 0 && codeCount > 0 ->
                "${formatCount(wordCount)} 条拼音词 · ${formatCount(codeCount)} 条自定义编码"
            codeCount > 0 ->
                "${formatCount(codeCount)} 条自定义编码"
            wordCount > 0 ->
                "${formatCount(wordCount)} 条拼音词"
            else -> "0 条词条"
        }
    }

    /** 生成导入结果提示，准确报告跳过的词条数 */
    fun formatImportMessage(name: String, report: UserDictText.Report): String {
        val parts = ArrayList<String>(2)
        if (report.words > 0) parts += "${formatCount(report.words)} 条拼音词"
        if (report.codes > 0) parts += "${formatCount(report.codes)} 条自定义编码"
        val body = if (parts.isEmpty()) "0 条词条" else parts.joinToString("、")
        return if (report.bad > 0) {
            "已导入「$name」：$body，跳过 ${formatCount(report.bad)} 条无法识别"
        } else {
            "已导入「$name」：$body"
        }
    }

    fun countCodeFile(codesFile: File): Int {
        if (!codesFile.isFile) return 0
        return runCatching {
            codesFile.useLines { lines -> lines.count { UserDictText.parseCodeLine(it) != null } }
        }.getOrDefault(0)
    }

    fun countTextDictFile(textFile: File): Int {
        if (!textFile.isFile) return 0
        return runCatching {
            textFile.useLines { lines ->
                lines.count {
                    val t = it.trim()
                    t.isNotEmpty() && !t.startsWith("#")
                }
            }
        }.getOrDefault(0)
    }

    /** 把单个词库（拼音词 + 自定义编码）流式导出为可再次无损导入的纯文本 */
    fun writeExportText(
        name: String,
        words: Sequence<UserDictText.Entry>,
        codes: Sequence<UserDictText.Coded>,
        out: OutputStream,
        parser: UserDictText? = null
    ): UserDictText.Report {
        val writer = out.bufferedWriter(Charsets.UTF_8)
        writer.write("# Ifboard 词库导出：$name\n")
        var wordCount = 0
        for (entry in words) {
            if (entry.syllables.isEmpty()) continue
            writer.write(entry.word)
            writer.write("\t")
            writer.write(entry.syllables.joinToString(" "))
            writer.write("\n")
            wordCount++
        }
        var codeCount = 0
        for (coded in codes) {
            writer.write(parser?.exportCodeLine(coded) ?: UserDictText.exportCodeLineRaw(coded))
            writer.write("\n")
            codeCount++
        }
        writer.flush()
        return UserDictText.Report(words = wordCount, bad = 0, codes = codeCount)
    }

    /** 批量导出为 ZIP（每个词库一份可独立导入的 .txt，外加分类清单） */
    fun writeExportZip(sources: List<ExportSource>, out: OutputStream): Int {
        val usedNames = HashSet<String>()
        val metas = ArrayList<BundleEntryMeta>(sources.size)
        ZipOutputStream(out.buffered()).use { zip ->
            for (src in sources) {
                val base = sanitizeFileName(src.name)
                var fileName = "$base.txt"
                var suffix = 2
                while (!usedNames.add(fileName.lowercase(Locale.ROOT))) {
                    fileName = "${base}_$suffix.txt"
                    suffix++
                }
                zip.putNextEntry(ZipEntry(fileName))
                src.writeContent(zip)
                zip.closeEntry()
                metas += BundleEntryMeta(
                    fileName = fileName,
                    name = src.name,
                    customCategory = src.customCategory,
                    enabled = src.enabled
                )
            }
            zip.putNextEntry(ZipEntry(BUNDLE_META_ENTRY))
            val metaText = json.encodeToString(BundleRoot.serializer(), BundleRoot(dicts = metas))
            zip.write(metaText.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return metas.size
    }

    /** 安全解压批量导出的词库 ZIP（防路径穿越与超限解压），保留原词库名与分类 */
    fun extractImportZip(
        input: InputStream,
        destDir: File,
        isSupportedFile: (String) -> Boolean,
        nameOfFile: (String) -> String,
        maxTotalBytes: Long = 100L * 1024 * 1024
    ): List<ExtractedBundleEntry> {
        destDir.mkdirs()
        val rawExtracted = ArrayList<Pair<String, File>>()
        var bundleMeta: Map<String, BundleEntryMeta> = emptyMap()
        var totalWritten = 0L
        val buffer = ByteArray(8192)
        ZipInputStream(input.buffered()).use { zip ->
            var idx = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                try {
                    if (entry.isDirectory) continue
                    val normalized = entry.name.replace('\\', '/')
                    if (normalized.startsWith("__MACOSX/") || normalized.contains("/__MACOSX/")) continue
                    val baseName = normalized.substringAfterLast('/')
                    if (baseName.isEmpty() || baseName == "." || baseName == ".." || baseName.startsWith("._")) continue
                    if (baseName.equals(BUNDLE_META_ENTRY, ignoreCase = true)) {
                        val metaBytes = readBounded(zip, 1024 * 1024)
                        bundleMeta = runCatching {
                            json.decodeFromString(BundleRoot.serializer(), metaBytes.toString(Charsets.UTF_8))
                                .dicts.associateBy { it.fileName }
                        }.getOrDefault(emptyMap())
                        continue
                    }
                    if (!isSupportedFile(baseName)) continue
                    val safeName = sanitizeFileName(baseName)
                    val target = File(destDir, "${idx++}_$safeName")
                    target.outputStream().use { fos ->
                        while (true) {
                            val n = zip.read(buffer)
                            if (n <= 0) break
                            totalWritten += n
                            if (totalWritten > maxTotalBytes) {
                                error("压缩包内容过大，已中止导入")
                            }
                            fos.write(buffer, 0, n)
                        }
                    }
                    rawExtracted += baseName to target
                } finally {
                    zip.closeEntry()
                }
            }
        }
        return rawExtracted.map { (origFileName, file) ->
            val meta = bundleMeta[origFileName]
            ExtractedBundleEntry(
                dictName = meta?.name?.takeIf { it.isNotBlank() } ?: nameOfFile(origFileName),
                fileName = origFileName,
                customCategory = meta?.customCategory?.takeIf { it.isNotBlank() },
                file = file,
                enabled = meta?.enabled ?: true
            )
        }
    }

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            if (out.size() + n > limit) error("词库清单文件过大")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim('.', ' ')
        return cleaned.ifEmpty { "dict" }.take(80)
    }

    /** 持久化词库条数缓存与自定义分类（放在词库目录内，天然随备份迁移且兼容旧词库） */
    class MetaStore(private val file: File) {

        @Synchronized
        fun readAll(): Map<String, DictMeta> {
            if (!file.isFile) return emptyMap()
            return runCatching {
                json.decodeFromString(MetaRoot.serializer(), file.readText(Charsets.UTF_8)).dicts
            }.getOrDefault(emptyMap())
        }

        @Synchronized
        fun get(name: String): DictMeta? = readAll()[name]

        fun isFresh(meta: DictMeta?, dictFile: File, codesFile: File): Boolean {
            if (meta == null || meta.wordCount == null || meta.codeCount == null) return false
            val dSize = if (dictFile.isFile) dictFile.length() else -1L
            val dMtime = if (dictFile.isFile) dictFile.lastModified() else -1L
            val cSize = if (codesFile.isFile) codesFile.length() else -1L
            val cMtime = if (codesFile.isFile) codesFile.lastModified() else -1L
            return meta.dictSize == dSize &&
                meta.dictMtime == dMtime &&
                meta.codesSize == cSize &&
                meta.codesMtime == cMtime
        }

        @Synchronized
        fun putCounts(
            name: String,
            wordCount: Int,
            codeCount: Int,
            dictFile: File,
            codesFile: File
        ) {
            val map = readAll().toMutableMap()
            val prev = map[name]
            map[name] = DictMeta(
                wordCount = wordCount,
                codeCount = codeCount,
                dictSize = if (dictFile.isFile) dictFile.length() else -1L,
                dictMtime = if (dictFile.isFile) dictFile.lastModified() else -1L,
                codesSize = if (codesFile.isFile) codesFile.length() else -1L,
                codesMtime = if (codesFile.isFile) codesFile.lastModified() else -1L,
                customCategory = prev?.customCategory
            )
            writeAll(map)
        }

        @Synchronized
        fun setCustomCategory(name: String, category: String?) {
            val normalized = category?.trim()?.takeIf {
                it.isNotEmpty() && it != CATEGORY_ALL && it != CATEGORY_BUILTIN
            }
            val map = readAll().toMutableMap()
            val prev = map[name] ?: DictMeta()
            val updated = prev.copy(customCategory = normalized)
            if (updated == DictMeta()) map.remove(name) else map[name] = updated
            writeAll(map)
        }

        @Synchronized
        fun remove(name: String) {
            val map = readAll().toMutableMap()
            if (map.remove(name) != null) writeAll(map)
        }

        private fun writeAll(map: Map<String, DictMeta>) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.ifbtmp")
            try {
                val text = json.encodeToString(MetaRoot.serializer(), MetaRoot(dicts = map))
                tmp.writeText(text, Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            } finally {
                tmp.delete()
            }
        }
    }
}
