/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.theme

import android.content.res.Configuration
import android.os.Build
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.common.AppAccent
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.theme.ThemeManager.activeTheme
import org.fcitx.fcitx5.android.utils.WeakHashSet
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.isDarkMode

/**
 * 当前应用的样子
 * @param dark 输入框是不是深色底；null 表示不知道，跟随系统
 * @param wallpaper 应用自己跟着壁纸变色，键盘保留壁纸色底板才搭
 * @param plate 从屏幕上取到的、紧挨着键盘上沿外面的颜色；没开精确取色或取不到时为 null
 */
data class HostLook(val dark: Boolean? = null, val wallpaper: Boolean = false, val plate: Plate? = null)

object ThemeManager {

    fun interface OnThemeChangeListener {
        fun onThemeChange(theme: Theme)
    }

    val BuiltinThemes = listOf(
        ThemePreset.PlainLight,
        ThemePreset.PlainDark,
        ThemePreset.MaterialLight,
        ThemePreset.MaterialDark,
        ThemePreset.PixelLight,
        ThemePreset.PixelDark,
        ThemePreset.NordLight,
        ThemePreset.NordDark,
        ThemePreset.DeepBlue,
        ThemePreset.Monokai,
        ThemePreset.AMOLEDBlack,
    )

    val DefaultTheme = ThemePreset.PixelDark

    private var monetThemes = listOf(ThemeMonet.getLight(), ThemeMonet.getDark())

    private val customThemes: MutableList<Theme.Custom> = ThemeFilesManager.listThemes()

    fun getTheme(name: String) =
        customThemes.find { it.name == name } ?: BuiltinThemes.find { it.name == name }

    fun getAllThemes() = customThemes + monetThemes + BuiltinThemes

    fun refreshThemes() {
        customThemes.clear()
        customThemes.addAll(ThemeFilesManager.listThemes())
        activeTheme = evaluateActiveTheme()
    }

    /**
     * [backing property](https://kotlinlang.org/docs/properties.html#backing-properties)
     * of [activeTheme]; holds the [Theme] object currently in use
     */
    private lateinit var _activeTheme: Theme

    var activeTheme: Theme
        get() = _activeTheme
        private set(value) {
            if (_activeTheme == value) return
            _activeTheme = value
            fireChange()
        }

    private var isDarkMode = false

    val isSystemDark: Boolean
        get() = isDarkMode

    var hostLook = HostLook()
        private set

    /** 系统是深色、应用却是浅色（或反过来）：应用给键盘让出来的地方，露出的多半是对不上的窗口底色 */
    val hostMismatch get() = prefs.followHostAppearance.getValue() && hostLook.dark?.let { it != isDarkMode } == true

    fun setHostLook(look: HostLook) {
        if (hostLook == look) return
        val plateChanged = hostLook.plate != look.plate
        val before = _activeTheme
        hostLook = look
        activeTheme = evaluateActiveTheme()
        // 面板颜色凑巧一样，但圆角外面要补的页面颜色变了。固定皮肤只用重涂两个角，由 [HostAppearance] 去做，不重建键盘
        if (plateChanged && before == _activeTheme && before is Theme.Monet) fireChange()
    }

    private val onChangeListeners = WeakHashSet<OnThemeChangeListener>()

    fun addOnChangedListener(listener: OnThemeChangeListener) {
        onChangeListeners.add(listener)
    }

    fun removeOnChangedListener(listener: OnThemeChangeListener) {
        onChangeListeners.remove(listener)
    }

    private fun fireChange() {
        onChangeListeners.forEach { it.onThemeChange(_activeTheme) }
    }

    val prefs = AppPrefs.getInstance().registerProvider(::ThemePrefs)

    fun saveTheme(theme: Theme.Custom) {
        ThemeFilesManager.saveThemeFiles(theme)
        customThemes.indexOfFirst { it.name == theme.name }.also {
            if (it >= 0) customThemes[it] = theme else customThemes.add(0, theme)
        }
        if (activeTheme.name == theme.name) {
            activeTheme = theme
        }
    }

    fun deleteTheme(name: String) {
        customThemes.find { it.name == name }?.also {
            ThemeFilesManager.deleteThemeFiles(it)
            customThemes.remove(it)
        }
        if (activeTheme.name == name) {
            activeTheme = evaluateActiveTheme()
        }
    }

    fun setNormalModeTheme(theme: Theme) {
        // `normalModeTheme.setValue(theme)` would trigger `onThemePrefsChange` listener,
        // which calls `fireChange()`.
        // `activateTheme`'s setter would also trigger `fireChange()` when theme actually changes.
        // write to backing property directly to avoid unnecessary `fireChange()`
        _activeTheme = theme.withPlate().withAccent()
        prefs.normalModeTheme.setValue(theme)
    }

    private val keepKeys get() = prefs.keepKeyColor.getValue()

    private fun evaluateActiveTheme() = pickTheme().withAccent()

    /** 和面板颜色一样只动壁纸取色主题 */
    private fun Theme.withAccent(): Theme {
        if (this !is Theme.Monet || !prefs.accentOnKeyboard.getValue()) return this
        val tones = AppAccent.current.tones(FcitxApplication.getInstance(), isDark)
        return copy(genericActiveBackgroundColor = tones.fill, genericActiveForegroundColor = tones.on)
    }

    private fun pickTheme(): Theme {
        val followHost = prefs.followHostAppearance.getValue()
        val plate = hostLook.plate
        if (followHost && plate != null && prefs.followSystemDayNightTheme.getValue()) {
            val base = (if (PlateColor.isDark(plate.color, hostLook.dark)) prefs.darkModeTheme else prefs.lightModeTheme).getValue()
            if (base is Theme.Monet) return base.onPlate(plate, keepKeys)
        }
        return if (prefs.followSystemDayNightTheme.getValue()) {
            val dark = if (followHost) plate?.let { PlateColor.isDark(it.color, hostLook.dark) } ?: hostLook.dark ?: isDarkMode else isDarkMode
            if (dark) prefs.darkModeTheme else prefs.lightModeTheme
        } else {
            prefs.normalModeTheme
        }.getValue().withPlate()
    }

    /** 只动壁纸取色主题；用户自己挑的预设、自定义主题保持原样 */
    private fun Theme.withPlate() =
        if (prefs.followHostAppearance.getValue() && this is Theme.Monet && !hostLook.wallpaper) onNeutralPlate(keepKeys) else this

    @Keep
    private val onThemePrefsChange = ManagedPreferenceProvider.OnChangeListener { key ->
        if (key == prefs.accentOnKeyboard.key || key == prefs.keepKeyColor.key || prefs.dayNightModePrefNames.contains(key)) {
            activeTheme = evaluateActiveTheme()
        } else {
            if (key == prefs.followHostAppearance.key) {
                hostLook = HostLook()
                _activeTheme = evaluateActiveTheme()
            }
            fireChange()
        }
    }

    @Keep
    private val onAccentChange = ManagedPreference.OnChangeListener<AppAccent> { _, _ ->
        activeTheme = evaluateActiveTheme()
    }

    @Keep
    private val onAccentColorChange = ManagedPreference.OnChangeListener<Int> { _, _ ->
        activeTheme = evaluateActiveTheme()
    }

    fun init(configuration: Configuration) {
        isDarkMode = configuration.isDarkMode()
        // fire all `OnThemeChangedListener`s on theme preferences change
        prefs.registerOnChangeListener(onThemePrefsChange)
        AppPrefs.getInstance().advanced.appAccent.registerOnChangeListener(onAccentChange)
        AppPrefs.getInstance().internal.accentColor.registerOnChangeListener(onAccentColorChange)
        _activeTheme = evaluateActiveTheme()
    }

    fun onSystemPlatteChange(newConfig: Configuration) {
        isDarkMode = newConfig.isDarkMode()
        // 应用多半会跟着系统一起变，等它重新报字色
        hostLook = HostLook()
        monetThemes = listOf(ThemeMonet.getLight(), ThemeMonet.getDark())
        // `ManagedThemePreference` finds a theme with same name in `getAllThemes()`
        // thus `evaluateActiveTheme()` should be called after updating `monetThemes`
        activeTheme = evaluateActiveTheme()
    }

    @RequiresApi(Build.VERSION_CODES.N)
    fun syncToDeviceEncryptedStorage() {
        val ctx = appContext.createDeviceProtectedStorageContext()
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        sp.edit {
            prefs.managedPreferences.forEach {
                it.value.putValueTo(this@edit)
            }
        }
    }

}