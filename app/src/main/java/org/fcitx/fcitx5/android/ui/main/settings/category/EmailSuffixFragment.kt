/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「邮箱后缀」设置页 —— 打出 @ 后提示哪些后缀
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceScreen
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.EmailSuffix
import org.fcitx.fcitx5.android.ifboard.EmailSuffixBook
import org.fcitx.fcitx5.android.utils.LongClickPreference
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm

@SuppressLint("RestrictedApi")
class EmailSuffixFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private lateinit var pinnedGroup: PreferenceCategory
    private lateinit var usedGroup: PreferenceCategory

    override val canTryKeyboard get() = true

    private val book get() = EmailSuffix.book(requireContext())

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        screen.addSection("邮箱后缀") {
            addManaged(AppPrefs.getInstance().keyboard, "ifb_email_suffix")
            addKeyedPreference(
                key = "ifb_email_suffix_add", title = "添加后缀", summary = "添加自定义邮箱后缀"
            ) { add() }
        }
        pinnedGroup = section(screen, "已固定 · 长按拖动排序")
        usedGroup = section(screen, "按使用情况排序 · 长按置顶")
        render()
    }

    private fun section(screen: PreferenceScreen, name: String) = PreferenceCategory(screen.context).apply {
        title = name
        isIconSpaceReserved = false
        isOrderingAsAdded = true
        screen.addPreference(this)
    }

    override fun onResume() {
        super.onResume()
        // 在「试打」里用过以后次序会变
        render()
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun render() {
        val pinned = book.pinned
        val rest = book.ranked(System.currentTimeMillis()).filter { it !in pinned }
        pinnedGroup.removeAll()
        usedGroup.removeAll()
        pinned.forEach { d -> pinnedGroup.addPreference(row(d) { choose(d) }) }
        rest.forEach { d ->
            usedGroup.addPreference(row(d) { choose(d) }.apply {
                setOnPreferenceLongClickListener { pin(d, true) }
            })
        }
        pinnedGroup.isVisible = pinned.isNotEmpty()
        usedGroup.isVisible = rest.isNotEmpty()
        // 拖动时列表自己挪过位置，让它整个重画一遍才对得上
        view?.post { if (view != null) listView.adapter?.notifyDataSetChanged() }
    }

    private fun row(domain: String, onClick: () -> Unit) = LongClickPreference(requireContext()).apply {
        key = ROW + domain
        title = "@$domain"
        isPersistent = false
        isIconSpaceReserved = false
        setOnPreferenceClickListener { onClick(); true }
    }

    private fun changed() {
        EmailSuffix.save(requireContext())
        render()
    }

    private fun pin(domain: String, on: Boolean) {
        book.pin(domain, on)
        changed()
    }

    private fun choose(domain: String) {
        val on = domain in book.pinned
        AlertDialog.Builder(requireContext())
            .setTitle("@$domain")
            .setItems(arrayOf(if (on) "取消固定" else "固定在最前", "删除")) { _, which ->
                if (which == 0) pin(domain, !on) else {
                    book.remove(domain)
                    changed()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun add() {
        val ctx = requireContext()
        val editor = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
            hint = "例如 @example.com"
        }
        val box = FrameLayout(ctx).apply {
            val pad = WarmPaperUi.dp(ctx, 20f)
            setPadding(pad, WarmPaperUi.dp(ctx, 8f), pad, 0)
            minimumWidth = WarmPaperUi.dp(ctx, 320f)
            addView(editor)
        }
        val dialog = AlertDialog.Builder(ctx)
            .setTitle("添加后缀")
            .setView(box)
            .setPositiveButton("添加", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.showWarm()
        // 填错了要留在原处改，不能一按就关
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            when (book.add(editor.text.toString())) {
                EmailSuffixBook.Added.Ok -> {
                    dialog.dismiss()
                    changed()
                }
                EmailSuffixBook.Added.Exists -> editor.error = "已经有这个了"
                EmailSuffixBook.Added.Invalid -> editor.error = "要写成 example.com 这样"
            }
        }
        editor.requestFocus()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            private var order: MutableList<String>? = null

            private fun domainAt(holder: RecyclerView.ViewHolder): String? =
                (listView.adapter as? PreferenceGroupAdapter)?.getItem(holder.bindingAdapterPosition)?.key
                    ?.takeIf { it.startsWith(ROW) }?.removePrefix(ROW)

            override fun getDragDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int =
                if (order != null || domainAt(viewHolder) in book.pinned) super.getDragDirs(recyclerView, viewHolder) else 0

            /** 拖动时设置列表自己不知道换了位置，所以靠第一次看到的先后和位置差来算 */
            private var first = 0

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState != ItemTouchHelper.ACTION_STATE_DRAG || viewHolder == null) return
                val at = book.pinned.indexOf(domainAt(viewHolder))
                if (at < 0) return
                order = book.pinned.toMutableList()
                first = viewHolder.bindingAdapterPosition - at
            }

            override fun onMove(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder
            ): Boolean {
                val list = order ?: return false
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from - first !in list.indices || to - first !in list.indices) return false
                list.add(to - first, list.removeAt(from - first))
                recyclerView.adapter?.notifyItemMoved(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                val list = order ?: return
                order = null
                book.reorderPins(list)
                recyclerView.post { if (isAdded) changed() }
            }
        }).attachToRecyclerView(listView)
    }

    private companion object {
        const val ROW = "ifb_email_suffix_row_"
    }
}
