/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 分类设置页通用基类，支持跨多个 ManagedPreferenceProvider 复用设置项与启用联动。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.CallSuper
import androidx.annotation.StringRes
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceVisibilityEvaluator
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.utils.LongClickPreference

/**
 * 分类设置页基类：
 * - 允许把来自 [AppPrefs] 与 [ThemeManager.prefs] 的既有设置项按 Windows / iOS 8 大分类重新编排；
 * - 完整保留原有存储键、默认值、摘要逻辑、启用联动与 DirectBoot 同步；
 * - 自动继承 [PaddingPreferenceFragment] 的暖纸卡片样式与搜索跳转高亮定位。
 */
abstract class CategoryPreferenceFragment(
    private vararg val providers: ManagedPreferenceProvider
) : PaddingPreferenceFragment() {

    private val evaluators = mutableListOf<ManagedPreferenceVisibilityEvaluator>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        providers.forEach { provider ->
            evaluators += ManagedPreferenceVisibilityEvaluator(provider) { changed ->
                lifecycleScope.launch {
                    changed.forEach { (key, enabled) ->
                        findPreference<Preference>(key)?.isEnabled = enabled
                    }
                }
            }.also {
                // 先记下现在的状态；不记的话，进页面后第一次改动不会让相关选项变亮或变灰
                it.evaluateVisibility()
            }
        }
    }

    protected abstract fun buildPreferenceScreen(screen: PreferenceScreen)

    /** 改了能在键盘上看到效果的页面，右下角放「试打」 */
    protected open val canTryKeyboard: Boolean get() = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!canTryKeyboard) return
        val frame = listView?.parent as? FrameLayout ?: return
        val side = WarmPaperUi.dp(frame.context, 16f)
        frame.addView(
            TryKeyboardBar(requireActivity(), listView),
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(side, 0, side, side) }
        )
    }

    override fun listBottom(insets: WindowInsetsCompat): Int = super.listBottom(insets).let {
        if (!canTryKeyboard) it
        else maxOf(it, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom) + WarmPaperUi.dp(requireContext(), TryKeyboardBar.ROOM_DP)
    }

    @CallSuper
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(preferenceManager.context).also { screen ->
            buildPreferenceScreen(screen)
        }
    }

    override fun onStop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            AppPrefs.getInstance().syncToDeviceEncryptedStorage()
            if (providers.any { it === ThemeManager.prefs }) {
                ThemeManager.syncToDeviceEncryptedStorage()
            }
        }
        super.onStop()
    }

    override fun onDestroy() {
        evaluators.forEach { it.destroy() }
        evaluators.clear()
        super.onDestroy()
    }

    /** 向当前分组添加一个带固定 key 的普通设置项（供搜索定位高亮） */
    protected fun PreferenceGroup.addKeyedPreference(
        key: String,
        title: String,
        summary: String? = null,
        onClick: ((Preference) -> Unit)? = null
    ): Preference {
        val pref = Preference(context).apply {
            this.key = key
            this.title = title
            if (summary != null) this.summary = summary
            isIconSpaceReserved = false
            isSingleLineTitle = false
            if (onClick != null) {
                setOnPreferenceClickListener { p ->
                    onClick(p)
                    true
                }
            }
        }
        addPreference(pref)
        return pref
    }

    protected fun PreferenceGroup.addKeyedPreference(
        key: String,
        @StringRes titleRes: Int,
        summary: String? = null,
        onClick: ((Preference) -> Unit)? = null
    ): Preference = addKeyedPreference(key, context.getString(titleRes), summary, onClick)

    protected fun PreferenceGroup.addKeyedLongClickPreference(
        key: String,
        @StringRes titleRes: Int,
        summary: String? = null,
        onClick: (() -> Unit)? = null,
        onLongClick: (() -> Unit)? = null
    ): LongClickPreference {
        val pref = LongClickPreference(context).apply {
            this.key = key
            setTitle(titleRes)
            if (summary != null) this.summary = summary
            isIconSpaceReserved = false
            isSingleLineTitle = false
            if (onClick != null) {
                setOnPreferenceClickListener {
                    onClick()
                    true
                }
            }
            setOnPreferenceLongClickListener(onLongClick)
        }
        addPreference(pref)
        return pref
    }

    /** 从指定 [ManagedPreferenceProvider] 按 key 取出已有设置项 UI 添加到当前分组 */
    protected fun PreferenceGroup.addManaged(
        provider: ManagedPreferenceProvider,
        vararg keys: String
    ) {
        val byKey = provider.managedPreferencesUi.associateBy { it.key }
        keys.forEach { key ->
            val ui = byKey[key] ?: return@forEach
            addPreference(ui.createUi(context).apply {
                isEnabled = ui.isEnabled()
            })
        }
    }

    /** 将指定 [ManagedPreferenceProvider] 的全部设置项 UI 按原顺序添加到当前分组 */
    protected fun PreferenceGroup.addAllManaged(provider: ManagedPreferenceProvider) {
        provider.managedPreferencesUi.forEach { ui ->
            addPreference(ui.createUi(context).apply {
                isEnabled = ui.isEnabled()
            })
        }
    }

    override fun onResume() {
        super.onResume()
        preferenceScreen?.let { syncShown(it) }
    }

    /** 同一项设置可能在别的页面、或者被这一页的按钮改过：显示以存着的值为准 */
    protected fun syncShown(group: PreferenceGroup) {
        val sp = preferenceManager.sharedPreferences ?: return
        for (i in 0 until group.preferenceCount) {
            val p = group.getPreference(i)
            if (p is PreferenceGroup) syncShown(p)
            else if (p is androidx.preference.TwoStatePreference && p.isPersistent && sp.contains(p.key)) {
                p.isChecked = sp.getBoolean(p.key, p.isChecked)
            } else if (p is androidx.preference.ListPreference && p.isPersistent && sp.contains(p.key)) {
                p.value = sp.getString(p.key, p.value)
            }
        }
    }

    protected fun PreferenceScreen.addSection(
        title: String,
        block: PreferenceCategory.() -> Unit
    ): PreferenceCategory {
        val cat = PreferenceCategory(context).apply {
            this.title = title
            isIconSpaceReserved = false
        }
        addPreference(cat)
        cat.block()
        return cat
    }
}
