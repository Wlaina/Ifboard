/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.picker

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.keyboard.*
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.constraintlayout.above
import splitties.views.dsl.constraintlayout.after
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.matchConstraints
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.imageResource

@SuppressLint("ViewConstructor")
class PickerLayout(
    context: Context,
    theme: Theme,
    switchKey: KeyDef,
    current: PickerWindow.Key? = null,
    /** Gboard style: scroll the grid vertically instead of paging horizontally */
    val vertical: Boolean = false,
    /** 符号面板采用左侧竖排分类 + 右侧网格的左右分栏布局 */
    val sidebar: Boolean = false
) : ConstraintLayout(context) {

    /** vertical layout manager that can be frozen while a popup keyboard is shown */
    class ListLayoutManager(context: Context) : LinearLayoutManager(context) {
        var scrollEnabled = true
        override fun canScrollVertically() = scrollEnabled && super.canScrollVertically()
    }

    /** 弹出长按关联符号小窗时冻结网格滚动，防止手势冲突 */
    class SymbolGridLayoutManager(context: Context, spanCount: Int) : GridLayoutManager(context, spanCount) {
        var scrollEnabled = true
        override fun canScrollVertically() = scrollEnabled && super.canScrollVertically()
    }

    class Keyboard(context: Context, theme: Theme, switchKey: KeyDef, current: PickerWindow.Key?) : BaseKeyboard(
        context, theme, listOf(bottomRow(switchKey, current))
    ) {

        class PunctuationKey(val symbol: String, percentWidth: Float = 0.1f) : KeyDef(
            Appearance.Text(
                displayText = symbol,
                textSize = 23f,
                percentWidth = percentWidth,
                variant = Appearance.Variant.Alternative
            ),
            setOf(
                Behavior.Press(KeyAction.FcitxKeyAction(symbol))
            )
        )

        companion object {
            /** 底排按键；「面板返回键放在右边」打开时，返回键挪到退格 / 回车左边，右手拇指够得着 */
            private fun bottomRow(switchKey: KeyDef, current: PickerWindow.Key?): List<KeyDef> {
                val backRight = org.fcitx.fcitx5.android.data.prefs.AppPrefs.getInstance()
                    .keyboard.panelBackButtonRight.getValue()
                return if (current == PickerWindow.Key.Emoji || current == PickerWindow.Key.Emoticon) {
                    // Gboard style emoji bar: 返回 / emoji / :-) / space / backspace
                    val back = LayoutSwitchKey("返回", TextKeyboard.Name, 0.15f, KeyDef.Appearance.Variant.Alternative)
                    val emoji = ImagePickerSwitchKey(
                        R.drawable.ic_gb_sentiment_satisfied, PickerWindow.Key.Emoji, 0.15f,
                        if (current == PickerWindow.Key.Emoji) KeyDef.Appearance.Variant.Accent else KeyDef.Appearance.Variant.Normal
                    )
                    val emoticon = TextPickerSwitchKey(
                        ":-)", PickerWindow.Key.Emoticon, 0.15f,
                        if (current == PickerWindow.Key.Emoticon) KeyDef.Appearance.Variant.Accent else KeyDef.Appearance.Variant.Normal
                    )
                    if (backRight) listOf(emoji, emoticon, SpaceKey(), back, BackspaceKey())
                    else listOf(back, emoji, emoticon, SpaceKey(), BackspaceKey())
                } else {
                    // 符号面板改为滚动网格后右侧不再固定退格键，统一补在回车左侧支持长按连删
                    val back = LayoutSwitchKey("ABC", TextKeyboard.Name, 0.14f)
                    val comma = PunctuationKey(",", 0.09f)
                    val period = PunctuationKey(".", 0.09f)
                    val backspace = BackspaceKey(0.13f)
                    val enter = ReturnKey(0.14f)
                    if (backRight) listOf(comma, switchKey, SpaceKey(), period, back, backspace, enter)
                    else listOf(back, comma, switchKey, SpaceKey(), period, backspace, enter)
                }
            }
        }

        override fun onReturnDrawableUpdate(returnDrawable: Int) {
            findViewById<ImageKeyView>(R.id.button_return)?.img?.imageResource = returnDrawable
        }
    }

    val embeddedKeyboard = Keyboard(context, theme, switchKey, current)

    /** 现在没有哪一页用它：真用到才建 */
    val pager by lazy { view(::ViewPager2) { } }

    val listLayoutManager = ListLayoutManager(context)

    val list = RecyclerView(context).apply {
        layoutManager = listLayoutManager
        overScrollMode = OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        itemAnimator = null
    }

    val symbolCategoryList by lazy {
        RecyclerView(context).apply {
            id = View.generateViewId()
            layoutManager = LinearLayoutManager(context)
            overScrollMode = OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            itemAnimator = null
            clipToPadding = false
            setPadding(0, dp(2), 0, dp(2))
        }
    }

    val symbolGridLayoutManager by lazy {
        SymbolGridLayoutManager(context, SymbolData.MIN_COLUMNS)
    }

    val symbolGrid by lazy {
        RecyclerView(context).apply {
            layoutManager = symbolGridLayoutManager
            overScrollMode = OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            itemAnimator = null
            clipToPadding = false
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
    }

    val symbolEmptyView by lazy {
        TextView(context).apply {
            text = "暂无最近使用的符号"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(theme.altTextOnPanel)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
    }

    val symbolRightPane by lazy {
        FrameLayout(context).apply {
            addView(symbolGrid, FrameLayout.LayoutParams(matchParent, matchParent))
            addView(symbolEmptyView, FrameLayout.LayoutParams(matchParent, matchParent))
        }
    }

    private val symbolDivider by lazy {
        View(context).apply {
            id = View.generateViewId()
            backgroundColor = theme.dividerColor
        }
    }

    val symbolContent by lazy {
        constraintLayout {
            add(symbolCategoryList, lParams(matchConstraints, matchConstraints) {
                topOfParent()
                bottomOfParent()
                startOfParent()
                matchConstraintPercentWidth = 0.18f
            })
            add(symbolDivider, lParams(dp(1), matchConstraints) {
                topOfParent(dp(6))
                bottomOfParent(dp(6))
                after(symbolCategoryList)
            })
            add(symbolRightPane, lParams(matchConstraints, matchConstraints) {
                topOfParent()
                bottomOfParent()
                after(symbolDivider)
                endOfParent()
            })
        }
    }

    val tabsUi = PickerTabsUi(context, theme)

    val paginationUi = PickerPaginationUi(context, theme)

    init {
        val content: View = when {
            sidebar -> symbolContent
            vertical -> list
            else -> pager
        }
        add(content, lParams {
            topOfParent()
            centerHorizontally()
            above(embeddedKeyboard)
        })
        add(embeddedKeyboard, lParams {
            below(content)
            centerHorizontally()
            bottomOfParent()
            matchConstraintPercentHeight = 0.25f
        })
        if (!vertical && !sidebar) add(paginationUi.root, lParams(matchConstraints, dp(2)) {
            centerHorizontally()
            below(pager, dp(-1))
        })
    }
}