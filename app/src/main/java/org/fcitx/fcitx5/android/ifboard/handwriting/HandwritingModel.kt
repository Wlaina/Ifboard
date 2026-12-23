/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard 手写：认字文件的下载和删除。
 *
 * 用的是百度 PaddleOCR 的 PP-OCRv6 小号识别模型（Apache-2.0），用户点了才下载，核对 SHA-256。
 * 先走国内能用的魔搭，不行再换 Hugging Face，两边是同一个文件。
 */
package org.fcitx.fcitx5.android.ifboard.handwriting

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ifboard.ModelDownload
import timber.log.Timber
import java.io.File

object HandwritingModel {
    const val SIZE = 21_159_378L
    private const val SHA256 = "5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634"
    private const val REPO = "PaddlePaddle/PP-OCRv6_small_rec_onnx"
    private val urls = listOf(
        "https://www.modelscope.cn/models/$REPO/resolve/master/inference.onnx",
        "https://huggingface.co/$REPO/resolve/b8f84f0b80c529de40b4fbb3544b84fa7233a513/inference.onnx"
    )

    sealed class State {
        data object Missing : State()
        data class Downloading(val done: Long) : State()
        data class Failed(val message: String) : State()
        data object Ready : State()
    }

    private val app get() = FcitxApplication.getInstance()
    val file get() = File(app.filesDir, "handwriting/ppocrv6-small-rec.onnx")

    private val _state by lazy { MutableStateFlow<State>(onDisk()) }
    val state: StateFlow<State> get() = _state
    val ready get() = _state.value == State.Ready
    private var job: Job? = null
    val busy get() = job?.isActive == true

    private fun onDisk() = if (file.length() == SIZE) State.Ready else State.Missing

    fun start() {
        if (busy || ready) return
        val old = job
        _state.value = State.Downloading(File(file.path + ".part").length())
        job = app.coroutineScope.launch {
            old?.join()
            try {
                fetch()
                _state.value = State.Ready
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "handwriting model failed")
                val why = e.message ?: e.javaClass.simpleName
                _state.value = State.Failed(why)
                Toast.makeText(app, "手写下载失败：$why", Toast.LENGTH_LONG).show()
            }
        }
    }

    private suspend fun fetch() {
        var last: Throwable? = null
        for (url in urls) try {
            return ModelDownload.fetch(url, file, SIZE, SHA256) { _state.value = State.Downloading(it) }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            Timber.w(e, "handwriting model: next mirror")
            last = e
        }
        throw last ?: IllegalStateException("没有可用的下载地址")
    }

    fun cancel() {
        job?.cancel()
        _state.value = onDisk()
    }

    fun delete() {
        val old = job
        old?.cancel()
        _state.value = State.Missing
        job = app.coroutineScope.launch(Dispatchers.IO) {
            runCatching { old?.join() }
            HandwritingEngine.release()
            file.delete()
            File(file.path + ".part").delete()
        }
    }

    val sizeText get() = ModelDownload.mb(SIZE)
    fun mb(bytes: Long) = ModelDownload.mb(bytes)
}
