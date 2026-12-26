package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.data.clipboard.ClipboardSearchQuery
import org.fcitx.fcitx5.android.data.clipboard.ManualCopyTracker
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fcitx.fcitx5.android.ifboard.clipsync.shouldSuppressClipPublish
import org.fcitx.fcitx5.android.input.clipboard.ClipboardAdapter
import org.fcitx.fcitx5.android.input.clipboard.ClipboardImages
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardTest {

    @Test
    fun excerptTextPreservesLineBreaksWhenMasked() {
        assertEquals("•••\n•••", ClipboardAdapter.excerptText("abc\ndef", mask = true))
        assertEquals("abc\ndef", ClipboardAdapter.excerptText("abc\ndef", mask = false))
    }

    @Test
    fun selectOutdatedIdsKeepsMostRecentByTimestamp() {
        // 模拟重复复制导致旧 id 拥有更新时间戳的场景
        val entries = listOf(
            ClipboardEntry(id = 1, text = "recopied-newest", timestamp = 300L),
            ClipboardEntry(id = 2, text = "oldest", timestamp = 100L),
            ClipboardEntry(id = 3, text = "middle", timestamp = 200L)
        )
        assertArrayEquals(intArrayOf(2), ClipboardEntry.selectOutdatedIds(entries, limit = 2))
        assertArrayEquals(intArrayOf(1, 2, 3), ClipboardEntry.selectOutdatedIds(entries, limit = 0))
    }

    @Test
    fun dismissOneStateFiltersOnlyTargetAndPreservesUndo() {
        val initial = ClipboardImages.DismissState(clearedAt = 100L, clearedUri = null)
        val clipUri = "content://clipboard/image/1"
        val shotNewer = "content://media/external/images/media/10"
        val shotOlder = "content://media/external/images/media/9"

        // 单删其中一张截图，其余截图和剪贴板图片仍可见
        val afterDeleteShot = ClipboardImages.computeDismissOneState(initial, shotNewer)
        assertTrue(ClipboardImages.shouldFilterImage(shotNewer, 300L, isFromClipboard = false, afterDeleteShot))
        assertFalse(ClipboardImages.shouldFilterImage(shotOlder, 200L, isFromClipboard = false, afterDeleteShot))
        assertFalse(ClipboardImages.shouldFilterImage(clipUri, 400L, isFromClipboard = true, afterDeleteShot))

        // 再单删系统剪贴板图片，两张被删均被过滤，剩余旧截图仍保留
        val afterDeleteClip = ClipboardImages.computeDismissOneState(afterDeleteShot, clipUri)
        assertTrue(ClipboardImages.shouldFilterImage(clipUri, 400L, isFromClipboard = true, afterDeleteClip))
        assertTrue(ClipboardImages.shouldFilterImage(shotNewer, 300L, isFromClipboard = false, afterDeleteClip))
        assertFalse(ClipboardImages.shouldFilterImage(shotOlder, 200L, isFromClipboard = false, afterDeleteClip))

        // 恢复 initial 状态后全部可见
        assertFalse(ClipboardImages.shouldFilterImage(shotNewer, 300L, isFromClipboard = false, initial))
        assertFalse(ClipboardImages.shouldFilterImage(clipUri, 400L, isFromClipboard = true, initial))
    }

    @Test
    fun dismissAllStateHidesAllDisplayedAndCompactsOldScreenshotUris() {
        val clip1 = "content://clipboard/image/1"
        val clip2 = "content://clipboard/image/2"
        val shotOld = "content://media/external/images/media/8"
        val shotRecent = "content://media/external/images/media/11"

        val beforeAll = ClipboardImages.DismissState(
            clearedAt = 100L,
            clearedUri = null,
            dismissedUris = setOf(shotOld)
        )
        val displayed = listOf(
            ClipboardImages.DismissImageMeta(clip1, fromClipboard = true, timestamp = 500L),
            ClipboardImages.DismissImageMeta(clip2, fromClipboard = true, timestamp = 500L),
            ClipboardImages.DismissImageMeta(shotRecent, fromClipboard = false, timestamp = 450L)
        )

        val cleared = ClipboardImages.computeDismissAllState(beforeAll, displayed, nowMs = 600L)
        assertEquals(600L, cleared.clearedAt)
        assertEquals(setOf(clip1, clip2), cleared.dismissedUris)
        assertTrue(ClipboardImages.shouldFilterImage(clip1, 650L, isFromClipboard = true, cleared))
        assertTrue(ClipboardImages.shouldFilterImage(clip2, 650L, isFromClipboard = true, cleared))
        assertTrue(ClipboardImages.shouldFilterImage(shotRecent, 450L, isFromClipboard = false, cleared))
        assertTrue(ClipboardImages.shouldFilterImage(shotOld, 200L, isFromClipboard = false, cleared))

        // 新拍的截图时间戳 > clearedAt 不被屏蔽，新复制的其他剪贴板图片亦不被屏蔽
        assertFalse(
            ClipboardImages.shouldFilterImage(
                "content://media/external/images/media/12",
                timestamp = 601L,
                isFromClipboard = false,
                cleared
            )
        )
        assertFalse(
            ClipboardImages.shouldFilterImage(
                "content://clipboard/image/3",
                timestamp = 650L,
                isFromClipboard = true,
                cleared
            )
        )
    }

    /** 模拟 SQLite `LIKE pattern ESCAPE '\'` 行为，用于验证搜索模式 */
    private fun sqliteLike(text: String, pattern: String): Boolean {
        val regex = StringBuilder("^")
        var i = 0
        while (i < pattern.length) {
            val ch = pattern[i]
            when {
                ch == '\\' && i + 1 < pattern.length -> {
                    regex.append(Regex.escape(pattern[i + 1].toString()))
                    i += 2
                }
                ch == '%' -> {
                    regex.append("[\\s\\S]*")
                    i++
                }
                ch == '_' -> {
                    regex.append("[\\s\\S]")
                    i++
                }
                else -> {
                    regex.append(Regex.escape(ch.toString()))
                    i++
                }
            }
        }
        regex.append("$")
        return Regex(regex.toString(), RegexOption.IGNORE_CASE).matches(text)
    }

    @Test
    fun searchQueryEscapesWildcardsAndSupportsChineseAndMultiTokens() {
        // 空白输入返回空列表
        assertTrue(ClipboardSearchQuery.buildLikePatterns("").isEmpty())
        assertTrue(ClipboardSearchQuery.buildLikePatterns("   \t\n  ").isEmpty())

        // 特殊通配符转义：%、_、\ 不作为 SQLite 通配符误匹配
        val special = ClipboardSearchQuery.buildLikePatterns("100%_a\\b")
        assertEquals(listOf("%100\\%\\_a\\\\b%"), special)
        assertTrue(sqliteLike("折扣 100%_a\\b 已生效", special[0]))
        assertFalse(sqliteLike("折扣 100XXa\\b 已生效", special[0]))
        assertFalse(sqliteLike("折扣 10099a\\b 已生效", special[0]))

        // 中文与多词空格拆分（顺序无关、大小写不敏感）
        val multi = ClipboardSearchQuery.buildLikePatterns("  北京   快递  SF ")
        assertEquals(listOf("%北京%", "%快递%", "%SF%"), multi)
        val candidate = "sf顺丰快递已到达北京市海淀区"
        assertTrue(multi.all { sqliteLike(candidate, it) })
        assertFalse(multi.all { sqliteLike("上海顺丰快递sf", it) })

        // 超过 MAX_TOKENS 时，第 4 个模式保留剩余完整片段
        val many = ClipboardSearchQuery.buildLikePatterns("一 二 三 四 五")
        assertEquals(ClipboardSearchQuery.MAX_TOKENS, many.size)
        assertEquals(listOf("%一%", "%二%", "%三%", "%四 五%"), many)
    }

    @Test
    fun deleteLastCodePointHandlesChineseAsciiAndEmojiSurrogatePairs() {
        val sb = StringBuilder("你好a😀")
        assertTrue(ClipboardSearchQuery.deleteLastCodePoint(sb))
        assertEquals("你好a", sb.toString())
        assertTrue(ClipboardSearchQuery.deleteLastCodePoint(sb))
        assertEquals("你好", sb.toString())
        assertTrue(ClipboardSearchQuery.deleteLastCodePoint(sb))
        assertEquals("你", sb.toString())
        assertTrue(ClipboardSearchQuery.deleteLastCodePoint(sb))
        assertEquals("", sb.toString())
        assertFalse(ClipboardSearchQuery.deleteLastCodePoint(sb))
    }

    @Test
    fun manualCopyTrackerDeduplicatesSingleMatchingListenerEvent() {
        val tracker = ManualCopyTracker(dedupWindowMs = 2_000L)

        // 1. 主动复制后，紧随其后的相同文本与时间戳事件被消费一次
        tracker.record("测试同步文本", elapsedMs = 1_000L)
        tracker.attachClipTimestamp(55_000L)
        assertTrue(tracker.consumeIfMatches("测试同步文本", clipTimestamp = 55_000L, nowElapsedMs = 1_200L))
        // 已消费后，再次出现相同文本不再被吞
        assertFalse(tracker.consumeIfMatches("测试同步文本", clipTimestamp = 55_000L, nowElapsedMs = 1_300L))

        // 2. 时间戳不同时不消费（说明发生了新的复制）
        tracker.record("same", elapsedMs = 2_000L)
        tracker.attachClipTimestamp(60_000L)
        assertFalse(tracker.consumeIfMatches("same", clipTimestamp = 60_500L, nowElapsedMs = 2_100L))
        // 文本不同时不消费
        assertFalse(tracker.consumeIfMatches("other", clipTimestamp = 60_000L, nowElapsedMs = 2_150L))
        // 原匹配项仍在有效期内
        assertTrue(tracker.consumeIfMatches("same", clipTimestamp = 60_000L, nowElapsedMs = 2_200L))

        // 3. 超出时间窗自动失效
        tracker.record("expired", elapsedMs = 5_000L)
        assertFalse(tracker.consumeIfMatches("expired", clipTimestamp = null, nowElapsedMs = 7_001L))

        // 4. 低版本 Android 无 clipTimestamp 时按文本与时间窗匹配
        tracker.record("legacy", elapsedMs = 10_000L)
        assertTrue(tracker.consumeIfMatches("legacy", clipTimestamp = null, nowElapsedMs = 10_500L))

        // 5. clear 后不消费
        tracker.record("failed-write", elapsedMs = 20_000L)
        tracker.clear()
        assertFalse(tracker.consumeIfMatches("failed-write", clipTimestamp = null, nowElapsedMs = 20_100L))
    }

    @Test
    fun shouldSuppressClipPublishRespectsForceAndEchoGuard() {
        // 普通监听：任一防回传标记命中均应拦截
        assertTrue(shouldSuppressClipPublish(force = false, suppressed = true, ownWrite = false))
        assertTrue(shouldSuppressClipPublish(force = false, suppressed = false, ownWrite = true))
        assertTrue(shouldSuppressClipPublish(force = false, suppressed = true, ownWrite = true))
        assertFalse(shouldSuppressClipPublish(force = false, suppressed = false, ownWrite = false))

        // 面板主动点击「复制」：强制同步，不受防回传拦截
        assertFalse(shouldSuppressClipPublish(force = true, suppressed = true, ownWrite = true))
        assertFalse(shouldSuppressClipPublish(force = true, suppressed = true, ownWrite = false))
        assertFalse(shouldSuppressClipPublish(force = true, suppressed = false, ownWrite = true))
        assertFalse(shouldSuppressClipPublish(force = true, suppressed = false, ownWrite = false))
    }
}
