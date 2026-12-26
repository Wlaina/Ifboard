/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 首次引导里可以跳过的几步 —— 打字习惯、词库与模型、小偏好、同步、试打。
 */
package org.fcitx.fcitx5.android.ui.setup

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.StatFs
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.SubtypeManager
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.InputFeedbacks.InputFeedbackMode
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.status.QuickActionLayout
import org.fcitx.fcitx5.android.input.bar.ToolbarEndButton
import org.fcitx.fcitx5.android.input.keyboard.DeviceType
import org.fcitx.fcitx5.android.input.keyboard.KeyboardCatalog
import org.fcitx.fcitx5.android.ifboard.predict.NextWords
import org.fcitx.fcitx5.android.input.keyboard.SpaceLongPressBehavior
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingEngine
import org.fcitx.fcitx5.android.input.candidates.horizontal.CandidatePullAction
import org.fcitx.fcitx5.android.ifboard.GrammarModel
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.RimeSchemas
import org.fcitx.fcitx5.android.ifboard.UpdateUi
import org.fcitx.fcitx5.android.ifboard.WanxiangDict
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ifboard.voice.OfflineVoiceModel
import org.fcitx.fcitx5.android.ifboard.voice.VoiceModel
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.serializable

class SetupGuideFragment : Fragment() {

    private val page: SetupPage by lazy { requireArguments().serializable(SetupFragment.PAGE)!! }

    private fun dp(v: Float) = WarmPaperUi.dp(requireContext(), v)
    private val palette get() = WarmPaperUi.palette(requireContext())

    private lateinit var ui: GuideUi

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        ui = GuideUi(requireContext())
        val column = GuideColumn(requireContext())
        when (page) {
            SetupPage.Typing -> buildTyping(column)
            SetupPage.Extras -> buildExtras(column)
            SetupPage.Habits -> buildHabits(column)
            SetupPage.Sync -> buildSync(column)
            else -> buildTry(column)
        }
        // 上下留出「跳过」和「上一步 / 下一步」按钮的位置，内容滚动时也不会压到按钮
        return FrameLayout(requireContext()).apply {
            setPadding(0, dp(52f), 0, dp(52f))
            addView(ScrollView(context).apply {
                isFillViewport = true
                addView(column, ViewGroup.LayoutParams(-1, -2))
            }, ViewGroup.LayoutParams(-1, -1))
        }
    }

    private fun LinearLayout.heading(title: String, note: String) = ui.heading(this, title, note)

    private fun LinearLayout.card(title: String, note: String, onClick: (() -> Unit)? = null) =
        ui.card(this, title, note, onClick)

    /** 看完返回还是引导这一页 */
    private fun openSettings(route: SettingsRoute) = startActivity(
        AppUtil.mainIntent(requireContext(), route).setClass(requireContext(), GuideSettingsActivity::class.java)
    )

    private fun GuideUi.Card.select(on: Boolean) = ui.select(this, on)

    // ---------------------------------------------------------------- 打字方式

    private var typingFcitx: FcitxConnection? = null
    private var typingRefreshImes: (() -> Unit)? = null
    private var typingRefreshSchemas: (() -> Unit)? = null
    private var typingLeft = false

    private fun buildTyping(column: LinearLayout) = with(column) {
        heading("你平时怎么打字？", "可以同时选多种，以后随时在「输入方案与语言」里更换。不确定就保持默认。")
        val app = requireContext().applicationContext
        val allSchemas = RimeSchemas.list(app)
        val doublePinyinList = allSchemas.filter { it.id.startsWith("double_pinyin") }
        val doublePinyinIds = doublePinyinList.map { it.id }.toSet()

        // 初始选中状态（支持多选）
        val initialEnabled = RimeSchemas.enabled(app)
        val selectedSchemas = LinkedHashSet<String>()
        // 刚装好还没选过：只高亮全拼，等用户自己挑。升级上来的用户照实显示，不动已启用的方案
        val fresh = (initialEnabled == DefaultSchemas || initialEnabled == DefaultSchemas.take(1)) && runCatching {
            val info = app.packageManager.getPackageInfo(app.packageName, 0)
            info.firstInstallTime == info.lastUpdateTime
        }.getOrDefault(false)
        if (fresh) selectedSchemas.add(DefaultSchemas.first()) else selectedSchemas.addAll(initialEnabled)

        /** 新装的用户主动选的排第一，键盘一打开就是它；老用户加的排在后面 */
        fun pick(id: String) {
            val rest = selectedSchemas.toList()
            if (fresh) selectedSchemas.clear()
            selectedSchemas.add(id)
            selectedSchemas.addAll(rest)
        }
        var activeDoubleId = selectedSchemas.firstOrNull { it in doublePinyinIds } ?: "double_pinyin_flypy"
        var doubleSubVisible = selectedSchemas.any { it in doublePinyinIds }

        ui.label(this, "中文（可多选）")

        lateinit var fullCard: GuideUi.Card
        lateinit var t9Card: GuideUi.Card
        lateinit var doubleCard: GuideUi.Card
        lateinit var otherCard: GuideUi.Card
        val doubleSubContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), 0, 0, dp(4f))
        }
        val doubleSubCards = LinkedHashMap<String, GuideUi.Card>()

        fun saveChineseSelection(): Boolean {
            if (selectedSchemas.isEmpty()) {
                Toast.makeText(app, "至少保留一种中文打字方式", Toast.LENGTH_SHORT).show()
                return false
            }
            if (!RimeSchemas.setEnabled(app, selectedSchemas.toList())) {
                Toast.makeText(app, "你已有自定义的方案配置，请在「输入方案与语言」里更换", Toast.LENGTH_LONG).show()
                return false
            }
            pendingDeploy = true
            return true
        }

        fun renderChinese() {
            fullCard.select("rime_ice" in selectedSchemas)
            t9Card.select("t9" in selectedSchemas)
            val chosenDoubles = doublePinyinList.filter { it.id in selectedSchemas }
            val hasDouble = chosenDoubles.isNotEmpty()
            doubleCard.select(hasDouble)
            doubleCard.note.text = if (hasDouble) {
                "已选：${chosenDoubles.joinToString("、") { it.name }} · 点下面可切换方案"
            } else {
                "声母韵母各一键，默认小鹤双拼（支持滑行）"
            }
            doubleSubContainer.visibility = if (doubleSubVisible) View.VISIBLE else View.GONE
            doubleSubCards.forEach { (id, c) -> c.select(id in selectedSchemas) }
            val others = selectedSchemas.filter { it != "rime_ice" && it != "t9" && it !in doublePinyinIds }
            otherCard.select(others.isNotEmpty())
            otherCard.note.text = if (others.isEmpty()) "注音、仓颉、五笔、笔画、粤拼等，点按挑选" else {
                val names = RimeSchemas.list(app).associate { it.id to it.name }
                "已选：${others.joinToString("、") { names[it] ?: it }} · 点按更换"
            }
        }

        fullCard = card("全拼（26 键）", "逐个打出完整拼音，例如 nihao → 你好") {
            val wasOn = "rime_ice" in selectedSchemas
            if (wasOn) selectedSchemas.remove("rime_ice") else pick("rime_ice")
            if (!saveChineseSelection()) {
                if (wasOn) selectedSchemas.add("rime_ice") else selectedSchemas.remove("rime_ice")
            }
            renderChinese()
        }

        t9Card = card("九键（九宫格）", "3×3 大键，单手拇指打字最顺手，与全拼共用词库") {
            val wasOn = "t9" in selectedSchemas
            if (wasOn) selectedSchemas.remove("t9") else pick("t9")
            if (!saveChineseSelection()) {
                if (wasOn) selectedSchemas.add("t9") else selectedSchemas.remove("t9")
            }
            renderChinese()
        }

        doubleCard = card("双拼", "") {
            val hasDouble = selectedSchemas.any { it in doublePinyinIds }
            if (hasDouble) {
                // 若当前仅有双拼且想关闭会被阻止，改为展开/收起子列表
                if (selectedSchemas.all { it in doublePinyinIds }) {
                    doubleSubVisible = !doubleSubVisible
                    renderChinese()
                    return@card
                }
                val backup = selectedSchemas.filter { it in doublePinyinIds }
                selectedSchemas.removeAll(doublePinyinIds)
                if (saveChineseSelection()) {
                    doubleSubVisible = false
                } else {
                    selectedSchemas.addAll(backup)
                }
            } else {
                pick(activeDoubleId)
                doubleSubVisible = true
                if (!saveChineseSelection()) {
                    selectedSchemas.remove(activeDoubleId)
                }
            }
            renderChinese()
        }

        addView(doubleSubContainer, LinearLayout.LayoutParams(-1, -2))
        for (s in doublePinyinList) {
            val note = if (s.id == "double_pinyin_flypy") "默认推荐，支持滑行输入" else s.note
            doubleSubCards[s.id] = ui.card(doubleSubContainer, s.name, note) {
                val backup = selectedSchemas.toList()
                // 每种双拼各自开关；刚装好的用户多半是在挑一种，换成新点的这种
                if (s.id in selectedSchemas) {
                    if (selectedSchemas.size > 1) selectedSchemas.remove(s.id)
                } else {
                    if (fresh) selectedSchemas.removeAll(doublePinyinIds)
                    pick(s.id)
                    activeDoubleId = s.id
                }
                if (!saveChineseSelection()) {
                    selectedSchemas.clear()
                    selectedSchemas.addAll(backup)
                }
                renderChinese()
            }
        }
        otherCard = card("不用拼音，或用别的方案", "") {
            openSettings(SettingsRoute.Schemas)
        }
        renderChinese()
        // 在方案页里增减过，回来要照实显示；不然再点这一页的卡片会把刚加的覆盖掉
        typingRefreshSchemas = {
            val now = RimeSchemas.enabled(app)
            if (now.isNotEmpty() && now != selectedSchemas.toList()) {
                selectedSchemas.clear()
                selectedSchemas.addAll(now)
                renderChinese()
            }
        }
        // 一个都没点就下一步的，也按页面上高亮的那样启用
        if (fresh && initialEnabled != selectedSchemas.toList()) confirmShown = {
            if (RimeSchemas.enabled(app) == initialEnabled && RimeSchemas.setEnabled(app, selectedSchemas.toList())) pendingDeploy = true
        }

        // 英文与更多语言
        buildLanguages(this)
    }

    /** 英文布局选择与「更多语言和键盘」入口 */
    private fun buildLanguages(column: LinearLayout) {
        val ctx = requireContext()
        val fcitx = FcitxDaemon.connect(CONNECTION).also { typingFcitx = it }

        ui.label(column, "英文键盘")
        var enabledImeNames: List<String> = listOf("rime", "keyboard-us")
        lateinit var enCard: GuideUi.Card
        lateinit var moreCard: GuideUi.Card

        val englishChoices = listOf(
            "keyboard-us" to "QWERTY（默认美式）",
            "keyboard-us-dvorak" to "德沃夏克 (Dvorak)",
            "keyboard-us-colemak" to "Colemak",
            "keyboard-us-colemak_dh" to "Colemak-DH",
            "keyboard-us-workman" to "Workman",
            "keyboard-us-clearflow" to "ClearFlow（滑行专用）",
            "keyboard-us-kasroz" to "KASROZ（滑行专用）",
            "keyboard-gb" to "英式英语 (QWERTY)"
        )

        fun renderImes() {
            val enabledEn = enabledImeNames.filter { KeyboardCatalog.isEnglish(it) }
            enCard.select(enabledEn.isNotEmpty())
            enCard.note.text = if (enabledEn.isEmpty()) {
                "当前未启用英文键盘 · 点按选择布局"
            } else {
                val names = enabledEn.joinToString("、") {
                    KeyboardCatalog.findLayout(it)?.layoutZhName ?: it
                }
                "已选：$names · 点按更换或添加更多英文布局"
            }
            val others = enabledImeNames.filter { it != "rime" && !KeyboardCatalog.isEnglish(it) }
            moreCard.select(others.isNotEmpty())
            moreCard.note.text = if (others.isEmpty()) {
                "按需添加匈牙利语、德语、法语、俄语、日语、韩语等键盘与词典，或管理码表输入法"
            } else {
                val names = others.joinToString("、") { KeyboardCatalog.displayNameOf(it, it) }
                "已添加：$names · 点按继续添加或下载词典"
            }
        }

        fun syncFromFcitx() {
            viewLifecycleOwner.lifecycleScope.launch {
                val list = fcitx.runOnReady { enabledIme().map { it.uniqueName } }
                if (!isAdded) return@launch
                enabledImeNames = list
                renderImes()
            }
        }
        typingRefreshImes = ::syncFromFcitx

        enCard = column.card("英文", "默认 QWERTY，点按可更换或添加多个布局") {
            val labels = englishChoices.map { it.second }.toTypedArray()
            val checked = BooleanArray(englishChoices.size) { i -> englishChoices[i].first in enabledImeNames }
            AlertDialog.Builder(ctx)
                .setTitle("选择英文键盘布局（可多选）")
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    checked[which] = isChecked
                }
                .setPositiveButton("确定") { _, _ ->
                    val chosen = englishChoices.indices.filter { checked[it] }.map { englishChoices[it].first }
                    viewLifecycleOwnerLiveData.value?.lifecycleScope?.launch {
                        val updated = fcitx.runOnReady {
                            val now = enabledIme().map { it.uniqueName }
                            val offered = englishChoices.mapTo(HashSet()) { it.first }
                            val next = (now.filter { it !in offered || it in chosen } + chosen)
                                .distinct().ifEmpty { listOf("rime") }
                            if (next != now) {
                                setEnabledIme(next.toTypedArray())
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                    SubtypeManager.syncWith(enabledIme())
                                }
                            }
                            enabledIme().map { it.uniqueName }
                        }
                        if (!isAdded) return@launch
                        enabledImeNames = updated
                        renderImes()
                    }
                }
                .setNegativeButton("取消", null)
                .create()
                .showWarm()
        }

        ui.label(column, "更多语言")
        moreCard = column.card("更多语言和键盘", "") {
            openSettings(SettingsRoute.KeyboardStore)
        }

        syncFromFcitx()
    }

    override fun onDestroyView() {
        typingRefreshImes = null
        typingRefreshSchemas = null
        confirmShown = null
        syncStatus = null
        syncCard = null
        toolbarCard = null
        habitRefresh.clear()
        if (page == SetupPage.Typing) {
            typingFcitx = null
            FcitxDaemon.disconnect(CONNECTION)
        }
        super.onDestroyView()
    }

    /** 离开这一页时才部署，来回点选不会反复编译词库 */
    override fun onPause() {
        super.onPause()
        typingLeft = true
        confirmShown?.invoke()
        confirmShown = null
        if (!pendingDeploy) return
        pendingDeploy = false
        FcitxApplication.getInstance().coroutineScope.launch {
            withContext(Dispatchers.IO) { IfboardSync.rimeDeploy() }
        }
    }

    private var pendingDeploy = false
    private var confirmShown: (() -> Unit)? = null

    // ---------------------------------------------------------------- 可选增强

    private fun buildExtras(column: LinearLayout) = with(column) {
        heading("选词库和模型", "不确定就保持默认，直接下一步。这些都可以以后再装。")
        val app = requireContext().applicationContext
        // 这一页已经问过语法模型，主界面不再弹窗问一遍
        PreferenceManager.getDefaultSharedPreferences(app).edit { putBoolean(GrammarModel.PREF_ASKED, true) }
        val roomy = runCatching {
            StatFs((app.getExternalFilesDir(null) ?: app.filesDir).path).availableBytes >= MODEL_MIN_FREE
        }.getOrDefault(true)

        fun useIce() {
            if (!WanxiangDict.busy && WanxiangDict.active(app)) WanxiangDict.disable(app, delete = false)
        }
        // Wi-Fi 下直接下载；用流量时先问一句
        fun getGrammar(first: () -> Unit = {}) {
            if (GrammarModel.installed(app) || GrammarModel.busy) return first()
            UpdateUi.confirmDownload(
                requireContext(), "下载语法模型", GRAMMAR_SIZE, alreadyConfirmedSize = true
            ) { first(); GrammarModel.start(app) }
        }

        val quick = ui.button(this, "一键推荐配置", primary = true) { getGrammar(::useIce) }
        val quickNote = ui.label(this, "雾凇词库 + 语法模型，要下载约 400 MB。打整句最省心的搭配。")

        ui.label(this, "第 1 步 · 词库（二选一）")
        val ice = card("雾凇词库 · 推荐", "自带，不用下载。日常聊天和网络用语都有。不确定就选它") { useIce() }
        val wanxiang = card("万象词库", "") {
            if (WanxiangDict.busy || WanxiangDict.active(app)) return@card
            if (WanxiangDict.downloaded(app)) WanxiangDict.enable(app)
            else UpdateUi.confirmDownload(
                requireContext(), "下载万象词库", WanxiangDict.SIZE, alreadyConfirmedSize = true
            ) { WanxiangDict.enable(app) }
        }
        val pairNote = ui.label(this, "配上语法模型效果更好，单独用万象时长句会差一点。")
        val pair = ui.button(this, "一起下载语法模型", primary = false) { getGrammar() }

        ui.label(this, "第 2 步 · 语法模型（可以不装）")
        val grammar = card(if (roomy) "语法模型 · 推荐" else "语法模型", "") { getGrammar() }
        ui.button(this, "看个例子", primary = false) {
            AlertDialog.Builder(requireContext())
                .setTitle("同一串拼音，装了有什么不同")
                .setMessage(GRAMMAR_EXAMPLES.joinToString("\n\n") { (py, off, on) -> "$py\n不装：$off\n装了：$on" } +
                    "\n\n这些都是实际打出来的第一个候选。")
                .setPositiveButton("知道了", null)
                .create()
                .showWarm()
        }

        ui.label(this, "第 3 步 · 离线语音（可以不装）")
        val voice = card("离线语音输入", "") {
            if (OfflineVoiceModel.installed(app) || OfflineVoiceModel.busy) return@card
            UpdateUi.confirmDownload(
                requireContext(), "下载离线语音", OfflineVoiceModel.SIZE, alreadyConfirmedSize = true
            ) { OfflineVoiceModel.start(app) }
        }
        ui.label(
            this, "以后再装：设置 →「词库与联想」和「语音输入」。下载时可以继续下一步。\n\n" +
                "手写和离线翻译也要另外下载，用到时再说：第一次打开手写会问你，语言包在设置 →「翻译」里。\n\n" +
                "从别的输入法换过来？以前的词库（搜狗 .scel、文本）也能在「词库与联想」里导入。"
        )

        /** 已经配好、正在下载或空间不够时，收起用不上的按钮 */
        fun renderLinks() {
            val on = WanxiangDict.active(app)
            val need = !GrammarModel.installed(app) && !GrammarModel.busy && roomy
            for (v in listOf(quick, quickNote)) v.isVisible = need
            for (v in listOf(pairNote, pair)) v.isVisible = on && need
        }
        fun renderDict(s: WanxiangDict.State) {
            val on = WanxiangDict.active(app)
            ice.select(!on)
            wanxiang.select(on)
            wanxiang.note.text = when {
                s is WanxiangDict.State.Downloading ->
                    "正在下载 ${s.done * 100 / WanxiangDict.SIZE}%，可以先继续下一步"
                s is WanxiangDict.State.Converting -> "正在切换，约一两分钟，可以先继续下一步"
                s is WanxiangDict.State.Failed -> "下载失败：${s.message}。点按重试"
                else -> "人名、地名更全，建议和语法模型一起用" +
                    if (WanxiangDict.downloaded(app)) "" else "。点按下载（约 26 MB）"
            }
            renderLinks()
        }
        fun renderVoice(s: VoiceModel.State) {
            voice.select(OfflineVoiceModel.installed(app))
            voice.note.text = when {
                s is VoiceModel.State.Downloading ->
                    "正在下载 ${OfflineVoiceModel.mb(s.done)} / ${OfflineVoiceModel.mb(s.total)}，可以先继续下一步"
                s is VoiceModel.State.Unpacking -> "正在解压…"
                OfflineVoiceModel.installed(app) -> "已就绪。想认得更准，再到设置 →「语音输入」里装「精准识别」"
                s is VoiceModel.State.Failed -> "下载失败：${s.message}。点按重试"
                else -> "没有网络也能说话打字，录音不离开手机，自动加标点。" +
                    "不装也能用语音按钮，只是要靠手机系统的识别，多数需要联网。" +
                    "点按下载（${OfflineVoiceModel.mb(OfflineVoiceModel.SIZE)}）"
            }
        }
        fun renderGrammar(s: GrammarModel.State) {
            grammar.select(GrammarModel.installed(app))
            grammar.note.text = when {
                s is GrammarModel.State.Checking -> "正在连接…"
                s is GrammarModel.State.Downloading ->
                    "正在下载 ${GrammarModel.mb(s.done)} / ${GrammarModel.mb(s.total)}，可以先继续下一步"
                s is GrammarModel.State.Verifying -> "正在校验…"
                GrammarModel.installed(app) -> "已就绪"
                s is GrammarModel.State.Failed -> "下载失败：${s.message}。点按重试"
                !roomy -> "约 400 MB。手机空间不多，可以以后再装"
                else -> "打整句时更会选词。我们测过，日常句子一次打对的比例从约六成升到约七成。" +
                    "只打单个词的话不用装。点按下载（约 400 MB）"
            }
            renderLinks()
        }
        renderDict(WanxiangDict.state.value)
        renderVoice(OfflineVoiceModel.state.value)
        renderGrammar(GrammarModel.state.value)
        // 跟着这次建出来的界面走：来回翻页会重建，旧界面的刷新要一起停掉
        val owner = viewLifecycleOwner
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { WanxiangDict.state.collect { renderDict(it) } }
                launch { OfflineVoiceModel.state.collect { renderVoice(it) } }
                launch { GrammarModel.state.collect { renderGrammar(it) } }
            }
        }
        Unit
    }

    // ---------------------------------------------------------------- 小偏好

    private fun buildHabits(column: LinearLayout) = with(column) {
        heading("一些小习惯", "默认就很好用，不改也行。改了立刻生效，以后在设置里都能再调。")
        val kb = AppPrefs.getInstance().keyboard
        habitRefresh.clear()
        fun switch(
            title: String, note: String, pref: ManagedPreference<Boolean>, to: LinearLayout = this,
            then: (Boolean) -> Unit = {}
        ) {
            val t = ui.toggle(to, title, note, pref.getValue()) { pref.setValue(it); then(it) }
            habitRefresh += { t.show(pref.getValue()) }
        }
        // 关掉就是完全不响，打开就不管系统里的触感和提示音开关
        fun feedback(title: String, note: String, pref: ManagedPreference<InputFeedbackMode>) {
            val t = ui.toggle(this, title, note, pref.getValue() != InputFeedbackMode.Disabled) {
                pref.setValue(if (it) InputFeedbackMode.Enabled else InputFeedbackMode.Disabled)
            }
            habitRefresh += { t.show(pref.getValue() != InputFeedbackMode.Disabled) }
        }
        ui.label(this, "外观")
        switch("键盘颜色跟随应用", "应用是深色键盘就深，是浅色就浅。想连色调也贴合，再到「主题与颜色」里开「精确取色」", ThemeManager.prefs.followHostAppearance)
        // 系统不支持的手机上开了也没变化，就不问了
        val blur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            requireContext().getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled == true
        if (blur) switch("液态玻璃效果", "键盘像磨砂玻璃，透出一点后面的颜色；关掉更省电", ThemeManager.prefs.glassEffect)
        switch("键盘顶部圆角", "上面两个角是圆的，像一块独立的面板；关掉就是直边", ThemeManager.prefs.panelCorners)
        ui.label(this, "按钮和开关的颜色、键盘主题，都在「主题与颜色」里换。")
        ui.label(this, "手感")
        feedback("按键振动", "按下按键时轻轻振一下", kb.hapticOnKeyPress)
        feedback("按键音", "按下按键时有声音", kb.soundOnKeyPress)
        ui.label(this, "打字")
        switch("滑行输入", "手指划过字母就能打字，适合英文和小鹤双拼", kb.glideTyping)
        switch("英文自动纠正", "按空格时改正拼错的单词", kb.englishAutoCorrect)
        val next = ui.toggle(this, "自动联想", "打完一个词，接着猜下一个词。全在手机上算，不联网", NextWords.enabled(requireContext())) {
            NextWords.setEnabled(requireContext(), it)
            if (it) NextWords.start(requireContext()) else NextWords.release()
        }
        habitRefresh += { context?.let { c -> next.show(NextWords.enabled(c)) } }
        ui.label(this, "键盘上显示什么")
        toolbarCard = card("菜单栏和磁贴", "") {
            openSettings(SettingsRoute.QuickActions)
        }
        renderToolbarCard()
        val history = AppPrefs.getInstance().clipboard.clipboardListening
        val shots = org.fcitx.fcitx5.android.input.clipboard.Screenshots
        // 不记剪贴板时，截图也没有地方放
        var shotsCard: GuideUi.Toggle? = null
        fun renderShots() {
            shotsCard?.root?.visibility = if (history.getValue()) View.VISIBLE else View.GONE
            // 没给照片权限就回来的，开关要跟着变回去
            val ctx = context ?: return
            shotsCard?.show(shots.wanted(ctx) && !shots.needsPermission(ctx))
        }
        switch("剪贴板历史", "记住复制过的文字，只存在这台手机上", history) { renderShots() }
        shotsCard = ui.toggle(this, "截图也放进剪贴板", "截完图，在键盘上点一下就能发。需要允许读取照片${shots.pickAll}",
            shots.wanted(requireContext()) && !shots.needsPermission(requireContext())) {
            shots.setWanted(requireContext(), it)
            if (it) org.fcitx.fcitx5.android.ui.main.PhotoPermissionActivity.ask(requireActivity())
        }
        habitRefresh += ::renderShots
        renderShots()
        val more = ui.fold(this, "更多小习惯", "按键气泡、地球键、按住空格说话、边框流光等")
        switch("按键气泡", "按下时在手指上方放大显示字母", kb.popupOnKeyPress, more)
        switch("成对符号自动补全", "打「（」自动补上「）」，光标停在中间，引号、书名号也一样", kb.autoPairSymbols, more)
        switch("英文句首大写", "句子开头自动切到大写", kb.englishAutoCapitalize, more)
        switch("双击空格输入句号", "只在英文键盘里有效", kb.englishDoubleSpacePeriod, more)
        switch("符号和数字分成两个键", "「?123」变成「符」和「123」，各去各的键盘", kb.splitSymbolKey, more)
        switch("地球键", "点一下切换中英文。常用的不止两种时，可以在「输入方案与语言」里改成只在最近两种之间切", kb.showLangSwitchKey, more)
        val endVoice = ui.toggle(
            more, "语音按钮", "菜单栏最右边放麦克风，点一下开始听，也可以按住说、松手停；关掉就换成「收起键盘」",
            kb.toolbarEndButton.getValue() == ToolbarEndButton.Voice
        ) { kb.toolbarEndButton.setValue(if (it) ToolbarEndButton.Voice else ToolbarEndButton.HideKeyboard) }
        habitRefresh += { endVoice.show(kb.toolbarEndButton.getValue() == ToolbarEndButton.Voice) }
        val holdSpace = ui.toggle(
            more, "按住空格说话", "按住开始听，松开就上屏，往上滑再松开是取消；关掉时按住空格是移动光标",
            kb.spaceKeyLongPressBehavior.getValue() == SpaceLongPressBehavior.Voice
        ) { kb.spaceKeyLongPressBehavior.setValue(if (it) SpaceLongPressBehavior.Voice else SpaceLongPressBehavior.MoveCursor) }
        habitRefresh += { holdSpace.show(kb.spaceKeyLongPressBehavior.getValue() == SpaceLongPressBehavior.Voice) }
        if (!DeviceType.isTablet) switch("横屏自动悬浮", "玩游戏、发弹幕时，键盘变成小窗口，少挡画面", kb.landscapeFloating, more)
        switch("边框流光", "键盘弹出时，边缘走一圈淡淡的光。想一直亮着、换个颜色，到「主题与颜色」里选", ThemeManager.prefs.borderBeam, more)
    }

    // ---------------------------------------------------------------- 同步

    private fun buildSync(column: LinearLayout) = with(column) {
        heading("要和其他设备互通吗？", "手机、电脑和平板之间可以共用剪贴板、截图、词库和文件。只用一台设备就直接下一步。")
        val open = { startActivity(Intent(requireContext(), SyncSetupActivity::class.java)) }
        syncCard = card("开始设置同步", "一步步带你完成，大约 5 分钟", open)
        syncStatus = ui.label(this, "")
        Unit
    }

    private var toolbarCard: GuideUi.Card? = null

    /** 小习惯页的开关在别处也能改（设置、权限弹窗），回到这页时照着存的值重新显示 */
    private val habitRefresh = mutableListOf<() -> Unit>()

    private fun renderToolbarCard() {
        val names = QuickActionLayout.toolbarNames(requireContext())
        toolbarCard?.note?.text = "键盘顶上那排按钮，和左上角四格图标里的磁贴。现在顶上放着：" +
            names.joinToString("、").ifEmpty { "什么都没放" } + "。点按调整"
    }

    private var syncStatus: TextView? = null
    private var syncCard: GuideUi.Card? = null

    override fun onResume() {
        super.onResume()
        if (page == SetupPage.Typing) {
            typingRefreshImes?.invoke()
            // 第一次露面时高亮的是推荐的默认值，还没存，不能拿存着的盖掉
            if (typingLeft) typingRefreshSchemas?.invoke()
        }
        renderToolbarCard()
        habitRefresh.forEach { it() }
        val ctx = context ?: return
        syncStatus?.text = when {
            IfboardSync.configured(ctx) || ClipSync.isPaired() -> {
                val main = org.fcitx.fcitx5.android.ifboard.SyncPlan.method()
                val backup = org.fcitx.fcitx5.android.ifboard.SyncPlan.backup()
                if (main == org.fcitx.fcitx5.android.ifboard.SyncPlan.Method.Lan && backup == null) "已经设置好，在同一个 Wi-Fi 里互通。"
                else "已经设置好，主同步是 ${main.label}" + (if (backup != null) "，备用是 ${backup.label}。" else "。")
            }
            else -> "以后也可以在「同步与传输」里设置。"
        }
        if (IfboardSync.configured(ctx) || ClipSync.isPaired()) syncCard?.run {
            title.text = "修改同步设置"
            note.text = "更换同步方式，或再加一台设备"
        }
    }

    // ---------------------------------------------------------------- 试打

    private fun buildTry(column: LinearLayout) = with(column) {
        heading("试打一下", "点下面的框，键盘就会出来。刚选好的方案第一次使用要准备一小会儿。")
        addView(EditText(context).apply {
            hint = "在这里随便打点什么"
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
            setTextColor(palette.text)
            setHintTextColor(palette.muted)
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            background = GradientDrawable().apply {
                cornerRadius = WarmPaperUi.dpf(context, 20f)
                setColor(palette.surface)
                setStroke(dp(1f), palette.borderStrong)
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16f) })
        val kb = AppPrefs.getInstance().keyboard
        val tablet = DeviceType.isTablet
        val holdSpace = kb.spaceKeyLongPressBehavior.getValue() == SpaceLongPressBehavior.MoveCursor
        // 两根手指移光标只有平板上有
        val twoFingers = tablet && kb.tabletCursorPad.getValue()
        when {
            holdSpace -> card(if (twoFingers) "按住空格滑动，或用两根手指滑动" else "按住空格滑动", "上下左右移动光标")
            twoFingers -> card("用两根手指在键盘上滑动", "上下左右移动光标")
            kb.spaceSwipeMoveCursor.getValue() -> card("在空格上左右滑", "左右移动光标")
        }
        card("从删除键向左滑 / 向上滑", "选中删除 / 清空输入框")
        card("按住字母键向下滑", "输入数字和符号。想改成复制、粘贴等，在「滑行与手势 → 按键上滑 / 下滑」里打开")
        // 只说现在真的能用的
        val candidateGestures = listOfNotNull(
            ("左右拖" to "看后面的词").takeIf { kb.candidateBarScroll.getValue() },
            when (kb.candidatePull.getValue()) {
                CandidatePullAction.Expand -> "往下滑" to "展开全部候选词"
                CandidatePullAction.HideKeyboard -> "往下滑" to "收起键盘"
                CandidatePullAction.Off -> null
            }
        )
        if (candidateGestures.isNotEmpty()) card(
            "在候选词那一行" + candidateGestures.joinToString("、") { it.first },
            candidateGestures.joinToString(" / ") { it.second }
        )
        card(
            "点左上角的四格图标",
            (if (HandwritingEngine.supported) "手写、" else "") + "键盘大小、单手模式、悬浮键盘、传文件等都在里面"
        )
        if ((if (tablet) kb.tabletSplitGesture else kb.landscapeSplitGesture).getValue()) card(
            if (tablet) "两根手指在键盘上往两边拉" else "手机横过来，两根手指往两边拉",
            "键盘分成左右两半，拇指更好够；往中间捏就合拢"
        )
        Unit
    }

    companion object {
        private const val CONNECTION = "SetupGuide"
        private const val GRAMMAR_SIZE = 400L * 1024 * 1024
        /** 剩余空间低于这个数就不推荐装语法模型 */
        private const val MODEL_MIN_FREE = 1024L * 1024 * 1024
        /** 拼音、不装模型的首选、装了模型的首选：取自雾凇词库的实测结果，不要自己编 */
        private val GRAMMAR_EXAMPLES = listOf(
            Triple("shang zhou mo wo pa shan qu le", "上周末我怕山区了", "上周末我爬山去了"),
            Triple("wo shou le san gong jin", "我收了三公斤", "我瘦了三公斤"),
            Triple("shao wei liang kuai dian er", "稍微两快点儿", "稍微凉快点儿")
        )
        private val DefaultSchemas = listOf("rime_ice", "double_pinyin_flypy")
    }
}
