/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「按键上滑 / 下滑」设置页 —— 往哪边滑、滑多远，以及给每个键指定滑动时做什么。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ifboard.Features
import org.fcitx.fcitx5.android.input.keyboard.AlphabetKey
import org.fcitx.fcitx5.android.input.keyboard.KeySwipeActions
import org.fcitx.fcitx5.android.input.keyboard.KeySwipeBinding
import org.fcitx.fcitx5.android.input.keyboard.KeySwipeCommand
import org.fcitx.fcitx5.android.input.keyboard.SwipeKey
import org.fcitx.fcitx5.android.input.keyboard.SwipeSymbolDirection
import org.fcitx.fcitx5.android.input.keyboard.TextKeyboard
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.modified.MySwitchPreference

class KeySwipeFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val letterPrefs = LinkedHashMap<Char, Preference>()
    private val keyPrefs = LinkedHashMap<SwipeKey, Preference>()
    private val sections = ArrayList<Preference>()
    private val rowSections = ArrayList<Pair<String, Preference>>()
    private val directionPref = AppPrefs.getInstance().keyboard.swipeSymbolDirection

    private var restPref: Preference? = null
    private var lastDirection = directionPref.getValue()

    @androidx.annotation.Keep
    private val directionListener =
        org.fcitx.fcitx5.android.data.prefs.ManagedPreference.OnChangeListener<SwipeSymbolDirection> { _, now ->
            moveBindings(lastDirection, now)
            lastDirection = now
            view?.post { render() }
        }

    /** 没设置动作时这个键滑出来的符号 */
    private val symbols: Map<Char, String> by lazy {
        TextKeyboard.Layout.flatten().filterIsInstance<AlphabetKey>()
            .associate { it.character[0].lowercaseChar() to it.punctuation }
    }

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        directionPref.registerOnChangeListener(directionListener)
        // 方向和距离对符号、自定义动作都生效，放最前面
        screen.addSection("怎么滑") {
            addManaged(kb, "swipe_symbol_behavior", "key_swipe_distance")
            // 找「怎么让它显示在按键上」的人会先来这页
            addManaged(ThemeManager.prefs, "punctuation_position")
        }
        screen.addSection("自定义动作") {
            addPreference(MySwitchPreference(context).apply {
                key = "key_swipe_enabled"
                isPersistent = false
                title = "给按键指定动作"
                summary = "每个键可以改成复制、粘贴，或你自己的文字"
                isIconSpaceReserved = false
                isChecked = KeySwipeActions.enabled
                setOnPreferenceChangeListener { _, on ->
                    KeySwipeActions.enabled = on as Boolean
                    render()
                    true
                }
            })
            restPref = MySwitchPreference(context).apply {
                key = "key_swipe_rest_silent"
                isPersistent = false
                title = "没指定动作的字母键不起作用"
                summary = "关着时，没指定的字母键照旧滑出符号"
                isIconSpaceReserved = false
                isChecked = KeySwipeActions.restSilent
                setOnPreferenceChangeListener { _, on ->
                    KeySwipeActions.restSilent = on as Boolean
                    render()
                    true
                }
            }.also { addPreference(it) }
        }
        // 滑行输入也是在字母键上划动，开关和灵敏度放在一起调，免得互相误触
        screen.addSection("和滑行输入一起调") {
            addManaged(kb, "glide_typing", "glide_sensitivity")
        }
        sections.clear()
        sections += screen.addSection("快速设置") {
            addKeyedPreference(
                key = "ifb_swipe_recommended",
                title = "套用推荐配置",
                summary = "A 全选、Z 撤销、X 剪切、C 复制、V 粘贴"
            ) {
                KeySwipeActions.save(KeySwipeActions.all() + KeySwipeActions.Recommended)
                render()
            }
            addKeyedPreference(
                key = "ifb_swipe_clear",
                title = "全部恢复默认",
                summary = "清掉每个键上设过的动作和文字"
            ) {
                AlertDialog.Builder(requireContext())
                    .setTitle("全部恢复默认？")
                    .setMessage("已设置的动作和自定义文字都会清除。")
                    .setPositiveButton("恢复默认") { _, _ ->
                        KeySwipeActions.save(emptyMap(), emptyMap())
                        KeySwipeActions.restSilent = false
                        (restPref as? MySwitchPreference)?.isChecked = false
                        render()
                    }
                    .setNegativeButton("取消", null)
                    .create()
                    .showWarm(destructive = true)
            }
        }
        letterPrefs.clear()
        rowSections.clear()
        for (row in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")) {
            val section = screen.addSection(row.uppercase()) {
                for (c in row) {
                    letterPrefs[c] = addKeyedPreference(key = "ifb_swipe_$c", title = c.uppercase()) { if (both) chooseSide(c) else choose(c) }
                }
            }
            sections += section
            rowSections += row to section
        }
        keyPrefs.clear()
        sections += screen.addSection("其他按键 · 上滑和下滑") {
            for (k in SwipeKey.entries) keyPrefs[k] = addKeyedPreference(key = "ifb_swipe_key_${k.code}", title = k.label) {
                if (k.up) chooseSide(k.code) else choose(k.code)
            }
        }
        render()
    }

    override fun onDestroy() {
        directionPref.unregisterOnChangeListener(directionListener)
        super.onDestroy()
    }

    /** 原来只往上滑，现在两边都能滑：已设的动作跟着留在上滑；改回只往上滑时再放回来 */
    private fun moveBindings(from: SwipeSymbolDirection, to: SwipeSymbolDirection) {
        val both = SwipeSymbolDirection.Both
        // 字母以外的键一直是上下分开设的，不用搬
        val (main, mainKeys) = KeySwipeActions.all().entries.partition { it.key.isLowerCase() }.toList().map { e -> e.associate { it.toPair() } }
        val (up, upKeys) = KeySwipeActions.allUp().entries.partition { it.key.isLowerCase() }.toList().map { e -> e.associate { it.toPair() } }
        if (from == SwipeSymbolDirection.Up && to == both && up.isEmpty()) KeySwipeActions.save(mainKeys, main + upKeys)
        else if (from == both && to == SwipeSymbolDirection.Up && main.isEmpty()) KeySwipeActions.save(up + mainKeys, upKeys)
    }

    private val both get() = directionPref.getValue() == SwipeSymbolDirection.Both

    private fun nameOf(c: Char) = SwipeKey.ofCode(c)?.label ?: "${c.uppercase()} 键"

    private fun labelOf(c: Char, binding: KeySwipeBinding?, up: Boolean = false) =
        binding?.label ?: SwipeKey.ofCode(c)?.let { (if (up) it.upNote else null) ?: "无动作" } ?: if (KeySwipeActions.restSilent) "无动作" else "输入 ${symbols[c].orEmpty()}"

    private fun render() {
        val all = KeySwipeActions.all()
        val allUp = KeySwipeActions.allUp()
        val dir = when (directionPref.getValue()) {
            SwipeSymbolDirection.Up -> "按住向上滑"
            SwipeSymbolDirection.Down -> "按住向下滑"
            SwipeSymbolDirection.Both -> "上滑和下滑"
            SwipeSymbolDirection.Disabled -> "滑动已关（在上面选方向）"
        }
        keyPrefs.forEach { (k, pref) ->
            val down = "下滑：${labelOf(k.code, all[k.code])}"
            pref.summary = if (k.up) "上滑：${labelOf(k.code, allUp[k.code], true)}\n$down" else down
            pref.isVisible = k != SwipeKey.Numbers || AppPrefs.getInstance().keyboard.splitSymbolKey.getValue()
        }
        rowSections.forEach { (row, section) -> section.title = "$dir · ${row.uppercase()}" }
        sections.forEach { it.isVisible = KeySwipeActions.enabled }
        restPref?.isVisible = KeySwipeActions.enabled
        letterPrefs.forEach { (c, pref) ->
            pref.summary = if (both) "上滑：${labelOf(c, allUp[c])}\n下滑：${labelOf(c, all[c])}"
            else all[c]?.label ?: "默认：${labelOf(c, null)}"
        }
    }

    private fun chooseSide(c: Char) {
        AlertDialog.Builder(requireContext())
            .setTitle(nameOf(c))
            .setItems(
                arrayOf(
                    "上滑：${labelOf(c, KeySwipeActions.allUp()[c], true)}",
                    "下滑：${labelOf(c, KeySwipeActions.all()[c])}"
                )
            ) { _, which -> choose(c, up = which == 0) }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun choose(c: Char, up: Boolean = false) {
        val how = if (SwipeKey.ofCode(c) == null && !both) "滑动" else if (up) "上滑" else "下滑"
        val commands = KeySwipeCommand.entries.filter {
            it != KeySwipeCommand.Clipboard || Features.clipboardAvailable
        }
        val current = (if (up) KeySwipeActions.allUp() else KeySwipeActions.all())[c]
        val items = listOf("默认：${labelOf(c, null, up)}", "输入自定义文字或符号…") + commands.map { it.label }
        val checked = when (current) {
            null -> 0
            is KeySwipeBinding.Text -> 1
            is KeySwipeBinding.Command -> 2 + commands.indexOf(current.command)
        }
        AlertDialog.Builder(requireContext())
            .setTitle("${nameOf(c)}${how}时")
            .setSingleChoiceItems(items.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> set(c, null, up)
                    1 -> editText(c, (current as? KeySwipeBinding.Text)?.text.orEmpty(), up)
                    else -> set(c, KeySwipeBinding.Command(commands[which - 2]), up)
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
            // 系统会滚到选中的那项，把最上面的「默认」藏起来，看着像没法还原
            .let { d -> if (checked < 10) d.listView?.post { d.listView?.setSelection(0) } }
    }

    private fun editText(c: Char, text: String, up: Boolean) {
        val how = if (SwipeKey.ofCode(c) == null && !both) "滑动" else if (up) "上滑" else "下滑"
        val ctx = requireContext()
        val editor = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            hint = "例如 ¥、→、常用的一句话、表情或网址"
            maxLines = 4
            setText(text)
            setSelection(text.length)
        }
        val box = FrameLayout(ctx).apply {
            val pad = WarmPaperUi.dp(ctx, 20f)
            setPadding(pad, WarmPaperUi.dp(ctx, 8f), pad, 0)
            addView(editor)
        }
        AlertDialog.Builder(ctx)
            .setTitle("${nameOf(c)}${how}时输入")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val value = editor.text.toString()
                set(c, if (value.isEmpty()) null else KeySwipeBinding.Text(value), up)
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
        editor.requestFocus()
    }

    private fun set(c: Char, binding: KeySwipeBinding?, up: Boolean) {
        KeySwipeActions.set(c, binding, up)
        render()
    }
}
