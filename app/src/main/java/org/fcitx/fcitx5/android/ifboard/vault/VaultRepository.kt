/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 密码库会话仓库——WebDAV 只读下载、本地加密缓存（noBackupFilesDir）、超时自动锁定与后台静默刷新。
 */
package org.fcitx.fcitx5.android.ifboard.vault

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials as OkCredentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.fcitx.fcitx5.android.ifboard.IfboardHttp
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import org.fcitx.fcitx5.android.R

object VaultRepository {
    private const val CACHE_FILE_NAME = "vault_webdav_cache.kdbx"
    private const val CACHE_ETAG_KEY = "last_synced_etag"
    private const val LAST_CHECK_PREF = "last_remote_check_at"
    /** 解锁状态下后台检查远端文件更新的最小间隔（毫秒） */
    private const val REMOTE_CHECK_INTERVAL_MS = 120_000L
    private const val MAX_DOWNLOAD_BYTES = 32L * 1024 * 1024

    // KDBX 文件头 magic：0x9AA2D903（little-endian 字节序列 03 D9 A2 9A）
    private val KDBX_MAGIC = byteArrayOf(0x03, 0xD9.toByte(), 0xA2.toByte(), 0x9A.toByte())

    private val lock = Any()
    private val fetchMutex = Mutex()

    @Volatile
    private var unlockedItems: List<VaultItem>? = null

    @Volatile
    private var sessionPassword: CharArray? = null

    @Volatile
    private var lastActiveAtMs: Long = 0L

    private val client: OkHttpClient by lazy {
        IfboardHttp.download.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun cacheFile(ctx: Context): File = File(ctx.noBackupFilesDir, CACHE_FILE_NAME)

    private fun isExpired(ctx: Context): Boolean {
        val mins = VaultSettings.timeoutMinutes(ctx)
        // 0 = 永久：仅在内存中保留，键盘进程被杀或手动锁定后需重新验证
        if (mins <= 0) return false
        val timeoutMs = mins * 60_000L
        return System.currentTimeMillis() - lastActiveAtMs > timeoutMs
    }

    fun isUnlocked(ctx: Context): Boolean = synchronized(lock) {
        val items = unlockedItems
        if (items != null && isExpired(ctx)) {
            lockInternal()
            return false
        }
        items != null
    }

    fun items(ctx: Context): List<VaultItem> = synchronized(lock) {
        if (!isUnlocked(ctx)) emptyList() else (unlockedItems ?: emptyList()).also {
            lastActiveAtMs = System.currentTimeMillis()
        }
    }

    fun lock() = synchronized(lock) { lockInternal() }

    private fun lockInternal() {
        unlockedItems = null
        sessionPassword?.fill('\u0000')
        sessionPassword = null
        lastActiveAtMs = 0L
    }

    sealed class LoadOutcome {
        data class Success(val count: Int, val fromOfflineCache: Boolean) : LoadOutcome()
        data class Failure(val message: String) : LoadOutcome()
    }

    private data class RemoteBytes(val bytes: ByteArray?, val notModified: Boolean, val etag: String?)

    /**
     * 下载远端文件（带 ETag 条件请求）。notModified=true 表示远端自上次下载后没变。
     */
    private fun downloadRemote(ctx: Context, forceFull: Boolean = false): RemoteBytes {
        val etag = if (forceFull) null else VaultSettings.prefs(ctx).getString(CACHE_ETAG_KEY, null)
        val url = VaultSettings.fileUrl(ctx)
        val builder = Request.Builder()
            .url(url)
            .header("Authorization", OkCredentials.basic(VaultSettings.webdavUser(ctx), VaultSettings.webdavPassword(ctx)))
        if (!etag.isNullOrBlank() && cacheFile(ctx).exists()) {
            builder.header("If-None-Match", etag)
        }
        client.newCall(builder.build()).execute().use { resp ->
            when {
                resp.code == 304 -> return RemoteBytes(null, true, etag)
                !resp.isSuccessful -> throw IOException(ctx.getString(R.string.ifb_vault_err_http, resp.code))
                else -> {
                    val body = resp.body ?: throw IOException(ctx.getString(R.string.ifb_vault_err_empty_file))
                    val bytes = body.bytes()
                    if (bytes.size > MAX_DOWNLOAD_BYTES) throw IOException(ctx.getString(R.string.ifb_vault_err_file_too_large))
                    return RemoteBytes(bytes, false, resp.header("ETag"))
                }
            }
        }
    }

    private fun writeCacheAtomically(ctx: Context, bytes: ByteArray, etag: String?) {
        val dir = ctx.noBackupFilesDir.apply { mkdirs() }
        val tmp = File(dir, "$CACHE_FILE_NAME.tmp")
        val dst = cacheFile(ctx)
        tmp.writeBytes(bytes)
        if (dst.exists() && !dst.delete()) {
            tmp.delete()
            throw IOException(ctx.getString(R.string.ifb_vault_err_cache_update))
        }
        if (!tmp.renameTo(dst)) {
            tmp.delete()
            throw IOException(ctx.getString(R.string.ifb_vault_err_cache_save))
        }
        VaultSettings.prefs(ctx).edit().putString(CACHE_ETAG_KEY, etag).apply()
    }

    private fun looksLikeKdbx(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        return KDBX_MAGIC.indices.all { bytes[it] == KDBX_MAGIC[it] }
    }

    /**
     * 主密码解锁：优先核对 WebDAV（远端有新版本则下载新库验证后替换缓存），断网时回退到本地加密缓存。
     */
    suspend fun unlockWithPassword(ctx: Context, password: CharArray): LoadOutcome = withContext(Dispatchers.IO) {
        if (VaultSettings.webdavUrl(ctx).isBlank() || VaultSettings.kdbxPath(ctx).isBlank()) {
            return@withContext LoadOutcome.Failure(ctx.getString(R.string.ifb_vault_err_missing_webdav_config))
        }
        fetchMutex.withLock {
            val localFile = cacheFile(ctx)
            val hasLocal = localFile.exists() && localFile.length() > 0

            var remoteAttemptFailed: String? = null
            val remote = try {
                downloadRemote(ctx)
            } catch (e: Exception) {
                remoteAttemptFailed = e.message ?: ctx.getString(R.string.ifb_vault_err_cannot_connect)
                null
            }

            if (remote != null && !remote.notModified && remote.bytes != null) {
                val bytes = remote.bytes
                if (!looksLikeKdbx(bytes)) {
                    return@withContext LoadOutcome.Failure(ctx.getString(R.string.ifb_vault_err_not_kdbx_downloaded))
                }
                // 先用新下载的字节验证密码；解不开就不覆盖本地还能用的缓存
                val db = try {
                    java.io.ByteArrayInputStream(bytes).use { input ->
                        VaultCore.openDatabase(input, password)
                    }
                } catch (e: Exception) {
                    return@withContext LoadOutcome.Failure(ctx.getString(R.string.ifb_vault_err_unlock_failed))
                }
                val extracted = VaultCore.extractItems(db)
                writeCacheAtomically(ctx, bytes, remote.etag)
                synchronized(lock) {
                    sessionPassword?.fill('\u0000')
                    sessionPassword = password.copyOf()
                    unlockedItems = extracted
                    lastActiveAtMs = System.currentTimeMillis()
                }
                VaultSettings.prefs(ctx).edit().putLong(LAST_CHECK_PREF, System.currentTimeMillis()).apply()
                return@withContext LoadOutcome.Success(extracted.size, fromOfflineCache = false)
            }

            // 走到这里：远端 304（本地缓存即最新）或网络失败
            if (!hasLocal) {
                return@withContext LoadOutcome.Failure(
                    if (remote?.notModified == true) ctx.getString(R.string.ifb_vault_err_cache_missing)
                    else ctx.getString(R.string.ifb_vault_err_download_no_cache, remoteAttemptFailed ?: ctx.getString(R.string.ifb_vault_err_unknown))
                )
            }

            return@withContext try {
                val db = localFile.inputStream().use { VaultCore.openDatabase(it, password) }
                val extracted = VaultCore.extractItems(db)
                synchronized(lock) {
                    sessionPassword?.fill('\u0000')
                    sessionPassword = password.copyOf()
                    unlockedItems = extracted
                    lastActiveAtMs = System.currentTimeMillis()
                }
                LoadOutcome.Success(extracted.size, fromOfflineCache = remote == null)
            } catch (e: Exception) {
                LoadOutcome.Failure(ctx.getString(R.string.ifb_vault_err_wrong_password_cache))
            }
        }
    }

    /** 指纹解锁：用 Keystore 解密出的主密码走标准解锁流程 */
    suspend fun unlockWithMasterBytes(ctx: Context, masterBytes: ByteArray): LoadOutcome {
        val pwd = String(masterBytes, Charsets.UTF_8).toCharArray()
        return try {
            unlockWithPassword(ctx, pwd)
        } finally {
            pwd.fill('\u0000')
        }
    }

    /**
     * 解锁状态下静默核对远端更新（后台调用）。远端文件没变或网络不可用时直接返回；变了则用会话密码重新解密刷新。
     */
    suspend fun backgroundRefreshIfNeeded(ctx: Context) = withContext(Dispatchers.IO) {
        if (!isUnlocked(ctx)) return@withContext
        val sp = VaultSettings.prefs(ctx)
        val now = System.currentTimeMillis()
        if (now - sp.getLong(LAST_CHECK_PREF, 0L) < REMOTE_CHECK_INTERVAL_MS) return@withContext
        fetchMutex.withLock {
            val pwd = synchronized(lock) { sessionPassword?.copyOf() } ?: return@withLock
            try {
                val remote = try {
                    downloadRemote(ctx)
                } catch (_: Exception) {
                    return@withLock
                }
                sp.edit().putLong(LAST_CHECK_PREF, System.currentTimeMillis()).apply()
                if (remote.notModified || remote.bytes == null) return@withLock
                if (!looksLikeKdbx(remote.bytes)) return@withLock
                val db = try {
                    java.io.ByteArrayInputStream(remote.bytes).use { VaultCore.openDatabase(it, pwd) }
                } catch (_: Exception) {
                    // 远端换了主密码导致当前会话密码解不开：保留旧缓存和当前会话，不打断用户
                    return@withLock
                }
                val fresh = VaultCore.extractItems(db)
                writeCacheAtomically(ctx, remote.bytes, remote.etag)
                synchronized(lock) {
                    if (unlockedItems != null) {
                        unlockedItems = fresh
                        lastActiveAtMs = System.currentTimeMillis()
                    }
                }
            } finally {
                pwd.fill('\u0000')
            }
        }
    }

    /**
     * 面板里点「同步」：忽略时间间隔立即检查远端更新，返回给用户的提示文案。
     */
    suspend fun backgroundForceSync(ctx: Context): String? {
        if (!isUnlocked(ctx)) return ctx.getString(R.string.ifb_vault_not_unlocked)
        // 先清掉上次检查时间，复用 backgroundRefreshIfNeeded 的条件下载与重新解密逻辑
        VaultSettings.prefs(ctx).edit().putLong(LAST_CHECK_PREF, 0L).apply()
        backgroundRefreshIfNeeded(ctx)
        return ctx.getString(R.string.ifb_vault_sync_checked, items(ctx).size)
    }

    /**
     * 设置页「测试连接」：只下载并校验文件头，成功后写入本地加密缓存，不需要主密码。
     */
    suspend fun testDownload(ctx: Context): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val remote = downloadRemote(ctx, forceFull = true)
            val bytes = remote.bytes ?: throw IOException(ctx.getString(R.string.ifb_vault_err_empty_file))
            if (!looksLikeKdbx(bytes)) throw IOException(ctx.getString(R.string.ifb_vault_err_bad_header))
            writeCacheAtomically(ctx, bytes, remote.etag)
            ctx.getString(R.string.ifb_vault_test_download_ok, "%.1f".format(bytes.size / 1024.0))
        }
    }
}
