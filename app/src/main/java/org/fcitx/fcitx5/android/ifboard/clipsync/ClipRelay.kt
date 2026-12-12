package org.fcitx.fcitx5.android.ifboard.clipsync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.fcitx.fcitx5.android.ifboard.IfboardHttp
import timber.log.Timber
import java.util.concurrent.TimeUnit

/**
 * Cloudflare 中转（cloudflare/relay）：一条 WebSocket，按配对码派生的房间号与其他设备互通。
 * 只收发密文（ClipSyncCrypto.seal(enc, …)，与 WebDAV 中转同一个信封），中转本身看不到内容。
 *
 *   wss://<中转地址>/v1/<room>?dev=<设备号>
 *   二进制帧 = 一条加密消息；文本 "ping" → "pong" 保活（由中转运行时直接应答，不计费）。
 */
internal class ClipRelay(
    private val scope: CoroutineScope,
    /** replay = 刚连上时中转补发的旧内容（收到 "replayed" 之前），调用方据此判断是否比本机剪贴板更新 */
    private val onMessage: (ByteArray, Boolean) -> Unit,
    /** 中转发来文本 "files"：别的设备刚写入了文件存储（词库 / 设置） */
    private val onFilesChanged: () -> Unit,
    /** 中转发来文本 "xfer <xid>"：有设备经云中转给本机发了文件 */
    private val onXferNotice: (String) -> Unit,
    private val onStateChanged: (connected: Boolean, unexpected: Boolean) -> Unit,
    private val isForeground: () -> Boolean = { true }
) {
    companion object {
        /** 单条密文上限（与中转一致）；更大的内容走局域网或网盘 */
        const val MAX_MSG = 1024 * 1024
        private const val PING_FG_MS = 45_000L
        /** 键盘收起仅后台保活时心跳放慢，减少蜂窝无线电唤醒；弹键盘会立刻发 sync 验活 */
        private const val PING_BG_MS = 90_000L
        private const val DEAD_FG_MS = 120_000L
        private const val DEAD_BG_MS = 210_000L
        private const val CONNECT_TIMEOUT_MS = 5_000L
        /** 发出 "sync" 后这么久没收到 "replayed"，说明连接已死（熄屏、切网后常见）：断开重连 */
        private const val SYNC_TIMEOUT_MS = 4_000L

        private val http by lazy {
            IfboardHttp.shared.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
        }

        /** 用户填的地址（https://… 或 wss://…，可省略协议）→ 规范化的 wss 基址；不合法返回 null */
        fun normalize(raw: String?): String? {
            var s = raw?.trim()?.trimEnd('/') ?: return null
            if (s.isEmpty()) return null
            s = when {
                s.startsWith("wss://") || s.startsWith("ws://") -> s
                s.startsWith("https://") -> "wss://" + s.removePrefix("https://")
                s.startsWith("http://") -> "ws://" + s.removePrefix("http://")
                else -> "wss://$s"
            }
            return s.takeIf { it.replaceFirst("ws", "http").toHttpUrlOrNull() != null }
        }
    }

    private class Conn(val endpoint: String) {
        @Volatile var ws: WebSocket? = null
        @Volatile var open = false
        @Volatile var closed = false
        @Volatile var lastRecvMs = System.currentTimeMillis()
        @Volatile var replaying = true
        var syncCheck: Job? = null
        val opened = CompletableDeferred<Boolean>()
        var pinger: Job? = null
    }

    @Volatile
    private var conn: Conn? = null

    val isConnected: Boolean get() = conn?.open == true

    /** 保证连到这个地址（地址变了就重连）；已连上时什么也不做 */
    @Synchronized
    fun ensure(base: String, room: String, dev: String) {
        val endpoint = "$base/v1/$room?dev=$dev"
        conn?.let { c ->
            if (c.endpoint == endpoint && !c.closed) return
            close(c)
        }
        val c = Conn(endpoint)
        conn = c
        val req = runCatching { Request.Builder().url(endpoint.replaceFirst("ws", "http")).build() }.getOrElse {
            Timber.w("clip relay: bad url")
            c.closed = true
            c.opened.complete(false)
            return
        }
        c.ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                synchronized(this@ClipRelay) {
                    if (c.closed) {
                        runCatching { webSocket.close(1000, null) }
                        return
                    }
                    c.open = true
                    c.lastRecvMs = System.currentTimeMillis()
                    c.opened.complete(true)
                    c.pinger = scope.launch {
                        while (isActive && !c.closed) {
                            delay(if (isForeground()) PING_FG_MS else PING_BG_MS)
                            if (c.closed) break
                            val deadMs = if (isForeground()) DEAD_FG_MS else DEAD_BG_MS
                            if (System.currentTimeMillis() - c.lastRecvMs > deadMs) {
                                Timber.i("clip relay: no pong, reconnect")
                                webSocket.cancel()
                                break
                            }
                            webSocket.send("ping")
                        }
                    }
                }
                Timber.i("clip relay: connected")
                onStateChanged(true, false)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                c.lastRecvMs = System.currentTimeMillis()
                if (bytes.size in 1..MAX_MSG) runCatching { onMessage(bytes.toByteArray(), c.replaying) }
                    .onFailure { Timber.w(it, "clip relay: handle message failed") }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                c.lastRecvMs = System.currentTimeMillis()
                if (text == "replayed") {
                    c.replaying = false
                    c.syncCheck?.cancel()
                } else if (text == "files") {
                    runCatching(onFilesChanged).onFailure { Timber.w(it, "clip relay: files callback failed") }
                } else if (text.startsWith("xfer ")) {
                    runCatching { onXferNotice(text.removePrefix("xfer ").trim()) }
                        .onFailure { Timber.w(it, "clip relay: xfer callback failed") }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                finish(c, "closed $code")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                finish(c, "failure ${t.javaClass.simpleName} ${response?.code ?: ""}")
            }
        })
    }

    private fun finish(c: Conn, why: String) {
        val notifyUnexpected: Boolean
        synchronized(this) {
            if (c.closed) return
            c.closed = true
            val wasCurrent = conn === c
            c.open = false
            c.pinger?.cancel()
            c.syncCheck?.cancel()
            c.opened.complete(false)
            if (wasCurrent) conn = null
            notifyUnexpected = wasCurrent
        }
        Timber.i("clip relay: %s", why)
        if (notifyUnexpected) onStateChanged(false, true)
    }

    /**
     * 补收并检验连接：已连上时请中转重新补发（"sync"），几秒内没有回应就当连接已死，断开后重连
     * （重连时中转会自动补发）；没连上时什么也不做，由调用方 ensure。
     */
    fun syncOrReconnect() {
        val c = conn ?: return
        if (!c.open || c.closed) return
        c.replaying = true
        if (c.ws?.send("sync") != true) {
            c.ws?.cancel()
            return
        }
        c.syncCheck?.cancel()
        c.syncCheck = scope.launch {
            delay(SYNC_TIMEOUT_MS)
            if (c.replaying && !c.closed) {
                Timber.i("clip relay: sync timeout, reconnect")
                c.ws?.cancel() // 触发 onFailure → finish → 由 ClipSync 重连
            }
        }
    }

    /** 等连接建立（最多几秒）；已连上立即返回 true */
    suspend fun awaitOpen(): Boolean {
        val c = conn ?: return false
        if (c.open) return true
        if (c.closed) return false
        return withTimeoutOrNull(CONNECT_TIMEOUT_MS) { c.opened.await() } == true
    }

    /** 发送一条密文；未连上或超过上限返回 false */
    fun send(sealed: ByteArray): Boolean {
        if (sealed.size > MAX_MSG) return false
        val c = conn ?: return false
        if (!c.open) return false
        return c.ws?.send(sealed.toByteString()) == true
    }

    @Synchronized
    fun close() {
        conn?.let { close(it) }
        conn = null
    }

    private fun close(c: Conn) {
        if (c.closed) return
        c.closed = true
        val wasOpen = c.open
        c.open = false
        c.pinger?.cancel()
        c.syncCheck?.cancel()
        c.opened.complete(false)
        runCatching { c.ws?.close(1000, null) }
        if (wasOpen) onStateChanged(false, false)
    }
}
