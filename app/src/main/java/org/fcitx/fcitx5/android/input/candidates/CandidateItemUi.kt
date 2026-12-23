/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates

import android.content.Context
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.utils.pressHighlightDrawable
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.gravityCenter

class CandidateItemUi(override val ctx: Context, val theme: Theme) : Ui {

    /** 设置「候选词后面显示拼音」；改了会重建键盘视图，这里读一次就行 */
    private val showPinyin = AppPrefs.getInstance().keyboard.candidateShowPinyin.getValue()

    companion object {
        private val PINYIN = Regex("^~?[a-zA-Zāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüêńňǹḿ'’ ]*[a-zA-Zāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüêńňǹḿ][a-zA-Zāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüêńňǹḿ'’ ]*$")

        /** 九键、拼音提示等写在候选后面的纯拼音（yi yang、~ang、nǐ hǎo）；错音提示等别的注释不算 */
        fun looksLikePinyin(comment: String): Boolean = PINYIN.matches(comment.trim())

        /** 后面的注释显示不显示 */
        fun showsComment(candidate: CandidateWord, showPinyin: Boolean): Boolean =
            candidate.comment.isNotBlank() && (showPinyin || !looksLikePinyin(candidate.comment))

        /** 屏幕上真正会出现的文字；量宽度要用它，藏起来的注释不能占地方 */
        fun visibleText(candidate: CandidateWord, showPinyin: Boolean): String =
            if (showsComment(candidate, showPinyin)) candidate.textWithComment() else candidate.text
    }

    private val text = view(::AutoScaleTextView) {
        scaleMode = AutoScaleTextView.Mode.Proportional
        textSize = 20f // sp
        isSingleLine = true
        gravity = gravityCenter
        setTextColor(theme.candidateTextColor)
        typeface = org.fcitx.fcitx5.android.input.keyboard.GboardFont.get(ctx) ?: typeface
    }

    override val root = view(::CustomGestureView) {
        background = pressHighlightDrawable(theme.keyPressHighlightColor)

        /**
         * candidate long press feedback is handled by [org.fcitx.fcitx5.android.input.BaseInputView.showCandidateActionMenu]
         */
        longPressFeedbackEnabled = false

        add(text, lParams(wrapContent, matchParent) {
            gravity = gravityCenter
        })
    }

    private val pickedBackground by lazy {
        val color = theme.genericActiveBackgroundColor
        android.graphics.drawable.InsetDrawable(
            android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 10f * ctx.resources.displayMetrics.density
                setColor(android.graphics.Color.argb(72, android.graphics.Color.red(color), android.graphics.Color.green(color), android.graphics.Color.blue(color)))
            },
            (2 * ctx.resources.displayMetrics.density).toInt(), (5 * ctx.resources.displayMetrics.density).toInt(),
            (2 * ctx.resources.displayMetrics.density).toInt(), (5 * ctx.resources.displayMetrics.density).toInt()
        )
    }
    private val normalBackground = root.background

    /** 滑动选词时正停在这个词上 */
    var picked = false
        set(value) {
            if (field == value) return
            field = value
            root.background = if (value) pickedBackground else normalBackground
        }

    fun updateCandidate(candidate: CandidateWord) {
        val fg = theme.candidateTextColor
        val altFg = theme.candidateCommentColor
        val showComment = showsComment(candidate, showPinyin)
        text.text = buildSpannedString {
            color(fg) {
                append(candidate.text)
            }
            if (showComment) {
                if (candidate.spaceBetweenComment) {
                    append(" ")
                }
                color(altFg) {
                    append(candidate.comment)
                }
            }
        }
    }
}
