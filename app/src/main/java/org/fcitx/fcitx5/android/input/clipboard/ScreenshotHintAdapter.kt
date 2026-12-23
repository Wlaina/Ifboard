/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 还没有照片权限时，剪贴板的截图一栏放一张说明卡，不然截了图也不出现，用户不知道为什么。
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import org.fcitx.fcitx5.android.data.theme.Theme
import splitties.dimensions.dp

class ScreenshotHintAdapter(
    private val theme: Theme,
    private val radius: Float,
    private val onAllow: () -> Unit,
    private val onDismiss: () -> Unit
) : RecyclerView.Adapter<ScreenshotHintAdapter.VH>() {

    class VH(root: LinearLayout) : RecyclerView.ViewHolder(root)

    var visible = false
        set(value) {
            if (field == value) return
            field = value
            if (value) notifyItemInserted(0) else notifyItemRemoved(0)
        }

    override fun getItemCount() = if (visible) 1 else 0
    override fun getItemViewType(position: Int) = 0x5407
    override fun onBindViewHolder(holder: VH, position: Int) {}

    override fun onViewAttachedToWindow(holder: VH) {
        super.onViewAttachedToWindow(holder)
        (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan = true
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        fun text(s: String, size: Float, color: Int) = TextView(ctx).apply {
            text = s
            textSize = size
            setTextColor(color)
        }
        fun button(s: String, fill: Int?, color: Int, click: () -> Unit) = text(s, 13f, color).apply {
            gravity = Gravity.CENTER
            minHeight = ctx.dp(36)
            setPadding(ctx.dp(8), 0, ctx.dp(8), 0)
            fun shape(c: Int) = GradientDrawable().apply { cornerRadius = ctx.dp(18).toFloat(); setColor(c) }
            background = RippleDrawable(
                ColorStateList.valueOf(theme.keyPressHighlightColor), fill?.let { shape(it) }, shape(Color.WHITE)
            )
            setOnClickListener { click() }
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(8))
            background = GradientDrawable().apply { cornerRadius = radius; setColor(theme.clipboardEntryColor) }
            layoutParams = RecyclerView.LayoutParams(-1, -2)
            addView(text("截图也能放在这里", 14f, theme.keyTextColor))
            addView(text("需要允许读取照片${Screenshots.pickAll}", 12f, theme.candidateCommentColor).apply {
                setPadding(0, ctx.dp(2), 0, ctx.dp(8))
            })
            addView(button("允许", theme.genericActiveBackgroundColor, theme.genericActiveForegroundColor, onAllow),
                LinearLayout.LayoutParams(-1, -2))
            addView(button("不用了", null, theme.candidateCommentColor, onDismiss), LinearLayout.LayoutParams(-1, -2))
        }
        return VH(card)
    }
}
