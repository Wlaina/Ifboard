/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import androidx.annotation.ColorInt
import org.fcitx.fcitx5.android.data.theme.PlateColor

/**
 * 应用在自己的主题里写明的页面底色。没开精确取色时看不到屏幕，圆角外面怎么办听它的，比猜一个灰白准。
 * 只读应用公开的资源，不需要权限；应用在代码或布局里另外涂的颜色这里看不出来。
 */
object AppPage {
    /** 安卓兼容库给的默认值。应用没有自己定过，说明不了什么 */
    private val untouched = setOf(0xff303030.toInt(), 0xfffafafa.toInt())

    /** 一种颜色至少占到这么多页面才算是这个应用的底色 */
    private const val SHARE = 1f / 3

    /** 不用补：绝大多数页面都写了底色，露出来的就是它自己。跟着壁纸变的颜色是运行时才换上的，只有这样才对得上 */
    const val SHOW_THROUGH = 1

    /** 窗口底色多半是启动页的品牌色，页面自己另外涂了颜色：露出来、补上去都是一块鲜艳的异色 */
    const val BRAND = 2

    /** 至少这么多页面的底色靠得住，才敢直接露出来；淘宝、微信、QQ 都远不到一半 */
    private const val TRUSTED = 0.8f

    /**
     * @param full 盖满屏幕的页面各自的窗口底色
     * @param overlay 应用是盖在桌面上的一层（全局搜索、桌面自己），后面透出壁纸，补哪个颜色都接不上
     */
    fun decide(full: List<Int?>, dark: Boolean, overlay: Boolean = false): Int? {
        if (overlay) return SHOW_THROUGH
        val solid = full.filterNotNull().filter { it ushr 24 == 0xff }
        val vivid = solid.count(PlateColor::vivid)
        val good = solid.count { !PlateColor.vivid(it) && PlateColor.isDark(it, null) == dark }
        return when {
            vivid > 0 && vivid * 2 >= solid.size -> BRAND
            // 有一个页面是品牌色也不能露：看不出现在开着的是不是正好那一页
            vivid == 0 && full.isNotEmpty() && good >= full.size * TRUSTED -> SHOW_THROUGH
            else -> pick(full, dark)
        }
    }

    /**
     * @param windows 每个页面的窗口底色，没写明或者是图片的为 null
     * @param dark 应用现在是深是浅，对不上的不要
     */
    @ColorInt
    fun pick(windows: List<Int?>, dark: Boolean): Int? {
        val solid = windows.filterNotNull().filter { it ushr 24 == 0xff }
        val (color, count) = solid.groupingBy { it }.eachCount()
            .filterKeys { PlateColor.isDark(it, null) == dark && !PlateColor.vivid(it) }
            .maxByOrNull { it.value } ?: return null
        return color.takeIf { it !in untouched && count >= solid.size * SHARE }
    }

    /** 要读应用的资源包，几十到两百毫秒，放在后台线程 */
    fun read(ctx: Context, pkg: String, dark: Boolean, night: Boolean): Int? = runCatching {
        val activities = ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES).activities ?: return null
        val config = Configuration(ctx.resources.configuration).apply {
            uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        val res = ctx.createPackageContext(pkg, 0).createConfigurationContext(config).resources
        val known = HashMap<Int, Window>()
        val value = TypedValue()
        fun Resources.Theme.on(attr: Int) = resolveAttribute(attr, value, true) && value.data != 0
        val windows = activities.map { a ->
            known.getOrPut(a.themeResource) {
                val theme = res.newTheme().apply { applyStyle(a.themeResource, true) }
                val floating = theme.on(android.R.attr.windowIsFloating)
                val clear = theme.on(android.R.attr.windowIsTranslucent) || theme.on(android.R.attr.windowShowWallpaper)
                Window(!floating && !clear, !floating && clear, when {
                    !theme.resolveAttribute(android.R.attr.windowBackground, value, true) -> null
                    value.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT -> value.data
                    value.resourceId == 0 || value.string?.endsWith(".xml") != true -> null
                    else -> runCatching { (theme.getDrawable(value.resourceId) as? ColorDrawable)?.color }.getOrNull()
                })
            }
        }
        decide(windows.filter { it.full }.map { it.color }, dark, windows.any { it.clear } && isOverlay(ctx.packageManager, pkg))
    }.getOrNull()

    /** 普通应用的启动页也常是透明的，不能只看有没有透明的页面：没有桌面图标的，或者就是桌面，才算 */
    private fun isOverlay(pm: PackageManager, pkg: String): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return pm.getLaunchIntentForPackage(pkg) == null || pm.queryIntentActivities(home.setPackage(pkg), 0).isNotEmpty()
    }

    /**
     * @param full 盖满屏幕，不是弹窗也不透明
     * @param clear 盖满屏幕，但是透明
     */
    private class Window(val full: Boolean, val clear: Boolean, val color: Int?)
}
