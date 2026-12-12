/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: shared base OkHttpClient so modules reuse one ConnectionPool and Dispatcher.
 */
package org.fcitx.fcitx5.android.ifboard

import okhttp3.OkHttpClient

/**
 * 进程内共享的基础 [OkHttpClient]。
 * 各网络模块通过 `IfboardHttp.shared.newBuilder()...build()` 派生各自超时配置，
 * 复用同一个连接池与调度线程池，减少常驻线程与内存占用。
 */
internal object IfboardHttp {
    val shared: OkHttpClient by lazy { OkHttpClient.Builder().build() }
}
