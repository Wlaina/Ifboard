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
/// 点一下（或 Enter）就放进剪贴板并粘贴到原来的窗口；固定的条目单独放一块（位置可以选，没有固定的就不占地方）。
/// 面板不抢焦点（和 Win+V 一样），光标一直留在原来的窗口里：便笺、悬浮窗这类会把焦点抢回去的程序也不会把它关掉。
/// 方向键、Enter、Esc 等在面板打开期间登记成系统热键；只有搜索时才临时拿焦点。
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
            set
            {
                _entry = value;
                OnPropertyChanged(nameof(PinLabel));
                OnPropertyChanged(nameof(OnceVisibility));
            }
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

        public string PinLabel => _entry.Pinned ? "取消固定" : "固定";
        public Visibility OnceVisibility => CanPasteOnce(_entry) ? Visibility.Visible : Visibility.Collapsed;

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
    [DllImport("user32.dll")] private static extern bool GetWindowRect(IntPtr hWnd, out RECT r);
    [DllImport("user32.dll")] private static extern IntPtr MonitorFromWindow(IntPtr hWnd, uint flags);
    [DllImport("user32.dll")] private static extern uint SendInput(uint n, INPUT[] inputs, int size);
    [DllImport("user32.dll")] private static extern IntPtr MonitorFromPoint(POINT pt, uint flags);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern bool GetMonitorInfo(IntPtr hMon, ref MONITORINFO mi);
    [DllImport("shcore.dll")] private static extern int GetDpiForMonitor(IntPtr hmonitor, int dpiType, out uint dpiX, out uint dpiY);
    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int x, int y, int cx, int cy, uint uFlags);

    [DllImport("user32.dll")] private static extern bool RegisterHotKey(IntPtr hWnd, int id, uint mods, uint vk);
    [DllImport("user32.dll")] private static extern bool UnregisterHotKey(IntPtr hWnd, int id);
    [DllImport("user32.dll")] private static extern short GetAsyncKeyState(int vk);
    [DllImport("user32.dll")] private static extern IntPtr WindowFromPoint(POINT p);
    [DllImport("user32.dll")] private static extern IntPtr GetAncestor(IntPtr hWnd, uint flags);
    [DllImport("user32.dll", EntryPoint = "GetWindowLongPtrW")] private static extern IntPtr GetWindowLongPtr(IntPtr hWnd, int index);
    [DllImport("user32.dll", EntryPoint = "SetWindowLongPtrW")] private static extern IntPtr SetWindowLongPtr(IntPtr hWnd, int index, IntPtr value);
    [DllImport("user32.dll")] private static extern bool RegisterRawInputDevices(RAWINPUTDEVICE[] devices, uint n, uint size);
    [DllImport("user32.dll")] private static extern uint GetRawInputData(IntPtr h, uint command, byte[] data, ref uint size, uint headerSize);
    private delegate void WinEventProc(IntPtr hook, uint ev, IntPtr hwnd, int obj, int child, uint thread, uint time);
    [DllImport("user32.dll")] private static extern IntPtr SetWinEventHook(uint min, uint max, IntPtr mod, WinEventProc proc, uint pid, uint tid, uint flags);
    [DllImport("user32.dll")] private static extern bool UnhookWinEvent(IntPtr hook);

    [StructLayout(LayoutKind.Sequential)]
    private struct RAWINPUTDEVICE { public ushort UsagePage, Usage; public uint Flags; public IntPtr Target; }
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
    private const uint SwpNoMove = 0x0002;
    private const int AsfwAny = -1;
    private const int VkTab = 0x09, VkReturn = 0x0D, VkMenu = 0x12, VkEscape = 0x1B, VkPageUp = 0x21, VkPageDown = 0x22,
        VkLeft = 0x25, VkUp = 0x26, VkRight = 0x27, VkDown = 0x28, VkDelete = 0x2E;
    private const uint ModShift = 0x4;
    /// <summary>热键编号 = 基数 + 虚拟键码；带 Shift 的另用一段</summary>
    private const int HotkeyBase = 0x1000, HotkeyShiftBase = 0x2000;

    private readonly ObservableCollection<Row> _rows = new();
    private readonly ObservableCollection<Row> _pins = new();
    private readonly ConcurrentDictionary<string, BitmapImage?> _thumbCache = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<string, byte> _thumbDecoding = new(StringComparer.Ordinal);

    private IntPtr _hwnd;
    private IntPtr _target;
    private uint _targetPid;
    private bool _prewarmed;
    private bool _isShown;
    private bool _closing;
    private bool _searching;
    private bool _onPins;
    private string _spot = ClipPanelLayout.Cursor, _place = ClipPanelLayout.Right, _size = ClipPanelLayout.Standard;
    private bool _hasPins;
    private bool _laidOut;
    /// <summary>打开后还没动过选中项：这时来了新内容，选中跟到最新的那条</summary>
    private bool _moved;
    private bool _suppressSearchRefresh;
    private bool _pasting;
    private int _historyRefreshQueued;
    private int _animGen;
    private readonly List<int> _hotkeys = new();
    private IntPtr _fgHook;
    private WinEventProc? _fgProc;
    private readonly DispatcherTimer _fgTimer;
    private readonly DispatcherTimer _clearTimer;

    /// <summary>仅在程序退出时由 App 置位，平时拦截关闭以复用同一窗口实例</summary>
    public bool AllowClose { get; set; }

    /// <summary>面板逻辑上是否处于展开状态（淡出动画期间视为已收起，便于快速连按立刻重新打开）</summary>
    public bool IsPanelShown => _isShown;

    public ClipPanelWindow()
    {
        InitializeComponent();
        List.ItemsSource = _rows;
        PinList.ItemsSource = _pins;
        // 前台切换常有一闪而过的中间状态，稳定下来再判断
        _fgTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(120) };
        _fgTimer.Tick += (_, _) => { _fgTimer.Stop(); CheckForeground(); };
        _clearTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(3) };
        _clearTimer.Tick += (_, _) => ResetClearButton();
        Deactivated += OnWindowDeactivated;
        ClipHistory.Changed += OnHistoryChanged;
        ClipboardSyncService.StatusChanged += OnStatus;
        Closed += (_, _) =>
        {
            ClipHistory.Changed -= OnHistoryChanged;
            ClipboardSyncService.StatusChanged -= OnStatus;
        };
        Closing += (_, e) =>
        {
            if (AllowClose) return;
            e.Cancel = true;
            HideImmediate();
        };
        // 只有搜索时面板才有焦点；输入法正在组字时按键是 ImeProcessed，不会进到这里
        PreviewKeyDown += (_, e) =>
        {
            var vk = KeyInterop.VirtualKeyFromKey(e.Key);
            if (vk is VkEscape or VkReturn or VkUp or VkDown or VkPageUp or VkPageDown or VkTab)
            {
                OnKey(vk, Keyboard.Modifiers.HasFlag(ModifierKeys.Shift));
                e.Handled = true;
            }
        };
    }

    protected override void OnSourceInitialized(EventArgs e)
    {
        base.OnSourceInitialized(e);
        _hwnd = new WindowInteropHelper(this).Handle;
        HwndSource.FromHwnd(_hwnd)?.AddHook(WndProc);
        SetNoActivate(true);
    }

    private void SetNoActivate(bool on)
    {
        const int GWL_EXSTYLE = -20;
        const long WS_EX_NOACTIVATE = 0x08000000, WS_EX_TOOLWINDOW = 0x80;
        var style = GetWindowLongPtr(_hwnd, GWL_EXSTYLE).ToInt64() | WS_EX_TOOLWINDOW;
        SetWindowLongPtr(_hwnd, GWL_EXSTYLE, new IntPtr(on ? style | WS_EX_NOACTIVATE : style & ~WS_EX_NOACTIVATE));
    }

    private IntPtr WndProc(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        const int WM_MOUSEACTIVATE = 0x21, WM_INPUT = 0xFF, WM_HOTKEY = 0x312, MA_NOACTIVATE = 3;
        switch (msg)
        {
            case WM_MOUSEACTIVATE when !_searching:
                handled = true;
                return new IntPtr(MA_NOACTIVATE);
            case WM_HOTKEY:
                handled = true;
                var id = wParam.ToInt32();
                // 正在粘贴时热键还占着一会儿，只为了吞掉没松开的 Enter
                if (_isShown && !_pasting)
                    OnKey(id >= HotkeyShiftBase ? id - HotkeyShiftBase : id - HotkeyBase, id >= HotkeyShiftBase);
                break;
            case WM_INPUT:
                if (_isShown && IsMouseDown(lParam) && !IsCursorOnPanel()) HidePanel();
                break;
        }
        return IntPtr.Zero;
    }

    // ---------------------------------------------------------------- 键盘

    private void OnKey(int vk, bool shift)
    {
        switch (vk)
        {
            case VkEscape: HidePanel(); break;
            case VkReturn: Use(SelectedRow(), once: shift); break;
            case VkUp: MoveSelection(-1); break;
            case VkDown: MoveSelection(1); break;
            case VkPageUp: MoveSelection(-5); break;
            case VkPageDown: MoveSelection(5); break;
            case VkTab: SwitchColumn(!_onPins); break;
            case VkLeft: SwitchColumn(ClipPanelLayout.Sideways(_place, _onPins, rightKey: false)); break;
            case VkRight: SwitchColumn(ClipPanelLayout.Sideways(_place, _onPins, rightKey: true)); break;
            case VkDelete: DeleteRow(SelectedRow()); break;
            default: BeginSearch(vk); break;
        }
    }

    private void RegisterKeys()
    {
        if (_hotkeys.Count > 0) return;
        void Reg(int vk, bool shift = false)
        {
            var id = (shift ? HotkeyShiftBase : HotkeyBase) + vk;
            if (RegisterHotKey(_hwnd, id, shift ? ModShift : 0, (uint)vk)) _hotkeys.Add(id);
        }
        foreach (var vk in new[] { VkEscape, VkReturn, VkUp, VkDown, VkPageUp, VkPageDown, VkTab, VkLeft, VkRight, VkDelete }) Reg(vk);
        Reg(VkTab, shift: true);
        Reg(VkReturn, shift: true);
        for (var vk = (int)'A'; vk <= 'Z'; vk++) Reg(vk);
        for (var vk = (int)'0'; vk <= '9'; vk++) Reg(vk);
    }

    private void UnregisterKeys()
    {
        foreach (var id in _hotkeys) UnregisterHotKey(_hwnd, id);
        _hotkeys.Clear();
    }

    /// <summary>开始搜索：临时把焦点拿到搜索框，再把刚才按的那个键补进去（这样中文也能打）</summary>
    private void BeginSearch(int vk = 0)
    {
        if (_searching || !_isShown) return;
        _searching = true;
        UnregisterKeys();
        SetNoActivate(false);
        FocusWindowReliably(_hwnd);
        if (GetForegroundWindow() != _hwnd)
        {
            EndSearch();
            return;
        }
        SearchBox.Focus();
        SearchBox.CaretIndex = SearchBox.Text.Length;
        if (vk != 0) SendKeys((ushort)vk);
        // 文本框拿到焦点后，系统的输入组件会改掉本进程的鼠标监听（每个进程只有一份），等它忙完再登记一次
        Dispatcher.BeginInvoke(() => { if (_isShown) WatchMouse(); }, DispatcherPriority.Background);
    }

    /// <summary>搜索时点了别处：失去焦点的那一刻鼠标还按着，且不在面板上</summary>
    private void OnWindowDeactivated(object? sender, EventArgs e)
    {
        if (_isShown && _searching && (GetAsyncKeyState(1) < 0 || GetAsyncKeyState(2) < 0) && !IsCursorOnPanel()) HidePanel();
    }

    /// <summary>不再占着焦点，回到用热键操作</summary>
    private void EndSearch()
    {
        _searching = false;
        SetNoActivate(true);
        if (!_isShown) return;
        RegisterKeys();
        WatchMouse();
    }

    private void SearchBox_PreviewMouseDown(object sender, MouseButtonEventArgs e) => BeginSearch();

    // ---------------------------------------------------------------- 什么时候该收起

    private void StartWatching()
    {
        const uint EVENT_SYSTEM_FOREGROUND = 3;
        WatchMouse();
        if (_fgHook != IntPtr.Zero) return;
        _fgProc ??= (_, _, _, _, _, _, _) => { _fgTimer.Stop(); _fgTimer.Start(); };
        _fgHook = SetWinEventHook(EVENT_SYSTEM_FOREGROUND, EVENT_SYSTEM_FOREGROUND, IntPtr.Zero, _fgProc, 0, 0, 0);
    }

    private void WatchMouse()
    {
        const uint RIDEV_INPUTSINK = 0x100;
        RegisterRawInputDevices([new RAWINPUTDEVICE { UsagePage = 1, Usage = 2, Flags = RIDEV_INPUTSINK, Target = _hwnd }], 1, (uint)Marshal.SizeOf<RAWINPUTDEVICE>());
    }

    private void StopWatching()
    {
        const uint RIDEV_REMOVE = 0x1;
        RegisterRawInputDevices([new RAWINPUTDEVICE { UsagePage = 1, Usage = 2, Flags = RIDEV_REMOVE }], 1, (uint)Marshal.SizeOf<RAWINPUTDEVICE>());
        _fgTimer.Stop();
        if (_fgHook == IntPtr.Zero) return;
        UnhookWinEvent(_fgHook);
        _fgHook = IntPtr.Zero;
    }

    private static bool IsMouseDown(IntPtr rawInput)
    {
        const uint RID_INPUT = 0x10000003;
        const int LeftRightMiddleDown = 0x1 | 0x4 | 0x10;
        var header = (uint)(8 + IntPtr.Size * 2);
        var data = new byte[64];
        var size = (uint)data.Length;
        var read = GetRawInputData(rawInput, RID_INPUT, data, ref size, header);
        return read != uint.MaxValue && read >= header + 6 && (BitConverter.ToUInt16(data, (int)header + 4) & LeftRightMiddleDown) != 0;
    }

    private bool IsCursorOnPanel() => GetCursorPos(out var pt) && GetAncestor(WindowFromPoint(pt), 2) == _hwnd;

    /// <summary>切到别的程序就收起；原来那个程序自己把焦点拿回去不算</summary>
    private void CheckForeground()
    {
        if (!_isShown) return;
        var fg = GetForegroundWindow();
        if (fg == IntPtr.Zero || fg == _hwnd) return;
        GetWindowThreadProcessId(fg, out var pid);
        if (pid != _targetPid) HidePanel();
        else if (_searching) EndSearch();
    }

    /// <summary>
    /// 启动后在屏幕外全透明预热 HWND、样式模板与阴影管线，不抢占前台焦点。
    /// 让首次按下 Alt+V 时可以直接复用已热身的窗口，避免冷启动卡顿或失焦。
    /// </summary>
    public void Prewarm()
    {
        if (_prewarmed || _isShown) return;
        _prewarmed = true;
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
    }

    /// <summary>在鼠标旁或设好的位置弹出；记住当前前台窗口，选中后粘贴回去</summary>
    public void ShowPanel()
    {
        if (!Features.ClipboardEnabled()) return;
        new WindowInteropHelper(this).EnsureHandle();
        var fg = GetForegroundWindow();
        if (fg != IntPtr.Zero && fg != _hwnd)
        {
            _target = fg;
            GetWindowThreadProcessId(fg, out _targetPid);
        }

        _animGen++;
        _closing = false;
        _isShown = true;
        _searching = false;
        _pasting = false;
        _moved = false;
        _onPins = false;

        // 1. 每次都从头开始：清空搜索，回到最新的那一条
        _suppressSearchRefresh = true;
        SearchBox.Text = "";
        _suppressSearchRefresh = false;
        ResetClearButton();
        var settings = AppSettingsService.Load();
        _spot = ClipPanelLayout.Spot(settings.ClipPanelSpot);
        _place = ClipPanelLayout.Place(settings.ClipPinPlace);
        _size = ClipPanelLayout.Size(settings.ClipPanelSize);
        _laidOut = false;
        RefreshIncremental(updateRelativeTime: true);
        ApplyStatusText(ClipboardSyncService.Status);

        // 2. 在不可见状态下计算目标屏幕坐标与布局，防止在旧位置闪现一帧
        StopAnimations();
        Root.Opacity = 0;
        RootShift.Y = -6;
        PositionPanel(_hwnd);
        UpdateLayout();

        // 3. 显示但不激活，键盘焦点留在原窗口
        if (!IsVisible)
        {
            ShowActivated = false;
            Show();
        }
        SetNoActivate(true);
        SetWindowPos(_hwnd, HwndTopMost, 0, 0, 0, 0, SwpNoSize | SwpNoMove | SwpNoActivate);
        StartWatching();
        // 原窗口是管理员权限时，系统不把方向键、Enter 这类热键送给普通程序，只好自己拿焦点（反正也替不了它粘贴）
        if (Elevation.BlocksInput(_targetPid)) BeginSearch();
        else RegisterKeys();
        ScrollToTop(List);
        ScrollToTop(PinList);
        Animate(show: true);
        Theme.RenderGuard.Watch(this);
    }

    private static void ScrollToTop(ListBox list)
    {
        list.ApplyTemplate();
        list.UpdateLayout();
        FindScrollViewer(list)?.ScrollToTop();
    }

    private static ScrollViewer? FindScrollViewer(DependencyObject o)
    {
        if (o is ScrollViewer v) return v;
        for (var i = 0; i < System.Windows.Media.VisualTreeHelper.GetChildrenCount(o); i++)
            if (FindScrollViewer(System.Windows.Media.VisualTreeHelper.GetChild(o, i)) is { } found) return found;
        return null;
    }

    /// <summary>收起（带轻量淡出动画）；再按一次 Alt+V 也走这里</summary>
    public void HidePanel()
    {
        if (!_isShown && (!IsVisible || _closing)) return;
        StopInput();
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

    /// <summary>放掉键盘热键和鼠标、前台监听；搜索时拿走的焦点还给原窗口</summary>
    private void StopInput()
    {
        _isShown = false;
        UnregisterKeys();
        StopWatching();
        if (_searching && GetForegroundWindow() == _hwnd && _target != IntPtr.Zero) SetForegroundWindow(_target);
        _searching = false;
    }

    /// <summary>立即收起（无淡出延迟），用于粘贴或关闭拦截</summary>
    private void HideImmediate()
    {
        _animGen++;
        StopInput();
        _closing = false;
        StopAnimations();
        Root.Opacity = 0;
        RootShift.Y = 0;
        if (IsVisible) Hide();
    }

    private void PositionPanel(IntPtr hwnd)
    {
        GetCursorPos(out var pt); // 读不到鼠标位置就当在左上角，大小还是要设好

        var hMon = MonitorFromPoint(pt, 2);
        var mi = new MONITORINFO { cbSize = Marshal.SizeOf<MONITORINFO>() };
        if (!GetMonitorInfo(hMon, ref mi)) return;

        var (scaleX, scaleY) = GetMonitorDpiScale(hMon);
        // 屏幕小或缩放大时跟着缩，不超出可用区域
        SetSize(mi, scaleX, scaleY);
        var wPx = Width * scaleX;
        var hPx = Height * scaleY;

        var (xPx, yPx) = ClipPanelLayout.Origin(_spot, (mi.Work.L, mi.Work.T, mi.Work.R, mi.Work.B), wPx, hPx, pt.X, pt.Y);

        if (hwnd == IntPtr.Zero)
        {
            Left = xPx / scaleX;
            Top = yPx / scaleY;
            return;
        }
        // 直接按物理像素摆放，避免 Show() 时先在旧坐标闪现一帧。摆两次：
        // 第一次把窗口移到另一块缩放不同的屏幕时，系统会按新缩放改它的大小和位置，第二次再放回算好的位置
        for (var i = 0; i < 2; i++)
            SetWindowPos(hwnd, HwndTopMost, (int)Math.Round(xPx), (int)Math.Round(yPx), 0, 0, SwpNoSize | SwpNoActivate);
    }

    private void SetSize(MONITORINFO mi, double scaleX, double scaleY)
    {
        var (w, h) = ClipPanelLayout.WindowSize(_place, _size, _hasPins);
        Width = Math.Min(w, (mi.Work.R - mi.Work.L) / scaleX - 16);
        Height = Math.Min(h, (mi.Work.B - mi.Work.T) / scaleY - 16);
        PinPane.MaxHeight = ClipPanelLayout.SideBySide(_place) ? double.PositiveInfinity : Height * 0.42;
    }

    /// <summary>面板开着时固定了第一条、或取消了最后一条：宽度跟着变；放在固定位置的重新对齐，鼠标旁的靠近屏幕边时往里挪</summary>
    private void ResizeInPlace()
    {
        var hMon = MonitorFromWindow(_hwnd, 2);
        var mi = new MONITORINFO { cbSize = Marshal.SizeOf<MONITORINFO>() };
        if (!GetMonitorInfo(hMon, ref mi)) return;
        var (scaleX, scaleY) = GetMonitorDpiScale(hMon);
        SetSize(mi, scaleX, scaleY);
        if (!GetWindowRect(_hwnd, out var r)) return;
        var work = ((double)mi.Work.L, (double)mi.Work.T, (double)mi.Work.R, (double)mi.Work.B);
        var (w, h) = (Width * scaleX, Height * scaleY);
        // 在鼠标旁弹出的不能跟着鼠标跑：保持现在的左上角，只在超出屏幕时往里挪
        var (x, y) = _spot == ClipPanelLayout.Cursor
            ? (Math.Max(mi.Work.L, Math.Min(r.L, mi.Work.R - w)), r.T)
            : ClipPanelLayout.Origin(_spot, work, w, h, 0, 0);
        SetWindowPos(_hwnd, HwndTopMost, (int)Math.Round(x), (int)Math.Round(y), 0, 0, SwpNoSize | SwpNoActivate);
    }

    private void ApplyLayout(bool hasPins)
    {
        if (_laidOut && hasPins == _hasPins) return;
        var live = _laidOut && _isShown && IsVisible;
        _laidOut = true;
        _hasPins = hasPins;
        var side = ClipPanelLayout.SideBySide(_place);
        var pinsFirst = _place is ClipPanelLayout.Left or ClipPanelLayout.Top;
        Body.ColumnDefinitions.Clear();
        Body.RowDefinitions.Clear();
        PinPane.Visibility = hasPins ? Visibility.Visible : Visibility.Collapsed;
        var star = new GridLength(1, GridUnitType.Star);
        var gap = new GridLength(hasPins ? ClipPanelLayout.Gap : 0);
        // 并排时固定专区宽度不变，上下排时有几条占几条，最多四成多高
        var pin = !hasPins ? new GridLength(0) : side ? new GridLength(ClipPanelLayout.PinWidth) : GridLength.Auto;
        foreach (var len in pinsFirst ? new[] { pin, gap, star } : new[] { star, gap, pin })
        {
            if (side) Body.ColumnDefinitions.Add(new ColumnDefinition { Width = len });
            else Body.RowDefinitions.Add(new RowDefinition { Height = len });
        }
        var (recentAt, pinAt) = pinsFirst ? (2, 0) : (0, 2);
        Grid.SetColumn(RecentPane, side ? recentAt : 0);
        Grid.SetColumn(PinPane, side ? pinAt : 0);
        Grid.SetRow(RecentPane, side ? 0 : recentAt);
        Grid.SetRow(PinPane, side ? 0 : pinAt);
        var wide = hasPins && side;
        SearchColumn.Width = new GridLength(wide ? 260 : _size == ClipPanelLayout.Small ? 130 : 180);
        KeyHint.Text = wide
            ? "Enter 粘贴 · Shift+Enter 粘贴并删除 · ↑↓ 选择 · ←→ 在最近和固定之间切换 · Delete 删除 · 右键固定 · Esc 关闭"
            : hasPins ? "Enter 粘贴 · Shift+Enter 粘贴并删除 · ↑↓ 选择 · Tab 切换到固定 · Delete 删除 · 右键固定"
            : "Enter 粘贴 · Shift+Enter 粘贴并删除 · ↑↓ 选择 · Delete 删除 · 右键固定 · Esc 关闭";
        if (live) ResizeInPlace();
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

    private (ListBox Box, ObservableCollection<Row> Rows) Current => _onPins ? (PinList, _pins) : (List, _rows);

    private Row? SelectedRow() => Current.Box.SelectedItem as Row;

    private void Select(int index)
    {
        var (box, rows) = Current;
        (_onPins ? List : PinList).SelectedIndex = -1;
        if (rows.Count == 0) return;
        box.SelectedIndex = Math.Clamp(index, 0, rows.Count - 1);
        box.ScrollIntoView(rows[box.SelectedIndex]);
    }

    private void MoveSelection(int delta)
    {
        _moved = true;
        (_onPins, var index) = ClipPanelLayout.Step(_place, _onPins, Current.Box.SelectedIndex, delta, _rows.Count, _pins.Count);
        Select(index);
    }

    /// <summary>在「最近」和「固定」两栏之间切换；另一栏是空的就留在原地</summary>
    private void SwitchColumn(bool pins)
    {
        if (pins == _onPins || (pins ? _pins : _rows).Count == 0) return;
        _moved = true;
        _onPins = pins;
        Select(0);
    }

    private void OnStatus(string s) => Dispatcher.BeginInvoke(() => ApplyStatusText(s));

    private void ApplyStatusText(string s)
    {
        var settings = AppSettingsService.Load();
        var showSync = Features.ClipPanelSyncButtonVisible(settings);
        SyncButton.Visibility = showSync ? Visibility.Visible : Visibility.Collapsed;
        var svc = ClipboardSyncService.Current;
        if (!Features.SyncEnabled(settings))
        {
            StatusText.Text = "本机剪贴板历史";
            SyncButton.IsEnabled = false;
            return;
        }
        StatusText.Text = showSync ? s : "剪贴板同步未开启（只记录本机复制）";
        SyncButton.IsEnabled = showSync && svc != null;
    }

    private void OnHistoryChanged()
    {
        if (!_isShown) return;

        // 合并同一批次的连续历史变更（如云同步连续入队多条），只刷新一次 UI
        if (Interlocked.Exchange(ref _historyRefreshQueued, 1) == 1) return;
        Dispatcher.BeginInvoke(() =>
        {
            Interlocked.Exchange(ref _historyRefreshQueued, 0);
            if (!_isShown) return;
            RefreshIncremental(updateRelativeTime: true);
        }, DispatcherPriority.Background);
    }

    /// <summary>
    /// 增量更新 ObservableCollection：复用已有 Row 对象与虚拟化容器，图片缩略图异步后台解码并缓存。
    /// </summary>
    private void RefreshIncremental(bool updateRelativeTime = false)
    {
        var snapshot = ClipHistory.Snapshot();
        var (recent, pinned) = ClipHistory.Split(snapshot, SearchBox.Text);
        var aliveHashes = snapshot.Where(e => !string.IsNullOrEmpty(e.Hash)).Select(e => e.Hash).ToHashSet(StringComparer.Ordinal);

        // 清理已从历史中淘汰的缩略图缓存，避免内存持续增长
        if (_thumbCache.Count > aliveHashes.Count + 8)
        {
            foreach (var key in _thumbCache.Keys)
            {
                if (!aliveHashes.Contains(key))
                    _thumbCache.TryRemove(key, out _);
            }
        }

        var selectedKey = SelectedRow()?.Key;
        var selectedIndex = Current.Box.SelectedIndex;
        SyncRows(_rows, recent, updateRelativeTime);
        SyncRows(_pins, pinned, updateRelativeTime);

        // 按全部固定的条目算：搜索时没搜到固定的，面板不能忽大忽小
        ApplyLayout(snapshot.Any(e => e.Pinned));

        var searching = SearchBox.Text.Trim().Length > 0;
        EmptyHint.Text = searching ? "没有找到。" : "暂无剪贴板记录";
        EmptyHint.Visibility = _rows.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        PinEmptyHint.Visibility = _pins.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        ClearButton.Visibility = _rows.Count > 0 && !searching ? Visibility.Visible : Visibility.Collapsed;

        // 还没动过选中项就一直停在最新的那条；动过则尽量保持原来的条目
        if (!_moved) _onPins = false;
        if (Current.Rows.Count == 0) _onPins = _rows.Count == 0 && _pins.Count > 0;
        var keep = _moved ? Current.Rows.ToList().FindIndex(x => x.Key == selectedKey) : 0;
        Select(keep >= 0 ? keep : selectedIndex);
    }

    private void SyncRows(ObservableCollection<Row> rows, List<ClipEntry> filtered, bool updateRelativeTime)
    {
        var existingByKey = new Dictionary<string, Row>(rows.Count, StringComparer.Ordinal);
        foreach (var row in rows)
            existingByKey[row.Key] = row;

        var targetKeys = new HashSet<string>(filtered.Count, StringComparer.Ordinal);
        foreach (var e in filtered)
            targetKeys.Add(RowKeyOf(e));

        // 1. 移除不再匹配/已删除的项
        for (var i = rows.Count - 1; i >= 0; i--)
        {
            if (!targetKeys.Contains(rows[i].Key))
                rows.RemoveAt(i);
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
                var curIdx = rows.IndexOf(row);
                if (curIdx >= 0 && curIdx != targetIdx)
                    rows.Move(curIdx, targetIdx);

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
                rows.Insert(targetIdx, newRow);
            }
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
                foreach (var r in _rows.Concat(_pins))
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
        e.Pinned ? Ago(e.PinTs) + "固定" : e.FromName + " · " + Ago(e.Ts); // 固定专区窄，来源设备就不写了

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
        return DateTimeOffset.FromUnixTimeMilliseconds(ms).LocalDateTime.ToString("M月d日");
    }

    // ---------------------------------------------------------------- actions

    /// <summary>能「粘贴并删除」的：没固定的文字</summary>
    internal static bool CanPasteOnce(ClipEntry e) => e.IsText && !e.Pinned;

    /// <summary>粘贴选中的一条；once = 粘贴完就在所有设备上删掉（固定的、图片和文件照常粘贴，不删）</summary>
    private async void Use(Row? r, bool once = false)
    {
        if (r == null || _pasting) return;
        var entry = r.Entry;
        once = once && CanPasteOnce(entry);
        var wrote = once ? ClipboardSyncService.CopyOnce(entry.Text) : null;
        if (once ? wrote == null : !ClipboardSyncService.PutOnClipboard(entry))
        {
            StatusText.Text = r.Entry.IsFile ? "文件已不存在" : "写入剪贴板失败，请重试";
            return;
        }
        if (!once) ClipHistory.Touch(entry);
        var (target, targetPid) = (_target, _targetPid);
        // 先藏起来；热键多占一小会儿，等 Enter 松开，免得按得久一点就往原窗口里打进回车
        _pasting = true;
        StopAnimations();
        Root.Opacity = 0;
        var gen = _animGen;
        for (var i = 0; i < 30 && GetAsyncKeyState(VkReturn) < 0; i++) await Task.Delay(10);
        if (gen != _animGen || !_isShown) { _pasting = false; return; }
        HideImmediate();
        _pasting = false;
        if (target == IntPtr.Zero) return;
        if (Elevation.BlocksInput(targetPid))
        {
            (System.Windows.Application.Current as App)?.ShowTrayNotification("已复制，请按 Ctrl+V 粘贴", "这个窗口是用管理员身份打开的，Windows 不允许 Ifboard 替你粘贴。" + (once ? "这条还没有删除。" : ""));
            return;
        }
        if (GetForegroundWindow() != target)
        {
            // 搜索时焦点在面板上，要等原窗口真的回到前面
            SetForegroundWindow(target);
            for (var i = 0; i < 40 && GetForegroundWindow() != target; i++) await Task.Delay(10);
            await Task.Delay(60);
        }
        if (wrote is { } sequence)
            // Shift 还按着就成了 Ctrl+Shift+V，先等它松开
            await ClipboardSyncService.PasteOnceAsync(entry, sequence, WaitModifiersReleasedAsync, () => GetForegroundWindow() == target, SendCtrlV);
        else SendCtrlV();
    }

    /// <summary>
    /// 快捷键带 Alt 时，主键被热键吃掉了，原窗口只看到 Alt 按下又松开，会去激活菜单栏（Office 会冒出一堆字母）。
    /// Alt+Shift、Ctrl+Shift 单独按又是 Windows 切换输入语言的键，道理一样。补一个没有含义的键打断它。
    /// </summary>
    internal static void MaskLoneAlt()
    {
        if (GetAsyncKeyState(VkMenu) < 0 || GetAsyncKeyState(0x10) < 0) SendKeys(0xE8);
    }

    /// <summary>等 Ctrl、Alt、Shift 都松开；按住超过一秒就替它松开</summary>
    internal static async Task WaitModifiersReleasedAsync()
    {
        int[] mods = [0xA0, 0xA1, 0xA2, 0xA3, 0xA4, 0xA5];
        for (var i = 0; i < 100 && mods.Any(m => GetAsyncKeyState(m) < 0); i++) await Task.Delay(10);
        foreach (var m in mods)
            if (GetAsyncKeyState(m) < 0) Send(Key(m, true));
    }

    internal static void SendCtrlV()
    {
        const ushort VK_CONTROL = 0x11, VK_V = 0x56;
        // 先松开 Alt（用 Alt+V 呼出后可能还按着），再 Ctrl+V
        Send(Key(VkMenu, true), Key(VK_CONTROL, false), Key(VK_V, false), Key(VK_V, true), Key(VK_CONTROL, true));
    }

    private static void SendKeys(ushort vk) => Send(Key(vk, false), Key(vk, true));

    private static INPUT Key(int vk, bool up) => new() { type = 1, ki = new KEYBDINPUT { wVk = (ushort)vk, dwFlags = up ? 2u : 0u } };

    private static void Send(params INPUT[] inputs) => SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>());

    private static Row? RowOf(object source) => (source as FrameworkElement)?.DataContext as Row;

    private void List_MouseLeftButtonUp(object sender, MouseButtonEventArgs e) => Use(RowOf(e.OriginalSource));

    private void List_MouseRightButtonUp(object sender, MouseButtonEventArgs e) => TogglePin(RowOf(e.OriginalSource));

    private void RowOnce_Click(object sender, RoutedEventArgs e) => Use(RowOf(sender), once: true);

    private void RowPin_Click(object sender, RoutedEventArgs e) => TogglePin(RowOf(sender));

    private void RowDelete_Click(object sender, RoutedEventArgs e) => DeleteRow(RowOf(sender));

    private void TogglePin(Row? r)
    {
        if (r == null) return;
        _moved = true;
        ClipHistory.TogglePin(r.Entry);
        RefreshIncremental();
    }

    private void DeleteRow(Row? r)
    {
        if (r == null) return;
        _moved = true;
        ClipHistory.Remove(r.Entry);
        RefreshIncremental();
    }

    /// <summary>清空不能撤销，点两下才算</summary>
    private void ClearButton_Click(object sender, RoutedEventArgs e)
    {
        if (!_clearTimer.IsEnabled)
        {
            ClearButton.Content = "再点一次清空（固定的会留下）";
            _clearTimer.Start();
            return;
        }
        ResetClearButton();
        _moved = false;
        ClipHistory.ClearUnpinned();
        RefreshIncremental();
    }

    private void ResetClearButton()
    {
        _clearTimer.Stop();
        ClearButton.Content = "清空";
    }

    private void SearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (_suppressSearchRefresh) return;
        _moved = false;
        RefreshIncremental();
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
