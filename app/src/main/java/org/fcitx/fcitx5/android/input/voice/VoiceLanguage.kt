/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 语音识别跟着当前键盘的语言走。
 */
package org.fcitx.fcitx5.android.input.voice

import org.fcitx.fcitx5.android.ifboard.JapaneseDict
import org.fcitx.fcitx5.android.input.keyboard.KeyboardCatalog

fun voiceLanguageOf(uniqueName: String): String = when {
    uniqueName == JapaneseDict.IME -> "ja-JP"
    uniqueName == KeyboardCatalog.HANGUL_IME -> "ko-KR"
    uniqueName == KeyboardCatalog.TELEX_IME -> "vi-VN"
    uniqueName.startsWith("keyboard-") -> KeyboardCatalog.localeOf(uniqueName).toLanguageTag()
    else -> "zh-CN"
}
