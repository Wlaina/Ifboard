/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 翻译面板语音输入纯逻辑（输出抽象、语种映射、单次听写会话状态）。
 */
package org.fcitx.fcitx5.android.input.inline

/**
 * 语音听写输出目标：
 * - 主键盘语音写到宿主编辑框（InputConnection）；
 * - 翻译面板语音只写到翻译输入框，不写宿主编辑框、也不自动发送。
 */
interface VoiceOutput {
    /** 用于判断句间分隔符的前文（至少包含光标前 1 个字符） */
    fun textBeforeCursor(): CharSequence?

    /** 更新正在听写的实时组合文本 */
    fun setComposing(text: String)

    /** 定稿一段文本，并保留后续仍在识别/待校正的组合文本 */
    fun commit(text: String, composingAfter: String = "")

    /** 正常收尾：保留眼前的组合文本 */
    fun finishComposing()

    /** 取消本次听写：丢弃未定稿及本次会话新增的文本 */
    fun cancelComposing()

    /** 面板关闭或键盘收起时中止听写：丢弃未定稿文本，不触发额外翻译或宿主写入 */
    fun abortComposing() = cancelComposing()

    /** 语音条左侧按钮是否按“取消”处理（翻译模式为 true，主键盘维持原行为） */
    val cancelOnBack: Boolean get() = false

    /** 缺少麦克风权限时的回调 */
    fun onPermissionRequired() {}

    /** 语音监听状态变化 */
    fun onListeningChanged(active: Boolean) {}

    /** 麦克风音量变化（0..10） */
    fun onLevel(level: Float) {}
}

/** 翻译面板调用已有语音识别条的宿主桥接 */
interface TranslateVoiceHost {
    fun toggle(output: VoiceOutput, languageProvider: () -> String)
    fun startHeld(output: VoiceOutput, languageProvider: () -> String): Boolean
    fun cancel(output: VoiceOutput)
    fun abort(output: VoiceOutput)
    fun stop(output: VoiceOutput)
    fun onLanguageChanged(output: VoiceOutput)
}

object TranslateVoice {
    private val LOCALE_TAGS = mapOf(
        "zh-CN" to "zh-CN",
        "zh-TW" to "zh-TW",
        "en" to "en-US",
        "ja" to "ja-JP",
        "ko" to "ko-KR",
        "fr" to "fr-FR",
        "de" to "de-DE",
        "es" to "es-ES",
        "ru" to "ru-RU",
        "hu" to "hu-HU",
        "it" to "it-IT",
        "pt" to "pt-BR",
        "pl" to "pl-PL",
        "uk" to "uk-UA",
        "nl" to "nl-NL",
        "cs" to "cs-CZ",
        "sk" to "sk-SK",
        "ro" to "ro-RO",
        "tr" to "tr-TR",
        "el" to "el-GR",
        "sv" to "sv-SE",
        "da" to "da-DK",
        "no" to "nb-NO",
        "fi" to "fi-FI",
        "bg" to "bg-BG",
        "hr" to "hr-HR",
        "sr" to "sr-RS",
        "sl" to "sl-SI",
        "et" to "et-EE",
        "lv" to "lv-LV",
        "lt" to "lt-LT",
        "he" to "he-IL",
        "ar" to "ar-SA",
        "fa" to "fa-IR",
        "hi" to "hi-IN",
        "bn" to "bn-BD",
        "vi" to "vi-VN",
        "th" to "th-TH",
        "id" to "id-ID",
        "ms" to "ms-MY",
        "tl" to "fil-PH"
    )

    /** 将翻译栏语种代码转为语音识别常用的 BCP-47 语言标签 */
    fun languageTag(translateCode: String): String {
        val code = translateCode.trim()
        if (code.isEmpty()) return "zh-CN"
        return LOCALE_TAGS[code] ?: code
    }
}

/**
 * 翻译面板单次语音听写会话的状态机（纯逻辑，不依赖 Android View / InputConnection）。
 * - 听写结果只进入翻译输入框（buffer + voiceComposing），不写宿主、不自动发送；
 * - 正常停止（finishComposing）保留本次听写内容并触发翻译预览更新；
 * - 取消退出（cancelComposing）丢弃未定稿并回滚本次会话新增，保留听写前原文（若有手动编辑则不覆盖）；
 * - 中止退出（abortComposing，用于关闭翻译面板/收起键盘）静默清掉未定稿并屏蔽后续迟到回调。
 */
class TranslateVoiceSession(
    private val readBuffer: () -> String,
    private val replaceBuffer: (String) -> Unit,
    private val appendBuffer: (String) -> Unit,
    private val setComposingText: (String) -> Unit,
    private val onTextChanged: (bufferChanged: Boolean) -> Unit,
    private val onPermissionRequiredCallback: () -> Unit = {},
    private val onListeningChangedCallback: (Boolean) -> Unit = {},
    private val onLevelCallback: (Float) -> Unit = {}
) : VoiceOutput {

    var active: Boolean = false
        private set

    private var baseBuffer: String = ""
    private val sessionCommitted = StringBuilder()
    private var composing: String = ""
    private var manualEdited: Boolean = false

    override val cancelOnBack: Boolean = true

    fun begin() {
        active = true
        baseBuffer = readBuffer()
        sessionCommitted.setLength(0)
        composing = ""
        manualEdited = false
        setComposingText("")
    }

    /** 听写期间用户手动键入、退格或清空时调用，避免取消语音误抹掉手动修改 */
    fun onManualEdit() {
        if (active) manualEdited = true
    }

    override fun textBeforeCursor(): CharSequence? = readBuffer().takeIf { it.isNotEmpty() }

    override fun setComposing(text: String) {
        if (!active) return
        composing = text
        setComposingText(text)
        onTextChanged(false)
    }

    override fun commit(text: String, composingAfter: String) {
        if (!active) return
        val changed = text.isNotEmpty()
        if (changed) {
            appendBuffer(text)
            if (!manualEdited) sessionCommitted.append(text)
        }
        val composingChanged = composing != composingAfter
        composing = composingAfter
        setComposingText(composingAfter)
        if (changed || composingChanged) onTextChanged(changed)
    }

    override fun finishComposing() {
        if (!active) return
        val pending = composing
        composing = ""
        setComposingText("")
        if (pending.isNotEmpty()) {
            appendBuffer(pending)
            if (!manualEdited) sessionCommitted.append(pending)
            onTextChanged(true)
        }
    }

    override fun cancelComposing() {
        val wasActive = active
        val hadComposing = composing.isNotEmpty()
        composing = ""
        setComposingText("")
        var bufferReverted = false
        if (wasActive && !manualEdited && sessionCommitted.isNotEmpty()) {
            if (readBuffer() == baseBuffer + sessionCommitted.toString()) {
                replaceBuffer(baseBuffer)
                bufferReverted = true
            }
        }
        active = false
        sessionCommitted.setLength(0)
        if (hadComposing || bufferReverted) onTextChanged(bufferReverted)
    }

    override fun abortComposing() {
        val hadComposing = composing.isNotEmpty()
        active = false
        composing = ""
        sessionCommitted.setLength(0)
        setComposingText("")
        if (hadComposing) onTextChanged(false)
    }

    override fun onPermissionRequired() {
        onPermissionRequiredCallback()
    }

    override fun onListeningChanged(active: Boolean) {
        if (active) begin() else this.active = false
        onListeningChangedCallback(active)
    }

    override fun onLevel(level: Float) {
        if (active) onLevelCallback(level)
    }
}
