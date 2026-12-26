/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「添加语言和键盘」下载页（SettingsRoute.KeyboardStore）。
 * 采用 WarmPaperUi 暖纸卡片风格：顶部搜索框、已添加列表、全部语言列表（日语也在其中）、码表入口；点击语言可查看各布局的小键盘预览、一键添加/移除，并按需下载/删除语言词典。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.SubtypeManager
import org.fcitx.fcitx5.android.ifboard.FcitxChineseData
import org.fcitx.fcitx5.android.ifboard.JapaneseDict
import org.fcitx.fcitx5.android.ifboard.LanguagePacks
import org.fcitx.fcitx5.android.input.keyboard.KeyboardCatalog
import org.fcitx.fcitx5.android.input.keyboard.KeyboardLanguage
import org.fcitx.fcitx5.android.input.keyboard.KeyboardLayoutSpec
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.collectCalmly
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import kotlin.math.max

class KeyboardStoreFragment : Fragment() {

    private val viewModel: MainViewModel by activityViewModels()
    private val fcitx get() = viewModel.fcitx

    private var toolbarLayoutListener: View.OnLayoutChangeListener? = null
    private var attachedToolbar: View? = null

    private lateinit var scrollView: ScrollView
    private lateinit var contentColumn: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var clearSearchBtn: TextView
    private lateinit var enabledSection: LinearLayout
    private lateinit var specialSection: LinearLayout
    private lateinit var catalogSection: LinearLayout

    private var searchQuery: String = ""
    private var enabledEntries: List<InputMethodEntry> = emptyList()
    private var enabledSet: Set<String> = emptySet()

    /** 当前打开的语言详情弹窗刷新钩子（词典进度变化或布局增删时同步刷新弹窗内部状态） */
    private var activeDialogRefresher: (() -> Unit)? = null
    private var activeDialog: AlertDialog? = null

    private fun dp(v: Float) = WarmPaperUi.dp(requireContext(), v)
    private fun dpf(v: Float) = WarmPaperUi.dpf(requireContext(), v)
    private val palette get() = WarmPaperUi.palette(requireContext())

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val p = palette

        contentColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(8f), dp(16f), dp(24f))
        }

        // 顶部搜索卡片
        val searchBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48f)
            setPadding(dp(16f), dp(4f), dp(10f), dp(4f))
            background = boxDrawable(16f, p.cardBg, p.borderStrong, 1f)
        }
        searchInput = EditText(ctx).apply {
            hint = "搜索语言或布局"
            isSingleLine = true
            background = null
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(p.text)
            setHintTextColor(p.muted)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString().orEmpty()
                    clearSearchBtn.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
                    renderAll()
                }
            })
        }
        clearSearchBtn = TextView(ctx).apply {
            text = "清除"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(p.brandInk)
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            visibility = View.GONE
            setOnClickListener { searchInput.setText("") }
        }
        searchBox.addView(searchInput, LinearLayout.LayoutParams(0, -2, 1f))
        searchBox.addView(clearSearchBtn, LinearLayout.LayoutParams(-2, -2))
        contentColumn.addView(
            searchBox,
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12f) }
        )

        enabledSection = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        specialSection = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        catalogSection = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        contentColumn.addView(enabledSection, LinearLayout.LayoutParams(-1, -2))
        contentColumn.addView(catalogSection, LinearLayout.LayoutParams(-1, -2))
        contentColumn.addView(specialSection, LinearLayout.LayoutParams(-1, -2))

        // 底部词频来源与许可说明
        contentColumn.addView(TextView(ctx).apply {
            text = "${LanguagePacks.SOURCE_NOTICE}\n未下载词典也能正常打字；下载后提供联想补全（拉丁语种支持滑行输入）。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(p.muted)
            setLineSpacing(dpf(2f), 1.15f)
            setPadding(dp(6f), dp(12f), dp(6f), dp(8f))
        }, LinearLayout.LayoutParams(-1, -2))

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

        // 预留顶栏高度，避免搜索框被顶栏盖住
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

        return scrollView
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    LanguagePacks.states.collectCalmly({ listOf(catalogSection, activeDialog?.window?.decorView) }) {
                        renderCatalog()
                        activeDialogRefresher?.invoke()
                    }
                }
                launch {
                    var last: Any? = null
                    FcitxChineseData.state.collectCalmly({ listOf(specialSection) }) {
                        renderSpecial()
                        if (it::class != last) refreshEnabledFromFcitx()
                        last = it::class
                    }
                }
                launch {
                    var last: Any? = null
                    JapaneseDict.state.collectCalmly({ listOf(catalogSection) }) {
                        renderCatalog()
                        // 下完、删掉才可能改变已启用的输入法，下载途中不用每次都去问引擎
                        if (it::class != last) refreshEnabledFromFcitx()
                        last = it::class
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshEnabledFromFcitx()
    }

    override fun onDestroyView() {
        activeDialog?.dismiss()
        activeDialog = null
        activeDialogRefresher = null
        toolbarLayoutListener?.let { attachedToolbar?.removeOnLayoutChangeListener(it) }
        toolbarLayoutListener = null
        attachedToolbar = null
        super.onDestroyView()
    }

    private fun refreshEnabledFromFcitx() {
        val ctx = context ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val list = fcitx.runOnReady {
                KeyboardCatalog.migrateLegacyEnglishLayoutOnce(ctx, this)
                enabledIme().toList()
            }
            if (!isAdded) return@launch
            enabledEntries = list
            enabledSet = list.mapTo(HashSet()) { it.uniqueName }
            renderAll()
            activeDialogRefresher?.invoke()
        }
    }

    private fun setImeEnabled(uniqueName: String, enable: Boolean) {
        val ctx = context ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            var blockedLast = false
            val updated = fcitx.runOnReady {
                val now = enabledIme().map { it.uniqueName }
                val next = if (enable) {
                    (now + uniqueName).distinct()
                } else {
                    (now - uniqueName).also {
                        if (it.isEmpty()) blockedLast = true
                    }
                }
                if (!blockedLast && next != now) {
                    setEnabledIme(next.toTypedArray())
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        SubtypeManager.syncWith(enabledIme())
                    }
                }
                enabledIme().toList()
            }
            if (!isAdded) return@launch
            if (blockedLast) {
                Toast.makeText(ctx, "至少要保留一个已启用的输入法", Toast.LENGTH_SHORT).show()
            }
            enabledEntries = updated
            enabledSet = updated.mapTo(HashSet()) { it.uniqueName }
            renderAll()
            activeDialogRefresher?.invoke()
        }
    }

    private fun renderAll() {
        renderEnabled()
        renderSpecial()
        renderCatalog()
    }

    // ---------------------------------------------------------------- 已添加区

    private fun renderEnabled() {
        val ctx = context ?: return
        val p = palette
        enabledSection.removeAllViews()
        val q = searchQuery.trim().lowercase()
        val shown = if (q.isEmpty()) {
            enabledEntries
        } else {
            enabledEntries.filter { entry ->
                val disp = KeyboardCatalog.displayNameOf(entry.uniqueName, entry.displayName).lowercase()
                val lang = KeyboardCatalog.findLanguageByUniqueName(entry.uniqueName)
                disp.contains(q) ||
                    entry.uniqueName.lowercase().contains(q) ||
                    (lang != null && (lang.zhName.lowercase().contains(q) || lang.nativeName.lowercase().contains(q)))
            }
        }
        if (shown.isEmpty()) return

        enabledSection.addView(sectionHeader("已添加（${enabledEntries.size}）"))
        for (entry in shown) {
            val disp = KeyboardCatalog.displayNameOf(entry.uniqueName, entry.displayName)
            val spec = KeyboardCatalog.findLayout(entry.uniqueName)
            val lang = spec?.let { KeyboardCatalog.findLanguageByCode(it.languageCode) }
            val sub = when {
                entry.uniqueName == "rime" -> "中文输入法（在「中文 → 输入方案」里增删拼音/双拼/九键等）"
                entry.uniqueName == JapaneseDict.IME -> "日语 · 罗马字输入"
                entry.uniqueName in FcitxChineseData.imes ->
                    if (FcitxChineseData.installed(ctx)) "Fcitx 自带的中文输入法" else "还缺词库，点按下载（约 ${LanguagePacks.formatSize(FcitxChineseData.SIZE)}）"
                builtinImes.any { it.ime == entry.uniqueName } -> builtinImes.first { it.ime == entry.uniqueName }.note
                lang != null && spec != null -> {
                    val dictHint = when {
                        lang.dictCode == null -> "内置英文词典"
                        LanguagePacks.installed(ctx, lang.dictCode) -> "词典已下载"
                        else -> "未下载词典（可正常打字）"
                    }
                    "${lang.nativeName} · ${spec.layoutZhName} · $dictHint"
                }
                else -> entry.uniqueName
            }
            val canRemove = enabledEntries.size > 1
            val card = cardRow(
                title = disp,
                subtitle = sub,
                badgeText = null,
                actionText = if (canRemove) "移除" else null,
                actionPrimary = false,
                onAction = if (canRemove) {
                    { setImeEnabled(entry.uniqueName, false) }
                } else null,
                onCardClick = {
                    if (lang != null) showLanguageDialog(lang)
                    else if (entry.uniqueName == JapaneseDict.IME) onJapaneseClick()
                    else if (entry.uniqueName in FcitxChineseData.imes) onFcitxChineseClick(entry.uniqueName)
                }
            )
            enabledSection.addView(card, cardMarginParams())
        }
    }

    // ---------------------------------------------------------------- 码表区

    private fun renderSpecial() {
        val ctx = context ?: return
        specialSection.removeAllViews()
        val q = searchQuery.trim().lowercase()
        val showTable = q.isEmpty() || listOf("码表", "碼表", "五笔", "五筆", "仓颉", "倉頡", "table", "导入")
            .any { it.contains(q) || q.contains(it) }
        val showFcitx = q.isEmpty() || (FcitxChineseData.imes.values + listOf("中文", "fcitx", "wubi", "pinyin", "shuangpin")).any { it.contains(q) }
        if (!showTable && !showFcitx) return

        specialSection.addView(sectionHeader("更多中文输入法"))
        if (showFcitx) specialSection.addView(fcitxChineseCard(ctx), cardMarginParams())
        if (!showTable) return
        specialSection.addView(
            cardRow(
                title = getString(R.string.table_im),
                subtitle = "导入或管理五笔、仓颉、郑码等自定义码表词库",
                badgeText = null,
                actionText = "管理",
                actionPrimary = false,
                onAction = { navigateWithAnim(SettingsRoute.TableInputMethods) },
                onCardClick = { navigateWithAnim(SettingsRoute.TableInputMethods) }
            ),
            cardMarginParams()
        )
    }

    private fun fcitxChineseCard(ctx: Context): View {
        val st = FcitxChineseData.state.value
        val down = st as? FcitxChineseData.State.Downloading
        val installed = FcitxChineseData.installed(ctx)
        val on = FcitxChineseData.imes.filterKeys { it in enabledSet }.values
        val percent = down?.let { (it.done * 100 / FcitxChineseData.SIZE).toInt().coerceIn(0, 100) }
        return cardRow(
            title = "Fcitx 自带的拼音和五笔",
            subtitle = when {
                down != null -> "正在下载词库 $percent%（共 ${LanguagePacks.formatSize(FcitxChineseData.SIZE)}）"
                st == FcitxChineseData.State.Deleting -> "正在删除词库…"
                st is FcitxChineseData.State.Failed -> "下载失败：${st.message}。点按重试"
                installed && on.isNotEmpty() -> "正在用：${on.joinToString("、")}"
                installed -> "词库已下载，点按选一种启用"
                else -> "一般用不到：「中文」里已经有拼音、双拼和五笔。词库约 ${LanguagePacks.formatSize(FcitxChineseData.SIZE)}"
            },
            badgeText = if (down != null) "下载中" else null,
            actionText = when {
                down != null || st == FcitxChineseData.State.Deleting -> null
                installed -> "选择"
                else -> "下载"
            },
            actionPrimary = false,
            progress = percent,
            onAction = { onFcitxChineseClick() },
            onCardClick = { onFcitxChineseClick() }
        )
    }

    /** [ime] 是已经加进列表、但还缺词库的那一种 */
    private fun onFcitxChineseClick(ime: String? = null) {
        val ctx = requireContext()
        if (FcitxChineseData.busy) return
        if (ime != null && !FcitxChineseData.installed(ctx)) {
            FcitxChineseData.startAndEnable(ctx, ime)
            return
        }
        val all = FcitxChineseData.imes.entries.toList()
        val installed = FcitxChineseData.installed(ctx)
        AlertDialog.Builder(ctx)
            .setTitle(if (installed) "启用或移除哪一种？" else "想用哪一种？")
            .setItems(all.map { if (it.key in enabledSet) "${it.value}（已启用，点按移除）" else it.value }.toTypedArray()) { _, i ->
                val key = all[i].key
                if (key in enabledSet) setImeEnabled(key, false) else FcitxChineseData.startAndEnable(ctx, key)
            }
            .apply {
                if (installed) setNeutralButton("删除词库") { _, _ -> FcitxChineseData.delete(ctx) }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun japaneseMatches(): Boolean {
        val q = searchQuery.trim().lowercase()
        return q.isEmpty() || listOf("日语", "日語", "日本語", "japanese", "ja-jp", "anthy", "假名", "罗马字")
            .any { it.contains(q) }
    }

    /** 引擎随主程序带着、点一下就能用的语言 */
    private class BuiltinIme(val ime: String, val title: String, val note: String, val words: List<String>)

    private val builtinImes = listOf(
        BuiltinIme(
            KeyboardCatalog.HANGUL_IME, "韩语", "한국어 · 两套式（두벌식）· 不用下载词典",
            listOf("韩语", "韓語", "朝鲜语", "한국어", "korean", "ko-kr", "hangul", "谚文")
        ),
        BuiltinIme(
            KeyboardCatalog.TELEX_IME, "越南语（Telex）", "Tiếng Việt · 用字母打声调：aa→â，dd→đ，as→á",
            listOf("越南语", "越南語", "tiếng việt", "tieng viet", "vietnamese", "vi-vn", "telex", "unikey")
        )
    )

    private fun builtinCard(item: BuiltinIme): View {
        val enabled = item.ime in enabledSet
        return cardRow(
            title = item.title,
            subtitle = item.note,
            badgeText = if (enabled) "已添加" else null,
            actionText = if (enabled) "移除" else "添加",
            actionPrimary = false,
            onAction = { setImeEnabled(item.ime, !enabled) },
            onCardClick = { if (!enabled) setImeEnabled(item.ime, true) }
        )
    }

    /** 日语用自己的转换引擎，不是一种键盘布局，所以卡片单独拼，位置和样子同其他语言一样 */
    private fun japaneseCard(ctx: Context): View {
            val js = JapaneseDict.state.value
            val installed = JapaneseDict.installed(ctx)
            val enabled = JapaneseDict.IME in enabledSet
            val subtitle = when (js) {
                is JapaneseDict.State.Downloading ->
                    "正在下载词典 ${js.done * 100 / JapaneseDict.SIZE}%（${LanguagePacks.formatSize(js.done)} / ${LanguagePacks.formatSize(JapaneseDict.SIZE)}）"
                is JapaneseDict.State.Failed -> "下载失败：${js.message}。点按重试"
                else -> when {
                    installed -> "日本語 · 罗马字输入 · 词典已下载"
                    else -> "日本語 · 罗马字输入 · 词典约 ${LanguagePacks.formatSize(JapaneseDict.SIZE)}"
                }
            }
            val badge = when {
                js is JapaneseDict.State.Downloading -> "下载中"
                enabled -> "已添加"
                else -> null
            }
            val actionText = when {
                js is JapaneseDict.State.Downloading -> null
                installed -> "选择"
                else -> "下载"
            }
            return cardRow(
                    title = "日语",
                    subtitle = subtitle,
                    badgeText = badge,
                    actionText = actionText,
                    actionPrimary = false,
                    progress = if (js is JapaneseDict.State.Downloading) {
                        ((js.done * 100L) / JapaneseDict.SIZE).toInt().coerceIn(0, 100)
                    } else null,
                    onAction = { onJapaneseClick() },
                    onCardClick = { onJapaneseClick() }
                )
    }

    private fun onJapaneseClick() {
        val ctx = requireContext()
        when {
            JapaneseDict.busy -> {}
            !JapaneseDict.installed(ctx) -> JapaneseDict.startAndEnable(ctx)
            else -> {
                val enabled = JapaneseDict.IME in enabledSet
                AlertDialog.Builder(ctx)
                    .setTitle("日语（Anthy）")
                    .setMessage("词典已经下载好了。可以启用或移出输入法列表，或删除词典释放约 20 MB 空间。")
                    .setPositiveButton(if (enabled) "移出列表" else "启用") { _, _ ->
                        if (enabled) {
                            JapaneseDict.disable()
                            setImeEnabled(JapaneseDict.IME, false)
                        } else {
                            JapaneseDict.startAndEnable(ctx)
                        }
                    }
                    .setNegativeButton("删除词典") { _, _ ->
                        JapaneseDict.delete(ctx)
                        setImeEnabled(JapaneseDict.IME, false)
                    }
                    .setNeutralButton("取消", null)
                    .create()
                    .showWarm()
            }
        }
    }

    // ---------------------------------------------------------------- 语言目录区

    private fun renderCatalog() {
        val ctx = context ?: return
        catalogSection.removeAllViews()
        val matched = KeyboardCatalog.searchLanguages(searchQuery)
        val showJa = japaneseMatches()
        val q = searchQuery.trim().lowercase()
        val (telex, korean) = builtinImes.filter { b -> q.isEmpty() || b.words.any { it.contains(q) } }
            .partition { it.ime == KeyboardCatalog.TELEX_IME }
        val extra = telex.size + korean.size + if (showJa) 1 else 0
        catalogSection.addView(sectionHeader("所有语言（${matched.size + extra}）"))
        if (matched.isEmpty() && extra == 0) {
            catalogSection.addView(TextView(ctx).apply {
                text = "没有找到匹配的语言或键盘布局"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(palette.muted)
                setPadding(dp(8f), dp(12f), dp(8f), dp(12f))
            })
            return
        }

        // 日语、韩语排在越南语前面，和其他亚洲语言挨着；越南语没被搜出来时放最后
        var asianLeft = true
        fun addAsian() {
            if (!asianLeft) return
            asianLeft = false
            if (showJa) catalogSection.addView(japaneseCard(ctx), cardMarginParams())
            korean.forEach { catalogSection.addView(builtinCard(it), cardMarginParams()) }
        }
        for (lang in matched) {
            if (lang.code == "vi") addAsian()
            val enabledCount = lang.layouts.count { it.uniqueName in enabledSet }
            val dictCode = lang.dictCode
            val pack = dictCode?.let { LanguagePacks.PACKS[it] }
            val dState = dictCode?.let { LanguagePacks.stateOf(it) } ?: LanguagePacks.State.Idle
            val dictInstalled = dictCode != null && LanguagePacks.installed(ctx, dictCode)

            val dictText = when {
                dictCode == null -> "内置词典"
                dState is LanguagePacks.State.Downloading -> {
                    val pct = if (dState.total > 0) (dState.done * 100L / dState.total).toInt().coerceIn(0, 100) else 0
                    "正在下载词典 $pct%"
                }
                dState is LanguagePacks.State.Failed -> "词典下载失败"
                dictInstalled -> "词典已下载"
                pack != null -> "词典约 ${LanguagePacks.formatSize(pack.size)}"
                else -> "无词典"
            }
            val layoutSummary = if (lang.layouts.size > 1) "${lang.layouts.size} 种布局可选" else lang.layouts.first().layoutZhName
            val subtitle = buildString {
                append(lang.nativeName).append(" · ").append(layoutSummary).append(" · ").append(dictText)
                if (lang.note.isNotEmpty()) append("\n").append(lang.note)
            }
            val badge = if (enabledCount > 0) "已添加 $enabledCount" else null
            val progress = (dState as? LanguagePacks.State.Downloading)?.let {
                if (it.total > 0) (it.done * 100L / it.total).toInt().coerceIn(0, 100) else 0
            }

            catalogSection.addView(
                cardRow(
                    title = lang.zhName,
                    subtitle = subtitle,
                    badgeText = badge,
                    actionText = "选择",
                    actionPrimary = false,
                    progress = progress,
                    onAction = { showLanguageDialog(lang) },
                    onCardClick = { showLanguageDialog(lang) }
                ),
                cardMarginParams()
            )
        }
        addAsian()
        telex.forEach { catalogSection.addView(builtinCard(it), cardMarginParams()) }
    }

    // ---------------------------------------------------------------- 语言详情与小键盘预览弹窗

    private fun showLanguageDialog(lang: KeyboardLanguage) {
        val ctx = requireContext()
        val p = palette
        activeDialog?.dismiss()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(12f), dp(20f), dp(8f))
        }
        val subtitleView = TextView(ctx).apply {
            text = buildString {
                append("${lang.nativeName}（${lang.code}）")
                if (lang.note.isNotEmpty()) append("\n").append(lang.note)
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(p.textSecondary)
            setLineSpacing(dpf(2f), 1.15f)
            setPadding(0, 0, 0, dp(10f))
        }
        root.addView(subtitleView)

        val dictContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val layoutsContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(dictContainer, LinearLayout.LayoutParams(-1, -2))
        root.addView(layoutsContainer, LinearLayout.LayoutParams(-1, -2))

        fun refreshDialogContent() {
            if (!isAdded) return
            val c = context ?: return

            // 1. 词典下载 / 删除卡片
            dictContainer.removeAllViews()
            val dictCode = lang.dictCode
            val pack = dictCode?.let { LanguagePacks.PACKS[it] }
            if (dictCode != null && pack != null) {
                val st = LanguagePacks.stateOf(dictCode)
                val installed = LanguagePacks.installed(c, dictCode)
                val infoText = when (st) {
                    is LanguagePacks.State.Downloading -> {
                        val pct = if (st.total > 0) (st.done * 100L / st.total).toInt().coerceIn(0, 100) else 0
                        "正在下载词典 $pct%（${LanguagePacks.formatSize(st.done)} / ${LanguagePacks.formatSize(st.total)}）"
                    }
                    is LanguagePacks.State.Failed -> "下载失败：${st.message}"
                    else -> if (installed) {
                        val sz = LanguagePacks.installedSize(c, dictCode)
                        "已下载联想词典（${LanguagePacks.formatSize(sz)}），忽略变音补全与学词合并已就绪"
                    } else {
                        "按需下载联想词典（约 ${LanguagePacks.formatSize(pack.size)}）；不下载也能正常打字"
                    }
                }
                val btnText = when {
                    st is LanguagePacks.State.Downloading -> "取消"
                    installed -> "删除词典"
                    else -> "下载词典"
                }
                val progress = (st as? LanguagePacks.State.Downloading)?.let {
                    if (it.total > 0) (it.done * 100L / it.total).toInt().coerceIn(0, 100) else 0
                }
                val card = cardRow(
                    title = "语言词典",
                    subtitle = "$infoText\n${LanguagePacks.SOURCE_NOTICE}",
                    badgeText = if (installed && st is LanguagePacks.State.Idle) "已下载" else null,
                    actionText = btnText,
                    actionPrimary = !installed && st !is LanguagePacks.State.Downloading,
                    progress = progress,
                    onAction = {
                        when {
                            st is LanguagePacks.State.Downloading -> LanguagePacks.cancel(dictCode)
                            installed -> LanguagePacks.delete(c, dictCode)
                            else -> LanguagePacks.download(c, dictCode)
                        }
                    },
                    onCardClick = null
                )
                dictContainer.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12f) })
            }

            // 2. 布局列表（每项带自绘小键盘预览）
            layoutsContainer.removeAllViews()
            layoutsContainer.addView(TextView(c).apply {
                text = "选择键盘布局（可同时添加多个）"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(p.muted)
                setPadding(dp(2f), 0, dp(2f), dp(8f))
            })

            for (spec in lang.layouts) {
                val added = spec.uniqueName in enabledSet
                val box = LinearLayout(c).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                    val shape = if (added) {
                        boxDrawable(16f, p.cardBg, p.brand, 1.8f)
                    } else {
                        boxDrawable(16f, p.cardBg, p.borderStrong, 1f)
                    }
                    background = rippleDrawable(shape, 16f)
                    setOnClickListener {
                        setImeEnabled(spec.uniqueName, !added)
                    }
                }
                val topRow = LinearLayout(c).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topRow.addView(TextView(c).apply {
                    text = spec.layoutZhName
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = Typeface.create(Typeface.DEFAULT, if (added) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(p.text)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                topRow.addView(pillButton(
                    text = if (added) "已添加" else "添加",
                    primary = !added
                ) {
                    setImeEnabled(spec.uniqueName, !added)
                })
                box.addView(topRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8f) })
                box.addView(
                    MiniKeyboardPreviewView(c, spec),
                    LinearLayout.LayoutParams(-1, dp(if (spec.rows.size >= 4) 114f else 94f))
                )
                layoutsContainer.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10f) })
            }
        }

        refreshDialogContent()
        activeDialogRefresher = ::refreshDialogContent

        val scroll = ScrollView(ctx).apply {
            addView(root, ViewGroup.LayoutParams(-1, -2))
        }
        activeDialog = AlertDialog.Builder(ctx)
            .setTitle(lang.zhName)
            .setView(scroll)
            .setPositiveButton("完成", null)
            .setOnDismissListener {
                activeDialogRefresher = null
                activeDialog = null
            }
            .create()
            .showWarm()
    }

    // ---------------------------------------------------------------- UI 控件辅助

    private fun boxDrawable(radiusDp: Float, fill: Int, stroke: Int = Color.TRANSPARENT, strokeDp: Float = 0f) =
        GradientDrawable().apply {
            cornerRadius = dpf(radiusDp)
            setColor(fill)
            if (strokeDp > 0f && stroke != Color.TRANSPARENT) {
                setStroke(maxOf(1, dp(strokeDp)), stroke)
            }
        }

    private fun rippleDrawable(shape: GradientDrawable, radiusDp: Float) =
        RippleDrawable(ColorStateList.valueOf(palette.brandSoft), shape, boxDrawable(radiusDp, Color.WHITE))

    private fun sectionHeader(title: String): TextView = TextView(requireContext()).apply {
        text = title
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setTextColor(palette.muted)
        setPadding(dp(6f), dp(10f), dp(6f), dp(6f))
    }

    private fun cardMarginParams() = LinearLayout.LayoutParams(-1, -2).apply {
        bottomMargin = dp(8f)
    }

    private fun pillButton(text: String, primary: Boolean, onClick: () -> Unit): TextView {
        val p = palette
        return TextView(requireContext()).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setTextColor(if (primary) p.onBrand else p.brandInk)
            setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
            background = WarmPaperUi.pillRipple(
                context,
                fillColor = if (primary) p.brand else p.brandSoft
            )
            setOnClickListener { onClick() }
        }
    }

    private fun cardRow(
        title: String,
        subtitle: String,
        badgeText: String?,
        actionText: String?,
        actionPrimary: Boolean,
        progress: Int? = null,
        onAction: (() -> Unit)?,
        onCardClick: (() -> Unit)?
    ): View {
        val ctx = requireContext()
        val p = palette
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(14f), dp(12f))
            val shape = boxDrawable(16f, p.cardBg)
            background = if (onCardClick != null) rippleDrawable(shape, 16f) else shape
            if (onCardClick != null) setOnClickListener { onCardClick() }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val titleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(p.text)
        })
        if (!badgeText.isNullOrEmpty()) {
            titleRow.addView(TextView(ctx).apply {
                text = badgeText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(p.brandInk)
                setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
                background = WarmPaperUi.pillDrawable(ctx, p.brandSoft)
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8f) })
        }
        textCol.addView(titleRow)
        if (subtitle.isNotEmpty()) {
            textCol.addView(TextView(ctx).apply {
                text = subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(p.muted)
                setLineSpacing(dpf(1.5f), 1.12f)
                setPadding(0, dp(3f), 0, 0)
            })
        }
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10f) })
        if (actionText != null && onAction != null) {
            row.addView(pillButton(actionText, actionPrimary, onAction))
        }
        outer.addView(row, LinearLayout.LayoutParams(-1, -2))

        if (progress != null) {
            outer.addView(ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                this.progress = progress
                progressTintList = ColorStateList.valueOf(p.brand)
                progressBackgroundTintList = ColorStateList.valueOf(p.borderStrong)
            }, LinearLayout.LayoutParams(-1, dp(4f)).apply { topMargin = dp(8f) })
        }
        return outer
    }

    /** 轻量自绘小键盘预览：在语言详情弹窗里直观画出每个布局的字母行与底栏 */
    private class MiniKeyboardPreviewView(
        context: Context,
        private val spec: KeyboardLayoutSpec
    ) : View(context) {
        private val p = WarmPaperUi.palette(context)
        private val dp1 = WarmPaperUi.dpf(context, 1f)
        private val boardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.canvas }
        private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.surface }
        private val altKeyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.divider }
        private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.brand }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp1 * 0.8f
            color = p.borderStrong
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = p.text
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val pad = dp1 * 4f
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, dp1 * 10f, dp1 * 10f, boardPaint)

            val rows = spec.previewRows
            val totalRows = if (spec.compactGlide) rows.size else rows.size + 1
            val gapX = dp1 * 2.5f
            val gapY = dp1 * 3f
            val innerW = w - pad * 2f
            val innerH = h - pad * 2f
            val rowH = (innerH - gapY * (totalRows - 1)) / totalRows
            val keyR = dp1 * 4f
            textPaint.textSize = (rowH * 0.56f).coerceIn(dp1 * 8f, dp1 * 13f)
            val textOffset = -(textPaint.descent() + textPaint.ascent()) / 2f

            fun drawKey(x: Float, y: Float, kw: Float, kh: Float, label: String, paint: Paint, textColor: Int = p.text) {
                rect.set(x, y, x + kw, y + kh)
                canvas.drawRoundRect(rect, keyR, keyR, paint)
                if (paint === keyPaint) canvas.drawRoundRect(rect, keyR, keyR, strokePaint)
                if (label.isNotEmpty()) {
                    textPaint.color = textColor
                    canvas.drawText(label, x + kw / 2f, y + kh / 2f + textOffset, textPaint)
                }
            }

            if (spec.compactGlide) {
                // 5×6 滑行专用布局（ClearFlow / KASROZ）
                val sideW = innerW * 0.13f
                val sideGap = gapX * 2f
                val cellGap = dp1
                val cellW = (innerW - sideW * 2f - sideGap * 2f - cellGap * 5f) / 6f
                val cellH = (innerH - cellGap * (totalRows - 1)) / totalRows
                val rightX = w - pad - sideW
                fun side(x: Float, r: Int, span: Int, label: String, paint: Paint = altKeyPaint, color: Int = p.textSecondary) =
                    drawKey(x, pad + r * (cellH + cellGap), sideW, span * (cellH + cellGap) - gapY, label, paint, color)
                side(pad, 0, 1, "⇧"); side(pad, 1, 1, "🌐"); side(pad, 2, 2, "⎵"); side(pad, 4, 1, "123")
                side(rightX, 0, 2, "⌫"); side(rightX, 2, 2, "⎵"); side(rightX, 4, 1, "↵", accentPaint, p.onBrand)
                for (r in rows.indices) {
                    // 首行和末行只有 4 个字母，两头是标点
                    val cells = if (rows[r].size >= 6) rows[r]
                    else listOf(if (r == 0) "!" else ",") + rows[r] + listOf(if (r == 0) "?" else ".")
                    cells.forEachIndexed { i, ch ->
                        drawKey(pad + sideW + sideGap + i * (cellW + cellGap), pad + r * (cellH + cellGap), cellW, cellH, ch, keyPaint)
                    }
                }
                return
            }

            val maxCols = maxOf(10, rows.maxOf { it.size })
            val stdCellW = (innerW - gapX * (maxCols - 1)) / maxCols
            for (r in rows.indices) {
                val y = pad + r * (rowH + gapY)
                val letters = rows[r]
                val isLast = r == rows.lastIndex
                if (isLast) {
                    val sideW = innerW * (if (letters.size <= 7) 0.135f else 0.105f)
                    drawKey(pad, y, sideW, rowH, "⇧", altKeyPaint, p.textSecondary)
                    drawKey(w - pad - sideW, y, sideW, rowH, "⌫", altKeyPaint, p.textSecondary)
                    val avail = innerW - sideW * 2f - gapX * 2f
                    val kw = minOf(stdCellW, (avail - gapX * (letters.size - 1)) / letters.size)
                    val used = letters.size * kw + (letters.size - 1) * gapX
                    var cx = pad + sideW + gapX + (avail - used) / 2f
                    for (ch in letters) {
                        drawKey(cx, y, kw, rowH, ch, keyPaint)
                        cx += kw + gapX
                    }
                } else {
                    val kw = if (letters.size > 10) (innerW - gapX * (letters.size - 1)) / letters.size else stdCellW
                    val used = letters.size * kw + (letters.size - 1) * gapX
                    var cx = pad + (innerW - used) / 2f
                    for (ch in letters) {
                        drawKey(cx, y, kw, rowH, ch, keyPaint)
                        cx += kw + gapX
                    }
                }
            }

            // 底栏预览（?123 · 空格 · 回车）
            val by = pad + rows.size * (rowH + gapY)
            val sw1 = innerW * 0.16f
            val sw2 = innerW * 0.16f
            val spaceW = innerW - sw1 - sw2 - gapX * 2f
            drawKey(pad, by, sw1, rowH, "?123", altKeyPaint, p.textSecondary)
            drawKey(pad + sw1 + gapX, by, spaceW, rowH, spec.spaceLabel, keyPaint, p.muted)
            drawKey(w - pad - sw2, by, sw2, rowH, "↵", accentPaint, p.onBrand)
        }
    }
}
