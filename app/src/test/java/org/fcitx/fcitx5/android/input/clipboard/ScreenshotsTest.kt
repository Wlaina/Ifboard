/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotsTest {

    /** 和 SQLite 的 LIKE 一样：% 任意多个字，_ 一个字，英文不分大小写 */
    private fun like(patterns: List<String>, s: String) = patterns.any { p ->
        Regex(p.map { if (it == '%') ".*" else if (it == '_') "." else Regex.escape(it.toString()) }.joinToString(""), RegexOption.IGNORE_CASE)
            .matches(s)
    }

    @Test
    fun knowsWhereEachBrandKeepsScreenshots() {
        for (dir in listOf(
            "Pictures/Screenshots/", "DCIM/Screenshots/", "DCIM/Screenshot/", "Pictures/ScreenShots/", "截屏/", "Pictures/截图/",
            "Pictures/屏幕截图/", "DCIM/ScreenCapture/", "Pictures/Screen shots/", "Pictures/螢幕截圖/"
        )) assertTrue(dir, like(Screenshots.FOLDERS, dir))
        for (dir in listOf("DCIM/Camera/", "Pictures/WeiXin/", "Download/", "Pictures/")) assertFalse(dir, like(Screenshots.FOLDERS, dir))
        assertTrue(like(Screenshots.NAMES, "Screenshot_20261223-134700.png"))
        assertFalse(like(Screenshots.NAMES, "IMG_20261223.jpg"))
    }

    @Test
    fun everyPlaceholderHasAnArgument() {
        for (scoped in listOf(true, false)) for (newer in listOf(true, false)) {
            val (where, args) = Screenshots.selection(scoped, newer)
            assertEquals(args.size + 1, where.count { it == '?' }) // 最后一个是时间
            // 旧系统没有这几列，写进去整个查询会失败
            if (!scoped) assertFalse("relative_path" in where || "is_pending" in where)
        }
    }

    @Test
    fun columnsFollowTheWidth() {
        // 手机竖屏：单独 2 列，文字和图片都有时各 1 列
        assertEquals(2, clipboardColumns(360f, shared = false))
        assertEquals(1, clipboardColumns(411f, shared = true))
        // 平板横屏 1280dp、竖屏 800dp
        assertEquals(4, clipboardColumns(1280f, shared = false))
        assertEquals(3, clipboardColumns(1280f, shared = true))
        // 两侧还有几 dp 留白
        assertEquals(2, clipboardColumns(796f, shared = true))
        // 悬浮小键盘
        assertEquals(1, clipboardColumns(300f, shared = true))
    }

    @Test
    fun cardImageCoversTheCard() {
        val (w, h) = ClipboardImageAdapter.coverSize(1080, 2400, 540, 360)
        assertTrue(w == 540 && h == 1200)
        val wide = ClipboardImageAdapter.coverSize(4000, 1000, 540, 360)
        assertTrue(wide.first >= 540 && wide.second == 360)
        // 原图比卡片小：不放大
        assertEquals(100 to 50, ClipboardImageAdapter.coverSize(100, 50, 540, 360))
    }
}
