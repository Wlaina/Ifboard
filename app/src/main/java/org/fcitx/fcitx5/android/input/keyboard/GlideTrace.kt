/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: optional recorder of real glide gestures, for tuning the decoder offline.
 *
 * Off unless the file "glide_trace_on" exists in the app's external files dir
 * (/sdcard/Android/data/<pkg>/files/), which only adb can create. Each gesture is appended
 * to glide_traces.jsonl there: mode, key geometry, the raw points and the decoded results.
 * Nothing leaves the device.
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.util.concurrent.Executors

object GlideTrace {
    private const val MARKER = "glide_trace_on"
    private const val FILE = "glide_traces.jsonl"
    private const val MAX_BYTES = 4L shl 20
    private val io = Executors.newSingleThreadExecutor { Thread(it, "glide-trace").apply { isDaemon = true } }

    fun record(
        context: Context,
        mode: GlideTyping.Mode,
        xy: FloatArray,
        n: Int,
        g: GlideTyping.Geometry,
        results: List<GlideTyping.Result>
    ) {
        val dir = context.getExternalFilesDir(null) ?: return
        io.execute {
            runCatching {
                if (!File(dir, MARKER).exists()) return@execute
                val o = JSONObject()
                o.put("t", System.currentTimeMillis())
                o.put("mode", mode.name)
                o.put("keyW", g.keyW.toDouble()); o.put("keyH", g.keyH.toDouble())
                o.put("cx", JSONArray().apply { g.cx.forEach { put(it.toDouble()) } })
                o.put("cy", JSONArray().apply { g.cy.forEach { put(it.toDouble()) } })
                o.put("present", JSONArray().apply { g.present.forEach { put(it) } })
                o.put("xy", JSONArray().apply { for (i in 0 until 2 * n) put(Math.round(xy[i] * 10) / 10.0) })
                o.put("res", JSONArray().apply {
                    results.forEach { put(JSONArray().put(it.code).put(it.output).put(it.score.toDouble())) }
                })
                val f = File(dir, FILE)
                if (f.length() > MAX_BYTES) f.renameTo(File(dir, "$FILE.old"))
                f.appendText(o.toString() + "\n")
            }.onFailure { Timber.w(it, "glide trace") }
        }
    }
}
