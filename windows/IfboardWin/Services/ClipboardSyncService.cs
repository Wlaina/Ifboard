using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using Drawing = System.Drawing;
using WinForms = System.Windows.Forms;
using System.Windows.Threading;
using IfboardWin.Models;

namespace IfboardWin.Services;

/// <summary>
/// 剪贴板同步（电脑端 = 服务端）：
/// · 局域网：TCP 47321 接收手机连接（配对码认证 + ECDH 临时密钥，每次连接独立会话密钥、计数器 nonce 防重放）；
///   UDP 47322 只应答带正确 HMAC 的发现请求。钥匙来自随机配对码（DPAPI 加密保存），与 WebDAV 账号无关。
/// · 手机在另一层路由器后面时广播到不了：把本机局域网地址加密写进 WebDAV（peer-*.dat），手机读到后直连。
/// · WebDAV 兜底：没有手机在线时，复制内容加密写入 clip-*.dat；轮询手机写入的内容（自适应 20~60 秒）。
/// 空闲时只有监听线程与剪贴板事件，几乎不占资源。
/// </summary>
public sealed partial class ClipboardSyncService : IDisposable
{
    public const int TcpPort = 47321;
    public const int UdpPort = 47322;
    public static readonly IPAddress MulticastGroup = IPAddress.Parse("239.255.73.21");

    private const int MaxFrame = 24 * 1024 * 1024;
    private const int MaxLanItem = 16 * 1024 * 1024;
    /// <summary>经网盘中转的单条上限；超过时图片会先压缩成 JPEG 再上传</summary>
    private const int MaxDavItem = 20 * 1024 * 1024;
    private const int MaxSessions = 8;
    private static readonly TimeSpan RemoteFreshWindow = TimeSpan.FromMinutes(10);

    public static ClipboardSyncService? Current { get; private set; }

    public static event Action<string>? StatusChanged;
    public static string Status { get; private set; } = "未开启";

    public string Fingerprint => _keys.Fingerprint;

    private readonly ClipSyncKeys _keys;
    private readonly WebDavConfig _dav;
    private readonly bool _davReady;
    private readonly string _deviceId;
    private readonly Dispatcher _ui;
    private readonly CancellationTokenSource _cts = new();
    private readonly ConcurrentDictionary<Session, byte> _sessions = new();
    private readonly ConcurrentDictionary<string, long> _seenIds = new();
    private readonly Dictionary<string, DateTimeOffset> _davSeen = new();
    private readonly SemaphoreSlim _davLock = new(1, 1);

    private TcpListener? _tcp;
    private UdpClient? _udp;
    private Timer? _pollTimer;
    private Timer? _peerTimer;
    private HttpClient? _http;
    private ClipItem? _latest;

    /// <summary>最近几条内容（电脑复制的与转发的），设备重新上线时补发它错过的那些</summary>
    private readonly List<ClipItem> _history = new();
    private readonly object _historyLock = new();
    private const int HistorySize = 5;
    /// <summary>一次复制好几个文件时整批都要留着补发，另外限制总大小，免得一直占着内存</summary>
    private const long HistoryBytes = 80L * 1024 * 1024;
    /// <summary>经网盘补收时只接收这段时间内的内容，避免很久以前的复制写进剪贴板</summary>
    private static readonly TimeSpan CatchUpWindow = TimeSpan.FromMinutes(30);

    private void AddHistory(ClipItem item)
    {
        lock (_historyLock)
        {
            _history.RemoveAll(h => h.Id == item.Id);
            _history.Add(item);
            var keep = HistorySize + (item.Batch == null ? 0 : _history.Count(h => h.Batch == item.Batch));
            while (_history.Count > keep || (_history.Count > 1 && _history.Sum(h => (long)h.Data.Length) > HistoryBytes))
                _history.RemoveAt(0);
        }
    }
    private DateTime _lastRemoteChangeUtc = DateTime.UtcNow;
    /// <summary>每台手机最近一次与电脑局域网通信的时间（按设备号）</summary>
    private readonly ConcurrentDictionary<string, DateTime> _lanContactUtc = new();
    /// <summary>每台手机最近一次写下「不在局域网」标记的时间（按设备号，来自网盘或发送失败）</summary>
    private readonly ConcurrentDictionary<string, DateTimeOffset> _awayMarkUtc = new();
    private CancellationTokenSource? _davPutCts;
    private bool _disposed;

    /// <summary>
    /// Name：来源设备名（转发其他手机的内容时保留原设备名）。
    /// Batch：同一次复制的几个文件用同一个编号；Quiet：其中不是最后一个的，手机只收进面板，不换掉剪贴板
    /// </summary>
    private sealed record ClipItem(string Id, string Mime, byte[] Data, long Ts, string From, string? Name = null, string? File = null, bool Hist = false,
        string? Batch = null, bool Quiet = false)
    {
        /// <summary>clip = 放进对方剪贴板；hist = 只进剪贴板历史（截图；旧版不认，会忽略）</summary>
        public string Op => Hist ? "hist" : "clip";
    }

    /// <summary>一次复制最多同步几个文件（每个不超过局域网单条上限），在「剪贴板」页可以调</summary>
    private static int MaxFilesPerCopy => ClipBatch.Normalize(AppSettingsService.Load().ClipMaxFiles);

    /// <summary>一条内容的消息头。keep：手机面板里保留几张同步来的图片，跟着上限走</summary>
    private KeyValuePair<string, object?>[] ItemHead(ClipItem item) =>
    [
        new("id", item.Id), new("mime", item.Mime), new("ts", item.Ts), new("from", item.From),
        new("name", item.Name ?? DeviceName), new("file", item.File), new("quiet", item.Quiet ? 1 : null),
        new("keep", item.From == _deviceId && !item.Mime.StartsWith("text/", StringComparison.Ordinal) ? MaxFilesPerCopy : null)
    ];

    /// <summary>又复制了别的东西，前一批还没发完时，剩下的就不能再占手机的剪贴板了</summary>
    private static int _copySeq;

    private sealed class Session
    {
        public required TcpClient Client { get; init; }
        public required NetworkStream Stream { get; init; }
        public required string SNonce { get; init; }
        public string CNonce { get; set; } = "";
        public string PeerName { get; set; } = "手机";
        public string DeviceId { get; set; } = "";
        /// <summary>这条连接自己的设备号。iOS 的主 App 和键盘各有一个，握手带 host 时 DeviceId 是主 App 的号（两者合并成一台设备显示）</summary>
        public string ConnId { get; set; } = "";
        public SemaphoreSlim WriteLock { get; } = new(1, 1);
        public ConcurrentDictionary<string, TaskCompletionSource> PendingAcks { get; } = new();
        /// <summary>主动发送文件：发送中的等待状态 / 接收中的文件</summary>
        public ConcurrentDictionary<string, XferWait> Xfers { get; } = new();
        public ConcurrentDictionary<string, Incoming> Incoming { get; } = new();
        public volatile bool Sending;
        /// <summary>手机版本支持主动收发文件（握手时声明）</summary>
        public bool CanXfer;
        /// <summary>协议版本：2 起支持设备表（peers）与指定目标设备发送文件（to）</summary>
        public int Ver;
        public string Plat { get; set; } = "android";
        /// <summary>认得「只进历史」的内容 / 对方固定条目的摘要（旧版没有）</summary>
        public bool Hist;
        public string? Pins;
        /// <summary>本次连接的会话信道；读只在连接处理循环里，写在 WriteLock 内</summary>
        public SecureChannel? Channel { get; set; }
    }

    // ---------------------------------------------------------------- pairing

    /// <summary>读取配对码（DPAPI 解密）；未配对或解不开（例如换了 Windows 账户）返回 null</summary>
    private static byte[]? LoadSecret() => UnprotectSecret(AppSettingsService.Load().ClipPairProtected);

    private static byte[]? UnprotectSecret(string? blob)
    {
        if (string.IsNullOrEmpty(blob)) return null;
        try
        {
            var secret = WebDavService.DpapiUnprotect(Convert.FromBase64String(blob));
            return secret.Length == ClipSyncKeys.SecretLen ? secret : null;
        }
        catch
        {
            return null;
        }
    }

    private static void SaveSecret(byte[] secret)
    {
        var settings = AppSettingsService.Load();
        settings.ClipPairProtected = Convert.ToBase64String(WebDavService.DpapiProtect(secret));
        AppSettingsService.Save(settings);
    }

    /// <summary>是否已配对。每次复制、状态变化都会问，所以记住上次解密的结果，密文没变就不重复解密</summary>
    public static bool IsPaired
    {
        get
        {
            var blob = AppSettingsService.Load().ClipPairProtected;
            return IsPairedBlob(blob);
        }
    }

    private static (string Blob, bool Ok)? _pairedCache;

    private static bool IsPairedBlob(string? blob)
    {
        if (string.IsNullOrEmpty(blob)) return false;
        if (_pairedCache is { } c && c.Blob == blob) return c.Ok;
        var secret = UnprotectSecret(blob);
        var ok = secret != null;
        if (secret != null) CryptographicOperations.ZeroMemory(secret);
        _pairedCache = (blob, ok);
        return ok;
    }

    /// <summary>已经读过设置时用这个，省一次读盘</summary>
    public static bool IsPairedIn(Models.AppSettings settings) => IsPairedBlob(settings.ClipPairProtected);

    /// <summary>当前配对码派生的钥匙；未配对返回 null（Cloudflare 文件存储用）</summary>
    public static ClipSyncKeys? LoadKeys()
    {
        var s = LoadSecret();
        if (s == null) return null;
        try { return ClipSyncKeys.FromSecret(s); }
        finally { CryptographicOperations.ZeroMemory(s); }
    }

    /// <summary>本机设备号（与剪贴板同步、中转共用）；没有就生成</summary>
    public static string EnsureDeviceId()
    {
        var settings = AppSettingsService.Load();
        if (string.IsNullOrWhiteSpace(settings.ClipSyncDeviceId))
        {
            settings.ClipSyncDeviceId = "pc" + Convert.ToHexString(RandomNumberGenerator.GetBytes(5)).ToLowerInvariant();
            AppSettingsService.Save(settings);
        }
        return settings.ClipSyncDeviceId!;
    }

    /// <summary>中转通知「别的设备写入了文件存储」（词库 / 设置）；由 App 决定何时同步</summary>
    public static event Action? CloudFilesChanged;

    private static void RaiseCloudFilesChanged()
    {
        try { CloudFilesChanged?.Invoke(); }
        catch { }
    }

    public static string? PairingFingerprint()
    {
        var s = LoadSecret();
        if (s == null) return null;
        try { return ClipSyncKeys.FromSecret(s).Fingerprint; }
        finally { CryptographicOperations.ZeroMemory(s); }
    }

    public static string? CurrentPairingCode()
    {
        var s = LoadSecret();
        if (s == null) return null;
        try { return PairingCode.Format(s); }
        finally { CryptographicOperations.ZeroMemory(s); }
    }

    /// <summary>生成新配对码（旧码立即失效），返回配对码；调用方负责重启同步</summary>
    public static string GeneratePairing()
    {
        var s = PairingCode.Generate();
        SaveSecret(s);
        var code = PairingCode.Format(s);
        CryptographicOperations.ZeroMemory(s);
        return code;
    }

    /// <summary>输入另一台设备上的配对码；成功返回钥匙指纹，格式不对返回 null</summary>
    public static string? SetPairing(string input)
    {
        var s = PairingCode.Parse(input);
        if (s == null) return null;
        SaveSecret(s);
        var fp = ClipSyncKeys.FromSecret(s).Fingerprint;
        CryptographicOperations.ZeroMemory(s);
        return fp;
    }

    private ClipboardSyncService(ClipSyncKeys keys, WebDavConfig dav, string deviceId, Dispatcher ui)
    {
        _keys = keys;
        _dav = dav;
        _davReady = !string.IsNullOrWhiteSpace(dav.Url) && !string.IsNullOrWhiteSpace(dav.User) &&
                    !string.IsNullOrWhiteSpace(dav.Password);
        _deviceId = deviceId;
        _ui = ui;
    }

    // ---------------------------------------------------------------- lifecycle

    /// <summary>按设置启动（已在运行则先停止）。受同步总开关和剪贴板总开关约束。</summary>
    public static async Task<string> StartAsync(Dispatcher ui)
    {
        Stop();
        var settings = AppSettingsService.Load();
        if (!settings.SyncFeatureEnabled)
        {
            SetStatus("同步已关闭");
            return Status;
        }
        var clipEnabled = settings.ClipboardFeatureEnabled && settings.ClipboardSyncEnabled;
        if (!clipEnabled && !Features.TransferEnabled(settings))
        {
            SetStatus("未开启");
            return Status;
        }
        var secret = LoadSecret();
        if (secret == null)
        {
            SetStatus("需要先设置配对码（下方「配对信息」）");
            return Status;
        }
        // WebDAV 只用作不在同一网络时的中转（可不填），与加密钥匙无关
        var dav = WebDavService.LoadConfig();
        if (string.IsNullOrWhiteSpace(settings.ClipSyncDeviceId))
        {
            settings.ClipSyncDeviceId = "pc" + Convert.ToHexString(RandomNumberGenerator.GetBytes(5)).ToLowerInvariant();
            AppSettingsService.Save(settings);
        }
        var keys = ClipSyncKeys.FromSecret(secret);
        CryptographicOperations.ZeroMemory(secret);
        var svc = new ClipboardSyncService(keys, dav, settings.ClipSyncDeviceId!, ui);
        LoadOutbox();
        try
        {
            await Task.Run(svc.StartNetwork);
            Current = svc;
            SetStatus($"等待手机连接（钥匙 {keys.Fingerprint}）");
            Log($"started id={svc._deviceId} dav={svc._davReady} fp={keys.Fingerprint}");
        }
        catch (Exception ex)
        {
            svc.Dispose();
            SetStatus($"启动失败：{ex.Message}");
            Log("start failed " + Err(ex));
        }
        return Status;
    }

    public static void Stop()
    {
        var cur = Current;
        Current = null;
        cur?.Dispose();
        if (cur != null) SetStatus("未开启");
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _cts.Cancel();
        try { _tcp?.Stop(); } catch { }
        try { _udp?.Dispose(); } catch { }
        foreach (var s in _sessions.Keys) { try { s.Client.Dispose(); } catch { } }
        _pollTimer?.Dispose();
        _peerTimer?.Dispose();
        StopCloud();
        StopCfXfer();
        _http?.Dispose();
        NetworkChange.NetworkAddressChanged -= OnNetworkChanged;
    }

    private static readonly object LogLock = new();

    /// <summary>诊断日志：只记录事件类型与错误信息，绝不写入剪贴板内容或账号信息；超过 256 KB 自动截断</summary>
    internal static void Log(string line)
    {
        try
        {
            var path = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Ifboard", "clipsync.log");
            lock (LogLock)
            {
                var fi = new FileInfo(path);
                if (fi.Exists && fi.Length > 256 * 1024) fi.Delete();
                File.AppendAllText(path, $"{DateTime.Now:MM-dd HH:mm:ss} {line}{Environment.NewLine}");
            }
        }
        catch
        {
            // 日志失败不影响同步
        }
    }

    private static string Err(Exception e) => $"{e.GetType().Name}: {e.Message}";

    private static void SetStatus(string s)
    {
        Status = s;
        StatusChanged?.Invoke(s);
    }

    private void UpdateIdleStatus()
    {
        if (_disposed) return;
        var names = _sessions.Keys.Select(x => x.PeerName).Distinct().ToList();
        SetStatus(names.Count > 0
            ? $"已连接：{string.Join("、", names)}（局域网）"
            : _relayWs?.State == System.Net.WebSockets.WebSocketState.Open
                ? $"已连接云中转（钥匙 {_keys.Fingerprint}）"
                : $"等待手机连接（钥匙 {_keys.Fingerprint}）");
    }

    // ---------------------------------------------------------------- clipboard (UI thread)

    private const int WM_CLIPBOARDUPDATE = 0x031D;

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool AddClipboardFormatListener(IntPtr hwnd);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool RemoveClipboardFormatListener(IntPtr hwnd);

    /// <summary>
    /// 只收消息的 Win32 窗口（HWND_MESSAGE）。刻意不用 WPF 的 HwndSource：
    /// 它会顺带初始化 WPF 渲染引擎，加载 Direct3D 与显卡驱动，常驻内存多出约 40 MB。
    /// </summary>
    private sealed class ClipWindow : WinForms.NativeWindow
    {
        private readonly Action _onUpdate;

        public ClipWindow(Action onUpdate)
        {
            _onUpdate = onUpdate;
            CreateHandle(new WinForms.CreateParams { Caption = "IfboardClipSync", Parent = new IntPtr(-3) });
        }

        protected override void WndProc(ref WinForms.Message m)
        {
            if (m.Msg == WM_CLIPBOARDUPDATE) _onUpdate();
            base.WndProc(ref m);
        }
    }

    // 本机剪贴板监听：只跟「剪贴板」总开关走。同步、传输都关着时，Alt+V 面板照样要记录本机复制的内容
    private static ClipWindow? _monitor;
    private static DispatcherTimer? _monitorDebounce;

    /// <summary>按剪贴板总开关启停本机监听；在界面线程调用</summary>
    public static void SetLocalMonitor(bool on, Dispatcher ui)
    {
        if (!on)
        {
            _monitorDebounce?.Stop();
            _monitorDebounce = null;
            if (_monitor == null) return;
            try { RemoveClipboardFormatListener(_monitor.Handle); } catch { }
            _monitor.DestroyHandle();
            _monitor = null;
            return;
        }
        if (_monitor != null) return;
        var debounce = new DispatcherTimer(DispatcherPriority.Background, ui) { Interval = TimeSpan.FromMilliseconds(200) };
        debounce.Tick += (_, _) =>
        {
            debounce.Stop();
            ReadLocalClipboard();
        };
        var window = new ClipWindow(() =>
        {
            debounce.Stop();
            debounce.Start();
        });
        if (!AddClipboardFormatListener(window.Handle))
        {
            Log("clipboard listener failed " + Marshal.GetLastWin32Error());
            window.DestroyHandle();
            return;
        }
        _monitorDebounce = debounce;
        _monitor = window;
    }

    [DllImport("user32.dll")]
    private static extern uint GetClipboardSequenceNumber();

    /// <summary>
    /// 自己写进剪贴板的内容不能再当成「本机复制」发出去。主要靠系统的剪贴板序号认：写完记下序号，读的时候还是它就跳过
    /// （图片读回来会被重新编码，比内容是认不出来的）。别的剪贴板工具紧接着原样重写一遍时序号会变，再用内容哈希兜 10 秒；
    /// 过了这段时间用户再复制同样的内容，就照常同步。
    /// </summary>
    private static uint _ownSequence;
    private static (string Hash, DateTime Until) _ownHash = ("", DateTime.MinValue);

    private static void MarkOwnWrite(string? hash)
    {
        _ownSequence = GetClipboardSequenceNumber();
        _ownHash = hash == null ? ("", DateTime.MinValue) : (hash, DateTime.UtcNow.AddSeconds(10));
    }

    private static bool IsOwnHash(string hash) => _ownHash is var (h, until) && h == hash && DateTime.UtcNow < until;

    /// <summary>把图片放进剪贴板（界面线程调用）；copy: true 会立刻交给系统保管，所以位图用完就能释放</summary>
    private static void SetClipboardImage(string mime, byte[] data)
    {
        using var ms = new MemoryStream(data);
        using var src = Drawing.Image.FromStream(ms);
        using var bmp = new Drawing.Bitmap(src);
        var dobj = new WinForms.DataObject();
        dobj.SetData(WinForms.DataFormats.Bitmap, true, bmp);
        if (mime == "image/png") dobj.SetData("PNG", false, new MemoryStream(data));
        WinForms.Clipboard.SetDataObject(dobj, true);
    }

    private static bool IsSensitiveClipboardObject(WinForms.IDataObject dobj)
    {
        try
        {
            if (dobj.GetDataPresent("ExcludeClipboardContentFromMonitorProcessing")) return true;
            if (IsZeroDword(dobj, "CanIncludeInClipboardHistory")) return true;
            if (IsZeroDword(dobj, "CanUploadToCloudClipboard")) return true;
        }
        catch
        {
            // 部分程序提供的自定义格式在探测时可能抛出 COM 异常，按普通内容处理
        }
        return false;
    }

    private static bool IsZeroDword(WinForms.IDataObject dobj, string format)
    {
        if (!dobj.GetDataPresent(format)) return false;
        if (dobj.GetData(format) is MemoryStream ms && ms.Length >= 4)
        {
            var buf = ms.ToArray();
            return BitConverter.ToInt32(buf, 0) == 0;
        }
        return false;
    }

    /// <summary>
    /// 复制敏感文本（如配对信息）：写入 Windows 剪贴板排除标记，不进入系统剪贴板历史（Win+V）、
    /// 不上传微软云剪贴板，也不会被 Ifboard 记录或同步到其他设备。必须在 UI 线程调用。
    /// </summary>
    public static bool CopySensitiveText(string text)
    {
        if (string.IsNullOrEmpty(text)) return false;
        for (var attempt = 0; attempt < 4; attempt++)
        {
            try
            {
                var dobj = new WinForms.DataObject();
                dobj.SetData(WinForms.DataFormats.UnicodeText, true, text);
                dobj.SetData("ExcludeClipboardContentFromMonitorProcessing", false, new MemoryStream(Array.Empty<byte>()));
                dobj.SetData("CanIncludeInClipboardHistory", false, new MemoryStream(BitConverter.GetBytes(0)));
                dobj.SetData("CanUploadToCloudClipboard", false, new MemoryStream(BitConverter.GetBytes(0)));
                WinForms.Clipboard.SetDataObject(dobj, true);
                MarkOwnWrite(HashOf("text/plain", Encoding.UTF8.GetBytes(text)));
                return true;
            }
            catch (ExternalException)
            {
                Thread.Sleep(50);
            }
            catch
            {
                return false;
            }
        }
        return false;
    }

    private static void ReadLocalClipboard()
    {
        if (GetClipboardSequenceNumber() == _ownSequence) return; // 自己刚写进去的
        byte[]? data = null;
        var mime = "";
        Drawing.Bitmap? bitmap = null;
        string[]? files = null;
        for (var attempt = 0; attempt < 4 && data == null && bitmap == null && files == null; attempt++)
        {
            try
            {
                var dobj = WinForms.Clipboard.GetDataObject();
                if (dobj == null) return;
                if (IsSensitiveClipboardObject(dobj)) return;
                if (dobj.GetDataPresent(WinForms.DataFormats.UnicodeText))
                {
                    if (dobj.GetData(WinForms.DataFormats.UnicodeText) is string t && t.Length > 0)
                    {
                        data = Encoding.UTF8.GetBytes(t);
                        mime = "text/plain";
                    }
                    else return;
                }
                else if (dobj.GetDataPresent("PNG") && dobj.GetData("PNG") is MemoryStream png)
                {
                    data = png.ToArray();
                    mime = "image/png";
                }
                else if (WinForms.Clipboard.ContainsImage())
                {
                    // 只在界面线程上取出位图，PNG 编码放到后台，大截图也不会卡住控制中心
                    using var img = WinForms.Clipboard.GetImage();
                    if (img == null) return;
                    bitmap = new Drawing.Bitmap(img);
                    mime = "image/png";
                }
                else if (dobj.GetDataPresent(WinForms.DataFormats.FileDrop) &&
                         dobj.GetData(WinForms.DataFormats.FileDrop) is string[] paths && paths.Length > 0)
                {
                    files = paths;
                }
                else return; // 其他格式不同步
            }
            catch (ExternalException)
            {
                Thread.Sleep(50); // 剪贴板被其他程序占用，稍后重试
            }
            catch
            {
                return;
            }
        }
        if (files != null)
        {
            _ = Task.Run(() => TakeLocalFilesAsync(files));
            return;
        }
        _ = Task.Run(() =>
        {
            var bytes = data;
            if (bitmap != null)
            {
                using (bitmap)
                using (var ms = new MemoryStream())
                {
                    bitmap.Save(ms, Drawing.Imaging.ImageFormat.Png);
                    bytes = ms.ToArray();
                }
            }
            if (bytes == null || bytes.Length == 0 || bytes.Length > MaxLanItem) return Task.CompletedTask;

            var hash = HashOf(mime, bytes);
            if (IsOwnHash(hash)) return Task.CompletedTask; // 刚从手机写入的内容，不再发回

            Interlocked.Increment(ref _copySeq);
            var self = EnsureDeviceId();
            var item = new ClipItem(NewId(), mime, bytes, NowMs(), self);
            ClipHistory.Add(item.Id, mime, bytes, null, self, SelfName, item.Ts);
            if (Current is not { } svc || !Features.ClipSyncActive()) return Task.CompletedTask;

            var latest = svc._latest;
            if (latest != null && latest.From == self && HashOf(latest.Mime, latest.Data) == hash) return Task.CompletedTask;
            svc._latest = item;
            svc.AddHistory(item);
            return svc.PublishLocalAsync(item);
        });
    }

    /// <summary>
    /// 是否有手机不在局域网：某台手机写过「不在局域网」标记，且之后没再通过局域网连上。
    /// 按设备逐台判断——一台在家连着、另一台在外面时，仍要经网盘中转给外面那台。
    /// </summary>
    private bool PhoneAway => _awayMarkUtc.Any(kv =>
        kv.Value.UtcDateTime > (_lanContactUtc.TryGetValue(kv.Key, out var t) ? t : DateTime.MinValue));

    /// <summary>这台设备目前是否「不在局域网」（它自己的内容不必再经网盘传回给它）</summary>
    private bool IsAway(string deviceId) =>
        _awayMarkUtc.TryGetValue(deviceId, out var mark) &&
        mark.UtcDateTime > (_lanContactUtc.TryGetValue(deviceId, out var t) ? t : DateTime.MinValue);

    private void TouchLan(string deviceId)
    {
        if (!string.IsNullOrEmpty(deviceId)) _lanContactUtc[deviceId] = DateTime.UtcNow;
    }

    private async Task PublishLocalAsync(ClipItem item)
    {
        NoteClipTs(item.Ts);
        // 局域网和云中转同时发，各设备按 id 去重
        var viaRelay = RelaySendAsync(item);
        var sent = await SendToSessionsAsync(item, excludeDevice: null);
        var relayed = await viaRelay;
        // 有设备不在局域网：经 OneDrive（已登录时）送过去；旧版手机写了「不在局域网」标记的仍走 WebDAV
        // 中转已送达的设备不再经网盘重复传；只为收不到中转的设备（旧版、没填地址）走网盘
        var cloud = CloudReady && OfflineWithoutRelay(relayed);
        if (cloud)
            await CloudPutClipAsync(item);
        if (PhoneAwayWithoutRelay(relayed))
            ScheduleDavPut(item);
        if (sent > 0)
            SetStatus(cloud ? $"已同步到 {sent} 台手机（局域网），其余经 OneDrive" : $"已同步到 {sent} 台手机（局域网）");
        else if (relayed)
            SetStatus("已通过云中转同步");
        else if (!PhoneAwayWithoutRelay(relayed) && !cloud)
            SetStatus("已复制；手机弹出键盘时会通过局域网取回");
    }

    /// <summary>
    /// 把一条内容推给所有在线手机（可排除来源手机），每台都要回执；
    /// 没有回执的连接断开，并把该手机记为不在局域网（之后改走网盘）。返回送达的台数。
    /// </summary>
    private async Task<int> SendToSessionsAsync(ClipItem item, string? excludeDevice)
    {
        var sent = 0;
        foreach (var s in _sessions.Keys)
        {
            if (excludeDevice != null && (s.DeviceId == excludeDevice || s.ConnId == excludeDevice)) continue;
            if (item.Hist && !s.Hist) continue;
            // 必须收到手机回执才算送达：手机切到流量后旧连接可能已死但写入不报错
            var ack = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            s.PendingAcks[item.Id] = ack;
            try
            {
                await SendClipAsync(s, item, _cts.Token);
                await ack.Task.WaitAsync(TimeSpan.FromMilliseconds(2500), _cts.Token);
                sent++;
                Log($"sent via lan {item.Mime} {item.Data.Length}B to {s.PeerName}");
            }
            catch (Exception e)
            {
                Log("lan send failed (" + (e is TimeoutException ? "no ack" : e.GetType().Name) + "), drop session");
                try { s.Client.Dispose(); } catch { }
                // 这台手机刚离开局域网：按「不在局域网」处理，改走网盘
                if (!string.IsNullOrEmpty(s.DeviceId)) _awayMarkUtc[s.DeviceId] = DateTimeOffset.UtcNow;
            }
            finally
            {
                s.PendingAcks.TryRemove(item.Id, out _);
            }
        }
        return sent;
    }

    /// <summary>资源管理器里复制的文件：逐个读出发送（跳过文件夹与超过上限的文件）</summary>
    private static async Task TakeLocalFilesAsync(string[] paths)
    {
        if (Current is { } svc && Features.ClipSyncActive())
        {
            await svc.PublishFilesAsync(paths);
            return;
        }
        // 没开同步：只记进面板历史（记路径，不读内容）
        var self = EnsureDeviceId();
        foreach (var path in paths.Take(MaxFilesPerCopy))
        {
            var fi = new FileInfo(path);
            if (fi.Exists) ClipHistory.Add(NewId(), MimeOfFile(fi.Name), [], fi.FullName, self, SelfName, NowMs());
        }
    }

    private async Task PublishFilesAsync(string[] paths)
    {
        var limit = MaxFilesPerCopy;
        var seq = Interlocked.Increment(ref _copySeq);
        var batch = paths.Length > 1 && limit > 1 ? NewId() : null;
        var skipped = 0;
        var sent = 0;
        var ts = 0L;
        // 手里总留着一个：确定后面没有了才当最后一个发，手机的剪贴板里放它
        ClipItem? held = null;
        foreach (var path in paths.Take(limit))
        {
            try
            {
                var fi = new FileInfo(path);
                // 太大不同步的文件也记进面板历史（只记路径）
                if (fi.Exists && fi.Length > MaxLanItem)
                    ClipHistory.Add(NewId(), MimeOfFile(fi.Name), [], fi.FullName, _deviceId, DeviceName, NowMs());
                if (!fi.Exists || fi.Length == 0 || fi.Length > MaxLanItem)
                {
                    skipped++;
                    continue;
                }
                var bytes = await File.ReadAllBytesAsync(path);
                var hash = HashOf("file", bytes);
                if (IsOwnHash(hash)) continue; // 刚从手机收到的文件，不再发回
                ClipHistory.Add(NewId(), MimeOfFile(fi.Name), [], fi.FullName, _deviceId, DeviceName, NowMs());
                var latest = _latest;
                if (batch == null && latest != null && latest.From == _deviceId && latest.File != null && HashOf("file", latest.Data) == hash) continue;
                ts = Math.Max(NowMs(), ts + 1); // 手机按时间排先后，同一毫秒的要分开
                var item = new ClipItem(NewId(), MimeOfFile(fi.Name), bytes, ts, _deviceId, null, SafeFileName(fi.Name), Batch: batch);
                if (held != null) await SendHeldAsync(held with { Quiet = true });
                held = item;
            }
            catch (Exception e)
            {
                Log("read file failed: " + e.GetType().Name);
                skipped++;
            }
        }
        if (held != null) await SendHeldAsync(held with { Quiet = seq != Volatile.Read(ref _copySeq) });
        var over = Math.Max(0, paths.Length - limit);
        if (over > 0)
            SetStatus(sent > 0
                ? $"选了 {paths.Length} 个文件，同步了前 {sent} 个（上限 {limit} 个，可在「剪贴板」页调整）"
                : "复制的是文件夹或超过 16 MB 的文件，未同步");
        else if (skipped > 0)
            SetStatus(sent > 0
                ? $"已同步 {sent} 个文件；{skipped} 个是文件夹或超过 16 MB，未同步"
                : "复制的是文件夹或超过 16 MB 的文件，未同步");
        return;

        async Task SendHeldAsync(ClipItem item)
        {
            if (!item.Quiet) _latest = item;
            AddHistory(item);
            await PublishLocalAsync(item);
            sent++;
        }
    }

    private static string MimeOfFile(string name) => Path.GetExtension(name).ToLowerInvariant() switch
    {
        ".txt" or ".log" or ".md" => "text/plain",
        ".pdf" => "application/pdf",
        ".zip" => "application/zip",
        ".png" => "image/png",
        ".jpg" or ".jpeg" => "image/jpeg",
        ".gif" => "image/gif",
        ".webp" => "image/webp",
        ".mp3" => "audio/mpeg",
        ".mp4" => "video/mp4",
        ".apk" => "application/vnd.android.package-archive",
        ".doc" => "application/msword",
        ".docx" => "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        ".xls" => "application/vnd.ms-excel",
        ".xlsx" => "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        ".ppt" => "application/vnd.ms-powerpoint",
        ".pptx" => "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        _ => "application/octet-stream"
    };

    /// <summary>只保留文件名本身，去掉路径与非法字符（防止对方构造 ..\ 之类的路径）</summary>
    private static string SafeFileName(string raw)
    {
        var name = raw.Replace('\\', '/');
        name = name[(name.LastIndexOf('/') + 1)..];
        var invalid = Path.GetInvalidFileNameChars();
        name = new string(name.Select(c => invalid.Contains(c) || c < 32 ? '_' : c).ToArray()).Trim().TrimStart('.').TrimEnd('.', ' ');
        if (name.Length > 120) name = name[..120];
        return name.Length == 0 ? "file" : name;
    }

    [System.Runtime.InteropServices.DllImport("shell32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode)]
    private static extern int SHGetKnownFolderPath([System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.LPStruct)] Guid rfid, uint flags, IntPtr token, out string path);

    private static string DownloadsDir()
    {
        try
        {
            if (SHGetKnownFolderPath(new Guid("374DE290-123F-4565-9164-39C4925E467B"), 0, IntPtr.Zero, out var p) == 0 && !string.IsNullOrEmpty(p))
                return p;
        }
        catch
        {
            // 退回用户目录下的 Downloads
        }
        return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads");
    }

    /// <summary>收到的文件存到「下载\Ifboard」；同名且内容相同就复用，否则加 (1)(2)…</summary>
    private static string SaveReceivedFile(string name, byte[] body)
    {
        var dir = Path.Combine(DownloadsDir(), "Ifboard");
        Directory.CreateDirectory(dir);
        var stem = Path.GetFileNameWithoutExtension(name);
        var ext = Path.GetExtension(name);
        for (var i = 0; i < 1000; i++)
        {
            var path = Path.Combine(dir, i == 0 ? name : $"{stem} ({i}){ext}");
            if (File.Exists(path))
            {
                var fi = new FileInfo(path);
                if (fi.Length == body.Length && File.ReadAllBytes(path).AsSpan().SequenceEqual(body)) return path;
                continue;
            }
            File.WriteAllBytes(path, body);
            return path;
        }
        throw new IOException("too many files with the same name");
    }

    private void ApplyRemoteClip(ClipMessage m, string peer, bool viaDav = false, bool viaRelay = false)
    {
        if (!Features.ClipSyncActive()) return;
        var id = m.Str("id");
        var mime = m.Str("mime") ?? "text/plain";
        var body = m.Body;
        if (string.IsNullOrEmpty(id) || body.Length == 0 || body.Length > MaxLanItem) return;
        if (!_seenIds.TryAdd(id, NowMs())) return;
        TrimSeen();
        var hist = m.Op == "hist";
        if (!hist) NoteClipTs(m.Long("ts"));
        _lastRemoteChangeUtc = DateTime.UtcNow;

        // 多设备：电脑当中转站，把这台手机的内容转给其他在线手机（保留原编号、来源与设备名，各设备按编号去重）
        var from = m.Str("from") ?? "";
        var file = m.Str("file") is { } rawName ? SafeFileName(rawName) : null;
        var relay = new ClipItem(id, mime, body, m.Long("ts"), from, DeviceRegistry.NameOf(from) ?? m.Str("name"), file, hist);
        string? savedPath = null;
        if (file != null)
        {
            try { savedPath = SaveReceivedFile(file, body); }
            catch (Exception e)
            {
                Log("save file failed: " + e.GetType().Name);
                SetStatus("收到文件但保存失败：" + e.Message);
            }
        }
        if (!hist) _latest = relay;
        AddHistory(relay);
        if (file == null || savedPath != null)
            ClipHistory.Add(id, mime, file != null ? [] : body, savedPath, from, relay.Name ?? peer, m.Long("ts") > 0 ? m.Long("ts") : NowMs());
        _ = Task.Run(async () =>
        {
            var n = await SendToSessionsAsync(relay, excludeDevice: from);
            if (n > 0) Log($"relayed {mime} {body.Length}B to {n} device(s)");
            // 有手机在外面：经网盘中转。内容本来就来自网盘时，其他手机可直接读原文件，不再重复上传
            // 经局域网或网盘收到的也转进云中转（没设中转的手机发来的内容，iPhone 等也能收到）；已在中转里的不再转
            var relayed = viaRelay || await RelaySendAsync(relay);
            if (!viaDav && PhoneAwayWithoutRelay(relayed)) ScheduleDavPut(relay);
            if (!viaDav && CloudReady && OfflineWithoutRelay(relayed, exclude: from))
                await CloudPutClipAsync(relay);
        });

        if (hist)
        {
            // 手机截图：只进剪贴板面板，不换掉正在用的内容
            Log($"history only {mime} {body.Length}B from {peer}");
            SetStatus($"已收到{peer}的截图，在剪贴板面板里");
            return;
        }

        _ui.BeginInvoke(() =>
        {
            for (var attempt = 0; attempt < 4; attempt++)
            {
                try
                {
                    if (file != null)
                    {
                        if (savedPath == null) return;
                        var list = new System.Collections.Specialized.StringCollection { savedPath };
                        WinForms.Clipboard.SetFileDropList(list);
                    }
                    else if (mime.StartsWith("image/", StringComparison.Ordinal))
                    {
                        SetClipboardImage(mime, body);
                    }
                    else
                    {
                        WinForms.Clipboard.SetText(Encoding.UTF8.GetString(body), WinForms.TextDataFormat.UnicodeText);
                    }
                    MarkOwnWrite(HashOf(file != null ? "file" : mime, body));
                    Log($"applied {mime} {body.Length}B from {peer}");
                    SetStatus(file != null
                        ? $"已收到{peer}的文件 {file}（已存到 下载\\Ifboard）"
                        : $"已收到{peer}的{(mime.StartsWith("image/") ? "图片" : "文字")}");
                    return;
                }
                catch (ExternalException)
                {
                    Thread.Sleep(50);
                }
                catch
                {
                    return;
                }
            }
        });
    }

    // ---------------------------------------------------------------- 剪贴板面板（Alt+V）

    /// <summary>把面板里选中的一条放进本机剪贴板（界面线程调用）；不会再当作新复制发给手机</summary>
    public static bool PutOnClipboard(ClipEntry e)
    {
        for (var attempt = 0; attempt < 4; attempt++)
        {
            try
            {
                if (e.IsFile)
                {
                    if (!File.Exists(e.FilePath)) return false;
                    WinForms.Clipboard.SetFileDropList(new System.Collections.Specialized.StringCollection { e.FilePath! });
                }
                else if (e.IsImage)
                {
                    SetClipboardImage(e.Mime, e.Data);
                }
                else
                {
                    WinForms.Clipboard.SetText(e.Text, WinForms.TextDataFormat.UnicodeText);
                }
                MarkOwnWrite(e.IsFile ? null : HashOf(e.Mime, e.Data));
                return true;
            }
            catch (ExternalException)
            {
                Thread.Sleep(50);
            }
            catch
            {
                return false;
            }
        }
        return false;
    }

    /// <summary>
    /// 手动同步（以防自动同步漏掉）：请在线手机把最近复制的内容重发一遍，同时立即检查网盘中转，
    /// 并把电脑最近的内容再推给在线手机。返回给界面显示的结果。
    /// </summary>
    public async Task<string> SyncNowAsync()
    {
        var online = _sessions.Keys.ToList();
        foreach (var s in online.Where(x => x.Ver >= 2))
        {
            try { await SendAsync(s, SessionMsg(s, "syncreq"), _cts.Token); } catch { }
        }
        if (_latest is { } latest && latest.From == _deviceId)
            await SendToSessionsAsync(latest, excludeDevice: null);
        if (_http != null) await PollDavAsync();
        if (CloudReady) KickCloud();
        var names = online.Select(x => x.PeerName).Distinct().ToList();
        // 只说真的用上了的通道
        var via = new List<string>();
        if (RelayConnected) via.Add("云中转");
        if (CloudReady) via.Add("OneDrive");
        if (_http != null) via.Add("WebDAV");
        var also = string.Join("、", via);
        return names.Count > 0
            ? $"已与 {string.Join("、", names)} 同步" + (also.Length > 0 ? $"，并检查了 {also}" : "")
            : also.Length > 0 ? $"没有手机在同一网络；已检查 {also}" : "没有手机在线";
    }

    // ---------------------------------------------------------------- LAN

    private void StartNetwork()
    {
        StartCloud();
        _tcp = new TcpListener(IPAddress.Any, TcpPort);
        _tcp.Start();
        _ = Task.Run(AcceptLoopAsync);

        try
        {
            _udp = new UdpClient(AddressFamily.InterNetwork);
            _udp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            _udp.Client.Bind(new IPEndPoint(IPAddress.Any, UdpPort));
            foreach (var ip in LocalIPv4())
            {
                try { _udp.JoinMulticastGroup(MulticastGroup, ip); } catch { }
            }
            _ = Task.Run(UdpLoopAsync);
        }
        catch
        {
            // 发现服务失败不影响直连与网盘地址发布
        }

        if (_davReady)
        {
            _http = WebDavService.CreateClipClient(_dav);
            NetworkChange.NetworkAddressChanged += OnNetworkChanged;
            _peerTimer = new Timer(_ => _ = PublishPeerAsync(), null, TimeSpan.FromSeconds(2), TimeSpan.FromHours(6));
            _pollTimer = new Timer(_ => _ = PollDavAsync(), null, TimeSpan.FromSeconds(8), Timeout.InfiniteTimeSpan);
        }
        StartRelay();
        StartCfXfer();
    }

    private async Task AcceptLoopAsync()
    {
        while (!_cts.IsCancellationRequested)
        {
            TcpClient client;
            try { client = await _tcp!.AcceptTcpClientAsync(_cts.Token); }
            catch { return; }
            if (_sessions.Count >= MaxSessions || !AdmitHandshake(client)) { client.Dispose(); continue; }
            _ = Task.Run(() => HandleClientAsync(client));
        }
    }

    private async Task HandleClientAsync(TcpClient client)
    {
        client.NoDelay = true;
        var stream = client.GetStream();
        var ss = new Session
        {
            Client = client,
            Stream = stream,
            SNonce = Convert.ToBase64String(ClipSyncCrypto.RandomBytes(16))
        };
        var ct = _cts.Token;
        var handshaking = true;
        try
        {
            // 握手（含配对码认证与 ECDH）与 hello 交换须在 5 秒内完成；没有同一配对码的设备在这里就被断开
            using var hs = CancellationTokenSource.CreateLinkedTokenSource(ct);
            hs.CancelAfter(TimeSpan.FromSeconds(5));
            ss.Channel = await ServerHandshakeAsync(stream, hs.Token);
            if (ss.Channel == null)
            {
                Log($"lan handshake rejected from {(client.Client.RemoteEndPoint as IPEndPoint)?.Address}");
                return;
            }
            await SendAsync(ss, ClipMessage.Of("hello",
                [new("s", ss.SNonce), new("from", _deviceId), new("name", DeviceName), new("plat", "windows"), new("ver", 2),
                 new("hist", 1), new("pins", PinSync.On ? PinSync.Doc.Digest : null)]), ct);

            // 必须回显本次会话随机数，解密失败直接断开
            var first = await ReadMsgAsync(ss, hs.Token);
            if (first == null || first.Op != "hello" || first.Str("s") != ss.SNonce ||
                string.IsNullOrEmpty(first.Str("c")))
                return;
            ss.CNonce = first.Str("c")!;
            ss.PeerName = first.Str("name") ?? "手机";
            ss.ConnId = first.Str("from") ?? "";
            var host = first.Str("host");
            ss.DeviceId = !string.IsNullOrEmpty(host) && host != ss.ConnId && host.Length <= 32 && host.All(char.IsAsciiLetterOrDigit)
                ? host : ss.ConnId;
            ss.CanXfer = first.Long("xfer") >= 1;
            ss.Ver = (int)first.Long("ver");
            ss.Plat = first.Str("plat") ?? "android";
            ss.Hist = first.Long("hist") >= 1;
            ss.Pins = first.Str("pins");
            // 认证通过：不再占用「未认证握手」名额
            handshaking = false;
            Interlocked.Decrement(ref _pendingHandshakes);
            // 同一台手机的旧连接（切网后半开、还没超时）：直接关掉，免得发内容时先白等它超时
            foreach (var old in _sessions.Keys.Where(o => o.ConnId == ss.ConnId && !string.IsNullOrEmpty(ss.ConnId)).ToList())
            {
                if (!old.Sending && old.Incoming.IsEmpty) try { old.Client.Dispose(); } catch { }
            }
            _sessions[ss] = 0;
            TouchLan(ss.DeviceId);
            DeviceRegistry.Upsert(ss.DeviceId, ss.PeerName, ss.Plat);
            // iOS 键盘以前单独记成一台：并入主 App 后删掉那条
            if (ss.ConnId != ss.DeviceId) DeviceRegistry.Remove(ss.ConnId);
            // 在任一设备上改过名：用改过的名字
            ss.PeerName = DeviceRegistry.NameOf(ss.DeviceId) ?? ss.PeerName;
            Log($"lan session from {(client.Client.RemoteEndPoint as IPEndPoint)?.Address} v{ss.Ver}");
            UpdateIdleStatus();
            OnDevicesChanged();

            // 补发这台设备错过的内容，规则见 ClipBatch.Missed
            var last = first.Str("last");
            var peerFrom = first.Str("from");
            List<ClipItem> pending = [];
            if (Features.ClipSyncActive()) lock (_historyLock)
                pending = ClipBatch.Missed(_history, h => h.Id, h => h.Batch, last, ClipBatch.ParseGot(first.Str("got")));
            if (ss.Pins != null && PinSync.On && ss.Pins != PinSync.Doc.Digest) await SendPinsToAsync(ss, ct);
            foreach (var it in pending.Where(it => it.From != peerFrom && it.From != ss.DeviceId && (!it.Hist || ss.Hist)))
            {
                await SendClipAsync(ss, it, ct);
                await Task.Delay(60, ct); // 让手机逐条写入剪贴板历史
            }

            // 有排队等着发给手机的文件：在后台发（消息循环要继续读手机的回执）
            KickOutbox();

            while (!ct.IsCancellationRequested)
            {
                using var idle = CancellationTokenSource.CreateLinkedTokenSource(ct);
                // 手机打字时每 25 秒、键盘收起时每 90 秒发一次心跳：150 秒没有消息就认定连接已死（例如手机刚切到流量）
                idle.CancelAfter(TimeSpan.FromSeconds(150));
                var m = await ReadMsgAsync(ss, idle.Token);
                if (m == null) break;
                if (m.Str("s") != ss.SNonce || m.Str("c") != ss.CNonce) break;
                TouchLan(ss.DeviceId);
                switch (m.Op)
                {
                    case "clip" or "hist":
                        if (m.Str("id") is { } cid)
                            await SendAsync(ss, SessionMsg(ss, "ack", [new("id", cid)]), ct);
                        ApplyRemoteClip(m, ss.PeerName);
                        break;
                    case "ack":
                        if (m.Str("id") is { } aid && ss.PendingAcks.TryGetValue(aid, out var tcs)) tcs.TrySetResult();
                        break;
                    case "pins":
                        if (PinSync.On && PinDoc.Decode(m.Body) is { } pins)
                        {
                            // 电脑当中转站：转给其他在线手机，并更新云端那份
                            if (PinSync.Merge(pins)) await SendPinsAsync(except: ss);
                            PinSync.Check(TimeSpan.Zero);
                        }
                        break;
                    case "ping":
                        await SendAsync(ss, SessionMsg(ss, "pong"), ct);
                        break;
                    case "bye":
                        return;
                    case "syncreq":
                    {
                        // 手机点了「立即同步」：补发它错过的内容（同握手时的补发）
                        var lastId = m.Str("last");
                        List<ClipItem> missed;
                        lock (_historyLock)
                        {
                            var got = ClipBatch.ParseGot(m.Str("got"));
                            missed = ClipBatch.Missed(_history, h => h.Id, h => h.Batch, lastId, got);
                            // latest：手机点了「同步剪贴板」，把别的设备最近的几条都发给它，由它挑出没收过的
                            if (m.Long("latest") == 1)
                            {
                                var recent = _history.Where(h => !h.Hist && h.From != ss.DeviceId && h.From != ss.ConnId).TakeLast(HistorySize).ToList();
                                missed = _history.Where(h => recent.Contains(h) || (got != null && !h.Hist && missed.Contains(h))).ToList();
                            }
                        }
                        foreach (var it in missed.Where(it => it.From != ss.DeviceId && it.From != ss.ConnId && (!it.Hist || ss.Hist)))
                        {
                            await SendClipAsync(ss, it, ct);
                            await Task.Delay(60, ct);
                        }
                        if (_http != null) _ = Task.Run(PollDavAsync);
                        break;
                    }
                    case "rename":
                        if (m.Str("id") is { Length: > 0 } rid) RenameDevice(rid, m.Str("name"));
                        break;
                    default:
                        await HandleXferAsync(ss, m, ct);
                        break;
                }
            }
        }
        catch
        {
            // 连接断开 / 超时
        }
        finally
        {
            var wasListed = _sessions.TryRemove(ss, out _);
            CleanupXfers(ss);
            try { client.Dispose(); } catch { }
            ss.Channel?.Dispose();
            if (handshaking) Interlocked.Decrement(ref _pendingHandshakes);
            UpdateIdleStatus();
            if (wasListed)
            {
                DeviceRegistry.Touch(ss.DeviceId);
                OnDevicesChanged();
            }
        }
    }

    private async Task UdpLoopAsync()
    {
        var magicQ = "IFBD3"u8.ToArray();
        while (!_cts.IsCancellationRequested && _udp != null)
        {
            UdpReceiveResult r;
            try { r = await _udp.ReceiveAsync(_cts.Token); }
            catch { return; }
            var b = r.Buffer;
            var reply = BuildDiscoveryReply(r.Buffer, magicQ);
            if (reply == null) continue; // 非同一账号的设备：不回应
            try { await _udp.SendAsync(reply, r.RemoteEndPoint, _cts.Token); } catch { }
        }
    }

    /// <summary>请求：IFBD3 + nonce(16) + HMAC(disc,"q"+nonce)[16]；回应：IFBR3 + HMAC(disc,"r"+nonce)[16] + 端口(2)</summary>
    private byte[]? BuildDiscoveryReply(byte[] b, byte[] magicQ)
    {
        if (b.Length != 37 || !b.AsSpan(0, 5).SequenceEqual(magicQ)) return null;
        var nonce = b.AsSpan(5, 16).ToArray();
        var expect = ClipSyncKeys.Hmac(_keys.Disc, Concat("q"u8.ToArray(), nonce));
        if (!CryptographicOperations.FixedTimeEquals(expect.AsSpan(0, 16), b.AsSpan(21, 16))) return null;
        var proof = ClipSyncKeys.Hmac(_keys.Disc, Concat("r"u8.ToArray(), nonce));
        var reply = new byte[5 + 16 + 2];
        "IFBR3"u8.CopyTo(reply);
        Array.Copy(proof, 0, reply, 5, 16);
        BinaryPrimitives.WriteUInt16BigEndian(reply.AsSpan(21), TcpPort);
        return reply;
    }

    private ClipMessage SessionMsg(Session s, string op, IEnumerable<KeyValuePair<string, object?>>? extra = null, byte[]? body = null)
    {
        var fields = new List<KeyValuePair<string, object?>> { new("s", s.SNonce), new("c", s.CNonce) };
        if (extra != null) fields.AddRange(extra);
        return ClipMessage.Of(op, fields, body);
    }

    private Task SendClipAsync(Session s, ClipItem item, CancellationToken ct) =>
        SendAsync(s, SessionMsg(s, item.Op,
            ItemHead(item),
            item.Data), ct);

    private Task SendPinsToAsync(Session s, CancellationToken ct) =>
        SendAsync(s, SessionMsg(s, "pins", body: PinSync.Doc.Encode()), ct);

    /// <summary>把固定条目发给在线的手机</summary>
    internal async Task SendPinsAsync(object? except)
    {
        foreach (var s in _sessions.Keys.Where(s => s.Pins != null && !ReferenceEquals(s, except)))
        {
            try { await SendPinsToAsync(s, _cts.Token); }
            catch (Exception e) { Log("pins send failed " + e.GetType().Name); }
        }
    }

    private async Task SendAsync(Session s, ClipMessage m, CancellationToken ct)
    {
        var plain = m.Encode();
        await s.WriteLock.WaitAsync(ct);
        try
        {
            // 计数器 nonce：加密必须和写入在同一把锁里，保证帧序与计数器一致
            var sealedData = s.Channel!.Seal(plain);
            var len = new byte[4];
            BinaryPrimitives.WriteInt32BigEndian(len, sealedData.Length);
            await s.Stream.WriteAsync(len, ct);
            await s.Stream.WriteAsync(sealedData, ct);
            await s.Stream.FlushAsync(ct);
        }
        finally
        {
            s.WriteLock.Release();
        }
    }

    private async Task<ClipMessage?> ReadMsgAsync(Session ss, CancellationToken ct)
    {
        var len = new byte[4];
        if (!await ReadExactAsync(ss.Stream, len, ct)) return null;
        var n = BinaryPrimitives.ReadInt32BigEndian(len);
        if (n < 16 || n > MaxFrame) return null;
        var buf = new byte[n];
        if (!await ReadExactAsync(ss.Stream, buf, ct)) return null;
        var plain = ss.Channel!.Open(buf);
        return plain == null ? null : ClipMessage.Decode(plain);
    }

    // ---------------------------------------------------------------- handshake & rate limiting

    /// <summary>同时进行中的未认证握手上限；单个地址每分钟最多发起的连接数</summary>
    private const int MaxPendingHandshakes = 16;
    private const int MaxConnectsPerIpPerMinute = 30;
    private int _pendingHandshakes;
    private readonly ConcurrentDictionary<IPAddress, (DateTime Window, int Count)> _connectRate = new();

    private bool AdmitHandshake(TcpClient client)
    {
        var ip = (client.Client.RemoteEndPoint as IPEndPoint)?.Address;
        if (ip != null)
        {
            var now = DateTime.UtcNow;
            var e = _connectRate.AddOrUpdate(ip, _ => (now, 1),
                (_, old) => now - old.Window > TimeSpan.FromMinutes(1) ? (now, 1) : (old.Window, old.Count + 1));
            if (e.Count > MaxConnectsPerIpPerMinute) return false;
            if (_connectRate.Count > 1024)
                foreach (var kv in _connectRate.Where(kv => now - kv.Value.Window > TimeSpan.FromMinutes(1)).ToList())
                    _connectRate.TryRemove(kv.Key, out _);
        }
        if (Interlocked.Increment(ref _pendingHandshakes) > MaxPendingHandshakes)
        {
            Interlocked.Decrement(ref _pendingHandshakes);
            return false;
        }
        return true;
    }

    private static async Task WriteFrameAsync(Stream s, byte[] b, CancellationToken ct)
    {
        var len = new byte[4];
        BinaryPrimitives.WriteInt32BigEndian(len, b.Length);
        await s.WriteAsync(len, ct);
        await s.WriteAsync(b, ct);
        await s.FlushAsync(ct);
    }

    private static async Task<byte[]?> ReadFrameAsync(Stream s, int expectLen, CancellationToken ct)
    {
        var len = new byte[4];
        if (!await ReadExactAsync(s, len, ct)) return null;
        if (BinaryPrimitives.ReadInt32BigEndian(len) != expectLen) return null;
        var buf = new byte[expectLen];
        return await ReadExactAsync(s, buf, ct) ? buf : null;
    }

    /// <summary>服务端握手（格式见 <see cref="ClipHandshake"/>）；对方没有同一配对码时返回 null</summary>
    private async Task<SecureChannel?> ServerHandshakeAsync(Stream stream, CancellationToken ct)
    {
        using var ec = ClipHandshake.NewKey();
        var a = new byte[ClipHandshake.ALen];
        ClipHandshake.MagicS.CopyTo(a, 0);
        ClipHandshake.EncodePub(ec).CopyTo(a, 4);
        RandomNumberGenerator.Fill(a.AsSpan(4 + ClipHandshake.PubLen, 16));
        await WriteFrameAsync(stream, a, ct);

        var b = await ReadFrameAsync(stream, ClipHandshake.BLen, ct);
        if (b == null || !b.AsSpan(0, 4).SequenceEqual(ClipHandshake.MagicC)) return null;
        var bPrefix = b[..(ClipHandshake.BLen - 32)];
        var expect = ClipHandshake.MacC(_keys.Auth, a, bPrefix);
        if (!CryptographicOperations.FixedTimeEquals(expect, b.AsSpan(ClipHandshake.BLen - 32))) return null;

        byte[] z;
        try { z = ClipHandshake.Agree(ec, b[4..(4 + ClipHandshake.PubLen)]); }
        catch (CryptographicException) { return null; }

        var k = new byte[ClipHandshake.KLen];
        ClipHandshake.MagicK.CopyTo(k, 0);
        ClipHandshake.MacS(_keys.Auth, a, b).CopyTo(k, 4);
        await WriteFrameAsync(stream, k, ct);

        var (c2s, s2c) = ClipHandshake.SessionKeys(_keys.Auth, z, a, b);
        CryptographicOperations.ZeroMemory(z);
        var ch = new SecureChannel(sendKey: s2c, recvKey: c2s);
        CryptographicOperations.ZeroMemory(c2s);
        CryptographicOperations.ZeroMemory(s2c);
        return ch;
    }

    private static async Task<bool> ReadExactAsync(Stream s, byte[] buf, CancellationToken ct)
    {
        var off = 0;
        while (off < buf.Length)
        {
            var r = await s.ReadAsync(buf.AsMemory(off), ct);
            if (r <= 0) return false;
            off += r;
        }
        return true;
    }

    // ---------------------------------------------------------------- WebDAV

    private string PeerFileName => $"peer-{_deviceId}.dat";
    private string ClipFileName => $"clip-{_deviceId}.dat";

    private string? _lastPublishedIps;
    private DateTime _lastPublishUtc = DateTime.MinValue;
    private static readonly TimeSpan PeerMinInterval = TimeSpan.FromMinutes(2);
    private static readonly TimeSpan PeerRefresh = TimeSpan.FromHours(6);

    /// <summary>网络变化（Tailscale 重连等会频繁触发）：等 20 秒稳定后再看地址有没有真的变</summary>
    /// <summary>超过网盘上限的图片：逐步降低尺寸与 JPEG 质量，直到不超过上限</summary>
    private static ClipItem? ShrinkImageForDav(ClipItem item)
    {
        try
        {
            using var src = Drawing.Image.FromStream(new MemoryStream(item.Data));
            var jpeg = Drawing.Imaging.ImageCodecInfo.GetImageEncoders().First(c => c.FormatID == Drawing.Imaging.ImageFormat.Jpeg.Guid);
            foreach (var (scale, quality) in new[] { (1.0, 90L), (1.0, 80L), (0.75, 80L), (0.5, 80L), (0.35, 75L) })
            {
                var w = Math.Max(1, (int)(src.Width * scale));
                var h = Math.Max(1, (int)(src.Height * scale));
                using var bmp = new Drawing.Bitmap(w, h);
                using (var g = Drawing.Graphics.FromImage(bmp))
                {
                    g.InterpolationMode = Drawing.Drawing2D.InterpolationMode.HighQualityBicubic;
                    g.DrawImage(src, 0, 0, w, h);
                }
                using var ms = new MemoryStream();
                using var ep = new Drawing.Imaging.EncoderParameters(1);
                ep.Param[0] = new Drawing.Imaging.EncoderParameter(Drawing.Imaging.Encoder.Quality, quality);
                bmp.Save(ms, jpeg, ep);
                if (ms.Length <= MaxDavItem)
                    return item with { Mime = "image/jpeg", Data = ms.ToArray() };
            }
        }
        catch
        {
            // 解码失败：按原样处理
        }
        return null;
    }

    private void OnNetworkChanged(object? sender, EventArgs e) =>
        _peerTimer?.Change(TimeSpan.FromSeconds(20), PeerRefresh);

    /// <summary>把本机局域网地址加密写进网盘，供在另一层路由器后面、收不到广播的手机直连</summary>
    private async Task PublishPeerAsync()
    {
        if (_http == null || _cts.IsCancellationRequested) return;
        try
        {
            var ips = string.Join(",", LocalIPv4().Select(i => i.ToString()).Distinct().OrderBy(x => x, StringComparer.Ordinal));
            if (ips.Length == 0) return;
            var now = DateTime.UtcNow;
            // 地址没变且发布还不到 6 小时：不重复写网盘
            if (ips == _lastPublishedIps && now - _lastPublishUtc < PeerRefresh) return;
            // 地址变了但离上次发布不到 2 分钟（网络抖动）：延到 2 分钟后再发，合并连续变化
            if (now - _lastPublishUtc < PeerMinInterval)
            {
                _peerTimer?.Change(_lastPublishUtc + PeerMinInterval - now, PeerRefresh);
                return;
            }
            var msg = ClipMessage.Of("peer",
                [new("ips", ips), new("port", TcpPort), new("from", _deviceId), new("name", DeviceName), new("ts", NowMs())]);
            await _davLock.WaitAsync(_cts.Token);
            string written;
            try { written = await WebDavService.ClipPutWithLockFallbackAsync(_http, _dav, PeerFileName, ClipSyncCrypto.Seal(_keys.Enc, msg.Encode()), _cts.Token); }
            finally { _davLock.Release(); }
            _lastPublishedIps = ips;
            _lastPublishUtc = DateTime.UtcNow;
            Log($"peer published ({ips.Split(',').Length} addr) -> {written}");
        }
        catch (Exception e)
        {
            Log("peer publish failed " + Err(e));
            // 开机时网络可能还没就绪：1 分钟后重试，而不是等 6 小时
            if (!_cts.IsCancellationRequested)
                try { _peerTimer?.Change(TimeSpan.FromMinutes(1), TimeSpan.FromHours(6)); } catch { }
        }
    }

    private void ScheduleDavPut(ClipItem item)
    {
        if (_http == null) return;
        if (item.Data.Length > MaxDavItem && item.File == null && item.Mime.StartsWith("image/", StringComparison.Ordinal))
            item = ShrinkImageForDav(item) ?? item;
        if (item.Data.Length > MaxDavItem)
        {
            Log($"dav put skipped: {item.Mime} {item.Data.Length}B over limit");
            SetStatus("手机不在局域网，内容超过 20 MB，未经 WebDAV 同步");
            return;
        }
        _davPutCts?.Cancel();
        var cts = CancellationTokenSource.CreateLinkedTokenSource(_cts.Token);
        _davPutCts = cts;
        _ = Task.Run(async () =>
        {
            try
            {
                await Task.Delay(1500, cts.Token); // 连续复制只上传最后一次
                // 网盘里放最近几条（从旧到新），在外面的设备能补收错过的内容
                List<ClipItem> recent;
                lock (_historyLock) recent = _history.Where(h => h.Id != item.Id).ToList();
                recent.Add(item);
                var cutoff = NowMs() - (long)CatchUpWindow.TotalMilliseconds;
                recent = recent.Where(h => h.Ts >= cutoff || h.Id == item.Id).ToList();
                while (recent.Count > 1 && recent.Sum(h => h.Data.Length) > MaxDavItem) recent.RemoveAt(0);
                var msg = ClipMessage.Of("batch", [new("ts", NowMs()), new("from", _deviceId), new("n", recent.Count)],
                    ClipMessage.EncodeBatch(recent.Select(h => ClipMessage.Of(h.Op,
                        ItemHead(h),
                        h.Data))));
                await _davLock.WaitAsync(cts.Token);
                try { await WebDavService.ClipPutWithLockFallbackAsync(_http, _dav, ClipFileName, ClipSyncCrypto.Seal(_keys.Enc, msg.Encode()), cts.Token); }
                finally { _davLock.Release(); }
                SetStatus("已通过 WebDAV 同步（手机不在局域网）");
                Log($"dav put {item.Mime} {item.Data.Length}B");
            }
            catch (Exception e) when (e is not OperationCanceledException)
            {
                Log("dav put failed " + Err(e));
            }
            catch
            {
                // 取消或网络失败
            }
        });
    }

    /// <summary>没有手机在线时轮询网盘：最近有变化 20 秒一次，否则 60 秒一次</summary>
    private async Task PollDavAsync()
    {
        if (_http == null || _cts.IsCancellationRequested) return;
        try
        {
            // 即使有局域网连接也照常检查：手机切网后旧连接可能看似还在，内容已改走网盘
            // 只开着文件传输时没有剪贴板内容要取，不碰网盘
            if (Features.ClipSyncActive())
            {
                var list = await WebDavService.ClipListAsync(_http, _dav, _cts.Token);
                var wasAway = PhoneAway;
                foreach (var (name, modified, size) in list)
                {
                    if (name.StartsWith("away-", StringComparison.Ordinal))
                    {
                        // away-<设备号>.dat 或网盘锁备用名 away-<设备号>-2.dat
                        var dev = name["away-".Length..];
                        dev = dev.EndsWith(".dat", StringComparison.Ordinal) ? dev[..^4] : dev;
                        var dash = dev.IndexOf('-');
                        if (dash > 0) dev = dev[..dash];
                        if (!_awayMarkUtc.TryGetValue(dev, out var old) || modified > old) _awayMarkUtc[dev] = modified;
                        continue;
                    }
                    if (!name.StartsWith("clip-", StringComparison.Ordinal) ||
                        name.StartsWith($"clip-{_deviceId}", StringComparison.Ordinal)) continue;
                    if (size > MaxDavItem + 1024) continue;
                    if (_davSeen.TryGetValue(name, out var seen) && modified <= seen) continue;
                    var first = !_davSeen.ContainsKey(name);
                    _davSeen[name] = modified;
                    var bytes = await WebDavService.ClipGetAsync(_http, _dav, name, _cts.Token);
                    var plain = bytes == null ? null : ClipSyncCrypto.Open(_keys.Enc, bytes);
                    var m = plain == null ? null : ClipMessage.Decode(plain);
                    if (m == null) continue;
                    // 兼容旧格式（单条 clip）与新格式（batch：最近几条，从旧到新）
                    var items = m.Op == "batch" ? ClipMessage.DecodeBatch(m.Body) : m.Op is "clip" or "hist" ? [m] : [];
                    foreach (var it in items.Where(x => x.Op is "clip" or "hist"))
                    {
                        // 只补收 30 分钟内的内容，避免把很久以前的复制写进剪贴板
                        if (NowMs() - it.Long("ts") > (long)CatchUpWindow.TotalMilliseconds) continue;
                        ApplyRemoteClip(it, (it.Str("name") ?? "手机") + "（WebDAV）", viaDav: true);
                        await Task.Delay(80, _cts.Token);
                    }
                }
                // 有手机刚离开局域网：把最新内容（电脑或其他手机复制的）补传一份到网盘，外面的手机也能取到
                if (!wasAway && PhoneAway && _latest is { } latest && !IsAway(latest.From))
                    ScheduleDavPut(latest);
            }
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            Log("dav poll failed " + Err(e));
        }
        finally
        {
            if (!_cts.IsCancellationRequested)
            {
                var recent = DateTime.UtcNow - _lastRemoteChangeUtc < RemoteFreshWindow || PhoneAway;
                try { _pollTimer?.Change(TimeSpan.FromSeconds(recent ? 20 : 60), Timeout.InfiniteTimeSpan); } catch { }
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private static IEnumerable<IPAddress> LocalIPv4()
    {
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up) continue;
            if (ni.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;
            foreach (var ua in ni.GetIPProperties().UnicastAddresses)
            {
                if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                var b = ua.Address.GetAddressBytes();
                if (b[0] == 169 && b[1] == 254) continue; // 链路本地地址
                yield return ua.Address;
            }
        }
    }

    private void TrimSeen()
    {
        if (_seenIds.Count < 512) return;
        foreach (var kv in _seenIds.OrderBy(k => k.Value).Take(256)) _seenIds.TryRemove(kv.Key, out _);
    }

    private static string HashOf(string mime, byte[] data) =>
        Convert.ToHexString(SHA256.HashData(Concat(Encoding.UTF8.GetBytes(mime + "\n"), data)));

    private static byte[] Concat(byte[] a, byte[] b)
    {
        var r = new byte[a.Length + b.Length];
        a.CopyTo(r, 0);
        b.CopyTo(r, a.Length);
        return r;
    }

    private static string NewId() => Convert.ToHexString(RandomNumberGenerator.GetBytes(8)).ToLowerInvariant();

    private static long NowMs() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
}
