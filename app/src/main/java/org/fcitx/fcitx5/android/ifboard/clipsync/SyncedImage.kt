package org.fcitx.fcitx5.android.ifboard.clipsync

/** 别的设备同步来的图片在缓存里的名字，用来和键盘自己放回剪贴板的图（image_…）区分 */
internal object SyncedImage {

    const val PREFIX = "sync_"

    /** 形如 clip_images/sync_xxx.png 或 clip_images/sync_xxx/原文件名.png */
    fun isPath(segments: List<String>) =
        segments.size >= 2 && segments[0] == "clip_images" && segments[1].startsWith(PREFIX)
}
