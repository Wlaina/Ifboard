using System.IO;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace IfboardWin.Services;

/// <summary>
/// 雾凇词库更新（与安卓 RimeIceDict.kt 同一套做法）：
/// 看上游最近一次改动词典的提交，逐个比对内容摘要，只下载有变化的词典；
/// GitHub 的查询次数用完时，从不占次数的网页提交记录拿提交号，再向 jsDelivr 要这个提交的大小和 SHA-256；
/// 下载后核对摘要，再一起替换，任何一步失败都换回原来的。不碰 *.custom.yaml、短语和学过的词。
/// 上游的正式发布常常落后好几个月，所以不看 Release，否则会把新词库换成旧的。
/// </summary>
public static class RimeIceDictUpdater
{
    private const string Repo = "iDvel/rime-ice";
    internal const string CommitApi = "https://api.github.com/repos/" + Repo + "/commits?path=cn_dicts&per_page=1";
    internal const string TreeApi = "https://api.github.com/repos/" + Repo + "/git/trees/";

    /// <summary>网页上的提交记录，不占 GitHub 的查询次数</summary>
    internal const string CommitFeed = "https://github.com/" + Repo + "/commits/main/cn_dicts.atom";
    internal const string JsDelivrVersions = "https://data.jsdelivr.com/v1/packages/gh/" + Repo;

    internal static readonly string[] DictFiles =
        ["8105.dict.yaml", "41448.dict.yaml", "base.dict.yaml", "ext.dict.yaml", "tencent.dict.yaml", "others.dict.yaml"];

    /// <param name="GitSha1">GitHub 给的摘要</param>
    /// <param name="Sha256">jsDelivr 给的摘要；两个摘要总有一个</param>
    public sealed record RemoteFile(string Name, long SizeBytes, string? GitSha1, string? Sha256 = null);

    /// <param name="TagName">词典最后一次改动的日期</param>
    /// <param name="Commit">对应的提交</param>
    /// <param name="Files">内容和本机不一样、需要下载的词典；空的就是已经最新</param>
    public sealed record RemoteRelease(string TagName, string Commit, IReadOnlyList<RemoteFile> Files)
    {
        public long TotalBytes => Files.Sum(f => f.SizeBytes);
    }

    private static HttpClient NewClient(TimeSpan timeout)
    {
        var http = new HttpClient { Timeout = timeout };
        http.DefaultRequestHeaders.UserAgent.ParseAdd(Paths.UserAgent);
        return http;
    }

    public static async Task<RemoteRelease> CheckUpdateAsync(HttpClient? httpClient = null, CancellationToken ct = default, string? rimeDir = null)
    {
        var cnDir = Path.Combine(rimeDir ?? Paths.RimeUserDir, "cn_dicts");
        // 若上次更新中途被杀留下 .ifbold / .ifbtmp，先自动恢复再核对摘要
        SafeFileReplacer.RecoverDirectory(cnDir);

        using var owned = httpClient == null ? NewClient(TimeSpan.FromSeconds(20)) : null;
        var http = httpClient ?? owned!;
        Exception github;
        try { return await CheckGithubAsync(http, cnDir, ct); }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch (Exception ex) { github = ex; }

        try { return await CheckFeedAsync(http, cnDir, ct); }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch { }

        RemoteRelease? tagged;
        try { tagged = await CheckTagAsync(http, cnDir, ct); }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch { throw NetErrors.AllSourcesFailed(github); }
        // 正式发布常落后好几个月：备用源上没有更新的，不等于已经最新，不能说「已是最新」
        return tagged ?? throw new HttpRequestException(
            (NetErrors.IsRateLimited(github) ? "GitHub 请求已达上限" : "无法连接 GitHub") + "，备用源暂无更新版本，请稍后重试。", github);
    }

    private static async Task<RemoteRelease> CheckGithubAsync(HttpClient http, string cnDir, CancellationToken ct)
    {
        using var commits = JsonDocument.Parse(await http.GetStringAsync(CommitApi, ct));
        var head = commits.RootElement[0];
        var sha = head.GetProperty("sha").GetString()!;
        var date = head.GetProperty("commit").GetProperty("committer").GetProperty("date").GetString() ?? "";
        using var tree = JsonDocument.Parse(await http.GetStringAsync(TreeApi + sha + "?recursive=1", ct));
        var files = new List<RemoteFile>();
        foreach (var item in tree.RootElement.GetProperty("tree").EnumerateArray())
        {
            var path = item.GetProperty("path").GetString() ?? "";
            if (!path.StartsWith("cn_dicts/", StringComparison.Ordinal)) continue;
            var name = path["cn_dicts/".Length..];
            if (DictFiles.Contains(name))
                files.Add(new RemoteFile(name, item.GetProperty("size").GetInt64(), item.GetProperty("sha").GetString()!));
        }
        return new RemoteRelease(date.Length >= 10 ? date[..10] : sha[..7], sha, await ChangedAsync(cnDir, files, ct));
    }

    private static async Task<RemoteRelease> CheckFeedAsync(HttpClient http, string cnDir, CancellationToken ct)
    {
        var (commit, date) = ParseCommitFeed(await http.GetStringAsync(CommitFeed, ct));
        var files = ParseJsDelivrFiles(await http.GetStringAsync($"{JsDelivrVersions}@{commit}?structure=flat", ct));
        return new RemoteRelease(date, commit, await ChangedAsync(cnDir, files, ct));
    }

    /// <summary>GitHub 完全连不上时，只能看 jsDelivr 上最新的正式发布；没有比本机新就返回 null</summary>
    private static async Task<RemoteRelease?> CheckTagAsync(HttpClient http, string cnDir, CancellationToken ct)
    {
        using var doc = JsonDocument.Parse(await http.GetStringAsync(JsDelivrVersions, ct));
        var tag = doc.RootElement.GetProperty("versions").EnumerateArray()
            .Select(v => v.GetProperty("version").GetString() ?? "")
            .Where(v => DateTag.IsMatch(v)).Max(StringComparer.Ordinal) ?? throw new InvalidDataException("备用源没有给出词库版本。");
        if (string.CompareOrdinal(tag.Replace('.', '-'), LocalDate(cnDir)) <= 0) return null;
        var files = ParseJsDelivrFiles(await http.GetStringAsync($"{JsDelivrVersions}@{tag}?structure=flat", ct));
        return new RemoteRelease(tag.Replace('.', '-'), tag, await ChangedAsync(cnDir, files, ct));
    }

    private static readonly Regex DateTag = new(@"^\d{4}\.\d{2}\.\d{2}$", RegexOptions.CultureInvariant);
    private static readonly Regex DictVersion = new("""^version:\s*["']?(\d{4})[.\-](\d{2})[.\-](\d{2})""", RegexOptions.CultureInvariant);
    private static readonly Regex FeedCommit = new(@"<entry>.*?Commit/([0-9a-f]{40})</id>.*?<updated>(\d{4}-\d{2}-\d{2})", RegexOptions.Singleline | RegexOptions.CultureInvariant);

    internal static (string Commit, string Date) ParseCommitFeed(string atom) =>
        FeedCommit.Match(atom) is { Success: true } m
            ? (m.Groups[1].Value, m.Groups[2].Value)
            : throw new InvalidDataException("GitHub 的提交记录看不懂。");

    /// <summary>jsDelivr 的文件清单：大小和 base64 的 SHA-256。6 个词典缺一个就不认</summary>
    internal static List<RemoteFile> ParseJsDelivrFiles(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var files = new List<RemoteFile>();
        foreach (var item in doc.RootElement.GetProperty("files").EnumerateArray())
        {
            var path = item.GetProperty("name").GetString() ?? "";
            const string dir = "/cn_dicts/";
            if (!path.StartsWith(dir, StringComparison.Ordinal) || !DictFiles.Contains(path[dir.Length..])) continue;
            var hash = new byte[33];
            if (!Convert.TryFromBase64String(item.GetProperty("hash").GetString() ?? "", hash, out var n) || n != 32)
                throw new InvalidDataException("备用源没有给出校验信息。");
            files.Add(new RemoteFile(path[dir.Length..], item.GetProperty("size").GetInt64(), null, Convert.ToHexString(hash, 0, 32).ToLowerInvariant()));
        }
        return files.Count == DictFiles.Length ? files : throw new InvalidDataException("备用源的词库不完整。");
    }

    /// <summary>本机词典里最新的日期（yyyy-MM-dd），版本号写在词典开头、「...」之前</summary>
    internal static string LocalDate(string cnDir)
    {
        var max = "";
        foreach (var name in DictFiles)
        {
            var path = Path.Combine(cnDir, name);
            if (!File.Exists(path)) continue;
            var m = File.ReadLines(path).TakeWhile(l => l.TrimEnd() != "...").Select(l => DictVersion.Match(l)).FirstOrDefault(x => x.Success);
            if (m == null) continue;
            var date = $"{m.Groups[1].Value}-{m.Groups[2].Value}-{m.Groups[3].Value}";
            if (string.CompareOrdinal(date, max) > 0) max = date;
        }
        return max;
    }

    private static async Task<List<RemoteFile>> ChangedAsync(string cnDir, IEnumerable<RemoteFile> files, CancellationToken ct)
    {
        var changed = new List<RemoteFile>();
        foreach (var file in files)
            if (!await MatchesAsync(Path.Combine(cnDir, file.Name), file, ct)) changed.Add(file);
        return changed;
    }

    public static bool HasUpdateAvailable(RemoteRelease remote) => remote.Files.Count > 0;

    private static async Task<bool> MatchesAsync(string path, RemoteFile file, CancellationToken ct)
    {
        var info = new FileInfo(path);
        if (!info.Exists || info.Length != file.SizeBytes) return false;
        if (file.GitSha1 != null) return (await GitSha1Async(path, ct)).Equals(file.GitSha1, StringComparison.OrdinalIgnoreCase);
        await using var fs = File.OpenRead(path);
        return file.Sha256 != null &&
               Convert.ToHexString(await SHA256.HashDataAsync(fs, ct)).Equals(file.Sha256, StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>Git 给文件算的摘要：sha1("blob 长度\0" + 内容)</summary>
    internal static async Task<string> GitSha1Async(string path, CancellationToken ct = default)
    {
        using var sha = IncrementalHash.CreateHash(HashAlgorithmName.SHA1);
        await using var fs = File.OpenRead(path);
        sha.AppendData(Encoding.ASCII.GetBytes($"blob {fs.Length}\0"));
        var buf = new byte[256 * 1024];
        int n;
        while ((n = await fs.ReadAsync(buf, ct)) > 0) sha.AppendData(buf, 0, n);
        return Convert.ToHexString(sha.GetHashAndReset()).ToLowerInvariant();
    }

    public static Task UpdateFromReleaseAsync(
        RemoteRelease remote,
        IProgress<string>? progress = null,
        HttpClient? httpClient = null,
        string? rimeDir = null,
        bool deployAfter = true,
        CancellationToken ct = default) =>
        UpdateFromReleaseCoreAsync(remote, progress, httpClient, rimeDir, deployAfter, SafeFileReplacer.DefaultReadStallTimeoutMs, null, ct);

    internal static async Task UpdateFromReleaseCoreAsync(
        RemoteRelease remote,
        IProgress<string>? progress,
        HttpClient? httpClient,
        string? rimeDir,
        bool deployAfter,
        int readStallTimeoutMs,
        Action<string>? beforeMoveTarget,
        CancellationToken ct)
    {
        var targetRime = rimeDir ?? Paths.RimeUserDir;
        var cnDir = Path.Combine(targetRime, "cn_dicts");
        Directory.CreateDirectory(cnDir);
        // 启动更新前自动识别并处理上次中途被杀残留的 .ifbold / .ifbtmp
        SafeFileReplacer.RecoverDirectory(cnDir);
        if (remote.Files.Count == 0) return;

        var staging = Path.Combine(Path.GetTempPath(), $"ifb-rimeice-{Guid.NewGuid():N}");
        Directory.CreateDirectory(staging);
        // 每次读取正文单独做 30 秒无新数据超时，不使用固定总时长掐断慢速下载
        using var owned = httpClient == null ? NewClient(Timeout.InfiniteTimeSpan) : null;
        var http = httpClient ?? owned!;
        try
        {
            for (var i = 0; i < remote.Files.Count; i++)
            {
                ct.ThrowIfCancellationRequested();
                progress?.Report($"正在下载雾凇词库（{i + 1} / {remote.Files.Count}）…");
                await DownloadAsync(http, remote.Commit, remote.Files[i], Path.Combine(staging, remote.Files[i].Name), readStallTimeoutMs, ct);
            }

            progress?.Report("正在替换词典…");
            using (var swap = new SafeFileReplacer.FileSwapSession())
            {
                foreach (var file in remote.Files)
                    swap.StageCopy(Path.Combine(staging, file.Name), Path.Combine(cnDir, file.Name));
                swap.Apply(beforeMoveTarget);
                swap.Commit();
            }

            if (deployAfter && !WanxiangDictService.IsActive(targetRime))
            {
                progress?.Report("正在重新部署…");
                await RimeProcessService.DeployOrThrowAsync();
            }
        }
        finally
        {
            try { Directory.Delete(staging, recursive: true); } catch { }
        }
    }

    private static async Task DownloadAsync(
        HttpClient http,
        string commit,
        RemoteFile file,
        string dest,
        int readStallTimeoutMs,
        CancellationToken ct)
    {
        Exception? first = null;
        foreach (var url in new[]
                 {
                     $"https://raw.githubusercontent.com/{Repo}/{commit}/cn_dicts/{file.Name}",
                     $"https://cdn.jsdelivr.net/gh/{Repo}@{commit}/cn_dicts/{file.Name}",
                     $"https://fastly.jsdelivr.net/gh/{Repo}@{commit}/cn_dicts/{file.Name}"
                 })
        {
            try
            {
                await SafeFileReplacer.DownloadToFileWithStallTimeoutAsync(http, url, dest, readStallTimeoutMs, null, ct);
                if (await MatchesAsync(dest, file, ct)) return;
                SafeFileReplacer.TryDeleteFile(dest);
                throw new InvalidDataException($"{file.Name} 下载的内容不完整，已停止更新，原来的词库没有动。");
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
            catch (Exception ex) { first ??= ex; }
        }
        throw first is InvalidDataException ? first : new HttpRequestException($"没能下载雾凇词库：{NetErrors.Describe(first!)}", first);
    }
}
