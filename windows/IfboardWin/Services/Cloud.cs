using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.IO;
using System.Security.Cryptography;

namespace IfboardWin.Services;

/// <summary>
/// 跨网络通道（OneDrive「应用/Ifboard」文件夹，只追加的事件日志，参考 CloudDrop）：
///   ev/{时间戳14位}_{来源设备}_{编号}.ifb   一条加密事件（同局域网消息格式）：
///       clip{id,mime,ts,from,name,file?}+正文     复制的文字 / 图片 / 小文件
///       file{id,name,size,sha,mime,from,fromName,to,blob}   发给某台设备的文件（正文在 blob 里）
///   blob/{编号}.bin   文件密文：重复 [4 字节大端长度][AES-GCM 密封的 ≤4 MiB 明文块]
/// 每台设备只写自己的事件，文件名含时间戳与编号，多端同时写不会冲突。
/// 收件方下载完文件后删掉 blob 与事件；每台设备定期清理自己 48 小时前的事件。
/// 电脑：有设备不在局域网时每 5 秒检查一次（一次很轻的列目录请求），都在线时 60 秒一次。
/// </summary>
public sealed partial class ClipboardSyncService
{
    private const int CloudChunk = 4 * 1024 * 1024;
    private static readonly TimeSpan CloudClipWindow = TimeSpan.FromMinutes(30);

    private Timer? _cloudTimer;
    private readonly HashSet<string> _cloudSeen = new(StringComparer.Ordinal);
    private bool _cloudPrimed;
    private DateTime _lastCloudCleanupUtc = DateTime.MinValue;
    private readonly SemaphoreSlim _cloudLock = new(1, 1);
    private readonly ConcurrentDictionary<string, byte> _cloudBusy = new();

    public static bool CloudReady => OneDriveService.Current != null;

    /// <summary>名册里有设备此刻没连着局域网（只算 3 天内出现过的：长期不用的旧手机不该让电脑一直上传、频繁检查）</summary>
    private bool AnyDeviceOffline => OfflineSeenWithin(TimeSpan.FromDays(3));

    private bool OfflineSeenWithin(TimeSpan window)
    {
        var cutoff = NowMs() - (long)window.TotalMilliseconds;
        return DeviceRegistry.All().Any(d => d.Id != _deviceId && !IsOnline(d.Id) && d.LastSeenMs >= cutoff);
    }

    private void StartCloud()
    {
        _cloudTimer = new Timer(_ => _ = CloudPollAsync(), null, TimeSpan.FromSeconds(3), Timeout.InfiniteTimeSpan);
        OneDriveService.StateChanged += KickCloud;
    }

    private void StopCloud()
    {
        OneDriveService.StateChanged -= KickCloud;
        _cloudTimer?.Dispose();
    }

    /// <summary>马上检查一次云端（登录完成、手动同步、有文件要发时）</summary>
    public void KickCloud()
    {
        try { _cloudTimer?.Change(TimeSpan.FromMilliseconds(200), Timeout.InfiniteTimeSpan); } catch { }
    }

    private static string EventName(long ts, string from, string id) => $"{ts:D14}_{from}_{id}.ifb";

    private static bool ParseEventName(string name, out long ts, out string from)
    {
        ts = 0;
        from = "";
        if (!name.EndsWith(".ifb", StringComparison.Ordinal)) return false;
        var parts = name[..^4].Split('_');
        if (parts.Length != 3 || !long.TryParse(parts[0], out ts)) return false;
        from = parts[1];
        return true;
    }

    // ---------------------------------------------------------------- 剪贴板

    private async Task<bool> CloudPutClipAsync(ClipItem item)
    {
        var od = OneDriveService.Current;
        if (od == null) return false;
        try
        {
            var m = ClipMessage.Of(item.Op,
                [.. ItemHead(item), new("gone", GoneHeader())],
                item.Data);
            await od.UploadAsync("ev/" + EventName(NowMs(), _deviceId, item.Id), ClipSyncCrypto.Seal(_keys.Enc, m.Encode()), _cts.Token);
            Log($"cloud put {item.Mime} {item.Data.Length}B");
            _cloudPutId = item.Id;
            _cloudPuts[item.Id] = HashOf(item);
            SetStatus("已经 OneDrive 同步给不在局域网的设备");
            return true;
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            Log("cloud put failed " + Err(e));
            SetStatus("OneDrive 同步失败：" + e.Message);
            return false;
        }
    }

    // ---------------------------------------------------------------- 轮询

    private async Task CloudPollAsync()
    {
        var od = OneDriveService.Current;
        var next = TimeSpan.FromSeconds(60);
        if (od == null || _disposed)
        {
            ScheduleCloud(next);
            return;
        }
        if (!await _cloudLock.WaitAsync(0)) return;
        try
        {
            var ct = _cts.Token;
            await CloudSendOfflineOutboxAsync(od);
            var events = await od.ListAsync("ev", ct);
            var now = NowMs();
            foreach (var ev in events.OrderBy(e => e.Name, StringComparer.Ordinal))
            {
                if (!_cloudSeen.Add(ev.Name)) continue;
                if (!ParseEventName(ev.Name, out var ts, out var from) || from == _deviceId) continue;
                // 同一条内容已经通过局域网收到：不必再下载（事件名末尾是内容编号）
                var evId = ev.Name[..^4][(ev.Name[..^4].LastIndexOf('_') + 1)..];
                if (_seenIds.ContainsKey(evId)) continue;
                // 刚启动时看到的旧剪贴板事件不再写进剪贴板（文件事件照常处理：收件方没取走就一直在）
                var isClipFresh = now - ts <= (_cloudPrimed ? (long)CloudClipWindow.TotalMilliseconds : 120_000);
                ClipMessage? m;
                try
                {
                    var plain = ClipSyncCrypto.Open(_keys.Enc, await od.DownloadAsync(ev.Id, ct));
                    m = plain == null ? null : ClipMessage.Decode(plain);
                }
                catch (Exception e) when (e is not OperationCanceledException)
                {
                    _cloudSeen.Remove(ev.Name); // 下次再试
                    Log("cloud get failed " + Err(e));
                    continue;
                }
                if (m == null) continue; // 不是同一把钥匙加密的
                NoteGone(m);
                switch (m.Op)
                {
                    case "clip" or "hist" when isClipFresh && Features.ClipSyncActive():
                        ApplyRemoteClip(m, (DeviceRegistry.NameOf(from) ?? m.Str("name") ?? "手机") + "（OneDrive）", viaDav: true);
                        await Task.Delay(80, ct);
                        break;
                    case "file" when m.Str("to") == _deviceId && Features.TransferEnabled():
                        await CloudReceiveFileAsync(od, ev, m, ct);
                        break;
                }
            }
            _cloudPrimed = true;
            // 只记住云端还存在的事件名，集合不会越积越大
            _cloudSeen.IntersectWith(events.Select(e => e.Name));
            if (DateTime.UtcNow - _lastCloudCleanupUtc > TimeSpan.FromHours(1))
            {
                _lastCloudCleanupUtc = DateTime.UtcNow;
                await CloudCleanupAsync(od, events, ct);
            }
            // 半小时内还在线的设备离开了局域网（多半正在外面用）：5 秒检查一次；3 天内出现过的：20 秒；否则 60 秒
            next = OfflineSeenWithin(TimeSpan.FromMinutes(30)) || PendingCloudTargets() ? TimeSpan.FromSeconds(5)
                : AnyDeviceOffline ? TimeSpan.FromSeconds(20)
                : TimeSpan.FromSeconds(60);
        }
        catch (UnauthorizedAccessException e)
        {
            SetStatus(e.Message);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            Log("cloud poll failed " + Err(e));
            next = TimeSpan.FromSeconds(30);
        }
        finally
        {
            _cloudLock.Release();
            ScheduleCloud(next);
        }
    }

    private void ScheduleCloud(TimeSpan delay)
    {
        if (_disposed) return;
        try { _cloudTimer?.Change(delay, Timeout.InfiniteTimeSpan); } catch { }
    }

    /// <summary>删掉自己 48 小时前写的事件（收件方没取走的文件事件也一并过期）</summary>
    private async Task CloudCleanupAsync(OneDriveService od, List<OneDriveService.Item> events, CancellationToken ct)
    {
        var cutoff = NowMs() - (long)TimeSpan.FromHours(48).TotalMilliseconds;
        foreach (var ev in events)
        {
            if (!ParseEventName(ev.Name, out var ts, out var from) || from != _deviceId || ts >= cutoff) continue;
            try { await od.DeleteAsync(ev.Id, ct); } catch { }
        }
        // 没有事件引用、超过 48 小时的 blob 也删掉（发件方的事件已过期，收件方永远取不到了）
        try
        {
            var live = events.Select(e => e.Name).ToHashSet();
            foreach (var b in await od.ListAsync("blob", ct))
            {
                var id = Path.GetFileNameWithoutExtension(b.Name);
                if (!live.Any(n => n.EndsWith("_" + id + ".ifb", StringComparison.Ordinal)))
                    try { await od.DeleteAsync(b.Id, ct); } catch { }
            }
        }
        catch
        {
            // 清理失败下次再说
        }
    }

    // ---------------------------------------------------------------- 文件（发给不在局域网的设备）

    private bool PendingCloudTargets()
    {
        lock (PendingSends) return PendingSends.Any(p => p.Target != null);
    }

    /// <summary>队列里目标设备不在局域网超过 8 秒的文件：改经 OneDrive 发出</summary>
    private async Task CloudSendOfflineOutboxAsync(OneDriveService od)
    {
        if (!Features.TransferEnabled()) return;
        // 填了中转地址时走云中转（CloudXferSync.cs）；中转放不下的文件由那边回落到 OneDrive
        if (CfReady) return;
        List<OutItem> items;
        var now = NowMs();
        lock (PendingSends)
            items = PendingSends.Where(p => p.Target != null && !IsOnline(p.Target) && now - p.QueuedMs > 8000 && !_cloudBusy.ContainsKey(p.Key)).ToList();
        foreach (var item in items)
        {
            lock (PendingSends)
            {
                if (!PendingSends.Remove(item)) continue;
            }
            _cloudBusy[item.Key] = 0;
            SaveOutboxWith(item);
            var name = SafeFileName(Path.GetFileName(item.Path));
            var targetName = DeviceRegistry.NameOf(item.Target!) ?? "对方";
            try
            {
                await CloudSendFileAsync(od, item.Path, name, item.Target!, item.FromName ?? DeviceName, item.Key, targetName);
                if (item.DeleteAfter) try { Directory.Delete(Path.GetDirectoryName(item.Path)!, true); } catch { }
                RaiseXfer(new XferProgress(item.Key, name, targetName, true, SafeLength(item.Path), SafeLength(item.Path), XferState.Done,
                    $"已经 OneDrive 送出，{targetName}联网后自动下载"));
                RaiseNotify("已经 OneDrive 发送", $"{name} → {targetName}（等待设备上线）");
            }
            catch (Exception e) when (e is not OperationCanceledException)
            {
                Log("cloud send file failed " + Err(e));
                lock (PendingSends) PendingSends.Insert(0, item);
                RaiseXfer(new XferProgress(item.Key, name, targetName, true, 0, SafeLength(item.Path), XferState.Queued, "OneDrive 发送失败，稍后重试：" + e.Message));
            }
            finally
            {
                _cloudBusy.TryRemove(item.Key, out _);
                SaveOutbox();
            }
        }
    }

    /// <summary>发送中的项也写进盘上的队列（上传到一半退出，下次启动重新上传）</summary>
    private static void SaveOutboxWith(OutItem extra)
    {
        try
        {
            List<OutItem> all;
            lock (PendingSends) all = PendingSends.Append(extra).ToList();
            Directory.CreateDirectory(Path.GetDirectoryName(OutboxPath)!);
            File.WriteAllText(OutboxPath, System.Text.Json.JsonSerializer.Serialize(all));
        }
        catch { }
    }

    private async Task CloudSendFileAsync(OneDriveService od, string path, string name, string to, string fromName, string key, string targetName)
    {
        var ct = _cts.Token;
        var size = new FileInfo(path).Length;
        RaiseXfer(new XferProgress(key, name, targetName, true, 0, size, XferState.Running, "正在加密…"));
        string sha;
        await using (var hs = File.OpenRead(path)) sha = Convert.ToHexString(await SHA256.HashDataAsync(hs, ct)).ToLowerInvariant();
        var id = NewId();
        var tmp = Path.Combine(Path.GetTempPath(), $"ifb-{id}.bin");
        try
        {
            // 分块加密到临时文件，再分片上传
            await using (var src = File.OpenRead(path))
            await using (var dst = new FileStream(tmp, FileMode.Create, FileAccess.Write, FileShare.None, 1 << 20, true))
            {
                var buf = new byte[CloudChunk];
                var len = new byte[4];
                int n;
                while ((n = await ReadFullAsync(src, buf, ct)) > 0)
                {
                    var sealedChunk = ClipSyncCrypto.Seal(_keys.Enc, buf[..n]);
                    BinaryPrimitives.WriteInt32BigEndian(len, sealedChunk.Length);
                    await dst.WriteAsync(len, ct);
                    await dst.WriteAsync(sealedChunk, ct);
                }
            }
            await od.UploadFileAsync($"blob/{id}.bin", tmp, (done, total) =>
                RaiseXfer(new XferProgress(key, name, targetName, true, done * size / Math.Max(1, total), size, XferState.Running, "经 OneDrive 上传")), ct);
            var m = ClipMessage.Of("file",
            [
                new("id", id), new("name", name), new("size", size), new("sha", sha), new("mime", MimeOfFile(name)),
                new("from", _deviceId), new("fromName", fromName), new("to", to), new("blob", $"{id}.bin"), new("ts", NowMs())
            ]);
            await od.UploadAsync("ev/" + EventName(NowMs(), _deviceId, id), ClipSyncCrypto.Seal(_keys.Enc, m.Encode()), ct);
            Log($"cloud sent file {size}B");
        }
        finally
        {
            try { File.Delete(tmp); } catch { }
        }
    }

    private static async Task<int> ReadFullAsync(Stream s, byte[] buf, CancellationToken ct)
    {
        var off = 0;
        while (off < buf.Length)
        {
            var r = await s.ReadAsync(buf.AsMemory(off), ct);
            if (r <= 0) break;
            off += r;
        }
        return off;
    }

    private async Task CloudReceiveFileAsync(OneDriveService od, OneDriveService.Item ev, ClipMessage m, CancellationToken ct)
    {
        var id = m.Str("id") ?? "";
        var name = SafeFileName(m.Str("name") ?? "file");
        var size = m.Long("size");
        var sha = (m.Str("sha") ?? "").ToLowerInvariant();
        var fromName = m.Str("fromName") ?? "手机";
        var blob = SafeFileName(m.Str("blob") ?? "");
        var key = "cloud-" + id;
        var tmp = Path.Combine(Path.GetTempPath(), $"ifb-in-{id}.bin");
        var part = tmp + ".part";
        try
        {
            RaiseXfer(new XferProgress(key, name, fromName, false, 0, size, XferState.Running, "经 OneDrive 下载"));
            var blobItem = (await od.ListAsync("blob", ct)).FirstOrDefault(b => b.Name == blob)
                           ?? throw new FileNotFoundException("云端文件已过期");
            await od.DownloadToFileAsync(blobItem.Id, tmp, (got, total) =>
                RaiseXfer(new XferProgress(key, name, fromName, false, total > 0 ? got * size / total : 0, size, XferState.Running, "经 OneDrive 下载")), ct);
            using (var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256))
            {
                await using (var src = File.OpenRead(tmp))
                await using (var dst = new FileStream(part, FileMode.Create, FileAccess.Write, FileShare.None, 1 << 20, true))
                {
                    var len = new byte[4];
                    while (await ReadFullAsync(src, len, ct) == 4)
                    {
                        var n = BinaryPrimitives.ReadInt32BigEndian(len);
                        if (n <= 28 || n > CloudChunk + 64) throw new InvalidDataException("云端文件格式错误");
                        var sealedChunk = new byte[n];
                        if (await ReadFullAsync(src, sealedChunk, ct) != n) throw new InvalidDataException("云端文件不完整");
                        var plain = ClipSyncCrypto.Open(_keys.Enc, sealedChunk) ?? throw new InvalidDataException("解密失败（钥匙不同？）");
                        hash.AppendData(plain);
                        await dst.WriteAsync(plain, ct);
                    }
                }
                if (Convert.ToHexString(hash.GetHashAndReset()).ToLowerInvariant() != sha)
                    throw new InvalidDataException("校验不通过");
            }
            var final = UniqueTarget(ReceivedDir(), name);
            File.Move(part, final);
            Log($"cloud received file {size}B");
            RaiseXfer(new XferProgress(key, Path.GetFileName(final), fromName, false, size, size, XferState.Done, "经 OneDrive 收到，已存到 下载\\Ifboard", final));
            RaiseNotify($"收到 {fromName} 的文件（OneDrive）", $"{Path.GetFileName(final)}（下载\\Ifboard，点击打开）", final);
            try { await od.DeleteAsync(blobItem.Id, ct); } catch { }
            try { await od.DeleteAsync(ev.Id, ct); } catch { }
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            Log("cloud receive failed " + Err(e));
            RaiseXfer(new XferProgress(key, name, fromName, false, 0, size, XferState.Failed, "OneDrive 下载失败：" + e.Message));
            if (e is not FileNotFoundException and not InvalidDataException) _cloudSeen.Remove(ev.Name); // 网络问题：下次再试
        }
        finally
        {
            try { File.Delete(tmp); } catch { }
            try { File.Delete(part); } catch { }
        }
    }
}
