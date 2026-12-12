/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 与 Windows 控制中心 / iOS 严格对齐的 8 大设置分类与搜索关键词目录。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.ifboard.clipsync.CloudDrive
import org.fcitx.fcitx5.android.ifboard.voice.OfflineVoiceModel
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import java.util.Locale

/** 与 Windows 左侧栏、iOS 首页严格对齐的 8 个设置分类（同名同序） */
enum class SettingsCategory(
    @StringRes val titleRes: Int,
    val titleText: String,
    @DrawableRes val iconRes: Int,
    val shortDesc: String
) {
    Common(
        R.string.ifb_cat_common,
        "常用",
        R.drawable.ic_ifb_cat_common,
        "启用键盘、试打与语音输入"
    ),
    Keys(
        R.string.ifb_cat_keys,
        "按键",
        R.drawable.ic_ifb_cat_keys,
        "英文辅助、手势、滑行与触感"
    ),
    Candidates(
        R.string.ifb_cat_candidates,
        "候选",
        R.drawable.ic_ifb_cat_candidates,
        "候选网格、纠错、模糊音与表情"
    ),
    Appearance(
        R.string.ifb_cat_appearance,
        "外观",
        R.drawable.ic_ifb_cat_appearance,
        "键盘皮肤、尺寸、圆角与动效"
    ),
    Sync(
        R.string.ifb_cat_sync,
        "同步",
        R.drawable.ic_ifb_cat_sync,
        "剪贴板同步、传文件与网盘"
    ),
    Dictionary(
        R.string.ifb_cat_dictionary,
        "词库",
        R.drawable.ic_ifb_cat_dictionary,
        "万象语法模型、短语与词典"
    ),
    Advanced(
        R.string.ifb_cat_advanced,
        "高级",
        R.drawable.ic_ifb_cat_advanced,
        "备份恢复、引擎专家项与日志"
    ),
    About(
        R.string.ifb_cat_about,
        "关于",
        R.drawable.ic_ifb_cat_about,
        "版本更新、FAQ、隐私与许可"
    );

    fun route(highlightKey: String? = null): SettingsRoute = when (this) {
        Common -> SettingsRoute.CategoryCommon(highlightKey)
        Keys -> SettingsRoute.CategoryKeys(highlightKey)
        Candidates -> SettingsRoute.CategoryCandidates(highlightKey)
        Appearance -> SettingsRoute.CategoryAppearance(highlightKey)
        Sync -> SettingsRoute.CategorySync(highlightKey)
        Dictionary -> SettingsRoute.CategoryDictionary(highlightKey)
        Advanced -> SettingsRoute.CategoryAdvanced(highlightKey)
        About -> SettingsRoute.CategoryAbout(highlightKey)
    }
}

/** 可搜索的设置条目 */
data class SearchableSettingItem(
    val id: String,
    val category: SettingsCategory,
    val sectionTitle: String,
    val title: String,
    val subtitle: String,
    val targetKey: String,
    val keywords: String
) {
    val searchBlob: String = listOf(
        title,
        subtitle,
        sectionTitle,
        category.titleText,
        keywords
    ).joinToString(" ").lowercase(Locale.ROOT)
}

/**
 * 全部设置项的搜索索引目录：
 * 支持中文、拼音全拼、拼音首字母（如 mhy=模糊音、pf=皮肤）与英文多词检索。
 */
object SettingsSearchCatalog {

    val quickSuggestions: List<String> = listOf(
        "模糊音", "皮肤", "滑行", "剪贴板", "传输文件", "语法模型", "振动", "日志"
    )

    val allItems: List<SearchableSettingItem> = listOf(
        // ==================== 1. 常用 ====================
        SearchableSettingItem(
            id = "common_enable",
            category = SettingsCategory.Common,
            sectionTitle = "启用键盘",
            title = "启用与切换 Ifboard 键盘",
            subtitle = "在系统输入法中启用并设为默认输入法",
            targetKey = "ifb_common_enable_ime",
            keywords = "启用 安装 添加键盘 默认输入法 切换输入法 系统设置 enable select ime qyjp mrsrf qy"
        ),
        SearchableSettingItem(
            id = "common_try",
            category = SettingsCategory.Common,
            sectionTitle = "试一试",
            title = "试一试（普通输入 / 密码框测试）",
            subtitle = "随手弹出键盘验证中英文、自动空格与密码数字行",
            targetKey = "ifb_common_try_input",
            keywords = "试打 测试 输入框 密码框 try test input sys sd cs"
        ),
        SearchableSettingItem(
            id = "common_im_list",
            category = SettingsCategory.Common,
            sectionTitle = "输入方案",
            title = "输入法与中文方案管理",
            subtitle = "管理中文 Rime（雾凇全拼 / 小鹤双拼）与英文输入法",
            targetKey = "ifb_common_im_list",
            keywords = "全拼 双拼 小鹤 雾凇 拼音方案 输入法 简繁 标点 rime schema qp sp xhsp ws srf"
        ),
        SearchableSettingItem(
            id = "common_rime_deploy",
            category = SettingsCategory.Common,
            sectionTitle = "输入方案",
            title = "重新部署 Rime 词库",
            subtitle = "立即重载输入方案配置、语法模型与同步词库",
            targetKey = "ifb_common_rime_deploy",
            keywords = "重新部署 重载 部署 rime deploy cxbs cz"
        ),
        SearchableSettingItem(
            id = "common_sms_otp",
            category = SettingsCategory.Common,
            sectionTitle = "输入方案",
            title = "短信验证码自动复制",
            subtitle = "收到验证码短信后自动提取并在工具栏一键粘贴",
            targetKey = "ifb_sms_otp_ctrl",
            keywords = "短信 验证码 自动复制 otp sms yzm dx"
        ),
        SearchableSettingItem(
            id = "common_grammar_shortcut",
            category = SettingsCategory.Common,
            sectionTitle = "整句输入",
            title = "万象语法模型状态",
            subtitle = "查看语法模型安装状态并前往词库页管理",
            targetKey = "ifb_common_grammar_entry",
            keywords = "语法模型 万象 整句 预测 gram wanxiang yfmx wx zj"
        ),
        SearchableSettingItem(
            id = "common_voice_btn",
            category = SettingsCategory.Common,
            sectionTitle = "语音输入",
            title = "显示语音输入按钮",
            subtitle = "在工具栏最右侧显示麦克风，点击即可语音输入",
            targetKey = "show_voice_input_button",
            keywords = "语音 麦克风 听写 voice mic yy mkf"
        ),
        SearchableSettingItem(
            id = "common_preferred_voice",
            category = SettingsCategory.Common,
            sectionTitle = "语音输入",
            title = "首选语音输入法",
            subtitle = "无系统语音识别服务时使用的备用语音输入法",
            targetKey = "preferred_voice_input",
            keywords = "语音输入法 首选语音 识别 voice recognizer yy"
        ),
        SearchableSettingItem(
            id = "common_offline_voice_model",
            category = SettingsCategory.Common,
            sectionTitle = "语音输入",
            title = "中英离线语音模型",
            subtitle = "下载或查看 sherpa-onnx 本地流式离线语音识别模型",
            targetKey = "ifb_offline_voice_status",
            keywords = "离线语音 模型 下载 sherpa onnx asr voice lxyy yy"
        ),
        SearchableSettingItem(
            id = "common_offline_voice_pref",
            category = SettingsCategory.Common,
            sectionTitle = "语音输入",
            title = "语音输入优先用离线识别",
            subtitle = "已下载模型时完全在本地识别语音，不联网不上传声音",
            targetKey = OfflineVoiceModel.PREF_ENABLED,
            keywords = "离线语音 优先离线 本地识别 offline voice lxyy"
        ),
        SearchableSettingItem(
            id = "common_offline_voice_delete",
            category = SettingsCategory.Common,
            sectionTitle = "语音输入",
            title = "删除离线语音模型",
            subtitle = "释放本地空间并改回系统语音识别",
            targetKey = "ifb_offline_voice_delete",
            keywords = "删除 卸载 离线语音 模型 清理 delete voice sc lxyy"
        ),
        SearchableSettingItem(
            id = "common_bg_start",
            category = SettingsCategory.Common,
            sectionTitle = "系统权限",
            title = "后台弹出界面权限",
            subtitle = "小米 / vivo 等机型开启后，才可从键盘打开设置与剪贴板编辑",
            targetKey = "ifb_common_bg_start",
            keywords = "后台弹出界面 权限 小米 澎湃 vivo 弹窗 permission background httc qx"
        ),

        // ==================== 2. 按键 ====================
        SearchableSettingItem(
            id = "keys_auto_space",
            category = SettingsCategory.Keys,
            sectionTitle = "英文与智能空格",
            title = "英文模式下「.」「,」后自动加空格",
            subtitle = "句点、逗号后自动补空格，小数与网址不受影响",
            targetKey = "auto_space_after_period",
            keywords = "空格 英文 句点 逗号 智能空格 autospace space period kg zdkg"
        ),
        SearchableSettingItem(
            id = "keys_en_autocorrect",
            category = SettingsCategory.Keys,
            sectionTitle = "英文与智能空格",
            title = "英文拼写自动更正",
            subtitle = "仅英文：按空格自动纠错，退格可撤销",
            targetKey = "gb_auto_correct",
            keywords = "英文 拼写 更正 纠错 autocorrect spell ywjc"
        ),
        SearchableSettingItem(
            id = "keys_en_autocap",
            category = SettingsCategory.Keys,
            sectionTitle = "英文与智能空格",
            title = "英文句首自动大写",
            subtitle = "仅英文：在句首自动切换为大写",
            targetKey = "gb_auto_capitalize",
            keywords = "大写 句首 英文 自动大写 autocapitalize capitalize zddx dx"
        ),
        SearchableSettingItem(
            id = "keys_en_double_space",
            category = SettingsCategory.Keys,
            sectionTitle = "英文与智能空格",
            title = "连按两下空格输入句号",
            subtitle = "仅英文：双击空格自动输入句号和空格",
            targetKey = "gb_double_space_period",
            keywords = "双击空格 句号 空格 double space period sjkg"
        ),
        SearchableSettingItem(
            id = "keys_lang_switch_show",
            category = SettingsCategory.Keys,
            sectionTitle = "按键与手势",
            title = "显示语言切换键",
            subtitle = "在空格左侧显示地球 / 中英切换键",
            targetKey = "show_lang_switch_key",
            keywords = "地球键 语言键 中英切换 切换键 language switch globe zyqhj dqj"
        ),
        SearchableSettingItem(
            id = "keys_lang_switch_behavior",
            category = SettingsCategory.Keys,
            sectionTitle = "按键与手势",
            title = "语言切换键行为",
            subtitle = "自定义点击地球键时的切换动作",
            targetKey = "lang_switch_key_behavior",
            keywords = "中英文 地球键 切换键 行为 下一个输入法 language behavior qhj"
        ),
        SearchableSettingItem(
            id = "keys_space_swipe",
            category = SettingsCategory.Keys,
            sectionTitle = "按键与手势",
            title = "空格键左右滑动移动光标",
            subtitle = "在空格键上左右划动控制文本光标",
            targetKey = "space_swipe_move_cursor",
            keywords = "光标 空格 滑动 移动光标 cursor space swipe gb kg"
        ),
        SearchableSettingItem(
            id = "keys_space_long_press",
            category = SettingsCategory.Keys,
            sectionTitle = "按键与手势",
            title = "长按空格键行为",
            subtitle = "设置长按空格键时触发的动作",
            targetKey = "space_long_press_behavior",
            keywords = "长按空格 输入法选择 中英切换 space long press cakg"
        ),
        SearchableSettingItem(
            id = "keys_swipe_symbol",
            category = SettingsCategory.Keys,
            sectionTitle = "按键与手势",
            title = "字母键滑动输入符号",
            subtitle = "设置上滑或下滑字母键快速输入符号与数字",
            targetKey = "swipe_symbol_behavior",
            keywords = "上滑 下滑 划动 符号 副标 数字 swipe symbol sh xh fh"
        ),
        SearchableSettingItem(
            id = "keys_long_press_delay",
            category = SettingsCategory.Keys,
            sectionTitle = "按键与手势",
            title = "长按延迟",
            subtitle = "调节按住多久触发长按弹出字符（100~700 ms）",
            targetKey = "keyboard_long_press_delay",
            keywords = "长按 时间 延迟 毫秒 delay long press cayc"
        ),
        SearchableSettingItem(
            id = "keys_expand_area",
            category = SettingsCategory.Keys,
            sectionTitle = "按键与手势",
            title = "边缘空白并入边缘按键",
            subtitle = "把每行两端的空白热区算进最边缘的按键",
            targetKey = "expand_keypress_area",
            keywords = "边缘 误触 热区 按键区域 expand area by"
        ),
        SearchableSettingItem(
            id = "keys_glide",
            category = SettingsCategory.Keys,
            sectionTitle = "按键与手势",
            title = "滑行输入",
            subtitle = "划过字母连词输入（支持全拼、小鹤双拼与英文）",
            targetKey = "glide_typing",
            keywords = "滑行 滑动输入 连词 手势打字 glide swipe typing hx hxsr huaxing"
        ),
        SearchableSettingItem(
            id = "keys_glide_trail",
            category = SettingsCategory.Keys,
            sectionTitle = "按键与手势",
            title = "显示滑行轨迹",
            subtitle = "滑行输入时显示渐隐轨迹线",
            targetKey = "glide_typing_trail",
            keywords = "轨迹 拖尾 滑行 线条 trail glide gj"
        ),
        SearchableSettingItem(
            id = "keys_expand_toolbar",
            category = SettingsCategory.Keys,
            sectionTitle = "键盘行为",
            title = "默认展开工具栏",
            subtitle = "空闲时始终在键盘顶部显示工具栏",
            targetKey = "expand_toolbar_by_default",
            keywords = "工具栏 顶部栏 展开 toolbar gjl"
        ),
        SearchableSettingItem(
            id = "keys_num_row_password",
            category = SettingsCategory.Keys,
            sectionTitle = "键盘行为",
            title = "密码框工具栏显示数字行",
            subtitle = "输入密码时在工具栏位置展示一排数字键",
            targetKey = "toolbar_num_row_on_password",
            keywords = "密码 数字行 工具栏 password number row mm szh"
        ),
        SearchableSettingItem(
            id = "keys_inline_suggestions",
            category = SettingsCategory.Keys,
            sectionTitle = "键盘行为",
            title = "内联自动填充建议",
            subtitle = "允许密码管理器（如 Bitwarden）在键盘顶部显示账号建议",
            targetKey = "inline_suggestions",
            keywords = "自动填充 密码管理器 建议 bitwarden autofill inline suggestions zdtc"
        ),
        SearchableSettingItem(
            id = "keys_reset_on_focus",
            category = SettingsCategory.Keys,
            sectionTitle = "键盘行为",
            title = "切换输入框时重置到字母键盘",
            subtitle = "切到其他输入框时自动回到字母主键盘",
            targetKey = "reset_keyboard_on_focus_change",
            keywords = "重置 字母键盘 切换输入框 焦点 reset focus cz"
        ),
        SearchableSettingItem(
            id = "keys_popup",
            category = SettingsCategory.Keys,
            sectionTitle = "键盘行为",
            title = "按键时弹出字符气泡",
            subtitle = "按下按键时在上方弹出放大的字符气泡预览",
            targetKey = "popup_on_key_press",
            keywords = "气泡 放大 预览 弹出 popup qp"
        ),
        SearchableSettingItem(
            id = "keys_uppercase",
            category = SettingsCategory.Keys,
            sectionTitle = "键盘行为",
            title = "键帽始终显示大写字母",
            subtitle = "键帽固定显示大写，实际输入仍遵循大小写状态",
            targetKey = "keep_keyboard_letters_uppercase",
            keywords = "大写 键帽 字母 uppercase caps dx jm"
        ),
        SearchableSettingItem(
            id = "keys_floating",
            category = SettingsCategory.Keys,
            sectionTitle = "键盘行为",
            title = "悬浮键盘",
            subtitle = "将虚拟键盘切换为可自由拖动的悬浮窗口",
            targetKey = "floating_keyboard",
            keywords = "悬浮 浮动 单手 拖动 floating keyboard xf xfjp ds"
        ),
        SearchableSettingItem(
            id = "keys_haptic_press",
            category = SettingsCategory.Keys,
            sectionTitle = "触感与音效",
            title = "按键振动反馈",
            subtitle = "按下按键时提供触感振动，支持跟随系统或自定义",
            targetKey = "haptic_on_keypress",
            keywords = "震动 振动 触感 马达 反馈 haptic vibrate zd cg zhendong"
        ),
        SearchableSettingItem(
            id = "keys_haptic_up",
            category = SettingsCategory.Keys,
            sectionTitle = "触感与音效",
            title = "松手时二次轻振",
            subtitle = "手指抬起离开按键时额外轻振一次",
            targetKey = "haptic_on_keyup",
            keywords = "松手 抬起 震动 振动 回弹 keyup haptic"
        ),
        SearchableSettingItem(
            id = "keys_haptic_repeat",
            category = SettingsCategory.Keys,
            sectionTitle = "触感与音效",
            title = "连续操作步进振动",
            subtitle = "长按退格连续删除、滑移光标时每步振动",
            targetKey = "haptic_on_repeat",
            keywords = "退格 连续 步进 震动 振动 repeat haptic"
        ),
        SearchableSettingItem(
            id = "keys_vibe_ms",
            category = SettingsCategory.Keys,
            sectionTitle = "触感与音效",
            title = "按键振动时长",
            subtitle = "分别调节点击与长按时的振动持续毫秒数",
            targetKey = "button_vibration_press_milliseconds",
            keywords = "震动时长 振动时长 毫秒 vibration duration ms zdsc"
        ),
        SearchableSettingItem(
            id = "keys_vibe_amp",
            category = SettingsCategory.Keys,
            sectionTitle = "触感与音效",
            title = "按键振动强度",
            subtitle = "分别调节点击与长按时的马达振幅力度",
            targetKey = "button_vibration_press_amplitude",
            keywords = "震动强度 振动强度 触感强度 力度 振幅 amplitude intensity zdqd"
        ),
        SearchableSettingItem(
            id = "keys_sound",
            category = SettingsCategory.Keys,
            sectionTitle = "触感与音效",
            title = "按键音",
            subtitle = "按下按键时播放按键提示音",
            targetKey = "sound_on_keypress",
            keywords = "声音 音效 按键音 sound audio sy yx ajy"
        ),
        SearchableSettingItem(
            id = "keys_sound_vol",
            category = SettingsCategory.Keys,
            sectionTitle = "触感与音效",
            title = "按键音量",
            subtitle = "调节按键提示音的音量大小",
            targetKey = "button_sound_volume",
            keywords = "音量 声音 音效 volume sound yl"
        ),
        SearchableSettingItem(
            id = "keys_global_hotkey",
            category = SettingsCategory.Keys,
            sectionTitle = "实体键盘与快捷键",
            title = "全局选项与实体键盘快捷键",
            subtitle = "配置外接键盘的翻页、中英切换快捷键与默认状态",
            targetKey = "ifb_keys_global_config",
            keywords = "快捷键 实体键盘 全局选项 翻页 ctrl shift tab hotkey global kjj stjp"
        ),

        // ==================== 3. 候选 ====================
        SearchableSettingItem(
            id = "cand_horizontal",
            category = SettingsCategory.Candidates,
            sectionTitle = "虚拟键盘候选栏",
            title = "横向候选栏样式",
            subtitle = "控制候选词在顶部候选条中的排布方式",
            targetKey = "horizontal_candidate_style",
            keywords = "候选栏 横向 候选条 排列 candidate horizontal hx hxl"
        ),
        SearchableSettingItem(
            id = "cand_expanded_style",
            category = SettingsCategory.Candidates,
            sectionTitle = "虚拟键盘候选栏",
            title = "展开候选样式",
            subtitle = "点开候选栏右侧箭头后更多候选词的布局样式",
            targetKey = "expanded_candidate_style",
            keywords = "展开候选 多行候选 布局 样式 expanded candidate zkhx"
        ),
        SearchableSettingItem(
            id = "cand_grid_span",
            category = SettingsCategory.Candidates,
            sectionTitle = "虚拟键盘候选栏",
            title = "展开候选网格列数（竖屏 / 横屏）",
            subtitle = "调整展开多行候选词网格时的每行列数",
            targetKey = "expanded_candidate_grid_span_count_portrait",
            keywords = "候选 网格 列数 竖屏 横屏 展开 candidate grid span hx wg"
        ),
        SearchableSettingItem(
            id = "cand_touch_model",
            category = SettingsCategory.Candidates,
            sectionTitle = "纠错与模糊音",
            title = "触摸习惯（邻键纠错）",
            subtitle = "查看或重置拼音打字落点偏移自动学习模型",
            targetKey = "ifb_touch_model",
            keywords = "邻键纠错 拼写纠错 纠错 容错 落点 触摸习惯 typo correction jc cmxg"
        ),
        SearchableSettingItem(
            id = "cand_rime_fuzzy",
            category = SettingsCategory.Candidates,
            sectionTitle = "纠错与模糊音",
            title = "模糊音与 Rime 方案配置",
            subtitle = "管理雾凇全拼 / 小鹤双拼、平翘舌与前后鼻音模糊音等 Rime 设置",
            targetKey = "ifb_cand_rime_fuzzy",
            keywords = "模糊音 平翘舌 前后鼻音 zh ch sh z c s en eng in ing 双拼 全拼 编码 rime fuzzy mhy mohuyin pqs qhby sp"
        ),
        SearchableSettingItem(
            id = "cand_win_mode",
            category = SettingsCategory.Candidates,
            sectionTitle = "实体键盘悬浮候选窗",
            title = "显示悬浮候选窗口",
            subtitle = "连接实体键盘时控制是否显示悬浮候选窗",
            targetKey = "show_candidates_window",
            keywords = "悬浮候选窗 实体键盘 候选窗口 floating candidates xfhxc hxc"
        ),
        SearchableSettingItem(
            id = "cand_win_orientation",
            category = SettingsCategory.Candidates,
            sectionTitle = "实体键盘悬浮候选窗",
            title = "悬浮候选窗排列方向",
            subtitle = "设置实体键盘候选窗横向或纵向排布",
            targetKey = "candidates_window_orientation",
            keywords = "候选窗 方向 横排 竖排 orientation hxc"
        ),
        SearchableSettingItem(
            id = "cand_win_min_width",
            category = SettingsCategory.Candidates,
            sectionTitle = "实体键盘悬浮候选窗",
            title = "悬浮候选窗最小宽度",
            subtitle = "调整实体键盘悬浮候选窗的最小宽度",
            targetKey = "candidates_window_min_width",
            keywords = "候选窗 宽度 最小宽度 width"
        ),
        SearchableSettingItem(
            id = "cand_win_padding",
            category = SettingsCategory.Candidates,
            sectionTitle = "实体键盘悬浮候选窗",
            title = "悬浮候选窗内边距",
            subtitle = "调整实体键盘悬浮候选窗的四周内边距",
            targetKey = "candidates_window_padding",
            keywords = "候选窗 内边距 间距 padding"
        ),
        SearchableSettingItem(
            id = "cand_win_font_size",
            category = SettingsCategory.Candidates,
            sectionTitle = "实体键盘悬浮候选窗",
            title = "悬浮候选窗字号",
            subtitle = "调整实体键盘候选词字体大小",
            targetKey = "candidates_window_font_size",
            keywords = "候选字号 字体大小 候选窗 font size zh ztdx"
        ),
        SearchableSettingItem(
            id = "cand_win_radius",
            category = SettingsCategory.Candidates,
            sectionTitle = "实体键盘悬浮候选窗",
            title = "悬浮候选窗圆角",
            subtitle = "调整实体键盘悬浮候选窗的圆角半径",
            targetKey = "candidates_window_radius",
            keywords = "候选窗 圆角 半径 radius yj"
        ),
        SearchableSettingItem(
            id = "cand_win_item_pad",
            category = SettingsCategory.Candidates,
            sectionTitle = "实体键盘悬浮候选窗",
            title = "悬浮候选词条间距",
            subtitle = "分别调整候选词上下与左右内边距",
            targetKey = "candidates_item_padding_vertical",
            keywords = "候选 词条 间距 padding vertical horizontal"
        ),
        SearchableSettingItem(
            id = "cand_emoji_skin",
            category = SettingsCategory.Candidates,
            sectionTitle = "表情与符号",
            title = "表情默认肤色",
            subtitle = "设置表情面板中人物类 Emoji 的默认肤色",
            targetKey = "default_emoji_skin_tone",
            keywords = "肤色 表情 符号 emoji skin tone fs bq"
        ),
        SearchableSettingItem(
            id = "cand_emoji_unsupported",
            category = SettingsCategory.Candidates,
            sectionTitle = "表情与符号",
            title = "隐藏系统不支持的表情",
            subtitle = "过滤本机字体无法显示的豆腐块 Emoji",
            targetKey = "hide_unsupported_emojis",
            keywords = "豆腐块 表情 符号 emoji 隐藏 不支持 unsupported bq"
        ),

        // ==================== 4. 外观 ====================
        SearchableSettingItem(
            id = "look_theme_gallery",
            category = SettingsCategory.Appearance,
            sectionTitle = "主题与配色",
            title = "键盘主题皮肤与预览",
            subtitle = "浏览预设皮肤、动态取色（Monet）与自定义背景皮肤",
            targetKey = "ifb_look_theme_gallery",
            keywords = "皮肤 主题 配色 颜色 种子色 背景 图片 自定义主题 monet 陶土 暖橙 theme skin color pf zt ps ys pifu zhuti"
        ),
        SearchableSettingItem(
            id = "look_follow_dark",
            category = SettingsCategory.Appearance,
            sectionTitle = "主题与配色",
            title = "跟随系统深浅色模式",
            subtitle = "系统切换深色或浅色外观时自动切换键盘主题",
            targetKey = "follow_system_dark_mode",
            keywords = "深色 浅色 暗黑 夜间 模式 跟随系统 dark light night ss qs ah"
        ),
        SearchableSettingItem(
            id = "look_light_theme",
            category = SettingsCategory.Appearance,
            sectionTitle = "主题与配色",
            title = "浅色模式主题",
            subtitle = "指定手机处于浅色外观时使用的键盘皮肤",
            targetKey = "light_mode_theme",
            keywords = "浅色 主题 皮肤 白天 light theme qs pf"
        ),
        SearchableSettingItem(
            id = "look_dark_theme",
            category = SettingsCategory.Appearance,
            sectionTitle = "主题与配色",
            title = "深色模式主题",
            subtitle = "指定手机处于深色外观时使用的键盘皮肤",
            targetKey = "dark_mode_theme",
            keywords = "深色 主题 皮肤 暗黑 夜间 dark theme ss pf"
        ),
        SearchableSettingItem(
            id = "look_kb_height",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘尺寸与边距",
            title = "键盘高度（竖屏 / 横屏）",
            subtitle = "分别调节竖屏与横屏时的虚拟键盘高度",
            targetKey = "keyboard_height_percent",
            keywords = "高度 尺寸 大小 缩放 键盘高度 height size gd cc"
        ),
        SearchableSettingItem(
            id = "look_kb_height_base",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘尺寸与边距",
            title = "键盘高度计算基准",
            subtitle = "选择固定高度（对齐 Gboard）或按屏幕高度比例计算",
            targetKey = "keyboard_height_percent_base",
            keywords = "高度 基准 gboard 屏幕比例 height base gd"
        ),
        SearchableSettingItem(
            id = "look_kb_side_pad",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘尺寸与边距",
            title = "键盘左右边距",
            subtitle = "调节键盘两侧与屏幕边缘之间的留白",
            targetKey = "keyboard_side_padding",
            keywords = "边距 左右 留白 宽度 padding side bj"
        ),
        SearchableSettingItem(
            id = "look_kb_bottom_pad",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘尺寸与边距",
            title = "键盘底部边距",
            subtitle = "调节键盘底部与屏幕下边缘的距离",
            targetKey = "keyboard_bottom_padding",
            keywords = "底部 边距 抬高 留白 bottom padding bj"
        ),
        SearchableSettingItem(
            id = "look_key_border",
            category = SettingsCategory.Appearance,
            sectionTitle = "按键样式与圆角",
            title = "按键边框",
            subtitle = "按键显示为独立圆角块或隐藏底色",
            targetKey = "key_border",
            keywords = "边框 底色 gboard 键帽 key border bk"
        ),
        SearchableSettingItem(
            id = "look_key_border_stroke",
            category = SettingsCategory.Appearance,
            sectionTitle = "按键样式与圆角",
            title = "按键边缘细描边",
            subtitle = "开启按键边框时在键帽边缘加一圈细描边",
            targetKey = "key_border_stroke",
            keywords = "描边 边框 线条 stroke mb"
        ),
        SearchableSettingItem(
            id = "look_glass_effect",
            category = SettingsCategory.Appearance,
            sectionTitle = "按键样式与圆角",
            title = "液态玻璃效果",
            subtitle = "键盘背景与长按弹窗采用模糊半透明液态玻璃质感",
            targetKey = "ifb_glass_effect",
            keywords = "液态玻璃 毛玻璃 模糊 透明 glass blur ytbl bl"
        ),
        SearchableSettingItem(
            id = "look_key_margin_h",
            category = SettingsCategory.Appearance,
            sectionTitle = "按键样式与圆角",
            title = "按键水平间距",
            subtitle = "调节相邻按键之间的左右缝隙",
            targetKey = "key_horizontal_margin",
            keywords = "按键间距 水平 左右 缝隙 horizontal margin jj"
        ),
        SearchableSettingItem(
            id = "look_key_margin_v",
            category = SettingsCategory.Appearance,
            sectionTitle = "按键样式与圆角",
            title = "按键垂直间距",
            subtitle = "调节相邻行按键之间的上下缝隙",
            targetKey = "key_vertical_margin",
            keywords = "按键间距 垂直 上下 缝隙 vertical margin jj"
        ),
        SearchableSettingItem(
            id = "look_key_radius",
            category = SettingsCategory.Appearance,
            sectionTitle = "按键样式与圆角",
            title = "按键圆角大小",
            subtitle = "调节普通按键的圆角半径",
            targetKey = "key_radius",
            keywords = "圆角 半径 药丸 方形 key radius yj"
        ),
        SearchableSettingItem(
            id = "look_text_edit_radius",
            category = SettingsCategory.Appearance,
            sectionTitle = "按键样式与圆角",
            title = "文本编辑按钮圆角",
            subtitle = "调节文本编辑面板中功能按钮的圆角大小",
            targetKey = "text_editing_button_radius",
            keywords = "文本编辑 圆角 按钮 radius yj"
        ),
        SearchableSettingItem(
            id = "look_clip_radius",
            category = SettingsCategory.Appearance,
            sectionTitle = "按键样式与圆角",
            title = "剪贴板条目圆角",
            subtitle = "调节键盘剪贴板卡片条目的圆角半径",
            targetKey = "clipboard_entry_radius",
            keywords = "剪贴板 圆角 卡片 clipboard radius yj"
        ),
        SearchableSettingItem(
            id = "look_punct_pos",
            category = SettingsCategory.Appearance,
            sectionTitle = "按键样式与圆角",
            title = "字母键副标显示位置",
            subtitle = "控制字母键帽上数字或符号小提示的显示位置",
            targetKey = "punctuation_position",
            keywords = "副标 数字 符号 提示 键帽 右上角 punctuation position fb sz"
        ),
        SearchableSettingItem(
            id = "look_navbar_bg",
            category = SettingsCategory.Appearance,
            sectionTitle = "按键样式与圆角",
            title = "系统导航栏背景",
            subtitle = "控制底部系统导航栏区域是否跟随键盘主题色",
            targetKey = "navbar_background",
            keywords = "导航栏 小白条 底部 背景 navbar dhl"
        ),
        SearchableSettingItem(
            id = "look_ripple",
            category = SettingsCategory.Appearance,
            sectionTitle = "动效",
            title = "按键水波纹",
            subtitle = "按下按键时显示水波纹涟漪动效",
            targetKey = "key_ripple_effect",
            keywords = "水波纹 波纹 涟漪 动画 动效 ripple sbw"
        ),
        SearchableSettingItem(
            id = "look_disable_anim",
            category = SettingsCategory.Appearance,
            sectionTitle = "动效",
            title = "关闭过渡动画",
            subtitle = "关闭键盘与设置里的动态过渡效果，更省电更跟手",
            targetKey = "disable_animation",
            keywords = "动画 省电 性能 过渡 关闭动画 animation dh"
        ),

        // ==================== 5. 同步 ====================
        SearchableSettingItem(
            id = "sync_clip_toggle",
            category = SettingsCategory.Sync,
            sectionTitle = "跨设备剪贴板与文件",
            title = "剪贴板同步（手机 ⇄ 电脑）",
            subtitle = "局域网直连或经云端端到端加密同步文字、图片与文件",
            targetKey = "ifb_sync_clip_enabled",
            keywords = "剪贴板 同步 手机 电脑 跨设备 clipboard sync jtb tb jiantieban"
        ),
        SearchableSettingItem(
            id = "sync_clip_pairing",
            category = SettingsCategory.Sync,
            sectionTitle = "跨设备剪贴板与文件",
            title = "剪贴板同步配对码",
            subtitle = "查看、输入或生成 24 位端到端加密配对码",
            targetKey = "ifb_clip_pairing",
            keywords = "配对 配对码 钥匙 指纹 加密 pairing code pd pdm"
        ),
        SearchableSettingItem(
            id = "sync_relay_url",
            category = SettingsCategory.Sync,
            sectionTitle = "跨设备剪贴板与文件",
            title = "云中转地址（Cloudflare）",
            subtitle = "配置自建 Cloudflare Workers 中转，不在同一局域网也能实时同步",
            targetKey = ClipSync.PREF_RELAY_URL,
            keywords = "云中转 中转 cloudflare workers relay 外网 跨网络 实时 yzz zz"
        ),
        SearchableSettingItem(
            id = "sync_onedrive",
            category = SettingsCategory.Sync,
            sectionTitle = "跨设备剪贴板与文件",
            title = "OneDrive 跨网络同步",
            subtitle = "登录微软账号，通过 OneDrive 应用文件夹加密中转剪贴板与文件",
            targetKey = "ifb_sync_onedrive",
            keywords = "onedrive 微软 云 跨网络 外网 中转 登录 microsoft"
        ),
        SearchableSettingItem(
            id = "sync_onedrive_cid",
            category = SettingsCategory.Sync,
            sectionTitle = "跨设备剪贴板与文件",
            title = "OneDrive 应用 ID",
            subtitle = "自定义 Azure 客户端 ID，留空使用 Ifboard 内置值",
            targetKey = CloudDrive.PREF_CLIENT_ID,
            keywords = "onedrive client id azure 应用id"
        ),
        SearchableSettingItem(
            id = "sync_transfer",
            category = SettingsCategory.Sync,
            sectionTitle = "跨设备剪贴板与文件",
            title = "传输文件",
            subtitle = "选择电脑或另一台手机端到端加密互传文件与照片",
            targetKey = "ifb_open_transfer",
            keywords = "传输 文件 发送 接收 互传 照片 相册 transfer localsend cswj wj chuanshuwenjian"
        ),
        SearchableSettingItem(
            id = "sync_webdav_provider",
            category = SettingsCategory.Sync,
            sectionTitle = "WebDAV 网盘同步",
            title = "WebDAV 服务商与服务器地址",
            subtitle = "一键选择 Koofr / 坚果云或填写自定义 WebDAV 服务器",
            targetKey = "ifb_webdav_provider",
            keywords = "webdav koofr 坚果云 网盘 服务器 地址 nextcloud jgy wp"
        ),
        SearchableSettingItem(
            id = "sync_webdav_account",
            category = SettingsCategory.Sync,
            sectionTitle = "WebDAV 网盘同步",
            title = "WebDAV 账号与专用密码",
            subtitle = "配置网盘登录邮箱、应用专用密码及同步文件夹名",
            targetKey = "ifb_webdav_user",
            keywords = "webdav 账号 密码 文件夹 邮箱 凭证 account password zh mm"
        ),
        SearchableSettingItem(
            id = "sync_webdav_test",
            category = SettingsCategory.Sync,
            sectionTitle = "WebDAV 网盘同步",
            title = "测试 WebDAV 连接",
            subtitle = "验证网盘凭证及云端设备、设置与触摸习惯状态",
            targetKey = "ifb_webdav_test",
            keywords = "测试连接 验证 webdav test connection cslj"
        ),
        SearchableSettingItem(
            id = "sync_webdav_now",
            category = SettingsCategory.Sync,
            sectionTitle = "WebDAV 网盘同步",
            title = "立即同步词库、设置与习惯",
            subtitle = "双向同步 Rime 词频、个人配置、自定义短语、补全词条与触摸习惯",
            targetKey = "ifb_webdav_sync_now",
            keywords = "立即同步 同步 词库 词频 上传 下载 sync now ljtb tb"
        ),
        SearchableSettingItem(
            id = "sync_auto_daily",
            category = SettingsCategory.Sync,
            sectionTitle = "WebDAV 网盘同步",
            title = "每日自动同步",
            subtitle = "每 24 小时在后台自动同步词库、个人设置与触摸习惯",
            targetKey = "ifb_auto_sync_daily",
            keywords = "自动同步 每日 定时 auto sync daily zdtb"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_enable",
            category = SettingsCategory.Sync,
            sectionTitle = "本地剪贴板",
            title = "记录剪贴板历史",
            subtitle = "记录复制过的文字并结合最近截图显示在键盘剪贴板里",
            targetKey = "clipboard_enable",
            keywords = "剪贴板 历史 记录 复制 截图 clipboard listening jtb ls"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_limit",
            category = SettingsCategory.Sync,
            sectionTitle = "本地剪贴板",
            title = "剪贴板历史保留条数",
            subtitle = "设置未固定剪贴板历史最多保留的条数上限",
            targetKey = "clipboard_limit",
            keywords = "剪贴板 条数 上限 数量 历史 limit jtb"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_suggest",
            category = SettingsCategory.Sync,
            sectionTitle = "本地剪贴板",
            title = "工具栏显示剪贴板快捷粘贴",
            subtitle = "刚复制文本后在工具栏展示一键粘贴提示胶囊",
            targetKey = "clipboard_suggestion",
            keywords = "快捷粘贴 胶囊 剪贴板 粘贴 工具栏 suggestion kjzt"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_timeout",
            category = SettingsCategory.Sync,
            sectionTitle = "本地剪贴板",
            title = "快捷粘贴提示保留时间",
            subtitle = "设置工具栏粘贴提示自动隐藏的秒数",
            targetKey = "clipboard_item_timeout",
            keywords = "剪贴板 超时 保留时间 自动隐藏 timeout"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_return",
            category = SettingsCategory.Sync,
            sectionTitle = "本地剪贴板",
            title = "剪贴板粘贴后自动返回键盘",
            subtitle = "从剪贴板面板点击粘贴后自动切回字母主键盘",
            targetKey = "clipboard_return_after_paste",
            keywords = "粘贴 返回 剪贴板 return paste"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_mask",
            category = SettingsCategory.Sync,
            sectionTitle = "本地剪贴板",
            title = "遮挡敏感剪贴板内容",
            subtitle = "将密码、验证码等敏感条目以圆点遮盖保护隐私",
            targetKey = "clipboard_mask_sensitive",
            keywords = "敏感 隐私 密码 遮挡 剪贴板 mask sensitive ys"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_clear",
            category = SettingsCategory.Sync,
            sectionTitle = "本地剪贴板",
            title = "清空剪贴板数据库",
            subtitle = "永久删除本机已保存的全部剪贴板历史记录",
            targetKey = "ifb_sync_clear_clipboard",
            keywords = "清空 删除 剪贴板 历史 数据库 clear clipboard qk jtb"
        ),

        // ==================== 6. 词库 ====================
        SearchableSettingItem(
            id = "dict_gram_status",
            category = SettingsCategory.Dictionary,
            sectionTitle = "万象语法模型",
            title = "万象语法模型（下载 / 状态）",
            subtitle = "约 400 MB 中文语言模型，大幅提升整句与双拼首选准确率",
            targetKey = "ifb_gram_status",
            keywords = "万象 语法模型 语言模型 长句 整句 下载 grammar wanxiang yfmx wx yufamoxing"
        ),
        SearchableSettingItem(
            id = "dict_gram_update",
            category = SettingsCategory.Dictionary,
            sectionTitle = "万象语法模型",
            title = "检查语法模型更新",
            subtitle = "从万象官方检查模型更新，支持国内镜像与断点续传",
            targetKey = "ifb_gram_update",
            keywords = "语法模型 更新 镜像 断点续传 grammar update yfmx"
        ),
        SearchableSettingItem(
            id = "dict_gram_delete",
            category = SettingsCategory.Dictionary,
            sectionTitle = "万象语法模型",
            title = "删除语法模型",
            subtitle = "卸载本地语法模型释放约 400 MB 存储空间",
            targetKey = "ifb_gram_delete",
            keywords = "删除 卸载 语法模型 释放空间 delete grammar sc yfmx"
        ),
        SearchableSettingItem(
            id = "dict_sync_now",
            category = SettingsCategory.Dictionary,
            sectionTitle = "词库同步与部署",
            title = "立即同步词库与设置",
            subtitle = "双向合并个人词频（userdb）、配置、自定义短语与补全词条",
            targetKey = "ifb_dict_sync_now",
            keywords = "词库 同步 词频 userdb 上传 下载 dict sync ck cktb"
        ),
        SearchableSettingItem(
            id = "dict_rime_deploy",
            category = SettingsCategory.Dictionary,
            sectionTitle = "词库同步与部署",
            title = "重新部署 Rime 词库",
            subtitle = "重新编译并加载词典、方案配置与自定义短语",
            targetKey = "ifb_dict_rime_deploy",
            keywords = "重新部署 词库 rime deploy cxbs"
        ),
        SearchableSettingItem(
            id = "dict_device_id",
            category = SettingsCategory.Dictionary,
            sectionTitle = "词库同步与部署",
            title = "本机 Rime 设备号",
            subtitle = "查看或复制当前设备的 Rime installation_id",
            targetKey = "ifb_dict_device_id",
            keywords = "rime 设备号 installation id 同步通道 sbh"
        ),
        SearchableSettingItem(
            id = "dict_quick_phrase",
            category = SettingsCategory.Dictionary,
            sectionTitle = "短语与词典",
            title = "快速短语",
            subtitle = "管理 Fcitx 快捷短语缩写展开条目",
            targetKey = "ifb_dict_quick_phrase",
            keywords = "快速短语 快捷短语 缩写 quickphrase ksdy dy"
        ),
        SearchableSettingItem(
            id = "dict_completions",
            category = SettingsCategory.Dictionary,
            sectionTitle = "短语与词典",
            title = "个人补全词条",
            subtitle = "邮箱、地址等打到前 4 个字母就提示；常打的新词自动学习",
            targetKey = "ifb_dict_completions",
            keywords = "补全 邮箱 自学习 新词 学习 个人词条 completions bq yx zxx"
        ),
        SearchableSettingItem(
            id = "dict_learned_words",
            category = SettingsCategory.Dictionary,
            sectionTitle = "短语与词典",
            title = "学到的词",
            subtitle = "查看、删除或全部清除自动学到的新词（跨设备同步屏蔽）",
            targetKey = "ifb_dict_learned_words",
            keywords = "学到的词 自学习 新词 屏蔽 删除 清除 清理 learned words block xddc zxx sc qc"
        ),
        SearchableSettingItem(
            id = "dict_custom_phrase",
            category = SettingsCategory.Dictionary,
            sectionTitle = "短语与词典",
            title = "拼音自定义短语",
            subtitle = "添加或编辑置顶候选的自定义短语",
            targetKey = "ifb_dict_custom_phrase",
            keywords = "自定义短语 短语 置顶 custom_phrase zdy dy"
        ),
        SearchableSettingItem(
            id = "dict_pinyin_dict",
            category = SettingsCategory.Dictionary,
            sectionTitle = "短语与词典",
            title = "拼音词典管理",
            subtitle = "导入或管理扩展词库与细胞词库（.dict / .scel）",
            targetKey = "ifb_dict_pinyin_dict",
            keywords = "拼音词典 词库 细胞词库 搜狗 导入 scel dict pycd ck"
        ),
        SearchableSettingItem(
            id = "dict_table_im",
            category = SettingsCategory.Dictionary,
            sectionTitle = "短语与词典",
            title = "码表输入法管理",
            subtitle = "导入或管理五笔、仓颉等码表输入法",
            targetKey = "ifb_dict_table_im",
            keywords = "码表 五笔 仓颉 table im mb"
        ),
        SearchableSettingItem(
            id = "dict_user_dir",
            category = SettingsCategory.Dictionary,
            sectionTitle = "短语与词典",
            title = "浏览 Rime 与用户数据目录",
            subtitle = "在系统文件管理器中打开词库、custom_phrase 与配置文件目录",
            targetKey = "ifb_dict_browse_dir",
            keywords = "用户数据目录 rime 目录 文件夹 custom_phrase folder dir ml"
        ),

        // ==================== 7. 高级 ====================
        SearchableSettingItem(
            id = "adv_ignore_cursor",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容与系统集成",
            title = "忽略系统光标",
            subtitle = "不读取应用报告的光标位置，仅在光标错乱时开启",
            targetKey = "ignore_system_cursor",
            keywords = "光标 忽略 兼容 cursor ignore gb"
        ),
        SearchableSettingItem(
            id = "adv_hide_key_config",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容与系统集成",
            title = "隐藏快捷键配置",
            subtitle = "在 Fcitx 配置页中隐藏实体键盘快捷键项",
            targetKey = "hide_key_config",
            keywords = "隐藏 快捷键 配置 hide key config kjj"
        ),
        SearchableSettingItem(
            id = "adv_vivo_workaround",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容与系统集成",
            title = "解决 vivo 按键检测问题",
            subtitle = "部分 vivo OriginOS 机型按键无响应时开启",
            targetKey = "vivo_keypress_workaround",
            keywords = "vivo originos 按键无反应 兼容 workaround"
        ),
        SearchableSettingItem(
            id = "adv_ignore_insets",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容与系统集成",
            title = "忽略系统窗口边距",
            subtitle = "忽略系统导航栏占位，仅在键盘位置异常时尝试",
            targetKey = "ignore_system_window_insets",
            keywords = "窗口边距 导航栏 全面屏 insets"
        ),
        SearchableSettingItem(
            id = "adv_bg_start",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容与系统集成",
            title = "后台弹出界面权限",
            subtitle = "允许键盘拉起设置、剪贴板编辑与麦克风授权页",
            targetKey = "ifb_adv_bg_start",
            keywords = "后台弹出界面 权限 小米 vivo permission httc qx"
        ),
        SearchableSettingItem(
            id = "adv_browse_data",
            category = SettingsCategory.Advanced,
            sectionTitle = "数据备份与恢复",
            title = "浏览用户数据目录",
            subtitle = "用系统文件管理器访问全部配置与词库文件",
            targetKey = "ifb_adv_browse_data",
            keywords = "浏览 用户数据 目录 文件夹 browse data dir"
        ),
        SearchableSettingItem(
            id = "adv_export_data",
            category = SettingsCategory.Advanced,
            sectionTitle = "数据备份与恢复",
            title = "导出用户数据",
            subtitle = "将词库、主题和配置完整打包导出为 ZIP 备份",
            targetKey = "ifb_adv_export_data",
            keywords = "导出 备份 zip 迁移 export backup dc bf"
        ),
        SearchableSettingItem(
            id = "adv_import_data",
            category = SettingsCategory.Advanced,
            sectionTitle = "数据备份与恢复",
            title = "导入用户数据",
            subtitle = "从 ZIP 备份文件恢复全部设置与个人词库",
            targetKey = "ifb_adv_import_data",
            keywords = "导入 恢复 还原 zip import restore dr hf"
        ),
        SearchableSettingItem(
            id = "adv_global_config",
            category = SettingsCategory.Advanced,
            sectionTitle = "专家选项（Fcitx 引擎）",
            title = "全局选项",
            subtitle = "Fcitx 底层快捷键、每页候选数与默认输入状态",
            targetKey = "ifb_adv_global",
            keywords = "全局选项 引擎 fcitx global options qjxx"
        ),
        SearchableSettingItem(
            id = "adv_im_list",
            category = SettingsCategory.Advanced,
            sectionTitle = "专家选项（Fcitx 引擎）",
            title = "输入法列表",
            subtitle = "增删与排序已启用的输入法（中文 Rime、英文等）",
            targetKey = "ifb_adv_im_list",
            keywords = "输入法 列表 管理 input method list srf"
        ),
        SearchableSettingItem(
            id = "adv_addons",
            category = SettingsCategory.Advanced,
            sectionTitle = "专家选项（Fcitx 引擎）",
            title = "附加组件",
            subtitle = "Rime 引擎、云拼音、标点等 Fcitx 模块开关与配置",
            targetKey = "ifb_adv_addons",
            keywords = "附加组件 模块 rime 标点 addons fjzj"
        ),
        SearchableSettingItem(
            id = "adv_plugins",
            category = SettingsCategory.Advanced,
            sectionTitle = "专家选项（Fcitx 引擎）",
            title = "插件",
            subtitle = "查看已安装的扩展词库与功能插件",
            targetKey = "ifb_adv_plugins",
            keywords = "插件 扩展 plugin cj"
        ),
        SearchableSettingItem(
            id = "adv_realtime_log",
            category = SettingsCategory.Advanced,
            sectionTitle = "故障排查与开发者",
            title = "实时日志",
            subtitle = "查看运行日志，排查分词、滑行、同步与异常问题",
            targetKey = "ifb_adv_log",
            keywords = "日志 实时日志 排查 故障 logcat log rz ssrz rizhi"
        ),
        SearchableSettingItem(
            id = "adv_restart_engine",
            category = SettingsCategory.Advanced,
            sectionTitle = "故障排查与开发者",
            title = "重启输入引擎",
            subtitle = "重新加载底层 Fcitx / Rime 服务（保留配置与词库）",
            targetKey = "ifb_adv_restart_fcitx",
            keywords = "重启 引擎 服务 卡死 没反应 restart fcitx cq"
        ),
        SearchableSettingItem(
            id = "adv_developer",
            category = SettingsCategory.Advanced,
            sectionTitle = "故障排查与开发者",
            title = "开发者选项",
            subtitle = "详细日志、EditorInfo 检查器、重置运行数据与堆内存转储",
            targetKey = "ifb_adv_developer",
            keywords = "开发者 详细日志 调试 内存转储 重置运行数据 developer debug hprof kfz"
        ),

        // ==================== 8. 关于 ====================
        SearchableSettingItem(
            id = "about_version",
            category = SettingsCategory.About,
            sectionTitle = "版本与更新",
            title = "当前版本与构建信息",
            subtitle = "查看 Ifboard 版本号、构建提交哈希与编译时间",
            targetKey = "ifb_about_version",
            keywords = "版本 关于 构建 哈希 version build about bb gy"
        ),
        SearchableSettingItem(
            id = "about_check_update",
            category = SettingsCategory.About,
            sectionTitle = "版本与更新",
            title = "检查更新",
            subtitle = "前往 GitHub Releases 检查 Ifboard 安卓新版本",
            targetKey = "ifb_check_update",
            keywords = "更新 升级 新版本 检查更新 update upgrade release gx jcgx"
        ),
        SearchableSettingItem(
            id = "about_auto_update",
            category = SettingsCategory.About,
            sectionTitle = "版本与更新",
            title = "自动检查更新",
            subtitle = "打开主界面时自动在后台检查新版本",
            targetKey = "ifb_auto_check_update",
            keywords = "自动更新 检查更新 auto update zdgx"
        ),
        SearchableSettingItem(
            id = "about_faq",
            category = SettingsCategory.About,
            sectionTitle = "帮助与文档",
            title = "常见问题（FAQ）",
            subtitle = "权限开启、双拼滑行、工具栏手势与同步指引",
            targetKey = "ifb_about_faq",
            keywords = "常见问题 帮助 指引 教程 指南 faq help cjwt bz"
        ),
        SearchableSettingItem(
            id = "about_privacy",
            category = SettingsCategory.About,
            sectionTitle = "帮助与文档",
            title = "隐私政策",
            subtitle = "离线优先架构、剪贴板保护与按需网络权限说明",
            targetKey = "ifb_about_privacy",
            keywords = "隐私 政策 安全 权限 离线 privacy yszc ys"
        ),
        SearchableSettingItem(
            id = "about_github",
            category = SettingsCategory.About,
            sectionTitle = "帮助与文档",
            title = "GitHub 源代码仓库",
            subtitle = "访问 github.com/Wlaina/Ifboard 查看源码与发布说明",
            targetKey = "ifb_about_source",
            keywords = "github 源码 开源 仓库 source repo ym"
        ),
        SearchableSettingItem(
            id = "about_licenses",
            category = SettingsCategory.About,
            sectionTitle = "开源许可",
            title = "开源协议与第三方许可",
            subtitle = "查看 LGPL-2.1 协议与 Fcitx5 / Rime / 雾凇拼音等开源许可",
            targetKey = "ifb_about_licenses",
            keywords = "开源 许可 协议 license open source lgpl rime 雾凇 ky xk"
        )
    )

    /** 按关键词搜索（支持空格分隔多词 AND 匹配，并按相关性排序） */
    fun search(rawQuery: String): List<SearchableSettingItem> {
        val trimmed = rawQuery.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return emptyList()
        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()

        return allItems
            .mapNotNull { item ->
                if (!tokens.all { token -> item.searchBlob.contains(token) }) return@mapNotNull null
                val titleLower = item.title.lowercase(Locale.ROOT)
                val kwLower = item.keywords.lowercase(Locale.ROOT)
                val kwWords = kwLower.split(Regex("\\s+"))
                var score = 0
                for (token in tokens) {
                    score += when {
                        titleLower == token -> 100
                        titleLower.startsWith(token) -> 60
                        titleLower.contains(token) -> 40
                        kwWords.any { it == token } -> 35
                        kwWords.any { it.startsWith(token) } -> 20
                        else -> 10
                    }
                }
                item to score
            }
            .sortedByDescending { it.second }
            .map { it.first }
    }
}
