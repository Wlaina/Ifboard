/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 个人补全词条管理页（ifb_completions.txt，安卓与电脑共用，随设置同步）。
 * 支持卡片列表、实时搜索、排序、底部弹层编辑与候选栏预览、左滑/多选可撤销删除、批量导入导出与空态示例引导。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.MonetBackgroundView
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm

class CompletionsActivity : AppCompatActivity() {

    private var document = CompletionsStore.Document(emptyList(), 1L)
    private var visibleEntries: List<CompletionsStore.Entry> = emptyList()
    private var usageCounts: Map<String, Int> = emptyMap()
    private var sortMode = CompletionsStore.SortMode.DEFAULT
    private var selectionMode = false
    private val selectedIds = LinkedHashSet<Long>()

    private lateinit var p: WarmPaperUi.Palette
    private lateinit var coordinator: CoordinatorLayout
    private lateinit var searchInput: EditText
    private lateinit var sortChip: TextView
    private lateinit var summaryText: TextView
    private lateinit var multiBar: LinearLayout
    private lateinit var multiCountText: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyScroll: ScrollView
    private lateinit var noMatchText: TextView
    private lateinit var fab: ImageButton
    private lateinit var adapter: EntryAdapter

    private var bottomBarInset = 0

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val text = CompletionsStore.exportEntries(document.entries)
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        ?: error("无法写入文件")
                }.isSuccess
            }
            Toast.makeText(
                this@CompletionsActivity,
                if (ok) "已导出 ${document.entries.size} 条" else "导出失败",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun dp(v: Float) = WarmPaperUi.dp(this, v)
    private fun dpf(v: Float) = WarmPaperUi.dpf(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Ifboard_Page)
        super.onCreate(savedInstanceState)
        WarmPaperUi.enableEdgeToEdge(this)
        p = WarmPaperUi.palette(this)

        onBackPressedDispatcher.addCallback(this) {
            if (selectionMode) {
                exitSelectionMode()
            } else {
                finish()
            }
        }

        val root = FrameLayout(this)
        root.addView(MonetBackgroundView(this), FrameLayout.LayoutParams(-1, -1))

        val toolbar = Toolbar(this).apply {
            elevation = 0f
            setTitleTextAppearance(this@CompletionsActivity, R.style.TextAppearance_Ifboard_Title)
        }

        // 平板宽屏限宽居中（最大 680dp）
        val maxContentWidth = minOf(resources.displayMetrics.widthPixels, dp(680f))
        coordinator = CoordinatorLayout(this)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 顶部搜索 + 排序行
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
        }
        searchInput = EditText(this).apply {
            hint = "搜索内容或触发字母"
            textSize = 14.5f
            isSingleLine = true
            setTextColor(p.text)
            setHintTextColor(p.muted)
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            background = WarmPaperUi.pillDrawable(this@CompletionsActivity, p.cardBg, p.borderStrong, 0.9f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = refreshList()
            })
        }
        sortChip = TextView(this).apply {
            text = sortMode.label
            textSize = 13f
            setTextColor(p.brandInk)
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = WarmPaperUi.pillRipple(this@CompletionsActivity, p.brandSoft, p.borderStrong, 0.8f)
            setOnClickListener { showSortMenu(it) }
        }
        topRow.addView(searchInput, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8f) })
        topRow.addView(sortChip, LinearLayout.LayoutParams(-2, -2))

        // 概要提示栏
        summaryText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(p.muted)
            setPadding(dp(20f), dp(0f), dp(20f), dp(8f))
        }

        // 多选操作栏（平时隐藏）
        multiBar = buildMultiSelectBar()

        // 列表 / 空态容器
        val contentHost = FrameLayout(this)
        adapter = EntryAdapter()
        recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@CompletionsActivity)
            this.adapter = this@CompletionsActivity.adapter
            clipToPadding = false
            setPadding(dp(16f), dp(2f), dp(16f), dp(88f))
        }
        attachSwipeToDelete()

        emptyScroll = buildEmptyGuideView()
        noMatchText = TextView(this).apply {
            text = "没有找到"
            textSize = 14.5f
            setTextColor(p.muted)
            gravity = Gravity.CENTER
            setPadding(dp(24f), dp(48f), dp(24f), dp(48f))
            visibility = View.GONE
        }

        contentHost.addView(recycler, FrameLayout.LayoutParams(-1, -1))
        contentHost.addView(emptyScroll, FrameLayout.LayoutParams(-1, -1))
        contentHost.addView(noMatchText, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))

        column.addView(topRow)
        column.addView(summaryText)
        column.addView(multiBar)
        column.addView(contentHost, LinearLayout.LayoutParams(-1, 0, 1f))

        coordinator.addView(column, CoordinatorLayout.LayoutParams(-1, -1))

        // 右下角添加 FAB
        fab = ImageButton(this).apply {
            setImageResource(R.drawable.ic_baseline_plus_24)
            imageTintList = ColorStateList.valueOf(p.onBrand)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "添加常用语"
            elevation = dpf(6f)
            background = WarmPaperUi.pillRipple(this@CompletionsActivity, p.brand)
            setOnClickListener { openEditorSheet(editing = null) }
        }
        coordinator.addView(
            fab,
            CoordinatorLayout.LayoutParams(dp(56f), dp(56f)).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                rightMargin = dp(20f)
                bottomMargin = dp(20f)
            }
        )

        val centerHost = FrameLayout(this)
        centerHost.addView(
            coordinator,
            FrameLayout.LayoutParams(maxContentWidth, -1, Gravity.CENTER_HORIZONTAL)
        )

        root.addView(centerHost, FrameLayout.LayoutParams(-1, -1))
        root.addView(toolbar, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            bottomBarInset = bars.bottom
            toolbar.setPadding(bars.left, bars.top, bars.right, 0)
            toolbar.post {
                centerHost.setPadding(bars.left, toolbar.height, bars.right, 0)
                recycler.setPadding(dp(16f), dp(2f), dp(16f), dp(88f) + bars.bottom)
                emptyScroll.setPadding(dp(16f), dp(8f), dp(16f), dp(88f) + bars.bottom)
                (fab.layoutParams as? CoordinatorLayout.LayoutParams)?.let { lp ->
                    lp.bottomMargin = dp(20f) + bars.bottom
                    fab.layoutParams = lp
                }
            }
            insets
        }

        setContentView(root)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "常用语"
        WarmPaperUi.styleGlassToolbar(toolbar)

        loadData()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_IMPORT, 0, "批量导入").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(0, MENU_EXPORT, 1, "导出").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(0, MENU_MULTI_SELECT, 2, "多选删除").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        MENU_IMPORT -> {
            showBatchImportDialog()
            true
        }
        MENU_EXPORT -> {
            showExportDialog()
            true
        }
        MENU_MULTI_SELECT -> {
            if (document.entries.isEmpty()) {
                Toast.makeText(this, "暂无常用语", Toast.LENGTH_SHORT).show()
            } else if (selectionMode) {
                exitSelectionMode()
            } else {
                enterSelectionMode()
            }
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        if (selectionMode) {
            exitSelectionMode()
        } else {
            finish()
        }
        return true
    }

    // ------------------------------------------------------------------ 数据加载与持久化

    /** 每次编辑加一：读盘或保存回来时页面又有了新改动，就不拿旧内容盖掉 */
    private var editSeq = 0
    private var loaded = false

    override fun onStart() {
        super.onStart()
        // 离开期间云端可能同步下来新词
        if (loaded) loadData()
    }

    /** 换成磁盘上的最新内容；编号会重排，所以多选按内容对上 */
    private fun applyText(text: String) {
        val next = CompletionsStore.parse(text)
        val picked = document.entries.filter { it.id in selectedIds }.map { it.trigger to it.value }.toSet()
        document = next
        selectedIds.clear()
        next.entries.filter { (it.trigger to it.value) in picked }.mapTo(selectedIds) { it.id }
        refreshList()
    }

    private fun loadData() {
        if (!loaded) summaryText.text = "正在读取…"
        val seq = editSeq
        lifecycleScope.launch {
            val (text, counts) = withContext(Dispatchers.IO) {
                val raw = WordLearner.readManual(this@CompletionsActivity)
                val learned = runCatching { WordLearner.listLearned(this@CompletionsActivity) }.getOrDefault(emptyList())
                val countMap = HashMap<String, Int>(learned.size)
                for (w in learned) {
                    countMap[w.word.lowercase()] = w.count
                }
                raw to countMap
            }
            loaded = true
            usageCounts = counts
            if (seq == editSeq) applyText(text) else refreshList()
        }
    }

    private fun saveDocument(newDoc: CompletionsStore.Document, toastText: String? = null) {
        val before = document.serialize()
        val after = newDoc.serialize()
        document = newDoc
        val seq = ++editSeq
        refreshList()
        val app = applicationContext
        // 用应用级的协程：点完保存马上返回也要写完。多次保存按点的顺序排队
        FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.Main.immediate) {
            val merged = saveLock.withLock {
                withContext(Dispatchers.IO) {
                    runCatching { WordLearner.applyManualEdit(app, before, after) }.getOrNull()
                }
            }
            if (merged != null) {
                IfboardSync.requestLightPush(app)
                if (seq == editSeq && !isDestroyed && merged != after) applyText(merged)
                if (toastText != null) Toast.makeText(app, toastText, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(app, "保存失败，请重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refreshList() {
        val q = searchInput.text?.toString().orEmpty()
        visibleEntries = CompletionsStore.filterAndSort(document.entries, q, sortMode, usageCounts)
        selectedIds.retainAll(document.entries.map { it.id }.toSet())
        if (selectionMode && document.entries.isEmpty()) {
            selectionMode = false
        }
        sortChip.text = sortMode.label
        adapter.notifyDataSetChanged()

        val total = document.entries.size
        when {
            total == 0 -> {
                summaryText.visibility = View.GONE
                recycler.visibility = View.GONE
                noMatchText.visibility = View.GONE
                emptyScroll.visibility = View.VISIBLE
            }
            visibleEntries.isEmpty() -> {
                summaryText.visibility = View.VISIBLE
                summaryText.text = "共 $total 条，没有搜到"
                recycler.visibility = View.GONE
                emptyScroll.visibility = View.GONE
                noMatchText.visibility = View.VISIBLE
            }
            else -> {
                summaryText.visibility = View.VISIBLE
                summaryText.text = if (q.isBlank()) {
                    if (canReorder()) "共 $total 条 · 长按拖动排序，左滑删除" else "共 $total 条 · 左滑删除，长按多选"
                } else {
                    "找到 ${visibleEntries.size} / $total 条"
                }
                recycler.visibility = View.VISIBLE
                emptyScroll.visibility = View.GONE
                noMatchText.visibility = View.GONE
            }
        }
        updateSelectionUi()
    }

    // ------------------------------------------------------------------ 排序与多选删除（可撤销）

    private fun showSortMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            CompletionsStore.SortMode.entries.forEachIndexed { idx, mode ->
                menu.add(0, idx, idx, mode.label).apply {
                    isCheckable = true
                    isChecked = mode == sortMode
                }
            }
            setOnMenuItemClickListener { item ->
                sortMode = CompletionsStore.SortMode.entries[item.itemId]
                refreshList()
                true
            }
            show()
        }
    }

    private fun buildMultiSelectBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(16f)
                setColor(p.surface)
                setStroke(dp(1f), p.borderStrong)
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                leftMargin = dp(16f)
                rightMargin = dp(16f)
                bottomMargin = dp(8f)
            }
            visibility = View.GONE
        }
        multiCountText = TextView(this).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(p.text)
        }
        val selectAllBtn = makeSmallPillButton("全选", p.surface, p.textSecondary, stroke = true) {
            if (selectedIds.size == visibleEntries.size && visibleEntries.isNotEmpty()) {
                selectedIds.clear()
            } else {
                selectedIds.addAll(visibleEntries.map { it.id })
            }
            adapter.notifyDataSetChanged()
            updateSelectionUi()
        }
        val deleteBtn = makeSmallPillButton("删除", WarmPaperUi.ERROR_FILL, Color.WHITE, stroke = false) {
            if (selectedIds.isEmpty()) return@makeSmallPillButton
            val ids = selectedIds.toSet()
            exitSelectionMode()
            deleteWithUndo(ids)
        }
        val cancelBtn = makeSmallPillButton("完成", p.brandSoft, p.brandInk, stroke = false) {
            exitSelectionMode()
        }

        bar.addView(multiCountText, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(selectAllBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6f) })
        bar.addView(deleteBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6f) })
        bar.addView(cancelBtn, LinearLayout.LayoutParams(-2, -2))
        return bar
    }

    private fun makeSmallPillButton(
        label: String,
        bgColor: Int,
        textColor: Int,
        stroke: Boolean,
        onClick: () -> Unit
    ): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        setTextColor(textColor)
        gravity = Gravity.CENTER
        setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
        background = WarmPaperUi.pillRipple(
            this@CompletionsActivity,
            bgColor,
            if (stroke) p.borderStrong else Color.TRANSPARENT,
            if (stroke) 0.9f else 0f
        )
        setOnClickListener { onClick() }
    }

    private fun enterSelectionMode(initialId: Long? = null) {
        selectionMode = true
        selectedIds.clear()
        if (initialId != null) selectedIds += initialId
        adapter.notifyDataSetChanged()
        updateSelectionUi()
    }

    private fun exitSelectionMode() {
        selectionMode = false
        selectedIds.clear()
        adapter.notifyDataSetChanged()
        updateSelectionUi()
    }

    private fun updateSelectionUi() {
        multiBar.visibility = if (selectionMode) View.VISIBLE else View.GONE
        fab.visibility = if (selectionMode) View.GONE else View.VISIBLE
        if (selectionMode) {
            multiCountText.text = "已选 ${selectedIds.size} 项"
        }
    }

    /** 编辑窗口开着时列表可能因同步换过一遍，编号要重新对上 */
    private fun currentIdOf(e: CompletionsStore.Entry): Long? =
        (document.entries.firstOrNull { it == e }
            ?: document.entries.firstOrNull { it.trigger == e.trigger && it.value == e.value })?.id

    private fun deleteWithUndo(ids: Set<Long>) {
        if (ids.isEmpty()) return
        val before = document
        val removedCount = before.entries.count { it.id in ids }
        if (removedCount == 0) return
        val after = before.removeByIds(ids)
        saveDocument(after)
        val msg = if (removedCount == 1) "已删除 1 条" else "已删除 $removedCount 条"
        Snackbar.make(coordinator, msg, Snackbar.LENGTH_LONG)
            .setBackgroundTint(p.dialogBg)
            .setTextColor(p.text)
            .setActionTextColor(p.brand)
            .setAction("撤销") {
                // 只把删掉的放回去，这几秒里别处加的词不动
                val restored = CompletionsStore.merge(after.serialize(), before.serialize(), document.serialize())
                saveDocument(CompletionsStore.parse(restored), "已恢复 $removedCount 条")
            }
            .apply {
                val lp = view.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null) {
                    lp.bottomMargin = dp(16f) + bottomBarInset
                    view.layoutParams = lp
                }
            }
            .show()
    }

    /** 搜索结果和按别的方式排的列表不是真正的先后，拖了也说不清放哪儿 */
    private fun canReorder() = !selectionMode && sortMode == CompletionsStore.SortMode.DEFAULT &&
        searchInput.text.isNullOrBlank()

    private fun attachSwipeToDelete() {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WarmPaperUi.ERROR_FILL }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dpf(14f)
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.RIGHT
        }
        val helper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.LEFT
        ) {
            private var dragged: CompletionsStore.Entry? = null
            private var moved = false

            override fun getDragDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int =
                if (canReorder()) super.getDragDirs(recyclerView, viewHolder) else 0

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState != ItemTouchHelper.ACTION_STATE_DRAG || viewHolder == null) return
                dragged = visibleEntries.getOrNull(viewHolder.bindingAdapterPosition)
                moved = false
                viewHolder.itemView.animate().scaleX(1.03f).scaleY(1.03f).setDuration(120).start()
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                val entry = dragged ?: return
                dragged = null
                viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                if (!moved) {
                    currentIdOf(entry)?.let { enterSelectionMode(initialId = it) }
                    return
                }
                val at = visibleEntries.indexOfFirst { it.id == entry.id }
                val previous = visibleEntries.getOrNull(at - 1)
                val id = currentIdOf(entry) ?: return
                if (at >= 0) saveDocument(document.moveAfter(id, previous?.let(::currentIdOf)))
            }

            override fun getSwipeDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
                return if (selectionMode) 0 else super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from !in visibleEntries.indices || to !in visibleEntries.indices) return false
                visibleEntries = visibleEntries.toMutableList().apply { add(to, removeAt(from)) }
                adapter.notifyItemMoved(from, to)
                moved = true
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.bindingAdapterPosition
                val entry = visibleEntries.getOrNull(pos) ?: return
                deleteWithUndo(setOf(entry.id))
            }

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                if (dX < 0f) {
                    val itemView = viewHolder.itemView
                    val rect = RectF(
                        itemView.right + dX,
                        itemView.top.toFloat(),
                        itemView.right.toFloat(),
                        itemView.bottom.toFloat()
                    )
                    c.drawRoundRect(rect, dpf(18f), dpf(18f), bgPaint)
                    if (-dX > dpf(64f)) {
                        val baseline = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
                        c.drawText("删除", rect.right - dpf(20f), baseline, textPaint)
                    }
                }
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }
        })
        helper.attachToRecyclerView(recycler)
    }

    // ------------------------------------------------------------------ 空状态引导（3 个例子）

    private fun buildEmptyGuideView(): ScrollView {
        val scroll = ScrollView(this).apply {
            clipToPadding = false
            visibility = View.GONE
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4f), dp(12f), dp(4f), dp(24f))
        }

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(22f)
                setColor(p.cardBg)
                setStroke(dp(1f), p.glassBorder)
            }
        }
        val titleTv = TextView(this).apply {
            WarmPaperUi.applyTitle(this, 18f)
            text = "把常打的长内容存起来"
        }
        val subTv = TextView(this).apply {
            text = "输入触发字母后显示常用语。启用同步后，常用语将在设备间同步。"
            textSize = 13.5f
            setTextColor(p.textSecondary)
            setLineSpacing(0f, 1.3f)
        }
        hero.addView(titleTv)
        hero.addView(subTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })

        val examplesHeader = TextView(this).apply {
            text = "选择示例进行编辑"
            textSize = 12.5f
            setTextColor(p.muted)
        }
        hero.addView(examplesHeader, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16f); bottomMargin = dp(8f) })

        data class Example(val category: String, val trigger: String, val value: String)
        val examples = listOf(
            Example("邮箱", "mail", "someone@example.com"),
            Example("地址", "dz", "上海市浦东新区世纪大道 100 号"),
            Example("回复", "ty", "收到，谢谢！稍后回复你")
        )
        for (ex in examples) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
                background = GradientDrawable().apply {
                    cornerRadius = dpf(14f)
                    setColor(p.surface)
                    setStroke(dp(1f), p.borderStrong)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    openEditorSheet(
                        editing = null,
                        prefillValue = ex.value,
                        prefillTrigger = ex.trigger
                    )
                }
            }
            val top = TextView(this).apply {
                text = "${ex.category} · 输入「${ex.trigger}」"
                textSize = 12f
                setTextColor(p.brandInk)
                typeface = Typeface.DEFAULT_BOLD
            }
            val valTv = TextView(this).apply {
                text = ex.value
                textSize = 14.5f
                setTextColor(p.text)
            }
            row.addView(top)
            row.addView(valTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3f) })
            hero.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8f) })
        }

        val addBtn = TextView(this).apply {
            text = "添加第一条"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(p.onBrand)
            setPadding(dp(20f), dp(12f), dp(20f), dp(12f))
            background = WarmPaperUi.pillRipple(this@CompletionsActivity, p.brand)
            setOnClickListener { openEditorSheet(editing = null) }
        }
        hero.addView(addBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })

        box.addView(hero, LinearLayout.LayoutParams(-1, -2))
        scroll.addView(box, ViewGroup.LayoutParams(-1, -2))
        return scroll
    }

    // ------------------------------------------------------------------ 底部弹层编辑卡片（带实时候选栏预览）

    private fun openEditorSheet(
        editing: CompletionsStore.Entry?,
        prefillValue: String = "",
        prefillTrigger: String = ""
    ) {
        val dialog = BottomSheetDialog(this)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val outer = NestedScrollView(this).apply {
            isFillViewport = true
            background = GradientDrawable().apply {
                val r = dpf(24f)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(p.dialogBg)
                setStroke(dp(1f), p.borderStrong)
            }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(12f), dp(20f), dp(20f))
        }

        // 顶部拖拽小横条
        val handle = View(this).apply {
            background = WarmPaperUi.pillDrawable(this@CompletionsActivity, p.borderStrong)
        }
        content.addView(handle, LinearLayout.LayoutParams(dp(40f), dp(4f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(14f)
        })

        val sheetTitle = TextView(this).apply {
            WarmPaperUi.applyTitle(this, 18.5f)
            text = if (editing == null) "添加常用语" else "编辑常用语"
        }
        content.addView(sheetTitle, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14f) })

        // 字段 1：词条
        val valueLabel = TextView(this).apply {
            text = "内容（支持换行）"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(p.textSecondary)
        }
        val valueInput = EditText(this).apply {
            hint = "例如：someone@example.com 或常用地址/回复"
            textSize = 15f
            setTextColor(p.text)
            setHintTextColor(p.muted)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 6
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(14f)
                setColor(p.cardBg)
                setStroke(dp(1f), p.borderStrong)
            }
            setText(editing?.value ?: prefillValue)
        }
        content.addView(valueLabel)
        content.addView(valueInput, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6f); bottomMargin = dp(14f) })

        // 字段 2：打这些字母时出现
        val triggerLabel = TextView(this).apply {
            text = "打这些字母时出现（留空则打内容的前 4 个字母）"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(p.textSecondary)
        }
        val triggerInput = EditText(this).apply {
            hint = "可选，至少 2 个字母或数字，如 mail、dz"
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTextColor(p.text)
            setHintTextColor(p.muted)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            isSingleLine = true
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(14f)
                setColor(p.cardBg)
                setStroke(dp(1f), p.borderStrong)
            }
            setText(editing?.trigger ?: prefillTrigger)
        }
        content.addView(triggerLabel)
        content.addView(triggerInput, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6f); bottomMargin = dp(12f) })

        // 实时候选栏预览卡片
        val previewBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(16f)
                setColor(p.surface)
                setStroke(dp(1f), p.borderStrong)
            }
        }
        val previewHeader = TextView(this).apply {
            text = "候选栏实时预览"
            textSize = 12f
            setTextColor(p.muted)
        }
        val previewTypedTv = TextView(this).apply {
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(p.brandInk)
        }
        val candBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(12f)
                setColor(p.cardBg)
                setStroke(dp(1f), p.divider)
            }
        }
        val candPrimary = TextView(this).apply {
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(p.onBrand)
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            background = WarmPaperUi.pillDrawable(this@CompletionsActivity, p.brand)
        }
        val candSecondary = TextView(this).apply {
            text = "其他候选…"
            textSize = 13.5f
            setTextColor(p.muted)
            setPadding(dp(12f), dp(5f), dp(6f), dp(5f))
        }
        candBar.addView(candPrimary, LinearLayout.LayoutParams(-2, -2).apply { weight = 0f })
        candBar.addView(candSecondary, LinearLayout.LayoutParams(-2, -2))

        val ruleHintTv = TextView(this).apply {
            textSize = 12.5f
            setLineSpacing(0f, 1.25f)
        }

        previewBox.addView(previewHeader)
        previewBox.addView(previewTypedTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4f) })
        previewBox.addView(candBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6f) })
        previewBox.addView(ruleHintTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })
        content.addView(previewBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16f) })

        // 底部按钮行
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        if (editing != null) {
            val delBtn = TextView(this).apply {
                text = "删除"
                textSize = 14f
                setTextColor(p.error)
                gravity = Gravity.CENTER
                setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
                background = WarmPaperUi.pillRipple(
                    this@CompletionsActivity,
                    ColorUtils.setAlphaComponent(p.error, 24),
                    ColorUtils.setAlphaComponent(p.error, 72),
                    1f
                )
                setOnClickListener {
                    dialog.dismiss()
                    currentIdOf(editing)?.let { deleteWithUndo(setOf(it)) }
                }
            }
            actions.addView(delBtn, LinearLayout.LayoutParams(-2, -2))
            actions.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        }
        val cancelBtn = TextView(this).apply {
            text = "取消"
            textSize = 14f
            setTextColor(p.textSecondary)
            gravity = Gravity.CENTER
            setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
            background = WarmPaperUi.pillRipple(this@CompletionsActivity, p.surface, p.borderStrong, 1f)
            setOnClickListener { dialog.dismiss() }
        }
        val saveBtn = TextView(this).apply {
            text = "保存"
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(p.onBrand)
            gravity = Gravity.CENTER
            setPadding(dp(22f), dp(10f), dp(22f), dp(10f))
            background = WarmPaperUi.pillRipple(this@CompletionsActivity, p.brand)
        }
        actions.addView(cancelBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10f) })
        actions.addView(saveBtn, LinearLayout.LayoutParams(-2, -2))
        content.addView(actions, LinearLayout.LayoutParams(-1, -2))

        outer.addView(content, ViewGroup.LayoutParams(-1, -2))

        fun refreshPreview() {
            val v = valueInput.text?.toString().orEmpty()
            val t = triggerInput.text?.toString().orEmpty()
            val vTrim = v.trim()
            val tTrim = t.trim()
            val validation = CompletionsStore.validate(v, t, document.entries, editing?.let(::currentIdOf))

            val typedPreview = when {
                tTrim.isNotEmpty() -> tTrim.lowercase()
                vTrim.isNotEmpty() -> vTrim.take(CompletionsStore.MIN_DIRECT_TRIGGER_LENGTH).lowercase()
                else -> "mail"
            }
            previewTypedTv.text = "输入：$typedPreview"
            candPrimary.text = CompletionsStore.singleLine(vTrim).ifEmpty { "候选预览" }
            candPrimary.alpha = if (vTrim.isEmpty()) 0.55f else 1f

            when (validation) {
                is CompletionsStore.Validation.Valid -> {
                    saveBtn.isEnabled = true
                    saveBtn.alpha = 1f
                    ruleHintTv.text = if (validation.warning != null) {
                        "${validation.hint}\n提示：${validation.warning}"
                    } else {
                        validation.hint
                    }
                    ruleHintTv.setTextColor(if (validation.warning != null) p.amber else p.sage)
                }
                is CompletionsStore.Validation.Invalid -> {
                    saveBtn.isEnabled = false
                    saveBtn.alpha = 0.45f
                    ruleHintTv.text = validation.error
                    ruleHintTv.setTextColor(p.error)
                }
            }
        }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = refreshPreview()
        }
        valueInput.addTextChangedListener(watcher)
        triggerInput.addTextChangedListener(watcher)

        saveBtn.setOnClickListener {
            val v = valueInput.text?.toString().orEmpty().trim()
            val t = triggerInput.text?.toString().orEmpty().trim()
            val res = CompletionsStore.validate(v, t, document.entries, editing?.let(::currentIdOf))
            if (res is CompletionsStore.Validation.Invalid) {
                Toast.makeText(this, res.error, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val nextEntry = CompletionsStore.Entry(
                id = editing?.let(::currentIdOf) ?: 0L,
                value = v,
                trigger = t,
                separator = editing?.separator ?: CompletionsStore.Separator.EQUALS
            )
            saveDocument(
                document.upsert(nextEntry),
                if (editing == null) "已添加并同步" else "已保存并同步"
            )
            dialog.dismiss()
        }

        refreshPreview()

        dialog.setContentView(outer)
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(Color.TRANSPARENT)
            if (sheet != null) {
                val maxW = minOf(resources.displayMetrics.widthPixels, dp(640f))
                if (resources.displayMetrics.widthPixels > dp(640f)) {
                    sheet.layoutParams = sheet.layoutParams.apply { width = maxW }
                }
                BottomSheetBehavior.from(sheet).apply {
                    state = BottomSheetBehavior.STATE_EXPANDED
                    skipCollapsed = true
                }
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(outer) { _, insets ->
            val imeAndBars = insets.getInsets(WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.systemBars())
            content.setPadding(dp(20f), dp(12f), dp(20f), dp(20f) + imeAndBars.bottom)
            insets
        }

        dialog.show()
        valueInput.requestFocus()
        valueInput.setSelection(valueInput.text?.length ?: 0)
    }

    // ------------------------------------------------------------------ 批量导入与导出

    private fun showBatchImportDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(12f), dp(20f), dp(4f))
        }
        val tip = TextView(this).apply {
            text = "每行一条，格式为「内容」或「触发字母 = 内容」。自动跳过重复或过短的条目。"
            textSize = 13f
            setTextColor(p.textSecondary)
            setLineSpacing(0f, 1.25f)
        }
        val edit = EditText(this).apply {
            hint = "someone@example.com\nmail = someone@example.com\ndz = 上海市浦东新区世纪大道 100 号"
            textSize = 14f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.TOP or Gravity.START
            minLines = 6
            maxLines = 10
            setTextColor(p.text)
            setHintTextColor(p.muted)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(14f)
                setColor(p.cardBg)
                setStroke(dp(1f), p.borderStrong)
            }
        }
        box.addView(tip)
        box.addView(edit, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10f) })

        AlertDialog.Builder(this)
            .setTitle("批量导入")
            .setView(box)
            .setPositiveButton("导入") { _, _ ->
                val raw = edit.text?.toString().orEmpty()
                if (raw.isBlank()) {
                    Toast.makeText(this, "请先粘贴要导入的内容", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val report = CompletionsStore.batchImport(document, raw)
                if (report.addedCount > 0) {
                    saveDocument(report.document)
                }
                val summary = buildString {
                    append("已导入 ${report.addedCount} 条")
                    if (report.duplicateCount > 0) append("，跳过重复 ${report.duplicateCount} 条")
                    if (report.invalidCount > 0) append("，跳过格式不符或太短 ${report.invalidCount} 条")
                }
                Toast.makeText(this, summary, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun showExportDialog() {
        if (document.entries.isEmpty()) {
            Toast.makeText(this, "暂无可导出的常用语", Toast.LENGTH_SHORT).show()
            return
        }
        val text = CompletionsStore.exportEntries(document.entries)
        AlertDialog.Builder(this)
            .setTitle("导出 ${document.entries.size} 条常用语")
            .setMessage("可复制到剪贴板，或保存为纯文本文件方便备份和分享。")
            .setPositiveButton("复制到剪贴板") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Ifboard 常用语", text))
                Toast.makeText(this, "已复制 ${document.entries.size} 条", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("保存为文件") { _, _ ->
                exportLauncher.launch("ifb_completions.txt")
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    // ------------------------------------------------------------------ 列表适配器

    private inner class EntryAdapter : RecyclerView.Adapter<EntryHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EntryHolder {
            val ctx = parent.context
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), dp(12f), dp(14f), dp(12f))
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(8f)
                }
            }

            val checkDot = TextView(ctx).apply {
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                visibility = View.GONE
            }

            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }
            val valueTv = TextView(ctx).apply {
                textSize = 15.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(p.text)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val metaRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val triggerPill = TextView(ctx).apply {
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                setTextColor(p.brandInk)
                setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
                background = WarmPaperUi.pillDrawable(ctx, p.brandSoft)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val sourceTv = TextView(ctx).apply {
                textSize = 12f
                setTextColor(p.muted)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            metaRow.addView(triggerPill, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) })
            metaRow.addView(sourceTv, LinearLayout.LayoutParams(0, -2, 1f))

            col.addView(valueTv)
            col.addView(metaRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5f) })

            card.addView(checkDot, LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginEnd = dp(12f) })
            card.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            return EntryHolder(card, checkDot, valueTv, triggerPill, sourceTv)
        }

        override fun getItemCount(): Int = visibleEntries.size

        override fun onBindViewHolder(holder: EntryHolder, position: Int) {
            val entry = visibleEntries[position]
            val selected = selectionMode && entry.id in selectedIds

            holder.card.background = GradientDrawable().apply {
                cornerRadius = dpf(18f)
                setColor(if (selected) ColorUtils.blendARGB(p.cardBg, p.brand, 0.12f) else p.cardBg)
                setStroke(dp(if (selected) 1.5f else 1f), if (selected) p.brand else p.glassBorder)
            }

            holder.checkDot.visibility = if (selectionMode) View.VISIBLE else View.GONE
            if (selectionMode) {
                holder.checkDot.text = if (selected) "✓" else ""
                holder.checkDot.setTextColor(p.onBrand)
                holder.checkDot.background = WarmPaperUi.pillDrawable(
                    this@CompletionsActivity,
                    if (selected) p.brand else p.surface,
                    if (selected) p.brand else p.borderStrong,
                    1.2f
                )
            }

            holder.valueTv.text = CompletionsStore.singleLine(entry.value)
            holder.triggerPill.text = if (entry.isAlias) {
                "触发：${entry.trigger}"
            } else {
                "前 4 位：${entry.previewTyped()}"
            }

            val count = usageCounts[entry.value.lowercase()] ?: 0
            val sourceLabel = if (entry.isAlias) "缩写" else "前缀"
            holder.sourceTv.text = if (count > 0) "$sourceLabel · 用过 $count 次" else sourceLabel

            holder.card.setOnClickListener {
                if (selectionMode) {
                    if (!selectedIds.remove(entry.id)) selectedIds += entry.id
                    notifyItemChanged(holder.bindingAdapterPosition)
                    updateSelectionUi()
                } else {
                    openEditorSheet(editing = entry)
                }
            }
            holder.card.setOnLongClickListener {
                // 能拖动排序时，按住不动再松手才是多选（见 attachSwipeToDelete）
                if (!selectionMode && !canReorder()) enterSelectionMode(initialId = entry.id)
                true
            }
        }
    }

    private class EntryHolder(
        val card: LinearLayout,
        val checkDot: TextView,
        val valueTv: TextView,
        val triggerPill: TextView,
        val sourceTv: TextView
    ) : RecyclerView.ViewHolder(card)

    companion object {
        private val saveLock = Mutex()
        private const val MENU_IMPORT = 1
        private const val MENU_EXPORT = 2
        private const val MENU_MULTI_SELECT = 3
    }
}
