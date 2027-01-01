/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 自动联想。一个词上屏后，猜下一个词。默认关，全在手机上算，不联网。
 */
package org.fcitx.fcitx5.android.ifboard.predict

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.ifboard.ChineseUserDict
import org.fcitx.fcitx5.android.input.status.PunctSwitch
import timber.log.Timber
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.launch

/** 出多少。只影响候选的个数和把握，不影响数据 */
enum class PredictAmount(val key: String, val title: String, val summary: String, internal val lowest: Char, val most: Int) {
    Few("few", "较少", "最多 3 个", 'a', 3),
    Normal("normal", "适中", "最多 5 个", 'b', 5),
    Many("many", "较多", "最多 8 个", 'c', 8)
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

/**
 * 用户打过的词（和「学到的词」同一份），按开头找：打了「神」，就知道后面常接「秘」「奇」。
 * 排好序的数组，比一堆小对象省内存。
 */
internal class TypedWords(words: Map<String, Float>) {
    private val keys = words.keys.sorted().toTypedArray()
    private val weights = FloatArray(keys.size) { words.getValue(keys[it]) }
    val size get() = keys.size

    operator fun get(word: String): Float = keys.binarySearch(word).let { if (it >= 0) weights[it] else 0f }

    /** [head] 开头的词，去掉 [head] 剩下的部分和分量 */
    inline fun after(head: String, action: (rest: String, weight: Float) -> Unit) {
        var i = keys.binarySearch(head).let { if (it >= 0) it + 1 else -it - 1 }
        while (i < keys.size && keys[i].startsWith(head)) {
            action(keys[i].substring(head.length), weights[i])
            i++
        }
    }

    companion object { val None = TypedWords(emptyMap()) }
}

/** 用户自己的部分：常接着选、常接着打的词，还有点了「不再显示」的词。一行一条 */
internal class NextWordMemory(lines: Sequence<String> = emptySequence()) {
    private class Item(var count: Int)

    /** 按最近用到的先后，最旧的先扔 */
    private val learned = LinkedHashMap<Pair<String, String>, Item>(64, 0.75f, true)
    private val hidden = LinkedHashSet<String>()

    /** 引擎上次导出词库之后又打的词：几次、最后一次是什么时候。导出过就以导出的为准 */
    private class Fresh(var count: Int, var at: Long)
    private val fresh = LinkedHashMap<String, Fresh>(64, 0.75f, true)

    init {
        for (l in lines) {
            val p = l.split('\t')
            if (p.size == 2 && p[0] == "-") hidden += p[1]
            else if (p.size == 4 && p[0] == "+") {
                val n = p[2].toIntOrNull(); val at = p[3].toLongOrNull()
                if (n != null && at != null) fresh[p[1]] = Fresh(n, at)
            }
            else if (p.size == 3) p[2].toIntOrNull()?.let { learned[p[0] to p[1]] = Item(it) }
        }
    }

    val hiddenWords get() = hidden.toList()
    val learnedCount get() = learned.size + fresh.size

    fun typed(word: String, now: Long) {
        fresh.getOrPut(word) { Fresh(0, now) }.let { it.count = (it.count + 1).coerceAtMost(99); it.at = now }
        while (fresh.size > MAX) fresh.remove(fresh.keys.first())
    }

    /** [head] 开头、刚打过的词 */
    fun freshAfter(head: String): List<Pair<String, Int>> =
        fresh.entries.filter { it.key.length > head.length && it.key.startsWith(head) }.map { it.key.substring(head.length) to it.value.count }

    /** 引擎在 [at] 导出过词库：那之前打的都已经在里面了，在「学到的词」里删掉的也就跟着没了 */
    fun dropFreshBefore(at: Long): Boolean = fresh.entries.removeAll { it.value.at <= at }

    fun note(head: String, word: String, by: Int) {
        learned.getOrPut(head to word) { Item(0) }.let { it.count = (it.count + by).coerceAtMost(99) }
        while (learned.size > MAX) learned.remove(learned.keys.first())
    }

    /** 至少接过两次才算数，常用的在前 */
    fun after(head: String): List<Pair<String, Int>> =
        learned.entries.filter { it.key.first == head && it.value.count >= 2 }.sortedByDescending { it.value.count }
            .map { it.key.second to it.value.count }

    fun knows(head: String, word: String) = (head to word) in learned.keys
    fun forget(head: String, word: String) { learned.remove(head to word) }
    fun hide(word: String) {
        hidden += word
        learned.keys.filter { it.second == word }.forEach { learned.remove(it) }
    }
    fun isHidden(word: String) = word in hidden
    fun unhide(word: String) { hidden.remove(word) }
    fun clearLearned() { learned.clear(); fresh.clear() }

    fun lines(): String = buildString {
        hidden.forEach { append("-\t").append(it).append('\n') }
        // 迭代不会改变先后顺序，只有 get / put 会
        learned.entries.forEach { append(it.key.first).append('\t').append(it.key.second).append('\t').append(it.value.count).append('\n') }
        fresh.entries.forEach { append("+\t").append(it.key).append('\t').append(it.value.count).append('\t').append(it.value.at).append('\n') }
    }

    companion object { const val MAX = 1000 }
}

object NextWords {
    const val PREF = "ifb_predict"
    const val PREF_AMOUNT = "ifb_predict_amount"
    const val PREF_LEARN = "ifb_predict_learn"
    private const val ASSET = "ifboard/predict.dat"
    internal const val MEMORY = "ifb_predict.txt"
    private const val MAX_HEAD = 4
    /** 太久没用的词不拿来猜；刚打过一次大约是 1 */
    private const val MIN_WEIGHT = 0.5f
    private const val MAX_REST = 4

    /**
     * @param hideKey 点「以后不再显示」时记下的词：半截的词要连前文一起记，不然会把别处的也藏了
     * @param punctuation 是否为语境标点候选：直接上屏，不写入学习词库
     */
    class Suggestion(
        val head: String,
        val word: String,
        val learned: Boolean,
        val hideKey: String = word,
        val punctuation: Boolean = false
    )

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

    @Volatile
    private var habits = TypedWords.None
    /** 读的是哪一次导出的词库 */
    private var habitsAt = 0L
    private var habitsCheckedAt = 0L

    /** 引擎导出过新的词库（同步、删了词）就重新读，每分钟最多看一次。在 [io] 里跑 */
    private fun loadHabits(ctx: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (habitsCheckedAt != 0L && now - habitsCheckedAt < 60_000L) return
        habitsCheckedAt = now
        if (!learns(ctx)) { habits = TypedWords.None; habitsAt = 0L; return }
        val dir = ChineseUserDict.ownDir(ctx) ?: return
        val at = dir.listFiles { f -> f.name.endsWith(".userdb.txt") }.orEmpty().maxOfOrNull { it.lastModified() } ?: return
        if (at == habitsAt) return
        habits = TypedWords(ChineseUserDict.habits(dir))
        habitsAt = at
        val m = memory(ctx)
        // 导出要花几秒，这几秒里打的词可能没赶上，多留一会儿
        if (synchronized(m) { m.dropFreshBefore(at - 30_000L) }) dirty = true
    }

    /** 设置里改了「跟着我的习惯」，马上重读 */
    fun reloadHabits(ctx: Context) {
        val app = ctx.applicationContext
        // 开关的新值要等这次点按处理完才存好
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            io.execute { habitsCheckedAt = 0L; habitsAt = 0L; runCatching { if (enabled(app)) loadHabits(app) } }
        }
    }

    /** 刚打开联想：先请引擎把打过的词导出来，不然要等下次同步才认得 */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        org.fcitx.fcitx5.android.FcitxApplication.getInstance().coroutineScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (learns(app) && runCatching { ChineseUserDict.stale(app) }.getOrDefault(false)) org.fcitx.fcitx5.android.ifboard.IfboardSync.rimeSync()
            io.execute { habitsCheckedAt = 0L }
            prepare(app)
        }
    }

    /** 打开着才读进内存（自带的约 1.4 MB，加上打过的词），在后台读 */
    fun prepare(ctx: Context) {
        if (loading || !enabled(ctx)) return
        if (table != null) {
            val app = ctx.applicationContext
            io.execute { runCatching { loadHabits(app) } }
            return
        }
        loading = true
        val app = ctx.applicationContext
        io.execute {
            runCatching {
                memory(app)
                table = NextWordTable(app.assets.open(ASSET).use { it.readBytes() })
            }.onFailure { Timber.w(it, "predict data not loaded") }
            // 手机刚开机还没解锁时读不到，不影响自带的那份
            runCatching { loadHabits(app) }.onFailure { Timber.w(it, "typed words not loaded") }
            loading = false
        }
    }

    /** 关掉联想，或内存紧张时放掉 */
    fun release() {
        table = null
        io.execute { habits = TypedWords.None; habitsAt = 0L; habitsCheckedAt = 0L }
    }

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

    /** 先出用户自己的：打过的词里 [heads] 开头的，和常接着打的；不够再用自带的数据补，并按中文语境混入标点候选 */
    internal fun rank(
        table: NextWordTable,
        memory: NextWordMemory,
        heads: List<String>,
        amount: PredictAmount,
        habits: TypedWords = TypedWords.None,
        before: String = heads.firstOrNull().orEmpty(),
        committed: String = heads.lastOrNull().orEmpty(),
        englishPunct: Boolean = false
    ): List<Suggestion> {
        val out = LinkedHashMap<String, Suggestion>()
        fun add(head: String, word: String, learned: Boolean, part: Boolean = word.length == 1) {
            if (out.size >= amount.most || word in out || memory.isHidden(word) || memory.isHidden(head + word)) return
            out[word] = Suggestion(head, word, learned, if (part) head + word else word)
        }
        for (h in heads) {
            // 同一个前文里，打得多的在前；「秘」已经有了就不再出「秘的」，点了「秘」自然会接着猜
            val mine = HashMap<String, Float>()
            habits.after(h) { rest, w -> if (rest.length <= MAX_REST) mine[rest] = w }
            for ((rest, n) in memory.freshAfter(h)) {
                if (rest.length <= MAX_REST && (rest in mine || n >= 2)) mine.merge(rest, n.toFloat(), Float::plus)
            }
            mine.values.removeAll { it < MIN_WEIGHT }
            val typed = mine.keys.toSet()
            val pairs = memory.after(h).toMap()
            for ((w, n) in pairs) mine.merge(w, n.toFloat(), Float::plus)
            val shown = ArrayList<String>()
            for ((w, _) in mine.entries.sortedWith(compareByDescending<Map.Entry<String, Float>> { it.value }.thenBy { it.key })) {
                if (w !in pairs && shown.any { w.startsWith(it) }) continue
                shown += w
                // 打过的词里也有的，光忘掉接法还会出来，菜单里就不给「忘掉」
                add(h, w, learned = w in pairs && w !in typed, part = w !in pairs || w.length == 1)
            }
        }
        for (h in heads) {
            val found = table.find(h)
            if (found.isEmpty()) continue
            found.forEach { (w, level) -> if (level <= amount.lowest) add(h, w, false) }
            // 最长的前文最准，查到就不再往短的找
            break
        }
        val words = out.values.toList()
        val maxPunct = if (amount == PredictAmount.Few) 1 else 2
        val rawPuncts = PunctPredict.suggest(before, committed)
            .filter { it.level <= amount.lowest && !memory.isHidden(it.chinese) && !memory.isHidden(it.english) }
        val seenPunct = HashSet<String>()
        val puncts = ArrayList<Suggestion>(maxPunct)
        var strongPrimary = false
        for (c in rawPuncts) {
            val text = c.display(englishPunct)
            if (text in out || !seenPunct.add(text)) continue
            if (puncts.isEmpty()) strongPrimary = c.strong
            puncts += Suggestion("", text, learned = false, hideKey = text, punctuation = true)
            if (puncts.size >= maxPunct) break
        }
        return mergePunctuation(words, puncts, strongPrimary, amount.most)
    }

    private fun mergePunctuation(
        words: List<Suggestion>,
        puncts: List<Suggestion>,
        strongPrimary: Boolean,
        most: Int
    ): List<Suggestion> {
        if (puncts.isEmpty() || most <= 0) return words.take(most)
        if (words.isEmpty()) return puncts.take(most)
        val anchor = minOf(words.size, if (strongPrimary) 2 else 3)
        val out = ArrayList<Suggestion>(most)
        for (i in 0 until anchor) out += words[i]
        if (out.size < most) out += puncts.first()
        for (i in anchor until words.size) {
            if (out.size >= most) break
            out += words[i]
        }
        for (i in 1 until puncts.size) {
            if (out.size >= most) break
            out += puncts[i]
        }
        return out
    }

    fun suggest(
        ctx: Context,
        before: String,
        committed: String,
        englishPunct: Boolean = PunctSwitch.english
    ): List<Suggestion> {
        val t = table ?: return emptyList<Suggestion>().also { prepare(ctx) }
        val m = memory(ctx)
        return synchronized(m) {
            rank(
                t, m, heads(before, committed), amount(ctx),
                if (learns(ctx)) habits else TypedWords.None,
                before, committed, englishPunct
            )
        }
    }

    /** 点了联想出来的词；标点候选不写入学习词库 */
    fun onPicked(ctx: Context, s: Suggestion) {
        if (!learns(ctx)) return
        val m = memory(ctx)
        if (synchronized(m) { recordPicked(m, s) }) dirty = true
    }

    internal fun recordPicked(memory: NextWordMemory, s: Suggestion): Boolean {
        if (s.punctuation || s.head.isEmpty() || s.word.isEmpty() || !s.head.all(::isHan) || !s.word.all(::isHan)) {
            return false
        }
        if (memory.isHidden(s.word)) return false
        memory.note(s.head, s.word, 2)
        return true
    }

    /** 打出来一个词。引擎自己也会记，但要等下次导出才读得到，这里先记着 */
    fun onWord(ctx: Context, word: String) {
        if (word.length !in 2..MAX_HEAD + 2 || !word.all(::isHan) || !learns(ctx)) return
        val m = memory(ctx)
        synchronized(m) { m.typed(word, System.currentTimeMillis()) }
        dirty = true
    }

    /** 自己接着打出来的词 */
    fun onTyped(ctx: Context, previous: String, word: String) {
        if (previous.length !in 1..MAX_HEAD || word.length !in 1..MAX_HEAD) return
        if (!previous.all(::isHan) || !word.all(::isHan)) return
        // 单字接单字说明不了什么，只会记下一堆零碎
        if (previous.length + word.length < 3) return
        learn(ctx, previous, word, 1)
    }

    private fun learn(ctx: Context, head: String, word: String, by: Int) {
        if (!learns(ctx) || head.isEmpty() || word.isEmpty() || !head.all(::isHan) || !word.all(::isHan)) return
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

    fun hide(ctx: Context, s: Suggestion) = edit(ctx) { forget(s.head, s.word); hide(s.hideKey) }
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
