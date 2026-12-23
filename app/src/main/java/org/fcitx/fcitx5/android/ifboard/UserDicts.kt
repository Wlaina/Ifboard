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
import timber.log.Timber
import java.io.File

object UserDicts {
    private const val PACK = "ifb_user"
    private const val PREF_SIGNATURE = "ifb_user_dicts_signature"
    /** 转换规则变了就加一，让旧结果重做 */
    private const val FORMAT = 2
    const val PREF_PLACE = "ifb_dict_code_place"
    const val CODES_EXT = "codes"
    private const val CODES_FILE = "ifb_codes.txt"
    /** 比一般生词靠前、比常用词靠后 */
    private const val WEIGHT = 1000

    private val lock = Mutex()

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
        var words = 0
        if (dicts.isEmpty()) {
            target.delete()
            table(ctx).delete()
        } else {
            val tmp = File(target.parentFile, "$PACK.ifbtmp")
            try {
                words = write(ctx, dicts, tmp)
                if (!tmp.renameTo(target)) error("无法写入词库文件")
            } finally {
                tmp.delete()
            }
        }
        val ok = IfboardSync.rimeDeploy()
        if (!ok) error("词库编译没有成功")
        sp.edit { putString(PREF_SIGNATURE, signature) }
        return when {
            dicts.isEmpty() -> "已停用导入的词库"
            words == 0 && codes == 0 -> "导入的词库里没有能用的词"
            words == 0 -> "$codes 个字词可以打出来了，要打完整的编码"
            codes == 0 -> "导入的 $words 个词已经可以打出来了"
            else -> "$words 个词可以打出来了，另有 $codes 个要打完整的编码"
        }
    }

    private fun write(ctx: Context, dicts: List<LibIMEDictionary>, out: File): Int {
        val parser = parser()
        var words = 0
        out.bufferedWriter().use { w ->
            w.write("# Ifboard 自动生成：「拼音词库」里导入的词。改这个文件没有用，会被覆盖\n---\nname: $PACK\n")
            // 引擎靠内容判断要不要重编，版本号跟着词库变就行
            w.write("version: \"${signature(dicts).hashCode().toUInt()}\"\nsort: by_weight\n...\n")
            for (dict in dicts) {
                val text = File(ctx.cacheDir, "ifb_user_dict.txt")
                try {
                    dict.toTextDictionary(text)
                    text.useLines { lines ->
                        words += parser.convert(lines) {
                            w.write("${it.word}\t${it.syllables.joinToString(" ")}\t$WEIGHT\n")
                        }.words
                    }
                } finally {
                    text.delete()
                }
            }
        }
        return words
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
            error(if (report.bad > 0) "认不出这份词库的编码" else "文件里没有找到词")
        }
        return report
    }
}
