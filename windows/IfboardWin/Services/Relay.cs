using System.Collections.Concurrent;
using System.IO;
using System.Net.WebSockets;
using System.Text;

namespace IfboardWin.Services;

/// <summary>
/// Cloudflare 中转（仓库 cloudflare/relay）：电脑常驻一条 WebSocket，按配对码派生的房间号与其他设备互通。
/// 只收发密文（ClipSyncCrypto.Seal(Enc, …)，与 WebDAV 中转同一个信封），中转看不到内容。
///   wss://&lt;中转地址&gt;/v1/&lt;room&gt;?dev=&lt;设备号&gt;
///   二进制帧 = 一条加密消息；连上后先补发各设备的最后一条，然后发文本 "replayed"；文本 "ping" → "pong" 保活。
/// 与局域网同时发送，各设备按 id 去重。
/// </summary>
public sealed partial class ClipboardSyncService
{
    private const int RelayMaxMsg = 1024 * 1024;
    private static readonly TimeSpan RelayPing = TimeSpan.FromSeconds(45);
    private static readonly TimeSpan RelayDead = TimeSpan.FromSeconds(120);

    private ClientWebSocket? _relayWs;
    private readonly SemaphoreSlim _relaySendLock = new(1, 1);
    /// <summary>本机剪贴板上最新一条的时间：中转补发的旧内容不能盖掉它</summary>
    private long _lastClipTs = LoadLastClipTs();

    private static string LastClipTsPath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Ifboard", "clip-last-ts.txt");

    private static long LoadLastClipTs()
    {
        try { return long.TryParse(File.ReadAllText(LastClipTsPath).Trim(), out var v) ? v : 0; }
        catch { return 0; }
    }

    public static bool RelayConnected => Current?._relayWs?.State == WebSocketState.Open;

    /// <summary>经中转发来过内容的设备（说明它装了支持中转的版本并填了地址）：中转送达时不必再为它写网盘</summary>
    private readonly ConcurrentDictionary<string, byte> _relayDevices = new(LoadRelayDevices().Select(d => new KeyValuePair<string, byte>(d, 0)));

    private static string RelayDevicesPath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Ifboard", "relay-devices.txt");

    private static IEnumerable<string> LoadRelayDevices()
    {
        try { return File.ReadAllLines(RelayDevicesPath).Where(l => l.Length > 0).ToArray(); }
        catch { return []; }
    }

    private static long _lastCardReadMs;

    private static string CardStampPath => Path.Combine(Paths.IfboardDataDir, "device-card.txt");

    /// <summary>
    /// 在 Cloudflare 文件存储里放一张本机的「设备名片」（和其他文件一样加密）：
    /// 只走云中转、从没在局域网连上过电脑的手机靠它知道电脑的设备号，才能跨网络把文件发过来。
    /// 内容没变时一周才重写一次。名片目录以下划线开头，词库同步会跳过它。
    /// </summary>
    private async Task PublishDeviceCardAsync()
    {
        try
        {
            using var store = CloudStore.TryCreate();
            if (store == null) return;
            var json = System.Text.Json.JsonSerializer.Serialize(new { id = _deviceId, name = DeviceName, plat = "windows", hub = true });
            var stamp = CloudStore.Sha256Hex(Encoding.UTF8.GetBytes(json));
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var lines = File.Exists(CardStampPath) ? File.ReadAllLines(CardStampPath) : [];
            var fresh = lines.Length >= 2 && lines[0] == stamp && long.TryParse(lines[1], out var t) && now - t < 7L * 24 * 3600 * 1000;
            if (!fresh)
            {
                await store.PutAsync($"_devices/{_deviceId}.json", Encoding.UTF8.GetBytes(json), "application/json", _cts.Token);
                Directory.CreateDirectory(Paths.IfboardDataDir);
                File.WriteAllLines(CardStampPath, [stamp, now.ToString()]);
                Log("device card published");
            }
            // 读回只走云中转的手机的名片：传输窗口里才能选到它们
            if (now - Interlocked.Read(ref _lastCardReadMs) < 30L * 60 * 1000) return;
            Interlocked.Exchange(ref _lastCardReadMs, now);
            foreach (var name in await store.ListNamesAsync("_devices", _cts.Token))
            {
                if (!name.EndsWith(".json", StringComparison.Ordinal)) continue;
                var id = name[..^5];
                if (id == _deviceId || DeviceRegistry.NameOf(id) != null) continue;
                var blob = await store.GetWithMetaAsync($"_devices/{name}", _cts.Token);
                if (blob == null) continue;
                using var doc = System.Text.Json.JsonDocument.Parse(blob.Bytes);
                var r = doc.RootElement;
                if (!r.TryGetProperty("id", out var idEl) || idEl.GetString() != id) continue;
                var plat = r.TryGetProperty("plat", out var p) ? p.GetString() ?? "android" : "android";
                if (plat == "windows") continue; // 电脑之间不互传
                var devName = r.TryGetProperty("name", out var n) ? n.GetString() ?? "手机" : "手机";
                DeviceRegistry.Upsert(id, devName, plat);
                Log($"device card: learned {plat} device");
            }
        }
        catch (Exception e)
        {
            Log("device card: " + e.Message);
        }
    }

    private void MarkRelayDevice(string? dev)
    {
        if (string.IsNullOrEmpty(dev) || dev == _deviceId || !_relayDevices.TryAdd(dev, 0)) return;
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(RelayDevicesPath)!);
            File.WriteAllLines(RelayDevicesPath, _relayDevices.Keys);
        }
        catch
        {
            // 只影响是否多写一份网盘
        }
    }

    /// <summary>这台设备能经中转收到（中转连着、它用过中转）：relayed = 这条刚经中转发出成功</summary>
    private bool CoveredByRelay(string dev, bool relayed) => relayed && _relayDevices.ContainsKey(dev);

    /// <summary>有「不在局域网」且收不到中转的手机：需要经 WebDAV 送过去</summary>
    private bool PhoneAwayWithoutRelay(bool relayed) => _awayMarkUtc.Any(kv =>
        !CoveredByRelay(kv.Key, relayed) &&
        kv.Value.UtcDateTime > (_lanContactUtc.TryGetValue(kv.Key, out var t) ? t : DateTime.MinValue));

    /// <summary>名册里 3 天内出现过、此刻不在局域网、也收不到中转的设备：需要经 OneDrive 送过去</summary>
    private bool OfflineWithoutRelay(bool relayed, string? exclude = null)
    {
        var cutoff = NowMs() - (long)TimeSpan.FromDays(3).TotalMilliseconds;
        return DeviceRegistry.All().Any(d => d.Id != _deviceId && d.Id != exclude && !IsOnline(d.Id) &&
                                             d.LastSeenMs >= cutoff && !CoveredByRelay(d.Id, relayed));
    }

    /// <summary>用户填的地址（https://… 或 wss://…，可省略协议）→ 规范化的 wss 基址；不合法返回 null</summary>
    public static string? NormalizeRelayUrl(string? raw)
    {
        var s = raw?.Trim().TrimEnd('/');
        if (string.IsNullOrEmpty(s)) return null;
        if (s.StartsWith("https://", StringComparison.OrdinalIgnoreCase)) s = "wss://" + s[8..];
        else if (s.StartsWith("http://", StringComparison.OrdinalIgnoreCase)) s = "ws://" + s[7..];
        else if (!s.StartsWith("wss://", StringComparison.OrdinalIgnoreCase) && !s.StartsWith("ws://", StringComparison.OrdinalIgnoreCase))
        {
            if (s.Contains("://", StringComparison.Ordinal)) return null;
            s = "wss://" + s;
        }
        if (!Uri.TryCreate(s, UriKind.Absolute, out var u)) return null;
        if (u.Scheme is not ("wss" or "ws")) return null;
        if (string.IsNullOrEmpty(u.Host) || !string.IsNullOrEmpty(u.UserInfo)) return null;
        if (Uri.CheckHostName(u.Host) == UriHostNameType.Unknown) return null;
        return s;
    }

    private void StartRelay()
    {
        var settings = AppSettingsService.Load();
        if (!SyncPolicy.IsCloudflareRelayActive(settings)) return;
        var b = NormalizeRelayUrl(settings.RelayUrl);
        if (b == null) return;
        _ = Task.Run(() => RelayLoopAsync(b));
    }

    private async Task RelayLoopAsync(string baseUrl)
    {
        var backoff = TimeSpan.FromSeconds(2);
        var uri = new Uri($"{baseUrl}/v1/{_keys.Room}?dev={Uri.EscapeDataString(_deviceId)}");
        while (!_cts.IsCancellationRequested)
        {
            using var ws = new ClientWebSocket();
            ws.Options.KeepAliveInterval = TimeSpan.Zero; // 用文本 ping 保活：由中转运行时应答，不唤醒房间
            using var life = CancellationTokenSource.CreateLinkedTokenSource(_cts.Token);
            try
            {
                using (var connectCts = CancellationTokenSource.CreateLinkedTokenSource(_cts.Token))
                {
                    connectCts.CancelAfter(TimeSpan.FromSeconds(15));
                    await ws.ConnectAsync(uri, connectCts.Token);
                }
                _relayWs = ws;
                backoff = TimeSpan.FromSeconds(2);
                Log("relay connected");
                KickCf(force: true);
                _ = Task.Run(PublishDeviceCardAsync);
                if (_sessions.IsEmpty) SetStatus($"已连接云中转（钥匙 {_keys.Fingerprint}）");
                var lastRecv = DateTime.UtcNow;
                _ = Task.Run(async () =>
                {
                    try
                    {
                        while (!life.IsCancellationRequested)
                        {
                            await Task.Delay(RelayPing, life.Token);
                            if (DateTime.UtcNow - lastRecv > RelayDead)
                            {
                                Log("relay: no pong, reconnect");
                                ws.Abort();
                                return;
                            }
                            await RelaySendRawAsync(ws, "ping"u8.ToArray(), WebSocketMessageType.Text, life.Token);
                        }
                    }
                    catch
                    {
                        // 连接结束
                    }
                });
                var replaying = true;
                var buf = new byte[64 * 1024];
                using var msg = new MemoryStream();
                while (ws.State == WebSocketState.Open && !life.IsCancellationRequested)
                {
                    var r = await ws.ReceiveAsync(buf, life.Token);
                    if (r.MessageType == WebSocketMessageType.Close) break;
                    lastRecv = DateTime.UtcNow;
                    msg.Write(buf, 0, r.Count);
                    if (msg.Length > RelayMaxMsg + 1024) throw new InvalidDataException("relay message too big");
                    if (!r.EndOfMessage) continue;
                    var data = msg.ToArray();
                    msg.SetLength(0);
                    if (r.MessageType == WebSocketMessageType.Text)
                    {
                        var text = Encoding.UTF8.GetString(data);
                        if (text == "replayed") replaying = false;
                        else if (text == "files")
                        {
                            RaiseCloudFilesChanged();
                            PinSync.Check(TimeSpan.FromMinutes(1)); // 旧版中转不分类别，固定条目变了也只说 "files"
                        }
                        else if (text == "pins") PinSync.Check(TimeSpan.Zero);
                        else if (text.StartsWith("xfer ", StringComparison.Ordinal)) KickCf(force: true);
                        continue;
                    }
                    try { OnRelayMessage(data, replaying); }
                    catch (Exception e) { Log("relay message failed " + Err(e)); }
                }
                Log($"relay closed {ws.CloseStatus}");
            }
            catch (OperationCanceledException) when (_cts.IsCancellationRequested)
            {
                break;
            }
            catch (Exception e)
            {
                Log("relay " + Err(e));
            }
            finally
            {
                life.Cancel();
                if (ReferenceEquals(_relayWs, ws)) _relayWs = null;
            }
            if (!_disposed && _sessions.IsEmpty) UpdateIdleStatus();
            try { await Task.Delay(backoff, _cts.Token); }
            catch { break; }
            backoff = TimeSpan.FromSeconds(Math.Min(backoff.TotalSeconds * 2, 60));
        }
    }

    private async Task<bool> RelaySendRawAsync(ClientWebSocket ws, byte[] data, WebSocketMessageType type, CancellationToken ct)
    {
        await _relaySendLock.WaitAsync(ct);
        try
        {
            if (ws.State != WebSocketState.Open) return false;
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeout.CancelAfter(TimeSpan.FromSeconds(10));
            await ws.SendAsync(data, type, true, timeout.Token);
            return true;
        }
        catch (Exception e) when (e is not OperationCanceledException || !ct.IsCancellationRequested)
        {
            Log("relay send failed " + Err(e));
            ws.Abort();
            return false;
        }
        finally
        {
            _relaySendLock.Release();
        }
    }

    /// <summary>经中转发出一条（保留原编号、时间、来源与设备名）；没连上或超过上限返回 false</summary>
    private async Task<bool> RelaySendAsync(ClipItem item)
    {
        var ws = _relayWs;
        if (ws == null || item.Data.Length > RelayMaxMsg - 4096) return false;
        var ok = await RelaySendOneAsync(ws, item);
        // 中转替每台设备只留最后一条：截图发完把文字补回去，晚上线的设备才拿得到
        if (ok && item.Hist && _latest is { } text && text.Data.Length <= 64 * 1024 && NowMs() - text.Ts < (long)CatchUpWindow.TotalMilliseconds)
            await RelaySendOneAsync(ws, text);
        return ok;
    }

    private async Task<bool> RelaySendOneAsync(ClientWebSocket ws, ClipItem item)
    {
        var m = ClipMessage.Of(item.Op,
            ItemHead(item),
            item.Data);
        var ok = await RelaySendRawAsync(ws, ClipSyncCrypto.Seal(_keys.Enc, m.Encode()), WebSocketMessageType.Binary, _cts.Token);
        if (ok) Log($"sent via relay {item.Mime} {item.Data.Length}B");
        return ok;
    }

    private void OnRelayMessage(byte[] sealedData, bool replay)
    {
        var plain = ClipSyncCrypto.Open(_keys.Enc, sealedData);
        var m = plain == null ? null : ClipMessage.Decode(plain);
        if (m == null || m.Op is not ("clip" or "hist") || m.Str("from") == _deviceId) return;
        MarkRelayDevice(m.Str("from"));
        var ts = m.Long("ts");
        if (NowMs() - ts > (long)CatchUpWindow.TotalMilliseconds) return;
        // 刚连上时补发的是各设备的「最后一条」：比本机剪贴板旧就不要盖掉
        if (replay && m.Op == "clip" && ts <= Interlocked.Read(ref _lastClipTs))
        {
            if (m.Str("id") is { } id) _seenIds.TryAdd(id, NowMs());
            return;
        }
        ApplyRemoteClip(m, (m.Str("name") ?? "手机") + "（云中转）", viaRelay: true);
    }

    private void NoteClipTs(long ts)
    {
        long cur;
        do
        {
            cur = Interlocked.Read(ref _lastClipTs);
            if (ts <= cur) return;
        } while (Interlocked.CompareExchange(ref _lastClipTs, ts, cur) != cur);
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(LastClipTsPath)!);
            File.WriteAllText(LastClipTsPath, ts.ToString());
        }
        catch
        {
            // 只影响补发判断
        }
    }
}
