/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.keyboard

import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import androidx.annotation.ColorInt

fun radiusDrawable(
    r: Float, @ColorInt
    color: Int = Color.WHITE
): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = r
}

fun insetRadiusDrawable(
    hInset: Int,
    vInset: Int,
    r: Float = 0f,
    @ColorInt color: Int = Color.WHITE
): Drawable = InsetDrawable(
    radiusDrawable(r, color),
    hInset, vInset, hInset, vInset
)

/** 四个角各自决定圆不圆，四边各自留边 */
fun frameDrawable(l: Int, t: Int, r: Int, b: Int, radius: Float, corners: Int, @ColorInt color: Int): Drawable =
    InsetDrawable(
        GradientDrawable().apply {
            setColor(color)
            if (corners == KeyFrame.ALL) cornerRadius = radius
            else cornerRadii = FloatArray(8) { if (corners and (1 shl (it / 2)) != 0) radius else 0f }
        },
        l, t, r, b
    )

/** 和 [insetRadiusDrawable] 一样的形状 */
fun insetRoundShape(hInset: Int, vInset: Int, r: Float): (Path, Rect) -> Unit = { path, b ->
    path.addRound(b.left + hInset, b.top + vInset, b.right - hInset, b.bottom - vInset, r, KeyFrame.ALL)
}

/** 和 [frameDrawable] 一样：[corners] 里没有的角是直的，圆角最大到短边的一半 */
fun Path.addRound(left: Int, top: Int, right: Int, bottom: Int, radius: Float, corners: Int) {
    if (right <= left || bottom <= top) return
    val r = radius.coerceAtMost(minOf(right - left, bottom - top) / 2f)
    addRoundRect(
        left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(),
        FloatArray(8) { if (corners and (1 shl (it / 2)) != 0) r else 0f }, Path.Direction.CW
    )
}

fun insetOvalDrawable(
    hInset: Int,
    vInset: Int,
    @ColorInt color: Int = Color.WHITE
): Drawable = InsetDrawable(
    GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    },
    hInset, vInset, hInset, vInset
)

private fun GradientDrawable.keyCorners(radius: Float, corners: Int) = apply {
    if (corners == KeyFrame.ALL) cornerRadius = radius
    else cornerRadii = FloatArray(8) { if (corners and (1 shl (it / 2)) != 0) radius else 0f }
}

fun shadowedKeyBackgroundDrawable(
    @ColorInt bkgColor: Int,
    @ColorInt shadowColor: Int,
    radius: Float,
    shadowWidth: Int,
    hMargin: Int,
    vMargin: Int,
    corners: Int = KeyFrame.ALL
): Drawable = LayerDrawable(
    arrayOf(
        radiusDrawable(radius, shadowColor).keyCorners(radius, corners),
        radiusDrawable(radius, bkgColor).keyCorners(radius, corners),
    )
).apply {
    setLayerInset(0, hMargin, vMargin, hMargin, vMargin - shadowWidth)
    setLayerInset(1, hMargin, vMargin, hMargin, vMargin)
}

fun borderedKeyBackgroundDrawable(
    @ColorInt bkgColor: Int,
    @ColorInt shadowColor: Int,
    radius: Float,
    strokeWidth: Int,
    hMargin: Int,
    vMargin: Int,
    corners: Int = KeyFrame.ALL
): Drawable = LayerDrawable(
    arrayOf(
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            keyCorners(radius, corners)
            setColor(bkgColor)
            setStroke(strokeWidth, shadowColor)
        }
    )
).apply {
    setLayerInset(0, hMargin, vMargin, hMargin, vMargin)
}
