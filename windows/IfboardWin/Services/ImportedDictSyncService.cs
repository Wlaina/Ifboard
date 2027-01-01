using System.Globalization;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace IfboardWin.Services;

/// <summary>
/// Windows 端手动导入词库的云端双向增量同步（独立开关、独立命名空间 _imported_dicts_win、冲突保护）。
///
/// 跨平台差异说明：
/// - 安卓端（_imported_dicts）存储的是 Fcitx5 LibIME 编译后的二进制 .dict + 可选 .codes + 分类元数据；
/// - Windows 端（%LocalAppData%\Ifboard\dicts）存储的是 Rime 纯文本 .txt（拼音词）与 .codes（自定义编码），
///   停用时带 .off 后缀，且允许纯 .txt、纯 .codes 或两者并存。
/// - 安卓 .dict 二进制无法直接供 Windows Rime 使用，故绝不混写到 _imported_dicts，
///   使用独立命名空间 _imported_dicts_win 并校验 platform/format 与 UTF-8 文本有效性。
/// </summary>
public static partial class ImportedDictSyncService
{
    /// <summary>默认关闭，本地私有，不写入 AppSettings，不随设置同步或备份传播</summary>
    public const bool DefaultEnabled = false;

    /// <summary>独立 Windows 云端命名空间（以 _ 开头，避开 Rime 设备目录扫描，与安卓 _imported_dicts 隔离）</summary>
    public const string NamespaceDir = "_imported_dicts_win";
    public const string ManifestFile = "manifest.json";
    public const string BlobsDir = "blobs";
    public const string PlatformTag = "windows";
    public const string FormatTag = "rime-text-v1";
    public const int ManifestVersion = 1;

    /// <summary>硬限额：兼顾 Cloudflare 中转单文件 16 MB 限制、内存安全与防无限下载</summary>
    public const int MaxManifestBytes = 2 * 1024 * 1024;
    public const long MaxWordsFileBytes = 12L * 1024 * 1024;
    public const long MaxCodesFileBytes = 4L * 1024 * 1024;
    public const int MaxDictCount = 100;
    public const int MaxTombstoneCount = 500;
    public const long MaxTotalDownloadBytes = 64L * 1024 * 1024;
    public const long MaxTotalUploadBytes = 64L * 1024 * 1024;
    public const int MaxDownloadOpsPerSync = 80;
    public const int MaxBackupsPerDict = 3;

    private const string WordsExt = ".txt";
    private const string CodesExt = ".codes";
    private const string OffExt = ".off";
    private const string WordsOffExt = WordsExt + OffExt;
    private const string CodesOffExt = CodesExt + OffExt;

    private static readonly UTF8Encoding StrictUtf8 = new(encoderShouldEmitUTF8Identifier: false, throwOnInvalidBytes: true);
    private static readonly UTF8Encoding Utf8NoBom = new(encoderShouldEmitUTF8Identifier: false);
    private static readonly object PrefsLock = new();

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true
    };

    private static readonly HashSet<string> ReservedNames = new(StringComparer.OrdinalIgnoreCase)
    {
        "code_place",
        "ifb_dict_meta",
        "ifb_dict_meta.json",
        "ifb_dict_bundle",
        "ifb_dict_bundle.json",
        "manifest",
        "manifest.json",
        "blobs",
        "con", "prn", "aux", "nul",
        "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
        "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9"
    };

    private static readonly char[] InvalidWindowsFileNameChars = ['<', '>', ':', '"', '/', '\\', '|', '?', '*'];

    [GeneratedRegex("^[0-9a-f]{64}$", RegexOptions.CultureInvariant)]
    private static partial Regex Sha256Regex();

    [GeneratedRegex(@"^[0-9a-f]{64}\.bin$", RegexOptions.CultureInvariant)]
    private static partial Regex BlobNameRegex();

    // ---------------------------------------------------------------- 数据模型

    /// <summary>本机私有偏好（独立存放于 imported_dict_sync_prefs.json，绝不随同步和备份传播）</summary>
    public sealed class LocalPrefs
    {
        public int Version { get; set; } = 1;
        public bool Enabled { get; set; } = DefaultEnabled;
        public long LastSyncUnixMs { get; set; }
        public string? LastSyncVia { get; set; }
    }

    public sealed record Limits(
        int MaxManifestBytes = ImportedDictSyncService.MaxManifestBytes,
        long MaxWordsFileBytes = ImportedDictSyncService.MaxWordsFileBytes,
        long MaxCodesFileBytes = ImportedDictSyncService.MaxCodesFileBytes,
        int MaxDictCount = ImportedDictSyncService.MaxDictCount,
        int MaxTombstoneCount = ImportedDictSyncService.MaxTombstoneCount,
        long MaxTotalDownloadBytes = ImportedDictSyncService.MaxTotalDownloadBytes,
        long MaxTotalUploadBytes = ImportedDictSyncService.MaxTotalUploadBytes,
        int MaxDownloadOpsPerSync = ImportedDictSyncService.MaxDownloadOpsPerSync,
        int MaxBackupsPerDict = ImportedDictSyncService.MaxBackupsPerDict
    );

    public sealed record RemoteManifest(
        int Version = ManifestVersion,
        string Platform = PlatformTag,
        string Format = FormatTag,
        long UpdatedAtMs = 0L,
        Dictionary<string, RemoteDictEntry>? Dicts = null
    );

    public sealed record RemoteDictEntry(
        string Name = "",
        long Revision = 1L,
        bool Deleted = false,
        long DeletedAtMs = 0L,
        string DeletedBy = "",
        string WordsSha256 = "",
        long WordsSize = 0L,
        string WordsBlob = "",
        string CodesSha256 = "",
        long CodesSize = 0L,
        string CodesBlob = "",
        bool Enabled = true,
        long WordsUpdatedAtMs = 0L,
        long CodesUpdatedAtMs = 0L,
        long EnabledUpdatedAtMs = 0L,
        long UpdatedAtMs = 0L,
        string UpdatedBy = ""
    );

    public sealed record LocalState(
        int Version = 1,
        Dictionary<string, LocalDictRecord>? Dicts = null
    );

    public sealed record LocalDictRecord(
        string Name = "",
        long Revision = 0L,
        bool Deleted = false,
        long DeletedAtMs = 0L,
        string WordsSha256 = "",
        long WordsSize = 0L,
        long WordsMtimeMs = 0L,
        string CodesSha256 = "",
        long CodesSize = 0L,
        long CodesMtimeMs = 0L,
        bool Enabled = true,
        long UpdatedAtMs = 0L
    );

    public sealed record SyncResult(
        int Uploaded = 0,
        int Downloaded = 0,
        int Deleted = 0,
        int MetadataUpdated = 0,
        int BackedUp = 0,
        int Skipped = 0,
        bool ChangedLocal = false,
        bool NeedsEngineReload = false,
        IReadOnlyList<string>? Warnings = null,
        string Via = ""
    )
    {
        public IReadOnlyList<string> WarningList => Warnings ?? [];

        public string? WarningSummary() => WarningList.Count switch
        {
            0 => null,
            1 => WarningList[0],
            _ => $"{WarningList[0]}（另有 {WarningList.Count - 1} 项提示）"
        };

        public string FormatSummary(string? viaLabel = null)
        {
            var via = string.IsNullOrWhiteSpace(viaLabel) ? Via : viaLabel;
            var sb = new StringBuilder("导入词库已同步");
            if (!string.IsNullOrWhiteSpace(via)) sb.Append('（').Append(via).Append('）');
            sb.Append('：');
            var parts = new List<string>(4);
            if (Uploaded > 0) parts.Add($"上传 {Uploaded} 个");
            if (Downloaded > 0) parts.Add($"拉取 {Downloaded} 个");
            if (Deleted > 0) parts.Add($"删除 {Deleted} 个");
            if (MetadataUpdated > 0) parts.Add($"更新启停 {MetadataUpdated} 个");
            sb.Append(parts.Count == 0 ? "已是最新" : string.Join("，", parts));
            if (BackedUp > 0) sb.Append($"，保留冲突备份 {BackedUp} 份");
            if (Skipped > 0) sb.Append($"，跳过 {Skipped} 个");
            if (WarningSummary() is { } warn) sb.Append('；').Append(warn);
            return sb.ToString();
        }
    }

    internal sealed record LocalDictSnapshot(
        string Name,
        bool Enabled,
        string? WordsFile,
        long WordsSize,
        long WordsMtimeMs,
        string WordsSha256,
        string? CodesFile,
        long CodesSize,
        long CodesMtimeMs,
        string CodesSha256,
        bool HasDuplicateToggleFile = false,
        bool WordsOversized = false,
        bool CodesOversized = false,
        bool WordsBinaryRejected = false,
        bool CodesBinaryRejected = false
    )
    {
        public bool HasWords => WordsFile != null && WordsSize > 0L;
        public bool HasCodes => CodesFile != null && CodesSize > 0L;
        public bool IsEmpty => !HasWords && !HasCodes;
        public long LatestContentMtimeMs => Math.Max(HasWords ? WordsMtimeMs : 0L, HasCodes ? CodesMtimeMs : 0L);
        public long LatestFileMtimeMs => Math.Max(WordsMtimeMs, CodesMtimeMs);
    }

    // ---------------------------------------------------------------- 本机私有偏好读写（不随同步和备份传播）

    public static LocalPrefs LoadPrefs(string? prefsFile = null)
    {
        var path = prefsFile ?? Paths.ImportedDictSyncPrefsFile;
        lock (PrefsLock)
        {
            try
            {
                if (!File.Exists(path)) return new LocalPrefs();
                var text = File.ReadAllText(path, Encoding.UTF8);
                var parsed = JsonSerializer.Deserialize<LocalPrefs>(text, JsonOptions);
                return parsed ?? new LocalPrefs();
            }
            catch
            {
                // 偏好文件损坏时回退默认关闭，避免意外上传词库
                return new LocalPrefs();
            }
        }
    }

    public static void SavePrefs(LocalPrefs prefs, string? prefsFile = null)
    {
        var path = prefsFile ?? Paths.ImportedDictSyncPrefsFile;
        var json = JsonSerializer.Serialize(prefs, JsonOptions);
        lock (PrefsLock)
        {
            SafeFileReplacer.WriteTextAtomically(path, json);
        }
    }

    public static bool IsEnabled(string? prefsFile = null) => LoadPrefs(prefsFile).Enabled;

    public static void SetEnabled(bool enabled, string? prefsFile = null)
    {
        var path = prefsFile ?? Paths.ImportedDictSyncPrefsFile;
        lock (PrefsLock)
        {
            var prefs = LoadPrefs(path);
            prefs.Enabled = enabled;
            SavePrefs(prefs, path);
        }
    }

    public static long GetLastSyncUnixMs(string? prefsFile = null) => LoadPrefs(prefsFile).LastSyncUnixMs;

    public static string? GetLastSyncVia(string? prefsFile = null) => LoadPrefs(prefsFile).LastSyncVia;

    public static void RecordLastSync(string via, long timeMs = 0L, string? prefsFile = null)
    {
        var path = prefsFile ?? Paths.ImportedDictSyncPrefsFile;
        var ts = timeMs > 0L ? timeMs : DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        lock (PrefsLock)
        {
            var prefs = LoadPrefs(path);
            prefs.LastSyncUnixMs = ts;
            prefs.LastSyncVia = via;
            SavePrefs(prefs, path);
        }
    }

    // ---------------------------------------------------------------- 安全校验与基础工具

    public static bool IsValidDictName(string? name)
    {
        if (string.IsNullOrEmpty(name) || name.Length > 80) return false;
        if (!string.Equals(name, name.Trim(), StringComparison.Ordinal)) return false;
        if (name is "." or ".." || name.StartsWith('.') || name.EndsWith('.')) return false;
        if (name.Contains("..", StringComparison.Ordinal) || name.IndexOf('\0') >= 0) return false;
        if (name.IndexOfAny(InvalidWindowsFileNameChars) >= 0) return false;
        foreach (var ch in name)
        {
            if (char.IsControl(ch)) return false;
        }
        if (ReservedNames.Contains(name)) return false;
        // 阻断 Windows 保留设备名带点形式（如 CON.foo）
        var dotIdx = name.IndexOf('.');
        if (dotIdx > 0 && ReservedNames.Contains(name[..dotIdx])) return false;
        return true;
    }

    public static bool IsValidSha256(string? sha) => !string.IsNullOrEmpty(sha) && Sha256Regex().IsMatch(sha);

    public static bool IsValidBlobName(string? blob, string expectedSha256) =>
        !string.IsNullOrEmpty(blob) &&
        BlobNameRegex().IsMatch(blob) &&
        string.Equals(blob, $"{expectedSha256}.bin", StringComparison.Ordinal);

    /// <summary>校验 Windows 词库内容必须为合法 UTF-8 纯文本且不含 NUL，阻断 LibIME 等二进制混写</summary>
    public static bool IsValidTextContent(byte[] bytes)
    {
        if (bytes.Length == 0) return false;
        if (Array.IndexOf(bytes, (byte)0) >= 0) return false;
        try
        {
            _ = StrictUtf8.GetString(bytes);
            return true;
        }
        catch (DecoderFallbackException)
        {
            return false;
        }
    }

    /// <summary>严格校验目标文件必定位于 baseDir 直接子级且非符号链接，阻断路径穿越与链接逃逸</summary>
    internal static string? ResolveSafeChild(string baseDir, string fileName)
    {
        if (string.IsNullOrEmpty(fileName) || fileName is "." or "..") return null;
        if (fileName.Contains('/') || fileName.Contains('\\') || fileName.IndexOf('\0') >= 0) return null;
        if (fileName.IndexOfAny(InvalidWindowsFileNameChars) >= 0) return null;
        try
        {
            var baseFull = Path.GetFullPath(baseDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            var targetFull = Path.GetFullPath(Path.Combine(baseFull, fileName));
            var parentFull = Path.GetDirectoryName(targetFull)?.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            if (!string.Equals(parentFull, baseFull, StringComparison.OrdinalIgnoreCase))
                return null;
            if (File.Exists(targetFull) && (File.GetAttributes(targetFull) & FileAttributes.ReparsePoint) != 0)
                return null;
            return targetFull;
        }
        catch
        {
            return null;
        }
    }

    internal static string Sha256File(string filePath)
    {
        using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
        var hash = SHA256.HashData(fs);
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    internal static string FormatLimitMb(long bytes)
    {
        var mb = bytes / (1024.0 * 1024.0);
        if (mb >= 1.0 && bytes % (1024L * 1024L) == 0L)
            return $"{bytes / (1024L * 1024L)} MB";
        if (bytes >= 1024L * 1024L)
            return string.Create(CultureInfo.InvariantCulture, $"{mb:F1} MB");
        if (bytes >= 1024L)
            return $"{bytes / 1024L} KB";
        return $"{bytes} B";
    }

    internal static Dictionary<string, LocalDictRecord> LoadState(string stateFile)
    {
        var outMap = new Dictionary<string, LocalDictRecord>(StringComparer.Ordinal);
        if (!File.Exists(stateFile)) return outMap;
        try
        {
            var text = File.ReadAllText(stateFile, Encoding.UTF8);
            var parsed = JsonSerializer.Deserialize<LocalState>(text, JsonOptions);
            if (parsed?.Dicts != null)
            {
                foreach (var kv in parsed.Dicts)
                    outMap[kv.Key] = kv.Value;
            }
        }
        catch
        {
            // 状态文件损坏时从空基线安全重建（不删用户数据）
        }
        return outMap;
    }

    internal static void SaveState(string stateFile, Dictionary<string, LocalDictRecord> records)
    {
        var sorted = new Dictionary<string, LocalDictRecord>(StringComparer.Ordinal);
        foreach (var kv in records.OrderBy(k => k.Key, StringComparer.Ordinal))
            sorted[kv.Key] = kv.Value;
        var json = JsonSerializer.Serialize(new LocalState(1, sorted), JsonOptions);
        SettingsSyncEngine.WriteAtomically(stateFile, Utf8NoBom.GetBytes(json), 0L);
    }

    internal static RemoteManifest ParseManifest(byte[] bytes, int maxBytes)
    {
        if (bytes.Length > maxBytes)
            throw new InvalidOperationException($"云端导入词库清单过大（超过 {FormatLimitMb(maxBytes)}），已中止同步。");

        var text = Encoding.UTF8.GetString(bytes);
        if (text.Length > 0 && text[0] == '\uFEFF') text = text[1..];
        if (string.IsNullOrWhiteSpace(text))
            return new RemoteManifest(ManifestVersion, PlatformTag, FormatTag, 0L, new Dictionary<string, RemoteDictEntry>(StringComparer.Ordinal));

        try
        {
            using var doc = JsonDocument.Parse(text);
            var root = doc.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
                throw new InvalidOperationException("云端导入词库清单格式异常，已中止同步，未改动本机词库。");

            if (root.TryGetProperty("version", out var verEl) && verEl.TryGetInt32(out var ver) && ver != 0 && ver != ManifestVersion)
                throw new InvalidOperationException($"云端导入词库清单版本不受支持（v{ver}），已中止同步，未改动本机词库。");

            if (root.TryGetProperty("platform", out var platEl))
            {
                var plat = platEl.GetString();
                if (!string.IsNullOrWhiteSpace(plat) && !string.Equals(plat, PlatformTag, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidOperationException($"云端词库清单属于 {plat} 平台，与 Windows 文本格式不兼容，已中止同步。");
            }

            if (root.TryGetProperty("format", out var fmtEl))
            {
                var fmt = fmtEl.GetString();
                if (!string.IsNullOrWhiteSpace(fmt) && !string.Equals(fmt, FormatTag, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidOperationException($"云端词库格式（{fmt}）与 Windows 文本词库不兼容，已中止同步。");
            }

            // 防呆：如果远端清单包含安卓 LibIME 独有字段 dictSha256 / dictBlob 且没有 platform=windows，拒绝混读
            if (!root.TryGetProperty("platform", out _) &&
                root.TryGetProperty("dicts", out var dictsEl) &&
                dictsEl.ValueKind == JsonValueKind.Object)
            {
                foreach (var prop in dictsEl.EnumerateObject())
                {
                    if (prop.Value.ValueKind == JsonValueKind.Object &&
                        (prop.Value.TryGetProperty("dictSha256", out _) || prop.Value.TryGetProperty("dictBlob", out _)))
                    {
                        throw new InvalidOperationException("检测到安卓 LibIME 二进制词库清单，不可直接用于 Windows，已中止同步。");
                    }
                }
            }
        }
        catch (InvalidOperationException)
        {
            throw;
        }
        catch (Exception ex)
        {
            throw new InvalidOperationException("云端导入词库清单格式异常，已中止同步，未改动本机词库。", ex);
        }

        try
        {
            var parsed = JsonSerializer.Deserialize<RemoteManifest>(text, JsonOptions)
                ?? throw new InvalidOperationException("云端导入词库清单为空或无效。");
            var dictCopy = new Dictionary<string, RemoteDictEntry>(StringComparer.Ordinal);
            if (parsed.Dicts != null)
            {
                foreach (var kv in parsed.Dicts)
                    dictCopy[kv.Key] = kv.Value;
            }
            return parsed with { Dicts = dictCopy };
        }
        catch (InvalidOperationException)
        {
            throw;
        }
        catch (Exception ex)
        {
            throw new InvalidOperationException("云端导入词库清单格式异常，已中止同步，未改动本机词库。", ex);
        }
    }

    internal static byte[] SerializeManifest(RemoteManifest manifest)
    {
        var sorted = new Dictionary<string, RemoteDictEntry>(StringComparer.Ordinal);
        if (manifest.Dicts != null)
        {
            foreach (var kv in manifest.Dicts.OrderBy(k => k.Key, StringComparer.Ordinal))
                sorted[kv.Key] = kv.Value;
        }
        var outManifest = manifest with
        {
            Version = ManifestVersion,
            Platform = PlatformTag,
            Format = FormatTag,
            Dicts = sorted
        };
        return Utf8NoBom.GetBytes(JsonSerializer.Serialize(outManifest, JsonOptions));
    }

    internal static Dictionary<string, LocalDictSnapshot> ScanLocalDicts(
        string dictDir,
        Limits limits,
        List<string> warnings)
    {
        if (!Directory.Exists(dictDir))
            throw new InvalidOperationException("无法访问本机词库目录。");

        var files = Directory.GetFiles(dictDir);
        var wordsGrouped = new Dictionary<string, List<(string Path, bool Enabled)>>(StringComparer.OrdinalIgnoreCase);
        var codesGrouped = new Dictionary<string, List<(string Path, bool Enabled)>>(StringComparer.OrdinalIgnoreCase);
        var canonicalNameByLower = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);

        foreach (var filePath in files)
        {
            try
            {
                if ((File.GetAttributes(filePath) & FileAttributes.ReparsePoint) != 0)
                {
                    warnings.Add($"跳过符号链接文件「{Path.GetFileName(filePath)}」");
                    continue;
                }
            }
            catch
            {
                continue;
            }

            var fn = Path.GetFileName(filePath);
            string? name = null;
            bool isWords = false;
            bool enabled = true;

            if (fn.EndsWith(WordsOffExt, StringComparison.OrdinalIgnoreCase))
            {
                name = fn[..^WordsOffExt.Length];
                isWords = true;
                enabled = false;
            }
            else if (fn.EndsWith(WordsExt, StringComparison.OrdinalIgnoreCase))
            {
                name = fn[..^WordsExt.Length];
                isWords = true;
                enabled = true;
            }
            else if (fn.EndsWith(CodesOffExt, StringComparison.OrdinalIgnoreCase))
            {
                name = fn[..^CodesOffExt.Length];
                isWords = false;
                enabled = false;
            }
            else if (fn.EndsWith(CodesExt, StringComparison.OrdinalIgnoreCase))
            {
                name = fn[..^CodesExt.Length];
                isWords = false;
                enabled = true;
            }

            if (name == null) continue;
            if (!IsValidDictName(name))
            {
                warnings.Add($"跳过非法名称的本机词库「{name}」");
                continue;
            }

            if (!canonicalNameByLower.TryGetValue(name, out var canonical))
            {
                canonical = name;
                canonicalNameByLower[name] = canonical;
            }
            else if (!string.Equals(canonical, name, StringComparison.Ordinal))
            {
                warnings.Add($"跳过本机词库「{name}」：与「{canonical}」仅大小写不同，避免冲突");
                continue;
            }

            var bucket = isWords ? wordsGrouped : codesGrouped;
            if (!bucket.TryGetValue(canonical, out var list))
            {
                list = [];
                bucket[canonical] = list;
            }
            list.Add((filePath, enabled));
        }

        var allNames = wordsGrouped.Keys.Union(codesGrouped.Keys, StringComparer.Ordinal)
            .OrderBy(n => n, StringComparer.Ordinal)
            .ToList();

        var outMap = new Dictionary<string, LocalDictSnapshot>(StringComparer.Ordinal);
        foreach (var name in allNames)
        {
            wordsGrouped.TryGetValue(name, out var wordCandidates);
            codesGrouped.TryGetValue(name, out var codeCandidates);

            static (string Path, bool Enabled)? PickBest(List<(string Path, bool Enabled)>? list)
            {
                if (list == null || list.Count == 0) return null;
                return list
                    .OrderByDescending(c => new FileInfo(c.Path).Length > 0L)
                    .ThenByDescending(c => c.Enabled)
                    .ThenByDescending(c => File.GetLastWriteTimeUtc(c.Path))
                    .First();
            }

            var chosenWord = PickBest(wordCandidates);
            var chosenCode = PickBest(codeCandidates);

            var hasDupToggle = (wordCandidates?.Count ?? 0) > 1 ||
                               (codeCandidates?.Count ?? 0) > 1 ||
                               (chosenWord != null && chosenCode != null && chosenWord.Value.Enabled != chosenCode.Value.Enabled);

            // 与 UserDictService.List 一致：任一文件启用则视为启用，优先依据 .txt
            var enabled = chosenWord?.Enabled ?? chosenCode?.Enabled ?? true;
            if (chosenWord != null && chosenCode != null && chosenWord.Value.Enabled != chosenCode.Value.Enabled)
                enabled = chosenWord.Value.Enabled || chosenCode.Value.Enabled;

            string? wordsPath = chosenWord?.Path;
            long wordsSize = 0L;
            long wordsMtime = 0L;
            string wordsSha = "";
            bool wordsOversized = false;
            bool wordsBinaryRejected = false;
            if (wordsPath != null)
            {
                var fi = new FileInfo(wordsPath);
                wordsSize = fi.Length;
                wordsMtime = new DateTimeOffset(fi.LastWriteTimeUtc).ToUnixTimeMilliseconds();
                wordsOversized = wordsSize > limits.MaxWordsFileBytes;
                if (wordsSize > 0L && !wordsOversized)
                {
                    var bytes = File.ReadAllBytes(wordsPath);
                    if (!IsValidTextContent(bytes))
                        wordsBinaryRejected = true;
                    else
                        wordsSha = SettingsSyncEngine.Sha256Hex(bytes);
                }
            }

            string? codesPath = chosenCode?.Path;
            long codesSize = 0L;
            long codesMtime = 0L;
            string codesSha = "";
            bool codesOversized = false;
            bool codesBinaryRejected = false;
            if (codesPath != null)
            {
                var fi = new FileInfo(codesPath);
                codesSize = fi.Length;
                codesMtime = new DateTimeOffset(fi.LastWriteTimeUtc).ToUnixTimeMilliseconds();
                codesOversized = codesSize > limits.MaxCodesFileBytes;
                if (codesSize > 0L && !codesOversized)
                {
                    var bytes = File.ReadAllBytes(codesPath);
                    if (!IsValidTextContent(bytes))
                        codesBinaryRejected = true;
                    else
                        codesSha = SettingsSyncEngine.Sha256Hex(bytes);
                }
            }

            outMap[name] = new LocalDictSnapshot(
                Name: name,
                Enabled: enabled,
                WordsFile: wordsPath,
                WordsSize: wordsSize,
                WordsMtimeMs: wordsMtime,
                WordsSha256: wordsSha,
                CodesFile: codesPath,
                CodesSize: codesSize,
                CodesMtimeMs: codesMtime,
                CodesSha256: codesSha,
                HasDuplicateToggleFile: hasDupToggle,
                WordsOversized: wordsOversized,
                CodesOversized: codesOversized,
                WordsBinaryRejected: wordsBinaryRejected,
                CodesBinaryRejected: codesBinaryRejected);
        }

        return outMap;
    }

    // ---------------------------------------------------------------- 核心双向增量同步入口（可纯单元测试）

    public static async Task<SyncResult> SyncAsync(
        string dictDir,
        string stateFile,
        string backupDir,
        SettingsSyncEngine.IRemoteStore store,
        string deviceId,
        CancellationToken ct = default,
        long? nowMs = null,
        Limits? limits = null,
        SettingsSyncEngine.ConflictStrategy strategy = SettingsSyncEngine.ConflictStrategy.Default)
    {
        var effNowMs = nowMs ?? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var effLimits = limits ?? new Limits();

        // 整个目录丢失或首次创建时，不能把空扫描误判成用户逐个删除
        var hadDirectory = Directory.Exists(dictDir);
        if (!hadDirectory)
        {
            Directory.CreateDirectory(dictDir);
            if (File.Exists(stateFile))
                File.Delete(stateFile);
        }

        var warnings = new List<string>();
        const string rootDir = NamespaceDir;
        const string blobsDir = NamespaceDir + "/" + BlobsDir;
        const string manifestPath = NamespaceDir + "/" + ManifestFile;

        var remoteManifestBlob = await store.GetWithMetaAsync(manifestPath, ct);
        var remoteManifest = remoteManifestBlob != null
            ? ParseManifest(remoteManifestBlob.Bytes, effLimits.MaxManifestBytes)
            : new RemoteManifest(ManifestVersion, PlatformTag, FormatTag, 0L, new Dictionary<string, RemoteDictEntry>(StringComparer.Ordinal));

        var state = LoadState(stateFile);
        var localMap = ScanLocalDicts(dictDir, effLimits, warnings);

        var remoteDictsRaw = remoteManifest.Dicts ?? new Dictionary<string, RemoteDictEntry>(StringComparer.Ordinal);
        if (localMap.Count == 0 && remoteDictsRaw.Count == 0 && state.Count == 0)
            return new SyncResult(Warnings: warnings);

        var nextRemoteDicts = new Dictionary<string, RemoteDictEntry>(StringComparer.Ordinal);
        var oldReferencedBlobs = CollectReferencedBlobs(remoteDictsRaw.Values);
        var sanitizedRemote = new Dictionary<string, RemoteDictEntry>(StringComparer.Ordinal);

        // 校验远端清单中的每一项（阻断非法词库名、空存活条目与非法 blob 路径）
        foreach (var (rawKey, entry) in remoteDictsRaw)
        {
            var name = string.IsNullOrWhiteSpace(entry.Name) ? rawKey : entry.Name;
            if (!string.Equals(rawKey, name, StringComparison.Ordinal) || !IsValidDictName(name))
            {
                warnings.Add($"忽略云端非法名称词库「{rawKey}」");
                continue;
            }
            if (!entry.Deleted)
            {
                var hasWords = !string.IsNullOrEmpty(entry.WordsSha256);
                var hasCodes = !string.IsNullOrEmpty(entry.CodesSha256);
                if (!hasWords && !hasCodes)
                {
                    warnings.Add($"忽略云端空内容词库「{name}」");
                    continue;
                }
                if (hasWords && (!IsValidSha256(entry.WordsSha256) || !IsValidBlobName(entry.WordsBlob, entry.WordsSha256) || entry.WordsSize <= 0L))
                {
                    warnings.Add($"忽略云端损坏词库「{name}」");
                    continue;
                }
                if (hasCodes && (!IsValidSha256(entry.CodesSha256) || !IsValidBlobName(entry.CodesBlob, entry.CodesSha256) || entry.CodesSize <= 0L))
                {
                    warnings.Add($"忽略云端编码信息异常的词库「{name}」");
                    continue;
                }
            }

            var cleaned = entry with { Name = name };
            sanitizedRemote[name] = cleaned;
            nextRemoteDicts[name] = cleaned;
        }

        var allNames = localMap.Keys
            .Union(sanitizedRemote.Keys, StringComparer.Ordinal)
            .Union(state.Keys, StringComparer.Ordinal)
            .OrderBy(n => n, StringComparer.Ordinal)
            .ToList();

        var localLowerToName = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var k in localMap.Keys)
            localLowerToName[k] = k;
        var acceptedLowerNames = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        int uploaded = 0, downloaded = 0, deleted = 0, metadataUpdated = 0, backedUp = 0, skipped = 0;
        bool changedLocal = false, needsEngineReload = false, stateDirty = false, manifestDirty = false, dirsPrepared = false;
        var pendingManifestState = new Dictionary<string, LocalDictRecord>(StringComparer.Ordinal);

        long downloadedBytes = 0L, uploadedBytes = 0L;
        int downloadOps = 0, liveProcessedCount = 0;
        var downloadedBlobCache = new Dictionary<string, byte[]>(StringComparer.Ordinal);
        var uploadedBlobsThisRound = new HashSet<string>(StringComparer.Ordinal);
        var cloud = store as CloudStore;

        async Task EnsureRemoteDirsAsync()
        {
            if (dirsPrepared) return;
            await store.EnsureDirAsync(rootDir, ct);
            await store.EnsureDirAsync(blobsDir, ct);
            dirsPrepared = true;
        }

        async Task<string?> UploadBlobIfNeededAsync(string sha256, string filePath, string label, long maxFileBytes)
        {
            var fi = new FileInfo(filePath);
            var size = fi.Length;
            if (size <= 0L)
            {
                warnings.Add($"跳过空文件「{label}」，防止覆盖同名词库");
                return null;
            }
            if (size > maxFileBytes)
            {
                warnings.Add($"「{label}」超过单文件上限（{FormatLimitMb(maxFileBytes)}），已跳过");
                return null;
            }
            var blobName = $"{sha256}.bin";
            var remotePath = $"{blobsDir}/{blobName}";
            if (uploadedBlobsThisRound.Contains(blobName) ||
                oldReferencedBlobs.Contains(blobName) ||
                (cloud != null && (await cloud.EntryAsync(remotePath, ct))?.Sha256 == sha256))
            {
                uploadedBlobsThisRound.Add(blobName);
                return blobName;
            }
            if (uploadedBytes + size > effLimits.MaxTotalUploadBytes)
            {
                warnings.Add($"单次同步上传流量已达上限（{FormatLimitMb(effLimits.MaxTotalUploadBytes)}），「{label}」将在下次同步继续");
                return null;
            }
            var bytes = await File.ReadAllBytesAsync(filePath, ct);
            if (bytes.Length == 0 || !IsValidTextContent(bytes) || SettingsSyncEngine.Sha256Hex(bytes) != sha256)
            {
                warnings.Add($"「{label}」在读取期间发生变化或格式无效，已跳过本次上传");
                return null;
            }
            await EnsureRemoteDirsAsync();
            await store.PutAsync(remotePath, bytes, "application/octet-stream", ct);
            uploadedBytes += bytes.Length;
            uploadedBlobsThisRound.Add(blobName);
            return blobName;
        }

        async Task<byte[]?> DownloadBlobCheckedAsync(
            string blobName,
            string expectedSha256,
            long expectedSize,
            long maxFileBytes,
            string label)
        {
            if (!IsValidSha256(expectedSha256) || !IsValidBlobName(blobName, expectedSha256))
            {
                warnings.Add($"「{label}」远端路径校验失败，已跳过");
                return null;
            }
            if (expectedSize <= 0L)
            {
                warnings.Add($"「{label}」远端文件为空，已拒绝下载");
                return null;
            }
            if (expectedSize > maxFileBytes)
            {
                warnings.Add($"「{label}」超过单文件上限（{FormatLimitMb(maxFileBytes)}），已跳过");
                return null;
            }
            if (downloadedBlobCache.TryGetValue(blobName, out var cached))
                return cached;
            if (downloadOps >= effLimits.MaxDownloadOpsPerSync)
            {
                warnings.Add($"单次同步下载次数已达上限（{effLimits.MaxDownloadOpsPerSync} 次），「{label}」将在下次同步继续");
                return null;
            }
            if (downloadedBytes + expectedSize > effLimits.MaxTotalDownloadBytes)
            {
                warnings.Add($"单次同步下载流量已达上限（{FormatLimitMb(effLimits.MaxTotalDownloadBytes)}），「{label}」将在下次同步继续");
                return null;
            }

            downloadOps++;
            var blob = await store.GetWithMetaAsync($"{blobsDir}/{blobName}", ct);
            if (blob == null || blob.Bytes.Length == 0)
            {
                warnings.Add($"「{label}」云端数据缺失或为空，已保留本机状态");
                return null;
            }
            if (blob.Bytes.Length > maxFileBytes)
            {
                warnings.Add($"「{label}」实际大小超过单文件上限（{FormatLimitMb(maxFileBytes)}），已拒绝写入");
                return null;
            }
            if (downloadedBytes + blob.Bytes.Length > effLimits.MaxTotalDownloadBytes)
            {
                warnings.Add($"单次同步下载流量已达上限（{FormatLimitMb(effLimits.MaxTotalDownloadBytes)}），「{label}」将在下次同步继续");
                return null;
            }
            if (blob.Bytes.Length != expectedSize)
            {
                warnings.Add($"「{label}」大小校验不一致，已拒绝写入");
                return null;
            }
            if (SettingsSyncEngine.Sha256Hex(blob.Bytes) != expectedSha256)
            {
                warnings.Add($"「{label}」完整性校验失败（哈希不匹配），已拒绝写入");
                return null;
            }
            if (!IsValidTextContent(blob.Bytes))
            {
                warnings.Add($"「{label}」不是有效的 Windows 文本词库（疑似二进制或损坏），已拒绝写入");
                return null;
            }

            downloadedBytes += blob.Bytes.Length;
            downloadedBlobCache[blobName] = blob.Bytes;
            return blob.Bytes;
        }

        void CleanupDuplicateToggles(string name, bool enabled)
        {
            var wordsOff = ResolveSafeChild(dictDir, name + (enabled ? WordsOffExt : WordsExt));
            var codesOff = ResolveSafeChild(dictDir, name + (enabled ? CodesOffExt : CodesExt));
            if (wordsOff != null && File.Exists(wordsOff))
            {
                var wordsOn = ResolveSafeChild(dictDir, name + (enabled ? WordsExt : WordsOffExt));
                if (wordsOn != null && File.Exists(wordsOn))
                    File.Delete(wordsOff);
            }
            if (codesOff != null && File.Exists(codesOff))
            {
                var codesOn = ResolveSafeChild(dictDir, name + (enabled ? CodesExt : CodesOffExt));
                if (codesOn != null && File.Exists(codesOn))
                    File.Delete(codesOff);
            }
        }

        (string? WordsPath, string? CodesPath)? ApplyLocalWrite(
            string name,
            byte[]? wordsBytes,
            bool removeWords,
            byte[]? codesBytes,
            bool removeCodes,
            bool targetEnabled,
            bool backupLocalFirst,
            LocalDictSnapshot? existingLocal)
        {
            var wordsOn = ResolveSafeChild(dictDir, name + WordsExt);
            var wordsOff = ResolveSafeChild(dictDir, name + WordsOffExt);
            var codesOn = ResolveSafeChild(dictDir, name + CodesExt);
            var codesOff = ResolveSafeChild(dictDir, name + CodesOffExt);
            if (wordsOn == null || wordsOff == null || codesOn == null || codesOff == null)
            {
                warnings.Add($"「{name}」本机路径校验失败，已拒绝写入");
                return null;
            }

            if (backupLocalFirst && existingLocal != null && !existingLocal.IsEmpty)
            {
                if (!BackupLocalDict(backupDir, name, existingLocal, effNowMs, effLimits.MaxBackupsPerDict))
                {
                    warnings.Add($"「{name}」备份失败，已跳过覆盖");
                    return null;
                }
                backedUp++;
            }

            string? ApplyPart(string activePath, string inactivePath, byte[]? newBytes, bool remove, string? existingPath)
            {
                if (newBytes != null)
                {
                    if (newBytes.Length == 0)
                    {
                        warnings.Add($"拒绝用空内容覆写词库「{name}」");
                        return null;
                    }
                    WriteAtomicallySafe(dictDir, activePath, newBytes);
                    if (File.Exists(inactivePath)) File.Delete(inactivePath);
                    return activePath;
                }
                if (remove)
                {
                    if (File.Exists(activePath)) File.Delete(activePath);
                    if (File.Exists(inactivePath)) File.Delete(inactivePath);
                    return null;
                }
                var src = existingPath != null && File.Exists(existingPath) ? existingPath
                    : File.Exists(activePath) ? activePath
                    : File.Exists(inactivePath) ? inactivePath
                    : null;
                if (src == null || !File.Exists(src))
                    return null;
                if (!string.Equals(src, activePath, StringComparison.OrdinalIgnoreCase))
                {
                    File.Move(src, activePath, overwrite: true);
                }
                if (File.Exists(inactivePath)) File.Delete(inactivePath);
                return activePath;
            }

            var finalWords = ApplyPart(targetEnabled ? wordsOn : wordsOff, targetEnabled ? wordsOff : wordsOn, wordsBytes, removeWords, existingLocal?.WordsFile);
            var finalCodes = ApplyPart(targetEnabled ? codesOn : codesOff, targetEnabled ? codesOff : codesOn, codesBytes, removeCodes, existingLocal?.CodesFile);
            if (finalWords == null && finalCodes == null)
            {
                warnings.Add($"词库「{name}」写入后无有效内容，已中止该条目");
                return null;
            }
            return (finalWords, finalCodes);
        }

        bool DeleteLocalDict(string name, LocalDictSnapshot? existingLocal, bool backupBeforeDelete)
        {
            var wordsOn = ResolveSafeChild(dictDir, name + WordsExt);
            var wordsOff = ResolveSafeChild(dictDir, name + WordsOffExt);
            var codesOn = ResolveSafeChild(dictDir, name + CodesExt);
            var codesOff = ResolveSafeChild(dictDir, name + CodesOffExt);
            if (wordsOn == null || wordsOff == null || codesOn == null || codesOff == null)
            {
                warnings.Add($"「{name}」路径校验失败，跳过本机删除");
                return false;
            }

            if (backupBeforeDelete && existingLocal != null && !existingLocal.IsEmpty)
            {
                if (!BackupLocalDict(backupDir, name, existingLocal, effNowMs, effLimits.MaxBackupsPerDict))
                {
                    warnings.Add($"「{name}」备份失败，已跳过删除");
                    return false;
                }
                backedUp++;
            }

            var removedAny = false;
            foreach (var p in new[] { wordsOn, wordsOff, codesOn, codesOff })
            {
                if (File.Exists(p))
                {
                    File.Delete(p);
                    removedAny = true;
                }
            }
            return removedAny || existingLocal != null;
        }

        try
        {
            foreach (var name in allNames)
            {
                ct.ThrowIfCancellationRequested();
                localMap.TryGetValue(name, out var local);
                sanitizedRemote.TryGetValue(name, out var remote);
                state.TryGetValue(name, out var baseRec);

                var localLive = local != null && !local.IsEmpty;
                var remoteLive = remote != null && !remote.Deleted;
                var remoteTombstone = remote != null && remote.Deleted;
                var baseLive = baseRec != null && !baseRec.Deleted;
                var baseTombstone = baseRec != null && baseRec.Deleted;

                // 跳过本机超限或非文本二进制文件
                if (local != null && local.WordsOversized)
                {
                    warnings.Add($"本机词库「{name}」超过单文件上限（{FormatLimitMb(effLimits.MaxWordsFileBytes)}），已跳过同步");
                    skipped++;
                    continue;
                }
                if (local != null && local.CodesOversized)
                {
                    warnings.Add($"本机词库「{name}」自定义编码超过上限（{FormatLimitMb(effLimits.MaxCodesFileBytes)}），已跳过同步");
                    skipped++;
                    continue;
                }
                if (local != null && (local.WordsBinaryRejected || local.CodesBinaryRejected))
                {
                    warnings.Add($"本机词库「{name}」包含非 UTF-8 二进制内容，已跳过同步以防污染云端");
                    skipped++;
                    continue;
                }
                if (local != null && local.IsEmpty && !remoteLive)
                {
                    warnings.Add($"本机词库「{name}」为空文件，已跳过同步以防清空同名词库");
                    skipped++;
                    continue;
                }

                // 活跃词库数量与大小写冲突保护
                if (localLive || remoteLive)
                {
                    if (local == null && localLowerToName.TryGetValue(name, out var collisionLocal) &&
                        !string.Equals(collisionLocal, name, StringComparison.Ordinal))
                    {
                        warnings.Add($"跳过云端词库「{name}」：与本机「{collisionLocal}」仅大小写不同，避免覆盖");
                        skipped++;
                        continue;
                    }
                    if (!acceptedLowerNames.Add(name))
                    {
                        warnings.Add($"跳过词库「{name}」：与其他词库仅大小写不同，避免冲突");
                        skipped++;
                        continue;
                    }
                    if (liveProcessedCount >= effLimits.MaxDictCount)
                    {
                        warnings.Add($"词库数量超过单次同步上限（{effLimits.MaxDictCount} 个），已跳过「{name}」");
                        skipped++;
                        continue;
                    }
                    liveProcessedCount++;
                }

                if (localLive && remote == null)
                {
                    // 情况 A：本机存活，远端不存在 -> 上传
                    var d = local!;
                    var wordsBlob = "";
                    if (d.HasWords)
                    {
                        var b = await UploadBlobIfNeededAsync(d.WordsSha256, d.WordsFile!, name, effLimits.MaxWordsFileBytes);
                        if (b == null) { skipped++; continue; }
                        wordsBlob = b;
                    }
                    var codesBlob = "";
                    if (d.HasCodes)
                    {
                        var b = await UploadBlobIfNeededAsync(d.CodesSha256, d.CodesFile!, $"{name}(编码)", effLimits.MaxCodesFileBytes);
                        if (b == null) { skipped++; continue; }
                        codesBlob = b;
                    }
                    var rev = (baseRec?.Revision ?? 0L) + 1L;
                    nextRemoteDicts[name] = new RemoteDictEntry(
                        Name: name,
                        Revision: rev,
                        Deleted: false,
                        WordsSha256: d.HasWords ? d.WordsSha256 : "",
                        WordsSize: d.HasWords ? d.WordsSize : 0L,
                        WordsBlob: wordsBlob,
                        CodesSha256: d.HasCodes ? d.CodesSha256 : "",
                        CodesSize: d.HasCodes ? d.CodesSize : 0L,
                        CodesBlob: codesBlob,
                        Enabled: d.Enabled,
                        WordsUpdatedAtMs: d.HasWords && d.WordsMtimeMs > 0L ? d.WordsMtimeMs : effNowMs,
                        CodesUpdatedAtMs: d.HasCodes && d.CodesMtimeMs > 0L ? d.CodesMtimeMs : effNowMs,
                        EnabledUpdatedAtMs: d.LatestFileMtimeMs > 0L ? d.LatestFileMtimeMs : effNowMs,
                        UpdatedAtMs: effNowMs,
                        UpdatedBy: deviceId);
                    manifestDirty = true;
                    if (d.HasDuplicateToggleFile) CleanupDuplicateToggles(name, d.Enabled);
                    pendingManifestState[name] = RecordFromLocal(d, rev, effNowMs);
                    uploaded++;
                }
                else if (!localLive && remoteLive)
                {
                    // 情况 B：本机不存在（或 0 字节损坏空文件），远端存活
                    var r = remote!;
                    var localCorruptedEmpty = local != null && local.IsEmpty;
                    var remoteChanged = baseLive && IsRemoteChanged(r, baseRec!);

                    if (baseLive && !localCorruptedEmpty && !remoteChanged && strategy != SettingsSyncEngine.ConflictStrategy.PreferRemote)
                    {
                        // 本机曾同步过且远端未改动，现在本机已删除 -> 写入墓碑防止其他设备复活
                        var rev = Math.Max(r.Revision, baseRec!.Revision) + 1L;
                        nextRemoteDicts[name] = new RemoteDictEntry(
                            Name: name,
                            Revision: rev,
                            Deleted: true,
                            DeletedAtMs: effNowMs,
                            DeletedBy: deviceId,
                            WordsSha256: r.WordsSha256,
                            CodesSha256: r.CodesSha256,
                            UpdatedAtMs: effNowMs,
                            UpdatedBy: deviceId);
                        manifestDirty = true;
                        pendingManifestState[name] = new LocalDictRecord(
                            Name: name,
                            Revision: rev,
                            Deleted: true,
                            DeletedAtMs: effNowMs,
                            WordsSha256: r.WordsSha256,
                            CodesSha256: r.CodesSha256,
                            UpdatedAtMs: effNowMs);
                        deleted++;
                    }
                    else
                    {
                        // 远端新增、本机为空文件、或远端在本机删除后有新更新（优先保留用户数据）-> 下载
                        if (localCorruptedEmpty)
                            warnings.Add($"本机词库「{name}」为空文件，已从云端恢复");

                        byte[]? wordsBytes = null;
                        if (!string.IsNullOrEmpty(r.WordsSha256))
                        {
                            wordsBytes = await DownloadBlobCheckedAsync(r.WordsBlob, r.WordsSha256, r.WordsSize, effLimits.MaxWordsFileBytes, name);
                            if (wordsBytes == null) { skipped++; continue; }
                        }
                        byte[]? codesBytes = null;
                        if (!string.IsNullOrEmpty(r.CodesSha256))
                        {
                            codesBytes = await DownloadBlobCheckedAsync(r.CodesBlob, r.CodesSha256, r.CodesSize, effLimits.MaxCodesFileBytes, $"{name}(编码)");
                            if (codesBytes == null) { skipped++; continue; }
                        }

                        var written = ApplyLocalWrite(
                            name: name,
                            wordsBytes: wordsBytes,
                            removeWords: wordsBytes == null,
                            codesBytes: codesBytes,
                            removeCodes: codesBytes == null,
                            targetEnabled: r.Enabled,
                            backupLocalFirst: false,
                            existingLocal: local);
                        if (written == null) { skipped++; continue; }

                        var (wPath, cPath) = written.Value;
                        state[name] = new LocalDictRecord(
                            Name: name,
                            Revision: r.Revision,
                            Deleted: false,
                            WordsSha256: r.WordsSha256,
                            WordsSize: wordsBytes?.Length ?? 0L,
                            WordsMtimeMs: wPath != null ? FileMtimeMs(wPath) : 0L,
                            CodesSha256: r.CodesSha256,
                            CodesSize: codesBytes?.Length ?? 0L,
                            CodesMtimeMs: cPath != null ? FileMtimeMs(cPath) : 0L,
                            Enabled: r.Enabled,
                            UpdatedAtMs: r.UpdatedAtMs);
                        stateDirty = true;
                        changedLocal = true;
                        needsEngineReload = true;
                        downloaded++;
                    }
                }
                else if (localLive && remoteTombstone)
                {
                    // 情况 C：远端为墓碑，本机存活
                    var d = local!;
                    var r = remote!;
                    var localModifiedSinceBase = baseLive && IsLocalChanged(d, baseRec!);
                    var sameAsTombstone = string.Equals(d.WordsSha256, r.WordsSha256, StringComparison.Ordinal) &&
                                          string.Equals(d.CodesSha256, r.CodesSha256, StringComparison.Ordinal);

                    var shouldResurrect = strategy == SettingsSyncEngine.ConflictStrategy.PreferLocal
                        || baseTombstone
                        || (baseLive && localModifiedSinceBase && d.LatestContentMtimeMs > r.DeletedAtMs)
                        || (baseRec == null && (!sameAsTombstone || d.LatestContentMtimeMs > r.DeletedAtMs));

                    if (shouldResurrect && strategy != SettingsSyncEngine.ConflictStrategy.PreferRemote)
                    {
                        var wordsBlob = "";
                        if (d.HasWords)
                        {
                            var b = await UploadBlobIfNeededAsync(d.WordsSha256, d.WordsFile!, name, effLimits.MaxWordsFileBytes);
                            if (b == null) { skipped++; continue; }
                            wordsBlob = b;
                        }
                        var codesBlob = "";
                        if (d.HasCodes)
                        {
                            var b = await UploadBlobIfNeededAsync(d.CodesSha256, d.CodesFile!, $"{name}(编码)", effLimits.MaxCodesFileBytes);
                            if (b == null) { skipped++; continue; }
                            codesBlob = b;
                        }
                        var rev = Math.Max(r.Revision, baseRec?.Revision ?? 0L) + 1L;
                        nextRemoteDicts[name] = new RemoteDictEntry(
                            Name: name,
                            Revision: rev,
                            Deleted: false,
                            WordsSha256: d.HasWords ? d.WordsSha256 : "",
                            WordsSize: d.HasWords ? d.WordsSize : 0L,
                            WordsBlob: wordsBlob,
                            CodesSha256: d.HasCodes ? d.CodesSha256 : "",
                            CodesSize: d.HasCodes ? d.CodesSize : 0L,
                            CodesBlob: codesBlob,
                            Enabled: d.Enabled,
                            WordsUpdatedAtMs: d.HasWords && d.WordsMtimeMs > 0L ? d.WordsMtimeMs : effNowMs,
                            CodesUpdatedAtMs: d.HasCodes && d.CodesMtimeMs > 0L ? d.CodesMtimeMs : effNowMs,
                            EnabledUpdatedAtMs: d.LatestFileMtimeMs > 0L ? d.LatestFileMtimeMs : effNowMs,
                            UpdatedAtMs: effNowMs,
                            UpdatedBy: deviceId);
                        manifestDirty = true;
                        pendingManifestState[name] = RecordFromLocal(d, rev, effNowMs);
                        uploaded++;
                    }
                    else if (baseLive || strategy == SettingsSyncEngine.ConflictStrategy.PreferRemote)
                    {
                        // 跟随远端墓碑删除本机前，先留一份本地备份兜底（优先保留用户数据）
                        if (!DeleteLocalDict(name, d, backupBeforeDelete: true))
                        {
                            skipped++;
                            continue;
                        }
                        changedLocal = true;
                        needsEngineReload = true;
                        deleted++;
                        state[name] = new LocalDictRecord(
                            Name: name,
                            Revision: r.Revision,
                            Deleted: true,
                            DeletedAtMs: r.DeletedAtMs,
                            WordsSha256: r.WordsSha256,
                            CodesSha256: r.CodesSha256,
                            UpdatedAtMs: r.UpdatedAtMs);
                        stateDirty = true;
                    }
                    else
                    {
                        // 从未同步过但持有与墓碑同哈希旧副本：不复活也不强删本机
                        warnings.Add($"词库「{name}」已在其他设备删除，已跳过上传以防复活");
                        skipped++;
                    }
                }
                else if (!localLive && remoteTombstone)
                {
                    // 情况 D：本机不存在，远端为墓碑 -> 稳态记录墓碑
                    var r = remote!;
                    var rec = new LocalDictRecord(
                        Name: name,
                        Revision: r.Revision,
                        Deleted: true,
                        DeletedAtMs: r.DeletedAtMs,
                        WordsSha256: r.WordsSha256,
                        CodesSha256: r.CodesSha256,
                        UpdatedAtMs: r.UpdatedAtMs);
                    if (!Equals(state.GetValueOrDefault(name), rec))
                    {
                        state[name] = rec;
                        stateDirty = true;
                    }
                }
                else if (localLive && remoteLive)
                {
                    // 情况 E：本机与远端均存活 -> 字段级三方双向增量合并 + 冲突保护
                    var d = local!;
                    var r = remote!;

                    var localWordsSha = d.HasWords ? d.WordsSha256 : "";
                    var localCodesSha = d.HasCodes ? d.CodesSha256 : "";
                    var sameWords = string.Equals(localWordsSha, r.WordsSha256, StringComparison.Ordinal);
                    var sameCodes = string.Equals(localCodesSha, r.CodesSha256, StringComparison.Ordinal);
                    var sameEnabled = d.Enabled == r.Enabled;

                    if (sameWords && sameCodes && sameEnabled)
                    {
                        if (d.HasDuplicateToggleFile) CleanupDuplicateToggles(name, d.Enabled);
                        var rec = RecordFromLocal(d, r.Revision, r.UpdatedAtMs);
                        if (!Equals(state.GetValueOrDefault(name), rec))
                        {
                            state[name] = rec;
                            stateDirty = true;
                        }
                        continue;
                    }

                    // 1) 决策 words (.txt) 归属
                    var localWordsChanged = !baseLive || !string.Equals(localWordsSha, baseRec!.WordsSha256, StringComparison.Ordinal);
                    var remoteWordsChanged = !baseLive || !string.Equals(r.WordsSha256, baseRec!.WordsSha256, StringComparison.Ordinal);
                    var wordsConflict = !sameWords && localWordsChanged && remoteWordsChanged;
                    bool wordsFromRemote;
                    if (sameWords)
                    {
                        wordsFromRemote = false;
                    }
                    else if (strategy == SettingsSyncEngine.ConflictStrategy.PreferRemote)
                    {
                        wordsFromRemote = true;
                    }
                    else if (strategy == SettingsSyncEngine.ConflictStrategy.PreferLocal)
                    {
                        wordsFromRemote = false;
                    }
                    else if (!localWordsChanged && remoteWordsChanged)
                    {
                        wordsFromRemote = true;
                    }
                    else if (localWordsChanged && !remoteWordsChanged)
                    {
                        wordsFromRemote = false;
                    }
                    else
                    {
                        // 双端冲突或无基线合并：非空优先，双方均非空则较新胜出
                        if (localWordsSha.Length == 0 && r.WordsSha256.Length > 0)
                            wordsFromRemote = true;
                        else if (localWordsSha.Length > 0 && r.WordsSha256.Length == 0)
                            wordsFromRemote = false;
                        else
                        {
                            var rTs = r.WordsUpdatedAtMs > 0L ? r.WordsUpdatedAtMs : r.UpdatedAtMs;
                            wordsFromRemote = rTs >= d.WordsMtimeMs;
                        }
                    }

                    // 2) 决策 codes (.codes) 归属
                    var localCodesChanged = !baseLive || !string.Equals(localCodesSha, baseRec!.CodesSha256, StringComparison.Ordinal);
                    var remoteCodesChanged = !baseLive || !string.Equals(r.CodesSha256, baseRec!.CodesSha256, StringComparison.Ordinal);
                    var codesConflict = !sameCodes && localCodesChanged && remoteCodesChanged;
                    bool codesFromRemote;
                    if (sameCodes)
                    {
                        codesFromRemote = false;
                    }
                    else if (strategy == SettingsSyncEngine.ConflictStrategy.PreferRemote)
                    {
                        codesFromRemote = true;
                    }
                    else if (strategy == SettingsSyncEngine.ConflictStrategy.PreferLocal)
                    {
                        codesFromRemote = false;
                    }
                    else if (!localCodesChanged && remoteCodesChanged)
                    {
                        codesFromRemote = true;
                    }
                    else if (localCodesChanged && !remoteCodesChanged)
                    {
                        codesFromRemote = false;
                    }
                    else if (localCodesSha.Length == 0 && r.CodesSha256.Length > 0)
                    {
                        // 冲突或无基线合并时优先保留非空编码（非破坏性）
                        codesFromRemote = true;
                    }
                    else if (localCodesSha.Length > 0 && r.CodesSha256.Length == 0)
                    {
                        codesFromRemote = false;
                    }
                    else if (wordsConflict)
                    {
                        // 双方均有不同 words 和 codes 时随 words 胜出方保持套件一致
                        codesFromRemote = wordsFromRemote;
                    }
                    else
                    {
                        var rTs = r.CodesUpdatedAtMs > 0L ? r.CodesUpdatedAtMs : r.UpdatedAtMs;
                        codesFromRemote = rTs >= d.CodesMtimeMs;
                    }

                    // 3) 决策 enabled 归属
                    var localEnabledChanged = !baseLive || d.Enabled != baseRec!.Enabled;
                    var remoteEnabledChanged = !baseLive || r.Enabled != baseRec!.Enabled;
                    bool targetEnabled;
                    if (sameEnabled)
                    {
                        targetEnabled = d.Enabled;
                    }
                    else if (strategy == SettingsSyncEngine.ConflictStrategy.PreferRemote)
                    {
                        targetEnabled = r.Enabled;
                    }
                    else if (strategy == SettingsSyncEngine.ConflictStrategy.PreferLocal)
                    {
                        targetEnabled = d.Enabled;
                    }
                    else if (!localEnabledChanged && remoteEnabledChanged)
                    {
                        targetEnabled = r.Enabled;
                    }
                    else if (localEnabledChanged && !remoteEnabledChanged)
                    {
                        targetEnabled = d.Enabled;
                    }
                    else
                    {
                        var rTs = r.EnabledUpdatedAtMs > 0L ? r.EnabledUpdatedAtMs : r.UpdatedAtMs;
                        targetEnabled = rTs >= d.LatestFileMtimeMs ? r.Enabled : d.Enabled;
                    }

                    var finalWordsSha = wordsFromRemote ? r.WordsSha256 : localWordsSha;
                    var finalCodesSha = codesFromRemote ? r.CodesSha256 : localCodesSha;
                    if (finalWordsSha.Length == 0 && finalCodesSha.Length == 0)
                    {
                        warnings.Add($"词库「{name}」合并结果为空，已保留本机文件并跳过");
                        skipped++;
                        continue;
                    }

                    var needDownloadWords = !sameWords && wordsFromRemote && r.WordsSha256.Length > 0;
                    var needRemoveLocalWords = !sameWords && wordsFromRemote && r.WordsSha256.Length == 0;
                    var needUploadWords = !sameWords && !wordsFromRemote && d.HasWords;

                    var needDownloadCodes = !sameCodes && codesFromRemote && r.CodesSha256.Length > 0;
                    var needRemoveLocalCodes = !sameCodes && codesFromRemote && r.CodesSha256.Length == 0;
                    var needUploadCodes = !sameCodes && !codesFromRemote && d.HasCodes;

                    var needToggleLocal = targetEnabled != d.Enabled;

                    // 先完成所需下载，确保完整性校验全部通过后再动本机文件
                    byte[]? downloadedWordsBytes = null;
                    if (needDownloadWords)
                    {
                        downloadedWordsBytes = await DownloadBlobCheckedAsync(r.WordsBlob, r.WordsSha256, r.WordsSize, effLimits.MaxWordsFileBytes, name);
                        if (downloadedWordsBytes == null) { skipped++; continue; }
                    }
                    byte[]? downloadedCodesBytes = null;
                    if (needDownloadCodes)
                    {
                        downloadedCodesBytes = await DownloadBlobCheckedAsync(r.CodesBlob, r.CodesSha256, r.CodesSize, effLimits.MaxCodesFileBytes, $"{name}(编码)");
                        if (downloadedCodesBytes == null) { skipped++; continue; }
                    }

                    // 冲突保护：本机胜出覆写远端且远端也有不同非空内容时，尽力留存远端版本本地备份
                    var uploadOverwritesRemoteWords = needUploadWords && r.WordsSha256.Length > 0 && (wordsConflict || strategy == SettingsSyncEngine.ConflictStrategy.PreferLocal);
                    var uploadOverwritesRemoteCodes = needUploadCodes && r.CodesSha256.Length > 0 && (codesConflict || strategy == SettingsSyncEngine.ConflictStrategy.PreferLocal);
                    if (uploadOverwritesRemoteWords || uploadOverwritesRemoteCodes)
                    {
                        byte[]? remoteWordsBackup = null;
                        byte[]? remoteCodesBackup = null;
                        if (uploadOverwritesRemoteWords && r.WordsSize <= effLimits.MaxWordsFileBytes &&
                            downloadOps < effLimits.MaxDownloadOpsPerSync &&
                            downloadedBytes + r.WordsSize <= effLimits.MaxTotalDownloadBytes)
                        {
                            remoteWordsBackup = await DownloadBlobCheckedAsync(r.WordsBlob, r.WordsSha256, r.WordsSize, effLimits.MaxWordsFileBytes, $"{name}(冲突备份)");
                        }
                        if (uploadOverwritesRemoteCodes && r.CodesSize <= effLimits.MaxCodesFileBytes &&
                            downloadOps < effLimits.MaxDownloadOpsPerSync &&
                            downloadedBytes + r.CodesSize <= effLimits.MaxTotalDownloadBytes)
                        {
                            remoteCodesBackup = await DownloadBlobCheckedAsync(r.CodesBlob, r.CodesSha256, r.CodesSize, effLimits.MaxCodesFileBytes, $"{name}(编码冲突备份)");
                        }
                        if ((uploadOverwritesRemoteWords && remoteWordsBackup == null) ||
                            (uploadOverwritesRemoteCodes && remoteCodesBackup == null) ||
                            !BackupRemoteBytes(backupDir, name, remoteWordsBackup, remoteCodesBackup, effNowMs, effLimits.MaxBackupsPerDict))
                        {
                            warnings.Add($"「{name}」云端冲突备份失败，已跳过覆盖");
                            skipped++;
                            continue;
                        }
                        backedUp++;
                    }

                    // 再完成所需上传
                    var finalWordsSize = needDownloadWords ? downloadedWordsBytes!.Length
                        : needRemoveLocalWords ? 0L
                        : wordsFromRemote ? r.WordsSize
                        : d.WordsSize;
                    string finalWordsBlob;
                    if (needUploadWords)
                    {
                        var b = await UploadBlobIfNeededAsync(d.WordsSha256, d.WordsFile!, name, effLimits.MaxWordsFileBytes);
                        if (b == null) { skipped++; continue; }
                        finalWordsBlob = b;
                    }
                    else if (finalWordsSha.Length == 0)
                    {
                        finalWordsBlob = "";
                    }
                    else
                    {
                        finalWordsBlob = r.WordsBlob;
                    }

                    var finalCodesSize = needDownloadCodes ? downloadedCodesBytes!.Length
                        : needRemoveLocalCodes ? 0L
                        : codesFromRemote ? r.CodesSize
                        : d.CodesSize;
                    string finalCodesBlob;
                    if (needUploadCodes)
                    {
                        var b = await UploadBlobIfNeededAsync(d.CodesSha256, d.CodesFile!, $"{name}(编码)", effLimits.MaxCodesFileBytes);
                        if (b == null) { skipped++; continue; }
                        finalCodesBlob = b;
                    }
                    else if (finalCodesSha.Length == 0)
                    {
                        finalCodesBlob = "";
                    }
                    else
                    {
                        finalCodesBlob = r.CodesBlob;
                    }

                    // 应用本机变更（若为内容覆盖冲突先备份本机旧版）
                    var finalWordsMtime = d.WordsMtimeMs;
                    var finalCodesMtime = d.CodesMtimeMs;
                    var localNeedsWrite = needDownloadWords || needRemoveLocalWords ||
                                          needDownloadCodes || needRemoveLocalCodes ||
                                          needToggleLocal;
                    if (localNeedsWrite)
                    {
                        var shouldBackupLocal =
                            ((needDownloadWords || needRemoveLocalWords) && d.HasWords && (localWordsChanged || strategy == SettingsSyncEngine.ConflictStrategy.PreferRemote)) ||
                            ((needDownloadCodes || needRemoveLocalCodes) && d.HasCodes && (localCodesChanged || strategy == SettingsSyncEngine.ConflictStrategy.PreferRemote));
                        var written = ApplyLocalWrite(
                            name: name,
                            wordsBytes: downloadedWordsBytes,
                            removeWords: needRemoveLocalWords,
                            codesBytes: downloadedCodesBytes,
                            removeCodes: needRemoveLocalCodes,
                            targetEnabled: targetEnabled,
                            backupLocalFirst: shouldBackupLocal,
                            existingLocal: d);
                        if (written == null) { skipped++; continue; }

                        finalWordsMtime = written.Value.WordsPath != null ? FileMtimeMs(written.Value.WordsPath) : 0L;
                        finalCodesMtime = written.Value.CodesPath != null ? FileMtimeMs(written.Value.CodesPath) : 0L;
                        changedLocal = true;
                        needsEngineReload = true;
                        if (needDownloadWords || needDownloadCodes)
                            downloaded++;
                        else
                            metadataUpdated++;
                    }
                    else if (d.HasDuplicateToggleFile)
                    {
                        CleanupDuplicateToggles(name, targetEnabled);
                    }

                    var remoteNeedsUpdate =
                        !string.Equals(finalWordsSha, r.WordsSha256, StringComparison.Ordinal) ||
                        !string.Equals(finalCodesSha, r.CodesSha256, StringComparison.Ordinal) ||
                        targetEnabled != r.Enabled;
                    var nextRev = remoteNeedsUpdate ? Math.Max(r.Revision, baseRec?.Revision ?? 0L) + 1L : r.Revision;
                    var nextUpdatedAt = remoteNeedsUpdate ? effNowMs : r.UpdatedAtMs;
                    if (remoteNeedsUpdate)
                    {
                        nextRemoteDicts[name] = new RemoteDictEntry(
                            Name: name,
                            Revision: nextRev,
                            Deleted: false,
                            WordsSha256: finalWordsSha,
                            WordsSize: finalWordsSize,
                            WordsBlob: finalWordsBlob,
                            CodesSha256: finalCodesSha,
                            CodesSize: finalCodesSize,
                            CodesBlob: finalCodesBlob,
                            Enabled: targetEnabled,
                            WordsUpdatedAtMs: !string.Equals(finalWordsSha, r.WordsSha256, StringComparison.Ordinal)
                                ? (d.WordsMtimeMs > 0L ? d.WordsMtimeMs : effNowMs)
                                : r.WordsUpdatedAtMs,
                            CodesUpdatedAtMs: !string.Equals(finalCodesSha, r.CodesSha256, StringComparison.Ordinal)
                                ? (d.CodesMtimeMs > 0L ? d.CodesMtimeMs : effNowMs)
                                : r.CodesUpdatedAtMs,
                            EnabledUpdatedAtMs: targetEnabled != r.Enabled ? effNowMs : r.EnabledUpdatedAtMs,
                            UpdatedAtMs: nextUpdatedAt,
                            UpdatedBy: deviceId);
                        manifestDirty = true;
                        if (needUploadWords || needUploadCodes)
                            uploaded++;
                        else if (!localNeedsWrite)
                            metadataUpdated++;
                    }

                    var updatedRec = new LocalDictRecord(
                        Name: name,
                        Revision: nextRev,
                        Deleted: false,
                        WordsSha256: finalWordsSha,
                        WordsSize: finalWordsSize,
                        WordsMtimeMs: finalWordsMtime,
                        CodesSha256: finalCodesSha,
                        CodesSize: finalCodesSize,
                        CodesMtimeMs: finalCodesMtime,
                        Enabled: targetEnabled,
                        UpdatedAtMs: nextUpdatedAt);
                    if (remoteNeedsUpdate)
                    {
                        pendingManifestState[name] = updatedRec;
                    }
                    else
                    {
                        state[name] = updatedRec;
                        stateDirty = true;
                    }
                }
                else
                {
                    // 情况 F：本机与远端均不存在 -> 清理过期本地状态
                    if (state.Remove(name))
                        stateDirty = true;
                }
            }

            if (manifestDirty)
            {
                PruneTombstones(nextRemoteDicts, effLimits.MaxTombstoneCount);
                var outManifest = new RemoteManifest(
                    Version: ManifestVersion,
                    Platform: PlatformTag,
                    Format: FormatTag,
                    UpdatedAtMs: effNowMs,
                    Dicts: nextRemoteDicts);
                var manifestBytes = SerializeManifest(outManifest);
                if (manifestBytes.Length > effLimits.MaxManifestBytes)
                    throw new InvalidOperationException($"生成的词库清单超过上限（{FormatLimitMb(effLimits.MaxManifestBytes)}），已中止上传。");

                await EnsureRemoteDirsAsync();
                // 乐观并发检查（CAS）：防止并发覆盖其他设备刚上传的词库
                var latest = await store.GetWithMetaAsync(manifestPath, ct);
                if (!BytesEqual(latest?.Bytes, remoteManifestBlob?.Bytes))
                    throw new InvalidOperationException("其他设备已更新导入词库，请重新同步。");

                await store.PutAsync(manifestPath, manifestBytes, "application/json", ct);
                if (pendingManifestState.Count > 0)
                {
                    foreach (var kv in pendingManifestState)
                        state[kv.Key] = kv.Value;
                    stateDirty = true;
                }

                // 保守清理仅存在于旧 manifest、已不再被任何存活条目引用的孤立 blob
                var newReferencedBlobs = CollectReferencedBlobs(nextRemoteDicts.Values);
                foreach (var obsolete in oldReferencedBlobs.Except(newReferencedBlobs, StringComparer.Ordinal))
                {
                    try { await store.DeleteAsync($"{blobsDir}/{obsolete}", ct); }
                    catch { }
                }
            }
        }
        finally
        {
            // 中途失败也落盘已完成拉取的进度，避免下次重复下载或误判冲突
            if (stateDirty)
                SaveState(stateFile, state);
        }

        return new SyncResult(
            Uploaded: uploaded,
            Downloaded: downloaded,
            Deleted: deleted,
            MetadataUpdated: metadataUpdated,
            BackedUp: backedUp,
            Skipped: skipped,
            ChangedLocal: changedLocal,
            NeedsEngineReload: needsEngineReload,
            Warnings: warnings);
    }

    // ---------------------------------------------------------------- 内部辅助

    private static long FileMtimeMs(string path) =>
        new DateTimeOffset(File.GetLastWriteTimeUtc(path)).ToUnixTimeMilliseconds();

    private static bool BytesEqual(byte[]? a, byte[]? b)
    {
        if (ReferenceEquals(a, b)) return true;
        if (a == null || b == null) return false;
        return a.AsSpan().SequenceEqual(b);
    }

    private static LocalDictRecord RecordFromLocal(LocalDictSnapshot d, long revision, long updatedAtMs) => new(
        Name: d.Name,
        Revision: revision,
        Deleted: false,
        WordsSha256: d.HasWords ? d.WordsSha256 : "",
        WordsSize: d.HasWords ? d.WordsSize : 0L,
        WordsMtimeMs: d.HasWords ? d.WordsMtimeMs : 0L,
        CodesSha256: d.HasCodes ? d.CodesSha256 : "",
        CodesSize: d.HasCodes ? d.CodesSize : 0L,
        CodesMtimeMs: d.HasCodes ? d.CodesMtimeMs : 0L,
        Enabled: d.Enabled,
        UpdatedAtMs: updatedAtMs);

    private static bool IsRemoteChanged(RemoteDictEntry r, LocalDictRecord baseRec) =>
        !string.Equals(r.WordsSha256, baseRec.WordsSha256, StringComparison.Ordinal) ||
        !string.Equals(r.CodesSha256, baseRec.CodesSha256, StringComparison.Ordinal) ||
        r.Enabled != baseRec.Enabled ||
        r.Revision > baseRec.Revision;

    private static bool IsLocalChanged(LocalDictSnapshot d, LocalDictRecord baseRec) =>
        !string.Equals(d.HasWords ? d.WordsSha256 : "", baseRec.WordsSha256, StringComparison.Ordinal) ||
        !string.Equals(d.HasCodes ? d.CodesSha256 : "", baseRec.CodesSha256, StringComparison.Ordinal) ||
        d.Enabled != baseRec.Enabled;

    private static HashSet<string> CollectReferencedBlobs(IEnumerable<RemoteDictEntry> entries)
    {
        var set = new HashSet<string>(StringComparer.Ordinal);
        foreach (var e in entries)
        {
            if (e.Deleted) continue;
            if (!string.IsNullOrEmpty(e.WordsBlob) && IsValidBlobName(e.WordsBlob, e.WordsSha256))
                set.Add(e.WordsBlob);
            if (!string.IsNullOrEmpty(e.CodesBlob) && IsValidBlobName(e.CodesBlob, e.CodesSha256))
                set.Add(e.CodesBlob);
        }
        return set;
    }

    private static void PruneTombstones(Dictionary<string, RemoteDictEntry> entries, int maxTombstones)
    {
        var tombstones = entries.Values.Where(v => v.Deleted).ToList();
        var excess = tombstones.Count - maxTombstones;
        if (excess <= 0) return;
        foreach (var old in tombstones.OrderBy(t => t.DeletedAtMs).ThenBy(t => t.Name, StringComparer.Ordinal).Take(excess))
            entries.Remove(old.Name);
    }

    private static void WriteAtomicallySafe(string dictDir, string targetPath, byte[] bytes)
    {
        var tmpName = $".{Path.GetFileName(targetPath)}.ifbsync.tmp";
        var tmpPath = ResolveSafeChild(dictDir, tmpName)
            ?? throw new InvalidOperationException("临时文件路径异常。");
        try
        {
            File.WriteAllBytes(tmpPath, bytes);
            File.Move(tmpPath, targetPath, overwrite: true);
        }
        finally
        {
            if (File.Exists(tmpPath))
            {
                try { File.Delete(tmpPath); } catch { }
            }
        }
    }

    private static string SanitizeBackupStem(string name)
    {
        var sb = new StringBuilder(name.Length);
        foreach (var ch in name)
            sb.Append(InvalidWindowsFileNameChars.Contains(ch) || char.IsControl(ch) ? '_' : ch);
        var s = sb.ToString().Trim(' ', '.');
        return s.Length == 0 ? "dict" : s;
    }

    private static bool BackupLocalDict(
        string backupDir,
        string name,
        LocalDictSnapshot local,
        long nowMs,
        int maxBackups)
    {
        if (maxBackups <= 0) return false;
        try
        {
            Directory.CreateDirectory(backupDir);
            var stamp = DateTimeOffset.FromUnixTimeMilliseconds(nowMs).LocalDateTime
                .ToString("yyyyMMdd-HHmmss-fff", CultureInfo.InvariantCulture);
            var stem = SanitizeBackupStem(name);
            var copied = false;
            if (local.HasWords)
            {
                if (local.WordsFile == null) return false;
                File.Copy(local.WordsFile, Path.Combine(backupDir, $"{stem}.{stamp}.local.txt.bak"), overwrite: true);
                copied = true;
            }
            if (local.HasCodes)
            {
                if (local.CodesFile == null) return false;
                File.Copy(local.CodesFile, Path.Combine(backupDir, $"{stem}.{stamp}.local.codes.bak"), overwrite: true);
                copied = true;
            }
            if (copied)
                PruneBackups(backupDir, stem, maxBackups);
            return copied;
        }
        catch
        {
            return false;
        }
    }

    private static bool BackupRemoteBytes(
        string backupDir,
        string name,
        byte[]? wordsBytes,
        byte[]? codesBytes,
        long nowMs,
        int maxBackups)
    {
        if (maxBackups <= 0 || (wordsBytes == null && codesBytes == null)) return false;
        try
        {
            Directory.CreateDirectory(backupDir);
            var stamp = DateTimeOffset.FromUnixTimeMilliseconds(nowMs).LocalDateTime
                .ToString("yyyyMMdd-HHmmss-fff", CultureInfo.InvariantCulture);
            var stem = SanitizeBackupStem(name);
            if (wordsBytes != null && wordsBytes.Length > 0)
                File.WriteAllBytes(Path.Combine(backupDir, $"{stem}.{stamp}.remote.txt.bak"), wordsBytes);
            if (codesBytes != null && codesBytes.Length > 0)
                File.WriteAllBytes(Path.Combine(backupDir, $"{stem}.{stamp}.remote.codes.bak"), codesBytes);
            PruneBackups(backupDir, stem, maxBackups);
            return true;
        }
        catch
        {
            return false;
        }
    }

    private static void PruneBackups(string backupDir, string stem, int maxBackups)
    {
        var prefix = stem + ".";
        var groups = Directory.GetFiles(backupDir, "*.bak")
            .Select(p => Path.GetFileName(p))
            .Where(fn => fn.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
            .GroupBy(fn =>
            {
                if (fn.EndsWith(".txt.bak", StringComparison.OrdinalIgnoreCase)) return fn[..^8];
                if (fn.EndsWith(".codes.bak", StringComparison.OrdinalIgnoreCase)) return fn[..^10];
                return fn;
            }, StringComparer.OrdinalIgnoreCase)
            .OrderBy(g => g.Key, StringComparer.OrdinalIgnoreCase)
            .ToList();

        var excess = groups.Count - maxBackups;
        for (var i = 0; i < excess; i++)
        {
            foreach (var fn in groups[i])
            {
                try { File.Delete(Path.Combine(backupDir, fn)); } catch { }
            }
        }
    }
}
