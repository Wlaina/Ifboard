/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: sync of Rime user dictionaries, settings and touch model (Cloudflare file store, or WebDAV) + GitHub release update check.
 *
 * Rime keeps one snapshot per device in  <rime user dir>/sync/<installation_id>/ (one .userdb.txt per dictionary)
 * and merges every other device folder found there when it syncs. WebDAV mirrors that layout:
 *   <server>/<dir>/<installation_id>/<name>.userdb.txt
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.reloadPinyinDict
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.pinyin.PinyinDictManager
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ifboard.clipsync.CloudDrive
import org.fcitx.fcitx5.android.ifboard.clipsync.OneDriveStore
import org.fcitx.fcitx5.android.ifboard.clipsync.SyncInvite
import org.fcitx.fcitx5.android.input.keyboard.TypoCorrector
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object IfboardSync {

    const val REPO = "Wlaina/Ifboard"
    const val URL_KOOFR = "https://app.koofr.net/dav/Koofr"
    const val URL_JIANGUOYUN = "https://dav.jianguoyun.com/dav/"
    const val DEFAULT_WEBDAV_URL = URL_KOOFR
    private const val TOUCH_MODEL_DIR = "_touch_model"
    private const val TOUCH_MODEL_FILE = "touch_model.json"
    private const val AUTO_SYNC_RETRY_COOLDOWN_MS = 30L * 60 * 1000L

    data class Result(
        val uploaded: Int,
        val downloaded: Int,
        val devices: List<String>,
        val touchSynced: Boolean = false,
        val touchSamples: Int = 0,
        val settingsUploaded: Int = 0,
        val settingsDownloaded: Int = 0,
        /** 个人补全词条 / 学词屏蔽表这次有上传或下载 */
        val completionsSynced: Boolean = false,
        /** 手动导入拼音词库本次同步统计 */
        val importedDictsUploaded: Int = 0,
        val importedDictsDownloaded: Int = 0,
        val importedDictsDeleted: Int = 0,
        val importedDictsSkipped: Int = 0,
        val importedDictsWarning: String? = null
    )

    data class ConnectionTestResult(
        val deviceDirs: List<String>,
        val hasCloudTouchModel: Boolean,
        val cloudTouchSamples: Int,
        val cloudSettingsCount: Int = 0
    )

    private val autoSyncRunning = AtomicBoolean(false)
    private val lastAutoAttemptMs = AtomicLong(0L)

    internal val http by lazy {
        IfboardHttp.shared.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun rimeDir(ctx: Context) = File(ctx.getExternalFilesDir(null), "data/rime")

    fun installationId(ctx: Context): String? =
        File(rimeDir(ctx), "installation.yaml").takeIf { it.exists() }?.readLines()
            ?.firstOrNull { it.trim().startsWith("installation_id:") }
            ?.substringAfter(":")?.trim()?.trim('"', '\'')

    /** 网络错误换成看得懂的中文 */
    fun friendly(e: java.io.IOException): String = when (e) {
        is java.net.UnknownHostException -> "网络无法连接或域名解析失败，请检查网络"
        is java.net.SocketTimeoutException -> "连接超时，请稍后再试"
        is javax.net.ssl.SSLException -> "安全连接（TLS）失败，请检查网络环境或系统时间"
        is java.net.ConnectException -> "无法连接到服务器，请检查地址与网络"
        is java.net.SocketException -> "连接已中断，请重试"
        else -> "网络请求失败，请重试"
    }

    fun executeFriendly(client: OkHttpClient, req: Request): okhttp3.Response {
        return try {
            client.newCall(req).execute()
        } catch (e: java.io.IOException) {
            throw IllegalStateException(friendly(e), e)
        }
    }

    /** 同上，服务器说太忙（429 / 502–504）时等几秒再试，最多三次。一轮同步要发几十个请求，坚果云很容易嫌太快 */
    fun executePatient(client: OkHttpClient, req: Request): okhttp3.Response {
        var attempt = 0
        while (true) {
            val res = executeFriendly(client, req)
            if (attempt >= 2 || res.code !in intArrayOf(429, 502, 503, 504)) return res
            val wait = res.header("Retry-After")?.toLongOrNull()?.coerceIn(1, 15) ?: (2L + 3L * attempt)
            res.close()
            Thread.sleep(wait * 1000)
            attempt++
        }
    }

    /** WebDAV 的错误码换成小白能懂的话 */
    private fun davError(code: Int, what: String): String = when (code) {
        401 -> "账号或密码不对"
        403 -> "网盘拒绝访问：请检查应用密码和文件夹权限"
        423 -> "网盘里的文件正被占用，请稍后再试"
        429, 502, 503, 504 -> "网盘太忙，请过几分钟再试"
        507 -> "网盘空间满了"
        else -> "$what（$code）"
    }

    /** Ask Rime to export this device's snapshot and merge the others (same as the keyboard's 同步) */
    suspend fun rimeSync() {
        // librime 合并同步快照时会建临时库「.temp」，Android 上合并后删不干净；
        // 残留的空 .temp.userdb 会在下次同步时被当成用户词库去备份并报
        // 「failed synchronizing 1/2 user dicts」，表现为先报错再成功。同步前先清掉它。
        removeStaleTempUserDb()
        runCatching {
            val conn = FcitxDaemon.connect("IfboardSync")
            try {
                // 词多的手机要好几秒，固定等一会儿不可靠：没合并完就读快照，会丢词或删不掉词
                EngineTips.awaitMaintenance { conn.runOnReady {
                    val sync = statusArea().flatMap { listOf(it) + (it.menu?.toList() ?: emptyList()) }
                        .firstOrNull { it.name.contains("sync", ignoreCase = true) }
                    if (sync != null) {
                        activateAction(sync.id)
                    } else {
                        setAddonSubConfig("rime", "sync")
                    }
                } }
            } finally {
                FcitxDaemon.disconnect("IfboardSync")
            }
        }
    }

    /**
     * 触发 Rime 重新部署（fullcheck=true），使同步下来的个人配置与自定义短语立即生效。
     * @return 引擎明确说失败时返回 false
     */
    suspend fun rimeDeploy(): Boolean {
        val result = runCatching {
            val conn = FcitxDaemon.connect("IfboardSyncDeploy")
            try {
                // 换成大词库时要编译几十秒，等它真正做完再让界面说「好了」
                EngineTips.awaitMaintenance { conn.runOnReady { setAddonSubConfig("rime", "deploy") } }
            } finally {
                FcitxDaemon.disconnect("IfboardSyncDeploy")
            }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
        if (result == null) runCatching { FcitxDaemon.restartFcitx() }
        return result != EngineTips.Result.Failed
    }

    /** 换词库后部署；失败就用 [rollback] 换回旧的再部署一次，并抛出说明 */
    suspend fun deployOrRollback(rollback: suspend () -> Unit) {
        if (rimeDeploy()) return
        rollback()
        val recovered = rimeDeploy()
        error(
            if (recovered) "词库编译失败，已恢复原词库"
            else "词库编译失败，已恢复原词库。如仍无法输入中文，请检查自定义输入方案"
        )
    }

    private fun removeStaleTempUserDb() = runCatching {
        val dir = File(rimeDir(FcitxApplication.getInstance()), ".temp.userdb")
        if (dir.isDirectory) dir.deleteRecursively()
    }

    internal class Dav(base: String, private val user: String, private val pass: String) : SettingsSync.RemoteStore {
        val root = base.trimEnd('/') + "/"
        /** 文件夹名里的空格、# 和中文都要编码，不然地址会被截断 */
        private fun enc(path: String) = path.split('/').joinToString("/") {
            java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }

        private fun req(url: String) = Request.Builder().url(url).header("Authorization", Credentials.basic(user, pass))

        override fun mkcol(path: String) {
            val clean = path.trim('/').ifEmpty { return }
            var current = ""
            for (seg in clean.split('/')) {
                if (seg.isBlank()) continue
                current = if (current.isEmpty()) seg else "$current/$seg"
                executePatient(http, req(root + enc(current) + "/").method("MKCOL", null).build()).use {
                                        if (it.code !in 200..399 && it.code != 405) error(davError(it.code, "创建目录失败"))
                }
            }
        }

        override fun put(path: String, bytes: ByteArray, contentType: String) {
            executePatient(http, req(root + enc(path)).put(bytes.toRequestBody(contentType.toMediaType())).build()).use {
                                if (!it.isSuccessful) error(davError(it.code, "上传失败"))
            }
        }

        override fun delete(path: String) {
            executePatient(http, req(root + enc(path)).delete().build()).use {
                if (!it.isSuccessful && it.code != 404) error(davError(it.code, "删除失败"))
            }
        }

        override fun getWithMeta(path: String): SettingsSync.RemoteBlob? {
            executePatient(http, req(root + enc(path)).get().build()).use { resp ->
                if (resp.code == 404) return null
                                if (!resp.isSuccessful) error(davError(resp.code, "下载失败"))
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                val lmStr = resp.header("Last-Modified")
                val lmMs = if (!lmStr.isNullOrBlank()) {
                    runCatching {
                        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US).apply {
                            timeZone = TimeZone.getTimeZone("GMT")
                        }.parse(lmStr)?.time ?: 0L
                    }.getOrDefault(0L)
                } else 0L
                return SettingsSync.RemoteBlob(bytes, lmMs)
            }
        }

        /** 条件下载：内容未变（304）时返回 (null, 原 etag)，省流量 */
        fun getIfChanged(path: String, etag: String?): Pair<ByteArray?, String?> {
            val b = req(root + enc(path)).get()
            if (!etag.isNullOrEmpty()) b.header("If-None-Match", etag)
            executePatient(http, b.build()).use {
                if (it.code == 304) return null to etag
                if (!it.isSuccessful) return null to null
                return it.body?.bytes() to it.header("ETag")
            }
        }

        fun get(path: String): ByteArray? =
            executePatient(http, req(root + enc(path)).get().build()).use { if (it.isSuccessful) it.body?.bytes() else null }

        /** names of direct children; folders end with "/" */
        override fun list(path: String): List<String> {
            val body = """<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""
            val clean = path.trim('/')
            val url = if (clean.isEmpty()) root else root + enc(clean) + "/"
            executePatient(
                http,
                req(url).header("Depth", "1").method("PROPFIND", body.toRequestBody("application/xml".toMediaType())).build()
            ).use { resp ->
                                if (resp.code == 404) return emptyList()
                if (!resp.isSuccessful) error(davError(resp.code, "服务器响应异常"))
                val xml = resp.body?.string().orEmpty()
                val self = runCatching {
                    java.net.URLDecoder.decode(java.net.URI(url).rawPath, "UTF-8")
                }.getOrDefault(java.net.URI(url).path).trimEnd('/')
                val parser = android.util.Xml.newPullParser().apply {
                    setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                    setInput(xml.reader())
                }
                val out = mutableListOf<String>()
                var inResponse = false
                var href: String? = null
                var isCollection = false
                var event = parser.eventType
                while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        org.xmlpull.v1.XmlPullParser.START_TAG -> when (parser.name.lowercase()) {
                            "response" -> {
                                inResponse = true
                                href = null
                                isCollection = false
                            }
                            "href" -> if (inResponse) href = parser.nextText().trim()
                            "collection" -> if (inResponse) isCollection = true
                        }
                        org.xmlpull.v1.XmlPullParser.END_TAG -> if (parser.name.lowercase() == "response" && inResponse) {
                            inResponse = false
                            val raw = href
                            if (!raw.isNullOrBlank()) {
                                val decoded = runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
                                val pathOnly = if (decoded.startsWith("http")) {
                                    runCatching { java.net.URI(decoded).path }.getOrDefault(decoded)
                                } else {
                                    decoded
                                }
                                val trimmed = pathOnly.trimEnd('/')
                                if (trimmed != self && trimmed.isNotEmpty()) {
                                    val name = trimmed.substringAfterLast('/')
                                    if (name.isNotEmpty()) {
                                        val dir = isCollection || pathOnly.endsWith("/")
                                        out += if (dir) "$name/" else name
                                    }
                                }
                            }
                        }
                    }
                    event = parser.next()
                }
                return out.distinct()
            }
        }
    }

    /** WebDAV 地址有没有问题；null 表示可以用 */
    fun webdavUrlProblem(raw: String): String? {
        val url = raw.trim().toHttpUrlOrNull() ?: return "地址格式不对，应该像 https://example.com/dav/"
        return if (!url.isHttps && !IfboardHttp.isLanHost(url.host)) "外网地址必须用 https，否则密码会被看到" else null
    }

    suspend fun testConnection(url: String, user: String, pass: String, dir: String): ConnectionTestResult =
        withContext(Dispatchers.IO) {
            val cleanUrl = url.trim().ifEmpty { DEFAULT_WEBDAV_URL }
            webdavUrlProblem(cleanUrl)?.let { error(it) }
            require(user.isNotBlank() && pass.isNotBlank()) { "请先填写 WebDAV 账号和密码" }
            val dav = Dav(cleanUrl, user, pass)
            val base = dir.trim('/').ifEmpty { "Ifboard" }
            // 先探测根目录验证认证是否通过，再检查目标目录与触摸习惯文件
            dav.list("")
            val dirs = dav.list(base)
                .filter { it.endsWith("/") }
                .map { it.trimEnd('/') }
                .filter { !it.startsWith("_") && !it.startsWith(".") }
            val touchJson = dav.get("$base/$TOUCH_MODEL_DIR/$TOUCH_MODEL_FILE")?.toString(Charsets.UTF_8)
            val parsedTouch = touchJson?.let { TypoCorrector.parsePayload(it) }
            val cloudSettingsCount = runCatching { SettingsSync.countCloudSettings(dav, base) }.getOrDefault(0)
            ConnectionTestResult(
                deviceDirs = dirs,
                hasCloudTouchModel = parsedTouch != null,
                cloudTouchSamples = parsedTouch?.samples ?: 0,
                cloudSettingsCount = cloudSettingsCount
            )
        }

    suspend fun webdavSync(ctx: Context, url: String, user: String, pass: String, dir: String): Result =
        withContext(Dispatchers.IO) {
            val cleanUrl = url.trim().ifEmpty { DEFAULT_WEBDAV_URL }
            require(cleanUrl.startsWith("http")) { "请先填写 WebDAV 地址" }
            require(user.isNotBlank() && pass.isNotBlank()) { "请先填写 WebDAV 账号和密码" }
            val id = installationId(ctx) ?: error("本机 Rime 设备号尚未生成，请先输入文字")
            rimeSync()
            syncWith(ctx, Dav(cleanUrl, user, pass), dir.trim('/').ifEmpty { "Ifboard" }, id,
                File(ctx.filesDir, "ifboard_settings_sync.json"))
        }

    /** Cloudflare 文件存储里的根目录名（路径整体加密，看不出来） */
    private const val CLOUD_BASE = "Ifboard"
    /** 已经把 WebDAV 上的旧数据合并进 Cloudflare */
    private const val PREF_CF_MIGRATED = "ifb_cf_store_migrated"
    /** 收到 "files" 通知触发的同步，两次至少间隔这么久；这次同步的上传也不再通知别的设备（防止几台设备互相触发） */
    private const val NOTIFY_SYNC_COOLDOWN_MS = 4L * 60 * 60 * 1000L
    private const val NOTIFY_SYNC_DELAY_MS = 15_000L
    private val cloudMutex = Mutex()
    private val lastNotifySyncMs = AtomicLong(0L)
    @Volatile
    private var notifyJob: Job? = null

    private fun webdavConfigured(sp: android.content.SharedPreferences) =
        sp.getString("ifb_webdav_user", "").orEmpty().isNotBlank() && WebDavSecret.get(sp).isNotBlank()

    /** 进度和合并用的词表快照按中继、房间隔离，文件名不含访问密钥。 */
    internal fun relayState(access: ClipSync.CloudAccess): String {
        if (!SyncInvite.isSelfHosted(access.baseUrl)) return "ifboard_settings_sync_cf.json"

        val id = CloudStore.sha256Hex("${access.baseUrl}/v1/${access.room}".toByteArray())
        return "ifboard_settings_sync_self_$id.json"
    }

    /** 选了中继，而且填好地址、配好对 */
    fun usesCloud(): Boolean = ClipSync.cloudAccess() != null

    /** 一个能存词库和设置的地方。[state] 记着上次和它同步到哪里，各存各的，互不影响 */
    private class Place(val name: String, val base: String, val state: File, val store: SettingsSync.RemoteStore)

    private fun place(ctx: Context, m: SyncPlan.Method?): Place? {
        fun state(name: String) = File(ctx.filesDir, name)
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        return when (m) {
            SyncPlan.Method.Cloudflare, SyncPlan.Method.SelfHosted -> ClipSync.cloudAccess()?.let {
                Place(m.label, CLOUD_BASE, state(relayState(it)), CloudStore(it))
            }
            SyncPlan.Method.WebDav -> {
                val url = sp.getString("ifb_webdav_url", null).orEmpty().trim().ifEmpty { DEFAULT_WEBDAV_URL }
                if (!webdavConfigured(sp) || !url.startsWith("http")) null
                else Place(
                    "WebDAV", sp.getString("ifb_webdav_dir", null).orEmpty().trim('/').ifEmpty { "Ifboard" },
                    state("ifboard_settings_sync.json"), Dav(url, sp.getString("ifb_webdav_user", "").orEmpty(), WebDavSecret.get(sp))
                )
            }
            SyncPlan.Method.OneDrive ->
                if (!CloudDrive.isLoggedIn()) null
                else Place("OneDrive", CLOUD_BASE, state("ifboard_settings_sync_od.json"), OneDriveStore)
            SyncPlan.Method.Lan, null -> null
        }
    }

    /** 主同步的存放处；选了「同一个 Wi-Fi」或还没配好时为 null */
    private fun mainPlace(ctx: Context) = place(ctx, SyncPlan.method())
    private fun backupPlace(ctx: Context) = place(ctx, SyncPlan.backup())

    /** 备份包放在主同步里（主同步不存文件时放备用里）：存储和根目录 */
    internal fun backupStore(ctx: Context): Triple<String, String, SettingsSync.RemoteStore>? =
        (mainPlace(ctx) ?: backupPlace(ctx))?.let { Triple(it.name, it.base, it.store) }

    /** 主同步方式的存储和根目录（剪贴板固定条目放在里面）；只选了「同一个 Wi-Fi」时为 null */
    internal fun primaryStore(ctx: Context, notice: String): Pair<String, SettingsSync.RemoteStore>? {
        if (SyncPlan.method().isRelay)
            return ClipSync.cloudAccess()?.let { CLOUD_BASE to CloudStore(it, notice = notice) }
        return mainPlace(ctx)?.let { it.base to it.store }
    }

    /** 能同步词库和设置：主同步或备用同步至少配好了一个 */
    fun configured(ctx: Context): Boolean = when (SyncPlan.method()) {
        SyncPlan.Method.Cloudflare, SyncPlan.Method.SelfHosted -> usesCloud() || SyncPlan.backup() != null
        SyncPlan.Method.WebDav -> backupConfigured(ctx)
        SyncPlan.Method.OneDrive -> CloudDrive.isLoggedIn() || SyncPlan.backup() != null
        SyncPlan.Method.Lan -> SyncPlan.backup() != null
    }

    /** WebDAV 的账号填好了（不管现在用不用它） */
    fun backupConfigured(ctx: Context): Boolean {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        // 先看账号（不解密），没填就不用碰 Keystore
        return !sp.getString("ifb_webdav_user", null).isNullOrBlank() && webdavConfigured(sp)
    }

    private const val PREF_LAST_VIA = "ifb_sync_last_via"
    private const val PREF_LAST_BACKUP = "ifb_sync_last_backup"
    private const val BACKUP_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000L

    /** 上一次同步实际走的通道，给界面显示 */
    fun lastVia(ctx: Context): String =
        PreferenceManager.getDefaultSharedPreferences(ctx).getString(PREF_LAST_VIA, null)?.replace("网盘", " WebDAV")?.trim()
            ?: SyncPlan.method().label

    private suspend fun syncPlace(ctx: Context, p: Place): Result {
        if (p.store is CloudStore) return cloudSync(ctx)
        return withContext(OneDriveStore.io()) {
            val id = installationId(ctx) ?: error("本机 Rime 设备号尚未生成，请先输入文字")
            cloudMutex.withLock {
                rimeSync()
                syncWith(ctx, p.store, p.base, id, p.state)
            }
        }
    }

    /** 由主同步状态文件派生导入词库同步的独立状态文件，按通道/中继房间隔离 */
    internal fun importedDictStateFile(settingsState: File): File =
        File(settingsState.parentFile, "${settingsState.nameWithoutExtension}_imported_dicts.json")

    /** 冲突覆盖前的本地旧词库隔离备份目录（不放在词库目录内，避免重复扫描） */
    internal fun importedDictBackupDir(settingsState: File): File =
        File(settingsState.parentFile, "imported_dicts_backup")

    /** 拉取导入词库变更后，通知 Fcitx 拼音引擎与 Rime 附加词库包重载 */
    internal suspend fun reloadImportedDicts(ctx: Context) {
        val app = ctx.applicationContext
        runCatching {
            val conn = FcitxDaemon.connect("IfboardImportedDictReload")
            try {
                conn.runOnReady { reloadPinyinDict() }
            } finally {
                FcitxDaemon.disconnect("IfboardImportedDictReload")
            }
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Timber.w(it, "reload pinyin dict after imported dict sync failed")
        }
        runCatching {
            UserDicts.sync(app, quiet = true)
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Timber.w(it, "sync UserDicts after imported dict sync failed")
        }
    }

    /** 仅同步手动导入的拼音词库（独立立即同步入口），不触碰 Rime 词库、设置、触摸模型或剪贴板 */
    suspend fun syncImportedDictsNow(ctx: Context): ImportedDictSync.SyncResult {
        val app = ctx.applicationContext
        if (!Features.syncEnabled) error("同步已关闭，请先在「同步与传输」里打开")
        if (!ImportedDictSync.isEnabled(app)) error("导入词库同步未开启，请先打开「手动导入的拼音词库」开关")
        val main = mainPlace(app)
        val backup = backupPlace(app)
        if (main == null && backup == null) error("请先在「同步与传输」中配置同步方式")
        val id = installationId(app) ?: "android-imported-dicts"

        suspend fun runOn(p: Place, viaLabel: String): ImportedDictSync.SyncResult =
            withContext(OneDriveStore.io()) {
                cloudMutex.withLock {
                    val res = ImportedDictSync.sync(
                        dictDir = PinyinDictManager.userDictDir,
                        stateFile = importedDictStateFile(p.state),
                        backupDir = importedDictBackupDir(p.state),
                        store = p.store,
                        baseDir = p.base,
                        deviceId = id
                    )
                    if (res.needsEngineReload) {
                        reloadImportedDicts(app)
                    }
                    ImportedDictSync.recordLastSync(app, viaLabel)
                    res.copy(via = viaLabel)
                }
            }

        if (main == null) {
            val only = backup!!
            return runOn(only, "备用 " + only.name)
        }
        return try {
            runOn(main, main.name)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (backup == null) throw e
            Timber.w(e, "imported dict sync: main failed, using the backup")
            runOn(backup, "备用 " + backup.name)
        }
    }

    /** 「立即同步」与自动同步的统一入口：先走主同步，连不上时改走备用 */
    suspend fun syncNow(ctx: Context): Result {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        fun via(name: String) = sp.edit().putString(PREF_LAST_VIA, name).apply()
        fun backedUp() = sp.edit().putLong(PREF_LAST_BACKUP, System.currentTimeMillis()).apply()
        fun recordImported(name: String, r: Result) {
            if (ImportedDictSync.isEnabled(ctx) && r.importedDictsWarning == null) {
                ImportedDictSync.recordLastSync(ctx, name)
            }
        }
        if (!Features.syncEnabled) error("同步已关闭，请先在「同步与传输」里打开")
        val main = mainPlace(ctx)
        val backup = backupPlace(ctx)
        if (main == null) {
            val only = backup ?: error("请先在「同步与传输」中配置同步方式")
            return syncPlace(ctx, only).also {
                val viaName = "备用 " + only.name
                via(viaName); backedUp(); recordImported(viaName, it)
            }
        }
        val r = try {
            syncPlace(ctx, main)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (backup == null) throw e
            Timber.w(e, "main sync failed, using the backup")
            return syncPlace(ctx, backup).also {
                val viaName = "备用 " + backup.name
                via(viaName); backedUp(); recordImported(viaName, it)
            }
        }
        via(main.name)
        recordImported(main.name, r)
        // 备用平时也要跟上：每周顺带同步一次，主同步哪天不能用了数据也不会太旧
        if (backup != null && System.currentTimeMillis() - sp.getLong(PREF_LAST_BACKUP, 0L) > BACKUP_INTERVAL_MS) {
            runCatching { syncPlace(ctx, backup); backedUp() }.onFailure { Timber.w(it, "weekly backup sync failed") }
        }
        return r
    }

    /** [quiet]：上传不通知其他设备，收到通知后做的同步用 */
    suspend fun cloudSync(ctx: Context, quiet: Boolean = false): Result = withContext(Dispatchers.IO) {
        val access = ClipSync.cloudAccess() ?: error("请先填写云中转地址并完成剪贴板配对")
        val id = installationId(ctx) ?: error("本机 Rime 设备号尚未生成，请先输入文字")
        cloudMutex.withLock {
            val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
            // 第一次：先从 WebDAV 拉旧数据并合并到本机，再整体写进 Cloudflare
            val selfHosted = SyncInvite.isSelfHosted(access.baseUrl)
            var migrated = selfHosted || sp.getBoolean(PREF_CF_MIGRATED, false)
            val store = CloudStore(access, quiet)
            // 别的设备已经把设置搬到 Cloudflare 了：不要再让 WebDAV 上的旧内容经本机盖过去
            if (!migrated && SettingsSync.countCloudSettings(store, CLOUD_BASE) > 0) migrated = true
            if (!migrated && webdavConfigured(sp)) {
                runCatching {
                    webdavSync(
                        ctx,
                        sp.getString("ifb_webdav_url", DEFAULT_WEBDAV_URL).orEmpty(),
                        sp.getString("ifb_webdav_user", "").orEmpty(),
                        WebDavSecret.get(sp),
                        sp.getString("ifb_webdav_dir", "Ifboard").orEmpty()
                    )
                }.onSuccess { migrated = true }
                    .onFailure { Timber.w(it, "cloud sync: WebDAV migration failed, retry next time") }
            } else {
                migrated = true
                rimeSync()
            }
            val r = syncWith(ctx, store, CLOUD_BASE, id, File(ctx.filesDir, relayState(access)))
            if (!selfHosted) sp.edit().putBoolean(PREF_CF_MIGRATED, migrated).apply()
            r
        }
    }

    /** 和放在内存里的「云端」同步一次：手机和电脑配对后搬词库、短语用（见 [MoveSettings]），不影响平时同步的进度 */
    internal suspend fun exchange(ctx: Context, store: SettingsSync.RemoteStore, base: String) = withContext(Dispatchers.IO) {
        val id = installationId(ctx) ?: error("本机 Rime 设备号尚未生成，请先输入文字")
        val dir = File(ctx.cacheDir, "move_state").apply { deleteRecursively(); mkdirs() }
        try {
            cloudMutex.withLock {
                rimeSync()
                syncWith(ctx, store, base, id, File(dir, "state.json"), touch = false, importedDicts = false)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- 个人补全词条 / 屏蔽表：改完马上同步

    /** 轻量同步只管这两个文件：不用导出词库、也不用重新部署（键盘和 Lua 按修改时间自己重读） */
    val LIGHT_FILES = setOf(WordLearner.MANUAL_FILE, WordLearner.BLOCK_FILE)
    private const val LIGHT_PUSH_DELAY_MS = 1_500L
    private const val LIGHT_PULL_DELAY_MS = 2_000L
    @Volatile
    private var lightJob: Job? = null

    /**
     * 只同步个人补全词条和学词屏蔽表。上传后中转会通知其他在线设备「文件变了」，它们随即拉取。
     * @return null 表示没配置同步或还没有设备号
     */
    suspend fun syncLight(ctx: Context): SettingsSync.SyncOutcome? = withContext(OneDriveStore.io()) {
        val app = ctx.applicationContext
        if (!Features.syncEnabled) return@withContext null
        val id = installationId(app) ?: return@withContext null
        cloudMutex.withLock {
            suspend fun go(p: Place) = SettingsSync.syncAll(
                rimeDir = rimeDir(app), stateFile = p.state, store = p.store, baseDir = p.base, deviceId = id, only = LIGHT_FILES
            )
            val backup = backupPlace(app)
            val main = mainPlace(app) ?: return@withLock backup?.let { go(it) }
            try {
                go(main)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (backup == null) throw e
                Timber.w(e, "light sync: main failed, using the backup")
                go(backup)
            }
        }
    }

    private const val LIGHT_PULL_INTERVAL_MS = 10L * 60 * 1000L
    private val lastLightPullMs = AtomicLong(0L)

    /** 粗筛：哪种方式都没填过就不用往下看（只读内存里的设置，不解密、不联网） */
    private fun anyFilled(sp: android.content.SharedPreferences) =
        !sp.getString(ClipSync.PREF_RELAY_URL, null).isNullOrBlank() ||
            !sp.getString(ClipSync.PREF_SELF_HOSTED_URL, null).isNullOrBlank() ||
            !sp.getString("ifb_webdav_user", null).isNullOrBlank() || CloudDrive.isLoggedIn()

    /** 弹键盘时顺便拉一次（最多 10 分钟一次）：熄屏、断网时错过的「文件变了」通知靠这个补上 */
    private fun maybeLightPull(app: Context, sp: android.content.SharedPreferences) {
        val now = System.currentTimeMillis()
        val last = lastLightPullMs.get()
        if (now - last < LIGHT_PULL_INTERVAL_MS) return
        if (!anyFilled(sp)) return
        if (!lastLightPullMs.compareAndSet(last, now)) return
        if (lightJob?.isActive == true) return
        scheduleLight(app, LIGHT_PULL_DELAY_MS, "keyboard")
    }

    /** 本机改了补全词条 / 屏蔽表：稍等一下（合并连续几次保存）再推上去 */
    fun requestLightPush(ctx: Context) = scheduleLight(ctx, LIGHT_PUSH_DELAY_MS, "push")

    private fun scheduleLight(ctx: Context, delayMs: Long, why: String) {
        val app = ctx.applicationContext
        // 关了「自动同步」就只在手动同步时才动
        if (!Features.syncEnabled || !PreferenceManager.getDefaultSharedPreferences(app).getBoolean("ifb_auto_sync_daily", true)) return
        lightJob?.cancel()
        lightJob = FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.IO) {
            delay(delayMs)
            if (!networkOk(app)) return@launch
            runCatching { syncLight(app) }
                .onSuccess { o -> if (o != null) Timber.i("light sync (%s): up=%d down=%d", why, o.uploaded, o.downloaded) }
                .onFailure { Timber.w(it, "light sync (%s) failed", why) }
        }
    }

    /** 同步总开关关掉了：排着队的同步都不做了 */
    fun cancelPending() {
        lightJob?.cancel()
        notifyJob?.cancel()
    }

    /** 中转通知「别的设备写入了文件存储」：先马上拉一次补全词条 / 屏蔽表，再按原来的节奏做完整同步 */
    fun onCloudFilesChanged(ctx: Context) {
        val app = ctx.applicationContext
        if (!Features.syncEnabled || !usesCloud()) return
        // 关了自动同步就只在手动时才动
        if (!PreferenceManager.getDefaultSharedPreferences(app).getBoolean(SyncPlan.PREF_AUTO, true)) return
        scheduleLight(app, LIGHT_PULL_DELAY_MS, "pull")
        if (notifyJob?.isActive == true) return
        // 上限：手机时间往回调过时不至于等上几天
        val wait = (lastNotifySyncMs.get() + NOTIFY_SYNC_COOLDOWN_MS - System.currentTimeMillis())
            .coerceIn(NOTIFY_SYNC_DELAY_MS, NOTIFY_SYNC_COOLDOWN_MS)
        notifyJob = FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.IO) {
            delay(wait)
            if (!Features.syncEnabled || !networkOk(app)) return@launch
            if (!autoSyncRunning.compareAndSet(false, true)) return@launch
            lastNotifySyncMs.set(System.currentTimeMillis())
            try {
                cloudSync(app, quiet = true)
                PreferenceManager.getDefaultSharedPreferences(app).edit()
                    .putLong("ifb_webdav_last", System.currentTimeMillis()).apply()
            } catch (e: Exception) {
                Timber.w(e, "cloud sync after notify failed")
            } finally {
                autoSyncRunning.set(false)
            }
        }
    }

    private fun writeAtomically(dir: File, name: String, bytes: ByteArray) {
        val target = File(dir, name)
        val tmp = File(dir, "$name.tmp")
        tmp.writeBytes(bytes)
        if (target.exists() && !target.canWrite()) target.delete()
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    /**
     * 词库快照、触摸习惯、个人设置的完整同步，WebDAV 与 Cloudflare 共用。调用前先 rimeSync() 导出本机快照。
     * 云端布局：<base>/<installation_id>/<name>.userdb.txt、<base>/_touch_model/、<base>/_settings/…
     */
    private suspend fun syncWith(
        ctx: Context,
        store: SettingsSync.RemoteStore,
        base: String,
        id: String,
        settingsState: File,
        touch: Boolean = true,
        importedDicts: Boolean = true
    ): Result {
        val cloud = store as? CloudStore
        store.mkcol(base)
        store.mkcol("$base/$id")
        // download other devices (skip internal metadata folders like _pc_profile / _touch_model)
        var down = 0
        val devices = store.list(base)
            .filter { it.endsWith("/") }
            .map { it.trimEnd('/') }
            .filter { it != id && !it.startsWith("_") && !it.startsWith(".") }
        devices.forEach { dev ->
            store.list("$base/$dev").filter { it.endsWith(".userdb.txt") }.forEach { name ->
                val dirDev = File(rimeDir(ctx), "sync/$dev")
                val local = File(dirDev, name)
                val remoteSha = cloud?.entry("$base/$dev/$name")?.sha256
                if (remoteSha != null && local.isFile && CloudStore.sha256Hex(local.readBytes()) == remoteSha) return@forEach
                store.getWithMeta("$base/$dev/$name")?.bytes?.takeIf { it.isNotEmpty() }?.let { bytes ->
                    dirDev.mkdirs()
                    writeAtomically(dirDev, name, bytes)
                    if (store is MoveSettings.MemStore) MoveSettings.prepareDict(rimeDir(ctx), name)
                    down++
                }
            }
        }
        // merge what was downloaded
        if (down > 0) rimeSync()

        // upload this device's snapshot after merging, so others get the merged words this round（Cloudflare 上内容没变就不传）
        val mine = File(rimeDir(ctx), "sync/$id")
            .listFiles { f -> f.isFile && f.name.endsWith(".userdb.txt") && f.canRead() && f.length() > 0L }
            ?: emptyArray()
        var up = 0
        mine.forEach {
            val bytes = it.readBytes()
            val path = "$base/$id/${it.name}"
            if (cloud?.entry(path)?.sha256 == CloudStore.sha256Hex(bytes)) return@forEach
            store.put(path, bytes)
            up++
        }

        // sync TypoCorrector touch model (_touch_model/touch_model.json)
        var touchSynced = false
        if (touch) runCatching {
            store.mkcol("$base/$TOUCH_MODEL_DIR")
            val touchPath = "$base/$TOUCH_MODEL_DIR/$TOUCH_MODEL_FILE"
            val remoteBytes = store.getWithMeta(touchPath)?.bytes
            if (remoteBytes != null && remoteBytes.isNotEmpty()) {
                val remoteStr = remoteBytes.toString(Charsets.UTF_8)
                val (outcome, toPush) = TypoCorrector.mergeFromSyncJson(ctx, remoteStr)
                if (toPush != null) {
                    store.put(touchPath, toPush.toByteArray(Charsets.UTF_8))
                    TypoCorrector.parsePayload(toPush)?.updatedAt?.let {
                        TypoCorrector.markRemoteSynced(ctx, it)
                    }
                    touchSynced = true
                } else if (outcome == TypoCorrector.SyncMergeOutcome.UPDATED_LOCAL) {
                    touchSynced = true
                }
            } else if (TypoCorrector.snapshot(ctx).samples > 0) {
                val json = TypoCorrector.exportSyncJson(ctx)
                store.put(touchPath, json.toByteArray(Charsets.UTF_8))
                TypoCorrector.parsePayload(json)?.updatedAt?.let {
                    TypoCorrector.markRemoteSynced(ctx, it)
                }
                touchSynced = true
            }
        }.onFailure { Timber.w(it, "touch model sync failed") }

        val samplesNow = TypoCorrector.snapshot(ctx).samples

        // sync personal Rime settings & shared custom phrases (_settings/android/ & _settings/shared/)
        val settingsOutcome = SettingsSync.syncAll(
            rimeDir = rimeDir(ctx),
            stateFile = settingsState,
            store = store,
            baseDir = base,
            deviceId = id
        )
        // 别的设备同步来的方案补丁可能没挂自学习过滤器：补上再部署
        val learnPatched = RimeSchemas.autoPatch(ctx) &&
            Bootstrap.ensureLearnFilter(rimeDir(ctx)) or PrivateMode.hookSchemas(rimeDir(ctx), RimeSchemas.enabled(ctx))
        if (settingsOutcome.downloaded > 0 || learnPatched) {
            runCatching {
                val prefer = PreferenceManager.getDefaultSharedPreferences(ctx)
                    .getBoolean(RimeFuzzy.PREF_PREFER_ORIGINAL, RimeFuzzy.DEFAULT_PREFER_ORIGINAL)
                RimeFuzzy.syncPreferOriginalFlag(rimeDir(ctx), RimeSchemas.enabled(ctx), prefer)
            }.onFailure { Timber.w(it, "sync fuzzy prefer original flag after cloud sync failed") }
            rimeDeploy()
        }

        // 手动导入拼音词库云同步（默认关闭；独立命名空间 _imported_dicts，仅开启时参与主同步）
        var importedUp = 0
        var importedDown = 0
        var importedDel = 0
        var importedSkip = 0
        var importedWarn: String? = null
        if (importedDicts && ImportedDictSync.isEnabled(ctx)) {
            val outcome = runCatching {
                ImportedDictSync.sync(
                    dictDir = PinyinDictManager.userDictDir,
                    stateFile = importedDictStateFile(settingsState),
                    backupDir = importedDictBackupDir(settingsState),
                    store = store,
                    baseDir = base,
                    deviceId = id
                )
            }
            outcome.onSuccess { res ->
                importedUp = res.uploaded
                importedDown = res.downloaded
                importedDel = res.deleted
                importedSkip = res.skipped
                importedWarn = res.warningSummary()
                if (res.needsEngineReload) {
                    reloadImportedDicts(ctx)
                }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                Timber.w(e, "imported dict sync failed")
                importedWarn = e.message ?: "导入词库同步失败"
            }
        }

        return Result(
            uploaded = up,
            downloaded = down,
            devices = devices,
            touchSynced = touchSynced,
            touchSamples = samplesNow,
            settingsUploaded = settingsOutcome.uploaded,
            settingsDownloaded = settingsOutcome.downloaded,
            completionsSynced = settingsOutcome.changedFiles.any { it in LIGHT_FILES },
            importedDictsUploaded = importedUp,
            importedDictsDownloaded = importedDown,
            importedDictsDeleted = importedDel,
            importedDictsSkipped = importedSkip,
            importedDictsWarning = importedWarn
        )
    }

    /** 到了自动同步的时间就在后台静默执行（弹键盘、打开设置、亮屏时检查） */
    fun maybeAutoSync(ctx: Context) {
        val app = ctx.applicationContext
        val sp = PreferenceManager.getDefaultSharedPreferences(app)
        if (!Features.syncEnabled || !sp.getBoolean("ifb_auto_sync_daily", true) || PrivateMode.active) return
        maybeLightPull(app, sp)

        val now = System.currentTimeMillis()
        val lastOk = sp.getLong("ifb_webdav_last", 0L)
        if (!SyncPlan.autoDue(now, lastOk)) return
        if (now - lastAutoAttemptMs.get() < AUTO_SYNC_RETRY_COOLDOWN_MS) return
        // 先用纯内存 SharedPreferences 字段快速过滤，避免在主线程触发 Keystore 解密或网络查询
        if (!anyFilled(sp)) return
        if (!autoSyncRunning.compareAndSet(false, true)) return

        FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.IO) {
            try {
                if (!configured(app)) return@launch
                if (!networkOk(app)) return@launch
                lastAutoAttemptMs.set(System.currentTimeMillis())
                syncNow(app)
                sp.edit().putLong("ifb_webdav_last", System.currentTimeMillis()).apply()
            } catch (e: Exception) {
                Timber.w(e, "auto sync failed")
            } finally {
                autoSyncRunning.set(false)
            }
        }
    }

    /** 自动同步能不能用现在的网络；选了「只在 Wi-Fi 下」时，按流量计费的网络不用 */
    private fun networkOk(ctx: Context): Boolean = hasNetworkConnection(ctx) && (!SyncPlan.wifiOnly() || runCatching {
        ctx.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == false
    }.getOrDefault(true))

    private fun hasNetworkConnection(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching true
        val net = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

    data class Release(val version: String, val notes: String, val url: String, val apkUrl: String?)

    /** 从 GitHub Releases 列表 JSON 中选出包含 `.apk` 资产的最高正式版本（跳过纯桌面端 `.exe` 发版） */
    internal fun parseLatestAndroidRelease(jsonArrayStr: String, currentVersion: String): Release? {
        val arr = Json.parseToJsonElement(jsonArrayStr) as? JsonArray ?: return null
        val curClean = currentVersion.removePrefix("v")
        var best: Release? = null
        for (el in arr) {
            val j = el as? JsonObject ?: continue
            val draft = (j["draft"] as? JsonPrimitive)?.booleanOrNull == true
            val pre = (j["prerelease"] as? JsonPrimitive)?.booleanOrNull == true
            if (draft || pre) continue

            val assets = j["assets"] as? JsonArray ?: continue
            var apkUrl: String? = null
            for (assetEl in assets) {
                val a = assetEl as? JsonObject ?: continue
                val name = (a["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = (a["browser_download_url"] as? JsonPrimitive)?.contentOrNull
                    break
                }
            }
            // 没有 APK 安装包的 Release（例如仅发布 Windows 安装包）对手机端不可见
            if (apkUrl.isNullOrBlank()) continue

            val tag = (j["tag_name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("v") ?: continue
            if (compare(tag, curClean) <= 0) continue
            if (best == null || compare(tag, best.version) > 0) {
                best = Release(
                    version = tag,
                    notes = (j["body"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    url = (j["html_url"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    apkUrl = apkUrl
                )
            }
        }
        return best
    }

    /** newer Android release (.apk) on GitHub, or null when up to date */
    suspend fun checkUpdate(): Release? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases?per_page=10")
            .header("User-Agent", "Ifboard-Android/${BuildConfig.VERSION_NAME}")
            .header("Accept", "application/vnd.github+json")
            .build()
        executePatient(http, req).use { resp ->
            if (resp.code == 404) return@withContext null
            if (resp.code == 403 || resp.code == 429) error("GitHub API 访问受限（${resp.code}），请稍后再试")
            if (!resp.isSuccessful) error("GitHub 访问失败（${resp.code}）")
            parseLatestAndroidRelease(resp.body!!.string(), BuildConfig.VERSION_NAME)
        }
    }

    private fun compare(a: String, b: String): Int {
        val pa = a.split('.', '-').mapNotNull { it.toIntOrNull() }
        val pb = b.split('.', '-').mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = (pa.getOrElse(i) { 0 }).compareTo(pb.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }
}
