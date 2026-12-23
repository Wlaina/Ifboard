/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 * Ifboard: 圆角白卡片、小号分组标题与设置注释
 */
package org.fcitx.fcitx5.android.ui.common

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.CallSuper
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.main.modified.MyPreferenceFragment
import splitties.views.bottomPadding
import splitties.views.topPadding

abstract class PaddingPreferenceFragment : MyPreferenceFragment() {

    private var toolbarLayoutListener: View.OnLayoutChangeListener? = null
    private var attachedToolbar: View? = null
    private var appliedHighlight = false
    private var activeHighlightKey: String? = null
    private var highlightProgress = 0f
    private var highlightAnimator: ValueAnimator? = null
    private var highlightRunnable: Runnable? = null

    /** 子类可重写此方法，指定从搜索跳入时需要滚动并短暂高亮的 Preference key */
    protected open fun highlightTargetKey(): String? = null

    @CallSuper
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ) = super.onCreateView(inflater, container, savedInstanceState).apply {
        val rv = listView
        rv.setBackgroundColor(Color.TRANSPARENT)
        rv.clipToPadding = false
        rv.overScrollMode = View.OVER_SCROLL_ALWAYS
        rv.addItemDecoration(WarmCardDecoration(rv, { activeHighlightKey }, { highlightProgress }))

        // 横屏、平板：列表居中，不拉满整个屏幕
        val maxWidth = WarmPaperUi.dp(rv.context, WarmPaperUi.LIST_MAX_WIDTH_DP)
        rv.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val edge = max(0, (right - left - maxWidth) / 2)
            if (rv.paddingLeft != edge) rv.post { rv.setPadding(edge, rv.paddingTop, edge, rv.paddingBottom) }
        }

        val baseBottom = WarmPaperUi.dp(rv.context, 20f)
        ViewCompat.setOnApplyWindowInsetsListener(rv) { _, windowInsets ->
            val nav = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val mandatory = windowInsets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
            val wantBottom = max(nav.bottom, mandatory.bottom) + baseBottom
            if (rv.paddingBottom != wantBottom) rv.bottomPadding = wantBottom
            windowInsets
        }

        // 在顶层设置页（非 ViewPager 子页）给列表预留液态玻璃顶栏高度，同时让内容滑进顶栏下方
        val nestedInTab = parentFragment != null && parentFragment !is NavHostFragment
        if (!nestedInTab) {
            val tb = activity?.findViewById<View>(R.id.toolbar)
            if (tb != null) {
                val extra = WarmPaperUi.dp(rv.context, 8f)
                rv.topPadding = WarmPaperUi.dp(rv.context, 92f)
                tb.setTag(R.id.ifb_toolbar_owner, this@PaddingPreferenceFragment)
                // 手机横屏太矮，不放大标题，只留顶栏上的小标题
                val title = if (WarmPaperUi.isShort(rv.context)) null else addLargeTitle(rv)
                val titleH = if (title == null) 0 else WarmPaperUi.dp(rv.context, LARGE_TITLE_DP)
                var userScrolled = false
                rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                        if (newState != RecyclerView.SCROLL_STATE_IDLE) userScrolled = true
                    }
                })
                val syncTop = {
                    val tbH = maxOf(tb.bottom, tb.height)
                    val targetTop = tbH + extra + titleH
                    // 顶栏排好时这一页可能已经退掉了（转屏时会这样），再去查路由会崩溃
                    if (isAdded && tbH > 0 && rv.paddingTop != targetTop) {
                        rv.topPadding = targetTop
                        if (!userScrolled && activeHighlightKey == null && highlightTargetKey().isNullOrEmpty()) {
                            (rv.layoutManager as? LinearLayoutManager)
                                ?.scrollToPositionWithOffset(0, 0)
                        }
                    }
                }
                if (tb.height > 0 || tb.bottom > 0) syncTop() else tb.doOnLayout { syncTop() }
                fun followScroll() {
                    if (tb.getTag(R.id.ifb_toolbar_owner) !== this@PaddingPreferenceFragment) return
                    val scrolled = scrolledPx(rv)
                    title?.translationY = (tb.bottom - scrolled).toFloat()
                    title?.translationX = rv.paddingLeft.toFloat()
                    title?.visibility = if (scrolled < titleH) View.VISIBLE else View.INVISIBLE
                    // 边滚边淡出，停在半路时不会剩下半截字
                    title?.alpha = (1 - scrolled / (titleH * 0.6f)).coerceIn(0f, 1f)
                    WarmPaperUi.setToolbarScroll(tb, scrolled, titleH)
                }
                WarmPaperUi.setToolbarScroll(tb, 0, titleH)
                rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = followScroll()
                })
                rv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> followScroll() }
                val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncTop() }
                tb.addOnLayoutChangeListener(listener)
                attachedToolbar = tb
                toolbarLayoutListener = listener
            }
        } else {
            rv.topPadding = WarmPaperUi.dp(rv.context, 8f)
        }

    }

    /** 列表往上滚了多少。第一行已经滚出去就不用再算，反正标题早看不见了 */
    private fun scrolledPx(rv: RecyclerView): Int {
        val lm = rv.layoutManager as? LinearLayoutManager ?: return 0
        // 按位置找，不能拿第 0 个子视图：有几行正在收起时，那可能是快消失的某一行，标题会跟着跑到屏幕底部
        val first = lm.findViewByPosition(0)
            ?: return if (lm.findFirstVisibleItemPosition() > 0) Int.MAX_VALUE / 2 else 0
        return rv.paddingTop - lm.getDecoratedTop(first)
    }

    /** 页面开头的大标题，跟着内容一起滚走 */
    private fun addLargeTitle(rv: RecyclerView): TextView? {
        val frame = rv.parent as? ViewGroup ?: return null
        val label = runCatching { findNavController().currentDestination?.label }.getOrNull()
        if (label.isNullOrBlank()) return null
        return TextView(rv.context).apply {
            text = label
            WarmPaperUi.applyTitle(this, 30f)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO // 顶栏已经念过一遍
            val side = WarmPaperUi.dp(context, 20f)
            setPadding(side, 0, side, 0)
            frame.addView(this, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, WarmPaperUi.dp(context, LARGE_TITLE_DP)))
        }
    }

    /** 开关轻轻振一下，和系统设置一样；系统里关了触感就不振 */
    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference is TwoStatePreference) {
            listView?.performHapticFeedback(
                when {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> HapticFeedbackConstants.CLOCK_TICK
                    preference.isChecked -> HapticFeedbackConstants.TOGGLE_ON
                    else -> HapticFeedbackConstants.TOGGLE_OFF
                }
            )
        }
        return super.onPreferenceTreeClick(preference)
    }

    private companion object {
        const val LARGE_TITLE_DP = 52f
    }

    /** 样式跟着每次绑定走：开关、摘要变化会重新绑定整行，只在进屏时设一次的话颜色会被系统默认值盖掉 */
    override fun onCreateAdapter(preferenceScreen: androidx.preference.PreferenceScreen): RecyclerView.Adapter<*> =
        object : PreferenceGroupAdapter(preferenceScreen) {
            override fun onBindViewHolder(holder: androidx.preference.PreferenceViewHolder, position: Int) {
                super.onBindViewHolder(holder, position)
                styleRow(holder.itemView, getItem(position))
            }
        }

    @CallSuper
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setDivider(null)
        preferenceScreen?.let { applyNotes(it) }
        listView?.post {
            preferenceScreen?.let { applyNotes(it) }
            maybeRunHighlight()
        }
    }

    override fun onDestroyView() {
        highlightRunnable?.let { listView?.removeCallbacks(it) }
        highlightRunnable = null
        highlightAnimator?.cancel()
        highlightAnimator = null
        activeHighlightKey = null
        highlightProgress = 0f
        toolbarLayoutListener?.let { attachedToolbar?.removeOnLayoutChangeListener(it) }
        toolbarLayoutListener = null
        // 新页面先建好、旧页面后拆：顶栏已经归新页面管了，就别去动它
        attachedToolbar?.takeIf { it.getTag(R.id.ifb_toolbar_owner) === this }?.let {
            it.setTag(R.id.ifb_toolbar_owner, null)
            WarmPaperUi.setToolbarScroll(it, 0)
        }
        attachedToolbar = null
        super.onDestroyView()
    }

    private fun maybeRunHighlight() {
        if (appliedHighlight || !isAdded) return
        val targetKey = highlightTargetKey()?.takeIf { it.isNotEmpty() } ?: return
        val rv = listView ?: return
        val adapter = rv.adapter as? PreferenceGroupAdapter ?: return
        val targetPos = (0 until adapter.itemCount).firstOrNull { pos ->
            adapter.getItem(pos)?.key == targetKey
        } ?: return
        appliedHighlight = true
        activeHighlightKey = targetKey
        highlightProgress = 1f

        val offset = ((rv.height - rv.paddingTop - rv.paddingBottom) / 3)
            .coerceAtLeast(WarmPaperUi.dp(rv.context, 48f))
        (rv.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(targetPos, offset)
            ?: scrollToPreference(targetKey)
        rv.invalidateItemDecorations()

        val fade = Runnable {
            highlightAnimator?.cancel()
            highlightAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 600L
                addUpdateListener { anim ->
                    highlightProgress = anim.animatedValue as Float
                    rv.invalidateItemDecorations()
                    if (highlightProgress <= 0f) {
                        activeHighlightKey = null
                    }
                }
                start()
            }
        }
        highlightRunnable = fade
        rv.postDelayed(fade, 1300L)
    }

    override fun setPreferenceScreen(preferenceScreen: androidx.preference.PreferenceScreen?) {
        super.setPreferenceScreen(preferenceScreen)
        preferenceScreen?.let { applyNotes(it) }
    }

    private fun styleRow(view: View, item: Preference?) {
        val ctx = view.context
        val p = WarmPaperUi.palette(ctx)

        // 行会复用，先复原再决定要不要变灰。分组标题在系统里永远算「禁用」，不能跟着变灰
        view.alpha = if (item == null || item is PreferenceCategory || item.isEnabled) 1f else 0.45f

        if (item is PreferenceCategory) {
            view.background = null
            view.minimumHeight = WarmPaperUi.dp(ctx, 28f)
            // 系统分类标题自带一段外边距，和卡片间距叠在一起会空出一大块
            (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.topMargin = 0; it.bottomMargin = 0 }
            view.setPaddingRelative(
                WarmPaperUi.dp(ctx, 4f),
                WarmPaperUi.dp(ctx, 16f),
                WarmPaperUi.dp(ctx, 16f),
                WarmPaperUi.dp(ctx, 8f)
            )
            // 分类标题不给图标留位置，和下方卡片左边对齐
            hideIconFrame(view)
            (view.findViewById<TextView>(android.R.id.title)?.parent as? View)?.let {
                it.setPaddingRelative(0, 0, it.paddingEnd, 0)
                (it.layoutParams as? ViewGroup.MarginLayoutParams)?.marginStart = 0
            }
            view.findViewById<TextView>(android.R.id.title)?.apply {
                typeface = WarmPaperUi.MEDIUM
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(p.brandInk)
                isSingleLine = false
            }
            return
        }

        // 自定义视图类偏好项（如 WebDAV 服务商分段胶囊）保留其自身布局内边距，只设透明背景
        val titleView = view.findViewById<TextView>(android.R.id.title)
        if (titleView == null) {
            view.setBackgroundColor(Color.TRANSPARENT)
            return
        }

        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = WarmPaperUi.dpf(ctx, WarmPaperUi.CARD_RADIUS_DP)
            setColor(Color.WHITE)
        }
        view.background = RippleDrawable(ColorStateList.valueOf(p.brandSoft), null, mask)
        view.minimumHeight = WarmPaperUi.dp(ctx, 60f)
        view.setPaddingRelative(
            WarmPaperUi.dp(ctx, 16f),
            WarmPaperUi.dp(ctx, 12f),
            WarmPaperUi.dp(ctx, 16f),
            WarmPaperUi.dp(ctx, 12f)
        )

        // 去掉默认布局里文字区上下各 16dp 的留白，行高回到约 60dp（规范最小 52）
        (titleView.parent as? View)?.let { it.setPadding(it.paddingLeft, 0, it.paddingRight, 0) }
        titleView.apply {
            setTextColor(p.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = WarmPaperUi.MEDIUM
            isSingleLine = false
            maxLines = 3
        }
        view.findViewById<android.widget.ImageView>(android.R.id.icon)?.imageTintList =
            android.content.res.ColorStateList.valueOf(p.textSecondary)
        view.findViewById<TextView>(android.R.id.summary)?.apply {
            setTextColor(p.muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(0f, 1.2f)
            if (paddingTop == 0) setPadding(paddingLeft, WarmPaperUi.dp(ctx, 3f), paddingRight, paddingBottom)
            maxLines = 6
            isVerticalScrollBarEnabled = false
        }
        view.findViewById<View>(android.R.id.widget_frame)?.let { styleSwitchesRecursively(it) }
    }

    private fun hideIconFrame(row: View) {
        val ids = listOf(
            android.R.id.icon_frame,
            row.resources.getIdentifier("icon_frame", "id", row.context.packageName)
        ).filter { it != 0 }
        ids.forEach { id -> row.findViewById<View>(id)?.visibility = View.GONE }
    }

    private fun styleSwitchesRecursively(v: View) {
        if (v is CompoundButton) {
            WarmPaperUi.styleSwitch(v)
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) styleSwitchesRecursively(v.getChildAt(i))
        }
    }

    private fun applyNotes(group: PreferenceGroup) {
        for (i in 0 until group.preferenceCount) {
            val p = group.getPreference(i)
            if (p is PreferenceGroup) {
                applyNotes(p)
                continue
            }
            val note = SettingNotes.lookup(p) ?: continue
            if (p.extras.getBoolean("ifb_noted")) continue
            p.extras.putBoolean("ifb_noted", true)
            val old = p.summaryProvider
            if (old != null) {
                @Suppress("UNCHECKED_CAST")
                val prov = old as Preference.SummaryProvider<Preference>
                p.summaryProvider = Preference.SummaryProvider<Preference> { pref ->
                    val v = prov.provideSummary(pref)?.toString()?.trim()
                    when {
                        v.isNullOrEmpty() -> note
                        v.contains(note) -> v
                        else -> withValue(pref.context, v, note)
                    }
                }
            } else {
                val s = p.summary?.toString()?.trim()
                // 已有自定义摘要时不再叠加大段重复解释，保持界面清爽
                if (s.isNullOrEmpty()) p.summary = note
            }
        }
    }

    /** 现在选的是什么用正文的颜色单独一行，说明在下面：扫一眼就能找到当前值 */
    private fun withValue(ctx: android.content.Context, value: String, note: String): CharSequence =
        SpannableStringBuilder(value).apply {
            setSpan(ForegroundColorSpan(WarmPaperUi.palette(ctx).text), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(if (value.length + note.length <= 20) " · " else "\n").append(note)
        }

    /** 将相邻设置项合并成圆角卡片，并支持搜索高亮叠加 */
    private class WarmCardDecoration(
        list: RecyclerView,
        private val highlightKeyProvider: () -> String?,
        private val highlightAlphaProvider: () -> Float
    ) : RecyclerView.ItemDecoration() {
        private val ctx = list.context
        private val p get() = WarmPaperUi.palette(ctx) // 换主色后要拿到新的
        private val dark = WarmPaperUi.isDark(ctx)
        private val density = list.resources.displayMetrics.density
        private val side = (16f * density).toInt()
        private val radius = WarmPaperUi.CARD_RADIUS_DP * density
        private val dividerInset = 16f * density
        private val highlightFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val highlightStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, 1.4f * density)
        }
        private val highlightRect = RectF()

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = p.cardBg
        }
        private val dividerPaint = Paint().apply {
            strokeWidth = maxOf(1f, 0.75f * density)
            color = p.divider
        }
        private val rect = RectF()

        private fun isCategory(parent: RecyclerView, pos: Int): Boolean {
            val adapter = parent.adapter as? PreferenceGroupAdapter ?: return false
            if (pos < 0 || pos >= adapter.itemCount) return true
            return adapter.getItem(pos) is PreferenceCategory
        }

        override fun getItemOffsets(
            outRect: Rect,
            view: View,
            parent: RecyclerView,
            state: RecyclerView.State
        ) {
            val pos = parent.getChildAdapterPosition(view)
            if (pos == RecyclerView.NO_POSITION) return
            outRect.left = side
            outRect.right = side
            if (isCategory(parent, pos)) {
                outRect.top = (6 * density).toInt()
                outRect.bottom = 0
            } else {
                if (pos == 0) outRect.top = (4 * density).toInt()
                if (isCategory(parent, pos + 1)) outRect.bottom = (8 * density).toInt()
            }
        }

        override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
            var top = Float.NaN
            var bottom = 0f
            val dividers = mutableListOf<Float>()
            for (i in 0 until parent.childCount) {
                val child = parent.getChildAt(i)
                val pos = parent.getChildAdapterPosition(child)
                if (pos == RecyclerView.NO_POSITION) continue
                if (isCategory(parent, pos)) {
                    if (!top.isNaN()) {
                        drawCard(c, parent, top, bottom, dividers)
                        dividers.clear()
                    }
                    top = Float.NaN
                    continue
                }
                val t = child.top + child.translationY
                val b = child.bottom + child.translationY
                if (top.isNaN()) top = t
                bottom = b
                if (!isCategory(parent, pos + 1)) {
                    dividers += b
                } else {
                    drawCard(c, parent, top, bottom, dividers)
                    dividers.clear()
                    top = Float.NaN
                }
            }
            if (!top.isNaN()) drawCard(c, parent, top, bottom, dividers)
        }

        private fun drawCard(
            c: Canvas,
            parent: RecyclerView,
            top: Float,
            bottom: Float,
            dividers: List<Float>
        ) {
            val left = (parent.paddingLeft + side).toFloat()
            val right = (parent.width - parent.paddingRight - side).toFloat()
            rect.set(left, top, right, bottom)
            c.drawRoundRect(rect, radius, radius, fillPaint)

            val x1 = left + dividerInset
            val x2 = right - dividerInset
            for (y in dividers) {
                c.drawLine(x1, y, x2, y, dividerPaint)
            }
        }

        override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
            val targetKey = highlightKeyProvider() ?: return
            val progress = highlightAlphaProvider()
            if (progress <= 0f) return
            val adapter = parent.adapter as? PreferenceGroupAdapter ?: return
            val fillAlpha = ((if (dark) 92f else 62f) * progress).toInt().coerceIn(0, 255)
            val strokeAlpha = ((if (dark) 190f else 155f) * progress).toInt().coerceIn(0, 255)
            highlightFillPaint.color = ColorUtils.setAlphaComponent(p.brand, fillAlpha)
            highlightStrokePaint.color = ColorUtils.setAlphaComponent(p.brand, strokeAlpha)
            val inset = 2f * density
            val r = 10f * density
            for (i in 0 until parent.childCount) {
                val child = parent.getChildAt(i)
                val pos = parent.getChildAdapterPosition(child)
                if (pos !in 0 until adapter.itemCount) continue
                if (adapter.getItem(pos)?.key != targetKey) continue
                highlightRect.set(
                    side + inset,
                    child.top + child.translationY + inset,
                    parent.width - side - inset,
                    child.bottom + child.translationY - inset
                )
                c.drawRoundRect(highlightRect, r, r, highlightFillPaint)
                c.drawRoundRect(highlightRect, r, r, highlightStrokePaint)
            }
        }
    }
}
