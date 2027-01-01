/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「长按字母」设置页 —— 按住字母弹出的小窗里放什么
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.input.keyboard.AlphabetKey
import org.fcitx.fcitx5.android.input.keyboard.LetterLongPress
import org.fcitx.fcitx5.android.input.keyboard.TextKeyboard
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm

class LongPressFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val letterPrefs = LinkedHashMap<Char, Preference>()
    private var clearPref: Preference? = null
    private val watched = AppPrefs.getInstance().keyboard.run { listOf(longPressPopup, longPressSymbols) }

    @androidx.annotation.Keep
    private val showListener = ManagedPreference.OnChangeListener<Boolean> { _, _ -> view?.post { render() } }

    /** 键上自带的符号 */
    private val symbols: Map<Char, String> by lazy {
        TextKeyboard.Layout.flatten().filterIsInstance<AlphabetKey>()
            .associate { it.character[0].lowercaseChar() to it.punctuation }
    }

    override val canTryKeyboard get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        watched.forEach { it.registerOnChangeListener(showListener) }
    }

    override fun onDestroy() {
        watched.forEach { it.unregisterOnChangeListener(showListener) }
        super.onDestroy()
    }

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        screen.addSection("小窗") { addManaged(kb, "ifb_long_press_popup") }
        screen.addSection("弹窗内容") {
            addManaged(kb, "ifb_long_press_case", "ifb_long_press_digits", "ifb_long_press_symbols", "ifb_long_press_tones")
            clearPref = addKeyedPreference(
                key = "ifb_long_press_clear", title = "全部恢复默认", summary = "清除各键的自定义内容"
            ) { confirmClear() }
        }
        letterPrefs.clear()
        for (row in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")) screen.addSection("每个键的符号 · ${row.uppercase()}") {
            for (c in row) letterPrefs[c] = addKeyedPreference(key = "ifb_long_press_$c", title = c.uppercase()) { choose(c) }
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        // 可能刚去改了上滑下滑
        render()
    }

    private fun render() {
        letterPrefs.forEach { (c, pref) ->
            val own = LetterLongPress.customOf(c)
            pref.isEnabled = LetterLongPress.enabled
            pref.summary = if (own == null) "默认：${defaultOf(c)}"
            else describe(own) + LetterLongPress.englishOf(c)?.let { "，打英文时：" + describe(it) }.orEmpty()
        }
        clearPref?.isVisible = LetterLongPress.custom().isNotEmpty()
    }

    private fun describe(items: List<String>) = if (items.isEmpty()) "不带符号" else items.joinToString("  ")

    /** 没填过时会带上的，和上滑下滑滑出来的一样 */
    private fun defaultOf(c: Char) = describe(LetterLongPress.marksOf(c, symbols[c].orEmpty(), custom = null).map {
        it.text.lineSequence().first()
    })

    private fun choose(c: Char) {
        val own = LetterLongPress.customOf(c)
        val items = arrayOf("默认，和滑出来的一样：${defaultOf(c)}", "自定义…", "不带符号")
        AlertDialog.Builder(requireContext())
            .setTitle("长按 ${c.uppercase()} 时的符号")
            .setSingleChoiceItems(items, if (own == null) 0 else if (own.isEmpty()) 2 else 1) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> set(c, null)
                    1 -> edit(c, own?.takeIf { it.isNotEmpty() })
                    else -> set(c, emptyList())
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun edit(c: Char, own: List<String>?) {
        val ctx = requireContext()
        val editor = EditText(ctx).apply {
            // 不用联想和自动大写，填什么就是什么
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            maxLines = 4
            hint = "例如 @ # 谢谢"
            setText((own ?: LetterLongPress.marksOf(c, symbols[c].orEmpty(), custom = null).map { it.text }).joinToString(" "))
            setSelection(text.length)
        }
        val english = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            maxLines = 4
            hint = "英文模式输出（可选）"
            setText(LetterLongPress.englishOf(c).orEmpty().joinToString(" "))
        }
        val box = FrameLayout(ctx).apply {
            val pad = WarmPaperUi.dp(ctx, 20f)
            setPadding(pad, WarmPaperUi.dp(ctx, 8f), pad, 0)
            minimumWidth = WarmPaperUi.dp(ctx, 320f)
            addView(android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(editor, android.widget.LinearLayout.LayoutParams(-1, -2))
                addView(english, android.widget.LinearLayout.LayoutParams(-1, -2))
            })
        }
        AlertDialog.Builder(ctx)
            .setTitle("长按 ${c.uppercase()} 时的符号")
            .setMessage("符号或短语以空格分隔，最多 ${LetterLongPress.MAX_COUNT} 个，按原文输入。")
            .setView(box)
            .setPositiveButton("保存") { _, _ -> 
                set(c, LetterLongPress.split(editor.text.toString()), LetterLongPress.split(english.text.toString()))
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
        editor.requestFocus()
    }

    private fun confirmClear() {
        AlertDialog.Builder(requireContext())
            .setTitle("全部恢复默认？")
            .setMessage("将清除各键的自定义内容，恢复为滑动输入的符号。")
            .setPositiveButton("恢复默认") { _, _ ->
                LetterLongPress.clearCustom()
                render()
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    private fun set(c: Char, items: List<String>?, english: List<String>? = null) {
        LetterLongPress.setCustom(c, items, english)
        render()
    }
}
