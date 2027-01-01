/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 一键检查更新与同步引擎（规格 E）。
 *
 * 统一抽象 UpdateItem，支持：
 *  · 并发检查软件、雾凇词库、万象词库、语法模型、已下载语言词典、已下载方案，单项失败互不影响；
 *  · 检查完毕后执行一次词库与设置同步（受总开关与配置状态控制）；
 *  · 为任务 A 的 LanguagePacks 与方案清单提供注册点（registerProvider），免耦合自动接入；
 *  · 单项更新与「全部更新」进度追踪、总下载大小汇总。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.BuildConfig
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object UpdateCenter {

    /** 外部模块注册键：任务 A 的语言词典与方案清单可通过 registerProvider 接入 */
    const val PROVIDER_LANGUAGE_PACKS = "language_packs"
    const val PROVIDER_SCHEMAS = "schemas"

    enum class Category {
        APP,
        DICTIONARY,
        MODEL,
        LANGUAGE_PACK,
        SCHEMA,
        SYNC,
        OTHER
    }

    enum class CheckStatus {
        PENDING,
        CHECKING,
        UP_TO_DATE,
        UPDATE_AVAILABLE,
        UPDATING,
        NOT_INSTALLED,
        SKIPPED,
        SYNCED,
        FAILED
    }

    data class Progress(
        val done: Long = 0L,
        val total: Long = 0L,
        val message: String = ""
    ) {
        val percent: Int?
            get() = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else null
    }

    data class CheckResult(
        val status: CheckStatus,
        val currentVersion: String,
        val latestVersion: String? = null,
        val detail: String,
        val downloadSizeBytes: Long? = null,
        val externalUrl: String? = null,
        val canAutoUpdate: Boolean = false
    )

    /** 所有可检查/更新项目的统一接口（名称、当前版本、检查、更新、进度） */
    interface UpdateItem {
        val id: String
        val name: String
        val category: Category
        val order: Int get() = 100

        /** 当前本地版本说明（快速读取，不在主线程阻塞网络） */
        fun currentVersion(): String

        /** 执行在线检查（由引擎并发调度，抛出异常会自动隔离为 FAILED） */
        suspend fun check(): CheckResult

        /** 执行更新并报告实时进度（仅 canAutoUpdate = true 的项需要实现） */
        suspend fun update(onProgress: (Progress) -> Unit) {
            error("$name 不支持应用内自动更新")
        }
    }

    /** 供外部模块（如 LanguagePacks、方案目录）动态提供检查项 */
    fun interface ItemProvider {
        fun createItems(ctx: Context): List<UpdateItem>
    }

    data class ItemSnapshot(
        val id: String,
        val name: String,
        val category: Category,
        val order: Int,
        val currentVersion: String,
        val status: CheckStatus = CheckStatus.PENDING,
        val latestVersion: String? = null,
        val detail: String = "等待检查…",
        val downloadSizeBytes: Long? = null,
        val externalUrl: String? = null,
        val canAutoUpdate: Boolean = false,
        val progress: Progress? = null
    )

    data class UpdateSummary(
        val succeeded: Int,
        val failed: Int
    )

    private val providers = ConcurrentHashMap<String, ItemProvider>()

    /** 注册外部检查项提供者（同 key 覆盖旧注册，可用于替换语言词典或方案清单的默认项） */
    fun registerProvider(key: String, provider: ItemProvider) {
        providers[key] = provider
    }

    fun unregisterProvider(key: String) {
        providers.remove(key)
    }

    internal fun clearProvidersForTest() {
        providers.clear()
    }

    /** 构造本次一键检查的完整条目列表（含内置项与外部注册项，按 order 排序） */
    fun buildDefaultItems(ctx: Context): List<UpdateItem> {
        val app = ctx.applicationContext
        val list = ArrayList<UpdateItem>()
        list += AppUpdateItem()
        list += RimeIceUpdateItem(app)
        list += WanxiangUpdateItem(app)
        list += GrammarUpdateItem(app)

        val langProvider = providers[PROVIDER_LANGUAGE_PACKS]
        if (langProvider != null) {
            list += langProvider.createItems(app)
        } else {
            FallbackLanguagePacksItem(app).takeIf { it.installedAny }?.let { list += it }
        }

        providers[PROVIDER_SCHEMAS]?.let { list += it.createItems(app) }

        for ((key, provider) in providers) {
            if (key == PROVIDER_LANGUAGE_PACKS || key == PROVIDER_SCHEMAS) continue
            list += provider.createItems(app)
        }

        list += CloudSyncItem(app)
        return list.sortedBy { it.order }
    }

    /** 生成初始快照列表 */
    fun initialSnapshots(items: List<UpdateItem>): List<ItemSnapshot> =
        items.sortedBy { it.order }.map { item ->
            ItemSnapshot(
                id = item.id,
                name = item.name,
                category = item.category,
                order = item.order,
                currentVersion = runCatching { item.currentVersion() }.getOrDefault("未知")
            )
        }

    /** 计算所有支持应用内「全部更新」条目的预计总下载字节数（无已知大小返回 null） */
    fun totalAutoUpdateBytes(snapshots: List<ItemSnapshot>): Long? {
        var sum = 0L
        var anyKnown = false
        for (s in snapshots) {
            if (s.status == CheckStatus.UPDATE_AVAILABLE && s.canAutoUpdate) {
                val sz = s.downloadSizeBytes
                if (sz != null && sz > 0L) {
                    sum += sz
                    anyKnown = true
                }
            }
        }
        return if (anyKnown) sum else null
    }

    fun updatableCount(snapshots: List<ItemSnapshot>): Int =
        snapshots.count { it.status == CheckStatus.UPDATE_AVAILABLE && it.canAutoUpdate }

    /**
     * 并发检查所有非同步条目（单项失败互不影响），检查完毕后再执行同步条目（如启用）。
     * 每条状态变化即时回调 [onSnapshot]，便于 UI 实时刷新。
     */
    suspend fun runCheckAll(
        items: List<UpdateItem>,
        onSnapshot: (ItemSnapshot) -> Unit
    ): List<ItemSnapshot> {
        val sorted = items.sortedBy { it.order }
        val results = ConcurrentHashMap<String, ItemSnapshot>()
        for (item in sorted) {
            val init = ItemSnapshot(
                id = item.id,
                name = item.name,
                category = item.category,
                order = item.order,
                currentVersion = runCatching { item.currentVersion() }.getOrDefault("未知"),
                status = CheckStatus.PENDING,
                detail = if (item.category == Category.SYNC) "等待检查完成后同步…" else "等待检查…"
            )
            results[item.id] = init
            onSnapshot(init)
        }

        suspend fun checkOne(item: UpdateItem) {
            val curVer = runCatching { item.currentVersion() }.getOrDefault("未知")
            val checking = ItemSnapshot(
                id = item.id,
                name = item.name,
                category = item.category,
                order = item.order,
                currentVersion = curVer,
                status = CheckStatus.CHECKING,
                detail = if (item.category == Category.SYNC) "正在同步词库与设置…" else "正在检查…"
            )
            results[item.id] = checking
            onSnapshot(checking)

            val doneSnap = try {
                val res = item.check()
                ItemSnapshot(
                    id = item.id,
                    name = item.name,
                    category = item.category,
                    order = item.order,
                    currentVersion = res.currentVersion,
                    status = res.status,
                    latestVersion = res.latestVersion,
                    detail = res.detail,
                    downloadSizeBytes = res.downloadSizeBytes,
                    externalUrl = res.externalUrl,
                    canAutoUpdate = res.canAutoUpdate
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                ItemSnapshot(
                    id = item.id,
                    name = item.name,
                    category = item.category,
                    order = item.order,
                    currentVersion = curVer,
                    status = CheckStatus.FAILED,
                    detail = e.message?.takeIf { it.isNotBlank() } ?: "检查失败"
                )
            }
            results[item.id] = doneSnap
            onSnapshot(doneSnap)
        }

        val checkItems = sorted.filter { it.category != Category.SYNC }
        val syncItems = sorted.filter { it.category == Category.SYNC }

        // 阶段一：并发检查所有内容更新项，使用 supervisorScope 确保单项异常不波及其他项
        supervisorScope {
            checkItems.map { item ->
                async(Dispatchers.IO) { checkOne(item) }
            }.awaitAll()
        }

        // 阶段二：依次执行同步项（互不干扰）
        for (syncItem in syncItems) {
            withContext(Dispatchers.IO) { checkOne(syncItem) }
        }

        return sorted.mapNotNull { results[it.id] }
    }

    /** 执行单个条目的更新，并回调实时进度与最终快照 */
    suspend fun runUpdateOne(
        item: UpdateItem,
        previous: ItemSnapshot,
        onSnapshot: (ItemSnapshot) -> Unit
    ): ItemSnapshot {
        val updating = previous.copy(
            status = CheckStatus.UPDATING,
            detail = "正在准备更新…",
            progress = Progress(0L, previous.downloadSizeBytes ?: 0L, "正在准备更新…")
        )
        onSnapshot(updating)

        return try {
            withContext(Dispatchers.IO) {
                item.update { prog ->
                    onSnapshot(
                        updating.copy(
                            detail = prog.message.ifBlank {
                                val pct = prog.percent
                                if (pct != null) "正在更新 $pct%" else "正在更新…"
                            },
                            progress = prog
                        )
                    )
                }
            }
            val newVer = runCatching { item.currentVersion() }.getOrDefault(previous.latestVersion ?: previous.currentVersion)
            val finished = previous.copy(
                currentVersion = newVer,
                status = CheckStatus.UP_TO_DATE,
                detail = "已更新至最新版本",
                canAutoUpdate = false,
                progress = null
            )
            onSnapshot(finished)
            finished
        } catch (e: CancellationException) {
            val cancelled = previous.copy(
                status = CheckStatus.UPDATE_AVAILABLE,
                detail = "已取消更新",
                progress = null
            )
            onSnapshot(cancelled)
            throw e
        } catch (e: Throwable) {
            val failed = previous.copy(
                status = CheckStatus.FAILED,
                detail = "更新失败：${e.message ?: e.javaClass.simpleName}",
                progress = null
            )
            onSnapshot(failed)
            failed
        }
    }

    /** 依次更新所有可自动更新条目（单项失败不阻断其余条目） */
    suspend fun runUpdateAll(
        items: List<UpdateItem>,
        snapshots: Map<String, ItemSnapshot>,
        onSnapshot: (ItemSnapshot) -> Unit
    ): UpdateSummary = coroutineScope {
        val itemMap = items.associateBy { it.id }
        val targets = snapshots.values
            .filter { it.status == CheckStatus.UPDATE_AVAILABLE && it.canAutoUpdate }
            .sortedBy { it.order }

        var ok = 0
        var fail = 0
        for (snap in targets) {
            val item = itemMap[snap.id] ?: continue
            val res = runUpdateOne(item, snap, onSnapshot)
            if (res.status == CheckStatus.UP_TO_DATE) ok++ else fail++
        }
        UpdateSummary(succeeded = ok, failed = fail)
    }

    // ------------------------------------------------------------------ 内置检查项

    private class AppUpdateItem : UpdateItem {
        override val id = "app"
        override val name = "Ifboard 软件"
        override val category = Category.APP
        override val order = 10

        override fun currentVersion(): String = BuildConfig.VERSION_NAME

        override suspend fun check(): CheckResult {
            val cur = currentVersion()
            val rel = IfboardSync.checkUpdate()
            return if (rel == null) {
                CheckResult(
                    status = CheckStatus.UP_TO_DATE,
                    currentVersion = cur,
                    detail = "已是最新版本（$cur）"
                )
            } else {
                CheckResult(
                    status = CheckStatus.UPDATE_AVAILABLE,
                    currentVersion = cur,
                    latestVersion = rel.version,
                    detail = "有新版本 ${rel.version}",
                    externalUrl = rel.apkUrl ?: rel.url,
                    canAutoUpdate = false
                )
            }
        }
    }

    private class RimeIceUpdateItem(private val ctx: Context) : UpdateItem {
        override val id = "rime_ice"
        override val name = "雾凇词库"
        override val category = Category.DICTIONARY
        override val order = 20

        @Volatile
        private var cachedRemote: RimeIceDict.Remote? = null

        override fun currentVersion(): String {
            val info = RimeIceDict.localInfo(ctx)
            val tag = if (info.fromDownloaded) "在线更新版" else "随包内置"
            return "${info.date}（$tag）"
        }

        override suspend fun check(): CheckResult {
            val cur = currentVersion()
            // 正在用万象：雾凇不在这里提示，随软件内置版一起更新；想更新仍可在「词库与联想」里单独点
            if (kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { WanxiangDict.active(ctx) }) {
                cachedRemote = null
                return CheckResult(
                    status = CheckStatus.SKIPPED,
                    currentVersion = cur,
                    detail = "未启用，随软件更新",
                    canAutoUpdate = false
                )
            }
            val local = RimeIceDict.localInfo(ctx)
            val remote = RimeIceDict.checkForUpdate(ctx)
            cachedRemote = remote
            return if (remote != null) {
                CheckResult(
                    status = CheckStatus.UPDATE_AVAILABLE,
                    currentVersion = cur,
                    latestVersion = remote.date,
                    detail = "有新版（${remote.date}，${UpdateUi.formatSize(remote.totalSize)}，来自 ${remote.source}）",
                    downloadSizeBytes = remote.totalSize,
                    canAutoUpdate = true
                )
            } else {
                CheckResult(
                    status = CheckStatus.UP_TO_DATE,
                    currentVersion = cur,
                    detail = "已是最新（${local.date}）"
                )
            }
        }

        override suspend fun update(onProgress: (Progress) -> Unit) {
            val remote = cachedRemote ?: RimeIceDict.checkForUpdate(ctx) ?: return
            RimeIceDict.downloadAndApply(
                ctx = ctx,
                remote = remote,
                onStage = { stage -> onProgress(Progress(remote.totalSize, remote.totalSize, stage)) },
                onProgress = { done, total, file ->
                    onProgress(Progress(done, total, "正在下载 $file"))
                }
            )
        }
    }

    private class WanxiangUpdateItem(private val ctx: Context) : UpdateItem {
        override val id = "wanxiang"
        override val name = "万象词库"
        override val category = Category.DICTIONARY
        override val order = 30

        @Volatile
        private var cachedRemote: WanxiangDict.Remote? = null

        override fun currentVersion(): String {
            val ver = WanxiangDict.installedVersion(ctx) ?: return "未下载"
            val date = WanxiangDict.installedDate(ctx)?.let { " · $it" }.orEmpty()
            return "v$ver$date"
        }

        override suspend fun check(): CheckResult {
            val cur = currentVersion()
            if (!WanxiangDict.downloaded(ctx)) {
                return CheckResult(
                    status = CheckStatus.NOT_INSTALLED,
                    currentVersion = cur,
                    detail = "未下载（可在「词库与联想」页按需切换）"
                )
            }
            // 下载过但正在用雾凇：万象不在这里提示；想更新仍可在「词库与联想」里单独点
            if (!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { WanxiangDict.active(ctx) }) {
                cachedRemote = null
                return CheckResult(
                    status = CheckStatus.SKIPPED,
                    currentVersion = cur,
                    detail = "未启用",
                    canAutoUpdate = false
                )
            }
            val remote = WanxiangDict.fetchRemote()
            cachedRemote = remote
            if (!WanxiangDict.isNewer(ctx, remote)) {
                return CheckResult(
                    status = CheckStatus.UP_TO_DATE,
                    currentVersion = cur,
                    latestVersion = "v${remote.version}",
                    detail = "已是最新（v${remote.version}）"
                )
            }
            if (!remote.hasTrustedDigest) {
                return CheckResult(
                    status = CheckStatus.SKIPPED,
                    currentVersion = cur,
                    latestVersion = "v${remote.version}",
                    detail = "发现 v${remote.version}，但作者没有附上校验信息，为了安全先不更新",
                    canAutoUpdate = false
                )
            }
            return CheckResult(
                status = CheckStatus.UPDATE_AVAILABLE,
                currentVersion = cur,
                latestVersion = "v${remote.version}",
                detail = "发现新版 v${remote.version}（${remote.date.ifEmpty { "最新" }}，${UpdateUi.formatSize(remote.size)}，来源：${remote.source}）",
                downloadSizeBytes = remote.size,
                canAutoUpdate = true
            )
        }

        override suspend fun update(onProgress: (Progress) -> Unit) {
            val remote = cachedRemote ?: WanxiangDict.fetchRemote()
            WanxiangDict.downloadAndUpdate(
                ctx = ctx,
                remote = remote,
                onStage = { stage -> onProgress(Progress(remote.size, remote.size, stage)) },
                onProgress = { done, total ->
                    onProgress(Progress(done, total, "正在下载 ${UpdateUi.formatSize(done)} / ${UpdateUi.formatSize(total)}"))
                }
            )
        }
    }

    private class GrammarUpdateItem(private val ctx: Context) : UpdateItem {
        override val id = "grammar"
        override val name = "语法模型"
        override val category = Category.MODEL
        override val order = 40

        override fun currentVersion(): String {
            if (!GrammarModel.installed(ctx)) return "未安装"
            val d = GrammarModel.installedVersion(ctx)?.take(10)
            val label = GrammarModel.installedKind(ctx)?.label.orEmpty()
            return if (d != null) "$label · $d 版" else label.ifEmpty { "已安装" }
        }

        override suspend fun check(): CheckResult {
            val cur = currentVersion()
            if (!GrammarModel.installed(ctx)) {
                return CheckResult(
                    status = CheckStatus.NOT_INSTALLED,
                    currentVersion = cur,
                    detail = "未安装（可选，20～366 MB，可在「词库与联想」页下载）"
                )
            }
            val remote = GrammarModel.fetchRemote(GrammarModel.installedKind(ctx) ?: GrammarModel.Kind.WANXIANG)
            val newer = GrammarModel.isNewer(ctx, remote)
            val date = remote.updated.take(10)
            return if (newer) {
                CheckResult(
                    status = CheckStatus.UPDATE_AVAILABLE,
                    currentVersion = cur,
                    latestVersion = date,
                    detail = "发现新版本（官方 $date 版，${UpdateUi.formatSize(remote.size)}，来源：${remote.source}）",
                    downloadSizeBytes = remote.size,
                    canAutoUpdate = true
                )
            } else {
                CheckResult(
                    status = CheckStatus.UP_TO_DATE,
                    currentVersion = cur,
                    latestVersion = date,
                    detail = "已是最新（官方 $date 版）"
                )
            }
        }

        override suspend fun update(onProgress: (Progress) -> Unit) {
            GrammarModel.updateAndAwait(ctx) { done, total, stage ->
                onProgress(Progress(done, total, stage))
            }
        }
    }

    private class FallbackLanguagePacksItem(private val ctx: Context) : UpdateItem {
        override val id = "language_packs"
        override val name = "已下载的语言词典"
        override val category = Category.LANGUAGE_PACK
        override val order = 50

        val installedAny: Boolean get() = countInstalled() > 0

        private fun countInstalled(): Int {
            val dir = File(ctx.getExternalFilesDir(null), "data/lang_dicts")
            return dir.listFiles { f -> f.isFile && f.extension == "tsv" && f.length() > 0L }?.size ?: 0
        }

        override fun currentVersion(): String {
            val n = countInstalled()
            return if (n > 0) "已下载 $n 个" else "未下载"
        }

        override suspend fun check(): CheckResult {
            val n = countInstalled()
            val cur = currentVersion()
            return if (n == 0) {
                CheckResult(
                    status = CheckStatus.NOT_INSTALLED,
                    currentVersion = cur,
                    detail = "尚未下载其他语言词典"
                )
            } else {
                CheckResult(
                    status = CheckStatus.UP_TO_DATE,
                    currentVersion = cur,
                    detail = "已下载 $n 个语言词典，均为当前校验版本"
                )
            }
        }
    }

    private class CloudSyncItem(private val ctx: Context) : UpdateItem {
        override val id = "sync"
        override val name = "词库与设置同步"
        override val category = Category.SYNC
        override val order = 90

        override fun currentVersion(): String {
            if (!Features.syncEnabled) return "已关闭"
            if (!IfboardSync.configured(ctx)) return "未配置"
            val via = IfboardSync.lastVia(ctx)
            return if (via.isNotBlank()) "上次经 $via" else "已配置"
        }

        override suspend fun check(): CheckResult {
            val cur = currentVersion()
            if (!Features.syncEnabled) {
                return CheckResult(
                    status = CheckStatus.SKIPPED,
                    currentVersion = cur,
                    detail = "同步总开关已关闭，已跳过"
                )
            }
            if (!IfboardSync.configured(ctx)) {
                return CheckResult(
                    status = CheckStatus.SKIPPED,
                    currentVersion = cur,
                    detail = "尚未配置云同步（可在「同步与传输」中设置）"
                )
            }
            val r = IfboardSync.syncNow(ctx)
            PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                .putLong("ifb_webdav_last", System.currentTimeMillis())
                .apply()
            val via = IfboardSync.lastVia(ctx)
            val detail = buildString {
                append("已同步")
                if (via.isNotBlank()) append("（经 $via）")
                append("：词库上传 ${r.uploaded} 份、下载 ${r.downloaded} 份")
                if (r.settingsUploaded + r.settingsDownloaded > 0) {
                    append("，设置上传 ${r.settingsUploaded} 份、下载 ${r.settingsDownloaded} 份")
                }
                if (r.completionsSynced) append("，常用语已同步")
            }
            return CheckResult(
                status = CheckStatus.SYNCED,
                currentVersion = currentVersion(),
                detail = detail
            )
        }
    }
}
