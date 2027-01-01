/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.TextView
import androidx.annotation.Keep
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentContainerView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.PanelCorners
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.toast
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent

class ThemeFragment : Fragment() {

    private lateinit var previewUi: KeyboardPreviewUi

    private lateinit var tabLayout: TabLayout

    private lateinit var followNote: TextView

    private val args by lazyRoute<SettingsRoute.Theme>()

    private val prefs get() = ThemeManager.prefs
    private val follow get() = prefs.followSystemDayNightTheme.getValue()

    /** 跟随系统深浅色时，现在是在给深色选还是给浅色选 */
    private var forDark = false

    /** 正在选的那一格现在用的皮肤 */
    fun current(): Theme = when {
        !follow -> ThemeManager.activeTheme
        else -> ThemeManager.skinFor(forDark)
    }

    fun pick(theme: Theme) {
        if (prefs.unifiedColor.getValue()) {
            // 自己挑了皮肤，就是要和软件分开
            prefs.unifiedColor.setValue(false)
            followNote.isVisible = false
            requireContext().toast("键盘改用这套皮肤，不再跟着主色")
        }
        when {
            !follow -> ThemeManager.setNormalModeTheme(theme)
            forDark -> prefs.darkModeTheme.setValue(theme)
            else -> prefs.lightModeTheme.setValue(theme)
        }
        showCurrent()
    }

    private fun showCurrent() {
        previewUi.setTheme(current())
        childFragmentManager.fragments.forEach { (it as? ThemeListFragment)?.updateSelectedThemes() }
    }

    @Keep
    private val onThemeChangeListener = ThemeManager.OnThemeChangeListener {
        lifecycleScope.launch { previewUi.setTheme(current()) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_DARK, forDark)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = with(requireContext()) {
        forDark = savedInstanceState?.getBoolean(STATE_DARK) ?: when (args.slot) {
            "dark" -> true
            "light" -> false
            else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        previewUi = KeyboardPreviewUi(this, current())
        ThemeManager.addOnChangedListener(onThemeChangeListener)
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val keyboard = previewUi.root.apply {
            outlineProvider = if (ThemeManager.prefs.panelCorners.getValue()) PanelCorners.TopShadow else ViewOutlineProvider.BOUNDS
            elevation = dp(4f)
        }

        // 按这一栏的宽度缩放；横屏时屏幕矮，别把下面的皮肤挤没了
        val preview = FitPreview(this, keyboard, (resources.displayMetrics.heightPixels * (if (landscape) 0.27f else 0.3f)).toInt())

        val p = WarmPaperUi.palette(this)
        tabLayout = TabLayout(this).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setTabTextColors(p.textSecondary, p.brandInk)
            setSelectedTabIndicatorColor(p.brand)
        }

        if (follow) {
            tabLayout.addTab(tabLayout.newTab().setText("浅色时用"), !forDark)
            tabLayout.addTab(tabLayout.newTab().setText("深色时用"), forDark)
            tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    forDark = tab.position == 1
                    showCurrent()
                }

                override fun onTabUnselected(tab: TabLayout.Tab) = Unit
                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            })
        } else {
            tabLayout.visibility = View.GONE
        }

        followNote = TextView(this).apply {
            text = "选择皮肤后将停止跟随应用主色"
            setTextColor(p.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(20), dp(12), dp(20), 0)
            this.isVisible = prefs.unifiedColor.getValue()
        }

        val list = FragmentContainerView(this).apply { id = R.id.ifb_theme_list }

        val previewWrapper = constraintLayout {
            add(preview, lParams(matchParent, wrapContent) {
                topOfParent()
                centerHorizontally()
            })
            add(tabLayout, lParams(matchParent, wrapContent) {
                centerHorizontally()
                below(preview)
                bottomOfParent()
            })
            background = LayerDrawable(
                arrayOf(
                    GradientDrawable().apply { setColor(p.cardBg) },
                    GradientDrawable().apply { setColor(p.borderStrong) }
                )
            ).apply {
                setLayerGravity(1, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
                setLayerHeight(1, maxOf(1, dp(1)))
            }
            elevation = 0f
        }

        constraintLayout {
            add(previewWrapper, lParams(height = wrapContent) {
                topOfParent()
                startOfParent()
                endOfParent()
            })
            add(followNote, lParams(height = wrapContent) {
                below(previewWrapper)
                startOfParent()
                endOfParent()
            })
            add(list, lParams {
                below(followNote)
                startOfParent()
                endOfParent()
                bottomOfParent()
            })
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (childFragmentManager.findFragmentById(R.id.ifb_theme_list) == null) {
            childFragmentManager.beginTransaction().add(R.id.ifb_theme_list, ThemeListFragment()).commit()
        }
    }

    /** 按原尺寸排好键盘，再整体缩到放得下 */
    private class FitPreview(context: Context, private val child: View, private val maxHeight: Int) : ViewGroup(context) {
        private val gap = dp(10)

        init {
            clipChildren = false
            clipToPadding = false
            addView(child)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            child.measure(any, any)
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val scale = minOf(
                0.5f, (w - 2f * gap) / child.measuredWidth.coerceAtLeast(1),
                maxHeight.toFloat() / child.measuredHeight.coerceAtLeast(1)
            )
            child.pivotX = 0f
            child.pivotY = 0f
            child.scaleX = scale
            child.scaleY = scale
            child.translationX = (w - child.measuredWidth * scale) / 2
            child.translationY = gap.toFloat()
            setMeasuredDimension(w, (child.measuredHeight * scale).toInt() + 2 * gap)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) =
            child.layout(0, 0, child.measuredWidth, child.measuredHeight)
    }

    override fun onStop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ThemeManager.syncToDeviceEncryptedStorage()
        }
        super.onStop()
    }

    override fun onDestroy() {
        ThemeManager.removeOnChangedListener(onThemeChangeListener)
        super.onDestroy()
    }

    private companion object {
        const val STATE_DARK = "for_dark"
    }
}
