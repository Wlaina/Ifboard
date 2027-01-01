/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.pinyin

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.data.DataManager
import org.fcitx.fcitx5.android.data.pinyin.dict.BuiltinDictionary
import org.fcitx.fcitx5.android.data.pinyin.dict.LibIMEDictionary
import org.fcitx.fcitx5.android.data.pinyin.dict.PinyinDictionary
import org.fcitx.fcitx5.android.ifboard.UserDictCatalog
import org.fcitx.fcitx5.android.ifboard.UserDictText
import org.fcitx.fcitx5.android.ifboard.UserDicts
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.errorArg
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

object PinyinDictManager {

    data class ImportResult(val dict: LibIMEDictionary, val report: UserDictText.Report)

    private val tempSeq = AtomicLong(0L)

    private val pinyinDicDir = File(
        appContext.getExternalFilesDir(null)!!, "data/pinyin/dictionaries"
    ).also { it.mkdirs() }

    val userDictDir: File get() = pinyinDicDir

    private val builtinPinyinDictDir = File(
        DataManager.dataDir, "usr/share/fcitx5/pinyin/dictionaries"
    )

    private val nativeDir = File(appContext.applicationInfo.nativeLibraryDir)

    private val scel2org5 by lazy { File(nativeDir, scel2org5Name) }

    fun listDictionaries(): List<PinyinDictionary> {
        val builtin = mutableListOf<PinyinDictionary>()
        builtinPinyinDictDir.listFiles()?.forEach {
            if (it.extension == PinyinDictionary.Type.LibIME.ext) {
                builtin.add(BuiltinDictionary(it))
            }
        }
        builtin.sortBy { it.name }
        val user = mutableListOf<PinyinDictionary>()
        pinyinDicDir.listFiles()?.forEach {
            PinyinDictionary.new(it)?.let { dict ->
                if (dict is LibIMEDictionary) {
                    user.add(dict)
                }
            }
        }
        user.sortBy { it.name }
        return builtin + user
    }

    private val YAML = listOf(".dict.yaml", ".yaml", ".yml")

    /** 去掉扩展名的词库名 */
    fun nameOf(fileName: String): String =
        YAML.firstOrNull { fileName.endsWith(it, ignoreCase = true) }?.let { fileName.dropLast(it.length) }
            ?: fileName.substringBeforeLast('.')

    private fun isText(fileName: String) =
        (YAML + listOf(".txt", ".ini")).any { fileName.endsWith(it, ignoreCase = true) }

    /** 能导入的文件：搜狗 .scel、libime .dict，和各种文本词库 */
    fun isSupported(fileName: String) = PinyinDictionary.Type.fromFileName(fileName) != null || isText(fileName)

    fun isZip(fileName: String) = fileName.endsWith(".zip", ignoreCase = true)

    fun isImportable(fileName: String) = isSupported(fileName) || isZip(fileName)

    /** 覆盖导入前清理旧的启用/停用文件与自定义编码，避免同名词库出现两份 */
    private fun removeExistingFiles(entryName: String) {
        val ext = PinyinDictionary.Type.LibIME.ext
        File(pinyinDicDir, "$entryName.$ext").delete()
        File(pinyinDicDir, "$entryName.$ext.${LibIMEDictionary.DISABLE}").delete()
        File(pinyinDicDir, "$entryName.${UserDicts.CODES_EXT}").delete()
    }

    /** 删除用户词库及其自定义编码与元数据缓存 */
    fun deleteDictionary(dict: LibIMEDictionary) {
        UserDicts.codesOf(dict).delete()
        dict.file.delete()
        UserDicts.metaStore().remove(dict.name)
    }

    /** 文本词库各家写法不同，先整理成引擎认的格式 */
    private fun importText(source: File, name: String, overwrite: Boolean): ImportResult {
        val dir = File(appContext.cacheDir, "dict-import-${tempSeq.incrementAndGet()}").apply { mkdirs() }
        val text = File(dir, "$name.txt")
        try {
            val codes = File(dir, "$name.${UserDicts.CODES_EXT}")
            val report = UserDicts.normalize(source, text, codes)
            if (overwrite) removeExistingFiles(name)
            val dict = importFromFile(text, name).getOrThrow().also {
                val target = UserDicts.codesOf(it)
                target.delete()
                if (codes.isFile) codes.copyTo(target)
                UserDicts.metaStore().putCounts(it.name, report.words, report.codes, it.file, target)
            }
            return ImportResult(dict, report)
        } finally {
            dir.deleteRecursively()
        }
    }

    fun importFromFile(file: File, targetName: String? = null): Result<LibIMEDictionary> = runCatching {
        val raw =
            PinyinDictionary.new(file) ?: errorArg(R.string.exception_dict_filename, file.path)
        val finalName = targetName ?: file.nameWithoutExtension
        // convert to libime format in dictionaries dir
        // preserve original file name
        val new = raw.toLibIMEDictionary(
            File(
                pinyinDicDir,
                "$finalName.${PinyinDictionary.Type.LibIME.ext}"
            )
        )
        Timber.d("Converted $raw to $new")
        new
    }

    fun importWithReport(
        stream: InputStream,
        name: String,
        overwrite: Boolean = false,
        overrideName: String? = null
    ): Result<ImportResult> {
        val entryName = UserDictCatalog.sanitizeFileName(overrideName?.takeIf { it.isNotBlank() } ?: nameOf(name))
        val safeTempName = UserDictCatalog.sanitizeFileName(name)
        val tempDir = File(appContext.cacheDir, "dict-src-${tempSeq.incrementAndGet()}").apply { mkdirs() }
        val tempFile = File(tempDir, safeTempName)
        return try {
            tempFile.outputStream().use { stream.copyTo(it) }
            if (isText(name)) {
                runCatching { importText(tempFile, entryName, overwrite) }
            } else {
                runCatching {
                    if (overwrite) removeExistingFiles(entryName)
                    val dict = importFromFile(tempFile, entryName).getOrThrow()
                    val report = UserDicts.countAndReport(appContext, dict)
                    ImportResult(dict, report)
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    fun importFromInputStream(stream: InputStream, name: String): Result<LibIMEDictionary> =
        importWithReport(stream, name, overwrite = true).map { it.dict }

    fun sougouDictConv(src: String, dest: String) {
        val process = Runtime.getRuntime()
            .exec(
                arrayOf(scel2org5.absolutePath, "-o", dest, src),
                arrayOf("LD_LIBRARY_PATH=${nativeDir.absolutePath}")
            )
        process.waitFor()
        if (process.exitValue() != 0) {
            throw IOException(process.errorStream.bufferedReader().readText())
        }
    }

    @JvmStatic
    external fun pinyinDictConv(src: String, dest: String, mode: Boolean)

    const val MODE_BIN_TO_TXT = true
    const val MODE_TXT_TO_BIN = false
    private const val scel2org5Name = "libscel2org5.so"

}