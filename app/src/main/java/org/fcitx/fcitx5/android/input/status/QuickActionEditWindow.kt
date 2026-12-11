/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.status

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.Action
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.GboardFont
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.alpha
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import splitties.resources.drawable
import splitties.views.backgroundColor
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.recyclerview.recyclerView

/**
 * 「编辑菜单栏与磁贴」（Gboard 式）：
 * - 三个区：菜单栏（最多 6 个）、磁贴、已隐藏；
 * - 长按拖动可排序，也可以拖过分区标题移到别的区；
 * - 轻点：菜单栏 → 磁贴、磁贴 → 菜单栏（满了提示）、已隐藏 → 磁贴；
 * - 每次改动立即保存，菜单栏马上跟着变。
 */
class QuickActionEditWindow : InputWindow.ExtendedInputWindow<QuickActionEditWindow>(),
    InputBroadcastReceiver {

    private val theme by manager.theme()
    private val windowManager: InputWindowManager by manager.must()
    private val quickActions: QuickActionComponent by manager.must()

    private val keyBorder by ThemeManager.prefs.keyBorder

    override val title = "编辑菜单栏与磁贴"

    private sealed class Row {
        data class Header(val section: Int, val text: String, val hint: String) : Row()
        data class Item(val entry: StatusAreaEntry) : Row()
        object Footer : Row()
    }

    private val rows = mutableListOf<Row>()
    private var entries: Map<String, StatusAreaEntry> = emptyMap()

    private fun sectionOf(position: Int): Int {
        var section = SECTION_TOOLBAR
        for (i in 0..position.coerceAtMost(rows.size - 1)) {
            val r = rows[i]
            if (r is Row.Header) section = r.section
        }
        return section
    }

    private fun countIn(section: Int) = rows.indices.count { rows[it] is Row.Item && sectionOf(it) == section }

    private fun load(actions: Array<Action>) {
        val all = quickActions.allEntries(actions)
        entries = all
        val layout = QuickActionLayout.resolve(all.keys.toList())
        rows.clear()
        rows.add(Row.Header(SECTION_TOOLBAR, "菜单栏", "最多 ${QuickActionLayout.MAX_TOOLBAR} 个 · 轻点移到磁贴"))
        layout.toolbar.forEach { k -> all[k]?.let { rows.add(Row.Item(it)) } }
        rows.add(Row.Header(SECTION_TILES, "磁贴", "轻点移到菜单栏 · 拖到下方隐藏"))
        layout.tiles.forEach { k -> all[k]?.let { rows.add(Row.Item(it)) } }
        rows.add(Row.Header(SECTION_HIDDEN, "已隐藏", "不在菜单栏和磁贴里显示 · 轻点恢复"))
        layout.hidden.forEach { k -> all[k]?.let { rows.add(Row.Item(it)) } }
        rows.add(Row.Footer)
    }

    private fun save() {
        val toolbar = mutableListOf<String>()
        val tiles = mutableListOf<String>()
        val hidden = mutableListOf<String>()
        rows.forEachIndexed { i, r ->
            if (r is Row.Item) when (sectionOf(i)) {
                SECTION_TOOLBAR -> toolbar.add(r.entry.orderKey)
                SECTION_TILES -> tiles.add(r.entry.orderKey)
                else -> hidden.add(r.entry.orderKey)
            }
        }
        QuickActionLayout.save(QuickActionLayout.Layout(toolbar, tiles, hidden))
    }

    private fun headerIndex(section: Int) = rows.indexOfFirst { it is Row.Header && it.section == section }

    /** 轻点：在分区之间移动 */
    @SuppressLint("NotifyDataSetChanged")
    private fun onItemTap(position: Int) {
        val row = rows.getOrNull(position) as? Row.Item ?: return
        val target = when (sectionOf(position)) {
            SECTION_TOOLBAR -> SECTION_TILES
            SECTION_TILES -> {
                if (countIn(SECTION_TOOLBAR) >= QuickActionLayout.MAX_TOOLBAR) {
                    Toast.makeText(context, "菜单栏最多放 ${QuickActionLayout.MAX_TOOLBAR} 个，先移走一个", Toast.LENGTH_SHORT).show()
                    return
                }
                SECTION_TOOLBAR
            }
            else -> SECTION_TILES
        }
        rows.removeAt(position)
        val insertAt = when (target) {
            // 移进菜单栏：放在菜单栏末尾（磁贴标题之前）
            SECTION_TOOLBAR -> headerIndex(SECTION_TILES)
            // 移进磁贴：放在磁贴最前面
            else -> headerIndex(SECTION_TILES) + 1
        }
        rows.add(insertAt, row)
        adapter.notifyDataSetChanged()
        save()
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun resetToDefault() {
        QuickActionLayout.reset()
        load(quickActions.cachedActions())
        adapter.notifyDataSetChanged()
        Toast.makeText(context, "已恢复默认布局", Toast.LENGTH_SHORT).show()
    }

    // ---------------------------------------------------------------- 视图

    private inner class Holder(val root: View, val tileUi: StatusAreaEntryUi? = null) : RecyclerView.ViewHolder(root)

    private val adapter = object : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = rows.size

        override fun getItemViewType(position: Int): Int = when (val r = rows[position]) {
            is Row.Header -> TYPE_HEADER
            Row.Footer -> TYPE_FOOTER
            is Row.Item -> if (sectionOf(position) == SECTION_TOOLBAR) TYPE_TOOLBAR else TYPE_TILE
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = when (viewType) {
            TYPE_HEADER -> Holder(createHeader())
            TYPE_FOOTER -> Holder(createFooter())
            TYPE_TOOLBAR -> Holder(createToolbarCell())
            else -> StatusAreaEntryUi(context, theme).let { Holder(it.root, it) }
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            when (val r = rows[position]) {
                is Row.Header -> {
                    val box = holder.root as LinearLayout
                    (box.getChildAt(0) as TextView).text = r.text
                    (box.getChildAt(1) as TextView).text = r.hint
                }
                Row.Footer -> {}
                is Row.Item -> {
                    val hidden = sectionOf(position) == SECTION_HIDDEN
                    if (holder.itemViewType == TYPE_TOOLBAR) {
                        bindToolbarCell(holder.root as LinearLayout, r.entry)
                    } else {
                        // 编辑时不显示开关状态，只看功能本身
                        holder.tileUi?.setEntry(inactive(r.entry))
                    }
                    holder.root.alpha = if (hidden) 0.45f else 1f
                    holder.root.setOnClickListener {
                        val pos = holder.bindingAdapterPosition
                        if (pos != RecyclerView.NO_POSITION) onItemTap(pos)
                    }
                }
            }
        }
    }

    private fun inactive(e: StatusAreaEntry): StatusAreaEntry = when (e) {
        is StatusAreaEntry.Android -> StatusAreaEntry.Android(e.label, e.icon, e.type, false)
        is StatusAreaEntry.Fcitx -> StatusAreaEntry.Fcitx(e.action, e.label, e.icon, false)
    }

    private fun createHeader(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(6))
        addView(TextView(context).apply {
            textSize = 15f
            setTextColor(theme.keyTextColor)
            GboardFont.get(context)?.let { typeface = android.graphics.Typeface.create(it, android.graphics.Typeface.BOLD) }
        })
        addView(TextView(context).apply {
            textSize = 12f
            setTextColor(theme.altKeyTextColor)
        })
        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun createFooter(): View = TextView(context).apply {
        text = "恢复默认布局"
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(theme.genericActiveBackgroundColor)
        background = GradientDrawable().apply {
            cornerRadius = dp(22f)
            setStroke(dp(1), theme.genericActiveBackgroundColor.alpha(0.5f))
        }
        setOnClickListener { resetToDefault() }
        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
            topMargin = dp(16); bottomMargin = dp(8); leftMargin = dp(60); rightMargin = dp(60)
        }
    }

    private fun createToolbarCell(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(4), 0, dp(4))
        addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(theme.keyBackgroundColor)
            }
            imageTintList = ColorStateList.valueOf(theme.keyTextColor)
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        addView(TextView(context).apply {
            textSize = 11f
            gravity = Gravity.CENTER
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(theme.keyTextColor)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(76))
    }

    private fun bindToolbarCell(cell: LinearLayout, entry: StatusAreaEntry) {
        val icon = cell.getChildAt(0) as ImageView
        val label = cell.getChildAt(1) as TextView
        icon.setImageDrawable(
            context.drawable(if (entry.icon != 0) entry.icon else R.drawable.ic_baseline_code_24)?.mutate()
        )
        label.text = entry.label
    }

    private val view by lazy {
        context.recyclerView {
            if (!keyBorder) backgroundColor = theme.barColor
            layoutManager = GridLayoutManager(context, SPANS).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int = when (rows.getOrNull(position)) {
                        is Row.Item -> if (sectionOf(position) == SECTION_TOOLBAR) 1 else SPANS / 2
                        else -> SPANS
                    }
                }
            }
            adapter = this@QuickActionEditWindow.adapter
            setPadding(dp(8), dp(4), dp(8), dp(8))
            clipToPadding = false
            dragHelper.attachToRecyclerView(this)
        }
    }

    private var dragMoved = false

    private val dragHelper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
        override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
            if (rows.getOrNull(vh.bindingAdapterPosition) !is Row.Item) return 0
            val dirs = ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
            return makeMovementFlags(dirs, 0)
        }

        override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            val from = vh.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from < 0 || to < 0) return false
            // 不能移到第一个标题之前，也不能移到「恢复默认」之后
            if (to == 0 || rows[to] == Row.Footer) return false
            val fromSection = sectionOf(from)
            rows.add(to, rows.removeAt(from))
            // 菜单栏超过上限就撤回这一步
            if (sectionOf(to) == SECTION_TOOLBAR && fromSection != SECTION_TOOLBAR &&
                countIn(SECTION_TOOLBAR) > QuickActionLayout.MAX_TOOLBAR
            ) {
                rows.add(from, rows.removeAt(to))
                return false
            }
            adapter.notifyItemMoved(from, to)
            dragMoved = true
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        override fun isLongPressDragEnabled() = true

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                dragMoved = false
                viewHolder?.itemView?.apply {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    animate().scaleX(1.08f).scaleY(1.08f).setDuration(120).start()
                }
            }
        }

        @SuppressLint("NotifyDataSetChanged")
        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            if (dragMoved) {
                dragMoved = false
                // 跨区移动后条目的样式（图标圆钮 / 磁贴）和占位宽度都要变，整体刷新一次
                recyclerView.post { adapter.notifyDataSetChanged() }
                save()
            }
        }
    })

    override fun onCreateView(): View = view

    private val doneButton by lazy {
        ToolButton(context, R.drawable.ic_gb_check, theme).apply {
            contentDescription = "完成"
            setOnClickListener { windowManager.attachWindow(StatusAreaWindow()) }
        }
    }

    private val barExtension by lazy {
        context.horizontalLayout {
            add(doneButton, lParams(dp(40), dp(40)))
        }
    }

    override fun onCreateBarExtension() = barExtension

    override val extendBehindNavBar = true

    override fun onBottomInsetChanged(bottomInset: Int) {
        view.setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(8) + bottomInset)
    }

    @SuppressLint("NotifyDataSetChanged")
    override fun onAttached() {
        load(quickActions.cachedActions())
        adapter.notifyDataSetChanged()
    }

    override fun onDetached() {}

    companion object {
        private const val SPANS = 6
        private const val SECTION_TOOLBAR = 0
        private const val SECTION_TILES = 1
        private const val SECTION_HIDDEN = 2
        private const val TYPE_HEADER = 0
        private const val TYPE_FOOTER = 1
        private const val TYPE_TOOLBAR = 2
        private const val TYPE_TILE = 3
    }
}
