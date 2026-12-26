/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateModeTest {

    private val chrome = "com.android.chrome"

    @Test
    fun manualStaysOnEverywhere() {
        val s = PrivateMode.State()
        s.onField("a", false)
        assertFalse(s.active)
        s.toggle()
        assertTrue(s.active)
        s.onField("b", false)
        s.onField("", null)
        assertTrue(s.active)
        s.toggle()
        assertFalse(s.active)
    }

    /** 无痕页面自动打开；磁贴关掉以后，同一个应用里换无痕输入框、点空白处都不会又打开 */
    @Test
    fun autoCanBeTurnedOff() {
        val s = PrivateMode.State()
        s.onField(chrome, true)
        assertTrue(s.active)
        s.toggle()
        assertFalse(s.active)
        assertFalse(s.manual)
        s.onField(chrome, null)
        s.onField(chrome, true)
        assertFalse(s.active)
        // 再点一次是打开，不是变成手动的
        s.toggle()
        assertTrue(s.active)
        assertFalse(s.manual)
        s.toggle()
        // 回普通页面、换别的应用再来，又会自动打开
        s.onField(chrome, false)
        assertFalse(s.active)
        s.onField(chrome, true)
        assertTrue(s.active)
        s.toggle()
        s.onField("other", true)
        assertTrue(s.active)
        s.onField(chrome, true)
        assertTrue(s.active)
    }

    /** 手动开着又在无痕页面里：点一下两个都关 */
    @Test
    fun oneTapTurnsBothOff() {
        val s = PrivateMode.State(manual = true)
        s.onField(chrome, true)
        s.toggle()
        assertFalse(s.active)
        s.onField("a", false)
        assertFalse(s.active)
    }

    @Test
    fun autoSwitchOff() {
        val s = PrivateMode.State(auto = false)
        s.onField(chrome, true)
        assertFalse(s.active)
        s.toggle()
        assertTrue(s.manual)
        s.toggle()
        assertFalse(s.active)
    }

    /** 开着时复制的、截的，关掉以后、键盘重启以后都不补记 */
    @Test
    fun remembersWhenItWasOn() {
        val s = PrivateMode.State()
        s.toggle(); s.mark(10_000)
        assertTrue(s.covers(12_000))
        assertFalse(s.covers(5_000))
        // 开着的时候被杀掉
        val killed = PrivateMode.State(periods = s.periods(13_000))
        assertTrue(killed.covers(12_000))
        s.toggle(); s.mark(20_000)
        assertTrue(s.covers(12_000))
        assertFalse(s.covers(20_500))
        val back = PrivateMode.State(periods = s.periods(30_000))
        assertTrue(back.covers(20_000))
        assertFalse(back.covers(25_000))
        assertEquals("", PrivateMode.State(periods = "乱,1-").periods(0))
        repeat(100) { back.toggle(); back.mark(100_000L + it * 10_000) }
        assertTrue(back.periods(0).split(',').size <= PrivateMode.State.KEEP + 1)
    }

    @Test
    fun hooksOnlyWhereNeeded() {
        val fresh = PrivateMode.hook("")!!
        assertTrue(fresh.contains("\npatch:\n  ${PrivateMode.ENGINE_LINE}\n"))
        assertNull(PrivateMode.hook(fresh))
        assertNull(PrivateMode.hook("patch:\n  engine/processors/@before 0: lua_processor@*ifb_forget\n"))
        assertEquals("patch:\n  menu/page_size: 9\n  ${PrivateMode.ENGINE_LINE}\n", PrivateMode.hook("patch:\n  menu/page_size: 9\n"))
        // 不是常规写法的不碰
        assertNull(PrivateMode.hook("__patch:\n  a: 1\n"))
        assertNull(PrivateMode.hook("patch: { a: 1 }\n"))
    }
}
