/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.keyboard

import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.JapaneseDict
import org.fcitx.fcitx5.android.ifboard.WordLearner
import org.fcitx.fcitx5.android.input.broadcast.PreeditEmptyStateComponent
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fcitx.fcitx5.android.input.cursor.DeleteAllPolicy
import org.fcitx.fcitx5.android.input.dependency.context
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputView
import org.fcitx.fcitx5.android.input.dialog.AddMoreInputMethodsPrompt
import org.fcitx.fcitx5.android.input.dialog.InputMethodPickerDialog
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener.BackspaceSwipeState.Reset
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener.BackspaceSwipeState.Selection
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener.BackspaceSwipeState.Stopped
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.CommitAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.DeleteSelectionAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.FcitxKeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.LangSwitchAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.MoveSelectionAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.PickerSwitchAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.QuickPhraseAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.ShowInputMethodPickerAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.SpaceLongPressAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.SymAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.UnicodeAction
import org.fcitx.fcitx5.android.input.picker.PickerWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.switchToNextIME
import org.mechdancer.dependency.Dependent
import org.mechdancer.dependency.UniqueComponent
import org.mechdancer.dependency.manager.ManagedHandler
import org.mechdancer.dependency.manager.managedHandler
import org.mechdancer.dependency.manager.must

class CommonKeyActionListener :
    UniqueComponent<CommonKeyActionListener>(), Dependent, ManagedHandler by managedHandler() {

    enum class BackspaceSwipeState {
        Stopped, Selection, Reset
    }

    private val context by manager.context()
    private val fcitx by manager.fcitx()
    private val service by manager.inputMethodService()
    private val preeditState: PreeditEmptyStateComponent by manager.must()
    private val horizontalCandidate: HorizontalCandidateComponent by manager.must()
    private val windowManager: InputWindowManager by manager.must()
    private val inputView by manager.inputView()

    private var lastPickerType by AppPrefs.getInstance().internal.lastPickerType

    private val kbdPrefs = AppPrefs.getInstance().keyboard

    private val spaceKeyLongPressBehavior by kbdPrefs.spaceKeyLongPressBehavior
    private val langSwitchKeyBehavior by kbdPrefs.langSwitchKeyBehavior

    private var backspaceSwipeState = Stopped

    // there should be a new fcitx API for this
    private suspend fun FcitxAPI.commitAndReset() {
        service.clearDeferredCursorOnFcitxThread()
        if (inputMethodEntryCached.languageCode.startsWith("zh")) {
            // Chinese: select 1st candidate, except prediction candidates
            if (clientPreeditCached.isNotEmpty() || inputPanelCached.preedit.isNotEmpty()) {
                // preedit not empty, maybe there are candidates to select ...
                select(0)
            }
        } else {
            // Other languages: commit preedit as-is
            service.finishComposing()
        }
        reset()
    }

    /** 正在打的字母加上这个数字 / 符号能接成个人词条（wang + 0）：字母原样上屏并清空组字，返回 true */
    private suspend fun FcitxAPI.commitRawForCompletion(text: String): Boolean {
        if (text.length != 1 || text[0] !in "0123456789@._-+" || inputMethodEntryCached.uniqueName != "rime") return false
        if (!WordLearner.allowedFor(service.currentInputEditorInfo)) return false
        val raw = inputPanelCached.preedit.toString().ifEmpty { clientPreeditCached.toString() }.filter { it != ' ' }
        if (raw.isEmpty() || !raw.all { it in 'a'..'z' || it in 'A'..'Z' }) return false
        if (WordLearner.complete(raw + text).isEmpty()) return false
        service.clearDeferredCursorOnFcitxThread()
        reset()
        service.lifecycleScope.launch { service.commitText(raw) }
        return true
    }

    /** 在键盘内展开「切换输入法」面板（不再弹系统对话框） */
    private fun showInputMethodPicker() {
        windowManager.attachWindow(org.fcitx.fcitx5.android.input.dialog.InputMethodSwitchWindow())
    }

    private fun onMain(block: () -> Unit) = ContextCompat.getMainExecutor(service).execute(block)

    private fun runSwipeCommand(command: KeySwipeCommand) {
        fun menu(id: Int) {
            service.currentInputConnection?.performContextMenuAction(id)
        }
        val act = { action: KeyAction -> listener.onKeyAction(action, KeyActionListener.Source.Keyboard) }
        when (command) {
            KeySwipeCommand.SelectAll -> menu(android.R.id.selectAll)
            KeySwipeCommand.Copy -> menu(android.R.id.copy)
            KeySwipeCommand.Cut -> menu(android.R.id.cut)
            KeySwipeCommand.Paste -> menu(android.R.id.paste)
            KeySwipeCommand.Undo -> act(KeyAction.UndoAction)
            KeySwipeCommand.Redo -> act(KeyAction.RedoAction)
            KeySwipeCommand.LineStart -> service.sendDownUpKeyEvents(KeyEvent.KEYCODE_MOVE_HOME)
            KeySwipeCommand.LineEnd -> service.sendDownUpKeyEvents(KeyEvent.KEYCODE_MOVE_END)
            KeySwipeCommand.DeleteAll -> act(KeyAction.DeleteAllAction)
            KeySwipeCommand.Clipboard -> act(KeyAction.ClipboardAction)
            KeySwipeCommand.Emoji -> act(PickerSwitchAction(PickerWindow.Key.Emoji))
            KeySwipeCommand.TextEditing -> onMain {
                windowManager.attachWindow(org.fcitx.fcitx5.android.input.editing.TextEditingWindow())
            }
            KeySwipeCommand.Handwriting -> onMain {
                windowManager.attachWindow(org.fcitx.fcitx5.android.input.handwriting.HandwritingWindow())
            }
            KeySwipeCommand.Voice -> onMain { inputView.startVoiceInput() }
            KeySwipeCommand.Translate -> onMain { inputView.translatePanel.toggle() }
            KeySwipeCommand.OneHanded -> onMain { org.fcitx.fcitx5.android.input.status.QuickActionComponent.OneHanded.toggle(context) }
            KeySwipeCommand.Floating -> act(KeyAction.FloatingKeyboardToggleAction)
            KeySwipeCommand.SwitchInputMethod -> onMain { showInputMethodPicker() }
            KeySwipeCommand.HideKeyboard -> service.requestHideSelf(0)
            KeySwipeCommand.None, KeySwipeCommand.Letter -> {}
            KeySwipeCommand.Settings -> act(KeyAction.SettingsAction)
        }
    }

    val listener: KeyActionListener by lazy {
        KeyActionListener { action, _ ->
            when (action) {
                is FcitxKeyAction -> {
                    if (service.handleInlinePreeditKey(action.act, action.states, action.code)) {
                        return@KeyActionListener
                    }
                    service.postFcitxJob {
                        // 字母键下滑出的数字也是按键事件，直接交给引擎会被当成选字
                        if (commitRawForCompletion(action.act)) {
                            service.lifecycleScope.launch { service.commitText(action.act) }
                            return@postFcitxJob
                        }
                        sendKey(action.act, action.states.states, action.code)
                        // 日语引擎在松开按键时才给出联想候选
                        if (inputMethodEntryCached.uniqueName == JapaneseDict.IME) {
                            sendKey(action.act, action.states.states, action.code, up = true)
                        }
                    }
                }
                is SymAction -> when {
                    action.sym.sym == FcitxKeyMapping.FcitxKey_space &&
                        horizontalCandidate.commitPrimaryCorrection() -> Unit
                    service.handleInlinePreeditSym(action.sym, action.states) -> Unit
                    else -> {
                        when (action.sym.sym) {
                            FcitxKeyMapping.FcitxKey_BackSpace -> TypoCorrector.popLast()
                            // 空格上屏 Rime 首选：结合首选词校验真实编码以学习触摸习惯
                            FcitxKeyMapping.FcitxKey_space -> horizontalCandidate.learnLiteralOnSpace()
                        }
                        service.postFcitxJob {
                            sendKey(action.sym, action.states)
                        }
                    }
                }
                is CommitAction -> service.postFcitxJob {
                    if (!commitRawForCompletion(action.text)) commitAndReset()
                    service.lifecycleScope.launch {
                        // 符号页点出来的单个符号算打字，表情和整段的不算
                        if (action.text.length == 1) service.commitTyped(action.text) else service.commitText(action.text)
                    }
                }
                is QuickPhraseAction -> service.postFcitxJob {
                    commitAndReset()
                    triggerQuickPhrase()
                }
                is UnicodeAction -> service.postFcitxJob {
                    commitAndReset()
                    triggerUnicode()
                }
                is LangSwitchAction -> {
                    when (langSwitchKeyBehavior) {
                        LangSwitchBehavior.Enumerate -> onMain {
                            (windowManager.getEssentialWindow(KeyboardWindow) as KeyboardWindow)
                                .enumerateInputMethod(showAddPrompt = true)
                        }
                        LangSwitchBehavior.LastUsed -> onMain {
                            (windowManager.getEssentialWindow(KeyboardWindow) as KeyboardWindow).switchToLastUsedIme()
                        }
                        LangSwitchBehavior.ToggleActivate -> {
                            service.postFcitxJob {
                                toggleIme()
                            }
                        }
                        LangSwitchBehavior.NextInputMethodApp -> {
                            service.switchToNextIME()
                        }
                    }
                }
                is ShowInputMethodPickerAction -> showInputMethodPicker()
                is MoveSelectionAction -> {
                    when (backspaceSwipeState) {
                        Stopped -> {
                            backspaceSwipeState = if (
                                preeditState.isEmpty &&
                                horizontalCandidate.adapter.total <= 0 // total is -1 on initialization
                            ) {
                                service.applySelectionOffset(action.start, action.end)
                                Selection
                            } else {
                                Reset
                            }
                        }
                        Selection -> {
                            service.applySelectionOffset(action.start, action.end)
                        }
                        Reset -> {}
                    }
                }
                is KeyAction.DeleteAllAction -> {
                    backspaceSwipeState = Stopped
                    TypoCorrector.clear()
                    when (DeleteAllPolicy.decide(preeditState.isEmpty, service.hasActiveComposing())) {
                        DeleteAllPolicy.Action.ClearPreeditOnly -> {
                            service.clearComposing()
                            service.postFcitxJob {
                                service.clearDeferredCursorOnFcitxThread()
                                reset()
                            }
                        }
                        DeleteAllPolicy.Action.ClearAllText -> {
                            service.postFcitxJob {
                                service.clearDeferredCursorOnFcitxThread()
                                reset()
                            }
                            service.deleteAllText()
                        }
                    }
                }
                is DeleteSelectionAction -> {
                    when (backspaceSwipeState) {
                        Stopped -> {}
                        Selection -> service.deleteSelection()
                        Reset -> if (action.totalCnt < 0) { // swipe left
                            TypoCorrector.clear()
                            service.clearPanelPreeditDeferred()
                            service.postFcitxJob {
                                service.clearDeferredCursorOnFcitxThread()
                                reset()
                            }
                        }
                    }
                    backspaceSwipeState = Stopped
                }
                is KeyAction.ClipboardAction -> ContextCompat.getMainExecutor(service).execute {
                    if (!org.fcitx.fcitx5.android.ifboard.Features.clipboardAvailable) return@execute
                    windowManager.attachWindow(org.fcitx.fcitx5.android.input.clipboard.ClipboardWindow())
                }
                is KeyAction.SettingsAction -> org.fcitx.fcitx5.android.utils.AppUtil.launchMain(context)
                is PickerSwitchAction -> {
                    // update lastSymbolType only when specified explicitly
                    val key = action.key?.also { k -> lastPickerType = k.name }
                        ?: runCatching { PickerWindow.Key.valueOf(lastPickerType) }.getOrNull()
                        ?: PickerWindow.Key.Emoji
                    ContextCompat.getMainExecutor(service).execute {
                        windowManager.attachWindow(key)
                    }
                }
                is SpaceLongPressAction -> {
                    when (spaceKeyLongPressBehavior) {
                        // 触控板由键盘自己处理（BaseKeyboard）
                        SpaceLongPressBehavior.None, SpaceLongPressBehavior.MoveCursor -> {}
                        SpaceLongPressBehavior.Voice -> onMain { inputView.startVoiceInput() }
                        SpaceLongPressBehavior.Enumerate -> onMain {
                            (windowManager.getEssentialWindow(KeyboardWindow) as KeyboardWindow)
                                .enumerateInputMethod(showAddPrompt = false)
                        }
                        SpaceLongPressBehavior.ToggleActivate -> service.postFcitxJob {
                            toggleIme()
                        }
                        SpaceLongPressBehavior.ShowPicker -> showInputMethodPicker()
                    }
                }
                is KeyAction.FloatingKeyboardToggleAction -> ContextCompat.getMainExecutor(service).execute {
                    kbdPrefs.setFloating(!kbdPrefs.floatingNow)
                    windowManager.attachWindow(KeyboardWindow)
                }
                is KeyAction.NewlineAction -> service.postFcitxJob {
                    commitAndReset()
                    service.lifecycleScope.launch { service.commitNewline() }
                }
                is KeyAction.KeySwipeCommandAction -> runSwipeCommand(action.command)
                is KeyAction.UndoAction -> service.sendCombinationKeyEvents(KeyEvent.KEYCODE_Z, ctrl = true)
                is KeyAction.RedoAction -> service.sendCombinationKeyEvents(KeyEvent.KEYCODE_Z, ctrl = true, shift = true)
                else -> {}
            }
        }
    }
}
