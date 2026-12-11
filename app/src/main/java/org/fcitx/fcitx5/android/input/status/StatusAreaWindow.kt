/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.status

import android.content.Context
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.Action
import org.fcitx.fcitx5.android.core.SubtypeManager
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.editorinfo.EditorInfoWindow
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.AutoSpace
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.ClipSync as ClipSyncType
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.FloatingKeyboard
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.InputMethod
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.Keyboard
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.ReloadConfig
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type.ThemeList
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.DeviceUtil
import org.fcitx.fcitx5.android.utils.alpha
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import org.fcitx.fcitx5.android.utils.styledColorCompat
import splitties.views.backgroundColor
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.recyclerview.recyclerView
import splitties.views.recyclerview.gridLayoutManager

class StatusAreaWindow : InputWindow.ExtendedInputWindow<StatusAreaWindow>(),
    InputBroadcastReceiver {

    private val theme by manager.theme()
    private val windowManager: InputWindowManager by manager.must()
    private val quickActions: QuickActionComponent by manager.must()

    private val editorInfoInspector by AppPrefs.getInstance().internal.editorInfoInspector

    private var lastActions: Array<Action> = arrayOf()

    private val adapter: StatusAreaAdapter by lazy {
        object : StatusAreaAdapter() {
            override fun onItemClick(view: View, entry: StatusAreaEntry) {
                quickActions.perform(entry, view)
            }

            override val theme = this@StatusAreaWindow.theme
        }
    }

    private val keyBorder by ThemeManager.prefs.keyBorder

    private var bottomInset = 0

    override val extendBehindNavBar = true

    override fun onBottomInsetChanged(bottomInset: Int) {
        if (this.bottomInset == bottomInset) return
        this.bottomInset = bottomInset
        view.setPadding(context.dp(11), context.dp(10), context.dp(11), context.dp(10) + bottomInset)
    }

    val view by lazy {
        context.recyclerView {
            if (!keyBorder) {
                backgroundColor = theme.barColor
            }
            // Gboard style: two columns of pill tiles
            layoutManager = gridLayoutManager(2)
            adapter = this@StatusAreaWindow.adapter
            setPadding(dp(11), dp(10), dp(11), dp(10) + bottomInset)
            clipToPadding = false
            dragHelper.attachToRecyclerView(this)
        }
    }

    // 长按任意格子拖动即可自由排序，松手后记住顺序
    private val dragHelper by lazy {
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0
        ) {
            override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int =
                if (isEditTile(viewHolder.bindingAdapterPosition)) 0
                else super.getMovementFlags(recyclerView, viewHolder)

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                if (isEditTile(target.bindingAdapterPosition)) return false
                adapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    quickActions.dismissMenus()
                    viewHolder?.itemView?.apply {
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        animate().scaleX(1.06f).scaleY(1.06f).setDuration(120).start()
                    }
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                QuickActionLayout.saveTileOrder(adapter.entries.filterIndexed { i, _ -> !isEditTile(i) }.map { it.orderKey })
            }
        })
    }

    /** 按保存的布局只显示「磁贴」区的功能（菜单栏上的和隐藏的不在这里） */
    private fun refresh() {
        val all = quickActions.allEntries(lastActions)
        val layout = QuickActionLayout.resolve(all.keys.toList())
        adapter.entries = (layout.tiles.mapNotNull { all[it] } + editTile).toTypedArray()
    }

    // Gboard：磁贴最后固定一个「编辑」，进入「编辑菜单栏与磁贴」
    private val editTile by lazy {
        StatusAreaEntry.Android("编辑", R.drawable.ic_baseline_edit_24, StatusAreaEntry.Android.Type.EditLayout)
    }

    private fun isEditTile(pos: Int) =
        (adapter.entries.getOrNull(pos) as? StatusAreaEntry.Android)?.type == StatusAreaEntry.Android.Type.EditLayout

    override fun onStatusAreaUpdate(actions: Array<Action>) {
        lastActions = actions
        refresh()
    }

    override fun onCreateView() = view

    // Gboard style: keep the toolbar, the grid button turns into a close button
    override val showTitle = false

    private val editorInfoButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_info_24, theme).apply {
            contentDescription = context.getString(R.string.editor_info_inspector)
            setOnClickListener { windowManager.attachWindow(EditorInfoWindow()) }
        }
    }

    // Gboard：磁贴面板右上角的铅笔，进入「编辑菜单栏与磁贴」
    private val editButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_edit_24, theme).apply {
            contentDescription = "编辑菜单栏与磁贴"
            setOnClickListener { windowManager.attachWindow(QuickActionEditWindow()) }
        }
    }

    private val barExtension by lazy {
        context.horizontalLayout {
            if (editorInfoInspector) {
                add(editorInfoButton, lParams(dp(40), dp(40)))
            }
            add(editButton, lParams(dp(40), dp(40)))
        }
    }

    override fun onCreateBarExtension() = barExtension

    private val onLayoutChanged: () -> Unit = { refresh() }
    private val onEntriesChanged: () -> Unit = { refresh() }

    override fun onAttached() {
        lastActions = quickActions.cachedActions()
        refresh()
        QuickActionLayout.addListener(onLayoutChanged)
        quickActions.addEntriesListener(onEntriesChanged)
        fcitx.launchOnReady {
            val data = it.statusArea()
            service.lifecycleScope.launch {
                onStatusAreaUpdate(data)
            }
        }
    }

    override fun onDetached() {
        quickActions.dismissMenus()
        QuickActionLayout.removeListener(onLayoutChanged)
        quickActions.removeEntriesListener(onEntriesChanged)
    }

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val fcitx: FcitxConnection by manager.fcitx()
}
