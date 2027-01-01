using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Xml.Linq;
using IfboardWin.Models;

namespace IfboardWin.Services;

public static class WebDavService
{
    public const string ProjectHomeUrl = "https://github.com/Wlaina/Ifboard";

    public const string DefaultAppReleaseApi =
        "https://api.github.com/repos/Wlaina/Ifboard/releases?per_page=10";

    private sealed record DavEntry(string Name, bool IsDirectory, long Size, DateTimeOffset LastModified);

    private static readonly JsonSerializerOptions JsonOptions = new() { WriteIndented = true };

    private static readonly string[] PersonalRootFiles =
    [
        "default.custom.yaml",
        "double_pinyin_flypy.custom.yaml",
        "rime_ice.custom.yaml",
        .. RimeSchemaCatalog.OtherDoublePinyin.Select(id => id + ".custom.yaml"),
        "weasel.custom.yaml",
        "custom_phrase.txt",
        "custom_phrase_double.txt",
        LearnLua.CompletionsFile,
        LearnLua.BlockFile
    ];

    #region DPAPI Credential Storage

    public static WebDavConfig LoadConfig()
    {
        try
        {
            if (!File.Exists(Paths.WebDavFile))
                return new WebDavConfig();

            var protectedBytes = File.ReadAllBytes(Paths.WebDavFile);
            var rawBytes = DpapiUnprotect(protectedBytes);
            var json = Encoding.UTF8.GetString(rawBytes);
            var cfg = JsonSerializer.Deserialize<WebDavConfig>(json, JsonOptions);
            return cfg ?? new WebDavConfig();
        }
        catch
        {
            return new WebDavConfig();
        }
    }

    public static void SaveConfig(WebDavConfig cfg)
    {
        Directory.CreateDirectory(Paths.IfboardDataDir);
        cfg.Url = string.IsNullOrWhiteSpace(cfg.Url) ? WebDavConfig.KoofrUrl : cfg.Url.Trim().TrimEnd('/');
        cfg.Dir = string.IsNullOrWhiteSpace(cfg.Dir) ? "Ifboard" : cfg.Dir.Trim().Trim('/');
        cfg.User = cfg.User.Trim();

        var json = JsonSerializer.Serialize(cfg, JsonOptions);
        var rawBytes = Encoding.UTF8.GetBytes(json);
        var protectedBytes = DpapiProtect(rawBytes);
        File.WriteAllBytes(Paths.WebDavFile, protectedBytes);
    }

    /// <summary>尝试从历史安装中留存的旧版 webdav_config.json 读取账号（仅当本地尚无凭据时使用）</summary>
    public static WebDavConfig? TryReadLegacyConfig()
    {
        try
        {
            var path = Paths.FindLegacyWebDavJson();
            if (path == null) return null;
            using var doc = JsonDocument.Parse(File.ReadAllText(path, Encoding.UTF8));
            var root = doc.RootElement;
            var url = root.TryGetProperty("url", out var u) ? u.GetString() : null;
            var user = root.TryGetProperty("user", out var usr) ? usr.GetString() : null;
            var pass = root.TryGetProperty("password", out var pwd)
                ? pwd.GetString()
                : (root.TryGetProperty("pass", out var pwd2) ? pwd2.GetString() : null);
            var dir = root.TryGetProperty("dir", out var d) ? d.GetString() : null;
            if (string.IsNullOrWhiteSpace(user) || string.IsNullOrWhiteSpace(pass))
                return null;

            return new WebDavConfig
            {
                Url = string.IsNullOrWhiteSpace(url) ? WebDavConfig.KoofrUrl : url.Trim().TrimEnd('/'),
                User = user.Trim(),
                Password = pass,
                Dir = string.IsNullOrWhiteSpace(dir) ? "Ifboard" : dir.Trim().Trim('/')
            };
        }
        catch
        {
            return null;
        }
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct DATA_BLOB
    {
        public int cbData;
        public nint pbData;
    }

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool CryptProtectData(
        ref DATA_BLOB pDataIn,
        string? szDataDescr,
        nint pOptionalEntropy,
        nint pvReserved,
        nint pPromptStruct,
        int dwFlags,
        ref DATA_BLOB pDataOut
    );

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool CryptUnprotectData(
        ref DATA_BLOB pDataIn,
        nint ppszDataDescr,
        nint pOptionalEntropy,
        nint pvReserved,
        nint pPromptStruct,
        int dwFlags,
        ref DATA_BLOB pDataOut
    );

    [DllImport("kernel32.dll")]
    private static extern nint LocalFree(nint hMem);

    internal static byte[] DpapiProtect(byte[] plain)
    {
        var inBlob = new DATA_BLOB();
        var outBlob = new DATA_BLOB();
        var inPtr = Marshal.AllocHGlobal(plain.Length);
        try
        {
            Marshal.Copy(plain, 0, inPtr, plain.Length);
            inBlob.cbData = plain.Length;
            inBlob.pbData = inPtr;

            if (!CryptProtectData(ref inBlob, "IfboardWebDav", nint.Zero, nint.Zero, nint.Zero, 0x1, ref outBlob))
                throw new InvalidOperationException($"DPAPI 加密失败: 0x{Marshal.GetLastWin32Error():X}");

            var result = new byte[outBlob.cbData];
            Marshal.Copy(outBlob.pbData, result, 0, result.Length);
            return result;
        }
        finally
        {
            Marshal.FreeHGlobal(inPtr);
            if (outBlob.pbData != nint.Zero) LocalFree(outBlob.pbData);
        }
    }

    internal static byte[] DpapiUnprotect(byte[] cipher)
    {
        var inBlob = new DATA_BLOB();
        var outBlob = new DATA_BLOB();
        var inPtr = Marshal.AllocHGlobal(cipher.Length);
        try
        {
            Marshal.Copy(cipher, 0, inPtr, cipher.Length);
            inBlob.cbData = cipher.Length;
            inBlob.pbData = inPtr;

            if (!CryptUnprotectData(ref inBlob, nint.Zero, nint.Zero, nint.Zero, nint.Zero, 0x1, ref outBlob))
                throw new InvalidOperationException($"DPAPI 解密失败: 0x{Marshal.GetLastWin32Error():X}");

            var result = new byte[outBlob.cbData];
            Marshal.Copy(outBlob.pbData, result, 0, result.Length);
            return result;
        }
        finally
        {
            Marshal.FreeHGlobal(inPtr);
            if (outBlob.pbData != nint.Zero) LocalFree(outBlob.pbData);
        }
    }

    #endregion

    #region WebDAV Protocol & Sync

    public static async Task<string> TestConnectionAsync(WebDavConfig cfg, CancellationToken ct = default)
    {
        var urlCheck = ValidateConfig(cfg);
        using var http = CreateClient(cfg);
        var baseUrl = await EnsureMkcolPathAsync(http, cfg, ct);
        var items = await PropFindAsync(http, baseUrl, ct);
        var deviceNames = items
            .Where(i => i.IsDirectory && !i.Name.StartsWith("_", StringComparison.Ordinal))
            .Select(i => i.Name)
            .OrderBy(n => n, StringComparer.OrdinalIgnoreCase)
            .ToList();
        var store = new WebDavSettingsRemoteStore(http, baseUrl);
        var cloudSettings = 0;
        try { cloudSettings = await SettingsSyncEngine.CountCloudSettingsAsync(store, ct); } catch { }
        var listStr = deviceNames.Count > 0 ? $"（{string.Join(" · ", deviceNames)}）" : "";
        var settingsStr = cloudSettings > 0 ? $" · 云端设置（{cloudSettings} 项）" : "";
        var warnStr = urlCheck.IsPlaintextLanWarning ? "（注意：当前使用 http://，密码会明文传输）" : "";
        return $"WebDAV 连接成功：云端已有 {deviceNames.Count} 台同步设备{listStr}{settingsStr}{warnStr}";
    }

    public static async Task<string> TestOneDriveSyncAsync(CancellationToken ct = default)
    {
        var od = OneDriveService.Current
            ?? throw new InvalidOperationException("请先登录 OneDrive 账号。");
        var store = new OneDriveRemoteStore(od);
        await store.EnsureDirAsync("", ct);
        var dirs = await store.ListDirsAsync("", ct);
        var deviceNames = dirs
            .Where(n => !n.StartsWith("_", StringComparison.Ordinal) && !n.StartsWith(".", StringComparison.Ordinal))
            .OrderBy(n => n, StringComparer.OrdinalIgnoreCase)
            .ToList();
        var cloudSettings = 0;
        try { cloudSettings = await SettingsSyncEngine.CountCloudSettingsAsync(store, ct); } catch { }
        var listStr = deviceNames.Count > 0 ? $"（{string.Join(" · ", deviceNames)}）" : "";
        var settingsStr = cloudSettings > 0 ? $" · 云端设置（{cloudSettings} 项）" : "";
        return $"OneDrive 连接成功（{od.Account}）：云端已有 {deviceNames.Count} 台同步设备{listStr}{settingsStr}";
    }

    private static string CloudMigratedFlag => Path.Combine(Paths.IfboardDataDir, "cf-store-migrated");
    private static string CloudSettingsStateFile(CloudStore cloud) => Path.Combine(Paths.IfboardDataDir, cloud.SettingsStateName);
    private static string CloudImportedDictStateFile(CloudStore cloud) => Path.Combine(Paths.IfboardDataDir, cloud.ImportedDictStateName);
    internal static string OneDriveSettingsStateFile => Path.Combine(Paths.IfboardDataDir, "settings_sync_state_od.json");
    internal static string OneDriveImportedDictStateFile => Path.Combine(Paths.IfboardDataDir, "imported_dict_sync_state_od.json");
    internal const long BackupIntervalMs = 7L * 24 * 60 * 60 * 1000;

    /// <summary>WebDAV 是否已配好账号与密码</summary>
    public static bool IsBackupConfigured(WebDavConfig? cfg = null)
    {
        cfg ??= LoadConfig();
        return !string.IsNullOrWhiteSpace(cfg.User) && !string.IsNullOrWhiteSpace(cfg.Password);
    }

    /// <summary>当前主同步或备用同步至少配好了一个云渠道（Cloudflare / WebDAV / OneDrive）</summary>
    public static bool IsAnySyncConfigured(WebDavConfig? cfg = null, AppSettings? settings = null)
    {
        settings ??= AppSettingsService.Load();
        if (!settings.SyncFeatureEnabled) return false;
        cfg ??= LoadConfig();
        var isPaired = ClipboardSyncService.IsPaired;
        var odReady = OneDriveService.Current != null;
        var primary = SyncPolicy.ResolvePrimaryMethod(settings, cfg, isPaired, odReady);
        var backup = SyncPolicy.ResolveBackupMethod(settings, cfg, isPaired, odReady);
        return SyncPolicy.IsMethodConfigured(primary, settings, cfg, isPaired, odReady) ||
               (backup != SyncPolicy.BackupNone && SyncPolicy.IsMethodConfigured(backup, settings, cfg, isPaired, odReady));
    }

    /// <summary>上一次同步实际走的通道，给界面显示</summary>
    public static string LastSyncVia(AppSettings? settings = null)
    {
        settings ??= AppSettingsService.Load();
        if (!string.IsNullOrWhiteSpace(settings.LastSyncVia))
        {
            return settings.LastSyncVia switch
            {
                "网盘" => "WebDAV",
                "备用网盘" => "备用 WebDAV",
                _ => settings.LastSyncVia!
            };
        }
        return SyncPolicy.MethodDisplayName(SyncPolicy.ResolvePrimaryMethod(settings));
    }

    /// <summary>清空全部本机同步进度记录（用于导入备份后防止旧数据静默覆盖云端；保留本机私有开关）</summary>
    public static void ClearSyncProgress(string? dataDir = null)
    {
        var dir = dataDir ?? Paths.IfboardDataDir;
        if (!Directory.Exists(dir)) return;
        var names = new[]
        {
            "settings_sync_state.json",
            "settings_sync_state_cf.json",
            "settings_sync_state_od.json",
            "imported_dict_sync_state.json",
            "imported_dict_sync_state_cf.json",
            "imported_dict_sync_state_od.json"
        };
        foreach (var p in names.Select(name => Path.Combine(dir, name))
                     .Concat(Directory.EnumerateFiles(dir, "settings_sync_state_self_*"))
                     .Concat(Directory.EnumerateFiles(dir, "imported_dict_sync_state_self_*")))
        {
            try { if (File.Exists(p)) File.Delete(p); } catch { }
        }
    }

    /// <summary>按当前主同步方式创建远端存储（给云端备份与恢复共用）；若主同步未配好或为仅局域网则返回 null</summary>
    public static async Task<(SettingsSyncEngine.IRemoteStore Store, IDisposable? Cleanup, string Label)?> OpenPrimaryStoreAsync(
        AppSettings settings,
        WebDavConfig cfg,
        CancellationToken ct)
    {
        var method = SyncPolicy.ResolvePrimaryMethod(settings, cfg, ClipboardSyncService.IsPaired, OneDriveService.Current != null);
        switch (method)
        {
            case SyncPolicy.MethodCloudflare:
            case SyncPolicy.MethodSelfHosted:
            {
                var cloud = CloudStore.TryCreate();
                if (cloud == null) return null;
                return (cloud, cloud, method == SyncPolicy.MethodSelfHosted ? "自建中继服务器" : "Cloudflare");
            }
            case SyncPolicy.MethodWebDav:
            {
                if (!IsBackupConfigured(cfg) || !SyncPolicy.ValidateWebDavUrl(cfg.Url).IsValid) return null;
                var http = CreateClient(cfg);
                try
                {
                    var root = await EnsureMkcolPathAsync(http, cfg, ct);
                    return (new WebDavSettingsRemoteStore(http, root), http, "WebDAV");
                }
                catch
                {
                    http.Dispose();
                    throw;
                }
            }
            case SyncPolicy.MethodOneDrive:
            {
                var od = OneDriveService.Current;
                if (od == null) return null;
                var store = new OneDriveRemoteStore(od);
                await store.EnsureDirAsync("", ct);
                return (store, null, "OneDrive");
            }
            default:
                return null;
        }
    }

    /// <summary>
    /// 主同步 + 备用同步调度核心（供 SyncUserDbAsync 与单元测试共用）：
    /// · 配了主同步就先走主同步；失败且备用已配好时自动改走备用；
    /// · 取消操作（ct.IsCancellationRequested）绝不触发回落；
    /// · 主同步正常时，若距上次备用同步超过 7 天，顺带静默同步一次备用（备用失败不影响主结果）。
    /// </summary>
    internal static async Task<SyncResult> ExecuteWithFallbackAsync(
        bool hasPrimary,
        bool hasBackup,
        long lastBackupUnixMs,
        long nowUnixMs,
        Func<CancellationToken, Task<SyncResult>> runPrimary,
        Func<CancellationToken, Task<SyncResult>> runBackup,
        Action<string> setLastVia,
        Action<long> setLastBackupUnixMs,
        IProgress<string>? progress = null,
        CancellationToken ct = default,
        string primaryVia = "Cloudflare",
        string backupVia = "WebDAV",
        string backupFallbackVia = "备用 WebDAV")
    {
        if (!hasPrimary)
        {
            var webRes = await runBackup(ct);
            setLastBackupUnixMs(nowUnixMs);
            setLastVia(backupVia);
            return webRes with { Via = backupVia };
        }

        SyncResult primaryRes;
        try
        {
            primaryRes = await runPrimary(ct);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception)
        {
            if (!hasBackup) throw;
            progress?.Report($"{primaryVia} 连接失败，自动改走{backupFallbackVia}…");
            var fallbackRes = await runBackup(ct);
            setLastBackupUnixMs(nowUnixMs);
            setLastVia(backupFallbackVia);
            return fallbackRes with { Via = backupFallbackVia };
        }

        setLastVia(primaryVia);
        if (hasBackup && nowUnixMs - lastBackupUnixMs > BackupIntervalMs)
        {
            try
            {
                await runBackup(ct);
                setLastBackupUnixMs(nowUnixMs);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch
            {
                // 每周顺带备份失败不影响主同步结果
            }
        }
        return primaryRes with { Via = primaryVia };
    }

    /// <summary>
    /// 「立即同步」与自动同步的统一入口：
    /// 按 ifb_sync_method（cloudflare / webdav / onedrive / lan）走主同步，
    /// 按 ifb_sync_backup（none / webdav / onedrive）在主同步失败时回落并在主同步正常时每 7 天顺带同步一次。
    /// </summary>
    public static async Task<SyncResult> SyncUserDbAsync(
        WebDavConfig cfg,
        IProgress<string>? progress = null,
        CancellationToken ct = default,
        SettingsSyncEngine.ConflictStrategy strategy = SettingsSyncEngine.ConflictStrategy.Default)
    {
        var settings = AppSettingsService.Load();
        if (!settings.SyncFeatureEnabled)
            throw new InvalidOperationException("同步总开关已关闭。");

        var isPaired = ClipboardSyncService.IsPaired;
        var odReady = OneDriveService.Current != null;
        var primaryMethod = SyncPolicy.ResolvePrimaryMethod(settings, cfg, isPaired, odReady);
        var backupMethod = SyncPolicy.ResolveBackupMethod(settings, cfg, isPaired, odReady);

        var hasPrimary = SyncPolicy.IsMethodConfigured(primaryMethod, settings, cfg, isPaired, odReady);
        var hasBackup = backupMethod != SyncPolicy.BackupNone &&
                        SyncPolicy.IsMethodConfigured(backupMethod, settings, cfg, isPaired, odReady);

        if (!hasPrimary && !hasBackup)
        {
            throw new InvalidOperationException(primaryMethod == SyncPolicy.MethodLan
                ? "当前主同步方式为「仅局域网」，不进行云端词库同步。如需云端同步，请更换同步方式或配置备用同步。"
                : $"当前主同步（{SyncPolicy.MethodDisplayName(primaryMethod)}）尚未配好，请先完成配置。");
        }

        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var primaryLabel = primaryMethod switch
        {
            SyncPolicy.MethodCloudflare => "Cloudflare",
            SyncPolicy.MethodSelfHosted => "自建中继服务器",
            SyncPolicy.MethodWebDav => "WebDAV",
            SyncPolicy.MethodOneDrive => "OneDrive",
            _ => "WebDAV"
        };
        var backupLabel = backupMethod == SyncPolicy.BackupOneDrive ? "OneDrive" : "WebDAV";
        var backupFallbackLabel = backupMethod == SyncPolicy.BackupOneDrive ? "备用 OneDrive" : "备用 WebDAV";

        Task<SyncResult> RunMethod(string method, CancellationToken token, SettingsSyncEngine.ConflictStrategy how) => method switch
        {
            SyncPolicy.MethodCloudflare or SyncPolicy.MethodSelfHosted => SyncUserDbCloudAsync(method, cfg, IsBackupConfigured(cfg) && SyncPolicy.ValidateWebDavUrl(cfg.Url).IsValid, progress, token, how),
            SyncPolicy.MethodWebDav => SyncUserDbWebDavAsync(cfg, progress, token, how),
            SyncPolicy.MethodOneDrive => SyncUserDbOneDriveAsync(progress, token, how),
            _ => throw new InvalidOperationException("当前同步方式不支持云端词库同步。")
        };

        // 主同步成功后顺带写的备用只是它的副本：以刚同步好的本机为准，
        // 不然备用里的旧内容会反过来盖掉刚从主同步拿到的新设置。主同步失败改走备用时仍按用户选的来
        var primaryOk = false;
        var result = await ExecuteWithFallbackAsync(
            hasPrimary: hasPrimary,
            hasBackup: hasBackup,
            lastBackupUnixMs: settings.LastBackupUnixMs,
            nowUnixMs: nowMs,
            runPrimary: async token =>
            {
                var r = await RunMethod(primaryMethod, token, strategy);
                primaryOk = true;
                return r;
            },
            runBackup: token => RunMethod(backupMethod, token, primaryOk ? SettingsSyncEngine.ConflictStrategy.PreferLocal : strategy),
            setLastVia: via =>
            {
                var latest = AppSettingsService.Load();
                latest.LastSyncVia = via;
                latest.LastSyncAppVersion = typeof(Paths).Assembly.GetName().Version?.ToString() ?? "";
                latest.LastSyncUnixMs = nowMs;
                AppSettingsService.Save(latest);
            },
            setLastBackupUnixMs: ts =>
            {
                var latest = AppSettingsService.Load();
                latest.LastBackupUnixMs = ts;
                AppSettingsService.Save(latest);
            },
            progress: progress,
            ct: ct,
            primaryVia: primaryLabel,
            backupVia: backupLabel,
            backupFallbackVia: backupFallbackLabel);

        return result;
    }

    private static async Task<SyncResult> SyncUserDbCloudAsync(
        string method,
        WebDavConfig cfg,
        bool webDavReady,
        IProgress<string>? progress,
        CancellationToken ct,
        SettingsSyncEngine.ConflictStrategy strategy = SettingsSyncEngine.ConflictStrategy.Default)
    {
        using var cloud = CloudStore.TryCreate()
            ?? throw new InvalidOperationException("请先配置中继地址并完成配对。");

        var selfHosted = method == SyncPolicy.MethodSelfHosted;
        var migrated = selfHosted || File.Exists(CloudMigratedFlag);
        // 别的设备已经把设置搬到 Cloudflare 了：不要再让 WebDAV 上的旧内容经本机盖过去
        if (!migrated && webDavReady && await SettingsSyncEngine.CountCloudSettingsAsync(cloud, ct) > 0)
            migrated = true;
        if (!migrated && webDavReady)
        {
            try
            {
                progress?.Report("首次使用云中转：先从 WebDAV 拉取旧数据…");
                await SyncUserDbWebDavAsync(cfg, progress, ct, strategy);
                migrated = true;
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch
            {
                // WebDAV 暂时连不上：先同步 Cloudflare，下次再迁移
            }
        }
        else
        {
            migrated = true;
        }

        var label = selfHosted ? "自建中继服务器" : "Cloudflare";
        var res = await SyncWithStoreAsync(cloud, CloudSettingsStateFile(cloud), label, progress, ct, strategy, CloudImportedDictStateFile(cloud));
        if (!selfHosted && migrated)
        {
            Directory.CreateDirectory(Paths.IfboardDataDir);
            File.WriteAllText(CloudMigratedFlag, DateTimeOffset.UtcNow.ToString("O"));
        }
        cfg.LastSyncUnixMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        SaveConfig(cfg);
        return res with { Via = label };
    }

    public static async Task<SyncResult> SyncUserDbWebDavAsync(
        WebDavConfig cfg,
        IProgress<string>? progress = null,
        CancellationToken ct = default,
        SettingsSyncEngine.ConflictStrategy strategy = SettingsSyncEngine.ConflictStrategy.Default)
    {
        ValidateConfig(cfg);
        using var http = CreateClient(cfg);
        var remoteRoot = await EnsureMkcolPathAsync(http, cfg, ct);
        var res = await SyncWithStoreAsync(new WebDavSettingsRemoteStore(http, remoteRoot), Paths.SettingsSyncStateFile, "WebDAV", progress, ct, strategy, Paths.ImportedDictSyncStateFile);
        cfg.LastSyncUnixMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        SaveConfig(cfg);
        return res with { Via = "WebDAV" };
    }

    public static async Task<SyncResult> SyncUserDbOneDriveAsync(
        IProgress<string>? progress = null,
        CancellationToken ct = default,
        SettingsSyncEngine.ConflictStrategy strategy = SettingsSyncEngine.ConflictStrategy.Default)
    {
        var od = OneDriveService.Current
            ?? throw new InvalidOperationException("请先登录 OneDrive 账号。");
        var store = new OneDriveRemoteStore(od);
        await store.EnsureDirAsync("", ct);
        var res = await SyncWithStoreAsync(store, OneDriveSettingsStateFile, "OneDrive", progress, ct, strategy, OneDriveImportedDictStateFile);
        return res with { Via = "OneDrive" };
    }

    /// <summary>和放在内存里的「云端」同步一次：手机和电脑配对后搬词库、短语用（见 <see cref="MoveSettings"/>），不影响平时同步的进度</summary>
    internal static async Task ExchangeAsync(SettingsSyncEngine.IRemoteStore store, CancellationToken ct)
    {
        var state = Path.Combine(Path.GetTempPath(), $"ifb-move-{Guid.NewGuid():N}.json");
        try { await SyncWithStoreAsync(store, state, "", null, ct, importedDictStateFile: null); }
        finally { File.Delete(state); }
    }

    /// <summary>词库快照与个人设置的完整同步，Cloudflare / WebDAV / OneDrive 共用（云端布局：&lt;设备号&gt;/*.userdb.txt、_settings/…）</summary>
    private static async Task<SyncResult> SyncWithStoreAsync(
        SettingsSyncEngine.IRemoteStore store,
        string settingsStateFile,
        string via,
        IProgress<string>? progress,
        CancellationToken ct,
        SettingsSyncEngine.ConflictStrategy strategy = SettingsSyncEngine.ConflictStrategy.Default,
        string? importedDictStateFile = null)
    {
        var cloud = store as CloudStore;

        progress?.Report("1/5 正在导出本地词频快照...");
        Directory.CreateDirectory(GetSyncRoot());
        var preSyncCode = await RimeProcessService.SyncAsync();
        if (preSyncCode != 0)
            throw new InvalidOperationException($"本地词库导出失败（返回码 {preSyncCode}）。");

        var syncRoot = GetSyncRoot();
        var deviceId = ResolveDeviceId(syncRoot);
        var localDeviceDir = Path.Combine(syncRoot, deviceId);
        Directory.CreateDirectory(localDeviceDir);
        await store.EnsureDirAsync(deviceId, ct);

        progress?.Report("2/5 正在扫描并拉取其他设备词库...");
        var otherDevices = new List<string>();
        int downloaded = 0;
        foreach (var dev in await store.ListDirsAsync("", ct))
        {
            // 跳过本机目录及下划线开头的系统配置快照目录（如 _pc_profile）
            if (string.Equals(dev, deviceId, StringComparison.Ordinal)) continue;
            if (dev.StartsWith("_", StringComparison.Ordinal) || dev.StartsWith(".", StringComparison.Ordinal)) continue;
            otherDevices.Add(dev);
            var targetLocalDir = Path.Combine(syncRoot, dev);
            foreach (var name in await store.ListNamesAsync(dev, ct))
            {
                if (!name.EndsWith(".userdb.txt", StringComparison.OrdinalIgnoreCase)) continue;
                var localPath = Path.Combine(targetLocalDir, name);
                if (cloud != null && File.Exists(localPath) &&
                    (await cloud.EntryAsync($"{dev}/{name}", ct))?.Sha256 == CloudStore.Sha256Hex(await File.ReadAllBytesAsync(localPath, ct)))
                    continue;
                var blob = await store.GetWithMetaAsync($"{dev}/{name}", ct);
                if (blob == null || blob.Bytes.Length == 0) continue;
                Directory.CreateDirectory(targetLocalDir);
                var tmp = localPath + ".tmp";
                await File.WriteAllBytesAsync(tmp, blob.Bytes, ct);
                File.Move(tmp, localPath, overwrite: true);
                if (store is MoveSettings.MemStore) MoveSettings.PrepareDict(Paths.RimeUserDir, name);
                downloaded++;
            }
        }

        if (downloaded > 0)
        {
            progress?.Report($"3/5 已获取 {downloaded} 份云端词库，正在合并生效...");
            var mergeCode = await RimeProcessService.SyncAsync();
            if (mergeCode != 0)
                throw new InvalidOperationException($"云端词库已拉取，但合并时返回码 {mergeCode}，请点击左侧「重新部署」重试。");
        }
        else
        {
            progress?.Report("3/5 云端暂无更多其他设备词库需要合并");
        }

        progress?.Report($"4/5 正在经{via}上传本机词库（已含合并结果）...");
        int uploaded = 0;
        foreach (var file in Directory.GetFiles(localDeviceDir, "*.userdb.txt"))
        {
            if (new FileInfo(file).Length == 0) continue;
            var name = Path.GetFileName(file);
            var bytes = await File.ReadAllBytesAsync(file, ct);
            // Cloudflare 上内容没变就不传
            if (cloud != null && (await cloud.EntryAsync($"{deviceId}/{name}", ct))?.Sha256 == CloudStore.Sha256Hex(bytes))
                continue;
            await store.PutAsync($"{deviceId}/{name}", bytes, "text/plain", ct);
            uploaded++;
        }

        progress?.Report("5/5 正在同步个人设置与自定义短语...");
        SettingsSyncEngine.SyncOutcome settingsRes;
        LightFilesIgnoreUntilUtc = DateTime.MaxValue; // 自己写下来的文件不用再触发一次轻量上传
        try
        {
            settingsRes = await SettingsSyncEngine.SyncAllAsync(
                Paths.RimeUserDir,
                settingsStateFile,
                store,
                deviceId,
                ct,
                strategy: strategy);
        }
        finally
        {
            LightFilesIgnoreUntilUtc = DateTime.UtcNow.AddSeconds(3);
        }
        ImportedDictSyncService.SyncResult? importedDictRes = null;
        string? importedDictError = null;
        if (importedDictStateFile != null && ImportedDictSyncService.IsEnabled())
        {
            progress?.Report("正在同步手动导入词库...");
            try
            {
                importedDictRes = await ImportedDictSyncService.SyncAsync(
                    UserDictService.Dir,
                    importedDictStateFile,
                    Paths.ImportedDictBackupDir,
                    store,
                    deviceId,
                    ct,
                    strategy: strategy);
                importedDictRes = importedDictRes with { Via = via };
                ImportedDictSyncService.RecordLastSync(via);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception ex)
            {
                importedDictError = ex.Message;
            }
        }

        var needRebuildImported = importedDictRes?.NeedsEngineReload == true;
        if (needRebuildImported)
        {
            progress?.Report("正在重建手动导入词库包...");
            await Task.Run(UserDictService.Rebuild, ct);
        }

        if (settingsRes.Downloaded > 0 || needRebuildImported)
        {
            progress?.Report(settingsRes.Downloaded > 0
                ? $"正在应用 {settingsRes.Downloaded} 项设置并重新部署..."
                : "正在重新部署手动导入词库...");
            RimeConfigService.EnsurePostSyncSupportFiles();
            var deployCode = await RimeProcessService.DeployAsync();
            if (deployCode != 0)
                throw new InvalidOperationException($"云端变更已拉取，但部署返回码 {deployCode}，请点击左侧「重新部署」重试。");
        }

        var touchSamples = 0;
        try
        {
            var touch = await store.GetWithMetaAsync("_touch_model/touch_model.json", ct);
            if (touch != null)
            {
                using var doc = JsonDocument.Parse(touch.Bytes);
                if (doc.RootElement.TryGetProperty("samples", out var sm) && sm.TryGetInt32(out var count))
                    touchSamples = Math.Max(0, count);
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch
        {
            // 云端没有触摸习惯或暂不可读时静默忽略
        }

        return new SyncResult(
            uploaded,
            downloaded,
            otherDevices,
            touchSamples,
            settingsRes.Uploaded,
            settingsRes.Downloaded,
            settingsRes.ChangedFiles.Any(LightFiles.Contains),
            ImportedDicts: importedDictRes,
            ImportedDictError: importedDictError);
    }

    /// <summary>同步正在写个人词条 / 屏蔽表：这段时间里的文件变动是自己造成的</summary>
    public static DateTime LightFilesIgnoreUntilUtc = DateTime.MinValue;

    /// <summary>轻量同步只管个人补全词条和学词屏蔽表：不导出词库、不重新部署（Lua 每 15 秒按修改时间重读）</summary>
    public static readonly IReadOnlySet<string> LightFiles =
        new HashSet<string>(StringComparer.OrdinalIgnoreCase) { LearnLua.CompletionsFile, LearnLua.BlockFile };

    internal static async Task<T?> ExecuteLightWithFallbackAsync<T>(
        bool hasPrimary,
        bool hasBackup,
        Func<CancellationToken, Task<T>> runPrimary,
        Func<CancellationToken, Task<T>> runBackup,
        CancellationToken ct = default) where T : class
    {
        if (hasPrimary)
        {
            try
            {
                return await runPrimary(ct);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch
            {
                if (!hasBackup) throw;
            }
        }
        if (!hasBackup) return null;
        return await runBackup(ct);
    }

    /// <summary>
    /// 只同步个人补全词条和学词屏蔽表。按当前主同步与备用同步执行；同步总开关关闭、等待恢复确认或都没配置时返回 null。
    /// </summary>
    public static async Task<SettingsSyncEngine.SyncOutcome?> SyncLightAsync(CancellationToken ct = default)
    {
        var settings = AppSettingsService.Load();
        if (!settings.SyncFeatureEnabled || settings.PendingRestoreSyncChoice) return null;

        var syncRoot = GetSyncRoot();
        Directory.CreateDirectory(syncRoot);
        var deviceId = ResolveDeviceId(syncRoot);
        var cfg = LoadConfig();
        var isPaired = ClipboardSyncService.IsPaired;
        var odReady = OneDriveService.Current != null;
        var primaryMethod = SyncPolicy.ResolvePrimaryMethod(settings, cfg, isPaired, odReady);
        var backupMethod = SyncPolicy.ResolveBackupMethod(settings, cfg, isPaired, odReady);
        var hasPrimary = SyncPolicy.IsMethodConfigured(primaryMethod, settings, cfg, isPaired, odReady);
        var hasBackup = backupMethod != SyncPolicy.BackupNone &&
                        SyncPolicy.IsMethodConfigured(backupMethod, settings, cfg, isPaired, odReady);

        async Task<SettingsSyncEngine.SyncOutcome> RunMethod(string method, CancellationToken token)
        {
            switch (method)
            {
                case SyncPolicy.MethodCloudflare:
                case SyncPolicy.MethodSelfHosted:
                {
                    using var cloud = CloudStore.TryCreate()
                        ?? throw new InvalidOperationException("云中转尚未配置");
                    return await SettingsSyncEngine.SyncAllAsync(Paths.RimeUserDir, CloudSettingsStateFile(cloud), cloud, deviceId, token, LightFiles);
                }
                case SyncPolicy.MethodWebDav:
                {
                    ValidateConfig(cfg);
                    using var http = CreateClient(cfg);
                    var remoteRoot = await EnsureMkcolPathAsync(http, cfg, token);
                    return await SettingsSyncEngine.SyncAllAsync(
                        Paths.RimeUserDir, Paths.SettingsSyncStateFile, new WebDavSettingsRemoteStore(http, remoteRoot), deviceId, token, LightFiles);
                }
                case SyncPolicy.MethodOneDrive:
                {
                    var od = OneDriveService.Current ?? throw new InvalidOperationException("OneDrive 未登录");
                    var store = new OneDriveRemoteStore(od);
                    await store.EnsureDirAsync("", token);
                    return await SettingsSyncEngine.SyncAllAsync(Paths.RimeUserDir, OneDriveSettingsStateFile, store, deviceId, token, LightFiles);
                }
                default:
                    throw new InvalidOperationException("不支持轻同步的同步方式");
            }
        }

        return await ExecuteLightWithFallbackAsync(
            hasPrimary: hasPrimary,
            hasBackup: hasBackup,
            runPrimary: token => RunMethod(primaryMethod, token),
            runBackup: token => RunMethod(backupMethod, token),
            ct: ct);
    }

    /// <summary>
    /// 仅同步手动导入词库调度核心（供 SyncImportedDictsOnlyAsync 与单元测试共用）：
    /// 主同步失败且备用已配好时自动回落；用户取消绝不回落；不修改主同步时间戳。
    /// </summary>
    internal static async Task<ImportedDictSyncService.SyncResult> ExecuteImportedDictsWithFallbackAsync(
        bool hasPrimary,
        bool hasBackup,
        Func<CancellationToken, Task<ImportedDictSyncService.SyncResult>> runPrimary,
        Func<CancellationToken, Task<ImportedDictSyncService.SyncResult>> runBackup,
        Action<string> recordLastSync,
        IProgress<string>? progress = null,
        CancellationToken ct = default,
        string primaryVia = "Cloudflare",
        string backupVia = "WebDAV",
        string backupFallbackVia = "备用 WebDAV")
    {
        if (!hasPrimary)
        {
            var res = await runBackup(ct);
            recordLastSync(backupVia);
            return res with { Via = backupVia };
        }

        try
        {
            var res = await runPrimary(ct);
            recordLastSync(primaryVia);
            return res with { Via = primaryVia };
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception)
        {
            if (!hasBackup) throw;
            progress?.Report($"{primaryVia} 连接失败，自动改走{backupFallbackVia}同步导入词库…");
            var fallback = await runBackup(ct);
            recordLastSync(backupFallbackVia);
            return fallback with { Via = backupFallbackVia };
        }
    }

    /// <summary>
    /// 只同步手动导入词库：不导出/合并 Rime 用户词频，不触碰个人设置与短语，不影响主同步计划时间戳。
    /// 要求同步总开关与手动导入词库独立同步开关均已开启。
    /// </summary>
    public static async Task<ImportedDictSyncService.SyncResult> SyncImportedDictsOnlyAsync(
        WebDavConfig? cfg = null,
        IProgress<string>? progress = null,
        CancellationToken ct = default,
        SettingsSyncEngine.ConflictStrategy strategy = SettingsSyncEngine.ConflictStrategy.Default)
    {
        var settings = AppSettingsService.Load();
        if (!settings.SyncFeatureEnabled)
            throw new InvalidOperationException("同步总开关已关闭。");
        if (!ImportedDictSyncService.IsEnabled())
            throw new InvalidOperationException("手动导入词库云同步未开启，请先打开独立同步开关。");

        cfg ??= LoadConfig();
        var isPaired = ClipboardSyncService.IsPaired;
        var odReady = OneDriveService.Current != null;
        var primaryMethod = SyncPolicy.ResolvePrimaryMethod(settings, cfg, isPaired, odReady);
        var backupMethod = SyncPolicy.ResolveBackupMethod(settings, cfg, isPaired, odReady);
        var hasPrimary = SyncPolicy.IsMethodConfigured(primaryMethod, settings, cfg, isPaired, odReady);
        var hasBackup = backupMethod != SyncPolicy.BackupNone &&
                        SyncPolicy.IsMethodConfigured(backupMethod, settings, cfg, isPaired, odReady);

        if (!hasPrimary && !hasBackup)
        {
            throw new InvalidOperationException(primaryMethod == SyncPolicy.MethodLan
                ? "当前主同步方式为「仅局域网」，不进行云端词库同步。如需云端同步，请更换同步方式或配置备用同步。"
                : $"当前主同步（{SyncPolicy.MethodDisplayName(primaryMethod)}）尚未配好，请先完成配置。");
        }

        var syncRoot = GetSyncRoot();
        Directory.CreateDirectory(syncRoot);
        var deviceId = ResolveDeviceId(syncRoot);
        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

        var primaryLabel = primaryMethod switch
        {
            SyncPolicy.MethodCloudflare => "Cloudflare",
            SyncPolicy.MethodSelfHosted => "自建中继服务器",
            SyncPolicy.MethodWebDav => "WebDAV",
            SyncPolicy.MethodOneDrive => "OneDrive",
            _ => "WebDAV"
        };
        var backupLabel = backupMethod == SyncPolicy.BackupOneDrive ? "OneDrive" : "WebDAV";
        var backupFallbackLabel = backupMethod == SyncPolicy.BackupOneDrive ? "备用 OneDrive" : "备用 WebDAV";

        async Task<ImportedDictSyncService.SyncResult> RunMethod(string method, CancellationToken token)
        {
            switch (method)
            {
                case SyncPolicy.MethodCloudflare:
                case SyncPolicy.MethodSelfHosted:
                {
                    using var cloud = CloudStore.TryCreate()
                        ?? throw new InvalidOperationException("请先配置中继地址并完成配对。");
                    progress?.Report($"正在经{(method == SyncPolicy.MethodSelfHosted ? "自建中继服务器" : "Cloudflare")}同步手动导入词库...");
                    return await ImportedDictSyncService.SyncAsync(
                        UserDictService.Dir,
                        CloudImportedDictStateFile(cloud),
                        Paths.ImportedDictBackupDir,
                        cloud,
                        deviceId,
                        token,
                        nowMs,
                        strategy: strategy);
                }
                case SyncPolicy.MethodWebDav:
                {
                    ValidateConfig(cfg);
                    using var http = CreateClient(cfg);
                    var remoteRoot = await EnsureMkcolPathAsync(http, cfg, token);
                    progress?.Report("正在经 WebDAV 同步手动导入词库...");
                    return await ImportedDictSyncService.SyncAsync(
                        UserDictService.Dir,
                        Paths.ImportedDictSyncStateFile,
                        Paths.ImportedDictBackupDir,
                        new WebDavSettingsRemoteStore(http, remoteRoot),
                        deviceId,
                        token,
                        nowMs,
                        strategy: strategy);
                }
                case SyncPolicy.MethodOneDrive:
                {
                    var od = OneDriveService.Current
                        ?? throw new InvalidOperationException("请先登录 OneDrive 账号。");
                    var store = new OneDriveRemoteStore(od);
                    await store.EnsureDirAsync("", token);
                    progress?.Report("正在经 OneDrive 同步手动导入词库...");
                    return await ImportedDictSyncService.SyncAsync(
                        UserDictService.Dir,
                        OneDriveImportedDictStateFile,
                        Paths.ImportedDictBackupDir,
                        store,
                        deviceId,
                        token,
                        nowMs,
                        strategy: strategy);
                }
                default:
                    throw new InvalidOperationException("当前同步方式不支持云端导入词库同步。");
            }
        }

        var result = await ExecuteImportedDictsWithFallbackAsync(
            hasPrimary: hasPrimary,
            hasBackup: hasBackup,
            runPrimary: token => RunMethod(primaryMethod, token),
            runBackup: token => RunMethod(backupMethod, token),
            recordLastSync: via => ImportedDictSyncService.RecordLastSync(via, nowMs),
            progress: progress,
            ct: ct,
            primaryVia: primaryLabel,
            backupVia: backupLabel,
            backupFallbackVia: backupFallbackLabel);

        if (result.NeedsEngineReload)
        {
            progress?.Report("正在重建手动导入词库并重新部署...");
            await Task.Run(UserDictService.Rebuild, ct);
            RimeConfigService.EnsurePostSyncSupportFiles();
            var deployCode = await RimeProcessService.DeployAsync();
            if (deployCode != 0)
                throw new InvalidOperationException($"导入词库已拉取，但部署返回码 {deployCode}，请点击左侧「重新部署」重试。");
        }

        return result;
    }

    public static async Task<ProfileTransferResult> BackupProfileAsync(
        WebDavConfig cfg,
        IProgress<string>? progress = null,
        CancellationToken ct = default)
    {
        ValidateConfig(cfg);
        using var http = CreateClient(cfg);

        var remoteRoot = await EnsureMkcolPathAsync(http, cfg, ct);
        var remoteProfile = $"{remoteRoot}/_pc_profile";
        var remoteIcons = $"{remoteProfile}/icons";
        await EnsureMkcolAsync(http, remoteProfile, ct);

        progress?.Report("正在备份电脑端个性化方案、模糊音与皮肤配置...");
        int count = 0;
        var backedFiles = new List<string>();

        foreach (var file in PersonalRootFiles)
        {
            var local = Path.Combine(Paths.RimeUserDir, file);
            if (!File.Exists(local) || new FileInfo(local).Length == 0) continue;
            await PutFileAsync(http, $"{remoteProfile}/{Uri.EscapeDataString(file)}", local, ct);
            backedFiles.Add(file);
            count++;
        }

        if (File.Exists(Paths.SettingsFile) && new FileInfo(Paths.SettingsFile).Length > 0)
        {
            await PutFileAsync(http, $"{remoteProfile}/ifboard_settings.json", Paths.SettingsFile, ct);
            backedFiles.Add("ifboard_settings.json");
            count++;
        }

        var iconsDir = Path.Combine(Paths.RimeUserDir, "icons");
        if (Directory.Exists(iconsDir))
        {
            var icoFiles = Directory.GetFiles(iconsDir, "*.ico").Where(p => new FileInfo(p).Length > 0).ToArray();
            if (icoFiles.Length > 0)
            {
                await EnsureMkcolAsync(http, remoteIcons, ct);
                foreach (var ico in icoFiles)
                {
                    var name = Path.GetFileName(ico);
                    await PutFileAsync(http, $"{remoteIcons}/{Uri.EscapeDataString(name)}", ico, ct);
                    backedFiles.Add($"icons/{name}");
                    count++;
                }
            }
        }

        var manifest = JsonSerializer.Serialize(new
        {
            updated_at = DateTimeOffset.Now.ToString("O"),
            installation_id = ResolveDeviceId(GetSyncRoot()),
            machine = Environment.MachineName,
            files = backedFiles
        }, JsonOptions);
        await PutBytesAsync(
            http,
            $"{remoteProfile}/ifboard_profile.json",
            Encoding.UTF8.GetBytes(manifest),
            "application/json",
            ct
        );
        count++;

        progress?.Report("正在同步词频与用户短语到云端...");
        var syncRes = await SyncUserDbWebDavAsync(cfg, null, ct);

        return new ProfileTransferResult(
            count,
            $"已上传 {count} 个电脑配置文件与 {syncRes.Uploaded} 份词库"
        );
    }

    public static async Task<ProfileTransferResult> RestoreProfileAsync(
        WebDavConfig cfg,
        IProgress<string>? progress = null,
        CancellationToken ct = default)
    {
        ValidateConfig(cfg);
        using var http = CreateClient(cfg);

        var remoteRoot = BuildBaseDirUrl(cfg);
        var remoteProfile = $"{remoteRoot}/_pc_profile";

        progress?.Report("1/4 正在读取云端个人配置快照...");
        IReadOnlyList<DavEntry> profileEntries = [];
        var hasProfile = true;
        try
        {
            profileEntries = await PropFindAsync(http, remoteProfile, ct);
        }
        catch (HttpRequestException ex) when (ex.StatusCode == HttpStatusCode.NotFound)
        {
            hasProfile = false;
        }

        int restoredCount = 0;
        int skippedEmptyCount = 0;
        if (hasProfile)
        {
            // 先保留还原前备份，避免用户误操作后悔
            var safetyBackupDir = Path.Combine(Paths.RimeUserDir, "_backup_before_restore");
            Directory.CreateDirectory(safetyBackupDir);
            foreach (var file in PersonalRootFiles)
            {
                var existing = Path.Combine(Paths.RimeUserDir, file);
                if (File.Exists(existing))
                    File.Copy(existing, Path.Combine(safetyBackupDir, file), overwrite: true);
            }

            var allowedSet = new HashSet<string>(PersonalRootFiles, StringComparer.OrdinalIgnoreCase);

            foreach (var entry in profileEntries)
            {
                if (entry.IsDirectory) continue;
                if (allowedSet.Contains(entry.Name))
                {
                    var target = Path.Combine(Paths.RimeUserDir, entry.Name);
                    if (await DownloadNonEmptyFileAsync(http, $"{remoteProfile}/{Uri.EscapeDataString(entry.Name)}", target, ct))
                        restoredCount++;
                    else
                        skippedEmptyCount++;
                }
                else if (string.Equals(entry.Name, "ifboard_settings.json", StringComparison.OrdinalIgnoreCase))
                {
                    Directory.CreateDirectory(Paths.IfboardDataDir);
                    if (await DownloadNonEmptyFileAsync(http, $"{remoteProfile}/{Uri.EscapeDataString(entry.Name)}", Paths.SettingsFile, ct))
                        restoredCount++;
                    else
                        skippedEmptyCount++;
                }
            }

            if (profileEntries.Any(e => e.IsDirectory && string.Equals(e.Name, "icons", StringComparison.OrdinalIgnoreCase)))
            {
                var remoteIcons = $"{remoteProfile}/icons";
                var iconEntries = await PropFindAsync(http, remoteIcons, ct);
                var localIcons = Path.Combine(Paths.RimeUserDir, "icons");
                Directory.CreateDirectory(localIcons);
                foreach (var ic in iconEntries)
                {
                    if (ic.IsDirectory || !ic.Name.EndsWith(".ico", StringComparison.OrdinalIgnoreCase)) continue;
                    if (await DownloadNonEmptyFileAsync(http, $"{remoteIcons}/{Uri.EscapeDataString(ic.Name)}", Path.Combine(localIcons, ic.Name), ct))
                        restoredCount++;
                    else
                        skippedEmptyCount++;
                }
            }
        }

        // 确保 Tab 翻页、内置扩展皮肤（含动态系统皮肤）与输入法配置规范完整写入
        progress?.Report("2/4 正在整合个人设定与系统皮肤方案...");
        var currentSettings = AppSettingsService.Load();
        WeaselSkinService.WriteWeaselCustomYaml(currentSettings);
        var currentPrefs = RimeConfigService.LoadPreferences();
        RimeConfigService.PatchDefaultYamlTabBinding(currentPrefs.TabPageFlip);
        RimeConfigService.EnsureCustomPhrasePlaceholders();

        // 从云端拉取所有设备词库（即使新装机器与旧机器同名也能无损吸收云端历史）
        progress?.Report("3/4 正在下载并合并全部云端设备词库...");
        var syncRoot = GetSyncRoot();
        Directory.CreateDirectory(syncRoot);
        var localId = ResolveDeviceId(syncRoot);
        var topEntries = await PropFindAsync(http, remoteRoot, ct);
        int dbCount = 0;
        var tempImportDirs = new List<string>();

        foreach (var dir in topEntries)
        {
            if (!dir.IsDirectory || dir.Name.StartsWith("_", StringComparison.Ordinal))
                continue;

            var remoteDeviceUrl = $"{remoteRoot}/{Uri.EscapeDataString(dir.Name)}";
            var dbFiles = await PropFindAsync(http, remoteDeviceUrl, ct);
            var isTempSelfImport = string.Equals(dir.Name, localId, StringComparison.Ordinal);
            var localTargetFolder = isTempSelfImport
                ? $"_cloud_import_{dir.Name}"
                : dir.Name;

            var targetDir = Path.Combine(syncRoot, localTargetFolder);
            Directory.CreateDirectory(targetDir);
            if (isTempSelfImport)
                tempImportDirs.Add(targetDir);

            foreach (var f in dbFiles)
            {
                if (f.IsDirectory || !f.Name.EndsWith(".userdb.txt", StringComparison.OrdinalIgnoreCase))
                    continue;
                if (await DownloadNonEmptyFileAsync(http, $"{remoteDeviceUrl}/{Uri.EscapeDataString(f.Name)}", Path.Combine(targetDir, f.Name), ct))
                    dbCount++;
                else
                    skippedEmptyCount++;
            }
        }

        progress?.Report("4/4 正在合并词频并重新部署...");
        try
        {
            await RimeProcessService.SyncAsync();
            await RimeProcessService.DeployOrThrowAsync();
        }
        finally
        {
            foreach (var tmpDir in tempImportDirs)
            {
                try { if (Directory.Exists(tmpDir)) Directory.Delete(tmpDir, recursive: true); } catch { }
            }
        }

        cfg.LastSyncUnixMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        SaveConfig(cfg);

        var summary = hasProfile
            ? $"已还原 {restoredCount} 份配置并合并 {dbCount} 份云端词库"
            : $"云端暂无电脑个人快照，已拉取并合并 {dbCount} 份手机/设备词库";
        if (skippedEmptyCount > 0)
            summary += $"（已跳过 {skippedEmptyCount} 份 0 字节异常文件）";
        return new ProfileTransferResult(restoredCount + dbCount, summary);
    }

    public static async Task<(bool Success, string Message, string? DownloadPage)> CheckAppReleaseAsync(CancellationToken ct = default)
    {
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(12) };
        http.DefaultRequestHeaders.UserAgent.ParseAdd(Paths.UserAgent);
        http.DefaultRequestHeaders.Accept.ParseAdd("application/vnd.github+json");

        HttpResponseMessage resp;
        try
        {
            resp = await http.GetAsync(DefaultAppReleaseApi, ct);
        }
        catch (TaskCanceledException ex) when (!ct.IsCancellationRequested)
        {
            throw new InvalidOperationException("连接 GitHub 查询最新版本超时，请检查网络连接。", ex);
        }
        catch (HttpRequestException ex)
        {
            throw new InvalidOperationException("无法连接 GitHub，请检查网络后重试。", ex);
        }

        using (resp)
        {
            if (resp.StatusCode == HttpStatusCode.NotFound)
                return (true, $"当前版本：v{Paths.AppVersion}（暂未检测到更高公开 Release）", null);

            if (!resp.IsSuccessStatusCode)
            {
                var code = (int)resp.StatusCode;
                if (resp.StatusCode is HttpStatusCode.Forbidden or HttpStatusCode.TooManyRequests)
                    throw new InvalidOperationException("GitHub 请求已达上限，请稍后重试。");
                throw new InvalidOperationException("GitHub 暂时有问题，没查到最新版本，请稍后重试。");
            }

            using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
            JsonElement? matchedRelease = null;
            if (doc.RootElement.ValueKind == JsonValueKind.Array)
            {
                foreach (var rel in doc.RootElement.EnumerateArray())
                {
                    if (IsWindowsRelease(rel))
                    {
                        matchedRelease = rel;
                        break;
                    }
                }
            }
            else if (doc.RootElement.ValueKind == JsonValueKind.Object && IsWindowsRelease(doc.RootElement))
            {
                matchedRelease = doc.RootElement;
            }

            if (matchedRelease is null)
                return (true, $"当前版本：v{Paths.AppVersion}（暂未检测到更高 Windows 公开版）", null);

            var chosen = matchedRelease.Value;
            var tag = chosen.TryGetProperty("tag_name", out var t) ? t.GetString() : null;
            var htmlUrl = chosen.TryGetProperty("html_url", out var h) ? h.GetString() : null;
            if (string.IsNullOrWhiteSpace(tag))
                return (true, $"当前版本：v{Paths.AppVersion}", null);

            var cleanTag = tag.Trim().TrimStart('v', 'V').Split('-', '+')[0];
            var currentVer = Version.Parse(Paths.AppVersion);
            if (Version.TryParse(cleanTag, out var remoteVer) && remoteVer > currentVer)
                return (true, $"发现 Windows 新版本：{tag}（当前本地 v{Paths.AppVersion}）", htmlUrl);

            return (true, $"当前已是 Windows 最新版本：{tag}（本地 v{Paths.AppVersion}）", null);
        }
    }

    private static bool IsWindowsRelease(JsonElement release)
    {
        if (release.TryGetProperty("draft", out var d) && d.ValueKind == JsonValueKind.True)
            return false;
        if (release.TryGetProperty("prerelease", out var p) && p.ValueKind == JsonValueKind.True)
            return false;
        if (!release.TryGetProperty("assets", out var assets) || assets.ValueKind != JsonValueKind.Array)
            return false;

        foreach (var asset in assets.EnumerateArray())
        {
            var name = asset.TryGetProperty("name", out var n) ? n.GetString() : null;
            if (!string.IsNullOrEmpty(name) && name.EndsWith(".exe", StringComparison.OrdinalIgnoreCase))
                return true;
        }
        return false;
    }

    private static async Task<int> TryReadRemoteTouchModelSamplesAsync(HttpClient http, string remoteRoot, CancellationToken ct)
    {
        try
        {
            using var resp = await http.GetAsync($"{remoteRoot}/_touch_model/touch_model.json", ct);
            if (!resp.IsSuccessStatusCode) return 0;
            var json = await resp.Content.ReadAsStringAsync(ct);
            using var doc = JsonDocument.Parse(json);
            if (doc.RootElement.TryGetProperty("samples", out var s) && s.TryGetInt32(out var count))
                return Math.Max(0, count);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch
        {
            // 云端无 _touch_model 目录或暂不可读时静默忽略
        }
        return 0;
    }

    #endregion

    #region Helpers

    // ===== 剪贴板同步（WebDAV 兜底）：所有内容均为端到端加密后的密文 =====
    public const string ClipDirName = "_clipboard";

    public static HttpClient CreateClipClient(WebDavConfig cfg)
    {
        var client = CreateClient(cfg);
        client.Timeout = TimeSpan.FromSeconds(20);
        return client;
    }

    private static string ClipDirUrl(WebDavConfig cfg) => $"{BuildBaseDirUrl(cfg)}/{ClipDirName}";

    public static async Task ClipPutAsync(HttpClient http, WebDavConfig cfg, string name, byte[] data, CancellationToken ct = default)
    {
        var dir = ClipDirUrl(cfg);
        try
        {
            await PutBytesAsync(http, $"{dir}/{Uri.EscapeDataString(name)}", data, "application/octet-stream", ct);
        }
        catch (Exception) when (!ct.IsCancellationRequested)
        {
            // 目录不存在时创建后重试一次
            await EnsureMkcolPathAsync(http, cfg, ct);
            await EnsureMkcolAsync(http, dir, ct);
            await PutBytesAsync(http, $"{dir}/{Uri.EscapeDataString(name)}", data, "application/octet-stream", ct);
        }
    }

    /// <summary>
    /// 写入同步文件；遇到网盘残留的锁（HTTP 423，例如上次上传被中断）时改写备用文件名 -2 / -3。
    /// 读取方按前缀把这些文件视为同一组，并以内容里的时间戳取最新的。
    /// </summary>
    public static async Task<string> ClipPutWithLockFallbackAsync(HttpClient http, WebDavConfig cfg, string name, byte[] data, CancellationToken ct = default)
    {
        var stem = name.EndsWith(".dat", StringComparison.Ordinal) ? name[..^4] : name;
        string[] candidates = [name, stem + "-2.dat", stem + "-3.dat"];
        HttpRequestException? last = null;
        foreach (var candidate in candidates)
        {
            try
            {
                await ClipPutAsync(http, cfg, candidate, data, ct);
                return candidate;
            }
            catch (HttpRequestException e) when (e.StatusCode == HttpStatusCode.Locked || e.Message.Contains("423"))
            {
                last = e;
            }
        }
        throw last!;
    }

    public static async Task<IReadOnlyList<(string Name, DateTimeOffset Modified, long Size)>> ClipListAsync(
        HttpClient http, WebDavConfig cfg, CancellationToken ct = default)
    {
        try
        {
            var entries = await PropFindAsync(http, ClipDirUrl(cfg), ct);
            return entries.Where(e => !e.IsDirectory).Select(e => (e.Name, e.LastModified, e.Size)).ToList();
        }
        catch (HttpRequestException e) when (e.StatusCode == HttpStatusCode.NotFound)
        {
            return [];
        }
    }

    public static async Task<byte[]?> ClipGetAsync(HttpClient http, WebDavConfig cfg, string name, CancellationToken ct = default)
    {
        using var resp = await http.GetAsync($"{ClipDirUrl(cfg)}/{Uri.EscapeDataString(name)}", ct);
        if (!resp.IsSuccessStatusCode) return null;
        return await resp.Content.ReadAsByteArrayAsync(ct);
    }

    public static async Task ClipDeleteAsync(HttpClient http, WebDavConfig cfg, string name, CancellationToken ct = default)
    {
        using var req = new HttpRequestMessage(HttpMethod.Delete, $"{ClipDirUrl(cfg)}/{Uri.EscapeDataString(name)}");
        using var _ = await http.SendAsync(req, ct);
    }

    private static SyncPolicy.WebDavUrlValidation ValidateConfig(WebDavConfig cfg)
    {
        var check = SyncPolicy.ValidateWebDavUrl(cfg.Url);
        if (!check.IsValid)
            throw new InvalidOperationException(check.ErrorMessage ?? "WebDAV 服务器地址无效。");
        if (string.IsNullOrWhiteSpace(cfg.User) || string.IsNullOrWhiteSpace(cfg.Password))
            throw new InvalidOperationException("请填写 WebDAV 账号与应用专用密码。");
        return check;
    }

    private static IEnumerable<string> GetDirSegments(WebDavConfig cfg)
    {
        var dir = string.IsNullOrWhiteSpace(cfg.Dir) ? "Ifboard" : cfg.Dir;
        return dir.Split('/', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
    }

    private static string BuildBaseDirUrl(WebDavConfig cfg)
    {
        var url = cfg.Url.Trim().TrimEnd('/');
        var segments = GetDirSegments(cfg).Select(Uri.EscapeDataString).ToArray();
        return segments.Length == 0 ? url : $"{url}/{string.Join("/", segments)}";
    }

    private static async Task<string> EnsureMkcolPathAsync(HttpClient http, WebDavConfig cfg, CancellationToken ct)
    {
        var current = cfg.Url.Trim().TrimEnd('/');
        foreach (var seg in GetDirSegments(cfg))
        {
            current = $"{current}/{Uri.EscapeDataString(seg)}";
            await EnsureMkcolAsync(http, current, ct);
        }
        return current;
    }

    private static HttpClient CreateClient(WebDavConfig cfg)
    {
        var client = new HttpClient { Timeout = TimeSpan.FromSeconds(25) };
        var raw = Convert.ToBase64String(Encoding.UTF8.GetBytes($"{cfg.User.Trim()}:{cfg.Password}"));
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Basic", raw);
        client.DefaultRequestHeaders.UserAgent.ParseAdd(Paths.UserAgent);
        // 关闭 Expect: 100-continue，避免部分 WebDAV 网关（如 Koofr/HAProxy）拦截 PUT 请求
        client.DefaultRequestHeaders.ExpectContinue = false;
        return client;
    }

    internal static string GetSyncRoot() =>
        Paths.ReadInstallationSyncDir() ?? Path.Combine(Paths.RimeUserDir, "sync");

    internal static string ResolveDeviceId(string syncRoot)
    {
        var fromYaml = Paths.ReadInstallationId();
        if (!string.IsNullOrWhiteSpace(fromYaml)) return fromYaml;

        if (Directory.Exists(syncRoot))
        {
            foreach (var sub in Directory.GetDirectories(syncRoot))
            {
                if (Directory.GetFiles(sub, "*.userdb.txt").Length > 0)
                    return Path.GetFileName(sub);
            }
        }
        return $"PC-{Environment.MachineName}";
    }

    private static async Task EnsureMkcolAsync(HttpClient http, string url, CancellationToken ct)
    {
        using var resp = await SendWithRetryAsync(
            http,
            () => new HttpRequestMessage(new HttpMethod("MKCOL"), url + "/"),
            HttpCompletionOption.ResponseContentRead,
            "创建远程目录",
            ct);
        var code = (int)resp.StatusCode;
        if (code is >= 200 and < 400 or 405) return;

        // 兼容某些不接受尾部斜杠的 WebDAV 服务端，回退一次无斜杠请求
        using var resp2 = await SendWithRetryAsync(
            http,
            () => new HttpRequestMessage(new HttpMethod("MKCOL"), url),
            HttpCompletionOption.ResponseContentRead,
            "创建远程目录",
            ct);
        var code2 = (int)resp2.StatusCode;
        if (code2 is >= 200 and < 400 or 405) return;

        ThrowFriendlyDavError(resp2, "创建远程目录", url);
    }

    private static async Task PutFileAsync(HttpClient http, string url, string localPath, CancellationToken ct)
    {
        using var resp = await SendWithRetryAsync(
            http,
            () =>
            {
                var fs = new FileStream(localPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
                var content = new StreamContent(fs);
                content.Headers.ContentType = new MediaTypeHeaderValue("application/octet-stream");
                content.Headers.ContentLength = fs.Length;
                return new HttpRequestMessage(HttpMethod.Put, url) { Content = content };
            },
            HttpCompletionOption.ResponseContentRead,
            "上传文件",
            ct);
        EnsureSuccessOrThrowDav(resp, "上传文件", url);
    }

    private static async Task PutBytesAsync(HttpClient http, string url, byte[] data, string mime, CancellationToken ct)
    {
        using var resp = await SendWithRetryAsync(
            http,
            () =>
            {
                var content = new ByteArrayContent(data);
                content.Headers.ContentType = new MediaTypeHeaderValue(mime);
                content.Headers.ContentLength = data.Length;
                return new HttpRequestMessage(HttpMethod.Put, url) { Content = content };
            },
            HttpCompletionOption.ResponseContentRead,
            "上传配置",
            ct);
        EnsureSuccessOrThrowDav(resp, "上传配置", url);
    }

    private static async Task<bool> DownloadNonEmptyFileAsync(HttpClient http, string url, string localPath, CancellationToken ct)
    {
        var dir = Path.GetDirectoryName(localPath);
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
        var tmpPath = localPath + ".tmp";

        const int maxAttempts = 2;
        for (int attempt = 1; ; attempt++)
        {
            ct.ThrowIfCancellationRequested();
            try
            {
                using var resp = await SendWithRetryAsync(
                    http,
                    () => new HttpRequestMessage(HttpMethod.Get, url),
                    HttpCompletionOption.ResponseHeadersRead,
                    "下载文件",
                    ct);
                EnsureSuccessOrThrowDav(resp, "下载文件", url);

                await using (var src = await resp.Content.ReadAsStreamAsync(ct))
                await using (var dst = new FileStream(tmpPath, FileMode.Create, FileAccess.Write, FileShare.None))
                {
                    await src.CopyToAsync(dst, ct);
                }

                if (new FileInfo(tmpPath).Length == 0)
                {
                    try { File.Delete(tmpPath); } catch { }
                    return false;
                }

                File.Move(tmpPath, localPath, overwrite: true);
                return true;
            }
            catch (Exception ex) when (attempt < maxAttempts && !ct.IsCancellationRequested && IsTransientNetworkException(ex))
            {
                try { if (File.Exists(tmpPath)) File.Delete(tmpPath); } catch { }
                await Task.Delay(500 * attempt, ct);
            }
            catch
            {
                try { if (File.Exists(tmpPath)) File.Delete(tmpPath); } catch { }
                throw;
            }
        }
    }

    private static async Task<List<DavEntry>> PropFindAsync(HttpClient http, string folderUrl, CancellationToken ct)
    {
        const string bodyXml =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<D:propfind xmlns:D=\"DAV:\"><D:prop>" +
            "<D:resourcetype/><D:getcontentlength/><D:getlastmodified/>" +
            "</D:prop></D:propfind>";

        var targetUrl = folderUrl.EndsWith('/') ? folderUrl : folderUrl + "/";
        using var resp = await SendWithRetryAsync(
            http,
            () =>
            {
                var req = new HttpRequestMessage(new HttpMethod("PROPFIND"), targetUrl)
                {
                    Content = new StringContent(bodyXml, Encoding.UTF8, "application/xml")
                };
                req.Headers.Add("Depth", "1");
                return req;
            },
            HttpCompletionOption.ResponseContentRead,
            "读取远程目录",
            ct);
        if (resp.StatusCode == HttpStatusCode.NotFound)
            throw new HttpRequestException("远程目录不存在 (404)", null, HttpStatusCode.NotFound);
        EnsureSuccessOrThrowDav(resp, "读取远程目录", targetUrl);

        var xmlText = await resp.Content.ReadAsStringAsync(ct);
        var doc = XDocument.Parse(xmlText);
        var baseUriPath = Uri.TryCreate(targetUrl, UriKind.Absolute, out var bu)
            ? Uri.UnescapeDataString(bu.AbsolutePath).TrimEnd('/')
            : "";

        var list = new List<DavEntry>();
        foreach (var node in doc.Descendants().Where(x => x.Name.LocalName == "response"))
        {
            var href = node.Elements().FirstOrDefault(x => x.Name.LocalName == "href")?.Value?.Trim();
            if (string.IsNullOrEmpty(href)) continue;

            var decodedPath = Uri.TryCreate(href, UriKind.Absolute, out var absUri)
                ? Uri.UnescapeDataString(absUri.AbsolutePath)
                : Uri.UnescapeDataString(href);

            var cleanPath = decodedPath.TrimEnd('/');
            if (string.Equals(cleanPath, baseUriPath, StringComparison.OrdinalIgnoreCase))
                continue;

            var name = cleanPath.Contains('/') ? cleanPath[(cleanPath.LastIndexOf('/') + 1)..] : cleanPath;
            if (string.IsNullOrEmpty(name)) continue;

            var isDir = decodedPath.EndsWith('/') ||
                        node.Descendants().Any(x => x.Name.LocalName == "collection");

            long size = 0;
            var lenStr = node.Descendants().FirstOrDefault(x => x.Name.LocalName == "getcontentlength")?.Value;
            if (long.TryParse(lenStr, out var parsedLen)) size = parsedLen;

            var mod = DateTimeOffset.MinValue;
            var modStr = node.Descendants().FirstOrDefault(x => x.Name.LocalName == "getlastmodified")?.Value;
            if (DateTimeOffset.TryParse(modStr, System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.AssumeUniversal, out var parsedMod)) mod = parsedMod;

            list.Add(new DavEntry(name, isDir, size, mod));
        }

        return list;
    }

    private static async Task<HttpResponseMessage> SendWithRetryAsync(
        HttpClient http,
        Func<HttpRequestMessage> requestFactory,
        HttpCompletionOption completionOption,
        string actionDesc,
        CancellationToken ct)
    {
        const int maxAttempts = 2;
        for (int attempt = 1; ; attempt++)
        {
            ct.ThrowIfCancellationRequested();
            try
            {
                using var req = requestFactory();
                var resp = await http.SendAsync(req, completionOption, ct);
                if (attempt < maxAttempts && IsTransientStatusCode(resp.StatusCode))
                {
                    resp.Dispose();
                    await Task.Delay(500 * attempt, ct);
                    continue;
                }
                return resp;
            }
            catch (TaskCanceledException ex) when (!ct.IsCancellationRequested)
            {
                if (attempt < maxAttempts)
                {
                    await Task.Delay(500 * attempt, ct);
                    continue;
                }
                throw new HttpRequestException(
                    $"{actionDesc}超时：远端服务器响应时间过长（已自动重试 {maxAttempts} 次），请检查网络或稍后重试。",
                    ex,
                    HttpStatusCode.RequestTimeout);
            }
            catch (Exception ex) when (attempt < maxAttempts && !ct.IsCancellationRequested && IsTransientNetworkException(ex))
            {
                await Task.Delay(500 * attempt, ct);
            }
        }
    }

    private static bool IsTransientStatusCode(HttpStatusCode code) => code is
        HttpStatusCode.RequestTimeout or
        HttpStatusCode.TooManyRequests or
        HttpStatusCode.InternalServerError or
        HttpStatusCode.BadGateway or
        HttpStatusCode.ServiceUnavailable or
        HttpStatusCode.GatewayTimeout;

    private static bool IsTransientNetworkException(Exception ex)
    {
        if (ex is TaskCanceledException or IOException or System.Net.Sockets.SocketException)
            return true;
        if (ex is HttpRequestException hre &&
            (hre.StatusCode is null || IsTransientStatusCode(hre.StatusCode.Value)))
            return true;
        return ex.InnerException is not null && IsTransientNetworkException(ex.InnerException);
    }

    private static void EnsureSuccessOrThrowDav(HttpResponseMessage resp, string actionDesc, string url)
    {
        if (resp.IsSuccessStatusCode) return;
        ThrowFriendlyDavError(resp, actionDesc, url);
    }

    [System.Diagnostics.CodeAnalysis.DoesNotReturn]
    private static void ThrowFriendlyDavError(HttpResponseMessage resp, string actionDesc, string url)
    {
        var code = (int)resp.StatusCode;
        var message = resp.StatusCode switch
        {
            HttpStatusCode.Unauthorized =>
                "WebDAV 认证失败 (401)：请检查账号或应用专用密码是否正确。",
            HttpStatusCode.Forbidden =>
                $"WebDAV 访问被拒绝 (403)：当前账号没有权限执行{actionDesc}。",
            HttpStatusCode.NotFound =>
                $"远程目录或文件不存在 (404)：{url}",
            HttpStatusCode.MethodNotAllowed =>
                $"WebDAV 服务端拒绝{actionDesc} (405 Method Not Allowed)：远端当前可能处于只读维护状态或不支持该操作，请稍后重试。",
            HttpStatusCode.RequestTimeout or HttpStatusCode.GatewayTimeout =>
                $"WebDAV 网关响应超时 ({code})：{actionDesc}未完成，请稍后重试。",
            HttpStatusCode.TooManyRequests =>
                "WebDAV 请求过于频繁 (429)：服务端临时限流，请稍后再试。",
            HttpStatusCode.InternalServerError or HttpStatusCode.BadGateway or HttpStatusCode.ServiceUnavailable =>
                $"WebDAV 服务端暂时不可用 ({code})：远端服务器正在维护或过载（已自动重试），请稍后再试。",
            _ =>
                $"{actionDesc}失败 (HTTP {code} {resp.ReasonPhrase})：{url}"
        };

        throw new HttpRequestException(message, null, resp.StatusCode);
    }

    private sealed class WebDavSettingsRemoteStore(HttpClient http, string remoteRoot) : SettingsSyncEngine.IRemoteStore
    {
        private string BuildUrl(string relPath)
        {
            var segs = relPath.Split('/', StringSplitOptions.RemoveEmptyEntries)
                .Select(Uri.EscapeDataString);
            return $"{remoteRoot}/{string.Join("/", segs)}";
        }

        public async Task EnsureDirAsync(string relPath, CancellationToken ct)
        {
            var current = remoteRoot;
            foreach (var seg in relPath.Split('/', StringSplitOptions.RemoveEmptyEntries))
            {
                current = $"{current}/{Uri.EscapeDataString(seg)}";
                await EnsureMkcolAsync(http, current, ct);
            }
        }

        public async Task<SettingsSyncEngine.RemoteBlob?> GetWithMetaAsync(string relPath, CancellationToken ct)
        {
            var url = BuildUrl(relPath);
            using var resp = await SendWithRetryAsync(
                http,
                () => new HttpRequestMessage(HttpMethod.Get, url),
                HttpCompletionOption.ResponseContentRead,
                "下载设置文件",
                ct);
            if (resp.StatusCode == HttpStatusCode.NotFound)
                return null;
            EnsureSuccessOrThrowDav(resp, "下载设置文件", url);
            var bytes = await resp.Content.ReadAsByteArrayAsync(ct);
            var lmMs = resp.Content.Headers.LastModified?.ToUnixTimeMilliseconds() ?? 0L;
            return new SettingsSyncEngine.RemoteBlob(bytes, lmMs);
        }

        public async Task PutAsync(string relPath, byte[] bytes, string contentType, CancellationToken ct) =>
            await PutBytesAsync(http, BuildUrl(relPath), bytes, contentType, ct);

        public async Task<IReadOnlyList<string>> ListNamesAsync(string relPath, CancellationToken ct)
        {
            try
            {
                var entries = await PropFindAsync(http, BuildUrl(relPath), ct);
                return entries.Where(e => !e.IsDirectory).Select(e => e.Name).ToList();
            }
            catch (HttpRequestException ex) when (ex.StatusCode == HttpStatusCode.NotFound)
            {
                return [];
            }
        }

        public async Task<IReadOnlyList<string>> ListDirsAsync(string relPath, CancellationToken ct)
        {
            try
            {
                var url = relPath.Trim('/').Length == 0 ? remoteRoot : BuildUrl(relPath);
                var entries = await PropFindAsync(http, url, ct);
                return entries.Where(e => e.IsDirectory).Select(e => e.Name).ToList();
            }
            catch (HttpRequestException ex) when (ex.StatusCode == HttpStatusCode.NotFound)
            {
                return [];
            }
        }

        public async Task DeleteAsync(string relPath, CancellationToken ct)
        {
            var url = BuildUrl(relPath);
            using var resp = await SendWithRetryAsync(
                http,
                () => new HttpRequestMessage(HttpMethod.Delete, url),
                HttpCompletionOption.ResponseContentRead,
                "删除远端文件",
                ct);
            if (resp.StatusCode == HttpStatusCode.NotFound) return;
            EnsureSuccessOrThrowDav(resp, "删除远端文件", url);
        }
    }

    #endregion
}
