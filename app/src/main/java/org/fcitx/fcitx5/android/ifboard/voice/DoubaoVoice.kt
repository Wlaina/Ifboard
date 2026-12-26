/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 豆包语音识别（火山引擎官方接口，用户填自己的密钥）。
 * 边说边出字，停顿后服务器再用更准的模型把这句重听一遍。
 * 协议见 https://www.volcengine.com/docs/6561/1354869
 */
package org.fcitx.fcitx5.android.ifboard.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.fcitx.fcitx5.android.ifboard.IfboardHttp
import org.fcitx.fcitx5.android.ifboard.SecretStore
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** 收发的二进制格式：4 字节头 +（序号）+ 长度 + 压缩过的内容 */
internal object DoubaoProtocol {
    private const val FULL_REQUEST = 1
    private const val AUDIO = 2
    private const val RESPONSE = 9
    private const val ERROR = 15

    /** [last] 服务器说这是最后一条；[error] 不为 0 时 [body] 是出错说明 */
    class Reply(val body: String, val last: Boolean, val error: Int)

    /** 服务器分好的一句。[done] 表示已经用更准的模型重听过，不会再改 */
    data class Sentence(val text: String, val done: Boolean, val endMs: Long = -1)

    private fun gzip(b: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()

    private fun frame(type: Int, flags: Int, json: Boolean, body: ByteArray): ByteArray {
        val z = gzip(body)
        return ByteBuffer.allocate(8 + z.size)
            .put(0x11).put((type shl 4 or flags).toByte()).put((if (json) 0x11 else 0x01).toByte()).put(0)
            .putInt(z.size).put(z).array()
    }

    fun request(): ByteArray = frame(FULL_REQUEST, 0, true, JSONObject().apply {
        put("user", JSONObject().put("uid", "ifboard").put("platform", "Android"))
        put("audio", JSONObject().put("format", "pcm").put("codec", "raw").put("rate", 16000).put("bits", 16).put("channel", 1))
        put("request", JSONObject().apply {
            put("model_name", "bigmodel")
            put("enable_nonstream", true)
            put("enable_itn", true)
            put("enable_punc", true)
            put("show_utterances", true)
            put("result_type", "full")
            put("end_window_size", 800)
        })
    }.toString().toByteArray())

    fun audio(samples: List<FloatArray>, last: Boolean): ByteArray {
        val pcm = ByteArray(samples.sumOf { it.size } * 2)
        var p = 0
        for (s in samples) for (v in s) {
            val n = (v * 32768f).toInt().coerceIn(-32768, 32767)
            pcm[p++] = n.toByte()
            pcm[p++] = (n shr 8).toByte()
        }
        return frame(AUDIO, if (last) 2 else 0, false, pcm)
    }

    /** 看不懂的消息返回 null */
    fun parse(data: ByteArray): Reply? = runCatching {
        val b = ByteBuffer.wrap(data)
        val head = (data[0].toInt() and 15) * 4
        val type = data[1].toInt() shr 4 and 15
        val flags = data[1].toInt() and 15
        val zipped = data[2].toInt() and 15 == 1
        b.position(head)
        if (type != RESPONSE && type != ERROR) return null
        var error = 0
        if (type == ERROR) error = b.getInt() else {
            if (flags and 1 != 0) b.getInt()
            if (flags and 4 != 0) b.getInt()
        }
        val raw = ByteArray(b.getInt().coerceIn(0, b.remaining())).also { b.get(it) }
        val body = if (zipped && raw.isNotEmpty()) GZIPInputStream(raw.inputStream()).use { it.readBytes() } else raw
        Reply(String(body), type == RESPONSE && flags and 2 != 0, error)
    }.getOrNull()

    fun sentences(body: String): List<Sentence> {
        val r = runCatching { JSONObject(body) }.getOrNull()?.let { it.optJSONObject("result") ?: it.optJSONArray("result")?.optJSONObject(0) } ?: return emptyList()
        val u = r.optJSONArray("utterances") ?: JSONArray()
        if (u.length() == 0) return r.optString("text").takeIf { it.isNotBlank() }?.let { listOf(Sentence(it, false)) }.orEmpty()
        return (0 until u.length()).mapNotNull { u.optJSONObject(it) }.map { Sentence(it.optString("text"), it.optBoolean("definite"), it.optLong("end_time", -1)) }
    }

    fun explain(code: Int): String = when (code) {
        401, 403 -> "密钥不对，或者还没开通这个服务"
        429 -> "用得太频繁，或者额度用完了"
        45000001 -> "服务器不认这个请求，看看资源类型选对没有"
        45000151 -> "服务器听不懂录音的格式"
        in 55000000..55999999, in 500..599 -> "豆包的服务器正忙"
        else -> "出错了（$code）"
    }
}

object DoubaoVoice {
    const val PREF_ENABLED = "ifb_voice_doubao"
    const val PREF_RESOURCE = "ifb_voice_doubao_resource"
    private const val SECRET_KEY = "doubao_key"
    private const val SECRET_APP = "doubao_app"
    private const val URL = "https://openspeech.bytedance.com/api/v3/sauc/bigmodel_async"

    /** 在火山引擎开通的是哪一种 */
    enum class Resource(val id: String, val title: String) {
        Seed("volc.seedasr.sauc.duration", "2.0（按时长计费）"),
        SeedConcurrent("volc.seedasr.sauc.concurrent", "2.0（按并发计费）"),
        Big("volc.bigasr.sauc.duration", "1.0（按时长计费）"),
        BigConcurrent("volc.bigasr.sauc.concurrent", "1.0（按并发计费）")
    }

    /** 连不上时先歇一会儿，这期间直接用别的识别，免得每次开口都白等 */
    private const val PAUSE_MS = 60_000L
    @Volatile
    private var retryAt = 0L

    fun key(ctx: Context) = SecretStore.get(ctx, SECRET_KEY)
    fun appId(ctx: Context) = SecretStore.get(ctx, SECRET_APP)
    fun configured(ctx: Context) = SecretStore.has(ctx, SECRET_KEY)
    fun resource(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx).getString(PREF_RESOURCE, null)
        .let { v -> Resource.entries.firstOrNull { it.name == v } } ?: Resource.Seed

    fun save(ctx: Context, key: String, appId: String) {
        SecretStore.set(ctx, SECRET_KEY, key)
        SecretStore.set(ctx, SECRET_APP, if (key.isEmpty()) "" else appId)
        retryAt = 0L
    }

    /** 填好了密钥、开着，而且刚才没有连不上 */
    fun usable(ctx: Context) = configured(ctx) && System.currentTimeMillis() >= retryAt &&
        PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_ENABLED, true)

    fun resetPause() { retryAt = 0L }

    /** 录下了但还没认完的声音。豆包中途不行了，就把它交给离线识别从头听，说过的话不会丢 */
    internal class Unheard {
        private val parts = ArrayDeque<FloatArray>()
        /** [parts] 前面已经扔掉了多少个采样 */
        private var dropped = 0L

        @Synchronized
        fun add(s: FloatArray) {
            parts.addLast(s)
            if (parts.size > MAX_PARTS) dropped += parts.removeFirst().size
        }

        /** 到 [endMs] 为止的都认完了；服务器没说时间就当录到的都认完了 */
        @Synchronized
        fun done(endMs: Long) {
            val end = if (endMs < 0) Long.MAX_VALUE else endMs * OfflineAsr.SAMPLE_RATE / 1000
            while (parts.isNotEmpty() && dropped + parts.first().size <= end) dropped += parts.removeFirst().size
        }

        @Synchronized
        fun take(): List<FloatArray> = parts.toList().also { parts.clear() }

        private companion object {
            /** 每段 0.1 秒，最多留半分钟 */
            const val MAX_PARTS = 300
        }
    }

    @Volatile
    private var unheard = Unheard()

    /** 出错时拿走还没认完的声音 */
    fun takeUnheard(): List<FloatArray> = unheard.take()

    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var generation = 0
    @Volatile
    private var finishing = -1
    @Volatile
    private var socket: WebSocket? = null

    private val http by lazy {
        IfboardHttp.shared.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build()
    }

    private fun connect(ctx: Context, listener: WebSocketListener): WebSocket {
        val key = key(ctx)
        val app = appId(ctx)
        return http.newWebSocket(Request.Builder().url(URL).apply {
            // 新版控制台只有一个 API Key；旧版是 APP ID 加 Access Token
            if (app.isEmpty()) header("X-Api-Key", key) else {
                header("X-Api-App-Key", app)
                header("X-Api-Access-Key", key)
            }
            header("X-Api-Resource-Id", resource(ctx).id)
            val id = UUID.randomUUID().toString()
            header("X-Api-Request-Id", id)
            header("X-Api-Connect-Id", id)
            header("X-Api-Sequence", "-1")
        }.build(), listener)
    }

    fun start(ctx: Context, l: OfflineAsr.Listener) {
        stop()
        val gen = ++generation
        val app = ctx.applicationContext
        Thread({ loop(app, gen, l) }, "ifb-doubao-asr").apply { isDaemon = true }.start()
    }

    /** 不再录音，等服务器把已经说的认完 */
    fun finish() { finishing = generation }

    fun stop() {
        generation++
        socket?.cancel()
        socket = null
    }

    private fun loop(ctx: Context, gen: Int, l: OfflineAsr.Listener) {
        fun current() = generation == gen
        fun post(block: () -> Unit) = main.post { if (current()) block() }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            post { l.onError("需要麦克风权限") }
            return
        }
        val ar = OfflineAsr.openMic() ?: run {
            post { l.onError("麦克风被占用或不可用") }
            return
        }
        // 连上之前说的话先录着，连上后一起补发
        val rec = OfflineAsr.Recorder(ar, { current() && finishing != gen }) { v -> post { l.onLevel(v) } }
        rec.start()
        post { l.onReady() }
        val kept = Unheard().also { unheard = it }
        val opened = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val t0 = System.currentTimeMillis()

        fun fail(why: String) {
            if (!current() || ended.count == 0L) return
            retryAt = System.currentTimeMillis() + PAUSE_MS
            ended.countDown()
            opened.countDown()
            // 还没来得及发出去的也留给离线识别
            while (true) kept.add(rec.queue.pollFirst() ?: break)
            post { l.onError("豆包：$why") }
        }

        val ws = connect(ctx, object : WebSocketListener() {
            /** 已经交出去的整句数 */
            private var given = 0

            override fun onOpen(webSocket: WebSocket, response: Response) {
                Timber.i("IfboardVoiceT doubao open +%dms", System.currentTimeMillis() - t0)
                webSocket.send(DoubaoProtocol.request().toByteString())
                opened.countDown()
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val r = DoubaoProtocol.parse(bytes.toByteArray()) ?: return
                // 一个字都没说就松手，服务器会说「空音频」，不算出错
                if (r.error == 45000002 && finishing == gen) return end()
                if (r.error != 0) return fail(DoubaoProtocol.explain(r.error))
                val all = DoubaoProtocol.sentences(r.body)
                for (i in given until all.size) {
                    if (!all[i].done && !r.last) break
                    given = i + 1
                    kept.done(all[i].endMs)
                    val text = VoiceText.tidy(all[i].text)
                    if (text.isEmpty()) continue
                    post { l.onSentence(text); l.onFinal(text) }
                }
                if (r.last) return end()
                val now = VoiceText.tidy(all.drop(given).joinToString("") { it.text })
                if (now.isNotEmpty()) post { l.onPartial(now) }
            }

            private fun end() {
                ended.countDown()
                post { l.onFinished() }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                fail("连接断开了")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (current()) Timber.w("doubao failed: %s %s", response?.code, t.javaClass.simpleName)
                fail(response?.code?.takeIf { it != 101 }?.let(DoubaoProtocol::explain) ?: "连不上网络")
            }
        })
        socket = ws
        try {
            if (!opened.await(5, TimeUnit.SECONDS)) fail("连接太慢")
            val pack = ArrayList<FloatArray>(2)
            while (current() && ended.count != 0L) {
                rec.queue.pollFirst(120, TimeUnit.MILLISECONDS)?.let { pack.add(it); kept.add(it) }
                val over = rec.done && rec.queue.isEmpty()
                // 官方建议 200 毫秒一包
                if (pack.size >= 2 || over) {
                    ws.send(DoubaoProtocol.audio(pack, over).toByteString())
                    pack.clear()
                }
                if (over) {
                    rec.error?.let(::fail)
                    if (!ended.await(5, TimeUnit.SECONDS)) fail("服务器一直没有回话")
                    break
                }
            }
        } finally {
            if (current()) finishing = gen
            runCatching { rec.join(1000) }
            ws.cancel()
        }
    }

    /** 试着连一次，发一小段静音。回调在主线程，成功时给 null */
    fun check(ctx: Context, done: (String?) -> Unit) {
        val app = ctx.applicationContext
        var told = false
        fun tell(why: String?) = main.post {
            if (told) return@post
            told = true
            done(why)
        }
        val ws = connect(app, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(DoubaoProtocol.request().toByteString())
                webSocket.send(DoubaoProtocol.audio(listOf(FloatArray(OfflineAsr.SAMPLE_RATE / 2)), true).toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val r = DoubaoProtocol.parse(bytes.toByteArray()) ?: return
                if (r.error == 0 && !r.last) return
                tell(if (r.error == 0 || r.error == 45000002) null else DoubaoProtocol.explain(r.error))
                webSocket.cancel()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                tell(response?.code?.takeIf { it != 101 }?.let(DoubaoProtocol::explain) ?: "连不上网络")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                tell("连接被服务器断开了")
            }
        })
        main.postDelayed({ tell("等太久了，看看网络"); ws.cancel() }, 12_000)
    }
}
