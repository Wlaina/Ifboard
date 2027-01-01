using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using IfboardWin.Models;

namespace IfboardWin.Services;

/// <summary>
/// 本地与云端备份恢复服务（遵循三端共同规格 D）：
/// · 备份包绝不含：本机设备号、同步进度记录、可重新下载的大模型与大词库；
/// · 手动导入词库为独立可选开关（AppSettings.BackupImportedDicts），默认关闭，本地与云端均生效；关闭时不泄漏源文件、派生文件及 sync 历史副本；
/// · 默认不含配对密钥、WebDAV 密码与 OneDrive 令牌；用户明确勾选并设密码后，会加密存入 secrets.bin；
/// · 导入时始终保留本机设备号与本机手动导入词库备份开关；未包含手动导入词库的备份恢复时不丢现有词库；未解开 secrets.bin 时保留本机密钥、凭据与同步方式配置；
/// · 导入后清空本机同步进度并置 PendingRestoreSyncChoice = true，首次同步前询问「以云端为准（推荐） / 以备份为准」；
/// · 云端备份存到当前主同步的 _backups/windows-&lt;设备名简称&gt;-&lt;yyyyMMdd-HHmm&gt;.zip，每台设备最多留 3 份，超 20 MB（Cloudflare 为 15 MB）提示关闭词库备份或改用本地备份。
/// </summary>
public static class BackupService
{
    internal const string NotForComputer = "未找到有效的 Windows 版配置或词库，原数据已保留。安卓备份需在安卓设备上恢复。";

    public const string CloudBackupDir = "_backups";
    public const int MaxCloudBackupsPerDevice = 3;
    public const long MaxCloudBackupBytes = 20L * 1024 * 1024;
    /// <summary>Cloudflare 中转单个文件最多 16 MB，留一点给加密和包头</summary>
    public const long MaxCloudflareBackupBytes = 15L * 1024 * 1024;
    public const string PlatformTag = "windows";
    public const bool DefaultBackupImportedDicts = false;

    private const int MaxZipEntries = 10_000;
    private const long MaxUnpackedBytes = 512L * 1024 * 1024;
    private const int MaxManifestBytes = 256 * 1024;
    private const int MaxSecretsBytes = 256 * 1024;
    private const int MaxSettingsBytes = 10 * 1024 * 1024;

    private static readonly JsonSerializerOptions JsonOpts = new() { WriteIndented = true };

    public enum RestoreDictMode
    {
        /// <summary>备份显式包含手动导入词库（新版 includes_imported_dicts=true 或迁移撤销快照）：完整替换本机手动导入词库及派生文件</summary>
        ReplaceAll,
        /// <summary>旧版备份（未声明 includes_imported_dicts）且包内确实含有手动导入词库或派生文件：兼容恢复并替换旧词库</summary>
        RestoreLegacy,
        /// <summary>未包含手动导入词库（includes_imported_dicts=false，或旧版备份不含有效词库文件）：保留本机现有词库并忽略包内夹带</summary>
        PreserveLocal
    }

    public sealed record BackupInspection(
        bool IncludesImportedDicts,
        bool? ManifestIncludesImportedDicts,
        byte[]? SecretsBlob);

    public sealed class BackupTooLargeException(long actualBytes, long limitBytes = MaxCloudBackupBytes, bool includesImportedDicts = false)
        : InvalidOperationException(includesImportedDicts
            ? $"备份包大小约 {actualBytes / 1024d / 1024d:F1} MB，超过云端备份 {limitBytes / 1024 / 1024} MB 上限，请关闭「备份手动导入词库」或改用「导出到本地文件」。"
            : $"备份包大小约 {actualBytes / 1024d / 1024d:F1} MB，超过云端备份 {limitBytes / 1024 / 1024} MB 上限，请改用「导出到本地文件」。")
    {
        public long ActualBytes { get; } = actualBytes;
        public long LimitBytes { get; } = limitBytes;
        public bool IncludesImportedDicts { get; } = includesImportedDicts;
    }

    public sealed record BackupSummary(int FileCount, long ZipBytes, string FileName, IReadOnlyList<string> IncludedFiles)
    {
        /// <summary>自己导入的词库太大，没放进这份云端备份</summary>
        public bool DictsLeftOut { get; init; }
        /// <summary>备份包中是否包含加密的配对、同步密码与登录信息（secrets.bin）</summary>
        public bool HasSecrets { get; init; }
        /// <summary>备份包是否包含手动导入词库</summary>
        public bool IncludesImportedDicts { get; init; }
    }

    public sealed record RestoreSummary(int RestoredFiles, int MergedUserDbFiles, bool SettingsRestored)
    {
        /// <summary>本次恢复是否解开并应用了加密的配对与同步凭据</summary>
        public bool SecretsRestored { get; init; }
        /// <summary>本次恢复是否替换了本机手动导入词库（false 表示已保留本机现有词库）</summary>
        public bool ImportedDictsRestored { get; init; }
    }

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
        copy.SelfHostedRelayUrl = null;
        copy.LastSyncVia = null;
        copy.LastBackupUnixMs = 0;
        copy.LastSyncUnixMs = 0;
        copy.LastSyncAppVersion = null;
        copy.PendingRestoreSyncChoice = false;
        copy.BackupImportedDicts = DefaultBackupImportedDicts;
        return copy;
    }

    /// <summary>导入备份中的 AppSettings：恢复外观与行为设置，严格保留本机的设备号、密钥、同步方式、凭据与本地词库备份开关</summary>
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
        merged.SelfHostedRelayUrl = localCurrent.SelfHostedRelayUrl;
        merged.OneDriveClientId = localCurrent.OneDriveClientId;
        merged.SyncWizardPrompted = localCurrent.SyncWizardPrompted;
        merged.FirstGuidePending = localCurrent.FirstGuidePending;
        merged.BackupImportedDicts = localCurrent.BackupImportedDicts;

        // 清空同步进度并标记：导入后第一次同步前须询问用户
        merged.LastSyncVia = null;
        merged.LastBackupUnixMs = 0;
        merged.LastSyncUnixMs = 0;
        merged.LastSyncAppVersion = null;
        merged.PendingRestoreSyncChoice = true;
        return merged;
    }

    internal static string NormalizeBackupPath(string? relPath)
    {
        var s = (relPath ?? "").Replace('\\', '/').Trim().Trim('/');
        while (s.Contains("//", StringComparison.Ordinal))
            s = s.Replace("//", "/", StringComparison.Ordinal);
        return s;
    }

    internal static bool IsForbiddenBackupPath(string relPath)
    {
        var raw = relPath ?? "";
        if (raw.IndexOf('\0') >= 0 || raw.Contains(':', StringComparison.Ordinal)) return true;
        foreach (var ch in raw)
            if (ch < 0x20) return true;

        var norm = raw.Replace('\\', '/').Trim().TrimStart('/');
        var lower = norm.ToLowerInvariant();
        if (lower.Length == 0 || lower.Contains("..", StringComparison.Ordinal)) return true;
        var trimmed = lower.TrimEnd('/');
        if (trimmed.Length == 0) return true;
        foreach (var seg in trimmed.Split('/'))
            if (seg.Length == 0 || seg is "." or "..") return true;

        var fileName = trimmed.Contains('/') ? trimmed[(trimmed.LastIndexOf('/') + 1)..] : trimmed;
        if (fileName is "installation.yaml" or "webdav.dat" or "onedrive.bin" or "cf-store-migrated"
            or "before_restore_login.dat" or "clip-last-ts.txt" or "relay-devices.txt" or "grammar_meta.json"
            or "settings_sync_state.json" or "settings_sync_state_cf.json" or "settings_sync_state_od.json"
            || fileName.StartsWith("settings_sync_state_self_", StringComparison.Ordinal))
            return true;

        if (fileName.EndsWith(".gram", StringComparison.Ordinal) ||
            fileName.EndsWith(".gram.part", StringComparison.Ordinal) ||
            fileName.EndsWith(".gram.part.tag", StringComparison.Ordinal))
            return true;

        if (lower.StartsWith("wanxiang_dicts/", StringComparison.Ordinal) ||
            lower.Contains("/wanxiang_dicts/", StringComparison.Ordinal) ||
            lower.StartsWith("build/", StringComparison.Ordinal) ||
            lower.Contains("/build/", StringComparison.Ordinal) ||
            lower.Contains(".userdb/", StringComparison.Ordinal))
            return true;

        return false;
    }

    internal static bool IsDerivedDictPackFile(string fileName) =>
        fileName.Equals(UserDictService.Pack + ".dict.yaml", StringComparison.OrdinalIgnoreCase) ||
        fileName.Equals(UserDictService.CodesFile, StringComparison.OrdinalIgnoreCase);

    internal static bool IsImportedDictDerivedOrSyncFileName(string lowerFileName)
    {
        if (string.IsNullOrEmpty(lowerFileName)) return false;

        // ifb_user.dict.yaml / ifb_user.userdb.txt / ifb_user.custom.yaml / ifb_user.ifbtmp / ifb_user.table.bin 及 .part/.tmp/.bak 等派生或 sync 历史副本
        if (lowerFileName == UserDictService.Pack ||
            lowerFileName.StartsWith(UserDictService.Pack + ".", StringComparison.Ordinal))
            return true;

        // ifb_codes.txt 及 .part/.tmp/.ifbtmp/.ifbold/.bak 等派生或 sync 历史副本（排除内嵌脚本 ifb_codes.lua）
        if (lowerFileName == UserDictService.CodesFile ||
            lowerFileName.StartsWith(UserDictService.CodesFile + ".", StringComparison.Ordinal) ||
            lowerFileName is "ifb_codes.ifbtmp" or "ifb_codes.part" or "ifb_codes.tmp")
            return true;

        return false;
    }

    /// <summary>是否是手动导入词库源文件、派生文件或 sync 历史副本路径（不区分大小写）</summary>
    public static bool IsImportedDictBackupPath(string? relPath)
    {
        var norm = NormalizeBackupPath(relPath);
        if (norm.Length == 0) return false;
        var lower = norm.ToLowerInvariant();

        if (lower == "dicts" ||
            lower.StartsWith("dicts/", StringComparison.Ordinal) ||
            lower.Contains("/dicts/", StringComparison.Ordinal))
            return true;

        if (lower == "ifb_user.userdb" ||
            lower.StartsWith("ifb_user.userdb/", StringComparison.Ordinal) ||
            lower.Contains("/ifb_user.userdb/", StringComparison.Ordinal) ||
            lower.EndsWith("/ifb_user.userdb", StringComparison.Ordinal))
            return true;

        var fileName = lower.Contains('/') ? lower[(lower.LastIndexOf('/') + 1)..] : lower;
        return IsImportedDictDerivedOrSyncFileName(fileName);
    }

    /// <summary>是否是手动导入词库或其派生文件的写入临时文件（任何时候都不进备份、不恢复）</summary>
    public static bool IsImportedDictTempPath(string? relPath)
    {
        var norm = NormalizeBackupPath(relPath);
        if (norm.Length == 0) return false;
        var lower = norm.ToLowerInvariant();
        var fileName = lower.Contains('/') ? lower[(lower.LastIndexOf('/') + 1)..] : lower;

        var isTemp = fileName.EndsWith(".part", StringComparison.Ordinal) ||
                     fileName.EndsWith(".tmp", StringComparison.Ordinal) ||
                     fileName.EndsWith(SafeFileReplacer.TempSuffix, StringComparison.Ordinal) ||
                     fileName.EndsWith(SafeFileReplacer.OldSuffix, StringComparison.Ordinal);
        return isTemp && IsImportedDictBackupPath(lower);
    }

    /// <summary>导出备份时是否因手动导入词库策略而跳过该路径</summary>
    public static bool ShouldSkipForImportedDicts(string? relPath, bool includeImportedDicts) =>
        includeImportedDicts ? IsImportedDictTempPath(relPath) : IsImportedDictBackupPath(relPath);

    /// <summary>校验云端备份文件名是否安全（仅允许纯文件名 windows-*.zip，禁止路径穿越）</summary>
    public static bool IsSafeCloudBackupName(string? name)
    {
        if (string.IsNullOrEmpty(name)) return false;
        if (!name.StartsWith(PlatformTag + "-", StringComparison.OrdinalIgnoreCase) ||
            !name.EndsWith(".zip", StringComparison.OrdinalIgnoreCase))
            return false;
        if (name.Contains('/') || name.Contains('\\') || name.Contains("..", StringComparison.Ordinal) ||
            name.IndexOf('\0') >= 0 || name.Contains(':', StringComparison.Ordinal))
            return false;
        foreach (var ch in name)
            if (ch < 0x20) return false;
        return true;
    }

    /// <summary>备份弹窗中关于手动导入词库的说明文案</summary>
    public static string ExportDictNotice(bool includeImportedDicts, bool cloud) =>
        !includeImportedDicts
            ? "本次备份不包含手动导入的词库。"
            : cloud
                ? "本次备份包含手动导入的词库。超过云端上限请关闭开关或改用本地备份。"
                : "本次备份包含手动导入的词库。";

    /// <summary>恢复弹窗中关于手动导入词库的说明文案</summary>
    public static string RestoreDictNotice(bool includesImportedDicts) =>
        includesImportedDicts
            ? "恢复将替换本机手动导入的词库。"
            : "此备份不包含手动导入的词库，将保留本机现有词库。";

    private static bool IsAndroidBackupZip(ZipArchive zip) =>
        zip.GetEntry("metadata.json") != null && zip.GetEntry("manifest.json") == null;

    private static byte[] ReadEntryBounded(ZipArchiveEntry entry, int maxBytes)
    {
        if (entry.Length > maxBytes)
            throw new InvalidDataException($"备份包条目超出大小限制：{entry.FullName}");
        using var es = entry.Open();
        using var buf = new MemoryStream();
        var tmp = new byte[8192];
        int n;
        while ((n = es.Read(tmp, 0, tmp.Length)) > 0)
        {
            if (buf.Length + n > maxBytes)
                throw new InvalidDataException($"备份包条目超出大小限制：{entry.FullName}");
            buf.Write(tmp, 0, n);
        }
        return buf.ToArray();
    }

    private static async Task<byte[]> ReadEntryBoundedAsync(ZipArchiveEntry entry, long entryLimit, long remainingTotal, CancellationToken ct)
    {
        var maxAllowed = Math.Min(entryLimit, remainingTotal);
        if (entry.Length > maxAllowed)
            throw new InvalidDataException("备份包解压体积超出安全上限");
        using var es = entry.Open();
        using var buf = new MemoryStream();
        var tmp = new byte[64 * 1024];
        int n;
        while ((n = await es.ReadAsync(tmp.AsMemory(0, tmp.Length), ct)) > 0)
        {
            if (buf.Length + n > maxAllowed)
                throw new InvalidDataException("备份包解压体积超出安全上限");
            buf.Write(tmp, 0, n);
        }
        return buf.ToArray();
    }

    internal static bool? ReadManifestIncludesImportedDicts(ZipArchive zip)
    {
        var entry = zip.Entries.FirstOrDefault(e =>
            !string.IsNullOrEmpty(e.Name) &&
            NormalizeBackupPath(e.FullName).Equals("manifest.json", StringComparison.OrdinalIgnoreCase));
        if (entry == null) return null;
        try
        {
            var bytes = ReadEntryBounded(entry, MaxManifestBytes);
            if (bytes.Length == 0) return null;
            using var doc = JsonDocument.Parse(bytes);
            if (doc.RootElement.ValueKind != JsonValueKind.Object) return null;
            if (doc.RootElement.TryGetProperty("includes_imported_dicts", out var prop) ||
                doc.RootElement.TryGetProperty("includesImportedDicts", out prop))
            {
                if (prop.ValueKind == JsonValueKind.True) return true;
                if (prop.ValueKind == JsonValueKind.False) return false;
            }
        }
        catch (InvalidDataException)
        {
            throw;
        }
        catch
        {
            // 旧版或损坏的 manifest 降级按包内文件判断
        }
        return null;
    }

    /// <summary>检查 ZIP 内是否含有真实手动导入词库产物（排除空目录、临时文件和孤立的 code_place）</summary>
    internal static bool ZipHasImportedDictArtifacts(ZipArchive zip)
    {
        foreach (var entry in zip.Entries)
        {
            if (string.IsNullOrEmpty(entry.Name)) continue;
            if (IsForbiddenBackupPath(entry.FullName)) continue;
            var full = NormalizeBackupPath(entry.FullName);
            if (IsImportedDictTempPath(full) || entry.Length == 0) continue;

            if (full.StartsWith("dicts/", StringComparison.OrdinalIgnoreCase))
            {
                var rel = full["dicts/".Length..];
                if (!rel.Contains('/') && UserDictService.IsDictContentFile(rel))
                    return true;
            }
            else if (full.StartsWith("rime/", StringComparison.OrdinalIgnoreCase))
            {
                var rel = full["rime/".Length..];
                if (!rel.Contains('/') && IsDerivedDictPackFile(rel))
                    return true;
            }
        }
        return false;
    }

    /// <summary>判定本次恢复对手动导入词库的处理策略</summary>
    public static RestoreDictMode ResolveDictRestoreMode(bool? manifestIncludesImportedDicts, ZipArchive zip) =>
        manifestIncludesImportedDicts switch
        {
            true => RestoreDictMode.ReplaceAll,
            false => RestoreDictMode.PreserveLocal,
            null => ZipHasImportedDictArtifacts(zip) ? RestoreDictMode.RestoreLegacy : RestoreDictMode.PreserveLocal
        };

    internal static (RestoreDictMode Mode, bool HasDictSources) AnalyzeRestoreDicts(byte[] zipBytes)
    {
        using var ms = new MemoryStream(zipBytes);
        using var zip = new ZipArchive(ms, ZipArchiveMode.Read);
        var manifestFlag = ReadManifestIncludesImportedDicts(zip);
        var mode = ResolveDictRestoreMode(manifestFlag, zip);
        var hasSources = false;
        if (mode != RestoreDictMode.PreserveLocal)
        {
            foreach (var entry in zip.Entries)
            {
                if (string.IsNullOrEmpty(entry.Name)) continue;
                if (IsForbiddenBackupPath(entry.FullName)) continue;
                var full = NormalizeBackupPath(entry.FullName);
                if (IsImportedDictTempPath(full) || entry.Length == 0) continue;
                if (full.StartsWith("dicts/", StringComparison.OrdinalIgnoreCase))
                {
                    var rel = full["dicts/".Length..];
                    if (!rel.Contains('/') && UserDictService.IsDictContentFile(rel))
                    {
                        hasSources = true;
                        break;
                    }
                }
            }
        }
        return (mode, hasSources);
    }

    /// <summary>预览备份包信息：识别是否含加密凭据、是否包含手动导入词库，并提前拒绝安卓备份</summary>
    public static BackupInspection InspectBackup(byte[] zipBytes)
    {
        using var ms = new MemoryStream(zipBytes);
        using var zip = new ZipArchive(ms, ZipArchiveMode.Read);
        if (IsAndroidBackupZip(zip))
            throw new InvalidOperationException(NotForComputer);

        var manifestFlag = ReadManifestIncludesImportedDicts(zip);
        var mode = ResolveDictRestoreMode(manifestFlag, zip);
        byte[]? secretsBlob = null;
        foreach (var entry in zip.Entries)
        {
            if (string.IsNullOrEmpty(entry.Name)) continue;
            var full = NormalizeBackupPath(entry.FullName);
            if (!full.Equals(BackupSecrets.EntryName, StringComparison.OrdinalIgnoreCase)) continue;
            var data = ReadEntryBounded(entry, MaxSecretsBytes);
            if (data.Length > 0) secretsBlob = data;
            break;
        }

        return new BackupInspection(
            IncludesImportedDicts: mode != RestoreDictMode.PreserveLocal,
            ManifestIncludesImportedDicts: manifestFlag,
            SecretsBlob: secretsBlob);
    }

    /// <summary>
    /// 打包本机个人配置、自定义短语、补全词条、图标与用户词库快照为 ZIP 字节数组（纯文件操作，便于测试）。
    /// 绝不含设备号、同步进度或大模型；手动导入词库默认关闭（includeImportedDicts=false 时绝不泄漏源文件、派生文件及 sync 历史副本）；
    /// 仅在传入 secrets 与 secretsPassword 时写入加密的 secrets.bin。
    /// </summary>
    public static (byte[] ZipBytes, BackupSummary Summary) CreateBackupZipBytes(
        string rimeDir,
        string? syncRoot,
        string? deviceId,
        AppSettings settings,
        string? deviceName = null,
        DateTime? localTime = null,
        string? dictsDir = null,
        BackupSecretsPayload? secrets = null,
        string? secretsPassword = null,
        bool includeImportedDicts = DefaultBackupImportedDicts)
    {
        var included = new List<string>();
        var hasSecrets = secrets != null && !string.IsNullOrEmpty(secretsPassword);
        using var ms = new MemoryStream();
        using (var zip = new ZipArchive(ms, ZipArchiveMode.Create, leaveOpen: true))
        {
            void AddBytes(string entryPath, byte[] data)
            {
                if (IsForbiddenBackupPath(entryPath)) return;
                if (ShouldSkipForImportedDicts(entryPath, includeImportedDicts)) return;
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
                    if (ShouldSkipForImportedDicts($"rime/{name}", includeImportedDicts)) continue;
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

            // 手动导入词库源文件（仅开关开启时包含，临时文件永不包含）
            if (includeImportedDicts && dictsDir != null && Directory.Exists(dictsDir))
            {
                foreach (var f in Directory.GetFiles(dictsDir))
                {
                    var name = Path.GetFileName(f);
                    if (!UserDictService.IsStored(name)) continue;
                    if (IsImportedDictTempPath($"dicts/{name}")) continue;
                    if (new FileInfo(f).Length == 0) continue;
                    AddBytes($"dicts/{name}", File.ReadAllBytes(f));
                }
            }

            // 导出的词频快照（不含 installation.yaml；开关关闭时同时排除 ifb_user 等 sync 历史副本）
            if (!string.IsNullOrWhiteSpace(syncRoot) && !string.IsNullOrWhiteSpace(deviceId))
            {
                var ownSyncDir = Path.Combine(syncRoot, deviceId);
                if (Directory.Exists(ownSyncDir))
                {
                    foreach (var dbFile in Directory.GetFiles(ownSyncDir, "*.userdb.txt", SearchOption.TopDirectoryOnly))
                    {
                        var name = Path.GetFileName(dbFile);
                        if (ShouldSkipForImportedDicts($"userdb/{name}", includeImportedDicts)) continue;
                        if (new FileInfo(dbFile).Length == 0) continue;
                        AddBytes($"userdb/{name}", File.ReadAllBytes(dbFile));
                    }
                }
            }

            // 脱敏后的应用设置
            var sanitized = SanitizeSettingsForBackup(settings);
            var settingsJson = JsonSerializer.Serialize(sanitized, JsonOpts);
            AddBytes("app/settings.json", Encoding.UTF8.GetBytes(settingsJson));

            // 可选加密凭据：单独写入根目录 secrets.bin，不列进 manifest.json 的 files
            if (hasSecrets)
            {
                var plainSecrets = BackupSecrets.SerializePayload(secrets!);
                byte[] sealedSecrets;
                try
                {
                    sealedSecrets = BackupSecrets.Seal(plainSecrets, secretsPassword!);
                }
                finally
                {
                    // 加密结束后立即清零明文字节，避免配对码与令牌残留在托管堆上
                    CryptographicOperations.ZeroMemory(plainSecrets);
                }
                var secEntry = zip.CreateEntry(BackupSecrets.EntryName, CompressionLevel.Optimal);
                using var ss = secEntry.Open();
                ss.Write(sealedSecrets, 0, sealedSecrets.Length);
            }

            // 清单（不含本机设备号与凭据明文）
            object manifestObj = hasSecrets
                ? new
                {
                    version = 1,
                    platform = PlatformTag,
                    device_name = SanitizeDeviceShortName(deviceName),
                    app_version = Paths.AppVersion,
                    created_at = (localTime ?? DateTime.Now).ToString("O"),
                    has_secrets = true,
                    includes_imported_dicts = includeImportedDicts,
                    files = included
                }
                : new
                {
                    version = 1,
                    platform = PlatformTag,
                    device_name = SanitizeDeviceShortName(deviceName),
                    app_version = Paths.AppVersion,
                    created_at = (localTime ?? DateTime.Now).ToString("O"),
                    includes_imported_dicts = includeImportedDicts,
                    files = included
                };
            var manifest = JsonSerializer.Serialize(manifestObj, JsonOpts);
            var mEntry = zip.CreateEntry("manifest.json", CompressionLevel.Optimal);
            using (var s = mEntry.Open())
            {
                var mb = Encoding.UTF8.GetBytes(manifest);
                s.Write(mb, 0, mb.Length);
            }
        }

        var zipBytes = ms.ToArray();
        var fileName = BuildBackupFileName(deviceName, localTime);
        return (zipBytes, new BackupSummary(included.Count, zipBytes.Length, fileName, included)
        {
            HasSecrets = hasSecrets,
            IncludesImportedDicts = includeImportedDicts
        });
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
        CancellationToken ct = default,
        BackupSecretsPayload? restoredSecrets = null,
        Action<string>? savePairing = null,
        Action<WebDavConfig?>? saveWebDav = null,
        Action<string?>? saveOneDrive = null,
        Action? beforeSecrets = null)
    {
        if (restoredSecrets != null && restoredSecrets.Platform != PlatformTag) throw new InvalidOperationException(NotForComputer);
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
        var restoreMode = RestoreDictMode.PreserveLocal;
        string? tempImportDir = null;
        AppSettings? mergedSettings = null;
        var originalSettings = JsonSerializer.Serialize(localSettings);
        // 先把整个包读完再一起替换：包损坏或磁盘写满时，原来的配置一份都不动
        var rimeFiles = new Dictionary<string, byte[]>(StringComparer.OrdinalIgnoreCase);
        var incomingDicts = new Dictionary<string, byte[]>(StringComparer.OrdinalIgnoreCase);
        var incomingDerivedFiles = new Dictionary<string, byte[]>(StringComparer.OrdinalIgnoreCase);

        try
        {
            using var ms = new MemoryStream(zipBytes);
            using var zip = new ZipArchive(ms, ZipArchiveMode.Read);
            if (IsAndroidBackupZip(zip))
                throw new InvalidOperationException(NotForComputer);

            if (zip.Entries.Count > MaxZipEntries)
                throw new InvalidDataException("备份包内文件数量过多");

            var manifestIncludesDicts = ReadManifestIncludesImportedDicts(zip);
            restoreMode = ResolveDictRestoreMode(manifestIncludesDicts, zip);
            long totalUnpacked = 0;

            foreach (var entry in zip.Entries)
            {
                ct.ThrowIfCancellationRequested();
                if (string.IsNullOrEmpty(entry.Name)) continue;
                if (IsForbiddenBackupPath(entry.FullName)) continue;
                var full = NormalizeBackupPath(entry.FullName);
                if (full.Equals("manifest.json", StringComparison.OrdinalIgnoreCase)) continue;
                if (full.Equals(BackupSecrets.EntryName, StringComparison.OrdinalIgnoreCase)) continue;
                if (IsImportedDictTempPath(full)) continue;
                if (restoreMode == RestoreDictMode.PreserveLocal && IsImportedDictBackupPath(full)) continue;

                var entryLimit = full.Equals("app/settings.json", StringComparison.OrdinalIgnoreCase)
                    ? MaxSettingsBytes
                    : MaxUnpackedBytes;
                var data = await ReadEntryBoundedAsync(entry, entryLimit, MaxUnpackedBytes - totalUnpacked, ct);
                totalUnpacked += data.Length;
                if (data.Length == 0) continue;

                if (full.StartsWith("rime/", StringComparison.OrdinalIgnoreCase))
                {
                    var rel = full["rime/".Length..];
                    if (IsForbiddenBackupPath(rel)) continue;
                    // 只允许放进 Rime 根下的配置文件和 icons/*.ico
                    if (rel.StartsWith("icons/", StringComparison.OrdinalIgnoreCase))
                    {
                        var iconRel = rel["icons/".Length..];
                        if (iconRel.Contains('/') || !iconRel.EndsWith(".ico", StringComparison.OrdinalIgnoreCase)) continue;
                        var dst = Path.Combine(rimeDir, "icons", iconRel);
                        rimeFiles[dst] = data;
                    }
                    else if (!rel.Contains('/'))
                    {
                        var ext = Path.GetExtension(rel).ToLowerInvariant();
                        if (ext is not (".yaml" or ".txt")) continue;
                        var dst = Path.Combine(rimeDir, rel);
                        if (IsImportedDictDerivedOrSyncFileName(rel.ToLowerInvariant()))
                        {
                            if (restoreMode != RestoreDictMode.PreserveLocal && IsDerivedDictPackFile(rel))
                                incomingDerivedFiles[dst] = data;
                        }
                        else
                        {
                            rimeFiles[dst] = data;
                        }
                    }
                }
                else if (full.StartsWith("dicts/", StringComparison.OrdinalIgnoreCase))
                {
                    if (restoreMode == RestoreDictMode.PreserveLocal) continue;
                    var rel = full["dicts/".Length..];
                    if (rel.Contains('/') || !UserDictService.IsStored(rel)) continue;
                    if (UserDictService.IsDictContentFile(rel))
                    {
                        var opp = UserDictService.Opposite(rel);
                        if (incomingDicts.ContainsKey(opp))
                        {
                            // 同份词库在异常备份包里同时含启用与停用文件时，优先保留启用态，避免双份并存
                            if (rel.EndsWith(UserDictService.OffExt, StringComparison.Ordinal)) continue;
                            incomingDicts.Remove(opp);
                        }
                    }
                    incomingDicts[rel] = data;
                }
                else if (full.StartsWith("userdb/", StringComparison.OrdinalIgnoreCase) && !string.IsNullOrWhiteSpace(syncRoot))
                {
                    var rel = full["userdb/".Length..];
                    if (rel.Contains('/') || !rel.EndsWith(".userdb.txt", StringComparison.OrdinalIgnoreCase)) continue;
                    tempImportDir ??= Path.Combine(syncRoot, $"_backup_import_{Guid.NewGuid():N}");
                    Directory.CreateDirectory(tempImportDir);
                    SettingsSyncEngine.WriteAtomically(Path.Combine(tempImportDir, rel), data, 0L);
                    MoveSettings.PrepareDict(rimeDir, rel);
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
                            if (restoredSecrets != null)
                                BackupSecrets.ApplySyncSettings(mergedSettings, restoredSecrets);
                            settingsRestored = true;
                        }
                    }
                    catch
                    {
                        // 忽略旧版不兼容字段，不中断恢复
                    }
                }
            }

            var dictsTargetDir = Path.Combine(dataDir, "dicts");
            if (restoreMode != RestoreDictMode.PreserveLocal)
            {
                var hasIncomingDictContent = incomingDicts.Keys.Any(UserDictService.IsDictContentFile);
                if (hasIncomingDictContent)
                {
                    foreach (var (name, data) in incomingDicts)
                        rimeFiles[Path.Combine(dictsTargetDir, name)] = data;
                }
                else if (incomingDerivedFiles.Count > 0)
                {
                    foreach (var (dst, data) in incomingDerivedFiles)
                        rimeFiles[dst] = data;
                }
                else if (incomingDicts.Count > 0)
                {
                    foreach (var (name, data) in incomingDicts)
                        rimeFiles[Path.Combine(dictsTargetDir, name)] = data;
                }
            }

            if (rimeFiles.Count == 0 && userDbCount == 0 && !settingsRestored && restoredSecrets == null)
                throw new InvalidOperationException(NotForComputer);

            if (restoreMode != RestoreDictMode.PreserveLocal && Directory.Exists(dictsTargetDir))
            {
                var safetyDictsDir = Path.Combine(safetyDir, "dicts");
                Directory.CreateDirectory(safetyDictsDir);
                foreach (var f in Directory.GetFiles(dictsTargetDir))
                {
                    var name = Path.GetFileName(f);
                    if (!UserDictService.IsStored(name)) continue;
                    try { File.Copy(f, Path.Combine(safetyDictsDir, name), overwrite: true); } catch { }
                }
            }

            using (var swap = new SafeFileReplacer.FileSwapSession())
            {
                if (restoreMode != RestoreDictMode.PreserveLocal)
                {
                    if (Directory.Exists(dictsTargetDir))
                    {
                        foreach (var existing in Directory.GetFiles(dictsTargetDir))
                        {
                            if (!UserDictService.IsStored(Path.GetFileName(existing))) continue;
                            if (!rimeFiles.ContainsKey(existing))
                                swap.StageDelete(existing);
                        }
                    }

                    foreach (var derivedName in new[] { UserDictService.Pack + ".dict.yaml", UserDictService.CodesFile })
                    {
                        var derivedPath = Path.Combine(rimeDir, derivedName);
                        if (File.Exists(derivedPath) && !rimeFiles.ContainsKey(derivedPath))
                            swap.StageDelete(derivedPath);
                    }
                }

                foreach (var (dst, data) in rimeFiles) swap.StageBytes(data, dst);
                swap.Apply();
                try
                {
                    if (restoredSecrets != null) beforeSecrets?.Invoke();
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

                if (restoreMode != RestoreDictMode.PreserveLocal)
                {
                    foreach (var tmpName in new[]
                             {
                                 UserDictService.Pack + ".dict.yaml.part",
                                 UserDictService.Pack + ".ifbtmp",
                                 UserDictService.CodesFile + ".part",
                                 UserDictService.CodesFile + ".ifbtmp"
                             })
                    {
                        SafeFileReplacer.TryDeleteFile(Path.Combine(rimeDir, tmpName));
                    }
                }
            }

            if (!settingsRestored)
            {
                // 即使备份包里没有 app/settings.json（例如手机端导出的备份），也要标记导入后首次同步询问
                localSettings.LastSyncVia = null;
                localSettings.LastBackupUnixMs = 0;
                localSettings.LastSyncUnixMs = 0;
                localSettings.PendingRestoreSyncChoice = true;
                if (restoredSecrets != null)
                    BackupSecrets.ApplySyncSettings(localSettings, restoredSecrets);
                saveSettings(localSettings);
            }

            if (restoredSecrets != null)
            {
                // 凭据必须在 settings 落盘之后再写入，避免被 saveSettings 盖回旧密文；且通过现有保存函数重新以本机 DPAPI 加密。
                // 整组换成备份里的：备份里没有的也清掉（传 null），不然两台设备的登录会混着用
                if (!string.IsNullOrWhiteSpace(restoredSecrets.Pair))
                    savePairing?.Invoke(restoredSecrets.Pair);
                if (restoredSecrets.WebDav != null)
                {
                    var davCopy = new WebDavConfig
                    {
                        Url = restoredSecrets.WebDav.Url,
                        User = restoredSecrets.WebDav.User,
                        Password = restoredSecrets.WebDav.Password,
                        Dir = restoredSecrets.WebDav.Dir,
                        LastSyncUnixMs = 0
                    };
                    saveWebDav?.Invoke(davCopy);
                }
                else saveWebDav?.Invoke(null);
                saveOneDrive?.Invoke(string.IsNullOrWhiteSpace(restoredSecrets.OneDrive) ? null : restoredSecrets.OneDrive);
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

        return new RestoreSummary(restoredFiles, userDbCount, settingsRestored)
        {
            SecretsRestored = restoredSecrets != null,
            ImportedDictsRestored = restoreMode != RestoreDictMode.PreserveLocal
        };
    }

    // ---------------------------------------------------------------- 本地导出 / 导入（完整流程）

    public static async Task<BackupSummary> ExportLocalFileAsync(
        string targetZipPath,
        IProgress<string>? progress = null,
        CancellationToken ct = default,
        string? secretsPassword = null,
        bool? includeImportedDicts = null)
    {
        progress?.Report("正在导出本机词库快照…");
        var syncRoot = WebDavService.GetSyncRoot();
        Directory.CreateDirectory(syncRoot);
        try { await RimeProcessService.SyncAsync(); } catch { }
        var deviceId = WebDavService.ResolveDeviceId(syncRoot);

        var settings = AppSettingsService.Load();
        var includeDicts = includeImportedDicts ?? settings.BackupImportedDicts;
        var secrets = string.IsNullOrEmpty(secretsPassword) ? null : BackupSecrets.CollectFromMachine(settings);
        progress?.Report(secrets != null
            ? "正在打包配置与词库（配对与登录已加密，已排除设备号）…"
            : "正在打包配置与词库（已自动排除密钥与设备号）…");
        var (zipBytes, summary) = await Task.Run(() => CreateBackupZipBytes(
            Paths.RimeUserDir, syncRoot, deviceId, settings,
            dictsDir: UserDictService.Dir, secrets: secrets, secretsPassword: secretsPassword,
            includeImportedDicts: includeDicts), ct);
        await File.WriteAllBytesAsync(targetZipPath, zipBytes, ct);
        return summary;
    }

    public static async Task<RestoreSummary> ImportLocalFileAsync(
        string sourceZipPath,
        IProgress<string>? progress = null,
        CancellationToken ct = default,
        Func<byte[], RestoreSecretsDecision>? onSecrets = null,
        Func<byte[], bool, RestoreSecretsDecision>? onSecretsWithDictInfo = null)
    {
        progress?.Report("正在读取备份文件…");
        var zipBytes = await File.ReadAllBytesAsync(sourceZipPath, ct);
        var inspection = InspectBackup(zipBytes);
        BackupSecretsPayload? restoredSecrets = null;
        if (inspection.SecretsBlob is { } secretsBlob && (onSecretsWithDictInfo != null || onSecrets != null))
        {
            var decision = onSecretsWithDictInfo != null
                ? onSecretsWithDictInfo(secretsBlob, inspection.IncludesImportedDicts)
                : onSecrets!(secretsBlob);
            if (decision.Cancel) throw new OperationCanceledException();
            restoredSecrets = decision.Payload;
        }
        return await ImportToRealMachineAsync(zipBytes, progress, ct, restoredSecrets);
    }

    internal static Task<RestoreSummary> ImportZipAsync(byte[] zipBytes, IProgress<string>? progress, CancellationToken ct) =>
        ImportToRealMachineAsync(zipBytes, progress, ct);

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
            throw new BackupTooLargeException(zipBytes.Length, limit, summary.IncludesImportedDicts);

        await store.EnsureDirAsync(CloudBackupDir, ct);
        await store.PutAsync($"{CloudBackupDir}/{summary.FileName}", zipBytes, "application/zip", ct);

        // 每台设备最多保留最新 3 份
        var prefix = DeviceBackupPrefix(deviceName);
        var names = await store.ListNamesAsync(CloudBackupDir, ct);
        var ownBackups = names
            .Where(n => n.StartsWith(prefix, StringComparison.OrdinalIgnoreCase) && IsSafeCloudBackupName(n))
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
            // 手机的备份包格式不同，这里用不了，列出来只会让人选错；同时拦截非法路径名
            .Where(IsSafeCloudBackupName)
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
        CancellationToken ct = default,
        string? secretsPassword = null,
        bool? includeImportedDicts = null)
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

            var includeDicts = includeImportedDicts ?? settings.BackupImportedDicts;
            var secrets = string.IsNullOrEmpty(secretsPassword) ? null : BackupSecrets.CollectFromMachine(settings);
            progress?.Report(secrets != null
                ? "正在打包备份（配对与登录已加密，已排除设备号）…"
                : "正在打包备份（已自动排除密钥与设备号）…");
            var (zipBytes, summary) = await Task.Run(() => CreateBackupZipBytes(
                Paths.RimeUserDir, syncRoot, deviceId, settings,
                dictsDir: UserDictService.Dir, secrets: secrets, secretsPassword: secretsPassword,
                includeImportedDicts: includeDicts), ct);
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
        CancellationToken ct = default,
        Func<byte[], RestoreSecretsDecision>? onSecrets = null,
        Func<byte[], bool, RestoreSecretsDecision>? onSecretsWithDictInfo = null)
    {
        if (!IsSafeCloudBackupName(fileName))
            throw new InvalidOperationException("云端备份文件名无效。");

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

        var inspection = InspectBackup(zipBytes);
        BackupSecretsPayload? restoredSecrets = null;
        if (inspection.SecretsBlob is { } secretsBlob && (onSecretsWithDictInfo != null || onSecrets != null))
        {
            var decision = onSecretsWithDictInfo != null
                ? onSecretsWithDictInfo(secretsBlob, inspection.IncludesImportedDicts)
                : onSecrets!(secretsBlob);
            if (decision.Cancel) throw new OperationCanceledException();
            restoredSecrets = decision.Payload;
        }

        return await ImportToRealMachineAsync(zipBytes, progress, ct, restoredSecrets);
    }

    private static async Task<RestoreSummary> ImportToRealMachineAsync(
        byte[] zipBytes,
        IProgress<string>? progress,
        CancellationToken ct,
        BackupSecretsPayload? restoredSecrets = null)
    {
        progress?.Report("正在恢复配置并清空旧同步进度…");
        var dictPlan = AnalyzeRestoreDicts(zipBytes);
        var syncRoot = WebDavService.GetSyncRoot();
        Directory.CreateDirectory(syncRoot);
        var localSettings = AppSettingsService.Load();
        var undo = restoredSecrets != null ? BackupSecrets.CaptureUndo() : null;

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
                if (dictPlan.Mode == RestoreDictMode.ReplaceAll ||
                    (dictPlan.Mode == RestoreDictMode.RestoreLegacy && dictPlan.HasDictSources))
                {
                    await Task.Run(UserDictService.Rebuild, token);
                }
                await RimeProcessService.SyncAsync();
                await RimeProcessService.DeployOrThrowAsync();
            },
            ct,
            restoredSecrets: restoredSecrets,
            savePairing: pair => ClipboardSyncService.SetPairing(pair),
            saveWebDav: cfg =>
            {
                if (cfg != null) WebDavService.SaveConfig(cfg);
                else File.Delete(Paths.WebDavFile);
            },
            saveOneDrive: json =>
            {
                if (json == null || !OneDriveService.ImportTokenJson(json)) OneDriveService.Logout();
            },
            beforeSecrets: () => BackupSecrets.SaveUndo(undo!));
    }
}
