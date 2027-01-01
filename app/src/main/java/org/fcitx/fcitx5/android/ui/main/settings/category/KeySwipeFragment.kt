/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「按键上下滑动」设置页 —— 往哪边滑、滑多远，以及给每个键指定滑动时做什么。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
import org.fcitx.fcitx5.android.input.keyboard.KeySwipeRows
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

    override val canTryKeyboard get() = true

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        directionPref.registerOnChangeListener(directionListener)
        // 方向和距离对符号、自定义动作都生效，放最前面
        screen.addSection("滑动方向") {
            addManaged(kb, "swipe_symbol_behavior", "key_swipe_distance")
            // 找「怎么让它显示在按键上」的人会先来这页
            addManaged(ThemeManager.prefs, "punctuation_position", "ifb_hint_only_custom")
        }
        screen.addSection("自定义动作") {
            addPreference(MySwitchPreference(context).apply {
                key = "key_swipe_enabled"
                isPersistent = false
                title = "给按键指定动作"
                summary = "自定义各键的操作或输入文本"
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
                summary = "关闭后，未指定动作的字母键仍可滑动输入符号"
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
                key = "ifb_swipe_letter_up",
                title = "上滑出字母，下滑出符号",
                summary = "上滑直接打出键上的字母，不进拼音；按过大写键就出大写"
            ) {
                confirmApply(title = "上滑出字母，下滑出符号") {
                    applyLetters(SwipeSymbolDirection.Both, emptyMap(), KeySwipeActions.LetterUp)
                }
            }
            addKeyedPreference(
                key = "ifb_swipe_sogou",
                title = "搜狗习惯",
                summary = "往上滑，符号按搜狗 26 键的位置排：~ ! @ # % “ ” * ?，( ) - _ : ; /"
            ) {
                confirmApply(title = "搜狗习惯") { applyLetters(SwipeSymbolDirection.Up, KeySwipeActions.Sogou, emptyMap()) }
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
                addKeyedPreference(
                    key = "ifb_swipe_row_${row[0]}", title = "整排填写", summary = "一次填完这 ${row.length} 个键"
                ) { editRow(row) }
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
            SwipeSymbolDirection.Up -> "上滑"
            SwipeSymbolDirection.Down -> "下滑"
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
            when (it) {
                KeySwipeCommand.Clipboard -> Features.clipboardAvailable
                KeySwipeCommand.Letter -> SwipeKey.ofCode(c) == null
                else -> true
            }
        }
        val current = (if (up) KeySwipeActions.allUp() else KeySwipeActions.all())[c]
        val items = listOf("默认：${labelOf(c, null, up)}", "输入自定义文字或符号…") + commands.map { it.label }
        val checked = when (current) {
            null -> 0
            is KeySwipeBinding.Text, is KeySwipeBinding.Symbol -> 1
            is KeySwipeBinding.Command -> 2 + commands.indexOf(current.command)
        }
        AlertDialog.Builder(requireContext())
            .setTitle("${nameOf(c)}${how}时")
            .setSingleChoiceItems(items.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> set(c, null, up)
                    1 -> editText(
                        c, (current as? KeySwipeBinding.Text)?.text ?: (current as? KeySwipeBinding.Symbol)?.text.orEmpty(),
                        (current as? KeySwipeBinding.Text)?.en.orEmpty(), up
                    )
                    else -> set(c, KeySwipeBinding.Command(commands[which - 2]), up)
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
            // 系统会滚到选中的那项，把最上面的「默认」藏起来，看着像没法还原
            .let { d -> if (checked < 10) d.listView?.post { d.listView?.setSelection(0) } }
    }

    private fun editText(c: Char, text: String, en: String, up: Boolean) {
        val how = if (SwipeKey.ofCode(c) == null && !both) "滑动" else if (up) "上滑" else "下滑"
        val ctx = requireContext()
        val editor = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            hint = "例如 ¥、→、常用的一句话、表情或网址"
            maxLines = 4
            setText(text)
            setSelection(text.length)
        }
        val english = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            hint = "英文模式输出（可选）"
            maxLines = 4
            setText(en)
        }
        val box = FrameLayout(ctx).apply {
            val pad = WarmPaperUi.dp(ctx, 20f)
            setPadding(pad, WarmPaperUi.dp(ctx, 8f), pad, 0)
            addView(android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(editor, android.widget.LinearLayout.LayoutParams(-1, -2))
                addView(english, android.widget.LinearLayout.LayoutParams(-1, -2))
            })
        }
        AlertDialog.Builder(ctx)
            .setTitle("${nameOf(c)}${how}时输入")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val value = editor.text.toString()
                val other = english.text.toString().takeIf { it.isNotEmpty() && it != value }
                set(c, if (value.isEmpty()) null else KeySwipeBinding.Text(value, other), up)
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
        editor.requestFocus()
    }

    /** 26 个键一起改，设过的先问一声 */
    private fun confirmApply(title: String, apply: () -> Unit) {
        val touched = ('a'..'z').count { KeySwipeActions.all()[it] != null || KeySwipeActions.allUp()[it] != null }
        if (touched == 0 && !KeySwipeActions.restSilent) return apply()
        AlertDialog.Builder(requireContext())
            .setTitle("套用「$title」？")
            .setMessage(
                if (touched > 0) "将覆盖 $touched 个字母键的自定义动作，其他按键不变。"
                else "将关闭「没指定动作的字母键不起作用」，以便滑动输入符号。"
            )
            .setPositiveButton("套用") { _, _ -> apply() }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun applyLetters(direction: SwipeSymbolDirection, main: Map<Char, KeySwipeBinding>, up: Map<Char, KeySwipeBinding>) {
        fun rest(map: Map<Char, KeySwipeBinding>) = map.filterKeys { !it.isLowerCase() }
        // 先换方向：换方向时会把原来的动作搬到上滑或下滑，后存的才算数
        directionPref.setValue(direction)
        KeySwipeActions.restSilent = false
        (restPref as? MySwitchPreference)?.isChecked = false
        KeySwipeActions.save(rest(KeySwipeActions.all()) + main, rest(KeySwipeActions.allUp()) + up)
        findPreference<androidx.preference.ListPreference>(directionPref.key)?.value = direction.name
        lastDirection = direction
        render()
    }

    private fun editRow(row: String) {
        val ctx = requireContext()
        val silent = KeySwipeActions.restSilent
        val sides = if (both) listOf(true, false) else listOf(false)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = WarmPaperUi.dp(ctx, 20f)
            setPadding(pad, WarmPaperUi.dp(ctx, 8f), pad, 0)
        }
        fun bindings(up: Boolean) = if (up) KeySwipeActions.allUp() else KeySwipeActions.all()
        val fields = sides.map { up ->
            if (both) box.addView(TextView(ctx).apply {
                text = if (up) "上滑" else "下滑"
                setTextColor(WarmPaperUi.palette(ctx).textSecondary)
                setPadding(WarmPaperUi.dp(ctx, 4f), WarmPaperUi.dp(ctx, 12f), 0, 0)
            })
            EditText(ctx).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                maxLines = 4
                setText(KeySwipeRows.format(row, bindings(up), symbols, silent))
                box.addView(this)
            }
        }
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(row.uppercase().toList().joinToString(" "))
            .setMessage("从左到右，一个键一个，用空格隔开。{复制} 这样的是动作，不改就留着。")
            .setView(ScrollView(ctx).apply { addView(box) })
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.showWarm()
        // 填错了要留在这里改，不能一点就关
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val results = sides.zip(fields).map { (up, field) ->
                when (val r = KeySwipeRows.parse(field.text.toString(), row, bindings(up), symbols, silent)) {
                    is KeySwipeRows.Result.Ok -> up to r.bindings
                    is KeySwipeRows.Result.WrongCount -> {
                        field.error = "要 ${r.want} 个，现在是 ${r.got} 个"
                        return@setOnClickListener
                    }
                    is KeySwipeRows.Result.Unknown -> {
                        field.error = "没有 ${r.name} 这个动作"
                        return@setOnClickListener
                    }
                }
            }.toMap()
            KeySwipeActions.save(results.getValue(false), results[true] ?: KeySwipeActions.allUp())
            render()
            dialog.dismiss()
        }
    }

    private fun set(c: Char, binding: KeySwipeBinding?, up: Boolean) {
        KeySwipeActions.set(c, binding, up)
        render()
    }
}
