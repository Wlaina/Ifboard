/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 横向候选栏的布局，只有一行，摆满就停；手指左右拖时接着往后摆。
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

    /** 现在能不能左右拖 */
    protected abstract fun scrollable(): Boolean

    /** 快拖到头了：后面还有候选的话该去取了 */
    protected abstract fun onNearEnd()

    /** 从第几个候选开始摆；滑动选词滑过这一排时往后翻 */
    var first = 0
        set(value) {
            if (field == value && !scrolled) return
            field = value
            anchor = value
            anchorX = 0
            requestLayout()
        }

    /** 这一排摆了几个 */
    var shown = 0
        private set

    // 拖过之后：屏幕上第一个是第几个候选、它的左边缘在哪
    private var anchor = 0
    private var anchorX = 0
    val scrolled get() = anchor != first || anchorX != 0

    // 没拖动时那一排各个候选的宽度（已平分过空余），拖走再拖回来还是原样
    private var rowWidths = IntArray(0)
    private var rowRoom = 0

    fun resetScroll() {
        if (!scrolled) return
        anchor = first
        anchorX = 0
        requestLayout()
    }

    override fun generateDefaultLayoutParams() =
        RecyclerView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)

    private val room get() = width - paddingLeft - paddingRight
    private val boxHeight get() = height - paddingTop - paddingBottom
    private val heightSpec get() = MeasureSpec.makeMeasureSpec(boxHeight, MeasureSpec.EXACTLY)

    // 从右往左写的界面里不支持拖，仍可点箭头展开
    override fun canScrollHorizontally() =
        childCount > 0 && layoutDirection != View.LAYOUT_DIRECTION_RTL && (scrolled || scrollable())

    override fun canScrollVertically() = false

    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        detachAndScrapAttachedViews(recycler)
        val room = room
        if (first >= state.itemCount) first = 0
        if (scrolled && anchor < state.itemCount && rowRoom == room && room > 0) {
            // 拖着的时候后面补了候选：接着原来的位置摆
            var x = anchorX
            var i = anchor
            while (x < room && i < state.itemCount) x += place(recycler, i++, x, -1)
            return
        }
        anchor = first
        anchorX = 0
        shown = 0
        if (state.itemCount == 0 || room <= 0 || boxHeight <= 0) return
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
        // 除不尽的零头从前往后各分 1 像素
        rowWidths = IntArray(n) { widths[it] + spare / n + if (it < spare % n) 1 else 0 }
        rowRoom = room
        for (i in 0 until n) {
            val v = getChildAt(i) ?: break
            val w = rowWidths[i]
            if (v.measuredWidth != w) v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightSpec)
            val full = w + getLeftDecorationWidth(v) + getRightDecorationWidth(v)
            val left = paddingLeft + if (rtl) room - x - full else x
            layoutDecorated(v, left, paddingTop, left + full, paddingTop + boxHeight)
            x += full
        }
        shown = n
        onRowLaidOut(n)
    }

    /** 把第 [pos] 个摆在 [x]（[toLeft] 时 [x] 是它的右边缘），返回占了多宽 */
    private fun place(recycler: RecyclerView.Recycler, pos: Int, x: Int, childIndex: Int, toLeft: Boolean = false): Int {
        val v = recycler.getViewForPosition(pos)
        addView(v, childIndex)
        val gap = getLeftDecorationWidth(v) + getRightDecorationWidth(v)
        var w = rowWidths.getOrElse(pos - first) { 0 }
        if (w == 0) {
            v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), heightSpec)
            w = v.measuredWidth.coerceAtLeast(minItemWidth()).coerceAtMost(room - gap)
        }
        if (v.measuredWidth != w || v.measuredHeight != boxHeight) {
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightSpec)
        }
        val full = w + gap
        val left = paddingLeft + if (toLeft) x - full else x
        layoutDecorated(v, left, paddingTop, left + full, paddingTop + boxHeight)
        return full
    }

    override fun scrollHorizontallyBy(dx: Int, recycler: RecyclerView.Recycler, state: RecyclerView.State): Int {
        if (childCount == 0 || dx == 0) return 0
        val room = room
        var moved = 0
        if (dx > 0) {
            while (moved < dx) {
                val last = getChildAt(childCount - 1) ?: break
                val right = getDecoratedRight(last) - paddingLeft
                if (right > room) {
                    val step = minOf(dx - moved, right - room)
                    offsetChildrenHorizontal(-step)
                    moved += step
                } else {
                    val next = getPosition(last) + 1
                    if (next >= state.itemCount) break
                    place(recycler, next, right, -1)
                }
            }
        } else {
            while (moved > dx) {
                val head = getChildAt(0) ?: break
                val left = getDecoratedLeft(head) - paddingLeft
                if (left < 0) {
                    val step = minOf(moved - dx, -left)
                    offsetChildrenHorizontal(step)
                    moved -= step
                } else {
                    val prev = getPosition(head) - 1
                    if (prev < first) break
                    place(recycler, prev, left, 0, toLeft = true)
                }
            }
        }
        for (i in childCount - 1 downTo 0) {
            val v = getChildAt(i) ?: continue
            if (getDecoratedRight(v) <= paddingLeft || getDecoratedLeft(v) >= width - paddingRight) {
                removeAndRecycleView(v, recycler)
            }
        }
        getChildAt(0)?.let {
            anchor = getPosition(it)
            anchorX = getDecoratedLeft(it) - paddingLeft
        }
        if (dx > 0 && (getChildAt(childCount - 1)?.let { getPosition(it) } ?: 0) >= state.itemCount - NEAR_END) onNearEnd()
        return moved
    }

    companion object {
        private const val NEAR_END = 8
    }
}
