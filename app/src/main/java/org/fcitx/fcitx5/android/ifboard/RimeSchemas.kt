/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: Rime 输入方案管理 —— 列出可用方案、勾选启用（写 default.custom.yaml 的 schema_list）、
 * 从 zip / yaml 导入用户自己的方案。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.widget.Toast
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.data.DataManager
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

object RimeSchemas {

    /** 自动补全方案配置：关掉后 Ifboard 不再新建或改写任何 *.custom.yaml */
    const val PREF_AUTO_PATCH = "ifb_schema_auto_patch"

    fun autoPatch(ctx: Context) =
        PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_AUTO_PATCH, true)

    enum class Category(val title: String, val subtitle: String) {
        FullPinyin("全拼", "26 键、九键、14 键、18 键与繁体全拼"),
        DoublePinyin("双拼", "声母韵母各一键，击键更少"),
        Shape("形码", "字形拆字与音形方案，重码少"),
        BopomofoDialect("注音与方言", "台湾注音、粤语拼音等"),
        Stroke("笔画", "按笔画顺序输入，不会拼音也能打"),
        Custom("自己导入的", "从本地导入的自定义方案")
    }

    data class Schema(
        val id: String,
        val name: String,
        val note: String,
        val builtin: Boolean,
        val category: Category = categoryOf(id, builtin)
    )

    @Serializable
    data class CatalogFile(
        val path: String,
        val url: String,
        val mirror: String? = null,
        val sha256: String,
        val size: Long
    )

    @Serializable
    data class CatalogEntry(
        val id: String,
        val name: String,
        val category: String,
        val note: String = "",
        val license: String = "",
        val version: String = "",
        val touchOnly: Boolean = false,
        val platforms: List<String> = emptyList(),
        val files: List<CatalogFile> = emptyList()
    ) {
        val totalSize: Long get() = files.sumOf { it.size.coerceAtLeast(0L) }
        val resolvedCategory: Category get() = parseCategory(category, id)
    }

    @Serializable
    private data class CatalogRoot(val schemas: List<CatalogEntry> = emptyList())

    sealed class DownloadState {
        data object Idle : DownloadState()
        data class Downloading(val doneBytes: Long, val totalBytes: Long, val fileIndex: Int, val fileCount: Int) : DownloadState()
        data class Failed(val message: String) : DownloadState()
    }

    private data class BuiltinMeta(val category: Category, val note: String)

    /** 内置方案的顺序、分类与一句话适用说明 */
    private val builtinMeta = linkedMapOf(
        "rime_ice" to BuiltinMeta(Category.FullPinyin, "标准 26 键全拼，词库齐全，推荐大多数人使用"),
        "t9" to BuiltinMeta(Category.FullPinyin, "3×3 九宫格大键，单手拇指打字最顺手，与全拼共用词库"),
        "ifb_pinyin_14" to BuiltinMeta(Category.FullPinyin, "14 个大键减少误触，适合屏幕偏小或习惯宽键帽的用户"),
        "ifb_pinyin_18" to BuiltinMeta(Category.FullPinyin, "18 键兼顾大键帽与低重码，比 26 键更宽松"),
        "luna_pinyin" to BuiltinMeta(Category.FullPinyin, "繁体词库全拼，适合直接输入繁体中文的用户"),
        "double_pinyin_flypy" to BuiltinMeta(Category.DoublePinyin, "流行度最高的双拼，每字两键且支持滑行输入"),
        "double_pinyin" to BuiltinMeta(Category.DoublePinyin, "自然码键位，适合习惯经典双拼的用户"),
        "double_pinyin_mspy" to BuiltinMeta(Category.DoublePinyin, "微软拼音双拼键位，适合从 Windows 迁移的用户"),
        "double_pinyin_sogou" to BuiltinMeta(Category.DoublePinyin, "搜狗默认双拼键位，适合搜狗双拼老用户"),
        "double_pinyin_abc" to BuiltinMeta(Category.DoublePinyin, "智能 ABC 双拼键位，适合习惯该方案的老用户"),
        "double_pinyin_ziguang" to BuiltinMeta(Category.DoublePinyin, "紫光华宇双拼键位，适合紫光双拼用户"),
        "double_pinyin_jiajia" to BuiltinMeta(Category.DoublePinyin, "拼音加加双拼键位，适合拼音加加老用户"),
        "ifb_moqi_xh" to BuiltinMeta(Category.Shape, "小鹤双拼加开源墨奇形码，打满四码自动上屏，适合进阶提速"),
        "stroke" to BuiltinMeta(Category.Stroke, "按横、竖、撇、点、折的笔顺打字，不会拼音也能用")
    )

    /** 方案文件里写的是繁体名字，界面上统一用简体 */
    private val plainNames = mapOf("stroke" to "五笔画", "luna_pinyin" to "明月拼音（繁体）")

    /** 键盘上只知道方案文件里写的名字（空格键、切换列表），和设置里叫一样的 */
    fun plainName(raw: String) = if (raw == "朙月拼音") plainNames.getValue("luna_pinyin") else raw

    /** 只给别的方案当依赖、单独启用没有意义的方案 */
    private val helperOnly = setOf(
        "melt_eng", "radical_pinyin", "luna_pinyin_fluency", "luna_pinyin_simp",
        "luna_pinyin_tw", "luna_quanpin", "pinyin_simp", "terra_pinyin"
    )

    private val catalogJson = Json { ignoreUnknownKeys = true }

    internal fun parseCategory(raw: String, id: String = ""): Category = when (raw.trim().lowercase(Locale.ROOT)) {
        "full_pinyin", "quanpin", "pinyin", "全拼" -> Category.FullPinyin
        "double_pinyin", "shuangpin", "flypy", "双拼" -> Category.DoublePinyin
        "shape", "shape_code", "xingma", "wubi", "cangjie", "形码" -> Category.Shape
        "bopomofo", "zhuyin", "dialect", "bopomofo_dialect", "cantonese", "jyutping", "注音与方言" -> Category.BopomofoDialect
        "stroke", "笔画" -> Category.Stroke
        else -> categoryOf(id, builtin = false)
    }

    internal fun categoryOf(id: String, builtin: Boolean): Category {
        builtinMeta[id]?.let { return it.category }
        val lower = id.lowercase(Locale.ROOT)
        return when {
            lower == "t9" || lower.startsWith("ifb_pinyin_") || lower == "rime_ice" || lower == "luna_pinyin" ->
                Category.FullPinyin
            lower.startsWith("double_pinyin") -> Category.DoublePinyin
            lower.contains("wubi") || lower.contains("cangjie") || lower.contains("quick") || lower.contains("moqi") ->
                Category.Shape
            lower.contains("bopomofo") || lower.contains("jyut") || lower.contains("cantonese") ->
                Category.BopomofoDialect
            lower == "stroke" -> Category.Stroke
            else -> if (builtin) Category.FullPinyin else Category.Custom
        }
    }

    private const val SUFFIX = ".schema.yaml"
    private const val CATALOG_ASSET = "ifboard/catalog/schemas.json"

    fun userDir(ctx: Context) = File(ctx.getExternalFilesDir(null), "data/rime")
    private fun sharedDir() = File(DataManager.dataDir, "usr/share/rime-data")

    fun list(ctx: Context): List<Schema> =
        list(userDir(ctx), sharedDir(), loadCatalog(ctx)).map { it.copy(name = WanxiangDict.schemaName(ctx, it.name)) }

    internal fun list(userDir: File, sharedDir: File, catalog: List<CatalogEntry> = emptyList()): List<Schema> {
        fun ids(dir: File) = dir.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(SUFFIX) }.map { it.name.removeSuffix(SUFFIX) }
        val user = ids(userDir).toSet()
        val shared = ids(sharedDir).toSet()
        val catalogById = catalog.associateBy { it.id }
        fun fileOf(id: String) = File(if (id in user) userDir else sharedDir, id + SUFFIX)
        val builtin = builtinMeta.filterKeys { it in user || it in shared }
            .map { (id, meta) -> Schema(id, plainNames[id] ?: nameOf(fileOf(id)) ?: id, meta.note, true, meta.category) }
        val downloadedFromCatalog = catalog.filter { it.id !in builtinMeta && it.id in user }
            .map { c -> Schema(c.id, c.name.ifBlank { nameOf(fileOf(c.id)) ?: c.id }, c.note, false, c.resolvedCategory) }
        val own = (user - builtinMeta.keys - catalogById.keys - helperOnly).sorted()
            .map { Schema(it, nameOf(fileOf(it)) ?: it, "自己导入的方案", false, Category.Custom) }
        return builtin + downloadedFromCatalog + own
    }

    /** 列出按分类归组后的已安装与可下载方案 */
    data class DisplayItem(
        val id: String,
        val name: String,
        val note: String,
        val category: Category,
        val installed: Boolean,
        val catalogEntry: CatalogEntry? = null
    )

    fun loadCatalog(ctx: Context): List<CatalogEntry> = runCatching {
        ctx.assets.open(CATALOG_ASSET).bufferedReader(Charsets.UTF_8).use { parseCatalogJson(it.readText()) }
    }.onFailure { Timber.w(it, "Failed to load $CATALOG_ASSET") }.getOrDefault(emptyList())

    internal fun parseCatalogJson(text: String): List<CatalogEntry> {
        if (text.isBlank()) return emptyList()
        return catalogJson.decodeFromString(CatalogRoot.serializer(), text).schemas
            .filter { it.id.isNotBlank() && it.files.isNotEmpty() }
    }

    fun categorized(ctx: Context): Map<Category, List<DisplayItem>> =
        categorized(userDir(ctx), sharedDir(), loadCatalog(ctx)).mapValues { (_, items) ->
            items.map { it.copy(name = WanxiangDict.schemaName(ctx, it.name)) }
        }

    internal fun categorized(
        userDir: File,
        sharedDir: File,
        catalog: List<CatalogEntry>
    ): Map<Category, List<DisplayItem>> {
        val installed = list(userDir, sharedDir, catalog)
        val installedIds = installed.mapTo(HashSet()) { it.id }
        val catalogById = catalog.associateBy { it.id }
        val map = linkedMapOf<Category, MutableList<DisplayItem>>()
        Category.entries.forEach { map[it] = ArrayList() }

        for (s in installed) {
            map.getValue(s.category).add(
                DisplayItem(
                    id = s.id,
                    name = s.name,
                    note = s.note,
                    category = s.category,
                    installed = true,
                    catalogEntry = catalogById[s.id]
                )
            )
        }
        for (c in catalog) {
            if (c.id in installedIds) continue
            map.getValue(c.resolvedCategory).add(
                DisplayItem(
                    id = c.id,
                    name = c.name.ifBlank { c.id },
                    note = c.note,
                    category = c.resolvedCategory,
                    installed = false,
                    catalogEntry = c
                )
            )
        }
        return map
    }

    // ---------------------------------------------------------------- 可下载方案安装

    private val _downloads = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadState>> = _downloads
    private val downloadJobs = ConcurrentHashMap<String, Job>()

    fun downloadStateOf(id: String): DownloadState = _downloads.value[id] ?: DownloadState.Idle
    fun isDownloading(id: String): Boolean = downloadJobs[id]?.isActive == true

    private fun setDownloadState(id: String, s: DownloadState) {
        _downloads.update { cur -> if (s is DownloadState.Idle) cur - id else cur + (id to s) }
    }

    fun downloadFromCatalog(ctx: Context, entry: CatalogEntry, onInstalled: (() -> Unit)? = null) {
        if (isDownloading(entry.id) || entry.files.isEmpty()) return
        val app = ctx.applicationContext
        val totalBytes = entry.totalSize
        setDownloadState(entry.id, DownloadState.Downloading(0L, totalBytes, 0, entry.files.size))
        val job = FcitxApplication.getInstance().coroutineScope.launch {
            try {
                val on = withContext(Dispatchers.IO) {
                    downloadAndInstall(app, entry)
                    if (autoPatch(app)) ZhuyinScript.ensurePatch(userDir(app))
                    // 下载完自动加入已启用列表，离开页面或立即触发部署
                    val now = enabled(app)
                    entry.id in now || setEnabled(app, (now + entry.id).distinct())
                }
                setDownloadState(entry.id, DownloadState.Idle)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        app,
                        if (on) "「${entry.name}」已下载并启用，正在编译方案…"
                        else "「${entry.name}」已下载。你的 default.custom.yaml 用了自定义写法，请在文件的 schema_list 里加上它",
                        Toast.LENGTH_LONG
                    ).show()
                    onInstalled?.invoke()
                }
                withContext(Dispatchers.IO) { IfboardSync.rimeDeploy() }
            } catch (e: CancellationException) {
                setDownloadState(entry.id, DownloadState.Idle)
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "Catalog schema ${entry.id} download failed")
                setDownloadState(entry.id, DownloadState.Failed(e.message ?: e.javaClass.simpleName))
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, "「${entry.name}」下载失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                downloadJobs.remove(entry.id)
            }
        }
        downloadJobs[entry.id] = job
    }

    fun cancelDownload(id: String) {
        downloadJobs.remove(id)?.cancel()
        setDownloadState(id, DownloadState.Idle)
    }

    internal fun sanitizeRelativePath(rel: String): String {
        val norm = rel.replace('\\', '/').trim().trimStart('/')
        if (norm.isEmpty() || norm.contains("..") || norm.contains(':') || isProtected(norm)) {
            error("方案文件路径不安全：$rel")
        }
        return norm
    }

    /** 从清单下载来的方案可以删；自带的和自己导入的不在这里删 */
    fun removable(item: DisplayItem): Boolean =
        item.installed && item.catalogEntry != null && item.id !in builtinMeta

    /** 删掉 [id] 时可以一起删的文件：别的已装方案还在用的词典要留下 */
    internal fun removableFiles(userDir: File, catalog: List<CatalogEntry>, id: String): List<File> {
        val entry = catalog.firstOrNull { it.id == id } ?: return emptyList()
        val keep = catalog.filter { it.id != id && File(userDir, it.id + SUFFIX).isFile }
            .flatMapTo(HashSet()) { e -> e.files.map { it.path } }
        // 自己导入的方案也可能引用同一本词典
        val catalogIds = catalog.mapTo(HashSet()) { it.id }
        val others = userDir.listFiles().orEmpty()
            .filter { it.name.endsWith(SUFFIX) && it.name.removeSuffix(SUFFIX) !in catalogIds && entry.files.none { f -> f.path == it.name } }
            .map { runCatching { it.readText() }.getOrDefault("") }
        return entry.files.map { it.path }
            .filter { it !in keep }
            .filter { p ->
                val stem = p.substringAfterLast('/').removeSuffix(".dict.yaml").removeSuffix(SUFFIX).removeSuffix(".yaml")
                p == id + SUFFIX || others.none { Regex("\\b${Regex.escape(stem)}\\b").containsMatchIn(it) }
            }
            .map { File(userDir, sanitizeRelativePath(it)) }
    }

    /** 停用并删除一个下载来的方案；返回 null 表示成功，否则是给用户看的原因 */
    fun remove(ctx: Context, id: String): String? {
        if (isDownloading(id)) return "正在下载，先取消再删除"
        val now = enabled(ctx)
        if (id in now) {
            val next = now - id
            if (next.isEmpty()) return "至少要保留一个方案，先启用别的再删"
            if (!setEnabled(ctx, next)) return "你的 default.custom.yaml 用了自定义写法，请先在文件里去掉它"
        }
        val dir = userDir(ctx)
        val files = removableFiles(dir, loadCatalog(ctx), id)
        // 先删方案文件，免得删到一半还显示成已安装
        files.sortedByDescending { it.name == id + SUFFIX }.forEach { it.delete() }
        File(dir, "build").listFiles().orEmpty()
            .filter { b -> files.any { b.name.startsWith(it.name.removeSuffix(".dict.yaml").removeSuffix(SUFFIX) + ".") } }
            .forEach { it.delete() }
        // 我们自己补的那份配置也收走；用户改过的留着
        File(dir, "$id.custom.yaml").takeIf { SettingsSync.ANDROID_DEFAULT_MARKER in it.readTextOrEmpty() }?.delete()
        setDownloadState(id, DownloadState.Idle)
        return null
    }

    private suspend fun downloadAndInstall(ctx: Context, entry: CatalogEntry) = withContext(Dispatchers.IO) {
        val staging = File(ctx.cacheDir, "catalog_${entry.id}_${System.currentTimeMillis()}").apply { mkdirs() }
        val totalBytes = entry.totalSize
        var doneBefore = 0L
        try {
            val staged = ArrayList<Pair<String, File>>(entry.files.size)
            entry.files.forEachIndexed { idx, f ->
                ensureActive()
                val rel = sanitizeRelativePath(f.path)
                val dest = File(staging, rel)
                dest.parentFile?.mkdirs()
                val urls = listOfNotNull(f.url.takeIf { it.isNotBlank() }, f.mirror?.takeIf { it.isNotBlank() })
                var lastErr: Throwable? = null
                var ok = false
                for (u in urls) {
                    try {
                        val req = Request.Builder().url(u).build()
                        val sha = IfboardSync.executeFriendly(IfboardHttp.download, req).use { resp ->
                            if (!resp.isSuccessful) error("服务器返回 ${resp.code}")
                            val body = resp.body ?: error("没有内容")
                            // 先下到暂存目录，编译后的方案文件还要再占一份
                            if (idx == 0) IfboardHttp.requireSpace(staging, (totalBytes - doneBefore) * 2)
                            dest.outputStream().use { out ->
                                JapaneseDict.copyHashed(body.byteStream(), out) { cur ->
                                    ensureActive()
                                    setDownloadState(
                                        entry.id,
                                        DownloadState.Downloading(doneBefore + cur, totalBytes, idx + 1, entry.files.size)
                                    )
                                }
                            }
                        }
                        if (f.size > 0 && dest.length() != f.size) error("文件大小不符：$rel")
                        if (f.sha256.isNotBlank() && !sha.equals(f.sha256, ignoreCase = true)) {
                            error("文件校验失败：$rel")
                        }
                        ok = true
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Timber.w(e, "Catalog schema ${entry.id} source failed: $u")
                        lastErr = lastErr ?: e
                    }
                }
                if (!ok) throw lastErr ?: IllegalStateException("下载失败：$rel")
                doneBefore += dest.length()
                staged += rel to dest
            }
            val destRoot = userDir(ctx).apply { mkdirs() }
            // 方案文件最后落地：中途被系统结束时，词典不全的方案不会显示成已安装
            for ((rel, src) in staged.sortedBy { it.first.endsWith(SUFFIX) }) {
                val target = File(destRoot, rel)
                writeAtomically(target, src.readBytes())
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    internal fun nameOf(file: File): String? {
        if (!file.isFile) return null
        var inSchema = false
        file.useLines { lines ->
            for (line in lines) {
                if (line.startsWith("schema:")) { inSchema = true; continue }
                if (!inSchema) continue
                if (line.isNotBlank() && !line[0].isWhitespace() && line[0] != '#') return null
                val m = Regex("^\\s+name:\\s*(.+?)\\s*$").find(line) ?: continue
                return scalar(m.groupValues[1]).takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    private fun scalar(raw: String): String {
        val v = raw.trim()
        if (v.isNotEmpty() && (v[0] == '"' || v[0] == '\'')) return v.drop(1).substringBefore(v[0])
        return v.substringBefore(" #").trim()
    }

    // ---------------------------------------------------------------- 启用列表

    fun enabled(ctx: Context): List<String> =
        parseSchemaList(File(userDir(ctx), "default.custom.yaml").readTextOrEmpty())
            ?: parseSchemaList(File(userDir(ctx), "default.yaml").readTextOrEmpty())
            ?: parseSchemaList(File(sharedDir(), "default.yaml").readTextOrEmpty())
            ?: emptyList()

    private fun File.readTextOrEmpty() = if (isFile) readText().removePrefix("\uFEFF") else ""

    private val listHead = Regex("^(\\s*)[\"']?schema_list[\"']?:\\s*(#.*)?$")
    private val listItem = Regex("^\\s*-\\s*\\{?\\s*schema:\\s*([^\\s#}]+)")

    /** 读出 schema_list；没有这一段时返回 null */
    internal fun parseSchemaList(text: String): List<String>? {
        val lines = text.lines()
        val range = listRange(lines) ?: return null
        return lines.subList(range.first + 1, range.last + 1)
            .mapNotNull { listItem.find(it)?.groupValues?.get(1)?.trim('"', '\'') }.distinct()
    }

    /** schema_list 这一段占的行（含标题行） */
    private fun listRange(lines: List<String>): IntRange? {
        val head = lines.indexOfFirst { listHead.matches(it) }
        if (head < 0) return null
        val indent = listHead.find(lines[head])!!.groupValues[1].length
        var last = head
        for (i in head + 1 until lines.size) {
            val line = lines[i]
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            val ind = line.length - line.trimStart().length
            if (ind > indent || (ind == indent && t.startsWith("-"))) last = i else break
        }
        return head..last
    }

    /**
     * 把启用列表写进 default.custom.yaml 的内容，其他设置原样保留。
     * 遇到不认识的写法返回 null（宁可不改，也不弄坏用户的配置）。
     */
    internal fun withSchemaList(text: String, ids: List<String>): String? {
        val block = listOf("  schema_list:") + ids.map { "    - schema: $it" }
        if (text.isBlank()) return (listOf("patch:") + block).joinToString("\n", postfix = "\n")
        val nl = if (text.contains("\r\n")) "\r\n" else "\n"
        val lines = text.replace("\r\n", "\n").split("\n").toMutableList()
        // schema_list/+、schema_list/@0 之类的增量写法，或写成一行的列表
        if (lines.any { !it.trimStart().startsWith("#") && it.contains("schema_list") && !listHead.matches(it) }) return null
        val range = listRange(lines)
        if (range != null) {
            val indent = listHead.find(lines[range.first])!!.groupValues[1]
            if (indent.isEmpty()) return null
            repeat(range.last - range.first + 1) { lines.removeAt(range.first) }
            lines.addAll(range.first, listOf("${indent}schema_list:") + ids.map { "$indent  - schema: $it" })
            return lines.joinToString(nl)
        }
        val patch = lines.indexOfFirst { Regex("^patch:\\s*(#.*)?$").matches(it) }
        if (patch < 0) return null
        // 跟随已有条目的缩进，YAML 同级缩进必须一致
        val indent = lines.drop(patch + 1).firstOrNull { it.isNotBlank() && !it.trimStart().startsWith("#") }
            ?.takeWhile { it == ' ' }?.ifEmpty { null } ?: "  "
        lines.addAll(patch + 1, listOf("${indent}schema_list:") + ids.map { "$indent  - schema: $it" })
        return lines.joinToString(nl)
    }

    /** 保存启用列表；[ids] 不能为空。返回 false 表示配置是自定义写法，没有改动 */
    fun setEnabled(ctx: Context, ids: List<String>): Boolean {
        require(ids.isNotEmpty())
        val f = File(userDir(ctx), "default.custom.yaml")
        val updated = withSchemaList(f.readTextOrEmpty(), ids) ?: return false
        writeAtomically(f, updated.toByteArray())
        if (autoPatch(ctx)) PrivateMode.hookSchemas(userDir(ctx), ids)
        // 新启用的方案也带上已经开着的模糊音
        runCatching {
            val groups = RimeFuzzy.loadFromDir(userDir(ctx), ids)
            if (groups.isNotEmpty()) RimeFuzzy.saveToDir(userDir(ctx), ids, groups)
        }
        return true
    }

    private fun writeAtomically(f: File, bytes: ByteArray) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".ifbtmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) {
            f.writeBytes(bytes)
            tmp.delete()
        }
    }

    // ---------------------------------------------------------------- 导入

    class ImportResult(val schemas: List<String>, val files: Int, val backedUp: Int, val skipped: List<String>)

    private val allowed = setOf("yaml", "txt", "lua", "json", "ocd2", "db", "gram", "bin")
    private const val MAX_TOTAL = 600L * 1024 * 1024
    private const val MAX_FILES = 5000

    /** 设备自己的状态与菜单，不从方案包覆盖 */
    private fun isProtected(path: String): Boolean {
        val top = path.substringBefore('/')
        return path in setOf("installation.yaml", "user.yaml", "default.yaml", "default.custom.yaml", "weasel.yaml", "squirrel.yaml") ||
            top in setOf("build", "sync") || top.endsWith(".userdb")
    }

    fun import(ctx: Context, fileName: String, open: () -> InputStream): ImportResult {
        val staging = File(ctx.cacheDir, "schema_import").apply { deleteRecursively(); mkdirs() }
        try {
            if (fileName.endsWith(".zip", ignoreCase = true)) open().use { unzip(it, staging) }
            else {
                val name = File(fileName).name
                if (name.substringAfterLast('.', "").lowercase() !in allowed) error("只支持 zip 方案包或单个 yaml 文件")
                open().use { input -> File(staging, name).outputStream().use { input.copyTo(it) } }
            }
            return install(staging, userDir(ctx))
        } finally {
            staging.deleteRecursively()
        }
    }

    internal fun unzip(input: InputStream, dest: File) {
        val root = dest.canonicalPath + File.separator
        var total = 0L
        var count = 0
        ZipInputStream(input.buffered()).use { zip ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                val out = File(dest, e.name.replace('\\', '/'))
                if (!out.canonicalPath.startsWith(root)) error("方案包里有不安全的路径：${e.name}")
                if (out.extension.lowercase() !in allowed) continue
                if (++count > MAX_FILES) error("方案包里的文件太多")
                out.parentFile?.mkdirs()
                out.outputStream().use { o ->
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_TOTAL) error("方案包太大")
                        o.write(buf, 0, n)
                    }
                }
            }
        }
    }

    /** 把解开的方案放进用户目录；同名且内容不同的旧文件先备份到 ifb_import_backup/<时间>/ */
    internal fun install(staging: File, userDir: File): ImportResult {
        // GitHub 打包的 zip 外面常套一层文件夹：以最浅的 *.schema.yaml 所在目录为根
        val first = staging.walkTopDown().filter { it.isFile && it.name.endsWith(SUFFIX) }
            .minByOrNull { it.toRelativeString(staging).count { c -> c == File.separatorChar } }
            ?: error("没有找到输入方案（*.schema.yaml）")
        val root = first.parentFile!!
        val backupDir = File(userDir, "ifb_import_backup/" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()))
        var files = 0
        var backedUp = 0
        val skipped = ArrayList<String>()
        for (src in root.walkTopDown().filter { it.isFile }.sortedBy { it.name.endsWith(SUFFIX) }) {
            val rel = src.relativeTo(root).invariantSeparatorsPath
            if (isProtected(rel)) { skipped.add(rel); continue }
            val target = File(userDir, rel)
            if (target.isFile) {
                if (target.length() == src.length() && target.readBytes().contentEquals(src.readBytes())) continue
                val bak = File(backupDir, rel)
                bak.parentFile?.mkdirs()
                target.copyTo(bak, overwrite = true)
                backedUp++
            }
            target.parentFile?.mkdirs()
            src.copyTo(target, overwrite = true)
            files++
        }
        val ids = root.listFiles().orEmpty().filter { it.name.endsWith(SUFFIX) }
            .map { it.name.removeSuffix(SUFFIX) }.filter { it !in helperOnly }.sorted()
        return ImportResult(ids, files, backedUp, skipped)
    }
}
