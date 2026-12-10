using System.Collections.Concurrent;
using System.Collections.ObjectModel;
using System.ComponentModel;
using System.IO;
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// Alt+V 呼出的全设备剪贴板面板（类似 Win+V）：本机与各手机复制的内容按时间列出，
/// 点一下（或 Enter）就放进剪贴板并粘贴到原来的窗口；顶部「立即同步」以防自动同步漏掉。
/// 启动后预创建并复用同一实例，数据增量刷新，图片缩略图后台异步解码并缓存。
/// </summary>
public partial class ClipPanelWindow : Window
{
    public sealed class Row : INotifyPropertyChanged
    {
        private ClipEntry _entry = null!;
        private string _preview = "";
        private BitmapImage? _thumb;
        private string _meta = "";

        public required string Key { get; init; }

        public required ClipEntry Entry
        {
            get => _entry;
            set => _entry = value;
        }

        public string Preview
        {
            get => _preview;
            set
            {
                if (_preview == value) return;
                _preview = value;
                OnPropertyChanged();
            }
        }

        public BitmapImage? Thumb
        {
            get => _thumb;
            set
            {
                if (ReferenceEquals(_thumb, value)) return;
                _thumb = value;
                OnPropertyChanged();
                OnPropertyChanged(nameof(TextVisibility));
                OnPropertyChanged(nameof(ImageVisibility));
            }
        }

        public string Meta
        {
            get => _meta;
            set
            {
                if (_meta == value) return;
                _meta = value;
                OnPropertyChanged();
            }
        }

        public Visibility TextVisibility => _thumb == null ? Visibility.Visible : Visibility.Collapsed;
        public Visibility ImageVisibility => _thumb != null ? Visibility.Visible : Visibility.Collapsed;

        public event PropertyChangedEventHandler? PropertyChanged;

        private void OnPropertyChanged([CallerMemberName] string? name = null) =>
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    }

    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern bool BringWindowToTop(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern bool AllowSetForegroundWindow(int dwProcessId);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);
    [DllImport("user32.dll")] private static extern bool AttachThreadInput(uint idAttach, uint idAttachTo, bool fAttach);
    [DllImport("kernel32.dll")] private static extern uint GetCurrentThreadId();
    [DllImport("user32.dll")] private static extern bool GetCursorPos(out POINT p);
    [DllImport("user32.dll")] private static extern uint SendInput(uint n, INPUT[] inputs, int size);
    [DllImport("user32.dll")] private static extern IntPtr MonitorFromPoint(POINT pt, uint flags);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern bool GetMonitorInfo(IntPtr hMon, ref MONITORINFO mi);
    [DllImport("shcore.dll")] private static extern int GetDpiForMonitor(IntPtr hmonitor, int dpiType, out uint dpiX, out uint dpiY);
    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int x, int y, int cx, int cy, uint uFlags);

    [StructLayout(LayoutKind.Sequential)] private struct POINT { public int X, Y; }
    [StructLayout(LayoutKind.Sequential)] private struct RECT { public int L, T, R, B; }
    [StructLayout(LayoutKind.Sequential)]
    private struct MONITORINFO { public int cbSize; public RECT Monitor, Work; public uint Flags; }
    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT { public uint type; public KEYBDINPUT ki; public long pad; }
    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT { public ushort wVk, wScan; public uint dwFlags, time; public IntPtr extra; }

    private static readonly IntPtr HwndTopMost = new(-1);
    private const uint SwpNoSize = 0x0001;
    private const uint SwpNoActivate = 0x0010;
    private const int AsfwAny = -1;
    /// <summary>刚呼出后的短暂保护期，避免 Alt 键释放或焦点切换瞬态抖动误触发失焦收起</summary>
    private const long ActivationGraceMs = 150;

    private readonly ObservableCollection<Row> _rows = new();
    private readonly ConcurrentDictionary<string, BitmapImage?> _thumbCache = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<string, byte> _thumbDecoding = new(StringComparer.Ordinal);

    private IntPtr _target;
    private bool _prewarmed;
    private bool _isShown;
    private bool _closing;
    private bool _suppressDeactivate;
    private bool _suppressSearchRefresh;
    private bool _historyDirty = true;
    private int _historyRefreshQueued;
    private int _animGen;
    private long _shownTick;

    /// <summary>仅在程序退出时由 App 置位，平时拦截关闭以复用同一窗口实例</summary>
    public bool AllowClose { get; set; }

    /// <summary>面板逻辑上是否处于展开状态（淡出动画期间视为已收起，便于快速连按立刻重新打开）</summary>
    public bool IsPanelShown => _isShown;

    public ClipPanelWindow()
    {
        InitializeComponent();
        List.ItemsSource = _rows;
        ClipHistory.Changed += OnHistoryChanged;
        ClipboardSyncService.StatusChanged += OnStatus;
        Deactivated += OnWindowDeactivated;
        Closing += (_, e) =>
        {
            if (AllowClose) return;
            e.Cancel = true;
            HideImmediate();
        };
        PreviewKeyDown += (_, e) =>
        {
            if (e.Key == Key.Escape)
            {
                HidePanel();
                e.Handled = true;
            }
            else if (e.Key == Key.Tab)
            {
                MoveSelection(Keyboard.Modifiers.HasFlag(ModifierKeys.Shift) ? -1 : 1);
                e.Handled = true;
            }
        };
    }

    /// <summary>
    /// 启动后在屏幕外全透明预热 HWND、样式模板与阴影管线，不抢占前台焦点。
    /// 让首次按下 Alt+V 时可以直接复用已热身的窗口，避免冷启动卡顿或失焦。
    /// </summary>
    public void Prewarm()
    {
        if (_prewarmed || _isShown) return;
        _prewarmed = true;
        _suppressDeactivate = true;
        try
        {
            var prevOpacity = Opacity;
            ShowActivated = false;
            Opacity = 0;
            Left = -32000;
            Top = -32000;
            Root.Opacity = 0;
            Show();
            UpdateLayout();
            Hide();
            Opacity = prevOpacity;
        }
        catch
        {
            // 预热失败不影响后续按需显示
        }
        finally
        {
            _suppressDeactivate = false;
        }
    }

    /// <summary>在鼠标附近弹出；记住当前前台窗口，选中后粘贴回去</summary>
    public void ShowAtCursor()
    {
        var selfHwnd = new WindowInteropHelper(this).EnsureHandle();
        var fg = GetForegroundWindow();
        if (fg != IntPtr.Zero && fg != selfHwnd)
            _target = fg;

        _animGen++;
        _closing = false;
        _isShown = true;
        _suppressDeactivate = true;
        _shownTick = Environment.TickCount64;

        try
        {
            // 1. 先静默清空搜索框并增量刷新数据（避免 SearchBox.TextChanged 触发二次刷新）
            var hadQuery = !string.IsNullOrEmpty(SearchBox.Text);
            if (hadQuery)
            {
                _suppressSearchRefresh = true;
                SearchBox.Text = "";
                _suppressSearchRefresh = false;
            }
            if (_historyDirty || hadQuery)
            {
                RefreshIncremental(updateRelativeTime: true);
                _historyDirty = false;
            }
            else
            {
                // 历史无变化且未过滤：只原地更新相对时间文本，零结构重建
                foreach (var r in _rows)
                    r.Meta = BuildMeta(r.Entry);
            }
            ApplyStatusText(ClipboardSyncService.Status);

            // 2. 清除旧动画并在不可见状态下计算目标屏幕坐标与布局，防止在旧位置闪现一帧
            StopAnimations();
            Root.Opacity = 0;
            RootShift.Y = -6;

            PositionNearCursor(selfHwnd);
            UpdateLayout();

            // 3. 一次性呈现并抢占前台焦点
            if (!IsVisible)
            {
                ShowActivated = true;
                Show();
            }

            FocusWindowReliably(selfHwnd);
            Animate(show: true);

            // 4. 将键盘焦点落到列表首项（支持方向键 / Tab / Enter）
            FocusSelectedItem();
            Dispatcher.BeginInvoke(() =>
            {
                if (!_isShown) return;
                if (GetForegroundWindow() != selfHwnd)
                    FocusWindowReliably(selfHwnd);
                FocusSelectedItem();
            }, DispatcherPriority.Input);
        }
        finally
        {
            _suppressDeactivate = false;
        }
    }

    /// <summary>收起（带轻量淡出动画）；再按一次 Alt+V 也走这里</summary>
    public void HidePanel()
    {
        if (!_isShown && (!IsVisible || _closing)) return;
        _isShown = false;
        if (!IsVisible) return;
        if (_closing) return;

        _closing = true;
        var gen = ++_animGen;
        Animate(show: false, () =>
        {
            if (gen != _animGen) return;
            _closing = false;
            if (!_isShown && IsVisible)
            {
                Root.Opacity = 0;
                Hide();
            }
        });
    }

    /// <summary>立即收起（无淡出延迟），用于粘贴或关闭拦截</summary>
    private void HideImmediate()
    {
        _animGen++;
        _isShown = false;
        _closing = false;
        StopAnimations();
        Root.Opacity = 0;
        RootShift.Y = 0;
        if (IsVisible) Hide();
    }

    private void OnWindowDeactivated(object? sender, EventArgs e)
    {
        if (_suppressDeactivate || !_isShown) return;

        // 刚呼出后的短暂保护期：避免 Alt 键抬起或原窗口消息抖动把面板刚打开就关掉
        var elapsed = Environment.TickCount64 - _shownTick;
        if (elapsed < ActivationGraceMs)
        {
            var selfHwnd = new WindowInteropHelper(this).Handle;
            Dispatcher.BeginInvoke(() =>
            {
                if (!_isShown || _suppressDeactivate) return;
                if (selfHwnd != IntPtr.Zero && GetForegroundWindow() != selfHwnd)
                {
                    // 再尝试夺回一次焦点；若仍失败且已过保护期则允许自然收起
                    if (Environment.TickCount64 - _shownTick < ActivationGraceMs)
                    {
                        FocusWindowReliably(selfHwnd);
                        FocusSelectedItem();
                    }
                }
            }, DispatcherPriority.Input);
            return;
        }

        HidePanel();
    }

    private void PositionNearCursor(IntPtr hwnd)
    {
        if (!GetCursorPos(out var pt)) return;

        var hMon = MonitorFromPoint(pt, 2);
        var mi = new MONITORINFO { cbSize = Marshal.SizeOf<MONITORINFO>() };
        if (!GetMonitorInfo(hMon, ref mi)) return;

        var (scaleX, scaleY) = GetMonitorDpiScale(hMon);
        var wPx = Width * scaleX;
        var hPx = Height * scaleY;

        var xPx = Math.Min(Math.Max(pt.X - 20, mi.Work.L), mi.Work.R - wPx);
        var yPx = pt.Y + 12 + hPx > mi.Work.B ? pt.Y - hPx - 12 : pt.Y + 12;
        yPx = Math.Max(yPx, mi.Work.T);

        var dipLeft = xPx / scaleX;
        var dipTop = yPx / scaleY;
        Left = dipLeft;
        Top = dipTop;

        // 同步通过 Win32 预先把底层窗口移到目标物理位置，避免 Show() 时先在旧坐标闪现一帧
        if (hwnd != IntPtr.Zero)
            SetWindowPos(hwnd, HwndTopMost, (int)Math.Round(xPx), (int)Math.Round(yPx), 0, 0, SwpNoSize | SwpNoActivate);
    }

    private (double ScaleX, double ScaleY) GetMonitorDpiScale(IntPtr hMon)
    {
        try
        {
            if (hMon != IntPtr.Zero && GetDpiForMonitor(hMon, 0, out var dpiX, out var dpiY) == 0 && dpiX > 0 && dpiY > 0)
                return (dpiX / 96.0, dpiY / 96.0);
        }
        catch
        {
            // 非 Windows 8.1+ 或无 shcore 时回退 WPF DPI
        }

        try
        {
            var dpi = System.Windows.Media.VisualTreeHelper.GetDpi(this);
            return (Math.Max(1.0, dpi.DpiScaleX), Math.Max(1.0, dpi.DpiScaleY));
        }
        catch
        {
            return (1.0, 1.0);
        }
    }

    private void FocusWindowReliably(IntPtr hwnd)
    {
        if (hwnd == IntPtr.Zero) return;

        AllowSetForegroundWindow(AsfwAny);
        var currentThread = GetCurrentThreadId();
        var foregroundHwnd = GetForegroundWindow();
        var foregroundThread = foregroundHwnd != IntPtr.Zero && foregroundHwnd != hwnd
            ? GetWindowThreadProcessId(foregroundHwnd, out _)
            : 0;

        if (foregroundThread != 0 && foregroundThread != currentThread)
        {
            var attached = AttachThreadInput(currentThread, foregroundThread, true);
            try
            {
                BringWindowToTop(hwnd);
                SetForegroundWindow(hwnd);
            }
            finally
            {
                if (attached) AttachThreadInput(currentThread, foregroundThread, false);
            }
        }
        else
        {
            BringWindowToTop(hwnd);
            SetForegroundWindow(hwnd);
        }

        Topmost = true;
        Activate();
    }

    private void FocusSelectedItem()
    {
        if (_rows.Count == 0)
        {
            SearchBox.Focus();
            return;
        }
        if (List.SelectedIndex < 0 || List.SelectedIndex >= _rows.Count)
            List.SelectedIndex = 0;

        List.ScrollIntoView(_rows[List.SelectedIndex]);
        List.Focus();
        if (List.ItemContainerGenerator.ContainerFromIndex(List.SelectedIndex) is ListBoxItem item)
            item.Focus();
    }

    private void StopAnimations()
    {
        Root.BeginAnimation(OpacityProperty, null);
        RootShift.BeginAnimation(System.Windows.Media.TranslateTransform.YProperty, null);
    }

    /// <summary>轻量淡入 + 轻微位移（不做 Scale 缩放，避免分层窗口反复重光栅化阴影）</summary>
    private void Animate(bool show, Action? done = null)
    {
        StopAnimations();
        var ease = new CubicEase { EasingMode = show ? EasingMode.EaseOut : EasingMode.EaseIn };
        var dur = TimeSpan.FromMilliseconds(show ? 110 : 80);
        var fade = new DoubleAnimation(show ? 0 : Root.Opacity, show ? 1 : 0, dur)
        {
            EasingFunction = ease,
            FillBehavior = FillBehavior.HoldEnd
        };
        if (done != null) fade.Completed += (_, _) => done();
        Root.BeginAnimation(OpacityProperty, fade);

        var shift = new DoubleAnimation(show ? -6 : RootShift.Y, show ? 0 : -4, dur)
        {
            EasingFunction = ease,
            FillBehavior = FillBehavior.HoldEnd
        };
        RootShift.BeginAnimation(System.Windows.Media.TranslateTransform.YProperty, shift);
    }

    /// <summary>Tab / Shift+Tab：在条目间循环切换</summary>
    private void MoveSelection(int delta)
    {
        var n = _rows.Count;
        if (n == 0) return;
        var i = List.SelectedIndex < 0 ? (delta > 0 ? 0 : n - 1) : ((List.SelectedIndex + delta) % n + n) % n;
        List.SelectedIndex = i;
        List.ScrollIntoView(_rows[i]);
        if (List.ItemContainerGenerator.ContainerFromIndex(i) is ListBoxItem item)
        {
            item.Focus();
        }
        else
        {
            Dispatcher.BeginInvoke(() =>
            {
                if (_isShown && List.ItemContainerGenerator.ContainerFromIndex(i) is ListBoxItem deferred)
                    deferred.Focus();
            }, DispatcherPriority.Loaded);
        }
    }

    private void OnStatus(string s) => Dispatcher.BeginInvoke(() => ApplyStatusText(s));

    private void ApplyStatusText(string s)
    {
        var svc = ClipboardSyncService.Current;
        StatusText.Text = svc == null ? "剪贴板同步未开启（只记录本机复制）" : s;
        SyncButton.IsEnabled = svc != null;
    }

    private void OnHistoryChanged()
    {
        _historyDirty = true;
        if (!_isShown) return;

        // 合并同一批次的连续历史变更（如云同步连续入队多条），只刷新一次 UI
        if (Interlocked.Exchange(ref _historyRefreshQueued, 1) == 1) return;
        Dispatcher.BeginInvoke(() =>
        {
            Interlocked.Exchange(ref _historyRefreshQueued, 0);
            if (!_isShown) return;
            RefreshIncremental(updateRelativeTime: true);
            _historyDirty = false;
        }, DispatcherPriority.Background);
    }

    /// <summary>
    /// 增量更新 ObservableCollection：复用已有 Row 对象与虚拟化容器，图片缩略图异步后台解码并缓存。
    /// </summary>
    private void RefreshIncremental(bool updateRelativeTime = false)
    {
        var q = SearchBox.Text.Trim();
        var snapshot = ClipHistory.Snapshot();
        var filtered = new List<ClipEntry>(snapshot.Count);
        var aliveHashes = new HashSet<string>(StringComparer.Ordinal);

        foreach (var e in snapshot)
        {
            if (!string.IsNullOrEmpty(e.Hash))
                aliveHashes.Add(e.Hash);

            if (q.Length > 0)
            {
                var hay = e.IsText ? e.Text : e.IsFile ? Path.GetFileName(e.FilePath!) : "图片";
                if (!hay.Contains(q, StringComparison.OrdinalIgnoreCase) &&
                    !e.FromName.Contains(q, StringComparison.OrdinalIgnoreCase))
                {
                    continue;
                }
            }
            filtered.Add(e);
        }

        // 清理已从历史中淘汰的缩略图缓存，避免内存持续增长
        if (_thumbCache.Count > aliveHashes.Count + 8)
        {
            foreach (var key in _thumbCache.Keys)
            {
                if (!aliveHashes.Contains(key))
                    _thumbCache.TryRemove(key, out _);
            }
        }

        var selectedKey = (List.SelectedItem as Row)?.Key;
        var existingByKey = new Dictionary<string, Row>(_rows.Count, StringComparer.Ordinal);
        foreach (var row in _rows)
            existingByKey[row.Key] = row;

        var targetKeys = new HashSet<string>(filtered.Count, StringComparer.Ordinal);
        foreach (var e in filtered)
            targetKeys.Add(RowKeyOf(e));

        // 1. 移除不再匹配/已删除的项
        for (var i = _rows.Count - 1; i >= 0; i--)
        {
            if (!targetKeys.Contains(_rows[i].Key))
                _rows.RemoveAt(i);
        }

        // 2. 按目标顺序增量插入、移动或就地更新属性
        for (var targetIdx = 0; targetIdx < filtered.Count; targetIdx++)
        {
            var e = filtered[targetIdx];
            var key = RowKeyOf(e);
            var preview = e.IsImage && !_thumbCache.ContainsKey(key) ? "正在加载图片预览…" : BuildPreview(e);
            var meta = BuildMeta(e);

            if (existingByKey.TryGetValue(key, out var row))
            {
                var curIdx = _rows.IndexOf(row);
                if (curIdx >= 0 && curIdx != targetIdx)
                    _rows.Move(curIdx, targetIdx);

                row.Entry = e;
                row.Preview = preview;
                if (updateRelativeTime || row.Meta != meta)
                    row.Meta = meta;

                if (e.IsImage && row.Thumb == null)
                    BindOrDecodeThumb(row, e);
            }
            else
            {
                var newRow = new Row
                {
                    Key = key,
                    Entry = e,
                    Preview = preview,
                    Meta = meta
                };
                if (e.IsImage)
                    BindOrDecodeThumb(newRow, e);
                _rows.Insert(targetIdx, newRow);
            }
        }

        EmptyHint.Visibility = _rows.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

        // 3. 尽量保持原选中条目；若不存在则选中第一条
        if (_rows.Count == 0)
        {
            List.SelectedIndex = -1;
        }
        else if (selectedKey != null)
        {
            var idx = -1;
            for (var i = 0; i < _rows.Count; i++)
            {
                if (_rows[i].Key == selectedKey) { idx = i; break; }
            }
            List.SelectedIndex = idx >= 0 ? idx : 0;
        }
        else if (List.SelectedIndex < 0 || List.SelectedIndex >= _rows.Count)
        {
            List.SelectedIndex = 0;
        }
    }

    private void BindOrDecodeThumb(Row row, ClipEntry e)
    {
        var cacheKey = string.IsNullOrEmpty(e.Hash) ? e.Id : e.Hash;
        if (_thumbCache.TryGetValue(cacheKey, out var cached))
        {
            row.Thumb = cached;
            if (cached == null) row.Preview = "[图片]";
            return;
        }

        // 先显示轻量占位文字，缩略图放到后台线程解码并 Freeze，绝不阻塞 UI 线程
        row.Preview = "正在加载图片预览…";
        if (!_thumbDecoding.TryAdd(cacheKey, 0)) return;

        var bytes = e.Data;
        _ = Task.Run(() =>
        {
            var img = DecodeThumbOffThread(bytes);
            _thumbCache[cacheKey] = img;
            _thumbDecoding.TryRemove(cacheKey, out _);

            Dispatcher.BeginInvoke(() =>
            {
                foreach (var r in _rows)
                {
                    var rk = string.IsNullOrEmpty(r.Entry.Hash) ? r.Entry.Id : r.Entry.Hash;
                    if (rk != cacheKey) continue;
                    r.Thumb = img;
                    if (img == null) r.Preview = "[图片]";
                }
            }, DispatcherPriority.Background);
        });
    }

    private static string RowKeyOf(ClipEntry e) => !string.IsNullOrEmpty(e.Hash) ? e.Hash : e.Id;

    private static string BuildPreview(ClipEntry e) =>
        e.IsText ? Shorten(e.Text) : e.IsFile ? "📄 " + Path.GetFileName(e.FilePath!) : "";

    private static string BuildMeta(ClipEntry e) =>
        (e.Pinned ? "📌 " : "") + e.FromName + " · " + Ago(e.Ts);

    private static string Shorten(string t)
    {
        t = t.Replace("\r\n", "\n").Trim();
        return t.Length > 300 ? t[..300] + "…" : t;
    }

    private static BitmapImage? DecodeThumbOffThread(byte[] data)
    {
        try
        {
            using var ms = new MemoryStream(data);
            var img = new BitmapImage();
            img.BeginInit();
            img.CacheOption = BitmapCacheOption.OnLoad;
            img.DecodePixelHeight = 120;
            img.StreamSource = ms;
            img.EndInit();
            img.Freeze();
            return img;
        }
        catch
        {
            return null;
        }
    }

    private static string Ago(long ms)
    {
        var d = DateTimeOffset.UtcNow - DateTimeOffset.FromUnixTimeMilliseconds(ms);
        if (d.TotalMinutes < 1) return "刚刚";
        if (d.TotalHours < 1) return $"{(int)d.TotalMinutes} 分钟前";
        if (d.TotalDays < 1) return $"{(int)d.TotalHours} 小时前";
        return DateTimeOffset.FromUnixTimeMilliseconds(ms).LocalDateTime.ToString("M月d日 HH:mm");
    }

    // ---------------------------------------------------------------- actions

    private async void Use(Row? r)
    {
        if (r == null) return;
        if (!ClipboardSyncService.PutOnClipboard(r.Entry))
        {
            StatusText.Text = r.Entry.IsFile ? "文件已不存在" : "写入剪贴板失败，请重试";
            return;
        }
        ClipHistory.Touch(r.Entry);
        _suppressDeactivate = true;
        // 粘贴时立即收起（不等动画），尽快把焦点还给原窗口
        HideImmediate();
        _suppressDeactivate = false;
        if (_target == IntPtr.Zero) return;
        SetForegroundWindow(_target);
        await Task.Delay(90);
        SendCtrlV();
    }

    private static void SendCtrlV()
    {
        const ushort VK_CONTROL = 0x11, VK_V = 0x56, VK_MENU = 0x12;
        const uint KEYUP = 0x0002;
        var inputs = new[]
        {
            // 先松开 Alt（用 Alt+V 呼出后可能还按着），再 Ctrl+V
            Key(VK_MENU, KEYUP), Key(VK_CONTROL, 0), Key(VK_V, 0), Key(VK_V, KEYUP), Key(VK_CONTROL, KEYUP)
        };
        SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>());

        static INPUT Key(ushort vk, uint flags) => new() { type = 1, ki = new KEYBDINPUT { wVk = vk, dwFlags = flags } };
    }

    private void List_MouseLeftButtonUp(object sender, MouseButtonEventArgs e)
    {
        if ((e.OriginalSource as FrameworkElement)?.DataContext is Row r) Use(r);
    }

    private void List_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        var r = List.SelectedItem as Row;
        switch (e.Key)
        {
            case Key.Enter:
                Use(r);
                e.Handled = true;
                break;
            case Key.Delete when r != null:
                var prevIdx = List.SelectedIndex;
                ClipHistory.Remove(r.Entry);
                RefreshIncremental();
                if (_rows.Count > 0)
                {
                    List.SelectedIndex = Math.Min(prevIdx, _rows.Count - 1);
                    FocusSelectedItem();
                }
                e.Handled = true;
                break;
            default:
                // 直接打字：跳到搜索框
                if (e.Key is >= Key.A and <= Key.Z or >= Key.D0 and <= Key.D9 && Keyboard.Modifiers == ModifierKeys.None)
                    SearchBox.Focus();
                break;
        }
    }

    protected override void OnMouseRightButtonUp(MouseButtonEventArgs e)
    {
        base.OnMouseRightButtonUp(e);
        if ((e.OriginalSource as FrameworkElement)?.DataContext is not Row r) return;
        var menu = new ContextMenu();
        var pin = new MenuItem { Header = r.Entry.Pinned ? "取消置顶" : "置顶" };
        pin.Click += (_, _) => { ClipHistory.TogglePin(r.Entry); RefreshIncremental(); };
        var del = new MenuItem { Header = "删除" };
        del.Click += (_, _) => { ClipHistory.Remove(r.Entry); RefreshIncremental(); };
        var clear = new MenuItem { Header = "清空（保留置顶）" };
        clear.Click += (_, _) => { ClipHistory.ClearUnpinned(); RefreshIncremental(); };
        menu.Items.Add(pin);
        menu.Items.Add(del);
        menu.Items.Add(new Separator());
        menu.Items.Add(clear);
        _suppressDeactivate = true; // 打开右键菜单时面板会失去焦点，不要因此隐藏
        menu.Closed += (_, _) => { _suppressDeactivate = false; if (_isShown) Activate(); };
        menu.IsOpen = true;
        e.Handled = true;
    }

    private void SearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (_suppressSearchRefresh) return;
        RefreshIncremental();
    }

    private void SearchBox_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Down && _rows.Count > 0)
        {
            List.SelectedIndex = 0;
            FocusSelectedItem();
            e.Handled = true;
        }
        else if (e.Key == Key.Enter)
        {
            Use(List.SelectedItem as Row ?? (_rows.Count > 0 ? _rows[0] : null));
            e.Handled = true;
        }
    }

    private async void SyncButton_Click(object sender, RoutedEventArgs e)
    {
        if (ClipboardSyncService.Current is not { } svc) return;
        SyncButton.IsEnabled = false;
        StatusText.Text = "正在同步…";
        try
        {
            // 网络同步完全放在后台线程执行，新条目回来后通过 ClipHistory.Changed 自动增量刷新
            var msg = await Task.Run(() => svc.SyncNowAsync());
            StatusText.Text = msg;
        }
        catch (Exception ex)
        {
            StatusText.Text = "同步失败：" + ex.Message;
        }
        finally
        {
            SyncButton.IsEnabled = ClipboardSyncService.Current != null;
        }
    }
}
