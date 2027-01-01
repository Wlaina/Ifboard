/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 精确取色被系统关掉后把它找回来
 */
package org.fcitx.fcitx5.android.input

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import timber.log.Timber

/**
 * 应用被「强行停止」（系统设置里点的、手机管家清理的）时，安卓会顺手关掉它的无障碍服务，而且不通知应用。
 * 用户自己关掉的不管；不是用户关的，有权限就直接恢复，没有就提醒一次，点一下到系统设置。
 *
 * 恢复要 WRITE_SECURE_SETTINGS，应用自己申请不到，只能用电脑 adb 授予，一般人不会有。
 */
object ExactColorKeeper {
    private const val PREFS = "ifb_exact_color"
    private const val WANTED = "wanted"
    private const val REMINDED = "reminded"
    private const val CHANNEL = "ifb_exact_color"
    private const val NOTICE_ID = 47_330

    private val sp by lazy {
        FcitxApplication.getInstance().directBootAwareContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun onTurnedOn(ctx: Context) {
        sp.edit {
            putBoolean(WANTED, true)
            remove(REMINDED)
        }
        NotificationManagerCompat.from(ctx).cancel(NOTICE_ID)
    }

    fun onTurnedOff(ctx: Context) {
        // 开关还开着却断开了，是系统临时断的（切换用户等），之后会自己接回来
        if (!HostColorService.isEnabled(ctx)) sp.edit { remove(WANTED) }
    }

    /** 用户开过、没有自己关，现在却是关的 */
    fun isLost(ctx: Context) = HostColorService.supported && sp.getBoolean(WANTED, false) &&
        ThemeManager.prefs.followHostAppearance.getValue() && !HostColorService.isEnabled(ctx)

    /** 键盘每次露面时看一眼；服务好好连着时什么都不做 */
    fun check(ctx: Context) {
        if (HostColorService.instance != null || !isLost(ctx)) return
        if (restore(ctx) || sp.getBoolean(REMINDED, false)) return
        sp.edit { putBoolean(REMINDED, true) }
        remind(ctx)
    }

    private fun restore(ctx: Context): Boolean {
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) return false
        return runCatching {
            val me = ComponentName(ctx, HostColorService::class.java).flattenToString()
            val others = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            // 别的应用的服务原样留着
            val all = if (others.isNullOrEmpty()) me else "$others:$me"
            Settings.Secure.putString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, all) &&
                Settings.Secure.putInt(ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        }.onFailure { Timber.w(it, "restore exact color failed") }.getOrDefault(false)
    }

    private fun remind(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL, "精确取色", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "精确取色权限失效时提醒一次"
                }
            )
        }
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notice = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_baseline_palette_24)
            .setContentTitle("精确取色权限已失效")
            .setContentText("请在「已下载的应用」或「已下载的服务」中重新启用")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("请在「已下载的应用」或「已下载的服务」中重新启用「Ifboard 精确取色」")
            )
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // 没有通知权限时不出声，设置里还会写着
        runCatching { NotificationManagerCompat.from(ctx).notify(NOTICE_ID, notice) }
    }
}
