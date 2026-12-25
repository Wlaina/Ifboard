/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 检查 GitHub Releases 上的新版本并弹窗提示。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.ui.common.showWarm
import java.util.Locale

/**
 * 自动检查更新什么时候查、什么时候弹窗。首页每次返回都会重新创建，不能一回来就再弹一次。
 * 手动点「检查更新」不受这里限制。
 */
internal object UpdateReminder {
    const val CHECK_INTERVAL_MS = 60 * 60 * 1000L
    const val SNOOZE_MS = 3 * 24 * 60 * 60 * 1000L

    /** 一小时内查过就不再查。时间往回调过时当作没查过 */
    fun shouldCheck(lastCheckAt: Long, now: Long): Boolean =
        lastCheckAt <= 0 || now < lastCheckAt || now - lastCheckAt >= CHECK_INTERVAL_MS

    /** 关掉过这一版的提醒，三天内不再弹；出了更新的版本照样提醒 */
    fun shouldRemind(version: String, snoozedVersion: String?, snoozedAt: Long, now: Long): Boolean =
        version != snoozedVersion || now < snoozedAt || now - snoozedAt >= SNOOZE_MS
}

object UpdateUi {
    private const val PREFS = "ifb_update_reminder"
    private const val KEY_VERSION = "snoozed_version"
    private const val KEY_AT = "snoozed_at"

    /** 上次自动检查成功的时间，只在这次运行里记 */
    private var lastAutoCheckAt = 0L
    private var autoCheckRunning = false

    private fun reminderPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    internal fun formatReleaseNotes(raw: String): String {
        val cleaned = raw.lines().mapNotNull { line ->
            val s = line.trimEnd()
            val t = s.trim()
            when {
                t.startsWith("### ") -> "【${t.removePrefix("### ").trim()}】"
                t.startsWith("## ") -> "【${t.removePrefix("## ").trim()}】"
                t.startsWith("# ") -> "【${t.removePrefix("# ").trim()}】"
                t == "---" || t == "***" -> null
                else -> s
                    .replace(Regex("""!?\[([^\]]*)]\([^)\s]*\)"""), "$1") // 弹窗里点不了链接，只留文字
                    .replace(Regex("""\*\*(.+?)\*\*"""), "$1")
                    .replace(Regex("""`([^`]+)`"""), "$1")
                    .let { if (it.startsWith("- ")) "• " + it.removePrefix("- ") else it }
            }
        }.joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
        return if (cleaned.length > 900) cleaned.take(900).trimEnd() + "\n..." else cleaned
    }

    /** 检查 GitHub Releases 新版本；verbose 为 false 是自动检查，没有新版本或者刚关掉过提醒时什么都不显示 */
    fun checkUpdate(activity: AppCompatActivity, verbose: Boolean): Job =
        activity.lifecycleScope.launch {
            runCatching { IfboardSync.checkUpdate() }
                .onSuccess { rel ->
                    if (!verbose) {
                        lastAutoCheckAt = System.currentTimeMillis()
                        val sp = reminderPrefs(activity)
                        if (rel != null && !UpdateReminder.shouldRemind(
                                rel.version, sp.getString(KEY_VERSION, null), sp.getLong(KEY_AT, 0), lastAutoCheckAt
                            )
                        ) return@onSuccess
                    }
                    if (rel == null) {
                        if (verbose) Toast.makeText(activity, "已是最新版本（${BuildConfig.VERSION_NAME}）", Toast.LENGTH_SHORT).show()
                        return@onSuccess
                    }
                    AlertDialog.Builder(activity)
                        .setTitle("发现新版本 ${rel.version}")
                        .setMessage(formatReleaseNotes(rel.notes).ifBlank { "有新版本可以更新。" })
                        .setPositiveButton("下载") { _, _ ->
                            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rel.apkUrl ?: rel.url)))
                        }
                        .setNegativeButton("以后再说", null)
                        // 点按钮、点外面、按返回都算看过了
                        .setOnDismissListener {
                            reminderPrefs(activity).edit {
                                putString(KEY_VERSION, rel.version)
                                putLong(KEY_AT, System.currentTimeMillis())
                            }
                        }
                        .create()
                        .showWarm()
                }
                .onFailure {
                    if (verbose) Toast.makeText(activity, it.message ?: "检查更新失败", Toast.LENGTH_SHORT).show()
                }
        }

    fun autoCheck(activity: AppCompatActivity) {
        val sp = PreferenceManager.getDefaultSharedPreferences(activity)
        if (!sp.getBoolean("ifb_auto_check_update", true)) return
        if (autoCheckRunning || !UpdateReminder.shouldCheck(lastAutoCheckAt, System.currentTimeMillis())) return
        autoCheckRunning = true
        checkUpdate(activity, verbose = false).invokeOnCompletion { autoCheckRunning = false }
    }

    /** 判断当前是否处于移动流量 / 计费网络 */
    fun isMeteredNetwork(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching false
        if (cm.isActiveNetworkMetered) return@runCatching true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }.getOrDefault(false)

    /** 人类可读的字节大小文案（如 "26.1 MB"、"402 MB"） */
    fun formatSize(bytes: Long?): String {
        if (bytes == null || bytes <= 0L) return "大小未知"
        val mb = bytes / (1024.0 * 1024.0)
        return when {
            mb >= 100.0 -> String.format(Locale.US, "%.0f MB", mb)
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            else -> String.format(Locale.US, "%.0f KB", (bytes / 1024.0).coerceAtLeast(1.0))
        }
    }

    /**
     * 大文件下载前写明大小，使用移动流量时先询问确认。
     * @param alreadyConfirmedSize 若上一步弹窗已经展示过文件大小且用户刚点过确认，仅在移动网络下再二次提醒流量
     */
    fun confirmDownload(
        ctx: Context,
        title: String,
        sizeBytes: Long?,
        detail: String? = null,
        alreadyConfirmedSize: Boolean = false,
        onProceed: () -> Unit
    ) {
        val metered = isMeteredNetwork(ctx)
        val sizeText = formatSize(sizeBytes)
        if (!metered && alreadyConfirmedSize) {
            onProceed()
            return
        }
        val msg = buildString {
            if (!detail.isNullOrBlank()) {
                append(detail.trim())
                append("\n\n")
            }
            append("预计下载大小：").append(sizeText)
            if (metered) {
                append("\n\n当前正在使用移动网络（或计费热点），继续下载将消耗手机流量。")
            } else {
                append("\n建议在稳定的 Wi-Fi 环境下下载。")
            }
        }
        AlertDialog.Builder(ctx)
            .setTitle(if (metered) "正在使用移动流量" else title)
            .setMessage(msg)
            .setPositiveButton(if (metered) "仍用流量下载" else "开始下载") { _, _ -> onProceed() }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }
}
