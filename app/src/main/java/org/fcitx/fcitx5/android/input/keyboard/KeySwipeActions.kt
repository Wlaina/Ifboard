/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 按键上滑 / 下滑的自定义动作。没有设置的字母键照旧输入符号。
 * 保存为一段文本：每行「字母=动作」；上下都能滑时，上滑单独记成「字母^=动作」（旧版本不认识就跳过）。
 * 字母以外的键用大写代号，见 [SwipeKey]，上滑和下滑总是分开记。
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.data.prefs.AppPrefs

/** [short] 显示在按键气泡里，[label] 显示在设置页 */
enum class KeySwipeCommand(val id: String, val short: String, val label: String) {
    SelectAll("select_all", "全选", "全选"),
    Copy("copy", "复制", "复制"),
    Cut("cut", "剪切", "剪切"),
    Paste("paste", "粘贴", "粘贴"),
    Undo("undo", "撤销", "撤销"),
    Redo("redo", "重做", "重做"),
    LineStart("line_start", "行首", "光标移到行首"),
    LineEnd("line_end", "行尾", "光标移到行尾"),
    DeleteAll("delete_all", "清空", "清空输入框"),
    Clipboard("clipboard", "剪贴", "打开剪贴板"),
    Emoji("emoji", "表情", "打开表情"),
    TextEditing("text_editing", "编辑", "打开文本编辑"),
    Handwriting("handwriting", "手写", "打开手写"),
    Voice("voice", "语音", "开始语音输入"),
    Translate("translate", "翻译", "打开翻译"),
    OneHanded("one_handed", "单手", "开关单手模式"),
    Floating("floating", "悬浮", "开关悬浮键盘"),
    SwitchInputMethod("switch_im", "切换", "切换输入法面板"),
    HideKeyboard("hide", "收起", "收起键盘"),
    Settings("settings", "设置", "打开 Ifboard 设置"),
    /** 这个方向不起作用：不出符号，手指划过去归滑行输入 */
    None("none", "", "无动作");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

sealed class KeySwipeBinding {
    data class Command(val command: KeySwipeCommand) : KeySwipeBinding()
    data class Text(val text: String) : KeySwipeBinding()

    val short: String
        get() = when (this) {
            is Command -> command.short
            is Text -> text.lineSequence().first().let { if (it.length <= 4) it else it.take(3) + "…" }
        }

    val label: String
        get() = when (this) {
            is Command -> command.label
            is Text -> "输入文字：" + text.replace('\n', ' ')
        }
}

object KeySwipeActions {
    private const val TEXT_PREFIX = "text:"

    /** 一键套用的推荐配置：和电脑上的 Ctrl+A/Z/X/C/V 位置一致 */
    val Recommended: Map<Char, KeySwipeBinding> = linkedMapOf(
        'a' to KeySwipeBinding.Command(KeySwipeCommand.SelectAll),
        'z' to KeySwipeBinding.Command(KeySwipeCommand.Undo),
        'x' to KeySwipeBinding.Command(KeySwipeCommand.Cut),
        'c' to KeySwipeBinding.Command(KeySwipeCommand.Copy),
        'v' to KeySwipeBinding.Command(KeySwipeCommand.Paste)
    )

    private val pref by lazy { AppPrefs.getInstance().internal.keySwipeActions }
    private val enabledPref by lazy { AppPrefs.getInstance().internal.keySwipeEnabled }

    var enabled: Boolean
        get() = enabledPref.getValue()
        set(value) = enabledPref.setValue(value)

    /** 指定动作打开后，没指定动作的键什么都不做，而不是照旧输入符号 */
    var restSilent: Boolean
        get() = restPref.getValue()
        set(value) = restPref.setValue(value)

    private val restPref by lazy { AppPrefs.getInstance().internal.keySwipeRestSilent }

    /** 实际要做的动作；null 是照旧输入符号 */
    internal fun resolve(set: KeySwipeBinding?, silent: Boolean): KeySwipeBinding? =
        set ?: if (silent) KeySwipeBinding.Command(KeySwipeCommand.None) else null

    @Volatile
    private var cache: Pair<String, Map<Char, KeySwipeBinding>> = "" to emptyMap()

    /** 已设置的动作，不管总开关 */
    fun all(): Map<Char, KeySwipeBinding> {
        val raw = pref.getValue()
        cache.let { if (it.first == raw) return it.second }
        return parse(raw).also { cache = raw to it }
    }

    @Volatile
    private var upCache: Pair<String, Map<Char, KeySwipeBinding>> = "" to emptyMap()

    /** 「上下都可以」时单独给上滑设的动作 */
    fun allUp(): Map<Char, KeySwipeBinding> {
        val raw = pref.getValue()
        upCache.let { if (it.first == raw) return it.second }
        return parse(raw, up = true).also { upCache = raw to it }
    }

    /**
     * 键盘上实际生效的动作；总开关关着时一律没有，字母键照旧输入符号。
     * 只能往一边滑时只有一份动作，[up] 不起作用
     */
    fun get(letter: Char, up: Boolean, direction: SwipeSymbolDirection): KeySwipeBinding? = when {
        !enabled -> null
        up && direction == SwipeSymbolDirection.Both -> resolve(allUp()[letter], restSilent)
        else -> resolve(all()[letter], restSilent)
    }

    /** 字母以外的键；null 是没设过，照旧 */
    fun get(key: SwipeKey, up: Boolean): KeySwipeBinding? =
        if (!enabled) null else (if (up) allUp() else all())[key.code]

    /** 给这个键设过的文字，长按菜单里也放一份。滑动关着时也算 */
    fun textsOf(letter: Char): List<String> = if (!enabled) emptyList() else
        listOfNotNull(all()[letter], allUp()[letter]).filterIsInstance<KeySwipeBinding.Text>().map { it.text }.distinct()

    fun set(letter: Char, binding: KeySwipeBinding?, up: Boolean = false) {
        val map = LinkedHashMap(if (up) allUp() else all())
        if (binding == null) map.remove(letter) else map[letter] = binding
        if (up) save(all(), map) else save(map)
    }

    fun save(map: Map<Char, KeySwipeBinding>, up: Map<Char, KeySwipeBinding> = allUp()) =
        pref.setValue(serialize(map, up))

    internal fun serialize(map: Map<Char, KeySwipeBinding>, up: Map<Char, KeySwipeBinding> = emptyMap()): String =
        (lines(map, "=") + lines(up, "^=")).joinToString("\n")

    private fun lines(map: Map<Char, KeySwipeBinding>, sep: String) =
        map.entries.sortedBy { it.key }.map { (c, b) ->
            "$c$sep" + when (b) {
                is KeySwipeBinding.Command -> b.command.id
                is KeySwipeBinding.Text -> TEXT_PREFIX + b.text.replace("\\", "\\\\").replace("\n", "\\n")
            }
        }

    internal fun parse(raw: String, up: Boolean = false): Map<Char, KeySwipeBinding> {
        val out = LinkedHashMap<Char, KeySwipeBinding>()
        val sep = if (up) "^=" else "="
        for (line in raw.lineSequence()) {
            // 不认识的动作（例如更新版本写的）直接跳过，这个键回到默认的符号
            if (line.length < sep.length + 2 || !known(line[0]) || !line.startsWith(sep, 1)) continue
            val value = line.substring(1 + sep.length)
            out[line[0]] = if (value.startsWith(TEXT_PREFIX)) {
                val text = unescape(value.substring(TEXT_PREFIX.length))
                if (text.isEmpty()) continue
                KeySwipeBinding.Text(text)
            } else {
                KeySwipeBinding.Command(KeySwipeCommand.of(value) ?: continue)
            }
        }
        return out
    }

    private fun known(c: Char) = c in 'a'..'z' || SwipeKey.ofCode(c) != null

    private fun unescape(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i++]
            if (c == '\\' && i < s.length) {
                val n = s[i++]
                append(if (n == 'n') '\n' else n)
            } else append(c)
        }
    }
}
