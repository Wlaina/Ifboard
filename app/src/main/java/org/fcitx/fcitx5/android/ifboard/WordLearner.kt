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

object WordLearner {

    const val LEARN_FILE = "ifb_learn_en.txt"
    const val MANUAL_FILE = "ifb_completions.txt"
    const val BLOCK_FILE = "ifb_learn_block.txt"
    private const val MIN_SHOW = 2
    private const val MIN_PREFIX = 2
    private const val MIN_PREFIX_MANUAL = 4
    private const val MAX_WORDS = 3000

    const val MANUAL_HEADER =
        "# Ifboard 个人补全词条（安卓与电脑共用，随设置同步）\n" +
            "# 每行一条，打到前 4 个字母就会出现在候选里，例如邮箱地址。\n" +
            "# 也可以写「缩写 = 内容」（或用 Tab 隔开），打出缩写就提示内容，例如：\n" +
            "# mail = someone@example.com\n"

    const val BLOCK_HEADER =
        "# Ifboard 已屏蔽的自学习词（安卓与电脑共用，随设置同步）\n" +
            "# 每行一个词（不区分大小写），列入后不再补全，也不会再重新学习。\n"

    data class LearnedWord(
        val word: String,
        val count: Int,
        val fromLocal: Boolean,
        val fromSync: Boolean
    )

    private class Entry(var word: String, var count: Int, var last: Long)
    private class Manual(val trigger: String, val value: String, val alias: Boolean)

    private val local = HashMap<String, Entry>()        // 键：小写
    @Volatile private var remote: Map<String, Pair<String, Int>> = emptyMap()
    @Volatile private var manual: List<Manual> = emptyList()
    @Volatile private var blocked: Set<String> = emptySet()
    @Volatile private var loaded = false
    private var dir: File? = null
    private var manualStamp = 0L
    private var remoteStamp = 0L
    private var blockStamp = 0L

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

    private fun load(d: File) = synchronized(local) {
        local.clear()
        File(d, LEARN_FILE).takeIf { it.isFile }?.readLines()?.forEach { line ->
            val p = line.split('\t')
            if (p.size >= 2) {
                val w = p[0].trim()
                val c = p[1].trim().toIntOrNull() ?: return@forEach
                if (w.isNotEmpty()) local[w.lowercase()] = Entry(w, c, p.getOrNull(2)?.toLongOrNull() ?: 0L)
            }
        }
        reloadManual(d, force = true)
        reloadBlocked(d, force = true)
        reloadRemote(d, force = true)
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

    private fun reloadManual(d: File, force: Boolean) {
        val f = File(d, MANUAL_FILE)
        val stamp = if (f.isFile) f.lastModified() else 0L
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
            if (trig.isEmpty() || value.isEmpty()) null else Manual(trig.lowercase(), value, true)
        } else Manual(s.lowercase(), s, false)
    }.toList()

    /** 其他设备学到的词：Rime 同步快照里的 ifb_learn.userdb.txt（格式：编码 \t词\tc=次数 …） */
    private fun reloadRemote(d: File, force: Boolean) {
        val syncDir = File(d, "sync")
        val files = syncDir.listFiles()?.mapNotNull { sub ->
            File(sub, "ifb_learn.userdb.txt").takeIf { it.isFile }
        }.orEmpty()
        val stamp = files.sumOf { it.lastModified() xor it.length() }
        if (!force && stamp == remoteStamp) return
        remoteStamp = stamp
        val map = parseSyncSnapshots(files)
        remote = map
    }

    private fun parseSyncSnapshots(files: List<File>): HashMap<String, Pair<String, Int>> {
        val map = HashMap<String, Pair<String, Int>>()
        files.forEach { f ->
            runCatching {
                f.forEachLine { line ->
                    if (line.startsWith("#")) return@forEachLine
                    val p = line.split('\t')
                    if (p.size < 3) return@forEachLine
                    val word = p[1]
                    val c = Regex("c=(-?\\d+)").find(p[2])?.groupValues?.get(1)?.toIntOrNull() ?: return@forEachLine
                    if (c <= 0) return@forEachLine
                    val key = word.lowercase()
                    val prev = map[key]
                    if (prev == null || c > prev.second) map[key] = word to c
                }
            }
        }
        return map
    }

    /** 英文键盘上屏了一个词（空格 / 标点之前的那个词） */
    fun learn(word: String) {
        if (!learnable(word)) return
        if (word.lowercase() in blocked) return
        handler.post {
            if (!loaded) return@post
            dir?.let { reloadBlocked(it, false) }
            val added = synchronized(local) { learnLocked(word) }
            if (added) {
                handler.removeCallbacks(saveTask)
                handler.postDelayed(saveTask, 3000)
            }
        }
    }

    internal fun learnLocked(word: String): Boolean {
        if (!learnable(word)) return false
        val key = word.lowercase()
        if (key in blocked) return false
        val e = local[key]
        if (e == null) {
            local[key] = Entry(word, 1, System.currentTimeMillis())
        } else {
            e.count = (e.count + 1).coerceAtMost(9999)
            e.last = System.currentTimeMillis()
            // 用最近一次的写法（打成 Ifboard 后就一直显示 Ifboard）
            if (word != e.word && (word.any { it.isUpperCase() } || e.count <= 2)) e.word = word
        }
        if (local.size > MAX_WORDS) {
            local.entries.sortedBy { it.value.count * 1_000_000_000_000L + it.value.last / 1000 }
                .take(local.size - MAX_WORDS).forEach { local.remove(it.key) }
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
    fun isKnown(word: String): Boolean {
        val key = word.lowercase()
        if (manual.any { !it.alias && it.trigger == key }) return true
        if (key in blocked) return false
        val c = (synchronized(local) { local[key]?.count } ?: 0).coerceAtLeast(remote[key]?.second ?: 0)
        return c >= MIN_SHOW
    }

    private fun learnable(word: String): Boolean {
        if (word.length !in 3..32) return false
        if (!word[0].isLetter() || word[0].code > 0x7f) return false
        return word.all { (it.code < 0x80 && it.isLetterOrDigit()) || it == '\'' || it == '-' || it == '_' }
    }

    /** 前缀补全：个人词条在前，学到的词按次数排；不含正在打的这个词本身 */
    fun complete(prefix: String, limit: Int = 3, asyncReload: Boolean = true): List<String> {
        if (!loaded || prefix.length < MIN_PREFIX) return emptyList()
        val d = dir
        if (asyncReload && d != null) {
            handler.post {
                reloadManual(d, false)
                reloadBlocked(d, false)
                reloadRemote(d, false)
            }
        }
        val p = prefix.lowercase()
        val out = ArrayList<String>(limit)
        val seen = HashSet<String>()
        for (m in manual) {
            val hit = if (m.alias) m.trigger == p || (p.length >= 3 && m.trigger.startsWith(p))
            else p.length >= MIN_PREFIX_MANUAL && m.trigger.length > p.length && m.trigger.startsWith(p)
            if (hit && seen.add(m.value.lowercase())) out.add(m.value)
            if (out.size >= limit) return out
        }
        if (p.length < 3) return out
        val blockedNow = blocked
        val cands = HashMap<String, Pair<String, Int>>()
        synchronized(local) {
            local.forEach { (k, e) ->
                if (k !in blockedNow && k.length > p.length && k.startsWith(p)) cands[k] = e.word to e.count
            }
        }
        remote.forEach { (k, v) ->
            if (k !in blockedNow && k.length > p.length && k.startsWith(p)) {
                val prev = cands[k]
                if (prev == null) cands[k] = v
                else cands[k] = prev.first to maxOf(prev.second, v.second)
            }
        }
        cands.values.filter { it.second >= MIN_SHOW }.sortedByDescending { it.second }.forEach {
            if (out.size < limit && seen.add(it.first.lowercase())) out.add(it.first)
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
        f.parentFile?.mkdirs()
        val body = text.replace("\r\n", "\n").let { if (it.endsWith("\n")) it else "$it\n" }
        f.writeText(body)
        manual = parseManual(body)
        manualStamp = f.lastModified()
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
        }

        val keys = (localMap.keys + syncMap.keys).filter { it !in blockedSet }
        return keys.map { key ->
            val l = localMap[key]
            val s = syncMap[key]
            val count = maxOf(l?.second ?: 0, s?.second ?: 0)
            val word = when {
                l != null && s != null -> {
                    val lHasUpper = l.first.any { it.isUpperCase() }
                    val sHasUpper = s.first.any { it.isUpperCase() }
                    when {
                        lHasUpper && !sHasUpper -> l.first
                        sHasUpper && !lHasUpper -> s.first
                        l.second >= s.second -> l.first
                        else -> s.first
                    }
                }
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

        val mergedBlocked = HashSet(readBlocked(rimeDir))
        mergedBlocked.addAll(keys)
        writeBlocked(rimeDir, mergedBlocked)

        if (loaded && dir != null && sameDir(dir!!, rimeDir)) {
            val snapshot = synchronized(local) {
                keys.forEach { local.remove(it) }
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

    fun clearAllLearned(ctx: Context): Int = clearAllLearned(rimeDir(ctx))

    fun clearAllLearned(rimeDir: File): Int {
        val all = listLearned(rimeDir)
        if (all.isEmpty()) return 0
        blockAndDelete(rimeDir, all.map { it.word })
        if (loaded && dir != null && sameDir(dir!!, rimeDir)) {
            synchronized(local) { local.clear() }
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
