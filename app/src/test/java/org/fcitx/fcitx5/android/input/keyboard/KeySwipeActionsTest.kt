/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeySwipeActionsTest {
    @Test
    fun roundTripKeepsCommandsAndText() {
        val map = mapOf(
            'a' to KeySwipeBinding.Command(KeySwipeCommand.SelectAll),
            'm' to KeySwipeBinding.Text("第一行\n第二行 C:\\new = x"),
            'z' to KeySwipeBinding.Text("text:a=b")
        )
        assertEquals(map, KeySwipeActions.parse(KeySwipeActions.serialize(map)))
    }

    @Test
    fun unknownOrBrokenLinesFallBackToDefault() {
        val parsed = KeySwipeActions.parse("a=future_action\n\nb\n1=copy\nc=text:\nd=copy")
        assertEquals(mapOf('d' to KeySwipeBinding.Command(KeySwipeCommand.Copy)), parsed)
        assertTrue(KeySwipeActions.parse("").isEmpty())
    }

    @Test
    fun upSwipesAreKeptApartFromOldOnes() {
        val main = mapOf('a' to KeySwipeBinding.Command(KeySwipeCommand.SelectAll))
        val up = mapOf('a' to KeySwipeBinding.Text("^=x"), 'q' to KeySwipeBinding.Command(KeySwipeCommand.Copy))
        val raw = KeySwipeActions.serialize(main, up)
        assertEquals(main, KeySwipeActions.parse(raw))
        assertEquals(up, KeySwipeActions.parse(raw, up = true))
        // 旧版存下的没有上滑
        assertTrue(KeySwipeActions.parse("a=copy", up = true).isEmpty())
    }

    @Test
    fun keysWithoutActionCanDoNothing() {
        val none = KeySwipeBinding.Command(KeySwipeCommand.None)
        assertEquals(null, KeySwipeActions.resolve(null, silent = false))
        assertEquals(none, KeySwipeActions.resolve(null, silent = true))
        val text = KeySwipeBinding.Text("x")
        assertEquals(text, KeySwipeActions.resolve(text, silent = true))
        assertEquals(mapOf('g' to none), KeySwipeActions.parse("g=none"))
    }

    @Test
    fun commandIdsAreUnique() {
        assertEquals(KeySwipeCommand.entries.size, KeySwipeCommand.entries.map { it.id }.toSet().size)
    }
}
