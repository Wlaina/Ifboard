/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.OneShotPreDrawListener
import androidx.paging.CombinedLoadStates
import androidx.paging.LoadState
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.clipboard.ClipboardSearchQuery
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.inline.TextInterceptor
import org.fcitx.fcitx5.android.utils.AppUtil
import splitties.dimensions.dp

/**
 * 剪贴板内联搜索面板：
 * 沿用 [org.fcitx.fcitx5.android.input.inline.TranslatePanel] 的 [TextInterceptor] 机制，
 * 放在键盘工具栏上方，底层保持主键盘和中文候选栏可用，实现边打中英文边在后台分页检索剪贴板历史。
 */
class ClipboardSearchPanel(
    private val ctx: Context,
    private val theme: Theme,
    private val service: FcitxInputMethodService,
    private val scope: CoroutineScope,
    private val onReturnToClipboard: () -> Unit
) : TextInterceptor {

    private val clipboardPrefs = AppPrefs.getInstance().clipboard
    private val clipboardReturnAfterPaste by clipboardPrefs.clipboardReturnAfterPaste
    private val clipboardMaskSensitive by clipboardPrefs.clipboardMaskSensitive
    private val clipboardEntryRadius by ThemeManager.prefs.clipboardEntryRadius
    private val disableAnimation by AppPrefs.getInstance().advanced.disableAnimation

    private val buffer = StringBuilder()
    private var composing = ""

    private var debounceJob: Job? = null
    private var searchJob: Job? = null
    private var lastSubmittedQuery: String? = null
    private var needScrollTop = false

    private var searchAdapter: ClipboardAdapter? = null
    private var adapterMaskSensitive: Boolean? = null
    private var adapterEntryRadius: Int? = null

    var active: Boolean = false
        private set

    private fun dpf(v: Float) = v * ctx.resources.displayMetrics.density
    private fun dpi(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private fun circleRipple(): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(theme.keyPressHighlightColor),
        null,
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
    )

    private val backButton = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_baseline_arrow_back_24)
        imageTintList = ColorStateList.valueOf(theme.keyTextColor)
        scaleType = ImageView.ScaleType.CENTER
        background = circleRipple()
        contentDescription = "退出搜索"
        setOnClickListener { close(returnToClipboard = true) }
    }

    private val searchIcon = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_baseline_search_24)
        imageTintList = ColorStateList.valueOf(theme.candidateCommentColor)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
    }

    private val inputText = TextView(ctx).apply {
        textSize = 15f
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.START
        gravity = Gravity.CENTER_VERTICAL
        setTextColor(theme.keyTextColor)
        setHintTextColor(theme.candidateCommentColor)
        hint = "搜索剪贴板"
        setPadding(dpi(36), 0, dpi(36), 0)
    }

    private val clearButton = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_gb_close)
        imageTintList = ColorStateList.valueOf(theme.candidateCommentColor)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = dpi(8)
        setPadding(pad, pad, pad, pad)
        background = circleRipple()
        contentDescription = "清空"
        visibility = View.GONE
        setOnClickListener { clearQuery() }
    }

    private val searchBox = FrameLayout(ctx).apply {
        background = GradientDrawable().apply {
            cornerRadius = dpf(19f)
            setColor(theme.keyBackgroundColor)
            setStroke(dpi(1), theme.genericActiveBackgroundColor)
        }
        addView(
            searchIcon,
            FrameLayout.LayoutParams(dpi(18), dpi(18), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = dpi(12)
            }
        )
        addView(inputText, FrameLayout.LayoutParams(-1, -1))
        addView(
            clearButton,
            FrameLayout.LayoutParams(dpi(34), dpi(34), Gravity.END or Gravity.CENTER_VERTICAL).apply {
                marginEnd = dpi(3)
            }
        )
    }

    private val recyclerView = RecyclerView(ctx).apply {
        clipToPadding = false
        setPadding(0, dpi(2), 0, dpi(2))
        overScrollMode = View.OVER_SCROLL_NEVER
        itemAnimator = null
        addItemDecoration(SpacesItemDecoration(ctx.dp(4)))
    }

    private val emptyHint = TextView(ctx).apply {
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(theme.candidateCommentColor)
        visibility = View.GONE
    }

    private val resultArea = FrameLayout(ctx).apply {
        addView(recyclerView, FrameLayout.LayoutParams(-1, -1))
        addView(emptyHint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    val root: View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setBackgroundColor(Color.TRANSPARENT)
        setPadding(dpi(8), dpi(6), dpi(8), dpi(4))
        val searchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(backButton, LinearLayout.LayoutParams(dpi(40), dpi(38)))
            addView(searchBox, LinearLayout.LayoutParams(0, dpi(38), 1f).apply {
                marginStart = dpi(4)
                marginEnd = dpi(4)
            })
        }
        addView(searchRow, LinearLayout.LayoutParams(-1, dpi(40)))
        addView(resultArea, LinearLayout.LayoutParams(-1, resultHeightPx()).apply {
            topMargin = dpi(4)
        })
        addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol && active) {
                v.post {
                    updateResultHeight()
                    syncColumns()
                }
            }
        }
    }

    private fun resultHeightPx(): Int {
        val landscape = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return dpi(if (landscape) RESULT_HEIGHT_LANDSCAPE_DP else RESULT_HEIGHT_PORTRAIT_DP)
    }

    private fun updateResultHeight() {
        val target = resultHeightPx()
        val lp = resultArea.layoutParams ?: return
        if (lp.height != target) {
            lp.height = target
            resultArea.layoutParams = lp
        }
    }

    private fun syncColumns() {
        val px = resultArea.width.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels
        val widthDp = px / ctx.resources.displayMetrics.density
        val cols = clipboardColumns(widthDp, shared = false)
        val now = recyclerView.layoutManager
        if (cols <= 1) {
            if (now is LinearLayoutManager) return
            recyclerView.recycledViewPool.clear()
            recyclerView.layoutManager = LinearLayoutManager(ctx)
        } else if (now is StaggeredGridLayoutManager) {
            if (now.spanCount != cols) now.spanCount = cols
        } else {
            recyclerView.recycledViewPool.clear()
            recyclerView.layoutManager = StaggeredGridLayoutManager(cols, StaggeredGridLayoutManager.VERTICAL)
        }
    }

    private val loadStateListener: (CombinedLoadStates) -> Unit = { states ->
        if (active) {
            val count = searchAdapter?.itemCount ?: 0
            val loading = states.refresh is LoadState.Loading
            if (count > 0) {
                emptyHint.visibility = View.GONE
                recyclerView.visibility = View.VISIBLE
                if (needScrollTop && states.refresh is LoadState.NotLoading) {
                    needScrollTop = false
                    recyclerView.scrollToPosition(0)
                    // 换了一批结果就从左边重新排，不然只剩一条时会留在右边那列
                    (recyclerView.layoutManager as? StaggeredGridLayoutManager)?.invalidateSpanAssignments()
                }
            } else if (!loading) {
                needScrollTop = false
                emptyHint.text = if (currentQuery().isEmpty()) "暂无剪贴板记录" else "没有找到匹配的记录"
                emptyHint.visibility = View.VISIBLE
                recyclerView.visibility = View.INVISIBLE
            }
        }
    }

    private fun ensureAdapter(): ClipboardAdapter {
        val mask = clipboardMaskSensitive
        val radius = clipboardEntryRadius
        val existing = searchAdapter
        if (existing != null && adapterMaskSensitive == mask && adapterEntryRadius == radius) {
            return existing
        }
        existing?.removeLoadStateListener(loadStateListener)
        existing?.onDetached()
        val created = object : ClipboardAdapter(theme, ctx.dp(radius.toFloat()), mask) {
            override fun onPin(id: Int) {
                scope.launch { ClipboardManager.pin(id) }
            }

            override fun onUnpin(id: Int) {
                scope.launch { ClipboardManager.unpin(id) }
            }

            override fun onCopy(entry: ClipboardEntry) {
                val ok = ClipboardManager.copyEntry(entry)
                Toast.makeText(ctx, if (ok) "已复制" else "复制失败", Toast.LENGTH_SHORT).show()
            }

            override fun onEdit(id: Int) {
                close(returnToClipboard = false)
                AppUtil.launchClipboardEdit(ctx, id)
            }

            override fun onShare(entry: ClipboardEntry) {
                close(returnToClipboard = false)
                val target = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, entry.text)
                }
                val chooser = Intent.createChooser(target, null).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                service.startActivity(chooser)
            }

            override fun onDelete(id: Int) {
                scope.launch {
                    ClipboardManager.delete(id)
                    ClipboardManager.realDelete()
                    Toast.makeText(ctx, "已删除", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onPaste(entry: ClipboardEntry) {
                if (clipboardReturnAfterPaste) {
                    close(returnToClipboard = false)
                    service.commitText(entry.text)
                } else {
                    val prev = service.textInterceptor
                    if (prev === this@ClipboardSearchPanel) service.textInterceptor = null
                    try {
                        service.commitText(entry.text)
                    } finally {
                        if (active) service.textInterceptor = prev
                    }
                }
            }
        }
        created.addLoadStateListener(loadStateListener)
        searchAdapter = created
        adapterMaskSensitive = mask
        adapterEntryRadius = radius
        recyclerView.adapter = created
        return created
    }

    fun open() {
        if (active) return
        active = true
        buffer.clear()
        composing = ""
        lastSubmittedQuery = null
        needScrollTop = true
        emptyHint.visibility = View.GONE
        recyclerView.visibility = View.VISIBLE
        updateInputUi()
        updateResultHeight()
        syncColumns()
        service.textInterceptor = this
        service.postFcitxJob { reset() }
        animateExpand(true)
        startSearch("")
    }

    fun close(returnToClipboard: Boolean = false) {
        if (!active) return
        active = false
        debounceJob?.cancel()
        debounceJob = null
        searchJob?.cancel()
        searchJob = null
        lastSubmittedQuery = null
        needScrollTop = false
        if (service.textInterceptor === this) {
            service.textInterceptor = null
        }
        service.postFcitxJob { reset() }
        buffer.clear()
        composing = ""
        searchAdapter?.onDetached()
        updateInputUi()
        animateExpand(false)
        if (returnToClipboard) {
            onReturnToClipboard()
        }
    }

    private fun clearQuery() {
        if (buffer.isEmpty() && composing.isEmpty()) return
        buffer.clear()
        composing = ""
        service.postFcitxJob { reset() }
        updateInputUi()
        scheduleSearch(immediate = true)
    }

    private fun currentQuery(): String = (buffer.toString() + composing).trim()

    private fun updateInputUi() {
        val display = buffer.toString() + composing
        inputText.text = display
        clearButton.visibility = if (display.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun scheduleSearch(immediate: Boolean = false) {
        if (!active) return
        val query = currentQuery()
        if (query == lastSubmittedQuery && searchJob?.isActive == true) return
        debounceJob?.cancel()
        if (immediate || query.isEmpty()) {
            startSearch(query)
        } else {
            debounceJob = scope.launch {
                delay(SEARCH_DEBOUNCE_MS)
                startSearch(query)
            }
        }
    }

    private fun startSearch(query: String) {
        if (!active) return
        if (query == lastSubmittedQuery && searchJob?.isActive == true) return
        lastSubmittedQuery = query
        needScrollTop = true
        searchJob?.cancel()
        val adapter = ensureAdapter()
        val pager = Pager(
            PagingConfig(
                pageSize = PAGE_SIZE,
                initialLoadSize = PAGE_SIZE,
                prefetchDistance = PREFETCH_DISTANCE,
                enablePlaceholders = false
            )
        ) {
            ClipboardManager.searchEntries(query)
        }
        searchJob = scope.launch {
            pager.flow.collectLatest { pagingData ->
                adapter.submitData(pagingData)
            }
        }
    }

    private fun animateExpand(on: Boolean) {
        root.animate().cancel()
        if (disableAnimation) {
            root.visibility = if (on) View.VISIBLE else View.GONE
            root.alpha = 1f
            root.scaleY = 1f
            root.translationY = 0f
            return
        }
        if (on) {
            root.visibility = View.VISIBLE
            root.alpha = 0f
            OneShotPreDrawListener.add(root) {
                val h = root.height.toFloat().coerceAtLeast(1f)
                root.pivotX = root.width * 0.5f
                root.pivotY = h
                root.scaleY = 0.86f
                root.translationY = dpf(10f)
                root.animate()
                    .alpha(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .setDuration(190)
                    .setInterpolator(DecelerateInterpolator(2f))
                    .withLayer()
                    .start()
            }
        } else {
            if (root.visibility != View.VISIBLE) return
            val h = root.height.toFloat().coerceAtLeast(1f)
            root.pivotX = root.width * 0.5f
            root.pivotY = h
            root.animate()
                .alpha(0f)
                .scaleY(0.86f)
                .translationY(dpf(10f))
                .setDuration(150)
                .setInterpolator(AccelerateInterpolator())
                .withLayer()
                .withEndAction {
                    if (!active) {
                        root.visibility = View.GONE
                        root.alpha = 1f
                        root.scaleY = 1f
                        root.translationY = 0f
                    }
                }
                .start()
        }
    }

    override fun onCommit(text: String) {
        buffer.append(text)
        composing = ""
        updateInputUi()
        scheduleSearch()
    }

    override fun onComposing(text: String) {
        composing = text
        updateInputUi()
        scheduleSearch()
    }

    override fun onBackspace(): Boolean {
        if (composing.isNotEmpty()) {
            composing = ""
            updateInputUi()
            scheduleSearch(immediate = true)
            return true
        }
        if (ClipboardSearchQuery.deleteLastCodePoint(buffer)) {
            updateInputUi()
            scheduleSearch(immediate = buffer.isEmpty())
            return true
        }
        // 搜索框为空时也吞掉退格，避免误删宿主应用输入框里的正文
        return true
    }

    override fun onReturn(): Boolean {
        scheduleSearch(immediate = true)
        return true
    }

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 120L
        private const val PAGE_SIZE = 20
        private const val PREFETCH_DISTANCE = 8
        private const val RESULT_HEIGHT_PORTRAIT_DP = 140
        private const val RESULT_HEIGHT_LANDSCAPE_DP = 76
    }
}
