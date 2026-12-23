/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input

import org.fcitx.fcitx5.android.input.inline.VoiceBarRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceBarRowTest {
    private val start = 44
    private val end = 52
    private val gap = 8

    @Test
    fun listeningIsCenteredHoweverLongTheChip() {
        for (width in intArrayOf(320, 360, 400, 480, 800, 1280)) {
            val sample = 80
            for (shift in intArrayOf(-22, 0, 22)) { // 横屏让开摄像头时，正中间会偏一点
                val center = width / 2 + shift
                val from = start + VoiceBarRow.chipRoom(center, sample, start, gap) + gap // 标签用到最宽
                assertEquals(center - sample / 2, VoiceBarRow.textLeft(width, center, sample, from, end))
            }
        }
    }

    @Test
    fun longSpeechNeverCoversChipOrMic() {
        val from = 150
        for (text in 0..158) {
            val x = VoiceBarRow.textLeft(360, 180, text, from, end)
            assertTrue(x >= from && x + text <= 360 - end)
        }
        // 没有标签时，长句也先居中
        assertEquals(80, VoiceBarRow.textLeft(360, 180, 200, start, end))
    }
}
