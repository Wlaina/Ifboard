/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.bar.ui

import android.content.Context
import android.transition.Slide
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.View
import android.view.Gravity
import android.view.animation.AlphaAnimation
import android.view.animation.AnimationSet
import android.view.animation.TranslateAnimation
import android.widget.FrameLayout
import android.widget.Space
import android.widget.ViewAnimator
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.bar.AutofillApp
import org.fcitx.fcitx5.android.input.bar.AutofillPlace
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.bar.ui.idle.ButtonsBarUi
import org.fcitx.fcitx5.android.input.bar.ui.idle.ClipboardSuggestionUi
import org.fcitx.fcitx5.android.input.bar.ui.idle.InlineSuggestionsUi
import org.fcitx.fcitx5.android.input.bar.ui.idle.NumberRow
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.popup.PopupComponent
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.after
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.matchConstraints
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.matchParent
import splitties.views.imageResource
import timber.log.Timber

class IdleUi(
    override val ctx: Context,
    private val theme: Theme,
    private val popup: PopupComponent,
    private val commonKeyActionListener: CommonKeyActionListener
) : Ui {

    enum class State {
        Empty, Toolbar, Clipboard, NumberRow, InlineSuggestion
    }

    var currentState = State.Empty
        private set

    private val disableAnimation by AppPrefs.getInstance().advanced.disableAnimation

    private var inPrivate = false

    /** 磁贴页开着：菜单按钮变成叉 */
    var menuOpen = false
        set(value) {
            field = value
            updateMenuButtonIcon()
        }

    private val translateDirection by lazy {
        if (ctx.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_LTR) 1f else -1f
    }

    // Gboard style: static grid icon, no rotation
    private val menuButtonRotation
        get() = 0f

    val menuButton = ToolButton(ctx, R.drawable.ic_gb_grid_view, theme).apply {
        iconRotation = menuButtonRotation
    }

    val hideKeyboardButton = ToolButton(ctx, R.drawable.ic_baseline_arrow_drop_down_24, theme)

    /** 自动填充建议被划走后留下的按钮：临时顶替菜单栏最右边的按钮 */
    val autofillSlot = ToolButton(ctx, R.drawable.ic_gb_key, theme).apply {
        contentDescription = "显示自动填充"
    }

    /** 顶替语音键，或菜单栏收起、里面一个按钮都没有时放在语音键旁边 */
    val autofillKey = ToolButton(ctx, R.drawable.ic_gb_key, theme).apply {
        contentDescription = "显示自动填充"
        visibility = View.GONE
    }

    /** 密码框里菜单栏换成了数字行：图标排在数字后面，不然没有地方点 */
    val autofillNumberKey = ToolButton(ctx, R.drawable.ic_gb_key, theme).apply {
        contentDescription = "显示自动填充"
        visibility = View.GONE
    }

    fun setAutofillApp(app: AutofillApp) {
        for (b in listOf(autofillSlot, autofillKey, autofillNumberKey)) {
            b.setAppIcon(app.newIcon(), R.drawable.ic_gb_key, theme)
            b.contentDescription = app.label?.let { "显示 $it 的建议" } ?: "显示自动填充"
        }
    }

    fun setAutofillKeyVisible(visible: Boolean, state: State = currentState) {
        val onNumbers = visible && state == State.NumberRow
        if (onNumbers != (autofillNumberKey.visibility == View.VISIBLE)) {
            autofillNumberKey.visibility = if (onNumbers) View.VISIBLE else View.GONE
            numberRow.layoutParams = (numberRow.layoutParams as FrameLayout.LayoutParams).apply {
                marginEnd = if (onNumbers) ctx.dp(KawaiiBarComponent.HEIGHT) else 0
            }
        }
        val onVoice = visible && autofillPlace == AutofillPlace.VoiceKey
        val key = if (visible && !onVoice && state == State.Toolbar) buttonsUi.lastKey() else null
        val beside = !buttonsUi.setStandIn(key, autofillSlot) && visible
        // 语音键让出位置后，它旁边的图标会自己补到最右边
        hideKeyboardButton.visibility = if (onVoice) View.GONE else View.VISIBLE
        if (beside == (autofillKey.visibility == View.VISIBLE)) return
        autofillKey.visibility = if (beside) View.VISIBLE else View.GONE
        if (beside) autofillKey.popIn()
    }

    private val autofillPlace by AppPrefs.getInstance().keyboard.inlineSuggestionsPlace

    val emptyBar = Space(ctx)

    val buttonsUi = ButtonsBarUi(ctx, theme)

    val clipboardUi = ClipboardSuggestionUi(ctx, theme)

    val numberRow = NumberRow(ctx, theme).apply {
        visibility = View.GONE
    }

    val inlineSuggestionsBar = InlineSuggestionsUi(ctx)

    /** 语音条盖在工具栏上时调用：自动填充建议画在系统的独立图层上，工具栏变透明也盖不住，要直接藏起来 */
    fun setCoveredByVoice(covered: Boolean) {
        coveredByVoice = covered
        syncSuggestionsLayer(currentState)
    }

    private var coveredByVoice = false

    /** 建议条是透明的，没轮到它时必须收起来：留在上面会把下面一排按钮的点按全吃掉 */
    private fun syncSuggestionsLayer(state: State) {
        inlineSuggestionsBar.root.visibility = when {
            state != State.InlineSuggestion -> View.GONE
            coveredByVoice -> View.INVISIBLE
            else -> View.VISIBLE
        }
    }

    private val animator = ViewAnimator(ctx).apply {
        add(emptyBar, lParams(matchParent, matchParent))
        add(buttonsUi.root, lParams(matchParent, matchParent))
        add(clipboardUi.root, lParams(matchParent, matchParent))
        add(inlineSuggestionsBar.root, lParams(matchParent, matchParent))
    }

    private val inAnimation by lazy {
        AnimationSet(true).apply {
            duration = 200L
            addAnimation(AlphaAnimation(0f, 1f))
            // 2 stands for Animation.RELATIVE_TO_PARENT
            addAnimation(TranslateAnimation(2, -0.3f * translateDirection, 2, 0f, 0, 0f, 0, 0f))
        }
    }

    private val outAnimation by lazy {
        AnimationSet(true).apply {
            duration = 200L
            addAnimation(AlphaAnimation(1f, 0f))
            addAnimation(TranslateAnimation(2, 0f, 2, -0.3f * translateDirection, 0, 0f, 0, 0f))
        }
    }

    private val idleBody = constraintLayout {
        val size = dp(KawaiiBarComponent.HEIGHT)
        add(menuButton, lParams(size, size) {
            startOfParent()
            centerVertically()
        })
        add(hideKeyboardButton, lParams(size, size) {
            endOfParent()
            centerVertically()
        })
        add(autofillKey, lParams(size, size) {
            before(hideKeyboardButton)
            centerVertically()
        })
        add(animator, lParams(matchConstraints, matchParent) {
            after(menuButton)
            before(autofillKey)
            centerVertically()
        })
    }

    override val root = frameLayout {
        add(idleBody, lParams(matchParent, matchParent))
        add(numberRow, lParams(matchParent, matchParent))
        val size = dp(KawaiiBarComponent.HEIGHT)
        add(autofillNumberKey, lParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL))
    }

    fun privateMode(activate: Boolean = true) {
        if (activate == inPrivate) return
        inPrivate = activate
        updateMenuButtonIcon()
        updateMenuButtonContentDescription()
        updateMenuButtonRotation(instant = true)
    }

    private fun updateMenuButtonIcon() {
        menuButton.setIcon(
            if (menuOpen) R.drawable.ic_gb_close
            else if (inPrivate) R.drawable.ic_view_private
            else R.drawable.ic_gb_grid_view
        )
    }

    private fun updateMenuButtonContentDescription() {
        menuButton.contentDescription = when {
            inPrivate -> ctx.getString(R.string.private_mode)
            currentState == State.Toolbar -> ctx.getString(R.string.hide_toolbar)
            else -> ctx.getString(R.string.expand_toolbar)
        }
    }

    private fun updateMenuButtonRotation(instant: Boolean = false) {
        val targetRotation = menuButtonRotation
        menuButton.apply {
            if (targetRotation == iconRotation) return
            iconAnimate().cancel()
            if (!instant && !disableAnimation) {
                iconAnimate().setDuration(200L).rotation(targetRotation)
            } else {
                iconRotation = targetRotation
            }
        }
    }

    fun setHideKeyboardIsVoiceInput(isVoiceInput: Boolean, callback: View.OnClickListener) {
        if (isVoiceInput) {
            // Gboard style mic: filled icon on a round key-colored background
            hideKeyboardButton.setIcon(R.drawable.ic_gb_mic)
            hideKeyboardButton.setCircleBackground(theme.keyBackgroundColor)
            hideKeyboardButton.contentDescription = ctx.getString(R.string.switch_to_voice_input)
        } else {
            hideKeyboardButton.setIcon(R.drawable.ic_baseline_keyboard_arrow_down_24)
            hideKeyboardButton.setCircleBackground(null)
            hideKeyboardButton.contentDescription = ctx.getString(R.string.hide_keyboard)
        }
        hideKeyboardButton.setOnClickListener(callback)
    }

    private fun clearAnimation() {
        animator.inAnimation = null
        animator.outAnimation = null
    }

    private fun setAnimation() {
        animator.inAnimation = inAnimation
        animator.outAnimation = outAnimation
    }

    private fun enableSlideTransition(inTarget: View, outTarget: View, inGravity: Int, outGravity: Int) {
        val slideIn = Slide(inGravity).apply { duration = 200L }
        val slideOut = Slide(outGravity).apply { duration = 200L }
        slideIn.addTarget(inTarget)
        slideOut.addTarget(outTarget)
        val set = TransitionSet().apply {
            ordering = TransitionSet.ORDERING_TOGETHER
            addTransition(slideIn)
            addTransition(slideOut)
        }
        TransitionManager.beginDelayedTransition(root, set)
    }

    fun updateState(state: State, fromUser: Boolean = false) {
        Timber.d("Switch idle ui to $state")
        if (
            !fromUser ||
            disableAnimation ||
            (state == State.InlineSuggestion || currentState == State.InlineSuggestion) ||
            (state == State.NumberRow || currentState == State.NumberRow)
        ) {
            clearAnimation()
        } else {
            setAnimation()
        }
        when (state) {
            State.Empty -> animator.displayedChild = 0
            State.Toolbar -> animator.displayedChild = 1
            State.Clipboard -> animator.displayedChild = 2
            State.NumberRow -> {}
            State.InlineSuggestion -> animator.displayedChild = 3
        }
        syncSuggestionsLayer(state)
        if (state == State.NumberRow) {
            numberRow.keyActionListener = commonKeyActionListener.listener
            numberRow.popupActionListener = popup.listener
            if (fromUser && !disableAnimation) {
                enableSlideTransition(numberRow, idleBody, Gravity.END, Gravity.START)
            }
            numberRow.visibility = View.VISIBLE
            idleBody.visibility = View.GONE
        } else if (currentState == State.NumberRow) {
            if (fromUser && !disableAnimation) {
                enableSlideTransition(idleBody, numberRow, Gravity.START, Gravity.END)
            }
            idleBody.visibility = View.VISIBLE
            numberRow.visibility = View.GONE
            numberRow.keyActionListener = null
            numberRow.popupActionListener = null
            popup.dismissAll()
        }
        currentState = state
        updateMenuButtonContentDescription()
        updateMenuButtonRotation(instant = !fromUser)
    }
}
