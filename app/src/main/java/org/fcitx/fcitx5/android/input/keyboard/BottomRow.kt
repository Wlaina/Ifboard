/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 底排怎么摆 —— 「?123」拆不拆成「符」和「123」，每个键放哪、多宽。
 * 用户没排过时按几个旧开关来（地球键放右边、数字键放前面），和以前的样子一样。
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum

object BottomRow {

    /** 按下「符」一定去符号页，不管上次停在九宫格数字 */
    const val Symbols = "Symbols"

    /** 「符」和「123」的形状。@param pill 两头全圆；null 是和回车一样，跟着按键形状走 */
    enum class Shape(override val stringRes: Int, val pill: Boolean?) : ManagedPreferenceEnum {
        LikeReturn(R.string.ifb_split_key_shape_return, null),
        Round(R.string.ifb_split_key_shape_round, true),
        Square(R.string.ifb_split_key_shape_square, false),
        LeftRound(R.string.ifb_split_key_shape_left, false),
        OuterBottom(R.string.ifb_split_key_shape_outer, false)
    }

    fun shapeNow() = AppPrefs.getInstance().keyboard.splitKeyShape.getValue()

    data class Options(
        val split: Boolean = false,
        val langRight: Boolean = false,
        val numberFirst: Boolean = false,
        val shape: Shape = Shape.LikeReturn,
        /** 用户自己排的顺序；null 是没排过 */
        val order: List<Slot>? = null,
        val orderT9: List<Slot>? = null
    )

    fun current() = with(AppPrefs.getInstance().keyboard) {
        val split = splitSymbolKey.getValue()

        Options(
            split = split,
            langRight = langKeyRight.getValue() && showLangSwitchKey.getValue(),
            numberFirst = split && numberKeyFirst.getValue(),
            shape = if (split) splitKeyShape.getValue() else Shape.LikeReturn,
            order = parse(AppPrefs.getInstance().internal.bottomRow.getValue(), t9 = false),
            orderT9 = parse(AppPrefs.getInstance().internal.bottomRowT9.getValue(), t9 = true)
        )
    }

    // ---------------------------------------------------------------- 用户自己排的

    /** [code] 写在设置里 */
    enum class Item(val code: String, val label: String) {
        More("more", "?123"),
        Symbols("symbols", "符"),
        Numbers("numbers", "123"),
        Comma("comma", "逗号键"),
        Lang("lang", "地球键"),
        Space("space", "空格键"),
        Period("period", "句号键"),
        Return("return", "回车键")
    }

    /** @param width 占键盘宽度的百分比；空格是 0，占剩下的 */
    data class Slot(val item: Item, val width: Int)

    const val MIN_WIDTH = 6
    const val MAX_WIDTH = 25

    /** 空格最少留这么宽 */
    private const val MIN_SPACE = 20

    /** 九键的底排要和上面的格子对齐：两头是整格，中间是半个数字键 */
    private const val T9_SIDE = 0.15f
    private const val T9_HALF = 0.7f / 6

    /** 存成「more:15,comma:10,lang:10,space,period:10,return:15」；九键只存顺序 */
    fun serialize(order: List<Slot>, t9: Boolean): String =
        order.joinToString(",") { if (t9 || it.item == Item.Space) it.item.code else "${it.item.code}:${it.width}" }

    /** 缺键、重复、太宽的一律不要，退回没排过的样子：键盘上不能少了空格或回车 */
    fun parse(raw: String, t9: Boolean): List<Slot>? {
        if (raw.isBlank()) return null
        val order = raw.split(',').map { part ->
            val bits = part.trim().split(':')
            val item = Item.entries.firstOrNull { it.code == bits[0] } ?: return null
            val width = when {
                t9 || item == Item.Space -> 0
                else -> bits.getOrNull(1)?.toIntOrNull()?.takeIf { it in MIN_WIDTH..MAX_WIDTH } ?: return null
            }
            Slot(item, width)
        }
        val items = order.map { it.item }
        val switches = items.filter { it == Item.More || it == Item.Symbols || it == Item.Numbers }.toSet()
        val rest = listOf(Item.Comma, Item.Lang, Item.Space, Item.Period) + if (t9) emptyList() else listOf(Item.Return)
        return order.takeIf {
            items.toSet().size == items.size && items.containsAll(rest) && items.size == rest.size + switches.size &&
                (switches == setOf(Item.More) || switches == setOf(Item.Symbols, Item.Numbers)) &&
                order.sumOf { it.width } <= 100 - MIN_SPACE
        }
    }

    /** 这个键最宽能调到多少：空格要留得下 */
    fun widthLimit(order: List<Slot>, item: Item): Int =
        minOf(MAX_WIDTH, 100 - MIN_SPACE - order.filter { it.item != item }.sumOf { it.width }).coerceAtLeast(MIN_WIDTH)

    /** 「分成两个键」的开关说了算：排好以后再开关它，只在原来的位置拆开或合上 */
    fun matchSplit(order: List<Slot>, split: Boolean): List<Slot> {
        val at = order.indexOfFirst { if (split) it.item == Item.More else it.item == Item.Symbols || it.item == Item.Numbers }
        if (at < 0) return order
        val gone = setOf(Item.More, Item.Symbols, Item.Numbers)
        val new = if (split) listOf(Slot(Item.Symbols, 12), Slot(Item.Numbers, 11)) else listOf(Slot(Item.More, 15))
        val out = order.take(at) + new + order.drop(at).filter { it.item !in gone }
        // 拆开后多出来的宽度从宽的键上匀，别把空格挤没了
        var over = out.sumOf { it.width } - (100 - MIN_SPACE)
        return out.map { s ->
            val cut = if (s.item in gone) 0 else minOf(over, s.width - MIN_WIDTH).coerceAtLeast(0)
            over -= cut
            s.copy(width = s.width - cut)
        }
    }

    /** 两边一样宽，空格正好在中间。地球键没显示时，它那份宽度分给右边的键 */
    fun centered(showLang: Boolean): List<Slot> = listOf(
        Slot(Item.Symbols, 12), Slot(Item.Numbers, 11), Slot(Item.Comma, 10), Slot(Item.Space, 0),
        Slot(Item.Period, if (showLang) 10 else 15), Slot(Item.Lang, 10), Slot(Item.Return, if (showLang) 13 else 18)
    )

    val DefaultT9 = listOf(Item.More, Item.Lang, Item.Space, Item.Comma, Item.Period).map { Slot(it, 0) }

    /** 两个键换位置，各个位置的宽度不变 */
    fun swap(order: List<Slot>, a: Item, b: Item): List<Slot> = order.map {
        when (it.item) {
            a -> Slot(b, it.width)
            b -> Slot(a, it.width)
            else -> it
        }
    }

    private fun itemOf(d: KeyDef): Item? = when (d) {
        is LayoutSwitchKey -> when (d.to) {
            GboardSymbolKeyboard.Page1Name -> Item.More
            Symbols -> Item.Symbols
            NumberKeyboard.Name -> Item.Numbers
            else -> null
        }
        is CommaKey -> Item.Comma
        is LanguageKey -> Item.Lang
        is SpaceKey -> Item.Space
        is SymbolKey -> Item.Period.takeIf { d.symbol == "." }
        is ReturnKey -> Item.Return
        else -> null
    }

    /** 键盘上现在的底排，设置页照着它画 */
    fun slotsNow(t9: Boolean): List<Slot> =
        apply(if (t9) T9Keyboard.Layout else TextKeyboard.Layout, current()).last()
            .mapNotNull { d -> itemOf(d)?.let { Slot(it, Math.round(d.appearance.percentWidth * 100)) } }

    /** 注音、笔画的底排多几个自己的键，滑行专用布局的格子要对齐：都不照这里的顺序排 */
    private fun standard(row: List<KeyDef>): Boolean {
        val items = row.map { if (it.appearance.frame != null) null else itemOf(it) }
        val want = setOf(Item.More, Item.Comma, Item.Lang, Item.Space, Item.Period)
        return items.size == items.toSet().size && null !in items && (items.toSet() - Item.Return) == want
    }

    /** 九键每个键占的宽度，跟着位置走 */
    fun t9Width(index: Int, order: List<Slot>): Float = when {
        order[index].item == Item.Space -> 0f
        index == 0 || index == order.lastIndex -> T9_SIDE
        else -> T9_HALF
    }

    private fun place(row: List<KeyDef>, order: List<Slot>, t9: Boolean): List<KeyDef> {
        val old = row.associateBy { itemOf(it) }
        val space = order.indexOfFirst { it.item == Item.Space }
        return order.mapIndexed { i, slot ->
            val width = if (t9) t9Width(i, order) else slot.width / 100f
            when (slot.item) {
                Item.More -> LayoutSwitchKey("?123", GboardSymbolKeyboard.Page1Name, width)
                Item.Symbols -> LayoutSwitchKey("符", Symbols, width).apply { appearance.splitKey = true }
                Item.Numbers -> LayoutSwitchKey("123", NumberKeyboard.Name, width).apply { appearance.splitKey = true }
                Item.Comma -> CommaKey(width, old.getValue(Item.Comma).appearance.variant)
                // 在空格右边时左右都是功能键，用功能键的颜色
                Item.Lang -> LanguageKey(
                    width, if (i > space) KeyDef.Appearance.Variant.Alternative else old.getValue(Item.Lang).appearance.variant
                )
                Item.Space -> old.getValue(Item.Space)
                Item.Period -> old.getValue(Item.Period).let { SymbolKey(".", width, it.appearance.variant, it.popup) }
                Item.Return -> ReturnKey(width)
            }
        }
    }

    /** 先排好用户自定义底排，再交换键的功能，保留各位置原有宽度。 */
    fun t9Layout(rows: List<List<KeyDef>>, options: Options, swap: Boolean): List<List<KeyDef>> {
        val placed = apply(rows, options)
        if (!swap) return placed
        return placed.map { row ->
            row.map { key ->
                when {
                    key is ReturnKey -> SymbolKey(".", key.appearance.percentWidth, KeyDef.Appearance.Variant.Alternative)
                    key is SymbolKey && key.symbol == "." -> ReturnKey(key.appearance.percentWidth)
                    else -> key
                }
            }
        }
    }

    /** 只动有「?123」的那一排，别的排原样 */
    fun apply(rows: List<List<KeyDef>>, o: Options): List<List<KeyDef>> {
        if (o == Options()) return rows
        return rows.map { row ->
            if (!row.any(::isSymbolSwitch)) return@map row
            val result = arrange(row, o)
            val split = result.filter { it.appearance.splitKey }
            if (split.size == 2) {
                split.first().appearance.leftSplit = true
                if (o.shape == Shape.OuterBottom) {
                    split.first().appearance.splitCorner = KeyFrame.BOTTOM_LEFT
                    split.last().appearance.splitCorner = KeyFrame.BOTTOM_RIGHT
                }
            }
            result
        }
    }

    private fun isSymbolSwitch(d: KeyDef) = d is LayoutSwitchKey && d.to == GboardSymbolKeyboard.Page1Name

    private fun arrange(row: List<KeyDef>, o: Options): List<KeyDef> {
        if (standard(row)) {
            val t9 = row.none { it is ReturnKey }
            (if (t9) o.orderT9 else o.order)?.let { return place(row, matchSplit(it, o.split), t9) }
        }
        val out = ArrayList<KeyDef>(row.size + 1)
        // 多出来的一个键，从原来的「?123」和回车上匀出宽度，空格才不会太窄
        val five = row.lastOrNull() is ReturnKey
        for (d in row) when {
            !o.split || d.appearance.frame != null -> out += d
            isSymbolSwitch(d) -> {
                val symbols = LayoutSwitchKey("符", Symbols, if (five) 0.12f else 0.13f).apply { appearance.splitKey = true }
                val numbers = LayoutSwitchKey("123", NumberKeyboard.Name, if (five) 0.11f else 0.13f).apply { appearance.splitKey = true }

                out += if (o.numberFirst) numbers else symbols
                out += if (o.numberFirst) symbols else numbers
            }
            five && d is ReturnKey && d.appearance.percentWidth > 0.13f -> out += ReturnKey(0.13f)
            else -> out += d
        }
        if (o.langRight) {
            val lang = out.indexOfFirst { it is LanguageKey }
            if (lang >= 0) {
                // 左右都是功能键，跟着用功能键的颜色，不然一块白夹在中间
                val old = out.removeAt(lang).appearance
                val key = LanguageKey(old.percentWidth, KeyDef.Appearance.Variant.Alternative).apply { appearance.frame = old.frame }
                // 回车在这一排就放在它左边；九键的回车在上面一排，放到最后
                val at = out.indexOfLast { it is ReturnKey }
                out.add(if (at >= 0) at else out.size, key)
            }
        }
        return out
    }
}
