using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace IfboardWin.Services;

/// <summary>
/// 跨网络传文件走 Cloudflare 中转（cloudflare/relay 的 /v1/&lt;room&gt;/x 接口）。
/// 必须与安卓 clipsync/CloudXfer.kt、iOS Shared/CloudXfer.swift 逐字节兼容：
///   xid    = 16 字节随机数的小写十六进制（32 位）
///   第 n 块 = seal(store, "IFBX1:" + xid + ":" + n, 明文第 n 个 4 MiB)    n 从 0 起；空文件也有 1 块（空明文）
///   清单   = seal(store, "IFBX0", JSON{v:1, xid, name, size, sha, mime, chunks, from, fromName, to:[设备号], ts})
///   seal   = nonce(12) | AES-256-GCM 密文 | tag(16)（与 CloudStore 相同）
///   鉴权   = Authorization: Bearer &lt;token&gt;；每个请求都带 X-Ifb-Dev: &lt;本机设备号&gt;
/// 发送：PUT 各块 → POST 清单（X-Ifb-To、X-Ifb-Chunks）；中转向在线的目标设备推文本 "xfer &lt;xid&gt;"。
/// 接收：GET /x 列出待收 → GET 清单 → 逐块 GET、解密、核对 SHA-256 → DELETE 确认。
/// </summary>
public sealed class CloudXfer
{
    public const int Chunk = 4 * 1024 * 1024;
    public const int MaxChunks = 25;

    /// <summary>单个文件上限（与中转一致）；更大的走 OneDrive / WebDAV</summary>
    public const long MaxFile = (long)Chunk * MaxChunks;

    private static readonly byte[] AadManifest = "IFBX0"u8.ToArray();
    private static readonly Regex XidRe = new("^[0-9a-f]{32}$", RegexOptions.Compiled);

    /// <summary>每块 4 MiB：整体超时放宽，慢网络也能传完一块</summary>
    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(120) };

    private static readonly JsonSerializerOptions JsonOpts = new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    public sealed record Manifest(
        string Xid, string Name, long Size, string Sha, string Mime, int Chunks,
        string From, string FromName, IReadOnlyList<string> To, long Ts);

    public sealed record Pending(string Xid, long Ts, int Chunks, long Size);

    /// <summary>不必重试的错误（鉴权失败、请求被拒）</summary>
    public class NoRetryException(string message) : IOException(message);

    /// <summary>中转拒绝（空间满、文件过大）：调用方应回落到 OneDrive / WebDAV</summary>
    public sealed class RejectedException(string message) : NoRetryException(message);

    private sealed class RetryableException(HttpStatusCode code) : IOException("HTTP " + (int)code);

    private readonly string _root;
    private readonly byte[] _store;
    private readonly string _token;
    private readonly string _dev;

    public CloudXfer(string httpsBase, string room, byte[] store, string token, string dev)
    {
        _root = $"{httpsBase.TrimEnd('/')}/v1/{room}/x";
        _store = store;
        _token = token;
        _dev = dev;
    }

    /// <summary>填了中转地址并且已配对时返回可用的传输客户端；否则 null</summary>
    public static CloudXfer? TryCreate(ClipSyncKeys keys, string dev)
    {
        var wss = ClipboardSyncService.NormalizeRelayUrl(AppSettingsService.Load().RelayUrl);
        if (wss == null) return null;
        var https = wss.StartsWith("wss://", StringComparison.OrdinalIgnoreCase) ? "https://" + wss[6..] : "http://" + wss[5..];
        return new CloudXfer(https, keys.Room, keys.Store, keys.Token, dev);
    }

    // ---------------------------------------------------------------- 格式

    public static byte[] ChunkAad(string xid, int n) => Encoding.UTF8.GetBytes($"IFBX1:{xid}:{n}");

    public static int ChunkCount(long size) => size <= 0 ? 1 : (int)((size + Chunk - 1) / Chunk);

    public static string NewXid() => Convert.ToHexString(RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();

    public static bool IsXid(string? s) => s != null && XidRe.IsMatch(s);

    public static byte[] SealManifest(byte[] store, Manifest m)
    {
        var j = new JsonObject
        {
            ["v"] = 1, ["xid"] = m.Xid, ["name"] = m.Name, ["size"] = m.Size, ["sha"] = m.Sha,
            ["mime"] = m.Mime, ["chunks"] = m.Chunks, ["from"] = m.From, ["fromName"] = m.FromName,
            ["to"] = new JsonArray(m.To.Select(t => (JsonNode?)JsonValue.Create(t)).ToArray()), ["ts"] = m.Ts
        };
        return CloudStore.Seal(store, AadManifest, Encoding.UTF8.GetBytes(j.ToJsonString(JsonOpts)));
    }

    /// <summary>解不开（别的钥匙）或格式不对返回 null</summary>
    public static Manifest? OpenManifest(byte[] store, byte[] sealedBytes)
    {
        try
        {
            var plain = CloudStore.Open(store, AadManifest, sealedBytes);
            if (plain == null || JsonNode.Parse(plain) is not JsonObject o) return null;
            string? S(string k) => o[k] is JsonValue v && v.TryGetValue<string>(out var s) ? s : null;
            long? L(string k) => o[k] is JsonValue v && v.TryGetValue<long>(out var n) ? n : null;
            var xid = S("xid");
            var size = L("size");
            var sha = S("sha")?.ToLowerInvariant();
            var chunks = L("chunks");
            if (xid == null || size == null || sha == null || chunks == null) return null;
            var to = o["to"] is JsonArray a
                ? a.Select(e => e is JsonValue v && v.TryGetValue<string>(out var s) ? s : null).OfType<string>().ToList()
                : [];
            return new Manifest(xid, S("name") ?? "file", size.Value, sha, S("mime") ?? "application/octet-stream",
                (int)chunks.Value, S("from") ?? "", S("fromName") ?? "设备", to, L("ts") ?? 0);
        }
        catch
        {
            return null;
        }
    }

    // ---------------------------------------------------------------- 请求

    private HttpRequestMessage Req(HttpMethod method, string url)
    {
        var r = new HttpRequestMessage(method, url);
        r.Headers.Authorization = new AuthenticationHeaderValue("Bearer", _token);
        r.Headers.Add("X-Ifb-Dev", _dev);
        return r;
    }

    private static Exception Fail(HttpStatusCode code, string what) => code switch
    {
        HttpStatusCode.RequestEntityTooLarge => new RejectedException("云中转空间已满或文件过大"),
        HttpStatusCode.Unauthorized => new NoRetryException("云中转拒绝访问（配对码不一致？）"),
        _ => new NoRetryException($"{what}（{(int)code}）")
    };

    private static bool ShouldRetry(HttpStatusCode code) => (int)code >= 500 || code == HttpStatusCode.TooManyRequests;

    /// <summary>网络抖动时重试几次（只重试 IO 错误、超时和 5xx/429）</summary>
    private static async Task<T> RetryAsync<T>(Func<Task<T>> block, CancellationToken ct, int times = 3)
    {
        Exception? last = null;
        for (var attempt = 0; attempt < times; attempt++)
        {
            try
            {
                return await block();
            }
            catch (NoRetryException)
            {
                throw;
            }
            catch (Exception e) when (!ct.IsCancellationRequested && (e is IOException or HttpRequestException or TaskCanceledException))
            {
                last = e;
                await Task.Delay(800 * (attempt + 1), ct);
            }
        }
        throw last ?? new IOException("unknown");
    }

    private async Task<byte[]> GetBytesAsync(string url, string what, CancellationToken ct) => await RetryAsync(async () =>
    {
        using var req = Req(HttpMethod.Get, url);
        using var resp = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
        if (!resp.IsSuccessStatusCode)
        {
            if (ShouldRetry(resp.StatusCode)) throw new RetryableException(resp.StatusCode);
            throw Fail(resp.StatusCode, what);
        }
        return await resp.Content.ReadAsByteArrayAsync(ct);
    }, ct);

    private async Task PutPostAsync(HttpMethod method, string url, byte[] body, string what, CancellationToken ct,
        string? to = null, int? chunks = null) => await RetryAsync(async () =>
    {
        using var req = Req(method, url);
        if (to != null) req.Headers.Add("X-Ifb-To", to);
        if (chunks != null) req.Headers.Add("X-Ifb-Chunks", chunks.Value.ToString());
        req.Content = new ByteArrayContent(body);
        req.Content.Headers.ContentType = new MediaTypeHeaderValue("application/octet-stream");
        using var resp = await Http.SendAsync(req, ct);
        if (!resp.IsSuccessStatusCode)
        {
            if (ShouldRetry(resp.StatusCode)) throw new RetryableException(resp.StatusCode);
            throw Fail(resp.StatusCode, what);
        }
        return 0;
    }, ct);

    private async Task DeleteQuietAsync(string xid)
    {
        try
        {
            using var req = Req(HttpMethod.Delete, $"{_root}/{xid}");
            using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(20));
            using var resp = await Http.SendAsync(req, cts.Token);
        }
        catch
        {
            // 撤回 / 确认失败不影响主流程（中转 7 天后自己清理）
        }
    }

    /// <summary>
    /// 发送一个文件。open() 每次返回一个新的输入流（第一遍算 SHA-256 和大小，第二遍分块上传）。
    /// progress(已上传字节, 总字节)。成功返回 xid；中转拒绝抛 RejectedException。
    /// </summary>
    public async Task<string> SendAsync(
        string name, string mime, IReadOnlyList<string> to, string fromName,
        Func<Stream> open, Action<long, long> progress, CancellationToken ct)
    {
        var buf = new byte[Chunk];
        using var md = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        long size = 0;
        await using (var input = open())
        {
            while (true)
            {
                var n = await input.ReadAsync(buf, ct);
                if (n <= 0) break;
                md.AppendData(buf, 0, n);
                size += n;
                if (size > MaxFile) throw new RejectedException($"文件超过 {MaxFile / 1024 / 1024} MB，云中转放不下");
            }
        }
        var sha = Convert.ToHexString(md.GetHashAndReset()).ToLowerInvariant();
        var chunks = ChunkCount(size);
        var xid = NewXid();
        progress(0, size);
        try
        {
            long sent = 0;
            await using (var input = open())
            {
                for (var i = 0; i < chunks; i++)
                {
                    var n = 0;
                    while (n < Chunk)
                    {
                        var r = await input.ReadAsync(buf.AsMemory(n, Chunk - n), ct);
                        if (r <= 0) break;
                        n += r;
                    }
                    var sealedChunk = CloudStore.Seal(_store, ChunkAad(xid, i), buf.AsSpan(0, n).ToArray());
                    await PutPostAsync(HttpMethod.Put, $"{_root}/{xid}/{i}", sealedChunk, "上传失败", ct);
                    sent += n;
                    progress(sent, size);
                }
            }
            var manifest = SealManifest(_store,
                new Manifest(xid, name, size, sha, mime, chunks, _dev, fromName, to, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()));
            await PutPostAsync(HttpMethod.Post, $"{_root}/{xid}", manifest, "提交失败", ct, string.Join(",", to), chunks);
            return xid;
        }
        catch
        {
            // 没发完：撤回已上传的部分，免得占着房间空间
            await DeleteQuietAsync(xid);
            throw;
        }
    }

    /// <summary>发给本机、还没收的传输</summary>
    public async Task<IReadOnlyList<Pending>> PendingAsync(CancellationToken ct)
    {
        var bytes = await GetBytesAsync(_root, "读取待收列表失败", ct);
        using var doc = JsonDocument.Parse(bytes);
        var list = new List<Pending>();
        if (!doc.RootElement.TryGetProperty("xfers", out var arr) || arr.ValueKind != JsonValueKind.Array) return list;
        foreach (var e in arr.EnumerateArray())
        {
            if (e.ValueKind != JsonValueKind.Object || !e.TryGetProperty("xid", out var x) || x.GetString() is not { } xid || !IsXid(xid)) continue;
            long L(string k) => e.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.Number && v.TryGetInt64(out var n) ? n : 0;
            list.Add(new Pending(xid, L("ts"), (int)L("chunks"), L("size")));
        }
        return list;
    }

    /// <summary>取清单；解不开（别的钥匙）或与 xid 对不上返回 null</summary>
    public async Task<Manifest?> ManifestAsync(string xid, CancellationToken ct) =>
        OpenManifest(_store, await GetBytesAsync($"{_root}/{xid}", "读取清单失败", ct)) is { } m && m.Xid == xid ? m : null;

    /// <summary>
    /// 把整份文件下载、解密到 outPath，核对大小和 SHA-256；progress(已收字节, 总字节)。
    /// 不一致抛异常（outPath 里是半成品，由调用方删除）。
    /// </summary>
    public async Task DownloadAsync(Manifest m, string outPath, Action<long, long> progress, CancellationToken ct)
    {
        if (m.Chunks is < 1 or > MaxChunks) throw new IOException("清单格式错误");
        using var md = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        long got = 0;
        await using (var os = new FileStream(outPath, FileMode.Create, FileAccess.Write, FileShare.None, 1 << 20, true))
        {
            for (var i = 0; i < m.Chunks; i++)
            {
                var sealedChunk = await GetBytesAsync($"{_root}/{m.Xid}/{i}", "下载失败", ct);
                var plain = CloudStore.Open(_store, ChunkAad(m.Xid, i), sealedChunk) ?? throw new IOException("解密失败（钥匙不同？）");
                md.AppendData(plain);
                await os.WriteAsync(plain, ct);
                got += plain.Length;
                if (got > m.Size) throw new IOException("大小不符");
                progress(got, m.Size);
            }
        }
        if (got != m.Size) throw new IOException("大小不符");
        if (Convert.ToHexString(md.GetHashAndReset()).ToLowerInvariant() != m.Sha) throw new IOException("校验不通过");
    }

    /// <summary>收完确认（所有目标都确认后中转删除）；发送方调用则为撤回</summary>
    public Task AckAsync(string xid) => DeleteQuietAsync(xid);
}
