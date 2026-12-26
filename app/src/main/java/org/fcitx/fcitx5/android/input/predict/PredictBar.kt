/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 自动联想的候选条，盖在菜单栏上，样子和打字时的候选栏一样。点一下上屏，长按可以不再显示，右边的叉收起。
 */
package org.fcitx.fcitx5.android.input.predict

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.ifboard.predict.NextWords
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.candidates.CandidateViewHolder
import org.fcitx.fcitx5.android.input.candidates.expanded.decoration.FlexboxVerticalDecoration
import org.fcitx.fcitx5.android.input.candidates.horizontal.CandidateRowLayoutManager
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateViewAdapter
import splitties.dimensions.dp

@SuppressLint("ViewConstructor")
class PredictBar(
    ctx: Context,
    theme: Theme,
    private val onPick: (NextWords.Suggestion) -> Unit,
    private val onLongPress: (NextWords.Suggestion, View) -> Unit,
    onClose: () -> Unit
) : FrameLayout(ctx) {

    private var list: List<NextWords.Suggestion> = emptyList()

    private val words = object : HorizontalCandidateViewAdapter(theme) {
        override fun onBindViewHolder(holder: CandidateViewHolder, position: Int) {
            super.onBindViewHolder(holder, position)
            // 按下的振动、声音由格子自己出，和打字时的候选一样
            holder.itemView.setOnClickListener { list.getOrNull(holder.idx)?.let(onPick) }
            holder.itemView.setOnLongClickListener { v ->
                list.getOrNull(holder.idx)?.let { onLongPress(it, v) }
                true
            }
        }
    }

    // 一格多宽、要不要拉满，跟着「候选栏样式」走
    private val fillStyle by AppPrefs.getInstance().keyboard.horizontalCandidateStyle
    private val perRow
        get() = AppPrefs.getInstance().keyboard.run {
            if (context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT || floatingNow) expandedCandidateGridSpanCount
            else expandedCandidateGridSpanCountLandscape
        }.getValue()

    private val divider = ShapeDrawable(RectShape()).apply {
        intrinsicWidth = dp(1).coerceAtLeast(1)
        intrinsicHeight = intrinsicWidth
        paint.color = theme.dividerColor
    }

    private val row = object : CandidateRowLayoutManager() {
        override fun minItemWidth() =
            if (fillStyle == HorizontalCandidateMode.AutoFillWidth) width / perRow - divider.intrinsicWidth else 0
        override fun stretch(allFit: Boolean) = when (fillStyle) {
            HorizontalCandidateMode.NeverFillWidth -> false
            HorizontalCandidateMode.AlwaysFillWidth -> true
            HorizontalCandidateMode.AutoFillWidth -> !allFit || list.size >= perRow
        }
        override fun onRowLaidOut(count: Int) {}
        override fun scrollable() = shown < list.size
        override fun onNearEnd() {}
    }

    init {
        isClickable = true
        addView(RecyclerView(ctx).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            itemAnimator = null
            setHasFixedSize(true)
            adapter = words
            layoutManager = row
            addItemDecoration(FlexboxVerticalDecoration(divider))
        }, LayoutParams(-1, -1).apply { marginEnd = dp(40) })
        // 和候选栏右边的展开箭头同一个位置、同样大小
        addView(ToolButton(ctx, R.drawable.ic_gb_close, theme).apply {
            contentDescription = "收起联想"
            setOnClickListener { onClose() }
        }, LayoutParams(dp(40), dp(40), Gravity.END or Gravity.CENTER_VERTICAL))
    }

    fun show(items: List<NextWords.Suggestion>) {
        list = items
        row.resetScroll()
        words.updateCandidates(Array(items.size) { CandidateWord("", items[it].word, "") }, items.size)
    }

    /** 去掉一个，别的留着；一个都不剩时返回 false */
    fun drop(s: NextWords.Suggestion): Boolean {
        show(list.filter { it.word != s.word })
        return list.isNotEmpty()
    }
}
