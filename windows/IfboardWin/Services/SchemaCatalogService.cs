using System.IO;
using System.IO.Compression;
using System.Net.Http;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace IfboardWin.Services;

/// <summary>
/// 可下载输入方案目录、分组（全拼 / 双拼 / 形码 / 注音与方言 / 自己导入的）、
/// 触屏专用方案过滤（九键、14 键、17 键等绝不出现在电脑端）、SHA-256 校验安装与失败回滚。
/// 清单来源：EmbeddedResource "IfboardWin.Catalog.schemas.json"（直接链接 ifboard/data/catalog/schemas.json，不复制）。
/// </summary>
public static class SchemaCatalogService
{
    public const string EmbeddedResourceName = "IfboardWin.Catalog.schemas.json";

    public sealed class CatalogFileEntry
    {
        [JsonPropertyName("url")] public string Url { get; set; } = "";
        [JsonPropertyName("mirror")] public string? Mirror { get; set; }
        [JsonPropertyName("path")] public string Path { get; set; } = "";
        [JsonPropertyName("sha256")] public string? Sha256 { get; set; }
        [JsonPropertyName("size")] public long Size { get; set; }
    }

    public sealed class CatalogSchemaEntry
    {
        [JsonPropertyName("id")] public string Id { get; set; } = "";
        [JsonPropertyName("name")] public string Name { get; set; } = "";
        [JsonPropertyName("category")] public string Category { get; set; } = "";
        [JsonPropertyName("note")] public string Note { get; set; } = "";
        [JsonPropertyName("license")] public string License { get; set; } = "";
        [JsonPropertyName("version")] public string? Version { get; set; }
        [JsonPropertyName("touchOnly")] public bool? TouchOnly { get; set; }
        [JsonPropertyName("touch_only")] public bool? TouchOnlySnake { get; set; }
        [JsonPropertyName("platforms")] public List<string>? Platforms { get; set; }
        [JsonPropertyName("files")] public List<CatalogFileEntry> Files { get; set; } = [];
    }

    public sealed class InstalledSchemaRecord
    {
        public string Id { get; set; } = "";
        public string Name { get; set; } = "";
        public string? Version { get; set; }
        public Dictionary<string, string> FileSha256 { get; set; } = new(StringComparer.OrdinalIgnoreCase);
        public List<string> InstalledPaths { get; set; } = [];
        public long InstalledAtUnixMs { get; set; }
    }

    public sealed record DisplaySchemaItem(
        string Id,
        string Name,
        string Note,
        SchemaCategory Category,
        bool Installed,
        bool Downloadable,
        string License,
        long TotalSizeBytes,
        CatalogSchemaEntry? CatalogEntry,
        bool IsDownloadedFromCatalog);

    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        PropertyNameCaseInsensitive = true,
        WriteIndented = true
    };

    private static readonly string[] TouchOnlyKeywords =
    [
        "t9", "9key", "9_key", "jiugong", "nine_key",
        "14key", "14_key", "14键", "14 键", "十四键",
        "17key", "17_key", "17键", "17 键", "十七键",
        "18key", "18_key", "18键", "18 键",
        "九键", "九宫格", "触屏", "手机专用", "拇指"
    ];

    private static readonly HashSet<string> ProtectedFiles = new(StringComparer.OrdinalIgnoreCase)
    {
        "installation.yaml", "user.yaml", "default.yaml", "default.custom.yaml", "weasel.yaml", "weasel.custom.yaml"
    };

    private static readonly HashSet<string> AllowedImportExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        ".yaml", ".txt", ".lua", ".json", ".ocd2", ".db", ".gram", ".bin"
    };

    public static string InstalledMetaFile(string? dataDir = null) =>
        Path.Combine(dataDir ?? Paths.IfboardDataDir, "schemas_installed.json");

    /// <summary>识别九键、14 键、17 键等触屏专用方案，电脑端必须过滤掉</summary>
    public static bool IsTouchOnlySchema(CatalogSchemaEntry entry)
    {
        if (entry.TouchOnly == true || entry.TouchOnlySnake == true)
            return true;

        if (entry.Platforms is { Count: > 0 })
        {
            var supportsDesktop = entry.Platforms.Any(p =>
                p.Equals("windows", StringComparison.OrdinalIgnoreCase) ||
                p.Equals("desktop", StringComparison.OrdinalIgnoreCase) ||
                p.Equals("all", StringComparison.OrdinalIgnoreCase));
            if (!supportsDesktop)
                return true;
        }

        var hay = $"{entry.Id} {entry.Name} {entry.Category} {entry.Note}".ToLowerInvariant();
        return TouchOnlyKeywords.Any(k => hay.Contains(k, StringComparison.OrdinalIgnoreCase));
    }

    public static SchemaCategory ParseCategory(string? raw, string? id = null)
    {
        var c = (raw ?? "").Trim().ToLowerInvariant();
        if (c is "full_pinyin" or "quanpin" or "pinyin" or "全拼")
            return SchemaCategory.FullPinyin;
        if (c is "double_pinyin" or "shuangpin" or "flypy" or "双拼")
            return SchemaCategory.DoublePinyin;
        if (c is "shape" or "shape_code" or "xingma" or "wubi" or "cangjie" or "stroke" or "形码")
            return SchemaCategory.ShapeCode;
        if (c is "bopomofo" or "zhuyin" or "dialect" or "bopomofo_dialect" or "cantonese" or "jyutping" or "注音" or "方言" or "注音与方言")
            return SchemaCategory.BopomofoDialect;
        if (c is "custom" or "imported" or "user" or "自己导入的")
            return SchemaCategory.CustomImported;

        if (!string.IsNullOrEmpty(id))
        {
            if (RimeSchemaCatalog.Find(id) is { } known) return known.Category;
            if (id.Contains("double_pinyin", StringComparison.OrdinalIgnoreCase)) return SchemaCategory.DoublePinyin;
            if (id.Contains("wubi", StringComparison.OrdinalIgnoreCase) || id.Contains("cangjie", StringComparison.OrdinalIgnoreCase))
                return SchemaCategory.ShapeCode;
            if (id.Contains("bopomofo", StringComparison.OrdinalIgnoreCase) || id.Contains("jyut", StringComparison.OrdinalIgnoreCase) ||
                id.Contains("cantonese", StringComparison.OrdinalIgnoreCase) || id.Contains("terra", StringComparison.OrdinalIgnoreCase))
                return SchemaCategory.BopomofoDialect;
        }
        return SchemaCategory.CustomImported;
    }

    /// <summary>解析 schemas.json（兼容顶层数组或 { "schemas": [...] } 对象），自动过滤触屏专用方案</summary>
    public static List<CatalogSchemaEntry> ParseCatalogJson(string json)
    {
        if (string.IsNullOrWhiteSpace(json)) return [];
        using var doc = JsonDocument.Parse(json);
        JsonElement arr;
        if (doc.RootElement.ValueKind == JsonValueKind.Array)
            arr = doc.RootElement;
        else if (doc.RootElement.ValueKind == JsonValueKind.Object &&
                 doc.RootElement.TryGetProperty("schemas", out var s) &&
                 s.ValueKind == JsonValueKind.Array)
            arr = s;
        else
            return [];

        var list = JsonSerializer.Deserialize<List<CatalogSchemaEntry>>(arr.GetRawText(), JsonOpts) ?? [];
        return list
            .Where(e => !string.IsNullOrWhiteSpace(e.Id) && !IsTouchOnlySchema(e))
            .ToList();
    }

    /// <summary>从嵌入资源读取方案目录（若 schemas.json 尚未由仓库生成，返回空列表，不报错）</summary>
    public static List<CatalogSchemaEntry> LoadCatalog()
    {
        try
        {
            using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream(EmbeddedResourceName);
            if (stream != null)
            {
                using var reader = new StreamReader(stream, Encoding.UTF8);
                return ParseCatalogJson(reader.ReadToEnd());
            }
        }
        catch
        {
            // 清单损坏时降级为空，不影响内置与本地方案
        }
        return [];
    }

    public static Dictionary<string, InstalledSchemaRecord> LoadInstalledRecords(string? dataDir = null)
    {
        var path = InstalledMetaFile(dataDir);
        if (!File.Exists(path)) return new(StringComparer.OrdinalIgnoreCase);
        try
        {
            var list = JsonSerializer.Deserialize<List<InstalledSchemaRecord>>(File.ReadAllText(path, Encoding.UTF8), JsonOpts) ?? [];
            return list.Where(r => !string.IsNullOrWhiteSpace(r.Id))
                .ToDictionary(r => r.Id, StringComparer.OrdinalIgnoreCase);
        }
        catch
        {
            return new(StringComparer.OrdinalIgnoreCase);
        }
    }

    public static void SaveInstalledRecords(Dictionary<string, InstalledSchemaRecord> records, string? dataDir = null)
    {
        var dir = dataDir ?? Paths.IfboardDataDir;
        Directory.CreateDirectory(dir);
        var path = InstalledMetaFile(dir);
        SafeFileReplacer.WriteTextAtomically(path, JsonSerializer.Serialize(records.Values.OrderBy(r => r.Id).ToList(), JsonOpts));
    }

    /// <summary>
    /// 组装电脑端展示用的五组输入方案：
    /// 全拼 / 双拼（含小鹤） / 形码 / 注音与方言 / 自己导入的。
    /// </summary>
    public static Dictionary<SchemaCategory, List<DisplaySchemaItem>> BuildCategorizedSchemas(
        string primarySchema,
        bool wanxiangActive,
        string? rimeDir = null,
        string? dataDir = null,
        IReadOnlyList<CatalogSchemaEntry>? catalogOverride = null)
    {
        var dir = rimeDir ?? Paths.RimeUserDir;
        var catalog = (catalogOverride ?? LoadCatalog()).Where(e => !IsTouchOnlySchema(e)).ToList();
        var catalogById = catalog.ToDictionary(e => e.Id, StringComparer.OrdinalIgnoreCase);
        var installedMeta = LoadInstalledRecords(dataDir);

        var result = new Dictionary<SchemaCategory, List<DisplaySchemaItem>>
        {
            [SchemaCategory.FullPinyin] = [],
            [SchemaCategory.DoublePinyin] = [],
            [SchemaCategory.ShapeCode] = [],
            [SchemaCategory.BopomofoDialect] = [],
            [SchemaCategory.CustomImported] = []
        };
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        // 1. 内置方案（已安装或当前启用）
        foreach (var opt in RimeSchemaCatalog.All)
        {
            var isInst = opt.Id == primarySchema || RimeSchemaCatalog.Installed(opt.Id, dir);
            if (!isInst && !catalogById.ContainsKey(opt.Id)) continue;
            var name = opt.Id == RimeSchemaCatalog.RimeIce && wanxiangActive ? "万象全拼" : opt.Name;
            var note = opt.Id == RimeSchemaCatalog.RimeIce && wanxiangActive
                ? "全拼（当前使用万象词库），推荐大多数人使用"
                : opt.Note;
            catalogById.TryGetValue(opt.Id, out var catEntry);
            result[opt.Category].Add(new DisplaySchemaItem(
                opt.Id,
                name,
                note,
                opt.Category,
                Installed: isInst,
                Downloadable: catEntry is { Files.Count: > 0 },
                License: catEntry?.License ?? "",
                TotalSizeBytes: catEntry?.Files.Sum(f => Math.Max(0, f.Size)) ?? 0,
                CatalogEntry: catEntry,
                IsDownloadedFromCatalog: installedMeta.ContainsKey(opt.Id)));
            seen.Add(opt.Id);
        }

        // 2. schemas.json 中的可下载方案（已过滤触屏专用）
        foreach (var entry in catalog)
        {
            if (!seen.Add(entry.Id)) continue;
            var cat = ParseCategory(entry.Category, entry.Id);
            var isInst = entry.Id == primarySchema || RimeSchemaCatalog.Installed(entry.Id, dir);
            result[cat].Add(new DisplaySchemaItem(
                entry.Id,
                string.IsNullOrWhiteSpace(entry.Name) ? entry.Id : entry.Name,
                entry.Note,
                cat,
                Installed: isInst,
                Downloadable: entry.Files.Count > 0,
                License: entry.License,
                TotalSizeBytes: entry.Files.Sum(f => Math.Max(0, f.Size)),
                CatalogEntry: entry,
                IsDownloadedFromCatalog: installedMeta.ContainsKey(entry.Id)));
        }

        // 3. 扫描用户目录里自己导入的 *.schema.yaml
        if (Directory.Exists(dir))
        {
            foreach (var file in Directory.GetFiles(dir, "*.schema.yaml").OrderBy(f => f, StringComparer.OrdinalIgnoreCase))
            {
                var id = Path.GetFileName(file)[..^".schema.yaml".Length];
                if (string.IsNullOrWhiteSpace(id) || RimeSchemaCatalog.HelperOnly.Contains(id) || !seen.Add(id))
                    continue;
                if (IsTouchOnlySchema(new CatalogSchemaEntry { Id = id, Name = id }))
                    continue;
                var name = ReadSchemaName(file) ?? id;
                result[SchemaCategory.CustomImported].Add(new DisplaySchemaItem(
                    id,
                    name,
                    "自己导入的方案",
                    SchemaCategory.CustomImported,
                    Installed: true,
                    Downloadable: false,
                    License: "",
                    TotalSizeBytes: 0,
                    CatalogEntry: null,
                    IsDownloadedFromCatalog: false));
            }
        }

        // 确保当前主方案即使不在磁盘清单里也能看到
        if (!string.IsNullOrWhiteSpace(primarySchema) && !seen.Contains(primarySchema))
        {
            result[SchemaCategory.CustomImported].Add(new DisplaySchemaItem(
                primarySchema,
                primarySchema,
                "自己导入的方案",
                SchemaCategory.CustomImported,
                Installed: true,
                Downloadable: false,
                License: "",
                TotalSizeBytes: 0,
                CatalogEntry: null,
                IsDownloadedFromCatalog: false));
        }

        return result;
    }

    internal static string? ReadSchemaName(string schemaYamlPath)
    {
        try
        {
            if (!File.Exists(schemaYamlPath)) return null;
            var inSchema = false;
            foreach (var line in File.ReadLines(schemaYamlPath, Encoding.UTF8))
            {
                if (line.StartsWith("schema:", StringComparison.Ordinal)) { inSchema = true; continue; }
                if (!inSchema) continue;
                if (!string.IsNullOrWhiteSpace(line) && !char.IsWhiteSpace(line[0]) && line[0] != '#')
                    return null;
                var m = Regex.Match(line, @"^\s+name:\s*(.+?)\s*$");
                if (!m.Success) continue;
                var v = m.Groups[1].Value.Trim();
                if (v.Length >= 2 && (v[0] == '"' || v[0] == '\''))
                {
                    var end = v.IndexOf(v[0], 1);
                    return end > 0 ? v[1..end] : v.Trim('"', '\'');
                }
                var comment = v.IndexOf(" #", StringComparison.Ordinal);
                return (comment >= 0 ? v[..comment] : v).Trim();
            }
        }
        catch { }
        return null;
    }

    // ---------------------------------------------------------------- 下载安装（SHA-256 校验 + 失败回滚）

    public static string SanitizeRelativePath(string relPath)
    {
        var norm = (relPath ?? "").Replace('\\', '/').Trim().TrimStart('/');
        if (string.IsNullOrWhiteSpace(norm) || norm.Contains("..", StringComparison.Ordinal))
            throw new InvalidDataException($"方案文件路径不安全：{relPath}");
        if (Path.IsPathRooted(norm) || norm.Contains(':'))
            throw new InvalidDataException($"方案文件路径不能是绝对路径：{relPath}");
        var top = norm.Contains('/') ? norm[..norm.IndexOf('/')] : norm;
        if (ProtectedFiles.Contains(norm) || top.Equals("build", StringComparison.OrdinalIgnoreCase) ||
            top.Equals("sync", StringComparison.OrdinalIgnoreCase) || top.EndsWith(".userdb", StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException($"方案文件尝试覆盖受保护文件：{relPath}");
        return norm;
    }

    /// <summary>
    /// 下载并安装方案目录中的某套方案：
    /// 1. 逐文件下载（url 优先，失败回落 mirror；30 秒无新数据自动切换镜像）到临时目录；
    /// 2. 强制校验非空与 SHA-256（若清单提供 sha256）；
    /// 3. 先写同目录 .ifbtmp，再把旧文件改名为同目录 .ifbold 并原子替换，任意步骤失败改名退回，全部成功才删 .ifbold。
    /// </summary>
    public static Task<InstalledSchemaRecord> DownloadAndInstallAsync(
        CatalogSchemaEntry entry,
        string? rimeDir = null,
        string? dataDir = null,
        HttpClient? httpClient = null,
        IProgress<string>? progress = null,
        CancellationToken ct = default) =>
        DownloadAndInstallCoreAsync(entry, rimeDir, dataDir, httpClient, progress, SafeFileReplacer.DefaultReadStallTimeoutMs, null, ct);

    internal static async Task<InstalledSchemaRecord> DownloadAndInstallCoreAsync(
        CatalogSchemaEntry entry,
        string? rimeDir,
        string? dataDir,
        HttpClient? httpClient,
        IProgress<string>? progress,
        int readStallTimeoutMs,
        Action<string>? beforeMoveTarget,
        CancellationToken ct)
    {
        if (entry.Files.Count == 0)
            throw new InvalidOperationException($"方案「{entry.Name}」没有可下载的文件。");

        var targetRimeDir = rimeDir ?? Paths.RimeUserDir;
        Directory.CreateDirectory(targetRimeDir);
        // 清理并恢复上次中途被杀残留的 .ifbold / .ifbtmp
        SafeFileReplacer.RecoverDirectory(targetRimeDir, SearchOption.AllDirectories);

        var staging = Path.Combine(Path.GetTempPath(), $"ifb-schema-{entry.Id}-{Guid.NewGuid():N}");
        Directory.CreateDirectory(staging);

        var ownedHttp = httpClient == null;
        var http = httpClient ?? new HttpClient { Timeout = Timeout.InfiniteTimeSpan };
        if (ownedHttp) http.DefaultRequestHeaders.UserAgent.ParseAdd(Paths.UserAgent);

        var stagedFiles = new List<(string RelPath, string StagedPath, string Sha256)>();

        try
        {
            for (var i = 0; i < entry.Files.Count; i++)
            {
                ct.ThrowIfCancellationRequested();
                var f = entry.Files[i];
                var rel = SanitizeRelativePath(f.Path);
                progress?.Report($"正在下载「{entry.Name}」（{i + 1}/{entry.Files.Count}）：{rel}");

                var dest = Path.Combine(staging, rel.Replace('/', Path.DirectorySeparatorChar));
                Directory.CreateDirectory(Path.GetDirectoryName(dest)!);

                await DownloadWithMirrorAsync(http, f.Url, f.Mirror, dest, readStallTimeoutMs, ct);
                if (!File.Exists(dest) || new FileInfo(dest).Length == 0)
                    throw new InvalidDataException($"下载的文件为空：{rel}");

                string actualSha;
                await using (var fs = File.OpenRead(dest))
                    actualSha = Convert.ToHexString(await SHA256.HashDataAsync(fs, ct)).ToLowerInvariant();
                if (!string.IsNullOrWhiteSpace(f.Sha256) &&
                    !actualSha.Equals(f.Sha256.Trim(), StringComparison.OrdinalIgnoreCase))
                {
                    throw new InvalidDataException($"文件 {rel} 摘要校验失败，已取消安装。");
                }

                stagedFiles.Add((rel, dest, actualSha));
            }

            // 全部下载与校验通过后再同目录 .ifbtmp / .ifbold 原子切换，失败自动改名退回
            using (var swap = new SafeFileReplacer.FileSwapSession())
            {
                foreach (var (rel, stagedPath, _) in stagedFiles)
                {
                    var target = Path.Combine(targetRimeDir, rel.Replace('/', Path.DirectorySeparatorChar));
                    swap.StageCopy(stagedPath, target);
                }
                swap.Apply(beforeMoveTarget);
                swap.Commit();
            }
            RimeConfigService.QuietBopomofo(targetRimeDir);

            var rec = new InstalledSchemaRecord
            {
                Id = entry.Id,
                Name = entry.Name,
                Version = entry.Version,
                FileSha256 = stagedFiles.ToDictionary(x => x.RelPath, x => x.Sha256, StringComparer.OrdinalIgnoreCase),
                InstalledPaths = stagedFiles.Select(x => x.RelPath).ToList(),
                InstalledAtUnixMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
            };

            var all = LoadInstalledRecords(dataDir);
            all[entry.Id] = rec;
            SaveInstalledRecords(all, dataDir);
            return rec;
        }
        finally
        {
            if (ownedHttp) http.Dispose();
            try { if (Directory.Exists(staging)) Directory.Delete(staging, recursive: true); } catch { }
        }
    }

    private static async Task DownloadWithMirrorAsync(
        HttpClient http,
        string url,
        string? mirror,
        string destPath,
        int readStallTimeoutMs,
        CancellationToken ct)
    {
        var urls = new List<string>();
        if (!string.IsNullOrWhiteSpace(url)) urls.Add(url.Trim());
        if (!string.IsNullOrWhiteSpace(mirror) && !urls.Contains(mirror.Trim(), StringComparer.OrdinalIgnoreCase))
            urls.Add(mirror.Trim());
        if (urls.Count == 0)
            throw new InvalidOperationException("方案文件缺少下载地址。");

        Exception? first = null;
        foreach (var u in urls)
        {
            try
            {
                await SafeFileReplacer.DownloadToFileWithStallTimeoutAsync(http, u, destPath, readStallTimeoutMs, null, ct);
                return;
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception ex)
            {
                first ??= ex;
            }
        }
        throw new HttpRequestException($"下载失败：{first?.Message}", first);
    }

    /// <summary>检查已下载方案是否有清单更新（比对每个文件的 SHA-256）</summary>
    public static List<(CatalogSchemaEntry Entry, InstalledSchemaRecord Installed)> FindUpdatableSchemas(
        string? dataDir = null,
        IReadOnlyList<CatalogSchemaEntry>? catalogOverride = null)
    {
        var installed = LoadInstalledRecords(dataDir);
        if (installed.Count == 0) return [];
        var catalog = (catalogOverride ?? LoadCatalog()).Where(e => !IsTouchOnlySchema(e));
        var updatable = new List<(CatalogSchemaEntry, InstalledSchemaRecord)>();

        foreach (var entry in catalog)
        {
            if (!installed.TryGetValue(entry.Id, out var rec)) continue;
            var changed = false;
            foreach (var f in entry.Files)
            {
                if (string.IsNullOrWhiteSpace(f.Sha256)) continue;
                var rel = SanitizeRelativePath(f.Path);
                if (!rec.FileSha256.TryGetValue(rel, out var localSha) ||
                    !localSha.Equals(f.Sha256.Trim(), StringComparison.OrdinalIgnoreCase))
                {
                    changed = true;
                    break;
                }
            }
            if (changed)
                updatable.Add((entry, rec));
        }

        return updatable;
    }

    // ---------------------------------------------------------------- 本地导入方案（zip / yaml）

    public sealed record ImportSchemaResult(List<string> SchemaIds, int FileCount, int BackedUpCount);

    public static ImportSchemaResult ImportFromFile(string sourcePath, string? rimeDir = null)
    {
        var targetDir = rimeDir ?? Paths.RimeUserDir;
        Directory.CreateDirectory(targetDir);
        var staging = Path.Combine(Path.GetTempPath(), $"ifb-import-schema-{Guid.NewGuid():N}");
        Directory.CreateDirectory(staging);

        try
        {
            if (sourcePath.EndsWith(".zip", StringComparison.OrdinalIgnoreCase))
            {
                using var zip = ZipFile.OpenRead(sourcePath);
                var rootFull = Path.GetFullPath(staging) + Path.DirectorySeparatorChar;
                foreach (var e in zip.Entries)
                {
                    if (string.IsNullOrEmpty(e.Name)) continue;
                    var dest = Path.GetFullPath(Path.Combine(staging, e.FullName.Replace('\\', '/')));
                    if (!dest.StartsWith(rootFull, StringComparison.OrdinalIgnoreCase))
                        throw new InvalidDataException($"方案包里包含不安全路径：{e.FullName}");
                    if (!AllowedImportExtensions.Contains(Path.GetExtension(dest))) continue;
                    Directory.CreateDirectory(Path.GetDirectoryName(dest)!);
                    e.ExtractToFile(dest, overwrite: true);
                }
            }
            else
            {
                var name = Path.GetFileName(sourcePath);
                if (!AllowedImportExtensions.Contains(Path.GetExtension(name)))
                    throw new InvalidOperationException("只支持导入 .zip 方案包或 .schema.yaml / .yaml 文件。");
                File.Copy(sourcePath, Path.Combine(staging, name), overwrite: true);
            }

            var schemas = Directory.GetFiles(staging, "*.schema.yaml", SearchOption.AllDirectories);
            if (schemas.Length == 0)
                throw new InvalidDataException("没有找到输入方案文件（*.schema.yaml）。");

            var root = schemas
                .OrderBy(p => Path.GetRelativePath(staging, p).Count(c => c == Path.DirectorySeparatorChar || c == '/'))
                .Select(Path.GetDirectoryName)
                .First()!;

            var bakDir = Path.Combine(targetDir, "ifb_import_backup", DateTime.Now.ToString("yyyyMMdd-HHmmss"));
            var fileCount = 0;
            var backedUp = 0;
            using (var swap = new SafeFileReplacer.FileSwapSession())
            {
                foreach (var src in Directory.GetFiles(root, "*", SearchOption.AllDirectories))
                {
                    var rel = Path.GetRelativePath(root, src).Replace('\\', '/');
                    var top = rel.Contains('/') ? rel[..rel.IndexOf('/')] : rel;
                    if (ProtectedFiles.Contains(rel) || top.Equals("build", StringComparison.OrdinalIgnoreCase) ||
                        top.Equals("sync", StringComparison.OrdinalIgnoreCase) || top.EndsWith(".userdb", StringComparison.OrdinalIgnoreCase))
                        continue;

                    var dst = Path.Combine(targetDir, rel.Replace('/', Path.DirectorySeparatorChar));
                    if (File.Exists(dst))
                    {
                        var bak = Path.Combine(bakDir, rel.Replace('/', Path.DirectorySeparatorChar));
                        Directory.CreateDirectory(Path.GetDirectoryName(bak)!);
                        File.Copy(dst, bak, overwrite: true);
                        backedUp++;
                    }
                    swap.StageCopy(src, dst);
                    fileCount++;
                }
                swap.Apply();
                swap.Commit();
            }

            var ids = Directory.GetFiles(root, "*.schema.yaml", SearchOption.TopDirectoryOnly)
                .Select(p => Path.GetFileName(p)[..^".schema.yaml".Length])
                .Where(id => !RimeSchemaCatalog.HelperOnly.Contains(id))
                .OrderBy(id => id, StringComparer.OrdinalIgnoreCase)
                .ToList();

            return new ImportSchemaResult(ids, fileCount, backedUp);
        }
        finally
        {
            try { if (Directory.Exists(staging)) Directory.Delete(staging, recursive: true); } catch { }
        }
    }
}
