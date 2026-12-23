/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 键盘自己不能弹权限窗口，截图要用的「照片」权限由这个透明页面来问（和 MicPermissionActivity 一样）。
 */
package org.fcitx.fcitx5.android.ui.main

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ifboard.BackgroundStart
import org.fcitx.fcitx5.android.input.clipboard.Screenshots
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.utils.UiLanguage

class PhotoPermissionActivity : Activity() {

    private var askedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        UiLanguage.legacyApply(resources)
        super.onCreate(savedInstanceState)
        if (Screenshots.access(this) == Screenshots.Access.Full) {
            Screenshots.setWanted(this, true)
            finish()
            return
        }
        askedAt = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) finish()
        else if (savedInstanceState == null) requestPermissions(Screenshots.permissions(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (Screenshots.access(this)) {
            Screenshots.Access.Full -> {
                Screenshots.setWanted(this, true)
                say("好了，以后截的图会出现在键盘的剪贴板里")
            }
            Screenshots.Access.Partial -> return explain("只允许几张的话，看不到新截图。到「权限 › 照片和视频」里改成允许全部。")
            // 系统没有弹窗就直接回绝（以前拒绝过两次），只能去设置里开
            Screenshots.Access.None -> if (SystemClock.elapsedRealtime() - askedAt < SILENT_MS) {
                return explain("系统不再弹窗问了。到「权限 › 照片和视频」里允许${Screenshots.pickAll}。")
            }
        }
        finish()
    }

    /** 用弹窗说清楚再带过去；有的手机关了通知就不显示底部提示 */
    private fun explain(text: String) {
        AlertDialog.Builder(ContextThemeWrapper(this, R.style.Theme_Ifboard_Page))
            .setTitle("截图需要照片权限")
            .setMessage(text)
            .setPositiveButton("去设置") { _, _ -> openSettings() }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { finish() }
            .create()
            .showWarm()
    }

    private fun say(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun openSettings() = runCatching {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    companion object {
        private const val SILENT_MS = 500L

        /** 从键盘里打开 */
        fun launch(context: Context) {
            BackgroundStart.startFromIme(
                context,
                Intent(context, PhotoPermissionActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        }

        /** 从设置页打开 */
        fun ask(activity: Activity) = activity.startActivity(Intent(activity, PhotoPermissionActivity::class.java))
    }
}
