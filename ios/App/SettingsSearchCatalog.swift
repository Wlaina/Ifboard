import Foundation

/// 与 Windows 控制中心严格对齐的 8 个设置分类（同名同序）
enum SettingsCategory: String, CaseIterable, Identifiable, Hashable {
    case common
    case keys
    case candidates
    case appearance
    case sync
    case dictionary
    case advanced
    case about

    var id: String { rawValue }

    var title: String {
        switch self {
        case .common: return "常用"
        case .keys: return "按键"
        case .candidates: return "候选"
        case .appearance: return "外观"
        case .sync: return "同步"
        case .dictionary: return "词库"
        case .advanced: return "高级"
        case .about: return "关于"
        }
    }

    var systemImage: String {
        switch self {
        case .common: return "slider.horizontal.3"
        case .keys: return "keyboard"
        case .candidates: return "list.bullet.rectangle"
        case .appearance: return "paintpalette"
        case .sync: return "icloud"
        case .dictionary: return "book.closed"
        case .advanced: return "gearshape.2"
        case .about: return "info.circle"
        }
    }

    var pageSubtitle: String {
        switch self {
        case .common: return "启用键盘、试打与默认输入方案。"
        case .keys: return "英文辅助、按键手势、滑行输入与触感反馈。"
        case .candidates: return "双拼编码、模糊音、候选网格、邻键纠错与表情。"
        case .appearance: return "键盘主题配色、尺寸、圆角与动效。"
        case .sync: return "剪贴板跨设备同步、文件传输与本机剪贴板管理。"
        case .dictionary: return "跨设备词库、个人设置与自定义短语同步。"
        case .advanced: return "运行状态、签名诊断与性能日志。"
        case .about: return "版本信息与开源许可。"
        }
    }
}

/// 导航路由：支持从首页进入分类，或从搜索结果跳转并高亮定位到具体设置项
struct CategoryRoute: Hashable {
    let category: SettingsCategory
    let highlightSettingId: String?

    init(_ category: SettingsCategory, highlightSettingId: String? = nil) {
        self.category = category
        self.highlightSettingId = highlightSettingId
    }
}

/// 搜索结果条目
struct SearchableSettingItem: Identifiable, Hashable {
    let id: String
    let category: SettingsCategory
    let sectionTitle: String
    let title: String
    let subtitle: String
    let keywords: String
    let searchBlob: String

    init(
        id: String,
        category: SettingsCategory,
        sectionTitle: String,
        title: String,
        subtitle: String,
        keywords: String
    ) {
        self.id = id
        self.category = category
        self.sectionTitle = sectionTitle
        self.title = title
        self.subtitle = subtitle
        self.keywords = keywords

        let titlePy = PinyinSearchHelper.pinyinAndInitials(of: title)
        let sectionPy = PinyinSearchHelper.pinyinAndInitials(of: sectionTitle)
        let categoryPy = PinyinSearchHelper.pinyinAndInitials(of: category.title)
        self.searchBlob = [
            title,
            subtitle,
            sectionTitle,
            category.title,
            keywords,
            titlePy.full,
            titlePy.initials,
            sectionPy.full,
            sectionPy.initials,
            categoryPy.full,
            categoryPy.initials,
        ]
        .joined(separator: " ")
        .lowercased()
    }
}

/// 基于 Foundation `String.applyingTransform` 的汉字转全拼与拼音首字母工具（零第三方依赖）
enum PinyinSearchHelper {
    static func pinyinAndInitials(of text: String) -> (full: String, initials: String) {
        guard !text.isEmpty else { return ("", "") }
        let latin = text
            .applyingTransform(.toLatin, reverse: false)?
            .applyingTransform(.stripDiacritics, reverse: false)?
            .lowercased() ?? text.lowercased()

        var fullParts: [String] = []
        var initials = ""
        for token in latin.components(separatedBy: CharacterSet.alphanumerics.inverted) where !token.isEmpty {
            fullParts.append(token)
            if let first = token.first {
                initials.append(first)
            }
        }
        return (fullParts.joined(), initials)
    }
}

/// 全部设置项的搜索索引目录
enum SettingsSearchCatalog {
    /// 空结果时展示的快捷搜索词
    static let quickSuggestions: [String] = [
        "模糊音", "皮肤", "双拼", "滑行", "剪贴板", "传输文件", "振动", "性能日志"
    ]

    static let allItems: [SearchableSettingItem] = [
        // MARK: 常用
        SearchableSettingItem(
            id: "enableKeyboard",
            category: .common,
            sectionTitle: "启用键盘",
            title: "启用 Ifboard 键盘",
            subtitle: "添加新键盘并开启「允许完全访问」",
            keywords: "启用 安装 添加键盘 完全访问 系统设置 qyjp yxwqfw"
        ),
        SearchableSettingItem(
            id: "tryInput",
            category: .common,
            sectionTitle: "试一试",
            title: "试一试（普通输入 / 密码框测试）",
            subtitle: "实时测试中英文输入、自动空格与密码数字行",
            keywords: "试打 测试 输入框 密码框 sys sd cs"
        ),
        SearchableSettingItem(
            id: "schema",
            category: .common,
            sectionTitle: "输入方案",
            title: "默认中文方案",
            subtitle: "全拼（雾凇拼音）及小鹤、自然码、微软、搜狗、智能 ABC、紫光、拼音加加双拼",
            keywords: "全拼 双拼 小鹤 自然码 微软 搜狗 智能abc 紫光 拼音加加 雾凇 拼音方案 schema qp sp xhsp zrm wr sg abc zg pyjj ws"
        ),
        SearchableSettingItem(
            id: "rimeAsciiPunct",
            category: .common,
            sectionTitle: "输入方案",
            title: "中文输入默认用英文标点",
            subtitle: "中文模式下直接输出英文半角标点（$）",
            keywords: "标点 半角 全角 符号 英文标点 ascii_punct bd ywbd"
        ),
        SearchableSettingItem(
            id: "rimeFullShape",
            category: .common,
            sectionTitle: "输入方案",
            title: "全角模式",
            subtitle: "切换全角与半角字符及标点输出",
            keywords: "全角 半角 字符 标点 full_shape qj bj"
        ),
        SearchableSettingItem(
            id: "rimeTraditionalization",
            category: .common,
            sectionTitle: "输入方案",
            title: "简体转繁体",
            subtitle: "通过 OpenCC 实时将简体候选转换为繁体",
            keywords: "简繁 繁体 简体 opencc traditionalization jf ft"
        ),

        // MARK: 按键
        SearchableSettingItem(
            id: "autoSpaceAfterPeriod",
            category: .keys,
            sectionTitle: "英文与智能空格",
            title: "英文模式下「.」「,」后自动加空格",
            subtitle: "句点、逗号后自动补空格，小数与网址不受影响",
            keywords: "空格 英文 句点 逗号 智能空格 autospace kg zdkg"
        ),
        SearchableSettingItem(
            id: "englishAutoCorrect",
            category: .keys,
            sectionTitle: "英文与智能空格",
            title: "英文拼写自动更正",
            subtitle: "仅英文：按空格自动纠错，退格可撤销",
            keywords: "英文 拼写 更正 纠错 autocorrect ywjc"
        ),
        SearchableSettingItem(
            id: "englishAutoCapitalize",
            category: .keys,
            sectionTitle: "英文与智能空格",
            title: "英文句首自动大写",
            subtitle: "仅英文：在句首自动切换为大写",
            keywords: "大写 句首 英文 autocapitalize zddx"
        ),
        SearchableSettingItem(
            id: "englishDoubleSpacePeriod",
            category: .keys,
            sectionTitle: "英文与智能空格",
            title: "连按两下空格输入句号",
            subtitle: "仅英文：连按两下空格自动输入句号和空格",
            keywords: "双击空格 句号 空格 double space sjkg"
        ),
        SearchableSettingItem(
            id: "showLangSwitchKey",
            category: .keys,
            sectionTitle: "按键与手势",
            title: "显示中/英切换键",
            subtitle: "在空格左边显示地球/语言切换键",
            keywords: "地球键 语言键 中英切换 切换键 zyqhj dqj"
        ),
        SearchableSettingItem(
            id: "langSwitchKeyBehavior",
            category: .keys,
            sectionTitle: "按键与手势",
            title: "语言切换键点击行为",
            subtitle: "自定义空格左侧切换键点击动作",
            keywords: "中英文 全拼 双拼 下一个输入法 地球键 切换键"
        ),
        SearchableSettingItem(
            id: "spaceSwipeMoveCursor",
            category: .keys,
            sectionTitle: "按键与手势",
            title: "空格键左右滑动移动光标",
            subtitle: "在空格键上左右划动移动文本光标",
            keywords: "光标 空格 滑动 移动光标 gb kg"
        ),
        SearchableSettingItem(
            id: "spaceLongPressBehavior",
            category: .keys,
            sectionTitle: "按键与手势",
            title: "长按空格键行为",
            subtitle: "设置长按空格键触发的动作",
            keywords: "长按空格 方案选择 中英切换 cakg"
        ),
        SearchableSettingItem(
            id: "swipeSymbolDirection",
            category: .keys,
            sectionTitle: "按键与手势",
            title: "字母键滑动输入符号",
            subtitle: "在字母键上向上或向下划输入符号/数字",
            keywords: "上滑 下滑 划动 符号 副标 sh xh fh"
        ),
        SearchableSettingItem(
            id: "keySwipeActions",
            category: .keys,
            sectionTitle: "按键与手势",
            title: "按键下滑动作",
            subtitle: "默认关闭。为字母键自定义下滑命令（复制/粘贴/撤销等）或常用文字",
            keywords: "下滑动作 自定义下滑 快捷命令 快捷键 复制 粘贴 剪切 撤销 重做 行首 行尾 xhdz kjj"
        ),
        SearchableSettingItem(
            id: "longPressDelayMs",
            category: .keys,
            sectionTitle: "按键与手势",
            title: "长按延迟",
            subtitle: "调节按住多久触发长按弹出字符（100~700 ms）",
            keywords: "长按 时间 延迟 毫秒 delay cayc"
        ),
        SearchableSettingItem(
            id: "expandKeypressArea",
            category: .keys,
            sectionTitle: "按键与手势",
            title: "边缘空白并入边缘按键",
            subtitle: "把每行两端的空白算进最边上的按键",
            keywords: "边缘 误触 热区 按键区域 by"
        ),
        SearchableSettingItem(
            id: "glideTyping",
            category: .keys,
            sectionTitle: "按键与手势",
            title: "滑行输入",
            subtitle: "划过字母连词输入（支持全拼、小鹤双拼与英文）",
            keywords: "滑行 滑动输入 连词 glide swipe hx hxsr"
        ),
        SearchableSettingItem(
            id: "glideTypingTrail",
            category: .keys,
            sectionTitle: "按键与手势",
            title: "显示滑行轨迹",
            subtitle: "滑行输入时显示渐隐轨迹线",
            keywords: "轨迹 拖尾 滑行 trail gj"
        ),
        SearchableSettingItem(
            id: "englishLayout",
            category: .keys,
            sectionTitle: "按键与手势",
            title: "英文键盘布局",
            subtitle: "QWERTY、ClearFlow 或 KASROZ 滑行布局（仅影响英文键盘）",
            keywords: "英文布局 滑行布局 键位 clearflow kasroz qwerty ywbj hxbj"
        ),
        SearchableSettingItem(
            id: "expandToolbarByDefault",
            category: .keys,
            sectionTitle: "键盘行为",
            title: "默认展开工具栏",
            subtitle: "空闲时一直显示上方工具栏（翻译、剪贴板、表情等）",
            keywords: "工具栏 顶部栏 toolbar gjl"
        ),
        SearchableSettingItem(
            id: "toolbarNumRowOnPassword",
            category: .keys,
            sectionTitle: "键盘行为",
            title: "密码框工具栏显示数字行",
            subtitle: "输入密码时在工具栏位置显示一排数字",
            keywords: "密码 数字行 工具栏 mm szh"
        ),
        SearchableSettingItem(
            id: "resetKeyboardOnFocusChange",
            category: .keys,
            sectionTitle: "键盘行为",
            title: "切换输入框时重置到字母键盘",
            subtitle: "切到另一个输入框时自动回到字母键盘",
            keywords: "重置 字母键盘 切换输入框 焦点"
        ),
        SearchableSettingItem(
            id: "popupOnKeyPress",
            category: .keys,
            sectionTitle: "键盘行为",
            title: "按键时弹出字符气泡",
            subtitle: "按下按键时在上方弹出放大的字符气泡",
            keywords: "气泡 放大 预览 popup qp"
        ),
        SearchableSettingItem(
            id: "keepLettersUppercase",
            category: .keys,
            sectionTitle: "键盘行为",
            title: "键帽始终显示大写字母",
            subtitle: "键帽外观固定大写，实际输入仍按大小写状态",
            keywords: "大写 键帽 字母 uppercase dx jm"
        ),
        SearchableSettingItem(
            id: "oneHandedMode",
            category: .keys,
            sectionTitle: "键盘行为",
            title: "单手模式",
            subtitle: "将键区缩窄至约 82% 靠左或靠右",
            keywords: "单手 靠左 靠右 缩窄 onehanded ds dsms"
        ),
        SearchableSettingItem(
            id: "hapticOnKeyPress",
            category: .keys,
            sectionTitle: "触感与音效",
            title: "按键触感反馈",
            subtitle: "按下按键时手机轻微振动",
            keywords: "震动 振动 触感 马达 haptic zd cg"
        ),
        SearchableSettingItem(
            id: "hapticIntensity",
            category: .keys,
            sectionTitle: "触感与音效",
            title: "按键触感强度",
            subtitle: "调节按键振动反馈强度（20%~100%）",
            keywords: "震动强度 振动强度 触感强度 力度 haptic"
        ),
        SearchableSettingItem(
            id: "hapticOnKeyUp",
            category: .keys,
            sectionTitle: "触感与音效",
            title: "松手时二次轻振",
            subtitle: "手指离开按键后再额外轻振一次模拟回弹",
            keywords: "松手 抬起 震动 振动 回弹"
        ),
        SearchableSettingItem(
            id: "hapticOnRepeat",
            category: .keys,
            sectionTitle: "触感与音效",
            title: "连续操作步进振动",
            subtitle: "长按退格连续删除、滑移光标时每步振动",
            keywords: "退格 连续 步进 震动 振动"
        ),
        SearchableSettingItem(
            id: "soundOnKeyPress",
            category: .keys,
            sectionTitle: "触感与音效",
            title: "按键音",
            subtitle: "按下按键时播放按键音效",
            keywords: "声音 音效 按键音 sound sy yx ajy"
        ),

        // MARK: 候选
        SearchableSettingItem(
            id: "flypyShowRawCode",
            category: .candidates,
            sectionTitle: "候选与编码",
            title: "双拼显示按下的字母",
            subtitle: "输入栏直接显示原始双拼字母，不展开为全拼",
            keywords: "双拼 原始字母 编码 预编辑 preedit flypy sp"
        ),
        SearchableSettingItem(
            id: "rimeSearchSingleChar",
            category: .candidates,
            sectionTitle: "候选与编码",
            title: "辅码查词单字优先",
            subtitle: "部件拆字辅码查词时优先显示单字",
            keywords: "辅码 拆字 单字 优先 fm dz"
        ),
        SearchableSettingItem(
            id: "expandedCandidateGridSpan",
            category: .candidates,
            sectionTitle: "候选与编码",
            title: "展开候选网格列数（竖屏 / 横屏）",
            subtitle: "调整展开多行候选词网格时的每行列数",
            keywords: "候选 网格 列数 竖屏 横屏 展开 hx wg"
        ),
        SearchableSettingItem(
            id: "touchModel",
            category: .candidates,
            sectionTitle: "候选与编码",
            title: "触摸习惯（邻键纠错）",
            subtitle: "查看或重置拼音打字落点偏移学习模型",
            keywords: "邻键纠错 拼写纠错 纠错 容错 落点 触摸习惯 typo jc"
        ),
        SearchableSettingItem(
            id: "fuzzyZhChSh",
            category: .candidates,
            sectionTitle: "模糊音",
            title: "模糊音：z = zh · c = ch · s = sh",
            subtitle: "平翘舌模糊音互通",
            keywords: "模糊音 平翘舌 zh ch sh z c s mhy pqs"
        ),
        SearchableSettingItem(
            id: "fuzzyEnEng",
            category: .candidates,
            sectionTitle: "模糊音",
            title: "模糊音：en = eng",
            subtitle: "前后鼻音 en / eng 互通",
            keywords: "模糊音 前后鼻音 en eng mhy qhby"
        ),
        SearchableSettingItem(
            id: "fuzzyInIng",
            category: .candidates,
            sectionTitle: "模糊音",
            title: "模糊音：in = ing",
            subtitle: "前后鼻音 in / ing 互通",
            keywords: "模糊音 前后鼻音 in ing mhy qhby"
        ),
        SearchableSettingItem(
            id: "rimeEmoji",
            category: .candidates,
            sectionTitle: "表情与符号",
            title: "候选词显示 Emoji",
            subtitle: "打字时在候选词里附带对应的 Emoji 表情",
            keywords: "emoji 表情 候选 bq"
        ),
        SearchableSettingItem(
            id: "defaultEmojiSkinTone",
            category: .candidates,
            sectionTitle: "表情与符号",
            title: "表情默认肤色",
            subtitle: "表情面板中人物类 Emoji 的默认肤色",
            keywords: "肤色 表情 emoji fs bq"
        ),
        SearchableSettingItem(
            id: "hideUnsupportedEmojis",
            category: .candidates,
            sectionTitle: "表情与符号",
            title: "隐藏系统不支持的表情",
            subtitle: "过滤当前 iOS 字体无法单字形渲染的新版 Emoji",
            keywords: "豆腐块 表情 emoji 隐藏 不支持"
        ),

        // MARK: 外观
        SearchableSettingItem(
            id: "themeStyle",
            category: .appearance,
            sectionTitle: "主题与配色",
            title: "配色方案",
            subtitle: "选择原生无色、安卓同款 Monet 蓝或自定义种子色",
            keywords: "皮肤 主题 配色 颜色 种子色 monet 陶土 暖橙 pf zt ps ys"
        ),
        SearchableSettingItem(
            id: "themePresets",
            category: .appearance,
            sectionTitle: "主题与配色",
            title: "预设与自定义种子色",
            subtitle: "24 款预设配色与自由取色器",
            keywords: "皮肤 颜色 取色 种子色 陶土 蔚蓝 樱粉 琥珀 pf ys"
        ),
        SearchableSettingItem(
            id: "themeAppearance",
            category: .appearance,
            sectionTitle: "主题与配色",
            title: "深浅外观",
            subtitle: "跟随系统、固定浅色或固定深色",
            keywords: "深色 浅色 暗黑 夜间 模式 dark light ss qs ah"
        ),
        SearchableSettingItem(
            id: "keyboardHeightScalePercent",
            category: .appearance,
            sectionTitle: "按键样式与尺寸",
            title: "键盘高度缩放",
            subtitle: "按比例微调键盘整体高度（85%~115%）",
            keywords: "高度 尺寸 大小 缩放 height gd cc"
        ),
        SearchableSettingItem(
            id: "punctuationPosition",
            category: .appearance,
            sectionTitle: "按键样式与尺寸",
            title: "第 1 行数字副标显示",
            subtitle: "控制字母第 1 行键帽右上角的数字提示是否显示",
            keywords: "副标 数字 提示 键帽 右上角 fb sz"
        ),
        SearchableSettingItem(
            id: "keyCornerRadiusOverride",
            category: .appearance,
            sectionTitle: "按键样式与尺寸",
            title: "按键圆角大小",
            subtitle: "调节普通按键圆角半径（自动 / 4~22 pt）",
            keywords: "圆角 半径 药丸 方形 radius yj"
        ),
        SearchableSettingItem(
            id: "keyBorder",
            category: .appearance,
            sectionTitle: "按键样式与尺寸",
            title: "按键边框",
            subtitle: "按键显示为独立圆角块或隐藏底色",
            keywords: "边框 底色 gboard 键帽 bk"
        ),
        SearchableSettingItem(
            id: "keyBorderStroke",
            category: .appearance,
            sectionTitle: "按键样式与尺寸",
            title: "按键边缘细描边",
            subtitle: "开启按键边框时在边缘加一圈细描边",
            keywords: "描边 边框 线条 mb"
        ),
        SearchableSettingItem(
            id: "keyRippleEffect",
            category: .appearance,
            sectionTitle: "动效",
            title: "按键水波纹",
            subtitle: "按下按键时显示水波纹动效",
            keywords: "水波纹 波纹 动画 动效 ripple sbw"
        ),
        SearchableSettingItem(
            id: "disableAnimation",
            category: .appearance,
            sectionTitle: "动效",
            title: "关闭过渡动画",
            subtitle: "关闭键盘与设置里的动态过渡效果，更省电更快",
            keywords: "动画 省电 性能 过渡 animation dh"
        ),

        // MARK: 同步
        SearchableSettingItem(
            id: "clipSyncEntry",
            category: .sync,
            sectionTitle: "跨设备同步与文件",
            title: "剪贴板同步与配对",
            subtitle: "配对码、局域网直连、Cloudflare 云中转、WebDAV 与 OneDrive",
            keywords: "剪贴板 同步 配对 配对码 局域网 webdav koofr 坚果云 cloudflare relay onedrive 云中转 jtb tb pd"
        ),
        SearchableSettingItem(
            id: "transferFiles",
            category: .sync,
            sectionTitle: "跨设备同步与文件",
            title: "传输文件",
            subtitle: "与电脑、安卓设备端到端加密互传文件与照片",
            keywords: "传输 文件 发送 接收 互传 照片 相册 transfer localsend cswj wj"
        ),
        SearchableSettingItem(
            id: "localNetworkPerm",
            category: .sync,
            sectionTitle: "跨设备同步与文件",
            title: "本地网络权限",
            subtitle: "检查局域网发现与直连权限状态",
            keywords: "本地网络 局域网 权限 bonjour lan"
        ),
        SearchableSettingItem(
            id: "clipboardListening",
            category: .sync,
            sectionTitle: "本地剪贴板",
            title: "记录剪贴板历史",
            subtitle: "记录复制过的文字并显示在键盘剪贴板面板",
            keywords: "剪贴板 历史 记录 复制 jtb ls"
        ),
        SearchableSettingItem(
            id: "clipboardHistoryLimit",
            category: .sync,
            sectionTitle: "本地剪贴板",
            title: "剪贴板历史保留条数",
            subtitle: "设置未固定剪贴板历史条数上限（10~100 条）",
            keywords: "剪贴板 条数 上限 数量 历史 jtb"
        ),
        SearchableSettingItem(
            id: "clipboardSuggestionEnabled",
            category: .sync,
            sectionTitle: "本地剪贴板",
            title: "工具栏显示剪贴板快捷粘贴",
            subtitle: "新复制文本后在工具栏显示一键粘贴胶囊",
            keywords: "快捷粘贴 胶囊 剪贴板 粘贴 工具栏 kjzt"
        ),
        SearchableSettingItem(
            id: "clipboardItemTimeoutSec",
            category: .sync,
            sectionTitle: "本地剪贴板",
            title: "快捷粘贴提示保留时间",
            subtitle: "工具栏剪贴板粘贴胶囊自动隐藏超时",
            keywords: "剪贴板 超时 保留时间 自动隐藏"
        ),
        SearchableSettingItem(
            id: "clipboardReturnAfterPaste",
            category: .sync,
            sectionTitle: "本地剪贴板",
            title: "剪贴板粘贴后自动返回键盘",
            subtitle: "从剪贴板面板粘贴后自动切回字母键盘",
            keywords: "粘贴 返回 剪贴板"
        ),
        SearchableSettingItem(
            id: "clearClipboard",
            category: .sync,
            sectionTitle: "本地剪贴板",
            title: "清空未固定剪贴板记录",
            subtitle: "删除所有未固定的本机剪贴板历史",
            keywords: "清空 删除 剪贴板 历史"
        ),

        // MARK: 词库
        SearchableSettingItem(
            id: "dictSyncNow",
            category: .dictionary,
            sectionTitle: "词库与短语同步",
            title: "立即同步词库与设置",
            subtitle: "双向合并用户词频（userdb）、iOS 设置与自定义短语",
            keywords: "词库 同步 词频 userdb 短语 自定义短语 上传 下载 ck tb cktb"
        ),
        SearchableSettingItem(
            id: "dictDeviceId",
            category: .dictionary,
            sectionTitle: "词库与短语同步",
            title: "本机 Rime 设备号",
            subtitle: "查看当前同步通道、上次同步时间与 Rime 设备 ID",
            keywords: "rime 设备号 installation id 同步通道 同步结果"
        ),
        SearchableSettingItem(
            id: "localCustomPhrases",
            category: .dictionary,
            sectionTitle: "自定义短语",
            title: "已同步的自定义短语",
            subtitle: "查看全拼 / 双拼自定义短语条数与同步说明",
            keywords: "自定义短语 custom_phrase 全拼短语 双拼短语 zdy dy"
        ),

        // MARK: 高级
        SearchableSettingItem(
            id: "appGroupStatus",
            category: .advanced,
            sectionTitle: "运行状态与签名",
            title: "App Group 与签名诊断",
            subtitle: "查看跨进程容器状态并一键复制签名诊断报告",
            keywords: "app group 签名 诊断 钥匙串 容器 故障排查 qm zd"
        ),
        SearchableSettingItem(
            id: "perfLogging",
            category: .advanced,
            sectionTitle: "性能日志",
            title: "性能日志（记录按键耗时）",
            subtitle: "记录按键、候选刷新与词库加载耗时，支持查看导出与清空",
            keywords: "性能 日志 耗时 卡顿 诊断 导出 perf log xnrz rz"
        ),
        SearchableSettingItem(
            id: "keyboardLayoutDiagnostics",
            category: .advanced,
            sectionTitle: "故障排查",
            title: "键盘几何诊断",
            subtitle: "菜单栏顶部被切或少一条玻璃时，导出键盘尺寸记录发给开发者",
            keywords: "键盘 几何 诊断 顶冠 玻璃 菜单栏 工具栏 被切 尺寸 jp jh zd dg bl"
        ),
        SearchableSettingItem(
            id: "reloadSettings",
            category: .advanced,
            sectionTitle: "故障排查",
            title: "重新读取本机设置",
            subtitle: "刷新设置缓存并经钥匙串同步给键盘扩展",
            keywords: "刷新 重载 重新读取 同步设置 sx cz"
        ),

        // MARK: 关于
        SearchableSettingItem(
            id: "aboutVersion",
            category: .about,
            sectionTitle: "关于 Ifboard",
            title: "版本与开源许可",
            subtitle: "查看当前版本号、GitHub 仓库与 Rime / 雾凇拼音许可说明",
            keywords: "版本 关于 开源 许可 github rime 雾凇 version about bb gy"
        ),
    ]

    /// 按关键词搜索（支持中文、英文、全拼、拼音首字母、空格分隔多词）
    static func search(_ rawQuery: String) -> [SearchableSettingItem] {
        let trimmed = rawQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !trimmed.isEmpty else { return [] }
        let tokens = trimmed.components(separatedBy: .whitespaces).filter { !$0.isEmpty }
        guard !tokens.isEmpty else { return [] }

        return allItems.filter { item in
            tokens.allSatisfy { token in
                item.searchBlob.contains(token)
            }
        }
    }
}
