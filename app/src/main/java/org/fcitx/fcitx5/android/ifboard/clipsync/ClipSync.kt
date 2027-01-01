/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard clipboard sync, phone side (client). The PC (IfboardWin) is the server.
 */
package org.fcitx.fcitx5.android.ifboard.clipsync

import android.content.ClipData
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.PrivateMode
import org.fcitx.fcitx5.android.ifboard.SyncPlan
import timber.log.Timber
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Base64

/**
 * 剪贴板同步（手机端 = 客户端，电脑端 IfboardWin = 服务端）：
 * · 所有连接都由手机发起（手机常在另一层路由器后面，电脑连不进来）。
 * · 找电脑：上次成功的地址 → 局域网广播 / 组播（带 HMAC，只有同账号设备回应）→ 网盘里电脑发布的地址。
 * · 键盘弹出时连上、取回电脑最新复制的内容；键盘开着时保持连接（电脑一复制立刻收到）；收起 30 秒后断开，不常驻后台。
 * · 复制后立即发给电脑；连不上时加密写入 WebDAV，电脑轮询取回。
 * · 设置了 Cloudflare 中转（[ClipRelay]）时，局域网和中转同时发送，各设备按 id 去重；中转送达后不再写网盘。
 * · 内容全部端到端加密（见 [ClipSyncCrypto]），网盘与局域网里只有密文。
 */
object ClipSync {
    const val TCP_PORT = 47321
    const val UDP_PORT = 47322
    private const val MULTICAST = "239.255.73.21"
    private const val MAX_LAN_ITEM = 16 * 1024 * 1024
    /** 经网盘中转的单条上限；超过时图片先压缩成 JPEG */
    private const val MAX_DAV_ITEM = 20 * 1024 * 1024
    private const val MAX_FRAME = 24 * 1024 * 1024
    private const val IDLE_CLOSE_MS = 30_000L
    private const val PING_MS = 25_000L
    /** 键盘收起时心跳放慢（省电）；电脑端 150 秒没消息才断开 */
    private const val PING_BG_MS = 90_000L
    /** 超过这么久没收到电脑任何消息（含心跳回应）就认定连接已死 */
    private const val STALE_MS = PING_BG_MS + 20_000L
    private const val DAV_PULL_INTERVAL_MS = 15_000L
    private const val PEER_REFRESH_MS = 60_000L
    /** 经网盘补收时只接收这段时间内的内容 */
    private const val FRESH_MS = 30 * 60_000L
    private const val HISTORY_SIZE = 5
    /** 本机历史缓存总字节上限，避免连续复制大图/大文件时常驻数十 MB 堆内存 */
    private const val MAX_HISTORY_BYTES = 16L * 1024 * 1024

    private class HistItem(val id: String, val mime: String, val ts: Long, val data: ByteArray, val file: String? = null,
        /** 只放进别的设备的剪贴板历史，不换掉它们剪贴板里的内容（截图） */
        val hist: Boolean = false
    ) {
        val op get() = if (hist) "hist" else "clip"
    }

    /** 本机最近复制的几条，经网盘中转时一并上传，电脑能补收离线期间的全部内容 */
    private val history = ArrayDeque<HistItem>()
    private var historyBytes = 0L

    private fun pruneExpiredHistoryLocked(cutoff: Long) {
        val it = history.iterator()
        while (it.hasNext()) {
            val cur = it.next()
            if (cur.ts < cutoff) {
                historyBytes -= cur.data.size
                it.remove()
            }
        }
    }

    private fun addHistory(item: HistItem) = synchronized(history) {
        pruneExpiredHistoryLocked(System.currentTimeMillis() - FRESH_MS)
        val it = history.iterator()
        while (it.hasNext()) {
            val cur = it.next()
            if (cur.id == item.id) {
                historyBytes -= cur.data.size
                it.remove()
            }
        }
        if (item.data.size > MAX_HISTORY_BYTES) return@synchronized
        history.addLast(item)
        historyBytes += item.data.size
        while (history.size > HISTORY_SIZE || (history.size > 1 && historyBytes > MAX_HISTORY_BYTES)) {
            historyBytes -= history.removeFirst().data.size
        }
    }
    /** 没发出去的最新一条，连上以后补发（见 [flushOutbox]） */
    private val outbox = ClipOutbox<HistItem>({ it.ts }, FRESH_MS)

    /** 局域网找不到电脑后，同一网络下这段时间内不再重复尝试（省电，弹键盘不再白等约 1.5 秒） */
    private const val LAN_RETRY_MS = 10_000L
    /** 「我不在局域网」标记最多 10 分钟写一次网盘 */
    private const val AWAY_MARK_MS = 10 * 60_000L

    private const val PREF_ENABLED = "ifb_clip_sync"
    private const val PREF_ID = "ifb_clip_sync_id"
    private const val PREF_PC_ADDRS = "ifb_clip_sync_pc_addrs"
    private const val PREF_LAST_PC = "ifb_clip_sync_last_pc"
    private const val PREF_KEYS = "ifb_clip_sync_keys"
    /** 电脑发来的设备表（JSON），离线时传输页也能列出设备 */
    private const val PREF_PEERS = "ifb_clip_sync_peers"
    /** Cloudflare 中转地址（留空 = 不用）；见 cloudflare/relay */
    const val PREF_RELAY_URL = "ifb_relay_url"
    const val PREF_SELF_HOSTED_URL = "ifb_self_hosted_url"
    /** 本机剪贴板上最新一条的时间（本机复制或收到的）：中转补发的旧内容不能盖掉它 */
    private const val PREF_LAST_CLIP_TS = "ifb_clip_last_ts"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val relay by lazy {
        ClipRelay(
            scope,
            ::onRelayMessage,
            {
                org.fcitx.fcitx5.android.ifboard.IfboardSync.onCloudFilesChanged(app)
                PinSync.check(60_000L) // 旧版中转不分类别，固定条目变了也只说 "files"
            },
            { scope.launch { cfXferPoll(force = true) } },
            onPinsChanged = { PinSync.check() },
            onStateChanged = { connected, unexpected ->
                if (connected) {
                    relayFailCount = 0
                    relayReconnectJob?.cancel()
                    relayReconnectJob = null
                    if (session == null) setStatus("已连接云中转")
                    scope.launch { cfXferPoll(force = true) }
                    scope.launch { cloudAccess()?.let { runCatching { syncCloudCards(it) } } }
                    PinSync.check(5 * 60_000L)
                } else if (unexpected && isEnabled() && relayWanted() && hasInternet()) {
                    // 中转意外断开（切网、服务抖动等）：指数退避重连，避免 3 秒无限重试风暴
                    scheduleRelayReconnect()
                }
                main.post { notifyPeers() }
            },
            onReplayed = {
                if (!outbox.isEmpty) scope.launch { flushOutbox() }
                if (gonePending) scope.launch { relaySendGone() }
            },
            isForeground = { keyboardVisible || activeTransfers.get() > 0 }
        )
    }
    private var relayCloseJob: Job? = null
    private var relayReconnectJob: Job? = null
    @Volatile
    private var relayFailCount = 0
    private const val RELAY_RECONNECT_BASE_MS = 3_000L
    private const val RELAY_RECONNECT_MAX_MS = 60_000L
    @Volatile
    private var lastRelaySyncMs = 0L
    private const val RELAY_SYNC_DEBOUNCE_MS = 3_000L
    @Volatile
    private var lastScreenOnWakeMs = 0L
    private val connectMutex = Mutex()
    private val davMutex = Mutex()
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    var status: String = "未开启"
        private set

    /** 局域网里找到的电脑还是旧协议（≤1.3.6）：界面据此提示升级电脑端，而不是「不在同一网络」 */
    @Volatile
    var pcTooOld = false
        private set

    /** 菜单等界面可订阅状态变化（主线程回调） */
    var onStatusChanged: ((String) -> Unit)? = null

    private class Session(
        val socket: Socket,
        val input: DataInputStream,
        val output: DataOutputStream,
        val s: String,
        val c: String,
        val peerName: String,
        /** 电脑的设备号 / 协议版本（2 起支持设备表与指定目标设备发送文件） */
        val peerId: String,
        val ver: Int,
        /** 本次连接独立的会话信道（ECDH 临时密钥协商，前向保密）；读由 reader 协程独占，写在 synchronized(session) 内 */
        val ch: SecureChannel
    ) {
        @Volatile
        var alive = true

        /** 连上时电脑补来的内容都收完了 */
        val caughtUp = CompletableDeferred<Unit>()

        /** 对方认得「只进历史」的内容 / 对方的固定条目摘要（旧版没有） */
        @Volatile
        var peerHist = false
        @Volatile
        var peerPins: String? = null

        /** 最近一次收到电脑消息的时间：电脑每次心跳都会回应，太久没消息说明是「半开」的死连接 */
        @Volatile
        var lastRecvMs = System.currentTimeMillis()

        /** 主动发送文件：发送中的等待状态 / 接收中的文件 */
        val xfers = ConcurrentHashMap<String, XferWait>()
        val incoming = ConcurrentHashMap<String, Incoming>()
    }

    @Volatile
    private var session: Session? = null
    private var closeJob: Job? = null
    private var davPutJob: Job? = null
    private var awayJob: Job? = null
    private var reconnectJob: Job? = null

    @Volatile
    private var keyboardVisible = false

    /** 刚从别的设备收到并写进剪贴板的内容 → 到什么时候为止不发回。连着收到几条时每条都要记住 */
    private val suppressed = ConcurrentHashMap<String, Long>()

    /** 最近一次把别处的内容写进剪贴板的时刻 */
    @Volatile
    private var wroteAt = 0L

    /** 现在剪贴板里的就是我们自己写的那条：有的系统很晚才通知「剪贴板变了」，不能只按时间窗防 */
    private fun isOwnWrite(): Boolean {
        if (wroteAt == 0L || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val at = runCatching { cm.primaryClipDescription?.timestamp }.getOrNull() ?: return false
        return at in (wroteAt - 1_000L)..(wroteAt + 1_000L)
    }

    /** 刚发出去的那条。手机上别的剪贴板同步软件会把同样的内容再写一遍，不拦住就会来回发个没完 */
    private val justSent = JustSent()

    private fun isSuppressed(hash: String): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        suppressed.entries.removeIf { it.value < now }
        return suppressed.containsKey(hash)
    }

    private val seenIds = LinkedHashMap<String, Long>()
    @Volatile
    private var cachedKeys: ClipSyncKeys? = null
    private var lastDavPull = 0L
    private var lastPeerFetch = 0L
    private val davEtags = HashMap<String, String>()
    private var lastLanFailMs = 0L
    private var lastLanFailNet: String? = null
    private var lastAwayMark = 0L
    /** 发出的内容等待对方回执：网络切换后 TCP 连接可能已死但写入不报错，没有回执就改走网盘 */
    private val pendingAcks = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private const val ACK_TIMEOUT_MS = 2500L
    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val app: Context get() = FcitxApplication.getInstance()
    private val sp get() = PreferenceManager.getDefaultSharedPreferences(app)

    // ------------------------------------------------------------------ public API

    fun isEnabled(): Boolean = sp.getBoolean(PREF_ENABLED, false) && org.fcitx.fcitx5.android.ifboard.Features.syncEnabled

    /** 给界面显示的状态：已开启但后台还没来得及连上时显示「连接中…」而不是初始值「未开启」 */
    val displayStatus: String get() = if (isEnabled() && status == "未开启") "连接中…" else status

    fun setEnabled(on: Boolean) {
        sp.edit().putBoolean(PREF_ENABLED, on).apply()
        applyEnabled()
    }

    /** 同步总开关或剪贴板同步开关变了：照现在的状态连上或断开 */
    fun applyEnabled() {
        val on = isEnabled()
        org.fcitx.fcitx5.android.ifboard.Features.applyShareTarget()
        if (on) startBackgroundLoop() else stopBackgroundLoop()
        if (on) {
            setStatus("正在连接…")
            resetRelayBackoff()
            ensureRelay()
            lastLanFailMs = 0L
            bgLanFails = 0
            scope.launch {
                val lan = ensureSession()
                if (lan == null) {
                    if (hasInternet()) pullDav(force = true)
                    if (session == null && !relay.isConnected && creds() != null) setStatus("未找到电脑，暂用 WebDAV 同步")
                } else if (status == "正在连接…") {
                    // 局域网本来就连着：不会再走一次「连上」的流程，状态要自己补
                    setStatus("已连接 ${lan.peerName}（局域网）")
                }
                if (!keyboardVisible) scheduleIdleClose()
                val result = status
                if (org.fcitx.fcitx5.android.ifboard.Features.clipboardAvailable)
                    main.post { android.widget.Toast.makeText(app, "剪贴板同步：$result", android.widget.Toast.LENGTH_SHORT).show() }
            }
        } else {
            closeJob?.cancel()
            closeJob = null
            relayCloseJob?.cancel()
            relayCloseJob = null
            awayJob?.cancel()
            reconnectJob?.cancel()
            resetRelayBackoff()
            davPutJob?.cancel()
            davPutJob = null
            outbox.clear()
            forgetRelayed()
            unregisterNetworkCallback()
            closeSession()
            relay.close()
            setStatus("未开启")
        }
    }

    /** 用于界面核对两端是否同一把钥匙（不泄露密钥） */
    fun fingerprint(): String? = runCatching { keys()?.fingerprint }.getOrNull()

    fun isPaired(): Boolean = keys() != null

    /** 当前配对码（给另一台设备输入用）；未配对返回 null */
    fun pairingCode(): String? = PairingStore.load(sp)?.let { PairingCode.format(it) }

    /** 生成新的配对码并启用；返回配对码。其他设备需要重新输入 */
    fun generatePairing(): String {
        val secret = PairingCode.generate()
        applyPairing(secret)
        return PairingCode.format(secret)
    }

    /** 输入另一台设备上显示的配对码；成功返回钥匙指纹，格式不对返回 null */
    fun setPairingCode(input: String): String? {
        val secret = PairingCode.parse(input) ?: return null
        applyPairing(secret)
        return keys()?.fingerprint
    }

    /** 忘掉中转上替本机留着的那条 */
    private fun forgetRelayed() {
        gonePending = false
        lastRelayHash = null
        lastRelayText = null
    }

    private fun applyPairing(secret: ByteArray) {
        PairingStore.save(sp, secret)
        synchronized(this) { cachedKeys = null }
        // 旧钥匙下的连接 / 网盘缓存全部作废
        session?.let { dropSession(it, byUser = true) }
        davEtags.clear()
        outbox.clear()
        // 给上一组设备的内容，不能补发给新的这一组
        forgetRelayed()
        synchronized(history) {
            history.clear()
            historyBytes = 0L
        }
        lastLanFailMs = 0L
        bgLanFails = 0
        sp.edit().remove(PREF_PC_ADDRS).apply()
        resetRelayBackoff()
        relay.close() // 房间号随配对码变化
        org.fcitx.fcitx5.android.ifboard.Features.applyShareTarget()
        if (isEnabled()) {
            ensureRelay()
            scope.launch { ensureSession() }
        }
    }

    fun onKeyboardShown() {
        keyboardVisible = true
        closeJob?.cancel()
        closeJob = null
        relayCloseJob?.cancel()
        relayCloseJob = null
        if (!isEnabled()) return
        known() // 从现在开始记哪些送达过
        PinSync.check(10 * 60_000L)
        syncScreenshots()
        // 弹键盘时清零中转重连退避，立刻连接/补收；同网络下不清零 bgLanFails，避免在公司/公共 Wi-Fi 反复重置后台组播退避
        resetRelayBackoff()
        scope.launch {
            startBackgroundLoop()
            val online = hasInternet()
            if (online) {
                // 已连着就请中转重新补发（顺带检验连接是否还活着，死连接会自动重连）；没连着就连上，连上时中转会补发
                if (relay.isConnected) {
                    val now = System.currentTimeMillis()
                    if (now - lastRelaySyncMs >= RELAY_SYNC_DEBOUNCE_MS) {
                        lastRelaySyncMs = now
                        relay.syncOrReconnect()
                    }
                } else {
                    ensureRelay()
                }
                cfXferPoll(force = false)
            }
            if (ensureSession() == null) {
                if (online) pullDav(force = false)
            } else if (online && SyncPlan.oneDriveOn() && System.currentTimeMillis() - lastCloudPoll > 30_000L) {
                cloudPoll(force = false)
            }
            flushOutbox()
        }
    }

    fun onKeyboardHidden() {
        keyboardVisible = false
        if (session != null) scheduleIdleClose()
        scheduleRelayClose()
    }

    /** 熄屏时尽快安排关闭云中转（延迟 30 秒防误按电源键抖动），亮屏后补收 */
    fun onScreenOff() {
        if (!isEnabled()) return
        scheduleRelayClose()
    }

    /** 亮屏/解锁时恢复云中转并唤醒可能处于 5 分钟长休眠的后台循环 */
    fun onScreenOn() {
        if (!isEnabled()) return
        relayCloseJob?.cancel()
        relayCloseJob = null
        val now = System.currentTimeMillis()
        if (now - lastScreenOnWakeMs < 2_000L) return
        lastScreenOnWakeMs = now
        resetRelayBackoff()
        scope.launch {
            if (relayWanted() && hasInternet() && !relay.isConnected) ensureRelay()
            if (bgActive) bgWakeup.trySend(Unit)
        }
    }

    /** 本机复制了文字（由剪贴板监听调用；[force] 为 true 时表示用户在面板主动点复制，绕过防回传拦截） */
    fun onLocalText(text: String, force: Boolean = false) {
        if (text.isEmpty()) return
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (!isEnabled() || PrivateMode.active || bytes.size > MAX_LAN_ITEM) {
            // 点面板里的「复制」时在主线程上：读钥匙、算摘要、写文件都放到后台
            scope.launch { if (isPaired()) stamps.forget(textHashes("text/plain", bytes)) }
            return
        }
        publish("text/plain", bytes, force = force)
    }

    /** 本机复制了图片（由剪贴板监听调用；[force] 为 true 时表示用户在面板主动点复制，允许同步缓存/已同步图片并绕过防回传） */
    fun onLocalImage(uri: Uri, mime: String, force: Boolean = false) {
        // 收到的图片不再发回（自己的 FileProvider 里只有收来的和准备粘贴的图）
        if (!isEnabled() || PrivateMode.active) return
        if (!force && (uri == lastAppliedFileUri || uri.authority == "${app.packageName}.clipimage")) return
        scope.launch {
            val bytes = runCatching {
                app.contentResolver.openInputStream(uri)?.use { input ->
                    val buf = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(64 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(chunk)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_LAN_ITEM) return@use null
                        buf.write(chunk, 0, n)
                    }
                    buf.toByteArray()
                }
            }.getOrNull() ?: return@launch
            publish(mime, bytes, force = force)
        }
    }

    /** 刚收到并放进剪贴板的文件，避免监听到后又发回去 */
    @Volatile
    private var lastAppliedFileUri: Uri? = null

    /** 本机复制了文件（文件管理器等复制的 content:// 链接；由剪贴板监听调用） */
    fun onLocalFile(clip: ClipData) {
        if (!isEnabled() || PrivateMode.active) return
        val own = "${app.packageName}.clipimage"
        val uri = (0 until clip.itemCount).firstNotNullOfOrNull { clip.getItemAt(it).uri }
            ?.takeIf { it.scheme == "content" && it.authority != own && it != lastAppliedFileUri } ?: return
        scope.launch {
            runCatching {
                val cr = app.contentResolver
                var name: String? = null
                var size = -1L
                cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        name = c.getString(0)
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
                val fileName = safeFileName(name ?: return@launch)
                if (size > MAX_LAN_ITEM) {
                    setStatus("文件超过 16 MB，未同步")
                    return@launch
                }
                val mime = cr.getType(uri) ?: "application/octet-stream"
                val bytes = cr.openInputStream(uri)?.use { input ->
                    val buf = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(64 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(chunk)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_LAN_ITEM) return@use null
                        buf.write(chunk, 0, n)
                    }
                    buf.toByteArray()
                } ?: return@launch
                if (bytes.isEmpty()) return@launch
                publish(mime, bytes, fileName)
            }.onFailure { Timber.w(it, "clip sync: read file failed") }
        }
    }

    /** 只保留文件名本身，去掉路径与非法字符 */
    private fun safeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\x00-\\x1f<>:\"|?*]"), "_").trim().trimStart('.')
        return base.take(120).ifEmpty { "file" }
    }

    // ------------------------------------------------------------------ publish / receive

    private fun publish(mime: String, data: ByteArray, file: String? = null, force: Boolean = false) {
        val hash = contentHash(mime, data, file)
        if (shouldSuppressClipPublish(force, isSuppressed(hash), isOwnWrite())) return // 刚从别处收到并写入的内容，不再发回
        if (force) {
            suppressed.remove(hash)
            val appliedHash = sp.getString(PREF_APPLIED, null)?.substringBefore('|')
            if (appliedHash == hash) sp.edit().remove(PREF_APPLIED).apply()
        }
        if (!justSent.take(hash, android.os.SystemClock.elapsedRealtime()) && !force) return
        val item = newItem(mime, data, file)
        scope.launch { if (deliver(item) == null) justSent.forget(hash) } // 没发出去的，再复制一次要能重发
    }

    private fun contentHash(mime: String, data: ByteArray, file: String?) =
        if (file != null) hashOf("file", data) else hashOf(mime, data)

    private fun newItem(mime: String, data: ByteArray, file: String? = null, hist: Boolean = false): HistItem {
        val ts = gone.tsForCopy(contentHash(mime, data, file), System.currentTimeMillis())
        val item = HistItem(hex(ClipSyncCrypto.randomBytes(8)), mime, ts, data, file, hist)
        rememberSeen(item.id)
        addHistory(item)
        if (file == null && !mime.startsWith("image/")) stamps.note(textHashes(mime, data), ts)
        if (!hist) noteClipTs(item.ts)
        return item
    }

    /** 发给别的设备；返回经哪里送出去的，都不行时返回 null */
    private suspend fun deliver(item: HistItem): String? = deliverOnce(item).also {
        // WebDAV 只是排上队，真传上去了才算（见 scheduleDavPut）
        if (it != null && it != VIA_DAV) markDelivered(item)
        // 截图另有自己的补发（见 sendScreenshots）
        else if (!item.hist) outbox.put(item, lastClipTs(), System.currentTimeMillis())?.let { wait ->
            scope.launch {
                delay(wait)
                flushOutbox(due = true)
            }
        }
    }

    private fun markDelivered(item: HistItem) {
        markKnown(item)
        if (!item.hist) outbox.delivered(item)
    }

    private val flushMutex = Mutex()

    /**
     * 补发没发出去的最新一条。先把别处的内容收完再决定发不发：别的设备有更新的，旧的就不能盖过去。
     * [due] = 只在到了重试时间时才试（刚连上、换了网络时不用等）
     */
    private suspend fun flushOutbox(due: Boolean = false) {
        fun next(due: Boolean = false) = outbox.take(lastClipTs(), System.currentTimeMillis(), due)
        // 正在手动同步时由它负责
        if (outbox.isEmpty || !isEnabled() || PrivateMode.active || fetch != null) return
        if (!flushMutex.tryLock()) return
        try {
            next(due) ?: return
            val online = hasInternet()
            if (!online && !lanLikely()) return
            val s = ensureSession()
            if (s != null) withTimeoutOrNull(3_000L) { s.caughtUp.await() }
            val up = online && ensureRelay() && relay.awaitOpen()
            if (up) {
                withTimeoutOrNull(4_000L) { while (relay.isReplaying) delay(50) } ?: return
            } else if (s == null && online) pullDav(force = true)
            val item = next() ?: return
            Timber.i("clip sync: resend pending %s %dB", item.mime, item.data.size)
            deliver(item)
        } finally {
            flushMutex.unlock()
            if (!relayWanted()) scheduleRelayClose()
        }
    }

    private const val VIA_DAV = "WebDAV"

    private fun markKnown(item: HistItem) {
        if (!item.hist) markKnown(contentHash(item.mime, item.data, item.file))
    }

    private suspend fun deliverOnce(item: HistItem): String? {
        val what = if (item.hist) "截图" else ""
        // 局域网和云中转同时发，接收方按 id 去重
        val viaRelay = scope.async { relaySend(item) }
        val s = ensureSession()
        // 旧版电脑不认「只进历史」的内容，也不会回执
        if (s != null && (!item.hist || s.peerHist) && sendWithAck(s, clipMessage(s, item), item.id)) {
            Timber.i("clip sync: sent via lan %s %dB", item.mime, item.data.size)
            setStatus("${what}已同步到 ${s.peerName}（局域网）")
            relaySendShrunk(item) // 不在同一个 Wi-Fi 的设备也能收到大图
            if (!keyboardVisible) scheduleIdleClose()
            return s.peerName
        }
        if (viaRelay.await() || relaySendShrunk(item)) {
            Timber.i("clip sync: sent via relay %s %dB", item.mime, item.data.size)
            setStatus("${what}已通过云中转同步")
            return "云中转"
        }
        if (item.hist && s != null && s.alive) return null
        if (!hasInternet()) {
            setStatus(if (item.hist) "网络不可用，截图尚未同步" else "没有网络，刚才复制的等连上后补发")
            return null
        }
        if (SyncPlan.oneDriveOn()) {
            Timber.i("clip sync: lan unavailable, cloud put %s %dB", item.mime, item.data.size)
            return if (cloudPutClip(item)) "OneDrive" else null
        }
        Timber.i("clip sync: lan unavailable, queue dav put %s %dB", item.mime, item.data.size)
        scheduleDavPut(item)
        return if (creds() != null) VIA_DAV else null
    }

    // ------------------------------------------------------------------ 截图

    const val PREF_SHOTS = "ifb_sync_shots"
    private const val PREF_SHOT_TS = "ifb_clip_shot_ts"
    private val shotMutex = Mutex()

    private fun shotsOn() = isEnabled() && !PrivateMode.active && org.fcitx.fcitx5.android.ifboard.Features.clipSyncAvailable &&
        sp.getBoolean(PREF_SHOTS, true)

    /** 把还没发过的新截图（最近 30 分钟内）发给别的设备：进它们的剪贴板历史，不动正在用的剪贴板 */
    fun syncScreenshots() {
        if (shotsOn()) scope.launch { sendScreenshots() }
    }

    /** @return 送出去几张 */
    private suspend fun sendScreenshots(): Int {
        if (!shotsOn()) return 0
        var sent = 0
        shotMutex.withLock {
            val now = System.currentTimeMillis()
            // 第一次用只从现在开始，不把以前的截图翻出来发
            val last = sp.getLong(PREF_SHOT_TS, now - 90_000L)
            if (!sp.contains(PREF_SHOT_TS)) sp.edit().putLong(PREF_SHOT_TS, last).apply()
            val shots = org.fcitx.fcitx5.android.input.clipboard.ClipboardImages
                .screenshotsSince(app, maxOf(last, now - FRESH_MS), 5)
            for (shot in shots) {
                // 隐私模式里截的跳过
                val bytes = if (PrivateMode.covers(shot.timestamp)) null else readUri(shot.uri)
                if (bytes != null) {
                    val item = newItem(shot.mime, bytes, hist = true)
                    if (deliver(item) == null) {
                        // 一台设备都没连上：留着下次再发，历史里不占位置
                        synchronized(history) { history.remove(item) }
                        break
                    }
                }
                sp.edit().putLong(PREF_SHOT_TS, shot.timestamp).apply()
                if (bytes != null) sent++
            }
        }
        return sent
    }

    /** 读出内容；太大或读不了返回 null */
    private fun readUri(uri: Uri): ByteArray? = runCatching {
        app.contentResolver.openInputStream(uri)?.use { input ->
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(chunk)
                if (n <= 0) break
                if (buf.size() + n > MAX_LAN_ITEM) return@use null
                buf.write(chunk, 0, n)
            }
            buf.toByteArray().takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    // ------------------------------------------------------------------ 控制中心的「同步剪贴板」

    private class LocalClip(val mime: String, val data: ByteArray, val file: String?, val copiedAt: Long)

    /** 现在剪贴板里的内容；空的、读不到或太大时返回 null */
    private fun readLocalClip(): LocalClip? {
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clip = runCatching { cm.primaryClip }.getOrNull()?.takeIf { it.itemCount > 0 } ?: return null
        val at = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) clip.description.timestamp else System.currentTimeMillis()
        val first = clip.getItemAt(0)
        first.text?.toString()?.takeIf { it.isNotEmpty() }?.let {
            val b = it.toByteArray(Charsets.UTF_8)
            return if (b.size <= MAX_LAN_ITEM) LocalClip("text/plain", b, null, at) else null
        }
        val uri = first.uri?.takeIf { it.scheme == "content" } ?: return null
        val mime = app.contentResolver.getType(uri) ?: "application/octet-stream"
        val name = if (mime.startsWith("image/")) null else safeFileName(runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "file")
        return LocalClip(mime, readUri(uri) ?: return null, name, at)
    }

    /** 手动取内容时，把各条通道送来的先攒着，比过以后再决定要哪些 */
    private class Fetch(val got: ArrayList<Pair<ClipMessage, String>> = ArrayList()) {
        @Volatile var fromLan = false
        @Volatile var lastAt = 0L
    }

    @Volatile
    private var fetch: Fetch? = null

    private fun collect(m: ClipMessage, via: String): Boolean {
        val f = fetch ?: return false
        if (m.op != "clip" || m.str("from") == deviceId()) return false
        synchronized(f) { f.got += m to via }
        f.lastAt = android.os.SystemClock.elapsedRealtime()
        if (via == "局域网") f.fromLan = true
        return true
    }

    /** 别的设备最近复制的内容，从旧到新；一台都没连上时返回 null */
    private suspend fun fetchRecent(): List<Pair<ClipMessage, String>>? {
        lastLanFailMs = 0L
        bgLanFails = 0
        resetRelayBackoff()
        val f = Fetch()
        fetch = f
        val reached: Boolean
        try {
            val lan = scope.async {
                val s = ensureSession()
                s != null && s.ver >= 2 && send(s, ClipMessage.of("syncreq", "s" to s.s, "c" to s.c, "last" to "", "latest" to 1, "got" to gotIds()))
            }
            val up = cloudAccess() != null && if (relay.isConnected) {
                relay.syncOrReconnect()
                true
            } else ensureRelay() && relay.awaitOpen()
            val asked = lan.await()
            val begin = android.os.SystemClock.elapsedRealtime()
            while (true) {
                val now = android.os.SystemClock.elapsedRealtime()
                val waited = now - begin
                if (waited > 4_000L) break
                // 一次可能来好几条，最后一条到了稍等一下
                if (now - f.lastAt > 300L && (!up || !relay.isReplaying) && (!asked || f.fromLan || waited > 1_200L)) break
                delay(80)
            }
            if (!up && !asked) pullDav(force = true)
            // 中转没有应答，多半是连接已经断了
            reached = (up && !relay.isReplaying) || asked || (hasInternet() && (SyncPlan.oneDriveOn() || creds() != null))
        } finally {
            fetch = null
        }
        return if (!reached) null
        else synchronized(f) { f.got.distinctBy { it.first.str("id") }.sortedBy { it.first.long("ts") } }
            .filterNot { isGone(it.first) }
    }

    // 送达过或收到过的内容（哈希前 16 位），用来判断还有什么没同步
    private const val PREF_KNOWN = "ifb_clip_known"
    /** 从什么时候开始记的：更早复制的不知道送没送过，不翻出来发 */
    private const val PREF_KNOWN_SINCE = "ifb_clip_known_since"
    private const val KNOWN_SIZE = 240
    private const val MANUAL_WINDOW_MS = 24 * 60 * 60_000L

    private fun known(): Set<String> {
        if (!sp.contains(PREF_KNOWN_SINCE)) sp.edit().putLong(PREF_KNOWN_SINCE, System.currentTimeMillis()).apply()
        return sp.getString(PREF_KNOWN, null)?.split(',')?.toHashSet() ?: emptySet()
    }

    @Synchronized
    private fun markKnown(vararg hashes: String) {
        known()
        val old = sp.getString(PREF_KNOWN, null)?.split(',').orEmpty()
        val add = hashes.map { it.take(16) }.distinct()
        sp.edit().putString(PREF_KNOWN, ((old - add.toSet()) + add).takeLast(KNOWN_SIZE).joinToString(",")).apply()
    }

    private fun hashOfRemote(m: ClipMessage) =
        contentHash(m.str("mime") ?: "text/plain", m.body, m.str("file")).take(16)

    private val clips get() = org.fcitx.fcitx5.android.data.clipboard.ClipboardManager

    /** 只放进剪贴板历史，不换掉正在用的那条 */
    private suspend fun storeQuietly(m: ClipMessage) {
        val id = m.str("id") ?: return
        val mime = m.str("mime") ?: "text/plain"
        rememberSeen(id)
        noteKeep(m)
        val file = m.str("file")?.let { safeFileName(it) }
        runCatching {
            when {
                imageMime(mime, file) != null -> receiveImage(id, imageMime(mime, file) ?: mime, m.body, file)
                file != null -> saveFile(id, file, mime, m.body)
                else -> {
                    noteRemoteText(mime, m)
                    clips.addText(String(m.body, Charsets.UTF_8), m.long("ts"))
                }
            }
            markKnown(hashOfRemote(m))
            if (file != null) markGot(id) // 不记的话，下次连上电脑又会补发一遍
        }.onFailure { Timber.w(it, "clip sync: store failed") }
    }

    /**
     * 检查还有什么没同步：别处有、这边没有的收过来，这边有、没传出去的传过去。
     * 完了以后每台设备剪贴板里都是最新的那条，其余的在历史里。
     * @return 给用户看的结果
     */
    suspend fun syncClipboard(): String = kotlinx.coroutines.withContext(Dispatchers.IO) {
        PinSync.check()
        val since = maxOf(System.currentTimeMillis() - MANUAL_WINDOW_MS, sp.getLong(PREF_KNOWN_SINCE, System.currentTimeMillis()))
        val got = fetchRecent() ?: return@withContext if (hasInternet()) "没连上其他设备" else "现在没有网络"
        val shots = sendScreenshots()

        val clip = readLocalClip()?.let { c ->
            if (c.mime == "text/plain" && c.file == null)
                LocalClip(c.mime, clips.cleaned(String(c.data, Charsets.UTF_8)).toByteArray(Charsets.UTF_8), null, c.copiedAt)
            else c
        }
        val clipHash = clip?.let { contentHash(it.mime, it.data, it.file).take(16) }
        // 从别处收来的内容按它原来的时间算，不然总显得比别的设备新
        val applied = sp.getString(PREF_APPLIED, null)?.split('|')
        val clipAt = if (clipHash != null && applied?.getOrNull(0)?.take(16) == clipHash) {
            markKnown(clipHash)
            applied.getOrNull(1)?.toLongOrNull() ?: 0L
        } else clip?.copiedAt ?: 0L

        val texts = clips.recentTexts(since, HISTORY_SIZE).map { e ->
            LocalClip("text/plain", e.text.toByteArray(Charsets.UTF_8), null, e.timestamp)
        }.filter { it.data.size <= MAX_LAN_ITEM }
        val local = texts + listOfNotNull(clip)
        val plan = ClipDiff.plan(
            remote = got.map { ClipDiff.Entry(hashOfRemote(it.first), it.first.long("ts")) },
            local = local.map {
                val h = contentHash(it.mime, it.data, it.file).take(16)
                ClipDiff.Entry(h, if (h == clipHash) clipAt else it.copiedAt)
            },
            clip = clipHash?.let { ClipDiff.Entry(it, clipAt) },
            known = known()
        )

        for ((n, i) in plan.pull.withIndex()) {
            val (m, via) = got[i]
            if (plan.useRemote && n == plan.pull.lastIndex) applyRemote(m, via, force = true) else storeQuietly(m)
        }
        val pushed = plan.push.map { i ->
            val item = newItem(local[i].mime, local[i].data, local[i].file)
            deliver(item).also { delay(250) } to item
        }
        if (pushed.any { it.first == VIA_DAV }) davPutJob?.join()
        val done = known()
        val sent = pushed.count { (_, it) -> contentHash(it.mime, it.data, it.file).take(16) in done }
        // 刚才传的都比别处最新的那条旧：把最新的再放回去，免得别的设备停在旧内容上
        if (sent > 0 && plan.useRemote) got[plan.pull.last()].first.let { m ->
            deliver(newItem(m.str("mime") ?: "text/plain", m.body, m.str("file")))
        }
        val total = sent + shots
        when {
            plan.push.isNotEmpty() && total == 0 && plan.pull.isEmpty() -> "没连上其他设备"
            clip == null && total == 0 && plan.pull.isEmpty() && !org.fcitx.fcitx5.android.utils.InputMethodUtil.isSelected() ->
                "把 Ifboard 设为当前输入法后才能读剪贴板"
            else -> ClipDiff.summary(plan.pull.size, total)
        }
    }

    // ------------------------------------------------------------------ 粘贴并删除

    private const val PREF_GONE = "ifb_clip_gone"
    private val gone by lazy {
        ClipGone(sp.getString(PREF_GONE, null)) { sp.edit().putString(PREF_GONE, it).apply() }
    }

    /** 历史里去掉了跟踪参数的内容 → 对方发来时的样子（都是哈希）：删的时候两种写法都要说到 */
    private val originals = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 40
    }

    /** 每条文字在设备之间传的时间，删除时和它比 */
    private const val PREF_STAMPS = "ifb_clip_stamps"
    private val stamps by lazy {
        ClipStamps(sp.getString(PREF_STAMPS, null)) { sp.edit().putString(PREF_STAMPS, it).apply() }
    }

    /** 存进历史时可能去掉了网址里的跟踪参数：原来的和存下的两种写法 */
    private fun textHashes(mime: String, body: ByteArray): List<String> = listOf(
        contentHash(mime, body, null),
        contentHash(mime, clips.cleaned(String(body, Charsets.UTF_8)).toByteArray(Charsets.UTF_8), null)
    ).distinct()

    /** 收到一条文字：两种写法都算收过 */
    private fun noteRemoteText(mime: String, m: ClipMessage) {
        val hashes = textHashes(mime, m.body)
        markKnown(*hashes.toTypedArray())
        if (hashes.size > 1) synchronized(originals) { originals[hashes[1]] = hashes[0] }
        stamps.note(hashes, m.long("ts"))
    }

    /** 传上网盘、还在上面的内容 */
    private const val PREF_DAV_HASHES = "ifb_clip_dav_hashes"
    private var davHashes: Set<String>
        get() = sp.getStringSet(PREF_DAV_HASHES, null).orEmpty()
        set(v) = sp.edit().putStringSet(PREF_DAV_HASHES, v).apply()

    /** 传上 OneDrive 的内容编号 → 哈希 */
    private val cloudPuts = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 20
    }

    /** 本机传上 OneDrive 的那份也删掉，不等它过期 */
    private suspend fun cloudErase(list: List<ClipGone.Entry>) {
        val ids = synchronized(cloudPuts) {
            cloudPuts.filterValues { h -> list.any { it.hash == ClipGone.key(h) } }.keys.toSet().onEach { cloudPuts.remove(it) }
        }
        if (ids.isEmpty()) return
        runCatching {
            CloudDrive.list("ev").filter { it.name.removeSuffix(".ifb").substringAfterLast('_') in ids }
                .forEach { CloudDrive.delete(it.id) }
        }.onFailure { Timber.w(it, "clip sync: cloud erase failed") }
    }

    /** 中转替本机留着的最后一条 */
    @Volatile
    private var lastRelayHash: String? = null

    /** 删除的消息还没发给中转，连上再发 */
    @Volatile
    private var gonePending = false

    private fun hashesOf(text: String): List<String> {
        val hash = hashOf("text/plain", text.toByteArray(Charsets.UTF_8))
        return listOfNotNull(hash, synchronized(originals) { originals[hash] })
    }

    private fun isGone(m: ClipMessage) =
        gone.covers(contentHash(m.str("mime") ?: "text/plain", m.body, m.str("file")), m.long("ts"))

    /** 用户在本机「粘贴并删除」了 [text]（本机的记录由 ClipboardManager 删）：告诉别的设备也删掉 */
    fun onErased(text: String) {
        if (!isPaired()) return
        val now = System.currentTimeMillis()
        val hashes = hashesOf(text)
        // 内容可能是钟比较快的设备发来的，删除的时间不能比它早
        val fresh = gone.add(hashes, maxOf(now, lastClipTs(), stamps.of(hashes) ?: 0L), now)
        if (fresh.isEmpty()) return
        forgetGone(fresh)
        if (isEnabled()) scope.launch { sendGone(fresh) }
    }

    /** 不再补发删掉的内容；返回里面有没有还放在网盘或中转上的 */
    private fun forgetGone(list: List<ClipGone.Entry>) {
        fun hit(it: HistItem) = gone.covers(contentHash(it.mime, it.data, it.file), it.ts)
        synchronized(history) {
            history.filter(::hit).forEach {
                history.remove(it)
                historyBytes -= it.data.size
            }
        }
        outbox.dropIf(::hit)
        if (lastRelayText?.let(::hit) == true) lastRelayText = null
        justSent.forget()
        list.forEach { markKnown(it.hash) } // 手动同步时不再当成「没传过的」
    }

    private fun goneMessage() = ClipMessage.of(
        "gone", "ts" to System.currentTimeMillis(), "from" to deviceId(), "name" to deviceLabel(), "gone" to gone.encode()
    )

    /** 把删除的消息送出去：局域网、中转都发，都不通就放到网盘上；全都不行时等连上再说 */
    private suspend fun sendGone(list: List<ClipGone.Entry>) {
        gonePending = true
        val viaRelay = scope.async { relaySendGone() }
        val s = ensureSession()
        val viaLan = s != null && send(
            s, ClipMessage.of("gone", "s" to s.s, "c" to s.c, "from" to deviceId(), "gone" to gone.encode())
        )
        val relayed = viaRelay.await()
        val onDav = list.any { e -> davHashes.any { ClipGone.key(it) == e.hash } }
        if (hasInternet()) {
            if (SyncPlan.oneDriveOn()) {
                cloudErase(list)
                if (!viaLan && !relayed) cloudPutGone()
            } else if (onDav || (!viaLan && !relayed)) putDavBatch(null)
        }
        Timber.i("clip sync: erased, told lan=%s relay=%s", viaLan, relayed)
        if (!keyboardVisible) scheduleIdleClose()
        if (!relayWanted()) scheduleRelayClose()
    }

    /** 发给中转，顺便盖掉它替本机留着的那条 */
    private suspend fun relaySendGone(): Boolean {
        if (!ensureRelay() || !relay.awaitOpen()) return false
        val k = keys() ?: return false
        if (!relay.send(ClipSyncCrypto.seal(k.enc, goneMessage().encode()))) return false
        gonePending = false
        lastRelayHash = null
        // 中转只留最后一条：正在用的文字补回去，晚上线的设备才拿得到（里面也带着删除的消息）
        lastRelayText?.takeIf { System.currentTimeMillis() - it.ts < FRESH_MS }?.let { relaySendOne(it) }
        return true
    }

    /** 别的设备说有内容删掉了：本机照着删 */
    private fun noteGone(m: ClipMessage) {
        val fresh = gone.merge(m.str("gone"), System.currentTimeMillis())
        if (fresh.isEmpty()) return
        forgetGone(fresh)
        val keys = fresh.map { it.hash }.toSet()
        scope.launch {
            clips.eraseWhere { text, ts -> stamps.erased(hashesOf(text), ts, fresh) }
            // 中转或网盘上本机留的那份也要盖掉
            if (lastRelayHash?.let { ClipGone.key(it) in keys } == true) {
                relaySendGone()
                if (!relayWanted()) scheduleRelayClose()
            }
            if (SyncPlan.oneDriveOn()) cloudErase(fresh)
            else if (davHashes.any { ClipGone.key(it) in keys }) putDavBatch(null)
        }
    }

    private suspend fun cloudPutGone() {
        val keys = keys() ?: return
        runCatching {
            val id = hex(ClipSyncCrypto.randomBytes(8))
            CloudDrive.upload("ev/" + eventName(System.currentTimeMillis(), deviceId(), id), ClipSyncCrypto.seal(keys.enc, goneMessage().encode()))
        }.onFailure { Timber.w(it, "clip sync: cloud gone failed") }
    }

    /** 最近一次从别的设备收来的内容：「哈希|它的时间」 */
    private const val PREF_APPLIED = "ifb_clip_applied"

    // ------------------------------------------------------------------ 固定条目

    internal fun pinKey(): ByteArray? = keys()?.enc

    /** 固定条目变了：连着（或连得上）电脑就直接发过去，由电脑转给同一网络里的其他设备 */
    internal suspend fun sendPins(json: ByteArray) {
        val s = ensureSession() ?: return
        if (s.peerPins != null) send(s, ClipMessage.of("pins", "s" to s.s, "c" to s.c, body = json))
        if (!keyboardVisible) scheduleIdleClose()
    }

    /** 发送并等待对方回执；超时视为连接已死（例如刚从 Wi-Fi 切到流量），断开以便改走网盘 */
    private suspend fun sendWithAck(s: Session, m: ClipMessage, id: String): Boolean {
        val ack = CompletableDeferred<Unit>()
        pendingAcks[id] = ack
        try {
            if (!send(s, m)) return false
            if (withTimeoutOrNull(ACK_TIMEOUT_MS) { ack.await() } != null) return true
            Timber.i("clip sync: no ack in %dms, drop lan session", ACK_TIMEOUT_MS)
            dropSession(s)
            return false
        } finally {
            pendingAcks.remove(id)
        }
    }

    /** 电脑上一次复制的几个文件里收到过哪些：没说的那几个电脑会补发 */
    private const val PREF_GOT = "ifb_clip_got"
    private const val GOT_SIZE = 60

    private fun gotIds(): String = sp.getString(PREF_GOT, null).orEmpty()

    @Synchronized
    private fun markGot(id: String) {
        val old = gotIds().split(',').filter { it.isNotEmpty() && it != id }
        sp.edit().putString(PREF_GOT, (old + id).takeLast(GOT_SIZE).joinToString(",")).apply()
    }

    /** [force]：手动同步挑中了这条，要放进剪贴板 */
    private fun applyRemote(m: ClipMessage, via: String, force: Boolean = false) {
        if (!org.fcitx.fcitx5.android.ifboard.Features.clipboardAvailable) return
        // 隐私模式不收；自己去点「取回」的照收
        if (PrivateMode.active && !force) return
        val id = m.str("id") ?: return
        val mime = m.str("mime") ?: "text/plain"
        val body = m.body
        if (body.isEmpty() || body.size > MAX_LAN_ITEM) return
        if (!rememberSeen(id) && !force) return
        if (isGone(m)) return
        if (m.op == "hist") {
            applyScreenshot(m, id, mime, via)
            return
        }
        noteKeep(m)
        // 一次复制了好几个文件，这个不是最后一个：收好就行，剪贴板留给最后一个
        val quiet = m.long("quiet") == 1L && !force
        if (!quiet) noteClipTs(m.long("ts"))
        val from = m.str("from")
        if (from != null && from != deviceId()) sp.edit().putString(PREF_LAST_PC, id).apply()
        val name = m.str("name") ?: "电脑"
        val file = m.str("file")?.let { safeFileName(it) }
        val hash = contentHash(mime, body, file)
        if (!quiet) sp.edit().putString(PREF_APPLIED, "$hash|${m.long("ts")}").apply()
        if (file == null && !mime.startsWith("image/")) noteRemoteText(mime, m) else markKnown(hash)
        val image = imageMime(mime, file)
        // 图片文件从剪贴板读回来时按图片算，那种写法也要认得
        if (file != null && image != null) markKnown(contentHash(image, body, null))
        val toAlbum = image != null && savesImages()
        val clip: ClipData = if (image != null) {
            val uri = runCatching { receiveImage(id, image, body, file) }.getOrElse {
                Timber.w(it, "clip sync: save image failed"); return
            }
            lastAppliedFileUri = uri
            ClipData.newUri(app.contentResolver, file ?: "image", uri)
        } else if (file != null) {
            val uri = runCatching { saveFile(id, file, mime, body) }.getOrElse {
                Timber.w(it, "clip sync: save file failed"); return
            }
            lastAppliedFileUri = uri
            ClipData.newUri(app.contentResolver, file, uri)
        } else {
            ClipData.newPlainText("Ifboard", String(body, Charsets.UTF_8))
        }
        if (file != null) markGot(id)
        if (quiet) {
            Timber.i("clip sync: stored %s %dB via %s", mime, body.size, via)
            setStatus("已收到 $name 的${if (image != null) "图片" else "文件 $file（已存到 下载/Ifboard）"}（$via）")
            return
        }
        main.post {
            runCatching {
                suppressed[hash] = android.os.SystemClock.elapsedRealtime() + 10_000L
                justSent.forget() // 剪贴板已经换成别处来的内容，再复制原来那条要照常发
                val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(clip)
                wroteAt = System.currentTimeMillis()
                // 开着的面板把剪贴板里的图排在最前，换了要重排
                if (image != null) org.fcitx.fcitx5.android.input.clipboard.Screenshots.onChanged?.invoke()
                Timber.i("clip sync: applied %s %dB via %s", mime, body.size, via)
                val kind = when {
                    toAlbum -> "图片（已存到 下载/Ifboard）"
                    image != null -> "图片"
                    file != null -> "文件 $file（已存到 下载/Ifboard）"
                    else -> "文字"
                }
                setStatus("已收到 $name 的$kind（$via）")
            }.onFailure { Timber.w(it, "clip sync: setPrimaryClip failed") }
        }
    }

    private fun keepImage(m: ClipMessage, id: String, mime: String) {
        val f = imageFile("shot_", id, mime)
        f.writeBytes(m.body)
        f.setLastModified(m.long("ts").takeIf { it > 0 } ?: System.currentTimeMillis())
    }

    /** 别的手机的截图：只放进剪贴板面板的图片里 */
    private fun applyScreenshot(m: ClipMessage, id: String, mime: String, via: String) {
        if (!sp.getBoolean(PREF_SHOTS, true) || !mime.startsWith("image/")) return
        runCatching {
            keepImage(m, id, mime)
            setStatus("已收到 ${m.str("name") ?: "其他设备"} 的截图（$via）")
        }.onFailure { Timber.w(it, "clip sync: save screenshot failed") }
    }

    /**
     * 收到的文件存到「下载/Ifboard」（Android 10 起无需存储权限），剪贴板里放它的链接，
     * 可直接在聊天框或文件管理器里粘贴；Android 9 及以下存到缓存目录。
     */
    private fun saveFile(id: String, file: String, mime: String, body: ByteArray): Uri {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cr = app.contentResolver
            val values = android.content.ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_DOWNLOADS}/Ifboard")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert failed")
            try {
                cr.openOutputStream(uri)?.use { it.write(body) } ?: error("open output failed")
                cr.update(uri, android.content.ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                cr.delete(uri, null, null)
                throw e
            }
            return uri
        }
        val dir = File(app.cacheDir, "clip_images/files_$id").apply { mkdirs() }
        val f = File(dir, file)
        f.writeBytes(body)
        return FileProvider.getUriForFile(app, "${app.packageName}.clipimage", f)
    }

    /** 收到的图片要不要另存一份到「下载/Ifboard」（相册里看得到）；默认不存，只放进剪贴板 */
    const val PREF_SAVE_IMAGES = "ifb_sync_save_images"

    /** 安卓 9 及以下存不进公共的下载文件夹 */
    val canSaveImages get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /**
     * 收到的是图片时返回它的类型，否则 null。电脑认不出的图片文件（heic、bmp 等）按扩展名补认；
     * psd、svg 这类不是照片的图片文件仍当普通文件收。
     */
    private fun imageMime(mime: String, file: String?): String? {
        if (file == null) return mime.takeIf { it.startsWith("image/") }
        val byName = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(file.substringAfterLast('.', "").lowercase())
        return listOfNotNull(mime, byName).firstOrNull { it in PHOTO_TYPES }
    }

    private val PHOTO_TYPES = setOf(
        "image/jpeg", "image/png", "image/gif", "image/webp", "image/heic", "image/heif",
        "image/avif", "image/bmp", "image/x-ms-bmp"
    )

    private fun savesImages() = canSaveImages && sp.getBoolean(PREF_SAVE_IMAGES, false)

    private fun imageExt(mime: String) = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "png"

    private fun imageName(mime: String) =
        "图片_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ROOT).format(java.util.Date())}.${imageExt(mime)}"

    /** 收到一张图片：放进剪贴板面板，开了「存到相册」再另存一份；返回可以粘贴的链接 */
    private fun receiveImage(id: String, mime: String, body: ByteArray, name: String?): Uri {
        if (savesImages()) runCatching { saveFile(id, name ?: imageName(mime), mime, body) }
            .onFailure { Timber.w(it, "clip sync: save to album failed") }
        return saveImage(id, mime, body, name).also {
            pruneSyncedImages()
            main.post { org.fcitx.fcitx5.android.input.clipboard.Screenshots.onChanged?.invoke() }
        }
    }

    private const val PREF_KEEP_IMAGES = "ifb_sync_keep_images"

    /** 电脑每次都带着它那边的「一次最多同步几个」，面板跟着留这么多张 */
    private fun noteKeep(m: ClipMessage) {
        if (m.long("keep") > 0) sp.edit().putInt(PREF_KEEP_IMAGES, SyncedImage.keepCount(m.long("keep"))).apply()
    }

    /** 剪贴板面板里的同步图片，从新到旧；超过一天的不算 */
    fun syncedImages(): List<Pair<File, Long>> {
        val dir = File(app.cacheDir, "clip_images")
        return newestSynced(dir).mapNotNull { name ->
            val f = File(dir, name)
            (if (f.isDirectory) f.listFiles()?.firstOrNull() else f)?.let { it to SyncedImage.timeOf(name) }
        }
    }

    private fun newestSynced(dir: File): List<String> = SyncedImage.newest(
        dir.list { _, n -> n.startsWith(SyncedImage.PREFIX) }?.toList().orEmpty(),
        System.currentTimeMillis() - 24L * 60 * 60 * 1000,
        sp.getInt(PREF_KEEP_IMAGES, SyncedImage.MIN_KEEP)
    )

    /** 超出张数的旧图删掉。一分钟内的先留着：别的应用可能正在读 */
    private fun pruneSyncedImages() {
        val dir = File(app.cacheDir, "clip_images")
        val keep = newestSynced(dir).toSet()
        val before = System.currentTimeMillis() - 60_000L
        dir.listFiles { f ->
            f.name.startsWith(SyncedImage.PREFIX) && f.name !in keep && f.lastModified() < before
        }?.forEach { it.deleteRecursively() }
    }

    /** 只供粘贴的图片，放在应用自己的缓存里；[name] 是原来的文件名，粘贴成文件时还用它 */
    private fun saveImage(id: String, mime: String, body: ByteArray, name: String?): Uri {
        val at = synchronized(this) { maxOf(System.currentTimeMillis(), lastImageAt + 1).also { lastImageAt = it } }
        val key = SyncedImage.key(hashOf("image", body), at, id)
        // 别的应用按扩展名认类型：认不出是图片的扩展名就换成按类型起的名字
        val keep = name?.takeIf {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.substringAfterLast('.', "").lowercase())
                ?.startsWith("image/") == true
        }
        val file = if (keep == null) File(imageCache(SyncedImage.PREFIX), "$key.${imageExt(mime)}")
        else File(File(imageCache(SyncedImage.PREFIX), key).apply { mkdirs() }, keep)
        file.writeBytes(body)
        return FileProvider.getUriForFile(app, "${app.packageName}.clipimage", file)
    }

    private var lastImageAt = 0L

    /** 这个链接是不是别的设备同步来的图片（[saveImage] 存的） */
    fun isSyncedImage(uri: Uri): Boolean =
        uri.authority == "${app.packageName}.clipimage" && SyncedImage.isPath(uri.pathSegments)

    private fun imageFile(prefix: String, id: String, mime: String): File =
        File(imageCache(prefix), "$prefix${id.filter { it.isLetterOrDigit() }}.${imageExt(mime)}")

    /** 放图片的缓存文件夹，顺手清掉同类里超过一天的 */
    private fun imageCache(prefix: String): File {
        val dir = File(app.cacheDir, "clip_images").apply { mkdirs() }
        val expire = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        dir.listFiles()?.forEach { if (it.name.startsWith(prefix) && it.lastModified() < expire) it.deleteRecursively() }
        return dir
    }

    // ------------------------------------------------------------------ Cloudflare 中转

    /** 两种中继各存各的地址，切换方式后只连接当前选择的服务器。 */
    fun relayUrl(): String? = when (SyncPlan.method()) {
        SyncPlan.Method.Cloudflare -> ClipRelay.normalize(sp.getString(PREF_RELAY_URL, null))
        SyncPlan.Method.SelfHosted -> ClipRelay.normalize(sp.getString(PREF_SELF_HOSTED_URL, null))
        else -> null
    }

    fun isRelayConnected(): Boolean = relay.isConnected

    /** 词库 / 设置走 Cloudflare 文件存储所需的一切；没填中转地址或没配对时为 null */
    data class CloudAccess(val baseUrl: String, val room: String, val store: ByteArray, val token: String, val dev: String)

    fun cloudAccess(): CloudAccess? {
        val base = relayUrl() ?: return null
        val k = keys() ?: return null
        val https = base.replaceFirst("wss://", "https://").replaceFirst("ws://", "http://")
        return CloudAccess(https, k.room, k.store, k.token, deviceId())
    }

    /** 设置里改了中转地址 */
    fun onRelayConfigChanged() {
        lastCardReadMs = 0L
        resetRelayBackoff()
        relay.close()
        if (isEnabled() && relayWanted() && hasInternet()) ensureRelay()
    }

    private fun resetRelayBackoff() {
        relayFailCount = 0
        relayReconnectJob?.cancel()
        relayReconnectJob = null
    }

    private fun scheduleRelayReconnect() {
        val attempt = relayFailCount
        relayFailCount = (attempt + 1).coerceAtMost(6)
        val backoffMs = (RELAY_RECONNECT_BASE_MS shl attempt.coerceAtMost(5))
            .coerceAtMost(RELAY_RECONNECT_MAX_MS)
        relayReconnectJob?.cancel()
        relayReconnectJob = scope.launch {
            delay(backoffMs)
            if (isEnabled() && relayWanted() && hasInternet() && !relay.isConnected) {
                ensureRelay()
            }
        }
    }

    /** 需要保持中转连接：键盘开着、正在传文件，或后台同步开着且亮屏（熄屏时断开省电，亮屏后补收） */
    private fun relayWanted(): Boolean =
        isEnabled() && (keyboardVisible || activeTransfers.get() > 0 || System.currentTimeMillis() < holdUntilMs || (bgActive && screenOn()))

    /** 连上中转（地址或房间变了会重连）；没设置地址或未配对返回 false */
    private fun ensureRelay(): Boolean {
        if (!isEnabled()) return false
        val base = relayUrl() ?: run { relay.close(); return false }
        val k = keys() ?: return false
        relay.ensure(base, k.room, deviceId())
        return true
    }

    private fun scheduleRelayClose() {
        relayCloseJob?.cancel()
        relayCloseJob = null
        if (keyboardVisible || activeTransfers.get() > 0 || (bgActive && screenOn())) return
        val hold = holdUntilMs
        if (hold == Long.MAX_VALUE) return
        val waitMs = maxOf(IDLE_CLOSE_MS, (hold - System.currentTimeMillis()).coerceAtLeast(0L))
        relayCloseJob = scope.launch {
            delay(waitMs)
            if (!relayWanted()) {
                resetRelayBackoff()
                relay.close()
            }
        }
    }

    private const val RELAY_ITEM_MAX = ClipRelay.MAX_MSG - 4096

    /** 中转替每台设备留着最后一条，给晚点上线的设备。截图发完要把文字补回去，不然文字就被挤掉了 */
    @Volatile
    private var lastRelayText: HistItem? = null

    /** 装不进中转的图片压小了再发；不是图片、压不下来或没设中转返回 false */
    private suspend fun relaySendShrunk(item: HistItem): Boolean {
        if (item.file != null || !item.mime.startsWith("image/") || item.data.size <= RELAY_ITEM_MAX) return false
        if (relayUrl() == null) return false
        val small = shrinkImage(item.data, RELAY_ITEM_MAX) ?: return false
        return relaySend(HistItem(item.id, "image/jpeg", item.ts, small, null, item.hist))
    }

    private suspend fun relaySend(item: HistItem): Boolean {
        val ok = relaySendOne(item)
        if (!ok) return false
        if (!item.hist) lastRelayText = item.takeIf { it.data.size <= 64 * 1024 }
        else lastRelayText?.takeIf { System.currentTimeMillis() - it.ts < FRESH_MS }?.let { relaySendOne(it) }
        return true
    }

    private suspend fun relaySendOne(item: HistItem): Boolean {
        if (item.data.size > RELAY_ITEM_MAX) return false // 留出信封开销；大内容走局域网或网盘
        if (!ensureRelay() || !relay.awaitOpen()) return false
        val k = keys() ?: return false
        val m = ClipMessage.of(
            item.op, "id" to item.id, "mime" to item.mime, "ts" to item.ts, "from" to deviceId(), "name" to deviceLabel(),
            "file" to item.file, "gone" to gone.encode().ifEmpty { null }, body = item.data
        )
        return relay.send(ClipSyncCrypto.seal(k.enc, m.encode())).also {
            if (it) lastRelayHash = contentHash(item.mime, item.data, item.file)
        }
    }

    /** clip = 放进剪贴板；hist = 只进剪贴板历史（旧版不认，会直接忽略） */
    private val CLIP_OPS = setOf("clip", "hist")

    private fun onRelayMessage(bytes: ByteArray, replay: Boolean) {
        val k = keys() ?: return
        val m = ClipSyncCrypto.open(k.enc, bytes)?.let { ClipMessage.decode(it) } ?: return
        if (m.str("from") == deviceId()) return
        noteGone(m)
        if (m.op !in CLIP_OPS || collect(m, "云中转")) return
        val ts = m.long("ts")
        if (System.currentTimeMillis() - ts > FRESH_MS) return
        if (m.op == "hist") return applyRemote(m, "云中转")
        // 刚连上时补发的是各设备的「最后一条」：比本机剪贴板旧就不要盖掉
        if (replay && m.long("quiet") != 1L && ts <= sp.getLong(PREF_LAST_CLIP_TS, 0L)) {
            m.str("id")?.let { rememberSeen(it) }
            return
        }
        applyRemote(m, "云中转")
    }

    private fun lastClipTs() = sp.getLong(PREF_LAST_CLIP_TS, 0L)

    private fun noteClipTs(ts: Long) {
        if (ts > lastClipTs()) sp.edit().putLong(PREF_LAST_CLIP_TS, ts).apply()
    }

    // ------------------------------------------------------------------ LAN session

    private suspend fun ensureSession(): Session? = connectMutex.withLock {
        if (!isEnabled()) return null
        session?.let { s ->
            if (s.alive && System.currentTimeMillis() - s.lastRecvMs < STALE_MS) return s
            // 连接在电脑那边早已断开（例如走 Tailscale / 切网后），手机这边写入不报错：丢掉重连
            Timber.i("clip sync: stale lan session, reconnect")
            dropSession(s)
        }
        val keys = keys() ?: run {
            setStatus("需要先设置配对码（Ifboard 设置 → 剪贴板同步配对）")
            return null
        }
        registerNetworkCallback()
        // 只有移动数据：电脑不可能在同一局域网，不发广播、不白等连接超时
        if (!lanLikely()) {
            if (session == null) noteNoLan()
            return null
        }
        val net = currentNetKey()
        // 刚在同一网络下找过且失败：短时间内不再重复尝试局域网
        if (net == lastLanFailNet && System.currentTimeMillis() - lastLanFailMs < LAN_RETRY_MS) return null
        val cached = sp.getString(PREF_PC_ADDRS, null)?.split(',')?.mapNotNull { parseAddr(it) }.orEmpty()
        val s = tryConnectAll(cached, keys)
            ?: tryConnectAll(discover(keys), keys)
            // 广播到不了（例如手机在另一层路由器后面）：用电脑写在网盘里的地址直连
            ?: tryConnectAll(fetchPeerAddrs(keys), keys)
        if (!isEnabled()) {
            // 找电脑的这几秒里用户关掉了同步：刚连上的也要断开
            s?.let { dropSession(it, byUser = true) }
            unregisterNetworkCallback()
            setStatus("未开启")
            return null
        }
        if (s != null) {
            Timber.i("clip sync: lan connected")
            lastLanFailMs = 0L
            bgLanFails = 0
            // 连上时键盘可能已经收起：同样按时断开，避免心跳把连接一直挂着
            if (!keyboardVisible) scheduleIdleClose()
            return s
        }
        lastLanFailMs = System.currentTimeMillis()
        lastLanFailNet = net
        bgLanFails++
        Timber.i("clip sync: pc not reachable on this network")
        noteNoLan()
        markAway(keys)
        null
    }

    /** 网络切换（Wi-Fi ⇄ 流量）时立刻丢弃旧连接、清除退避，下次操作重新寻找电脑 */
    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var current: android.net.Network? = null
            private var initialized = false
            override fun onAvailable(network: android.net.Network) {
                val prev = current
                current = network
                if (!initialized) {
                    initialized = true
                    return
                }
                if (prev != network) onNetworkChanged(available = true)
            }

            override fun onLost(network: android.net.Network) {
                if (current == network) {
                    current = null
                    onNetworkChanged(available = false)
                }
            }
        }
        runCatching {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(cb)
        }
    }

    private fun onNetworkChanged(available: Boolean) {
        Timber.i("clip sync: network changed (available=%s), reset lan session", available)
        lastLanFailMs = 0L
        bgLanFails = 0
        lastAwayMark = 0L // 换了网络：若找不到电脑，立刻重新告诉电脑「我不在局域网」
        resetRelayBackoff()
        session?.let { dropSession(it, byUser = true) }
        // 中转连接绑在旧网络上，切网后多半已死：先关闭；有可用网络再重连
        relay.close()
        if (!available || !isEnabled()) return
        val online = hasInternet()
        if (online && relayWanted()) ensureRelay()
        if (bgActive) bgWakeup.trySend(Unit)
        if (keyboardVisible) scope.launch {
            if (ensureSession() == null && online) pullDav(force = true)
        }
        if (!outbox.isEmpty) scope.launch {
            delay(1_500L) // 刚换网时地址常常还没拿到
            flushOutbox()
        }
    }

    /** 当前网络的标识（换了 Wi-Fi / 切到移动数据时立即重新尝试局域网） */
    private fun currentNetKey(): String? = runCatching {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = cm.activeNetwork ?: return null
        val lp = cm.getLinkProperties(n)
        "${n}|${lp?.interfaceName}|${lp?.linkAddresses?.joinToString()}"
    }.getOrNull()

    /**
     * 告诉电脑「我现在不在局域网」：电脑只有看到这个标记，才把复制内容经网盘中转，
     * 手机在家时电脑每次复制都不必上传网盘。标记只含时间戳，同样加密。
     */
    private fun markAway(keys: ClipSyncKeys) {
        if (SyncPlan.oneDriveOn()) return
        val c = creds() ?: return
        val now = System.currentTimeMillis()
        if (now - lastAwayMark < AWAY_MARK_MS) return
        lastAwayMark = now
        awayJob = scope.launch {
            val sealed = ClipSyncCrypto.seal(keys.enc, ClipMessage.of("away", "ts" to now, "from" to deviceId()).encode())
            davMutex.withLock {
                runCatching {
                    val dav = IfboardSync.Dav(c.url, c.user, c.pass)
                    putWithFallback(dav, c, "away-${deviceId()}.dat", sealed)
                    Timber.i("clip sync: away mark written")
                }.onFailure {
                    lastAwayMark = 0L
                    Timber.w(it, "clip sync: away mark failed")
                }
            }
            // 电脑最多 20～60 秒后才看到标记并把最新内容传到网盘：键盘还开着就再取一次
            delay(45_000)
            if (keyboardVisible && session == null) pullDav(force = true)
        }
    }

    private fun tryConnectAll(addrs: List<InetSocketAddress>, keys: ClipSyncKeys): Session? {
        for (addr in addrs.distinctBy { it.hostString + ":" + it.port }) {
            val s = runCatching { connect(addr, keys) }.getOrNull() ?: continue
            sp.edit().putString(PREF_PC_ADDRS, "${addr.hostString}:${addr.port}").apply()
            return s
        }
        return null
    }

    private fun connect(addr: InetSocketAddress, keys: ClipSyncKeys): Session? {
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            socket.connect(addr, 800)
            socket.soTimeout = 5000
            val input = DataInputStream(socket.getInputStream().buffered())
            val output = DataOutputStream(socket.getOutputStream().buffered())
            val ch = handshake(input, output, keys) ?: return null.also { socket.close() }
            val hello = readMsg(input, ch) ?: return null.also { socket.close() }
            val s = hello.str("s")
            if (hello.op != "hello" || s.isNullOrEmpty()) return null.also { socket.close() }
            noteGone(hello)
            val c = Base64.getEncoder().encodeToString(ClipSyncCrypto.randomBytes(16))
            // 固定条目的摘要：和对方不同才互发整份
            val pins = if (PinSync.on) kotlinx.coroutines.runBlocking { PinSync.digest() } else null
            writeMsg(
                output, ch, ClipMessage.of(
                    "hello", "s" to s, "c" to c, "from" to deviceId(), "name" to deviceLabel(),
                    "last" to sp.getString(PREF_LAST_PC, ""),
                    "got" to gotIds(),
                    // 声明支持主动收发文件（旧版不带，电脑就不会给它发文件）
                    "xfer" to 1,
                    "plat" to "android",
                    "ver" to 3,
                    "hist" to 1,
                    "pins" to pins,
                    "gone" to gone.encode().ifEmpty { null }
                )
            )
            socket.soTimeout = 0
            val session = Session(socket, input, output, s, c, hello.str("name") ?: "电脑", hello.str("from").orEmpty(), hello.long("ver").toInt(), ch)
            session.peerHist = hello.long("hist") >= 1
            session.peerPins = hello.str("pins")
            this.session = session
            pcTooOld = false
            setStatus("已连接 ${session.peerName}（局域网）")
            startReader(session)
            startKeepAlive(session)
            // 电脑先发完补给这边的内容，才会读到这个 ping：等到 pong 就说明收完了
            send(session, ClipMessage.of("ping", "s" to s, "c" to c))
            if (pins != null && session.peerPins != null && session.peerPins != pins) scope.launch {
                send(session, ClipMessage.of("pins", "s" to s, "c" to c, body = PinSync.encoded()))
            }
            return session
        } catch (e: Exception) {
            runCatching { socket.close() }
            return null
        }
    }

    /** 认证 + ECDH 握手（格式见 [ClipHandshake]）；对方没有同一配对码或版本太旧时返回 null */
    private fun handshake(input: DataInputStream, output: DataOutputStream, keys: ClipSyncKeys): SecureChannel? {
        val a = readFrame(input) ?: return null
        if (a.size != ClipHandshake.A_LEN || !a.copyOf(4).contentEquals(ClipHandshake.MAGIC_S)) {
            // 旧版电脑一上来发的是用旧钥匙加密的 hello
            Timber.i("clip sync: peer speaks an old protocol")
            pcTooOld = true
            setStatus("电脑端 Ifboard 版本太旧，请升级到 1.3.7 或更新")
            return null
        }
        val kp = ClipHandshake.newKeyPair()
        val bPrefix = ClipHandshake.MAGIC_C + ClipHandshake.encodePub(kp) + ClipSyncCrypto.randomBytes(16)
        val b = bPrefix + ClipHandshake.macC(keys.auth, a, bPrefix)
        writeFrame(output, b)
        val k = readFrame(input) ?: return null
        if (k.size != ClipHandshake.K_LEN || !k.copyOf(4).contentEquals(ClipHandshake.MAGIC_K) ||
            !MessageDigest.isEqual(k.copyOfRange(4, 36), ClipHandshake.macS(keys.auth, a, b))
        ) return null
        val z = ClipHandshake.agree(kp, a.copyOfRange(4, 4 + ClipHandshake.PUB_LEN))
        val (c2s, s2c) = ClipHandshake.sessionKeys(keys.auth, z, a, b)
        z.fill(0)
        return SecureChannel(sendKey = c2s, recvKey = s2c).also { c2s.fill(0); s2c.fill(0) }
    }

    private fun readFrame(input: DataInputStream): ByteArray? {
        val n = input.readInt()
        if (n < 4 || n > 64 * 1024) return null
        return ByteArray(n).also { input.readFully(it) }
    }

    private fun writeFrame(out: DataOutputStream, b: ByteArray) {
        out.writeInt(b.size)
        out.write(b)
        out.flush()
    }

    private fun startReader(s: Session) = scope.launch {
        try {
            while (s.alive && isActive) {
                val m = readMsg(s.input, s.ch) ?: break
                if (m.str("s") != s.s || m.str("c") != s.c) break // 会话随机数不符：拒绝（防重放）
                s.lastRecvMs = System.currentTimeMillis()
                when (m.op) {
                    "clip", "hist" -> {
                        m.str("id")?.let { send(s, ClipMessage.of("ack", "s" to s.s, "c" to s.c, "id" to it)) }
                        if (!collect(m, "局域网")) applyRemote(m, "局域网")
                    }
                    "gone" -> noteGone(m)
                    "pins" -> if (PinSync.on) PinDoc.decode(m.body)?.let { PinSync.merge(it) }
                    "ack" -> m.str("id")?.let { pendingAcks[it]?.complete(Unit) }
                    "peers" -> onPeers(s, m.body)
                    "syncreq" -> resendRecent(s)
                    "pong" -> if (s.caughtUp.complete(Unit) && !outbox.isEmpty) scope.launch { flushOutbox() }
                    else -> handleXfer(s, m)
                }
            }
        } catch (_: Exception) {
        } finally {
            dropSession(s)
        }
    }

    private fun startKeepAlive(s: Session) = scope.launch {
        while (s.alive && isActive) {
            delay(if (keyboardVisible) PING_MS else PING_BG_MS)
            if (!s.alive) break
            if (System.currentTimeMillis() - s.lastRecvMs > STALE_MS) {
                Timber.i("clip sync: no reply from pc, drop lan session")
                dropSession(s)
                break
            }
            if (!send(s, ClipMessage.of("ping", "s" to s.s, "c" to s.c))) break
        }
    }

    private fun send(s: Session, m: ClipMessage): Boolean {
        return runCatching {
            synchronized(s) { writeMsg(s.output, s.ch, m) }
            true
        }.getOrElse {
            dropSession(s)
            false
        }
    }

    private fun clipMessage(s: Session, it: HistItem) = ClipMessage.of(
        it.op, "s" to s.s, "c" to s.c, "id" to it.id, "mime" to it.mime, "ts" to it.ts,
        "from" to deviceId(), "name" to deviceLabel(), "file" to it.file, body = it.data
    )

    private fun dropSession(s: Session, byUser: Boolean = false) {
        // 切网、心跳超时、读出错可能同时来：只让第一个收尾，传输计数才不会减两次
        val wasAlive = synchronized(s.incoming) { s.alive.also { s.alive = false } }
        val wasCurrent = session === s && wasAlive
        runCatching { s.socket.close() }
        // 任何一条连接断开都要收尾它的传输（旧连接也可能还挂着接收中的文件），否则计数不归零、键盘收起后不会断开
        if (wasAlive) cleanupXfers(s)
        if (session === s) {
            session = null
            if (isEnabled()) setStatus(
                when {
                    relay.isConnected -> "已离开电脑的局域网，改经云中转同步"
                    SyncPlan.oneDriveOn() -> "已离开电脑的局域网，改经 OneDrive 同步"
                    else -> "已断开，正在重连"
                }
            )
        }
        // 键盘还开着时连接意外断开（例如 Tailscale 掉线）：稍后自动重连，保持实时
        if (!byUser && wasCurrent && (keyboardVisible || keepOpen()) && isEnabled() && lanLikely()) reconnectJob = scope.launch {
            delay(1500)
            if ((keyboardVisible || keepOpen()) && session == null && lanLikely()) ensureSession()
        }
    }

    /** 菜单里显示的简短状态 */
    fun shortState(): String = when {
        !isEnabled() -> "未开启"
        session?.alive == true -> "已连电脑"
        keys() == null -> "未配对"
        relay.isConnected -> "云中转"
        pcTooOld -> "电脑需升级"
        lastLanFailMs > 0 && SyncPlan.oneDriveOn() -> "OneDrive"
        lastLanFailMs > 0 -> "WebDAV"
        else -> "待机"
    }

    private fun closeSession() {
        closeJob?.cancel()
        closeJob = null
        session?.let { s ->
            scope.launch {
                runCatching { synchronized(s) { writeMsg(s.output, s.ch, ClipMessage.of("bye", "s" to s.s, "c" to s.c)) } }
                dropSession(s, byUser = true)
                if (isEnabled()) setStatus("待机（弹出键盘时连接电脑）")
            }
        }
    }

    private fun scheduleIdleClose() {
        closeJob?.cancel()
        closeJob = null
        // 键盘开着、后台常驻或有活跃传输时无需定时空转，待状态结束时再调度
        if (keyboardVisible || bgActive || activeTransfers.get() > 0 || session == null) return
        val hold = holdUntilMs
        if (hold == Long.MAX_VALUE) return
        val waitMs = maxOf(IDLE_CLOSE_MS, (hold - System.currentTimeMillis()).coerceAtLeast(0L))
        closeJob = scope.launch {
            delay(waitMs)
            // 正在收发文件或刚点了「接收文件」：按最新状态重新判断
            if (!keyboardVisible) {
                if (keepOpen()) scheduleIdleClose() else closeSession()
            }
        }
    }

    private fun writeMsg(out: DataOutputStream, ch: SecureChannel, m: ClipMessage) {
        val sealed = ch.seal(m.encode())
        out.writeInt(sealed.size)
        out.write(sealed)
        out.flush()
    }

    private fun readMsg(input: DataInputStream, ch: SecureChannel): ClipMessage? {
        val n = try {
            input.readInt()
        } catch (e: SocketTimeoutException) {
            return null
        }
        if (n < 16 || n > MAX_FRAME) return null
        val buf = ByteArray(n)
        input.readFully(buf)
        val plain = ch.open(buf) ?: return null
        return ClipMessage.decode(plain)
    }

    // ------------------------------------------------------------------ discovery

    /** 请求：IFBD3 + nonce(16) + HMAC(disc,"q"+nonce)[16]；只接受带正确 HMAC 的回应（IFBR3） */
    private fun discover(keys: ClipSyncKeys): List<InetSocketAddress> {
        val nonce = ClipSyncCrypto.randomBytes(16)
        val q = "IFBD3".toByteArray() + nonce + ClipSyncKeys.hmac(keys.disc, "q".toByteArray() + nonce).copyOf(16)
        val expect = ClipSyncKeys.hmac(keys.disc, "r".toByteArray() + nonce).copyOf(16)
        val found = mutableListOf<InetSocketAddress>()
        // 不拿组播锁时，很多手机（尤其熄屏 / 省电时）会直接丢掉收到的组播 / 广播包，电脑的回应就收不到
        val lock = runCatching {
            (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
                .createMulticastLock("ifboard-clipsync").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        try {
            discoverWith(q, expect, found)
        } finally {
            runCatching { lock?.release() }
        }
        return found
    }

    private fun discoverWith(q: ByteArray, expect: ByteArray, found: MutableList<InetSocketAddress>) {
        runCatching {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = 350
                val targets = (broadcastAddresses() + InetAddress.getByName("255.255.255.255") +
                    InetAddress.getByName(MULTICAST)).distinct()
                repeat(2) {
                    targets.forEach { t -> runCatching { sock.send(DatagramPacket(q, q.size, t, UDP_PORT)) } }
                    val buf = ByteArray(64)
                    val deadline = System.currentTimeMillis() + 350
                    while (System.currentTimeMillis() < deadline) {
                        val p = DatagramPacket(buf, buf.size)
                        try {
                            sock.receive(p)
                        } catch (_: SocketTimeoutException) {
                            break
                        }
                        val d = p.data.copyOf(p.length)
                        if (d.size == 23 && String(d, 0, 5) == "IFBR3" &&
                            MessageDigest.isEqual(d.copyOfRange(5, 21), expect)
                        ) {
                            val port = ((d[21].toInt() and 0xff) shl 8) or (d[22].toInt() and 0xff)
                            found += InetSocketAddress(p.address, port)
                        }
                    }
                    if (found.isNotEmpty()) return
                }
            }
        }
    }

    private fun broadcastAddresses(): List<InetAddress> = runCatching {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return emptyList()
        lp.linkAddresses.mapNotNull { la ->
            val a = la.address as? Inet4Address ?: return@mapNotNull null
            val ip = a.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xff) }
            val mask = if (la.prefixLength == 0) 0 else -1 shl (32 - la.prefixLength)
            val bc = ip or mask.inv()
            InetAddress.getByAddress(byteArrayOf((bc ushr 24).toByte(), (bc ushr 16).toByte(), (bc ushr 8).toByte(), bc.toByte()))
        }
    }.getOrDefault(emptyList())

    private fun parseAddr(s: String): InetSocketAddress? = runCatching {
        val host = s.substringBeforeLast(':')
        val port = s.substringAfterLast(':').toInt()
        InetSocketAddress(host, port)
    }.getOrNull()

    // ------------------------------------------------------------------ WebDAV fallback

    private data class Creds(val url: String, val user: String, val pass: String, val dir: String)

    private fun creds(): Creds? {
        if (SyncPlan.chosen && !SyncPlan.uses(SyncPlan.Method.WebDav)) return null
        val url = sp.getString("ifb_webdav_url", IfboardSync.DEFAULT_WEBDAV_URL).orEmpty().trim()
            .ifEmpty { IfboardSync.DEFAULT_WEBDAV_URL }
        val user = sp.getString("ifb_webdav_user", "").orEmpty()
        val pass = org.fcitx.fcitx5.android.ifboard.WebDavSecret.get(sp)
        val dir = sp.getString("ifb_webdav_dir", "Ifboard").orEmpty().trim('/').ifEmpty { "Ifboard" }
        if (user.isBlank() || pass.isBlank()) return null
        return Creds(url, user, pass, dir)
    }

    private fun clipDir(c: Creds) = "${c.dir}/_clipboard"

    /**
     * 写入同步文件；网盘残留锁（HTTP 423，例如上次上传被中断）导致覆盖失败时，改写备用文件名 -2 / -3。
     * 读取方按前缀把它们视为同一组，按内容里的时间戳取最新。
     */
    private fun putWithFallback(dav: IfboardSync.Dav, c: Creds, name: String, data: ByteArray) {
        val stem = name.removeSuffix(".dat")
        var last: Throwable? = null
        for (candidate in listOf(name, "$stem-2.dat", "$stem-3.dat")) {
            val path = "${clipDir(c)}/$candidate"
            val ok = runCatching { dav.put(path, data) }.recoverCatching {
                dav.mkcol(clipDir(c))
                dav.put(path, data)
            }
            if (ok.isSuccess) return
            last = ok.exceptionOrNull()
        }
        throw last ?: IllegalStateException("upload failed")
    }

    private fun fetchPeerAddrs(keys: ClipSyncKeys): List<InetSocketAddress> {
        val now = System.currentTimeMillis()
        if (now - lastPeerFetch < PEER_REFRESH_MS) return emptyList()
        lastPeerFetch = now
        val c = creds() ?: return emptyList()
        return runCatching {
            val dav = IfboardSync.Dav(c.url, c.user, c.pass)
            dav.list(clipDir(c)).filter { it.startsWith("peer-") && !it.endsWith("/") }.mapNotNull { name ->
                val bytes = dav.get("${clipDir(c)}/$name") ?: return@mapNotNull null
                val m = ClipSyncCrypto.open(keys.enc, bytes)?.let { ClipMessage.decode(it) } ?: return@mapNotNull null
                m.takeIf { it.op == "peer" }
            }.sortedByDescending { it.long("ts") }.flatMap { m ->
                // 同一台电脑可能因网盘锁留有多个地址文件：按时间从新到旧尝试
                val port = m.long("port").toInt().takeIf { it in 1..65535 } ?: TCP_PORT
                m.str("ips").orEmpty().split(',').filter { it.isNotBlank() }.map { InetSocketAddress(it.trim(), port) }
            }
        }.getOrElse {
            Timber.w(it, "clip sync: fetch peer failed")
            emptyList()
        }
    }

    /** 超过网盘上限的图片：逐步缩小尺寸、降低 JPEG 质量，直到不超过上限 */
    private fun shrinkImage(data: ByteArray, limit: Int = MAX_DAV_ITEM): ByteArray? = runCatching {
        val src = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
        try {
            for ((scale, quality) in listOf(1.0f to 90, 1.0f to 80, 0.75f to 80, 0.5f to 80, 0.35f to 75)) {
                val w = (src.width * scale).toInt().coerceAtLeast(1)
                val h = (src.height * scale).toInt().coerceAtLeast(1)
                val bmp = if (scale == 1.0f) src else android.graphics.Bitmap.createScaledBitmap(src, w, h, true)
                val out = java.io.ByteArrayOutputStream()
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, out)
                if (bmp !== src) bmp.recycle()
                if (out.size() <= limit) return out.toByteArray()
            }
            null
        } finally {
            src.recycle()
        }
    }.getOrNull()

    private fun scheduleDavPut(item: HistItem) {
        val c = creds() ?: return
        val id = item.id
        val mime = item.mime
        val data = item.data
        val file = item.file
        var mimeOut = mime
        var dataOut = data
        if (dataOut.size > MAX_DAV_ITEM && file == null && mime.startsWith("image/")) {
            shrinkImage(data)?.let { dataOut = it; mimeOut = "image/jpeg" }
        }
        if (dataOut.size > MAX_DAV_ITEM) {
            setStatus("未找到电脑；内容超过 20 MB，未经 WebDAV 同步")
            return
        }
        putDavBatch(item, HistItem(id, mimeOut, item.ts, dataOut, file, item.hist))
    }

    /** 把最近几条放到网盘上；[last] 是刚复制的那条（[out] 是它压缩过的样子），删除内容以后重写时没有 */
    private fun putDavBatch(last: HistItem?, out: HistItem? = last) {
        val c = creds() ?: return
        davPutJob?.cancel()
        davPutJob = scope.launch {
            if (last != null) delay(1500) // 连续复制只上传最后一次
            val keys = keys() ?: return@launch
            // 网盘里放最近几条（从旧到新），离线期间连续复制的内容电脑都能补收
            val cutoff = System.currentTimeMillis() - FRESH_MS
            val recent = synchronized(history) {
                pruneExpiredHistoryLocked(cutoff)
                history.filter { it.id != last?.id && it.ts >= cutoff && it.data.size <= MAX_DAV_ITEM }
            }.toMutableList()
            // 等着上传的这会儿里可能被用户删掉了
            if (last != null && out != null && !gone.covers(contentHash(last.mime, last.data, last.file), last.ts)) recent += out
            while (recent.size > 1 && recent.sumOf { it.data.size.toLong() } > MAX_DAV_ITEM) recent.removeAt(0)
            val m = ClipMessage.of(
                "batch", "ts" to System.currentTimeMillis(), "from" to deviceId(), "n" to recent.size,
                "gone" to gone.encode().ifEmpty { null },
                body = ClipMessage.encodeBatch(recent.map {
                    ClipMessage.of(
                        it.op, "id" to it.id, "mime" to it.mime, "ts" to it.ts, "from" to deviceId(), "name" to deviceLabel(),
                        "file" to it.file, body = it.data
                    )
                })
            )
            val sealed = ClipSyncCrypto.seal(keys.enc, m.encode())
            davMutex.withLock {
                runCatching {
                    val dav = IfboardSync.Dav(c.url, c.user, c.pass)
                    putWithFallback(dav, c, "clip-${deviceId()}.dat", sealed)
                    Timber.i("clip sync: dav put ok, %d item(s)", recent.size)
                    davHashes = recent.map { contentHash(it.mime, it.data, it.file) }.toSet()
                    recent.forEach { markKnown(it) }
                    if (last != null) {
                        markDelivered(last)
                        setStatus("已通过 WebDAV 同步（未找到电脑）")
                    }
                }.onFailure {
                    Timber.w(it, "clip sync: dav put failed")
                    setStatus("同步失败：${it.message ?: "网络不可用"}")
                }
            }
        }
    }

    /** 从网盘取回电脑最新复制的内容（条件请求，未变化时不下载） */
    private suspend fun pullDav(force: Boolean) {
        if (!isEnabled()) return
        if (SyncPlan.oneDriveOn()) {
            cloudPoll(force)
            return
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastDavPull < DAV_PULL_INTERVAL_MS) return
        lastDavPull = now
        val c = creds() ?: return
        val keys = keys() ?: return
        davMutex.withLock {
            runCatching {
                val dav = IfboardSync.Dav(c.url, c.user, c.pass)
                val mine = "clip-${deviceId()}"
                for (name in dav.list(clipDir(c))) {
                    if (!name.startsWith("clip-") || name.endsWith("/") || name.startsWith(mine)) continue
                    val known = davEtags[name]
                    val (bytes, etag) = dav.getIfChanged("${clipDir(c)}/$name", known)
                    if (etag != null) davEtags[name] = etag
                    bytes ?: continue
                    val m = ClipSyncCrypto.open(keys.enc, bytes)?.let { ClipMessage.decode(it) } ?: continue
                    noteGone(m)
                    // 兼容旧格式（单条 clip）与新格式（batch：最近几条，从旧到新）
                    val items = when (m.op) {
                        "batch" -> ClipMessage.decodeBatch(m.body)
                        "clip" -> listOf(m)
                        else -> emptyList()
                    }
                    for (it in items) {
                        if (it.op !in CLIP_OPS || collect(it, "WebDAV")) continue
                        if (now - it.long("ts") > FRESH_MS) continue // 太久以前的复制不再写进剪贴板
                        applyRemote(it, "WebDAV")
                        delay(150) // 逐条写入，让剪贴板历史都记下
                    }
                }
            }.onFailure { Timber.w(it, "clip sync: pull failed") }
            Timber.i("clip sync: dav pull done")
        }
    }

    // ------------------------------------------------------------------ 主动发送文件（类似 LocalSend）
    //
    // 走同一条加密连接，分块传输、断点续传、整文件 SHA-256 校验；与 windows/IfboardWin/Services/FileTransfer.cs 一致：
    //   发送方 fbeg{id,name,size,sha,mime} → 接收方 fok{id,off}（off < 0 拒收，附 why）
    //   发送方 fdat{id,off}+正文（≤ 512 KB）→ 接收方 fack{id,off}；发送方最多领先 6 块
    //   发送方 fend{id} → 接收方 fdone{id,ok,file}

    private const val CHUNK = 512 * 1024
    private const val WINDOW_CHUNKS = 6
    private const val XFER_STEP_MS = 30_000L

    private class XferWait {
        val ready = CompletableDeferred<Pair<Long, String?>>()
        val done = CompletableDeferred<Boolean>()
        /** 电脑只是中转（目标是另一台手机）：电脑已收下；online = 目标此刻在线 */
        @Volatile
        var relayed = false
        @Volatile
        var targetOnline = false
        val acked = java.util.concurrent.atomic.AtomicLong(0)
        val progress = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    }

    private class Incoming(
        val id: String, val name: String, val mime: String, val size: Long, val sha: String,
        val part: File, val out: java.io.FileOutputStream, val md: MessageDigest, var got: Long, val peer: String
    ) {
        var lastUi = 0L
    }

    /** 正在进行的传输数：有传输时不因键盘收起而断开 */
    private val activeTransfers = java.util.concurrent.atomic.AtomicInteger(0)

    /** 当前是否有正在进行的文件传输（供空间清理判断是否跳过传输临时目录） */
    val hasActiveTransfers: Boolean get() = activeTransfers.get() > 0 || cfXferBusy.isNotEmpty()

    /** 点了「接收文件」后保持连接到这个时间 */
    @Volatile
    private var holdUntilMs = 0L

    private fun keepOpen() = bgActive || activeTransfers.get() > 0 || System.currentTimeMillis() < holdUntilMs

    /** 后台保持连接开着：连接一直保持，不因键盘收起而断开 */
    @Volatile
    private var bgActive = false

    private var bgJob: Job? = null
    private val bgWakeup = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var lastBgDavPull = 0L

    /** 局域网连续找不到电脑的次数（后台重试间隔据此翻倍） */
    @Volatile
    private var bgLanFails = 0

    /**
     * 启动后台循环（在输入法进程里，不用前台服务、不占通知栏）。
     * Ifboard 是当前输入法时系统一直以前台服务级别绑定这个进程，熄屏后也不会被杀。
     */
    @Volatile
    private var legacyCleaned = false

    fun startBackgroundLoop() {
        if (!legacyCleaned) {
            legacyCleaned = true
            BackgroundSync.cleanupLegacyNotification(app)
        }
        if (bgJob?.isActive == true) return
        if (!isEnabled() || !BackgroundSync.wanted(app)) return
        bgActive = true
        closeJob?.cancel()
        closeJob = null
        registerNetworkCallback()
        bgJob = scope.launch {
            try {
                while (isActive && isEnabled() && BackgroundSync.wanted(app)) {
                    runCatching { backgroundTick() }.onFailure { Timber.w(it, "clip sync: background tick failed") }
                    withTimeoutOrNull(nextBackgroundDelay()) { bgWakeup.receive() }
                }
            } finally {
                bgActive = false
            }
        }
    }

    fun stopBackgroundLoop() {
        bgJob?.cancel()
        bgJob = null
        bgActive = false
        if (!keyboardVisible) {
            if (session != null) scheduleIdleClose()
            scheduleRelayClose()
        }
    }

    private fun screenOn(): Boolean =
        runCatching { app.getSystemService(android.os.PowerManager::class.java)?.isInteractive }.getOrNull() ?: true

    /** 当前是否存在可用互联网连接（飞行模式/断网时跳过外网轮询与重连，避免白等超时） */
    private fun hasInternet(): Boolean = runCatching {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    /** 当前网络可能和电脑在同一局域网：Wi-Fi、有线或 VPN（如 Tailscale） */
    private fun lanLikely(): Boolean = runCatching {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) ||
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
    }.getOrDefault(true)

    /** 不在电脑的局域网时的状态文字 */
    private fun noteNoLan() {
        val s = when {
            relay.isConnected -> "不在电脑的局域网，经云中转同步"
            SyncPlan.oneDriveOn() -> "不在电脑的局域网，经 OneDrive 同步"
            creds() != null -> "不在电脑的局域网，经 WebDAV 中转"
            else -> "不在电脑的局域网"
        }
        if (status != s) setStatus(s)
    }

    /** 下次后台检查的间隔：熄屏时 5 分钟；亮屏连着电脑 60 秒；没连上时键盘开着 10 秒、否则 30 秒 */
    private fun nextBackgroundDelay(): Long = when {
        !screenOn() && !keyboardVisible -> 300_000L
        session?.alive == true -> 60_000L
        keyboardVisible -> 10_000L
        else -> 30_000L
    }

    /** 局域网重试间隔：30 秒起逐次翻倍，最长 5 分钟（换网络、手动操作时清零） */
    private fun lanBackoffMs(): Long = (30_000L shl bgLanFails.coerceAtMost(4)).coerceAtMost(300_000L)

    /** 后台循环每轮调用：保持 / 重连局域网；连不上电脑时经 OneDrive（或网盘）取内容 */
    suspend fun backgroundTick() {
        if (!isEnabled()) return
        val online = hasInternet()
        val lan = lanLikely()
        if (!online && !lan) {
            if (relay.isConnected && !keyboardVisible) relay.close()
            return
        }
        if (online) {
            if (relayWanted()) ensureRelay() else if (relay.isConnected && !keyboardVisible) relay.close()
        } else if (relay.isConnected && !keyboardVisible) {
            relay.close()
        }
        val now = System.currentTimeMillis()
        val isScreenOn = screenOn()
        val cloudGap = if (isScreenOn) 60_000L else 300_000L
        // 云中转在线时靠推送 "xfer"；兜底轮询拉长到 5 分钟，离线时维持 cloudGap
        val xferGap = if (relay.isConnected) 300_000L else cloudGap
        if (online && now - lastCfXferPoll >= xferGap) cfXferPoll(force = false)
        if (session?.alive == true) {
            // 连着电脑时也低频看一眼 OneDrive：别的手机在外面经 OneDrive 直接发给本机的文件
            if (online && SyncPlan.oneDriveOn() && now - lastCloudPoll > cloudGap) cloudPoll(force = false)
            return
        }
        if (lan && (bgLanFails == 0 || now - lastLanFailMs >= lanBackoffMs())) {
            if (ensureSession() != null) {
                bgLanFails = 0
                return
            }
        }
        if (!online) return
        if (SyncPlan.oneDriveOn()) {
            val oneDriveGap = if (isScreenOn) 30_000L else 300_000L
            if (now - lastCloudPoll >= oneDriveGap) cloudPoll(force = false)
            return
        }
        if (now - lastBgDavPull >= cloudGap) {
            lastBgDavPull = now
            pullDav(force = true)
        }
    }

    private fun xmsg(s: Session, op: String, vararg pairs: Pair<String, Any?>, body: ByteArray = ByteArray(0)) =
        ClipMessage.of(op, "s" to s.s, "c" to s.c, *pairs, body = body)

    /** 连接里收到的文件传输消息（在读取线程里执行） */
    private fun handleXfer(s: Session, m: ClipMessage) {
        val id = m.str("id") ?: return
        when (m.op) {
            "fok" -> s.xfers[id]?.ready?.complete(m.long("off") to m.str("why"))
            "fack" -> s.xfers[id]?.let {
                it.acked.set(m.long("off"))
                it.progress.trySend(Unit)
            }
            "fdone" -> s.xfers[id]?.let { w ->
                w.relayed = (m.header["relay"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"
                w.targetOnline = (m.header["online"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"
                w.done.complete((m.header["ok"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true")
            }
            "fbeg" -> beginIncoming(s, m, id)
            "fdat" -> {
                val inc = s.incoming[id]
                if (inc != null && m.long("off") == inc.got) {
                    inc.out.write(m.body)
                    inc.md.update(m.body)
                    inc.got += m.body.size
                    val now = System.currentTimeMillis()
                    if (now - inc.lastUi > 700) {
                        inc.lastUi = now
                        val pct = (inc.got * 100 / inc.size.coerceAtLeast(1)).toInt()
                        XferNotifier.progress(app, inc.id.hashCode(), "正在接收 ${inc.peer} 的文件", inc.name, pct)
                        xferEvent(XferEvent(inc.id, inc.name, inc.peer, false, inc.got, inc.size, XferEvent.State.Running))
                    }
                }
                send(s, xmsg(s, "fack", "id" to id, "off" to (s.incoming[id]?.got ?: -1L)))
            }
            "fend" -> finishIncoming(s, id)
        }
    }

    private fun beginIncoming(s: Session, m: ClipMessage, id: String) {
        val size = m.long("size")
        val sha = m.str("sha")?.lowercase().orEmpty()
        val name = safeFileName(m.str("name") ?: "file")
        val mime = m.str("mime") ?: "application/octet-stream"
        fun reject(why: String) {
            Timber.i("clip sync: file rejected (%s)", why)
            send(s, xmsg(s, "fok", "id" to id, "off" to -1L, "why" to why))
        }
        if (id.length < 16 || !id.all { it in '0'..'9' || it in 'a'..'f' } || sha.length != 64 || size < 0) {
            reject("参数错误")
            return
        }
        if (!org.fcitx.fcitx5.android.ifboard.Features.transferEnabled) {
            reject("对方关闭了文件传输")
            return
        }
        // 同一个文件重发（电脑超时后重试）：先收尾旧的那份，计数要一起减掉
        s.incoming.remove(id)?.let {
            closeIncoming(it)
            activeTransfers.decrementAndGet()
        }
        try {
            val dir = File(app.cacheDir, "xfer").apply { mkdirs() }
            // 7 天都没续传的半截文件：删掉
            val expire = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
            dir.listFiles()?.forEach { if (it.name.endsWith(".part") && it.lastModified() < expire) it.delete() }
            val part = File(dir, "$id.part")
            var have = if (part.exists()) part.length() else 0L
            if (have > size) {
                part.delete(); have = 0L
            }
            // 先收到缓存，校验后再复制到「下载」，所以要两份空间
            if (dir.usableSpace < (size - have) + size + 64L * 1024 * 1024) {
                reject("手机存储空间不足")
                return
            }
            val md = MessageDigest.getInstance("SHA-256")
            if (have > 0) part.inputStream().use { input ->
                val buf = ByteArray(CHUNK)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            val from = m.str("fromName")?.takeIf { it.isNotBlank() } ?: s.peerName
            val inc = Incoming(id, name, mime, size, sha, part, java.io.FileOutputStream(part, true), md, have, from)
            val taken = synchronized(s.incoming) {
                if (s.alive) {
                    s.incoming[id] = inc
                    activeTransfers.incrementAndGet()
                }
                s.alive
            }
            if (!taken) {
                closeIncoming(inc)
                return
            }
            closeJob?.cancel()
            Timber.i("clip sync: receiving file %dB (resume at %d)", size, have)
            send(s, xmsg(s, "fok", "id" to id, "off" to have))
            XferNotifier.progress(app, id.hashCode(), "正在接收 $from 的文件", name, (have * 100 / size.coerceAtLeast(1)).toInt())
            xferEvent(XferEvent(id, name, from, false, have, size, XferEvent.State.Running))
        } catch (e: Exception) {
            Timber.w(e, "clip sync: begin receive failed")
            reject("手机无法保存：${e.message}")
        }
    }

    private fun finishIncoming(s: Session, id: String) {
        val inc = s.incoming.remove(id)
        if (inc == null) {
            send(s, xmsg(s, "fdone", "id" to id, "ok" to false))
            return
        }
        activeTransfers.decrementAndGet()
        runCatching { inc.out.close() }
        val actual = hex(inc.md.digest())
        if (inc.got != inc.size || actual != inc.sha) {
            inc.part.delete()
            send(s, xmsg(s, "fdone", "id" to id, "ok" to false))
            XferNotifier.failed(app, id.hashCode(), "文件接收失败", "${inc.name}：校验不通过，请重新发送")
            xferEvent(XferEvent(id, inc.name, inc.peer, false, 0, inc.size, XferEvent.State.Failed, "校验不通过"))
        } else {
            runCatching { publishDownload(inc.part, inc.name, inc.mime) }
                .onSuccess { uri ->
                    inc.part.delete()
                    Timber.i("clip sync: received file %dB", inc.size)
                    send(s, xmsg(s, "fdone", "id" to id, "ok" to true, "file" to inc.name))
                    setStatus("已收到 ${inc.peer} 的文件 ${inc.name}（下载/Ifboard）")
                    XferNotifier.received(app, id.hashCode(), inc.peer, inc.name, uri, inc.mime)
                    xferEvent(XferEvent(id, inc.name, inc.peer, false, inc.size, inc.size, XferEvent.State.Done, "已存到 下载/Ifboard", uri))
                }
                .onFailure {
                    Timber.w(it, "clip sync: save received file failed")
                    send(s, xmsg(s, "fdone", "id" to id, "ok" to false))
                    XferNotifier.failed(app, id.hashCode(), "文件保存失败", "${inc.name}：${it.message}")
                    xferEvent(XferEvent(id, inc.name, inc.peer, false, 0, inc.size, XferEvent.State.Failed, "保存失败"))
                }
        }
        if (!keyboardVisible && activeTransfers.get() == 0) {
            scheduleIdleClose()
            scheduleRelayClose()
        }
    }

    private fun closeIncoming(inc: Incoming) {
        runCatching { inc.out.close() }
    }

    /** 连接断开：保留已收到的部分（下次续传），唤醒等待中的发送 */
    private fun cleanupXfers(s: Session) {
        val left = synchronized(s.incoming) { s.incoming.values.toList().also { s.incoming.clear() } }
        left.forEach {
            closeIncoming(it)
            activeTransfers.decrementAndGet()
            XferNotifier.failed(app, it.id.hashCode(), "文件接收中断", "${it.name}：连接断开，电脑会在下次连上时接着发")
            xferEvent(XferEvent(it.id, it.name, it.peer, false, it.got, it.size, XferEvent.State.Failed, "连接断开，下次连上时续传"))
        }
        s.xfers.values.forEach {
            it.ready.complete(-1L to "连接已断开")
            it.done.complete(false)
            it.progress.trySend(Unit)
        }
    }

    /** 收到的文件放进「下载/Ifboard」（Android 10 起用 MediaStore，无需存储权限） */
    private fun publishDownload(part: File, name: String, mime: String): Uri {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cr = app.contentResolver
            val values = android.content.ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_DOWNLOADS}/Ifboard")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
            try {
                cr.openOutputStream(uri)?.use { out -> part.inputStream().use { it.copyTo(out, CHUNK) } }
                    ?: error("open output failed")
                cr.update(uri, android.content.ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                cr.delete(uri, null, null)
                throw e
            }
            return uri
        }
        val dir = File(app.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS), "Ifboard").apply { mkdirs() }
        val stem = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        var target = File(dir, name)
        var i = 1
        while (target.exists()) target = File(dir, "$stem ($i)$ext").also { i++ }
        part.copyTo(target)
        return FileProvider.getUriForFile(app, "${app.packageName}.clipimage", target)
    }

    class SendResult(val ok: Int, val failed: Int, val message: String)

    /**
     * 分享菜单「发送到电脑」：逐个发送文件，progress(序号, 总数, 文件名, 百分比)。
     * 连不上电脑时，小文件（合计 ≤ 20 MB）改为经网盘中转（会出现在电脑的「下载\Ifboard」与剪贴板）。
     */
    suspend fun sendFiles(uris: List<Uri>, target: String? = null, progress: (Int, Int, String, Int) -> Unit): SendResult =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            if (!isEnabled()) return@withContext SendResult(0, uris.size, "请先在键盘菜单里开启「剪贴板同步」（发送文件走同一条加密连接）")
            lastLanFailMs = 0L // 用户主动发送：马上重新找电脑
            bgLanFails = 0
            val s = ensureSession() ?: run {
                // 只用 Cloudflare、从没在局域网连上过电脑：先从云端的设备名片里认识电脑
                val access = cloudAccess()
                if (access != null && target == null && peers().none { it.hub }) {
                    runCatching { syncCloudCards(access, force = true) }.onFailure { Timber.w(it, "clip sync: device cards") }
                }
                null
            } ?: return@withContext when {
                cloudAccess() != null && (target ?: peers().firstOrNull { it.hub }?.id) != null ->
                    cfSendFiles(cloudAccess()!!, uris, target ?: peers().first { it.hub }.id, progress)
                SyncPlan.oneDriveOn() -> cloudSendFiles(uris, target ?: peers().firstOrNull { it.hub }?.id, progress)
                cloudAccess() != null && creds() == null -> SendResult(
                    0, uris.size,
                    "请先将电脑端 Ifboard 连接至云中转，或将手机和电脑接入同一 Wi-Fi"
                )
                target == null || peers().firstOrNull { it.id == target }?.hub == true -> fallbackDav(uris)
                else -> SendResult(0, uris.size, "没连上电脑：发给其他手机要经电脑转发，请让手机和电脑连同一网络，或登录 OneDrive 跨网络发送")
            }
            // 目标就是电脑（或没指定）：直接收；目标是另一台手机：电脑先收下再转发
            val to = target?.takeIf { it != s.peerId && it.isNotEmpty() }
            if (to != null && s.ver < 2) return@withContext SendResult(0, uris.size, "电脑上的 Ifboard 版本太旧，不能转发给其他手机，请先更新电脑端")
            val targetName = to?.let { t -> peers().firstOrNull { it.id == t }?.name } ?: s.peerName
            var relayed = 0
            var relayOffline = false
            activeTransfers.incrementAndGet()
            closeJob?.cancel()
            var ok = 0
            var failed = 0
            var lastErr: String? = null
            try {
                for ((i, uri) in uris.withIndex()) {
                    try {
                        val w = sendOne(s, uri, i + 1, uris.size, to, targetName, progress)
                        ok++
                        if (w.relayed) {
                            relayed++
                            if (!w.targetOnline) relayOffline = true
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                        lastErr = e.message
                        Timber.w(e, "clip sync: send file failed")
                        if (!s.alive) {
                            failed += uris.size - i - 1
                            break
                        }
                    }
                }
            } finally {
                activeTransfers.decrementAndGet()
                if (!keyboardVisible && activeTransfers.get() == 0) {
                    scheduleIdleClose()
                    scheduleRelayClose()
                }
            }
            if (failed == 0 && relayed > 0) SendResult(
                ok, 0, if (relayOffline) "电脑已接收 $ok 个文件，将在 $targetName 上线后转发"
                else "已发送 $ok 个文件到 $targetName（经电脑转发）"
            )
            else if (failed == 0) SendResult(ok, 0, "已发送 $ok 个文件到 ${s.peerName}（电脑「下载\\Ifboard」）")
            else SendResult(ok, failed, "成功 $ok 个，失败 $failed 个：${lastErr ?: "未知错误"}")
        }

    private suspend fun sendOne(
        s: Session, uri: Uri, index: Int, count: Int, to: String?, targetName: String, progress: (Int, Int, String, Int) -> Unit
    ): XferWait {
        val cr = app.contentResolver
        var name: String? = null
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)
            }
        }
        val fileName = safeFileName(name ?: uri.lastPathSegment ?: "file")
        val mime = cr.getType(uri) ?: "application/octet-stream"
        progress(index, count, fileName, 0)
        // 先算 SHA-256，同时得到真实大小（部分来源不报告大小）
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val buf = ByteArray(CHUNK)
        (cr.openInputStream(uri) ?: error("无法读取 $fileName")).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                total += n
            }
        }
        val sha = hex(md.digest())
        val id = sha.substring(0, 24)
        val w = XferWait()
        s.xfers[id] = w
        val key = "out-$id-${to ?: s.peerId}"
        xferEvent(XferEvent(key, fileName, targetName, true, 0, total, XferEvent.State.Running))
        try {
            if (!send(s, xmsg(s, "fbeg", "id" to id, "name" to fileName, "size" to total, "sha" to sha, "mime" to mime, "to" to to)))
                error("连接已断开")
            val (off, why) = withTimeoutOrNull(XFER_STEP_MS) { w.ready.await() } ?: error("电脑没有回应")
            if (off < 0) error(why ?: "电脑拒收")
            w.acked.set(off)
            (cr.openInputStream(uri) ?: error("无法读取 $fileName")).use { input ->
                var skipped = 0L
                while (skipped < off) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), off - skipped).toInt())
                    if (n < 0) error("读取文件失败")
                    skipped += n
                }
                var sent = off
                var lastUi = 0L
                while (sent < total) {
                    while (sent - w.acked.get() >= WINDOW_CHUNKS.toLong() * CHUNK) {
                        withTimeoutOrNull(XFER_STEP_MS) { w.progress.receive() } ?: error("电脑没有回应")
                        if (!s.alive) error("连接已断开")
                    }
                    val want = minOf(CHUNK.toLong(), total - sent).toInt()
                    var n = 0
                    while (n < want) {
                        val r = input.read(buf, n, want - n)
                        if (r < 0) break
                        n += r
                    }
                    if (n <= 0) error("读取文件失败")
                    if (!send(s, xmsg(s, "fdat", "id" to id, "off" to sent, body = buf.copyOf(n)))) error("连接已断开")
                    sent += n
                    val now = System.currentTimeMillis()
                    if (now - lastUi > 500) {
                        lastUi = now
                        progress(index, count, fileName, (sent * 100 / total.coerceAtLeast(1)).toInt())
                        xferEvent(XferEvent(key, fileName, targetName, true, sent, total, XferEvent.State.Running))
                    }
                }
            }
            if (!send(s, xmsg(s, "fend", "id" to id))) error("连接已断开")
            val ok = withTimeoutOrNull(120_000L) { w.done.await() } ?: error("电脑没有确认")
            if (!ok) error("电脑校验失败")
            progress(index, count, fileName, 100)
            Timber.i("clip sync: sent file %dB", total)
            xferEvent(
                XferEvent(
                    key, fileName, targetName, true, total, total,
                    if (w.relayed) XferEvent.State.Relayed else XferEvent.State.Done,
                    when {
                        !w.relayed -> "已送达"
                        w.targetOnline -> "已交给电脑，正在转发"
                        else -> "电脑已接收，等待对方上线后转发"
                    }
                )
            )
            return w
        } catch (e: Exception) {
            xferEvent(XferEvent(key, fileName, targetName, true, 0, total, XferEvent.State.Failed, e.message ?: "发送失败"))
            throw e
        } finally {
            s.xfers.remove(id)
        }
    }

    /** 连不上电脑：小文件经网盘中转（同剪贴板文件同步） */
    private fun fallbackDav(uris: List<Uri>): SendResult {
        if (creds() == null) return SendResult(0, uris.size, "没找到电脑：请让手机和电脑连同一网络")
        val cr = app.contentResolver
        val items = mutableListOf<Triple<String, String, ByteArray>>()
        var total = 0L
        for (uri in uris) {
            var name: String? = null
            runCatching {
                cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) name = c.getString(0)
                }
            }
            val bytes = runCatching {
                cr.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val b = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(b)
                        if (n < 0) break
                        out.write(b, 0, n)
                        if (total + out.size() > MAX_DAV_ITEM) return SendResult(
                            0, uris.size, "没找到电脑，文件合计超过 20 MB，无法经 WebDAV 中转：请让手机和电脑连同一网络"
                        )
                    }
                    out.toByteArray()
                }
            }.getOrNull() ?: return SendResult(0, uris.size, "无法读取文件")
            total += bytes.size
            items += Triple(safeFileName(name ?: uri.lastPathSegment ?: "file"), cr.getType(uri) ?: "application/octet-stream", bytes)
        }
        items.forEach { (n, mime, bytes) -> publish(mime, bytes, n) }
        return SendResult(items.size, 0, "没找到电脑，已经 WebDAV 中转 ${items.size} 个文件（电脑会存到「下载\\Ifboard」并放进剪贴板）")
    }

    /**
     * 传输页打开期间保持连接（电脑排队的文件马上发过来，设备表实时更新）；离开页面后照常 30 秒后断开。
     * @return 是否已连上电脑
     */
    suspend fun holdForTransferPage(): Boolean {
        if (!isEnabled()) return false
        holdUntilMs = Long.MAX_VALUE
        closeJob?.cancel()
        lastLanFailMs = 0L
        // 页面在主线程调用：连接必须放到 IO 线程（主线程上联网会被系统直接拒绝）
        return kotlinx.coroutines.withContext(Dispatchers.IO) { ensureSession() != null }
    }

    fun releaseTransferPage() {
        holdUntilMs = System.currentTimeMillis() + 15_000L
        if (!keyboardVisible) {
            scheduleIdleClose()
            scheduleRelayClose()
        }
    }

    /** 当前连着的电脑名（没连上时为 null） */
    fun connectedHubName(): String? = session?.takeIf { it.alive }?.peerName

    /** 通知栏「接收文件」开关：马上连电脑，保持 2 分钟，让电脑排队的文件发过来 */
    fun receiveNow() {
        if (!isEnabled()) {
            main.post { android.widget.Toast.makeText(app, "请先在键盘菜单里开启「剪贴板同步」", android.widget.Toast.LENGTH_SHORT).show() }
            return
        }
        holdUntilMs = System.currentTimeMillis() + 120_000L
        lastLanFailMs = 0L
        bgLanFails = 0
        scope.launch {
            val s = ensureSession()
            val msg = if (s != null) "已连接 ${s.peerName}，自动接收待传文件（保持连接 2 分钟）"
            else "没找到电脑：请确认手机和电脑在同一网络"
            main.post { android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_LONG).show() }
            if (!keyboardVisible) {
                scheduleIdleClose()
                scheduleRelayClose()
            }
        }
    }

    // ------------------------------------------------------------------ OneDrive 跨网络通道（与电脑端 Cloud.cs 同格式）
    //   ev/{时间戳14位}_{来源设备}_{编号}.ifb：加密事件 clip / file；blob/{编号}.bin：文件密文（[4 字节长度][密封块]…）

    private const val CLOUD_CHUNK = 4 * 1024 * 1024
    private val cloudSeen = java.util.Collections.synchronizedSet(HashSet<String>())
    @Volatile
    private var cloudPrimed = false
    private var lastCloudPoll = 0L
    private var lastCloudCleanup = 0L
    private val cloudMutex = Mutex()

    private fun eventName(ts: Long, from: String, id: String) = "%014d_%s_%s.ifb".format(ts, from, id)

    private suspend fun cloudPutClip(item: HistItem): Boolean {
        val keys = keys() ?: return false
        return runCatching {
            val m = ClipMessage.of(
                item.op, "id" to item.id, "mime" to item.mime, "ts" to item.ts, "from" to deviceId(), "name" to myName(),
                "file" to item.file, "gone" to gone.encode().ifEmpty { null }, body = item.data
            )
            CloudDrive.upload("ev/" + eventName(System.currentTimeMillis(), deviceId(), item.id), ClipSyncCrypto.seal(keys.enc, m.encode()))
            synchronized(cloudPuts) { cloudPuts[item.id] = contentHash(item.mime, item.data, item.file) }
            setStatus("已经 OneDrive 同步（不在电脑的局域网）")
        }.onFailure {
            Timber.w(it, "clip sync: cloud put failed")
            setStatus("OneDrive 同步失败：${it.message}")
        }.isSuccess
    }

    /** 检查 OneDrive 上别的设备写的事件（剪贴板 30 分钟内的写进剪贴板；发给本机的文件下载） */
    private suspend fun cloudPoll(force: Boolean) {
        if (!isEnabled()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastCloudPoll < 4_000L) return
        lastCloudPoll = now
        val keys = keys() ?: return
        if (!cloudMutex.tryLock()) return
        try {
            val events = runCatching { CloudDrive.list("ev") }.getOrElse {
                Timber.w(it, "clip sync: cloud list failed")
                if (force) setStatus("OneDrive 连接失败：${it.message}")
                return
            }
            val me = deviceId()
            for (ev in events.sortedBy { it.name }) {
                if (!cloudSeen.add(ev.name)) continue
                val parts = ev.name.removeSuffix(".ifb").split('_')
                if (parts.size != 3) continue
                val ts = parts[0].toLongOrNull() ?: continue
                if (parts[1] == me) continue
                // 同一条内容已经通过局域网收到：不必再下载（剪贴板事件名里带着内容编号）
                if (synchronized(this) { seenIds.containsKey(parts[2]) } && ev.size < 16L * 1024 * 1024) continue
                val fresh = now - ts <= if (cloudPrimed) FRESH_MS else 120_000L
                val m = runCatching {
                    ClipSyncCrypto.open(keys.enc, CloudDrive.download(ev.id))?.let { ClipMessage.decode(it) }
                }.getOrElse {
                    cloudSeen.remove(ev.name)
                    Timber.w(it, "clip sync: cloud get failed")
                    continue
                } ?: continue
                noteGone(m)
                when {
                    m.op in CLIP_OPS && fresh -> {
                        if (!collect(m, "OneDrive")) applyRemote(m, "OneDrive")
                        delay(150)
                    }
                    m.op == "file" && m.str("to") == me && org.fcitx.fcitx5.android.ifboard.Features.transferEnabled ->
                        cloudReceiveFile(ev, m, keys)
                }
            }
            cloudPrimed = true
            // 只记住云端还存在的事件名，集合不会越积越大
            val live = events.map { it.name }.toHashSet()
            cloudSeen.retainAll(live)
            if (now - lastCloudCleanup > 3_600_000L) {
                lastCloudCleanup = now
                val cutoff = now - 48L * 3_600_000L
                events.filter { it.name.split('_').let { p -> p.size == 3 && p[1] == me && (p[0].toLongOrNull() ?: now) < cutoff } }
                    .forEach { runCatching { CloudDrive.delete(it.id) } }
            }
        } finally {
            cloudMutex.unlock()
        }
    }

    private suspend fun cloudReceiveFile(ev: CloudDrive.Item, m: ClipMessage, keys: ClipSyncKeys) {
        val id = m.str("id") ?: return
        val name = safeFileName(m.str("name") ?: "file")
        val size = m.long("size")
        val sha = m.str("sha")?.lowercase().orEmpty()
        val mime = m.str("mime") ?: "application/octet-stream"
        val from = m.str("fromName") ?: "电脑"
        val blob = safeFileName(m.str("blob") ?: return)
        val key = "cloud-$id"
        val dir = File(app.cacheDir, "xfer").apply { mkdirs() }
        val enc = File(dir, "$id.cloud")
        val part = File(dir, "$id.cloudpart")
        activeTransfers.incrementAndGet()
        try {
            xferEvent(XferEvent(key, name, from, false, 0, size, XferEvent.State.Running, "经 OneDrive 下载"))
            XferNotifier.progress(app, key.hashCode(), "正在接收 $from 的文件（OneDrive）", name, 0)
            // 密文、明文、放进「下载」的成品，各要一份
            if (dir.usableSpace < size * 3 + 64L * 1024 * 1024) error("手机存储空间不足")
            val blobItem = CloudDrive.list("blob").firstOrNull { it.name == blob } ?: error("云端文件已过期")
            CloudDrive.downloadToFile(blobItem.id, enc) { got, total ->
                val done = if (total > 0) got * size / total else 0
                xferEvent(XferEvent(key, name, from, false, done, size, XferEvent.State.Running, "经 OneDrive 下载"))
                XferNotifier.progress(app, key.hashCode(), "正在接收 $from 的文件（OneDrive）", name, (done * 100 / size.coerceAtLeast(1)).toInt())
            }
            val md = MessageDigest.getInstance("SHA-256")
            DataInputStreamOf(enc).use { input ->
                part.outputStream().use { out ->
                    while (true) {
                        val n = try { input.readInt() } catch (_: java.io.EOFException) { break }
                        if (n <= 28 || n > CLOUD_CHUNK + 64) error("云端文件格式错误")
                        val buf = ByteArray(n)
                        input.readFully(buf)
                        val plain = ClipSyncCrypto.open(keys.enc, buf) ?: error("解密失败（钥匙不同？）")
                        md.update(plain)
                        out.write(plain)
                    }
                }
            }
            if (hex(md.digest()) != sha) error("校验不通过")
            val uri = publishDownload(part, name, mime)
            Timber.i("clip sync: cloud received file %dB", size)
            xferEvent(XferEvent(key, name, from, false, size, size, XferEvent.State.Done, "经 OneDrive 收到，已存到 下载/Ifboard", uri))
            XferNotifier.received(app, key.hashCode(), from, name, uri, mime)
            runCatching { CloudDrive.delete(blobItem.id) }
            runCatching { CloudDrive.delete(ev.id) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "clip sync: cloud receive failed")
            xferEvent(XferEvent(key, name, from, false, 0, size, XferEvent.State.Failed, "OneDrive 下载失败：${e.message}"))
            XferNotifier.failed(app, key.hashCode(), "文件接收失败", "$name：${e.message}")
            if (e is IOException) cloudSeen.remove(ev.name) // 网络问题：下次再试
        } finally {
            enc.delete()
            part.delete()
            if (activeTransfers.decrementAndGet() == 0 && !keyboardVisible) {
                scheduleIdleClose()
                scheduleRelayClose()
            }
        }
    }

    private fun DataInputStreamOf(f: File) = java.io.DataInputStream(f.inputStream().buffered(1 shl 20))

    /** 连不上电脑、已登录 OneDrive：文件加密后经 OneDrive 发给目标设备（电脑或另一台手机） */
    private suspend fun cloudSendFiles(uris: List<Uri>, target: String?, progress: (Int, Int, String, Int) -> Unit): SendResult {
        target ?: return SendResult(0, uris.size, "还不知道要发给哪台设备：请先在同一网络下连上电脑一次")
        val keys = keys() ?: return SendResult(0, uris.size, "需要先设置配对码（Ifboard 设置 → 剪贴板同步配对）")
        val targetName = peers().firstOrNull { it.id == target }?.name ?: "电脑"
        var ok = 0
        var lastErr: String? = null
        activeTransfers.incrementAndGet()
        try {
            for ((i, uri) in uris.withIndex()) {
                val cr = app.contentResolver
                var rawName: String? = null
                runCatching {
                    cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) rawName = c.getString(0) }
                }
                val name = safeFileName(rawName ?: uri.lastPathSegment ?: "file")
                val mime = cr.getType(uri) ?: "application/octet-stream"
                val id = hex(ClipSyncCrypto.randomBytes(8))
                val key = "out-cloud-$id"
                val enc = File(File(app.cacheDir, "xfer").apply { mkdirs() }, "$id.cloudout")
                try {
                    progress(i + 1, uris.size, name, 0)
                    xferEvent(XferEvent(key, name, targetName, true, 0, 0, XferEvent.State.Running, "正在加密…"))
                    // 分块加密到缓存，同时算原文件 SHA-256
                    val md = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    (cr.openInputStream(uri) ?: error("无法读取 $name")).use { input ->
                        java.io.DataOutputStream(enc.outputStream().buffered(1 shl 20)).use { out ->
                            val buf = ByteArray(CLOUD_CHUNK)
                            while (true) {
                                var n = 0
                                while (n < buf.size) {
                                    val r = input.read(buf, n, buf.size - n)
                                    if (r < 0) break
                                    n += r
                                }
                                if (n <= 0) break
                                md.update(buf, 0, n)
                                size += n
                                val sealed = ClipSyncCrypto.seal(keys.enc, buf.copyOf(n))
                                out.writeInt(sealed.size)
                                out.write(sealed)
                                if (n < buf.size) break
                            }
                        }
                    }
                    CloudDrive.uploadFile("blob/$id.bin", enc) { done, total ->
                        val pct = (done * 100 / total.coerceAtLeast(1)).toInt()
                        progress(i + 1, uris.size, name, pct)
                        xferEvent(XferEvent(key, name, targetName, true, done * size / total.coerceAtLeast(1), size, XferEvent.State.Running, "经 OneDrive 上传"))
                    }
                    val m = ClipMessage.of(
                        "file", "id" to id, "name" to name, "size" to size, "sha" to hex(md.digest()), "mime" to mime,
                        "from" to deviceId(), "fromName" to myName(), "to" to target, "blob" to "$id.bin", "ts" to System.currentTimeMillis()
                    )
                    CloudDrive.upload("ev/" + eventName(System.currentTimeMillis(), deviceId(), id), ClipSyncCrypto.seal(keys.enc, m.encode()))
                    ok++
                    xferEvent(XferEvent(key, name, targetName, true, size, size, XferEvent.State.Relayed, "已经 OneDrive 送出，对方联网后自动下载"))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastErr = e.message
                    Timber.w(e, "clip sync: cloud send failed")
                    xferEvent(XferEvent(key, name, targetName, true, 0, 0, XferEvent.State.Failed, "OneDrive 发送失败：${e.message}"))
                } finally {
                    enc.delete()
                }
            }
        } finally {
            if (activeTransfers.decrementAndGet() == 0 && !keyboardVisible) {
                scheduleIdleClose()
                scheduleRelayClose()
            }
        }
        return if (ok == uris.size) SendResult(ok, 0, "已经 OneDrive 发送 $ok 个文件给 $targetName（对方联网后自动下载）")
        else SendResult(ok, uris.size - ok, "成功 $ok 个，失败 ${uris.size - ok} 个：${lastErr ?: "未知错误"}")
    }

    // ------------------------------------------------------------------ Cloudflare 中转传文件（CloudXfer）

    private val cfXferBusy = java.util.Collections.synchronizedSet(HashSet<String>())
    private val cfRetryAfter = ConcurrentHashMap<String, Long>()
    @Volatile
    private var lastCfXferPoll = 0L
    private val cfPollMutex = Mutex()

    /** 查一次发给本机的云中转传输并逐个接收；force = 收到推送或刚连上中转 */
    private suspend fun cfXferPoll(force: Boolean) {
        if (!org.fcitx.fcitx5.android.ifboard.Features.transferEnabled) return
        if (!isEnabled()) return
        val access = cloudAccess() ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastCfXferPoll < 20_000L) return
        if (!cfPollMutex.tryLock()) return
        try {
            lastCfXferPoll = now
            val x = CloudXfer(access)
            val list = runCatching { x.pending() }.getOrElse {
                Timber.w(it, "clip sync: cf xfer list failed")
                return
            }
            for (p in list) {
                if ((cfRetryAfter[p.xid] ?: 0L) > android.os.SystemClock.elapsedRealtime()) continue
                if (!cfXferBusy.add(p.xid)) continue
                try {
                    cfReceive(x, p)
                } finally {
                    cfXferBusy.remove(p.xid)
                }
            }
        } finally {
            cfPollMutex.unlock()
        }
    }

    private suspend fun cfReceive(x: CloudXfer, p: CloudXfer.Pending) {
        val m = runCatching { x.manifest(p.xid) }.getOrElse {
            Timber.w(it, "clip sync: cf manifest failed")
            return
        } ?: run {
            Timber.w("clip sync: cf manifest unreadable %s", p.xid)
            return
        }
        val name = safeFileName(m.name)
        val from = m.fromName
        val key = "cf-${m.xid}"
        val part = File(File(app.cacheDir, "xfer").apply { mkdirs() }, "${m.xid}.cfpart")
        activeTransfers.incrementAndGet()
        try {
            xferEvent(XferEvent(key, name, from, false, 0, m.size, XferEvent.State.Running, "经云中转下载"))
            XferNotifier.progress(app, key.hashCode(), "正在接收 $from 的文件（云中转）", name, 0)
            if (app.cacheDir.usableSpace < m.size * 2 + 64L * 1024 * 1024) error("手机存储空间不足")
            x.download(m, part) { got, total ->
                xferEvent(XferEvent(key, name, from, false, got, total, XferEvent.State.Running, "经云中转下载"))
                XferNotifier.progress(app, key.hashCode(), "正在接收 $from 的文件（云中转）", name, (got * 100 / total.coerceAtLeast(1)).toInt())
            }
            val uri = publishDownload(part, name, m.mime)
            x.ack(m.xid)
            Timber.i("clip sync: cf received file %dB", m.size)
            xferEvent(XferEvent(key, name, from, false, m.size, m.size, XferEvent.State.Done, "经云中转收到，已存到 下载/Ifboard", uri))
            XferNotifier.received(app, key.hashCode(), from, name, uri, m.mime)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "clip sync: cf receive failed")
            // 网络问题下次就再试；空间不够、存不进去的过十分钟再试，免得每次弹键盘都重下一遍
            if (e !is IOException) cfRetryAfter[p.xid] = android.os.SystemClock.elapsedRealtime() + 600_000L
            xferEvent(XferEvent(key, name, from, false, 0, m.size, XferEvent.State.Failed, "云中转下载失败：${e.message}"))
            XferNotifier.failed(app, key.hashCode(), "文件接收失败", "$name：${e.message}")
        } finally {
            part.delete()
            if (activeTransfers.decrementAndGet() == 0 && !keyboardVisible) {
                scheduleIdleClose()
                scheduleRelayClose()
            }
        }
    }

    /** 连不上电脑、填了中转地址：文件加密分块经云中转发给目标设备；中转放不下的回落到 OneDrive */
    private suspend fun cfSendFiles(access: CloudAccess, uris: List<Uri>, target: String, progress: (Int, Int, String, Int) -> Unit): SendResult {
        val targetName = peers().firstOrNull { it.id == target }?.name ?: "电脑"
        val x = CloudXfer(access)
        val cr = app.contentResolver
        var ok = 0
        var lastErr: String? = null
        val rejected = ArrayList<Uri>()
        activeTransfers.incrementAndGet()
        try {
            for ((i, uri) in uris.withIndex()) {
                var rawName: String? = null
                runCatching {
                    cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) rawName = c.getString(0) }
                }
                val name = safeFileName(rawName ?: uri.lastPathSegment ?: "file")
                val mime = cr.getType(uri) ?: "application/octet-stream"
                val key = "out-cf-${System.nanoTime()}"
                try {
                    progress(i + 1, uris.size, name, 0)
                    xferEvent(XferEvent(key, name, targetName, true, 0, 0, XferEvent.State.Running, "正在加密…"))
                    var total = 0L
                    x.send(name, mime, listOf(target), myName(), { cr.openInputStream(uri) ?: error("无法读取 $name") }) { done, size ->
                        total = size
                        progress(i + 1, uris.size, name, (done * 100 / size.coerceAtLeast(1)).toInt())
                        xferEvent(XferEvent(key, name, targetName, true, done, size, XferEvent.State.Running, "经云中转上传"))
                    }
                    ok++
                    xferEvent(XferEvent(key, name, targetName, true, total, total, XferEvent.State.Relayed, "已经云中转送出，对方联网后自动接收"))
                } catch (e: CloudXfer.RejectedException) {
                    rejected += uri
                    lastErr = e.message
                    xferEvent(XferEvent(key, name, targetName, true, 0, 0, XferEvent.State.Failed, "云中转：${e.message}"))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastErr = e.message
                    Timber.w(e, "clip sync: cf send failed")
                    xferEvent(XferEvent(key, name, targetName, true, 0, 0, XferEvent.State.Failed, "云中转发送失败：${e.message}"))
                }
            }
        } finally {
            if (activeTransfers.decrementAndGet() == 0 && !keyboardVisible) {
                scheduleIdleClose()
                scheduleRelayClose()
            }
        }
        if (rejected.isNotEmpty() && SyncPlan.oneDriveOn()) {
            val r = cloudSendFiles(rejected, target, progress)
            ok += r.ok
            if (r.failed > 0) lastErr = r.message
            else rejected.clear()
        }
        val failed = uris.size - ok
        return if (failed == 0) SendResult(ok, 0, "已经云中转发送 $ok 个文件给 $targetName（对方联网后自动接收）")
        else SendResult(ok, failed, "成功 $ok 个，失败 $failed 个：${lastErr ?: "未知错误"}")
    }

    // ------------------------------------------------------------------ 设备表与传输事件（传输页用）

    /** 一台设备；hub = 电脑（中转站） */
    data class Peer(val id: String, val name: String, val plat: String, val online: Boolean, val seen: Long, val hub: Boolean)

    /** 设备表变化（主线程回调） */
    var onPeersChanged: (() -> Unit)? = null

    /** 键盘里剪贴板面板的同步栏：单独一个，不和设置页抢回调 */
    var onPanelChanged: (() -> Unit)? = null

    private fun notifyPeers() {
        onPeersChanged?.invoke()
        onPanelChanged?.invoke()
    }

    /** 传输进度（主线程回调） */
    var onXfer: ((XferEvent) -> Unit)? = null

    /** 本机设备号 */
    fun myDeviceId(): String = deviceId()

    /** 电脑发来的设备表（不含本机）；没连上电脑时，在线状态以最后一次为准，但都标记为离线 */
    fun peers(): List<Peer> {
        val raw = sp.getString(PREF_PEERS, null) ?: return emptyList()
        val connected = session?.alive == true
        return parsePeers(raw).filter { it.id != deviceId() }.map { if (connected) it else it.copy(online = false) }
    }

    private fun parsePeers(raw: String): List<Peer> = runCatching {
        (kotlinx.serialization.json.Json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonArray).mapNotNull { el ->
            val o = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            fun str(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content
            val id = str("id") ?: return@mapNotNull null
            Peer(
                id, str("name") ?: "设备", str("plat") ?: "android",
                str("online") == "true", str("seen")?.toLongOrNull() ?: 0L, str("hub") == "true"
            )
        }
    }.getOrDefault(emptyList())

    private const val CARD_DIR = "Ifboard/_devices"
    private const val PREF_CARD = "ifb_clip_card_stamp"
    private const val CARD_REPUBLISH_MS = 7L * 24 * 60 * 60 * 1000
    private const val CARD_READ_MS = 30L * 60 * 1000
    @Volatile
    private var lastCardReadMs = 0L

    /**
     * 在 Cloudflare 文件存储里放本机的「设备名片」（设备号、名字、是不是电脑，和其他文件一样加密），
     * 并读回其他设备的名片补进设备表：只走云中转、从没在局域网连上过的设备靠它才知道把文件发给谁。
     * 名片目录以下划线开头，各端的词库同步都会跳过它。
     */
    internal fun syncCloudCards(access: CloudAccess, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastCardReadMs < CARD_READ_MS) return
        lastCardReadMs = now
        val store = org.fcitx.fcitx5.android.ifboard.CloudStore(access)
        val me = deviceId()
        val card = kotlinx.serialization.json.buildJsonObject {
            put("id", kotlinx.serialization.json.JsonPrimitive(me))
            put("name", kotlinx.serialization.json.JsonPrimitive(myName()))
            put("plat", kotlinx.serialization.json.JsonPrimitive("android"))
            put("hub", kotlinx.serialization.json.JsonPrimitive(false))
        }.toString()
        val cardHash = (access.baseUrl + access.room + card).hashCode().toString()
        val stamp = sp.getString(PREF_CARD, null)?.split('|')
        if (stamp?.getOrNull(0) != cardHash || now - (stamp.getOrNull(1)?.toLongOrNull() ?: 0L) > CARD_REPUBLISH_MS) {
            store.put("$CARD_DIR/$me.json", card.toByteArray(Charsets.UTF_8), "application/json")
            sp.edit().putString(PREF_CARD, "$cardHash|$now").apply()
        }
        val known = peers().map { it.id }.toSet()
        val found = store.list(CARD_DIR).filter { it.endsWith(".json") && it.removeSuffix(".json") != me && it.removeSuffix(".json") !in known }
            .mapNotNull { name ->
                val blob = runCatching { store.getWithMeta("$CARD_DIR/$name") }.getOrNull() ?: return@mapNotNull null
                val o = runCatching {
                    kotlinx.serialization.json.Json.parseToJsonElement(String(blob.bytes, Charsets.UTF_8)) as kotlinx.serialization.json.JsonObject
                }.getOrNull() ?: return@mapNotNull null
                fun str(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content
                val id = str("id")?.takeIf { it == name.removeSuffix(".json") } ?: return@mapNotNull null
                kotlinx.serialization.json.buildJsonObject {
                    put("id", kotlinx.serialization.json.JsonPrimitive(id))
                    put("name", kotlinx.serialization.json.JsonPrimitive(str("name") ?: "设备"))
                    put("plat", kotlinx.serialization.json.JsonPrimitive(str("plat") ?: "android"))
                    put("online", kotlinx.serialization.json.JsonPrimitive(false))
                    put("seen", kotlinx.serialization.json.JsonPrimitive(blob.lastModifiedMs))
                    put("hub", kotlinx.serialization.json.JsonPrimitive(str("hub") == "true"))
                }
            }
        if (found.isEmpty()) return
        val old = sp.getString(PREF_PEERS, null)?.let {
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) as kotlinx.serialization.json.JsonArray }.getOrNull()
        }.orEmpty()
        sp.edit().putString(PREF_PEERS, kotlinx.serialization.json.JsonArray(old + found).toString()).apply()
        Timber.i("clip sync: %d device(s) learned from cloud cards", found.size)
        main.post { notifyPeers() }
    }

    private fun onPeers(s: Session, body: ByteArray) {
        val raw = String(body, Charsets.UTF_8)
        if (parsePeers(raw).isEmpty()) return
        sp.edit().putString(PREF_PEERS, raw).apply()
        Timber.i("clip sync: peers updated from %s", s.peerName)
        main.post { notifyPeers() }
    }

    /** 电脑点了「立即同步」：把最近 30 分钟本机复制的内容重发一遍（电脑按编号去重） */
    private fun resendRecent(s: Session) = scope.launch {
        val cutoff = System.currentTimeMillis() - FRESH_MS
        val items = synchronized(history) {
            pruneExpiredHistoryLocked(cutoff)
            history.filter { it.ts >= cutoff }
        }
        // 已经有更新的内容（例如电脑上刚复制的）：旧的只进电脑的剪贴板面板，不盖掉正在用的
        val stale = s.peerHist && items.none { !it.hist && it.ts >= lastClipTs() }
        for (it in items) {
            if (it.hist && !s.peerHist) continue
            val out = if (stale && !it.hist) HistItem(it.id, it.mime, it.ts, it.data, it.file, hist = true) else it
            if (!send(s, clipMessage(s, out))) break
            markKnown(it)
            delay(60)
        }
        Timber.i("clip sync: resent %d recent item(s) on request", items.size)
    }

    /**
     * 手动同步（传输页按钮）：马上重连电脑，互相补发错过的内容；连不上电脑时立即检查网盘中转。
     * @return 给界面显示的结果
     */
    suspend fun syncNow(): String = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (!isEnabled()) return@withContext "剪贴板同步未开启"
        lastLanFailMs = 0L
        bgLanFails = 0
        resetRelayBackoff()
        PinSync.check()
        syncScreenshots()
        val s = ensureSession()
        if (s != null) {
            resendRecent(s)
            if (s.ver >= 2) send(s, ClipMessage.of("syncreq", "s" to s.s, "c" to s.c, "last" to sp.getString(PREF_LAST_PC, ""), "got" to gotIds()))
            return@withContext "已与 ${s.peerName} 同步"
        }
        if (cloudAccess() != null) {
            // 连上中转时别的设备最后复制的内容会自动补发过来
            val up = if (relay.isConnected) { relay.syncOrReconnect(); true } else ensureRelay() && relay.awaitOpen()
            if (up) {
                cfXferPoll(force = true)
                return@withContext "已经云中转同步"
            }
        }
        pullDav(force = true)
        when {
            SyncPlan.oneDriveOn() -> "没连上电脑，已检查 OneDrive"
            creds() != null -> "没连上电脑，已检查 WebDAV 中转"
            else -> "没连上电脑"
        }
    }

    /** 本机的显示名：在任一设备上改过名就用新名字（电脑的设备表里带着），否则用系统设备名 */
    fun myName(): String {
        val raw = sp.getString(PREF_PEERS, null)
        return raw?.let { parsePeers(it).firstOrNull { p -> p.id == deviceId() }?.name } ?: deviceLabel()
    }

    /**
     * 给某台设备改名（含本机、电脑、其他手机）：发给电脑，电脑存进名册后把新设备表推给所有设备。
     * 需要连着电脑；name 为空表示恢复默认名字。
     * @return null 表示成功，否则为失败原因
     */
    suspend fun rename(id: String, name: String): String? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (!isEnabled()) return@withContext "请先开启剪贴板同步"
        val s = ensureSession() ?: return@withContext "没连上电脑：改名要经电脑同步给所有设备"
        if (s.ver < 2) return@withContext "电脑上的 Ifboard 版本太旧，请先更新电脑端"
        if (!send(s, ClipMessage.of("rename", "s" to s.s, "c" to s.c, "id" to id, "name" to name.trim().take(40))))
            return@withContext "连接已断开"
        null
    }

    private fun xferEvent(e: XferEvent) {
        main.post { onXfer?.invoke(e) }
    }

    // ------------------------------------------------------------------ helpers

    @Synchronized
    private fun keys(): ClipSyncKeys? {
        cachedKeys?.let { return it }
        // 旧版（≤1.3.6）把由 WebDAV 密码推导出的密钥明文缓存在设置里：清掉
        if (sp.contains(PREF_KEYS)) sp.edit().remove(PREF_KEYS).apply()
        val secret = PairingStore.load(sp) ?: return null
        return ClipSyncKeys.fromSecret(secret).also {
            secret.fill(0)
            cachedKeys = it
        }
    }

    /** 设备名：优先用系统设置里的「设备名称」，没有时用型号 */
    internal fun deviceLabel(): String = runCatching {
        android.provider.Settings.Global.getString(app.contentResolver, "device_name")
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: Build.MODEL

    private fun deviceId(): String = sp.getString(PREF_ID, null) ?: ("ad" + hex(ClipSyncCrypto.randomBytes(5))).also {
        sp.edit().putString(PREF_ID, it).apply()
    }

    /** @return true 表示首次见到该 id */
    @Synchronized
    private fun rememberSeen(id: String): Boolean {
        if (seenIds.containsKey(id)) return false
        seenIds[id] = System.currentTimeMillis()
        if (seenIds.size > 256) seenIds.keys.iterator().let { it.next(); it.remove() }
        return true
    }

    private fun hashOf(mime: String, data: ByteArray): String =
        hex(MessageDigest.getInstance("SHA-256").apply { update("$mime\n".toByteArray()); update(data) }.digest())

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun setStatus(s: String) {
        status = s
        main.post {
            onStatusChanged?.invoke(s)
            notifyPeers()
        }
    }
}

/**
 * 判断本机剪贴板变更是否应被防回传规则拦截（顶层纯函数，便于 JVM 单元测试）。
 * 用户主动在剪贴板面板点击「复制」（[force] = true）时绕过拦截，强制重新同步。
 */
internal fun shouldSuppressClipPublish(force: Boolean, suppressed: Boolean, ownWrite: Boolean): Boolean =
    !force && (suppressed || ownWrite)

/** 记住最近发出去的一条：[windowMs] 内同样的内容再次出现，算是别的软件重写剪贴板，不是新复制 */
internal class JustSent(private val windowMs: Long = 10_000L) {
    private var hash: String? = null
    private var at = 0L

    /** 可以发时记下并返回 true；和刚发过的一样就返回 false */
    @Synchronized
    fun take(hash: String, now: Long): Boolean {
        if (hash == this.hash && now - at in 0..windowMs) return false
        this.hash = hash
        at = now
        return true
    }

    /** 不传参数时全忘掉；传了就只在记着的是它时忘掉 */
    @Synchronized
    fun forget(hash: String? = null) {
        if (hash == null || hash == this.hash) this.hash = null
    }
}
