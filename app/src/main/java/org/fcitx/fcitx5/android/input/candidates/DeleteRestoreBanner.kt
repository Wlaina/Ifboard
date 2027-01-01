/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 长按忘记/删除候选后的顶部恢复提示条（位于键盘内联面板区，不遮挡候选栏与按键）。
 */
package org.fcitx.fcitx5.android.input.candidates

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.ifboard.DictLearnManager
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import splitties.dimensions.dp

@SuppressLint("ViewConstructor")
class DeleteRestoreBanner(
    ctx: Context,
    theme: Theme,
    private val onRestore: (DictLearnManager.DeletedCandidate) -> Unit,
    private val onDismiss: () -> Unit
) : LinearLayout(ctx) {

    private var current: DictLearnManager.DeletedCandidate? = null

    private val messageView = TextView(ctx).apply {
        textSize = 13.5f
        setTextColor(theme.keyTextColor)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private val restoreButton = TextView(ctx).apply {
        text = "恢复"
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        val accent = theme.genericActiveBackgroundColor
        setTextColor(accent)
        setPadding(dp(12), dp(5), dp(12), dp(5))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(ColorUtils.setAlphaComponent(accent, 34))
        }
        isClickable = true
        isFocusable = true
        setOnClickListener {
            val item = current ?: return@setOnClickListener
            hide()
            onRestore(item)
        }
    }

    private val closeButton = ToolButton(ctx, R.drawable.ic_gb_close, theme).apply {
        contentDescription = "关闭恢复提示"
        setOnClickListener {
            hide()
            onDismiss()
        }
    }

    private val autoHide = Runnable {
        hide()
        onDismiss()
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        isClickable = true
        setPadding(dp(14), dp(4), dp(6), dp(4))
        val stripBg = ColorUtils.setAlphaComponent(theme.keyBackgroundColor, if (theme.isDark) 210 else 228)
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(stripBg)
        }
        addView(messageView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })
        addView(restoreButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(4)
        })
        addView(closeButton, LayoutParams(dp(32), dp(32)))
    }

    fun show(item: DictLearnManager.DeletedCandidate) {
        removeCallbacks(autoHide)
        current = item
        messageView.text = "已删除「${item.text}」"
        visibility = View.VISIBLE
        alpha = 0f
        animate().cancel()
        animate().alpha(1f).setDuration(120L).start()
        postDelayed(autoHide, AUTO_HIDE_MS)
    }

    fun hide() {
        removeCallbacks(autoHide)
        current = null
        animate().cancel()
        visibility = View.GONE
    }

    companion object {
        private const val AUTO_HIDE_MS = 5500L
    }
}
