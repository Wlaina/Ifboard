/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 设置分类与搜索关键词目录。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ifboard.Features
import org.fcitx.fcitx5.android.ifboard.SyncPlan
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.input.clipboard.ClipboardSyncBarState
import org.fcitx.fcitx5.android.ifboard.voice.OfflineVoiceModel
import org.fcitx.fcitx5.android.input.keyboard.DeviceType
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import java.util.Locale

/** 设置分类，顺序就是首页的顺序。[group] 为空的不在首页列表里（由顶部的状态卡片进入） */
enum class SettingsCategory(
    @StringRes val titleRes: Int,
    val titleText: String,
    @DrawableRes val iconRes: Int,
    val shortDesc: String,
    val group: String?
) {
    Common(
        R.string.ifb_cat_common,
        "启用与权限",
        R.drawable.ic_ifb_cat_common,
        "启用键盘、试打和系统权限",
        null
    ),
    Languages(
        R.string.ifb_cat_languages,
        "输入方案与语言",
        R.drawable.ic_baseline_language_24,
        "全拼、双拼、英文和其他语言",
        "输入"
    ),
    Dictionary(
        R.string.ifb_cat_dictionary,
        "词库与联想",
        R.drawable.ic_ifb_cat_dictionary,
        "词库、语法模型、常用短语",
        "输入"
    ),
    Candidates(
        R.string.ifb_cat_candidates,
        "候选与表情",
        R.drawable.ic_ifb_cat_candidates,
        "候选栏样式、表情肤色",
        "输入"
    ),
    Voice(
        R.string.ifb_cat_voice,
        "语音输入",
        R.drawable.ic_baseline_keyboard_voice_24,
        "离线识别、说完改准、豆包语音",
        "输入"
    ),
    Handwriting(
        R.string.ifb_cat_handwriting,
        "手写",
        R.drawable.ic_ifb_handwriting,
        "手写笔、手写面板",
        "输入"
    ),
    Translate(
        R.string.ifb_cat_translate,
        "翻译",
        R.drawable.ic_gb_g_translate,
        "离线语言包、自己的翻译接口",
        "输入"
    ),
    Ai(
        R.string.ifb_cat_ai,
        "AI 接口",
        R.drawable.ic_ifb_cat_ai,
        "可选，翻译和语音可以用它",
        "输入"
    ),
    Gestures(
        R.string.ifb_cat_gestures,
        "滑行与手势",
        R.drawable.ic_ifb_cat_gestures,
        "滑行输入、空格滑动、按键上下滑",
        "按键"
    ),
    Keys(
        R.string.ifb_cat_keys,
        "按键与纠错",
        R.drawable.ic_ifb_cat_keys,
        "盲打纠正、长按快慢、大写键帽",
        "按键"
    ),
    Feedback(
        R.string.ifb_cat_feedback,
        "声音与振动",
        R.drawable.ic_ifb_cat_feedback,
        "振动、按键音、按键气泡",
        "按键"
    ),
    Toolbar(
        R.string.ifb_cat_toolbar,
        "菜单栏与面板",
        R.drawable.ic_ifb_cat_toolbar,
        "菜单栏、返回键位置、悬浮键盘",
        "键盘功能"
    ),
    Autofill(
        R.string.ifb_cat_autofill,
        "密码与自动填充",
        R.drawable.ic_ifb_cat_autofill,
        "密码管理器建议、密码框数字行",
        "键盘功能"
    ),
    Physical(
        R.string.ifb_cat_physical,
        "实体键盘",
        R.drawable.ic_ifb_cat_physical,
        "快捷键、悬浮候选窗",
        "键盘功能"
    ),
    /** 只在平板上出现 */
    Tablet(
        R.string.ifb_cat_tablet,
        "平板",
        R.drawable.ic_ifb_cat_tablet,
        "双指移动光标、左右分体键盘",
        "键盘功能"
    ),
    Appearance(
        R.string.ifb_cat_appearance,
        "主题与颜色",
        R.drawable.ic_ifb_cat_appearance,
        "键盘主题、跟随应用、设置界面主色",
        "外观"
    ),
    KeyStyle(
        R.string.ifb_cat_keystyle,
        "按键样式",
        R.drawable.ic_ifb_cat_keystyle,
        "按键形状、边框、间距",
        "外观"
    ),
    Size(
        R.string.ifb_cat_size,
        "键盘大小",
        R.drawable.ic_ifb_cat_size,
        "高度和四周留白",
        "外观"
    ),
    Clipboard(
        R.string.ifb_cat_clipboard,
        "剪贴板",
        R.drawable.ic_baseline_content_paste_24,
        "历史记录、短信验证码",
        "剪贴板与同步"
    ),
    Sync(
        R.string.ifb_cat_sync,
        "同步与传输",
        R.drawable.ic_ifb_cat_sync,
        "剪贴板、词库和文件互通",
        "剪贴板与同步"
    ),
    Backup(
        R.string.ifb_cat_backup,
        "备份与恢复",
        R.drawable.ic_ifb_cat_backup,
        "换手机、改坏设置时用得上",
        "数据与帮助"
    ),
    Advanced(
        R.string.ifb_cat_advanced,
        "兼容与排查",
        R.drawable.ic_ifb_cat_advanced,
        "兼容开关、日志、引擎模块",
        "数据与帮助"
    ),
    About(
        R.string.ifb_cat_about,
        "关于与帮助",
        R.drawable.ic_ifb_cat_about,
        "检查更新、新手引导、常见问题",
        "数据与帮助"
    );

    /** 首页图标的颜色，同组一样；null 用主色 */
    val hue: Int?
        get() = when (group) {
            "按键" -> 0xff4f7cac.toInt()
            "键盘功能" -> 0xff5c8a5e.toInt()
            "外观" -> 0xff8468b0.toInt()
            "剪贴板与同步" -> 0xffb98324.toInt()
            "数据与帮助" -> 0xff6b6e73.toInt()
            else -> null
        }

    fun route(highlightKey: String? = null): SettingsRoute = when (this) {
        Common -> SettingsRoute.CategoryCommon(highlightKey)
        Languages -> SettingsRoute.CategoryLanguages(highlightKey)
        Dictionary -> SettingsRoute.CategoryDictionary(highlightKey)
        Candidates -> SettingsRoute.CategoryCandidates(highlightKey)
        Voice -> SettingsRoute.CategoryVoice(highlightKey)
        Handwriting -> SettingsRoute.CategoryHandwriting(highlightKey)
        Translate -> SettingsRoute.CategoryTranslate(highlightKey)
        Ai -> SettingsRoute.CategoryAi(highlightKey)
        Gestures -> SettingsRoute.CategoryGestures(highlightKey)
        Keys -> SettingsRoute.CategoryKeys(highlightKey)
        Feedback -> SettingsRoute.CategoryFeedback(highlightKey)
        Toolbar -> SettingsRoute.CategoryToolbar(highlightKey)
        Autofill -> SettingsRoute.CategoryAutofill(highlightKey)
        Physical -> SettingsRoute.CategoryPhysical(highlightKey)
        Tablet -> SettingsRoute.CategoryTablet(highlightKey)
        Appearance -> SettingsRoute.CategoryAppearance(highlightKey)
        KeyStyle -> SettingsRoute.CategoryKeyStyle(highlightKey)
        Size -> SettingsRoute.CategorySize(highlightKey)
        Clipboard -> SettingsRoute.CategoryClipboard(highlightKey)
        Sync -> SettingsRoute.CategorySync(highlightKey)
        Backup -> SettingsRoute.CategoryBackup(highlightKey)
        Advanced -> SettingsRoute.CategoryAdvanced(highlightKey)
        About -> SettingsRoute.CategoryAbout(highlightKey)
    }

    companion object {
        val available: List<SettingsCategory>
            get() = if (DeviceType.isTablet) entries else entries.filter { it != Tablet }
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
        "模糊音", "皮肤", "滑行", "翻译", "剪贴板", "传输文件", "语法模型", "振动", "日志"
    )

    val allItems: List<SearchableSettingItem> = listOf(
        SearchableSettingItem(
            id = "sync_wizard",
            category = SettingsCategory.Sync,
            sectionTitle = "状态",
            title = "同步设置向导",
            subtitle = "一步步连好手机、电脑和平板",
            targetKey = "ifb_sync_wizard",
            keywords = "同步 向导 引导 配置 教程 cloudflare webdav onedrive wizard setup tb xd"
        ),
        SearchableSettingItem(
            id = "sync_feature_transfer",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "文件传输",
            subtitle = "关闭后不收发文件，菜单里也不再显示",
            targetKey = Features.PREF_TRANSFER,
            keywords = "文件传输 开关 关闭 传文件 transfer wjcs"
        ),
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
            category = SettingsCategory.Languages,
            sectionTitle = "切换语言",
            title = "已启用的输入法",
            subtitle = "增加、删除和排序已启用的输入法",
            targetKey = "ifb_common_im_list",
            keywords = "全拼 双拼 小鹤 雾凇 拼音方案 输入法 简繁 标点 rime schema qp sp xhsp ws srf"
        ),
        SearchableSettingItem(
            id = "common_sms_otp",
            category = SettingsCategory.Clipboard,
            sectionTitle = "短信验证码",
            title = "短信验证码自动复制",
            subtitle = "收到验证码短信后自动提取并在工具栏一键粘贴",
            targetKey = "ifb_sms_otp_ctrl",
            keywords = "短信 验证码 自动复制 otp sms yzm dx"
        ),
        SearchableSettingItem(
            id = "translate_source",
            category = SettingsCategory.Translate,
            sectionTitle = "用什么翻译",
            title = "翻译方式",
            subtitle = "自动、谷歌、微软、离线，或自己的接口",
            targetKey = "ifb_translate_source",
            keywords = "翻译 谷歌 微软 必应 国内 连不上 google bing translate fy"
        ),
        SearchableSettingItem(
            id = "translate_langs",
            category = SettingsCategory.Translate,
            sectionTitle = "用什么翻译",
            title = "翻译栏里的语言",
            subtitle = "挑出常用的几种",
            targetKey = "ifb_translate_langs",
            keywords = "翻译 语言 日语 韩语 language fy yy"
        ),
        SearchableSettingItem(
            id = "translate_offline",
            category = SettingsCategory.Translate,
            sectionTitle = "离线语言包",
            title = "离线翻译",
            subtitle = "下载后没有网络也能翻译，文字不离开手机",
            targetKey = "ifb_translate_pack_zh",
            keywords = "离线翻译 语言包 模型 下载 offline translate lxfy fy"
        ),
        SearchableSettingItem(
            id = "translate_show_scheme",
            category = SettingsCategory.Translate,
            sectionTitle = "用什么翻译",
            title = "翻译时显示当前方案",
            subtitle = "输入框右边的小标签，写着是哪家在翻译",
            targetKey = "ifb_translate_show_scheme",
            keywords = "翻译 方案 标签 谷歌 微软 显示 隐藏 fa fy"
        ),
        SearchableSettingItem(
            id = "translate_custom",
            category = SettingsCategory.Translate,
            sectionTitle = "自己的接口",
            title = "用哪个接口",
            subtitle = "AI、DeepL、微软、百度",
            targetKey = "ifb_translate_service",
            keywords = "自定义接口 deepl deeplx 微软 azure 百度 api zdyjk"
        ),
        SearchableSettingItem(
            id = "ai_endpoint",
            category = SettingsCategory.Ai,
            sectionTitle = "AI 接口",
            title = "AI 接口地址和密钥",
            subtitle = "DeepSeek、通义、智谱、OpenAI 等",
            targetKey = "ifb_ai_service",
            keywords = "ai 大模型 接口 密钥 deepseek openai chatgpt claude 通义 智谱 kimi 硅基流动 api key"
        ),
        SearchableSettingItem(
            id = "common_voice_btn",
            category = SettingsCategory.Toolbar,
            sectionTitle = "菜单栏",
            title = "最右边的按钮",
            subtitle = "放麦克风，或换成收起键盘",
            targetKey = "ifb_toolbar_end_button",
            keywords = "语音 麦克风 听写 按住说话 长按 收起 放下 隐藏 键盘 voice mic hold hide yy mkf sq"
        ),
        SearchableSettingItem(
            id = "common_preferred_voice",
            category = SettingsCategory.Voice,
            sectionTitle = "语音输入时",
            title = "首选语音输入法",
            subtitle = "无系统语音识别服务时使用的备用语音输入法",
            targetKey = "preferred_voice_input",
            keywords = "语音输入法 首选语音 识别 voice recognizer yy"
        ),
        SearchableSettingItem(
            id = "handwriting_model",
            category = SettingsCategory.Handwriting,
            sectionTitle = "认字",
            title = "认字文件",
            subtitle = "下载后才能手写，认字都在手机上",
            targetKey = "ifb_handwriting_model",
            keywords = "手写 手寫 下载 模型 识别 ocr handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_pause",
            category = SettingsCategory.Handwriting,
            sectionTitle = "写字",
            title = "停笔多久开始上屏",
            subtitle = "老是写一半就上屏，就调长一点",
            targetKey = "ifb_handwriting_pause",
            keywords = "手写 手寫 速度 停顿 时间 handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_pen",
            category = SettingsCategory.Handwriting,
            sectionTitle = "写字",
            title = "笔画粗细",
            subtitle = "只影响看着多粗",
            targetKey = "ifb_handwriting_pen",
            keywords = "手写 手寫 笔迹 粗细 颜色 handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_space",
            category = SettingsCategory.Handwriting,
            sectionTitle = "写字",
            title = "英文单词之间自动空格",
            subtitle = "分几次写英文时补上空格",
            targetKey = "ifb_handwriting_space",
            keywords = "手写 手寫 英文 空格 handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_stay",
            category = SettingsCategory.Handwriting,
            sectionTitle = "手写面板",
            title = "下次弹出键盘还用手写",
            subtitle = "点了返回键才回到字母键盘",
            targetKey = "ifb_handwriting_stay",
            keywords = "手写 手寫 默认 一直 handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_stylus",
            category = SettingsCategory.Handwriting,
            sectionTitle = "手写笔",
            title = "手写笔直接写在输入框上",
            subtitle = "笔尖碰到输入框就能写",
            targetKey = "ifb_handwriting_stylus",
            keywords = "手写 手寫 手写笔 触控笔 stylus pen spen handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_scribble",
            category = SettingsCategory.Handwriting,
            sectionTitle = "手写笔",
            title = "用笔势改字",
            subtitle = "在字上涂掉、画圈选中、画线分开",
            targetKey = "ifb_handwriting_scribble",
            keywords = "手写 手寫 涂抹 删除 圈选 插入 换行 手势 手写笔 触控笔 scribble gesture handwriting sx bs"
        ),
        SearchableSettingItem(
            id = "handwriting_pen_bar",
            category = SettingsCategory.Handwriting,
            sectionTitle = "手写笔",
            title = "键盘没开时显示小工具条",
            subtitle = "候选、退格、回车、表情",
            targetKey = "ifb_handwriting_pen_bar",
            keywords = "手写 手寫 工具栏 工具条 悬浮 手写笔 触控笔 toolbar stylus sx gjt"
        ),
        SearchableSettingItem(
            id = "handwriting_gestures",
            category = SettingsCategory.Handwriting,
            sectionTitle = "手写笔",
            title = "笔势怎么画",
            subtitle = "图示和试写框",
            targetKey = "ifb_handwriting_gestures",
            keywords = "手写 手寫 手势 教程 帮助 手写笔 触控笔 gesture stylus sx bs"
        ),
        SearchableSettingItem(
            id = "common_offline_voice_model",
            category = SettingsCategory.Voice,
            sectionTitle = "离线识别",
            title = "离线语音",
            subtitle = "不联网也能说话打字，中英文混着说也行",
            targetKey = "ifb_offline_voice_status",
            keywords = "离线语音 模型 下载 sherpa onnx asr voice lxyy yy"
        ),
        SearchableSettingItem(
            id = "common_offline_voice_pref",
            category = SettingsCategory.Voice,
            sectionTitle = "离线识别",
            title = "语音输入优先用离线识别",
            subtitle = "关掉后改用手机系统的识别",
            targetKey = OfflineVoiceModel.PREF_ENABLED,
            keywords = "离线语音 优先离线 本地识别 offline voice lxyy"
        ),
        SearchableSettingItem(
            id = "voice_show_scheme",
            category = SettingsCategory.Voice,
            sectionTitle = "语音输入时",
            title = "说话时显示当前方案",
            subtitle = "菜单栏上的小标签，写着在用哪种识别",
            targetKey = "ifb_voice_show_scheme",
            keywords = "语音 方案 标签 离线 精准 显示 隐藏 状态栏 fa yy"
        ),
        SearchableSettingItem(
            id = "voice_precise",
            category = SettingsCategory.Voice,
            sectionTitle = "离线识别",
            title = "精准识别",
            subtitle = "每说完一句，整句再听一遍改准",
            targetKey = "ifb_voice_precise_status",
            keywords = "精准 准确率 识别不准 语音 中英混说 模型 下载 precise accuracy jzsb yy"
        ),
        SearchableSettingItem(
            id = "voice_hotwords",
            category = SettingsCategory.Voice,
            sectionTitle = "离线识别",
            title = "认识你常用的词",
            subtitle = "打字时学到的人名、术语，说话时也更容易认对",
            targetKey = "ifb_voice_hotwords",
            keywords = "热词 人名 术语 语音 学习 常用词 hotwords rc yy"
        ),
        SearchableSettingItem(
            id = "voice_doubao",
            category = SettingsCategory.Voice,
            sectionTitle = "豆包语音（可以不用）",
            title = "豆包密钥",
            subtitle = "用自己的火山引擎密钥，联网识别更准",
            targetKey = "ifb_voice_doubao_key",
            keywords = "豆包 火山引擎 字节 联网 语音 识别 密钥 API key doubao volcengine db yy"
        ),
        SearchableSettingItem(
            id = "voice_ai",
            category = SettingsCategory.Voice,
            sectionTitle = "AI（可以不用）",
            title = "让 AI 改准",
            subtitle = "说完一句后，用自己的 AI 接口改错字或听录音",
            targetKey = "ifb_voice_ai",
            keywords = "AI 语音 改错 润色 云端 识别 whisper sensevoice yy"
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

        SearchableSettingItem(
            id = "keys_swipe_actions",
            category = SettingsCategory.Gestures,
            sectionTitle = "按键滑动",
            title = "按键上滑 / 下滑",
            subtitle = "往哪边滑、滑多远，给字母键、删除键、逗号键等指定滑动时做什么",
            targetKey = "ifb_keys_swipe_actions",
            keywords = "下滑 滑动 手势 自定义 快捷 全选 复制 粘贴 撤销 swipe gesture xh zdy ss"
        ),
        SearchableSettingItem(
            id = "lang_punct_english",
            category = SettingsCategory.Languages,
            sectionTitle = "标点",
            title = "打中文时用英文标点",
            subtitle = "逗号、句号等打出来是英文的",
            targetKey = "ifb_punct_english",
            keywords = "标点 英文标点 中文标点 逗号 句号 半角 punctuation bd ywbd dh jh"
        ),
        SearchableSettingItem(
            id = "keys_auto_pair",
            category = SettingsCategory.Languages,
            sectionTitle = "标点",
            title = "成对符号自动补全",
            subtitle = "打左括号、左引号时补上右边的，光标停在中间",
            targetKey = "ifb_auto_pair",
            keywords = "括号 引号 书名号 成对 配对 补全 标点 符号 光标 pair bracket quote kh yh cdfh"
        ),
        SearchableSettingItem(
            id = "keys_auto_space",
            category = SettingsCategory.Languages,
            sectionTitle = "英文",
            title = "英文模式下「.」「,」后自动加空格",
            subtitle = "句点、逗号后自动补空格，小数与网址不受影响",
            targetKey = "auto_space_after_period",
            keywords = "空格 英文 句点 逗号 智能空格 autospace space period kg zdkg"
        ),
        SearchableSettingItem(
            id = "keys_en_autocorrect",
            category = SettingsCategory.Languages,
            sectionTitle = "英文",
            title = "英文拼写自动更正",
            subtitle = "仅英文：按空格自动纠错，退格可撤销",
            targetKey = "gb_auto_correct",
            keywords = "英文 拼写 更正 纠错 autocorrect spell ywjc"
        ),
        SearchableSettingItem(
            id = "keys_en_autocap",
            category = SettingsCategory.Languages,
            sectionTitle = "英文",
            title = "英文句首自动大写",
            subtitle = "仅英文：在句首自动切换为大写",
            targetKey = "gb_auto_capitalize",
            keywords = "大写 句首 英文 自动大写 autocapitalize capitalize zddx dx"
        ),
        SearchableSettingItem(
            id = "keys_en_double_space",
            category = SettingsCategory.Languages,
            sectionTitle = "英文",
            title = "连按两下空格输入句号",
            subtitle = "仅英文：双击空格自动输入句号和空格",
            targetKey = "gb_double_space_period",
            keywords = "双击空格 句号 空格 double space period sjkg"
        ),
        SearchableSettingItem(
            id = "keys_lang_switch_show",
            category = SettingsCategory.Languages,
            sectionTitle = "切换语言",
            title = "显示语言切换键",
            subtitle = "在空格左侧显示地球 / 中英切换键",
            targetKey = "show_lang_switch_key",
            keywords = "地球键 语言键 中英切换 切换键 隐藏地球键 空格加宽 language switch globe zyqhj dqj"
        ),
        SearchableSettingItem(
            id = "lang_key_words",
            category = SettingsCategory.Languages,
            sectionTitle = "切换语言",
            title = "地球键显示「中/英」",
            subtitle = "看一眼就知道现在是中文还是英文",
            targetKey = "ifb_lang_key_words",
            keywords = "中英 地球键 切换键 状态 文字 zy dqj"
        ),
        SearchableSettingItem(
            id = "lang_key_right",
            category = SettingsCategory.Languages,
            sectionTitle = "切换语言",
            title = "地球键放到右边",
            subtitle = "放在句号和回车中间",
            targetKey = "ifb_lang_key_right",
            keywords = "中英 地球键 切换键 右边 位置 zy dqj yb"
        ),
        SearchableSettingItem(
            id = "keys_lang_switch_behavior",
            category = SettingsCategory.Languages,
            sectionTitle = "切换语言",
            title = "语言切换键行为",
            subtitle = "自定义点击地球键时的切换动作",
            targetKey = "lang_switch_key_behavior",
            keywords = "中英文 地球键 切换键 行为 下一个输入法 language behavior qhj"
        ),
        SearchableSettingItem(
            id = "keys_glide_learn",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "记住滑错的词",
            subtitle = "滑错后改成想要的词，下次先出它",
            targetKey = "ifb_glide_learn",
            keywords = "滑行 学习 记住 纠正 个人习惯 glide learn hx xx"
        ),
        SearchableSettingItem(
            id = "keys_glide_learn_clear",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "清空滑行学习记录",
            subtitle = "不影响点按打字学到的词",
            targetKey = "ifb_glide_learn_clear",
            keywords = "滑行 学习 清空 重置 删除 glide clear reset qk"
        ),
        SearchableSettingItem(
            id = "keys_candidate_bar_scroll",
            category = SettingsCategory.Gestures,
            sectionTitle = "候选词",
            title = "左右拖动候选栏",
            subtitle = "在候选词那一行左右拖，看后面的词",
            targetKey = "ifb_candidate_bar_scroll",
            keywords = "候选词 滑动 滚动 拖动 左右 候选栏 更多 candidate scroll hxc"
        ),
        SearchableSettingItem(
            id = "keys_candidate_pull",
            category = SettingsCategory.Gestures,
            sectionTitle = "候选词",
            title = "候选栏下滑",
            subtitle = "展开候选词列表，或收起键盘",
            targetKey = "ifb_candidate_pull",
            keywords = "候选词 下滑 下拉 展开 列表 收起键盘 iphone candidate expand pull xl"
        ),
        SearchableSettingItem(
            id = "keys_candidate_slide",
            category = SettingsCategory.Gestures,
            sectionTitle = "候选词",
            title = "左右滑动选候选词",
            subtitle = "打字时在空格或键盘上滑动，松手上屏",
            targetKey = "ifb_candidate_slide",
            keywords = "滑动选词 滑行选词 候选词 选字 空格 键盘区 candidate slide hdxc"
        ),
        SearchableSettingItem(
            id = "keys_space_swipe",
            category = SettingsCategory.Gestures,
            sectionTitle = "空格键",
            title = "在空格键上滑动移动光标",
            subtitle = "在空格键上左右划动控制文本光标",
            targetKey = "space_swipe_move_cursor",
            keywords = "光标 空格 滑动 移动光标 cursor space swipe gb kg"
        ),
        SearchableSettingItem(
            id = "keys_space_long_press",
            category = SettingsCategory.Gestures,
            sectionTitle = "空格键",
            title = "长按空格键行为",
            subtitle = "移动光标、语音输入或切换输入法",
            targetKey = "space_long_press_behavior",
            keywords = "长按空格 语音 说话 voice 输入法选择 中英切换 space long press cakg"
        ),
        SearchableSettingItem(
            id = "keys_voice_hold_keep",
            category = SettingsCategory.Gestures,
            sectionTitle = "空格键",
            title = "松开空格后接着听",
            subtitle = "长按空格是语音输入时，松手停不停",
            targetKey = "ifb_voice_hold_keep",
            keywords = "长按空格 语音 按住说话 松开 停止 对讲 取消 hold to talk azsh yy"
        ),
        SearchableSettingItem(
            id = "keys_swipe_symbol",
            category = SettingsCategory.Gestures,
            sectionTitle = "按键滑动",
            title = "往哪个方向滑",
            subtitle = "字母键上滑、下滑，或两边都能滑",
            targetKey = "ifb_keys_swipe_actions",
            keywords = "上滑 下滑 划动 符号 副标 数字 swipe symbol sh xh fh"
        ),
        SearchableSettingItem(
            id = "keys_long_press_delay",
            category = SettingsCategory.Keys,
            sectionTitle = "按键",
            title = "长按延迟",
            subtitle = "调节按住多久触发长按弹出字符（100~700 ms）",
            targetKey = "keyboard_long_press_delay",
            keywords = "长按 时间 延迟 毫秒 delay long press cayc"
        ),
        SearchableSettingItem(
            id = "keys_expand_area",
            category = SettingsCategory.Keys,
            sectionTitle = "防误触",
            title = "边缘空白并入边缘按键",
            subtitle = "把每行两端的空白热区算进最边缘的按键",
            targetKey = "expand_keypress_area",
            keywords = "边缘 误触 热区 按键区域 expand area by"
        ),
        SearchableSettingItem(
            id = "keys_glide",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "滑行输入",
            subtitle = "划过字母连词输入（支持全拼、小鹤双拼与英文）",
            targetKey = "glide_typing",
            keywords = "滑行 滑动输入 连词 手势打字 glide swipe typing hx hxsr huaxing"
        ),
        SearchableSettingItem(
            id = "keys_glide_delete_word",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "退格删掉整个滑行词",
            subtitle = "滑错了按一次退格就全删掉",
            targetKey = "ifb_glide_delete_word",
            keywords = "滑行 退格 删除 撤销 整词 glide delete backspace undo tg sc"
        ),
        SearchableSettingItem(
            id = "keys_glide_trail",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "显示滑行轨迹",
            subtitle = "滑行输入时显示渐隐轨迹线",
            targetKey = "glide_typing_trail",
            keywords = "轨迹 拖尾 滑行 线条 trail glide gj"
        ),
        SearchableSettingItem(
            id = "keys_english_layout",
            category = SettingsCategory.Languages,
            sectionTitle = "语言和键盘",
            title = "英文键盘布局",
            subtitle = "Dvorak、Colemak、ClearFlow 等，想用哪种加哪种，可以同时加好几种",
            targetKey = "ifb_keyboard_store",
            keywords = "布局 键位 英文 英语 英式 滑行 clearflow kasroz qwerty dvorak colemak workman layout yw bj"
        ),
        SearchableSettingItem(
            id = "keys_quick_actions",
            category = SettingsCategory.Toolbar,
            sectionTitle = "菜单栏",
            title = "调整菜单栏和磁贴",
            subtitle = "放哪些按钮、什么顺序，不用的可以隐藏",
            targetKey = "ifb_quick_actions",
            keywords = "磁贴 菜单栏 工具栏 按钮 图标 顺序 排序 隐藏 自定义 编辑 简繁 tile toolbar ct cdl"
        ),
        SearchableSettingItem(
            id = "keys_expand_toolbar",
            category = SettingsCategory.Toolbar,
            sectionTitle = "菜单栏",
            title = "默认展开工具栏",
            subtitle = "空闲时始终在键盘顶部显示工具栏",
            targetKey = "expand_toolbar_by_default",
            keywords = "工具栏 顶部栏 展开 toolbar gjl"
        ),
        SearchableSettingItem(
            id = "keys_panel_back_right",
            category = SettingsCategory.Toolbar,
            sectionTitle = "面板",
            title = "面板返回键放在右边",
            subtitle = "剪贴板、文本编辑、表情等面板顶上的返回键放到右边",
            targetKey = "ifb_panel_back_right",
            keywords = "返回 返回键 面板 剪贴板 文本编辑 表情 符号 右边 右手 back fh fhj mb"
        ),
        SearchableSettingItem(
            id = "keys_remember_number_pad",
            category = SettingsCategory.Toolbar,
            sectionTitle = "面板",
            title = "记住上次用的数字键盘",
            subtitle = "按 ?123 时打开上次用的符号页或九宫格数字",
            targetKey = "ifb_remember_number_pad",
            keywords = "数字 数字键盘 九宫格 小键盘 符号 ?123 记住 记忆 上次 gboard sz szjp jg"
        ),
        SearchableSettingItem(
            id = "keys_num_row_password",
            category = SettingsCategory.Autofill,
            sectionTitle = "密码框",
            title = "密码框工具栏显示数字行",
            subtitle = "输入密码时在工具栏位置展示一排数字键",
            targetKey = "toolbar_num_row_on_password",
            keywords = "密码 数字行 工具栏 password number row mm szh"
        ),
        SearchableSettingItem(
            id = "keys_inline_suggestions",
            category = SettingsCategory.Autofill,
            sectionTitle = "自动填充",
            title = "内联自动填充建议",
            subtitle = "允许密码管理器在键盘顶部显示账号建议",
            targetKey = "inline_suggestions",
            keywords = "自动填充 密码管理器 建议 bitwarden autofill inline suggestions zdtc"
        ),
        SearchableSettingItem(
            id = "keys_inline_suggestions_compact",
            category = SettingsCategory.Autofill,
            sectionTitle = "自动填充",
            title = "把自动填充缩成一个图标",
            subtitle = "不占满菜单栏，点图标才展开账号建议",
            targetKey = "ifb_inline_suggestions_compact",
            keywords = "自动填充 密码管理器 图标 缩小 钥匙 autofill compact icon zdtc tb sx"
        ),
        SearchableSettingItem(
            id = "keys_inline_suggestions_place",
            category = SettingsCategory.Autofill,
            sectionTitle = "自动填充",
            title = "自动填充图标顶替哪个按钮",
            subtitle = "语音键，或语音键左边第一个按钮",
            targetKey = "ifb_inline_suggestions_place",
            keywords = "自动填充 密码管理器 图标 位置 语音 麦克风 替换 顶替 autofill place voice zdtc wz yy"
        ),
        SearchableSettingItem(
            id = "keys_reset_on_focus",
            category = SettingsCategory.Toolbar,
            sectionTitle = "面板",
            title = "切换输入框时重置到字母键盘",
            subtitle = "切到其他输入框时自动回到字母主键盘",
            targetKey = "reset_keyboard_on_focus_change",
            keywords = "重置 字母键盘 切换输入框 焦点 reset focus cz"
        ),
        SearchableSettingItem(
            id = "keys_popup",
            category = SettingsCategory.Feedback,
            sectionTitle = "按键气泡",
            title = "按键时弹出字符气泡",
            subtitle = "按下按键时在上方弹出放大的字符气泡预览",
            targetKey = "popup_on_key_press",
            keywords = "气泡 放大 预览 弹出 popup qp"
        ),
        SearchableSettingItem(
            id = "keys_caps_separator",
            category = SettingsCategory.Keys,
            sectionTitle = "按键",
            title = "打拼音时大写键变成「分词」",
            subtitle = "全拼打字途中先当分词键用",
            targetKey = "ifb_caps_separator",
            keywords = "分词 隔音 大写 shift 拼音 separator fc"
        ),
        SearchableSettingItem(
            id = "tablet_split_twins",
            category = SettingsCategory.Tablet,
            sectionTitle = "左右分体键盘",
            title = "分开后两边都有 G 和 V",
            subtitle = "哪只手都按得到",
            targetKey = "ifb_split_twins",
            keywords = "平板 分体 重复 gboard split pb"
        ),
        SearchableSettingItem(
            id = "clip_sync_here",
            category = SettingsCategory.Clipboard,
            sectionTitle = "和其他设备同步",
            title = "剪贴板同步",
            subtitle = "复制的文字和图片与其他设备互通",
            targetKey = "ifb_clip_sync_here",
            keywords = "剪贴板 同步 开关 clipboard sync jtb tb"
        ),
        SearchableSettingItem(
            id = "keys_uppercase",
            category = SettingsCategory.Keys,
            sectionTitle = "按键",
            title = "键帽始终显示大写字母",
            subtitle = "键帽固定显示大写，实际输入仍遵循大小写状态",
            targetKey = "keep_keyboard_letters_uppercase",
            keywords = "大写 键帽 字母 uppercase caps dx jm"
        ),
        SearchableSettingItem(
            id = "keys_floating",
            category = SettingsCategory.Toolbar,
            sectionTitle = "键盘形态",
            title = "悬浮键盘",
            subtitle = "将虚拟键盘切换为可自由拖动的悬浮窗口",
            targetKey = "floating_keyboard",
            keywords = "悬浮 浮动 单手 拖动 floating keyboard xf xfjp ds"
        ),
        SearchableSettingItem(
            id = "floating_opacity",
            category = SettingsCategory.Toolbar,
            sectionTitle = "键盘形态",
            title = "悬浮键盘的不透明度",
            subtitle = "悬浮时能透出后面的内容",
            targetKey = "ifb_floating_opacity",
            keywords = "悬浮 透明 半透明 不透明度 opacity xf tm btm"
        ),
        SearchableSettingItem(
            id = "landscape_floating",
            category = SettingsCategory.Toolbar,
            sectionTitle = "键盘形态",
            title = "横屏自动悬浮",
            subtitle = "横过来就变成悬浮的小窗口，少挡画面",
            targetKey = "ifb_landscape_floating",
            keywords = "横屏 悬浮 游戏 弹幕 视频 landscape floating hp xf yx dm"
        ),
        SearchableSettingItem(
            id = "landscape_floating_remember",
            category = SettingsCategory.Toolbar,
            sectionTitle = "键盘形态",
            title = "记住上次横屏的样子",
            subtitle = "上次是悬浮还是停靠，这次还那样",
            targetKey = "ifb_landscape_floating_remember",
            keywords = "横屏 悬浮 记忆 记住 停靠 landscape hp jz"
        ),
        SearchableSettingItem(
            id = "split_symbol",
            category = SettingsCategory.Keys,
            sectionTitle = "最下面一排",
            title = "符号和数字分成两个键",
            subtitle = "「?123」变成「符」和「123」",
            targetKey = "ifb_split_symbol_key",
            keywords = "符号 数字 九宫格 分开 拆开 ?123 fh sz fk"
        ),
        SearchableSettingItem(
            id = "return_long_press",
            category = SettingsCategory.Keys,
            sectionTitle = "最下面一排",
            title = "长按回车",
            subtitle = "换行，或开关悬浮键盘",
            targetKey = "ifb_return_long_press",
            keywords = "回车 换行 长按 发送 悬浮 enter return newline hc hh"
        ),
        SearchableSettingItem(
            id = "keys_haptic_press",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "按键振动反馈",
            subtitle = "按下按键时提供触感振动，支持跟随系统或自定义",
            targetKey = "haptic_on_keypress",
            keywords = "震动 振动 触感 马达 反馈 haptic vibrate zd cg zhendong"
        ),
        SearchableSettingItem(
            id = "keys_haptic_style",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "振动手感",
            subtitle = "轻柔、清脆、厚实，或自己定时长和力度",
            targetKey = "ifb_haptic_style",
            keywords = "震动 振动 手感 太强 太重 轻 清脆 马达 触感 haptic zdsg shougan"
        ),
        SearchableSettingItem(
            id = "keys_haptic_strength",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "振动强度",
            subtitle = "拖动时会振一下，按手感调",
            targetKey = "ifb_haptic_strength",
            keywords = "震动 振动 强度 力度 太强 太弱 轻重 haptic strength zdqd"
        ),
        SearchableSettingItem(
            id = "keys_haptic_up",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "松手时二次轻振",
            subtitle = "手指抬起离开按键时额外轻振一次",
            targetKey = "haptic_on_keyup",
            keywords = "松手 抬起 震动 振动 回弹 keyup haptic"
        ),
        SearchableSettingItem(
            id = "keys_haptic_repeat",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "连续操作步进振动",
            subtitle = "长按退格连续删除、滑移光标时每步振动",
            targetKey = "haptic_on_repeat",
            keywords = "退格 连续 步进 震动 振动 repeat haptic"
        ),
        SearchableSettingItem(
            id = "keys_vibe_ms",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "按键振动时长",
            subtitle = "分别调节点击与长按时的振动持续毫秒数",
            targetKey = "button_vibration_press_milliseconds",
            keywords = "震动时长 振动时长 毫秒 vibration duration ms zdsc"
        ),
        SearchableSettingItem(
            id = "keys_vibe_amp",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "按键振动强度",
            subtitle = "分别调节点击与长按时的马达振幅力度",
            targetKey = "button_vibration_press_amplitude",
            keywords = "震动强度 振动强度 触感强度 力度 振幅 amplitude intensity zdqd"
        ),
        SearchableSettingItem(
            id = "keys_sound",
            category = SettingsCategory.Feedback,
            sectionTitle = "按键音",
            title = "按键音",
            subtitle = "按下按键时播放按键提示音",
            targetKey = "sound_on_keypress",
            keywords = "声音 音效 按键音 sound audio sy yx ajy"
        ),
        SearchableSettingItem(
            id = "keys_sound_vol",
            category = SettingsCategory.Feedback,
            sectionTitle = "按键音",
            title = "按键音量",
            subtitle = "调节按键提示音的音量大小",
            targetKey = "button_sound_volume",
            keywords = "音量 声音 音效 volume sound yl"
        ),
        SearchableSettingItem(
            id = "keys_global_hotkey",
            category = SettingsCategory.Physical,
            sectionTitle = "快捷键",
            title = "全局选项与实体键盘快捷键",
            subtitle = "配置外接键盘的翻页、中英切换快捷键与默认状态",
            targetKey = "ifb_keys_global_config",
            keywords = "快捷键 实体键盘 全局选项 翻页 ctrl shift tab hotkey global kjj stjp"
        ),

        SearchableSettingItem(
            id = "cand_horizontal",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "横向候选栏样式",
            subtitle = "控制候选词在顶部候选条中的排布方式",
            targetKey = "horizontal_candidate_style",
            keywords = "候选栏 横向 候选条 排列 candidate horizontal hx hxl"
        ),
        SearchableSettingItem(
            id = "cand_show_pinyin",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "候选词后面显示拼音",
            subtitle = "默认关闭；打开后九键等方案会在候选词后面写上拼音",
            targetKey = "ifb_candidate_show_pinyin",
            keywords = "拼音 注释 提示 候选 九键 隐藏 comment pinyin hxpy pyzs"
        ),
        SearchableSettingItem(
            id = "cand_preedit_inline",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "拼音写在输入框里",
            subtitle = "正在打的拼音直接写在光标处，键盘上边不再单独显示一条",
            targetKey = "ifb_preedit_inline",
            keywords = "内嵌 嵌入 预编辑 拼音 编码 输入框 光标 inline preedit nq qr pyxs"
        ),
        SearchableSettingItem(
            id = "cand_expanded_style",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "展开候选样式",
            subtitle = "点开候选栏右侧箭头后更多候选词的布局样式",
            targetKey = "expanded_candidate_style",
            keywords = "展开候选 多行候选 布局 样式 expanded candidate zkhx"
        ),
        SearchableSettingItem(
            id = "cand_grid_span",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "展开候选网格列数（竖屏 / 横屏）",
            subtitle = "调整展开多行候选词网格时的每行列数",
            targetKey = "expanded_candidate_grid_span_count_portrait",
            keywords = "候选 网格 列数 竖屏 横屏 展开 candidate grid span hx wg"
        ),
        SearchableSettingItem(
            id = "cand_touch_model",
            category = SettingsCategory.Keys,
            sectionTitle = "防误触",
            title = "触摸习惯（邻键纠错）",
            subtitle = "查看或重置拼音打字落点偏移自动学习模型",
            targetKey = "ifb_touch_model",
            keywords = "邻键纠错 拼写纠错 纠错 容错 落点 触摸习惯 typo correction jc cmxg"
        ),
        SearchableSettingItem(
            id = "cand_rime_fuzzy",
            category = SettingsCategory.Languages,
            sectionTitle = "中文",
            title = "模糊音",
            subtitle = "分不清平翘舌（z / zh）、前后鼻音（in / ing）或 n / l 时打开",
            targetKey = "ifb_cand_rime_fuzzy",
            keywords = "模糊音 平翘舌 前后鼻音 zh ch sh z c s n l f h r l an ang en eng in ing 双拼 全拼 fuzzy mhy mohuyin pqs qhby"
        ),
        SearchableSettingItem(
            id = "cand_win_mode",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "显示悬浮候选窗口",
            subtitle = "连接实体键盘时控制是否显示悬浮候选窗",
            targetKey = "show_candidates_window",
            keywords = "悬浮候选窗 实体键盘 候选窗口 floating candidates xfhxc hxc"
        ),
        SearchableSettingItem(
            id = "cand_win_orientation",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "悬浮候选窗排列方向",
            subtitle = "设置实体键盘候选窗横向或纵向排布",
            targetKey = "candidates_window_orientation",
            keywords = "候选窗 方向 横排 竖排 orientation hxc"
        ),
        SearchableSettingItem(
            id = "cand_win_min_width",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "悬浮候选窗最小宽度",
            subtitle = "调整实体键盘悬浮候选窗的最小宽度",
            targetKey = "candidates_window_min_width",
            keywords = "候选窗 宽度 最小宽度 width"
        ),
        SearchableSettingItem(
            id = "cand_win_padding",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "悬浮候选窗内边距",
            subtitle = "调整实体键盘悬浮候选窗的四周内边距",
            targetKey = "candidates_window_padding",
            keywords = "候选窗 内边距 间距 padding"
        ),
        SearchableSettingItem(
            id = "cand_win_font_size",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "悬浮候选窗字号",
            subtitle = "调整实体键盘候选词字体大小",
            targetKey = "candidates_window_font_size",
            keywords = "候选字号 字体大小 候选窗 font size zh ztdx"
        ),
        SearchableSettingItem(
            id = "cand_win_radius",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "悬浮候选窗圆角",
            subtitle = "调整实体键盘悬浮候选窗的圆角半径",
            targetKey = "candidates_window_radius",
            keywords = "候选窗 圆角 半径 radius yj"
        ),
        SearchableSettingItem(
            id = "cand_win_item_pad",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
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

        SearchableSettingItem(
            id = "look_theme_gallery",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘皮肤",
            title = "皮肤",
            subtitle = "换皮肤、用自己的图片做皮肤，点加号可以导入和导出",
            targetKey = "ifb_look_theme_gallery",
            keywords = "皮肤 主题 导入 导出 分享 import export 配色 颜色 种子色 背景 图片 自定义主题 monet 陶土 暖橙 theme skin color pf zt ps ys pifu zhuti"
        ),
        SearchableSettingItem(
            id = "look_follow_dark",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘皮肤",
            title = "跟随系统深浅色模式",
            subtitle = "系统切换深色或浅色外观时自动切换键盘主题",
            targetKey = "follow_system_dark_mode",
            keywords = "深色 浅色 暗黑 夜间 模式 跟随系统 dark light night ss qs ah"
        ),
        SearchableSettingItem(
            id = "look_light_theme",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘皮肤",
            title = "浅色时用的皮肤",
            subtitle = "指定手机处于浅色外观时使用的键盘皮肤",
            targetKey = "ifb_look_theme_gallery",
            keywords = "浅色 主题 皮肤 白天 light theme qs pf"
        ),
        SearchableSettingItem(
            id = "look_dark_theme",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘皮肤",
            title = "深色时用的皮肤",
            subtitle = "指定手机处于深色外观时使用的键盘皮肤",
            targetKey = "ifb_look_theme_gallery",
            keywords = "深色 主题 皮肤 暗黑 夜间 dark theme ss pf"
        ),
        SearchableSettingItem(
            id = "look_kb_resize_drag",
            category = SettingsCategory.Size,
            sectionTitle = "高度",
            title = "拖动调整键盘大小",
            subtitle = "弹出键盘，拖着边改大小",
            targetKey = "ifb_resize_drag",
            keywords = "拖动 高度 大小 调整 预览 键盘大小 resize drag height td gd dx"
        ),
        SearchableSettingItem(
            id = "look_kb_height",
            category = SettingsCategory.Size,
            sectionTitle = "高度",
            title = "键盘高度（竖屏 / 横屏）",
            subtitle = "分别调节竖屏与横屏时的虚拟键盘高度",
            targetKey = "keyboard_height_percent",
            keywords = "高度 尺寸 大小 缩放 键盘高度 height size gd cc"
        ),
        SearchableSettingItem(
            id = "look_kb_height_base",
            category = SettingsCategory.Size,
            sectionTitle = "高度",
            title = "键盘高度计算基准",
            subtitle = "选择固定高度（对齐 Gboard）或按屏幕高度比例计算",
            targetKey = "keyboard_height_percent_base",
            keywords = "高度 基准 gboard 屏幕比例 height base gd"
        ),
        SearchableSettingItem(
            id = "look_kb_side_pad",
            category = SettingsCategory.Size,
            sectionTitle = "留白",
            title = "键盘左右边距",
            subtitle = "调节键盘两侧与屏幕边缘之间的留白",
            targetKey = "keyboard_side_padding",
            keywords = "边距 左右 留白 宽度 padding side bj"
        ),
        SearchableSettingItem(
            id = "look_kb_bottom_pad",
            category = SettingsCategory.Size,
            sectionTitle = "留白",
            title = "键盘底部边距",
            subtitle = "调节键盘底部与屏幕下边缘的距离",
            targetKey = "keyboard_bottom_padding",
            keywords = "底部 边距 抬高 留白 bottom padding bj"
        ),
        SearchableSettingItem(
            id = "look_key_border",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "边框与间距",
            title = "按键边框",
            subtitle = "按键显示为独立圆角块或隐藏底色",
            targetKey = "key_border",
            keywords = "边框 底色 gboard 键帽 key border bk"
        ),
        SearchableSettingItem(
            id = "look_key_border_stroke",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "边框与间距",
            title = "按键边缘细描边",
            subtitle = "开启按键边框时在键帽边缘加一圈细描边",
            targetKey = "key_border_stroke",
            keywords = "描边 边框 线条 stroke mb"
        ),
        SearchableSettingItem(
            id = "look_follow_host",
            category = SettingsCategory.Appearance,
            sectionTitle = "跟随应用",
            title = "键盘颜色跟随应用",
            subtitle = "按正在输入的应用自动选深浅和底色",
            targetKey = "ifb_follow_host_appearance",
            keywords = "取色 跟随应用 深色 浅色 背景 颜色 协调 qs gsyy"
        ),
        SearchableSettingItem(
            id = "look_keep_key_color",
            category = SettingsCategory.Appearance,
            sectionTitle = "跟随应用",
            title = "功能键保留主题色",
            subtitle = "关掉后功能键和回车键也用页面的色调",
            targetKey = "ifb_keep_key_color",
            keywords = "主题色 按键也跟随应用 保留 功能键 回车 取色 跟随应用 颜色 zts"
        ),
        SearchableSettingItem(
            id = "look_panel_corners",
            category = SettingsCategory.Appearance,
            sectionTitle = "面板质感",
            title = "键盘顶部圆角",
            subtitle = "键盘上面两个角是圆的还是直的",
            targetKey = "ifb_panel_corners",
            keywords = "圆角 直角 面板 顶部 边缘 外观 dbyj yj"
        ),
        SearchableSettingItem(
            id = "look_border_beam",
            category = SettingsCategory.Appearance,
            sectionTitle = "流光和动画",
            title = "边框流光",
            subtitle = "键盘边缘走一圈淡淡的光，什么时候亮、多亮、什么颜色都能选",
            targetKey = "ifb_border_beam",
            keywords = "流光 跑马灯 边框 发光 光效 动画 边缘 bklg pmd"
        ),
        SearchableSettingItem(
            id = "look_exact_color",
            category = SettingsCategory.Appearance,
            sectionTitle = "跟随应用",
            title = "精确取色",
            subtitle = "键盘带一点应用的颜色，边缘和页面接得上，需要无障碍权限",
            targetKey = "ifb_exact_color",
            keywords = "取色 吸色 颜色 背景 无障碍 截屏 协调 jqqs qs"
        ),
        SearchableSettingItem(
            id = "look_glass_effect",
            category = SettingsCategory.Appearance,
            sectionTitle = "面板质感",
            title = "液态玻璃效果",
            subtitle = "键盘背景与长按弹窗采用模糊半透明液态玻璃质感",
            targetKey = "ifb_glass_effect",
            keywords = "液态玻璃 毛玻璃 模糊 透明 glass blur ytbl bl"
        ),
        SearchableSettingItem(
            id = "look_key_text_scale",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "按键上的字",
            title = "字母大小",
            subtitle = "按键上的字放大或缩小，不改键盘高度",
            targetKey = "ifb_key_text_scale",
            keywords = "字号 字体大小 字母 大小 放大 缩小 zmdx zh ztdx"
        ),
        SearchableSettingItem(
            id = "look_key_font",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "按键上的字",
            title = "字母字体",
            subtitle = "用自带的圆润字体，或跟随系统的字体和粗细",
            targetKey = "ifb_key_font",
            keywords = "字体 粗细 字重 加粗 系统字体 font weight zt cx jc"
        ),
        SearchableSettingItem(
            id = "look_key_margin_h",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "边框与间距",
            title = "按键水平间距",
            subtitle = "调节相邻按键之间的左右缝隙",
            targetKey = "key_horizontal_margin",
            keywords = "按键间距 水平 左右 缝隙 horizontal margin jj"
        ),
        SearchableSettingItem(
            id = "look_key_margin_v",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "边框与间距",
            title = "按键垂直间距",
            subtitle = "调节相邻行按键之间的上下缝隙",
            targetKey = "key_vertical_margin",
            keywords = "按键间距 垂直 上下 缝隙 vertical margin jj"
        ),
        SearchableSettingItem(
            id = "look_letter_key_shape",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "形状",
            title = "字母键盘按键形状",
            subtitle = "圆角（Gboard 样式）、方角、大圆角，或自定义",
            targetKey = "ifb_letter_key_shape",
            keywords = "形状 预设 样式 圆角 方角 直角 大圆角 胶囊 26键 字母 按键 xz ys fj yj"
        ),
        SearchableSettingItem(
            id = "look_grid_key_shape",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "形状",
            title = "九键和九宫格数字按键形状",
            subtitle = "默认方角，可换成圆角或大圆角",
            targetKey = "ifb_grid_key_shape",
            keywords = "九键 九宫格 数字 形状 预设 方角 圆角 大圆角 t9 jj xz fj yj"
        ),
        SearchableSettingItem(
            id = "look_key_radius",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "形状",
            title = "按键圆角大小",
            subtitle = "按键形状选「自定义」时调节圆角半径",
            targetKey = "key_radius",
            keywords = "圆角 半径 药丸 方形 方角 直角 key radius yj fj"
        ),
        SearchableSettingItem(
            id = "look_key_pill",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "形状",
            title = "回车和 ?123 用胶囊形",
            subtitle = "按键形状选「自定义」时生效",
            targetKey = "ifb_key_pill_shape",
            keywords = "胶囊 药丸 圆形 回车 方角 直角 圆角 pill jn fj"
        ),
        SearchableSettingItem(
            id = "look_text_edit_radius",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "面板圆角",
            title = "文本编辑按钮圆角",
            subtitle = "调节文本编辑面板中功能按钮的圆角大小",
            targetKey = "text_editing_button_radius",
            keywords = "文本编辑 圆角 按钮 radius yj"
        ),
        SearchableSettingItem(
            id = "look_clip_radius",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "面板圆角",
            title = "剪贴板条目圆角",
            subtitle = "调节键盘剪贴板卡片条目的圆角半径",
            targetKey = "clipboard_entry_radius",
            keywords = "剪贴板 圆角 卡片 clipboard radius yj"
        ),
        SearchableSettingItem(
            id = "look_punct_pos",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "角标与效果",
            title = "滑动的内容标在键上哪里",
            subtitle = "字母键上的小数字、小符号放在右上、底部，或不显示",
            targetKey = "punctuation_position",
            keywords = "标点位置 上滑 下滑 显示 角标 副标 数字 符号 提示 键帽 右上角 punctuation position fb sz"
        ),
        SearchableSettingItem(
            id = "look_navbar_bg",
            category = SettingsCategory.Appearance,
            sectionTitle = "面板质感",
            title = "系统导航栏背景",
            subtitle = "控制底部系统导航栏区域是否跟随键盘主题色",
            targetKey = "navbar_background",
            keywords = "导航栏 小白条 底部 背景 navbar dhl"
        ),
        SearchableSettingItem(
            id = "look_ripple",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "角标与效果",
            title = "按键水波纹",
            subtitle = "按下按键时显示水波纹涟漪动效",
            targetKey = "key_ripple_effect",
            keywords = "水波纹 波纹 涟漪 动画 动效 ripple sbw"
        ),
        SearchableSettingItem(
            id = "look_app_accent",
            category = SettingsCategory.Appearance,
            sectionTitle = "按钮和开关的颜色",
            title = "主色",
            subtitle = "按钮、开关和图标的颜色，可以动态取色或自己调",
            targetKey = "ifb_app_accent",
            keywords = "主色 强调色 主题色 颜色 壁纸 莫奈 动态取色 自定义 调色 取色器 色盘 accent color monet zs ztys"
        ),
        SearchableSettingItem(
            id = "look_accent_on_keyboard",
            category = SettingsCategory.Appearance,
            sectionTitle = "按钮和开关的颜色",
            title = "键盘也用这个颜色",
            subtitle = "键盘菜单里打开的磁贴和开关用主色",
            targetKey = "ifb_accent_on_keyboard",
            keywords = "磁贴 开启颜色 主色 强调色 菜单 面板 动态取色 tile accent ct"
        ),
        SearchableSettingItem(
            id = "look_disable_anim",
            category = SettingsCategory.Appearance,
            sectionTitle = "流光和动画",
            title = "关闭过渡动画",
            subtitle = "关闭键盘与设置里的动态过渡效果，更省电更跟手",
            targetKey = "disable_animation",
            keywords = "动画 省电 性能 过渡 关闭动画 animation dh"
        ),

        SearchableSettingItem(
            id = "sync_clip_toggle",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "剪贴板同步（手机 ⇄ 电脑）",
            subtitle = "局域网直连或经云端端到端加密同步文字、图片与文件",
            targetKey = "ifb_sync_clip_enabled",
            keywords = "剪贴板 同步 手机 电脑 跨设备 clipboard sync jtb tb jiantieban"
        ),
        SearchableSettingItem(
            id = "sync_master",
            category = SettingsCategory.Sync,
            sectionTitle = "同步",
            title = "启用同步",
            subtitle = "总开关，关掉后剪贴板、词库同步和文件传输都停",
            targetKey = Features.PREF_SYNC,
            keywords = "同步 总开关 关闭 开启 sync tb kg"
        ),
        SearchableSettingItem(
            id = "sync_method",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "更换同步方式",
            subtitle = "Cloudflare、WebDAV、OneDrive 或同一个 Wi-Fi",
            targetKey = SyncPlan.PREF_METHOD,
            keywords = "同步方式 主同步 cloudflare webdav onedrive 局域网 wifi 更换 tbfs"
        ),
        SearchableSettingItem(
            id = "sync_clip_pairing",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "配对码",
            subtitle = "几台设备用同一个配对码就能互通",
            targetKey = "ifb_clip_pairing",
            keywords = "配对 配对码 钥匙 指纹 加密 pairing code pd pdm"
        ),
        SearchableSettingItem(
            id = "sync_relay_url",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "Cloudflare 中转地址",
            subtitle = "不在同一个 Wi-Fi 也能马上同步",
            targetKey = ClipSync.PREF_RELAY_URL,
            keywords = "云中转 中转 cloudflare workers relay 外网 跨网络 实时 yzz zz"
        ),
        SearchableSettingItem(
            id = "sync_webdav_account",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "WebDAV 服务器和账号",
            subtitle = "Koofr、坚果云、Nextcloud、群晖或自己搭的服务器",
            targetKey = "ifb_webdav_user",
            keywords = "webdav koofr 坚果云 网盘 nextcloud 群晖 自建 服务器 地址 账号 密码 文件夹 jgy wp zh mm"
        ),
        SearchableSettingItem(
            id = "sync_webdav_test",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "测试 WebDAV 连接",
            subtitle = "检查账号密码对不对",
            targetKey = "ifb_webdav_test",
            keywords = "测试连接 验证 webdav test connection cslj"
        ),
        SearchableSettingItem(
            id = "sync_onedrive",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "OneDrive 账号",
            subtitle = "登录或退出微软账号",
            targetKey = "ifb_sync_onedrive",
            keywords = "onedrive 微软 云 跨网络 外网 中转 登录 microsoft"
        ),
        SearchableSettingItem(
            id = "sync_backup",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "备用同步",
            subtitle = "主同步连不上时改走这里",
            targetKey = SyncPlan.PREF_BACKUP,
            keywords = "备用 备份 同步 webdav onedrive backup bytb"
        ),
        SearchableSettingItem(
            id = "sync_auto",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "自动同步的时间",
            subtitle = "每隔多久一次，或每天固定几个时间",
            targetKey = SyncPlan.PREF_AUTO_INTERVAL,
            keywords = "自动同步 每日 每天 定时 间隔 次数 时间 auto sync daily zdtb"
        ),
        SearchableSettingItem(
            id = "sync_auto_wifi",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "只在 Wi-Fi 下自动同步",
            subtitle = "用流量时不自动同步词库和设置",
            targetKey = SyncPlan.PREF_AUTO_WIFI,
            keywords = "wifi 流量 自动同步 无线 ll"
        ),
        SearchableSettingItem(
            id = "keys_swipe_distance",
            category = SettingsCategory.Gestures,
            sectionTitle = "按键滑动",
            title = "要滑多远",
            subtitle = "在「按键上滑 / 下滑」里调，容易误触就选长一点",
            targetKey = "ifb_keys_swipe_actions",
            keywords = "下滑 距离 灵敏度 误触 swipe xh lmd"
        ),
        SearchableSettingItem(
            id = "keys_glide_sensitivity",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "滑行输入触发灵敏度",
            subtitle = "总是误触成滑行就调低",
            targetKey = "glide_sensitivity",
            keywords = "滑行 灵敏度 误触 glide hx lmd"
        ),
        SearchableSettingItem(
            id = "keys_smart_target",
            category = SettingsCategory.Keys,
            sectionTitle = "防误触",
            title = "盲打纠正",
            subtitle = "点在两个键中间时，猜你想按哪个键",
            targetKey = "ifb_smart_target",
            keywords = "盲打 误触 纠错 纠正 点错 猜键 智能 smart typo md wc"
        ),
        SearchableSettingItem(
            id = "adv_cloud_backup",
            category = SettingsCategory.Backup,
            sectionTitle = "备份与恢复",
            title = "备份到云端",
            subtitle = "存到同步用的云端，换手机时取回",
            targetKey = "ifb_adv_cloud_backup",
            keywords = "备份 云端 backup cloud bf"
        ),
        SearchableSettingItem(
            id = "adv_cloud_restore",
            category = SettingsCategory.Backup,
            sectionTitle = "备份与恢复",
            title = "从云端恢复",
            subtitle = "选一份以前的备份",
            targetKey = "ifb_adv_cloud_restore",
            keywords = "恢复 还原 云端 restore hf"
        ),
        SearchableSettingItem(
            id = "clip_keep",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "剪贴板记录保留多久",
            subtitle = "超过时间自动清理，已固定的除外",
            targetKey = "clipboard_keep",
            keywords = "剪贴板 保留 清理 过期 时间 天 jtb bl ql"
        ),
        SearchableSettingItem(
            id = "clip_panel_sync",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "键盘剪贴板里显示连接信息",
            subtitle = "在「剪贴板」标题旁看连着哪台设备",
            targetKey = ClipboardSyncBarState.PREF_SHOW_PANEL_SYNC,
            keywords = "剪贴板 同步 状态 面板 jtb tb"
        ),
        SearchableSettingItem(
            id = "tablet_cursor",
            category = SettingsCategory.Tablet,
            sectionTitle = "双指手势",
            title = "双指滑动移动光标",
            subtitle = "两根手指一起滑，或按住再滑",
            targetKey = "ifb_tablet_cursor_pad",
            keywords = "平板 双指 光标 触控板 ipad tablet cursor pb gb"
        ),
        SearchableSettingItem(
            id = "clip_sync_shots",
            category = SettingsCategory.Clipboard,
            sectionTitle = "和其他设备同步",
            title = "截图也同步",
            subtitle = "放进其他设备的剪贴板记录",
            targetKey = ClipSync.PREF_SHOTS,
            keywords = "截图 截屏 同步 电脑 screenshot jt jp"
        ),
        SearchableSettingItem(
            id = "clip_sync_save_images",
            category = SettingsCategory.Clipboard,
            sectionTitle = "和其他设备同步",
            title = "收到的图片存到相册",
            subtitle = "关着只放进剪贴板，不留在手机里",
            targetKey = ClipSync.PREF_SAVE_IMAGES,
            keywords = "图片 相册 保存 下载 同步 临时 电脑 album photo tp xc bc"
        ),
        SearchableSettingItem(
            id = "clip_sync_pins",
            category = SettingsCategory.Clipboard,
            sectionTitle = "和其他设备同步",
            title = "固定的内容也同步",
            subtitle = "固定、取消固定和删除都会同步",
            targetKey = org.fcitx.fcitx5.android.ifboard.clipsync.PinSync.PREF_ON,
            keywords = "固定 置顶 收藏 剪贴板 同步 pin gd zd"
        ),
        SearchableSettingItem(
            id = "clip_tiles",
            category = SettingsCategory.Clipboard,
            sectionTitle = "和其他设备同步",
            title = "控制中心按钮",
            subtitle = "点一下把没同步的补齐",
            targetKey = "ifb_clip_tiles",
            keywords = "控制中心 快捷设置 磁贴 下拉 通知栏 同步 上传 下载 tile kzzx"
        ),
        SearchableSettingItem(
            id = "phone_landscape_split",
            category = SettingsCategory.Size,
            sectionTitle = "手机横过来时",
            title = "左右分开",
            subtitle = "横屏时按键分到两边，拇指更好够",
            targetKey = "ifb_landscape_split",
            keywords = "横屏 分栏 分体 分屏 左右 两边 landscape split hp fl"
        ),
        SearchableSettingItem(
            id = "phone_landscape_split_gesture",
            category = SettingsCategory.Size,
            sectionTitle = "手机横过来时",
            title = "双指拉开分开、捏拢合并",
            subtitle = "横屏时用手势切换",
            targetKey = "ifb_landscape_split_gesture",
            keywords = "横屏 双指 手势 分体 分栏 split gesture hp"
        ),
        SearchableSettingItem(
            id = "phone_side_pad",
            category = SettingsCategory.Size,
            sectionTitle = "横屏数字区",
            title = "数字区",
            subtitle = "数字和字母同时显示，可放左边或右边",
            targetKey = "ifb_side_pad",
            keywords = "横屏 数字 小键盘 九宫格 左边 右边 number pad szq hp"
        ),
        SearchableSettingItem(
            id = "tablet_side_pad",
            category = SettingsCategory.Tablet,
            sectionTitle = "数字区",
            title = "数字区",
            subtitle = "数字和字母同时显示，可放左边或右边",
            targetKey = "ifb_side_pad",
            keywords = "平板 数字 小键盘 九宫格 左边 右边 number pad szq pb"
        ),
        SearchableSettingItem(
            id = "tablet_split",
            category = SettingsCategory.Tablet,
            sectionTitle = "左右分体键盘",
            title = "左右分体键盘",
            subtitle = "键盘分成两半，拇指更好够",
            targetKey = "ifb_tablet_split",
            keywords = "平板 分体 分离 左右 两半 split pb ft"
        ),
        SearchableSettingItem(
            id = "tablet_split_gesture",
            category = SettingsCategory.Tablet,
            sectionTitle = "双指手势",
            title = "双指拉开分体、捏拢合并",
            subtitle = "像 iPad 一样用手势切换",
            targetKey = "ifb_tablet_split_gesture",
            keywords = "平板 双指 手势 分体 split gesture pb"
        ),
        SearchableSettingItem(
            id = "tablet_split_gap",
            category = SettingsCategory.Tablet,
            sectionTitle = "左右分体键盘",
            title = "中间空多宽",
            subtitle = "两半键盘之间的距离",
            targetKey = "ifb_tablet_split_gap",
            keywords = "平板 分体 宽度 间距 gap pb"
        ),
        SearchableSettingItem(
            id = "tablet_glide_floating",
            category = SettingsCategory.Tablet,
            sectionTitle = "滑行输入",
            title = "悬浮时可以滑行",
            subtitle = "键盘缩成悬浮的小键盘时能滑行",
            targetKey = "ifb_glide_floating",
            keywords = "平板 悬浮 小键盘 滑行 glide floating pb hx"
        ),
        SearchableSettingItem(
            id = "device_type",
            category = SettingsCategory.About,
            sectionTitle = "帮助与文档",
            title = "设备类型",
            subtitle = "认错手机或平板时在这里改",
            targetKey = DeviceType.PREF,
            keywords = "设备 类型 手机 平板 识别 device tablet phone sb"
        ),
        SearchableSettingItem(
            id = "sync_transfer",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "传输文件",
            subtitle = "选择电脑或另一台手机端到端加密互传文件与照片",
            targetKey = "ifb_open_transfer",
            keywords = "传输 文件 发送 接收 互传 照片 相册 transfer localsend cswj wj chuanshuwenjian"
        ),
        SearchableSettingItem(
            id = "sync_webdav_now",
            category = SettingsCategory.Sync,
            sectionTitle = "同步",
            title = "立即同步词库、设置与习惯",
            subtitle = "双向同步 Rime 词频、个人配置、自定义短语、补全词条与触摸习惯",
            targetKey = "ifb_webdav_sync_now",
            keywords = "立即同步 同步 词库 词频 上传 下载 sync now ljtb tb"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_enable",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "剪贴板总开关",
            subtitle = "记录复制过的文字并结合最近截图显示在键盘剪贴板里",
            targetKey = "clipboard_enable",
            keywords = "剪贴板 历史 记录 复制 截图 clipboard listening jtb ls"
        ),
        SearchableSettingItem(
            id = "clip_screenshots",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "截图也放进剪贴板",
            subtitle = "截完图，在键盘的剪贴板和菜单栏里点一下就能发",
            targetKey = "ifb_clip_screenshots_here",
            keywords = "截图 截屏 照片 权限 图片 相册 screenshot photo jt jp zpqx"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_limit",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "剪贴板历史保留条数",
            subtitle = "设置未固定剪贴板历史最多保留的条数上限",
            targetKey = "clipboard_limit",
            keywords = "剪贴板 条数 上限 数量 历史 limit jtb"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_suggest",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "工具栏显示剪贴板快捷粘贴",
            subtitle = "刚复制文本后在工具栏展示一键粘贴提示胶囊",
            targetKey = "clipboard_suggestion",
            keywords = "快捷粘贴 胶囊 剪贴板 粘贴 工具栏 suggestion kjzt"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_timeout",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "快捷粘贴提示保留时间",
            subtitle = "设置工具栏粘贴提示自动隐藏的秒数",
            targetKey = "clipboard_item_timeout",
            keywords = "剪贴板 超时 保留时间 自动隐藏 timeout"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_return",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "剪贴板粘贴后自动返回键盘",
            subtitle = "从剪贴板面板点击粘贴后自动切回字母主键盘",
            targetKey = "clipboard_return_after_paste",
            keywords = "粘贴 返回 剪贴板 return paste"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_mask",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "遮挡敏感剪贴板内容",
            subtitle = "将密码、验证码等敏感条目以圆点遮盖保护隐私",
            targetKey = "clipboard_mask_sensitive",
            keywords = "敏感 隐私 密码 遮挡 剪贴板 mask sensitive ys"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_clear",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "清空剪贴板数据库",
            subtitle = "永久删除本机已保存的全部剪贴板历史记录",
            targetKey = "ifb_sync_clear_clipboard",
            keywords = "清空 删除 剪贴板 历史 数据库 clear clipboard qk jtb"
        ),

        SearchableSettingItem(
            id = "dict_chinese",
            category = SettingsCategory.Dictionary,
            sectionTitle = "中文词库",
            title = "拼音词库（雾凇 / 万象）",
            subtitle = "在内置的雾凇词库和按需下载的万象词库之间切换",
            targetKey = "ifb_dict_chinese",
            keywords = "词库 雾凇 万象 词典 换词库 wanxiang wusong ciku ck wx"
        ),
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
            id = "dict_rime_deploy",
            category = SettingsCategory.Dictionary,
            sectionTitle = "出问题时",
            title = "重新部署词库",
            subtitle = "重新编译并加载词典、方案配置与自定义短语",
            targetKey = "ifb_dict_rime_deploy",
            keywords = "重新部署 词库 rime deploy cxbs"
        ),
        SearchableSettingItem(
            id = "dict_device_id",
            category = SettingsCategory.Sync,
            sectionTitle = "更多",
            title = "本机 Rime 设备号",
            subtitle = "查看或复制当前设备的 Rime installation_id",
            targetKey = "ifb_dict_device_id",
            keywords = "rime 设备号 installation id 同步通道 sbh"
        ),
        SearchableSettingItem(
            id = "dict_schemas",
            category = SettingsCategory.Languages,
            sectionTitle = "中文",
            title = "输入方案",
            subtitle = "全拼、九键、14 键、双拼、五笔、注音、粤语等，也能导入自己的方案",
            targetKey = "ifb_dict_schemas",
            keywords = "方案 schema 全拼 九键 九宫格 t9 14键 18键 双拼 小鹤 自然码 微软 搜狗 紫光 万象 音形 墨奇 五笔 仓颉 速成 注音 粤语 粤拼 笔画 导入 自动补全 srfa jj sp fa wb"
        ),
        SearchableSettingItem(
            id = "dict_japanese",
            category = SettingsCategory.Languages,
            sectionTitle = "语言和键盘",
            title = "日语",
            subtitle = "下载日语词典并启用，或删除词典",
            targetKey = "ifb_keyboard_store",
            keywords = "日语 日文 假名 罗马字 语言 japanese anthy ry yy"
        ),
        SearchableSettingItem(
            id = "lang_keyboard_store",
            category = SettingsCategory.Languages,
            sectionTitle = "语言和键盘",
            title = "添加语言和键盘",
            subtitle = "匈牙利语、日语等 30 种语言和多种英文布局，要用哪种下载哪种",
            targetKey = "ifb_keyboard_store",
            keywords = "语言 键盘 下载 词典 外语 小语种 匈牙利 德语 法语 西班牙 葡萄牙 意大利 俄语 希腊 土耳其 波兰 捷克 越南 印尼 language keyboard store yy jp xzl"
        ),
        SearchableSettingItem(
            id = "dict_private",
            category = SettingsCategory.Dictionary,
            sectionTitle = "隐私模式",
            title = "隐私模式",
            subtitle = "打开后不记词、不记剪贴板，也不同步",
            targetKey = "ifb_private_manual",
            keywords = "隐私 无痕 不记录 不学习 暂停 同步 剪贴板 private incognito ysms ys wh"
        ),
        SearchableSettingItem(
            id = "dict_private_auto",
            category = SettingsCategory.Dictionary,
            sectionTitle = "隐私模式",
            title = "无痕页面里自动打开",
            subtitle = "Chrome 的无痕标签页等要求不记录的地方",
            targetKey = "ifb_private_auto",
            keywords = "隐私 无痕 自动 浏览器 chrome private incognito ysms wh"
        ),
        SearchableSettingItem(
            id = "dict_predict",
            category = SettingsCategory.Dictionary,
            sectionTitle = "自动联想",
            title = "猜下一个词",
            subtitle = "打完一个词，菜单栏上接着给出可能的下一个词",
            targetKey = "ifb_predict",
            keywords = "自动联想 联想 预测 下一个词 猜词 上屏后 predict next word suggestion zdlx lx yc"
        ),
        SearchableSettingItem(
            id = "dict_predict_amount",
            category = SettingsCategory.Dictionary,
            sectionTitle = "自动联想",
            title = "出多少",
            subtitle = "少一点、适中、多一点",
            targetKey = "ifb_predict_amount",
            keywords = "自动联想 联想 强度 数量 个数 太多 predict lx qd"
        ),
        SearchableSettingItem(
            id = "dict_predict_learn",
            category = SettingsCategory.Dictionary,
            sectionTitle = "自动联想",
            title = "跟着我的习惯",
            subtitle = "先出你打过的词",
            targetKey = "ifb_predict_learn",
            keywords = "自动联想 联想 习惯 学习 记住 学到的词 predict learn lx xg xx"
        ),
        SearchableSettingItem(
            id = "dict_predict_hidden",
            category = SettingsCategory.Dictionary,
            sectionTitle = "自动联想",
            title = "不再显示的词",
            subtitle = "把点错的联想词放回来",
            targetKey = "ifb_predict_hidden",
            keywords = "自动联想 联想 屏蔽 隐藏 忘记 恢复 不再显示 predict hidden lx"
        ),
        SearchableSettingItem(
            id = "dict_quick_phrase",
            category = SettingsCategory.Dictionary,
            sectionTitle = "补全与短语",
            title = "快速短语",
            subtitle = "管理 Fcitx 快捷短语缩写展开条目",
            targetKey = "ifb_dict_quick_phrase",
            keywords = "快速短语 快捷短语 缩写 quickphrase ksdy dy"
        ),
        SearchableSettingItem(
            id = "dict_rime_ice_update",
            category = SettingsCategory.Dictionary,
            sectionTitle = "中文词库",
            title = "雾凇词库 · 检查更新",
            subtitle = "看现在用的是哪天的词库，有新的就更新",
            targetKey = "ifb_dict_rime_ice_update",
            keywords = "雾凇 词库 更新 检查更新 rime-ice wusong ws ciku ck gx"
        ),
        SearchableSettingItem(
            id = "dict_wanxiang_update",
            category = SettingsCategory.Dictionary,
            sectionTitle = "中文词库",
            title = "万象词库 · 检查更新",
            subtitle = "看现在用的是哪一版，有新的就更新",
            targetKey = "ifb_dict_wanxiang_update",
            keywords = "万象 词库 更新 检查更新 wanxiang wx ciku ck gx"
        ),
        SearchableSettingItem(
            id = "dict_completions",
            category = SettingsCategory.Dictionary,
            sectionTitle = "补全与短语",
            title = "个人补全词条",
            subtitle = "邮箱、地址等打到前 4 个字母就提示；常打的新词自动学习",
            targetKey = "ifb_dict_completions",
            keywords = "补全 邮箱 地址 常用语 缩写 批量导入 导出 自学习 新词 学习 个人词条 completions bq yx zxx sx"
        ),
        SearchableSettingItem(
            id = "dict_learned_words",
            category = SettingsCategory.Dictionary,
            sectionTitle = "补全与短语",
            title = "学到的词",
            subtitle = "查看、删除或全部清除自动学到的新词（跨设备同步屏蔽）",
            targetKey = "ifb_dict_learned_words",
            keywords = "学到的词 自学习 新词 屏蔽 删除 清除 清理 learned words block xddc zxx sc qc"
        ),
        SearchableSettingItem(
            id = "dict_custom_phrase",
            category = SettingsCategory.Dictionary,
            sectionTitle = "Fcitx 自带拼音",
            title = "拼音自定义短语",
            subtitle = "添加或编辑置顶候选的自定义短语",
            targetKey = "ifb_dict_custom_phrase",
            keywords = "自定义短语 短语 置顶 custom_phrase zdy dy"
        ),
        SearchableSettingItem(
            id = "dict_pinyin_dict",
            category = SettingsCategory.Dictionary,
            sectionTitle = "中文词库",
            title = "导入词库",
            subtitle = "导入搜狗细胞词库、文本词库、.ini 自定义短语，全拼和双拼都能用",
            targetKey = "ifb_dict_pinyin_dict",
            keywords = "拼音词典 词库 细胞词库 搜狗 导入 scel dict pycd ck"
        ),
        SearchableSettingItem(
            id = "dict_code_place",
            category = SettingsCategory.Dictionary,
            sectionTitle = "中文词库",
            title = "自带编码的字词",
            subtitle = "导入的音形、五笔码表里的字排在第几位",
            targetKey = "ifb_dict_code_place",
            keywords = "音形 小鹤音形 五笔 码表 四码 单字 辅助码 自定义短语 ini 位置 第二位 mabiao yinxing"
        ),
        SearchableSettingItem(
            id = "dict_table_im",
            category = SettingsCategory.Languages,
            sectionTitle = "语言和键盘",
            title = "码表输入法",
            subtitle = "导入或管理五笔、仓颉等码表输入法",
            targetKey = "ifb_keyboard_store",
            keywords = "码表 五笔 仓颉 table im mb"
        ),

        SearchableSettingItem(
            id = "adv_ignore_cursor",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容",
            title = "忽略系统光标",
            subtitle = "不读取应用报告的光标位置，仅在光标错乱时开启",
            targetKey = "ignore_system_cursor",
            keywords = "光标 忽略 兼容 cursor ignore gb"
        ),
        SearchableSettingItem(
            id = "adv_hide_key_config",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容",
            title = "隐藏快捷键配置",
            subtitle = "在 Fcitx 配置页中隐藏实体键盘快捷键项",
            targetKey = "hide_key_config",
            keywords = "隐藏 快捷键 配置 hide key config kjj"
        ),
        SearchableSettingItem(
            id = "adv_vivo_workaround",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容",
            title = "解决 vivo 按键检测问题",
            subtitle = "部分 vivo OriginOS 机型按键无响应时开启",
            targetKey = "vivo_keypress_workaround",
            keywords = "vivo originos 按键无反应 兼容 workaround"
        ),
        SearchableSettingItem(
            id = "adv_ignore_insets",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容",
            title = "忽略系统窗口边距",
            subtitle = "忽略系统导航栏占位，仅在键盘位置异常时尝试",
            targetKey = "ignore_system_window_insets",
            keywords = "窗口边距 导航栏 全面屏 insets"
        ),
        SearchableSettingItem(
            id = "adv_browse_data",
            category = SettingsCategory.Backup,
            sectionTitle = "备份与恢复",
            title = "浏览用户数据目录",
            subtitle = "用系统文件管理器访问全部配置与词库文件",
            targetKey = "ifb_adv_browse_data",
            keywords = "浏览 用户数据 目录 文件夹 browse data dir"
        ),
        SearchableSettingItem(
            id = "adv_export_data",
            category = SettingsCategory.Backup,
            sectionTitle = "备份与恢复",
            title = "导出用户数据",
            subtitle = "将词库、主题和配置完整打包导出为 ZIP 备份",
            targetKey = "ifb_adv_export_data",
            keywords = "导出 备份 zip 迁移 export backup dc bf"
        ),
        SearchableSettingItem(
            id = "adv_import_data",
            category = SettingsCategory.Backup,
            sectionTitle = "备份与恢复",
            title = "导入用户数据",
            subtitle = "从 ZIP 备份文件恢复全部设置与个人词库",
            targetKey = "ifb_adv_import_data",
            keywords = "导入 恢复 还原 zip import restore dr hf"
        ),
        SearchableSettingItem(
            id = "adv_addons",
            category = SettingsCategory.Advanced,
            sectionTitle = "引擎模块",
            title = "附加组件",
            subtitle = "Rime 引擎、云拼音、标点等 Fcitx 模块开关与配置",
            targetKey = "ifb_adv_addons",
            keywords = "附加组件 模块 rime 标点 addons fjzj"
        ),
        SearchableSettingItem(
            id = "adv_plugins",
            category = SettingsCategory.Advanced,
            sectionTitle = "引擎模块",
            title = "插件",
            subtitle = "查看已安装的扩展词库与功能插件",
            targetKey = "ifb_adv_plugins",
            keywords = "插件 扩展 plugin cj"
        ),
        SearchableSettingItem(
            id = "adv_realtime_log",
            category = SettingsCategory.Advanced,
            sectionTitle = "排查问题",
            title = "实时日志",
            subtitle = "查看运行日志，排查分词、滑行、同步与异常问题",
            targetKey = "ifb_adv_log",
            keywords = "日志 实时日志 排查 故障 logcat log rz ssrz rizhi"
        ),
        SearchableSettingItem(
            id = "adv_restart_engine",
            category = SettingsCategory.Advanced,
            sectionTitle = "排查问题",
            title = "重启输入引擎",
            subtitle = "重新加载底层 Fcitx / Rime 服务（保留配置与词库）",
            targetKey = "ifb_adv_restart_fcitx",
            keywords = "重启 引擎 服务 卡死 没反应 restart fcitx cq"
        ),
        SearchableSettingItem(
            id = "adv_developer",
            category = SettingsCategory.Advanced,
            sectionTitle = "排查问题",
            title = "开发者选项",
            subtitle = "详细日志、EditorInfo 检查器、重置运行数据与堆内存转储",
            targetKey = "ifb_adv_developer",
            keywords = "开发者 详细日志 调试 内存转储 重置运行数据 developer debug hprof kfz"
        ),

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
            subtitle = "软件、词库和模型一起查，查完顺便同步一次",
            targetKey = "ifb_check_update",
            keywords = "更新 升级 新版本 检查更新 一键检查 全部更新 词库更新 模型更新 update upgrade release gx jcgx yjjc"
        ),
        SearchableSettingItem(
            id = "about_auto_update",
            category = SettingsCategory.About,
            sectionTitle = "版本与更新",
            title = "自动检查更新",
            subtitle = "在后台检查，点了「以后再说」三天内不再提醒这一版",
            targetKey = "ifb_auto_check_update",
            keywords = "自动更新 检查更新 auto update zdgx"
        ),
        SearchableSettingItem(
            id = "about_storage_usage",
            category = SettingsCategory.About,
            sectionTitle = "存储",
            title = "空间占用",
            subtitle = "查看词库、模型和缓存各占多少，可按需清理",
            targetKey = "ifb_storage_usage",
            keywords = "空间 占用 存储 大小 清理 缓存 太大 删除 释放 瘦身 内存 storage space size cache clean clear kj zy cc dx ql hc tt sc"
        ),
        SearchableSettingItem(
            id = "about_setup_guide",
            category = SettingsCategory.About,
            sectionTitle = "帮助与文档",
            title = "新手引导",
            subtitle = "重新选择打字习惯、其他语言和离线语音",
            targetKey = "ifb_about_setup_guide",
            keywords = "新手 引导 教程 初始设置 setup guide xsyd"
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

    private val clipboardKeys = setOf(
        "clipboard_limit", "clipboard_suggestion", "clipboard_item_timeout", "clipboard_return_after_paste",
        "clipboard_mask_sensitive", "ifb_sync_clear_clipboard"
    )

    /** 和「同步与传输」页一致：配对过或配好词库同步之后，那些设置才显示 */
    private val syncReady: Boolean
        get() = Features.syncEnabled && (ClipSync.isPaired() || Features.dictSyncAvailable)

    /** 关掉或还没配置的功能，搜索里也不出现它的入口 */
    private fun isAvailable(key: String): Boolean = when (key) {
        Features.PREF_SYNC, "clipboard_enable" -> true
        "ifb_open_transfer" -> Features.transferAvailable
        "ifb_landscape_split", "ifb_landscape_split_gesture" -> !DeviceType.isTablet
        in clipboardKeys -> Features.clipboardAvailable
        ClipboardSyncBarState.PREF_SHOW_PANEL_SYNC -> Features.syncEnabled && Features.clipboardAvailable
        "ifb_sync_clip_enabled" -> Features.clipSyncAvailable
        "ifb_clip_sync_here" -> Features.clipboardAvailable
        ClipSync.PREF_SAVE_IMAGES -> ClipSync.canSaveImages && Features.clipSyncAvailable && ClipSync.isEnabled()
        ClipSync.PREF_SHOTS, org.fcitx.fcitx5.android.ifboard.clipsync.PinSync.PREF_ON, "ifb_clip_tiles" ->
            Features.clipSyncAvailable && ClipSync.isEnabled()
        ClipSync.PREF_RELAY_URL -> syncReady && SyncPlan.method() == SyncPlan.Method.Cloudflare
        "ifb_webdav_user", "ifb_webdav_test" -> syncReady && SyncPlan.method() == SyncPlan.Method.WebDav
        "ifb_sync_onedrive" -> syncReady && SyncPlan.method() == SyncPlan.Method.OneDrive
        SyncPlan.PREF_AUTO_INTERVAL, SyncPlan.PREF_AUTO_WIFI -> Features.dictSyncAvailable &&
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(org.fcitx.fcitx5.android.FcitxApplication.getInstance())
                .getBoolean(SyncPlan.PREF_AUTO, true)
        "ifb_webdav_sync_now", "ifb_dict_device_id",
        "ifb_adv_cloud_backup", "ifb_adv_cloud_restore" -> Features.dictSyncAvailable
        "ifb_handwriting_stylus", "ifb_handwriting_scribble", "ifb_handwriting_pen_bar", "ifb_handwriting_gestures" -> org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingPrefs.stylusSupported
        "ifb_sync_wizard" -> Features.syncEnabled
        "ifb_dict_custom_phrase" ->
            org.fcitx.fcitx5.android.ifboard.FcitxChineseData.installed(org.fcitx.fcitx5.android.FcitxApplication.getInstance())
        "ifb_clip_pairing", SyncPlan.PREF_METHOD, SyncPlan.PREF_BACKUP, Features.PREF_TRANSFER -> syncReady
        else -> true
    }

    /** 按关键词搜索（支持空格分隔多词 AND 匹配，并按相关性排序） */
    fun search(rawQuery: String): List<SearchableSettingItem> {
        val trimmed = rawQuery.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return emptyList()
        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()

        return allItems
            .filter { (it.category != SettingsCategory.Tablet || DeviceType.isTablet) && isAvailable(it.targetKey) }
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
