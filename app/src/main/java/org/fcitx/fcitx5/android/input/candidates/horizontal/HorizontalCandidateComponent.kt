/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.horizontal

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.view.MotionEvent
import android.view.View
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.FormattedText
import org.fcitx.fcitx5.android.input.LocalLayout
import org.fcitx.fcitx5.android.input.keyboard.CandidateSlider
import org.fcitx.fcitx5.android.input.keyboard.TextKeyboard
import org.fcitx.fcitx5.android.input.keyboard.TypoCorrector
import org.fcitx.fcitx5.android.input.keyboard.GlideAlternates
import org.fcitx.fcitx5.android.input.keyboard.GlideTyping
import org.fcitx.fcitx5.android.input.keyboard.GboardSpell
import org.fcitx.fcitx5.android.input.keyboard.KeyboardCatalog
import org.fcitx.fcitx5.android.ifboard.WordLearner
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.bar.ExpandButtonStateMachine.BooleanKey.ExpandedCandidatesEmpty
import org.fcitx.fcitx5.android.input.bar.ExpandButtonStateMachine.TransitionEvent.ExpandedCandidatesUpdated
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.candidates.CandidateViewHolder
import org.fcitx.fcitx5.android.input.candidates.expanded.decoration.FlexboxVerticalDecoration
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode.AlwaysFillWidth
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode.AutoFillWidth
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode.NeverFillWidth
import org.fcitx.fcitx5.android.input.dependency.UniqueViewComponent
import org.fcitx.fcitx5.android.input.dependency.context
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputView
import org.fcitx.fcitx5.android.input.dependency.theme
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import kotlin.math.max

class HorizontalCandidateComponent :
    UniqueViewComponent<HorizontalCandidateComponent, RecyclerView>(), InputBroadcastReceiver {

    private val context by manager.context()
    private val fcitx by manager.fcitx()
    private val theme by manager.theme()
    private val inputView by manager.inputView()
    private val bar: KawaiiBarComponent by manager.must()

    private val fillStyle by AppPrefs.getInstance().keyboard.horizontalCandidateStyle
    private val maxSpanCountPref
        get() = AppPrefs.getInstance().keyboard.run {
            if (context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT ||
                floatingNow
            ) {
                expandedCandidateGridSpanCount
            } else {
                expandedCandidateGridSpanCountLandscape
            }
        }

    // Since expanded candidate window is created once the expand button was clicked,
    // we need to replay the last offset
    private val _expandedCandidateOffset = MutableSharedFlow<Int>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    val expandedCandidateOffset = _expandedCandidateOffset.asSharedFlow()

    private fun refreshExpanded(childCount: Int) {
        _expandedCandidateOffset.tryEmit(childCount)
        bar.expandButtonStateMachine.push(
            ExpandedCandidatesUpdated,
            ExpandedCandidatesEmpty to (adapter.total == childCount)
        )
    }

    /** 第一个候选字离候选栏左边多远，和上面的拼音对齐；null 是照常居中 */
    var lead: Int? = null
        set(value) {
            if (field == value) return
            field = value
            if (adapter.itemCount > 0) adapter.notifyItemChanged(0)
        }

    val adapter: HorizontalCandidateViewAdapter by lazy {
        object : HorizontalCandidateViewAdapter(theme) {
            override fun onBindViewHolder(holder: CandidateViewHolder, position: Int) {
                super.onBindViewHolder(holder, position)
                holder.ui.setLead(if (position == 0) lead else null)
                holder.itemView.setOnClickListener {
                    val engineIndex = engineIdx.getOrElse(holder.idx) { holder.idx }
                    if (engineIndex >= 0) {
                        if (typoCorrection) TypoCorrector.onEngineCandidateSelected(holder.candidate.text)
                        if (english && WordLearner.allowedFor(service.currentInputEditorInfo)) {
                            org.fcitx.fcitx5.android.ifboard.DictLearnManager.onEnglishWordCommitted(
                                context,
                                holder.candidate.text,
                                withTrailingSpace = true
                            )
                        }
                        org.fcitx.fcitx5.android.data.RecentlyUsed.recordEmojiCandidate(holder.candidate.text)
                        fcitx.launchOnReady { it.select(engineIndex) }
                    } else if (engineIndex == -3) {
                        // 滑行输入的备选词：直接上屏并清空当前 Rime 输入
                        val word = holder.candidate.text
                        val glideMode = GlideAlternates.mode
                        GlideAlternates.current.firstOrNull { it.word == word }?.let { alt ->
                            // 滑行猜错被改选：记住，下次同样的手势更偏向这个词
                            if (glideMode != null) org.fcitx.fcitx5.android.input.keyboard.GlideLearner.onPicked(glideMode, alt.code, alt.word)
                        }
                        GlideAlternates.clear()
                        primaryCorrectionWord = null
                        TypoCorrector.clear()
                        service.commitText(word)
                        fcitx.launchOnReady { it.reset() }
                    } else if (engineIndex == -2) {
                        // 小鹤双拼邻键容错纠错词条：直接上屏中文词（不追加空格）并重置引擎
                        val word = holder.candidate.text
                        primaryCorrectionWord = null
                        TypoCorrector.onCorrectionSelected(correctionCodes[word].orEmpty())
                        service.commitText(word)
                        fcitx.launchOnReady { it.reset() }
                    } else if (engineIndex == -4 || engineIndex == -5) {
                        // 学到的词 (-4) / 个人补全词条 (-5)：整个替换正在打的词
                        val word = holder.candidate.text
                        val addSpace = '\n' !in word
                        if (engineIndex == -4) {
                            org.fcitx.fcitx5.android.ifboard.DictLearnManager.onEnglishWordCommitted(
                                context,
                                word,
                                withTrailingSpace = addSpace
                            )
                        }
                        service.currentInputConnection?.commitText(if (addSpace) "$word " else word, 1)
                        fcitx.launchOnReady { it.reset() }
                    } else {
                        // Gboard style correction from the system spell checker
                        val word = holder.candidate.text
                        service.currentInputConnection?.commitText("$word ", 1)
                        fcitx.launchOnReady { it.reset() }
                    }
                }
                holder.itemView.setOnLongClickListener {
                    val engineIndex = engineIdx.getOrElse(holder.idx) { holder.idx }
                    if (engineIndex >= 0) {
                        inputView.showCandidateActionMenu(engineIndex, holder.candidate.text, holder.ui.root)
                    } else if (engineIndex == -4) {
                        val word = holder.candidate.text
                        inputView.showCustomCandidateActionMenu(word, holder.ui.root, "忘记词汇") {
                            service.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                val prevCount = WordLearner.learnedCount(word)
                                WordLearner.deleteLearned(context, word)
                                val deleted = org.fcitx.fcitx5.android.ifboard.DictLearnManager.recordEnglishDelete(context, word, prevCount)
                                org.fcitx.fcitx5.android.ifboard.IfboardSync.requestLightPush(context)
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    refreshAfterRestore()
                                    inputView.notifyCandidateDeleted(deleted)
                                }
                            }
                        }
                    }
                    true
                }
            }

            override fun onViewRecycled(holder: CandidateViewHolder) {
                holder.itemView.setOnClickListener(null)
                holder.itemView.setOnLongClickListener(null)
                super.onViewRecycled(holder)
            }
        }
    }

    private val layoutManager by lazy {
        object : CandidateRowLayoutManager() {
            override fun minItemWidth() =
                if (fillStyle == AutoFillWidth) width / maxSpanCountPref.getValue() - dividerDrawable.intrinsicWidth else 0

            override fun stretch(allFit: Boolean) = when (fillStyle) {
                NeverFillWidth -> false
                AlwaysFillWidth -> true
                // 候选少又全摆得下时靠左排，不拉宽
                AutoFillWidth -> !allFit || adapter.candidates.size >= maxSpanCountPref.getValue()
            }

            override fun onRowLaidOut(count: Int) {
                // 滑动选词翻过去的那几排只是临时的，展开面板仍从第一排之后接着
                if (first == 0) refreshExpanded(count)
            }

            // 展开面板开着时后面的候选都在面板里
            override fun scrollable() = barScroll && !bar.candidatesExpanded &&
                (shown < adapter.candidates.size || hasMore())

            override fun onNearEnd() = loadMore()
        }
    }

    // ---------------------------------------------------------------- 左右拖着看更多

    private val barScroll by AppPrefs.getInstance().keyboard.candidateBarScroll
    /** 引擎的候选已经取到第几个 */
    private var fetched = 0
    private var exhausted = false
    private var loading: Job? = null

    private fun hasMore(): Boolean {
        val data = lastEngineData ?: return false
        return !exhausted && data.candidates.isNotEmpty() && (data.total < 0 || fetched < data.total)
    }

    private fun loadMore() {
        if (loading?.isActive == true || !hasMore()) return
        val data = lastEngineData
        val from = fetched
        loading = service.lifecycleScope.launch {
            val more = fcitx.runOnReady { getCandidates(from, MORE) }
            // 取的时候又打了字：这批已经不对了
            if (lastEngineData !== data || fetched != from) return@launch
            val have = adapter.candidates.mapTo(HashSet()) { it.text }
            val words = ArrayList<CandidateWord>(more.size)
            val idx = ArrayList<Int>(more.size)
            more.forEachIndexed { i, c -> if (have.add(c.text)) { words.add(c); idx.add(from + i) } }
            fetched = from + more.size
            if (more.size < MORE) exhausted = true
            // 序号要和显示的位置一一对应
            engineIdx = IntArray(adapter.candidates.size) { engineIdx.getOrElse(it) { i -> i } } + idx
            adapter.append(words)
        }
    }

    fun resetScroll() {
        view.stopScroll()
        layoutManager.resetScroll()
    }

    private val dividerDrawable by lazy {
        ShapeDrawable(RectShape()).apply {
            val intrinsicSize = max(1, context.dp(1))
            intrinsicWidth = intrinsicSize
            intrinsicHeight = intrinsicSize
            paint.color = theme.dividerColor
        }
    }

    override val view by lazy {
        object : RecyclerView(context) {
            private var laying = false
            // 大小由候选栏定死，换候选时只重排自己（见 LocalLayout）
            private val local = LocalLayout(this) {
                measure(
                    MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
                )
                layout(left, top, right, bottom)
            }

            override fun requestLayout() {
                // 父类构造时就会调用 requestLayout，那时 local 还没建好；判空会被 R8 当成多余的删掉，所以先看有没有挂到界面上
                if (laying || !isAttachedToWindow || !local.request()) super.requestLayout()
            }

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                laying = true
                super.onLayout(changed, l, t, r, b)
                laying = false
            }

            override fun onDetachedFromWindow() {
                local.cancel()
                super.onDetachedFromWindow()
            }

            // 上下滑：展开候选、收起面板（像 iPhone 的键盘那样）
            private val pull = CandidatePull(dp(10f), dp(22f))

            private fun track(e: MotionEvent) {
                pull.handle(e, bar::canPullCandidates) {
                    InputFeedbacks.hapticFeedback(this)
                    bar.onCandidatesPulled(it)
                }
                // 刚按住惯性滚动时，列表已经当成左右拖了：改成下滑后要让它停下
                if (pull.active && scrollState != SCROLL_STATE_IDLE) stopScroll()
            }

            private var lastDx = 0

            override fun onScrolled(dx: Int, dy: Int) {
                lastDx = dx
            }

            override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
                // 惯性滚动快停了：这一下当成停稳后按的，点选和下滑都照常；还滚得快时，点一下只是停住
                if (e.actionMasked == MotionEvent.ACTION_DOWN && scrollState == SCROLL_STATE_SETTLING &&
                    kotlin.math.abs(lastDx) < dp(2f)
                ) stopScroll()
                track(e)
                return pull.active || super.onInterceptTouchEvent(e)
            }

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(e: MotionEvent): Boolean {
                track(e)
                return pull.active || super.onTouchEvent(e)
            }
        }.apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            id = R.id.candidate_view
            itemAnimator = null
            setHasFixedSize(true)
            // 每按一个键整排候选都会换掉，回收池默认只留 5 个格子，不够一排
            recycledViewPool.setMaxRecycledViews(0, 24)
            adapter = this@HorizontalCandidateComponent.adapter
            layoutManager = this@HorizontalCandidateComponent.layoutManager
            addItemDecoration(FlexboxVerticalDecoration(dividerDrawable))
        }
    }

    private val service by manager.inputMethodService()
    private var english = false
    private var typoCorrection = false
    private var primaryCorrectionWord: String? = null
    // 纠错词条 -> 纠正后的小鹤编码（用于触摸习惯学习）
    private var correctionCodes: Map<String, String> = emptyMap()
    private val spell by lazy { GboardSpell(context) }
    // maps displayed position -> engine candidate index (-1 for injected corrections, -2 for Flypy typos)
    private var engineIdx: IntArray = IntArray(0)
    private var lastEngineData: FcitxEvent.CandidateListEvent.Data? = null
    private var cachedClientPreedit: FormattedText = FormattedText.Empty

    // ---------------------------------------------------------------- 滑动选词

    /** 每一排从第几个开始，滑回来时照原路翻回去 */
    private val pageStarts = ArrayList<Int>()

    val slider = object : CandidateSlider {
        override fun available() = view.isAttachedToWindow && adapter.candidates.isNotEmpty()

        override fun highlight(index: Int): Int {
            // 刚才拖到后面去了：从头开始选
            if (layoutManager.scrolled) resetScroll()
            val at = index.coerceAtMost(adapter.candidates.size - 1)
            if (at >= 0) {
                if (at >= layoutManager.first + layoutManager.shown && layoutManager.shown > 0) {
                    pageStarts.add(layoutManager.first)
                    layoutManager.first = at
                } else if (at < layoutManager.first) {
                    var start = 0
                    while (pageStarts.isNotEmpty()) {
                        start = pageStarts.removeAt(pageStarts.size - 1)
                        if (start <= at) break
                    }
                    layoutManager.first = start
                }
            }
            mark(at)
            return at
        }

        override fun pick() {
            val at = adapter.pickedIndex
            val holder = if (at >= 0) view.findViewHolderForAdapterPosition(at) else null
            if (holder != null) {
                // 和点它一样处理：纠错词、滑行备选、学词都走同一条路
                holder.itemView.performClick()
                cancel()
            } else if (at >= 0) {
                // 刚翻过去还没摆出来：等这一帧摆好再选
                view.post {
                    view.findViewHolderForAdapterPosition(at)?.itemView?.performClick()
                    cancel()
                }
            } else cancel()
        }

        override fun cancel() {
            mark(-1)
            pageStarts.clear()
            layoutManager.first = 0
        }

        private fun mark(at: Int) {
            adapter.pickedIndex = at
            for (i in 0 until view.childCount) {
                val h = view.getChildViewHolder(view.getChildAt(i)) as? CandidateViewHolder ?: continue
                h.ui.picked = at >= 0 && h.idx == at
            }
        }
    }

    fun commitPrimaryCorrection(): Boolean {
        val word = primaryCorrectionWord ?: return false
        primaryCorrectionWord = null
        TypoCorrector.onCorrectionSelected(correctionCodes[word].orEmpty())
        service.commitText(word)
        fcitx.launchOnReady { it.reset() }
        return true
    }

    fun learnLiteralOnSpace() {
        if (!typoCorrection) {
            TypoCorrector.clear()
            return
        }
        val top = lastEngineData?.candidates?.firstOrNull()?.text
        if (!top.isNullOrEmpty()) {
            TypoCorrector.onEngineCandidateSelected(top)
        } else {
            TypoCorrector.onLiteralCommitted()
        }
    }

    override fun onImeUpdate(ime: InputMethodEntry) {
        english = KeyboardCatalog.isEnglish(ime.uniqueName)
        if (english) WordLearner.prepare(context)
        // 邻键纠错覆盖 Rime 的小鹤双拼与全拼（其他双拼方案没有对应词典），与 TextKeyboard.glideMode 的判定一致
        typoCorrection = ime.uniqueName == "rime" &&
            TextKeyboard.rimeGlideMode(ime.subMode.run { "$name $label" }) != null
        primaryCorrectionWord = null
        if (!typoCorrection) TypoCorrector.clear()
        if (!english) spell.close()
    }

    override fun onClientPreeditUpdate(data: FormattedText) {
        cachedClientPreedit = data
    }

    override fun onInputPanelUpdate(data: FcitxEvent.InputPanelEvent.Data) {
        if (typoCorrection) {
            val clientEmpty = cachedClientPreedit.isEmpty()
            if (data.preedit.isEmpty() && data.auxUp.isEmpty() && clientEmpty) {
                TypoCorrector.clear()
            }
        }
    }

    override fun onPreeditEmptyStateUpdate(empty: Boolean) {
        GlideAlternates.composing = !empty
        if (empty) {
            cachedClientPreedit = FormattedText.Empty
            GlideAlternates.clear()
            primaryCorrectionWord = null
            lastEngineData = null
            TypoCorrector.clear()
        }
    }

    override fun onCandidateUpdate(data: FcitxEvent.CandidateListEvent.Data) {
        val alts = GlideAlternates.current
        if (alts.isNotEmpty() && data.candidates.isNotEmpty()) {
            // 滑行输入：Rime 首选之后插入解码器的其他候选词（Gboard 式一键改选）
            lastEngineData = data
            primaryCorrectionWord = null
            val first = data.candidates[0]
            val merged = ArrayList<CandidateWord>(data.candidates.size + alts.size)
            val idx = ArrayList<Int>(data.candidates.size + alts.size)
            merged.add(first); idx.add(0)
            val altWords = HashSet<String>()
            alts.forEach {
                if (it.word != first.text && altWords.add(it.word)) {
                    merged.add(CandidateWord("", it.word, "")); idx.add(-3)
                }
            }
            for (i in 1 until data.candidates.size) {
                val c = data.candidates[i]
                if (c.text !in altWords) { merged.add(c); idx.add(i) }
            }
            engineIdx = idx.toIntArray()
            show(merged.toTypedArray(), if (data.total < 0) -1 else data.total + altWords.size)
            return
        }
        lastEngineData = data
        primaryCorrectionWord = null
        engineIdx = IntArray(data.candidates.size) { it }
        if (typoCorrection) {
            val sugs = TypoCorrector.suggest(data.candidates)
            if (sugs.isNotEmpty()) {
                correctionCodes = sugs.associate { it.word to it.code }
                val sugWords = sugs.map { it.word }.toSet()
                val promote = sugs[0].promotePrimary
                val merged = ArrayList<CandidateWord>(data.candidates.size + sugs.size)
                val idx = ArrayList<Int>(data.candidates.size + sugs.size)
                if (promote) {
                    sugs.forEach { merged.add(CandidateWord("", it.word, "")); idx.add(-2) }
                    data.candidates.forEachIndexed { i, c ->
                        if (c.text !in sugWords) { merged.add(c); idx.add(i) }
                    }
                    primaryCorrectionWord = sugs[0].word
                } else {
                    if (data.candidates.isNotEmpty()) {
                        merged.add(data.candidates[0]); idx.add(0)
                    }
                    sugs.forEach { merged.add(CandidateWord("", it.word, "")); idx.add(-2) }
                    for (i in 1 until data.candidates.size) {
                        val c = data.candidates[i]
                        if (c.text !in sugWords) { merged.add(c); idx.add(i) }
                    }
                }
                engineIdx = idx.toIntArray()
                show(merged.toTypedArray(), if (data.total < 0) -1 else data.total + sugs.size)
                return
            }
        }
        if (!english) {
            show(data.candidates, data.total)
            return
        }
        // 英文键盘：学到的词与个人补全词条插在首选之后（像 Gboard 那样补全整个词）
        val allowLearn = WordLearner.allowedFor(service.currentInputEditorInfo)
        val typed = if (allowLearn) cachedClientPreedit.toString().trim() else ""
        val comps = if (typed.isNotEmpty()) WordLearner.completeDetailed(typed) else emptyList()
        val markEnabled = org.fcitx.fcitx5.android.ifboard.DictLearnManager.learnedMark !=
            org.fcitx.fcitx5.android.input.candidates.CandidateLearnedMark.Off
        fun decoratedEngine(c: CandidateWord): CandidateWord =
            if (markEnabled && WordLearner.isLearnedWord(c.text)) {
                c.copy(comment = org.fcitx.fcitx5.android.input.candidates.CandidateLearnedMark.attach(c.comment))
            } else c
        val baseCands = ArrayList<CandidateWord>(data.candidates.size + comps.size)
        val baseIdx = ArrayList<Int>(data.candidates.size + comps.size)
        if (comps.isNotEmpty()) {
            val compSet = comps.mapTo(HashSet()) { it.word.lowercase() }
            var start = 0
            if (data.candidates.isNotEmpty() && data.candidates[0].text.lowercase() !in compSet) {
                baseCands.add(decoratedEngine(data.candidates[0])); baseIdx.add(0); start = 1
            }
            comps.forEach { item ->
                val comment = if (markEnabled && !item.isManual) {
                    org.fcitx.fcitx5.android.input.candidates.CandidateLearnedMark.SENTINEL_STR
                } else ""
                baseCands.add(CandidateWord("", item.word, comment))
                baseIdx.add(if (item.isManual) -5 else -4)
            }
            for (i in start until data.candidates.size) {
                val c = data.candidates[i]
                if (c.text.lowercase() !in compSet) { baseCands.add(decoratedEngine(c)); baseIdx.add(i) }
            }
            engineIdx = baseIdx.toIntArray()
            show(baseCands.toTypedArray(), if (data.total < 0) -1 else data.total + comps.size)
        } else {
            data.candidates.forEachIndexed { i, c -> baseCands.add(decoratedEngine(c)); baseIdx.add(i) }
            show(baseCands.toTypedArray(), data.total)
        }
        val word = data.candidates.firstOrNull()?.text ?: return
        if (word.length < 2 || !word.all { it.isLetter() || it == '\'' }) return
        // 用户自己常打的词不当成拼错
        if (WordLearner.isKnown(word)) return
        spell.query(word) { r ->
            if (lastEngineData !== data || !r.looksLikeTypo || r.suggestions.isEmpty()) return@query
            val sugs = r.suggestions.take(3).filter { s -> baseCands.none { it.text.equals(s, ignoreCase = true) } }
            if (sugs.isEmpty() || baseCands.isEmpty()) return@query
            val merged = mutableListOf(baseCands[0])
            val idx = mutableListOf(baseIdx[0])
            sugs.forEach { merged.add(CandidateWord("", it, "")); idx.add(-1) }
            for (i in 1 until baseCands.size) { merged.add(baseCands[i]); idx.add(baseIdx[i]) }
            engineIdx = idx.toIntArray()
            show(merged.toTypedArray(), if (data.total < 0) -1 else data.total + comps.size + sugs.size)
        }
    }

    /** 删除或恢复英文自学习词后立即重算当前候选列表 */
    fun refreshAfterRestore() {
        val data = lastEngineData ?: return
        onCandidateUpdate(data)
    }

    private fun show(candidates: Array<CandidateWord>, total: Int) {
        // 候选换了，滑到一半的位置不再作数
        if (adapter.pickedIndex >= 0 || layoutManager.first != 0) slider.cancel()
        resetScroll()
        loading?.cancel()
        fetched = lastEngineData?.candidates?.size ?: 0
        exhausted = false
        adapter.updateCandidates(candidates, total)
        // 没有候选时不会走到布局
        if (candidates.isEmpty()) {
            refreshExpanded(0)
        }
    }

    companion object {
        /** 往后拖时每次取多少个 */
        private const val MORE = 48
    }
}
