/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard clipboard sync: pairing keys, authenticated LAN handshake, encryption and message framing.
 * Must stay byte-compatible with windows/IfboardWin/Services/ClipSyncCrypto.cs.
 */
package org.fcitx.fcitx5.android.ifboard.clipsync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * v3（1.3.7 起）：钥匙来自**随机配对码**，与 WebDAV 账号彻底无关——服务商拿不到，也无法暴力破解。
 *   P    = 15 字节随机数（120 位），界面上显示为 24 位 Crockford Base32 配对码
 *   root = HMAC(key = "ifboard-pair-v3", P)
 *   enc  = HMAC(root, "cloud")  网盘 / OneDrive 中转内容的 AES-256-GCM 密钥
 *   disc = HMAC(root, "disc")   局域网发现的请求 / 回应校验
 *   auth = HMAC(root, "auth")   局域网握手认证（ECDH 临时密钥 + 认证 → 每次连接独立的会话密钥，前向保密）
 *   room = HMAC(root, "room")   Cloudflare 中转的房间号（十六进制）；中转只看得到它，反推不出其他钥匙
 *   fp   = HMAC(root, "fp") 前 4 字节，仅用于界面上核对两端是否同一把钥匙
 *   store = HMAC(root, "store")  Cloudflare 文件存储（词库 / 设置）的内容与文件名钥匙，见 CloudStore
 *   token = HMAC(root, "token")  Cloudflare 文件存储的访问口令（十六进制）；中转只保存它的 SHA-256
 */
class ClipSyncKeys private constructor(
    val enc: ByteArray,
    val disc: ByteArray,
    val auth: ByteArray,
    val room: String,
    val fingerprint: String,
    val store: ByteArray,
    val token: String
) {

    companion object {
        const val SECRET_LEN = 15
        private val ROOT_LABEL = "ifboard-pair-v3".toByteArray()

        fun fromSecret(secret: ByteArray): ClipSyncKeys {
            require(secret.size == SECRET_LEN) { "bad pairing secret" }
            val root = hmac(ROOT_LABEL, secret)
            val enc = hmac(root, "cloud".toByteArray())
            val disc = hmac(root, "disc".toByteArray())
            val auth = hmac(root, "auth".toByteArray())
            val room = hmac(root, "room".toByteArray()).joinToString("") { "%02x".format(it) }
            val fp = hmac(root, "fp".toByteArray()).copyOf(4).joinToString("") { "%02x".format(it) }
            val store = hmac(root, "store".toByteArray())
            val token = hmac(root, "token".toByteArray()).joinToString("") { "%02x".format(it) }
            root.fill(0)
            return ClipSyncKeys(enc, disc, auth, room, fp, store, token)
        }

        fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

        fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply {
                init(SecretKeySpec(key, "HmacSHA256"))
                parts.forEach { update(it) }
            }.doFinal()
    }
}

/** 配对码：Crockford Base32（不含 I L O U，输入时大小写、空格、横线、易混字母都能容错） */
object PairingCode {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    const val LENGTH = 24

    fun generate(): ByteArray = ClipSyncCrypto.randomBytes(ClipSyncKeys.SECRET_LEN)

    fun format(secret: ByteArray): String {
        val sb = StringBuilder()
        var buf = 0
        var bits = 0
        for (b in secret) {
            buf = (buf shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                sb.append(ALPHABET[(buf ushr bits) and 31])
            }
        }
        return sb.chunked(4).joinToString("-")
    }

    /** 解析失败（长度不对、含非法字符）返回 null */
    fun parse(input: String): ByteArray? {
        val s = input.uppercase().filter { !it.isWhitespace() && it != '-' }
            .map { c -> when (c) { 'O' -> '0'; 'I', 'L' -> '1'; else -> c } }
        if (s.size != LENGTH) return null
        val out = ByteArray(ClipSyncKeys.SECRET_LEN)
        var buf = 0
        var bits = 0
        var n = 0
        for (c in s) {
            val v = ALPHABET.indexOf(c)
            if (v < 0) return null
            buf = (buf shl 5) or v
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out[n++] = (buf ushr bits).toByte()
            }
        }
        return out
    }
}

/**
 * 局域网握手（电脑 = 服务端 S，手机 = 客户端 C），每一帧都是 4 字节大端长度 + 内容：
 *   A  S→C  "IFS3" | Qs(65) | ns(16)
 *   B  C→S  "IFC3" | Qc(65) | nc(16) | HMAC(auth, "C" | A | B 的前 85 字节)
 *   K  S→C  "IFK3" | HMAC(auth, "S" | A | B)
 *   Z = ECDH(P-256) 的 x 坐标；prk = HMAC(auth, Z)；th = SHA256(A | B)
 *   c2s = HMAC(prk, "c2s" | th)，s2c = HMAC(prk, "s2c" | th)
 * 没有配对码的一方算不出 HMAC，握手直接失败；临时密钥用完即弃，事后泄露配对码也解不开录下的流量。
 */
object ClipHandshake {
    val MAGIC_S = "IFS3".toByteArray()
    val MAGIC_C = "IFC3".toByteArray()
    val MAGIC_K = "IFK3".toByteArray()
    const val PUB_LEN = 65
    const val A_LEN = 4 + PUB_LEN + 16
    const val B_LEN = 4 + PUB_LEN + 16 + 32
    const val K_LEN = 4 + 32

    fun macC(auth: ByteArray, a: ByteArray, bPrefix: ByteArray) = ClipSyncKeys.hmac(auth, "C".toByteArray(), a, bPrefix)

    fun macS(auth: ByteArray, a: ByteArray, b: ByteArray) = ClipSyncKeys.hmac(auth, "S".toByteArray(), a, b)

    /** 返回 (c2s, s2c) */
    fun sessionKeys(auth: ByteArray, z: ByteArray, a: ByteArray, b: ByteArray): Pair<ByteArray, ByteArray> {
        val prk = ClipSyncKeys.hmac(auth, z)
        val th = java.security.MessageDigest.getInstance("SHA-256").run { update(a); digest(b) }
        val c2s = ClipSyncKeys.hmac(prk, "c2s".toByteArray(), th)
        val s2c = ClipSyncKeys.hmac(prk, "s2c".toByteArray(), th)
        prk.fill(0)
        return c2s to s2c
    }

    private val curve: java.security.spec.ECParameterSpec by lazy {
        val kpg = java.security.KeyPairGenerator.getInstance("EC")
        kpg.initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        (kpg.generateKeyPair().public as java.security.interfaces.ECPublicKey).params
    }

    fun newKeyPair(): java.security.KeyPair = java.security.KeyPairGenerator.getInstance("EC").run {
        initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    /** 未压缩点 04 | X(32) | Y(32) */
    fun encodePub(kp: java.security.KeyPair): ByteArray {
        val w = (kp.public as java.security.interfaces.ECPublicKey).w
        fun fixed(v: java.math.BigInteger): ByteArray {
            val b = v.toByteArray()
            return when {
                b.size == 32 -> b
                b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
                else -> ByteArray(32 - b.size) + b
            }
        }
        return byteArrayOf(4) + fixed(w.affineX) + fixed(w.affineY)
    }

    /** 对方公钥不合法（不在曲线上等）时抛异常 */
    fun agree(kp: java.security.KeyPair, peerPub: ByteArray): ByteArray {
        require(peerPub.size == PUB_LEN && peerPub[0] == 4.toByte()) { "bad point" }
        val x = java.math.BigInteger(1, peerPub.copyOfRange(1, 33))
        val y = java.math.BigInteger(1, peerPub.copyOfRange(33, 65))
        val pub = java.security.KeyFactory.getInstance("EC")
            .generatePublic(java.security.spec.ECPublicKeySpec(java.security.spec.ECPoint(x, y), curve))
        return javax.crypto.KeyAgreement.getInstance("ECDH").run {
            init(kp.private)
            doPhase(pub, true)
            generateSecret()
        }
    }
}

/**
 * 会话信道：两个方向各一把钥匙，nonce = 4 字节 0 + 8 字节递增计数器（不随帧发送）。
 * 每一帧只能按顺序被接受一次：重放、丢帧、乱序注入都会解密失败并断开。调用方负责串行化读 / 写。
 */
class SecureChannel(sendKey: ByteArray, recvKey: ByteArray) {
    private val sendSpec = SecretKeySpec(sendKey, "AES")
    private val recvSpec = SecretKeySpec(recvKey, "AES")
    private var sendCtr = 0L
    private var recvCtr = 0L

    private fun nonce(ctr: Long) = ByteArray(12).also { n ->
        for (i in 0 until 8) n[4 + i] = (ctr ushr (56 - 8 * i)).toByte()
    }

    fun seal(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, sendSpec, GCMParameterSpec(128, nonce(sendCtr++)))
        c.updateAAD(AAD)
        return c.doFinal(plain)
    }

    fun open(sealed: ByteArray): ByteArray? {
        if (sealed.size < 16) return null
        return runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, recvSpec, GCMParameterSpec(128, nonce(recvCtr)))
            c.updateAAD(AAD)
            c.doFinal(sealed).also { recvCtr++ }
        }.getOrNull()
    }

    companion object {
        private val AAD = "IFBS3".toByteArray()
    }
}

object ClipSyncCrypto {
    private val AAD = "IFBC1".toByteArray()
    private const val NONCE_LEN = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

    /** nonce(12) || ciphertext || tag(16) */
    fun seal(key: ByteArray, plain: ByteArray): ByteArray {
        val nonce = randomBytes(NONCE_LEN)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        c.updateAAD(AAD)
        val ct = c.doFinal(plain)
        return nonce + ct
    }

    /** 解密失败（密钥不同 / 被篡改）返回 null */
    fun open(key: ByteArray, sealed: ByteArray): ByteArray? = runCatching {
        if (sealed.size < NONCE_LEN + 16) return null
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_LEN))
        c.updateAAD(AAD)
        c.doFinal(sealed, NONCE_LEN, sealed.size - NONCE_LEN)
    }.getOrNull()
}

/** 明文消息：一行 JSON 头 + 换行符 + 正文字节（文字为 UTF-8，图片为 PNG 等原始字节） */
class ClipMessage(val header: JsonObject, val body: ByteArray = ByteArray(0)) {
    val op: String get() = str("op").orEmpty()

    fun str(key: String): String? = (header[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun long(key: String): Long = (header[key] as? JsonPrimitive)?.longOrNull ?: 0L

    fun encode(): ByteArray = ByteArrayOutputStream().apply {
        write(header.toString().toByteArray(Charsets.UTF_8))
        write(NEWLINE.toInt())
        write(body)
    }.toByteArray()

    companion object {
        private const val NEWLINE: Byte = 0x0A

        fun decode(plain: ByteArray): ClipMessage? = runCatching {
            val nl = plain.indexOf(NEWLINE)
            if (nl <= 0) return null
            val header = Json.parseToJsonElement(String(plain, 0, nl, Charsets.UTF_8)) as? JsonObject ?: return null
            ClipMessage(header, plain.copyOfRange(nl + 1, plain.size))
        }.getOrNull()

        /** 多条内容打包（从旧到新）：每条 = 4 字节大端长度 + 该条 encode() 的字节；与 Windows 端一致 */
        fun encodeBatch(items: List<ClipMessage>): ByteArray = ByteArrayOutputStream().apply {
            for (it in items) {
                val b = it.encode()
                write(byteArrayOf((b.size ushr 24).toByte(), (b.size ushr 16).toByte(), (b.size ushr 8).toByte(), b.size.toByte()))
                write(b)
            }
        }.toByteArray()

        fun decodeBatch(body: ByteArray): List<ClipMessage> {
            val out = mutableListOf<ClipMessage>()
            var off = 0
            while (off + 4 <= body.size) {
                val n = ((body[off].toInt() and 0xff) shl 24) or ((body[off + 1].toInt() and 0xff) shl 16) or
                    ((body[off + 2].toInt() and 0xff) shl 8) or (body[off + 3].toInt() and 0xff)
                off += 4
                if (n <= 0 || off + n > body.size) break
                decode(body.copyOfRange(off, off + n))?.let { out += it }
                off += n
            }
            return out
        }

        fun of(op: String, vararg pairs: Pair<String, Any?>, body: ByteArray = ByteArray(0)) =
            ClipMessage(buildJsonObject {
                put("op", op)
                pairs.forEach { (k, v) ->
                    when (v) {
                        null -> {}
                        is String -> put(k, v)
                        is Number -> put(k, v)
                        is Boolean -> put(k, v)
                        else -> put(k, v.toString())
                    }
                }
            }, body)
    }
}
