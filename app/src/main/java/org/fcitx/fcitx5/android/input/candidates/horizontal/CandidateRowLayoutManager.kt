/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 横向候选栏的布局，只有一行，摆满就停。
 * FlexboxLayoutManager 会多量一行候选，用完既不显示也不归还，每按一个键就要新建几个格子，打字时掉帧。
 */
package org.fcitx.fcitx5.android.input.candidates.horizontal

import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

abstract class CandidateRowLayoutManager : RecyclerView.LayoutManager() {

    /** 每个候选的最小宽度（不含分隔线） */
    protected abstract fun minItemWidth(): Int

    /** 剩下的宽度要不要平分给各个候选。[allFit] 表示候选全都摆下了 */
    protected abstract fun stretch(allFit: Boolean): Boolean

    /** 摆好了 [count] 个 */
    protected abstract fun onRowLaidOut(count: Int)

    /** 从第几个候选开始摆；滑动选词滑过这一排时往后翻 */
    var first = 0
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    /** 这一排摆了几个 */
    var shown = 0
        private set

    override fun generateDefaultLayoutParams() =
        RecyclerView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)

    override fun canScrollHorizontally() = false
    override fun canScrollVertically() = false

    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        detachAndScrapAttachedViews(recycler)
        val room = width - paddingLeft - paddingRight
        val h = height - paddingTop - paddingBottom
        shown = 0
        if (first >= state.itemCount) first = 0
        if (state.itemCount == 0 || room <= 0 || h <= 0) return
        val heightSpec = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        val freeSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val min = minItemWidth()
        val widths = ArrayList<Int>()
        var used = 0
        for (i in first until state.itemCount) {
            val v = recycler.getViewForPosition(i)
            addView(v)
            val gap = getLeftDecorationWidth(v) + getRightDecorationWidth(v)
            v.measure(freeSpec, heightSpec)
            val w = maxOf(v.measuredWidth, min)
            if (i > first && used + w + gap > room) {
                removeAndRecycleView(v, recycler)
                break
            }
            // 第一个候选再长也要显示，缩到一行以内
            widths.add(minOf(w, room - gap))
            used += minOf(w + gap, room)
        }
        val n = widths.size
        val spare = if (stretch(first == 0 && n == state.itemCount)) room - used else 0
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var x = 0
        for (i in 0 until n) {
            val v = getChildAt(i) ?: break
            // 除不尽的零头从前往后各分 1 像素
            val w = widths[i] + spare / n + if (i < spare % n) 1 else 0
            if (v.measuredWidth != w) v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightSpec)
            val full = w + getLeftDecorationWidth(v) + getRightDecorationWidth(v)
            val left = paddingLeft + if (rtl) room - x - full else x
            layoutDecorated(v, left, paddingTop, left + full, paddingTop + h)
            x += full
        }
        shown = n
        onRowLaidOut(n)
    }
}
