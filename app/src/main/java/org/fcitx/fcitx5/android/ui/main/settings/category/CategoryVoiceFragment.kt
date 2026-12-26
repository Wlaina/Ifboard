/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「语音输入」分类页
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.ai.AiEndpoint
import org.fcitx.fcitx5.android.ifboard.voice.DoubaoVoice
import org.fcitx.fcitx5.android.ifboard.voice.OfflineAsr
import org.fcitx.fcitx5.android.ifboard.voice.OfflineVoiceModel
import org.fcitx.fcitx5.android.ifboard.voice.PreciseVoiceModel
import org.fcitx.fcitx5.android.ifboard.voice.VoiceAi
import org.fcitx.fcitx5.android.ifboard.voice.VoiceHotwords
import org.fcitx.fcitx5.android.ifboard.voice.VoiceModel
import org.fcitx.fcitx5.android.ifboard.voice.VoiceRefiner
import org.fcitx.fcitx5.android.input.inline.SchemeChip
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryVoiceFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryVoice>()

    private var basePref: Preference? = null
    private var precisePref: Preference? = null
    private var enabledPref: Preference? = null
    private var preciseSwitch: Preference? = null
    private var hotwordsPref: Preference? = null
    private var doubaoSwitch: Preference? = null
    private var doubaoKey: Preference? = null
    private var doubaoResource: Preference? = null
    private var doubaoTest: Preference? = null
    private var doubaoClear: Preference? = null
    private var aiCategory: PreferenceCategory? = null
    private var aiPref: Preference? = null
    private var aiSetupPref: Preference? = null
    private var aiModelPref: Preference? = null

    private val sp get() = PreferenceManager.getDefaultSharedPreferences(requireContext())

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        screen.addSection("语音输入时") {
            addManaged(AppPrefs.getInstance().keyboard, "preferred_voice_input")
            addSwitch(SchemeChip.PREF_VOICE, "说话时显示当前方案", "菜单栏上的小标签，写着在用离线、AI 还是手机系统的识别")
        }
        screen.addSection("离线识别") {
            basePref = addKeyedPreference("ifb_offline_voice_status", "离线语音") {
                onModel(OfflineVoiceModel, "删除后，语音输入改用手机系统的识别，多数需要联网。")
            }
            enabledPref = addSwitch(
                OfflineVoiceModel.PREF_ENABLED, "语音输入优先用离线识别", ""
            ) { renderSaved() }
            precisePref = addKeyedPreference("ifb_voice_precise_status", "精准识别") {
                onModel(PreciseVoiceModel, "删除后，只留下边说边出的文字，不再整句改准。")
            }
            preciseSwitch = addSwitch(VoiceRefiner.PREF_PRECISE, "说完一句再改准一遍", "关掉更省电") {
                reload()
                renderSaved()
            }
            hotwordsPref = addSwitch(
                VoiceHotwords.PREF, "认识你常用的词", "打字时学到的人名、术语，说话时也更容易认对。只在手机上用"
            ) { reload() }
        }
        screen.addSection("豆包语音（可以不用）") {
            doubaoSwitch = addSwitch(DoubaoVoice.PREF_ENABLED, "优先用豆包识别", "说中文和英文时用它，要联网。连不上时自动换成离线或系统识别") { renderSaved() }
            doubaoKey = addKeyedPreference("ifb_voice_doubao_key", "豆包密钥") { editDoubao() }
            doubaoResource = addKeyedPreference(DoubaoVoice.PREF_RESOURCE, "开通的是哪一种") { chooseDoubaoResource() }
            doubaoTest = addKeyedPreference("ifb_voice_doubao_test", "试着连一下", "发半秒静音过去，看密钥能不能用") { testDoubao() }
            doubaoClear = addKeyedPreference("ifb_voice_doubao_clear", "删掉豆包密钥") { clearDoubao() }
        }
        aiCategory = screen.addSection("AI（可以不用）") {
            aiPref = addKeyedPreference(VoiceAi.PREF, "让 AI 改准") { chooseAi() }
            aiSetupPref = addKeyedPreference("ifb_voice_ai_setup", "AI 接口") { navigateWithAnim(SettingsRoute.CategoryAi()) }
            aiModelPref = addKeyedPreference(VoiceAi.PREF_MODEL, "听录音用的模型") { editModel() }
        }
        // 只看两个文件夹，很快。等到后台读完再显示的话，进页面后一排选项会突然冒出来
        disk = readDisk(requireContext())
        render()
    }

    private fun PreferenceGroup.addSwitch(key: String, title: String, summary: String, onChange: () -> Unit = {}) =
        SwitchPreferenceCompat(context).apply {
            this.key = key
            this.title = title
            this.summary = summary
            isIconSpaceReserved = false
            isSingleLineTitle = false
            setDefaultValue(true)
            setOnPreferenceChangeListener { _, _ -> onChange(); true }
        }.also { addPreference(it) }

    /** 开关要等存好以后再读 */
    private fun renderSaved() {
        view?.post { if (isAdded) render() }
    }

    /** 下次说话时按新设置重新加载 */
    private fun reload() = OfflineAsr.releaseAsync()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(OfflineVoiceModel.state, PreciseVoiceModel.state) { a, b -> a to b }.collect { (a, b) ->
                    // 下载完、失败或删掉后，磁盘上的东西变了
                    if (!working(a) || !working(b)) refreshDisk()
                    render()
                }
            }
        }
    }

    private fun working(s: VoiceModel.State) = s is VoiceModel.State.Downloading || s is VoiceModel.State.Unpacking

    /** 模型装没装、占多大：在后台读好再显示 */
    private var disk: Map<VoiceModel, Long>? = null
    private var diskJob: Job? = null

    private fun readDisk(app: android.content.Context) =
        listOf(OfflineVoiceModel, PreciseVoiceModel).filter { it.installed(app) }.associateWith { it.sizeOnDisk(app) }

    private fun refreshDisk() {
        if (diskJob?.isActive == true) return
        val app = context?.applicationContext ?: return
        diskJob = lifecycleScope.launch {
            disk = withContext(Dispatchers.IO) { readDisk(app) }
            render()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshDisk()
        VoiceRefiner.resetAi()
        DoubaoVoice.resetPause()
        render()
    }

    private fun modelSummary(m: VoiceModel, intro: String): String = when (val s = m.state.value) {
        is VoiceModel.State.Downloading ->
            "正在下载 ${m.mb(s.done)} / ${m.mb(s.total)}（${s.done * 100 / s.total.coerceAtLeast(1)}%），点按可取消"
        is VoiceModel.State.Unpacking -> "正在解压…"
        is VoiceModel.State.Failed -> "下载失败：${s.message}。点按重试（会接着上次的进度）"
        else -> disk.let { d ->
            when {
                d == null -> "正在读取…"
                m in d -> "$intro\n已下载（${m.mb(d.getValue(m))}），点按可删除"
                else -> "$intro\n未下载，点按下载（${m.mb(m.SIZE)}）"
            }
        }
    }

    private fun render() {
        val ctx = context ?: return
        val base = disk?.containsKey(OfflineVoiceModel) == true
        val precise = disk?.containsKey(PreciseVoiceModel) == true
        basePref?.summary = modelSummary(OfflineVoiceModel, "中英文混着说也行，边说边出字，声音不离开手机")
        precisePref?.summary = modelSummary(PreciseVoiceModel, "每说完一句，整句再听一遍改准。中英混说时差别最明显")
        enabledPref?.isVisible = base
        precisePref?.isVisible = base || precise || PreciseVoiceModel.busy
        preciseSwitch?.isVisible = base && precise
        hotwordsPref?.isVisible = base && precise
        val doubao = DoubaoVoice.configured(ctx)
        listOf(doubaoSwitch, doubaoResource, doubaoTest, doubaoClear).forEach { it?.isVisible = doubao }
        doubaoKey?.summary = if (doubao) "已保存，只存在这台手机上"
        else "火山引擎官方的语音识别，认得很准。要在它的控制台开通「豆包流式语音识别」，把密钥填到这里。说的话会发给它，费用由它收取"
        doubaoResource?.summary = DoubaoVoice.resource(ctx).title
        // AI 是接在离线识别后面的，没有离线识别就用不上
        aiCategory?.isVisible = base
        // 改用手机系统的识别时，后面这几步都不会走到
        val offline = OfflineVoiceModel.enabled(ctx)
        enabledPref?.summary = if (offline) "关掉后改用手机系统的识别"
        else "现在用手机系统的识别。「改准一遍」「常用的词」和 AI 要打开它才有用"
        preciseSwitch?.isEnabled = offline
        // 常用词是在「改准一遍」那一步用的
        hotwordsPref?.isEnabled = offline && VoiceRefiner.preciseEnabled(ctx)
        listOf(aiPref, aiSetupPref, aiModelPref).forEach { it?.isEnabled = offline }
        val ai = VoiceAi.of(ctx)
        aiPref?.summary = "${ai.title}：${ai.summary}"
        aiSetupPref?.isVisible = ai != VoiceAi.Off
        val url = AiEndpoint.url(ctx)
        aiSetupPref?.summary = when {
            url.isEmpty() || (ai == VoiceAi.Fix && !AiEndpoint.ready(ctx)) -> "还没设置，点这里去设置"
            else -> AiEndpoint.displayName(url)
        }
        aiModelPref?.isVisible = ai == VoiceAi.Cloud && url.isNotEmpty()
        aiModelPref?.summary = VoiceAi.model(ctx).ifEmpty { "还没填，点这里填" }
    }

    private fun onModel(m: VoiceModel, deleteNote: String) {
        val ctx = requireContext()
        when {
            m.busy -> AlertDialog.Builder(ctx)
                .setTitle("取消下载？")
                .setMessage("已下载的部分会保留，下次接着下载。")
                .setPositiveButton("取消下载") { _, _ -> m.cancel() }
                .setNegativeButton("继续下载", null).create().showWarm(destructive = true)
            m.installed(ctx) -> AlertDialog.Builder(ctx)
                .setTitle("删除${m.label}模型？")
                .setMessage("$deleteNote 需要时可以重新下载。")
                .setPositiveButton("删除") { _, _ ->
                    m.delete(ctx)
                    disk = disk.orEmpty() - m
                    render()
                }
                .setNegativeButton("取消", null).create().showWarm(destructive = true)
            else -> AlertDialog.Builder(ctx)
                .setTitle("下载${m.label}模型？")
                .setMessage("约 ${m.mb(m.SIZE)}，建议连 Wi-Fi 下载。来自 sherpa-onnx 官方发布页，下载后会核对文件。识别全在手机上完成，声音不会上传。")
                .setPositiveButton("下载") { _, _ -> m.start(ctx) }
                .setNegativeButton("以后再说", null).create().showWarm()
        }
    }

    private fun editDoubao() {
        val ctx = requireContext()
        formDialog(
            ctx, "豆包密钥",
            "打开火山引擎控制台的「豆包语音」，新版控制台复制 API Key，只填第一格。旧版控制台把 Access Token 填第一格、APP ID 填第二格。加密后只存在这台手机上"
        ) { ui, box ->
            val had = DoubaoVoice.configured(ctx)
            val key = ui.edit(box, if (had) "已保存，留空则不改" else "API Key 或 Access Token", secret = true)
            val app = ui.edit(box, "APP ID（新版控制台不用填）", if (had) DoubaoVoice.appId(ctx) else "")
            val save = save@{
                val k = key.text.toString().trim()
                val a = app.text.toString().trim()
                if ((k + a).any { it.code !in 33..126 }) return@save "里面有空格或中文，再检查一下"
                if (k.isEmpty() && !had) return@save "还没填密钥"
                DoubaoVoice.save(ctx, k.ifEmpty { DoubaoVoice.key(ctx) }, a)
                render()
                testDoubao()
                null
            }
            save
        }
    }

    private fun chooseDoubaoResource() {
        val ctx = requireContext()
        val all = DoubaoVoice.Resource.entries
        AlertDialog.Builder(ctx)
            .setTitle("开通的是哪一种？")
            .setSingleChoiceItems(all.map { "豆包流式语音识别 " + it.title }.toTypedArray(), all.indexOf(DoubaoVoice.resource(ctx))) { d, i ->
                d.dismiss()
                sp.edit().putString(DoubaoVoice.PREF_RESOURCE, all[i].name).apply()
                DoubaoVoice.resetPause()
                render()
                testDoubao()
            }
            .setNegativeButton("取消", null).create().showWarm()
    }

    private var testingDoubao = false

    private fun testDoubao() {
        val ctx = context ?: return
        if (testingDoubao) return
        testingDoubao = true
        doubaoTest?.summary = "正在连接…"
        DoubaoVoice.check(ctx) { why ->
            testingDoubao = false
            doubaoTest?.summary = if (why == null) "能用，对着键盘说话试试" else "没成功：$why"
        }
    }

    private fun clearDoubao() {
        val ctx = requireContext()
        AlertDialog.Builder(ctx)
            .setTitle("删掉豆包密钥？")
            .setMessage("语音输入会改用离线识别或手机系统的识别。")
            .setPositiveButton("删掉") { _, _ ->
                DoubaoVoice.save(ctx, "", "")
                render()
            }
            .setNegativeButton("取消", null).create().showWarm(destructive = true)
    }

    private fun chooseAi() {
        val all = VoiceAi.entries
        AlertDialog.Builder(requireContext())
            .setTitle("让 AI 改准")
            .setSingleChoiceItems(all.map { WarmPaperUi.choice(requireContext(), it.title, it.summary) }.toTypedArray(), all.indexOf(VoiceAi.of(requireContext()))) { d, i ->
                d.dismiss()
                sp.edit().putString(VoiceAi.PREF, all[i].key).apply()
                VoiceRefiner.resetAi()
                render()
                if (all[i] == VoiceAi.Cloud && AiEndpoint.url(requireContext()).isNotEmpty() && VoiceAi.model(requireContext()).isEmpty()) editModel()
            }
            .setNegativeButton("取消", null).create().showWarm()
    }

    private fun editModel() {
        val ctx = requireContext()
        val url = AiEndpoint.url(ctx)
        formDialog(
            ctx, "听录音用的模型", "填${AiEndpoint.displayName(url)}的语音识别模型名，照网站上写的填。只会聊天的模型听不了录音"
        ) { ui, box ->
            val e = ui.edit(box, "模型名", VoiceAi.model(ctx).ifEmpty { VoiceAi.suggestedModel(url) })
            val save = save@{
                val name = e.text.toString().trim()
                if (name.any { it.isWhitespace() }) return@save "模型名里不能有空格"
                sp.edit().putString(VoiceAi.PREF_MODEL, name).apply()
                VoiceRefiner.resetAi()
                render()
                null
            }
            save
        }
    }
}
