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
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.pinyin.PinyinDictManager
import org.fcitx.fcitx5.android.data.pinyin.dict.LibIMEDictionary
import org.fcitx.fcitx5.android.ifboard.ContextSuggest
import org.fcitx.fcitx5.android.ifboard.DictLearnManager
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

class CategoryDictionaryFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    override val canTryKeyboard get() = true

    private val args by lazyRoute<SettingsRoute.CategoryDictionary>()

    private var chineseDictPref: Preference? = null
    private var pinyinDictPref: Preference? = null
    private var emailPref: Preference? = null
    private var rimeIcePref: Preference? = null
    private var wanxiangUpdatePref: Preference? = null
    private var gramStatusPref: Preference? = null
    private var gramDeletePref: Preference? = null
    private var contextPref: androidx.preference.SwitchPreferenceCompat? = null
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
                summary = "检查软件、词库和模型后执行同步"
            ) { startActivity(Intent(requireContext(), UpdateCenterActivity::class.java)) }

            chineseDictPref = addKeyedPreference(
                key = "ifb_dict_chinese",
                title = "当前拼音词库"
            ) { onChineseDictClick() }

            pinyinDictPref = addKeyedPreference(
                key = "ifb_dict_pinyin_dict",
                titleRes = R.string.pinyin_dict,
                summary = "支持 .scel、.txt、.yaml、.ini 等格式，可分类管理与导入导出"
            ) {
                navigateWithAnim(SettingsRoute.PinyinDict(""))
            }

            addPreference(ListPreference(ctx).apply {
                key = UserDicts.PREF_PLACE
                title = "自定义编码候选顺序"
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
                title = "检查雾凇词库更新"
            ) { onRimeIceClick() }

            wanxiangUpdatePref = addKeyedPreference(
                key = "ifb_dict_wanxiang_update",
                title = "检查万象词库更新"
            ) { onWanxiangUpdateClick() }
        }

        screen.addSection("语法模型") {
            gramStatusPref = addKeyedPreference(
                key = "ifb_gram_status",
                title = "语法模型"
            ) { onGramStatusClick() }

            addKeyedPreference(
                key = "ifb_gram_update",
                title = "检查语法模型更新",
                summary = "支持后台下载和断点续传"
            ) { checkGramUpdate() }

            contextPref = switch(ContextSuggest.PREF, "根据上文调整候选顺序", CONTEXT_NOTE, false) { ContextSuggest.set(ctx, it) }
                .also { addPreference(it) }

            gramDeletePref = addKeyedPreference(
                key = "ifb_gram_delete",
                title = "删除语法模型",
                summary = "释放存储空间"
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
            addPreference(switch(NextWords.PREF, "下一词联想", "根据上文推荐词语和标点，仅在本机处理", false) {
                if (it) NextWords.start(ctx) else NextWords.release()
                renderPredict(it)
            })
            predictAmount = addKeyedPreference(NextWords.PREF_AMOUNT, "联想词数量") { choosePredictAmount() }
            predictLearn = switch(NextWords.PREF_LEARN, "优先显示常用词", "关闭后仅使用内置词库", true) {
                NextWords.reloadHabits(ctx)
            }.also { addPreference(it) }
            predictHidden = addKeyedPreference("ifb_predict_hidden", "已屏蔽的联想词") { editPredictHidden() }
            predictClear = addKeyedPreference("ifb_predict_clear", "清空联想记录") { clearPredict() }
            // 没打开时一开始就收着，不然进页面会弹一下再收回去
            showPredict(NextWords.enabled(ctx))
        }

        screen.addSection("词库学习") {
            addPreference(switch(
                DictLearnManager.PREF_SKIP_ON_DELETE,
                "忽略立即删除的词",
                "上屏后立即退格的词不计入学习记录",
                false
            ) {
                DictLearnManager.setSkipOnDelete(ctx, it)
            })
            addPreference(switch(
                DictLearnManager.PREF_LOCK,
                "锁定词序",
                "暂停更新词频和学习新词",
                false
            ) {
                DictLearnManager.setLocked(ctx, it)
            })
            addManaged(AppPrefs.getInstance().keyboard, "ifb_candidate_learned_mark")
            addPreference(switch(
                DictLearnManager.PREF_DELETE_RESTORE,
                "删除候选词后提示撤销",
                "",
                false
            ) {
                DictLearnManager.setDeleteRestoreEnabled(ctx, it)
            })
        }

        screen.addSection("隐私模式") {
            privateManual = switch(PrivateMode.PREF_MANUAL, "隐私模式", "暂停词语学习、剪贴板记录、截图记录和同步", false) {
                PrivateMode.setManual(it)
            }.apply { isPersistent = false }.also { addPreference(it) }
            // 加进页面时会先按默认值来一遍，所以放在后面
            privateManual?.isChecked = PrivateMode.manual
            addPreference(switch(PrivateMode.PREF_AUTO, "无痕浏览时自动启用", "适用于请求无痕输入的应用。面具图标表示隐私模式已启用。", true) {
                PrivateMode.setAuto(it)
            })
        }

        screen.addSection("补全与短语") {
            addKeyedPreference(
                key = "ifb_dict_completions",
                title = "常用语",
                summary = "输入前 4 个字母后显示补全建议"
            ) {
                ctx.startActivity(android.content.Intent(ctx, org.fcitx.fcitx5.android.ifboard.CompletionsActivity::class.java))
            }
            emailPref = addKeyedPreference(key = "ifb_dict_email_suffix", title = "邮箱后缀") {
                navigateWithAnim(SettingsRoute.EmailSuffix)
            }
            addKeyedPreference(
                key = "ifb_dict_learned_words",
                title = "已学习的词",
                summary = "删除操作将同步至其他设备"
            ) {
                ctx.startActivity(android.content.Intent(ctx, org.fcitx.fcitx5.android.ifboard.LearnedWordsActivity::class.java))
            }
            addKeyedPreference(
                key = "ifb_dict_quick_phrase",
                titleRes = R.string.quickphrase_editor,
                summary = "输入缩写展开短语"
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
                summary = "用于应用短语、词典或方案变更"
            ) { pref ->
                pref.summary = "正在重新部署…"
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { IfboardSync.rimeDeploy() }
                    pref.summary = "用于应用短语、词典或方案变更"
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
        val gramSize: Long,
        val userDictTotal: Int,
        val userDictEnabled: Int
    )

    private var disk: Disk? = null
    private var diskJob: kotlinx.coroutines.Job? = null

    private fun refreshDisk() {
        val app = context?.applicationContext ?: return
        diskJob?.cancel()
        diskJob = lifecycleScope.launch {
            disk = withContext(Dispatchers.IO) {
                val gram = GrammarModel.installed(app)
                val userDicts = runCatching {
                    PinyinDictManager.listDictionaries().filterIsInstance<LibIMEDictionary>()
                }.getOrDefault(emptyList())
                Disk(
                    wxActive = WanxiangDict.active(app),
                    wxVersion = WanxiangDict.installedVersion(app),
                    wxDate = WanxiangDict.installedDate(app),
                    ice = RimeIceDict.localInfo(app),
                    gramInstalled = gram,
                    gramVersion = if (gram) GrammarModel.installedVersion(app) else null,
                    gramSize = if (gram) GrammarModel.file(app).length() else 0L,
                    userDictTotal = userDicts.size,
                    userDictEnabled = userDicts.count { it.isEnabled }
                )
            }
            renderAll()
        }
    }

    private fun renderAll() {
        emailPref?.summary = if (org.fcitx.fcitx5.android.ifboard.EmailSuffix.enabled) "已打开，打完「名字@」就提示" else "已关闭"
        disk?.let { d ->
            pinyinDictPref?.summary = if (d.userDictTotal > 0) {
                "已导入 ${d.userDictTotal} 个词库（已启用 ${d.userDictEnabled} 个），支持搜索、分类与导入导出"
            } else {
                "支持 .scel、.txt、.yaml、.ini 等格式，可分类管理与导入导出"
            }
        }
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
            s is WanxiangDict.State.Restoring -> "正在恢复雾凇词库，编译完成后生效…"
            s is WanxiangDict.State.Failed -> "万象词库操作失败：${s.message}。点按重试"
            d == null -> "正在读取…"
            d.wxActive -> {
                val ver = d.wxVersion ?: WanxiangDict.VERSION
                val date = d.wxDate?.let { "（$it）" }.orEmpty()
                "万象词库 v$ver$date"
            }
            else -> {
                val info = d.ice
                val origin = if (info.fromDownloaded) "已更新版" else "内置版"
                "雾凇词库（${info.date}，$origin）"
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
                val activeMark = if (!d.wxActive) "使用中 · " else "未启用 · "
                "${activeMark}$verText（$sourceTag）"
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
            is WanxiangDict.State.Restoring -> "正在切换至雾凇词库…"
            is WanxiangDict.State.Failed -> "上次失败：${s.message}。点按重新检查"
            is WanxiangDict.State.Idle -> disk?.let { d ->
                val ver = d.wxVersion
                if (ver == null) {
                    "未下载（约 ${UpdateUi.formatSize(WanxiangDict.SIZE)}）"
                } else {
                    val date = d.wxDate?.let { " · $it" }.orEmpty()
                    val activeMark = if (d.wxActive) "使用中 · " else "已下载 · "
                    "${activeMark}v$ver$date"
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
                            "下载大小：$sizeText\n\n" +
                            "仅更新官方词库，保留设置和已学习词条。"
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
                                "缺少文件校验信息，已暂停更新。请稍后重试。"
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
                            "下载大小：$sizeText\n\n" +
                            "下载后自动校验，保留已学词。"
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
            builder.setMessage("切换至雾凇后保留已学习的词条。")
                .setPositiveButton("换回雾凇") { _, _ -> WanxiangDict.disable(ctx, delete = false) }
                .setNegativeButton("换回并删除") { _, _ -> WanxiangDict.disable(ctx, delete = true) }
        } else {
            val alreadyDownloaded = WanxiangDict.downloaded(ctx)
            val size = if (alreadyDownloaded) "已下载" else "需要下载约 ${UpdateUi.formatSize(WanxiangDict.SIZE)}，占用约 130 MB 空间"
            builder.setMessage(
                "支持全拼和双拼，保留已学习的词条。$size。\n\n" +
                    "万象词库由 amzxyz 制作，以 CC BY 4.0 许可发布，Ifboard 去掉了其中的声调。"
            ).setPositiveButton("切换至万象") { _, _ ->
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
        contextPref?.let {
            val ready = d?.gramInstalled == true
            it.isEnabled = ready
            it.summary = if (ready || d == null) CONTEXT_NOTE else "要先装上面的语法模型。$CONTEXT_NOTE"
        }
        when (s) {
            is GrammarModel.State.Checking -> {
                gramStatusPref?.summary = "正在连接官方发布页…"
                gramDeletePref?.isEnabled = false
            }
            is GrammarModel.State.Downloading -> {
                gramStatusPref?.summary =
                    "${GrammarModel.loading.after("正在下载")} ${GrammarModel.mb(s.done)} / ${GrammarModel.mb(s.total)}（${s.done * 100 / s.total.coerceAtLeast(1)}%），点按可取消"
                gramDeletePref?.isEnabled = false
            }
            is GrammarModel.State.Verifying -> {
                gramStatusPref?.summary = "正在校验…"
                gramDeletePref?.isEnabled = false
            }
            is GrammarModel.State.Failed -> {
                gramStatusPref?.summary = "下载失败：${s.message}。点击继续下载"
                gramDeletePref?.isEnabled = d?.gramInstalled == true && !GrammarModel.busy
            }
            else -> {
                val installed = d?.gramInstalled == true
                gramStatusPref?.summary = if (d == null) {
                    "正在读取…"
                } else if (installed) {
                    val v = d.gramVersion?.take(10)
                    "${GrammarModel.Kind.ofSize(d.gramSize).label}（${GrammarModel.mb(d.gramSize)}${if (v != null) "，$v 版" else ""}）"
                } else {
                    "可选下载，用于优化整句候选排序。"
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
                .setMessage("已保留下载进度。")
                .setPositiveButton("取消下载") { _, _ -> GrammarModel.cancel() }
                .setNegativeButton("继续下载", null)
                .create()
                .showWarm(destructive = true)
            else -> chooseGram()
        }
    }

    /** 两个里挑一个。装着的那个打勾，点它是检查更新 */
    private fun chooseGram() {
        val ctx = requireContext()
        val now = GrammarModel.installedKind(ctx)
        val kinds = GrammarModel.Kind.entries
        val items = kinds.map { kind ->
            val note = if (kind == GrammarModel.Kind.QWEN) "省空间，准确率接近万象，建议配雾凇词库。LufsX 制作，GPL-3.0，只能从 GitHub 下载"
            else "推荐与万象词库搭配，支持国内镜像。作者 amzxyz"
            WarmPaperUi.choice(ctx, "${kind.label} · ${kind.sizeText}", note)
        }
        AlertDialog.Builder(ctx)
            .setTitle("选择语法模型")
            .setSingleChoiceItems(items.toTypedArray(), kinds.indexOf(now)) { d, i ->
                d.dismiss()
                val kind = kinds[i]
                if (kind == now) return@setSingleChoiceItems checkGramUpdate()
                val warn = if (kind == GrammarModel.Kind.QWEN && WanxiangDict.active(ctx))
                    "万象词库推荐搭配万象模型。Qwen 小模型推荐搭配雾凇词库。\n\n" else ""
                UpdateUi.confirmDownload(
                    ctx = ctx,
                    title = kind.after("下载"),
                    sizeBytes = kind.size,
                    detail = warn + "支持后台下载和断点续传。" +
                        if (now != null) "下载好以后才换过去，${now.after("原来的")}随后删掉。" else ""
                ) { GrammarModel.start(ctx, kind) }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun checkGramUpdate() {
        val ctx = requireContext()
        if (GrammarModel.busy) return
        val kind = GrammarModel.installedKind(ctx) ?: return chooseGram()
        Toast.makeText(ctx, "正在检查…", Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching { GrammarModel.fetchRemote(kind) }
                .onSuccess { r ->
                    if (!GrammarModel.isNewer(ctx, r)) {
                        renderGram(GrammarModel.state.value)
                        Toast.makeText(ctx, "${kind.label}已是最新（${r.updated.take(10)} 版）", Toast.LENGTH_SHORT).show()
                        return@onSuccess
                    }
                    AlertDialog.Builder(ctx)
                        .setTitle("${kind.label}有新版本")
                        .setMessage(
                            "${r.updated.take(10)} 版，${GrammarModel.mb(r.size)}，来源：${r.source}。" +
                                "\n\n下载完成前继续使用旧模型，完成后自动替换。\n\n建议连接 Wi-Fi 后下载。"
                        )
                        .setPositiveButton("更新") { _, _ ->
                            UpdateUi.confirmDownload(
                                ctx = ctx,
                                title = kind.after("更新"),
                                sizeBytes = r.size,
                                detail = "${r.updated.take(10)} 版（来源：${r.source}）。",
                                alreadyConfirmedSize = true
                            ) {
                                GrammarModel.start(ctx, kind)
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
            predictHidden?.summary = if (hidden == 0) "长按联想词可屏蔽" else "已屏蔽 $hidden 个词"
            predictClear?.summary = if (learned == 0) "暂无记录" else "共 $learned 条"
            predictClear?.isEnabled = learned > 0
        }
    }

    private fun choosePredictAmount() {
        val ctx = requireContext()
        val all = PredictAmount.entries
        AlertDialog.Builder(ctx)
            .setTitle("联想词数量")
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
            .setTitle("恢复已屏蔽的词")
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
            .setMessage("仅清除联想记录，保留已学习词条和屏蔽列表。")
            .setPositiveButton("清空") { _, _ ->
                NextWords.clearLearned(ctx)
                renderPredict()
            }
            .setNegativeButton("取消", null).create().showWarm(destructive = true)
    }

    private companion object {
        const val CONTEXT_NOTE = "根据已输入的内容调整候选顺序"
    }
}
