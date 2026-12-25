/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * 设置界面的统一样式：奶油色画布与卡片、衬线大标题、可换的主色、胶囊按钮与弹窗
 */
package org.fcitx.fcitx5.android.ui.common

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.animation.TimeInterpolator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.widget.CompoundButton
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.widget.Toolbar
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.PlateColor

object WarmPaperUi {

    data class Palette(
        val canvas: Int,
        val surface: Int,
        val cardBg: Int,
        val glassBg: Int,
        val glassBorder: Int,
        val dialogBg: Int,
        val text: Int,
        val textSecondary: Int,
        val muted: Int,
        val divider: Int,
        val borderStrong: Int,
        val brand: Int,
        val onBrand: Int,
        val brandInk: Int,
        val brandSoft: Int,
        val error: Int,
        val sage: Int,
        val amber: Int
    )

    const val CARD_LIGHT = 0xFFEFE9DE.toInt()
    const val CARD_DARK = 0xFF282623.toInt()

    /** 设置卡片的圆角 */
    const val CARD_RADIUS_DP = 16f

    private val LIGHT = Palette(
        canvas = 0xFFFAF9F5.toInt(),
        surface = 0xFFFAF9F5.toInt(),
        cardBg = CARD_LIGHT, // 奶油色卡片放在更浅的画布上，靠色块分层，不用阴影
        glassBg = 0xF0FAF9F5.toInt(),
        glassBorder = 0xFFE6DFD8.toInt(),
        dialogBg = 0xFFFAF9F5.toInt(),
        text = 0xFF141413.toInt(),
        textSecondary = 0xFF3D3D3A.toInt(),
        muted = 0xFF5C5A54.toInt(), // 说明文字也要看得清：卡片上对比度 5.7
        divider = 0xFFDFD7CA.toInt(),
        borderStrong = 0xFFDDD5CA.toInt(),
        brand = 0xFFCC785C.toInt(),
        onBrand = 0xFFFFFFFF.toInt(),
        brandInk = 0xFFA9583E.toInt(),
        brandSoft = 0x21CC785C.toInt(),
        error = 0xFFC64545.toInt(),
        sage = 0xFF4E8A5B.toInt(),
        amber = 0xFFB0742A.toInt()
    )

    /** 上面放白字的红底；深色模式的文字红更亮，不能当底色 */
    val ERROR_FILL = 0xFFB53333.toInt()

    private val DARK = Palette(
        canvas = 0xFF181715.toInt(),
        surface = 0xFF1F1E1B.toInt(),
        cardBg = CARD_DARK,
        glassBg = 0xF01F1E1B.toInt(),
        glassBorder = 0xFF34312D.toInt(),
        dialogBg = 0xFF252320.toInt(),
        text = 0xFFFAF9F5.toInt(),
        textSecondary = 0xFFD5D2C9.toInt(),
        muted = 0xFFB0ADA4.toInt(),
        divider = 0xFF3A3732.toInt(),
        borderStrong = 0xFF45413B.toInt(),
        brand = 0xFFCC785C.toInt(),
        onBrand = 0xFFFFFFFF.toInt(),
        brandInk = 0xFFE0957B.toInt(),
        brandSoft = 0x33CC785C.toInt(),
        error = 0xFFED8079.toInt(),
        sage = 0xFF7FBF8C.toInt(),
        amber = 0xFFE8A55A.toInt()
    )

    /** 只要底色和文字、不管主色时用 */
    fun palette(dark: Boolean) = if (dark) DARK else LIGHT

    fun isDark(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private var cached: Triple<AppAccent.Tones, Boolean, Palette>? = null

    /** 当前深浅色加上用户选的主色。每一行设置都会来取，所以记住上次的结果 */
    fun palette(context: Context): Palette {
        val dark = isDark(context)
        val tones = AppAccent.current.tones(context, dark)
        cached?.let { (t, d, p) -> if (t == tones && d == dark) return p }
        return (if (dark) DARK else LIGHT).copy(
            brand = tones.fill,
            onBrand = tones.on,
            brandInk = tones.ink,
            brandSoft = ColorUtils.setAlphaComponent(tones.fill, if (dark) 0x33 else 0x21)
        ).also { cached = Triple(tones, dark, it) }
    }

    /** 中等字重：行标题、分组标题、按钮。比正文重一档，层次靠它拉开 */
    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private var serif: Typeface? = null

    /** 大标题的衬线字体，只带了设置界面用得到的字；没有的字系统会用自己的字体补上 */
    fun serif(context: Context): Typeface = serif
        ?: (runCatching { ResourcesCompat.getFont(context, R.font.ifb_title) }.getOrNull() ?: Typeface.SERIF)
            .also { serif = it }

    /** 标题文字：大标题用衬线，卡片里的小标题用中等字重的无衬线 */
    fun applyTitle(tv: TextView, sizeSp: Float) {
        tv.typeface = if (sizeSp >= 19f) serif(tv.context) else MEDIUM
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        tv.setTextColor(palette(tv.context).text)
    }

    /** 按下时轻轻缩一点。只动缩放，由系统的渲染线程画，不会重新排版 */
    fun pressScale(view: View, to: Float = 0.98f) {
        if (!Motion.enabled) return
        fun anim(v: Float, ms: Long, curve: TimeInterpolator) = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, v).setDuration(ms),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, v).setDuration(ms)
            )
            interpolator = curve
        }
        view.stateListAnimator = StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_pressed), anim(to, 90, DecelerateInterpolator()))
            addState(intArrayOf(), anim(1f, Spring.FAST.durationMs, Spring.FAST))
        }
    }

    /** 首页图标的底色和线条颜色：同一组用同一种颜色，扫一眼就能分清 */
    fun iconTones(context: Context, hue: Int): Pair<Int, Int> {
        val p = palette(context)
        // 实色底加白图标。主色组跟着主色走，主色很浅时图标用深色
        if (hue == p.brand) return p.brand to p.onBrand
        val fill = if (isDark(context)) PlateColor.blend(hue, Color.BLACK, 0.12) else hue
        return fill to if (PlateColor.contrast(Color.WHITE, fill) >= 2.9) Color.WHITE else 0xFF1B1A18.toInt()
    }

    /** 顶栏底色，内容滚到下面时才慢慢显出一条细线 */
    private class BarBackground(private val fill: Int, line: Int, private val height: Float) : Drawable() {
        private val paint = Paint().apply { color = line }
        var shown = 0f
            set(value) {
                if (field == value) return
                field = value
                invalidateSelf()
            }

        override fun draw(canvas: Canvas) {
            canvas.clipRect(bounds)
            canvas.drawColor(fill)
            if (shown <= 0f) return
            paint.alpha = (255 * shown).toInt()
            canvas.drawRect(bounds.left.toFloat(), bounds.bottom - height, bounds.right.toFloat(), bounds.bottom.toFloat(), paint)
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.OPAQUE
    }

    /**
     * [scrolled] 内容往上滚了多少像素。
     * [largeTitle] 是页面里大标题的高度：它滚走之后，顶栏上的小标题才慢慢出来；没有大标题就是 0
     */
    fun setToolbarScroll(toolbar: View?, scrolled: Int, largeTitle: Int = 0) {
        val bg = toolbar?.background as? BarBackground ?: return
        val fade = dpf(toolbar.context, 20f)
        bg.shown = ((scrolled - largeTitle) / fade).coerceIn(0f, 1f)
        val alpha = if (largeTitle == 0) 1f else ((scrolled - largeTitle * 0.55f) / fade).coerceIn(0f, 1f)
        (toolbar as? ViewGroup)?.children?.forEach { if (it is TextView) it.alpha = alpha }
    }

    /** 手机横过来时屏幕很矮：大标题、留白都要收紧 */
    fun isShort(context: Context): Boolean = context.resources.configuration.screenHeightDp < 480

    /** 横着的手机和平板：左边固定一列分类，右边显示打开的那一页 */
    fun isTwoPane(context: Context): Boolean = context.resources.configuration.let {
        it.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && it.screenWidthDp >= 640
    }

    /** 左边那一列有多宽 */
    fun sidebarWidth(context: Context): Int =
        dp(context, (context.resources.configuration.screenWidthDp * 0.34f).coerceIn(248f, 340f))

    /** 设置列表最宽多少，再宽一行字就拉得太长 */
    const val LIST_MAX_WIDTH_DP = 720f

    fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun dpf(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    /** 启用真正全透明系统栏的 Edge-to-Edge（避免默认 auto 样式在 API 29+/35+ 开启对比度遮罩） */
    fun enableEdgeToEdge(activity: ComponentActivity, dark: Boolean = isDark(activity)) {
        val style = if (dark) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        activity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        applySystemBars(activity)
    }

    /** 配置边缘到边缘状态栏与导航栏对比度 */
    fun applySystemBars(activity: Activity) {
        val dark = isDark(activity)
        val window: Window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            @Suppress("DEPRECATION")
            window.isStatusBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    /** 顶栏与页面同色、没有分割线，看起来和内容是一整块 */
    fun styleGlassToolbar(toolbar: Toolbar) {
        val p = palette(toolbar.context)
        toolbar.background = BarBackground(p.canvas, p.divider, maxOf(1f, dpf(toolbar.context, 0.75f)))
        toolbar.elevation = 0f
        toolbar.setTitleTextColor(p.text)
        styleToolbarChildren(toolbar, p)
        toolbar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            styleToolbarChildren(toolbar, p)
        }
    }

    private fun styleToolbarChildren(toolbar: Toolbar, p: Palette) {
        toolbar.children.forEach { child ->
            when (child) {
                is TextView -> {
                    // 和首页大标题用同一种字体
                    child.typeface = serif(child.context)
                    child.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20f)
                    child.setTextColor(p.text)
                    child.includeFontPadding = false // 衬线字体上下留白不一样，会比返回箭头高一截
                }
                is ImageButton -> child.imageTintList = ColorStateList.valueOf(p.text)
            }
        }
        toolbar.navigationIcon?.setTint(p.text)
        toolbar.overflowIcon?.setTint(p.text)
    }

    /** 记录顶栏占用的顶部安全高度，供滚动列表设置为 paddingTop（clipToPadding = false 即可滑入玻璃顶栏下方） */
    fun attachToolbarTopInset(toolbar: Toolbar, root: View, onTopOffsetChanged: (Int) -> Unit) {
        val baseHeight = dp(toolbar.context, 56f)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, windowInsets ->
            val bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            toolbar.updatePadding(top = bars.top)
            toolbar.updateLayoutParams<ViewGroup.LayoutParams> {
                height = baseHeight + bars.top
            }
            onTopOffsetChanged(baseHeight + bars.top)
            WindowInsetsCompat.CONSUMED
        }
    }

    fun pillDrawable(
        context: Context,
        fillColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        strokeDp: Float = 0f
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dpf(context, 999f)
        setColor(fillColor)
        if (strokeDp > 0f && strokeColor != Color.TRANSPARENT) {
            setStroke(maxOf(1, dp(context, strokeDp)), strokeColor)
        }
    }

    fun pillRipple(
        context: Context,
        fillColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        strokeDp: Float = 0f
    ): RippleDrawable {
        val p = palette(context)
        val content = pillDrawable(context, fillColor, strokeColor, strokeDp)
        val mask = pillDrawable(context, Color.WHITE)
        return RippleDrawable(ColorStateList.valueOf(p.brandSoft), content, mask)
    }

    /** 按规范着色系统 SwitchCompat（轨道关闭 --border-strong / 打开 --brand，圆钮白色） */
    fun applyPillSwitchDrawables(
        sw: CompoundButton,
        activeTrackColor: Int,
        inactiveTrackColor: Int,
        thumbColor: Int,
        activeThumbColor: Int = thumbColor
    ) {
        val ctx = sw.context
        // 46×28 胶囊开关，22dp 白色圆钮（Readly 规范）
        val radius = dpf(ctx, 14f)
        val trackW = dp(ctx, 46f)
        val trackH = dp(ctx, 28f)
        val checkedTrack = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(activeTrackColor)
            setSize(trackW, trackH)
        }
        val uncheckedTrack = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(inactiveTrackColor)
            setSize(trackW, trackH)
        }
        val track = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), checkedTrack)
            addState(intArrayOf(), uncheckedTrack)
            // 颜色跟着圆钮滑动一起过渡，不是啪地一下换掉
            if (Motion.enabled) {
                setEnterFadeDuration(160)
                setExitFadeDuration(200)
            }
        }
        val thumbSize = dp(ctx, 22f)
        val padH = dp(ctx, 3f)
        val padV = dp(ctx, 3f)
        val thumbStroke = if (androidx.core.graphics.ColorUtils.calculateLuminance(thumbColor) > 0.7) {
            0x26000000
        } else {
            0x33FFFFFF
        }
        val thumbCircle = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            color = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(activeThumbColor, thumbColor)
            )
            setStroke(maxOf(1, dp(ctx, 1f)), thumbStroke)
            setSize(thumbSize, thumbSize)
        }
        // Zero optical padding so SwitchCompat/Switch keep the track inset around the thumb
        val thumb = object : android.graphics.drawable.DrawableWrapper(
            android.graphics.drawable.InsetDrawable(thumbCircle, padH, padV, padH, padV)
        ) {
            override fun getPadding(padding: android.graphics.Rect): Boolean {
                padding.set(0, 0, 0, 0)
                return false
            }
        }
        val minW = dp(ctx, 46f)
        when (sw) {
            is androidx.appcompat.widget.SwitchCompat -> {
                sw.trackDrawable = track
                sw.thumbDrawable = thumb
                sw.trackTintList = null
                sw.thumbTintList = null
                sw.splitTrack = false
                sw.thumbTextPadding = 0
                sw.switchMinWidth = minW
                sw.showText = false
            }
            is android.widget.Switch -> {
                sw.trackDrawable = track
                sw.thumbDrawable = thumb
                sw.trackTintList = null
                sw.thumbTintList = null
                sw.splitTrack = false
                sw.thumbTextPadding = 0
                sw.switchMinWidth = minW
                sw.showText = false
            }
        }
    }

    fun styleSwitches(root: android.view.View?) {
        when (root) {
            is CompoundButton -> styleSwitch(root)
            is android.view.ViewGroup -> {
                for (i in 0 until root.childCount) {
                    styleSwitches(root.getChildAt(i))
                }
            }
        }
    }

    fun styleSwitch(sw: CompoundButton) {
        val p = palette(sw.context)
        tintSwitch(sw, p.brand, p.onBrand)
    }

    /** 用 [brand] 当打开时的颜色，[onBrand] 是放在它上面的字色 */
    fun tintSwitch(sw: CompoundButton, brand: Int, onBrand: Int) {
        val p = palette(sw.context)
        val dark = isDark(sw.context)
        val uncheckedTrack = if (dark) 0xFF45413B.toInt() else 0xFFD9D0C2.toInt()
        val thumbColor = if (dark) p.text else Color.WHITE
        // 主色很浅时（动态取色的深色模式）圆钮要用深色，不然和轨道分不清
        val activeThumb = if (onBrand == Color.WHITE) thumbColor else onBrand
        // 点一下开关整行会重新绑定。颜色没变就别换图，否则正在播的过渡会断，滚动时也白白多做一遍
        val key = listOf(brand, activeThumb, uncheckedTrack)
        if (sw.getTag(R.id.ifb_switch_tones) == key) return
        sw.setTag(R.id.ifb_switch_tones, key)
        applyPillSwitchDrawables(sw, brand, uncheckedTrack, thumbColor, activeThumb)
    }

    /** 24dp 暖纸弹窗：衬线标题 + 胶囊主次按钮（danger 用于高风险确认） */
    private fun applyDialogTheme(
        context: Context,
        window: Window?,
        findView: (Int) -> View?,
        getButton: (Int) -> android.widget.Button?,
        destructive: Boolean
    ) {
        val p = palette(context)
        window?.apply {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(context, 24f)
                setColor(p.dialogBg)
                setStroke(maxOf(1, dp(context, 1f)), p.borderStrong)
            }
            // 四周留边，不然窄屏上弹窗会顶到屏幕两侧
            setBackgroundDrawable(android.graphics.drawable.InsetDrawable(bg, dp(context, 16f)))
        }
        val titleIds = listOfNotNull(
            context.resources.getIdentifier("alertTitle", "id", context.packageName).takeIf { it != 0 },
            context.resources.getIdentifier("alertTitle", "id", "android").takeIf { it != 0 }
        )
        titleIds.firstNotNullOfOrNull { findView(it) as? TextView }?.let { tv ->
            applyTitle(tv, 20f)
        }
        (findView(android.R.id.message) as? TextView)?.apply {
            setTextColor(p.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setLineSpacing(dpf(context, 2f), 1.05f)
        }
        getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            val fill = if (destructive) ERROR_FILL else p.brand
            androidx.core.view.ViewCompat.setBackgroundTintList(this, null)
            backgroundTintList = null
            background = pillRipple(context, fill)
            setTextColor(if (destructive) Color.WHITE else p.onBrand)
            isAllCaps = false
            typeface = MEDIUM
            setPadding(dp(context, 18f), dp(context, 8f), dp(context, 18f), dp(context, 8f))
            minHeight = dp(context, 38f)
        }
        // 按钮离弹窗的边和圆角远一点，和上面的内容对齐
        (getButton(AlertDialog.BUTTON_POSITIVE)?.parent as? View)?.updatePadding(
            left = dp(context, 20f), top = dp(context, 14f), right = dp(context, 20f), bottom = dp(context, 14f)
        )
        listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL).forEach { which ->
            getButton(which)?.apply {
                androidx.core.view.ViewCompat.setBackgroundTintList(this, null)
                backgroundTintList = null
                background = pillRipple(context, p.surface, p.borderStrong, 1f)
                setTextColor(p.textSecondary)
                isAllCaps = false
                setPadding(dp(context, 16f), dp(context, 8f), dp(context, 16f), dp(context, 8f))
                minHeight = dp(context, 38f)
            }
        }
    }

    fun styleAlertDialog(dialog: AlertDialog, destructive: Boolean = false): AlertDialog {
        applyDialogTheme(
            dialog.context,
            dialog.window,
            { id -> dialog.findViewById(id) },
            { which -> dialog.getButton(which) },
            destructive
        )
        spaceChoices(dialog.listView)
        return dialog
    }

    /** 选项列表里的一项：名字，下面一行小一号的说明 */
    fun choice(context: Context, title: String, note: String): CharSequence = SpannableStringBuilder(title).apply {
        append('\n')
        val from = length
        append(note)
        setSpan(RelativeSizeSpan(0.82f), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(ForegroundColorSpan(palette(context).muted), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** 带说明的选项之间留点空，不然分不清哪句说明是谁的 */
    private fun spaceChoices(list: ListView?) {
        if (list?.adapter?.takeIf { it.count > 0 }?.getItem(0) !is Spanned) return
        list!!.divider = ColorDrawable(Color.TRANSPARENT)
        list.dividerHeight = dp(list.context, 14f)
        list.selector = ColorDrawable(Color.TRANSPARENT)
    }

    fun styleAlertDialog(
        dialog: androidx.appcompat.app.AlertDialog,
        destructive: Boolean = false
    ): androidx.appcompat.app.AlertDialog {
        applyDialogTheme(
            dialog.context,
            dialog.window,
            { id -> dialog.findViewById(id) },
            { which -> dialog.getButton(which) },
            destructive
        )
        spaceChoices(dialog.listView)
        return dialog
    }
}

fun AlertDialog.showWarm(destructive: Boolean = false): AlertDialog {
    show()
    return WarmPaperUi.styleAlertDialog(this, destructive)
}

fun androidx.appcompat.app.AlertDialog.showWarm(
    destructive: Boolean = false
): androidx.appcompat.app.AlertDialog {
    show()
    return WarmPaperUi.styleAlertDialog(this, destructive)
}
