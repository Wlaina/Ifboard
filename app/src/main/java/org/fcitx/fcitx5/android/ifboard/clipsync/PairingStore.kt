/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard clipboard sync: pairing secret storage, wrapped by an Android Keystore key.
 */
package org.fcitx.fcitx5.android.ifboard.clipsync

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 配对码只以「被 Android Keystore 里的硬件密钥加密后的密文」形式存进设置：
 * 密钥本身不可导出，备份到云端或拷到别的手机的设置文件里的密文也无法解开（恢复后需要重新输入配对码）。
 */
internal object PairingStore {
    private const val PREF = "ifb_clip_pair_v3"
    private const val ALIAS = "ifboard_clip_pair_v3"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    private fun wrapKey(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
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

    fun load(sp: SharedPreferences): ByteArray? = runCatching {
        val raw = sp.getString(PREF, null) ?: return null
        val (iv, ct) = raw.split(':').takeIf { it.size == 2 }?.map { Base64.getDecoder().decode(it) } ?: return null
        val key = wrapKey(create = false) ?: return null
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            doFinal(ct)
        }.takeIf { it.size == ClipSyncKeys.SECRET_LEN }
    }.getOrNull()

    fun save(sp: SharedPreferences, secret: ByteArray) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, wrapKey(create = true))
        val ct = c.doFinal(secret)
        val e = Base64.getEncoder()
        sp.edit().putString(PREF, e.encodeToString(c.iv) + ":" + e.encodeToString(ct)).commit()
    }

    fun clear(sp: SharedPreferences) {
        sp.edit().remove(PREF).commit()
    }
}
