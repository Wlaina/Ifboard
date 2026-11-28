/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 后台保持连接——不弹键盘也能收发剪贴板与文件，且不占通知栏。
 *
 * 不用前台服务：Ifboard 是当前输入法时，系统一直以「前台服务」级别绑定输入法进程（并授予联网能力），
 * 进程不会被杀、熄屏后也能联网。所以只要在输入法进程里跑一个低频循环（见 [ClipSync.startBackgroundLoop]）即可，
 * 不需要常驻通知。省电策略：
 *  · 连着电脑：只有心跳（键盘收起时 90 秒一次）；
 *  · 当前网络不是 Wi-Fi / 有线 / VPN：不尝试局域网（不发广播、不连电脑）；
 *  · 局域网找不到电脑：重试间隔 30 秒起逐次翻倍，最长 5 分钟；换网络、弹键盘时立即重试；
 *  · OneDrive：亮屏 30 秒检查一次，熄屏 5 分钟一次，弹键盘时立即检查。
 */
package org.fcitx.fcitx5.android.ifboard.clipsync

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.preference.PreferenceManager

object BackgroundSync {
    const val PREF = "ifb_clip_background"

    /** 用户设置：后台保持连接（默认开启） */
    fun wanted(ctx: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF, true)

    fun setWanted(ctx: Context, on: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putBoolean(PREF, on).apply()
        if (on) ClipSync.startBackgroundLoop() else ClipSync.stopBackgroundLoop()
    }

    /**
     * 清掉旧版（1.3.5 测试版）前台服务留下的常驻通知与渠道：升级时旧进程被杀，部分系统不会自动收回它的通知。
     */
    fun cleanupLegacyNotification(ctx: Context) {
        runCatching {
            val nm = ctx.getSystemService(android.app.NotificationManager::class.java) ?: return
            nm.cancel(47_330)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) nm.deleteNotificationChannel("ifb_keepalive")
        }
    }

    /** 是否已允许忽略电池优化（小米等系统的省电策略可能在熄屏后限制联网） */
    fun batteryUnrestricted(ctx: Context): Boolean =
        ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true

    /** 打开「忽略电池优化」授权；不支持时退回应用详情页（小米在「省电策略」里选「无限制」） */
    fun requestBatteryUnrestricted(ctx: Context) {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(android.net.Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(direct) }.onFailure {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}
