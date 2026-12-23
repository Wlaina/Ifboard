/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写的设置。
 */
package org.fcitx.fcitx5.android.ifboard.handwriting

import android.os.Build
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.data.prefs.AppPrefs

object HandwritingPrefs {
    private val kb get() = AppPrefs.getInstance().keyboard

    /** 上次收起键盘时停在手写面板上。只在输入法运行期间记着 */
    var lastUsed = false

    /** 换输入框、重新弹出键盘时继续用手写，点返回键才回到字母键盘 */
    val shouldStay get() = lastUsed && kb.handwritingStay.getValue() && HandwritingModel.ready

    /** 系统从安卓 14 起才会把手写笔的笔迹交给输入法 */
    val stylusSupported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /** 停笔多久算写完一段，毫秒 */
    val pause get() = kb.handwritingPause.getValue().toLong()

    /** 笔画粗细，1 是默认 */
    val pen get() = kb.handwritingPen.getValue() / 100f

    val autoSpace get() = kb.handwritingSpace.getValue()
    val stylus get() = kb.handwritingStylus.getValue()
    val gestures get() = kb.handwritingScribble.getValue()
    val penBar get() = kb.handwritingPenBar.getValue()

    /** 「在这里写字」这类话只在测试版里显示 */
    val showHints = "test" in BuildConfig.VERSION_NAME
}
