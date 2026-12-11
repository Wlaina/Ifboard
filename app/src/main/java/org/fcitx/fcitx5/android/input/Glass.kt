/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard "warm paper · liquid glass": blurred translucent keyboard background (cross-window blur)
 * and frosted long-press popups (the keyboard behind them is blurred with RenderEffect).
 */
package org.fcitx.fcitx5.android.input

import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.lsposed.hiddenapibypass.HiddenApiBypass
import timber.log.Timber
import java.lang.reflect.Method

object Glass {

    val enabled: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ThemeManager.prefs.glassEffect.getValue()

    /** translucent version of a surface color (template "standard" glass: ~70% opacity) */
    @ColorInt
    fun tint(@ColorInt color: Int, alpha: Float = 0.70f): Int =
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
            mSetColor?.invoke(d, tint(color))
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

    /** Update blur corner radius in place when switching between docked and floating mode */
    fun updateCornerRadius(view: View, cornerRadiusDp: Float) {
        val d = view.background ?: return
        if (!ensureBlurMethods(d)) return
        runCatching {
            val px = cornerRadiusDp * view.resources.displayMetrics.density
            mSetCornerRadius1?.invoke(d, px)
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
