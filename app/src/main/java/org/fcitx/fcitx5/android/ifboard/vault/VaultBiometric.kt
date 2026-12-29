/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 密码库主密码的指纹/人脸保护——Keystore 硬件密钥（每次使用须生物认证），密文存 noBackupFilesDir。
 * 使用框架 android.hardware.biometrics.BiometricPrompt（只需 Context，可在键盘上方直接弹系统指纹框，无需 Activity 跳转）。
 */
package org.fcitx.fcitx5.android.ifboard.vault

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.Executor
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.fcitx.fcitx5.android.R

object VaultBiometric {
    private const val KEY_ALIAS = "ifboard_vault_bio_key"
    private const val CRED_FILE = "vault_biometric_master.enc"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { r -> mainHandler.post(r) }

    @Volatile
    private var activeCancelSignal: CancellationSignal? = null

    fun isSupported(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return runCatching {
            ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
        }.getOrDefault(false)
    }

    fun hasSavedCredential(ctx: Context): Boolean =
        isSupported(ctx) && credentialFile(ctx).exists() && credentialFile(ctx).length() > 0

    fun clear(ctx: Context) {
        runCatching { credentialFile(ctx).delete() }
        runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(KEY_ALIAS)
        }
    }

    fun cancelPrompt() {
        runCatching { activeCancelSignal?.cancel() }
        activeCancelSignal = null
    }

    private fun credentialFile(ctx: Context): File = File(ctx.noBackupFilesDir, CRED_FILE)

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        gen.init(builder.build())
        return gen.generateKey()
    }

    private fun startAuth(
        ctx: Context,
        cipher: Cipher,
        title: String,
        subtitle: String,
        negativeText: String,
        onSuccess: (Cipher) -> Unit,
        onFailure: (String) -> Unit
    ) {
        try {
            val cancelSignal = CancellationSignal()
            activeCancelSignal = cancelSignal
            val prompt = BiometricPrompt.Builder(ctx)
                .setTitle(title)
                .setSubtitle(subtitle)
                .setNegativeButton(negativeText, mainExecutor) { _, _ ->
                    if (activeCancelSignal === cancelSignal) activeCancelSignal = null
                    onFailure(ctx.getString(R.string.ifb_vault_biometric_cancelled))
                }
                .setConfirmationRequired(false)
                .build()
            cancelSignal.setOnCancelListener {
                if (activeCancelSignal === cancelSignal) activeCancelSignal = null
            }
            prompt.authenticate(BiometricPrompt.CryptoObject(cipher), cancelSignal, mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (activeCancelSignal === cancelSignal) activeCancelSignal = null
                        val c = result.cryptoObject?.cipher ?: cipher
                        onSuccess(c)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (activeCancelSignal === cancelSignal) activeCancelSignal = null
                        onFailure(errString.toString())
                    }

                    override fun onAuthenticationFailed() {
                        // 单次指纹不匹配由系统继续监听，不结束本次验证
                    }
                })
        } catch (e: Exception) {
            activeCancelSignal = null
            onFailure(e.message ?: ctx.getString(R.string.ifb_vault_biometric_start_failed))
        }
    }

    /**
     * 首次登记主密码：弹一次指纹，验证通过后把主密码用硬件密钥加密存盘。
     */
    fun enrollAfterUnlock(ctx: Context, masterPassword: CharArray, onDone: (Boolean, String) -> Unit) {
        if (!isSupported(ctx)) {
            onDone(false, ctx.getString(R.string.ifb_vault_biometric_not_supported))
            return
        }
        runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            cipher
        }.fold(
            { cipher ->
                startAuth(
                    ctx = ctx,
                    cipher = cipher,
                    title = ctx.getString(R.string.ifb_vault_bio_enroll_title),
                    subtitle = ctx.getString(R.string.ifb_vault_bio_enroll_subtitle),
                    negativeText = ctx.getString(R.string.ifb_vault_bio_enroll_negative),
                    onSuccess = { c ->
                        runCatching {
                            val enc = c.doFinal(String(masterPassword).toByteArray(Charsets.UTF_8))
                            val ivB64 = Base64.getEncoder().encodeToString(c.iv)
                            val ctB64 = Base64.getEncoder().encodeToString(enc)
                            credentialFile(ctx).apply { parentFile?.mkdirs() }.writeText("$ivB64:$ctB64")
                        }.fold(
                            { onDone(true, ctx.getString(R.string.ifb_vault_bio_enroll_ok)) },
                            { e -> onDone(false, e.message ?: ctx.getString(R.string.ifb_vault_bio_save_failed)) }
                        )
                    },
                    onFailure = { err -> onDone(false, err) }
                )
            },
            { e -> onDone(false, e.message ?: ctx.getString(R.string.ifb_vault_bio_init_failed)) }
        )
    }

    /**
     * 指纹解锁：返回解密出的主密码 ByteArray（调用方用完后负责清零）。
     */
    fun decryptWithPrompt(ctx: Context, onResult: (ByteArray?, String) -> Unit) {
        if (!hasSavedCredential(ctx)) {
            onResult(null, ctx.getString(R.string.ifb_vault_bio_not_enrolled))
            return
        }
        runCatching {
            val parts = credentialFile(ctx).readText().trim().split(':')
            require(parts.size == 2) { "bad credential format" }
            val iv = Base64.getDecoder().decode(parts[0])
            val ct = Base64.getDecoder().decode(parts[1])
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            cipher to ct
        }.fold(
            { (cipher, ct) ->
                startAuth(
                    ctx = ctx,
                    cipher = cipher,
                    title = ctx.getString(R.string.ifb_vault_bio_prompt_title),
                    subtitle = ctx.getString(R.string.ifb_vault_bio_prompt_subtitle),
                    negativeText = ctx.getString(R.string.ifb_vault_cancel),
                    onSuccess = { c ->
                        runCatching { c.doFinal(ct) }.fold(
                            { plain -> onResult(plain, "") },
                            {
                                clear(ctx)
                                onResult(null, ctx.getString(R.string.ifb_vault_bio_key_invalid))
                            }
                        )
                    },
                    onFailure = { err -> onResult(null, err) }
                )
            },
            {
                clear(ctx)
                onResult(null, ctx.getString(R.string.ifb_vault_bio_cred_unavailable))
            }
        )
    }
}
