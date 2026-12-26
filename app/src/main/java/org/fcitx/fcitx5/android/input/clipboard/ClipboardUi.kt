/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.TextView
import android.widget.ViewAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.core.graphics.ColorUtils
import androidx.transition.Fade
import androidx.transition.TransitionManager
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.bottomPadding
import splitties.views.dsl.coordinatorlayout.coordinatorLayout
import splitties.views.dsl.coordinatorlayout.defaultLParams
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.verticalLayout
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.dsl.recyclerview.recyclerView
import timber.log.Timber

class ClipboardUi(override val ctx: Context, private val theme: Theme) : Ui {

    val textRecyclerView = recyclerView {
        clipToPadding = false
        bottomPadding = dp(6)
        addItemDecoration(SpacesItemDecoration(dp(4)))
    }

    val imageRecyclerView = recyclerView {
        clipToPadding = false
        bottomPadding = dp(6)
        addItemDecoration(SpacesItemDecoration(dp(4)))
        visibility = View.GONE
    }

    var bottomInset: Int = 0
        set(value) {
            if (field == value) return
            field = value
            val pad = ctx.dp(6) + value
            textRecyclerView.bottomPadding = pad
            imageRecyclerView.bottomPadding = pad
        }

    val columnsContainer = horizontalLayout {
        add(textRecyclerView, lParams(0, matchParent) { weight = 1f })
        add(imageRecyclerView, lParams(0, matchParent) { weight = 1f })
    }

    val enableUi = ClipboardInstructionUi.Enable(ctx, theme)

    val emptyUi = ClipboardInstructionUi.Empty(ctx, theme)

    val viewAnimator = view(::ViewAnimator) {
        add(columnsContainer, lParams(matchParent, matchParent))
        add(emptyUi.root, lParams(matchParent, matchParent))
        add(enableUi.root, lParams(matchParent, matchParent))
    }

    private val keyBorder by ThemeManager.prefs.keyBorder
    private val disableAnimation by AppPrefs.getInstance().advanced.disableAnimation

    private val syncDotDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(theme.altKeyTextColor)
    }

    private val syncChipText = TextView(ctx).apply {
        textSize = 11f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        setTextColor(theme.altKeyTextColor)
    }

    /** 标题右边的连接信息：圆点 + 一句话，点一下立即同步 */
    val syncChip = horizontalLayout {
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        val shape = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(ColorUtils.setAlphaComponent(theme.altKeyTextColor, 22))
        }
        background = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(theme.keyTextColor, 36)), shape, null
        )
        setPadding(dp(8), dp(5), dp(9), dp(5))
        add(View(ctx).apply { background = syncDotDrawable }, lParams(dp(6), dp(6)) {
            marginEnd = dp(5)
        })
        add(syncChipText, lParams(wrapContent, wrapContent))
        visibility = View.GONE
    }

    private val contentColumn = verticalLayout {
        add(viewAnimator, lParams(matchParent, 0) { weight = 1f })
    }

    override val root = coordinatorLayout {
        if (!keyBorder) {
            backgroundColor = theme.barColor
        }
        add(contentColumn, defaultLParams(matchParent, matchParent))
    }

    val searchButton = ToolButton(ctx, R.drawable.ic_baseline_search_24, theme).apply {
        contentDescription = "搜索"
    }

    val deleteAllButton = ToolButton(ctx, R.drawable.ic_baseline_delete_sweep_24, theme).apply {
        contentDescription = ctx.getString(R.string.delete_all)
    }

    val moreButton = ToolButton(ctx, R.drawable.ic_baseline_more_horiz_24, theme).apply {
        contentDescription = "更多选项"
    }

    // Gboard style: clipboard on/off switch next to the action button
    val listeningSwitch = android.widget.Switch(ctx).apply {
        val isLightTheme = ColorUtils.calculateLuminance(theme.keyTextColor) < 0.5
        val uncheckedTrack = if (isLightTheme) 0xFFD4CBC0.toInt() else 0xFF54534D.toInt()
        val thumbColor = if (isLightTheme) Color.WHITE else 0xFFFAF9F5.toInt()
        org.fcitx.fcitx5.android.ui.common.WarmPaperUi.applyPillSwitchDrawables(
            this,
            activeTrackColor = theme.genericActiveBackgroundColor,
            inactiveTrackColor = uncheckedTrack,
            thumbColor = thumbColor
        )
        contentDescription = "剪贴板开关"
    }

    val extension = horizontalLayout {
        gravity = Gravity.CENTER_VERTICAL
        add(listeningSwitch, lParams(wrapContent, dp(40)))
        add(searchButton, lParams(dp(40), dp(40)))
        add(deleteAllButton, lParams(dp(40), dp(40)))
        add(moreButton, lParams(dp(40), dp(40)))
    }

    fun renderSyncChip(display: ClipboardSyncBarState.Display) {
        syncChip.visibility = if (display.visible) View.VISIBLE else View.GONE
        if (!display.visible) return
        syncChipText.text = display.statusText
        syncChip.contentDescription = "同步：${display.statusText}。点按立即同步"
        syncDotDrawable.setColor(
            if (display.active) 0xFF4C9A6A.toInt()
            else ColorUtils.setAlphaComponent(theme.altKeyTextColor, 120)
        )
    }

    private fun setDeleteButtonShown(enabled: Boolean) {
        deleteAllButton.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
    }

    private var lastState: ClipboardStateMachine.State? = null

    /** 有文字记录或无图片时显示左栏；仅有截图/图片时隐藏空白文字栏 */
    var hasText = true
        set(value) {
            if (field == value) return
            field = value
            updateColumnVisibility()
        }

    /** 图片一栏里只有「允许读取照片」的说明卡，没有东西可删 */
    var hintOnly = false

    /** Gboard style: separate text and screenshot columns when screenshots are present */
    var hasImages = false
        set(value) {
            if (field == value) return
            field = value
            updateColumnVisibility()
            lastState?.let { switchUiByState(it, animate = false) }
        }

    private fun updateColumnVisibility() {
        textRecyclerView.visibility = if (hasText || !hasImages) View.VISIBLE else View.GONE
        imageRecyclerView.visibility = if (hasImages) View.VISIBLE else View.GONE
        syncColumnLayoutManagers()
    }

    /**
     * 只有文字或只有图片时占满整宽，两样都有时各占一半；每边放几列看有多宽（见 [clipboardColumns]）。
     * 手机竖屏是 2 列或各 1 列，平板会多放几列，不让一张卡片拉得老长。
     */
    fun syncColumnLayoutManagers() {
        val px = columnsContainer.width.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels
        val widthDp = px / ctx.resources.displayMetrics.density
        val cols = clipboardColumns(widthDp, shared = hasText && hasImages)
        if (hasText || !hasImages) setColumns(textRecyclerView, cols)
        if (hasImages) setColumns(imageRecyclerView, cols)
    }

    private fun setColumns(rv: RecyclerView, cols: Int) {
        val now = rv.layoutManager
        if (cols == 1) {
            if (now is LinearLayoutManager) return
            rv.recycledViewPool.clear()
            rv.layoutManager = LinearLayoutManager(ctx)
        } else if (now is StaggeredGridLayoutManager) {
            if (now.spanCount != cols) now.spanCount = cols
        } else {
            rv.recycledViewPool.clear()
            rv.layoutManager = StaggeredGridLayoutManager(cols, StaggeredGridLayoutManager.VERTICAL)
        }
    }

    init {
        // 转屏、改成悬浮或单手后宽度会变
        columnsContainer.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) v.post { syncColumnLayoutManagers() }
        }
    }

    fun switchUiByState(state: ClipboardStateMachine.State, animate: Boolean = true) {
        lastState = state
        Timber.d("Switch clipboard to $state")
        if (animate && !disableAnimation)
            TransitionManager.beginDelayedTransition(root, Fade().apply { duration = 100L })
        when (state) {
            ClipboardStateMachine.State.Normal -> {
                viewAnimator.displayedChild = 0
                searchButton.visibility = View.VISIBLE
                setDeleteButtonShown(true)
            }
            ClipboardStateMachine.State.AddMore -> {
                viewAnimator.displayedChild = if (hasImages) 0 else 1
                searchButton.visibility = View.GONE
                setDeleteButtonShown(hasImages && !hintOnly)
            }
            ClipboardStateMachine.State.EnableListening -> {
                viewAnimator.displayedChild = 2
                searchButton.visibility = View.GONE
                setDeleteButtonShown(false)
            }
        }
    }
}

/** 剪贴板一栏放几列：每列至少 180dp 宽，最多 4 列。[shared] 为真时文字和图片各占一半宽 */
internal fun clipboardColumns(widthDp: Float, shared: Boolean): Int =
    if (shared) (widthDp / 2 / 180).toInt().coerceIn(1, 4) else (widthDp / 180).toInt().coerceIn(2, 4)
