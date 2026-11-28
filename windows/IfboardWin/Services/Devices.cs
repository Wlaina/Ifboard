using System.IO;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace IfboardWin.Services;

/// <summary>连过电脑的设备（手机），离线时也在传输界面里列出，可提前排队发文件</summary>
public sealed record DeviceInfo(string Id, string Name, string Plat, long LastSeenMs, string? Alias = null)
{
    /// <summary>界面上显示的名字：改过名就用新名字，否则用设备上报的名字</summary>
    public string DisplayName => string.IsNullOrWhiteSpace(Alias) ? Name : Alias!;
}

/// <summary>界面上显示的一台设备</summary>
public sealed record PeerView(string Id, string Name, string Plat, bool Online, long LastSeenMs, bool IsSelf);

/// <summary>设备名册：保存在 %LOCALAPPDATA%\Ifboard\devices.json（只有设备号、名称、平台、最后在线时间）</summary>
public static class DeviceRegistry
{
    private static readonly object Lock = new();
    private static Dictionary<string, DeviceInfo>? _map;

    private static string FilePath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Ifboard", "devices.json");

    private static Dictionary<string, DeviceInfo> Map()
    {
        if (_map != null) return _map;
        _map = new Dictionary<string, DeviceInfo>(StringComparer.Ordinal);
        try
        {
            if (File.Exists(FilePath))
                foreach (var d in JsonSerializer.Deserialize<List<DeviceInfo>>(File.ReadAllText(FilePath)) ?? [])
                    if (!string.IsNullOrEmpty(d.Id)) _map[d.Id] = d;
        }
        catch
        {
            // 名册损坏：从空开始，设备重新连上就会回来
        }
        return _map;
    }

    private static void Save()
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
            File.WriteAllText(FilePath, JsonSerializer.Serialize(Map().Values.ToList()));
        }
        catch
        {
            // 写失败不影响同步
        }
    }

    public static void Upsert(string id, string name, string plat)
    {
        if (string.IsNullOrEmpty(id)) return;
        lock (Lock)
        {
            Map().TryGetValue(id, out var old);
            Map()[id] = new DeviceInfo(id, string.IsNullOrWhiteSpace(name) ? "手机" : name, plat, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), old?.Alias);
            Save();
        }
    }

    public static void Touch(string id)
    {
        if (string.IsNullOrEmpty(id)) return;
        lock (Lock)
        {
            if (!Map().TryGetValue(id, out var d)) return;
            Map()[id] = d with { LastSeenMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() };
            Save();
        }
    }

    public static void Remove(string id)
    {
        lock (Lock)
        {
            if (Map().Remove(id)) Save();
        }
    }

    public static List<DeviceInfo> All()
    {
        lock (Lock) return Map().Values.ToList();
    }

    /// <summary>显示名（含改过的名字）；不认识的设备返回 null</summary>
    public static string? NameOf(string id)
    {
        lock (Lock) return Map().TryGetValue(id, out var d) ? d.DisplayName : null;
    }

    /// <summary>改过的名字（没改过为 null）</summary>
    public static string? AliasOf(string id)
    {
        lock (Lock) return Map().TryGetValue(id, out var d) && !string.IsNullOrWhiteSpace(d.Alias) ? d.Alias : null;
    }

    /// <summary>改名（空字符串 = 恢复设备自己上报的名字）；本机没有记录时新建一条</summary>
    public static void SetAlias(string id, string? alias, string fallbackName, string plat)
    {
        if (string.IsNullOrEmpty(id)) return;
        lock (Lock)
        {
            var d = Map().TryGetValue(id, out var old)
                ? old
                : new DeviceInfo(id, fallbackName, plat, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            Map()[id] = d with { Alias = string.IsNullOrWhiteSpace(alias) ? null : alias.Trim() };
            Save();
        }
    }
}

public sealed partial class ClipboardSyncService
{
    /// <summary>设备上线 / 下线（界面线程之外触发）</summary>
    public static event Action? DevicesChanged;

    public string DeviceId => _deviceId;

    /// <summary>本机显示名：在任一设备上改过名就用新名字，否则用计算机名</summary>
    public string DeviceName => DeviceRegistry.AliasOf(_deviceId) ?? Environment.MachineName;

    /// <summary>
    /// 改名（本机或任一手机）：存进名册，在线连接立即换名，并把新设备表推给所有手机，
    /// 手机据此更新显示名（包括它自己的名字），之后发出的内容也带新名字。
    /// </summary>
    public void RenameDevice(string id, string? name)
    {
        var clean = (name ?? "").Trim();
        if (clean.Length > 40) clean = clean[..40];
        var isSelf = id == _deviceId;
        var plat = isSelf ? "windows" : _sessions.Keys.FirstOrDefault(s => s.DeviceId == id)?.Plat ?? "android";
        DeviceRegistry.SetAlias(id, clean, isSelf ? Environment.MachineName : "手机", plat);
        var shown = DeviceRegistry.NameOf(id) ?? clean;
        foreach (var s in _sessions.Keys.Where(s => s.DeviceId == id)) s.PeerName = shown;
        Log($"device renamed ({(isSelf ? "self" : "peer")})");
        UpdateIdleStatus();
        OnDevicesChanged();
    }

    /// <summary>所有已知设备：本机在最前，其次在线的，再按最后在线时间</summary>
    public List<PeerView> Devices()
    {
        var online = _sessions.Keys.Where(s => !string.IsNullOrEmpty(s.DeviceId))
            .GroupBy(s => s.DeviceId).ToDictionary(g => g.Key, g => g.First());
        var list = new List<PeerView> { new(_deviceId, DeviceName, "windows", true, NowMs(), true) };
        var known = DeviceRegistry.All().ToDictionary(d => d.Id);
        foreach (var (id, s) in online)
            list.Add(new PeerView(id, s.PeerName, s.Plat, true, NowMs(), false));
        foreach (var d in known.Values.Where(d => !online.ContainsKey(d.Id) && d.Id != _deviceId))
            list.Add(new PeerView(d.Id, d.DisplayName, d.Plat, false, d.LastSeenMs, false));
        return list.OrderByDescending(p => p.IsSelf).ThenByDescending(p => p.Online).ThenByDescending(p => p.LastSeenMs).ToList();
    }

    public bool IsOnline(string deviceId) => _sessions.Keys.Any(s => s.DeviceId == deviceId);

    /// <summary>设备上线 / 下线：通知界面，并把最新设备表发给所有在线手机（手机据此显示可发送的目标）</summary>
    private void OnDevicesChanged()
    {
        if (_disposed) return;
        try { DevicesChanged?.Invoke(); } catch { }
        _ = Task.Run(BroadcastPeersAsync);
    }

    private static JsonArray PeersJson(IEnumerable<PeerView> peers)
    {
        var arr = new JsonArray();
        foreach (var p in peers)
            arr.Add(new JsonObject
            {
                ["id"] = p.Id,
                ["name"] = p.Name,
                ["plat"] = p.Plat,
                ["online"] = p.Online,
                ["seen"] = p.LastSeenMs,
                ["hub"] = p.IsSelf
            });
        return arr;
    }

    private async Task BroadcastPeersAsync()
    {
        var body = Encoding.UTF8.GetBytes(PeersJson(Devices()).ToJsonString());
        foreach (var s in _sessions.Keys.Where(s => s.Ver >= 2))
        {
            try { await SendAsync(s, SessionMsg(s, "peers", null, body), _cts.Token); }
            catch { /* 连接已断开：会在读取循环里清理 */ }
        }
    }

    /// <summary>从名册里删掉一台离线设备（换机 / 重装后留下的旧记录）</summary>
    public void ForgetDevice(string id)
    {
        if (IsOnline(id) || id == _deviceId) return;
        DeviceRegistry.Remove(id);
        lock (PendingSends) PendingSends.RemoveAll(p => p.Target == id && !p.DeleteAfter);
        SaveOutbox();
        OnDevicesChanged();
    }
}

public sealed partial class ClipboardSyncService
{
    /// <summary>收到的文件存放目录：下载\Ifboard</summary>
    public static string ReceivedDir() => Path.Combine(DownloadsDir(), "Ifboard");
}

public sealed partial class ClipboardSyncService
{
    private static string OutboxPath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Ifboard", "outbox.json");

    private static bool _outboxLoaded;

    /// <summary>发送 / 转发队列写盘：电脑重启或 Ifboard 退出后，没发完的文件下次启动接着发</summary>
    private static void SaveOutbox()
    {
        try
        {
            List<OutItem> copy;
            lock (PendingSends) copy = PendingSends.ToList();
            Directory.CreateDirectory(Path.GetDirectoryName(OutboxPath)!);
            File.WriteAllText(OutboxPath, JsonSerializer.Serialize(copy));
        }
        catch
        {
            // 写失败只影响重启后的续发
        }
    }

    private static void LoadOutbox()
    {
        if (_outboxLoaded) return;
        _outboxLoaded = true;
        try
        {
            if (!File.Exists(OutboxPath)) return;
            var items = JsonSerializer.Deserialize<List<OutItem>>(File.ReadAllText(OutboxPath)) ?? [];
            lock (PendingSends)
            {
                foreach (var it in items.Where(i => File.Exists(i.Path) && !PendingSends.Any(p => p.Key == i.Key)))
                    PendingSends.Add(it);
            }
            foreach (var it in items.Where(i => File.Exists(i.Path)))
                RaiseXfer(new XferProgress(it.Key, Path.GetFileName(it.Path), it.Target == null ? "手机" : DeviceRegistry.NameOf(it.Target) ?? "手机",
                    true, 0, SafeLength(it.Path), XferState.Queued, it.FromName != null ? $"转发 {it.FromName} 的文件" : "等待对方上线"));
            if (items.Count > 0) Log($"outbox restored {items.Count} item(s)");
        }
        catch
        {
            // 队列文件损坏：忽略
        }
    }
}
