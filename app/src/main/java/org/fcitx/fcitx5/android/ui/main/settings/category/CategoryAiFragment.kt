/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「AI 接口」分类页。翻译和语音共用这一份，不填就完全不用。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.Context
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.ifboard.SecretStore
import org.fcitx.fcitx5.android.ifboard.ai.AiEndpoint
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.setup.GuideUi
import org.fcitx.fcitx5.android.utils.lazyRoute

/** 一两个输入框的小对话框。[onSave] 返回错误说明时对话框不关 */
internal fun formDialog(
    ctx: Context, title: String, note: String?, save: String = "保存",
    build: (GuideUi, LinearLayout) -> () -> String?
) {
    val ui = GuideUi(ctx)
    val box = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        val p = WarmPaperUi.dp(ctx, 20f)
        setPadding(p, WarmPaperUi.dp(ctx, 4f), p, 0)
    }
    if (note != null) ui.label(box, note)
    val onSave = build(ui, box)
    val status = ui.status(box)
    val dialog = AlertDialog.Builder(ctx)
        .setTitle(title)
        .setView(android.widget.ScrollView(ctx).apply { addView(box) })
        .setPositiveButton(save, null)
        .setNegativeButton("取消", null)
        .create()
        .showWarm()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val error = onSave()
        if (error == null) dialog.dismiss() else ui.show(status, error, error = true)
    }
}

class CategoryAiFragment : CategoryPreferenceFragment() {

    private val args by lazyRoute<SettingsRoute.CategoryAi>()
    private var servicePref: Preference? = null
    private var keyPref: Preference? = null
    private var modelPref: Preference? = null
    private var testPref: Preference? = null
    private var clearPref: Preference? = null
    private var busy = false

    private val sp get() = PreferenceManager.getDefaultSharedPreferences(requireContext())

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        screen.addSection("接口") {
            servicePref = addKeyedPreference("ifb_ai_service", "服务") { chooseService() }
            keyPref = addKeyedPreference("ifb_ai_key", "密钥") { editKey() }
            modelPref = addKeyedPreference("ifb_ai_model_pick", "模型") { chooseModel() }
            testPref = addKeyedPreference("ifb_ai_test", "测试一下", "发一句话，看能不能收到回复") { test() }
            clearPref = addKeyedPreference("ifb_ai_clear", "清除 AI 接口", "删掉地址、模型和密钥") {
                AlertDialog.Builder(requireContext())
                    .setTitle("清除 AI 接口？")
                    .setMessage("地址、模型和密钥都会从这台手机上删掉。")
                    .setPositiveButton("清除") { _, _ ->
                        sp.edit().remove(AiEndpoint.PREF_URL).remove(AiEndpoint.PREF_MODEL).apply()
                        SecretStore.set(requireContext(), AiEndpoint.SECRET, "")
                        render()
                    }
                    .setNegativeButton("取消", null).create().showWarm(destructive = true)
            }
        }
        screen.addSection("说明") {
            addKeyedPreference(
                "ifb_ai_about", "这个不是必须的",
                "不设置也能正常打字、翻译和语音输入。设置后，只有用到 AI 翻译或 AI 语音时，那一句话才会发给你选的服务。费用由那家服务收取"
            )
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val ctx = context ?: return
        val url = AiEndpoint.url(ctx)
        val model = AiEndpoint.model(ctx)
        val hasKey = SecretStore.has(ctx, AiEndpoint.SECRET)
        servicePref?.summary = if (url.isEmpty()) "还没选。点这里选一家，或填自己的地址" else {
            val name = AiEndpoint.displayName(url)
            if (name in url) name else "$name · $url"
        }
        keyPref?.summary = if (hasKey) "已保存，只存在这台手机上" else "在那家服务的网站上申请，粘贴到这里"
        modelPref?.summary = model.ifEmpty { "还没选" }
        keyPref?.isVisible = url.isNotEmpty()
        modelPref?.isVisible = url.isNotEmpty()
        testPref?.isVisible = url.isNotEmpty() && model.isNotEmpty()
        clearPref?.isVisible = url.isNotEmpty() || hasKey
    }

    private fun chooseService() {
        val presets = AiEndpoint.PRESETS
        val labels = presets.map { if (it.note.isEmpty()) it.name else "${it.name}（${it.note}）" } + "自己填地址…"
        val url = AiEndpoint.url(requireContext())
        val now = if (url.isEmpty()) -1 else presets.indexOfFirst { it.url == url }.let { if (it < 0) presets.size else it }
        AlertDialog.Builder(requireContext())
            .setTitle("用哪家服务？")
            .setSingleChoiceItems(labels.toTypedArray(), now) { d, i ->
                d.dismiss()
                if (i < presets.size) setUrl(presets[i].url) else editUrl()
            }
            .setNegativeButton("取消", null).create().showWarm()
    }

    private fun setUrl(url: String) {
        // 换了一家，原来的密钥和模型都对不上了；密钥也不能发给别家
        if (url != AiEndpoint.url(requireContext())) {
            sp.edit().putString(AiEndpoint.PREF_URL, url).remove(AiEndpoint.PREF_MODEL).apply()
            SecretStore.set(requireContext(), AiEndpoint.SECRET, "")
        }
        testPref?.summary = "发一句话，看能不能收到回复"
        render()
        editKey()
    }

    private fun editUrl() {
        val old = AiEndpoint.url(requireContext())
        formDialog(
            requireContext(), "接口地址",
            "填 OpenAI 兼容的地址，一般以 /v1 结尾。家里电脑上的 Ollama 也可以，例如 192.168.1.5:11434/v1"
        ) { ui, box ->
            val e: EditText = ui.edit(box, "https://…/v1", old)
            val save = save@{
                val url = AiEndpoint.normalizeUrl(e.text.toString())
                    ?: return@save "地址不对。公网地址要用 https 开头"
                setUrl(url)
                null
            }
            save
        }
    }

    private fun editKey() {
        val ctx = requireContext()
        formDialog(ctx, "${AiEndpoint.displayName(AiEndpoint.url(ctx))} 密钥", "加密后只存在这台手机上，不会同步到别的设备。自己电脑上的服务可以留空") { ui, box ->
            val e = ui.edit(box, if (SecretStore.has(ctx, AiEndpoint.SECRET)) "已保存，留空则不改" else "粘贴密钥", secret = true)
            val save = save@{
                val key = e.text.toString().trim()
                if (key.any { it.code !in 33..126 }) return@save "密钥里有空格或中文，再检查一下"
                if (key.isNotEmpty()) SecretStore.set(ctx, AiEndpoint.SECRET, key)
                render()
                if (AiEndpoint.model(ctx).isEmpty()) chooseModel()
                null
            }
            save
        }
    }

    private fun chooseModel() {
        if (busy) return
        val ctx = requireContext()
        busy = true
        modelPref?.summary = "正在读取模型列表…"
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { AiEndpoint.models(AiEndpoint.Config(AiEndpoint.url(ctx), "", SecretStore.get(ctx, AiEndpoint.SECRET))) }
            }
            busy = false
            if (!isAdded) return@launch
            render()
            val models = r.getOrNull().orEmpty()
            if (models.isEmpty()) return@launch typeModel(r.exceptionOrNull()?.message)
            val labels = models + "自己填…"
            AlertDialog.Builder(ctx)
                .setTitle("用哪个模型？")
                .setSingleChoiceItems(labels.toTypedArray(), models.indexOf(AiEndpoint.model(ctx))) { d, i ->
                    d.dismiss()
                    if (i < models.size) saveModel(models[i]) else typeModel(null)
                }
                .setNegativeButton("取消", null).create().showWarm()
        }
    }

    private fun typeModel(error: String?) {
        val note = if (error == null) "照着那家服务网站上写的名字填" else "没读到模型列表（$error）。可以照着网站上写的名字自己填"
        formDialog(requireContext(), "模型名", note) { ui, box ->
            val e = ui.edit(box, "例如 deepseek-chat", AiEndpoint.model(requireContext()))
            val save = save@{
                val m = e.text.toString().trim()
                if (m.isEmpty()) return@save "还没填"
                saveModel(m)
                null
            }
            save
        }
    }

    private fun saveModel(m: String) {
        sp.edit().putString(AiEndpoint.PREF_MODEL, m).apply()
        testPref?.summary = "发一句话，看能不能收到回复"
        render()
    }

    private fun test() {
        if (busy) return
        val ctx = requireContext()
        val cfg = AiEndpoint.config(ctx) ?: return
        busy = true
        testPref?.summary = "正在测试…"
        lifecycleScope.launch {
            val t = System.currentTimeMillis()
            val r = withContext(Dispatchers.IO) {
                runCatching { AiEndpoint.chat(cfg, "Translate the user's message to English. Output only the translation.", "今天天气真好") }
            }
            busy = false
            testPref?.summary = r.fold(
                { "能用，${"%.1f".format((System.currentTimeMillis() - t) / 1000f)} 秒。「今天天气真好」→「${it.take(60)}」" },
                { "没成功：${it.message ?: "没有连上"}" }
            )
        }
    }
}
