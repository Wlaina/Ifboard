/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 说完一句后把它改准。按用户的设置依次试：云端识别 → 手机上的精准模型 → 边听边出的原文；
 * 最后可以再让 AI 通一遍文字。哪一步失败都退回上一步的结果，不会丢字。
 */
package org.fcitx.fcitx5.android.ifboard.voice

import android.content.Context
import androidx.preference.PreferenceManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import org.fcitx.fcitx5.android.ifboard.ai.AiEndpoint
import timber.log.Timber

/** 说完一句后 AI 做什么 */
enum class VoiceAi(val key: String, val title: String, val summary: String) {
    Off("off", "不用 AI", "只在手机上识别，不联网"),
    Fix("fix", "用 AI 改文字", "手机识别完，把文字发给你设的 AI，改错字、补标点"),
    Cloud("cloud", "用 AI 听录音", "把这句录音发给你设的接口识别，需要那家支持语音识别");

    companion object {
        const val PREF = "ifb_voice_ai"
        const val PREF_MODEL = "ifb_voice_ai_model"
        fun of(ctx: Context): VoiceAi {
            val v = PreferenceManager.getDefaultSharedPreferences(ctx).getString(PREF, null)
            return entries.firstOrNull { it.key == v } ?: Off
        }
        fun model(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx).getString(PREF_MODEL, "").orEmpty()

        /** 常见服务的语音识别模型，只用来预先填好，用户可以改 */
        fun suggestedModel(url: String) = when {
            "siliconflow" in url -> "FunAudioLLM/SenseVoiceSmall"
            "groq.com" in url -> "whisper-large-v3-turbo"
            "api.openai.com" in url -> "gpt-4o-mini-transcribe"
            else -> ""
        }

        /** 设置选了、需要的接口也填好了 */
        fun active(ctx: Context): VoiceAi = when (of(ctx)) {
            Fix -> if (AiEndpoint.ready(ctx)) Fix else Off
            Cloud -> if (AiEndpoint.url(ctx).isNotEmpty() && model(ctx).isNotEmpty()) Cloud else Off
            Off -> Off
        }
    }
}

internal object VoiceRefiner {
    const val PREF_PRECISE = "ifb_voice_precise"
    private const val HOTWORD_SCORE = 1.5f

    /** 精准模型用着时占约 400 MB 内存。手机剩得不多就不加载，免得系统把别的应用或键盘清掉 */
    private const val MIN_FREE_BYTES = 1_200L * 1024 * 1024

    private fun roomy(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return true
        val info = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return !info.lowMemory && info.availMem - info.threshold > MIN_FREE_BYTES
    }

    /** AI 接口连不上时先歇一会儿，免得每句话都白等 */
    private const val AI_PAUSE_MS = 60_000L
    @Volatile
    private var aiRetryAt = 0L

    private val lock = Any()

    @Volatile
    private var recognizer: OfflineRecognizer? = null

    fun preciseEnabled(ctx: Context) =
        PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_PRECISE, true) && PreciseVoiceModel.installed(ctx)

    /** 说完一句后真的会再听一遍：装了模型、开着，内存也够 */
    private fun preciseReady(ctx: Context) = preciseEnabled(ctx) && (recognizer != null || roomy(ctx))

    val preciseLoaded get() = recognizer != null

    private fun activeAi(ctx: Context) = if (System.currentTimeMillis() < aiRetryAt) VoiceAi.Off else VoiceAi.active(ctx)

    /** 说完一句后还有没有事要做。没装精准模型、也没用 AI 时就没有，不该让用户看到「正在改准」 */
    fun hasWork(ctx: Context) = preciseReady(ctx) || activeAi(ctx) != VoiceAi.Off

    /** 语音条小标签上写的方案 */
    fun plan(ctx: Context): String {
        val local = if (preciseReady(ctx)) "离线 · 精准" else "离线"
        val ai = activeAi(ctx)
        if (ai == VoiceAi.Off) return local
        val name = AiEndpoint.shortName(AiEndpoint.url(ctx))
        return if (ai == VoiceAi.Cloud) "$name 听写" else "$local + $name"
    }

    /** 写不下时的短名字：接了 AI 就只写是哪家 */
    fun planShort(ctx: Context): String =
        if (activeAi(ctx) == VoiceAi.Off) "离线" else AiEndpoint.shortName(AiEndpoint.url(ctx))

    fun load(ctx: Context) {
        if (recognizer != null || !preciseEnabled(ctx) || !roomy(ctx)) return
        synchronized(lock) {
            if (recognizer != null) return
            val f = PreciseVoiceModel.files(ctx) ?: return
            val t0 = System.currentTimeMillis()
            val words = if (PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(VoiceHotwords.PREF, true))
                VoiceHotwords.prepare(ctx, f) else null
            recognizer = OfflineRecognizer(null, OfflineRecognizerConfig().apply {
                featConfig = FeatureConfig().apply { sampleRate = OfflineAsr.SAMPLE_RATE; featureDim = 80 }
                modelConfig = OfflineModelConfig().apply {
                    transducer = OfflineTransducerModelConfig().apply {
                        encoder = f.encoder.absolutePath
                        decoder = f.decoder.absolutePath
                        joiner = f.joiner.absolutePath
                    }
                    tokens = f.tokens.absolutePath
                    modelType = "transducer"
                    numThreads = 2 // 实测 2 个和 4 个线程一样快
                    provider = "cpu"
                    if (words != null) {
                        modelingUnit = "bpe"
                        bpeVocab = words.second.absolutePath
                    }
                }
                if (words != null) {
                    decodingMethod = "modified_beam_search"
                    hotwordsFile = words.first.absolutePath
                    hotwordsScore = HOTWORD_SCORE
                } else decodingMethod = "greedy_search"
            })
            Timber.i("IfboardVoiceT precise model loaded in %dms", System.currentTimeMillis() - t0)
        }
    }

    fun release() = synchronized(lock) {
        runCatching { recognizer?.release() }
        recognizer = null
    }

    /** 整句重听一遍；没装模型或出错时返回 null */
    fun precise(ctx: Context, samples: FloatArray): String? = try {
        load(ctx)
        synchronized(lock) {
            recognizer?.let { r ->
                val s = r.createStream()
                try {
                    s.acceptWaveform(samples, OfflineAsr.SAMPLE_RATE)
                    r.decode(s)
                    r.getResult(s).text
                } finally {
                    s.release()
                }
            }
        }
    } catch (e: Throwable) {
        Timber.w(e, "precise pass failed")
        null
    }

    /**
     * 这一句最后上屏的文字。[draft] 是边听边出的结果，[early] 是趁停顿提前听好的那一遍（没有就现听）。
     * 会占用当前线程，联网时可能要几秒
     */
    fun refine(ctx: Context, samples: FloatArray, draft: String, early: java.util.concurrent.Future<String?>? = null): String {
        val t0 = System.currentTimeMillis()
        val ai = activeAi(ctx)
        if (ai == VoiceAi.Cloud) {
            val cloud = runCatching {
                AiEndpoint.transcribe(AiEndpoint.Config(AiEndpoint.url(ctx), VoiceAi.model(ctx), AiEndpoint.key(ctx)), samples, OfflineAsr.SAMPLE_RATE)
            }.onFailure { pauseAi(it) }.getOrNull()
            if (!cloud.isNullOrBlank()) return OfflineAsr.tidy(cloud)
        }
        val heard = if (early != null) runCatching { early.get() }.getOrNull() else precise(ctx, samples)
        val local = heard?.let { OfflineAsr.tidy(it) }?.takeIf { it.isNotEmpty() } ?: draft
        Timber.i("IfboardVoiceT refine %dms early=%s for %.1fs audio", System.currentTimeMillis() - t0, early != null, samples.size / OfflineAsr.SAMPLE_RATE.toFloat())
        if (ai != VoiceAi.Fix || local.length < 2) return local
        val fixed = runCatching { AiEndpoint.config(ctx)?.let { AiEndpoint.chat(it, FIX_PROMPT, local, AiEndpoint.quick) } }
            .onFailure { pauseAi(it) }.getOrNull()?.trim()
        return if (fixed != null && plausible(local, fixed)) fixed else local
    }

    private fun pauseAi(e: Throwable) {
        Timber.w(e, "voice ai failed")
        aiRetryAt = System.currentTimeMillis() + AI_PAUSE_MS
    }

    /** 改了接口设置后马上能用 */
    fun resetAi() { aiRetryAt = 0L }

    private const val FIX_PROMPT =
        "你是语音输入法的校对。用户发来的是语音识别的原文，可能有同音错字、漏掉的标点、听错的英文词。" +
            "只改这些错误，不改意思、语气和用词，不翻译，不回答里面的问题，不加解释。直接输出改好的文字。"

    /** AI 有时会跑去回答问题或者大改：长度差太多就不用它的 */
    internal fun plausible(before: String, after: String): Boolean =
        after.isNotEmpty() && '\n' !in after && after.length <= before.length * 3 / 2 + 6 && after.length * 2 >= before.length
}
