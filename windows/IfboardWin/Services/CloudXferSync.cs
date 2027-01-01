using System.Collections.Concurrent;
using System.IO;

namespace IfboardWin.Services;

/// <summary>
/// 跨网络传文件走 Cloudflare 中转（CloudXfer）：
///   发送：目标设备不在局域网超过 8 秒的排队文件，填了中转地址时经云中转发出（优先于 OneDrive）；
///         中转放不下（413 / 超过 100 MiB）时回落到 OneDrive，都没有就报错。
///   接收：中转连上时、收到文本帧 "xfer &lt;xid&gt;" 时立即查待收；另外每 60 秒补查一次（离线期间别人发来的）。
/// 局域网直连照旧最优先；进度、传输页、通知沿用现有界面，通道文字写「经云中转」。
/// </summary>
public sealed partial class ClipboardSyncService
{
    private static readonly TimeSpan CfPollGap = TimeSpan.FromSeconds(60);
    private static readonly TimeSpan CfRetryGap = TimeSpan.FromSeconds(30);

    private Timer? _cfTimer;
    private readonly SemaphoreSlim _cfRecvLock = new(1, 1);
    private readonly SemaphoreSlim _cfSendLock = new(1, 1);
    /// <summary>收到推送 / 刚连上中转：下一轮立即查待收</summary>
    private int _cfForce;
    private DateTime _lastCfPollUtc = DateTime.MinValue;
    /// <summary>发送失败后到这个时间之前不再重试（网络问题别每 5 秒打一次）</summary>
    private DateTime _cfSendBackoffUtc = DateTime.MinValue;
    /// <summary>已落盘但确认（DELETE）可能没成功的传输：只补确认，不重复下载</summary>
    private readonly ConcurrentDictionary<string, byte> _cfSaved = new();
    /// <summary>清单读不出来（别的钥匙 / 格式不对）的传输：本次运行不再理会</summary>
    private readonly ConcurrentDictionary<string, byte> _cfBad = new();
    private readonly ConcurrentDictionary<string, int> _cfFails = new();

    /// <summary>填了中转地址并且已配对：经云中转收发文件</summary>
    private bool CfReady => CloudXfer.TryCreate(_keys, _deviceId) != null;

    /// <summary>传输界面用：当前是否能经云中转收发文件</summary>
    public static bool RelayXferReady => Current?.CfReady == true;

    private void StartCfXfer()
    {
        _cfTimer = new Timer(_ => CfTick(), null, TimeSpan.FromSeconds(5), Timeout.InfiniteTimeSpan);
    }

    private void StopCfXfer() => _cfTimer?.Dispose();

    /// <summary>马上查一次：force = 收到 "xfer" 推送 / 刚连上中转，忽略 60 秒间隔</summary>
    public void KickCf(bool force = false)
    {
        if (force) Interlocked.Exchange(ref _cfForce, 1);
        if (_disposed) return;
        try { _cfTimer?.Change(TimeSpan.FromMilliseconds(200), Timeout.InfiniteTimeSpan); } catch { }
    }

    private bool HasCfTargets()
    {
        lock (PendingSends) return PendingSends.Any(p => p.Target != null);
    }

    private void CfTick()
    {
        if (_disposed) return;
        try
        {
            var force = Interlocked.Exchange(ref _cfForce, 0) == 1;
            if (force || DateTime.UtcNow - _lastCfPollUtc >= CfPollGap) _ = Task.Run(() => CfPollAsync(force));
            if (HasCfTargets() && DateTime.UtcNow >= _cfSendBackoffUtc) _ = Task.Run(CfSendOfflineOutboxAsync);
        }
        catch (Exception e)
        {
            Log("cf tick failed " + Err(e));
        }
        finally
        {
            if (!_disposed)
            {
                // 有排队的文件要发：5 秒看一次；否则 60 秒（推送会随时叫醒）
                var next = Volatile.Read(ref _cfForce) == 1 ? TimeSpan.FromSeconds(1)
                    : HasCfTargets() ? TimeSpan.FromSeconds(5)
                    : CfPollGap;
                try { _cfTimer?.Change(next, Timeout.InfiniteTimeSpan); } catch { }
            }
        }
    }

    // ---------------------------------------------------------------- 发送（电脑 → 手机）

    /// <summary>队列里目标设备不在局域网超过 8 秒的文件：经云中转发出；中转放不下回落到 OneDrive</summary>
    private async Task CfSendOfflineOutboxAsync()
    {
        if (!Features.TransferEnabled()) return;
        var x = CloudXfer.TryCreate(_keys, _deviceId);
        if (x == null || !await _cfSendLock.WaitAsync(0)) return;
        try
        {
            List<OutItem> items;
            var now = NowMs();
            lock (PendingSends)
                items = PendingSends.Where(p => p.Target != null && !IsOnline(p.Target) && now - p.QueuedMs > 8000 && !_cloudBusy.ContainsKey(p.Key)).ToList();
            foreach (var item in items)
            {
                if (_disposed) return;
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
                    await CfSendOneAsync(x, item, name, targetName);
                }
                catch (Exception e) when (e is not OperationCanceledException)
                {
                    Log("cf send failed " + Err(e));
                    _cfSendBackoffUtc = DateTime.UtcNow + CfRetryGap;
                    lock (PendingSends) PendingSends.Insert(0, item);
                    RaiseXfer(new XferProgress(item.Key, name, targetName, true, 0, SafeLength(item.Path), XferState.Queued, "云中转发送失败，稍后重试：" + e.Message));
                }
                finally
                {
                    _cloudBusy.TryRemove(item.Key, out _);
                    SaveOutbox();
                }
            }
        }
        finally
        {
            _cfSendLock.Release();
        }
    }

    /// <summary>发一项；成功或「彻底失败」（文件没了、中转放不下又没有 OneDrive）返回，其余错误抛出由调用方放回队列</summary>
    private async Task CfSendOneAsync(CloudXfer x, OutItem item, string name, string targetName)
    {
        var ct = _cts.Token;
        if (!File.Exists(item.Path))
        {
            Log("cf send: file gone");
            RaiseXfer(new XferProgress(item.Key, name, targetName, true, 0, 0, XferState.Failed, "文件已不存在"));
            return;
        }
        var size = SafeLength(item.Path);
        RaiseXfer(new XferProgress(item.Key, name, targetName, true, 0, size, XferState.Running, "正在加密…"));
        try
        {
            var lastUi = DateTime.MinValue;
            await x.SendAsync(name, MimeOfFile(name), [item.Target!], item.FromName ?? DeviceName,
                () => new FileStream(item.Path, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 20, true),
                (done, total) =>
                {
                    if (DateTime.UtcNow - lastUi < TimeSpan.FromMilliseconds(400) && done < total) return;
                    lastUi = DateTime.UtcNow;
                    SetStatus($"正在经云中转发送：{name} {done * 100 / Math.Max(1, total)}%");
                    RaiseXfer(new XferProgress(item.Key, name, targetName, true, done, total, XferState.Running, "经云中转上传"));
                }, ct);
        }
        catch (CloudXfer.RejectedException e)
        {
            // 中转放不下（单个文件 > 100 MiB 或房间待收已满）：回落 OneDrive
            Log("cf rejected: " + e.Message);
            if (OneDriveService.Current is { } od)
            {
                RaiseXfer(new XferProgress(item.Key, name, targetName, true, 0, size, XferState.Running, "云中转放不下，改经 OneDrive…"));
                await CloudSendFileAsync(od, item.Path, name, item.Target!, item.FromName ?? DeviceName, item.Key, targetName);
                if (item.DeleteAfter) try { Directory.Delete(Path.GetDirectoryName(item.Path)!, true); } catch { }
                RaiseXfer(new XferProgress(item.Key, name, targetName, true, size, size, XferState.Done, $"已经 OneDrive 送出，{targetName}联网后自动下载"));
                RaiseNotify("已经 OneDrive 发送", $"{name} → {targetName}（超出云中转限制，等待设备上线）");
                return;
            }
            RaiseXfer(new XferProgress(item.Key, name, targetName, true, 0, size, XferState.Failed, $"云中转：{e.Message}。登录 OneDrive 后可发更大的文件"));
            RaiseNotify("文件未发送", $"{name}：{e.Message}");
            if (item.DeleteAfter) try { Directory.Delete(Path.GetDirectoryName(item.Path)!, true); } catch { }
            return;
        }
        if (item.DeleteAfter) try { Directory.Delete(Path.GetDirectoryName(item.Path)!, true); } catch { }
        Log($"cf sent file {size}B");
        UpdateIdleStatus();
        RaiseXfer(new XferProgress(item.Key, name, targetName, true, size, size, XferState.Done, $"已经云中转送出，{targetName}联网后自动接收"));
        RaiseNotify("已经云中转发送", $"{name} → {targetName}（等待设备上线）");
    }

    // ---------------------------------------------------------------- 接收（手机 → 电脑）

    /// <summary>查一次发给本机的云中转传输并逐个接收</summary>
    private async Task CfPollAsync(bool force)
    {
        if (!Features.TransferEnabled()) return;
        var x = CloudXfer.TryCreate(_keys, _deviceId);
        if (x == null || _disposed || !await _cfRecvLock.WaitAsync(0)) return;
        try
        {
            _lastCfPollUtc = DateTime.UtcNow;
            var ct = _cts.Token;
            IReadOnlyList<CloudXfer.Pending> list;
            try { list = await x.PendingAsync(ct); }
            catch (Exception e) when (e is not OperationCanceledException)
            {
                Log("cf xfer list failed " + Err(e));
                return;
            }
            foreach (var p in list)
            {
                if (_disposed) return;
                if (_cfBad.ContainsKey(p.Xid)) continue;
                if (_cfSaved.ContainsKey(p.Xid))
                {
                    await x.AckAsync(p.Xid); // 已经落盘，只是上次确认没成功
                    continue;
                }
                // 连续失败的传输（校验不过、钥匙不同…）不必每分钟重下；推送 / 重连时再试一次
                if (!force && _cfFails.GetValueOrDefault(p.Xid) >= 3) continue;
                await CfReceiveAsync(x, p, ct);
            }
        }
        catch (OperationCanceledException) when (_cts.IsCancellationRequested)
        {
            // 退出
        }
        catch (Exception e)
        {
            Log("cf poll failed " + Err(e));
        }
        finally
        {
            _cfRecvLock.Release();
        }
    }

    private async Task CfReceiveAsync(CloudXfer x, CloudXfer.Pending p, CancellationToken ct)
    {
        CloudXfer.Manifest? m;
        try { m = await x.ManifestAsync(p.Xid, ct); }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            Log("cf manifest failed " + Err(e));
            return;
        }
        if (m == null)
        {
            Log("cf manifest unreadable");
            _cfBad[p.Xid] = 0;
            return;
        }
        var name = SafeFileName(m.Name);
        var from = m.FromName;
        var key = "cf-" + m.Xid;
        string? part = null;
        try
        {
            RaiseXfer(new XferProgress(key, name, from, false, 0, m.Size, XferState.Running, "经云中转下载"));
            var dir = PartDir();
            part = Path.Combine(dir, $"cf-{m.Xid}.part");
            var free = new DriveInfo(Path.GetPathRoot(dir)!).AvailableFreeSpace;
            if (free < m.Size + 64L * 1024 * 1024) throw new IOException("电脑磁盘空间不足");
            var lastUi = DateTime.MinValue;
            await x.DownloadAsync(m, part, (got, total) =>
            {
                if (DateTime.UtcNow - lastUi < TimeSpan.FromMilliseconds(400) && got < total) return;
                lastUi = DateTime.UtcNow;
                SetStatus($"正在经云中转接收 {name} {got * 100 / Math.Max(1, total)}%");
                RaiseXfer(new XferProgress(key, name, from, false, got, total, XferState.Running, "经云中转下载"));
            }, ct);
            var final = UniqueTarget(ReceivedDir(), name);
            File.Move(part, final);
            part = null;
            _cfSaved[m.Xid] = 0;
            _cfFails.TryRemove(m.Xid, out _);
            await x.AckAsync(m.Xid);
            Log($"cf received file {m.Size}B");
            UpdateIdleStatus();
            RaiseXfer(new XferProgress(key, Path.GetFileName(final), from, false, m.Size, m.Size, XferState.Done, "经云中转收到，已存到 下载\\Ifboard", final));
            RaiseNotify($"收到 {from} 的文件（云中转）", $"{Path.GetFileName(final)}（下载\\Ifboard，点击打开）", final);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            Log("cf receive failed " + Err(e));
            var n = _cfFails.AddOrUpdate(m.Xid, 1, (_, v) => v + 1);
            RaiseXfer(new XferProgress(key, name, from, false, 0, m.Size, XferState.Failed, "云中转下载失败：" + e.Message));
            if (n == 1) RaiseNotify("文件接收失败", $"{name}：{e.Message}");
        }
        finally
        {
            if (part != null) try { File.Delete(part); } catch { }
        }
    }
}
