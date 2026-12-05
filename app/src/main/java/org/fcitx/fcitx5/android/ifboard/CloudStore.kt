/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: Cloudflare 文件存储（cloudflare/relay 的 /v1/<room>/f 接口），给词库 / 设置同步用。
 * 必须与 windows/IfboardWin/Services/CloudStore.cs、ios/Shared/CloudStore.swift 逐字节兼容。
 *
 *   id      = hex(HMAC(store, "f:" + 路径)) 前 32 位      —— 中转看不出文件名
 *   meta    = seal(store, "IFBM1", JSON{p, s, m, d, z}) 的 base64
 *             p 路径、s 明文 SHA-256、m 写入方本地时间（毫秒）、d 写入设备、z 明文大小
 *   内容    = seal(store, "IFBF1", 标志(1) + 数据)，标志 0 = 原样，1 = raw DEFLATE（RFC 1951，无 zlib/gzip 头）
 *   seal    = nonce(12) | AES-256-GCM 密文 | tag(16)，AAD 如上
 *   鉴权    = Authorization: Bearer <token>
 */
package org.fcitx.fcitx5.android.ifboard

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSyncCrypto
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSyncKeys
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class CloudStore(private val access: ClipSync.CloudAccess) : SettingsSync.RemoteStore {

    data class Entry(val id: String, val path: String, val ver: Long, val ts: Long, val sha256: String, val device: String)

    companion object {
        private val AAD_FILE = "IFBF1".toByteArray()
        private val AAD_META = "IFBM1".toByteArray()
        private const val NONCE_LEN = 12
        private val random = SecureRandom()
        private val OCTET = "application/octet-stream".toMediaType()

        fun normPath(path: String) = path.trim('/')

        fun fileId(store: ByteArray, path: String): String =
            ClipSyncKeys.hmac(store, "f:${normPath(path)}".toByteArray(Charsets.UTF_8))
                .copyOf(16).joinToString("") { "%02x".format(it) }

        fun sha256Hex(b: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

        fun seal(key: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray {
            val nonce = ByteArray(NONCE_LEN).also { random.nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(aad)
            return nonce + c.doFinal(plain)
        }

        fun open(key: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? = runCatching {
            if (sealed.size < NONCE_LEN + 16) return null
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, NONCE_LEN))
            c.updateAAD(aad)
            c.doFinal(sealed, NONCE_LEN, sealed.size - NONCE_LEN)
        }.getOrNull()

        /** 标志 + 数据：压缩后没变小就原样存 */
        fun pack(plain: ByteArray): ByteArray {
            val d = Deflater(Deflater.BEST_COMPRESSION, true)
            d.setInput(plain)
            d.finish()
            val out = ByteArrayOutputStream(plain.size / 3 + 64)
            val buf = ByteArray(64 * 1024)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            d.end()
            val z = out.toByteArray()
            return if (z.size < plain.size) byteArrayOf(1) + z else byteArrayOf(0) + plain
        }

        fun unpack(packed: ByteArray): ByteArray? {
            if (packed.isEmpty()) return null
            return when (packed[0].toInt()) {
                0 -> packed.copyOfRange(1, packed.size)
                1 -> runCatching {
                    val inf = Inflater(true)
                    inf.setInput(packed, 1, packed.size - 1)
                    val out = ByteArrayOutputStream(packed.size * 3)
                    val buf = ByteArray(64 * 1024)
                    while (!inf.finished()) {
                        val n = inf.inflate(buf)
                        if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                        out.write(buf, 0, n)
                    }
                    val ok = inf.finished()
                    inf.end()
                    if (ok) out.toByteArray() else null
                }.getOrNull()
                else -> null
            }
        }

        fun sealContent(store: ByteArray, plain: ByteArray) = seal(store, AAD_FILE, pack(plain))

        fun openContent(store: ByteArray, sealed: ByteArray): ByteArray? =
            open(store, AAD_FILE, sealed)?.let { unpack(it) }

        fun sealMeta(store: ByteArray, path: String, sha: String, mtime: Long, dev: String, size: Int): String {
            val j = buildJsonObject {
                put("p", normPath(path)); put("s", sha); put("m", mtime); put("d", dev); put("z", size)
            }
            return Base64.getEncoder().encodeToString(seal(store, AAD_META, j.toString().toByteArray(Charsets.UTF_8)))
        }

        fun openMeta(store: ByteArray, b64: String): JsonObject? = runCatching {
            val plain = open(store, AAD_META, Base64.getDecoder().decode(b64)) ?: return null
            Json.parseToJsonElement(plain.toString(Charsets.UTF_8)) as? JsonObject
        }.getOrNull()

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.longOrNull
    }

    private val root = "${access.baseUrl.trimEnd('/')}/v1/${access.room}/f"
    private var listing: Map<String, Entry>? = null

    var used = 0L
        private set
    var quota = 0L
        private set

    private fun req(url: String) = Request.Builder().url(url)
        .header("Authorization", "Bearer ${access.token}")
        .header("X-Ifb-Dev", access.dev)

    private fun fail(code: Int, what: String): Nothing = error(
        when (code) {
            401 -> "云中转拒绝访问：这个房间已被别的口令占用（请重新生成配对码）"
            413 -> "云端空间已满或文件过大"
            429 -> "云中转请求过多，请稍后再试"
            else -> "$what（$code）"
        }
    )

    /** 拉一次完整列表（几十条），解开每条的 meta；解不开的（别的钥匙写的）忽略 */
    fun refresh(): Map<String, Entry> {
        IfboardSync.executeFriendly(IfboardSync.http, req(root).get().build()).use { resp ->
            if (!resp.isSuccessful) fail(resp.code, "读取云端列表失败")
            val j = Json.parseToJsonElement(resp.body?.string().orEmpty()) as JsonObject
            used = j.num("used") ?: 0
            quota = j.num("quota") ?: 0
            val out = HashMap<String, Entry>()
            (j["files"] as? JsonArray)?.forEach { el ->
                val f = el as? JsonObject ?: return@forEach
                val id = f.str("id") ?: return@forEach
                val meta = f.str("meta")?.let { openMeta(access.store, it) } ?: return@forEach
                val path = meta.str("p") ?: return@forEach
                if (fileId(access.store, path) != id) return@forEach // meta 与 id 对不上：不认
                out[path] = Entry(id, path, f.num("ver") ?: 0, f.num("ts") ?: 0, meta.str("s").orEmpty(), meta.str("d").orEmpty())
            }
            listing = out
            return out
        }
    }

    fun entries(): Map<String, Entry> = listing ?: refresh()

    fun entry(path: String): Entry? = entries()[normPath(path)]

    override fun mkcol(path: String) {}

    /** 直接子项；文件夹以 "/" 结尾（与 WebDAV 的 list 一致） */
    override fun list(path: String): List<String> {
        val dir = normPath(path)
        val prefix = if (dir.isEmpty()) "" else "$dir/"
        return entries().keys.asSequence()
            .filter { it.startsWith(prefix) && it.length > prefix.length }
            .map { val rest = it.substring(prefix.length); if ('/' in rest) rest.substringBefore('/') + "/" else rest }
            .distinct().toList()
    }

    override fun getWithMeta(path: String): SettingsSync.RemoteBlob? {
        val e = entry(path) ?: return null
        IfboardSync.executeFriendly(IfboardSync.http, req("$root/${e.id}").get().build()).use { resp ->
            if (resp.code == 404) return null
            if (!resp.isSuccessful) fail(resp.code, "下载失败")
            val sealed = resp.body?.bytes() ?: return null
            val plain = openContent(access.store, sealed) ?: run {
                Timber.w("cloud store: cannot decrypt %s", e.id)
                return null
            }
            return SettingsSync.RemoteBlob(plain, resp.header("X-Ifb-Ts")?.toLongOrNull() ?: e.ts)
        }
    }

    fun get(path: String): ByteArray? = getWithMeta(path)?.bytes

    override fun put(path: String, bytes: ByteArray, contentType: String) {
        val p = normPath(path)
        val id = fileId(access.store, p)
        val sha = sha256Hex(bytes)
        val meta = sealMeta(access.store, p, sha, System.currentTimeMillis(), access.dev, bytes.size)
        val body = sealContent(access.store, bytes).toRequestBody(OCTET)
        IfboardSync.executeFriendly(IfboardSync.http, req("$root/$id").header("X-Ifb-Meta", meta).put(body).build()).use { resp ->
            if (!resp.isSuccessful) fail(resp.code, "上传失败")
            val j = runCatching { Json.parseToJsonElement(resp.body?.string().orEmpty()) as JsonObject }.getOrNull()
            listing = listing?.toMutableMap()?.apply {
                put(p, Entry(id, p, j?.num("ver") ?: 0, j?.num("ts") ?: System.currentTimeMillis(), sha, access.dev))
            }
        }
    }

    fun delete(path: String) {
        val p = normPath(path)
        IfboardSync.executeFriendly(IfboardSync.http, req("$root/${fileId(access.store, p)}").delete().build()).use { resp ->
            if (!resp.isSuccessful && resp.code != 404) fail(resp.code, "删除失败")
        }
        listing = listing?.toMutableMap()?.apply { remove(p) }
    }
}
