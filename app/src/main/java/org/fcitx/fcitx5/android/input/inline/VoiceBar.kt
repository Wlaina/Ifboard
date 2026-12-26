/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 语音条。盖在菜单栏上，键盘照常能用；边说边把字写进输入框。
 */
package org.fcitx.fcitx5.android.input.inline

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.ifboard.voice.DoubaoVoice
import org.fcitx.fcitx5.android.ifboard.voice.OfflineAsr
import org.fcitx.fcitx5.android.ifboard.voice.OfflineVoiceModel
import org.fcitx.fcitx5.android.ifboard.voice.VoiceAi
import org.fcitx.fcitx5.android.ifboard.voice.VoiceRefiner
import org.fcitx.fcitx5.android.ifboard.voice.VoiceText
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.keyboard.GboardFont
import org.fcitx.fcitx5.android.utils.AppUtil
import splitties.dimensions.dp
import timber.log.Timber

class VoiceBar(
    private val ctx: Context,
    private val theme: Theme,
    private val service: FcitxInputMethodService,
    private val languageProvider: () -> String
) {
    private val handler = Handler(Looper.getMainLooper())
    /** 回收查询 / 下载用的临时识别器；stop() 不清它，避免临时识别器泄漏 */
    private val cleanupHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var ready = false
    /** 手机里能用的识别服务，一个不行换下一个 */
    private var services: List<() -> SpeechRecognizer?> = emptyList()
    private var serviceIndex = 0
    private var sessionSeq = 0
    private var finalizedSeq = -1
    private var lastPartial = ""
    private var eosMs = 0L
    private var currentLang = ""
    /** 这次用谁来认：手机系统的识别服务、本机离线模型（sherpa-onnx），或者豆包 */
    private enum class Mode { System, Offline, Doubao }
    private var mode = Mode.System
    /** 点了停止，正在把最后一句识别完 */
    private var finishing = false

    /** 按着空格说话：松手前都只是组合文字，上滑取消时才能一个字不留 */
    var held = false
        private set

    /** 按住说话时每次音量变化 */
    var onLevel: ((Float) -> Unit)? = null
    /** 按住说话中途结束（出错、要权限），不等松手 */
    var onHoldEnd: (() -> Unit)? = null

    /** 按住说话时已经定下来的字 */
    private val settled = StringBuilder()
    /** 说完了、还在改准的几句，先显示边说边出的字；[Waiting.prefix] 是和前面隔开用的空格或逗号 */
    private class Waiting(val prefix: String, val draft: String)
    private val waiting = ArrayDeque<Waiting>()

    /** 输入框里的组合文字：定下来但还没上屏的 + 等着改准的 + 正在说的 */
    private fun showComposing(partial: String) {
        service.currentInputConnection?.setComposingText(settled.toString() + waiting.joinToString("") { it.prefix + it.draft } + partial, 1)
    }

    /** 一句话定下来了 */
    private fun commitSentence(text: String, partial: String = "") {
        if (held) {
            settled.append(text)
            showComposing(partial)
            return
        }
        val ic = service.currentInputConnection ?: return
        ic.beginBatchEdit()
        ic.commitText(text, 1)
        if (waiting.isNotEmpty() || partial.isNotEmpty()) showComposing(partial)
        ic.endBatchEdit()
    }

    /** 没等到最后结果，就用眼前的字 */
    private fun keepPartial() {
        if (held) settled.append(lastPartial) else service.currentInputConnection?.finishComposingText()
        lastPartial = ""
    }

    private val streamListener = object : OfflineAsr.Listener {
        override fun onReady() {
            ready = true
            segPrefix = null
            say("正在听取…")
            showScheme(true)
            Timber.i("IfboardVoiceT %s ready +%dms", mode, System.currentTimeMillis() - sessionStartMs)
        }

        private fun prefixFor(text: String) = segPrefix ?: VoiceText.separator(
            waiting.lastOrNull()?.draft ?: settled.takeIf { it.isNotEmpty() }
                ?: service.currentInputConnection?.getTextBeforeCursor(1, 0), text
        ).also { segPrefix = it }

        /** 本句前要补的分隔（空格或逗号），在这一句开始出字时根据光标前的文字定下来 */
        private var segPrefix: String? = null

        override fun onPartial(text: String) {
            if (!active) return
            lastPartial = text
            if (text.isEmpty()) return
            lastPartial = prefixFor(text) + text
            showComposing(lastPartial)
            say(text)
        }

        override fun onSentence(draft: String) {
            if (!active) return
            waiting.addLast(Waiting(prefixFor(draft), draft))
            segPrefix = null
            lastPartial = ""
            showComposing("")
        }

        override fun onFinal(text: String) {
            if (!active) return
            val w = waiting.removeFirstOrNull()
            commitSentence(w?.prefix.orEmpty() + text, lastPartial)
            if (!finishing && lastPartial.isEmpty()) say("正在听取…")
            showScheme(true) // AI 接口中途连不上时会自动不用它，标签要跟着变
        }

        override fun onLevel(level: Float) = pulseTo(level)

        /** 话都认出来了：改准再等一小会儿，等不到就用现在的字 */
        override fun onDrafted() {
            if (!active || !finishing) return
            handler.removeCallbacks(giveUp)
            handler.postDelayed(giveUp, if (VoiceAi.active(service) == VoiceAi.Off) RefineWaitMs else AiWaitMs)
        }

        override fun onFinished() = stop()

        override fun onError(message: String) {
            if (!active) return
            Timber.w("IfboardVoice %s: %s", mode, message)
            stopEngine()
            val failed = mode
            listening = false
            if (failed == Mode.Doubao && offlineFits(languageProvider()) && !message.contains("权限")) return takeOverFromDoubao()
            waiting.forEach { settled.append(it.prefix).append(it.draft) }
            waiting.clear()
            val nothing = lastPartial.isEmpty() && settled.isEmpty()
            keepPartial()
            if (!held) settled.setLength(0)
            if (message.contains("权限")) {
                holdOver()
                notice(message)
                return
            }
            if (finishing) {
                if (!nothing) return stop()
                // 一个字都没出来，得让人知道为什么
                notice(message)
                handler.removeCallbacks(giveUp)
                handler.postDelayed(giveUp, 1500)
                return
            }
            // 离线的不行（模型损坏、麦克风被占用等）、豆包连不上又没装离线的，就用手机系统的
            mode = Mode.System
            notice(if (failed == Mode.Offline) "离线语音不可用，改用系统识别" else "$message，先用系统识别")
            handler.postDelayed({ if (active && !listening) listen() }, if (failed == Mode.Doubao) 1200 else 300)
        }

        /** 豆包中途不行了：这句已经录下的交给离线识别从头听，没说完就接着听 */
        private fun takeOverFromDoubao() {
            val heard = DoubaoVoice.takeUnheard()
            segPrefix = null
            lastPartial = ""
            showComposing("")
            mode = Mode.Offline
            if (finishing) {
                handler.removeCallbacks(giveUp)
                if (heard.isEmpty()) return stop()
                handler.postDelayed(giveUp, FinishTimeoutMs)
            }
            // 等豆包那边把麦克风放开
            handler.postDelayed({ if (active && !listening) listen(heard) }, 150)
        }
    }

    /** 离线识别只支持中文、英文 */
    private fun offlineFits(lang: String) = OfflineVoiceModel.usable(service) && chineseOrEnglish(lang)

    private fun chineseOrEnglish(lang: String) =
        lang.startsWith("zh") || lang.startsWith("en") || lang.startsWith("cmn") || lang.startsWith("yue")

    private fun pickMode(lang: String) = when {
        chineseOrEnglish(lang) && DoubaoVoice.usable(service) -> Mode.Doubao
        offlineFits(lang) -> Mode.Offline
        else -> Mode.System
    }

    /** 停下正在用的离线或豆包识别；还没出来的字不再要 */
    private fun stopEngine() = when (mode) {
        Mode.Offline -> OfflineAsr.stop()
        Mode.Doubao -> DoubaoVoice.stop()
        Mode.System -> {}
    }

    private val giveUp = Runnable { stop() }

    private fun pulseTo(rmsdB: Float) {
        if (held) onLevel?.invoke(rmsdB)
        // at most 38dp across, the bar is 40dp high
        val s = 1f + (rmsdB.coerceIn(0f, 10f) / 10f) * (MaxPulse - 1f)
        // 每秒回调 ~10~20 次：变化不明显时不再新建动画，省掉无效的重绘
        if (kotlin.math.abs(s - lastPulseScale) < 0.04f) return
        lastPulseScale = s
        pulse.animate().scaleX(s).scaleY(s).setDuration(90).start()
    }

    /** 识别服务不支持分段会话（立即报错）时回退到逐句模式 */
    private var segmentedUnsupported = false
    private var sessionStartMs = 0L
    private var segmentedSession = false
    private var lastPulseScale = 1f
    /** 当前分段内是否收到过实时部分结果 */
    private var partialSeenInSegment = false
    // 仅记录耗时（毫秒），不记录识别内容
    private var speechBeginMs = 0L
    private var firstPartialLogged = false
    private var lastPartialMs = 0L

    private val endFallbackRunnable = Runnable {
        if (!active || finalizedSeq == sessionSeq) return@Runnable
        val text = lastPartial
        if (text.isNotEmpty()) {
            finalizedSeq = sessionSeq
            listening = false
            keepPartial()
            Timber.i("IfboardVoiceT fast-commit +%dms after end of speech", System.currentTimeMillis() - eosMs)
            runCatching { recognizer?.cancel() }
            again()
        }
    }

    /** 接着听下一句；已经点了停止就到此为止 */
    private fun again() {
        if (!active) return
        if (finishing) return stop()
        handler.postDelayed({ if (active && !listening) listen() }, 40)
    }

    var active = false
        private set

    /** Ifboard: lets the input view hide the toolbar underneath while listening */
    var onActiveChanged: ((Boolean) -> Unit)? = null

    private val scheme = SchemeChip(ctx, theme, SchemeChip.PREF_VOICE).apply {
        setOnClickListener { AppUtil.launchMainToVoice(ctx) }
    }

    /** 现在用哪种方案听写：离线、离线 · 精准、接了哪家 AI，还是手机系统自带的识别 */
    private fun showScheme(working: Boolean) = when (mode) {
        Mode.Offline -> scheme.show(VoiceRefiner.plan(service), working, VoiceRefiner.planShort(service))
        Mode.Doubao -> scheme.show("豆包", working)
        Mode.System -> scheme.show(systemSchemeName(), working, if (preferOffline) systemSchemeName().replace("语音 · ", "") else null)
    }

    /** 听写过程中的字：太长时保留最后说的 */
    private fun say(text: String) {
        status.ellipsize = TextUtils.TruncateAt.START
        status.text = text
    }

    /** 出错、要权限等提示：从头显示，方案标签先让开 */
    private fun notice(text: String) {
        scheme.visibility = View.GONE
        status.ellipsize = TextUtils.TruncateAt.END
        status.text = text
    }

    private fun systemSchemeName(): String {
        val pkg = systemServicePkg ?: resolveRecognitionService(service)?.packageName.orEmpty().also { systemServicePkg = it }
        val name = if (pkg == GoogleTtsPackage || pkg == GooglePackage) "谷歌语音" else "系统语音"
        return if (preferOffline) "$name · 离线" else name
    }

    private var systemServicePkg: String? = null

    private val status = TextView(ctx).apply {
        textSize = 15f
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.START
        setTextColor(theme.keyTextColor)
        GboardFont.get(ctx)?.let { typeface = it }
    }

    // Gboard style: a soft ring behind the mic follows the voice level (stays inside the bar)
    private val pulse = View(ctx).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.genericActiveBackgroundColor)
        }
        alpha = 0.3f
    }

    private val mic = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_gb_mic)
        imageTintList = ColorStateList.valueOf(theme.genericActiveForegroundColor)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.genericActiveBackgroundColor)
        }
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val p = ctx.dp(6); setPadding(p, p, p, p)
        contentDescription = "停止语音输入"
        setOnClickListener { finish() }
    }

    private val back = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_baseline_arrow_back_24)
        imageTintList = ColorStateList.valueOf(theme.keyTextColor)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = "关闭语音输入"
        setOnClickListener { finish() }
    }

    private val row = VoiceBarRow(ctx, scheme, status, "正在听取…")

    /** 两边让开的宽度不一样时（横屏的摄像头），正中间往哪边偏多少像素 */
    fun setCenterShift(px: Int) {
        row.shift = px
    }

    val root: View = FrameLayout(ctx).apply {
        visibility = View.GONE
        isClickable = true
        // transparent: the toolbar underneath is hidden while listening, so this shows exactly the keyboard background
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        addView(back, FrameLayout.LayoutParams(ctx.dp(48), -1, Gravity.START))
        addView(row, FrameLayout.LayoutParams(-1, -1))
        addView(pulse, FrameLayout.LayoutParams(ctx.dp(MicSize), ctx.dp(MicSize), Gravity.END or Gravity.CENTER_VERTICAL).apply {
            rightMargin = ctx.dp(9)
        })
        addView(mic, FrameLayout.LayoutParams(ctx.dp(MicSize), ctx.dp(MicSize), Gravity.END or Gravity.CENTER_VERTICAL).apply {
            rightMargin = ctx.dp(9)
        })
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            ready = true
            say("正在听取…")
            showScheme(true)
            Timber.i("IfboardVoiceT ready +%dms offline=%s segmented=%s", System.currentTimeMillis() - sessionStartMs, preferOffline, segmentedSession)
        }
        override fun onBeginningOfSpeech() {
            speechBeginMs = System.currentTimeMillis()
            firstPartialLogged = false
        }
        override fun onRmsChanged(rmsdB: Float) = pulseTo(rmsdB)
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {
            eosMs = System.currentTimeMillis()
            pulse.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
            // 分段会话由 onSegmentResults 负责上屏，不能提前 cancel 掉整段会话
            if (!segmentedSession && lastPartial.isNotEmpty() && finalizedSeq != sessionSeq) {
                handler.removeCallbacks(endFallbackRunnable)
                // 已经松手了就多等一下完整的结果，反正不接着听
                handler.postDelayed(endFallbackRunnable, if (finishing) 600L else 120L)
            }
        }
        override fun onError(error: Int) {
            handler.removeCallbacks(endFallbackRunnable)
            listening = false
            if (!ready && !segmentedUnsupported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                (error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) &&
                System.currentTimeMillis() - sessionStartMs < 1500
            ) {
                segmentedUnsupported = true
                Timber.w("IfboardVoice: segmented session rejected (%d), fall back to per-utterance mode", error)
                if (active) handler.postDelayed({ if (active && !listening) listen() }, 40)
                return
            }
            if (lastPartial.isNotEmpty()) finalizedSeq = sessionSeq
            keepPartial()
            if (finishing) return stop()
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    say("正在听取…")
                    again()
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    // 有的识别服务自己没有麦克风权限，也报这个错：Ifboard 有权限就换一个试试
                    if (granted()) nextService(error) else {
                        holdOver()
                        notice("需要麦克风权限")
                    }
                // 连不上识别服务、服务出错、不认这种语言、正忙着：都换下一个试
                else -> nextService(error)
            }
        }
        override fun onResults(results: Bundle?) {
            handler.removeCallbacks(endFallbackRunnable)
            listening = false
            if (finalizedSeq == sessionSeq) {
                lastPartial = ""
                again()
                return
            }
            val finalText = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            val text = finalText.ifEmpty { lastPartial }
            finalizedSeq = sessionSeq
            lastPartial = ""
            if (text.isNotEmpty()) commitSentence(text) else if (!held) service.currentInputConnection?.finishComposingText()
            Timber.i("IfboardVoiceT final +%dms after end of speech", if (eosMs > 0) System.currentTimeMillis() - eosMs else -1)
            again()
        }
        override fun onPartialResults(partialResults: Bundle?) {
            val stable = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            val unstable = partialResults?.getString("android.speech.extra.UNSTABLE_TEXT").orEmpty()
            val text = stable + unstable
            if (text.isNotEmpty()) {
                val now = System.currentTimeMillis()
                if (!firstPartialLogged && speechBeginMs > 0) {
                    firstPartialLogged = true
                    Timber.i("IfboardVoiceT first-partial +%dms after speech begin", now - speechBeginMs)
                } else if (lastPartialMs > 0 && now - lastPartialMs > 700) {
                    Timber.i("IfboardVoiceT partial gap %dms", now - lastPartialMs)
                }
                lastPartialMs = now
                partialSeenInSegment = true
                lastPartial = text
                worked = true
                showComposing(text)
                say(text)
            }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}

        // Android 13+ 连续听写：一次会话内按停顿分段输出，不再每句话销毁重启识别器（Gboard 同款思路）
        override fun onSegmentResults(segmentResults: Bundle) {
            handler.removeCallbacks(endFallbackRunnable)
            val text = segmentResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull().orEmpty().ifEmpty { lastPartial }
            if (text.isNotEmpty() && !partialSeenInSegment) {
                // 识别服务在分段模式下不推送实时文字时，出字反而要等整段说完：之后改回逐句模式（有实时文字）
                segmentedUnsupported = true
                Timber.w("IfboardVoice: no partial results in segmented session, fall back to per-utterance mode")
                runCatching { recognizer?.cancel() }
                listening = false
                handler.postDelayed({ if (active && !listening) listen() }, 40)
            }
            Timber.i("IfboardVoiceT segment +%dms after last partial", if (lastPartialMs > 0) System.currentTimeMillis() - lastPartialMs else -1)
            partialSeenInSegment = false
            firstPartialLogged = false
            lastPartial = ""
            if (text.isNotEmpty()) commitSentence(text) else if (!held) service.currentInputConnection?.finishComposingText()
            say("正在听取…")
        }

        override fun onEndOfSegmentedSession() {
            handler.removeCallbacks(endFallbackRunnable)
            listening = false
            finalizedSeq = sessionSeq
            if (lastPartial.isNotEmpty()) keepPartial()
            again()
        }
    }

    /**
     * 键盘语言（输入法）切换后，用新语言重新开始识别；已识别出的内容先上屏，避免切换后无法输出。
     */
    fun onLanguageChanged() {
        if (!active) return
        val lang = languageProvider()
        if (lang == currentLang) return
        // 离线模型和豆包本身中英混合，中英之间切换不用重开
        if (mode != Mode.System && pickMode(lang) == mode) {
            currentLang = lang
            return
        }
        handler.removeCallbacks(endFallbackRunnable)
        stopEngine()
        waiting.forEach { settled.append(it.prefix).append(it.draft) }
        waiting.clear()
        keepPartial()
        if (!held) settled.setLength(0)
        finalizedSeq = sessionSeq
        runCatching { recognizer?.cancel() }
        listening = false
        mode = pickMode(lang)
        handler.postDelayed({ if (active && !listening) listen() }, 60)
    }

    /** 点麦克风：开始听；已经在听就停下 */
    fun start() {
        if (active) stop() else begin(hold = false)
    }

    /** 按住空格开始说。本来就在听的话，当作要停下，返回 false */
    fun startHeld(): Boolean {
        // 上一句还在收尾就先收掉，马上听新的
        if (active && finishing) stop()
        if (active) {
            stop()
            return false
        }
        begin(hold = true)
        return held
    }

    /** 松开空格：把话说完的部分上屏。[cancel] 是上滑取消，一个字都不留 */
    fun release(cancel: Boolean) {
        if (!active || !held) return
        if (!cancel) return finish()
        settled.setLength(0)
        waiting.clear()
        lastPartial = ""
        service.currentInputConnection?.setComposingText("", 1)
        stop()
    }

    /** 按住说话中途进行不下去了：已经说的留下，之后松手也不再管，让提示能看完 */
    private fun holdOver() {
        if (!held) return
        service.currentInputConnection?.finishComposingText()
        settled.setLength(0)
        held = false
        onHoldEnd?.invoke()
    }

    private fun begin(hold: Boolean) {
        active = true
        held = hold
        settled.setLength(0)
        waiting.clear()
        services = emptyList()
        serviceIndex = 0
        worked = false
        status.setOnClickListener(null)
        status.isClickable = false
        root.animate().cancel()
        root.visibility = View.VISIBLE
        root.alpha = 0f
        root.animate().alpha(1f).setDuration(180).start()
        mic.scaleX = 0.5f; mic.scaleY = 0.5f
        mic.animate().scaleX(1f).scaleY(1f).setDuration(260)
            .setInterpolator(android.view.animation.OvershootInterpolator(2.5f)).start()
        say("请稍候…")
        onActiveChanged?.invoke(true)
        mode = pickMode(languageProvider())
        systemServicePkg = null
        showScheme(false)
        if (mode == Mode.System) probeOfflineSupport()
        listen()
    }

    private var preferOffline = false

    /**
     * Android 13+：查询识别服务已安装的离线语言；当前语言支持离线但还没下载时，请求后台下载一次。
     * 用独立的识别器查询，避免与正在进行的听写互相占用。
     */
    private fun probeOfflineSupport() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val lang = languageProvider()
        if (offlineLangs != null && lang in probedLangs) return
        probedLangs += lang
        val probe = createSpeechRecognizer(service) ?: return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
        }
        runCatching {
            probe.checkRecognitionSupport(intent, ContextCompat.getMainExecutor(service),
                object : android.speech.RecognitionSupportCallback {
                    override fun onSupportResult(support: android.speech.RecognitionSupport) {
                        val installed = support.installedOnDeviceLanguages.toSet()
                        offlineLangs = installed
                        val supported = support.supportedOnDeviceLanguages
                        val pending = support.pendingOnDeviceLanguages
                        Timber.i(
                            "IfboardVoiceT support lang=%s installed=%s pending=%s supportedHasLang=%s",
                            lang, installed, pending, supported.any { langMatches(it, lang) }
                        )
                        if (!installed.any { langMatches(it, lang) } && !pending.any { langMatches(it, lang) } &&
                            supported.any { langMatches(it, lang) } && lang !in downloadRequested
                        ) {
                            downloadRequested += lang
                            // 用新的识别器发下载请求（查询用的识别器可能已因回调报错被回收）
                            createSpeechRecognizer(service)?.let { dl ->
                                val ok = runCatching {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                        dl.triggerModelDownload(intent, ContextCompat.getMainExecutor(service),
                                            object : android.speech.ModelDownloadListener {
                                                private var lastLogged = -10
                                                override fun onProgress(completedPercent: Int) {
                                                    if (completedPercent - lastLogged >= 10) {
                                                        lastLogged = completedPercent
                                                        Timber.i("IfboardVoiceT model %s download %d%%", lang, completedPercent)
                                                    }
                                                }
                                                override fun onSuccess() {
                                                    Timber.i("IfboardVoiceT model %s downloaded", lang)
                                                    // 下载完成后下次听写即走离线
                                                    offlineLangs = (offlineLangs ?: emptySet()) + lang
                                                }
                                                override fun onScheduled() {
                                                    Timber.i("IfboardVoiceT model %s download scheduled", lang)
                                                }
                                                override fun onError(error: Int) {
                                                    Timber.i("IfboardVoiceT model %s download error %d", lang, error)
                                                    downloadRequested -= lang
                                                }
                                            })
                                    } else {
                                        dl.triggerModelDownload(intent)
                                    }
                                }.isSuccess
                                Timber.i("IfboardVoiceT requested offline model download for %s ok=%s", lang, ok)
                                cleanupHandler.postDelayed({ runCatching { dl.destroy() } }, 10 * 60_000L)
                            }
                        }
                        cleanupHandler.postDelayed({ runCatching { probe.destroy() } }, 3000)
                        // 首次会话已按在线方式开始：还没出字就立即换成离线识别
                        if (active && listening && !preferOffline && lastPartial.isEmpty() && isOfflineInstalled(currentLang)) {
                            runCatching { recognizer?.cancel() }
                            listening = false
                            handler.postDelayed({ if (active && !listening) listen() }, 40)
                        }
                    }

                    override fun onError(error: Int) {
                        Timber.i("IfboardVoiceT support check error %d", error)
                        // 部分服务先报错再给结果，延后回收
                        cleanupHandler.postDelayed({ runCatching { probe.destroy() } }, 3000)
                    }
                })
        }.onFailure { runCatching { probe.destroy() } }
    }

    private fun isOfflineInstalled(lang: String) = offlineLangs?.any { langMatches(it, lang) } == true

    private fun granted() =
        ContextCompat.checkSelfPermission(service, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** 这次说话里，现在用的识别服务出过字（出过字的偶尔报错就再试，不急着换） */
    private var worked = false

    /** 现在的识别服务不行，换下一个；都试过了才告诉用户 */
    private fun nextService(error: Int) {
        Timber.w("IfboardVoice: service %d/%d failed with %d", serviceIndex + 1, services.size, error)
        runCatching { recognizer?.destroy() }
        recognizer = null
        if (!active) return
        if (worked) worked = false else serviceIndex++
        if (serviceIndex < services.size) handler.postDelayed({ if (active && !listening) listen() }, 60)
        else showUnavailable(error)
    }

    /** [heard] 见 [OfflineAsr.start] */
    private fun listen(heard: List<FloatArray> = emptyList()) {
        if (!granted()) {
            // a fresh install has no microphone permission yet: ask for it like Gboard does
            holdOver()
            notice("需要麦克风权限，请在弹出的窗口中允许")
            runCatching { org.fcitx.fcitx5.android.ui.main.MicPermissionActivity.launch(service) }
            handler.postDelayed({ stop() }, 1500)
            return
        }
        if (mode != Mode.System) {
            currentLang = languageProvider()
            if (!finishing) say("正在准备…")
            ready = false
            listening = true
            lastPartial = ""
            sessionStartMs = System.currentTimeMillis()
            if (mode == Mode.Doubao) DoubaoVoice.start(service, streamListener) else OfflineAsr.start(service, streamListener, heard, listen = !finishing)
            return
        }
        if (services.isEmpty()) services = recognizers(service)
        while (recognizer == null && serviceIndex < services.size) {
            recognizer = runCatching { services[serviceIndex]() }.getOrNull()?.also { it.setRecognitionListener(listener) }
            if (recognizer == null) serviceIndex++
        }
        val r = recognizer ?: return showUnavailable(0)
        val lang = languageProvider()
        currentLang = lang
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra("android.speech.extra.DICTATION_MODE", true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, service.packageName)
            // 本机已装离线模型时直接走离线识别：不经网络往返，实时文字明显更快（Gboard 默认也是离线优先）
            preferOffline = isOfflineInstalled(lang)
            if (preferOffline) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            // 实测（Google 语音服务，中英文）：分段会话模式说话期间经常完全不推送实时文字，
            // 整句说完才一次性出字，体感很慢；逐句模式能边说边出字，所以默认使用逐句模式 + 快速续听
            segmentedSession = UseSegmentedSession && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !segmentedUnsupported
            if (segmentedSession) {
                // 分段会话：停顿只产生分段结果，整段会话持续收音，省掉每句话重启识别器的 0.5~1 秒空窗
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, SegmentedSessionMillis)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 600L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 300L)
            } else {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 240L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 120L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 100L)
            }
        }
        status.setOnClickListener(null)
        status.isClickable = false
        say("正在听取…")
        val seq = ++sessionSeq
        lastPartial = ""
        eosMs = 0L
        listening = true
        ready = false
        sessionStartMs = System.currentTimeMillis()
        partialSeenInSegment = false
        lastPartialMs = 0L
        speechBeginMs = 0L
        firstPartialLogged = false
        r.startListening(intent)
        // a recognizer that cannot be reached (e.g. hidden or unconfigured by the ROM) never calls back
        handler.postDelayed({
            if (active && listening && !ready && sessionSeq == seq) {
                listening = false
                nextService(SpeechRecognizer.ERROR_CLIENT)
            }
        }, 3500)
    }

    /** 手机里的识别服务都不能用：告诉用户怎么办，点一下就去 */
    private fun showUnavailable(error: Int) {
        listening = false
        val offline = OfflineVoiceModel.installed(service)
        holdOver()
        val none = services.isEmpty() || resolveRecognitionService(service) == null
        notice(
            when {
                !offline && none -> "手机没有自带语音识别，点这里下载离线语音"
                !offline && (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) ->
                    "网络不通，点这里下载离线语音"
                !offline -> "手机自带的识别用不了，点这里下载离线语音"
                !OfflineVoiceModel.enabled(service) -> "手机自带的识别用不了，点这里打开离线语音"
                else -> "这种语言现在认不了，点这里看语音设置"
            }
        )
        status.setOnClickListener {
            stop()
            AppUtil.launchMainToVoice(ctx)
        }
        handler.postDelayed({ if (active) stop() }, 8000)
    }

    /** 说完了（点停止、松开空格）：把最后一句认完再收起；再点一次就立刻收起 */
    private fun finish() {
        if (!listening || finishing) return stop()
        finishing = true
        // 多半一眨眼就好
        say(lastPartial.trim(' ', ',', '，').ifEmpty { if (settled.isEmpty()) "正在识别…" else "好了" })
        pulse.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
        when (mode) {
            Mode.Offline -> OfflineAsr.finish()
            Mode.Doubao -> DoubaoVoice.finish()
            Mode.System -> runCatching { recognizer?.stopListening() }
        }
        handler.postDelayed(giveUp, if (mode == Mode.System) SystemWaitMs else FinishTimeoutMs)
    }

    fun stop() {
        if (!active) return
        active = false
        finishing = false
        handler.removeCallbacksAndMessages(null)
        status.setOnClickListener(null)
        status.isClickable = false
        stopEngine()
        mode = Mode.System
        runCatching { recognizer?.stopListening() }
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        listening = false
        lastPartial = ""
        // 组合文字原样留下，就是上屏
        service.currentInputConnection?.finishComposingText()
        settled.setLength(0)
        waiting.clear()
        if (held) onHoldEnd?.invoke()
        held = false
        pulse.animate().cancel()
        pulse.scaleX = 1f; pulse.scaleY = 1f
        root.animate().cancel()
        root.animate().alpha(0f).setDuration(140).withEndAction { if (!active) root.visibility = View.GONE }.start()
        onActiveChanged?.invoke(false)
    }

    companion object {
        private const val MicSize = 30
        /** 停下后最多等这么久：模型刚开始加载时用得上 */
        private const val FinishTimeoutMs = 15_000L
        /** 字都出来了，改准最多再等这么久 */
        private const val RefineWaitMs = 1500L
        /** 用了 AI 改准的，等久一点 */
        private const val AiWaitMs = 8000L
        /** 系统识别服务收尾 */
        private const val SystemWaitMs = 1500L
        private const val UseSegmentedSession = false
        /** 分段会话最长持续时间，到时自动续开下一段 */
        // Google 语音服务按 Integer 读取该值（传 Long 会被当成 0 并忽略分段会话）
        private const val SegmentedSessionMillis: Int = 5 * 60_000
        private const val GoogleTtsPackage = "com.google.android.tts"
        private const val GoogleTtsRecognizer =
            "com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService"
        private const val GooglePackage = "com.google.android.googlequicksearchbox"
        private const val GoogleRecognizer = "com.google.android.voicesearch.serviceapi.GoogleRecognitionService"
        private const val MaxPulse = 38f / MicSize

        /** 进程内缓存：识别服务已安装的离线语言 */
        private var offlineLangs: Set<String>? = null
        private val probedLangs = mutableSetOf<String>()
        private val downloadRequested = mutableSetOf<String>()

        /** zh-CN / cmn-Hans-CN / zh 之类写法互相匹配 */
        private fun langMatches(a: String, b: String): Boolean {
            fun norm(x: String) = x.lowercase().replace('_', '-')
                .replace("cmn-hans", "zh").replace("cmn", "zh").replace("-hans", "")
            val x = norm(a); val y = norm(b)
            if (x == y) return true
            val xl = x.substringBefore('-'); val yl = y.substringBefore('-')
            if (xl != yl) return false
            // 只给了语言没给地区时视为匹配；都带地区则要求地区一致
            val xr = x.substringAfter('-', ""); val yr = y.substringAfter('-', "")
            return xr.isEmpty() || yr.isEmpty() || xr == yr
        }

        fun isAvailable(ctx: Context): Boolean =
            OfflineVoiceModel.usable(ctx) || DoubaoVoice.usable(ctx) ||
            SpeechRecognizer.isRecognitionAvailable(ctx) ||
                resolveRecognitionService(ctx) != null ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx))

        /** 依次试的识别服务：先用系统默认的，再点名找装着的每一个，最后是手机本机的 */
        fun recognizers(ctx: Context): List<() -> SpeechRecognizer?> = buildList {
            val pm = ctx.packageManager
            if (SpeechRecognizer.isRecognitionAvailable(ctx)) add { SpeechRecognizer.createSpeechRecognizer(ctx) }
            val named = pm.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .mapNotNull { it.serviceInfo?.let { si -> ComponentName(si.packageName, si.name) } } +
                ComponentName(GoogleTtsPackage, GoogleTtsRecognizer) + ComponentName(GooglePackage, GoogleRecognizer)
            named.distinct().filter { isServiceEnabled(pm, it) }.sortedBy {
                when (it.packageName) {
                    GoogleTtsPackage -> 0
                    GooglePackage -> 1
                    else -> 2
                }
            }.forEach { add { SpeechRecognizer.createSpeechRecognizer(ctx, it) } }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) {
                add { SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) }
            }
        }

        fun resolveRecognitionService(ctx: Context): ComponentName? {
            val pm = ctx.packageManager
            Settings.Secure.getString(ctx.contentResolver, "voice_recognition_service")
                ?.takeIf { it.isNotBlank() }
                ?.let(ComponentName::unflattenFromString)
                ?.takeIf { isServiceEnabled(pm, it) }
                ?.let { return it }

            val candidates = pm.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .mapNotNull { ri ->
                    val si = ri.serviceInfo ?: return@mapNotNull null
                    ComponentName(si.packageName, si.name).takeIf { isServiceEnabled(pm, it) }
                }
            if (candidates.isNotEmpty()) {
                return candidates.minBy {
                    when (it.packageName) {
                        GoogleTtsPackage -> 0
                        GooglePackage -> 1
                        else -> 2
                    }
                }
            }

            val known = listOf(
                ComponentName(GoogleTtsPackage, GoogleTtsRecognizer),
                ComponentName(GooglePackage, GoogleRecognizer)
            )
            return known.firstOrNull { isServiceEnabled(pm, it) }
        }

        fun createSpeechRecognizer(ctx: Context, forceExplicitComponent: Boolean = false): SpeechRecognizer? =
            runCatching {
                val pm = ctx.packageManager
                val configured = Settings.Secure.getString(ctx.contentResolver, "voice_recognition_service")
                    ?.takeIf { it.isNotBlank() }
                    ?.let(ComponentName::unflattenFromString)
                    ?.takeIf { isServiceEnabled(pm, it) }
                when {
                    !forceExplicitComponent && configured != null && SpeechRecognizer.isRecognitionAvailable(ctx) ->
                        SpeechRecognizer.createSpeechRecognizer(ctx)
                    else -> resolveRecognitionService(ctx)?.let {
                        SpeechRecognizer.createSpeechRecognizer(ctx, it)
                    } ?: when {
                        !forceExplicitComponent && SpeechRecognizer.isRecognitionAvailable(ctx) ->
                            SpeechRecognizer.createSpeechRecognizer(ctx)
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx) ->
                            SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
                        else -> null
                    }
                }
            }.getOrNull()

        private fun isServiceEnabled(pm: PackageManager, cn: ComponentName): Boolean = runCatching {
            val si = pm.getServiceInfo(cn, 0)
            val svcEnabled = when (pm.getComponentEnabledSetting(cn)) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> false
                else -> si.enabled
            }
            val appEnabled = si.applicationInfo?.enabled != false
            svcEnabled && appEnabled
        }.getOrDefault(false)
    }
}
