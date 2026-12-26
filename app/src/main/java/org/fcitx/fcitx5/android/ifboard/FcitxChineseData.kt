/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: Fcitx 自带的拼音、双拼、五笔、自然码的数据按需下载。
 * 中文平时由 Rime 负责，用得到这几种的人很少，数据却占安装包 34 MB、装好后 77 MB。
 * 数据就是小企鹅官方 0.1.3 安装包里的那几个文件，只取需要的几段，逐个校验 SHA-256。
 * 引擎本来就会先到用户目录（data/libime、data/table）里找，不用另外告诉它。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import android.os.Build
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.SubtypeManager
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import timber.log.Timber
import java.io.File
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

object FcitxChineseData {
    private const val URL = "https://github.com/fcitx5-android/fcitx5-android/releases/download/0.1.3/" +
        "org.fcitx.fcitx5.android-0.1.3-0-g048f581c-arm64-v8a-release.apk"
    private const val CONNECTION = "FcitxChineseData"

    /** [path] 是用户目录 data/ 下的位置；[offset]、[packed] 是它在安装包里压缩着的那一段 */
    private class Part(val path: String, val offset: Long, val packed: Long, val size: Long, val sha256: String)

    private val parts = listOf(
        Part("table/db.main.dict", 6890961, 146755, 148417, "cf27d7e24bca1a4d45b7dc47405c587951076ff544e2fa0e51e75ef24b9b9b98"),
        Part("table/wbpy.main.dict", 7037790, 5555545, 5613801, "2febd643ab97c203d565d1c7678fc6341d526e4f881c4bc01d945250ca343432"),
        Part("table/wbx.main.dict", 12593408, 1761882, 1783759, "83d35be2008f768b28262f7a4ce29dc81ba4fcf3da19b8c338fca5c86a797754"),
        Part("table/zrm.main.dict", 14355363, 1092005, 1096903, "1a53dfb4422762d17547d179eeffa713c7505f21dd887cd173e26bbe74d9861e"),
        Part("libime/extb.dict", 16783078, 155680, 155943, "4bb853510d191791128aeda9d2bc8697ec538a7cd6ebf4f487f6f1022bb1ab81"),
        Part("libime/sc.dict", 16938819, 4462554, 4495410, "e82c66be594be96ab19b63dc007e49b625a28f4ddd59adb508cf931decf7a281"),
        Part("libime/zh_CN.lm", 21401435, 20639565, 25811498, "3581f6a5547e1c1dbc4908c9fd915dbc36a4963ad34f8e26d7641c68d009d44b"),
        Part("libime/zh_CN.lm.predict", 42041070, 1699759, 2872911, "23d0c97e5f92b0111de413a2bece19b04fbeb070a4e2dca8cb7ac6b5fcf226ff")
    )

    /** 要这份数据才能用的输入法，以及给人看的名字 */
    val imes = linkedMapOf("pinyin" to "拼音", "shuangpin" to "双拼", "wbx" to "五笔字型", "wbpy" to "五笔拼音", "zrm" to "自然码", "db" to "电报码")

    val SIZE = parts.sumOf { it.packed }
    val DISK_SIZE = parts.sumOf { it.size }

    sealed class State {
        data object Idle : State()
        data object Deleting : State()
        data class Downloading(val done: Long) : State()
        data class Failed(val message: String) : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var job: Job? = null
    val busy get() = job?.isActive == true

    private fun dir(ctx: Context) = File(ctx.getExternalFilesDir(null), "data")

    /** 是这份数据里的文件（相对 data/ 的路径，空间占用页归类用） */
    fun owns(path: String) = parts.any { it.path == path || "${it.path}.part" == path }

    fun installed(ctx: Context) = dir(ctx).let { d -> parts.all { File(d, it.path).length() == it.size } }

    /** 下载完就启用 [ime]；已经下载过就直接启用 */
    fun startAndEnable(ctx: Context, ime: String) {
        if (busy) return
        val app = ctx.applicationContext
        val had = installed(app)
        _state.value = if (had) State.Idle else State.Downloading(0)
        job = FcitxApplication.getInstance().coroutineScope.launch {
            try {
                if (!had) withContext(Dispatchers.IO) { download(app) }
                val wasOn = setEnabled(ime, true)
                // 之前没数据就启用着的，引擎已经加载失败过一次，要重来
                if (!had && wasOn) FcitxDaemon.restartFcitx()
                _state.value = State.Idle
                toast(app, "${imes[ime]}已启用，按地球键切换")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "Fcitx Chinese data download failed")
                _state.value = State.Failed(e.message ?: e.javaClass.simpleName)
                toast(app, "下载失败：${e.message}")
            }
        }
    }

    /** 停用这几种输入法并删掉数据，自己加的词都留着 */
    fun delete(ctx: Context) {
        val app = ctx.applicationContext
        job?.cancel()
        _state.value = State.Deleting
        job = FcitxApplication.getInstance().coroutineScope.launch {
            var on = false
            imes.keys.forEach { on = setEnabled(it, false) || on }
            withContext(Dispatchers.IO) { parts.forEach { File(dir(app), it.path).delete() } }
            // 引擎可能还开着刚删掉的文件，重来一次才真正腾出空间
            if (on) FcitxDaemon.restartFcitx()
            _state.value = State.Idle
        }
    }

    /**
     * 以前的版本把数据放在安装包里。更新后第一次启动、旧文件还没被清掉时，
     * 正用着这几种输入法的人把文件搬到用户目录，不用重新下载；没在用的就跟着清掉。
     * 必须在 DataManager.sync() 之前调用。
     */
    fun keepIfUsed(ctx: Context, dataDir: File) {
        val share = File(dataDir, "usr/share")
        if (!File(share, "libime/zh_CN.lm").exists() || installed(ctx)) return
        val profile = runCatching { File(ctx.getExternalFilesDir(null), "config/profile").readText() }.getOrDefault("")
        if (!uses(profile)) return
        for (p in parts) runCatching {
            val from = File(share, if (p.path.startsWith("table/")) "fcitx5/${p.path}" else p.path)
            val to = File(dir(ctx), p.path)
            if (from.length() != p.size || to.length() == p.size) return@runCatching
            to.parentFile?.mkdirs()
            val tmp = File(to.path + ".part")
            from.copyTo(tmp, overwrite = true)
            tmp.renameTo(to)
        }.onFailure { Timber.w(it, "keep ${p.path}") }
    }

    /** 输入法配置里有没有启用着这几种 */
    internal fun uses(profile: String) = profile.lineSequence().any { it.startsWith("Name=") && it.substring(5).trim() in imes }

    private suspend fun toast(ctx: Context, text: String) = withContext(Dispatchers.Main) {
        Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
    }

    /**
     * 启用着、但词库不在的输入法（换手机恢复了备份，或数据被清理软件删了）：
     * 切过去打出来的是原样字母，不如先停用，告诉用户去哪里下载。引擎就绪后调用。
     */
    suspend fun dropMissing(ctx: Context, api: FcitxAPI) {
        // 配置和词库放在同一个地方，配置都读不到就是存储还没准备好，不能当成词库没了
        if (!File(ctx.getExternalFilesDir(null) ?: return, "config/profile").exists() || busy || JapaneseDict.busy) return
        val missing = buildMap {
            if (!installed(ctx)) putAll(imes)
            if (!JapaneseDict.installed(ctx)) put(JapaneseDict.IME, "日语")
        }
        val now = api.enabledIme().map { it.uniqueName }
        val gone = now.filter { it in missing }
        if (gone.isEmpty()) return
        api.setEnabledIme((now - gone.toSet()).ifEmpty { listOf("rime") }.toTypedArray())
        toast(ctx, "「${gone.joinToString("、") { missing.getValue(it) }}」的词库不在了，先停用。要用的话，到「添加语言和键盘」里下载")
    }

    /** 返回原来是不是启用着 */
    private suspend fun setEnabled(ime: String, on: Boolean): Boolean {
        val fcitx = FcitxDaemon.connect(CONNECTION)
        try {
            return fcitx.runOnReady {
                val now = enabledIme().map { it.uniqueName }
                val next = (if (on) (now + ime).distinct() else now - ime).ifEmpty { listOf("rime") }
                if (next != now) {
                    setEnabledIme(next.toTypedArray())
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) SubtypeManager.syncWith(enabledIme())
                }
                ime in now
            }
        } finally {
            FcitxDaemon.disconnect(CONNECTION)
        }
    }

    private suspend fun download(ctx: Context) = withContext(Dispatchers.IO) {
        val root = dir(ctx)
        val missing = parts.filter { File(root, it.path).length() != it.size }
        IfboardHttp.requireSpace(root.apply { mkdirs() }, missing.sumOf { it.size })
        // 中途断了，下完的几个还在，重试时接着下剩下的
        var before = SIZE - missing.sumOf { it.packed }
        for (p in missing) {
            val to = File(root, p.path)
            val tmp = File(to.path + ".part")
            to.parentFile?.mkdirs()
            try {
                val req = Request.Builder().url(URL)
                    .header("Range", "bytes=${p.offset}-${p.offset + p.packed - 1}")
                    // 不写这句，网络库会自作主张要求再压一层
                    .header("Accept-Encoding", "identity").build()
                val hash = IfboardSync.executeFriendly(IfboardHttp.download, req).use { resp ->
                    if (resp.code != 206) error(if (resp.isSuccessful) "服务器不支持分段下载" else "服务器返回 ${resp.code}")
                    val body = resp.body ?: error("没有内容")
                    val inflater = Inflater(true)
                    try {
                        InflaterInputStream(body.byteStream(), inflater).use { input ->
                            tmp.outputStream().use { out ->
                                JapaneseDict.copyHashed(input, out) {
                                    ensureActive()
                                    _state.value = State.Downloading(before + inflater.bytesRead)
                                }
                            }
                        }
                    } finally {
                        inflater.end()
                    }
                }
                if (hash != p.sha256) error("文件校验失败，请重试")
                if (!tmp.renameTo(to)) error("无法保存词库")
            } finally {
                tmp.delete()
            }
            before += p.packed
        }
    }
}
