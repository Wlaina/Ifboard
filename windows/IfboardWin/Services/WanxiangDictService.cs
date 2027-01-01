using System.IO;
using System.IO.Compression;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace IfboardWin.Services;

/// <summary>
/// 拼音词库在「雾凇」（内置）和「万象」（按需下载）之间切换，做法与安卓端 ifboard/WanxiangDict.kt 一致：
/// 万象词典去掉声调后编码与雾凇相同，只替换用户目录里的 rime_ice.dict.yaml，不改任何方案和 *.custom.yaml，
/// 所以全拼、各种双拼、模糊音、学过的词都照旧可用，也不影响多设备设置同步。
/// 万象词库由 amzxyz 以 CC BY 4.0 发布：https://github.com/amzxyz/rime-wanxiang
/// </summary>
public static class WanxiangDictService
{
    public const string Version = "18.4.1";
    public const long DownloadSize = 26_093_027;
    public const string GithubLatestReleaseApi = "https://api.github.com/repos/amzxyz/rime-wanxiang/releases/latest";
    /// <summary>网页会跳转到最新版的发布页，地址里带版本号，不占 GitHub 的查询次数</summary>
    public const string GithubLatestPage = "https://github.com/amzxyz/rime-wanxiang/releases/latest";
    private const string CnbWeb = "https://cnb.cool";
    public const string CnbLatestReleaseApi = CnbWeb + "/amzxyz/rime-wanxiang/-/releases/latest";
    private const string AssetName = "rime-wanxiang-base.zip";
    private const string SourceCnb = "CNB";
    internal const string Marker = "# Ifboard: wanxiang dictionary";
    private const string DirName = "wanxiang_dicts";
    private const int ReadStallTimeoutMs = 30_000;

    public sealed record RemoteRelease(string Version, string DownloadUrl, string? Sha256, long SizeBytes, string UpdatedAt, string? Source = null);

    public sealed class LocalMeta
    {
        public string Version { get; set; } = WanxiangDictService.Version;
        public string? Sha256 { get; set; }
        public string? UpdatedAt { get; set; }
        /// <summary>从哪个源下的；空的就是 GitHub。两个源打的 zip 不一样，摘要只能和同一个源的比</summary>
        public string? Source { get; set; }
    }

    private static readonly string[] Urls =
    [
        $"https://github.com/amzxyz/rime-wanxiang/releases/download/v{Version}/rime-wanxiang-base.zip",
        $"https://cnb.cool/amzxyz/rime-wanxiang/-/releases/download/v{Version}/rime-wanxiang-base.zip"
    ];

    /// <summary>用到的词典与原文件的 SHA-256。两个下载源打的 zip 不同，里面的词典相同，所以校验词典本身</summary>
    private static readonly (string Name, string Sha256)[] Files =
    [
        ("zi", "72d19be950e11a71688b1991534f35ddc9a56fcbf6692baa7524cdf8be478777"),
        ("jichu", "66ea65073cc04f25b54d330d05e0272a971fe969592ded81e55ae27d02fb73cc"),
        ("cuoyin", "cdf3acd5626cf67a0fb255b1017a85064e0c395f08a778a76cc0b3087df7babb"),
        ("duoyin", "b1a4ecf0ce2d9cb047b186f5bc1c1c48e21cd22537d0104bc0a4390736331222"),
        ("diming", "86052a3f42cabd25b31ff1e114028f29e3867e93a58e1c8b0a96f7200c708f8f"),
        ("mingren", "57b18decd3247f487c1f4e5ca0b5c3ccee981c0f631b2efe512ddcc895e90880"),
        ("yiren", "188d718f5a8e0a0eda4002666ea4714489b051555b06ba2e5be7ff423ee2248b")
    ];

    private static string DictDir => Path.Combine(Paths.RimeUserDir, DirName);
    private static string MainFile => Path.Combine(Paths.RimeUserDir, "rime_ice.dict.yaml");
    private static string OriginalFile => MainFile + ".ifb_orig";
    private static string MetaFile(string? dataDir = null) => Path.Combine(dataDir ?? Paths.IfboardDataDir, "wanxiang_meta.json");

    public static bool IsDownloaded() => IsDownloaded(null);
    public static bool IsDownloaded(string? rimeDir)
    {
        var baseDir = rimeDir ?? Paths.RimeUserDir;
        var dir = Path.Combine(baseDir, DirName);
        SafeFileReplacer.RecoverDirectorySwap(dir, dir + ".part", dir + ".rollback");
        return Files.All(f => new FileInfo(Path.Combine(dir, f.Name + ".dict.yaml")) is { Exists: true, Length: > 0 });
    }

    public static bool IsActive() => IsActive(null);
    public static bool IsActive(string? rimeDir)
    {
        var main = Path.Combine(rimeDir ?? Paths.RimeUserDir, "rime_ice.dict.yaml");
        return File.Exists(main) && File.ReadLines(main).Take(5).Any(l => l.StartsWith(Marker, StringComparison.Ordinal));
    }

    public static LocalMeta? ReadLocalMeta(string? rimeDir = null, string? dataDir = null)
    {
        try
        {
            var metaPath = MetaFile(dataDir);
            if (File.Exists(metaPath))
                return JsonSerializer.Deserialize<LocalMeta>(File.ReadAllText(metaPath, Encoding.UTF8));
        }
        catch { }

        // 回退从 rime_ice.dict.yaml 首行标记解析版本号
        try
        {
            var main = Path.Combine(rimeDir ?? Paths.RimeUserDir, "rime_ice.dict.yaml");
            if (File.Exists(main))
            {
                var first = File.ReadLines(main).Take(5).FirstOrDefault(l => l.StartsWith(Marker, StringComparison.Ordinal));
                if (first != null)
                {
                    var v = first[Marker.Length..].Trim();
                    if (!string.IsNullOrEmpty(v)) return new LocalMeta { Version = v };
                }
            }
        }
        catch { }

        return IsDownloaded(rimeDir) ? new LocalMeta { Version = Version } : null;
    }

    internal static void SaveLocalMeta(LocalMeta meta, string? dataDir = null)
    {
        var dir = dataDir ?? Paths.IfboardDataDir;
        Directory.CreateDirectory(dir);
        File.WriteAllText(MetaFile(dir), JsonSerializer.Serialize(meta, new JsonSerializerOptions { WriteIndented = true }), new UTF8Encoding(false));
    }

    /// <summary>
    /// 查最新版：GitHub 查询接口 → GitHub 网页跳转（只有版本号）→ CNB 国内镜像（有版本号和摘要）。
    /// 只问到版本号、没拿到摘要时照样返回：能告诉用户是不是最新，但 <see cref="UpdateFromReleaseAsync"/> 不会下载它。
    /// </summary>
    public static async Task<RemoteRelease> CheckUpdateAsync(HttpClient? httpClient = null, CancellationToken ct = default)
    {
        using var owned = httpClient == null ? NewCheckClient() : null;
        var http = httpClient ?? owned!;
        Exception github;
        try
        {
            return ParseGithubReleaseJson(await GetTextAsync(http, GithubLatestReleaseApi, "application/vnd.github+json", ct));
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch (Exception ex) { github = ex; }

        string? version = null;
        try { version = await FetchLatestVersionFromPageAsync(http, ct); }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch { }

        RemoteRelease? cnb = null;
        try { cnb = await FetchCnbReleaseAsync(http, ct); }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch { }

        if (cnb != null && (version == null || CompareVersions(cnb.Version, version) >= 0)) return cnb;
        if (version != null) return new RemoteRelease(version, GithubDownloadUrl(version), null, 0, "");
        throw NetErrors.AllSourcesFailed(github);
    }

    private static HttpClient NewCheckClient()
    {
        // 自动跳转关掉：发布页跳到哪里就是我们要的版本号；CNB 的跳转自己跟
        var http = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(15) };
        http.DefaultRequestHeaders.UserAgent.ParseAdd(Paths.UserAgent);
        return http;
    }

    private static async Task<string> GetTextAsync(HttpClient http, string url, string accept, CancellationToken ct)
    {
        for (var hop = 0; ; hop++)
        {
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            req.Headers.Accept.ParseAdd(accept);
            using var resp = await http.SendAsync(req, ct);
            if (hop < 5 && RedirectTarget(resp, url) is { } next) { url = next; continue; }
            resp.EnsureSuccessStatusCode();
            return await resp.Content.ReadAsStringAsync(ct);
        }
    }

    /// <summary>跳转去的地址；不是跳转、或者想跳到不加密的地址，返回 null</summary>
    private static string? RedirectTarget(HttpResponseMessage resp, string from)
    {
        if ((int)resp.StatusCode is not (301 or 302 or 303 or 307 or 308) || resp.Headers.Location is not { } to) return null;
        var target = new Uri(new Uri(from), to);
        return target.Scheme == Uri.UriSchemeHttps ? target.ToString() : null;
    }

    private static async Task<string> FetchLatestVersionFromPageAsync(HttpClient http, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, GithubLatestPage);
        using var resp = await http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
        return VersionFromReleaseUrl(RedirectTarget(resp, GithubLatestPage))
               ?? throw new InvalidDataException("GitHub 发布页没有给出版本号。");
    }

    internal static string? VersionFromReleaseUrl(string? url)
    {
        const string prefix = "https://github.com/amzxyz/rime-wanxiang/releases/tag/";
        if (url == null || !url.StartsWith(prefix, StringComparison.OrdinalIgnoreCase)) return null;
        var ver = Uri.UnescapeDataString(url[prefix.Length..]).Trim().TrimStart('v', 'V');
        return IsVersion(ver) ? ver : null;
    }

    private static bool IsVersion(string v) =>
        v.Length is > 0 and < 32 && char.IsAsciiDigit(v[0]) && v.All(c => char.IsAsciiLetterOrDigit(c) || c is '.' or '-' or '_');

    private static async Task<RemoteRelease> FetchCnbReleaseAsync(HttpClient http, CancellationToken ct) =>
        ParseCnbReleaseJson(await GetTextAsync(http, CnbLatestReleaseApi, "application/vnd.cnb.web+json", ct));

    private static string GithubDownloadUrl(string version) =>
        $"https://github.com/amzxyz/rime-wanxiang/releases/download/v{version}/{AssetName}";

    /// <summary>CNB 的发布信息：版本号在 tag_ref（refs/tags/v18.4.2）里，摘要在附件的 hash_value 里</summary>
    internal static RemoteRelease ParseCnbReleaseJson(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement.TryGetProperty("release", out var r) ? r : doc.RootElement;
        var tag = Text(root, "tag_ref") is { Length: > 0 } tagRef ? tagRef[(tagRef.LastIndexOf('/') + 1)..] : Text(root, "tag_name");
        var ver = tag.Trim().TrimStart('v', 'V');
        if (!IsVersion(ver)) throw new InvalidDataException("无法解析万象词库最新版本号。");
        if (root.TryGetProperty("assets", out var assets) && assets.ValueKind == JsonValueKind.Array)
            foreach (var asset in assets.EnumerateArray())
            {
                if (!string.Equals(Text(asset, "name"), AssetName, StringComparison.OrdinalIgnoreCase)) continue;
                var url = new Uri(new Uri(CnbWeb), Text(asset, "path"));
                if (url.Scheme != Uri.UriSchemeHttps || url.Host != "cnb.cool") break;
                var hash = Text(asset, "hash_value").Trim().ToLowerInvariant();
                var trusted = Text(asset, "hash_algo").Equals("sha256", StringComparison.OrdinalIgnoreCase) && IsSha256(hash);
                var size = asset.TryGetProperty("size_in_byte", out var sz) && sz.TryGetInt64(out var n) ? n : 0;
                var updated = Text(asset, "updated_at") is { Length: > 0 } u ? u : Text(root, "published_at");
                return new RemoteRelease(ver, url.ToString(), trusted ? hash : null, size, updated, SourceCnb);
            }
        throw new InvalidDataException("国内镜像里没有找到万象词库。");
    }

    private static string Text(JsonElement e, string name) =>
        e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? "" : "";

    private static bool IsSha256(string? s) => s is { Length: 64 } && s.All(char.IsAsciiHexDigit);

    internal static int CompareVersions(string a, string b)
    {
        static int[] Parts(string v) => [.. v.TrimStart('v', 'V').Split('.', '-', '_').Select(p => int.TryParse(p, out var n) ? n : 0)];
        int[] x = Parts(a), y = Parts(b);
        for (var i = 0; i < Math.Max(x.Length, y.Length); i++)
        {
            var d = (i < x.Length ? x[i] : 0).CompareTo(i < y.Length ? y[i] : 0);
            if (d != 0) return d;
        }
        return 0;
    }

    internal static RemoteRelease ParseGithubReleaseJson(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        var tag = root.TryGetProperty("tag_name", out var t) ? (t.GetString() ?? "") : "";
        var ver = tag.Trim().TrimStart('v', 'V');
        if (string.IsNullOrWhiteSpace(ver))
            throw new InvalidDataException("无法解析万象词库最新版本号。");

        string? url = null;
        string? sha = null;
        long size = 0;
        var updatedAt = root.TryGetProperty("published_at", out var pub) ? (pub.GetString() ?? "") : "";

        if (root.TryGetProperty("assets", out var assets) && assets.ValueKind == JsonValueKind.Array)
        {
            foreach (var asset in assets.EnumerateArray())
            {
                var name = asset.TryGetProperty("name", out var n) ? n.GetString() : null;
                if (!string.Equals(name, "rime-wanxiang-base.zip", StringComparison.OrdinalIgnoreCase)) continue;
                url = asset.TryGetProperty("browser_download_url", out var u) ? u.GetString() : null;
                size = asset.TryGetProperty("size", out var sz) && sz.TryGetInt64(out var sv) ? sv : 0;
                if (asset.TryGetProperty("updated_at", out var ua) && !string.IsNullOrEmpty(ua.GetString()))
                    updatedAt = ua.GetString()!;
                if (asset.TryGetProperty("digest", out var dg) && dg.ValueKind == JsonValueKind.String)
                {
                    var raw = dg.GetString() ?? "";
                    if (raw.StartsWith("sha256:", StringComparison.OrdinalIgnoreCase))
                        sha = raw["sha256:".Length..].Trim().ToLowerInvariant();
                }
                break;
            }
        }

        return new RemoteRelease(ver, url ?? GithubDownloadUrl(ver), sha, size, updatedAt);
    }

    public static bool HasUpdateAvailable(RemoteRelease remote, string? rimeDir = null, string? dataDir = null)
    {
        var local = ReadLocalMeta(rimeDir, dataDir);
        if (local == null) return false;
        var newer = CompareVersions(remote.Version, local.Version);
        if (newer != 0) return newer > 0;
        // 版本号一样，看作者有没有重新打包；不同源的 zip 本来就不一样，不能互相比
        return !string.IsNullOrEmpty(remote.Sha256) && !string.IsNullOrEmpty(local.Sha256) &&
               string.Equals(remote.Source ?? "", local.Source ?? "", StringComparison.Ordinal) &&
               !string.Equals(remote.Sha256, local.Sha256, StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>
    /// 下载并原子更新万象词库（校验摘要，任一步失败自动回滚到更新前的词典目录）。
    /// </summary>
    public static async Task UpdateFromReleaseAsync(
        RemoteRelease remote,
        IProgress<(long Done, string Stage)>? progress = null,
        HttpClient? httpClient = null,
        string? rimeDir = null,
        string? dataDir = null,
        bool deployAfter = true,
        CancellationToken ct = default)
    {
        if (!IsSha256(remote.Sha256))
            throw new InvalidDataException($"新版本 v{remote.Version} 缺少校验信息，已暂停更新。");

        var targetRime = rimeDir ?? Paths.RimeUserDir;
        var dictDir = Path.Combine(targetRime, DirName);
        var mainFile = Path.Combine(targetRime, "rime_ice.dict.yaml");
        var origFile = mainFile + ".ifb_orig";
        Directory.CreateDirectory(targetRime);

        var zip = Path.Combine(Path.GetTempPath(), $"ifboard-wanxiang-upd-{Guid.NewGuid():N}.zip");
        var staging = dictDir + ".part";
        var oldDictDir = dictDir + SafeFileReplacer.OldSuffix;

        // 启动更新前自动识别并恢复上次中途被杀残留的 .ifbold / 旧 .rollback / .part / .ifbtmp
        SafeFileReplacer.RecoverDirectorySwap(dictDir, staging, dictDir + ".rollback");
        SafeFileReplacer.RecoverFile(mainFile);

        try
        {
            async Task FetchAndUnpackAsync(RemoteRelease from)
            {
                await FetchWithClientAsync(from.DownloadUrl, zip, progress, httpClient, ct);
                if (!(await ComputeFileSha256Async(zip, ct)).Equals(from.Sha256, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidDataException("下载的万象词库和发布页给的摘要对不上，已停止更新，原来的词库没有动。");
                progress?.Report((from.SizeBytes > 0 ? from.SizeBytes : DownloadSize, "正在解包并转换万象词库…"));
                if (Directory.Exists(staging)) Directory.Delete(staging, recursive: true);
                Directory.CreateDirectory(staging);
                var verifyFixedSha = string.Equals(from.Version, Version, StringComparison.OrdinalIgnoreCase);
                await Task.Run(() => UnpackCore(zip, staging, from.Version, verifyFixedSha, ct), ct);
            }

            try
            {
                await FetchAndUnpackAsync(remote);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
            catch (Exception ex) when (remote.Source == null)
            {
                // GitHub 没下成就换国内镜像。镜像的 zip 是另外打的，要用镜像自己的摘要核对
                RemoteRelease? mirror = null;
                try
                {
                    using var owned = httpClient == null ? NewCheckClient() : null;
                    mirror = await FetchCnbReleaseAsync(httpClient ?? owned!, ct);
                }
                catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
                catch { }
                if (mirror == null || !IsSha256(mirror.Sha256) || CompareVersions(mirror.Version, remote.Version) < 0) throw new InvalidOperationException($"没能下载万象词库：{NetErrors.Describe(ex)}", ex);
                await FetchAndUnpackAsync(mirror);
                remote = mirror;
            }

            // 同目录 .ifbold 改名替换 + 失败改名退回，全部成功后才删 .ifbold
            var hadOldDict = Directory.Exists(dictDir);
            var wasActive = IsActive(targetRime);
            var movedOldDict = false;
            var deployed = false;
            using var mainSwap = new SafeFileReplacer.FileSwapSession();
            try
            {
                if (hadOldDict)
                {
                    Directory.Move(dictDir, oldDictDir);
                    movedOldDict = true;
                }
                Directory.Move(staging, dictDir);

                if (wasActive && File.Exists(origFile))
                {
                    var rebuilt = BuildMainDict(File.ReadAllText(origFile, Encoding.UTF8), remote.Version);
                    mainSwap.StageBytes(new UTF8Encoding(false).GetBytes(rebuilt), mainFile);
                    mainSwap.Apply();
                }

                if (deployAfter && wasActive)
                {
                    progress?.Report((remote.SizeBytes > 0 ? remote.SizeBytes : DownloadSize, "正在重新部署万象词库…"));
                    deployed = true;
                    await RimeProcessService.DeployOrThrowAsync();
                }

                SaveLocalMeta(new LocalMeta
                {
                    Version = remote.Version,
                    Sha256 = remote.Sha256,
                    UpdatedAt = remote.UpdatedAt,
                    Source = remote.Source
                }, dataDir);

                // 全部落盘成功后再清理 .ifbold 备份
                mainSwap.Commit();
                if (movedOldDict && Directory.Exists(oldDictDir))
                {
                    try { Directory.Delete(oldDictDir, recursive: true); } catch { }
                }
            }
            catch
            {
                // 回滚主词典文件与词典目录（全程同目录改名；失败绝不删除 .ifbold）
                mainSwap.Rollback();
                try
                {
                    if (movedOldDict && Directory.Exists(oldDictDir))
                    {
                        if (Directory.Exists(dictDir)) Directory.Delete(dictDir, recursive: true);
                        Directory.Move(oldDictDir, dictDir);
                    }
                    else if (!hadOldDict && Directory.Exists(dictDir))
                    {
                        Directory.Delete(dictDir, recursive: true);
                    }
                }
                catch { }
                // 新词库部署失败：旧文件已换回，再部署一次让输入法继续能用
                if (deployed)
                    try { await RimeProcessService.DeployAsync(); } catch { }
                throw;
            }
        }
        finally
        {
            try { if (File.Exists(zip)) File.Delete(zip); } catch { }
            try { if (Directory.Exists(staging)) Directory.Delete(staging, recursive: true); } catch { }
        }
    }

    private static async Task<string> ComputeFileSha256Async(string path, CancellationToken ct)
    {
        await using var fs = File.OpenRead(path);
        var hash = await SHA256.HashDataAsync(fs, ct);
        return System.Convert.ToHexString(hash).ToLowerInvariant();
    }

    private static async Task FetchWithClientAsync(string url, string dest, IProgress<(long, string)>? progress, HttpClient? external, CancellationToken ct)
    {
        if (external == null)
        {
            await FetchAsync(url, dest, progress, ct);
            return;
        }
        long reported = 0;
        await SafeFileReplacer.DownloadToFileWithStallTimeoutAsync(external, url, dest, ReadStallTimeoutMs, done =>
        {
            if (done - reported < 512 * 1024) return;
            reported = done;
            progress?.Report((done, "正在下载万象词库…"));
        }, ct);
    }

    public static async Task EnableAsync(IProgress<(long Done, string Stage)>? progress, CancellationToken ct)
    {
        if (!IsDownloaded()) await DownloadAsync(progress, ct);
        var switched = !IsActive();
        if (switched)
        {
            if (!File.Exists(MainFile)) throw new InvalidOperationException("没有找到雾凇词库 rime_ice.dict.yaml，请先重新安装 Ifboard。");
            var text = BuildMainDict(File.ReadAllText(MainFile, Encoding.UTF8));
            File.Copy(MainFile, OriginalFile, overwrite: true);
            WriteAtomically(MainFile, text);
        }
        progress?.Report((DownloadSize, "正在编译万象词库…"));
        try
        {
            await RimeProcessService.DeployOrThrowAsync();
        }
        catch when (switched)
        {
            // 编译不过就换回雾凇，不让输入法停在不能用的状态
            try
            {
                File.Move(OriginalFile, MainFile, overwrite: true);
                await RimeProcessService.DeployAsync();
            }
            catch { }
            throw;
        }
    }

    /// <summary>换回雾凇；<paramref name="delete"/> 时连下载好的词典一起删掉</summary>
    public static async Task DisableAsync(bool delete)
    {
        var wasActive = IsActive();
        if (wasActive)
        {
            var wanxiangMain = File.ReadAllText(MainFile, Encoding.UTF8);
            if (!File.Exists(OriginalFile)) throw new InvalidOperationException("找不到备份的雾凇词库，请重新安装 Ifboard 恢复。");
            File.Move(OriginalFile, MainFile, overwrite: true);
            try
            {
                await RimeProcessService.DeployOrThrowAsync();
            }
            catch
            {
                try
                {
                    File.Copy(MainFile, OriginalFile, overwrite: true);
                    WriteAtomically(MainFile, wanxiangMain);
                    await RimeProcessService.DeployAsync();
                }
                catch { }
                throw;
            }
        }
        // 部署成功、确定不再用它了才删
        if (!delete) return;
        if (Directory.Exists(DictDir)) Directory.Delete(DictDir, recursive: true);
        try { File.Delete(MetaFile()); } catch { }
    }

    private static void WriteAtomically(string path, string text) =>
        SafeFileReplacer.WriteTextAtomically(path, text);

    /// <summary>把雾凇主词典的 import_tables 换成万象的词典，其余（大写字母、数字等）保留</summary>
    internal static string BuildMainDict(string original, string version = Version)
    {
        var text = original.TrimStart('\uFEFF').Replace("\r\n", "\n");
        var start = text.IndexOf("\nimport_tables:", StringComparison.Ordinal);
        var end = start < 0 ? -1 : text.IndexOf("\n...", start, StringComparison.Ordinal);
        if (end < 0) throw new InvalidOperationException("rime_ice.dict.yaml 的写法不认识，没有改动。");
        var tables = string.Concat(Files.Select(f => $"  - {DirName}/{f.Name}\n"));
        return $"{Marker} {version}\n{text[..(start + 1)]}import_tables:\n{tables}{text[(end + 1)..]}";
    }

    private static async Task DownloadAsync(IProgress<(long, string)>? progress, CancellationToken ct)
    {
        Directory.CreateDirectory(Paths.RimeUserDir);
        var zip = Path.Combine(Path.GetTempPath(), $"ifboard-wanxiang-{Guid.NewGuid():N}.zip");
        var staging = DictDir + ".part";
        var oldDictDir = DictDir + SafeFileReplacer.OldSuffix;
        SafeFileReplacer.RecoverDirectorySwap(DictDir, staging, DictDir + ".rollback");
        try
        {
            Exception? first = null;
            foreach (var url in Urls)
            {
                try
                {
                    await FetchAsync(url, zip, progress, ct);
                    progress?.Report((DownloadSize, "正在处理万象词库…"));
                    if (Directory.Exists(staging)) Directory.Delete(staging, recursive: true);
                    Directory.CreateDirectory(staging);
                    await Task.Run(() => Unpack(zip, staging, ct), ct);
                    var movedOld = false;
                    try
                    {
                        if (Directory.Exists(DictDir))
                        {
                            Directory.Move(DictDir, oldDictDir);
                            movedOld = true;
                        }
                        Directory.Move(staging, DictDir);
                        if (movedOld && Directory.Exists(oldDictDir))
                            try { Directory.Delete(oldDictDir, recursive: true); } catch { }
                    }
                    catch
                    {
                        if (movedOld && Directory.Exists(oldDictDir))
                        {
                            try
                            {
                                if (Directory.Exists(DictDir)) Directory.Delete(DictDir, recursive: true);
                                Directory.Move(oldDictDir, DictDir);
                            }
                            catch { }
                        }
                        throw;
                    }
                    return;
                }
                catch (Exception ex) when (!ct.IsCancellationRequested)
                {
                    first ??= ex;
                }
            }
            throw new HttpRequestException($"GitHub 和国内镜像都没能下载：{NetErrors.Describe(first!)}", first);
        }
        finally
        {
            if (File.Exists(zip)) File.Delete(zip);
            if (Directory.Exists(staging)) Directory.Delete(staging, recursive: true);
        }
    }

    private static async Task FetchAsync(string url, string dest, IProgress<(long, string)>? progress, CancellationToken ct)
    {
        using var http = new HttpClient { Timeout = Timeout.InfiniteTimeSpan };
        http.DefaultRequestHeaders.UserAgent.ParseAdd(Paths.UserAgent);
        // 每次读取单独计时：网速慢没关系，卡住不动才算失败
        using var stall = CancellationTokenSource.CreateLinkedTokenSource(ct);
        stall.CancelAfter(ReadStallTimeoutMs);
        using var resp = await http.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, stall.Token);
        resp.EnsureSuccessStatusCode();
        await using var input = await resp.Content.ReadAsStreamAsync(stall.Token);
        await using var output = File.Create(dest);
        var buf = new byte[128 * 1024];
        long done = 0, reported = 0;
        while (true)
        {
            stall.CancelAfter(ReadStallTimeoutMs);
            var n = await input.ReadAsync(buf, stall.Token);
            if (n == 0) break;
            await output.WriteAsync(buf.AsMemory(0, n), ct);
            done += n;
            if (done - reported < 512 * 1024) continue;
            reported = done;
            progress?.Report((done, "正在下载万象词库…"));
        }
    }

    private static void Unpack(string zipPath, string dest, CancellationToken ct) =>
        UnpackCore(zipPath, dest, Version, verifyPinnedSha: true, ct);

    private static void UnpackCore(string zipPath, string dest, string version, bool verifyPinnedSha, CancellationToken ct)
    {
        using var zip = ZipFile.OpenRead(zipPath);
        foreach (var (name, sha) in Files)
        {
            ct.ThrowIfCancellationRequested();
            var entry = zip.GetEntry($"dicts/{name}.dict.yaml") ?? throw new InvalidDataException($"下载的文件里没有词典 {name}");
            using var hash = SHA256.Create();
            using (var raw = entry.Open())
            using (var input = new CryptoStream(raw, hash, CryptoStreamMode.Read))
            using (var output = File.Create(Path.Combine(dest, name + ".dict.yaml")))
            {
                // 基础词库一百多万条、本来就没有重复，不进内存去重
                Convert(name, input, output, dedupe: name != "jichu", version: version);
            }
            if (verifyPinnedSha && !System.Convert.ToHexString(hash.Hash!).Equals(sha, StringComparison.OrdinalIgnoreCase))
                throw new InvalidDataException("词典校验失败，请重试");
        }
    }

    private const string Toned = "āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüńňǹḿ";
    private const string Plain = "aaaaeeeeiiiioooouuuuvvvvvnnnm";

    /// <summary>hǎo → hao，lǜ → lv；和雾凇词库的写法一致</summary>
    internal static string StripTone(string code)
    {
        var sb = new StringBuilder(code.Length);
        foreach (var c in code)
        {
            if (c < 0x80) { sb.Append(c); continue; }
            var i = Toned.IndexOf(c);
            if (i >= 0) sb.Append(Plain[i]);
            else if (c is not ('\u0300' or '\u0301' or '\u0304' or '\u030C')) sb.Append(c); // 单独的声调符号直接去掉
        }
        return sb.ToString();
    }

    /// <summary>
    /// 万象给「嗯」「哼」标了不带元音的读音（n、ng、hm……）。留着的话，双拼打到第三键就会拆成「n + 两键」，
    /// 「ni h」的第一个候选变成「嗯长」。改成雾凇的写法 en、heng、mu（和安卓端一致）
    /// </summary>
    internal static string FixSyllables(string code)
    {
        var padded = " " + code + " ";
        if (!NoVowel.Keys.Any(k => padded.Contains(k, StringComparison.Ordinal))) return code;
        return string.Join(' ', code.Split(' ').Select(s => NoVowel.GetValueOrDefault(" " + s + " ", s)));
    }

    private static readonly Dictionary<string, string> NoVowel = new(StringComparer.Ordinal)
        { [" n "] = "en", [" ng "] = "en", [" m "] = "mu", [" hm "] = "heng", [" hng "] = "heng" };

    /// <summary>转换规则改了就加一，以前下载好的词典会在启动后按新规则重写，不用重新下载</summary>
    private const string Head = "# Ifboard 2";

    private static bool Outdated(string file) => File.ReadLines(file).FirstOrDefault() != Head;

    public static bool NeedsRepair(string? rimeDir = null) =>
        IsDownloaded(rimeDir) && Outdated(Path.Combine(rimeDir ?? Paths.RimeUserDir, DirName, "zi.dict.yaml"));

    /// <summary>以前的版本转换好的词典，按现在的规则再过一遍；返回要不要重新部署</summary>
    public static bool Repair(string? rimeDir = null, string? dataDir = null)
    {
        if (!NeedsRepair(rimeDir)) return false;
        var version = ReadLocalMeta(rimeDir, dataDir)?.Version ?? Version;
        // zi 放最后：中途被打断的话，下次启动会接着做
        foreach (var name in Files.Select(f => f.Name).OrderBy(n => n == "zi"))
        {
            var file = Path.Combine(rimeDir ?? Paths.RimeUserDir, DirName, name + ".dict.yaml");
            if (!Outdated(file)) continue;
            using (var input = File.OpenRead(file))
            using (var output = File.Create(file + ".tmp"))
                Convert(name, input, output, dedupe: name != "jichu", version);
            File.Move(file + ".tmp", file, true);
        }
        return IsActive(rimeDir);
    }

    /// <summary>「词、带声调编码、权重、说明」→ 雾凇格式。读到文件末尾，供调用方校验整个文件</summary>
    internal static void Convert(string name, Stream input, Stream output, bool dedupe, string version = Version)
    {
        using var writer = new StreamWriter(output, new UTF8Encoding(false), 64 * 1024, leaveOpen: true) { NewLine = "\n" };
        writer.Write($"{Head}\n---\nname: {name}\nversion: \"{version}\"\nsort: by_weight\n...\n");
        // 去掉声调后，同一个字的几个读音会变成同一条，只留权重最大的；按首次出现的顺序写出
        var order = new List<string>();
        var weights = new Dictionary<string, int>(StringComparer.Ordinal);
        using var reader = new StreamReader(input, Encoding.UTF8, true, 64 * 1024, leaveOpen: true);
        var body = false;
        while (reader.ReadLine() is { } line)
        {
            if (!body) { body = line == "..."; continue; }
            if (line.Length == 0 || line[0] == '#') continue;
            var a = line.Split('\t');
            if (a.Length < 2) continue;
            var key = a[0] + "\t" + FixSyllables(StripTone(a[1]));
            var digits = a.Length > 2 ? new string(a[2].TakeWhile(char.IsAsciiDigit).ToArray()) : "";
            var weight = int.TryParse(digits, out var w) ? w : 0;
            if (!dedupe) { writer.WriteLine($"{key}\t{weight}"); continue; }
            if (!weights.TryGetValue(key, out var old)) { order.Add(key); weights[key] = weight; }
            else if (weight > old) weights[key] = weight;
        }
        foreach (var key in order) writer.WriteLine($"{key}\t{weights[key]}");
    }
}
