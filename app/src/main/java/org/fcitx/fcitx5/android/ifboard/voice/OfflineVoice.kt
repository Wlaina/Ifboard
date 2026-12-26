/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 离线语音输入（中文 + 英文），引擎是 k2-fsa/sherpa-onnx（Apache-2.0）。
 * 边说边出字用流式模型；停顿或说完时，整句交给 [VoiceRefiner] 再听一遍改准。模型见 [VoiceModel]。
 */
package org.fcitx.fcitx5.android.ifboard.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import org.fcitx.fcitx5.android.ifboard.translate.OfflineTranslate
import timber.log.Timber
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.log10
import kotlin.math.sqrt

/** 上次用离线语音的时间是否在 [window] 毫秒以内（手机时间被往回调过时当作没用过） */
internal fun voiceUsedRecently(last: Long, now: Long, window: Long) = last > 0 && now - last in 0..window


/**
 * 离线流式识别：麦克风 16 kHz 单声道 → sherpa-onnx，边说边出字，停顿处断句。
 * 识别器加载一次（约 1 秒）后常驻，键盘停用语音 3 分钟后释放内存。
 */
object OfflineAsr {
    interface Listener {
        fun onReady()
        fun onPartial(text: String)
        /** 说完一句，[draft] 是边听边出的字。这时已经接着听下一句了，改准后的字随后由 [onFinal] 给出 */
        fun onSentence(draft: String)
        /** 改准好的一句，先后顺序和 [onSentence] 一样，一句对一句 */
        fun onFinal(text: String)
        /** 0..10，与系统识别服务的 rmsdB 范围大致一致 */
        fun onLevel(level: Float)
        fun onError(message: String)
        /** [finish] 之后，录下的话都认出来了，只差改准 */
        fun onDrafted() {}
        /** [finish] 之后最后一句也处理完了 */
        fun onFinished() {}
    }

    internal const val SAMPLE_RATE = 16000
    /** 键盘收起后多久释放模型内存（约 200 MB） */
    private const val RELEASE_DELAY_MS = 5 * 60_000L
    private const val PRECISE_RELEASE_DELAY_MS = 60_000L
    private const val PREF_LAST_USED = "ifb_offline_voice_last"

    /**
     * 刚用过语音才预先加载模型：模型占约 200 MB 内存，加载一次要 5 秒左右处理器时间。
     * 没预先加载也不耽误开口，声音会先录着；所以只顾及正在断断续续说话的人
     */
    private const val PRELOAD_WITHIN_MS = 20 * 60_000L

    /** 模型加载、改正上一句期间先录下来的声音最多留多久（100 毫秒一段） */
    private const val MAX_BACKLOG = 300

    /** 收尾时补一小段静音，流式模型才会把最后一两个字吐出来 */
    private const val TAIL_SAMPLES = SAMPLE_RATE * 3 / 5

    @Volatile
    private var preloading = false

    @Volatile
    private var lastUsed = -1L

    private val releaseToken = AtomicInteger(0)

    private val bgExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ifb-offline-asr-bg").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    /** 趁停顿提前改准，见 [EarlyPass] */
    private val earlyExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "ifb-offline-asr-early").apply { isDaemon = true } }

    /** 整句改准放在这里做，不耽误接着听后面的话 */
    private val refineExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "ifb-offline-asr-refine").apply { isDaemon = true } }

    private fun usedRecently(ctx: Context): Boolean {
        if (lastUsed < 0) {
            lastUsed = PreferenceManager.getDefaultSharedPreferences(ctx).getLong(PREF_LAST_USED, 0L)
        }
        return voiceUsedRecently(lastUsed, System.currentTimeMillis(), PRELOAD_WITHIN_MS)
    }

    private fun markUsedOfflineVoice(ctx: Context) {
        lastUsed = System.currentTimeMillis()
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putLong(PREF_LAST_USED, lastUsed).apply()
    }

    /**
     * 弹出键盘时在后台预先加载模型（首次约 5 秒），按麦克风时就能立即开始听。
     * 只在二十分钟内用过离线语音、已下载且开启离线语音时加载（没预先加载也能马上开始说，见 [loop]），且所有文件探测均在后台线程完成。
     */
    fun preload(ctx: Context) {
        main.removeCallbacks(releaseRunnable)
        releaseToken.incrementAndGet()
        if (recognizer != null || preloading) return
        if (OfflineVoiceModel.installedCachedOrNull() == false) return
        if (!usedRecently(ctx) || !OfflineVoiceModel.enabled(ctx)) return
        preloading = true
        val app = ctx.applicationContext
        bgExecutor.execute {
            try {
                if (!OfflineVoiceModel.usable(app)) return@execute
                load(app)
            } catch (e: Throwable) {
                Timber.w(e, "offline asr preload failed")
            } finally {
                preloading = false
            }
        }
    }

    /** 键盘收起：一段时间不用就释放模型 */
    fun onKeyboardHidden() {
        main.removeCallbacks(releaseRunnable)
        if (recognizer == null && !preloading) return
        main.postDelayed(releaseRunnable, RELEASE_DELAY_MS)
    }

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    @Volatile
    private var recognizer: OnlineRecognizer? = null
    @Volatile
    private var generation = 0

    /** 等于 [generation] 时：不再录音，把已经录下的说完 */
    @Volatile
    private var finishing = -1
    @Volatile
    private var worker: Thread? = null
    /** 精准模型更占内存，停下一分钟就先放掉它，再用时边说边加载 */
    private val releasePreciseRunnable = Runnable {
        if (worker == null) bgExecutor.execute { if (worker == null) VoiceRefiner.release() }
    }

    /** 系统内存紧张：没在说话就全放掉 */
    fun onLowMemory() {
        if (recognizer != null && worker == null) releaseAsync()
    }

    private val releaseRunnable = Runnable {
        if (worker == null) releaseAsync(force = false)
    }

    val running get() = worker != null

    private val spaceAroundCjkPunct = Regex("\\s*([，。！？、；：“”‘’（）《》])\\s*")
    private val spaceBetweenCjk = Regex("(?<=[\\u3400-\\u9fff])\\s+(?=[\\u3400-\\u9fff])")

    private val multiSpace = Regex(" {2,}")

    /**
     * 去掉中文标点前后、汉字之间多余的空格（模型输出常带空格），
     * 再把中文逗号、句号换成英文标点加一个空格（「, 」「. 」）。
     */
    fun tidy(text: String): String =
        text.trim().replace(spaceAroundCjkPunct, "$1").replace(spaceBetweenCjk, "")
            .replace("，", ", ").replace("。", ". ")
            .replace(multiSpace, " ").trim()

    private fun isCjk(c: Char) = c in '\u3400'..'\u9fff'
    private fun isWordChar(c: Char) = c.isLetterOrDigit() && !isCjk(c)

    /**
     * 新一句接在已有文字后面时用的分隔：英文/数字之间补空格，汉字后面补逗号，
     * 已有标点或空白时不补。
     */
    fun separator(before: CharSequence?, next: String): String {
        val prev = before?.lastOrNull() ?: return ""
        val first = next.firstOrNull() ?: return ""
        return when {
            prev.isWhitespace() -> ""
            isWordChar(prev) && isWordChar(first) -> " "
            isCjk(prev) && !(first in "，。！？、；：,.!?;:") -> ", "
            prev in ",.!?;:" && !first.isWhitespace() -> " "
            isWordChar(prev) && isCjk(first) -> " "
            else -> ""
        }
    }

    /** 正在用（或刚用完还没退出的）录音线程。停止后它可能还在识别最后一小段，这时不能释放引擎，否则直接闪退 */
    @Volatile
    private var recording: Thread? = null

    fun start(ctx: Context, listener: Listener) {
        val prev = recording
        stop()
        main.removeCallbacks(releaseRunnable)
        releaseToken.incrementAndGet()
        markUsedOfflineVoice(ctx)
        OfflineTranslate.release()
        val gen = ++generation
        val app = ctx.applicationContext
        worker = Thread({
            // 上一段的录音线程最多再读 100 ms 就会退出；等它释放麦克风，避免新录音初始化失败
            runCatching { prev?.join(1000) }
            loop(app, gen, listener)
        }, "ifb-offline-asr").also {
            recording = it
            it.start()
        }
    }

    /** 不再录音，但把已经录下的识别完、改准，再回调 onFinal 和 onFinished */
    fun finish() {
        finishing = generation
    }

    /** 立刻停下；还没断句的内容由调用方（上屏的组合文字）处理 */
    fun stop() {
        generation++
        worker = null
        main.removeCallbacks(releaseRunnable)
        main.postDelayed(releaseRunnable, RELEASE_DELAY_MS)
        main.removeCallbacks(releasePreciseRunnable)
        main.postDelayed(releasePreciseRunnable, PRECISE_RELEASE_DELAY_MS)
    }

    internal fun releaseAsync(force: Boolean = false) {
        val token = releaseToken.get()
        bgExecutor.execute {
            if (!force && (worker != null || releaseToken.get() != token)) return@execute
            releaseLocked()
        }
    }

    fun release() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releaseAsync(force = true)
            return
        }
        releaseLocked()
    }

    private fun releaseLocked() {
        val last = recording
        if (last != null && last !== Thread.currentThread()) runCatching { last.join(3000) }
        synchronized(lock) {
            // 还没退出，或者这期间又开始说话了：留着，下次停下再放
            if (recording?.isAlive == true && recording !== Thread.currentThread()) return
            runCatching { recognizer?.release() }
            recognizer = null
            VoiceRefiner.release()
        }
    }

    private fun load(ctx: Context): OnlineRecognizer = synchronized(lock) {
        recognizer?.let { return it }
        val f = OfflineVoiceModel.files(ctx) ?: error("离线语音模型未下载")
        val t0 = System.currentTimeMillis()
        val config = OnlineRecognizerConfig().apply {
            featConfig = FeatureConfig().apply { sampleRate = SAMPLE_RATE; featureDim = 80 }
            modelConfig = OnlineModelConfig().apply {
                transducer = OnlineTransducerModelConfig().apply {
                    encoder = f.encoder.absolutePath
                    decoder = f.decoder.absolutePath
                    joiner = f.joiner.absolutePath
                }
                tokens = f.tokens.absolutePath
                numThreads = 2
                provider = "cpu"
            }
            // 断句：说过话后静音 0.8 秒即断开一句；没说话时 2.4 秒；单句最长 20 秒
            endpointConfig = EndpointConfig().apply {
                rule1 = EndpointRule(false, 2.4f, 0f)
                rule2 = EndpointRule(true, 0.8f, 0f)
                rule3 = EndpointRule(false, 0f, 20f)
            }
            enableEndpoint = true
            decodingMethod = "greedy_search"
        }
        OnlineRecognizer(null, config).also {
            recognizer = it
            Timber.i("IfboardVoiceT offline model loaded in %dms", System.currentTimeMillis() - t0)
        }
    }

    /** 录音单独一个线程：识别、联网改正再慢，也不会漏掉这期间说的话。[done] 表示不会再有新的声音 */
    internal class Recorder(private val ar: AudioRecord, private val alive: () -> Boolean, private val level: (Float) -> Unit) : Thread("ifb-offline-asr-rec") {
        val queue = LinkedBlockingDeque<FloatArray>()
        @Volatile
        var done = false
        @Volatile
        var error: String? = null

        override fun run() {
            try {
                val buf = ShortArray(SAMPLE_RATE / 10) // 100 ms
                while (alive()) {
                    val n = ar.read(buf, 0, buf.size)
                    if (n < 0) {
                        error = "录音中断（$n）"
                        break
                    }
                    if (n == 0) continue
                    val samples = FloatArray(n) { buf[it] / 32768f }
                    var sum = 0.0
                    for (v in samples) sum += v * v
                    val db = 20 * log10(sqrt(sum / n).coerceAtLeast(1e-6))
                    level(((db + 55) / 4).toFloat().coerceIn(0f, 10f))
                    if (queue.size >= MAX_BACKLOG) queue.pollFirst()
                    queue.addLast(samples)
                }
            } catch (e: Throwable) {
                Timber.w(e, "voice recorder failed")
                error = "录音出错"
            } finally {
                done = true
                runCatching { ar.stop() }
                runCatching { ar.release() }
            }
        }
    }

    /** 这一句从头到尾的声音，给整句重听用 */
    private class Utterance {
        private val parts = ArrayList<FloatArray>()
        fun add(s: FloatArray) { parts.add(s) }
        fun clear() = parts.clear()
        fun all(): FloatArray {
            val out = FloatArray(parts.sumOf { it.size })
            var p = 0
            for (s in parts) { s.copyInto(out, p); p += s.size }
            return out
        }
    }

    /**
     * 用户一停顿就先把这句重听一遍，等真的断句（静音 0.8 秒）时结果多半已经好了，不用再等。
     * 停顿之后又出了新字、或者又有声音，提前听的就作废，照旧现听。
     */
    private class EarlyPass(private val ctx: Context) {
        private var task: java.util.concurrent.Future<String?>? = null
        private var text = ""
        private var quiet = 0
        private var peak = 0f
        private var louder = false

        /** 每喂进一段声音调用一次。[now] 是流式识别到目前为止的文字 */
        fun onChunk(samples: FloatArray, now: String, changed: Boolean, audio: () -> FloatArray) {
            var sum = 0f
            for (v in samples) sum += v * v
            val rms = sqrt(sum / samples.size.coerceAtLeast(1))
            peak = maxOf(peak, rms)
            val silent = isQuiet(rms, peak)
            if (task != null && !silent) louder = true
            quiet = if (changed || !silent) 0 else quiet + 1
            if (quiet < QUIET_CHUNKS || now.isEmpty() || usable(now)) return
            // 上一次还没听完就不排队，免得越积越多
            if (task?.isDone == false || !VoiceRefiner.preciseLoaded) return
            val all = audio()
            text = now
            louder = false
            task = earlyExecutor.submit<String?> { VoiceRefiner.precise(ctx, all) }
        }

        private fun usable(now: String) = task != null && text == now && !louder
        fun take(now: String) = task?.takeIf { usable(now) }
        fun reset() {
            task = null; text = ""; quiet = 0; peak = 0f; louder = false
        }
    }

    /** 连着几段（每段 100 毫秒）没声音、也没出新字，就当作停顿 */
    private const val QUIET_CHUNKS = 2

    /** 比这一句最响的地方轻 20 分贝以上，或者本来就几乎没声音 */
    internal fun isQuiet(rms: Float, peak: Float) = rms < 0.003f || rms < peak * 0.1f

    /** 打开麦克风并开始录。被占用、没有权限时返回 null */
    @SuppressLint("MissingPermission")
    internal fun openMic(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val ar = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE / 5 * 2)
            )
        }.getOrNull() ?: return null
        if (ar.state == AudioRecord.STATE_INITIALIZED && runCatching { ar.startRecording() }.isSuccess) return ar
        runCatching { ar.release() }
        return null
    }

    private fun loop(ctx: Context, gen: Int, l: Listener) {
        fun current() = generation == gen
        fun post(block: () -> Unit) = main.post { if (current()) block() }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            post { l.onError("需要麦克风权限") }
            return
        }
        // 模型还没加载好也先开始录音：录下的声音排队，模型一就绪就补识别，用户不必等
        val loading = FutureTask { load(ctx) }
        if (recognizer != null) loading.run() else Thread(loading, "ifb-offline-asr-load").start()
        val ar = openMic() ?: run {
            post { l.onError("麦克风被占用或不可用") }
            return
        }
        val rec = Recorder(ar, { current() && finishing != gen }) { v -> post { l.onLevel(v) } }
        rec.start()
        var stream: OnlineStream? = null
        try {
            post { l.onReady() }
            val r = try {
                loading.get()
            } catch (e: Throwable) {
                val why = e.cause ?: e
                Timber.w(why, "offline asr load failed")
                post { l.onError("离线语音加载失败：${why.message}") }
                return
            }
            // 趁用户还在说第一句，把整句重听用的模型也备好
            bgExecutor.execute { runCatching { if (current()) VoiceRefiner.load(ctx) } }
            val s = r.createStream("").also { stream = it }
            val utterance = Utterance()
            val early = EarlyPass(ctx)
            var last = ""

            /** @return 有没有出新字 */
            fun feed(samples: FloatArray): Boolean {
                s.acceptWaveform(samples, SAMPLE_RATE)
                while (r.isReady(s)) r.decode(s)
                val text = tidy(r.getResult(s).text)
                if (text == last) return false
                last = text
                post { l.onPartial(text) }
                return true
            }

            /** 一句说完：交给后台改准，马上接着听下一句 */
            fun close() {
                if (last.isNotEmpty() && current()) {
                    val draft = last
                    val audio = utterance.all()
                    val ahead = early.take(draft)
                    post { l.onSentence(draft) }
                    refineExecutor.execute {
                        if (!current()) return@execute
                        val text = runCatching { VoiceRefiner.refine(ctx, audio, draft, ahead) }.getOrDefault(draft)
                        post { l.onFinal(text) }
                    }
                }
                r.reset(s)
                utterance.clear()
                early.reset()
                last = ""
            }

            while (current()) {
                // 一段一段喂：积压里可能有好几句话，每段都要看看是不是说完了一句
                val samples = rec.queue.pollFirst(120, TimeUnit.MILLISECONDS)
                if (samples == null) {
                    if (!rec.done || rec.queue.isNotEmpty()) continue
                    feed(FloatArray(TAIL_SAMPLES))
                    close()
                    val why = rec.error
                    post { l.onDrafted() }
                    refineExecutor.execute { post { if (why != null) l.onError(why) else l.onFinished() } }
                    break
                }
                utterance.add(samples)
                val changed = feed(samples)
                if (r.isEndpoint(s)) close()
                else early.onChunk(samples, last, changed) { utterance.all() }
            }
        } catch (e: Throwable) {
            Timber.w(e, "offline asr loop failed")
            post { l.onError("离线识别出错：${e.message}") }
        } finally {
            if (current()) finishing = gen // 让录音线程也停下
            runCatching { rec.join(1000) }
            runCatching { stream?.release() }
            if (worker === Thread.currentThread()) worker = null
        }
    }
}
