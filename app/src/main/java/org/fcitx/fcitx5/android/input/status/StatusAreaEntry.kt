/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.status

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.annotation.DrawableRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.Action
import splitties.resources.drawable

sealed class StatusAreaEntry(
    val label: String,
    @DrawableRes
    val icon: Int,
    val active: Boolean
) {
    class Android(label: String, icon: Int, val type: Type, active: Boolean = false) :
        StatusAreaEntry(label, icon, active) {
        enum class Type {
            InputMethod,
            ReloadConfig,
            Keyboard,
            ThemeList,
            FloatingKeyboard,
            AutoSpace,
            ClipSync,
            Transfer,
            // 原来写死在菜单栏上的按钮，现在和磁贴一样可以自由摆放
            Translate,
            Undo,
            Clipboard,
            Emoji,
            Settings,
            // 新功能
            SyncDict,
            OneHanded,
            TextEditing,
            PasswordManager,
            // 切换到别的输入法（和长按地球键一样，在键盘里展开输入法列表），可以放到菜单栏
            SwitchInputMethod,
            // 给当前应用单独指定键盘深浅（见 HostAppearance）
            AppColor,
            // 直接在键盘上拖着调高度
            Resize,
            Handwriting,
            HideKeyboard,
            Phrases,
            // 语音输入：菜单栏最右边换成「收起键盘」、空格长按也另有用处时，从这里说话
            Voice,
            Private,
            // 磁贴页末尾固定的「编辑」格子（不参与排序，也不能放到菜单栏）
            EditLayout
        }
    }

    /** @param glyph 没有图标时拿来当图标的一两个字 */
    class Fcitx(val action: Action, label: String, icon: Int, active: Boolean, val glyph: String = "") :
        StatusAreaEntry(label, icon, active)

    fun image(ctx: Context): Drawable? =
        if (icon == 0 && this is Fcitx) GlyphDrawable(glyph, ctx.resources.displayMetrics.density)
        else ctx.drawable(icon)?.mutate()

    /** 用于记住菜单排序的稳定标识 */
    val orderKey: String
        get() = when (this) {
            is Android -> "a:" + type.name
            is Fcitx -> "f:" + RimeSwitch.stableName(action.name)
        }

    companion object {
        /** 菜单栏开关是一个字的图标时取第一个字；有的字由两个编码单元组成，不能直接取第一个 */
        fun firstGlyph(s: String) = s.trim().let { if (it.isEmpty()) "…" else it.substring(0, it.offsetByCodePoints(0, 1)) }

        fun drawableFromIconName(icon: String) = when (icon) {
            // androidkeyboard
            "tools-check-spelling" -> R.drawable.ic_baseline_spellcheck_24
            // fcitx5-chinese-addons
            "fcitx-chttrans-active" -> R.drawable.ic_fcitx_status_chttrans_trad
            "fcitx-chttrans-inactive" -> R.drawable.ic_fcitx_status_chttrans_simp
            "fcitx-punc-active" -> R.drawable.ic_fcitx_status_punc_active
            "fcitx-punc-inactive" -> R.drawable.ic_fcitx_status_punc_inactive
            "fcitx-fullwidth-active" -> R.drawable.ic_fcitx_status_fullwidth_active
            "fcitx-fullwidth-inactive" -> R.drawable.ic_fcitx_status_fullwidth_inactive
            "fcitx-remind-active" -> R.drawable.ic_fcitx_status_prediction_active
            "fcitx-remind-inactive" -> R.drawable.ic_fcitx_status_prediction_inactive
            // fcitx5-unikey
            "document-edit" -> R.drawable.ic_baseline_edit_24
            "character-set" -> R.drawable.ic_baseline_text_format_24
            "edit-find" -> R.drawable.ic_baseline_search_24
            "fcitx_rime_deploy" -> R.drawable.ic_gb_refresh
            "fcitx_rime_sync" -> R.drawable.ic_baseline_sync_24
            // 不认得的一律用名字的第一个字，比一个看不懂的符号强
            else -> 0
        }

        fun fromAction(it: Action): Fcitx {
            val active = it.icon.endsWith("-active") || it.isChecked
            val look = RimeSwitch.lookOf(it.name, it.shortText)
            return Fcitx(
                it, look?.label ?: it.shortText, drawableFromIconName(it.icon), look?.active ?: active,
                look?.glyph ?: firstGlyph(it.shortText.substringBefore(" → "))
            )
        }
    }
}