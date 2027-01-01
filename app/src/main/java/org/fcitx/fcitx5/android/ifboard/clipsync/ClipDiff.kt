/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 点「同步剪贴板」时，比一比哪些还没收过来、哪些还没传出去
 */
package org.fcitx.fcitx5.android.ifboard.clipsync

internal object ClipDiff {
    class Entry(val hash: String, val ts: Long)

    /**
     * @param pull 别处有、这边没有的（[remote] 里的序号，从旧到新）
     * @param push 这边有、还没传出去的（[local] 里的序号，从旧到新）
     * @param useRemote 别处最新的那条比这边剪贴板里的还新：收下后放进剪贴板
     */
    class Plan(val pull: List<Int>, val push: List<Int>, val useRemote: Boolean)

    /**
     * @param clip 现在剪贴板里的那条；空的、读不到时为 null
     * @param known 已经送达过或从别处收到过的内容
     */
    fun plan(remote: List<Entry>, local: List<Entry>, clip: Entry?, known: Set<String>): Plan {
        val here = local.mapTo(HashSet()) { it.hash }.apply { clip?.let { add(it.hash) } }
        val there = remote.mapTo(HashSet()) { it.hash }
        fun pick(list: List<Entry>, skip: Set<String>) = list.indices
            .filter { list[it].hash !in known && list[it].hash !in skip }
            .sortedBy { list[it].ts }
            .distinctBy { list[it].hash }
        val pull = pick(remote, here)
        val push = pick(local, there)
        val best = remote.maxByOrNull { it.ts }
        val useRemote = best != null && pull.any { remote[it].hash == best.hash } && (clip == null || best.ts > clip.ts)
        return Plan(pull, push, useRemote)
    }

    fun summary(received: Int, sent: Int): String = when {
        received > 0 && sent > 0 -> "收到 $received 条，传出 $sent 条"
        received > 0 -> "收到 $received 条"
        sent > 0 -> "传出 $sent 条"
        else -> "同步完成"
    }
}
