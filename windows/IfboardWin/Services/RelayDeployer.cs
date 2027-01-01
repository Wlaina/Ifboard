using System.IO;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace IfboardWin.Services;

/// <summary>
/// 把云中转（cloudflare/relay）部署到用户自己的 Cloudflare 账号，省掉命令行。
/// 接口顺序、请求格式与错误提示与安卓端 RelayDeployer.kt 保持一致。
/// 令牌仅在本次部署的内存对象里使用，不写文件、不写日志。
/// </summary>
public sealed class RelayDeployer
{
    public const string Name = "ifboard-relay";
    public const string ResourceName = "IfboardWin.Cloudflare.relay.js";
    // 与 cloudflare/relay/wrangler.toml 保持一致
    private const string CompatDate = "2026-11-01";
    public const string SignUpUrl = "https://dash.cloudflare.com/sign-up";

    /// <summary>打开就是填好权限的「创建令牌」页：编辑 Workers、读取账号名</summary>
    public const string TokenUrl =
        "https://dash.cloudflare.com/profile/api-tokens?permissionGroupKeys=" +
        "%5B%7B%22key%22%3A%22workers_scripts%22%2C%22type%22%3A%22edit%22%7D%2C" +
        "%7B%22key%22%3A%22account_settings%22%2C%22type%22%3A%22read%22%7D%5D" +
        "&accountId=*&zoneId=all&name=Ifboard";

    private const string SubdomainAlphabet = "abcdefghijkmnpqrstuvwxyz23456789";

    public sealed record Account(string Id, string Name);

    private sealed class ApiError(int status, int code, string message) : InvalidOperationException(message)
    {
        public int Status { get; } = status;
        public int Code { get; } = code;
    }

    private readonly byte[] _script;
    private readonly HttpClient _http;
    private readonly string _api;
    private string _auth;

    public RelayDeployer(string token, byte[] script, HttpClient http, string api = "https://api.cloudflare.com/client/v4")
    {
        _auth = "Bearer " + (token ?? "").Trim();
        _script = script;
        _http = http;
        _api = api.TrimEnd('/');
    }

    /// <summary>清空内存中的令牌引用</summary>
    public void ClearToken() => _auth = "";

    public static byte[] LoadEmbeddedScript()
    {
        using var s = Assembly.GetExecutingAssembly().GetManifestResourceStream(ResourceName)
                      ?? throw new FileNotFoundException("缺少嵌入的中转脚本资源", ResourceName);
        using var ms = new MemoryStream();
        s.CopyTo(ms);
        return ms.ToArray();
    }

    private async Task<JsonNode?> CallAsync(HttpMethod method, string path, HttpContent? body, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(method, _api + path);
        req.Headers.TryAddWithoutValidation("Authorization", _auth);
        if (body != null) req.Content = body;

        int status;
        string text;
        try
        {
            using var resp = await _http.SendAsync(req, ct);
            status = (int)resp.StatusCode;
            text = await resp.Content.ReadAsStringAsync(ct);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception e) when (e is HttpRequestException or IOException or TaskCanceledException)
        {
            throw new InvalidOperationException("无法连接 Cloudflare，请检查网络后重试", e);
        }

        JsonObject? json = null;
        try { json = JsonNode.Parse(text) as JsonObject; } catch { }

        if (status is >= 200 and <= 299 && json != null)
            return json["result"];

        var err = (json?["errors"] as JsonArray)?.FirstOrDefault() as JsonObject;
        var code = 0;
        if (err?["code"] is JsonValue cv)
        {
            if (cv.TryGetValue<int>(out var ci)) code = ci;
            else if (cv.TryGetValue<string>(out var cs)) int.TryParse(cs, out code);
        }
        var errMsg = err?["message"] is JsonValue mv && mv.TryGetValue<string>(out var ms) ? ms : null;

        var friendly = (status == 400 && code == 6003) || status is 401 or 403
            ? "令牌不对或权限不够，请按步骤重新创建一个"
            : $"Cloudflare 返回错误：{errMsg ?? $"HTTP {status}"}";
        throw new ApiError(status, code, friendly);
    }

    public async Task<IReadOnlyList<Account>> GetAccountsAsync(CancellationToken ct = default)
    {
        var list = new List<Account>();
        if (await CallAsync(HttpMethod.Get, "/accounts?per_page=50", null, ct) is JsonArray arr)
        {
            foreach (var item in arr)
            {
                if (item is not JsonObject o) continue;
                var id = o["id"]?.GetValue<string>();
                if (string.IsNullOrEmpty(id)) continue;
                var name = o["name"]?.GetValue<string>() ?? "";
                list.Add(new Account(id, name));
            }
        }
        if (list.Count == 0)
            throw new InvalidOperationException("这个令牌看不到任何账号，请按步骤重新创建一个");
        return list;
    }

    /// <summary>上传中转并打开 workers.dev 地址。返回 https://ifboard-relay.&lt;子域名&gt;.workers.dev</summary>
    public async Task<string> DeployAsync(Account account, Action<string>? progress = null, CancellationToken ct = default)
    {
        var basePath = $"/accounts/{account.Id}/workers";
        progress?.Invoke("正在检查账号…");

        string? migrationTag = null;
        if (await CallAsync(HttpMethod.Get, $"{basePath}/scripts", null, ct) is JsonArray scripts)
        {
            foreach (var item in scripts)
            {
                if (item is JsonObject o && o["id"]?.GetValue<string>() == Name)
                {
                    migrationTag = o["migration_tag"]?.GetValue<string>();
                    break;
                }
            }
        }

        var sub = await EnsureSubdomainAsync(basePath, ct);

        progress?.Invoke("正在上传中转程序…");
        using (var upload = BuildUploadContent(withMigration: string.IsNullOrEmpty(migrationTag)))
        {
            await CallAsync(HttpMethod.Put, $"{basePath}/scripts/{Name}", upload, ct);
        }

        progress?.Invoke("正在打开访问地址…");
        var enableBody = JsonContentOf(new JsonObject { ["enabled"] = true, ["previews_enabled"] = false });
        using (enableBody)
        {
            await CallAsync(HttpMethod.Post, $"{basePath}/scripts/{Name}/subdomain", enableBody, ct);
        }

        return $"https://{Name}.{sub}.workers.dev";
    }

    private async Task<string> EnsureSubdomainAsync(string basePath, CancellationToken ct)
    {
        string? current = null;
        try
        {
            if (await CallAsync(HttpMethod.Get, $"{basePath}/subdomain", null, ct) is JsonObject o)
                current = o["subdomain"]?.GetValue<string>();
        }
        catch (ApiError e) when (e.Status == 404 || e.Code == 10007)
        {
            // 新账号还没有 workers.dev 子域名
            current = null;
        }

        if (!string.IsNullOrEmpty(current)) return current;

        var chars = new char[10];
        for (var i = 0; i < chars.Length; i++)
            chars[i] = SubdomainAlphabet[RandomNumberGenerator.GetInt32(SubdomainAlphabet.Length)];
        var name = "ifb-" + new string(chars);

        using var body = JsonContentOf(new JsonObject { ["subdomain"] = name });
        await CallAsync(HttpMethod.Put, $"{basePath}/subdomain", body, ct);
        return name;
    }

    private static StringContent JsonContentOf(JsonObject obj) =>
        new(obj.ToJsonString(), new UTF8Encoding(false), "application/json");

    private MultipartFormDataContent BuildUploadContent(bool withMigration)
    {
        var meta = new JsonObject
        {
            ["main_module"] = "index.js",
            ["compatibility_date"] = CompatDate,
            ["bindings"] = new JsonArray
            {
                new JsonObject
                {
                    ["type"] = "durable_object_namespace",
                    ["name"] = "ROOMS",
                    ["class_name"] = "Room"
                }
            }
        };
        // 迁移只能做一次：已经部署过的更新时不再带
        if (withMigration)
        {
            meta["migrations"] = new JsonObject
            {
                ["new_tag"] = "v1",
                ["new_sqlite_classes"] = new JsonArray { "Room" }
            };
        }

        var form = new MultipartFormDataContent();
        var metaPart = JsonContentOf(meta);
        form.Add(metaPart, "metadata");

        var scriptPart = new ByteArrayContent(_script);
        scriptPart.Headers.ContentType = MediaTypeHeaderValue.Parse("application/javascript+module");
        form.Add(scriptPart, "index.js", "index.js");
        return form;
    }

    public static async Task<bool> CheckAddressAsync(string url, CancellationToken ct = default, bool serverOnly = false)
    {
        var handler = new HttpClientHandler { AllowAutoRedirect = !serverOnly && !SyncInvite.IsSelfHosted(url) };
        using var http = new HttpClient(handler) { Timeout = TimeSpan.FromSeconds(10) };
        if (url.StartsWith("ws://", StringComparison.OrdinalIgnoreCase) || url.StartsWith("wss://", StringComparison.OrdinalIgnoreCase))
            url = "http" + url[2..];
        return await new RelayDeployer("", [], http).IsUpAsync(url, ct, serverOnly);
    }

    /// <summary>自建中继的公开标识和通过密钥验证后的响应不同。</summary>
    public async Task<bool> IsUpAsync(string url, CancellationToken ct = default, bool serverOnly = false)
    {
        try
        {
            var path = serverOnly ? "/ifboard/health" : "/health";
            using var resp = await _http.GetAsync(url.TrimEnd('/') + path, ct);
            if (!resp.IsSuccessStatusCode) return false;
            var body = await resp.Content.ReadAsStringAsync(ct);
            return serverOnly ? body.Trim() == "ifboard relay ready" : body.StartsWith("ifboard relay ok", StringComparison.Ordinal);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch
        {
            return false;
        }
    }
}
