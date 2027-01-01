/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: the wanxiang grammar model (~400 MB) is no longer bundled in the APK.
 * It is downloaded on demand from the official release
 *   https://github.com/amzxyz/rime-wanxiang-data/releases/tag/LTS
 * and, when GitHub can't be reached (common in mainland China), from the author's own mirror on CNB,
 * the same one wanxiang's official update tool uses:
 *   https://cnb.cool/amzxyz/rime-wanxiang/-/releases/tag/model
 * Both publish a sha256 for the file, which is verified after the download either way.
 * into the Rime user dir (files/data/rime), which librime-octagram searches before the shared dir.
 * That dir survives APK upgrades, so the model is downloaded only once (or when it is updated upstream).
 *
 * There is also a small model to choose instead: qwen-zh-hans.gram (~20 MB, GPL-3.0) by LufsX,
 *   https://github.com/LufsX/rime
 * Only one of them is installed at a time and both go by the file name the schemas refer to, so
 * switching never touches the *.custom.yaml files that are synced to other devices.
 *
 * Without the file octagram just skips grammar scoring, so typing works either way.
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object GrammarModel {

    const val FILE = "wanxiang-lts-zh-hans.gram"

    enum class Kind(val label: String, val size: Long, val sizeText: String) {
        WANXIANG("万象模型", 366L * 1024 * 1024, "约 366 MB"),
        QWEN("Qwen 小模型", 21_443_628L, "约 20 MB");

        /** 「下载」「更新」接上名字，中文和英文之间空一格 */
        fun after(verb: String) = if (label[0].code < 128) "$verb $label" else verb + label

        companion object {
            /** 一个三百多兆，一个二十来兆，看大小就分得清；手动放进来的也认得 */
            fun ofSize(bytes: Long) = if (bytes < 100L * 1024 * 1024) QWEN else WANXIANG
        }
    }

    private const val QWEN_FILE = "qwen-zh-hans.gram"
    private const val QWEN_API = "https://api.github.com/repos/LufsX/rime"

    /** 第一次下载时查不到最新版（接口限流、作者挪了文件），就用这次提交里的；地址带提交号，不会变 */
    internal val QWEN_MODEL = Remote(
        url = "https://raw.githubusercontent.com/LufsX/rime/62e9db4a91b40b147cc71e089f9726d86abf50b8/qwen-zh-hans.gram",
        size = Kind.QWEN.size,
        digest = "a8f3b5ca80dd1754b103bb760b24472a022bf45bc6d2f5f3f9bd60c1726ab173",
        updated = "2026-12-13T11:21:55Z"
    )

    private const val API = "https://api.github.com/repos/amzxyz/rime-wanxiang-data/releases/tags/LTS"
    private const val CNB_WEB = "https://cnb.cool"
    private const val CNB_API = "$CNB_WEB/amzxyz/rime-wanxiang/-/releases/tags/model"
    const val SOURCE_GITHUB = "GitHub"
    const val SOURCE_CNB = "CNB 国内镜像"
    private const val MAGIC = "Rime::Grammar/"

    // SharedPreferences keys
    const val PREF_ASKED = "ifb_gram_asked"
    private const val PREF_DIGEST = "ifb_gram_digest"
    private const val PREF_UPDATED = "ifb_gram_updated"

    data class Remote(
        val url: String,
        val size: Long,
        /** 64 位是文件的 SHA-256；40 位是 git 给文件算的 SHA-1（小模型没有发布页，GitHub 只给得出这个） */
        val digest: String?,
        val updated: String,
        val source: String = SOURCE_GITHUB
    )

    sealed class State {
        data object Idle : State()
        data object Checking : State()
        data class Downloading(val done: Long, val total: Long) : State()
        data object Verifying : State()
        data class Failed(val message: String) : State()
        data object Done : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var job: Job? = null
    @Volatile
    private var deleting = false
    private var deleteJob: Job? = null

    private const val TAG = "ifb-grammar"

    private val http by lazy {
        IfboardHttp.shared.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private fun dir(ctx: Context) = File(ctx.getExternalFilesDir(null), "data/rime")
    fun file(ctx: Context) = File(dir(ctx), FILE)
    private fun part(ctx: Context) = File(dir(ctx), "$FILE.part")
    private fun prefs(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)

    fun installed(ctx: Context) = !deleting && file(ctx).let { it.isFile && it.length() > 0 }

    /** 装着哪个；没装是 null */
    fun installedKind(ctx: Context): Kind? = if (installed(ctx)) Kind.ofSize(file(ctx).length()) else null

    /** 正在下载的是哪个 */
    @Volatile
    var loading: Kind = Kind.WANXIANG
        private set

    /** upstream "updated_at" of the installed copy, e.g. "2026-11-12T07:34:33Z" */
    fun installedVersion(ctx: Context): String? = prefs(ctx).getString(PREF_UPDATED, null)

    val busy get() = job?.isActive == true

    suspend fun fetchRemote(kind: Kind): Remote = if (kind == Kind.QWEN) fetchQwen() else fetchWanxiang()

    /** 小模型只在仓库的文件列表里：查这个文件现在的摘要，下载地址用最后改它的那次提交，中途再变也不会下错 */
    private suspend fun fetchQwen(): Remote = withContext(Dispatchers.IO) {
        val f = JSONObject(githubApi("$QWEN_API/contents/$QWEN_FILE"))
        val sha = f.optString("sha")
        val size = f.optLong("size")
        val c = JSONArray(githubApi("$QWEN_API/commits?path=$QWEN_FILE&per_page=1")).optJSONObject(0)
        // 大到会被认成万象的，不是我们认识的那个文件了
        if (sha.length != 40 || size <= 0 || Kind.ofSize(size) != Kind.QWEN || c == null) error(QWEN_UNAVAILABLE)
        Remote(
            url = "https://raw.githubusercontent.com/LufsX/rime/${c.getString("sha")}/$QWEN_FILE",
            size = size,
            digest = sha,
            updated = c.getJSONObject("commit").getJSONObject("committer").getString("date")
        )
    }

    private const val QWEN_UNAVAILABLE = "暂时无法检查更新，已安装内容仍可使用"

    private fun githubApi(url: String): String {
        val req = Request.Builder()
            .url(url)
            .tag(TAG)
            .header("User-Agent", "Ifboard-Android/${BuildConfig.VERSION_NAME}")
            .header("Accept", "application/vnd.github+json")
            .build()
        IfboardSync.executeFriendly(http, req).use { resp ->
            if (resp.code == 403 || resp.code == 429) error("GitHub API 访问受限（${resp.code}），请稍后再试")
            if (!resp.isSuccessful) error(QWEN_UNAVAILABLE)
            return resp.body!!.string()
        }
    }

    /** GitHub first; if it can't be reached, the CNB mirror */
    private suspend fun fetchWanxiang(): Remote = withContext(Dispatchers.IO) {
        try {
            fetchGithub()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Timber.w(e, "GitHub release unavailable, trying the CNB mirror")
            try {
                fetchCnb()
            } catch (e2: Exception) {
                if (e2 is kotlinx.coroutines.CancellationException) throw e2
                Timber.w(e2, "CNB mirror unavailable")
                error("GitHub 与国内镜像都无法访问（${e.message}；${e2.message}）")
            }
        }
    }

    private fun fetchGithub(): Remote {
        val req = Request.Builder()
            .url(API)
            .tag(TAG)
            .header("User-Agent", "Ifboard-Android/${BuildConfig.VERSION_NAME}")
            .header("Accept", "application/vnd.github+json")
            .build()
        IfboardSync.executeFriendly(http, req).use { resp ->
            if (resp.code == 403 || resp.code == 429) error("GitHub API 访问受限（${resp.code}），请稍后再试")
            if (!resp.isSuccessful) error("无法访问 GitHub（${resp.code}）")
            val assets = JSONObject(resp.body!!.string()).getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name") == FILE) {
                    return Remote(
                        url = a.getString("browser_download_url"),
                        size = a.getLong("size"),
                        digest = a.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
                        updated = a.optString("updated_at")
                    )
                }
            }
            error("官方发布页里没有找到 $FILE")
        }
    }

    /** the CNB web API returns JSON for this Accept header; no token needed for public releases */
    private fun fetchCnb(): Remote {
        val req = Request.Builder()
            .url(CNB_API)
            .tag(TAG)
            .header("User-Agent", "Ifboard-Android/${BuildConfig.VERSION_NAME}")
            .header("Accept", "application/vnd.cnb.web+json")
            .build()
        IfboardSync.executeFriendly(http, req).use { resp ->
            if (!resp.isSuccessful) error("无法访问国内镜像（${resp.code}）")
            val assets = JSONObject(resp.body!!.string()).getJSONObject("release").getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name") == FILE) {
                    return Remote(
                        url = CNB_WEB + a.getString("path"),
                        size = a.getLong("size_in_byte"),
                        digest = a.optString("hash_value")
                            .takeIf { a.optString("hash_algo") == "sha256" && it.length == 64 },
                        updated = a.optString("updated_at"),
                        source = SOURCE_CNB
                    )
                }
            }
            error("国内镜像里没有找到 $FILE")
        }
    }

    /** true when upstream has a different file than the installed one */
    suspend fun isNewer(ctx: Context, r: Remote): Boolean = withContext(Dispatchers.IO) {
        if (!installed(ctx)) return@withContext true
        val f = file(ctx)
        if (f.length() != r.size) return@withContext true
        val remoteSha = r.digest ?: return@withContext false
        val pp = prefs(ctx)
        val digest = pp.getString(PREF_DIGEST, null)
        if (digest == remoteSha) return@withContext false
        // 文件大小已一致（例如通过 USB 放入新版）：核对本地文件的摘要，匹配则自动对齐元数据
        val actualSha = digestOf(f, remoteSha)
        if (actualSha == remoteSha) {
            pp.edit()
                .putString(PREF_DIGEST, actualSha)
                .putString(PREF_UPDATED, r.updated)
                .apply()
            false
        } else {
            true
        }
    }

    private class FatalTransferException(message: String) : IllegalStateException(message)

    private const val MAX_TRANSFER_ATTEMPTS = 6

    private fun acquireKeepAliveLocks(ctx: Context): Pair<android.os.PowerManager.WakeLock?, android.net.wifi.WifiManager.WifiLock?> {
        val wakeLock = runCatching {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "ifboard:grammar_dl")?.apply {
                setReferenceCounted(false)
                acquire(45 * 60_000L)
            }
        }.getOrNull()
        @Suppress("DEPRECATION")
        val wifiLock = runCatching {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            wm?.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ifboard:grammar_wifi")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        return wakeLock to wifiLock
    }

    /**
     * Download (or update) in the application scope, protected by a foreground service + WakeLock/WifiLock
     * so switching apps or turning off the screen won't drop the socket.
     * An interrupted download resumes automatically via Range requests.
     */
    fun start(ctx: Context, kind: Kind) {
        if (busy) return
        loading = kind
        val app = ctx.applicationContext
        _state.value = State.Checking
        GrammarDownloadService.start(app)
        val old = job
        val mine = ++runs
        job = FcitxApplication.getInstance().coroutineScope.launch {
            // 取消后马上重来时，上一次可能还没停手：两边同时往一个文件里写会写坏
            old?.join()
            val (wakeLock, wifiLock) = acquireKeepAliveLocks(app)
            try {
                // the application scope runs on the main thread, so toasts are fine here
                runCatching { download(app, kind) }
                    .onSuccess {
                        if (!isActive) return@onSuccess
                        _state.value = State.Done
                        android.widget.Toast.makeText(app, "${kind.label}已就绪", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    .onFailure {
                        if (it is kotlinx.coroutines.CancellationException) return@onFailure
                        Timber.w(it, "grammar model download failed")
                        _state.value = State.Failed(it.message ?: it.javaClass.simpleName)
                        android.widget.Toast.makeText(app, "语法模型下载失败：${it.message}", android.widget.Toast.LENGTH_LONG).show()
                    }
            } finally {
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                runCatching { if (wifiLock?.isHeld == true) wifiLock.release() }
                if (mine == runs) {
                    GrammarDownloadService.stop(app)
                    if (!isActive) _state.value = State.Idle
                }
            }
        }
    }

    /** 第几次下载：被取消的那次收尾时，不能把新开始的这次的前台服务也停掉 */
    private var runs = 0

    fun cancel() {
        job?.cancel()
        // 正等着网络时不会理会取消，直接断开
        http.dispatcher.runningCalls().filter { it.request().tag() == TAG }.forEach { it.cancel() }
        _state.value = State.Idle
    }

    /** 供一键更新中心调用：复用前台保活服务与断点续传，并把实时进度回调给调用方直至完成或失败 */
    suspend fun updateAndAwait(
        ctx: Context,
        onProgress: (done: Long, total: Long, stage: String) -> Unit
    ) {
        if (!busy) start(ctx, installedKind(ctx) ?: Kind.WANXIANG)
        var finished = false
        try {
            state.collect { st ->
                when (st) {
                    is State.Checking -> onProgress(0L, 0L, "正在连接下载源…")
                    is State.Downloading -> onProgress(st.done, st.total, "正在下载 ${mb(st.done)} / ${mb(st.total)}")
                    is State.Verifying -> onProgress(0L, 0L, "正在校验模型完整性…")
                    is State.Done -> {
                        finished = true
                        throw DoneSignal()
                    }
                    is State.Failed -> error(st.message)
                    is State.Idle -> if (!busy && !finished) throw kotlinx.coroutines.CancellationException("下载已取消")
                }
            }
        } catch (_: DoneSignal) {
            // 下载并校验完成
        }
    }

    private class DoneSignal : RuntimeException()

    private suspend fun download(ctx: Context, kind: Kind) = withContext(Dispatchers.IO) {
        deleteJob?.join()
        _state.value = State.Checking
        val r = try {
            fetchRemote(kind)
        } catch (e: Exception) {
            // 更新查不到就算了，第一次装要装得上
            if (e is kotlinx.coroutines.CancellationException || kind != Kind.QWEN || installedKind(ctx) == Kind.QWEN) throw e
            Timber.w(e, "latest Qwen model unavailable, using the known one")
            QWEN_MODEL
        }
        try {
            transfer(ctx, r)
        } catch (e: Exception) {
            // GitHub answered the API call but its download host is unreachable or the 400 MB transfer
            // broke off (network errors arrive wrapped by executeFriendly): continue from the mirror
            if (e is kotlinx.coroutines.CancellationException || r.source != SOURCE_GITHUB || kind == Kind.QWEN) throw e
            Timber.w(e, "GitHub download failed, switching to the CNB mirror")
            _state.value = State.Checking
            val mirror = runCatching { fetchCnb() }.getOrElse { throw e }
            transfer(ctx, mirror)
        }
    }

    private suspend fun transfer(ctx: Context, r: Remote) = withContext(Dispatchers.IO) {
        val dir = dir(ctx).apply { mkdirs() }
        val part = part(ctx)
        val pp = prefs(ctx)
        // a partial file from another upstream version can't be resumed
        val partKey = "ifb_gram_part_digest"
        if (part.exists() && pp.getString(partKey, null) != (r.digest ?: r.updated)) part.delete()
        pp.edit().putString(partKey, r.digest ?: r.updated).apply()
        if (part.length() > r.size) part.delete()

        val need = r.size - part.length() + 16L * 1024 * 1024
        if (dir.usableSpace < need) throw FatalTransferException("手机剩余空间不足，需要约 ${need / 1024 / 1024} MB")

        var attempt = 0
        var lastError: Throwable? = null
        while (attempt < MAX_TRANSFER_ATTEMPTS && isActive) {
            attempt++
            var done = part.length()
            _state.value = State.Downloading(done, r.size)
            if (done >= r.size) break
            try {
                val req = Request.Builder().url(r.url).tag(TAG).apply { if (done > 0) header("Range", "bytes=$done-") }.build()
                IfboardSync.executeFriendly(http, req).use { resp ->
                    if (resp.code == 416 && part.length() >= r.size) {
                        return@use
                    }
                    if (!resp.isSuccessful) {
                        val msg = "下载失败（${resp.code}）"
                        if (resp.code in 400..499 && resp.code != 408 && resp.code != 429) {
                            throw FatalTransferException(msg)
                        }
                        error(msg)
                    }
                    // server ignored Range: start over
                    val append = done > 0 && resp.code == 206
                    if (!append) done = 0
                    val body = resp.body ?: error("下载失败：没有内容")
                    FileOutputStream(part, append).use { out ->
                        val buf = ByteArray(256 * 1024)
                        val input = body.byteStream()
                        var lastUi = 0L
                        var lastFlush = 0L
                        while (isActive) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (done - lastFlush >= 2 * 1024 * 1024) {
                                out.flush()
                                lastFlush = done
                            }
                            if (done - lastUi >= 1024 * 1024) {
                                lastUi = done
                                _state.value = State.Downloading(done, r.size)
                            }
                        }
                        out.flush()
                    }
                }
                if (part.length() >= r.size || !isActive) break
                error("连接提前断开，准备自动续传")
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException || e is FatalTransferException) throw e
                lastError = e
                Timber.w(e, "grammar transfer attempt $attempt/$MAX_TRANSFER_ATTEMPTS failed at ${part.length()}/${r.size}")
                if (attempt >= MAX_TRANSFER_ATTEMPTS) break
                kotlinx.coroutines.delay(1500L * attempt)
            }
        }
        if (!isActive) return@withContext
        if (part.length() != r.size) {
            val detail = lastError?.message?.let { "（$it）" }.orEmpty()
            error("下载不完整$detail，请重试（已保留 ${mb(part.length())} 断点进度）")
        }

        _state.value = State.Verifying
        if (!part.inputStream().use { s -> ByteArray(MAGIC.length).also { s.read(it) } }.decodeToString().startsWith(MAGIC)) {
            part.delete(); throw FatalTransferException("文件格式不对，已删除")
        }
        val sha = digestOf(part, r.digest)
        if (r.digest != null && sha != r.digest) {
            part.delete(); throw FatalTransferException("校验失败（文件摘要不一致），已删除，请重试")
        }
        // rename(2) replaces the old file atomically; a running Rime keeps its mapping of the old one
        val target = file(ctx)
        if (!part.renameTo(target)) {
            target.delete()
            if (!part.renameTo(target)) error("无法保存模型文件")
        }
        pp.edit()
            .putString(PREF_DIGEST, sha)
            .putString(PREF_UPDATED, r.updated)
            .remove(partKey)
            .apply()
        ContextSuggest.apply(ctx)
        // reload Rime so the new model is picked up now
        runCatching { FcitxDaemon.restartFcitx() }.onFailure { Timber.w(it, "restart fcitx failed") }
    }

    fun delete(ctx: Context) {
        if (busy) cancel()
        deleting = true
        val app = ctx.applicationContext
        prefs(app).edit().remove(PREF_DIGEST).remove(PREF_UPDATED).apply()
        _state.value = State.Idle
        deleteJob = FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.IO) {
            try {
                file(app).delete()
                part(app).delete()
                ContextSuggest.apply(app)
                runCatching { FcitxDaemon.restartFcitx() }
            } finally {
                deleting = false
            }
        }
    }

    /** 按 [like] 的长度选算法：40 位是 git 的文件摘要，其余是 SHA-256 */
    internal fun digestOf(f: File, like: String?): String {
        val git = like?.length == 40
        val md = MessageDigest.getInstance(if (git) "SHA-1" else "SHA-256")
        if (git) md.update("blob ${f.length()}\u0000".toByteArray())
        f.inputStream().use { s ->
            val buf = ByteArray(1024 * 1024)
            while (true) {
                val n = s.read(buf); if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun mb(bytes: Long) = "%.0f MB".format(bytes / 1024.0 / 1024.0)
}
