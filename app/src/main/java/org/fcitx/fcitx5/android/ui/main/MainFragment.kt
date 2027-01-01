/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 * Ifboard: 首页 —— 大标题、状态卡片、搜索和分组的设置列表。
 */
package org.fcitx.fcitx5.android.ui.main

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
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
import androidx.core.view.doOnAttach
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import kotlinx.coroutines.launch
import com.google.android.flexbox.FlexWrap
import com.google.android.flexbox.FlexboxLayout
import com.google.android.flexbox.JustifyContent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.ExactColorKeeper
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.Features
import org.fcitx.fcitx5.android.ifboard.GrammarModel
import org.fcitx.fcitx5.android.ifboard.LanguagePacks
import org.fcitx.fcitx5.android.ifboard.UpdateUi
import org.fcitx.fcitx5.android.ifboard.WanxiangDict
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.input.keyboard.SpanishAssist
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.ifLogoBadge
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.category.SearchableSettingItem
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsCategory
import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsSearchCatalog
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import splitties.views.bottomPadding
import splitties.views.leftPadding
import splitties.views.topPadding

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

    private lateinit var statusCard: View
    private lateinit var statusScrim: View
    private lateinit var statusText: TextView

    /** 各分类的副标题，回到首页时刷新 */
    private val categorySubtitles = mutableMapOf<SettingsCategory, TextView>()

    /** 横屏双栏时左边的那一列：没有卡片和说明，选中的分类有底色 */
    private val inSidebar get() = arguments?.getBoolean(ARG_SIDEBAR) == true
    private val categoryRows = mutableMapOf<SettingsCategory, View>()

    private fun open(cat: SettingsCategory, highlightKey: String? = null) {
        if (inSidebar) (activity as? MainActivity)?.showInDetail(cat, highlightKey)
        else navigateWithAnim(cat.route(highlightKey))
    }

    private fun open(item: SearchableSettingItem) {
        val route = SettingsSearchCatalog.routeFor(item)
        if (route is SettingsRoute.KeyboardLanguageDetail) {
            if (inSidebar) (activity as? MainActivity)?.showRouteInDetail(item.category, route)
            else navigateWithAnim(route)
        } else {
            open(item.category, item.targetKey)
        }
    }

    /** 标出右边正在看的分类 */
    fun showSelected(cat: SettingsCategory?) {
        if (!inSidebar) return
        categoryRows.forEach { (c, row) ->
            if (row.isSelected != (c == cat)) row.isSelected = c == cat
        }
    }

    /** 左栏里要让开摄像头的行，和它们原来的左边距 */
    private val edgeRows = ArrayList<Pair<View, Int>>()
    private var edgeInset = 0

    private fun <T : View> T.avoidCamera(): T = also {
        if (!inSidebar) return@also
        edgeRows += it to it.paddingLeft
        it.leftPadding = edgePadding(it.paddingLeft)
    }

    private fun edgePadding(base: Int): Int {
        val ctx = context ?: return base
        return max(base, if (edgeInset > 0) edgeInset - dp(ctx, 12f) + dp(ctx, 6f) else 0)
    }

    private fun applyEdge(inset: Int) {
        if (!inSidebar || inset == edgeInset) return
        edgeInset = inset
        edgeRows.forEach { (v, base) -> v.leftPadding = edgePadding(base) }
    }

    private var currentQuery: String = ""

    private val clearSearchOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            searchInput.setText("")
            searchInput.clearFocus()
            hideSoftKeyboard()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentQuery = savedInstanceState?.getString(STATE_QUERY).orEmpty()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val p = WarmPaperUi.palette(ctx)
        val isWide = !inSidebar && ctx.resources.configuration.screenWidthDp >= 600

        // 左栏比右边深一点点，看得出是一整条
        val ground = if (inSidebar) ColorUtils.blendARGB(p.canvas, p.cardBg, 0.4f) else p.canvas
        val rootContainer = FrameLayout(ctx).apply {
            setBackgroundColor(if (inSidebar) ground else Color.TRANSPARENT)
        }

        // 横屏宽屏居中限宽，竖屏铺满
        val maxContentWidth = if (isWide) dp(ctx, 640f) else Int.MAX_VALUE
        val innerColumn = object : LinearLayout(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = minOf(MeasureSpec.getSize(widthMeasureSpec), maxContentWidth)
                super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            val sidePad = dp(ctx, if (isWide) 24f else if (inSidebar) 12f else 16f)
            setPadding(sidePad, 0, sidePad, dp(ctx, 16f))
        }

        val wrapper = FrameLayout(ctx).apply {
            addView(
                innerColumn,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)
            )
        }

        scrollView = NestedScrollView(ctx).apply {
            id = R.id.ifb_home_scroll // 有了 id 系统才会记住滚到哪里，从子页面返回时还在原处
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            setBackgroundColor(Color.TRANSPARENT)
            addView(wrapper, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        // 1. 大标题与搜索
        val gap = dp(ctx, 14f)
        innerColumn.addView(buildTitleRow(ctx, if (inSidebar) 28f else 36f).avoidCamera(), marginLp(bottom = gap))
        innerColumn.addView(buildSearchBar(ctx, p).avoidCamera(), marginLp(bottom = gap))

        // 2. 状态卡片 + 分组列表
        homeContentBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        setupBannerCard = buildSetupBanner(ctx, p).avoidCamera()
        homeContentBox.addView(setupBannerCard, marginLp(bottom = dp(ctx, 6f)))
        statusCard = buildStatusCard(ctx)
        homeContentBox.addView(statusCard, marginLp(bottom = dp(ctx, 6f)))
        SettingsCategory.available.filter { it.group != null }.groupBy { it.group }.forEach { (group, cats) ->
            homeContentBox.addView(groupHeader(ctx, p, group.orEmpty()).avoidCamera())
            homeContentBox.addView(buildGroupCard(ctx, p, cats))
        }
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

        // 状态栏后面垫一条底色，滚上去的内容不和时间、图标叠在一起
        statusScrim = View(ctx).apply { setBackgroundColor(ground) }
        rootContainer.addView(statusScrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))

        attachInsets(ctx)

        // 进了子页面再回来，输入框是新建的，要把搜索词填回去，否则框是空的、下面还留着搜索结果
        val query = currentQuery
        if (query.isNotEmpty()) {
            searchInput.setText(query)
            searchInput.setSelection(query.length)
        }

        return rootContainer
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (savedInstanceState == null) {
            (activity as? AppCompatActivity)?.let { UpdateUi.autoCheck(it) }
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, clearSearchOnBack)
        refreshDynamicState()
        updateSearchView(currentQuery)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var lastEsReady: Boolean? = null
                LanguagePacks.states.collect {
                    val ready = context?.let { SpanishAssist.isDictReady(it) } ?: false
                    if (lastEsReady != null && ready != lastEsReady && currentQuery.isNotEmpty()) {
                        updateSearchView(currentQuery)
                    }
                    lastEsReady = ready
                }
            }
        }
        if (inSidebar) {
            val selected = (activity as? MainActivity)?.openCategory
            showSelected(selected)
            // 选中的那项在屏幕外时滚过去
            view.post {
                categoryRows[selected]?.let { it.requestRectangleOnScreen(android.graphics.Rect(0, 0, it.width, it.height), true) }
            }
        }
    }

    // 剪贴板同步的连接状态是异步建立的：首页停留时随状态变化刷新，免得一直显示刚启动时的「未开启」
    private val clipStatusListener: (String) -> Unit = { if (isResumed) refreshDynamicState() }

    override fun onResume() {
        super.onResume()
        ClipSync.onStatusChanged = clipStatusListener
        refreshDynamicState()
        if (currentQuery.isNotEmpty()) updateSearchView(currentQuery)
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
        categorySubtitles.clear()
        categoryRows.clear()
        edgeRows.clear()
        edgeInset = 0
        super.onDestroyView()
    }

    /** 刷新输入法启用状态与各分类的副标题 */
    fun refreshDynamicState() {
        val ctx = context ?: return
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

        statusCard.visibility = if (ready) View.VISIBLE else View.GONE
        statusText.text = if (ClipSync.isEnabled()) "剪贴板同步：${ClipSync.displayStatus}" else "键盘测试与系统权限"

        categorySubtitles.forEach { (cat, tv) ->
            tv.text = subtitle(ctx, cat)
            // 左边那一列只留标题，要用户处理的事才写出来
            if (inSidebar) tv.visibility =
                if (cat == SettingsCategory.Appearance && ExactColorKeeper.isLost(ctx)) View.VISIBLE else View.GONE
        }
    }

    /** 能一眼看出当前状态的分类显示状态，其余显示里面有什么 */
    private fun subtitle(ctx: Context, cat: SettingsCategory): String = when (cat) {
        SettingsCategory.Dictionary ->
            (if (WanxiangDict.active(ctx)) "万象词库" else "雾凇词库") +
                (GrammarModel.installedKind(ctx)?.let { " · ${it.label}" } ?: " · 语法模型未下载")
        SettingsCategory.Sync -> {
            val last = PreferenceManager.getDefaultSharedPreferences(ctx).getLong("ifb_webdav_last", 0L)
            when {
                !Features.syncEnabled -> "已关闭"
                !Features.clipSyncAvailable && !Features.transferAvailable && !Features.dictSyncAvailable ->
                    "未设置"
                last > 0L -> "上次同步 " + SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(last))
                else -> cat.shortDesc
            }
        }
        SettingsCategory.Appearance -> if (ExactColorKeeper.isLost(ctx)) "精确取色权限已失效" else cat.shortDesc
        SettingsCategory.About -> "v${BuildConfig.VERSION_NAME} · 新手引导、常见问题"
        else -> cat.shortDesc
    }

    // ==================== 视图构建 ====================

    private fun buildSearchBar(ctx: Context, p: WarmPaperUi.Palette): View {
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 48f)
            setPadding(dp(ctx, 14f), dp(ctx, 2f), dp(ctx, 10f), dp(ctx, 2f))
            background = cardDrawable(ctx, p.cardBg, WarmPaperUi.CARD_RADIUS_DP)
        }

        val searchIcon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_baseline_search_24)
            imageTintList = ColorStateList.valueOf(p.muted)
        }
        bar.addView(searchIcon, LinearLayout.LayoutParams(dp(ctx, 20f), dp(ctx, 20f)).apply {
            marginEnd = dp(ctx, 10f)
        })

        searchInput = EditText(ctx).apply {
            background = null
            hint = getString(R.string.ifb_ui_search_hint)
            setTextColor(p.text)
            setHintTextColor(p.muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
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
            background = cardDrawable(ctx, softBg, WarmPaperUi.CARD_RADIUS_DP)
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = buildIconBadge(ctx, R.drawable.ic_ifb_cat_keys, p.onBrand, p.brand, 38f)
        headerRow.addView(badge, LinearLayout.LayoutParams(dp(ctx, 38f), dp(ctx, 38f)).apply {
            marginEnd = dp(ctx, 12f)
        })

        val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        setupBannerTitle = TextView(ctx).apply {
            WarmPaperUi.applyTitle(this, 17f)
        }
        setupBannerDesc = TextView(ctx).apply {
            setTextColor(p.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(0f, 1.2f)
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
            setTextColor(p.onBrand)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = WarmPaperUi.MEDIUM
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 38f)
            setPadding(dp(ctx, 16f), dp(ctx, 8f), dp(ctx, 16f), dp(ctx, 8f))
            background = WarmPaperUi.pillRipple(ctx, p.brand)
        }
        val guideBtn = TextView(ctx).apply {
            text = getString(R.string.ifb_setup_banner_guide_btn)
            setTextColor(p.brandInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = WarmPaperUi.MEDIUM
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 38f)
            setPadding(dp(ctx, 14f), dp(ctx, 8f), dp(ctx, 14f), dp(ctx, 8f))
            background = WarmPaperUi.pillRipple(ctx, p.surface, softStroke, 1f)
            setOnClickListener {
                startActivity(android.content.Intent(ctx, org.fcitx.fcitx5.android.ui.setup.SetupActivity::class.java))
            }
        }
        btnRow.addView(setupPrimaryBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(ctx, 8f)
        })
        btnRow.addView(guideBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(btnRow, marginLp(top = dp(ctx, 12f)))

        return card
    }

    private fun buildTitleRow(ctx: Context, sizeSp: Float = 36f): View = TextView(ctx).apply {
        text = getString(R.string.app_name)
        WarmPaperUi.applyTitle(this, sizeSp)
        letterSpacing = -0.02f
        includeFontPadding = false
        setPadding(dp(ctx, 4f), dp(ctx, 6f), dp(ctx, 4f), dp(ctx, 2f))
    }

    /** 键盘能用时的状态卡片，点进「启用与权限」。和下面的分类用同一种卡片和行，不另搞一套样子 */
    private fun buildStatusCard(ctx: Context): View {
        val p = WarmPaperUi.palette(ctx)
        val (row, note) = buildRow(
            ctx, p, R.drawable.ic_baseline_check_24, p.brand, "键盘已就绪", first = true, last = true,
            badge = ifLogoBadge(ctx, if (inSidebar) 32f else 36f)
        ) { open(SettingsCategory.Common) }
        categoryRows[SettingsCategory.Common] = row
        statusText = note
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            if (!inSidebar) background = cardDrawable(ctx, p.cardBg, WarmPaperUi.CARD_RADIUS_DP)
            addView(row)
        }
    }

    private fun chevron(ctx: Context, color: Int) = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_baseline_keyboard_arrow_right_24)
        imageTintList = ColorStateList.valueOf(color)
    }

    private fun groupHeader(ctx: Context, p: WarmPaperUi.Palette, title: String) = TextView(ctx).apply {
        text = title
        typeface = WarmPaperUi.MEDIUM
        setTextColor(p.brandInk)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        if (inSidebar) setPadding(dp(ctx, 12f), dp(ctx, 14f), dp(ctx, 4f), dp(ctx, 4f))
        else setPadding(dp(ctx, 4f), dp(ctx, 22f), dp(ctx, 4f), dp(ctx, 8f))
    }

    private fun buildGroupCard(ctx: Context, p: WarmPaperUi.Palette, cats: List<SettingsCategory>): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            if (!inSidebar) background = cardDrawable(ctx, p.cardBg, WarmPaperUi.CARD_RADIUS_DP)
        }
        cats.forEachIndexed { i, cat ->
            if (i > 0 && !inSidebar) card.addView(View(ctx).apply {
                setBackgroundColor(p.divider)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, max(1, dp(ctx, 0.6f))).apply {
                marginStart = dp(ctx, 66f)
                marginEnd = dp(ctx, 16f)
            })
            card.addView(buildCategoryRow(ctx, p, cat, first = i == 0, last = i == cats.lastIndex))
        }
        return card
    }

    private fun buildCategoryRow(ctx: Context, p: WarmPaperUi.Palette, cat: SettingsCategory, first: Boolean, last: Boolean): View {
        val (row, note) = buildRow(ctx, p, cat.iconRes, cat.hue ?: p.brand, getString(cat.titleRes), first, last) {
            open(cat)
        }
        categoryRows[cat] = row
        note.text = cat.shortDesc
        categorySubtitles[cat] = note
        return row
    }

    /** 首页卡片里的一行：图标、标题、说明、箭头。@return 这一行和它的说明文字 */
    private fun buildRow(
        ctx: Context, p: WarmPaperUi.Palette, icon: Int, hue: Int, title: String,
        first: Boolean, last: Boolean, badge: View? = null, onClick: () -> Unit
    ): Pair<View, TextView> {
        // 水波纹自己带圆角，不用把整张卡片裁一遍：裁剪在滚动时每一帧都要付钱
        val r = WarmPaperUi.dpf(ctx, WarmPaperUi.CARD_RADIUS_DP)
        val top = if (first || inSidebar) r else 0f
        val bottom = if (last || inSidebar) r else 0f
        val selectedFill = if (!inSidebar) null else StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_selected), GradientDrawable().apply {
                setColor(p.brandSoft)
                cornerRadius = r
            })
            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, if (inSidebar) 48f else 66f)
            if (inSidebar) setPadding(dp(ctx, 12f), dp(ctx, 7f), dp(ctx, 12f), dp(ctx, 7f))
            else setPadding(dp(ctx, 16f), dp(ctx, 10f), dp(ctx, 12f), dp(ctx, 10f))
            background = RippleDrawable(ColorStateList.valueOf(p.brandSoft), selectedFill, GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
            })
            setOnClickListener {
                hideSoftKeyboard()
                onClick()
            }
        }.avoidCamera()
        val badgeSize = if (inSidebar) 32f else 36f
        row.addView(
            badge ?: WarmPaperUi.iconTones(ctx, hue).let { (soft, ink) -> buildIconBadge(ctx, icon, ink, soft, badgeSize) },
            LinearLayout.LayoutParams(dp(ctx, badgeSize), dp(ctx, badgeSize)).apply { marginEnd = dp(ctx, if (inSidebar) 12f else 14f) }
        )
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(ctx).apply {
            text = title
            typeface = WarmPaperUi.MEDIUM
            setTextColor(p.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (inSidebar) 16f else 17f)
            if (inSidebar) {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        })
        val note = TextView(ctx).apply {
            setTextColor(p.muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (inSidebar) 13f else 14f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(note, marginLp(top = dp(ctx, 1f)))
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (!inSidebar) row.addView(chevron(ctx, p.muted), LinearLayout.LayoutParams(dp(ctx, 20f), dp(ctx, 20f)))
        return row to note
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
            WarmPaperUi.applyTitle(this, 16f)
            setPadding(if (inSidebar) edgePadding(dp(ctx, 6f)) else dp(ctx, 6f), 0, dp(ctx, 6f), dp(ctx, 8f))
        })

        val resultCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardDrawable(ctx, p.cardBg, WarmPaperUi.CARD_RADIUS_DP)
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
            setPadding(if (inSidebar) edgePadding(dp(ctx, 14f)) else dp(ctx, 14f), dp(ctx, 10f), dp(ctx, 14f), dp(ctx, 10f))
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
                open(item)
            }
        }

        row.addView(
            WarmPaperUi.iconTones(ctx, item.category.hue ?: p.brand).let { (soft, ink) -> buildIconBadge(ctx, item.category.iconRes, ink, soft, 32f) },
            LinearLayout.LayoutParams(dp(ctx, 32f), dp(ctx, 32f)).apply {
                marginEnd = dp(ctx, 12f)
            }
        )

        val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(ctx).apply {
            text = item.title
            typeface = WarmPaperUi.MEDIUM
            setTextColor(p.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        if (item.subtitle.isNotBlank()) textCol.addView(TextView(ctx).apply {
            text = item.subtitle
            setTextColor(p.muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, marginLp(top = dp(ctx, 2f)))
        row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(ctx, 8f)
        })

        val pill = TextView(ctx).apply {
            text = item.category.titleText
            setTextColor(p.brandInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(ctx, 9f), dp(ctx, 4f), dp(ctx, 9f), dp(ctx, 4f))
            background = WarmPaperUi.pillDrawable(ctx, p.brandSoft)
        }
        if (!inSidebar) row.addView(pill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return row
    }

    private fun buildEmptySearchCard(ctx: Context, p: WarmPaperUi.Palette, query: String): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(ctx, 20f), dp(ctx, 26f), dp(ctx, 20f), dp(ctx, 22f))
            background = cardDrawable(ctx, p.cardBg, WarmPaperUi.CARD_RADIUS_DP)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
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
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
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

    /** 首页没有顶栏，内容从状态栏下面开始 */
    private fun attachInsets(ctx: Context) {
        val baseTop = dp(ctx, if (WarmPaperUi.isShort(ctx)) 8f else 18f)
        val baseBottom = dp(ctx, 20f)
        ViewCompat.setOnApplyWindowInsetsListener(scrollView) { _, windowInsets ->
            val status = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars())
            val nav = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val mandatory = windowInsets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
            applyEdge(max(nav.left, windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout()).left))
            scrollView.topPadding = status.top + baseTop
            if (statusScrim.layoutParams.height != status.top) {
                statusScrim.layoutParams = statusScrim.layoutParams.apply { height = status.top }
            }
            scrollView.bottomPadding = max(nav.bottom, mandatory.bottom) + baseBottom
            windowInsets
        }
        scrollView.doOnAttach { ViewCompat.requestApplyInsets(it) }
    }

    private fun hideSoftKeyboard() {
        val ctx = context ?: return
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val token = view?.windowToken ?: searchInput.windowToken
        imm?.hideSoftInputFromWindow(token, 0)
    }

    private fun cardDrawable(ctx: Context, fill: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = WarmPaperUi.dpf(ctx, radiusDp)
            setColor(fill)
        }


    private fun dp(ctx: Context, value: Float): Int = WarmPaperUi.dp(ctx, value)

    private fun marginLp(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = top
            bottomMargin = bottom
        }

    companion object {
        private const val ARG_SIDEBAR = "ifb_sidebar"

        fun sidebar() = MainFragment().apply {
            arguments = Bundle().apply { putBoolean(ARG_SIDEBAR, true) }
        }

        private const val STATE_QUERY = "ifb_home_search_query"
    }
}
