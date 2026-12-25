/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateReminderTest {
    private val now = 1_800_000_000_000L
    private val day = 24 * 60 * 60 * 1000L

    @Test
    fun returningHomeDoesNotCheckAgain() {
        assertTrue(UpdateReminder.shouldCheck(0, now))
        assertFalse(UpdateReminder.shouldCheck(now, now + 5_000))
        assertTrue(UpdateReminder.shouldCheck(now, now + 60 * 60 * 1000L))
        assertTrue("时间往回调过", UpdateReminder.shouldCheck(now, now - day))
    }

    @Test
    fun dismissedVersionStaysQuietForThreeDays() {
        assertTrue(UpdateReminder.shouldRemind("1.7.2", null, 0, now))
        assertFalse(UpdateReminder.shouldRemind("1.7.2", "1.7.2", now, now + 1))
        assertFalse(UpdateReminder.shouldRemind("1.7.2", "1.7.2", now, now + 3 * day - 1))
        assertTrue(UpdateReminder.shouldRemind("1.7.2", "1.7.2", now, now + 3 * day))
        assertTrue("时间往回调过", UpdateReminder.shouldRemind("1.7.2", "1.7.2", now, now - 1))
    }

    @Test
    fun newerVersionIsRemindedAtOnce() {
        assertTrue(UpdateReminder.shouldRemind("1.7.3", "1.7.2", now, now + 1))
    }

    @Test
    fun releaseNotesShowLinkTextOnly() {
        assertEquals(
            "【1.7.2】\n这是对 1.6.2 的补充，见 #1。\n• 新功能",
            UpdateUi.formatReleaseNotes("## 1.7.2\n**这是对 [1.6.2](https://github.com/a/b/releases/tag/v1.6.2) 的补充**，见 [#1](https://github.com/a/b/issues/1)。\n- `新功能`")
        )
    }
}
