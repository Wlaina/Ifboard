/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme

/** 地球键上的「中/英」：现在用的那个字大而深，另一个小而淡 */
class LangGlyph(private val chinese: Boolean, private val color: Int, private val density: Float) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val slash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = density
    }

    override fun getIntrinsicWidth() = (32 * density).toInt()
    override fun getIntrinsicHeight() = (24 * density).toInt()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = b.height() / 24f
        fun word(text: String, on: Boolean, x: Float, y: Float) {
            paint.textSize = (if (on) 15f else 10.5f) * s
            paint.isFakeBoldText = on
            paint.color = color
            paint.alpha = ((color ushr 24) * (if (on) 1f else 0.5f)).toInt()
            canvas.drawText(text, b.exactCenterX() + x * s, b.exactCenterY() + y * s - (paint.ascent() + paint.descent()) / 2f, paint)
        }
        slash.color = color
        slash.alpha = ((color ushr 24) * 0.45f).toInt()
        val lean = if (chinese) 1.5f else -1.5f
        canvas.drawLine(
            b.exactCenterX() + (lean - 3f) * s, b.exactCenterY() + 6.5f * s,
            b.exactCenterX() + (lean + 3f) * s, b.exactCenterY() - 6.5f * s, slash
        )
        word("中", chinese, if (chinese) -7f else -8f, -3f)
        word("英", !chinese, if (chinese) 8.5f else 7f, 4f)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        /** 现在打的是中文还是英文；别的语言返回 null，照旧显示地球 */
        fun stateOf(ime: InputMethodEntry): Boolean? {
            val latin = ime.uniqueName == "rime" && ime.subMode.name.let {
                TextKeyboard.isRimeStatusText(it) && it.isNotBlank() && it != "\u231B"
            }
            return when {
                latin -> false
                ime.uniqueName == "rime" || ime.languageCode.startsWith("zh") -> true
                ime.uniqueName.startsWith("keyboard-us") || ime.languageCode.startsWith("en") -> false
                else -> null
            }
        }
    }
}

/** 地球键：照设置画地球，或写「中/英」 */
fun ImageKeyView.showLanguage(ime: InputMethodEntry, theme: Theme) {
    val chinese = if (AppPrefs.getInstance().keyboard.langKeyWords.getValue()) LangGlyph.stateOf(ime) else null
    val density = resources.displayMetrics.density
    if (chinese == null) img.setImageResource(R.drawable.ic_baseline_language_24)
    else img.setImageDrawable(LangGlyph(chinese, theme.altKeyTextColor, density))
    val width = ((if (chinese == null) 25 else 32) * density).toInt()
    if (img.layoutParams.width != width) {
        img.layoutParams = img.layoutParams.apply { this.width = width }
    }
    contentDescription = when (chinese) {
        null -> null
        true -> "切换中英文，现在是中文"
        false -> "切换中英文，现在是英文"
    }
}
