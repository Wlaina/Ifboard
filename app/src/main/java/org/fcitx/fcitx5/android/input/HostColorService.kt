/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import org.fcitx.fcitx5.android.data.theme.Plate
import org.fcitx.fcitx5.android.data.theme.PlateColor
import java.util.concurrent.Executors

/**
 * 精确取色：键盘弹出后截一张屏，只读键盘上沿那几行像素的颜色，读完立刻丢掉，不保存也不上传。
 *
 * 普通应用读不到别的应用的画面，无障碍服务的截屏是不用 root 的唯一正规途径，要用户自己到系统设置里打开。
 * 这个服务只申请截屏，不接收任何界面事件，也不申请读取界面内容（见 xml/host_color_service）。
 */
class HostColorService : AccessibilityService() {

    sealed interface Result {
        /**
         * @param plate null 表示页面禁止截屏或看不出颜色
         * @param own 玻璃面板在画面上的颜色；底板不透明、或按键挡住了量不到时为 null
         * @param picture 玻璃后面透着壁纸、图片这种真实画面
         * @param edges 两个角正上方的颜色；整条上沿一个颜色时用不着，为 null
         */
        class Sampled(val plate: Plate?, val own: Int? = null, val picture: Boolean = false, val edges: Edges? = null) : Result

        /** 键盘还没停稳，或者截得太频繁：过一会儿再试 */
        data object NotReady : Result
    }

    override fun onServiceConnected() {
        instance = this
        ExactColorKeeper.onTurnedOn(this)
        trace { "connected" }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    /** 用户在系统设置里关掉时会走到这里；被强行停止或更新时进程直接没了，走不到 */
    override fun onUnbind(intent: Intent?): Boolean {
        ExactColorKeeper.onTurnedOff(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /**
     * 键盘弹出以后取上沿外面的颜色
     * @param keyboard 键盘在屏幕上的位置
     * @param panel 键盘现在的面板颜色，用来确认截到的画面里键盘已经停在 [keyboard]
     * @param glass 面板是玻璃时盖了多浓；不透明时为 null
     * @param sheen 玻璃最上沿的高光有多浓
     * @param seams 边缘有流光时，改在这些高度量玻璃；没有流光为 null
     * @param onResult 在后台线程回调
     */
    @RequiresApi(Build.VERSION_CODES.R)
    fun sampleAbove(keyboard: Rect, panel: Int?, glass: Float?, sheen: Float, seams: List<Int>?, onResult: (Result) -> Unit) = capture(onResult) { bmp ->
        val top = keyboard.top
        if (top < 120 || top + SLACK_BELOW + 4 >= bmp.height) return@capture Result.Sampled(null)
        val left = keyboard.left.coerceIn(0, bmp.width - 1)
        val right = keyboard.right.coerceIn(left + 1, bmp.width)
        // 图片皮肤：认不出哪里是键盘，动画走完以后照算出来的位置读
        if (panel == null) return@capture if (bmp.isBlank(top)) Result.Sampled(null) else {
            val plate = bmp.plateAbove(top, left, right)
            Result.Sampled(plate, edges = bmp.edges(plate, top, left, right))
        }
        // 键盘最上面这一条应该就是底板的颜色，不是就说明还没滑到位或正在换色
        val row = bmp.row(top + SLACK_BELOW, left, right)
        val own = PlateColor.dominant(row) ?: if (glass != null) PlateColor.median(row) else return@capture Result.NotReady
        if (!PlateColor.isPanel(own, panel, glass ?: 1f, if (glass != null) sheen else 0f)) return@capture Result.NotReady
        if (bmp.isBlank(top)) return@capture Result.Sampled(null)
        // 弹出动画会冲过头几像素再落回来，按算出来的位置读会读到键盘自己：在画面里找真正的上沿
        val jump = if (glass == null) {
            (top + SLACK_BELOW downTo top - SLACK_ABOVE).firstOrNull {
                PlateColor.dominant(bmp.row(it, left, right)) != own
            }?.plus(1) ?: return@capture Result.Sampled(Plate(own)) // 上下一个颜色，正好
        } else {
            // 玻璃上每一行都差一点点，找第一处跳变
            var below = own
            (top + SLACK_BELOW - 1 downTo top - SLACK_ABOVE).firstOrNull {
                val c = PlateColor.median(bmp.row(it, left, right))
                !PlateColor.near(c, below, 2).also { below = c }
            }?.plus(1) ?: top // 上下几乎一个颜色
        }
        val edge = PlateColor.aboveRim(jump) { PlateColor.median(bmp.row(it, left, right)) }
        val plate = bmp.plateAbove(edge, left, right)
        Result.Sampled(plate, glass?.let { bmp.glassColor(keyboard, panel, it, seams) }, glass != null && bmp.picture(keyboard, panel, glass, seams), bmp.edges(plate, edge, left, right))
    }

    /**
     * 两个角正上方那一行的颜色，从左到右每个像素一个
     * 页面是图片、渐变时，一整块纯色补在圆角外面看得出来，照着这一行往下延就接得上
     */
    private fun Bitmap.edges(plate: Plate, edge: Int, left: Int, right: Int): Edges? {
        val w = (PanelCorners.RADIUS_DP * resources.displayMetrics.density).toInt()
        if (plate.solid || edge < EDGE_ROWS.last() || right - left < w * 2) return null
        fun strip(x: Int): IntArray {
            val rows = EDGE_ROWS.map { dy -> IntArray(w).also { getPixels(it, 0, w, x, edge - dy, w, 1) } }
            return IntArray(w) { i -> PlateColor.median(IntArray(rows.size) { rows[it][i] }) }
        }
        return Edges(strip(left), strip(right - w))
    }

    /** @param left 左上角 @param right 右上角，都是从左到右 */
    class Edges(left: IntArray, right: IntArray) {
        val left: Bitmap by lazy { Bitmap.createBitmap(left, left.size, 1, Bitmap.Config.ARGB_8888) }
        val right: Bitmap by lazy { Bitmap.createBitmap(right, right.size, 1, Bitmap.Config.ARGB_8888) }
    }

    /** [edge] 这一行上面的颜色；多取几行，躲开应用自己画的分隔线 */
    private fun Bitmap.plateAbove(edge: Int, left: Int, right: Int) =
        PlateColor.plateOf(listOf(2, 6, 12).map { row(edge - it, left, right) }, side = cornerSide()) {
            (2 until edge / 4 step 16).fold(IntArray(0)) { acc, dy -> acc + row(edge - dy, left, right) }
        }

    /**
     * 键盘还没露面时先截一次，猜它弹出后上沿外面会是什么颜色
     * @param navBar 底部手势条或导航键的高度
     * @param line 键盘上次停下时上沿的位置；没弹出过时为 0
     */
    @RequiresApi(Build.VERSION_CODES.R)
    fun sampleBefore(navBar: Int, line: Int, onResult: (Guess) -> Unit) {
        var guess = Guess(null, null)
        capture({ onResult(guess) }) { bmp ->
            fun at(y: Int): Plate? {
                if (y < bmp.height / 3 || y > bmp.height || bmp.isBlank(y)) return null
                return PlateColor.plateOf(listOf(3, 8, 14).map { bmp.row(y - it, 0, bmp.width) }, framed = false, side = cornerSide())
            }
            val bottom = at(bmp.height - navBar)
            val under = at(line)
            guess = Guess(bottom?.takeIf { it.solid }, under?.takeIf { it.solid }, listOfNotNull(under, bottom))
            Result.Sampled(guess.bottom)
        }
    }

    /**
     * @param bottom 屏幕最底下的颜色：聊天输入栏会被键盘顶上来，多半就是它
     * @param line 键盘上沿将要停的地方的颜色：画面不动、键盘直接盖上去的应用是它
     * @param looks 这两处看到的样子，是图片也算；没截到为空。用来看记住的颜色在不在这一页里
     */
    data class Guess(val bottom: Plate?, val line: Plate?, val looks: List<Plate> = listOfNotNull(line, bottom))

    /** 圆角的外半边在 [row] 里是几个像素 */
    private fun cornerSide() = (PanelCorners.RADIUS_DP * resources.displayMetrics.density / 2 / ROW_STEP).toInt().coerceAtLeast(4)

    private fun Bitmap.row(y: Int, left: Int, right: Int): IntArray {
        val line = IntArray(right - left)
        getPixels(line, 0, line.size, left, y, line.size, 1)
        return IntArray((line.size + ROW_STEP - 1) / ROW_STEP) { line[it * ROW_STEP] }
    }

    /** 下半截的几条横缝，两头让开流光照得到的地方 */
    private fun Bitmap.lowerSeams(keyboard: Rect, seams: List<Int>): List<IntArray> {
        val aside = keyboard.width() / 8
        return seams.filter { it in keyboard.centerY() until minOf(keyboard.bottom, height) }
            .map { row(it, (keyboard.left + aside).coerceAtLeast(0), (keyboard.right - aside).coerceAtMost(width)) }
    }

    /** 左右两条窄缝，再加键盘最底下一整行，那里没有按键 */
    private fun Bitmap.picture(keyboard: Rect, panel: Int, glass: Float, seams: List<Int>?): Boolean {
        if (seams != null) {
            val none = IntArray(0)
            return lowerSeams(keyboard, seams).any { PlateColor.showsPicture(it, none, none, panel, glass) }
        }
        val bottom = minOf(keyboard.bottom, height)
        val x0 = (keyboard.left + EDGE_GAP).coerceIn(0, width - 1)
        val x1 = (keyboard.right - 1 - EDGE_GAP).coerceIn(0, width - 1)
        fun side(x: Int) = (keyboard.top + keyboard.height() / 2 until bottom step 8).map { getPixel(x, it) }.toIntArray()
        val row = (x0..x1 step 8).map { getPixel(it, bottom - 1 - EDGE_GAP) }.toIntArray()
        return PlateColor.showsPicture(row, side(x0), side(x1), panel, glass)
    }

    /**
     * 玻璃面板中下部的颜色，沿左右两边按键外面的窄缝量。
     * 不能在上半截量：那里有一层高光，模糊还会把上面的页面带进来
     */
    private fun Bitmap.glassColor(keyboard: Rect, panel: Int, glass: Float, seams: List<Int>?): Int? {
        if (seams != null) return lowerSeams(keyboard, seams).map(PlateColor::median)
            .lastOrNull { PlateColor.isPanel(it, panel, glass) }
        val h = keyboard.height()
        val xs = listOf(keyboard.left + EDGE_GAP, keyboard.right - 1 - EDGE_GAP).filter { it in 0 until width }
        val ys = (keyboard.top + h / 2 until minOf(keyboard.top + h * 4 / 5, height)).step(4)
        val pixels = xs.flatMap { x -> ys.map { y -> getPixel(x, y) } }.toIntArray()
        return pixels.takeIf { it.isNotEmpty() }?.let(PlateColor::median)?.takeIf { PlateColor.isPanel(it, panel, glass) }
    }

    /** 禁止截屏的页面整片都是纯黑，不能当真 */
    private fun Bitmap.isBlank(bottom: Int) = (1..20).all { i ->
        row(bottom * i / 21, 0, width).all { it and 0xffffff == 0 }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun capture(onResult: (Result) -> Unit, read: (Bitmap) -> Result) {
        val started = System.nanoTime()
        val callback = object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                val result = runCatching {
                    screenshot.hardwareBuffer.use { buffer ->
                        val hw = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace) ?: return@use Result.NotReady
                        val bmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                        hw.recycle()
                        try {
                            read(bmp)
                        } finally {
                            bmp.recycle()
                        }
                    }
                }.onFailure { Log.w(TAG, "read failed", it) }.getOrDefault(Result.NotReady)
                trace { "sampled ${(result as? Result.Sampled)?.plate?.encode() ?: result} in ${(System.nanoTime() - started) / 1_000_000} ms" }
                onResult(result)
            }

            override fun onFailure(errorCode: Int) {
                trace { "screenshot failed $errorCode" }
                onResult(Result.NotReady)
            }
        }
        // 服务刚好在断开时系统会直接抛错
        runCatching { takeScreenshot(Display.DEFAULT_DISPLAY, worker, callback) }
            .onFailure { worker.execute { onResult(Result.NotReady) } }
    }

    companion object {
        private const val TAG = "IfbHostColor"

        /** 平时不写日志；查问题时用 adb shell setprop log.tag.IfbHostColor D 打开 */
        internal inline fun trace(text: () -> String) {
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, text())
        }

        /** 服务会断开重连，读到一半的截图还要有地方跑完 */
        private val worker by lazy { Executors.newSingleThreadExecutor() }

        /** 一行里隔几个像素取一个 */
        private const val ROW_STEP = 4

        /** 找键盘上沿时，从算出来的位置往下、往上各看多少像素 */
        private const val SLACK_BELOW = 20

        /** 离键盘左右边缘这么多像素，还在按键外面 */
        private const val EDGE_GAP = 3

        /** 两个角的颜色取键盘上面这几行的中间值，躲开应用自己画的分隔线 */
        private val EDGE_ROWS = listOf(2, 5, 8)
        private const val SLACK_ABOVE = 40

        @Volatile
        var instance: HostColorService? = null
            private set

        val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

        /** 用户有没有在系统设置里打开 */
        fun isEnabled(ctx: Context): Boolean {
            val me = ComponentName(ctx, HostColorService::class.java)
            return Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?.split(':')?.any { ComponentName.unflattenFromString(it) == me } == true
        }
    }
}
