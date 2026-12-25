/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 官方注音方案是给电脑键盘做的，这里替它写一份适合手机的补丁，简体、繁体和字形也从这里定。
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import timber.log.Timber
import java.io.File

/** 用户自己写过 bopomofo.custom.yaml 的一概不动 */
object ZhuyinScript {
    /** 繁体字用哪种字形。[index] 是方案里那个四选一开关的第几项，简化字是第 1 项 */
    enum class Form(val option: String, val index: Int, val label: String) {
        Common("zh_hant", 0, "通用"), HongKong("zh_hant_hk", 2, "香港"), Taiwan("zh_hant_tw", 3, "台湾")
    }

    private const val PREF_FORM = "ifb_zhuyin_form"
    private const val SIMPLIFIED = 1

    fun form(ctx: Context): Form = PreferenceManager.getDefaultSharedPreferences(ctx).getString(PREF_FORM, null)
        .let { saved -> Form.entries.find { it.option == saved } ?: Form.Common }

    fun saveForm(ctx: Context, form: Form) =
        PreferenceManager.getDefaultSharedPreferences(ctx).edit { putString(PREF_FORM, form.option) }

    private fun patchOf(rimeDir: File) = File(rimeDir, "bopomofo.custom.yaml")

    /**
     * 选了字先留着、整句按回车才上屏，是电脑上的习惯；手机上点了候选就该上屏。
     * 打简体时官方方案会在每个词后面再写一遍繁体，也去掉
     */
    private fun write(rimeDir: File, reset: Int?): Boolean = runCatching {
        SettingsSync.writeAtomically(
            patchOf(rimeDir), ("${SettingsSync.ANDROID_DEFAULT_MARKER}\npatch:\n" +
                "  \"engine/processors/@last\": express_editor\n" +
                "  \"editor/bindings/Return\": commit_composition\n" +
                NO_TIPS + (reset?.let { "$RESET$it\n" } ?: "")).toByteArray(), 0L
        )
    }.onFailure { Timber.w(it, "patch bopomofo failed") }.isSuccess

    private const val NO_TIPS = "  \"zh_hans/tips\": none\n"

    /** 每次打开键盘从第几项开始。回到繁体时也要写明：只删掉这行的话，引擎还留着刚才的简体 */
    private const val RESET = "  \"switches/@2/reset\": "

    /** 我们写的那份补丁；没有或者是用户自己写的为 null */
    private fun ours(rimeDir: File) =
        patchOf(rimeDir).takeIf { it.isFile }?.readText()?.takeIf { SettingsSync.ANDROID_DEFAULT_MARKER in it }

    private fun resetIn(patch: String) = patch.lineSequence().firstOrNull { it.startsWith(RESET) }
        ?.removePrefix(RESET)?.trim()?.toIntOrNull()

    /** 装了注音就补上；1.7.1 以前写的那份少一行，也换成新的。@return 有没有写 */
    fun ensurePatch(rimeDir: File): Boolean {
        if (!File(rimeDir, "bopomofo.schema.yaml").isFile) return false
        if (!patchOf(rimeDir).exists()) return write(rimeDir, null)
        val old = ours(rimeDir) ?: return false
        return NO_TIPS !in old && write(rimeDir, resetIn(old))
    }

    /** 打出简体还是繁体；null 表示用户自己写了配置，或者方案里没有这个开关，这里不管 */
    fun simplified(rimeDir: File): Boolean? = runCatching {
        val switches = File(rimeDir, "bopomofo.schema.yaml").readText()
            .substringAfter("\nswitches:").substringBefore("\nengine:").split(Regex("\n  - ")).drop(1)
        if ("zh_hans" !in switches.getOrElse(2) { "" }) return null
        if (!patchOf(rimeDir).exists()) return false
        ours(rimeDir)?.let { resetIn(it) == SIMPLIFIED }
    }.getOrNull()

    fun set(rimeDir: File, simplified: Boolean, form: Form): Boolean =
        simplified(rimeDir) != null && write(rimeDir, if (simplified) SIMPLIFIED else form.index)
}
