/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data

import android.media.AudioManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.audioManager
import org.fcitx.fcitx5.android.utils.getSystemSettings
import org.fcitx.fcitx5.android.utils.vibrator

object InputFeedbacks {

    enum class InputFeedbackMode(override val stringRes: Int) : ManagedPreferenceEnum {
        FollowingSystem(R.string.following_system_settings),
        Enabled(R.string.enabled),
        Disabled(R.string.disabled);
    }

    /** 振动的手感。除了「系统默认」和「自定义」，都用手机线性马达自带的短促触感，不是一直嗡嗡转的那种 */
    enum class HapticStyle(override val stringRes: Int) : ManagedPreferenceEnum {
        System(R.string.system_default),
        Soft(R.string.ifb_haptic_soft),
        Crisp(R.string.ifb_haptic_crisp),
        Solid(R.string.ifb_haptic_solid),
        Custom(R.string.ifb_haptic_custom);
    }

    private var systemSoundEffects = false
    private var systemHapticFeedback = false

    fun syncSystemPrefs() {
        systemSoundEffects = getSystemSettings<Int>(Settings.System.SOUND_EFFECTS_ENABLED) == 1
        // it says "Replaced by using android.os.VibrationAttributes.USAGE_TOUCH"
        // but gives no clue about how to use it, and this one still works
        @Suppress("DEPRECATION")
        systemHapticFeedback = getSystemSettings<Int>(Settings.System.HAPTIC_FEEDBACK_ENABLED) == 1
    }

    private val keyboardPrefs = AppPrefs.getInstance().keyboard

    private val soundOnKeyPress by keyboardPrefs.soundOnKeyPress
    private val soundOnKeyPressVolume by keyboardPrefs.soundOnKeyPressVolume
    private val hapticOnKeyPress by keyboardPrefs.hapticOnKeyPress
    private val hapticOnKeyUp by keyboardPrefs.hapticOnKeyUp
    private val hapticStyle by keyboardPrefs.hapticStyle
    private val hapticStrength by keyboardPrefs.hapticStrength
    private val buttonPressVibrationMilliseconds by keyboardPrefs.buttonPressVibrationMilliseconds
    private val buttonLongPressVibrationMilliseconds by keyboardPrefs.buttonLongPressVibrationMilliseconds
    private val buttonPressVibrationAmplitude by keyboardPrefs.buttonPressVibrationAmplitude
    private val buttonLongPressVibrationAmplitude by keyboardPrefs.buttonLongPressVibrationAmplitude

    private val vibrator = appContext.vibrator

    private val hasAmplitudeControl =
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) && vibrator.hasAmplitudeControl()

    private class Touch(val primitive: Int, val scale: Float, val ms: Long, val amplitude: Int, val predefined: Int)

    /** [style] 在 [strength]%（1~100）时怎么振。长按重一点，松手轻一点 */
    private fun touchOf(style: HapticStyle, strength: Int, longPress: Boolean, keyUp: Boolean): Touch {
        val k = strength.coerceIn(1, 100) / 100f * (if (longPress) 1.35f else if (keyUp) 0.6f else 1f)
        // 常量值见 VibrationEffect：CLICK=1、TICK=7、LOW_TICK=8；预置效果 CLICK=0、TICK=2、HEAVY_CLICK=5
        return when (style) {
            HapticStyle.Soft -> Touch(8, k * 0.9f, 8, (k * 90).toInt(), 2)
            HapticStyle.Solid -> Touch(1, k, 18, (k * 220).toInt(), 5)
            else -> Touch(7, k, 10, (k * 170).toInt(), 0)
        }
    }

    private fun effectOf(t: Touch): VibrationEffect? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && vibrator.areAllPrimitivesSupported(t.primitive) ->
            VibrationEffect.startComposition().addPrimitive(t.primitive, t.scale.coerceIn(0.01f, 1f)).compose()
        hasAmplitudeControl && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
            VibrationEffect.createOneShot(t.ms, t.amplitude.coerceIn(1, 255))
        // 调不了力度的手机只能挑一个预置的
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> VibrationEffect.createPredefined(t.predefined)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
            VibrationEffect.createOneShot((t.ms * t.scale).toLong().coerceAtLeast(1), VibrationEffect.DEFAULT_AMPLITUDE)
        else -> null
    }

    // 一次按键用到的只有几种，拼好留着，打字时不再新建
    private val effects = HashMap<Int, VibrationEffect?>()

    private fun playStyle(style: HapticStyle, strength: Int, longPress: Boolean, keyUp: Boolean) {
        val key = style.ordinal * 1000 + strength * 4 + (if (longPress) 2 else 0) + (if (keyUp) 1 else 0)
        val effect = effects.getOrPut(key) {
            if (effects.size > 32) effects.clear()
            effectOf(touchOf(style, strength, longPress, keyUp))
        }
        when {
            effect == null -> @Suppress("DEPRECATION") vibrator.vibrate(touchOf(style, strength, longPress, keyUp).ms)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> vibrator.vibrate(
                effect,
                // 手机里关了触摸振动、但在这里选了「开启」：按触摸类算会被系统拦下，改按媒体类
                VibrationAttributes.createForUsage(
                    if (systemHapticFeedback) VibrationAttributes.USAGE_TOUCH else VibrationAttributes.USAGE_MEDIA
                )
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> vibrator.vibrate(effect)
        }
    }

    /** 设置里拖动、切换时试一下 */
    fun preview(view: View) {
        syncSystemPrefs()
        hapticFeedback(view)
    }

    fun hapticFeedback(view: View, longPress: Boolean = false, keyUp: Boolean = false) {
        when (hapticOnKeyPress) {
            InputFeedbackMode.Enabled -> {}
            InputFeedbackMode.Disabled -> return
            InputFeedbackMode.FollowingSystem -> if (!systemHapticFeedback) return
        }
        if (keyUp && !hapticOnKeyUp) return
        val style = hapticStyle
        if (style != HapticStyle.System && style != HapticStyle.Custom) {
            playStyle(style, hapticStrength, longPress, keyUp)
            return
        }
        val duration: Long
        val amplitude: Int
        val hfc: Int
        if (longPress) {
            duration = buttonLongPressVibrationMilliseconds.toLong()
            amplitude = buttonLongPressVibrationAmplitude
            hfc = HapticFeedbackConstants.LONG_PRESS
        } else {
            duration = buttonPressVibrationMilliseconds.toLong()
            amplitude = buttonPressVibrationAmplitude
            hfc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && keyUp) {
                HapticFeedbackConstants.KEYBOARD_RELEASE
            } else {
                HapticFeedbackConstants.KEYBOARD_TAP
            }
        }

        // there is `VibrationEffect.DEFAULT_AMPLITUDE` but no default duration;
        // also `VibrationEffect.createOneShot()` only accepts positive duration.
        // so changing amplitude without changing duration makes no sense
        if (style == HapticStyle.Custom && duration != 0L) {
            // on Android 13, if system haptic feedback was disabled, `vibrator.vibrate()` won't work
            // but `view.performHapticFeedback()` with `FLAG_IGNORE_GLOBAL_SETTING` still works
            if (hasAmplitudeControl && amplitude != 0) {
                vibrator.vibrate(VibrationEffect.createOneShot(duration, amplitude))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ve = VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE)
                vibrator.vibrate(ve)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(duration)
            }
        } else {
            var flags = HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
            if (hapticOnKeyPress == InputFeedbackMode.Enabled) {
                // it says "Starting TIRAMISU only privileged apps can ignore user settings for touch feedback"
                // but we still seem to be able to use `FLAG_IGNORE_GLOBAL_SETTING`
                @Suppress("DEPRECATION")
                flags = flags or HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
            }
            view.performHapticFeedback(hfc, flags)
        }
    }

    enum class SoundEffect {
        Standard, SpaceBar, Delete, Return
    }

    private val audioManager = appContext.audioManager

    fun soundEffect(effect: SoundEffect) {
        when (soundOnKeyPress) {
            InputFeedbackMode.Enabled -> {}
            InputFeedbackMode.Disabled -> return
            InputFeedbackMode.FollowingSystem -> if (!systemSoundEffects) return
        }
        val fx = when (effect) {
            SoundEffect.Standard -> AudioManager.FX_KEYPRESS_STANDARD
            SoundEffect.SpaceBar -> AudioManager.FX_KEYPRESS_SPACEBAR
            SoundEffect.Delete -> AudioManager.FX_KEYPRESS_DELETE
            SoundEffect.Return -> AudioManager.FX_KEYPRESS_RETURN
        }
        val volume = soundOnKeyPressVolume
        if (volume == 0) {
            audioManager.playSoundEffect(fx, -1f)
        } else {
            audioManager.playSoundEffect(fx, volume / 100f)
        }
    }

}