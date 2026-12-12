/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「同步」分类页 —— 跨设备剪贴板与文件传输、WebDAV 网盘同步与本地剪贴板历史。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.ClipData
import android.content.ClipboardManager as SystemClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.WebDavSecret
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ifboard.clipsync.CloudDrive
import org.fcitx.fcitx5.android.ifboard.clipsync.TransferActivity
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class CategorySyncFragment : CategoryPreferenceFragment(AppPrefs.getInstance().clipboard) {

    private val args by lazyRoute<SettingsRoute.CategorySync>()

    private var clipTogglePref: SwitchPreferenceCompat? = null
    private var pairingPref: Preference? = null
    private var oneDrivePref: Preference? = null
    private var urlPref: EditTextPreference? = null
    private var providerPref: WebDavProviderSegmentPreference? = null
    private var syncNowPref: Preference? = null

    private var syncing = false
    private var testing = false
    private var oneDriveLoginJob: Job? = null

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        if (sp.getString("ifb_webdav_url", null).isNullOrBlank()) {
            sp.edit().putString("ifb_webdav_url", IfboardSync.DEFAULT_WEBDAV_URL).apply()
        }

        screen.addSection("跨设备剪贴板与文件") {
            clipTogglePref = SwitchPreferenceCompat(ctx).apply {
                key = "ifb_sync_clip_enabled"
                title = "剪贴板同步（手机 ⇄ 电脑）"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                isPersistent = false
                isChecked = ClipSync.isEnabled()
                summary = clipSyncSummary()
                setOnPreferenceChangeListener { _, newValue ->
                    val on = newValue == true
                    ClipSync.setEnabled(on)
                    summary = clipSyncSummary()
                    Handler(Looper.getMainLooper()).postDelayed({
                        clipTogglePref?.summary = clipSyncSummary()
                    }, 1200L)
                    true
                }
            }.also { addPreference(it) }

            pairingPref = addKeyedPreference(
                key = "ifb_clip_pairing",
                title = "配对码",
                summary = pairingSummary()
            ) { pref ->
                showPairingDialog(ctx) {
                    pref.summary = pairingSummary()
                    clipTogglePref?.summary = clipSyncSummary()
                }
            }

            addPreference(EditTextPreference(ctx).apply {
                key = ClipSync.PREF_RELAY_URL
                title = "云中转地址（Cloudflare）"
                dialogTitle = "云中转地址"
                dialogMessage = "填自己部署的 Ifboard 中转（仓库 cloudflare/relay），例如 https://xxx.workers.dev。" +
                    "不在同一局域网时也能实时同步；内容端到端加密，中转看不到。留空则不用。"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                summaryProvider = Preference.SummaryProvider<EditTextPreference> {
                    when {
                        it.text.isNullOrBlank() -> "未设置（不在局域网时经网盘同步）"
                        ClipSync.relayUrl() == null -> "地址格式不对：${it.text}"
                        ClipSync.isRelayConnected() -> "已连接 · ${it.text}"
                        else -> it.text
                    }
                }
                setOnBindEditTextListener {
                    it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    it.setSingleLine()
                }
                setOnPreferenceChangeListener { _, _ ->
                    Handler(Looper.getMainLooper()).post {
                        ClipSync.onRelayConfigChanged()
                    }
                    true
                }
            })

            oneDrivePref = addKeyedPreference(
                key = "ifb_sync_onedrive",
                title = "OneDrive 跨网络同步",
                summary = oneDriveSummary()
            ) {
                onOneDriveClick(ctx)
            }

            addPreference(EditTextPreference(ctx).apply {
                key = CloudDrive.PREF_CLIENT_ID
                title = "OneDrive 应用 ID"
                dialogTitle = "OneDrive 应用 ID"
                dialogMessage = "在 Azure 注册的应用（客户端）ID。留空使用 Ifboard 内置的公共 ID。"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                summaryProvider = Preference.SummaryProvider<EditTextPreference> {
                    if (it.text.isNullOrBlank()) "默认（Ifboard 内置）" else it.text
                }
                setOnBindEditTextListener {
                    it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    it.setSingleLine()
                }
            })

            addKeyedPreference(
                key = "ifb_open_transfer",
                title = "传输文件",
                summary = "选择电脑或另一台手机端到端加密互传文件与照片，查看收发记录"
            ) {
                TransferActivity.open(ctx)
            }
        }

        screen.addSection("WebDAV 同步（词库、设置与习惯）") {
            val prov = WebDavProviderSegmentPreference(ctx).apply {
                key = "ifb_webdav_provider"
                title = "WebDAV 服务商"
                isIconSpaceReserved = false
                currentUrl = sp.getString("ifb_webdav_url", IfboardSync.DEFAULT_WEBDAV_URL).orEmpty()
                onSelectUrl = { chosenUrl ->
                    sp.edit().putString("ifb_webdav_url", chosenUrl).apply()
                    urlPref?.text = chosenUrl
                }
            }
            providerPref = prov
            addPreference(prov)

            fun textPref(key: String, t: String, default: String = "", password: Boolean = false) =
                EditTextPreference(ctx).apply {
                    this.key = key
                    title = t
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setDefaultValue(default)
                    dialogTitle = t
                    if (password) {
                        summaryProvider = Preference.SummaryProvider<EditTextPreference> {
                            if (it.text.isNullOrEmpty()) "未设置" else "••••••••"
                        }
                        setOnBindEditTextListener {
                            it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                        }
                    } else {
                        summaryProvider = Preference.SummaryProvider<EditTextPreference> {
                            if (it.text.isNullOrEmpty()) "未设置" else it.text
                        }
                    }
                }

            val urlEdit = textPref("ifb_webdav_url", "服务器地址", IfboardSync.DEFAULT_WEBDAV_URL).apply {
                setOnPreferenceChangeListener { _, newValue ->
                    providerPref?.updateSelectedUrl(newValue?.toString().orEmpty())
                    true
                }
            }
            urlPref = urlEdit
            addPreference(urlEdit)
            addPreference(textPref("ifb_webdav_user", "账号"))
            addPreference(textPref("ifb_webdav_password", "密码", password = true).apply {
                preferenceDataStore = WebDavSecret.dataStore(sp)
            })
            addPreference(textPref("ifb_webdav_dir", "文件夹", "Ifboard"))

            addKeyedPreference(
                key = "ifb_webdav_test",
                title = "测试连接",
                summary = "验证 WebDAV 凭证与云端设置、触摸习惯状态"
            ) { pref ->
                if (testing) return@addKeyedPreference
                testing = true
                pref.summary = "正在测试连接…"
                lifecycleScope.launch {
                    try {
                        runCatching {
                            IfboardSync.testConnection(
                                sp.getString("ifb_webdav_url", IfboardSync.DEFAULT_WEBDAV_URL).orEmpty(),
                                sp.getString("ifb_webdav_user", "").orEmpty(),
                                WebDavSecret.get(sp),
                                sp.getString("ifb_webdav_dir", "Ifboard").orEmpty()
                            )
                        }.onSuccess { r ->
                            val touchDesc = if (r.hasCloudTouchModel) {
                                "触摸习惯 ${r.cloudTouchSamples} 条样本"
                            } else {
                                "暂无触摸习惯"
                            }
                            val settingsDesc = if (r.cloudSettingsCount > 0) {
                                "，云端设置 ${r.cloudSettingsCount} 项"
                            } else {
                                ""
                            }
                            val msg = "连接成功 · ${r.deviceDirs.size} 台设备，$touchDesc$settingsDesc"
                            pref.summary = msg
                            this@CategorySyncFragment.context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
                        }.onFailure {
                            val msg = "测试失败：${it.message ?: "请检查网络或账号"}"
                            pref.summary = msg
                            this@CategorySyncFragment.context?.let { Toast.makeText(it, msg, Toast.LENGTH_LONG).show() }
                        }
                    } finally {
                        testing = false
                    }
                }
            }

            syncNowPref = addKeyedPreference(
                key = "ifb_webdav_sync_now",
                title = "立即同步",
                summary = lastSyncText(ctx)
            ) { pref ->
                if (syncing) return@addKeyedPreference
                syncing = true
                pref.summary = "正在同步词库、个人设置、补全词条与触摸习惯…"
                lifecycleScope.launch {
                    try {
                        runCatching { IfboardSync.syncNow(ctx) }
                            .onSuccess { r ->
                                sp.edit().putLong("ifb_webdav_last", System.currentTimeMillis()).apply()
                                val touchPart = if (r.touchSynced) "，触摸习惯已同步（${r.touchSamples} 条）" else ""
                                val settingsPart = when {
                                    r.settingsUploaded > 0 || r.settingsDownloaded > 0 -> {
                                        val deployed = if (r.settingsDownloaded > 0) "并已重新部署" else ""
                                        "，设置上传 ${r.settingsUploaded} 项、拉取 ${r.settingsDownloaded} 项$deployed"
                                    }
                                    else -> ""
                                }
                                val via = if (IfboardSync.usesCloud()) "经云中转" else "经 WebDAV"
                                val compPart = if (r.completionsSynced) "，个人补全词条已同步" else ""
                                this@CategorySyncFragment.context?.let {
                                    Toast.makeText(
                                        it,
                                        "已同步（$via）：词库上传 ${r.uploaded} 个，合并 ${r.downloaded} 个（${r.devices.size} 台其他设备）$settingsPart$compPart$touchPart",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }.onFailure {
                                this@CategorySyncFragment.context?.let { c -> Toast.makeText(c, it.message ?: "同步失败", Toast.LENGTH_LONG).show() }
                            }
                    } finally {
                        syncing = false
                        this@CategorySyncFragment.context?.let { pref.summary = lastSyncText(it) }
                    }
                }
            }

            addPreference(SwitchPreferenceCompat(ctx).apply {
                key = "ifb_auto_sync_daily"
                title = "每日自动同步"
                summary = "开启后每 24 小时在后台自动同步 Rime 词库、个人设置与触摸习惯；个人补全词条和学词屏蔽表一改就马上同步"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                setDefaultValue(true)
            })
        }

        screen.addSection("本地剪贴板") {
            addAllManaged(AppPrefs.getInstance().clipboard)
            addKeyedPreference(
                key = "ifb_sync_clear_clipboard",
                titleRes = R.string.clear_clb_db,
                summary = "永久删除本机已保存的全部剪贴板历史记录"
            ) {
                AlertDialog.Builder(ctx)
                    .setTitle(R.string.clear_clb_db)
                    .setMessage(R.string.clear_clp_db_confirm)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) { ClipboardManager.nukeTable() }
                            this@CategorySyncFragment.context?.toast(R.string.done)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()
                    .showWarm(destructive = true)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        clipTogglePref?.isChecked = ClipSync.isEnabled()
        clipTogglePref?.summary = clipSyncSummary()
        pairingPref?.summary = pairingSummary()
        oneDrivePref?.summary = oneDriveSummary()
        context?.let { if (!syncing) syncNowPref?.summary = lastSyncText(it) }
    }

    override fun onDestroy() {
        oneDriveLoginJob?.cancel()
        super.onDestroy()
    }

    private fun clipSyncSummary(): String =
        if (ClipSync.isEnabled()) "状态：${ClipSync.displayStatus}" else "未开启 · 开启后与配对的电脑、手机互通文字与图片"

    private fun pairingSummary(): String =
        ClipSync.fingerprint()?.let { "已配对 · 钥匙指纹 $it（各设备一致才能互通）" }
            ?: "未配对：剪贴板同步与文件传输需要所有设备使用同一个配对码"

    private fun oneDriveSummary(): String = if (CloudDrive.isLoggedIn()) {
        "已登录 · ${CloudDrive.account() ?: "微软账号"}（点击可退出登录）"
    } else {
        "未登录 · 手机不在同一局域网时经 OneDrive「应用/Ifboard」加密中转"
    }

    private fun onOneDriveClick(ctx: Context) {
        if (CloudDrive.isLoggedIn()) {
            AlertDialog.Builder(ctx)
                .setTitle("退出 OneDrive 登录？")
                .setMessage("当前账号：${CloudDrive.account() ?: "OneDrive"}。退出后将不再经 OneDrive 中转剪贴板与文件。")
                .setPositiveButton("退出登录") { _, _ ->
                    CloudDrive.logout()
                    oneDrivePref?.summary = oneDriveSummary()
                    Toast.makeText(ctx, "已退出 OneDrive", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .create()
                .showWarm(destructive = true)
            return
        }
        oneDriveLoginJob?.cancel()
        oneDrivePref?.summary = "正在申请微软设备登录验证码…"
        oneDriveLoginJob = lifecycleScope.launch {
            val dc = runCatching { withContext(Dispatchers.IO) { CloudDrive.beginLogin() } }
                .onFailure {
                    oneDrivePref?.summary = oneDriveSummary()
                    context?.let { c -> Toast.makeText(c, it.message ?: "申请登录失败", Toast.LENGTH_LONG).show() }
                }
                .getOrNull() ?: return@launch

            val actCtx = context ?: return@launch
            val cm = actCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? SystemClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("OneDrive Code", dc.userCode))

            val dialog = AlertDialog.Builder(actCtx)
                .setTitle("登录 OneDrive")
                .setMessage(
                    "1. 验证码已自动复制：${dc.userCode}\n" +
                        "2. 点击「打开登录页」，在微软网页粘贴验证码并登录同一账号。\n" +
                        "3. 完成后回到本页面，自动生效。"
                )
                .setPositiveButton("打开登录页") { _, _ ->
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(dc.uri))) }
                }
                .setNegativeButton("取消") { _, _ ->
                    oneDriveLoginJob?.cancel()
                    oneDrivePref?.summary = oneDriveSummary()
                }
                .create()
                .showWarm()

            oneDrivePref?.summary = "等待在浏览器输入验证码 ${dc.userCode}…"
            runCatching { CloudDrive.completeLogin(dc) }
                .onSuccess { account ->
                    if (dialog.isShowing) dialog.dismiss()
                    oneDrivePref?.summary = oneDriveSummary()
                    context?.let { c -> Toast.makeText(c, "OneDrive 已登录：$account", Toast.LENGTH_LONG).show() }
                }
                .onFailure { e ->
                    if (e !is kotlinx.coroutines.CancellationException) {
                        if (dialog.isShowing) dialog.dismiss()
                        oneDrivePref?.summary = oneDriveSummary()
                        context?.let { c -> Toast.makeText(c, e.message ?: "OneDrive 登录失败", Toast.LENGTH_LONG).show() }
                    }
                }
        }
    }

    private fun showPairingDialog(ctx: Context, onChanged: () -> Unit) {
        val paired = ClipSync.isPaired()
        val items = buildList {
            add("输入配对码（来自电脑或另一台已配对的设备）")
            if (paired) add("查看本机配对码")
            add(if (paired) "生成新配对码（其他设备都需要重新输入）" else "生成新配对码（第一台设备）")
        }
        AlertDialog.Builder(ctx)
            .setTitle("剪贴板同步配对")
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    items[0] -> showPairingInput(ctx, onChanged)
                    "查看本机配对码" -> ClipSync.pairingCode()?.let { showPairingCode(ctx, it) }
                    else -> {
                        val gen = {
                            showPairingCode(ctx, ClipSync.generatePairing())
                            onChanged()
                        }
                        if (paired) AlertDialog.Builder(ctx)
                            .setTitle("生成新配对码？")
                            .setMessage("旧配对码立即失效，电脑和其他手机都要重新输入新配对码才能继续同步。")
                            .setPositiveButton("生成") { _, _ -> gen() }
                            .setNegativeButton("取消", null)
                            .create()
                            .showWarm(destructive = true)
                        else gen()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun showPairingInput(ctx: Context, onChanged: () -> Unit) {
        val edit = EditText(ctx).apply {
            hint = "XXXX-XXXX-XXXX-XXXX-XXXX-XXXX"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = null
            filters = arrayOf(InputFilter.AllCaps())
            typeface = Typeface.MONOSPACE
            isSingleLine = true
            imeOptions = EditorInfo.IME_FLAG_FORCE_ASCII or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        val box = FrameLayout(ctx).apply {
            val pad = (20 * resources.displayMetrics.density).roundToInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(edit)
        }
        AlertDialog.Builder(ctx)
            .setTitle("输入配对码")
            .setMessage("在电脑「Ifboard 控制中心 → 同步 → 剪贴板同步配对」或另一台手机上点「查看本机配对码」，把 24 位配对码输入到这里（不区分大小写，横线可省略）。")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val fp = ClipSync.setPairingCode(edit.text.toString())
                if (fp == null) {
                    Toast.makeText(ctx, "配对码格式不对：应为 24 位字母和数字", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(ctx, "已配对，钥匙指纹 $fp：请核对其他设备上显示的指纹相同", Toast.LENGTH_LONG).show()
                    onChanged()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun showPairingCode(ctx: Context, code: String) {
        val tv = TextView(ctx).apply {
            text = code
            textSize = 20f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setTextIsSelectable(false)
            val pad = (20 * resources.displayMetrics.density).roundToInt()
            setPadding(pad, pad, pad, pad / 2)
        }
        AlertDialog.Builder(ctx)
            .setTitle("本机配对码")
            .setMessage("在其他设备上输入这个配对码。它就是同步的钥匙：不要截图分享、不要发给别人。钥匙指纹：${ClipSync.fingerprint()}")
            .setView(tv)
            .setPositiveButton("完成", null)
            .create()
            .showWarm()
    }

    private fun lastSyncText(ctx: Context): String {
        val t = PreferenceManager.getDefaultSharedPreferences(ctx).getLong("ifb_webdav_last", 0)
        return if (t == 0L) "还没有同步过"
        else "上次同步：" + SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(t)) +
            if (IfboardSync.usesCloud()) " · 云中转" else " · WebDAV"
    }
}

/** 分段胶囊：在 Koofr 与坚果云之间一键切换 WebDAV 地址 */
private class WebDavProviderSegmentPreference(context: Context) : Preference(context) {

    var currentUrl: String = IfboardSync.DEFAULT_WEBDAV_URL
    var onSelectUrl: ((String) -> Unit)? = null

    init {
        layoutResource = R.layout.ifb_pref_webdav_provider
        isSelectable = false
    }

    fun updateSelectedUrl(url: String) {
        currentUrl = url
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val ctx = holder.itemView.context
        val p = WarmPaperUi.palette(ctx)

        val segment = holder.findViewById(R.id.provider_segment) ?: return
        val koofrBtn = holder.findViewById(R.id.btn_provider_koofr) as? TextView ?: return
        val jianguoBtn = holder.findViewById(R.id.btn_provider_jianguoyun) as? TextView ?: return

        segment.background = WarmPaperUi.pillDrawable(ctx, p.brandSoft, p.borderStrong, 0.8f)

        val lower = currentUrl.lowercase(Locale.ROOT)
        val isKoofr = lower.contains("koofr")
        val isJianguo = lower.contains("jianguoyun")

        styleSegment(koofrBtn, isKoofr, p)
        styleSegment(jianguoBtn, isJianguo, p)

        koofrBtn.setOnClickListener {
            currentUrl = IfboardSync.URL_KOOFR
            onSelectUrl?.invoke(IfboardSync.URL_KOOFR)
            notifyChanged()
        }
        jianguoBtn.setOnClickListener {
            currentUrl = IfboardSync.URL_JIANGUOYUN
            onSelectUrl?.invoke(IfboardSync.URL_JIANGUOYUN)
            notifyChanged()
        }
    }

    private fun styleSegment(btn: TextView, selected: Boolean, p: WarmPaperUi.Palette) {
        val ctx = btn.context
        if (selected) {
            btn.background = WarmPaperUi.pillDrawable(ctx, p.surface, p.borderStrong, 0.8f)
            btn.setTextColor(p.brandInk)
        } else {
            btn.setBackgroundColor(Color.TRANSPARENT)
            btn.setTextColor(p.textSecondary)
        }
    }
}
