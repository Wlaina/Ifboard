package org.fcitx.fcitx5.android.ifboard.clipsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 键盘只对同步来的图片弹「点击发送」；自己放回剪贴板的图不能再弹，否则会循环 */
class SyncedImageTest {

    @Test
    fun syncedScreenshotsAndImageFilesAreRecognized() {
        assertTrue(SyncedImage.isPath(listOf("clip_images", "sync_ab12.png")))
        assertTrue(SyncedImage.isPath(listOf("clip_images", "sync_ab12", "假期 照片.jpg")))
    }

    @Test
    fun ownCopiesAndHistoryAreNot() {
        assertFalse(SyncedImage.isPath(listOf("clip_images", "image_1766500000000.png")))
        assertFalse(SyncedImage.isPath(listOf("clip_images", "shot_ab12.png")))
        assertFalse(SyncedImage.isPath(listOf("downloads", "sync_ab12.png")))
        assertFalse(SyncedImage.isPath(listOf("clip_images")))
        assertFalse(SyncedImage.isPath(emptyList()))
    }

    private fun name(hash: String, at: Long) = SyncedImage.key(hash.repeat(12), at, "id-$at") + ".png"

    @Test
    fun panelKeepsTheNewestImagesAndHidesRepeats() {
        // a 又复制了一次；文件夹里列出来的顺序是乱的
        val a2 = name("a", 1005); val c = name("c", 1004); val a1 = name("a", 1003); val b = name("b", 1002); val d = name("d", 1001)
        val names = listOf(b, a1, d, a2, c)
        assertEquals(listOf(a2, c, b), SyncedImage.newest(names, 0, 3))
        assertEquals(listOf(a2, c, b, d), SyncedImage.newest(names, 0, 50))
        assertEquals(listOf(a2, c), SyncedImage.newest(names, 1003, 50))
    }

    @Test
    fun hashSurvivesFolderAndFileNames() {
        val key = SyncedImage.key("0123456789abcdef", 1766500000123, "id-42")
        assertTrue(SyncedImage.isPath(listOf("clip_images", key)))
        assertEquals("0123456789ab", SyncedImage.hashOf(key))
        assertEquals("0123456789ab", SyncedImage.hashOf("$key.png"))
        assertEquals(1766500000123, SyncedImage.timeOf(key))
        assertEquals(1766500000123, SyncedImage.timeOf("$key.png"))
        assertEquals(0L, SyncedImage.timeOf("sync_ab12.png"))
    }

    @Test
    fun keepCountFollowsTheComputerButStaysSane() {
        assertEquals(5, SyncedImage.keepCount(1))
        assertEquals(20, SyncedImage.keepCount(20))
        assertEquals(50, SyncedImage.keepCount(1_000_000_000_000))
    }
}
