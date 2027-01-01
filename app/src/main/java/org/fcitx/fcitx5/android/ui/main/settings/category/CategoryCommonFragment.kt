/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「启用与权限」页 —— 从首页的状态卡片进入。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.widget.EditText
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.BackgroundStart
import org.fcitx.fcitx5.android.input.clipboard.Screenshots
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.fcitx.fcitx5.android.utils.lazyRoute

class CategoryCommonFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryCommon>()

    private var enablePref: Preference? = null
    private var bgStartPref: Preference? = null
    private var photoPref: Preference? = null

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context

        screen.addSection("启用键盘") {
            enablePref = addKeyedPreference(
                key = "ifb_common_enable_ime",
                title = "启用与切换键盘"
            ) {
                when {
                    !InputMethodUtil.isEnabled() -> InputMethodUtil.startSettingsActivity(ctx)
                    !InputMethodUtil.isSelected() -> InputMethodUtil.showPicker()
                    else -> InputMethodUtil.showPicker()
                }
            }
        }

        screen.addSection("试一试") {
            addPreference(TryInputPreference(ctx).apply {
                key = "ifb_common_try_input"
            })
        }

        screen.addSection("系统权限") {
            bgStartPref = addKeyedPreference(
                key = "ifb_common_bg_start",
                title = "后台弹出界面权限",
                summary = "允许从键盘打开设置、剪贴板编辑和语音麦克风授权页"
            ) {
                BackgroundStart.openPermissionPage(requireActivity())
            }
            photoPref = addKeyedPreference(
                key = "ifb_common_photos",
                title = "照片权限"
            ) {
                org.fcitx.fcitx5.android.ui.main.PhotoPermissionActivity.ask(requireActivity())
            }
        }

        refreshAllDynamicStates()
    }

    override fun onResume() {
        super.onResume()
        refreshAllDynamicStates()
    }

    private fun refreshAllDynamicStates() {
        refreshEnableStatus()
        refreshBgStartSummary()
        photoPref?.summary = when (Screenshots.access(context ?: return)) {
            Screenshots.Access.Full -> "已允许 · 截图会出现在键盘的剪贴板里"
            Screenshots.Access.Partial -> "照片权限受限，无法读取新截图。点击调整权限"
            Screenshots.Access.None -> "未授权，无法添加截图"
        }
    }

    private fun refreshEnableStatus() {
        val pref = enablePref ?: return
        val enabled = InputMethodUtil.isEnabled()
        val selected = InputMethodUtil.isSelected()
        when {
            !enabled -> {
                pref.title = "尚未启用 Ifboard 键盘"
                pref.summary = "请在系统设置中启用 Ifboard"
            }
            !selected -> {
                pref.title = "已启用，尚未设为默认输入法"
                pref.summary = "选择 Ifboard"
            }
            else -> {
                pref.title = "Ifboard 键盘已就绪"
                pref.summary = "切换输入法"
            }
        }
    }

    private fun refreshBgStartSummary() {
        val ctx = context ?: return
        val allowed = BackgroundStart.isAllowed(ctx)
        bgStartPref?.summary = when (allowed) {
            true -> "已允许 · 可正常从键盘打开设置、语音授权与剪贴板编辑页"
            false -> "未授权，请在系统设置中允许「后台弹出界面」"
            null -> "无法打开设置或剪贴板编辑时，请检查「后台弹出界面」权限"
        }
    }
}

/** 暖纸风格内嵌「试一试」输入测试卡片（普通输入框 + 密码输入框） */
private class TryInputPreference(context: Context) : Preference(context) {

    init {
        layoutResource = R.layout.ifb_pref_try_input
        isSelectable = false
        isPersistent = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val ctx = holder.itemView.context
        val p = WarmPaperUi.palette(ctx)
        fun styleInput(et: EditText?) {
            et ?: return
            et.setTextColor(p.text)
            et.setHintTextColor(p.muted)
            et.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = WarmPaperUi.dpf(ctx, 12f)
                setColor(p.surface)
                setStroke(maxOf(1, WarmPaperUi.dp(ctx, 1f)), p.borderStrong)
            }
        }
        styleInput(holder.findViewById(R.id.ifb_try_plain_input) as? EditText)
        styleInput(holder.findViewById(R.id.ifb_try_password_input) as? EditText)
    }
}
