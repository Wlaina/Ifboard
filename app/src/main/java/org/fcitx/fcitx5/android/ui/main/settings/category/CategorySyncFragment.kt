/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「同步与传输」分类页 —— 总开关、向导、同步内容、正在用的主同步方式与备用。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager as SystemClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.ifboard.Features
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.SyncPlan
import org.fcitx.fcitx5.android.ifboard.WebDavSecret
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ifboard.clipsync.CloudDrive
import org.fcitx.fcitx5.android.ifboard.clipsync.TransferActivity
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.setup.GuideUi
import org.fcitx.fcitx5.android.ui.setup.SyncSetupActivity
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class CategorySyncFragment : CategoryPreferenceFragment() {

    private val args by lazyRoute<SettingsRoute.CategorySync>()

    private var masterPref: SwitchPreferenceCompat? = null
    private var clipTogglePref: SwitchPreferenceCompat? = null
    private var autoTogglePref: SwitchPreferenceCompat? = null
    private var schedulePref: Preference? = null
    private var wifiPref: Preference? = null
    private var pairingPref: Preference? = null
    private var relayPref: Preference? = null
    private var webdavPref: Preference? = null
    private var webdavTestPref: Preference? = null
    private var oneDrivePref: Preference? = null
    private var oneDriveIdPref: Preference? = null
    private var backupPref: Preference? = null
    private var changePref: Preference? = null
    private var wizardPref: Preference? = null
    private var openTransferPref: Preference? = null
    private var statusSection: PreferenceCategory? = null
    private var contentSection: PreferenceCategory? = null
    private var primarySection: PreferenceCategory? = null
    private var moreSection: PreferenceCategory? = null
    private var syncNowPref: Preference? = null

    private var syncing = false
    private var testing = false

    override fun highlightTargetKey(): String? = args.highlightKey

    private fun wizard(open: String? = null) = startActivity(SyncSetupActivity.intent(requireContext(), open))

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val ctx = screen.context
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)

        fun switchPref(prefKey: String, t: String, note: String, default: Boolean, onChange: (() -> Unit)? = null) =
            SwitchPreferenceCompat(ctx).apply {
                key = prefKey
                title = t
                summary = note
                isIconSpaceReserved = false
                isSingleLineTitle = false
                setDefaultValue(default)
                setOnPreferenceChangeListener { _, _ ->
                    // 等新值写进去再按它更新
                    Handler(Looper.getMainLooper()).post { onChange?.invoke(); refresh() }
                    true
                }
            }

        masterPref = SwitchPreferenceCompat(ctx).apply {
            key = Features.PREF_SYNC
            title = "同步与传输"
            isIconSpaceReserved = false
            isSingleLineTitle = false
            isPersistent = false
            isChecked = Features.syncEnabled
            setOnPreferenceChangeListener { _, v ->
                Features.setSyncEnabled(v == true)
                refresh()
                true
            }
        }.also { screen.addPreference(it) }

        statusSection = screen.addSection("状态") {
            wizardPref = addKeyedPreference(key = "ifb_sync_wizard", title = "同步设置向导") { wizard() }
            syncNowPref = addKeyedPreference(
                key = "ifb_webdav_sync_now",
                title = "立即同步",
                summary = lastSyncText(ctx)
            ) { pref -> syncNow(ctx, pref) }
        }

        contentSection = screen.addSection("同步内容") {
            clipTogglePref = SwitchPreferenceCompat(ctx).apply {
                key = "ifb_sync_clip_enabled"
                title = "剪贴板"
                isIconSpaceReserved = false
                isSingleLineTitle = false
                isPersistent = false
                isChecked = ClipSync.isEnabled()
                summary = clipSyncSummary()
                setOnPreferenceChangeListener { _, newValue ->
                    ClipSync.setEnabled(newValue == true)
                    summary = clipSyncSummary()
                    Handler(Looper.getMainLooper()).postDelayed({
                        clipTogglePref?.summary = clipSyncSummary()
                    }, 1200L)
                    true
                }
            }.also { addPreference(it) }

            autoTogglePref = switchPref(
                SyncPlan.PREF_AUTO, "自动同步词库和设置", "改了补全词条会马上同步，其余的按下面的时间", true
            ).also { addPreference(it) }
            schedulePref = addKeyedPreference(key = SyncPlan.PREF_AUTO_INTERVAL, title = "自动同步的时间") { showSchedule(ctx) }
            wifiPref = switchPref(
                SyncPlan.PREF_AUTO_WIFI, "只在 Wi-Fi 下自动同步", "用流量时不自动同步词库和设置，手动同步不受影响", false
            ).also { addPreference(it) }
            addPreference(
                switchPref(Features.PREF_TRANSFER, "文件传输", "关闭后不收发文件，菜单和系统分享里也不再显示", true) {
                    Features.applyShareTarget()
                }
            )
            openTransferPref = addKeyedPreference(
                key = "ifb_open_transfer",
                title = "发送文件与收发记录",
                summary = "发给电脑或另一台手机，端到端加密"
            ) { TransferActivity.open(ctx) }
        }

        primarySection = screen.addSection("主同步") {
            pairingPref = addKeyedPreference(key = "ifb_clip_pairing", title = "配对码", summary = pairingSummary()) { pref ->
                showPairingDialog(ctx) {
                    pref.summary = pairingSummary()
                    clipTogglePref?.summary = clipSyncSummary()
                }
            }
            relayPref = addKeyedPreference(key = ClipSync.PREF_RELAY_URL, title = "中转地址") { wizard(SyncSetupActivity.OPEN_ADDRESS) }
            webdavPref = addKeyedPreference(key = "ifb_webdav_user", title = "WebDAV 服务器和账号") { wizard(SyncSetupActivity.OPEN_WEBDAV) }
            webdavTestPref = addKeyedPreference(
                key = "ifb_webdav_test", title = "测试连接", summary = "检查账号密码对不对"
            ) { pref -> testWebdav(pref) }
            oneDrivePref = addKeyedPreference(key = "ifb_sync_onedrive", title = "OneDrive 账号") { onOneDriveClick(ctx) }
            changePref = addKeyedPreference(
                key = SyncPlan.PREF_METHOD, title = "更换同步方式", summary = "填好的内容会留着"
            ) { wizard(SyncSetupActivity.OPEN_METHOD) }
            backupPref = addKeyedPreference(key = SyncPlan.PREF_BACKUP, title = "备用同步") { wizard(SyncSetupActivity.OPEN_BACKUP) }
        }

        moreSection = screen.addSection("更多") {
            oneDriveIdPref = EditTextPreference(ctx).apply {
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
            }.also { addPreference(it) }

            addKeyedPreference(
                key = "ifb_sync_to_backup",
                title = "备份与恢复",
                summary = "存一份完整的设置和词库，到文件或云端"
            ) { navigateWithAnim(SettingsRoute.CategoryBackup(highlightKey = "ifb_adv_export_data")) }

            val deviceIdPref = addKeyedPreference(
                key = "ifb_dict_device_id",
                title = "本机设备号",
                summary = "排查问题时才用得到，不是配对码。点这里复制"
            ) {
                lifecycleScope.launch {
                    val id = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { IfboardSync.installationId(ctx) }
                    if (id != null) {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? SystemClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Rime Device ID", id))
                        Toast.makeText(ctx, "已复制设备号：$id", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            lifecycleScope.launch {
                val id = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { IfboardSync.installationId(ctx) }
                deviceIdPref.summary = (id ?: "还没有，打一会儿字就会生成") + "。排查问题时才用得到，不是配对码。点这里复制"
            }
        }

        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    /** 上次读到的配对与同步状态，先拿它显示，免得一堆选项露一下又收回去。存下来，重开软件也有 */
    private var lastState: Pair<Boolean, Boolean>
        get() = uiState?.let { it.getBoolean("paired", false) to it.getBoolean("dict", false) } ?: (false to false)
        set(v) { uiState?.edit()?.putBoolean("paired", v.first)?.putBoolean("dict", v.second)?.apply() }
    private val uiState get() = context?.applicationContext?.getSharedPreferences("ifb_sync_page", Context.MODE_PRIVATE)
    private var refreshJob: kotlinx.coroutines.Job? = null

    /** 配对钥匙和 WebDAV 密码要经 Keystore 解密，放到后台读，读完再刷新页面 */
    private fun refresh() {
        val app = context?.applicationContext ?: return
        lastState.let { (p, d) -> render(p, d) }
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            val state = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                Features.applyShareTarget()
                ClipSync.isPaired() to IfboardSync.configured(app)
            }
            lastState = state
            render(state.first, state.second)
        }
    }

    /** 总开关关着就只剩它自己；没设置好时只留向导；只显示正在用的那种方式 */
    private fun render(paired: Boolean, dict: Boolean) {
        val ctx = context ?: return
        val on = Features.syncEnabled
        val show = on && (paired || dict)
        val main = SyncPlan.method()
        val backup = SyncPlan.backup()

        masterPref?.isChecked = on
        masterPref?.summary = if (on) "关掉后停止一切同步，相关按钮也会收起"
        else "已关闭。设置都还留着，打开就能接着用"
        statusSection?.isVisible = on
        wizardPref?.summary = when {
            !show -> "还没设置。跟着做大约 5 分钟，手机、电脑和平板就能互通"
            main == SyncPlan.Method.Lan && backup == null -> "只在同一个 Wi-Fi 里互通。点这里修改或再加一台设备"
            else -> "主同步 ${main.label}，备用${backup?.let { " " + it.label } ?: "未设置"}。点这里修改或再加一台设备"
        }
        syncNowPref?.isVisible = dict
        if (!syncing) syncNowPref?.summary = lastSyncText(ctx)

        contentSection?.isVisible = show
        clipTogglePref?.isVisible = paired && Features.clipboardAvailable
        clipTogglePref?.isChecked = ClipSync.isEnabled()
        clipTogglePref?.summary = clipSyncSummary()
        autoTogglePref?.isVisible = dict
        val auto = dict && autoTogglePref?.isChecked == true
        schedulePref?.isVisible = auto
        schedulePref?.summary = SyncPlan.autoSummary()
        wifiPref?.isVisible = auto
        openTransferPref?.isVisible = Features.transferAvailable

        primarySection?.isVisible = show
        primarySection?.title = "主同步（${main.label}）"
        pairingPref?.summary = pairingSummary()
        relayPref?.isVisible = main == SyncPlan.Method.Cloudflare
        relayPref?.summary = when {
            ClipSync.relayUrl() == null -> "地址格式不对，点这里重新填"
            ClipSync.isRelayConnected() -> "已连接"
            else -> "已填好"
        }
        webdavPref?.isVisible = main == SyncPlan.Method.WebDav
        webdavPref?.summary = webdavSummary(ctx)
        webdavTestPref?.isVisible = main == SyncPlan.Method.WebDav
        oneDrivePref?.isVisible = main == SyncPlan.Method.OneDrive
        oneDrivePref?.summary = if (CloudDrive.isLoggedIn()) "已登录 · ${CloudDrive.account() ?: "微软账号"}" else "登录已失效，点这里重新登录"
        backupPref?.summary = if (backup == null) "没有设置。主同步连不上时可以自动改走它"
        else "${backup.label}。主同步连不上时自动改走它，平时每周存一份"
        moreSection?.isVisible = show
        oneDriveIdPref?.isVisible = SyncPlan.uses(SyncPlan.Method.OneDrive)
    }

    private fun webdavSummary(ctx: Context): String {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val url = sp.getString("ifb_webdav_url", null)?.ifBlank { null } ?: IfboardSync.DEFAULT_WEBDAV_URL
        val server = when {
            "koofr" in url -> "Koofr"
            "jianguoyun" in url -> "坚果云"
            else -> Uri.parse(url).host ?: "自定义服务器"
        }
        return server + " · " + sp.getString("ifb_webdav_user", "").orEmpty()
    }

    private fun syncNow(ctx: Context, pref: Preference) {
        if (syncing) return
        syncing = true
        pref.summary = "正在同步词库、个人设置、补全词条与触摸习惯…"
        val app = ctx.applicationContext
        lifecycleScope.launch {
            val text = try {
                runCatching { IfboardSync.syncNow(app) }.fold({ r ->
                    PreferenceManager.getDefaultSharedPreferences(app).edit()
                        .putLong("ifb_webdav_last", System.currentTimeMillis()).apply()
                    buildString {
                        append("已同步（经 ${IfboardSync.lastVia(app)}）：词库上传 ${r.uploaded} 个，合并 ${r.downloaded} 个，${r.devices.size} 台其他设备")
                        if (r.settingsUploaded + r.settingsDownloaded > 0) append("，设置上传 ${r.settingsUploaded} 项、取回 ${r.settingsDownloaded} 项")
                        if (r.completionsSynced) append("，补全词条已同步")
                    }
                }, { it.message ?: "同步失败" })
            } finally {
                syncing = false
            }
            Toast.makeText(app, text, Toast.LENGTH_LONG).show()
            context?.let { pref.summary = lastSyncText(it) }
        }
    }

    private fun testWebdav(pref: Preference) {
        if (testing) return
        testing = true
        pref.summary = "正在测试连接…"
        val sp = PreferenceManager.getDefaultSharedPreferences(requireContext())
        lifecycleScope.launch {
            try {
                pref.summary = runCatching {
                    IfboardSync.testConnection(
                        sp.getString("ifb_webdav_url", IfboardSync.DEFAULT_WEBDAV_URL).orEmpty(),
                        sp.getString("ifb_webdav_user", "").orEmpty(),
                        WebDavSecret.get(sp),
                        sp.getString("ifb_webdav_dir", "Ifboard").orEmpty()
                    )
                }.fold(
                    { "连接成功 · 云端有 ${it.deviceDirs.size} 台设备的词库、${it.cloudSettingsCount} 项设置" },
                    { "测试失败：${it.message ?: "请检查网络或账号"}" }
                )
            } finally {
                testing = false
            }
        }
    }

    // ---------------------------------------------------------------- 自动同步的时间

    private fun showSchedule(ctx: Context) {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val fixed = sp.getString(SyncPlan.PREF_AUTO_MODE, null) == "times"
        val min = sp.getString(SyncPlan.PREF_AUTO_INTERVAL, null)?.toIntOrNull() ?: SyncPlan.DEFAULT_INTERVAL_MIN
        val labels = SyncPlan.INTERVALS.map { it.second } + "每天固定的几个时间…"
        val now = if (fixed) labels.lastIndex else SyncPlan.INTERVALS.indexOfFirst { it.first == min }
        AlertDialog.Builder(ctx)
            .setTitle("多久自动同步一次？")
            .setSingleChoiceItems(labels.toTypedArray(), now) { d, i ->
                d.dismiss()
                if (i == labels.lastIndex) showTimes(ctx)
                else {
                    sp.edit().putString(SyncPlan.PREF_AUTO_MODE, "interval")
                        .putString(SyncPlan.PREF_AUTO_INTERVAL, SyncPlan.INTERVALS[i].first.toString()).apply()
                    refresh()
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun showTimes(ctx: Context) {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val times = SyncPlan.parseTimes(sp.getString(SyncPlan.PREF_AUTO_TIMES, null)).toMutableList()
        if (times.isEmpty()) times += 21 * 60
        val ui = GuideUi(ctx)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = WarmPaperUi.dp(ctx, 20f)
            setPadding(pad, pad / 2, pad, 0)
        }
        fun render() {
            box.removeAllViews()
            times.sort()
            times.toList().forEach { t ->
                ui.card(box, SyncPlan.formatTimes(listOf(t)), if (times.size > 1) "点一下删除" else "至少留一个，点一下修改") {
                    if (times.size > 1) {
                        times.remove(t)
                        render()
                    } else pickTime(ctx, t) { times[0] = it; render() }
                }
            }
            if (times.size < SyncPlan.MAX_TIMES) ui.button(box, "再加一个时间", primary = false) {
                pickTime(ctx, 8 * 60) { if (it !in times) times += it; render() }
            }
        }
        render()
        AlertDialog.Builder(ctx)
            .setTitle("每天什么时候同步？")
            .setMessage("到时间后，手机亮屏或开始打字时就会同步。错过的会补一次。")
            .setView(android.widget.ScrollView(ctx).apply { addView(box) })
            .setPositiveButton("保存") { _, _ ->
                sp.edit().putString(SyncPlan.PREF_AUTO_MODE, "times")
                    .putString(SyncPlan.PREF_AUTO_TIMES, SyncPlan.formatTimes(times)).apply()
                refresh()
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun pickTime(ctx: Context, at: Int, onPick: (Int) -> Unit) =
        TimePickerDialog(ctx, { _, h, m -> onPick(h * 60 + m) }, at / 60, at % 60, true).show()

    // ---------------------------------------------------------------- 配对与账号

    private fun clipSyncSummary(): String =
        if (ClipSync.isEnabled()) "状态：${ClipSync.displayStatus}" else "复制的文字和图片与其他设备互通"

    private fun pairingSummary(): String =
        ClipSync.fingerprint()?.let { "已配对 · 钥匙指纹 $it（各设备一致才能互通）" }
            ?: "未配对：剪贴板同步与文件传输需要所有设备使用同一个配对码"

    private fun onOneDriveClick(ctx: Context) {
        if (!CloudDrive.isLoggedIn()) return wizard(SyncSetupActivity.OPEN_ONEDRIVE)
        AlertDialog.Builder(ctx)
            .setTitle("OneDrive")
            .setMessage("当前账号：${CloudDrive.account() ?: "微软账号"}。退出后就不能再经 OneDrive 同步了。")
            .setPositiveButton("换一个账号") { _, _ -> wizard(SyncSetupActivity.OPEN_ONEDRIVE) }
            .setNeutralButton("退出登录") { _, _ ->
                CloudDrive.logout()
                refresh()
                Toast.makeText(ctx, "已退出 OneDrive", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm()
    }

    private fun showPairingDialog(ctx: Context, onChanged: () -> Unit) {
        val paired = ClipSync.isPaired()
        val items = buildList {
            add("输入配对信息（来自电脑或另一台已配对的设备）")
            if (paired) add("查看和复制本机配对信息")
            add(if (paired) "生成新配对码（其他设备都需要重新输入）" else "生成新配对码（第一台设备）")
        }
        AlertDialog.Builder(ctx)
            .setTitle("剪贴板同步配对")
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    items[0] -> wizard(SyncSetupActivity.OPEN_JOIN)
                    "查看和复制本机配对信息" -> wizard(SyncSetupActivity.OPEN_INVITE)
                    else -> {
                        val gen = {
                            ClipSync.generatePairing()
                            onChanged()
                            wizard(SyncSetupActivity.OPEN_INVITE)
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

    private fun lastSyncText(ctx: Context): String {
        val t = PreferenceManager.getDefaultSharedPreferences(ctx).getLong("ifb_webdav_last", 0)
        return if (t == 0L) "还没有同步过"
        else "上次同步：" + SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(t)) +
            " · " + IfboardSync.lastVia(ctx)
    }
}
