/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.setup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.activity.addCallback
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceManager
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.databinding.ActivitySetupBinding
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.setup.SetupPage.Companion.firstUndonePage
import org.fcitx.fcitx5.android.ui.setup.SetupPage.Companion.isLastPage
import org.fcitx.fcitx5.android.utils.notificationManager
import kotlin.math.max

class SetupActivity : FragmentActivity() {

    private lateinit var viewPager: ViewPager2

    private lateinit var skipButton: Button
    private lateinit var prevButton: Button
    private lateinit var nextButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        org.fcitx.fcitx5.android.utils.UiLanguage.legacyApply(resources)
        super.onCreate(savedInstanceState)
        WarmPaperUi.enableEdgeToEdge(this)
        val binding = ActivitySetupBinding.inflate(layoutInflater)
        var bars = Insets.NONE
        fun place() {
            // 平板上内容居中限宽，按钮跟着内容的边走。宽度用实际的：横屏时系统报的屏幕宽度不算摄像头那一条
            val width = binding.root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val side = GuideColumn.extraSide(this, width - bars.left - bars.right)
            binding.viewpager.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            binding.skipButton.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = bars.top
                rightMargin = bars.right + side
            }
            binding.prevButton.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = bars.left + side
                bottomMargin = bars.bottom
            }
            binding.nextButton.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                rightMargin = bars.right + side
                bottomMargin = bars.bottom
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val sys = windowInsets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val mandatory = windowInsets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
            bars = Insets.of(sys.left, sys.top, sys.right, max(sys.bottom, mandatory.bottom))
            place()
            windowInsets
        }
        binding.root.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) v.post { place() } }
        setContentView(binding.root)
        skipButton = binding.skipButton.apply {
            text = getString(R.string.skip)
            setOnClickListener { finishGuide() }
        }
        prevButton = binding.prevButton.apply {
            text = getString(R.string.prev)
            setOnClickListener { viewPager.currentItem -= 1 }
        }
        nextButton = binding.nextButton.apply {
            // 主要操作做成实心胶囊，和「上一步 / 跳过」区分开
            val p = WarmPaperUi.palette(context)
            val side = WarmPaperUi.dp(context, 12f)
            nextCapsule = android.graphics.drawable.InsetDrawable(
                android.graphics.drawable.GradientDrawable().apply {
                    setColor(p.brand)
                    cornerRadius = WarmPaperUi.dpf(context, 24f)
                }, side, WarmPaperUi.dp(context, 4f), side, WarmPaperUi.dp(context, 4f)
            )
            setPadding(side + WarmPaperUi.dp(context, 22f), 0, side + WarmPaperUi.dp(context, 22f), 0)
            setOnClickListener {
                if (viewPager.currentItem != SetupPage.entries.size - 1)
                    viewPager.currentItem += 1
                else finishGuide()
            }
        }
        // 只有第一次自动弹出的引导才记进度；自己点开重看的中途退出，下次不会再弹
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        tracking = SetupPage.hasUndonePage() || prefs.contains(PREF_PROGRESS)
        viewPager = binding.viewpager.apply {
            adapter = Adapter()
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    // hide prev button for the first page
                    prevButton.visibility = if (position != 0) View.VISIBLE else View.GONE
                    nextButton.text =
                        getString(if (position.isLastPage()) R.string.done else R.string.next)
                    skipButton.visibility = if (position.isLastPage()) View.GONE else View.VISIBLE
                    waiting = SetupPage.valueOf(position).takeIf { it.required && !it.isDone() }
                    styleNext()
                    if (tracking) prefs.edit { putInt(PREF_PROGRESS, position) }
                }
            })
        }
        // skip to undone page
        val resume = prefs.getInt(PREF_PROGRESS, -1)
            .takeIf { it in SetupPage.Typing.ordinal until SetupPage.entries.size }
        val start = firstUndonePage()?.ordinal
            ?: (resume ?: SetupPage.Typing.ordinal).takeIf { savedInstanceState == null }
        start?.let { viewPager.setCurrentItem(it, false) }
        onBackPressedDispatcher.addCallback(this) {
            if (viewPager.currentItem > 0) viewPager.currentItem -= 1 else finishGuide()
        }
        shown = true
        createNotificationChannel()
        for (key in listOf(Settings.Secure.ENABLED_INPUT_METHODS, Settings.Secure.DEFAULT_INPUT_METHOD))
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(key), false, imeObserver)
    }

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(imeObserver)
        super.onDestroy()
    }

    private lateinit var nextCapsule: android.graphics.drawable.Drawable

    /** 停在还没做完的必做步骤上：做完就自动往下走 */
    private var waiting: SetupPage? = null

    /** 这一步还没做，页面上另有主按钮，「下一步」就不抢眼 */
    private fun styleNext() {
        val p = WarmPaperUi.palette(this)
        nextButton.background = if (waiting == null) nextCapsule else null
        nextButton.setTextColor(if (waiting == null) p.onBrand else p.brandInk)
    }

    private val main = Handler(Looper.getMainLooper())

    private val imeObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            // 系统自己的输入法列表要晚一点点才更新
            main.postDelayed({ if (!isDestroyed) checkStep(fromSystem = true) }, 300)
        }
    }

    private fun checkStep(fromSystem: Boolean = false) {
        supportFragmentManager.fragments.forEach { if (it.view != null) (it as? SetupFragment)?.sync() }
        val step = waiting?.takeIf { it.isDone() } ?: return
        // 在系统设置里勾好了就自己回来，不用用户找路；系统不许的话，按返回也一样
        if (fromSystem && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) runCatching {
            startActivity(Intent(this, javaClass))
        }
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        waiting = null
        styleNext()
        viewPager.postDelayed({
            if (!isFinishing && viewPager.currentItem == step.ordinal) viewPager.currentItem = step.ordinal + 1
        }, 600)
    }

    private var tracking = false

    private fun finishGuide() {
        // 自己跳过或退出的就不再接着弹；还没启用键盘的，下次仍会因为没启用而弹
        PreferenceManager.getDefaultSharedPreferences(this).edit { remove(PREF_PROGRESS) }
        finish()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) checkStep()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getText(R.string.setup_channel),
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = CHANNEL_ID }
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun onPause() {
        if (!isFinishing && !isChangingConfigurations && SetupPage.hasUndonePage())
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_baseline_keyboard_24)
                .setContentTitle(getText(R.string.app_name))
                .setContentText(getText(R.string.setup_keyboard))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, javaClass),
                        PendingIntent.FLAG_IMMUTABLE
                    )
                )
                .setAutoCancel(true)
                .build()
                .let { notificationManager.notify(NOTIFY_ID, it) }
        super.onPause()
    }

    override fun onResume() {
        notificationManager.cancel(NOTIFY_ID)
        super.onResume()
    }

    private inner class Adapter : FragmentStateAdapter(this) {
        override fun getItemCount(): Int = SetupPage.entries.size

        override fun createFragment(position: Int): Fragment {
            val page = SetupPage.valueOf(position)
            return (if (page.required) SetupFragment() else SetupGuideFragment()).apply {
                arguments = Bundle().apply { putSerializable(SetupFragment.PAGE, page) }
            }
        }
    }

    companion object {
        private var shown = false
        private const val CHANNEL_ID = "setup"
        private const val NOTIFY_ID = 233
        private const val PREF_PROGRESS = "ifb_setup_progress"

        /**
         * 没走完的引导，从桌面图标回来时系统会把它清掉，要接着弹，不然新用户去系统里打开键盘再回来就找不到它了；
         * 自己跳过的，这次运行里不再弹
         */
        fun shouldShowUp(ctx: android.content.Context) = (!shown && SetupPage.hasUndonePage()) ||
            PreferenceManager.getDefaultSharedPreferences(ctx).contains(PREF_PROGRESS)
    }
}
