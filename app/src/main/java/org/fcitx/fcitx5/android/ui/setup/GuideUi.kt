/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 引导类页面共用的控件 —— 大标题、可选中的卡片、开关、按钮和输入框。
 */
package org.fcitx.fcitx5.android.ui.setup

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi

class GuideUi(private val context: Context) {

    class Card(val root: LinearLayout, val title: TextView, val note: TextView)

    private val palette = WarmPaperUi.palette(context)
    private fun dp(v: Float) = WarmPaperUi.dp(context, v)

    private fun box(radius: Float, fill: Int, stroke: Int = Color.TRANSPARENT, width: Float = 0f) =
        GradientDrawable().apply {
            cornerRadius = WarmPaperUi.dpf(context, radius)
            setColor(fill)
            if (width > 0f) setStroke(dp(width), stroke)
        }

    private fun tappable(shape: GradientDrawable, radius: Float) =
        RippleDrawable(ColorStateList.valueOf(palette.brandSoft), shape, box(radius, Color.WHITE))

    fun heading(to: LinearLayout, title: String, note: String) {
        to.addView(TextView(context).apply {
            text = title
            WarmPaperUi.applyTitle(this, 26f)
        })
        to.addView(TextView(context).apply {
            text = note
            textSize = 14.5f
            setTextColor(palette.textSecondary)
            setLineSpacing(0f, 1.25f)
            setPadding(0, dp(8f), 0, dp(16f))
        })
    }

    fun label(to: LinearLayout, text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 14.5f
        setTextColor(palette.textSecondary)
        setLineSpacing(0f, 1.2f)
        setPadding(dp(2f), dp(12f), dp(2f), dp(10f))
        to.addView(this)
    }

    private fun texts(title: String, note: String): Pair<TextView, TextView> {
        val t = TextView(context).apply {
            text = title
            WarmPaperUi.applyTitle(this, 16f)
        }
        val n = TextView(context).apply {
            text = note
            textSize = 14f
            setTextColor(palette.textSecondary)
            setLineSpacing(0f, 1.2f)
            setPadding(0, dp(4f), 0, 0)
        }
        return t to n
    }

    fun card(to: LinearLayout, title: String, note: String, onClick: (() -> Unit)? = null): Card {
        val (t, n) = texts(title, note)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64f)
            setPadding(dp(18f), dp(12f), dp(18f), dp(12f))
            addView(t)
            addView(n)
            if (onClick != null) setOnClickListener { onClick() }
        }
        to.addView(root, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10f) })
        return Card(root, t, n).also { select(it, false) }
    }

    fun select(card: Card, on: Boolean) {
        val shape = if (on) box(12f, palette.cardBg, palette.brand, 2f) else box(12f, palette.cardBg)
        card.root.background = if (card.root.hasOnClickListeners()) tappable(shape, 12f) else shape
        card.root.isSelected = on
    }

    /** [toggle] 做出来的卡片。[show] 只改样子，不当成用户拨的 */
    class Toggle(val root: View, private val sw: SwitchCompat) {
        internal var quiet = false
        fun show(on: Boolean) {
            quiet = true
            sw.isChecked = on
            quiet = false
        }
    }

    /** 带开关的卡片，点整张卡片都能切换 */
    fun toggle(to: LinearLayout, title: String, note: String, on: Boolean, onChange: (Boolean) -> Unit): Toggle {
        val (t, n) = texts(title, note)
        val sw = SwitchCompat(context).apply {
            isChecked = on
            contentDescription = title
            // 点按交给整张卡片；开关自己接手势的话，从它上面左右滑翻页会误拨
            isClickable = false
            WarmPaperUi.styleSwitch(this)
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(t)
            addView(n)
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64f)
            setPadding(dp(18f), dp(10f), dp(14f), dp(10f))
            background = tappable(box(12f, palette.cardBg), 12f)
            addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12f) })
            addView(sw)
            setOnClickListener { sw.toggle() }
        }
        to.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8f) })
        return Toggle(row, sw).also { t -> sw.setOnCheckedChangeListener { _, v -> if (!t.quiet) onChange(v) } }
    }

    /** 默认收起的一组选项，点标题展开。返回放选项的地方 */
    fun fold(to: LinearLayout, title: String, note: String): LinearLayout {
        val inside = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        lateinit var head: Card
        head = card(to, "$title  ▾", note) {
            val open = inside.visibility != View.VISIBLE
            inside.visibility = if (open) View.VISIBLE else View.GONE
            head.title.text = if (open) "$title  ▴" else "$title  ▾"
            head.note.text = if (open) "点这里收起" else note
        }
        to.addView(inside, LinearLayout.LayoutParams(-1, -2))
        return inside
    }

    fun button(to: LinearLayout, text: String, primary: Boolean, onClick: () -> Unit): TextView {
        val b = TextView(context).apply {
            this.text = text
            textSize = 16f
            gravity = Gravity.CENTER
            minimumHeight = dp(48f)
            setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
            setTextColor(if (primary) palette.onBrand else palette.brandInk)
            background = tappable(box(24f, if (primary) palette.brand else palette.brandSoft), 24f)
            setOnClickListener { onClick() }
        }
        to.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6f); bottomMargin = dp(6f) })
        return b
    }

    /** [secret]：密码、令牌、配对信息。声明为密码框后键盘不学词也不联想，但仍让人看得见自己输的内容 */
    fun edit(to: LinearLayout, hint: String, value: String = "", secret: Boolean = false): EditText {
        val e = EditText(context).apply {
            this.hint = hint
            isSingleLine = true
            textSize = 15.5f
            inputType = if (secret) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            if (secret) imeOptions = EditorInfo.IME_FLAG_FORCE_ASCII or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setText(value)
            setTextColor(palette.text)
            setHintTextColor(palette.muted)
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            background = box(14f, palette.cardBg, palette.borderStrong, 1f)
        }
        to.addView(e, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8f) })
        return e
    }

    fun status(to: LinearLayout): TextView = TextView(context).apply {
        textSize = 14f
        setLineSpacing(0f, 1.2f)
        setPadding(dp(2f), dp(6f), dp(2f), dp(6f))
        setTextColor(palette.textSecondary)
        to.addView(this)
    }

    fun show(status: TextView, text: String, error: Boolean = false) {
        status.text = text
        status.setTextColor(if (error) palette.error else palette.textSecondary)
    }
}

/** 引导页的一栏内容：平板上最宽 640dp、居中，卡片不会拉满整个屏幕 */
class GuideColumn(ctx: android.content.Context) : LinearLayout(ctx) {
    init {
        orientation = VERTICAL
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = WarmPaperUi.dp(context, 24f) + extraSide(context, MeasureSpec.getSize(widthMeasureSpec))
        if (paddingLeft != side) setPadding(side, WarmPaperUi.dp(context, 8f), side, WarmPaperUi.dp(context, 16f))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    companion object {
        /** 比 640dp（外加两边各 24dp）宽出来的部分，左右平分 */
        fun extraSide(ctx: android.content.Context, width: Int): Int =
            ((width - WarmPaperUi.dp(ctx, 688f)) / 2).coerceAtLeast(0)
    }
}
