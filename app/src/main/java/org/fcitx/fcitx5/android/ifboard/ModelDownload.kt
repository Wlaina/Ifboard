/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 下载模型文件：断点续传、自动重试、核对 SHA-256。
 */
package org.fcitx.fcitx5.android.ifboard

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

internal object ModelDownload {
    class NotFound : IllegalStateException("文件已经不在服务器上了")

    /**
     * 把 [url] 下载到 [target]。没下完的部分留在同名 .part 里，下次接着下。
     * [onProgress] 报告这个文件已经有多少字节。
     */
    suspend fun fetch(url: String, target: File, size: Long, sha256: String, onProgress: (Long) -> Unit) =
        withContext(Dispatchers.IO) {
            if (target.length() == size) return@withContext onProgress(size)
            val part = File(target.path + ".part")
            target.parentFile?.mkdirs()
            if (part.length() > size) part.delete()
            IfboardHttp.requireSpace(target.parentFile, size - part.length())
            var attempt = 0
            var last: Throwable? = null
            while (part.length() < size && attempt < 6) {
                coroutineContext.ensureActive()
                attempt++
                val before = part.length()
                try {
                    transfer(url, part, size, onProgress)
                } catch (e: Throwable) {
                    if (e is CancellationException || e is NotFound) throw e
                    last = e
                    Timber.w(e, "model transfer attempt $attempt failed at ${part.length()}/$size")
                    // 有进展就不算失败次数，网差时大文件也能慢慢下完
                    if (part.length() - before > 1024 * 1024) attempt = 0
                    delay(1200L * (attempt + 1))
                }
            }
            if (part.length() != size) error(last?.message ?: "连接中断")
            if (sha256(part) != sha256) {
                part.delete()
                error("文件校验没通过，已删掉，请重试")
            }
            target.delete()
            if (!part.renameTo(target)) error("无法保存文件")
        }

    private suspend fun transfer(url: String, part: File, size: Long, onProgress: (Long) -> Unit) {
        var done = part.length()
        val req = Request.Builder().url(url).apply { if (done > 0) header("Range", "bytes=$done-") }.build()
        IfboardSync.executeFriendly(IfboardHttp.download, req).use { resp ->
            if (resp.code == 404 || resp.code == 410 || resp.code == 403) throw NotFound()
            if (!resp.isSuccessful) error("下载失败（${resp.code}）")
            val append = done > 0 && resp.code == 206
            if (!append) done = 0
            val input = resp.body?.byteStream() ?: error("下载失败：没有内容")
            FileOutputStream(part, append).use { out ->
                val buf = ByteArray(128 * 1024)
                var shown = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (done > size) error("服务器给的文件大小不对")
                    if (done - shown >= 512 * 1024) {
                        shown = done
                        onProgress(done)
                    }
                }
            }
        }
        onProgress(done)
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s ->
            val buf = ByteArray(1 shl 18)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun mb(bytes: Long) = "%.0f MB".format(bytes / 1024.0 / 1024.0)
}
