/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 分类设置页通用基类，支持跨多个 ManagedPreferenceProvider 复用设置项与启用联动。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.os.Build
import android.os.Bundle
import androidx.annotation.CallSuper
import androidx.annotation.StringRes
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
            }
        }
    }

    protected abstract fun buildPreferenceScreen(screen: PreferenceScreen)

    @CallSuper
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        evaluators.forEach { it.evaluateVisibility() }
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
