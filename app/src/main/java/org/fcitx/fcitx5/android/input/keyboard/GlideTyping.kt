/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: High-accuracy Gboard style glide typing (Banded DTW + Monotonic Key Alignment + Trace Coverage).
 *
 * Word lists come from the rime-ice data already bundled in the APK:
 *  - Pinyin: cn_dicts/8105 (single characters, rank-normalized) + cn_dicts/base (2-4 character words),
 *    as full pinyin letters (rime_ice) or with each syllable converted to its 小鹤双拼 key pair
 *    (double_pinyin_flypy, also storing top Chinese words for typo correction & live preview)
 *  - English: en_dicts/en (~21k words), with a boost list of very common words
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import timber.log.Timber
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object GlideTyping {

    enum class Mode { Pinyin, Flypy, English }

    class Result(val code: String, val output: String, val score: Float)

    class IdealPath(
        val keys: IntArray,
        val kpts: FloatArray,
        val iLen: Float,
        val minX: Float,
        val maxX: Float,
        val minY: Float,
        val maxY: Float,
        /** 理想路径中间的拐点（≥ 45°）坐标，键宽为单位；用来和手指实际的拐点对照 */
        val turnX: FloatArray,
        val turnY: FloatArray
    ) {
        // 下面三个只有进入第二轮（≤ 120 个候选）才用得到，按需计算：第一轮要过几千个词，不必都算
        val soft: FloatArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
            val L = keys.size
            val s = FloatArray(2 * L)
            s[0] = kpts[0]; s[1] = kpts[1]
            for (j in 1 until L - 1) {
                s[2 * j] = 0.84f * kpts[2 * j] + 0.08f * (kpts[2 * (j - 1)] + kpts[2 * (j + 1)])
                s[2 * j + 1] = 0.84f * kpts[2 * j + 1] + 0.08f * (kpts[2 * (j - 1) + 1] + kpts[2 * (j + 1) + 1])
            }
            s[2 * L - 2] = kpts[2 * L - 2]; s[2 * L - 1] = kpts[2 * L - 1]
            s
        }
        val us: FloatArray by lazy(LazyThreadSafetyMode.PUBLICATION) { resample(soft, keys.size) }
        val un: FloatArray by lazy(LazyThreadSafetyMode.PUBLICATION) { normalize(us, 1.5f) }
    }

    /** key centers in pixels (index 0..25 = a..z), plus the typical key size */
    class Geometry(val cx: FloatArray, val cy: FloatArray, val present: BooleanArray, val keyW: Float, val keyH: Float) {
        internal val cache = ConcurrentHashMap<String, IdealPath>()
        /** 封顶：常用的词很快会重新进来，整个清掉比维护 LRU 便宜 */
        internal fun putCache(code: String, p: IdealPath) {
            if (cache.size >= CACHE_MAX) cache.clear()
            cache[code] = p
        }
        val hRatio: Float = if (keyW > 0f) keyH / keyW else 1.35f
        val normCx = FloatArray(26) { cx[it] / keyW.coerceAtLeast(1f) }
        val normCy = FloatArray(26) { cy[it] / keyW.coerceAtLeast(1f) }
    }

    internal class Dict(
        val codes: Array<String>,
        val outputs: Array<String>,
        val freq: FloatArray,
        val index: HashMap<Int, IntArray>,
        val codeToIdx: HashMap<String, Int>? = null,
        val validSyllables: HashSet<String>? = null,
        /** all codes sorted, for "is this a prefix of some word" lookups (全拼 typo correction) */
        val sortedCodes: Array<String>? = null
    ) {
        /** 个人习惯加分（与 freq 同单位，按词 id 对齐）；null 表示没有 */
        @Volatile @JvmField var user: FloatArray? = null
        fun prior(id: Int): Float = freq[id] + (user?.get(id) ?: 0f)
    }

    /** scoring weights of the fine pass; tuned offline with GlideBenchmarkTest */
    internal class Weights {
        @JvmField var loc = 1.0f
        @JvmField var shp = 1.0f
        @JvmField var trace = 2.8f
        @JvmField var miss = 3.2f
        @JvmField var end = 1.65f
        @JvmField var len = 2.4f
        @JvmField var freqFlypy = 0.34f
        @JvmField var freqPinyin = 0.32f
        @JvmField var freqEnglish = 0.60f
        @JvmField var coarseLimit = 120
        @JvmField var coarseFreq = 0.30f
        /** 拐弯次数对不上时每个差一次的扣分（候选多出的拐弯；手指多出的按 0.6 倍） */
        @JvmField var turnCount = 1.0f
        /** 拐弯次数一致时，各拐点位置偏差（平方，键为单位）平均值的权重 */
        @JvmField var turnPos = 2.0f
        /** 不在拐点上的中间键（直线路过的字母）每个的扣分 */
        @JvmField var free = 0.3f
        /** 夹角超过多少度算拐弯（理想路径和手指轨迹用同一个阈值） */
        @JvmField var turnDeg = 45f
        /** 按拐点读出的编码（词表里没有时的兜底）的先验 */
        @JvmField var literal = 7.0f
        fun copy() = Weights().also {
            it.loc = loc; it.shp = shp; it.trace = trace; it.miss = miss; it.end = end; it.len = len
            it.freqFlypy = freqFlypy; it.freqPinyin = freqPinyin; it.freqEnglish = freqEnglish
            it.coarseLimit = coarseLimit; it.coarseFreq = coarseFreq
            it.turnCount = turnCount; it.turnPos = turnPos; it.free = free
            it.turnDeg = turnDeg; it.literal = literal
        }
        override fun toString() = "loc=$loc shp=$shp trace=$trace miss=$miss end=$end len=$len " +
            "fF=$freqFlypy fP=$freqPinyin fE=$freqEnglish coarse=$coarseLimit cF=$coarseFreq"
    }

    @Volatile
    internal var w = Weights()

    private const val M = 28
    private const val DTW_BAND = 5
    private const val NEAR = 1.65f

    @Volatile
    private var pinyin: Dict? = null

    @Volatile
    internal var flypyDict: Dict? = null
        private set

    @Volatile
    private var english: Dict? = null
    private val extraLangDicts = ConcurrentHashMap<String, Dict>()
    private val extraLangLoading = ConcurrentHashMap.newKeySet<String>()
    private val loading = HashSet<Mode>()
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "glide-dict").apply { priority = Thread.MIN_PRIORITY } }

    fun isLanguageReady(dictCode: String): Boolean = extraLangDicts.containsKey(dictCode)

    fun releaseLanguagesExcept(keepDictCode: String?) {
        val it = extraLangDicts.keys.iterator()
        while (it.hasNext()) {
            val k = it.next()
            if (k != keepDictCode) it.remove()
        }
    }

    fun prepareLanguage(context: Context, dictCode: String) {
        releaseLanguagesExcept(dictCode)
        if (isLanguageReady(dictCode)) return
        val file = org.fcitx.fcitx5.android.ifboard.LanguagePacks.dictFile(context.applicationContext, dictCode)
        if (!file.isFile || file.length() <= 0L) return
        if (!extraLangLoading.add(dictCode)) return
        executor.execute {
            val t = System.currentTimeMillis()
            runCatching {
                if (file.isFile && file.length() > 0L) {
                    extraLangDicts[dictCode] = file.inputStream().use { loadLatinLanguage(it) }
                }
            }.onFailure { Timber.w(it, "glide dictionary $dictCode failed to load") }
            Timber.d("glide dictionary $dictCode loaded in ${System.currentTimeMillis() - t}ms")
            extraLangLoading.remove(dictCode)
        }
    }

    fun whenLanguageReady(context: Context, dictCode: String, block: () -> Unit) {
        prepareLanguage(context, dictCode)
        executor.execute { if (isLanguageReady(dictCode)) block() }
    }

    internal fun loadLatinLanguage(input: InputStream): Dict {
        val outputs = LinkedHashMap<String, String>(32000)
        val rawFreq = HashMap<String, Long>(32000)
        var maxFreq = 1L
        BufferedReader(InputStreamReader(input, Charsets.UTF_8), 1 shl 16).use { r ->
            while (true) {
                val line = r.readLine() ?: break
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val w = line.substring(0, tab)
                val f = line.substring(tab + 1).trim().toLongOrNull() ?: continue
                if (f <= 0L) continue
                val code = org.fcitx.fcitx5.android.ifboard.LanguagePacks.foldAsciiCode(w)
                if (code.length < 2) continue
                if (f > maxFreq) maxFreq = f
                val old = rawFreq[code]
                if (old == null || f > old) {
                    rawFreq[code] = f
                    outputs[code] = w
                }
            }
        }
        val denom = ln(maxFreq.toFloat() + 1f).coerceAtLeast(1f)
        val codes = outputs.keys.toTypedArray()
        val freq = FloatArray(codes.size) {
            val f = rawFreq[codes[it]] ?: 1L
            5.5f + 9f * (ln(f.toFloat() + 1f) / denom)
        }
        return buildDict(codes, Array(codes.size) { outputs[codes[it]]!! }, freq)
    }

    internal fun putLanguageDictForTest(dictCode: String, dict: Dict) {
        extraLangDicts[dictCode] = dict
    }

    internal fun dictFor(mode: Mode): Dict? = when (mode) {
        Mode.Pinyin -> pinyin
        Mode.Flypy -> flypyDict
        Mode.English -> english
    }

    fun isReady(mode: Mode) = when (mode) {
        Mode.Pinyin -> pinyin != null
        Mode.Flypy -> flypyDict != null
        Mode.English -> english != null
    }

    /** run [block] on the loader thread once [mode]'s word list is loaded (immediately if it is) */
    fun whenReady(context: Context, mode: Mode, block: () -> Unit) {
        prepare(context, mode)
        executor.execute { if (isReady(mode)) block() }
    }

    fun prepare(context: Context, mode: Mode) {
        if (isReady(mode)) return
        synchronized(loading) { if (!loading.add(mode)) return }
        val app = context.applicationContext
        executor.execute {
            val t = System.currentTimeMillis()
            runCatching {
                loadBlocking(mode) { app.assets.open("usr/share/rime-data/$it") }
                ensureUserLoaded(app)
                applyUser(mode)
            }.onFailure { Timber.w(it, "glide dictionary $mode failed to load") }
            Timber.d("glide dictionary $mode loaded in ${System.currentTimeMillis() - t}ms")
            synchronized(loading) { loading.remove(mode) }
        }
    }

    // ---------------------------------------------------------------- 个人习惯
    // 滑行猜错、你点了另一个候选时，记下那个编码；下次同样的手势就更偏向它（Gboard 式个人适应）。

    /**
     * 每教一次至少加的先验（freq 是对数词频，常见词约 12~15，相邻候选常差 1~2）。
     * 加得多，路径相近的另一个词就滑不出来了：试过几档，0.6 时两个词合起来认对的最多，再教一次会继续加
     */
    private const val USER_STEP = 0.6f
    private const val USER_MAX = 10f
    /** 教一次后要比原来的结果高出多少 */
    private const val USER_LEAD = 0.6f
    /** 平时点打的词：每次加一点，封顶低得多 */
    private const val TYPED_STEP = 0.25f
    private const val TYPED_MAX = 2f
    private const val USER_FILE = "glide_user.txt"
    private const val WORDS_FILE = "glide_words.txt"
    private const val MAX_BOOST = 4000
    private const val MAX_WORDS = 1500
    /** 词典里没有的词，点打过几次才加进来 */
    private const val WORD_MIN_COUNT = 3

    private class UserWord(var word: String, var count: Int)

    private val userBoost = HashMap<Mode, HashMap<String, Float>>()
    private val userWords = HashMap<Mode, LinkedHashMap<String, UserWord>>()
    /** 用户自己的词单独一份小词表，和主词表一起解码 */
    @Volatile private var extraDicts: Map<Mode, Dict> = emptyMap()
    @Volatile private var userDir: File? = null
    @Volatile private var userLoaded = false
    private var unsaved = 0

    private fun ensureUserLoaded(context: Context) {
        if (userLoaded) return
        synchronized(userBoost) {
            if (userLoaded) return
            val dir = context.applicationContext.filesDir
            userDir = dir
            runCatching {
                val f = File(dir, USER_FILE)
                if (f.exists()) f.forEachLine { line ->
                    val p = line.split('\t')
                    if (p.size != 3) return@forEachLine
                    val m = runCatching { Mode.valueOf(p[0]) }.getOrNull() ?: return@forEachLine
                    val v = p[2].toFloatOrNull() ?: return@forEachLine
                    userBoost.getOrPut(m) { HashMap() }[p[1]] = v.coerceIn(0f, USER_MAX)
                }
                val w = File(dir, WORDS_FILE)
                if (w.exists()) w.forEachLine { line ->
                    val p = line.split('\t')
                    if (p.size != 4) return@forEachLine
                    val m = runCatching { Mode.valueOf(p[0]) }.getOrNull() ?: return@forEachLine
                    userWords.getOrPut(m) { LinkedHashMap() }[p[1]] = UserWord(p[2], p[3].toIntOrNull() ?: return@forEachLine)
                }
            }.onFailure { Timber.w(it, "glide user file") }
            rebuildExtraLocked()
            userLoaded = true
        }
    }

    private fun rebuildExtraLocked() {
        extraDicts = userWords.mapNotNull { (m, words) ->
            val list = words.entries.filter { it.value.count >= WORD_MIN_COUNT }
            if (list.isEmpty()) null else m to buildDict(
                Array(list.size) { list[it].key }, Array(list.size) { list[it].value.word },
                FloatArray(list.size) { 10.5f + 0.35f * min(list[it].value.count, 8) }
            )
        }.toMap()
    }

    private fun applyUser(mode: Mode) {
        val map = synchronized(userBoost) { userBoost[mode]?.toMap() }
        for (d in listOfNotNull(dictFor(mode), extraDicts[mode])) {
            if (map.isNullOrEmpty()) { d.user = null; continue }
            val arr = FloatArray(d.codes.size)
            var any = false
            val idx = d.codeToIdx
            if (idx != null) {
                for ((code, v) in map) idx[code]?.let { arr[it] = v; any = true }
            } else {
                for (i in d.codes.indices) map[d.codes[i]]?.let { arr[i] = it; any = true }
            }
            d.user = if (any) arr else null
        }
    }

    private fun saveUser() {
        val dir = userDir ?: return
        val boosts = StringBuilder()
        val words = StringBuilder()
        synchronized(userBoost) {
            unsaved = 0
            for ((m, map) in userBoost) {
                // 记太多时先忘掉影响最小的
                if (map.size > MAX_BOOST) map.entries.sortedBy { it.value }.take(map.size - MAX_BOOST).forEach { map.remove(it.key) }
                for ((c, v) in map) boosts.append(m.name).append('\t').append(c).append('\t').append(v).append('\n')
            }
            for ((m, map) in userWords) {
                if (map.size > MAX_WORDS) map.entries.sortedBy { it.value.count }.take(map.size - MAX_WORDS).map { it.key }.forEach { map.remove(it) }
                for ((c, w) in map) words.append(m.name).append('\t').append(c).append('\t').append(w.word).append('\t').append(w.count).append('\n')
            }
        }
        runCatching {
            for ((name, text) in listOf(USER_FILE to boosts, WORDS_FILE to words)) {
                val tmp = File(dir, "$name.tmp")
                tmp.writeText(text.toString())
                tmp.renameTo(File(dir, name))
            }
        }.onFailure { Timber.w(it, "glide user save") }
    }

    /** 学到了多少：给设置页看 */
    fun learnedCount(context: Context): Int {
        ensureUserLoaded(context)
        return synchronized(userBoost) {
            userBoost.values.sumOf { m -> m.count { it.value > 0f } } + userWords.values.sumOf { m -> m.count { it.value.count >= WORD_MIN_COUNT } }
        }
    }

    fun clearLearned(context: Context) {
        ensureUserLoaded(context)
        synchronized(userBoost) {
            userBoost.clear()
            userWords.clear()
            rebuildExtraLocked()
        }
        executor.execute {
            Mode.entries.forEach { applyUser(it) }
            saveUser()
        }
    }

    /** 只看路径，不看词频：[code] 和这条手势有多像。对不上返回 null */
    internal fun pathScore(g: GlideLearner.Gesture, code: String): Float? {
        if (code.length < 2 || code.any { it !in 'a'..'z' }) return null
        val one = buildDict(arrayOf(code), arrayOf(code), floatArrayOf(0f), validSyllables = NO_SYLLABLES)
        return decodeWithDict(g.xy, g.n, g.geometry, one, g.mode, 1).firstOrNull()?.score
    }

    private val NO_SYLLABLES = HashSet<String>()

    /** 路径分比当时给出的词差这么多以内，才相信用户想滑的是它 */
    internal const val FIT_GAP = 6f
    internal const val FIT_FLOOR = -14f

    internal val learnSink = object : GlideLearner.Sink {
        override fun fits(g: GlideLearner.Gesture, code: String): Boolean {
            val s = pathScore(g, code) ?: return false
            val best = pathScore(g, g.best) ?: 0f
            return s >= FIT_FLOOR && s >= best - FIT_GAP
        }

        /** 加到下次同样的手势能排第一为止 */
        override fun missed(g: GlideLearner.Gesture, code: String, word: String) = executor.execute {
            userDir ?: return@execute
            learnMissed(g, code, word)
            applyUser(g.mode)
            saveUser()
        }

        override fun typed(mode: Mode, code: String, word: String) = executor.execute {
            userDir ?: return@execute
            if (dictFor(mode) == null) return@execute
            if (noteTyped(mode, code, word)) {
                applyUser(mode)
                saveUser()
            }
        }
    }

    internal fun learnMissed(g: GlideLearner.Gesture, code: String, word: String) {
        val mode = g.mode
        val known = dictFor(mode)?.let { d -> d.codeToIdx?.containsKey(code) ?: d.codes.contains(code) } == true
        if (!known && word.isNotEmpty()) synchronized(userBoost) {
            val e = userWords.getOrPut(mode) { LinkedHashMap() }.getOrPut(code) { UserWord(word, 0) }
            e.word = word
            e.count = max(e.count + 1, WORD_MIN_COUNT)
            rebuildExtraLocked()
        }
        val w = when (mode) { Mode.Flypy -> w.freqFlypy; Mode.Pinyin -> w.freqPinyin; Mode.English -> w.freqEnglish }
        val now = decode(g.xy, g.n, g.geometry, mode, 12)
        val top = now.firstOrNull { it.code != code }
        val mine = now.firstOrNull { it.code == code }?.score ?: ((pathScore(g, code) ?: return) + w * 8f)
        val need = if (top == null) 0f else (top.score - mine) / w + USER_LEAD
        synchronized(userBoost) {
            val m = userBoost.getOrPut(mode) { HashMap() }
            m[code] = ((m[code] ?: 0f) + max(USER_STEP, need)).coerceAtMost(USER_MAX)
        }
    }

    /** 点打出来的词。返回真表示攒够了，该让它生效并存盘 */
    internal fun noteTyped(mode: Mode, code: String, word: String): Boolean {
        val d = dictFor(mode) ?: return false
        val known = d.codeToIdx?.containsKey(code) ?: englishCodes(d).contains(code)
        return synchronized(userBoost) {
            if (known) {
                val m = userBoost.getOrPut(mode) { HashMap() }
                val v = m[code] ?: 0f
                if (v < TYPED_MAX) m[code] = min(v + TYPED_STEP, TYPED_MAX)
            } else {
                val fine = if (mode == Mode.English) code.length in 3..16 else word.length in 2..4 && word.all { it in '\u4e00'..'\u9fff' }
                if (!fine) return false
                val e = userWords.getOrPut(mode) { LinkedHashMap() }.getOrPut(code) { UserWord(word, 0) }
                e.word = word
                e.count++
                if (e.count == WORD_MIN_COUNT) rebuildExtraLocked()
            }
            ++unsaved >= SAVE_EVERY
        }
    }

    private const val SAVE_EVERY = 12
    private var englishSet: Pair<Dict, HashSet<String>>? = null

    private fun englishCodes(d: Dict): HashSet<String> {
        englishSet?.let { if (it.first === d) return it.second }
        return d.codes.toHashSet().also { englishSet = d to it }
    }

    internal fun resetLearnedForTest() = synchronized(userBoost) {
        userBoost.clear(); userWords.clear(); extraDicts = emptyMap()
        Mode.entries.forEach { dictFor(it)?.user = null }
    }

    internal fun applyUserForTest(mode: Mode) {
        synchronized(userBoost) { rebuildExtraLocked() }
        applyUser(mode)
    }

    /** 键盘收起时把还没写的存下来 */
    fun flushLearned() {
        if (unsaved > 0) executor.execute { Mode.entries.forEach { applyUser(it) }; saveUser() }
    }

    /** load [mode]'s word list synchronously; [open] maps a path inside rime-data to its stream (also used by tests) */
    internal fun loadBlocking(mode: Mode, open: (String) -> InputStream) {
        when (mode) {
            Mode.Pinyin -> pinyin = loadPinyin(open, false)
            Mode.Flypy -> flypyDict = loadPinyin(open, true)
            Mode.English -> english = loadEnglish(open)
        }
    }

    // ---------------------------------------------------------------- dictionaries

    private fun openDict(open: (String) -> InputStream, path: String) =
        BufferedReader(InputStreamReader(open(path), Charsets.UTF_8), 1 shl 16)

    private inline fun forEachEntry(noinline open: (String) -> InputStream, path: String, block: (List<String>) -> Unit) {
        openDict(open, path).use { r ->
            var body = false
            while (true) {
                val line = r.readLine() ?: break
                if (!body) {
                    if (line.startsWith("...")) body = true
                    continue
                }
                if (line.isEmpty() || line[0] == '#') continue
                block(line.split('\t'))
            }
        }
    }

    private val flypyFinals = mapOf(
        "a" to "a", "o" to "o", "e" to "e", "i" to "i", "u" to "u", "v" to "v",
        "ai" to "d", "ei" to "w", "ui" to "v", "ao" to "c", "ou" to "z", "iu" to "q",
        "ie" to "p", "ve" to "t", "ue" to "t", "er" to "r", "an" to "j", "en" to "f",
        "in" to "b", "un" to "y", "vn" to "y", "ang" to "h", "eng" to "g", "ing" to "k",
        "ong" to "s", "ia" to "x", "ua" to "x", "uo" to "o", "iao" to "n", "ian" to "m",
        "uan" to "r", "van" to "r", "uai" to "k", "iang" to "l", "uang" to "l", "iong" to "s"
    )
    private val flypyZero = mapOf(
        "a" to "aa", "o" to "oo", "e" to "ee", "ai" to "ai", "ei" to "ei", "ao" to "ao",
        "ou" to "ou", "an" to "an", "en" to "en", "ang" to "ah", "eng" to "eg", "er" to "er"
    )

    /** full pinyin syllable -> 小鹤双拼 key pair */
    fun flypy(s: String): String? {
        flypyZero[s]?.let { return it }
        if (s.isEmpty()) return null
        val ini: String
        val fin: String
        when {
            s.startsWith("zh") -> { ini = "v"; fin = s.substring(2) }
            s.startsWith("ch") -> { ini = "i"; fin = s.substring(2) }
            s.startsWith("sh") -> { ini = "u"; fin = s.substring(2) }
            s[0] in "bpmfdtnlgkhjqxrzcsyw" -> { ini = s.substring(0, 1); fin = s.substring(1) }
            else -> return null
        }
        return flypyFinals[fin]?.let { ini + it }
    }

    private fun rimePrior(weight: Long, rank: Int, isSingle: Boolean): Float {
        if (isSingle) {
            // 8105.dict.yaml uses a different scale (up to 80M); normalize by rank into [7.5 .. 12.8]
            // so straight 2-key singles (的/上/你) win cleanly against collinear 3-key repeats (南极 njji)
            return 12.8f - 0.80f * ln(1f + rank / 35f)
        }
        var base = ln(max(weight, 1L).toFloat() + 1f)
        if (weight > 500_000L) {
            base += 0.42f * ln(1f + (weight - 500_000L).toFloat() / 120f)
        }
        return min(base, priorCap)
    }

    /** upper bound of a word prior: the boost above lets a few very common words reach 19+, far past everything else */
    @Volatile
    internal var priorCap = 14.5f

    private fun loadPinyin(open: (String) -> InputStream, doublePinyin: Boolean): Dict {
        class W(val weight: Long, val word: String, val syllables: List<String>)
        val singles = ArrayList<W>(12000)
        val words = ArrayList<W>(400000)
        forEachEntry(open, "cn_dicts/8105.dict.yaml") { p ->
            if (p.size >= 3) singles.add(W(p[2].trim().toLongOrNull() ?: 0L, p[0].trim(), listOf(p[1].trim())))
        }
        forEachEntry(open, "cn_dicts/base.dict.yaml") { p ->
            if (p.size < 3) return@forEachEntry
            val sy = p[1].split(' ')
            if (sy.size !in 2..4) return@forEachEntry
            words.add(W(p[2].trim().toLongOrNull() ?: 0L, p[0].trim(), sy))
        }
        singles.sortByDescending { it.weight }
        words.sortByDescending { it.weight }

        val bestPrior = HashMap<String, Float>(80000)
        val bestWord = HashMap<String, String>(80000)
        // 小鹤 key pairs, or full pinyin syllables (both used by tap typo correction)
        val syllables = HashSet<String>(512)

        fun add(list: List<W>, limit: Int, isSingle: Boolean) {
            val maxN = min(limit, list.size)
            for (rank in 0 until maxN) {
                val w = list[rank]
                val pr = rimePrior(w.weight, rank, isSingle)
                val code = if (doublePinyin) {
                    val sb = StringBuilder(w.syllables.size * 2)
                    var ok = true
                    for (s in w.syllables) {
                        val fp = flypy(s)
                        if (fp == null) { ok = false; break }
                        syllables.add(fp)
                        sb.append(fp)
                    }
                    if (!ok || sb.length != w.syllables.size * 2) continue
                    sb.toString()
                } else {
                    val c = w.syllables.joinToString("")
                    if (c.length !in 2..18 || c.any { it !in 'a'..'z' }) continue
                    w.syllables.forEach { syllables.add(it) }
                    c
                }
                val prev = bestPrior[code]
                if (prev == null || pr > prev) {
                    bestPrior[code] = pr
                    bestWord[code] = w.word
                }
            }
        }
        add(singles, 4000, isSingle = true)
        // 两字词全部收录（约 15 万；以前只取前 6 万个词，像「神了」这种常用口语词会被截掉，
        // 滑行时只能匹配到别的更长的词）；三、四字词仍取最常用的 6 万个
        add(words.filter { it.syllables.size == 2 }, Int.MAX_VALUE, isSingle = false)
        add(words.filter { it.syllables.size > 2 }, 60000, isSingle = false)

        val codes = bestPrior.keys.toTypedArray()
        val outputs = Array(codes.size) { bestWord[codes[it]] ?: codes[it] }
        val freq = FloatArray(codes.size) { bestPrior[codes[it]]!! }
        val codeToIdx = HashMap<String, Int>(codes.size * 2).apply { codes.forEachIndexed { i, c -> put(c, i) } }
        val sorted = if (doublePinyin) null else codes.sortedArray()
        return buildDict(codes, outputs, freq, codeToIdx, syllables, sorted)
    }

    private val common = ("the of and to a in is it you that he was for on are with as i his they be at one have " +
            "this from or had by not word but what some we can out other were all there when up use your how said an " +
            "each she which do their time if will way about many then them write would like so these her long make " +
            "thing see him two has look more day could go come did number sound no most people my over know water " +
            "than call first who may down side been now find any new work part take get place made live where after " +
            "back little only round man year came show every good me give our under name very through just form " +
            "sentence great think say help low line differ turn cause much mean before move right boy old too same " +
            "tell does set three want air well also play small end put home read hand port large spell add even land " +
            "here must big high such follow act why ask men change went light kind off need house picture try us " +
            "again animal point mother world near build self earth father hello thanks thank yes okay ok love happy " +
            "sorry please really today tomorrow night morning going doing being got nice sure maybe " +
            "translate google keyboard android message phone search friend school family").split(' ')

    /**
     * English words: real usage frequencies from en_dicts/ifb_en_freq.tsv (AOSP LatinIME en_US list,
     * Apache-2.0, staged by ifboard/stage-data.sh), plus rime-ice's en.dict.yaml for coverage.
     * Falls back to the old small boost list when the frequency file is missing.
     */
    private fun loadEnglish(open: (String) -> InputStream): Dict {
        val outputs = LinkedHashMap<String, String>(64000)
        val prior = HashMap<String, Float>(64000)
        val hasFreq = runCatching {
            BufferedReader(InputStreamReader(open("en_dicts/ifb_en_freq.tsv"), Charsets.UTF_8), 1 shl 16).use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    if (line.isEmpty() || line[0] == '#') continue
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val w = line.substring(0, tab)
                    val f = line.substring(tab + 1).trim().toIntOrNull() ?: continue
                    val code = englishCode(w)
                    if (code.length < 2) continue
                    // LatinIME frequencies are already on a log scale (0..255)
                    val pr = 5.5f + 9f * f / 255f
                    val old = prior[code]
                    if (old == null || pr > old) {
                        prior[code] = pr
                        outputs[code] = w
                    }
                }
            }
            true
        }.getOrElse { Timber.w(it, "English frequency list missing, using the boost list"); false }
        val rank = HashMap<String, Int>().apply { common.forEachIndexed { i, w -> putIfAbsent(w, i) } }
        forEachEntry(open, "en_dicts/en.dict.yaml") { p ->
            val w = p[0].trim()
            val code = englishCode(w)
            if (code.length < 2) return@forEachEntry
            if (hasFreq) {
                if (code !in prior) {
                    outputs[code] = w
                    prior[code] = 5.0f - 0.10f * code.length
                }
            } else {
                val old = outputs[code]
                if (old == null || (w == w.lowercase() && old != old.lowercase())) outputs[code] = w
            }
        }
        val codes = outputs.keys.toTypedArray()
        val freq = FloatArray(codes.size) {
            val c = codes[it]
            prior[c] ?: run {
                val r = rank[c]
                if (r != null) 13f - 3.5f * r / common.size else 8.5f - 0.12f * c.length
            }
        }
        return buildDict(codes, Array(codes.size) { outputs[codes[it]]!! }, freq)
    }

    internal fun englishCode(w: String) = buildString { for (c in w.lowercase()) if (c in 'a'..'z') append(c) }

    private fun buildDict(
        codes: Array<String>,
        outputs: Array<String>,
        freq: FloatArray,
        codeToIdx: HashMap<String, Int>? = null,
        validSyllables: HashSet<String>? = null,
        sortedCodes: Array<String>? = null
    ): Dict {
        val buckets = HashMap<Int, ArrayList<Int>>()
        codes.forEachIndexed { i, c ->
            buckets.getOrPut(bucket(c[0], c[c.length - 1])) { ArrayList() }.add(i)
        }
        val index = HashMap<Int, IntArray>(buckets.size)
        buckets.forEach { (k, v) -> index[k] = v.toIntArray() }
        return Dict(codes, outputs, freq, index, codeToIdx, validSyllables, sortedCodes)
    }

    private fun bucket(a: Char, b: Char) = (a - 'a') * 26 + (b - 'a')

    // ---------------------------------------------------------------- geometry helpers

    private fun pathLength(xy: FloatArray, n: Int): Float {
        var l = 0f
        for (i in 1 until n) l += hypot(xy[2 * i] - xy[2 * i - 2], xy[2 * i + 1] - xy[2 * i - 1])
        return l
    }

    private fun resample(xy: FloatArray, n: Int): FloatArray {
        val out = FloatArray(2 * M)
        val total = pathLength(xy, n)
        if (n < 2 || total <= 0f) {
            for (i in 0 until M) { out[2 * i] = xy[0]; out[2 * i + 1] = xy[1] }
            return out
        }
        val step = total / (M - 1)
        out[0] = xy[0]; out[1] = xy[1]
        var k = 1
        var acc = 0f
        var px = xy[0]
        var py = xy[1]
        var i = 1
        while (i < n && k < M) {
            val qx = xy[2 * i]
            val qy = xy[2 * i + 1]
            val d = hypot(qx - px, qy - py)
            if (d > 0f && acc + d >= step) {
                val t = (step - acc) / d
                px += t * (qx - px)
                py += t * (qy - py)
                out[2 * k] = px; out[2 * k + 1] = py
                k++
                acc = 0f
            } else {
                acc += d
                px = qx; py = qy
                i++
            }
        }
        while (k < M) {
            out[2 * k] = xy[2 * n - 2]; out[2 * k + 1] = xy[2 * n - 1]
            k++
        }
        return out
    }

    private fun normalize(p: FloatArray, minSide: Float = 1.5f): FloatArray {
        var sx = 0f
        var sy = 0f
        var x0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (i in 0 until M) {
            val x = p[2 * i]
            val y = p[2 * i + 1]
            sx += x; sy += y
            x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
        }
        val cx = sx / M
        val cy = sy / M
        val s = max(max(x1 - x0, y1 - y0), minSide)
        return FloatArray(2 * M) { if (it % 2 == 0) (p[it] - cx) / s else (p[it] - cy) / s }
    }

    private fun keysOf(code: String, g: Geometry): IntArray? {
        val keys = ArrayList<Int>(code.length)
        for (c in code) {
            val k = c - 'a'
            if (k !in 0..25 || !g.present[k]) return null
            if (keys.isEmpty() || keys.last() != k) keys.add(k)
        }
        return if (keys.size in 2..32) keys.toIntArray() else null
    }

    private fun buildIdealPath(code: String, g: Geometry): IdealPath? {
        val keys = keysOf(code, g) ?: return null
        val L = keys.size
        val kpts = FloatArray(2 * L)
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (j in 0 until L) {
            val kx = g.normCx[keys[j]]
            val ky = g.normCy[keys[j]]
            kpts[2 * j] = kx; kpts[2 * j + 1] = ky
            if (kx < minX) minX = kx; if (kx > maxX) maxX = kx
            if (ky < minY) minY = ky; if (ky > maxY) maxY = ky
        }
        val iLen = pathLength(kpts, L)
        // 理想路径的拐点：和 observedTurnKeys 一样，纵向按键高归一后算夹角
        val tx = ArrayList<Float>(); val ty = ArrayList<Float>()
        val hh = g.hRatio
        val cosThr = kotlin.math.cos(Math.toRadians(w.turnDeg.toDouble())).toFloat()
        for (j in 1 until L - 1) {
            val ax = kpts[2 * j] - kpts[2 * j - 2]; val ay = (kpts[2 * j + 1] - kpts[2 * j - 1]) / hh
            val bx = kpts[2 * j + 2] - kpts[2 * j]; val by = (kpts[2 * j + 3] - kpts[2 * j + 1]) / hh
            val la = hypot(ax, ay); val lb = hypot(bx, by)
            if (la < 1e-4f || lb < 1e-4f) continue
            val cos = ((ax * bx + ay * by) / (la * lb)).coerceIn(-1f, 1f)
            if (cos <= cosThr) { tx.add(kpts[2 * j]); ty.add(kpts[2 * j + 1]) }
        }
        return IdealPath(keys, kpts, iLen, minX, maxX, minY, maxY, tx.toFloatArray(), ty.toFloatArray())
    }

    private fun pointToSegDist2(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val vx = bx - ax
        val vy = by - ay
        val l2 = vx * vx + vy * vy
        if (l2 <= 1e-6f) {
            val dx = px - ax; val dy = py - ay
            return dx * dx + dy * dy
        }
        var t = ((px - ax) * vx + (py - ay) * vy) / l2
        if (t < 0f) t = 0f else if (t > 1f) t = 1f
        val dx = px - (ax + t * vx)
        val dy = py - (ay + t * vy)
        return dx * dx + dy * dy
    }

    private fun traceToIdealErr(gs: FloatArray, segPts: FloatArray, L: Int, step: Int): Float {
        var sum = 0f
        var cnt = 0
        var gi = 0
        while (gi < M) {
            val px = gs[2 * gi]
            val py = gs[2 * gi + 1]
            var m2 = Float.MAX_VALUE
            for (seg in 0 until L - 1) {
                val d2 = pointToSegDist2(
                    px, py,
                    segPts[2 * seg], segPts[2 * seg + 1],
                    segPts[2 * seg + 2], segPts[2 * seg + 3]
                )
                if (d2 < m2) m2 = d2
            }
            sum += sqrt(m2)
            cnt++
            gi += step
        }
        return if (cnt > 0) sum / cnt else 0f
    }

    /** 顺序受限动态规划：强制候选字母按顺序贴近滑行轨迹，避免乱序假阳性 */
    private fun monotonicMiss(
        kpts: FloatArray,
        L: Int,
        gs: FloatArray,
        h: Float,
        freeR: Float,
        dpCurIn: FloatArray,
        dpNextIn: FloatArray
    ): Float {
        var dpCur = dpCurIn; var dpNext = dpNextIn
        val freeR2 = freeR * freeR
        val kx0 = kpts[0]; val ky0 = kpts[1]
        for (i in 0 until M) dpCur[i] = 1e9f
        for (i in 0 until min(3, M)) {
            val dx = gs[2 * i] - kx0; val dy = (gs[2 * i + 1] - ky0) / h
            val d = sqrt(dx * dx + dy * dy)
            val ex = max(0f, d - freeR)
            dpCur[i] = ex * ex
        }
        for (j in 1 until L - 1) {
            val kx = kpts[2 * j]; val ky = kpts[2 * j + 1]
            var rmin = 1e9f
            for (i in 0 until M) {
                if (dpCur[i] < rmin) rmin = dpCur[i]
                if (rmin < 1e8f) {
                    val dx = gs[2 * i] - kx; val dy = (gs[2 * i + 1] - ky) / h
                    val d2 = dx * dx + dy * dy
                    dpNext[i] = if (d2 <= freeR2) rmin else { val ex = sqrt(d2) - freeR; rmin + ex * ex }
                } else {
                    dpNext[i] = 1e9f
                }
            }
            val t = dpCur; dpCur = dpNext; dpNext = t
        }
        val kxl = kpts[2 * L - 2]; val kyl = kpts[2 * L - 1]
        var best = 1e9f
        var pmin = 1e9f
        for (i in 0 until M) {
            if (dpCur[i] < pmin) pmin = dpCur[i]
            if (i >= M - 3 && pmin < 1e8f) {
                val dx = gs[2 * i] - kxl; val dy = (gs[2 * i + 1] - kyl) / h
                val d = sqrt(dx * dx + dy * dy)
                val ex = max(0f, d - freeR)
                val cost = pmin + ex * ex
                if (cost < best) best = cost
            }
        }
        return best
    }

    /** 弹性时间规整（Banded DTW）：消除转角弧度导致的速度相位漂移 */
    private fun bandedDtw(a: FloatArray, b: FloatArray, dpPrevIn: FloatArray, dpCurIn: FloatArray): Float {
        var dpPrev = dpPrevIn; var dpCur = dpCurIn
        for (j in 0 until M) dpPrev[j] = 1e9f
        val ax0 = a[0]; val ay0 = a[1]
        for (j in 0 until min(M, DTW_BAND + 1)) {
            val dx = ax0 - b[2 * j]; val dy = ay0 - b[2 * j + 1]
            val d = sqrt(dx * dx + dy * dy)
            dpPrev[j] = if (j == 0) d else dpPrev[j - 1] + d
        }
        for (i in 1 until M) {
            for (j in 0 until M) dpCur[j] = 1e9f
            val j0 = max(0, i - DTW_BAND)
            val j1 = min(M - 1, i + DTW_BAND)
            val ax = a[2 * i]; val ay = a[2 * i + 1]
            for (j in j0..j1) {
                val dx = ax - b[2 * j]; val dy = ay - b[2 * j + 1]
                val cost = sqrt(dx * dx + dy * dy)
                var best = dpPrev[j]
                if (j > j0 && dpCur[j - 1] < best) best = dpCur[j - 1]
                if (j > 0 && dpPrev[j - 1] < best) best = dpPrev[j - 1]
                dpCur[j] = best + cost
            }
            val t = dpPrev; dpPrev = dpCur; dpCur = t
        }
        return dpPrev[M - 1] / M
    }

    // ---------------------------------------------------------------- decoding

    private class Coarse(val id: Int, val ideal: IdealPath, val endPen: Float, val coarseScore: Float)

    /** 调试：轨迹依次经过的键（去重） */
    internal fun debugKeysAlong(xy: FloatArray, n: Int, g: Geometry): String = buildString {
        for (i in 0 until n) {
            var best = -1; var bd = Float.MAX_VALUE
            for (k in 0 until 26) {
                if (!g.present[k]) continue
                val dx = g.cx[k] - xy[2 * i]; val dy = g.cy[k] - xy[2 * i + 1]
                val d = dx * dx + dy * dy
                if (d < bd) { bd = d; best = k }
            }
            if (best >= 0 && (isEmpty() || last() != 'a' + best)) append('a' + best)
        }
    }

    /** 调试：拐点读出的键（起点 + 拐点 + 终点） */
    internal fun debugTurns(xy: FloatArray, n: Int, g: Geometry): String {
        val pts = FloatArray(2 * n) { xy[it] / g.keyW }
        val t = observedTurnKeys(pts, n, g, g.hRatio) ?: return "-"
        return String(CharArray(t.keys.size) { 'a' + t.keys[it] })
    }

    fun decode(xy: FloatArray, n: Int, g: Geometry, mode: Mode, limit: Int = 5): List<Result> {
        val dict = when (mode) {
            Mode.Pinyin -> pinyin
            Mode.Flypy -> flypyDict
            Mode.English -> english
        } ?: return emptyList()
        val main = decodeWithDict(xy, n, g, dict, mode, limit)
        val extra = extraDicts[mode] ?: return main
        val mine = decodeWithDict(xy, n, g, extra, mode, limit)
        if (mine.isEmpty()) return main
        // 同一个编码留有字的那个（「按拐点读出的编码」没有字）
        return (mine + main.filter { m -> mine.none { it.code == m.code } }).sortedByDescending { it.score }.take(limit)
    }

    /** 多语言拉丁词典滑行解码（复用到 a..z 折叠编码，输出带变音的原词） */
    fun decodeLanguage(xy: FloatArray, n: Int, g: Geometry, dictCode: String, limit: Int = 5): List<Result> {
        val dict = extraLangDicts[dictCode] ?: return emptyList()
        return decodeWithDict(xy, n, g, dict, Mode.English, limit)
    }

    private fun decodeWithDict(
        xy: FloatArray,
        n: Int,
        g: Geometry,
        dict: Dict,
        mode: Mode,
        limit: Int
    ): List<Result> {
        if (n < 2) return emptyList()
        val unit = g.keyW
        if (unit <= 0f) return emptyList()
        val h = g.hRatio

        val pts = FloatArray(2 * n) { xy[it] / unit }
        val gLen = pathLength(pts, n)
        if (gLen < 0.25f) return emptyList()

        val gs = resample(pts, n)
        val gn = normalize(gs, 1.5f)
        var gx0 = Float.MAX_VALUE; var gx1 = -Float.MAX_VALUE
        var gy0 = Float.MAX_VALUE; var gy1 = -Float.MAX_VALUE
        for (i in 0 until n) {
            val px = pts[2 * i]; val py = pts[2 * i + 1]
            if (px < gx0) gx0 = px; if (px > gx1) gx1 = px
            if (py < gy0) gy0 = py; if (py > gy1) gy1 = py
        }
        gx0 -= 1.7f; gx1 += 1.7f
        gy0 -= 1.7f * h; gy1 += 1.7f * h

        val sx0 = pts[0]; val sy0 = pts[1]
        val ex0 = pts[2 * n - 2]; val ey0 = pts[2 * n - 1]
        val starts = IntArray(26); val startD2 = FloatArray(26); var sCnt = 0
        val ends = IntArray(26); val endD2 = FloatArray(26); var eCnt = 0
        for (k in 0 until 26) {
            if (!g.present[k]) continue
            val dsx = g.normCx[k] - sx0
            val dsy = (g.normCy[k] - sy0) / h
            val d2s = dsx * dsx + dsy * dsy
            if (d2s <= NEAR * NEAR) { starts[sCnt] = k; startD2[sCnt] = d2s; sCnt++ }
            val dex = g.normCx[k] - ex0
            val dey = (g.normCy[k] - ey0) / h
            val d2e = dex * dex + dey * dey
            if (d2e <= NEAR * NEAR) { ends[eCnt] = k; endD2[eCnt] = d2e; eCnt++ }
        }

        val dpCur = FloatArray(M)
        val dpNext = FloatArray(M)
        val w = this.w
        val coarseLimit = w.coarseLimit
        val coarseHeap = PriorityQueue<Coarse>(coarseLimit + 1, compareBy { it.coarseScore })

        // Pass 1: fast bounding box + length + coarse trace coverage + monotonic alignment
        for (si in 0 until sCnt) {
            val sK = starts[si]
            val d2s = startD2[si]
            for (ei in 0 until eCnt) {
                val eK = ends[ei]
                val ids = dict.index[sK * 26 + eK] ?: continue
                val endPen = d2s + endD2[ei]
                for (id in ids) {
                    val code = dict.codes[id]
                    val ideal = g.cache[code] ?: buildIdealPath(code, g)?.also { g.putCache(code, it) } ?: continue
                    val iLen = ideal.iLen
                    if (iLen > 1.90f * gLen + 1.4f || iLen < 0.42f * gLen - 1.2f) continue
                    if (ideal.minX < gx0 || ideal.maxX > gx1 || ideal.minY < gy0 || ideal.maxY > gy1) continue
                    val L = ideal.keys.size
                    val lenRatio = abs(iLen - gLen) / max(gLen, 1.5f)
                    // 上界剪枝：其余各项都 ≤ 0，堆满且上界都进不了堆就不必算轨迹误差和单调对齐
                    if (coarseHeap.size >= coarseLimit &&
                        -1.8f * endPen - 1.8f * lenRatio * lenRatio + w.coarseFreq * dict.prior(id) <= coarseHeap.peek()!!.coarseScore
                    ) continue
                    val traceCoarse = traceToIdealErr(gs, ideal.kpts, L, step = 2)
                    if (traceCoarse > 1.35f) continue
                    val mono = monotonicMiss(ideal.kpts, L, gs, h, 0.30f, dpCur, dpNext)
                    val avgMono = mono / max(L - 1, 1)
                    val score1 = -2.2f * avgMono - 2.4f * traceCoarse * traceCoarse - 1.8f * endPen - 1.8f * lenRatio * lenRatio + w.coarseFreq * dict.prior(id)
                    if (coarseHeap.size < coarseLimit) {
                        coarseHeap.add(Coarse(id, ideal, endPen, score1))
                    } else if (score1 > coarseHeap.peek()!!.coarseScore) {
                        coarseHeap.poll()
                        coarseHeap.add(Coarse(id, ideal, endPen, score1))
                    }
                }
            }
        }

        // 手指实际的拐点：拐了几次、在哪里拐（Gboard 式：拐点必须是词里的键）
        // 目前只用于小鹤双拼（按真实轨迹校准过）；全拼 / 英文的编码里直线路过的字母很多，还没有真实数据
        val turnRules = mode == Mode.Flypy
        val obsTurns = if (turnRules && (w.turnCount > 0f || w.turnPos > 0f)) observedTurnKeys(pts, n, g, h) else null

        // Pass 2: high-precision Banded DTW + Full trace coverage + Monotonic key alignment
        val fineHeap = PriorityQueue<Result>(limit + 1, compareBy { it.score })
        val freqW = when (mode) {
            Mode.Flypy -> w.freqFlypy
            Mode.Pinyin -> w.freqPinyin
            Mode.English -> w.freqEnglish
        }
        for (c in coarseHeap) {
            val ideal = c.ideal
            val L = ideal.keys.size
            val dtwLoc = bandedDtw(gs, ideal.us, dpCur, dpNext)
            val dtwShp = bandedDtw(gn, ideal.un, dpCur, dpNext)
            val traceErr = traceToIdealErr(gs, ideal.soft, L, step = 1)
            val missAvg = monotonicMiss(ideal.kpts, L, gs, h, 0.45f, dpCur, dpNext) / max(L - 1, 1)

            var chordDev = 0f
            if (L == 2 && gLen > 1.8f) {
                val ax = ideal.kpts[0]; val ay = ideal.kpts[1]
                val bx = ideal.kpts[2]; val by = ideal.kpts[3]
                var maxD2 = 0f
                var gi = 0
                while (gi < M) {
                    val d2 = pointToSegDist2(gs[2 * gi], gs[2 * gi + 1], ax, ay, bx, by)
                    if (d2 > maxD2) maxD2 = d2
                    gi += 2
                }
                val maxD = sqrt(maxD2)
                if (maxD > 0.65f) chordDev = 4.0f * (maxD - 0.65f) * (maxD - 0.65f)
            }
            val iLen = max(ideal.iLen, 0.5f)
            val lenMis = max(gLen / iLen, iLen / max(gLen, 0.5f)) - 1.0f
            val a = dtwLoc / 0.50f
            val b = dtwShp / 0.17f
            val rawCode = dict.codes[c.id]
            // 抑制“多键叠在两键上”造成的伪2键词（如 ddde 带的 / uuuh 书上 / niii 你吃 抢占 de 的 / uh 上 / ni 你）
            val repeatPen = if (mode != Mode.English) {
                val repeats = rawCode.length - L
                when {
                    L == 2 && rawCode.length >= 4 -> 4.5f
                    repeats > 0 -> 0.85f * repeats
                    else -> 0f
                }
            } else 0f
            var turnPen = 0f
            if (obsTurns != null) {
                val it = ideal.turnX.size
                val ot = obsTurns.cx.size
                val diff = it - ot
                turnPen += w.turnCount * (if (diff > 0) diff.toFloat() else -0.6f * diff)
                if (diff == 0 && it > 0 && w.turnPos > 0f) {
                    var e = 0f
                    for (t in 0 until it) {
                        val ix = ideal.turnX[t]; val iy = ideal.turnY[t]
                        fun d2(x: Float, y: Float): Float { val dx = ix - x; val dy = (iy - y) / h; return dx * dx + dy * dy }
                        var d = d2(obsTurns.cx[t], obsTurns.cy[t])
                        if (obsTurns.sharp[t]) {
                            for (q in 0 until OVERSHOOT_PTS) {
                                d = min(d, d2(obsTurns.px[OVERSHOOT_PTS * t + q], obsTurns.py[OVERSHOOT_PTS * t + q]))
                            }
                        }
                        e += min(d, 4f)
                    }
                    turnPen += w.turnPos * e / it
                }
            }
            // 直线路过的中间键：不是拐点的中间字母越多，越像「碰巧沿路经过」的长词
            val freeKeys = if (turnRules) (L - 2 - ideal.turnX.size).coerceAtLeast(0) else 0
            val score = -w.loc * a * a - w.shp * b * b - w.trace * traceErr * traceErr - w.miss * missAvg -
                w.end * c.endPen - w.len * lenMis * lenMis - chordDev - repeatPen + freqW * dict.prior(c.id) - turnPen -
                w.free * freeKeys

            if (fineHeap.size < limit) fineHeap.add(Result(rawCode, dict.outputs[c.id], score))
            else if (score > fineHeap.peek()!!.score) {
                fineHeap.poll(); fineHeap.add(Result(dict.codes[c.id], dict.outputs[c.id], score))
            }
        }
        val sorted = fineHeap.sortedByDescending { it.score }.toMutableList()

        // 小鹤双拼：按轨迹的起点、拐点、终点直接读出一串键（例如 u→f→l→e 读出 ufle），
        // 词典里没有、或词典候选都贴合得不好时，把它交给 Rime 自己组词（ufle → 神了）
        if (mode == Mode.Flypy) {
            val literal = literalFlypyCode(observedTurnKeys(pts, n, g, h), dict)
            if (literal != null && sorted.none { it.code == literal } && dict.codeToIdx?.containsKey(literal) != true) {
                val ideal = g.cache[literal] ?: buildIdealPath(literal, g)?.also { g.putCache(literal, it) }
                if (ideal != null) {
                    val L = ideal.keys.size
                    val dtwLoc = bandedDtw(gs, ideal.us, dpCur, dpNext)
                    val dtwShp = bandedDtw(gn, ideal.un, dpCur, dpNext)
                    val traceErr = traceToIdealErr(gs, ideal.soft, L, step = 1)
                    val missAvg = monotonicMiss(ideal.kpts, L, gs, h, 0.45f, dpCur, dpNext) / max(L - 1, 1)
                    val iLen = max(ideal.iLen, 0.5f)
                    val lenMis = max(gLen / iLen, iLen / max(gLen, 0.5f)) - 1.0f
                    val a = dtwLoc / 0.50f
                    val b = dtwShp / 0.17f
                    val k0 = ideal.keys[0]; val k1 = ideal.keys[L - 1]
                    val dsx = g.normCx[k0] - sx0; val dsy = (g.normCy[k0] - sy0) / h
                    val dex = g.normCx[k1] - ex0; val dey = (g.normCy[k1] - ey0) / h
                    val endPen = dsx * dsx + dsy * dsy + dex * dex + dey * dey
                    val score = -w.loc * a * a - w.shp * b * b - w.trace * traceErr * traceErr - w.miss * missAvg -
                        w.end * endPen - w.len * lenMis * lenMis + freqW * w.literal
                    // 只在它胜过所有词典候选时采用（输出留空：真正的字由 Rime 根据编码给出）
                    if (sorted.isEmpty() || score > sorted[0].score) {
                        sorted.add(0, Result(literal, "", score))
                        if (sorted.size > limit) sorted.removeAt(sorted.size - 1)
                    }
                }
            }
        }
        return sorted
    }

    /** 词典外的「按拐点读出的编码」的先验：低于词典里最冷门的单字，只有词典候选都明显不贴合时才会胜出 */
    private const val LITERAL_PRIOR = 7.0f
    /** 每份键盘几何的理想路径缓存上限（单条约 150 字节，懒算的部分只给少数候选） */
    private const val CACHE_MAX = 40_000
    /** 急转时往回看几个点（每个约 0.36 键宽）：2 个 ≈ 0.7 键宽；再多会把折返点前一个键也认成拐点（神了 → 深刻） */
    private const val OVERSHOOT_PTS = 2

    /**
     * 从轨迹读出「起点键 + 各个明显拐点（≥ 45°）的键 + 终点键」，同一个键上连续的只算一次。
     * @param pts 以键宽为单位的原始轨迹
     */
    /** 轨迹上的拐点：keys 为起点键 + 拐点键 + 终点键（去重），cx / cy 为中间各拐点的坐标（键宽为单位） */
    /**
     * keys：起点 + 各拐点 + 终点的键（去重）；cx/cy：中间各拐点坐标；
     * px/py：急转（> 100°，常见于折返）时拐点前约 0.4 / 0.7 键宽处的点 —— 手指折返时会冲过头，
     * 想按的键往往在拐点之前（「神了」u→f 折返时冲到 d）
     */
    internal class Turns(
        val keys: IntArray, val cx: FloatArray, val cy: FloatArray,
        val sharp: BooleanArray, val px: FloatArray, val py: FloatArray
    )

    private fun observedTurnKeys(pts: FloatArray, n: Int, g: Geometry, h: Float): Turns? {
        val total = pathLength(pts, n)
        if (total < 0.9f) return null
        // 按弧长每 0.12 键宽取一个点
        val step = 0.12f
        val m = (total / step).toInt().coerceIn(8, 600)
        val rs = FloatArray(2 * m)
        run {
            rs[0] = pts[0]; rs[1] = pts[1]
            val seg = total / (m - 1)
            var k = 1; var acc = 0f
            var px = pts[0]; var py = pts[1]
            var i = 1
            while (i < n && k < m) {
                val qx = pts[2 * i]; val qy = pts[2 * i + 1]
                val d = hypot(qx - px, qy - py)
                if (d > 0f && acc + d >= seg) {
                    val t = (seg - acc) / d
                    px += t * (qx - px); py += t * (qy - py)
                    rs[2 * k] = px; rs[2 * k + 1] = py
                    k++; acc = 0f
                } else {
                    acc += d; px = qx; py = qy; i++
                }
            }
            while (k < m) { rs[2 * k] = pts[2 * n - 2]; rs[2 * k + 1] = pts[2 * n - 1]; k++ }
        }
        // 每个点前后各约 0.36 键宽的方向夹角
        val win = 3
        val angle = FloatArray(m)
        for (i in win until m - win) {
            val ax = rs[2 * i] - rs[2 * (i - win)]; val ay = (rs[2 * i + 1] - rs[2 * (i - win) + 1]) / h
            val bx = rs[2 * (i + win)] - rs[2 * i]; val by = (rs[2 * (i + win) + 1] - rs[2 * i + 1]) / h
            val la = hypot(ax, ay); val lb = hypot(bx, by)
            if (la < 1e-4f || lb < 1e-4f) continue
            val cos = ((ax * bx + ay * by) / (la * lb)).coerceIn(-1f, 1f)
            angle[i] = Math.toDegrees(kotlin.math.acos(cos).toDouble()).toFloat()
        }
        // 夹角超过 45° 的一段里取最大的那个点
        val cornerIdx = ArrayList<Int>()
        var i = win
        while (i < m - win) {
            if (angle[i] >= w.turnDeg) {
                var best = i
                var j = i
                while (j < m - win && angle[j] >= w.turnDeg) { if (angle[j] > angle[best]) best = j; j++ }
                cornerIdx.add(best)
                i = j
            } else i++
        }
        if (cornerIdx.size > 12) return null

        fun nearestKey(x: Float, y: Float): Int {
            var bestK = -1; var bestD = Float.MAX_VALUE
            for (k in 0 until 26) {
                if (!g.present[k]) continue
                val dx = g.normCx[k] - x; val dy = (g.normCy[k] - y) / h
                val d = dx * dx + dy * dy
                if (d < bestD) { bestD = d; bestK = k }
            }
            return bestK
        }
        val keys = ArrayList<Int>(cornerIdx.size + 2)
        keys.add(nearestKey(rs[0], rs[1]))
        cornerIdx.forEach { keys.add(nearestKey(rs[2 * it], rs[2 * it + 1])) }
        keys.add(nearestKey(rs[2 * m - 2], rs[2 * m - 1]))
        if (keys.any { it < 0 }) return null
        val dedup = ArrayList<Int>(keys.size)
        keys.forEach { if (dedup.isEmpty() || dedup.last() != it) dedup.add(it) }
        if (dedup.size < 2) return null
        val nc = cornerIdx.size
        val sharp = BooleanArray(nc) { angle[cornerIdx[it]] > 100f }
        val px = FloatArray(OVERSHOOT_PTS * nc); val py = FloatArray(OVERSHOOT_PTS * nc)
        for (t in 0 until nc) {
            val ci = cornerIdx[t]
            for (q in 0 until OVERSHOOT_PTS) {
                val j = (ci - (q + 1) * 3).coerceAtLeast(0)
                px[OVERSHOOT_PTS * t + q] = rs[2 * j]; py[OVERSHOOT_PTS * t + q] = rs[2 * j + 1]
            }
        }
        return Turns(
            dedup.toIntArray(),
            FloatArray(nc) { rs[2 * cornerIdx[it]] },
            FloatArray(nc) { rs[2 * cornerIdx[it] + 1] },
            sharp, px, py
        )
    }

    /** 小鹤双拼：拐点读出的键数是偶数、且每两键都是合法音节时，当作一个编码 */
    private fun literalFlypyCode(turns: Turns?, dict: Dict): String? {
        val valid = dict.validSyllables ?: return null
        val sig = turns?.keys
        if (sig == null || sig.size < 2 || sig.size % 2 != 0) return null
        val code = String(CharArray(sig.size) { ('a' + sig[it]) })
        for (p in code.indices step 2) if (code.substring(p, p + 2) !in valid) return null
        return code
    }
}
