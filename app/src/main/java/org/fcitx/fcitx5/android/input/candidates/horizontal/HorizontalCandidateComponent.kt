/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.horizontal

import android.content.res.Configuration
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.RecyclerView
import com.google.android.flexbox.FlexboxLayoutManager
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.FormattedText
import org.fcitx.fcitx5.android.input.keyboard.TypoCorrector
import org.fcitx.fcitx5.android.input.keyboard.GlideAlternates
import org.fcitx.fcitx5.android.input.keyboard.GlideTyping
import org.fcitx.fcitx5.android.input.keyboard.GboardSpell
import org.fcitx.fcitx5.android.ifboard.WordLearner
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.daemon.launchOnReady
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
                floatingKeyboard.getValue()
            ) {
                expandedCandidateGridSpanCount
            } else {
                expandedCandidateGridSpanCountLandscape
            }
        }

    private var layoutMinWidth = 0
    private var layoutFlexGrow = 1f

    /**
     * (for [HorizontalCandidateMode.AutoFillWidth] only)
     * Second layout pass is needed when:
     * [^1] total candidates count < maxSpanCount && [^2] RecyclerView cannot display all of them
     * In that case, displayed candidates should be stretched evenly (by setting flexGrow to 1.0f).
     */
    private var secondLayoutPassNeeded = false
    private var secondLayoutPassDone = false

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

    val adapter: HorizontalCandidateViewAdapter by lazy {
        object : HorizontalCandidateViewAdapter(theme) {
            override fun onBindViewHolder(holder: CandidateViewHolder, position: Int) {
                super.onBindViewHolder(holder, position)
                holder.itemView.updateLayoutParams<FlexboxLayoutManager.LayoutParams> {
                    minWidth = layoutMinWidth
                    flexGrow = layoutFlexGrow
                }
                holder.itemView.setOnClickListener {
                    val engineIndex = engineIdx.getOrElse(holder.idx) { holder.idx }
                    if (engineIndex >= 0) {
                        if (typoCorrection) TypoCorrector.onEngineCandidateSelected(holder.candidate.text)
                        if (english && WordLearner.allowedFor(service.currentInputEditorInfo)) WordLearner.learn(holder.candidate.text)
                        org.fcitx.fcitx5.android.data.RecentlyUsed.recordEmojiCandidate(holder.candidate.text)
                        fcitx.launchOnReady { it.select(engineIndex) }
                    } else if (engineIndex == -3) {
                        // 滑行输入的备选词：直接上屏并清空当前 Rime 输入
                        val word = holder.candidate.text
                        val glideMode = GlideAlternates.mode
                        GlideAlternates.current.firstOrNull { it.word == word }?.let { alt ->
                            // 滑行猜错被改选：记住，下次同样的手势更偏向这个词
                            if (glideMode != null) GlideTyping.recordChoice(context, glideMode, alt.code)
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
                    } else if (engineIndex == -4) {
                        // 学到的词 / 个人补全词条：整个替换正在打的词
                        val word = holder.candidate.text
                        WordLearner.learn(word)
                        service.currentInputConnection?.commitText("$word ", 1)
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
                    if (engineIndex >= 0)
                        inputView.showCandidateActionMenu(engineIndex, holder.candidate.text, holder.ui.root)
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

    val layoutManager: FlexboxLayoutManager by lazy {
        object : FlexboxLayoutManager(context) {
            override fun canScrollVertically() = false
            override fun canScrollHorizontally() = false
            override fun onLayoutCompleted(state: RecyclerView.State) {
                super.onLayoutCompleted(state)
                val cnt = this.childCount
                if (secondLayoutPassNeeded) {
                    if (cnt < adapter.candidates.size) {
                        // [^2] RecyclerView can't display all candidates
                        // update LayoutParams in onLayoutCompleted would trigger another
                        // onLayoutCompleted, skip the second one to avoid infinite loop
                        if (secondLayoutPassDone) return
                        secondLayoutPassDone = true
                        for (i in 0 until cnt) {
                            getChildAt(i)!!.updateLayoutParams<LayoutParams> {
                                flexGrow = 1f
                            }
                        }
                    } else {
                        secondLayoutPassNeeded = false
                    }
                }
                refreshExpanded(cnt)
            }
            // no need to override `generate{,Default}LayoutParams`, because HorizontalCandidateViewAdapter
            // guarantees ViewHolder's layoutParams to be `FlexboxLayoutManager.LayoutParams`
        }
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
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                if (fillStyle == AutoFillWidth) {
                    val maxSpanCount = maxSpanCountPref.getValue()
                    layoutMinWidth = w / maxSpanCount - dividerDrawable.intrinsicWidth
                }
            }
        }.apply {
            id = R.id.candidate_view
            itemAnimator = null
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
        english = ime.uniqueName.startsWith("keyboard-")
        if (english) WordLearner.prepare(context)
        // 邻键纠错覆盖 Rime 的小鹤双拼与全拼（其他双拼方案没有对应词典），与 TextKeyboard.glideMode 的判定一致
        typoCorrection = ime.uniqueName == "rime" && ime.subMode.run {
            val s = "$name $label"
            s.contains("小鹤") || s.contains("flypy", ignoreCase = true) || !s.contains("双拼")
        }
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
        val comps = if (typed.isNotEmpty()) WordLearner.complete(typed) else emptyList()
        val baseCands = ArrayList<CandidateWord>(data.candidates.size + comps.size)
        val baseIdx = ArrayList<Int>(data.candidates.size + comps.size)
        if (comps.isNotEmpty()) {
            val compSet = comps.mapTo(HashSet()) { it.lowercase() }
            var start = 0
            if (data.candidates.isNotEmpty() && data.candidates[0].text.lowercase() !in compSet) {
                baseCands.add(data.candidates[0]); baseIdx.add(0); start = 1
            }
            comps.forEach { baseCands.add(CandidateWord("", it, "")); baseIdx.add(-4) }
            for (i in start until data.candidates.size) {
                val c = data.candidates[i]
                if (c.text.lowercase() !in compSet) { baseCands.add(c); baseIdx.add(i) }
            }
            engineIdx = baseIdx.toIntArray()
            show(baseCands.toTypedArray(), if (data.total < 0) -1 else data.total + comps.size)
        } else {
            data.candidates.forEachIndexed { i, c -> baseCands.add(c); baseIdx.add(i) }
            show(data.candidates, data.total)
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

    private fun show(candidates: Array<CandidateWord>, total: Int) {
        val maxSpanCount = maxSpanCountPref.getValue()
        when (fillStyle) {
            NeverFillWidth -> {
                layoutMinWidth = 0
                layoutFlexGrow = 0f
                secondLayoutPassNeeded = false
            }
            AutoFillWidth -> {
                layoutMinWidth = view.width / maxSpanCount - dividerDrawable.intrinsicWidth
                layoutFlexGrow = if (candidates.size < maxSpanCount) 0f else 1f
                // [^1] total candidates count < maxSpanCount
                secondLayoutPassNeeded = candidates.size < maxSpanCount
                secondLayoutPassDone = false
            }
            AlwaysFillWidth -> {
                layoutMinWidth = 0
                layoutFlexGrow = 1f
                secondLayoutPassNeeded = false
            }
        }
        adapter.updateCandidates(candidates, total)
        // not sure why empty candidates won't trigger `FlexboxLayoutManager#onLayoutCompleted()`
        if (candidates.isEmpty()) {
            refreshExpanded(0)
        }
    }
}
