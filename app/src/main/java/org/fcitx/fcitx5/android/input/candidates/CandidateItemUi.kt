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
import org.fcitx.fcitx5.android.ifboard.CompletionsStore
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

    /** 修改候选字号、拼音显示或已学习标记设置会重建键盘视图，只需在创建时读取 */
    private val keyboard = AppPrefs.getInstance().keyboard
    private val showPinyin = keyboard.candidateShowPinyin.getValue()
    private val learnedMark = keyboard.candidateLearnedMark.getValue()

    companion object {
        private val PINYIN = Regex("^~?[a-zA-Zāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüêńňǹḿ'’ ]*[a-zA-Zāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüêńňǹḿ][a-zA-Zāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüêńňǹḿ'’ ]*$")

        /** 九键、拼音提示等写在候选后面的纯拼音（yi yang、~ang、nǐ hǎo）；错音提示等别的注释不算 */
        fun looksLikePinyin(comment: String): Boolean = PINYIN.matches(CandidateLearnedMark.strip(comment).trim())

        /** 后面的注释显示不显示 */
        fun showsComment(candidate: CandidateWord, showPinyin: Boolean): Boolean {
            val clean = CandidateLearnedMark.strip(candidate.comment)
            return clean.isNotBlank() && (showPinyin || !looksLikePinyin(clean))
        }

        /** 屏幕上真正会出现的文字；量宽度要用它，藏起来的注释不能占地方 */
        fun visibleText(
            candidate: CandidateWord,
            showPinyin: Boolean,
            learnedMark: CandidateLearnedMark = CandidateLearnedMark.Off
        ): String {
            val cleanComment = CandidateLearnedMark.strip(candidate.comment)
            val show = cleanComment.isNotBlank() && (showPinyin || !looksLikePinyin(cleanComment))
            val markPad = if (learnedMark != CandidateLearnedMark.Off && CandidateLearnedMark.isMarked(candidate.comment)) "·" else ""
            val body = buildString {
                append(candidate.text)
                append(markPad)
                if (show) {
                    if (candidate.spaceBetweenComment) append(" ")
                    append(cleanComment)
                }
            }
            return CompletionsStore.singleLine(body)
        }
    }

    private val text = view(::AutoScaleTextView) {
        scaleMode = AutoScaleTextView.Mode.Fit
        textSize = keyboard.candidateFontSize.getValue().toFloat()
        isSingleLine = true
        gravity = gravityCenter
        setTextColor(theme.candidateTextColor)
        typeface = org.fcitx.fcitx5.android.input.keyboard.GboardFont.get(ctx) ?: typeface
        keyboard.candidateWeight.getValue().applyTo(this)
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

    private var lead: Int? = null

    /** 字从格子左边 [px] 处开始，好和上面的拼音对齐；null 是照常居中 */
    fun setLead(px: Int?) {
        if (lead == px) return
        lead = px
        val side = root.paddingRight
        root.setPadding(px ?: side, root.paddingTop, side, root.paddingBottom)
        text.layoutParams = (text.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
            gravity = if (px == null) android.view.Gravity.CENTER else android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        }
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
        val cleanComment = CandidateLearnedMark.strip(candidate.comment)
        val showComment = cleanComment.isNotBlank() && (showPinyin || !looksLikePinyin(cleanComment))
        val markSpan = if (learnedMark != CandidateLearnedMark.Off && CandidateLearnedMark.isMarked(candidate.comment)) {
            CandidateLearnedMark.createSpan(ctx, learnedMark, altFg, text.textSize)
        } else null
        text.text = buildSpannedString {
            color(fg) {
                append(CompletionsStore.singleLine(candidate.text))
            }
            if (markSpan != null) {
                val start = length
                append("\u200B")
                setSpan(markSpan, start, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (showComment) {
                if (candidate.spaceBetweenComment) {
                    append(" ")
                }
                color(altFg) {
                    append(cleanComment)
                }
            }
        }
    }
}
