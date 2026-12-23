/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 为所有设置项提供简明中文解释，贴于标题下方。
 */
package org.fcitx.fcitx5.android.ui.common

import androidx.preference.Preference

object SettingNotes {
    val notes: Map<String, String> = mapOf(
        // ---- 虚拟键盘 · 反馈
        "haptic_on_keypress" to "按下按键时轻轻振动",
        "haptic_on_keyup" to "松开手指时再振一下",
        "haptic_on_repeat" to "连续删除、移动光标时每一步都振",
        "button_vibration_press_milliseconds" to "越大越明显，一般用「系统默认」",
        "button_vibration_long_press_milliseconds" to "长按按键时的振动持续时间",
        "button_vibration_press_amplitude" to "振动力度（需要手机支持调节力度）",
        "button_vibration_long_press_amplitude" to "长按时的振动力度",
        "sound_on_keypress" to "按键时有声音",
        "button_sound_volume" to "按键音的音量",
        // ---- 虚拟键盘 · 行为
        "reset_keyboard_on_focus_change" to "换输入框时从符号、表情页回到字母键盘",
        "expand_toolbar_by_default" to "没打字时也显示翻译、剪贴板等按钮",
        "inline_suggestions" to "账号建议直接出现在键盘顶部，左右划可以收起",
        "ifb_remember_number_pad" to "上次用九宫格数字，下次按 ?123 就直接打开它",
        "ifb_panel_back_right" to "剪贴板、表情等面板的返回键换到右边，右手更好按",
        "ifb_inline_suggestions_compact" to "不占满菜单栏，只留一个图标，点开才显示",
        "ifb_inline_suggestions_place" to "图标临时占用这个按钮，长按仍是按钮原来的功能",
        "toolbar_num_row_on_password" to "输入密码时键盘顶部多一排数字",
        "popup_on_key_press" to "按下时在上方放大显示这个字符",
        "keep_keyboard_letters_uppercase" to "只改键帽样子，打出来的大小写不变",
        "show_voice_input_button" to "在菜单栏最右边显示麦克风",
        "preferred_voice_input" to "没装离线模型、系统也不支持时用它",
        "expand_keypress_area" to "每行两端的空白也算最边上的键",
        "swipe_symbol_behavior" to "在字母键上往这个方向滑一下，输入键帽上的符号或数字。选「上下都可以」时，上滑和下滑能各设一个动作",
        "keyboard_long_press_delay" to "按住多久算长按。太短容易误触",
        "space_long_press_behavior" to "选「移动光标」后，按住空格再滑动就能移动光标；选「语音输入」后，按住就开始听",
        "space_swipe_move_cursor" to "没在打字时，在空格上左右划动",
        "ifb_candidate_slide" to "打字时按住往右滑，候选词跟着往后选，松手上屏；滑回起点左边就不选。整个键盘：开着滑行输入时，字母上仍是滑行",
        "key_swipe_distance" to "容易误触选「长」，觉得费力选「短」",
        "ifb_smart_target" to "点在两个键中间时，按前面的字母猜是哪个键",
        "glide_sensitivity" to "老是误触选「低」，滑了没反应选「高」",
        "ifb_tablet_cursor_pad" to "两根手指在键盘上一起滑，光标跟着走",
        "ifb_tablet_split_gesture" to "双指左右拉开分成两半，捏拢合回去",
        "ifb_tablet_split" to "双手拿平板时用拇指打字。分开时不能滑行",
        "ifb_landscape_split" to "按键分到两边，拇指更好够。分开时不能滑行",
        "ifb_landscape_split_gesture" to "两根手指往两边拉就分开，往中间捏就合拢",
        "ifb_side_pad" to "数字和字母同时显示。放了数字区，字母就不再分开",
        "ifb_side_pad_width" to "数字区占整个键盘的比例",
        "ifb_side_pad_order" to "手机是 1 2 3 在上，电脑小键盘是 7 8 9 在上",
        "ifb_landscape_gap" to "左右两半之间空出的宽度",
        "ifb_tablet_split_gap" to "两半键盘之间空出的宽度，占整个键盘的比例",
        "ifb_two_finger_sensitivity" to "打字时老是误触就选「低」，滑了没反应就选「高」",
        "glide_typing" to "手指划过字母连成词，支持全拼、小鹤和英文",
        "glide_typing_trail" to "滑行时显示一条渐隐的线",
        "gb_auto_correct" to "按空格时改正拼错的词，紧接着按退格撤销",
        "gb_auto_capitalize" to "句首自动大写",
        "gb_double_space_period" to "连按两下空格输入句号",
        "auto_space_after_period" to "小数、网址、邮箱和密码框里不会加",
        "ifb_auto_pair" to "打「（」自动补上「）」，光标停在中间；再打右半边会跳过去，刚补上就退格会一起删",
        "show_lang_switch_key" to "空格左边的地球键。长按后上下滑可以直接选输入法",
        "lang_switch_key_behavior" to "点一下地球键时做什么",
        // ---- 虚拟键盘 · 尺寸
        "keyboard_height_percent" to "27% 和 Gboard 一样高",
        "keyboard_height_percent_landscape" to "横屏时键盘占屏幕高度的百分比",
        "keyboard_side_padding" to "键盘左右两侧的空白",
        "keyboard_side_padding_landscape" to "横屏时键盘左右两侧留出的空白",
        "keyboard_bottom_padding" to "键盘底部离屏幕下边缘多远",
        "keyboard_bottom_padding_landscape" to "横屏时键盘底部与屏幕下边缘的距离",
        "keyboard_height_percent_base" to "「固定高度」在任何手机上都一样高",
        // ---- 候选词
        "ifb_candidate_show_pinyin" to "九键等方案在候选词后面写上拼音",
        "horizontal_candidate_style" to "按词长排列，或平分宽度",
        "expanded_candidate_style" to "点开右侧箭头后怎么排",
        "expanded_candidate_grid_span_count_portrait" to "展开候选时每行放几个（竖屏）",
        "expanded_candidate_grid_span_count_landscape" to "展开候选时每行放几个（横屏）",
        "show_candidates_window" to "接了实体键盘时显示一个小窗",
        // ---- 剪贴板
        "clipboard_enable" to "记录复制过的文字，和最近的截图放在一起",
        "clipboard_limit" to "最多留多少条，固定的不算",
        "clipboard_keep" to "过期的自动清理，固定的除外",
        "clipboard_suggestion" to "刚复制的内容显示在菜单栏，点一下粘贴",
        "clipboard_item_timeout" to "粘贴提示显示多久",
        "clipboard_return_after_paste" to "从剪贴板粘贴后自动回到键盘",
        "clipboard_mask_sensitive" to "密码、验证码在列表里用圆点遮住",
        // ---- 表情
        "hide_unsupported_emojis" to "不显示这台手机画不出来的表情",
        "default_emoji_skin_tone" to "带肤色的表情默认使用哪种肤色",
        // ---- 高级 / 开发者
        "ignore_system_cursor" to "个别应用光标错乱时才打开",
        "hide_key_config" to "不显示快捷键相关的选项",
        "disable_animation" to "键盘和设置都不做过渡动画",
        "vivo_keypress_workaround" to "部分 vivo 手机按键没反应时打开",
        "ignore_system_window_insets" to "键盘位置不对时再试",
        "verbose_log" to "排查问题时再打开",
        "editor_info_inspector" to "显示当前输入框的类型，排查问题用",
        // ---- 主题
        "key_border" to "按键显示成独立的小块，关掉就没有底色",
        "key_border_stroke" to "按键边缘加一圈细线",
        "key_ripple_effect" to "按下时出现水波纹",
        "key_horizontal_margin" to "按键之间的左右间距（竖屏）",
        "key_horizontal_margin_landscape" to "横屏时按键之间的左右间距",
        "key_vertical_margin" to "按键之间的上下间距（竖屏）",
        "key_vertical_margin_landscape" to "横屏时按键之间的上下间距",
        "ifb_letter_key_shape" to "想自己调圆角就选「自定义」",
        "ifb_grid_key_shape" to "九键和九宫格数字键盘",
        "key_radius" to "形状选「自定义」时生效，0 是方角",
        "ifb_key_pill_shape" to "形状选「自定义」时生效",
        "text_editing_button_radius" to "「文本编辑」面板里按钮的圆角",
        "clipboard_entry_radius" to "剪贴板条目的圆角",
        "punctuation_position" to "字母键上的小符号放在哪。「只显示数字」时，其他符号照样能滑出来，只是不标在键上",
        "ifb_border_beam_mode" to "「一直亮着」会多用一点电，省电模式下自动变回只亮一会儿",
        "ifb_border_beam_color" to "「跟随应用取色」要开着「精确取色」；页面是黑白灰时用主色",
        "navbar_background" to "屏幕最底下那条要不要跟着键盘变色",
        "follow_system_dark_mode" to "手机切换深浅色时，键盘主题一起换",
        "light_mode_theme" to "浅色模式下使用的键盘主题",
        "dark_mode_theme" to "深色模式下使用的键盘主题",
        // ---- Ifboard 同步与更新
        "ifb_webdav_sync_now" to "上传本机的词频和设置，并合并别的设备的",
        "ifb_gram_status" to "约 400 MB，整句输入更准",
        "ifb_check_update" to "到 GitHub 检查 Ifboard 是否有新版本",
        "ifb_auto_check_update" to "打开设置时在后台检查一次",
        // ---- Fcitx 常见全局选项（若插件未自带说明则补充）
        "Hotkey" to "外接实体键盘时，用于中英文或状态切换的快捷键组合",
        "Behavior" to "候选翻页、默认输入状态、空格或回车行为等基础习惯",
        "Output" to "标点转换、数字后半角、全角半角切换等输出规则",
        "ActiveByDefault" to "切换到可输入框时默认启用中文输入状态（而不是英文直通）",
        "ResetStateWhenFocusIn" to "重新聚焦到其他输入框时如何重置中英文和临时状态",
        "ShareInputState" to "多个应用或标签页之间是否共享当前中英文状态",
        "PreeditInApplication" to "是否在输入框光标处直接嵌入显示拼音编码",
        "PreeditCursorPositionAtBeginning" to "嵌入式拼音时，把输入框光标放在拼音最前面",
        "ShowInputMethodInformation" to "切换输入法或方案时，在屏幕短暂提示当前方案名称",
        "CompactInputState" to "尽量合并并精简多输入框共用的内部输入状态",
        "DefaultPageSize" to "每一页一次展示多少个候选词（一般设为 5–7 个）",
        "ShowFirstInputMethodInHistory" to "按切换快捷键时优先回到上一次使用的输入法",
        "AllowOverridingSystemXKBSettings" to "由 Fcitx 接管外接实体键盘的键位映射规则"
    )

    val byTitle: Map<String, String> = mapOf(
        // ---- 设置首页（精简为清晰单行）
        "主题" to "配色方案、圆角间距与液态玻璃效果",
        "输入法" to "中文 Rime / 小鹤双拼与英文输入管理",
        "附加组件" to "Rime 引擎、剪贴板、云拼音与标点模块",
        "全局选项" to "快捷键、每页候选数与默认输入状态",
        "虚拟键盘" to "振动音效、滑行输入、长按与高度调节",
        "候选窗口" to "候选词排列与实体键盘悬浮窗样式",
        "剪贴板" to "复制历史记录、截图并排与隐私遮挡",
        "表情和符号" to "Emoji 兼容性过滤与默认肤色",
        "高级" to "数据导入导出、关闭动画与兼容开关",
        "插件" to "已安装的扩展词库与功能插件",
        "关于" to "版本信息、隐私说明与开源许可",
        "开发者" to "实时日志、引擎重启与缓存重置",
        // ---- 高级页面
        "浏览用户数据目录" to "用系统文件管理器打开 Rime 词典与配置目录",
        "导出用户数据" to "将词库、主题和配置打包导出为压缩包",
        "导入用户数据" to "从备份压缩包恢复设置与个人词库",
        // ---- 开发者页面
        "实时日志" to "查看运行日志，排查分词、滑行与同步问题",
        "详细记录日志" to "输出调试级详细日志（排查完毕建议关闭）",
        "编辑器信息 (EditorInfo) 检查器" to "显示当前输入框传递的输入类型与标志",
        "重启输入引擎" to "重新加载底层引擎（保留个人配置与词库）",
        "删除并同步运行数据" to "重置运行缓存并从安装包同步内置词典（危险操作）",
        "清空剪贴板数据库" to "永久删除已保存的全部剪贴板记录",
        "捕获堆内存转储" to "生成进程内存快照供性能分析",
        // ---- 关于页面
        "常见问题" to "权限开启、双拼滑行与 WebDAV 同步指引",
        "隐私政策" to "离线存储机制与按需网络权限说明",
        "源代码" to "访问 github.com/Wlaina/Ifboard",
        // ---- 插件页面
        "检测到插件更改，点此重新加载" to "检测到插件变更，点此刷新输入引擎",
        // ---- Ifboard
        "GitHub 仓库" to "查看源码、更新日志与历史安装包发布",
        // ---- Fcitx 常见中文项名兜底
        "触发输入法" to "外接键盘开/关中文输入的快捷键",
        "切换激活状态与非激活状态" to "快速在中英文状态间切换的快捷键",
        "上一页" to "候选窗向前翻页快捷键",
        "下一页" to "候选窗向后翻页快捷键",
        "候选词页大小" to "每一页显示的候选词数量",
        "默认启用" to "切换到新输入框时默认启用中文状态",
        "在应用中显示预编辑" to "将正在输入的编码嵌入应用光标处显示",
        "切换输入法时显示提示" to "更换输入方案时屏幕短暂提示方案名",
        "Rime 用户数据目录" to "查看本机 Rime 配置与个人词库文件夹",
        "共享输入状态" to "跨输入框保持同一中英文状态",
        "快速短语" to "管理快捷短语缩写展开",
        "自定义短语" to "添加或修改置顶候选短语",
        "标点符号" to "自定义中文模式下全/半角标点",
        "拼音词典" to "导入扩展词库与细胞词库",
        "按住切换键的修饰键时进行轮换切换" to "按住修饰键点切换键依次轮换输入法",
        "轮换输入法时跳过第一个输入法" to "轮换切换时跳过列表首个默认输入法",
        "重新聚焦时重置状态" to "重新聚焦输入框时恢复初始输入状态",
        "在程序中显示预编辑文本" to "在输入框光标位置直接嵌入未上屏编码",
        "在焦点更改时显示输入法信息" to "切换输入框时短暂提示当前激活方案",
        "显示紧凑的输入法信息" to "仅提示简短方案名或状态缩写",
        "显示第一个输入法的信息" to "单个启用中方案也显示切换状态提示",
        "允许在密码框中使用输入法" to "在密码框保留当前输入框架（一般建议关闭）",
        "输入密码时显示预编辑文本" to "在密码框显示未上屏编码（建议关闭）"
    )

    fun lookup(p: Preference): String? {
        p.key?.let { k -> notes[k]?.let { return it } }
        val title = p.title?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return byTitle[title]
    }
}
