/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「空间占用」设置页 —— 展示总占用、主色深浅分段横条、按类从大到小的明细，
 * 并提供已下载模型/词典删除、临时缓存清理与管理入口跳转。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.flexbox.FlexWrap
import com.google.android.flexbox.FlexboxLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.PlateColor
import org.fcitx.fcitx5.android.ifboard.CategoryUsage
import org.fcitx.fcitx5.android.ifboard.CompletionsActivity
import org.fcitx.fcitx5.android.ifboard.GrammarModel
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.FcitxChineseData
import org.fcitx.fcitx5.android.ifboard.JapaneseDict
import org.fcitx.fcitx5.android.ifboard.LanguagePacks
import org.fcitx.fcitx5.android.ifboard.LearnedWordsActivity
import org.fcitx.fcitx5.android.ifboard.RimeSchemas
import org.fcitx.fcitx5.android.ifboard.StorageCategory
import org.fcitx.fcitx5.android.ifboard.StorageClassifier
import org.fcitx.fcitx5.android.ifboard.StorageScanner
import org.fcitx.fcitx5.android.ifboard.StorageSubItem
import org.fcitx.fcitx5.android.ifboard.StorageSummary
import org.fcitx.fcitx5.android.ifboard.WanxiangDict
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingEngine
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingModel
import org.fcitx.fcitx5.android.ifboard.translate.OfflineTranslate
import org.fcitx.fcitx5.android.ifboard.translate.TranslateLangs
import org.fcitx.fcitx5.android.ifboard.voice.OfflineAsr
import org.fcitx.fcitx5.android.ifboard.voice.OfflineVoiceModel
import org.fcitx.fcitx5.android.ifboard.voice.PreciseVoiceModel
import org.fcitx.fcitx5.android.ifboard.voice.VoiceModel
import org.fcitx.fcitx5.android.input.keyboard.KeyboardCatalog
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import java.io.File
import kotlin.math.max

class StorageUsageFragment : Fragment() {

    private lateinit var scrollView: NestedScrollView
    private lateinit var contentColumn: LinearLayout

    private var summary: StorageSummary? = null
    private var scanning = false
    private var cleaningCache = false
    private var scanJob: Job? = null

    /** 目录方案 ID -> 中文名，进入页面时加载一次 */
    private var catalogNames: Map<String, String> = emptyMap()

    /** 万象词库是否正在使用，后台扫描时一并读取 */
    private var wanxiangActive = false

    private fun dp(v: Float) = WarmPaperUi.dp(requireContext(), v)
    private fun dpf(v: Float) = WarmPaperUi.dpf(requireContext(), v)
    private val palette get() = WarmPaperUi.palette(requireContext())

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val maxContentWidth = WarmPaperUi.dp(ctx, WarmPaperUi.LIST_MAX_WIDTH_DP)

        contentColumn = object : LinearLayout(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = minOf(MeasureSpec.getSize(widthMeasureSpec), maxContentWidth)
                super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(8f), dp(16f), dp(24f))
        }

        val wrapper = FrameLayout(ctx).apply {
            addView(
                contentColumn,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_HORIZONTAL
                )
            )
        }

        scrollView = NestedScrollView(ctx).apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            setBackgroundColor(Color.TRANSPARENT)
            addView(wrapper, ViewGroup.LayoutParams(-1, -2))
        }

        val baseBottom = dp(24f)
        ViewCompat.setOnApplyWindowInsetsListener(scrollView) { _, windowInsets ->
            val nav = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val mandatory = windowInsets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
            val wantBottom = max(nav.bottom, mandatory.bottom) + baseBottom
            if (scrollView.paddingBottom != wantBottom) {
                scrollView.setPadding(
                    scrollView.paddingLeft,
                    scrollView.paddingTop,
                    scrollView.paddingRight,
                    wantBottom
                )
            }
            windowInsets
        }

        val tb = activity?.findViewById<View>(R.id.toolbar)
        scrollView.setOnScrollChangeListener(NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, _ ->
            WarmPaperUi.setToolbarScroll(tb, scrollY, 0)
        })

        render()
        return scrollView
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroyView() {
        scanJob?.cancel()
        scanJob = null
        super.onDestroyView()
    }

    /** 后台线程重新计算空间占用 */
    private fun refresh() {
        val app = context?.applicationContext ?: return
        scanJob?.cancel()
        scanning = true
        render()
        scanJob = viewLifecycleOwner.lifecycleScope.launch {
            val (result, names, wxActive) = withContext(Dispatchers.IO) {
                val catalog = RimeSchemas.loadCatalog(app).associate { it.id to it.name }
                val active = WanxiangDict.active(app)
                val scanned = StorageScanner.scan(app)
                Triple(scanned, catalog, active)
            }
            if (!isAdded) return@launch
            catalogNames = names
            wanxiangActive = wxActive
            summary = result
            scanning = false
            render()
        }
    }

    // ========================================================================= 渲染

    private fun render() {
        if (!isAdded) return
        val ctx = requireContext()
        val p = palette
        contentColumn.removeAllViews()

        val data = summary
        if (data == null) {
            contentColumn.addView(buildLoadingCard(ctx, p))
            return
        }

        // 1. 顶部总占用与分段横条卡片
        val shades = buildAccentShades(p, data.categories.size)
        contentColumn.addView(
            buildSummaryCard(ctx, p, data, shades),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12f) }
        )

        // 2. 按类从大到小列出明细
        if (data.categories.isEmpty()) {
            contentColumn.addView(buildEmptyCard(ctx, p))
        } else {
            contentColumn.addView(sectionHeader("占用明细"))
            data.categories.forEachIndexed { idx, usage ->
                val color = shades[idx]
                contentColumn.addView(
                    buildCategoryCard(ctx, p, usage, color),
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10f) }
                )
            }
        }

        // 3. 底部说明
        contentColumn.addView(TextView(ctx).apply {
            text = "统计包含安装包、内置运行文件与本机数据。手机系统设置里的数字可能略有出入，因为系统按存储块向上取整。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(p.muted)
            setLineSpacing(dpf(2f), 1.15f)
            setPadding(dp(4f), dp(6f), dp(4f), dp(8f))
        })
    }

    private fun buildLoadingCard(ctx: Context, p: WarmPaperUi.Palette): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20f), dp(24f), dp(20f), dp(24f))
        background = cardDrawable(p.cardBg)

        addView(TextView(ctx).apply {
            text = "正在计算"
            WarmPaperUi.applyTitle(this, 22f)
        })
        addView(TextView(ctx).apply {
            text = "正在统计安装包、词库、模型和缓存大小，文件多时需要几秒…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(p.muted)
            setLineSpacing(dpf(2f), 1.15f)
            setPadding(0, dp(6f), 0, dp(16f))
        })
        addView(ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(p.brand)
        }, LinearLayout.LayoutParams(-1, dp(6f)))
    }

    private fun buildEmptyCard(ctx: Context, p: WarmPaperUi.Palette): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
        background = cardDrawable(p.cardBg)
        addView(TextView(ctx).apply {
            text = "暂时没有可统计的文件"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(p.muted)
        })
    }

    private fun buildSummaryCard(
        ctx: Context,
        p: WarmPaperUi.Palette,
        data: StorageSummary,
        shades: List<Int>
    ): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18f), dp(18f), dp(18f), dp(16f))
        background = cardDrawable(p.cardBg)

        // 第一行：「共占用空间」 + 重新计算提示
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(ctx).apply {
            text = "共占用空间"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(p.muted)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (scanning) {
            topRow.addView(TextView(ctx).apply {
                text = "正在计算…"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(p.brandInk)
            })
        }
        addView(topRow, LinearLayout.LayoutParams(-1, -2))

        // 总大小衬线大字
        addView(TextView(ctx).apply {
            text = StorageClassifier.formatBytes(data.totalBytes)
            WarmPaperUi.applyTitle(this, 32f)
            includeFontPadding = false
            setPadding(0, dp(4f), 0, dp(14f))
        })

        // 主色深浅分段横条
        val barSegments = data.categories.mapIndexed { idx, cat -> cat.bytes to shades[idx] }
        addView(
            StorageBarView(ctx).apply {
                setSegments(
                    segments = barSegments,
                    trackColor = p.divider,
                    gapColor = p.cardBg
                )
            },
            LinearLayout.LayoutParams(-1, dp(14f)).apply { bottomMargin = dp(12f) }
        )

        // 紧凑图例（最多展示前 5 项，超出合为「其余」）
        if (data.categories.isNotEmpty()) {
            val legend = FlexboxLayout(ctx).apply {
                flexWrap = FlexWrap.WRAP
            }
            val maxLegend = 5
            val head = data.categories.take(maxLegend)
            head.forEachIndexed { idx, usage ->
                legend.addView(
                    buildLegendChip(ctx, p, shades[idx], "${usage.category.title} ${StorageClassifier.formatBytes(usage.bytes)}")
                )
            }
            if (data.categories.size > maxLegend) {
                val restBytes = data.categories.drop(maxLegend).sumOf { it.bytes }
                legend.addView(
                    buildLegendChip(ctx, p, shades.last(), "其余 ${StorageClassifier.formatBytes(restBytes)}")
                )
            }
            addView(legend, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun buildLegendChip(
        ctx: Context,
        p: WarmPaperUi.Palette,
        dotColor: Int,
        label: String
    ): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = FlexboxLayout.LayoutParams(-2, -2).apply {
            marginEnd = dp(12f)
            topMargin = dp(4f)
        }
        addView(View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(dotColor)
            }
        }, LinearLayout.LayoutParams(dp(8f), dp(8f)).apply { marginEnd = dp(5f) })
        addView(TextView(ctx).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(p.textSecondary)
        })
    }

    private fun buildCategoryCard(
        ctx: Context,
        p: WarmPaperUi.Palette,
        usage: CategoryUsage,
        dotColor: Int
    ): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardDrawable(p.cardBg)
        }

        // 大类头行
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(14f), dp(14f), dp(14f))
        }
        header.addView(View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(dotColor)
            }
        }, LinearLayout.LayoutParams(dp(9f), dp(9f)).apply { marginEnd = dp(10f) })

        val titleCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(ctx).apply {
            text = usage.category.title
            typeface = WarmPaperUi.MEDIUM
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            setTextColor(p.text)
        })
        titleCol.addView(TextView(ctx).apply {
            text = usage.category.defaultNote
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(p.muted)
            setLineSpacing(dpf(1.5f), 1.15f)
            setPadding(0, dp(2f), 0, 0)
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10f) })

        val rightCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        rightCol.addView(TextView(ctx).apply {
            text = StorageClassifier.formatBytes(usage.bytes)
            typeface = WarmPaperUi.MEDIUM
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTextColor(p.text)
            isSingleLine = true
        }, LinearLayout.LayoutParams(-2, -2))
        buildCategoryAction(usage)?.let { btn ->
            rightCol.addView(btn, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6f) })
        }
        header.addView(rightCol, LinearLayout.LayoutParams(-2, -2))
        card.addView(header, LinearLayout.LayoutParams(-1, -2))

        // 子项明细（需要分项说明、逐项删除或逐项管理的大类）
        val subItems = subItemsToShow(usage)
        for (sub in subItems) {
            card.addView(dividerView(p))
            card.addView(buildSubItemRow(ctx, p, usage.category, sub))
        }

        return card
    }

    /** 决定某个大类是否展示子项明细 */
    private fun subItemsToShow(usage: CategoryUsage): List<StorageSubItem> = when (usage.category) {
        // 这些大类要么本身就是单个文件，要么不需要拆出子项
        StorageCategory.GRAMMAR_MODEL,
        StorageCategory.HANDWRITING,
        StorageCategory.JAPANESE_DICT,
        StorageCategory.OTHER -> emptyList()

        // 这些大类需要逐项展示名称、大小与各自操作入口
        StorageCategory.CHINESE_DICT_AND_SCHEMA,
        StorageCategory.OFFLINE_VOICE,
        StorageCategory.OFFLINE_TRANSLATE,
        StorageCategory.LANGUAGE_PACKS,
        StorageCategory.LEARNED_AND_PERSONAL,
        StorageCategory.CLIPBOARD_AND_SYNC -> usage.subItems

        // 软件本身、主题、临时缓存：有 2 项以上时展开说明组成
        StorageCategory.APP_SELF,
        StorageCategory.THEMES_AND_FONTS,
        StorageCategory.TEMP_CACHE -> if (usage.subItems.size >= 2) usage.subItems else emptyList()
    }

    /** 大类级别操作按钮（仅限单一操作或整类清理/跳转的大类） */
    private fun buildCategoryAction(usage: CategoryUsage): View? = when (usage.category) {
            StorageCategory.GRAMMAR_MODEL -> {
                if (GrammarModel.busy) {
                    statusPill("下载中") { navigateWithAnim(SettingsRoute.CategoryDictionary("ifb_gram_status")) }
                } else {
                    deletePill("删除") { confirmDeleteGrammar(usage.bytes) }
                }
            }
            StorageCategory.HANDWRITING -> when {
                HandwritingModel.busy -> statusPill("下载中") { navigateWithAnim(SettingsRoute.CategoryHandwriting()) }
                HandwritingEngine.recognizing -> statusPill("识别中") { toast("正在手写识别，请稍后再删") }
                else -> deletePill("删除") { confirmDeleteHandwriting(usage.bytes) }
            }
            StorageCategory.JAPANESE_DICT -> {
                if (JapaneseDict.busy) {
                    statusPill("下载中") { navigateWithAnim(SettingsRoute.KeyboardStore) }
                } else {
                    deletePill("删除") { confirmDeleteJapanese(usage.bytes) }
                }
            }
            StorageCategory.THEMES_AND_FONTS -> managePill("去管理") {
                navigateWithAnim(SettingsRoute.Theme())
            }
            StorageCategory.TEMP_CACHE -> {
                if (cleaningCache) {
                    statusPill("清理中…", null)
                } else {
                    managePill("清理", primary = true) { confirmCleanCache(usage.bytes) }
                }
            }
            // 软件本身、其他、多子项大类不在头部放整类删除
            else -> null
        }

    private fun buildSubItemRow(
        ctx: Context,
        p: WarmPaperUi.Palette,
        category: StorageCategory,
        sub: StorageSubItem
    ): View {
        val (title, note) = describeSubItem(category, sub.subKey)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24f), dp(10f), dp(14f), dp(10f))
        }

        val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(p.text)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        if (!note.isNullOrEmpty()) {
            textCol.addView(TextView(ctx).apply {
                text = note
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(p.muted)
                setLineSpacing(dpf(1.5f), 1.12f)
                setPadding(0, dp(2f), 0, 0)
            })
        }
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10f) })

        val action = buildSubItemAction(category, sub)
        val rightBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rightBox.addView(TextView(ctx).apply {
            text = StorageClassifier.formatBytes(sub.bytes)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(p.textSecondary)
        })
        if (action != null) {
            rightBox.addView(action, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10f) })
        }
        row.addView(rightBox, LinearLayout.LayoutParams(-2, -2))
        return row
    }

    private fun describeSubItem(category: StorageCategory, subKey: String): Pair<String, String?> = when (category) {
        StorageCategory.APP_SELF -> when (subKey) {
            StorageClassifier.SUB_APK -> "安装包与程序库" to null
            StorageClassifier.SUB_BUILTIN_DATA -> "内置词库与运行文件" to null
            else -> "软件文件" to null
        }

        StorageCategory.CHINESE_DICT_AND_SCHEMA -> when {
            subKey == StorageClassifier.SUB_WANXIANG_DICT ->
                "万象词库" to (if (wanxiangActive) "当前正在使用，删除后自动切回雾凇" else "已下载，当前未启用")
            subKey == StorageClassifier.SUB_RIME_BUILD ->
                "已编译的词库缓存" to "引擎加速打字用，删掉后会自动重新编译"
            subKey == StorageClassifier.SUB_RIME_ICE_UPDATE ->
                "雾凇词库更新" to "在线更新的官方雾凇词典"
            subKey == StorageClassifier.SUB_FCITX_CHINESE ->
                "Fcitx 自带的拼音和五笔" to "不用这几种输入法就可以删"
            subKey == StorageClassifier.SUB_TABLE_IM ->
                "导入的码表输入法" to "五笔、仓颉等自定义码表"
            subKey.startsWith(StorageClassifier.PREFIX_SCHEMA) -> {
                val id = subKey.removePrefix(StorageClassifier.PREFIX_SCHEMA)
                val name = catalogNames[id] ?: id
                "下载的方案 · $name" to null
            }
            else -> "输入方案与配置" to "内置及自己导入的方案文件"
        }

        StorageCategory.OFFLINE_VOICE -> when (subKey) {
            StorageClassifier.SUB_VOICE_STREAMING -> "离线语音模型" to "边说边出字，中英文混说"
            StorageClassifier.SUB_VOICE_PRECISE -> "精准识别模型" to "说完一句后整句重听改准"
            else -> "其他语音模型" to null
        }

        StorageCategory.OFFLINE_TRANSLATE -> when {
            subKey.startsWith(StorageClassifier.PREFIX_TRANSLATE) -> {
                val lang = subKey.removePrefix(StorageClassifier.PREFIX_TRANSLATE)
                "${TranslateLangs.name(lang)}语言包" to "双向离线翻译模型"
            }
            else -> "其他翻译文件" to null
        }

        StorageCategory.LANGUAGE_PACKS -> when {
            subKey.startsWith(StorageClassifier.PREFIX_LANG_PACK) -> {
                val code = subKey.removePrefix(StorageClassifier.PREFIX_LANG_PACK)
                "${languagePackName(code)}词典" to "联想补全词频表"
            }
            else -> "其他语言词典" to null
        }

        StorageCategory.LEARNED_AND_PERSONAL -> when (subKey) {
            StorageClassifier.SUB_RIME_USERDB -> "中文学过的词与词频" to "打字习惯与同步快照"
            StorageClassifier.SUB_LEARNED_WORDS -> "英文学到的词与屏蔽表" to null
            StorageClassifier.SUB_PERSONAL_PHRASES -> "个人补全词条与短语" to null
            StorageClassifier.SUB_PERSONAL_DICTS -> "导入的个人词库" to null
            StorageClassifier.SUB_GLIDE_LEARNED -> "滑行学习记录" to null
            else -> "个人词库数据" to null
        }

        StorageCategory.CLIPBOARD_AND_SYNC -> when (subKey) {
            StorageClassifier.SUB_CLIPBOARD_RECORDS -> "剪贴板记录和图片" to "含固定条目，固定内容不在此处删除"
            StorageClassifier.SUB_SYNCED_FILES -> "同步收到的文件" to "已存到系统「下载/Ifboard」的不计入此处"
            else -> "剪贴板数据" to null
        }

        StorageCategory.THEMES_AND_FONTS -> when (subKey) {
            StorageClassifier.SUB_THEMES -> "自定义背景图与皮肤" to null
            StorageClassifier.SUB_FONTS -> "自定义字体" to null
            else -> "主题文件" to null
        }

        StorageCategory.TEMP_CACHE -> when (subKey) {
            StorageClassifier.SUB_TEMP_DOWNLOAD -> "未完成的下载残留" to null
            StorageClassifier.SUB_TEMP_XFER -> "文件传输临时文件" to null
            else -> "裁图与其他临时缓存" to null
        }

        else -> subKey to null
    }

    private fun buildSubItemAction(category: StorageCategory, sub: StorageSubItem): View? = when (category) {
        StorageCategory.CHINESE_DICT_AND_SCHEMA -> when {
            sub.subKey == StorageClassifier.SUB_WANXIANG_DICT -> {
                if (WanxiangDict.busy) statusPill("处理中") { navigateWithAnim(SettingsRoute.CategoryDictionary("ifb_dict_chinese")) }
                else deletePill("删除") { confirmDeleteWanxiang(sub.bytes) }
            }
            sub.subKey == StorageClassifier.SUB_FCITX_CHINESE ->
                if (FcitxChineseData.busy) statusPill("处理中") { navigateWithAnim(SettingsRoute.KeyboardStore) }
                else deletePill("删除") { confirmDeleteFcitxChinese(sub.bytes) }
            sub.subKey.startsWith(StorageClassifier.PREFIX_SCHEMA) -> {
                val id = sub.subKey.removePrefix(StorageClassifier.PREFIX_SCHEMA)
                if (RimeSchemas.isDownloading(id)) {
                    statusPill("下载中") { navigateWithAnim(SettingsRoute.Schemas) }
                } else {
                    deletePill("删除") { confirmDeleteSchema(id, sub.bytes) }
                }
            }
            sub.subKey == StorageClassifier.SUB_RIME_ICE_UPDATE ->
                managePill("去管理") { navigateWithAnim(SettingsRoute.CategoryDictionary("ifb_dict_rime_ice_update")) }
            sub.subKey == StorageClassifier.SUB_RIME_BUILD ->
                managePill("去管理") { navigateWithAnim(SettingsRoute.CategoryDictionary("ifb_dict_rime_deploy")) }
            sub.subKey == StorageClassifier.SUB_TABLE_IM ->
                managePill("去管理") { navigateWithAnim(SettingsRoute.TableInputMethods) }
            else ->
                managePill("去管理") { navigateWithAnim(SettingsRoute.Schemas) }
        }

        StorageCategory.OFFLINE_VOICE -> when (sub.subKey) {
            StorageClassifier.SUB_VOICE_STREAMING -> voiceModelAction(OfflineVoiceModel, sub.bytes)
            StorageClassifier.SUB_VOICE_PRECISE -> voiceModelAction(PreciseVoiceModel, sub.bytes)
            else -> managePill("去管理") { navigateWithAnim(SettingsRoute.CategoryVoice()) }
        }

        StorageCategory.OFFLINE_TRANSLATE -> {
            if (sub.subKey.startsWith(StorageClassifier.PREFIX_TRANSLATE)) {
                val lang = sub.subKey.removePrefix(StorageClassifier.PREFIX_TRANSLATE)
                when {
                    OfflineTranslate.isDownloading(lang) ->
                        statusPill("下载中") { navigateWithAnim(SettingsRoute.CategoryTranslate()) }
                    OfflineTranslate.isTranslating ->
                        statusPill("翻译中") { toast("正在离线翻译，请稍后再删") }
                    else ->
                        deletePill("删除") { confirmDeleteTranslate(lang, sub.bytes) }
                }
            } else {
                managePill("去管理") { navigateWithAnim(SettingsRoute.CategoryTranslate()) }
            }
        }

        StorageCategory.LANGUAGE_PACKS -> {
            if (sub.subKey.startsWith(StorageClassifier.PREFIX_LANG_PACK)) {
                val code = sub.subKey.removePrefix(StorageClassifier.PREFIX_LANG_PACK)
                if (LanguagePacks.busy(code)) {
                    statusPill("下载中") { navigateWithAnim(SettingsRoute.KeyboardStore) }
                } else {
                    deletePill("删除") { confirmDeleteLangPack(code, sub.bytes) }
                }
            } else {
                managePill("去管理") { navigateWithAnim(SettingsRoute.KeyboardStore) }
            }
        }

        // 受保护数据：只提供「去管理」跳转，绝不在此处一键删除
        StorageCategory.LEARNED_AND_PERSONAL -> when (sub.subKey) {
            StorageClassifier.SUB_RIME_USERDB,
            StorageClassifier.SUB_LEARNED_WORDS ->
                managePill("去管理") { startActivity(Intent(requireContext(), LearnedWordsActivity::class.java)) }
            StorageClassifier.SUB_PERSONAL_PHRASES ->
                managePill("去管理") { startActivity(Intent(requireContext(), CompletionsActivity::class.java)) }
            StorageClassifier.SUB_PERSONAL_DICTS ->
                managePill("去管理") { navigateWithAnim(SettingsRoute.PinyinDict("")) }
            StorageClassifier.SUB_GLIDE_LEARNED ->
                managePill("去管理") { navigateWithAnim(SettingsRoute.CategoryGestures("ifb_glide_learn_clear")) }
            else ->
                managePill("去管理") { navigateWithAnim(SettingsRoute.CategoryDictionary()) }
        }

        StorageCategory.CLIPBOARD_AND_SYNC -> when (sub.subKey) {
            StorageClassifier.SUB_CLIPBOARD_RECORDS ->
                managePill("去管理") { navigateWithAnim(SettingsRoute.CategoryClipboard()) }
            StorageClassifier.SUB_SYNCED_FILES ->
                managePill("去管理") { navigateWithAnim(SettingsRoute.CategorySync()) }
            else ->
                managePill("去管理") { navigateWithAnim(SettingsRoute.CategoryClipboard()) }
        }

        else -> null
    }

    private fun voiceModelAction(model: VoiceModel, bytes: Long): View = when {
        model.busy -> statusPill("下载中") { navigateWithAnim(SettingsRoute.CategoryVoice()) }
        OfflineAsr.running -> statusPill("识别中") { toast("正在语音识别，请先停止说话后再删除") }
        else -> deletePill("删除") { confirmDeleteVoice(model, bytes) }
    }

    // ========================================================================= 删除与清理确认

    private fun confirmDeleteGrammar(bytes: Long) {
        val ctx = requireContext()
        if (GrammarModel.busy) {
            toast("语法模型正在下载中，请先等待或去词库页取消")
            return
        }
        AlertDialog.Builder(ctx)
            .setTitle("删除万象语法模型？")
            .setMessage(
                "将释放约 ${StorageClassifier.formatBytes(bytes)}。删除后整句联想准确度会略降，正常打字不受影响。\n\n" +
                    "以后随时可以在「词库与联想」里重新下载。"
            )
            .setPositiveButton("删除") { _, _ ->
                val app = ctx.applicationContext
                GrammarModel.delete(app)
                viewLifecycleOwner.lifecycleScope.launch {
                    StorageScanner.waitUntilGone { GrammarModel.file(app).exists() }
                    if (isAdded) refresh()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    private fun confirmDeleteVoice(model: VoiceModel, bytes: Long) {
        val ctx = requireContext()
        if (model.busy) {
            toast("${model.label}正在下载中，请稍候")
            return
        }
        if (OfflineAsr.running) {
            toast("正在语音识别，请先停止说话后再删除")
            return
        }
        val impact = if (model === OfflineVoiceModel) {
            "删除后语音输入会改用手机系统的识别（多数需要联网）。"
        } else {
            "删除后只保留边说边出的结果，不再整句改准。"
        }
        AlertDialog.Builder(ctx)
            .setTitle("删除${model.label}模型？")
            .setMessage("将释放约 ${StorageClassifier.formatBytes(bytes)}。$impact\n\n以后随时可以在「语音输入」里重新下载。")
            .setPositiveButton("删除") { _, _ ->
                val app = ctx.applicationContext
                model.delete(app)
                viewLifecycleOwner.lifecycleScope.launch {
                    StorageScanner.waitUntilGone { model.dir(app).exists() }
                    if (isAdded) refresh()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    private fun confirmDeleteTranslate(lang: String, bytes: Long) {
        val ctx = requireContext()
        if (OfflineTranslate.isDownloading(lang)) {
            toast("该语言包正在下载中，请先等待或取消")
            return
        }
        if (OfflineTranslate.isTranslating) {
            toast("正在进行离线翻译，请稍后再删")
            return
        }
        val name = TranslateLangs.name(lang)
        AlertDialog.Builder(ctx)
            .setTitle("删除${name}语言包？")
            .setMessage(
                "将释放约 ${StorageClassifier.formatBytes(bytes)}。删除后没有网络时不能离线翻译$name，在线翻译不受影响。\n\n" +
                    "以后随时可以在「翻译」里重新下载。"
            )
            .setPositiveButton("删除") { _, _ ->
                val app = ctx.applicationContext
                val root = File(app.filesDir, "offline_translate")
                OfflineTranslate.delete(app, lang)
                viewLifecycleOwner.lifecycleScope.launch {
                    StorageScanner.waitUntilGone {
                        OfflineTranslate.packInstalled(app, lang) ||
                            root.listFiles()?.any { ".del" in it.name } == true
                    }
                    if (isAdded) refresh()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    private fun confirmDeleteHandwriting(bytes: Long) {
        val ctx = requireContext()
        if (HandwritingModel.busy) {
            toast("手写模型正在下载中，请稍候")
            return
        }
        if (HandwritingEngine.recognizing) {
            toast("正在手写识别，请稍后再删")
            return
        }
        AlertDialog.Builder(ctx)
            .setTitle("删除手写识别模型？")
            .setMessage(
                "将释放约 ${StorageClassifier.formatBytes(bytes)}。删除后暂时不能使用手写输入。\n\n" +
                    "以后随时可以在「手写」里重新下载。"
            )
            .setPositiveButton("删除") { _, _ ->
                HandwritingModel.delete()
                viewLifecycleOwner.lifecycleScope.launch {
                    StorageScanner.waitUntilGone { HandwritingModel.file.exists() }
                    if (isAdded) refresh()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    private fun confirmDeleteFcitxChinese(bytes: Long) {
        val ctx = requireContext()
        AlertDialog.Builder(ctx)
            .setTitle("删除 Fcitx 自带的拼音和五笔？")
            .setMessage(
                "将释放约 ${StorageClassifier.formatBytes(bytes)}。这几种输入法会移出列表，自己加的词留着；" +
                    "Rime 的拼音、双拼、五笔不受影响。\n\n以后随时可以在「添加语言和键盘」里重新下载。"
            )
            .setPositiveButton("删除") { _, _ ->
                val app = ctx.applicationContext
                FcitxChineseData.delete(app)
                viewLifecycleOwner.lifecycleScope.launch {
                    StorageScanner.waitUntilGone(8000) { FcitxChineseData.busy }
                    if (isAdded) refresh()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    private fun confirmDeleteJapanese(bytes: Long) {
        val ctx = requireContext()
        if (JapaneseDict.busy) {
            toast("日语词典正在下载中，请稍候")
            return
        }
        AlertDialog.Builder(ctx)
            .setTitle("删除日语词典？")
            .setMessage(
                "将释放约 ${StorageClassifier.formatBytes(bytes)}。日语会移出输入法列表，学过的记录会留着。\n\n" +
                    "以后随时可以在「添加语言和键盘」里重新下载。"
            )
            .setPositiveButton("删除") { _, _ ->
                val app = ctx.applicationContext
                JapaneseDict.delete(app)
                viewLifecycleOwner.lifecycleScope.launch {
                    StorageScanner.waitUntilGone { JapaneseDict.installed(app) }
                    if (isAdded) refresh()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    private fun confirmDeleteLangPack(code: String, bytes: Long) {
        val ctx = requireContext()
        if (LanguagePacks.busy(code)) {
            toast("词典正在下载中，请稍候")
            return
        }
        val name = languagePackName(code)
        AlertDialog.Builder(ctx)
            .setTitle("删除${name}词典？")
            .setMessage(
                "将释放约 ${StorageClassifier.formatBytes(bytes)}。删除后仍然可以用${name}键盘打字，只是少了联想补全。\n\n" +
                    "以后随时可以在「添加语言和键盘」里重新下载。"
            )
            .setPositiveButton("删除") { _, _ ->
                val app = ctx.applicationContext
                LanguagePacks.delete(app, code)
                viewLifecycleOwner.lifecycleScope.launch {
                    StorageScanner.waitUntilGone { LanguagePacks.dictFile(app, code).exists() }
                    if (isAdded) refresh()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    private fun confirmDeleteWanxiang(bytes: Long) {
        val ctx = requireContext()
        if (WanxiangDict.busy) {
            toast("万象词库正在下载或切换中，请稍候")
            return
        }
        val extra = if (wanxiangActive) {
            "当前正在使用万象词库，删除后会自动切回内置的雾凇词库并重新编译，学过的词照样保留。"
        } else {
            "当前未使用万象词库，删除不影响打字。"
        }
        AlertDialog.Builder(ctx)
            .setTitle("删除万象词库？")
            .setMessage("将释放约 ${StorageClassifier.formatBytes(bytes)}。$extra\n\n以后随时可以在「词库与联想」里重新下载。")
            .setPositiveButton("删除") { _, _ ->
                val app = ctx.applicationContext
                val wxDir = File(RimeSchemas.userDir(app), "wanxiang_dicts")
                WanxiangDict.disable(app, delete = true)
                viewLifecycleOwner.lifecycleScope.launch {
                    StorageScanner.waitUntilGone(timeoutMs = 5000L) { wxDir.exists() }
                    if (isAdded) refresh()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    private fun confirmDeleteSchema(schemaId: String, bytes: Long) {
        val ctx = requireContext()
        if (RimeSchemas.isDownloading(schemaId)) {
            toast("该方案正在下载中，请先等待或取消")
            return
        }
        val name = catalogNames[schemaId] ?: schemaId
        AlertDialog.Builder(ctx)
            .setTitle("删除「$name」？")
            .setMessage(
                "将删掉这个方案和它的独享词典（约 ${StorageClassifier.formatBytes(bytes)}），打过的词会留着。\n\n" +
                    "以后随时可以在「输入方案」里重新下载。"
            )
            .setPositiveButton("删除") { _, _ ->
                val app = ctx.applicationContext
                viewLifecycleOwner.lifecycleScope.launch {
                    val err = withContext(Dispatchers.IO) { RimeSchemas.remove(app, schemaId) }
                    if (!isAdded) return@launch
                    if (err != null) {
                        toast(err)
                    } else {
                        FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.IO) {
                            IfboardSync.rimeDeploy()
                        }
                        refresh()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    private fun confirmCleanCache(bytes: Long) {
        val ctx = requireContext()
        AlertDialog.Builder(ctx)
            .setTitle("清理临时缓存？")
            .setMessage(
                "将清理下载残留、图片裁剪和传输临时文件（约 ${StorageClassifier.formatBytes(bytes)}）。\n\n" +
                    "清理后不影响正常打字、设置和已下载的词库模型；如果之前有中断未下完的模型，下次会重新开始下载。正在进行的下载和传输会自动跳过。"
            )
            .setPositiveButton("清理") { _, _ ->
                val app = ctx.applicationContext
                cleaningCache = true
                render()
                viewLifecycleOwner.lifecycleScope.launch {
                    val res = StorageScanner.cleanTempCache(app)
                    if (!isAdded) return@launch
                    cleaningCache = false
                    val msg = when {
                        res.freedBytes > 0L && res.skippedActive ->
                            "已清理 ${StorageClassifier.formatBytes(res.freedBytes)}（正在进行的任务已跳过）"
                        res.freedBytes > 0L ->
                            "已清理 ${StorageClassifier.formatBytes(res.freedBytes)}"
                        res.skippedActive ->
                            "临时文件正在使用中，暂时无法清理"
                        else ->
                            "没有可清理的临时缓存"
                    }
                    toast(msg)
                    refresh()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    // ========================================================================= 视觉与色阶辅助

    /** 用主题主色的深浅生成色阶（只变明暗浓淡，不花花绿绿） */
    private fun buildAccentShades(p: WarmPaperUi.Palette, count: Int): List<Int> {
        if (count <= 0) return emptyList()
        val tones = listOf(
            PlateColor.blend(p.brand, p.text, 0.24),
            p.brand,
            PlateColor.blend(p.brand, p.cardBg, 0.24),
            PlateColor.blend(p.brand, p.cardBg, 0.44),
            PlateColor.blend(p.brand, p.cardBg, 0.60),
            PlateColor.blend(p.brand, p.cardBg, 0.74)
        )
        return List(count) { i -> tones[i.coerceAtMost(tones.lastIndex)] }
    }

    private fun languagePackName(dictCode: String): String =
        KeyboardCatalog.languages.firstOrNull { it.dictCode == dictCode }?.zhName ?: dictCode

    private fun cardDrawable(fill: Int) = GradientDrawable().apply {
        cornerRadius = dpf(WarmPaperUi.CARD_RADIUS_DP)
        setColor(fill)
    }

    private fun sectionHeader(title: String) = TextView(requireContext()).apply {
        text = title
        typeface = WarmPaperUi.MEDIUM
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(palette.brandInk)
        setPadding(dp(4f), dp(12f), dp(4f), dp(8f))
    }

    private fun dividerView(p: WarmPaperUi.Palette) = View(requireContext()).apply {
        setBackgroundColor(p.divider)
        layoutParams = LinearLayout.LayoutParams(-1, maxOf(1, dp(0.75f))).apply {
            marginStart = dp(24f)
            marginEnd = dp(16f)
        }
    }

    private fun deletePill(text: String, onClick: () -> Unit): TextView {
        val p = palette
        return TextView(requireContext()).apply {
            this.text = text
            typeface = WarmPaperUi.MEDIUM
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setTextColor(p.error)
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            background = WarmPaperUi.pillRipple(context, p.divider)
            setOnClickListener { onClick() }
        }
    }

    private fun managePill(text: String, primary: Boolean = false, onClick: () -> Unit): TextView {
        val p = palette
        return TextView(requireContext()).apply {
            this.text = text
            typeface = WarmPaperUi.MEDIUM
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setTextColor(if (primary) p.onBrand else p.brandInk)
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            background = WarmPaperUi.pillRipple(context, if (primary) p.brand else p.brandSoft)
            setOnClickListener { onClick() }
        }
    }

    private fun statusPill(text: String, onClick: (() -> Unit)?): TextView {
        val p = palette
        return TextView(requireContext()).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setTextColor(p.muted)
            setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
            background = if (onClick != null) {
                WarmPaperUi.pillRipple(context, p.divider)
            } else {
                WarmPaperUi.pillDrawable(context, p.divider)
            }
            if (onClick != null) setOnClickListener { onClick() }
        }
    }

    private fun toast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_LONG).show() }
    }

    /** 顶部分段占比横条：外圈圆角胶囊裁切，段间留细缝 */
    private class StorageBarView(context: Context) : View(context) {
        private var segments: List<Pair<Long, Int>> = emptyList()
        private var trackColor: Int = Color.TRANSPARENT
        private var gapColor: Int = Color.TRANSPARENT

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val clipPath = Path()
        private val outerRect = RectF()
        private val gapPx = WarmPaperUi.dpf(context, 1.5f)
        private val minSegPx = WarmPaperUi.dpf(context, 3f)

        fun setSegments(segments: List<Pair<Long, Int>>, trackColor: Int, gapColor: Int) {
            this.segments = segments.filter { it.first > 0L }
            this.trackColor = trackColor
            this.gapColor = gapColor
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            outerRect.set(0f, 0f, w, h)
            clipPath.reset()
            val r = h / 2f
            clipPath.addRoundRect(outerRect, r, r, Path.Direction.CW)

            val save = canvas.save()
            canvas.clipPath(clipPath)

            // 底轨
            paint.color = trackColor
            canvas.drawRect(outerRect, paint)

            val total = segments.sumOf { it.first }
            if (total > 0L && segments.isNotEmpty()) {
                val count = segments.size
                val totalGap = gapPx * (count - 1)
                val usable = (w - totalGap).coerceAtLeast(1f)

                // 按比例分配宽度，过小的可见项保底 minSegPx（若总宽度允许）
                val raw = FloatArray(count) { i -> usable * (segments[i].first.toFloat() / total.toFloat()) }
                val widths = if (usable > minSegPx * count) {
                    var deficit = 0f
                    var spare = 0f
                    for (i in 0 until count) {
                        if (raw[i] < minSegPx) deficit += (minSegPx - raw[i])
                        else spare += (raw[i] - minSegPx)
                    }
                    FloatArray(count) { i ->
                        when {
                            raw[i] < minSegPx -> minSegPx
                            spare > 0f -> raw[i] - deficit * ((raw[i] - minSegPx) / spare)
                            else -> raw[i]
                        }
                    }
                } else {
                    raw
                }

                var x = 0f
                for (i in 0 until count) {
                    val segW = if (i == count - 1) (w - x).coerceAtLeast(0f) else widths[i]
                    paint.color = segments[i].second
                    canvas.drawRect(x, 0f, x + segW, h, paint)
                    x += segW
                    if (i < count - 1) {
                        paint.color = gapColor
                        canvas.drawRect(x, 0f, x + gapPx, h, paint)
                        x += gapPx
                    }
                }
            }

            canvas.restoreToCount(save)
        }
    }
}
