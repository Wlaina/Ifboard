/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 自动联想。一个词上屏后，猜下一个词。默认关，全在手机上算，不联网。
 */
package org.fcitx.fcitx5.android.ifboard.predict

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import timber.log.Timber
import java.io.File
import java.util.concurrent.Executors

/** 出多少。只影响候选的个数和把握，不影响数据 */
enum class PredictAmount(val key: String, val title: String, val summary: String, internal val lowest: Char, val most: Int) {
    Few("few", "少一点", "很有把握时才出，最多 3 个", 'a', 3),
    Normal("normal", "适中", "最多 5 个", 'b', 5),
    Many("many", "多一点", "能猜就猜，最多 8 个", 'c', 8)
}

/** 一份排好序的「前文 → 后面的词」表。整个文件一直是字节，用二分查找，不展开成对象 */
internal class NextWordTable(private val data: ByteArray) {
    /** [head] 后面的词，附把握大小 a（大）b c（小） */
    fun find(head: String): List<Pair<String, Char>> {
        val key = head.toByteArray()
        var lo = 0
        var hi = data.size
        while (lo < hi) {
            // 退到这一行的开头
            var start = (lo + hi) ushr 1
            while (start > lo && data[start - 1] != NL) start--
            val c = compare(start, key)
            when {
                c == 0 -> return parse(start + key.size + 1)
                c < 0 -> {
                    lo = start
                    while (lo < hi && data[lo] != NL) lo++
                    lo++
                }
                else -> hi = start
            }
        }
        return emptyList()
    }

    /** 这一行的前文和 [key] 比：负数表示这一行更小 */
    private fun compare(start: Int, key: ByteArray): Int {
        var i = start
        for (k in key) {
            val b = data[i]
            if (b == TAB) return -1
            val d = (b.toInt() and 255) - (k.toInt() and 255)
            if (d != 0) return d
            i++
        }
        return if (data[i] == TAB) 0 else 1
    }

    private fun parse(from: Int): List<Pair<String, Char>> {
        var end = from
        while (end < data.size && data[end] != NL) end++
        val out = ArrayList<Pair<String, Char>>()
        var level = 'c'
        val s = String(data, from, end - from, Charsets.UTF_8)
        var i = 0
        while (i < s.length) {
            if (s[i] != ' ') level = s[i]
            var j = i + 1
            while (j < s.length && s[j] !in " abc") j++
            if (j > i + 1) out += s.substring(i + 1, j) to level
            i = j
        }
        return out
    }

    private companion object {
        const val NL = '\n'.code.toByte()
        const val TAB = '\t'.code.toByte()
    }
}

/** 用户自己的部分：常接着选、常接着打的词，还有点了「不再显示」的词。一行一条 */
internal class NextWordMemory(lines: Sequence<String> = emptySequence()) {
    private class Item(var count: Int)

    /** 按最近用到的先后，最旧的先扔 */
    private val learned = LinkedHashMap<Pair<String, String>, Item>(64, 0.75f, true)
    private val hidden = LinkedHashSet<String>()

    init {
        for (l in lines) {
            val p = l.split('\t')
            if (p.size == 2 && p[0] == "-") hidden += p[1]
            else if (p.size == 3) p[2].toIntOrNull()?.let { learned[p[0] to p[1]] = Item(it) }
        }
    }

    val hiddenWords get() = hidden.toList()
    val learnedCount get() = learned.size

    fun note(head: String, word: String, by: Int) {
        learned.getOrPut(head to word) { Item(0) }.let { it.count = (it.count + by).coerceAtMost(99) }
        while (learned.size > MAX) learned.remove(learned.keys.first())
    }

    /** 至少接过两次才算数，常用的在前 */
    fun after(head: String): List<String> =
        learned.entries.filter { it.key.first == head && it.value.count >= 2 }.sortedByDescending { it.value.count }.map { it.key.second }

    fun knows(head: String, word: String) = (head to word) in learned.keys
    fun forget(head: String, word: String) { learned.remove(head to word) }
    fun hide(word: String) {
        hidden += word
        learned.keys.filter { it.second == word }.forEach { learned.remove(it) }
    }
    fun isHidden(word: String) = word in hidden
    fun unhide(word: String) { hidden.remove(word) }
    fun clearLearned() = learned.clear()

    fun lines(): String = buildString {
        hidden.forEach { append("-\t").append(it).append('\n') }
        // 迭代不会改变先后顺序，只有 get / put 会
        learned.entries.forEach { append(it.key.first).append('\t').append(it.key.second).append('\t').append(it.value.count).append('\n') }
    }

    companion object { const val MAX = 1000 }
}

object NextWords {
    const val PREF = "ifb_predict"
    const val PREF_AMOUNT = "ifb_predict_amount"
    const val PREF_LEARN = "ifb_predict_learn"
    private const val ASSET = "ifboard/predict.dat"
    private const val MEMORY = "ifb_predict.txt"
    private const val MAX_HEAD = 4

    class Suggestion(val head: String, val word: String, val learned: Boolean)

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "ifb-predict").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    @Volatile
    private var table: NextWordTable? = null
    @Volatile
    private var memory: NextWordMemory? = null
    @Volatile
    private var loading = false

    private fun sp(ctx: Context): SharedPreferences = PreferenceManager.getDefaultSharedPreferences(ctx)
    fun enabled(ctx: Context) = sp(ctx).getBoolean(PREF, false)
    fun setEnabled(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(PREF, on).apply()
    fun amount(ctx: Context) = sp(ctx).getString(PREF_AMOUNT, null).let { v -> PredictAmount.entries.firstOrNull { it.key == v } } ?: PredictAmount.Few
    private fun learns(ctx: Context) = sp(ctx).getBoolean(PREF_LEARN, true)

    private fun file(ctx: Context) = File(ctx.filesDir, MEMORY)

    /** 打开着才读进内存（约 1.4 MB），在后台读 */
    fun prepare(ctx: Context) {
        if (table != null || loading || !enabled(ctx)) return
        loading = true
        val app = ctx.applicationContext
        io.execute {
            runCatching {
                memory(app)
                table = NextWordTable(app.assets.open(ASSET).use { it.readBytes() })
            }.onFailure { Timber.w(it, "predict data not loaded") }
            loading = false
        }
    }

    /** 关掉联想，或内存紧张时放掉 */
    fun release() { table = null }

    private fun memory(ctx: Context): NextWordMemory = memory ?: synchronized(this) {
        memory ?: NextWordMemory(runCatching { file(ctx).readLines() }.getOrDefault(emptyList()).asSequence()).also { memory = it }
    }

    private fun save(ctx: Context) {
        val app = ctx.applicationContext
        val m = memory(app)
        val text = synchronized(m) { m.lines() }
        io.execute {
            runCatching {
                val tmp = File(app.filesDir, "$MEMORY.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(file(app))) { file(app).delete(); tmp.renameTo(file(app)) }
            }.onFailure { Timber.w(it, "predict memory not saved") }
        }
    }

    internal fun isHan(c: Char) = c in '\u3400'..'\u9fff'

    /**
     * 该拿哪几个「前文」去查，长的在前。[committed] 是刚上屏的词，[before] 是光标前的文字（含它）。
     * 只有一个字时，要它自己就是一句话的开头或刚刚单独打出来才用，否则「今天」后面会按「天」来猜。
     */
    internal fun heads(before: String, committed: String): List<String> {
        val han = before.takeLastWhile(::isHan)
        if (han.isEmpty() || committed.isEmpty() || !isHan(committed.last())) return emptyList()
        return (minOf(MAX_HEAD, han.length) downTo 1)
            .filter { it > 1 || committed.length == 1 || han.length == 1 }
            .map { han.takeLast(it) }
    }

    internal fun rank(table: NextWordTable, memory: NextWordMemory, heads: List<String>, amount: PredictAmount): List<Suggestion> {
        val out = LinkedHashMap<String, Suggestion>()
        fun add(head: String, word: String, learned: Boolean) {
            if (out.size < amount.most && !memory.isHidden(word)) out.getOrPut(word) { Suggestion(head, word, learned) }
        }
        for (h in heads) memory.after(h).forEach { add(h, it, true) }
        for (h in heads) {
            val found = table.find(h)
            if (found.isEmpty()) continue
            found.forEach { (w, level) -> if (level <= amount.lowest) add(h, w, false) }
            // 最长的前文最准，查到就不再往短的找
            break
        }
        return out.values.toList()
    }

    fun suggest(ctx: Context, before: String, committed: String): List<Suggestion> {
        val t = table ?: return emptyList<Suggestion>().also { prepare(ctx) }
        val m = memory(ctx)
        return synchronized(m) { rank(t, m, heads(before, committed), amount(ctx)) }
    }

    /** 点了联想出来的词 */
    fun onPicked(ctx: Context, s: Suggestion) = learn(ctx, s.head, s.word, 2)

    /** 自己接着打出来的词 */
    fun onTyped(ctx: Context, previous: String, word: String) {
        if (previous.length !in 1..MAX_HEAD || word.length !in 1..MAX_HEAD) return
        if (!previous.all(::isHan) || !word.all(::isHan)) return
        // 单字接单字说明不了什么，只会记下一堆零碎
        if (previous.length + word.length < 3) return
        learn(ctx, previous, word, 1)
    }

    private fun learn(ctx: Context, head: String, word: String, by: Int) {
        if (!learns(ctx)) return
        val m = memory(ctx)
        synchronized(m) { if (!m.isHidden(word)) m.note(head, word, by) }
        dirty = true
    }

    @Volatile
    private var dirty = false

    /** 键盘收起时才写一次盘 */
    fun flush(ctx: Context) {
        if (!dirty) return
        dirty = false
        save(ctx)
    }

    fun hide(ctx: Context, word: String) = edit(ctx) { hide(word) }
    fun forget(ctx: Context, s: Suggestion) = edit(ctx) { forget(s.head, s.word) }
    fun unhide(ctx: Context, words: Collection<String>) = edit(ctx) { words.forEach(::unhide) }
    fun clearLearned(ctx: Context) = edit(ctx) { clearLearned() }
    fun hidden(ctx: Context): List<String> = memory(ctx).let { synchronized(it) { it.hiddenWords } }
    fun learnedCount(ctx: Context): Int = memory(ctx).let { synchronized(it) { it.learnedCount } }

    private fun edit(ctx: Context, block: NextWordMemory.() -> Unit) {
        val m = memory(ctx)
        synchronized(m) { m.block() }
        save(ctx)
    }
}
