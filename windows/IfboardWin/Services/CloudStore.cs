using System.IO;
using System.IO.Compression;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace IfboardWin.Services;

/// <summary>
/// Cloudflare 文件存储（cloudflare/relay 的 /v1/&lt;room&gt;/f 接口），给词库 / 设置同步用。
/// 必须与安卓 ifboard/CloudStore.kt、iOS Shared/CloudStore.swift 逐字节兼容：
///   id   = hex(HMAC(store, "f:" + 路径)) 前 32 位      —— 中转看不出文件名
///   meta = seal(store, "IFBM1", JSON{p, s, m, d, z}) 的 base64
///   内容 = seal(store, "IFBF1", 标志(1) + 数据)，标志 0 = 原样，1 = raw DEFLATE（RFC 1951）
///   seal = nonce(12) | AES-256-GCM 密文 | tag(16)
///   鉴权 = Authorization: Bearer &lt;token&gt;
/// 对 SettingsSyncEngine 暴露的路径相对于 "Ifboard/"（与安卓的云端布局一致）。
/// </summary>
public sealed class CloudStore : SettingsSyncEngine.IRemoteStore, IDisposable
{
    public const string Base = "Ifboard";
    private static readonly byte[] AadFile = "IFBF1"u8.ToArray();
    private static readonly byte[] AadMeta = "IFBM1"u8.ToArray();

    public sealed record Entry(string Id, string Path, long Ver, long Ts, string Sha256, string Device);

    private readonly HttpClient _http;
    private readonly string _root;
    private readonly byte[] _store;
    private readonly string _dev;
    private Dictionary<string, Entry>? _listing;

    public long Used { get; private set; }
    public long Quota { get; private set; }

    internal string SettingsStateName { get; }
    internal string ImportedDictStateName { get; }

    internal CloudStore(string httpsBase, string room, byte[] store, string token, string dev)
    {
        _root = $"{httpsBase.TrimEnd('/')}/v1/{room}/f";
        // 进度和合并用的词表快照按中继、房间隔离，文件名不含访问密钥。
        var selfHosted = SyncInvite.IsSelfHosted(httpsBase);
        var rootHash = selfHosted ? Sha256Hex(Encoding.UTF8.GetBytes(_root)) : null;
        SettingsStateName = selfHosted
            ? $"settings_sync_state_self_{rootHash}.json"
            : "settings_sync_state_cf.json";
        ImportedDictStateName = selfHosted
            ? $"imported_dict_sync_state_self_{rootHash}.json"
            : "imported_dict_sync_state_cf.json";

        _store = store;
        _dev = dev;
        _http = new HttpClient { Timeout = TimeSpan.FromSeconds(60) };
        _http.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", token);
        _http.DefaultRequestHeaders.Add("X-Ifb-Dev", dev);
    }

    public void Dispose() => _http.Dispose();

    /// <summary>
    /// 为真时写入和删除都带 X-Ifb-Quiet: 1，中转不再给其他设备发 "files"。
    /// 收到别的设备的通知后做的同步要这样上传，否则几台设备会一直互相触发。随 async 调用链传递。
    /// </summary>
    private static readonly AsyncLocal<bool> QuietWrites = new();

    /// <summary>在 using 范围内的写入不通知其他设备</summary>
    public static IDisposable Quiet()
    {
        var prev = QuietWrites.Value;
        QuietWrites.Value = true;
        return new QuietScope(prev);
    }

    private sealed class QuietScope(bool prev) : IDisposable
    {
        public void Dispose() => QuietWrites.Value = prev;
    }

    /// <summary>写入后让中转只说这一类变了（旧版中转不认，照常说 "files"）</summary>
    public string? Notice { get; set; }

    private void MarkQuiet(HttpRequestMessage req)
    {
        if (Notice != null) req.Headers.Add("X-Ifb-Notice", Notice);
        if (QuietWrites.Value) req.Headers.Add("X-Ifb-Quiet", "1");
    }

    /// <summary>同步总开关开启、主同步方式为云中继、填了中转地址并且已配对时返回可用的存储；否则 null</summary>
    public static CloudStore? TryCreate()
    {
        var settings = AppSettingsService.Load();
        if (!SyncPolicy.IsRelayActive(settings)) return null;
        var keys = ClipboardSyncService.LoadKeys();
        if (keys == null) return null;
        var wss = ClipboardSyncService.NormalizeRelayUrl(SyncPolicy.RelayAddress(settings));
        if (wss == null) return null;
        var https = wss.StartsWith("wss://", StringComparison.OrdinalIgnoreCase) ? "https://" + wss[6..] : "http://" + wss[5..];
        return new CloudStore(https, keys.Room, keys.Store, keys.Token, ClipboardSyncService.EnsureDeviceId());
    }

    public static bool Available => SyncPolicy.IsRelayActive();

    // ---------------------------------------------------------------- 格式

    public static string NormPath(string path) => path.Trim('/');

    public static string FileId(byte[] store, string path) =>
        Convert.ToHexString(HMACSHA256.HashData(store, Encoding.UTF8.GetBytes("f:" + NormPath(path))), 0, 16).ToLowerInvariant();

    public static string Sha256Hex(byte[] b) => Convert.ToHexString(SHA256.HashData(b)).ToLowerInvariant();

    public static byte[] Seal(byte[] key, byte[] aad, byte[] plain)
    {
        var nonce = RandomNumberGenerator.GetBytes(12);
        var ct = new byte[plain.Length];
        var tag = new byte[16];
        using (var g = new AesGcm(key, 16)) g.Encrypt(nonce, plain, ct, tag, aad);
        var o = new byte[12 + ct.Length + 16];
        nonce.CopyTo(o, 0);
        ct.CopyTo(o, 12);
        tag.CopyTo(o, 12 + ct.Length);
        return o;
    }

    public static byte[]? Open(byte[] key, byte[] aad, byte[] sealedBytes)
    {
        if (sealedBytes.Length < 28) return null;
        try
        {
            var n = sealedBytes.Length - 28;
            var plain = new byte[n];
            using var g = new AesGcm(key, 16);
            g.Decrypt(sealedBytes.AsSpan(0, 12), sealedBytes.AsSpan(12, n), sealedBytes.AsSpan(12 + n, 16), plain, aad);
            return plain;
        }
        catch (CryptographicException)
        {
            return null;
        }
    }

    public static byte[] Pack(byte[] plain)
    {
        using var ms = new MemoryStream();
        using (var d = new DeflateStream(ms, CompressionLevel.SmallestSize, leaveOpen: true)) d.Write(plain);
        var z = ms.ToArray();
        return z.Length < plain.Length ? [1, .. z] : [0, .. plain];
    }

    public static byte[]? Unpack(byte[] packed)
    {
        if (packed.Length == 0) return null;
        switch (packed[0])
        {
            case 0:
                return packed[1..];
            case 1:
                try
                {
                    using var src = new MemoryStream(packed, 1, packed.Length - 1);
                    using var d = new DeflateStream(src, CompressionMode.Decompress);
                    using var o = new MemoryStream();
                    d.CopyTo(o);
                    return o.ToArray();
                }
                catch (InvalidDataException)
                {
                    return null;
                }
            default:
                return null;
        }
    }

    public static byte[] SealContent(byte[] store, byte[] plain) => Seal(store, AadFile, Pack(plain));

    public static byte[]? OpenContent(byte[] store, byte[] sealedBytes) =>
        Open(store, AadFile, sealedBytes) is { } p ? Unpack(p) : null;

    public static string SealMeta(byte[] store, string path, string sha, long mtime, string dev, int size)
    {
        var j = new JsonObject { ["p"] = NormPath(path), ["s"] = sha, ["m"] = mtime, ["d"] = dev, ["z"] = size };
        return Convert.ToBase64String(Seal(store, AadMeta, Encoding.UTF8.GetBytes(j.ToJsonString())));
    }

    public static JsonObject? OpenMeta(byte[] store, string b64)
    {
        try
        {
            var plain = Open(store, AadMeta, Convert.FromBase64String(b64));
            return plain == null ? null : JsonNode.Parse(plain) as JsonObject;
        }
        catch
        {
            return null;
        }
    }

    // ---------------------------------------------------------------- 接口

    private static string Full(string rel) => NormPath(rel).Length == 0 ? Base : $"{Base}/{NormPath(rel)}";

    private static Exception Fail(HttpStatusCode code, string what) => new HttpRequestException(code switch
    {
        HttpStatusCode.Unauthorized => "云中转拒绝访问：这个房间已被别的口令占用（请重新生成配对码）",
        HttpStatusCode.RequestEntityTooLarge => "云端空间已满或文件过大",
        HttpStatusCode.TooManyRequests => "云中转请求过多，请稍后再试",
        _ => $"{what}（HTTP {(int)code}）"
    }, null, code);

    public async Task<Dictionary<string, Entry>> RefreshAsync(CancellationToken ct)
    {
        using var resp = await _http.GetAsync(_root, ct);
        if (!resp.IsSuccessStatusCode) throw Fail(resp.StatusCode, "读取云端列表失败");
        using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
        var root = doc.RootElement;
        Used = root.TryGetProperty("used", out var u) ? u.GetInt64() : 0;
        Quota = root.TryGetProperty("quota", out var q) ? q.GetInt64() : 0;
        var o = new Dictionary<string, Entry>(StringComparer.Ordinal);
        foreach (var f in root.GetProperty("files").EnumerateArray())
        {
            var id = f.GetProperty("id").GetString();
            var metaB64 = f.GetProperty("meta").GetString();
            if (id == null || metaB64 == null) continue;
            var meta = OpenMeta(_store, metaB64);
            var path = meta?["p"]?.GetValue<string>();
            if (path == null || FileId(_store, path) != id) continue; // 别的钥匙写的，或 meta 与 id 对不上
            o[path] = new Entry(id, path, f.GetProperty("ver").GetInt64(), f.GetProperty("ts").GetInt64(),
                meta!["s"]?.GetValue<string>() ?? "", meta["d"]?.GetValue<string>() ?? "");
        }
        _listing = o;
        return o;
    }

    public async Task<Entry?> EntryAsync(string rel, CancellationToken ct)
    {
        var l = _listing ?? await RefreshAsync(ct);
        return l.GetValueOrDefault(Full(rel));
    }

    public Task EnsureDirAsync(string relPath, CancellationToken ct) => Task.CompletedTask;

    private async Task<IEnumerable<string>> ChildrenAsync(string relPath, CancellationToken ct)
    {
        var l = _listing ?? await RefreshAsync(ct);
        var prefix = Full(relPath) + "/";
        return l.Keys.Where(k => k.StartsWith(prefix, StringComparison.Ordinal) && k.Length > prefix.Length)
            .Select(k => k[prefix.Length..]);
    }

    public async Task<IReadOnlyList<string>> ListNamesAsync(string relPath, CancellationToken ct) =>
        (await ChildrenAsync(relPath, ct)).Where(r => !r.Contains('/')).Distinct().ToList();

    public async Task<IReadOnlyList<string>> ListDirsAsync(string relPath, CancellationToken ct) =>
        (await ChildrenAsync(relPath, ct)).Where(r => r.Contains('/')).Select(r => r[..r.IndexOf('/')]).Distinct().ToList();

    public async Task<SettingsSyncEngine.RemoteBlob?> GetWithMetaAsync(string relPath, CancellationToken ct)
    {
        var e = await EntryAsync(relPath, ct);
        if (e == null) return null;
        using var resp = await _http.GetAsync($"{_root}/{e.Id}", ct);
        if (resp.StatusCode == HttpStatusCode.NotFound) return null;
        if (!resp.IsSuccessStatusCode) throw Fail(resp.StatusCode, "下载失败");
        var plain = OpenContent(_store, await resp.Content.ReadAsByteArrayAsync(ct));
        if (plain == null) return null;
        var ts = resp.Headers.TryGetValues("X-Ifb-Ts", out var v) && long.TryParse(v.FirstOrDefault(), out var t) ? t : e.Ts;
        return new SettingsSyncEngine.RemoteBlob(plain, ts);
    }

    public async Task PutAsync(string relPath, byte[] bytes, string contentType, CancellationToken ct)
    {
        var path = Full(relPath);
        var id = FileId(_store, path);
        var sha = Sha256Hex(bytes);
        using var req = new HttpRequestMessage(HttpMethod.Put, $"{_root}/{id}")
        {
            Content = new ByteArrayContent(SealContent(_store, bytes))
        };
        req.Headers.Add("X-Ifb-Meta", SealMeta(_store, path, sha, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), _dev, bytes.Length));
        MarkQuiet(req);
        using var resp = await _http.SendAsync(req, ct);
        if (!resp.IsSuccessStatusCode) throw Fail(resp.StatusCode, "上传失败");
        long ver = 0, ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        try
        {
            using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
            ver = doc.RootElement.GetProperty("ver").GetInt64();
            ts = doc.RootElement.GetProperty("ts").GetInt64();
        }
        catch { }
        if (_listing != null) _listing[path] = new Entry(id, path, ver, ts, sha, _dev);
    }

    public async Task DeleteAsync(string relPath, CancellationToken ct)
    {
        var path = Full(relPath);
        var id = FileId(_store, path);
        using var req = new HttpRequestMessage(HttpMethod.Delete, $"{_root}/{id}");
        MarkQuiet(req);
        using var resp = await _http.SendAsync(req, ct);
        if (resp.StatusCode != HttpStatusCode.NotFound && !resp.IsSuccessStatusCode)
            throw Fail(resp.StatusCode, "删除失败");
        _listing?.Remove(path);
    }
}
