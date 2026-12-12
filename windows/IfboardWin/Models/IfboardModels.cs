using System.Windows.Media;

namespace IfboardWin.Models;

public enum ThemePresetKind
{
    ClaudeTerracotta,
    SystemAccent,
    WarmAmber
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
    bool CompletionsSynced = false
);

public sealed record ProfileTransferResult(
    int FileCount,
    string Summary
);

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
    public int CornerRadius { get; set; } = 7;
    public bool AutoFollowSystemAccentTray { get; set; } = true;
    public bool DisableAppForcedAscii { get; set; } = true;
    public bool AutoSyncDaily { get; set; } = true;
    /// <summary>上次成功同步时的程序版本；升级后第一次启动不等 24 小时，马上同步一次</summary>
    public string? LastSyncAppVersion { get; set; }
    public bool AutoCheckUpdate { get; set; } = true;
    public bool ShowTaskbarImeIcon { get; set; } = true;
    public bool ShowAsciiSwitchTip { get; set; } = false;

    /// <summary>剪贴板同步（局域网直连 + WebDAV 兜底，端到端加密），默认关闭</summary>
    public bool ClipboardSyncEnabled { get; set; } = false;
    public string? ClipSyncDeviceId { get; set; }
    /// <summary>剪贴板同步配对码（DPAPI 加密，仅当前 Windows 用户可解开）；未配对为空</summary>
    public string? ClipPairProtected { get; set; }
    /// <summary>Cloudflare 中转地址（自己部署的 cloudflare/relay），留空不用</summary>
    public string? RelayUrl { get; set; }
    /// <summary>自己注册的 OneDrive 应用 ID（留空用内置的）</summary>
    public string? OneDriveClientId { get; set; }

    /// <summary>控制中心背景色晕缓慢流动（关闭后静止，更省电）</summary>
    public bool AnimatedBackground { get; set; } = true;
}

public sealed class RimePreferences
{
    /// <summary>默认输入方案：rime_ice 或 double_pinyin_flypy</summary>
    public string PrimarySchema { get; set; } = "rime_ice";

    /// <summary>候选菜单同时保留两种方案，方便 F4 / Ctrl+` 切换</summary>
    public bool KeepBothSchemas { get; set; } = true;

    public int PageSize { get; set; } = 5;
    public bool FuzzyEnEng { get; set; }
    public bool FuzzyInIng { get; set; }
    public bool FuzzyZhChSh { get; set; }
    public bool KeepRawFlypyPreedit { get; set; } = true;
    public bool CtrlSpaceOnlySwitch { get; set; }
    public bool TabPageFlip { get; set; } = true;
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
