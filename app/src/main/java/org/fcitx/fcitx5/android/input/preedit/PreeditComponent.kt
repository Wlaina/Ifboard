/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.preedit

import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewOutlineProvider
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.FormattedText
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.Glass
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.dependency.context
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.mechdancer.dependency.Dependent
import org.mechdancer.dependency.UniqueComponent
import org.mechdancer.dependency.manager.ManagedHandler
import org.mechdancer.dependency.manager.managedHandler
import splitties.dimensions.dp

class PreeditComponent : UniqueComponent<PreeditComponent>(), Dependent, InputBroadcastReceiver,
    ManagedHandler by managedHandler() {

    companion object {
        const val CORNER_RADIUS_DP = 8f
        const val CAPSULE_RADIUS_DP = 13f
    }

    /** 改了会重建键盘，建的时候读一次就够 */
    val place = ThemeManager.prefs.preeditPlace.getValue()

    private val context by manager.context()
    private val theme by manager.theme()
    private val service by manager.inputMethodService()

    val bkgColor: Int by lazy {
        val keyBorder = ThemeManager.prefs.keyBorder.getValue()
        if (!keyBorder && theme is Theme.Builtin) theme.barColor else theme.backgroundColor
    }

    val ui by lazy {
        PreeditUi(context, theme, localLayout = true).apply {
            val capsule = place == PreeditPlace.Capsule
            val cornerPx = context.dp(if (capsule) CAPSULE_RADIUS_DP else CORNER_RADIUS_DP)
            root.background = GradientDrawable().apply {
                setColor(bkgColor)
                if (capsule) cornerRadius = cornerPx
                else cornerRadii = floatArrayOf(cornerPx, cornerPx, cornerPx, cornerPx, 0f, 0f, 0f, 0f)
            }
            root.setPadding(context.dp(place.padDp), context.dp(2), context.dp(place.padDp), context.dp(2))
            root.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    if (view.width <= 0 || view.height <= 0) return
                    if (capsule) return outline.setRoundRect(0, 0, view.width, view.height, minOf(cornerPx, view.height / 2f))
                    val r = cornerPx.toInt()
                    // 底部向下延伸圆角半径，仅裁剪出上圆下平轮廓以无缝贴合键盘顶边
                    outline.setRoundRect(0, 0, view.width, view.height + r, cornerPx)
                }
            }
            root.clipToOutline = true
            installTap(root)
            root.visibility = View.INVISIBLE
            root.addOnLayoutChangeListener { v, l, t, r, b, oldL, oldT, oldR, oldB ->
                if (l == oldL && t == oldT && r == oldR && b == oldB) return@addOnLayoutChangeListener
                if (v.visibility == View.VISIBLE) {
                    v.invalidateOutline()
                    Glass.invalidateBlur(v)
                }
            }
        }
    }

    /** 往下伸或往上抬（见 [PreeditSpot.shift]）。伸出去的那一截垫在内边距里，文字的位置不变 */
    fun shift(px: Int) {
        val root = ui.root
        val bottom = context.dp(2) + px.coerceAtLeast(0)
        if (root.paddingBottom != bottom) root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, bottom)
        root.translationY = px.toFloat()
    }

    /** 点了拼音栏的第几个字符；第二个参数是整段拼音 */
    var onTap: ((Int, String) -> Unit)? = null

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun installTap(root: View) {
        val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var moved = false
        root.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = ev.x; moved = false }
                android.view.MotionEvent.ACTION_MOVE -> if (kotlin.math.abs(ev.x - downX) > slop) moved = true
                android.view.MotionEvent.ACTION_UP -> if (!moved && !glidePreviewing) {
                    ui.offsetAt(ev.x, ev.y)?.let { i ->
                        org.fcitx.fcitx5.android.data.InputFeedbacks.hapticFeedback(root)
                        onTap?.invoke(i, ui.preeditText())
                    }
                }
            }
            true
        }
    }

    private var glidePreviewing = false
    private var lastInputPanelData: FcitxEvent.InputPanelEvent.Data? = null

    /** 拼音条露出来或收起来了 */
    var onShownChanged: (() -> Unit)? = null

    private fun syncRootVisibility() {
        val visible = ui.visible
        val wasVisible = ui.root.visibility == View.VISIBLE
        ui.root.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        if (visible != wasVisible) onShownChanged?.invoke()
        if (visible && !wasVisible) {
            ui.root.invalidateOutline()
            Glass.invalidateBlur(ui.root)
        }
    }

    private fun renderInputPanel(data: FcitxEvent.InputPanelEvent.Data) {
        if (service.inlinePreedit()) {
            ui.update(data.copy(preedit = FormattedText.Empty))
            return
        }
        val visualCursor = service.panelPreeditCursorFor(data.preedit)
        val display = if (visualCursor != data.preedit.cursor) {
            data.copy(preedit = data.preedit.copy(cursor = visualCursor))
        } else {
            data
        }
        ui.update(display)
    }

    /** 仅刷新独立拼音栏的视觉光标（不向引擎发送按键，保持整串候选） */
    fun updateCursor(preeditText: String, cursor: Int) {
        if (glidePreviewing || service.inlinePreedit()) return
        val data = lastInputPanelData ?: return
        if (data.preedit.isEmpty() || data.preedit.toString() != preeditText) return
        val clamped = cursor.coerceIn(0, preeditText.length)
        if (ui.preeditText() == preeditText && ui.cursorOffset() == clamped) return
        ui.update(data.copy(preedit = data.preedit.copy(cursor = clamped)))
        syncRootVisibility()
    }

    fun showGlidePreview(text: String) {
        if (text.isNotEmpty()) {
            glidePreviewing = true
            ui.updateOverride(text)
            syncRootVisibility()
            return
        }
        // 非滑行预览期间（例如展开候选栏导致 KeyboardWindow 卸载）不要误清活跃的拼音 preedit
        if (!glidePreviewing) return
        glidePreviewing = false
        val cached = lastInputPanelData
        if (cached != null) {
            renderInputPanel(cached)
        } else {
            ui.updateOverride("")
        }
        syncRootVisibility()
    }

    override fun onInputPanelUpdate(data: FcitxEvent.InputPanelEvent.Data) {
        if (glidePreviewing && data.preedit.isEmpty() && data.auxUp.isEmpty() && data.auxDown.isEmpty()) {
            return
        }
        glidePreviewing = false
        lastInputPanelData = data
        renderInputPanel(data)
        syncRootVisibility()
    }
}
