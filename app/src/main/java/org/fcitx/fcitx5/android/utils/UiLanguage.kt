/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Ifboard Contributors
 */
package org.fcitx.fcitx5.android.utils

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import timber.log.Timber
import java.util.Locale

/**
 * Ifboard 的界面只用简体中文：新加的页面大量文字直接写在代码里，跟着系统语言切换只会中英、繁简混排。
 *
 * - Android 13 起用系统的「应用语言」：整个进程（设置页、键盘、通知）都按简体显示，下次启动也记得。
 *   应用没有声明 localeConfig，系统设置里不会出现可改的语言列表。
 * - 更早的系统：AppCompat 页面由 [AppCompatDelegate] 负责，其余（键盘服务、普通 Activity、Application）
 *   在创建和配置变化时用 [legacyApply] 改写资源的语言。
 */
object UiLanguage {

    const val TAG = "zh-CN"
    val LOCALE: Locale = Locale.SIMPLIFIED_CHINESE

    /**
     * 在 Application.onCreate 和 onConfigurationChanged 调用：语言被改掉时改回来。
     * 13 起直接用 LocaleManager：AppCompat 的同名方法要先有一个 AppCompat 页面才找得到它，在 Application 里调用会静默失效。
     */
    fun ensure(context: Context) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val lm = context.getSystemService(LocaleManager::class.java) ?: return
                if (lm.applicationLocales.toLanguageTags() != TAG) lm.applicationLocales = LocaleList.forLanguageTags(TAG)
            } else if (AppCompatDelegate.getApplicationLocales().toLanguageTags() != TAG) {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(TAG))
            }
        }.onFailure { Timber.w(it, "ui language") }
    }

    internal fun isSimplified(l: Locale) =
        l.language == "zh" && l.script != "Hant" && (l.script == "Hans" || l.country !in setOf("TW", "HK", "MO"))

    /** 把这份资源的语言改成简体。13 起页面由系统处理，但键盘服务拿到的仍是系统语言，也要改；已经是简体就不动 */
    fun legacyApply(res: Resources) {
        runCatching {
            @Suppress("DEPRECATION")
            val current = res.configuration.locale
            if (current == LOCALE) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && isSimplified(current)) return
            val c = Configuration(res.configuration)
            c.setLocale(LOCALE)
            @Suppress("DEPRECATION")
            res.updateConfiguration(c, res.displayMetrics)
        }.onFailure { Timber.w(it, "ui language (legacy)") }
    }
}
