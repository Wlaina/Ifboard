/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Gboard-like English typing helpers for the English (keyboard-us) input method:
 *  - auto capitalization following the editor's caps mode
 *  - double-space inserts ". "
 *  - autocorrect on space using the system spell checker (Gboard's), backspace undoes it
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import timber.log.Timber
import java.util.Locale

class EnglishAssist(private val service: FcitxInputMethodService) {

    var enabled = false
        private set

    private val prefs = org.fcitx.fcitx5.android.data.prefs.AppPrefs.getInstance().keyboard

    private val handler = Handler(Looper.getMainLooper())
    private var lastSpaceTime = 0L
    private var lastCorrection: Pair<String, String>? = null
    private var session: SpellCheckerSession? = null
    private var pendingWord: String? = null
    /** 和 [pendingWord] 配套的手指落点；没有或不适合猜时为 null */
    private var pendingTap: EnglishTapCorrector.Typed? = null
    private var pendingStrict = false
    /** 有些手机不让拼写检查服务在后台启动：会话建得成，但永远不回话。等不到一次后就不再等 */
    private var spellSilent = false
    private val spellTimeout = Runnable {
        val word = pendingWord ?: return@Runnable
        val tap = pendingTap
        pendingWord = null
        pendingTap = null
        spellSilent = true
        if (tap != null) correctByTap(word, tap, strict = true, suggested = null)
    }
    private var lastSelEnd = -1
    private var typedLettersSinceSel = 0
    private var lastLetterTime = 0L

    private val wordBeforeSpace = Regex("(?:^|[^A-Za-z'])([A-Za-z][A-Za-z']{1,30}) $")

    fun onStartInput(info: EditorInfo) {
        lastSelEnd = if (info.initialSelEnd >= 0) info.initialSelEnd else -1
        typedLettersSinceSel = 0
        lastLetterTime = 0L
        lastSpaceTime = 0L
        lastCorrection = null
    }

    fun onImeUpdate(ime: InputMethodEntry) {
        // 自动大写、双击空格句号、系统英文拼写纠错只对英语键盘开启
        enabled = KeyboardCatalog.isEnglish(ime.uniqueName)
        lastCorrection = null
        lastSelEnd = -1
        typedLettersSinceSel = 0
        lastLetterTime = 0L
        if (!enabled) closeSession()
    }

    private fun editorAllowsCorrection(): Boolean {
        val info: EditorInfo = service.currentInputEditorInfo ?: return false
        val type = info.inputType
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        if (type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0) return false
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_FILTER -> false
            else -> true
        }
    }

    /** whether the cursor is at a position where Gboard would capitalize automatically */
    fun shouldAutoCap(selStart: Int = -1, selEnd: Int = -1): Boolean {
        val prevEnd = lastSelEnd
        val letters = typedLettersSinceSel
        if (selStart >= 0 && selEnd >= 0) {
            lastSelEnd = selEnd
            typedLettersSinceSel = 0
        }
        if (!enabled || !prefs.englishAutoCapitalize.getValue()) return false
        val info = service.currentInputEditorInfo ?: return false
        val type = info.inputType
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        val capFlags = type and CAP_FLAGS
        if (capFlags == 0) return false
        if (capFlags and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0) return true
        // 光标刚因连续输入普通英文字母而前移，在词首/句首大写模式下必然无需大写，省去同步 Binder IPC
        if (selStart >= 0 && selStart == selEnd && prevEnd >= 0 && letters > 0 &&
            selStart in (prevEnd + 1)..(prevEnd + letters) &&
            SystemClock.uptimeMillis() - lastLetterTime < 500L
        ) {
            return false
        }
        val ic = service.currentInputConnection ?: return false
        return runCatching { ic.getCursorCapsMode(type) != 0 }.getOrDefault(false)
    }

    /** @return true if the action has been fully handled here */
    fun beforeKeyAction(action: KeyAction): Boolean {
        if (!enabled) return false
        if (action !is KeyAction.SymAction) {
            lastCorrection = null
            if (action is KeyAction.FcitxKeyAction && action.act.length == 1 && action.act[0].isLetter()) {
                typedLettersSinceSel++
                lastLetterTime = SystemClock.uptimeMillis()
            } else {
                typedLettersSinceSel = 0
            }
            return false
        }
        typedLettersSinceSel = 0
        when (action.sym.sym) {
            FcitxKeyMapping.FcitxKey_space -> {
                val ic = service.currentInputConnection ?: return false
                val now = SystemClock.uptimeMillis()
                val allowsCorrection = editorAllowsCorrection()
                if (prefs.englishDoubleSpacePeriod.getValue() && now - lastSpaceTime < 600 && allowsCorrection) {
                    val before = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
                    if (before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                        ic.beginBatchEdit()
                        ic.deleteSurroundingText(1, 0)
                        ic.commitText(". ", 1)
                        ic.endBatchEdit()
                        lastSpaceTime = 0L
                        lastCorrection = null
                        return true
                    }
                }
                lastSpaceTime = now
                lastCorrection = null
                val correct = prefs.englishAutoCorrect.getValue() && allowsCorrection
                val learn = org.fcitx.fcitx5.android.ifboard.WordLearner.allowedFor(service.currentInputEditorInfo)
                if (correct || learn) {
                    // let the engine commit the word first, then check it
                    handler.postDelayed({ checkLastWord(correct, learn) }, 80)
                }
                return false
            }
            FcitxKeyMapping.FcitxKey_BackSpace -> {
                val corr = lastCorrection ?: return false
                lastCorrection = null
                val ic = service.currentInputConnection ?: return false
                val (orig, fixed) = corr
                val before = ic.getTextBeforeCursor(fixed.length + 1, 0)?.toString()
                if (before == "$fixed ") {
                    // 撤回了自动纠错：这个词是用户有意打的，直接记成熟词，下次不再改它
                    if (org.fcitx.fcitx5.android.ifboard.WordLearner.allowedFor(service.currentInputEditorInfo)) {
                        org.fcitx.fcitx5.android.ifboard.WordLearner.learn(orig)
                        org.fcitx.fcitx5.android.ifboard.WordLearner.learn(orig)
                    }
                    ic.beginBatchEdit()
                    ic.deleteSurroundingText(fixed.length + 1, 0)
                    ic.commitText(orig, 1)
                    ic.endBatchEdit()
                    return true
                }
                return false
            }
            else -> {
                lastCorrection = null
                return false
            }
        }
    }

    private val listener = object : SpellCheckerSession.SpellCheckerSessionListener {
        override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) {}

        override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
            spellSilent = false
            handler.removeCallbacks(spellTimeout)
            val word = pendingWord ?: return
            val tap = pendingTap
            pendingWord = null
            pendingTap = null
            val info = results?.firstOrNull()?.takeIf { it.suggestionsCount > 0 }
                ?.getSuggestionsInfoAt(0) ?: return
            val attrs = info.suggestionsAttributes
            val typo = attrs and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO != 0
            val recommended = attrs and SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS != 0
            if (!typo) return
            val suggested = info.takeIf { recommended && it.suggestionsCount > 0 }?.getSuggestionAt(0)
            correctByTap(word, tap, pendingStrict, suggested)
        }
    }

    /** 先按手指落点在词典里找，拿不准再用拼写检查推荐的 [suggested] */
    private fun correctByTap(word: String, tap: EnglishTapCorrector.Typed?, strict: Boolean, suggested: String?) {
        FcitxApplication.getInstance().coroutineScope.launch(Dispatchers.Default) {
            val dict = GlideTyping.dictFor(GlideTyping.Mode.English)
            var fixed = (if (tap != null && dict != null) {
                runCatching { EnglishTapCorrector.pick(tap, dict, strict) }.getOrNull()
            } else null) ?: suggested ?: return@launch
            if (fixed.equals(word, ignoreCase = true) || fixed.contains(' ')) return@launch
            if (word[0].isUpperCase()) fixed = fixed.replaceFirstChar { it.titlecase(Locale.US) }
            handler.post { applyCorrection(word, fixed) }
        }
    }

    private fun applyCorrection(word: String, fixed: String) {
        if (!enabled) return
        val ic = service.currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(word.length + 1, 0)?.toString()
        if (before != "$word ") return
        ic.beginBatchEdit()
        ic.deleteSurroundingText(word.length + 1, 0)
        ic.commitText("$fixed ", 1)
        ic.endBatchEdit()
        lastCorrection = word to fixed
    }

    private fun checkLastWord(correct: Boolean, learn: Boolean) {
        if (!enabled) return
        val ic = service.currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(40, 0)?.toString() ?: return
        val word = wordBeforeSpace.find(before)?.groupValues?.get(1) ?: return
        // 自学习：先看是不是用户常打的词（是就不纠错），再把这次也记上
        val known = org.fcitx.fcitx5.android.ifboard.WordLearner.isKnown(word)
        if (learn) {
            val head = before.dropLast(word.length + 1).trimEnd(' ')
            val sentenceStart = head.isEmpty() || head.last() in ".!?\n。！？"
            org.fcitx.fcitx5.android.ifboard.DictLearnManager.onEnglishSpaceWord(service, word, sentenceStart)
        }
        val typed = EnglishTapCorrector.take(word)
        if (!correct || known) return
        val lead = before.dropLast(word.length + 1)
        val tap = typed?.takeIf {
            prefs.smartTarget.getValue() != SmartTargetLevel.Off && EnglishTapCorrector.eligible(word, lead)
        }
        if (tap != null) GlideTyping.prepare(service, GlideTyping.Mode.English)
        val s = session ?: runCatching {
            val tsm = service.getSystemService(Context.TEXT_SERVICES_MANAGER_SERVICE) as TextServicesManager
            tsm.newSpellCheckerSession(null, Locale.US, listener, false)
        }.onFailure { Timber.w(it, "spell checker unavailable") }.getOrNull()?.also { session = it }
        if (s == null) {
            // 手机没有拼写检查：只靠落点，门槛放严；词典里有的词 pick 会自己放过
            if (tap != null) correctByTap(word, tap, strict = true, suggested = null)
            return
        }
        pendingWord = word
        pendingTap = tap
        pendingStrict = EnglishTapCorrector.strictAfter(lead)
        handler.removeCallbacks(spellTimeout)
        handler.postDelayed(spellTimeout, if (spellSilent) SPELL_WAIT_SILENT_MS else SPELL_WAIT_MS)
        s.getSentenceSuggestions(arrayOf(TextInfo(word)), 3)
    }

    fun closeSession() {
        handler.removeCallbacksAndMessages(null)
        session?.close()
        session = null
    }

    companion object {
        private const val SPELL_WAIT_MS = 400L
        private const val SPELL_WAIT_SILENT_MS = 60L
        private const val CAP_FLAGS =
            InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_CAP_WORDS or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }
}
