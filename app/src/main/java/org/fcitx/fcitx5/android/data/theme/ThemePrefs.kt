/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2023 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.data.theme

import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.content.edit
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceCategory
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import org.fcitx.fcitx5.android.input.BorderBeam
import org.fcitx.fcitx5.android.input.keyboard.GboardFont

class ThemePrefs(sharedPreferences: SharedPreferences) :
    ManagedPreferenceCategory(R.string.theme, sharedPreferences) {

    private fun themePreference(
        @StringRes
        title: Int,
        key: String,
        defaultValue: Theme,
        @StringRes
        summary: Int? = null,
        enableUiOn: (() -> Boolean)? = null
    ): ManagedThemePreference {
        val pref = ManagedThemePreference(sharedPreferences, key, defaultValue)
        val ui = ManagedThemePreferenceUi(title, key, defaultValue, summary, enableUiOn)
        pref.register()
        ui.registerUi()
        return pref
    }

    val keyBorder = switch(R.string.key_border, "key_border", true)

    val keyBorderStroke = switch(
        R.string.key_border_stroke, "key_border_stroke", false,
        enableUiOn = { keyBorder.getValue() }
    )

    // Ifboard: 键盘像一块面板那样，顶部两个角是圆的
    val panelCorners = switch(
        R.string.ifb_panel_corners, "ifb_panel_corners", true,
        summary = R.string.ifb_panel_corners_summary
    )

    val keyRippleEffect = switch(R.string.key_ripple_effect, "key_ripple_effect", true)

    // Ifboard liquid glass: blurred translucent keyboard background and long-press popups
    val glassEffect = switch(
        R.string.ifb_glass_effect, "ifb_glass_effect", true,
        summary = R.string.ifb_glass_effect_summary
    )

    // Ifboard: 键盘弹出时边缘走一圈光（见 BorderBeam）
    val borderBeam = switch(
        R.string.ifb_border_beam, "ifb_border_beam", false,
        summary = R.string.ifb_border_beam_summary
    )

    val borderBeamMode = enumList(
        R.string.ifb_beam_mode, "ifb_border_beam_mode", BorderBeam.Mode.Once,
        enableUiOn = { borderBeam.getValue() }
    )

    val borderBeamLevel = int(
        R.string.ifb_beam_level, "ifb_border_beam_level", 100, 20, 100, "%", 5,
        enableUiOn = { borderBeam.getValue() }
    )

    val borderBeamColor = enumList(
        R.string.ifb_beam_color, "ifb_border_beam_color", BorderBeam.Tint.Accent,
        enableUiOn = { borderBeam.getValue() }
    )

    /** 流光颜色选「自己调」时用；在 CategoryAppearanceFragment 里选 */
    val borderBeamCustom = ManagedPreference.PInt(sharedPreferences, "ifb_border_beam_custom", 0xff5b8def.toInt()).apply { register() }

    // Ifboard: 键盘深浅跟着当前应用的输入框走（见 HostAppearance）
    val followHostAppearance = switch(
        R.string.ifb_follow_host, "ifb_follow_host_appearance", true,
        summary = R.string.ifb_follow_host_summary
    )

    // Ifboard: 功能键、回车键保留主题色；关掉后整块键盘都跟着页面
    val keepKeyColor = switch(
        R.string.ifb_keep_key_color, "ifb_keep_key_color", true,
        summary = R.string.ifb_keep_key_color_summary,
        enableUiOn = { followHostAppearance.getValue() }
    )

    // Ifboard: 菜单里打开的磁贴、开关用设置里选的主色；关掉用键盘主题自己的（默认主题是壁纸取色）
    val accentOnKeyboard = switch(
        R.string.ifb_accent_on_keyboard, "ifb_accent_on_keyboard", true,
        summary = R.string.ifb_accent_on_keyboard_summary
    )

    val keyHorizontalMargin: ManagedPreference.PInt
    val keyHorizontalMarginLandscape: ManagedPreference.PInt

    init {
        val (primary, secondary) = twinInt(
            R.string.key_horizontal_margin,
            R.string.portrait,
            "key_horizontal_margin",
            3,
            R.string.landscape,
            "key_horizontal_margin_landscape",
            3,
            0,
            24,
            "dp"
        )
        keyHorizontalMargin = primary
        keyHorizontalMarginLandscape = secondary
    }

    val keyVerticalMargin: ManagedPreference.PInt
    val keyVerticalMarginLandscape: ManagedPreference.PInt

    init {
        val (primary, secondary) = twinInt(
            R.string.key_vertical_margin,
            R.string.portrait,
            "key_vertical_margin",
            6,
            R.string.landscape,
            "key_vertical_margin_landscape",
            4,
            0,
            24,
            "dp"
        )
        keyVerticalMargin = primary
        keyVerticalMarginLandscape = secondary
    }

    /** 按键形状预设：选一个就行；「自定义」才用下面的圆角半径和胶囊开关 */
    enum class KeyShape(override val stringRes: Int, val radiusDp: Int?, val pill: Boolean?) : ManagedPreferenceEnum {
        Gboard(R.string.ifb_key_shape_gboard, 7, true),
        Square(R.string.ifb_key_shape_square, 0, false),
        Round(R.string.ifb_key_shape_round, 12, true),
        Custom(R.string.ifb_key_shape_custom, null, null);
    }

    /** 九键、九宫格数字这类格子键盘的形状（默认方角） */
    enum class GridKeyShape(override val stringRes: Int, val radiusDp: Int) : ManagedPreferenceEnum {
        Square(R.string.ifb_key_shape_square, 0),
        Rounded(R.string.ifb_key_shape_rounded, 7),
        Round(R.string.ifb_key_shape_round, 12);
    }

    val letterKeyShape = enumList(R.string.ifb_letter_key_shape, "ifb_letter_key_shape", KeyShape.Gboard)

    val gridKeyShape = enumList(R.string.ifb_grid_key_shape, "ifb_grid_key_shape", GridKeyShape.Square)

    val keyRadius = int(
        R.string.key_radius, "key_radius", 7, 0, 48, "dp",
        enableUiOn = { letterKeyShape.getValue() == KeyShape.Custom }
    )

    /** 回车、?123、ABC 画成两头圆的胶囊（Gboard 样式）；关掉就和其他键一样按圆角大小画，喜欢方角的可以全方 */
    val keyPillShape = switch(
        R.string.ifb_key_pill_shape, "ifb_key_pill_shape", true,
        enableUiOn = { letterKeyShape.getValue() == KeyShape.Custom }
    )

    /** 字母键盘（26 键、符号页等）实际用的圆角 */
    fun letterKeyRadiusDp(): Int = letterKeyShape.getValue().radiusDp ?: keyRadius.getValue()

    /** 回车、?123 是否画成胶囊 */
    fun letterKeyPill(): Boolean = letterKeyShape.getValue().pill ?: keyPillShape.getValue()

    /** 九键、九宫格数字实际用的圆角 */
    fun gridKeyRadiusDp(): Int = gridKeyShape.getValue().radiusDp

    val keyFont = enumList(R.string.ifb_key_font, "ifb_key_font", GboardFont.Choice.BuiltIn)

    val keyTextScale = int(R.string.ifb_key_text_scale, "ifb_key_text_scale", 100, 60, 130, "%", 5)

    val textEditingButtonRadius =
        int(R.string.text_editing_button_radius, "text_editing_button_radius", 8, 0, 48, "dp")

    val clipboardEntryRadius =
        int(R.string.clipboard_entry_radius, "clipboard_entry_radius", 12, 0, 48, "dp")

    enum class PunctuationPosition(override val stringRes: Int) : ManagedPreferenceEnum {
        None(R.string.punctuation_pos_none),
        Bottom(R.string.punctuation_pos_bottom),
        TopRight(R.string.punctuation_pos_top_right),
        TopRightDigits(R.string.ifb_punctuation_pos_digits);
    }

    val punctuationPosition = enumList(
        R.string.punctuation_position,
        "punctuation_position",
        PunctuationPosition.TopRightDigits
    )

    enum class NavbarBackground(override val stringRes: Int) : ManagedPreferenceEnum {
        None(R.string.navbar_bkg_none),
        ColorOnly(R.string.navbar_bkg_color_only),
        Full(R.string.navbar_bkg_full);
    }

    val navbarBackground = enumList(
        R.string.navbar_background,
        "navbar_background",
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) NavbarBackground.Full else NavbarBackground.ColorOnly,
        // 35+ forces edge to edge
        enableUiOn = { Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM }
    ).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            sharedPreferences.edit {
                remove(this@apply.key)
            }
        }
    }

    /**
     * When [followSystemDayNightTheme] is disabled, this theme is used.
     * This is effectively an internal preference which does not need UI.
     */
    val normalModeTheme = ManagedThemePreference(
        sharedPreferences, "normal_mode_theme", ThemeManager.DefaultTheme
    ).also {
        it.register()
    }

    val followSystemDayNightTheme = switch(
        R.string.follow_system_day_night_theme,
        "follow_system_dark_mode",
        true,
        summary = R.string.follow_system_day_night_theme_summary
    )

    val lightModeTheme = themePreference(
        R.string.light_mode_theme,
        "light_mode_theme",
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) ThemeMonet.getLight() else ThemePreset.PixelLight,
        enableUiOn = {
            followSystemDayNightTheme.getValue()
        })

    val darkModeTheme = themePreference(
        R.string.dark_mode_theme,
        "dark_mode_theme",
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) ThemeMonet.getDark() else ThemePreset.PixelDark,
        enableUiOn = {
            followSystemDayNightTheme.getValue()
        })

    val dayNightModePrefNames = setOf(
        followSystemDayNightTheme.key,
        lightModeTheme.key,
        darkModeTheme.key
    )
}
