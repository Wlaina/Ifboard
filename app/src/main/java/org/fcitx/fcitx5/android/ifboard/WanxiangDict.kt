/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 中文词库可以在「雾凇」（内置）和「万象」（按需下载）之间切换。
 *
 * 万象词库 (https://github.com/amzxyz/rime-wanxiang) 由 amzxyz 以 CC BY 4.0 发布。下载固定版本、逐个校验，
 * 再去掉声调（改动），编码就和雾凇完全一样：全拼、各种双拼、模糊音、学过的词都照旧可用。
 *
 * 切换只靠用户目录里的 rime_ice.dict.yaml：它优先于内置的同名文件，import_tables 指向万象的词典；
 * 删掉它就回到雾凇。不改任何方案或 *.custom.yaml，所以不影响多设备设置同步。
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.data.DataManager
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

object WanxiangDict {
    const val VERSION = "18.4.1"
    const val SIZE = 26_093_027L
    private const val ASSET_NAME = "rime-wanxiang-base.zip"
    private const val GITHUB_LATEST_API = "https://api.github.com/repos/amzxyz/rime-wanxiang/releases/latest"

    /** 网页会跳转到最新版的发布页，地址里带版本号，不占 GitHub 的查询次数 */
    private const val GITHUB_LATEST_PAGE = "https://github.com/amzxyz/rime-wanxiang/releases/latest"
    private const val CNB_WEB = "https://cnb.cool"
    private const val CNB_LATEST_API = "$CNB_WEB/amzxyz/rime-wanxiang/-/releases/latest"
    const val SOURCE_GITHUB = "GitHub"
    const val SOURCE_CNB = "CNB 国内镜像"

    private const val PREF_VERSION = "ifb_wanxiang_version"
    private const val PREF_DATE = "ifb_wanxiang_date"

    private val URLS = listOf(
        "https://github.com/amzxyz/rime-wanxiang/releases/download/v$VERSION/$ASSET_NAME",
        "$CNB_WEB/amzxyz/rime-wanxiang/-/releases/download/v$VERSION/$ASSET_NAME"
    )

    /** 默认内置版本（18.4.1）用到的词典与原文件的 SHA-256（用于首次切换且在线检查不可用时的可靠兜底） */
    private val FILES = linkedMapOf(
        "zi" to "72d19be950e11a71688b1991534f35ddc9a56fcbf6692baa7524cdf8be478777",
        "jichu" to "66ea65073cc04f25b54d330d05e0272a971fe969592ded81e55ae27d02fb73cc",
        "cuoyin" to "cdf3acd5626cf67a0fb255b1017a85064e0c395f08a778a76cc0b3087df7babb",
        "duoyin" to "b1a4ecf0ce2d9cb047b186f5bc1c1c48e21cd22537d0104bc0a4390736331222",
        "diming" to "86052a3f42cabd25b31ff1e114028f29e3867e93a58e1c8b0a96f7200c708f8f",
        "mingren" to "57b18decd3247f487c1f4e5ca0b5c3ccee981c0f631b2efe512ddcc895e90880",
        "yiren" to "188d718f5a8e0a0eda4002666ea4714489b051555b06ba2e5be7ff423ee2248b"
    )

    /** 一百多万条、本来就没有重复，不进内存去重 */
    private const val BIG = "jichu"
    private const val DIR = "wanxiang_dicts"
    private const val MAIN = "rime_ice.dict.yaml"
    internal const val MARKER = "# Ifboard: wanxiang dictionary"

    data class Remote(
        val version: String,
        val date: String,
        val url: String,
        val size: Long,
        val sha256: String?,
        val source: String = SOURCE_GITHUB
    ) {
        /** 只有发布页提供了合法 64 位 SHA-256 摘要才允许更新 */
        val hasTrustedDigest: Boolean get() = isValidSha256(sha256)
    }

    sealed class State {
        data object Idle : State()
        data class Downloading(val done: Long, val total: Long = SIZE) : State()
        data object Converting : State()
        /** 正在换回雾凇 */
        data object Restoring : State()
        data class Failed(val message: String) : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var job: Job? = null

    /** 第几次：取消后马上重来时，上一次收尾不能把这一次的进度盖掉 */
    private var runs = 0
    val busy get() = job?.isActive == true

    private fun dir(ctx: Context) = File(RimeSchemas.userDir(ctx), DIR)
    private fun main(ctx: Context) = File(RimeSchemas.userDir(ctx), MAIN)
    private fun backup(ctx: Context) = File(RimeSchemas.userDir(ctx), "$MAIN.ifb_orig")
    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)

    fun downloaded(ctx: Context) = FILES.keys.all { File(dir(ctx), "$it.dict.yaml").length() > 0 }

    fun active(ctx: Context) = main(ctx).let { f ->
        f.isFile && f.useLines { lines -> lines.take(5).any { it.startsWith(MARKER) } }
    }

    /** 恢复备份后：备份里说用万象，但这台手机没下载过，就先用回雾凇，不然引擎找不到词典 */
    fun dropIfMissing(ctx: Context) {
        if (active(ctx) && !downloaded(ctx)) main(ctx).delete()
    }

    /** 当前已下载万象词库的版本号；未下载返回 null */
    fun installedVersion(ctx: Context): String? {
        if (!downloaded(ctx)) return null
        sp(ctx).getString(PREF_VERSION, null)?.takeIf { it.isNotBlank() }?.let { return it }
        // 兼容旧版未写 SP 的安装：从 zi.dict.yaml 或 rime_ice.dict.yaml 标记行读取
        val zi = File(dir(ctx), "zi.dict.yaml")
        if (zi.isFile) {
            runCatching {
                zi.useLines { lines ->
                    lines.take(8).firstNotNullOfOrNull { line ->
                        Regex("""^version:\s*["']?([^"'\s#]+)["']?""").find(line)?.groupValues?.get(1)
                    }
                }
            }.getOrNull()?.let { return it }
        }
        return VERSION
    }

    /** 当前已下载万象词库的发布/更新日期（YYYY-MM-DD）；未知时回退到本地文件修改日期 */
    fun installedDate(ctx: Context): String? {
        if (!downloaded(ctx)) return null
        sp(ctx).getString(PREF_DATE, null)?.takeIf { it.isNotBlank() }?.let { return it }
        val lm = File(dir(ctx), "zi.dict.yaml").lastModified()
        if (lm > 0L) {
            return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(lm))
        }
        return null
    }

    internal fun isValidSha256(raw: String?): Boolean =
        raw != null && raw.length == 64 && raw.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    internal fun compareVersions(a: String, b: String): Int {
        val pa = a.removePrefix("v").split('.', '-', '_').mapNotNull { it.toIntOrNull() }
        val pb = b.removePrefix("v").split('.', '-', '_').mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = pa.getOrElse(i) { 0 }.compareTo(pb.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return a.removePrefix("v").compareTo(b.removePrefix("v"))
    }

    fun isNewer(ctx: Context, remote: Remote): Boolean {
        val cur = installedVersion(ctx) ?: return true
        return compareVersions(remote.version, cur) > 0
    }

    /** 解析 GitHub releases/latest JSON，读取 rime-wanxiang-base.zip 与官方 asset digest（sha256） */
    internal fun parseGithubRelease(jsonText: String): Remote {
        val obj = Json.parseToJsonElement(jsonText) as? JsonObject ?: error("发布页数据格式错误")
        val tag = (obj["tag_name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("v")?.trim().orEmpty()
        if (tag.isEmpty()) error("发布页缺少版本号")
        val published = (obj["published_at"] as? JsonPrimitive)?.contentOrNull?.take(10).orEmpty()
        val assets = obj["assets"] as? JsonArray ?: error("发布页没有附件列表")
        for (el in assets) {
            val a = el as? JsonObject ?: continue
            val name = (a["name"] as? JsonPrimitive)?.contentOrNull
            if (name == ASSET_NAME) {
                val url = (a["browser_download_url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (url.isBlank()) error("发布页缺少 $ASSET_NAME 下载地址")
                val size = ((a["size"] as? JsonPrimitive)?.longOrNull ?: SIZE).coerceAtLeast(1L)
                val updated = (a["updated_at"] as? JsonPrimitive)?.contentOrNull?.take(10)
                    ?.takeIf { it.isNotEmpty() } ?: published
                val digestRaw = (a["digest"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val sha = digestRaw.takeIf { it.startsWith("sha256:", ignoreCase = true) }
                    ?.substringAfter(':')
                    ?.trim()
                    ?.lowercase()
                    ?.takeIf(::isValidSha256)
                return Remote(
                    version = tag,
                    date = updated,
                    url = url,
                    size = size,
                    sha256 = sha,
                    source = SOURCE_GITHUB
                )
            }
        }
        error("官方发布页里没有找到 $ASSET_NAME")
    }

    /** 解析 CNB releases/latest JSON，读取 rime-wanxiang-base.zip 与官方 sha256 摘要 */
    internal fun parseCnbRelease(jsonText: String): Remote {
        val root = Json.parseToJsonElement(jsonText) as? JsonObject ?: error("国内镜像数据格式错误")
        val rel = (root["release"] as? JsonObject) ?: root
        // CNB 的版本号写在 tag_ref 里：refs/tags/v18.4.2
        val tag = ((rel["tag_ref"] ?: rel["tag_name"]) as? JsonPrimitive)?.contentOrNull
            ?.substringAfterLast('/')?.trim()?.removePrefix("v").orEmpty()
        if (tag.isEmpty()) error("国内镜像缺少版本号")
        val published = (rel["published_at"] as? JsonPrimitive)?.contentOrNull?.take(10).orEmpty()
        val assets = rel["assets"] as? JsonArray ?: error("国内镜像没有附件列表")
        for (el in assets) {
            val a = el as? JsonObject ?: continue
            val name = (a["name"] as? JsonPrimitive)?.contentOrNull
            if (name == ASSET_NAME) {
                val path = (a["path"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (path.isBlank()) error("国内镜像缺少 $ASSET_NAME 下载路径")
                val url = if (path.startsWith("http")) path else CNB_WEB + path
                val size = ((a["size_in_byte"] as? JsonPrimitive)?.longOrNull ?: SIZE).coerceAtLeast(1L)
                val updated = (a["updated_at"] as? JsonPrimitive)?.contentOrNull?.take(10)
                    ?.takeIf { it.isNotEmpty() } ?: published
                val algo = (a["hash_algo"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val hashVal = (a["hash_value"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val sha = hashVal
                    .takeIf { algo.equals("sha256", ignoreCase = true) && isValidSha256(it) }
                    ?.lowercase()
                return Remote(
                    version = tag,
                    date = updated,
                    url = url,
                    size = size,
                    sha256 = sha,
                    source = SOURCE_CNB
                )
            }
        }
        error("国内镜像里没有找到 $ASSET_NAME")
    }

    private fun fetchCnbRelease(): Remote {
        val req = Request.Builder()
            .url(CNB_LATEST_API)
            .header("User-Agent", "Ifboard-Android/${BuildConfig.VERSION_NAME}")
            .header("Accept", "application/vnd.cnb.web+json")
            .build()
        return IfboardSync.executeFriendly(IfboardHttp.shared, req).use { resp ->
            DictSources.requireOk(resp.code)
            parseCnbRelease(resp.body?.string().orEmpty())
        }
    }

    private fun fetchGithubRelease(): Remote {
        val req = Request.Builder()
            .url(GITHUB_LATEST_API)
            .header("User-Agent", "Ifboard-Android/${BuildConfig.VERSION_NAME}")
            .header("Accept", "application/vnd.github+json")
            .build()
        return IfboardSync.executeFriendly(IfboardHttp.shared, req).use { resp ->
            DictSources.requireOk(resp.code)
            parseGithubRelease(resp.body?.string().orEmpty())
        }
    }

    /** 只看发布页跳去哪里，拿版本号 */
    private fun fetchVersionFromPage(): String {
        val req = Request.Builder()
            .url(GITHUB_LATEST_PAGE)
            .head()
            .header("User-Agent", "Ifboard-Android/${BuildConfig.VERSION_NAME}")
            .build()
        val client = IfboardHttp.shared.newBuilder().followRedirects(false).build()
        return IfboardSync.executeFriendly(client, req).use { resp ->
            versionFromReleaseUrl(resp.header("Location")) ?: error("GitHub 发布页没有给出版本号")
        }
    }

    internal fun versionFromReleaseUrl(url: String?): String? =
        Regex("""^https://github\.com/amzxyz/rime-wanxiang/releases/tag/v?(\d[0-9A-Za-z._-]{0,30})$""")
            .find(url.orEmpty())?.groupValues?.get(1)

    /**
     * 查询万象词库最新版本：GitHub 查询接口 → GitHub 网页跳转（只有版本号）→ CNB 国内镜像（有版本号和摘要）。
     * 只问到版本号时 [Remote.sha256] 是空的：能告诉用户是不是最新，但不会下载
     */
    suspend fun fetchRemote(): Remote = withContext(Dispatchers.IO) {
        resolveRemote(::fetchGithubRelease, ::fetchVersionFromPage, ::fetchCnbRelease)
    }

    internal fun resolveRemote(github: () -> Remote, page: () -> String, cnb: () -> Remote): Remote {
        val failure = try {
            return github()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "wanxiang GitHub release unavailable")
            e
        }
        val version = DictSources.orNull(page)
        val mirror = DictSources.orNull(cnb)
        if (mirror != null && (version == null || compareVersions(mirror.version, version) >= 0)) return mirror
        if (version != null) {
            return Remote(
                version = version,
                date = "",
                url = "https://github.com/amzxyz/rime-wanxiang/releases/download/v$version/$ASSET_NAME",
                size = SIZE,
                sha256 = null
            )
        }
        throw DictSources.allFailed(failure)
    }

    /** 上次看主词典时的修改时间和结果：键盘每次刷新都要问，文件没变就不重读 */
    @Volatile
    private var seen: Pair<Long, Boolean>? = null

    private fun activeCached(ctx: Context): Boolean {
        val time = main(ctx).lastModified()
        seen?.let { if (it.first == time) return it.second }
        return active(ctx).also { seen = time to it }
    }

    /** 全拼方案自带的名字是「雾凇拼音」，换成万象词库后要显示「万象拼音」 */
    fun schemaName(ctx: Context, name: String): String =
        if (name == RIME_ICE_NAME && activeCached(ctx)) "万象拼音" else RimeSchemas.plainName(name)

    const val RIME_ICE_NAME = "雾凇拼音"

    /** 下载、替换、部署一次只做一件：设置页和「检查更新」共用同一个临时目录 */
    private val work = kotlinx.coroutines.sync.Mutex()

    private fun oldDir(ctx: Context) = File(RimeSchemas.userDir(ctx), "$DIR.bak")

    /** 换成万象；没下载过就先下载（优先下载带可信摘要的最新版，否则兜底内置 18.4.1） */
    fun enable(ctx: Context) {
        if (busy) return
        val app = ctx.applicationContext
        _state.value = if (downloaded(app)) State.Converting else State.Downloading(0, SIZE)
        val mine = ++runs
        job = FcitxApplication.getInstance().coroutineScope.launch {
            try {
                withContext(Dispatchers.IO) { work.withLock {
                    if (!downloaded(app)) {
                        val latest = runCatching { fetchRemote() }.getOrNull()?.takeIf { it.hasTrustedDigest }
                        if (latest != null) {
                            downloadVerifiedRemote(
                                ctx = app,
                                remote = latest,
                                onStage = { _state.value = State.Converting },
                                onProgress = { done, total -> _state.value = State.Downloading(done, total) }
                            )
                        } else {
                            downloadPinnedFallback(app)
                        }
                    }
                    oldDir(app).deleteRecursively()
                    activate(app, installedVersion(app) ?: VERSION)
                    _state.value = State.Converting
                    toast(app, "正在编译万象词库，约一两分钟后生效")
                    IfboardSync.deployOrRollback { restoreMain(app) }
                } }
                toast(app, "已切换至万象词库")
                _state.value = State.Idle
            } catch (e: CancellationException) {
                if (mine == runs) _state.value = State.Idle
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "wanxiang dictionary failed")
                _state.value = State.Failed(e.message ?: e.javaClass.simpleName)
                toast(app, "切换至万象词库失败：${e.message}")
            }
        }
    }

    /** 更新万象词库到指定远端版本（必须具备发布页提供的可信 SHA-256 摘要） */
    fun startUpdate(ctx: Context, remote: Remote) {
        if (busy) return
        val app = ctx.applicationContext
        _state.value = State.Downloading(0, remote.size)
        val mine = ++runs
        job = FcitxApplication.getInstance().coroutineScope.launch {
            try {
                downloadAndUpdate(
                    ctx = app,
                    remote = remote,
                    onStage = { _state.value = State.Converting },
                    onProgress = { done, total -> _state.value = State.Downloading(done, total) }
                )
                toast(app, "万象词库已更新至 ${remote.version} 版")
                _state.value = State.Idle
            } catch (e: CancellationException) {
                if (mine == runs) _state.value = State.Idle
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "wanxiang dictionary update failed")
                _state.value = State.Failed(e.message ?: e.javaClass.simpleName)
                toast(app, "万象词库更新失败：${e.message}")
            }
        }
    }

    /** 供 UpdateCenter 与设置页共用的挂起更新流程：校验可信摘要、下载、转换、原子替换与失败回滚 */
    suspend fun downloadAndUpdate(
        ctx: Context,
        remote: Remote,
        onStage: ((String) -> Unit)? = null,
        onProgress: (done: Long, total: Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        if (!remote.hasTrustedDigest) {
            error("发布页未提供可信的 SHA-256 校验摘要，为保证安全已跳过更新")
        }
        work.withLock {
            val oldVersion = sp(ctx).getString(PREF_VERSION, null)
            val oldDate = sp(ctx).getString(PREF_DATE, null)
            downloadVerifiedRemote(ctx, remote, onStage, onProgress)
            try {
                if (active(ctx)) {
                    refreshActiveMainDictVersion(ctx, remote.version)
                    onStage?.invoke("正在重新部署词库…")
                    IfboardSync.deployOrRollback {
                        val old = oldDir(ctx)
                        if (old.isDirectory) {
                            dir(ctx).deleteRecursively()
                            old.renameTo(dir(ctx))
                        }
                        sp(ctx).edit().putString(PREF_VERSION, oldVersion).putString(PREF_DATE, oldDate).apply()
                        refreshActiveMainDictVersion(ctx, oldVersion ?: VERSION)
                    }
                }
            } finally {
                // 新词库编译通过（或已经换回去）之后才丢掉旧的那份
                oldDir(ctx).deleteRecursively()
            }
        }
    }

    /** 主词典换回雾凇：用户自己改过的那份放回去，没有就用自带的 */
    private fun restoreMain(ctx: Context) {
        main(ctx).delete()
        backup(ctx).let { if (it.isFile) it.renameTo(main(ctx)) }
    }

    fun cancel() {
        job?.cancel()
    }

    /** 换回雾凇；[delete] 时连下载好的词典一起删掉 */
    fun disable(ctx: Context, delete: Boolean) {
        if (busy) return
        val app = ctx.applicationContext
        // 必须先离开 Idle：StateFlow 前后值相同就不通知，词库页会一直显示旧状态
        _state.value = State.Restoring
        val mine = ++runs
        job = FcitxApplication.getInstance().coroutineScope.launch {
            try { withContext(Dispatchers.IO) { work.withLock {
                val wasActive = active(app)
                if (wasActive) restoreMain(app)
                if (delete) {
                    dir(app).deleteRecursively()
                    sp(app).edit().remove(PREF_VERSION).remove(PREF_DATE).apply()
                }
                if (wasActive) {
                    toast(app, "已切换至雾凇词库，编译约需 1～2 分钟")
                    IfboardSync.rimeDeploy()
                }
            } } } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "restore rime-ice failed")
                toast(app, "切换至雾凇词库失败：${e.message}")
            } finally {
                if (mine == runs) _state.value = State.Idle
            }
        }
    }

    private suspend fun toast(ctx: Context, text: String) = withContext(Dispatchers.Main) {
        Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
    }

    private fun activate(ctx: Context, version: String = VERSION) {
        val target = main(ctx)
        if (active(ctx)) return
        val shared = File(DataManager.dataDir, "usr/share/rime-data/$MAIN")
        val text = mainDict((if (target.isFile) target else shared).readText(), version)
        if (target.isFile) target.copyTo(backup(ctx), overwrite = true)
        val tmp = File(target.parentFile, "$MAIN.ifbtmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) error("无法写入 $MAIN")
    }

    private fun refreshActiveMainDictVersion(ctx: Context, version: String) {
        val target = main(ctx)
        if (!target.isFile) return
        val lines = target.readText().replace("\r\n", "\n").lines().toMutableList()
        if (lines.isNotEmpty() && lines[0].startsWith(MARKER)) {
            lines[0] = "$MARKER $version"
            val tmp = File(target.parentFile, "$MAIN.ifbtmp")
            tmp.writeText(lines.joinToString("\n"))
            if (!tmp.renameTo(target)) tmp.delete()
        }
    }

    /** 把雾凇主词典的 import_tables 换成万象的词典，其余（大写字母、数字等）保留 */
    internal fun mainDict(original: String, version: String = VERSION): String {
        val text = original.removePrefix("\uFEFF").replace("\r\n", "\n")
        val start = text.indexOf("\nimport_tables:")
        val end = if (start < 0) -1 else text.indexOf("\n...", start)
        if (end < 0) error("$MAIN 的写法不认识，没有改动")
        val tables = FILES.keys.joinToString("") { "  - $DIR/$it\n" }
        return "$MARKER $version\n" + text.substring(0, start + 1) + "import_tables:\n" + tables + text.substring(end + 1)
    }

    // ---------------------------------------------------------------- 下载与转换

    /** 使用发布页提供的可信 SHA-256 摘要校验整包 zip，解压转换后原子替换并支持失败回滚；GitHub 下载失败时自动切换 CNB 镜像（使用镜像自身的可信摘要） */
    private suspend fun downloadVerifiedRemote(
        ctx: Context,
        remote: Remote,
        onStage: ((String) -> Unit)? = null,
        onProgress: (done: Long, total: Long) -> Unit
    ) {
        val expectedSha = remote.sha256?.takeIf(::isValidSha256)
            ?: error("发布页未提供可信的 SHA-256 校验摘要，无法安全更新")
        val tmp = File(ctx.cacheDir, "wanxiang-dict.zip")
        val staging = File(RimeSchemas.userDir(ctx), "$DIR.part")
        val oldBackup = File(RimeSchemas.userDir(ctx), "$DIR.bak")
        try {
            var activeRemote = remote
            var targetSha = expectedSha
            val actualSha = try {
                fetchAndHash(activeRemote.url, tmp) { done ->
                    onProgress(done, activeRemote.size)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (activeRemote.source != SOURCE_GITHUB) throw e
                Timber.w(e, "wanxiang GitHub asset download failed, falling back to CNB mirror")
                val mirror = runCatching { fetchCnbRelease() }.getOrElse { throw e }
                if (!mirror.hasTrustedDigest || compareVersions(mirror.version, activeRemote.version) < 0) {
                    throw e
                }
                activeRemote = mirror
                targetSha = mirror.sha256!!
                fetchAndHash(activeRemote.url, tmp) { done ->
                    onProgress(done, activeRemote.size)
                }
            }
            if (!actualSha.equals(targetSha, ignoreCase = true)) {
                error("安装包 SHA-256 校验失败，已放弃更新")
            }
            staging.deleteRecursively()
            staging.mkdirs()
            onStage?.invoke("正在转换并写入万象词库…")
            unpackConverted(tmp, staging, version = activeRemote.version, verifyIndividualSha = false)
            replaceDirWithRollback(staging, dir(ctx), oldBackup)
            sp(ctx).edit()
                .putString(PREF_VERSION, activeRemote.version)
                .putString(PREF_DATE, activeRemote.date)
                .apply()
        } finally {
            tmp.delete()
            staging.deleteRecursively()
            // 换下来的旧词库留给调用方：编译通过后才能删
        }
    }

    /** 兜底下载固定版本 18.4.1（逐个词典文件校验内置 SHA-256） */
    private suspend fun downloadPinnedFallback(ctx: Context) {
        val tmp = File(ctx.cacheDir, "wanxiang-dict.zip")
        val staging = File(RimeSchemas.userDir(ctx), "$DIR.part")
        val oldBackup = File(RimeSchemas.userDir(ctx), "$DIR.bak")
        try {
            var last: Throwable? = null
            for (url in URLS) {
                try {
                    fetchAndHash(url, tmp) { done -> _state.value = State.Downloading(done, SIZE) }
                    staging.deleteRecursively()
                    staging.mkdirs()
                    _state.value = State.Converting
                    unpackConverted(tmp, staging, version = VERSION, verifyIndividualSha = true)
                    replaceDirWithRollback(staging, dir(ctx), oldBackup)
                    sp(ctx).edit()
                        .putString(PREF_VERSION, VERSION)
                        .remove(PREF_DATE)
                        .apply()
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Timber.w(e, "wanxiang dictionary source failed: $url")
                    last = last ?: e
                }
            }
            throw last!!
        } finally {
            tmp.delete()
            staging.deleteRecursively()
            oldBackup.deleteRecursively()
        }
    }

    private fun replaceDirWithRollback(staging: File, target: File, backup: File) {
        backup.deleteRecursively()
        val hadOld = target.exists()
        if (hadOld && !target.renameTo(backup)) {
            error("无法备份旧词典目录")
        }
        if (!staging.renameTo(target)) {
            if (hadOld) backup.renameTo(target)
            error("无法保存词典")
        }
    }

    private suspend fun fetchAndHash(url: String, dest: File, onProgress: (Long) -> Unit): String =
        withContext(Dispatchers.IO) {
            onProgress(0L)
            IfboardSync.executeFriendly(IfboardHttp.download, Request.Builder().url(url).build()).use { resp ->
                DictSources.requireOk(resp.code)
                val body = resp.body ?: error("没有内容")
                // 压缩包、解压后的词典和更新前的旧词典备份会同时存在
                IfboardHttp.requireSpace(dest.parentFile, body.contentLength() * 4)
                dest.outputStream().use { out ->
                    JapaneseDict.copyHashed(body.byteStream(), out) { done ->
                        ensureActive()
                        onProgress(done)
                    }
                }
            }
        }

    private suspend fun unpackConverted(
        zipFile: File,
        dest: File,
        version: String,
        verifyIndividualSha: Boolean
    ) = withContext(Dispatchers.IO) {
        ZipFile(zipFile).use { zip ->
            for ((name, sha) in FILES) {
                ensureActive()
                val entry = zip.getEntry("dicts/$name.dict.yaml") ?: error("下载的文件里没有词典 $name")
                val outFile = File(dest, "$name.dict.yaml")
                if (verifyIndividualSha) {
                    val md = MessageDigest.getInstance("SHA-256")
                    DigestInputStream(zip.getInputStream(entry), md).use { input ->
                        outFile.outputStream().use { convert(name, input, it, dedupe = name != BIG, version = version) }
                    }
                    if (md.digest().joinToString("") { "%02x".format(it) } != sha) error("词典校验失败，请重试")
                } else {
                    zip.getInputStream(entry).use { input ->
                        outFile.outputStream().use { convert(name, input, it, dedupe = name != BIG, version = version) }
                    }
                }
                if (outFile.length() == 0L) error("词典 $name 转换结果为空")
            }
        }
    }

    private const val TONED = "āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüńňǹḿ"
    private const val PLAIN = "aaaaeeeeiiiioooouuuuvvvvvnnnm"

    /** hǎo → hao，lǜ → lv；和雾凇词库的写法一致 */
    internal fun stripTone(code: String): String {
        val sb = StringBuilder(code.length)
        for (c in code) {
            if (c.code < 0x80) { sb.append(c); continue }
            val i = TONED.indexOf(c)
            if (i >= 0) sb.append(PLAIN[i])
            else if (c !in "\u0300\u0301\u0304\u030C") sb.append(c) // 单独的声调符号直接去掉
        }
        return sb.toString()
    }

    /**
     * 万象给「嗯」「哼」标了不带元音的读音（n、ng、hm……）。留着的话，双拼打到第三键就会拆成「n + 两键」，
     * 「ni h」的第一个候选变成「嗯长」。改成雾凇的写法 en、heng、mu
     */
    internal fun fixSyllables(code: String): String {
        val padded = " $code "
        if (NO_VOWEL.keys.none { it in padded }) return code
        return code.split(' ').joinToString(" ") { NO_VOWEL[" $it "] ?: it }
    }

    private val NO_VOWEL = mapOf(" n " to "en", " ng " to "en", " m " to "mu", " hm " to "heng", " hng " to "heng")

    /** 转换规则改了就加一，以前下载好的词典会在启动后按新规则重写，不用重新下载 */
    private const val HEAD = "# Ifboard 2"

    private fun outdated(f: File) = f.bufferedReader().use { it.readLine() } != HEAD

    /** 以前的版本转换好的词典，按现在的规则再过一遍 */
    fun repair(ctx: Context) {
        val app = ctx.applicationContext
        FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.IO) {
            try {
                work.withLock {
                    if (!downloaded(app) || !outdated(File(dir(app), "zi.dict.yaml"))) return@withLock
                    val version = installedVersion(app) ?: VERSION
                    // zi 放最后：中途被打断的话，下次启动会接着做
                    for (name in FILES.keys.sortedBy { it == "zi" }) {
                        val f = File(dir(app), "$name.dict.yaml")
                        if (!outdated(f)) continue
                        val tmp = File(f.parentFile, "$name.ifbtmp")
                        f.inputStream().use { i -> tmp.outputStream().use { convert(name, i, it, dedupe = name != BIG, version = version) } }
                        if (!tmp.renameTo(f)) error("无法写入 $name")
                    }
                    if (!active(app)) return@withLock
                    refreshActiveMainDictVersion(app, version)
                    IfboardSync.rimeDeploy()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "wanxiang dictionary not repaired")
            }
        }
    }

    /** 「词<Tab>带声调编码<Tab>权重<Tab>说明」→ 雾凇格式。读到文件末尾，供调用方校验整个文件 */
    internal fun convert(
        name: String,
        input: InputStream,
        output: OutputStream,
        dedupe: Boolean,
        version: String = VERSION
    ) {
        val out = output.bufferedWriter()
        out.write("$HEAD\n---\nname: $name\nversion: \"$version\"\nsort: by_weight\n...\n")
        // 去掉声调后，同一个字的几个读音会变成同一条，只留权重最大的
        val merged = if (dedupe) LinkedHashMap<String, Int>() else null
        var body = false
        input.bufferedReader().forEachLine { line ->
            if (!body) { body = line == "..."; return@forEachLine }
            if (line.isEmpty() || line[0] == '#') return@forEachLine
            val a = line.split('\t')
            if (a.size < 2) return@forEachLine
            val key = a[0] + "\t" + fixSyllables(stripTone(a[1]))
            val weight = a.getOrNull(2)?.takeWhile { it in '0'..'9' }?.toIntOrNull() ?: 0
            if (merged == null) out.write("$key\t$weight\n")
            else if (weight > (merged[key] ?: -1)) merged[key] = weight
        }
        merged?.forEach { (k, w) -> out.write("$k\t$w\n") }
        out.flush()
    }
}
