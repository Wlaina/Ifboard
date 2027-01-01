/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「模糊音」设置页 —— 总开关 + 11 组声母/韵母模糊音，写入 data/rime/<方案>.custom.yaml，
 * 离开页面时统一部署一次（照 SchemaFragment.onStop）。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.os.Bundle
import android.widget.Toast
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.RimeFuzzy
import org.fcitx.fcitx5.android.ifboard.RimeSchemas
import org.fcitx.fcitx5.android.ui.main.modified.MySwitchPreference

class FuzzyFragment : CategoryPreferenceFragment() {

    private var masterSwitch: MySwitchPreference? = null
    private var preferOriginalSwitch: MySwitchPreference? = null
    private var warningPref: Preference? = null
    private val groupSwitches = LinkedHashMap<RimeFuzzy.Group, MySwitchPreference>()

    private var masterEnabled = false
    private var preferOriginal = RimeFuzzy.DEFAULT_PREFER_ORIGINAL
    private val selectedGroups = LinkedHashSet<RimeFuzzy.Group>()
    private var dirty = false

    override fun onCreate(savedInstanceState: Bundle?) {
        if (savedInstanceState?.getBoolean("ifb_dirty") == true) dirty = true
        super.onCreate(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("ifb_dirty", dirty)
    }

    private var updatingUi = false

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context
        loadState()

        screen.addSection("总开关") {
            masterSwitch = MySwitchPreference(ctx).apply {
                key = "ifb_fuzzy_master"
                isPersistent = false
                title = "启用模糊音"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                isChecked = masterEnabled
                setOnPreferenceChangeListener { _, newValue ->
                    if (updatingUi) return@setOnPreferenceChangeListener true
                    onMasterToggled(newValue == true)
                }
            }.also { addPreference(it) }

            preferOriginalSwitch = MySwitchPreference(ctx).apply {
                key = RimeFuzzy.PREF_PREFER_ORIGINAL
                isPersistent = false
                title = "原音优先"
                summary = "优先显示与输入读音一致的候选"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                isEnabled = masterEnabled
                isChecked = masterEnabled && preferOriginal
                setOnPreferenceChangeListener { _, newValue ->
                    if (updatingUi) return@setOnPreferenceChangeListener true
                    onPreferOriginalToggled(newValue == true)
                }
            }.also { addPreference(it) }

            warningPref = addKeyedPreference(
                key = "ifb_fuzzy_warning",
                title = "部分方案未自动修改",
                summary = ""
            ).apply {
                isVisible = false
                isSelectable = false
            }
        }

        screen.addSection("声母模糊") {
            RimeFuzzy.Group.entries
                .filter { it.category == RimeFuzzy.Category.INITIAL }
                .forEach { group -> addGroupSwitch(group) }
        }

        screen.addSection("韵母模糊") {
            RimeFuzzy.Group.entries
                .filter { it.category == RimeFuzzy.Category.FINAL }
                .forEach { group -> addGroupSwitch(group) }
        }

        renderState()
    }

    private fun androidx.preference.PreferenceCategory.addGroupSwitch(group: RimeFuzzy.Group) {
        val sw = MySwitchPreference(context).apply {
            key = "ifb_fuzzy_${group.key}"
            isPersistent = false
            title = group.label
            summary = group.example
            isIconSpaceReserved = false
            isSingleLineTitle = false
            setOnPreferenceChangeListener { _, newValue ->
                if (updatingUi) return@setOnPreferenceChangeListener true
                onGroupToggled(group, newValue == true)
            }
        }
        addPreference(sw)
        groupSwitches[group] = sw
    }

    override fun onResume() {
        super.onResume()
        if (!dirty) {
            loadState()
            renderState()
        }
    }

    private fun loadState() {
        val ctx = context ?: return
        val dir = RimeSchemas.userDir(ctx)
        val enabledSchemas = RimeSchemas.enabled(ctx)
        val active = RimeFuzzy.loadFromDir(dir, enabledSchemas)
        preferOriginal = loadPreferOriginal()
        selectedGroups.clear()
        if (active.isNotEmpty()) {
            masterEnabled = true
            selectedGroups.addAll(active)
            rememberGroups(active)
        } else {
            masterEnabled = false
            // 保留上次勾选记录，重新打开总开关时可直接恢复
            selectedGroups.addAll(loadRememberedGroups())
        }
        runCatching {
            RimeFuzzy.syncPreferOriginalFlag(dir, preferOriginal = preferOriginal, activeFuzzy = active.isNotEmpty())
        }
    }

    private fun onMasterToggled(on: Boolean): Boolean {
        if (on) {
            masterEnabled = true
            if (selectedGroups.isEmpty()) {
                // 尚未选过任何分组：先打开面板让用户自由挑选，不强行开启未选分组
                renderState()
                toast("请在下方开启需要的模糊音分组")
                return true
            }
            if (!applyCurrentGroups(selectedGroups)) {
                masterEnabled = false
                renderState()
                return false
            }
            renderState()
            return true
        } else {
            rememberGroups(selectedGroups)
            if (!applyCurrentGroups(emptySet())) {
                renderState()
                return false
            }
            masterEnabled = false
            renderState()
            return true
        }
    }

    private fun onPreferOriginalToggled(on: Boolean): Boolean {
        val ctx = context ?: return false
        val dir = RimeSchemas.userDir(ctx)
        val activeFuzzy = masterEnabled && selectedGroups.isNotEmpty()
        runCatching {
            RimeFuzzy.syncPreferOriginalFlag(dir, preferOriginal = on, activeFuzzy = activeFuzzy)
        }.onFailure { e ->
            toast("保存原音优先设置失败：${e.message}")
            renderState()
            return false
        }
        preferOriginal = on
        savePreferOriginal(on)
        dirty = true
        renderState()
        return true
    }

    private fun onGroupToggled(group: RimeFuzzy.Group, on: Boolean): Boolean {
        val next = LinkedHashSet(selectedGroups)
        if (on) next += group else next -= group
        if (!applyCurrentGroups(next)) {
            renderState()
            return false
        }
        selectedGroups.clear()
        selectedGroups.addAll(next)
        rememberGroups(next)
        if (next.isEmpty()) {
            masterEnabled = false
        }
        renderState()
        return true
    }

    /** 把 [groups] 写入目标方案的 *.custom.yaml；若所有目标都不支持则提示并返回 false */
    private fun applyCurrentGroups(groups: Set<RimeFuzzy.Group>): Boolean {
        val ctx = context ?: return false
        val dir = RimeSchemas.userDir(ctx)
        val enabledSchemas = RimeSchemas.enabled(ctx)
        val report = runCatching {
            RimeFuzzy.saveToDir(dir, enabledSchemas, groups)
        }.getOrElse { e ->
            toast("保存模糊音失败：${e.message}")
            return false
        }

        updateSkippedWarning(report.skippedSchemas)
        if (report.updatedSchemas.isEmpty() && report.skippedSchemas.isNotEmpty()) {
            val first = report.skippedSchemas.entries.first()
            toast("${first.key}.custom.yaml ${first.value}，未做修改")
            return false
        }
        if (report.skippedSchemas.isNotEmpty()) {
            toast("部分自定义方案配置已跳过，其余已保存")
        }
        runCatching {
            RimeFuzzy.syncPreferOriginalFlag(dir, preferOriginal = preferOriginal, activeFuzzy = groups.isNotEmpty())
        }
        org.fcitx.fcitx5.android.input.keyboard.TypoCorrector.fuzzyEnabled = groups.isNotEmpty()
        dirty = true
        return true
    }

    private fun updateSkippedWarning(skipped: Map<String, String>) {
        val pref = warningPref ?: return
        if (skipped.isEmpty()) {
            pref.isVisible = false
            return
        }
        pref.isVisible = true
        pref.summary = skipped.entries.joinToString("\n") { (id, reason) ->
            "$id.custom.yaml：$reason"
        }
    }

    private fun renderState() {
        val ctx = context ?: return
        updatingUi = true
        try {
            val dir = RimeSchemas.userDir(ctx)
            val enabledSchemas = RimeSchemas.enabled(ctx)
            val schemaNames = RimeSchemas.list(ctx).associate { it.id to it.name }
            val targets = RimeFuzzy.targetSchemas(dir, enabledSchemas)
            // 只点名正在用的，其余拼音方案也一起生效但不必列出来
            val targetText = targets.filter { it in enabledSchemas }.ifEmpty { targets.take(1) }
                .joinToString("、") { schemaNames[it] ?: it } + "等拼音方案"

            masterSwitch?.isChecked = masterEnabled
            masterSwitch?.summary = when {
                !masterEnabled -> "关闭状态。开启后可把容易读混的声母或韵母互相识别（作用于：$targetText）"
                selectedGroups.isEmpty() -> "已开启总开关，请在下方勾选至少一组模糊音（作用于：$targetText）"
                else -> "已开启 ${selectedGroups.size} 组，离开页面后自动部署生效（作用于：$targetText）"
            }

            preferOriginalSwitch?.let { sw ->
                sw.isEnabled = masterEnabled
                sw.isChecked = masterEnabled && preferOriginal
            }

            for ((group, sw) in groupSwitches) {
                sw.isEnabled = masterEnabled
                sw.isChecked = masterEnabled && group in selectedGroups
            }
        } finally {
            updatingUi = false
        }
    }

    private fun savePreferOriginal(on: Boolean) {
        val ctx = context ?: return
        PreferenceManager.getDefaultSharedPreferences(ctx)
            .edit()
            .putBoolean(RimeFuzzy.PREF_PREFER_ORIGINAL, on)
            .apply()
    }

    private fun loadPreferOriginal(): Boolean {
        val ctx = context ?: return RimeFuzzy.DEFAULT_PREFER_ORIGINAL
        return PreferenceManager.getDefaultSharedPreferences(ctx)
            .getBoolean(RimeFuzzy.PREF_PREFER_ORIGINAL, RimeFuzzy.DEFAULT_PREFER_ORIGINAL)
    }

    private fun rememberGroups(groups: Set<RimeFuzzy.Group>) {
        val ctx = context ?: return
        val raw = groups.joinToString(",") { it.key }
        PreferenceManager.getDefaultSharedPreferences(ctx)
            .edit()
            .putString(PREF_SAVED_GROUPS, raw)
            .apply()
    }

    private fun loadRememberedGroups(): Set<RimeFuzzy.Group> {
        val ctx = context ?: return emptySet()
        val raw = PreferenceManager.getDefaultSharedPreferences(ctx)
            .getString(PREF_SAVED_GROUPS, null)
            .orEmpty()
        if (raw.isBlank()) return emptySet()
        return raw.split(',').mapNotNull { RimeFuzzy.Group.fromKey(it.trim()) }.toCollection(LinkedHashSet())
    }

    private fun toast(text: String) {
        context?.let { Toast.makeText(it, text, Toast.LENGTH_LONG).show() }
    }

    /** 离开页面时统一部署一次，连续开关多组模糊音不会反复编译 */
    override fun onStop() {
        super.onStop()
        // 旋转屏幕会重建本页，改过还没部署这件事由 onSaveInstanceState 带过去
        if (!dirty || requireActivity().isChangingConfigurations) return
        dirty = false
        toast("正在应用模糊音设置…")
        FcitxApplication.getInstance().coroutineScope.launch {
            withContext(Dispatchers.IO) { IfboardSync.rimeDeploy() }
        }
    }

    companion object {
        private const val PREF_SAVED_GROUPS = "ifb_fuzzy_saved_groups"
    }
}
