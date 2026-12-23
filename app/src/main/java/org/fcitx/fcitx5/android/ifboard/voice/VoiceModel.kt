/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 离线语音模型的下载、校验、解压和删除。
 *
 * 模型不在安装包里，用户点了才从 sherpa-onnx 官方发布页下载，核对 SHA-256 后解压到应用私有目录：
 *   https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models
 */
package org.fcitx.fcitx5.android.ifboard.voice

import android.content.Context
import android.os.PowerManager
import android.widget.Toast
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ifboard.IfboardHttp
import org.fcitx.fcitx5.android.ifboard.ModelDownload
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream

/** 一个可下载的识别模型。[label] 用在提示文字里 */
open class VoiceModel(val label: String, private val name: String, val SIZE: Long, private val sha256: String) {
    private val url get() = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$name.tar.bz2"

    sealed class State {
        data object Idle : State()
        data class Downloading(val done: Long, val total: Long) : State()
        data object Unpacking : State()
        data class Failed(val message: String) : State()
        data object Done : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var job: Job? = null
    val busy get() = job?.isActive == true

    private fun root(ctx: Context) = File(ctx.filesDir, "offline_voice")
    fun dir(ctx: Context) = File(root(ctx), name)
    private fun archive(ctx: Context) = File(root(ctx), "$name.tar.bz2")
    private fun staging(ctx: Context) = File(root(ctx), "$name.staging")

    @Volatile
    private var installedCache: Boolean? = null

    /** 模型文件齐全（编码器 / 解码器 / 连接器 / 词表） */
    fun installed(ctx: Context): Boolean =
        installedCache ?: (files(ctx) != null).also { installedCache = it }

    internal fun installedCachedOrNull(): Boolean? = installedCache

    class Files(val encoder: File, val decoder: File, val joiner: File, val tokens: File, val bpe: File?)

    /** 按文件名找出各部分（优先 int8 量化版），不依赖压缩包里的具体命名 */
    fun files(ctx: Context): Files? {
        val all = dir(ctx).listFiles()?.filter { it.isFile } ?: return null
        fun pick(key: String) = all.filter { it.name.endsWith(".onnx") && it.name.contains(key) }
            .sortedByDescending { it.name.contains("int8") }.firstOrNull()
        val tokens = all.firstOrNull { it.name == "tokens.txt" } ?: return null
        return Files(
            pick("encoder") ?: return null, pick("decoder") ?: return null, pick("joiner") ?: return null,
            tokens, all.firstOrNull { it.name == "bpe.model" }
        )
    }

    fun sizeOnDisk(ctx: Context): Long = dir(ctx).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun start(ctx: Context) {
        if (busy) return
        val app = ctx.applicationContext
        val old = job
        val part = File(archive(app).path + ".part")
        _state.value = State.Downloading(part.length(), SIZE)
        job = FcitxApplication.getInstance().coroutineScope.launch {
            // 取消后马上重来时等上一次停手，免得两边同时写一个文件
            old?.join()
            val wakeLock = runCatching {
                (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ifboard:voice_dl")
                    ?.apply { setReferenceCounted(false); acquire(30 * 60_000L) }
            }.getOrNull()
            try {
                install(app)
                _state.value = State.Done
                Toast.makeText(app, "${label}已就绪", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "voice model $name failed")
                val why = e.message ?: e.javaClass.simpleName
                _state.value = State.Failed(why)
                Toast.makeText(app, "${label}下载失败：$why", Toast.LENGTH_LONG).show()
            } finally {
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
            }
        }
    }

    fun cancel() {
        job?.cancel()
        _state.value = State.Idle
    }

    fun delete(ctx: Context) {
        val app = ctx.applicationContext
        val old = job
        old?.cancel()
        installedCache = false
        _state.value = State.Idle
        OfflineAsr.stop()
        // 一百多兆要删一会儿，放到后台；先等下载停手、识别引擎放开文件
        job = FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.IO) {
            runCatching { old?.join() }
            OfflineAsr.release()
            dir(app).deleteRecursively()
            staging(app).deleteRecursively()
            File(archive(app).path + ".part").delete()
            archive(app).delete()
            installedCache = false
        }
    }

    private suspend fun install(ctx: Context) = withContext(Dispatchers.IO) {
        val root = root(ctx).apply { mkdirs() }
        val tar = archive(ctx)
        // 压缩包 + 解压后的模型，大约需要两倍空间
        IfboardHttp.requireSpace(root, SIZE * 3 - File(tar.path + ".part").length() - tar.length())
        ModelDownload.fetch(url, tar, SIZE, sha256) { _state.value = State.Downloading(it, SIZE) }
        _state.value = State.Unpacking
        val staging = staging(ctx).apply { deleteRecursively(); mkdirs() }
        try {
            TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(tar.inputStream(), 1 shl 16))).use { t ->
                while (true) {
                    val e = t.nextEntry ?: break
                    coroutineContext.ensureActive()
                    if (e.isDirectory) continue
                    // 只取识别要用的文件（跳过示例音频等），且只用文件名本身，避免压缩包里的路径越界
                    val n = e.name.substringAfterLast('/')
                    if (n.startsWith(".") || !(n.endsWith(".onnx") || n == "tokens.txt" || n == "bpe.model")) continue
                    FileOutputStream(File(staging, n)).use { out -> t.copyTo(out, 1 shl 16) }
                }
            }
            val target = dir(ctx)
            target.deleteRecursively()
            if (!staging.renameTo(target)) error("无法保存模型文件")
        } catch (e: Throwable) {
            staging.deleteRecursively()
            throw e
        }
        tar.delete()
        installedCache = files(ctx) != null
        if (installedCache != true) error("压缩包里缺少模型文件")
    }

    fun mb(bytes: Long) = ModelDownload.mb(bytes)
}

/** 边说边出字用的流式模型 */
object OfflineVoiceModel : VoiceModel(
    "离线语音", "sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05",
    133_895_136L, "fa5f63d618e5a01526e275a358bb7772e403f84808a4769fba52cffd8160bf74"
) {
    /** 偏好：有模型时是否用离线识别（默认是） */
    const val PREF_ENABLED = "ifb_offline_voice"

    fun enabled(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_ENABLED, true)

    fun setEnabled(ctx: Context, on: Boolean) =
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putBoolean(PREF_ENABLED, on).apply()

    /** 离线识别能否使用：已下载且开启 */
    fun usable(ctx: Context) = enabled(ctx) && installed(ctx)
}

/**
 * 说完一句后整句重听一遍用的模型。能看到整句话，比边听边猜准得多：
 * 自测 120 句（混说 70、中文 30、英文 20）错误率从 13.4% 降到 9.8%。
 */
object PreciseVoiceModel : VoiceModel(
    "精准识别", "sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03",
    136_396_739L, "5d02c36d7b44e886b7c8f0d8e051f8713acab96c264bb6ef9e718be39a6a2224"
)
