/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写笔：直接在应用的输入框上写字（安卓 14 起，系统把笔迹交给输入法）。
 * 笔迹画在盖住全屏的透明窗口里；写字和认字的规则同手写面板。来回涂几下可以删掉底下的字。
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.graphics.PointF
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.DeleteGesture
import android.view.inputmethod.HandwritingGesture
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InsertGesture
import android.view.inputmethod.JoinOrSplitGesture
import android.view.inputmethod.SelectGesture
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingEngine
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingModel
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingPrefs
import org.fcitx.fcitx5.android.ifboard.handwriting.PenGesture
import org.fcitx.fcitx5.android.ifboard.handwriting.Stroke
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import timber.log.Timber
import kotlin.coroutines.resume

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class StylusWriting(private val service: FcitxInputMethodService, private val onCandidates: (List<String>) -> Unit) {
    private var ink: InkView? = null
    private var writer: InkWriter? = null
    private var leaving: Job? = null
    private var first = false
    private val at = IntArray(2)
    private val density get() = service.resources.displayMetrics.density

    fun prepare() {
        if (HandwritingPrefs.stylus && HandwritingModel.ready) HandwritingEngine.preload()
    }

    /** 笔碰到这个输入框时会走直写 */
    fun accepts(password: Boolean) =
        !password && HandwritingPrefs.stylus && HandwritingEngine.supported && HandwritingModel.ready

    /** 返回 false 表示不接，系统会照旧弹键盘 */
    fun start(password: Boolean): Boolean {
        if (password || !HandwritingEngine.supported) return false
        if (!HandwritingPrefs.stylus || !HandwritingModel.ready) {
            tellOnce()
            return false
        }
        val window = service.stylusHandwritingWindow ?: return false
        writer?.settle()
        service.settleTyping()
        val view = InkView(service, ThemeManager.activeTheme.genericActiveBackgroundColor, 3f * HandwritingPrefs.pen)
        val w = InkWriter(service, service.lifecycleScope, view, { 28f * density }, onCandidates)
        view.onPenDown = {
            leaving?.cancel()
            w.penDown()
        }
        view.onStroke = { s -> onStroke(view, w, s) }
        view.onPenCancel = { w.penCancel() }
        w.onPlaced = ::leaveSoon
        w.onSingle = { single(view, it) }
        window.setContentView(view, ViewGroup.LayoutParams(-1, -1))
        // 输入法的主题按弹窗算，窗口只有弹窗那么宽（平板上 580dp），两边写得上却看不见笔迹。
        // 系统在这之前已经把窗口加上去了，光改参数没用，要再通知一次
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window.decorView.let { d ->
            if (d.parent != null) runCatching {
                service.getSystemService(WindowManager::class.java).updateViewLayout(d, window.attributes)
            }.onFailure { Timber.w(it, "ink window could not be resized") }
        }
        ink = view
        writer = w
        first = true
        HandwritingEngine.preload()
        return true
    }

    /** 最近一次收到笔迹的时间 */
    var lastPen = 0L
        private set

    fun motion(e: MotionEvent) {
        lastPen = SystemClock.uptimeMillis()
        val v = ink ?: return
        v.getLocationOnScreen(at)
        v.feed(e, e.rawX - e.x - at[0], e.rawY - e.y - at[1])
        if (first) {
            first = false
            service.showPenBar(e.rawY)
        }
    }

    private fun onStroke(view: InkView, w: InkWriter, s: Stroke) {
        if (view.ink.size == 1) {
            // 比「宝」头上那一点还小，才算点一下：多半是想点按钮或挪光标，把笔还给应用
            val small = 3 * density
            if (s.width < small && s.height < small) {
                view.clear(fade = false)
                view.getLocationOnScreen(at)
                val x = s.x(0) + at[0]
                val y = s.y(0) + at[1]
                // 点得快时，系统是在「开始直写」的半路上把这一点补发过来的，这时候当场结束会崩，等它走完
                service.lifecycleScope.launch(Dispatchers.Main) {
                    service.finishStylusHandwriting()
                    service.tapSelf(x, y)
                }
                return
            }
            // 涂抹不会是在写字，不用等停笔
            if (HandwritingPrefs.gestures && PenGesture.of(s, LINE * density) == PenGesture.Delete) {
                service.lifecycleScope.launch {
                    if (perform(view, PenGesture.Delete, s)) {
                        if (view.ink.firstOrNull() === s) view.clear(fade = true)
                        leaveSoon()
                    } else if (view.ink.isNotEmpty() && !view.writing) w.inkChanged()
                }
                return
            }
        }
        w.inkChanged()
    }

    private suspend fun single(view: InkView, s: Stroke): Boolean {
        if (!HandwritingPrefs.gestures) return false
        val g = PenGesture.of(s, LINE * density) ?: return false
        return perform(view, g, s).also { if (it) leaveSoon() }
    }

    /** 交给应用去做。笔势没画在字上、或者应用不支持就返回 false，当成写字 */
    private suspend fun perform(view: InkView, g: PenGesture, s: Stroke): Boolean {
        val ic = service.currentInputConnection ?: return false
        val info = service.currentInputEditorInfo ?: return false
        view.getLocationOnScreen(at)
        val area = RectF(s.left + at[0], s.top + at[1], s.right + at[0], s.bottom + at[1])
        fun point(x: Float, y: Float) = PointF(x + at[0], y + at[1])
        val gesture: HandwritingGesture = when (g) {
            PenGesture.Delete -> DeleteGesture.Builder().setGranularity(HandwritingGesture.GRANULARITY_CHARACTER).setDeletionArea(area).build()
            PenGesture.Select -> SelectGesture.Builder().setGranularity(HandwritingGesture.GRANULARITY_CHARACTER).setSelectionArea(area).build()
            PenGesture.Split -> JoinOrSplitGesture.Builder().setJoinOrSplitPoint(point((s.left + s.right) / 2, (s.top + s.bottom) / 2)).build()
            // 只是要把光标放到那里：借一个空格过去，马上删掉
            PenGesture.Insert -> {
                val tip = (0 until s.size).minBy { s.y(it) }
                InsertGesture.Builder().setTextToInsert(" ").setInsertionPoint(point(s.x(tip), s.y(tip))).build()
            }
            PenGesture.NewLine -> {
                if (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0) return false
                InsertGesture.Builder().setTextToInsert("\n").setInsertionPoint(point(s.x(0), (s.top + s.bottom) / 2)).build()
            }
        }
        if (gesture.javaClass !in info.supportedHandwritingGestures) return false
        val result = withTimeoutOrNull(600) {
            suspendCancellableCoroutine { c ->
                ic.performHandwritingGesture(gesture, service.mainExecutor) { if (c.isActive) c.resume(it) }
            }
        }
        Timber.d("pen gesture $g: $result")
        if (result != InputConnection.HANDWRITING_GESTURE_RESULT_SUCCESS) return false
        if (g == PenGesture.Insert) ic.deleteSurroundingText(1, 0)
        return true
    }

    /** 工具条上的退格 */
    fun backspace() = writer?.backspace() == true

    /** 写了一半的先认完、定下来 */
    fun finishThen(then: () -> Unit) = writer?.finish(then) ?: then()

    private fun leaveSoon() {
        leaving?.cancel()
        leaving = service.lifecycleScope.launch {
            delay(LEAVE_AFTER_MS)
            service.finishStylusHandwriting()
        }
    }

    /** 系统收回笔。放进输入框的那段先留着，键盘开着时还能点候选换 */
    fun finish() {
        leaving?.cancel()
        writer?.finish {}
        ink = null
    }

    fun pick(i: Int) {
        writer?.pick(i)
    }

    fun reset() {
        leaving?.cancel()
        writer?.reset()
        writer = null
        ink = null
    }

    /** 没打开的人第一次用笔碰输入框时说一声，只说一次 */
    private fun tellOnce() {
        val sp = PreferenceManager.getDefaultSharedPreferences(service)
        if (sp.getBoolean(PREF_TOLD, false)) return
        sp.edit { putBoolean(PREF_TOLD, true) }
        Toast.makeText(service, "想用笔直接在输入框里写字，可以到 Ifboard 设置 →「手写」里打开", Toast.LENGTH_LONG).show()
    }

    companion object {
        /** 上屏后等这么久没有再写，就把笔还给应用 */
        private const val LEAVE_AFTER_MS = 1500L

        /** 一行字大概多高，dp */
        private const val LINE = 24f
        private const val PREF_TOLD = "ifb_handwriting_stylus_told"
    }
}
