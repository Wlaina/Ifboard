/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 隐私模式——打开时不记词、不记剪贴板和截图、不收发剪贴板、不自动同步。
 *
 * 两种打开方式：自己点磁贴（一直开到再点一次）；在无痕页面这类「不要学习」的输入框里自动打开（可以在设置里关）。
 * 自动打开的也能用磁贴关掉，只对当前这个应用的无痕输入框有效，离开以后恢复。
 *
 * 要「记」的地方各自看 [active]，已经记下的照常拿来用。中文词由引擎自己记，拦不到，
 * 靠用户目录里的一个标记文件告诉它（见 ifb_private.lua）。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.FcitxApplication
import timber.log.Timber
import java.io.File

object PrivateMode {

    /** 设置：无痕页面里自动打开（默认开） */
    const val PREF_AUTO = "ifb_private_auto"
    const val PREF_MANUAL = "ifb_private_manual"
    private const val PERIODS = "periods"
    private const val FLAG = "ifb_private"

    /** 不碰系统的那部分，方便测试 */
    internal class State(var manual: Boolean = false, var auto: Boolean = true, periods: String = "") {
        private var app = ""
        private var incognito = false
        /** 在这个应用的无痕输入框里被手动关掉了 */
        private var offIn: String? = null

        /** 最近几次打开的时段：打开时复制的内容、截的图，关掉以后也不能补记进来 */
        private val past = ArrayDeque<LongRange>()
        private var since = 0L

        init {
            periods.split(',').forEach {
                val (a, b) = it.split('-').mapNotNull(String::toLongOrNull).takeIf { p -> p.size == 2 } ?: return@forEach
                past += a..b
            }
        }

        val active get() = manual || auto && incognito && offIn != app

        /** @param noLearning 输入框要求不要学习；null 表示没有输入框（页面空白处、键盘收起） */
        fun onField(app: String, noLearning: Boolean?) {
            incognito = noLearning == true
            if (noLearning == null) return
            this.app = app
            // 换了应用，或者回到普通页面：下次进无痕页面照样自动打开
            if (offIn != null && (!noLearning || offIn != app)) offIn = null
        }

        fun toggle() {
            val here = auto && incognito
            when {
                active -> {
                    manual = false
                    if (here) offIn = app
                }
                here -> offIn = null
                else -> manual = true
            }
        }

        /** [active] 变了以后记下时段 */
        fun mark(now: Long) {
            if (active) {
                if (since == 0L) since = now
            } else if (since != 0L) {
                past += since..now
                since = 0L
                while (past.size > KEEP || past.isNotEmpty() && past.first().last < now - DAY) past.removeFirst()
            }
        }

        /** 图库里的时间只精确到秒，前面多留一秒 */
        fun covers(at: Long) = since != 0L && at >= since - 1000 || past.any { at in it.first - 1000..it.last }

        fun periods(now: Long): String =
            (past + if (since != 0L) listOf(since..now) else emptyList()).joinToString(",") { "${it.first}-${it.last}" }

        companion object {
            const val KEEP = 40
            const val DAY = 24 * 60 * 60 * 1000L
        }
    }

    private val app get() = FcitxApplication.getInstance()
    // 单独一个文件：不跟着备份和同步去别的手机
    private val sp by lazy { app.getSharedPreferences("ifb_private", Context.MODE_PRIVATE) }
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private val state by lazy {
        State(sp.getBoolean(PREF_MANUAL, false), autoWanted(), sp.getString(PERIODS, "").orEmpty()).also {
            it.mark(System.currentTimeMillis())
            tellEngine(it.active)
        }
    }

    /** 现在不要记任何东西 */
    val active: Boolean get() = runCatching { synchronized(this) { state.active } }.getOrDefault(false)

    /** 手动打开的（不管现在在哪个输入框） */
    val manual: Boolean get() = synchronized(this) { state.manual }

    /** 那个时间正开着隐私模式：当时复制的、截的都不记 */
    fun covers(at: Long): Boolean = runCatching { synchronized(this) { state.covers(at) } }.getOrDefault(false)

    private fun autoWanted() = PreferenceManager.getDefaultSharedPreferences(app).getBoolean(PREF_AUTO, true)

    private val leave = Runnable { change { onField("", null) } }

    /** 换了输入框，要在开始打字之前调 */
    fun onField(info: EditorInfo) {
        main.removeCallbacks(leave)
        // 没点输入框时 Chrome 也会来一次，无痕页面照样带着这个标志；不带的不算换了页面
        val noLearning = when {
            info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0 -> true
            info.inputType == 0 -> null
            else -> false
        }
        change { onField(info.packageName.orEmpty(), noLearning) }
    }

    /** 离开输入框。换输入框时系统也会先来这个，稍等一下，免得关一下又开 */
    fun onLeave() {
        main.removeCallbacks(leave)
        main.postDelayed(leave, 600)
    }

    fun toggle() = change { toggle() }

    fun setManual(on: Boolean) = change { if (on != active) toggle(); manual = on }

    fun setAuto(on: Boolean) = change { auto = on }

    private fun change(block: State.() -> Unit) = synchronized(this) {
        val was = state.active
        val wasManual = state.manual
        state.block()
        if (state.manual != wasManual) sp.edit().putBoolean(PREF_MANUAL, state.manual).apply()
        if (state.active == was) return@synchronized
        val now = System.currentTimeMillis()
        state.mark(now)
        // 开着的时候被系统杀掉也要知道从什么时候开始的，所以打开时也存
        sp.edit().putString(PERIODS, state.periods(now)).apply()
        tellEngine(state.active)
    }

    private fun tellEngine(on: Boolean) {
        runCatching {
            val f = File(app.getExternalFilesDir(null), "data/rime/$FLAG")
            if (on) {
                if (!f.exists() && f.parentFile?.isDirectory == true) f.writeText("1")
            } else f.delete()
        }.onFailure { Timber.w(it, "private flag") }
    }

    private const val PROCESSOR = "ifb_private"
    const val ENGINE_LINE = "engine/processors/@next: lua_processor@*ifb_private"

    /**
     * 中文方案自带的已经通过 ifb_forget 接好了；五笔、墨奇、自己导入的方案没有，单独挂一个。
     * @return 是否改了文件（改了要重新部署）
     */
    fun hookSchemas(rimeDir: File, ids: List<String>): Boolean {
        var changed = false
        for (id in ids) runCatching {
            val f = File(rimeDir, "$id.custom.yaml")
            val old = if (f.isFile) f.readText() else ""
            val text = hook(old) ?: return@runCatching
            SettingsSync.writeAtomically(f, text.toByteArray(), 0L)
            changed = true
        }.onFailure { Timber.w(it, "hook $id") }
        return changed
    }

    /** @return 补好的全文；不用补，或者不是常规写法、没法安全修改时返回 null */
    internal fun hook(old: String): String? = when {
        old.isBlank() -> "${SettingsSync.ANDROID_DEFAULT_MARKER}\npatch:\n  $ENGINE_LINE\n"
        "ifb_forget" in old || PROCESSOR in old || "engine/processors/@next" in old -> null
        !Regex("(?m)^patch:[ \\t]*\\r?$").containsMatchIn(old) -> null
        else -> old.trimEnd() + "\n  $ENGINE_LINE\n"
    }
}
