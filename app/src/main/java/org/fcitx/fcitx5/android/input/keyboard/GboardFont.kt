/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Google Sans (SIL OFL 1.1, see assets/licenses/GoogleSans-OFL.txt), the typeface Gboard uses.
 * CJK glyphs fall back to the system font automatically.
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import org.fcitx.fcitx5.android.data.theme.ThemeManager

object GboardFont {
    private var cached: Typeface? = null
    private var failed = false

    /** 按键上的字用哪种字体 */
    enum class Choice(override val stringRes: Int) : ManagedPreferenceEnum {
        BuiltIn(R.string.ifb_key_font_builtin),
        System(R.string.ifb_key_font_system)
    }

    /** 返回 null 时用系统字体：字体和粗细都跟着手机的设置走 */
    fun get(ctx: Context): Typeface? {
        if (ThemeManager.prefs.keyFont.getValue() == Choice.System) return null
        if (cached != null || failed) return cached
        cached = runCatching { ResourcesCompat.getFont(ctx, R.font.google_sans) }.getOrNull()
        if (cached == null) failed = true
        return cached
    }
}
