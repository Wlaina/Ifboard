/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.status

import android.content.Context
import android.content.SharedPreferences
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Android.Type

/**
 * 菜单栏与磁贴面板的布局（和 Gboard 一样可编辑）：
 * - 菜单栏：最多 [MAX_TOOLBAR] 个功能，按顺序排在顶栏中间；
 * - 磁贴：其余功能，按顺序排在展开的磁贴面板里；
 * - 隐藏：两边都不显示。
 *
 * 功能用 [StatusAreaEntry.orderKey] 标识（Ifboard 自带功能是 `a:<Type>`，Rime / Fcitx 的状态动作是 `f:<名字>`）。
 * 新增的功能（升级后出现的、或 Rime 新给出的动作）默认进磁贴末尾，不会悄悄塞进菜单栏。
 */
object QuickActionLayout {

    const val MAX_TOOLBAR = 6

    private const val PREFS = "ifboard_status_area"
    private const val KEY_TOOLBAR = "toolbar"
    private const val KEY_TILES = "order" // 沿用旧版磁贴排序的键，升级后排序不丢
    private const val KEY_HIDDEN = "hidden"
    private const val KEY_PASSWORD_HIDDEN_ONCE = "password_hidden_once"

    /** 原来写死的菜单栏：翻译、撤销、剪贴板、表情、设置 */
    val DEFAULT_TOOLBAR: List<String> = listOf(
        Type.Translate, Type.Undo, Type.Clipboard, Type.Emoji, Type.Settings
    ).map { key(it) }

    /** 磁贴的默认顺序（没有保存过排序时使用） */
    val DEFAULT_TILES: List<String> = listOf(
        Type.SyncDict, Type.OneHanded, Type.TextEditing, Type.SwitchInputMethod, Type.FloatingKeyboard,
        Type.ClipSync, Type.Transfer, Type.AutoSpace, Type.ThemeList, Type.AppColor,
        Type.Resize, Type.Private, Type.Voice, Type.Handwriting, Type.Phrases, Type.HideKeyboard, Type.InputMethod, Type.Keyboard, Type.ReloadConfig, Type.PasswordManager
    ).map { key(it) }

    /** 默认不显示、可在编辑页里拖出来的功能 */
    val DEFAULT_HIDDEN: Set<String> = setOf(key(Type.PasswordManager))

    fun key(type: Type) = "a:" + type.name

    data class Layout(
        val toolbar: List<String>,
        val tiles: List<String>,
        val hidden: List<String>
    )

    private val prefs: SharedPreferences by lazy {
        FcitxApplication.getInstance().directBootAwareContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** 弱引用：键盘视图重建（换主题等）后旧的监听者自动释放，调用方需自己持有监听函数 */
    private val listeners: MutableSet<() -> Unit> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap())

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun readList(key: String): List<String>? =
        prefs.getString(key, null)?.split(',')?.filter { it.isNotBlank() }?.map(::stableKey)?.distinct()

    /** 1.6.1 以前 Rime 开关的标识带着方案名，读的时候去掉 */
    internal fun stableKey(key: String) = if (key.startsWith("f:")) "f:" + RimeSwitch.stableName(key.drop(2)) else key

    // ---------------------------------------------------------------- 见过的状态开关
    //
    // Rime 的开关只有正在用中文方案时才拿得到。记下来，在设置里、在英文键盘里编辑时也看得到它们

    /** @param icon 引擎给的图标名 */
    data class Known(val key: String, val label: String, val glyph: String, val icon: String)

    private const val KEY_KNOWN = "known_actions"

    fun known(): List<Known> = prefs.getString(KEY_KNOWN, null).orEmpty().lines().mapNotNull { line ->
        line.split('\t').takeIf { it.size == 4 }?.let { (key, label, glyph, icon) -> Known(key, label, glyph, icon) }
    }

    private var lastSeen: List<Known> = emptyList()

    /** [now] 是当前输入法给出的全部开关；同一类的旧记录换成新的 */
    fun remember(now: List<Known>) {
        if (now.isEmpty() || now == lastSeen) return
        lastSeen = now
        val old = known()
        val new = mergeKnown(old, now)
        if (new != old) prefs.edit().putString(KEY_KNOWN, new.joinToString("\n") {
            listOf(it.key, it.label, it.glyph, it.icon).joinToString("\t") { f -> f.replace('\t', ' ').replace('\n', ' ') }
        }).apply()
    }

    internal fun mergeKnown(old: List<Known>, now: List<Known>): List<Known> {
        fun rime(k: Known) = k.key.startsWith("f:rime-")
        val groups = now.map(::rime).toSet()
        return now + old.filter { rime(it) !in groups }
    }

    /** 已保存的菜单栏（没保存过就是默认的 5 个） */
    fun toolbarKeys(): List<String> = readList(KEY_TOOLBAR) ?: DEFAULT_TOOLBAR

    fun hiddenKeys(): Set<String> {
        val saved = readList(KEY_HIDDEN)?.toSet() ?: return DEFAULT_HIDDEN
        // 1.6 起「打开密码管理器」默认隐藏：以前保存过布局的也隐藏一次，之后听用户的
        if (prefs.getBoolean(KEY_PASSWORD_HIDDEN_ONCE, false)) return saved
        return saved + DEFAULT_HIDDEN
    }

    /**
     * 按保存的布局把当前可用的功能分到三处。
     * @param available 当前所有可用功能的 key，按「默认顺序」排列（Ifboard 功能在前，Rime 动作在后）
     */
    fun resolve(available: List<String>): Layout {
        val availableSet = available.toSet()
        val toolbar = toolbarKeys().filter { it in availableSet }.distinct().take(MAX_TOOLBAR)
        val hidden = hiddenKeys()
        val used = toolbar.toSet()
        val tileOrder = readList(KEY_TILES)
        val defaultRank = DEFAULT_TILES.withIndex().associate { it.value to it.index }
        val rank = tileOrder?.withIndex()?.associate { it.value to it.index } ?: emptyMap()
        val rest = available.withIndex()
            .filter { it.value !in used }
            .sortedWith(
                compareBy(
                    // 保存过的排序优先；没保存过的按默认顺序；都没有的（新功能、Rime 动作）排最后，保持原相对位置
                    { rank[it.value] ?: Int.MAX_VALUE },
                    { defaultRank[it.value] ?: Int.MAX_VALUE },
                    { it.index }
                )
            )
            .map { it.value }
        return Layout(
            toolbar = toolbar,
            tiles = rest.filter { it !in hidden },
            hidden = rest.filter { it in hidden }
        )
    }

    /** 现在用不了的功能（比如剪贴板暂时关着）留在 [old] 里原来的位置，重新打开后还在那里 */
    internal fun keepMissing(new: List<String>, old: List<String>, available: Set<String>): List<String> {
        val out = new.toMutableList()
        old.forEachIndexed { i, k ->
            if (k in available || k in out) return@forEachIndexed
            val before = (i - 1 downTo 0).firstOrNull { old[it] in out }
            out.add(if (before == null) 0 else out.indexOf(old[before]) + 1, k)
        }
        return out
    }

    /** [available] 是编辑时看得到的所有功能 */
    fun save(layout: Layout, available: Set<String>) {
        // 隐藏区里的项也记进排序，恢复显示时回到原位
        val order = keepMissing(layout.tiles + layout.hidden, readList(KEY_TILES) ?: DEFAULT_TILES, available)
        val toolbar = keepMissing(layout.toolbar.take(MAX_TOOLBAR), toolbarKeys(), available)
        val hidden = keepMissing(layout.hidden, hiddenKeys().toList(), available)
        prefs.edit()
            .putString(KEY_TOOLBAR, toolbar.joinToString(","))
            .putString(KEY_TILES, order.joinToString(","))
            .putString(KEY_HIDDEN, hidden.joinToString(","))
            .putBoolean(KEY_PASSWORD_HIDDEN_ONCE, true)
            .apply()
        listeners.toList().forEach { it() }
    }

    /** 菜单栏上现在放着什么，引导里拿来说一句 */
    fun toolbarNames(ctx: Context): List<String> {
        val all = QuickActionCatalog.editorItems(ctx)
        return resolve(all.keys.toList()).toolbar.mapNotNull { all[it]?.label }
    }

    /** 只保存磁贴的新顺序（在磁贴面板里直接拖动时） */
    fun saveTileOrder(tiles: List<String>) {
        // 没显示出来的（隐藏的、暂时用不了的）留在原位
        val order = keepMissing(tiles, readList(KEY_TILES) ?: emptyList(), tiles.toSet())
        prefs.edit().putString(KEY_TILES, order.joinToString(",")).apply()
    }

    fun reset() {
        prefs.edit().remove(KEY_TOOLBAR).remove(KEY_TILES).remove(KEY_HIDDEN).apply()
        listeners.toList().forEach { it() }
    }
}
