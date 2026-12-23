package org.fcitx.fcitx5.android.ifboard.clipsync

/** 同步来的图片在缓存里的名字：clip_images/sync_<内容哈希>_<收到的时间>_<编号>.png，有原文件名的是 clip_images/sync_<…>/原名 */
object SyncedImage {
    const val PREFIX = "sync_"

    /** 面板里最少留几张；电脑把「一次最多同步几个」调大时跟着变多 */
    const val MIN_KEEP = 5
    private const val MAX_KEEP = 50

    fun isPath(segments: List<String>): Boolean =
        segments.size >= 2 && segments[0] == "clip_images" && segments[1].startsWith(PREFIX)

    /** 时间写在名字里：有的手机读文件时间只精确到秒，一批图片就分不出先后 */
    fun key(hash: String, at: Long, id: String) = "$PREFIX${hash.take(12)}_${at}_${id.filter { it.isLetterOrDigit() }}"

    fun timeOf(name: String): Long = name.removePrefix(PREFIX).split('_').getOrNull(1)?.toLongOrNull() ?: 0L

    /** 同一张图反复复制时编号不同、哈希相同，面板里只列一张 */
    fun hashOf(name: String) = name.removePrefix(PREFIX).substringBefore('.').substringBefore('_')

    fun keepCount(fromPeer: Long): Int = fromPeer.coerceIn(MIN_KEEP.toLong(), MAX_KEEP.toLong()).toInt()

    /** 面板里要列的，从新到旧：每张图只留最新的一份，不要 [since] 以前的，最多 [keep] 张 */
    fun newest(names: List<String>, since: Long, keep: Int): List<String> =
        names.filter { timeOf(it) >= since }.sortedByDescending { timeOf(it) }.distinctBy { hashOf(it) }.take(keep)
}
