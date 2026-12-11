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

    /** 原来写死的菜单栏：翻译、撤销、剪贴板、表情、设置 */
    val DEFAULT_TOOLBAR: List<String> = listOf(
        Type.Translate, Type.Undo, Type.Clipboard, Type.Emoji, Type.Settings
    ).map { key(it) }

    /** 磁贴的默认顺序（没有保存过排序时使用） */
    val DEFAULT_TILES: List<String> = listOf(
        Type.SyncDict, Type.OneHanded, Type.TextEditing, Type.FloatingKeyboard,
        Type.ClipSync, Type.Transfer, Type.AutoSpace, Type.ThemeList,
        Type.InputMethod, Type.Keyboard, Type.ReloadConfig, Type.PasswordManager
    ).map { key(it) }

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
        prefs.getString(key, null)?.split(',')?.filter { it.isNotBlank() }

    /** 已保存的菜单栏（没保存过就是默认的 5 个） */
    fun toolbarKeys(): List<String> = (readList(KEY_TOOLBAR) ?: DEFAULT_TOOLBAR).take(MAX_TOOLBAR)

    fun hiddenKeys(): Set<String> = readList(KEY_HIDDEN)?.toSet() ?: emptySet()

    /**
     * 按保存的布局把当前可用的功能分到三处。
     * @param available 当前所有可用功能的 key，按「默认顺序」排列（Ifboard 功能在前，Rime 动作在后）
     */
    fun resolve(available: List<String>): Layout {
        val availableSet = available.toSet()
        val toolbar = toolbarKeys().filter { it in availableSet }.distinct()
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

    fun save(layout: Layout) {
        // 隐藏区里的项也记进排序，恢复显示时回到原位
        val order = layout.tiles + layout.hidden
        prefs.edit()
            .putString(KEY_TOOLBAR, layout.toolbar.take(MAX_TOOLBAR).joinToString(","))
            .putString(KEY_TILES, order.joinToString(","))
            .putString(KEY_HIDDEN, layout.hidden.joinToString(","))
            .apply()
        listeners.toList().forEach { it() }
    }

    /** 只保存磁贴的新顺序（在磁贴面板里直接拖动时） */
    fun saveTileOrder(tiles: List<String>) {
        val hidden = hiddenKeys()
        val oldOrder = readList(KEY_TILES) ?: emptyList()
        val order = tiles + oldOrder.filter { it in hidden && it !in tiles }
        prefs.edit().putString(KEY_TILES, order.joinToString(",")).apply()
    }

    fun reset() {
        prefs.edit().remove(KEY_TOOLBAR).remove(KEY_TILES).remove(KEY_HIDDEN).apply()
        listeners.toList().forEach { it() }
    }
}
