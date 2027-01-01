using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace IfboardWin.Services;

/// <summary>
/// OneDrive（Microsoft Graph）跨网络通道：只用「应用/Ifboard」这一个文件夹（Files.ReadWrite.AppFolder），碰不到用户的其他文件。
/// 登录用设备代码流程：电脑和手机各自打开 microsoft.com/devicelogin 输入验证码，登录同一个微软账号。
/// 令牌用 DPAPI 加密保存在 %LOCALAPPDATA%\Ifboard\onedrive.bin（只有本机当前用户能解开）。
/// 云端只存端到端加密后的密文（与局域网同一把钥匙），OneDrive 看不到内容。
/// </summary>
public sealed class OneDriveService : IOneDriveStoreClient
{
    /// <summary>Ifboard 在 Azure 注册的公共客户端 ID（不是密码，可以公开）；用户也可在设置里填自己的</summary>
    public const string DefaultClientId = "824c62da-264e-4801-a499-44c524e5b8eb";

    private const string Authority = "https://login.microsoftonline.com/consumers/oauth2/v2.0";
    private const string Scopes = "Files.ReadWrite.AppFolder offline_access openid profile";
    private const string Graph = "https://graph.microsoft.com/v1.0/me/drive/special/approot";
    /// <summary>Graph 上传会话分片：必须是 320 KiB 的整数倍</summary>
    private const int UploadChunk = 327680 * 16; // 5 MiB

    public static OneDriveService? Current { get; private set; }
    public static event Action? StateChanged;

    public string Account { get; private set; }

    private readonly string _clientId;
    private string _refresh;
    private string? _access;
    private DateTime _accessExpUtc;
    private readonly SemaphoreSlim _tokenLock = new(1, 1);
    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(100) };

    private OneDriveService(string clientId, string refresh, string account)
    {
        _clientId = clientId;
        _refresh = refresh;
        Account = account;
    }

    private static string TokenPath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Ifboard", "onedrive.bin");

    public static string ClientId()
    {
        var custom = AppSettingsService.Load().OneDriveClientId;
        return string.IsNullOrWhiteSpace(custom) ? DefaultClientId : custom.Trim();
    }

    // ---------------------------------------------------------------- 登录状态

    /// <summary>启动时读取保存的令牌</summary>
    public static void LoadSaved()
    {
        try
        {
            if (!File.Exists(TokenPath)) return;
            var json = JsonNode.Parse(Encoding.UTF8.GetString(WebDavService.DpapiUnprotect(File.ReadAllBytes(TokenPath))))!;
            var cid = json["cid"]?.GetValue<string>() ?? "";
            var rt = json["rt"]?.GetValue<string>() ?? "";
            if (cid.Length == 0 || rt.Length == 0) return;
            Current = new OneDriveService(cid, rt, json["acct"]?.GetValue<string>() ?? "OneDrive");
        }
        catch
        {
            // 令牌损坏：当作未登录
        }
    }

    private void Save()
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(TokenPath)!);
            var json = new JsonObject { ["cid"] = _clientId, ["rt"] = _refresh, ["acct"] = Account }.ToJsonString();
            File.WriteAllBytes(TokenPath, WebDavService.DpapiProtect(Encoding.UTF8.GetBytes(json)));
        }
        catch
        {
            // 保存失败：本次运行仍可用，重启后需要重新登录
        }
    }

    public static void Logout()
    {
        Current = null;
        try { File.Delete(TokenPath); } catch { }
        StateChanged?.Invoke();
    }

    /// <summary>导出 onedrive.bin 解密后的原文（仅给加密备份用，换电脑时不能直接复制 DPAPI 密文）</summary>
    internal static string? ExportTokenJson()
    {
        if (!File.Exists(TokenPath)) return null;
        byte[]? raw = null;
        try
        {
            raw = WebDavService.DpapiUnprotect(File.ReadAllBytes(TokenPath));
            var json = Encoding.UTF8.GetString(raw);
            return string.IsNullOrWhiteSpace(json) ? null : json;
        }
        catch
        {
            return null;
        }
        finally
        {
            if (raw != null) System.Security.Cryptography.CryptographicOperations.ZeroMemory(raw);
        }
    }

    /// <summary>从备份恢复的令牌原文重新用本机 DPAPI 加密落盘，并刷新当前登录状态</summary>
    internal static bool ImportTokenJson(string rawJson)
    {
        if (string.IsNullOrWhiteSpace(rawJson)) return false;
        byte[]? rawBytes = null;
        try
        {
            var node = JsonNode.Parse(rawJson);
            var cid = node?["cid"]?.GetValue<string>() ?? "";
            var rt = node?["rt"]?.GetValue<string>() ?? "";
            if (cid.Length == 0 || rt.Length == 0) return false;
            var acct = node?["acct"]?.GetValue<string>() ?? "OneDrive";

            Directory.CreateDirectory(Path.GetDirectoryName(TokenPath)!);
            rawBytes = Encoding.UTF8.GetBytes(rawJson);
            File.WriteAllBytes(TokenPath, WebDavService.DpapiProtect(rawBytes));
            Current = new OneDriveService(cid, rt, acct);
            StateChanged?.Invoke();
            return true;
        }
        catch
        {
            return false;
        }
        finally
        {
            if (rawBytes != null) System.Security.Cryptography.CryptographicOperations.ZeroMemory(rawBytes);
        }
    }

    public sealed record DeviceCode(string UserCode, string DeviceCodeValue, string VerificationUri, int Interval, DateTime ExpiresUtc);

    /// <summary>第一步：向微软申请验证码（显示给用户去网页输入）</summary>
    public static async Task<DeviceCode> BeginLoginAsync(CancellationToken ct)
    {
        var cid = ClientId();
        if (cid.Length == 0) throw new InvalidOperationException("未填写 OneDrive 应用 ID（Client ID）");
        using var res = await Http.PostAsync($"{Authority}/devicecode",
            new FormUrlEncodedContent(new Dictionary<string, string> { ["client_id"] = cid, ["scope"] = Scopes }), ct);
        var body = await res.Content.ReadAsStringAsync(ct);
        var j = JsonNode.Parse(body)!;
        if (!res.IsSuccessStatusCode)
            throw new HttpRequestException(j["error_description"]?.GetValue<string>()?.Split('\n')[0] ?? $"HTTP {(int)res.StatusCode}");
        return new DeviceCode(
            j["user_code"]!.GetValue<string>(), j["device_code"]!.GetValue<string>(),
            j["verification_uri"]?.GetValue<string>() ?? "https://microsoft.com/devicelogin",
            Math.Max(2, j["interval"]?.GetValue<int>() ?? 5),
            DateTime.UtcNow.AddSeconds(j["expires_in"]?.GetValue<int>() ?? 900));
    }

    /// <summary>第二步：轮询，直到用户在网页上完成登录</summary>
    public static async Task<OneDriveService> CompleteLoginAsync(DeviceCode dc, CancellationToken ct)
    {
        var cid = ClientId();
        var interval = dc.Interval;
        while (DateTime.UtcNow < dc.ExpiresUtc)
        {
            await Task.Delay(TimeSpan.FromSeconds(interval), ct);
            using var res = await Http.PostAsync($"{Authority}/token", new FormUrlEncodedContent(new Dictionary<string, string>
            {
                ["grant_type"] = "urn:ietf:params:oauth:grant-type:device_code",
                ["client_id"] = cid,
                ["device_code"] = dc.DeviceCodeValue
            }), ct);
            var j = JsonNode.Parse(await res.Content.ReadAsStringAsync(ct))!;
            if (res.IsSuccessStatusCode)
            {
                var svc = new OneDriveService(cid, j["refresh_token"]!.GetValue<string>(), AccountFromIdToken(j["id_token"]?.GetValue<string>()))
                {
                    _access = j["access_token"]!.GetValue<string>(),
                    _accessExpUtc = DateTime.UtcNow.AddSeconds((j["expires_in"]?.GetValue<int>() ?? 3600) - 120)
                };
                svc.Save();
                Current = svc;
                StateChanged?.Invoke();
                return svc;
            }
            switch (j["error"]?.GetValue<string>())
            {
                case "authorization_pending":
                    continue;
                case "slow_down":
                    interval += 5;
                    continue;
                case "authorization_declined":
                    throw new InvalidOperationException("登录被取消");
                case "expired_token":
                    throw new TimeoutException("验证码已过期，请重新登录");
                default:
                    throw new HttpRequestException(j["error_description"]?.GetValue<string>()?.Split('\n')[0] ?? "登录失败");
            }
        }
        throw new TimeoutException("验证码已过期，请重新登录");
    }

    private static string AccountFromIdToken(string? idToken)
    {
        try
        {
            var part = idToken!.Split('.')[1].Replace('-', '+').Replace('_', '/');
            part = part.PadRight(part.Length + (4 - part.Length % 4) % 4, '=');
            var j = JsonNode.Parse(Encoding.UTF8.GetString(Convert.FromBase64String(part)))!;
            return j["email"]?.GetValue<string>() ?? j["preferred_username"]?.GetValue<string>() ?? j["name"]?.GetValue<string>() ?? "OneDrive";
        }
        catch
        {
            return "OneDrive";
        }
    }

    private async Task<string> TokenAsync(CancellationToken ct)
    {
        await _tokenLock.WaitAsync(ct);
        try
        {
            if (_access != null && DateTime.UtcNow < _accessExpUtc) return _access;
            using var res = await Http.PostAsync($"{Authority}/token", new FormUrlEncodedContent(new Dictionary<string, string>
            {
                ["grant_type"] = "refresh_token",
                ["client_id"] = _clientId,
                ["refresh_token"] = _refresh,
                ["scope"] = Scopes
            }), ct);
            var j = JsonNode.Parse(await res.Content.ReadAsStringAsync(ct))!;
            if (!res.IsSuccessStatusCode)
            {
                if (j["error"]?.GetValue<string>() == "invalid_grant")
                {
                    // 令牌被撤销 / 过期太久：需要重新登录
                    Logout();
                    throw new UnauthorizedAccessException("OneDrive 登录已失效，请重新登录");
                }
                throw new HttpRequestException("OneDrive 令牌刷新失败：" + (j["error"]?.GetValue<string>() ?? res.StatusCode.ToString()));
            }
            _access = j["access_token"]!.GetValue<string>();
            _accessExpUtc = DateTime.UtcNow.AddSeconds((j["expires_in"]?.GetValue<int>() ?? 3600) - 120);
            if (j["refresh_token"]?.GetValue<string>() is { Length: > 0 } rt && rt != _refresh)
            {
                _refresh = rt;
                Save();
            }
            return _access;
        }
        finally
        {
            _tokenLock.Release();
        }
    }

    /// <summary>带令牌发请求；401 刷新令牌重试一次，429 / 503 按 Retry-After 等待后重试</summary>
    private async Task<HttpResponseMessage> SendAsync(Func<HttpRequestMessage> make, CancellationToken ct)
    {
        for (var attempt = 0; ; attempt++)
        {
            var req = make();
            req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", await TokenAsync(ct));
            var res = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
            if (res.StatusCode == HttpStatusCode.Unauthorized && attempt == 0)
            {
                res.Dispose();
                _access = null;
                continue;
            }
            if ((res.StatusCode == HttpStatusCode.TooManyRequests || res.StatusCode == HttpStatusCode.ServiceUnavailable) && attempt < 3)
            {
                var wait = res.Headers.RetryAfter?.Delta ?? TimeSpan.FromSeconds(5 * (attempt + 1));
                res.Dispose();
                await Task.Delay(wait > TimeSpan.FromSeconds(60) ? TimeSpan.FromSeconds(60) : wait, ct);
                continue;
            }
            return res;
        }
    }

    private static async Task EnsureOk(HttpResponseMessage res, string what)
    {
        if (res.IsSuccessStatusCode) return;
        var body = "";
        try { body = await res.Content.ReadAsStringAsync(); } catch { }
        var msg = "";
        try { msg = JsonNode.Parse(body)?["error"]?["message"]?.GetValue<string>() ?? ""; } catch { }
        throw new HttpRequestException($"OneDrive {what}失败（{(int)res.StatusCode}）{msg}");
    }

    private static string Esc(string path) => string.Join("/", path.Split('/').Select(Uri.EscapeDataString));

    // ---------------------------------------------------------------- 文件操作（路径相对于「应用/Ifboard」）

    public sealed record Item(string Id, string Name, long Size);

    /// <summary>列出文件夹；文件夹还不存在时返回空</summary>
    public async Task<List<Item>> ListAsync(string folder, CancellationToken ct)
    {
        var list = new List<Item>();
        string? url = $"{Graph}:/{Esc(folder)}:/children?$select=id,name,size,file&$top=500";
        while (url != null)
        {
            var u = url;
            using var res = await SendAsync(() => new HttpRequestMessage(HttpMethod.Get, u), ct);
            if (res.StatusCode == HttpStatusCode.NotFound) return list;
            await EnsureOk(res, "列目录");
            var j = JsonNode.Parse(await res.Content.ReadAsStringAsync(ct))!;
            foreach (var it in j["value"]!.AsArray())
                if (it?["file"] != null)
                    list.Add(new Item(it["id"]!.GetValue<string>(), it["name"]!.GetValue<string>(), it["size"]?.GetValue<long>() ?? 0));
            url = j["@odata.nextLink"]?.GetValue<string>();
        }
        return list;
    }

    public async Task<byte[]> DownloadAsync(string itemId, CancellationToken ct)
    {
        using var res = await SendAsync(() => new HttpRequestMessage(HttpMethod.Get, $"https://graph.microsoft.com/v1.0/me/drive/items/{itemId}/content"), ct);
        await EnsureOk(res, "下载");
        return await res.Content.ReadAsByteArrayAsync(ct);
    }

    public async Task DownloadToFileAsync(string itemId, string path, Action<long, long>? progress, CancellationToken ct)
    {
        using var res = await SendAsync(() => new HttpRequestMessage(HttpMethod.Get, $"https://graph.microsoft.com/v1.0/me/drive/items/{itemId}/content"), ct);
        await EnsureOk(res, "下载");
        var total = res.Content.Headers.ContentLength ?? 0;
        await using var src = await res.Content.ReadAsStreamAsync(ct);
        await using var dst = new FileStream(path, FileMode.Create, FileAccess.Write, FileShare.None, 1 << 20, true);
        var buf = new byte[1 << 20];
        long got = 0;
        var last = DateTime.MinValue;
        int n;
        while ((n = await src.ReadAsync(buf, ct)) > 0)
        {
            await dst.WriteAsync(buf.AsMemory(0, n), ct);
            got += n;
            if (DateTime.UtcNow - last > TimeSpan.FromMilliseconds(400))
            {
                last = DateTime.UtcNow;
                progress?.Invoke(got, total);
            }
        }
    }

    /// <summary>上传小文件（≤ 4 MB 直接 PUT，更大的走上传会话）</summary>
    public async Task UploadAsync(string path, byte[] data, CancellationToken ct)
    {
        if (data.Length > 4 * 1000 * 1000)
        {
            var tmp = Path.GetTempFileName();
            try
            {
                await File.WriteAllBytesAsync(tmp, data, ct);
                await UploadFileAsync(path, tmp, null, ct);
            }
            finally
            {
                try { File.Delete(tmp); } catch { }
            }
            return;
        }
        using var res = await SendAsync(() => new HttpRequestMessage(HttpMethod.Put, $"{Graph}:/{Esc(path)}:/content")
        {
            Content = new ByteArrayContent(data) { Headers = { ContentType = new MediaTypeHeaderValue("application/octet-stream") } }
        }, ct);
        await EnsureOk(res, "上传");
    }

    /// <summary>大文件：上传会话分片上传（每片 5 MiB，单片失败重试 3 次）</summary>
    public async Task UploadFileAsync(string path, string localFile, Action<long, long>? progress, CancellationToken ct)
    {
        var size = new FileInfo(localFile).Length;
        using var create = await SendAsync(() => new HttpRequestMessage(HttpMethod.Post, $"{Graph}:/{Esc(path)}:/createUploadSession")
        {
            Content = new StringContent("{\"item\":{\"@microsoft.graph.conflictBehavior\":\"replace\"}}", Encoding.UTF8, "application/json")
        }, ct);
        await EnsureOk(create, "创建上传");
        var uploadUrl = JsonNode.Parse(await create.Content.ReadAsStringAsync(ct))!["uploadUrl"]!.GetValue<string>();
        await using var fs = File.OpenRead(localFile);
        var buf = new byte[UploadChunk];
        long off = 0;
        while (off < size)
        {
            var len = (int)Math.Min(UploadChunk, size - off);
            fs.Seek(off, SeekOrigin.Begin);
            var read = 0;
            while (read < len)
            {
                var n = await fs.ReadAsync(buf.AsMemory(read, len - read), ct);
                if (n == 0) throw new EndOfStreamException("文件在上传途中被改短了，请重新发送。");
                read += n;
            }
            for (var attempt = 1; ; attempt++)
            {
                try
                {
                    // 上传地址自带授权，不能再带 Bearer 令牌
                    using var req = new HttpRequestMessage(HttpMethod.Put, uploadUrl) { Content = new ByteArrayContent(buf, 0, len) };
                    req.Content.Headers.ContentRange = new ContentRangeHeaderValue(off, off + len - 1, size);
                    using var res = await Http.SendAsync(req, ct);
                    if (!res.IsSuccessStatusCode) throw new HttpRequestException($"分片上传失败（{(int)res.StatusCode}）");
                    break;
                }
                catch (Exception) when (attempt < 3 && !ct.IsCancellationRequested)
                {
                    await Task.Delay(TimeSpan.FromSeconds(2 * attempt), ct);
                }
            }
            off += len;
            progress?.Invoke(off, size);
        }
    }

    public async Task DeleteAsync(string itemId, CancellationToken ct)
    {
        using var res = await SendAsync(() => new HttpRequestMessage(HttpMethod.Delete, $"https://graph.microsoft.com/v1.0/me/drive/items/{itemId}"), ct);
        if (res.StatusCode != HttpStatusCode.NotFound) await EnsureOk(res, "删除");
    }

    public async Task DeletePathAsync(string path, CancellationToken ct)
    {
        using var res = await SendAsync(() => new HttpRequestMessage(HttpMethod.Delete, $"{Graph}:/{Esc(path)}"), ct);
        if (res.StatusCode != HttpStatusCode.NotFound) await EnsureOk(res, "删除");
    }

    // ---------------------------------------------------------------- IOneDriveStoreClient（词库 / 设置 / 备份同步）

    public async Task<IReadOnlyList<IOneDriveStoreClient.Entry>> ListEntriesAsync(string folderPath, CancellationToken ct)
    {
        var list = new List<IOneDriveStoreClient.Entry>();
        var clean = folderPath.Trim('/');
        string? url = clean.Length == 0
            ? $"{Graph}/children?$select=id,name,size,file,folder,lastModifiedDateTime&$top=500"
            : $"{Graph}:/{Esc(clean)}:/children?$select=id,name,size,file,folder,lastModifiedDateTime&$top=500";
        while (url != null)
        {
            var u = url;
            using var res = await SendAsync(() => new HttpRequestMessage(HttpMethod.Get, u), ct);
            if (res.StatusCode == HttpStatusCode.NotFound) return list;
            await EnsureOk(res, "列目录");
            var j = JsonNode.Parse(await res.Content.ReadAsStringAsync(ct))!;
            foreach (var it in j["value"]!.AsArray())
            {
                if (it == null) continue;
                var isFolder = it["folder"] != null;
                if (!isFolder && it["file"] == null) continue;
                var lmStr = it["lastModifiedDateTime"]?.GetValue<string>();
                var lmMs = DateTimeOffset.TryParse(lmStr, System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.AssumeUniversal, out var dto) ? dto.ToUnixTimeMilliseconds() : 0L;
                list.Add(new IOneDriveStoreClient.Entry(
                    it["id"]!.GetValue<string>(),
                    it["name"]!.GetValue<string>(),
                    isFolder,
                    it["size"]?.GetValue<long>() ?? 0L,
                    lmMs));
            }
            url = j["@odata.nextLink"]?.GetValue<string>();
        }
        return list;
    }

    public async Task<(byte[] Bytes, long LastModifiedMs)?> DownloadPathWithMetaAsync(string filePath, CancellationToken ct)
    {
        var clean = filePath.Trim('/');
        using var metaRes = await SendAsync(() => new HttpRequestMessage(HttpMethod.Get, $"{Graph}:/{Esc(clean)}?$select=id,lastModifiedDateTime"), ct);
        if (metaRes.StatusCode == HttpStatusCode.NotFound) return null;
        await EnsureOk(metaRes, "读取文件信息");
        var j = JsonNode.Parse(await metaRes.Content.ReadAsStringAsync(ct))!;
        var itemId = j["id"]?.GetValue<string>();
        if (string.IsNullOrEmpty(itemId)) return null;
        var lmStr = j["lastModifiedDateTime"]?.GetValue<string>();
        var lmMs = DateTimeOffset.TryParse(lmStr, System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.AssumeUniversal, out var dto) ? dto.ToUnixTimeMilliseconds() : 0L;
        var bytes = await DownloadAsync(itemId, ct);
        return (bytes, lmMs);
    }

    public async Task EnsureFolderPathAsync(string folderPath, CancellationToken ct)
    {
        var segs = folderPath.Split('/', StringSplitOptions.RemoveEmptyEntries);
        var current = "";
        foreach (var seg in segs)
        {
            var parentUrl = current.Length == 0
                ? $"{Graph}/children"
                : $"{Graph}:/{Esc(current)}:/children";
            var payload = new JsonObject
            {
                ["name"] = seg,
                ["folder"] = new JsonObject(),
                ["@microsoft.graph.conflictBehavior"] = "fail"
            }.ToJsonString();
            using var res = await SendAsync(() => new HttpRequestMessage(HttpMethod.Post, parentUrl)
            {
                Content = new StringContent(payload, Encoding.UTF8, "application/json")
            }, ct);
            // 409 Conflict 表示文件夹已存在，视为成功
            if (res.StatusCode != HttpStatusCode.Conflict)
                await EnsureOk(res, "创建文件夹");
            current = current.Length == 0 ? seg : $"{current}/{seg}";
        }
    }
}
