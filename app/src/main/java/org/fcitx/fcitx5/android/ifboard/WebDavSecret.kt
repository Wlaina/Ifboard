/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: WebDAV app password stored encrypted by an Android Keystore key.
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.preference.PreferenceDataStore
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * WebDAV 应用密码只以 Keystore 硬件密钥加密后的密文存进设置。
 * 密钥不可导出：设置文件被备份 / 拷走也解不开（在新手机恢复后需要重新输入密码）。
 * 旧版本存的明文在第一次读取时自动加密并删除。
 */
object WebDavSecret {
    const val PLAIN_KEY = "ifb_webdav_password"
    private const val ENC_KEY = "ifb_webdav_password_enc"
    private const val ALIAS = "ifboard_webdav_password"

    @Volatile
    private var cache: Pair<String, String>? = null // 密文 -> 明文，避免每次都走 Keystore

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

    fun get(sp: SharedPreferences): String {
        val plain = sp.getString(PLAIN_KEY, null)
        if (!plain.isNullOrEmpty()) {
            // 旧版本留下的明文：迁移（失败时保持原样，下次再试）
            runCatching { set(sp, plain) }
            return plain
        }
        val raw = sp.getString(ENC_KEY, null) ?: return ""
        cache?.let { (k, v) -> if (k == raw) return v }
        return runCatching {
            val (iv, ct) = raw.split(':').takeIf { it.size == 2 }?.map { Base64.getDecoder().decode(it) } ?: return ""
            val key = wrapKey(create = false) ?: return ""
            val v = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                String(doFinal(ct), Charsets.UTF_8)
            }
            cache = raw to v
            v
        }.getOrDefault("")
    }

    fun set(sp: SharedPreferences, value: String) {
        if (value.isEmpty()) {
            sp.edit().remove(ENC_KEY).remove(PLAIN_KEY).commit()
            cache = null
            return
        }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, wrapKey(create = true))
        val ct = c.doFinal(value.toByteArray(Charsets.UTF_8))
        val e = Base64.getEncoder()
        val raw = e.encodeToString(c.iv) + ":" + e.encodeToString(ct)
        sp.edit().putString(ENC_KEY, raw).remove(PLAIN_KEY).commit()
        cache = raw to value
    }

    /** 给设置页的密码输入框用：读写都经过加密存储，不在设置文件里留明文 */
    fun dataStore(sp: SharedPreferences) = object : PreferenceDataStore() {
        override fun getString(key: String?, defValue: String?): String? =
            if (key == PLAIN_KEY) get(sp) else sp.getString(key, defValue)

        override fun putString(key: String?, value: String?) {
            if (key == PLAIN_KEY) set(sp, value.orEmpty()) else sp.edit().putString(key, value).apply()
        }
    }
}
