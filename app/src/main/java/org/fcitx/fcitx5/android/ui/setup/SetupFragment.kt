/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.setup

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.ifLogoBadge
import org.fcitx.fcitx5.android.utils.serializable

/** 引导最前面、不做键盘就用不了的两步：在系统里打开、设为默认 */
class SetupFragment : Fragment() {

    private val page: SetupPage by lazy { requireArguments().serializable(PAGE)!! }

    private lateinit var ui: GuideUi
    private var button: TextView? = null
    private var tip: GuideUi.Card? = null
    private var done: GuideUi.Card? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        fun dp(v: Float) = WarmPaperUi.dp(ctx, v)
        ui = GuideUi(ctx)
        val enable = page == SetupPage.Enable
        val column = GuideColumn(ctx).apply {
            addView(ifLogoBadge(ctx, 56f), LinearLayout.LayoutParams(dp(56f), dp(56f)).apply { bottomMargin = dp(20f) })
        }
        if (enable) {
            ui.heading(column, "先打开 Ifboard", "在系统列表中打开 Ifboard 旁的开关，启用后自动返回。")
            tip = ui.card(
                column, "系统会弹出一段提醒",
                "系统会提示输入法可能收集输入内容。常规输入在本机处理。"
            )
        } else {
            ui.heading(column, "设为默认键盘", "点「去选择」，在弹出的列表里选 Ifboard。")
            tip = ui.card(column, "切换回原键盘", "可在系统输入法设置中切换，原键盘仍保留。")
        }
        done = ui.card(column, if (enable) "已经打开了" else "已经是默认键盘了", "点「下一步」继续。").also { ui.select(it, true) }
        button = ui.button(column, if (enable) "去打开" else "去选择", primary = true) { page.start(requireContext()) }
        sync()
        // 和后面几页一样，上下留出「跳过」和「下一步」的位置
        return FrameLayout(ctx).apply {
            setPadding(0, dp(52f), 0, dp(52f))
            addView(ScrollView(ctx).apply {
                isFillViewport = true
                addView(column, ViewGroup.LayoutParams(-1, -2))
            }, ViewGroup.LayoutParams(-1, -1))
        }
    }

    /** 从系统设置或选择列表回来时，照实显示做完了没有 */
    fun sync() {
        val ok = page.isDone()
        button?.isVisible = !ok
        tip?.root?.isVisible = !ok
        done?.root?.isVisible = ok
    }

    override fun onResume() {
        super.onResume()
        sync()
    }

    override fun onDestroyView() {
        button = null
        tip = null
        done = null
        super.onDestroyView()
    }

    companion object {
        const val PAGE = "page"
    }
}
