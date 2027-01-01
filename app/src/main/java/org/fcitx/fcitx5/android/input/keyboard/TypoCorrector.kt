/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 邻键容错纠错（小鹤双拼 / 雾凇全拼；概率空间模型 + 词频先验 + 用户触摸习惯自适应）
 *
 * 思路参考触屏键盘的统计解码（Goodman 2002、Weir et al. CHI 2014、VelociTap CHI 2015、Gboard 空间模型）：
 *   P(词 | 触点序列) ∝ P(词) · Π P(触点_i | 键_i)
 * 其中 P(触点 | 键) 取以「键中心 + 用户个人偏移」为均值的二维高斯分布；
 * 小鹤双拼每两键一个音节，候选音节必须是合法的小鹤键对，从而把搜索空间压得很小，
 * 可以同时纠正一个词里的多处误触（如 `gige`/`gihe` → `guge` 谷歌）。
 * 全拼没有固定的两键一音节，改为逐字母束搜索，并用排好序的词典编码做前缀剪枝（`zhongguo` 类长编码也能纠）。
 * 用户每次确认上屏后，用实际落点在线更新每个键的平均偏移（EMA），越用越贴合个人手感。
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import org.fcitx.fcitx5.android.core.CandidateWord
import timber.log.Timber
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object TypoCorrector {

    /** 当前方案：小鹤双拼或全拼（与 GlideTyping 共用词典） */
    @Volatile
    var mode: GlideTyping.Mode = GlideTyping.Mode.Flypy
        private set

    /** [hit] 是手指实际落在的键；和 [ch] 不同说明这个字母是「盲打纠正」猜的 */
    data class Tap(val ch: Char, val gx: Float, val gy: Float, val hit: Char = ch)

    data class Suggestion(
        val word: String,
        val code: String,
        val promotePrimary: Boolean,
        val score: Float
    )

    // ------------------------------------------------------------------ spatial model

    /** 触点散布标准差（单位：键宽 / 键高）；取自触屏键盘实验的典型值并略放宽 */
    internal const val SIGMA_X = 0.30f
    internal const val SIGMA_Y = 0.27f

    /** 只考虑离触点不太远的键：对数似然比最佳键差不超过该值（约 2.8σ） */
    private const val MAX_TAP_DROP = 4.0f

    /** 无效串置顶允许的最大空间似然落差 */
    private const val MAX_PROMOTE_DROP = 9f

    /** 小屏单点邻键兜底允许相对「邻键中心距」多出的额外偏移（与横向邻键在 9f 下的容差一致） */
    private const val MAX_NEIGHBOR_EXTRA_DROP = 3.45f

    /** 上下排邻键超出该值时单调压缩到 MAX_PROMOTE_DROP 内，保留近键优先顺序 */
    private const val NEIGHBOR_COMPRESS_START = 8.5f

    /** 词频先验权重：freq 为 GlideTyping 词典中的对数尺度先验 */
    internal const val FREQ_WEIGHT = 0.55f

    private const val MAX_PAIRS_PER_SYLLABLE = 8

    // 决策阈值（单位：对数似然）；由 TapCorrectionBenchmarkTest 离线评估得出
    internal var SENTENCE_PRIOR = 9.0f
    internal var INSERT_MAX_DROP = 4.5f
    internal var INSERT_MIN_RATIO = -0.5f
    internal var PROMOTE_MAX_DROP = 2.5f
    internal var PROMOTE_MIN_RATIO = 2.0f
    /** 原串里有猜出来的字母时，整词比原串更可能就顶到首位（由 CombinedCorrectionBenchmarkTest 离线评估得出） */
    internal var GUESSED_MIN_RATIO = 0f

    // 标准 QWERTY 默认中心点（当未拿到动态 Geometry 时兜底），单位为按键宽/高网格
    private val defaultGx = FloatArray(26)
    private val defaultGy = FloatArray(26)

    init {
        val rows = arrayOf(
            Triple("qwertyuiop", 0.5f, 0.5f),
            Triple("asdfghjkl", 1.0f, 1.5f),
            Triple("zxcvbnm", 2.0f, 2.5f)
        )
        for ((letters, startX, rowY) in rows) {
            letters.forEachIndexed { idx, ch ->
                val i = ch - 'a'
                defaultGx[i] = startX + idx
                defaultGy[i] = rowY
            }
        }
    }

    // 用户个人触摸偏移（每个键的平均落点 - 键中心，单位：键宽/键高），在线学习
    private val offX = FloatArray(26)
    private val offY = FloatArray(26)
    // 累计学习过的输入次数（每次上屏算一次），只用于设置页展示
    private var learnedTotal = 0
    private var prefs: android.content.SharedPreferences? = null
    private const val PREFS = "ifb_touch_model"
    private const val PREFS_KEY = "offsets_v1"
    private const val PREFS_SAMPLES = "samples_v1"
    private const val PREFS_UPDATED_AT = "updated_at_v1"
    private const val PREFS_RESET_AT = "reset_at_v1"
    private const val PREFS_REMOTE_SYNCED_AT = "remote_synced_at_v1"
    private const val LEARN_RATE = 0.06f
    private const val MAX_OFFSET = 0.32f

    private const val MAX_TAPS = 16
    private val taps = ArrayList<Tap>(MAX_TAPS)
    private var lastGeometry: GlideTyping.Geometry? = null
    private var updatedAt = 0L
    private var resetAt = 0L

    @Volatile
    private var reverseDictCache: Pair<GlideTyping.Dict, HashMap<String, MutableList<String>>>? = null

    /** 开着模糊音：fc（好）这类编码对 Rime 是合法的，不能当成打错 */
    @Volatile
    internal var fuzzyEnabled = false

    private fun ensureLoadedFromPrefs(context: Context): android.content.SharedPreferences {
        prefs?.let { return it }
        runCatching {
            fuzzyEnabled = org.fcitx.fcitx5.android.ifboard.RimeFuzzy.loadFromDir(
                org.fcitx.fcitx5.android.ifboard.RimeSchemas.userDir(context),
                org.fcitx.fcitx5.android.ifboard.RimeSchemas.enabled(context)
            ).isNotEmpty()
        }
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        loadOffsets(p.getString(PREFS_KEY, null))
        learnedTotal = p.getInt(PREFS_SAMPLES, 0)
        resetAt = p.getLong(PREFS_RESET_AT, 0L)
        declined.clear()
        p.getString(PREFS_DECLINED, null)?.split(',')?.filterTo(declined) { it.isNotEmpty() }
        updatedAt = p.getLong(PREFS_UPDATED_AT, if (learnedTotal > 0) 1L else 0L)
        return p
    }

    @Synchronized
    fun prepare(context: Context, mode: GlideTyping.Mode) {
        if (mode != this.mode) taps.clear()
        this.mode = mode
        GlideTyping.prepare(context, mode)
        ensureLoadedFromPrefs(context)
    }

    /** 设置页展示用：已学到的每键平均偏移（单位：键宽 / 键高）与累计学习次数 */
    class TouchModelSnapshot(val samples: Int, val offX: FloatArray, val offY: FloatArray)

    @Synchronized
    fun snapshot(context: Context): TouchModelSnapshot {
        ensureLoadedFromPrefs(context)
        return TouchModelSnapshot(learnedTotal, offX.copyOf(), offY.copyOf())
    }

    /** 清空已学到的触摸习惯（内存与本机存储） */
    @Synchronized
    fun resetTouchModel(context: Context) {
        resetOffsets()
        learnedTotal = 0
        declined.clear()
        val now = System.currentTimeMillis()
        updatedAt = now
        resetAt = now
        val p = ensureLoadedFromPrefs(context)
        runCatching {
            p.edit()
                .remove(PREFS_KEY)
                .remove(PREFS_DECLINED)
                .putInt(PREFS_SAMPLES, 0)
                .putLong(PREFS_UPDATED_AT, now)
                .putLong(PREFS_RESET_AT, now)
                .apply()
        }.onFailure { Timber.w(it, "reset touch model failed") }
    }

    internal fun loadOffsets(s: String?) {
        val parts = s?.split(',') ?: return
        if (parts.size != 52) return
        for (i in 0 until 26) {
            offX[i] = parts[i].toFloatOrNull()?.coerceIn(-MAX_OFFSET, MAX_OFFSET) ?: 0f
            offY[i] = parts[26 + i].toFloatOrNull()?.coerceIn(-MAX_OFFSET, MAX_OFFSET) ?: 0f
        }
    }

    internal fun dumpOffsets(): String =
        (offX.asList() + offY.asList()).joinToString(",") { "%.4f".format(java.util.Locale.ROOT, it) }

    @Synchronized
    internal fun resetOffsets() {
        offX.fill(0f); offY.fill(0f)
    }

    @Synchronized
    fun recordTap(ch: Char, rawX: Float, rawY: Float, g: GlideTyping.Geometry?, hit: Char = ch) {
        val lower = ch.lowercaseChar()
        if (lower !in 'a'..'z') return
        if (g != null && g.keyW > 0f && g.keyH > 0f) {
            lastGeometry = g
        }
        val geom = g ?: lastGeometry
        if (taps.size >= MAX_TAPS) taps.removeAt(0)
        val ki = lower - 'a'
        val (gx, gy) = if (geom != null && geom.keyW > 0f && geom.keyH > 0f && !rawX.isNaN() && !rawY.isNaN()) {
            (rawX / geom.keyW) to (rawY / geom.keyH)
        } else {
            // 没有真实落点：当作正中按下，不触发纠错
            (centerX(ki, geom) + offX[ki]) to (centerY(ki, geom) + offY[ki])
        }
        taps.add(Tap(lower, gx, gy, hit.lowercaseChar().takeIf { it in 'a'..'z' } ?: lower))
    }

    /** 测试用：切换方案（不加载词典、不读写存储） */
    @Synchronized
    internal fun setModeForTest(mode: GlideTyping.Mode) {
        this.mode = mode
        taps.clear()
        promoted = null
    }

    /** 测试用：直接写入网格坐标系下的触点 */
    @Synchronized
    internal fun recordGridTap(ch: Char, gx: Float, gy: Float, g: GlideTyping.Geometry?) {
        if (g != null) lastGeometry = g
        taps.add(Tap(ch, gx, gy))
    }

    @Synchronized
    fun popLast() {
        if (taps.isNotEmpty()) taps.removeAt(taps.lastIndex)
    }

    @Synchronized
    fun clear() {
        taps.clear()
        promoted = null
    }

    // ------------------------------------------------------------------ 用户否掉的纠正

    /** 测试用可替换的隐私模式判断；默认直连 PrivateMode.active */
    internal var isPrivateMode: () -> Boolean = { org.fcitx.fcitx5.android.ifboard.PrivateMode.active }

    /** 测试用：清空已否决纠正记录 */
    @Synchronized
    internal fun resetDeclinedForTest() {
        declined.clear()
        promoted = null
    }

    /** 刚才自动顶到首位的纠正：打的什么 → 改成了什么 */
    private var promoted: Pair<String, Suggestion>? = null

    /** 顶上去却没被要的纠正；再遇到就只放在第二位，不再抢首位 */
    private val declined = LinkedHashSet<String>()
    private const val PREFS_DECLINED = "declined_v1"
    private const val MAX_DECLINED = 200

    private fun declinedKey(typed: String, code: String) = "${mode.name}:$typed>$code"

    private fun rememberDeclined(typed: String, word: String) {
        val (t, s) = promoted ?: return
        promoted = null
        if (isPrivateMode() || t != typed || s.word == word) return
        val key = declinedKey(t, s.code)
        declined.remove(key)
        declined.add(key)
        while (declined.size > MAX_DECLINED) declined.remove(declined.first())
        prefs?.edit()?.putString(PREFS_DECLINED, declined.joinToString(","))?.apply()
    }

    /** 选中了 Rime 自己的候选：优先反查词典真实编码以兼容 Rime 自带纠错，再退回合法音节直学 */
    @Synchronized
    fun onEngineCandidateSelected(word: String) {
        if (word.isEmpty() || taps.isEmpty()) return
        if (mode == GlideTyping.Mode.Pinyin) {
            val dict = GlideTyping.dictFor(GlideTyping.Mode.Pinyin)
            val matched = findBestMatchingCode(word, taps.size, dict)
            val typed = typedNow()
            val codeToLearn = matched ?: typed.takeIf { pinyinSyllableCount(it) == word.length }
            rememberDeclined(typed, word)
            if (codeToLearn != null) {
                learn(codeToLearn)
                if (!isPrivateMode()) GlideLearner.onTyped(mode, codeToLearn, word)
            }
            taps.clear()
            return
        }
        val drop = word.length * 2
        if (drop <= taps.size) {
            val dict = GlideTyping.flypyDict
            val matched = findBestMatchingCode(word, drop, dict)
            val codeToLearn = matched ?: typedPrefixIfValidFlypy(drop)
            if (drop == taps.size) rememberDeclined(typedNow(), word)
            if (codeToLearn != null) {
                learn(codeToLearn)
                if (!isPrivateMode()) GlideLearner.onTyped(mode, codeToLearn, word)
            }
        }
        if (drop >= taps.size) {
            taps.clear()
        } else {
            repeat(drop) { taps.removeAt(0) }
        }
    }

    /** 选中了纠错词条：按纠正后的编码学习（这是最有价值的样本：用户真实的偏差方向） */
    @Synchronized
    fun onCorrectionSelected(code: String) {
        promoted = null
        if (code.length == taps.size) learn(code)
        if (code.isNotEmpty() && !isPrivateMode()) {
            declined.remove(declinedKey(typedNow(), code))
            GlideTyping.dictFor(mode)?.let { d -> d.codeToIdx?.get(code)?.let { GlideLearner.onTyped(mode, code, d.outputs[it]) } }
        }
        taps.clear()
    }

    /** 空格直接上屏 Rime 首选前调用 */
    @Synchronized
    fun onLiteralCommitted() {
        promoted = null
        if (mode == GlideTyping.Mode.Pinyin) {
            val typed = typedNow()
            if (taps.size >= 2 && pinyinSyllableCount(typed) > 0) learn(typed)
            taps.clear()
            return
        }
        if (taps.size in 2..MAX_TAPS && taps.size % 2 == 0 && literalAllValid()) {
            learn(typedNow())
        }
        taps.clear()
    }

    private fun typedPrefixIfValidFlypy(len: Int): String? {
        if (len <= 0 || len > taps.size || len % 2 != 0) return null
        val valid = GlideTyping.flypyDict?.validSyllables ?: return null
        val sb = StringBuilder(len)
        for (k in 0 until len / 2) {
            val syl = "${taps[2 * k].ch}${taps[2 * k + 1].ch}"
            if (syl !in valid) return null
            sb.append(syl)
        }
        return sb.toString()
    }

    private fun reverseMap(dict: GlideTyping.Dict): HashMap<String, MutableList<String>> {
        reverseDictCache?.let { if (it.first === dict) return it.second }
        val map = HashMap<String, MutableList<String>>(dict.outputs.size)
        for (i in dict.outputs.indices) {
            map.getOrPut(dict.outputs[i]) { ArrayList(1) }.add(dict.codes[i])
        }
        reverseDictCache = dict to map
        return map
    }

    private fun findBestMatchingCode(word: String, len: Int, dict: GlideTyping.Dict?): String? {
        if (dict == null || len <= 0 || len > taps.size) return null
        val codes = reverseMap(dict)[word] ?: return null
        val geom = lastGeometry
        var bestCode: String? = null
        var bestDist2 = Float.MAX_VALUE
        for (c in codes) {
            if (c.length != len) continue
            var sum2 = 0f
            var valid = true
            for (i in 0 until len) {
                val k = c[i] - 'a'
                if (k !in 0..25) {
                    valid = false
                    break
                }
                val dx = taps[i].gx - centerX(k, geom)
                val dy = taps[i].gy - centerY(k, geom)
                if (abs(dx) > 1.25f || abs(dy) > 1.25f) {
                    valid = false
                    break
                }
                sum2 += dx * dx + dy * dy
            }
            if (valid && sum2 < bestDist2) {
                bestDist2 = sum2
                bestCode = c
            }
        }
        return bestCode
    }

    private fun typedNow() = String(CharArray(taps.size) { taps[it].ch })

    /** 有字母是猜的时，返回手指实际按到的那一串；没有猜过返回 null */
    private fun hitCode(): String? =
        if (taps.none { it.hit != it.ch }) null else String(CharArray(taps.size) { taps[it].hit })

    /**
     * 全拼串能切成几个完整音节；切不开返回 -1。
     * [allowPartialLast] 时允许最后一段只是某个音节的前缀（还在打），这种情况返回 0。
     */
    internal fun pinyinSyllableCount(code: String, allowPartialLast: Boolean = false): Int {
        val syl = GlideTyping.dictFor(GlideTyping.Mode.Pinyin)?.validSyllables ?: return -1
        val n = code.length
        // best[i]: 前 i 个字母最少切成几个完整音节（-1 表示切不开）
        val best = IntArray(n + 1) { -1 }
        best[0] = 0
        for (i in 1..n) {
            for (len in 1..minOf(6, i)) {
                val j = i - len
                if (best[j] >= 0 && code.substring(j, i) in syl) {
                    val c = best[j] + 1
                    if (best[i] < 0 || c < best[i]) best[i] = c
                }
            }
        }
        if (best[n] >= 0) return best[n]
        if (!allowPartialLast) return -1
        val prefixes = pinyinSyllablePrefixes() ?: return -1
        for (j in n - 1 downTo maxOf(0, n - 5)) {
            if (best[j] >= 0 && code.substring(j) in prefixes) return 0
        }
        return -1
    }

    @Volatile
    private var syllablePrefixCache: Pair<Set<String>, HashSet<String>>? = null

    /** 全拼音节的所有真前缀（如 zh / zho / zhon），用来区分"还在打"和"打错了" */
    private fun pinyinSyllablePrefixes(): HashSet<String>? {
        val syl = GlideTyping.dictFor(GlideTyping.Mode.Pinyin)?.validSyllables ?: return null
        syllablePrefixCache?.let { if (it.first === syl) return it.second }
        val out = HashSet<String>(1024)
        for (x in syl) for (k in 1 until x.length) out.add(x.substring(0, k))
        syllablePrefixCache = syl to out
        return out
    }

    private fun literalAllValid(): Boolean {
        val valid = GlideTyping.flypyDict?.validSyllables ?: return false
        if (taps.size % 2 != 0) return false
        for (k in 0 until taps.size / 2) {
            if ("${taps[2 * k].ch}${taps[2 * k + 1].ch}" !in valid) return false
        }
        return true
    }

    private fun learn(code: String) {
        if (isPrivateMode()) return
        val geom = lastGeometry
        val limit = minOf(code.length, taps.size)
        var changed = false
        for (i in 0 until limit) {
            val k = code[i] - 'a'
            if (k !in 0..25) continue
            val dx = taps[i].gx - centerX(k, geom)
            val dy = taps[i].gy - centerY(k, geom)
            // 离谱的落点（很可能不是在按这个键）不参与学习
            if (abs(dx) > 0.9f || abs(dy) > 0.9f) continue
            offX[k] = (offX[k] + LEARN_RATE * (dx - offX[k])).coerceIn(-MAX_OFFSET, MAX_OFFSET)
            offY[k] = (offY[k] + LEARN_RATE * (dy - offY[k])).coerceIn(-MAX_OFFSET, MAX_OFFSET)
            changed = true
        }
        if (!changed) return
        learnedTotal++
        updatedAt = System.currentTimeMillis()
        // 每次都写：apply() 是异步的，开销很小；攒批保存会在重装或进程被杀时丢掉最近的学习结果
        val p = prefs ?: return
        runCatching {
            p.edit()
                .putString(PREFS_KEY, dumpOffsets())
                .putInt(PREFS_SAMPLES, learnedTotal)
                .putLong(PREFS_UPDATED_AT, updatedAt)
                .apply()
        }.onFailure { Timber.w(it, "save touch model failed") }
    }

    // ------------------------------------------------------------------ WebDAV cloud sync

    internal data class SyncPayload(
        val version: Int,
        val updatedAt: Long,
        val resetAt: Long,
        val samples: Int,
        val offX: FloatArray,
        val offY: FloatArray
    )

    enum class SyncMergeOutcome { NO_CHANGE, UPDATED_LOCAL, PUSH_LOCAL }

    internal data class PureMergeResult(
        val outcome: SyncMergeOutcome,
        val merged: SyncPayload,
        val pushNeeded: Boolean
    )

    internal fun serializePayload(p: SyncPayload): String {
        val offsets = (p.offX.asList() + p.offY.asList())
            .joinToString(",") { "%.4f".format(java.util.Locale.ROOT, it.coerceIn(-MAX_OFFSET, MAX_OFFSET)) }
        return kotlinx.serialization.json.buildJsonObject {
            put("version", kotlinx.serialization.json.JsonPrimitive(p.version))
            put("updatedAt", kotlinx.serialization.json.JsonPrimitive(p.updatedAt))
            put("resetAt", kotlinx.serialization.json.JsonPrimitive(p.resetAt))
            put("samples", kotlinx.serialization.json.JsonPrimitive(p.samples))
            put("offsets", kotlinx.serialization.json.JsonPrimitive(offsets))
        }.toString()
    }

    internal fun parsePayload(json: String): SyncPayload? = runCatching {
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject
        val version = (obj["version"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 1
        val uAt = (obj["updatedAt"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: 0L
        val rAt = (obj["resetAt"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: 0L
        val samples = ((obj["samples"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 0).coerceAtLeast(0)
        val rawOffsets = (obj["offsets"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        val x = FloatArray(26)
        val y = FloatArray(26)
        val parts = rawOffsets.split(',')
        if (parts.size == 52) {
            for (i in 0 until 26) {
                x[i] = parts[i].toFloatOrNull()?.coerceIn(-MAX_OFFSET, MAX_OFFSET) ?: 0f
                y[i] = parts[26 + i].toFloatOrNull()?.coerceIn(-MAX_OFFSET, MAX_OFFSET) ?: 0f
            }
        }
        SyncPayload(version, uAt, rAt, samples, x, y)
    }.getOrNull()

    internal fun mergePayloads(
        local: SyncPayload,
        remote: SyncPayload,
        lastSyncedRemoteAt: Long
    ): PureMergeResult {
        // 1. 本机在远端更新之后主动执行过重置，保留重置并通知上传清空云端
        if (local.resetAt > remote.updatedAt && local.samples == 0) {
            return PureMergeResult(SyncMergeOutcome.PUSH_LOCAL, local, pushNeeded = true)
        }
        // 2. 远端在本地更新之后主动执行过重置，同步清空本机
        if (remote.resetAt > local.updatedAt && remote.samples == 0) {
            return PureMergeResult(SyncMergeOutcome.UPDATED_LOCAL, remote, pushNeeded = false)
        }
        // 3. 一方为空、另一方有样本：无损继承非空一方
        if (local.samples == 0 && remote.samples > 0) {
            return PureMergeResult(SyncMergeOutcome.UPDATED_LOCAL, remote, pushNeeded = false)
        }
        if (local.samples > 0 && remote.samples == 0) {
            return PureMergeResult(SyncMergeOutcome.PUSH_LOCAL, local, pushNeeded = true)
        }
        if (local.samples == 0 && remote.samples == 0) {
            return PureMergeResult(SyncMergeOutcome.NO_CHANGE, local, pushNeeded = false)
        }
        // 4. 远端自上次同步后未变化
        if (remote.updatedAt <= lastSyncedRemoteAt) {
            val needPush = local.updatedAt > remote.updatedAt || local.samples > remote.samples
            return PureMergeResult(
                if (needPush) SyncMergeOutcome.PUSH_LOCAL else SyncMergeOutcome.NO_CHANGE,
                local,
                pushNeeded = needPush
            )
        }
        // 5. 本地没有自上次同步以来新增学习（远端单向更新）
        if (local.updatedAt <= lastSyncedRemoteAt) {
            return PureMergeResult(SyncMergeOutcome.UPDATED_LOCAL, remote, pushNeeded = false)
        }
        // 6. 两端各自独立学习：按样本比重加权融合，避免单边被淹没
        val total = (local.samples + remote.samples).coerceAtLeast(1).toFloat()
        val wRemote = (remote.samples.toFloat() / total).coerceIn(0.2f, 0.8f)
        val wLocal = 1f - wRemote
        val mx = FloatArray(26) { i -> (local.offX[i] * wLocal + remote.offX[i] * wRemote).coerceIn(-MAX_OFFSET, MAX_OFFSET) }
        val my = FloatArray(26) { i -> (local.offY[i] * wLocal + remote.offY[i] * wRemote).coerceIn(-MAX_OFFSET, MAX_OFFSET) }
        val merged = SyncPayload(
            version = 1,
            updatedAt = maxOf(local.updatedAt, remote.updatedAt, System.currentTimeMillis()),
            resetAt = maxOf(local.resetAt, remote.resetAt),
            samples = maxOf(local.samples, remote.samples),
            offX = mx,
            offY = my
        )
        return PureMergeResult(SyncMergeOutcome.UPDATED_LOCAL, merged, pushNeeded = true)
    }

    @Synchronized
    fun exportSyncJson(context: Context): String {
        ensureLoadedFromPrefs(context)
        return serializePayload(
            SyncPayload(1, updatedAt, resetAt, learnedTotal, offX.copyOf(), offY.copyOf())
        )
    }

    @Synchronized
    fun lastSyncedRemoteUpdatedAt(context: Context): Long =
        ensureLoadedFromPrefs(context).getLong(PREFS_REMOTE_SYNCED_AT, 0L)

    @Synchronized
    fun markRemoteSynced(context: Context, remoteUpdatedAt: Long) {
        ensureLoadedFromPrefs(context).edit().putLong(PREFS_REMOTE_SYNCED_AT, remoteUpdatedAt).apply()
    }

    /** 合并来自 WebDAV 的触摸习惯 JSON，返回合并结果与（若需回传）要上传的 JSON */
    @Synchronized
    fun mergeFromSyncJson(context: Context, remoteJson: String): Pair<SyncMergeOutcome, String?> {
        val p = ensureLoadedFromPrefs(context)
        val remote = parsePayload(remoteJson) ?: return SyncMergeOutcome.PUSH_LOCAL to exportSyncJson(context)
        val local = SyncPayload(1, updatedAt, resetAt, learnedTotal, offX.copyOf(), offY.copyOf())
        val lastSynced = p.getLong(PREFS_REMOTE_SYNCED_AT, 0L)
        val res = mergePayloads(local, remote, lastSynced)
        if (res.outcome == SyncMergeOutcome.UPDATED_LOCAL) {
            for (i in 0 until 26) {
                offX[i] = res.merged.offX[i]
                offY[i] = res.merged.offY[i]
            }
            learnedTotal = res.merged.samples
            updatedAt = res.merged.updatedAt
            resetAt = res.merged.resetAt
            p.edit().apply {
                if (learnedTotal > 0) putString(PREFS_KEY, dumpOffsets()) else remove(PREFS_KEY)
                putInt(PREFS_SAMPLES, learnedTotal)
                putLong(PREFS_UPDATED_AT, updatedAt)
                putLong(PREFS_RESET_AT, resetAt)
                putLong(PREFS_REMOTE_SYNCED_AT, res.merged.updatedAt)
            }.apply()
        } else if (res.outcome == SyncMergeOutcome.NO_CHANGE) {
            p.edit().putLong(PREFS_REMOTE_SYNCED_AT, maxOf(lastSynced, remote.updatedAt)).apply()
        }
        val jsonToPush = if (res.pushNeeded) serializePayload(res.merged) else null
        return res.outcome to jsonToPush
    }

    private fun centerX(k: Int, g: GlideTyping.Geometry?): Float =
        if (g != null && g.present[k] && g.keyW > 0f && g.keyH > 0f) g.cx[k] / g.keyW else defaultGx[k]

    private fun centerY(k: Int, g: GlideTyping.Geometry?): Float =
        if (g != null && g.present[k] && g.keyW > 0f && g.keyH > 0f) g.cy[k] / g.keyH else defaultGy[k]

    /** ln P(tap | key)（省略常数项） */
    private fun tapLogLik(t: Tap, k: Int, g: GlideTyping.Geometry?): Float {
        val dx = (t.gx - centerX(k, g) - offX[k]) / SIGMA_X
        val dy = (t.gy - centerY(k, g) - offY[k]) / SIGMA_Y
        return -0.5f * (dx * dx + dy * dy)
    }

    /** 像素坐标下的落点似然，含学到的个人偏移；给按下瞬间的选键用 */
    internal fun tapScore(x: Float, y: Float, k: Int, g: GlideTyping.Geometry): Float {
        val dx = ((x - g.cx[k]) / g.keyW - offX[k]) / SIGMA_X
        val dy = ((y - g.cy[k]) / g.keyH - offY[k]) / SIGMA_Y
        return -0.5f * (dx * dx + dy * dy)
    }

    /** 这一串还没上屏的编码里已经打了哪些字母 */
    @Synchronized
    internal fun typedLetters(): String = typedNow()

    private class KeyCand(val k: Int, val ll: Float)
    private class Pair2(val code: String, val ll: Float)
    private class Partial(val code: String, val ll: Float)

    /**
     * 小屏上可能直接点到邻键中心，原来的触点筛选会在查词前排除它。
     * 只在整串无法拼读时额外查一次单点替换，不扩展整棵候选树。
     * 上下排邻键（含交错排）中心距本身接近置顶阈值，按相对中心距的额外偏移放行，
     * 并将有效落差单调压进置顶上限内以保留近键排序。
     */
    private fun neighborCorrections(
        typed: String,
        geometry: GlideTyping.Geometry?,
        literalLl: Float,
        cands: Array<List<KeyCand>>,
        fromIndex: Int = 0,
        toIndexExclusive: Int = typed.length,
        exists: (String) -> Boolean
    ): List<Pair<String, Float>> {
        val start = fromIndex.coerceAtLeast(0)
        val end = toIndexExclusive.coerceAtMost(typed.length)
        if (start >= end) return emptyList()
        val result = ArrayList<Pair<String, Float>>()
        val chars = typed.toCharArray()
        for (i in start until end) {
            val actual = typed[i] - 'a'
            if (actual !in 0..25 || geometry != null && !geometry.present[actual]) continue
            val x = centerX(actual, geometry)
            val y = centerY(actual, geometry)
            val original = tapLogLik(taps[i], actual, geometry)
            val bestLl = cands[i].firstOrNull()?.ll ?: original
            for (k in 0 until 26) {
                if (k == actual || geometry != null && !geometry.present[k]) continue
                val nx = centerX(k, geometry)
                val ny = centerY(k, geometry)
                val dx = nx - x
                val dy = ny - y
                val d2 = dx * dx + dy * dy
                if (d2 > 1.56f) continue
                val ll = tapLogLik(taps[i], k, geometry)
                val drop = original - ll
                val centerDrop = 0.5f * ((dx / SIGMA_X) * (dx / SIGMA_X) + (dy / SIGMA_Y) * (dy / SIGMA_Y))
                val maxDrop = max(MAX_PROMOTE_DROP, centerDrop + MAX_NEIGHBOR_EXTRA_DROP)
                if (bestLl - ll <= MAX_TAP_DROP || drop > maxDrop) continue
                val effectiveDrop = if (drop <= NEIGHBOR_COMPRESS_START || maxDrop <= NEIGHBOR_COMPRESS_START) {
                    min(drop, MAX_PROMOTE_DROP)
                } else {
                    NEIGHBOR_COMPRESS_START +
                        (MAX_PROMOTE_DROP - NEIGHBOR_COMPRESS_START) * (drop - NEIGHBOR_COMPRESS_START) /
                        (maxDrop - NEIGHBOR_COMPRESS_START)
                }
                chars[i] = 'a' + k
                val code = String(chars)
                if (exists(code)) result.add(code to literalLl - effectiveDrop)
            }
            chars[i] = typed[i]
        }
        return result
    }

    /** 每个触点的可能键（按似然降序） */
    private fun keyCandidates(t: Tap, g: GlideTyping.Geometry?): List<KeyCand> {
        val all = ArrayList<KeyCand>(8)
        var best = -Float.MAX_VALUE
        for (k in 0 until 26) {
            if (g != null && !g.present[k]) continue
            val ll = tapLogLik(t, k, g)
            if (ll > best) best = ll
            all.add(KeyCand(k, ll))
        }
        return all.filter { it.ll >= best - MAX_TAP_DROP }.sortedByDescending { it.ll }
    }

    /**
     * 基于当前按键序列与触摸落点计算邻键纠错建议。
     * 原串含非法音节（或 Rime 首选没能覆盖全部音节）时，最佳纠错直接顶到首位，最多给 4 个；
     * 原串本身合法时只在明显更可能的情况下插到第 2 位，最多 2 个。
     */
    @Synchronized
    fun suggest(rimeCandidates: Array<CandidateWord>, g: GlideTyping.Geometry? = null): List<Suggestion> =
        // 正好是导入词库里的编码（小鹤音形的 aaod）：不是打错的拼音
        (if (org.fcitx.fcitx5.android.ifboard.UserDicts.isUserCode(typedNow())) emptyList()
        else if (mode == GlideTyping.Mode.Pinyin) suggestPinyin(rimeCandidates, g) else suggestFlypy(rimeCandidates, g))
            .also { list -> promoted = list.firstOrNull()?.takeIf { it.promotePrimary }?.let { typedNow() to it } }

    private fun suggestFlypy(rimeCandidates: Array<CandidateWord>, g: GlideTyping.Geometry?): List<Suggestion> {
        val dict = GlideTyping.flypyDict ?: return emptyList()
        val codeToIdx = dict.codeToIdx ?: return emptyList()
        val validSyl = dict.validSyllables ?: return emptyList()
        val geom = g ?: lastGeometry
        val n = taps.size
        // 小鹤双拼按 2 键一字组合；只在 2 / 4 / 6 / 8 个完整音节处触发
        if (n !in listOf(2, 4, 6, 8)) return emptyList()

        val typed = buildString(n) { taps.forEach { append(it.ch) } }
        var invalidSylIdx = -1
        var invalidSylCount = 0
        for (k in 0 until n / 2) {
            if (typed.substring(2 * k, 2 * k + 2) !in validSyl) {
                if (invalidSylIdx < 0) invalidSylIdx = k
                invalidSylCount++
            }
        }
        val hasInvalidSyllable = invalidSylCount > 0
        // 单字(2键)仅当音节本身非法时才尝试纠错，避免正常单字被干扰
        val hitCode = hitCode()
        if (n == 2 && !hasInvalidSyllable && hitCode == null) return emptyList()

        val expectedChars = n / 2
        val topText = rimeCandidates.firstOrNull()?.text.orEmpty()
        val topCjkCount = topText.count { it.code in 0x4E00..0x9FFF }
        val rimeTopIncomplete = rimeCandidates.isEmpty() || topCjkCount < expectedChars
        val fuzzyCovered = fuzzyEnabled && !rimeTopIncomplete
        val promotePrimary = (hasInvalidSyllable && !fuzzyCovered) || rimeTopIncomplete
        if (n == 2 && !promotePrimary && hitCode == null) return emptyList()

        // 原样输入的空间似然与词频，作为比较基准
        var literalLl = 0f
        for (i in 0 until n) literalLl += tapLogLik(taps[i], typed[i] - 'a', geom)
        val literalIdx = codeToIdx[typed]
        val literalFreq = literalIdx?.let { dict.freq[it] }

        val cands = Array(n) { keyCandidates(taps[it], geom) }

        // 逐音节枚举合法键对，再做束搜索组合
        var beam = listOf(Partial("", 0f))
        for (s in 0 until expectedChars) {
            val pairs = ArrayList<Pair2>()
            for (a in cands[2 * s]) for (b in cands[2 * s + 1]) {
                val syl = "${'a' + a.k}${'a' + b.k}"
                if (syl in validSyl) pairs.add(Pair2(syl, a.ll + b.ll))
            }
            pairs.sortByDescending { it.ll }
            val top = pairs.take(MAX_PAIRS_PER_SYLLABLE)
            if (top.isEmpty()) {
                beam = emptyList()
                break
            }
            val next = ArrayList<Partial>(beam.size * top.size)
            for (p in beam) for (q in top) next.add(Partial(p.code + q.code, p.ll + q.ll))
            next.sortByDescending { it.ll }
            beam = next.take(400)
        }

        val all = beam.mapTo(ArrayList(beam.size + n)) { it.code to it.ll }
        if (hasInvalidSyllable) {
            if (n >= 4 && !fuzzyCovered && invalidSylCount == 1) {
                all.addAll(
                    neighborCorrections(
                        typed, geom, literalLl, cands,
                        fromIndex = invalidSylIdx * 2,
                        toIndexExclusive = invalidSylIdx * 2 + 2
                    ) { it in codeToIdx }
                )
            }
            // 相邻两键打反了（ju 打成 uj）：换过来就全是合法音节的才算
            for (i in 0 until n - 1) {
                if (typed[i] == typed[i + 1]) continue
                val c = typed.toCharArray()
                c[i] = typed[i + 1]; c[i + 1] = typed[i]
                val code = String(c)
                if ((0 until expectedChars).all { code.substring(2 * it, 2 * it + 2) in validSyl }) all.add(code to literalLl - SWAP_COST)
            }
        }
        return decide(
            rimeCandidates, promotePrimary, typed, literalLl, literalFreq,
            all, dict, hitCode
        ) { word -> word.length == expectedChars }
    }

    /**
     * 全拼：逐字母束搜索。每个触点取附近几个可能的键，只保留仍是某个词典编码前缀的部分串（排好序的编码二分查找），
     * 最后与词典完全匹配的才算候选。整串切不成拼音（打错）时置顶，正在打一个音节的中途不打扰。
     */
    private fun suggestPinyin(rimeCandidates: Array<CandidateWord>, g: GlideTyping.Geometry?): List<Suggestion> {
        val dict = GlideTyping.dictFor(GlideTyping.Mode.Pinyin) ?: return emptyList()
        val codeToIdx = dict.codeToIdx ?: return emptyList()
        val sorted = dict.sortedCodes ?: return emptyList()
        val geom = g ?: lastGeometry
        val n = taps.size
        if (n !in 2..14) return emptyList()
        val typed = typedNow()

        val complete = pinyinSyllableCount(typed)
        val invalid = complete < 0 && pinyinSyllableCount(typed, allowPartialLast = true) < 0
        // 还在打最后一个音节（如 zhon）：等打完再说
        if (complete < 0 && !invalid) return emptyList()
        // 单个合法音节不纠（与小鹤单字规则一致）
        val hitCode = hitCode()
        if (complete == 1 && hitCode == null) return emptyList()

        val topText = rimeCandidates.firstOrNull()?.text.orEmpty()
        val topCjkCount = topText.count { it.code in 0x4E00..0x9FFF }
        val rimeTopIncomplete = rimeCandidates.isEmpty() || (complete > 0 && topCjkCount < complete)
        val promotePrimary = invalid || rimeTopIncomplete

        var literalLl = 0f
        for (i in 0 until n) literalLl += tapLogLik(taps[i], typed[i] - 'a', geom)
        val literalFreq = codeToIdx[typed]?.let { dict.freq[it] }

        val cands = Array(n) { keyCandidates(taps[it], geom) }
        // 整串切不成拼音：除了按偏，还可能是两个字母打反、漏了一个或多打一个
        val edited = if (invalid && n >= 4) {
            var reach = 0
            while (reach < n && hasPrefix(sorted, typed.substring(0, reach + 1))) reach++
            editedCodes(typed, sorted, literalLl, reach) +
                neighborCorrections(
                    typed, geom, literalLl, cands,
                    toIndexExclusive = min(reach + 1, n)
                ) { it in codeToIdx }
        } else emptyList()
        var beam = listOf(Partial("", 0f))
        for (i in 0 until n) {
            val next = ArrayList<Partial>(beam.size * 4)
            for (p in beam) for (kc in cands[i]) {
                val code = p.code + ('a' + kc.k)
                if (hasPrefix(sorted, code)) next.add(Partial(code, p.ll + kc.ll))
            }
            if (next.isEmpty()) {
                beam = emptyList()
                break
            }
            next.sortByDescending { it.ll }
            beam = if (next.size > PINYIN_BEAM) next.subList(0, PINYIN_BEAM) else next
        }
        return decide(
            rimeCandidates, promotePrimary, typed, literalLl, literalFreq,
            beam.map { it.code to it.ll } + edited, dict, hitCode
        ) { true }
    }

    /** 打反、漏打、多打各扣多少（对数似然）；同一个键连着多出一下更常见，扣得少 */
    internal var SWAP_COST = 4.5f
    internal var MISS_COST = 6.5f
    internal var EXTRA_COST = 6.0f
    internal var DOUBLE_COST = 3.5f

    /** 恰好改一处（打反 / 漏一个 / 多一个）后仍是词典编码的串；其余字母照手指按到的算 */
    private fun editedCodes(typed: String, sorted: Array<String>, literalLl: Float, reach: Int): List<Pair<String, Float>> {
        val n = typed.length
        val out = HashMap<String, Float>()
        fun add(code: String, cost: Float) {
            if (isCode(sorted, code)) out[code] = max(out[code] ?: -Float.MAX_VALUE, literalLl - cost)
        }
        for (i in 0..min(reach, n)) {
            if (i < n - 1 && typed[i] != typed[i + 1]) {
                add(typed.substring(0, i) + typed[i + 1] + typed[i] + typed.substring(i + 2), SWAP_COST)
            }
            if (i < n) {
                val twice = i > 0 && typed[i - 1] == typed[i] || i < n - 1 && typed[i + 1] == typed[i]
                add(typed.removeRange(i, i + 1), if (twice) DOUBLE_COST else EXTRA_COST)
            }
            val head = typed.substring(0, i)
            val tail = typed.substring(i)
            for (c in 'a'..'z') if (hasPrefix(sorted, head + c)) add(head + c + tail, MISS_COST)
        }
        return out.map { it.key to it.value }
    }

    private fun isCode(sorted: Array<String>, code: String) = sorted.binarySearch(code) >= 0

    private const val PINYIN_BEAM = 300

    /** 有没有词典编码以 [prefix] 开头 */
    private fun hasPrefix(sorted: Array<String>, prefix: String): Boolean {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] < prefix) lo = mid + 1 else hi = mid
        }
        return lo < sorted.size && sorted[lo].startsWith(prefix)
    }

    /** 两种方案共用的取舍：按「纠错词 / 原串」的后验比决定置顶、插第 2 位或不给 */
    private inline fun decide(
        rimeCandidates: Array<CandidateWord>,
        promotePrimary: Boolean,
        typed: String,
        literalLl: Float,
        literalFreq: Float?,
        beam: List<Pair<String, Float>>,
        dict: GlideTyping.Dict,
        hitCode: String?,
        wordOk: (String) -> Boolean
    ): List<Suggestion> {
        val codeToIdx = dict.codeToIdx ?: return emptyList()
        // 已经能看到的词不再重复给出：要置顶时只排除 Rime 首选（Rime 自带纠错可能把正确词排在后面，
        // 这时仍要把它提到首位）；只插第 2 位时排除 Rime 前三
        val seenWords = HashSet<String>(4)
        rimeCandidates.take(if (promotePrimary) 1 else 3).forEach { seenWords.add(it.text) }
        // 原串不是词典词条时，Rime 多半是在拿单字拼句子：给它一个中等偏低的先验
        val literalPrior = literalFreq ?: SENTENCE_PRIOR
        val found = ArrayList<Suggestion>(8)
        // Rime 首选本来就是对的（它自己也会纠一部分错）：别用别的词去顶它
        val topWord = rimeCandidates.firstOrNull()?.text
        var topScore = -Float.MAX_VALUE
        for ((code, ll) in beam) {
            if (code == typed) continue
            val idx = codeToIdx[code] ?: continue
            val word = dict.outputs[idx]
            if (word == topWord) topScore = max(topScore, ll - literalLl + FREQ_WEIGHT * (dict.prior(idx) - literalPrior))
            if (!wordOk(word) || word in seenWords) continue
            val freq = dict.prior(idx)
            val spatialDrop = literalLl - ll // 通常 >= 0；越小说明触点越像这个词
            // ln [P(纠错词 | 触点) / P(原串 | 触点)]
            val logRatio = -spatialDrop + FREQ_WEIGHT * (freq - literalPrior)
            val promote = when {
                promotePrimary -> spatialDrop <= MAX_PROMOTE_DROP
                // 原串里有猜出来的字母：那只是边打边猜的结果，看到整词后更可能是别的，就听整词的
                hitCode != null && logRatio >= GUESSED_MIN_RATIO -> true
                // 原串只是 Rime 拼出来的句子，而触点几乎压在键边界上、纠错词又常用得多：直接顶到首位
                literalFreq == null -> spatialDrop <= PROMOTE_MAX_DROP && logRatio >= PROMOTE_MIN_RATIO
                else -> false
            }
            if (!promote) {
                if (promotePrimary) continue
                // 原串本身合法：触点要足够模糊、纠错词要足够可能，才插到第 2 位供选择
                // （手指实际按到的那一串总要留一个位置，猜错了也能一下点回来）
                if (code != hitCode && (spatialDrop > INSERT_MAX_DROP || logRatio < INSERT_MIN_RATIO)) continue
            }
            found.add(Suggestion(word, code, promote, logRatio))
        }

        if (found.isEmpty()) return emptyList()
        for (i in found.indices) {
            val s = found[i]
            if (s.promotePrimary && (s.score <= topScore || declinedKey(typed, s.code) in declined)) {
                found[i] = s.copy(promotePrimary = false)
            }
        }
        // 置顶的在前，其余按后验比排序
        found.sortWith(compareByDescending<Suggestion> { it.promotePrimary }.thenByDescending { it.score })
        val maxOut = if (found[0].promotePrimary) 4 else 2
        val unique = ArrayList<Suggestion>(maxOut)
        val addedWords = HashSet<String>()
        for (s in found) {
            if (addedWords.add(s.word)) {
                unique.add(s)
                if (unique.size >= maxOut) break
            }
        }
        if (hitCode != null && unique.none { it.code == hitCode }) {
            found.firstOrNull { it.code == hitCode && it.word !in addedWords }?.let {
                if (unique.size >= maxOut) unique[unique.lastIndex] = it else unique.add(it)
            }
        }
        return unique
    }

    /** 测试用：当前已记录的按键 */
    internal fun typedForTest(): String = synchronized(this) { String(CharArray(taps.size) { taps[it].ch }) }
}
