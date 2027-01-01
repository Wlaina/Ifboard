/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 现在用的键盘皮肤，画成缩略图：跟随系统时浅色、深色各一张，点哪张就换哪张
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemeMonet
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.main.settings.theme.ThemeThumbnailUi

class SkinPreference(context: Context, private val onOpen: (slot: String?) -> Unit) : Preference(context) {

    init {
        key = KEY
        isPersistent = false
        layoutResource = R.layout.ifb_pref_accent
        title = "皮肤"
        isSelectable = false
    }

    fun refresh() = notifyChanged()

    private val unified get() = ThemeManager.prefs.unifiedColor.getValue()

    override fun getSummary(): CharSequence = if (unified) "跟着主色，下面是预览" else "选择皮肤或自定义背景图"

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val box = holder.findViewById(R.id.ifb_accent_box) as LinearLayout
        box.removeAllViews()
        val prefs = ThemeManager.prefs
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        if (prefs.followSystemDayNightTheme.getValue()) {
            row.addView(tile("浅色时", ThemeManager.skinFor(false), "light"), cell(end = 6f))
            row.addView(tile("深色时", ThemeManager.skinFor(true), "dark"), cell(start = 6f))
        } else {
            row.addView(tile("一直用这个", ThemeManager.activeTheme, null), cell())
        }
        box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10f) })
    }

    private fun dp(v: Float) = WarmPaperUi.dp(context, v)

    private fun cell(start: Float = 0f, end: Float = 0f) = LinearLayout.LayoutParams(0, -2, 1f).apply {
        marginStart = dp(start)
        marginEnd = dp(end)
    }

    private fun tile(label: String, theme: Theme, slot: String?): View {
        val p = WarmPaperUi.palette(context)
        val thumb = ThemeThumbnailUi(context).apply {
            setTheme(theme)
            editButton.isVisible = false
            setChecked(false)
        }.root
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            contentDescription = "$label，${nameOf(theme)}，${if (unified) "预览" else "点按更换"}"
            addView(thumb, LinearLayout.LayoutParams(-1, dp(88f)))
            addView(line(label, 15f, p.text, WarmPaperUi.MEDIUM), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })
            addView(line(nameOf(theme), 13f, p.muted), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(1f) })
            WarmPaperUi.pressScale(this, 0.97f)
            setOnClickListener { onOpen(slot) }
        }
    }

    private fun line(text: String, size: Float, color: Int, face: android.graphics.Typeface? = null) = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        face?.let { typeface = it }
        gravity = Gravity.CENTER
        maxLines = 1
    }

    companion object {
        const val KEY = "ifb_look_theme_gallery"

        private val names = mapOf(
            "PlainLight" to "简洁浅色", "PlainDark" to "简洁深色",
            "MaterialLight" to "青灰浅色", "MaterialDark" to "青灰深色",
            "PixelLight" to "蓝白浅色", "PixelDark" to "蓝黑深色",
            "NordLight" to "北欧浅色", "NordDark" to "北欧深色",
            "DeepBlue" to "深蓝", "AMOLEDBlack" to "纯黑"
        )

        /** 皮肤列表里的名字：浅色和深色挨在一起，要分得开 */
        fun listNameOf(theme: Theme) = if (theme is Theme.Monet) nameOf(theme) + if (theme.isDark) "（深）" else "（浅）" else nameOf(theme)

        /** 皮肤给人看的名字：动态取色的说人话，自己做的不显示一长串编号 */
        fun nameOf(theme: Theme): String = when (theme) {
            is Theme.Monet -> when {
                ThemeMonet.fromAccent(theme) -> "跟着主色"
                else -> "跟随壁纸"
            }
            is Theme.Custom -> "自定义"
            else -> names[theme.name] ?: theme.name
        }
    }
}
