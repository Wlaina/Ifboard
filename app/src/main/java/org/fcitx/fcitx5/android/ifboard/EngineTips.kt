/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 把引擎的「维护程序 / 就绪」提示换成看得懂的话；几秒内就好的不打扰。
 */
package org.fcitx.fcitx5.android.ifboard

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.toast

object EngineTips {

    internal enum class Kind { Busy, Ready, Failed }

    private const val QUIET_MS = 3000L
    private const val START_MS = 2500L
    // 引擎只在开工后 60 秒内报告完成，更久的就不再等
    private const val FINISH_MS = 65_000L

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val started = MutableStateFlow(0)
    private val finished = MutableStateFlow(0)
    private var told = false
    private val tellBusy = Runnable {
        told = true
        appContext.toast("正在准备中文词库…")
    }

    internal fun kindOf(tip: String): Kind? = when {
        !tip.contains("Rime") -> null
        listOf("维护", "維護", "maintenance").any { it in tip } -> Kind.Busy
        listOf("就绪", "準備好", "is ready").any { it in tip } -> Kind.Ready
        listOf("错误", "錯誤", "encountered an error").any { it in tip } -> Kind.Failed
        else -> null
    }

    /** 引擎这次整理的结果；[Idle] 是没有开工（没有东西要重做），[Timeout] 是太久没回音 */
    enum class Result { Ready, Failed, Timeout, Idle }

    @Volatile
    private var lastFailed = false

    /** 执行 [block] 让引擎整理词库，并等它真正做完；引擎没有开工就很快返回 */
    suspend fun awaitMaintenance(block: suspend () -> Unit): Result {
        val s = started.value
        val f = finished.value
        block()
        withTimeoutOrNull(START_MS) { started.first { it > s } } ?: return Result.Idle
        withTimeoutOrNull(FINISH_MS) { finished.first { it > f } } ?: return Result.Timeout
        return if (lastFailed) Result.Failed else Result.Ready
    }

    /** 只在主线程调用。返回 false 表示不是这几种提示，照原样显示 */
    fun handle(tip: String): Boolean {
        val kind = kindOf(tip) ?: return false
        handler.removeCallbacks(tellBusy)
        if (kind == Kind.Busy) started.value++ else {
            lastFailed = kind == Kind.Failed
            finished.value++
        }
        when (kind) {
            Kind.Busy -> handler.postDelayed(tellBusy, QUIET_MS)
            Kind.Ready -> if (told) appContext.toast("词库已就绪")
            Kind.Failed -> appContext.toast("词库没有准备好。请重新打开 Ifboard，仍不行就在「关于与帮助」里反馈")
        }
        if (kind != Kind.Busy) told = false
        return true
    }
}
