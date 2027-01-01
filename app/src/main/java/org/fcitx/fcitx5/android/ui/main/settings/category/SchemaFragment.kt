/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「输入方案」设置页 —— 可折叠分类（全拼 / 双拼 / 形码 / 注音与方言 / 笔画 / 自己导入的）、
 * 默认只展开正在使用的分类、支持按需下载官方方案、本地导入方案包与自动补全配置开关。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.LanguagePacks
import org.fcitx.fcitx5.android.ifboard.RimeSchemas
import org.fcitx.fcitx5.android.ifboard.ZhuyinScript
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.collectCalmly
import org.fcitx.fcitx5.android.ui.common.showWarm
import kotlin.math.max

class SchemaFragment : Fragment() {

    private var dirty = false

    override fun onCreate(savedInstanceState: Bundle?) {
        if (savedInstanceState?.getBoolean("ifb_dirty") == true) dirty = true
        super.onCreate(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("ifb_dirty", dirty)
    }

    private var busy = false

    private val expandedCategories = HashSet<RimeSchemas.Category>()
    private val expandedPacks = HashSet<String>()
    private var initialExpandDone = false

    private var toolbarLayoutListener: View.OnLayoutChangeListener? = null
    private var attachedToolbar: View? = null

    private lateinit var scrollView: ScrollView
    private lateinit var contentColumn: LinearLayout
    private lateinit var categoriesContainer: LinearLayout
    private lateinit var packsContainer: LinearLayout

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) confirmImport(uri)
    }

    private fun dp(v: Float) = WarmPaperUi.dp(requireContext(), v)
    private fun dpf(v: Float) = WarmPaperUi.dpf(requireContext(), v)
    private val palette get() = WarmPaperUi.palette(requireContext())

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        contentColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(8f), dp(16f), dp(24f))
        }
        categoriesContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        contentColumn.addView(categoriesContainer, LinearLayout.LayoutParams(-1, -2))

        packsContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        contentColumn.addView(packsContainer, LinearLayout.LayoutParams(-1, -2))

        // 底部：导入方案包与自动补全配置开关
        contentColumn.addView(sectionHeader("方案管理与设置"))
        contentColumn.addView(buildImportCard(), cardMarginParams())
        contentColumn.addView(buildAutoPatchCard(), cardMarginParams())

        scrollView = ScrollView(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipToPadding = false
            isFillViewport = true
            addView(contentColumn, ViewGroup.LayoutParams(-1, -2))
        }

        val baseBottom = dp(24f)
        ViewCompat.setOnApplyWindowInsetsListener(scrollView) { _, windowInsets ->
            val nav = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val mandatory = windowInsets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
            val wantBottom = max(nav.bottom, mandatory.bottom) + baseBottom
            if (scrollView.paddingBottom != wantBottom) {
                scrollView.setPadding(scrollView.paddingLeft, scrollView.paddingTop, scrollView.paddingRight, wantBottom)
            }
            windowInsets
        }

        val tb = activity?.findViewById<View>(R.id.toolbar)
        if (tb != null) {
            val extra = dp(8f)
            scrollView.setPadding(0, dp(92f), 0, scrollView.paddingBottom)
            val syncTop = {
                val tbH = maxOf(tb.bottom, tb.height)
                val targetTop = tbH + extra
                if (tbH > 0 && scrollView.paddingTop != targetTop) {
                    scrollView.setPadding(0, targetTop, 0, scrollView.paddingBottom)
                }
            }
            if (tb.height > 0 || tb.bottom > 0) syncTop() else tb.doOnLayout { syncTop() }
            val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncTop() }
            tb.addOnLayoutChangeListener(listener)
            attachedToolbar = tb
            toolbarLayoutListener = listener
        }

        renderCategories()
        return scrollView
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                RimeSchemas.downloads.collectCalmly({ listOf(categoriesContainer, packsContainer) }) { renderCategories() }
            }
        }
    }

    override fun onDestroyView() {
        toolbarLayoutListener?.let { attachedToolbar?.removeOnLayoutChangeListener(it) }
        toolbarLayoutListener = null
        attachedToolbar = null
        super.onDestroyView()
    }

    private fun renderCategories() {
        val ctx = context ?: return
        val p = palette
        val grouped = RimeSchemas.categorized(ctx)
        val packs = RimeSchemas.listImportedPacks(ctx)
        val packSchemaIds = packs.flatMapTo(HashSet()) { it.schemas }
        val enabledIds = RimeSchemas.enabled(ctx)
        val enabledSet = enabledIds.toSet()

        // 首次进入：默认只展开正在使用的那一类或所属方案包
        if (!initialExpandDone) {
            initialExpandDone = true
            expandedCategories.clear()
            expandedPacks.clear()
            val primaryId = enabledIds.firstOrNull()
            val primaryCat = grouped.entries.firstOrNull { (_, list) ->
                primaryId != null && list.any { it.id == primaryId }
            }?.key
            val primaryPack = if (primaryId != null) packs.firstOrNull { primaryId in it.schemas } else null
            if (primaryPack != null) {
                expandedPacks.add(primaryPack.id)
            } else {
                val fallbackCat = primaryCat ?: grouped.entries.firstOrNull { (_, list) ->
                    list.any { it.id in enabledSet }
                }?.key ?: RimeSchemas.Category.FullPinyin
                if (fallbackCat == RimeSchemas.Category.Custom && packs.isNotEmpty() &&
                    grouped[RimeSchemas.Category.Custom].orEmpty().none { it.id !in packSchemaIds }
                ) {
                    packs.firstOrNull { pack -> pack.schemas.any { it in enabledSet } }
                        ?.let { expandedPacks.add(it.id) }
                        ?: expandedCategories.add(RimeSchemas.Category.FullPinyin)
                } else {
                    expandedCategories.add(fallbackCat)
                }
            }
        }

        categoriesContainer.removeAllViews()
        for (cat in RimeSchemas.Category.entries) {
            val rawItems = grouped[cat].orEmpty()
            // 已归属方案包的导入方案统一在下方「已导入方案包」卡片集中管理，避免重复平铺
            val items = rawItems.filterNot { it.id in packSchemaIds }
            if (items.isEmpty() && (rawItems.isNotEmpty() ||
                    (cat == RimeSchemas.Category.Custom && packs.isNotEmpty()))) {
                continue
            }
            // 自己导入的为空且没有方案包时仍保留折叠卡，提示可从下方导入
            val enabledCount = items.count { it.installed && it.id in enabledSet }
            val expanded = cat in expandedCategories

            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = boxDrawable(16f, p.cardBg)
            }

            // 分类折叠标题栏
            val header = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56f)
                setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
                background = rippleDrawable(boxDrawable(16f, Color.TRANSPARENT), 16f)
                setOnClickListener {
                    if (cat in expandedCategories) expandedCategories.remove(cat)
                    else expandedCategories.add(cat)
                    renderCategories()
                }
            }
            val titleCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val titleLine = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleLine.addView(TextView(ctx).apply {
                text = cat.title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(p.text)
            })
            val countBadgeText = "已启用 $enabledCount 个"
            titleLine.addView(TextView(ctx).apply {
                text = countBadgeText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(if (enabledCount > 0) p.brandInk else p.muted)
                setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
                background = WarmPaperUi.pillDrawable(
                    ctx,
                    if (enabledCount > 0) p.brandSoft else p.divider
                )
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8f) })
            titleCol.addView(titleLine)
            titleCol.addView(TextView(ctx).apply {
                text = cat.subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(p.muted)
                setPadding(0, dp(3f), 0, 0)
            })
            header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8f) })
            header.addView(TextView(ctx).apply {
                text = if (expanded) "收起 ▲" else "展开 ▼"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(p.textSecondary)
            })
            card.addView(header, LinearLayout.LayoutParams(-1, -2))

            if (expanded) {
                if (items.isEmpty()) {
                    card.addView(dividerView())
                    card.addView(TextView(ctx).apply {
                        text = if (cat == RimeSchemas.Category.Custom) {
                            "暂无导入方案，请选择「导入方案包」"
                        } else {
                            "暂无可用方案"
                        }
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        setTextColor(p.muted)
                        setPadding(dp(16f), dp(12f), dp(16f), dp(14f))
                    })
                } else {
                    for (item in items) {
                        card.addView(dividerView())
                        card.addView(buildSchemaRow(item, item.id in enabledSet))
                    }
                }
            }
            categoriesContainer.addView(card, cardMarginParams())
        }

        renderImportedPacks(packs, enabledSet)
    }

    private fun renderImportedPacks(packs: List<RimeSchemas.ImportedPack>, enabledSet: Set<String>) {
        packsContainer.removeAllViews()
        if (packs.isEmpty()) return
        packsContainer.addView(sectionHeader("已导入方案包"))
        for (pack in packs) {
            packsContainer.addView(buildPackCard(pack, enabledSet), cardMarginParams())
        }
    }

    private fun orderedPackSchemas(pack: RimeSchemas.ImportedPack): List<String> {
        if (pack.schemas.size <= 1) return pack.schemas
        val primary = RimeSchemas.defaultSchemaToEnable(pack.schemas, pack.sourceFileName)
        return if (primary != null && primary in pack.schemas) {
            listOf(primary) + pack.schemas.filter { it != primary }
        } else {
            pack.schemas
        }
    }

    private fun buildPackCard(pack: RimeSchemas.ImportedPack, enabledSet: Set<String>): View {
        val ctx = requireContext()
        val p = palette
        val ordered = orderedPackSchemas(pack)
        val enabledCount = ordered.count { it in enabledSet }
        val expanded = pack.id in expandedPacks

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = boxDrawable(16f, p.cardBg)
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56f)
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            background = rippleDrawable(boxDrawable(16f, Color.TRANSPARENT), 16f)
            setOnClickListener {
                if (pack.id in expandedPacks) expandedPacks.remove(pack.id)
                else expandedPacks.add(pack.id)
                renderCategories()
            }
        }
        val titleCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val titleLine = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleLine.addView(TextView(ctx).apply {
            text = pack.name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(p.text)
        })
        titleLine.addView(TextView(ctx).apply {
            text = "已启用 $enabledCount / ${ordered.size}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(if (enabledCount > 0) p.brandInk else p.muted)
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
            background = WarmPaperUi.pillDrawable(
                ctx,
                if (enabledCount > 0) p.brandSoft else p.divider
            )
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8f) })
        if (pack.legacy) {
            titleLine.addView(TextView(ctx).apply {
                text = "旧版兼容"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(p.muted)
                setPadding(dp(7f), dp(2f), dp(7f), dp(2f))
                background = WarmPaperUi.pillDrawable(ctx, p.divider)
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6f) })
        }
        titleCol.addView(titleLine)
        titleCol.addView(TextView(ctx).apply {
            text = buildString {
                append("共 ${ordered.size} 个方案")
                if (pack.files.isNotEmpty()) append(" · ${pack.files.size} 个文件")
                if (pack.legacy) append(" · 移除时保留共享与个人文件")
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(p.muted)
            setPadding(0, dp(3f), 0, 0)
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8f) })
        header.addView(TextView(ctx).apply {
            text = if (expanded) "收起 ▲" else "展开 ▼"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(p.textSecondary)
        })
        card.addView(header, LinearLayout.LayoutParams(-1, -2))

        if (expanded) {
            card.addView(dividerView())
            // 集中操作栏：批量勾选、全部停用、整包移除
            val actions = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), dp(10f), dp(14f), dp(10f))
            }
            if (ordered.size > 1) {
                actions.addView(TextView(ctx).apply {
                    text = "批量勾选"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    gravity = Gravity.CENTER
                    setTextColor(p.brandInk)
                    setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                    background = WarmPaperUi.pillRipple(ctx, p.brandSoft)
                    setOnClickListener { if (!busy) showPackMultiSelectDialog(pack, ordered, enabledSet) }
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) })
            }
            if (enabledCount > 0) {
                actions.addView(TextView(ctx).apply {
                    text = "全部停用"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    gravity = Gravity.CENTER
                    setTextColor(p.textSecondary)
                    setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                    background = WarmPaperUi.pillRipple(ctx, p.divider)
                    setOnClickListener { if (!busy) disableAllInPack(pack) }
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) })
            }
            actions.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            actions.addView(TextView(ctx).apply {
                text = "移除方案包"
                contentDescription = "移除方案包 ${pack.name}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                setTextColor(p.error)
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                background = WarmPaperUi.pillRipple(ctx, p.divider)
                setOnClickListener { if (!busy) confirmRemovePack(pack) }
            })
            card.addView(actions, LinearLayout.LayoutParams(-1, -2))

            if (ordered.isEmpty()) {
                card.addView(dividerView())
                card.addView(TextView(ctx).apply {
                    text = "此方案包没有可单独启用的输入方案"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setTextColor(p.muted)
                    setPadding(dp(16f), dp(12f), dp(16f), dp(14f))
                })
            } else {
                for (schemaId in ordered) {
                    card.addView(dividerView())
                    card.addView(buildPackSchemaRow(schemaId, schemaId in enabledSet))
                }
            }
        }
        return card
    }

    private fun buildPackSchemaRow(schemaId: String, isChecked: Boolean): View {
        val ctx = requireContext()
        val p = palette
        val display = RimeSchemas.displayName(ctx, schemaId)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(11f), dp(14f), dp(11f))
        }
        val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(ctx).apply {
            text = display
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTextColor(p.text)
        })
        if (display != schemaId) {
            textCol.addView(TextView(ctx).apply {
                text = schemaId
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(p.muted)
                setPadding(0, dp(2f), 0, 0)
            })
        }
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10f) })
        val sw = SwitchCompat(ctx).apply {
            this.isChecked = isChecked
            contentDescription = display
            WarmPaperUi.styleSwitch(this)
            setOnClickListener {
                val want = this.isChecked
                if (!toggle(schemaId, want)) {
                    this.isChecked = !want
                } else {
                    renderCategories()
                }
            }
        }
        row.addView(sw)
        row.setOnClickListener { sw.performClick() }
        return row
    }

    private fun buildSchemaRow(item: RimeSchemas.DisplayItem, isChecked: Boolean): View {
        val ctx = requireContext()
        val p = palette
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(11f), dp(14f), dp(11f))
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(ctx).apply {
            text = item.name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTextColor(p.text)
        })

        val dlState = RimeSchemas.downloadStateOf(item.id)
        val extraNote = if (!item.installed && item.catalogEntry != null) {
            val c = item.catalogEntry
            val sizeStr = LanguagePacks.formatSize(c.totalSize)
            val statusStr = when (dlState) {
                is RimeSchemas.DownloadState.Downloading -> {
                    val pct = if (dlState.totalBytes > 0) {
                        (dlState.doneBytes * 100L / dlState.totalBytes).toInt().coerceIn(0, 100)
                    } else 0
                    "正在下载（${dlState.fileIndex}/${dlState.fileCount}）$pct%"
                }
                is RimeSchemas.DownloadState.Failed -> "下载失败：${dlState.message}"
                else -> "可下载 · 约 $sizeStr · ${c.license}"
            }
            buildString {
                if (item.note.isNotEmpty()) append(item.note).append('\n')
                append(statusStr)
            }
        } else {
            item.note
        }
        if (extraNote.isNotEmpty()) {
            textCol.addView(TextView(ctx).apply {
                text = extraNote
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(p.muted)
                setLineSpacing(dpf(1.5f), 1.12f)
                setPadding(0, dp(3f), 0, 0)
            })
        }
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10f) })

        if (RimeSchemas.removable(item)) {
            row.addView(TextView(ctx).apply {
                text = "删除"
                contentDescription = "删除 ${item.name}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                setTextColor(p.error)
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                background = WarmPaperUi.pillRipple(ctx, p.divider)
                setOnClickListener { confirmRemove(item) }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) })
        }
        if (item.installed) {
            val sw = SwitchCompat(ctx).apply {
                this.isChecked = isChecked
                contentDescription = item.name
                WarmPaperUi.styleSwitch(this)
                setOnClickListener {
                    val want = this.isChecked
                    if (!toggle(item.id, want)) {
                        this.isChecked = !want
                    } else {
                        renderCategories()
                    }
                }
            }
            row.addView(sw)
            container.setOnClickListener { sw.performClick() }
        } else if (item.catalogEntry != null) {
            val entry = item.catalogEntry
            val isDl = dlState is RimeSchemas.DownloadState.Downloading
            val btn = TextView(ctx).apply {
                text = when {
                    isDl -> "取消"
                    dlState is RimeSchemas.DownloadState.Failed -> "重试"
                    else -> "下载"
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                setTextColor(if (isDl) p.brandInk else p.onBrand)
                setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
                background = WarmPaperUi.pillRipple(ctx, if (isDl) p.brandSoft else p.brand)
                setOnClickListener {
                    if (isDl) RimeSchemas.cancelDownload(entry.id)
                    else RimeSchemas.downloadFromCatalog(ctx, entry) {
                        if (isAdded) renderCategories()
                    }
                }
            }
            row.addView(btn)
        }
        container.addView(row, LinearLayout.LayoutParams(-1, -2))
        if (item.id == "bopomofo" && isChecked) zhuyinScriptRow(container)

        if (dlState is RimeSchemas.DownloadState.Downloading) {
            val pct = if (dlState.totalBytes > 0) {
                (dlState.doneBytes * 100L / dlState.totalBytes).toInt().coerceIn(0, 100)
            } else 0
            container.addView(ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = pct
                progressTintList = ColorStateList.valueOf(p.brand)
                progressBackgroundTintList = ColorStateList.valueOf(p.borderStrong)
            }, LinearLayout.LayoutParams(-1, dp(4f)).apply { topMargin = dp(8f) })
        }
        return container
    }

    /** 注音默认打繁体；想打简体的人不该去翻菜单，每次还得重选 */
    private fun zhuyinScriptRow(box: LinearLayout) {
        val ctx = requireContext()
        val dir = RimeSchemas.userDir(ctx)
        val simplified = ZhuyinScript.simplified(dir) ?: return
        box.addView(SwitchCompat(ctx).apply {
            text = "打出简体字"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.textSecondary)
            this.isChecked = simplified
            WarmPaperUi.styleSwitch(this)
            setPadding(0, dp(8f), 0, 0)
            setOnClickListener {
                if (ZhuyinScript.set(dir, this.isChecked, ZhuyinScript.form(ctx))) dirty = true
                else this.isChecked = !this.isChecked
            }
        }, LinearLayout.LayoutParams(-1, -2))
        val forms = ZhuyinScript.Form.entries
        box.addView(TextView(ctx).apply {
            text = "繁体字形：${ZhuyinScript.form(ctx).label}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.textSecondary)
            setPadding(0, dp(12f), 0, dp(4f))
            setOnClickListener {
                AlertDialog.Builder(ctx)
                    .setTitle("繁体字形")
                    .setSingleChoiceItems(forms.map { it.label }.toTypedArray(), forms.indexOf(ZhuyinScript.form(ctx))) { d, i ->
                        d.dismiss()
                        ZhuyinScript.saveForm(ctx, forms[i])
                        text = "繁体字形：${forms[i].label}"
                        if (ZhuyinScript.simplified(dir) == false && ZhuyinScript.set(dir, false, forms[i])) dirty = true
                    }
                    .setNegativeButton("取消", null).create().showWarm()
            }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buildImportCard(): View {
        val ctx = requireContext()
        val p = palette
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(13f), dp(14f), dp(13f))
            background = rippleDrawable(boxDrawable(16f, p.cardBg), 16f)
            setOnClickListener { if (!busy) picker.launch(arrayOf("*/*")) }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = "导入方案包"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setTextColor(p.text)
                })
                addView(TextView(ctx).apply {
                    text = "选择 zip 方案包（如万象拼音、小鹤音形）或单个 .schema.yaml。同名旧文件会先备份"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(p.muted)
                    setLineSpacing(dpf(1.5f), 1.12f)
                    setPadding(0, dp(3f), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10f) })
            addView(TextView(ctx).apply {
                text = "选择文件"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(p.brandInk)
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                background = WarmPaperUi.pillDrawable(ctx, p.brandSoft)
            })
        }
    }

    private fun buildAutoPatchCard(): View {
        val ctx = requireContext()
        val p = palette
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val sw = SwitchCompat(ctx).apply {
            isChecked = prefs.getBoolean(RimeSchemas.PREF_AUTO_PATCH, true)
            contentDescription = "自动补全方案配置"
            WarmPaperUi.styleSwitch(this)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit { putBoolean(RimeSchemas.PREF_AUTO_PATCH, checked) }
            }
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(13f), dp(14f), dp(13f))
            background = rippleDrawable(boxDrawable(16f, p.cardBg), 16f)
            setOnClickListener { sw.toggle() }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = "自动补全方案配置"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setTextColor(p.text)
                })
                addView(TextView(ctx).apply {
                    text = "自动配置语法模型和词语学习。手动维护 *.custom.yaml 时可关闭，保留已有文件。"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(p.muted)
                    setLineSpacing(dpf(1.5f), 1.12f)
                    setPadding(0, dp(3f), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10f) })
            addView(sw)
        }
    }

    private fun sectionHeader(title: String) = TextView(requireContext()).apply {
        text = title
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setTextColor(palette.muted)
        setPadding(dp(6f), dp(10f), dp(6f), dp(6f))
    }

    private fun dividerView() = View(requireContext()).apply {
        setBackgroundColor(palette.divider)
        layoutParams = LinearLayout.LayoutParams(-1, maxOf(1, dp(0.75f))).apply {
            marginStart = dp(16f)
            marginEnd = dp(16f)
        }
    }

    private fun cardMarginParams() = LinearLayout.LayoutParams(-1, -2).apply {
        bottomMargin = dp(10f)
    }

    private fun boxDrawable(radiusDp: Float, fill: Int) = GradientDrawable().apply {
        cornerRadius = dpf(radiusDp)
        setColor(fill)
    }

    private fun rippleDrawable(shape: GradientDrawable, radiusDp: Float) =
        RippleDrawable(ColorStateList.valueOf(palette.brandSoft), shape, boxDrawable(radiusDp, Color.WHITE))

    private fun toast(text: String) {
        context?.let { Toast.makeText(it, text, Toast.LENGTH_LONG).show() }
    }

    private fun toggle(id: String, on: Boolean): Boolean {
        val ctx = requireContext()
        val current = RimeSchemas.enabled(ctx)
        val next = if (on) current + id else current - id
        if (next.isEmpty()) {
            toast("至少要保留一个方案")
            return false
        }
        if (!RimeSchemas.setEnabled(ctx, next.distinct())) {
            toast("检测到自定义配置，请手动修改 default.custom.yaml 中的 schema_list")
            return false
        }
        dirty = true
        return true
    }

    private fun confirmRemove(item: RimeSchemas.DisplayItem) {
        AlertDialog.Builder(requireContext())
            .setTitle("删除「${item.name}」？")
            .setMessage("将删除方案及配套词典，保留已学习词条。可重新下载。")
            .setPositiveButton("删除") { _, _ ->
                val ctx = requireContext().applicationContext
                lifecycleScope.launch {
                    val why = withContext(Dispatchers.IO) { RimeSchemas.remove(ctx, item.id) }
                    if (why == null) dirty = true else toast(why)
                    if (view != null) renderCategories()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun confirmImport(uri: Uri) {
        val ctx = requireContext()
        val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()
        AlertDialog.Builder(ctx)
            .setTitle("导入方案")
            .setMessage("将导入「$name」。方案里可能带有会在输入法里运行的 Lua 脚本，请只导入信得过的来源。")
            .setPositiveButton("导入") { _, _ -> doImport(uri, name) }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun doImport(uri: Uri, name: String) {
        val app = requireContext().applicationContext
        busy = true
        toast("正在导入…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    RimeSchemas.import(app, name) {
                        app.contentResolver.openInputStream(uri) ?: error("无法打开文件")
                    }
                }
            }
            busy = false
            result.onSuccess { r ->
                r.pack?.id?.let { expandedPacks.add(it) }
                if (view != null) renderCategories()
                if (r.schemas.isEmpty()) {
                    toast(buildString {
                        append("已导入 ${r.files} 个文件")
                        if (r.backedUp > 0) append("，备份了 ${r.backedUp} 个旧文件")
                    })
                    return@onSuccess
                }
                if (isAdded && view != null) {
                    showImportEnableDialog(r)
                }
            }.onFailure { toast("导入失败：${it.message}") }
        }
    }

    /** 保留已有选择，首次导入只推荐一个新增方案。 */
    private fun showImportEnableDialog(result: RimeSchemas.ImportResult) {
        val ctx = context ?: return
        val defaultId = result.defaultSchema?.takeIf { it in result.schemas } ?: result.schemas.first()
        val ordered = listOf(defaultId) + result.schemas.filter { it != defaultId }
        val packTitle = result.pack?.name?.takeIf { it.isNotBlank() } ?: "方案包"
        val hint = buildString {
            append("共导入 ${ordered.size} 个方案")
            if (result.backedUp > 0) append("，已备份 ${result.backedUp} 个同名旧文件")
            append("。取消勾选将停用对应方案。")
        }
        showSchemaCheckDialog(
            title = "已导入「$packTitle」",
            hint = hint,
            schemaIds = ordered,
            initialChecked = result.initialSelection(RimeSchemas.enabled(ctx)),
            positiveLabel = "启用所选",
            negativeLabel = "暂不启用"
        ) { chosen ->
            if (chosen.isEmpty()) {
                toast("未启用新方案")
                return@showSchemaCheckDialog
            }
            val app = ctx.applicationContext
            val next = RimeSchemas.applyPackSelection(RimeSchemas.enabled(app), ordered, chosen)
                ?: return@showSchemaCheckDialog
            val listed = RimeSchemas.setEnabled(app, next)
            if (listed) {
                dirty = true
                if (view != null) renderCategories()
                toast("已启用 ${chosen.size} 个方案")
            } else {
                toast("default.custom.yaml 是自定义写法，请自行将所选方案加入 schema_list")
            }
        }
    }

    /** 集中批量勾选某个已导入方案包内的方案 */
    private fun showPackMultiSelectDialog(
        pack: RimeSchemas.ImportedPack,
        orderedSchemas: List<String>,
        enabledSet: Set<String>
    ) {
        val ctx = context ?: return
        showSchemaCheckDialog(
            title = "管理「${pack.name}」",
            hint = "取消勾选可停用方案。至少保留一个输入方案。",
            schemaIds = orderedSchemas,
            initialChecked = orderedSchemas.filterTo(HashSet()) { it in enabledSet },
            positiveLabel = "保存",
            negativeLabel = "取消"
        ) { chosen ->
            val current = RimeSchemas.enabled(ctx)
            val next = RimeSchemas.applyPackSelection(current, pack.schemas, chosen)
            if (next == null) {
                toast("至少要保留一个方案")
                return@showSchemaCheckDialog
            }
            if (!RimeSchemas.setEnabled(ctx, next)) {
                toast("检测到自定义配置，请手动修改 default.custom.yaml 中的 schema_list")
                return@showSchemaCheckDialog
            }
            dirty = true
            if (view != null) renderCategories()
        }
    }

    private fun disableAllInPack(pack: RimeSchemas.ImportedPack) {
        val ctx = context ?: return
        val current = RimeSchemas.enabled(ctx)
        val next = RimeSchemas.applyPackSelection(current, pack.schemas, emptySet())
        if (next == null) {
            toast("至少要保留一个方案，请先启用其他方案")
            return
        }
        if (!RimeSchemas.setEnabled(ctx, next)) {
            toast("检测到自定义配置，请手动修改 default.custom.yaml 中的 schema_list")
            return
        }
        dirty = true
        renderCategories()
        toast("已停用「${pack.name}」内的方案")
    }

    private fun confirmRemovePack(pack: RimeSchemas.ImportedPack) {
        val ctx = context ?: return
        val app = ctx.applicationContext
        busy = true
        lifecycleScope.launch {
            val plan = try {
                withContext(Dispatchers.IO) { RimeSchemas.planPackRemoval(app, pack.id) }
            } catch (e: Throwable) {
                busy = false
                toast("读取方案包信息失败：${e.message}")
                return@launch
            }
            busy = false
            if (!isAdded || view == null) return@launch
            val curCtx = context ?: return@launch
            if (plan == null) {
                renderCategories()
                toast("未找到该方案包")
                return@launch
            }
            if (plan.blockedReason != null) {
                toast(plan.blockedReason)
                return@launch
            }
            val msg = buildString {
                if (plan.schemasToDisable.isNotEmpty()) {
                    val names = plan.schemasToDisable.take(4).map { RimeSchemas.displayName(curCtx, it) }
                    append("将停用：").append(names.joinToString("、"))
                    if (plan.schemasToDisable.size > 4) append(" 等 ${plan.schemasToDisable.size} 个方案")
                    append("\n")
                }
                append("将删除本包文件 ${plan.deleteCount} 个")
                if (plan.restoreCount > 0) append("，恢复导入前备份 ${plan.restoreCount} 个")
                if (plan.keepCount > 0) append("，保留共享/已修改/个人文件 ${plan.keepCount} 个")
                append("。\n已学习的词条、个人词库、同步记录与自定义配置不会被删除；非本包文件不受影响。")
            }
            AlertDialog.Builder(curCtx)
                .setTitle("移除方案包「${pack.name}」？")
                .setMessage(msg)
                .setPositiveButton("确认移除") { _, _ -> doRemovePack(pack) }
                .setNegativeButton("取消", null)
                .create()
                .showWarm(destructive = true)
        }
    }

    private fun doRemovePack(pack: RimeSchemas.ImportedPack) {
        val ctx = context ?: return
        val app = ctx.applicationContext
        busy = true
        lifecycleScope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) { RimeSchemas.removeImportedPack(app, pack.id) }
            } catch (e: Throwable) {
                RimeSchemas.PackRemovalOutcome(
                    removedPackName = pack.name,
                    error = "移除失败：${e.message ?: e.javaClass.simpleName}"
                )
            } finally {
                busy = false
            }
            if (outcome.ok) {
                dirty = true
                expandedPacks.remove(pack.id)
                if (view != null) renderCategories()
                toast(buildString {
                    append("已移除「${outcome.removedPackName}」（删除 ${outcome.deletedFiles} 个")
                    if (outcome.restoredFiles > 0) append("，恢复备份 ${outcome.restoredFiles} 个")
                    if (outcome.keptFiles > 0) append("，保留 ${outcome.keptFiles} 个共享/个人文件")
                    append("）")
                })
            } else {
                if (view != null) renderCategories()
                toast(outcome.error ?: "移除方案包失败")
            }
        }
    }

    private fun showSchemaCheckDialog(
        title: String,
        hint: String,
        schemaIds: List<String>,
        initialChecked: Set<String>,
        positiveLabel: String,
        negativeLabel: String,
        onConfirm: (Set<String>) -> Unit
    ) {
        val ctx = context ?: return
        val p = palette
        val selected = LinkedHashSet<String>(initialChecked)

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(8f), dp(20f), dp(4f))
        }
        body.addView(TextView(ctx).apply {
            text = hint
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(p.muted)
            setLineSpacing(dpf(1.5f), 1.12f)
            setPadding(0, 0, 0, dp(10f))
        })

        val listBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        for (id in schemaIds) {
            val display = RimeSchemas.displayName(ctx, id)
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4f), dp(8f), dp(4f), dp(8f))
                background = rippleDrawable(boxDrawable(10f, Color.TRANSPARENT), 10f)
            }
            val cb = CheckBox(ctx).apply {
                isChecked = id in selected
                buttonTintList = ColorStateList.valueOf(p.brand)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(id) else selected.remove(id)
                }
            }
            val labelCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            labelCol.addView(TextView(ctx).apply {
                text = display
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(p.text)
            })
            if (display != id) {
                labelCol.addView(TextView(ctx).apply {
                    text = id
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(p.muted)
                })
            }
            row.addView(cb)
            row.addView(labelCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8f) })
            row.setOnClickListener { cb.toggle() }
            listBox.addView(row, LinearLayout.LayoutParams(-1, -2))
        }

        val maxListHeight = (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt().coerceAtLeast(dp(180f))
        val listScroll = ScrollView(ctx).apply {
            addView(listBox, ViewGroup.LayoutParams(-1, -2))
        }
        body.addView(listScroll, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            // 方案较多时限制列表区最大高度，避免弹窗按钮被挤出屏幕
        })
        listScroll.doOnLayout {
            if (listScroll.height > maxListHeight) {
                listScroll.layoutParams = LinearLayout.LayoutParams(-1, maxListHeight)
            }
        }

        AlertDialog.Builder(ctx)
            .setTitle(title)
            .setView(body)
            .setPositiveButton(positiveLabel) { _, _ -> onConfirm(selected.toSet()) }
            .setNegativeButton(negativeLabel, null)
            .create()
            .showWarm()
    }

    /** 离开页面时统一部署一次，连续勾选几个方案不会反复编译 */
    override fun onStop() {
        super.onStop()
        // 旋转屏幕会重建本页，改过还没部署这件事由 onSaveInstanceState 带过去
        if (!dirty || requireActivity().isChangingConfigurations) return
        dirty = false
        toast("正在应用输入方案…")
        FcitxApplication.getInstance().coroutineScope.launch {
            withContext(Dispatchers.IO) { IfboardSync.rimeDeploy() }
        }
    }
}
