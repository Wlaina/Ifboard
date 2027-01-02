/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 用户自己的 AI 接口（OpenAI 兼容），翻译和语音共用一份。不填就完全不用。
 */
package org.fcitx.fcitx5.android.ifboard.ai

import android.content.Context
import androidx.preference.PreferenceManager
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.fcitx.fcitx5.android.ifboard.IfboardHttp
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.SecretStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object AiEndpoint {
    const val PREF_URL = "ifb_ai_url"
    const val PREF_MODEL = "ifb_ai_model"
    const val SECRET = "ai_key"

    /** 常见服务的地址；模型名会变，填好密钥后从服务器取列表给用户选 */
    class Preset(val name: String, val url: String, val note: String)

    val PRESETS = listOf(
        Preset("DeepSeek", "https://api.deepseek.com/v1", ""),
        Preset("通义千问（阿里云百炼）", "https://dashscope.aliyuncs.com/compatible-mode/v1", ""),
        Preset("智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", ""),
        Preset("Kimi（月之暗面）", "https://api.moonshot.cn/v1", ""),
        Preset("硅基流动", "https://api.siliconflow.cn/v1", "也能识别语音"),
        Preset("OpenAI", "https://api.openai.com/v1", "也能识别语音"),
        Preset("Claude", "https://api.anthropic.com/v1", ""),
        Preset("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", ""),
        Preset("Groq", "https://api.groq.com/openai/v1", "也能识别语音"),
        Preset("AI API（aiapi.network）", "https://api.aiapi.network/v1", ""),
    )

    class Config(val url: String, val model: String, val key: String)

    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)
    fun url(ctx: Context) = sp(ctx).getString(PREF_URL, "").orEmpty()
    fun model(ctx: Context) = sp(ctx).getString(PREF_MODEL, "").orEmpty()

    fun key(ctx: Context) = SecretStore.get(ctx, SECRET)

    fun config(ctx: Context): Config? {
        val url = url(ctx)
        val model = model(ctx)
        if (url.isEmpty() || model.isEmpty()) return null
        return Config(url, model, key(ctx))
    }

    fun ready(ctx: Context) = url(ctx).isNotEmpty() && model(ctx).isNotEmpty()

    /** 显示用的名字：认得的服务显示名称，其他的显示域名 */
    fun displayName(url: String): String =
        PRESETS.firstOrNull { it.url == url }?.name ?: url.toHttpUrlOrNull()?.host ?: url

    /** 键盘上的小标签放不下全名：不带括号里的说明 */
    fun shortName(url: String): String = displayName(url).substringBefore('（')

    /**
     * 会「先想一想再答」的模型，翻译、改错字时不需要想：DeepSeek 关掉后一句话从约 2 秒降到约 0.5 秒。
     * 各家的写法不同，只给认得的加；不认得的服务什么都不加，免得被当成错误请求
     */
    internal fun noThinking(url: String): Pair<String, Any>? = when (url.toHttpUrlOrNull()?.host) {
        "api.deepseek.com", "open.bigmodel.cn", "api.moonshot.cn" -> "thinking" to JSONObject().put("type", "disabled")
        "dashscope.aliyuncs.com", "api.siliconflow.cn" -> "enable_thinking" to false
        "api.aiapi.network" -> "reasoning_effort" to "none"
        else -> null
    }

    /** 整理用户粘贴的地址：补 https，去掉结尾的 /chat/completions 和斜杠。不对时返回 null */
    fun normalizeUrl(input: String): String? {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return null
        if ("://" !in s) {
            val host = s.substringBefore('/').substringBefore(':')
            s = (if (IfboardHttp.isLanHost(host)) "http://" else "https://") + s
        }
        s = s.removeSuffix("/chat/completions").removeSuffix("/audio/transcriptions").removeSuffix("/models").trimEnd('/')
        val u = s.toHttpUrlOrNull() ?: return null
        if (!u.isHttps && !IfboardHttp.isLanHost(u.host)) return null
        return s
    }

    private val http: OkHttpClient by lazy {
        IfboardHttp.shared.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .build()
    }

    /** 打字、说话时等着用的请求：等太久不如不要 */
    internal val quick: OkHttpClient by lazy {
        http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).callTimeout(9, TimeUnit.SECONDS).build()
    }

    internal fun errorFor(resp: Response): String = when (resp.code) {
        401, 403 -> "密钥不对，或者没有权限"
        402 -> "账户余额不足"
        404 -> "接口地址或模型名不对"
        429 -> "请求太多或额度用完了"
        in 500..599 -> "服务器出错（${resp.code}）"
        else -> "接口出错（${resp.code}）"
    }

    internal fun request(cfg: Config, path: String) = Request.Builder().url(cfg.url + path).apply {
        if (cfg.key.isNotEmpty()) header("Authorization", "Bearer ${cfg.key}")
        // Claude 的模型列表接口认这两个头
        if ("api.anthropic.com" in cfg.url) {
            header("x-api-key", cfg.key)
            header("anthropic-version", "2023-06-01")
        }
    }

    /** 服务器上能用的模型。需要在后台线程调用 */
    fun models(cfg: Config): List<String> =
        IfboardSync.executeFriendly(http, request(cfg, "/models").build()).use { r ->
            if (!r.isSuccessful) error(errorFor(r))
            val arr = JSONObject(r.body?.string().orEmpty()).optJSONArray("data") ?: JSONArray()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("id")?.removePrefix("models/") }
                .filter { it.isNotEmpty() }.distinct().sorted()
        }

    /** 问一句，拿回纯文字。需要在后台线程调用 */
    fun chat(cfg: Config, system: String, user: String, client: OkHttpClient = http): String {
        fun body(extras: Boolean) = JSONObject().apply {
            put("model", cfg.model)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", user))
            })
            if (extras) {
                put("temperature", 0.2)
                noThinking(cfg.url)?.let { (k, v) -> put(k, v) }
            }
            put("stream", false)
        }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())

        fun call(extras: Boolean) = IfboardSync.executeFriendly(
            client, request(cfg, "/chat/completions").post(body(extras)).build()
        )
        // 有些模型不接受 temperature 或关闭思考，去掉再试一次
        val resp = call(true).let { if (it.code == 400) { it.close(); call(false) } else it }
        return resp.use { r ->
            if (!r.isSuccessful) error(errorFor(r))
            parseReply(r.body?.string().orEmpty(), user) ?: error("接口没有返回内容")
        }
    }

    /** 识别一段录音（OpenAI 的 /audio/transcriptions，硅基流动、Groq 等也支持）。需要在后台线程调用 */
    fun transcribe(cfg: Config, samples: FloatArray, sampleRate: Int, client: OkHttpClient = quick): String {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", cfg.model)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("file", "voice.wav", wav(samples, sampleRate).toRequestBody("audio/wav".toMediaType()))
            .build()
        return IfboardSync.executeFriendly(client, request(cfg, "/audio/transcriptions").post(body).build()).use { r ->
            if (!r.isSuccessful) error(errorFor(r))
            JSONObject(r.body?.string().orEmpty()).optString("text").trim()
        }
    }

    /** 16 位单声道 WAV */
    internal fun wav(samples: FloatArray, sampleRate: Int): ByteArray {
        val size = samples.size * 2
        val b = java.nio.ByteBuffer.allocate(44 + size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(size)
        for (v in samples) b.putShort((v * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        return b.array()
    }

    internal fun parseReply(json: String, source: String = ""): String? = runCatching {
        JSONObject(json).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
    }.getOrNull()?.let { cleanReply(it, source) }?.takeIf { it.isNotEmpty() }

    private val THINK = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)

    /** 去掉推理过程，以及模型爱加的整段引号 */
    internal fun cleanReply(s: String, source: String = ""): String {
        val t = s.replace(THINK, "").trim()
        if (source.trim().firstOrNull()?.let { it in "\"“「" } == true) return t
        for ((a, b) in listOf('"' to '"', '“' to '”', '「' to '」')) {
            if (t.length > 2 && t.first() == a && t.last() == b && t.count { it == a || it == b } == 2) {
                return t.substring(1, t.length - 1).trim()
            }
        }
        return t
    }
}
