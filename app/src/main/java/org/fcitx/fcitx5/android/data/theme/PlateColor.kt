/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.data.theme

import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 键盘上沿外面的颜色
 * @param color 上沿外面的颜色；是图片或渐变时为中位数
 * @param corners 两头和 [color] 不一样时，紧挨着左、右两个角的颜色，用来补圆角外面
 */
data class Plate(val color: Int, val corners: Pair<Int, Int>? = null) {

    /** 整条上沿连同两头都是 [color] */
    val solid get() = corners == null

    val vivid get() = PlateColor.vivid(color) || PlateColor.vivid(left) || PlateColor.vivid(right)

    val left get() = corners?.first ?: color
    val right get() = corners?.second ?: color

    /** 横屏翻了个面：左右两角对调 */
    fun flipped() = copy(corners = corners?.let { it.second to it.first })

    /** 差得看不出来就不值得重建键盘；图片会滚动、有噪点，再放宽些 */
    fun near(other: Plate): Boolean {
        val tolerance = if (solid && other.solid) 3 else 12
        return PlateColor.near(color, other.color, tolerance) &&
            PlateColor.near(left, other.left, tolerance) && PlateColor.near(right, other.right, tolerance)
    }

    fun encode() = listOfNotNull(color, corners?.first, corners?.second).joinToString(",") { Integer.toHexString(it) }

    companion object {
        fun decode(s: String): Plate? = runCatching {
            val c = s.split(',').map { it.toLong(16).toInt() }
            when (c.size) {
                1 -> Plate(c[0])
                // 1.7.1 以前后面还有第 4 个，记两头是不是图片
                3, 4 -> Plate(c[0], c[1] to c[2])
                else -> null
            }
        }.getOrNull()
    }
}

/** 精确取色用到的颜色计算，不依赖安卓接口，方便测试 */
object PlateColor {
    private const val OPAQUE = 0xff shl 24

    private fun r(c: Int) = c ushr 16 and 0xff
    private fun g(c: Int) = c ushr 8 and 0xff
    private fun b(c: Int) = c and 0xff

    fun near(a: Int, b: Int, tolerance: Int) =
        abs(r(a) - r(b)) <= tolerance && abs(g(a) - g(b)) <= tolerance && abs(b(a) - b(b)) <= tolerance

    private fun linear(v: Int) =
        (v / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }

    fun luminance(c: Int) = 0.2126 * linear(r(c)) + 0.7152 * linear(g(c)) + 0.0722 * linear(b(c))

    /** 鲜艳得不像页面底色：品牌绿、品牌红这种。米色、浅粉、深蓝灰都不算 */
    fun vivid(c: Int) = Lab.of(c).let { hypot(it.a, it.b) } > VIVID

    /** 从 [from] 往 [to] 走 [ratio] */
    fun blend(from: Int, to: Int, ratio: Double): Int {
        fun mix(a: Int, b: Int) = (a + (b - a) * ratio).roundToInt()
        return OPAQUE or (mix(r(from), r(to)) shl 16) or (mix(g(from), g(to)) shl 8) or mix(b(from), b(to))
    }

    /**
     * 主题色的按键放到 [panel] 上：往面板靠一小步，明暗浓淡合得来，色相还是主题的。
     * 色相相反时（橙键配蓝面板）多靠一些，会淡一点，不会打架
     */
    fun settle(key: Int, panel: Int): Int {
        val k = Lab.of(key)
        val p = Lab.of(panel)
        fun toward(a: Double, b: Double, ratio: Double) = a + (b - a) * ratio
        val kc = hypot(k.a, k.b)
        val pc = hypot(p.a, p.b)
        // 0 同色相，1 正相反；面板越接近灰色越不算数
        val clash = if (kc == 0.0 || pc == 0.0) 0.0 else (1 - (k.a * p.a + k.b * p.b) / (kc * pc)) / 2 * min(1.0, pc / 0.015)
        // 黑白灰的页面（微信）里没有别的颜色陪着，同样的彩度会显得很跳，收一半
        val gray = 1 - min(1.0, pc / 0.015)
        val ratio = SETTLE + SETTLE_CLASH * clash + SETTLE_GRAY * gray
        // 明暗少动一些：按键要和面板分得开
        return Lab(toward(k.l, p.l, SETTLE / 2), toward(k.a, p.a, ratio), toward(k.b, p.b, ratio)).toColor()
    }

    private const val VIVID = 0.06
    private const val SETTLE = 0.25
    private const val SETTLE_CLASH = 0.2
    private const val RIM_ROWS = 6
    private const val FAINT = 0.008
    private const val SETTLE_GRAY = 0.27

    /** 不知道页面颜色时，当它是最常见的近黑或纯白 */
    fun neutralPage(dark: Boolean) = if (dark) 0xff111111.toInt() else 0xffffffff.toInt()

    fun contrast(a: Int, b: Int): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    /** 两个颜色看起来差多少 */
    fun distance(a: Int, b: Int): Double {
        val x = Lab.of(a)
        val y = Lab.of(b)
        return hypot(hypot(x.a - y.a, x.b - y.b), x.l - y.l)
    }

    /** 把 [color] 往 [text] 靠，直到放在 [on] 上对比度够 [ratio]；4.5 是当文字看得清 */
    fun legible(color: Int, on: Int, text: Int, ratio: Double = 4.5): Int =
        (0..10).asSequence().map { if (it == 0) color else blend(color, text, it / 10.0) }
            .firstOrNull { contrast(it, on) >= ratio } ?: text

    /**
     * 一片像素里最多的那个颜色。
     * @return 相近的颜色占不到一半时（图片、渐变）返回 null
     */
    fun dominant(pixels: IntArray): Int? {
        if (pixels.isEmpty()) return null
        val sorted = pixels.sortedArray()
        var mode = sorted[0]
        var most = 0
        var from = 0
        for (i in 1..sorted.size) if (i == sorted.size || sorted[i] != sorted[from]) {
            if (i - from > most) {
                most = i - from
                mode = sorted[from]
            }
            from = i
        }
        return if (pixels.count { near(it, mode, 6) } * 2 >= pixels.size) mode or OPAQUE else null
    }

    /**
     * 面板颜色：明暗按自己的一档走，色相跟页面。
     *
     * 直接把页面颜色掺进灰底，浅粉、深棕这种淡色会被底色的冷灰抵消，看着还是灰，跟暖色界面打架；
     * 所以在 OKLab 里分开算：明暗以 [NEUTRAL_DARK] / [NEUTRAL_LIGHT] 为主并和页面拉开一层，
     * 彩度小的页面原样保留，再往上只多带一点点：面板是搁在页面上的另一层，沉稳的灰里透一点页面的颜色就够，
     * 染重了、提亮了都会发雾。没有色彩的页面还是中性灰。
     */
    fun panel(plate: Plate, dark: Boolean): Int {
        val page = Lab.of(plate.color)
        val base = Lab.of(if (dark) NEUTRAL_DARK else NEUTRAL_LIGHT)
        // 花哨图片取到哪个颜色有偶然性，去掉一些彩度
        val chroma = hypot(page.a, page.b) * if (plate.solid) 1.0 else 0.4
        val kept = min(chroma, FAINT + max(0.0, chroma - FAINT) * 0.18) * if (plate.solid) 1.0 else 0.7
        val weight = min(1.0, chroma / FAINT)
        val scale = if (chroma == 0.0) 0.0 else kept / hypot(page.a, page.b) * weight
        val l = if (dark) {
            val near = base.l + (min(page.l, 0.38) - base.l) * if (page.l > base.l) 0.4 else 0.2
            // 灰页面本来就和面板差不多深时，面板要浮起来一点，不然看不出边；有颜色的页面靠颜色就分得开
            if (abs(near - page.l) < 0.03 && chroma < 0.012) max(near, page.l + 0.03) else near
        } else {
            min(base.l + (page.l - base.l) * 0.1, max(page.l - 0.03, 0.86))
        }
        return Lab(l, base.a * (1 - weight) + page.a * scale, base.b * (1 - weight) + page.b * scale).toColor()
    }

    /**
     * 画面上的 [own] 是不是面板：[alpha] 浓的 [panel] 盖在任意颜色上能得到的
     * @param sheen 玻璃上半截那层白色高光在这里最多有多浓
     */
    fun isPanel(own: Int, panel: Int, alpha: Float, sheen: Float = 0f): Boolean {
        fun ok(o: Int, p: Int): Boolean {
            val brightest = p * alpha + 255 * (1 - alpha)
            return o >= p * alpha - 6 && o <= brightest + (255 - brightest) * sheen + 6
        }
        return ok(r(own), r(panel)) && ok(g(own), g(panel)) && ok(b(own), b(panel))
    }

    /** [alpha] 浓的 [panel] 盖上去成了 [own]，倒推后面是什么颜色 */
    fun behind(own: Int, panel: Int, alpha: Float): Int {
        fun back(o: Int, p: Int) = ((o - p * alpha) / (1 - alpha)).roundToInt().coerceIn(0, 255)
        return OPAQUE or (back(r(own), r(panel)) shl 16) or (back(g(own), g(panel)) shl 8) or back(b(own), b(panel))
    }

    /**
     * 玻璃后面是不是壁纸、图片这种有好多颜色的真实画面（桌面上叫出的助手、铺到键盘后面的应用），不是一整块窗口底色
     * 只比横着的：让位的应用露出来的窗口底色和底下的导航条常常一白一黑，上下不同说明不了什么。
     * @param row 键盘最底下没有按键的一行
     * @param left 左边的窄缝，从上往下
     * @param right 右边的窄缝，和 [left] 一一对应
     */
    fun showsPicture(row: IntArray, left: IntArray, right: IntArray, panel: Int, alpha: Float): Boolean {
        fun changes(range: Int) = range >= 3 && range / (1 - alpha) > PICTURE_SPREAD
        val glass = row.filter { isPanel(it, panel, alpha) }
        if (glass.size >= 20 && glass.size * 2 >= row.size) {
            fun spread(channel: (Int) -> Int) = glass.map(channel).sorted().let { it[it.size * 9 / 10] - it[it.size / 10] }
            if (changes(maxOf(spread(::r), spread(::g), spread(::b)))) return true
        }
        val gaps = left.zip(right).filter { (p, q) -> isPanel(p, panel, alpha) && isPanel(q, panel, alpha) }
            .map { (p, q) -> maxOf(abs(r(p) - r(q)), abs(g(p) - g(q)), abs(b(p) - b(q))) }.sorted()
        return gaps.size >= 10 && gaps.size * 2 >= left.size && changes(gaps[gaps.size * 3 / 4])
    }

    /** 玻璃该盖多浓：后面的颜色 [behind] 透出来，最多把 [panel] 带偏 [TINT_LIMIT] */
    fun glassAlpha(behind: Int, panel: Int, min: Float, max: Float): Float {
        val off = maxOf(abs(r(behind) - r(panel)), abs(g(behind) - g(panel)), abs(b(behind) - b(panel)))
        return if (off == 0) min else (1 - TINT_LIMIT / off).coerceIn(min, max)
    }

    private const val TINT_LIMIT = 6f
    private const val PICTURE_SPREAD = 50f

    private const val NEUTRAL_DARK = 0xff242425.toInt()
    private const val NEUTRAL_LIGHT = 0xffe6e6e8.toInt()

    /** OKLab：明暗和色彩分得开、看起来均匀的颜色空间 */
    private class Lab(val l: Double, val a: Double, val b: Double) {
        fun toColor(): Int {
            val x = (l + 0.3963377774 * a + 0.2158037573 * b).pow(3)
            val y = (l - 0.1055613458 * a - 0.0638541728 * b).pow(3)
            val z = (l - 0.0894841775 * a - 1.2914855480 * b).pow(3)
            fun channel(v: Double): Int {
                val c = v.coerceIn(0.0, 1.0)
                return ((if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1 / 2.4) - 0.055) * 255).roundToInt()
            }
            return OPAQUE or
                (channel(4.0767416621 * x - 3.3077115913 * y + 0.2309699292 * z) shl 16) or
                (channel(-1.2684380046 * x + 2.6097574011 * y - 0.3413193965 * z) shl 8) or
                channel(-0.0041960863 * x - 0.7034186147 * y + 1.7076147010 * z)
        }

        companion object {
            fun of(c: Int): Lab {
                val r = linear(r(c))
                val g = linear(g(c))
                val b = linear(b(c))
                val x = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
                val y = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
                val z = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
                return Lab(
                    0.2104542553 * x + 0.7936177850 * y - 0.0040720468 * z,
                    1.9779984951 * x - 2.4285922050 * y + 0.4505937099 * z,
                    0.0259040371 * x + 0.7827717662 * y - 0.8086757660 * z
                )
            }
        }
    }

    fun median(pixels: IntArray): Int {
        fun mid(channel: (Int) -> Int): Int {
            val count = IntArray(256)
            for (p in pixels) count[channel(p)]++
            var left = pixels.size / 2
            return count.indices.first { left -= count[it]; left < 0 }
        }
        return OPAQUE or (mid(::r) shl 16) or (mid(::g) shl 8) or mid(::b)
    }

    /**
     * 从下往上找到的第一处跳变 [edge] 可能只是键盘自己那条细亮边的下沿，再往上几行还有跳变就算到那里。
     * 把亮边当成页面会凑不出多数，微信里就因此去看了聊天背景图
     * @param color 某一行的颜色
     */
    fun aboveRim(edge: Int, color: (Int) -> Int): Int {
        var found = edge
        for (y in edge - 2 downTo edge - RIM_ROWS) if (!near(color(y), color(y + 1), 2)) found = y + 1
        return found
    }

    /**
     * 从键盘上沿外的几行像素得出颜色
     * @param rows 紧挨着上沿的几行，每行一样长
     * @param framed 两头干净又同色、中间不一样时，认两头的：中间是输入框、图标或卡片搁在页面上。
     *   微信输入栏就这样，以前当成图片去看上面一大片，看到的是聊天背景图，整块键盘跟着变绿。
     *   键盘还没露面时猜颜色别开，那一行多半是正文，不是输入栏
     * @param side 两头各看几个像素；圆角外面露出来的地方大半贴着屏幕边，横屏时看太宽会取到旁边的卡片
     * @param around 更大一片，上沿是图片时用它的中位数，几个白图标带不偏
     */
    fun plateOf(
        rows: List<IntArray>,
        framed: Boolean = true,
        side: Int = Int.MAX_VALUE,
        around: () -> IntArray = { IntArray(0) }
    ): Plate {
        val end = min(side, rows.first().size / 16).coerceAtLeast(1)
        val all = rows.fold(IntArray(0)) { acc, r -> acc + r }
        val color = dominant(all)
        // 中间一个颜色、两头露着别的（悬浮的输入条、卡片），圆角外面就不能用中间的颜色补
        val leftPixels = rows.fold(IntArray(0)) { acc, r -> acc + r.copyOf(end) }
        val rightPixels = rows.fold(IntArray(0)) { acc, r -> acc + r.copyOfRange(r.size - end, r.size) }
        val pureLeft = dominant(leftPixels)
        val pureRight = dominant(rightPixels)
        val left = pureLeft ?: median(leftPixels)
        val right = pureRight ?: median(rightPixels)
        if (color != null && near(left, color, 2) && near(right, color, 2)) return Plate(color)
        if (framed && pureLeft != null && pureRight != null && near(pureLeft, pureRight, 2)) return Plate(pureLeft)
        return Plate(median(around().takeIf { it.isNotEmpty() } ?: all), left to right)
    }

    /** 深浅 [dark] 的字放在 [plate] 上看不看得清 */
    fun readable(plate: Int, dark: Boolean): Boolean {
        val l = luminance(plate)
        val contrast = if (dark) 1.05 / (l + 0.05) else (l + 0.05) / 0.05
        return contrast >= 2.5
    }

    /** 底板该配浅色字（true）还是深色字；应用自己用的 [hint] 看得清就听它的 */
    fun isDark(plate: Int, hint: Boolean?): Boolean =
        hint?.takeIf { readable(plate, it) } ?: (luminance(plate) < 0.3)
}
