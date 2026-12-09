using System.Collections.Concurrent;
using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

/// <summary>云中转传文件格式向量（由 Node 生成，与安卓 CloudXferTest.kt、iOS CloudXferTests.swift 同一组）</summary>
public class CloudXferTests
{
    private static byte[] Unhex(string s) => Convert.FromHexString(s);

    private static readonly byte[] Store = Unhex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
    private const string Xid = "00112233445566778899aabbccddeeff";

    [Fact]
    public void OpensChunksSealedByNode()
    {
        var c0 = Unhex("a0a1a2a3a4a5a6a7a8a9aaabaf7e1e4224b9669f0109e8a6635ab4ac11c22a76f7c5620ff47b48ed5f9b3270c4f8a90a917eded4d1df1d1610a4");
        Assert.Equal("Ifboard cloud transfer chunk 0", Encoding.UTF8.GetString(CloudStore.Open(Store, CloudXfer.ChunkAad(Xid, 0), c0)!));
        // 块号算进 AAD：换位置必须解不开
        Assert.Null(CloudStore.Open(Store, CloudXfer.ChunkAad(Xid, 1), c0));
        Assert.Empty(CloudStore.Open(Store, CloudXfer.ChunkAad(Xid, 1), Unhex("b0b1b2b3b4b5b6b7b8b9babb5274c77d77b04483c94653f32ed1b74d"))!);
    }

    [Fact]
    public void OpensManifestSealedByNode()
    {
        var m = CloudXfer.OpenManifest(Store, Unhex("c0c1c2c3c4c5c6c7c8c9cacb7b6a51454d49ba7ce0b09980088ed8667d42d10d0fd12b8e1ff67d3c004a478e85aff6c610b92660ac29317c9fa247a5af0bbe17b7ef9a3b6290a5384d7215697558a911cbb515d607b7222fc47b3df52d278895e43414bd9b4dd125d07821f3a2b546c6723af8c93369a76c3cea2fafed64b64547d3d2872b48354c9a0f8220581533766de62bfb491757035d2fcc0f97411886e465a74a20ce335f4730d8c509269f1f11d48109ce65023d08c7c8c775b62f5eace672bec0e525827c7d07869ccb46976d9e9e9a7141867dab1d3eabb7fbb4f50e686e53677dcc1709822cb4141618c823ef16f827dd2d32e609be5385d7f42e11f7c99ac4e2511563496bbf6cc4249c46706e00cec82178363dad5d2ece6de5"));
        Assert.NotNull(m);
        Assert.Equal(Xid, m.Xid);
        Assert.Equal("测试.txt", m.Name);
        Assert.Equal(30L, m.Size);
        Assert.Equal("9108ce6f421b46a463a2b5cd89f733202a88ce004e6ca854e189ebd107e88217", m.Sha);
        Assert.Equal(2, m.Chunks);
        Assert.Equal("ad0011223344", m.From);
        Assert.Equal("小米 14", m.FromName);
        Assert.Equal(["pc01"], m.To);
        Assert.Equal(1796800000000L, m.Ts);
    }

    [Fact]
    public void ManifestRoundTripAndChunkCount()
    {
        var m = new CloudXfer.Manifest(Xid, "a b.zip", 5, "ab", "application/zip", 1, "me", "我", ["x", "y"], 7);
        var back = CloudXfer.OpenManifest(Store, CloudXfer.SealManifest(Store, m));
        Assert.NotNull(back);
        Assert.Equal(m with { To = [] }, back with { To = [] });
        Assert.Equal(m.To, back.To);
        Assert.Equal(1, CloudXfer.ChunkCount(0));
        Assert.Equal(1, CloudXfer.ChunkCount(CloudXfer.Chunk));
        Assert.Equal(2, CloudXfer.ChunkCount(CloudXfer.Chunk + 1L));
        Assert.Equal(25, CloudXfer.ChunkCount(CloudXfer.MaxFile));
    }

    [Fact]
    public void ManifestWithOtherKeyOrAadIsRejected()
    {
        var m = new CloudXfer.Manifest(Xid, "f", 1, "00", "x/y", 1, "a", "b", ["c"], 1);
        var sealedManifest = CloudXfer.SealManifest(Store, m);
        var other = (byte[])Store.Clone();
        other[0] ^= 1;
        Assert.Null(CloudXfer.OpenManifest(other, sealedManifest));
        // 清单用 "IFBX0"，块用 "IFBX1:…"：互相解不开
        Assert.Null(CloudStore.Open(Store, CloudXfer.ChunkAad(Xid, 0), sealedManifest));
        Assert.Null(CloudXfer.OpenManifest(Store, [1, 2, 3]));
    }

    [Fact]
    public void NewXidIs32LowerHex()
    {
        var a = CloudXfer.NewXid();
        Assert.True(CloudXfer.IsXid(a));
        Assert.NotEqual(a, CloudXfer.NewXid());
        Assert.False(CloudXfer.IsXid("../etc"));
        Assert.False(CloudXfer.IsXid(a.ToUpperInvariant()));
    }

    // ---------------------------------------------------------------- 与一个内存里的假中转走完整流程

    private const string Room = "ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12";
    private const string Token = "cd34cd34cd34cd34cd34cd34cd34cd34cd34cd34cd34cd34cd34cd34cd34cd34";

    /// <summary>按 cloudflare/relay 的 /x 接口约定实现的最小假中转，只用来验证客户端的请求与流程</summary>
    private sealed class FakeRelay : IDisposable
    {
        private readonly HttpListener _l = new();
        private readonly CancellationTokenSource _cts = new();
        public readonly string BaseUrl;
        public readonly ConcurrentDictionary<string, byte[]> Chunks = new();
        public readonly ConcurrentDictionary<string, byte[]> Manifests = new();
        public readonly ConcurrentDictionary<string, string> Targets = new();
        public readonly ConcurrentQueue<string> Log = new();
        public int FailPutsWith503;      // 前几次 PUT 返回 503（重试用）
        public int RejectPutsWith413;    // 非 0：PUT 一律 413

        public FakeRelay()
        {
            int port;
            using (var t = new System.Net.Sockets.TcpListener(IPAddress.Loopback, 0))
            {
                t.Start();
                port = ((IPEndPoint)t.LocalEndpoint).Port;
            }
            BaseUrl = $"http://127.0.0.1:{port}";
            _l.Prefixes.Add(BaseUrl + "/");
            _l.Start();
            _ = Task.Run(async () =>
            {
                while (!_cts.IsCancellationRequested)
                {
                    HttpListenerContext c;
                    try { c = await _l.GetContextAsync(); }
                    catch { return; }
                    try { Handle(c); }
                    catch { try { c.Response.StatusCode = 500; c.Response.Close(); } catch { } }
                }
            });
        }

        private static void Reply(HttpListenerContext c, int code, byte[]? body = null, string type = "application/octet-stream")
        {
            c.Response.StatusCode = code;
            c.Response.ContentType = type;
            if (body != null) c.Response.OutputStream.Write(body);
            c.Response.Close();
        }

        private void Handle(HttpListenerContext c)
        {
            var req = c.Request;
            var path = req.Url!.AbsolutePath;
            Log.Enqueue($"{req.HttpMethod} {path}");
            if (req.Headers["Authorization"] != "Bearer " + Token) { Reply(c, 401); return; }
            var dev = req.Headers["X-Ifb-Dev"];
            if (string.IsNullOrEmpty(dev)) { Reply(c, 400); return; }
            var parts = path.Trim('/').Split('/');
            // v1 / room / x [/ xid [/ n]]
            if (parts.Length < 3 || parts[0] != "v1" || parts[1] != Room || parts[2] != "x") { Reply(c, 404); return; }
            var xid = parts.Length > 3 ? parts[3] : null;
            var n = parts.Length > 4 ? parts[4] : null;
            switch (req.HttpMethod)
            {
                case "PUT" when xid != null && n != null:
                    if (RejectPutsWith413 != 0) { Reply(c, 413); return; }
                    if (Interlocked.Decrement(ref FailPutsWith503) >= 0) { Reply(c, 503); return; }
                    using (var ms = new MemoryStream())
                    {
                        req.InputStream.CopyTo(ms);
                        Chunks[$"{xid}/{n}"] = ms.ToArray();
                    }
                    Reply(c, 200, "{}"u8.ToArray(), "application/json");
                    return;
                case "POST" when xid != null && n == null:
                {
                    var chunks = int.Parse(req.Headers["X-Ifb-Chunks"]!);
                    for (var i = 0; i < chunks; i++)
                        if (!Chunks.ContainsKey($"{xid}/{i}")) { Reply(c, 409); return; }
                    using var ms = new MemoryStream();
                    req.InputStream.CopyTo(ms);
                    Manifests[xid] = ms.ToArray();
                    Targets[xid] = req.Headers["X-Ifb-To"]!;
                    Reply(c, 200, "{}"u8.ToArray(), "application/json");
                    return;
                }
                case "GET" when xid == null:
                {
                    var list = Manifests.Keys.Where(k => Targets[k].Split(',').Contains(dev)).Select(k => new
                    {
                        xid = k, ts = 1L, chunks = Chunks.Keys.Count(ck => ck.StartsWith(k + "/")),
                        size = Chunks.Where(kv => kv.Key.StartsWith(k + "/")).Sum(kv => (long)kv.Value.Length)
                    });
                    Reply(c, 200, JsonSerializer.SerializeToUtf8Bytes(new { xfers = list, used = 0, quota = 300 * 1024 * 1024 }), "application/json");
                    return;
                }
                case "GET" when xid != null && n == null:
                    if (Manifests.TryGetValue(xid, out var mf)) Reply(c, 200, mf); else Reply(c, 404);
                    return;
                case "GET" when xid != null && n != null:
                    if (Chunks.TryGetValue($"{xid}/{n}", out var ch)) Reply(c, 200, ch); else Reply(c, 404);
                    return;
                case "DELETE" when xid != null:
                    Manifests.TryRemove(xid, out _);
                    Targets.TryRemove(xid, out _);
                    foreach (var k in Chunks.Keys.Where(k => k.StartsWith(xid + "/")).ToList()) Chunks.TryRemove(k, out _);
                    Reply(c, 204);
                    return;
            }
            Reply(c, 404);
        }

        public void Dispose()
        {
            _cts.Cancel();
            try { _l.Close(); } catch { }
        }
    }

    private static CloudXfer Client(FakeRelay r, string dev) => new(r.BaseUrl, Room, Store, Token, dev);

    private static byte[] RandomBytes(int n)
    {
        var b = new byte[n];
        new Random(42).NextBytes(b);
        return b;
    }

    [Theory]
    [InlineData(0)]
    [InlineData(5)]
    [InlineData(CloudXfer.Chunk)]
    [InlineData(CloudXfer.Chunk + 7)]
    public async Task SendReceiveRoundTripThroughFakeRelay(int size)
    {
        using var relay = new FakeRelay();
        var data = RandomBytes(size);
        var sender = Client(relay, "phone1");
        var receiver = Client(relay, "pc01");
        var seen = new List<long>();
        var xid = await sender.SendAsync("报告 1.pdf", "application/pdf", ["pc01"], "小米 14", () => new MemoryStream(data),
            (done, total) => { seen.Add(done); Assert.Equal(size, total); }, CancellationToken.None);
        Assert.True(CloudXfer.IsXid(xid));
        Assert.Equal(size, seen[^1]);
        Assert.Equal(CloudXfer.ChunkCount(size), relay.Chunks.Count);

        // 别的设备看不到；目标设备能看到
        Assert.Empty(await Client(relay, "other").PendingAsync(CancellationToken.None));
        var pending = await receiver.PendingAsync(CancellationToken.None);
        var p = Assert.Single(pending);
        Assert.Equal(xid, p.Xid);

        var m = await receiver.ManifestAsync(xid, CancellationToken.None);
        Assert.NotNull(m);
        Assert.Equal("报告 1.pdf", m.Name);
        Assert.Equal(size, m.Size);
        Assert.Equal("phone1", m.From);
        Assert.Equal("小米 14", m.FromName);
        Assert.Equal(["pc01"], m.To);
        Assert.Equal(Convert.ToHexString(SHA256.HashData(data)).ToLowerInvariant(), m.Sha);

        var tmp = Path.Combine(Path.GetTempPath(), $"ifb-test-{Guid.NewGuid():N}");
        try
        {
            await receiver.DownloadAsync(m, tmp, (_, _) => { }, CancellationToken.None);
            Assert.Equal(data, await File.ReadAllBytesAsync(tmp));
        }
        finally
        {
            File.Delete(tmp);
        }
        await receiver.AckAsync(xid);
        Assert.Empty(relay.Chunks);
        Assert.Empty(await receiver.PendingAsync(CancellationToken.None));
    }

    [Fact]
    public async Task ChunkOnTheWireIsSealedWithIndexedAad()
    {
        using var relay = new FakeRelay();
        var data = RandomBytes(CloudXfer.Chunk + 3);
        var xid = await Client(relay, "phone1").SendAsync("a", "x/y", ["pc01"], "p", () => new MemoryStream(data), (_, _) => { }, CancellationToken.None);
        var c0 = relay.Chunks[$"{xid}/0"];
        var c1 = relay.Chunks[$"{xid}/1"];
        Assert.Equal(CloudXfer.Chunk + 28, c0.Length);
        Assert.Equal(3 + 28, c1.Length);
        Assert.Equal(data.AsSpan(0, CloudXfer.Chunk).ToArray(), CloudStore.Open(Store, CloudXfer.ChunkAad(xid, 0), c0));
        Assert.Null(CloudStore.Open(Store, CloudXfer.ChunkAad(xid, 1), c0));
        Assert.Equal(data.AsSpan(CloudXfer.Chunk).ToArray(), CloudStore.Open(Store, CloudXfer.ChunkAad(xid, 1), c1));
    }

    [Fact]
    public async Task UploadRetriesOn5xx()
    {
        using var relay = new FakeRelay { FailPutsWith503 = 2 };
        var xid = await Client(relay, "phone1").SendAsync("a.txt", "text/plain", ["pc01"], "p", () => new MemoryStream([1, 2, 3]), (_, _) => { }, CancellationToken.None);
        Assert.True(relay.Manifests.ContainsKey(xid));
        Assert.Equal(3, relay.Log.Count(l => l.StartsWith("PUT")));
    }

    [Fact]
    public async Task Status413BecomesRejectedAndNothingIsLeftBehind()
    {
        using var relay = new FakeRelay { RejectPutsWith413 = 1 };
        await Assert.ThrowsAsync<CloudXfer.RejectedException>(() =>
            Client(relay, "phone1").SendAsync("a", "x/y", ["pc01"], "p", () => new MemoryStream([1]), (_, _) => { }, CancellationToken.None));
        Assert.Empty(relay.Manifests);
        Assert.Contains(relay.Log, l => l.StartsWith("DELETE"));
    }

    [Fact]
    public async Task WrongTokenIsNotRetried()
    {
        using var relay = new FakeRelay();
        var bad = new CloudXfer(relay.BaseUrl, Room, Store, "ee" + Token[2..], "pc01");
        await Assert.ThrowsAsync<CloudXfer.NoRetryException>(() => bad.PendingAsync(CancellationToken.None));
        Assert.Single(relay.Log, l => l.StartsWith("GET"));
    }

    [Fact]
    public async Task DownloadDetectsTamperingAndWrongKey()
    {
        using var relay = new FakeRelay();
        var data = RandomBytes(100);
        var xid = await Client(relay, "phone1").SendAsync("a", "x/y", ["pc01"], "p", () => new MemoryStream(data), (_, _) => { }, CancellationToken.None);
        var rx = Client(relay, "pc01");
        var m = (await rx.ManifestAsync(xid, CancellationToken.None))!;
        var tmp = Path.Combine(Path.GetTempPath(), $"ifb-test-{Guid.NewGuid():N}");
        try
        {
            // 清单里的 SHA 不对 → 校验不通过
            await Assert.ThrowsAsync<IOException>(() => rx.DownloadAsync(m with { Sha = new string('0', 64) }, tmp, (_, _) => { }, CancellationToken.None));
            // 大小不符
            await Assert.ThrowsAsync<IOException>(() => rx.DownloadAsync(m with { Size = 99 }, tmp, (_, _) => { }, CancellationToken.None));
            // 块被改动 → 解密失败
            relay.Chunks[$"{xid}/0"][20] ^= 1;
            await Assert.ThrowsAsync<IOException>(() => rx.DownloadAsync(m, tmp, (_, _) => { }, CancellationToken.None));
            // 另一把钥匙读不了清单
            var other = (byte[])Store.Clone();
            other[5] ^= 1;
            Assert.Null(await new CloudXfer(relay.BaseUrl, Room, other, Token, "pc01").ManifestAsync(xid, CancellationToken.None));
        }
        finally
        {
            File.Delete(tmp);
        }
    }

    [Fact]
    public async Task OversizedFileIsRejectedBeforeUploading()
    {
        using var relay = new FakeRelay();
        // 用一个「看起来很大」的流，不实际分配 100 MiB
        var big = new ZeroStream(CloudXfer.MaxFile + 1);
        await Assert.ThrowsAsync<CloudXfer.RejectedException>(() =>
            Client(relay, "phone1").SendAsync("big.bin", "x/y", ["pc01"], "p", () => big.Fresh(), (_, _) => { }, CancellationToken.None));
        Assert.Empty(relay.Log);
    }

    private sealed class ZeroStream(long length) : Stream
    {
        private long _pos;
        public ZeroStream Fresh() => new(length);
        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => false;
        public override long Length => length;
        public override long Position { get => _pos; set => throw new NotSupportedException(); }
        public override void Flush() { }
        public override int Read(byte[] buffer, int offset, int count)
        {
            var n = (int)Math.Min(count, length - _pos);
            Array.Clear(buffer, offset, n);
            _pos += n;
            return n;
        }
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
    }
}
