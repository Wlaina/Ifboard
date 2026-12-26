/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.bar.ui

import android.content.Context
import android.content.res.ColorStateList
import android.view.ViewPropertyAnimator
import android.graphics.drawable.Drawable
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.utils.borderlessRippleDrawable
import org.fcitx.fcitx5.android.utils.circlePressHighlightDrawable
import splitties.dimensions.dp
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.wrapContent
import splitties.views.gravityCenter
import splitties.views.imageResource
import splitties.views.padding

class ToolButton(context: Context) : CustomGestureView(context) {

    companion object {
        val disableAnimation by AppPrefs.getInstance().advanced.disableAnimation
    }

    private val image = imageView {
        isClickable = false
        isFocusable = false
        padding = dp(8)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
    }

    var iconRotation: Float
        get() = image.rotation
        set(value) {
            image.rotation = value
        }

    constructor(context: Context, @DrawableRes icon: Int, theme: Theme) : this(context) {
        image.imageTintList = ColorStateList.valueOf(theme.keyTextColor)
        setIcon(icon)
        setPressHighlightColor(theme.keyPressHighlightColor)
        add(image, lParams(wrapContent, wrapContent, gravityCenter))
    }

    fun iconAnimate(): ViewPropertyAnimator = image.animate()

    fun setCircleBackground(@ColorInt color: Int?) {
        val lp = image.layoutParams as LayoutParams
        if (color == null) {
            image.background = null
            image.padding = dp(8)
            image.layoutParams = lp.apply { width = wrapContent; height = wrapContent; setMargins(0, 0, 0, 0) }
        } else {
            image.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(color)
            }
            // 按住时外面有一圈光晕，以按钮正中为圆心；圆底四边留一样宽，两个圆才同心
            image.padding = dp(5)
            image.layoutParams = lp.apply { width = LayoutParams.MATCH_PARENT; height = LayoutParams.MATCH_PARENT; dp(3).let { setMargins(it, it, it, it) } }
        }
    }

    fun setIcon(@DrawableRes icon: Int) {
        image.imageResource = icon
    }

    fun setImage(image: Drawable?) = this.image.setImageDrawable(image)

    /** 用其他应用自己的彩色图标；传 null 就换回 [fallback]，按主题着色 */
    fun setAppIcon(icon: Drawable?, @DrawableRes fallback: Int, theme: Theme) {
        if (icon != null) {
            image.imageTintList = null
            image.setImageDrawable(icon)
        } else {
            image.imageTintList = ColorStateList.valueOf(theme.keyTextColor)
            setIcon(fallback)
        }
    }

    /** 出现时轻轻淡入放大；关了动画就直接显示 */
    fun popIn() {
        animate().cancel()
        if (disableAnimation) {
            alpha = 1f; scaleX = 1f; scaleY = 1f
            return
        }
        alpha = 0f; scaleX = 0.5f; scaleY = 0.5f
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240L)
            .setInterpolator(OvershootInterpolator(1.4f)).start()
    }

    fun setPressHighlightColor(@ColorInt color: Int) {
        background = if (disableAnimation) {
            circlePressHighlightDrawable(color)
        } else {
            borderlessRippleDrawable(color, dp(20))
        }
    }
}
