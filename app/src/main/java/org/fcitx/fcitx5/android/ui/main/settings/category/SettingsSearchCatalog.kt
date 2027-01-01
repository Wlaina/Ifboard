/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 设置分类与搜索关键词目录。
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.ImportedDictBackup
import org.fcitx.fcitx5.android.ifboard.Features
import org.fcitx.fcitx5.android.ifboard.ImportedDictSync
import org.fcitx.fcitx5.android.ifboard.SyncPlan
import org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync
import org.fcitx.fcitx5.android.input.clipboard.ClipboardSyncBarState
import org.fcitx.fcitx5.android.ifboard.voice.OfflineVoiceModel
import org.fcitx.fcitx5.android.ifboard.voice.VoiceText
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
        "离线识别、语音校正、豆包语音",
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
        "离线语言包、自定义接口",
        "输入"
    ),
    Ai(
        R.string.ifb_cat_ai,
        "AI 接口",
        R.drawable.ic_ifb_cat_ai,
        "翻译与语音识别",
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
        "盲打纠正、大写键帽、底排按键",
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
        "密码管理器建议、输入密码时的数字",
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
        "数据备份与设备迁移",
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
            title = "同步向导",
            subtitle = "",
            targetKey = "ifb_sync_wizard",
            keywords = "同步设置向导 同步 向导 引导 配置 教程 cloudflare webdav onedrive wizard setup tb xd"
        ),
        SearchableSettingItem(
            id = "sync_feature_transfer",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "文件传输",
            subtitle = "关闭后停止收发文件并隐藏入口",
            targetKey = Features.PREF_TRANSFER,
            keywords = "文件传输 开关 关闭 传文件 transfer wjcs"
        ),
        SearchableSettingItem(
            id = "common_enable",
            category = SettingsCategory.Common,
            sectionTitle = "启用键盘",
            title = "启用与切换键盘",
            subtitle = "",
            targetKey = "ifb_common_enable_ime",
            keywords = "启用与切换 Ifboard 键盘 启用 安装 添加键盘 默认输入法 切换输入法 系统设置 enable select ime qyjp mrsrf qy"
        ),
        SearchableSettingItem(
            id = "common_try",
            category = SettingsCategory.Common,
            sectionTitle = "试一试",
            title = "键盘测试",
            subtitle = "普通输入、密码输入",
            targetKey = "ifb_common_try_input",
            keywords = "试一试（普通输入 / 密码框测试） 试打 测试 输入框 密码框 try test input sys sd cs"
        ),
        SearchableSettingItem(
            id = "common_im_list",
            category = SettingsCategory.Languages,
            sectionTitle = "切换语言",
            title = "已启用的输入法",
            subtitle = "",
            targetKey = "ifb_common_im_list",
            keywords = "全拼 双拼 小鹤 雾凇 拼音方案 输入法 简繁 标点 rime schema qp sp xhsp ws srf"
        ),
        SearchableSettingItem(
            id = "common_sms_otp",
            category = SettingsCategory.Clipboard,
            sectionTitle = "短信验证码",
            title = "自动复制短信验证码",
            subtitle = "",
            targetKey = "ifb_sms_otp_ctrl",
            keywords = "短信验证码自动复制 短信 验证码 自动复制 通知类短信 小米 otp sms yzm dx"
        ),
        SearchableSettingItem(
            id = "translate_source",
            category = SettingsCategory.Translate,
            sectionTitle = "用什么翻译",
            title = "翻译方式",
            subtitle = "",
            targetKey = "ifb_translate_source",
            keywords = "翻译 谷歌 微软 必应 国内 连不上 google bing translate fy"
        ),
        SearchableSettingItem(
            id = "translate_langs",
            category = SettingsCategory.Translate,
            sectionTitle = "用什么翻译",
            title = "翻译栏语言",
            subtitle = "",
            targetKey = "ifb_translate_langs",
            keywords = "翻译栏里的语言 翻译 语言 日语 韩语 language fy yy"
        ),
        SearchableSettingItem(
            id = "translate_offline",
            category = SettingsCategory.Translate,
            sectionTitle = "离线语言包",
            title = "离线翻译",
            subtitle = "",
            targetKey = "ifb_translate_pack_zh",
            keywords = "离线翻译 语言包 模型 下载 offline translate lxfy fy"
        ),
        SearchableSettingItem(
            id = "translate_show_scheme",
            category = SettingsCategory.Translate,
            sectionTitle = "用什么翻译",
            title = "翻译时显示当前方案",
            subtitle = "",
            targetKey = "ifb_translate_show_scheme",
            keywords = "翻译 方案 标签 谷歌 微软 显示 隐藏 fa fy"
        ),
        SearchableSettingItem(
            id = "translate_custom",
            category = SettingsCategory.Translate,
            sectionTitle = "自己的接口",
            title = "接口选择",
            subtitle = "",
            targetKey = "ifb_translate_service",
            keywords = "用哪个接口 自定义接口 deepl deeplx 微软 azure 百度 api zdyjk"
        ),
        SearchableSettingItem(
            id = "ai_endpoint",
            category = SettingsCategory.Ai,
            sectionTitle = "AI 接口",
            title = "AI 接口地址和密钥",
            subtitle = "",
            targetKey = "ifb_ai_service",
            keywords = "ai 大模型 接口 密钥 deepseek openai chatgpt claude 通义 智谱 kimi 硅基流动 api key"
        ),
        SearchableSettingItem(
            id = "common_voice_btn",
            category = SettingsCategory.Toolbar,
            sectionTitle = "菜单栏",
            title = "菜单栏右端按钮",
            subtitle = "",
            targetKey = "ifb_toolbar_end_button",
            keywords = "最右边的按钮 语音 麦克风 听写 按住说话 长按 收起 放下 隐藏 键盘 无 取消固定 voice mic hold hide yy mkf sq"
        ),
        SearchableSettingItem(
            id = "common_preferred_voice",
            category = SettingsCategory.Voice,
            sectionTitle = "语音输入时",
            title = "首选语音输入法",
            subtitle = "",
            targetKey = "preferred_voice_input",
            keywords = "语音输入法 首选语音 识别 说点啥 第三方 voice recognizer yy"
        ),
        SearchableSettingItem(
            id = "handwriting_model",
            category = SettingsCategory.Handwriting,
            sectionTitle = "认字",
            title = "手写识别模型",
            subtitle = "需下载模型，识别在本机完成",
            targetKey = "ifb_handwriting_model",
            keywords = "认字文件 手写 手寫 下载 模型 识别 ocr handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_pause",
            category = SettingsCategory.Handwriting,
            sectionTitle = "写字",
            title = "停笔上屏延迟",
            subtitle = "",
            targetKey = "ifb_handwriting_pause",
            keywords = "停笔多久开始上屏 手写 手寫 速度 停顿 时间 handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_pen",
            category = SettingsCategory.Handwriting,
            sectionTitle = "写字",
            title = "笔画粗细",
            subtitle = "",
            targetKey = "ifb_handwriting_pen",
            keywords = "手写 手寫 笔迹 粗细 颜色 handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_space",
            category = SettingsCategory.Handwriting,
            sectionTitle = "写字",
            title = "英文单词间自动空格",
            subtitle = "",
            targetKey = "ifb_handwriting_space",
            keywords = "英文单词之间自动空格 手写 手寫 英文 空格 handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_stay",
            category = SettingsCategory.Handwriting,
            sectionTitle = "手写面板",
            title = "保留手写模式",
            subtitle = "",
            targetKey = "ifb_handwriting_stay",
            keywords = "下次弹出键盘还用手写 手写 手寫 默认 一直 handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_stylus",
            category = SettingsCategory.Handwriting,
            sectionTitle = "手写笔",
            title = "输入框手写",
            subtitle = "",
            targetKey = "ifb_handwriting_stylus",
            keywords = "手写笔直接写在输入框上 手写 手寫 手写笔 触控笔 stylus pen spen handwriting sx"
        ),
        SearchableSettingItem(
            id = "handwriting_scribble",
            category = SettingsCategory.Handwriting,
            sectionTitle = "手写笔",
            title = "手写编辑手势",
            subtitle = "",
            targetKey = "ifb_handwriting_scribble",
            keywords = "用笔势改字 手写 手寫 涂抹 删除 圈选 插入 换行 手势 手写笔 触控笔 scribble gesture handwriting sx bs"
        ),
        SearchableSettingItem(
            id = "handwriting_pen_bar",
            category = SettingsCategory.Handwriting,
            sectionTitle = "手写笔",
            title = "键盘收起时显示工具栏",
            subtitle = "",
            targetKey = "ifb_handwriting_pen_bar",
            keywords = "键盘没开时显示小工具条 手写 手寫 工具栏 工具条 悬浮 手写笔 触控笔 toolbar stylus sx gjt"
        ),
        SearchableSettingItem(
            id = "handwriting_gestures",
            category = SettingsCategory.Handwriting,
            sectionTitle = "手写笔",
            title = "手势示例",
            subtitle = "",
            targetKey = "ifb_handwriting_gestures",
            keywords = "笔势怎么画 手写 手寫 手势 教程 帮助 手写笔 触控笔 gesture stylus sx bs"
        ),
        SearchableSettingItem(
            id = "common_offline_voice_model",
            category = SettingsCategory.Voice,
            sectionTitle = "离线识别",
            title = "离线语音",
            subtitle = "",
            targetKey = "ifb_offline_voice_status",
            keywords = "离线语音 模型 下载 sherpa onnx asr voice lxyy yy"
        ),
        SearchableSettingItem(
            id = "common_offline_voice_pref",
            category = SettingsCategory.Voice,
            sectionTitle = "离线识别",
            title = "优先使用离线识别",
            subtitle = "",
            targetKey = OfflineVoiceModel.PREF_ENABLED,
            keywords = "语音输入优先用离线识别 离线语音 优先离线 本地识别 offline voice lxyy"
        ),
        SearchableSettingItem(
            id = "voice_punct_space",
            category = SettingsCategory.Voice,
            sectionTitle = "语音输入时",
            title = "标点替换为空格",
            subtitle = "仅适用于内置语音输入",
            targetKey = VoiceText.PREF_PUNCT_SPACE,
            keywords = "语音标点 听写 空格 去标点 逗号 句号 punctuation space yy bd kg"
        ),
        SearchableSettingItem(
            id = "voice_show_scheme",
            category = SettingsCategory.Voice,
            sectionTitle = "语音输入时",
            title = "显示语音识别方案",
            subtitle = "",
            targetKey = "ifb_voice_show_scheme",
            keywords = "说话时显示当前方案 语音 方案 标签 离线 精准 显示 隐藏 状态栏 fa yy"
        ),
        SearchableSettingItem(
            id = "voice_precise",
            category = SettingsCategory.Voice,
            sectionTitle = "离线识别",
            title = "精准识别",
            subtitle = "",
            targetKey = "ifb_voice_precise_status",
            keywords = "精准 准确率 识别不准 语音 中英混说 模型 下载 precise accuracy jzsb yy"
        ),
        SearchableSettingItem(
            id = "voice_hotwords",
            category = SettingsCategory.Voice,
            sectionTitle = "离线识别",
            title = "识别个人常用词",
            subtitle = "使用本机已学习的人名和术语",
            targetKey = "ifb_voice_hotwords",
            keywords = "认识你常用的词 热词 人名 术语 语音 学习 常用词 hotwords rc yy"
        ),
        SearchableSettingItem(
            id = "voice_doubao",
            category = SettingsCategory.Voice,
            sectionTitle = "豆包语音（可以不用）",
            title = "豆包密钥",
            subtitle = "",
            targetKey = "ifb_voice_doubao_key",
            keywords = "豆包 火山引擎 字节 联网 语音 识别 密钥 API key doubao volcengine db yy"
        ),
        SearchableSettingItem(
            id = "voice_ai",
            category = SettingsCategory.Voice,
            sectionTitle = "AI",
            title = "AI 语音校正",
            subtitle = "通过所选接口处理识别文本或录音",
            targetKey = "ifb_voice_ai",
            keywords = "让 AI 改准 AI 语音 改错 润色 云端 识别 whisper sensevoice yy"
        ),
        SearchableSettingItem(
            id = "common_bg_start",
            category = SettingsCategory.Common,
            sectionTitle = "系统权限",
            title = "后台弹出界面权限",
            subtitle = "部分设备需授权才能从键盘打开设置",
            targetKey = "ifb_common_bg_start",
            keywords = "后台弹出界面 权限 小米 澎湃 vivo 弹窗 permission background httc qx"
        ),

        SearchableSettingItem(
            id = "keys_swipe_actions",
            category = SettingsCategory.Gestures,
            sectionTitle = "按键滑动",
            title = "按键上下滑动",
            subtitle = "",
            targetKey = "ifb_keys_swipe_actions",
            keywords = "按键上滑 / 下滑 下滑 滑动 手势 自定义 快捷 全选 复制 粘贴 撤销 swipe gesture xh zdy ss"
        ),
        SearchableSettingItem(
            id = "lang_punct_english",
            category = SettingsCategory.Languages,
            sectionTitle = "标点",
            title = "中文模式使用英文标点",
            subtitle = "",
            targetKey = "ifb_punct_english",
            keywords = "打中文时用英文标点 标点 英文标点 中文标点 逗号 句号 半角 punctuation bd ywbd dh jh"
        ),
        SearchableSettingItem(
            id = "sync_scope",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "同步范围",
            subtitle = "",
            targetKey = "ifb_sync_scope",
            keywords = "哪些会同步 同步范围 同步什么 备份什么 换手机 主题 布局 nxhtb"
        ),
        SearchableSettingItem(
            id = "sync_imported_dicts",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "手动导入的拼音词库",
            subtitle = "包括分类、自定义编码和启用状态",
            targetKey = ImportedDictSync.PREF_ENABLED,
            keywords = "导入词库 拼音词库 手动导入 词库同步 自定义编码 分类 启停 imported dict sync drck pyck cktb"
        ),
        SearchableSettingItem(
            id = "sync_imported_dicts_now",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "立即同步导入词库",
            subtitle = "仅同步导入的词库",
            targetKey = "ifb_sync_imported_dicts_now",
            keywords = "立即同步导入词库 导入词库 拼音词库 单独同步 测试同步 imported dict sync now ljtb drck"
        ),
        SearchableSettingItem(
            id = "dict_context_suggest",
            category = SettingsCategory.Dictionary,
            sectionTitle = "语法模型",
            title = "根据上文调整候选顺序",
            subtitle = "",
            targetKey = "ifb_context_suggest",
            keywords = "参考刚打的字 上文 前文 语境 接上文 语法模型 context ckgddz"
        ),
        SearchableSettingItem(
            id = "keys_symbol_page_chinese",
            category = SettingsCategory.Languages,
            sectionTitle = "标点",
            title = "?123 页使用中文标点",
            subtitle = "仅在中文模式下生效",
            targetKey = "ifb_symbol_page_chinese",
            keywords = "打中文时 ?123 页出中文标点 中文标点 符号页 123 全角 感叹号 问号 冒号 括号 zwbd fhy"
        ),
        SearchableSettingItem(
            id = "keys_auto_pair",
            category = SettingsCategory.Languages,
            sectionTitle = "标点",
            title = "成对符号自动补全",
            subtitle = "",
            targetKey = "ifb_auto_pair",
            keywords = "括号 引号 书名号 成对 配对 补全 标点 符号 光标 pair bracket quote kh yh cdfh"
        ),
        SearchableSettingItem(
            id = "keys_auto_space",
            category = SettingsCategory.Languages,
            sectionTitle = "英文",
            title = "英文句点和逗号后自动空格",
            subtitle = "",
            targetKey = "auto_space_after_period",
            keywords = "英文模式下「.」「,」后自动加空格 空格 英文 句点 逗号 智能空格 autospace space period kg zdkg"
        ),
        SearchableSettingItem(
            id = "keys_en_autocorrect",
            category = SettingsCategory.Languages,
            sectionTitle = "英文",
            title = "英文拼写自动更正",
            subtitle = "空格确认，退格撤销",
            targetKey = "gb_auto_correct",
            keywords = "英文 拼写 更正 纠错 autocorrect spell ywjc"
        ),
        SearchableSettingItem(
            id = "keys_en_autocap",
            category = SettingsCategory.Languages,
            sectionTitle = "英文",
            title = "英文句首自动大写",
            subtitle = "",
            targetKey = "gb_auto_capitalize",
            keywords = "大写 句首 英文 自动大写 autocapitalize capitalize zddx dx"
        ),
        SearchableSettingItem(
            id = "keys_en_double_space",
            category = SettingsCategory.Languages,
            sectionTitle = "英文",
            title = "双击空格输入句号",
            subtitle = "仅限英文，句号后自动添加空格",
            targetKey = "gb_double_space_period",
            keywords = "连按两下空格输入句号 双击空格 句号 空格 double space period sjkg"
        ),
        SearchableSettingItem(
            id = "keys_es_commit_first",
            category = SettingsCategory.Languages,
            sectionTitle = "语言和键盘 · 西班牙语辅助",
            title = "西班牙语空格或标点选首词",
            subtitle = "仅影响西班牙语，不影响密码、网址、邮箱和数字",
            targetKey = "ifb_es_commit_first_candidate",
            keywords = "西班牙语 西语 spanish espanol español es 空格 标点 选首词 首选 自动上屏 commit space punctuation xbyy xy kg bd xsc"
        ),
        SearchableSettingItem(
            id = "keys_es_autocorrect",
            category = SettingsCategory.Languages,
            sectionTitle = "语言和键盘 · 西班牙语辅助",
            title = "西班牙语拼写纠错",
            subtitle = "仅影响西班牙语，基于西班牙语词典修正拼写和变音符",
            targetKey = "ifb_es_auto_correct",
            keywords = "西班牙语 西语 spanish espanol español es 拼写 纠错 更正 变音符 重音 autocorrect spell xbyy xy jc px"
        ),
        SearchableSettingItem(
            id = "keys_es_backspace_undo",
            category = SettingsCategory.Languages,
            sectionTitle = "语言和键盘 · 西班牙语辅助",
            title = "西班牙语退格撤销",
            subtitle = "自动选词或纠错后，按一次退格恢复原输入",
            targetKey = "ifb_es_backspace_undo",
            keywords = "西班牙语 西语 spanish espanol español es 退格 撤销 撤回 恢复 回退 backspace undo revert xbyy xy tg cx"
        ),
        SearchableSettingItem(
            id = "keys_lang_switch_show",
            category = SettingsCategory.Languages,
            sectionTitle = "切换语言",
            title = "显示语言切换键",
            subtitle = "",
            targetKey = "show_lang_switch_key",
            keywords = "地球键 语言键 中英切换 切换键 隐藏地球键 空格加宽 language switch globe zyqhj dqj"
        ),
        SearchableSettingItem(
            id = "lang_key_words",
            category = SettingsCategory.Languages,
            sectionTitle = "切换语言",
            title = "语言切换键显示「中/英」",
            subtitle = "",
            targetKey = "ifb_lang_key_words",
            keywords = "地球键显示「中/英」 中英 地球键 切换键 状态 文字 zy dqj"
        ),
        SearchableSettingItem(
            id = "lang_key_right",
            category = SettingsCategory.Keys,
            sectionTitle = "最下面一排",
            title = "语言切换键靠右",
            subtitle = "",
            targetKey = "ifb_keys_bottom_row",
            keywords = "地球键放到右边 中英 地球键 切换键 右边 位置 zy dqj yb"
        ),
        SearchableSettingItem(
            id = "keys_lang_switch_behavior",
            category = SettingsCategory.Languages,
            sectionTitle = "切换语言",
            title = "语言切换键行为",
            subtitle = "",
            targetKey = "lang_switch_key_behavior",
            keywords = "中英文 地球键 切换键 行为 下一个输入法 language behavior qhj"
        ),
        SearchableSettingItem(
            id = "keys_glide_learn",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "学习滑行输入纠正结果",
            subtitle = "",
            targetKey = "ifb_glide_learn",
            keywords = "记住滑错的词 滑行 学习 记住 纠正 个人习惯 glide learn hx xx"
        ),
        SearchableSettingItem(
            id = "keys_glide_learn_clear",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "清空滑行学习记录",
            subtitle = "保留点按输入的学习记录",
            targetKey = "ifb_glide_learn_clear",
            keywords = "滑行 学习 清空 重置 删除 glide clear reset qk"
        ),
        SearchableSettingItem(
            id = "keys_candidate_bar_scroll",
            category = SettingsCategory.Gestures,
            sectionTitle = "候选词",
            title = "候选栏横向拖动",
            subtitle = "",
            targetKey = "ifb_candidate_bar_scroll",
            keywords = "左右拖动候选栏 候选词 滑动 滚动 拖动 左右 候选栏 更多 candidate scroll hxc"
        ),
        SearchableSettingItem(
            id = "keys_candidate_pull",
            category = SettingsCategory.Gestures,
            sectionTitle = "候选词",
            title = "候选栏下滑",
            subtitle = "",
            targetKey = "ifb_candidate_pull",
            keywords = "候选词 下滑 下拉 展开 列表 收起键盘 iphone candidate expand pull xl"
        ),
        SearchableSettingItem(
            id = "keys_candidate_slide",
            category = SettingsCategory.Gestures,
            sectionTitle = "候选词",
            title = "滑动选词",
            subtitle = "在空格键或键盘上滑动，松开选词",
            targetKey = "ifb_candidate_slide",
            keywords = "左右滑动选候选词 滑动选词 滑行选词 候选词 选字 空格 键盘区 candidate slide hdxc"
        ),
        SearchableSettingItem(
            id = "keys_space_swipe",
            category = SettingsCategory.Gestures,
            sectionTitle = "空格键",
            title = "滑动空格键移动光标",
            subtitle = "",
            targetKey = "space_swipe_move_cursor",
            keywords = "在空格键上滑动移动光标 光标 空格 滑动 移动光标 cursor space swipe gb kg"
        ),
        SearchableSettingItem(
            id = "keys_space_long_press",
            category = SettingsCategory.Gestures,
            sectionTitle = "空格键",
            title = "长按空格键",
            subtitle = "",
            targetKey = "space_long_press_behavior",
            keywords = "长按空格键行为 长按空格 语音 说话 voice 输入法选择 中英切换 space long press cakg"
        ),
        SearchableSettingItem(
            id = "keys_voice_hold_keep",
            category = SettingsCategory.Gestures,
            sectionTitle = "空格键",
            title = "松开空格键后继续录音",
            subtitle = "",
            targetKey = "ifb_voice_hold_keep",
            keywords = "松开空格后接着听 长按空格 语音 按住说话 松开 停止 对讲 取消 hold to talk azsh yy"
        ),
        SearchableSettingItem(
            id = "keys_swipe_symbol",
            category = SettingsCategory.Gestures,
            sectionTitle = "按键滑动",
            title = "滑动方向",
            subtitle = "",
            targetKey = "ifb_keys_swipe_actions",
            keywords = "往哪个方向滑 上滑 下滑 划动 符号 副标 数字 swipe symbol sh xh fh"
        ),
        SearchableSettingItem(
            id = "keys_long_press_delay",
            category = SettingsCategory.Keys,
            sectionTitle = "按键",
            title = "长按延迟",
            subtitle = "",
            targetKey = "keyboard_long_press_delay",
            keywords = "长按 时间 延迟 毫秒 delay long press cayc"
        ),
        SearchableSettingItem(
            id = "keys_long_press_popup",
            category = SettingsCategory.Keys,
            sectionTitle = "按键",
            title = "长按字母显示选项",
            subtitle = "",
            targetKey = "ifb_keys_long_press",
            keywords = "长按字母弹出小窗 长按 字母 弹出 小窗 关闭 大小写 数字 long press popup ca gb dxx sz"
        ),
        SearchableSettingItem(
            id = "keys_long_press_symbols",
            category = SettingsCategory.Keys,
            sectionTitle = "按键",
            title = "长按字母显示符号",
            subtitle = "",
            targetKey = "ifb_keys_long_press",
            keywords = "长按字母：符号 长按 字母 弹出 小窗 符号 标点 自定义 long press symbol ca fh zdy"
        ),
        SearchableSettingItem(
            id = "keys_long_press_tones",
            category = SettingsCategory.Keys,
            sectionTitle = "按键",
            title = "长按字母显示声调",
            subtitle = "",
            targetKey = "ifb_keys_long_press",
            keywords = "长按字母：声调 长按 字母 弹出 小窗 声调 拼音 音调 long press tone ca sd"
        ),
        SearchableSettingItem(
            id = "keys_expand_area",
            category = SettingsCategory.Keys,
            sectionTitle = "防误触",
            title = "扩展边缘按键触控范围",
            subtitle = "",
            targetKey = "expand_keypress_area",
            keywords = "边缘空白并入边缘按键 边缘 误触 热区 按键区域 expand area by"
        ),
        SearchableSettingItem(
            id = "keys_glide",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "滑行输入",
            subtitle = "支持全拼、小鹤双拼和英文",
            targetKey = "glide_typing",
            keywords = "滑行 滑动输入 连词 手势打字 glide swipe typing hx hxsr huaxing"
        ),
        SearchableSettingItem(
            id = "keys_glide_delete_word",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "退格删除整个滑行词",
            subtitle = "",
            targetKey = "ifb_glide_delete_word",
            keywords = "退格删掉整个滑行词 滑行 退格 删除 撤销 整词 glide delete backspace undo tg sc"
        ),
        SearchableSettingItem(
            id = "keys_glide_trail",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "显示滑行轨迹",
            subtitle = "",
            targetKey = "glide_typing_trail",
            keywords = "轨迹 拖尾 滑行 线条 trail glide gj"
        ),
        SearchableSettingItem(
            id = "keys_english_layout",
            category = SettingsCategory.Languages,
            sectionTitle = "语言和键盘",
            title = "英文键盘布局",
            subtitle = "",
            targetKey = "ifb_keyboard_store",
            keywords = "布局 键位 英文 英语 英式 滑行 clearflow kasroz qwerty dvorak colemak workman layout yw bj"
        ),
        SearchableSettingItem(
            id = "keys_quick_actions",
            category = SettingsCategory.Toolbar,
            sectionTitle = "菜单栏",
            title = "菜单栏与磁贴",
            subtitle = "",
            targetKey = "ifb_quick_actions",
            keywords = "调整菜单栏和磁贴 磁贴 菜单栏 工具栏 按钮 图标 顺序 排序 隐藏 自定义 编辑 简繁 tile toolbar ct cdl"
        ),
        SearchableSettingItem(
            id = "keys_expand_toolbar",
            category = SettingsCategory.Toolbar,
            sectionTitle = "菜单栏",
            title = "默认展开工具栏",
            subtitle = "",
            targetKey = "expand_toolbar_by_default",
            keywords = "工具栏 顶部栏 展开 toolbar gjl"
        ),
        SearchableSettingItem(
            id = "keys_panel_back_right",
            category = SettingsCategory.Toolbar,
            sectionTitle = "面板",
            title = "面板返回键靠右",
            subtitle = "",
            targetKey = "ifb_panel_back_right",
            keywords = "面板返回键放在右边 返回 返回键 面板 剪贴板 文本编辑 表情 符号 右边 右手 back fh fhj mb"
        ),
        SearchableSettingItem(
            id = "keys_remember_number_pad",
            category = SettingsCategory.Toolbar,
            sectionTitle = "面板",
            title = "记忆数字键盘布局",
            subtitle = "",
            targetKey = "ifb_remember_number_pad",
            keywords = "记住上次用的数字键盘 数字 数字键盘 九宫格 小键盘 符号 ?123 记住 记忆 上次 gboard sz szjp jg"
        ),
        SearchableSettingItem(
            id = "keys_num_row_password",
            category = SettingsCategory.Autofill,
            sectionTitle = "密码框",
            title = "密码框数字栏",
            subtitle = "",
            targetKey = "ifb_password_row",
            keywords = "输入密码时的数字 密码 数字行 工具栏 凸块 箭头 单独一排 password number row mm szh"
        ),
        SearchableSettingItem(
            id = "keys_inline_suggestions",
            category = SettingsCategory.Autofill,
            sectionTitle = "自动填充",
            title = "键盘内显示自动填充建议",
            subtitle = "在键盘顶部显示密码管理器建议",
            targetKey = "inline_suggestions",
            keywords = "内联自动填充建议 自动填充 密码管理器 建议 bitwarden autofill inline suggestions zdtc"
        ),
        SearchableSettingItem(
            id = "keys_inline_suggestions_compact",
            category = SettingsCategory.Autofill,
            sectionTitle = "自动填充",
            title = "以图标显示自动填充建议",
            subtitle = "",
            targetKey = "ifb_inline_suggestions_compact",
            keywords = "把自动填充缩成一个图标 自动填充 密码管理器 图标 缩小 钥匙 autofill compact icon zdtc tb sx"
        ),
        SearchableSettingItem(
            id = "keys_inline_suggestions_place",
            category = SettingsCategory.Autofill,
            sectionTitle = "自动填充",
            title = "自动填充图标位置",
            subtitle = "",
            targetKey = "ifb_inline_suggestions_place",
            keywords = "自动填充图标顶替哪个按钮 自动填充 密码管理器 图标 位置 语音 麦克风 替换 顶替 autofill place voice zdtc wz yy"
        ),
        SearchableSettingItem(
            id = "keys_reset_on_focus",
            category = SettingsCategory.Toolbar,
            sectionTitle = "面板",
            title = "切换输入框时返回字母键盘",
            subtitle = "",
            targetKey = "reset_keyboard_on_focus_change",
            keywords = "切换输入框时重置到字母键盘 重置 字母键盘 切换输入框 焦点 reset focus cz"
        ),
        SearchableSettingItem(
            id = "keys_popup",
            category = SettingsCategory.Feedback,
            sectionTitle = "按键气泡",
            title = "按键气泡",
            subtitle = "",
            targetKey = "popup_on_key_press",
            keywords = "按键时弹出字符气泡 气泡 放大 预览 弹出 popup qp"
        ),
        SearchableSettingItem(
            id = "keys_caps_separator",
            category = SettingsCategory.Keys,
            sectionTitle = "按键",
            title = "拼音输入时将大写键改为分词键",
            subtitle = "",
            targetKey = "ifb_caps_separator",
            keywords = "打拼音时大写键变成「分词」 分词 隔音 大写 shift 拼音 separator fc"
        ),
        SearchableSettingItem(
            id = "tablet_split_twins",
            category = SettingsCategory.Tablet,
            sectionTitle = "左右分体键盘",
            title = "分体键盘两侧均显示 G 和 V",
            subtitle = "",
            targetKey = "ifb_split_twins",
            keywords = "分开后两边都有 G 和 V 平板 分体 重复 gboard split pb"
        ),
        SearchableSettingItem(
            id = "clip_sync_here",
            category = SettingsCategory.Clipboard,
            sectionTitle = "和其他设备同步",
            title = "剪贴板同步",
            subtitle = "",
            targetKey = "ifb_clip_sync_here",
            keywords = "剪贴板 同步 开关 clipboard sync jtb tb"
        ),
        SearchableSettingItem(
            id = "keys_uppercase",
            category = SettingsCategory.Keys,
            sectionTitle = "按键",
            title = "大写字母键帽",
            subtitle = "仅影响键帽显示",
            targetKey = "ifb_letters_case",
            keywords = "键盘字母显示大写 大写 小写 键帽 字母 中文 uppercase caps dx jm"
        ),
        SearchableSettingItem(
            id = "keys_caps_temp_english",
            category = SettingsCategory.Keys,
            sectionTitle = "按键",
            title = "大写键临时切换英文",
            subtitle = "",
            targetKey = "ifb_caps_temp_english",
            keywords = "点大写键临时打英文 大写键 临时 英文 中英 shift caps ls yw dxj"
        ),
        SearchableSettingItem(
            id = "keys_multi_letter_pinyin_strip",
            category = SettingsCategory.Keys,
            sectionTitle = "按键",
            title = "14 键与 18 键在左侧选拼音",
            subtitle = "空闲时显示常用标点，输入时点击音节筛选候选",
            targetKey = "ifb_multi_letter_pinyin_strip",
            keywords = "14键 18键 十四键 十八键 左侧 左侧栏 选拼音 拼音 筛选 候选 九键 同款 t9 14 18 py sx hx zc"
        ),
        SearchableSettingItem(
            id = "keys_bottom_row",
            category = SettingsCategory.Keys,
            sectionTitle = "最下面一排",
            title = "底排按键",
            subtitle = "",
            targetKey = "ifb_keys_bottom_row",
            keywords = "底排 最下面 空格 居中 逗号 句号 地球键 交换 位置 顺序 宽度 排列 布局 dp kg jz dh jh kd"
        ),
        SearchableSettingItem(
            id = "keys_floating",
            category = SettingsCategory.Toolbar,
            sectionTitle = "键盘形态",
            title = "悬浮键盘",
            subtitle = "",
            targetKey = "floating_keyboard",
            keywords = "悬浮 浮动 单手 拖动 floating keyboard xf xfjp ds"
        ),
        SearchableSettingItem(
            id = "floating_opacity",
            category = SettingsCategory.Toolbar,
            sectionTitle = "键盘形态",
            title = "悬浮键盘不透明度",
            subtitle = "",
            targetKey = "ifb_floating_opacity",
            keywords = "悬浮键盘的不透明度 悬浮 透明 半透明 不透明度 opacity xf tm btm"
        ),
        SearchableSettingItem(
            id = "landscape_floating",
            category = SettingsCategory.Toolbar,
            sectionTitle = "键盘形态",
            title = "横屏自动悬浮",
            subtitle = "",
            targetKey = "ifb_landscape_floating",
            keywords = "横屏 悬浮 游戏 弹幕 视频 landscape floating hp xf yx dm"
        ),
        SearchableSettingItem(
            id = "landscape_floating_remember",
            category = SettingsCategory.Toolbar,
            sectionTitle = "键盘形态",
            title = "记忆横屏停靠状态",
            subtitle = "",
            targetKey = "ifb_landscape_floating_remember",
            keywords = "记住上次横屏的样子 横屏 悬浮 记忆 记住 停靠 landscape hp jz"
        ),
        SearchableSettingItem(
            id = "split_symbol",
            category = SettingsCategory.Keys,
            sectionTitle = "最下面一排",
            title = "分设符号键和数字键",
            subtitle = "",
            targetKey = "ifb_split_symbol_key",
            keywords = "符号和数字分成两个键 符号 数字 九宫格 分开 拆开 ?123 fh sz fk"
        ),
        SearchableSettingItem(
            id = "symbol_page_picker",
            category = SettingsCategory.Keys,
            sectionTitle = "最下面一排",
            title = "?123 页显示「符」键",
            subtitle = "",
            targetKey = "ifb_symbol_page_picker",
            keywords = "符号 符键 符号面板 数字页 ?123 隐藏 关闭 空格 fh fhmb"
        ),
        SearchableSettingItem(
            id = "number_key_first",
            category = SettingsCategory.Keys,
            sectionTitle = "最下面一排",
            title = "互换符号键和数字键",
            subtitle = "",
            targetKey = "ifb_keys_bottom_row",
            keywords = "交换符号键和数字键的位置 符号 数字 分离 互换 顺序 左下角 123 fh sz jh"
        ),
        SearchableSettingItem(
            id = "split_key_shape",
            category = SettingsCategory.Keys,
            sectionTitle = "最下面一排",
            title = "符号键与数字键形状",
            subtitle = "",
            targetKey = "ifb_split_key_shape",
            keywords = "符号键和数字键的形状 符号 数字 圆角 圆 方 形状 123 fh sz xz"
        ),
        SearchableSettingItem(
            id = "return_long_press",
            category = SettingsCategory.Keys,
            sectionTitle = "最下面一排",
            title = "长按回车",
            subtitle = "",
            targetKey = "ifb_return_long_press",
            keywords = "回车 换行 长按 发送 悬浮 enter return newline hc hh"
        ),
        SearchableSettingItem(
            id = "keys_haptic_press",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "按键振动",
            subtitle = "",
            targetKey = "haptic_on_keypress",
            keywords = "按键振动反馈 震动 振动 触感 马达 反馈 haptic vibrate zd cg zhendong"
        ),
        SearchableSettingItem(
            id = "keys_haptic_style",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "振动手感",
            subtitle = "",
            targetKey = "ifb_haptic_style",
            keywords = "震动 振动 手感 太强 太重 轻 清脆 马达 触感 haptic zdsg shougan"
        ),
        SearchableSettingItem(
            id = "keys_haptic_strength",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "振动强度",
            subtitle = "",
            targetKey = "ifb_haptic_strength",
            keywords = "震动 振动 强度 力度 太强 太弱 轻重 haptic strength zdqd"
        ),
        SearchableSettingItem(
            id = "keys_haptic_up",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "松开按键时再次振动",
            subtitle = "",
            targetKey = "haptic_on_keyup",
            keywords = "松手时二次轻振 松手 抬起 震动 振动 回弹 keyup haptic"
        ),
        SearchableSettingItem(
            id = "keys_haptic_repeat",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "连续操作步进振动",
            subtitle = "连续删除或移动光标时逐步振动",
            targetKey = "haptic_on_repeat",
            keywords = "退格 连续 步进 震动 振动 repeat haptic"
        ),
        SearchableSettingItem(
            id = "keys_vibe_ms",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "按键振动时长",
            subtitle = "",
            targetKey = "button_vibration_press_milliseconds",
            keywords = "震动时长 振动时长 毫秒 vibration duration ms zdsc"
        ),
        SearchableSettingItem(
            id = "keys_vibe_amp",
            category = SettingsCategory.Feedback,
            sectionTitle = "振动",
            title = "按键振动强度",
            subtitle = "",
            targetKey = "button_vibration_press_amplitude",
            keywords = "震动强度 振动强度 触感强度 力度 振幅 amplitude intensity zdqd"
        ),
        SearchableSettingItem(
            id = "keys_sound",
            category = SettingsCategory.Feedback,
            sectionTitle = "按键音",
            title = "按键音",
            subtitle = "",
            targetKey = "sound_on_keypress",
            keywords = "声音 音效 按键音 sound audio sy yx ajy"
        ),
        SearchableSettingItem(
            id = "keys_sound_vol",
            category = SettingsCategory.Feedback,
            sectionTitle = "按键音",
            title = "按键音量",
            subtitle = "",
            targetKey = "button_sound_volume",
            keywords = "音量 声音 音效 volume sound yl"
        ),
        SearchableSettingItem(
            id = "keys_global_hotkey",
            category = SettingsCategory.Physical,
            sectionTitle = "快捷键",
            title = "全局选项与实体键盘快捷键",
            subtitle = "",
            targetKey = "ifb_keys_global_config",
            keywords = "快捷键 实体键盘 全局选项 翻页 ctrl shift tab hotkey global kjj stjp"
        ),

        SearchableSettingItem(
            id = "cand_horizontal",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "横向候选栏样式",
            subtitle = "",
            targetKey = "horizontal_candidate_style",
            keywords = "候选栏 横向 候选条 排列 candidate horizontal hx hxl"
        ),
        SearchableSettingItem(
            id = "cand_font_size",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "候选字号",
            subtitle = "",
            targetKey = "ifb_candidate_font_size",
            keywords = "候选词字体大小 候选字号 候选字大小 候选词大小 候选栏字号 candidate font size hxzh ztdx"
        ),
        SearchableSettingItem(
            id = "cand_weight",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "候选字粗细",
            subtitle = "",
            targetKey = "ifb_candidate_weight",
            keywords = "候选字粗细 加粗 粗体 字太细 看不清 bold weight hxzcx cuxi"
        ),
        SearchableSettingItem(
            id = "cand_show_pinyin",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "候选词后显示拼音",
            subtitle = "",
            targetKey = "ifb_candidate_show_pinyin",
            keywords = "候选词后面显示拼音 拼音 注释 提示 候选 九键 隐藏 comment pinyin hxpy pyzs"
        ),
        SearchableSettingItem(
            id = "cand_preedit_inline",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "在输入框中显示拼音",
            subtitle = "隐藏键盘上方的拼音栏",
            targetKey = "ifb_preedit_inline",
            keywords = "拼音写在输入框里 内嵌 嵌入 预编辑 拼音 编码 输入框 光标 inline preedit nq qr pyxs"
        ),
        SearchableSettingItem(
            id = "cand_expanded_style",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "展开候选样式",
            subtitle = "",
            targetKey = "expanded_candidate_style",
            keywords = "展开候选 多行候选 布局 样式 expanded candidate zkhx"
        ),
        SearchableSettingItem(
            id = "cand_grid_span",
            category = SettingsCategory.Candidates,
            sectionTitle = "候选栏",
            title = "候选网格列数",
            subtitle = "",
            targetKey = "expanded_candidate_grid_span_count_portrait",
            keywords = "展开候选网格列数（竖屏 / 横屏） 候选 网格 列数 竖屏 横屏 展开 candidate grid span hx wg"
        ),
        SearchableSettingItem(
            id = "cand_touch_model",
            category = SettingsCategory.Keys,
            sectionTitle = "防误触",
            title = "触控偏移记录",
            subtitle = "查看或重置已学习的按键偏移",
            targetKey = "ifb_touch_model",
            keywords = "触摸习惯（邻键纠错） 邻键纠错 拼写纠错 纠错 容错 落点 触摸习惯 typo correction jc cmxg"
        ),
        SearchableSettingItem(
            id = "cand_rime_fuzzy",
            category = SettingsCategory.Languages,
            sectionTitle = "中文",
            title = "模糊音",
            subtitle = "",
            targetKey = "ifb_cand_rime_fuzzy",
            keywords = "模糊音 原音优先 自然排序 候选排序 平翘舌 前后鼻音 zh ch sh z c s n l f h r l an ang en eng in ing 双拼 全拼 fuzzy mhy mohuyin pqs qhby yyyx"
        ),
        SearchableSettingItem(
            id = "cand_win_mode",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "显示悬浮候选窗口",
            subtitle = "",
            targetKey = "show_candidates_window",
            keywords = "悬浮候选窗 实体键盘 候选窗口 floating candidates xfhxc hxc"
        ),
        SearchableSettingItem(
            id = "cand_win_orientation",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "悬浮候选窗排列方向",
            subtitle = "",
            targetKey = "candidates_window_orientation",
            keywords = "候选窗 方向 横排 竖排 orientation hxc"
        ),
        SearchableSettingItem(
            id = "cand_win_min_width",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "悬浮候选窗最小宽度",
            subtitle = "",
            targetKey = "candidates_window_min_width",
            keywords = "候选窗 宽度 最小宽度 width"
        ),
        SearchableSettingItem(
            id = "cand_win_padding",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "悬浮候选窗内边距",
            subtitle = "",
            targetKey = "candidates_window_padding",
            keywords = "候选窗 内边距 间距 padding"
        ),
        SearchableSettingItem(
            id = "cand_win_font_size",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "悬浮候选窗字号",
            subtitle = "",
            targetKey = "candidates_window_font_size",
            keywords = "候选字号 字体大小 候选窗 font size zh ztdx"
        ),
        SearchableSettingItem(
            id = "cand_win_radius",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "悬浮候选窗圆角",
            subtitle = "",
            targetKey = "candidates_window_radius",
            keywords = "候选窗 圆角 半径 radius yj"
        ),
        SearchableSettingItem(
            id = "cand_win_item_pad",
            category = SettingsCategory.Physical,
            sectionTitle = "悬浮候选窗",
            title = "悬浮候选词条间距",
            subtitle = "",
            targetKey = "candidates_item_padding_vertical",
            keywords = "候选 词条 间距 padding vertical horizontal"
        ),
        SearchableSettingItem(
            id = "cand_emoji_skin",
            category = SettingsCategory.Candidates,
            sectionTitle = "表情与符号",
            title = "表情默认肤色",
            subtitle = "",
            targetKey = "default_emoji_skin_tone",
            keywords = "肤色 表情 符号 emoji skin tone fs bq"
        ),
        SearchableSettingItem(
            id = "cand_emoji_unsupported",
            category = SettingsCategory.Candidates,
            sectionTitle = "表情与符号",
            title = "隐藏系统不支持的表情",
            subtitle = "",
            targetKey = "hide_unsupported_emojis",
            keywords = "豆腐块 表情 符号 emoji 隐藏 不支持 unsupported bq"
        ),

        SearchableSettingItem(
            id = "look_theme_gallery",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘皮肤",
            title = "皮肤",
            subtitle = "",
            targetKey = "ifb_look_theme_gallery",
            keywords = "皮肤 主题 简洁 现代 素净 纯黑 壁纸 导入 导出 分享 import export 配色 颜色 种子色 背景 图片 自定义主题 monet 陶土 暖橙 theme skin color pf zt ps ys pifu zhuti"
        ),
        SearchableSettingItem(
            id = "look_follow_dark",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘皮肤",
            title = "跟随系统外观",
            subtitle = "",
            targetKey = "follow_system_dark_mode",
            keywords = "跟随系统深浅色模式 深色 浅色 暗黑 夜间 模式 跟随系统 dark light night ss qs ah"
        ),
        SearchableSettingItem(
            id = "look_light_theme",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘皮肤",
            title = "浅色皮肤",
            subtitle = "",
            targetKey = "ifb_look_theme_gallery",
            keywords = "浅色时用的皮肤 浅色 主题 皮肤 白天 light theme qs pf"
        ),
        SearchableSettingItem(
            id = "look_dark_theme",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘皮肤",
            title = "深色皮肤",
            subtitle = "",
            targetKey = "ifb_look_theme_gallery",
            keywords = "深色时用的皮肤 深色 主题 皮肤 暗黑 夜间 dark theme ss pf"
        ),
        SearchableSettingItem(
            id = "look_kb_resize_drag",
            category = SettingsCategory.Size,
            sectionTitle = "高度",
            title = "调整键盘尺寸",
            subtitle = "",
            targetKey = "ifb_resize_drag",
            keywords = "拖动调整键盘大小 拖动 高度 大小 调整 预览 键盘大小 resize drag height td gd dx"
        ),
        SearchableSettingItem(
            id = "look_kb_height",
            category = SettingsCategory.Size,
            sectionTitle = "高度",
            title = "键盘高度",
            subtitle = "",
            targetKey = "keyboard_height_percent",
            keywords = "键盘高度（竖屏 / 横屏） 高度 尺寸 大小 缩放 键盘高度 height size gd cc"
        ),
        SearchableSettingItem(
            id = "look_kb_height_base",
            category = SettingsCategory.Size,
            sectionTitle = "高度",
            title = "键盘高度计算基准",
            subtitle = "",
            targetKey = "keyboard_height_percent_base",
            keywords = "高度 基准 gboard 屏幕比例 height base gd"
        ),
        SearchableSettingItem(
            id = "look_kb_side_pad",
            category = SettingsCategory.Size,
            sectionTitle = "留白",
            title = "键盘左右边距",
            subtitle = "",
            targetKey = "keyboard_side_padding",
            keywords = "边距 左右 留白 宽度 padding side bj"
        ),
        SearchableSettingItem(
            id = "look_kb_bottom_pad",
            category = SettingsCategory.Size,
            sectionTitle = "留白",
            title = "键盘底部边距",
            subtitle = "",
            targetKey = "keyboard_bottom_padding",
            keywords = "底部 边距 抬高 留白 bottom padding bj"
        ),
        SearchableSettingItem(
            id = "look_kb_flush_bottom",
            category = SettingsCategory.Size,
            sectionTitle = "留白",
            title = "键盘贴底",
            subtitle = "不为系统手势区域预留空白",
            targetKey = "ifb_flush_bottom",
            keywords = "贴到屏幕最底下 贴底 底部 空白 小白条 手势条 导航条 留白 缝隙 bottom gap flush td kb"
        ),
        SearchableSettingItem(
            id = "look_key_border",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "边框与间距",
            title = "按键边框",
            subtitle = "",
            targetKey = "key_border",
            keywords = "边框 底色 gboard 键帽 key border bk"
        ),
        SearchableSettingItem(
            id = "look_key_border_stroke",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "边框与间距",
            title = "按键描边",
            subtitle = "",
            targetKey = "key_border_stroke",
            keywords = "按键边缘细描边 描边 边框 线条 stroke mb"
        ),
        SearchableSettingItem(
            id = "look_follow_host",
            category = SettingsCategory.Appearance,
            sectionTitle = "跟随应用",
            title = "键盘颜色跟随应用",
            subtitle = "",
            targetKey = "ifb_follow_host_appearance",
            keywords = "取色 跟随应用 深色 浅色 背景 颜色 协调 qs gsyy"
        ),
        SearchableSettingItem(
            id = "look_keep_key_color",
            category = SettingsCategory.Appearance,
            sectionTitle = "跟随应用",
            title = "功能键保留主题色",
            subtitle = "",
            targetKey = "ifb_keep_key_color",
            keywords = "主题色 按键也跟随应用 保留 功能键 回车 取色 跟随应用 颜色 zts"
        ),
        SearchableSettingItem(
            id = "look_panel_corners",
            category = SettingsCategory.Appearance,
            sectionTitle = "面板质感",
            title = "键盘顶部圆角",
            subtitle = "",
            targetKey = "ifb_panel_corners",
            keywords = "圆角 直角 面板 顶部 边缘 外观 dbyj yj"
        ),
        SearchableSettingItem(
            id = "look_square_apps",
            category = SettingsCategory.Appearance,
            sectionTitle = "面板质感",
            title = "直角键盘应用列表",
            subtitle = "",
            targetKey = "ifb_square_apps",
            keywords = "用直角的应用 直角 圆角 黑名单 单独 应用 黑角 缺口 zjyy hmd"
        ),
        SearchableSettingItem(
            id = "look_preedit_place",
            category = SettingsCategory.Appearance,
            sectionTitle = "面板质感",
            title = "拼音位置",
            subtitle = "",
            targetKey = "ifb_preedit_place",
            keywords = "拼音的位置 拼音 对齐 气泡 胶囊 预编辑 候选 位置 pydwz pinyin dq"
        ),
        SearchableSettingItem(
            id = "look_theme_panel",
            category = SettingsCategory.Appearance,
            sectionTitle = "跟随应用",
            title = "键盘底板使用主题色",
            subtitle = "仅在关闭颜色跟随后生效",
            targetKey = "ifb_theme_panel",
            keywords = "整块键盘用主题色 动态取色 壁纸 底板 灰白 整块 颜色 主题色 dtqs"
        ),
        SearchableSettingItem(
            id = "look_border_beam",
            category = SettingsCategory.Appearance,
            sectionTitle = "流光和动画",
            title = "边框流光",
            subtitle = "",
            targetKey = "ifb_border_beam",
            keywords = "流光 跑马灯 边框 发光 光效 动画 边缘 bklg pmd"
        ),
        SearchableSettingItem(
            id = "look_exact_color",
            category = SettingsCategory.Appearance,
            sectionTitle = "跟随应用",
            title = "精确取色",
            subtitle = "需授予无障碍权限",
            targetKey = "ifb_exact_color",
            keywords = "取色 吸色 颜色 背景 无障碍 截屏 协调 jqqs qs"
        ),
        SearchableSettingItem(
            id = "look_glass_effect",
            category = SettingsCategory.Appearance,
            sectionTitle = "面板质感",
            title = "液态玻璃效果",
            subtitle = "",
            targetKey = "ifb_glass_effect",
            keywords = "液态玻璃 毛玻璃 模糊 透明 glass blur ytbl bl"
        ),
        SearchableSettingItem(
            id = "look_glass_clear",
            category = SettingsCategory.Appearance,
            sectionTitle = "面板质感",
            title = "玻璃透明度",
            subtitle = "",
            targetKey = "ifb_glass_auto",
            keywords = "液态玻璃 透明度 通透 浓淡 半透明 glass opacity alpha tmd bl"
        ),
        SearchableSettingItem(
            id = "look_key_text_scale",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "按键上的字",
            title = "字母大小",
            subtitle = "",
            targetKey = "ifb_key_text_scale",
            keywords = "字号 字体大小 字母 大小 放大 缩小 zmdx zh ztdx"
        ),
        SearchableSettingItem(
            id = "look_key_font",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "按键上的字",
            title = "字母字体",
            subtitle = "",
            targetKey = "ifb_key_font",
            keywords = "字体 粗细 字重 加粗 系统字体 font weight zt cx jc"
        ),
        SearchableSettingItem(
            id = "look_key_margin_h",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "边框与间距",
            title = "按键水平间距",
            subtitle = "",
            targetKey = "key_horizontal_margin",
            keywords = "按键间距 水平 左右 缝隙 horizontal margin jj"
        ),
        SearchableSettingItem(
            id = "look_key_margin_v",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "边框与间距",
            title = "按键垂直间距",
            subtitle = "",
            targetKey = "key_vertical_margin",
            keywords = "按键间距 垂直 上下 缝隙 vertical margin jj"
        ),
        SearchableSettingItem(
            id = "look_letter_key_shape",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "形状",
            title = "字母键盘按键形状",
            subtitle = "",
            targetKey = "ifb_letter_key_shape",
            keywords = "形状 预设 样式 圆角 方角 直角 大圆角 胶囊 26键 字母 按键 xz ys fj yj"
        ),
        SearchableSettingItem(
            id = "look_grid_key_shape",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "形状",
            title = "九键按键形状",
            subtitle = "",
            targetKey = "ifb_grid_key_shape",
            keywords = "九键 九宫格 数字 形状 预设 方角 圆角 大圆角 t9 jj xz fj yj"
        ),
        SearchableSettingItem(
            id = "look_english_compact_layout",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "字母键盘",
            title = "英文键盘紧凑布局",
            subtitle = "",
            targetKey = "ifb_english_compact_layout",
            keywords = "英语 26键 第二排 留白 缩进 底排 逗号 地球 空格 ywjp jcbj english compact qwerty"
        ),
        SearchableSettingItem(
            id = "t9_swap_return",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "数字键盘",
            title = "九键回车键置于底排",
            subtitle = "",
            targetKey = "ifb_t9_swap_return",
            keywords = "九宫格 确认 换行 发送 对调 底排 布局 t9"
        ),
        SearchableSettingItem(
            id = "look_number_pad_wide_punct",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "数字键盘",
            title = "加宽九宫格数字键盘的逗号和句号键",
            subtitle = "",
            targetKey = "ifb_number_pad_wide_punct",
            keywords = "九宫格数字键盘：逗号、句号加宽 数字键盘 九宫格 小键盘 逗号 句号 小数点 宽 大 退格 布局 排列 sz szjp dh jh"
        ),
        SearchableSettingItem(
            id = "look_number_strip",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "数字键盘",
            title = "数字键盘左侧符号",
            subtitle = "",
            targetKey = "ifb_number_strip",
            keywords = "数字键盘左边的符号 数字键盘 左边 符号 自定义 常用 加减乘除 记账 sz zb fh zdy"
        ),
        SearchableSettingItem(
            id = "look_t9_strip",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "数字键盘",
            title = "九键左侧标点",
            subtitle = "",
            targetKey = "ifb_t9_strip",
            keywords = "九键左边的标点 九键 九宫格 左边 标点 符号 自定义 常用 t9 jj zb bd zdy"
        ),
        SearchableSettingItem(
            id = "look_dual_hint_letter",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "角标与效果",
            title = "上下均有标注时的字母位置",
            subtitle = "",
            targetKey = "ifb_dual_hint_letter",
            keywords = "上下都有小字时，字母放在 上滑 下滑 小字 字母 居中 靠上 压住 对齐 角标 sh xh jz"
        ),
        SearchableSettingItem(
            id = "look_hint_only_custom",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "角标与效果",
            title = "仅显示自定义滑动标注",
            subtitle = "",
            targetKey = "ifb_hint_only_custom",
            keywords = "上下滑只标自己设过的 上滑 下滑 小字 角标 隐藏 干净 自定义 sh xh jb"
        ),
        SearchableSettingItem(
            id = "look_key_radius",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "形状",
            title = "按键圆角",
            subtitle = "",
            targetKey = "key_radius",
            keywords = "按键圆角大小 圆角 半径 药丸 方形 方角 直角 key radius yj fj"
        ),
        SearchableSettingItem(
            id = "look_key_pill",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "形状",
            title = "胶囊形回车键与 ?123 键",
            subtitle = "",
            targetKey = "ifb_key_pill_shape",
            keywords = "回车和 ?123 用胶囊形 胶囊 药丸 圆形 回车 方角 直角 圆角 pill jn fj"
        ),
        SearchableSettingItem(
            id = "look_text_edit_radius",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "面板圆角",
            title = "文本编辑按钮圆角",
            subtitle = "",
            targetKey = "text_editing_button_radius",
            keywords = "文本编辑 圆角 按钮 radius yj"
        ),
        SearchableSettingItem(
            id = "look_clip_radius",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "面板圆角",
            title = "剪贴板条目圆角",
            subtitle = "",
            targetKey = "clipboard_entry_radius",
            keywords = "剪贴板 圆角 卡片 clipboard radius yj"
        ),
        SearchableSettingItem(
            id = "look_punct_pos",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "角标与效果",
            title = "滑动标注位置",
            subtitle = "",
            targetKey = "punctuation_position",
            keywords = "滑动的内容标在键上哪里 标点位置 上滑 下滑 显示 角标 副标 数字 符号 提示 键帽 右上角 punctuation position fb sz"
        ),
        SearchableSettingItem(
            id = "look_navbar_bg",
            category = SettingsCategory.Appearance,
            sectionTitle = "面板质感",
            title = "系统导航栏背景",
            subtitle = "",
            targetKey = "navbar_background",
            keywords = "导航栏 小白条 底部 背景 navbar dhl"
        ),
        SearchableSettingItem(
            id = "look_ripple",
            category = SettingsCategory.KeyStyle,
            sectionTitle = "角标与效果",
            title = "按键水波纹",
            subtitle = "",
            targetKey = "key_ripple_effect",
            keywords = "水波纹 波纹 涟漪 动画 动效 ripple sbw"
        ),
        SearchableSettingItem(
            id = "look_app_accent",
            category = SettingsCategory.Appearance,
            sectionTitle = "颜色",
            title = "主色",
            subtitle = "",
            targetKey = "ifb_app_accent",
            keywords = "主色 强调色 主题色 颜色 壁纸 莫奈 动态取色 自定义 调色 取色器 色盘 accent color monet zs ztys"
        ),
        SearchableSettingItem(
            id = "look_unified_color",
            category = SettingsCategory.Appearance,
            sectionTitle = "颜色",
            title = "应用与键盘共用主色",
            subtitle = "",
            targetKey = "ifb_unified_color",
            keywords = "软件和键盘用同一个颜色 同步 统一 合并 分开 主题色 键盘颜色 软件颜色 主色 皮肤 theme color sync tb zts"
        ),
        SearchableSettingItem(
            id = "look_accent_on_keyboard",
            category = SettingsCategory.Appearance,
            sectionTitle = "键盘皮肤",
            title = "键盘菜单使用主色",
            subtitle = "",
            targetKey = "ifb_accent_on_keyboard",
            keywords = "键盘菜单用主色 磁贴 开启颜色 主色 强调色 菜单 面板 动态取色 tile accent ct"
        ),
        SearchableSettingItem(
            id = "look_disable_anim",
            category = SettingsCategory.Appearance,
            sectionTitle = "流光和动画",
            title = "关闭过渡动画",
            subtitle = "",
            targetKey = "disable_animation",
            keywords = "动画 省电 性能 过渡 关闭动画 animation dh"
        ),

        SearchableSettingItem(
            id = "sync_clip_toggle",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "剪贴板同步",
            subtitle = "",
            targetKey = "ifb_sync_clip_enabled",
            keywords = "剪贴板同步（手机 ⇄ 电脑） 剪贴板 同步 手机 电脑 跨设备 clipboard sync jtb tb jiantieban"
        ),
        SearchableSettingItem(
            id = "sync_master",
            category = SettingsCategory.Sync,
            sectionTitle = "同步",
            title = "启用同步",
            subtitle = "关闭后停止剪贴板同步、词库同步及文件传输",
            targetKey = Features.PREF_SYNC,
            keywords = "同步 总开关 关闭 开启 sync tb kg"
        ),
        SearchableSettingItem(
            id = "sync_method",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "同步方式",
            subtitle = "切换后保留原配置",
            targetKey = SyncPlan.PREF_METHOD,
            keywords = "更换同步方式 同步方式 主同步 cloudflare webdav onedrive 局域网 wifi 更换 tbfs"
        ),
        SearchableSettingItem(
            id = "sync_clip_pairing",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "配对码",
            subtitle = "",
            targetKey = "ifb_clip_pairing",
            keywords = "配对 配对码 钥匙 指纹 加密 pairing code pd pdm"
        ),
        SearchableSettingItem(
            id = "sync_relay_url",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "中转地址",
            subtitle = "",
            targetKey = ClipSync.PREF_RELAY_URL,
            keywords = "中继服务器地址 云中转 中转 自建中继服务器 cloudflare workers relay 外网 跨网络 实时 yzz zz"
        ),
        SearchableSettingItem(
            id = "sync_webdav_account",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "WebDAV 服务器与账号",
            subtitle = "",
            targetKey = "ifb_webdav_user",
            keywords = "WebDAV 服务器和账号 webdav koofr 坚果云 网盘 nextcloud 群晖 自建 服务器 地址 账号 密码 文件夹 jgy wp zh mm"
        ),
        SearchableSettingItem(
            id = "sync_webdav_test",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "测试 WebDAV 连接",
            subtitle = "",
            targetKey = "ifb_webdav_test",
            keywords = "测试连接 验证 webdav test connection cslj"
        ),
        SearchableSettingItem(
            id = "sync_onedrive",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "OneDrive 账号",
            subtitle = "",
            targetKey = "ifb_sync_onedrive",
            keywords = "onedrive 微软 云 跨网络 外网 中转 登录 microsoft"
        ),
        SearchableSettingItem(
            id = "sync_backup",
            category = SettingsCategory.Sync,
            sectionTitle = "主同步",
            title = "备用同步",
            subtitle = "",
            targetKey = SyncPlan.PREF_BACKUP,
            keywords = "备用 备份 同步 webdav onedrive backup bytb"
        ),
        SearchableSettingItem(
            id = "sync_auto",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "自动同步时间",
            subtitle = "",
            targetKey = SyncPlan.PREF_AUTO_INTERVAL,
            keywords = "自动同步的时间 自动同步 每日 每天 定时 间隔 次数 时间 auto sync daily zdtb"
        ),
        SearchableSettingItem(
            id = "sync_auto_wifi",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "仅在 Wi-Fi 下自动同步",
            subtitle = "",
            targetKey = SyncPlan.PREF_AUTO_WIFI,
            keywords = "只在 Wi-Fi 下自动同步 wifi 流量 自动同步 无线 ll"
        ),
        SearchableSettingItem(
            id = "keys_swipe_distance",
            category = SettingsCategory.Gestures,
            sectionTitle = "按键滑动",
            title = "滑动距离",
            subtitle = "",
            targetKey = "ifb_keys_swipe_actions",
            keywords = "要滑多远 下滑 距离 灵敏度 误触 swipe xh lmd"
        ),
        SearchableSettingItem(
            id = "keys_glide_sensitivity",
            category = SettingsCategory.Gestures,
            sectionTitle = "滑行输入",
            title = "滑行输入触发灵敏度",
            subtitle = "",
            targetKey = "glide_sensitivity",
            keywords = "滑行 灵敏度 误触 glide hx lmd"
        ),
        SearchableSettingItem(
            id = "keys_smart_target",
            category = SettingsCategory.Keys,
            sectionTitle = "防误触",
            title = "盲打纠错",
            subtitle = "根据触点位置判断相邻按键",
            targetKey = "ifb_smart_target",
            keywords = "盲打纠正 盲打 误触 纠错 纠正 点错 猜键 智能 smart typo md wc"
        ),
        SearchableSettingItem(
            id = "adv_cloud_backup",
            category = SettingsCategory.Backup,
            sectionTitle = "备份与恢复",
            title = "备份到云端",
            subtitle = "",
            targetKey = "ifb_adv_cloud_backup",
            keywords = "备份 云端 密码 配对 换手机 backup cloud bf"
        ),
        SearchableSettingItem(
            id = "adv_cloud_restore",
            category = SettingsCategory.Backup,
            sectionTitle = "备份与恢复",
            title = "从云端恢复",
            subtitle = "",
            targetKey = "ifb_adv_cloud_restore",
            keywords = "恢复 还原 云端 密码 配对 换手机 restore hf"
        ),
        SearchableSettingItem(
            id = "clip_keep",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "剪贴板记录保留时长",
            subtitle = "",
            targetKey = "clipboard_keep",
            keywords = "剪贴板记录保留多久 剪贴板 保留 清理 过期 时间 天 jtb bl ql"
        ),
        SearchableSettingItem(
            id = "clip_panel_sync",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "在剪贴板中显示连接状态",
            subtitle = "",
            targetKey = ClipboardSyncBarState.PREF_SHOW_PANEL_SYNC,
            keywords = "键盘剪贴板里显示连接信息 剪贴板 同步 状态 面板 jtb tb"
        ),
        SearchableSettingItem(
            id = "tablet_cursor",
            category = SettingsCategory.Tablet,
            sectionTitle = "双指手势",
            title = "双指滑动移动光标",
            subtitle = "",
            targetKey = "ifb_tablet_cursor_pad",
            keywords = "平板 双指 光标 触控板 ipad tablet cursor pb gb"
        ),
        SearchableSettingItem(
            id = "clip_sync_shots",
            category = SettingsCategory.Clipboard,
            sectionTitle = "和其他设备同步",
            title = "同步截图",
            subtitle = "",
            targetKey = ClipSync.PREF_SHOTS,
            keywords = "截图也同步 截图 截屏 同步 电脑 screenshot jt jp"
        ),
        SearchableSettingItem(
            id = "clip_sync_save_images",
            category = SettingsCategory.Clipboard,
            sectionTitle = "和其他设备同步",
            title = "接收的图片保存至相册",
            subtitle = "",
            targetKey = ClipSync.PREF_SAVE_IMAGES,
            keywords = "收到的图片存到相册 图片 相册 保存 下载 同步 临时 电脑 album photo tp xc bc"
        ),
        SearchableSettingItem(
            id = "clip_sync_pins",
            category = SettingsCategory.Clipboard,
            sectionTitle = "和其他设备同步",
            title = "同步固定内容",
            subtitle = "同步固定、取消固定和删除操作",
            targetKey = org.fcitx.fcitx5.android.ifboard.clipsync.PinSync.PREF_ON,
            keywords = "固定的内容也同步 固定 置顶 收藏 剪贴板 同步 pin gd zd"
        ),
        SearchableSettingItem(
            id = "clip_tiles",
            category = SettingsCategory.Clipboard,
            sectionTitle = "和其他设备同步",
            title = "控制中心按钮",
            subtitle = "",
            targetKey = "ifb_clip_tiles",
            keywords = "控制中心 快捷设置 磁贴 下拉 通知栏 同步 上传 下载 tile kzzx"
        ),
        SearchableSettingItem(
            id = "phone_landscape_split",
            category = SettingsCategory.Size,
            sectionTitle = "手机横屏",
            title = "分体键盘",
            subtitle = "",
            targetKey = "ifb_landscape_split",
            keywords = "左右分开 横屏 分栏 分体 分屏 左右 两边 landscape split hp fl"
        ),
        SearchableSettingItem(
            id = "phone_landscape_split_gesture",
            category = SettingsCategory.Size,
            sectionTitle = "手机横屏",
            title = "双指缩放切换分体布局",
            subtitle = "",
            targetKey = "ifb_landscape_split_gesture",
            keywords = "双指拉开分开、捏拢合并 横屏 双指 手势 分体 分栏 split gesture hp"
        ),
        SearchableSettingItem(
            id = "phone_side_pad",
            category = SettingsCategory.Size,
            sectionTitle = "横屏数字区",
            title = "数字区",
            subtitle = "",
            targetKey = "ifb_side_pad",
            keywords = "横屏 数字 小键盘 九宫格 左边 右边 number pad szq hp"
        ),
        SearchableSettingItem(
            id = "tablet_side_pad",
            category = SettingsCategory.Tablet,
            sectionTitle = "数字区",
            title = "数字区",
            subtitle = "",
            targetKey = "ifb_side_pad",
            keywords = "平板 数字 小键盘 九宫格 左边 右边 number pad szq pb"
        ),
        SearchableSettingItem(
            id = "tablet_split",
            category = SettingsCategory.Tablet,
            sectionTitle = "左右分体键盘",
            title = "分体键盘",
            subtitle = "",
            targetKey = "ifb_tablet_split",
            keywords = "左右分体键盘 平板 分体 分离 左右 两半 split pb ft"
        ),
        SearchableSettingItem(
            id = "tablet_split_gesture",
            category = SettingsCategory.Tablet,
            sectionTitle = "双指手势",
            title = "双指缩放切换分体布局",
            subtitle = "",
            targetKey = "ifb_tablet_split_gesture",
            keywords = "双指拉开分体、捏拢合并 平板 双指 手势 分体 split gesture pb"
        ),
        SearchableSettingItem(
            id = "tablet_split_gap",
            category = SettingsCategory.Tablet,
            sectionTitle = "左右分体键盘",
            title = "分体间距",
            subtitle = "",
            targetKey = "ifb_tablet_split_gap",
            keywords = "中间空多宽 平板 分体 宽度 间距 gap pb"
        ),
        SearchableSettingItem(
            id = "tablet_glide_floating",
            category = SettingsCategory.Tablet,
            sectionTitle = "滑行输入",
            title = "悬浮键盘滑行输入",
            subtitle = "",
            targetKey = "ifb_glide_floating",
            keywords = "悬浮时可以滑行 平板 悬浮 小键盘 滑行 glide floating pb hx"
        ),
        SearchableSettingItem(
            id = "device_type",
            category = SettingsCategory.About,
            sectionTitle = "帮助与文档",
            title = "设备类型",
            subtitle = "",
            targetKey = DeviceType.PREF,
            keywords = "设备 类型 手机 平板 识别 device tablet phone sb"
        ),
        SearchableSettingItem(
            id = "sync_transfer",
            category = SettingsCategory.Sync,
            sectionTitle = "同步内容",
            title = "文件传输与记录",
            subtitle = "",
            targetKey = "ifb_open_transfer",
            keywords = "发送文件与收发记录 传输文件 传输 文件 发送 接收 互传 照片 相册 transfer localsend cswj wj chuanshuwenjian"
        ),
        SearchableSettingItem(
            id = "sync_webdav_now",
            category = SettingsCategory.Sync,
            sectionTitle = "同步",
            title = "立即同步",
            subtitle = "",
            targetKey = "ifb_webdav_sync_now",
            keywords = "立即同步词库、设置与习惯 立即同步 同步 词库 词频 上传 下载 sync now ljtb tb"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_enable",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "启用剪贴板",
            subtitle = "",
            targetKey = "clipboard_enable",
            keywords = "剪贴板总开关 剪贴板 历史 记录 复制 截图 clipboard listening jtb ls"
        ),
        SearchableSettingItem(
            id = "clip_screenshots",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "将截图加入剪贴板",
            subtitle = "",
            targetKey = "ifb_clip_screenshots_here",
            keywords = "截图也放进剪贴板 截图 截屏 照片 权限 图片 相册 screenshot photo jt jp zpqx"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_limit",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "剪贴板记录上限",
            subtitle = "不含固定内容",
            targetKey = "clipboard_limit",
            keywords = "剪贴板历史保留条数 剪贴板 条数 上限 数量 历史 limit jtb"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_suggest",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "工具栏快捷粘贴",
            subtitle = "",
            targetKey = "clipboard_suggestion",
            keywords = "工具栏显示剪贴板快捷粘贴 快捷粘贴 胶囊 剪贴板 粘贴 工具栏 suggestion kjzt"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_timeout",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "快捷粘贴提示保留时间",
            subtitle = "",
            targetKey = "clipboard_item_timeout",
            keywords = "剪贴板 超时 保留时间 自动隐藏 timeout"
        ),
        SearchableSettingItem(
            id = "clip_paste_once",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "显示「粘贴并删除」按钮",
            subtitle = "粘贴后同时删除已连接设备上的该条记录",
            targetKey = "clipboard_paste_once",
            keywords = "粘贴并删除 一次性 验证码 阅后即焚 自动删除 paste once delete ztbsc yzm"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_return",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "粘贴后返回键盘",
            subtitle = "",
            targetKey = "clipboard_return_after_paste",
            keywords = "剪贴板粘贴后自动返回键盘 粘贴 返回 剪贴板 return paste"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_mask",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "隐藏敏感内容",
            subtitle = "以圆点遮盖密码、验证码等内容",
            targetKey = "clipboard_mask_sensitive",
            keywords = "遮挡敏感剪贴板内容 敏感 隐私 密码 遮挡 剪贴板 mask sensitive ys"
        ),
        SearchableSettingItem(
            id = "sync_local_clip_clear",
            category = SettingsCategory.Clipboard,
            sectionTitle = "历史记录",
            title = "清空剪贴板历史",
            subtitle = "永久删除本机全部历史记录",
            targetKey = "ifb_sync_clear_clipboard",
            keywords = "清空剪贴板数据库 清空 删除 剪贴板 历史 数据库 clear clipboard qk jtb"
        ),

        SearchableSettingItem(
            id = "dict_chinese",
            category = SettingsCategory.Dictionary,
            sectionTitle = "中文词库",
            title = "拼音词库",
            subtitle = "",
            targetKey = "ifb_dict_chinese",
            keywords = "拼音词库（雾凇 / 万象） 词库 雾凇 万象 词典 换词库 wanxiang wusong ciku ck wx"
        ),
        SearchableSettingItem(
            id = "dict_gram_status",
            category = SettingsCategory.Dictionary,
            sectionTitle = "语法模型",
            title = "语法模型",
            subtitle = "",
            targetKey = "ifb_gram_status",
            keywords = "语法模型（下载 / 换一个） 万象 Qwen 小模型 省空间 语法模型 语言模型 长句 整句 下载 grammar wanxiang yfmx wx yufamoxing"
        ),
        SearchableSettingItem(
            id = "dict_gram_update",
            category = SettingsCategory.Dictionary,
            sectionTitle = "语法模型",
            title = "检查语法模型更新",
            subtitle = "",
            targetKey = "ifb_gram_update",
            keywords = "语法模型 更新 镜像 断点续传 grammar update yfmx"
        ),
        SearchableSettingItem(
            id = "dict_gram_delete",
            category = SettingsCategory.Dictionary,
            sectionTitle = "语法模型",
            title = "删除语法模型",
            subtitle = "",
            targetKey = "ifb_gram_delete",
            keywords = "删除 卸载 语法模型 释放空间 delete grammar sc yfmx"
        ),
        SearchableSettingItem(
            id = "dict_rime_deploy",
            category = SettingsCategory.Dictionary,
            sectionTitle = "维护",
            title = "重新部署词库",
            subtitle = "重新编译词库、输入方案和自定义短语",
            targetKey = "ifb_dict_rime_deploy",
            keywords = "重新部署 词库 rime deploy cxbs"
        ),
        SearchableSettingItem(
            id = "dict_device_id",
            category = SettingsCategory.Sync,
            sectionTitle = "更多",
            title = "本机 Rime 设备标识",
            subtitle = "",
            targetKey = "ifb_dict_device_id",
            keywords = "本机 Rime 设备号 rime 设备号 installation id 同步通道 sbh"
        ),
        SearchableSettingItem(
            id = "dict_schemas",
            category = SettingsCategory.Languages,
            sectionTitle = "中文",
            title = "输入方案",
            subtitle = "",
            targetKey = "ifb_dict_schemas",
            keywords = "方案 schema 全拼 九键 九宫格 t9 14键 18键 双拼 小鹤 自然码 微软 搜狗 紫光 万象 音形 墨奇 五笔 仓颉 速成 注音 粤语 粤拼 笔画 导入 自动补全 srfa jj sp fa wb"
        ),
        SearchableSettingItem(
            id = "dict_japanese",
            category = SettingsCategory.Languages,
            sectionTitle = "语言和键盘",
            title = "日语",
            subtitle = "",
            targetKey = "ifb_keyboard_store",
            keywords = "日语 日文 假名 罗马字 语言 japanese anthy ry yy"
        ),
        SearchableSettingItem(
            id = "lang_keyboard_store",
            category = SettingsCategory.Languages,
            sectionTitle = "语言和键盘",
            title = "添加语言和键盘",
            subtitle = "",
            targetKey = "ifb_keyboard_store",
            keywords = "语言 键盘 下载 词典 外语 小语种 匈牙利 德语 法语 西班牙 葡萄牙 意大利 俄语 希腊 土耳其 波兰 捷克 越南 印尼 language keyboard store yy jp xzl"
        ),
        SearchableSettingItem(
            id = "dict_learn_skip_on_delete",
            category = SettingsCategory.Dictionary,
            sectionTitle = "词库学习",
            title = "忽略立即删除的词",
            subtitle = "上屏后立即退格的词不计入学习记录",
            targetKey = "ifb_learn_skip_on_delete",
            keywords = "上屏 立即 删掉 删除 退格 不学习 撤销 误打 词库学习 skip delete learn sp sc bxx tg"
        ),
        SearchableSettingItem(
            id = "dict_learn_lock",
            category = SettingsCategory.Dictionary,
            sectionTitle = "词库学习",
            title = "锁定词序",
            subtitle = "暂停更新词频和学习新词",
            targetKey = "ifb_learn_lock",
            keywords = "锁定 词序 词频 不记新词 冻结 固定 排序 不学习 词库学习 lock freeze order word sdcx bjxc"
        ),
        SearchableSettingItem(
            id = "dict_candidate_learned_mark",
            category = SettingsCategory.Dictionary,
            sectionTitle = "词库学习",
            title = "已学习词标记",
            subtitle = "",
            targetKey = "ifb_candidate_learned_mark",
            keywords = "候选 已学习 标记 角标 徽标 点 笔 关闭 小点 铅笔 词库学习 candidate learned mark dot pen hx yxx bj"
        ),
        SearchableSettingItem(
            id = "dict_candidate_delete_restore",
            category = SettingsCategory.Dictionary,
            sectionTitle = "词库学习",
            title = "删除候选词后提示撤销",
            subtitle = "",
            targetKey = "ifb_candidate_delete_restore",
            keywords = "删除 候选 恢复 忘记 撤销 撤回 误删 提示条 restore deleted candidate undo schx hf wj"
        ),
        SearchableSettingItem(
            id = "dict_private",
            category = SettingsCategory.Dictionary,
            sectionTitle = "隐私模式",
            title = "隐私模式",
            subtitle = "暂停词语学习、剪贴板记录和同步",
            targetKey = "ifb_private_manual",
            keywords = "隐私 无痕 不记录 不学习 暂停 同步 剪贴板 private incognito ysms ys wh"
        ),
        SearchableSettingItem(
            id = "dict_private_auto",
            category = SettingsCategory.Dictionary,
            sectionTitle = "隐私模式",
            title = "无痕浏览时自动启用",
            subtitle = "",
            targetKey = "ifb_private_auto",
            keywords = "无痕页面里自动打开 隐私 无痕 自动 浏览器 chrome private incognito ysms wh"
        ),
        SearchableSettingItem(
            id = "dict_predict",
            category = SettingsCategory.Dictionary,
            sectionTitle = "自动联想",
            title = "下一词联想",
            subtitle = "",
            targetKey = "ifb_predict",
            keywords = "标点 问号 感叹号 猜下一个词 自动联想 联想 预测 下一个词 猜词 上屏后 predict next word suggestion zdlx lx yc"
        ),
        SearchableSettingItem(
            id = "dict_predict_amount",
            category = SettingsCategory.Dictionary,
            sectionTitle = "自动联想",
            title = "联想词数量",
            subtitle = "",
            targetKey = "ifb_predict_amount",
            keywords = "出多少 自动联想 联想 强度 数量 个数 太多 predict lx qd"
        ),
        SearchableSettingItem(
            id = "dict_predict_learn",
            category = SettingsCategory.Dictionary,
            sectionTitle = "自动联想",
            title = "优先显示常用词",
            subtitle = "",
            targetKey = "ifb_predict_learn",
            keywords = "跟着我的习惯 自动联想 联想 习惯 学习 记住 学到的词 predict learn lx xg xx"
        ),
        SearchableSettingItem(
            id = "dict_predict_hidden",
            category = SettingsCategory.Dictionary,
            sectionTitle = "自动联想",
            title = "已屏蔽的联想词",
            subtitle = "",
            targetKey = "ifb_predict_hidden",
            keywords = "不再显示的词 自动联想 联想 屏蔽 隐藏 忘记 恢复 不再显示 predict hidden lx"
        ),
        SearchableSettingItem(
            id = "dict_quick_phrase",
            category = SettingsCategory.Dictionary,
            sectionTitle = "补全与短语",
            title = "快速短语",
            subtitle = "设置缩写及对应短语",
            targetKey = "ifb_dict_quick_phrase",
            keywords = "快速短语 快捷短语 缩写 quickphrase ksdy dy"
        ),
        SearchableSettingItem(
            id = "dict_rime_ice_update",
            category = SettingsCategory.Dictionary,
            sectionTitle = "中文词库",
            title = "检查雾凇词库更新",
            subtitle = "",
            targetKey = "ifb_dict_rime_ice_update",
            keywords = "雾凇词库 · 检查更新 雾凇 词库 更新 检查更新 rime-ice wusong ws ciku ck gx"
        ),
        SearchableSettingItem(
            id = "dict_wanxiang_update",
            category = SettingsCategory.Dictionary,
            sectionTitle = "中文词库",
            title = "检查万象词库更新",
            subtitle = "",
            targetKey = "ifb_dict_wanxiang_update",
            keywords = "万象词库 · 检查更新 万象 词库 更新 检查更新 wanxiang wx ciku ck gx"
        ),
        SearchableSettingItem(
            id = "dict_completions",
            category = SettingsCategory.Dictionary,
            sectionTitle = "补全与短语",
            title = "常用语",
            subtitle = "",
            targetKey = "ifb_dict_completions",
            keywords = "补全 邮箱 地址 常用语 快捷短语 个人补全词条 换行 排序 缩写 批量导入 导出 自学习 新词 学习 个人词条 completions bq yx zxx sx"
        ),
        SearchableSettingItem(
            id = "dict_email_suffix",
            category = SettingsCategory.Dictionary,
            sectionTitle = "补全与短语",
            title = "邮箱后缀",
            subtitle = "",
            targetKey = "ifb_dict_email_suffix",
            keywords = "邮箱 后缀 @ 域名 email domain gmail qq 163 yxhz yx"
        ),
        SearchableSettingItem(
            id = "dict_learned_words",
            category = SettingsCategory.Dictionary,
            sectionTitle = "补全与短语",
            title = "已学习的词",
            subtitle = "屏蔽记录会同步至其他设备",
            targetKey = "ifb_dict_learned_words",
            keywords = "学到的词 学到的词 自学习 新词 屏蔽 删除 清除 清理 learned words block xddc zxx sc qc"
        ),
        SearchableSettingItem(
            id = "dict_custom_phrase",
            category = SettingsCategory.Dictionary,
            sectionTitle = "Fcitx 自带拼音",
            title = "拼音自定义短语",
            subtitle = "",
            targetKey = "ifb_dict_custom_phrase",
            keywords = "自定义短语 短语 置顶 custom_phrase zdy dy"
        ),
        SearchableSettingItem(
            id = "dict_pinyin_dict",
            category = SettingsCategory.Dictionary,
            sectionTitle = "中文词库",
            title = "导入词库",
            subtitle = "搜索、分类管理、独立启停与导入导出",
            targetKey = "ifb_dict_pinyin_dict",
            keywords = "拼音词典 词库 细胞词库 搜狗 导入 导出 词库管理 搜索 分类 启用 停用 条数 自定义编码 scel dict yaml txt ini zip export import pycd ck"
        ),
        SearchableSettingItem(
            id = "dict_code_place",
            category = SettingsCategory.Dictionary,
            sectionTitle = "中文词库",
            title = "自定义编码候选顺序",
            subtitle = "调整导入码表中词条的候选位置",
            targetKey = "ifb_dict_code_place",
            keywords = "自带编码的字词 音形 小鹤音形 五笔 码表 四码 单字 辅助码 自定义短语 ini 位置 第二位 mabiao yinxing"
        ),
        SearchableSettingItem(
            id = "dict_table_im",
            category = SettingsCategory.Languages,
            sectionTitle = "语言和键盘",
            title = "码表输入法",
            subtitle = "",
            targetKey = "ifb_keyboard_store",
            keywords = "码表 五笔 仓颉 table im mb"
        ),

        SearchableSettingItem(
            id = "adv_ignore_cursor",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容",
            title = "忽略系统光标位置",
            subtitle = "仅在光标位置异常时启用",
            targetKey = "ignore_system_cursor",
            keywords = "忽略系统光标 光标 忽略 兼容 cursor ignore gb"
        ),
        SearchableSettingItem(
            id = "adv_hide_key_config",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容",
            title = "隐藏快捷键配置",
            subtitle = "",
            targetKey = "hide_key_config",
            keywords = "隐藏 快捷键 配置 hide key config kjj"
        ),
        SearchableSettingItem(
            id = "adv_vivo_workaround",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容",
            title = "vivo 按键检测兼容模式",
            subtitle = "",
            targetKey = "vivo_keypress_workaround",
            keywords = "解决 vivo 按键检测问题 vivo originos 按键无反应 兼容 workaround"
        ),
        SearchableSettingItem(
            id = "adv_ignore_insets",
            category = SettingsCategory.Advanced,
            sectionTitle = "兼容",
            title = "忽略系统窗口边距",
            subtitle = "仅在键盘位置异常时启用",
            targetKey = "ignore_system_window_insets",
            keywords = "窗口边距 导航栏 全面屏 insets"
        ),
        SearchableSettingItem(
            id = "adv_browse_data",
            category = SettingsCategory.Backup,
            sectionTitle = "备份与恢复",
            title = "浏览用户数据目录",
            subtitle = "",
            targetKey = "ifb_adv_browse_data",
            keywords = "浏览 用户数据 目录 文件夹 browse data dir"
        ),
        SearchableSettingItem(
            id = "adv_backup_imported_dicts",
            category = SettingsCategory.Backup,
            sectionTitle = "备份内容",
            title = "备份手动导入词库",
            subtitle = "适用于本地和云端备份",
            targetKey = ImportedDictBackup.PREF_BACKUP_IMPORTED_DICTS,
            keywords = "手动导入词库 导入词库 拼音词库 词库备份 分类 派生包 本地备份 云端备份 备份 imported dict backup sddrck ck bf"
        ),
        SearchableSettingItem(
            id = "adv_export_data",
            category = SettingsCategory.Backup,
            sectionTitle = "备份与恢复",
            title = "备份到文件",
            subtitle = "密码及配对信息可选，需加密保存",
            targetKey = "ifb_adv_export_data",
            keywords = "导出用户数据 备份 zip 迁移 换手机 密码 配对 登录 密钥 export backup dc bf hsj"
        ),
        SearchableSettingItem(
            id = "adv_import_data",
            category = SettingsCategory.Backup,
            sectionTitle = "备份与恢复",
            title = "从文件恢复",
            subtitle = "",
            targetKey = "ifb_adv_import_data",
            keywords = "导入用户数据 恢复 还原 zip 换手机 import restore dr hf hsj"
        ),
        SearchableSettingItem(
            id = "adv_addons",
            category = SettingsCategory.Advanced,
            sectionTitle = "引擎模块",
            title = "附加组件",
            subtitle = "",
            targetKey = "ifb_adv_addons",
            keywords = "附加组件 模块 rime 标点 addons fjzj"
        ),
        SearchableSettingItem(
            id = "adv_plugins",
            category = SettingsCategory.Advanced,
            sectionTitle = "引擎模块",
            title = "插件",
            subtitle = "",
            targetKey = "ifb_adv_plugins",
            keywords = "插件 扩展 plugin cj"
        ),
        SearchableSettingItem(
            id = "adv_realtime_log",
            category = SettingsCategory.Advanced,
            sectionTitle = "排查问题",
            title = "实时日志",
            subtitle = "",
            targetKey = "ifb_adv_log",
            keywords = "日志 实时日志 排查 故障 logcat log rz ssrz rizhi"
        ),
        SearchableSettingItem(
            id = "adv_restart_engine",
            category = SettingsCategory.Advanced,
            sectionTitle = "排查问题",
            title = "重启输入引擎",
            subtitle = "保留配置和词库",
            targetKey = "ifb_adv_restart_fcitx",
            keywords = "重启 引擎 服务 卡死 没反应 restart fcitx cq"
        ),
        SearchableSettingItem(
            id = "adv_developer",
            category = SettingsCategory.Advanced,
            sectionTitle = "排查问题",
            title = "开发者选项",
            subtitle = "",
            targetKey = "ifb_adv_developer",
            keywords = "开发者 详细日志 调试 内存转储 重置运行数据 developer debug hprof kfz"
        ),

        SearchableSettingItem(
            id = "about_version",
            category = SettingsCategory.About,
            sectionTitle = "版本与更新",
            title = "版本与构建信息",
            subtitle = "",
            targetKey = "ifb_about_version",
            keywords = "当前版本与构建信息 版本 关于 构建 哈希 version build about bb gy"
        ),
        SearchableSettingItem(
            id = "about_check_update",
            category = SettingsCategory.About,
            sectionTitle = "版本与更新",
            title = "检查更新",
            subtitle = "",
            targetKey = "ifb_check_update",
            keywords = "更新 升级 新版本 检查更新 一键检查 全部更新 词库更新 模型更新 update upgrade release gx jcgx yjjc"
        ),
        SearchableSettingItem(
            id = "about_auto_update",
            category = SettingsCategory.About,
            sectionTitle = "版本与更新",
            title = "自动检查更新",
            subtitle = "选择稍后提醒后，3 天内不再提示此版本",
            targetKey = "ifb_auto_check_update",
            keywords = "自动更新 检查更新 auto update zdgx"
        ),
        SearchableSettingItem(
            id = "about_storage_usage",
            category = SettingsCategory.About,
            sectionTitle = "存储",
            title = "空间占用",
            subtitle = "",
            targetKey = "ifb_storage_usage",
            keywords = "空间 占用 存储 大小 清理 缓存 太大 删除 释放 瘦身 内存 storage space size cache clean clear kj zy cc dx ql hc tt sc"
        ),
        SearchableSettingItem(
            id = "about_setup_guide",
            category = SettingsCategory.About,
            sectionTitle = "帮助与文档",
            title = "新手引导",
            subtitle = "",
            targetKey = "ifb_about_setup_guide",
            keywords = "新手 引导 教程 初始设置 setup guide xsyd"
        ),
        SearchableSettingItem(
            id = "about_faq",
            category = SettingsCategory.About,
            sectionTitle = "帮助与文档",
            title = "常见问题",
            subtitle = "",
            targetKey = "ifb_about_faq",
            keywords = "常见问题（FAQ） 常见问题 帮助 指引 教程 指南 faq help cjwt bz"
        ),
        SearchableSettingItem(
            id = "about_privacy",
            category = SettingsCategory.About,
            sectionTitle = "帮助与文档",
            title = "隐私政策",
            subtitle = "",
            targetKey = "ifb_about_privacy",
            keywords = "隐私 政策 安全 权限 离线 privacy yszc ys"
        ),
        SearchableSettingItem(
            id = "about_github",
            category = SettingsCategory.About,
            sectionTitle = "帮助与文档",
            title = "GitHub 仓库",
            subtitle = "",
            targetKey = "ifb_about_source",
            keywords = "GitHub 源代码仓库 github 源码 开源 仓库 source repo ym"
        ),
        SearchableSettingItem(
            id = "about_licenses",
            category = SettingsCategory.About,
            sectionTitle = "开源许可",
            title = "开源协议与第三方许可",
            subtitle = "",
            targetKey = "ifb_about_licenses",
            keywords = "开源 许可 协议 license open source lgpl rime 雾凇 ky xk"
        )
    )

    private val clipboardKeys = setOf(
        "clipboard_limit", "clipboard_suggestion", "clipboard_item_timeout", "clipboard_paste_once", "clipboard_return_after_paste",
        "clipboard_mask_sensitive", "ifb_sync_clear_clipboard"
    )

    internal val spanishAssistKeys = setOf(
        "ifb_es_commit_first_candidate",
        "ifb_es_auto_correct",
        "ifb_es_backspace_undo"
    )

    /**
     * 西班牙语词典是否就绪（已下载且未在下载中 / 删除中）。
     * 供搜索过滤使用；JVM 单测可临时替换以覆盖未下载 / 已下载 / 删除后的状态。
     */
    internal var spanishDictAvailableProvider: () -> Boolean = {
        runCatching {
            org.fcitx.fcitx5.android.input.keyboard.SpanishAssist.isDictReady(
                org.fcitx.fcitx5.android.FcitxApplication.getInstance()
            )
        }.getOrDefault(false)
    }

    /** 解析搜索结果对应的真实导航路由，避免指向不存在的一级目标 */
    fun routeFor(item: SearchableSettingItem): SettingsRoute =
        if (item.targetKey in spanishAssistKeys) {
            SettingsRoute.KeyboardLanguageDetail(
                languageCode = org.fcitx.fcitx5.android.input.keyboard.SpanishAssist.DICT_CODE,
                highlightKey = item.targetKey
            )
        } else {
            item.category.route(item.targetKey)
        }

    /** 和「同步与传输」页一致：配对过或配好词库同步之后，那些设置才显示 */
    private val syncReady: Boolean
        get() = Features.syncEnabled && (ClipSync.isPaired() || Features.dictSyncAvailable)

    /** 关掉或还没配置的功能，搜索里也不出现它的入口 */
    internal fun isAvailable(key: String): Boolean = when (key) {
        Features.PREF_SYNC, "clipboard_enable" -> true
        "ifb_open_transfer" -> Features.transferAvailable
        "ifb_landscape_split", "ifb_landscape_split_gesture" -> !DeviceType.isTablet
        in clipboardKeys -> Features.clipboardAvailable
        in spanishAssistKeys -> spanishDictAvailableProvider()
        ClipboardSyncBarState.PREF_SHOW_PANEL_SYNC -> Features.syncEnabled && Features.clipboardAvailable
        "ifb_sync_clip_enabled" -> Features.clipSyncAvailable
        "ifb_clip_sync_here" -> Features.clipboardAvailable
        ClipSync.PREF_SAVE_IMAGES -> ClipSync.canSaveImages && Features.clipSyncAvailable && ClipSync.isEnabled()
        ClipSync.PREF_SHOTS, org.fcitx.fcitx5.android.ifboard.clipsync.PinSync.PREF_ON, "ifb_clip_tiles" ->
            Features.clipSyncAvailable && ClipSync.isEnabled()
        ClipSync.PREF_RELAY_URL -> syncReady && SyncPlan.method().isRelay
        "ifb_webdav_user", "ifb_webdav_test" -> syncReady && SyncPlan.method() == SyncPlan.Method.WebDav
        "ifb_sync_onedrive" -> syncReady && SyncPlan.method() == SyncPlan.Method.OneDrive
        SyncPlan.PREF_AUTO_INTERVAL, SyncPlan.PREF_AUTO_WIFI -> Features.dictSyncAvailable &&
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(org.fcitx.fcitx5.android.FcitxApplication.getInstance())
                .getBoolean(SyncPlan.PREF_AUTO, true)
        "ifb_webdav_sync_now", "ifb_dict_device_id",
        ImportedDictSync.PREF_ENABLED,
        "ifb_adv_cloud_backup", "ifb_adv_cloud_restore" -> Features.dictSyncAvailable
        "ifb_sync_imported_dicts_now" -> Features.dictSyncAvailable &&
            ImportedDictSync.isEnabled(org.fcitx.fcitx5.android.FcitxApplication.getInstance())
        "ifb_handwriting_stylus", "ifb_handwriting_scribble", "ifb_handwriting_pen_bar", "ifb_handwriting_gestures" -> org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingPrefs.stylusSupported
        "ifb_sync_wizard" -> Features.syncEnabled
        "ifb_dict_custom_phrase" ->
            org.fcitx.fcitx5.android.ifboard.FcitxChineseData.installed(org.fcitx.fcitx5.android.FcitxApplication.getInstance())
        "ifb_clip_pairing", SyncPlan.PREF_METHOD, SyncPlan.PREF_BACKUP, Features.PREF_TRANSFER -> syncReady
        else -> true
    }

    /** 按关键词搜索（支持空格分隔多词 AND 匹配，并按相关性排序） */
    fun search(rawQuery: String): List<SearchableSettingItem> = search(
        rawQuery = rawQuery,
        includeTablet = { DeviceType.isTablet },
        availability = ::isAvailable
    )

    internal fun search(
        rawQuery: String,
        includeTablet: () -> Boolean,
        availability: (String) -> Boolean
    ): List<SearchableSettingItem> {
        val trimmed = rawQuery.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return emptyList()
        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()

        return allItems
            .mapNotNull { item ->
                if (!tokens.all { token -> item.searchBlob.contains(token) }) return@mapNotNull null
                if (item.category == SettingsCategory.Tablet && !includeTablet()) return@mapNotNull null
                if (!availability(item.targetKey)) return@mapNotNull null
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
