// SPDX-License-Identifier: LGPL-2.1-or-later
package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.*
import org.junit.Test

class T9CompositionTest {
    private val t9 = T9Composition()

    @Test fun unlockAllBeforeDeleting() {
        "64426".forEach(t9::append)
        t9.lock(2)
        assertEquals("426", t9.pending)
        t9.lock(3)
        assertEquals("", t9.pending)
        assertEquals("64426", t9.backspace())
        assertEquals("64426", t9.pending)
        assertNull(t9.backspace())
        assertEquals("6442", t9.pending)
    }

    @Test fun committedPrefixIsNotRestored() {
        "64426".forEach(t9::append)
        t9.lock(2)
        t9.syncPreedit("你 hao")
        assertNull(t9.backspace())
        t9.syncPreedit("你 ha")
        assertEquals("42", t9.pending)
    }

    @Test fun clearAndReopenAfterSelection() {
        "64426".forEach(t9::append)
        t9.lock(2)
        t9.clear()
        assertNull(t9.backspace())
        assertTrue(t9.syncPreedit("ni'hao"))
        assertEquals("64426", t9.pending)
        t9.clear()
        assertFalse(t9.syncPreedit("ni"))
        assertEquals("", t9.pending)
    }

    @Test fun editedPrefixAndNewDigits() {
        "64426".forEach(t9::append)
        t9.edit(3, 0)
        t9.append('2')
        assertEquals("4262", t9.pending)
        assertEquals("644262", t9.backspace())
        t9.clear()
        assertNull(t9.backspace())
        assertEquals("", t9.pending)
    }
}
