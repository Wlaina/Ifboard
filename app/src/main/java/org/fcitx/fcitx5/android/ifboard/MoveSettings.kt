/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 手机和电脑之间搬设置用的那一份。与 Windows 端 MoveSettings.cs 一致。
 *
 * 一个 zip：prefs.json 是模糊音、全拼还是双拼、主色和自动同步的时间；files/ 下面是词库快照、短语和补全词条，
 * 目录和云同步一样。收到以后当成「云端」同步一次，所以词是合并的，不会盖掉这台设备原来有的。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.UserDataManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.keyboard.TypoCorrector
import org.fcitx.fcitx5.android.ui.common.AppAccent
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal object MoveSettings {

    @Serializable
    data class Auto(val on: Boolean = true, val mode: String = "interval", val interval: Int = 1440, val times: String = "", val wifi: Boolean = false)

    @Serializable
    data class Prefs(
        val v: Int = 1,
        val fuzzy: List<String>? = null,
        /** 输入方案的名字：rime_ice 是全拼，double_pinyin_flypy 是小鹤 */
        val layout: String? = null,
        val accent: String? = null,
        val accentColor: String? = null,
        val auto: Auto? = null,
        /** 模糊音原音优先开关（默认关闭；旧版导出不含该字段时为 null） */
        val fuzzyPreferOriginal: Boolean? = null
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    /** 放在内存里的「云端」 */
    class MemStore(val files: MutableMap<String, SettingsSync.RemoteBlob> = LinkedHashMap()) : SettingsSync.RemoteStore {
        override fun mkcol(path: String) {}
        override fun getWithMeta(path: String) = files[path]
        override fun put(path: String, bytes: ByteArray, contentType: String) {
            files[path] = SettingsSync.RemoteBlob(bytes, System.currentTimeMillis())
        }
        override fun list(path: String): List<String> = files.keys.filter { it.startsWith("$path/") }
            .map { it.substring(path.length + 1) }.map { if ('/' in it) it.substringBefore('/') + "/" else it }.distinct()
        override fun delete(path: String) {
            files -= path
        }
    }

    private val wanted = Regex(
        "[A-Za-z0-9][A-Za-z0-9_-]{0,63}/[A-Za-z0-9][A-Za-z0-9_.-]{0,80}\\.userdb\\.txt|" +
            "_settings/shared/(meta\\.json|[A-Za-z0-9_]{1,60}\\.txt)"
    )

    /** 只要两边都认识的；对方发来的路径也靠它挡住 ../ 之类 */
    fun accepts(path: String) = wanted.matches(path)

    fun zip(prefs: Prefs, files: Map<String, SettingsSync.RemoteBlob>, dest: File) {
        ZipOutputStream(dest.outputStream().buffered()).use { z ->
            z.putNextEntry(ZipEntry("prefs.json"))
            z.write(json.encodeToString(Prefs.serializer(), prefs).toByteArray())
            files.filterKeys(::accepts).forEach { (path, blob) ->
                z.putNextEntry(ZipEntry("files/$path").apply { if (blob.lastModifiedMs > 0) time = blob.lastModifiedMs })
                z.write(blob.bytes)
            }
        }
    }

    /**
     * Rime 只合并本机已经有的词库，还没打过字的新手机一个都没有，搬来的词会一直躺在旁边。
     * 先放一个空文件夹，合并时它会自己在里面建库
     */
    internal fun prepareDict(rimeDir: File, snapshot: String) {
        File(rimeDir, snapshot.removeSuffix(".txt")).mkdirs()
    }

    private const val MAX_UNPACKED = 200L * 1024 * 1024

    fun unzip(input: InputStream): Pair<Prefs, Map<String, SettingsSync.RemoteBlob>> {
        var prefs: Prefs? = null
        val files = LinkedHashMap<String, SettingsSync.RemoteBlob>()
        var total = 0L
        ZipInputStream(input.buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val path = e.name.removePrefix("files/")
                if (e.isDirectory || (e.name != "prefs.json" && (path == e.name || !accepts(path)))) continue
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = z.read(buf)
                    if (n < 0) break
                    total += n
                    check(total <= MAX_UNPACKED) { "收到的内容太大" }
                    out.write(buf, 0, n)
                }
                if (e.name == "prefs.json") prefs = json.decodeFromString(Prefs.serializer(), out.toString("UTF-8"))
                else files[path] = SettingsSync.RemoteBlob(out.toByteArray(), e.time.coerceAtLeast(0))
            }
        }
        return checkNotNull(prefs) { "收到的内容不对" } to files
    }

    // ---------------------------------------------------------------- 这台设备上的

    /** 能在手机和电脑之间对应上的方案；九键、14 / 18 键按全拼算 */
    private fun portable(id: String): String? = when (id) {
        in RimeFuzzy.MERGED_KEY_SCHEMAS -> RimeFuzzy.RIME_ICE
        RimeFuzzy.RIME_ICE, in RimeFuzzy.DOUBLE_PINYIN_SCHEMAS -> id
        else -> null
    }

    private val selected = Regex("(?m)^(\\s*previously_selected_schema:\\s*)\"?([^\\s\"#]+)\"?")

    internal fun selectedSchema(userYaml: String): String? = selected.find(userYaml)?.groupValues?.get(2)

    internal fun withSelected(userYaml: String, id: String): String =
        selected.replace(userYaml) { it.groupValues[1] + id }

    private fun userYaml(ctx: Context) = File(RimeSchemas.userDir(ctx), "user.yaml")

    /** 正在用的输入方案 */
    private fun currentSchema(ctx: Context): String? {
        val enabled = RimeSchemas.enabled(ctx)
        val last = userYaml(ctx).takeIf { it.isFile }?.let { selectedSchema(it.readText()) }
        return last?.takeIf { it in enabled } ?: enabled.firstOrNull()
    }

    fun current(ctx: Context): Prefs {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val accent = AppAccent.current
        return Prefs(
            fuzzy = RimeFuzzy.loadFromDir(RimeSchemas.userDir(ctx), RimeSchemas.enabled(ctx)).map { it.key },
            layout = currentSchema(ctx)?.let(::portable),
            // 跟着壁纸变的颜色别的设备上没有
            accent = accent.takeIf { it.group != AppAccent.Group.Dynamic || it == AppAccent.Custom }?.name?.lowercase(),
            accentColor = "#%06X".format(java.util.Locale.ROOT, AppAccent.customColor and 0xffffff),
            auto = Auto(
                on = sp.getBoolean(SyncPlan.PREF_AUTO, true),
                mode = sp.getString(SyncPlan.PREF_AUTO_MODE, null) ?: "interval",
                interval = sp.getString(SyncPlan.PREF_AUTO_INTERVAL, null)?.toIntOrNull() ?: SyncPlan.DEFAULT_INTERVAL_MIN,
                times = sp.getString(SyncPlan.PREF_AUTO_TIMES, null).orEmpty(),
                wifi = SyncPlan.wifiOnly()
            ),
            fuzzyPreferOriginal = sp.getBoolean(
                RimeFuzzy.PREF_PREFER_ORIGINAL,
                RimeFuzzy.DEFAULT_PREFER_ORIGINAL
            )
        )
    }

    private const val BASE = "m"

    /** 打包给别的设备：[full] 是整份备份（手机给手机），否则只有手机和电脑都有的那些 */
    suspend fun pack(ctx: Context, full: Boolean, limit: Long): File = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val f = File.createTempFile("ifb-move", ".zip", app.cacheDir)
        try {
            if (full) {
                saveEngine()
                f.outputStream().use { UserDataManager.export(it).getOrThrow() }
                // 剪贴板历史和别的设备的词库快照占地方，放不下就不带
                if (f.length() > limit) f.outputStream().use { UserDataManager.export(it, cloud = true).getOrThrow() }
            } else {
                val store = MemStore()
                IfboardSync.exchange(app, store, BASE)
                zip(current(app), store.files.mapKeys { it.key.removePrefix("$BASE/") }, f)
            }
            f
        } catch (e: Throwable) {
            f.delete()
            throw e
        }
    }

    /** 等引擎准备好，把学到的词写到盘上 */
    internal suspend fun saveEngine() {
        val conn = FcitxDaemon.connect("IfboardMove")
        try {
            conn.runOnReady { save() }
        } finally {
            FcitxDaemon.disconnect("IfboardMove")
        }
    }

    /** 换到一半失败：有的已经换了，要告诉用户可以换回去 */
    class Halfway(cause: Exception) : Exception(cause.message ?: "出错了", cause)

    /**
     * 用上收到的那份（手机和电脑之间的）。先存一份现在的，在「备份与恢复」里能换回去。返回没能用上的，给用户看。
     * 开始换以后出错抛 [Halfway]，在那之前出错什么都没改
     */
    suspend fun apply(ctx: Context, zip: File): List<String> = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val (prefs, files) = unzip(zip.inputStream())
        saveEngine()
        UserDataManager.saveUndo().getOrThrow()
        try {
            use(app, prefs, files)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw Halfway(e)
        } finally {
            UserDataManager.newFiles.finish()
        }
    }

    private suspend fun use(app: Context, prefs: Prefs, files: Map<String, SettingsSync.RemoteBlob>): List<String> {
        IfboardSync.exchange(app, MemStore(files.mapKeysTo(LinkedHashMap()) { "$BASE/${it.key}" }), BASE)
        val left = ArrayList<String>()
        val dir = RimeSchemas.userDir(app)
        prefs.layout?.takeIf { portable(it) != null && it != currentSchema(app)?.let(::portable) }?.let { id ->
            val ok = RimeSchemas.list(app).any { it.id == id } && RimeSchemas.setEnabled(app, listOf(id) + (RimeSchemas.enabled(app) - id))
            if (ok) selectSchema(app, id) else left += "输入方案（本机未安装）"
        }
        var activeFuzzy: Boolean? = null
        prefs.fuzzy?.let { keys ->
            val groups = keys.mapNotNull { RimeFuzzy.Group.fromKey(it) }.toSet()
            val report = RimeFuzzy.saveToDir(dir, RimeSchemas.enabled(app), groups)
            TypoCorrector.fuzzyEnabled = groups.isNotEmpty()
            activeFuzzy = groups.isNotEmpty()
            if (report.updatedSchemas.isEmpty() && report.skippedSchemas.isNotEmpty()) left += "模糊音（保留自定义方案补丁）"
        }
        val fuzzySp = PreferenceManager.getDefaultSharedPreferences(app)
        val hasFuzzy = activeFuzzy ?: RimeFuzzy.loadFromDir(dir, RimeSchemas.enabled(app)).isNotEmpty()
        val preferOriginal = prefs.fuzzyPreferOriginal
        if (preferOriginal != null) {
            fuzzySp.edit { putBoolean(RimeFuzzy.PREF_PREFER_ORIGINAL, preferOriginal) }
            RimeFuzzy.syncPreferOriginalFlag(dir, preferOriginal = preferOriginal, activeFuzzy = hasFuzzy)
        } else if (activeFuzzy != null) {
            val currentPrefer = fuzzySp.getBoolean(RimeFuzzy.PREF_PREFER_ORIGINAL, RimeFuzzy.DEFAULT_PREFER_ORIGINAL)
            RimeFuzzy.syncPreferOriginalFlag(dir, preferOriginal = currentPrefer, activeFuzzy = hasFuzzy)
        }
        withContext(Dispatchers.Main) {
            prefs.accent?.let { name -> AppAccent.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } }
                ?.takeIf { it.group != AppAccent.Group.Dynamic || it == AppAccent.Custom }?.let { a ->
                    val color = prefs.accentColor?.takeIf { Regex("#[0-9A-Fa-f]{6}").matches(it) }
                    if (a == AppAccent.Custom && color != null) AppAccent.customColor = color.drop(1).toInt(16) or 0xff000000.toInt()
                    if (a != AppAccent.Custom || color != null) AppPrefs.getInstance().advanced.appAccent.setValue(a)
                }
        }
        prefs.auto?.let { a ->
            PreferenceManager.getDefaultSharedPreferences(app).edit {
                putBoolean(SyncPlan.PREF_AUTO, a.on)
                putBoolean(SyncPlan.PREF_AUTO_WIFI, a.wifi)
                if (SyncPlan.INTERVALS.any { it.first == a.interval }) putString(SyncPlan.PREF_AUTO_INTERVAL, a.interval.toString())
                val times = SyncPlan.formatTimes(SyncPlan.parseTimes(a.times))
                putString(SyncPlan.PREF_AUTO_TIMES, times)
                putString(SyncPlan.PREF_AUTO_MODE, if (a.mode == "times" && times.isNotEmpty()) "times" else "interval")
            }
        }
        if (!IfboardSync.rimeDeploy()) left += "词库（部署失败，可在「输入方案」中重试）"
        return left
    }

    /** 引擎记着上次用的方案，要停下来才改得动 */
    private suspend fun selectSchema(ctx: Context, id: String) {
        val f = userYaml(ctx)
        if (!f.isFile) return
        FcitxDaemon.stopFcitx()
        try {
            f.writeText(withSelected(f.readText(), id))
        } finally {
            FcitxDaemon.startFcitx()
        }
    }
}
