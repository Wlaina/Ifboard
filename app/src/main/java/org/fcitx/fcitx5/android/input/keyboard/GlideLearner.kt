/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 滑行输入的学习。
 *
 * 滑出来的不是想要的词，用户会删掉它，再点打一遍、重滑一遍，或改选另一个词。这里把被删掉的手势留一小会儿，
 * 拿之后真正打出来的词去和那条手势对：路径对得上，就是用户当时想滑的词，以后同样的手势优先给它，
 * 词典里没有的词也能学会。平时点打的词也会让滑行稍微偏向它。只在主线程调用。
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import android.os.SystemClock
import androidx.preference.PreferenceManager

object GlideLearner {
    const val PREF = "ifb_glide_learn"

    class Gesture(
        val mode: GlideTyping.Mode, val xy: FloatArray, val n: Int, val geometry: GlideTyping.Geometry,
        /** 这条手势当时给出的编码 */
        val best: String, val at: Long
    )

    /** 删掉之后多久内打出来的词还算是在改刚才那次滑行 */
    private const val WINDOW_MS = 25_000L
    private const val KEEP = 2

    /** 当前输入框允许学习吗：密码、网址、无痕模式里不学 */
    @Volatile
    var allowed = true
        get() = field && !org.fcitx.fcitx5.android.ifboard.PrivateMode.active

    private var pending: Gesture? = null
    private val missed = ArrayDeque<Gesture>(KEEP)

    /** 测试时换成假的 */
    internal var clock: () -> Long = SystemClock::elapsedRealtime
    internal var sink: Sink = GlideTyping.learnSink

    interface Sink {
        /** [code] 和这条手势的路径对得上吗 */
        fun fits(g: Gesture, code: String): Boolean
        fun missed(g: Gesture, code: String, word: String)
        fun typed(mode: GlideTyping.Mode, code: String, word: String)
    }

    fun enabled(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF, true)

    fun onGlide(g: Gesture?) {
        settle()
        pending = g?.takeIf { allowed }
    }

    /** 退格、左滑删除：刚滑出来的词不对 */
    fun onDeleted() {
        val g = pending ?: return
        pending = null
        if (missed.size >= KEEP) missed.removeFirst()
        missed.addLast(g)
    }

    /** 接着打别的了：上一次滑行没被删，就是对的。如果它是重滑，前一次没认出来的手势也学会了 */
    fun settle() {
        val g = pending ?: return
        pending = null
        resolve(g.mode, g.best, "")
    }

    /** 用户在同一条手势的备选里点了 [code] */
    fun onPicked(mode: GlideTyping.Mode, code: String, word: String) {
        val g = pending ?: missed.lastOrNull()
        pending = null
        missed.clear()
        if (!allowed || g == null || g.mode != mode) return
        sink.missed(g, code, word)
    }

    /** 一个键一个键打出来并上屏的词 */
    fun onTyped(mode: GlideTyping.Mode, code: String, word: String) {
        pending = null
        if (!allowed || code.length < 2) return
        if (!resolve(mode, code, word)) sink.typed(mode, code, word)
    }

    /** 换了输入框或键盘收起 */
    fun reset() {
        pending = null
        missed.clear()
    }

    private fun resolve(mode: GlideTyping.Mode, code: String, word: String): Boolean {
        if (missed.isEmpty()) return false
        val now = clock()
        missed.removeAll { now - it.at > WINDOW_MS }
        val hits = missed.filter { it.mode == mode && it.best != code && sink.fits(it, code) }
        if (hits.isEmpty()) return false
        missed.clear()
        hits.forEach { sink.missed(it, code, word) }
        return true
    }
}
