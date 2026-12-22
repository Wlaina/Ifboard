using System.Collections.Concurrent;
using System.IO;
using System.Security.Cryptography;

namespace IfboardWin.Services;

/// <summary>
/// 主动发送文件（类似 LocalSend）：走剪贴板同步同一条加密连接，分块传输、断点续传、整文件 SHA-256 校验。
/// 协议（每条消息都带会话随机数 s / c）：
///   发送方 fbeg{id,name,size,sha,mime} → 接收方 fok{id,off}（off = 已有字节数，可续传；off &lt; 0 表示拒收并附 why）
///   发送方 fdat{id,off}+正文（≤ 512 KB）→ 接收方 fack{id,off}（收到后的总字节数）；发送方最多领先 6 块
///   发送方 fend{id} → 接收方校验后 fdone{id,ok,file}
/// 手机在另一层路由器后时电脑连不到手机，所以电脑要发的文件先排队，手机一连上（弹出键盘 / 打开传输页）就发。
/// 多设备（协议 v2）：fbeg 可带 to=目标设备号。目标不是电脑时，电脑先完整收下、校验，再排队转发给目标手机
/// （转发时 fbeg 带 fromName=原发送设备名），手机之间不必在同一网段、也不必同时在线。
/// </summary>
public sealed partial class ClipboardSyncService
{
    private const int ChunkSize = 512 * 1024;
    private const int WindowChunks = 6;
    private static readonly TimeSpan XferStepTimeout = TimeSpan.FromSeconds(30);

    /// <summary>托盘通知：标题、内容、点击后要在资源管理器里选中的文件（可空）</summary>
    public static event Action<string, string, string?>? Notify;

    private static void RaiseNotify(string title, string text, string? path = null)
    {
        try { Notify?.Invoke(title, text, path); } catch { }
    }

    /// <summary>发送方等待接收方回应的状态</summary>
    private sealed class XferWait
    {
        public TaskCompletionSource<(long Off, string? Why)> Ready { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public TaskCompletionSource<(bool Ok, string? File)> Done { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public SemaphoreSlim Progress { get; } = new(0);
        public long Acked;
    }

    /// <summary>接收中的文件</summary>
    private sealed class Incoming
    {
        public required string Id { get; init; }
        public required string Name { get; init; }
        public required long Size { get; init; }
        public required string Sha { get; init; }
        public required string PartPath { get; init; }
        public required FileStream Stream { get; init; }
        public required IncrementalHash Hash { get; init; }
        public long Got;
        public DateTime LastUi = DateTime.MinValue;
        /// <summary>转发目标设备号（空 = 收给电脑自己）</summary>
        public string? To { get; init; }
        public required string FromName { get; init; }
    }

    /// <summary>传输界面显示的一项（发送或接收）</summary>
    public sealed record XferProgress(
        string Key, string Name, string Peer, bool Outgoing, long Done, long Total, XferState State, string? Message = null, string? Path = null);

    public enum XferState { Queued, Running, Done, Relayed, Failed }

    /// <summary>传输进度变化（后台线程触发，界面自行切回 UI 线程）</summary>
    public static event Action<XferProgress>? TransferUpdated;

    private static void RaiseXfer(XferProgress p)
    {
        try { TransferUpdated?.Invoke(p); } catch { }
    }

    /// <summary>排队待发的一项：Target 为空表示「任意一台手机」（旧版「发送到」右键菜单）</summary>
    private sealed record OutItem(string Path, string? Target, string? FromName, bool DeleteAfter, string Key, long QueuedMs = 0);

    // ---------------------------------------------------------------- 发送队列（电脑 → 手机）

    private static readonly List<OutItem> PendingSends = new();

    /// <summary>把文件发给指定设备（传输界面 / 「发送到」）：目标在线就立即发，否则排队等它连上</summary>
    public static void EnqueueSend(IEnumerable<string> paths, string? target = null)
    {
        if (!Features.TransferEnabled())
        {
            RaiseNotify("文件传输已关闭", "如需发送文件，请先在「同步与传输」页开启文件传输。");
            return;
        }
        var list = paths.Where(p => !string.IsNullOrWhiteSpace(p)).ToList();
        var files = list.Where(File.Exists).Select(Path.GetFullPath).Distinct(StringComparer.OrdinalIgnoreCase).ToList();
        var dirs = list.Count(Directory.Exists);
        if (files.Count == 0)
        {
            RaiseNotify("没有可发送的文件", dirs > 0 ? "暂不支持直接发送文件夹，请选中里面的文件。" : "找不到要发送的文件。");
            return;
        }
        var cur = Current;
        if (cur == null)
        {
            RaiseNotify("还没有连上手机", IsPaired
                ? $"文件传输没有启动，当前状态：{Status}。请稍后再试，或在控制中心的「同步与传输」页检查。"
                : "请先在控制中心的「同步与传输」页完成配对。");
            return;
        }
        var targetName = target == null ? "手机" : DeviceRegistry.NameOf(target) ?? "手机";
        lock (PendingSends)
        {
            foreach (var f in files)
            {
                if (PendingSends.Any(p => string.Equals(p.Path, f, StringComparison.OrdinalIgnoreCase) && p.Target == target)) continue;
                var item = new OutItem(f, target, null, false, NewId(), NowMs());
                PendingSends.Add(item);
                RaiseXfer(new XferProgress(item.Key, System.IO.Path.GetFileName(f), targetName, true, 0, SafeLength(f), XferState.Queued, "等待对方上线"));
            }
        }
        SaveOutbox();
        Log($"send queued {files.Count} file(s)");
        var skipped = dirs > 0 ? $"（跳过 {dirs} 个文件夹）" : "";
        var started = cur.KickOutbox();
        if (!started && target != null && cur.CfReady)
        {
            cur.KickCf();
            RaiseNotify("已加入发送队列", $"{files.Count} 个文件{skipped}。{targetName}在局域网会直接发；不在的话几秒后经云中转发出，对方联网后自动接收。");
        }
        else if (!started)
            RaiseNotify("已加入发送队列", cur._sessions.Keys.Any(x => !x.CanXfer)
                ? $"{files.Count} 个文件{skipped}。在线的手机版本太旧收不了文件，请把手机上的 Ifboard 更新到最新版。"
                : $"{files.Count} 个文件{skipped}。{targetName}弹出键盘或打开「传输文件」页，就会自动发过去。");
        else if (skipped.Length > 0)
            RaiseNotify("开始发送", $"{files.Count} 个文件{skipped}");
    }

    private static long SafeLength(string path)
    {
        try { return new FileInfo(path).Length; } catch { return 0; }
    }

    /// <summary>取消一项排队中（还没开始发）的发送</summary>
    public static bool CancelQueued(string key)
    {
        OutItem? removed;
        lock (PendingSends)
        {
            removed = PendingSends.FirstOrDefault(p => p.Key == key);
            if (removed != null) PendingSends.Remove(removed);
        }
        if (removed == null) return false;
        SaveOutbox();
        if (removed.DeleteAfter) try { Directory.Delete(System.IO.Path.GetDirectoryName(removed.Path)!, true); } catch { }
        RaiseXfer(new XferProgress(key, System.IO.Path.GetFileName(removed.Path), "", true, 0, 0, XferState.Failed, "已取消"));
        return true;
    }

    /// <summary>这一项该不该交给这条连接：指定了目标就只给目标；没指定（旧版右键菜单）就给任意一台手机</summary>
    private static bool Matches(OutItem p, Session s) => p.Target == null ? s.Plat != "windows" : p.Target == s.DeviceId;

    /// <summary>有手机在线就开始发；返回是否已开始</summary>
    private bool KickOutbox()
    {
        if (!Features.TransferEnabled()) return false;
        var started = false;
        List<OutItem> pending;
        lock (PendingSends) pending = PendingSends.ToList();
        if (pending.Count == 0) return false;
        // 每台设备只用一条连接发；只发给声明支持收文件的手机（旧版收不了，会白等超时）
        foreach (var g in _sessions.Keys.Where(s => s.CanXfer).GroupBy(s => s.DeviceId))
        {
            // iOS 主 App 和键盘合并成一台：优先交给主 App 的连接（键盘扩展内存紧，不适合收大文件）
            var s = g.FirstOrDefault(x => x.Sending) ?? g.FirstOrDefault(x => x.ConnId == x.DeviceId) ?? g.First();
            if (!pending.Any(p => Matches(p, s))) continue;
            started = true;
            // 「任意一台手机」的项只交给第一台手机
            pending.RemoveAll(p => p.Target == null);
            if (!s.Sending) _ = Task.Run(() => DeliverOutboxAsync(s));
        }
        return started;
    }

    private async Task DeliverOutboxAsync(Session s)
    {
        List<OutItem> files;
        lock (PendingSends)
        {
            if (s.Sending) return;
            files = PendingSends.Where(p => Matches(p, s)).ToList();
            if (files.Count == 0) return;
            s.Sending = true;
            foreach (var f in files) PendingSends.Remove(f);
        }
        // 发送中的项也要留在盘上的队列里：发到一半退出，下次启动接着发
        var inFlight = files.ToList();
        void Persist()
        {
            try
            {
                List<OutItem> all;
                lock (PendingSends) all = PendingSends.Concat(inFlight).ToList();
                Directory.CreateDirectory(System.IO.Path.GetDirectoryName(OutboxPath)!);
                File.WriteAllText(OutboxPath, System.Text.Json.JsonSerializer.Serialize(all));
            }
            catch { }
        }
        var ok = 0;
        var failed = new List<OutItem>();
        string? lastError = null;
        try
        {
            RaiseNotify("正在发送到 " + s.PeerName, files.Count == 1 ? System.IO.Path.GetFileName(files[0].Path) : $"{files.Count} 个文件");
            for (var i = 0; i < files.Count; i++)
            {
                var item = files[i];
                try
                {
                    await SendFileAsync(s, item, i + 1, files.Count);
                    ok++;
                    inFlight.Remove(item);
                    Persist();
                    if (item.DeleteAfter)
                        try { Directory.Delete(System.IO.Path.GetDirectoryName(item.Path)!, true); } catch { }
                }
                catch (Exception e)
                {
                    lastError = e.Message;
                    failed.Add(item);
                    Log("send file failed: " + Err(e));
                    RaiseXfer(new XferProgress(item.Key, System.IO.Path.GetFileName(item.Path), s.PeerName, true, 0, SafeLength(item.Path),
                        XferState.Queued, "中断，对方重新连上后续传：" + e.Message));
                    if (!_sessions.ContainsKey(s))
                    {
                        failed.AddRange(files.Skip(i + 1));
                        break;
                    }
                }
            }
        }
        finally
        {
            s.Sending = false;
        }
        if (failed.Count > 0)
        {
            // 没发完的放回队列（目标固定为这台设备），下次连上时接着发（已传的部分会续传）
            lock (PendingSends)
                PendingSends.InsertRange(0, failed.Where(f => File.Exists(f.Path)).Select(f => f with { Target = f.Target ?? s.DeviceId }));
        }
        SaveOutbox();
        UpdateIdleStatus();
        KickOutbox();
        if (failed.Count == 0)
            RaiseNotify("已发送到 " + s.PeerName, ok == 1 ? System.IO.Path.GetFileName(files[0].Path) : $"{ok} 个文件");
        else
            RaiseNotify("部分文件未发送", $"成功 {ok} 个，{failed.Count} 个已放回队列（{lastError}）。{s.PeerName}重新连上后会接着发。");
    }

    private async Task SendFileAsync(Session s, OutItem item, int index, int count)
    {
        var ct = _cts.Token;
        var path = item.Path;
        var fi = new FileInfo(path);
        var name = SafeFileName(fi.Name);
        RaiseXfer(new XferProgress(item.Key, name, s.PeerName, true, 0, fi.Length, XferState.Running, "正在校验…"));
        string sha;
        await using (var hs = File.OpenRead(path))
            sha = Convert.ToHexString(await SHA256.HashDataAsync(hs, ct)).ToLowerInvariant();
        var id = sha[..24];
        var w = new XferWait();
        s.Xfers[id] = w;
        try
        {
            await SendAsync(s, SessionMsg(s, "fbeg",
                [new("id", id), new("name", name), new("size", fi.Length), new("sha", sha), new("mime", MimeOfFile(name)),
                 new("fromName", item.FromName ?? DeviceName)]), ct);
            var (off, why) = await w.Ready.Task.WaitAsync(XferStepTimeout, ct);
            if (off < 0) throw new IOException(why ?? "对方拒收");
            Volatile.Write(ref w.Acked, off);
            await using var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, ChunkSize, true);
            fs.Seek(off, SeekOrigin.Begin);
            var buf = new byte[ChunkSize];
            var sent = off;
            var lastUi = DateTime.MinValue;
            while (sent < fi.Length)
            {
                // 最多领先接收方 6 块，避免把内存与网络缓冲撑满
                while (sent - Volatile.Read(ref w.Acked) >= (long)WindowChunks * ChunkSize)
                    if (!await w.Progress.WaitAsync(XferStepTimeout, ct)) throw new TimeoutException("手机没有回应");
                var n = await fs.ReadAsync(buf.AsMemory(0, (int)Math.Min(ChunkSize, fi.Length - sent)), ct);
                if (n <= 0) throw new IOException("读取文件失败");
                await SendAsync(s, SessionMsg(s, "fdat", [new("id", id), new("off", sent)], buf[..n]), ct);
                sent += n;
                if (DateTime.UtcNow - lastUi > TimeSpan.FromMilliseconds(400))
                {
                    lastUi = DateTime.UtcNow;
                    SetStatus($"正在发送 {index}/{count}：{name} {sent * 100 / Math.Max(1, fi.Length)}%");
                    RaiseXfer(new XferProgress(item.Key, name, s.PeerName, true, sent, fi.Length, XferState.Running));
                }
            }
            await SendAsync(s, SessionMsg(s, "fend", [new("id", id)]), ct);
            var (ok, _) = await w.Done.Task.WaitAsync(TimeSpan.FromSeconds(120), ct);
            if (!ok) throw new IOException("手机校验失败");
            Log($"sent file {fi.Length}B");
            RaiseXfer(new XferProgress(item.Key, name, s.PeerName, true, fi.Length, fi.Length, XferState.Done, "已送达"));
        }
        finally
        {
            s.Xfers.TryRemove(id, out _);
        }
    }

    // ---------------------------------------------------------------- 接收（手机 → 电脑）

    private static string PartDir()
    {
        var dir = Path.Combine(DownloadsDir(), "Ifboard", ".partial");
        var di = Directory.CreateDirectory(dir);
        try { di.Attributes |= FileAttributes.Hidden; } catch { }
        // 7 天都没续传的半截文件：删掉
        try
        {
            foreach (var f in di.EnumerateFiles("*.part"))
                if (f.LastWriteTimeUtc < DateTime.UtcNow.AddDays(-7)) f.Delete();
        }
        catch { }
        return dir;
    }

    /// <summary>处理文件传输相关消息；返回 false 表示不是文件消息</summary>
    private async Task<bool> HandleXferAsync(Session s, ClipMessage m, CancellationToken ct)
    {
        var id = m.Str("id") ?? "";
        switch (m.Op)
        {
            // —— 发送方收到的回应
            case "fok":
                if (s.Xfers.TryGetValue(id, out var w1)) w1.Ready.TrySetResult((m.Long("off"), m.Str("why")));
                return true;
            case "fack":
                if (s.Xfers.TryGetValue(id, out var w2))
                {
                    Volatile.Write(ref w2.Acked, m.Long("off"));
                    w2.Progress.Release();
                }
                return true;
            case "fdone":
                if (s.Xfers.TryGetValue(id, out var w3))
                    w3.Done.TrySetResult((m.Header["ok"]?.GetValue<bool>() == true, m.Str("file")));
                return true;

            // —— 接收方
            case "fbeg":
                await BeginIncomingAsync(s, m, ct);
                return true;
            case "fdat":
                if (s.Incoming.TryGetValue(id, out var inc) && m.Long("off") == inc.Got)
                {
                    await inc.Stream.WriteAsync(m.Body, ct);
                    inc.Hash.AppendData(m.Body);
                    inc.Got += m.Body.Length;
                    if (DateTime.UtcNow - inc.LastUi > TimeSpan.FromMilliseconds(400))
                    {
                        inc.LastUi = DateTime.UtcNow;
                        SetStatus($"正在接收 {inc.Name} {inc.Got * 100 / Math.Max(1, inc.Size)}%");
                        RaiseXfer(new XferProgress("in-" + inc.Id, inc.Name, IncomingLabel(inc), false, inc.Got, inc.Size, XferState.Running));
                    }
                }
                await SendAsync(s, SessionMsg(s, "fack",
                    [new("id", id), new("off", s.Incoming.TryGetValue(id, out var cur) ? cur.Got : -1L)]), ct);
                return true;
            case "fend":
                await FinishIncomingAsync(s, id, ct);
                return true;
        }
        return false;
    }

    private async Task BeginIncomingAsync(Session s, ClipMessage m, CancellationToken ct)
    {
        var id = m.Str("id") ?? "";
        var size = m.Long("size");
        var sha = (m.Str("sha") ?? "").ToLowerInvariant();
        var name = SafeFileName(m.Str("name") ?? "file");
        async Task Reject(string why)
        {
            Log("file rejected: " + why);
            await SendAsync(s, SessionMsg(s, "fok", [new("id", id), new("off", -1L), new("why", why)]), ct);
        }
        if (id.Length < 16 || !id.All(char.IsAsciiHexDigitLower) || sha.Length != 64 || size < 0)
        {
            await Reject("参数错误");
            return;
        }
        if (!Features.TransferEnabled())
        {
            await Reject("对方关闭了文件传输");
            return;
        }
        if (s.Incoming.TryRemove(id, out var old)) CloseIncoming(old);
        // 网络闪断后手机已用新连接续传，旧连接还没超时、仍占着同一个 .part：先把它关掉
        foreach (var other in _sessions.Keys)
            if (other != s && other.ConnId == s.ConnId && other.Incoming.TryRemove(id, out var stale)) CloseIncoming(stale);
        try
        {
            var dir = PartDir();
            var part = Path.Combine(dir, $"{SafeFileName(s.DeviceId)}-{id}.part");
            var have = File.Exists(part) ? new FileInfo(part).Length : 0;
            if (have > size) { File.Delete(part); have = 0; }
            var free = new DriveInfo(Path.GetPathRoot(dir)!).AvailableFreeSpace;
            if (free < size - have + 64L * 1024 * 1024)
            {
                await Reject("电脑磁盘空间不足");
                return;
            }
            var fs = new FileStream(part, FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None, ChunkSize, true);
            var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            // 续传：先把已有部分算进校验
            if (have > 0)
            {
                var buf = new byte[ChunkSize];
                int n;
                while ((n = await fs.ReadAsync(buf, ct)) > 0) hash.AppendData(buf, 0, n);
            }
            fs.Seek(have, SeekOrigin.Begin);
            var to = m.Str("to");
            if (string.IsNullOrEmpty(to) || to == _deviceId) to = null;
            var inc = new Incoming
            {
                Id = id, Name = name, Size = size, Sha = sha, PartPath = part, Stream = fs, Hash = hash, Got = have,
                To = to, FromName = m.Str("fromName") is { Length: > 0 } fn ? fn : s.PeerName
            };
            s.Incoming[id] = inc;
            RaiseXfer(new XferProgress("in-" + id, name, IncomingLabel(inc), false, have, size, XferState.Running));
            Log($"receiving file {size}B (resume at {have})");
            await SendAsync(s, SessionMsg(s, "fok", [new("id", id), new("off", have)]), ct);
        }
        catch (Exception e)
        {
            Log("begin receive failed: " + Err(e));
            await Reject("电脑无法保存：" + e.Message);
        }
    }

    private async Task FinishIncomingAsync(Session s, string id, CancellationToken ct)
    {
        if (!s.Incoming.TryRemove(id, out var inc))
        {
            await SendAsync(s, SessionMsg(s, "fdone", [new("id", id), new("ok", false)]), ct);
            return;
        }
        string? final = null;
        try
        {
            await inc.Stream.FlushAsync(ct);
            inc.Stream.Dispose();
            var actual = Convert.ToHexString(inc.Hash.GetHashAndReset()).ToLowerInvariant();
            inc.Hash.Dispose();
            if (inc.Got != inc.Size || actual != inc.Sha)
            {
                File.Delete(inc.PartPath);
                Log("receive verify failed");
                RaiseXfer(new XferProgress("in-" + id, inc.Name, IncomingLabel(inc), false, 0, inc.Size, XferState.Failed, "校验不通过"));
                await SendAsync(s, SessionMsg(s, "fdone", [new("id", id), new("ok", false)]), ct);
                return;
            }
            if (inc.To is { } to)
            {
                // 转发给另一台设备：先存进中转目录，排队等目标连上；送达后删除中转副本
                var relayDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Ifboard", "relay", id);
                Directory.CreateDirectory(relayDir);
                final = Path.Combine(relayDir, inc.Name);
                if (File.Exists(final)) File.Delete(final);
                File.Move(inc.PartPath, final);
                var targetName = DeviceRegistry.NameOf(to) ?? "对方";
                var online = IsOnline(to);
                Log($"relay file {inc.Size}B queued (target online={online})");
                await SendAsync(s, SessionMsg(s, "fdone", [new("id", id), new("ok", true), new("file", inc.Name), new("relay", true), new("online", online)]), ct);
                RaiseXfer(new XferProgress("in-" + id, inc.Name, IncomingLabel(inc), false, inc.Size, inc.Size, XferState.Relayed,
                    online ? "电脑已收下，正在转发" : $"电脑已收下，{targetName}上线后转发"));
                var key = NewId();
                lock (PendingSends) PendingSends.Add(new OutItem(final, to, inc.FromName, true, key, NowMs()));
                if (!online && CfReady) KickCf();
                else if (!online && CloudReady) KickCloud();
                SaveOutbox();
                RaiseXfer(new XferProgress(key, inc.Name, targetName, true, 0, inc.Size, XferState.Queued, $"转发 {inc.FromName} 的文件"));
                KickOutbox();
                return;
            }
            final = UniqueTarget(Path.Combine(DownloadsDir(), "Ifboard"), inc.Name);
            File.Move(inc.PartPath, final);
            Log($"received file {inc.Size}B");
            await SendAsync(s, SessionMsg(s, "fdone", [new("id", id), new("ok", true), new("file", Path.GetFileName(final))]), ct);
            UpdateIdleStatus();
            RaiseXfer(new XferProgress("in-" + id, Path.GetFileName(final), inc.FromName, false, inc.Size, inc.Size, XferState.Done, "已存到 下载\\Ifboard", final));
            RaiseNotify($"收到 {inc.FromName} 的文件", $"{Path.GetFileName(final)}（已存到 下载\\Ifboard，点此打开）", final);
        }
        catch (Exception e)
        {
            Log("finish receive failed: " + Err(e));
            await SendAsync(s, SessionMsg(s, "fdone", [new("id", id), new("ok", false)]), ct);
        }
    }

    private static string UniqueTarget(string dir, string name)
    {
        Directory.CreateDirectory(dir);
        var stem = Path.GetFileNameWithoutExtension(name);
        var ext = Path.GetExtension(name);
        for (var i = 0; i < 10000; i++)
        {
            var p = Path.Combine(dir, i == 0 ? name : $"{stem} ({i}){ext}");
            if (!File.Exists(p)) return p;
        }
        return Path.Combine(dir, $"{stem} ({Guid.NewGuid():N}){ext}");
    }

    private static void CloseIncoming(Incoming inc)
    {
        try { inc.Stream.Dispose(); } catch { }
        try { inc.Hash.Dispose(); } catch { }
    }

    /// <summary>连接断开：关掉接收中的文件（保留 .part 以便续传），唤醒等待中的发送</summary>
    private static string IncomingLabel(Incoming inc) =>
        inc.To is { } to ? $"{inc.FromName} → {DeviceRegistry.NameOf(to) ?? "对方"}" : inc.FromName;

    private static void CleanupXfers(Session s)
    {
        foreach (var inc in s.Incoming.Values)
        {
            CloseIncoming(inc);
            RaiseXfer(new XferProgress("in-" + inc.Id, inc.Name, IncomingLabel(inc), false, inc.Got, inc.Size, XferState.Failed, "连接断开，对方重发时会续传"));
        }
        s.Incoming.Clear();
        foreach (var w in s.Xfers.Values)
        {
            w.Ready.TrySetResult((-1, "连接已断开"));
            w.Done.TrySetResult((false, null));
            w.Progress.Release();
        }
    }
}
