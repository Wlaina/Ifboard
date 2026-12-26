/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写：在手机上认字，笔迹不离开手机。
 */
package org.fcitx.fcitx5.android.ifboard.handwriting

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.FcitxApplication
import timber.log.Timber
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext

object HandwritingEngine {
    /** 这么久没写字就把约 50 MB 内存还给手机 */
    private const val RELEASE_AFTER_MS = 90_000L
    private const val TOP = 12
    private const val MIN_WIDTH = 320
    private const val MAX_CANDIDATES = 10

    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "ifb-handwriting").apply { isDaemon = true } }
        .asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + thread)
    private var idle: Job? = null

    // 下面这些只在 thread 上碰
    private var handle = 0L
    private var chars: List<String> = emptyList()

    /** 这个安装包带没带运行库 */
    val supported: Boolean by lazy {
        runCatching { System.loadLibrary("onnxruntime"); System.loadLibrary("ifbhw") }
            .onFailure { Timber.w(it, "handwriting not supported") }.isSuccess
    }

    private fun load(): Boolean {
        if (handle != 0L) return true
        if (!supported || !HandwritingModel.ready) return false
        val app = FcitxApplication.getInstance()
        if (chars.isEmpty()) {
            // 0 号是「没有字」，最后一个是空格，都不在字表里
            chars = listOf("") + app.assets.open("handwriting_chars.txt").bufferedReader().readText().split('\n') + " "
        }
        handle = nativeOpen(HandwritingModel.file.path, 2)
        if (handle == 0L) Timber.w("handwriting model could not be opened")
        return handle != 0L
    }

    /** 打开手写时先加载好，第一个字就不用等 */
    fun preload() {
        scope.launch { load() }
        touch()
    }

    private fun touch() {
        idle?.cancel()
        idle = scope.launch {
            delay(RELEASE_AFTER_MS)
            close()
        }
    }

    private fun close() {
        if (handle != 0L) nativeClose(handle)
        handle = 0L
    }

    suspend fun release() = withContext(thread) { close() }

    fun onLowMemory() {
        scope.launch { close() }
    }

    private class Result(val steps: InkText.Steps) {
        val confidence = InkText.confidence(steps)
        val readings by lazy { InkText.decode(steps, MAX_CANDIDATES) { chars.getOrElse(it) { "" } } }
    }

    private fun run(ink: List<Stroke>, minHeight: Float): Result? {
        val r = Ink.raster(ink, minHeight)
        val raw = nativeRun(handle, r.gray, r.width, MIN_WIDTH, TOP) ?: return null
        return Result(InkText.Steps(TOP, raw))
    }

    @Volatile
    var recognizing: Boolean = false
        private set

    /**
     * 认出 [ink] 写的是什么，最可能的排前面；认不出来就是空的。
     * @param minHeight 一般的字大概有多高（像素），见 [Ink.raster]
     */
    suspend fun recognize(ink: List<Stroke>, minHeight: Float): List<String> = withContext(thread) {
        if (ink.isEmpty() || !load()) return@withContext emptyList()
        recognizing = true
        try {
            touch()
            InkText.tidy(read(ink, minHeight, 3)?.first.orEmpty()).take(MAX_CANDIDATES)
        } finally {
            recognizing = false
        }
    }

    private suspend fun read(ink: List<Stroke>, minHeight: Float, lines: Int): Pair<List<String>, Double>? {
        coroutineContext.ensureActive()
        val whole = run(ink, minHeight) ?: return null
        val at = if (lines > 1) Ink.lineBreak(ink) else null
        if (at != null) {
            val a = run(ink.subList(0, at), minHeight)
            val b = read(ink.subList(at, ink.size), minHeight, lines - 1)
            if (a != null && b != null && a.readings.isNotEmpty() && b.first.isNotEmpty()) {
                val n = a.readings[0].text.length
                val m = b.first[0].length
                val c = (a.confidence * n + b.second * m) / (n + m)
                if (c > whole.confidence + .02) {
                    val head = a.readings.map { it.text }
                    return (b.first.map { head[0] + it } + head.drop(1).map { it + b.first[0] }).distinct() to c
                }
            }
        }
        return whole.readings.map { it.text } to whole.confidence
    }

    private external fun nativeOpen(path: String, threads: Int): Long
    private external fun nativeRun(handle: Long, gray: FloatArray, width: Int, padded: Int, top: Int): FloatArray?
    private external fun nativeClose(handle: Long)
}
