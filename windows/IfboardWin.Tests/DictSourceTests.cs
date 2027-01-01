using System.IO;
using System.IO.Compression;
using System.Net;
using System.Net.Http;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

/// <summary>GitHub 限次数或连不上时，词库检查更新要能换别的源；校验不能放松，报错要看得懂</summary>
public class DictSourceTests
{
    private sealed class Net(Func<string, HttpResponseMessage?> handle) : HttpMessageHandler
    {
        public readonly List<string> Asked = [];
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage req, CancellationToken ct)
        {
            var url = req.RequestUri!.ToString();
            Asked.Add(url);
            return Task.FromResult(handle(url) ?? throw new HttpRequestException("No such host is known. (x:443)", new SocketException(11001)));
        }
    }

    private static HttpResponseMessage Ok(string body) => new(HttpStatusCode.OK) { Content = new StringContent(body) };
    private static HttpResponseMessage Ok(byte[] body) => new(HttpStatusCode.OK) { Content = new ByteArrayContent(body) };
    private static HttpResponseMessage Code(int code) => new((HttpStatusCode)code) { Content = new StringContent("API rate limit exceeded") };
    private static HttpResponseMessage Jump(int code, string to)
    {
        var r = new HttpResponseMessage((HttpStatusCode)code);
        r.Headers.Location = new Uri(to, UriKind.RelativeOrAbsolute);
        return r;
    }

    // CNB 2026-12-28 实际返回的样子（删掉了用不到的字段）
    private static string Cnb(string version, string sha) => $$"""
        {"id":"2135323410511548416","tag_ref":"refs/tags/v{{version}}","title":"v{{version}}-Rime万象拼音输入方案","published_at":"2026-12-22T10:35:48Z","is_latest":true,
         "assets":[{"name":"rime-wanxiang-pure.zip","path":"/x/pure.zip","hash_algo":"sha256","hash_value":"{{new string('1', 64)}}","size_in_byte":1},
                   {"path":"/amzxyz/rime-wanxiang/-/releases/download/v{{version}}/rime-wanxiang-base.zip","name":"rime-wanxiang-base.zip","hash_algo":"sha256","hash_value":"{{sha}}","size_in_byte":26349329,"updated_at":"2026-12-22T10:35:50Z"}]}
        """;

    private const string TagPage = "https://github.com/amzxyz/rime-wanxiang/releases/tag/v18.4.2";
    private static readonly string Sha = new('a', 64);

    private static void AssertPlain(string message)
    {
        Assert.Matches("[\u4e00-\u9fff]", message);
        Assert.DoesNotMatch(@"HTTP|\b[45]\d\d\b|status code|Exception|host", message);
    }

    [Theory]
    [InlineData(403)]
    [InlineData(429)]
    [InlineData(0)] // 连不上
    public async Task WanxiangFallsBackToCnb(int github)
    {
        var net = new Net(url => url switch
        {
            WanxiangDictService.GithubLatestReleaseApi => github == 0 ? null : Code(github),
            WanxiangDictService.GithubLatestPage => github == 0 ? null : Jump(302, TagPage),
            WanxiangDictService.CnbLatestReleaseApi => Jump(307, "/amzxyz/rime-wanxiang/-/releases/moved"),
            "https://cnb.cool/amzxyz/rime-wanxiang/-/releases/moved" => Ok(Cnb("18.4.2", Sha)),
            _ => null
        });
        using var http = new HttpClient(net);
        var r = await WanxiangDictService.CheckUpdateAsync(http);
        Assert.Equal("18.4.2", r.Version);
        Assert.Equal(Sha, r.Sha256);
        Assert.Equal("https://cnb.cool/amzxyz/rime-wanxiang/-/releases/download/v18.4.2/rime-wanxiang-base.zip", r.DownloadUrl);
    }

    [Fact]
    public async Task WanxiangRedirectAloneTellsVersionButNeverInstalls()
    {
        using var http = new HttpClient(new Net(url => url switch
        {
            WanxiangDictService.GithubLatestReleaseApi => Code(403),
            WanxiangDictService.GithubLatestPage => Jump(302, TagPage),
            WanxiangDictService.CnbLatestReleaseApi => Ok(Cnb("18.4.1", Sha)), // 镜像还没跟上，不能拿旧的当新的
            _ => null
        }));
        var r = await WanxiangDictService.CheckUpdateAsync(http);
        Assert.Equal("18.4.2", r.Version);
        Assert.Null(r.Sha256);

        var dir = Directory.CreateTempSubdirectory("ifb-wx-").FullName;
        try
        {
            var ex = await Assert.ThrowsAsync<InvalidDataException>(() =>
                WanxiangDictService.UpdateFromReleaseAsync(r, null, http, dir, dir, deployAfter: false));
            AssertPlain(NetErrors.Describe(ex));
            Assert.Empty(Directory.GetFileSystemEntries(dir));
        }
        finally { Directory.Delete(dir, recursive: true); }
    }

    [Theory]
    [InlineData("https://evil.test/amzxyz/rime-wanxiang/releases/tag/v99.0")]
    [InlineData("http://github.com/amzxyz/rime-wanxiang/releases/tag/v99.0")]
    [InlineData("https://github.com/login")]
    [InlineData("https://github.com/amzxyz/rime-wanxiang/releases/tag/v1/../../x")]
    public void WanxiangIgnoresOddRedirects(string to) => Assert.Null(WanxiangDictService.VersionFromReleaseUrl(to));

    [Theory]
    [InlineData(403, "请求已达上限")]
    [InlineData(429, "请求已达上限")]
    [InlineData(500, "无法连接 GitHub")]
    [InlineData(0, "无法连接 GitHub")]
    public async Task EverythingDownGivesPlainWords(int github, string expected)
    {
        using var http = new HttpClient(new Net(url => github != 0 && url.StartsWith("https://api.github.com/") ? Code(github) : null));
        var dir = Directory.CreateTempSubdirectory("ifb-none-").FullName;
        try
        {
            foreach (var ex in new[]
                     {
                         await Assert.ThrowsAsync<HttpRequestException>(() => WanxiangDictService.CheckUpdateAsync(http)),
                         await Assert.ThrowsAsync<HttpRequestException>(() => RimeIceDictUpdater.CheckUpdateAsync(http, rimeDir: dir))
                     })
            {
                var text = NetErrors.Describe(ex);
                AssertPlain(text);
                Assert.Contains(expected, text);
                Assert.Contains("备用源不可用", text);
            }
        }
        finally { Directory.Delete(dir, recursive: true); }
    }

    [Fact]
    public void WanxiangComparesVersionsAndNeverMixesDigestsOfTwoSources()
    {
        var dir = Directory.CreateTempSubdirectory("ifb-wxcmp-").FullName;
        try
        {
            void Local(string version, string? source) => WanxiangDictService.SaveLocalMeta(
                new WanxiangDictService.LocalMeta { Version = version, Sha256 = Sha, Source = source }, dir);
            bool Has(string version, string? sha, string? source) => WanxiangDictService.HasUpdateAvailable(
                new WanxiangDictService.RemoteRelease(version, "", sha, 0, "", source), dir, dir);
            var other = new string('b', 64);

            Local("18.4.2", null);
            Assert.True(Has("18.10.0", null, null));       // 10 比 4 大
            Assert.False(Has("18.4.1", other, "CNB"));     // 镜像落后，不往回退
            Assert.False(Has("18.4.2", other, "CNB"));     // 同一版，两个源的包本来就不同
            Assert.True(Has("18.4.2", other, null));       // 同一个源重新打了包
            Assert.False(Has("18.4.2", Sha, null));
            Local("18.4.2", "CNB");
            Assert.False(Has("18.4.2", other, null));
        }
        finally { Directory.Delete(dir, recursive: true); }
    }

    [Fact]
    public async Task WanxiangDownloadFallsBackToMirrorWithItsOwnDigest()
    {
        static byte[] Zip(string mark)
        {
            using var ms = new MemoryStream();
            using (var z = new ZipArchive(ms, ZipArchiveMode.Create, leaveOpen: true))
                foreach (var n in new[] { "zi", "jichu", "cuoyin", "duoyin", "diming", "mingren", "yiren" })
                {
                    using var w = new StreamWriter(z.CreateEntry($"dicts/{n}.dict.yaml").Open(), new UTF8Encoding(false));
                    w.Write($"# {mark}\n---\nname: {n}\nversion: \"1\"\nsort: by_weight\n...\n你好\tnǐ hǎo\t100\n");
                }
            return ms.ToArray();
        }
        static string Hash(byte[] b) => Convert.ToHexString(SHA256.HashData(b)).ToLowerInvariant();

        var mirror = Zip("镜像打的包");
        var badMirror = false;
        using var http = new HttpClient(new Net(url =>
            url == WanxiangDictService.CnbLatestReleaseApi ? Ok(Cnb("99.1.0", badMirror ? Sha : Hash(mirror)))
            : url.StartsWith("https://cnb.cool/") ? Ok(mirror) : null));
        var remote = new WanxiangDictService.RemoteRelease("99.1.0", "https://github.com/x.zip", Hash(Zip("GitHub 打的包")), 1, "");
        var dir = Directory.CreateTempSubdirectory("ifb-wxdl-").FullName;
        try
        {
            badMirror = true;
            var ex = await Assert.ThrowsAsync<InvalidDataException>(() =>
                WanxiangDictService.UpdateFromReleaseAsync(remote, null, http, dir, dir, deployAfter: false));
            AssertPlain(NetErrors.Describe(ex));
            Assert.False(WanxiangDictService.IsDownloaded(dir));

            badMirror = false;
            await WanxiangDictService.UpdateFromReleaseAsync(remote, null, http, dir, dir, deployAfter: false);
            Assert.True(WanxiangDictService.IsDownloaded(dir));
            Assert.Equal("CNB", WanxiangDictService.ReadLocalMeta(dir, dir)!.Source);
            Assert.False(WanxiangDictService.HasUpdateAvailable(remote, dir, dir)); // 换源装的，不会一直提示有新版
        }
        finally { Directory.Delete(dir, recursive: true); }
    }

    // ---------------------------------------------------------------- 雾凇

    private const string Commit = "1b6b7d8f02889df9a7fb17e6597bcb4b3835c8f9";
    private const string Feed = $"""
        <?xml version="1.0" encoding="UTF-8"?><feed><updated>2026-12-24T09:49:14Z</updated>
          <entry><id>tag:github.com,2008:Grit::Commit/{Commit}</id><title>dict(cn)</title><updated>2026-12-23T09:49:14Z</updated></entry>
          <entry><id>tag:github.com,2008:Grit::Commit/a324536f15d62f0f46315c4ee93f58d01d294342</id><updated>2026-12-14T05:27:59Z</updated></entry></feed>
        """;

    private static string Dict(string name, string date, string word) =>
        $"# 说明\n---\nname: {name}\nversion: \"{date}\"\nsort: by_weight\n...\n{word}\tci\t1\n";

    private static string Listing(Func<string, string> content) => "{\"files\":[" + string.Join(",",
        RimeIceDictUpdater.DictFiles.Select(n =>
        {
            var b = Encoding.UTF8.GetBytes(content(n));
            return $$"""{"name":"/cn_dicts/{{n}}","hash":"{{Convert.ToBase64String(SHA256.HashData(b))}}","size":{{b.Length}}}""";
        }).Append("""{"name":"/README.md","hash":"x","size":1}""")) + "]}";

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task RimeIceUsesCommitFeedOrTagWhenApiFails(bool githubPageUp)
    {
        var dir = Directory.CreateTempSubdirectory("ifb-ice2-").FullName;
        try
        {
            var cn = Directory.CreateDirectory(Path.Combine(dir, "cn_dicts")).FullName;
            foreach (var n in RimeIceDictUpdater.DictFiles) File.WriteAllText(Path.Combine(cn, n), Dict(n, "2026-06-01", "旧"));
            string Remote(string n) => n == "ext.dict.yaml" ? Dict(n, "2026-12-23", "新") : Dict(n, "2026-06-01", "旧");

            var at = githubPageUp ? Commit : "2026.12.20";
            var served = "坏掉的内容";
            var net = new Net(url =>
                url.StartsWith("https://api.github.com/") ? Code(403)
                : url == RimeIceDictUpdater.CommitFeed ? githubPageUp ? Ok(Feed) : null
                : url == RimeIceDictUpdater.JsDelivrVersions ? Ok("""{"versions":[{"version":"2026.06.30"},{"version":"2026.12.20"},{"version":"nightly"}]}""")
                : url == $"{RimeIceDictUpdater.JsDelivrVersions}@{at}?structure=flat" ? Ok(Listing(Remote))
                : url == $"https://cdn.jsdelivr.net/gh/iDvel/rime-ice@{at}/cn_dicts/ext.dict.yaml" ? Ok(githubPageUp ? served : "坏掉的内容")
                : url == $"https://fastly.jsdelivr.net/gh/iDvel/rime-ice@{at}/cn_dicts/ext.dict.yaml" ? Ok(served)
                : null);
            using var http = new HttpClient(net);

            var r = await RimeIceDictUpdater.CheckUpdateAsync(http, rimeDir: dir);
            Assert.Equal(githubPageUp ? "2026-12-23" : "2026-12-20", r.TagName);
            Assert.Equal("ext.dict.yaml", Assert.Single(r.Files).Name);

            // 备用源的内容也要核对 SHA-256
            var ex = await Assert.ThrowsAnyAsync<Exception>(() => RimeIceDictUpdater.UpdateFromReleaseAsync(r, null, http, dir, deployAfter: false));
            AssertPlain(NetErrors.Describe(ex));
            Assert.Contains("旧", File.ReadAllText(Path.Combine(cn, "ext.dict.yaml")));

            served = Remote("ext.dict.yaml");
            await RimeIceDictUpdater.UpdateFromReleaseAsync(r, null, http, dir, deployAfter: false);
            Assert.Contains("新", File.ReadAllText(Path.Combine(cn, "ext.dict.yaml")));
            Assert.DoesNotContain(net.Asked, u => u.Contains("cnb.cool")); // CNB 上没有雾凇的仓库

            if (githubPageUp)
                Assert.False(RimeIceDictUpdater.HasUpdateAvailable(await RimeIceDictUpdater.CheckUpdateAsync(http, rimeDir: dir)));
            else
            {
                // 备用源上只有落后的正式发布：不往回退，也不谎称「已是最新」
                var stale = await Assert.ThrowsAsync<HttpRequestException>(() => RimeIceDictUpdater.CheckUpdateAsync(http, rimeDir: dir));
                AssertPlain(NetErrors.Describe(stale));
                Assert.Contains("备用源暂无更新版本", stale.Message);
            }
        }
        finally { Directory.Delete(dir, recursive: true); }
    }

    [Fact]
    public void JsDelivrListingWithoutDigestOrFileIsRefused()
    {
        var good = Listing(n => Dict(n, "2026-12-23", "x"));
        Assert.Equal(6, RimeIceDictUpdater.ParseJsDelivrFiles(good).Count);
        Assert.Throws<InvalidDataException>(() => RimeIceDictUpdater.ParseJsDelivrFiles(good.Replace("/cn_dicts/ext.dict.yaml", "/cn_dicts/no.dict.yaml")));
        Assert.Throws<InvalidDataException>(() => RimeIceDictUpdater.ParseJsDelivrFiles(new Regex("\"hash\":\"[^\"]+\"").Replace(good, "\"hash\":\"\"", 1)));
    }

    [Fact]
    public void SystemErrorsBecomePlainWords()
    {
        foreach (var ex in new Exception[]
                 {
                     new HttpRequestException("Response status code does not indicate success: 403 (rate limit exceeded).", null, HttpStatusCode.Forbidden),
                     new HttpRequestException("Response status code does not indicate success: 404 (Not Found).", null, HttpStatusCode.NotFound),
                     new HttpRequestException("不知道这样的主机。 (api.github.com:443)", new SocketException(11001)),
                     new TaskCanceledException("The request was canceled due to the configured HttpClient.Timeout of 15 seconds elapsing."),
                     new System.Text.Json.JsonException("'<' is an invalid start of a value."),
                     new InvalidOperationException("Sequence contains no elements"),
                     new InvalidOperationException("更新失败：HTTP 403", new HttpRequestException("x", null, HttpStatusCode.Forbidden))
                 })
            AssertPlain(NetErrors.Describe(ex));
        Assert.Equal("自己写的话。", NetErrors.Describe(new InvalidOperationException("自己写的话。")));
    }
}
