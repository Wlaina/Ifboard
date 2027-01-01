/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 同步设置向导。先选主同步，再选要不要备用；只有连通之后才真正换过去，中途退出什么都不变。
 */
package org.fcitx.fcitx5.android.ui.setup

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ifboard.Features
import org.fcitx.fcitx5.android.ifboard.IfboardSync
import org.fcitx.fcitx5.android.ifboard.SyncPlan
import org.fcitx.fcitx5.android.ifboard.WebDavSecret
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipRelay
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ifboard.clipsync.CloudDrive
import org.fcitx.fcitx5.android.ifboard.clipsync.JoinTicket
import org.fcitx.fcitx5.android.ifboard.clipsync.RelayDeployer
import org.fcitx.fcitx5.android.ifboard.clipsync.SyncInvite
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class SyncSetupActivity : AppCompatActivity() {

    internal enum class Step { Start, Join, Method, Cloudflare, Address, SelfHosted, SelfHostedKey, WebDav, OneDrive, Backup, BackupWebDav, BackupOneDrive, Done }

    private lateinit var stack: ArrayList<Step>
    private lateinit var ui: GuideUi
    private lateinit var column: LinearLayout
    private lateinit var scroll: ScrollView

    /** 正在部署或测试时不响应重复点击 */
    private var busy = false

    /** 正在进行、可以按返回停下的等待；部署到一半不能停，这时是空的 */
    private var waiting: Job? = null

    /** 粘贴来的配对码。选好同步方式、连通之后才换上，中途退出时原来的配对不变 */
    private var pendingCode: String? = null
    private var verifiedServer: String? = null

    /** 扫码加入成功后，这个向导就做完了 */
    private val join = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) finish()
    }

    private val sp by lazy { PreferenceManager.getDefaultSharedPreferences(this) }
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }

    private fun dp(v: Float) = WarmPaperUi.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Ifboard_Page)
        super.onCreate(savedInstanceState)
        WarmPaperUi.enableEdgeToEdge(this)
        ui = GuideUi(this)
        val toolbar = Toolbar(this).apply { elevation = 0f }
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(4f), dp(20f), dp(24f))
        }
        scroll = ScrollView(this).apply {
            clipToPadding = false
            // 旋转、分屏时本页不重建，宽度要跟着窗口重新量
            val frame = object : FrameLayout(context) {
                override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                    column.layoutParams.width = minOf(MeasureSpec.getSize(widthSpec), dp(640f))
                    super.onMeasure(widthSpec, heightSpec)
                }
            }
            frame.addView(column, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL))
            addView(frame, ViewGroup.LayoutParams(-1, -2))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(WarmPaperUi.palette(context).canvas)
            addView(toolbar, LinearLayout.LayoutParams(-1, -2))
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            toolbar.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(bars.left, 0, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = ""
        WarmPaperUi.styleGlassToolbar(toolbar)
        onBackPressedDispatcher.addCallback(this) { back() }

        // 去浏览器建令牌时本页可能被系统回收，回来要停在原来那一步
        stack = restoreSteps(savedInstanceState?.getStringArrayList(STATE).orEmpty())
        if (stack.isEmpty()) stack += when (intent.getStringExtra(EXTRA_OPEN)) {
            OPEN_METHOD -> Step.Method
            OPEN_BACKUP -> Step.Backup
            OPEN_INVITE -> Step.Done
            OPEN_JOIN -> Step.Join
            OPEN_ADDRESS -> if (SyncPlan.method() == SyncPlan.Method.SelfHosted) Step.SelfHosted else Step.Address
            OPEN_WEBDAV -> Step.WebDav
            OPEN_ONEDRIVE -> Step.OneDrive
            else -> Step.Start
        }
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE, stack.mapTo(ArrayList()) { it.name })
    }

    override fun onSupportNavigateUp(): Boolean {
        back()
        return true
    }

    private fun back() {
        if (busy) {
            waiting?.cancel() ?: toast("正在部署，请稍等")
            return
        }
        // 完成页往回只会回到已经做完的步骤，直接关掉
        if (stack.size <= 1 || stack.last() == Step.Done) return finish()
        stack.removeAt(stack.lastIndex)
        render()
    }

    /** 从设置页进来只改一项的，改完就回去 */
    private val quick get() = intent.getStringExtra(EXTRA_OPEN) in listOf(OPEN_BACKUP, OPEN_ADDRESS, OPEN_WEBDAV, OPEN_ONEDRIVE)

    private fun go(step: Step) {
        if (quick && (step == Step.Backup || step == Step.Done)) {
            toast("已保存")
            return finish()
        }
        stack += step
        render()
    }

    private fun render() {
        column.removeAllViews()
        scroll.scrollTo(0, 0)
        when (stack.last()) {
            Step.Start -> start()
            Step.Join -> join()
            Step.Method -> method()
            Step.Cloudflare -> cloudflare()
            Step.Address, Step.SelfHosted -> address(stack.last() == Step.SelfHosted)
            Step.SelfHostedKey -> selfHostedKey(requireNotNull(verifiedServer))
            Step.WebDav -> webDav(backup = false)
            Step.OneDrive -> oneDrive(backup = false)
            Step.Backup -> backup()
            Step.BackupWebDav -> webDav(backup = true)
            Step.BackupOneDrive -> oneDrive(backup = true)
            Step.Done -> done()
        }
    }

    // ---------------------------------------------------------------- 各步骤

    private fun start() {
        ui.heading(
            column, "同步设置",
            "让手机、电脑和平板互通剪贴板、词库和文件。大约要 5 分钟。"
        )
        if (ClipSync.isPaired()) {
            ui.card(column, "添加设备", "扫码或复制配对信息") { go(Step.Done) }
            ui.card(column, "修改同步方式", "当前方式：${SyncPlan.method().label}。切换后保留已有配置和配对信息。") { go(Step.Method) }
            ui.card(column, "加入已有同步组", "改用另一台设备的配对信息，本机原来的配对会失效") { go(Step.Join) }
        } else {
            ui.card(column, "这是第一台设备", "完成配置后可扫码添加其他设备") { go(Step.Method) }
            ui.card(column, "已有同步设备", "扫那台设备上的二维码，或者粘贴配对信息") { go(Step.Join) }
        }
    }

    private fun join() {
        ui.heading(
            column, "加入已有同步组",
            "在已经设置好的设备上打开「同步与传输 → 同步向导 → 添加设备」，然后选一种办法。"
        )
        ui.card(column, "扫一扫", "扫描已配对设备的二维码。图像仅在本机识别，不保存。") { join.launch(JoinActivity.scan(this)) }
        ui.card(column, "显示本机二维码", "供另一台设备扫描") { join.launch(JoinActivity.show(this, gives = false)) }
        ui.label(column, "粘贴配对信息或 24 位配对码。")
        val edit = ui.edit(column, "配对信息", secret = true)
        pasteButton(edit)
        val status = ui.status(column)
        ui.button(column, "加入", primary = true) {
            if (JoinTicket.looksLike(edit.text.toString())) {
                join.launch(JoinActivity.ticket(this, edit.text.toString()))
                return@button
            }
            val info = SyncInvite.parse(edit.text.toString())
            if (info == null && SyncInvite.isDeviceId(edit.text.toString())) {
                ui.show(status, "设备号无法用于配对。请在另一台设备上选择「复制配对信息」。", error = true)
            } else if (info == null) {
                ui.show(status, "内容不对。应该是 24 位字母和数字，后面可能还带着 @ 和一个网址", error = true)
            } else {
                val relay = info.relay
                if (relay != null) run(status) {
                    ui.show(status, "正在连接…")
                    val up = withContext(Dispatchers.IO) { RelayDeployer("", ByteArray(0), http).isUp(relay) }
                    check(up) { "无法连接中转服务器，原配置已保留。请检查网络后重试。" }
                    pendingCode = info.code
                    use(if (SyncInvite.isSelfHosted(relay)) SyncPlan.Method.SelfHosted else SyncPlan.Method.Cloudflare, relay)
                    go(Step.Backup)
                } else if (ClipSync.isPaired() && intent.getStringExtra(EXTRA_OPEN) == OPEN_JOIN) {
                    // 从设置页进来只换配对码的，同步方式不用再选一遍
                    val fp = ClipSync.setPairingCode(info.code)
                    toast("已配对，钥匙指纹 $fp：请核对其他设备上的指纹是否相同", long = true)
                    finish()
                } else {
                    pendingCode = info.code
                    go(Step.Method)
                }
            }
        }
    }

    private fun method() {
        val now = SyncPlan.method().takeIf { ClipSync.isPaired() }
        ui.heading(column, "主同步方式", "连接成功后生效，可随时更改。")
        fun option(m: SyncPlan.Method, title: String, note: String, onClick: () -> Unit) {
            val card = ui.card(column, if (m == now) "$title · 正在用" else title, note, onClick)
            if (m == now) ui.select(card, true)
        }
        option(
            SyncPlan.Method.Cloudflare, "Cloudflare（推荐）",
            "支持剪贴板、词库和设置同步，需使用个人免费账号部署"
        ) {
            // 以前填过地址的，直接检查那个地址就行
            go(if (SyncPlan.relayFilled()) Step.Address else Step.Cloudflare)
        }
        option(
            SyncPlan.Method.SelfHosted, "自建中继服务器",
            "通过自建中转服务器跨网络同步剪贴板、词库、设置和文件"
        ) { go(Step.SelfHosted) }
        option(
            SyncPlan.Method.OneDrive, "OneDrive",
            "使用微软账号登录，仅访问 Ifboard 文件夹。剪贴板同步约需 20 秒。"
        ) { go(Step.OneDrive) }
        option(
            SyncPlan.Method.WebDav, "WebDAV",
            "支持 Koofr、坚果云、Nextcloud 和群晖等服务。" +
                "无法访问 Cloudflare 时可选用坚果云"
        ) { go(Step.WebDav) }
        option(
            SyncPlan.Method.Lan, "只在同一个 Wi-Fi 里用",
            "无需账号，仅传输剪贴板和文件"
        ) {
            use(SyncPlan.Method.Lan)
            go(Step.Done)
        }
    }

    private fun cloudflare() {
        ui.heading(column, "开通 Cloudflare 中转", "按顺序做三步。免费套餐就够用。")
        ui.card(column, "1. 注册或登录 Cloudflare", "注册或登录") {
            open(RelayDeployer.SIGN_UP_URL)
        }
        ui.card(
            column, "2. 创建令牌",
            "在授权页确认预设权限，创建并复制令牌"
        ) { open(RelayDeployer.TOKEN_URL) }
        ui.label(column, "3. 粘贴令牌")
        val edit = ui.edit(column, "令牌", secret = true)
        pasteButton(edit)
        val status = ui.status(column)
        ui.show(status, "令牌仅用于本次部署，不保存。")
        ui.button(column, "开始部署", primary = true) { deploy(edit, status) }
        ui.button(column, "我已经有中转地址", primary = false) { if (!busy) go(Step.Address) }
    }

    private fun deploy(edit: EditText, status: TextView) {
        val token = edit.text.toString().trim()
        if (token.length < 20) {
            ui.show(status, "请先粘贴第 2 步复制的令牌", error = true)
            return
        }
        run(status, canStop = false) {
            val url = withContext(Dispatchers.IO) {
                val script = assets.open(RelayDeployer.ASSET).use { it.readBytes() }
                val deployer = RelayDeployer(token, script, http)
                val accounts = deployer.accounts()
                val account = if (accounts.size == 1) accounts[0] else withContext(Dispatchers.Main) { pick(accounts) }
                deployer.deploy(account) { runOnUiThread { ui.show(status, it) } }
            }
            use(SyncPlan.Method.Cloudflare, url)
            edit.setText("")
            forgetClip(token)
            ui.show(status, "部署完成，正在等待地址生效…可返回")
            val probe = lifecycleScope.async { waitUntilUp(url) }
            waiting = probe
            probe.join()
            if (probe.isCancelled || !probe.await()) toast("中转已经部署好，新地址可能要几分钟才生效", long = true)
            go(Step.Backup)
        }
    }

    private suspend fun pick(accounts: List<RelayDeployer.Account>): RelayDeployer.Account =
        suspendCancellableCoroutine { c ->
            val dialog = AlertDialog.Builder(this)
                .setTitle("选择部署账号")
                .setItems(accounts.map { it.name }.toTypedArray()) { _, i -> c.resume(accounts[i]) }
                .setOnCancelListener { c.cancel() }
                .create()
            c.invokeOnCancellation { runOnUiThread { runCatching { dialog.dismiss() } } }
            dialog.showWarm()
        }

    private suspend fun waitUntilUp(url: String): Boolean {
        val probe = RelayDeployer("", ByteArray(0), http)
        repeat(12) {
            if (withContext(Dispatchers.IO) { probe.isUp(url) }) return true
            delay(5000)
        }
        return false
    }

    private fun address(selfHosted: Boolean) {
        val key = if (selfHosted) ClipSync.PREF_SELF_HOSTED_URL else ClipSync.PREF_RELAY_URL
        val saved = sp.getString(key, null).orEmpty()
        ui.heading(
            column, if (selfHosted) "自建中继服务器" else "填写中转地址",
            if (selfHosted) "只填服务器域名，例如 relay.example.com。默认使用 HTTPS，验证通过后再填写访问密钥。"
            else "填已经部署好的地址，例如 https://ifboard-relay.xxx.workers.dev"
        )
        if (!selfHosted && saved.isNotBlank()) ui.label(column, "已保留上次使用的地址。")
        val value = if (selfHosted) verifiedServer ?: saved.substringBefore("/ifboard/") else saved
        val edit = ui.edit(column, if (selfHosted) "服务器域名" else "https://", value)
        if (selfHosted) pasteButton(edit)
        val status = ui.status(column)
        ui.button(column, if (selfHosted) "验证服务器" else "检查并使用", primary = true) {
            val raw = edit.text.toString().trim().trimEnd('/')
            val url = if (selfHosted) SyncInvite.serverOrigin(raw) else ClipRelay.normalize(raw)?.let { ClipRelay.web(it) }
            if (url == null || SyncInvite.isSelfHosted(url)) {
                ui.show(status, if (selfHosted) "请输入域名及可选端口，不含路径和密钥。公网服务器须使用 HTTPS。" else "请检查中继地址和所选同步方式", error = true)
            } else run(status) {
                ui.show(status, "正在检查…")
                val up = withContext(Dispatchers.IO) { RelayDeployer("", ByteArray(0), http).isUp(url, serverOnly = selfHosted) }
                if (edit.text.toString().trim().trimEnd('/') != raw) {
                    ui.show(status, "地址已变更，请重新验证")
                    return@run
                }
                check(up) { if (selfHosted) "未能验证 Ifboard 中继，请检查域名、网络和服务器版本" else "地址不可用或中转服务不兼容" }

                if (selfHosted) {
                    verifiedServer = url
                    go(Step.SelfHostedKey)
                } else {
                    use(SyncPlan.Method.Cloudflare, url)
                    go(Step.Backup)
                }
            }
        }
        if (!selfHosted && saved.isNotBlank()) ui.button(column, "重新开通一个", primary = false) { if (!busy) go(Step.Cloudflare) }
    }

    private fun selfHostedKey(server: String) {
        val saved = sp.getString(ClipSync.PREF_SELF_HOSTED_URL, null).orEmpty().trimEnd('/')
        val savedKey = if (saved.substringBefore("/ifboard/") == server) saved.substringAfter("/ifboard/", "") else ""
        ui.heading(column, "填写访问密钥", "已验证 $server。请输入服务器上的 IFBOARD_KEY 值，密钥验证通过后才会保存。")
        val edit = ui.edit(column, if (savedKey.isEmpty()) "访问密钥" else "留空使用此服务器已保存的密钥", secret = true).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
        }
        pasteButton(edit)
        val status = ui.status(column)
        ui.button(column, "验证密钥并保存", primary = true) {
            val raw = edit.text.toString().trim()
            val url = SyncInvite.selfHostedUrl(server, raw.ifEmpty { savedKey })
            if (url == null) {
                ui.show(status, "请输入 64 位访问密钥，只包含数字和小写字母 a 到 f", error = true)
            } else run(status) {
                ui.show(status, "正在验证密钥…")
                val up = withContext(Dispatchers.IO) { RelayDeployer("", ByteArray(0), http).isUp(url) }
                check(edit.text.toString().trim() == raw) { "密钥已变更，请重新验证" }
                check(up) { "密钥验证失败，请检查密钥和网络。原配置未更改" }

                edit.text.clear()
                use(SyncPlan.Method.SelfHosted, url)
                go(Step.Backup)
            }
        }
    }

    private fun backup() {
        val main = SyncPlan.method()
        ui.heading(
            column, "再加一个备用？",
            "主同步（${main.label}）" + (if (main == SyncPlan.Method.Lan) "当前方式不支持词库和设置，可添加备用同步。" else
                "主同步不可用时自动切换至备用方式，平时每周备份一次。") + "可跳过。"
        )
        val now = SyncPlan.backup()
        fun option(m: SyncPlan.Method, note: String, step: Step) {
            if (m == main) return
            val card = ui.card(column, if (m == now) "${m.label} · 正在用" else m.label, note) { go(step) }
            if (m == now) ui.select(card, true)
        }
        option(SyncPlan.Method.OneDrive, "使用微软账号登录", Step.BackupOneDrive)
        option(SyncPlan.Method.WebDav, "支持 Koofr、坚果云及自建服务器", Step.BackupWebDav)
        ui.button(column, if (now == null) "不使用备用同步" else "保持现在这样", primary = true) { go(Step.Done) }
        if (now != null) ui.button(column, "不再用备用", primary = false) {
            SyncPlan.setBackup(null)
            go(Step.Done)
        }
    }

    private enum class Dav { Koofr, Nut, Custom }

    private fun webDav(backup: Boolean) {
        ui.heading(
            column, if (backup) "备用：WebDAV" else "连接 WebDAV",
            "WebDAV 是很多网盘和私人服务器都支持的通用接口。数据会放进一个叫 Ifboard 的文件夹。"
        )
        val savedUrl = sp.getString("ifb_webdav_url", null)?.trim().orEmpty()
        var kind = when {
            savedUrl.isEmpty() || "koofr" in savedUrl -> Dav.Koofr
            "jianguoyun" in savedUrl -> Dav.Nut
            else -> Dav.Custom
        }
        val cards = HashMap<Dav, GuideUi.Card>()
        lateinit var custom: LinearLayout
        lateinit var guide: TextView
        lateinit var site: TextView
        fun choose(k: Dav) {
            kind = k
            cards.forEach { (key, card) -> ui.select(card, key == k) }
            custom.visibility = if (k == Dav.Custom) View.VISIBLE else View.GONE
            site.visibility = if (k == Dav.Custom) View.GONE else View.VISIBLE
            guide.text = when (k) {
                Dav.Koofr -> "打开网页后依次点：Preferences、Password、App passwords，新建一个，把生成的密码填到下面。"
                Dav.Nut -> "打开网页后依次点：账户信息、安全选项、第三方应用管理、添加应用，把生成的密码填到下面。"
                Dav.Custom -> "例如 Nextcloud：https://你的域名/remote.php/dav/files/用户名/；群晖要先装 WebDAV Server 套件。" +
                    "开了两步验证的，通常要另外生成一个应用专用密码。"
            }
        }
        cards[Dav.Koofr] = ui.card(column, "Koofr", "欧洲的网盘，免费 10 GB") { choose(Dav.Koofr) }
        cards[Dav.Nut] = ui.card(column, "坚果云", "中国大陆用起来快，免费版每月有流量限制") { choose(Dav.Nut) }
        cards[Dav.Custom] = ui.card(column, "自定义", "支持 Nextcloud、群晖及其他 WebDAV 服务") { choose(Dav.Custom) }
        guide = ui.label(column, "")
        site = ui.button(column, "打开网页", primary = false) {
            open(if (kind == Dav.Nut) "https://www.jianguoyun.com/" else "https://app.koofr.net/")
        }
        custom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(custom, LinearLayout.LayoutParams(-1, -2))
        val address = ui.edit(custom, "服务器地址，https:// 开头", savedUrl.takeIf { kind == Dav.Custom }.orEmpty())
        val folder = ui.edit(custom, "文件夹（不填就是 Ifboard）", sp.getString("ifb_webdav_dir", null)?.takeIf { it != "Ifboard" }.orEmpty())
        choose(kind)
        val user = ui.edit(column, "账号，一般是登录邮箱", sp.getString("ifb_webdav_user", "").orEmpty())
        val saved = IfboardSync.backupConfigured(this)
        val pass = ui.edit(column, if (saved) "密码（不改就留空）" else "应用专用密码（一般不是登录密码）", secret = true)
        val status = ui.status(column)
        ui.button(column, "测试并保存", primary = true) {
            val u = user.text.toString().trim()
            val p = pass.text.toString().trim().ifEmpty { WebDavSecret.get(sp) }
            val url = when (kind) {
                Dav.Koofr -> IfboardSync.URL_KOOFR
                Dav.Nut -> IfboardSync.URL_JIANGUOYUN
                Dav.Custom -> address.text.toString().trim().let { if (it.isEmpty() || "://" in it) it else "https://$it" }
            }
            val dir = if (kind == Dav.Custom) folder.text.toString().trim().trim('/').ifEmpty { "Ifboard" }
            else sp.getString("ifb_webdav_dir", null)?.takeIf { it.isNotBlank() } ?: "Ifboard"
            val problem = when {
                url.isEmpty() -> "请填写服务器地址"
                else -> IfboardSync.webdavUrlProblem(url)
            }
            if (problem != null) {
                ui.show(status, problem, error = true)
            } else if (u.isEmpty() || p.isEmpty()) {
                ui.show(status, "请填写账号和密码", error = true)
            } else run(status) {
                if (url.startsWith("http://", ignoreCase = true) && !confirmPlain()) {
                    ui.show(status, "没有保存")
                    return@run
                }
                ui.show(status, "正在连接…")
                IfboardSync.testConnection(url, u, p, dir)
                sp.edit {
                    putString("ifb_webdav_url", url)
                    putString("ifb_webdav_user", u)
                    putString("ifb_webdav_dir", dir)
                }
                WebDavSecret.set(sp, p)
                finishMethod(SyncPlan.Method.WebDav, backup)
            }
        }
    }

    private suspend fun confirmPlain(): Boolean = suspendCancellableCoroutine { c ->
        val dialog = AlertDialog.Builder(this)
            .setTitle("这个地址没有加密")
            .setMessage("HTTP 明文传输账号和密码，局域网内其他用户可能获取。建议使用 HTTPS。")
            .setPositiveButton("仍然使用") { _, _ -> c.resume(true) }
            .setNegativeButton("取消") { _, _ -> c.resume(false) }
            .setOnCancelListener { c.resume(false) }
            .create()
        c.invokeOnCancellation { runOnUiThread { runCatching { dialog.dismiss() } } }
        dialog.showWarm()
    }

    private fun oneDrive(backup: Boolean) {
        ui.heading(
            column, if (backup) "备用：OneDrive" else "连接 OneDrive",
            "仅访问 OneDrive「应用」目录下的 Ifboard 文件夹。"
        )
        val logged = CloudDrive.isLoggedIn()
        val status: TextView
        if (logged) {
            ui.card(column, "已经登录", CloudDrive.account() ?: "微软账号")
            status = ui.status(column)
            ui.button(column, "使用这个账号", primary = true) {
                run(status) {
                    ui.show(status, "正在连接…")
                    withContext(Dispatchers.IO) { CloudDrive.children("Ifboard") }
                    finishMethod(SyncPlan.Method.OneDrive, backup)
                }
            }
        } else {
            ui.label(column, "验证码已复制。请在微软授权页粘贴验证码并登录，然后返回。")
            status = ui.status(column)
        }
        ui.button(column, if (logged) "换一个账号" else "登录微软账号", primary = !logged) {
            run(status) {
                ui.show(status, "正在申请验证码…")
                val code = withContext(Dispatchers.IO) { CloudDrive.beginLogin() }
                clipboard.setPrimaryClip(ClipData.newPlainText("OneDrive", code.userCode))
                ui.show(status, "验证码 ${code.userCode}（已复制），等待网页登录…返回可取消")
                open(code.uri)
                CloudDrive.completeLogin(code)
                finishMethod(SyncPlan.Method.OneDrive, backup)
            }
        }
    }

    /** 已经连通：换到这种方式并走下一步 */
    private fun finishMethod(m: SyncPlan.Method, backup: Boolean) {
        if (backup) {
            SyncPlan.setBackup(m)
            go(Step.Done)
        } else {
            use(m)
            go(Step.Backup)
        }
    }

    private fun done() {
        val main = SyncPlan.method()
        val backup = SyncPlan.backup()
        ui.heading(
            column, "配置完成",
            "主同步：${main.label}\n备用：${backup?.label ?: "没有设置"}"
        )
        ClipSync.pairingCode()?.let { code ->
            val invite = SyncInvite.format(code, ClipSync.relayUrl()?.let { ClipRelay.web(it) })
            ui.label(column, "添加设备")
            ui.card(column, "显示二维码", "新设备扫码后可迁移设置") { startActivity(JoinActivity.show(this, gives = true)) }
            ui.card(column, "扫一扫", "扫描新设备显示的二维码") { startActivity(JoinActivity.scan(this)) }
            ui.label(column, "也可在新设备的「同步向导」中选择「已有同步设备」，粘贴配对信息。" +
                if (main == SyncPlan.Method.WebDav || main == SyncPlan.Method.OneDrive) "然后在那台设备上也选 ${main.label}，登录同一个账号。" else "")
            ui.card(column, "配对信息", invite)
            ui.button(column, "复制配对信息", primary = true) { copySecret(this, invite) }
            ui.label(column, "配对信息可用于访问同步内容，请勿外泄。")
        }
        ui.label(column, "同步内容")
        ui.toggle(column, "剪贴板", "复制的文字和图片互通", ClipSync.isEnabled()) { ClipSync.setEnabled(it) }
        if (IfboardSync.configured(this)) {
            ui.toggle(column, "自动同步词库和设置", "默认每天一次，可在「同步与传输」中调整", sp.getBoolean("ifb_auto_sync_daily", true)) {
                sp.edit { putBoolean("ifb_auto_sync_daily", it) }
            }
        }
        ui.toggle(column, "文件传输", "关闭后不收发文件，菜单里也不再显示", Features.transferEnabled) {
            sp.edit { putBoolean(Features.PREF_TRANSFER, it) }
            Features.applyShareTarget()
        }
        ui.button(column, "完成", primary = true) { finish() }
    }

    // ---------------------------------------------------------------- 小工具

    private fun run(status: TextView, canStop: Boolean = true, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        val job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } catch (e: CancellationException) {
                ui.show(status, "已取消")
            } catch (e: Exception) {
                ui.show(status, e.message ?: "出错了，请再试一次", error = true)
            } finally {
                busy = false
                waiting = null
            }
        }
        waiting = job.takeIf { canStop }
        job.start()
    }

    private fun pairIfNeeded() {
        if (!ClipSync.isPaired()) ClipSync.generatePairing()
    }

    /** 换到 [m]。别的方式填过的地址、账号和登录都不动 */
    private fun use(m: SyncPlan.Method, relay: String? = null) {
        pendingCode?.let { ClipSync.setPairingCode(it) }
        pendingCode = null
        pairIfNeeded()
        if (relay != null) sp.edit {
            putString(if (m == SyncPlan.Method.SelfHosted) ClipSync.PREF_SELF_HOSTED_URL else ClipSync.PREF_RELAY_URL, relay)
        }
        SyncPlan.setMethod(m)
        if (!Features.syncEnabled) Features.setSyncEnabled(true)
        ClipSync.onRelayConfigChanged()
        ClipSync.setEnabled(true)
    }

    private val clipboard get() = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager

    private fun pasteButton(edit: EditText) {
        ui.button(column, "粘贴", primary = false) {
            val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
            if (text.isNullOrEmpty()) toast("剪贴板是空的") else edit.setText(text)
        }
    }

    /** 用完的令牌不留在剪贴板和剪贴板历史里 */
    private fun forgetClip(text: String) {
        runCatching {
            val now = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.trim()
            if (now == text && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) clipboard.clearPrimaryClip()
        }
        lifecycleScope.launch(Dispatchers.IO) {
            org.fcitx.fcitx5.android.data.clipboard.ClipboardManager.forget(text)
        }
    }

    private fun open(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { toast("没有找到浏览器") }
    }

    private fun toast(text: String, long: Boolean = false) =
        Toast.makeText(this, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    companion object {
        private const val STATE = "steps"
        const val EXTRA_OPEN = "open"
        const val OPEN_METHOD = "method"
        const val OPEN_BACKUP = "backup"
        const val OPEN_INVITE = "invite"
        const val OPEN_JOIN = "join"
        const val OPEN_ADDRESS = "address"
        const val OPEN_WEBDAV = "webdav"
        const val OPEN_ONEDRIVE = "onedrive"

        internal fun restoreSteps(saved: List<String>): ArrayList<Step> {
            // 域名验证结果只保存在内存中，从备用页返回时也要跳过密钥页。
            val steps = saved.mapTo(ArrayList()) { Step.valueOf(it) }
            steps.remove(Step.SelfHostedKey)

            // 配对码不写进系统的页面存档，配对尚未完成时回到粘贴那一步。
            val join = steps.indexOf(Step.Join)
            if (join >= 0 && steps.last() in listOf(Step.Method, Step.Cloudflare, Step.Address, Step.SelfHosted, Step.WebDav, Step.OneDrive)) {
                steps.subList(join + 1, steps.size).clear()
            }

            return steps
        }

        /** 复制配对信息：标成敏感内容，系统不显示预览，剪贴板历史和同步也不收 */
        internal fun copySecret(ctx: android.content.Context, text: String) {
            val clip = ClipData.newPlainText("Ifboard", text)
            clip.description.extras = PersistableBundle().apply {
                putBoolean(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ClipDescription.EXTRA_IS_SENSITIVE
                    else "android.content.extra.IS_SENSITIVE", true
                )
            }
            (ctx.getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
            Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
        }

        fun intent(ctx: android.content.Context, open: String? = null): Intent =
            Intent(ctx, SyncSetupActivity::class.java).apply { if (open != null) putExtra(EXTRA_OPEN, open) }
    }
}
