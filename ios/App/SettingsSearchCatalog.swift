import Foundation

/// 设置分类：分组、顺序、名字和图标都和安卓 `SettingsCategory` 一样。
/// 安卓有、iOS 没有的：语音输入（第三方键盘不能用麦克风）、实体键盘（接了实体键盘系统就不显示第三方键盘）、
/// AI 接口（iOS 上只有翻译会用，放在「翻译」里填）、手写（还没做）
enum SettingsCategory: String, CaseIterable, Identifiable, Hashable {
    case common
    case languages
    case dictionary
    case candidates
    case translate
    case gestures
    case keys
    case feedback
    case toolbar
    case autofill
    case tablet
    case appearance
    case keyStyle
    case size
    case clipboard
    case sync
    case backup
    case advanced
    case about

    enum Group: String, CaseIterable, Identifiable {
        case input = "输入"
        case keys = "按键"
        case features = "键盘功能"
        case look = "外观"
        case share = "剪贴板与同步"
        case data = "数据与帮助"

        var id: String { rawValue }

        /// 首页图标的颜色，同组一样；nil 用主色
        var hue: UInt32? {
            switch self {
            case .input: return nil
            case .keys: return 0xFF4F7CAC
            case .features: return 0xFF5C8A5E
            case .look: return 0xFF8468B0
            case .share: return 0xFFB98324
            case .data: return 0xFF6B6E73
            }
        }

        var categories: [SettingsCategory] { SettingsCategory.visibleCases.filter { $0.group == self } }
    }

    var id: String { rawValue }

    /// 「平板」只在 iPad 出现
    static var visibleCases: [SettingsCategory] {
        SharedSettings.isPadDevice ? allCases : allCases.filter { $0 != .tablet }
    }

    /// 「启用与权限」不在分组里，从首页最上面那张「键盘已就绪」进去
    var group: Group? {
        switch self {
        case .common: return nil
        case .languages, .dictionary, .candidates, .translate: return .input
        case .gestures, .keys, .feedback: return .keys
        case .toolbar, .autofill, .tablet: return .features
        case .appearance, .keyStyle, .size: return .look
        case .clipboard, .sync: return .share
        case .backup, .advanced, .about: return .data
        }
    }

    var title: String {
        switch self {
        case .common: return "启用与权限"
        case .languages: return "输入方案与语言"
        case .dictionary: return "词库与联想"
        case .candidates: return "候选与表情"
        case .translate: return "翻译"
        case .gestures: return "滑行与手势"
        case .keys: return "按键与纠错"
        case .feedback: return "声音与振动"
        case .toolbar: return "菜单栏与面板"
        case .autofill: return "密码与自动填充"
        case .tablet: return "平板"
        case .appearance: return "主题与颜色"
        case .keyStyle: return "按键样式"
        case .size: return "键盘大小"
        case .clipboard: return "剪贴板"
        case .sync: return "同步与传输"
        case .backup: return "备份与恢复"
        case .advanced: return "兼容与排查"
        case .about: return "关于与帮助"
        }
    }

    /// 首页标题下面的一句话
    var shortDesc: String {
        switch self {
        case .common: return "启用键盘、试打和系统权限"
        case .languages: return "全拼、双拼、英文和其他语言"
        case .dictionary: return "学到的词、常用短语"
        case .candidates: return "候选栏样式、表情肤色"
        case .translate: return "翻译方式、自己的翻译接口"
        case .gestures: return "滑行输入、空格滑动、字母键上下滑"
        case .keys: return "盲打纠正、长按快慢、大写键帽"
        case .feedback: return "振动、按键音、按键气泡"
        case .toolbar: return "菜单栏、返回键位置、单手模式"
        case .autofill: return "密码框数字行"
        case .tablet: return "键盘排法、双指移动光标、左右分体键盘"
        case .appearance: return "键盘主题、设置界面主色"
        case .keyStyle: return "按键形状、边框、字母大小"
        case .size: return "高度和两边留白"
        case .clipboard: return "历史记录、快捷粘贴"
        case .sync: return "剪贴板、词库和文件互通"
        case .backup: return "换手机、改坏设置时用得上"
        case .advanced: return "日志、共享空间、重新读取设置"
        case .about: return "检查更新、新手引导、常见问题"
        }
    }

    /// 图标资源名，由 scripts/android-icons-to-assets.py 从安卓转过来
    var icon: String { "cat_\(rawValue.lowercased())" }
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
        "模糊音", "皮肤", "双拼", "触控板", "剪贴板", "同步向导", "振动", "学到的词"
    ]

    static let allItems: [SearchableSettingItem] = [
        // MARK: 1. 输入方案与语言
        SearchableSettingItem(
            id: "enableKeyboard",
            category: .common,
            sectionTitle: "启用键盘",
            title: "启用与切换 Ifboard 键盘",
            subtitle: "添加新键盘并开启「允许完全访问」",
            keywords: "启用 安装 添加键盘 完全访问 系统设置 qyjp yxwqfw"
        ),
        SearchableSettingItem(
            id: "tryInput",
            category: .common,
            sectionTitle: "试一试",
            title: "试一试（普通输入 / 密码框测试）",
            subtitle: "随时测试中英文打字、自动空格与密码数字行",
            keywords: "试打 测试 输入框 密码框 sys sd cs"
        ),
        SearchableSettingItem(
            id: "schema",
            category: .languages,
            sectionTitle: "中文",
            title: "输入方案",
            subtitle: "全拼、九键、14 / 18 键、双拼、五笔、仓颉、笔画、注音、粤语拼音",
            keywords: "全拼 双拼 小鹤 自然码 微软 搜狗 智能abc 紫光 拼音加加 雾凇 九键 九宫格 14键 18键 五笔 仓颉 速成 笔画 注音 粤语 墨奇 音形 明月 拼音方案 schema qp sp xhsp zrm wr sg abc zg pyjj ws"
        ),
        SearchableSettingItem(
            id: "pickerSchemas",
            category: .languages,
            sectionTitle: "输入方案",
            title: "长按时可选的方案",
            subtitle: "长按中/英键或空格键时列出哪些方案，可以关掉全拼或不用的双拼",
            keywords: "长按 方案 切换 启用的方案 全拼 双拼 中英 空格 菜单 cazs qyfa"
        ),
        SearchableSettingItem(
            id: "rimeAsciiPunct",
            category: .languages,
            sectionTitle: "标点",
            title: "打中文时用英文标点",
            subtitle: "中文模式下直接输出英文半角标点",
            keywords: "标点 半角 全角 符号 英文标点 ascii_punct bd ywbd"
        ),
        SearchableSettingItem(
            id: "rimeFullShape",
            category: .languages,
            sectionTitle: "输出的字",
            title: "全角模式",
            subtitle: "切换全角与半角字符及标点输出",
            keywords: "全角 半角 字符 标点 full_shape qj bj"
        ),
        SearchableSettingItem(
            id: "rimeTraditionalization",
            category: .languages,
            sectionTitle: "输出的字",
            title: "输出繁体字",
            subtitle: "中文打字时实时把简体转为繁体",
            keywords: "简繁 繁体 简体 opencc traditionalization jf ft"
        ),
        SearchableSettingItem(
            id: "englishLayout",
            category: .languages,
            sectionTitle: "语言和键盘",
            title: "添加语言和键盘",
            subtitle: "英文多布局（QWERTY/美英紧凑/Dvorak/Colemak/Workman/ClearFlow/KASROZ）及多语言与按需词典",
            keywords: "英文布局 语言 键盘布局 多语言 词典 美式紧凑 英式紧凑 紧凑 compact 匈牙利 德语 法语 西班牙语 俄语 dvorak colemak workman clearflow kasroz qwerty qwertz azerty ywbj dyy cd jc"
        ),
        SearchableSettingItem(
            id: "autoSpaceAfterPeriod",
            category: .languages,
            sectionTitle: "英文辅助",
            title: "英文模式下「.」「,」后自动加空格",
            subtitle: "句点、逗号后自动补空格，小数与网址不受影响",
            keywords: "空格 英文 句点 逗号 智能空格 autospace kg zdkg"
        ),
        SearchableSettingItem(
            id: "englishAutoCorrect",
            category: .languages,
            sectionTitle: "英文辅助",
            title: "英文拼写自动更正",
            subtitle: "仅英文：按空格自动纠错，退格可撤销",
            keywords: "英文 拼写 更正 纠错 autocorrect ywjc"
        ),
        SearchableSettingItem(
            id: "englishAutoCapitalize",
            category: .languages,
            sectionTitle: "英文辅助",
            title: "英文句首自动大写",
            subtitle: "仅英文：在句首自动切换为大写",
            keywords: "大写 句首 英文 autocapitalize zddx"
        ),
        SearchableSettingItem(
            id: "englishDoubleSpacePeriod",
            category: .languages,
            sectionTitle: "英文辅助",
            title: "连按两下空格输入句号",
            subtitle: "仅英文：连按两下空格自动输入句号和空格",
            keywords: "双击空格 句号 空格 double space sjkg"
        ),

        // MARK: 2. 词库与联想
        SearchableSettingItem(
            id: "dictionaryManager",
            category: .dictionary,
            sectionTitle: "拼音词库",
            title: "词库管理",
            subtitle: "查看用户词库占用、编辑全拼/双拼自定义短语及管理外语与西班牙语词典",
            keywords: "词库管理 词库 自定义短语 西班牙语 外语词典 userdb ckgl xbyy"
        ),
        SearchableSettingItem(
            id: "learnedWords",
            category: .dictionary,
            sectionTitle: "联想与短语",
            title: "学到的词",
            subtitle: "查看或删除自动学到的中文词与英文词",
            keywords: "学到的词 自学习 词库 中文词 英文词 删除 屏蔽 xddc zxx"
        ),
        SearchableSettingItem(
            id: "pinyinDict",
            category: .dictionary,
            sectionTitle: "拼音词库",
            title: "当前拼音词库",
            subtitle: "在雾凇拼音和万象拼音之间切换",
            keywords: "词库 雾凇 万象 拼音 切换 ck ws wx"
        ),
        SearchableSettingItem(
            id: "grammarModel",
            category: .dictionary,
            sectionTitle: "拼音词库",
            title: "万象语法模型",
            subtitle: "让长句更准，约 384 MB，按需下载",
            keywords: "语法 模型 整句 长句 万象 下载 yf mx"
        ),
        SearchableSettingItem(
            id: "quickPhrases",
            category: .dictionary,
            sectionTitle: "联想与短语",
            title: "常用语",
            subtitle: "添加多行常用回复、地址或模板，支持排序并在键盘里一键输入",
            keywords: "常用语 短语 模板 多行 排序 快捷回复 cyy dy"
        ),
        SearchableSettingItem(
            id: "emailSuffix",
            category: .dictionary,
            sectionTitle: "联想与短语",
            title: "邮箱后缀",
            subtitle: "输入 @ 自动提示常见及自定义邮箱后缀",
            keywords: "邮箱 后缀 邮件 email @ qq 163 gmail outlook icloud yx hz"
        ),
        SearchableSettingItem(
            id: "personalCompletions",
            category: .dictionary,
            sectionTitle: "联想与短语",
            title: "个人补全词条",
            subtitle: "添加常用邮箱、账号或带数字的词条，打前 4 位自动补全",
            keywords: "补全 词条 缩写 邮箱 数字 个人词条 completions bq ct"
        ),
        SearchableSettingItem(
            id: "touchModel",
            category: .keys,
            sectionTitle: "防误触",
            title: "触摸习惯（邻键纠错）",
            subtitle: "查看或重置拼音打字落点偏移学习记录",
            keywords: "邻键纠错 拼写纠错 纠错 容错 落点 触摸习惯 typo jc"
        ),
        SearchableSettingItem(
            id: "fastTypingCorrection",
            category: .keys,
            sectionTitle: "防误触",
            title: "26 键快打纠错优化",
            subtitle: "快速连打时优化双拇指打反、同键误连击挽救及空格防漏纠",
            keywords: "快打 纠错 连击 打反 容错 26键 kdjc jc"
        ),
        SearchableSettingItem(
            id: "fuzzyZhChSh",
            category: .languages,
            sectionTitle: "模糊音",
            title: "模糊音：z = zh · c = ch · s = sh",
            subtitle: "平翘舌模糊音互通",
            keywords: "模糊音 平翘舌 zh ch sh z c s mhy pqs"
        ),
        SearchableSettingItem(
            id: "fuzzyEnEng",
            category: .languages,
            sectionTitle: "模糊音",
            title: "模糊音：en = eng",
            subtitle: "前后鼻音 en / eng 互通",
            keywords: "模糊音 前后鼻音 en eng mhy qhby"
        ),
        SearchableSettingItem(
            id: "fuzzyInIng",
            category: .languages,
            sectionTitle: "模糊音",
            title: "模糊音：in = ing",
            subtitle: "前后鼻音 in / ing 互通",
            keywords: "模糊音 前后鼻音 in ing mhy qhby"
        ),
        SearchableSettingItem(
            id: "fuzzyExactFirst",
            category: .languages,
            sectionTitle: "模糊音",
            title: "模糊音原音优先",
            subtitle: "模糊音候选不抢占精确拼音的首位（默认关闭）",
            keywords: "模糊音 原音 优先 首位 精确 mhy yyyx"
        ),
        SearchableSettingItem(
            id: "localCustomPhrases",
            category: .dictionary,
            sectionTitle: "自定义短语",
            title: "自定义短语",
            subtitle: "查看全拼 / 双拼自定义短语条数",
            keywords: "自定义短语 custom_phrase 全拼短语 双拼短语 zdy dy"
        ),
        SearchableSettingItem(
            id: "dictSyncNow",
            category: .sync,
            sectionTitle: "词库与配置同步",
            title: "立即同步词库、设置与习惯",
            subtitle: "双向合并词库、个人补全词条与自定义短语",
            keywords: "词库 同步 词频 userdb 短语 上传 下载 ck tb cktb"
        ),
        SearchableSettingItem(
            id: "dictDeviceId",
            category: .sync,
            sectionTitle: "词库与配置同步",
            title: "本机设备号",
            subtitle: "查看上次同步通道、同步时间与本机设备编号",
            keywords: "rime 设备号 installation id 同步通道 同步结果"
        ),

        // MARK: 3. 候选与表情
        SearchableSettingItem(
            id: "flypyShowRawCode",
            category: .candidates,
            sectionTitle: "候选栏",
            title: "双拼显示按下的字母",
            subtitle: "输入栏直接显示原始双拼字母，不展开为全拼",
            keywords: "双拼 原始字母 编码 预编辑 preedit flypy sp"
        ),
        SearchableSettingItem(
            id: "rimeSearchSingleChar",
            category: .candidates,
            sectionTitle: "候选栏",
            title: "辅码查词单字优先",
            subtitle: "拆字辅码查词时优先显示单字",
            keywords: "辅码 拆字 单字 优先 fm dz"
        ),
        SearchableSettingItem(
            id: "expandedCandidateGridSpan",
            category: .candidates,
            sectionTitle: "候选栏",
            title: "展开候选网格列数（竖屏 / 横屏）",
            subtitle: "调整展开多行候选词网格时的每行列数",
            keywords: "候选 网格 列数 竖屏 横屏 展开 hx wg"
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
            id: "candidateShowPinyin",
            category: .candidates,
            sectionTitle: "候选栏",
            title: "候选词后面显示拼音",
            subtitle: "默认关闭；打开后候选词后面会写上拼音",
            keywords: "拼音 注释 提示 候选 隐藏 comment pinyin hxpy pyzs"
        ),
        SearchableSettingItem(
            id: "hideUnsupportedEmojis",
            category: .candidates,
            sectionTitle: "表情与符号",
            title: "隐藏系统不支持的表情",
            subtitle: "过滤当前系统无法正常显示的新版 Emoji",
            keywords: "豆腐块 表情 emoji 隐藏 不支持"
        ),

        // MARK: 4. 按键与手势
        SearchableSettingItem(
            id: "showLangSwitchKey",
            category: .languages,
            sectionTitle: "切换语言",
            title: "显示语言切换键",
            subtitle: "在空格左边显示语言切换键",
            keywords: "地球键 语言键 中英切换 切换键 zyqhj dqj"
        ),
        SearchableSettingItem(
            id: "langSwitchKeyBehavior",
            category: .languages,
            sectionTitle: "切换语言",
            title: "语言切换键行为",
            subtitle: "自定义空格左侧切换键点击动作",
            keywords: "中英文 全拼 双拼 下一个输入法 地球键 切换键"
        ),
        SearchableSettingItem(
            id: "spaceSwipeMoveCursor",
            category: .gestures,
            sectionTitle: "空格键",
            title: "在空格键上滑动移动光标",
            subtitle: "在空格键上左右划动移动光标",
            keywords: "光标 空格 滑动 移动光标 触控板 gb kg ckb"
        ),
        SearchableSettingItem(
            id: "candidateSlideArea",
            category: .gestures,
            sectionTitle: "候选词",
            title: "左右滑动选候选词",
            subtitle: "打字时在空格上左右滑，松手上屏",
            keywords: "候选 滑动 空格 选词 手势 hxc hd"
        ),
        SearchableSettingItem(
            id: "candidatePullAction",
            category: .gestures,
            sectionTitle: "候选词",
            title: "候选栏下滑",
            subtitle: "展开更多候选词，或者收起键盘",
            keywords: "候选 下滑 展开 收起 手势 hxc xh"
        ),
        SearchableSettingItem(
            id: "smartTarget",
            category: .keys,
            sectionTitle: "防误触",
            title: "盲打纠正",
            subtitle: "点在两个键中间时，按前面的字母猜",
            keywords: "盲打 纠正 误触 智能 触点 mdjz"
        ),
        SearchableSettingItem(
            id: "autoPairSymbols",
            category: .languages,
            sectionTitle: "标点",
            title: "成对符号自动补全",
            subtitle: "括号、引号、书名号自动补上另一半",
            keywords: "括号 引号 书名号 成对 补全 kh yh pair"
        ),
        SearchableSettingItem(
            id: "capsSeparator",
            category: .keys,
            sectionTitle: "按键",
            title: "打拼音时大写键变成「分词」",
            subtitle: "全拼打字途中点大写键，插入分词符号",
            keywords: "大写 分词 隔音 shift dx fc"
        ),
        SearchableSettingItem(
            id: "spaceLongPressBehavior",
            category: .gestures,
            sectionTitle: "空格键",
            title: "长按空格键行为",
            subtitle: "默认长按空格进入触控板上下左右移动光标",
            keywords: "长按空格 触控板 上下左右 光标 方案选择 中英切换 cakg ckb"
        ),
        SearchableSettingItem(
            id: "swipeSymbolDirection",
            category: .gestures,
            sectionTitle: "字母键",
            title: "往哪个方向滑",
            subtitle: "在字母键上向上或向下划输入符号/数字",
            keywords: "上滑 下滑 划动 符号 副标 sh xh fh"
        ),
        SearchableSettingItem(
            id: "keySwipeActions",
            category: .gestures,
            sectionTitle: "字母键",
            title: "字母键上滑 / 下滑",
            subtitle: "自定义字母键下滑动作、下滑要滑多远（短/标准/长）与滑行启动灵敏度",
            keywords: "下滑动作 自定义下滑 下滑触发距离 下滑要滑多远 xhyhdy 滑行灵敏度 防误触 快捷命令 快捷键 复制 粘贴 剪切 撤销 重做 行首 行尾 xhdz kjj fwc lmd"
        ),
        SearchableSettingItem(
            id: "longPressDelayMs",
            category: .keys,
            sectionTitle: "按键",
            title: "长按延迟",
            subtitle: "调节按住多久触发长按（100~700 ms）",
            keywords: "长按 时间 延迟 毫秒 delay cayc"
        ),
        SearchableSettingItem(
            id: "expandKeypressArea",
            category: .keys,
            sectionTitle: "防误触",
            title: "边缘空白并入边缘按键",
            subtitle: "把每行两端的空白算进最边上的按键",
            keywords: "边缘 误触 热区 按键区域 by"
        ),
        SearchableSettingItem(
            id: "glideTyping",
            category: .gestures,
            sectionTitle: "滑行输入",
            title: "滑行输入",
            subtitle: "划过字母连词输入（支持全拼、小鹤双拼与英文）",
            keywords: "滑行 滑动输入 连词 glide swipe hx hxsr"
        ),
        SearchableSettingItem(
            id: "glideTypingTrail",
            category: .gestures,
            sectionTitle: "滑行输入",
            title: "显示滑行轨迹",
            subtitle: "滑行输入时显示渐隐轨迹线",
            keywords: "轨迹 拖尾 滑行 trail gj"
        ),
        SearchableSettingItem(
            id: "glideDeleteWord",
            category: .gestures,
            sectionTitle: "滑行输入",
            title: "退格删掉整个滑行词",
            subtitle: "滑错了按一次退格就全删掉",
            keywords: "滑行 退格 删除 整词 backspace tg"
        ),
        SearchableSettingItem(
            id: "glideLearn",
            category: .gestures,
            sectionTitle: "滑行输入",
            title: "记住滑错的词",
            subtitle: "删掉改成想要的词，下次同样滑就先出它",
            keywords: "滑行 学习 记住 纠正 learn xx"
        ),
        SearchableSettingItem(
            id: "glideLearnClear",
            category: .gestures,
            sectionTitle: "滑行输入",
            title: "清空滑行学习记录",
            subtitle: "忘掉学到的滑行习惯，重新开始",
            keywords: "滑行 清空 重置 学习 qk"
        ),
        SearchableSettingItem(
            id: "expandToolbarByDefault",
            category: .toolbar,
            sectionTitle: "菜单栏",
            title: "默认展开工具栏",
            subtitle: "没在打字时一直显示上方工具栏",
            keywords: "工具栏 顶部栏 toolbar gjl"
        ),
        SearchableSettingItem(
            id: "toolbarNumRowOnPassword",
            category: .autofill,
            sectionTitle: "密码框",
            title: "密码框工具栏显示数字行",
            subtitle: "输入密码时在工具栏位置显示一排数字",
            keywords: "密码 数字行 工具栏 mm szh"
        ),
        SearchableSettingItem(
            id: "translateSource",
            category: .translate,
            sectionTitle: "用什么翻译",
            title: "翻译方式",
            subtitle: "谷歌、微软、Yandex、MyMemory 或自己的接口",
            keywords: "翻译 谷歌 微软 DeepL 百度 AI 接口 密钥 模型 大模型 DeepSeek OpenAI fy"
        ),
        SearchableSettingItem(
            id: "translateLangs",
            category: .translate,
            sectionTitle: "用什么翻译",
            title: "翻译栏里的语言",
            subtitle: "挑翻译栏里要出现的语言",
            keywords: "翻译 语言 日语 韩语 法语 德语 fy yy"
        ),
        SearchableSettingItem(
            id: "translateShowScheme",
            category: .translate,
            sectionTitle: "用什么翻译",
            title: "翻译时显示当前方案",
            subtitle: "翻译框右边写着现在用的是哪家",
            keywords: "翻译 方案 标签 谷歌 微软 显示 fy fa"
        ),
        SearchableSettingItem(
            id: "resetKeyboardOnFocusChange",
            category: .toolbar,
            sectionTitle: "面板",
            title: "切换输入框时重置到字母键盘",
            subtitle: "切到另一个输入框时自动回到字母键盘",
            keywords: "重置 字母键盘 切换输入框 焦点"
        ),
        SearchableSettingItem(
            id: "rememberNumberPad",
            category: .toolbar,
            sectionTitle: "面板",
            title: "记住上次用的数字键盘",
            subtitle: "上次用九宫格数字，下次直接打开它",
            keywords: "数字 九宫格 记住 123 sz"
        ),
        SearchableSettingItem(
            id: "panelBackRight",
            category: .toolbar,
            sectionTitle: "面板",
            title: "面板返回键放在右边",
            subtitle: "右手更好按",
            keywords: "返回 右边 面板 剪贴板 fh"
        ),
        SearchableSettingItem(
            id: "popupOnKeyPress",
            category: .feedback,
            sectionTitle: "按键气泡",
            title: "按键时弹出字符气泡",
            subtitle: "按下按键时在上方弹出放大的字符气泡",
            keywords: "气泡 放大 预览 popup qp"
        ),
        SearchableSettingItem(
            id: "keepLettersUppercase",
            category: .keys,
            sectionTitle: "按键",
            title: "键帽始终显示大写字母",
            subtitle: "键帽外观固定大写，实际输入仍按大小写状态",
            keywords: "大写 键帽 字母 uppercase dx jm"
        ),
        SearchableSettingItem(
            id: "oneHandedMode",
            category: .toolbar,
            sectionTitle: "键盘形态",
            title: "单手模式",
            subtitle: "将键区缩窄靠左或靠右，方便单手打字",
            keywords: "单手 靠左 靠右 缩窄 onehanded ds dsms"
        ),
        SearchableSettingItem(
            id: "landscapeSplit",
            category: .size,
            sectionTitle: "手机横过来时",
            title: "左右分开",
            subtitle: "横过来时按键分到两边",
            keywords: "横屏 分体 分开 拇指 hp ft"
        ),
        SearchableSettingItem(
            id: "landscapeSplitGap",
            category: .size,
            sectionTitle: "手机横过来时",
            title: "中间空多宽",
            subtitle: "横屏分开时中间的宽度",
            keywords: "横屏 分体 宽度 hp"
        ),

        // MARK: 4b. 平板（仅 iPad 可搜索与显示）
        SearchableSettingItem(
            id: "ipadNativeLayout",
            category: .tablet,
            sectionTitle: "排法",
            title: "和系统键盘一样的排法",
            subtitle: "退格、回车的位置和 iPad 自带键盘一样",
            keywords: "平板 ipad 原生 布局 排法 退格 回车 收起 pb bj"
        ),
        SearchableSettingItem(
            id: "ipadTwoFingerCursor",
            category: .tablet,
            sectionTitle: "双指手势",
            title: "双指滑动移动光标",
            subtitle: "双指同向滑动或按住 0.3 秒后滑动移动光标",
            keywords: "平板 ipad 双指 光标 触控板 pb sz gb"
        ),
        SearchableSettingItem(
            id: "ipadSplitKeyboard",
            category: .tablet,
            sectionTitle: "左右分体键盘",
            title: "左右分体键盘",
            subtitle: "把键盘分成左右两半（双指反向拉开分体、捏合合回）",
            keywords: "平板 ipad 分体 左右分体 拆分 捏合 pb ft"
        ),
        SearchableSettingItem(
            id: "ipadSplitGap",
            category: .tablet,
            sectionTitle: "左右分体键盘",
            title: "中间空多宽",
            subtitle: "调节分体键盘中间留白的宽度占比",
            keywords: "平板 ipad 分体 宽度 间距 留白 pb ftkd"
        ),
        SearchableSettingItem(
            id: "ipadGestureSensitivity",
            category: .tablet,
            sectionTitle: "双指手势",
            title: "双指手势灵敏度",
            subtitle: "调节双指移动光标与分体手势的触发灵敏度",
            keywords: "平板 ipad 双指 手势 灵敏度 pb lmd"
        ),
        SearchableSettingItem(
            id: "ipadGlideTyping",
            category: .tablet,
            sectionTitle: "滑行输入",
            title: "滑行输入",
            subtitle: "平板首次安装默认关闭，分体状态下不启用",
            keywords: "平板 ipad 滑行输入 滑动输入 pb hx"
        ),

        // MARK: 5. 外观
        SearchableSettingItem(
            id: "themeStyle",
            category: .appearance,
            sectionTitle: "键盘皮肤",
            title: "皮肤",
            subtitle: "选择原生无色、安卓同款蓝或自定义颜色",
            keywords: "皮肤 主题 配色 颜色 种子色 monet 陶土 暖橙 pf zt ps ys"
        ),
        SearchableSettingItem(
            id: "themePresets",
            category: .appearance,
            sectionTitle: "键盘皮肤",
            title: "预设与自定义颜色",
            subtitle: "24 款预设配色与自由取色器",
            keywords: "皮肤 颜色 取色 种子色 陶土 蔚蓝 樱粉 琥珀 pf ys"
        ),
        SearchableSettingItem(
            id: "themeAppearance",
            category: .appearance,
            sectionTitle: "键盘皮肤",
            title: "深浅外观",
            subtitle: "跟随系统、固定浅色或固定深色",
            keywords: "深色 浅色 暗黑 夜间 模式 dark light ss qs ah"
        ),
        SearchableSettingItem(
            id: "keyboardHeightScalePercent",
            category: .size,
            sectionTitle: "高度",
            title: "键盘高度",
            subtitle: "按比例微调键盘整体高度（85%~115%）",
            keywords: "高度 尺寸 大小 缩放 height gd cc"
        ),
        SearchableSettingItem(
            id: "punctuationPosition",
            category: .keyStyle,
            sectionTitle: "角标与效果",
            title: "滑动的内容标在键上哪里",
            subtitle: "控制字母第 1 行键帽右上角的数字提示是否显示",
            keywords: "副标 数字 提示 键帽 右上角 fb sz"
        ),
        SearchableSettingItem(
            id: "keyCornerRadiusOverride",
            category: .keyStyle,
            sectionTitle: "形状",
            title: "按键圆角大小",
            subtitle: "调节普通按键圆角大小",
            keywords: "圆角 半径 药丸 方形 radius yj"
        ),
        SearchableSettingItem(
            id: "letterScalePercent",
            category: .keyStyle,
            sectionTitle: "按键上的字",
            title: "字母大小",
            subtitle: "按键上的字母画多大（70%~130%）",
            keywords: "字母 字体 大小 放大 缩小 zmdx"
        ),
        SearchableSettingItem(
            id: "keyPillShape",
            category: .keyStyle,
            sectionTitle: "形状",
            title: "回车和 ?123 用胶囊形",
            subtitle: "关掉就和别的键一样的圆角",
            keywords: "胶囊 药丸 回车 形状 圆角 jn"
        ),
        SearchableSettingItem(
            id: "keyboardSidePadding",
            category: .size,
            sectionTitle: "留白",
            title: "键盘左右边距",
            subtitle: "把按键往中间收一点",
            keywords: "留白 边距 两侧 曲面 误触 lb"
        ),
        SearchableSettingItem(
            id: "keyBorder",
            category: .keyStyle,
            sectionTitle: "边框与间距",
            title: "按键边框",
            subtitle: "按键显示为独立圆角块或隐藏底色",
            keywords: "边框 底色 gboard 键帽 bk"
        ),
        SearchableSettingItem(
            id: "keyBorderStroke",
            category: .keyStyle,
            sectionTitle: "边框与间距",
            title: "按键边缘细描边",
            subtitle: "开启按键边框时在边缘加一圈细描边",
            keywords: "描边 边框 线条 mb"
        ),
        SearchableSettingItem(
            id: "keyRippleEffect",
            category: .keyStyle,
            sectionTitle: "角标与效果",
            title: "按键水波纹",
            subtitle: "按下按键时显示水波纹动效",
            keywords: "水波纹 波纹 动画 动效 ripple sbw"
        ),
        SearchableSettingItem(
            id: "disableAnimation",
            category: .appearance,
            sectionTitle: "动画",
            title: "关闭过渡动画",
            subtitle: "关闭键盘与设置里的动态过渡效果，更省电更快",
            keywords: "动画 省电 性能 过渡 animation dh"
        ),

        // MARK: 6. 声音与振动
        SearchableSettingItem(
            id: "hapticOnKeyPress",
            category: .feedback,
            sectionTitle: "振动",
            title: "按键振动反馈",
            subtitle: "按下按键时手机轻微振动",
            keywords: "震动 振动 触感 马达 haptic zd cg"
        ),
        SearchableSettingItem(
            id: "hapticIntensity",
            category: .feedback,
            sectionTitle: "振动",
            title: "按键振动强度",
            subtitle: "调节按键振动反馈力度（20%~100%）",
            keywords: "震动强度 振动强度 触感强度 力度 haptic zdqd"
        ),
        SearchableSettingItem(
            id: "hapticStyle",
            category: .feedback,
            sectionTitle: "振动",
            title: "振动手感",
            subtitle: "标准、轻柔、清脆或厚实",
            keywords: "振动 手感 触感 轻柔 清脆 厚实 zd"
        ),
        SearchableSettingItem(
            id: "hapticOnKeyUp",
            category: .feedback,
            sectionTitle: "振动",
            title: "松手时二次轻振",
            subtitle: "手指离开按键后再额外轻振一次模拟回弹",
            keywords: "松手 抬起 震动 振动 回弹"
        ),
        SearchableSettingItem(
            id: "hapticOnRepeat",
            category: .feedback,
            sectionTitle: "振动",
            title: "连续操作步进振动",
            subtitle: "长按退格连删、滑动光标时每步振动",
            keywords: "退格 连续 步进 震动 振动"
        ),
        SearchableSettingItem(
            id: "soundOnKeyPress",
            category: .feedback,
            sectionTitle: "按键音",
            title: "按键音",
            subtitle: "按下按键时播放按键提示音",
            keywords: "声音 音效 按键音 sound sy yx ajy"
        ),

        // MARK: 7. 剪贴板
        SearchableSettingItem(
            id: "clipboardListening",
            category: .clipboard,
            sectionTitle: "剪贴板",
            title: "剪贴板",
            subtitle: "关闭后工具栏、键盘菜单、逗号长按、快捷粘贴条与剪贴板同步入口全部隐藏",
            keywords: "剪贴板 总开关 开关 历史 记录 复制 jtb zkg ls"
        ),
        SearchableSettingItem(
            id: "clipSyncHere",
            category: .clipboard,
            sectionTitle: "历史记录",
            title: "剪贴板同步",
            subtitle: "和电脑、其他手机共用剪贴板",
            keywords: "剪贴板 同步 开关 电脑 jtb tb"
        ),
        SearchableSettingItem(
            id: "clipboardHistoryLimit",
            category: .clipboard,
            sectionTitle: "历史记录",
            title: "剪贴板历史保留条数",
            subtitle: "设置未固定剪贴板历史条数上限（10~100 条）",
            keywords: "剪贴板 条数 上限 数量 历史 jtb"
        ),
        SearchableSettingItem(
            id: "clipboardKeep",
            category: .clipboard,
            sectionTitle: "历史记录",
            title: "剪贴板记录保留多久",
            subtitle: "1 小时 / 1 天 / 3 天 / 7 天 / 30 天 / 一直保留，已固定的不动",
            keywords: "剪贴板 保留 多久 时间 自动清理 过期 截图 历史 bljj zdql"
        ),
        SearchableSettingItem(
            id: "clipboardSuggestionEnabled",
            category: .clipboard,
            sectionTitle: "历史记录",
            title: "工具栏显示剪贴板快捷粘贴",
            subtitle: "新复制文本后在工具栏显示一键粘贴条",
            keywords: "快捷粘贴 胶囊 剪贴板 粘贴 工具栏 kjzt"
        ),
        SearchableSettingItem(
            id: "clipboardItemTimeoutSec",
            category: .clipboard,
            sectionTitle: "历史记录",
            title: "快捷粘贴提示保留时间",
            subtitle: "工具栏快捷粘贴条自动隐藏时间",
            keywords: "剪贴板 超时 保留时间 自动隐藏"
        ),
        SearchableSettingItem(
            id: "clipboardReturnAfterPaste",
            category: .clipboard,
            sectionTitle: "历史记录",
            title: "剪贴板粘贴后自动返回键盘",
            subtitle: "从剪贴板点击粘贴后自动切回字母键盘",
            keywords: "粘贴 返回 剪贴板"
        ),
        SearchableSettingItem(
            id: "clearClipboard",
            category: .clipboard,
            sectionTitle: "历史记录",
            title: "清空未固定剪贴板记录",
            subtitle: "删除所有未固定的本机剪贴板历史",
            keywords: "清空 删除 剪贴板 历史"
        ),

        // MARK: 8. 同步与传输
        SearchableSettingItem(
            id: "featureSyncEnabled",
            category: .sync,
            sectionTitle: "同步",
            title: "启用同步",
            subtitle: "关闭后停止所有同步与文件传输并隐藏相关入口，保留配置",
            keywords: "同步 总开关 开关 停止 隐藏 tb zkg"
        ),
        SearchableSettingItem(
            id: "syncMethod",
            category: .sync,
            sectionTitle: "主同步与备用同步",
            title: "主同步方式",
            subtitle: "在 Cloudflare、自建中继服务器、WebDAV、OneDrive、仅局域网之间选择主同步方式",
            keywords: "主同步 同步方式 自建中继服务器 cloudflare selfhosted webdav onedrive 局域网 koofr 坚果云 nextcloud 群晖 ztb tbfs zjzj"
        ),
        SearchableSettingItem(
            id: "syncWizard",
            category: .sync,
            sectionTitle: "主同步与备用同步",
            title: "更换同步方式 / 同步向导",
            subtitle: "切换主同步方式或一键部署 Cloudflare，换方式不丢其他方式配置",
            keywords: "更换同步方式 同步向导 引导 部署 自建中继服务器 cloudflare selfhosted webdav onedrive 配对码 配对信息 tbxd yd"
        ),
        SearchableSettingItem(
            id: "syncBackup",
            category: .sync,
            sectionTitle: "主同步与备用同步",
            title: "备用同步",
            subtitle: "主同步之外可选 WebDAV 或 OneDrive 作备用，主通道失败自动回落",
            keywords: "备用同步 webdav onedrive 回落 bytb"
        ),
        SearchableSettingItem(
            id: "autoSyncSchedule",
            category: .sync,
            sectionTitle: "自动同步时间",
            title: "自动同步时间与间隔",
            subtitle: "支持按间隔、每天固定时间（1~6 个）及仅 Wi-Fi，打开键盘或 App 时补同步",
            keywords: "自动同步 间隔 固定时间 定时 wifi zdtb ds jg"
        ),
        SearchableSettingItem(
            id: "clipSyncEntry",
            category: .sync,
            sectionTitle: "主同步与备用同步",
            title: "当前方式设置与配对信息",
            subtitle: "管理配对信息、局域网直连及当前主同步通道配置",
            keywords: "剪贴板 同步 配对 配对码 配对信息 局域网 webdav koofr 坚果云 cloudflare 自建中继 relay onedrive 云中转 jtb tb pd"
        ),
        SearchableSettingItem(
            id: "clipControlCenter",
            category: .sync,
            sectionTitle: "主同步与备用同步",
            title: "控制中心按钮",
            subtitle: "在控制中心放一个「同步剪贴板」，自动同步没触发时点一下",
            keywords: "控制中心 按钮 快捷指令 手动同步 剪贴板 轻点背面 kzzx an"
        ),
        SearchableSettingItem(
            id: "featureTransferEnabled",
            category: .sync,
            sectionTitle: "文件传输",
            title: "文件传输",
            subtitle: "从属于同步总开关；关闭后不发也不收，隐藏相关入口",
            keywords: "文件传输 开关 禁用 隐藏 分享扩展 wjcs kg"
        ),
        SearchableSettingItem(
            id: "transferFiles",
            category: .sync,
            sectionTitle: "文件传输",
            title: "传输文件",
            subtitle: "与电脑、安卓设备端到端加密互传文件与照片",
            keywords: "传输 文件 发送 接收 互传 照片 相册 transfer localsend cswj wj"
        ),
        SearchableSettingItem(
            id: "localNetworkPerm",
            category: .common,
            sectionTitle: "系统权限",
            title: "本地网络权限",
            subtitle: "检查同一 Wi-Fi 下的局域网直连权限状态",
            keywords: "本地网络 局域网 权限 bonjour lan"
        ),

        // MARK: 9. 备份与高级
        SearchableSettingItem(
            id: "backupRestore",
            category: .backup,
            sectionTitle: "备份与恢复",
            title: "备份与恢复",
            subtitle: "支持明文 .zip 与加密 .ifbbackup 本地/云端备份，及扫码搬设置",
            keywords: "备份 恢复 导出 导入 云端备份 加密 密码 扫码 搬设置 迁移 二维码 zip ifbbackup backup bf hf jm sm bsz"
        ),
        SearchableSettingItem(
            id: "oneClickCheck",
            category: .about,
            sectionTitle: "帮助与文档",
            title: "检查更新",
            subtitle: "依次检查软件更新、已下载的语言词典并执行同步",
            keywords: "检查更新 更新 一键检查 同步 词典 update jcgx gx"
        ),
        SearchableSettingItem(
            id: "appGroupStatus",
            category: .advanced,
            sectionTitle: "运行状态与共享空间",
            title: "共享空间与签名诊断",
            subtitle: "查看 App Group 跨进程状态并复制签名诊断报告",
            keywords: "app group 共享空间 签名 诊断 钥匙串 容器 故障排查 qm zd"
        ),
        SearchableSettingItem(
            id: "perfLogging",
            category: .advanced,
            sectionTitle: "性能日志",
            title: "性能日志（记录按键耗时）",
            subtitle: "记录按键、候选刷新与词库加载耗时，支持导出与清空",
            keywords: "性能 日志 耗时 卡顿 诊断 导出 perf log xnrz rz"
        ),
        SearchableSettingItem(
            id: "keyboardLayoutDiagnostics",
            category: .advanced,
            sectionTitle: "排查问题",
            title: "键盘几何诊断",
            subtitle: "菜单栏顶部显示异常时导出尺寸记录发给开发者",
            keywords: "键盘 几何 诊断 顶冠 玻璃 菜单栏 工具栏 被切 尺寸 jp jh zd dg bl"
        ),
        SearchableSettingItem(
            id: "reloadSettings",
            category: .advanced,
            sectionTitle: "排查问题",
            title: "重新读取本机设置",
            subtitle: "刷新设置缓存并同步给键盘",
            keywords: "刷新 重载 重新读取 同步设置 sx cz"
        ),

        // MARK: 10. 关于与帮助
        SearchableSettingItem(
            id: "aboutVersion",
            category: .about,
            sectionTitle: "帮助与文档",
            title: "版本与开源许可",
            subtitle: "查看当前版本号、GitHub 仓库、手势说明与开源许可",
            keywords: "版本 关于 帮助 教程 手势 开源 许可 github rime 雾凇 version about help bb gy bz"
        ),
        SearchableSettingItem(
            id: "appAccent",
            category: .appearance,
            sectionTitle: "颜色",
            title: "主色",
            subtitle: "20 种颜色，也可以自己调",
            keywords: "主色 颜色 强调色 accent zs ys"
        ),
        SearchableSettingItem(
            id: "unifiedColor",
            category: .appearance,
            sectionTitle: "颜色",
            title: "软件和键盘用同一个颜色",
            subtitle: "换主色，键盘跟着变；关掉后键盘单独选皮肤",
            keywords: "同步 统一 合并 分开 主题色 键盘颜色 软件颜色 主色 皮肤 theme color sync tb zts"
        ),
        SearchableSettingItem(
            id: "accentOnKeyboard",
            category: .appearance,
            sectionTitle: "键盘皮肤",
            title: "键盘菜单用主色",
            subtitle: "菜单里打开的磁贴和开关用主色",
            keywords: "主色 键盘 颜色 accent zs"
        ),
        SearchableSettingItem(
            id: "glideStartSensitivity",
            category: .gestures,
            sectionTitle: "滑行输入",
            title: "滑行输入触发灵敏度",
            subtitle: "老是误触选「低」，滑了没反应选「高」",
            keywords: "滑行 灵敏度 误触 glide hx lmd"
        ),
        SearchableSettingItem(
            id: "guide",
            category: .about,
            sectionTitle: "帮助与文档",
            title: "新手引导",
            subtitle: "重新走一遍：启用键盘、连上电脑和其他手机",
            keywords: "新手 引导 向导 教程 guide xs yd"
        ),
        SearchableSettingItem(
            id: "faq",
            category: .about,
            sectionTitle: "帮助与文档",
            title: "常见问题",
            subtitle: "权限开启、双拼滑行、手势与同步指引",
            keywords: "常见问题 帮助 faq cjwt bz"
        ),
        SearchableSettingItem(
            id: "privacy",
            category: .about,
            sectionTitle: "帮助与文档",
            title: "隐私政策",
            subtitle: "哪些内容留在手机里，什么时候会联网",
            keywords: "隐私 联网 privacy ys"
        ),
        SearchableSettingItem(
            id: "letterKeyShape",
            category: .keyStyle,
            sectionTitle: "形状",
            title: "字母键盘按键形状",
            subtitle: "圆角、方角、大圆角、自定义",
            keywords: "按键 形状 圆角 方角 ajxz yj"
        ),
        SearchableSettingItem(
            id: "gridKeyShape",
            category: .keyStyle,
            sectionTitle: "形状",
            title: "九键按键形状",
            subtitle: "九键的圆角，从九键打开的数字键盘也用它",
            keywords: "九键 数字 形状 圆角 方角 jj sz"
        ),
        SearchableSettingItem(
            id: "numberPadWidePunct",
            category: .keyStyle,
            sectionTitle: "九键与数字键盘",
            title: "九宫格数字键盘：逗号、句号加宽",
            subtitle: "打数字的九宫格，逗号、句号和数字键一样宽，默认关",
            keywords: "数字键盘 九宫格 小键盘 逗号 句号 小数点 宽 大 退格 布局 排列 sz szjp dh jh"
        ),
        SearchableSettingItem(
            id: "t9ReturnPosition",
            category: .keyStyle,
            sectionTitle: "九键与数字键盘",
            title: "中文九键回车键位置",
            subtitle: "默认回车在右下角，可与第三行句号互换",
            keywords: "九键 回车 句号 互换 位置 右下角 jj hc jh"
        ),
        SearchableSettingItem(
            id: "splitSymbolNumberKey",
            category: .keyStyle,
            sectionTitle: "符号键与数字键",
            title: "拆分「?123」为「符」和「123」",
            subtitle: "把左下角切页键拆成独立的符号键与数字键，支持互换和形状",
            keywords: "拆分 符号 数字 123 符 互换 形状 仅左圆 外侧底角圆 cf fh sz"
        ),
        SearchableSettingItem(
            id: "swapSymbolNumberKey",
            category: .keyStyle,
            sectionTitle: "符号键与数字键",
            title: "互换「符」和「123」位置",
            subtitle: "拆分后互换符号键和数字键的左右顺序",
            keywords: "互换 符号 数字 123 符 hh fh sz"
        ),
        SearchableSettingItem(
            id: "splitKeyShape",
            category: .keyStyle,
            sectionTitle: "符号键与数字键",
            title: "「符」「123」形状",
            subtitle: "跟随圆角、胶囊形、仅左圆或仅外侧底角圆",
            keywords: "符号 数字 形状 仅左圆 外侧底角圆 胶囊 xz jzy"
        ),
        SearchableSettingItem(
            id: "symbolKeyOpensPicker",
            category: .keyStyle,
            sectionTitle: "符号键与数字键",
            title: "点「?123」或「符」打开分类符号面板",
            subtitle: "直接打开含中文标点、英文、括号、数学等分类的符号面板",
            keywords: "符号 面板 分类 ?123 符 开关 fh mb fl"
        ),
        SearchableSettingItem(
            id: "symbolChinesePunctuation",
            category: .keyStyle,
            sectionTitle: "符号键与数字键",
            title: "符号键盘中文标点",
            subtitle: "中文模式下符号页自动切换为中文全角标点",
            keywords: "中文 标点 符号 全角 逗号 句号 括号 zw bd fh"
        ),
        SearchableSettingItem(
            id: "keyHorizontalMargin",
            category: .keyStyle,
            sectionTitle: "边框与间距",
            title: "按键水平间距",
            subtitle: "键与键之间左右空多少",
            keywords: "间距 水平 按键 jj sp"
        ),
        SearchableSettingItem(
            id: "keyVerticalMargin",
            category: .keyStyle,
            sectionTitle: "边框与间距",
            title: "按键垂直间距",
            subtitle: "键与键之间上下空多少",
            keywords: "间距 垂直 按键 jj cz"
        ),
        SearchableSettingItem(
            id: "keyFont",
            category: .keyStyle,
            sectionTitle: "按键上的字",
            title: "字母字体",
            subtitle: "自带字体或手机系统字体",
            keywords: "字体 字母 font zt"
        ),
        SearchableSettingItem(
            id: "borderBeam",
            category: .appearance,
            sectionTitle: "边框流光",
            title: "边框流光",
            subtitle: "键盘边缘走一圈淡淡的光",
            keywords: "流光 边框 光 动画 beam lg"
        ),
        SearchableSettingItem(
            id: "expandedCandidateStyle",
            category: .candidates,
            sectionTitle: "候选栏",
            title: "展开候选词样式",
            subtitle: "表格，或者按词的长短排",
            keywords: "展开 候选 样式 表格 zk hx"
        ),
        SearchableSettingItem(
            id: "candidateFill",
            category: .candidates,
            sectionTitle: "候选栏",
            title: "横向候选词样式",
            subtitle: "从不、按需或总是填满整行",
            keywords: "候选栏 横向 填满 hx"
        ),
        SearchableSettingItem(
            id: "candidateFontSize",
            category: .candidates,
            sectionTitle: "候选栏",
            title: "候选词字号",
            subtitle: "调整候选栏和展开网格里的文字大小（14~28 pt）",
            keywords: "候选 字号 字体 大小 hxzh ztdx"
        ),
        SearchableSettingItem(
            id: "candidateFontWeight",
            category: .candidates,
            sectionTitle: "候选栏",
            title: "候选词粗细",
            subtitle: "细体、标准、中等或粗体",
            keywords: "候选 粗细 字重 字体 hxcx zz"
        ),
        SearchableSettingItem(
            id: "menuTiles",
            category: .toolbar,
            sectionTitle: "菜单栏",
            title: "调整菜单里的磁贴",
            subtitle: "拖动换位置，不用的可以藏起来",
            keywords: "菜单 磁贴 隐藏 排序 工具栏 cd ct"
        ),
        SearchableSettingItem(
            id: "clipboardShowsLink",
            category: .clipboard,
            sectionTitle: "历史记录",
            title: "键盘剪贴板里显示连接信息",
            subtitle: "剪贴板最上面显示同步连着哪台设备",
            keywords: "剪贴板 连接 信息 状态 jtb lj"
        ),
        SearchableSettingItem(
            id: "clipboardListMode",
            category: .clipboard,
            sectionTitle: "历史记录",
            title: "剪贴板列表显示",
            subtitle: "自动瀑布流、单列列表、紧凑列表或紧凑多列",
            keywords: "剪贴板 列表 显示 瀑布流 单列 紧凑 多列 jtb lb pbl jc"
        ),
        SearchableSettingItem(
            id: "clipSyncScreenshotToClipboard",
            category: .clipboard,
            sectionTitle: "剪贴板",
            title: "其他设备的截图直接放进剪贴板",
            subtitle: "2 分钟内刚收到的新截图顺手写入系统剪贴板，旧补发仍只进面板",
            keywords: "截图 剪贴板 同步 粘贴 jt jtb tb"
        ),
        SearchableSettingItem(
            id: "autoCheckUpdate",
            category: .about,
            sectionTitle: "版本与更新",
            title: "自动检查更新",
            subtitle: "每天看一次有没有新版本",
            keywords: "更新 自动 检查 版本 gx zd"
        ),
        SearchableSettingItem(
            id: "splitTwins",
            category: SharedSettings.isPadDevice ? .tablet : .size,
            sectionTitle: "左右分开",
            title: "分开后两边都有 G 和 V",
            subtitle: "习惯用另一只手按 G 和 V 时打开",
            keywords: "分开 分体 两边 G V fk ft"
        ),
    ]

    /// 按关键词搜索（支持中文、英文、全拼、拼音首字母、空格分隔多词；iPhone 上自动过滤平板专属条目）
    static func search(_ rawQuery: String) -> [SearchableSettingItem] {
        let trimmed = rawQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !trimmed.isEmpty else { return [] }
        let tokens = trimmed.components(separatedBy: .whitespaces).filter { !$0.isEmpty }
        guard !tokens.isEmpty else { return [] }
        let allowTablet = SharedSettings.isPadDevice

        return allItems.filter { item in
            if item.category == .tablet && !allowTablet {
                return false
            }
            return tokens.allSatisfy { token in
                item.searchBlob.contains(token)
            }
        }
    }
}
