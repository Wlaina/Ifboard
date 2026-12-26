/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「词库与联想」分类页 —— 拼音词库、语法模型、补全词条、学到的词与短语。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ifboard.GrammarModel
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.RimeIceDict
import org.fcitx.fcitx5.android.ifboard.UpdateCenterActivity
import org.fcitx.fcitx5.android.ifboard.UpdateUi
import org.fcitx.fcitx5.android.ifboard.UserDicts
import org.fcitx.fcitx5.android.ifboard.WanxiangDict
import org.fcitx.fcitx5.android.ifboard.PrivateMode
import org.fcitx.fcitx5.android.ifboard.predict.NextWords
import org.fcitx.fcitx5.android.ifboard.predict.PredictAmount
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryDictionaryFragment : CategoryPreferenceFragment() {

    private val args by lazyRoute<SettingsRoute.CategoryDictionary>()

    private var chineseDictPref: Preference? = null
    private var rimeIcePref: Preference? = null
    private var wanxiangUpdatePref: Preference? = null
    private var gramStatusPref: Preference? = null
    private var gramDeletePref: Preference? = null
    private var predictAmount: Preference? = null
    private var predictLearn: Preference? = null
    private var predictHidden: Preference? = null
    private var predictClear: Preference? = null
    private var privateManual: androidx.preference.TwoStatePreference? = null
    private var checkingRimeIce = false
    private var checkingWanxiang = false

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context

        screen.addSection("中文词库") {
            addKeyedPreference(
                key = "ifb_update_center",
                title = "一键检查更新",
                summary = "软件、词库和模型一起查，查完顺便同步一次"
            ) { startActivity(Intent(requireContext(), UpdateCenterActivity::class.java)) }

            chineseDictPref = addKeyedPreference(
                key = "ifb_dict_chinese",
                title = "当前拼音词库"
            ) { onChineseDictClick() }

            addKeyedPreference(
                key = "ifb_dict_pinyin_dict",
                titleRes = R.string.pinyin_dict,
                summary = "导入搜狗 .scel、.txt、.yaml、.ini 等词库，全拼和双拼都能用"
            ) {
                navigateWithAnim(SettingsRoute.PinyinDict(""))
            }

            addPreference(ListPreference(ctx).apply {
                key = UserDicts.PREF_PLACE
                title = "自带编码的字词"
                dialogTitle = title
                entries = arrayOf("按词库写的位置", "总在最前", "从第二位起")
                entryValues = arrayOf("auto", "first", "second")
                setDefaultValue("auto")
                isIconSpaceReserved = false
                summaryProvider = Preference.SummaryProvider<ListPreference> { "音形、五笔等码表里的字排在哪：${it.entry}" }
                setOnPreferenceChangeListener { p, v ->
                    // 等存好了再重写
                    p.preferenceManager.sharedPreferences?.edit()?.putString(key, v as String)?.apply()
                    UserDicts.placeChanged(p.context)
                    true
                }
            })

            rimeIcePref = addKeyedPreference(
                key = "ifb_dict_rime_ice_update",
                title = "雾凇词库 · 检查更新"
            ) { onRimeIceClick() }

            wanxiangUpdatePref = addKeyedPreference(
                key = "ifb_dict_wanxiang_update",
                title = "万象词库 · 检查更新"
            ) { onWanxiangUpdateClick() }
        }

        screen.addSection("万象语法模型") {
            gramStatusPref = addKeyedPreference(
                key = "ifb_gram_status",
                title = "万象语法模型"
            ) { onGramStatusClick() }

            addKeyedPreference(
                key = "ifb_gram_update",
                title = "检查语法模型更新",
                summary = "可以在后台下载，中断了会接着下"
            ) { checkGramUpdate() }

            gramDeletePref = addKeyedPreference(
                key = "ifb_gram_delete",
                title = "删除语法模型",
                summary = "腾出约 400 MB"
            ) {
                AlertDialog.Builder(ctx)
                    .setTitle("删除语法模型？")
                    .setMessage("删除后需要重新下载才能使用。")
                    .setPositiveButton("删除") { _, _ ->
                        GrammarModel.delete(ctx)
                        refreshDisk()
                    }
                    .setNegativeButton("取消", null)
                    .create()
                    .showWarm(destructive = true)
            }
        }

        screen.addSection("自动联想") {
            addPreference(switch(NextWords.PREF, "猜下一个词", "打完一个词，菜单栏上接着给出可能的下一个词。前面没有字时不出；全在手机上算，不联网", false) {
                if (it) NextWords.start(ctx) else NextWords.release()
                renderPredict(it)
            })
            predictAmount = addKeyedPreference(NextWords.PREF_AMOUNT, "出多少") { choosePredictAmount() }
            predictLearn = switch(NextWords.PREF_LEARN, "跟着我的习惯", "先出你打过的词，和「学到的词」是同一份；两个词连着打过两次，下次也排在前面。关掉就只用自带的数据", true) {
                NextWords.reloadHabits(ctx)
            }.also { addPreference(it) }
            predictHidden = addKeyedPreference("ifb_predict_hidden", "不再显示的词") { editPredictHidden() }
            predictClear = addKeyedPreference("ifb_predict_clear", "清空联想记录") { clearPredict() }
            // 没打开时一开始就收着，不然进页面会弹一下再收回去
            showPredict(NextWords.enabled(ctx))
        }

        screen.addSection("隐私模式") {
            privateManual = switch(PrivateMode.PREF_MANUAL, "隐私模式", "打开后不记词、不记剪贴板和截图，也不同步，直到关掉。磁贴里也能开关", false) {
                PrivateMode.setManual(it)
            }.apply { isPersistent = false }.also { addPreference(it) }
            // 加进页面时会先按默认值来一遍，所以放在后面
            privateManual?.isChecked = PrivateMode.manual
            addPreference(switch(PrivateMode.PREF_AUTO, "无痕页面里自动打开", "Chrome 的无痕标签页等要求不记录的地方。菜单按钮变成面具图标就是开着，点磁贴可以关掉", true) {
                PrivateMode.setAuto(it)
            })
        }

        screen.addSection("补全与短语") {
            addKeyedPreference(
                key = "ifb_dict_completions",
                title = "个人补全词条",
                summary = "邮箱、地址等，打出前 4 个字母就出现在候选里"
            ) {
                ctx.startActivity(android.content.Intent(ctx, org.fcitx.fcitx5.android.ifboard.CompletionsActivity::class.java))
            }
            addKeyedPreference(
                key = "ifb_dict_learned_words",
                title = "学到的词",
                summary = "查看或删除，删除会同步到其他设备"
            ) {
                ctx.startActivity(android.content.Intent(ctx, org.fcitx.fcitx5.android.ifboard.LearnedWordsActivity::class.java))
            }
            addKeyedPreference(
                key = "ifb_dict_quick_phrase",
                titleRes = R.string.quickphrase_editor,
                summary = "设置缩写：打出缩写，就上屏整段话"
            ) {
                navigateWithAnim(SettingsRoute.QuickPhraseList)
            }
        }

        // 没下载自带拼音的人用不到
        if (org.fcitx.fcitx5.android.ifboard.FcitxChineseData.installed(ctx)) screen.addSection("Fcitx 自带拼音") {
            addKeyedPreference(
                key = "ifb_dict_custom_phrase",
                title = "拼音自定义短语",
                summary = "置顶的候选短语"
            ) {
                navigateWithAnim(SettingsRoute.PinyinCustomPhrase)
            }
        }

        screen.addSection("出问题时") {
            addKeyedPreference(
                key = "ifb_dict_rime_deploy",
                title = "重新部署词库",
                summary = "改完短语、词典或方案后点一下"
            ) { pref ->
                pref.summary = "正在重新部署…"
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { IfboardSync.rimeDeploy() }
                    pref.summary = "改完短语、词典或方案后点一下"
                    this@CategoryDictionaryFragment.context?.let { Toast.makeText(it, "已重新部署", Toast.LENGTH_SHORT).show() }
                }
            }

        }

        renderAll()
    }

    /** 页面要显示的磁盘信息：在后台读好缓存起来，下载进度刷新时不再每次都去扫词典文件 */
    private class Disk(
        val wxActive: Boolean,
        val wxVersion: String?,
        val wxDate: String?,
        val ice: RimeIceDict.LocalInfo,
        val gramInstalled: Boolean,
        val gramVersion: String?,
        val gramSize: Long
    )

    private var disk: Disk? = null
    private var diskJob: kotlinx.coroutines.Job? = null

    private fun refreshDisk() {
        val app = context?.applicationContext ?: return
        diskJob?.cancel()
        diskJob = lifecycleScope.launch {
            disk = withContext(Dispatchers.IO) {
                val gram = GrammarModel.installed(app)
                Disk(
                    wxActive = WanxiangDict.active(app),
                    wxVersion = WanxiangDict.installedVersion(app),
                    wxDate = WanxiangDict.installedDate(app),
                    ice = RimeIceDict.localInfo(app),
                    gramInstalled = gram,
                    gramVersion = if (gram) GrammarModel.installedVersion(app) else null,
                    gramSize = if (gram) GrammarModel.file(app).length() else 0L
                )
            }
            renderAll()
        }
    }

    private fun renderAll() {
        renderGram(GrammarModel.state.value)
        renderChineseDict(WanxiangDict.state.value)
        renderRimeIce(RimeIceDict.state.value)
        renderWanxiangUpdate(WanxiangDict.state.value)
    }

    private fun renderChineseDict(s: WanxiangDict.State) {
        val d = disk
        chineseDictPref?.summary = when {
            s is WanxiangDict.State.Downloading -> {
                val pct = (s.done * 100 / s.total.coerceAtLeast(1L)).coerceIn(0, 100)
                "正在下载万象词库 $pct%（${UpdateUi.formatSize(s.done)} / ${UpdateUi.formatSize(s.total)}），点按可取消"
            }
            s is WanxiangDict.State.Converting -> "正在转换并应用万象词库，编译完会自动生效…"
            s is WanxiangDict.State.Failed -> "万象词库操作失败：${s.message}。点按重试"
            d == null -> "正在读取…"
            d.wxActive -> {
                val ver = d.wxVersion ?: WanxiangDict.VERSION
                val date = d.wxDate?.let { "（$it）" }.orEmpty()
                "当前使用：万象词库 v$ver$date。点按可换回雾凇"
            }
            else -> {
                val info = d.ice
                val origin = if (info.fromDownloaded) "已更新版" else "内置版"
                "当前使用：雾凇词库（${info.date}，$origin）。点按可换成万象词库"
            }
        }
    }

    private fun renderRimeIce(s: RimeIceDict.State) {
        rimeIcePref?.summary = when (s) {
            is RimeIceDict.State.Checking -> "正在检查雾凇词库新版本…"
            is RimeIceDict.State.Downloading -> {
                val pct = (s.done * 100 / s.total.coerceAtLeast(1L)).coerceIn(0, 100)
                "正在下载 ${s.currentFile}（$pct%，${UpdateUi.formatSize(s.done)} / ${UpdateUi.formatSize(s.total)}），点按可取消"
            }
            is RimeIceDict.State.Applying -> "正在校验并替换词典，随后重新部署…"
            is RimeIceDict.State.Failed -> "雾凇词库更新失败：${s.message}。点按重试"
            is RimeIceDict.State.Idle -> disk?.let { d ->
                val info = d.ice
                val sourceTag = if (info.fromDownloaded) "在线更新版" else "随包内置"
                val verText = if (info.version == info.date) info.date else "${info.version} · ${info.date}"
                val activeMark = if (!d.wxActive) "使用中 · " else "待命 · "
                "${activeMark}版本：$verText（$sourceTag）。点按检查更新"
            } ?: "正在读取…"
        }
    }

    private fun renderWanxiangUpdate(s: WanxiangDict.State) {
        wanxiangUpdatePref?.summary = when (s) {
            is WanxiangDict.State.Downloading -> {
                val pct = (s.done * 100 / s.total.coerceAtLeast(1L)).coerceIn(0, 100)
                "正在下载万象词库 $pct%（${UpdateUi.formatSize(s.done)} / ${UpdateUi.formatSize(s.total)}），点按可取消"
            }
            is WanxiangDict.State.Converting -> "正在校验并转换万象词库…"
            is WanxiangDict.State.Failed -> "上次失败：${s.message}。点按重新检查"
            is WanxiangDict.State.Idle -> disk?.let { d ->
                val ver = d.wxVersion
                if (ver == null) {
                    "未下载（约 ${UpdateUi.formatSize(WanxiangDict.SIZE)}）。点按检查最新版或从上方切换"
                } else {
                    val date = d.wxDate?.let { " · $it" }.orEmpty()
                    val activeMark = if (d.wxActive) "使用中 · " else "已下载 · "
                    "${activeMark}版本：v$ver$date。点按检查更新"
                }
            } ?: "正在读取…"
        }
    }

    private fun onRimeIceClick() {
        val ctx = requireContext()
        if (RimeIceDict.busy) {
            AlertDialog.Builder(ctx)
                .setTitle("取消雾凇词库更新？")
                .setMessage("当前下载将中止，原有词库不受影响。")
                .setPositiveButton("取消更新") { _, _ -> RimeIceDict.cancel() }
                .setNegativeButton("继续下载", null)
                .create()
                .showWarm(destructive = true)
            return
        }
        if (checkingRimeIce) return
        checkingRimeIce = true
        Toast.makeText(ctx, "正在检查雾凇词库更新…", Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val remote = RimeIceDict.checkForUpdate(ctx)
                val local = withContext(Dispatchers.IO) { RimeIceDict.localInfo(ctx) }
                if (remote == null) {
                    renderRimeIce(RimeIceDict.state.value)
                    Toast.makeText(ctx, "雾凇词库已是最新（${local.date}）", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val sizeText = UpdateUi.formatSize(remote.totalSize)
                AlertDialog.Builder(ctx)
                    .setTitle("发现新版雾凇词库")
                    .setMessage(
                        "当前版本：${local.date}（${if (local.fromDownloaded) "在线更新版" else "随包内置"}）\n" +
                            "最新版本：${remote.date}（来自 ${remote.source}）\n" +
                            "要下载：$sizeText\n\n" +
                            "只换官方词典，你的设置和学过的词都不动。"
                    )
                    .setPositiveButton("立即更新") { _, _ ->
                        UpdateUi.confirmDownload(
                            ctx = ctx,
                            title = "下载雾凇词库",
                            sizeBytes = remote.totalSize,
                            detail = "将下载雾凇词库 ${remote.date} 版。",
                            alreadyConfirmedSize = true
                        ) {
                            RimeIceDict.startUpdate(ctx, remote)
                        }
                    }
                    .setNegativeButton("以后再说", null)
                    .create()
                    .showWarm()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(ctx, e.message ?: "检查雾凇词库失败", Toast.LENGTH_LONG).show()
            } finally {
                checkingRimeIce = false
            }
        }
    }

    private fun onWanxiangUpdateClick() {
        val ctx = requireContext()
        if (WanxiangDict.busy) {
            if (WanxiangDict.state.value is WanxiangDict.State.Downloading) WanxiangDict.cancel()
            return
        }
        if (checkingWanxiang) return
        checkingWanxiang = true
        Toast.makeText(ctx, "正在检查万象词库更新…", Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val remote = WanxiangDict.fetchRemote()
                val (installed, newer) = withContext(Dispatchers.IO) {
                    WanxiangDict.installedVersion(ctx) to WanxiangDict.isNewer(ctx, remote)
                }
                if (installed != null && !newer) {
                    renderWanxiangUpdate(WanxiangDict.state.value)
                    Toast.makeText(ctx, "万象词库已是最新（v$installed）", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                if (!remote.hasTrustedDigest) {
                    AlertDialog.Builder(ctx)
                        .setTitle("暂不能自动更新万象词库")
                        .setMessage(
                            "检测到万象词库 v${remote.version}（${remote.date.ifEmpty { "日期未知" }}），" +
                                "但作者没有附上校验信息，没法确认下载的文件是否完好。\n\n为了安全先不更新，等作者补上后再来检查。"
                        )
                        .setPositiveButton("知道了", null)
                        .create()
                        .showWarm()
                    return@launch
                }
                val sizeText = UpdateUi.formatSize(remote.size)
                val title = if (installed != null) "发现新版万象词库 v${remote.version}" else "万象词库最新版 v${remote.version}"
                val curLine = if (installed != null) "当前版本：v$installed\n" else "当前状态：尚未下载\n"
                AlertDialog.Builder(ctx)
                    .setTitle(title)
                    .setMessage(
                        "${curLine}最新版本：v${remote.version}（${remote.date.ifEmpty { "最新" }}，来源：${remote.source}）\n" +
                            "预计下载大小：$sizeText\n\n" +
                            "下载后会核对文件是否完好，学过的词不受影响。"
                    )
                    .setPositiveButton(if (installed != null) "立即更新" else "下载并切换") { _, _ ->
                        UpdateUi.confirmDownload(
                            ctx = ctx,
                            title = "下载万象词库",
                            sizeBytes = remote.size,
                            detail = "将下载万象词库 v${remote.version}。",
                            alreadyConfirmedSize = true
                        ) {
                            if (installed != null) {
                                WanxiangDict.startUpdate(ctx, remote)
                            } else {
                                WanxiangDict.enable(ctx)
                            }
                        }
                    }
                    .setNegativeButton("以后再说", null)
                    .create()
                    .showWarm()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(ctx, e.message ?: "检查万象词库失败", Toast.LENGTH_LONG).show()
            } finally {
                checkingWanxiang = false
            }
        }
    }

    private fun onChineseDictClick() {
        val ctx = requireContext()
        if (WanxiangDict.busy) {
            if (WanxiangDict.state.value is WanxiangDict.State.Downloading) WanxiangDict.cancel()
            return
        }
        val builder = AlertDialog.Builder(ctx).setTitle("拼音词库").setNeutralButton("取消", null)
        if (disk?.wxActive ?: WanxiangDict.active(ctx)) {
            builder.setMessage("现在用的是万象词库。换回雾凇后，学过的词照样保留。")
                .setPositiveButton("换回雾凇") { _, _ -> WanxiangDict.disable(ctx, delete = false) }
                .setNegativeButton("换回并删除") { _, _ -> WanxiangDict.disable(ctx, delete = true) }
        } else {
            val alreadyDownloaded = WanxiangDict.downloaded(ctx)
            val size = if (alreadyDownloaded) "已经下载好了" else "需要下载约 ${UpdateUi.formatSize(WanxiangDict.SIZE)}，占用约 130 MB 空间"
            builder.setMessage(
                "全拼和各种双拼都能用，学过的词照样保留，随时可以换回来。$size。\n\n" +
                    "万象词库由 amzxyz 制作，以 CC BY 4.0 许可发布，Ifboard 去掉了其中的声调。"
            ).setPositiveButton("换成万象") { _, _ ->
                if (alreadyDownloaded) {
                    WanxiangDict.enable(ctx)
                } else {
                    UpdateUi.confirmDownload(
                        ctx = ctx,
                        title = "下载万象词库",
                        sizeBytes = WanxiangDict.SIZE,
                        detail = "将下载万象词库压缩包并自动转换为拼音词典。",
                        alreadyConfirmedSize = true
                    ) {
                        WanxiangDict.enable(ctx)
                    }
                }
            }
            if (alreadyDownloaded) builder.setNegativeButton("删除万象词库") { _, _ ->
                WanxiangDict.disable(ctx, delete = true)
            }
        }
        builder.create().showWarm()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    WanxiangDict.state.collect {
                        // 下载、转换完或失败时，磁盘上的东西可能变了
                        if (it is WanxiangDict.State.Idle || it is WanxiangDict.State.Failed) refreshDisk()
                        renderChineseDict(it)
                        renderWanxiangUpdate(it)
                        renderRimeIce(RimeIceDict.state.value)
                    }
                }
                launch {
                    RimeIceDict.state.collect {
                        if (it is RimeIceDict.State.Idle || it is RimeIceDict.State.Failed) refreshDisk()
                        renderRimeIce(it)
                        renderChineseDict(WanxiangDict.state.value)
                    }
                }
                GrammarModel.state.collect {
                    if (it !is GrammarModel.State.Checking && it !is GrammarModel.State.Downloading &&
                        it !is GrammarModel.State.Verifying
                    ) refreshDisk()
                    renderGram(it)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        renderAll()
        renderPredict()
        // 可能刚在键盘上点过磁贴
        privateManual?.isChecked = PrivateMode.manual
        refreshDisk()
    }

    private fun renderGram(s: GrammarModel.State) {
        val d = disk
        when (s) {
            is GrammarModel.State.Checking -> {
                gramStatusPref?.summary = "正在连接官方发布页…"
                gramDeletePref?.isEnabled = false
            }
            is GrammarModel.State.Downloading -> {
                gramStatusPref?.summary =
                    "正在下载 ${GrammarModel.mb(s.done)} / ${GrammarModel.mb(s.total)}（${s.done * 100 / s.total.coerceAtLeast(1)}%），点按可取消"
                gramDeletePref?.isEnabled = false
            }
            is GrammarModel.State.Verifying -> {
                gramStatusPref?.summary = "正在校验…"
                gramDeletePref?.isEnabled = false
            }
            is GrammarModel.State.Failed -> {
                gramStatusPref?.summary = "下载失败：${s.message}。点按重试（会接着上次的进度）"
                gramDeletePref?.isEnabled = d?.gramInstalled == true && !GrammarModel.busy
            }
            else -> {
                val installed = d?.gramInstalled == true
                gramStatusPref?.summary = if (d == null) {
                    "正在读取…"
                } else if (installed) {
                    val v = d.gramVersion?.take(10)
                    "已安装（${GrammarModel.mb(d.gramSize)}${if (v != null) "，官方 $v 版" else ""}）"
                } else {
                    "未下载。点按下载（约 400 MB，建议连接 Wi-Fi）"
                }
                gramDeletePref?.isEnabled = installed && !GrammarModel.busy
            }
        }
    }

    private fun onGramStatusClick() {
        val ctx = requireContext()
        when {
            GrammarModel.busy -> AlertDialog.Builder(ctx)
                .setTitle("取消下载？")
                .setMessage("已下载的部分会保留，下次接着下载。")
                .setPositiveButton("取消下载") { _, _ -> GrammarModel.cancel() }
                .setNegativeButton("继续下载", null)
                .create()
                .showWarm(destructive = true)
            !GrammarModel.installed(ctx) -> UpdateUi.confirmDownload(
                ctx = ctx,
                title = "下载万象语法模型",
                sizeBytes = 402L * 1024 * 1024,
                detail = "语法模型可大幅提升整句长句联想准确度。下载支持后台保活与断点续传。"
            ) {
                GrammarModel.start(ctx)
            }
            else -> checkGramUpdate()
        }
    }

    private fun checkGramUpdate() {
        val ctx = requireContext()
        if (GrammarModel.busy) return
        Toast.makeText(ctx, "正在检查…", Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching { GrammarModel.fetchRemote() }
                .onSuccess { r ->
                    if (!GrammarModel.isNewer(ctx, r)) {
                        renderGram(GrammarModel.state.value)
                        Toast.makeText(ctx, "语法模型已是最新（官方 ${r.updated.take(10)} 版）", Toast.LENGTH_SHORT).show()
                        return@onSuccess
                    }
                    val installed = GrammarModel.installed(ctx)
                    AlertDialog.Builder(ctx)
                        .setTitle(if (installed) "语法模型有新版本" else "下载语法模型")
                        .setMessage(
                            "官方 ${r.updated.take(10)} 版，${GrammarModel.mb(r.size)}，来源：${r.source}。" +
                                (if (installed) "\n\n下载完成前继续使用旧模型，完成后自动替换。" else "") +
                                "\n\n建议连接 Wi-Fi 后下载。"
                        )
                        .setPositiveButton(if (installed) "更新" else "下载") { _, _ ->
                            UpdateUi.confirmDownload(
                                ctx = ctx,
                                title = if (installed) "更新万象语法模型" else "下载万象语法模型",
                                sizeBytes = r.size,
                                detail = "官方 ${r.updated.take(10)} 版（来源：${r.source}）。",
                                alreadyConfirmedSize = true
                            ) {
                                GrammarModel.start(ctx)
                            }
                        }
                        .setNegativeButton("以后再说", null)
                        .create()
                        .showWarm()
                }
                .onFailure { if (it !is kotlinx.coroutines.CancellationException) Toast.makeText(ctx, it.message ?: "检查失败", Toast.LENGTH_SHORT).show() }
        }
    }

    // ---------------------------------------------------------------- 自动联想

    private fun switch(key: String, title: String, summary: String, default: Boolean, onChange: (Boolean) -> Unit) =
        androidx.preference.SwitchPreferenceCompat(requireContext()).apply {
            this.key = key
            this.title = title
            this.summary = summary
            isIconSpaceReserved = false
            isSingleLineTitle = false
            setDefaultValue(default)
            setOnPreferenceChangeListener { _, v -> onChange(v == true); true }
        }

    private fun showPredict(on: Boolean) =
        listOf(predictAmount, predictLearn, predictHidden, predictClear).forEach { it?.isVisible = on }

    private fun renderPredict(on: Boolean = context?.let(NextWords::enabled) == true) {
        val ctx = context ?: return
        showPredict(on)
        predictAmount?.summary = NextWords.amount(ctx).let { "${it.title}：${it.summary}" }
        val app = ctx.applicationContext
        lifecycleScope.launch {
            val (hidden, learned) = withContext(Dispatchers.IO) { NextWords.hidden(app).size to NextWords.learnedCount(app) }
            predictHidden?.summary = if (hidden == 0) "长按联想出来的词，可以让它以后不再出现" else "$hidden 个，点按可以放回来"
            predictClear?.summary = if (learned == 0) "还没有记录" else "记了 $learned 条，点按清空"
            predictClear?.isEnabled = learned > 0
        }
    }

    private fun choosePredictAmount() {
        val ctx = requireContext()
        val all = PredictAmount.entries
        AlertDialog.Builder(ctx)
            .setTitle("联想出多少？")
            .setSingleChoiceItems(all.map { WarmPaperUi.choice(ctx, it.title, it.summary) }.toTypedArray(), all.indexOf(NextWords.amount(ctx))) { d, i ->
                d.dismiss()
                androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).edit().putString(NextWords.PREF_AMOUNT, all[i].key).apply()
                renderPredict()
            }
            .setNegativeButton("取消", null).create().showWarm()
    }

    private fun editPredictHidden() {
        val ctx = requireContext()
        val words = NextWords.hidden(ctx)
        if (words.isEmpty()) return
        val picked = BooleanArray(words.size)
        AlertDialog.Builder(ctx)
            .setTitle("把哪些词放回来？")
            .setMultiChoiceItems(words.toTypedArray(), picked) { _, i, on -> picked[i] = on }
            .setPositiveButton("放回来") { _, _ ->
                NextWords.unhide(ctx, words.filterIndexed { i, _ -> picked[i] })
                renderPredict()
            }
            .setNegativeButton("取消", null).create().showWarm()
    }

    private fun clearPredict() {
        val ctx = requireContext()
        AlertDialog.Builder(ctx)
            .setTitle("清空联想记录？")
            .setMessage("只忘掉你常接着打的词，打字学到的词和不再显示的词都不受影响。")
            .setPositiveButton("清空") { _, _ ->
                NextWords.clearLearned(ctx)
                renderPredict()
            }
            .setNegativeButton("取消", null).create().showWarm(destructive = true)
    }
}
