/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: Gboard style inline translation and inline voice typing.
 * Both live inside the keyboard area, the keys stay usable.
 */
package org.fcitx.fcitx5.android.input.inline

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.OneShotPreDrawListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.ifboard.translate.Translate
import org.fcitx.fcitx5.android.ifboard.translate.TranslateLangs
import org.fcitx.fcitx5.android.ifboard.translate.TranslateResult
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.keyboard.GboardFont
import org.fcitx.fcitx5.android.input.popup.PopupAction
import org.fcitx.fcitx5.android.input.popup.PopupActionListener
import org.fcitx.fcitx5.android.utils.AppUtil

/** Redirects text produced by the keyboard away from the editor (used by inline translation). */
interface TextInterceptor {
    fun onCommit(text: String)
    fun onComposing(text: String)
    /** @return true if consumed */
    fun onBackspace(): Boolean
    /** @return true if consumed */
    fun onReturn(): Boolean
    /** 编辑框光标 / composing 区域变化（拦截期间由拦截者自行处理，不交给 fcitx 重置） */
    fun onEditorSelectionChanged(selStart: Int, selEnd: Int, composingStart: Int, composingEnd: Int) {}
}

private fun Context.dpf(v: Float) = v * resources.displayMetrics.density
private fun Context.dpi(v: Int) = (v * resources.displayMetrics.density).toInt()

private fun pill(color: Int, radius: Float) = GradientDrawable().apply {
    cornerRadius = radius
    setColor(color)
}

/* ------------------------------------------------------------------ */
/*  Inline translation                                                  */
/* ------------------------------------------------------------------ */

class TranslatePanel(
    private val ctx: Context,
    private val theme: Theme,
    private val service: FcitxInputMethodService,
    private val scope: CoroutineScope
) : TextInterceptor {

    /** 能切换到的语言；正在用的即使没被选进常用也留着 */
    private var langs = TranslateLangs.shown(ctx)

    private val prefs = ctx.getSharedPreferences("ifboard_translate", Context.MODE_PRIVATE)
    private var src = prefs.getString("src", "zh-CN")!!
    private var dst = prefs.getString("dst", "en")!!

    private val buffer = StringBuilder()
    private var composing = ""
    /** 翻译面板语音听写中的实时组合文本，与输入法预编辑分开保存，避免被 fcitx 重置清掉 */
    private var voiceComposing = ""
    /** 当前以 composing（下划线）形式放在编辑框里的译文，Gboard 同款：回车 / 关闭翻译时才定稿 */
    private var lastInserted = ""
    /** lastInserted 对应的原文，用于判断译文是否已是最新 */
    private var translatedFor = ""
    private var job: Job? = null
    /** 按了回车、还在等译文的上一句；它写完之前不动编辑框 */
    private var finishing: Job? = null
    private var lastOffline = false
    private var lastVoicePulse = 1f

    var active = false
        private set

    var voiceActive = false
        private set

    var onActiveChanged: ((Boolean) -> Unit)? = null
    var popupListener: PopupActionListener? = null
    var voiceHost: TranslateVoiceHost? = null

    private val voiceSession = TranslateVoiceSession(
        readBuffer = { buffer.toString() },
        replaceBuffer = { text ->
            buffer.setLength(0)
            buffer.append(text)
        },
        appendBuffer = { text -> buffer.append(text) },
        setComposingText = { text -> voiceComposing = text },
        onTextChanged = { bufferChanged ->
            updateInput()
            if (bufferChanged) retranslate()
        },
        onPermissionRequiredCallback = {
            showStatus("需要麦克风权限，点击授权") { toggleVoice() }
        },
        onListeningChangedCallback = { on ->
            voiceActive = on
            updateVoiceButton(on)
            if (on) showScheme()
        },
        onLevelCallback = { level -> pulseVoice(level) }
    )

    private fun name(code: String) = TranslateLangs.name(code)

    private val srcButton = TextView(ctx)
    private val dstButton = TextView(ctx)

    private fun styleLangButton(tv: TextView) = tv.apply {
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(theme.genericActiveForegroundColor)
        background = pill(theme.genericActiveBackgroundColor, ctx.dpf(16f))
        setPadding(ctx.dpi(16), 0, ctx.dpi(16), 0)
        GboardFont.get(ctx)?.let { typeface = it }
    }

    private val input = TextView(ctx).apply {
        textSize = 15f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.START
        gravity = Gravity.CENTER_VERTICAL
        setTextColor(theme.keyTextColor)
        setHintTextColor(theme.candidateCommentColor)
        hint = "请输入待翻译文本"
        background = GradientDrawable().apply {
            cornerRadius = ctx.dpf(20f)
            setColor(theme.keyBackgroundColor)
            setStroke(ctx.dpi(1), theme.genericActiveBackgroundColor)
        }
        setPadding(ctx.dpi(16), 0, ctx.dpi(16), 0)
    }

    /** 输入框右端的小标签：这句是谁翻的。点一下去翻译设置里换 */
    private val scheme = SchemeChip(ctx, theme, SchemeChip.PREF_TRANSLATE).apply { setOnClickListener { openSettings() } }

    /** 输入框右端的小字：为什么没翻出来。和 [scheme] 只显示一个 */
    private val status = TextView(ctx).apply {
        textSize = 12f
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        setTextColor(theme.candidateCommentColor)
        setPadding(ctx.dpi(8), 0, ctx.dpi(16), 0)
        maxWidth = (ctx.resources.displayMetrics.widthPixels * 0.62f).toInt()
        visibility = View.GONE
    }

    /** 小标签和提示占多宽，输入的文字就让开多宽 */
    private val tail = FrameLayout(ctx).apply {
        addView(scheme, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END).apply { rightMargin = ctx.dpi(8) })
        addView(status, FrameLayout.LayoutParams(-2, -1, Gravity.END))
        addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            val pad = (r - l + ctx.dpi(6)).coerceAtLeast(ctx.dpi(16))
            if (input.paddingRight != pad) input.post { input.setPadding(ctx.dpi(16), 0, pad, 0) }
        }
    }

    /** @param via 刚翻完的这句是谁翻的；null 表示还没翻 */
    private fun showScheme(via: String? = null) {
        showStatus(null)
        scheme.show(if (via == null) Translate.plan(ctx) else Translate.used(ctx, via), via != null)
    }

    private fun showStatus(text: String?, settings: Boolean = false, onClick: (() -> Unit)? = null) {
        if (text != null) scheme.visibility = View.GONE
        val action = onClick ?: if (settings) ({ openSettings() }) else null
        status.text = text.orEmpty()
        status.setTextColor(if (action != null) theme.genericActiveBackgroundColor else theme.candidateCommentColor)
        status.visibility = if (text == null) View.GONE else View.VISIBLE
        status.setOnClickListener(action?.let { fn -> View.OnClickListener { fn() } })
        status.isClickable = action != null
    }

    private fun openSettings() = AppUtil.launchMainToTranslate(ctx)

    private val voicePulse = View(ctx).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.genericActiveBackgroundColor)
        }
        alpha = 0.28f
        visibility = View.GONE
    }

    private val voiceButtonBg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(theme.keyBackgroundColor)
        setStroke(ctx.dpi(1), theme.genericActiveBackgroundColor)
    }

    private val voiceButton = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_gb_mic)
        imageTintList = ColorStateList.valueOf(theme.keyTextColor)
        background = voiceButtonBg
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val p = ctx.dpi(8)
        setPadding(p, p, p, p)
        contentDescription = "翻译语音输入"
        setOnClickListener { toggleVoice() }
    }

    private fun updateVoiceButton(listening: Boolean) {
        if (listening) {
            voiceButtonBg.setColor(theme.genericActiveBackgroundColor)
            voiceButtonBg.setStroke(0, Color.TRANSPARENT)
            voiceButton.imageTintList = ColorStateList.valueOf(theme.genericActiveForegroundColor)
            voiceButton.contentDescription = "停止翻译语音输入"
            voicePulse.visibility = View.VISIBLE
            input.hint = "正在听取…"
        } else {
            voiceButtonBg.setColor(theme.keyBackgroundColor)
            voiceButtonBg.setStroke(ctx.dpi(1), theme.genericActiveBackgroundColor)
            voiceButton.imageTintList = ColorStateList.valueOf(theme.keyTextColor)
            voiceButton.contentDescription = "翻译语音输入"
            voicePulse.animate().cancel()
            voicePulse.scaleX = 1f
            voicePulse.scaleY = 1f
            lastVoicePulse = 1f
            voicePulse.visibility = View.GONE
            input.hint = "请输入待翻译文本"
        }
    }

    private fun pulseVoice(rmsdB: Float) {
        val s = 1f + (rmsdB.coerceIn(0f, 10f) / 10f) * 0.16f
        if (kotlin.math.abs(s - lastVoicePulse) < 0.03f) return
        lastVoicePulse = s
        voicePulse.animate().scaleX(s).scaleY(s).setDuration(90).start()
    }

    private fun iconButton(icon: Int, desc: String, onClick: () -> Unit) = ImageView(ctx).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(theme.keyTextColor)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = desc
        setOnClickListener { onClick() }
    }

    val root: View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        // 直接透明复用 keyboardView 的模糊/纯色/自定义图片背景，避免与键盘背景产生透明度或色差
        setBackgroundColor(Color.TRANSPARENT)
        setPadding(ctx.dpi(8), ctx.dpi(6), ctx.dpi(8), ctx.dpi(6))
        val langRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(iconButton(R.drawable.ic_baseline_arrow_back_24, "关闭翻译") { setActive(false) },
                LinearLayout.LayoutParams(ctx.dpi(40), ctx.dpi(36)))
            addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            addView(styleLangButton(srcButton), LinearLayout.LayoutParams(-2, ctx.dpi(32)))
            addView(iconButton(R.drawable.ic_gb_swap, "交换语言") { swap() },
                LinearLayout.LayoutParams(ctx.dpi(44), ctx.dpi(36)))
            addView(styleLangButton(dstButton), LinearLayout.LayoutParams(-2, ctx.dpi(32)))
            addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            addView(iconButton(R.drawable.ic_gb_settings, "翻译设置") { openSettings() },
                LinearLayout.LayoutParams(ctx.dpi(40), ctx.dpi(36)))
        }
        addView(langRow, LinearLayout.LayoutParams(-1, ctx.dpi(38)))
        val inputRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(FrameLayout(ctx).apply {
                addView(input, FrameLayout.LayoutParams(-1, -1))
                addView(tail, FrameLayout.LayoutParams(-2, -1, Gravity.END))
            }, LinearLayout.LayoutParams(0, -1, 1f))
            addView(FrameLayout(ctx).apply {
                clipChildren = false
                addView(voicePulse, FrameLayout.LayoutParams(ctx.dpi(36), ctx.dpi(36), Gravity.CENTER))
                addView(voiceButton, FrameLayout.LayoutParams(ctx.dpi(36), ctx.dpi(36), Gravity.CENTER))
            }, LinearLayout.LayoutParams(ctx.dpi(42), ctx.dpi(42)).apply { marginStart = ctx.dpi(6) })
        }
        addView(inputRow, LinearLayout.LayoutParams(-1, ctx.dpi(42)).apply { topMargin = ctx.dpi(4) })
    }

    init {
        srcButton.setOnClickListener { src = next(src, allowSame = false); save(); retranslate(); onSourceLanguageChanged() }
        dstButton.setOnClickListener { dst = next(dst, allowSame = false); save(); retranslate() }
        attachLangSlidePicker(srcButton, { src }) { picked ->
            if (picked == dst) swap() else { src = picked; save(); retranslate(); onSourceLanguageChanged() }
        }
        attachLangSlidePicker(dstButton, { dst }) { picked ->
            if (picked == src) swap() else { dst = picked; save(); retranslate() }
        }
        refreshLabels()
    }

    /** 长按语言胶囊弹出竖向列表，上下滑动切换语言（复用按键长按气泡动画） */
    private fun attachLangSlidePicker(btn: TextView, currentCode: () -> String, onPicked: (String) -> Unit) {
        val viewId = View.generateViewId().also { btn.id = it }
        var menuShown = false
        var menuWasShown = false
        val triggerRect = Rect()
        val loc = intArrayOf(0, 0)
        btn.setOnLongClickListener { v ->
            val listener = popupListener ?: return@setOnLongClickListener false
            v.getLocationInWindow(loc)
            triggerRect.set(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
            menuShown = true
            menuWasShown = true
            v.parent?.requestDisallowInterceptTouchEvent(true)
            InputFeedbacks.hapticFeedback(v)
            val idx = langs.indexOfFirst { it.code == currentCode() }.coerceAtLeast(0)
            listener.onPopupAction(
                PopupAction.ShowChoiceAction(viewId, langs.map { it.name }, triggerRect, idx) { pickedIdx ->
                    langs.getOrNull(pickedIdx)?.code?.let(onPicked)
                }
            )
            true
        }
        btn.setOnTouchListener { v, event ->
            val listener = popupListener ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    menuShown = false
                    menuWasShown = false
                    false
                }
                MotionEvent.ACTION_MOVE -> if (menuShown) {
                    val dismissed = PopupAction.ChangeFocusAction(viewId, event.x, event.y)
                        .also { listener.onPopupAction(it) }.outResult
                    if (dismissed) menuShown = false
                    true
                } else false
                MotionEvent.ACTION_UP -> if (menuWasShown) {
                    if (menuShown) {
                        PopupAction.TriggerAction(viewId).also { listener.onPopupAction(it) }
                        listener.onPopupAction(PopupAction.DismissAction(viewId))
                    }
                    menuShown = false
                    menuWasShown = false
                    true
                } else false
                MotionEvent.ACTION_CANCEL -> if (menuWasShown) {
                    if (menuShown) listener.onPopupAction(PopupAction.DismissAction(viewId))
                    menuShown = false
                    menuWasShown = false
                    true
                } else false
                else -> false
            }
        }
    }

    private fun next(cur: String, allowSame: Boolean): String {
        val i = langs.indexOfFirst { it.code == cur }
        var n = langs[(i + 1) % langs.size].code
        if (!allowSame && (n == src || n == dst)) n = langs[(langs.indexOfFirst { it.code == n } + 1) % langs.size].code
        return n
    }

    private fun swap() {
        val t = src; src = dst; dst = t; save(); retranslate(); onSourceLanguageChanged()
    }

    private fun onSourceLanguageChanged() {
        if (voiceActive) voiceHost?.onLanguageChanged(voiceSession)
    }

    /** 切换翻译面板语音输入：听写结果只进入翻译输入框，不写宿主、不自动发送 */
    fun toggleVoice() {
        if (!active) return
        voiceHost?.toggle(voiceSession) { TranslateVoice.languageTag(src) }
    }

    /** 翻译面板打开期间按住空格/麦克风说话：同样送到翻译输入框 */
    fun startHeldVoice(): Boolean {
        if (!active) return false
        return voiceHost?.startHeld(voiceSession) { TranslateVoice.languageTag(src) } == true
    }

    /** 取消翻译面板语音输入并退出监听 */
    fun cancelVoice() {
        voiceHost?.cancel(voiceSession)
    }

    private fun save() {
        prefs.edit().putString("src", src).putString("dst", dst).apply()
        refreshLabels()
    }

    private fun refreshLabels() {
        srcButton.text = name(src)
        dstButton.text = name(dst)
    }

    fun toggle() = setActive(!active)

    fun setActive(on: Boolean) {
        if (on == active) return
        active = on
        if (on) {
            buffer.clear(); composing = ""; voiceComposing = ""; lastInserted = ""; translatedFor = ""
            langs = TranslateLangs.shown(ctx)
            showScheme()
            service.textInterceptor = this
        } else {
            if (service.textInterceptor === this) service.textInterceptor = null
            // 关闭翻译面板时立即中止翻译语音，释放麦克风且不触发额外翻译
            voiceHost?.abort(voiceSession)
            voiceSession.abortComposing()
            job?.cancel()
            finishing?.cancel()
            // 关闭翻译时保留已经出现在编辑框里的译文
            commitOutput()
            buffer.clear(); composing = ""; voiceComposing = ""
            popupListener?.apply {
                onPopupAction(PopupAction.DismissAction(srcButton.id))
                onPopupAction(PopupAction.DismissAction(dstButton.id))
            }
        }
        animateExpand(on)
        updateInput()
        onActiveChanged?.invoke(on)
    }

    /** 仅动画属性合成（alpha/scaleY/translationY + GPU layer），避免逐帧改 height 引发 ConstraintLayout 全键盘重排卡顿 */
    private fun animateExpand(on: Boolean) {
        root.animate().cancel()
        if (on) {
            root.visibility = View.VISIBLE
            root.alpha = 0f
            OneShotPreDrawListener.add(root) {
                val h = root.height.toFloat().coerceAtLeast(1f)
                root.pivotX = root.width * 0.5f
                root.pivotY = h
                root.scaleY = 0.86f
                root.translationY = ctx.dpf(10f)
                root.animate()
                    .alpha(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .setDuration(190)
                    .setInterpolator(DecelerateInterpolator(2f))
                    .withLayer()
                    .start()
            }
        } else {
            if (root.visibility != View.VISIBLE) return
            val h = root.height.toFloat().coerceAtLeast(1f)
            root.pivotX = root.width * 0.5f
            root.pivotY = h
            root.animate()
                .alpha(0f)
                .scaleY(0.86f)
                .translationY(ctx.dpf(10f))
                .setDuration(150)
                .setInterpolator(AccelerateInterpolator())
                .withLayer()
                .withEndAction {
                    if (!active) {
                        root.visibility = View.GONE
                        root.alpha = 1f
                        root.scaleY = 1f
                        root.translationY = 0f
                    }
                }
                .start()
        }
    }

    private fun updateInput() {
        input.text = buffer.toString() + composing + voiceComposing
    }

    override fun onCommit(text: String) {
        voiceSession.onManualEdit()
        buffer.append(text); composing = ""; updateInput(); retranslate()
    }

    override fun onComposing(text: String) {
        composing = text; updateInput()
    }

    /**
     * Gboard 方式：翻译框有原文时退格删原文（编辑框里的译文随之更新，原文删空时译文一并移除）；
     * 翻译框为空时退格交给编辑框，正常删除已定稿的内容。
     */
    override fun onBackspace(): Boolean {
        if (buffer.isEmpty()) {
            // 正在语音听写或有未定稿语音文字时，吞掉退格避免误删宿主编辑框正文
            if (voiceComposing.isNotEmpty() || voiceActive) return true
            // 原文已空但编辑框里还留着未定稿译文（例如网络返回晚了）：先把它删掉
            if (lastInserted.isNotEmpty()) {
                job?.cancel()
                finishing?.cancel()
                write("")
                return true
            }
            return false
        }
        voiceSession.onManualEdit()
        buffer.deleteCharAt(buffer.length - 1)
        updateInput(); retranslate()
        return true
    }

    override fun onReturn(): Boolean {
        val wasVoice = voiceActive
        if (wasVoice) voiceHost?.stop(voiceSession)
        if (buffer.isEmpty()) return wasVoice
        // 定稿当前译文，开始新的一句；若译文还没回来，等它回来再定稿
        val q = buffer.toString()
        buffer.clear(); composing = ""; voiceComposing = ""
        updateInput()
        job?.cancel()
        if (q == translatedFor) {
            commitOutput()
        } else {
            val before = finishing
            finishing = scope.launch {
                before?.join()
                if (request(q)) commitOutput()
                else {
                    // 没翻出来：原文放回去，不让用户白打
                    buffer.insert(0, q)
                    updateInput()
                }
            }
        }
        return true
    }

    /** 翻一句并写进编辑框；翻不出来时在输入框右端说明原因 */
    private suspend fun request(q: String): Boolean = when (val r = Translate.run(ctx, q, src, dst)) {
        is TranslateResult.Ok -> {
            lastOffline = r.offline
            showScheme(r.via)
            write(r.text, q)
            true
        }
        is TranslateResult.Failed -> {
            showStatus(r.message, r.settings)
            false
        }
    }

    override fun onEditorSelectionChanged(selStart: Int, selEnd: Int, composingStart: Int, composingEnd: Int) {
        // 应用或用户把 composing 结束了（点了别处、应用自行定稿）：视为译文已定稿，下一句重新开始
        if (lastInserted.isNotEmpty() && composingStart < 0 && composingEnd < 0) {
            job?.cancel()
            lastInserted = ""; translatedFor = ""
            voiceSession.onManualEdit()
            buffer.clear(); composing = ""
            updateInput()
        }
    }

    private fun retranslate() {
        if (!active) return
        job?.cancel()
        val q = buffer.toString()
        if (q.isBlank()) {
            // 原文删空：立即移除编辑框里的译文，不等防抖（上一句还在等译文时先不动）
            if (finishing?.isActive != true) {
                write("")
                showScheme()
            }
            return
        }
        val before = finishing?.takeIf { it.isActive }
        job = scope.launch {
            before?.join()
            // 离线翻译不费流量，停手后更快出结果
            delay(if (lastOffline) 180 else 350)
            request(q)
        }
    }

    private fun write(out: String, source: String = "") {
        val ic = service.currentInputConnection ?: return
        if (out.isEmpty() && lastInserted.isEmpty()) return
        // 用 composing 区域承载译文，替换 / 删除不再依赖 getTextBeforeCursor 比对（微信等编辑框常比对失败）
        ic.setComposingText(out, 1)
        lastInserted = out
        translatedFor = if (out.isEmpty()) "" else source
    }

    private fun commitOutput() {
        if (lastInserted.isNotEmpty()) service.currentInputConnection?.finishComposingText()
        lastInserted = ""; translatedFor = ""
    }
}
