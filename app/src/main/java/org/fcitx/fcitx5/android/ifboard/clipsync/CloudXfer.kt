/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 跨网络传文件走 Cloudflare 中转（cloudflare/relay 的 /v1/<room>/x 接口）。
 * 必须与 windows/IfboardWin、ios/Shared 里的实现逐字节兼容。
 *
 *   xid    = 16 字节随机数的十六进制（32 位）
 *   第 n 块 = seal(store, "IFBX1:" + xid + ":" + n, 明文第 n 个 4 MiB)        n 从 0 起；空文件也有 1 块（空明文）
 *   清单   = seal(store, "IFBX0", JSON{v:1, xid, name, size, sha, mime, chunks, from, fromName, to:[设备号], ts})
 *   seal   = nonce(12) | AES-256-GCM 密文 | tag(16)（与 CloudStore 相同）
 *   鉴权   = Authorization: Bearer <token>；每个请求都带 X-Ifb-Dev: <本机设备号>
 *
 *   发送：PUT 各块 → POST 清单（X-Ifb-To、X-Ifb-Chunks）；中转向在线的目标设备推文本 "xfer <xid>"
 *   接收：GET /x 列出待收 → GET 清单 → 逐块 GET、解密、核对 SHA-256 → DELETE 确认
 */
package org.fcitx.fcitx5.android.ifboard.clipsync

import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.fcitx.fcitx5.android.ifboard.CloudStore
import org.fcitx.fcitx5.android.ifboard.IfboardHttp
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal class CloudXfer(private val access: ClipSync.CloudAccess) {

    companion object {
        const val CHUNK = 4 * 1024 * 1024
        const val MAX_CHUNKS = 25
        /** 单个文件上限（与中转一致）；更大的走 OneDrive / WebDAV */
        const val MAX_FILE = CHUNK.toLong() * MAX_CHUNKS
        private val AAD_MANIFEST = "IFBX0".toByteArray()
        private val OCTET = "application/octet-stream".toMediaType()

        /** 每块 4 MiB：写超时放宽，慢网络也能传完一块 */
        private val http by lazy {
            IfboardHttp.shared.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .build()
        }

        private fun call(r: Request) = http.newCall(r).execute()

        fun chunkAad(xid: String, n: Int) = "IFBX1:$xid:$n".toByteArray()

        fun chunkCount(size: Long): Int = if (size <= 0) 1 else ((size + CHUNK - 1) / CHUNK).toInt()

        fun newXid(): String = ClipSyncCrypto.randomBytes(16).joinToString("") { "%02x".format(it) }

        fun sealManifest(store: ByteArray, m: Manifest): ByteArray {
            val j = buildJsonObject {
                put("v", 1); put("xid", m.xid); put("name", m.name); put("size", m.size); put("sha", m.sha)
                put("mime", m.mime); put("chunks", m.chunks); put("from", m.from); put("fromName", m.fromName)
                put("to", buildJsonArray { m.to.forEach { add(JsonPrimitive(it)) } }); put("ts", m.ts)
            }
            return CloudStore.seal(store, AAD_MANIFEST, j.toString().toByteArray(Charsets.UTF_8))
        }

        fun openManifest(store: ByteArray, sealed: ByteArray): Manifest? = runCatching {
            val plain = CloudStore.open(store, AAD_MANIFEST, sealed) ?: return null
            val o = Json.parseToJsonElement(plain.toString(Charsets.UTF_8)) as JsonObject
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            fun l(k: String) = (o[k] as? JsonPrimitive)?.longOrNull
            Manifest(
                xid = s("xid") ?: return null,
                name = s("name") ?: "file",
                size = l("size") ?: return null,
                sha = s("sha")?.lowercase() ?: return null,
                mime = s("mime") ?: "application/octet-stream",
                chunks = l("chunks")?.toInt() ?: return null,
                from = s("from").orEmpty(),
                fromName = s("fromName") ?: "设备",
                to = (o["to"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                ts = l("ts") ?: 0L
            )
        }.getOrNull()
    }

    data class Manifest(
        val xid: String, val name: String, val size: Long, val sha: String, val mime: String, val chunks: Int,
        val from: String, val fromName: String, val to: List<String>, val ts: Long
    )

    data class Pending(val xid: String, val ts: Long, val chunks: Int, val size: Long)

    /** 不必重试的错误（鉴权失败、请求被拒） */
    open class NoRetryException(msg: String) : IOException(msg)

    /** 中转拒绝（空间满、文件过大）：调用方应回落到 OneDrive / WebDAV */
    class RejectedException(msg: String) : NoRetryException(msg)

    private val root = "${access.baseUrl.trimEnd('/')}/v1/${access.room}/x"

    private fun req(url: String) = Request.Builder().url(url)
        .header("Authorization", "Bearer ${access.token}")
        .header("X-Ifb-Dev", access.dev)

    private fun fail(code: Int, what: String): Nothing = when (code) {
        413 -> throw RejectedException("云中转空间已满或文件过大")
        401 -> throw NoRetryException("云中转拒绝访问（配对码不一致？）")
        else -> throw NoRetryException("$what（$code）")
    }

    /** 网络抖动时重试几次（只重试 IO 错误和 5xx/429），使用协程 delay 不占线程 */
    private suspend fun <T> retry(times: Int = 3, block: () -> T): T {
        var last: Exception? = null
        repeat(times) { attempt ->
            try {
                return block()
            } catch (e: NoRetryException) {
                throw e
            } catch (e: IOException) {
                last = e
                if (attempt + 1 < times) delay(800L * (attempt + 1))
            }
        }
        throw last ?: IOException("unknown")
    }

    private class Retryable(code: Int) : IOException("HTTP $code")

    /**
     * 发送一个文件。open() 每次返回一个新的输入流（第一遍算 SHA-256 和大小，第二遍分块上传）。
     * progress(已上传字节, 总字节)。成功返回 xid；中转拒绝抛 RejectedException。
     */
    suspend fun send(
        name: String, mime: String, to: List<String>, fromName: String,
        open: () -> InputStream, progress: (Long, Long) -> Unit
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val buf = ByteArray(CHUNK)
        open().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                size += n
                if (size > MAX_FILE) throw RejectedException("文件超过 ${MAX_FILE / 1024 / 1024} MB，云中转放不下")
            }
        }
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        val chunks = chunkCount(size)
        val xid = newXid()
        progress(0, size)
        try {
            var sent = 0L
            open().use { input ->
                for (i in 0 until chunks) {
                    var n = 0
                    while (n < CHUNK) {
                        val r = input.read(buf, n, CHUNK - n)
                        if (r < 0) break
                        n += r
                    }
                    val sealed = CloudStore.seal(access.store, chunkAad(xid, i), buf.copyOf(n))
                    retry {
                        call(req("$root/$xid/$i").put(sealed.toRequestBody(OCTET)).build()).use { resp ->
                            when {
                                resp.isSuccessful -> Unit
                                resp.code >= 500 || resp.code == 429 -> throw Retryable(resp.code)
                                else -> fail(resp.code, "上传失败")
                            }
                        }
                    }
                    sent += n
                    progress(sent, size)
                }
            }
            val manifest = sealManifest(
                access.store,
                Manifest(xid, name, size, sha, mime, chunks, access.dev, fromName, to, System.currentTimeMillis())
            )
            retry {
                call(
                    req("$root/$xid").header("X-Ifb-To", to.joinToString(",")).header("X-Ifb-Chunks", chunks.toString())
                        .post(manifest.toRequestBody(OCTET)).build()
                ).use { resp ->
                    when {
                        resp.isSuccessful -> Unit
                        resp.code >= 500 || resp.code == 429 -> throw Retryable(resp.code)
                        else -> fail(resp.code, "提交失败")
                    }
                }
            }
            return xid
        } catch (e: Exception) {
            // 没发完：撤回已上传的部分，免得占着房间空间
            runCatching { call(req("$root/$xid").delete().build()).close() }
            throw e
        }
    }

    /** 发给本机、还没收的传输 */
    suspend fun pending(): List<Pending> = retry {
        call(req(root).get().build()).use { resp ->
            if (!resp.isSuccessful) {
                if (resp.code >= 500 || resp.code == 429) throw Retryable(resp.code)
                fail(resp.code, "读取待收列表失败")
            }
            val j = Json.parseToJsonElement(resp.body?.string().orEmpty()) as JsonObject
            (j["xfers"] as? JsonArray)?.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
                fun l(k: String) = (o[k] as? JsonPrimitive)?.longOrNull
                Pending(s("xid") ?: return@mapNotNull null, l("ts") ?: 0, l("chunks")?.toInt() ?: 0, l("size") ?: 0)
            } ?: emptyList()
        }
    }

    private suspend fun getBytes(url: String, what: String): ByteArray = retry {
        call(req(url).get().build()).use { resp ->
            if (!resp.isSuccessful) {
                if (resp.code >= 500 || resp.code == 429) throw Retryable(resp.code)
                fail(resp.code, what)
            }
            resp.body?.bytes() ?: throw IOException(what)
        }
    }

    /** 取清单；解不开（别的钥匙）或与 xid 对不上返回 null */
    suspend fun manifest(xid: String): Manifest? =
        openManifest(access.store, getBytes("$root/$xid", "读取清单失败"))?.takeIf { it.xid == xid }

    /**
     * 把整份文件下载、解密到 out，核对大小和 SHA-256；progress(已收字节, 总字节)。
     * 不一致抛异常（out 里是半成品，由调用方删除）。
     */
    suspend fun download(m: Manifest, out: File, progress: (Long, Long) -> Unit) {
        if (m.chunks !in 1..MAX_CHUNKS) throw IOException("清单格式错误")
        val md = MessageDigest.getInstance("SHA-256")
        var got = 0L
        out.outputStream().buffered(1 shl 20).use { os ->
            for (i in 0 until m.chunks) {
                val sealed = getBytes("$root/${m.xid}/$i", "下载失败")
                val plain = CloudStore.open(access.store, chunkAad(m.xid, i), sealed) ?: throw IOException("解密失败（钥匙不同？）")
                md.update(plain)
                os.write(plain)
                got += plain.size
                progress(got, m.size)
            }
        }
        if (got != m.size) throw IOException("大小不符")
        if (md.digest().joinToString("") { "%02x".format(it) } != m.sha) throw IOException("校验不通过")
    }

    /** 收完确认（所有目标都确认后中转删除）；发送方调用则为撤回 */
    fun ack(xid: String) {
        runCatching { call(req("$root/$xid").delete().build()).close() }
    }
}
