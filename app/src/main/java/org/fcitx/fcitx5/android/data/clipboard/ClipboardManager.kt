/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.annotation.Keep
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardDao
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardDatabase
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.ifboard.PrivateMode
import org.fcitx.fcitx5.android.ifboard.clipsync.PinDoc
import org.fcitx.fcitx5.android.ifboard.clipsync.PinSync
import org.fcitx.fcitx5.android.utils.WeakHashSet
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.clipboardManager
import org.fcitx.fcitx5.android.utils.timestamp
import timber.log.Timber

object ClipboardManager : ClipboardManager.OnPrimaryClipChangedListener,
    CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.Default) {
    private lateinit var clbDb: ClipboardDatabase
    private lateinit var clbDao: ClipboardDao

    fun interface OnClipboardUpdateListener {
        fun onUpdate(entry: ClipboardEntry)
    }

    fun interface OnClipboardImageListener {
        fun onImage(uri: android.net.Uri, mime: String, timestamp: Long)
    }

    private val clipboardManager = appContext.clipboardManager

    private val mutex = Mutex()

    var itemCount: Int = 0
        private set

    @Volatile
    var lastImageUri: android.net.Uri? = null
        private set

    @Volatile
    var lastImageMime: String? = null
        private set

    @Volatile
    var lastImageTimestamp: Long = 0L
        private set

    private suspend fun updateItemCount() {
        itemCount = clbDao.itemCount()
    }

    private val onUpdateListeners = WeakHashSet<OnClipboardUpdateListener>()
    private val onImageListeners = WeakHashSet<OnClipboardImageListener>()

    var transformer: ((String) -> String)? = null

    // 界面在主线程增减，通知在后台线程发：不加锁会在遍历时出错闪退
    private val listenerLock = Any()

    fun addOnUpdateListener(listener: OnClipboardUpdateListener) {
        synchronized(listenerLock) { onUpdateListeners.add(listener) }
    }

    fun removeOnUpdateListener(listener: OnClipboardUpdateListener) {
        synchronized(listenerLock) { onUpdateListeners.remove(listener) }
    }

    fun addOnImageListener(listener: OnClipboardImageListener) {
        synchronized(listenerLock) { onImageListeners.add(listener) }
    }

    fun removeOnImageListener(listener: OnClipboardImageListener) {
        synchronized(listenerLock) { onImageListeners.remove(listener) }
    }

    /** SQLite 一条语句最多带 999 个参数：记录很多时分批处理 */
    private suspend fun inBatches(ids: IntArray, action: suspend (IntArray) -> Unit) {
        for (start in ids.indices step 500) action(ids.copyOfRange(start, minOf(start + 500, ids.size)))
    }

    private val manualCopyTracker = ManualCopyTracker()

    fun copyPlainText(label: String, text: String) {
        runCatching {
            clipboardManager.setPrimaryClip(ClipData.newPlainText(label, text))
        }.onFailure { Timber.w(it, "copyPlainText failed") }
    }

    /**
     * 将剪贴板历史条目写入系统剪贴板并主动触发剪贴板同步（用于长按菜单「复制」）。
     * - 保留原条目的敏感标记（Android 7+）。
     * - 即使内容与上一条相同或刚从其他设备收到，也强制同步一次，同时消费随后到来的监听事件避免双发。
     */
    fun copyEntry(entry: ClipboardEntry): Boolean {
        val clip = ClipboardEntry.createClipData("Ifboard", entry.text, entry.sensitive)
        manualCopyTracker.record(cleaned(entry.text), SystemClock.elapsedRealtime())
        val copied = runCatching {
            clipboardManager.setPrimaryClip(clip)
        }.onFailure {
            manualCopyTracker.clear()
            Timber.w(it, "copyEntry failed")
        }.isSuccess
        if (!copied) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ts = runCatching { clipboardManager.primaryClipDescription?.timestamp }.getOrNull()
            manualCopyTracker.attachClipTimestamp(ts)
        }
        org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.onLocalText(entry.text, force = true)
        return true
    }

    private val enabledPref = AppPrefs.getInstance().clipboard.clipboardListening

    @Keep
    private val enabledListener = ManagedPreference.OnChangeListener<Boolean> { _, value ->
        if (value) {
            clipboardManager.addPrimaryClipChangedListener(this)
        } else {
            clipboardManager.removePrimaryClipChangedListener(this)
        }
    }

    private val limitPref = AppPrefs.getInstance().clipboard.clipboardHistoryLimit

    @Keep
    private val limitListener = ManagedPreference.OnChangeListener<Int> { _, _ ->
        launch {
            mutex.withLock {
                removeOutdated()
                updateItemCount()
            }
        }
    }

    private val keepPref = AppPrefs.getInstance().clipboard.clipboardKeep

    @Keep
    private val keepListener = ManagedPreference.OnChangeListener<ClipboardKeep> { _, _ -> pruneExpired() }

    /** 按「剪贴板记录保留多久」清理过期的记录（已固定的不动）；打开键盘剪贴板时也会调用 */
    fun pruneExpired() {
        if (!::clbDao.isInitialized) return
        launch {
            mutex.withLock {
                runCatching {
                    removeOutdated()
                    updateItemCount()
                }.onFailure { Timber.w(it, "clipboard prune failed") }
            }
        }
    }

    var lastEntry: ClipboardEntry? = null

    private fun updateLastEntry(entry: ClipboardEntry) {
        lastEntry = entry
        synchronized(listenerLock) { onUpdateListeners.toList() }.forEach { it.onUpdate(entry) }
    }

    private fun clearLastEntry(predicate: (ClipboardEntry) -> Boolean) {
        val current = lastEntry ?: return
        if (predicate(current)) {
            lastEntry = null
        }
    }

    fun init(context: Context) {
        clbDb = Room
            .databaseBuilder(context, ClipboardDatabase::class.java, "clbdb")
            // allow wipe the database instead of crashing when downgrade
            .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
            .build()
        clbDao = clbDb.clipboardDao()
        enabledListener.onChange(enabledPref.key, enabledPref.getValue())
        enabledPref.registerOnChangeListener(enabledListener)
        limitListener.onChange(limitPref.key, limitPref.getValue())
        limitPref.registerOnChangeListener(limitListener)
        keepPref.registerOnChangeListener(keepListener)
        launch { updateItemCount() }
    }

    suspend fun get(id: Int) = clbDao.get(id)

    suspend fun haveUnpinned() = clbDao.haveUnpinned()

    fun allEntries() = clbDao.allEntries()

    fun recentEntries() = clbDao.recentEntries()

    fun pinnedEntries() = clbDao.pinnedEntries()

    fun searchEntries(query: String): PagingSource<Int, ClipboardEntry> {
        val patterns = ClipboardSearchQuery.buildLikePatterns(query)
        if (patterns.isEmpty()) return clbDao.allEntries()
        return clbDao.searchEntries(
            p1 = patterns[0],
            p2 = patterns.getOrNull(1),
            p3 = patterns.getOrNull(2),
            p4 = patterns.getOrNull(3)
        )
    }

    suspend fun pin(id: Int) {
        clbDao.updatePinStatus(id, true)
        syncedTexts(id).let { if (it.isNotEmpty()) PinSync.pinned(it) }
    }

    suspend fun unpin(id: Int) {
        clbDao.updatePinStatus(id, false)
        clbDao.get(id)?.takeIf { !it.sensitive }?.let { PinSync.unpinned(listOf(it.text), deleted = false) }
    }

    /** 这些记录里固定着、可以同步的文字（应用标为敏感的不同步） */
    private suspend fun syncedTexts(vararg ids: Int): List<String> {
        val wanted = ids.toHashSet()
        return pinnedForSync().filter { it.id in wanted }.map { it.text }
    }

    suspend fun pinnedForSync(): List<ClipboardEntry> =
        if (::clbDao.isInitialized) clbDao.allPinned().filter { !it.sensitive } else emptyList()

    /** 历史里存的样子（开了去跟踪参数时和复制的原文不一样） */
    fun cleaned(text: String): String = transformer?.invoke(text) ?: text

    /** [since] 以后复制的几条文字，从新到旧；应用标为敏感的不算 */
    suspend fun recentTexts(since: Long, limit: Int): List<ClipboardEntry> =
        if (::clbDao.isInitialized) clbDao.recentTexts(since, limit) else emptyList()

    /** 别的设备更早复制的文字：只进历史，不动剪贴板 */
    suspend fun addText(text: String, timestamp: Long) = mutex.withLock {
        val t = cleaned(text)
        if (t.isBlank() || !::clbDao.isInitialized || clbDao.find(t, false) != null) return@withLock
        clbDb.withTransaction {
            clbDao.insert(ClipboardEntry(text = t, timestamp = timestamp))
            removeOutdated()
        }
        updateItemCount()
    }

    /** 按同步来的文档更新本机：别处固定的加进来，别处取消或删掉的跟着变 */
    suspend fun applyPins(doc: PinDoc) = mutex.withLock {
        val have = HashSet<String>()
        for (e in pinnedForSync()) {
            val key = PinDoc.key(e.text)
            val r = doc.items[key]
            when {
                r == null || r.pinned -> have += key
                r.deleted -> {
                    clearLastEntry { it.id == e.id }
                    clbDao.markAsDeleted(e.id)
                }
                else -> clbDao.updatePinStatus(e.id, false)
            }
        }
        for ((key, r) in doc.items) {
            val text = r.text ?: continue
            if (!r.pinned || key in have) continue
            val old = clbDao.find(text, false)
            if (old != null) clbDao.updatePinStatus(old.id, true)
            else clbDao.insert(ClipboardEntry(text = text, pinned = true, timestamp = r.ts))
        }
        updateItemCount()
    }

    suspend fun updateText(id: Int, text: String) {
        val before = syncedTexts(id)
        lastEntry?.let {
            if (id == it.id) updateLastEntry(it.copy(text = text))
        }
        clbDao.updateText(id, text)
        if (before.isNotEmpty() && before[0] != text) {
            PinSync.unpinned(before, deleted = true)
            PinSync.pinned(listOf(text))
        }
    }

    /** 彻底删掉内容为 [text] 的记录（令牌之类用完就不该留下的东西） */
    suspend fun forget(text: String) {
        val ids = listOfNotNull(clbDao.find(text, false), clbDao.find(text, true)).map { it.id }
        if (ids.isEmpty()) return
        val pinned = syncedTexts(*ids.toIntArray())
        clearLastEntry { it.id in ids }
        clbDao.markAsDeleted(*ids.toIntArray())
        if (pinned.isNotEmpty()) PinSync.unpinned(pinned, deleted = true)
        clbDao.realDelete()
        updateItemCount()
    }

    suspend fun delete(id: Int) {
        val pinned = syncedTexts(id)
        clearLastEntry { it.id == id }
        clbDao.markAsDeleted(id)
        updateItemCount()
        if (pinned.isNotEmpty()) PinSync.unpinned(pinned, deleted = true)
    }

    suspend fun deleteAll(skipPinned: Boolean = true): IntArray {
        clearLastEntry { !skipPinned || !it.pinned }
        val pinned = if (skipPinned) emptyList() else pinnedForSync().map { it.text }
        val ids = if (skipPinned) {
            clbDao.findUnpinnedIds()
        } else {
            clbDao.findAllIds()
        }
        inBatches(ids) { clbDao.markAsDeleted(*it) }
        updateItemCount()
        if (pinned.isNotEmpty()) PinSync.unpinned(pinned, deleted = true)
        return ids
    }

    suspend fun undoDelete(vararg ids: Int) {
        inBatches(ids) { clbDao.undoDelete(*it) }
        updateItemCount()
        syncedTexts(*ids).let { if (it.isNotEmpty()) PinSync.pinned(it) }
    }

    suspend fun realDelete() {
        clbDao.realDelete()
    }

    /** 恢复备份前关掉数据库，免得旧的日志文件写进换上来的那份。之后要重启应用 */
    fun closeForRestore() {
        clipboardManager.removePrimaryClipChangedListener(this)
        runCatching { clbDb.close() }.onFailure { Timber.w(it, "close clipboard db") }
    }

    suspend fun nukeTable() {
        withContext(coroutineContext) {
            val pinned = pinnedForSync().map { it.text }
            lastEntry = null
            clbDb.clearAllTables()
            updateItemCount()
            if (pinned.isNotEmpty()) PinSync.unpinned(pinned, deleted = true)
        }
    }

    private val processStartTime = System.currentTimeMillis()
    private var lastClipTimestamp = -1L

    /** 上面那一次是系统通知来的（true），还是弹键盘时自己补读的 */
    private var lastClipHeard = false
    private var lastClipHash = 0

    override fun onPrimaryClipChanged() {
        val clip = runCatching { clipboardManager.primaryClip }.getOrNull() ?: return
        handlePrimaryClip(clip, fromListener = true)
    }

    /**
     * 主动从系统剪贴板同步一次当前内容，避免在输入法尚未唤醒时漏记系统复制事件。
     */
    fun syncFromSystemClipboard() {
        if (!::clbDao.isInitialized || !enabledPref.getValue()) return
        val clip = runCatching { clipboardManager.primaryClip }.getOrNull() ?: return
        handlePrimaryClip(clip, fromListener = false)
    }

    private fun handlePrimaryClip(clip: ClipData, fromListener: Boolean) {
        /**
         * skip duplicate ClipData
         * https://developer.android.com/reference/android/content/ClipboardManager.OnPrimaryClipChangedListener#onPrimaryClipChanged()
         */
        val clipTimestamp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val timestamp = clip.description.timestamp
            // 弹键盘时的补读可能抢在系统通知前面：补读过的，通知到了仍要处理一次，否则不会同步给别的设备
            if (timestamp == lastClipTimestamp && (lastClipHeard || !fromListener)) return
            lastClipHeard = fromListener
            lastClipTimestamp = timestamp
            timestamp
        } else {
            val timestamp = System.currentTimeMillis()
            val hash = clip.hashCode()
            if (timestamp - lastClipTimestamp < 100L && hash == lastClipHash) return
            lastClipTimestamp = timestamp
            lastClipHash = hash
            null
        }
        // 隐私模式里复制的不记、不同步；关掉以后弹键盘补读时也认得出来
        if (PrivateMode.active || clipTimestamp != null && PrivateMode.covers(clipTimestamp)) return
        launch {
            mutex.withLock {
                val entry = ClipboardEntry.fromClipData(clip, transformer, appContext)
                if (entry == null) {
                    val imageClip = extractReadableImage(clip)
                    if (imageClip != null) {
                        val (uri, mime) = imageClip
                        // 按复制的时间算：键盘重启后补读到很久以前的图，不能当成刚复制的又弹出来
                        val ts = clip.timestamp()
                        lastImageUri = uri
                        lastImageMime = mime
                        lastImageTimestamp = ts
                        if (fromListener || ts >= processStartTime - 60_000L) {
                            synchronized(listenerLock) { onImageListeners.toList() }.forEach { it.onImage(uri, mime, ts) }
                        }
                        if (fromListener) org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.onLocalImage(uri, mime)
                    } else if (fromListener) {
                        // 不是文字也不是图片：可能是文件管理器复制的文件
                        org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.onLocalFile(clip)
                    }
                    return@withLock
                }
                if (entry.text.isBlank()) return@withLock
                lastImageTimestamp = 0L
                // 剪贴板同步：本机真实的复制事件才发送（主动补读不算）
                if (fromListener) {
                    val first = clip.getItemAt(0)
                    // 文件管理器复制的文件：只有 content:// 链接、没有文字，按文件同步而不是发链接字符串
                    if (first?.text == null && first?.uri?.scheme == "content")
                        org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.onLocalFile(clip)
                    else if (!manualCopyTracker.consumeIfMatches(entry.text, clipTimestamp, SystemClock.elapsedRealtime()))
                        org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.onLocalText(entry.text)
                }
                try {
                    clbDao.find(entry.text, entry.sensitive)?.let {
                        // 主动同步发现库中已存在时，不覆盖原时间戳或重复弹出工具栏提示
                        if (fromListener) {
                            updateLastEntry(it.copy(timestamp = entry.timestamp))
                            clbDao.updateTime(it.id, entry.timestamp)
                        }
                        return@withLock
                    }
                    val insertedEntry = clbDb.withTransaction {
                        val rowId = clbDao.insert(entry)
                        removeOutdated()
                        // new entry can be deleted immediately if clipboard limit == 0
                        clbDao.get(rowId) ?: entry
                    }
                    if (fromListener || entry.timestamp >= processStartTime - 60_000L) {
                        updateLastEntry(insertedEntry)
                    }
                    updateItemCount()
                } catch (exception: Exception) {
                    Timber.w("Failed to update clipboard database: $exception")
                    if (fromListener) updateLastEntry(entry)
                }
            }
        }
    }

    private suspend fun removeOutdated() {
        keepPref.getValue().cutoff(System.currentTimeMillis())?.let { clbDao.markUnpinnedAsDeletedEarlierThan(it) }
        val toDelete = ClipboardEntry.selectOutdatedIds(clbDao.getAllUnpinned(), limitPref.getValue())
        if (toDelete.isNotEmpty()) {
            inBatches(toDelete) { clbDao.markAsDeleted(*it) }
        }
    }

    private fun extractReadableImage(clip: ClipData): Pair<android.net.Uri, String>? {
        val ownAuthority = "${appContext.packageName}.clipimage"
        val descMimes = clip.description.let { d -> (0 until d.mimeTypeCount).map { d.getMimeType(it) } }
        for (i in 0 until clip.itemCount) {
            val uri = clip.getItemAt(i).uri ?: continue
            // 自己兜底复制回剪贴板的图不再提醒，免得循环；别的设备同步来的图照常提醒
            if (uri.authority == ownAuthority && !org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.isSyncedImage(uri)) continue
            val mime = appContext.contentResolver.getType(uri)
                ?: descMimes.firstOrNull { it.startsWith("image/") }
                ?: continue
            if (!mime.startsWith("image/")) continue
            val readable = runCatching {
                appContext.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            if (readable) return uri to mime
        }
        return null
    }

}

/**
 * 协调「面板内主动点击复制」与紧随其后的系统剪贴板监听回调，
 * 避免主动触发同步后监听器再重复发送一次，同时不拦截后续其他复制操作。
 */
internal class ManualCopyTracker(private val dedupWindowMs: Long = 2_000L) {
    private data class Pending(
        val text: String,
        val createdAtElapsedMs: Long,
        val clipTimestamp: Long? = null
    )

    private var pending: Pending? = null

    @Synchronized
    fun record(text: String, elapsedMs: Long) {
        pending = Pending(text = text, createdAtElapsedMs = elapsedMs)
    }

    @Synchronized
    fun attachClipTimestamp(clipTimestamp: Long?) {
        val current = pending ?: return
        pending = current.copy(clipTimestamp = clipTimestamp)
    }

    @Synchronized
    fun clear() {
        pending = null
    }

    @Synchronized
    fun consumeIfMatches(text: String, clipTimestamp: Long?, nowElapsedMs: Long): Boolean {
        val current = pending ?: return false
        if (nowElapsedMs - current.createdAtElapsedMs > dedupWindowMs) {
            pending = null
            return false
        }
        val tsMatches = current.clipTimestamp == null || clipTimestamp == null || current.clipTimestamp == clipTimestamp
        if (current.text == text && tsMatches) {
            pending = null
            return true
        }
        return false
    }
}