/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「主题与颜色」分类页 —— 键盘皮肤、主色、跟随应用、面板质感和流光
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreference
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.BorderBeam
import org.fcitx.fcitx5.android.input.ExactColorKeeper
import org.fcitx.fcitx5.android.input.HostColorService
import org.fcitx.fcitx5.android.ui.common.AppAccent
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryAppearanceFragment : CategoryPreferenceFragment(
    ThemeManager.prefs,
    AppPrefs.getInstance().advanced
) {

    private val args by lazyRoute<SettingsRoute.CategoryAppearance>()

    private val followSystemDayNightTheme = ThemeManager.prefs.followSystemDayNightTheme
    private var followSwitchPref: SwitchPreference? = null
    private var skinPref: SkinPreference? = null
    private var exactColorPref: Preference? = null
    private var keepKeyColorPref: Preference? = null
    private var beamPrefs: List<Preference> = emptyList()
    private var beamCustomPref: Preference? = null
    private var resumed = false

    private val themeListener = ManagedPreferenceProvider.OnChangeListener { key ->
        if (key.startsWith("ifb_border_beam")) refreshBeam()
    }

    private val followHost = ThemeManager.prefs.followHostAppearance
    private val followHostListener = ManagedPreference.OnChangeListener<Boolean> { _, _ -> refreshFollowHost() }

    private val followListener = ManagedPreference.OnChangeListener<Boolean> { _, v ->
        if (!resumed) {
            followSwitchPref?.isChecked = v
        }
        skinPref?.refresh()
    }

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        followSystemDayNightTheme.registerOnChangeListener(followListener)
        followHost.registerOnChangeListener(followHostListener)
        ThemeManager.prefs.registerOnChangeListener(themeListener)
    }

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val themePrefs = ThemeManager.prefs

        screen.addSection("键盘皮肤") {
            skinPref = SkinPreference(context) { navigateWithAnim(SettingsRoute.Theme(it)) }.also { addPreference(it) }
            addManaged(themePrefs, "follow_system_dark_mode")
            followSwitchPref = findPreference(followSystemDayNightTheme.key)
            followSwitchPref?.setOnPreferenceChangeListener { _, on ->
                // 关掉时留住眼前这套皮肤，别突然换成另一套
                if (on == false) themePrefs.normalModeTheme.setValue(
                    (if (ThemeManager.isSystemDark) themePrefs.darkModeTheme else themePrefs.lightModeTheme).getValue()
                )
                true
            }
        }

        screen.addSection("按钮和开关的颜色") {
            addPreference(AccentPreference(context) {
                activity?.let(AppAccent::applyTo)
                listView?.adapter?.notifyDataSetChanged()
            })
            addManaged(themePrefs, "ifb_accent_on_keyboard")
        }

        screen.addSection("跟随应用") {
            addManaged(themePrefs, "ifb_follow_host_appearance", "ifb_keep_key_color")
            keepKeyColorPref = findPreference("ifb_keep_key_color")
            if (HostColorService.supported) {
                exactColorPref = addKeyedPreference("ifb_exact_color", "精确取色") { openExactColor() }
            }
            refreshFollowHost()
        }

        screen.addSection("面板质感") {
            addManaged(themePrefs, "ifb_panel_corners", "ifb_glass_effect", "navbar_background")
        }

        screen.addSection("流光和动画") {
            addManaged(themePrefs, "ifb_border_beam", "ifb_border_beam_mode", "ifb_border_beam_level", "ifb_border_beam_color")
            beamPrefs = listOf("ifb_border_beam_mode", "ifb_border_beam_level", "ifb_border_beam_color").mapNotNull { findPreference(it) }
            beamCustomPref = addKeyedPreference("ifb_border_beam_custom_pick", "流光的颜色") {
                AccentPicker.show(requireContext(), themePrefs.borderBeamCustom.getValue()) {
                    themePrefs.borderBeamCustom.setValue(it)
                    refreshBeam()
                }
            }
            refreshBeam()
            addManaged(AppPrefs.getInstance().advanced, "disable_animation")
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        skinPref?.refresh()
        refreshFollowHost()
        followSwitchPref?.isChecked = followSystemDayNightTheme.getValue()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
    }

    override fun onDestroy() {
        followSystemDayNightTheme.unregisterOnChangeListener(followListener)
        followHost.unregisterOnChangeListener(followHostListener)
        ThemeManager.prefs.unregisterOnChangeListener(themeListener)
        super.onDestroy()
    }

    /** 这两项只有开着「键盘颜色跟随应用」才用得上，关掉就一起收起来，选过的留着 */
    private fun refreshFollowHost() {
        keepKeyColorPref?.isVisible = followHost.getValue()
        val pref = exactColorPref ?: return
        pref.isVisible = followHost.getValue()
        pref.summary = if (HostColorService.isEnabled(pref.context)) "已开启，键盘会带上页面的色调"
        else if (ExactColorKeeper.isLost(pref.context)) "被系统关掉了，点这里重新打开"
        else "未开启。开启后键盘带上页面的色调，需要无障碍权限"
    }

    private fun refreshBeam() {
        val prefs = ThemeManager.prefs
        val on = prefs.borderBeam.getValue()
        beamPrefs.forEach { it.isVisible = on }
        beamCustomPref?.isVisible = on && prefs.borderBeamColor.getValue() == BorderBeam.Tint.Custom
        beamCustomPref?.summary = AccentPicker.format(prefs.borderBeamCustom.getValue()) + "，点按更换"
    }

    private fun openExactColor() {
        val ctx = requireContext()
        val open = { runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }; Unit }
        if (HostColorService.isEnabled(ctx)) return open()
        AlertDialog.Builder(ctx)
            .setTitle("开启精确取色")
            .setMessage(
                "在接下来的无障碍设置里找到「Ifboard 精确取色」并打开。一般要往下翻，在「已下载的应用」或「已下载的服务」里。\n\n" +
                    "它做什么：键盘弹出时截一张屏，只读键盘上沿和屏幕底部那几行像素的颜色，读完立刻丢掉，不保存、不上传，也不读取界面上的文字。\n\n" +
                    "系统会提示它能「查看和控制屏幕」，这是对所有无障碍服务的统一说法。\n\n" +
                    "如果开关点不动：到系统的应用信息页打开 Ifboard，点右上角菜单，选「允许受限制的设置」。\n\n" +
                    "有些银行、支付类应用发现手机开着无障碍服务会提醒或限制使用，遇到时可以先关掉。"
            )
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("去开启") { _, _ -> open() }
            .create().showWarm()
    }
}
