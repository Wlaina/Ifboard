using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using IfboardWin.Models;

namespace IfboardWin.Services;

/// <summary>
/// 同步方式选择、老用户推断、WebDAV 地址安全校验、自动同步调度与按流量计费网络检测。
/// 与三端共同规格（规格-1.6第四批 A/B/C）保持严格一致。
/// </summary>
public static class SyncPolicy
{
    public const string MethodCloudflare = "cloudflare";
    public const string MethodSelfHosted = "selfhosted";
    public const string MethodWebDav = "webdav";
    public const string MethodOneDrive = "onedrive";
    public const string MethodLan = "lan";

    public const string BackupNone = "none";
    public const string BackupWebDav = "webdav";
    public const string BackupOneDrive = "onedrive";

    public const string AutoModeInterval = "interval";
    public const string AutoModeTimes = "times";

    public static readonly int[] AllowedIntervalMinutes = [30, 60, 180, 360, 720, 1440, 4320, 10080];

    public static bool IsValidMethod(string? value) =>
        value is MethodCloudflare or MethodSelfHosted or MethodWebDav or MethodOneDrive or MethodLan;

    public static bool IsValidBackup(string? value) =>
        value is BackupNone or BackupWebDav or BackupOneDrive;

    public static string MethodDisplayName(string method) => method switch
    {
        MethodCloudflare => "Cloudflare 云中转",
        MethodSelfHosted => "自建中继服务器",
        MethodWebDav => "WebDAV",
        MethodOneDrive => "OneDrive",
        MethodLan => "仅局域网",
        _ => "仅局域网"
    };

    public static string BackupDisplayName(string backup) => backup switch
    {
        BackupWebDav => "WebDAV",
        BackupOneDrive => "OneDrive",
        _ => "未设置"
    };

    public static string IntervalDisplayName(int minutes) => minutes switch
    {
        30 => "每 30 分钟",
        60 => "每 1 小时",
        180 => "每 3 小时",
        360 => "每 6 小时",
        720 => "每 12 小时",
        1440 => "每天（默认）",
        4320 => "每 3 天",
        10080 => "每周",
        _ => $"每 {minutes} 分钟"
    };

    /// <summary>
    /// 决定生效的主同步方式：
    /// 有显式保存值则原样返回；老用户未设置时按现状推断：
    /// 有中转地址且已配对 → cloudflare；WebDAV 配好 → webdav；OneDrive 已登录 → onedrive；否则 lan。
    /// </summary>
    public static string ResolvePrimaryMethod(
        AppSettings settings,
        WebDavConfig? dav,
        bool isPaired,
        bool oneDriveLoggedIn)
    {
        if (IsValidMethod(settings.SyncMethod))
            return settings.SyncMethod!;

        if (isPaired && ClipboardSyncService.NormalizeRelayUrl(settings.RelayUrl) != null)
            return MethodCloudflare;
        if (dav != null && WebDavService.IsBackupConfigured(dav))
            return MethodWebDav;
        if (oneDriveLoggedIn)
            return MethodOneDrive;
        return MethodLan;
    }

    public static string ResolvePrimaryMethod(AppSettings? settings = null, WebDavConfig? dav = null)
    {
        settings ??= AppSettingsService.Load();
        dav ??= WebDavService.LoadConfig();
        return ResolvePrimaryMethod(settings, dav, ClipboardSyncService.IsPaired, OneDriveService.Current != null);
    }

    /// <summary>
    /// 决定生效的备用同步方式（不能与主同步相同）：
    /// 老用户未设置过 SyncBackup 且主同步是 cloudflare 且配好了 WebDAV 时，兼容推断为 webdav；否则 none。
    /// </summary>
    public static string ResolveBackupMethod(
        AppSettings settings,
        WebDavConfig? dav,
        bool isPaired,
        bool oneDriveLoggedIn)
    {
        var primary = ResolvePrimaryMethod(settings, dav, isPaired, oneDriveLoggedIn);
        string raw;
        if (IsValidBackup(settings.SyncBackup))
        {
            raw = settings.SyncBackup!;
        }
        else if (primary == MethodCloudflare && dav != null && WebDavService.IsBackupConfigured(dav))
        {
            raw = BackupWebDav;
        }
        else
        {
            raw = BackupNone;
        }

        if (raw == primary)
            return BackupNone;
        return raw;
    }

    public static string ResolveBackupMethod(AppSettings? settings = null, WebDavConfig? dav = null)
    {
        settings ??= AppSettingsService.Load();
        dav ??= WebDavService.LoadConfig();
        return ResolveBackupMethod(settings, dav, ClipboardSyncService.IsPaired, OneDriveService.Current != null);
    }

    public static bool IsRelay(string method) => method is MethodCloudflare or MethodSelfHosted;

    public static string? RelayAddress(AppSettings settings) =>
        settings.SyncMethod == MethodSelfHosted ? settings.SelfHostedRelayUrl : settings.RelayUrl;

    public static void SelectRelay(AppSettings settings, string url)
    {
        if (SyncInvite.IsSelfHosted(url))
        {
            settings.SyncMethod = MethodSelfHosted;
            settings.SelfHostedRelayUrl = url;
        }
        else
        {
            settings.SyncMethod = MethodCloudflare;
            settings.RelayUrl = url;
        }
    }

    /// <summary>只启用当前主同步方式对应的中继。</summary>
    public static bool IsRelayActive(
        AppSettings settings,
        WebDavConfig? dav,
        bool isPaired,
        bool oneDriveLoggedIn) =>
        settings.SyncFeatureEnabled &&
        IsRelay(ResolvePrimaryMethod(settings, dav, isPaired, oneDriveLoggedIn)) &&
        isPaired &&
        ClipboardSyncService.NormalizeRelayUrl(RelayAddress(settings)) != null;

    public static bool IsRelayActive(AppSettings? settings = null, WebDavConfig? dav = null)
    {
        settings ??= AppSettingsService.Load();
        dav ??= WebDavService.LoadConfig();
        return IsRelayActive(settings, dav, ClipboardSyncService.IsPaired, OneDriveService.Current != null);
    }

    /// <summary>某一种云方式（cloudflare / webdav / onedrive）当前是否已具备可用凭据</summary>
    public static bool IsMethodConfigured(
        string method,
        AppSettings settings,
        WebDavConfig? dav,
        bool isPaired,
        bool oneDriveLoggedIn) => method switch
    {
        MethodSelfHosted => isPaired && ClipboardSyncService.NormalizeRelayUrl(settings.SelfHostedRelayUrl) != null,
        MethodCloudflare => isPaired && ClipboardSyncService.NormalizeRelayUrl(settings.RelayUrl) != null,
        MethodWebDav => dav != null && WebDavService.IsBackupConfigured(dav) && ValidateWebDavUrl(dav.Url).IsValid,
        MethodOneDrive => oneDriveLoggedIn,
        _ => false
    };

    // ---------------------------------------------------------------- WebDAV URL 校验（规格 A5）

    public sealed record WebDavUrlValidation(bool IsValid, bool IsPlaintextLanWarning, string? ErrorMessage);

    public static WebDavUrlValidation ValidateWebDavUrl(string? rawUrl)
    {
        var s = rawUrl?.Trim();
        if (string.IsNullOrWhiteSpace(s))
            return new(false, false, "请先填写 WebDAV 服务器地址。");

        if (!Uri.TryCreate(s, UriKind.Absolute, out var uri) || string.IsNullOrWhiteSpace(uri.Host))
            return new(false, false, "WebDAV 服务器地址格式不对，请填写完整网址（例如 https://dav.example.com/dav/）。");

        if (!string.IsNullOrEmpty(uri.UserInfo))
            return new(false, false, "服务器地址不能包含账号和密码，请在相应字段中填写。");

        if (uri.Scheme.Equals("https", StringComparison.OrdinalIgnoreCase))
            return new(true, false, null);

        if (uri.Scheme.Equals("http", StringComparison.OrdinalIgnoreCase))
        {
            if (IsLanHost(uri.Host))
                return new(true, true, null);
            return new(false, false, "自定义 WebDAV 服务器仅允许使用 https://；http:// 仅限局域网地址（如 192.168.x.x、10.x.x.x、localhost）。");
        }

        return new(false, false, "WebDAV 服务器地址只支持 https://（局域网允许 http://）。");
    }

    public static bool IsLanHost(string host)
    {
        var h = host.Trim().Trim('[', ']');
        if (string.IsNullOrEmpty(h)) return false;

        if (h.Equals("localhost", StringComparison.OrdinalIgnoreCase) ||
            h.EndsWith(".local", StringComparison.OrdinalIgnoreCase) ||
            h.EndsWith(".lan", StringComparison.OrdinalIgnoreCase) ||
            h.EndsWith(".home", StringComparison.OrdinalIgnoreCase) ||
            h.EndsWith(".internal", StringComparison.OrdinalIgnoreCase) ||
            h.EndsWith(".home.arpa", StringComparison.OrdinalIgnoreCase) ||
            (char.IsLetter(h[0]) && h.All(c => char.IsLetterOrDigit(c) || c == '-'))) // 不带点的本地主机名，安卓端同
        {
            return true;
        }

        if (!IPAddress.TryParse(h, out var ip))
            return false;

        if (IPAddress.IsLoopback(ip))
            return true;

        if (ip.IsIPv4MappedToIPv6)
            ip = ip.MapToIPv4();

        if (ip.AddressFamily == AddressFamily.InterNetwork)
        {
            var b = ip.GetAddressBytes();
            if (b[0] == 10) return true;                                  // 10.0.0.0/8
            if (b[0] == 172 && b[1] >= 16 && b[1] <= 31) return true;     // 172.16.0.0/12
            if (b[0] == 192 && b[1] == 168) return true;                  // 192.168.0.0/16
            if (b[0] == 169 && b[1] == 254) return true;                  // 169.254.0.0/16 链路本地
            if (b[0] == 100 && b[1] >= 64 && b[1] <= 127) return true;    // 100.64.0.0/10 内网/Tailscale
            return false;
        }

        if (ip.AddressFamily == AddressFamily.InterNetworkV6)
        {
            if (ip.IsIPv6LinkLocal || ip.IsIPv6SiteLocal) return true;
            var b = ip.GetAddressBytes();
            return (b[0] & 0xFE) == 0xFC; // fc00::/7 ULA
        }

        return false;
    }

    // ---------------------------------------------------------------- 自动同步调度（规格 C）

    public static int NormalizeIntervalMin(int raw)
    {
        if (AllowedIntervalMinutes.Contains(raw)) return raw;
        return 1440;
    }

    public static (bool Ok, List<TimeOnly> Times, string Normalized, string? Error) ParseAndValidateTimes(string? raw)
    {
        var list = new List<TimeOnly>();
        if (string.IsNullOrWhiteSpace(raw))
            return (false, list, "", "请至少填写 1 个固定时间（例如 09:00,21:00）。");

        var tokens = raw.Split([',', '，', ';', '；', ' '], StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        if (tokens.Length == 0)
            return (false, list, "", "请至少填写 1 个固定时间（例如 09:00,21:00）。");

        var seen = new HashSet<TimeOnly>();
        foreach (var tok in tokens)
        {
            if (!TimeOnly.TryParseExact(tok, ["HH:mm", "H:mm"], CultureInfo.InvariantCulture, DateTimeStyles.None, out var t))
                return (false, [], "", $"时间格式不对：「{tok}」（请用 24 小时制 HH:mm，例如 08:30）。");
            if (seen.Add(t))
                list.Add(t);
        }

        if (list.Count > 6)
            return (false, [], "", "每天最多设置 6 个固定时间。");

        list.Sort();
        var norm = string.Join(",", list.Select(t => t.ToString("HH:mm", CultureInfo.InvariantCulture)));
        return (true, list, norm, null);
    }

    /// <summary>
    /// 判断此刻是否应触发自动同步（纯函数，便于测试）：
    /// · 同步总开关关闭、自动同步关闭或正等待导入恢复后的首次同步确认 → false；
    /// · 开启「只在非按流量计费网络」且当前为按流量计费网络 → false；
    /// · 升级后首次 → true；
    /// · interval 模式 → 距上次同步 ≥ intervalMin 分钟；
    /// · times 模式 → 找今天或昨天不晚于此刻的最近一个计划时间点，若上次同步早于该时间点则补一次（错过多次也只补一次）。
    /// </summary>
    public static bool ShouldAutoSync(
        AppSettings settings,
        long lastSyncUnixMs,
        DateTimeOffset nowLocal,
        bool isMeteredNetwork,
        string currentAppVersion)
    {
        if (!settings.SyncFeatureEnabled || !settings.AutoSyncDaily)
            return false;
        if (settings.PendingRestoreSyncChoice)
            return false;
        if (settings.AutoSyncWifiOnly && isMeteredNetwork)
            return false;

        var upgraded = !string.IsNullOrEmpty(currentAppVersion) &&
                       !string.Equals(settings.LastSyncAppVersion, currentAppVersion, StringComparison.Ordinal);
        if (upgraded)
            return true;

        var mode = string.Equals(settings.AutoSyncMode, AutoModeTimes, StringComparison.OrdinalIgnoreCase)
            ? AutoModeTimes
            : AutoModeInterval;

        // 系统时间被往回调过，上次同步落在「未来」：按到点处理，否则要等时间追上才会再同步
        if (lastSyncUnixMs > nowLocal.ToUnixTimeMilliseconds() + 5 * 60_000L)
            return true;

        if (mode == AutoModeTimes)
        {
            var (ok, times, _, _) = ParseAndValidateTimes(settings.AutoSyncTimes);
            if (!ok || times.Count == 0)
                return false;

            DateTimeOffset? latestDue = null;
            var today = DateOnly.FromDateTime(nowLocal.DateTime);
            foreach (var day in new[] { today, today.AddDays(-1) })
            {
                foreach (var t in times)
                {
                    var dt = day.ToDateTime(t);
                    var candidate = new DateTimeOffset(dt, nowLocal.Offset);
                    if (candidate <= nowLocal && (latestDue == null || candidate > latestDue.Value))
                        latestDue = candidate;
                }
            }

            if (latestDue == null)
                return false;
            if (lastSyncUnixMs <= 0)
                return true;

            return lastSyncUnixMs < latestDue.Value.ToUnixTimeMilliseconds();
        }
        else
        {
            var intervalMs = NormalizeIntervalMin(settings.AutoSyncIntervalMin) * 60_000L;
            if (lastSyncUnixMs <= 0)
                return true;
            return nowLocal.ToUnixTimeMilliseconds() - lastSyncUnixMs >= intervalMs;
        }
    }

    // ---------------------------------------------------------------- 按流量计费网络检测（Windows NLM COM）

    private const uint NlmConnectionCostFixed = 0x2;
    private const uint NlmConnectionCostVariable = 0x4;
    private const uint NlmConnectionCostOverDataLimit = 0x10000;
    private const uint NlmConnectionCostApproachingDataLimit = 0x80000;
    private const uint NlmConnectionCostRoaming = 0x40000;

    [ComImport]
    [Guid("DCB00008-570F-4A9B-8D69-199FDBA5723B")]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface INetworkCostManager
    {
        void GetCost(out uint pCost, IntPtr pDestIPAddr);
    }

    /// <summary>检测当前 Windows 网络是否为按流量计费（如手机热点 / 蜂窝网络 / 手动标记为按流量计费）</summary>
    public static bool IsMeteredNetwork()
    {
        try
        {
            var t = Type.GetTypeFromCLSID(new Guid("DCB00C01-570F-4A9B-8D69-199FDBA5723B"));
            if (t == null) return false;
            var obj = Activator.CreateInstance(t);
            try
            {
                if (obj is INetworkCostManager costMgr)
                {
                    costMgr.GetCost(out var cost, IntPtr.Zero);
                    const uint meteredMask =
                        NlmConnectionCostFixed |
                        NlmConnectionCostVariable |
                        NlmConnectionCostOverDataLimit |
                        NlmConnectionCostApproachingDataLimit |
                        NlmConnectionCostRoaming;
                    return (cost & meteredMask) != 0;
                }
            }
            finally
            {
                if (obj != null && Marshal.IsComObject(obj))
                    Marshal.ReleaseComObject(obj);
            }
        }
        catch
        {
            // 精简系统或无网络服务时默认视为非按流量计费，不阻塞正常同步
        }
        return false;
    }
}
