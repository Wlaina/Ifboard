package org.fcitx.fcitx5.android.ifboard.clipsync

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
}
