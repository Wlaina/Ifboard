/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「词库」分类页 —— 万象语法模型、词库同步与部署、短语及词典管理。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.ClipData
import android.content.ClipboardManager as SystemClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ifboard.GrammarModel
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.buildDocumentsProviderIntent
import org.fcitx.fcitx5.android.utils.buildPrimaryStorageIntent
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import org.fcitx.fcitx5.android.utils.toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CategoryDictionaryFragment : CategoryPreferenceFragment() {

    private val args by lazyRoute<SettingsRoute.CategoryDictionary>()

    private var gramStatusPref: Preference? = null
    private var gramDeletePref: Preference? = null
    private var syncNowPref: Preference? = null
    private var syncing = false

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)

        screen.addSection("万象语法模型") {
            gramStatusPref = addKeyedPreference(
                key = "ifb_gram_status",
                title = "万象语法模型"
            ) { onGramStatusClick() }

            addKeyedPreference(
                key = "ifb_gram_update",
                title = "检查语法模型更新",
                summary = "从万象官方检查更新，支持后台保活与自动断点续传（GitHub 连不上时改用国内镜像）"
            ) { checkGramUpdate() }

            gramDeletePref = addKeyedPreference(
                key = "ifb_gram_delete",
                title = "删除语法模型",
                summary = "释放约 400 MB 空间，候选排序会回到不用语法模型的状态"
            ) {
                AlertDialog.Builder(ctx)
                    .setTitle("删除语法模型？")
                    .setMessage("删除后需要重新下载才能使用。")
                    .setPositiveButton("删除") { _, _ ->
                        GrammarModel.delete(ctx)
                        renderGram(GrammarModel.state.value)
                    }
                    .setNegativeButton("取消", null)
                    .create()
                    .showWarm(destructive = true)
            }
        }

        screen.addSection("词库同步与部署") {
            syncNowPref = addKeyedPreference(
                key = "ifb_dict_sync_now",
                title = "立即同步词库与设置",
                summary = lastSyncText(ctx)
            ) { pref ->
                if (syncing) return@addKeyedPreference
                syncing = true
                pref.summary = "正在同步词库、个人设置、自定义短语与补全词条…"
                lifecycleScope.launch {
                    try {
                        runCatching { IfboardSync.syncNow(ctx) }
                            .onSuccess { r ->
                                sp.edit().putLong("ifb_webdav_last", System.currentTimeMillis()).apply()
                                val via = if (IfboardSync.usesCloud()) "经云中转" else "经 WebDAV"
                                this@CategoryDictionaryFragment.context?.let {
                                    Toast.makeText(
                                        it,
                                        "已同步（$via）：词库上传 ${r.uploaded} 个，合并 ${r.downloaded} 个（${r.devices.size} 台其他设备）",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }.onFailure {
                                this@CategoryDictionaryFragment.context?.let { c -> Toast.makeText(c, it.message ?: "同步失败", Toast.LENGTH_LONG).show() }
                            }
                    } finally {
                        syncing = false
                        this@CategoryDictionaryFragment.context?.let { pref.summary = lastSyncText(it) }
                    }
                }
            }

            addKeyedPreference(
                key = "ifb_dict_rime_deploy",
                title = "重新部署 Rime 词库",
                summary = "改完自定义短语、词典或方案配置后点此重新编译加载"
            ) { pref ->
                pref.summary = "正在重新部署…"
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { IfboardSync.rimeDeploy() }
                    pref.summary = "改完自定义短语、词典或方案配置后点此重新编译加载"
                    this@CategoryDictionaryFragment.context?.let { Toast.makeText(it, "Rime 已重新部署", Toast.LENGTH_SHORT).show() }
                }
            }

            val deviceId = IfboardSync.installationId(ctx) ?: "未生成（首次启用 Rime 后自动生成）"
            addKeyedPreference(
                key = "ifb_dict_device_id",
                title = "本机 Rime 设备号",
                summary = "$deviceId · 同步通道：${if (IfboardSync.usesCloud()) "云中转" else "WebDAV"}（点此复制）"
            ) {
                val id = IfboardSync.installationId(ctx)
                if (id != null) {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? SystemClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Rime Device ID", id))
                    Toast.makeText(ctx, "已复制设备号：$id", Toast.LENGTH_SHORT).show()
                }
            }
        }

        screen.addSection("短语与词典") {
            addKeyedPreference(
                key = "ifb_dict_completions",
                title = "个人补全词条",
                summary = "邮箱、地址等常打的内容：打到前 4 个字母就出现在候选里，和电脑端同步。常打的新词（如 Ifboard）会自动学习"
            ) {
                ctx.startActivity(android.content.Intent(ctx, org.fcitx.fcitx5.android.ifboard.CompletionsActivity::class.java))
            }
            addKeyedPreference(
                key = "ifb_dict_learned_words",
                title = "学到的词",
                summary = "查看或删除自动学到的新词；删除后会加入共享屏蔽表，跨设备同步也不会再恢复"
            ) {
                ctx.startActivity(android.content.Intent(ctx, org.fcitx.fcitx5.android.ifboard.LearnedWordsActivity::class.java))
            }
            addKeyedPreference(
                key = "ifb_dict_quick_phrase",
                titleRes = R.string.quickphrase_editor,
                summary = "管理快捷短语缩写展开条目"
            ) {
                navigateWithAnim(SettingsRoute.QuickPhraseList)
            }
            addKeyedPreference(
                key = "ifb_dict_custom_phrase",
                title = "拼音自定义短语",
                summary = "添加或编辑置顶候选短语（Fcitx 拼音引擎）"
            ) {
                navigateWithAnim(SettingsRoute.PinyinCustomPhrase)
            }
            addKeyedPreference(
                key = "ifb_dict_pinyin_dict",
                titleRes = R.string.pinyin_dict,
                summary = "导入或管理扩展词库与细胞词库（.dict / .scel）"
            ) {
                navigateWithAnim(SettingsRoute.PinyinDict(""))
            }
            addKeyedPreference(
                key = "ifb_dict_table_im",
                titleRes = R.string.table_im,
                summary = "导入或管理五笔、仓颉等码表词库"
            ) {
                navigateWithAnim(SettingsRoute.TableInputMethods)
            }
            addKeyedLongClickPreference(
                key = "ifb_dict_browse_dir",
                titleRes = R.string.browse_user_data_dir,
                summary = "在系统文件管理器中打开 Rime 词典、custom_phrase.txt 与配置目录",
                onClick = {
                    try {
                        ctx.startActivity(buildDocumentsProviderIntent())
                    } catch (e: Exception) {
                        ctx.toast(e)
                    }
                },
                onLongClick = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ({
                    try {
                        ctx.startActivity(buildPrimaryStorageIntent())
                    } catch (e: Exception) {
                        ctx.toast(e)
                    }
                }) else null
            )
        }

        renderGram(GrammarModel.state.value)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                GrammarModel.state.collect { renderGram(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        renderGram(GrammarModel.state.value)
        context?.let { if (!syncing) syncNowPref?.summary = lastSyncText(it) }
    }

    private fun renderGram(s: GrammarModel.State) {
        val ctx = context ?: return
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
                gramDeletePref?.isEnabled = GrammarModel.installed(ctx) && !GrammarModel.busy
            }
            else -> {
                val installed = GrammarModel.installed(ctx)
                gramStatusPref?.summary = if (installed) {
                    val v = GrammarModel.installedVersion(ctx)?.take(10)
                    "已安装（${GrammarModel.mb(GrammarModel.file(ctx).length())}${if (v != null) "，官方 $v 版" else ""}）"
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
            !GrammarModel.installed(ctx) -> GrammarModel.start(ctx)
            else -> checkGramUpdate()
        }
    }

    private fun checkGramUpdate() {
        val ctx = requireContext()
        if (GrammarModel.busy) return
        Toast.makeText(ctx, "正在检查…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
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
                        .setPositiveButton(if (installed) "更新" else "下载") { _, _ -> GrammarModel.start(ctx) }
                        .setNegativeButton("以后再说", null)
                        .create()
                        .showWarm()
                }
                .onFailure { Toast.makeText(ctx, it.message ?: "检查失败", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun lastSyncText(ctx: Context): String {
        val t = PreferenceManager.getDefaultSharedPreferences(ctx).getLong("ifb_webdav_last", 0)
        return if (t == 0L) "尚未同步过 · 请先在「同步」页配置网盘或云中转"
        else "上次同步：" + SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(t)) +
            if (IfboardSync.usesCloud()) " · 云中转" else " · WebDAV"
    }
}
