/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「滑行与手势」分类页 —— 滑行输入、空格键和字母键上的滑动
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.widget.Toast
import androidx.annotation.Keep
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.input.keyboard.GlideLearner
import org.fcitx.fcitx5.android.input.keyboard.GlideTyping
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryGesturesFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryGestures>()

    override val canTryKeyboard get() = true

    override fun highlightTargetKey(): String? = args.highlightKey

    private var clearGlidePref: Preference? = null

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        screen.addSection("滑行输入") {
            addManaged(kb, "glide_typing", "glide_sensitivity", "glide_typing_trail", "ifb_glide_delete_word")
            addPreference(SwitchPreferenceCompat(screen.context).apply {
                key = GlideLearner.PREF
                title = "学习滑行输入纠正结果"
                summary = "优先显示手动纠正后的词"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                setDefaultValue(true)
            })
            clearGlidePref = addKeyedPreference(key = "ifb_glide_learn_clear", title = "清空滑行学习记录") { confirmClearGlide() }
        }
        screen.addSection("候选词") {
            addManaged(kb, "ifb_candidate_bar_scroll", "ifb_candidate_pull", "ifb_candidate_slide")
        }
        screen.addSection("空格键") {
            addManaged(kb, "space_long_press_behavior", "ifb_voice_hold_keep", "space_swipe_move_cursor")
        }
        screen.addSection("按键滑动") {
            // 「往哪边滑」和「每个键滑出什么」在同一页里调
            addKeyedPreference(
                key = "ifb_keys_swipe_actions",
                title = "按键上下滑动",
                summary = "自定义滑动动作、符号和文字"
            ) {
                navigateWithAnim(SettingsRoute.KeySwipe)
            }
        }
    }

    private val glideTyping = AppPrefs.getInstance().keyboard.glideTyping

    @Keep
    private val onGlideTypingChange = ManagedPreference.OnChangeListener<Boolean> { _, _ -> refreshGlide() }

    override fun onStart() {
        super.onStart()
        glideTyping.registerOnChangeListener(onGlideTypingChange)
    }

    override fun onStop() {
        glideTyping.unregisterOnChangeListener(onGlideTypingChange)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshGlide()
    }

    private fun refreshGlide() {
        // 没开滑行输入时，这两项没有意义
        val on = AppPrefs.getInstance().keyboard.glideEver
        findPreference<Preference>(GlideLearner.PREF)?.isEnabled = on
        clearGlidePref?.isEnabled = on
        val app = context?.applicationContext ?: return
        lifecycleScope.launch {
            val n = withContext(Dispatchers.IO) { GlideTyping.learnedCount(app) }
            clearGlidePref?.summary = if (n == 0) "暂无学习记录" else "已学到 $n 个词"
        }
    }

    private fun confirmClearGlide() {
        val ctx = requireContext()
        AlertDialog.Builder(ctx)
            .setTitle("清空滑行学习记录？")
            .setMessage("只清空滑行时记住的词，点按打字学到的词不受影响。")
            .setPositiveButton("清空") { _, _ ->
                GlideTyping.clearLearned(ctx.applicationContext)
                refreshGlide()
                Toast.makeText(ctx, "已清空", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }
}
