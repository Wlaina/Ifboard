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
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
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
        Stroke("笔画", "按笔顺输入"),
        Custom("已导入", "从本地导入的自定义方案")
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
        "stroke" to BuiltinMeta(Category.Stroke, "按横、竖、撇、点、折的笔顺输入")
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
            .map { Schema(it, nameOf(fileOf(it)) ?: it, "已导入的方案", false, Category.Custom) }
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
                        else "「${entry.name}」已下载。检测到自定义配置，请手动添加到 default.custom.yaml 的 schema_list",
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
            if (next.isEmpty()) return "至少保留一个输入方案，请先启用其他方案"
            if (!setEnabled(ctx, next)) return "检测到自定义配置，请在 default.custom.yaml 中手动移除该方案"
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

    // ---------------------------------------------------------------- 导入与方案包管理

    internal const val PACKS_MANIFEST = "ifb_imported_packs.json"
    internal const val BACKUP_ROOT = "ifb_import_backup"
    const val LEGACY_RIME_FROST_ID = "legacy_rime_frost"
    const val LEGACY_RIME_FROST_NAME = "白霜拼音"

    @Serializable
    data class ImportedPackFile(
        val path: String,
        val sha256: String = "",
        val existedBefore: Boolean = false,
        val backupRelPath: String? = null
    )

    @Serializable
    data class ImportedPack(
        val id: String,
        val name: String,
        val sourceFileName: String = "",
        val importedAtMs: Long = 0L,
        val schemas: List<String> = emptyList(),
        val files: List<ImportedPackFile> = emptyList(),
        val backupDir: String? = null,
        val legacy: Boolean = false
    )

    @Serializable
    private data class ImportedPacksStore(
        val version: Int = 1,
        val packs: List<ImportedPack> = emptyList()
    )

    enum class PackFileAction {
        DELETE,
        RESTORE_BACKUP,
        KEEP_SHARED,
        KEEP_MODIFIED,
        KEEP_PERSONAL,
        KEEP_PREEXISTING
    }

    data class PlannedPackFile(
        val path: String,
        val action: PackFileAction,
        val backupRelPath: String? = null
    )

    data class PackRemovalPlan(
        val pack: ImportedPack,
        val schemasToDisable: List<String>,
        val nextEnabled: List<String>,
        val files: List<PlannedPackFile>,
        val blockedReason: String? = null
    ) {
        val deleteCount: Int get() = files.count { it.action == PackFileAction.DELETE }
        val restoreCount: Int get() = files.count { it.action == PackFileAction.RESTORE_BACKUP }
        val keepCount: Int get() = files.count {
            it.action == PackFileAction.KEEP_SHARED ||
                it.action == PackFileAction.KEEP_MODIFIED ||
                it.action == PackFileAction.KEEP_PERSONAL ||
                it.action == PackFileAction.KEEP_PREEXISTING
        }
    }

    data class PackRemovalOutcome(
        val removedPackName: String,
        val disabledSchemas: List<String> = emptyList(),
        val deletedFiles: Int = 0,
        val restoredFiles: Int = 0,
        val keptFiles: Int = 0,
        val error: String? = null
    ) {
        val ok: Boolean get() = error == null
    }

    class ImportResult(
        val schemas: List<String>,
        val files: Int,
        val backedUp: Int,
        val skipped: List<String>,
        val pack: ImportedPack? = null,
        val defaultSchema: String? = defaultSchemaToEnable(schemas),
        val reimport: Boolean = false
    ) {
        fun initialSelection(enabled: Collection<String>): Set<String> {
            val selected = schemas.intersect(enabled.toSet()).toMutableSet()
            if (!reimport || selected.isEmpty()) {
                (defaultSchema?.takeIf { it in schemas } ?: schemas.firstOrNull())?.let { selected.add(it) }
            }
            return selected
        }
    }

    private val packJson = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    private val allowed = setOf("yaml", "txt", "lua", "json", "ocd2", "db", "gram", "bin")
    private const val MAX_TOTAL = 600L * 1024 * 1024
    private const val MAX_FILES = 5000

    /** 旧版白霜拼音方案包的文件清单（对应历史未记录清单的白霜包 pack.txt，已排除受保护文件与非导入扩展名） */
    private val legacyFrostHashes = mapOf(
        "opencc/s2t.json" to "710bb970e406d9c0a3dd33c609248686cf1c5578d064b7b7fc89e70fbb9ea75d",
        "opencc/TWPhrasesRev.ocd2" to "5f8526ecc80a352a876fb8a6750111bd78465355b606b502fb018a57ba7e102c",
        "opencc/HKVariantsRevPhrases.ocd2" to "0fd9bc1f9e9250224b0737e320a850fc630f37b7c475a1dcb1081416ade13efa",
        "opencc/TSCharacters.ocd2" to "85291e0173e972bbca58c848fb90b3bb41c79674cb61a75645e01bd884ad5927",
        "opencc/STCharacters.ocd2" to "4c7398b4ceedf9b58b5ea77cdd911bc7807c50c7491111dc9b4073c68ad5a2bb",
        "opencc/chinese_english.txt" to "51730e3383a480c3f8bc11ca12972e65babbb7b6c7f489d41c364954552f6e61",
        "opencc/TWVariantsRev.ocd2" to "663471398c79400db4485df5e92b709ac174c5e393f4fe0e3d5b02034024d609",
        "opencc/others.txt" to "1b6970521ac7271a5af26de12583484b565dd0a0819b50a542139c0a959fe71f",
        "opencc/tw2t.json" to "046fbdf089388d11d51e5ac415e82564ff71b6e9add008cce7488e845d798c57",
        "opencc/t2jp.json" to "4fb22429d63173715fec30524111ec141c0577b66c9f090513ea8bac4741ad77",
        "opencc/english_chinese.txt" to "8f6d9731c1fd2461933539c2f9f7067614e64fd49dba025006376fb169e26f9c",
        "opencc/emoji.txt" to "bcff9976943d17d1d8783c9339e89c01d4e1ce57de4f3e56801472488b49c4b0",
        "opencc/hk2t.json" to "1e5df53815d42a9ff5a1c6333b3987c072e27a27376d33f1864dc7b302751bb1",
        "opencc/STPhrases.ocd2" to "5e8d8289beacc7d4ab7baa7193ebb589f3d5a956449ed9c81ccff431ae503f6e",
        "opencc/moqi_chaifen.txt" to "29560e316be7b09d2f6694e9593d6e0237de31726b443169c7ceb5e9ae609df1",
        "opencc/tw2sp.json" to "d107837817e7704cec83a9ff7b876c289eb0ae752722c790c9bf967509c9eaa6",
        "opencc/s2tw.json" to "67ce1f5aa3d6b21ebb523084b40e66f80bec27bb2dc6b540d44dac2e27f7194e",
        "opencc/TWVariantsRevPhrases.ocd2" to "ea51dde3e45fdaf9349473ae19b3567fe5da59b01aeff2f4e9eae50c9baf2c24",
        "opencc/TWVariants.ocd2" to "390f07a1867ad56aa60a7af23b6e4b3acc96ea48d893c06ede3dffb1c576c2bc",
        "opencc/s2twp.json" to "72d187574510542be608c862d5359d29480ee61f137082df8a06d74f7bcfc79c",
        "opencc/JPShinjitaiPhrases.ocd2" to "e3d06b628271327797fa57528a7eef8830f4a1f153e1c5a588f89d77831f7259",
        "opencc/JPShinjitaiCharacters.ocd2" to "970d1ff54460ed4ef3c0e7dab7cd176c917ded0aaeef4299e77de32d94995914",
        "opencc/s2hk.json" to "3708e756ea01783e9cf6b3cce527580810b3d539b8c7fcc3594dd1517aa05bff",
        "opencc/chinese_english.json" to "388ed1e14e3f6d8eeeb8399f96c83af0a8f147368614361a25b8b76235011182",
        "opencc/TSPhrases.ocd2" to "edafc46f5c3eca61a754c78e47117e7c73995cacd6c99aadcb8a219d7ae3e53d",
        "opencc/t2hk.json" to "a8531beb7430fe1afed0294a893af529c7b7fd2ad41567b5daccb8399c8ef2f0",
        "opencc/JPVariantsRev.ocd2" to "9f4fcdd369741ae7421d7e6d906681e133389be88ee146e214ee24c27ab8bab2",
        "opencc/tw2s.json" to "fd3e758691a87c9246d081612021c7f9186ce7abe845cd4eff3e7326c300434d",
        "opencc/jp2t.json" to "3f9b091520ba0d55ecfe6fca719a672bb2691b1eb9b0c0a43a4aa4326b15fd9e",
        "opencc/HKVariantsRev.ocd2" to "87d4483565860dc96ea5af26f0716864966c4600cc03d5dde73b9487d826021a",
        "opencc/moqi_chaifen_all.txt" to "c3981371ea1b940ee8bf5df54a3e3d6def101e00d15ea5c8e4e1097b62b572fa",
        "opencc/hk2s.json" to "eb651448d8b536d6131e53e254e8ca2c158c9ced50fd55ee88a76e606dd32efa",
        "opencc/TWPhrases.ocd2" to "14ce3a5beded4e387f571ff6aa0473d631c02b6e9af019960c87e1cd278640c5",
        "opencc/HKVariants.ocd2" to "62750cb79eef18a407030b05bd4abe0e102bec2254d04b2d2310792f44519321",
        "opencc/moqi_chaifen_all.json" to "d1dcf08ece8738fac3857ccfe8754868dbe532d2ef19864f595a0d478a318510",
        "opencc/emoji.json" to "79fe3b878625d8f96d70aeb6c4d1929ab2a582f8b935d309125b6ccffd799602",
        "opencc/martian.json" to "6802624b74b37ece410a1ef4685e74aacaff972adeb060bcbaed2158846ba2e2",
        "opencc/martian.txt" to "04d5d186f61bea663613fab400b28e6b9f6bab63595adf8aaab7972105e29858",
        "opencc/t2tw.json" to "11495bf144cd932a9568810822a5af0fbba2db9c2e06a2bb2871583423fac24a",
        "opencc/moqi_chaifen.json" to "cc245cb866eea7bd642672ed434ade37b62334f4630d0aabd8a6ccd21d66bf93",
        "opencc/t2s.json" to "b818534194f27c2d95f01001edb0a5ec49b9050119892cb30a0504bb202cc07c",
        "opencc/JPVariants.ocd2" to "e7f9daaa4bee07cbc70a3e186bdb42f2f4fb300df895a1cfd472c4fde0d52831",
        "cn_dicts_common/chengyu.dict.yaml" to "ea17e86244acdcce79387f15fe7ee4fa72a7b69cb2dfe9d30a28fdf3d3a001c3",
        "cn_dicts_common/4jian_no_conflict.dict.yaml" to "4f69b3d852e9b90b552c920299343db1bc7aee227ed50835afbd0b6e0c4fa67e",
        "cn_dicts_common/changcijian.dict.yaml" to "b33b3b71ed6be9e2b75e0b5cd83f0e76532f6e06b2c7dded0a8230d0101dcf89",
        "cn_dicts_common/jian.dict.yaml" to "cfe08a58c80c2d2e4521ef58f108c900cb4a1c4127aa73f4b6b2f9b745433795",
        "cn_dicts_common/changcijian3.dict.yaml" to "06007c6d88d64ca2ef2018ee11aca1ab33a4f7847bad422c9b01022f372f8cf4",
        "cn_dicts_common/user.dict.yaml" to "117d33030ece05908a5dc134da93e58692aaeaf0445a68c359542bd62ceac990",
        "cn_dicts_common/word.dict.yaml" to "633c9831c8097f2582043525b5902de8991755bcf851281cbac14329a748f99e",
        "cn_dicts_cell/food.dict.yaml" to "1423b4aa5a421145454dff855c0c3a4b2a8540ec3e45dea95ace3870f2996cd7",
        "cn_dicts_cell/geography.dict.yaml" to "f78cec3f88f6bbcb8970c6174d68819df16d0f1a7731fa8ecf30f7e15602b956",
        "cn_dicts_cell/inputmethod.dict.yaml" to "20008c6997112c269061d45572d353df5b9bd83c47bbd1c5bc35ccf64c7855f6",
        "cn_dicts_cell/music.dict.yaml" to "0b5822b6ca5ce738b50bdb524cebc86b74a733cc0afe47426c24ec97b6d65c33",
        "cn_dicts_cell/computer.dict.yaml" to "a92fe61d48b53d1d20f1e66be4ca83ac2e8be0caa1fa3f383c5c15de6cb7d5ea",
        "cn_dicts_cell/media.dict.yaml" to "028f3513a33290f1d8b97b215775238294a0086af0e7d675a449ba220609f220",
        "cn_dicts_cell/place.dict.yaml" to "38dd1c72c4119f47a607fc542c528b54ead9c819cfbd5f7f508f8b4be1aae88b",
        "cn_dicts_cell/literature.dict.yaml" to "80d0c4fe33384c2b42f131a6ef464cb3ef7e2523b7e141412bc7afa5ca997e75",
        "cn_dicts_cell/game.dict.yaml" to "f14a8646d3cf53ef17c9fe552080f363448c2cac96033a97eedc83e23222e160",
        "cn_dicts_cell/exthot.dict.yaml" to "d5f8bda70bb621f82ed85e4e8dbe8386c81effb856ff82ebb5c708d18ae993c1",
        "cn_dicts_cell/name.dict.yaml" to "b441604785132741bbdabd4dbacc1efbedff23fc313fd67ccfa9d4f37a467616",
        "cn_dicts_cell/medication.dict.yaml" to "f58f41c6167aac2c34fe73f6eeacc00693d27d5adb16b8d977acfd33fa76172f",
        "cn_dicts_cell/name2.dict.yaml" to "556cf9fa06032a6b41fb0727eed1e93dd739a6fde6c48a4d90b00a9a9272e5b4",
        "cn_dicts_cell/history.dict.yaml" to "ef2a7e08e9d2729d36d1e24cbd3f3444cca1b0eb4fae11cc0e0f925cf1525305",
        "cn_dicts_cell/chess2.dict.yaml" to "94c37cc0ace9c67caed6f30866eb06f765aa5a6df31bff8d4f1599ce5b33073f",
        "cn_dicts_cell/animal.dict.yaml" to "c57169a197638b25dc550496418ba3e1732ea3fdba981eb566f4b6b98a306479",
        "cn_dicts_cell/chess.dict.yaml" to "2233505702dd3223fa7c73ead8f15da3541cd9047516fa834e1e5d7c022b6568",
        "cn_dicts_cell/idiom.dict.yaml" to "341d777d4fd077ddb534e47f8ba27a8dd80d085fd0b847548a97a6666d644113",
        "cn_dicts_cell/sport.dict.yaml" to "4e48defd9ab1cd99e1a439af7a8e75b95a05a148411f5b8dd2120eaddfed19e4",
        "cn_dicts_cell/composite.dict.yaml" to "a5f872f95f07028b5085667dc6ededfd02215e5431d6dfec0efa197e6f6445a3",
        "cn_dicts_cell/luna.dict.yaml" to "23a6706dfae9cc6cd850735ef5fbc36a6c3fb20221f47384ca889c5e17a28744",
        "cn_dicts_cell/shulihua.dict.yaml" to "87fd06c33065443f68a16ab2faa3f12ec0c42b4cd582a1b18001bc5b599d008e",
        "cn_dicts_cell/industry_product.dict.yaml" to "83bac41f9c637d5653772a4a20665cd10f73ac1762cc3a979b236a65a6c8d8e0",
        "cn_dicts_wb/chars.dict.yaml" to "c2adeceb8b670d6e33798517a432b479bf657df312eae6b2be88cc1a7eb0ad92",
        "cn_dicts_wb/words.dict.yaml" to "fa489d4e9d5d77dde5c631c73aa3731e91032ab9d54c8f3dc5a3169fa00167f2",
        "cn_dicts/GB18030-2022.dict.yaml" to "cb1b9cb35eeb06dd04264b87d1312be7141209b118ba811e5298a9fd70e77acd",
        "cn_dicts/others.dict.yaml" to "b89363f56ec592480d8d8c010f538a7ab14a5737423c5be58ed523f87a37e258",
        "cn_dicts/41448.dict.yaml" to "b2115eae3aea58190424c22825f6aea12f781ae23ea82b62cd951c41f6d576d5",
        "cn_dicts/base.dict.yaml" to "db5825b653107eb349627d39ae74833208e06d52eb0231ce10c3bb59b94e4f86",
        "cn_dicts/corrections.dict.yaml" to "18161a6286a8751da2cae0777eafba3b8b4957dbacbe31ce2b3bfac90478cc2a",
        "cn_dicts/ext.dict.yaml" to "44b78e4feb8a3b302298844061626aa4e2194901b8ed4ee6acec84261b6aa90d",
        "cn_dicts/8105.dict.yaml" to "5a6bb545d07140406208728aeed70706e84279daeee132f10b069cd6387a042a",
        "cn_dicts/tencent.dict.yaml" to "55b1b1f32980d24a595e8a94a288f7896c84950622a34f2081d1147045ddceb7",
        "lua/reduce_english_filter.lua" to "8e54d48fc8b3e736dc416bfabc219ab05def58dc3e05dfa06943a65d3046e567",
        "lua/corrector.lua" to "72345d13063bae787b9986980b2ab09eeecc23583bb1f772479c89f6d41ef9b7",
        "lua/t9_preedit.lua" to "5cc4b77f35f2aee89edb3c28ccd8249225f7938f88066b7f2e5f1b1db3f70849",
        "lua/en_spacer.lua" to "29fdc5fc80de2c22b3e245c1dcf68ea3698598e000b9e702e3dacdb233c1d084",
        "lua/unicode.lua" to "d5ab0cfe8a168054ccb4c83d72b4b111a70fe5f93d58f69f9079b9ab010ee0d7",
        "lua/number_translator.lua" to "3baa0bc8cad962e31f1d453c69b096fdeca62027c71f7c1b7585a5e5a2698aca",
        "lua/force_gc.lua" to "f7d81ed64bec582902ececb28984a2ef6bc92e7f0e05c835ceb3726a8a53e005",
        "lua/select_character.lua" to "1cae7cdef89957ff1d32e49a68cfa43f2843668119aebfc3123733de225e46fc",
        "lua/aux_lookup_filter.lua" to "99478fa3c93be8c438f0eed49a6cef0d7bffcb108219f44587c96fffca517ce0",
        "lua/debuger.lua" to "833af467f40a6c84332788ae0e8ab18b761da5d81972b6f35492f5ec6ce15a65",
        "lua/v_filter.lua" to "6eaa3500db026aaa7f170467f38639ad4722d2a2a38eca8ffa59dc4af625f0a0",
        "lua/cn_en_spacer.lua" to "e86db835af06561b8d3bc90b15b88f81d1d187f49ae99d353af401eb09bd2f2e",
        "lua/autocap_filter.lua" to "8b1cb8d836d0e544cc63278f31ab0c6e32a877083972535aa88049b4a6b37663",
        "lua/date_translator.lua" to "e618d7ff9ef4cb1262b44e31904dcd3bc712884e4f6e5daac5d38114e6351884",
        "lua/search.lua" to "ba4c95c0c1f76aed4efe4653f8bae4fda0be9312a44433d80d2197136c653744",
        "lua/lunar.lua" to "c3240878a2d44b52dc19b53c012f5d5fbadcc86e23d8ec16e15a8cf980c25a77",
        "lua/is_in_user_dict.lua" to "48ec0d1cb5ec11c06ea821ae42c13ebc610832c5bf3d1281e9a95179b0fcb824",
        "lua/moqi_stroke.lua" to "f2c9bb34d6b7247cb2ba86af8f3e877898671b1427133958603cc3860ccb1665",
        "lua/calc_translator.lua" to "e772a2b152d4d031b0c92967f1689596c176dc14b3edb6193a7152afa11eeb09",
        "lua/long_word_filter.lua" to "f024cec6fe1a0e3396eac7450dc41f8e6df13c6735ba64615778e3416dcfcd81",
        "lua/pin_cand_filter.lua" to "37a87d9c57a6f80ae4a2d4d68f57f5dec43787a50aed92277e0eb569834c4837",
        "lua/calculator.lua" to "c17bbfcdd8bcb256f3df3610dfa8d846b0c096ac7caaa9b7cf4d65540a57c2dc",
        "lua/cold_word_drop/hide_words.lua" to "ed5f33580994938de1570e99bacb98a0218b2bde46f310185b709eaa94103d6a",
        "lua/cold_word_drop/debug_checker.lua" to "e485a62613a37c21e34db3eb68d679862813fa71172cacf9bd53cf0015719c80",
        "lua/cold_word_drop/turndown_freq_words.lua" to "60efe33feae59d52560f6b761b2bc4c5005e6b9245f8caa380a0e459bf837ea6",
        "lua/cold_word_drop/filter.lua" to "d5469caf8a38493ce4079fd6e745a7521ab35bb4040f12aa94472f783de8b23a",
        "lua/cold_word_drop/processor.lua" to "5f0243e0398cf413a82baeaeec80b7f36d75b755382aeb8611ce21affa61c106",
        "lua/cold_word_drop/drop_words.lua" to "c16144a30a0942b6394b443ff1c4f890b931fe76c13e4dd3b9e52057d6a512a2",
        "lua/cold_word_drop/string.lua" to "a5a14665aaa0ba5c81b12da2e1bdf1e5bf0ce12fe754754ccf77f6e90ae35973",
        "lua/cold_word_drop/metatable.lua" to "ef67b7e498a391f836b13ff411cc35ddba43c012cee3ad5f941ff35994f7d5d6",
        "lua/cold_word_drop/debugtool.lua" to "7bdef824a72236a2512bd770e64f3545d33758925af4fa92493d51ff01a83890",
        "lua/aux_code/log.lua" to "ab9e9750d9e93b03147ec5951db5aced81fea621688a719c4b279bb082b7695d",
        "lua/aux_code/moqi_aux_code.txt" to "2c8976793b99b2a033b7c0c2bd40ee03cd517fc7962ada8c0ceebf90f3fa8db4",
        "en_dicts/cn_en_ziguang.txt" to "ada4bb4491224961bc5574e55303bc9923523d4940c88bd9001cebedf112e9cf",
        "en_dicts/cn_en.txt" to "9ac6ee7628d1ad9348f5d7a89bce95bcd2c03b889e9301303b27381b3e93480a",
        "en_dicts/cn_en_sogou.txt" to "ded6e67752447fea127140a5049efd4870d4673deaf56110be30852e4c3c6780",
        "en_dicts/en.dict.yaml" to "67dfaaeeee2c32e4fab549c40f16296bf59c95b682246888f14301aca9c6d1dd",
        "en_dicts/cn_en_flypy.txt" to "57320b5165e5e3766c7c79f5ec2a711b37c5131a3bc89ab65dc85b8b1c55225a",
        "en_dicts/en_ext.dict.yaml" to "78addbe6525b84c99a1d576c9d8fec2684ec7df7fb2ab47990471f8ec1d5f533",
        "en_dicts/cn_en_abc.txt" to "d3d80e868d74a8c96acce9f82434d173974496047e85979d9fdef0539b36bede",
        "en_dicts/cn_en_double_pinyin.txt" to "dc2b8f3212ac349e1b0cfbbc7ff9f890ebd53123901f89d2e80c9fa3dd493443",
        "en_dicts/cn_en_mspy.txt" to "b546fdac1616da289965ee1fb48ef8195d1ab396d6ad9b5a158a727aeca3c780",
        "symbols_v.yaml" to "359e1b9076586e7399a77fe2fc4ce3eed6c0bfb1072da17f2e2b29aa3bae38bc",
        "rime_frost.schema.yaml" to "ed70f7668ea71056940296ef85110ad23e0c5422a64b29a25df6203f50250a43",
        "rime_frost_double_pinyin_ziguang.schema.yaml" to "2d2fa90cfdf7489ee36a3e6efa22c2efdff5b77e919cd496219183740d1b7f2d",
        "cangjie5.dict.yaml" to "ed6be3a21a7929bf9378cf7455b2896c1f91e71baa280f24bc8692579db54ebd",
        "cangjie5_express.schema.yaml" to "674aa262e71cc51d19e7db423f8cd060ff392887f7efb086c2611e7c66da90bc",
        "rime_frost_stroke_t9.schema.yaml" to "83ef90da58e2c4d56493b020a6e77c081f57ca5c835eb077cb3da3f1b2416c83",
        "radical_pinyin.schema.yaml" to "00625c226eec7a61e0782c2d4c8a351b355b1260bd788c458cc59c8a38d543f7",
        "bopomofo.schema.yaml" to "b98e3fbd6f63a3c8a2aeb5a81727a22f7b25c869c0e8b328af2565a8cae7c4f7",
        "melt_eng_algebra.yaml" to "6624d6d568093820be3ceb1ff3e4bf87e71cb04c6bbcc72ca0d22dfabbd192a9",
        "stroke.schema.yaml" to "cddbbed314503f5cba657cb90869d51b2a8a9b6e623b52c871f71083b3ad7deb",
        "bopomofo_tw.schema.yaml" to "ef570ad2ea771b34edebd7cd71f66a460651b858edb9160b4c195d8ef5876fdd",
        "melt_eng.dict.yaml" to "e23bd4ea294d5e04e7b50fbd160fb253e489f44f28c2b8911af276d96db04973",
        "rime_frost_wubi86.dict.yaml" to "fe92d92eef1c6f6c89cb28919b4451013f8ec5f02a816814c5c6485bc267dbcb",
        "radical_pinyin.dict.yaml" to "bb86e942591886a5c04354e848a0386a0d009cab81f923023a170362ffdc26e1",
        "zh-moqi.gram" to "7b9a593ce9f58bd538048cef11f825c3cd86307030552726d58785dd87d98ae9",
        "bopomofo_express.schema.yaml" to "7c19d1bd857acdd7b8df0a6d8c6bc129e3f3280831e39bd35a3cb8ada10734e3",
        "rime_frost_moqi_single_xh.schema.yaml" to "5e5dad8be350a6c0610cb248b8ad902b4b25b95e46055c3e31c340eced5f9d5d",
        "stroke.dict.yaml" to "db0b3459545f0299728e14271431b025b58ea530f4d5bf49b7a89dcaf2b9650b",
        "rime_frost_double_pinyin_sogou.schema.yaml" to "7e13b285d9b267c021ff6a0d7775559e0d7709f376d7d676462d93a977f744bd",
        "radical_pinyin_algebra.yaml" to "9a4d80b93c9e9ba5687dc1a6c2821010d2e799486339632d91c123a8b75e8ecf",
        "rime_frost_double_pinyin.schema.yaml" to "a02c2a9b23db4441da08d9f22906d9892388988b7af25ca6584ade9750970f58",
        "melt_eng_algebra_common.yaml" to "821e7e80e889f5e51983364d4e81cd96975f236aaf65639b93603c64a1207ee5",
        "luna_pinyin.dict.yaml" to "b29382382d2c036f1d5f3e67fe977de3bc3aa868eae64169fd1478b1e2f7ca26",
        "rime_frost.dict.yaml" to "962db9bfbcc4ba0aa18e5c6aab4c5c8ad72d4cb9cdc192738079db79da0fc63e",
        "melt_eng_t9.schema.yaml" to "5317efc0fed25c7b6b5fbe769f8ae16d2e6b8e40276a95d2a6452a3de3ed3a64",
        "rime_frost_14key.schema.yaml" to "f041ef55d269a724ef299d9df125c8fa4c2ae84073db54ea5752b2a8db7010f8",
        "rime_frost_moqi_single_xh.dict.yaml" to "0b3f6dd2e1ba3829e38e48a8438ef16de9cd93980c77a39e77976aa0245ebea4",
        "rime_frost_t9.schema.yaml" to "17e0c9d838bc6cab199eb25bfe392ee44974aecb19ed5446a29716257dbd979c",
        "rime_frost_aux.schema.yaml" to "da7fb6962b6bb882241266005670e061823563bb2774c4c102776ec61888c8ae",
        "rime_frost_wubi86.schema.yaml" to "8bb055a87a63d40333921472fddf5898b2d4f4999178fba3672826aaac0f138e",
        "punctuation.yaml" to "d6f89592149098f0a2d0ed3e5c83f49adb6226cdf1d967b0bc0d293f4e5c496a",
        "melt_eng.schema.yaml" to "096337d6d74bf204f981cd154dad70dcfb9e6ef481a05132d91233347c68a1ef",
        "rime_frost_double_pinyin_flypy.schema.yaml" to "e8a11757ae1226515488508799dae6da1b4f687c3fc0003249f9259ce5dc5507",
        "rime_frost_double_pinyin_abc.schema.yaml" to "f2534c67f42f4d5d541604641d5ab6f6679cdb91bb7f9c3a22ef92af3ad4ebb6",
        "symbols.yaml" to "f12ee3a61bb9739c29fe6ba12890c5c9c50ca38f63ce9c85e1a16e223ae0b04f",
        "essay.txt" to "24a536267efc0b6c732d647415f13fe72ae8dd6b862410b734d2dfc41ff9ba21",
        "rime_frost_aux.dict.yaml" to "4856e1955ca6cc1eec04ae23a8235a6e47eee5e761333d9007e836e49d590e3b",
        "cangjie5.schema.yaml" to "302edc73029942b1f76515c3c44025ce3e067501d6f07ff02648979087fe2474",
        "rime_frost_double_pinyin_mspy.schema.yaml" to "2699322fb25dae7d8b702ad5a3d2d1b95ceee732c7efac808dc861661e86013c",
        "key_bindings.yaml" to "5c484257cccbab899bc874dfeb9257ce7190c99fee3abc33321767c8dac56af9",
    )
    internal val LEGACY_RIME_FROST_FILES get() = legacyFrostHashes.keys

    internal val LEGACY_RIME_FROST_SIGNATURES: Set<String> = setOf(
        "rime_frost.schema.yaml",
        "rime_frost_double_pinyin.schema.yaml",
        "rime_frost_double_pinyin_flypy.schema.yaml",
        "rime_frost_double_pinyin_abc.schema.yaml",
        "rime_frost_double_pinyin_mspy.schema.yaml",
        "rime_frost_double_pinyin_sogou.schema.yaml",
        "rime_frost_double_pinyin_ziguang.schema.yaml",
        "rime_frost_14key.schema.yaml",
        "rime_frost_t9.schema.yaml",
        "rime_frost_stroke_t9.schema.yaml",
        "rime_frost_wubi86.schema.yaml",
        "rime_frost_moqi_single_xh.schema.yaml",
        "rime_frost_aux.schema.yaml"
    )

    private val legacyFrostSchemaIds: Set<String> = LEGACY_RIME_FROST_SIGNATURES
        .mapTo(HashSet()) { it.removeSuffix(SUFFIX) }

    private val rimeIceSharedCnDicts: Set<String> = RimeIceDict.DICT_FILES
        .mapTo(HashSet()) { "cn_dicts/$it" }

    private fun normalizeRelPath(path: String): String =
        path.replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() && it != "." }
            .joinToString("/")

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun copyPackFile(target: File, source: File) {
        target.parentFile?.mkdirs()
        val tmp = File.createTempFile("ifb-pack-", ".tmp", target.parentFile)
        try {
            source.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it, 65536) } }
            if (!tmp.renameTo(target)) tmp.copyTo(target, overwrite = true)
        } finally {
            tmp.delete()
        }
    }

    /** 设备自己的状态、菜单、个人数据与包管理元数据，不从方案包覆盖 */
    internal fun isProtected(path: String): Boolean {
        val norm = normalizeRelPath(path)
        if (norm.isEmpty()) return true
        val segments = norm.split('/')
        val top = segments.first()
        val name = segments.last()
        return norm in setOf(
            "installation.yaml",
            "user.yaml",
            "default.yaml",
            "default.custom.yaml",
            "weasel.yaml",
            "weasel.custom.yaml",
            "squirrel.yaml",
            "squirrel.custom.yaml",
            PACKS_MANIFEST,
            "ifb_private",
            WordLearner.LEARN_FILE,
            WordLearner.MANUAL_FILE,
            WordLearner.BLOCK_FILE,
            "ifb_user.dict.yaml",
            "ifb_codes.txt",
            "lua/lunar.db",
            GrammarModel.FILE
        ) ||
            top in setOf("build", "sync", BACKUP_ROOT, "wanxiang_dicts") ||
            segments.any { it.endsWith(".userdb", ignoreCase = true) || ".userdb." in it.lowercase(Locale.ROOT) } ||
            (name.startsWith("custom_phrase", ignoreCase = true) && name.endsWith(".txt", ignoreCase = true)) ||
            name.startsWith(".ifboard_")
    }

    /** 移除方案包时绝不删除的个人数据与自定义配置 */
    internal fun isPersonalData(path: String): Boolean {
        val norm = normalizeRelPath(path)
        if (isProtected(norm)) return true
        val name = norm.substringAfterLast('/')
        return name.endsWith(".custom.yaml", ignoreCase = true) ||
            name.equals("user.dict.yaml", ignoreCase = true) ||
            norm.endsWith("/user.dict.yaml", ignoreCase = true)
    }

    /** 方案显示名（优先简体别名与方案内 name 字段） */
    fun displayName(ctx: Context, schemaId: String): String {
        val raw = displayName(userDir(ctx), sharedDir(), loadCatalog(ctx), schemaId)
        return WanxiangDict.schemaName(ctx, raw)
    }

    internal fun displayName(
        userDir: File,
        sharedDir: File,
        catalog: List<CatalogEntry>,
        schemaId: String
    ): String {
        plainNames[schemaId]?.let { return it }
        nameOf(File(userDir, schemaId + SUFFIX))?.let { return plainName(it) }
        nameOf(File(sharedDir, schemaId + SUFFIX))?.let { return plainName(it) }
        catalog.firstOrNull { it.id == schemaId }?.name?.takeIf { it.isNotBlank() }?.let { return it }
        return schemaId
    }

    /** 导入后默认只勾选一项主方案 */
    internal fun defaultSchemaToEnable(schemas: List<String>, sourceFileName: String = ""): String? {
        if (schemas.isEmpty()) return null
        if (schemas.size == 1) return schemas.first()

        val stem = normalizePackStem(sourceFileName)
        if (stem.isNotEmpty()) {
            schemas.firstOrNull { it.equals(stem, ignoreCase = true) }?.let { return it }
            schemas.filter { it.length >= 4 && stem.startsWith(it.lowercase(Locale.ROOT)) }
                .maxByOrNull { it.length }
                ?.let { return it }
        }

        // 若某方案 ID 是包内其他多个方案的前缀（如 rime_frost -> rime_frost_double_pinyin 等），视为该包主方案
        val prefixScores = schemas.associateWith { id ->
            val prefix = id + "_"
            schemas.count { other -> other != id && other.startsWith(prefix) }
        }
        val bestRoot = prefixScores.entries
            .filter { it.value > 0 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.length }.thenBy { it.key })
            .firstOrNull()
        if (bestRoot != null) return bestRoot.key

        val variantKeywords = listOf("double_pinyin", "_t9", "_14key", "_18key", "stroke", "express", "_tw", "_aux")
        val primaryCandidate = schemas.firstOrNull { id ->
            val lower = id.lowercase(Locale.ROOT)
            id !in builtinMeta && variantKeywords.none { it in lower }
        }
        return primaryCandidate ?: schemas.first()
    }

    /** 将某个方案包内的勾选状态合并到全局启用列表；结果为空时返回 null */
    internal fun applyPackSelection(
        currentEnabled: List<String>,
        packSchemas: Collection<String>,
        chosenFromPack: Set<String>
    ): List<String>? {
        val packSet = packSchemas.toSet()
        val chosen = chosenFromPack.intersect(packSet)
        val kept = currentEnabled.filter { it !in packSet || it in chosen }
        val added = packSchemas.filter { it in chosen && it !in kept }
        val next = (kept + added).distinct()
        return next.takeIf { it.isNotEmpty() }
    }

    private fun normalizePackStem(fileName: String): String {
        val base = File(fileName).name
            .removeSuffix(".zip")
            .removeSuffix(".ZIP")
            .removeSuffix(SUFFIX)
            .removeSuffix(".yaml")
            .trim()
        if (base.isEmpty()) return ""
        return base
            .replace(Regex("(?i)[-_ ]?(main|master)$"), "")
            .replace(Regex("(?i)[-_ ]?v?\\d+(?:\\.\\d+)*(?:[-_ ]?[a-z0-9]+)?$"), "")
            .replace(Regex("[^A-Za-z0-9\\u4e00-\\u9fa5]+"), "_")
            .trim('_')
            .lowercase(Locale.ROOT)
    }

    private fun derivePackName(sourceFileName: String, schemas: List<String>, root: File): String {
        if (schemas.any { it in legacyFrostSchemaIds }) {
            val stem = normalizePackStem(sourceFileName)
            if (stem.isEmpty() || "frost" in stem || "白霜" in sourceFileName) {
                return LEGACY_RIME_FROST_NAME
            }
        }
        val cleanFile = File(sourceFileName).name.trim()
        if (cleanFile.endsWith(SUFFIX, ignoreCase = true)) {
            val id = cleanFile.dropLast(SUFFIX.length)
            return nameOf(File(root, id + SUFFIX))?.let { plainName(it) } ?: id
        }
        if (cleanFile.endsWith(".zip", ignoreCase = true)) {
            val stripped = cleanFile.dropLast(4)
                .replace(Regex("(?i)[-_ ](main|master)$"), "")
                .trim()
            if (stripped.isNotEmpty()) return stripped
        }
        val primary = defaultSchemaToEnable(schemas, sourceFileName)
        if (primary != null) {
            return nameOf(File(root, primary + SUFFIX))?.let { plainName(it) } ?: primary
        }
        return cleanFile.ifEmpty { "导入方案包" }
    }

    private fun isSamePack(existing: ImportedPack, newName: String, sourceFileName: String, newSchemas: List<String>): Boolean {
        val newSet = newSchemas.toSet()
        val oldSet = existing.schemas.toSet()
        if (newSet.isNotEmpty() && newSet == oldSet) return true
        val newIsFrost = newSet.any { it in legacyFrostSchemaIds }
        val oldIsFrost = existing.id == LEGACY_RIME_FROST_ID || oldSet.any { it in legacyFrostSchemaIds }
        if (newIsFrost && oldIsFrost) return true
        val a = normalizePackStem(existing.sourceFileName.ifBlank { existing.name })
        val b = normalizePackStem(sourceFileName.ifBlank { newName })
        return a.isNotEmpty() && a == b && newSet.intersect(oldSet).isNotEmpty()
    }

    private fun loadStoredPacks(userDir: File): List<ImportedPack> {
        val f = File(userDir, PACKS_MANIFEST)
        if (!f.isFile) return emptyList()
        return runCatching {
            packJson.decodeFromString(ImportedPacksStore.serializer(), f.readTextOrEmpty()).packs
        }.onFailure { Timber.w(it, "Failed to load $PACKS_MANIFEST") }.getOrDefault(emptyList())
    }

    internal fun saveStoredPacks(userDir: File, packs: List<ImportedPack>) {
        val f = File(userDir, PACKS_MANIFEST)
        val text = packJson.encodeToString(ImportedPacksStore.serializer(), ImportedPacksStore(version = 1, packs = packs))
        writeAtomically(f, text.toByteArray(Charsets.UTF_8))
    }

    /** 列出所有已导入的方案包（含自动兼容识别的旧版白霜拼音方案包） */
    fun listImportedPacks(ctx: Context): List<ImportedPack> =
        listImportedPacks(userDir(ctx), sharedDir(), loadCatalog(ctx))

    internal fun listImportedPacks(
        userDir: File,
        sharedDir: File,
        catalog: List<CatalogEntry> = emptyList()
    ): List<ImportedPack> {
        val stored = loadStoredPacks(userDir).mapNotNull { pack ->
            val presentSchemas = pack.schemas.filter { File(userDir, it + SUFFIX).isFile }
            // 展开列表只需判断包是否存在，无需逐个访问词典和脚本文件。
            if (presentSchemas.isEmpty() && pack.files.none { File(userDir, normalizeRelPath(it.path)).isFile }) null
            else pack.copy(schemas = presentSchemas)
        }
        val hasFrostPack = stored.any { p ->
            p.id == LEGACY_RIME_FROST_ID || p.schemas.any { it in legacyFrostSchemaIds }
        }
        val legacyFrost = if (!hasFrostPack) detectLegacyRimeFrostPack(userDir, stored) else null
        return if (legacyFrost != null) stored + legacyFrost else stored
    }

    /** 兼容旧版白霜包：根据 pack.txt 文件清单检测磁盘上残留/已装的旧白霜方案包 */
    internal fun detectLegacyRimeFrostPack(
        userDir: File,
        existingPacks: List<ImportedPack> = emptyList()
    ): ImportedPack? {
        if (!userDir.isDirectory) return null
        val hasSignature = LEGACY_RIME_FROST_SIGNATURES.any { File(userDir, it).isFile }
        if (!hasSignature) return null
        val ownedByOtherPacks = existingPacks.flatMapTo(HashSet()) { it.schemas }
        val presentFiles = LEGACY_RIME_FROST_FILES
            .filter { File(userDir, it).isFile }
            .map { ImportedPackFile(path = it, sha256 = legacyFrostHashes.getValue(it), existedBefore = false, backupRelPath = null) }
        val presentSchemas = presentFiles.asSequence()
            .map { it.path }
            .filter { '/' !in it && it.endsWith(SUFFIX) }
            .map { it.removeSuffix(SUFFIX) }
            .filter { it !in helperOnly && it !in ownedByOtherPacks }
            .sorted()
            .toList()
        if (presentSchemas.isEmpty()) return null
        return ImportedPack(
            id = LEGACY_RIME_FROST_ID,
            name = LEGACY_RIME_FROST_NAME,
            sourceFileName = "rime-frost",
            importedAtMs = 0L,
            schemas = presentSchemas,
            files = presentFiles,
            backupDir = null,
            legacy = true
        )
    }

    private fun uniqueBackupDir(userDir: File): File {
        val baseName = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var candidate = File(userDir, "$BACKUP_ROOT/$baseName")
        var idx = 1
        while (candidate.exists()) {
            candidate = File(userDir, "$BACKUP_ROOT/${baseName}_$idx")
            idx++
        }
        return candidate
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
            return install(staging, userDir(ctx), fileName)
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

    /** 把解开的方案放进用户目录；同名且内容不同的旧文件先备份到 ifb_import_backup/<时间>/，并记录方案包清单；异常时安全回滚 */
    internal fun install(
        staging: File,
        userDir: File,
        sourceFileName: String = "",
        onBeforeWrite: ((String) -> Unit)? = null
    ): ImportResult {
        // GitHub 打包的 zip 外面常套一层文件夹：以最浅的 *.schema.yaml 所在目录为根
        val first = staging.walkTopDown().filter { it.isFile && it.name.endsWith(SUFFIX) }
            .minByOrNull { it.toRelativeString(staging).count { c -> c == File.separatorChar } }
            ?: error("没有找到输入方案（*.schema.yaml）")
        val root = first.parentFile!!
        userDir.mkdirs()

        val ids = root.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(SUFFIX) }
            .map { it.name.removeSuffix(SUFFIX) }.filter { it !in helperOnly }.sorted()
        val packName = derivePackName(sourceFileName, ids, root)
        val existingStored = loadStoredPacks(userDir)
        val matchedPrev = existingStored.firstOrNull { isSamePack(it, packName, sourceFileName, ids) }
        val reimport = matchedPrev != null || ("rime_frost" in ids &&
            detectLegacyRimeFrostPack(userDir, existingStored) != null)
        val prevFilesByPath = matchedPrev?.files?.associateBy { normalizeRelPath(it.path) }.orEmpty()

        val backupDir = uniqueBackupDir(userDir)
        val backupDirRel = backupDir.relativeTo(userDir).invariantSeparatorsPath
        val manifestFile = File(userDir, PACKS_MANIFEST)
        val prevManifestBytes = manifestFile.takeIf { it.isFile }?.readBytes()

        var files = 0
        var backedUp = 0
        val skipped = ArrayList<String>()
        val createdFiles = ArrayList<File>()
        val createdDirs = LinkedHashSet<File>()
        val overwrittenPairs = ArrayList<Pair<File, File>>()
        val newRecords = LinkedHashMap<String, ImportedPackFile>()

        fun trackNewParentDirs(target: File) {
            var p = target.parentFile
            val stop = userDir.canonicalFile
            val chain = ArrayList<File>()
            while (p != null && p.canonicalFile != stop && !p.exists()) {
                chain.add(p)
                p = p.parentFile
            }
            createdDirs.addAll(chain)
        }

        try {
            val allSrc = root.walkTopDown().filter { it.isFile }.sortedBy { it.name.endsWith(SUFFIX) }.toList()
            for (src in allSrc) {
                val rel = normalizeRelPath(src.relativeTo(root).invariantSeparatorsPath)
                if (rel.isEmpty() || isProtected(rel)) {
                    skipped.add(rel)
                    continue
                }
                onBeforeWrite?.invoke(rel)
                val target = File(userDir, rel)
                val srcSha = sha256File(src)
                val prevRec = prevFilesByPath[rel]

                if (target.isFile) {
                    if (target.length() == src.length() && sha256File(target) == srcSha) {
                        newRecords[rel] = if (prevRec != null && matchedPrev != null && !matchedPrev.legacy) {
                            prevRec.copy(sha256 = srcSha)
                        } else {
                            ImportedPackFile(path = rel, sha256 = srcSha, existedBefore = true, backupRelPath = null)
                        }
                        continue
                    }
                    val bak = File(backupDir, rel)
                    bak.parentFile?.mkdirs()
                    copyPackFile(bak, target)
                    overwrittenPairs.add(target to bak)
                    copyPackFile(target, src)
                    backedUp++
                    files++
                    val bakRel = bak.relativeTo(userDir).invariantSeparatorsPath
                    newRecords[rel] = if (prevRec != null && matchedPrev != null && !matchedPrev.legacy) {
                        // 重装同一包时保留最初导入前的 existedBefore 与最早备份，防止丢失原始回滚点
                        prevRec.copy(
                            sha256 = srcSha,
                            backupRelPath = prevRec.backupRelPath ?: if (prevRec.existedBefore) bakRel else null
                        )
                    } else {
                        ImportedPackFile(path = rel, sha256 = srcSha, existedBefore = true, backupRelPath = bakRel)
                    }
                } else {
                    trackNewParentDirs(target)
                    copyPackFile(target, src)
                    createdFiles.add(target)
                    files++
                    newRecords[rel] = if (prevRec != null && matchedPrev != null && !matchedPrev.legacy) {
                        prevRec.copy(sha256 = srcSha)
                    } else {
                        ImportedPackFile(path = rel, sha256 = srcSha, existedBefore = false, backupRelPath = null)
                    }
                }
            }

            // 合并同一旧包里仍在磁盘上的其余文件记录，确保整包移除时能一并妥善处理
            if (matchedPrev != null) {
                for (oldRec in matchedPrev.files) {
                    val rel = normalizeRelPath(oldRec.path)
                    if (rel !in newRecords && File(userDir, rel).isFile) {
                        newRecords[rel] = oldRec
                    }
                }
            }

            val mergedSchemas = (ids + matchedPrev?.schemas.orEmpty().filter { File(userDir, it + SUFFIX).isFile })
                .distinct().sorted()
            val packId = matchedPrev?.id?.takeIf { it != LEGACY_RIME_FROST_ID }
                ?: run {
                    val slug = normalizePackStem(sourceFileName.ifBlank { packName }).ifEmpty { "pack" }
                    "${slug}_${System.currentTimeMillis()}"
                }
            val pack = ImportedPack(
                id = packId,
                name = packName,
                sourceFileName = sourceFileName.ifBlank { matchedPrev?.sourceFileName.orEmpty() },
                importedAtMs = System.currentTimeMillis(),
                schemas = mergedSchemas,
                files = newRecords.values.toList(),
                backupDir = if (backedUp > 0) backupDirRel else matchedPrev?.backupDir,
                legacy = false
            )
            val updatedPacks = existingStored.filter { it.id != matchedPrev?.id } + pack
            saveStoredPacks(userDir, updatedPacks)

            return ImportResult(
                schemas = ids,
                files = files,
                backedUp = backedUp,
                skipped = skipped,
                pack = pack,
                defaultSchema = defaultSchemaToEnable(ids, sourceFileName),
                reimport = reimport
            )
        } catch (e: Throwable) {
            // 安全回滚：恢复所有被覆盖的旧文件、删除新建文件与空目录、还原清单
            for ((target, bak) in overwrittenPairs.asReversed()) {
                runCatching {
                    if (bak.isFile) copyPackFile(target, bak)
                }
            }
            for (created in createdFiles.asReversed()) {
                runCatching { created.delete() }
            }
            for (dir in createdDirs.sortedByDescending { it.path.length }) {
                runCatching { if (dir.isDirectory && dir.listFiles().isNullOrEmpty()) dir.delete() }
            }
            runCatching { if (backupDir.exists()) backupDir.deleteRecursively() }
            runCatching {
                if (prevManifestBytes != null) writeAtomically(manifestFile, prevManifestBytes)
                else manifestFile.delete()
            }
            throw e
        }
    }

    // ---------------------------------------------------------------- 整包移除规划与安全回滚执行

    fun planPackRemoval(ctx: Context, packId: String): PackRemovalPlan? =
        planPackRemoval(userDir(ctx), sharedDir(), loadCatalog(ctx), packId, enabled(ctx))

    internal fun planPackRemoval(
        userDir: File,
        sharedDir: File,
        catalog: List<CatalogEntry>,
        packId: String,
        currentEnabled: List<String>
    ): PackRemovalPlan? {
        val allPacks = listImportedPacks(userDir, sharedDir, catalog)
        val pack = allPacks.firstOrNull { it.id == packId } ?: return null
        val otherPacks = allPacks.filter { it.id != pack.id }
        val otherPackFiles = otherPacks.flatMapTo(HashSet()) { p -> p.files.map { normalizeRelPath(it.path) } }
        val otherPackSchemas = otherPacks.flatMapTo(HashSet()) { it.schemas }

        // 与官方可下载清单重叠的文件集合
        val catalogFilesAll = catalog.flatMapTo(HashSet()) { c -> c.files.map { normalizeRelPath(it.path) } }
        val installedOtherCatalogFiles = catalog
            .filter { c ->
                File(userDir, c.id + SUFFIX).isFile &&
                    (pack.legacy || c.id !in pack.schemas || pack.files.any { normalizeRelPath(it.path) == c.id + SUFFIX && it.existedBefore })
            }
            .flatMapTo(HashSet()) { c -> c.files.map { normalizeRelPath(it.path) } }

        val backupRootCanonical = File(userDir, BACKUP_ROOT).canonicalPath + File.separator
        val planned = LinkedHashMap<String, PlannedPackFile>()

        for (rawRec in pack.files) {
            val rel = normalizeRelPath(rawRec.path)
            if (rel.isEmpty() || rel.contains("..") || rel.contains(':')) continue
            val target = File(userDir, rel)
            if (!target.isFile) continue

            if (isPersonalData(rel)) {
                planned[rel] = PlannedPackFile(rel, PackFileAction.KEEP_PERSONAL)
                continue
            }
            // 万象词库主入口受保护，绝不随第三方方案包删掉
            if (rel == "rime_ice.dict.yaml" && runCatching {
                    target.useLines { lines -> lines.take(5).any { it.startsWith(WanxiangDict.MARKER) } }
                }.getOrDefault(false)
            ) {
                planned[rel] = PlannedPackFile(rel, PackFileAction.KEEP_SHARED)
                continue
            }

            val currentSha = if (rawRec.sha256.isNotEmpty()) runCatching { sha256File(target) }.getOrDefault("") else ""
            if (rawRec.sha256.isNotEmpty() && !currentSha.equals(rawRec.sha256, ignoreCase = true)) {
                planned[rel] = PlannedPackFile(rel, PackFileAction.KEEP_MODIFIED)
                continue
            }

            if (rawRec.existedBefore) {
                val bakRel = rawRec.backupRelPath?.let { normalizeRelPath(it) }?.takeIf { it.isNotEmpty() }
                val bakFile = bakRel?.let { File(userDir, it) }
                val bakSafe = bakFile != null && bakFile.isFile &&
                    runCatching { bakFile.canonicalPath.startsWith(backupRootCanonical) }.getOrDefault(false)
                val neededByNewerPack = otherPacks.any { other ->
                    other.importedAtMs > pack.importedAtMs &&
                        other.files.any { f ->
                            normalizeRelPath(f.path) == rel &&
                                (f.sha256.isEmpty() || f.sha256.equals(currentSha, ignoreCase = true))
                        }
                }
                when {
                    neededByNewerPack -> planned[rel] = PlannedPackFile(rel, PackFileAction.KEEP_SHARED)
                    bakSafe -> planned[rel] = PlannedPackFile(rel, PackFileAction.RESTORE_BACKUP, bakRel)
                    else -> planned[rel] = PlannedPackFile(rel, PackFileAction.KEEP_PREEXISTING)
                }
                continue
            }

            if (rel in otherPackFiles) {
                planned[rel] = PlannedPackFile(rel, PackFileAction.KEEP_SHARED)
                continue
            }

            if (rel in installedOtherCatalogFiles) {
                planned[rel] = PlannedPackFile(rel, PackFileAction.KEEP_SHARED)
                continue
            }

            if (pack.legacy) {
                // 旧版包缺少安装前备份与哈希：凡与内置目录、雾凇词库或官方清单重叠的文件一律保守保留
                val inShared = File(sharedDir, rel).isFile
                val isBuiltinSchema = '/' !in rel && rel.endsWith(SUFFIX) && rel.removeSuffix(SUFFIX) in builtinMeta
                if (inShared || isBuiltinSchema || rel in rimeIceSharedCnDicts || rel in catalogFilesAll) {
                    planned[rel] = PlannedPackFile(rel, PackFileAction.KEEP_SHARED)
                    continue
                }
            }

            planned[rel] = PlannedPackFile(rel, PackFileAction.DELETE)
        }

        // 传递依赖扫描：若任何非本包保留文件或已保留文件仍引用某个待删文件，则保留该共享文件
        preserveReferencedFiles(userDir, planned)

        // 仅停用移除后不再可用的方案（内置或被保留的方案仍可用，不强制停用）
        val removedSchemaIds = planned.values.asSequence()
            .filter { it.action == PackFileAction.DELETE && '/' !in it.path && it.path.endsWith(SUFFIX) }
            .map { it.path.removeSuffix(SUFFIX) }
            .filter { id -> !File(sharedDir, id + SUFFIX).isFile && id !in otherPackSchemas }
            .toSet()

        val schemasToDisable = currentEnabled.filter { it in removedSchemaIds }
        val nextEnabled = currentEnabled.filter { it !in removedSchemaIds }
        val blocked = if (schemasToDisable.isNotEmpty() && nextEnabled.isEmpty()) {
            "至少保留一个输入方案，请先启用其他方案后再移除该方案包"
        } else {
            null
        }

        return PackRemovalPlan(
            pack = pack,
            schemasToDisable = schemasToDisable,
            nextEnabled = nextEnabled,
            files = planned.values.toList(),
            blockedReason = blocked
        )
    }

    private fun isReferenceTextFile(rel: String): Boolean {
        val lower = rel.lowercase(Locale.ROOT)
        return lower.endsWith(".yaml") || lower.endsWith(".json") || lower.endsWith(".lua")
    }

    private fun stripComments(rel: String, raw: String): String {
        val lower = rel.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".yaml") -> raw.lineSequence().joinToString("\n") { it.substringBefore('#') }
            lower.endsWith(".lua") -> raw.lineSequence().joinToString("\n") { it.substringBefore("--") }
            else -> raw
        }
    }

    private fun fileIsReferenced(rel: String, texts: List<String>): Boolean {
        if (texts.isEmpty()) return false
        val lower = rel.lowercase(Locale.ROOT)
        val fileName = rel.substringAfterLast('/')
        val patterns = ArrayList<Regex>(3)
        when {
            lower.endsWith(SUFFIX) -> {
                val id = fileName.removeSuffix(SUFFIX)
                // 同名词典的 name、dictionary 不是方案依赖。
                patterns.add(Regex("""(?m)(?:^\s*-\s+|\b(?:schema|schema_id|dependencies)\s*:\s*|[\[,]\s*)["']?${Regex.escape(id)}(?![A-Za-z0-9_/-])"""))
                patterns.add(Regex("""(?<![A-Za-z0-9_-])${Regex.escape(id)}\.schema\b"""))
            }
            lower.endsWith(".dict.yaml") -> {
                val relNoExt = rel.removeSuffix(".dict.yaml")
                val stem = fileName.removeSuffix(".dict.yaml")
                patterns.add(Regex("(?<![A-Za-z0-9_/-])${Regex.escape(relNoExt)}(?![A-Za-z0-9_/-])"))
                if ('/' in rel) {
                    patterns.add(
                        Regex(
                            "(?m)(?:^\\s*-\\s*|dictionary:\\s*|packs:\\s*\\[[^\\]]*|import_tables:[^\\n]*)${Regex.escape(stem)}(?![A-Za-z0-9_/-])"
                        )
                    )
                } else {
                    patterns.add(Regex("(?<![A-Za-z0-9_/-])${Regex.escape(stem)}(?![A-Za-z0-9_/-])"))
                }
            }
            lower.endsWith(".lua") -> {
                val modPath = rel.removePrefix("lua/").removeSuffix(".lua")
                val modDot = modPath.replace('/', '.')
                patterns.add(Regex("(?<![A-Za-z0-9_/-])${Regex.escape(modPath)}(?![A-Za-z0-9_/-])"))
                if (modDot != modPath) {
                    patterns.add(Regex("(?<![A-Za-z0-9_.])${Regex.escape(modDot)}(?![A-Za-z0-9_.])"))
                }
                patterns.add(Regex("(?<![A-Za-z0-9_/-])${Regex.escape(fileName)}(?![A-Za-z0-9_/-])"))
            }
            lower.endsWith(".json") || lower.endsWith(".txt") || lower.endsWith(".ocd2") -> {
                patterns.add(Regex("(?<![A-Za-z0-9_/-])${Regex.escape(rel)}(?![A-Za-z0-9_/-])"))
                patterns.add(Regex("(?<![A-Za-z0-9_/-])${Regex.escape(fileName)}(?![A-Za-z0-9_/-])"))
            }
            lower.endsWith(".yaml") -> {
                val relNoExt = rel.removeSuffix(".yaml")
                patterns.add(Regex("(?<![A-Za-z0-9_/-])${Regex.escape(rel)}(?![A-Za-z0-9_/-])"))
                patterns.add(Regex("(?<![A-Za-z0-9_/-])${Regex.escape(relNoExt)}(?![A-Za-z0-9_/-])"))
            }
            lower.endsWith(".gram") -> {
                val relNoExt = rel.removeSuffix(".gram")
                patterns.add(Regex("(?<![A-Za-z0-9_/-])${Regex.escape(rel)}(?![A-Za-z0-9_/-])"))
                patterns.add(Regex("(?<![A-Za-z0-9_/-])${Regex.escape(relNoExt)}(?![A-Za-z0-9_/-])"))
            }
            else -> {
                patterns.add(Regex("(?<![A-Za-z0-9_/-])${Regex.escape(rel)}(?![A-Za-z0-9_/-])"))
            }
        }
        return texts.any { text -> patterns.any { it.containsMatchIn(text) } }
    }

    private fun preserveReferencedFiles(userDir: File, planned: MutableMap<String, PlannedPackFile>) {
        val deleteCandidates = planned.values
            .filter { it.action == PackFileAction.DELETE }
            .mapTo(HashSet()) { it.path }
        if (deleteCandidates.isEmpty()) return

        val refTexts = ArrayList<String>()
        val seenSources = HashSet<String>()

        fun addSource(rel: String, file: File) {
            if (!isReferenceTextFile(rel) || !file.isFile || !seenSources.add(rel)) return
            // 词典文件可能很大，只取头部元数据（含 import_tables）避免大文件全量读入内存
            val raw = runCatching {
                if (rel.endsWith(".dict.yaml", ignoreCase = true) && file.length() > 64 * 1024) {
                    file.useLines { lines -> lines.take(120).joinToString("\n") }
                } else {
                    file.readText()
                }
            }.getOrDefault("")
            if (raw.isNotBlank()) refTexts.add(stripComments(rel, raw))
        }

        // 1. 磁盘上非待删的引用源文件（其他方案、custom.yaml、非本包词典/lua/json）
        userDir.walkTopDown()
            .onEnter { dir ->
                val name = dir.name
                dir == userDir || (name !in setOf("build", "sync", BACKUP_ROOT) && !name.endsWith(".userdb"))
            }
            .filter { it.isFile }
            .forEach { f ->
                val rel = normalizeRelPath(f.relativeTo(userDir).invariantSeparatorsPath)
                // 包清单列出了所有文件，启用列表会在移除时更新，两者均非方案依赖。
                if (rel != PACKS_MANIFEST && rel != "default.custom.yaml" && rel !in deleteCandidates && isReferenceTextFile(rel)) {
                    val op = planned[rel]
                    val sourceFile = if (op?.action == PackFileAction.RESTORE_BACKUP && op.backupRelPath != null) {
                        File(userDir, op.backupRelPath).takeIf { it.isFile } ?: f
                    } else {
                        f
                    }
                    addSource(rel, sourceFile)
                }
            }

        // 2. 不动点传播：被保留文件引用的文件也转为保留，并继续传播
        repeat(6) {
            var changed = false
            val curDeletes = planned.values.filter { it.action == PackFileAction.DELETE }
            for (op in curDeletes) {
                if (fileIsReferenced(op.path, refTexts)) {
                    planned[op.path] = op.copy(action = PackFileAction.KEEP_SHARED)
                    addSource(op.path, File(userDir, op.path))
                    changed = true
                }
            }
            if (!changed) return
        }
    }

    /** 整包移除已导入的方案包；任何步骤出错时自动安全回滚所有文件与配置 */
    fun removeImportedPack(ctx: Context, packId: String): PackRemovalOutcome =
        removeImportedPack(
            userDir = userDir(ctx),
            sharedDir = sharedDir(),
            catalog = loadCatalog(ctx),
            packId = packId,
            currentEnabled = enabled(ctx),
            saveEnabled = { next -> setEnabled(ctx, next) }
        )

    internal fun removeImportedPack(
        userDir: File,
        sharedDir: File,
        catalog: List<CatalogEntry>,
        packId: String,
        currentEnabled: List<String>,
        saveEnabled: (List<String>) -> Boolean,
        onBeforeApplyOp: ((PlannedPackFile) -> Unit)? = null
    ): PackRemovalOutcome {
        val plan = planPackRemoval(userDir, sharedDir, catalog, packId, currentEnabled)
            ?: return PackRemovalOutcome(removedPackName = "", error = "未找到该方案包")
        if (plan.blockedReason != null) {
            return PackRemovalOutcome(removedPackName = plan.pack.name, error = plan.blockedReason)
        }

        val defaultCustom = File(userDir, "default.custom.yaml")
        val prevDefaultCustomBytes = defaultCustom.takeIf { it.isFile }?.readBytes()
        if (plan.schemasToDisable.isNotEmpty() && defaultCustom.isFile) {
            if (withSchemaList(defaultCustom.readTextOrEmpty(), plan.nextEnabled) == null) {
                return PackRemovalOutcome(
                    removedPackName = plan.pack.name,
                    error = "检测到自定义配置，请在 default.custom.yaml 中手动移除该方案包内的方案"
                )
            }
        }

        val manifestFile = File(userDir, PACKS_MANIFEST)
        val prevManifestBytes = manifestFile.takeIf { it.isFile }?.readBytes()
        val rollbackDir = File(userDir, "$BACKUP_ROOT/.rm_rollback_${System.currentTimeMillis()}_${System.nanoTime()}")
        val undoStack = ArrayList<Pair<File, File>>()
        val touchedDirs = LinkedHashSet<File>()

        val mutatingOps = plan.files
            .filter { it.action == PackFileAction.DELETE || it.action == PackFileAction.RESTORE_BACKUP }
            // 先处理方案文件再处理配套文件
            .sortedByDescending { '/' !in it.path && it.path.endsWith(SUFFIX) }

        try {
            for (op in mutatingOps) {
                onBeforeApplyOp?.invoke(op)
                val target = File(userDir, op.path)
                if (!target.isFile) continue

                val snap = File(rollbackDir, op.path)
                snap.parentFile?.mkdirs()
                copyPackFile(snap, target)
                undoStack.add(target to snap)

                when (op.action) {
                    PackFileAction.DELETE -> {
                        if (!target.delete() && target.exists()) {
                            throw IOException("无法删除文件：${op.path}")
                        }
                        target.parentFile?.let { touchedDirs.add(it) }
                    }
                    PackFileAction.RESTORE_BACKUP -> {
                        val bakRel = op.backupRelPath ?: throw IOException("缺少备份路径：${op.path}")
                        val bakFile = File(userDir, bakRel)
                        if (!bakFile.isFile) throw IOException("备份文件不存在：$bakRel")
                        copyPackFile(target, bakFile)
                    }
                    else -> Unit
                }
            }

            if (plan.schemasToDisable.isNotEmpty()) {
                if (!saveEnabled(plan.nextEnabled)) {
                    throw IllegalStateException("检测到自定义配置，请在 default.custom.yaml 中手动移除该方案包内的方案")
                }
            }

            val remainingStored = loadStoredPacks(userDir).filter { it.id != plan.pack.id }
            if (remainingStored.isEmpty()) {
                if (manifestFile.isFile && !manifestFile.delete() && manifestFile.exists()) {
                    throw IOException("无法更新方案包清单")
                }
            } else {
                saveStoredPacks(userDir, remainingStored)
            }
        } catch (e: Throwable) {
            // 安全回滚全部文件变更与配置
            for ((target, snap) in undoStack.asReversed()) {
                runCatching {
                    if (snap.isFile) copyPackFile(target, snap)
                }
            }
            runCatching {
                if (prevDefaultCustomBytes != null) writeAtomically(defaultCustom, prevDefaultCustomBytes)
                else if (defaultCustom.exists()) defaultCustom.delete()
            }
            runCatching {
                if (prevManifestBytes != null) writeAtomically(manifestFile, prevManifestBytes)
                else if (manifestFile.exists()) manifestFile.delete()
            }
            runCatching { if (rollbackDir.exists()) rollbackDir.deleteRecursively() }
            return PackRemovalOutcome(
                removedPackName = plan.pack.name,
                error = "移除失败，已安全回滚：${e.message ?: e.javaClass.simpleName}"
            )
        }

        // 提交成功后的清理（不影响移除结果）
        runCatching { if (rollbackDir.exists()) rollbackDir.deleteRecursively() }
        runCatching {
            val stems = mutatingOps.asSequence()
                .filter { it.path.endsWith(SUFFIX) || it.path.endsWith(".dict.yaml") }
                .map { it.path.substringAfterLast('/').removeSuffix(".dict.yaml").removeSuffix(SUFFIX) }
                .toSet()
            if (stems.isNotEmpty()) {
                File(userDir, "build").listFiles().orEmpty()
                    .filter { b -> stems.any { s -> b.name.startsWith("$s.") } }
                    .forEach { it.delete() }
            }
        }
        runCatching {
            // 只清理实际被删除方案对应的自动生成补丁，用户改过的 *.custom.yaml 绝不删除
            plan.files.asSequence()
                .filter { it.action == PackFileAction.DELETE && '/' !in it.path && it.path.endsWith(SUFFIX) }
                .map { it.path.removeSuffix(SUFFIX) }
                .forEach { id ->
                    File(userDir, "$id.custom.yaml")
                        .takeIf { it.isFile && SettingsSync.ANDROID_DEFAULT_MARKER in it.readTextOrEmpty() }
                        ?.delete()
                }
        }
        runCatching {
            val userCanonical = userDir.canonicalFile
            for (dir in touchedDirs.sortedByDescending { it.path.length }) {
                var cur: File? = dir
                while (cur != null && cur.isDirectory && cur.canonicalFile != userCanonical) {
                    val children = cur.listFiles()
                    if (children != null && children.isEmpty()) {
                        if (!cur.delete()) break
                        cur = cur.parentFile
                    } else {
                        break
                    }
                }
            }
        }
        runCatching {
            // 清理已恢复且不再被任何方案包引用的备份文件
            val stillReferencedBackups = loadStoredPacks(userDir)
                .flatMapTo(HashSet()) { p -> p.files.mapNotNull { it.backupRelPath?.let(::normalizeRelPath) } }
            val restoredBaks = mutatingOps
                .filter { it.action == PackFileAction.RESTORE_BACKUP }
                .mapNotNull { it.backupRelPath?.let(::normalizeRelPath) }
                .filter { it !in stillReferencedBackups }
            val backupRoot = File(userDir, BACKUP_ROOT).canonicalFile
            for (bakRel in restoredBaks) {
                val f = File(userDir, bakRel)
                if (f.isFile && f.canonicalPath.startsWith(backupRoot.path + File.separator)) {
                    f.delete()
                    var p = f.parentFile
                    while (p != null && p.isDirectory && p.canonicalFile != backupRoot) {
                        if (p.listFiles()?.isEmpty() == true) {
                            if (!p.delete()) break
                            p = p.parentFile
                        } else break
                    }
                }
            }
        }

        return PackRemovalOutcome(
            removedPackName = plan.pack.name,
            disabledSchemas = plan.schemasToDisable,
            deletedFiles = plan.deleteCount,
            restoredFiles = plan.restoreCount,
            keptFiles = plan.keepCount
        )
    }
}
