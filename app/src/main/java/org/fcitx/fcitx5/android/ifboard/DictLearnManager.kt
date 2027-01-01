/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 可选词库学习管理 ——
 *  1. 锁定词序不记新词（保留已学词条与词序，暂停写入新词与更新词频）
 *  2. 上屏后立即删掉不学习（暂存待学习词，刚上屏立刻按退格删掉则取消学习）
 *  3. 候选已学习标记（关闭 / 点 / 笔，Rime 侧按标记文件按需附带哨兵）
 *  4. 删除候选恢复（记录可恢复的删除候选，提供键盘内一键恢复与历史恢复）
 *
 * 所有功能默认关闭，严格沿用现有用户行为。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.predict.NextWords
import org.fcitx.fcitx5.android.input.candidates.CandidateLearnedMark
import timber.log.Timber
import java.io.File
import java.util.concurrent.atomic.AtomicLong

object DictLearnManager {

    /** 设置键：锁定词序不记新词（默认关） */
    const val PREF_LOCK = "ifb_learn_lock"

    /** 设置键：上屏后立即删掉不学习（默认关） */
    const val PREF_SKIP_ON_DELETE = "ifb_learn_skip_on_delete"

    /** 设置键：删除候选后显示恢复提示（默认关） */
    const val PREF_DELETE_RESTORE = "ifb_candidate_delete_restore"

    // 与 ifb_learn.lua 约定的 Rime 用户目录控制/交换文件
    internal const val FLAG_LOCK = "ifb_learn_lock"
    internal const val FLAG_DEFER = "ifb_learn_defer"
    internal const val FLAG_MARK = "ifb_learn_mark"
    internal const val FILE_CANCEL = "ifb_learn_cancel"
    internal const val FILE_LAST_DELETED = "ifb_last_deleted.txt"
    internal const val FILE_RESTORE_QUEUE = "ifb_restore_queue.txt"
    internal const val FILE_DELETED_HISTORY = "ifb_deleted_candidates.txt"

    /** 触发 Rime Lua 立即执行恢复/取消并刷新候选的无害虚拟键（F35，无 Unicode） */
    val SYNC_KEY_SYM = KeySym(0xffe0)

    private const val MAX_DELETED_HISTORY = 50
    private const val CONFIRM_DELAY_MS = 5000L

    private val app get() = FcitxApplication.getInstance()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val cancelSeq = AtomicLong(System.currentTimeMillis())

    @Volatile private var lockCached: Boolean? = null
    @Volatile private var skipCached: Boolean? = null
    @Volatile private var restoreCached: Boolean? = null

    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)
    private fun rimeDir(ctx: Context) = WordLearner.rimeDir(ctx)

    /** 锁定词序不记新词 */
    val locked: Boolean
        get() = lockCached ?: runCatching { sp(app).getBoolean(PREF_LOCK, false).also { lockCached = it } }
            .getOrDefault(false)

    /** 上屏后立即删掉不学习 */
    val skipOnDelete: Boolean
        get() = skipCached ?: runCatching { sp(app).getBoolean(PREF_SKIP_ON_DELETE, false).also { skipCached = it } }
            .getOrDefault(false)

    /** 删除候选后显示恢复提示 */
    val deleteRestoreEnabled: Boolean
        get() = restoreCached ?: runCatching { sp(app).getBoolean(PREF_DELETE_RESTORE, false).also { restoreCached = it } }
            .getOrDefault(false)

    /** 当前候选已学习标记样式 */
    val learnedMark: CandidateLearnedMark
        get() = runCatching { AppPrefs.getInstance().keyboard.candidateLearnedMark.getValue() }
            .getOrDefault(CandidateLearnedMark.Off)

    /** 隐私模式或锁定词序：均禁止写入任何学习记录 */
    val learningBlocked: Boolean get() = PrivateMode.active || locked

    fun setLocked(ctx: Context, on: Boolean) {
        lockCached = on
        sp(ctx).edit { putBoolean(PREF_LOCK, on) }
        syncFlag(rimeDir(ctx), FLAG_LOCK, on)
        if (on) clearPending()
    }

    fun setSkipOnDelete(ctx: Context, on: Boolean) {
        skipCached = on
        sp(ctx).edit { putBoolean(PREF_SKIP_ON_DELETE, on) }
        syncFlag(rimeDir(ctx), FLAG_DEFER, on)
        if (!on) flushPending(ctx)
    }

    fun setDeleteRestoreEnabled(ctx: Context, on: Boolean) {
        restoreCached = on
        sp(ctx).edit { putBoolean(PREF_DELETE_RESTORE, on) }
    }

    fun syncMarkFlag(ctx: Context, mark: CandidateLearnedMark = learnedMark) {
        syncFlag(rimeDir(ctx), FLAG_MARK, mark != CandidateLearnedMark.Off)
    }

    /** 启动或配置恢复后同步所有 Rime 控制标记文件 */
    fun applyFlags(ctx: Context) {
        val prefs = sp(ctx)
        val lock = prefs.getBoolean(PREF_LOCK, false)
        val defer = prefs.getBoolean(PREF_SKIP_ON_DELETE, false)
        val restore = prefs.getBoolean(PREF_DELETE_RESTORE, false)
        lockCached = lock
        skipCached = defer
        restoreCached = restore
        val dir = rimeDir(ctx)
        syncFlag(dir, FLAG_LOCK, lock)
        syncFlag(dir, FLAG_DEFER, defer)
        syncFlag(dir, FLAG_MARK, learnedMark != CandidateLearnedMark.Off)
    }

    internal fun syncFlag(rimeDir: File, flagName: String, on: Boolean) {
        runCatching {
            val f = File(rimeDir, flagName)
            if (on) {
                if (!f.exists() && rimeDir.isDirectory) f.writeText("1")
            } else if (f.exists()) {
                f.delete()
            }
        }.onFailure { Timber.w(it, "dict learn flag $flagName") }
    }

    // ---------------------------------------------------------------- 上屏后立即删掉不学习（状态机）

    /** 待确认的一次上屏记录 */
    data class PendingCommit(
        val text: String,
        val coreText: String,
        var remainingChars: Int,
        val englishWord: String? = null,
        val sentenceStart: Boolean = false,
        val nextWordPrev: String? = null,
        val nextWordCur: String? = null,
        val rimeText: String? = null
    )

    sealed class DeleteOutcome {
        data object Ignored : DeleteOutcome()
        data object TrailingSpaceOnly : DeleteOutcome()
        data class Cancelled(val commit: PendingCommit) : DeleteOutcome()
    }

    /** 不依赖 Android 框架的纯状态机，便于完整单测 */
    internal class PendingTracker {
        var current: PendingCommit? = null
            private set

        /**
         * 记录一次上屏。返回需要立刻提交学习的前一条（如果有）；若当前不延迟则把本条也一并返回。
         */
        fun onCommit(
            text: String,
            deferEnabled: Boolean,
            blocked: Boolean,
            englishWord: String? = null,
            sentenceStart: Boolean = false,
            nextWordPrev: String? = null,
            nextWordCur: String? = null,
            rimeText: String? = null
        ): List<PendingCommit> {
            val toFlush = ArrayList<PendingCommit>(2)
            current?.let { prev ->
                if (!blocked && prev.remainingChars >= prev.coreText.length) toFlush += prev
                current = null
            }
            if (blocked || text.isEmpty()) return toFlush
            val core = if (text.length > 1 && text.endsWith(" ")) text.dropLast(1) else text
            val commit = PendingCommit(
                text = text,
                coreText = core,
                remainingChars = text.length,
                englishWord = englishWord,
                sentenceStart = sentenceStart,
                nextWordPrev = nextWordPrev,
                nextWordCur = nextWordCur,
                rimeText = rimeText
            )
            if (deferEnabled) {
                current = commit
            } else {
                toFlush += commit
            }
            return toFlush
        }

        /** 英文空格确认后再挂上待学英文词（补全延迟回调场景） */
        fun attachEnglishWord(word: String, sentenceStart: Boolean, deferEnabled: Boolean, blocked: Boolean): PendingCommit? {
            if (blocked || word.isEmpty()) return null
            if (!deferEnabled) {
                return PendingCommit(
                    text = "$word ",
                    coreText = word,
                    remainingChars = word.length + 1,
                    englishWord = word,
                    sentenceStart = sentenceStart
                )
            }
            val cur = current
            if (cur != null && cur.englishWord == null && cur.coreText.equals(word, ignoreCase = true)) {
                current = cur.copy(englishWord = word, sentenceStart = sentenceStart)
                return null
            }
            val flushed = cur?.takeIf { it.remainingChars >= it.coreText.length }
            current = PendingCommit(
                text = "$word ",
                coreText = word,
                remainingChars = word.length + 1,
                englishWord = word,
                sentenceStart = sentenceStart
            )
            return flushed
        }

        /** 处理单次或多次退格删除 [deletedChars] 个字符 */
        fun onBackspace(deletedChars: Int = 1): DeleteOutcome {
            val cur = current ?: return DeleteOutcome.Ignored
            if (deletedChars <= 0) return DeleteOutcome.Ignored
            cur.remainingChars = (cur.remainingChars - deletedChars).coerceAtLeast(0)
            // 只删掉末尾自动补的空格（如 "hello " -> "hello"）：不算删词，继续等待
            if (cur.remainingChars >= cur.coreText.length) {
                return DeleteOutcome.TrailingSpaceOnly
            }
            current = null
            return DeleteOutcome.Cancelled(cur)
        }

        /** 整词/选区删除，如滑行退格删整词 */
        fun onDeletedText(deletedText: String): DeleteOutcome {
            val cur = current ?: return DeleteOutcome.Ignored
            if (deletedText.isEmpty()) return DeleteOutcome.Ignored
            val clean = deletedText.trimEnd()
            if (clean == cur.coreText || deletedText == cur.text || deletedText.length >= cur.coreText.length) {
                current = null
                return DeleteOutcome.Cancelled(cur)
            }
            return onBackspace(deletedText.length)
        }

        /** 用户继续其他操作、挪光标、离框或超时：结算未删的待学习记录 */
        fun flush(): PendingCommit? {
            val cur = current ?: return null
            current = null
            return cur.takeIf { it.remainingChars >= it.coreText.length }
        }

        fun clear() {
            current = null
        }
    }

    private val tracker = PendingTracker()
    private val confirmTask = Runnable { runCatching { flushPending(app) } }

    private fun scheduleConfirm() {
        main.removeCallbacks(confirmTask)
        if (synchronized(tracker) { tracker.current != null }) {
            main.postDelayed(confirmTask, CONFIRM_DELAY_MS)
        }
    }

    private fun applyCommitLearn(ctx: Context, commit: PendingCommit) {
        if (learningBlocked) return
        commit.englishWord?.let { WordLearner.learn(it, commit.sentenceStart) }
        val cur = commit.nextWordCur
        if (!cur.isNullOrEmpty()) {
            NextWords.onWord(ctx, cur)
            val prev = commit.nextWordPrev
            if (!prev.isNullOrEmpty()) NextWords.onTyped(ctx, prev, cur)
        }
    }

    /** 记录 Rime 上屏词（顺便接管自动联想的学习延迟） */
    fun onRimeCommitted(ctx: Context, text: String, nextWordPrev: String? = null, recordNextWord: Boolean = false) {
        val flushed = synchronized(tracker) {
            tracker.onCommit(
                text = text,
                deferEnabled = skipOnDelete,
                blocked = learningBlocked,
                nextWordPrev = if (recordNextWord) nextWordPrev else null,
                nextWordCur = if (recordNextWord) text else null,
                rimeText = text
            )
        }
        flushed.forEach { applyCommitLearn(ctx, it) }
        scheduleConfirm()
    }

    /** 记录英文键盘上屏词（含点选候选、补全词条、空格确认） */
    fun onEnglishWordCommitted(ctx: Context, word: String, sentenceStart: Boolean = false, withTrailingSpace: Boolean = true) {
        val text = if (withTrailingSpace) "$word " else word
        val flushed = synchronized(tracker) {
            tracker.onCommit(
                text = text,
                deferEnabled = skipOnDelete,
                blocked = learningBlocked,
                englishWord = word,
                sentenceStart = sentenceStart
            )
        }
        flushed.forEach { applyCommitLearn(ctx, it) }
        scheduleConfirm()
    }

    /** 英文空格后延迟 80ms 检查出刚打的词：若开着延迟开关则挂入待确认队列 */
    fun onEnglishSpaceWord(ctx: Context, word: String, sentenceStart: Boolean) {
        val flushed = synchronized(tracker) {
            tracker.attachEnglishWord(word, sentenceStart, deferEnabled = skipOnDelete, blocked = learningBlocked)
        }
        if (flushed != null) applyCommitLearn(ctx, flushed)
        scheduleConfirm()
    }

    /** 用户在非组字态按退格：如果删掉了刚上屏的词，立即取消学习并通知 Rime */
    fun onBackspaceCommitted(ctx: Context, deletedChars: Int = 1): Boolean {
        if (!skipOnDelete) return false
        val outcome = synchronized(tracker) { tracker.onBackspace(deletedChars) }
        if (outcome is DeleteOutcome.Cancelled) {
            main.removeCallbacks(confirmTask)
            outcome.commit.rimeText?.let { writeRimeCancel(rimeDir(ctx), it) }
            return true
        }
        return false
    }

    /** 滑行退格删整词或选区删除 */
    fun onWordDeleted(ctx: Context, deletedText: String): Boolean {
        if (!skipOnDelete) return false
        val outcome = synchronized(tracker) { tracker.onDeletedText(deletedText) }
        if (outcome is DeleteOutcome.Cancelled) {
            main.removeCallbacks(confirmTask)
            outcome.commit.rimeText?.let { writeRimeCancel(rimeDir(ctx), it) }
            return true
        }
        return false
    }

    /** 挪光标、切框、收起键盘或输入其他非退格字符时，确认并提交未删的待学习词 */
    fun flushPending(ctx: Context) {
        main.removeCallbacks(confirmTask)
        val pending = synchronized(tracker) { tracker.flush() } ?: return
        applyCommitLearn(ctx, pending)
    }

    fun clearPending() {
        main.removeCallbacks(confirmTask)
        synchronized(tracker) { tracker.clear() }
    }

    internal fun writeRimeCancel(rimeDir: File, text: String) {
        runCatching {
            val seq = cancelSeq.incrementAndGet()
            val clean = text.replace(Regex("[\t\r\n]+"), " ")
            SettingsSync.writeAtomically(
                File(rimeDir, FILE_CANCEL),
                "$seq\t$clean\n".toByteArray(Charsets.UTF_8),
                0L
            )
        }.onFailure { Timber.w(it, "write rime cancel") }
    }

    // ---------------------------------------------------------------- 删除候选恢复

    enum class DeletedKind(val wire: String) {
        RIME_USERDB("userdb"),
        RIME_BLOCK("block"),
        ENGLISH_LEARNED("english");

        companion object {
            fun fromWire(raw: String): DeletedKind? = entries.firstOrNull { it.wire == raw }
        }
    }

    data class DeletedCandidate(
        val id: Long,
        val kind: DeletedKind,
        val text: String,
        val customCode: String = "",
        val prevCount: Int = 0,
        val deletedAtMs: Long = System.currentTimeMillis()
    )

    internal data class RimeDeletedRecord(
        val seq: Long,
        val kind: DeletedKind,
        val text: String,
        val customCode: String,
        val prevCount: Int
    )

    private val historyLock = Any()

    /** 读取 Rime Lua 最近写出的删除记录快照（供删除前后对比 seq 判断是否真的触发了可恢复删除） */
    internal fun readLastRimeDeleted(rimeDir: File): RimeDeletedRecord? {
        val f = File(rimeDir, FILE_LAST_DELETED)
        if (!f.isFile) return null
        val line = runCatching { f.readText().lineSequence().firstOrNull { it.isNotBlank() } }.getOrNull() ?: return null
        val parts = line.split('\t')
        if (parts.size < 5) return null
        val seq = parts[0].toLongOrNull() ?: return null
        val kind = DeletedKind.fromWire(parts[1]) ?: return null
        val text = parts[2]
        if (text.isEmpty()) return null
        val customCode = parts[3]
        val prevCount = parts[4].toIntOrNull() ?: 0
        if (kind == DeletedKind.RIME_USERDB && customCode.isBlank()) return null
        return RimeDeletedRecord(seq, kind, text, customCode, prevCount)
    }

    fun currentRimeDeleteSeq(ctx: Context): Long = readLastRimeDeleted(rimeDir(ctx))?.seq ?: 0L

    /** 检查删除动作后 Rime 是否产出了新的可恢复删除记录；若有则记入历史并返回 */
    fun captureNewRimeDelete(ctx: Context, seqBefore: Long): DeletedCandidate? =
        captureNewRimeDelete(rimeDir(ctx), seqBefore)

    internal fun captureNewRimeDelete(rimeDir: File, seqBefore: Long, nowMs: Long = System.currentTimeMillis()): DeletedCandidate? {
        val rec = readLastRimeDeleted(rimeDir) ?: return null
        if (rec.seq <= seqBefore) return null
        val item = DeletedCandidate(
            id = rec.seq,
            kind = rec.kind,
            text = rec.text,
            customCode = rec.customCode,
            prevCount = rec.prevCount,
            deletedAtMs = nowMs
        )
        addDeletedHistory(rimeDir, item)
        return item
    }

    /** 记录一条英文键盘自学习词的删除，便于当场一键恢复 */
    fun recordEnglishDelete(ctx: Context, word: String, prevCount: Int): DeletedCandidate =
        recordEnglishDelete(rimeDir(ctx), word, prevCount)

    internal fun recordEnglishDelete(
        rimeDir: File,
        word: String,
        prevCount: Int,
        nowMs: Long = System.currentTimeMillis()
    ): DeletedCandidate {
        val item = DeletedCandidate(
            id = cancelSeq.incrementAndGet(),
            kind = DeletedKind.ENGLISH_LEARNED,
            text = word,
            customCode = "",
            prevCount = prevCount.coerceAtLeast(1),
            deletedAtMs = nowMs
        )
        addDeletedHistory(rimeDir, item)
        return item
    }

    internal fun readDeletedHistory(rimeDir: File): List<DeletedCandidate> = synchronized(historyLock) {
        val f = File(rimeDir, FILE_DELETED_HISTORY)
        if (!f.isFile) return emptyList()
        runCatching {
            f.readLines().mapNotNull { line ->
                val p = line.split('\t')
                if (p.size < 6) return@mapNotNull null
                val id = p[0].toLongOrNull() ?: return@mapNotNull null
                val kind = DeletedKind.fromWire(p[1]) ?: return@mapNotNull null
                val text = p[2].takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val code = p[3]
                val count = p[4].toIntOrNull() ?: 0
                val at = p[5].toLongOrNull() ?: 0L
                if (kind == DeletedKind.RIME_USERDB && code.isBlank()) return@mapNotNull null
                DeletedCandidate(id, kind, text, code, count, at)
            }
        }.getOrDefault(emptyList())
    }

    internal fun addDeletedHistory(rimeDir: File, item: DeletedCandidate) = synchronized(historyLock) {
        val list = readDeletedHistory(rimeDir)
            .filterNot { it.kind == item.kind && it.text.equals(item.text, ignoreCase = it.kind != DeletedKind.RIME_USERDB) }
            .toMutableList()
        list.add(0, item)
        while (list.size > MAX_DELETED_HISTORY) list.removeAt(list.size - 1)
        writeDeletedHistoryLocked(rimeDir, list)
    }

    internal fun removeDeletedHistory(rimeDir: File, item: DeletedCandidate) = synchronized(historyLock) {
        val list = readDeletedHistory(rimeDir).filterNot {
            it.id == item.id || (it.kind == item.kind && it.text.equals(item.text, ignoreCase = it.kind != DeletedKind.RIME_USERDB))
        }
        writeDeletedHistoryLocked(rimeDir, list)
    }

    private fun writeDeletedHistoryLocked(rimeDir: File, list: List<DeletedCandidate>) {
        runCatching {
            val f = File(rimeDir, FILE_DELETED_HISTORY)
            if (list.isEmpty()) {
                f.delete()
                return
            }
            val body = buildString {
                list.forEach { d ->
                    append(d.id).append('\t')
                        .append(d.kind.wire).append('\t')
                        .append(d.text.replace(Regex("[\t\r\n]+"), " ")).append('\t')
                        .append(d.customCode.replace(Regex("[\t\r\n]+"), " ")).append('\t')
                        .append(d.prevCount).append('\t')
                        .append(d.deletedAtMs).append('\n')
                }
            }
            SettingsSync.writeAtomically(f, body.toByteArray(Charsets.UTF_8), 0L)
        }.onFailure { Timber.w(it, "write deleted history") }
    }

    /** 列出可从「已忘记」页面恢复的 Rime 用户词库中文词（带真实编码） */
    fun listRecoverableUserDb(ctx: Context): List<DeletedCandidate> =
        readDeletedHistory(rimeDir(ctx)).filter { it.kind == DeletedKind.RIME_USERDB }

    /**
     * 恢复一条已删除的候选词：
     *  - ENGLISH_LEARNED：从屏蔽表移除并恢复 WordLearner 本地计数
     *  - RIME_BLOCK：从屏蔽表移除 + 写入 Rime 恢复队列（以便重载屏蔽表和恢复 ifb_learn.userdb 计数）
     *  - RIME_USERDB：写入 Rime 恢复队列（由 Lua Memory::update_userdict 复活用户词库条目）
     * 返回 true 表示已生效或已入队给 Rime 执行。
     */
    fun restoreCandidate(ctx: Context, item: DeletedCandidate): Boolean =
        restoreCandidate(rimeDir(ctx), item)

    internal fun restoreCandidate(rimeDir: File, item: DeletedCandidate): Boolean {
        val ok = when (item.kind) {
            DeletedKind.ENGLISH_LEARNED -> {
                WordLearner.restoreLearned(rimeDir, item.text, item.prevCount.coerceAtLeast(1))
                true
            }
            DeletedKind.RIME_BLOCK -> {
                WordLearner.unblock(rimeDir, item.text)
                if (item.prevCount > 0) {
                    WordLearner.restoreLearned(rimeDir, item.text, item.prevCount)
                }
                enqueueRimeRestore(rimeDir, item)
            }
            DeletedKind.RIME_USERDB -> {
                if (item.customCode.isBlank()) false
                else enqueueRimeRestore(rimeDir, item)
            }
        }
        if (ok) removeDeletedHistory(rimeDir, item)
        return ok
    }

    internal fun enqueueRimeRestore(rimeDir: File, item: DeletedCandidate): Boolean = synchronized(historyLock) {
        runCatching {
            val f = File(rimeDir, FILE_RESTORE_QUEUE)
            val existing = if (f.isFile) f.readText() else ""
            val line = buildString {
                append(item.kind.wire).append('\t')
                    .append(item.text.replace(Regex("[\t\r\n]+"), " ")).append('\t')
                    .append(item.customCode.replace(Regex("[\t\r\n]+"), " ")).append('\t')
                    .append(item.prevCount.coerceAtLeast(0)).append('\n')
            }
            SettingsSync.writeAtomically(f, (existing + line).toByteArray(Charsets.UTF_8), 0L)
            true
        }.onFailure { Timber.w(it, "enqueue rime restore") }.getOrDefault(false)
    }

    /** 仅用于单测重置缓存状态 */
    internal fun resetForTest() {
        lockCached = false
        skipCached = false
        restoreCached = false
        synchronized(tracker) { tracker.clear() }
    }
}
