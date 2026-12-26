/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 查看、删除中文里打过的词。
 *
 * 中文词记在 Rime 的用户词库里（LevelDB，运行时由引擎占着，不能直接读写），所以借用它自己的同步快照：
 *  · 读：sync/<本机>/<词库>.userdb.txt，每行「编码\t词\tc=次数 d=… t=…」；
 *  · 删：另写一份次数为负的快照让引擎合并。Rime 合并时取绝对值较大的次数，负数表示已删除；
 *    本机下次导出的快照也带着这个负数，其他设备同步后会跟着删。以后再打这个词会重新学。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import java.io.File

object ChineseUserDict {

    data class Word(val text: String, val count: Int)

    internal class Row(val db: String, val code: String, val text: String, val count: Int)

    private const val SUFFIX = ".userdb.txt"
    private const val DELETE_DIR = "ifboard-delete"

    /** 本机打过的词的快照放在哪；还没有设备号时为空 */
    internal fun ownDir(ctx: Context): File? =
        IfboardSync.installationId(ctx)?.let { File(WordLearner.rimeDir(ctx), "sync/$it") }

    /**
     * 快照还没有，或词库在上次导出之后又变过。最后打的一个词引擎会先攒着、不写盘，
     * 所以超过一分钟的快照一律当作旧的。
     */
    fun stale(ctx: Context): Boolean {
        val dir = ownDir(ctx) ?: return false
        val dbs = WordLearner.rimeDir(ctx).listFiles { f -> f.isDirectory && f.name.endsWith(".userdb") && f.name != "ifb_learn.userdb" }
            .orEmpty()
        return dbs.any { db ->
            val snap = File(dir, db.name + ".txt")
            !snap.isFile || snap.lastModified() + 60_000L < System.currentTimeMillis()
        }
    }

    fun list(ctx: Context): List<Word> = list(ownDir(ctx) ?: return emptyList())

    internal fun list(dir: File): List<Word> {
        val counts = HashMap<String, Int>()
        forEachRow(dir) { _, _, _, text, count -> if (count > 0) counts.merge(text, count, ::maxOf) }
        return counts.map { Word(it.key, it.value) }
            .sortedWith(compareByDescending<Word> { it.count }.thenBy { it.text })
    }

    internal fun rows(dir: File, word: String): List<Row> = buildList {
        forEachRow(dir) { db, line, tab, text, count -> if (text == word) add(Row(db, line.substring(0, tab), text, count)) }
    }

    /**
     * 打过两次以上的词和它现在的分量，给自动联想用。
     * 分量是 Rime 自己记的「最近用得多不多」（d），隔得越久越小，t 是上次更新时的刻度。
     */
    internal fun habits(dir: File): Map<String, Float> {
        val out = HashMap<String, Float>()
        val files = dir.listFiles { f -> f.name.endsWith(SUFFIX) && f.name != "ifb_learn$SUFFIX" }.orEmpty()
        for (f in files) {
            val tick = f.useLines { l -> l.takeWhile { it.startsWith("#") }.firstOrNull { it.startsWith("#@/tick\t") } }
                ?.substringAfter('\t')?.trim()?.toLongOrNull() ?: 0L
            forEachRow(f) { line, tab, text, count ->
                if (count < 2 || text.length !in 2..MAX_HABIT || !text.all { it in '\u3400'..'\u9fff' }) return@forEachRow
                val at = tab + 1 + text.length
                val d = field(line, " d=", at)?.toFloatOrNull() ?: return@forEachRow
                val age = (tick - (field(line, " t=", at)?.toLongOrNull() ?: tick)).coerceAtLeast(0L)
                out.merge(text, d * kotlin.math.exp(-age / 200f), ::maxOf)
            }
        }
        return out
    }

    private fun field(line: String, name: String, from: Int): String? {
        val i = line.indexOf(name, from)
        if (i < 0) return null
        val end = line.indexOf(' ', i + name.length).let { if (it < 0) line.length else it }
        return line.substring(i + name.length, end)
    }

    private const val MAX_HABIT = 6

    /** 词库有上万行，逐行读、不建中间列表，省内存。编码是 line 里第 tab 个字符之前的部分 */
    private inline fun forEachRow(dir: File, action: (db: String, line: String, tab: Int, text: String, count: Int) -> Unit) {
        val files = dir.listFiles { f -> f.name.endsWith(SUFFIX) && f.name != "ifb_learn$SUFFIX" }.orEmpty()
        for (f in files) {
            val db = f.name.removeSuffix(SUFFIX)
            forEachRow(f) { line, tab, text, count -> action(db, line, tab, text, count) }
        }
    }

    private inline fun forEachRow(f: File, action: (line: String, tab: Int, text: String, count: Int) -> Unit) {
        f.useLines { lines ->
            for (line in lines) {
                if (line.startsWith("#")) continue
                val t1 = line.indexOf('\t')
                val t2 = line.indexOf('\t', t1 + 1)
                if (t1 < 0 || t2 < 0) continue
                val text = line.substring(t1 + 1, t2)
                if (isChineseWord(text)) action(line, t1, text, countOf(line, t2 + 1))
            }
        }
    }

    /** 从「c=次数 d=… t=…」里取次数 */
    private fun countOf(line: String, from: Int): Int {
        val c = line.indexOf("c=", from)
        if (c < 0) return 0
        val end = line.indexOf(' ', c).let { if (it < 0) line.length else it }
        return line.substring(c + 2, end).trim().toIntOrNull() ?: 0
    }

    /** 单字谈不上「学到」，只列两个字以上的 */
    private fun isChineseWord(s: String) =
        s.codePointCount(0, s.length) >= 2 && s.codePoints().anyMatch { Character.isIdeographic(it) }

    suspend fun delete(ctx: Context, text: String): Boolean {
        val own = ownDir(ctx) ?: return false
        val dir = File(own.parentFile, DELETE_DIR)
        // 引擎手里可能还攒着刚打的几次没写盘，合并后次数会比快照里大，这时按新次数再删一次
        repeat(2) {
            try {
                if (writeTombstones(own, dir, text) == 0) return it > 0
                IfboardSync.rimeSync()
            } finally {
                dir.deleteRecursively()
            }
        }
        return rows(own, text).none { it.count > 0 }
    }

    internal fun writeTombstones(own: File, target: File, text: String): Int {
        val hits = rows(own, text).filter { it.count > 0 }
        if (hits.isEmpty()) return 0
        target.mkdirs()
        hits.groupBy { it.db }.forEach { (db, rows) ->
            val header = File(own, db + SUFFIX).useLines { l -> l.takeWhile { it.startsWith("#") }.toList() }
            val tick = header.firstOrNull { it.startsWith("#@/tick\t") }?.substringAfter('\t')?.trim() ?: "1"
            File(target, db + SUFFIX).writeText(
                (header + rows.map { "${it.code}\t${it.text}\tc=${-(it.count + 1)} d=0 t=$tick" }).joinToString("\n", postfix = "\n")
            )
        }
        return hits.size
    }
}
