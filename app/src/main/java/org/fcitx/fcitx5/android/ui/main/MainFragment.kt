/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 * Ifboard: 暖纸 · 液态玻璃主界面 —— 顶部搜索、启用引导、8 大分类卡片（对齐 Windows / iOS）。
 */
package org.fcitx.fcitx5.android.ui.main

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import com.google.android.flexbox.FlexWrap
import com.google.android.flexbox.FlexboxLayout
import com.google.android.flexbox.JustifyContent
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.InputFeedbacks.InputFeedbackMode
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ifboard.GrammarModel
import org.fcitx.fcitx5.android.ifboard.IfboardActivity
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ui.common.MonetBackgroundView
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.category.SearchableSettingItem
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsCategory
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsSearchCatalog
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import splitties.views.bottomPadding
import splitties.views.topPadding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class MainFragment : Fragment() {

    private lateinit var scrollView: NestedScrollView
    private lateinit var searchInput: EditText
    private lateinit var clearButton: ImageView
    private lateinit var homeContentBox: LinearLayout
    private lateinit var searchResultBox: LinearLayout

    // 启用引导卡片控件
    private lateinit var setupBannerCard: LinearLayout
    private lateinit var setupBannerTitle: TextView
    private lateinit var setupBannerDesc: TextView
    private lateinit var setupPrimaryBtn: TextView

    // 品牌概览状态控件
    private lateinit var brandStatusDot: View
    private lateinit var brandStatusText: TextView

    // 8 个分类卡片副标题与状态点引用，便于 onResume 动态刷新
    private val categorySubtitles = mutableMapOf<SettingsCategory, TextView>()
    private val categoryStatusDots = mutableMapOf<SettingsCategory, View>()

    private var toolbarLayoutListener: View.OnLayoutChangeListener? = null
    private var attachedToolbar: View? = null
    private var currentQuery: String = ""

    private val clearSearchOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            searchInput.setText("")
            searchInput.clearFocus()
            hideSoftKeyboard()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val p = WarmPaperUi.palette(ctx)
        val isWide = ctx.resources.configuration.screenWidthDp >= 600
        val columns = if (isWide) 4 else 2

        val rootContainer = FrameLayout(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }

        val innerColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val sidePad = dp(ctx, if (isWide) 24f else 14f)
            setPadding(sidePad, dp(ctx, 8f), sidePad, dp(ctx, 16f))
        }

        // 横屏宽屏居中限宽，竖屏铺满
        val maxContentWidth = if (isWide) dp(ctx, 760f) else ViewGroup.LayoutParams.MATCH_PARENT
        val wrapper = FrameLayout(ctx).apply {
            addView(
                innerColumn,
                FrameLayout.LayoutParams(maxContentWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)
            )
        }

        scrollView = NestedScrollView(ctx).apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            setBackgroundColor(Color.TRANSPARENT)
            addView(wrapper, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            setOnScrollChangeListener(NestedScrollView.OnScrollChangeListener { _, _, _, _, _ ->
                activity?.findViewById<MonetBackgroundView>(R.id.monet_bg)?.pauseTemporarily()
            })
        }

        // 1. 顶部搜索栏
        innerColumn.addView(buildSearchBar(ctx, p), marginLp(bottom = dp(ctx, 12f)))

        // 2. 首页常规内容区（引导卡片 + 品牌概览 + 8 大分类卡片）
        homeContentBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        setupBannerCard = buildSetupBanner(ctx, p)
        homeContentBox.addView(setupBannerCard, marginLp(bottom = dp(ctx, 12f)))

        homeContentBox.addView(buildBrandSummaryCard(ctx, p), marginLp(bottom = dp(ctx, 14f)))

        homeContentBox.addView(TextView(ctx).apply {
            text = getString(R.string.ifb_ui_categories_header)
            WarmPaperUi.applySerifTitle(this, sizeSp = 17f, useBrandInk = false)
            setPadding(dp(ctx, 6f), 0, dp(ctx, 6f), dp(ctx, 8f))
        })

        homeContentBox.addView(buildCategoriesGrid(ctx, p, columns))
        innerColumn.addView(homeContentBox)

        // 3. 搜索结果区（有输入时展示）
        searchResultBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        innerColumn.addView(searchResultBox)

        rootContainer.addView(
            scrollView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        attachInsetsAndToolbarOffset(ctx)

        savedInstanceState?.getString(STATE_QUERY)?.let { saved ->
            if (saved.isNotEmpty()) {
                currentQuery = saved
                searchInput.setText(saved)
                searchInput.setSelection(saved.length)
            }
        }

        return rootContainer
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (savedInstanceState == null) {
            (activity as? AppCompatActivity)?.let { IfboardActivity.autoCheck(it) }
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, clearSearchOnBack)
        refreshDynamicState()
        updateSearchView(currentQuery)
    }

    // 剪贴板同步的连接状态是异步建立的：首页停留时随状态变化刷新，免得一直显示刚启动时的「未开启」
    private val clipStatusListener: (String) -> Unit = { if (isResumed) refreshDynamicState() }

    override fun onResume() {
        super.onResume()
        ClipSync.onStatusChanged = clipStatusListener
        refreshDynamicState()
    }

    override fun onPause() {
        if (ClipSync.onStatusChanged === clipStatusListener) ClipSync.onStatusChanged = null
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_QUERY, currentQuery)
    }

    override fun onDestroyView() {
        toolbarLayoutListener?.let { attachedToolbar?.removeOnLayoutChangeListener(it) }
        toolbarLayoutListener = null
        attachedToolbar = null
        categorySubtitles.clear()
        categoryStatusDots.clear()
        super.onDestroyView()
    }

    /** 刷新输入法启用状态、品牌概览与 8 个分类卡片的动态副标题 */
    fun refreshDynamicState() {
        val ctx = context ?: return
        val p = WarmPaperUi.palette(ctx)
        val enabled = InputMethodUtil.isEnabled()
        val selected = InputMethodUtil.isSelected()
        val ready = enabled && selected

        // 启用引导卡片
        if (ready) {
            setupBannerCard.visibility = View.GONE
        } else {
            setupBannerCard.visibility = View.VISIBLE
            if (!enabled) {
                setupBannerTitle.text = getString(R.string.ifb_setup_banner_enable_title)
                setupBannerDesc.text = getString(R.string.ifb_setup_banner_enable_desc)
                setupPrimaryBtn.text = getString(R.string.ifb_setup_banner_enable_btn)
                setupPrimaryBtn.setOnClickListener { InputMethodUtil.startSettingsActivity(ctx) }
            } else {
                setupBannerTitle.text = getString(R.string.ifb_setup_banner_select_title)
                setupBannerDesc.text = getString(R.string.ifb_setup_banner_select_desc)
                setupPrimaryBtn.text = getString(R.string.ifb_setup_banner_select_btn)
                setupPrimaryBtn.setOnClickListener { InputMethodUtil.showPicker() }
            }
        }

        // 品牌概览状态
        brandStatusDot.background = circleDrawable(if (ready) p.sage else p.amber)
        val statusParts = mutableListOf<String>()
        statusParts += when {
            ready -> "键盘已就绪"
            !enabled -> "尚未启用键盘"
            else -> "待选为默认输入法"
        }
        if (ClipSync.isEnabled()) {
            statusParts += "剪贴板：${ClipSync.displayStatus}"
        }
        brandStatusText.text = statusParts.joinToString(" · ")

        // 8 大分类动态副标题
        for (cat in SettingsCategory.entries) {
            categorySubtitles[cat]?.text = dynamicSubtitle(ctx, cat)
            val dot = categoryStatusDots[cat]
            if (dot != null) {
                when (cat) {
                    SettingsCategory.Common -> {
                        dot.visibility = View.VISIBLE
                        dot.background = circleDrawable(if (ready) p.sage else p.amber)
                    }
                    SettingsCategory.Sync -> {
                        if (ClipSync.isEnabled()) {
                            dot.visibility = View.VISIBLE
                            dot.background = circleDrawable(p.sage)
                        } else {
                            dot.visibility = View.GONE
                        }
                    }
                    else -> dot.visibility = View.GONE
                }
            }
        }
    }

    private fun dynamicSubtitle(ctx: Context, cat: SettingsCategory): String {
        val prefs = AppPrefs.getInstance()
        return when (cat) {
            SettingsCategory.Common -> {
                val state = when {
                    InputMethodUtil.isEnabled() && InputMethodUtil.isSelected() -> "键盘已就绪"
                    !InputMethodUtil.isEnabled() -> "待启用键盘"
                    else -> "待选默认键盘"
                }
                "$state · 试打与语音"
            }
            SettingsCategory.Keys -> {
                val glide = if (prefs.keyboard.glideTyping.getValue()) "滑行开" else "滑行关"
                val haptic = if (prefs.keyboard.hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled) "振动开" else "振动关"
                "英文辅助 · $glide · $haptic"
            }
            SettingsCategory.Candidates -> {
                val span = prefs.keyboard.expandedCandidateGridSpanCount.getValue()
                "候选网格 ${span}列 · 纠错 · 表情"
            }
            SettingsCategory.Appearance -> {
                val themeName = ThemeManager.activeTheme.name
                val h = prefs.keyboard.keyboardHeightPercent.getValue()
                "$themeName · 高度 ${h}%"
            }
            SettingsCategory.Sync -> {
                if (ClipSync.isEnabled()) {
                    "${ClipSync.displayStatus} · 传文件与网盘"
                } else {
                    val last = PreferenceManager.getDefaultSharedPreferences(ctx).getLong("ifb_webdav_last", 0L)
                    if (last > 0L) {
                        val t = SimpleDateFormat("M/d HH:mm", Locale.CHINA).format(Date(last))
                        "上次同步 $t · 剪贴板与传文件"
                    } else {
                        "剪贴板同步 · 传文件 · WebDAV"
                    }
                }
            }
            SettingsCategory.Dictionary -> {
                val gram = if (GrammarModel.installed(ctx)) "语法模型已装" else "语法模型未下载"
                "$gram · 短语与词典"
            }
            SettingsCategory.Advanced -> "备份恢复 · Fcitx 引擎 · 日志"
            SettingsCategory.About -> "v${BuildConfig.VERSION_NAME} · FAQ · 隐私许可"
        }
    }

    // ==================== 视图构建 ====================

    private fun buildSearchBar(ctx: Context, p: WarmPaperUi.Palette): View {
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 48f)
            setPadding(dp(ctx, 14f), dp(ctx, 4f), dp(ctx, 10f), dp(ctx, 4f))
            background = cardDrawable(ctx, p.cardBg, p.borderStrong, 20f)
        }

        val searchIcon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_baseline_search_24)
            imageTintList = ColorStateList.valueOf(p.brandInk)
        }
        bar.addView(searchIcon, LinearLayout.LayoutParams(dp(ctx, 20f), dp(ctx, 20f)).apply {
            marginEnd = dp(ctx, 10f)
        })

        searchInput = EditText(ctx).apply {
            background = null
            hint = getString(R.string.ifb_ui_search_hint)
            setTextColor(p.text)
            setHintTextColor(p.muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(0, dp(ctx, 8f), 0, dp(ctx, 8f))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    hideSoftKeyboard()
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString().orEmpty()
                    currentQuery = q
                    updateSearchView(q)
                }
            })
        }
        bar.addView(searchInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        clearButton = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_gb_close)
            imageTintList = ColorStateList.valueOf(p.muted)
            visibility = View.GONE
            val pad = dp(ctx, 6f)
            setPadding(pad, pad, pad, pad)
            background = WarmPaperUi.pillRipple(ctx, Color.TRANSPARENT)
            setOnClickListener {
                searchInput.setText("")
                searchInput.clearFocus()
                hideSoftKeyboard()
            }
        }
        bar.addView(clearButton, LinearLayout.LayoutParams(dp(ctx, 32f), dp(ctx, 32f)))

        return bar
    }

    private fun buildSetupBanner(ctx: Context, p: WarmPaperUi.Palette): LinearLayout {
        val softBg = ColorUtils.setAlphaComponent(p.brand, if (WarmPaperUi.isDark(ctx)) 44 else 28)
        val softStroke = ColorUtils.setAlphaComponent(p.brand, if (WarmPaperUi.isDark(ctx)) 115 else 95)

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 16f), dp(ctx, 14f), dp(ctx, 16f), dp(ctx, 14f))
            background = cardDrawable(ctx, softBg, softStroke, 20f)
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = buildIconBadge(ctx, R.drawable.ic_ifb_cat_keys, Color.WHITE, p.brand, 38f)
        headerRow.addView(badge, LinearLayout.LayoutParams(dp(ctx, 38f), dp(ctx, 38f)).apply {
            marginEnd = dp(ctx, 12f)
        })

        val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        setupBannerTitle = TextView(ctx).apply {
            WarmPaperUi.applySerifTitle(this, sizeSp = 16.5f, useBrandInk = false)
        }
        setupBannerDesc = TextView(ctx).apply {
            setTextColor(p.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(WarmPaperUi.dpf(ctx, 1.5f), 1.05f)
        }
        textCol.addView(setupBannerTitle)
        textCol.addView(setupBannerDesc, marginLp(top = dp(ctx, 3f)))
        headerRow.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(headerRow)

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        setupPrimaryBtn = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 38f)
            setPadding(dp(ctx, 16f), dp(ctx, 8f), dp(ctx, 16f), dp(ctx, 8f))
            background = WarmPaperUi.pillRipple(ctx, p.brand)
        }
        val guideBtn = TextView(ctx).apply {
            text = getString(R.string.ifb_setup_banner_guide_btn)
            setTextColor(p.brandInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 38f)
            setPadding(dp(ctx, 14f), dp(ctx, 8f), dp(ctx, 14f), dp(ctx, 8f))
            background = WarmPaperUi.pillRipple(ctx, p.surface, softStroke, 1f)
            setOnClickListener {
                navigateWithAnim(SettingsRoute.CategoryCommon("ifb_common_enable_ime"))
            }
        }
        btnRow.addView(setupPrimaryBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(ctx, 8f)
        })
        btnRow.addView(guideBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(btnRow, marginLp(top = dp(ctx, 12f)))

        return card
    }

    private fun buildBrandSummaryCard(ctx: Context, p: WarmPaperUi.Palette): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 14f), dp(ctx, 12f), dp(ctx, 14f), dp(ctx, 12f))
            background = cardDrawable(ctx, p.cardBg, p.borderStrong, 20f)
        }

        // 与 Windows / iOS 一致的暖橙渐变 If 徽章
        card.addView(buildIfLogoBadge(ctx, 42f), LinearLayout.LayoutParams(dp(ctx, 42f), dp(ctx, 42f)).apply {
            marginEnd = dp(ctx, 12f)
        })

        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(ctx).apply {
            text = getString(R.string.ifb_ui_control_center)
            WarmPaperUi.applySerifTitle(this, sizeSp = 16.5f, useBrandInk = false)
        })
        topRow.addView(TextView(ctx).apply {
            text = "v${BuildConfig.VERSION_NAME}"
            setTextColor(p.brandInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(ctx, 8f), dp(ctx, 2f), dp(ctx, 8f), dp(ctx, 2f))
            background = WarmPaperUi.pillDrawable(ctx, p.brandSoft)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(ctx, 8f)
        })
        col.addView(topRow)

        val statusRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brandStatusDot = View(ctx)
        statusRow.addView(brandStatusDot, LinearLayout.LayoutParams(dp(ctx, 7f), dp(ctx, 7f)).apply {
            marginEnd = dp(ctx, 6f)
        })
        brandStatusText = TextView(ctx).apply {
            setTextColor(p.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusRow.addView(brandStatusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(statusRow, marginLp(top = dp(ctx, 4f)))

        card.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return card
    }

    private fun buildCategoriesGrid(ctx: Context, p: WarmPaperUi.Palette, columns: Int): View {
        val gridContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val gap = dp(ctx, 10f)
        val categories = SettingsCategory.entries
        val rows = (categories.size + columns - 1) / columns

        for (r in 0 until rows) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            for (c in 0 until columns) {
                val idx = r * columns + c
                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (c > 0) marginStart = gap
                }
                if (idx < categories.size) {
                    row.addView(buildCategoryCard(ctx, p, categories[idx]), lp)
                } else {
                    row.addView(View(ctx), lp)
                }
            }
            gridContainer.addView(row, marginLp(top = if (r > 0) gap else 0))
        }
        return gridContainer
    }

    private fun buildCategoryCard(ctx: Context, p: WarmPaperUi.Palette, cat: SettingsCategory): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(ctx, 108f)
            setPadding(dp(ctx, 14f), dp(ctx, 13f), dp(ctx, 14f), dp(ctx, 13f))
            background = cardRipple(ctx, p.cardBg, p.borderStrong, 20f, p.brandSoft)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                hideSoftKeyboard()
                navigateWithAnim(cat.route())
            }
        }

        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(
            buildIconBadge(ctx, cat.iconRes, p.brandInk, p.brandSoft, 36f),
            LinearLayout.LayoutParams(dp(ctx, 36f), dp(ctx, 36f))
        )
        topRow.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))

        val statusDot = View(ctx).apply { visibility = View.GONE }
        categoryStatusDots[cat] = statusDot
        topRow.addView(statusDot, LinearLayout.LayoutParams(dp(ctx, 7f), dp(ctx, 7f)).apply {
            marginEnd = dp(ctx, 4f)
        })

        val chevron = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_baseline_keyboard_arrow_right_24)
            imageTintList = ColorStateList.valueOf(p.muted)
        }
        topRow.addView(chevron, LinearLayout.LayoutParams(dp(ctx, 18f), dp(ctx, 18f)))
        card.addView(topRow)

        val titleTv = TextView(ctx).apply {
            text = getString(cat.titleRes)
            WarmPaperUi.applySerifTitle(this, sizeSp = 16.5f, useBrandInk = false)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        card.addView(titleTv, marginLp(top = dp(ctx, 10f)))

        val subTv = TextView(ctx).apply {
            text = cat.shortDesc
            setTextColor(p.muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setLineSpacing(WarmPaperUi.dpf(ctx, 1.2f), 1.05f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        categorySubtitles[cat] = subTv
        card.addView(subTv, marginLp(top = dp(ctx, 3f)))

        return card
    }

    // ==================== 搜索结果渲染 ====================

    private fun updateSearchView(rawQuery: String) {
        val trimmed = rawQuery.trim()
        val searching = trimmed.isNotEmpty()
        clearButton.visibility = if (searching) View.VISIBLE else View.GONE
        clearSearchOnBack.isEnabled = searching

        if (!searching) {
            homeContentBox.visibility = View.VISIBLE
            searchResultBox.visibility = View.GONE
            return
        }

        homeContentBox.visibility = View.GONE
        searchResultBox.visibility = View.VISIBLE
        searchResultBox.removeAllViews()

        val ctx = context ?: return
        val p = WarmPaperUi.palette(ctx)
        val results = SettingsSearchCatalog.search(trimmed)

        if (results.isEmpty()) {
            searchResultBox.addView(buildEmptySearchCard(ctx, p, trimmed))
            return
        }

        searchResultBox.addView(TextView(ctx).apply {
            text = getString(R.string.ifb_ui_search_results, results.size)
            WarmPaperUi.applySerifTitle(this, sizeSp = 16f, useBrandInk = false)
            setPadding(dp(ctx, 6f), 0, dp(ctx, 6f), dp(ctx, 8f))
        })

        val resultCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardDrawable(ctx, p.cardBg, p.borderStrong, 20f)
        }
        results.forEachIndexed { index, item ->
            if (index > 0) {
                resultCard.addView(View(ctx).apply {
                    setBackgroundColor(p.divider)
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, max(1, dp(ctx, 0.75f))).apply {
                    marginStart = dp(ctx, 16f)
                    marginEnd = dp(ctx, 16f)
                })
            }
            resultCard.addView(buildSearchResultRow(ctx, p, item))
        }
        searchResultBox.addView(resultCard)
    }

    private fun buildSearchResultRow(
        ctx: Context,
        p: WarmPaperUi.Palette,
        item: SearchableSettingItem
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 60f)
            setPadding(dp(ctx, 14f), dp(ctx, 10f), dp(ctx, 14f), dp(ctx, 10f))
            background = RippleDrawable(
                ColorStateList.valueOf(p.brandSoft),
                null,
                GradientDrawable().apply {
                    cornerRadius = WarmPaperUi.dpf(ctx, 16f)
                    setColor(Color.WHITE)
                }
            )
            isClickable = true
            isFocusable = true
            setOnClickListener {
                hideSoftKeyboard()
                navigateWithAnim(item.category.route(item.targetKey))
            }
        }

        row.addView(
            buildIconBadge(ctx, item.category.iconRes, p.brandInk, p.brandSoft, 32f),
            LinearLayout.LayoutParams(dp(ctx, 32f), dp(ctx, 32f)).apply {
                marginEnd = dp(ctx, 12f)
            }
        )

        val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(ctx).apply {
            text = item.title
            setTextColor(p.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        textCol.addView(TextView(ctx).apply {
            text = item.subtitle
            setTextColor(p.muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, marginLp(top = dp(ctx, 2f)))
        row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(ctx, 8f)
        })

        val pill = TextView(ctx).apply {
            text = item.category.titleText
            setTextColor(p.brandInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(ctx, 9f), dp(ctx, 4f), dp(ctx, 9f), dp(ctx, 4f))
            background = WarmPaperUi.pillDrawable(ctx, p.brandSoft)
        }
        row.addView(pill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return row
    }

    private fun buildEmptySearchCard(ctx: Context, p: WarmPaperUi.Palette, query: String): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(ctx, 20f), dp(ctx, 26f), dp(ctx, 20f), dp(ctx, 22f))
            background = cardDrawable(ctx, p.cardBg, p.borderStrong, 20f)
        }

        card.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_baseline_search_24)
            imageTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(p.brand, 180))
        }, LinearLayout.LayoutParams(dp(ctx, 34f), dp(ctx, 34f)))

        card.addView(TextView(ctx).apply {
            text = getString(R.string.ifb_ui_search_empty, query)
            setTextColor(p.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
        }, marginLp(top = dp(ctx, 12f)))

        card.addView(TextView(ctx).apply {
            text = getString(R.string.ifb_ui_search_suggest_tip)
            setTextColor(p.muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
        }, marginLp(top = dp(ctx, 6f), bottom = dp(ctx, 14f)))

        val chips = FlexboxLayout(ctx).apply {
            flexWrap = FlexWrap.WRAP
            justifyContent = JustifyContent.CENTER
        }
        for (term in SettingsSearchCatalog.quickSuggestions) {
            val chip = TextView(ctx).apply {
                text = term
                setTextColor(p.brandInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(dp(ctx, 12f), dp(ctx, 6f), dp(ctx, 12f), dp(ctx, 6f))
                background = WarmPaperUi.pillRipple(ctx, p.brandSoft)
                setOnClickListener {
                    searchInput.setText(term)
                    searchInput.setSelection(term.length)
                }
            }
            chips.addView(chip, FlexboxLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(ctx, 4f), dp(ctx, 4f), dp(ctx, 4f), dp(ctx, 4f))
            })
        }
        card.addView(chips, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    // ==================== 徽章与绘制工具 ====================

    /** 与 Windows 侧边栏、iOS 首页一致的暖橙渐变「If」应用徽章 */
    private fun buildIfLogoBadge(ctx: Context, sizeDp: Float): View {
        val sizePx = dp(ctx, sizeDp)
        val outer = FrameLayout(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFFE38667.toInt(), 0xFFBC5736.toInt())
            ).apply {
                cornerRadius = WarmPaperUi.dpf(ctx, sizeDp * 0.27f)
            }
        }
        val inset = dp(ctx, sizeDp * 0.14f)
        val inner = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = WarmPaperUi.dpf(ctx, sizeDp * 0.18f)
                setColor(0xFFFAF9F5.toInt())
            }
        }
        val label = TextView(ctx).apply {
            text = "If"
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeDp * 0.39f)
            setTextColor(0xFFC6613F.toInt())
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        inner.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val dotSize = dp(ctx, sizeDp * 0.12f)
        val dot = View(ctx).apply {
            background = circleDrawable(0xFF7D8B6A.toInt())
        }
        val dotMargin = dp(ctx, sizeDp * 0.11f)
        inner.addView(dot, FrameLayout.LayoutParams(dotSize, dotSize, Gravity.TOP or Gravity.END).apply {
            topMargin = dotMargin
            marginEnd = dotMargin
        })

        outer.addView(inner, FrameLayout.LayoutParams(sizePx - inset * 2, sizePx - inset * 2, Gravity.CENTER))
        return outer
    }

    private fun buildIconBadge(
        ctx: Context,
        @DrawableRes iconRes: Int,
        tintColor: Int,
        bgColor: Int,
        sizeDp: Float
    ): View {
        val box = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = WarmPaperUi.dpf(ctx, sizeDp * 0.30f)
                setColor(bgColor)
            }
        }
        val iconSize = dp(ctx, sizeDp * 0.56f)
        val iv = ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
            imageTintList = ColorStateList.valueOf(tintColor)
        }
        box.addView(iv, FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER))
        return box
    }

    private fun attachInsetsAndToolbarOffset(ctx: Context) {
        val baseBottom = dp(ctx, 20f)
        ViewCompat.setOnApplyWindowInsetsListener(scrollView) { _, windowInsets ->
            val nav = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val mandatory = windowInsets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
            val wantBottom = max(nav.bottom, mandatory.bottom) + baseBottom
            if (scrollView.paddingBottom != wantBottom) {
                scrollView.bottomPadding = wantBottom
            }
            windowInsets
        }

        val tb = activity?.findViewById<View>(R.id.toolbar) ?: return
        val extra = dp(ctx, 6f)
        scrollView.topPadding = dp(ctx, 88f)
        val syncTop = {
            val tbH = max(tb.bottom, tb.height)
            val targetTop = tbH + extra
            if (tbH > 0 && scrollView.paddingTop != targetTop) {
                scrollView.topPadding = targetTop
            }
        }
        if (tb.height > 0 || tb.bottom > 0) syncTop() else tb.doOnLayout { syncTop() }
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncTop() }
        tb.addOnLayoutChangeListener(listener)
        attachedToolbar = tb
        toolbarLayoutListener = listener
    }

    private fun hideSoftKeyboard() {
        val ctx = context ?: return
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val token = view?.windowToken ?: searchInput.windowToken
        imm?.hideSoftInputFromWindow(token, 0)
    }

    private fun cardDrawable(ctx: Context, fill: Int, stroke: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = WarmPaperUi.dpf(ctx, radiusDp)
            setColor(fill)
            setStroke(max(1, dp(ctx, 0.9f)), stroke)
        }

    private fun cardRipple(ctx: Context, fill: Int, stroke: Int, radiusDp: Float, ripple: Int): RippleDrawable {
        val content = cardDrawable(ctx, fill, stroke, radiusDp)
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = WarmPaperUi.dpf(ctx, radiusDp)
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(ripple), content, mask)
    }

    private fun circleDrawable(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun dp(ctx: Context, value: Float): Int = WarmPaperUi.dp(ctx, value)

    private fun marginLp(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = top
            bottomMargin = bottom
        }

    companion object {
        private const val STATE_QUERY = "ifb_home_search_query"
    }
}
