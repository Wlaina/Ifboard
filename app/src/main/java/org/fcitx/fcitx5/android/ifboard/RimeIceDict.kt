/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 雾凇词库（iDvel/rime-ice）版本读取、在线检查更新与原子下载替换。
 *
 * 规则：
 *  · 只更新 cn_dicts/ 下的 6 个官方词典文件，绝不碰用户的 *.custom.yaml、学过的词与自定义词典；
 *  · 随包词库版本从内置 rime_ice.dict.yaml 及 cn_dicts 里各词典 中读取最大日期版本；
 *  · 当 APK 升级带来更新的随包词库时，自动清理用户目录中较旧的下载副本，切回随包版本；
 *  · 支持 GitHub / jsDelivr 多源回落；从 GitHub Tree 获取每个文件的 Git blob SHA-1 逐个校验，
 *    校验失败或替换异常时自动回滚旧文件。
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import okio.ByteString.Companion.decodeBase64
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.data.DataManager
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.security.MessageDigest

object RimeIceDict {

    const val REPO = "iDvel/rime-ice"
    private const val GITHUB_COMMIT_API = "https://api.github.com/repos/$REPO/commits?path=cn_dicts&per_page=1"
    private const val GITHUB_TREE_API_FMT = "https://api.github.com/repos/$REPO/git/trees/%s?recursive=1"

    /** 网页上的提交记录，不占 GitHub 的查询次数 */
    private const val GITHUB_COMMIT_FEED = "https://github.com/$REPO/commits/main/cn_dicts.atom"
    private const val JSDELIVR_META_API = "https://data.jsdelivr.com/v1/packages/gh/$REPO"

    /** 仅更新这 6 个内置雾凇中文词典文件，不动用户的其他任何词典或配置 */
    val DICT_FILES: List<String> = listOf(
        "8105.dict.yaml",
        "41448.dict.yaml",
        "base.dict.yaml",
        "ext.dict.yaml",
        "tencent.dict.yaml",
        "others.dict.yaml"
    )

    const val ESTIMATED_SIZE = 22L * 1024 * 1024

    private const val PREF_DL_VERSION = "ifb_rime_ice_dl_version"
    private const val PREF_DL_DATE = "ifb_rime_ice_dl_date"
    private const val PREF_DL_REF = "ifb_rime_ice_dl_ref"

    private val VERSION_REGEX = Regex("""(?m)^version:\s*["']?([0-9]{4}[.\-][0-9]{2}[.\-][0-9]{2}[^"'\s#]*)["']?""")

    data class LocalInfo(
        val version: String,
        val date: String,
        val fromDownloaded: Boolean,
        val bundledVersion: String
    )

    data class RemoteFile(
        val name: String,
        val size: Long,
        /** Git blob SHA-1（40 位十六进制），存在时逐文件严格校验 */
        val gitBlobSha1: String?,
        /** jsDelivr 给的 SHA-256（十六进制） */
        val sha256: String? = null
    ) {
        val hasDigest get() = gitBlobSha1 != null || sha256 != null
    }

    data class Remote(
        val version: String,
        val date: String,
        val ref: String,
        val totalSize: Long,
        val source: String,
        val files: List<RemoteFile>
    )

    sealed class State {
        data object Idle : State()
        data object Checking : State()
        data class Downloading(val done: Long, val total: Long, val currentFile: String) : State()
        data object Applying : State()
        data class Failed(val message: String) : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var job: Job? = null
    val busy: Boolean get() = job?.isActive == true

    private fun userCnDictsDir(ctx: Context) = File(RimeSchemas.userDir(ctx), "cn_dicts")
    private fun sharedRimeDir() = File(DataManager.dataDir, "usr/share/rime-data")
    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)

    // ------------------------------------------------------------------ 版本读取与比较（纯逻辑可单测）

    /** 从单个词典文件头部提取 version 字段（只读前 40 行） */
    internal fun extractVersionFromHeader(headerText: String): String? =
        VERSION_REGEX.find(headerText)?.groupValues?.get(1)?.trim()

    /** 把版本号里的日期标准化为 YYYY-MM-DD（如 2026.11.01 → 2026-11-01），便于比较 */
    internal fun normalizeDate(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val m = Regex("""(\d{4})[.\-/](\d{1,2})[.\-/](\d{1,2})""").find(raw) ?: return raw.trim()
        val y = m.groupValues[1]
        val mo = m.groupValues[2].padStart(2, '0')
        val d = m.groupValues[3].padStart(2, '0')
        return "$y-$mo-$d"
    }

    private val NORMALIZED_DATE_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")

    /** 比较两个词库日期版本（>0 表示 a 更新，<0 表示 b 更新，0 表示相同；非标准日期绝不视为比有效日期更新） */
    internal fun compareVersionDates(a: String?, b: String?): Int {
        val na = normalizeDate(a)
        val nb = normalizeDate(b)
        val aValid = NORMALIZED_DATE_REGEX.matches(na)
        val bValid = NORMALIZED_DATE_REGEX.matches(nb)
        return when {
            aValid && bValid -> na.compareTo(nb)
            aValid && !bValid -> 1
            !aValid && bValid -> -1
            else -> 0
        }
    }

    /** 计算 Git blob SHA-1（`sha1("blob <len>\0<bytes>")`），用于校验从 GitHub/镜像拉取的单文件 */
    internal fun gitBlobSha1(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-1")
        md.update("blob ${bytes.size}\u0000".toByteArray(Charsets.US_ASCII))
        md.update(bytes)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    internal fun gitBlobSha1(file: File): String {
        val md = MessageDigest.getInstance("SHA-1")
        md.update("blob ${file.length()}\u0000".toByteArray(Charsets.US_ASCII))
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 读出词典文件的头部：一直读到 YAML 头结束的 `...` 再多读几行正文。
     * 雾凇 2026-12 起 base.dict.yaml 在头部前放了约 150 KB 的说明注释，只读前几 KB 或前几十行会找不到头。
     * 最多读 [HEAD_MAX_BYTES]，防止镜像返回的异常大文件把内存吃满。
     */
    internal fun readDictHead(input: java.io.InputStream): String {
        val sb = StringBuilder()
        var bytes = 0
        var extra = -1
        input.bufferedReader().useLines { lines ->
            for (line in lines) {
                sb.append(line).append('\n')
                bytes += line.length + 1
                if (extra >= 0) {
                    if (++extra >= 20) break
                } else if (line.trimEnd() == "...") {
                    extra = 0
                }
                if (bytes >= HEAD_MAX_BYTES) break
            }
        }
        return sb.toString()
    }

    private const val HEAD_MAX_BYTES = 1 shl 20

    /** 校验雾凇词典文件基本结构（防止镜像返回 HTML 错误页或半截文件）；bytes 为 [readDictHead] 读出的头部 */
    internal fun isValidDictContent(expectedName: String, bytes: ByteArray): Boolean {
        if (bytes.size < 64) return false
        val head = bytes.decodeToString()
        if (!head.contains("---") || !head.contains("...")) return false
        val stem = expectedName.removeSuffix(".dict.yaml")
        if (!Regex("""(?m)^name:\s*["']?${Regex.escape(stem)}["']?\s*$""").containsMatchIn(head)) {
            return false
        }
        val bodyIdx = head.indexOf("\n...")
        if (bodyIdx < 0) return false
        val after = head.substring(bodyIdx + 4)
        return after.lineSequence().any { it.isNotEmpty() && !it.startsWith("#") && '\t' in it }
    }

    private fun readHeaderPrefix(file: File): String = runCatching {
        file.inputStream().use { readDictHead(it) }
    }.getOrDefault("")

    /** 扫描目录内 rime_ice.dict.yaml 与 cn_dicts 里各词典，取最新词库日期 */
    internal fun scanDirVersion(rimeDir: File): String? {
        val candidates = ArrayList<File>(DICT_FILES.size + 1)
        candidates += File(rimeDir, "rime_ice.dict.yaml")
        val cn = File(rimeDir, "cn_dicts")
        DICT_FILES.forEach { candidates += File(cn, it) }
        var maxDate = ""
        for (f in candidates) {
            if (!f.isFile) continue
            val v = extractVersionFromHeader(readHeaderPrefix(f)) ?: continue
            val norm = normalizeDate(v)
            if (norm > maxDate) maxDate = norm
        }
        return maxDate.ifEmpty { null }
    }

    /** 读取 APK 随包的雾凇词库版本 */
    fun bundledVersion(ctx: Context): String =
        bundledCache ?: readBundledVersion(ctx).also { bundledCache = it }

    @Volatile
    private var bundledCache: String? = null

    private fun readBundledVersion(ctx: Context): String {
        scanDirVersion(sharedRimeDir())?.let { return it }
        // 兜底直接从 assets 读取头部（例如尚未解包 DataManager 时）
        var maxDate = ""
        val assetPaths = listOf("usr/share/rime-data/rime_ice.dict.yaml") +
            DICT_FILES.map { "usr/share/rime-data/cn_dicts/$it" }
        for (path in assetPaths) {
            val head = runCatching {
                ctx.assets.open(path).use { readDictHead(it) }
            }.getOrNull() ?: continue
            val norm = normalizeDate(extractVersionFromHeader(head))
            if (norm > maxDate) maxDate = norm
        }
        return maxDate.ifEmpty { "内置" }
    }

    /** 检查用户目录中是否完整存在下载版雾凇词典 */
    private fun hasDownloadedDicts(ctx: Context): Boolean {
        val cn = userCnDictsDir(ctx)
        return DICT_FILES.all { File(cn, it).let { f -> f.isFile && f.length() > 0L } }
    }

    /**
     * 若随包词库版本比之前下载的更新（如升级了新版 APK），自动删除用户目录中的旧下载词典，
     * 恢复使用随包词库。返回 true 表示发生了回退清理。
     */
    fun reconcileWithBundled(ctx: Context): Boolean {
        val bundled = bundledVersion(ctx)
        if (!hasDownloadedDicts(ctx)) return false
        val dlDate = sp(ctx).getString(PREF_DL_DATE, null)
            ?: scanDirVersion(RimeSchemas.userDir(ctx))
            ?: return false
        if (compareVersionDates(bundled, dlDate) > 0) {
            val cn = userCnDictsDir(ctx)
            DICT_FILES.forEach { File(cn, it).delete() }
            if (cn.listFiles().isNullOrEmpty()) cn.delete()
            sp(ctx).edit()
                .remove(PREF_DL_VERSION)
                .remove(PREF_DL_DATE)
                .remove(PREF_DL_REF)
                .apply()
            Timber.i("rime-ice: bundled %s is newer than downloaded %s, reverted to bundled", bundled, dlDate)
            return true
        }
        return false
    }

    /** 读取当前生效的雾凇词库版本与日期信息 */
    fun localInfo(ctx: Context): LocalInfo {
        reconcileWithBundled(ctx)
        val bundled = bundledVersion(ctx)
        if (hasDownloadedDicts(ctx)) {
            val dlVer = sp(ctx).getString(PREF_DL_VERSION, null)
                ?: scanDirVersion(RimeSchemas.userDir(ctx))
                ?: bundled
            val dlDate = sp(ctx).getString(PREF_DL_DATE, null) ?: normalizeDate(dlVer)
            return LocalInfo(
                version = dlVer,
                date = dlDate.ifEmpty { dlVer },
                fromDownloaded = true,
                bundledVersion = bundled
            )
        }
        return LocalInfo(
            version = bundled,
            date = normalizeDate(bundled).ifEmpty { bundled },
            fromDownloaded = false,
            bundledVersion = bundled
        )
    }

    // ------------------------------------------------------------------ 检查上游更新

    /** 现在真正在用的那份词典：下载过的优先，没有就是随包的 */
    private fun effectiveFile(ctx: Context, name: String): File =
        File(userCnDictsDir(ctx), name).takeIf { it.isFile } ?: File(sharedRimeDir(), "cn_dicts/$name")

    /** 和上游内容不一样的词典。上游没给摘要（走镜像时）就全算 */
    internal fun changedFiles(remote: Remote, localFile: (String) -> File): List<RemoteFile> =
        remote.files.filter { rf ->
            val f = localFile(rf.name)
            !rf.hasDigest || !f.isFile || f.length() != rf.size || !digestMatches(rf, f)
        }

    internal fun digestMatches(rf: RemoteFile, f: File): Boolean = when {
        rf.gitBlobSha1 != null -> gitBlobSha1(f).equals(rf.gitBlobSha1, ignoreCase = true)
        rf.sha256 != null -> sha256(f).equals(rf.sha256, ignoreCase = true)
        else -> false
    }

    private fun sha256(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 查一次有没有新词典；没有返回 null。返回的 [Remote] 只带需要下载的文件 */
    suspend fun checkForUpdate(ctx: Context): Remote? = withContext(Dispatchers.IO) {
        val remote = fetchRemote(localInfo(ctx).date)
        if (remote.files.any { !it.hasDigest }) {
            return@withContext remote.takeIf { compareVersionDates(it.date, localInfo(ctx).date) > 0 }
        }
        val changed = changedFiles(remote) { effectiveFile(ctx, it) }
        if (changed.isEmpty()) null else remote.copy(files = changed, totalSize = changed.sumOf { it.size })
    }

    /**
     * 检查 iDvel/rime-ice 最新版本：
     * 1. GitHub 查询接口：最近一次改动词典的提交，结合 git tree 拿到各词典的摘要与大小；
     * 2. 查询次数用完时，从不占次数的网页提交记录拿提交号，再向 jsDelivr 要这个提交的 SHA-256 与大小；
     * 3. GitHub 完全连不上时，只能看 jsDelivr 上最新的正式发布。
     */
    private suspend fun fetchRemote(localDate: String): Remote = withContext(Dispatchers.IO) {
        resolveRemote(::fetchFromGithub, ::fetchFromFeed, ::fetchFromJsDelivrTag, localDate)
    }

    internal fun resolveRemote(github: () -> Remote, feed: () -> Remote, tag: () -> Remote, localDate: String): Remote {
        val failure = try {
            return github()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "rime-ice GitHub check failed")
            e
        }
        DictSources.orNull(feed)?.let { return it }
        val tagged = DictSources.orNull(tag) ?: throw DictSources.allFailed(failure)
        // 正式发布常落后好几个月：备用源上没有更新的，不等于已经最新，不能说「已是最新」
        if (compareVersionDates(tagged.date, localDate) <= 0) {
            error(DictSources.githubProblem(failure) + "，备用源暂无更新版本，请稍后重试")
        }
        return tagged
    }

    private fun getText(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Ifboard-Android/${BuildConfig.VERSION_NAME}")
            .build()
        return IfboardSync.executeFriendly(IfboardHttp.shared, req).use { resp ->
            DictSources.requireOk(resp.code)
            resp.body?.string().orEmpty()
        }
    }

    private fun fetchFromFeed(): Remote {
        val (commit, date) = parseCommitFeed(getText(GITHUB_COMMIT_FEED))
        return jsDelivrRemote(commit, date)
    }

    private fun fetchFromJsDelivrTag(): Remote {
        val tag = latestTag(getText(JSDELIVR_META_API))
        return jsDelivrRemote(tag, normalizeDate(tag))
    }

    private fun jsDelivrRemote(ref: String, date: String): Remote {
        val files = parseJsDelivrFiles(getText("$JSDELIVR_META_API@$ref?structure=flat"))
        return Remote(
            version = date,
            date = date,
            ref = ref,
            totalSize = files.sumOf { it.size },
            source = "jsDelivr 镜像",
            files = files
        )
    }

    /** 网页提交记录里最新一条的提交号和日期 */
    internal fun parseCommitFeed(atom: String): Pair<String, String> {
        val m = Regex("""<entry>[\s\S]*?Commit/([0-9a-f]{40})</id>[\s\S]*?<updated>(\d{4}-\d{2}-\d{2})""").find(atom)
            ?: error("GitHub 的提交记录看不懂")
        return m.groupValues[1] to m.groupValues[2]
    }

    internal fun latestTag(json: String): String {
        val versions = JSONObject(json).optJSONArray("versions") ?: JSONArray()
        return (0 until versions.length())
            .map { versions.getJSONObject(it).optString("version") }
            .filter { Regex("""^\d{4}\.\d{2}\.\d{2}$""").matches(it) }
            .maxOrNull() ?: error("备用源没有给出词库版本")
    }

    /** jsDelivr 的文件清单：大小和 base64 的 SHA-256；6 个词典缺一个、或者没给摘要就不认 */
    internal fun parseJsDelivrFiles(json: String): List<RemoteFile> {
        val list = JSONObject(json).optJSONArray("files") ?: JSONArray()
        val byName = (0 until list.length()).map { list.getJSONObject(it) }.associateBy { it.optString("name") }
        return DICT_FILES.map { name ->
            val item = byName["/cn_dicts/$name"] ?: error("备用源的词库不完整")
            val sha = item.optString("hash").decodeBase64()?.takeIf { it.size == 32 } ?: error("备用源没有给出校验信息")
            RemoteFile(name, item.optLong("size"), null, sha.hex())
        }
    }

    private fun githubReq(url: String) = Request.Builder()
        .url(url)
        .header("User-Agent", "Ifboard-Android/${BuildConfig.VERSION_NAME}")
        .header("Accept", "application/vnd.github+json")
        .build()

    private fun fetchFromGithub(): Remote {
        // 只看最近一次改动词典的提交：仓库里改说明、改方案都不算词库更新
        val commitJson = IfboardSync.executeFriendly(IfboardHttp.shared, githubReq(GITHUB_COMMIT_API)).use { resp ->
            DictSources.requireOk(resp.code)
            JSONArray(resp.body?.string().orEmpty()).getJSONObject(0)
        }
        val commitSha = commitJson.getString("sha")
        val date = normalizeDate(
            commitJson.optJSONObject("commit")?.optJSONObject("committer")?.optString("date")
        ).ifEmpty { commitSha.take(7) }

        // 获取该 commit 的文件树以读取每个 cn_dicts 里各词典的精确大小与 Git blob SHA-1
        val treeFiles = HashMap<String, Pair<Long, String>>()
        DictSources.orNull {
            val treeUrl = GITHUB_TREE_API_FMT.format(commitSha)
            IfboardSync.executeFriendly(IfboardHttp.shared, githubReq(treeUrl)).use { resp ->
                if (resp.isSuccessful) {
                    val tree = JSONObject(resp.body?.string().orEmpty()).optJSONArray("tree") ?: JSONArray()
                    for (i in 0 until tree.length()) {
                        val item = tree.getJSONObject(i)
                        val path = item.optString("path")
                        if (path.startsWith("cn_dicts/") && path.endsWith(".dict.yaml")) {
                            val name = path.removePrefix("cn_dicts/")
                            val size = item.optLong("size", 0L)
                            val sha = item.optString("sha").takeIf { it.length == 40 }
                            if (sha != null) treeFiles[name] = size to sha
                        }
                    }
                }
            }
        }

        // 即使提交接口正常，文件树也可能被限流。改查同一提交的清单，禁止降级为无摘要下载。
        if (!treeFiles.keys.containsAll(DICT_FILES)) return jsDelivrRemote(commitSha, date)
        val files = DICT_FILES.map { name ->
            val (size, sha) = treeFiles.getValue(name)
            RemoteFile(name, size, sha)
        }
        return Remote(
            version = date,
            date = date,
            ref = commitSha,
            totalSize = files.sumOf { it.size }.takeIf { it > 0L } ?: ESTIMATED_SIZE,
            source = "GitHub",
            files = files
        )
    }

    // ------------------------------------------------------------------ 下载、校验、原子替换与失败回滚

    /** 异步启动雾凇词库更新（供设置页使用） */
    fun startUpdate(ctx: Context, remote: Remote? = null) {
        if (busy) return
        val app = ctx.applicationContext
        _state.value = State.Checking
        val mine = ++runs
        job = FcitxApplication.getInstance().coroutineScope.launch {
            try {
                val target = remote ?: checkForUpdate(app)
                if (target == null) {
                    _state.value = State.Idle
                    return@launch
                }
                downloadAndApply(
                    ctx = app,
                    remote = target,
                    onStage = { _state.value = State.Applying },
                    onProgress = { done, total, file ->
                        _state.value = State.Downloading(done, total, file)
                    }
                )
                _state.value = State.Idle
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, "雾凇词库已更新至 ${target.date} 版，正在重新部署", Toast.LENGTH_LONG).show()
                }
            } catch (e: CancellationException) {
                if (mine == runs) _state.value = State.Idle
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "rime-ice update failed")
                if (mine != runs) return@launch
                _state.value = State.Failed(e.message ?: e.javaClass.simpleName)
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, "雾凇词库更新失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun cancel() {
        job?.cancel()
        _state.value = State.Idle
    }

    /** 第几次更新：取消后马上重来时，上一次收尾不能把这一次的进度盖掉 */
    private var runs = 0

    /** 设置页和「检查更新」共用同一个临时目录，一次只做一件 */
    private val work = kotlinx.coroutines.sync.Mutex()

    /** 供 UpdateCenter 与设置页共用的挂起更新流程：下载、逐文件校验、备份、原子替换、失败回滚 */
    suspend fun downloadAndApply(
        ctx: Context,
        remote: Remote,
        onStage: ((String) -> Unit)? = null,
        onProgress: (done: Long, total: Long, currentFile: String) -> Unit
    ) = withContext(Dispatchers.IO) { work.withLock {
        val rimeDir = RimeSchemas.userDir(ctx)
        val cnDir = userCnDictsDir(ctx)
        val staging = File(rimeDir, "cn_dicts.part").apply { deleteRecursively(); mkdirs() }
        val backup = File(rimeDir, "cn_dicts.bak").apply { deleteRecursively() }
        val total = remote.totalSize.coerceAtLeast(1L)
        var accumulated = 0L

        try {
            var latestHeaderDate = remote.date
            // 查更新时 GitHub 就连不上的，下载先走镜像，不用每个文件都等它超时
            var preferred = if (remote.source == "GitHub") 0 else 1
            for (rf in remote.files) {
                ensureActive()
                val file = File(staging, rf.name)
                IfboardHttp.requireSpace(file.parentFile, rf.size * 2)
                var reported = 0L
                val (source, headDate) = downloadVerified(remote.ref, rf, file, preferred) { url ->
                    downloadOneFile(url, file, rf.size) { fileDone ->
                        reported = maxOf(reported, fileDone)
                        onProgress((accumulated + reported).coerceAtMost(total), total, rf.name)
                    }
                }
                preferred = source
                if (compareVersionDates(headDate, latestHeaderDate) > 0) latestHeaderDate = headDate

                accumulated += file.length()
                onProgress(accumulated.coerceAtMost(total), total, rf.name)
            }

            onStage?.invoke("正在替换词典并部署…")
            // 没变的词典从现在用的那份补齐，保证 6 个是同一批
            DICT_FILES.filter { !File(staging, it).isFile }.forEach { effectiveFile(ctx, it).copyTo(File(staging, it)) }
            applyWithRollback(staging, cnDir, backup)

            val old = listOf(PREF_DL_VERSION, PREF_DL_DATE, PREF_DL_REF).associateWith { sp(ctx).getString(it, null) }
            sp(ctx).edit()
                .putString(PREF_DL_VERSION, remote.version)
                .putString(PREF_DL_DATE, latestHeaderDate.ifEmpty { remote.date })
                .putString(PREF_DL_REF, remote.ref)
                .apply()

            // 如果当前用的是雾凇（非万象），立即触发重新部署使新词库生效
            if (!WanxiangDict.active(ctx)) {
                IfboardSync.deployOrRollback {
                    DICT_FILES.forEach { name ->
                        val bak = File(backup, name)
                        if (bak.isFile) bak.copyTo(File(cnDir, name), overwrite = true) else File(cnDir, name).delete()
                    }
                    sp(ctx).edit().apply { old.forEach { (k, v) -> putString(k, v) } }.apply()
                }
            }
        } finally {
            staging.deleteRecursively()
            backup.deleteRecursively()
        }
    } }

    /** 原子替换目标目录中的 6 个雾凇词典；任意文件失败立即从 backup 完整回滚，不动用户的其他词典 */
    internal fun applyWithRollback(staging: File, cnDir: File, backup: File) {
        cnDir.mkdirs()
        backup.deleteRecursively()
        backup.mkdirs()
        val touched = LinkedHashSet<String>()
        val backedUp = HashSet<String>()
        try {
            for (name in DICT_FILES) {
                val src = File(staging, name)
                if (!src.isFile) error("缺少临时词典文件 $name")
                val dst = File(cnDir, name)
                if (dst.isFile) {
                    dst.copyTo(File(backup, name), overwrite = true)
                    backedUp += name
                }
                touched += name
                val tmp = File(cnDir, "$name.ifbtmp")
                src.copyTo(tmp, overwrite = true)
                if (!tmp.renameTo(dst)) {
                    dst.delete()
                    if (!tmp.renameTo(dst)) {
                        tmp.delete()
                        error("无法写入词典 $name")
                    }
                }
            }
        } catch (e: Throwable) {
            // 回滚：恢复被触碰前存在的旧文件，删除新写入的残余文件与临时文件
            for (name in touched) {
                val dst = File(cnDir, name)
                val bak = File(backup, name)
                File(cnDir, "$name.ifbtmp").delete()
                runCatching {
                    if (name in backedUp && bak.isFile) {
                        bak.copyTo(dst, overwrite = true)
                    } else {
                        dst.delete()
                    }
                }
            }
            throw e
        }
    }

    /** 每个来源都必须通过相同校验。只重试当前文件，后续优先使用上次成功的节点。 */
    internal suspend fun downloadVerified(
        ref: String, rf: RemoteFile, dest: File, preferred: Int, download: suspend (String) -> Unit
    ): Pair<Int, String> {
        require(rf.hasDigest) { "缺少词库校验信息" }
        val path = "$REPO@$ref/cn_dicts/${rf.name}"
        val urls = listOf(
            "https://raw.githubusercontent.com/$REPO/$ref/cn_dicts/${rf.name}",
            "https://cdn.jsdelivr.net/gh/$path",
            "https://fastly.jsdelivr.net/gh/$path"
        )
        var invalid = false
        var last: Exception? = null
        for (index in urls.indices.sortedBy { it != preferred }) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            try {
                download(urls[index])
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if ((rf.size <= 0 || dest.length() == rf.size) && digestMatches(rf, dest)) {
                    val head = dest.inputStream().use { readDictHead(it) }
                    if (isValidDictContent(rf.name, head.toByteArray())) {
                        return index to normalizeDate(extractVersionFromHeader(head))
                    }
                }
                invalid = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (e.message?.contains("存储空间不足") == true) throw e
                last = e
                Timber.w(e, "rime-ice download failed: %s", urls[index])
            }
            dest.delete()
        }
        throw IllegalStateException(
            if (invalid) "词库文件校验失败，已保留原词库，请稍后重试"
            else "无法下载 ${rf.name}，请检查网络后重试", last
        )
    }

    private suspend fun downloadOneFile(url: String, dest: File, expectedSize: Long, onProgress: (Long) -> Unit) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Ifboard-Android/${BuildConfig.VERSION_NAME}")
            .build()
        IfboardSync.executeFriendly(IfboardHttp.download, req).use { resp ->
            DictSources.requireOk(resp.code)
            val body = resp.body ?: error("响应为空")
            // 新文件下完才替换旧文件，两份会同时存在
            if (expectedSize <= 0) IfboardHttp.requireSpace(dest.parentFile, body.contentLength() * 2)
            val buf = ByteArray(64 * 1024)
            var done = 0L
            var told = 0L
            dest.outputStream().use { out ->
                body.byteStream().use { input ->
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (expectedSize > 0 && done + n > expectedSize) error("词库文件超出预期大小")
                        out.write(buf, 0, n)
                        done += n
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - told >= 200) {
                            told = now
                            onProgress(done)
                        }
                    }
                }
            }
        }
    }
}
