/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.prefs

import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.InputFeedbacks.HapticStyle
import org.fcitx.fcitx5.android.data.InputFeedbacks.InputFeedbackMode
import org.fcitx.fcitx5.android.input.candidates.expanded.ExpandedCandidateStyle
import org.fcitx.fcitx5.android.input.candidates.floating.FloatingCandidatesMode
import org.fcitx.fcitx5.android.input.candidates.floating.FloatingCandidatesOrientation
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode
import org.fcitx.fcitx5.android.input.keyboard.KeyboardHeightPercentBase
import org.fcitx.fcitx5.android.input.bar.ToolbarEndButton
import org.fcitx.fcitx5.android.input.keyboard.LangSwitchBehavior
import org.fcitx.fcitx5.android.input.keyboard.LettersCase
import org.fcitx.fcitx5.android.input.keyboard.SpaceLongPressBehavior
import org.fcitx.fcitx5.android.ui.common.AppAccent
import org.fcitx.fcitx5.android.input.keyboard.DeviceType
import org.fcitx.fcitx5.android.input.keyboard.GlideSensitivity
import org.fcitx.fcitx5.android.input.keyboard.SmartTargetLevel
import org.fcitx.fcitx5.android.input.keyboard.SwipeDistance
import org.fcitx.fcitx5.android.input.keyboard.SwipeSymbolDirection
import org.fcitx.fcitx5.android.input.keyboard.TwoFingerSensitivity
import org.fcitx.fcitx5.android.input.picker.PickerWindow
import org.fcitx.fcitx5.android.input.popup.EmojiModifier
import org.fcitx.fcitx5.android.utils.DeviceUtil
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.vibrator

class AppPrefs(private val sharedPreferences: SharedPreferences) {

    inner class Internal : ManagedPreferenceInternal(sharedPreferences) {
        val firstRun = bool("first_run", true)
        val lastSymbolLayout = string("last_symbol_layout", PickerWindow.Key.Symbol.name)
        val lastPickerType = string("last_picker_type", PickerWindow.Key.Emoji.name)
        /** 上次用的数字键盘：符号页（GbSymbol1）或九宫格数字（Number） */
        val lastNumberLayout = string("ifb_last_number_layout", "GbSymbol1")
        /** 最后在用的键盘。引擎只在正常退出时存盘，被升级、省电管理杀掉后会退回更早的那个 */
        val lastInputMethod = string("ifb_last_input_method", "")
        val verboseLog = bool("verbose_log", false)
        val pid = int("pid", 0)
        val editorInfoInspector = bool("editor_info_inspector", false)
        val needNotifications = bool("need_notifications", true)
        val floatingX = int("floating_x", -1)
        val floatingY = int("floating_y", -1)
        val floatingXLandscape = int("floating_x_landscape", -1)
        val floatingYLandscape = int("floating_y_landscape", -1)
        val layoutMetricsVersion = int("layout_metrics_version", 0)
        /** 单手模式：off / left / right（键盘靠哪一侧） */
        val oneHandedMode = string("one_handed_mode", "off")
        /** 上次单手模式用的那一侧，再次开启时回到这一侧 */
        val oneHandedLastSide = string("one_handed_last_side", "right")
        /** 现在用的和上一次用的输入法，格式见 RecentInputMethods */
        val recentInputMethods = string("ifb_recent_input_methods", "")
        /** 主色选「自己调」时的颜色，见 AppAccent */
        val accentColor = int("ifb_app_accent_color", 0xffcc785c.toInt())
        /** 字母键下滑的自定义动作，格式见 KeySwipeActions */
        val keySwipeActions = string("key_swipe_actions", "")
        /** 下滑动作的总开关，默认关；关掉时保留已经设好的动作 */
        val keySwipeEnabled = bool("key_swipe_enabled", false)
        /** 指定动作打开时，没指定的键滑动什么都不做 */
        val keySwipeRestSilent = bool("key_swipe_rest_silent", false)

        /** 长按字母时每个键自己填的符号，格式见 LetterLongPress；空的就和滑出来的一样 */
        val longPressCustom = string("ifb_long_press_custom", "")

        /** 底排按键的顺序和宽度，格式见 BottomRow；空的就按几个旧开关来排 */
        val bottomRow = string("ifb_bottom_row", "")
        val bottomRowT9 = string("ifb_bottom_row_t9", "")

        /** 数字键盘、九键左边那一条放哪些符号，用空格隔开；空的用自带的，见 StripSymbols */
        val numberStrip = string("ifb_number_strip", "")
        val t9Strip = string("ifb_t9_strip", "")

        /** 打中文时用英文标点，见 PunctSwitch */
        val punctEnglish = bool("punct_english", false)
        /** 刚在设置里改过，等键盘出来时告诉引擎 */
        val punctPending = bool("punct_pending", false)

        /** 开着「横屏自动悬浮」时，横屏里手动停靠了 */
        val landscapeDocked = bool("ifb_landscape_docked", false)
    }

    inner class Advanced : ManagedPreferenceCategory(R.string.advanced, sharedPreferences) {
        val ignoreSystemCursor = switch(R.string.ignore_sys_cursor, "ignore_system_cursor", false)
        val hideKeyConfig = switch(R.string.hide_key_config, "hide_key_config", true)
        val disableAnimation = switch(R.string.disable_animation, "disable_animation", false)
        /** 设置界面的主色；键盘用不用看 ThemePrefs.accentOnKeyboard */
        val appAccent = enumList(R.string.ifb_accent_title, "ifb_app_accent", AppAccent.Coral)
        val vivoKeypressWorkaround = switch(
            R.string.vivo_keypress_workaround,
            "vivo_keypress_workaround",
            // there's some feedback that this workaround is no longer necessary on Origin OS 4, which based on Android 14
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE && DeviceUtil.isVivoOriginOS
        )
        val ignoreSystemWindowInsets = switch(
            R.string.ignore_system_window_insets, "ignore_system_window_insets", false
        )
        val keyboardHeightPercentBase = enumList(
            R.string.keyboard_height_percent_base,
            "keyboard_height_percent_base",
            KeyboardHeightPercentBase.Gboard
        )
    }

    inner class Keyboard : ManagedPreferenceCategory(R.string.virtual_keyboard, sharedPreferences) {
        val hapticOnKeyPress =
            enumList(
                R.string.button_haptic_feedback,
                "haptic_on_keypress",
                InputFeedbackMode.FollowingSystem
            )
        val hapticOnKeyUp = switch(
            R.string.button_up_haptic_feedback,
            "haptic_on_keyup",
            false
        ) { hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled }
        val hapticOnRepeat = switch(R.string.haptic_on_repeat, "haptic_on_repeat", false) {
            hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled
        }
        val hapticStyle = enumList(
            R.string.ifb_haptic_style,
            "ifb_haptic_style",
            // 以前自己调过时长的，接着用那套
            if (sharedPreferences.getInt("button_vibration_press_milliseconds", 0) != 0 ||
                sharedPreferences.getInt("button_vibration_long_press_milliseconds", 0) != 0
            ) HapticStyle.Custom else HapticStyle.System
        ) { hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled }
        val hapticStrength = int(
            R.string.ifb_haptic_strength, "ifb_haptic_strength", 50, 5, 100, "%", 5
        ) {
            hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled &&
                hapticStyle.getValue() != HapticStyle.System && hapticStyle.getValue() != HapticStyle.Custom
        }

        val buttonPressVibrationMilliseconds: ManagedPreference.PInt
        val buttonLongPressVibrationMilliseconds: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.button_vibration_milliseconds,
                R.string.button_press,
                "button_vibration_press_milliseconds",
                0,
                R.string.button_long_press,
                "button_vibration_long_press_milliseconds",
                0,
                0,
                100,
                "ms",
                defaultLabel = R.string.system_default
            ) { hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled && hapticStyle.getValue() == HapticStyle.Custom }
            buttonPressVibrationMilliseconds = primary
            buttonLongPressVibrationMilliseconds = secondary
        }

        val buttonPressVibrationAmplitude: ManagedPreference.PInt
        val buttonLongPressVibrationAmplitude: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.button_vibration_amplitude,
                R.string.button_press,
                "button_vibration_press_amplitude",
                0,
                R.string.button_long_press,
                "button_vibration_long_press_amplitude",
                0,
                0,
                255,
                defaultLabel = R.string.system_default
            ) {
                (hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled) && hapticStyle.getValue() == HapticStyle.Custom
                        // hide this if using default duration
                        && (buttonPressVibrationMilliseconds.getValue() != 0 || buttonLongPressVibrationMilliseconds.getValue() != 0)
                        && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && appContext.vibrator.hasAmplitudeControl())
            }
            buttonPressVibrationAmplitude = primary
            buttonLongPressVibrationAmplitude = secondary
        }

        val soundOnKeyPress = enumList(
            R.string.button_sound,
            "sound_on_keypress",
            InputFeedbackMode.FollowingSystem
        )
        val soundOnKeyPressVolume = int(
            R.string.button_sound_volume,
            "button_sound_volume",
            0,
            0,
            100,
            "%",
            defaultLabel = R.string.system_default
        ) {
            soundOnKeyPress.getValue() != InputFeedbackMode.Disabled
        }
        val focusChangeResetKeyboard =
            switch(R.string.reset_keyboard_on_focus_change, "reset_keyboard_on_focus_change", true)
        val expandToolbarByDefault =
            switch(R.string.expand_toolbar_by_default, "expand_toolbar_by_default", true)

        /** 剪贴板、文本编辑、表情等面板顶上的返回键放在右边（右手拇指更好按） */
        val panelBackButtonRight =
            switch(R.string.ifb_panel_back_right, "ifb_panel_back_right", false)
        val inlineSuggestions = switch(R.string.inline_suggestions, "inline_suggestions", true)

        /** 按 ?123 时打开上次用的数字键盘（符号页或九宫格数字），和 Gboard 一样 */
        val rememberNumberPad =
            switch(R.string.ifb_remember_number_pad, "ifb_remember_number_pad", true)

        /** 关：占满菜单栏，可以划走；开：先只显示一个图标，点了才展开 */
        val inlineSuggestionsCompact =
            switch(R.string.ifb_inline_suggestions_compact, "ifb_inline_suggestions_compact", false) {
                inlineSuggestions.getValue()
            }

        /** 收成图标后临时顶替哪个按钮 */
        val inlineSuggestionsPlace = enumList(
            R.string.ifb_inline_suggestions_place,
            "ifb_inline_suggestions_place",
            org.fcitx.fcitx5.android.input.bar.AutofillPlace.NextToVoice
        ) { inlineSuggestions.getValue() }
        /** 输入密码时那排数字放在哪；在 PasswordRowPreference 里用图选。以前是一个开关 */
        val passwordRow = enumList(
            R.string.ifb_password_row, "ifb_password_row",
            org.fcitx.fcitx5.android.input.bar.PasswordRow.initial(sharedPreferences.getBoolean("toolbar_num_row_on_password", true))
        )
        val popupOnKeyPress = switch(R.string.popup_on_key_press, "popup_on_key_press", true)
        val capsSeparator = switch(R.string.ifb_caps_separator, "ifb_caps_separator", true)
        val capsTempEnglish = switch(R.string.ifb_caps_temp_english, "ifb_caps_temp_english", false)
        /** 14 键与 18 键在左侧显示拼音筛选列（空闲时显示常用标点），默认关闭以保持现有布局不变 */
        val multiLetterPinyinStrip = switch(R.string.ifb_multi_letter_pinyin_strip, "ifb_multi_letter_pinyin_strip", false)

        /** 键帽上的字母要不要写成大写。以前是一个开关，开着的就是「总是」 */
        val lettersCase = enumList(
            R.string.ifb_letters_case, "ifb_letters_case",
            if (sharedPreferences.getBoolean("keep_keyboard_letters_uppercase", false)) LettersCase.Always
            else LettersCase.Off
        )
        val floatingKeyboard = switch(
            R.string.floating_keyboard,
            "floating_keyboard",
            false,
            summary = R.string.floating_keyboard_summary
        )

        /** 悬浮时能透出多少后面的内容：100 是不透明 */
        val floatingOpacity: ManagedPreference.PInt
        val floatingOpacityLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.ifb_floating_opacity,
                R.string.portrait, "ifb_floating_opacity", 100,
                R.string.landscape, "ifb_floating_opacity_landscape", 100,
                40, 100, "%", 5
            )
            floatingOpacity = primary
            floatingOpacityLandscape = secondary
        }

        /** 手机横过来就变成悬浮键盘，不挡游戏和视频 */
        val landscapeFloating = switch(R.string.ifb_landscape_floating, "ifb_landscape_floating", false)

        /** 开着：上次横屏是悬浮还是停靠，这次还那样。关着：每次横过来都先悬浮 */
        val landscapeFloatingRemember =
            switch(R.string.ifb_landscape_floating_remember, "ifb_landscape_floating_remember", false) { landscapeFloating.getValue() }

        private val landscapeNow
            get() = org.fcitx.fcitx5.android.utils.appContext.resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE

        /** 现在是不是悬浮着：自己打开的，或者横过来自动变的 */
        val floatingNow: Boolean
            get() = if (landscapeFloating.getValue() && landscapeNow) !internal.landscapeDocked.getValue()
            else floatingKeyboard.getValue()

        /** 开着「横屏自动悬浮」时，横屏和竖屏各记各的 */
        fun setFloating(on: Boolean) {
            if (landscapeFloating.getValue() && landscapeNow) internal.landscapeDocked.setValue(!on)
            else floatingKeyboard.setValue(on)
        }

        /** 菜单栏最右边放麦克风还是「收起键盘」。以前是「显示语音按钮」开关，关掉就是收起键盘 */
        val toolbarEndButton = enumList(
            R.string.ifb_toolbar_end_button, "ifb_toolbar_end_button",
            if (sharedPreferences.getBoolean("show_voice_input_button", true)) ToolbarEndButton.Voice
            else ToolbarEndButton.HideKeyboard
        )
        // 收起麦克风以后，长按空格和磁贴照样能说话，所以不跟着变灰
        val preferredVoiceInput = voiceInputPreference(
            R.string.preferred_voice_input, "preferred_voice_input", ""
        )

        /** 长按空格说话：默认松手就停，打开后松手接着听，要自己点停止 */
        val voiceHoldKeep = switch(R.string.ifb_voice_hold_keep, "ifb_voice_hold_keep", false) {
            spaceKeyLongPressBehavior.getValue() == SpaceLongPressBehavior.Voice
        }

        val expandKeypressArea =
            switch(R.string.expand_keypress_area, "expand_keypress_area", false)
        val englishLayout = enumList(
            R.string.english_layout,
            "english_layout",
            org.fcitx.fcitx5.android.input.keyboard.EnglishLayout.Qwerty
        )
        val swipeSymbolDirection = enumList(
            R.string.swipe_symbol_behavior,
            "swipe_symbol_behavior",
            SwipeSymbolDirection.Down
        )
        val longPressDelay = int(
            R.string.keyboard_long_press_delay,
            "keyboard_long_press_delay",
            300,
            100,
            700,
            "ms",
            10
        )
        /** 长按字母弹不弹小窗；关掉后按多久都只打这个字母 */
        val longPressPopup = switch(R.string.ifb_long_press_popup, "ifb_long_press_popup", true)
        /** 小窗里放哪几块 */
        val longPressCase = switch(R.string.ifb_long_press_case, "ifb_long_press_case", true) { longPressPopup.getValue() }
        val longPressDigits = switch(R.string.ifb_long_press_digits, "ifb_long_press_digits", true) { longPressPopup.getValue() }
        val longPressSymbols = switch(R.string.ifb_long_press_symbols, "ifb_long_press_symbols", true) { longPressPopup.getValue() }
        val longPressTones = switch(R.string.ifb_long_press_tones, "ifb_long_press_tones", true) { longPressPopup.getValue() }
        val spaceKeyLongPressBehavior = enumList(
            R.string.space_long_press_behavior,
            "space_long_press_behavior",
            SpaceLongPressBehavior.MoveCursor
        )
        val spaceSwipeMoveCursor =
            switch(R.string.space_swipe_move_cursor, "space_swipe_move_cursor", true)
        /** 正在打字时左右滑选候选词 */
        val candidateSlide = enumList(
            R.string.ifb_candidate_slide, "ifb_candidate_slide",
            org.fcitx.fcitx5.android.input.keyboard.CandidateSlideArea.Space
        )
        val candidateBarScroll = switch(R.string.ifb_candidate_bar_scroll, "ifb_candidate_bar_scroll", true)
        /** 候选栏上往下滑 */
        val candidatePull = enumList(
            R.string.ifb_candidate_pull, "ifb_candidate_pull",
            org.fcitx.fcitx5.android.input.candidates.horizontal.CandidatePullAction.Expand
        )
        // Gboard style glide typing on the letter keyboard
        val swipeDistance = enumList(R.string.ifb_swipe_distance, "key_swipe_distance", SwipeDistance.Standard)
        val smartTarget = enumList(R.string.ifb_smart_target, "ifb_smart_target", SmartTargetLevel.Standard)
        val glideTyping = switch(R.string.glide_typing, "glide_typing", DeviceType.glideDefault())
        /** 平板停靠着的时候键太宽，滑行默认关；缩成悬浮键盘就和手机一样大，照样能滑 */
        val glideFloating = switch(R.string.ifb_glide_floating, "ifb_glide_floating", true) { !glideTyping.getValue() }

        /** 有没有哪种情况下能滑行 */
        val glideEver get() = glideTyping.getValue() || glideFloating.getValue() && DeviceType.isTablet

        /** 现在这样能不能滑行 */
        val glideNow get() = glideTyping.getValue() || floatingNow && glideEver
        val glideSensitivity = enumList(R.string.ifb_glide_sensitivity, "glide_sensitivity", GlideSensitivity.Standard) {
            glideEver
        }
        // 平板特色：手机上不出现
        val tabletCursorPad = switch(R.string.ifb_tablet_cursor_pad, "ifb_tablet_cursor_pad", true)
        val tabletSplit = switch(R.string.ifb_tablet_split, "ifb_tablet_split", false)
        val tabletSplitGesture = switch(R.string.ifb_tablet_split_gesture, "ifb_tablet_split_gesture", true)
        val tabletSplitGap = int(R.string.ifb_tablet_split_gap, "ifb_tablet_split_gap", 24, 12, 70, "%", 2)
        // 手机横屏（平板用上面的分体设置）
        val splitTwins = switch(R.string.ifb_split_twins, "ifb_split_twins", true)
        val landscapeSplit = switch(R.string.ifb_landscape_split, "ifb_landscape_split", false)
        val landscapeSplitGesture = switch(R.string.ifb_landscape_split_gesture, "ifb_landscape_split_gesture", true)
        val landscapeGap = int(R.string.ifb_tablet_split_gap, "ifb_landscape_gap", 34, 16, 64, "%", 2)

        // 字母旁边的数字区：手机横屏和平板共用
        val sidePad = enumList(
            R.string.ifb_side_pad, "ifb_side_pad", org.fcitx.fcitx5.android.input.keyboard.SidePadPosition.Off
        )
        val sidePadWidth = int(R.string.ifb_side_pad_width, "ifb_side_pad_width", 26, 18, 36, "%", 1) {
            sidePad.getValue() != org.fcitx.fcitx5.android.input.keyboard.SidePadPosition.Off
        }
        val sidePadOrder = enumList(
            R.string.ifb_side_pad_order, "ifb_side_pad_order", org.fcitx.fcitx5.android.input.keyboard.SidePadOrder.Phone
        ) {
            sidePad.getValue() != org.fcitx.fcitx5.android.input.keyboard.SidePadPosition.Off
        }
        // 手写
        val handwritingPause = int(R.string.ifb_handwriting_pause, "ifb_handwriting_pause", 700, 300, 2000, "ms", 100)
        val handwritingPen = int(R.string.ifb_handwriting_pen, "ifb_handwriting_pen", 100, 50, 200, "%", 10)
        val handwritingSpace = switch(R.string.ifb_handwriting_space, "ifb_handwriting_space", true)
        val handwritingStay = switch(R.string.ifb_handwriting_stay, "ifb_handwriting_stay", true)
        // 有手写笔的人才用得上，默认关
        val handwritingStylus = switch(R.string.ifb_handwriting_stylus, "ifb_handwriting_stylus", false)
        val handwritingScribble = switch(R.string.ifb_handwriting_scribble, "ifb_handwriting_scribble", true) {
            handwritingStylus.getValue()
        }
        val handwritingPenBar = switch(R.string.ifb_handwriting_pen_bar, "ifb_handwriting_pen_bar", true) {
            handwritingStylus.getValue()
        }
        val twoFingerSensitivity = enumList(
            R.string.ifb_two_finger_sensitivity, "ifb_two_finger_sensitivity", TwoFingerSensitivity.Standard
        )
        val glideTypingTrail = switch(R.string.glide_typing_trail, "glide_typing_trail", true) {
            glideEver
        }
        val glideDeleteWord = switch(R.string.ifb_glide_delete_word, "ifb_glide_delete_word", true) {
            glideEver
        }
        init {
            // 邻键纠错学到的触摸习惯：查看与重置（不是普通的偏好值，数据在 TypoCorrector 里）
            ManagedPreferenceUi.TouchModel(R.string.touch_model_title, "ifb_touch_model").registerUi()
        }
        // Gboard style English typing (English keyboard only)
        val englishAutoCorrect =
            switch(R.string.gb_auto_correct, "gb_auto_correct", true)
        val englishAutoCapitalize =
            switch(R.string.gb_auto_capitalize, "gb_auto_capitalize", false)
        val englishDoubleSpacePeriod =
            switch(R.string.gb_double_space_period, "gb_double_space_period", false)
        val autoSpaceAfterPeriod =
            switch(R.string.auto_space_after_period, "auto_space_after_period", false)
        // 西班牙语输入辅助（仅对西班牙语键盘生效，默认全部关闭；仅在已下载西语词典的语言详情中展示）
        val spanishCommitFirstCandidate =
            ManagedPreference.PBool(sharedPreferences, "ifb_es_commit_first_candidate", false).apply { register() }
        val spanishAutoCorrect =
            ManagedPreference.PBool(sharedPreferences, "ifb_es_auto_correct", false).apply { register() }
        val spanishBackspaceUndo =
            ManagedPreference.PBool(sharedPreferences, "ifb_es_backspace_undo", false).apply { register() }
        val autoPairSymbols =
            switch(R.string.ifb_auto_pair, "ifb_auto_pair", false)

        /** 打中文时「?123」页的标点出中文的；没存过的见 [decideSymbolPageChinese] */
        val symbolPageChinese = switch(R.string.ifb_symbol_page_chinese, "ifb_symbol_page_chinese", false)

        /** 新装的默认出中文标点；更新上来的、恢复了旧备份的保持原样 */
        fun decideSymbolPageChinese(usedBefore: Boolean) {
            if (!sharedPreferences.contains(symbolPageChinese.key)) symbolPageChinese.setValue(!usedBefore)
        }

        /** 「?123」页空格左边的「符」，去分类符号面板 */
        val symbolPagePicker = switch(R.string.ifb_symbol_page_picker, "ifb_symbol_page_picker", false)

        /** 打出 @ 后提示常用的邮箱后缀 */
        val emailSuffix = switch(R.string.ifb_email_suffix, "ifb_email_suffix", false)
        val showLangSwitchKey =
            switch(R.string.show_lang_switch_key, "show_lang_switch_key", true)
        /** 地球键放到右边，挨着回车 */
        val langKeyRight = switch(R.string.ifb_lang_key_right, "ifb_lang_key_right", false) { showLangSwitchKey.getValue() }

        /** 地球图标换成「中/英」两个字，看得出现在打的是哪种 */
        val langKeyWords = switch(R.string.ifb_lang_key_words, "ifb_lang_key_words", false) { showLangSwitchKey.getValue() }

        /** 「?123」拆成「符」和「123」：一个去符号页，一个去九宫格数字 */
        val splitSymbolKey = switch(R.string.ifb_split_symbol_key, "ifb_split_symbol_key", false)
        val numberKeyFirst = switch(R.string.ifb_number_key_first, "ifb_number_key_first", false) {
            splitSymbolKey.getValue()
        }
        val splitKeyShape = enumList(
            R.string.ifb_split_key_shape, "ifb_split_key_shape",
            org.fcitx.fcitx5.android.input.keyboard.BottomRow.Shape.LikeReturn
        ) { splitSymbolKey.getValue() }

        val returnLongPress = enumList(
            R.string.ifb_return_long_press, "ifb_return_long_press",
            org.fcitx.fcitx5.android.input.keyboard.ReturnLongPress.Newline
        )
        val langSwitchKeyBehavior = enumList(
            R.string.lang_switch_key_behavior,
            "lang_switch_key_behavior",
            LangSwitchBehavior.Enumerate
        ) { showLangSwitchKey.getValue() }

        val keyboardHeightPercent: ManagedPreference.PInt
        val keyboardHeightPercentLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.keyboard_height,
                R.string.portrait,
                "keyboard_height_percent",
                27,
                R.string.landscape,
                "keyboard_height_percent_landscape",
                49,
                10,
                90,
                "%"
            )
            keyboardHeightPercent = primary
            keyboardHeightPercentLandscape = secondary
        }

        val keyboardSidePadding: ManagedPreference.PInt
        val keyboardSidePaddingLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.keyboard_side_padding,
                R.string.portrait,
                "keyboard_side_padding",
                2,
                R.string.landscape,
                "keyboard_side_padding_landscape",
                0,
                0,
                300,
                "dp"
            )
            keyboardSidePadding = primary
            keyboardSidePaddingLandscape = secondary
        }

        val keyboardBottomPadding: ManagedPreference.PInt
        val keyboardBottomPaddingLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.keyboard_bottom_padding,
                R.string.portrait,
                "keyboard_bottom_padding",
                5,
                R.string.landscape,
                "keyboard_bottom_padding_landscape",
                0,
                0,
                100,
                "dp"
            )
            keyboardBottomPadding = primary
            keyboardBottomPaddingLandscape = secondary
        }

        /** 不给系统的手势区留空（见 KeyboardLayoutMetrics.systemBottomPx） */
        val flushBottom = switch(R.string.ifb_flush_bottom, "ifb_flush_bottom", false)

        val candidateFontSize =
            int(R.string.candidates_font_size, "ifb_candidate_font_size", 20, 12, 28, "sp")

        val candidateWeight = enumList(
            R.string.ifb_candidate_weight, "ifb_candidate_weight",
            org.fcitx.fcitx5.android.input.candidates.CandidateWeight.Normal
        )

        /** 候选词后面显示拼音（九键等方案会把拼音写在词后面）；默认关，关着时只藏拼音，其他提示照常显示 */
        val candidateShowPinyin =
            switch(R.string.ifb_candidate_show_pinyin, "ifb_candidate_show_pinyin", false)

        /** 已学习候选词旁的视觉标记：关闭（默认） / 点 / 笔 */
        val candidateLearnedMark = enumList(
            R.string.ifb_learned_mark,
            "ifb_candidate_learned_mark",
            org.fcitx.fcitx5.android.input.candidates.CandidateLearnedMark.Off
        )

        /** 正在打的拼音写在应用的输入框里，不在键盘上边另开一条 */
        val preeditInline = switch(R.string.ifb_preedit_inline, "ifb_preedit_inline", false)

        val horizontalCandidateStyle = enumList(
            R.string.horizontal_candidate_style,
            "horizontal_candidate_style",
            HorizontalCandidateMode.AutoFillWidth
        )
        val expandedCandidateStyle = enumList(
            R.string.expanded_candidate_style,
            "expanded_candidate_style",
            ExpandedCandidateStyle.Grid
        )

        val expandedCandidateGridSpanCount: ManagedPreference.PInt
        val expandedCandidateGridSpanCountLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.expanded_candidate_grid_span_count,
                R.string.portrait,
                "expanded_candidate_grid_span_count_portrait",
                6,
                R.string.landscape,
                "expanded_candidate_grid_span_count_landscape",
                8,
                4,
                12,
            )
            expandedCandidateGridSpanCount = primary
            expandedCandidateGridSpanCountLandscape = secondary
        }

    }

    inner class Candidates :
        ManagedPreferenceCategory(R.string.candidates_window, sharedPreferences) {
        val mode = enumList(
            R.string.show_candidates_window,
            "show_candidates_window",
            FloatingCandidatesMode.InputDevice
        )

        val orientation = enumList(
            R.string.candidates_orientation,
            "candidates_window_orientation",
            FloatingCandidatesOrientation.Automatic
        )

        val windowMinWidth = int(
            R.string.candidates_window_min_width,
            "candidates_window_min_width",
            0,
            0,
            640,
            "dp",
            10
        )

        val windowPadding =
            int(R.string.candidates_window_padding, "candidates_window_padding", 4, 0, 32, "dp")

        val fontSize =
            int(R.string.candidates_font_size, "candidates_window_font_size", 20, 4, 64, "sp")

        val windowRadius =
            int(R.string.candidates_window_radius, "candidates_window_radius", 0, 0, 48, "dp")

        val itemPaddingVertical: ManagedPreference.PInt
        val itemPaddingHorizontal: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.candidates_padding,
                R.string.vertical,
                "candidates_item_padding_vertical",
                2,
                R.string.horizontal,
                "candidates_item_padding_horizontal",
                4,
                0,
                64,
                "dp"
            )
            itemPaddingVertical = primary
            itemPaddingHorizontal = secondary
        }
    }

    inner class Clipboard : ManagedPreferenceCategory(R.string.clipboard, sharedPreferences) {
        val clipboardListening = switch(R.string.clipboard_listening, "clipboard_enable", true)
        val clipboardHistoryLimit = int(
            R.string.clipboard_limit,
            "clipboard_limit",
            20,
        ) { clipboardListening.getValue() }
        val clipboardKeep = enumList(
            R.string.ifb_clipboard_keep, "clipboard_keep", org.fcitx.fcitx5.android.data.clipboard.ClipboardKeep.Day1
        ) { clipboardListening.getValue() }
        val clipboardSuggestion = switch(
            R.string.clipboard_suggestion, "clipboard_suggestion", true
        ) { clipboardListening.getValue() }
        val clipboardItemTimeout = int(
            R.string.clipboard_suggestion_timeout,
            "clipboard_item_timeout",
            30,
            -1,
            Int.MAX_VALUE,
            "s"
        ) { clipboardListening.getValue() && clipboardSuggestion.getValue() }
        val clipboardPasteOnce = switch(
            R.string.ifb_clipboard_paste_once, "clipboard_paste_once", false
        ) { clipboardListening.getValue() && clipboardSuggestion.getValue() }
        val clipboardReturnAfterPaste = switch(
            R.string.clipboard_return_after_paste, "clipboard_return_after_paste", false
        ) { clipboardListening.getValue() }
        val clipboardMaskSensitive = switch(
            R.string.clipboard_mask_sensitive, "clipboard_mask_sensitive", true
        ) { clipboardListening.getValue() }
    }

    inner class Symbols : ManagedPreferenceCategory(R.string.emoji_and_symbols, sharedPreferences) {
        val hideUnsupportedEmojis = switch(
            R.string.hide_unsupported_emojis,
            "hide_unsupported_emojis",
            true
        )

        val defaultEmojiSkinTone = enumList(
            R.string.default_emoji_skin_tone,
            "default_emoji_skin_tone",
            EmojiModifier.SkinTone.Default,
        )
    }

    private val providers = mutableListOf<ManagedPreferenceProvider>()

    fun <T : ManagedPreferenceProvider> registerProvider(
        providerF: (SharedPreferences) -> T
    ): T {
        val provider = providerF(sharedPreferences)
        providers.add(provider)
        return provider
    }

    private fun <T : ManagedPreferenceProvider> T.register() = this.apply {
        registerProvider { this }
    }

    val internal = Internal().register()
    val keyboard = Keyboard().register()
    val candidates = Candidates().register()
    val clipboard = Clipboard().register()
    val symbols = Symbols().register()
    val advanced = Advanced().register()

    @Keep
    private val onSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null) {
                providers.forEach { it.invalidateAllCaches() }
                return@OnSharedPreferenceChangeListener
            }
            providers.forEach {
                it.fireChange(key)
            }
        }

    @RequiresApi(Build.VERSION_CODES.N)
    fun syncToDeviceEncryptedStorage() {
        val ctx = appContext.createDeviceProtectedStorageContext()
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        sp.edit {
            listOf(
                internal.verboseLog,
                internal.editorInfoInspector,
                internal.floatingX,
                internal.floatingY,
                internal.floatingXLandscape,
                internal.floatingYLandscape,
                advanced.ignoreSystemCursor,
                advanced.disableAnimation,
                advanced.vivoKeypressWorkaround
            ).forEach {
                it.putValueTo(this@edit)
            }
            listOf(
                keyboard,
                candidates,
                clipboard
            ).forEach { category ->
                category.managedPreferences.forEach {
                    it.value.putValueTo(this@edit)
                }
            }
        }
    }

    companion object {
        private var instance: AppPrefs? = null

        /**
         * MUST call before use
         */
        fun init(sharedPreferences: SharedPreferences) {
            if (instance != null)
                return
            instance = AppPrefs(sharedPreferences)
            sharedPreferences.registerOnSharedPreferenceChangeListener(getInstance().onSharedPreferenceChangeListener)
        }

        fun getInstance() = instance!!
    }
}