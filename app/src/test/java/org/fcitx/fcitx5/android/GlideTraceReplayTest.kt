/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: replay real glide gestures recorded on a phone (GlideTrace) through the decoder.
 * IFB_TRACES=<path to glide_traces.jsonl>, needs the staged rime-data (ifboard/stage-data.sh).
 * Optional IFB_EXPECT="ufle,ugle" marks which codes count as correct for the summary.
 */
package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.input.keyboard.GlideTyping
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class GlideTraceReplayTest {
    private val dataDir = File("src/main/assets/usr/share/rime-data")

    /**
     * 真实轨迹 + 期望编码（IFB_TRUTH：每行「序号 编码1,编码2」，与 IFB_TRACES 的行号对应），
     * 对 IFB_SWEEP="count:pos,..." 里的每组拐点权重统计首选正确数
     */
    @Test
    fun sweep() {
        val path = System.getenv("IFB_TRACES"); val truthPath = System.getenv("IFB_TRUTH")
        assumeTrue(path != null && truthPath != null && System.getenv("IFB_SWEEP") != null && File(dataDir, "cn_dicts/base.dict.yaml").exists())
        val truth = File(truthPath!!).readLines().filter { it.isNotBlank() }.associate { l ->
            val (i, c) = l.trim().split(Regex("\\s+")); i.toInt() to c.split(',').toSet()
        }
        val lines = File(path!!).readLines().filter { it.isNotBlank() }
        val base = GlideTyping.w.copy()
        for (spec in System.getenv("IFB_SWEEP")!!.split(',')) {
            val p = spec.split(':').map { it.toFloat() }
            GlideTyping.w = base.copy().also { it.turnCount = p[0]; it.turnPos = p[1]; if (p.size > 2) it.free = p[2]; if (p.size > 3) it.turnDeg = p[3]; if (p.size > 4) it.literal = p[4] }
            var ok = 0; var tot = 0; val bad = ArrayList<String>()
            lines.forEachIndexed { idx, line ->
                val want = truth[idx] ?: return@forEachIndexed
                val (mode, g, xy) = parse(line)
                val res = GlideTyping.decode(xy, xy.size / 2, g, mode, limit = 3)
                tot++
                if (res.firstOrNull()?.code in want) ok++ else bad.add("#$idx->${res.firstOrNull()?.code}")
            }
            println("[sweep] ${spec} top1=$ok/$tot  ${bad.joinToString(" ")}")
        }
        GlideTyping.w = base
    }

    private fun parse(line: String): Triple<GlideTyping.Mode, GlideTyping.Geometry, FloatArray> {
        val o = Json.parseToJsonElement(line).jsonObject
        val mode = GlideTyping.Mode.valueOf(o["mode"]!!.jsonPrimitive.content)
        if (!GlideTyping.isReady(mode)) GlideTyping.loadBlocking(mode) { File(dataDir, it).inputStream() }
        fun fa(k: String) = o[k]!!.jsonArray.let { a -> FloatArray(a.size) { a[it].jsonPrimitive.float } }
        val pres = o["present"]!!.jsonArray.let { a -> BooleanArray(a.size) { a[it].jsonPrimitive.boolean } }
        val g = GlideTyping.Geometry(fa("cx"), fa("cy"), pres, o["keyW"]!!.jsonPrimitive.float, o["keyH"]!!.jsonPrimitive.float)
        return Triple(mode, g, fa("xy"))
    }

    @Test
    fun replay() {
        val path = System.getenv("IFB_TRACES")
        assumeTrue(path != null && File(path).exists() && File(dataDir, "cn_dicts/base.dict.yaml").exists())
        System.getenv("IFB_W")?.split(':')?.map { it.toFloat() }?.let { v ->
            GlideTyping.w = GlideTyping.w.copy().also { it.turnCount = v[0]; it.turnPos = v[1]; it.free = v[2] }
        }
        val only = System.getenv("IFB_ONLY")?.split(',')?.map { it.toInt() }?.toSet()
        val expect = System.getenv("IFB_EXPECT")?.split(',')?.map { it.trim() }?.toSet().orEmpty()
        var ok = 0; var tot = 0
        File(path!!).readLines().filter { it.isNotBlank() }.forEachIndexed { idx, line ->
            if (only != null && idx !in only) return@forEachIndexed
            val o = Json.parseToJsonElement(line).jsonObject
            val mode = GlideTyping.Mode.valueOf(o["mode"]!!.jsonPrimitive.content)
            if (!GlideTyping.isReady(mode)) GlideTyping.loadBlocking(mode) { File(dataDir, it).inputStream() }
            fun fa(k: String) = o[k]!!.jsonArray.let { a -> FloatArray(a.size) { a[it].jsonPrimitive.float } }
            val pres = o["present"]!!.jsonArray.let { a -> BooleanArray(a.size) { a[it].jsonPrimitive.boolean } }
            val g = GlideTyping.Geometry(fa("cx"), fa("cy"), pres, o["keyW"]!!.jsonPrimitive.float, o["keyH"]!!.jsonPrimitive.float)
            val xy = fa("xy")
            val n = xy.size / 2
            val res = GlideTyping.decode(xy, n, g, mode, limit = 8)
            val dev = o["res"]!!.jsonArray.joinToString(" ") { it.jsonArray[0].jsonPrimitive.content }
            val keysSeen = GlideTyping.debugKeysAlong(xy, n, g)
            val turns = GlideTyping.debugTurns(xy, n, g)
            tot++
            val top = res.firstOrNull()?.code
            if (top != null && top in expect) ok++
            println("[trace#$idx] $mode n=$n keys=$keysSeen turns=$turns")
            println("[trace#$idx]   device: $dev")
            println("[trace#$idx]   now:    " + res.joinToString(" ") { "${it.code}(${it.output}) ${"%.2f".format(it.score)}" })
        }
        if (expect.isNotEmpty()) println("[trace] top1 in $expect: $ok/$tot")
        System.getenv("IFB_PRIOR")?.split(',')?.forEach { c ->
            val d = GlideTyping.dictFor(GlideTyping.Mode.Flypy) ?: return@forEach
            val i = d.codeToIdx?.get(c)
            println("[prior] $c -> ${i?.let { d.outputs[it] }} ${i?.let { d.freq[it] }}")
        }
    }
}
