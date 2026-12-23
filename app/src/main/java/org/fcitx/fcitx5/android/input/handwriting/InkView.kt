/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写：写字的那块地方。只管画和收集笔迹，认字在 [InkWriter]。
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.view.MotionEvent
import android.view.View
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.handwriting.Stroke

@SuppressLint("ViewConstructor")
class InkView(ctx: Context, color: Int, penDp: Float) : View(ctx) {

    /** 笔画粗细，dp */
    var penDp = penDp
        set(v) {
            if (field == v) return
            field = v
            pen.strokeWidth = v * resources.displayMetrics.density
            invalidate()
        }

    private class Line(val ink: Stroke, val path: Path, val dot: Boolean)

    private val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = penDp * ctx.resources.displayMetrics.density
    }
    private val baseAlpha = pen.alpha
    private val noAnimation by AppPrefs.getInstance().advanced.disableAnimation

    private val lines = ArrayList<Line>()
    private var live: Stroke? = null
    private var livePath = Path()
    private var lastX = 0f
    private var lastY = 0f

    /** 正在淡出的上一段 */
    private var fading: List<Line> = emptyList()
    private var fadeStart = 0L

    var onPenDown: (() -> Unit)? = null
    var onStroke: ((Stroke) -> Unit)? = null
    /** 这一笔被系统收走了（比如第二根手指按下来） */
    var onPenCancel: (() -> Unit)? = null

    val ink: List<Stroke> get() = lines.map { it.ink }
    val isEmpty get() = lines.isEmpty() && live == null
    val writing get() = live != null

    private var pointer = -1
    private var stylus = false
    private var lastStylus = 0L

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        feed(e, 0f, 0f)
        return true
    }

    /** 收一个触摸事件；[dx] [dy] 把事件坐标换成这个视图里的 */
    fun feed(e: MotionEvent, dx: Float, dy: Float) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val pen = e.getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS || e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER
                // 用笔写的时候手掌会碰到屏幕：笔在写、刚写完时都不理会手指，笔落下时也丢掉手掌画的
                if (!pen && (live != null || e.eventTime - lastStylus < PALM_MS)) return
                if (pen && live != null && !stylus) drop()
                if (live != null) return
                pointer = e.getPointerId(i)
                stylus = pen
                if (pen) lastStylus = e.eventTime
                parent?.requestDisallowInterceptTouchEvent(true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) requestUnbufferedDispatch(e.source)
                begin(e.getX(i) + dx, e.getY(i) + dy)
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(pointer)
                if (live == null || i < 0) return
                for (h in 0 until e.historySize) extend(e.getHistoricalX(i, h) + dx, e.getHistoricalY(i, h) + dy)
                extend(e.getX(i) + dx, e.getY(i) + dy)
                if (stylus) lastStylus = e.eventTime
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (live == null || e.getPointerId(e.actionIndex) != pointer) return
                extend(e.getX(e.actionIndex) + dx, e.getY(e.actionIndex) + dy)
                if (stylus) lastStylus = e.eventTime
                end()
            }
            MotionEvent.ACTION_CANCEL -> if (live != null) {
                drop()
                onPenCancel?.invoke()
            }
        }
    }

    private fun begin(x: Float, y: Float) {
        onPenDown?.invoke()
        live = Stroke().apply { add(x, y) }
        livePath = Path().apply { moveTo(x, y) }
        lastX = x
        lastY = y
        invalidate()
    }

    private fun extend(x: Float, y: Float) {
        val s = live ?: return
        if (x == lastX && y == lastY) return
        s.add(x, y)
        // 相邻两点的中点连成曲线，看着顺滑
        livePath.quadTo(lastX, lastY, (lastX + x) / 2, (lastY + y) / 2)
        lastX = x
        lastY = y
    }

    private fun end() {
        val s = live ?: return
        livePath.lineTo(lastX, lastY)
        lines += Line(s, livePath, s.size == 1)
        live = null
        pointer = -1
        invalidate()
        onStroke?.invoke(s)
    }

    private fun drop() {
        live = null
        pointer = -1
        invalidate()
    }

    /** 去掉最后一笔 */
    fun undo(): Boolean {
        if (lines.isEmpty()) return false
        lines.removeAt(lines.lastIndex)
        invalidate()
        return true
    }

    /** 这一段写完了：[fade] 时慢慢淡掉 */
    fun clear(fade: Boolean) {
        if (fade && !noAnimation && lines.isNotEmpty()) {
            fading = lines.toList()
            fadeStart = android.os.SystemClock.uptimeMillis()
        } else fading = emptyList()
        lines.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (fading.isNotEmpty()) {
            val t = (android.os.SystemClock.uptimeMillis() - fadeStart) / FADE_MS
            if (t >= 1f) fading = emptyList() else {
                pen.alpha = (baseAlpha * (1 - t)).toInt()
                fading.forEach { draw(canvas, it.path, it.dot, it.ink) }
                postInvalidateOnAnimation()
            }
        }
        pen.alpha = baseAlpha
        lines.forEach { draw(canvas, it.path, it.dot, it.ink) }
        live?.let { draw(canvas, livePath, it.size == 1, it) }
    }

    private fun draw(canvas: Canvas, path: Path, dot: Boolean, s: Stroke) {
        if (dot) canvas.drawPoint(s.x(0), s.y(0), pen) else canvas.drawPath(path, pen)
    }

    companion object {
        /** 笔抬起后这么久之内的手指算手掌 */
        private const val PALM_MS = 700L
        private const val FADE_MS = 220f
    }
}
