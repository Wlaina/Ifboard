/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「常用」分类页 —— 启用键盘、试打、输入方案、整句状态与语音输入。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.Manifest
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.BackgroundStart
import org.fcitx.fcitx5.android.ifboard.GrammarModel
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.SmsCodeHelper
import org.fcitx.fcitx5.android.ifboard.voice.OfflineVoiceModel
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategoryCommonFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryCommon>()

    private var enablePref: Preference? = null
    private var smsOtpPref: SwitchPreferenceCompat? = null
    private var grammarEntryPref: Preference? = null
    private var voiceStatusPref: Preference? = null
    private var voiceDeletePref: Preference? = null
    private var bgStartPref: Preference? = null

    private val smsPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshSmsSummary()
        }

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context

        screen.addSection("启用键盘") {
            enablePref = addKeyedPreference(
                key = "ifb_common_enable_ime",
                title = "启用与切换 Ifboard 键盘"
            ) {
                when {
                    !InputMethodUtil.isEnabled() -> InputMethodUtil.startSettingsActivity(ctx)
                    !InputMethodUtil.isSelected() -> InputMethodUtil.showPicker()
                    else -> InputMethodUtil.showPicker()
                }
            }
        }

        screen.addSection("试一试") {
            addPreference(TryInputPreference(ctx).apply {
                key = "ifb_common_try_input"
            })
        }

        screen.addSection("输入方案") {
            addKeyedPreference(
                key = "ifb_common_im_list",
                title = "输入法与中文方案管理",
                summary = "管理中文 Rime（雾凇全拼 / 小鹤双拼）与英文输入法；日常也可在键盘菜单里快速切换方案"
            ) {
                navigateWithAnim(SettingsRoute.InputMethodList)
            }
            addKeyedPreference(
                key = "ifb_common_rime_deploy",
                title = "重新部署 Rime 词库",
                summary = "立即重载输入方案配置、语法模型与同步词库"
            ) { pref ->
                pref.summary = "正在重新部署…"
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { IfboardSync.rimeDeploy() }
                    pref.summary = "立即重载输入方案配置、语法模型与同步词库"
                    this@CategoryCommonFragment.context?.let { Toast.makeText(it, "Rime 已重新部署", Toast.LENGTH_SHORT).show() }
                }
            }
            smsOtpPref = SwitchPreferenceCompat(ctx).apply {
                key = "ifb_sms_otp_ctrl"
                title = "短信验证码自动复制"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                isPersistent = false
                isChecked = SmsCodeHelper.isEnabled(ctx)
                setOnPreferenceChangeListener { _, newValue ->
                    val on = newValue == true
                    SmsCodeHelper.setEnabled(ctx, on)
                    if (on && !SmsCodeHelper.hasSmsPermission(ctx)) {
                        smsPermissionLauncher.launch(
                            arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                        )
                    }
                    refreshSmsSummary()
                    true
                }
            }.also { addPreference(it) }
        }

        screen.addSection("整句输入") {
            grammarEntryPref = addKeyedPreference(
                key = "ifb_common_grammar_entry",
                title = "万象语法模型",
                summary = "查看安装状态与下载管理"
            ) {
                navigateWithAnim(SettingsRoute.CategoryDictionary("ifb_gram_status"))
            }
        }

        screen.addSection("语音输入") {
            addManaged(
                AppPrefs.getInstance().keyboard,
                "show_voice_input_button",
                "preferred_voice_input"
            )
            voiceStatusPref = addKeyedPreference(
                key = "ifb_offline_voice_status",
                title = "中英离线语音模型"
            ) { onVoiceStatusClick() }
            addPreference(SwitchPreferenceCompat(ctx).apply {
                key = OfflineVoiceModel.PREF_ENABLED
                title = "语音输入优先用离线识别"
                summary = "已下载模型时，中文 / 英文语音在手机本地识别：不联网、声音不离开手机，边说边出字"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                setDefaultValue(true)
            })
            voiceDeletePref = addKeyedPreference(
                key = "ifb_offline_voice_delete",
                title = "删除离线语音模型",
                summary = "释放空间，语音输入改回系统识别服务"
            ) {
                AlertDialog.Builder(ctx)
                    .setTitle("删除离线语音模型？")
                    .setMessage("删除后需要重新下载才能离线识别。")
                    .setPositiveButton("删除") { _, _ ->
                        OfflineVoiceModel.delete(ctx)
                        renderVoice(OfflineVoiceModel.state.value)
                    }
                    .setNegativeButton("取消", null)
                    .create()
                    .showWarm(destructive = true)
            }
        }

        screen.addSection("系统权限") {
            bgStartPref = addKeyedPreference(
                key = "ifb_common_bg_start",
                title = "后台弹出界面权限",
                summary = "允许从键盘打开设置、剪贴板编辑和语音麦克风授权页"
            ) {
                BackgroundStart.openPermissionPage(requireActivity())
            }
        }

        refreshAllDynamicStates()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                OfflineVoiceModel.state.collect { renderVoice(it) }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                GrammarModel.state.collect { renderGrammarShortcut(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAllDynamicStates()
    }

    private fun refreshAllDynamicStates() {
        refreshEnableStatus()
        refreshSmsSummary()
        renderGrammarShortcut(GrammarModel.state.value)
        renderVoice(OfflineVoiceModel.state.value)
        refreshBgStartSummary()
    }

    private fun refreshEnableStatus() {
        val pref = enablePref ?: return
        val enabled = InputMethodUtil.isEnabled()
        val selected = InputMethodUtil.isSelected()
        when {
            !enabled -> {
                pref.title = "尚未启用 Ifboard 键盘"
                pref.summary = "点此打开系统「语言与输入法」勾选 Ifboard，再切为当前输入法"
            }
            !selected -> {
                pref.title = "已启用，尚未设为默认输入法"
                pref.summary = "点此弹出系统输入法选择器并选中 Ifboard"
            }
            else -> {
                pref.title = "Ifboard 键盘已就绪"
                pref.summary = "当前已选为默认输入法；点此可随时切换其他输入法"
            }
        }
    }

    private fun refreshSmsSummary() {
        val ctx = context ?: return
        val enabled = SmsCodeHelper.isEnabled(ctx)
        smsOtpPref?.isChecked = enabled
        smsOtpPref?.summary = when {
            !enabled -> "已关闭；开启后可自动提取短信验证码并显示在工具栏"
            SmsCodeHelper.hasSmsPermission(ctx) -> "已就绪 · 收到验证码短信将自动复制并在工具栏一键粘贴"
            else -> "已开启，等待授予「读取/接收短信」权限（重新开关一次或前往系统权限页授权）"
        }
    }

    private fun refreshBgStartSummary() {
        val ctx = context ?: return
        val allowed = BackgroundStart.isAllowed(ctx)
        bgStartPref?.summary = when (allowed) {
            true -> "已允许 · 可正常从键盘打开设置、语音授权与剪贴板编辑页"
            false -> "未允许 · 小米 / vivo 等机型默认拦截，点此前往系统权限页开启「后台弹出界面」"
            null -> "若点击键盘里的设置或剪贴板编辑没有反应，点此检查系统「后台弹出界面」权限"
        }
    }

    private fun renderGrammarShortcut(state: GrammarModel.State) {
        val ctx = context ?: return
        val installed = GrammarModel.installed(ctx)
        grammarEntryPref?.summary = when (state) {
            is GrammarModel.State.Downloading ->
                "正在下载 ${GrammarModel.mb(state.done)} / ${GrammarModel.mb(state.total)} · 点此前往词库页管理"
            is GrammarModel.State.Verifying -> "正在校验模型 · 点此前往词库页查看"
            else -> if (installed) {
                val ver = GrammarModel.installedVersion(ctx)?.take(10)
                "已安装（${GrammarModel.mb(GrammarModel.file(ctx).length())}${if (ver != null) "，官方 $ver 版" else ""}）· 点此前往词库页管理"
            } else {
                "未下载 · 安装后整句和双拼首选更准，点此前往词库页下载"
            }
        }
    }

    private fun renderVoice(state: OfflineVoiceModel.State) {
        val ctx = context ?: return
        val installed = OfflineVoiceModel.installed(ctx)
        voiceStatusPref?.summary = when (state) {
            is OfflineVoiceModel.State.Downloading ->
                "正在下载 ${OfflineVoiceModel.mb(state.done)} / ${OfflineVoiceModel.mb(state.total)}（${state.done * 100 / state.total.coerceAtLeast(1)}%），点按可取消"
            is OfflineVoiceModel.State.Unpacking -> "正在校验并解压…"
            is OfflineVoiceModel.State.Failed -> "下载失败：${state.message}。点按重试（会接着上次的进度）"
            else -> if (installed) {
                "已安装（${OfflineVoiceModel.mb(OfflineVoiceModel.sizeOnDisk(ctx))}，sherpa-onnx 中英混合流式模型）"
            } else {
                "未下载。点按下载（约 ${OfflineVoiceModel.mb(OfflineVoiceModel.SIZE)}，建议连接 Wi-Fi）"
            }
        }
        voiceDeletePref?.isEnabled = installed && !OfflineVoiceModel.busy
    }

    private fun onVoiceStatusClick() {
        val ctx = requireContext()
        when {
            OfflineVoiceModel.busy -> AlertDialog.Builder(ctx)
                .setTitle("取消下载？")
                .setMessage("已下载的部分会保留，下次接着下载。")
                .setPositiveButton("取消下载") { _, _ -> OfflineVoiceModel.cancel() }
                .setNegativeButton("继续下载", null)
                .create()
                .showWarm(destructive = true)
            OfflineVoiceModel.installed(ctx) ->
                Toast.makeText(ctx, "离线语音模型已安装", Toast.LENGTH_SHORT).show()
            else -> AlertDialog.Builder(ctx)
                .setTitle("下载离线语音模型")
                .setMessage(
                    "k2-fsa/sherpa-onnx 官方发布的中英混合流式识别模型（带标点），约 ${OfflineVoiceModel.mb(OfflineVoiceModel.SIZE)}，" +
                        "下载后会校验 SHA-256 再解压。\n\n识别完全在手机上进行，声音不会上传。建议连接 Wi-Fi 后下载。"
                )
                .setPositiveButton("下载") { _, _ -> OfflineVoiceModel.start(ctx) }
                .setNegativeButton("以后再说", null)
                .create()
                .showWarm()
        }
    }
}

/** 暖纸风格内嵌「试一试」输入测试卡片（普通输入框 + 密码输入框） */
private class TryInputPreference(context: Context) : Preference(context) {

    init {
        layoutResource = R.layout.ifb_pref_try_input
        isSelectable = false
        isPersistent = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val ctx = holder.itemView.context
        val p = WarmPaperUi.palette(ctx)
        fun styleInput(et: EditText?) {
            et ?: return
            et.setTextColor(p.text)
            et.setHintTextColor(p.muted)
            et.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = WarmPaperUi.dpf(ctx, 12f)
                setColor(p.surface)
                setStroke(maxOf(1, WarmPaperUi.dp(ctx, 1f)), p.borderStrong)
            }
        }
        styleInput(holder.findViewById(R.id.ifb_try_plain_input) as? EditText)
        styleInput(holder.findViewById(R.id.ifb_try_password_input) as? EditText)
    }
}
