/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 边框流光。一段淡淡的光沿着键盘边缘走，可以只在弹出时走一圈，也可以一直走着
 */
package org.fcitx.fcitx5.android.input

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.RoundedCorner
import android.view.View
import android.view.animation.AnimationUtils
import android.view.animation.LinearInterpolator
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ui.common.AppAccent
import org.fcitx.fcitx5.android.ui.common.Motion
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor

/**
 * 只在播放时挂在 [view] 上，播完就撤掉，平时没有任何开销。
 * 光动一下整块键盘都要重画，几十个按键挨个画很费电；所以播放时把 [content]（按键区）存成一张图，每帧只贴一次
 * 一直亮着的两种：开头几秒按屏幕刷新率画，之后转得慢，每秒只画一二十次；键盘收起、省电模式下都不画
 */
class BorderBeam(private val view: View, private val content: View, private val dark: Boolean) {

    private val light = Light()
    private var animator: ValueAnimator? = null
    private var drawnAt = 0L
    private val mode = ThemeManager.prefs.borderBeamMode.getValue().let {
        val saving = view.context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        if (saving) Mode.Once else it
    }

    /** 不能叫 level：[Light] 里会取到 Drawable 自己的 level，永远是 0 */
    private val brightness = ThemeManager.prefs.borderBeamLevel.getValue() / 100f

    /** 开头那几秒过去以后的慢速 */
    private val cruise = object : Runnable {
        override fun run() {
            val shown = view.isShown
            if (shown) light.time = elapsed().toFloat()
            // 对齐屏幕刷新，间隔才均匀
            view.postOnAnimationDelayed(this, if (shown) mode.frameMs else IDLE_MS)
        }
    }

    /** 正挂在键盘上，边缘的颜色是掺了光的 */
    val showing get() = light.callback != null

    private fun elapsed() = SystemClock.uptimeMillis() - startedAt

    private val follow = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        light.setBounds(0, 0, v.width, v.height)
    }

    private var topRadius = 0f
    private var bottomRadius = 0f

    /** @param floating 悬浮时四个角都是 [top]；贴底时下面两个角跟着屏幕的圆角走 */
    fun setCorners(top: Float, floating: Boolean) {
        topRadius = top
        this.floating = floating
        bottomRadius = if (floating) top else screenCorner()
        light.reshape()
    }

    private var floating = false

    /** 屏幕圆角切到键盘下边的那一截。直角屏、键盘下面还有导航栏时是 0，光走直角 */
    private fun screenCorner(): Float {
        val display = view.display ?: return 0f
        val radius = reportedCorner(display)
        if (radius <= 0) return 0f
        val size = Point().also { @Suppress("DEPRECATION") display.getRealSize(it) }
        val at = IntArray(2).also(view::getLocationOnScreen)
        return cornerAbove(radius, size.y - at[1] - view.height).toFloat()
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun reportedCorner(display: Display): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            display.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius?.let { if (it > 0) return it }
        }
        // 安卓 11 及以下没有接口，厂家把数值写在系统资源里；写了 0 就是直角屏
        return listOf("rounded_corner_radius_bottom", "rounded_corner_radius").firstNotNullOfOrNull { name ->
            Resources.getSystem().run {
                getIdentifier(name, "dimen", "android").takeIf { it != 0 }?.let(::getDimensionPixelSize)?.takeIf { it > 0 }
            }
        } ?: 0
    }

    /** 从头播一次 */
    fun play() {
        startedAt = SystemClock.uptimeMillis()
        resume()
    }

    /** 换配色会重建键盘，新键盘接着上一个的进度往下走，不从头再来 */
    fun resume() {
        val from = elapsed()
        if (startedAt == 0L || !Motion.enabled || !ValueAnimator.areAnimatorsEnabled()) return
        if (mode == Mode.Once && from >= DURATION_MS) return
        stop()
        if (!floating) screenCorner().let {
            if (it != bottomRadius) {
                bottomRadius = it
                light.reshape()
            }
        }
        light.setBounds(0, 0, view.width, view.height)
        view.addOnLayoutChangeListener(follow)
        view.overlay.add(light)
        content.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        if (from >= DURATION_MS || mode == Mode.Dim) return cruise.run()
        animator = ValueAnimator.ofFloat(0f, DURATION_MS.toFloat()).apply {
            duration = DURATION_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                // 柔和的光每秒 60 次就够顺，120Hz 的屏幕隔一帧画一次
                val now = AnimationUtils.currentAnimationTimeMillis()
                if (now - drawnAt >= MIN_FRAME_MS) {
                    drawnAt = now
                    light.time = it.animatedValue as Float
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator !== animation) return // 是被 stop() 停掉的
                    animator = null
                    if (mode == Mode.Once) stop() else cruise.run()
                }
            })
            start()
            currentPlayTime = from
        }
    }

    /** 撤下来。键盘重建时由新的那个接着播 */
    fun stop() {
        val running = animator
        animator = null
        running?.cancel()
        view.removeCallbacks(cruise)
        view.removeOnLayoutChangeListener(follow)
        view.overlay.remove(light)
        content.setLayerType(View.LAYER_TYPE_NONE, null)
        light.release()
    }

    /** 键盘收起来了，这一次就算播完 */
    fun finish() {
        stop()
        startedAt = 0L
    }

    private inner class Light : Drawable() {
        private val dp = view.resources.displayMetrics.density
        private val shader = SweepGradient(0f, 0f, palette(), null)
        private val spin = Matrix()
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2 * dp
            alpha = 230
        }
        private val glow = Paint().apply { shader = this@Light.shader }
        private val strip = Rect()
        private var reach = 0
        private var edge = Path()

        /** 沿边走到每一小段时，在 [shader] 里对应的角度；从左下角起，顺时针 */
        private var headings = FloatArray(0)
        private var mask: Bitmap? = null

        private fun palette(): IntArray {
            val accent = AppAccent.current.tones(view.context, dark).fill
            return when (ThemeManager.prefs.borderBeamColor.getValue()) {
                Tint.Accent -> colors(accent, dark)
                // 白页面、黑页面没有颜色可取，光也不能是灰的
                Tint.Host -> colors(ThemeManager.hostLook.plate?.color?.takeIf(::colorful) ?: accent, dark)
                Tint.Custom -> colors(ThemeManager.prefs.borderBeamCustom.getValue(), dark)
                Tint.Rainbow -> rainbow(dark)
            }
        }

        var time = 0f
            set(value) {
                field = value
                invalidateSelf()
            }

        override fun onBoundsChange(bounds: Rect) = reshape()

        fun reshape() {
            val w = bounds.width()
            val h = bounds.height()
            mask = null
            if (w <= 0 || h <= 0) return
            val inset = line.strokeWidth / 2
            edge = Path().apply {
                val t = (topRadius - inset).coerceAtLeast(0f)
                val b = (bottomRadius - inset).coerceAtLeast(0f)
                addRoundRect(
                    inset, inset, w - inset, h - inset,
                    floatArrayOf(t, t, t, t, b, b, b, b), Path.Direction.CW
                )
            }
            headings = headings(PathMeasure(edge, false), w / 2f, h / 2f)
            // 光离边最远能到哪：晕开的那一圈，加上圆角往里弯进去的一截
            reach = (24 * dp + 0.3f * maxOf(topRadius, bottomRadius)).toInt().coerceAtMost(h / 2)
        }

        private fun headings(measure: PathMeasure, cx: Float, cy: Float): FloatArray {
            val at = FloatArray(2)
            val raw = FloatArray(STEPS) {
                measure.getPosTan(measure.length * it / STEPS, at, null)
                Math.toDegrees(atan2((at[1] - cy) / cy, (at[0] - cx) / cx).toDouble()).toFloat()
            }
            return unwrap(raw, START_DEGREES)
        }

        fun release() {
            mask = null
        }

        /** 细线和晕开的光只算一次，存成一张透明度图；每帧只是给它换个颜色 */
        private fun mask(): Bitmap = mask ?: Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ALPHA_8).also {
            // 晕开的部分本来就是糊的，用四分之一大小算，快得多
            val haze = Bitmap.createBitmap(
                (bounds.width() / SHRINK).coerceAtLeast(1), (bounds.height() / SHRINK).coerceAtLeast(1), Bitmap.Config.ALPHA_8
            )
            Canvas(haze).apply {
                scale(1f / SHRINK, 1f / SHRINK)
                drawPath(edge, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 8 * dp
                    maskFilter = BlurMaskFilter(9 * dp, BlurMaskFilter.Blur.NORMAL)
                })
            }
            Canvas(it).apply {
                drawBitmap(haze, null, bounds, Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = if (dark) 153 else 128 })
                drawPath(edge, line)
            }
            haze.recycle()
            mask = it
        }

        override fun draw(canvas: Canvas) {
            val strength = strength(time, mode) * brightness
            if (strength <= 0f || bounds.isEmpty || headings.isEmpty()) return
            // 先转再拉成键盘的长宽比：走长边和短边一样从容
            spin.setRotate(heading(headings, angle(time, mode) / 360f) - HEAD * 360f)
            spin.postScale(bounds.width() / 2f, bounds.height() / 2f)
            spin.postTranslate(bounds.exactCenterX(), bounds.exactCenterY())
            shader.setLocalMatrix(spin)
            glow.alpha = (255 * strength).toInt()
            val image = mask()
            val w = bounds.width()
            val h = bounds.height()
            // 中间一大片没有光，只画四条边
            fun side(l: Int, t: Int, r: Int, b: Int) {
                strip.set(l, t, r, b)
                canvas.drawBitmap(image, strip, strip, glow)
            }
            side(0, 0, w, reach)
            side(0, h - reach, w, h)
            side(0, reach, reach, h - reach)
            side(w - reach, reach, w, h - reach)
        }

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(colorFilter: ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** @param frameMs 开头几秒之后隔多久画一次，比 3 次、6 次刷新（60Hz）略短，刚好落在那一次上 @param lapMs 那时走一圈要多久 @param rest 那时有多亮 */
    enum class Mode(override val stringRes: Int, val frameMs: Long, val lapMs: Float, val rest: Float) : ManagedPreferenceEnum {
        Once(R.string.ifb_beam_once, 0L, 2400f, 0f),
        Always(R.string.ifb_beam_always, 45L, 7000f, 0.8f),
        Faint(R.string.ifb_beam_faint, 95L, 12000f, 0.24f), // 又淡又慢，每秒 10 次就看不出一格一格
        Dim(R.string.ifb_beam_dim, 95L, 12000f, 0.24f) // 从头到尾都淡，没有开头那几秒
    }

    enum class Tint(override val stringRes: Int) : ManagedPreferenceEnum {
        Accent(R.string.ifb_beam_accent),
        Host(R.string.ifb_beam_host),
        Rainbow(R.string.ifb_beam_rainbow),
        Custom(R.string.ifb_beam_custom)
    }

    companion object {
        val enabled get() = ThemeManager.prefs.borderBeam.getValue()

        const val DURATION_MS = 3200L
        private const val FADE_IN_MS = 350f
        private const val FADE_OUT_MS = 900f
        private const val LAP_MS = 2400f
        private const val SHRINK = 4
        private const val MIN_FRAME_MS = 10L
        private const val IDLE_MS = 500L

        private var startedAt = 0L

        private fun smooth(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

        /** 起步是渐变，开头几秒过去再慢慢落到 [Mode.rest]；只播一次的落到 0 */
        fun strength(ms: Float, mode: Mode = Mode.Once): Float {
            val fadeIn = smooth(ms / FADE_IN_MS)
            if (mode == Mode.Dim) return fadeIn * mode.rest
            return fadeIn * (mode.rest + (1 - mode.rest) * smooth((DURATION_MS - ms) / FADE_OUT_MS))
        }

        /** 从左下角出发，顺时针。暗下来的同时慢慢减速，不会突然一顿 */
        fun angle(ms: Float, mode: Mode = Mode.Once): Float {
            if (mode == Mode.Dim) return ms / mode.lapMs * 360f
            val brake = DURATION_MS - FADE_OUT_MS
            val slow = (ms - brake).coerceIn(0f, FADE_OUT_MS)
            val laps = minOf(ms, DURATION_MS.toFloat()) / LAP_MS +
                (1 / mode.lapMs - 1 / LAP_MS) * slow * slow / (2 * FADE_OUT_MS) +
                (ms - DURATION_MS).coerceAtLeast(0f) / mode.lapMs
            return laps * 360f
        }

        /** 键盘离屏幕底边 [gap] 时，半径 [radius] 的屏幕圆角还剩多少切到它；导航栏把键盘垫高后就用不着圆角了 */
        fun cornerAbove(radius: Int, gap: Int): Int = (radius - gap.coerceAtLeast(0)).coerceAtLeast(0)

        fun colorful(@ColorInt color: Int): Boolean {
            val rgb = intArrayOf(color ushr 16 and 0xff, color ushr 8 and 0xff, color and 0xff)
            return rgb.max() - rgb.min() >= 24
        }

        /**
         * 把一圈角度接成连续递增的，第一个是离 [start] 最近的那段
         * @param raw 顺时针一圈，每段 -180～180
         */
        fun unwrap(raw: FloatArray, start: Float): FloatArray {
            val first = raw.indices.minBy { abs((raw[it] - start + 540) % 360 - 180) }
            val out = FloatArray(raw.size + 1)
            out[0] = raw[first]
            for (i in 1..raw.size) out[i] = out[i - 1] + ((raw[(first + i) % raw.size] - out[i - 1]) % 360 + 360) % 360
            return out
        }

        /** 走了 [laps] 圈时光头的角度。按边长匀速走，拐角和长边一样快 */
        fun heading(headings: FloatArray, laps: Float): Float {
            val at = (laps - floor(laps)) * (headings.size - 1)
            val i = at.toInt().coerceAtMost(headings.size - 2)
            return headings[i] + (headings[i + 1] - headings[i]) * (at - i)
        }

        /** 光带在 [t]（0～1 圈）处有多亮：头在 [head]，前面很快暗下去，后面拖一条越来越淡的尾巴 */
        fun band(t: Float, head: Float, tail: Float): Float {
            var behind = head - t
            if (behind < -0.5f) behind += 1f
            if (behind > 0.5f) behind -= 1f
            return when {
                behind < -FRONT || behind > tail -> 0f
                behind < 0 -> smooth(1 + behind / FRONT)
                else -> (1 - behind / tail).let { it * it }
            }
        }

        /** 一整圈都有颜色，亮处还是只有一段 */
        private fun rainbow(dark: Boolean) = IntArray(COLORS + 1) {
            val t = it / COLORS.toFloat()
            val light = band(t, HEAD, TAIL)
            val color = ColorUtils.HSLToColor(floatArrayOf((210f + t * 360f) % 360f, 0.85f, glare(light, dark)))
            ColorUtils.setAlphaComponent(color, (60 + 195 * light).toInt())
        }

        /** 光头最亮的一点偏白，像真的光 */
        private fun glare(light: Float, dark: Boolean) =
            if (dark) 0.66f + 0.2f * light * light * light else 0.55f + 0.08f * light * light * light

        /** 主光带从主色渐变到相邻的颜色，对面再跟一段弱的。主色是灰的就还是灰的 */
        private fun colors(@ColorInt accent: Int, dark: Boolean): IntArray {
            val hsl = FloatArray(3).also { ColorUtils.colorToHSL(accent, it) }
            val saturation = if (hsl[1] < 0.12f) hsl[1] else hsl[1].coerceIn(0.6f, 0.9f)
            return IntArray(COLORS + 1) {
                val t = it / COLORS.toFloat()
                val main = band(t, HEAD, TAIL)
                val echo = band(t, HEAD + 0.5f, TAIL * 0.6f) * 0.35f
                // 头上是主色，越往尾巴越往旁边的颜色走
                val turn = if (main >= echo) (HEAD - t).coerceAtLeast(0f) / TAIL * -55f else 45f
                val light = maxOf(main, echo)
                val color = ColorUtils.HSLToColor(floatArrayOf((hsl[0] + turn + 360) % 360, saturation, glare(light, dark)))
                ColorUtils.setAlphaComponent(color, (255 * light).toInt())
            }
        }

        private const val COLORS = 60

        /** 光头在颜色圈里的位置、尾巴和前沿各占多少圈 */
        const val HEAD = 0.42f
        private const val TAIL = 0.38f
        private const val FRONT = 0.05f
        private const val STEPS = 180
        private const val START_DEGREES = 135f
    }
}
