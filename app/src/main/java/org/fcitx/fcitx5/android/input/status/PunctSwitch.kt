/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 设置里的「打中文时用英文标点」。真正的开关在 Rime 里，键盘面板上也能点，两边看到的要一样。
 */
package org.fcitx.fcitx5.android.input.status

import org.fcitx.fcitx5.android.core.Action
import org.fcitx.fcitx5.android.data.prefs.AppPrefs

object PunctSwitch {
    private val prefs get() = AppPrefs.getInstance().internal

    /** 现在是不是英文标点（上次键盘出来时看到的，或者刚在设置里选的） */
    val english get() = prefs.punctEnglish.getValue()

    /** 在设置里改：引擎要等键盘出来才收得到，先记下 */
    fun set(on: Boolean) {
        prefs.punctEnglish.setValue(on)
        prefs.punctPending.setValue(true)
    }

    /** 引擎告诉键盘各个开关的状态时调用。[toggle] 按编号翻转一个开关 */
    fun onStatus(actions: Array<Action>, toggle: (Int) -> Unit) {
        val action = actions.firstOrNull { RimeSwitch.isRime(it.name) && it.name.endsWith("-ascii_punct") } ?: return
        if (action.shortText.isBlank()) return
        val now = RimeSwitch.lookOf(action.name, action.shortText)?.active ?: return
        if (prefs.punctPending.getValue()) {
            prefs.punctPending.setValue(false)
            if (now != english) {
                toggle(action.id)
                return
            }
        }
        if (now != english) prefs.punctEnglish.setValue(now)
    }
}
