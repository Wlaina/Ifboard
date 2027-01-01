/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 * Ifboard: 用户导入词库管理页 —— 支持搜索、分类展示、条数统计、独立启停、导入导出，保留旧数据与自定义编码。
 */
package org.fcitx.fcitx5.android.ui.main.settings

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.app.NotificationCompat
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.reloadPinyinDict
import org.fcitx.fcitx5.android.data.pinyin.PinyinDictManager
import org.fcitx.fcitx5.android.data.pinyin.dict.BuiltinDictionary
import org.fcitx.fcitx5.android.data.pinyin.dict.LibIMEDictionary
import org.fcitx.fcitx5.android.data.pinyin.dict.PinyinDictionary
import org.fcitx.fcitx5.android.ifboard.UserDictCatalog
import org.fcitx.fcitx5.android.ifboard.UserDictText
import org.fcitx.fcitx5.android.ifboard.UserDicts
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.MainViewModel.ButtonMode
import org.fcitx.fcitx5.android.utils.NaiveDustman
import org.fcitx.fcitx5.android.utils.importErrorDialog
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.notificationManager
import org.fcitx.fcitx5.android.utils.queryFileName
import org.fcitx.fcitx5.android.utils.toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

class PinyinDictionaryFragment : Fragment() {

    private val args by lazyRoute<SettingsRoute.PinyinDict>()

    private val viewModel: MainViewModel by activityViewModels()

    private lateinit var importLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var exportSingleLauncher: ActivityResultLauncher<String>
    private lateinit var exportAllLauncher: ActivityResultLauncher<String>

    private val dustman = NaiveDustman<Boolean>()
    private val busy = AtomicBoolean(false)

    private var dictionaries: List<PinyinDictionary> = emptyList()
    private val dictByKey = HashMap<String, PinyinDictionary>()
    private val countsByKey = HashMap<String, Pair<Int, Int>>()
    private var metaMap: Map<String, UserDictCatalog.DictMeta> = emptyMap()

    private var searchQuery = ""
    private var selectedCategory = UserDictCatalog.CATEGORY_ALL
    private val collapsedCategories = HashSet<String>()
    private var pendingExportDict: PinyinDictionary? = null
    private var handledArgUri = false
    private var countJob: Job? = null

    private lateinit var searchInput: EditText
    private lateinit var clearSearchBtn: ImageButton
    private lateinit var categoryScroll: HorizontalScrollView
    private lateinit var categoryChipsRow: LinearLayout
    private lateinit var summaryText: TextView
    private lateinit var exportAllBtn: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyContainer: LinearLayout
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var emptyActionBtn: TextView
    private lateinit var fab: ImageButton
    private lateinit var adapter: DictListAdapter

    private sealed class Row {
        data class Header(
            val category: String,
            val totalCount: Int,
            val enabledCount: Int,
            val totalEntries: Int,
            val collapsed: Boolean
        ) : Row()

        data class Card(val item: UserDictCatalog.DictItem, val key: String) : Row()
    }

    private fun dp(v: Float) = WarmPaperUi.dp(requireContext(), v)
    private fun dpf(v: Float) = WarmPaperUi.dpf(requireContext(), v)
    private val palette get() = WarmPaperUi.palette(requireContext())

    private fun dictKey(d: PinyinDictionary): String =
        "${if (d is BuiltinDictionary) "B" else "U"}:${d.name}"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            handledArgUri = savedInstanceState.getBoolean(STATE_HANDLED_URI, false)
            searchQuery = savedInstanceState.getString(STATE_QUERY, "")
            selectedCategory = savedInstanceState.getString(STATE_CATEGORY, UserDictCatalog.CATEGORY_ALL)
        }
        createNotificationChannel()
        registerLaunchers()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_HANDLED_URI, handledArgUri)
        outState.putString(STATE_QUERY, searchQuery)
        outState.putString(STATE_CATEGORY, selectedCategory)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val p = palette
        val maxContentWidth = dp(WarmPaperUi.LIST_MAX_WIDTH_DP)

        val coordinator = CoordinatorLayout(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }

        val column = object : LinearLayout(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = minOf(MeasureSpec.getSize(widthMeasureSpec), maxContentWidth)
                super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
        }

        // 搜索框
        val searchBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(4f), dp(8f), dp(4f))
            background = WarmPaperUi.pillDrawable(ctx, p.cardBg, p.borderStrong, 0.9f)
        }
        searchInput = EditText(ctx).apply {
            hint = "搜索词库名称、分类或状态"
            textSize = 14.5f
            isSingleLine = true
            background = null
            setTextColor(p.text)
            setHintTextColor(p.muted)
            setPadding(dp(4f), dp(8f), dp(4f), dp(8f))
            if (searchQuery.isNotEmpty()) setText(searchQuery)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString().orEmpty()
                    clearSearchBtn.isVisible = searchQuery.isNotEmpty()
                    renderList()
                }
            })
        }
        clearSearchBtn = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_gb_close)
            imageTintList = ColorStateList.valueOf(p.muted)
            background = WarmPaperUi.pillRipple(ctx, Color.TRANSPARENT)
            contentDescription = "清除搜索"
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            isVisible = searchQuery.isNotEmpty()
            setOnClickListener { searchInput.setText("") }
        }
        searchBox.addView(searchInput, LinearLayout.LayoutParams(0, -2, 1f))
        searchBox.addView(clearSearchBtn, LinearLayout.LayoutParams(dp(34f), dp(34f)))
        column.addView(
            searchBox,
            LinearLayout.LayoutParams(-1, -2).apply {
                leftMargin = dp(16f)
                rightMargin = dp(16f)
                topMargin = dp(8f)
                bottomMargin = dp(8f)
            }
        )

        // 分类筛选条
        categoryChipsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(2f), dp(16f), dp(6f))
        }
        categoryScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(categoryChipsRow, FrameLayout.LayoutParams(-2, -2))
        }
        column.addView(categoryScroll, LinearLayout.LayoutParams(-1, -2))

        // 概要栏 + 导出全部快捷按钮
        val summaryRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(4f), dp(16f), dp(8f))
        }
        summaryText = TextView(ctx).apply {
            textSize = 12.5f
            setTextColor(p.muted)
        }
        exportAllBtn = TextView(ctx).apply {
            text = "导出全部"
            textSize = 12.5f
            typeface = WarmPaperUi.MEDIUM
            setTextColor(p.brandInk)
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            background = WarmPaperUi.pillRipple(ctx, p.brandSoft, p.borderStrong, 0.8f)
            setOnClickListener { startExportAll() }
        }
        summaryRow.addView(summaryText, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8f) })
        summaryRow.addView(exportAllBtn, LinearLayout.LayoutParams(-2, -2))
        column.addView(summaryRow, LinearLayout.LayoutParams(-1, -2))

        // 列表 + 空态
        val contentHost = FrameLayout(ctx)
        adapter = DictListAdapter()
        recycler = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            this.adapter = this@PinyinDictionaryFragment.adapter
            clipToPadding = false
            setPadding(dp(16f), dp(2f), dp(16f), dp(96f))
        }

        emptyContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28f), dp(36f), dp(28f), dp(36f))
            visibility = View.GONE
        }
        emptyTitle = TextView(ctx).apply {
            textSize = 16f
            typeface = WarmPaperUi.MEDIUM
            setTextColor(p.text)
            gravity = Gravity.CENTER
        }
        emptySub = TextView(ctx).apply {
            textSize = 13.5f
            setTextColor(p.muted)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.35f)
        }
        emptyActionBtn = TextView(ctx).apply {
            textSize = 14f
            typeface = WarmPaperUi.MEDIUM
            setTextColor(p.onBrand)
            gravity = Gravity.CENTER
            setPadding(dp(20f), dp(10f), dp(20f), dp(10f))
            background = WarmPaperUi.pillRipple(ctx, p.brand)
        }
        emptyContainer.addView(emptyTitle, LinearLayout.LayoutParams(-2, -2))
        emptyContainer.addView(emptySub, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8f) })
        emptyContainer.addView(emptyActionBtn, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18f) })

        contentHost.addView(recycler, FrameLayout.LayoutParams(-1, -1))
        contentHost.addView(emptyContainer, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        column.addView(contentHost, LinearLayout.LayoutParams(-1, 0, 1f))

        val centerHost = FrameLayout(ctx).apply {
            addView(column, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL))
        }
        coordinator.addView(centerHost, CoordinatorLayout.LayoutParams(-1, -1))

        // 右下角导入 FAB
        fab = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_baseline_plus_24)
            imageTintList = ColorStateList.valueOf(p.onBrand)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "导入词库"
            elevation = dpf(6f)
            background = WarmPaperUi.pillRipple(ctx, p.brand)
            setOnClickListener { launchImportPicker() }
        }
        coordinator.addView(
            fab,
            CoordinatorLayout.LayoutParams(dp(56f), dp(56f)).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                rightMargin = dp(20f)
                bottomMargin = dp(20f)
            }
        )

        ViewCompat.setOnApplyWindowInsetsListener(coordinator) { _, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val mandatory = insets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
            val bottomInset = max(nav.bottom, mandatory.bottom)
            recycler.setPadding(dp(16f), dp(2f), dp(16f), bottomInset + dp(92f))
            fab.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = bottomInset + dp(20f)
            }
            insets
        }

        return coordinator
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewModel.toolbarButton.value = ButtonMode.NONE
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menu.add(0, MENU_IMPORT, 0, "导入词库")
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                    menu.add(0, MENU_EXPORT_ALL, 1, "导出全部词库")
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
                    MENU_IMPORT -> {
                        launchImportPicker()
                        true
                    }
                    MENU_EXPORT_ALL -> {
                        startExportAll()
                        true
                    }
                    else -> false
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.STARTED
        )

        refreshDictionaries(resetDirty = true)

        val incoming = args.uri?.takeIf { it.isNotBlank() }
        if (incoming != null && !handledArgUri) {
            handledArgUri = true
            importUris(listOf(Uri.parse(incoming)))
        }
    }

    override fun onStop() {
        reloadDict()
        super.onStop()
    }

    override fun onDestroyView() {
        countJob?.cancel()
        countJob = null
        super.onDestroyView()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getText(R.string.pinyin_dict),
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = CHANNEL_ID }
            requireContext().notificationManager.createNotificationChannel(channel)
        }
    }

    private fun registerLaunchers() {
        importLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) importUris(uris)
        }
        exportSingleLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            val target = pendingExportDict
            pendingExportDict = null
            if (uri != null && target != null) performExportSingle(target, uri)
        }
        exportAllLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) performExportAll(uri)
        }
    }

    private fun launchImportPicker() {
        importLauncher.launch(arrayOf("*/*"))
    }

    private fun refreshDictionaries(resetDirty: Boolean = false) {
        val list = PinyinDictManager.listDictionaries()
        dictionaries = list
        dictByKey.clear()
        list.forEach { dictByKey[dictKey(it)] = it }
        val store = UserDicts.metaStore()
        metaMap = store.readAll()

        // 预先填充已有缓存的条数，避免闪烁
        val activeKeys = HashSet<String>(list.size)
        for (dict in list) {
            val key = dictKey(dict)
            activeKeys += key
            if (dict is LibIMEDictionary) {
                val meta = metaMap[dict.name]
                if (store.isFresh(meta, dict.file, UserDicts.codesOf(dict))) {
                    countsByKey[key] = meta!!.wordCount!! to meta.codeCount!!
                }
            }
        }
        countsByKey.keys.retainAll(activeKeys)

        if (resetDirty) resetDustman()
        renderCategoryChips()
        renderList()
        loadMissingCountsAsync(list)
    }

    private fun loadMissingCountsAsync(list: List<PinyinDictionary>) {
        val ctx = context?.applicationContext ?: return
        val pending = list.filter { dictKey(it) !in countsByKey }
        if (pending.isEmpty()) return
        countJob?.cancel()
        countJob = viewLifecycleOwner.lifecycleScope.launch {
            for (dict in pending) {
                val key = dictKey(dict)
                val counts = withContext(Dispatchers.IO) {
                    runCatching { UserDicts.loadCounts(ctx, dict) }.getOrDefault(0 to 0)
                }
                if (dictByKey[key] == null) continue
                countsByKey[key] = counts
                renderCategoryChips()
                renderList()
            }
        }
    }

    private fun buildItems(): List<UserDictCatalog.DictItem> = dictionaries.map { dict ->
        val key = dictKey(dict)
        val counts = countsByKey[key]
        val loaded = counts != null
        val builtin = dict is BuiltinDictionary
        UserDictCatalog.DictItem(
            name = dict.name,
            isBuiltin = builtin,
            enabled = if (dict is LibIMEDictionary) dict.isEnabled else true,
            wordCount = counts?.first ?: 0,
            codeCount = counts?.second ?: 0,
            customCategory = if (builtin) null else metaMap[dict.name]?.customCategory,
            countsLoaded = loaded
        )
    }

    private fun renderCategoryChips() {
        val ctx = context ?: return
        val p = palette
        val items = buildItems()
        val categories = UserDictCatalog.availableCategories(items)
        if (categories.isNotEmpty() && selectedCategory !in categories) {
            selectedCategory = UserDictCatalog.CATEGORY_ALL
        }
        categoryScroll.isVisible = categories.size > 2 // 至少有两个具体分类时才展示筛选条
        categoryChipsRow.removeAllViews()
        for (cat in categories) {
            val active = cat == selectedCategory
            val chip = TextView(ctx).apply {
                text = cat
                textSize = 13f
                typeface = if (active) WarmPaperUi.MEDIUM else Typeface.DEFAULT
                setTextColor(if (active) p.onBrand else p.textSecondary)
                setPadding(dp(13f), dp(6f), dp(13f), dp(6f))
                background = if (active) {
                    WarmPaperUi.pillRipple(ctx, p.brand)
                } else {
                    WarmPaperUi.pillRipple(ctx, p.cardBg, p.borderStrong, 0.8f)
                }
                setOnClickListener {
                    if (selectedCategory != cat) {
                        selectedCategory = cat
                        renderCategoryChips()
                        renderList()
                    }
                }
            }
            categoryChipsRow.addView(
                chip,
                LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) }
            )
        }
    }

    private fun renderList() {
        val items = buildItems()
        val userDicts = dictionaries.filterIsInstance<LibIMEDictionary>()
        exportAllBtn.isVisible = userDicts.isNotEmpty()

        val groups = UserDictCatalog.filterAndGroup(items, searchQuery, selectedCategory)
        val searching = searchQuery.isNotBlank()
        val rows = ArrayList<Row>()
        for (group in groups) {
            val collapsed = !searching && group.category in collapsedCategories
            rows += Row.Header(
                category = group.category,
                totalCount = group.items.size,
                enabledCount = group.enabledCount,
                totalEntries = group.totalEntries,
                collapsed = collapsed
            )
            if (!collapsed) {
                for (item in group.items) {
                    val key = "${if (item.isBuiltin) "B" else "U"}:${item.name}"
                    rows += Row.Card(item, key)
                }
            }
        }
        adapter.submit(rows)

        val matchedCount = groups.sumOf { it.items.size }
        val totalEnabled = items.count { it.enabled }
        val totalEntries = items.sumOf { it.totalCount }
        val allLoaded = items.all { it.countsLoaded }

        if (items.isEmpty()) {
            summaryText.text = ""
            recycler.isVisible = false
            emptyContainer.isVisible = true
            emptyTitle.text = "还没有导入词库"
            emptySub.text = "支持搜狗 .scel、.dict、.txt、.ini、.yaml 及批量导出的 .zip，保留原有数据与自定义编码"
            emptyActionBtn.text = "导入词库"
            emptyActionBtn.setOnClickListener { launchImportPicker() }
        } else if (matchedCount == 0) {
            summaryText.text = "未找到匹配词库（共 ${items.size} 个）"
            recycler.isVisible = false
            emptyContainer.isVisible = true
            emptyTitle.text = "没有找到匹配的词库"
            emptySub.text = "试试换个关键词，或切换回「全部」分类"
            emptyActionBtn.text = "清除筛选"
            emptyActionBtn.setOnClickListener {
                selectedCategory = UserDictCatalog.CATEGORY_ALL
                searchInput.setText("")
                renderCategoryChips()
                renderList()
            }
        } else {
            val entryHint = if (allLoaded) " · ${UserDictCatalog.formatCount(totalEntries)} 条" else ""
            summaryText.text = if (searching || selectedCategory != UserDictCatalog.CATEGORY_ALL) {
                val matchedEntries = groups.sumOf { it.totalEntries }
                val mHint = if (allLoaded) " · ${UserDictCatalog.formatCount(matchedEntries)} 条" else ""
                "匹配 $matchedCount 个词库$mHint"
            } else {
                "共 ${items.size} 个词库 · 已启用 $totalEnabled 个$entryHint"
            }
            recycler.isVisible = true
            emptyContainer.isVisible = false
        }
    }

    // ---------------------------------------------------------------- 独立启停 / 分类 / 删除

    private fun toggleDict(key: String, enable: Boolean) {
        val dict = dictByKey[key] as? LibIMEDictionary ?: return
        if (dict.isEnabled == enable) return
        if (enable) dict.enable() else dict.disable()
        dustman.addOrUpdate(dict.name, dict.isEnabled)
        renderList()
        requireContext().toast(if (enable) "已启用「${dict.name}」" else "已停用「${dict.name}」")
        reloadDict()
    }

    private fun showCategoryDialog(item: UserDictCatalog.DictItem) {
        val ctx = context ?: return
        if (item.isBuiltin) return
        val options = ArrayList<String>()
        options += "自动分类（按内容）"
        options.addAll(UserDictCatalog.PRESET_CATEGORIES)
        val currentCustom = item.customCategory
        if (!currentCustom.isNullOrBlank() && currentCustom !in UserDictCatalog.PRESET_CATEGORIES) {
            options += currentCustom
        }
        options += "自定义分类名称…"
        val checkedIdx = when {
            currentCustom.isNullOrBlank() -> 0
            else -> options.indexOf(currentCustom).coerceAtLeast(0)
        }
        AlertDialog.Builder(ctx)
            .setTitle("设置「${item.name}」分类")
            .setSingleChoiceItems(options.toTypedArray(), checkedIdx) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> updateCategory(item.name, null)
                    options.lastIndex -> showCustomCategoryInput(item.name, currentCustom)
                    else -> updateCategory(item.name, options[which])
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun showCustomCategoryInput(dictName: String, current: String?) {
        val ctx = context ?: return
        val p = palette
        val input = EditText(ctx).apply {
            hint = "例如：医学药品、法律术语、游戏"
            isSingleLine = true
            setText(current.orEmpty())
            setSelection(text.length)
            setTextColor(p.text)
            setHintTextColor(p.muted)
        }
        val box = FrameLayout(ctx).apply {
            setPadding(dp(20f), dp(12f), dp(20f), dp(4f))
            addView(input, FrameLayout.LayoutParams(-1, -2))
        }
        AlertDialog.Builder(ctx)
            .setTitle("自定义分类名称")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) updateCategory(dictName, name)
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun updateCategory(dictName: String, category: String?) {
        UserDicts.metaStore().setCustomCategory(dictName, category)
        metaMap = UserDicts.metaStore().readAll()
        renderCategoryChips()
        renderList()
    }

    private fun confirmDelete(key: String, item: UserDictCatalog.DictItem) {
        val ctx = context ?: return
        val dict = dictByKey[key] as? LibIMEDictionary ?: return
        val codeHint = if (item.codeCount > 0) "（含 ${UserDictCatalog.formatCount(item.codeCount)} 条自定义编码）" else ""
        AlertDialog.Builder(ctx)
            .setTitle("删除「${item.name}」？")
            .setMessage("删除后该词库${codeHint}将不再参与候选，原始导入文件不受影响。")
            .setPositiveButton("删除") { _, _ ->
                PinyinDictManager.deleteDictionary(dict)
                dustman.remove(dict.name)
                countsByKey.remove(key)
                refreshDictionaries()
                ctx.toast("已删除「${item.name}」")
                reloadDict()
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    // ---------------------------------------------------------------- 导入（单文件 / 多文件 / ZIP 备份包）

    private fun importUris(uris: List<Uri>) {
        val ctx = context ?: return
        if (uris.size == 1) {
            val uri = uris.single()
            val fileName = ctx.contentResolver.queryFileName(uri)
            if (fileName == null) {
                lifecycleScope.launch { ctx.importErrorDialog(R.string.invalid_dict) }
                return
            }
            if (!PinyinDictManager.isImportable(fileName)) {
                lifecycleScope.launch { ctx.importErrorDialog(R.string.invalid_dict) }
                return
            }
            if (!PinyinDictManager.isZip(fileName)) {
                val entryName = UserDictCatalog.sanitizeFileName(PinyinDictManager.nameOf(fileName))
                if (dictionaries.any { it !is BuiltinDictionary && it.name == entryName }) {
                    AlertDialog.Builder(ctx)
                        .setTitle("词库已存在")
                        .setMessage("「$entryName」已经在列表里，要覆盖原有词库吗？")
                        .setPositiveButton("覆盖") { _, _ -> runImportBatch(listOf(uri), overwrite = true) }
                        .setNegativeButton("取消", null)
                        .create()
                        .showWarm()
                    return
                }
            }
        }
        runImportBatch(uris, overwrite = true)
    }

    private fun runImportBatch(uris: List<Uri>, overwrite: Boolean) {
        val ctx = context ?: return
        val cr = ctx.contentResolver
        val nm = ctx.notificationManager
        viewLifecycleOwner.lifecycleScope.launch {
            val id = IMPORT_ID++
            val notif = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_baseline_library_books_24)
                .setContentTitle(getString(R.string.pinyin_dict))
                .setContentText(getString(R.string.importing))
                .setOngoing(true)
                .setProgress(100, 0, true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            nm.notify(id, notif)

            val successes = ArrayList<Pair<String, UserDictText.Report>>()
            val errors = ArrayList<String>()

            try {
                withContext(Dispatchers.IO) {
                    for (uri in uris) {
                        val fileName = cr.queryFileName(uri)
                        if (fileName == null || !PinyinDictManager.isImportable(fileName)) {
                            errors += "${fileName ?: "未知文件"}：不支持的词库格式"
                            continue
                        }
                        if (PinyinDictManager.isZip(fileName)) {
                            importZipUri(ctx, uri, fileName, overwrite, successes, errors)
                        } else {
                            runCatching {
                                val stream = cr.openInputStream(uri) ?: error("无法读取文件")
                                stream.use { s ->
                                    PinyinDictManager.importWithReport(s, fileName, overwrite = overwrite).getOrThrow()
                                }
                            }.onSuccess { res ->
                                successes += res.dict.name to res.report
                            }.onFailure { e ->
                                errors += "$fileName：${e.localizedMessage ?: e.message ?: "导入失败"}"
                            }
                        }
                    }
                }
            } finally {
                nm.cancel(id)
            }

            if (!isAdded) return@launch

            if (successes.isNotEmpty()) {
                successes.forEach { (name, _) -> dustman.addOrUpdate(name, true) }
                refreshDictionaries()
                reloadDict()
            }

            showImportOutcome(ctx, successes, errors)
        }
    }

    private fun importZipUri(
        ctx: android.content.Context,
        uri: Uri,
        zipName: String,
        overwrite: Boolean,
        successes: MutableList<Pair<String, UserDictText.Report>>,
        errors: MutableList<String>
    ) {
        val tempDir = File(ctx.cacheDir, "dict-zip-${System.nanoTime()}").apply { mkdirs() }
        try {
            val stream = ctx.contentResolver.openInputStream(uri) ?: error("无法读取压缩包")
            val extracted = stream.use { s ->
                UserDictCatalog.extractImportZip(
                    input = s,
                    destDir = tempDir,
                    isSupportedFile = PinyinDictManager::isSupported,
                    nameOfFile = PinyinDictManager::nameOf
                )
            }
            if (extracted.isEmpty()) {
                errors += "$zipName：压缩包内没有可导入的词库文件"
                return
            }
            val store = UserDicts.metaStore()
            for (entry in extracted) {
                runCatching {
                    entry.file.inputStream().use { fis ->
                        PinyinDictManager.importWithReport(
                            stream = fis,
                            name = entry.fileName,
                            overwrite = overwrite,
                            overrideName = entry.dictName
                        ).getOrThrow().also { result ->
                            if (!entry.enabled) result.dict.disable()
                        }
                    }
                }.onSuccess { res ->
                    if (!entry.customCategory.isNullOrBlank()) {
                        store.setCustomCategory(res.dict.name, entry.customCategory)
                    }
                    successes += res.dict.name to res.report
                }.onFailure { e ->
                    errors += "${entry.fileName}：${e.localizedMessage ?: e.message ?: "导入失败"}"
                }
            }
        } catch (e: Throwable) {
            errors += "$zipName：${e.localizedMessage ?: e.message ?: "解压失败"}"
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun showImportOutcome(
        ctx: android.content.Context,
        successes: List<Pair<String, UserDictText.Report>>,
        errors: List<String>
    ) {
        if (successes.isEmpty() && errors.isNotEmpty()) {
            AlertDialog.Builder(ctx)
                .setTitle("导入失败")
                .setMessage(errors.joinToString("\n"))
                .setPositiveButton("知道了", null)
                .create()
                .showWarm()
            return
        }
        val totalBad = successes.sumOf { it.second.bad }
        if (successes.size == 1 && errors.isEmpty() && totalBad == 0) {
            val (name, report) = successes.single()
            ctx.toast(UserDictCatalog.formatImportMessage(name, report))
            return
        }
        val lines = ArrayList<String>()
        if (successes.size == 1) {
            val (name, report) = successes.single()
            lines += UserDictCatalog.formatImportMessage(name, report)
        } else if (successes.isNotEmpty()) {
            val totalWords = successes.sumOf { it.second.words }
            val totalCodes = successes.sumOf { it.second.codes }
            val parts = ArrayList<String>()
            if (totalWords > 0) parts += "${UserDictCatalog.formatCount(totalWords)} 条拼音词"
            if (totalCodes > 0) parts += "${UserDictCatalog.formatCount(totalCodes)} 条自定义编码"
            val summary = parts.joinToString("、").ifEmpty { "0 条词条" }
            lines += "成功导入 ${successes.size} 个词库（共 $summary）"
            if (totalBad > 0) {
                lines += "跳过 ${UserDictCatalog.formatCount(totalBad)} 条无法识别的词条"
            }
        }
        if (totalBad > 0 && successes.size == 1) {
            lines += "提示：带无法解析编码或空白分隔规格的词条未被改写，已保留原状并跳过。"
        }
        if (errors.isNotEmpty()) {
            lines += ""
            lines += "以下文件未导入："
            lines.addAll(errors)
        }
        AlertDialog.Builder(ctx)
            .setTitle(if (errors.isEmpty()) "导入完成" else "部分词库未导入")
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton("知道了", null)
            .create()
            .showWarm()
    }

    // ---------------------------------------------------------------- 导出（单个 .txt / 全部 .zip）

    private fun startExportSingle(dict: PinyinDictionary) {
        pendingExportDict = dict
        val fileName = "${UserDictCatalog.sanitizeFileName(dict.name)}.txt"
        exportSingleLauncher.launch(fileName)
    }

    private fun performExportSingle(dict: PinyinDictionary, uri: Uri) {
        val ctx = context ?: return
        val app = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val out = app.contentResolver.openOutputStream(uri) ?: error("无法写入文件")
                    out.use { UserDicts.exportDictionary(app, dict, it) }
                }
            }
            if (!isAdded) return@launch
            result.onSuccess { report ->
                val countText = UserDictCatalog.formatCountSummary(report.words, report.codes)
                ctx.toast("已导出「${dict.name}」（$countText）")
            }.onFailure { e ->
                ctx.importErrorDialog("导出失败：${e.localizedMessage ?: e.message}")
            }
        }
    }

    private fun startExportAll() {
        val ctx = context ?: return
        val userDicts = dictionaries.filterIsInstance<LibIMEDictionary>()
        if (userDicts.isEmpty()) {
            ctx.toast("暂无可导出的用户词库")
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        exportAllLauncher.launch("ifboard-dicts-$stamp.zip")
    }

    private fun performExportAll(uri: Uri) {
        val ctx = context ?: return
        val app = ctx.applicationContext
        val userDicts = dictionaries.filterIsInstance<LibIMEDictionary>()
        if (userDicts.isEmpty()) return
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val out = app.contentResolver.openOutputStream(uri) ?: error("无法写入文件")
                    out.use { UserDicts.exportAllDictionaries(app, userDicts, it) }
                }
            }
            if (!isAdded) return@launch
            result.onSuccess { count ->
                ctx.toast("已导出 $count 个词库")
            }.onFailure { e ->
                ctx.importErrorDialog("导出失败：${e.localizedMessage ?: e.message}")
            }
        }
    }

    // ---------------------------------------------------------------- 同步引擎

    private fun reloadDict() {
        val ctx = context ?: return
        // 雾凇、双拼等 Rime 方案也要跟着变；它自己会看有没有变化
        UserDicts.sync(ctx)
        if (!dustman.dirty) return
        resetDustman()
        val nm = ctx.notificationManager
        lifecycleScope.launch {
            if (busy.compareAndSet(false, true)) {
                val id = RELOAD_ID++
                NotificationCompat.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_baseline_library_books_24)
                    .setContentTitle(getString(R.string.pinyin_dict))
                    .setContentText(getString(R.string.reloading))
                    .setOngoing(true)
                    .setProgress(100, 0, true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build().let { nm.notify(id, it) }
                viewModel.fcitx.runOnReady {
                    reloadPinyinDict()
                }
                nm.cancel(id)
                busy.set(false)
            }
        }
    }

    private fun resetDustman() {
        dustman.reset(
            dictionaries.filterIsInstance<LibIMEDictionary>()
                .associate { it.name to it.isEnabled }
        )
    }

    // ---------------------------------------------------------------- RecyclerView Adapter

    private inner class DictListAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val rows = ArrayList<Row>()

        fun submit(newRows: List<Row>) {
            rows.clear()
            rows.addAll(newRows)
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = rows.size

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is Row.Header -> TYPE_HEADER
            is Row.Card -> TYPE_CARD
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = parent.context
            val p = palette
            if (viewType == TYPE_HEADER) {
                val header = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(6f), dp(12f), dp(6f), dp(6f))
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                }
                val titleTv = TextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = WarmPaperUi.MEDIUM
                    setTextColor(p.text)
                }
                val metaTv = TextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(p.muted)
                }
                val chevronTv = TextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(p.muted)
                    setPadding(dp(8f), 0, dp(2f), 0)
                }
                header.addView(titleTv, LinearLayout.LayoutParams(-2, -2))
                header.addView(metaTv, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8f) })
                header.addView(chevronTv, LinearLayout.LayoutParams(-2, -2))
                return HeaderHolder(header, titleTv, metaTv, chevronTv)
            }

            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(13f), dp(14f), dp(11f))
                background = GradientDrawable().apply {
                    cornerRadius = dpf(WarmPaperUi.CARD_RADIUS_DP)
                    setColor(p.cardBg)
                    setStroke(dp(1f), p.glassBorder)
                }
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(9f)
                }
            }

            val topRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val infoCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }
            val nameTv = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = WarmPaperUi.MEDIUM
                setTextColor(p.text)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val countTv = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(p.textSecondary)
                maxLines = 2
            }
            val badgesTv = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(p.muted)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            infoCol.addView(nameTv)
            infoCol.addView(countTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3f) })
            infoCol.addView(badgesTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3f) })

            val toggle = SwitchCompat(ctx).apply {
                WarmPaperUi.styleSwitch(this)
            }

            topRow.addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12f) })
            topRow.addView(toggle, LinearLayout.LayoutParams(-2, -2))

            val divider = View(ctx).apply {
                setBackgroundColor(p.divider)
            }

            val actionsRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }
            fun actionPill(label: String, tint: Int, bgFill: Int): TextView = TextView(ctx).apply {
                text = label
                textSize = 12.5f
                typeface = WarmPaperUi.MEDIUM
                setTextColor(tint)
                setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
                background = WarmPaperUi.pillRipple(ctx, bgFill, p.borderStrong, 0.7f)
            }
            val categoryBtn = actionPill("分类", p.textSecondary, p.surface)
            val exportBtn = actionPill("导出", p.brandInk, p.brandSoft)
            val deleteBtn = actionPill(
                "删除",
                p.error,
                (p.error and 0x00FFFFFF) or 0x16000000
            )
            actionsRow.addView(categoryBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) })
            actionsRow.addView(exportBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) })
            actionsRow.addView(deleteBtn, LinearLayout.LayoutParams(-2, -2))

            card.addView(topRow, LinearLayout.LayoutParams(-1, -2))
            card.addView(divider, LinearLayout.LayoutParams(-1, maxOf(1, dp(0.75f))).apply {
                topMargin = dp(10f)
                bottomMargin = dp(8f)
            })
            card.addView(actionsRow, LinearLayout.LayoutParams(-1, -2))

            return CardHolder(card, nameTv, countTv, badgesTv, toggle, categoryBtn, exportBtn, deleteBtn)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> {
                    holder as HeaderHolder
                    holder.titleTv.text = row.category
                    val entriesStr = if (row.totalEntries > 0) " · ${UserDictCatalog.formatCount(row.totalEntries)} 条" else ""
                    holder.metaTv.text = "已启用 ${row.enabledCount}/${row.totalCount}$entriesStr"
                    holder.chevronTv.text = if (row.collapsed) "▸" else "▾"
                    holder.itemView.setOnClickListener {
                        if (searchQuery.isNotBlank()) return@setOnClickListener
                        if (row.category in collapsedCategories) collapsedCategories.remove(row.category)
                        else collapsedCategories.add(row.category)
                        renderList()
                    }
                }
                is Row.Card -> {
                    holder as CardHolder
                    val item = row.item
                    val p = palette
                    holder.nameTv.text = item.name
                    holder.nameTv.alpha = if (item.enabled) 1f else 0.62f
                    holder.countTv.text = UserDictCatalog.formatCountSummary(
                        item.wordCount,
                        item.codeCount,
                        item.countsLoaded
                    )
                    val tags = ArrayList<String>(3)
                    tags += if (item.isBuiltin) "内置词库" else if (item.enabled) "已启用" else "已停用"
                    tags += item.category
                    if (item.hasCustomCodes) tags += "保留自定义编码"
                    holder.badgesTv.text = tags.joinToString(" · ")
                    holder.badgesTv.setTextColor(if (item.enabled) p.muted else p.amber)

                    WarmPaperUi.styleSwitch(holder.toggle)
                    holder.toggle.setOnCheckedChangeListener(null)
                    holder.toggle.isChecked = item.enabled
                    holder.toggle.isEnabled = !item.isBuiltin
                    holder.toggle.setOnCheckedChangeListener { _, isChecked ->
                        toggleDict(row.key, isChecked)
                    }

                    holder.categoryBtn.isVisible = !item.isBuiltin
                    holder.deleteBtn.isVisible = !item.isBuiltin
                    holder.categoryBtn.setOnClickListener { showCategoryDialog(item) }
                    holder.exportBtn.setOnClickListener {
                        dictByKey[row.key]?.let { startExportSingle(it) }
                    }
                    holder.deleteBtn.setOnClickListener { confirmDelete(row.key, item) }
                }
            }
        }
    }

    private class HeaderHolder(
        root: View,
        val titleTv: TextView,
        val metaTv: TextView,
        val chevronTv: TextView
    ) : RecyclerView.ViewHolder(root)

    private class CardHolder(
        root: View,
        val nameTv: TextView,
        val countTv: TextView,
        val badgesTv: TextView,
        val toggle: SwitchCompat,
        val categoryBtn: TextView,
        val exportBtn: TextView,
        val deleteBtn: TextView
    ) : RecyclerView.ViewHolder(root)

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_CARD = 1
        private const val MENU_IMPORT = 1
        private const val MENU_EXPORT_ALL = 2
        private const val STATE_HANDLED_URI = "ifb_dict_handled_uri"
        private const val STATE_QUERY = "ifb_dict_query"
        private const val STATE_CATEGORY = "ifb_dict_category"
        private var RELOAD_ID = 0
        private var IMPORT_ID = 0
        const val CHANNEL_ID = "pinyin_dict"
    }
}
