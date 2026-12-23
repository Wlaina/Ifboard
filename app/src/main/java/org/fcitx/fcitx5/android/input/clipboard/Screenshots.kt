/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 截图进剪贴板 —— 用户要不要、有没有照片权限、怎么在媒体库里认出截图。
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.preference.PreferenceManager

object Screenshots {
    const val PREF_ON = "ifb_clip_screenshots"

    enum class Access { Full, /** 只给了选中的几张（安卓 14 起），新截图看不到 */ Partial, None }

    /** 开关：截图也放进剪贴板面板和菜单栏 */
    fun wanted(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_ON, true)

    fun setWanted(ctx: Context, on: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit { putBoolean(PREF_ON, on) }
        onChanged?.invoke()
    }

    /** 开关或权限变了：开着的剪贴板面板要马上跟上 */
    var onChanged: (() -> Unit)? = null

    /** 安卓 14 起系统会多问一句给全部还是只给几张，得提醒选全部；各家按钮的字不一样，只说意思 */
    val pickAll: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) "，请选允许全部照片" else ""

    private fun has(ctx: Context, p: String) =
        ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun access(ctx: Context): Access = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ->
            if (has(ctx, Manifest.permission.READ_EXTERNAL_STORAGE)) Access.Full else Access.None
        has(ctx, Manifest.permission.READ_MEDIA_IMAGES) -> Access.Full
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            has(ctx, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> Access.Partial
        else -> Access.None
    }

    fun permissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /** 想要截图，但还读不到：该提醒用户去允许 */
    fun needsPermission(ctx: Context) = wanted(ctx) && access(ctx) != Access.Full

    /** 各家放截图的文件夹名字不一样（LIKE 不分大小写，_ 代表任意一个字） */
    internal val FOLDERS = listOf(
        "%screenshot%", "%screen_shot%", "%screencap%", "%screen_cap%", "%截屏%", "%截图%", "%截圖%", "%擷圖%", "%スクリーンショット%"
    )

    /** 有的手机把截图和照片放在一起，只能靠文件名认 */
    internal val NAMES = listOf("screenshot%", "截屏%", "截图%")

    internal fun selection(scoped: Boolean, newerOnly: Boolean): Pair<String, List<String>> {
        // 安卓 9 及更早没有 RELATIVE_PATH，用整条路径认，文件名也在里面
        val where = if (scoped) FOLDERS.map { "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" } +
            NAMES.map { "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?" }
        else FOLDERS.map { "_data LIKE ?" }
        val time = "${MediaStore.MediaColumns.DATE_ADDED} ${if (newerOnly) ">" else ">="} ?"
        // 有的系统先占位、过一会儿才写完；没写完的读不出来
        val done = if (scoped) " AND ${MediaStore.MediaColumns.IS_PENDING} = 0" else ""
        return "(${where.joinToString(" OR ")}) AND $time$done" to if (scoped) FOLDERS + NAMES else FOLDERS
    }

    /** [sinceSec] 之后的截图，从新到旧；三列依次是编号、类型、时间（秒）。必须在非主线程调用 */
    fun query(ctx: Context, sinceSec: Long, newerOnly: Boolean = false): Cursor? {
        if (access(ctx) == Access.None) return null
        val (where, args) = selection(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q, newerOnly)
        return ctx.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED),
            where, (args + sinceSec.toString()).toTypedArray(),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC"
        )
    }
}
