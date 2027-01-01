/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input

import android.view.View
import android.os.Build
import android.view.WindowInsets
import android.widget.PopupMenu
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePrefs
import org.fcitx.fcitx5.android.utils.item
import org.fcitx.fcitx5.android.utils.styledColorCompat
import splitties.views.dsl.core.withTheme

abstract class BaseInputView(
    val service: FcitxInputMethodService,
    val fcitx: FcitxConnection,
    val theme: Theme
) : ConstraintLayout(service) {

    /**
     * Update UI (from cached events in FcitxAPI) to match fcitx's state, before ready to receive real events
     */
    protected abstract fun onStartHandleFcitxEvent()

    protected abstract fun handleFcitxEvent(it: FcitxEvent<*>)

    private var eventHandlerJob: Job? = null

    private fun setupFcitxEventHandler() {
        eventHandlerJob = service.lifecycleScope.launch {
            fcitx.runImmediately { eventFlow }.collect {
                handleFcitxEvent(it)
            }
        }
    }

    var handleEvents = false
        set(value) {
            field = value
            if (field) {
                onStartHandleFcitxEvent()
                if (eventHandlerJob == null) {
                    setupFcitxEventHandler()
                }
            } else {
                eventHandlerJob?.cancel()
                eventHandlerJob = null
            }
        }

    protected open fun onCandidateDeleted(item: org.fcitx.fcitx5.android.ifboard.DictLearnManager.DeletedCandidate) = Unit

    private fun triggerCandidateAction(idx: Int, actionIdx: Int) {
        service.lifecycleScope.launch {
            val seqBefore = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                org.fcitx.fcitx5.android.ifboard.DictLearnManager.currentRimeDeleteSeq(service)
            }
            fcitx.runOnReady { triggerCandidateAction(idx, actionIdx) }
            val deleted = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                org.fcitx.fcitx5.android.ifboard.DictLearnManager.captureNewRimeDelete(service, seqBefore)
            } ?: return@launch
            if (deleted.kind == org.fcitx.fcitx5.android.ifboard.DictLearnManager.DeletedKind.RIME_BLOCK) {
                org.fcitx.fcitx5.android.ifboard.IfboardSync.requestLightPush(service)
            }
            onCandidateDeleted(deleted)
        }
    }

    private var candidateActionMenu: PopupMenu? = null

    val themedContext = context.withTheme(R.style.Theme_InputViewTheme)

    fun showCustomCandidateActionMenu(text: String, view: View, actionLabel: String, onAction: () -> Unit) {
        candidateActionMenu?.dismiss()
        candidateActionMenu = null
        InputFeedbacks.hapticFeedback(view, longPress = true)
        val menuContext = service.keyboardMenuContext()
        candidateActionMenu = KeyboardPopupMenu(service, view).apply {
            menu.add(buildSpannedString {
                bold {
                    color(menuContext.styledColorCompat(android.R.attr.colorAccent)) {
                        append(text)
                    }
                }
            }).apply {
                isEnabled = false
            }
            menu.item(actionLabel) {
                onAction()
            }
            setOnDismissListener {
                candidateActionMenu = null
            }
            show()
        }
    }

    fun showCandidateActionMenu(idx: Int, text: String, view: View) {
        candidateActionMenu?.dismiss()
        candidateActionMenu = null
        service.lifecycleScope.launch {
            val actions = fcitx.runOnReady { getCandidateActions(idx) }
            if (actions.isEmpty()) return@launch
            InputFeedbacks.hapticFeedback(view, longPress = true)
            val menuContext = service.keyboardMenuContext()
            candidateActionMenu = KeyboardPopupMenu(service, view).apply {
                menu.add(buildSpannedString {
                    bold {
                        color(menuContext.styledColorCompat(android.R.attr.colorAccent)) {
                            append(text)
                        }
                    }
                }).apply {
                    isEnabled = false
                }
                actions.forEach { action ->
                    menu.item(action.text) {
                        triggerCandidateAction(idx, action.id)
                    }
                }
                setOnDismissListener {
                    candidateActionMenu = null
                }
                show()
            }
        }
    }

    private val navbarBackground by ThemeManager.prefs.navbarBackground

    protected fun getNavBarBottomInset(windowInsets: WindowInsets): Int {
        // 小米系统的底部条盖在键盘上，手势条也算在它里面
        MiuiBottomBar.height.let { if (it > 0) return it }
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val full = navbarBackground == ThemePrefs.NavbarBackground.Full
        // vivo 横屏的小白条不管导航栏选哪种背景都画在键盘上，照样要让开
        if (!full && !(landscape && vivo)) return 0
        val insets = WindowInsetsCompat.toWindowInsetsCompat(windowInsets)
        val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
        val tappable = insets.getInsets(WindowInsetsCompat.Type.tappableElement()).bottom
        val flush = flushBottom
        val insetsBottom = org.fcitx.fcitx5.android.input.keyboard.KeyboardLayoutMetrics.systemBottomPx(
            navBarPx = navBars.bottom,
            gesturePx = insets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures()).bottom.takeIf { it > 0 }
                ?: insets.getInsets(WindowInsetsCompat.Type.systemGestures()).bottom,
            tappablePx = tappable,
            misreports = navBarMisreported,
            flush = flush,
            systemButtons = { systemDrawsButtons(rootView) }
        )
        if (!landscape) return insetsBottom
        if (!full && insetsBottom > 0) return 0 // 系统自己留了位置
        return org.fcitx.fcitx5.android.input.keyboard.KeyboardLayoutMetrics.bottomInsetPx(
            reportedPx = insetsBottom,
            tappablePx = tappable,
            landscape = true,
            systemButtons = systemDrawsButtons(rootView),
            overlaidHandle = !flush && insetsBottom <= 0 && navBars.left == 0 && navBars.right == 0 && vivo,
            density = resources.displayMetrics.density
        )
    }

    /** 原生系统会在输入法窗口底部画「收起」「切换键盘」两个按钮 */
    private fun systemDrawsButtons(v: android.view.View): Boolean = when {
        v === this || v.visibility != VISIBLE -> false
        v.javaClass.name.endsWith("navigationbar.KeyButtonView") -> v.width > 0 && v.height > 0
        v is android.view.ViewGroup -> (0 until v.childCount).any { systemDrawsButtons(v.getChildAt(it)) }
        else -> false
    }

    private val flushBottom by org.fcitx.fcitx5.android.data.prefs.AppPrefs.getInstance().keyboard.flushBottom

    /** LineageOS 21 起，小白条还在，导航条高度却报成 0 */
    private val navBarMisreported by lazy { context.packageManager.hasSystemFeature("org.lineageos.android") }

    /** vivo 横屏手势导航时系统报底部高度为 0，小白条却画在键盘上 */
    private val vivo = Build.MANUFACTURER.equals("vivo", ignoreCase = true)

    private val ignoreSystemWindowInsets by AppPrefs.getInstance().advanced.ignoreSystemWindowInsets

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (ignoreSystemWindowInsets) {
            // suppress view's own onApplyWindowInsets
            setOnApplyWindowInsetsListener { _, insets -> insets }
        } else {
            // on API 35+, we must call requestApplyInsets() manually after replacing views,
            // otherwise View#onApplyWindowInsets won't be called. ¯\_(ツ)_/¯
            requestApplyInsets()
        }
    }

    override fun onDetachedFromWindow() {
        handleEvents = false
        super.onDetachedFromWindow()
    }
}
