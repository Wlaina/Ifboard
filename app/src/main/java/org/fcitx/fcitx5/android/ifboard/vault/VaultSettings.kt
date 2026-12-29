/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: WebDAV 密码库的本地配置（只读加载 .kdbx，密码与密钥经 Keystore 加密存储，不进云备份）。
 */
package org.fcitx.fcitx5.android.ifboard.vault

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceDataStore
import org.fcitx.fcitx5.android.ifboard.SecretStore
import org.fcitx.fcitx5.android.ifboard.WebDavSecret
import java.net.URLEncoder

object VaultSettings {
    const val PREFS_NAME = "ifb_vault_prefs"
    const val KEY_ENABLED = "ifb_vault_enabled"
    const val KEY_URL = "ifb_vault_webdav_url"
    const val KEY_USER = "ifb_vault_webdav_user"
    const val KEY_PATH = "ifb_vault_kdbx_path"
    const val KEY_BIOMETRIC = "ifb_vault_biometric"
    const val KEY_TIMEOUT_MIN = "ifb_vault_timeout_min"
    /** WebDAV 密码存进 SecretStore（ifboard_secrets.xml，备份规则已排除该文件） */
    private const val PASS_SECRET_KEY = "vault_webdav_password"

    fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, false)

    fun webdavUrl(ctx: Context): String = prefs(ctx).getString(KEY_URL, "").orEmpty().trim()
    fun webdavUser(ctx: Context): String = prefs(ctx).getString(KEY_USER, "").orEmpty().trim()
    fun webdavPassword(ctx: Context): String = SecretStore.get(ctx, PASS_SECRET_KEY)
    fun kdbxPath(ctx: Context): String = prefs(ctx).getString(KEY_PATH, "").orEmpty().trim()
    fun biometricEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_BIOMETRIC, true)
    /** 0 表示「永久」：本次键盘进程存活期间不按超时锁定，进程被杀/重启后再解锁 */
    fun timeoutMinutes(ctx: Context): Int =
        prefs(ctx).getString(KEY_TIMEOUT_MIN, "30")?.toIntOrNull() ?: 30

    fun sharedUrl(ctx: Context): String = prefs(ctx).getString("last_shared_url", "").orEmpty()

    fun setSharedUrl(ctx: Context, url: String?) {
        val ed = prefs(ctx).edit()
        if (url.isNullOrBlank()) ed.remove("last_shared_url") else ed.putString("last_shared_url", url)
        ed.apply()
    }

    /** 无障碍服务读到的浏览器当前地址栏网址（带包名与更新时间） */
    fun setDetectedUrl(ctx: Context, url: String, pkg: String) {
        if (url.isBlank() || pkg.isBlank()) return
        val old = prefs(ctx).getString("detected_url", "").orEmpty()
        val ed = prefs(ctx).edit()
            .putString("detected_url", url)
            .putString("detected_url_pkg", pkg)
            .putLong("detected_url_at", System.currentTimeMillis())
        // 新识别到的网址若与手动分享的不一致，清掉旧分享值，保证新网页生效
        if (url != old && sharedUrl(ctx).isNotBlank() && VaultCore.extractHost(sharedUrl(ctx)) != VaultCore.extractHost(url)) {
            ed.remove("last_shared_url")
        }
        ed.apply()
    }

    fun detectedUrl(ctx: Context, expectedPkg: String, maxAgeMs: Long = 10 * 60_000L): String {
        if (expectedPkg.isBlank()) return ""
        val p = prefs(ctx)
        if (p.getString("detected_url_pkg", "") != expectedPkg) return ""
        if (System.currentTimeMillis() - p.getLong("detected_url_at", 0L) > maxAgeMs) return ""
        return p.getString("detected_url", "").orEmpty()
    }

    /** 学习记录：用户在某个网站主域 / 应用包名下最近选用的条目 UUID */
    fun notePicked(ctx: Context, pkg: String, url: String, itemUuid: String) {
        val host = VaultCore.extractHost(url)
        val siteKey = when {
            host.isNotBlank() -> "learn_site_" + VaultCore.registrableDomain(host)
            pkg.isNotBlank() -> "learn_app_" + pkg
            else -> return
        }
        val ed = prefs(ctx).edit().putString(siteKey, itemUuid)
        if (pkg.isNotBlank()) ed.putString("learn_app_$pkg", itemUuid)
        ed.apply()
    }

    fun learnedUuid(ctx: Context, pkg: String, url: String): String {
        val host = VaultCore.extractHost(url)
        if (host.isNotBlank()) {
            val bySite = prefs(ctx).getString("learn_site_" + VaultCore.registrableDomain(host), null)
            if (!bySite.isNullOrBlank()) return bySite
        }
        return if (pkg.isNotBlank()) prefs(ctx).getString("learn_app_$pkg", null).orEmpty() else ""
    }

    var pendingOpenOverlay: Boolean = false

    /** 配置完整后才在键盘里显示密码库入口 */
    fun isReady(ctx: Context): Boolean =
        isEnabled(ctx) && webdavUrl(ctx).isNotBlank() && webdavUser(ctx).isNotBlank() &&
            kdbxPath(ctx).isNotBlank()

    /** 计算远端 .kdbx 文件的完整 URL；路径可以填相对 WebDAV 根的路径，也可以直接填完整 https 链接 */
    fun fileUrl(ctx: Context): String = buildFileUrl(webdavUrl(ctx), kdbxPath(ctx))

    fun buildFileUrl(baseUrl: String, path: String): String {
        val p = path.trim()
        if (p.startsWith("http://", ignoreCase = true) || p.startsWith("https://", ignoreCase = true)) return p
        val root = baseUrl.trim().trimEnd('/')
        val clean = p.trim('/')
        val encoded = clean.split('/').joinToString("/") { seg ->
            URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
        }
        return "$root/$encoded"
    }

    /** 一键沿用「同步与传输」里已配好的 WebDAV 账号（密码也从加密存储拷过来） */
    fun copyFromSyncAccount(ctx: Context): Boolean {
        val candidate = androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx)
        val url = candidate.getString("ifb_webdav_url", "").orEmpty().trim()
        val user = candidate.getString("ifb_webdav_user", "").orEmpty().trim()
        val pass = WebDavSecret.get(candidate)
        if (url.isBlank() || user.isBlank() || pass.isBlank()) return false
        prefs(ctx).edit()
            .putString(KEY_URL, url)
            .putString(KEY_USER, user)
            .apply()
        SecretStore.set(ctx, PASS_SECRET_KEY, pass)
        return true
    }

    /** 给设置页 WebDAV 密码输入框用的 DataStore，避免明文写进普通 SharedPreferences */
    fun passwordDataStore(ctx: Context): PreferenceDataStore = object : PreferenceDataStore() {
        override fun getString(key: String?, defValue: String?): String? = webdavPassword(ctx)
        override fun putString(key: String?, value: String?) {
            SecretStore.set(ctx, PASS_SECRET_KEY, value.orEmpty())
        }
    }

    /** 修改配置后清理缓存的文件指纹，下次解锁强制核对远端 */
    fun clearSessionCacheMeta(ctx: Context) {
        prefs(ctx).edit().remove("last_synced_etag").apply()
        VaultRepository.lock()
    }
}
