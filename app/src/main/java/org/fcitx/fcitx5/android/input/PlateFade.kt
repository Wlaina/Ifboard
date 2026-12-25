/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import androidx.core.graphics.withTranslation
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import timber.log.Timber

/** 换底色时的过渡：旧键盘的画面盖在新键盘上，慢慢变透明。全程只有一张图在变透明度，不重新布局 */
object PlateFade {
    private const val DURATION_MS = 220L

    /** 深浅对调时差别大，走慢一点 */
    private const val FLIP_MS = 340L

    /** 起步和收尾都轻，不会一上来就跳一截 */
    private val easing = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    /**
     * 拍下 [view] 现在的样子；关了动画、没显示或拍不了时返回 null，直接切换
     * @param solid 玻璃底板的颜色。背后的模糊画面拍不到，用这个颜色垫着；底板本来就不透明时为 null
     */
    fun snapshot(view: ViewGroup, solid: Int?): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !view.isShown || view.width == 0 || view.height == 0) return null
        if (AppPrefs.getInstance().advanced.disableAnimation.getValue() || !ValueAnimator.areAnimatorsEnabled()) return null
        return runCatching {
            val picture = Picture()
            val canvas = picture.beginRecording(view.width, view.height)
            // 圆角是系统合成时才裁的，自己画的时候要补上
            if (view.outlineProvider === PanelCorners.TopOutline) canvas.clipPath(PanelCorners.path(view))
            if (solid == null) view.draw(canvas)
            else {
                canvas.drawColor(solid)
                view.children.filter { it.isVisible && it.alpha > 0f }.forEach {
                    canvas.withTranslation(it.x, it.y) { it.draw(this) }
                }
            }
            if (solid != null) view.foreground?.draw(canvas)
            picture.endRecording()
            Bitmap.createBitmap(picture)
        }.onFailure { Timber.w(it, "keyboard snapshot failed") }.getOrNull()
    }

    fun run(host: View, old: Bitmap, bounds: Rect, flip: Boolean) {
        val cover = BitmapDrawable(host.resources, old).apply { this.bounds = bounds }
        host.overlay.add(cover)
        // 新键盘第一帧要布局和绘制，比较慢；等它画出来再开始计时，否则动画一露面就已经走掉一截
        host.doOnPreDraw { host.postOnAnimation { fade(host, cover, if (flip) FLIP_MS else DURATION_MS) } }
    }

    private fun fade(host: View, cover: Drawable, time: Long) {
        ValueAnimator.ofInt(255, 0).apply {
            duration = time
            interpolator = easing
            addUpdateListener { cover.alpha = it.animatedValue as Int }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = host.overlay.remove(cover)
            })
            start()
        }
    }
}

/** 键盘顶部的两个圆角。只有这一种大小，任何输入框、任何应用都一样 */
object PanelCorners {
    const val RADIUS_DP = 24f

    private fun radius(view: View) = RADIUS_DP * view.resources.displayMetrics.density

    /** 下面两个角推到视图外面，只留上面的圆角 */
    object TopOutline : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val r = radius(view)
            outline.setRoundRect(0, 0, view.width, view.height + r.toInt(), r)
        }
    }

    /** 投影用：上面两个角是圆的，下面是直的，和键盘的样子一致 */
    object TopShadow : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val r = radius(view)
            val shape = Path().apply {
                addRoundRect(0f, 0f, view.width.toFloat(), view.height.toFloat(), floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f), Path.Direction.CW)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) outline.setPath(shape)
            else @Suppress("DEPRECATION") outline.setConvexPath(shape)
        }
    }

    fun path(view: View, inset: Float = 0f) = Path().apply {
        val r = radius(view)
        addRoundRect(inset, inset, view.width - inset, view.height + r, r - inset, r - inset, Path.Direction.CW)
    }

    /**
     * 圆角外面补上应用在那里的颜色，看起来就像页面一直铺到键盘后面。
     * 很多应用会给键盘让位，不补的话露出来的是它的窗口底色，和页面对不上。
     */
    fun drawOutside(canvas: Canvas, keyboard: View, left: Int, right: Int, paint: Paint) {
        val r = radius(keyboard)
        canvas.withTranslation(keyboard.left.toFloat(), keyboard.top.toFloat()) {
            // 只画圆角外面那一小块：玻璃是透的，画到里面会露出来
            paint.color = left
            drawPath(outside(r, 0f, r), paint)
            paint.color = right
            drawPath(outside(r, keyboard.width.toFloat(), keyboard.width - r), paint)
        }
    }

    /** 真的看到过时，照键盘正上方那一行往下延：页面是图片、渐变，或者角上正好有个按钮，都接得上 */
    fun drawOutside(canvas: Canvas, keyboard: View, edges: HostColorService.Edges, paint: Paint) {
        val r = radius(keyboard)
        canvas.withTranslation(keyboard.left.toFloat(), keyboard.top.toFloat()) {
            fun side(row: Bitmap, from: Float, path: Path) {
                paint.shader = BitmapShader(row, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    .apply { setLocalMatrix(Matrix().apply { setTranslate(from, 0f) }) }
                drawPath(path, paint)
            }
            paint.color = Color.BLACK
            side(edges.left, 0f, outside(r, 0f, r))
            side(edges.right, (keyboard.width - edges.right.width).toFloat(), outside(r, keyboard.width.toFloat(), keyboard.width - r))
            paint.shader = null
        }
    }

    /** 顶角在 [corner]、圆心在 [center] 的圆角外面剩下的那一块；往里多画一像素，压在键盘下面，免得接缝漏出底色 */
    private fun outside(r: Float, corner: Float, center: Float) = Path().apply {
        moveTo(corner, 0f)
        lineTo(corner, r)
        arcTo(center - r + 1, 1f, center + r - 1, 2 * r - 1, if (corner < center) 180f else 0f, if (corner < center) 90f else -90f, false)
        lineTo(center, 0f)
        close()
    }

    /** 沿着上边和圆角的一条细亮线，到圆角下面就淡没了 */
    class Rim(private val view: View, dark: Boolean) : Drawable() {
        private val color = if (dark) 0x24ffffff else 0x99ffffff.toInt()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = view.resources.displayMetrics.density
        }
        private var line = Path()

        override fun onBoundsChange(bounds: Rect) {
            line = path(view, paint.strokeWidth / 2)
            paint.shader = LinearGradient(0f, 0f, 0f, radius(view) * 1.4f, color, color and 0xffffff, Shader.TileMode.CLAMP)
        }

        override fun draw(canvas: Canvas) = canvas.drawPath(line, paint)

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(colorFilter: ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
