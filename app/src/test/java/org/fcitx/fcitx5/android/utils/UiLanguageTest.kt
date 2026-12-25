/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Ifboard Contributors
 */
package org.fcitx.fcitx5.android.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class UiLanguageTest {
    @Test
    fun onlySimplifiedChineseIsLeftAlone() {
        val same = listOf("zh-CN", "zh-Hans-CN", "zh-Hans-HK", "zh-SG", "zh")
        val change = listOf("en-US", "zh-TW", "zh-HK", "zh-Hant-TW", "zh-Hant-CN", "ja-JP")
        assertEquals(same, (same + change).filter { UiLanguage.isSimplified(Locale.forLanguageTag(it)) })
    }
}
