/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 让语音认识用户常用的词（人名、术语、自己加的词）。词只在手机上用，不上传。
 */
package org.fcitx.fcitx5.android.ifboard.voice

import android.content.Context
import org.fcitx.fcitx5.android.ifboard.ChineseUserDict
import org.fcitx.fcitx5.android.ifboard.WordLearner
import timber.log.Timber
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object VoiceHotwords {
    const val PREF = "ifb_voice_hotwords"
    private const val MAX_CHINESE = 300
    private const val MAX_ENGLISH = 100
    private const val MIN_COUNT = 2

    /** 给识别器用的两个文件：热词表和分词表；没有可用的词时返回 null */
    fun prepare(ctx: Context, model: VoiceModel.Files): Pair<File, File>? = try {
        val bpe = model.bpe
        if (bpe == null) null else {
            val dir = File(ctx.cacheDir, "voice").apply { mkdirs() }
            val vocab = File(model.tokens.parentFile, "bpe.vocab")
            if (vocab.length() == 0L) vocab.writeText(vocabText(bpe.readBytes()))
            val tokens = model.tokens.useLines { l -> l.map { it.substringBefore(' ') }.toHashSet() }
            val lines = lines(
                ChineseUserDict.list(ctx).asSequence().filter { it.count >= MIN_COUNT }.map { it.text },
                WordLearner.listLearned(ctx).asSequence().filter { it.count >= MIN_COUNT }.map { it.word },
                tokens
            )
            if (lines.isEmpty()) null
            else File(dir, "hotwords.txt").apply { writeText(lines.joinToString("\n", postfix = "\n")) } to vocab
        }
    } catch (e: Exception) {
        Timber.w(e, "voice hotwords skipped")
        null
    }

    /**
     * 每行一个词，汉字之间用空格隔开。识别库只要遇到一个编不进去的字就会作废整张表，
     * 所以模型不认识的字、数字和符号都先去掉。
     */
    fun lines(chinese: Sequence<String>, english: Sequence<String>, tokens: Set<String>): List<String> {
        val zh = chinese
            .filter { w -> w.length in 2..8 && w.all { it in '\u4e00'..'\u9fff' && "▁$it" in tokens } }
            .take(MAX_CHINESE).map { it.toList().joinToString(" ") }
        val en = english
            .filter { w -> w.length in 3..24 && w.all { it in 'a'..'z' || it in 'A'..'Z' } }
            .take(MAX_ENGLISH)
        return (zh + en).distinct().toList()
    }

    /** 从 sentencepiece 的 bpe.model（protobuf）里取出「片段 分数」表，识别库要的是这种文本格式 */
    fun vocabText(model: ByteArray): String {
        val out = StringBuilder()
        val b = ByteBuffer.wrap(model).order(ByteOrder.LITTLE_ENDIAN)
        while (b.hasRemaining()) {
            val key = varint(b)
            if (key == 10) { // ModelProto.pieces
                val end = varint(b).let { it + b.position() }
                var piece = ""
                var score = 0f
                while (b.position() < end) {
                    when (val k = varint(b)) {
                        10 -> piece = ByteArray(varint(b)).also { b.get(it) }.toString(Charsets.UTF_8)
                        21 -> score = b.float
                        else -> skip(b, k)
                    }
                }
                out.append(piece).append('\t').append(score).append('\n')
            } else skip(b, key)
        }
        return out.toString()
    }

    private fun varint(b: ByteBuffer): Int {
        var r = 0L
        var shift = 0
        while (true) {
            val c = b.get().toInt()
            r = r or ((c and 0x7f).toLong() shl shift)
            if (c >= 0) return r.toInt()
            shift += 7
        }
    }

    private fun skip(b: ByteBuffer, key: Int) {
        val n = when (key and 7) {
            0 -> { varint(b); 0 }
            1 -> 8
            2 -> varint(b)
            5 -> 4
            else -> error("bad bpe.model")
        }
        b.position(b.position() + n)
    }
}
