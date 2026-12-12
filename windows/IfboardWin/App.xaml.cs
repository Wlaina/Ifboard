using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.IO.Pipes;
using System.Runtime;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Interop;
using System.Windows.Shell;
using System.Windows.Threading;
using IfboardWin.Models;
using IfboardWin.Services;
using IfboardWin.Theme;
using Microsoft.Win32;
using WinForms = System.Windows.Forms;

namespace IfboardWin;

public partial class App : System.Windows.Application
{
    [StructLayout(LayoutKind.Sequential)]
    private struct Win32Point
    {
        public int X;
        public int Y;
    }

    [DllImport("kernel32.dll")]
    private static extern bool SetProcessWorkingSetSize(nint hProcess, nint dwMinimumWorkingSetSize, nint dwMaximumWorkingSetSize);

    [DllImport("psapi.dll")]
    private static extern bool EmptyWorkingSet(nint hProcess);

    [DllImport("kernel32.dll")]
    private static extern uint GetCurrentThreadId();

    [DllImport("user32.dll")]
    private static extern nint GetForegroundWindow();

    [DllImport("user32.dll")]
    private static extern uint GetWindowThreadProcessId(nint hWnd, out uint lpdwProcessId);

    [DllImport("user32.dll")]
    private static extern bool AttachThreadInput(uint idAttach, uint idAttachTo, bool fAttach);

    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(nint hWnd);

    [DllImport("user32.dll")]
    private static extern bool BringWindowToTop(nint hWnd);

    [DllImport("user32.dll")]
    private static extern bool ShowWindow(nint hWnd, int nCmdShow);

    [DllImport("user32.dll")]
    private static extern bool IsIconic(nint hWnd);

    [DllImport("user32.dll")]
    private static extern bool AllowSetForegroundWindow(int dwProcessId);

    [DllImport("user32.dll")]
    private static extern bool GetCursorPos(out Win32Point lpPoint);

    [DllImport("user32.dll")]
    private static extern nint MonitorFromPoint(Win32Point pt, uint dwFlags);

    [DllImport("shcore.dll")]
    private static extern int GetDpiForMonitor(nint hmonitor, int dpiType, out uint dpiX, out uint dpiY);

    private const int SwRestore = 9;
    private const int AsfwAny = -1;
    private const uint MonitorDefaultToNearest = 2;

    private const string MutexName = @"Local\IfboardWin_SingleInstance_Mutex";
    private const string WakeEventName = @"Local\IfboardWin_WakeWindow_Event";
    private const string IpcPipeName = "IfboardWin_Ipc_v1";

    /// <summary>托盘动作与主窗口共用互斥锁，避免并发写入 YAML 或并发调用 /deploy。</summary>
    public static readonly SemaphoreSlim OperationGate = new(1, 1);

    private Mutex? _singleMutex;
    private EventWaitHandle? _wakeEvent;
    private RegisteredWaitHandle? _wakeWaitHandle;
    private CancellationTokenSource? _ipcCts;
    private WinForms.NotifyIcon? _trayIcon;
    private Window? _trayMenuHost;
    private ContextMenu? _trayMenu;
    private MainWindow? _mainWindow;
    private CancellationTokenSource? _themeDebounceCts;
    private CancellationTokenSource? _trimCts;
    private DispatcherTimer? _autoBgTimer;
    private bool _isExplicitExit;

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        if (e.Args.Any(a => string.Equals(a, "--quit", StringComparison.OrdinalIgnoreCase)))
        {
            ForwardArgsToExistingInstance(e.Args);
            Shutdown();
            return;
        }

        _singleMutex = new Mutex(true, MutexName, out var createdNew);
        if (!createdNew)
        {
            ForwardArgsToExistingInstance(e.Args);
            Shutdown();
            return;
        }

        _wakeEvent = new EventWaitHandle(false, EventResetMode.AutoReset, WakeEventName);
        _wakeWaitHandle = ThreadPool.RegisterWaitForSingleObject(
            _wakeEvent,
            (_, timedOut) =>
            {
                if (!timedOut && !_isExplicitExit)
                    Dispatcher.BeginInvoke(ShowMainWindow);
            },
            null,
            Timeout.Infinite,
            executeOnlyOnce: false
        );

        _ipcCts = new CancellationTokenSource();
        StartIpcPipeServer(_ipcCts.Token);

        var settings = AppSettingsService.Load();
        WarmPaperPalette.ApplyToResources(Resources, settings.UiMode);
        AppSettingsService.SyncAutoStartRegistry(settings.AutoFollowSystemAccentTray);
        // 默认不改动系统任务栏；仅当用户主动关闭任务栏图标时，启动时重新应用（防止 Windows 更新后复原）
        if (!settings.ShowTaskbarImeIcon)
            _ = Task.Run(() => RimeProcessService.ApplyTaskbarImeIconState(false));
        EnsureImeIconCustomConfigOnStartup(settings);
        _ = Task.Run(EnsureSelectAllOnStartupAsync);

        ConfigureJumpList();
        _ = Task.Run(EnsureSendToShortcut);
        InitializeTrayIcon();
        OneDriveService.LoadSaved();
        TransferWindow.HookEvents();
        RegisterClipPanelHotkey();
        // 启动空闲后静默预创建并预热 Alt+V 剪贴板面板，确保首次按下即刻弹出不闪烁
        Dispatcher.BeginInvoke(PrewarmClipPanel, DispatcherPriority.ApplicationIdle);
        // 文件收发的托盘通知；点通知在资源管理器里选中收到的文件
        ClipboardSyncService.Notify += (title, text, path) => Dispatcher.BeginInvoke(() =>
        {
            _lastNotifyPath = path;
            ShowTrayNotification(title, text);
        });
        if (_trayIcon != null)
            _trayIcon.BalloonTipClicked += (_, _) =>
            {
                var path = _lastNotifyPath;
                _lastNotifyPath = null;
                if (path == null || !File.Exists(path)) return;
                try { Process.Start("explorer.exe", $"/select,\"{path}\""); } catch { }
            };
        SystemEvents.UserPreferenceChanged += OnSystemPreferenceChanged;
        StartBackgroundMaintenance();
        // 剪贴板同步：仅在用户开启后启动（空闲时只有监听线程，几乎不占资源）
        if (settings.ClipboardSyncEnabled)
            _ = StartClipboardSyncThenTrimAsync();

        var startInTray = e.Args.Any(a => string.Equals(a, "--tray", StringComparison.OrdinalIgnoreCase)) || IsSendCommand(e.Args);
        if (IsSendCommand(e.Args)) ExecuteStartupCommand(e.Args);
        if (startInTray)
        {
            // 冷启动纯托盘模式下延迟裁剪工作集，保持极低后台占用
            ScheduleTrayTrim(aggressive: true, delayMs: 1200);
        }
        else
        {
            ExecuteStartupCommand(e.Args);
        }
    }

    private TransferWindow? _transferWindow;
    private ClipPanelWindow? _clipPanel;
    private HotkeyHost? _hotkey;
    private bool _clipPanelToggling;

    /// <summary>只收 WM_HOTKEY 的消息窗口（不初始化 WPF 渲染，常驻零开销）</summary>
    private sealed class HotkeyHost : WinForms.NativeWindow
    {
        private const int WM_HOTKEY = 0x0312;
        private readonly Action _onHotkey;

        [System.Runtime.InteropServices.DllImport("user32.dll")]
        public static extern bool RegisterHotKey(IntPtr hWnd, int id, uint mods, uint vk);

        [System.Runtime.InteropServices.DllImport("user32.dll")]
        public static extern bool UnregisterHotKey(IntPtr hWnd, int id);

        public HotkeyHost(Action onHotkey)
        {
            _onHotkey = onHotkey;
            CreateHandle(new WinForms.CreateParams { Caption = "IfboardHotkey", Parent = new IntPtr(-3) });
        }

        protected override void WndProc(ref WinForms.Message m)
        {
            if (m.Msg == WM_HOTKEY) _onHotkey();
            base.WndProc(ref m);
        }
    }

    /// <summary>启动后在屏幕外预创建并预热剪贴板面板（不抢焦点、不闪烁）</summary>
    private void PrewarmClipPanel()
    {
        if (_isExplicitExit || _clipPanel != null) return;
        try
        {
            _clipPanel = new ClipPanelWindow();
            _clipPanel.Prewarm();
        }
        catch
        {
            // 预热失败不阻塞启动，首次按 Alt+V 时按需创建
        }
    }

    /// <summary>Alt+V 呼出全设备剪贴板面板；被别的程序占用时提示一次</summary>
    private void RegisterClipPanelHotkey()
    {
        const uint MOD_ALT = 0x0001, MOD_NOREPEAT = 0x4000, VK_V = 0x56;
        try
        {
            // HotkeyHost 在 UI 线程上创建，同步响应 WM_HOTKEY 可直接承接系统授予的前台切换权限
            _hotkey = new HotkeyHost(() =>
            {
                if (Dispatcher.CheckAccess())
                    ShowClipPanel();
                else
                    Dispatcher.BeginInvoke(ShowClipPanel);
            });
            if (!HotkeyHost.RegisterHotKey(_hotkey.Handle, 1, MOD_ALT | MOD_NOREPEAT, VK_V))
                ShowTrayNotification("Alt+V 被占用", "另一个程序已经占用了 Alt+V，剪贴板面板暂时只能从托盘菜单打开。");
        }
        catch
        {
            // 注册失败不影响其他功能
        }
    }

    public void ShowClipPanel()
    {
        if (_isExplicitExit || _clipPanelToggling) return;
        _clipPanelToggling = true;
        try
        {
            _trimCts?.Cancel();
            AllowSetForegroundWindow(AsfwAny);
            _clipPanel ??= new ClipPanelWindow();
            // 按逻辑展开态切换：淡出动画期间再次按下 Alt+V 会立刻取消淡出并重新弹出
            if (_clipPanel.IsPanelShown)
            {
                _clipPanel.HidePanel();
                return;
            }
            _clipPanel.ShowAtCursor();
        }
        finally
        {
            _clipPanelToggling = false;
        }
    }

    /// <summary>打开（或切到）传输文件窗口；staged 为「发送到」带来的待发文件</summary>
    public void ShowTransferWindow(IReadOnlyCollection<string>? staged)
    {
        _trimCts?.Cancel();
        if (_transferWindow == null)
        {
            _transferWindow = new TransferWindow(staged);
            _transferWindow.Closed += (_, _) =>
            {
                _transferWindow = null;
                if (!_isExplicitExit) ScheduleTrayTrim(aggressive: false, delayMs: 1500);
            };
        }
        else if (staged is { Count: > 0 })
        {
            _transferWindow.Stage(staged);
        }
        ForceForegroundWindow(_transferWindow);
    }

    public void ShowMainWindow() => ShowMainWindow(startGrammarDownload: false);

    public void ShowMainWindow(bool startGrammarDownload)
    {
        _trimCts?.Cancel();
        _releaseTimer?.Stop();

        if (_mainWindow == null)
        {
            var win = new MainWindow();
            win.Closing += (_, args) =>
            {
                if (_isExplicitExit || win.ReleaseRequested) return;

                // 点关闭只是隐藏：几分钟内再打开是秒开；闲置 3 分钟后才真正释放窗口与显存缓存
                args.Cancel = true;
                win.Hide();
                if (win.IsOperationBusy || OperationGate.CurrentCount == 0)
                    ShowTrayNotification("Ifboard 后台运行中", "当前任务会在后台继续，完成后在托盘提醒你。");
                ScheduleHiddenWindowRelease(TimeSpan.FromMinutes(3));
            };
            win.Closed += (_, _) =>
            {
                if (ReferenceEquals(_mainWindow, win))
                    _mainWindow = null;

                if (!_isExplicitExit)
                    ScheduleTrayTrim(aggressive: true, delayMs: 450);
            };
            _mainWindow = win;
        }

        _mainWindow.ShowInTaskbar = true;
        ForceForegroundWindow(_mainWindow);
        if (startGrammarDownload)
            _mainWindow.NavigateToDictAndDownloadGrammar();
    }

    private DispatcherTimer? _releaseTimer;

    /// <summary>窗口隐藏一段时间（默认 3 分钟）且没有任务在跑时，才真正释放；期间重新打开会取消</summary>
    public void ScheduleHiddenWindowRelease() => ScheduleHiddenWindowRelease(TimeSpan.FromMinutes(3));

    public void ScheduleHiddenWindowRelease(TimeSpan delay)
    {
        Dispatcher.BeginInvoke(() =>
        {
            _releaseTimer?.Stop();
            _releaseTimer = new DispatcherTimer { Interval = delay };
            _releaseTimer.Tick += (_, _) =>
            {
                _releaseTimer?.Stop();
                if (_mainWindow is not { IsVisible: false } win) return;
                if (win.IsOperationBusy || OperationGate.CurrentCount == 0)
                {
                    ScheduleHiddenWindowRelease(TimeSpan.FromMinutes(1));
                    return;
                }
                win.ReleaseNow();
            };
            _releaseTimer.Start();
        });
    }

    public static void ForceForegroundWindow(Window window)
    {
        var hwnd = new WindowInteropHelper(window).EnsureHandle();
        AllowSetForegroundWindow(AsfwAny);

        if (!window.IsVisible)
            window.Show();

        if (IsIconic(hwnd) || window.WindowState == WindowState.Minimized)
        {
            ShowWindow(hwnd, SwRestore);
            window.WindowState = WindowState.Normal;
        }

        var currentThread = GetCurrentThreadId();
        var foregroundHwnd = GetForegroundWindow();
        var foregroundThread = foregroundHwnd != nint.Zero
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

        var prevTopmost = window.Topmost;
        window.Topmost = true;
        window.Activate();
        window.Topmost = prevTopmost;
        window.Focus();
    }

    public void ScheduleTrayTrim(bool aggressive, int delayMs)
    {
        _trimCts?.Cancel();
        var cts = new CancellationTokenSource();
        _trimCts = cts;

        _ = Task.Run(async () =>
        {
            try
            {
                await Task.Delay(delayMs, cts.Token);
                if (_isExplicitExit) return;

                var hasVisibleOrBusy = await Dispatcher.InvokeAsync(() =>
                    _mainWindow is { IsVisible: true } ||
                    _transferWindow is { IsVisible: true } ||
                    _clipPanel is { IsPanelShown: true } ||
                    _mainWindow is { IsOperationBusy: true } ||
                    _trayMenu is { IsOpen: true } ||
                    OperationGate.CurrentCount == 0);
                if (!hasVisibleOrBusy)
                    TrimTrayMemory(aggressive);
            }
            catch (OperationCanceledException)
            {
                // 窗体重新打开或后续操作覆盖时取消裁剪
            }
        });
    }

    public static void TrimTrayMemory(bool aggressive = false)
    {
        try
        {
            if (aggressive)
            {
                GCSettings.LargeObjectHeapCompactionMode = GCLargeObjectHeapCompactionMode.CompactOnce;
                GC.Collect(GC.MaxGeneration, GCCollectionMode.Aggressive, blocking: true, compacting: true);
                GC.WaitForPendingFinalizers();
                GC.Collect(GC.MaxGeneration, GCCollectionMode.Aggressive, blocking: true, compacting: true);
            }
            else
            {
                GC.Collect(1, GCCollectionMode.Optimized, blocking: false);
            }

            // 不再 EmptyWorkingSet：强行把页面清出去，托盘挂久后页面会被换到磁盘，
            // 再打开窗口 / 右键菜单时要从磁盘读回来，用户感觉明显卡顿。内存紧张时交给系统自己回收。
        }
        catch
        {
            // 低功耗整理工作集失败不影响正常驻留
        }
    }

    public void ExitApplication()
    {
        _isExplicitExit = true;
        ClipboardSyncService.Stop();
        try { if (_hotkey != null) { HotkeyHost.UnregisterHotKey(_hotkey.Handle, 1); _hotkey.DestroyHandle(); } } catch { }
        _autoBgTimer?.Stop();
        _autoBgTimer = null;
        _lightWatcher?.Dispose();
        _lightWatcher = null;
        SystemEvents.UserPreferenceChanged -= OnSystemPreferenceChanged;
        _themeDebounceCts?.Cancel();
        _trimCts?.Cancel();
        _ipcCts?.Cancel();

        if (_trayMenu != null)
            _trayMenu.IsOpen = false;
        _trayMenuHost?.Close();
        _trayMenuHost = null;
        _trayMenu = null;

        if (_trayIcon != null)
        {
            _trayIcon.Visible = false;
            _trayIcon.Dispose();
            _trayIcon = null;
        }

        if (_clipPanel != null)
        {
            _clipPanel.AllowClose = true;
            _clipPanel.Close();
            _clipPanel = null;
        }

        _mainWindow?.Close();
        _mainWindow = null;

        _wakeWaitHandle?.Unregister(null);
        _wakeWaitHandle = null;
        _wakeEvent?.Dispose();
        _wakeEvent = null;

        try { _singleMutex?.ReleaseMutex(); } catch { }
        _singleMutex?.Dispose();
        Shutdown();
    }

    protected override void OnSessionEnding(SessionEndingCancelEventArgs e)
    {
        // 响应安装器 RestartManager 或系统注销/关机信号，立即清理托盘并退出进程
        e.Cancel = false;
        ExitApplication();
        base.OnSessionEnding(e);
    }

    /// <summary>资源管理器「发送到 → Ifboard 手机」：IfboardWin.exe --send 文件1 文件2 …</summary>
    private static bool IsSendCommand(string[] args) =>
        args.Length > 0 && (string.Equals(args[0], "--send", StringComparison.OrdinalIgnoreCase) ||
                            args[0].StartsWith("--send\t", StringComparison.Ordinal));

    private static IEnumerable<string> SendPaths(string[] args) =>
        args.Length > 0 && args[0].StartsWith("--send\t", StringComparison.Ordinal)
            ? args[0].Split('\t').Skip(1)
            : args.Skip(1);

    private string? _lastNotifyPath;

    /// <summary>
    /// 给当前登录的用户补上资源管理器右键「发送到 → Ifboard 手机」。安装器以管理员身份运行，
    /// 用别的管理员账号授权安装时快捷方式会建到那个账号里；这里按当前用户再确认一次。
    /// 只在从安装目录运行时创建，开发构建不动用户的「发送到」菜单。
    /// </summary>
    private static void EnsureSendToShortcut()
    {
        try
        {
            var exe = Environment.ProcessPath;
            var programFiles = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles);
            if (string.IsNullOrEmpty(exe) || !exe.StartsWith(programFiles, StringComparison.OrdinalIgnoreCase)) return;
            var sendTo = Environment.GetFolderPath(Environment.SpecialFolder.SendTo);
            if (string.IsNullOrEmpty(sendTo)) return;
            var lnk = Path.Combine(sendTo, "Ifboard 手机.lnk");
            if (File.Exists(lnk)) return;
            var shellType = Type.GetTypeFromProgID("WScript.Shell");
            if (shellType == null) return;
            dynamic shell = Activator.CreateInstance(shellType)!;
            dynamic sc = shell.CreateShortcut(lnk);
            sc.TargetPath = exe;
            sc.Arguments = "--send";
            sc.IconLocation = exe + ",0";
            sc.Description = "把文件加密发送到手机（Ifboard）";
            sc.Save();
        }
        catch
        {
            // 创建失败不影响其他功能
        }
    }

    private void ExecuteStartupCommand(string[] args)
    {
        if (IsSendCommand(args))
        {
            // 「发送到 → Ifboard」：打开传输窗口，文件先暂存，选好设备再发（两台手机时要选发给谁）
            ShowTransferWindow(SendPaths(args).ToList());
            return;
        }
        if (args.Any(a => string.Equals(a, "--transfer", StringComparison.OrdinalIgnoreCase)))
        {
            ShowTransferWindow(null);
            return;
        }
        if (args.Any(a => string.Equals(a, "--quit", StringComparison.OrdinalIgnoreCase)))
        {
            ExitApplication();
            return;
        }
        if (args.Any(a => string.Equals(a, "--sync", StringComparison.OrdinalIgnoreCase)))
        {
            _ = RunTrayWebDavSyncAsync();
            return;
        }
        if (args.Any(a => string.Equals(a, "--theme-accent", StringComparison.OrdinalIgnoreCase)))
        {
            _ = SwitchWeaselThemeFromTrayAsync(ThemePresetKind.SystemAccent);
            return;
        }
        if (args.Any(a => string.Equals(a, "--theme-terracotta", StringComparison.OrdinalIgnoreCase)))
        {
            _ = SwitchWeaselThemeFromTrayAsync(ThemePresetKind.ClaudeTerracotta);
            return;
        }
        if (args.Any(a => string.Equals(a, "--theme-amber", StringComparison.OrdinalIgnoreCase)))
        {
            _ = SwitchWeaselThemeFromTrayAsync(ThemePresetKind.WarmAmber);
            return;
        }
        if (args.Any(a => string.Equals(a, "--deploy", StringComparison.OrdinalIgnoreCase)))
        {
            _ = SafeDeployFromTrayAsync();
            return;
        }
        if (args.Any(a => string.Equals(a, "--download-grammar", StringComparison.OrdinalIgnoreCase)))
        {
            ShowMainWindow(startGrammarDownload: true);
            return;
        }

        ShowMainWindow();
    }

    private static void ForwardArgsToExistingInstance(string[] args)
    {
        if (args.Any(a => string.Equals(a, "--tray", StringComparison.OrdinalIgnoreCase)))
            return;

        var isQuit = args.Any(a => string.Equals(a, "--quit", StringComparison.OrdinalIgnoreCase));
        var cmd = "--show";
        if (IsSendCommand(args))
            cmd = "--send\t" + string.Join("\t", SendPaths(args)); // 文件路径里不可能出现制表符
        else if (isQuit)
            cmd = "--quit";
        else if (args.Any(a => string.Equals(a, "--transfer", StringComparison.OrdinalIgnoreCase)))
            cmd = "--transfer";
        else if (args.Any(a => string.Equals(a, "--sync", StringComparison.OrdinalIgnoreCase)))
            cmd = "--sync";
        else if (args.Any(a => string.Equals(a, "--theme-accent", StringComparison.OrdinalIgnoreCase)))
            cmd = "--theme-accent";
        else if (args.Any(a => string.Equals(a, "--theme-terracotta", StringComparison.OrdinalIgnoreCase)))
            cmd = "--theme-terracotta";
        else if (args.Any(a => string.Equals(a, "--theme-amber", StringComparison.OrdinalIgnoreCase)))
            cmd = "--theme-amber";
        else if (args.Any(a => string.Equals(a, "--deploy", StringComparison.OrdinalIgnoreCase)))
            cmd = "--deploy";
        else if (args.Any(a => string.Equals(a, "--download-grammar", StringComparison.OrdinalIgnoreCase)))
            cmd = "--download-grammar";

        // 发送文件要把路径交给正在运行的实例：管道忙时多试几次，失败要告诉用户，不能悄悄丢掉
        var attempts = IsSendCommand(args) ? 4 : 1;
        for (var i = 0; i < attempts; i++)
        {
            try
            {
                using var client = new NamedPipeClientStream(".", IpcPipeName, PipeDirection.Out);
                client.Connect(800);
                using var writer = new StreamWriter(client, Encoding.UTF8) { AutoFlush = true };
                writer.WriteLine(cmd);
                return;
            }
            catch
            {
                if (i + 1 < attempts) Thread.Sleep(300);
            }
        }
        if (isQuit) return;
        if (IsSendCommand(args))
        {
            WinForms.MessageBox.Show("没能把文件交给正在运行的 Ifboard，请稍后重新「发送到 → Ifboard 手机」。",
                "Ifboard", WinForms.MessageBoxButtons.OK, WinForms.MessageBoxIcon.Warning);
            return;
        }
        // 若 NamedPipe 繁忙或未就绪，回退到事件对象唤醒主窗口

        try
        {
            using var ev = EventWaitHandle.OpenExisting(WakeEventName);
            ev.Set();
        }
        catch
        {
            // 忽略跨会话唤醒异常
        }
    }

    private void StartIpcPipeServer(CancellationToken ct)
    {
        _ = Task.Run(async () =>
        {
            while (!ct.IsCancellationRequested && !_isExplicitExit)
            {
                try
                {
                    await using var server = new NamedPipeServerStream(
                        IpcPipeName,
                        PipeDirection.In,
                        NamedPipeServerStream.MaxAllowedServerInstances,
                        PipeTransmissionMode.Byte,
                        PipeOptions.Asynchronous);

                    await server.WaitForConnectionAsync(ct);
                    using var reader = new StreamReader(server, Encoding.UTF8);
                    var line = await reader.ReadLineAsync(ct);
                    var cmd = string.IsNullOrWhiteSpace(line) ? "--show" : line.Trim();

                    await Dispatcher.InvokeAsync(() => ExecuteStartupCommand([cmd]));
                }
                catch (OperationCanceledException)
                {
                    break;
                }
                catch
                {
                    await Task.Delay(150, ct);
                }
            }
        }, ct);
    }

    private void ConfigureJumpList()
    {
        try
        {
            var exePath = Process.GetCurrentProcess().MainModule?.FileName ?? Environment.ProcessPath;
            if (string.IsNullOrEmpty(exePath)) return;

            var jumpList = new JumpList();
            jumpList.JumpItems.Add(new JumpTask
            {
                Title = "打开 Ifboard 控制中心",
                Description = "打开主面板、词库设置与皮肤预览",
                ApplicationPath = exePath,
                Arguments = "--show",
                IconResourcePath = exePath,
                CustomCategory = "快捷操作"
            });
            jumpList.JumpItems.Add(new JumpTask
            {
                Title = "传输文件（手机 ⇄ 电脑）",
                Description = "选择设备，发送或接收文件",
                ApplicationPath = exePath,
                Arguments = "--transfer",
                IconResourcePath = exePath,
                CustomCategory = "快捷操作"
            });
            jumpList.JumpItems.Add(new JumpTask
            {
                Title = "同步云端词库与设置（WebDAV）",
                Description = "导出本机词频与个人设置，并与云端多设备数据合并",
                ApplicationPath = exePath,
                Arguments = "--sync",
                IconResourcePath = exePath,
                CustomCategory = "快捷操作"
            });
            jumpList.JumpItems.Add(new JumpTask
            {
                Title = "切换：Claude 陶土橙皮肤",
                Description = "应用默认暖纸陶土橙小狼毫候选窗",
                ApplicationPath = exePath,
                Arguments = "--theme-terracotta",
                IconResourcePath = exePath,
                CustomCategory = "候选窗皮肤"
            });
            jumpList.JumpItems.Add(new JumpTask
            {
                Title = "切换：跟随 Windows 系统主题色",
                Description = "采集系统强调色与深浅模式生成候选窗皮肤",
                ApplicationPath = exePath,
                Arguments = "--theme-accent",
                IconResourcePath = exePath,
                CustomCategory = "候选窗皮肤"
            });
            jumpList.JumpItems.Add(new JumpTask
            {
                Title = "重新部署小狼毫（/deploy）",
                Description = "热重载小狼毫输入方案、词库与外观皮肤",
                ApplicationPath = exePath,
                Arguments = "--deploy",
                IconResourcePath = exePath,
                CustomCategory = "候选窗皮肤"
            });
            jumpList.Apply();
            JumpList.SetJumpList(this, jumpList);
        }
        catch
        {
            // 部分精简或沙盒环境不支持任务栏 JumpList 时静默忽略
        }
    }

    private void InitializeTrayIcon()
    {
        Icon? icon = null;
        try
        {
            var stream = GetResourceStream(new Uri("pack://application:,,,/Assets/ifboard.ico"))?.Stream;
            if (stream != null)
            {
                using (stream)
                    icon = new Icon(stream, WinForms.SystemInformation.SmallIconSize);
            }
        }
        catch
        {
            // 回退系统默认图标
        }

        _trayIcon = new WinForms.NotifyIcon
        {
            Icon = icon ?? SystemIcons.Application,
            Text = "Ifboard 控制中心（小狼毫伴侣）",
            Visible = true
        };
        _trayIcon.MouseUp += (_, e) =>
        {
            if (e.Button == WinForms.MouseButtons.Left)
            {
                Dispatcher.BeginInvoke(ShowMainWindow);
            }
            else if (e.Button == WinForms.MouseButtons.Right)
            {
                Dispatcher.BeginInvoke(OpenWpfTrayContextMenu);
            }
        };
        _trayIcon.DoubleClick += (_, _) => Dispatcher.BeginInvoke(ShowMainWindow);
    }

    private void OpenWpfTrayContextMenu()
    {
        if (!GetCursorPos(out var pt)) return;

        var settings = AppSettingsService.Load();
        WarmPaperPalette.ApplyToResources(Resources, settings.UiMode);
        var busy = OperationGate.CurrentCount == 0;

        _trayMenuHost?.Close();

        var menuHost = new Window
        {
            Width = 1,
            Height = 1,
            WindowStyle = WindowStyle.None,
            ResizeMode = ResizeMode.NoResize,
            ShowInTaskbar = false,
            ShowActivated = true,
            AllowsTransparency = true,
            Background = System.Windows.Media.Brushes.Transparent,
            Topmost = true,
            Left = -32000,
            Top = -32000
        };

        var menu = new ContextMenu
        {
            Style = (Style)Resources["WpTrayContextMenuStyle"]
        };

        MenuItem MakeItem(string header, Action onClick, bool bold = false, bool isEnabled = true, bool isChecked = false)
        {
            var item = new MenuItem
            {
                Header = header,
                Style = (Style)Resources["WpTrayMenuItemStyle"],
                FontWeight = bold ? FontWeights.SemiBold : FontWeights.Normal,
                IsEnabled = isEnabled,
                IsChecked = isChecked
            };
            item.Click += (_, _) => onClick();
            return item;
        }

        Separator MakeSep() => new() { Style = (Style)Resources["WpTraySeparatorStyle"] };

        menu.Items.Add(MakeItem("打开 Ifboard 控制中心", ShowMainWindow, bold: true));
        menu.Items.Add(MakeSep());
        menu.Items.Add(MakeItem("传输文件…（手机 ⇄ 电脑）", () => ShowTransferWindow(null)));
        menu.Items.Add(MakeItem("剪贴板面板（Alt+V）", ShowClipPanel));
        menu.Items.Add(MakeItem("同步云端词库与设置（WebDAV）", () => _ = RunTrayWebDavSyncAsync(), isEnabled: !busy));
        menu.Items.Add(MakeItem(
            settings.ClipboardSyncEnabled ? $"剪贴板同步：{ClipboardSyncService.Status}" : "剪贴板同步（手机 ⇄ 电脑）",
            () => _ = ToggleClipboardSyncAsync(), isChecked: settings.ClipboardSyncEnabled));
        menu.Items.Add(MakeSep());
        menu.Items.Add(MakeItem("重新部署小狼毫（/deploy）", () => _ = SafeDeployFromTrayAsync(), isEnabled: !busy));
        menu.Items.Add(MakeSep());
        menu.Items.Add(MakeItem("退出托盘", ExitApplication));

        menu.Closed += (_, _) =>
        {
            Dispatcher.BeginInvoke(() =>
            {
                menuHost.Close();
                if (ReferenceEquals(_trayMenuHost, menuHost)) _trayMenuHost = null;
                if (ReferenceEquals(_trayMenu, menu)) _trayMenu = null;
            }, DispatcherPriority.Background);
        };

        _trayMenuHost = menuHost;
        _trayMenu = menu;

        var (scaleX, scaleY) = GetMonitorDpiScale(pt);
        var dipX = pt.X / scaleX;
        var dipY = pt.Y / scaleY;

        menuHost.Left = dipX - 1;
        menuHost.Top = dipY - 1;
        menuHost.Show();

        var hostHwnd = new WindowInteropHelper(menuHost).EnsureHandle();
        AllowSetForegroundWindow(AsfwAny);
        SetForegroundWindow(hostHwnd);

        menu.PlacementTarget = menuHost;
        menu.Placement = PlacementMode.AbsolutePoint;
        menu.HorizontalOffset = dipX;
        menu.VerticalOffset = dipY;
        menu.IsOpen = true;
    }

    private static (double ScaleX, double ScaleY) GetMonitorDpiScale(Win32Point pt)
    {
        try
        {
            var hMon = MonitorFromPoint(pt, MonitorDefaultToNearest);
            if (hMon != nint.Zero && GetDpiForMonitor(hMon, 0, out var dpiX, out var dpiY) == 0 && dpiX > 0 && dpiY > 0)
                return (dpiX / 96.0, dpiY / 96.0);
        }
        catch
        {
            // 非 Windows 8.1+ 或无 shcore 时回退 GDI DPI
        }

        try
        {
            using var g = Graphics.FromHwnd(nint.Zero);
            return (Math.Max(1.0, g.DpiX / 96.0), Math.Max(1.0, g.DpiY / 96.0));
        }
        catch
        {
            return (1.0, 1.0);
        }
    }

    public void ShowTrayNotification(string title, string message, bool isError = false)
    {
        if (_isExplicitExit) return;
        Dispatcher.BeginInvoke(() =>
        {
            _trayIcon?.ShowBalloonTip(
                isError ? 4000 : 3000,
                title,
                message,
                isError ? WinForms.ToolTipIcon.Error : WinForms.ToolTipIcon.Info
            );
        });
    }

    private void StartBackgroundMaintenance()
    {
        _autoBgTimer = new DispatcherTimer { Interval = TimeSpan.FromMinutes(30) };
        _autoBgTimer.Tick += (_, _) => _ = TryAutoDailySyncAsync();
        _autoBgTimer.Start();
        ClipboardSyncService.CloudFilesChanged += OnCloudFilesChanged;
        StartLightWatcher();
        _ = RunInitialBackgroundChecksAsync();
    }

    private async Task RunInitialBackgroundChecksAsync()
    {
        try
        {
            await Task.Delay(TimeSpan.FromSeconds(25));
            if (_isExplicitExit) return;
            await StartupCheckUpdateAsync();
            await TryAutoDailySyncAsync();
        }
        catch
        {
            // 启动后台检查异常静默容错
        }
    }

    private async Task StartupCheckUpdateAsync()
    {
        try
        {
            var settings = AppSettingsService.Load();
            if (!settings.AutoCheckUpdate) return;

            var (_, msg, url) = await WebDavService.CheckAppReleaseAsync();
            if (!string.IsNullOrEmpty(url))
                ShowTrayNotification("发现 Ifboard Windows 新版本", msg);
        }
        catch
        {
            // 网络未就绪时不打扰用户
        }
    }

    private async Task TryAutoDailySyncAsync()
    {
        if (_isExplicitExit) return;
        var settings = AppSettingsService.Load();
        if (!settings.AutoSyncDaily) return;

        var cfg = WebDavService.LoadConfig();
        if (!CloudStore.Available && (string.IsNullOrWhiteSpace(cfg.User) || string.IsNullOrWhiteSpace(cfg.Password)))
            return;

        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        const long dayMs = 24L * 60 * 60 * 1000;
        // 升级后第一次：新版本可能多同步了文件（例如个人补全词条），不等 24 小时
        var appVersion = typeof(App).Assembly.GetName().Version?.ToString() ?? "";
        var upgraded = !string.Equals(settings.LastSyncAppVersion, appVersion, StringComparison.Ordinal);
        if (!upgraded && cfg.LastSyncUnixMs > 0 && nowMs - cfg.LastSyncUnixMs < dayMs)
            return;

        if (!await OperationGate.WaitAsync(0))
            return;

        try
        {
            await WebDavService.SyncUserDbAsync(cfg);
            var s2 = AppSettingsService.Load();
            s2.LastSyncAppVersion = appVersion;
            AppSettingsService.Save(s2);
            await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshExternalState());
        }
        catch
        {
            // 后台自动同步失败静默忽略，待下次周期或用户手动触发
        }
        finally
        {
            OperationGate.Release();
            ScheduleHiddenWindowRelease();
            ScheduleTrayTrim(aggressive: false, delayMs: 400);
        }
    }

    // 中转通知「别的设备写入了词库 / 设置」：稍等片刻再同步，两次至少隔 30 分钟（防止几台设备互相触发）
    private static readonly TimeSpan NotifySyncCooldown = TimeSpan.FromMinutes(30);
    private DateTime _lastNotifySyncUtc = DateTime.MinValue;
    private int _notifySyncPending;

    private void OnCloudFilesChanged()
    {
        if (_isExplicitExit || !CloudStore.Available) return;
        if (!AppSettingsService.Load().AutoSyncDaily) return;
        // 先马上拉一次个人补全词条 / 屏蔽表，完整同步照旧限频
        ScheduleLightSync(TimeSpan.FromSeconds(2), "pull");
        if (Interlocked.Exchange(ref _notifySyncPending, 1) == 1) return;
        var wait = _lastNotifySyncUtc + NotifySyncCooldown - DateTime.UtcNow;
        if (wait < TimeSpan.FromSeconds(15)) wait = TimeSpan.FromSeconds(15);
        _ = Task.Run(async () =>
        {
            await Task.Delay(wait);
            try
            {
                if (_isExplicitExit || !await OperationGate.WaitAsync(0)) return;
                try
                {
                    _lastNotifySyncUtc = DateTime.UtcNow;
                    await WebDavService.SyncUserDbAsync(WebDavService.LoadConfig());
                    await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshExternalState());
                }
                catch
                {
                    // 后台同步失败静默忽略，下次通知或每日同步再来
                }
                finally
                {
                    OperationGate.Release();
                }
            }
            finally
            {
                Interlocked.Exchange(ref _notifySyncPending, 0);
            }
        });
    }

    // ---------------------------------------------------------------- 个人补全词条 / 屏蔽表：改完马上同步

    private FileSystemWatcher? _lightWatcher;
    private CancellationTokenSource? _lightCts;
    /// <summary>轻量同步自己写文件引起的变动不再触发上传</summary>
    private DateTime _lightIgnoreUntilUtc = DateTime.MinValue;

    private void StartLightWatcher()
    {
        try
        {
            Directory.CreateDirectory(Paths.RimeUserDir);
            var w = new FileSystemWatcher(Paths.RimeUserDir, "ifb_*.txt")
            {
                NotifyFilter = NotifyFilters.LastWrite | NotifyFilters.FileName | NotifyFilters.Size,
                IncludeSubdirectories = false
            };
            FileSystemEventHandler h = (_, e) => OnLightFileChanged(e.Name);
            w.Changed += h;
            w.Created += h;
            w.Renamed += (_, e) => OnLightFileChanged(e.Name);
            w.EnableRaisingEvents = true;
            _lightWatcher = w;
        }
        catch
        {
            // Rime 目录不可监视时只靠手动 / 每日同步
        }
    }

    private void OnLightFileChanged(string? name)
    {
        if (name == null || !WebDavService.LightFiles.Contains(name)) return;
        if (DateTime.UtcNow < _lightIgnoreUntilUtc) return;
        if (_isExplicitExit || !AppSettingsService.Load().AutoSyncDaily) return;
        // 记事本保存会连发几次事件：合并成一次
        ScheduleLightSync(TimeSpan.FromSeconds(2), "push");
    }

    private void ScheduleLightSync(TimeSpan delay, string why)
    {
        var cts = new CancellationTokenSource();
        Interlocked.Exchange(ref _lightCts, cts)?.Cancel();
        _ = Task.Run(async () =>
        {
            try
            {
                await Task.Delay(delay, cts.Token);
                // 完整同步正在跑就不插队（它本来就包含这两个文件）
                if (_isExplicitExit || !await OperationGate.WaitAsync(0)) return;
                try
                {
                    _lightIgnoreUntilUtc = DateTime.MaxValue;
                    var res = await WebDavService.SyncLightAsync(cts.Token);
                    if (res != null && res.Downloaded > 0)
                        await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshExternalState());
                }
                finally
                {
                    _lightIgnoreUntilUtc = DateTime.UtcNow.AddSeconds(3);
                    OperationGate.Release();
                }
            }
            catch
            {
                // 网络不通等：静默，下次保存 / 通知 / 每日同步再来（why 仅用于调试）
                _ = why;
            }
        });
    }

    private async Task RunTrayWebDavSyncAsync()
    {
        if (!await OperationGate.WaitAsync(0))
        {
            _trayIcon?.ShowBalloonTip(2500, "Ifboard", "当前已有任务正在执行，请稍后再试。", WinForms.ToolTipIcon.Info);
            return;
        }

        try
        {
            var cfg = WebDavService.LoadConfig();
            if (!CloudStore.Available && (string.IsNullOrWhiteSpace(cfg.User) || string.IsNullOrWhiteSpace(cfg.Password)))
            {
                _trayIcon?.ShowBalloonTip(3000, "Ifboard", "尚未配置云中转或 WebDAV，请在控制中心填写。", WinForms.ToolTipIcon.Info);
                await Dispatcher.InvokeAsync(ShowMainWindow);
                return;
            }

            var res = await WebDavService.SyncUserDbAsync(cfg);
            var settingsPart = (res.SettingsUploaded > 0 || res.SettingsDownloaded > 0)
                ? $"；设置上传 {res.SettingsUploaded} 项，拉取 {res.SettingsDownloaded} 项"
                : "";
            if (res.CompletionsSynced) settingsPart += "（含个人补全词条）";
            _trayIcon?.ShowBalloonTip(
                3000,
                "Ifboard 云端同步完成",
                $"词库上传 {res.Uploaded} 份，合并下载 {res.Downloaded} 份{settingsPart}",
                WinForms.ToolTipIcon.Info
            );
            await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshExternalState());
        }
        catch (Exception ex)
        {
            _trayIcon?.ShowBalloonTip(4000, "Ifboard 同步失败", ex.Message, WinForms.ToolTipIcon.Error);
        }
        finally
        {
            OperationGate.Release();
            ScheduleHiddenWindowRelease();
            ScheduleTrayTrim(aggressive: false, delayMs: 400);
        }
    }

    private async Task SwitchWeaselThemeFromTrayAsync(ThemePresetKind kind)
    {
        if (!await OperationGate.WaitAsync(0))
        {
            _trayIcon?.ShowBalloonTip(2500, "Ifboard", "当前已有部署或同步任务正在执行，请稍后再试。", WinForms.ToolTipIcon.Info);
            return;
        }

        try
        {
            var settings = AppSettingsService.Load();
            settings.WeaselTheme = kind;
            AppSettingsService.Save(settings);
            WeaselSkinService.WriteWeaselCustomYaml(settings);
            await RimeProcessService.DeployAsync();
            await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshExternalState());
        }
        catch (Exception ex)
        {
            _trayIcon?.ShowBalloonTip(3500, "Ifboard 切换皮肤失败", ex.Message, WinForms.ToolTipIcon.Error);
        }
        finally
        {
            OperationGate.Release();
            ScheduleHiddenWindowRelease();
            ScheduleTrayTrim(aggressive: false, delayMs: 400);
        }
    }

    private void EnsureImeIconCustomConfigOnStartup(AppSettings settings)
    {
        try
        {
            var customExists = File.Exists(Paths.WeaselCustomYaml);
            var customText = customExists ? File.ReadAllText(Paths.WeaselCustomYaml, Encoding.UTF8) : string.Empty;
            var wantedTip = settings.ShowAsciiSwitchTip ? "true" : "false";
            var customOk = customExists &&
                           customText.Contains($"show_notifications: {wantedTip}", StringComparison.OrdinalIgnoreCase) &&
                           customText.Contains("style/display_tray_icon: false", StringComparison.OrdinalIgnoreCase);

            // 仅检查 custom 不够：若上次部署未完成，build\weasel.yaml 仍是旧值，必须重新 /deploy
            var buildYaml = Path.Combine(Paths.RimeUserDir, "build", "weasel.yaml");
            var buildOk = File.Exists(buildYaml) &&
                          File.ReadLines(buildYaml, Encoding.UTF8)
                              .Any(l => l.Trim().Equals($"show_notifications: {wantedTip}", StringComparison.OrdinalIgnoreCase));

            if (customOk && buildOk)
                return;

            _ = Task.Run(async () =>
            {
                if (!await OperationGate.WaitAsync(0)) return;
                try
                {
                    if (!customOk)
                        WeaselSkinService.WriteWeaselCustomYaml(settings);
                    await RimeProcessService.DeployAsync();
                }
                catch
                {
                    // 启动自愈静默容错
                }
                finally
                {
                    OperationGate.Release();
                    ScheduleTrayTrim(aggressive: false, delayMs: 400);
                }
            });
        }
        catch
        {
            // 启动自愈检查异常静默忽略
        }
    }

    /// <summary>老用户升级后不用手动保存：缺少「打拼音时 Ctrl+A / Ctrl+Z」处理器就补上并部署一次</summary>
    private async Task EnsureSelectAllOnStartupAsync()
    {
        try
        {
            await Task.Delay(4000);
            if (!RimeConfigService.EnsureSelectAllInstalled()) return;
            await OperationGate.WaitAsync();
            try { await RimeProcessService.DeployAsync(); }
            finally
            {
                OperationGate.Release();
                ScheduleTrayTrim(aggressive: false, delayMs: 400);
            }
        }
        catch
        {
            // 自愈失败不影响其他功能
        }
    }

    private async Task ToggleTaskbarImeIconFromTrayAsync()
    {
        if (!await OperationGate.WaitAsync(0))
        {
            _trayIcon?.ShowBalloonTip(2500, "Ifboard", "当前已有部署或同步任务正在执行，请稍后再试。", WinForms.ToolTipIcon.Info);
            return;
        }

        try
        {
            var settings = AppSettingsService.Load();
            settings.ShowTaskbarImeIcon = !settings.ShowTaskbarImeIcon;
            AppSettingsService.Save(settings);
            var showTaskbarIcon = settings.ShowTaskbarImeIcon;
            await Task.Run(() => RimeProcessService.ApplyTaskbarImeIconState(showTaskbarIcon));
            WeaselSkinService.WriteWeaselCustomYaml(settings);
            await RimeProcessService.DeployAsync();
            await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshImeIconChecksFromSettings(settings));
            _trayIcon?.ShowBalloonTip(
                2500,
                "Ifboard 任务栏「中 / 英」图标设置已更新",
                settings.ShowTaskbarImeIcon ? "已开启任务栏右下角「中 / 英」状态图标。" : "已关闭任务栏右下角「中 / 英」状态图标。",
                WinForms.ToolTipIcon.Info
            );
        }
        catch (Exception ex)
        {
            _trayIcon?.ShowBalloonTip(3500, "Ifboard 更新图标设置失败", ex.Message, WinForms.ToolTipIcon.Error);
        }
        finally
        {
            OperationGate.Release();
            ScheduleHiddenWindowRelease();
            ScheduleTrayTrim(aggressive: false, delayMs: 400);
        }
    }

    private async Task StartClipboardSyncThenTrimAsync()
    {
        await ClipboardSyncService.StartAsync(Dispatcher);
        // 同步服务在启动裁剪之后才建立（密钥推导、网络与网盘连接），这里再裁剪一次，保持托盘常驻占用低
        ScheduleTrayTrim(aggressive: true, delayMs: 15000);
    }

    public async Task ToggleClipboardSyncAsync()
    {
        var settings = AppSettingsService.Load();
        settings.ClipboardSyncEnabled = !settings.ClipboardSyncEnabled;
        AppSettingsService.Save(settings);
        var status = await ClipboardSyncService.StartAsync(Dispatcher);
        ScheduleTrayTrim(aggressive: true, delayMs: 15000);
        await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshClipboardSyncUi());
        _trayIcon?.ShowBalloonTip(
            2500,
            settings.ClipboardSyncEnabled ? "剪贴板同步已开启" : "剪贴板同步已关闭",
            settings.ClipboardSyncEnabled ? status : "手机与电脑之间不再同步复制内容。",
            WinForms.ToolTipIcon.Info);
    }

    private async Task ToggleAsciiSwitchTipFromTrayAsync()
    {
        if (!await OperationGate.WaitAsync(0))
        {
            _trayIcon?.ShowBalloonTip(2500, "Ifboard", "当前已有部署或同步任务正在执行，请稍后再试。", WinForms.ToolTipIcon.Info);
            return;
        }

        try
        {
            var settings = AppSettingsService.Load();
            settings.ShowAsciiSwitchTip = !settings.ShowAsciiSwitchTip;
            AppSettingsService.Save(settings);
            WeaselSkinService.WriteWeaselCustomYaml(settings);
            await RimeProcessService.DeployAsync();
            await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshImeIconChecksFromSettings(settings));
            _trayIcon?.ShowBalloonTip(
                2500,
                "Ifboard 切换「中 / 英」浮动提示设置已更新",
                settings.ShowAsciiSwitchTip ? "已开启切换中英文时的浮动「中 / 英」提示图标。" : "已关闭切换中英文时的浮动「中 / 英」提示图标。",
                WinForms.ToolTipIcon.Info
            );
        }
        catch (Exception ex)
        {
            _trayIcon?.ShowBalloonTip(3500, "Ifboard 更新浮动提示设置失败", ex.Message, WinForms.ToolTipIcon.Error);
        }
        finally
        {
            OperationGate.Release();
            ScheduleHiddenWindowRelease();
            ScheduleTrayTrim(aggressive: false, delayMs: 400);
        }
    }

    private async Task SafeDeployFromTrayAsync()
    {
        if (!await OperationGate.WaitAsync(0))
        {
            _trayIcon?.ShowBalloonTip(2500, "Ifboard", "当前已有任务正在执行，请稍后再试。", WinForms.ToolTipIcon.Info);
            return;
        }

        try
        {
            await RimeProcessService.DeployAsync();
            _trayIcon?.ShowBalloonTip(2500, "Ifboard", "小狼毫已重新部署生效。", WinForms.ToolTipIcon.Info);
        }
        catch (Exception ex)
        {
            _trayIcon?.ShowBalloonTip(3500, "Ifboard 部署失败", ex.Message, WinForms.ToolTipIcon.Error);
        }
        finally
        {
            OperationGate.Release();
            ScheduleHiddenWindowRelease();
            ScheduleTrayTrim(aggressive: false, delayMs: 400);
        }
    }

    private void OnSystemPreferenceChanged(object sender, UserPreferenceChangedEventArgs e)
    {
        if (e.Category is not (UserPreferenceCategory.General or UserPreferenceCategory.Color or UserPreferenceCategory.VisualStyle))
            return;

        _themeDebounceCts?.Cancel();
        var cts = new CancellationTokenSource();
        _themeDebounceCts = cts;

        _ = Task.Run(async () =>
        {
            try
            {
                await Task.Delay(900, cts.Token);
                await OperationGate.WaitAsync(cts.Token);
                try
                {
                    var settings = AppSettingsService.Load();
                    await Dispatcher.InvokeAsync(() =>
                    {
                        WarmPaperPalette.ApplyToResources(Resources, settings.UiMode);
                        _mainWindow?.RefreshSystemThemePreview();
                    });

                    if (settings.WeaselTheme == ThemePresetKind.SystemAccent && settings.AutoFollowSystemAccentTray)
                    {
                        WeaselSkinService.WriteWeaselCustomYaml(settings);
                        await RimeProcessService.DeployAsync();
                    }
                }
                finally
                {
                    OperationGate.Release();
                    ScheduleHiddenWindowRelease();
                }
            }
            catch (OperationCanceledException)
            {
                // 防抖取消正常忽略
            }
            catch
            {
                // 系统主题变更静默容错
            }
        });
    }
}
