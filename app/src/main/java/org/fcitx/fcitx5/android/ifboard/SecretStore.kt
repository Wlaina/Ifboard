/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 用户自己填的接口密钥，用 Android Keystore 加密后保存。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 单独一个设置文件，不参加设置同步。加密用的钥匙出不了这台手机：
 * 文件被拷走也解不开，换手机后要重新填一次。
 */
object SecretStore {
    private const val ALIAS = "ifboard_api_keys"
    const val FILE = "ifboard_secrets"
    private val cache = ConcurrentHashMap<String, Pair<String, String>>()

    private fun wrapKey(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generateKey()
        }
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun has(ctx: Context, name: String) = sp(ctx).contains(name)

    fun get(ctx: Context, name: String): String {
        val raw = sp(ctx).getString(name, null) ?: return ""
        cache[name]?.let { (k, v) -> if (k == raw) return v }
        return runCatching {
            val (iv, ct) = raw.split(':').map { Base64.getDecoder().decode(it) }
            val key = wrapKey(create = false) ?: return ""
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                String(doFinal(ct), Charsets.UTF_8)
            }.also { cache[name] = raw to it }
        }.getOrDefault("")
    }

    fun set(ctx: Context, name: String, value: String) {
        if (value.isEmpty()) {
            sp(ctx).edit().remove(name).apply()
            cache.remove(name)
            return
        }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, wrapKey(create = true))
        val ct = c.doFinal(value.toByteArray(Charsets.UTF_8))
        val e = Base64.getEncoder()
        val raw = e.encodeToString(c.iv) + ":" + e.encodeToString(ct)
        sp(ctx).edit().putString(name, raw).apply()
        cache[name] = raw to value
    }
}
