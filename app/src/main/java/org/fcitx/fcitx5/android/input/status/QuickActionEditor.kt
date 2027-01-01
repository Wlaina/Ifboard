/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.status

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.bar.ToolbarEndButton
import org.fcitx.fcitx5.android.input.status.QuickActionCatalog.Item
import splitties.dimensions.dp
import splitties.resources.drawable

/**
 * 编辑菜单栏与磁贴（Gboard 式），键盘里和设置里用的是同一个：
 * - 三个区：菜单栏（最多 [QuickActionLayout.maxToolbar] 个）、磁贴、已隐藏；
 * - 菜单栏最右边固定的语音输入 / 收起键盘用淡色画出来，不能拖，下面有一句话带去设置里改；选了「无」就都没有；
 * - 长按拖动可排序，也可以拖过分区标题移到别的区；
 * - 轻点：菜单栏 → 磁贴、磁贴 → 菜单栏（满了提示）、已隐藏 → 磁贴；
 * - 每次改动立即保存，菜单栏马上跟着变。
 */
class QuickActionEditor(
    private val context: Context,
    private val palette: Colors,
    private val openEndButtonSetting: () -> Unit
) {

    /** @param tile 按钮和磁贴的底色 @param accent 「恢复默认布局」的字色和描边 */
    data class Colors(
        val text: Int, val muted: Int, val tile: Int, val accent: Int, val typeface: Typeface?, val sectionSize: Float
    )

    private sealed class Row {
        data class Header(val section: Int, val text: String, val hint: String) : Row()

        /** @param button 画成圆按钮还是磁贴。拖动途中不变，换了样子列表会换掉整个视图，拖动就断了 */
        class Entry(val item: Item, var button: Boolean) : Row()
        /** 固定在菜单栏最右边的按钮，和说它在哪里改的那句话 */
        data class Pinned(val button: ToolbarEndButton) : Row()
        data class PinnedNote(val button: ToolbarEndButton) : Row()
        data object Footer : Row()
    }

    private val rows = mutableListOf<Row>()
    private var available: Set<String> = emptySet()

    private fun sectionOf(position: Int): Int {
        var section = SECTION_TOOLBAR
        for (i in 0..position.coerceAtMost(rows.size - 1)) (rows[i] as? Row.Header)?.let { section = it.section }
        return section
    }

    private fun countIn(section: Int) = rows.indices.count { rows[it] is Row.Entry && sectionOf(it) == section }

    @SuppressLint("NotifyDataSetChanged")
    fun load() {
        val all = QuickActionCatalog.editorItems(context)
        available = all.keys.toSet()
        val layout = QuickActionLayout.resolve(all.keys.toList())
        fun put(keys: List<String>, button: Boolean = false) =
            keys.forEach { k -> all[k]?.let { rows.add(Row.Entry(it, button)) } }
        rows.clear()
        rows.add(Row.Header(SECTION_TOOLBAR, "菜单栏", "最多 ${QuickActionLayout.maxToolbar} 个 · 点击移至磁贴，长按拖动排序"))
        put(layout.toolbar, button = true)
        val end = AppPrefs.getInstance().keyboard.toolbarEndButton.getValue()
        if (end != ToolbarEndButton.None) {
            rows.add(Row.Pinned(end))
            rows.add(Row.PinnedNote(end))
        }
        rows.add(Row.Header(SECTION_TILES, "磁贴", "点击移至菜单栏 · 长按拖至底部隐藏"))
        put(layout.tiles)
        rows.add(Row.Header(SECTION_HIDDEN, "已隐藏", "点击恢复至磁贴"))
        put(layout.hidden)
        rows.add(Row.Footer)
        adapter.notifyDataSetChanged()
    }

    private fun save() {
        val keys = List(3) { mutableListOf<String>() }
        rows.forEachIndexed { i, r -> if (r is Row.Entry) keys[sectionOf(i)].add(r.item.key) }
        QuickActionLayout.save(
            QuickActionLayout.Layout(keys[SECTION_TOOLBAR], keys[SECTION_TILES], keys[SECTION_HIDDEN]), available
        )
    }

    private fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    /** 轻点：在分区之间移动 */
    private fun onTap(position: Int) {
        val row = rows.getOrNull(position) as? Row.Entry ?: return
        val toToolbar = sectionOf(position) == SECTION_TILES
        if (toToolbar && countIn(SECTION_TOOLBAR) >= QuickActionLayout.maxToolbar) {
            return toast(full())
        }
        rows.removeAt(position)
        val tiles = rows.indexOfFirst { it is Row.Header && it.section == SECTION_TILES }
        // 进菜单栏排在最后，进磁贴排在最前
        val to = if (toToolbar) toolbarEnd() else tiles + 1
        rows.add(to, row)
        row.button = toToolbar
        // 菜单栏那一行已经滚出去了，看不到它去了哪
        val top = (view.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
        if (top > tiles) toast("「${row.item.label}」已移到${if (toToolbar) "菜单栏" else "磁贴最前面"}")
        adapter.notifyItemMoved(position, to)
        adapter.notifyItemChanged(to) // 两边的样子不一样
        save()
    }

    /** 菜单栏最后一个按钮的后面；有固定的按钮就排在它前面 */
    private fun toolbarEnd() = rows.indexOfFirst { it is Row.Pinned || it is Row.Header && it.section == SECTION_TILES }

    private inner class Holder(val root: View, val icon: ImageView? = null, val label: TextView? = null) :
        RecyclerView.ViewHolder(root)

    private val adapter = object : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = rows.size

        override fun getItemViewType(position: Int) = when (val row = rows[position]) {
            is Row.Header -> TYPE_HEADER
            is Row.Pinned -> TYPE_PINNED
            is Row.PinnedNote -> TYPE_PINNED_NOTE
            Row.Footer -> TYPE_FOOTER
            is Row.Entry -> if (row.button) TYPE_TOOLBAR else TYPE_TILE
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = when (viewType) {
            TYPE_HEADER -> Holder(header())
            TYPE_FOOTER -> Holder(footer())
            TYPE_TOOLBAR -> toolbarCell()
            TYPE_PINNED -> pinnedCell()
            TYPE_PINNED_NOTE -> Holder(pinnedNote())
            else -> tileCell()
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            when (val r = rows[position]) {
                is Row.Header -> (holder.root as LinearLayout).let {
                    (it.getChildAt(0) as TextView).text = r.text
                    (it.getChildAt(1) as TextView).text = r.hint
                }
                is Row.Pinned -> {
                    val name = context.getString(r.button.stringRes)
                    holder.icon?.setImageResource(if (r.button == ToolbarEndButton.Voice) R.drawable.ic_gb_mic else R.drawable.ic_ifb_hide_keyboard)
                    holder.label?.text = name
                    holder.root.contentDescription = "$name，固定在最右边"
                }
                is Row.PinnedNote -> (holder.root as TextView).text = SpannableStringBuilder()
                    .append("最右边固定的是「${context.getString(r.button.stringRes)}」，更换或取消固定：")
                    .append(TO_SETTINGS, ForegroundColorSpan(palette.accent), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Row.Footer -> {}
                is Row.Entry -> {
                    holder.icon?.setImageDrawable(imageOf(r.item))
                    holder.label?.text = r.item.label
                    holder.root.contentDescription = r.item.label
                    holder.root.alpha = if (sectionOf(position) == SECTION_HIDDEN) 0.45f else 1f
                    holder.root.setOnClickListener {
                        val pos = holder.bindingAdapterPosition
                        if (pos != RecyclerView.NO_POSITION) onTap(pos)
                    }
                }
            }
        }
    }

    private fun imageOf(item: Item): Drawable? =
        if (item.icon == 0) GlyphDrawable(item.glyph, context.resources.displayMetrics.density)
        else context.drawable(item.icon)?.mutate()

    private fun text(size: Float, color: Int) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        palette.typeface?.let { typeface = it }
    }

    private fun icon(pad: Int) = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(pad, pad, pad, pad)
        imageTintList = ColorStateList.valueOf(palette.text)
    }

    private fun fullWidth(height: Int) = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)

    private fun header() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), dp(14), dp(8), dp(8))
        addView(text(palette.sectionSize, palette.text).apply { typeface = Typeface.create(typeface, Typeface.BOLD) })
        addView(text(palette.sectionSize - 2, palette.muted), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        layoutParams = fullWidth(ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun footer() = text(14f, palette.accent).apply {
        text = "恢复默认布局"
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            cornerRadius = dp(22f)
            setStroke(dp(1), palette.accent and 0xffffff or (0x80 shl 24))
        }
        setOnClickListener {
            QuickActionLayout.reset()
            load()
            toast("已恢复默认布局")
        }
        layoutParams = fullWidth(dp(44)).apply {
            topMargin = dp(16); bottomMargin = dp(8); leftMargin = dp(60); rightMargin = dp(60)
        }
    }

    private fun toolbarCell(): Holder {
        val icon = icon(context.dp(10)).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.tile)
            }
        }
        // 一排七格，窄一些的手机上五个字的名字放不下，等比缩小
        val label = AutoScaleTextView(context).apply {
            scaleMode = AutoScaleTextView.Mode.Proportional
            textSize = 11f
            setTextColor(palette.text)
            palette.typeface?.let { typeface = it }
            gravity = Gravity.CENTER
            isSingleLine = true
        }
        return Holder(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(4), dp(2), dp(4))
            addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            layoutParams = fullWidth(ViewGroup.LayoutParams.WRAP_CONTENT)
        }, icon, label)
    }

    /** 样子和旁边的按钮一样，淡一些；不管菜单栏放了几个，都靠最右边 */
    private fun pinnedCell(): Holder {
        val cell = toolbarCell()
        val slot = object : FrameLayout(context) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                cell.root.layoutParams.width =
                    (view.width - view.paddingLeft - view.paddingRight).coerceAtLeast(0) * toolbarSpan / SPANS
                super.onMeasure(widthSpec, heightSpec)
            }
        }
        cell.root.alpha = 0.4f
        slot.addView(cell.root, FrameLayout.LayoutParams(0, -2, Gravity.END))
        slot.layoutParams = fullWidth(ViewGroup.LayoutParams.WRAP_CONTENT)
        slot.setOnClickListener { openEndButtonSetting() }
        return Holder(slot, cell.icon, cell.label)
    }

    private fun pinnedNote() = text(palette.sectionSize - 2, palette.muted).apply {
        setPadding(dp(8), dp(8), dp(8), dp(8))
        setOnClickListener { openEndButtonSetting() }
        layoutParams = fullWidth(ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun tileCell(): Holder {
        val icon = icon(0)
        val pill = TilePill(context, icon, 22, 14, palette.typeface).apply {
            label.setTextColor(palette.text)
            background = GradientDrawable().apply {
                cornerRadius = dp(26f)
                setColor(palette.tile)
            }
        }
        return Holder(FrameLayout(context).apply {
            setPadding(dp(5), dp(5), dp(5), dp(5))
            addView(pill, FrameLayout.LayoutParams(-1, dp(52)))
            layoutParams = fullWidth(dp(62))
        }, icon, pill.label)
    }

    private var dragged: Row.Entry? = null
    private var dragStart = -1
    private var minDragY = 0f
    private var handledDrop = false
    private val dropHeight = context.dp(44)
    private val dropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f * context.resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
        typeface = palette.typeface
    }

    // 隐藏区固定在可见底边。列表再长、已隐藏列表为空时也能直接放下。
    private fun dropBottom(rv: RecyclerView) = rv.height - rv.paddingBottom
    private fun overHide(rv: RecyclerView) = dragged != null &&
        fingerX >= 0 && fingerX < rv.width &&
        fingerY >= dropBottom(rv) - dropHeight && fingerY >= minDragY + context.dp(8)

    private val dragHelper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
        private var moved = false
        private var full = false

        // 圆按钮和磁贴大小差很多，默认要整个盖过去才换位置；改成手指在哪一格就去哪一格
        override fun getBoundingBoxMargin() = context.dp(200)

        override fun getMoveThreshold(viewHolder: RecyclerView.ViewHolder) = 0f

        override fun chooseDropTarget(
            selected: RecyclerView.ViewHolder, dropTargets: List<RecyclerView.ViewHolder>, curX: Int, curY: Int
        ): RecyclerView.ViewHolder? = dropTargets.firstOrNull {
            val v = it.itemView
            if (fingerY < v.top || fingerY >= v.bottom || fingerX < v.left || fingerX >= v.right) return@firstOrNull false
            // 标题要过了中线才算越过，不然会在两个分区之间来回跳
            if (it.itemViewType != TYPE_HEADER) return@firstOrNull true
            val below = fingerY > (v.top + v.bottom) / 2f
            below == it.bindingAdapterPosition > selected.bindingAdapterPosition
        }

        override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
            if (rows.getOrNull(vh.bindingAdapterPosition) !is Row.Entry) return 0
            return makeMovementFlags(
                ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0
            )
        }

        // GridLayoutManager 默认会按目标行重新定位列表，跨行拖动时与边缘自动滚动冲突。
        override fun onMoved(
            recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, fromPos: Int,
            target: RecyclerView.ViewHolder, toPos: Int, x: Int, y: Int
        ) = Unit

        override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            if (overHide(rv)) return false
            val from = vh.bindingAdapterPosition
            // 不能移到第一个标题之前，也不能移到「恢复默认」之后
            val over = target.bindingAdapterPosition
            if (from !in rows.indices || over !in 1 until rows.size || rows[over] == Row.Footer) return false
            val pinned = rows.indexOfFirst { it is Row.Pinned }
            // 固定的按钮一直在最右边：从下面拖上来的排到它前面，菜单栏里的拖不过它
            val to = if (pinned >= 0 && from > pinned && over in pinned..pinned + 2) pinned else over
            if (rows[to] is Row.PinnedNote || rows[to] is Row.Pinned && from < to) return false
            val fromSection = sectionOf(from)
            rows.add(to, rows.removeAt(from))
            // 菜单栏超过上限就撤回这一步
            if (fromSection != SECTION_TOOLBAR && countIn(SECTION_TOOLBAR) > QuickActionLayout.maxToolbar) {
                rows.add(from, rows.removeAt(to))
                full = true
                return false
            }
            adapter.notifyItemMoved(from, to)
            moved = true
            full = false
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState != ItemTouchHelper.ACTION_STATE_DRAG) {
                dragged = null
                view.invalidate()
                return
            }
            dragStart = viewHolder?.bindingAdapterPosition ?: -1
            dragged = rows.getOrNull(dragStart) as? Row.Entry
            minDragY = fingerY
            handledDrop = false
            view.invalidate()
            moved = false
            full = false
            viewHolder?.itemView?.apply {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                animate().scaleX(1.08f).scaleY(1.08f).setDuration(120).start()
            }
        }

        @SuppressLint("NotifyDataSetChanged")
        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            if (full && !handledDrop) toast(full())
            if (!moved && !handledDrop) return
            moved = false
            // 跨区移动后条目的样子（圆钮 / 磁贴）和占位宽度都要变，整体刷新一次
            recyclerView.post {
                rows.forEachIndexed { i, r -> if (r is Row.Entry) r.button = sectionOf(i) == SECTION_TOOLBAR }
                adapter.notifyDataSetChanged()
            }
            if (!handledDrop) save()
        }
    })

    private var fingerX = 0f
    private var fingerY = 0f

    /** 一个按钮、一个磁贴各占几格，按这块地方实际多宽来定：设置页横屏时只有右边一半 */
    private var toolbarSpan = SPANS / 7
    private var tileSpan = SPANS / 2

    val view: RecyclerView = object : RecyclerView(context) {
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (dragged == null) return
            val active = overHide(this)
            val bottom = dropBottom(this).toFloat()
            val top = bottom - dropHeight
            val radius = dropHeight / 2f
            dropPaint.color = if (active) palette.accent else palette.tile
            canvas.drawRoundRect(paddingLeft.toFloat(), top, (width - paddingRight).toFloat(),
                bottom, radius, radius, dropPaint)
            dropPaint.color = if (active) {
                if (androidx.core.graphics.ColorUtils.calculateLuminance(palette.accent) > 0.18) android.graphics.Color.BLACK
                else android.graphics.Color.WHITE
            } else palette.text
            canvas.drawText(if (active) "松开隐藏" else "拖至此处隐藏", width / 2f,
                (top + bottom - dropPaint.ascent() - dropPaint.descent()) / 2f, dropPaint)
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val widthDp = MeasureSpec.getSize(widthSpec) / resources.displayMetrics.density
            toolbarSpan = if (widthDp >= 600) SPANS / 12 else SPANS / 7
            tileSpan = if (widthDp >= 720) SPANS / 4 else if (widthDp >= 480) SPANS / 3 else SPANS / 2
            super.onMeasure(widthSpec, heightSpec)
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            fingerX = ev.x
            fingerY = ev.y
            val entry = dragged
            if (entry != null) {
                minDragY = minOf(minDragY, fingerY)
                invalidate()
                // ItemTouchHelper 在 UP 时会清空选中项，先记下落点；取消手势还原原位。
                val hide = ev.actionMasked == MotionEvent.ACTION_UP && overHide(this)
                val cancel = ev.actionMasked == MotionEvent.ACTION_CANCEL
                if (!hide && !cancel) return super.dispatchTouchEvent(ev)
                val from = rows.indexOf(entry)
                handledDrop = true
                val to = if (cancel) dragStart else rows.lastIndex - 1 // Footer 之前
                if (from >= 0 && to in 1 until rows.lastIndex && from != to) {
                    rows.add(to, rows.removeAt(from))
                    this@QuickActionEditor.adapter.notifyItemMoved(from, to)
                }
                if (hide && from >= 0) {
                    save()
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    toast("已隐藏「${entry.item.label}」")
                }
            }
            return super.dispatchTouchEvent(ev)
        }
    }.apply {
        layoutManager = GridLayoutManager(context, SPANS).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = when {
                    // 占满这一排剩下的地方
                    rows.getOrNull(position) is Row.Pinned -> SPANS - (position - 1) * toolbarSpan % SPANS
                    rows.getOrNull(position) !is Row.Entry -> SPANS
                    sectionOf(position) == SECTION_TOOLBAR -> toolbarSpan
                    else -> tileSpan
                }
            }
        }
        adapter = this@QuickActionEditor.adapter
        if (AppPrefs.getInstance().advanced.disableAnimation.getValue()) itemAnimator = null
        clipToPadding = false
        dragHelper.attachToRecyclerView(this)
    }

    companion object {
        private fun full() = "菜单栏最多放 ${QuickActionLayout.maxToolbar} 个，先移走一个"

        /** 字与字之间放了不许换行的记号（U+2060、U+00A0），一行放不下就整个挪到下一行，不从中间断开 */
        private const val TO_SETTINGS = "去\u2060设\u2060置\u00A0›"
        /** 7 和 12 都除得尽 */
        private const val SPANS = 84
        private const val SECTION_TOOLBAR = 0
        private const val SECTION_TILES = 1
        private const val SECTION_HIDDEN = 2
        private const val TYPE_HEADER = 0
        private const val TYPE_FOOTER = 1
        private const val TYPE_TOOLBAR = 2
        private const val TYPE_TILE = 3
        private const val TYPE_PINNED = 4
        private const val TYPE_PINNED_NOTE = 5
    }
}
