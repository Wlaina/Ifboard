using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using IfboardWin.Models;

namespace IfboardWin.Services;

public static class GrammarModelService
{
    public const string ReleaseApiUrl =
        "https://api.github.com/repos/amzxyz/rime-wanxiang-data/releases/tags/LTS";

    public const string DirectFallbackUrl =
        "https://github.com/amzxyz/rime-wanxiang-data/releases/download/LTS/wanxiang-lts-zh-hans.gram";

    private const string CnbWebBase = "https://cnb.cool";

    public const string CnbReleaseApiUrl =
        "https://cnb.cool/amzxyz/rime-wanxiang/-/releases/tags/model";

    private const string ModelFileName = "wanxiang-lts-zh-hans.gram";

    /// <summary>
    /// Qwen 小模型：LufsX/rime 仓库里的文件（GPL-3.0），没有发布页。平时去查最新的那次提交；
    /// 第一次下载时查不到（接口限流、作者挪了文件），就用这里记的这次提交，地址带提交号，不会变
    /// </summary>
    internal static readonly GrammarRemoteInfo QwenModel = new(
        "https://raw.githubusercontent.com/LufsX/rime/62e9db4a91b40b147cc71e089f9726d86abf50b8/qwen-zh-hans.gram",
        21_443_628,
        "a8f3b5ca80dd1754b103bb760b24472a022bf45bc6d2f5f3f9bd60c1726ab173",
        "2026-12-13");

    private const string QwenFileName = "qwen-zh-hans.gram";
    private const string QwenApi = "https://api.github.com/repos/LufsX/rime";
    private const string QwenUnavailable = "暂时无法检查更新，已安装内容仍可使用。";

    /// <summary>万象有三百多兆，小模型二十来兆：看大小就分得清，手动放进来的也认得</summary>
    internal static GrammarKind KindOfSize(long bytes) =>
        bytes < 100L * 1024 * 1024 ? GrammarKind.Qwen : GrammarKind.Wanxiang;

    /// <summary>现在装着哪个；没装就是 null</summary>
    public static GrammarKind? InstalledKind() =>
        IsLocalModelValid() ? KindOfSize(GetLocalModelSizeBytes()) : null;

    public static string NameOf(GrammarKind kind) => kind == GrammarKind.Qwen ? "Qwen 小模型" : "万象语法模型";

    /// <summary>下载前显示的大小</summary>
    public static string SizeOf(GrammarKind kind) => kind == GrammarKind.Qwen ? "约 20 MB" : "约 366 MB";

    private const string HeaderMagic = "Rime::Grammar/";
    private const int MaxTransferAttempts = 6;
    private const int ReadStallTimeoutMs = 30_000;
    private const int MetadataTimeoutMs = 15_000;

    private static readonly HttpClient Http = CreateHttpClient();

    private static HttpClient CreateHttpClient()
    {
        var handler = new HttpClientHandler
        {
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate
        };
        var client = new HttpClient(handler)
        {
            // 大文件流式传输改为每次 ReadAsync 独立超时，避免慢速网络超过固定总时长被 HttpClient 强行掐断
            Timeout = Timeout.InfiniteTimeSpan
        };
        client.DefaultRequestHeaders.UserAgent.ParseAdd(Paths.UserAgent);
        return client;
    }

    public static bool IsLocalModelValid()
    {
        var path = Paths.GrammarFile;
        SafeFileReplacer.RecoverFile(path);
        if (!File.Exists(path)) return false;
        var info = new FileInfo(path);
        if (info.Length < 1024 * 1024) return false;
        return VerifyGrammarHeader(path);
    }

    public static long GetLocalModelSizeBytes() =>
        File.Exists(Paths.GrammarFile) ? new FileInfo(Paths.GrammarFile).Length : 0;

    public static long GetPendingPartSizeBytes() =>
        File.Exists(Paths.GrammarPartFile) ? new FileInfo(Paths.GrammarPartFile).Length : 0;

    public static GrammarMeta? ReadLocalMeta()
    {
        try
        {
            if (!File.Exists(Paths.GrammarMetaFile)) return null;
            var json = File.ReadAllText(Paths.GrammarMetaFile, Encoding.UTF8);
            return JsonSerializer.Deserialize<GrammarMeta>(json);
        }
        catch
        {
            return null;
        }
    }

    /// <summary>已经装着的那个模型的最新版</summary>
    public static Task<GrammarRemoteInfo> FetchInstalledRemoteInfoAsync(CancellationToken ct = default) =>
        FetchRemoteInfoAsync(InstalledKind() ?? GrammarKind.Wanxiang, ct);

    public static Task<GrammarRemoteInfo> FetchRemoteInfoAsync(GrammarKind kind, CancellationToken ct = default) =>
        kind == GrammarKind.Qwen ? FetchQwenRemoteInfoAsync(ct) : FetchRemoteInfoAsync(ct);

    /// <summary>小模型只在仓库的文件列表里：查这个文件现在的摘要，下载地址用最后改它的那次提交，中途再变也不会下错</summary>
    private static async Task<GrammarRemoteInfo> FetchQwenRemoteInfoAsync(CancellationToken ct) =>
        ParseQwen(await GithubApiAsync($"{QwenApi}/contents/{QwenFileName}", ct),
            await GithubApiAsync($"{QwenApi}/commits?path={QwenFileName}&per_page=1", ct));

    internal static GrammarRemoteInfo ParseQwen(string contents, string commits)
    {
        using var file = JsonDocument.Parse(contents);
        using var log = JsonDocument.Parse(commits);
        if (file.RootElement.ValueKind != JsonValueKind.Object || log.RootElement.ValueKind != JsonValueKind.Array ||
            log.RootElement.GetArrayLength() == 0 ||
            !file.RootElement.TryGetProperty("sha", out var sha) || sha.GetString() is not { Length: 40 } digest ||
            !file.RootElement.TryGetProperty("size", out var sz) || sz.GetInt64() is var size && (size <= 0 || KindOfSize(size) != GrammarKind.Qwen))
            throw new InvalidOperationException(QwenUnavailable);
        var last = log.RootElement[0];
        var date = last.GetProperty("commit").GetProperty("committer").GetProperty("date").GetString() ?? "";
        return new GrammarRemoteInfo(
            $"https://raw.githubusercontent.com/LufsX/rime/{last.GetProperty("sha").GetString()}/{QwenFileName}",
            file.RootElement.GetProperty("size").GetInt64(), digest, date.Length > 10 ? date[..10] : date);
    }

    private static async Task<string> GithubApiAsync(string url, CancellationToken ct)
    {
        using var reqCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        reqCts.CancelAfter(MetadataTimeoutMs);
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        req.Headers.Accept.ParseAdd("application/vnd.github+json");
        try
        {
            using var resp = await Http.SendAsync(req, HttpCompletionOption.ResponseContentRead, reqCts.Token);
            if (resp.StatusCode is HttpStatusCode.Forbidden or HttpStatusCode.TooManyRequests)
                throw new HttpRequestException($"GitHub API 访问受限（HTTP {(int)resp.StatusCode}），请稍后再试。", null, resp.StatusCode);
            if (!resp.IsSuccessStatusCode) throw new InvalidOperationException(QwenUnavailable);
            return await resp.Content.ReadAsStringAsync(reqCts.Token);
        }
        catch (OperationCanceledException ex) when (!ct.IsCancellationRequested)
        {
            throw new HttpRequestException("连接 GitHub 查询模型版本超时，请检查网络连接后重试。", ex);
        }
    }

    private static async Task<GrammarRemoteInfo> FetchRemoteInfoAsync(CancellationToken ct = default)
    {
        try
        {
            return await FetchGithubRemoteInfoAsync(ct);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception ghEx)
        {
            try
            {
                return await FetchCnbRemoteInfoAsync(ct);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch
            {
                throw NetErrors.AllSourcesFailed(ghEx);
            }
        }
    }

    private static async Task<GrammarRemoteInfo> FetchGithubRemoteInfoAsync(CancellationToken ct)
    {
        using var reqCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        reqCts.CancelAfter(MetadataTimeoutMs);

        using var req = new HttpRequestMessage(HttpMethod.Get, ReleaseApiUrl);
        req.Headers.Accept.ParseAdd("application/vnd.github+json");

        HttpResponseMessage resp;
        try
        {
            resp = await Http.SendAsync(req, HttpCompletionOption.ResponseContentRead, reqCts.Token);
        }
        catch (TaskCanceledException ex) when (!ct.IsCancellationRequested)
        {
            throw new HttpRequestException("连接 GitHub 查询模型版本超时，请检查网络连接后重试。", ex);
        }
        catch (HttpRequestException ex)
        {
            throw new HttpRequestException($"无法连接 GitHub 仓库：{ex.Message}", ex);
        }

        using (resp)
        {
            if (!resp.IsSuccessStatusCode)
            {
                var code = (int)resp.StatusCode;
                if (resp.StatusCode is HttpStatusCode.Forbidden or HttpStatusCode.TooManyRequests)
                    throw new HttpRequestException($"GitHub API 访问受限（HTTP {code}）。", null, resp.StatusCode);
                if (resp.StatusCode == HttpStatusCode.NotFound)
                    throw new HttpRequestException("未找到 amzxyz/rime-wanxiang-data LTS Release 页面（HTTP 404）。", null, resp.StatusCode);
                throw new HttpRequestException($"查询 GitHub 语法模型失败（HTTP {code} {resp.ReasonPhrase}）。", null, resp.StatusCode);
            }

            var body = await resp.Content.ReadAsStringAsync(reqCts.Token);
            using var doc = JsonDocument.Parse(body);
            if (!doc.RootElement.TryGetProperty("assets", out var assets) || assets.ValueKind != JsonValueKind.Array)
                throw new InvalidOperationException("GitHub Release 返回中未找到 assets 字段。");

            foreach (var asset in assets.EnumerateArray())
            {
                var name = asset.GetProperty("name").GetString();
                if (!string.Equals(name, ModelFileName, StringComparison.Ordinal))
                    continue;

                var url = asset.GetProperty("browser_download_url").GetString() ?? DirectFallbackUrl;
                var size = asset.TryGetProperty("size", out var sz) ? sz.GetInt64() : 0L;
                var updatedAt = asset.TryGetProperty("updated_at", out var upd) ? (upd.GetString() ?? "") : "";
                string? sha256 = null;
                if (asset.TryGetProperty("digest", out var dig) && dig.ValueKind == JsonValueKind.String)
                {
                    var raw = dig.GetString();
                    if (!string.IsNullOrEmpty(raw) && raw.StartsWith("sha256:", StringComparison.OrdinalIgnoreCase))
                        sha256 = raw["sha256:".Length..].Trim().ToLowerInvariant();
                }

                return new GrammarRemoteInfo(url, size, sha256, updatedAt, "GitHub");
            }

            throw new InvalidOperationException($"未在 amzxyz/rime-wanxiang-data LTS 中找到 {ModelFileName}。");
        }
    }

    private static async Task<GrammarRemoteInfo> FetchCnbRemoteInfoAsync(CancellationToken ct)
    {
        using var reqCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        reqCts.CancelAfter(MetadataTimeoutMs);

        using var req = new HttpRequestMessage(HttpMethod.Get, CnbReleaseApiUrl);
        req.Headers.Accept.ParseAdd("application/vnd.cnb.web+json");

        using var resp = await Http.SendAsync(req, HttpCompletionOption.ResponseContentRead, reqCts.Token);
        if (!resp.IsSuccessStatusCode)
            throw new HttpRequestException($"CNB 国内镜像返回 HTTP {(int)resp.StatusCode}", null, resp.StatusCode);

        var body = await resp.Content.ReadAsStringAsync(reqCts.Token);
        using var doc = JsonDocument.Parse(body);
        if (!doc.RootElement.TryGetProperty("release", out var release) ||
            !release.TryGetProperty("assets", out var assets) ||
            assets.ValueKind != JsonValueKind.Array)
        {
            throw new InvalidOperationException("CNB 镜像返回中未找到 release.assets 字段。");
        }

        foreach (var asset in assets.EnumerateArray())
        {
            var name = asset.TryGetProperty("name", out var n) ? n.GetString() : null;
            if (!string.Equals(name, ModelFileName, StringComparison.Ordinal))
                continue;

            var path = asset.TryGetProperty("path", out var p) ? p.GetString() : null;
            if (string.IsNullOrWhiteSpace(path)) continue;
            var url = path.StartsWith("http", StringComparison.OrdinalIgnoreCase) ? path : CnbWebBase + path;
            var size = asset.TryGetProperty("size_in_byte", out var sb)
                ? sb.GetInt64()
                : (asset.TryGetProperty("size", out var sz) ? sz.GetInt64() : 0L);
            var updatedAt = asset.TryGetProperty("updated_at", out var upd) ? (upd.GetString() ?? "") : "";
            string? sha256 = null;
            if (asset.TryGetProperty("hash_algo", out var algo) &&
                string.Equals(algo.GetString(), "sha256", StringComparison.OrdinalIgnoreCase) &&
                asset.TryGetProperty("hash_value", out var hv))
            {
                var raw = hv.GetString()?.Trim().ToLowerInvariant();
                if (!string.IsNullOrEmpty(raw) && raw.Length == 64)
                    sha256 = raw;
            }

            return new GrammarRemoteInfo(url, size, sha256, updatedAt, "CNB 国内镜像");
        }

        throw new InvalidOperationException($"CNB 国内镜像中未找到 {ModelFileName}。");
    }

    public static bool HasUpdateAvailable(GrammarRemoteInfo remote)
    {
        if (!IsLocalModelValid()) return true;
        // GitHub 对小模型给的是 git 的文件摘要，存的记录里可能是另一种，直接算一遍（二十来兆，很快）
        if (remote.Sha256 is { Length: 40 } git)
            return GetLocalModelSizeBytes() != remote.SizeBytes ||
                   !string.Equals(git, GitBlobSha(Paths.GrammarFile), StringComparison.OrdinalIgnoreCase);
        var localMeta = ReadLocalMeta();
        if (localMeta == null)
        {
            // 若是安装器预装的离线模型且无元数据时，用精确字节数粗略对照一次；字节不一致则提示更新
            var localLen = GetLocalModelSizeBytes();
            return remote.SizeBytes > 0 && localLen != remote.SizeBytes;
        }

        if (!string.IsNullOrEmpty(remote.Sha256) && !string.IsNullOrEmpty(localMeta.Sha256))
            return !string.Equals(remote.Sha256, localMeta.Sha256, StringComparison.OrdinalIgnoreCase);

        return remote.SizeBytes > 0 && localMeta.SizeBytes != remote.SizeBytes;
    }

    public static async Task DownloadAndInstallAsync(
        GrammarRemoteInfo? remoteInfo = null,
        IProgress<(long Downloaded, long Total, double BytesPerSec, string Stage)>? progress = null,
        CancellationToken ct = default,
        bool deployAfter = true,
        GrammarKind kind = GrammarKind.Wanxiang)
    {
        Directory.CreateDirectory(Paths.RimeUserDir);
        Directory.CreateDirectory(Paths.IfboardDataDir);
        // 若上次替换中途被杀留下 .ifbold，先自动恢复再开始
        SafeFileReplacer.RecoverFile(Paths.GrammarFile);

        if (remoteInfo is { SizeBytes: > 0 }) kind = KindOfSize(remoteInfo.SizeBytes);
        var name = NameOf(kind);
        progress?.Report((0, 0, 0, $"正在查询{name}版本信息..."));
        var info = remoteInfo ?? await TryFetchOrFallbackAsync(kind, ct);

        var partPath = Paths.GrammarPartFile;
        var partTagPath = partPath + ".tag";
        var remoteTag = !string.IsNullOrEmpty(info.Sha256) ? info.Sha256 : info.UpdatedAt;
        if (File.Exists(partPath) && !string.IsNullOrEmpty(remoteTag))
        {
            var prevTag = File.Exists(partTagPath) ? File.ReadAllText(partTagPath, Encoding.UTF8).Trim() : "";
            if (!string.Equals(prevTag, remoteTag, StringComparison.OrdinalIgnoreCase))
            {
                File.Delete(partPath);
                if (File.Exists(partTagPath)) File.Delete(partTagPath);
            }
        }
        if (!string.IsNullOrEmpty(remoteTag))
            File.WriteAllText(partTagPath, remoteTag, new UTF8Encoding(false));

        info = await TransferWithRetryAsync(info, kind, partPath, partTagPath, progress, ct);

        var partSize = new FileInfo(partPath).Length;
        var verifyTotal = info.SizeBytes > 0 ? info.SizeBytes : partSize;
        progress?.Report((verifyTotal, verifyTotal, 0, "正在校验文件..."));
        if (!VerifyGrammarHeader(partPath))
        {
            File.Delete(partPath);
            if (File.Exists(partTagPath)) File.Delete(partTagPath);
            throw new InvalidOperationException("下载的文件不是有效的 Rime 语法模型（缺少 Rime::Grammar/ 头）。");
        }

        var actualSha = info.Sha256 is { Length: 40 } ? GitBlobSha(partPath) : await ComputeSha256Async(partPath, ct);
        if (!string.IsNullOrEmpty(info.Sha256) &&
            !string.Equals(actualSha, info.Sha256, StringComparison.OrdinalIgnoreCase))
        {
            File.Delete(partPath);
            if (File.Exists(partTagPath)) File.Delete(partTagPath);
            throw new InvalidOperationException(
                $"文件校验失败：期望 {info.Sha256[..12]}...，实际 {actualSha[..12]}...");
        }

        progress?.Report((verifyTotal, verifyTotal, 0, deployAfter ? "正在替换模型、启用配置并重新部署..." : "正在替换模型并启用配置..."));
        await RimeProcessService.StopEngineAsync();

        long finalLen;
        try
        {
            using var swap = new SafeFileReplacer.FileSwapSession();
            swap.StageMove(partPath, Paths.GrammarFile);
            swap.Apply();

            finalLen = new FileInfo(Paths.GrammarFile).Length;
            SaveMeta(new GrammarMeta
            {
                Sha256 = actualSha,
                UpdatedAt = info.UpdatedAt,
                SizeBytes = finalLen
            });
            // 下载完成后自动启用语法模型配置，再随下方部署生效
            RimeConfigService.SetGrammarEnabled(true);
            swap.Commit();
            if (File.Exists(partTagPath)) File.Delete(partTagPath);
        }
        finally
        {
            await RimeProcessService.EnsureEngineRunningAsync();
        }

        if (deployAfter)
        {
            await RimeProcessService.DeployOrThrowAsync();
            progress?.Report((finalLen, finalLen, 0, $"{name}已启用并部署完成"));
        }
        else
        {
            progress?.Report((finalLen, finalLen, 0, $"{name}已替换，等待统一部署..."));
        }
    }

    public static async Task DeleteLocalModelAsync()
    {
        await RimeProcessService.StopEngineAsync();
        try
        {
            if (File.Exists(Paths.GrammarFile)) File.Delete(Paths.GrammarFile);
            if (File.Exists(Paths.GrammarPartFile)) File.Delete(Paths.GrammarPartFile);
            var tagPath = Paths.GrammarPartFile + ".tag";
            if (File.Exists(tagPath)) File.Delete(tagPath);
            if (File.Exists(Paths.GrammarMetaFile)) File.Delete(Paths.GrammarMetaFile);
            // 同步关闭方案里的 grammar 引用，确保缺模型文件时部署零报错
            RimeConfigService.SetGrammarEnabled(false);
        }
        finally
        {
            await RimeProcessService.EnsureEngineRunningAsync();
        }
        await RimeProcessService.DeployOrThrowAsync();
    }

    private static async Task<GrammarRemoteInfo> TransferWithRetryAsync(
        GrammarRemoteInfo info,
        GrammarKind kind,
        string partPath,
        string partTagPath,
        IProgress<(long Downloaded, long Total, double BytesPerSec, string Stage)>? progress,
        CancellationToken ct)
    {
        var name = NameOf(kind);
        Exception? lastErr = null;
        for (int attempt = 1; attempt <= MaxTransferAttempts; attempt++)
        {
            ct.ThrowIfCancellationRequested();
            long existingBytes = File.Exists(partPath) ? new FileInfo(partPath).Length : 0L;
            if (info.SizeBytes > 0 && existingBytes > info.SizeBytes)
            {
                File.Delete(partPath);
                existingBytes = 0L;
            }
            if (info.SizeBytes > 0 && existingBytes == info.SizeBytes)
                return info;

            try
            {
                using var hdrCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                hdrCts.CancelAfter(ReadStallTimeoutMs);

                using var req = new HttpRequestMessage(HttpMethod.Get, info.DownloadUrl);
                if (existingBytes > 0)
                    req.Headers.Range = new RangeHeaderValue(existingBytes, null);

                using var resp = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, hdrCts.Token);
                if (resp.StatusCode == HttpStatusCode.RequestedRangeNotSatisfiable)
                {
                    if (existingBytes == 0)
                        throw new InvalidOperationException("服务器返回 Range 无效，请删除缓存后重试。");
                    return info;
                }

                resp.EnsureSuccessStatusCode();
                var append = resp.StatusCode == HttpStatusCode.PartialContent && existingBytes > 0;
                if (!append) existingBytes = 0;

                var contentLen = resp.Content.Headers.ContentLength ?? 0L;
                var totalBytes = info.SizeBytes > 0
                    ? info.SizeBytes
                    : (contentLen > 0 ? existingBytes + contentLen : 0L);

                await using var src = await resp.Content.ReadAsStreamAsync(ct);
                await using var dst = new FileStream(
                    partPath,
                    append ? FileMode.Append : FileMode.Create,
                    FileAccess.Write,
                    FileShare.None,
                    bufferSize: 131072,
                    useAsync: true
                );

                var buf = new byte[131072];
                long written = existingBytes;
                long unflushed = 0;
                var sw = System.Diagnostics.Stopwatch.StartNew();
                long lastReportMs = 0;
                long bytesSinceSample = 0;
                double speed = 0;

                progress?.Report((written, totalBytes, 0, $"正在从 {info.Source} 下载{name}..."));

                while (true)
                {
                    using var readCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                    readCts.CancelAfter(ReadStallTimeoutMs);
                    int n;
                    try
                    {
                        n = await src.ReadAsync(buf.AsMemory(0, buf.Length), readCts.Token);
                    }
                    catch (OperationCanceledException ex) when (!ct.IsCancellationRequested)
                    {
                        throw new IOException("网络读取超时，准备自动断点续传。", ex);
                    }

                    if (n <= 0) break;
                    await dst.WriteAsync(buf.AsMemory(0, n), ct);
                    written += n;
                    unflushed += n;
                    bytesSinceSample += n;

                    if (unflushed >= 2 * 1024 * 1024)
                    {
                        await dst.FlushAsync(ct);
                        unflushed = 0;
                    }

                    var elapsedMs = sw.ElapsedMilliseconds;
                    if (elapsedMs - lastReportMs >= 250)
                    {
                        var dt = (elapsedMs - lastReportMs) / 1000.0;
                        if (dt > 0) speed = bytesSinceSample / dt;
                        lastReportMs = elapsedMs;
                        bytesSinceSample = 0;
                        progress?.Report((written, totalBytes, speed, $"正在从 {info.Source} 下载{name}..."));
                    }
                }

                await dst.FlushAsync(ct);
                return info;
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception ex)
            {
                lastErr = ex;
                if (kind != GrammarKind.Qwen && !string.Equals(info.Source, "CNB 国内镜像", StringComparison.Ordinal) && attempt >= 2)
                {
                    try
                    {
                        var cnb = await FetchCnbRemoteInfoAsync(ct);
                        var canReuse = string.IsNullOrEmpty(info.Sha256) ||
                                       string.IsNullOrEmpty(cnb.Sha256) ||
                                       string.Equals(info.Sha256, cnb.Sha256, StringComparison.OrdinalIgnoreCase);
                        if (!canReuse && File.Exists(partPath))
                            File.Delete(partPath);
                        var tag = !string.IsNullOrEmpty(cnb.Sha256) ? cnb.Sha256 : cnb.UpdatedAt;
                        if (!string.IsNullOrEmpty(tag))
                            File.WriteAllText(partTagPath, tag, new UTF8Encoding(false));
                        info = cnb;
                    }
                    catch (OperationCanceledException) when (ct.IsCancellationRequested)
                    {
                        throw;
                    }
                    catch
                    {
                        // CNB 备选拉取失败则继续在当前镜像上退避重试
                    }
                }

                if (attempt >= MaxTransferAttempts)
                    break;

                long curBytes = File.Exists(partPath) ? new FileInfo(partPath).Length : 0L;
                progress?.Report((curBytes, info.SizeBytes, 0, $"连接中断，即将自动断点续传（第 {attempt}/{MaxTransferAttempts - 1} 次重试）..."));
                await Task.Delay(Math.Min(1500 * attempt, 5000), ct);
            }
        }

        throw new IOException($"下载中断次数过多（已保留 .part 断点缓存）：{lastErr?.Message}", lastErr);
    }

    private static async Task<GrammarRemoteInfo> TryFetchOrFallbackAsync(GrammarKind kind, CancellationToken ct)
    {
        try
        {
            return await FetchRemoteInfoAsync(kind, ct);
        }
        catch (Exception) when (!ct.IsCancellationRequested)
        {
            // 更新查不到就算了，第一次装要装得上
            if (kind == GrammarKind.Qwen)
            {
                if (InstalledKind() == GrammarKind.Qwen) throw;
                return QwenModel;
            }
            return new GrammarRemoteInfo(DirectFallbackUrl, 0, null, "");
        }
    }

    private static bool VerifyGrammarHeader(string path)
    {
        try
        {
            using var fs = File.OpenRead(path);
            var header = new byte[HeaderMagic.Length];
            var n = fs.Read(header, 0, header.Length);
            if (n < HeaderMagic.Length) return false;
            return Encoding.ASCII.GetString(header) == HeaderMagic;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>和 <c>git hash-object</c> 一样的摘要</summary>
    internal static string GitBlobSha(string path)
    {
        using var fs = File.OpenRead(path);
        using var sha = IncrementalHash.CreateHash(HashAlgorithmName.SHA1);
        sha.AppendData(Encoding.ASCII.GetBytes($"blob {fs.Length}\0"));
        var buf = new byte[131072];
        for (int n; (n = fs.Read(buf, 0, buf.Length)) > 0;) sha.AppendData(buf, 0, n);
        return Convert.ToHexString(sha.GetHashAndReset()).ToLowerInvariant();
    }

    private static async Task<string> ComputeSha256Async(string path, CancellationToken ct)
    {
        await using var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 131072, useAsync: true);
        using var sha = SHA256.Create();
        var hash = await sha.ComputeHashAsync(fs, ct);
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    private static void SaveMeta(GrammarMeta meta)
    {
        Directory.CreateDirectory(Paths.IfboardDataDir);
        var json = JsonSerializer.Serialize(meta, new JsonSerializerOptions { WriteIndented = true });
        SafeFileReplacer.WriteTextAtomically(Paths.GrammarMetaFile, json);
    }
}
