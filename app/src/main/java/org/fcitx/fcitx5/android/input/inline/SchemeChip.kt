/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 写着「现在用的是哪种方案」的小标签，样子和剪贴板标题旁的连接信息一样。翻译和语音输入共用。
 */
package org.fcitx.fcitx5.android.input.inline

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.data.theme.Theme
import splitties.dimensions.dp

/** @param pref 设置里「显示当前方案」的开关，默认打开 */
class SchemeChip(ctx: Context, private val theme: Theme, private val pref: String) : LinearLayout(ctx) {
    private val dot = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(ColorUtils.setAlphaComponent(theme.altKeyTextColor, 120))
    }

    private val label = TextView(ctx).apply {
        textSize = 11f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        maxWidth = ctx.dp(118)
        setTextColor(theme.altKeyTextColor)
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val shape = GradientDrawable().apply {
            cornerRadius = ctx.dp(12).toFloat()
            setColor(ColorUtils.setAlphaComponent(theme.altKeyTextColor, 22))
        }
        background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(theme.keyTextColor, 36)), shape, null)
        setPadding(ctx.dp(8), ctx.dp(5), ctx.dp(9), ctx.dp(5))
        addView(View(ctx).apply { background = dot }, LayoutParams(ctx.dp(6), ctx.dp(6)).apply { marginEnd = ctx.dp(5) })
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        visibility = View.GONE
    }

    companion object {
        const val PREF_VOICE = "ifb_voice_show_scheme"
        const val PREF_TRANSLATE = "ifb_translate_show_scheme"
    }

    private var full = ""
    private var brief = ""
    private val fullSize = label.textSize

    /** 地方不够写全时换成短的名字，而不是截断 */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
        else MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - context.dp(11)
        val most = minOf(room, label.maxWidth).toFloat()
        val size = label.textSize
        label.paint.textSize = fullSize
        val text = if (label.paint.measureText(full) <= most) full else brief
        // 短的还写不下（大字号）就把字缩小一点，不出省略号
        val wide = label.paint.measureText(text)
        label.paint.textSize = size
        val fit = if (wide > most) fullSize * (most / wide).coerceIn(.65f, 1f) - .5f else fullSize
        if (fit != size) label.setTextSize(TypedValue.COMPLEX_UNIT_PX, fit)
        if (label.text.toString() != text) label.text = text
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * @param working 已经用上了（绿点），还是只是打算用它（灰点）
     * @param short 写不下时用的短名字
     */
    fun show(text: String, working: Boolean, short: String? = null) {
        if (!PreferenceManager.getDefaultSharedPreferences(context).getBoolean(pref, true)) {
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE
        if (full != text || brief != (short ?: text)) {
            full = text
            brief = short ?: text
            requestLayout()
        }
        contentDescription = "现在用的方案：$text"
        dot.setColor(if (working) 0xFF4C9A6A.toInt() else ColorUtils.setAlphaComponent(theme.altKeyTextColor, 120))
    }
}
