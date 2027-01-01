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
                    title = "本地输入与词库",
                    summary = "拼音转换、语法模型、滑行解码和个人词库在本机运行。常规输入不上传按键或输入记录。"
                )
                addPreference(
                    title = "剪贴板与密码框保护",
                    summary = "剪贴板历史保存在本机，可按设置同步。敏感内容按设置遮盖，密码框不记录普通输入上下文。隐私模式暂停词语学习、剪贴板记录和同步，可在无痕页面自动启用。"
                )
            }
            addCategory("仅按需发起的网络请求") {
                addPreference(
                    title = "词库、设置和剪贴板同步",
                    summary = "启用同步后，按所选方式通过局域网、云中转、WebDAV 或 OneDrive 传输数据。剪贴板和文件在发送前加密。"
                )
                addPreference(
                    title = "键盘内置翻译与语音输入",
                    summary = "离线翻译和离线语音识别在本机处理。在线翻译会发送待译文本。系统识别、豆包语音及 AI 校正按所选方式向相应服务提供音频或文本。Ifboard 不留存录音。"
                )
                addPreference(
                    title = "相机",
                    summary = "扫码配对时申请相机权限。图像仅在本机识别，不保存、不上传。"
                )
                addPreference(
                    title = "版本检查与模型下载",
                    summary = "检查版本和下载词库、模型或语言包时会访问 GitHub、镜像站或相应服务商。下载后按资源类型校验文件。"
                )
            }
            addCategory("开源与许可") {
                addPreference(
                    title = "源代码公开",
                    summary = "安卓源码公开于 GitHub（Wlaina/Ifboard），基于 fcitx5-android，采用 LGPL-2.1 许可。雾凇拼音采用 GPL-3.0 许可。"
                )
            }
        }
    }
}
