/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.bar.ui.idle

import android.content.Context
import com.google.android.flexbox.AlignItems
import com.google.android.flexbox.FlexboxLayout
import com.google.android.flexbox.JustifyContent
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.view

/**
 * 顶栏中间的功能按钮（Gboard 式均匀分布）。放哪些、什么顺序由用户在「编辑菜单栏与磁贴」里决定，
 * 见 [org.fcitx.fcitx5.android.input.status.QuickActionLayout]。
 */
class ButtonsBarUi(override val ctx: Context, private val theme: Theme) : Ui {

    override val root = view(::FlexboxLayout) {
        alignItems = AlignItems.CENTER
        justifyContent = JustifyContent.SPACE_EVENLY
    }

    private val buttons = LinkedHashMap<String, ToolButton>()
    private var lastKeys: List<String> = emptyList()

    /**
     * 按给定顺序显示按钮。顺序没变时只更新图标和开关状态，不重建按钮（避免打断按压动画）。
     * @param bind 新建按钮时绑定点击等行为
     */
    fun setEntries(entries: List<StatusAreaEntry>, bind: (ToolButton, StatusAreaEntry) -> Unit) {
        val keys = entries.map { it.orderKey }
        if (keys != lastKeys) {
            lastKeys = keys
            root.removeAllViews()
            buttons.clear()
            val size = ctx.dp(40)
            entries.forEach { e ->
                val btn = ToolButton(ctx, iconOf(e), theme).apply {
                    contentDescription = e.label
                }
                bind(btn, e)
                buttons[e.orderKey] = btn
                root.addView(btn, FlexboxLayout.LayoutParams(size, size))
            }
        }
        entries.forEach { e ->
            buttons[e.orderKey]?.apply {
                setIcon(iconOf(e))
                contentDescription = e.label
                // 开着的功能（翻译、单手模式、悬浮键盘……）加一个圆形底色，和 Gboard 一致
                setCircleBackground(if (e.active) theme.keyBackgroundColor else null)
            }
        }
    }

    fun button(key: String): ToolButton? = buttons[key]

    private fun iconOf(e: StatusAreaEntry) = if (e.icon != 0) e.icon else R.drawable.ic_baseline_code_24
}
