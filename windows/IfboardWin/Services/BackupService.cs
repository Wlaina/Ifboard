using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using IfboardWin.Models;

namespace IfboardWin.Services;

/// <summary>
/// 本地与云端备份恢复服务（遵循三端共同规格 D）：
/// · 备份包绝不含：本机设备号、同步进度记录、配对密钥、WebDAV 密码、OneDrive 令牌、可重新下载的大模型与大词库；
/// · 导入时保留本机自己的设备号、密钥、凭据与同步方式配置；
/// · 导入后清空本机同步进度并置 PendingRestoreSyncChoice = true，首次同步前询问「以云端为准（推荐） / 以备份为准」；
/// · 云端备份存到当前主同步的 _backups/windows-&lt;设备名简称&gt;-&lt;yyyyMMdd-HHmm&gt;.zip，每台设备最多留 3 份，超 20 MB 提示改用本地备份。
/// </summary>
public static class BackupService
{
    public const string CloudBackupDir = "_backups";
    public const int MaxCloudBackupsPerDevice = 3;
    public const long MaxCloudBackupBytes = 20L * 1024 * 1024;
    /// <summary>Cloudflare 中转单个文件最多 16 MB，留一点给加密和包头</summary>
    public const long MaxCloudflareBackupBytes = 15L * 1024 * 1024;
    public const string PlatformTag = "windows";

    private static readonly JsonSerializerOptions JsonOpts = new() { WriteIndented = true };

    public sealed class BackupTooLargeException(long actualBytes, long limitBytes = MaxCloudBackupBytes)
        : InvalidOperationException($"备份包大小约 {actualBytes / 1024d / 1024d:F1} MB，超过云端备份 {limitBytes / 1024 / 1024} MB 上限，请改用「导出到本地文件」。")
    {
        public long ActualBytes { get; } = actualBytes;
    }

    public sealed record BackupSummary(int FileCount, long ZipBytes, string FileName, IReadOnlyList<string> IncludedFiles)
    {
        /// <summary>自己导入的词库太大，没放进这份云端备份</summary>
        public bool DictsLeftOut { get; init; }
    }

    public sealed record RestoreSummary(int RestoredFiles, int MergedUserDbFiles, bool SettingsRestored);

    public sealed record CloudBackupItem(string FileName, string DisplayLabel);

    /// <summary>规范化设备名简称（用于备份文件名：windows-&lt;设备名简称&gt;-&lt;yyyyMMdd-HHmm&gt;.zip）</summary>
    public static string SanitizeDeviceShortName(string? rawName)
    {
        var raw = (rawName ?? Environment.MachineName ?? "PC").Trim();
        var sb = new StringBuilder();
        foreach (var ch in raw)
        {
            if (char.IsLetterOrDigit(ch) || ch == '-' || ch == '_')
                sb.Append(ch);
            else if (ch == ' ')
                sb.Append('-');
            if (sb.Length >= 20) break;
        }
        var clean = sb.ToString().Trim('-', '_');
        return string.IsNullOrEmpty(clean) ? "PC" : clean;
    }

    public static string BuildBackupFileName(string? deviceName = null, DateTime? localTime = null)
    {
        var shortName = SanitizeDeviceShortName(deviceName);
        var ts = (localTime ?? DateTime.Now).ToString("yyyyMMdd-HHmm", CultureInfo.InvariantCulture);
        return $"{PlatformTag}-{shortName}-{ts}.zip";
    }

    public static string DeviceBackupPrefix(string? deviceName = null) =>
        $"{PlatformTag}-{SanitizeDeviceShortName(deviceName)}-";

    /// <summary>生成脱敏后的 AppSettings 副本：剔除设备号、配对密钥和同步进度字段</summary>
    public static AppSettings SanitizeSettingsForBackup(AppSettings source)
    {
        var json = JsonSerializer.Serialize(source);
        var copy = JsonSerializer.Deserialize<AppSettings>(json) ?? new AppSettings();
        copy.ClipSyncDeviceId = null;
        copy.ClipPairProtected = null;
        copy.LastSyncVia = null;
        copy.LastBackupUnixMs = 0;
        copy.LastSyncUnixMs = 0;
        copy.LastSyncAppVersion = null;
        copy.PendingRestoreSyncChoice = false;
        return copy;
    }

    /// <summary>导入备份中的 AppSettings：恢复外观与行为设置，严格保留本机的设备号、密钥、同步方式与凭据</summary>
    public static AppSettings MergeRestoredSettings(AppSettings localCurrent, AppSettings restored)
    {
        var json = JsonSerializer.Serialize(restored);
        var merged = JsonSerializer.Deserialize<AppSettings>(json) ?? new AppSettings();

        // 保留本机自己的身份、配对密钥与同步通道配置
        merged.ClipSyncDeviceId = localCurrent.ClipSyncDeviceId;
        merged.ClipPairProtected = localCurrent.ClipPairProtected;
        merged.SyncMethod = localCurrent.SyncMethod;
        merged.SyncBackup = localCurrent.SyncBackup;
        merged.RelayUrl = localCurrent.RelayUrl;
        merged.OneDriveClientId = localCurrent.OneDriveClientId;
        merged.SyncWizardPrompted = localCurrent.SyncWizardPrompted;

        // 清空同步进度并标记：导入后第一次同步前须询问用户
        merged.LastSyncVia = null;
        merged.LastBackupUnixMs = 0;
        merged.LastSyncUnixMs = 0;
        merged.LastSyncAppVersion = null;
        merged.PendingRestoreSyncChoice = true;
        return merged;
    }

    internal static bool IsForbiddenBackupPath(string relPath)
    {
        var norm = (relPath ?? "").Replace('\\', '/').Trim().TrimStart('/');
        var lower = norm.ToLowerInvariant();
        if (lower.Length == 0 || lower.Contains("..", StringComparison.Ordinal)) return true;

        var fileName = lower.Contains('/') ? lower[(lower.LastIndexOf('/') + 1)..] : lower;
        if (fileName is "installation.yaml" or "webdav.dat" or "onedrive.bin" or "cf-store-migrated"
            or "clip-last-ts.txt" or "relay-devices.txt" or "grammar_meta.json"
            or "settings_sync_state.json" or "settings_sync_state_cf.json" or "settings_sync_state_od.json")
            return true;

        if (fileName.EndsWith(".gram", StringComparison.Ordinal) ||
            fileName.EndsWith(".gram.part", StringComparison.Ordinal) ||
            fileName.EndsWith(".gram.part.tag", StringComparison.Ordinal))
            return true;

        if (lower.StartsWith("wanxiang_dicts/", StringComparison.Ordinal) ||
            lower.Contains("/wanxiang_dicts/", StringComparison.Ordinal) ||
            lower.StartsWith("build/", StringComparison.Ordinal) ||
            lower.Contains(".userdb/", StringComparison.Ordinal))
            return true;

        return false;
    }

    /// <summary>
    /// 打包本机个人配置、自定义短语、补全词条、图标与用户词库快照为 ZIP 字节数组（纯文件操作，便于测试）。
    /// 不包含任何密钥、设备号、同步进度或大模型。
    /// </summary>
    public static (byte[] ZipBytes, BackupSummary Summary) CreateBackupZipBytes(
        string rimeDir,
        string? syncRoot,
        string? deviceId,
        AppSettings settings,
        string? deviceName = null,
        DateTime? localTime = null,
        string? dictsDir = null)
    {
        var included = new List<string>();
        using var ms = new MemoryStream();
        using (var zip = new ZipArchive(ms, ZipArchiveMode.Create, leaveOpen: true))
        {
            void AddBytes(string entryPath, byte[] data)
            {
                if (IsForbiddenBackupPath(entryPath)) return;
                var entry = zip.CreateEntry(entryPath, CompressionLevel.Optimal);
                using var s = entry.Open();
                s.Write(data, 0, data.Length);
                included.Add(entryPath);
            }

            if (Directory.Exists(rimeDir))
            {
                // 个人 Rime 配置文件：*.custom.yaml + 短语与补全表
                var personalCandidates = Directory.GetFiles(rimeDir, "*.custom.yaml", SearchOption.TopDirectoryOnly)
                    .Concat(new[]
                    {
                        "custom_phrase.txt",
                        "custom_phrase_double.txt",
                        LearnLua.CompletionsFile,
                        LearnLua.BlockFile
                    }.Select(n => Path.Combine(rimeDir, n)))
                    .Distinct(StringComparer.OrdinalIgnoreCase);

                foreach (var path in personalCandidates)
                {
                    if (!File.Exists(path)) continue;
                    var fi = new FileInfo(path);
                    if (fi.Length == 0) continue;
                    var name = Path.GetFileName(path);
                    if (IsForbiddenBackupPath(name)) continue;
                    AddBytes($"rime/{name}", File.ReadAllBytes(path));
                }

                // 自定义图标
                var iconsDir = Path.Combine(rimeDir, "icons");
                if (Directory.Exists(iconsDir))
                {
                    foreach (var ico in Directory.GetFiles(iconsDir, "*.ico", SearchOption.TopDirectoryOnly))
                    {
                        if (new FileInfo(ico).Length == 0) continue;
                        AddBytes($"rime/icons/{Path.GetFileName(ico)}", File.ReadAllBytes(ico));
                    }
                }
            }

            // 自己导入的词库
            if (dictsDir != null && Directory.Exists(dictsDir))
                foreach (var f in Directory.GetFiles(dictsDir).Where(f => UserDictService.IsStored(Path.GetFileName(f)) && new FileInfo(f).Length > 0))
                    AddBytes($"dicts/{Path.GetFileName(f)}", File.ReadAllBytes(f));

            // 导出的词频快照（不含 installation.yaml）
            if (!string.IsNullOrWhiteSpace(syncRoot) && !string.IsNullOrWhiteSpace(deviceId))
            {
                var ownSyncDir = Path.Combine(syncRoot, deviceId);
                if (Directory.Exists(ownSyncDir))
                {
                    foreach (var dbFile in Directory.GetFiles(ownSyncDir, "*.userdb.txt", SearchOption.TopDirectoryOnly))
                    {
                        if (new FileInfo(dbFile).Length == 0) continue;
                        AddBytes($"userdb/{Path.GetFileName(dbFile)}", File.ReadAllBytes(dbFile));
                    }
                }
            }

            // 脱敏后的应用设置
            var sanitized = SanitizeSettingsForBackup(settings);
            var settingsJson = JsonSerializer.Serialize(sanitized, JsonOpts);
            AddBytes("app/settings.json", Encoding.UTF8.GetBytes(settingsJson));

            // 清单（不含本机设备号）
            var manifest = JsonSerializer.Serialize(new
            {
                version = 1,
                platform = PlatformTag,
                device_name = SanitizeDeviceShortName(deviceName),
                app_version = Paths.AppVersion,
                created_at = (localTime ?? DateTime.Now).ToString("O"),
                files = included
            }, JsonOpts);
            var mEntry = zip.CreateEntry("manifest.json", CompressionLevel.Optimal);
            using (var s = mEntry.Open())
            {
                var mb = Encoding.UTF8.GetBytes(manifest);
                s.Write(mb, 0, mb.Length);
            }
        }

        var zipBytes = ms.ToArray();
        var fileName = BuildBackupFileName(deviceName, localTime);
        return (zipBytes, new BackupSummary(included.Count, zipBytes.Length, fileName, included));
    }

    /// <summary>
    /// 从 ZIP 字节数组恢复配置：
    /// · 严格跳过任何受保护/敏感文件（installation.yaml、webdav.dat、onedrive.bin、*.gram 等）；
    /// · 合并 AppSettings 时保留本机设备号、配对密钥与同步方式配置；
    /// · 清空本机同步进度并置 PendingRestoreSyncChoice = true；
    /// · 将 userdb/*.userdb.txt 写入临时导入目录并由回调触发合并与清理。
    /// </summary>
    public static async Task<RestoreSummary> ImportBackupZipBytesAsync(
        byte[] zipBytes,
        string rimeDir,
        string dataDir,
        string? syncRoot,
        AppSettings localSettings,
        Action<AppSettings> saveSettings,
        Func<CancellationToken, Task>? runRimeSyncAndDeploy = null,
        CancellationToken ct = default)
    {
        Directory.CreateDirectory(rimeDir);
        Directory.CreateDirectory(dataDir);

        // 先在本地留一份覆盖前安全备份
        var safetyDir = Path.Combine(rimeDir, "_backup_before_restore");
        Directory.CreateDirectory(safetyDir);
        foreach (var f in Directory.GetFiles(rimeDir, "*.custom.yaml", SearchOption.TopDirectoryOnly))
            File.Copy(f, Path.Combine(safetyDir, Path.GetFileName(f)), overwrite: true);

        var restoredFiles = 0;
        var userDbCount = 0;
        var settingsRestored = false;
        string? tempImportDir = null;
        AppSettings? mergedSettings = null;
        var originalSettings = JsonSerializer.Serialize(localSettings);
        // 先把整个包读完再一起替换：包损坏或磁盘写满时，原来的配置一份都不动
        var rimeFiles = new Dictionary<string, byte[]>(StringComparer.OrdinalIgnoreCase);

        try
        {
            using var ms = new MemoryStream(zipBytes);
            using var zip = new ZipArchive(ms, ZipArchiveMode.Read);

            foreach (var entry in zip.Entries)
            {
                ct.ThrowIfCancellationRequested();
                if (string.IsNullOrEmpty(entry.Name)) continue;
                var full = entry.FullName.Replace('\\', '/').TrimStart('/');
                if (IsForbiddenBackupPath(full)) continue;
                if (full.Equals("manifest.json", StringComparison.OrdinalIgnoreCase)) continue;

                using var es = entry.Open();
                using var buf = new MemoryStream();
                await es.CopyToAsync(buf, ct);
                var data = buf.ToArray();
                if (data.Length == 0) continue;

                if (full.StartsWith("rime/", StringComparison.OrdinalIgnoreCase))
                {
                    var rel = full["rime/".Length..];
                    if (IsForbiddenBackupPath(rel)) continue;
                    // 只允许放进 Rime 根下的配置文件和 icons/*.ico
                    if (rel.StartsWith("icons/", StringComparison.OrdinalIgnoreCase))
                    {
                        var iconName = Path.GetFileName(rel);
                        if (!iconName.EndsWith(".ico", StringComparison.OrdinalIgnoreCase)) continue;
                        var dst = Path.Combine(rimeDir, "icons", iconName);
                        rimeFiles[dst] = data;
                    }
                    else if (!rel.Contains('/'))
                    {
                        var ext = Path.GetExtension(rel).ToLowerInvariant();
                        if (ext is not (".yaml" or ".txt")) continue;
                        rimeFiles[Path.Combine(rimeDir, rel)] = data;
                    }
                }
                else if (full.StartsWith("dicts/", StringComparison.OrdinalIgnoreCase))
                {
                    var name = Path.GetFileName(full);
                    if (UserDictService.IsStored(name)) rimeFiles[Path.Combine(dataDir, "dicts", name)] = data;
                }
                else if (full.StartsWith("userdb/", StringComparison.OrdinalIgnoreCase) && !string.IsNullOrWhiteSpace(syncRoot))
                {
                    var name = Path.GetFileName(full);
                    if (!name.EndsWith(".userdb.txt", StringComparison.OrdinalIgnoreCase)) continue;
                    tempImportDir ??= Path.Combine(syncRoot, $"_backup_import_{Guid.NewGuid():N}");
                    Directory.CreateDirectory(tempImportDir);
                    SettingsSyncEngine.WriteAtomically(Path.Combine(tempImportDir, name), data, 0L);
                    userDbCount++;
                }
                else if (full.Equals("app/settings.json", StringComparison.OrdinalIgnoreCase))
                {
                    try
                    {
                        var parsed = JsonSerializer.Deserialize<AppSettings>(Encoding.UTF8.GetString(data));
                        if (parsed != null)
                        {
                            mergedSettings = MergeRestoredSettings(localSettings, parsed);
                            settingsRestored = true;
                        }
                    }
                    catch
                    {
                        // 忽略旧版不兼容字段，不中断恢复
                    }
                }
            }

            if (rimeFiles.Count == 0 && userDbCount == 0 && !settingsRestored)
                throw new InvalidOperationException("这个文件里没有电脑版 Ifboard 的配置或词库，什么都没有改动。手机导出的备份请在手机上恢复。");

            using (var swap = new SafeFileReplacer.FileSwapSession())
            {
                foreach (var (dst, data) in rimeFiles) swap.StageBytes(data, dst);
                swap.Apply();
                try
                {
                    if (mergedSettings != null) saveSettings(mergedSettings);
                }
                catch
                {
                    // 设置没存上：文件随 swap 退回，设置也放回原样
                    try { saveSettings(JsonSerializer.Deserialize<AppSettings>(originalSettings)!); } catch { }
                    throw;
                }
                swap.Commit();
                restoredFiles = rimeFiles.Count;
                // 本机上同一份词库可能是另一种开关状态，留着就成了两份
                foreach (var dst in rimeFiles.Keys.Where(k => UserDictService.IsStored(Path.GetFileName(k)) && Path.GetFileName(Path.GetDirectoryName(k)) == "dicts"))
                    File.Delete(UserDictService.Opposite(dst));
            }

            if (!settingsRestored)
            {
                // 即使备份包里没有 app/settings.json（例如手机端导出的备份），也要标记导入后首次同步询问
                localSettings.LastSyncVia = null;
                localSettings.LastBackupUnixMs = 0;
                localSettings.LastSyncUnixMs = 0;
                localSettings.PendingRestoreSyncChoice = true;
                saveSettings(localSettings);
            }

            // 清空本机全部同步进度记录
            WebDavService.ClearSyncProgress(dataDir);

            if (runRimeSyncAndDeploy != null)
                await runRimeSyncAndDeploy(ct);
        }
        finally
        {
            if (tempImportDir != null)
            {
                try { if (Directory.Exists(tempImportDir)) Directory.Delete(tempImportDir, recursive: true); } catch { }
            }
        }

        return new RestoreSummary(restoredFiles, userDbCount, settingsRestored);
    }

    // ---------------------------------------------------------------- 本地导出 / 导入（完整流程）

    public static async Task<BackupSummary> ExportLocalFileAsync(string targetZipPath, IProgress<string>? progress = null, CancellationToken ct = default)
    {
        progress?.Report("正在导出本机词库快照…");
        var syncRoot = WebDavService.GetSyncRoot();
        Directory.CreateDirectory(syncRoot);
        try { await RimeProcessService.SyncAsync(); } catch { }
        var deviceId = WebDavService.ResolveDeviceId(syncRoot);

        progress?.Report("正在打包配置与词库（已自动排除密钥与设备号）…");
        var (zipBytes, summary) = CreateBackupZipBytes(Paths.RimeUserDir, syncRoot, deviceId, AppSettingsService.Load(), dictsDir: UserDictService.Dir);
        await File.WriteAllBytesAsync(targetZipPath, zipBytes, ct);
        return summary;
    }

    public static async Task<RestoreSummary> ImportLocalFileAsync(string sourceZipPath, IProgress<string>? progress = null, CancellationToken ct = default)
    {
        progress?.Report("正在读取备份文件…");
        var zipBytes = await File.ReadAllBytesAsync(sourceZipPath, ct);
        return await ImportToRealMachineAsync(zipBytes, progress, ct);
    }

    // ---------------------------------------------------------------- 云端备份 / 列表 / 恢复（规格 D）

    /// <summary>上传备份包到任意 IRemoteStore 的 _backups/ 并按每台设备最多 3 份执行清理（便于单元测试）</summary>
    public static async Task<BackupSummary> UploadBackupToStoreAsync(
        SettingsSyncEngine.IRemoteStore store,
        byte[] zipBytes,
        BackupSummary summary,
        string? deviceName = null,
        CancellationToken ct = default)
    {
        var limit = store is CloudStore ? MaxCloudflareBackupBytes : MaxCloudBackupBytes;
        if (zipBytes.Length > limit)
            throw new BackupTooLargeException(zipBytes.Length, limit);

        await store.EnsureDirAsync(CloudBackupDir, ct);
        await store.PutAsync($"{CloudBackupDir}/{summary.FileName}", zipBytes, "application/zip", ct);

        // 每台设备最多保留最新 3 份
        var prefix = DeviceBackupPrefix(deviceName);
        var names = await store.ListNamesAsync(CloudBackupDir, ct);
        var ownBackups = names
            .Where(n => n.StartsWith(prefix, StringComparison.OrdinalIgnoreCase) && n.EndsWith(".zip", StringComparison.OrdinalIgnoreCase))
            .OrderByDescending(n => n, StringComparer.OrdinalIgnoreCase)
            .ToList();

        for (var i = MaxCloudBackupsPerDevice; i < ownBackups.Count; i++)
        {
            try { await store.DeleteAsync($"{CloudBackupDir}/{ownBackups[i]}", ct); }
            catch { }
        }

        return summary;
    }

    public static async Task<List<CloudBackupItem>> ListCloudBackupsFromStoreAsync(
        SettingsSyncEngine.IRemoteStore store,
        CancellationToken ct = default)
    {
        var names = await store.ListNamesAsync(CloudBackupDir, ct);
        return names
            // 手机的备份包格式不同，这里用不了，列出来只会让人选错
            .Where(n => n.StartsWith(PlatformTag + "-", StringComparison.OrdinalIgnoreCase) &&
                        n.EndsWith(".zip", StringComparison.OrdinalIgnoreCase))
            .OrderByDescending(n => n, StringComparer.OrdinalIgnoreCase)
            .Select(n => new CloudBackupItem(n, FormatCloudBackupLabel(n)))
            .ToList();
    }

    internal static string FormatCloudBackupLabel(string fileName)
    {
        var stem = fileName.EndsWith(".zip", StringComparison.OrdinalIgnoreCase) ? fileName[..^4] : fileName;
        var parts = stem.Split('-');
        if (parts.Length >= 4 &&
            DateTime.TryParseExact(parts[^2] + "-" + parts[^1], "yyyyMMdd-HHmm", CultureInfo.InvariantCulture, DateTimeStyles.None, out var dt))
        {
            var plat = parts[0].ToLowerInvariant() switch
            {
                "windows" => "Windows",
                "android" => "Android",
                "ios" => "iOS",
                _ => parts[0]
            };
            var dev = string.Join("-", parts[1..^2]);
            return $"{plat} · {dev} · {dt:yyyy-MM-dd HH:mm}";
        }
        return fileName;
    }

    public static async Task<(BackupSummary Summary, string Channel)> BackupToCloudAsync(
        IProgress<string>? progress = null,
        CancellationToken ct = default)
    {
        var settings = AppSettingsService.Load();
        if (!settings.SyncFeatureEnabled)
            throw new InvalidOperationException("同步总开关已关闭，无法备份到云端。");

        var cfg = WebDavService.LoadConfig();
        var opened = await WebDavService.OpenPrimaryStoreAsync(settings, cfg, ct)
            ?? throw new InvalidOperationException("当前主同步不支持或尚未配好云端存储，请改用「导出到本地文件」或先配置云同步。");

        using (opened.Cleanup)
        {
            progress?.Report("正在导出本机词库快照…");
            var syncRoot = WebDavService.GetSyncRoot();
            Directory.CreateDirectory(syncRoot);
            try { await RimeProcessService.SyncAsync(); } catch { }
            var deviceId = WebDavService.ResolveDeviceId(syncRoot);

            progress?.Report("正在打包备份（已自动排除密钥与设备号）…");
            var (zipBytes, summary) = CreateBackupZipBytes(Paths.RimeUserDir, syncRoot, deviceId, settings, dictsDir: UserDictService.Dir);
            if (zipBytes.Length > (opened.Store is CloudStore ? MaxCloudflareBackupBytes : MaxCloudBackupBytes) &&
                summary.IncludedFiles.Any(f => f.StartsWith("dicts/", StringComparison.Ordinal)))
            {
                (zipBytes, summary) = CreateBackupZipBytes(Paths.RimeUserDir, syncRoot, deviceId, settings);
                summary = summary with { DictsLeftOut = true };
            }
            progress?.Report($"正在上传到 {opened.Label}（_backups/{summary.FileName}）…");
            await UploadBackupToStoreAsync(opened.Store, zipBytes, summary, Environment.MachineName, ct);
            return (summary, opened.Label);
        }
    }

    public static async Task<(List<CloudBackupItem> Items, string Channel)> ListCloudBackupsAsync(CancellationToken ct = default)
    {
        var settings = AppSettingsService.Load();
        if (!settings.SyncFeatureEnabled)
            throw new InvalidOperationException("同步总开关已关闭。");

        var cfg = WebDavService.LoadConfig();
        var opened = await WebDavService.OpenPrimaryStoreAsync(settings, cfg, ct)
            ?? throw new InvalidOperationException("当前主同步不支持或尚未配好云端存储。");

        using (opened.Cleanup)
        {
            var items = await ListCloudBackupsFromStoreAsync(opened.Store, ct);
            return (items, opened.Label);
        }
    }

    public static async Task<RestoreSummary> RestoreFromCloudAsync(
        string fileName,
        IProgress<string>? progress = null,
        CancellationToken ct = default)
    {
        var settings = AppSettingsService.Load();
        var cfg = WebDavService.LoadConfig();
        var opened = await WebDavService.OpenPrimaryStoreAsync(settings, cfg, ct)
            ?? throw new InvalidOperationException("当前主同步不支持或尚未配好云端存储。");

        byte[] zipBytes;
        using (opened.Cleanup)
        {
            progress?.Report($"正在从 {opened.Label} 下载 {fileName}…");
            var blob = await opened.Store.GetWithMetaAsync($"{CloudBackupDir}/{fileName}", ct)
                ?? throw new FileNotFoundException($"云端找不到备份文件 {fileName}");
            zipBytes = blob.Bytes;
        }

        return await ImportToRealMachineAsync(zipBytes, progress, ct);
    }

    private static async Task<RestoreSummary> ImportToRealMachineAsync(
        byte[] zipBytes,
        IProgress<string>? progress,
        CancellationToken ct)
    {
        progress?.Report("正在恢复配置并清空旧同步进度…");
        var syncRoot = WebDavService.GetSyncRoot();
        Directory.CreateDirectory(syncRoot);
        var localSettings = AppSettingsService.Load();

        return await ImportBackupZipBytesAsync(
            zipBytes,
            Paths.RimeUserDir,
            Paths.IfboardDataDir,
            syncRoot,
            localSettings,
            saved =>
            {
                AppSettingsService.Save(saved);
                // 顺手清零 WebDavConfig.LastSyncUnixMs，确保不会误以为刚同步过
                var dav = WebDavService.LoadConfig();
                if (dav.LastSyncUnixMs != 0)
                {
                    dav.LastSyncUnixMs = 0;
                    WebDavService.SaveConfig(dav);
                }
            },
            async token =>
            {
                progress?.Report("正在整合皮肤、词频并重新部署…");
                var latest = AppSettingsService.Load();
                WeaselSkinService.WriteWeaselCustomYaml(latest);
                RimeConfigService.EnsurePostSyncSupportFiles();
                await Task.Run(UserDictService.Rebuild, token);
                await RimeProcessService.SyncAsync();
                await RimeProcessService.DeployOrThrowAsync();
            },
            ct);
    }
}
