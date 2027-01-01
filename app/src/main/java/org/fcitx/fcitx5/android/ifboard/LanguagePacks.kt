/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 小语种词典按需下载、SHA-256 校验、本地清洗、后台按需加载与忽略变音前缀补全。
 *
 * 词频来源：hermitdave/FrequencyWords (2018 各语言 50k，基于 OpenSubtitles 2018)，
 * 内容采用 CC-BY-SA-4.0 许可，详见 ifboard/data/NOTICE.frequencywords。
 * 不随包内置任何小语种词典，未下载词典也能正常打字，下载后提供联想补全（拉丁语种亦支持滑行）。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.input.keyboard.KeyboardCatalog
import org.fcitx.fcitx5.android.input.keyboard.KeyboardScript
import timber.log.Timber
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object LanguagePacks {

    const val SOURCE_NOTICE = "词频来源：hermitdave/FrequencyWords（OpenSubtitles 2018，CC-BY-SA-4.0）"
    const val COMMIT = "525f9b560de45753a5ea01069454e72e9aa541c6"

    data class Pack(
        /** FrequencyWords 2018 目录名，与 KeyboardLanguage.dictCode 一致 */
        val dictCode: String,
        val size: Long,
        val sha256: String,
        val script: KeyboardScript
    ) {
        val fileName: String get() = "${dictCode}_50k.txt"
        val primaryUrl: String
            get() = "https://raw.githubusercontent.com/hermitdave/FrequencyWords/$COMMIT/content/2018/$dictCode/$fileName"
        val fallbackUrl: String
            get() = "https://cdn.jsdelivr.net/gh/hermitdave/FrequencyWords@$COMMIT/content/2018/$dictCode/$fileName"
        val urls: List<String> get() = listOf(primaryUrl, fallbackUrl)
    }

    /** 27 个非英语语言 2018 50k 词频清单（均已实测下载并钉死 commit、大小与 SHA-256） */
    val PACKS: Map<String, Pack> = listOf(
        Pack("hu", 698_652L, "b765780a1277c3b1e326205c972b1ea1631732ec54ab489d13d21618ceab4fec", KeyboardScript.Latin),
        Pack("de", 662_497L, "d9e50546fd7e8b6fe6542a2b33c51d1331092b2a3916ec09f80d97856068705b", KeyboardScript.Latin),
        Pack("fr", 653_452L, "f81f7c570b6433764da99aa30f4dfb08d81c5926301377b709af23a13b1f9596", KeyboardScript.Latin),
        Pack("es", 658_626L, "dcff3ad4316192f4dc4ff7d26e637c6ff314ef1ca0f3f720c5649018a71056c0", KeyboardScript.Latin),
        Pack("pt", 652_361L, "f97704382f97273ff59488b1885e7ac90d20f81fd92e5fbad3e3ce43633f495c", KeyboardScript.Latin),
        Pack("it", 653_205L, "bb96cdcb56d28342c1e909db6b2525448b7767136b7e86a2ccc649a1be66fc19", KeyboardScript.Latin),
        Pack("nl", 650_762L, "099bd0c27b514d54284360ad9ce2b4ef7b6903b22e848b67ab10f6aa2adb4baa", KeyboardScript.Latin),
        Pack("pl", 676_499L, "50bf8d30d1ed4f5cedceb3e40e74d793ec6bec0f16d9f3dd0a2c9e313402e10f", KeyboardScript.Latin),
        Pack("cs", 656_472L, "1fb0576ef07cf5a543789d394cde1168573fc9e7adf427fd143249fd5547458d", KeyboardScript.Latin),
        Pack("sk", 619_553L, "10eddbcd086ff26a814a140e1d5b20a1ba0ee8b0870be1a9a09268ba7aeaa094", KeyboardScript.Latin),
        Pack("ro", 654_282L, "af4d7d1fc980ee7f988a5114dd34478dd5c7abd1e66a45c25a5da330f06faba5", KeyboardScript.Latin),
        Pack("sv", 623_913L, "566d0614a54f3c243bca4097c9bb824d46275abff31582157e73c166b7089500", KeyboardScript.Latin),
        Pack("no", 601_916L, "d5808d8ec04603b765c09c06a03f0273ccf36bb35a3902287e56b7e7d872ca92", KeyboardScript.Latin),
        Pack("da", 616_396L, "6a83e4deb5e38d873b1ccfb4be4fb25903878c07c8522af708027ac8b540c6b1", KeyboardScript.Latin),
        Pack("fi", 691_168L, "8bc1d43dd54ea0c4432b1f6ae497759a332e984224819cf8a4f2337681c803b4", KeyboardScript.Latin),
        Pack("tr", 711_935L, "480192844e7fdfe9591bbf0b9cfbb96ed5751cfbba7024fd45d8cb7508e07d5c", KeyboardScript.Latin),
        Pack("ru", 998_861L, "6095f507cc167488ec66ada5a85ac50433503a08ad24a07c6eabdf54352c4e7f", KeyboardScript.Cyrillic),
        Pack("uk", 887_259L, "881686fe66a168b79f6a9ee2f6cbbf944cfb12bfb7040913ef535cb29bd86ec9", KeyboardScript.Cyrillic),
        Pack("bg", 1_004_107L, "b0faf13173216e0006ba548d57a621ae1df0fb3e888738df1b9ec09d210903c9", KeyboardScript.Cyrillic),
        Pack("el", 1_018_575L, "7ec8f6de52c38f36a04add5d1613b116aed576e10c5e3b40d0001e8572de978c", KeyboardScript.Greek),
        Pack("hr", 630_560L, "725f57e0bd122f46d8e358c3542a4e1d126e468075c5e4d6644fd0d21c47bbc3", KeyboardScript.Latin),
        Pack("sl", 619_289L, "00d9dc7a50726e99ab4d5bb50ce8087ce709a1416afad65a9dec0821c03ba442", KeyboardScript.Latin),
        Pack("et", 622_378L, "ede602b6d0569606692e91bdf8fd5fe66cf281547d21640d92b2ed2ef73c4270", KeyboardScript.Latin),
        Pack("lv", 584_732L, "22ed7023c0d49d1a79a1ff81ccaec8aeca224cb75f49b43bfb8f89b162f93ad0", KeyboardScript.Latin),
        Pack("lt", 610_944L, "e953d15442ceb0a2eefd2910ca1e01e1bbf5cb261dc8ac905c918c8ae3edfe31", KeyboardScript.Latin),
        Pack("id", 588_873L, "f2eea0da9735b7040efbfa813f5f875ec931de5a0ec70a6f28213ea60a87bb38", KeyboardScript.Latin),
        Pack("vi", 487_058L, "3f5b112e4324136c2ba82d3151038607e3dd1dfa0911c226929d7544cc11adf3", KeyboardScript.Latin)
    ).associateBy { it.dictCode }

    sealed class State {
        data object Idle : State()
        data object Deleting : State()
        data class Downloading(val done: Long, val total: Long) : State()
        data class Failed(val message: String) : State()
    }

    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = _states

    private val jobs = ConcurrentHashMap<String, Job>()

    fun stateOf(dictCode: String): State = _states.value[dictCode] ?: State.Idle

    fun busy(dictCode: String): Boolean = jobs[dictCode]?.isActive == true

    private fun setState(dictCode: String, s: State) {
        _states.update { cur -> if (s is State.Idle) cur - dictCode else cur + (dictCode to s) }
    }

    fun dir(ctx: Context): File = File(ctx.getExternalFilesDir(null), "data/lang_dicts")

    fun dictFile(ctx: Context, dictCode: String): File = File(dir(ctx), "$dictCode.tsv")

    fun installed(ctx: Context, dictCode: String): Boolean = dictFile(ctx, dictCode).length() > 0

    fun installedSize(ctx: Context, dictCode: String): Long =
        dictFile(ctx, dictCode).takeIf { it.isFile }?.length() ?: 0L

    fun formatSize(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> "${(bytes + 512) / 1024} KB"
        else -> "$bytes B"
    }

    fun download(ctx: Context, dictCode: String, onDone: (() -> Unit)? = null) {
        val pack = PACKS[dictCode] ?: return
        if (busy(dictCode) || stateOf(dictCode) is State.Deleting) return
        val app = ctx.applicationContext
        setState(dictCode, State.Downloading(0L, pack.size))
        val job = FcitxApplication.getInstance().coroutineScope.launch {
            try {
                withContext(Dispatchers.IO) { downloadAndClean(app, pack) }
                setState(dictCode, State.Idle)
                withContext(Dispatchers.Main) {
                    onDone?.invoke()
                }
            } catch (e: CancellationException) {
                setState(dictCode, State.Idle)
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "language pack $dictCode download failed")
                setState(dictCode, State.Failed(e.message ?: e.javaClass.simpleName))
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, "词典下载失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                jobs.remove(dictCode)
            }
        }
        jobs[dictCode] = job
    }

    fun cancel(dictCode: String) {
        jobs.remove(dictCode)?.cancel()
        setState(dictCode, State.Idle)
    }

    fun delete(ctx: Context, dictCode: String) {
        val app = ctx.applicationContext
        val old = jobs.remove(dictCode)
        old?.cancel()
        release(dictCode)
        setState(dictCode, State.Deleting)
        FcitxApplication.getInstance().coroutineScope.launch {
            withContext(Dispatchers.IO) {
                // 等正在下载的停手，不然它收尾时会把刚删掉的词典又写回来
                old?.join()
                dictFile(app, dictCode).delete()
            }
            setState(dictCode, State.Idle)
        }
    }

    private suspend fun downloadAndClean(ctx: Context, pack: Pack) = withContext(Dispatchers.IO) {
        val tmpRaw = File(ctx.cacheDir, "lang_${pack.dictCode}.raw")
        val targetDir = dir(ctx).apply { mkdirs() }
        val tmpClean = File(targetDir, "${pack.dictCode}.tsv.part")
        val target = dictFile(ctx, pack.dictCode)
        try {
            var last: Throwable? = null
            var ok = false
            for (url in pack.urls) {
                try {
                    val req = Request.Builder().url(url).build()
                    val hash = IfboardSync.executeFriendly(IfboardHttp.download, req).use { resp ->
                        if (!resp.isSuccessful) error("服务器返回 ${resp.code}")
                        val body = resp.body ?: error("没有内容")
                        // 原始文件和整理后的词表会同时存在
                        IfboardHttp.requireSpace(targetDir, pack.size * 2)
                        tmpRaw.outputStream().use { out ->
                            JapaneseDict.copyHashed(body.byteStream(), out) { done ->
                                ensureActive()
                                setState(pack.dictCode, State.Downloading(done, pack.size))
                            }
                        }
                    }
                    if (tmpRaw.length() != pack.size) error("文件大小不符，请重试")
                    if (hash != pack.sha256) error("文件校验失败，请重试")
                    ok = true
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Timber.w(e, "language pack ${pack.dictCode} source failed: $url")
                    last = last ?: e
                }
            }
            if (!ok) throw last ?: IllegalStateException("所有下载源均不可用")
            tmpRaw.inputStream().use { input ->
                tmpClean.outputStream().use { out ->
                    cleanFrequencyStream(pack.dictCode, pack.script, input, out)
                }
            }
            if (target.exists()) target.delete()
            if (!tmpClean.renameTo(target)) error("无法保存词典")
            // 清除旧内存缓存以便下次加载新词典
            release(pack.dictCode)
        } finally {
            tmpRaw.delete()
            tmpClean.delete()
        }
    }

    // ---------------------------------------------------------------- 本地清洗与变音折叠

    /**
     * 折叠变音符并转小写（用于忽略变音前缀匹配，例如打 szo 能命中 szó、打 uber 能命中 über）。
     * 先处理 NFD 不会拆开的特殊拉丁字符（ł ø đ ð ß ı œ æ þ ĳ），再做 NFD 并移除组合音标。
     */
    fun foldDiacritics(text: String): String {
        if (text.isEmpty()) return ""
        val pre = StringBuilder(text.length)
        for (c in text) {
            when (c) {
                'ł', 'Ł' -> pre.append('l')
                'ø', 'Ø' -> pre.append('o')
                'đ', 'Đ', 'ð', 'Ð' -> pre.append('d')
                'ß', 'ẞ' -> pre.append("ss")
                'ı', 'İ' -> pre.append('i')
                'œ', 'Œ' -> pre.append("oe")
                'æ', 'Æ' -> pre.append("ae")
                'þ', 'Þ' -> pre.append("th")
                'ĳ', 'Ĳ' -> pre.append("ij")
                'ё', 'Ё' -> pre.append('е')
                'ѝ', 'Ѝ' -> pre.append('и')
                else -> pre.append(c)
            }
        }
        val nfd = Normalizer.normalize(pre.toString(), Normalizer.Form.NFD)
        val out = StringBuilder(nfd.length)
        for (c in nfd) {
            val type = Character.getType(c)
            if (type != Character.NON_SPACING_MARK.toInt() &&
                type != Character.COMBINING_SPACING_MARK.toInt()
            ) {
                out.append(c.lowercaseChar())
            }
        }
        return out.toString()
    }

    /** 仅保留折叠后的纯 ASCII 小写字母 a..z（供拉丁语种滑行输入复用 26 键解码器） */
    fun foldAsciiCode(word: String): String {
        val folded = foldDiacritics(word)
        val sb = StringBuilder(folded.length)
        for (c in folded) {
            if (c in 'a'..'z') sb.append(c)
        }
        return sb.toString()
    }

    /** 判断字符是否属于指定脚本的合法字母 */
    internal fun isScriptLetter(c: Char, script: KeyboardScript): Boolean {
        if (!c.isLetter()) return false
        val block = Character.UnicodeBlock.of(c) ?: return false
        return when (script) {
            KeyboardScript.Latin -> block == Character.UnicodeBlock.BASIC_LATIN ||
                block == Character.UnicodeBlock.LATIN_1_SUPPLEMENT ||
                block == Character.UnicodeBlock.LATIN_EXTENDED_A ||
                block == Character.UnicodeBlock.LATIN_EXTENDED_B ||
                block == Character.UnicodeBlock.LATIN_EXTENDED_ADDITIONAL
            KeyboardScript.Cyrillic -> block == Character.UnicodeBlock.CYRILLIC ||
                block == Character.UnicodeBlock.CYRILLIC_SUPPLEMENTARY
            KeyboardScript.Greek -> block == Character.UnicodeBlock.GREEK ||
                block == Character.UnicodeBlock.GREEK_EXTENDED
        }
    }

    /** 校验单个候选词是否干净：只含目标脚本字母及词内撇号/连字符，不能全重复或过短过长 */
    internal fun isCleanWord(word: String, script: KeyboardScript): Boolean {
        if (word.length !in 2..32) return false
        if (!isScriptLetter(word[0], script) || !isScriptLetter(word.last(), script)) return false
        var letterCount = 0
        var prevSep = false
        for (c in word) {
            if (isScriptLetter(c, script)) {
                letterCount++
                prevSep = false
            } else if ((c == '\'' || c == '-') && !prevSep) {
                prevSep = true
            } else {
                return false
            }
        }
        if (letterCount < 2) return false
        // 过滤明显灌水词（如 aaaa / hahaha 中同字母连续 ≥ 4 次）
        var run = 1
        for (i in 1 until word.length) {
            if (word[i] == word[i - 1]) {
                if (++run >= 4) return false
            } else {
                run = 1
            }
        }
        return true
    }

    /**
     * 清洗 FrequencyWords 的 `{word} {count}` 原始流，输出干净的 `{word}\t{count}` TSV：
     * - 只保留目标语言脚本的合法词
     * - 去掉频次过低的噪声词（< minFreq，兼顾大小语料差异）
     * - 相同小写形式合并频次，最多保留 45,000 条高价值词
     */
    internal fun cleanFrequencyStream(
        dictCode: String,
        script: KeyboardScript,
        input: InputStream,
        output: OutputStream,
        maxWords: Int = 45_000
    ): Int {
        val raw = ArrayList<Pair<String, Long>>(32_000)
        BufferedReader(InputStreamReader(input, Charsets.UTF_8), 64 * 1024).use { r ->
            while (true) {
                val line = r.readLine() ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val sep = trimmed.lastIndexOf(' ').takeIf { it > 0 }
                    ?: trimmed.lastIndexOf('\t').takeIf { it > 0 }
                    ?: continue
                val word = trimmed.substring(0, sep).trim()
                val freq = trimmed.substring(sep + 1).trim().toLongOrNull() ?: continue
                if (freq <= 0L || !isCleanWord(word, script)) continue
                raw.add(word to freq)
            }
        }
        if (raw.isEmpty()) return 0
        // 频次下限：大语料（top > 100 万）过滤 < 5 的极低频脏词，小语料（如 uk/lv）保留 ≥ 2
        val topFreq = raw.maxOf { it.second }
        val minFreq = when {
            topFreq >= 1_000_000L -> 5L
            topFreq >= 200_000L -> 3L
            else -> 2L
        }
        val merged = LinkedHashMap<String, Pair<String, Long>>(raw.size)
        for ((w, f) in raw) {
            if (f < minFreq) continue
            val key = w.lowercase(Locale.ROOT)
            val prev = merged[key]
            if (prev == null) {
                merged[key] = w to f
            } else {
                val keepWord = if (f > prev.second) w else prev.first
                merged[key] = keepWord to (prev.second + f)
            }
        }
        val sorted = merged.values.sortedByDescending { it.second }.take(maxWords)
        val writer = output.bufferedWriter(Charsets.UTF_8)
        for ((w, f) in sorted) {
            writer.write(w)
            writer.write('\t'.code)
            writer.write(f.toString())
            writer.write('\n'.code)
        }
        writer.flush()
        Timber.d("LanguagePacks cleaned $dictCode: ${raw.size} -> ${sorted.size} words")
        return sorted.size
    }

    // ---------------------------------------------------------------- 按需词典加载与前缀补全

    internal data class DictEntry(
        val folded: String,
        val word: String,
        val freq: Long
    )

    internal class LoadedDict(
        val dictCode: String,
        /** 按折叠后前 2 个字符分桶，桶内按 freq 降序 */
        val buckets2: Map<String, List<DictEntry>>,
        /** 单字母前缀高频词（前 1 个字符 -> top 20） */
        val buckets1: Map<Char, List<DictEntry>>
    ) {
        /** 按折叠后小写查找最高频词条（按需构建） */
        val byFolded: Map<String, DictEntry> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            val map = HashMap<String, DictEntry>(4096)
            for (list in buckets1.values) {
                for (e in list) {
                    if (e.folded.length == 1) {
                        val old = map[e.folded]
                        if (old == null || e.freq > old.freq) map[e.folded] = e
                    }
                }
            }
            for (list in buckets2.values) {
                for (e in list) {
                    val old = map[e.folded]
                    if (old == null || e.freq > old.freq) map[e.folded] = e
                }
            }
            map
        }

        /** 按保留变音的小写形式查找词频（区分 esta 与 está 等合法同折叠词） */
        val exactLowerFreq: Map<String, Long> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            val map = HashMap<String, Long>(4096)
            for (list in buckets1.values) {
                for (e in list) {
                    if (e.folded.length == 1) {
                        val k = e.word.lowercase(Locale.ROOT)
                        val old = map[k]
                        if (old == null || e.freq > old) map[k] = e.freq
                    }
                }
            }
            for (list in buckets2.values) {
                for (e in list) {
                    val k = e.word.lowercase(Locale.ROOT)
                    val old = map[k]
                    if (old == null || e.freq > old) map[k] = e.freq
                }
            }
            map
        }

        fun exactFreq(word: String, locale: Locale = Locale.ROOT): Long =
            exactLowerFreq[word.lowercase(locale)] ?: exactLowerFreq[word.lowercase(Locale.ROOT)] ?: 0L

        fun bestFolded(folded: String): DictEntry? = byFolded[folded]
    }

    private val loadedDicts = ConcurrentHashMap<String, LoadedDict>()
    private val loadingCodes = ConcurrentHashMap.newKeySet<String>()
    private val loaderExecutor = Executors.newSingleThreadExecutor {
        Thread(it, "lang-dict-loader").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    fun isLoaded(dictCode: String): Boolean = loadedDicts.containsKey(dictCode)

    internal fun loadedDict(dictCode: String): LoadedDict? = loadedDicts[dictCode]

    /** 后台按需加载词典，并释放非当前活跃语言占用的内存 */
    fun prepareDict(ctx: Context, dictCode: String) {
        releaseExcept(dictCode)
        if (loadedDicts.containsKey(dictCode)) return
        val file = dictFile(ctx.applicationContext, dictCode)
        if (!file.isFile || file.length() <= 0L) return
        if (!loadingCodes.add(dictCode)) return
        loaderExecutor.execute {
            try {
                if (file.isFile && file.length() > 0L) {
                    loadedDicts[dictCode] = file.inputStream().use { parseCleanedTsv(dictCode, it) }
                }
            } catch (e: Throwable) {
                Timber.w(e, "Failed to load cleaned dict $dictCode")
            } finally {
                loadingCodes.remove(dictCode)
            }
        }
    }

    fun release(dictCode: String) {
        loadedDicts.remove(dictCode)
    }

    fun releaseExcept(keepDictCode: String?) {
        val it = loadedDicts.keys.iterator()
        while (it.hasNext()) {
            val k = it.next()
            if (k != keepDictCode) it.remove()
        }
    }

    internal fun parseCleanedTsv(dictCode: String, input: InputStream): LoadedDict {
        val b2 = HashMap<String, ArrayList<DictEntry>>(4096)
        val b1 = HashMap<Char, ArrayList<DictEntry>>(64)
        BufferedReader(InputStreamReader(input, Charsets.UTF_8), 64 * 1024).use { r ->
            while (true) {
                val line = r.readLine() ?: break
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val word = line.substring(0, tab)
                val freq = line.substring(tab + 1).toLongOrNull() ?: continue
                val folded = foldDiacritics(word)
                if (folded.isEmpty()) continue
                val entry = DictEntry(folded, word, freq)
                val first = folded[0]
                val list1 = b1.getOrPut(first) { ArrayList(24) }
                if (list1.size < 20) list1.add(entry)
                if (folded.length >= 2) {
                    val p2 = folded.substring(0, 2)
                    b2.getOrPut(p2) { ArrayList() }.add(entry)
                }
            }
        }
        return LoadedDict(dictCode, b2, b1)
    }

    /**
     * 前缀补全：
     * - 忽略变音符匹配（如打 `szo` 命中 `szó`、`szól`）
     * - 精确匹配（带变音原词）优先，随后按词频排序
     * - 合并「学到的词」（[learnedWords] 或 [WordLearner.complete]）
     * - 跟随用户输入大小写（首字母大写 / 全大写）
     */
    fun complete(
        dictCode: String,
        prefix: String,
        limit: Int = 5,
        locale: Locale = Locale.ROOT,
        learnedWords: List<String> = WordLearner.complete(prefix, limit = limit)
    ): List<String> {
        val dict = loadedDicts[dictCode]
        return completeFromDict(dict, prefix, limit, locale, learnedWords)
    }

    internal fun applyCase(word: String, reference: String, locale: Locale): String {
        val allUpper = reference.length >= 2 && reference.all { !it.isLetter() || it.isUpperCase() }
        val firstUpper = !allUpper && reference.isNotEmpty() && reference[0].isUpperCase()
        return when {
            allUpper -> word.uppercase(locale)
            firstUpper -> word.replaceFirstChar { KeyboardCatalog.uppercaseChar(it.toString(), locale) }
            else -> word
        }
    }

    internal fun completeFromDict(
        dict: LoadedDict?,
        prefix: String,
        limit: Int = 5,
        locale: Locale = Locale.ROOT,
        learnedWords: List<String> = emptyList()
    ): List<String> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()
        val foldedPrefix = foldDiacritics(prefix)
        if (foldedPrefix.isEmpty()) return emptyList()

        val out = ArrayList<String>(limit)
        val seen = HashSet<String>()

        fun emit(w: String): Boolean {
            val formatted = applyCase(w, prefix, locale)
            if (seen.add(formatted.lowercase(locale))) {
                out.add(formatted)
                return out.size >= limit
            }
            return false
        }

        // 1. 优先：精确折叠匹配（如打 szo 立刻把带变音的 szó 放第一位）
        val pool: List<DictEntry> = when {
            dict == null -> emptyList()
            foldedPrefix.length == 1 -> dict.buckets1[foldedPrefix[0]].orEmpty()
            else -> dict.buckets2[foldedPrefix.substring(0, 2)].orEmpty()
        }
        for (e in pool) {
            if (e.folded == foldedPrefix) {
                if (emit(e.word)) return out
            }
        }

        // 2. 合并「学到的词」与个人补全词条
        for (lw in learnedWords) {
            val fl = foldDiacritics(lw)
            if (fl.startsWith(foldedPrefix)) {
                if (emit(lw)) return out
            }
        }

        // 3. 词典前缀补全（桶内已按词频降序）
        for (e in pool) {
            if (e.folded.length > foldedPrefix.length && e.folded.startsWith(foldedPrefix)) {
                if (emit(e.word)) return out
            }
        }
        return out
    }

    /** 供单元测试直接注入内存词典 */
    internal fun putLoadedForTest(dict: LoadedDict) {
        loadedDicts[dict.dictCode] = dict
    }

    /** 获取当前输入法对应的词典代码（英语返回 null） */
    fun dictCodeForIme(uniqueName: String): String? =
        KeyboardCatalog.findLanguageByUniqueName(uniqueName)?.dictCode

    /**
     * 从光标前文本提取当前正在打的非英语单词并给出词典 + 学到的词补全，供候选栏一键替换。
     * 返回 `当前已打片段 to 候选词列表`；未下载词典或当前不在打词时返回 null。
     */
    fun completeBeforeCursor(
        ctx: Context,
        uniqueName: String,
        beforeCursor: CharSequence,
        limit: Int = 5
    ): Pair<String, List<String>>? {
        val lang = KeyboardCatalog.findLanguageByUniqueName(uniqueName) ?: return null
        val dictCode = lang.dictCode ?: return null
        if (!installed(ctx, dictCode)) return null
        if (!isLoaded(dictCode)) {
            prepareDict(ctx, dictCode)
            return null
        }
        val token = extractTrailingWord(beforeCursor, lang.script) ?: return null
        val words = complete(dictCode, token, limit = limit, locale = lang.locale)
        return if (words.isEmpty()) null else token to words
    }

    internal fun extractTrailingWord(beforeCursor: CharSequence, script: KeyboardScript): String? {
        if (beforeCursor.isEmpty()) return null
        var start = beforeCursor.length
        while (start > 0) {
            val c = beforeCursor[start - 1]
            if (isScriptLetter(c, script) || c == '\'' || c == '-') start--
            else break
        }
        if (start >= beforeCursor.length) return null
        val word = beforeCursor.subSequence(start, beforeCursor.length).toString().trimStart('\'', '-')
        if (word.endsWith('\'') || word.endsWith('-')) return null
        return if (word.isNotEmpty() && word.length <= 32) word else null
    }
}
