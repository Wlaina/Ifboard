/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「检查更新与同步」一键更新中心页面（规格 E）。
 *
 * 视觉采用暖纸 · 液态玻璃（WarmPaperUi），支持深浅色与平板宽屏居中：
 *  · 打开后自动并发检查软件、雾凇词库、万象词库、语法模型、已下载语言词典、已下载方案，并执行一次同步；
 *  · 单项检查失败互不影响，支持单项重试、单项更新、外链下载以及「全部更新」；
 *  · 大文件下载前写明预计大小，使用移动流量时先询问确认。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.MonetBackgroundView
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm

class UpdateCenterActivity : AppCompatActivity() {

    private lateinit var p: WarmPaperUi.Palette
    private lateinit var headerTitleTv: TextView
    private lateinit var headerSubtitleTv: TextView
    private lateinit var updateAllBtn: TextView
    private lateinit var recheckBtn: TextView
    private lateinit var cancelBtn: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var adapter: ItemAdapter

    private var items: List<UpdateCenter.UpdateItem> = emptyList()
    private val snapshotMap = LinkedHashMap<String, UpdateCenter.ItemSnapshot>()
    private var orderedSnapshots: List<UpdateCenter.ItemSnapshot> = emptyList()

    private var activeJob: Job? = null
    private var isChecking = false
    private var isUpdating = false

    private fun dp(v: Float) = WarmPaperUi.dp(this, v)
    private fun dpf(v: Float) = WarmPaperUi.dpf(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Ifboard_Page)
        super.onCreate(savedInstanceState)
        WarmPaperUi.enableEdgeToEdge(this)
        p = WarmPaperUi.palette(this)

        onBackPressedDispatcher.addCallback(this) {
            handleBack()
        }

        val root = FrameLayout(this)
        root.addView(MonetBackgroundView(this), FrameLayout.LayoutParams(-1, -1))

        val toolbar = Toolbar(this).apply {
            elevation = 0f
            setTitleTextAppearance(this@UpdateCenterActivity, R.style.TextAppearance_Ifboard_Title)
        }

        val maxContentWidth = minOf(resources.displayMetrics.widthPixels, dp(680f))
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        column.addView(
            buildHeaderCard(),
            LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(16f), dp(8f), dp(16f), dp(10f))
            }
        )

        adapter = ItemAdapter()
        recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@UpdateCenterActivity)
            this.adapter = this@UpdateCenterActivity.adapter
            itemAnimator = null
            clipToPadding = false
            setPadding(dp(16f), dp(2f), dp(16f), dp(28f))
        }
        column.addView(recycler, LinearLayout.LayoutParams(-1, 0, 1f))

        val centerHost = FrameLayout(this)
        centerHost.addView(
            column,
            FrameLayout.LayoutParams(maxContentWidth, -1, Gravity.CENTER_HORIZONTAL)
        )

        root.addView(centerHost, FrameLayout.LayoutParams(-1, -1))
        root.addView(toolbar, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            toolbar.setPadding(bars.left, bars.top, bars.right, 0)
            toolbar.post {
                centerHost.setPadding(bars.left, toolbar.height, bars.right, 0)
                recycler.setPadding(dp(16f), dp(2f), dp(16f), dp(28f) + bars.bottom)
            }
            insets
        }

        setContentView(root)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "检查更新"
        WarmPaperUi.styleGlassToolbar(toolbar)

        startCheckAll()
    }

    override fun onSupportNavigateUp(): Boolean {
        handleBack()
        return true
    }

    private fun handleBack() {
        if (isUpdating) {
            AlertDialog.Builder(this)
                .setTitle("正在下载更新")
                .setMessage("离开当前页面将取消尚未完成的下载（语法模型会继续在后台保留进度）。确定返回吗？")
                .setPositiveButton("确定返回") { _, _ ->
                    activeJob?.cancel()
                    finish()
                }
                .setNegativeButton("取消", null)
                .create()
                .showWarm(destructive = true)
        } else {
            activeJob?.cancel()
            finish()
        }
    }

    override fun onDestroy() {
        activeJob?.cancel()
        super.onDestroy()
    }

    private fun buildHeaderCard(): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(16f), dp(18f), dp(16f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(20f)
                setColor(p.cardBg)
                setStroke(maxOf(1, dp(1f)), p.borderStrong)
            }
        }

        headerTitleTv = TextView(this).apply {
            text = "正在检查…"
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(p.text)
        }
        headerSubtitleTv = TextView(this).apply {
            text = "检查软件、词库和模型后执行同步"
            textSize = 13f
            setTextColor(p.textSecondary)
            setLineSpacing(dpf(2f), 1.05f)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        updateAllBtn = TextView(this).apply {
            text = "全部更新"
            maxLines = 1
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(p.onBrand)
            gravity = Gravity.CENTER
            setPadding(dp(18f), dp(9f), dp(18f), dp(9f))
            background = WarmPaperUi.pillRipple(this@UpdateCenterActivity, p.brand)
            visibility = View.GONE
            setOnClickListener { confirmAndRunUpdateAll() }
        }

        recheckBtn = TextView(this).apply {
            text = "重新检查"
            maxLines = 1
            textSize = 13.5f
            setTextColor(p.text)
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            background = WarmPaperUi.pillRipple(this@UpdateCenterActivity, p.surface, p.borderStrong, 1f)
            setOnClickListener { startCheckAll() }
        }

        cancelBtn = TextView(this).apply {
            text = "取消"
            textSize = 13.5f
            setTextColor(p.error)
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            background = WarmPaperUi.pillRipple(
                this@UpdateCenterActivity,
                ColorUtils.setAlphaComponent(p.error, 26),
                ColorUtils.setAlphaComponent(p.error, 120),
                1f
            )
            visibility = View.GONE
            setOnClickListener {
                activeJob?.cancel()
                if (GrammarModel.busy) GrammarModel.cancel()
                if (RimeIceDict.busy) RimeIceDict.cancel()
                if (WanxiangDict.busy) WanxiangDict.cancel()
            }
        }

        btnRow.addView(updateAllBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) })
        btnRow.addView(recheckBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) })
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(-2, -2))

        card.addView(headerTitleTv, LinearLayout.LayoutParams(-1, -2))
        card.addView(headerSubtitleTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4f) })
        card.addView(btnRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14f) })
        return card
    }

    private fun startCheckAll() {
        if (isChecking || isUpdating) return
        activeJob?.cancel()
        isChecking = true

        rebuildListAndHeader()

        activeJob = lifecycleScope.launch {
            try {
                // 要读一堆词库文件、解密几个密码，不放在界面线程
                val (fresh, first) = withContext(Dispatchers.IO) {
                    val list = UpdateCenter.buildDefaultItems(applicationContext)
                    list to UpdateCenter.initialSnapshots(list)
                }
                items = fresh
                snapshotMap.clear()
                first.forEach { snapshotMap[it.id] = it }
                rebuildListAndHeader()
                withContext(Dispatchers.IO) { UpdateCenter.runCheckAll(items) { snap ->
                    runOnUiThread {
                        // 已经取消了：晚到的「正在检查」不能再盖上去
                        if (isFinishing || isDestroyed || !isChecking) return@runOnUiThread
                        snapshotMap[snap.id] = snap
                        rebuildListAndHeader()
                    }
                } }
            } catch (e: CancellationException) {
                // 用户取消
                for (key in snapshotMap.keys.toList()) {
                    val old = snapshotMap[key] ?: continue
                    if (old.status == UpdateCenter.CheckStatus.CHECKING || old.status == UpdateCenter.CheckStatus.PENDING) {
                        snapshotMap[key] = old.copy(status = UpdateCenter.CheckStatus.SKIPPED, detail = "已取消检查")
                    }
                }
            } finally {
                isChecking = false
                rebuildListAndHeader()
            }
        }
    }

    private fun retrySingleCheck(itemId: String) {
        if (isChecking || isUpdating) return
        val item = items.firstOrNull { it.id == itemId } ?: return
        val cur = snapshotMap[itemId] ?: return
        isChecking = true
        snapshotMap[itemId] = cur.copy(
            status = UpdateCenter.CheckStatus.CHECKING,
            detail = if (item.category == UpdateCenter.Category.SYNC) "正在重试同步…" else "正在重新检查…"
        )
        rebuildListAndHeader()

        activeJob = lifecycleScope.launch {
            try {
                val res = withContext(Dispatchers.IO) { item.check() }
                snapshotMap[itemId] = cur.copy(
                    currentVersion = res.currentVersion,
                    status = res.status,
                    latestVersion = res.latestVersion,
                    detail = res.detail,
                    downloadSizeBytes = res.downloadSizeBytes,
                    externalUrl = res.externalUrl,
                    canAutoUpdate = res.canAutoUpdate,
                    progress = null
                )
            } catch (e: CancellationException) {
                snapshotMap[itemId] = cur.copy(status = UpdateCenter.CheckStatus.SKIPPED, detail = "已取消")
            } catch (e: Throwable) {
                snapshotMap[itemId] = cur.copy(
                    status = UpdateCenter.CheckStatus.FAILED,
                    detail = e.message?.takeIf { it.isNotBlank() } ?: "检查失败"
                )
            } finally {
                isChecking = false
                rebuildListAndHeader()
            }
        }
    }

    private fun confirmAndRunUpdateOne(snap: UpdateCenter.ItemSnapshot) {
        if (isChecking || isUpdating) return
        val item = items.firstOrNull { it.id == snap.id } ?: return
        val size = snap.downloadSizeBytes
        val detail = buildString {
            append("即将更新：").append(snap.name)
            snap.latestVersion?.let { append("（目标版本 ").append(it).append("）") }
        }
        val needsConfirm = (size == null || size >= LARGE_DOWNLOAD_THRESHOLD) || UpdateUi.isMeteredNetwork(this)
        if (needsConfirm) {
            UpdateUi.confirmDownload(
                ctx = this,
                title = "更新 ${snap.name}",
                sizeBytes = size,
                detail = detail
            ) {
                launchSingleUpdate(item, snap)
            }
        } else {
            launchSingleUpdate(item, snap)
        }
    }

    private fun launchSingleUpdate(item: UpdateCenter.UpdateItem, snap: UpdateCenter.ItemSnapshot) {
        isUpdating = true
        rebuildListAndHeader()
        activeJob = lifecycleScope.launch {
            try {
                val res = UpdateCenter.runUpdateOne(item, snap) { updated ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        snapshotMap[updated.id] = updated
                        rebuildListAndHeader()
                    }
                }
                if (res.status == UpdateCenter.CheckStatus.UP_TO_DATE) {
                    Toast.makeText(this@UpdateCenterActivity, "${snap.name}已更新完成", Toast.LENGTH_SHORT).show()
                }
            } catch (_: CancellationException) {
                Toast.makeText(this@UpdateCenterActivity, "已取消更新", Toast.LENGTH_SHORT).show()
            } finally {
                isUpdating = false
                rebuildListAndHeader()
            }
        }
    }

    private fun confirmAndRunUpdateAll() {
        if (isChecking || isUpdating) return
        val list = orderedSnapshots
        val targets = list.filter { it.status == UpdateCenter.CheckStatus.UPDATE_AVAILABLE && it.canAutoUpdate }
        if (targets.isEmpty()) return

        val totalBytes = UpdateCenter.totalAutoUpdateBytes(list)
        val names = targets.joinToString("、") { it.name }
        UpdateUi.confirmDownload(
            ctx = this,
            title = "全部更新（共 ${targets.size} 项）",
            sizeBytes = totalBytes,
            detail = "将依次更新：$names。\n每项均在校验通过后再替换，失败自动回滚且不影响其余项目。"
        ) {
            launchUpdateAll()
        }
    }

    private fun launchUpdateAll() {
        isUpdating = true
        rebuildListAndHeader()
        activeJob = lifecycleScope.launch {
            try {
                val summary = UpdateCenter.runUpdateAll(items, HashMap(snapshotMap)) { updated ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        snapshotMap[updated.id] = updated
                        rebuildListAndHeader()
                    }
                }
                val msg = when {
                    summary.failed == 0 && summary.succeeded > 0 -> "全部 ${summary.succeeded} 项更新已完成"
                    summary.succeeded > 0 && summary.failed > 0 -> "完成 ${summary.succeeded} 项，另有 ${summary.failed} 项失败"
                    summary.failed > 0 -> "${summary.failed} 项更新失败，可点单项重试"
                    else -> "没有需要更新的项目"
                }
                Toast.makeText(this@UpdateCenterActivity, msg, Toast.LENGTH_LONG).show()
            } catch (_: CancellationException) {
                Toast.makeText(this@UpdateCenterActivity, "已取消批量更新", Toast.LENGTH_SHORT).show()
            } finally {
                isUpdating = false
                rebuildListAndHeader()
            }
        }
    }

    private fun rebuildListAndHeader() {
        orderedSnapshots = snapshotMap.values.sortedBy { it.order }
        adapter.notifyDataSetChanged()

        val autoCount = UpdateCenter.updatableCount(orderedSnapshots)
        val extCount = orderedSnapshots.count {
            it.status == UpdateCenter.CheckStatus.UPDATE_AVAILABLE && !it.canAutoUpdate && it.externalUrl != null
        }
        val failedCount = orderedSnapshots.count { it.status == UpdateCenter.CheckStatus.FAILED }
        val cancelledCount = orderedSnapshots.count {
            it.status == UpdateCenter.CheckStatus.SKIPPED && it.detail.startsWith("已取消")
        }
        val skippedCount = orderedSnapshots.count { it.status == UpdateCenter.CheckStatus.SKIPPED } - cancelledCount
        val totalBytes = UpdateCenter.totalAutoUpdateBytes(orderedSnapshots)

        when {
            isUpdating -> {
                headerTitleTv.text = "正在更新…"
                headerSubtitleTv.text = "更新完成前请勿离开此页"
            }
            isChecking -> {
                val done = orderedSnapshots.count {
                    it.status != UpdateCenter.CheckStatus.PENDING && it.status != UpdateCenter.CheckStatus.CHECKING
                }
                headerTitleTv.text = "正在检查（$done / ${orderedSnapshots.size}）"
                headerSubtitleTv.text = "检查软件、词库和模型后执行同步"
            }
            autoCount > 0 -> {
                val sizePart = totalBytes?.let { "（预计 ${UpdateUi.formatSize(it)}）" }.orEmpty()
                headerTitleTv.text = "${autoCount + extCount} 项可更新"
                headerSubtitleTv.text = "$autoCount 项可直接更新$sizePart" +
                    (if (extCount > 0) "，软件更新需下载安装包" else "") +
                    (if (failedCount > 0) "；$failedCount 项检查失败" else "")
            }
            extCount > 0 -> {
                headerTitleTv.text = "Ifboard 有新版本"
                headerSubtitleTv.text = when {
                    cancelledCount > 0 -> "$cancelledCount 项未检查"
                    failedCount > 0 -> "$failedCount 项失败，可单独重试"
                    else -> "详见下方各项状态"
                }
            }
            cancelledCount > 0 -> {
                headerTitleTv.text = "检查已取消"
                headerSubtitleTv.text = "$cancelledCount 项未检查"
            }
            failedCount > 0 -> {
                headerTitleTv.text = "$failedCount 项检查失败"
                headerSubtitleTv.text = "可单独重试失败项目"
            }
            skippedCount > 0 -> {
                headerTitleTv.text = "没有发现更新"
                headerSubtitleTv.text = "已跳过 $skippedCount 项"
            }
            else -> {
                headerTitleTv.text = "已是最新"
                headerSubtitleTv.text = "检查完成"
            }
        }

        val showUpdateAll = !isChecking && !isUpdating && autoCount > 0
        updateAllBtn.visibility = if (showUpdateAll) View.VISIBLE else View.GONE
        if (showUpdateAll) {
            val sizeTag = totalBytes?.let { "（${UpdateUi.formatSize(it)}）" }.orEmpty()
            updateAllBtn.text = "全部更新$sizeTag"
        }

        recheckBtn.visibility = if (!isChecking && !isUpdating) View.VISIBLE else View.GONE
        cancelBtn.visibility = if (isChecking || isUpdating) View.VISIBLE else View.GONE
    }

    private fun statusAppearance(status: UpdateCenter.CheckStatus): Pair<String, Int> = when (status) {
        UpdateCenter.CheckStatus.PENDING -> "等待中" to p.muted
        UpdateCenter.CheckStatus.CHECKING -> "检查中" to p.brand
        UpdateCenter.CheckStatus.UP_TO_DATE -> "已是最新" to p.sage
        UpdateCenter.CheckStatus.UPDATE_AVAILABLE -> "有更新" to p.brand
        UpdateCenter.CheckStatus.UPDATING -> "更新中" to p.brand
        UpdateCenter.CheckStatus.NOT_INSTALLED -> "未安装" to p.muted
        UpdateCenter.CheckStatus.SKIPPED -> "已跳过" to p.amber
        UpdateCenter.CheckStatus.SYNCED -> "已同步" to p.sage
        UpdateCenter.CheckStatus.FAILED -> "失败" to p.error
    }

    private inner class ItemAdapter : RecyclerView.Adapter<ItemHolder>() {
        override fun getItemCount(): Int = orderedSnapshots.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ItemHolder {
            val card = LinearLayout(this@UpdateCenterActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpf(18f)
                    setColor(p.cardBg)
                    setStroke(maxOf(1, dp(1f)), p.borderStrong)
                }
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(10f)
                }
            }

            val topRow = LinearLayout(this@UpdateCenterActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleTv = TextView(this@UpdateCenterActivity).apply {
                textSize = 15.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(p.text)
            }
            val badgeTv = TextView(this@UpdateCenterActivity).apply {
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(10f), dp(3f), dp(10f), dp(3f))
            }
            topRow.addView(titleTv, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8f) })
            topRow.addView(badgeTv, LinearLayout.LayoutParams(-2, -2))

            val versionTv = TextView(this@UpdateCenterActivity).apply {
                textSize = 12.5f
                setTextColor(p.muted)
            }

            val detailTv = TextView(this@UpdateCenterActivity).apply {
                textSize = 13.5f
                setTextColor(p.textSecondary)
                setLineSpacing(dpf(2f), 1.05f)
            }

            val progressBar = ProgressBar(
                this@UpdateCenterActivity,
                null,
                android.R.attr.progressBarStyleHorizontal
            ).apply {
                max = 100
                progressTintList = ColorStateList.valueOf(p.brand)
                indeterminateTintList = ColorStateList.valueOf(p.brand)
                visibility = View.GONE
            }

            val actionRow = LinearLayout(this@UpdateCenterActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                visibility = View.GONE
            }
            val actionBtn = TextView(this@UpdateCenterActivity).apply {
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
            }
            actionRow.addView(actionBtn, LinearLayout.LayoutParams(-2, -2))

            card.addView(topRow, LinearLayout.LayoutParams(-1, -2))
            card.addView(versionTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4f) })
            card.addView(detailTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6f) })
            card.addView(progressBar, LinearLayout.LayoutParams(-1, dp(5f)).apply { topMargin = dp(10f) })
            card.addView(actionRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10f) })

            return ItemHolder(card, titleTv, badgeTv, versionTv, detailTv, progressBar, actionRow, actionBtn)
        }

        override fun onBindViewHolder(holder: ItemHolder, position: Int) {
            val snap = orderedSnapshots[position]
            holder.titleTv.text = snap.name

            val (badgeText, badgeColor) = statusAppearance(snap.status)
            holder.badgeTv.text = badgeText
            holder.badgeTv.setTextColor(badgeColor)
            holder.badgeTv.background = WarmPaperUi.pillDrawable(
                this@UpdateCenterActivity,
                ColorUtils.setAlphaComponent(badgeColor, 28)
            )

            holder.versionTv.text = buildString {
                append("当前：").append(snap.currentVersion)
                if (snap.status == UpdateCenter.CheckStatus.UPDATE_AVAILABLE && !snap.latestVersion.isNullOrBlank()) {
                    append("  →  最新：").append(snap.latestVersion)
                }
            }
            holder.detailTv.text = snap.detail
            val duplicateStatus = snap.status == UpdateCenter.CheckStatus.UP_TO_DATE &&
                snap.detail.startsWith("已是最新")
            holder.detailTv.visibility = if (duplicateStatus) View.GONE else View.VISIBLE

            when (snap.status) {
                UpdateCenter.CheckStatus.CHECKING -> {
                    holder.progressBar.visibility = View.VISIBLE
                    holder.progressBar.isIndeterminate = true
                }
                UpdateCenter.CheckStatus.UPDATING -> {
                    holder.progressBar.visibility = View.VISIBLE
                    val pct = snap.progress?.percent
                    if (pct != null) {
                        holder.progressBar.isIndeterminate = false
                        holder.progressBar.progress = pct
                    } else {
                        holder.progressBar.isIndeterminate = true
                    }
                }
                else -> {
                    holder.progressBar.visibility = View.GONE
                }
            }

            val busy = isChecking || isUpdating
            when {
                snap.status == UpdateCenter.CheckStatus.UPDATE_AVAILABLE && snap.canAutoUpdate -> {
                    holder.actionRow.visibility = View.VISIBLE
                    val sizeHint = snap.downloadSizeBytes?.let { "（${UpdateUi.formatSize(it)}）" }.orEmpty()
                    holder.actionBtn.text = "更新$sizeHint"
                    holder.actionBtn.setTextColor(p.onBrand)
                    holder.actionBtn.background = WarmPaperUi.pillRipple(this@UpdateCenterActivity, p.brand)
                    holder.actionBtn.isEnabled = !busy
                    holder.actionBtn.alpha = if (busy) 0.45f else 1f
                    holder.actionBtn.setOnClickListener { confirmAndRunUpdateOne(snap) }
                }
                snap.status == UpdateCenter.CheckStatus.UPDATE_AVAILABLE && !snap.externalUrl.isNullOrBlank() -> {
                    holder.actionRow.visibility = View.VISIBLE
                    holder.actionBtn.text = "查看新版"
                    holder.actionBtn.setTextColor(p.onBrand)
                    holder.actionBtn.background = WarmPaperUi.pillRipple(this@UpdateCenterActivity, p.brand)
                    holder.actionBtn.isEnabled = true
                    holder.actionBtn.alpha = 1f
                    holder.actionBtn.setOnClickListener {
                        // 先让人看更新内容，再决定下不下载
                        UpdateUi.checkUpdate(this@UpdateCenterActivity, verbose = true)
                    }
                }
                snap.status == UpdateCenter.CheckStatus.FAILED -> {
                    holder.actionRow.visibility = View.VISIBLE
                    holder.actionBtn.text = "重试"
                    holder.actionBtn.setTextColor(p.text)
                    holder.actionBtn.background = WarmPaperUi.pillRipple(
                        this@UpdateCenterActivity,
                        p.surface,
                        p.borderStrong,
                        1f
                    )
                    holder.actionBtn.isEnabled = !busy
                    holder.actionBtn.alpha = if (busy) 0.45f else 1f
                    holder.actionBtn.setOnClickListener { retrySingleCheck(snap.id) }
                }
                else -> {
                    holder.actionRow.visibility = View.GONE
                    holder.actionBtn.setOnClickListener(null)
                }
            }
        }
    }

    private class ItemHolder(
        val card: LinearLayout,
        val titleTv: TextView,
        val badgeTv: TextView,
        val versionTv: TextView,
        val detailTv: TextView,
        val progressBar: ProgressBar,
        val actionRow: LinearLayout,
        val actionBtn: TextView
    ) : RecyclerView.ViewHolder(card)

    companion object {
        /** 超过 5 MB 视为大文件，下载前一律弹出预计大小确认框 */
        private const val LARGE_DOWNLOAD_THRESHOLD = 5L * 1024 * 1024
    }
}
