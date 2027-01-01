using System.Windows.Media;

namespace IfboardWin.Models;

public enum ThemePresetKind
{
    ClaudeTerracotta,
    SystemAccent,
    WarmAmber,
    MistBlue,
    PineGreen,
    RosePink,
    GrapePurple,
    LakeTeal,
    GraphiteGray
}

public enum UiThemeMode
{
    Auto,
    Light,
    Dark
}

public enum LayoutDensity
{
    Compact,
    Standard
}

public enum PreeditPosition
{
    FollowSkin,
    Inline,
    CandidateWindow
}

public sealed class WebDavConfig
{
    public const string KoofrUrl = "https://app.koofr.net/dav/Koofr";
    public const string JianguoyunUrl = "https://dav.jianguoyun.com/dav/";

    public string Url { get; set; } = KoofrUrl;
    public string User { get; set; } = "";
    public string Password { get; set; } = "";
    public string Dir { get; set; } = "Ifboard";
    public long LastSyncUnixMs { get; set; }
}

public sealed record SyncResult(
    int Uploaded,
    int Downloaded,
    IReadOnlyList<string> OtherDevices,
    int TouchSamples = 0,
    int SettingsUploaded = 0,
    int SettingsDownloaded = 0,
    bool CompletionsSynced = false,
    string Via = "WebDAV",
    IfboardWin.Services.ImportedDictSyncService.SyncResult? ImportedDicts = null,
    string? ImportedDictError = null
);

public sealed record ProfileTransferResult(
    int FileCount,
    string Summary
);

/// <summary>能选的语法模型。同一时间只装一个，都放在引擎认的那个文件名下，方案配置和设置同步不用跟着变</summary>
public enum GrammarKind
{
    /// <summary>万象：最准，约 366 MB</summary>
    Wanxiang,
    /// <summary>LufsX 用 Qwen 蒸馏的小模型：约 20 MB</summary>
    Qwen
}

/// <param name="Sha256">64 位是文件的 SHA-256；40 位是 git 给文件算的 SHA-1（小模型只查得到这个）</param>
public sealed record GrammarRemoteInfo(
    string DownloadUrl,
    long SizeBytes,
    string? Sha256,
    string UpdatedAt,
    string Source = "GitHub"
);

public sealed class GrammarMeta
{
    public string? Sha256 { get; set; }
    public string? UpdatedAt { get; set; }
    public long SizeBytes { get; set; }
}

public sealed class AppSettings
{
    public UiThemeMode UiMode { get; set; } = UiThemeMode.Auto;
    public ThemePresetKind WeaselTheme { get; set; } = ThemePresetKind.ClaudeTerracotta;
    public LayoutDensity Density { get; set; } = LayoutDensity.Compact;
    public int FontPoint { get; set; } = 12;
    /// <summary>用户自己选的候选字体（家族名）；空 = 跟随皮肤</summary>
    public string? CandidateFont { get; set; }
    /// <summary>拼音位置：跟随皮肤（默认）、输入框内、候选窗内</summary>
    public PreeditPosition PreeditPosition { get; set; } = PreeditPosition.FollowSkin;
    public int CornerRadius { get; set; } = 7;
    /// <summary>导入的候选窗皮肤（Services/SkinImport.cs）；SkinId 是正在用的那个，空 = 用内置皮肤 WeaselTheme</summary>
    public List<ImportedSkin>? Skins { get; set; }
    public string? SkinId { get; set; }
    public bool AutoFollowSystemAccentTray { get; set; } = true;
    public bool DisableAppForcedAscii { get; set; } = true;
    public bool AutoSyncDaily { get; set; } = true;
    /// <summary>自动同步模式：interval（按间隔，默认）或 times（每天固定时间）</summary>
    public string AutoSyncMode { get; set; } = "interval";
    /// <summary>按间隔自动同步的分钟数：30/60/180/360/720/1440(默认)/4320/10080</summary>
    public int AutoSyncIntervalMin { get; set; } = 1440;
    /// <summary>每天固定同步时间，HH:mm 逗号分隔，1~6 个</summary>
    public string AutoSyncTimes { get; set; } = "";
    /// <summary>只在非按流量计费网络（如 Wi-Fi / 以太网）下自动同步，默认关闭</summary>
    public bool AutoSyncWifiOnly { get; set; } = false;
    /// <summary>上次成功同步时间（Unix 毫秒，跨通道统一记录）</summary>
    public long LastSyncUnixMs { get; set; }
    /// <summary>上次成功同步时的程序版本；升级后第一次启动不等周期，马上同步一次</summary>
    public string? LastSyncAppVersion { get; set; }
    public bool AutoCheckUpdate { get; set; } = true;
    public bool ShowTaskbarImeIcon { get; set; } = true;
    public bool ShowAsciiSwitchTip { get; set; } = false;
    /// <summary>任务栏右下角的 Ifboard 图标，默认不显示：右键「中 / 英」就能打开控制中心，不需要两个图标</summary>
    public bool ShowTrayIcon { get; set; }

    /// <summary>改过的全局快捷键（Services/Hotkeys.cs 里的 Id → 「Ctrl+Shift+T」）；空字符串是关掉，没写的用默认</summary>
    public Dictionary<string, string>? Hotkeys { get; set; }

    /// <summary>界面主色（Theme/Accent.cs 里的 Id）；AccentColor 是「自己调」的颜色</summary>
    public string Accent { get; set; } = "coral";
    public string AccentColor { get; set; } = "#CC785C";

    /// <summary>同步总开关（ifb_feature_sync），默认开启；关掉后断开连接、停轮询并隐藏全部同步入口</summary>
    public bool SyncFeatureEnabled { get; set; } = true;
    /// <summary>剪贴板总开关（clipboard_enable），默认开启；关掉后面板、快捷键、托盘与同步入口都消失</summary>
    public bool ClipboardFeatureEnabled { get; set; } = true;
    /// <summary>主同步方式（ifb_sync_method）：cloudflare / webdav / onedrive / lan；空值表示老用户按现状推断</summary>
    public string? SyncMethod { get; set; }
    /// <summary>备用同步方式（ifb_sync_backup）：none / webdav / onedrive；空值表示老用户按现状推断</summary>
    public string? SyncBackup { get; set; }
    /// <summary>导入备份后置为 true：第一次同步前询问「以备份为准 / 以云端为准（推荐）」，同步后清零</summary>
    public bool PendingRestoreSyncChoice { get; set; } = false;
    /// <summary>本地导出与云端备份是否包含手动导入词库，默认关闭（仅本机生效，不随备份覆盖）</summary>
    public bool BackupImportedDicts { get; set; } = false;

    /// <summary>剪贴板同步（局域网直连 + 中转兜底，端到端加密），默认关闭</summary>
    public bool ClipboardSyncEnabled { get; set; } = false;
    /// <summary>一次复制好几个文件时最多同步几个，默认 5；见 Services/ClipBatch.cs</summary>
    public int ClipMaxFiles { get; set; } = 5;
    /// <summary>剪贴板面板里固定的条目放在哪里：right（默认）/ left / top / bottom；见 Services/ClipPanelLayout.cs</summary>
    public string ClipPinPlace { get; set; } = "right";
    /// <summary>剪贴板面板在哪里弹出：cursor（默认，鼠标旁）/ center / top-left / bottom-right 等；见 Services/ClipPanelLayout.cs</summary>
    public string ClipPanelSpot { get; set; } = "cursor";
    /// <summary>剪贴板面板的大小：small / standard（默认）/ large</summary>
    public string ClipPanelSize { get; set; } = "standard";
    /// <summary>文件传输总开关（默认开启，从属于同步总开关）；关闭后不发也不收，相关入口全部隐藏</summary>
    public bool FileTransferEnabled { get; set; } = true;
    /// <summary>安装程序认出是全新安装时置为 true：第一次打开控制中心弹短引导，弹过就清掉</summary>
    public bool FirstGuidePending { get; set; } = false;
    /// <summary>是否已向新用户提示过同步设置向导（老用户或关闭过一次后不再重复弹）</summary>
    public bool SyncWizardPrompted { get; set; } = false;
    /// <summary>上一次词库/设置同步实际走的通道（Cloudflare / WebDAV / OneDrive / 备用 WebDAV / 备用 OneDrive）</summary>
    public string? LastSyncVia { get; set; }
    /// <summary>上一次顺带或回落同步到备用通道的时间戳（Unix 毫秒）</summary>
    public long LastBackupUnixMs { get; set; }
    public string? ClipSyncDeviceId { get; set; }
    /// <summary>剪贴板同步配对码（DPAPI 加密，仅当前 Windows 用户可解开）；未配对为空</summary>
    public string? ClipPairProtected { get; set; }
    /// <summary>Cloudflare 中转地址（自己部署的 cloudflare/relay），留空不用</summary>
    public string? RelayUrl { get; set; }
    /// <summary>自建中继的地址包含实例访问密钥，只保存在本机。</summary>
    public string? SelfHostedRelayUrl { get; set; }
    /// <summary>自己注册的 OneDrive 应用 ID（留空用内置的）</summary>
    public string? OneDriveClientId { get; set; }

    /// <summary>控制中心背景色晕缓慢流动（关闭后静止，更省电）</summary>
    public bool AnimatedBackground { get; set; } = true;
}

/// <summary>
/// 导入的小狼毫皮肤，只留配色、字体和排版。颜色统一成 0xRRGGBBAA；Style 的键不带 style/ 前缀。
/// 字号、圆角、间距是用户在这个皮肤上自己改的，空 = 用皮肤原来的。
/// </summary>
public sealed class ImportedSkin
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string? Author { get; set; }
    public Dictionary<string, string> Light { get; set; } = new();
    public Dictionary<string, string> Dark { get; set; } = new();
    public Dictionary<string, string> Style { get; set; } = new();
    public int? FontPoint { get; set; }
    public int? CornerRadius { get; set; }
    public LayoutDensity? Density { get; set; }
}

public sealed class RimePreferences
{
    /// <summary>默认输入方案，见 RimeSchemaCatalog；也可能是用户自己装的方案</summary>
    public string PrimarySchema { get; set; } = "rime_ice";

    /// <summary>方案菜单里再留一套（默认是双拼就留全拼，反之留小鹤），方便 F4 / Ctrl+` 切换</summary>
    public bool KeepBothSchemas { get; set; } = true;

    /// <summary>用户自己加进 schema_list 的其他方案，改设置时原样保留</summary>
    public List<string> ExtraSchemas { get; set; } = [];

    public int PageSize { get; set; } = 5;
    // 11 组模糊音（与安卓 *.custom.yaml 互通）
    public bool FuzzyZZh { get; set; }
    public bool FuzzyCCh { get; set; }
    public bool FuzzySSh { get; set; }
    public bool FuzzyNL { get; set; }
    public bool FuzzyFH { get; set; }
    public bool FuzzyRL { get; set; }
    public bool FuzzyAnAng { get; set; }
    public bool FuzzyEnEng { get; set; }
    public bool FuzzyInIng { get; set; }
    public bool FuzzyIanIang { get; set; }
    public bool FuzzyUanUang { get; set; }
    /// <summary>模糊音原音优先：开启后写入 ifb_fuzzy/prefer_original: true，默认关闭（不强制将模糊候选降权）</summary>
    public bool FuzzyPreferOriginal { get; set; }

    /// <summary>兼容旧版三合一平翘舌属性：读取时仅当三组全开为 true，写入时同步三组</summary>
    public bool FuzzyZhChSh
    {
        get => FuzzyZZh && FuzzyCCh && FuzzySSh;
        set
        {
            FuzzyZZh = value;
            FuzzyCCh = value;
            FuzzySSh = value;
        }
    }

    public bool HasAnyFuzzy =>
        FuzzyZZh || FuzzyCCh || FuzzySSh || FuzzyNL || FuzzyFH || FuzzyRL ||
        FuzzyAnAng || FuzzyEnEng || FuzzyInIng || FuzzyIanIang || FuzzyUanUang;
    public bool KeepRawFlypyPreedit { get; set; } = true;
    /// <summary>单按哪个 Shift 切换中英文；都不切换时用 Ctrl+Space</summary>
    public bool ShiftLeftSwitch { get; set; } = true;
    public bool ShiftRightSwitch { get; set; }
    /// <summary>打到一半按 Shift：commit_code 字母上屏，commit_text 选中的词上屏，clear 清空</summary>
    public string ShiftComposing { get; set; } = "commit_code";
    public bool TabPageFlip { get; set; } = true;
    /// <summary>左右选词时按 ↓：true = 展开后面几页，再用上下左右选；false = 翻页</summary>
    public bool ExpandCandidates { get; set; } = true;
    /// <summary>候选栏方向键：true = ← → 选词、↑ ↓ 展开或翻页；false = ↑ ↓ 选词、← → 移动光标（旧方式）</summary>
    public bool ArrowsSelectHorizontally { get; set; } = true;
    /// <summary>确认一个词后按退格改选：true = 高亮停在原来那个词；false = 回到第一个候选</summary>
    public bool KeepHighlightOnBack { get; set; }
    public bool MinusEqualPageFlip { get; set; } = true;
    public bool CommaPeriodPageFlip { get; set; } = true;
    /// <summary>用 [ ] 翻页；打开后 [ ] 不再取词的首字、末字</summary>
    public bool BracketPageFlip { get; set; }
    /// <summary>用 ; 和 ' 选第 2、3 个候选</summary>
    public bool SemicolonQuoteSelect { get; set; }
    // 输入法里的快捷键，写成「Ctrl+Shift+F」；空 = 不设
    /// <summary>忘记候选词的附加快捷键；Ctrl+Delete 始终可用</summary>
    public string ForgetKey { get; set; } = "";
    /// <summary>切换中英文的附加快捷键；Ctrl+Space 由系统接管，始终可用</summary>
    public string AsciiModeKey { get; set; } = "";
    public string AsciiPunctKey { get; set; } = "Ctrl+.";
    public string TraditionalKey { get; set; } = "Ctrl+Shift+F";
    public string FullShapeKey { get; set; } = "";
    public string EmojiKey { get; set; } = "";
    /// <summary>方案选单；默认 F4 时 Ctrl+` 也能用</summary>
    public string MenuKey { get; set; } = "F4";
    public bool GrammarEnabled { get; set; } = true;
    /// <summary>librime 拼写纠错会把邻键猜测混进候选、配合语法模型常被排到前面，实测偏激进，默认关闭</summary>
    public bool EnableCorrection { get; set; } = false;

    /// <summary>英文模式（ascii_mode）下输入「.」「,」后，在下一个单词前自动补空格</summary>
    public bool AsciiAutoSpace { get; set; }

    /// <summary>中文输入默认用英文标点（ascii_punct 开启）；默认关闭＝中文标点，Ctrl+. 可临时切换</summary>
    public bool AsciiPunctDefault { get; set; }
}

public sealed record WeaselColorSchemeSpec(
    string Id,
    string Name,
    Color BackColor,
    Color BorderColor,
    Color TextColor,
    Color LabelColor,
    Color CommentColor,
    Color HilitedBackColor,
    Color HilitedTextColor,
    Color HilitedLabelColor,
    Color HilitedCommentColor
);
