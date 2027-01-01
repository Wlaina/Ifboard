/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「传输文件」页——选设备（电脑 / 其他手机）发送文件，查看收发进度。
 * 发给其他手机时经电脑转发（电脑先收下，对方连上后自动送达）。传输本身在 [ClipSync] 里。
 */
package org.fcitx.fcitx5.android.ifboard.clipsync

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ifboard.SyncPlan
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi

/** 一次收发的进度（发出 / 收到），由 [ClipSync] 在主线程推给传输页 */
data class XferEvent(
    val key: String,
    val name: String,
    val peer: String,
    val outgoing: Boolean,
    val done: Long,
    val total: Long,
    val state: State,
    val message: String? = null,
    val uri: Uri? = null
) {
    enum class State { Running, Done, Relayed, Failed }
}

class TransferActivity : AppCompatActivity() {

    private lateinit var p: WarmPaperUi.Palette
    private lateinit var statusText: TextView
    private lateinit var devicesBox: LinearLayout
    private lateinit var stagedText: TextView
    private lateinit var sendButton: TextView
    private lateinit var logBox: LinearLayout
    private lateinit var emptyLog: TextView
    private lateinit var selfRow: TextView
    private lateinit var bgRow: TextView
    private lateinit var batteryRow: TextView
    private lateinit var cloudRow: TextView

    private var selectedId: String? = null
    private val staged = mutableListOf<Uri>()
    private val rows = LinkedHashMap<String, Pair<View, XferEvent>>()

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        send(uris)
    }

    private fun dp(v: Float) = WarmPaperUi.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Ifboard_Page)
        super.onCreate(savedInstanceState)
        WarmPaperUi.enableEdgeToEdge(this)
        p = WarmPaperUi.palette(this)

        val root = FrameLayout(this).apply { setBackgroundColor(p.canvas) }
        val toolbar = Toolbar(this).apply {
            elevation = 0f
            setTitleTextAppearance(this@TransferActivity, R.style.TextAppearance_Ifboard_Title)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(12f), dp(18f), dp(28f))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(content)
        }
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(toolbar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            toolbar.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(bars.left, bars.top + dp(56f), bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "传输文件"
        WarmPaperUi.styleGlassToolbar(toolbar)

        statusText = hint("").also { content.addView(it, lp(bottom = 10f)) }

        // 本机名字（点击改名，经电脑同步到所有设备）
        selfRow = linkRow("") { renameDialog(ClipSync.myDeviceId(), ClipSync.myName(), self = true) }
        content.addView(selfRow, lp(bottom = 6f))
        // 后台常驻开关 + 电池优化提醒
        bgRow = linkRow("") {
            BackgroundSync.setWanted(this, !BackgroundSync.wanted(this))
            renderBackground()
        }
        content.addView(bgRow, lp(bottom = 6f))
        batteryRow = linkRow("锁屏后无法接收？检查电池限制") {
            BackgroundSync.requestBatteryUnrestricted(this)
        }.apply { setTextColor(p.amber) }
        content.addView(batteryRow, lp(bottom = 6f))
        // 跨网络同步：OneDrive 登录 / 退出
        cloudRow = linkRow("") { onCloudRowClick() }
        content.addView(cloudRow, lp(bottom = 6f))
        content.addView(linkRow("立即同步剪贴板") {
            statusText.text = "正在同步…"
            lifecycleScope.launch { statusText.text = ClipSync.syncNow() }
        }, lp(bottom = 14f))

        content.addView(sectionTitle("接收设备"))
        devicesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(devicesBox, lp(bottom = 8f))

        stagedText = hint("").apply { visibility = View.GONE }
        content.addView(stagedText, lp(top = 4f, bottom = 8f))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(pill("选择文件…", primary = true) { picker.launch(arrayOf("*/*")) })
        sendButton = pill("发送", primary = false) { sendStaged() }.apply { visibility = View.GONE }
        buttons.addView(sendButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(10f)
        })
        content.addView(buttons, lp(bottom = 22f))

        content.addView(sectionTitle("传输记录"))
        emptyLog = hint("暂无传输记录\n保存位置：下载/Ifboard")
        content.addView(emptyLog)
        logBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(logBox, lp())

        intentUris(intent).let { if (it.isNotEmpty()) stage(it) }
        renderDevices()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intentUris(intent).let { if (it.isNotEmpty()) stage(it) }
    }

    override fun onResume() {
        super.onResume()
        ClipSync.startBackgroundLoop()
        renderBackground()
        renderCloud()
        ClipSync.onPeersChanged = { renderDevices() }
        ClipSync.onXfer = { onXfer(it) }
        if (!ClipSync.isEnabled()) {
            statusText.text = "文件传输需要启用「剪贴板同步」。"
            return
        }
        if (!ClipSync.isPaired()) {
            statusText.text = "尚未配对，请前往「同步与传输」完成配对。"
            return
        }
        statusText.text = "正在连接电脑…"
        lifecycleScope.launch {
            val ok = ClipSync.holdForTransferPage()
            statusText.text = if (ok) "已连接：${ClipSync.connectedHubName() ?: "电脑"}"
            else if (ClipSync.pcTooOld) "请将电脑版 Ifboard 更新至 1.3.7 或以上版本并重新配对。"
            else if (ClipSync.cloudAccess() != null) "未直连，当前通过云中转加密传输。"
            else if (SyncPlan.oneDriveOn()) "未直连，当前通过 OneDrive 加密传输。"
            else "未连接。请检查局域网和电脑端剪贴板同步设置，或登录 OneDrive 跨网络传输。"
            renderDevices()
        }
    }

    override fun onPause() {
        super.onPause()
        ClipSync.onPeersChanged = null
        ClipSync.onXfer = null
        ClipSync.releaseTransferPage()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ------------------------------------------------------------------ devices

    private fun renderCloud() {
        cloudRow.text = if (SyncPlan.oneDriveOn())
            "OneDrive：${CloudDrive.account() ?: ""}　·　退出登录"
        else if (CloudDrive.isLoggedIn()) "OneDrive 已登录　·　设为备用"
        else "OneDrive 未登录　·　登录"
    }

    private fun onCloudRowClick() {
        if (SyncPlan.oneDriveOn()) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("退出 OneDrive？")
                .setMessage("退出后，不在同一网络时剪贴板改回 WebDAV 中转，文件不能跨网络发送。")
                .setPositiveButton("退出") { _, _ -> CloudDrive.logout(); renderCloud() }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        if (CloudDrive.isLoggedIn()) {
            SyncPlan.setBackup(SyncPlan.Method.OneDrive)
            renderCloud()
            return
        }
        if (CloudDrive.clientId().isEmpty()) {
            val input = android.widget.EditText(this).apply { setSingleLine(); hint = "应用（客户端）ID" }
            val box = FrameLayout(this).apply { setPadding(dp(22f), dp(8f), dp(22f), 0); addView(input) }
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("填写 OneDrive 应用 ID")
                .setMessage("在 Azure 注册应用后得到的「应用程序(客户端) ID」，与电脑端填的相同。")
                .setView(box)
                .setPositiveButton("下一步") { _, _ ->
                    val v = input.text.toString().trim()
                    if (v.isNotEmpty()) {
                        androidx.preference.PreferenceManager.getDefaultSharedPreferences(this).edit()
                            .putString(CloudDrive.PREF_CLIENT_ID, v).apply()
                        startCloudLogin()
                    }
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        startCloudLogin()
    }

    private fun startCloudLogin() {
        val msg = TextView(this).apply {
            textSize = 14f
            setTextColor(p.text)
            setPadding(dp(24f), dp(12f), dp(24f), 0)
            text = "正在向微软申请验证码…"
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("登录 OneDrive")
            .setView(msg)
            .setPositiveButton("复制验证码并打开网页", null)
            .setNegativeButton("取消", null)
            .create()
        var code: CloudDrive.DeviceCode? = null
        val job = lifecycleScope.launch {
            try {
                val dc = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { CloudDrive.beginLogin() }
                code = dc
                msg.text = "验证码：${dc.userCode}\n\n请在授权页面输入验证码，使用与电脑端相同的微软账号登录并授权。\n\nIfboard 只会读写 OneDrive 里「应用/Ifboard」这一个文件夹，内容都是加密的。"
                val acct = CloudDrive.completeLogin(dc)
                // 主同步选的是别的方式时，把它设成备用，登录了才真的用得上
                if (!SyncPlan.oneDriveOn() && SyncPlan.backup() == null) SyncPlan.setBackup(SyncPlan.Method.OneDrive)
                dialog.dismiss()
                Toast.makeText(this@TransferActivity, "已登录 OneDrive：$acct", Toast.LENGTH_LONG).show()
                renderCloud()
                ClipSync.syncNow()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                msg.text = "登录失败：${e.message}"
            }
        }
        dialog.setOnDismissListener { job.cancel() }
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val dc = code ?: return@setOnClickListener
            runCatching {
                (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("code", dc.userCode))
            }
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(dc.uri))) }
        }
    }

    private fun renderBackground() {
        val on = BackgroundSync.wanted(this)
        bgRow.text = if (on) "后台连接：已开启　·　关闭"
        else "后台连接：已关闭　·　开启"
        batteryRow.visibility = if (on && !BackgroundSync.batteryUnrestricted(this)) View.VISIBLE else View.GONE
    }

    private fun renderDevices() {
        selfRow.text = "本机名称：${ClipSync.myName()}　·　重命名"
        devicesBox.removeAllViews()
        val peers = ClipSync.peers()
        if (peers.isEmpty()) {
            devicesBox.addView(hint("暂无设备，请先连接电脑。"))
            selectedId = null
            updateStaged()
            return
        }
        if (selectedId == null || peers.none { it.id == selectedId }) selectedId = peers.firstOrNull { it.hub }?.id ?: peers.first().id
        for (peer in peers) devicesBox.addView(deviceCard(peer), lp(bottom = 8f))
        updateStaged()
    }

    private fun deviceCard(peer: ClipSync.Peer): View {
        val selected = peer.id == selectedId
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                cornerRadius = WarmPaperUi.dpf(context, 16f)
                setColor(if (selected) p.brandSoft else p.cardBg)
                setStroke(dp(if (selected) 1.5f else 1f), if (selected) p.brand else p.glassBorder)
            }
            isClickable = true
            setOnClickListener {
                selectedId = peer.id
                renderDevices()
            }
            // 长按改名：改名经电脑同步给所有设备
            setOnLongClickListener {
                renameDialog(peer.id, peer.name, self = false)
                true
            }
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (peer.online) p.sage else p.muted)
            }
        }
        card.addView(dot, LinearLayout.LayoutParams(dp(9f), dp(9f)).apply { rightMargin = dp(12f) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = peer.name
            textSize = 15f
            setTextColor(p.text)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val kind = if (peer.hub) "电脑" else "手机"
        val state = when {
            peer.online -> "在线"
            peer.hub && ClipSync.cloudAccess() != null -> "不在局域网 · 经云中转收发"
            peer.hub && SyncPlan.oneDriveOn() -> "不在局域网 · 经 OneDrive 收发"
            peer.hub -> "未连接"
            ClipSync.cloudAccess() != null -> "离线 · 经云中转发送，对方联网后自动接收"
            SyncPlan.oneDriveOn() -> "离线 · 经 OneDrive 发送，对方联网后自动下载"
            else -> "离线 · 由电脑暂存，待对方上线后转发"
        }
        texts.addView(TextView(this).apply {
            text = "$kind · $state"
            textSize = 12.5f
            setTextColor(p.textSecondary)
        })
        card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return card
    }

    private fun renameDialog(id: String, current: String, self: Boolean) {
        val input = android.widget.EditText(this).apply {
            setText(current)
            setSelection(text.length)
            setSingleLine()
            hint = "留空恢复默认名字"
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(22f), dp(8f), dp(22f), 0)
            addView(input)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(if (self) "给本机改名" else "给 $current 改名")
            .setMessage("新名字会经电脑同步到所有设备。")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                lifecycleScope.launch {
                    val err = ClipSync.rename(id, input.text.toString())
                    Toast.makeText(this@TransferActivity, err ?: "已改名，正在同步到所有设备", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ------------------------------------------------------------------ send

    private fun intentUris(intent: Intent?): List<Uri> {
        intent ?: return emptyList()
        IntentCompat.getParcelableArrayListExtra(intent, EXTRA_URIS, Uri::class.java)?.let { return it }
        return emptyList()
    }

    private fun stage(uris: List<Uri>) {
        uris.forEach { if (it !in staged) staged += it }
        updateStaged()
    }

    private fun updateStaged() {
        if (staged.isEmpty()) {
            stagedText.visibility = View.GONE
            sendButton.visibility = View.GONE
            return
        }
        stagedText.visibility = View.VISIBLE
        sendButton.visibility = View.VISIBLE
        stagedText.text = "待发送：${staged.size} 个文件（来自分享）"
        val target = ClipSync.peers().firstOrNull { it.id == selectedId }
        sendButton.text = if (target != null) "发送到 ${target.name}" else "发送"
    }

    private fun sendStaged() {
        if (staged.isEmpty()) return
        val list = staged.toList()
        staged.clear()
        updateStaged()
        send(list)
    }

    private fun send(uris: List<Uri>) {
        if (!ClipSync.isEnabled()) {
            Toast.makeText(this, "请先在键盘菜单里开启「剪贴板同步」", Toast.LENGTH_SHORT).show()
            return
        }
        val target = selectedId
        if (target == null) {
            Toast.makeText(this, "请先选一台设备", Toast.LENGTH_SHORT).show()
            return
        }
        startSend(this, uris, target)
    }

    // ------------------------------------------------------------------ log

    private fun onXfer(e: XferEvent) {
        emptyLog.visibility = View.GONE
        val existing = rows[e.key]
        val view = existing?.first ?: logRow().also {
            logBox.addView(it, 0, lp(bottom = 8f))
            while (logBox.childCount > 60) logBox.removeViewAt(logBox.childCount - 1)
        }
        rows[e.key] = view to e
        val name = view.findViewWithTag<TextView>("name")
        val detail = view.findViewWithTag<TextView>("detail")
        val bar = view.findViewWithTag<ProgressBar>("bar")
        name.text = (if (e.outgoing) "↑ " else "↓ ") + e.name
        val dir = if (e.outgoing) "发到" else "来自"
        detail.text = when (e.state) {
            XferEvent.State.Running -> "$dir ${e.peer} · ${size(e.done)} / ${size(e.total)}"
            XferEvent.State.Done -> "$dir ${e.peer} · ${size(e.total)} · ${e.message ?: "完成"}"
            XferEvent.State.Relayed -> "$dir ${e.peer} · ${size(e.total)} · ${e.message ?: "已交给电脑转发"}"
            XferEvent.State.Failed -> "$dir ${e.peer} · ${e.message ?: "失败"}"
        }
        detail.setTextColor(if (e.state == XferEvent.State.Failed) p.error else p.textSecondary)
        bar.visibility = if (e.state == XferEvent.State.Running) View.VISIBLE else View.GONE
        bar.progress = if (e.total > 0) (e.done * 100 / e.total).toInt() else 0
        view.setOnClickListener(
            if (e.uri != null) View.OnClickListener { open(e) } else null
        )
    }

    private fun open(e: XferEvent) {
        val uri = e.uri ?: return
        runCatching {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, contentResolver.getType(uri) ?: "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "打开 ${e.name}"))
        }
    }

    private fun logRow(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        background = GradientDrawable().apply {
            cornerRadius = WarmPaperUi.dpf(context, 14f)
            setColor(p.cardBg)
            setStroke(dp(1f), p.glassBorder)
        }
        addView(TextView(context).apply {
            tag = "name"
            textSize = 14f
            setTextColor(p.text)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        })
        addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            tag = "bar"
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(p.brand)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6f)).apply { topMargin = dp(6f) })
        addView(TextView(context).apply {
            tag = "detail"
            textSize = 12.5f
            setTextColor(p.textSecondary)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) })
    }

    // ------------------------------------------------------------------ view helpers

    private fun lp(top: Float = 0f, bottom: Float = 0f) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }

    private fun hint(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        setTextColor(p.textSecondary)
        setLineSpacing(0f, 1.15f)
    }

    private fun linkRow(t: String, onClick: () -> Unit) = TextView(this).apply {
        text = t
        textSize = 13.5f
        setTextColor(p.brand)
        setPadding(0, dp(4f), 0, dp(4f))
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun sectionTitle(t: String) = TextView(this).apply {
        text = t
        WarmPaperUi.applyTitle(this, 17f)
        setPadding(dp(2f), dp(4f), 0, dp(10f))
    }

    private fun pill(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 14.5f
        gravity = Gravity.CENTER
        setPadding(dp(20f), dp(11f), dp(20f), dp(11f))
        setTextColor(if (primary) p.onBrand else p.text)
        background = if (primary) WarmPaperUi.pillRipple(context, p.brand)
        else WarmPaperUi.pillRipple(context, p.cardBg, p.borderStrong, 1f)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun size(b: Long): String {
        if (b < 1024) return "$b B"
        var v = b / 1024.0
        val u = arrayOf("KB", "MB", "GB")
        var i = 0
        while (v >= 1024 && i < u.size - 1) {
            v /= 1024; i++
        }
        return String.format(java.util.Locale.ROOT, "%.1f %s", v, u[i])
    }

    companion object {
        const val EXTRA_URIS = "uris"

        fun open(ctx: Context, uris: List<Uri> = emptyList()) {
            val i = Intent(ctx, TransferActivity::class.java).apply {
                // 从应用内的页面打开：放在当前任务里（带 NEW_TASK 时，已压在下面的旧实例会「收到」请求却不显示）
                addFlags(
                    if (ctx is android.app.Activity) Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    else Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                if (uris.isNotEmpty()) {
                    putParcelableArrayListExtra(EXTRA_URIS, ArrayList(uris))
                    clipData = ClipData.newRawUri("files", uris[0]).also { cd -> uris.drop(1).forEach { cd.addItem(ClipData.Item(it)) } }
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            ctx.startActivity(i)
        }

        /** 交给前台服务发送：切到别的应用或锁屏也不会中断 */
        fun startSend(ctx: Context, uris: List<Uri>, target: String?) {
            val svc = Intent(ctx, FileSendService::class.java).apply {
                putParcelableArrayListExtra(FileSendService.EXTRA_URIS, ArrayList(uris))
                target?.let { putExtra(FileSendService.EXTRA_TARGET, it) }
                clipData = ClipData.newRawUri("files", uris[0]).also { cd -> uris.drop(1).forEach { cd.addItem(ClipData.Item(it)) } }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ContextCompat.startForegroundService(ctx, svc)
            val name = target?.let { t -> ClipSync.peers().firstOrNull { it.id == t }?.name } ?: "电脑"
            Toast.makeText(ctx, "正在发送 ${uris.size} 个文件到 $name…", Toast.LENGTH_SHORT).show()
        }
    }
}
