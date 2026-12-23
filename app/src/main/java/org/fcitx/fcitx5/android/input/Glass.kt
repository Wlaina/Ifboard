/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard "warm paper · liquid glass": blurred translucent keyboard background (cross-window blur)
 * and frosted long-press popups (the keyboard behind them is blurred with RenderEffect).
 */
package org.fcitx.fcitx5.android.input

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.lsposed.hiddenapibypass.HiddenApiBypass
import timber.log.Timber
import java.lang.reflect.Method
import java.util.function.Consumer

object Glass {

    val enabled: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ThemeManager.prefs.glassEffect.getValue()

    /**
     * 盯着系统的跨窗口模糊开关。省电、发热时系统会临时关掉模糊，玻璃背景只剩没模糊的半透明；
     * 重新打开后，关闭期间建好的键盘又一直不透明。状态变了就用 [onChange] 重建键盘。
     */
    class Watcher(context: Context, private val onChange: () -> Unit) {
        private val wm = context.getSystemService(WindowManager::class.java)
        private var listener: Consumer<Boolean>? = null

        fun start() {
            stop()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !enabled || wm == null) return
            // 注册时会立刻回调一次当前状态，和建键盘时的状态一样就不用管
            val initial = wm.isCrossWindowBlurEnabled
            listener = Consumer<Boolean> { if (it != initial && listener != null) onChange() }
                .also { wm.addCrossWindowBlurEnabledListener(it) }
        }

        fun stop() {
            val l = listener ?: return
            listener = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) wm?.removeCrossWindowBlurEnabledListener(l)
        }
    }

    /** 面板颜色盖在模糊的画面上，平时盖这么浓 */
    const val ALPHA = 0.70f

    /**
     * 跟随应用、但没有截图可看时：有的应用（淘宝）页面是深色，让位后露出来的窗口底色却是纯白，
     * 只能按最坏的情况盖浓，再透就把深色键盘冲成一片雾灰
     */
    const val ALPHA_UNSEEN = 0.92f

    /** 后面垫的颜色和面板差得太多时，最浓到这里 */
    const val ALPHA_MAX = 0.98f

    /** translucent version of a surface color (template "standard" glass: ~70% opacity) */
    @ColorInt
    fun tint(@ColorInt color: Int, alpha: Float = ALPHA): Int =
        ColorUtils.setAlphaComponent(color, (alpha * 255).toInt())

    private var exempted = false
    private var cachedBlurClass: Class<*>? = null
    private var mSetBlurRadius: Method? = null
    private var mSetColor: Method? = null
    private var mSetCornerRadius1: Method? = null
    private var mSetCornerRadius4: Method? = null
    private var mInvalidateBlurRegion: Method? = null
    private var mGetViewRootImpl: Method? = null
    private var cachedVriClass: Class<*>? = null
    private var mCreateBackgroundBlurDrawable: Method? = null

    private fun ensureBlurMethods(d: Drawable): Boolean {
        val cached = cachedBlurClass
        if (cached != null) return cached.isInstance(d)
        val cls = d.javaClass
        if (!cls.name.endsWith("BackgroundBlurDrawable")) return false
        mSetBlurRadius = runCatching { cls.getMethod("setBlurRadius", Int::class.javaPrimitiveType) }.getOrNull()
        mSetColor = runCatching { cls.getMethod("setColor", Int::class.javaPrimitiveType) }.getOrNull()
        mSetCornerRadius1 = runCatching { cls.getMethod("setCornerRadius", Float::class.javaPrimitiveType) }.getOrNull()
        mSetCornerRadius4 = runCatching {
            cls.getMethod(
                "setCornerRadius",
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType
            )
        }.getOrNull()
        mInvalidateBlurRegion = runCatching { cls.getMethod("invalidateBlurRegion") }.getOrNull()
        cachedBlurClass = cls
        return true
    }

    /**
     * Put a BackgroundBlurDrawable (blurs other windows behind exactly this view) on [view].
     * @return false when cross-window blur is unavailable; caller keeps the opaque background
     */
    fun applyBackgroundBlur(
        view: View,
        @ColorInt color: Int,
        alpha: Float = ALPHA,
        radiusDp: Int = 28,
        cornerRadiusDp: Float = 0f,
        topCornerRadiusDp: Float? = null,
        host: View = view
    ): Boolean {
        if (!enabled) return false
        val wm = view.context.getSystemService(WindowManager::class.java) ?: return false
        if (!wm.isCrossWindowBlurEnabled) return false
        return runCatching {
            if (!exempted) {
                HiddenApiBypass.addHiddenApiExemptions("Landroid/view/", "Lcom/android/internal/graphics/")
                exempted = true
            }
            val density = view.resources.displayMetrics.density
            val existing = view.background
            val d = if (existing != null && ensureBlurMethods(existing)) {
                existing
            } else {
                val getVri = mGetViewRootImpl ?: View::class.java.getMethod("getViewRootImpl").also { mGetViewRootImpl = it }
                val vri = getVri.invoke(host) ?: return false
                val vriCls = vri.javaClass
                val createBlur = if (cachedVriClass === vriCls && mCreateBackgroundBlurDrawable != null) {
                    mCreateBackgroundBlurDrawable!!
                } else {
                    vriCls.getMethod("createBackgroundBlurDrawable").also {
                        cachedVriClass = vriCls
                        mCreateBackgroundBlurDrawable = it
                    }
                }
                (createBlur.invoke(vri) as Drawable).also { ensureBlurMethods(it) }
            }
            val px = (radiusDp * density).toInt()
            mSetBlurRadius?.invoke(d, px)
            mSetColor?.invoke(d, tint(color, alpha))
            if (topCornerRadiusDp != null && mSetCornerRadius4 != null) {
                val topPx = topCornerRadiusDp * density
                runCatching {
                    mSetCornerRadius4!!.invoke(d, topPx, topPx, 0f, 0f)
                }.onFailure {
                    mSetCornerRadius1?.invoke(d, cornerRadiusDp * density)
                }
            } else {
                mSetCornerRadius1?.invoke(d, cornerRadiusDp * density)
            }
            if (view.background !== d) {
                view.background = d
            }
            invalidateBlur(view)
            true
        }.onFailure { Timber.w(it, "background blur unavailable") }.getOrDefault(false)
    }

    private const val SHEEN_DARK = 0x12
    private const val SHEEN_LIGHT = 0x59

    /** 高光最浓的地方（最上沿）有多浓 */
    fun sheenTop(dark: Boolean) = (if (dark) SHEEN_DARK else SHEEN_LIGHT) / 255f

    /** 玻璃上半截的一层高光，盖在模糊背景上面、按键下面 */
    fun sheen(dark: Boolean, @ColorInt panel: Int) = Sheen(
        (if (dark) SHEEN_DARK else SHEEN_LIGHT) shl 24 or 0xffffff, panel
    )

    /**
     * 上沿一层高光；下沿再垫一层面板颜色。不少应用给导航条画了黑底，模糊以后会在键盘最底下透出一条灰雾。
     * 横屏时很多应用让开摄像头，那一侧露出黑边，也这样垫
     */
    class Sheen(@ColorInt highlight: Int, @ColorInt panel: Int) : Drawable() {
        private val glow = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(highlight, 0x00ffffff, 0x00ffffff)
        )
        private val foot = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                ColorUtils.setAlphaComponent(panel, 0),
                ColorUtils.setAlphaComponent(panel, 0xC8),
                ColorUtils.setAlphaComponent(panel, 0xF0)
            )
        )

        /** 下沿那一层有多高；0 表示不画 */
        var footPx = 0
            set(value) {
                if (field == value) return
                field = value
                place()
                invalidateSelf()
            }

        private val side = intArrayOf(
            ColorUtils.setAlphaComponent(panel, 0xF0), ColorUtils.setAlphaComponent(panel, 0xD8), ColorUtils.setAlphaComponent(panel, 0)
        )
        private val left = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, side)
        private val right = GradientDrawable(GradientDrawable.Orientation.RIGHT_LEFT, side)
        private var leftPx = 0
        private var rightPx = 0

        /** 左右两侧那一层有多宽；0 表示不画 */
        fun setSides(l: Int, r: Int) {
            if (leftPx == l && rightPx == r) return
            leftPx = l
            rightPx = r
            place()
            invalidateSelf()
        }

        private fun place() {
            foot.setBounds(bounds.left, bounds.bottom - footPx, bounds.right, bounds.bottom)
            left.setBounds(bounds.left, bounds.top, bounds.left + leftPx, bounds.bottom)
            right.setBounds(bounds.right - rightPx, bounds.top, bounds.right, bounds.bottom)
        }

        override fun onBoundsChange(bounds: Rect) {
            glow.bounds = bounds
            place()
        }

        override fun draw(canvas: Canvas) {
            glow.draw(canvas)
            if (footPx > 0) foot.draw(canvas)
            if (leftPx > 0) left.draw(canvas)
            if (rightPx > 0) right.draw(canvas)
        }

        override fun setAlpha(alpha: Int) {
            glow.alpha = alpha
            foot.alpha = alpha
            left.alpha = alpha
            right.alpha = alpha
        }

        override fun setColorFilter(filter: ColorFilter?) {
            glow.colorFilter = filter
            foot.colorFilter = filter
            left.colorFilter = filter
            right.colorFilter = filter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** 只改玻璃的浓淡，不重建键盘 */
    fun retint(view: View, @ColorInt color: Int, alpha: Float) {
        val d = view.background ?: return
        if (!ensureBlurMethods(d)) return
        runCatching { mSetColor?.invoke(d, tint(color, alpha)) }
        view.invalidate()
    }

    /** Update blur corner radius in place when switching between docked and floating mode */
    fun updateCornerRadius(view: View, cornerRadiusDp: Float, topCornerRadiusDp: Float? = null) {
        val d = view.background ?: return
        if (!ensureBlurMethods(d)) return
        runCatching {
            val px = cornerRadiusDp * view.resources.displayMetrics.density
            val top = topCornerRadiusDp?.times(view.resources.displayMetrics.density)
            if (top != null && mSetCornerRadius4 != null) mSetCornerRadius4!!.invoke(d, top, top, 0f, 0f)
            else mSetCornerRadius1?.invoke(d, px)
            mInvalidateBlurRegion?.invoke(d)
            view.invalidate()
        }
    }

    /** Force SurfaceFlinger blur region to resync immediately (used while dragging floating keyboard) */
    fun invalidateBlur(view: View) {
        val d = view.background ?: return
        if (!ensureBlurMethods(d)) return
        runCatching {
            mInvalidateBlurRegion?.invoke(d)
        }
        view.invalidate()
    }

    /** Frost the given views (used behind long-press popups) */
    fun frost(views: List<View>, on: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val effect = if (on && enabled) RenderEffect.createBlurEffect(6f, 6f, Shader.TileMode.CLAMP) else null
        views.forEach { it.setRenderEffect(effect) }
    }
}
