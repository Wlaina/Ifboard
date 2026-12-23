/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「翻译」分类页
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
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.ifboard.ModelDownload
import org.fcitx.fcitx5.android.ifboard.SecretStore
import org.fcitx.fcitx5.android.ifboard.ai.AiEndpoint
import org.fcitx.fcitx5.android.ifboard.translate.OfflineTranslate
import org.fcitx.fcitx5.android.ifboard.translate.OfflineTranslator
import org.fcitx.fcitx5.android.ifboard.translate.Translate
import org.fcitx.fcitx5.android.ifboard.translate.TranslateLangs
import org.fcitx.fcitx5.android.ifboard.translate.TranslateService
import org.fcitx.fcitx5.android.ifboard.translate.TranslateSource
import org.fcitx.fcitx5.android.input.inline.SchemeChip
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryTranslateFragment : CategoryPreferenceFragment() {

    private val args by lazyRoute<SettingsRoute.CategoryTranslate>()
    private var sourcePref: Preference? = null
    private var langsPref: Preference? = null
    private var packs: PreferenceCategory? = null
    private val packPrefs = LinkedHashMap<String, Preference>()
    private var custom: PreferenceCategory? = null
    private var servicePref: Preference? = null
    private var setupPref: Preference? = null
    private var stylePref: Preference? = null
    private var testPref: Preference? = null
    private var testing = false

    /** 哪些语言包已经装好，在后台读 */
    private var installed: Set<String>? = null
    private var diskJob: Job? = null

    private val sp get() = PreferenceManager.getDefaultSharedPreferences(requireContext())

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        screen.addSection("用什么翻译") {
            sourcePref = addKeyedPreference(TranslateSource.PREF, "翻译方式") { chooseSource() }
            langsPref = addKeyedPreference(TranslateLangs.PREF, "翻译栏里的语言") { chooseLangs() }
            addPreference(SwitchPreferenceCompat(context).apply {
                key = SchemeChip.PREF_TRANSLATE
                title = "翻译时显示当前方案"
                summary = "输入框右边的小标签，写着是哪家在翻译"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                setDefaultValue(true)
            })
        }
        packs = screen.addSection("离线语言包") {}
        custom = screen.addSection("自己的接口") {
            servicePref = addKeyedPreference(TranslateService.PREF, "用哪个接口") { chooseService() }
            setupPref = addKeyedPreference("ifb_translate_setup", "账号和密钥") { setup() }
            stylePref = addKeyedPreference(Translate.PREF_AI_STYLE, "翻译风格") { editStyle() }
            testPref = addKeyedPreference("ifb_translate_test", "测试一下", "翻一句话，看能不能用") { test() }
        }
        buildPacks()
        render()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var known = emptySet<String>()
                OfflineTranslate.states.collect {
                    // 有语言包下完、取消或失败了，才去看磁盘
                    if (it.keys != known) refreshDisk()
                    known = it.keys
                    render()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshDisk()
        render()
    }

    private fun refreshDisk() {
        val app = context?.applicationContext ?: return
        val langs = packPrefs.keys.toList()
        diskJob?.cancel()
        diskJob = lifecycleScope.launch {
            installed = withContext(Dispatchers.IO) { langs.filter { OfflineTranslate.packInstalled(app, it) }.toSet() }
            render()
        }
    }

    /** 只列出翻译栏里用得到的语言 */
    private fun buildPacks() {
        val cat = packs ?: return
        cat.removeAll()
        packPrefs.clear()
        if (!OfflineTranslator.supported) {
            cat.addKeyedPreference("ifb_translate_pack_none", "这台手机用不了离线翻译", "需要 64 位的 Android 9 或更新的系统")
            return
        }
        TranslateLangs.shown(requireContext()).filter { it.code != "en" }.forEach { l ->
            val code = TranslateLangs.offline(l.code)
            packPrefs[code] = cat.addKeyedPreference("ifb_translate_pack_$code", l.name) { onPack(code) }
        }
        cat.addKeyedPreference(
            "ifb_translate_pack_about", "怎么用",
            "英语不用单独下载。中文和日语互译，就下载中文、日语两个包。文字不会离开手机。模型来自 Mozilla，和 Firefox 的网页翻译相同"
        )
    }

    private fun render() {
        val ctx = context ?: return
        val source = Translate.source(ctx)
        sourcePref?.summary = "${source.label}：${source.note}"
        langsPref?.summary = TranslateLangs.shown(ctx).joinToString("、") { it.name }
        val states = OfflineTranslate.states.value
        packPrefs.forEach { (code, pref) ->
            val size = ModelDownload.mb(OfflineTranslate.packSize(code))
            pref.summary = when (val s = states[code]) {
                is OfflineTranslate.State.Waiting -> "排队中，点按可取消"
                is OfflineTranslate.State.Downloading ->
                    "正在下载 ${ModelDownload.mb(s.done)} / ${ModelDownload.mb(s.total)}（${s.done * 100 / s.total.coerceAtLeast(1)}%），点按可取消"
                is OfflineTranslate.State.Failed -> "下载失败：${s.message}。点按重试（会接着上次的进度）"
                null -> when {
                    installed == null -> "正在读取…"
                    code in installed!! -> "已下载（$size），点按可删除"
                    else -> "未下载，点按下载（$size）"
                }
            }
        }
        val on = source == TranslateSource.Custom
        val service = Translate.service(ctx)
        custom?.isVisible = on
        servicePref?.summary = "${service.label}：${service.note}"
        stylePref?.isVisible = service == TranslateService.Ai
        stylePref?.summary = sp.getString(Translate.PREF_AI_STYLE, "").orEmpty().ifEmpty { "没有特别要求。可以写「口语一点」「像商务邮件」" }
        val ready = when (service) {
            TranslateService.Ai -> {
                setupPref?.title = "AI 接口"
                setupPref?.summary = if (AiEndpoint.ready(ctx)) "${AiEndpoint.displayName(AiEndpoint.url(ctx))} · ${AiEndpoint.model(ctx)}" else "还没设置，点这里去设置"
                AiEndpoint.ready(ctx)
            }
            TranslateService.DeepL -> {
                val url = sp.getString(Translate.PREF_DEEPL_URL, "").orEmpty()
                val ok = url.isNotEmpty() || SecretStore.has(ctx, Translate.SECRET_DEEPL)
                keySummary(ok, if (url.isEmpty()) "已填好，用 DeepL 官方接口" else "已填好 · $url")
            }
            TranslateService.Azure -> keySummary(SecretStore.has(ctx, Translate.SECRET_AZURE), "已填好")
            TranslateService.Baidu -> keySummary(
                SecretStore.has(ctx, Translate.SECRET_BAIDU) && !sp.getString(Translate.PREF_BAIDU_ID, "").isNullOrEmpty(), "已填好"
            )
        }
        testPref?.isVisible = ready
    }

    private fun keySummary(ok: Boolean, text: String): Boolean {
        setupPref?.title = "账号和密钥"
        setupPref?.summary = if (ok) text else "还没填，点这里填"
        return ok
    }

    private fun chooseSource() {
        val all = TranslateSource.entries.filter { it != TranslateSource.Offline || OfflineTranslator.supported }
        AlertDialog.Builder(requireContext())
            .setTitle("翻译方式")
            .setSingleChoiceItems(all.map { WarmPaperUi.choice(requireContext(), it.label, it.note) }.toTypedArray(), all.indexOf(Translate.source(requireContext()))) { d, i ->
                d.dismiss()
                sp.edit().putString(TranslateSource.PREF, all[i].key).apply()
                render()
            }
            .setNegativeButton("取消", null).create().showWarm()
    }

    private fun chooseLangs() {
        val all = TranslateLangs.ALL
        val picked = TranslateLangs.shown(requireContext()).map { it.code }.toMutableSet()
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle("翻译栏里的语言")
            .setMultiChoiceItems(all.map { it.name }.toTypedArray(), BooleanArray(all.size) { all[it].code in picked }) { d, i, on ->
                if (on) picked += all[i].code else picked -= all[i].code
                (d as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = picked.size >= 2
            }
            .setPositiveButton("保存") { _, _ ->
                TranslateLangs.setShown(requireContext(), picked)
                installed = null
                buildPacks()
                refreshDisk()
                render()
            }
            .setNegativeButton("取消", null).create()
        dialog.showWarm()
    }

    private fun onPack(code: String) {
        val ctx = requireContext()
        val name = TranslateLangs.name(code)
        val state = OfflineTranslate.states.value[code]
        when {
            state is OfflineTranslate.State.Waiting -> OfflineTranslate.cancel(code)
            state is OfflineTranslate.State.Downloading -> AlertDialog.Builder(ctx)
                .setTitle("取消下载？")
                .setMessage("已下载的部分会保留，下次接着下载。")
                .setPositiveButton("取消下载") { _, _ -> OfflineTranslate.cancel(code) }
                .setNegativeButton("继续下载", null).create().showWarm(destructive = true)
            state is OfflineTranslate.State.Failed -> OfflineTranslate.download(ctx, code)
            installed?.contains(code) == true -> AlertDialog.Builder(ctx)
                .setTitle("删除${name}语言包？")
                .setMessage("删除后，没有网络时就不能翻译$name。需要时可以重新下载。")
                .setPositiveButton("删除") { _, _ ->
                    OfflineTranslate.delete(ctx, code)
                    refreshDisk()
                }
                .setNegativeButton("取消", null).create().showWarm(destructive = true)
            else -> OfflineTranslate.download(ctx, code)
        }
    }

    // ---------------------------------------------------------------- 自己的接口

    private fun chooseService() {
        val all = TranslateService.entries
        AlertDialog.Builder(requireContext())
            .setTitle("用哪个接口")
            .setSingleChoiceItems(all.map { WarmPaperUi.choice(requireContext(), it.label, it.note) }.toTypedArray(), all.indexOf(Translate.service(requireContext()))) { d, i ->
                d.dismiss()
                sp.edit().putString(TranslateService.PREF, all[i].key).apply()
                testPref?.summary = "翻一句话，看能不能用"
                render()
            }
            .setNegativeButton("取消", null).create().showWarm()
    }

    private fun setup() {
        val ctx = requireContext()
        fun keyHint(secret: String, text: String) = if (SecretStore.has(ctx, secret)) "已保存，留空则不改" else text
        when (Translate.service(ctx)) {
            TranslateService.Ai -> navigateWithAnim(SettingsRoute.CategoryAi())
            TranslateService.DeepL -> formDialog(
                ctx, "DeepL / DeepLX", "用官方接口只填密钥。自己搭的 DeepLX 填地址，有访问密码再填密钥"
            ) { ui, box ->
                val key = ui.edit(box, keyHint(Translate.SECRET_DEEPL, "密钥"), secret = true)
                val url = ui.edit(box, "地址（用官方的就留空）", sp.getString(Translate.PREF_DEEPL_URL, "").orEmpty())
                val save = save@{
                    val u = url.text.toString().trim()
                    val fixed = if (u.isEmpty()) "" else AiEndpoint.normalizeUrl(u) ?: return@save "地址不对。公网地址要用 https 开头"
                    val k = key.text.toString().trim()
                    // 换了服务器就不能再把原来的密钥发过去
                    if (fixed != sp.getString(Translate.PREF_DEEPL_URL, "").orEmpty() || k.isNotEmpty()) SecretStore.set(ctx, Translate.SECRET_DEEPL, k)
                    if (fixed.isEmpty() && !SecretStore.has(ctx, Translate.SECRET_DEEPL)) return@save "还没填密钥"
                    sp.edit().putString(Translate.PREF_DEEPL_URL, fixed).apply()
                    saved()
                }
                save
            }
            TranslateService.Azure -> formDialog(ctx, "微软翻译", "在 Azure 门户新建「翻译」资源，在「密钥和终结点」里能看到这两项") { ui, box ->
                val key = ui.edit(box, keyHint(Translate.SECRET_AZURE, "密钥"), secret = true)
                val region = ui.edit(box, "区域，例如 eastasia", sp.getString(Translate.PREF_AZURE_REGION, "").orEmpty())
                val save = save@{
                    val k = key.text.toString().trim()
                    if (k.isEmpty() && !SecretStore.has(ctx, Translate.SECRET_AZURE)) return@save "还没填密钥"
                    if (k.isNotEmpty()) SecretStore.set(ctx, Translate.SECRET_AZURE, k)
                    sp.edit().putString(Translate.PREF_AZURE_REGION, region.text.toString().trim().lowercase().replace(" ", "")).apply()
                    saved()
                }
                save
            }
            TranslateService.Baidu -> formDialog(ctx, "百度翻译", "在百度翻译开放平台开通「通用文本翻译」，开发者信息里能看到这两项") { ui, box ->
                val id = ui.edit(box, "APP ID", sp.getString(Translate.PREF_BAIDU_ID, "").orEmpty())
                val key = ui.edit(box, keyHint(Translate.SECRET_BAIDU, "密钥"), secret = true)
                val save = save@{
                    val i = id.text.toString().trim()
                    val k = key.text.toString().trim()
                    if (i.isEmpty()) return@save "还没填 APP ID"
                    if (k.isEmpty() && !SecretStore.has(ctx, Translate.SECRET_BAIDU)) return@save "还没填密钥"
                    if (k.isNotEmpty()) SecretStore.set(ctx, Translate.SECRET_BAIDU, k)
                    sp.edit().putString(Translate.PREF_BAIDU_ID, i).apply()
                    saved()
                }
                save
            }
        }
    }

    private fun saved(): String? {
        testPref?.summary = "翻一句话，看能不能用"
        render()
        return null
    }

    private fun editStyle() = formDialog(requireContext(), "翻译风格", "告诉 AI 你想要什么样的译文，留空就按原文的语气") { ui, box ->
        val e = ui.edit(box, "例如：口语一点", sp.getString(Translate.PREF_AI_STYLE, "").orEmpty())
        val save: () -> String? = {
            sp.edit().putString(Translate.PREF_AI_STYLE, e.text.toString().trim().take(200)).apply()
            render()
            null
        }
        save
    }

    private fun test() {
        if (testing) return
        testing = true
        val app = requireContext().applicationContext
        testPref?.summary = "正在测试…"
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Translate.custom(app, "今天天气真好", "zh-CN", "en") } }
            testing = false
            testPref?.summary = r.fold(
                { "能用。「今天天气真好」→「${it.take(60)}」" },
                { "没成功：${it.message?.takeIf { m -> m.any { c -> c in '\u4e00'..'\u9fff' } } ?: "没有连上"}" }
            )
        }
    }
}
