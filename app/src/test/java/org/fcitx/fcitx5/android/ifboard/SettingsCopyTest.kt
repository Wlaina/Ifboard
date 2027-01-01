/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.fcitx.fcitx5.android.ui.main.settings.category.SettingsSearchCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketException
import java.net.SocketTimeoutException

class SettingsCopyTest {
    @Test
    fun legacyLabelsStillResolveToTheSameSettings() {
        val entries = SettingsSearchCatalog.allItems
        for ((key, oldTitle) in mapOf(
            "ifb_sync_scope" to "哪些会同步",
            "ifb_open_transfer" to "发送文件与收发记录",
            "ifb_preedit_inline" to "拼音写在输入框里",
            "ifb_symbol_page_chinese" to "打中文时 ?123 页出中文标点"
        )) {
            assertTrue(oldTitle, entries.any { it.targetKey == key && oldTitle in it.searchBlob })
        }
        assertTrue(entries.all { it.title.isNotBlank() && it.title != it.subtitle })
    }

    @Test
    fun networkErrorsDoNotExposeRawMessages() {
        assertEquals("连接已中断，请重试", IfboardSync.friendly(SocketException("Connection reset")))
        assertEquals("连接超时，请稍后再试", IfboardSync.friendly(SocketTimeoutException()))
    }
}
