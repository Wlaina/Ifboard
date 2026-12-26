/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 键盘里的「快捷短语」面板：点一下就输入。和「词库与联想 → 个人补全词条」是同一份。
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.ifboard.CompletionsActivity
import org.fcitx.fcitx5.android.ifboard.CompletionsStore
import org.fcitx.fcitx5.android.ifboard.WordLearner
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyActionListener
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp

class PhraseWindow : InputWindow.ExtendedInputWindow<PhraseWindow>() {

    private val service by manager.inputMethodService()
    private val theme by manager.theme()
    private val keyActions: CommonKeyActionListener by manager.must()

    override val title = "快捷短语"

    private val adapter by lazy {
        Adapter(theme) { keyActions.listener.onKeyAction(KeyAction.CommitAction(it), KeyActionListener.Source.Keyboard) }
    }

    private val list by lazy {
        RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@PhraseWindow.adapter
            clipToPadding = false
            setPadding(dp(12), dp(4), dp(12), dp(12))
        }
    }

    private val empty by lazy {
        TextView(context).apply {
            text = "还没有短语\n点右上角的「＋」，把常用的一句话、邮箱、地址存进来"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(theme.altKeyTextColor)
            setLineSpacing(0f, 1.3f)
            visibility = View.GONE
        }
    }

    private val root by lazy {
        FrameLayout(context).apply {
            addView(list, FrameLayout.LayoutParams(-1, -1))
            addView(empty, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private val addButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_plus_24, theme).apply {
            contentDescription = "添加和管理短语"
            setOnClickListener { openEditor() }
        }
    }

    override fun onCreateView(): View = root

    override fun onCreateBarExtension(): View = LinearLayout(context).apply {
        addView(addButton, LinearLayout.LayoutParams(dp(40), dp(40)))
    }

    override val extendBehindNavBar = true

    override fun onBottomInsetChanged(bottomInset: Int) {
        list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, context.dp(12) + bottomInset)
    }

    private fun openEditor() {
        context.startActivity(Intent(context, CompletionsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onAttached() {
        service.lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) {
                runCatching { CompletionsStore.parse(WordLearner.readManual(context)).entries }.getOrDefault(emptyList())
            }
            adapter.show(entries)
            empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    override fun onDetached() {}

    private class Holder(val card: CustomGestureView, val value: TextView, val trigger: TextView) :
        RecyclerView.ViewHolder(card)

    private class Adapter(private val theme: Theme, private val onPick: (String) -> Unit) : RecyclerView.Adapter<Holder>() {
        private var entries: List<CompletionsStore.Entry> = emptyList()

        fun show(new: List<CompletionsStore.Entry>) {
            entries = new
            notifyDataSetChanged()
        }

        override fun getItemCount() = entries.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val value = TextView(ctx).apply {
                textSize = 15f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(theme.keyTextColor)
            }
            val trigger = TextView(ctx).apply {
                textSize = 12f
                isSingleLine = true
                setTextColor(theme.altKeyTextColor)
            }
            val row = LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                addView(value, LinearLayout.LayoutParams(0, -2, 1f))
                addView(trigger, LinearLayout.LayoutParams(-2, -2).apply { marginStart = ctx.dp(12) })
            }
            val card = CustomGestureView(ctx).apply {
                minimumHeight = dp(48)
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(theme.keyPressHighlightColor),
                    GradientDrawable().apply {
                        cornerRadius = dp(18f)
                        setColor(theme.keyBackgroundColor)
                    }, null
                )
                addView(row, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
                soundEffect = InputFeedbacks.SoundEffect.Standard
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(6) }
            }
            return Holder(card, value, trigger)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val e = entries[position]
            holder.value.text = e.value
            holder.trigger.text = e.trigger
            holder.trigger.visibility = if (e.isAlias) View.VISIBLE else View.GONE
            holder.card.setOnClickListener { onPick(e.value) }
        }
    }
}
