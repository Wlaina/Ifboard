/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 键盘内 KeePass 密码库面板（双形态，UI 与键盘原生主题对齐）：
 *  - 打字态（解锁输主密码 / 点搜索框输搜索词）：挂在键盘上方突出一块，主键盘露出，通过 TextInterceptor 接收主键盘输入。
 *  - 选密码态（解锁完成 / 搜索确认后）：铺满键盘按键区覆盖主键盘，完整显示匹配账号与条目列表。
 */
package org.fcitx.fcitx5.android.ifboard.vault

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.inline.TextInterceptor

class VaultPanel(
    private val ctx: Context,
    private val theme: Theme,
    private val service: FcitxInputMethodService,
    private val scope: CoroutineScope
) : TextInterceptor {
    /** 由 InputView 注入：0=工具栏上方内联区（解锁输入），1=铺满键盘区（完整列表），2=工具栏原位（密码候选条） */
    var hostSwitcher: ((mode: Int) -> Unit)? = null

    private fun dp(v: Number): Int = (v.toFloat() * ctx.resources.displayMetrics.density).toInt()
    private fun dpf(v: Number): Float = v.toFloat() * ctx.resources.displayMetrics.density

    private val keyRadiusPx: Float
        get() = dpf(ThemeManager.prefs.letterKeyRadiusDp())

    private val keyPill: Boolean
        get() = ThemeManager.prefs.letterKeyPill()

    private val rootFrame = FrameLayout(ctx)
    val root: View get() = rootFrame

    /** 覆盖态有键盘底色背景；打字态透明（与剪贴板搜索面板一致，浮在键盘底色上） */
    private val container = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.TRANSPARENT)
        setPadding(dp(8), dp(5), dp(8), dp(4))
    }

    // 顶栏（图标按钮风格对齐 ClipboardSearchPanel）
    private val closeBtn = iconBtn(R.drawable.ic_baseline_arrow_back_24, ctx.getString(R.string.ifb_vault_close_cd))
    private val contextTv = textView("", 12f, theme.candidateCommentColor, maxLines = 1).apply {
        ellipsize = TextUtils.TruncateAt.MIDDLE
    }
    private val clearSharedBtn = textKeyBtn(ctx.getString(R.string.ifb_vault_clear_url), KeyStyle.Normal, textSp = 11f)
    private val syncBtn = iconBtn(R.drawable.ic_gb_refresh, ctx.getString(R.string.ifb_vault_sync_cd))
    private val lockBtn = textKeyBtn(ctx.getString(R.string.ifb_vault_lock), KeyStyle.Alt, textSp = 11f)

    // 解锁区（打字态：主键盘输入主密码）
    private val unlockBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val passBox = pillBox()
    private val passDisplayTv = textView(ctx.getString(R.string.ifb_vault_master_hint), 15f, theme.keyTextColor, maxLines = 1).apply {
        ellipsize = TextUtils.TruncateAt.MIDDLE
    }
    private val passClearBtn = iconBtn(R.drawable.ic_gb_close, ctx.getString(R.string.ifb_vault_clear_password_cd))
    private val eyeBtn = textKeyBtn(ctx.getString(R.string.ifb_vault_show), KeyStyle.Alt, textSp = 11f)
    private val bioBtn = keyBtn(ctx.getString(R.string.ifb_vault_bio_unlock), KeyStyle.Alt, textSp = 13f)
    private val unlockBtn = keyBtn(ctx.getString(R.string.ifb_vault_unlock), KeyStyle.Primary, textSp = 13f)
    private val unlockStatusTv = textView("", 11f, theme.candidateCommentColor, maxLines = 2).apply {
        setPadding(dp(6), dp(3), dp(6), 0)
    }

    // 已解锁列表区
    private val unlockedBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val searchBox = pillBox()
    private val searchIcon = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_baseline_search_24)
        imageTintList = ColorStateList.valueOf(theme.candidateCommentColor)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
    }
    private val searchTv = textView("", 14f, theme.keyTextColor, maxLines = 1).apply {
        ellipsize = TextUtils.TruncateAt.END
    }
    private val doneSearchBtn = textKeyBtn(ctx.getString(R.string.ifb_vault_expand), KeyStyle.Primary, textSp = 11f)
    private val clearQueryBtn = iconBtn(R.drawable.ic_gb_close, ctx.getString(R.string.ifb_vault_clear_search_cd))
    private val quickBar = entryCardContainer()
    private val quickTitleTv = textView("", 13f, theme.keyTextColor, maxLines = 1).apply {
        ellipsize = TextUtils.TruncateAt.END
        setTypeface(typeface, Typeface.BOLD)
    }
    private val quickUserBtn = textKeyBtn(ctx.getString(R.string.ifb_vault_username), KeyStyle.Alt, textSp = 12f)
    private val quickPassBtn = textKeyBtn(ctx.getString(R.string.ifb_vault_password), KeyStyle.Primary, textSp = 12f)
    // 工具栏密码候选条（barMode）
    private val barStrip = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val barCloseBtn = iconBtn(R.drawable.ic_gb_close, ctx.getString(R.string.ifb_vault_collapse_bar_cd))
    private val barQueryTv = textView("", 13f, theme.keyTextColor, maxLines = 1).apply {
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), 0, dp(6), 0)
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(theme.keyBackgroundColor)
        }
    }
    private val barCandRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val barCandScroll = android.widget.HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(barCandRow, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT)
    }
    private val barSearchBtn = iconBtn(R.drawable.ic_baseline_search_24, ctx.getString(R.string.ifb_vault_search_cd)).apply {
        imageTintList = ColorStateList.valueOf(theme.candidateCommentColor)
    }
    private val barListBtn = textKeyBtn(ctx.getString(R.string.ifb_vault_list), KeyStyle.Alt, textSp = 11f)

    private val listView = RecyclerView(ctx).apply {
        clipToPadding = false
        overScrollMode = View.OVER_SCROLL_NEVER
        itemAnimator = null
        setPadding(0, dp(2), 0, dp(2))
    }
    private val emptyHintTv = textView("", 12f, theme.candidateCommentColor, maxLines = 1).apply {
        gravity = Gravity.CENTER
        visibility = View.GONE
    }
    private val adapter = VaultAdapter()

    private var showing = false
    val isOpen: Boolean get() = showing
    private var typingMode = false
    private var barMode = false
    private var barTyping = false
    private var coverHost = false
    private var currentPkg = ""
    private var editorUrl = ""
    private var query = ""
    private var composing = ""
    private val masterBuf = StringBuilder()
    private var showPlainMaster = false
    private var unlockJob: Job? = null
    private var refreshJob: Job? = null
    private var unlockInProgress = false
    private var autoPromptTried = false

    private enum class KeyStyle { Normal, Alt, Primary }

    init {
        rootFrame.visibility = View.GONE
        rootFrame.addView(container, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        buildTopBar()
        buildUnlockBox()
        buildUnlockedBox()
        rootFrame.setOnClickListener { }
    }

    // ---- 原生风格基础组件 ----

    private fun circleRipple(): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(theme.keyPressHighlightColor),
        null,
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
    )

    private fun iconBtn(resId: Int, desc: String) = ImageView(ctx).apply {
        setImageResource(resId)
        imageTintList = ColorStateList.valueOf(theme.keyTextColor)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        background = circleRipple()
        contentDescription = desc
    }

    private fun keyBackground(style: KeyStyle, radius: Float): RippleDrawable {
        val bg = when (style) {
            KeyStyle.Normal -> theme.keyBackgroundColor
            KeyStyle.Alt -> theme.altKeyBackgroundColor
            KeyStyle.Primary -> theme.accentKeyBackgroundColor
        }
        return RippleDrawable(
            ColorStateList.valueOf(theme.keyPressHighlightColor),
            GradientDrawable().apply {
                cornerRadius = radius
                setColor(bg)
            },
            null
        )
    }

    private fun radiusFor(heightDp: Int): Float =
        if (keyPill) dpf(heightDp / 2.0f) else keyRadiusPx

    private fun textView(text: String, size: Float, color: Int, maxLines: Int = 1) = TextView(ctx).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        this.maxLines = maxLines
        gravity = Gravity.CENTER_VERTICAL
        setHintTextColor(theme.candidateCommentColor)
    }

    /** 与键盘按键一致的圆角/胶囊按钮 */
    private fun keyBtn(text: String, style: KeyStyle, textSp: Float): TextView = TextView(ctx).apply {
        this.text = text
        textSize = textSp
        gravity = Gravity.CENTER
        maxLines = 1
        setTextColor(
            when (style) {
                KeyStyle.Normal -> theme.keyTextColor
                KeyStyle.Alt -> theme.altKeyTextColor
                KeyStyle.Primary -> theme.accentKeyTextColor
            }
        )
        val h = 40
        background = keyBackground(style, radiusFor(h))
    }

    private fun textKeyBtn(text: String, style: KeyStyle, textSp: Float) = TextView(ctx).apply {
        this.text = text
        textSize = textSp
        gravity = Gravity.CENTER
        maxLines = 1
        setTextColor(
            when (style) {
                KeyStyle.Normal -> theme.keyTextColor
                KeyStyle.Alt -> theme.altKeyTextColor
                KeyStyle.Primary -> theme.accentKeyTextColor
            }
        )
        background = keyBackground(style, radiusFor(30))
    }

    private fun refreshBtnBg(btn: TextView, style: KeyStyle, heightDp: Int = 30) {
        btn.background = keyBackground(style, radiusFor(heightDp))
        btn.setTextColor(
            when (style) {
                KeyStyle.Normal -> theme.keyTextColor
                KeyStyle.Alt -> theme.altKeyTextColor
                KeyStyle.Primary -> theme.accentKeyTextColor
            }
        )
    }

    private fun pillBox() = FrameLayout(ctx).apply {
        background = GradientDrawable().apply {
            cornerRadius = dpf(19f)
            setColor(theme.keyBackgroundColor)
        }
    }

    private fun pillBg(stroke: Boolean) = GradientDrawable().apply {
        cornerRadius = dpf(19f)
        setColor(theme.keyBackgroundColor)
        if (stroke) setStroke(dp(1), theme.genericActiveBackgroundColor)
    }

    private fun entryCardContainer() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        setPadding(dp(10), dp(4), dp(6), dp(4))
        background = GradientDrawable().apply {
            cornerRadius = keyRadiusPx
            setColor(theme.clipboardEntryColor)
        }
        foreground = RippleDrawable(
            ColorStateList.valueOf(theme.keyPressHighlightColor),
            null,
            GradientDrawable().apply {
                cornerRadius = keyRadiusPx
                setColor(Color.WHITE)
            }
        )
    }

    private fun LinearLayout.addFixed(child: View, widthDp: Int, heightDp: Int, leftMarginDp: Int = 0, rightMarginDp: Int = 0) {
        val lp = LinearLayout.LayoutParams(dp(widthDp), dp(heightDp))
        lp.setMargins(dp(leftMarginDp), 0, dp(rightMarginDp), 0)
        addView(child, lp)
    }

    private fun LinearLayout.addFlex(child: View, weight: Float, heightDp: Int, leftMarginDp: Int = 0, rightMarginDp: Int = 0) {
        val lp = LinearLayout.LayoutParams(0, dp(heightDp), weight)
        lp.setMargins(dp(leftMarginDp), 0, dp(rightMarginDp), 0)
        addView(child, lp)
    }

    private fun buildTopBar() {
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        closeBtn.setOnClickListener { close() }
        clearSharedBtn.setOnClickListener {
            VaultSettings.setSharedUrl(ctx, null)
            refreshAll()
        }
        syncBtn.setOnClickListener { manualSync() }
        lockBtn.setOnClickListener {
            VaultRepository.lock()
            VaultBiometric.cancelPrompt()
            query = ""
            composing = ""
            masterBuf.setLength(0)
            enterUnlockTyping()
        }
        bar.addFixed(closeBtn, 38, 36, 0, 2)
        bar.addFlex(contextTv, 1f, 32, 2, 4)
        bar.addFixed(clearSharedBtn, 48, 28, 2, 4)
        bar.addFixed(syncBtn, 36, 36, 0, 0)
        bar.addFixed(lockBtn, 46, 28, 4, 0)
        container.addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(36)
        ))
    }

    private fun buildUnlockBox() {
        passDisplayTv.setPadding(dp(14), 0, dp(4), 0)
        passClearBtn.setImageResource(R.drawable.ic_gb_close)
        passClearBtn.imageTintList = ColorStateList.valueOf(theme.candidateCommentColor)
        passClearBtn.scaleType = ImageView.ScaleType.CENTER_INSIDE
        passClearBtn.setOnClickListener {
            masterBuf.setLength(0)
            composing = ""
            service.postFcitxJob { reset() }
            renderMasterDisplay()
        }
        passBox.addView(passDisplayTv, FrameLayout.LayoutParams(-1, -1))
        passBox.addView(
            passClearBtn,
            FrameLayout.LayoutParams(dp(32), dp(32), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(4) }
        )

        val pwRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(2))
        }
        eyeBtn.setOnClickListener {
            showPlainMaster = !showPlainMaster
            eyeBtn.text = if (showPlainMaster) ctx.getString(R.string.ifb_vault_hide) else ctx.getString(R.string.ifb_vault_show)
            renderMasterDisplay()
        }
        pwRow.addFlex(passBox, 1f, 38)
        pwRow.addFixed(eyeBtn, 48, 38, 6, 0)

        val actionRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(1))
        }
        bioBtn.setOnClickListener { tryBiometric() }
        unlockBtn.setOnClickListener { submitMasterPassword() }
        actionRow.addFlex(bioBtn, 1f, 40, 0, 4)
        actionRow.addFlex(unlockBtn, 1f, 40, 4, 0)

        unlockBox.addView(pwRow)
        unlockBox.addView(actionRow)
        unlockBox.addView(unlockStatusTv)
    }

    private fun buildUnlockedBox() {
        searchBox.setOnClickListener { if (!typingMode) enterSearchTyping() }
        searchTv.setPadding(dp(36), 0, dp(4), 0)
        searchIcon.setOnClickListener { if (!typingMode) enterSearchTyping() }
        doneSearchBtn.setOnClickListener { enterOverlay() }
        clearQueryBtn.imageTintList = ColorStateList.valueOf(theme.candidateCommentColor)
        clearQueryBtn.setOnClickListener {
            query = ""
            composing = ""
            refreshResults()
        }
        searchBox.addView(
            searchIcon,
            FrameLayout.LayoutParams(dp(18), dp(18), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = dp(12) }
        )
        searchBox.addView(searchTv, FrameLayout.LayoutParams(-1, -1))
        searchBox.addView(
            clearQueryBtn,
            FrameLayout.LayoutParams(dp(32), dp(32), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(48) }
        )
        searchBox.addView(
            doneSearchBtn,
            FrameLayout.LayoutParams(dp(46), dp(28), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(5) }
        )

        quickUserBtn.setOnClickListener { adapter.currentOrNull(0)?.let { fillUserName(it) } }
        quickPassBtn.setOnClickListener { adapter.currentOrNull(0)?.let { fillPassword(it) } }
        quickBar.addView(quickTitleTv, LinearLayout.LayoutParams(0, dp(34), 1f))
        quickBar.addView(quickUserBtn, LinearLayout.LayoutParams(dp(52), dp(30)).apply { marginEnd = dp(6) })
        quickBar.addView(quickPassBtn, LinearLayout.LayoutParams(dp(56), dp(30)))

        listView.layoutManager = LinearLayoutManager(ctx)
        listView.adapter = adapter
    }

    // ---- 外部生命周期接口 ----

    fun onInputStarted(info: EditorInfo, restarting: Boolean) {
        currentPkg = info.packageName.orEmpty()
        editorUrl = detectEditorUrl(info)
        if (VaultSettings.pendingOpenOverlay) {
            VaultSettings.pendingOpenOverlay = false
            rootFrame.post { open() }
            return
        }
        if (showing) {
            if (barMode && !barTyping) refreshBarCandidates()
            else if (!barMode && !typingMode) refreshAll()
        }
    }

    private fun detectEditorUrl(info: EditorInfo): String {
        val candidates = ArrayList<String>()
        info.extras?.let { ex ->
            runCatching {
                for (k in ex.keySet()) {
                    val v = ex.get(k)
                    if (v is String && (v.startsWith("http", true) || "://" in v)) candidates.add(v)
                }
            }
        }
        info.hintText?.toString()?.let { candidates.add(it) }
        info.label?.toString()?.let { candidates.add(it) }
        info.privateImeOptions?.let { candidates.add(it) }
        return VaultCore.detectUrlFromCandidates(candidates)
    }

    private fun effectiveUrl(): String =
        VaultSettings.sharedUrl(ctx)
            .ifBlank { VaultSettings.detectedUrl(ctx, currentPkg) }
            .ifBlank { editorUrl }

    private fun isPasswordFieldNow(): Boolean {
        val info = service.currentInputEditorInfo ?: return false
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    }

    fun open() {
        if (!VaultSettings.isEnabled(ctx)) return
        showing = true
        autoPromptTried = false
        if (VaultRepository.isUnlocked(ctx)) {
            enterBar()
            refreshJob?.cancel()
            refreshJob = scope.launch {
                VaultRepository.backgroundRefreshIfNeeded(ctx)
                if (showing) refreshAll()
            }
        } else {
            enterUnlockTyping()
            if (VaultSettings.biometricEnabled(ctx) && VaultBiometric.hasSavedCredential(ctx)) {
                rootFrame.postDelayed({
                    if (showing && !VaultRepository.isUnlocked(ctx) && !autoPromptTried) {
                        autoPromptTried = true
                        tryBiometric()
                    }
                }, 220)
            }
        }
    }

    fun toggle() {
        if (showing) close() else open()
    }

    fun close() {
        if (!showing) return
        showing = false
        releaseInterceptor()
        rootFrame.visibility = View.GONE
        (rootFrame.parent as? android.view.ViewGroup)?.removeView(rootFrame)
        VaultBiometric.cancelPrompt()
        unlockJob?.cancel()
        refreshJob?.cancel()
        masterBuf.setLength(0)
        query = ""
        composing = ""
        showPlainMaster = false
        unlockInProgress = false
        barMode = false
        barTyping = false
        barStrip.removeFromParent()
    }

    // ---- 三种状态切换 ----

    private fun attachInterceptor() {
        if (service.textInterceptor !== this) {
            service.textInterceptor = this
            service.postFcitxJob { reset() }
        }
    }

    private fun releaseInterceptor() {
        // 只在确实持有拦截器时释放；绝不调用目标输入框的 finishComposingText()，
        // 避免在真实登录页打断密码框输入连接引发 onFinishInputView 把面板关掉。
        if (service.textInterceptor === this) {
            service.textInterceptor = null
            service.postFcitxJob { reset() }
        }
    }

    private fun applyContainerStyle(cover: Boolean) {
        coverHost = cover
        container.getChildAt(0)?.visibility = View.VISIBLE
        container.setBackgroundColor(if (cover) theme.backgroundColor else Color.TRANSPARENT)
        container.setPadding(dp(8), dp(5), dp(8), dp(4))
        // 覆盖态顶栏下方加一条原生分割线，区分工具栏与键盘区
        val dividerIdx = container.findViewById<View>(DIVIDER_ID)?.let { container.indexOfChild(it) } ?: -1
        if (cover && dividerIdx < 0) {
            val div = View(ctx).apply {
                id = DIVIDER_ID
                setBackgroundColor(theme.dividerColor)
            }
            container.addView(div, 1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
        } else if (!cover && dividerIdx >= 0) {
            container.removeViewAt(dividerIdx)
        }
        refreshBtnBg(lockBtn, KeyStyle.Alt, 28)
        refreshBtnBg(clearSharedBtn, KeyStyle.Normal, 28)
        refreshBtnBg(eyeBtn, KeyStyle.Alt, 38)
        refreshBtnBg(bioBtn, KeyStyle.Alt, 40)
        refreshBtnBg(unlockBtn, KeyStyle.Primary, 40)
        refreshBtnBg(quickUserBtn, KeyStyle.Alt, 30)
        refreshBtnBg(quickPassBtn, KeyStyle.Primary, 30)
        refreshBtnBg(doneSearchBtn, KeyStyle.Primary, 28)
    }

    private fun exitBarMode() {
        barMode = false
        barTyping = false
        barStrip.removeFromParent()
    }

    /** 状态 1：解锁输密码——键盘上方突出一块 + 主键盘打字 */
    private fun enterUnlockTyping() {
        if (!showing) return
        exitBarMode()
        typingMode = true
        unlockBox.removeFromParent()
        unlockedBox.removeFromParent()
        container.addView(unlockBox, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })
        container.layoutParams?.height = FrameLayout.LayoutParams.WRAP_CONTENT
        applyContainerStyle(false)
        hostSwitcher?.invoke(0)
        attachInterceptor()

        val fileUrlReady = VaultSettings.webdavUrl(ctx).isNotBlank() && VaultSettings.kdbxPath(ctx).isNotBlank()
        if (!fileUrlReady) {
            unlockStatusTv.text = ctx.getString(R.string.ifb_vault_not_configured)
        } else if (!unlockInProgress) {
            unlockStatusTv.text = ctx.getString(R.string.ifb_vault_unlock_hint)
        }
        bioBtn.visibility = if (VaultSettings.biometricEnabled(ctx) && VaultBiometric.hasSavedCredential(ctx)) View.VISIBLE else View.GONE
        renderHeader()
        renderMasterDisplay()
        updateUnlockButtons()
    }

    /** 大列表里的搜索打字（仅手动点进「列表」后使用） */
    private fun enterSearchTyping() {
        if (!showing || !VaultRepository.isUnlocked(ctx)) return
        exitBarMode()
        typingMode = true
        composing = ""
        unlockBox.removeFromParent()
        unlockedBox.removeFromParent()
        rebuildUnlockedViews()
        container.layoutParams?.height = FrameLayout.LayoutParams.WRAP_CONTENT
        applyContainerStyle(false)
        hostSwitcher?.invoke(0)
        attachInterceptor()
        renderHeader()
        renderUnlockedLayout()
    }

    /** 状态 3：完整大列表（仅在用户手动点「列表」时打开） */
    private fun enterOverlay() {
        if (!showing) return
        exitBarMode()
        typingMode = false
        composing = ""
        releaseInterceptor()
        unlockBox.removeFromParent()
        unlockedBox.removeFromParent()
        rebuildUnlockedViews()
        container.layoutParams?.height = FrameLayout.LayoutParams.MATCH_PARENT
        applyContainerStyle(true)
        hostSwitcher?.invoke(1)
        renderHeader()
        refreshResults()
    }

    /** 状态 4（解锁后默认）：工具栏原位密码候选条——不增加高度、不挡输入框、不遮主键盘 */
    private fun enterBar() {
        if (!showing || !VaultRepository.isUnlocked(ctx)) {
            if (showing) enterUnlockTyping()
            return
        }
        exitBarMode()
        releaseInterceptor()
        barMode = true
        barTyping = false
        typingMode = false
        composing = ""
        unlockBox.removeFromParent()
        unlockedBox.removeFromParent()
        barStrip.removeFromParent()
        container.addView(barStrip, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT
        ))
        container.layoutParams?.height = FrameLayout.LayoutParams.MATCH_PARENT
        container.setBackgroundColor(theme.barColor)
        container.setPadding(dp(2), 0, dp(2), 0)
        container.findViewById<View>(DIVIDER_ID)?.let { container.removeView(it) }
        val bar = container.getChildAt(0)
        if (bar !== barStrip) bar?.visibility = View.GONE
        hostSwitcher?.invoke(2)
        renderBar()
    }

    private fun enterBarSearchTyping() {
        if (!showing || !VaultRepository.isUnlocked(ctx)) return
        enterBar()
        barTyping = true
        attachInterceptor()
        renderBar()
    }

    private fun renderBar() {
        barStrip.removeAllViews()
        barStrip.addFixed(barCloseBtn, 36, 38)
        barCloseBtn.setOnClickListener { close() }

        if (barTyping) {
            barStrip.addFixed(barQueryTv, 96, 34, 2, 4)
            barQueryTv.text = (query + composing).ifEmpty { ctx.getString(R.string.ifb_vault_search_hint_short) }
            barQueryTv.setTextColor(if (query.isEmpty() && composing.isEmpty()) theme.candidateCommentColor else theme.keyTextColor)
        } else {
            barStrip.addFixed(barSearchBtn, 36, 38, 0, 2)
            barSearchBtn.setOnClickListener { enterBarSearchTyping() }
        }

        barStrip.addView(barCandScroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))

        refreshBtnBg(barListBtn, KeyStyle.Alt, 28)
        barStrip.addFixed(barListBtn, 44, 28, 4, 0)
        barListBtn.setOnClickListener { enterOverlay() }
        refreshBarCandidates()
    }

    private fun refreshBarCandidates() {
        val items = VaultRepository.items(ctx)
        val matched = VaultCore.matchForContext(items, currentPkg, effectiveUrl(), 20)
        val q = query + (if (barTyping) composing else "")
        val display: List<VaultItem> = if (q.isNotBlank()) {
            val matchedSet = matched.map { it.uuid }.toHashSet()
            VaultCore.search(items, q, 100).sortedByDescending { it.uuid in matchedSet }.take(30)
        } else {
            val seen = matched.map { it.uuid }.toHashSet()
            (matched + items.filter { it.uuid !in seen }).take(40)
        }
        val ordered = prioritizeLearned(display)
        barCandRow.removeAllViews()
        val fontSize = org.fcitx.fcitx5.android.data.prefs.AppPrefs.getInstance().keyboard.candidateFontSize.getValue().toFloat()
        if (display.isEmpty()) {
            barCandRow.addView(textView(if (q.isEmpty()) ctx.getString(R.string.ifb_vault_no_items) else ctx.getString(R.string.ifb_vault_no_match, q), 12f, theme.candidateCommentColor, 1).apply {
                setPadding(dp(10), 0, dp(10), 0)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
            return
        }
        ordered.forEachIndexed { idx, item ->
            val label = item.title.ifBlank { item.userName.ifBlank { ctx.getString(R.string.ifb_vault_untitled_item) } }
            val tv = TextView(ctx).apply {
                text = label
                textSize = fontSize
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                typeface = if (idx == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (idx == 0) theme.accentTextColor else theme.candidateTextColor)
                setPadding(dp(12), 0, dp(12), 0)
                background = RippleDrawable(
                    ColorStateList.valueOf(theme.keyPressHighlightColor),
                    GradientDrawable().apply {
                        cornerRadius = dp(6).toFloat()
                        setColor(Color.TRANSPARENT)
                    },
                    null
                )
                setOnClickListener { onItemPrimaryClick(item) }
                setOnLongClickListener {
                    fillPassword(item)
                    true
                }
            }
            barCandRow.addView(tv, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT
            ).apply { setMargins(dp(1), dp(4), dp(1), dp(4)) })
        }
    }

    private fun rebuildUnlockedViews() {
        unlockedBox.removeAllViews()
        unlockedBox.addView(searchBox, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(38)
        ).apply { topMargin = dp(2) })
        unlockedBox.addView(quickBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6); bottomMargin = dp(4) })
        val listLp = if (typingMode) {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(120))
        } else {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        unlockedBox.addView(listView, listLp)
        val boxLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            if (typingMode) LinearLayout.LayoutParams.WRAP_CONTENT else 0,
            if (typingMode) 0f else 1f
        )
        if (unlockedBox.parent !== container) {
            container.addView(unlockedBox, boxLp)
        } else {
            unlockedBox.layoutParams = boxLp
        }
    }

    private fun renderUnlockedLayout() {
        listView.layoutParams = if (typingMode) {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(120))
        } else {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        doneSearchBtn.visibility = if (typingMode) View.VISIBLE else View.GONE
        searchBox.background = pillBg(typingMode)
        refreshResults()
    }

    private fun View.removeFromParent() {
        (parent as? android.view.ViewGroup)?.removeView(this)
    }

    // ---- 主键盘输入拦截（TextInterceptor） ----

    override fun onCommit(text: String) {
        if (!showing) return
        if (barMode) {
            if (!barTyping) return
            if (composing.isNotEmpty()) composing = ""
            if (query.length < 80) query += text
            renderBar()
            return
        }
        if (!typingMode) return
        if (VaultRepository.isUnlocked(ctx)) {
            if (composing.isNotEmpty()) composing = ""
            if (query.length < 80) query += text
            refreshResults()
        } else {
            if (composing.isNotEmpty()) composing = ""
            for (ch in text) {
                if (ch != '\n' && ch != '\r' && masterBuf.length < 128) masterBuf.append(ch)
            }
            renderMasterDisplay()
        }
    }

    override fun onComposing(text: String) {
        if (!showing) return
        if (barMode) {
            if (!barTyping) return
            composing = text
            barQueryTv.text = (query + composing).ifEmpty { ctx.getString(R.string.ifb_vault_search_hint_short) }
            refreshBarCandidates()
            return
        }
        if (!typingMode) return
        composing = text
        if (VaultRepository.isUnlocked(ctx)) {
            refreshResults()
        } else {
            renderMasterDisplay()
        }
    }

    override fun onBackspace(): Boolean {
        if (!showing) return false
        if (barMode) {
            if (!barTyping) return true
            if (composing.isNotEmpty()) {
                composing = ""
            } else if (query.isNotEmpty()) {
                query = query.dropLast(1)
            } else {
                // 搜索框已空再按退格：退出搜索打字态，保留候选条
                enterBar()
                return true
            }
            renderBar()
            return true
        }
        if (!typingMode) return false
        if (composing.isNotEmpty()) {
            composing = ""
        } else if (VaultRepository.isUnlocked(ctx)) {
            if (query.isNotEmpty()) query = query.dropLast(1)
        } else {
            if (masterBuf.isNotEmpty()) masterBuf.setLength(masterBuf.length - 1)
        }
        if (VaultRepository.isUnlocked(ctx)) refreshResults() else renderMasterDisplay()
        return true
    }

    override fun onReturn(): Boolean {
        if (!showing) return false
        if (barMode) {
            if (barTyping) {
                if (composing.isNotEmpty()) {
                    query += composing
                    composing = ""
                }
                // 确认搜索词后留在候选条里展示过滤结果（不展开大窗口）
                enterBar()
            }
            return true
        }
        if (!typingMode) return false
        if (VaultRepository.isUnlocked(ctx)) {
            if (composing.isNotEmpty()) {
                query += composing
                composing = ""
            }
            enterOverlay()
        } else {
            if (composing.isNotEmpty()) {
                mergeComposingToMaster()
            }
            submitMasterPassword()
        }
        return true
    }

    private fun mergeComposingToMaster() {
        if (composing.isEmpty()) return
        for (c in composing) {
            if (masterBuf.length < 128) masterBuf.append(c)
        }
        composing = ""
        service.postFcitxJob { reset() }
    }

    // ---- 渲染 ----

    private fun renderHeader() {
        val url = effectiveUrl()
        clearSharedBtn.visibility = if (VaultSettings.sharedUrl(ctx).isNotBlank()) View.VISIBLE else View.GONE
        contextTv.text = when {
            url.isNotBlank() -> ctx.getString(R.string.ifb_vault_match_host, VaultCore.extractHost(url))
            currentPkg.isNotBlank() -> ctx.getString(R.string.ifb_vault_app_pkg, currentPkg)
            else -> ctx.getString(R.string.ifb_vault_title)
        }
        val unlocked = VaultRepository.isUnlocked(ctx)
        syncBtn.visibility = if (unlocked) View.VISIBLE else View.GONE
        lockBtn.visibility = if (unlocked) View.VISIBLE else View.GONE
    }

    private fun renderMasterDisplay() {
        passDisplayTv.text = when {
            unlockInProgress -> ctx.getString(R.string.ifb_vault_unlocking)
            masterBuf.isEmpty() && composing.isEmpty() -> ctx.getString(R.string.ifb_vault_master_hint)
            showPlainMaster -> buildString {
                append(masterBuf)
                if (composing.isNotEmpty()) append("[$composing]")
            }
            else -> "•".repeat((masterBuf.length + composing.length).coerceAtMost(40))
        }
        passDisplayTv.setTextColor(
            if (masterBuf.isEmpty() && composing.isEmpty() && !unlockInProgress) theme.candidateCommentColor
            else theme.keyTextColor
        )
        passClearBtn.visibility = if (masterBuf.isNotEmpty() || composing.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateUnlockButtons() {
        unlockBtn.text = if (unlockInProgress) ctx.getString(R.string.ifb_vault_unlocking_btn) else ctx.getString(R.string.ifb_vault_unlock)
        unlockBtn.isEnabled = !unlockInProgress
        bioBtn.isEnabled = !unlockInProgress
        unlockBtn.alpha = if (unlockInProgress) 0.6f else 1f
    }

    private fun unlockMessage(msg: String) {
        if (msg.isNotBlank()) {
            unlockStatusTv.text = msg
            val isCancel = msg == ctx.getString(R.string.ifb_vault_biometric_cancelled) || msg == ctx.getString(R.string.ifb_vault_cancel)
            val color = if (isCancel) theme.candidateCommentColor else Color.parseColor("#E53935")
            unlockStatusTv.setTextColor(color)
        }
    }

    private fun refreshAll() {
        renderHeader()
        if (VaultRepository.isUnlocked(ctx)) {
            if (barMode) enterBar()
            else if (!typingMode) enterOverlay() else refreshResults()
        } else if (!typingMode) {
            enterUnlockTyping()
        }
    }

    // ---- 解锁逻辑 ----

    private fun tryBiometric() {
        if (unlockInProgress) return
        VaultBiometric.decryptWithPrompt(ctx) { bytes, err ->
            if (bytes != null) {
                unlockInProgress = true
                updateUnlockButtons()
                scope.launch {
                    val result = try {
                        VaultRepository.unlockWithMasterBytes(ctx, bytes)
                    } finally {
                        bytes.fill(0)
                    }
                    unlockInProgress = false
                    handleUnlockOutcome(result, null)
                }
            } else {
                unlockMessage(err)
            }
        }
    }

    private fun submitMasterPassword() {
        if (unlockInProgress) return
        // 自动把拼音组字里的剩余字符合入主密码，无需先点「原文」
        if (composing.isNotEmpty()) mergeComposingToMaster()
        if (masterBuf.isEmpty()) return
        val pwd = CharArray(masterBuf.length) { masterBuf[it] }
        masterBuf.setLength(0)
        composing = ""
        renderMasterDisplay()
        unlockInProgress = true
        updateUnlockButtons()
        unlockStatusTv.text = ctx.getString(R.string.ifb_vault_fetching_decrypt)
        unlockStatusTv.setTextColor(theme.candidateCommentColor)
        unlockJob?.cancel()
        unlockJob = scope.launch {
            val wantEnroll = VaultSettings.biometricEnabled(ctx) && VaultBiometric.isSupported(ctx) &&
                !VaultBiometric.hasSavedCredential(ctx) &&
                !VaultSettings.prefs(ctx).getBoolean("bio_enroll_dismissed", false)
            val bioEnrollCopy = if (wantEnroll) pwd.copyOf() else null
            val result = try {
                VaultRepository.unlockWithPassword(ctx, pwd)
            } finally {
                pwd.fill('\u0000')
            }
            unlockInProgress = false
            handleUnlockOutcome(result, bioEnrollCopy)
        }
    }

    private fun handleUnlockOutcome(result: VaultRepository.LoadOutcome, bioEnrollCopy: CharArray?) {
        if (!showing) {
            bioEnrollCopy?.fill('\u0000')
            return
        }
        when (result) {
            is VaultRepository.LoadOutcome.Success -> {
                Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_unlocked_toast, result.count), Toast.LENGTH_SHORT).show()
                unlockStatusTv.text = ""
                query = ""
                enterBar()
                if (bioEnrollCopy != null) {
                    VaultBiometric.enrollAfterUnlock(ctx, bioEnrollCopy) { ok, msg ->
                        bioEnrollCopy.fill('\u0000')
                        if (!ok) {
                            VaultSettings.prefs(ctx).edit().putBoolean("bio_enroll_dismissed", true).apply()
                        }
                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            is VaultRepository.LoadOutcome.Failure -> {
                bioEnrollCopy?.fill('\u0000')
                masterBuf.setLength(0)
                updateUnlockButtons()
                if (typingMode) renderMasterDisplay() else enterUnlockTyping()
                unlockMessage(result.message)
            }
        }
    }

    private fun manualSync() {
        scope.launch {
            val msg = VaultRepository.backgroundForceSync(ctx) ?: ctx.getString(R.string.ifb_vault_synced)
            if (showing) {
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                refreshResults()
            }
        }
    }

    // ---- 列表与匹配 ----

    private fun refreshResults() {
        val items = VaultRepository.items(ctx)
        val matched = VaultCore.matchForContext(items, currentPkg, effectiveUrl(), 20)
        val q = if (typingMode) (query + composing) else query
        val display: List<VaultItem> = if (q.isNotBlank()) {
            val matchedSet = matched.map { it.uuid }.toHashSet()
            VaultCore.search(items, q, 200).sortedByDescending { it.uuid in matchedSet }.take(60)
        } else {
            val seen = matched.map { it.uuid }.toHashSet()
            matched + items.filter { it.uuid !in seen }
        }
        adapter.submit(prioritizeLearned(display))
        searchTv.text = when {
            typingMode -> q.ifEmpty { ctx.getString(R.string.ifb_vault_search_input_hint) }
            query.isNotEmpty() -> query
            matched.isNotEmpty() -> ctx.getString(R.string.ifb_vault_matched_count_hint, matched.size)
            else -> ctx.getString(R.string.ifb_vault_search_cd)
        }
        searchTv.setTextColor(if (!typingMode && q.isEmpty() && matched.isNotEmpty()) theme.candidateCommentColor else theme.keyTextColor)
        doneSearchBtn.visibility = if (typingMode) View.VISIBLE else View.GONE
        (clearQueryBtn.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val targetEnd = if (typingMode) dp(48) else dp(5)
            if (lp.marginEnd != targetEnd) {
                lp.marginEnd = targetEnd
                clearQueryBtn.layoutParams = lp
            }
        }
        clearQueryBtn.visibility = if (query.isNotEmpty() || (typingMode && q.isNotEmpty())) View.VISIBLE else View.GONE

        val top = display.firstOrNull()
        quickBar.visibility = View.VISIBLE
        if (top != null) {
            val tag = if (matched.any { it.uuid == top.uuid }) ctx.getString(R.string.ifb_vault_selected_tag) else ""
            quickTitleTv.text = "$tag${top.title.ifBlank { top.userName }}"
            quickTitleTv.setOnClickListener { onItemPrimaryClick(top) }
        } else {
            quickBar.visibility = View.GONE
        }
        searchBox.background = pillBg(typingMode)
    }

    /** 把「本网站/本应用上次选用的账号」提到首位（首个候选高亮显示），其余顺序不变 */
    private fun prioritizeLearned(list: List<VaultItem>): List<VaultItem> {
        if (list.size <= 1) return list
        val learnedId = VaultSettings.learnedUuid(ctx, currentPkg, effectiveUrl())
        if (learnedId.isBlank() || list.first().uuid == learnedId) return list
        val target = list.firstOrNull { it.uuid == learnedId } ?: return list
        val rest = ArrayList<VaultItem>(list)
        rest.remove(target)
        return listOf(target) + rest
    }

    private fun onItemPrimaryClick(item: VaultItem) {
        // 当前已在密码框或用户名为空：只填密码
        if (isPasswordFieldNow() || item.userName.isBlank()) {
            fillPassword(item)
            return
        }
        if (item.password.isEmpty()) {
            fillUserName(item)
            return
        }
        // 普通登录框一键填全：先填账号 -> Tab 跳到密码框 -> 填入密码并收起
        service.commitSecretText(item.userName)
        VaultSettings.notePicked(ctx, currentPkg, effectiveUrl(), item.uuid)
        runCatching {
            val ic = service.currentInputConnection
            if (ic != null) {
                ic.sendKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_TAB))
                ic.sendKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_TAB))
            }
        }
        val pw = item.password
        val title = item.title
        rootFrame.postDelayed({
            if (service.currentInputEditorInfo != null) {
                service.commitSecretText(pw)
                Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_filled_both, title), Toast.LENGTH_SHORT).show()
                close()
            }
        }, 180)
    }

    private fun fillUserName(item: VaultItem) {
        if (item.userName.isEmpty()) {
            Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_username_empty), Toast.LENGTH_SHORT).show()
            return
        }
        service.commitSecretText(item.userName)
        VaultSettings.notePicked(ctx, currentPkg, effectiveUrl(), item.uuid)
        if (barMode) {
            if (barTyping) enterBar()
        } else if (typingMode) {
            enterOverlay()
        }
        Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_filled_username, item.title), Toast.LENGTH_SHORT).show()
    }

    private fun fillPassword(item: VaultItem) {
        if (item.password.isEmpty()) {
            Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_password_empty), Toast.LENGTH_SHORT).show()
            return
        }
        service.commitSecretText(item.password)
        VaultSettings.notePicked(ctx, currentPkg, effectiveUrl(), item.uuid)
        Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_filled_password, item.title), Toast.LENGTH_SHORT).show()
        close()
    }

    // ---- 适配器 ----

    private inner class VaultAdapter : RecyclerView.Adapter<VaultAdapter.Holder>() {
        private val data = ArrayList<VaultItem>()

        fun submit(list: List<VaultItem>) {
            data.clear()
            data.addAll(list)
            notifyDataSetChanged()
        }

        fun currentOrNull(index: Int): VaultItem? = data.getOrNull(index)

        inner class Holder(val card: LinearLayout) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder {
            val card = entryCardContainer().apply {
                layoutParams = RecyclerView.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) }
            }
            return Holder(card)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = data[position]
            val row = holder.card
            row.removeAllViews()

            val infoCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val titleTv = textView(item.title.ifBlank { ctx.getString(R.string.ifb_vault_untitled) }, 13f, theme.keyTextColor, 1).apply {
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(typeface, Typeface.BOLD)
            }
            val sub = item.userName.ifBlank { VaultCore.extractHost(item.url) }
            val subTv = textView(sub, 11f, theme.candidateCommentColor, 1).apply {
                ellipsize = TextUtils.TruncateAt.END
            }
            infoCol.addView(titleTv)
            if (sub.isNotEmpty()) infoCol.addView(subTv)

            val bUser = textKeyBtn(ctx.getString(R.string.ifb_vault_username), KeyStyle.Alt, textSp = 11f).apply {
                setOnClickListener { fillUserName(item) }
            }
            val bPass = textKeyBtn(ctx.getString(R.string.ifb_vault_password), KeyStyle.Primary, textSp = 11f).apply {
                setOnClickListener { fillPassword(item) }
            }
            row.setOnClickListener { onItemPrimaryClick(item) }

            row.addView(infoCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(bUser, LinearLayout.LayoutParams(dp(48), dp(30)).apply { marginEnd = dp(6) })
            row.addView(bPass, LinearLayout.LayoutParams(dp(52), dp(30)))
        }

        override fun getItemCount(): Int = data.size
    }

    companion object {
        private const val DIVIDER_ID = 0x7f55aa01
    }
}
