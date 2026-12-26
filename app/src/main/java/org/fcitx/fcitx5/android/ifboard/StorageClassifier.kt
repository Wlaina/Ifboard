/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 空间占用的纯路径归类与汇总逻辑（不依赖 Android API，方便单元测试）。
 */
package org.fcitx.fcitx5.android.ifboard

import java.util.Locale

/** 应用文件所在的逻辑根目录 */
enum class StorageRoot {
    /** 安装包本体（base APK、split APKs、nativeLibraryDir） */
    APK,

    /** 应用内部数据目录（applicationInfo.dataDir：含 files/、cache/、databases/、shared_prefs/ 等） */
    INTERNAL_DATA,

    /** 应用外部私有文件目录（getExternalFilesDir(null)：含 data/rime、theme、Download/Ifboard 等） */
    EXTERNAL_FILES,

    /** 应用外部缓存目录（externalCacheDir） */
    EXTERNAL_CACHE,

    /** 设备加密存储目录（API 24+ DataManager.dataDir，与 INTERNAL_DATA 不同时单独扫描） */
    DEVICE_PROTECTED
}

/** 空间占用大类 */
enum class StorageCategory(
    val title: String,
    val defaultNote: String
) {
    APP_SELF("软件本身", "安装包和内置运行文件，这部分删不掉"),
    CHINESE_DICT_AND_SCHEMA("中文词库和方案", "已编译词库缓存、下载的方案、万象词库和雾凇更新"),
    GRAMMAR_MODEL("万象语法模型", "整句与长句联想模型，删掉不影响正常打字"),
    OFFLINE_VOICE("离线语音", "离线说话打字与精准识别模型"),
    OFFLINE_TRANSLATE("离线翻译", "不联网翻译用的语言包"),
    HANDWRITING("手写识别", "离线手写认字模型"),
    JAPANESE_DICT("日语词典", "日语罗马字转换词典"),
    LANGUAGE_PACKS("其他语言词典", "已下载的外语键盘联想词典"),
    LEARNED_AND_PERSONAL("学过的词和个人词库", "打字学到的词、个人词库、补全词条和短语，不在此处一键删除"),
    CLIPBOARD_AND_SYNC("剪贴板与同步文件", "剪贴板记录、缓存图片和同步收到的文件"),
    THEMES_AND_FONTS("主题图片、字体与皮肤", "自定义背景图、键盘皮肤和字体"),
    TEMP_CACHE("临时缓存", "下载残留、图片裁剪和传输临时文件，清理不影响使用"),
    OTHER("其他", "应用设置、同步记录、系统运行缓存等其余文件")
}

/** 待统计的单条文件记录 */
data class ScannedFile(
    val root: StorageRoot,
    val relativePath: String,
    val sizeBytes: Long,
    /** 规范路径等全局唯一标识；传入时用于跨根去重，确保同一文件只算一次 */
    val canonicalId: String? = null
)

/** 单个文件的归类结果 */
data class FileClassification(
    val category: StorageCategory,
    val subKey: String,
    val isTempCache: Boolean = category == StorageCategory.TEMP_CACHE
)

/** 大类下的明细子项 */
data class StorageSubItem(
    val subKey: String,
    val bytes: Long,
    val fileCount: Int
)

/** 单个大类的统计汇总 */
data class CategoryUsage(
    val category: StorageCategory,
    val bytes: Long,
    val fileCount: Int,
    val subItems: List<StorageSubItem>
)

/** 整页统计汇总结果 */
data class StorageSummary(
    val totalBytes: Long,
    val categories: List<CategoryUsage>,
    val uniqueFileCount: Int
)

/**
 * 纯函数路径归类与汇总引擎。
 * 保证：每个文件只统计一次、每条路径都有唯一归属、所有大类加总严格等于总数、每大类子项加总严格等于该大类大小。
 */
object StorageClassifier {

    // 常用子项 key 前缀与常量
    const val SUB_APK = "apk"
    const val SUB_BUILTIN_DATA = "builtin_data"

    const val SUB_RIME_BUILD = "rime_build"
    const val SUB_WANXIANG_DICT = "wanxiang_dict"
    const val SUB_RIME_ICE_UPDATE = "rime_ice_update"
    const val SUB_TABLE_IM = "table_im"
    const val SUB_FCITX_CHINESE = "fcitx_chinese"
    const val SUB_RIME_OTHER = "rime_other"
    const val PREFIX_SCHEMA = "schema:"

    const val SUB_GRAMMAR = "grammar_model"

    const val SUB_VOICE_STREAMING = "voice_streaming"
    const val SUB_VOICE_PRECISE = "voice_precise"
    const val SUB_VOICE_OTHER = "voice_other"

    const val PREFIX_TRANSLATE = "translate:"
    const val SUB_TRANSLATE_OTHER = "translate_other"

    const val SUB_HANDWRITING = "handwriting_model"
    const val SUB_JAPANESE_DICT = "japanese_dict"

    const val PREFIX_LANG_PACK = "lang_pack:"
    const val SUB_LANG_PACK_OTHER = "lang_pack_other"

    const val SUB_RIME_USERDB = "rime_userdb"
    const val SUB_LEARNED_WORDS = "learned_words"
    const val SUB_PERSONAL_PHRASES = "personal_phrases"
    const val SUB_PERSONAL_DICTS = "personal_dicts"
    const val SUB_GLIDE_LEARNED = "glide_learned"

    const val SUB_CLIPBOARD_RECORDS = "clipboard_records"
    const val SUB_SYNCED_FILES = "synced_files"

    const val SUB_THEMES = "themes"
    const val SUB_FONTS = "fonts"

    const val SUB_TEMP_DOWNLOAD = "temp_download"
    const val SUB_TEMP_XFER = "temp_xfer"
    const val SUB_TEMP_GENERAL = "temp_general"

    const val SUB_OTHER_BACKUP_UNDO = "other_backup_undo"
    const val SUB_OTHER_GENERAL = "other_general"

    const val DEFAULT_VOICE_STREAMING_DIR =
        "sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05"
    const val DEFAULT_VOICE_PRECISE_DIR =
        "sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03"

    private val FONT_EXTENSIONS = setOf("ttf", "otf", "ttc", "woff", "woff2")

    /** 统一分隔符、去掉前导 `./` 与多余斜杠，便于纯逻辑匹配和去重 */
    fun normalizePath(raw: String): String {
        val parts = raw.replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() && it != "." }
        return parts.joinToString("/")
    }

    /**
     * 从离线翻译子目录名提取目标语言代码（如 `zh-en` / `en-zh` -> `zh`，`zh-TW-en` / `en-zh-TW` -> `zh-TW`）。
     * 无法识别时返回 null。
     */
    fun extractTranslateLang(dirName: String): String? {
        val clean = dirName.trim()
        if (clean.isEmpty() || clean.contains(".del")) return null
        return when {
            clean.startsWith("en-") && clean.length > 3 -> clean.removePrefix("en-")
            clean.endsWith("-en") && clean.length > 3 -> clean.removeSuffix("-en")
            else -> null
        }
    }

    /**
     * 将方案清单里的相对文件路径映射到所属已安装方案 ID。
     * 若两个已安装方案共享同一词典文件，只归属排在前面的那个方案，避免重复统计。
     */
    fun buildCatalogFileMap(
        catalogFilesBySchemaId: List<Pair<String, List<String>>>,
        installedSchemaIds: Set<String>
    ): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for ((schemaId, files) in catalogFilesBySchemaId) {
            if (schemaId !in installedSchemaIds) continue
            for (raw in files) {
                val norm = normalizePath(raw)
                if (norm.isNotEmpty() && norm !in map) {
                    map[norm] = schemaId
                }
            }
        }
        return map
    }

    /** 按根目录与相对路径归类单个文件 */
    fun classify(
        root: StorageRoot,
        relativePath: String,
        catalogFileToSchemaId: Map<String, String> = emptyMap(),
        voiceStreamingDir: String = DEFAULT_VOICE_STREAMING_DIR,
        voicePreciseDir: String = DEFAULT_VOICE_PRECISE_DIR
    ): FileClassification {
        val path = normalizePath(relativePath)
        return when (root) {
            StorageRoot.APK -> FileClassification(StorageCategory.APP_SELF, SUB_APK)
            StorageRoot.EXTERNAL_CACHE -> FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_GENERAL)
            StorageRoot.DEVICE_PROTECTED -> classifyDeviceProtected(path)
            StorageRoot.INTERNAL_DATA -> classifyInternalData(path, voiceStreamingDir, voicePreciseDir)
            StorageRoot.EXTERNAL_FILES -> classifyExternalFiles(path, catalogFileToSchemaId)
        }
    }

    private fun classifyDeviceProtected(path: String): FileClassification {
        val top = path.substringBefore('/')
        return when {
            top == "usr" || path == "README.md" || isDataDescriptor(path) ->
                FileClassification(StorageCategory.APP_SELF, SUB_BUILTIN_DATA)
            top == "cache" ->
                FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_GENERAL)
            else ->
                FileClassification(StorageCategory.OTHER, SUB_OTHER_GENERAL)
        }
    }

    private fun classifyInternalData(
        path: String,
        voiceStreamingDir: String,
        voicePreciseDir: String
    ): FileClassification {
        val top = path.substringBefore('/')
        val rest = if ('/' in path) path.substringAfter('/') else ""
        return when (top) {
            // API < 24 时 DataManager.dataDir 与 INTERNAL_DATA 相同
            "usr" -> FileClassification(StorageCategory.APP_SELF, SUB_BUILTIN_DATA)
            "README.md" -> FileClassification(StorageCategory.APP_SELF, SUB_BUILTIN_DATA)
            "databases" -> {
                val dbName = rest.substringBefore('/')
                if (dbName.startsWith("clbdb")) {
                    FileClassification(StorageCategory.CLIPBOARD_AND_SYNC, SUB_CLIPBOARD_RECORDS)
                } else {
                    FileClassification(StorageCategory.OTHER, SUB_OTHER_GENERAL)
                }
            }
            "cache" -> classifyInternalCache(rest)
            "files" -> classifyInternalFiles(rest, voiceStreamingDir, voicePreciseDir)
            else -> {
                if (isDataDescriptor(path)) FileClassification(StorageCategory.APP_SELF, SUB_BUILTIN_DATA)
                else FileClassification(StorageCategory.OTHER, SUB_OTHER_GENERAL)
            }
        }
    }

    private fun classifyInternalCache(rest: String): FileClassification {
        val sub = rest.substringBefore('/')
        val tail = if ('/' in rest) rest.substringAfter('/') else ""
        return when (sub) {
            "clip_images" -> {
                val entry = tail.substringBefore('/')
                if (entry.startsWith("files_")) {
                    FileClassification(StorageCategory.CLIPBOARD_AND_SYNC, SUB_SYNCED_FILES)
                } else {
                    FileClassification(StorageCategory.CLIPBOARD_AND_SYNC, SUB_CLIPBOARD_RECORDS)
                }
            }
            "xfer" -> FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_XFER)
            else -> FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_GENERAL)
        }
    }

    private fun classifyInternalFiles(
        rest: String,
        voiceStreamingDir: String,
        voicePreciseDir: String
    ): FileClassification {
        val sub = rest.substringBefore('/')
        val tail = if ('/' in rest) rest.substringAfter('/') else ""
        return when (sub) {
            "offline_voice" -> classifyOfflineVoice(tail, voiceStreamingDir, voicePreciseDir)
            "offline_translate" -> classifyOfflineTranslate(tail)
            "handwriting" -> {
                if (isTempFileName(tail)) FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_DOWNLOAD)
                else FileClassification(StorageCategory.HANDWRITING, SUB_HANDWRITING)
            }
            "glide_user.txt", "glide_words.txt" ->
                FileClassification(StorageCategory.LEARNED_AND_PERSONAL, SUB_GLIDE_LEARNED)
            "ifboard_pins.json" ->
                FileClassification(StorageCategory.CLIPBOARD_AND_SYNC, SUB_CLIPBOARD_RECORDS)
            "before_import.zip" ->
                FileClassification(StorageCategory.OTHER, SUB_OTHER_BACKUP_UNDO)
            "before_import.zip.tmp" ->
                FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_GENERAL)
            else -> FileClassification(StorageCategory.OTHER, SUB_OTHER_GENERAL)
        }
    }

    private fun classifyOfflineVoice(
        tail: String,
        voiceStreamingDir: String,
        voicePreciseDir: String
    ): FileClassification {
        val child = tail.substringBefore('/')
        if (child.isEmpty()) return FileClassification(StorageCategory.OFFLINE_VOICE, SUB_VOICE_OTHER)
        if (child.endsWith(".staging") || child.endsWith(".part") || child.endsWith(".tar.bz2") || isTempFileName(tail)) {
            return FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_DOWNLOAD)
        }
        val subKey = when {
            child == voiceStreamingDir || child.contains("streaming") -> SUB_VOICE_STREAMING
            child == voicePreciseDir || child.startsWith("sherpa-onnx-") -> SUB_VOICE_PRECISE
            else -> SUB_VOICE_OTHER
        }
        return FileClassification(StorageCategory.OFFLINE_VOICE, subKey)
    }

    private fun classifyOfflineTranslate(tail: String): FileClassification {
        val dirName = tail.substringBefore('/')
        if (dirName.isEmpty()) return FileClassification(StorageCategory.OFFLINE_TRANSLATE, SUB_TRANSLATE_OTHER)
        if (".del" in dirName || isTempFileName(tail)) {
            return FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_DOWNLOAD)
        }
        val lang = extractTranslateLang(dirName)
        return if (lang != null) {
            FileClassification(StorageCategory.OFFLINE_TRANSLATE, "$PREFIX_TRANSLATE$lang")
        } else {
            FileClassification(StorageCategory.OFFLINE_TRANSLATE, SUB_TRANSLATE_OTHER)
        }
    }

    private fun classifyExternalFiles(
        path: String,
        catalogFileToSchemaId: Map<String, String>
    ): FileClassification {
        val top = path.substringBefore('/')
        val rest = if ('/' in path) path.substringAfter('/') else ""
        return when (top) {
            "theme" -> {
                val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val sub = if (ext in FONT_EXTENSIONS) SUB_FONTS else SUB_THEMES
                FileClassification(StorageCategory.THEMES_AND_FONTS, sub)
            }
            "fonts" -> FileClassification(StorageCategory.THEMES_AND_FONTS, SUB_FONTS)
            "Download" -> {
                if (rest == "Ifboard" || rest.startsWith("Ifboard/")) {
                    FileClassification(StorageCategory.CLIPBOARD_AND_SYNC, SUB_SYNCED_FILES)
                } else {
                    FileClassification(StorageCategory.OTHER, SUB_OTHER_GENERAL)
                }
            }
            "data" -> classifyExternalData(rest, catalogFileToSchemaId)
            else -> {
                val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext in FONT_EXTENSIONS) FileClassification(StorageCategory.THEMES_AND_FONTS, SUB_FONTS)
                else FileClassification(StorageCategory.OTHER, SUB_OTHER_GENERAL)
            }
        }
    }

    private fun classifyExternalData(
        rest: String,
        catalogFileToSchemaId: Map<String, String>
    ): FileClassification {
        val sub = rest.substringBefore('/')
        val tail = if ('/' in rest) rest.substringAfter('/') else ""
        if (FcitxChineseData.owns(rest)) {
            return if (rest.endsWith(".part")) FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_DOWNLOAD)
            else FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, SUB_FCITX_CHINESE)
        }
        return when (sub) {
            "rime" -> classifyRime(tail, catalogFileToSchemaId)
            "anthy" -> classifyAnthy(tail)
            "lang_dicts" -> classifyLangDicts(tail)
            "pinyin" -> FileClassification(StorageCategory.LEARNED_AND_PERSONAL, SUB_PERSONAL_DICTS)
            "table", "inputmethod" -> FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, SUB_TABLE_IM)
            "data" -> {
                if (tail == "quickphrase.d" || tail.startsWith("quickphrase.d/")) {
                    FileClassification(StorageCategory.LEARNED_AND_PERSONAL, SUB_PERSONAL_PHRASES)
                } else {
                    FileClassification(StorageCategory.OTHER, SUB_OTHER_GENERAL)
                }
            }
            else -> FileClassification(StorageCategory.OTHER, SUB_OTHER_GENERAL)
        }
    }

    private fun classifyRime(
        tail: String,
        catalogFileToSchemaId: Map<String, String>
    ): FileClassification {
        if (tail.isEmpty()) return FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, SUB_RIME_OTHER)
        val first = tail.substringBefore('/')
        val fileName = tail.substringAfterLast('/')

        // 1. 临时下载/替换目录与临时文件
        if (first == ".temp.userdb" ||
            first == "wanxiang_dicts.part" ||
            first == "wanxiang_dicts.bak" ||
            first == "cn_dicts.part" ||
            first == "cn_dicts.bak" ||
            isTempFileName(fileName)
        ) {
            return FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_DOWNLOAD)
        }

        // 2. 万象语法模型（*.gram）
        if ('/' !in tail && fileName.endsWith(".gram")) {
            return FileClassification(StorageCategory.GRAMMAR_MODEL, SUB_GRAMMAR)
        }

        // 3. 万象词库 / 雾凇更新 / 编译缓存
        if (first == "wanxiang_dicts") {
            return FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, SUB_WANXIANG_DICT)
        }
        if (first == "cn_dicts") {
            return FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, SUB_RIME_ICE_UPDATE)
        }
        if (first == "build") {
            return FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, SUB_RIME_BUILD)
        }

        // 4. 学过的词和个人词库（受保护，绝不在此处一键删除）
        if (first.endsWith(".userdb") || first == "sync") {
            return FileClassification(StorageCategory.LEARNED_AND_PERSONAL, SUB_RIME_USERDB)
        }
        if ('/' !in tail) {
            when (fileName) {
                WordLearner.LEARN_FILE, WordLearner.BLOCK_FILE ->
                    return FileClassification(StorageCategory.LEARNED_AND_PERSONAL, SUB_LEARNED_WORDS)
                WordLearner.MANUAL_FILE ->
                    return FileClassification(StorageCategory.LEARNED_AND_PERSONAL, SUB_PERSONAL_PHRASES)
                "ifb_user.dict.yaml", "ifb_codes.txt", "custom_phrase.txt" ->
                    return FileClassification(StorageCategory.LEARNED_AND_PERSONAL, SUB_PERSONAL_DICTS)
            }
        }

        // 5. 从方案清单下载的方案文件
        catalogFileToSchemaId[tail]?.let { schemaId ->
            return FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, "$PREFIX_SCHEMA$schemaId")
        }

        // 6. 其余 Rime 方案和配置
        return FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, SUB_RIME_OTHER)
    }

    private fun classifyAnthy(tail: String): FileClassification {
        val fileName = tail.substringAfterLast('/')
        if (isTempFileName(fileName)) {
            return FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_DOWNLOAD)
        }
        // anthy.dic 与 anthy-unicode.conf 是下载的日语词典；其余（如个人学习记录）归入个人词库
        return if ('/' !in tail && (fileName == "anthy.dic" || fileName == "anthy-unicode.conf")) {
            FileClassification(StorageCategory.JAPANESE_DICT, SUB_JAPANESE_DICT)
        } else {
            FileClassification(StorageCategory.LEARNED_AND_PERSONAL, SUB_LEARNED_WORDS)
        }
    }

    private fun classifyLangDicts(tail: String): FileClassification {
        val fileName = tail.substringAfterLast('/')
        if (isTempFileName(fileName)) {
            return FileClassification(StorageCategory.TEMP_CACHE, SUB_TEMP_DOWNLOAD)
        }
        if ('/' !in tail && fileName.endsWith(".tsv") && fileName.length > 4) {
            val code = fileName.removeSuffix(".tsv")
            return FileClassification(StorageCategory.LANGUAGE_PACKS, "$PREFIX_LANG_PACK$code")
        }
        return FileClassification(StorageCategory.LANGUAGE_PACKS, SUB_LANG_PACK_OTHER)
    }

    private fun isTempFileName(pathOrName: String): Boolean {
        val name = pathOrName.substringAfterLast('/')
        return name.endsWith(".part") || name.endsWith(".ifbtmp") || name.endsWith(".tmp")
    }

    private fun isDataDescriptor(path: String): Boolean =
        path == "data_descriptor.json" || (path.startsWith("data_descriptor") && path.endsWith(".json"))

    /**
     * 对扫描到的文件去重、归类并汇总。
     * 保证每个文件只算一次，且所有分类之和严格等于 [StorageSummary.totalBytes]。
     */
    fun aggregate(
        files: Iterable<ScannedFile>,
        catalogFileToSchemaId: Map<String, String> = emptyMap(),
        voiceStreamingDir: String = DEFAULT_VOICE_STREAMING_DIR,
        voicePreciseDir: String = DEFAULT_VOICE_PRECISE_DIR
    ): StorageSummary {
        val seen = HashSet<String>()
        val catBytes = LinkedHashMap<StorageCategory, Long>()
        val catCounts = LinkedHashMap<StorageCategory, Int>()
        val subBytes = LinkedHashMap<StorageCategory, LinkedHashMap<String, Long>>()
        val subCounts = LinkedHashMap<StorageCategory, LinkedHashMap<String, Int>>()

        var totalBytes = 0L
        var uniqueFiles = 0

        for (entry in files) {
            val normPath = normalizePath(entry.relativePath)
            val dedupeKey = entry.canonicalId?.takeIf { it.isNotEmpty() }
                ?: "${entry.root.name}:$normPath"
            if (!seen.add(dedupeKey)) continue

            val size = entry.sizeBytes.coerceAtLeast(0L)
            val cls = classify(
                root = entry.root,
                relativePath = normPath,
                catalogFileToSchemaId = catalogFileToSchemaId,
                voiceStreamingDir = voiceStreamingDir,
                voicePreciseDir = voicePreciseDir
            )

            totalBytes += size
            uniqueFiles++
            catBytes[cls.category] = (catBytes[cls.category] ?: 0L) + size
            catCounts[cls.category] = (catCounts[cls.category] ?: 0) + 1

            val sb = subBytes.getOrPut(cls.category) { LinkedHashMap() }
            val sc = subCounts.getOrPut(cls.category) { LinkedHashMap() }
            sb[cls.subKey] = (sb[cls.subKey] ?: 0L) + size
            sc[cls.subKey] = (sc[cls.subKey] ?: 0) + 1
        }

        val categories = catBytes.entries
            .filter { it.value > 0L }
            .map { (cat, bytes) ->
                val sb = subBytes[cat].orEmpty()
                val sc = subCounts[cat].orEmpty()
                val subs = sb.entries
                    .filter { it.value > 0L }
                    .map { (k, b) -> StorageSubItem(k, b, sc[k] ?: 0) }
                    .sortedWith(compareByDescending<StorageSubItem> { it.bytes }.thenBy { it.subKey })
                CategoryUsage(
                    category = cat,
                    bytes = bytes,
                    fileCount = catCounts[cat] ?: 0,
                    subItems = subs
                )
            }
            .sortedWith(compareByDescending<CategoryUsage> { it.bytes }.thenBy { it.category.ordinal })

        return StorageSummary(
            totalBytes = totalBytes,
            categories = categories,
            uniqueFileCount = uniqueFiles
        )
    }

    /** 易读的空间大小文案（如 `0 B`、`24 KB`、`18.5 MB`、`402 MB`、`1.24 GB`） */
    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb * 10.0 -> String.format(Locale.US, "%.1f GB", bytes / gb)
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb * 100.0 -> String.format(Locale.US, "%.0f MB", bytes / mb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", (bytes / kb).coerceAtLeast(1.0))
            else -> "$bytes B"
        }
    }
}
