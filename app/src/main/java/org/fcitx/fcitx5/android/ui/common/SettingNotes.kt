/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 仅为有额外影响或使用限制的设置补充说明。
 */
package org.fcitx.fcitx5.android.ui.common

import androidx.preference.Preference

object SettingNotes {
    val notes: Map<String, String> = mapOf(
        "haptic_on_repeat" to "连续删除或移动光标时逐步振动",
        "sound_on_keypress" to "跟随系统时，需开启系统触摸提示音",
        "inline_suggestions" to "左右滑动可收起建议",
        "ifb_remember_number_pad" to "符号键与数字键分开时无效",
        "ifb_inline_suggestions_compact" to "不影响左上角凸块",
        "ifb_inline_suggestions_place" to "长按保留原按钮功能",
        "ifb_caps_separator" to "例如将 xian 分为 xi an",
        "ifb_letters_case" to "仅改变键帽显示",
        "ifb_caps_temp_english" to "按空格或回车返回中文",
        "ifb_multi_letter_pinyin_strip" to "空闲时显示常用标点，输入时点击音节筛选候选",
        "ifb_toolbar_end_button" to "选择「无」可增加一个菜单栏位置",
        "ifb_floating_opacity" to "横屏和竖屏分别设置",
        "ifb_symbol_page_picker" to "打开分类符号面板",
        "ifb_split_key_shape" to "不影响九键布局",
        "ifb_return_long_press" to "回车键显示为「发送」时，长按可换行",
        "preferred_voice_input" to "其他语音输入法需先在系统设置中启用",
        "ifb_long_press_popup" to "滑动选取字符，松开输入",
        "ifb_candidate_slide" to "在空格键或键盘上滑动，松开选词",
        "ifb_smart_target" to "根据触点位置判断相邻按键",
        "glide_typing" to "支持全拼、小鹤双拼和英文",
        "gb_auto_correct" to "空格确认，退格撤销",
        "auto_space_after_period" to "不影响小数、网址、邮箱和密码",
        "ifb_es_commit_first_candidate" to "仅影响西班牙语，不影响密码、网址、邮箱和数字",
        "ifb_es_auto_correct" to "仅影响西班牙语，基于西班牙语词典修正拼写和变音符",
        "ifb_es_backspace_undo" to "自动选词或纠错后，按一次退格恢复原输入",
        "ifb_symbol_page_chinese" to "中文模式下生效，英文标点设置优先",
        "ifb_email_suffix" to "输入 @ 后显示后缀建议",
        "ifb_flush_bottom" to "不为系统手势区域预留空白",
        "ifb_preedit_inline" to "隐藏键盘上方的拼音栏",
        "clipboard_limit" to "不含固定内容",
        "clipboard_keep" to "固定内容不过期",
        "clipboard_paste_once" to "粘贴后同步删除已连接设备上的该条记录",
        "clipboard_mask_sensitive" to "以圆点遮盖密码、验证码等内容",
        "ignore_system_cursor" to "仅在光标位置异常时启用",
        "ignore_system_window_insets" to "仅在键盘位置异常时启用",
        "verbose_log" to "排查结束后请关闭",
        "key_radius" to "仅在按键形状为「自定义」时生效",
        "ifb_key_pill_shape" to "仅在按键形状为「自定义」时生效",
        "ifb_webdav_sync_now" to "合并各设备的词频和设置",
        "ifb_auto_check_update" to "选择稍后提醒后，3 天内不再提示此版本",
        "ActiveByDefault" to "切换输入框时默认使用中文",
        "ShareInputState" to "跨应用或标签页保留中英文状态",
        "PreeditInApplication" to "在输入框中显示未确认的编码",
        "AllowOverridingSystemXKBSettings" to "允许 Fcitx 管理实体键盘映射",
    )

    val byTitle: Map<String, String> = mapOf(
        "详细记录日志" to "排查结束后请关闭",
        "重启输入引擎" to "保留设置和个人词库",
        "删除并同步运行数据" to "重置运行缓存并恢复内置词典",
        "清空剪贴板历史" to "永久删除本机全部历史记录",
        "共享输入状态" to "跨输入框保留中英文状态",
        "快速短语" to "设置缩写及对应短语",
        "允许在密码框中使用输入法" to "为保护密码，建议关闭",
        "输入密码时显示预编辑文本" to "可能显示未确认的密码字符，建议关闭",
    )

    fun lookup(p: Preference): String? {
        p.key?.let { k -> notes[k]?.let { return it } }
        val title = p.title?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return byTitle[title]
    }
}
