/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 离线翻译。引擎是 browsermt/bergamot-translator（MPL-2.0），模型来自 Mozilla（MPL-2.0），
 * 和 Firefox 自带的网页翻译是同一套。文字不离开手机。
 */
package org.fcitx.fcitx5.android.ifboard.translate

import android.content.Context
import android.os.Build
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ifboard.IfboardHttp
import org.fcitx.fcitx5.android.ifboard.ModelDownload
import org.json.JSONObject
import timber.log.Timber
import java.io.File

/** JNI：见 ifboard/offline-translate/jni.cpp */
internal object OfflineTranslator {
    /** 库里用到 Android 9 才有的系统函数；没把库编进来的版本也算不支持 */
    val supported: Boolean by lazy {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && runCatching { System.loadLibrary("ifbmt") }
            .onFailure { Timber.w(it, "offline translator not available") }.isSuccess
    }

    @JvmStatic external fun nativeLoad(yaml: ByteArray): Long
    @JvmStatic external fun nativeTranslate(handle: Long, text: ByteArray): ByteArray
    @JvmStatic external fun nativeRelease(handle: Long)
}

object OfflineTranslate {
    sealed class State {
        data object Waiting : State()
        data class Downloading(val done: Long, val total: Long) : State()
        data class Failed(val message: String) : State()
    }

    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())

    /** 正在下载、排队或失败的语言包；装好和没装的不在里面 */
    val states: StateFlow<Map<String, State>> = _states
    private val jobs = HashMap<String, Job>()
    private val downloadLock = Mutex()

    private fun root(ctx: Context) = File(ctx.filesDir, "offline_translate")
    private fun dir(ctx: Context, d: Direction) = File(root(ctx), d.id)
    private fun file(ctx: Context, d: Direction, f: ModelFile) = File(dir(ctx, d), fileName(f.type))

    /** 引擎按扩展名认文件：词表必须是 .spm，模型和对照表是 .bin */
    internal fun fileName(type: String) = if (type.endsWith("vocab")) "$type.spm" else "$type.bin"

    private fun installed(ctx: Context, d: Direction) = d.files.all { file(ctx, d, it).let { f -> f.isFile && f.length() > 0 } }

    fun packInstalled(ctx: Context, lang: String) = OfflineModels.pack(lang).all { installed(ctx, it) }

    fun packSize(lang: String) = OfflineModels.pack(lang).sumOf { it.size }

    /** 需要经过哪几步；缺包时返回 null */
    fun route(ctx: Context, from: String, to: String): List<Direction>? {
        val steps = if (from == "en" || to == "en") listOf(OfflineModels.find(from, to))
        else listOf(OfflineModels.find(from, "en"), OfflineModels.find("en", to))
        return steps.map { it?.takeIf { d -> installed(ctx, d) } ?: return null }
    }

    /** 这两种语言互译还缺哪些语言包 */
    fun missing(ctx: Context, from: String, to: String) =
        listOf(from, to).filter { it != "en" && !packInstalled(ctx, it) }

    fun download(ctx: Context, lang: String) {
        val app = ctx.applicationContext
        if (jobs[lang]?.isActive == true) return
        _states.update { it + (lang to State.Waiting) }
        jobs[lang] = FcitxApplication.getInstance().coroutineScope.launch {
            try {
                // 一次下一个，免得几个包抢网速、都下不完
                downloadLock.withLock { downloadPack(app, lang) }
                _states.update { it - lang }
                Toast.makeText(app, "${TranslateLangs.name(lang)}离线翻译已就绪", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                _states.update { it - lang }
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "offline translate pack $lang failed")
                _states.update { it + (lang to State.Failed(e.message ?: "未知错误")) }
            }
        }
    }

    fun cancel(lang: String) {
        jobs.remove(lang)?.cancel()
        _states.update { it - lang }
    }

    fun delete(ctx: Context, lang: String) {
        val app = ctx.applicationContext
        jobs.remove(lang)?.cancel()
        _states.update { it - lang }
        // 先改名再删：界面马上就能看到已删除，正在用的引擎也不会读到一半
        val gone = OfflineModels.pack(lang).mapNotNull { d ->
            val from = dir(app, d)
            File(root(app), "${d.id}.del${System.nanoTime()}").takeIf { from.renameTo(it) }
        }
        FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.IO) {
            engineLock.withLock { releaseLocked() }
            gone.forEach { it.deleteRecursively() }
        }
    }

    private suspend fun downloadPack(ctx: Context, lang: String) {
        val pack = OfflineModels.pack(lang)
        val total = pack.sumOf { it.size }
        var before = 0L
        for (d in pack) for (f in d.files) {
            val target = file(ctx, d, f)
            val base = before
            if (!target.isFile) {
                val report = { n: Long -> _states.update { it + (lang to State.Downloading(base + n, total)) } }
                try {
                    ModelDownload.fetch(f.url, target, f.size, f.sha256, report)
                } catch (e: ModelDownload.NotFound) {
                    // Mozilla 出了新版、旧文件下架：按官方清单换成最新的
                    File(target.path + ".part").delete()
                    val n = latest(d, f.type) ?: throw e
                    ModelDownload.fetch(n.first, target, n.second, n.third, report)
                }
            }
            before += f.size
        }
    }

    private var catalog: JSONObject? = null

    /** 官方清单里最新的正式版：地址、大小、SHA-256 */
    private suspend fun latest(d: Direction, type: String): Triple<String, Long, String>? = withContext(Dispatchers.IO) {
        val json = catalog ?: IfboardHttp.download.newCall(
            Request.Builder()
                .url("https://firefox.settings.services.mozilla.com/v1/buckets/main/collections/translations-models/records?_limit=2000")
                .build()
        ).execute().use { JSONObject(it.body?.string().orEmpty()) }.also { catalog = it }
        fun code(c: String) = when (c) { "zh" -> "zh-Hans"; "zh-TW" -> "zh-Hant"; "no" -> "nb"; else -> c }
        val arr = json.getJSONArray("data")
        (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter {
                it.optString("fromLang") == code(d.from) && it.optString("toLang") == code(d.to) &&
                    it.optString("fileType") == type && it.optString("version").matches(Regex("[12]\\.\\d+"))
            }
            .maxByOrNull { it.optString("version").toDouble() }
            ?.getJSONObject("attachment")
            ?.let {
                Triple(
                    "https://firefox-settings-attachments.cdn.mozilla.net/" + it.getString("location"),
                    it.getLong("size"), it.getString("hash")
                )
            }
    }

    // ---------------------------------------------------------------- 翻译

    private val engineLock = Mutex()
    private val engines = LinkedHashMap<String, Long>()
    private var idleJob: Job? = null

    /** 当前是否正在执行离线翻译 */
    val isTranslating: Boolean get() = engineLock.isLocked

    /** 指定语言包是否正在排队或下载 */
    fun isDownloading(lang: String): Boolean =
        _states.value[lang].let { it is State.Waiting || it is State.Downloading }

    /** 是否有任意离线翻译语言包正在排队或下载 */
    val hasActiveDownloads: Boolean
        get() = _states.value.values.any { it is State.Waiting || it is State.Downloading }

    /** 停用多久后放掉引擎：用着时占两百多 MB 内存，重新加载只要 0.2 秒 */
    private const val IDLE_MS = 45_000L

    private fun config(ctx: Context, d: Direction): String {
        fun path(type: String) = d.files.firstOrNull { it.type == type }?.let { file(ctx, d, it).absolutePath }
        val src = path("srcvocab") ?: path("vocab")
        val trg = path("trgvocab") ?: path("vocab")
        return """
            models: [${path("model")}]
            vocabs: [$src, $trg]
            shortlist: [${path("lex")}, false]
            beam-size: 1
            normalize: 1.0
            word-penalty: 0
            max-length-break: 128
            mini-batch-words: 1024
            workspace: 32
            max-length-factor: 2.0
            skip-cost: true
            cpu-threads: 0
            quiet: true
            quiet-translation: true
            gemm-precision: int8shiftAlphaAll
            alignment: soft
        """.trimIndent()
    }

    private fun engine(ctx: Context, d: Direction): Long {
        engines.remove(d.id)?.let { engines[d.id] = it; return it }
        // 最多留两个（经英语中转时正好用到两个）
        while (engines.size >= 2) engines.entries.first().let { OfflineTranslator.nativeRelease(it.value); engines.remove(it.key) }
        return OfflineTranslator.nativeLoad(config(ctx, d).toByteArray()).also { engines[d.id] = it }
    }

    private fun releaseLocked() {
        engines.values.forEach { OfflineTranslator.nativeRelease(it) }
        engines.clear()
    }

    /** 语音要用内存或系统内存紧张时，马上放掉引擎（正在翻译就等它翻完） */
    fun release() {
        if (engines.isEmpty()) return
        idleJob?.cancel()
        idleJob = FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.Default) {
            engineLock.withLock { releaseLocked() }
        }
    }

    suspend fun translate(ctx: Context, text: String, steps: List<Direction>): String {
        val app = ctx.applicationContext
        return withContext(Dispatchers.Default) {
            engineLock.withLock {
                idleJob?.cancel()
                try {
                    var t = text
                    for (d in steps) {
                        val h = engine(app, d)
                        // 按行翻译，换行原样保留
                        t = t.split('\n').joinToString("\n") { line ->
                            if (line.isBlank()) line
                            else String(OfflineTranslator.nativeTranslate(h, line.trim().toByteArray()), Charsets.UTF_8)
                        }
                    }
                    if (steps.last().to.startsWith("zh")) chinesePunctuation(t) else t
                } finally {
                    idleJob = FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.Default) {
                        delay(IDLE_MS)
                        engineLock.withLock { releaseLocked() }
                    }
                }
            }
        }
    }

    /** 模型译成中文时标点常是半角的，跟在汉字后面的换成全角 */
    internal fun chinesePunctuation(s: String): String {
        val map = mapOf(',' to '，', '?' to '？', '!' to '！', ':' to '：', ';' to '；')
        val out = StringBuilder(s.length)
        for (c in s) {
            val prev = out.lastOrNull()
            val full = map[c]
            if (full != null && prev != null && (prev in '\u4e00'..'\u9fff' || prev in "”）》")) out.append(full)
            else if (c == ' ' && prev != null && prev in "，？！：；。") continue
            else out.append(c)
        }
        return out.toString()
    }
}
