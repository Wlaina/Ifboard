/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 让「拼音词库」里导入的词在雾凇、九键和各种双拼里都打得出来。
 *
 * 那一页的词库原本只给 Fcitx 自带的拼音用，Rime 不读。这里把启用的词库合成一份 Rime 附加词库包
 * （ifb_user.dict.yaml，方案里写着 packs: [ifb_user]），主词库不用重编，几秒就好；没有词库时删掉这份文件。
 *
 * 词库里自带编码的字词（小鹤音形单字、五笔码表、别家的自定义短语）存在词库旁边的「名字.codes」里，
 * 合成 ifb_codes.txt 交给 ifb_codes.lua：打出完整编码就出来。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.widget.Toast
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.data.DataManager
import org.fcitx.fcitx5.android.data.pinyin.PinyinDictManager
import org.fcitx.fcitx5.android.data.pinyin.dict.LibIMEDictionary
import org.fcitx.fcitx5.android.data.pinyin.dict.PinyinDictionary
import timber.log.Timber
import java.io.File
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

object UserDicts {
    private const val PACK = "ifb_user"
    private const val PREF_SIGNATURE = "ifb_user_dicts_signature"
    /** 转换规则变了就加一，让旧结果重做 */
    private const val FORMAT = 3
    const val PREF_PLACE = "ifb_dict_code_place"
    const val CODES_EXT = "codes"
    private const val CODES_FILE = "ifb_codes.txt"
    /** 比一般生词靠前、比常用词靠后 */
    private const val WEIGHT = 1000

    private val lock = Mutex()
    private val tmpSeq = AtomicLong(0L)
    private val builtinCountCache = ConcurrentHashMap<String, Pair<Long, Int>>()

    data class WriteStats(val words: Int, val skipped: Int)

    fun metaStore(): UserDictCatalog.MetaStore =
        UserDictCatalog.MetaStore(File(PinyinDictManager.userDictDir, UserDictCatalog.META_FILE))

    private fun tempTxt(ctx: Context, prefix: String): File =
        File(ctx.cacheDir, "${prefix}_${tmpSeq.incrementAndGet()}.txt")

    @Volatile
    private var parserCache: UserDictText? = null

    private fun pack(ctx: Context) = File(RimeSchemas.userDir(ctx), "$PACK.dict.yaml")
    private fun table(ctx: Context) = File(RimeSchemas.userDir(ctx), "build/$PACK.table.bin")

    fun parser(): UserDictText = parserCache ?: File(
        DataManager.dataDir, "usr/share/rime-data/cn_dicts/8105.dict.yaml"
    ).useLines { UserDictText.from(it) }.also { parserCache = it }

    private fun codesOut(ctx: Context) = File(RimeSchemas.userDir(ctx), CODES_FILE)

    /** 词库旁边存着自带编码字词的文件；停用词库时名字不变 */
    fun codesOf(dict: LibIMEDictionary) = File(dict.file.parentFile, "${dict.name}.$CODES_EXT")

    fun place(ctx: Context): String =
        PreferenceManager.getDefaultSharedPreferences(ctx).getString(PREF_PLACE, null) ?: "auto"

    /** 编码的散列，排好序。邻键纠错看到用户的编码就不插手；偶尔撞上也只是少纠一次 */
    @Volatile
    private var codeHashes = IntArray(0)

    fun isUserCode(code: String) = codeHashes.let { it.isNotEmpty() && it.binarySearch(code.hashCode()) >= 0 }

    private fun loadHashes(ctx: Context) {
        val f = codesOut(ctx)
        codeHashes = if (!f.isFile) IntArray(0) else f.useLines { lines ->
            lines.drop(1).map { it.substringBefore('\t').hashCode() }.toSet().toIntArray().apply { sort() }
        }
    }

    /** 写 ifb_codes.txt，返回条数。引擎每次按键都现查这个文件，写完立即生效 */
    private fun writeCodes(ctx: Context, dicts: List<LibIMEDictionary>): Int {
        val out = codesOut(ctx)
        val entries = dicts.flatMap { d ->
            codesOf(d).takeIf { it.isFile }?.useLines { l -> l.mapNotNull(UserDictText::parseCodeLine).toList() }.orEmpty()
        }
        if (entries.isEmpty()) out.delete() else {
            val tmp = File(out.parentFile, "$CODES_FILE.ifbtmp")
            tmp.writeText(UserDictText.codeTable(entries, place(ctx)))
            if (!tmp.renameTo(out)) error("无法写入词库文件")
        }
        loadHashes(ctx)
        return entries.size
    }

    /** 改了排在第几位：只重写码表，不用重新编译词库 */
    fun placeChanged(ctx: Context) {
        val app = ctx.applicationContext
        FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.IO) {
            lock.withLock { runCatching { writeCodes(app, enabled()) }.onFailure { Timber.w(it, "user codes") } }
        }
    }

    private fun enabled() = PinyinDictManager.listDictionaries().filterIsInstance<LibIMEDictionary>()
        .filter { it.isEnabled }

    private fun signature(dicts: List<LibIMEDictionary>): String =
        if (dicts.isEmpty()) "" else dicts.joinToString("|", prefix = "$FORMAT|") {
            "${it.name}:${it.file.length()}:${it.file.lastModified()}:${codesOf(it).lastModified()}"
        }

    /** 词库增删、开关之后调用；没有变化时什么也不做 */
    fun sync(ctx: Context, quiet: Boolean = false) {
        val app = ctx.applicationContext
        FcitxApplication.getInstance().coroutineScope.launch {
            try {
                val message = withContext(Dispatchers.IO) { lock.withLock { rebuild(app) } } ?: return@launch
                if (!quiet) toast(app, message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "user dictionaries not applied")
                toast(app, "词库没有加进去：${e.message}")
            }
        }
    }

    private suspend fun toast(ctx: Context, text: String) = withContext(Dispatchers.Main) {
        Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
    }

    private suspend fun rebuild(ctx: Context): String? {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val dicts = enabled()
        val signature = signature(dicts)
        val target = pack(ctx)
        if (signature == sp.getString(PREF_SIGNATURE, "") && target.isFile == dicts.isNotEmpty()) {
            loadHashes(ctx)
            return null
        }
        val codes = writeCodes(ctx, dicts)
        var stats = WriteStats(0, 0)
        if (dicts.isEmpty()) {
            target.delete()
            table(ctx).delete()
        } else {
            val tmp = File(target.parentFile, "$PACK.ifbtmp")
            try {
                stats = write(ctx, dicts, tmp)
                if (!tmp.renameTo(target)) error("无法写入词库文件")
            } finally {
                tmp.delete()
            }
        }
        val ok = IfboardSync.rimeDeploy()
        if (!ok) error("词库编译没有成功")
        sp.edit { putString(PREF_SIGNATURE, signature) }
        val words = stats.words
        val skippedNote = if (stats.skipped > 0) "，跳过 ${stats.skipped} 条无法识别" else ""
        return when {
            dicts.isEmpty() -> "已停用导入的词库"
            words == 0 && codes == 0 ->
                if (stats.skipped > 0) "未找到有效词条（跳过 ${stats.skipped} 条无法识别）" else "未找到有效词条"
            words == 0 -> "已导入 $codes 个词条，需输入完整编码$skippedNote"
            codes == 0 -> "已导入 $words 个词条$skippedNote"
            else -> "已导入 $words 个普通词条，另有 $codes 个需输入完整编码$skippedNote"
        }
    }

    private fun write(ctx: Context, dicts: List<LibIMEDictionary>, out: File): WriteStats {
        val parser = parser()
        var words = 0
        var skipped = 0
        out.bufferedWriter().use { w ->
            w.write("# Ifboard 自动生成：「拼音词库」里导入的词。改这个文件没有用，会被覆盖\n---\nname: $PACK\n")
            // 引擎靠内容判断要不要重编，版本号跟着词库变就行
            w.write("version: \"${signature(dicts).hashCode().toUInt()}\"\nsort: by_weight\n...\n")
            for (dict in dicts) {
                val text = tempTxt(ctx, "ifb_user_dict")
                try {
                    dict.toTextDictionary(text)
                    text.useLines { lines ->
                        val report = parser.convert(lines) {
                            w.write("${it.word}\t${it.syllables.joinToString(" ")}\t$WEIGHT\n")
                        }
                        words += report.words
                        skipped += report.bad
                    }
                } finally {
                    text.delete()
                }
            }
        }
        return WriteStats(words, skipped)
    }

    /** 统计二进制词库（如 .scel / .dict）的可用条数与跳过条数，并刷新缓存 */
    fun countAndReport(ctx: Context, dict: LibIMEDictionary): UserDictText.Report {
        val parser = parser()
        val text = tempTxt(ctx, "ifb_inspect_dict")
        val report = try {
            dict.toTextDictionary(text)
            text.useLines { lines -> parser.convert(lines) {} }
        } finally {
            text.delete()
        }
        val codesFile = codesOf(dict)
        val codeCount = UserDictCatalog.countCodeFile(codesFile)
        metaStore().putCounts(dict.name, report.words, codeCount, dict.file, codesFile)
        return UserDictText.Report(words = report.words, bad = report.bad, codes = codeCount)
    }

    /** 读取词库条数（优先读缓存，缺失或文件变化时再统计） */
    fun loadCounts(ctx: Context, dict: PinyinDictionary): Pair<Int, Int> {
        if (dict is LibIMEDictionary) {
            val codesFile = codesOf(dict)
            val store = metaStore()
            val cached = store.get(dict.name)
            if (store.isFresh(cached, dict.file, codesFile)) {
                return cached!!.wordCount!! to cached.codeCount!!
            }
            val text = tempTxt(ctx, "ifb_count_dict")
            val words = try {
                dict.toTextDictionary(text)
                UserDictCatalog.countTextDictFile(text)
            } catch (e: Throwable) {
                Timber.w(e, "count dict %s failed", dict.name)
                0
            } finally {
                text.delete()
            }
            val codes = UserDictCatalog.countCodeFile(codesFile)
            store.putCounts(dict.name, words, codes, dict.file, codesFile)
            return words to codes
        }
        val key = dict.file.absolutePath
        val mtime = dict.file.lastModified()
        builtinCountCache[key]?.let { (cachedMtime, count) ->
            if (cachedMtime == mtime) return count to 0
        }
        val text = tempTxt(ctx, "ifb_count_builtin")
        val words = try {
            dict.toTextDictionary(text)
            UserDictCatalog.countTextDictFile(text)
        } catch (e: Throwable) {
            Timber.w(e, "count builtin dict %s failed", dict.name)
            0
        } finally {
            text.delete()
        }
        builtinCountCache[key] = mtime to words
        return words to 0
    }

    /** 导出单个词库（流式输出，保留拼音词、原词条规格与自定义编码） */
    fun exportDictionary(ctx: Context, dict: PinyinDictionary, out: OutputStream): UserDictText.Report {
        val parser = parser()
        val text = tempTxt(ctx, "ifb_export_dict")
        try {
            dict.toTextDictionary(text)
            val codesFile = (dict as? LibIMEDictionary)?.let { codesOf(it) }?.takeIf { it.isFile }
            return text.useLines { wordLines ->
                val wordSeq = wordLines.mapNotNull { line ->
                    parser.parseLine(line)?.takeIf { it.syllables.isNotEmpty() }
                }
                if (codesFile != null) {
                    codesFile.useLines { codeLines ->
                        val codeSeq = codeLines.mapNotNull(UserDictText::parseCodeLine)
                        UserDictCatalog.writeExportText(dict.name, wordSeq, codeSeq, out, parser)
                    }
                } else {
                    UserDictCatalog.writeExportText(dict.name, wordSeq, emptySequence(), out, parser)
                }
            }
        } finally {
            text.delete()
        }
    }

    /** 批量导出用户词库为 ZIP，附带自定义分类信息 */
    fun exportAllDictionaries(ctx: Context, dicts: List<LibIMEDictionary>, out: OutputStream): Int {
        val store = metaStore()
        val metas = store.readAll()
        val sources = dicts.map { dict ->
            UserDictCatalog.ExportSource(
                name = dict.name,
                customCategory = metas[dict.name]?.customCategory,
                enabled = dict.isEnabled,
                writeContent = { stream -> exportDictionary(ctx, dict, stream) }
            )
        }
        return UserDictCatalog.writeExportZip(sources, out)
    }

    /**
     * 把下载来的文本词库（.txt、.ini、Rime 的 .yaml）整理成引擎认的格式；
     * 自带编码的字词写进 [codes]，没有就不留这个文件。什么都没认出来时抛出说明：以前会悄悄导入一个空词库
     */
    fun normalize(source: File, dest: File, codes: File): UserDictText.Report {
        val parser = parser()
        val report = codes.bufferedWriter().use { c ->
            dest.bufferedWriter().use { w ->
                parser.convert(UserDictText.decode(source.readBytes()).lineSequence(), { c.write(UserDictText.codeLine(it) + "\n") }) {
                    w.write("${it.word} ${it.syllables.joinToString("'")} 0\n")
                }
            }
        }
        if (report.codes == 0) codes.delete()
        if (report.words == 0 && report.codes == 0) {
            error(
                if (report.bad > 0) "未能导入词条，跳过了 ${report.bad} 条不支持或编码无法识别的词条"
                else "文件里没有找到词"
            )
        }
        return report
    }
}
