/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 内置隐私政策与数据说明页面
 */
package org.fcitx.fcitx5.android.ui.main

import android.os.Bundle
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference

class PrivacyFragment : PaddingPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addCategory("本地与离线优先") {
                addPreference(
                    title = "日常输入与词库完全离线运行",
                    summary = "Ifboard 的 Rime 拼音引擎、小鹤双拼、万象语法模型、滑行输入解码与个人用户词库全部保存在本机应用私有目录，不会向任何第三方服务器上传您的按键内容或打字记录。"
                )
                addPreference(
                    title = "剪贴板与密码框保护",
                    summary = "剪贴板记录仅存放在本地数据库；系统密码输入框（Password / OTP 等）中会依据配置自动隐藏敏感内容且不记录普通输入上下文。打开「隐私模式」后不记词、不记剪贴板，也不同步；在浏览器无痕页面里会自动打开。"
                )
            }
            addCategory("仅按需发起的网络请求") {
                addPreference(
                    title = "词库、设置和剪贴板同步",
                    summary = "只有您自己设置了同步才会联网，连的是您自己的 Cloudflare、WebDAV 服务器或 OneDrive。剪贴板和文件在发出前就已加密，别人看不到内容。"
                )
                addPreference(
                    title = "键盘内置翻译与语音输入",
                    summary = "只有打开翻译栏打字时，那句话才会发给您选的翻译服务；用离线语言包时文字不离开手机。语音输入用离线模型时声音不离开手机，否则交给系统的语音识别服务。本应用不留存录音。AI 接口默认不用，填了自己的接口才会连。"
                )
                addPreference(
                    title = "版本检查与模型下载",
                    summary = "向 GitHub 检查新版本、下载语法模型和语音模型，向 Mozilla 的服务器下载翻译语言包。下载后都会核对校验值，不带任何设备标识。"
                )
            }
            addCategory("开源透明与许可") {
                addPreference(
                    title = "源代码公开",
                    summary = "Ifboard 的全部源代码都公开在 GitHub（Wlaina/Ifboard），使用 LGPL-2.1 协议，任何人都能检查它做了什么。安卓版最初从开源的 fcitx5-android 分出，词库来自雾凇拼音（GPL-3.0）。"
                )
            }
        }
    }
}
