/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 英文键盘的自学习新词与个人补全词条。
 *
 *  · 英文键盘打出的词（词典里没有的也算，比如 Ifboard）记进 <Rime 用户目录>/ifb_learn_en.txt；
 *    打过两次以上，下次打出前几个字母就出现在候选里，也不再被自动纠错改掉。
 *  · Rime 的 ifb_learn.lua 会把这个文件并进它的用户库 ifb_learn.userdb，跟着词库同步到别的设备；
 *    反过来，别的设备学到的词随同步快照（sync/<设备>/ifb_learn.userdb.txt）回来，这里一起拿来补全。
 *  · 个人补全词条 ifb_completions.txt（和 Rime 共用，随设置同步）：每行一条，或「缩写<Tab>内容」。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import timber.log.Timber
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object WordLearner {

    const val LEARN_FILE = "ifb_learn_en.txt"
    const val MANUAL_FILE = "ifb_completions.txt"
    const val BLOCK_FILE = "ifb_learn_block.txt"
    private const val MIN_SHOW = 2
    private const val MIN_PREFIX = 2
    private const val MIN_PREFIX_MANUAL = 4
    private const val CASE_WEIGHT = 4
    private const val MAX_WORDS = 3000
    private const val TRIM_HYSTERESIS = 200
    private const val MAX_REMOTE_WORDS = 10_000
    private const val RELOAD_COOLDOWN_MS = 30_000L
    private val COUNT_REGEX = Regex("c=(-?\\d+)")

    const val MANUAL_HEADER =
        "# Ifboard 个人补全词条（安卓与电脑共用，随设置同步）\n" +
            "# 每行一条，打到前 4 个字母就会出现在候选里，例如邮箱地址。\n" +
            "# 也可以写「缩写 = 内容」（或用 Tab 隔开），打出缩写就提示内容，例如：\n" +
            "# mail = someone@example.com\n"

    const val BLOCK_HEADER =
        "# Ifboard 已屏蔽的词（安卓与电脑共用，随设置同步）\n" +
            "# 每行一个词（不区分大小写），列入后不再出现在候选里，也不会再重新学习。\n"

    /**
     * 用户把词表删空时写上的一行。没有它就分不清「故意清空」和「新装、还没有词」：
     * 前者要同步给别的设备，后者要从云端拿回来。电脑端 LearnLua.ClearedMark 与此一致。
     */
    const val CLEARED_MARK = "# （已清空）"

    /** 读改写补全词条和屏蔽表时都要拿着它：页面上的编辑和后台同步不能互相盖掉 */
    internal val fileLock = Any()

    data class LearnedWord(
        val word: String,
        val count: Int,
        val fromLocal: Boolean,
        val fromSync: Boolean
    )

    private class Entry(var word: String, var count: Int, var last: Long)
    private class Manual(val trigger: String, val value: String, val alias: Boolean)
    private class Cand(val key: String, val word: String, val count: Int)

    private val local = HashMap<String, Entry>()        // 键：小写
    @Volatile private var localCounts = ConcurrentHashMap<String, Int>()
    @Volatile private var prefixBuckets = ConcurrentHashMap<String, List<Cand>>()
    @Volatile private var remote: Map<String, Pair<String, Int>> = emptyMap()
    @Volatile private var manual: List<Manual> = emptyList()
    @Volatile private var blocked: Set<String> = emptySet()
    @Volatile private var loaded = false
    private var dir: File? = null
    private var manualStamp = 0L
    private var remoteStamp = 0L
    private var blockStamp = 0L
    @Volatile private var lastAsyncReloadMs = 0L
    private val asyncReloadPending = AtomicBoolean(false)

    private val thread by lazy { HandlerThread("ifb-learn").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }
    private val saveTask = Runnable { save() }

    fun rimeDir(ctx: Context) = File(ctx.getExternalFilesDir(null), "data/rime")

    fun prepare(ctx: Context) {
        if (loaded) return
        val d = rimeDir(ctx)
        handler.post {
            if (loaded) return@post
            dir = d
            runCatching { load(d) }.onFailure { Timber.w(it, "WordLearner load failed") }
            loaded = true
        }
    }

    private fun load(d: File) {
        // 磁盘读取与解析全部在锁外完成，避免阻塞其他线程
        val parsedLocal = HashMap<String, Entry>()
        File(d, LEARN_FILE).takeIf { it.isFile }?.readLines()?.forEach { line ->
            val p = line.split('\t')
            if (p.size >= 2) {
                val w = p[0].trim()
                val c = p[1].trim().toIntOrNull() ?: return@forEach
                if (w.isNotEmpty()) parsedLocal[w.lowercase()] = Entry(w, c, p.getOrNull(2)?.toLongOrNull() ?: 0L)
            }
        }
        reloadManual(d, force = true)
        reloadBlocked(d, force = true)
        reloadRemoteNoRebuild(d, force = true)
        synchronized(local) {
            local.clear()
            local.putAll(parsedLocal)
            rebuildAllIndexesLocked()
        }
        lastAsyncReloadMs = System.currentTimeMillis()
    }

    private fun rebuildAllIndexesLocked() {
        val counts = ConcurrentHashMap<String, Int>(local.size)
        local.forEach { (k, e) -> counts[k] = e.count }
        localCounts = counts
        rebuildPrefixBucketsLocked()
    }

    private fun rebuildPrefixBucketsLocked() {
        val merged = HashMap<String, Cand>(local.size + remote.size)
        local.forEach { (k, e) ->
            if (k.length >= 4) merged[k] = Cand(k, e.word, e.count)
        }
        remote.forEach { (k, v) ->
            if (k.length >= 4) merged[k] = mergeRemote(k, merged[k], v)
        }
        val grouped = HashMap<String, ArrayList<Cand>>()
        merged.values.forEach { cand ->
            if (cand.count >= MIN_SHOW) {
                grouped.getOrPut(cand.key.substring(0, 3)) { ArrayList() }.add(cand)
            }
        }
        val next = ConcurrentHashMap<String, List<Cand>>(grouped.size)
        grouped.forEach { (prefix, list) ->
            if (list.size > 1) list.sortByDescending { it.count }
            next[prefix] = list
        }
        prefixBuckets = next
    }

    private fun updateSingleBucketLocked(key: String) {
        if (key.length < 4) return
        val prefix = key.substring(0, 3)
        val merged = HashMap<String, Cand>()
        local.forEach { (k, e) ->
            if (k.length >= 4 && k.startsWith(prefix)) merged[k] = Cand(k, e.word, e.count)
        }
        remote.forEach { (k, v) ->
            if (k.length >= 4 && k.startsWith(prefix)) merged[k] = mergeRemote(k, merged[k], v)
        }
        val list = ArrayList<Cand>(merged.size)
        merged.values.forEach { if (it.count >= MIN_SHOW) list.add(it) }
        if (list.isEmpty()) {
            prefixBuckets.remove(prefix)
        } else {
            if (list.size > 1) list.sortByDescending { it.count }
            prefixBuckets[prefix] = list
        }
    }

    private fun mergeRemote(key: String, local: Cand?, remote: Pair<String, Int>): Cand =
        if (local == null) Cand(key, remote.first, remote.second)
        else Cand(key, preferredForm(mapOf(local.word to local.count, remote.first to remote.second)), maxOf(local.count, remote.second))

    /**
     * 同一个词的几种大小写里该显示哪一种。特意打出来的大写（Ifboard、iPhone）更能说明它本来的写法，
     * 随手打的小写再多也常常只是图快，所以大写的次数只要有小写的四分之一就用大写。
     */
    internal fun preferredForm(forms: Map<String, Int>): String {
        val (upper, lower) = forms.entries.partition { e -> e.key.any { it.isUpperCase() } }
        val u = upper.maxByOrNull { it.value }
        val l = lower.maxByOrNull { it.value }
        return when {
            u == null -> l!!.key
            l == null -> u.key
            u.value * CASE_WEIGHT >= l.value -> u.key
            else -> l.key
        }
    }

    internal fun parseBlocked(text: String): Set<String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { it.lowercase() }
        .toHashSet()

    private fun reloadBlocked(d: File, force: Boolean) {
        val f = File(d, BLOCK_FILE)
        val stamp = if (f.isFile) (f.lastModified() xor f.length()) else 0L
        if (!force && stamp == blockStamp) return
        blockStamp = stamp
        blocked = if (f.isFile) parseBlocked(runCatching { f.readText() }.getOrDefault("")) else emptySet()
    }

    // 混进文件长度：同一秒里改了两次时，只看修改时间会漏掉第二次
    private fun manualStampOf(f: File) = if (f.isFile) f.lastModified() xor f.length() else 0L

    /** 同步把词表换成新内容后马上重读，不等 30 秒一次的检查 */
    internal fun onSynced(file: File) {
        val d = dir ?: return
        if (!loaded || !sameDir(d, file.parentFile ?: return)) return
        handler.post {
            when (file.name) {
                MANUAL_FILE -> reloadManual(d, force = true)
                BLOCK_FILE -> reloadBlocked(d, force = true)
            }
        }
    }

    private fun reloadManual(d: File, force: Boolean) {
        val f = File(d, MANUAL_FILE)
        val stamp = manualStampOf(f)
        if (!force && stamp == manualStamp) return
        manualStamp = stamp
        manual = parseManual(if (f.isFile) f.readText() else "")
    }

    private fun parseManual(text: String): List<Manual> = text.lineSequence().mapNotNull { raw ->
        val s = raw.trim()
        if (s.isEmpty() || s.startsWith("#")) return@mapNotNull null
        // 「缩写<Tab>内容」或「缩写 = 内容」（手机上不好打 Tab）
        val tab = s.indexOf('\t').takeIf { it > 0 }
        val eq = if (tab == null) s.indexOf(" = ").takeIf { it > 0 } else null
        val cut = tab ?: eq
        if (cut != null) {
            val trig = s.substring(0, cut).trim()
            val value = s.substring(cut + (if (tab != null) 1 else 3)).trim()
            if (trig.isEmpty() || value.isEmpty()) null
            else Manual(trig.lowercase(), CompletionsStore.decodeValue(value), true)
        } else CompletionsStore.decodeValue(s).let { Manual(it.lowercase(), it, false) }
    }.toList()

    /** 其他设备学到的词：Rime 同步快照里的 ifb_learn.userdb.txt（格式：编码 \t词\tc=次数 …） */
    private fun reloadRemoteNoRebuild(d: File, force: Boolean): Boolean {
        val syncDir = File(d, "sync")
        val files = syncDir.listFiles()?.mapNotNull { sub ->
            File(sub, "ifb_learn.userdb.txt").takeIf { it.isFile }
        }.orEmpty()
        val stamp = files.sumOf { it.lastModified() xor it.length() }
        if (!force && stamp == remoteStamp) return false
        remoteStamp = stamp
        remote = parseSyncSnapshots(files)
        return true
    }

    private fun reloadRemote(d: File, force: Boolean) {
        if (reloadRemoteNoRebuild(d, force)) {
            synchronized(local) { rebuildPrefixBucketsLocked() }
        }
    }

    private fun parseSyncSnapshots(files: List<File>): HashMap<String, Pair<String, Int>> {
        val forms = HashMap<String, HashMap<String, Int>>()
        files.forEach { f ->
            runCatching {
                f.forEachLine { line ->
                    if (line.startsWith("#")) return@forEachLine
                    val p = line.split('\t')
                    if (p.size < 3) return@forEachLine
                    val word = p[1]
                    val c = COUNT_REGEX.find(p[2])?.groupValues?.get(1)?.toIntOrNull() ?: return@forEachLine
                    if (c <= 0) return@forEachLine
                    // 各设备的快照互相合并过，同一种写法取最大值，不能相加
                    forms.getOrPut(word.lowercase()) { HashMap(2) }.merge(word, c, ::maxOf)
                }
            }
        }
        val map = HashMap<String, Pair<String, Int>>(forms.size)
        forms.forEach { (key, f) -> map[key] = preferredForm(f) to f.values.sum() }
        if (map.size > MAX_REMOTE_WORDS) {
            val trimmed = HashMap<String, Pair<String, Int>>(MAX_REMOTE_WORDS)
            map.entries.sortedByDescending { it.value.second }.take(MAX_REMOTE_WORDS).forEach {
                trimmed[it.key] = it.value
            }
            return trimmed
        }
        return map
    }

    /**
     * 英文键盘上屏了一个词（空格 / 标点之前的那个词）。
     * @param sentenceStart 在句首：首字母大写多半是自动加的，不能当成这个词本来的写法
     */
    fun learn(word: String, sentenceStart: Boolean = false) {
        if (DictLearnManager.learningBlocked || !learnable(word)) return
        if (word.lowercase() in blocked) return
        handler.post {
            if (!loaded || DictLearnManager.learningBlocked) return@post
            val added = synchronized(local) { learnLocked(word, sentenceStart) }
            if (added) {
                handler.removeCallbacks(saveTask)
                handler.postDelayed(saveTask, 3000)
            }
        }
    }

    internal fun learnLocked(
        typed: String,
        sentenceStart: Boolean = false,
        locked: Boolean = DictLearnManager.locked
    ): Boolean {
        if (locked || !learnable(typed)) return false
        val key = typed.lowercase()
        if (key in blocked) return false
        val e = local[key]
        val autoCapped = sentenceStart && typed.drop(1).none { it.isUpperCase() }
        val word = if (autoCapped) e?.word ?: remote[key]?.first ?: key else typed
        val newCount: Int
        if (e == null) {
            newCount = 1
            local[key] = Entry(word, 1, System.currentTimeMillis())
        } else {
            e.count = (e.count + 1).coerceAtMost(9999)
            e.last = System.currentTimeMillis()
            // 用最近一次的写法（打成 Ifboard 后就一直显示 Ifboard）
            if (word != e.word && (word.any { it.isUpperCase() } || e.count <= 2)) e.word = word
            newCount = e.count
        }
        if (local.size > MAX_WORDS + TRIM_HYSTERESIS) {
            local.entries.sortedBy { it.value.count * 1_000_000_000_000L + it.value.last / 1000 }
                .take(local.size - MAX_WORDS).forEach { local.remove(it.key) }
            rebuildAllIndexesLocked()
        } else {
            localCounts[key] = newCount
            updateSingleBucketLocked(key)
        }
        return true
    }

    /** 输入框允许学习 / 补全吗：密码、网址、关掉了联想的输入框都不碰 */
    fun allowedFor(info: android.view.inputmethod.EditorInfo?): Boolean {
        val type = info?.inputType ?: return false
        if (type and android.text.InputType.TYPE_MASK_CLASS != android.text.InputType.TYPE_CLASS_TEXT) return false
        if (type and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0) return false
        return when (type and android.text.InputType.TYPE_MASK_VARIATION) {
            android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
            android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> false
            else -> true
        }
    }

    /** 自动纠错前问一句：这个词是不是用户自己常打的 */
    private val tokenRegex = Regex("[A-Za-z0-9][A-Za-z0-9'_@.+-]{2,63}$")

    /** 光标前这一串里有没有数字或符号：引擎不会为它组字，要靠 [completeToken] 来补全 */
    fun tokenBeforeCursor(before: CharSequence): String? =
        tokenRegex.find(before)?.value?.takeIf { t -> t.any { !it.isLetter() } }

    /** 已经上屏、含数字或符号的半个词（wang03、someone@ex）还能补全成什么 */
    fun completeToken(before: CharSequence): Pair<String, List<String>>? {
        val token = tokenBeforeCursor(before) ?: return null
        val words = complete(token)
        return if (words.isEmpty()) null else token to words
    }

    fun isKnown(word: String): Boolean {
        if (!loaded) return false
        val key = word.lowercase()
        if (manual.any { !it.alias && it.trigger == key }) return true
        if (key in blocked) return false
        val c = (localCounts[key] ?: 0).coerceAtLeast(remote[key]?.second ?: 0)
        return c >= MIN_SHOW
    }

    /** 仅判断是否为自动学习过的词（不含个人手动词条），用于候选已学习标记与删除恢复 */
    fun isLearnedWord(word: String): Boolean {
        if (!loaded) return false
        val key = word.lowercase()
        if (key in blocked) return false
        val c = (localCounts[key] ?: 0).coerceAtLeast(remote[key]?.second ?: 0)
        return c >= MIN_SHOW
    }

    /** 当前已学习词的次数（删除前记录，便于一键恢复还原原次数） */
    fun learnedCount(word: String): Int {
        if (!loaded) return 0
        val key = word.lowercase()
        return (localCounts[key] ?: 0).coerceAtLeast(remote[key]?.second ?: 0)
    }

    data class CompletionItem(val word: String, val isManual: Boolean)

    private fun learnable(word: String): Boolean {
        if (word.length !in 3..32) return false
        if (!word[0].isLetter() || word[0].code > 0x7f) return false
        return word.all { (it.code < 0x80 && it.isLetterOrDigit()) || it == '\'' || it == '-' || it == '_' }
    }

    /** 前缀补全：个人词条在前，学到的词按次数排；不含正在打的这个词本身 */
    fun complete(prefix: String, limit: Int = 3, asyncReload: Boolean = true): List<String> =
        completeDetailed(prefix, limit, asyncReload).map { it.word }

    /** 前缀补全（附带是否来自个人手动词条），便于给自学习词加标记及支持长按忘记/恢复 */
    fun completeDetailed(prefix: String, limit: Int = 3, asyncReload: Boolean = true): List<CompletionItem> {
        if (!loaded || prefix.length < MIN_PREFIX) return emptyList()
        val d = dir
        if (asyncReload && d != null) {
            val now = System.currentTimeMillis()
            if (now - lastAsyncReloadMs >= RELOAD_COOLDOWN_MS && asyncReloadPending.compareAndSet(false, true)) {
                handler.post {
                    try {
                        reloadManual(d, false)
                        reloadBlocked(d, false)
                        reloadRemote(d, false)
                        lastAsyncReloadMs = System.currentTimeMillis()
                    } finally {
                        asyncReloadPending.set(false)
                    }
                }
            }
        }
        val p = prefix.lowercase()
        val out = ArrayList<CompletionItem>(limit)
        val seen = HashSet<String>()
        for (m in manual) {
            val hit = if (m.alias) m.trigger == p || (p.length >= 3 && m.trigger.startsWith(p))
            else p.length >= MIN_PREFIX_MANUAL && m.trigger.length > p.length && m.trigger.startsWith(p)
            if (hit && seen.add(m.value.lowercase())) out.add(CompletionItem(m.value, isManual = true))
            if (out.size >= limit) return out
        }
        if (p.length < 3) return out
        val bucket = prefixBuckets[p.substring(0, 3)] ?: return out
        val blockedNow = blocked
        for (cand in bucket) {
            if (cand.key !in blockedNow && cand.key.length > p.length && cand.key.startsWith(p)) {
                if (seen.add(cand.word.lowercase())) {
                    out.add(CompletionItem(cand.word, isManual = false))
                    if (out.size >= limit) break
                }
            }
        }
        return out
    }

    private fun save() {
        val d = dir ?: return
        runCatching {
            val tmp = File(d, "$LEARN_FILE.tmp")
            val snapshot = synchronized(local) { local.values.map { Entry(it.word, it.count, it.last) } }
            tmp.writeText(buildString {
                snapshot.sortedByDescending { it.count }.forEach {
                    append(it.word).append('\t').append(it.count).append('\t').append(it.last).append('\n')
                }
            })
            if (!tmp.renameTo(File(d, LEARN_FILE))) {
                File(d, LEARN_FILE).writeText(tmp.readText()); tmp.delete()
            }
        }.onFailure { Timber.w(it, "WordLearner save failed") }
    }

    // ---------------------------------------------------------------- 个人补全词条文件

    fun manualFile(ctx: Context) = File(rimeDir(ctx), MANUAL_FILE)

    fun readManual(ctx: Context): String {
        val f = manualFile(ctx)
        return if (f.isFile) f.readText() else MANUAL_HEADER
    }

    fun writeManual(ctx: Context, text: String) {
        val f = manualFile(ctx)
        val body = text.replace("\r\n", "\n").let { if (it.endsWith("\n")) it else "$it\n" }
        SettingsSync.writeAtomically(f, body.toByteArray(Charsets.UTF_8), 0L)
        manual = parseManual(body)
        manualStamp = manualStampOf(f)
    }

    /**
     * 把从 [before] 到 [after] 的改动并进磁盘上现在的内容：页面开着时云端同步下来的词不会被盖掉。
     * 返回写好的全文。
     */
    fun applyManualEdit(ctx: Context, before: String, after: String): String = synchronized(fileLock) {
        var merged = CompletionsStore.merge(before, after, readManual(ctx))
        // 本来有词（或早就清空过）而现在一条不剩，才算用户清空；打开页面又返回不算
        if (parseManual(before).isNotEmpty() || CompletionsStore.isCleared(before)) {
            merged = CompletionsStore.withClearedMark(merged)
        }
        writeManual(ctx, merged)
        merged
    }

    fun ensureManualPlaceholder(rimeDir: File) {
        val f = File(rimeDir, MANUAL_FILE)
        if (!f.exists()) runCatching { rimeDir.mkdirs(); f.writeText(MANUAL_HEADER) }
    }

    // ---------------------------------------------------------------- 学到的词管理 & 共享屏蔽表

    fun blockFile(ctx: Context) = File(rimeDir(ctx), BLOCK_FILE)

    fun readBlocked(rimeDir: File): Set<String> {
        val f = File(rimeDir, BLOCK_FILE)
        return if (f.isFile) parseBlocked(runCatching { f.readText() }.getOrDefault("")) else emptySet()
    }

    fun writeBlocked(rimeDir: File, words: Set<String>) {
        rimeDir.mkdirs()
        val sorted = words.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSortedSet()
        val body = buildString {
            append(BLOCK_HEADER)
            sorted.forEach { append(it).append('\n') }
            // 这里只在用户改动时写：恢复了最后一个词也要让别的设备知道
            if (sorted.isEmpty()) append(CLEARED_MARK).append('\n')
        }
        val target = File(rimeDir, BLOCK_FILE)
        SettingsSync.writeAtomically(target, body.toByteArray(Charsets.UTF_8), 0L)
        if (dir == null || sameDir(dir!!, rimeDir)) {
            blocked = sorted
            blockStamp = target.lastModified() xor target.length()
        }
    }

    private fun sameDir(a: File, b: File): Boolean =
        runCatching { a.canonicalPath == b.canonicalPath }.getOrDefault(a.absolutePath == b.absolutePath)

    private fun readLocalEntriesFromDisk(rimeDir: File): HashMap<String, Entry> {
        val map = HashMap<String, Entry>()
        File(rimeDir, LEARN_FILE).takeIf { it.isFile }?.readLines()?.forEach { line ->
            val p = line.split('\t')
            if (p.size >= 2) {
                val w = p[0].trim()
                val c = p[1].trim().toIntOrNull() ?: return@forEach
                if (w.isNotEmpty() && c > 0) {
                    map[w.lowercase()] = Entry(w, c, p.getOrNull(2)?.toLongOrNull() ?: 0L)
                }
            }
        }
        return map
    }

    private fun writeLocalEntriesToDisk(rimeDir: File, entries: Collection<Entry>) {
        rimeDir.mkdirs()
        val body = buildString {
            entries.sortedByDescending { it.count }.forEach {
                append(it.word).append('\t').append(it.count).append('\t').append(it.last).append('\n')
            }
        }
        SettingsSync.writeAtomically(File(rimeDir, LEARN_FILE), body.toByteArray(Charsets.UTF_8), 0L)
    }

    fun listLearned(ctx: Context): List<LearnedWord> = listLearned(rimeDir(ctx))

    fun listLearned(rimeDir: File): List<LearnedWord> {
        val blockedSet = readBlocked(rimeDir)
        if (dir == null || sameDir(dir!!, rimeDir)) {
            blocked = blockedSet
            val f = File(rimeDir, BLOCK_FILE)
            blockStamp = if (f.isFile) (f.lastModified() xor f.length()) else 0L
        }

        val localMap: Map<String, Pair<String, Int>> = if (loaded && dir != null && sameDir(dir!!, rimeDir)) {
            synchronized(local) { local.mapValues { (_, e) -> e.word to e.count } }
        } else {
            readLocalEntriesFromDisk(rimeDir).mapValues { (_, e) -> e.word to e.count }
        }

        val syncFiles = File(rimeDir, "sync").listFiles()?.mapNotNull { sub ->
            File(sub, "ifb_learn.userdb.txt").takeIf { it.isFile }
        }.orEmpty()
        val syncMap = parseSyncSnapshots(syncFiles)
        if (loaded && dir != null && sameDir(dir!!, rimeDir)) {
            remote = syncMap
            remoteStamp = syncFiles.sumOf { it.lastModified() xor it.length() }
            synchronized(local) { rebuildPrefixBucketsLocked() }
        }

        val keys = (localMap.keys + syncMap.keys).filter { it !in blockedSet }
        return keys.map { key ->
            val l = localMap[key]
            val s = syncMap[key]
            val count = maxOf(l?.second ?: 0, s?.second ?: 0)
            val word = when {
                l != null && s != null -> preferredForm(mapOf(l.first to l.second, s.first to s.second))
                l != null -> l.first
                else -> s!!.first
            }
            LearnedWord(word = word, count = count, fromLocal = l != null, fromSync = s != null)
        }.sortedWith(compareByDescending<LearnedWord> { it.count }.thenBy { it.word.lowercase() })
    }

    fun deleteLearned(ctx: Context, word: String) = blockAndDelete(rimeDir(ctx), listOf(word))

    fun blockAndDelete(rimeDir: File, words: Collection<String>): Int {
        val keys = words.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (keys.isEmpty()) return 0

        synchronized(fileLock) { writeBlocked(rimeDir, readBlocked(rimeDir) + keys) }

        if (loaded && dir != null && sameDir(dir!!, rimeDir)) {
            val snapshot = synchronized(local) {
                keys.forEach { local.remove(it) }
                rebuildAllIndexesLocked()
                local.values.map { Entry(it.word, it.count, it.last) }
            }
            writeLocalEntriesToDisk(rimeDir, snapshot)
        } else {
            val disk = readLocalEntriesFromDisk(rimeDir)
            var changed = false
            keys.forEach { if (disk.remove(it) != null) changed = true }
            if (changed) writeLocalEntriesToDisk(rimeDir, disk.values)
        }
        return keys.size
    }

    /** 让忘记过的词重新可以出现、可以再学 */
    fun unblock(rimeDir: File, word: String): Boolean = synchronized(fileLock) {
        val now = readBlocked(rimeDir)
        val key = word.trim().lowercase()
        if (key !in now) return false
        writeBlocked(rimeDir, now - key)
        true
    }

    /** 恢复被删除的英文自学习词：移出屏蔽表并还原原学习次数 */
    fun restoreLearned(rimeDir: File, word: String, count: Int): Boolean {
        val clean = word.trim()
        if (clean.isEmpty()) return false
        unblock(rimeDir, clean)
        if (!learnable(clean)) return true
        val key = clean.lowercase()
        val targetCount = count.coerceIn(1, 9999)
        if (loaded && dir != null && sameDir(dir!!, rimeDir)) {
            val snapshot = synchronized(local) {
                val cur = local[key]
                val next = maxOf(cur?.count ?: 0, targetCount)
                local[key] = Entry(clean, next, System.currentTimeMillis())
                rebuildAllIndexesLocked()
                local.values.map { Entry(it.word, it.count, it.last) }
            }
            writeLocalEntriesToDisk(rimeDir, snapshot)
        } else {
            val disk = readLocalEntriesFromDisk(rimeDir)
            val cur = disk[key]
            disk[key] = Entry(clean, maxOf(cur?.count ?: 0, targetCount), System.currentTimeMillis())
            writeLocalEntriesToDisk(rimeDir, disk.values)
        }
        return true
    }

    fun clearAllLearned(ctx: Context): Int = clearAllLearned(rimeDir(ctx))

    fun clearAllLearned(rimeDir: File): Int {
        val all = listLearned(rimeDir)
        if (all.isEmpty()) return 0
        blockAndDelete(rimeDir, all.map { it.word })
        if (loaded && dir != null && sameDir(dir!!, rimeDir)) {
            synchronized(local) {
                local.clear()
                rebuildAllIndexesLocked()
            }
        }
        val learnFile = File(rimeDir, LEARN_FILE)
        if (learnFile.isFile) {
            SettingsSync.writeAtomically(learnFile, ByteArray(0), 0L)
        }
        return all.size
    }

    internal fun loadForTest(rimeDir: File) {
        dir = rimeDir
        manualStamp = 0L
        remoteStamp = 0L
        blockStamp = 0L
        load(rimeDir)
        loaded = true
    }
}
