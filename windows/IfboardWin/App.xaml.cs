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
    private static extern bool SetWindowPos(nint hWnd, nint after, int x, int y, int cx, int cy, uint flags);

    private const int SwRestore = 9;
    private const int AsfwAny = -1;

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

        if (e.Args.Contains("--prepare"))
        {
            PrepareForInstall(firstInstall: e.Args.Contains("--first-install"));
            Shutdown();
            return;
        }
        if (Elevation.RelaunchAsNormalUser(e.Args))
        {
            Shutdown();
            return;
        }
        var args = Elevation.StripFlag(e.Args);

        if (args.Any(a => string.Equals(a, "--quit", StringComparison.OrdinalIgnoreCase)))
        {
            ForwardArgsToExistingInstance(args);
            Shutdown();
            return;
        }

        InstallCrashHandlers();

        bool createdNew;
        try
        {
            _singleMutex = new Mutex(true, MutexName, out createdNew);
        }
        catch (UnauthorizedAccessException)
        {
            // 已经有一份以管理员身份运行的在占着：普通权限连不上它，只能告诉用户怎么办
            if (!args.Any(a => string.Equals(a, "--tray", StringComparison.OrdinalIgnoreCase)))
                System.Windows.MessageBox.Show(
                    "Ifboard 已经在以管理员身份运行。\n\n请在任务管理器里结束「Ifboard」，再重新打开。",
                    "Ifboard", MessageBoxButton.OK, MessageBoxImage.Information);
            Shutdown();
            return;
        }
        if (!createdNew)
        {
            ForwardArgsToExistingInstance(args);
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
        WarmPaperPalette.ApplyToResources(Resources, settings);
        AppSettingsService.RefreshAutoStartPath();
        // 默认不改动系统任务栏；仅当用户主动关闭任务栏图标时，启动时重新应用（防止 Windows 更新后复原）
        if (!settings.ShowTaskbarImeIcon)
            _ = Task.Run(() => RimeProcessService.ApplyTaskbarImeIconState(false));
        TitleBarTheme.Install();
        Theme.RenderGuard.Install();
        EnsureImeIconCustomConfigOnStartup(settings);
        _ = Task.Run(EnsureSelectAllOnStartupAsync);
        _ = Task.Run(FontFiles.DeleteLeftovers); // 上次删皮肤时被占着的字体文件

        // 任务栏图标的右键列表要问一圈系统，放到窗口出来以后
        Dispatcher.BeginInvoke(() => ConfigureJumpList(AppSettingsService.Load()), DispatcherPriority.ApplicationIdle);
        _ = Task.Run(() => Features.SyncSendToShortcut(settings));
        InitializeTrayIcon();
        OneDriveService.LoadSaved();
        TransferWindow.HookEvents();
        SyncClipboardFeatureRuntime(settings);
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
        // 加密连接：剪贴板同步或文件传输任何一个在用就启动
        if (Features.ConnectionNeeded(settings))
            _ = StartClipboardSyncThenTrimAsync();

        var startInTray = args.Any(a => string.Equals(a, "--tray", StringComparison.OrdinalIgnoreCase)) || IsSendCommand(args);
        if (IsSendCommand(args)) ExecuteStartupCommand(args);
        if (startInTray)
        {
            // 冷启动纯托盘模式下延迟裁剪工作集，保持极低后台占用
            ScheduleTrayTrim(aggressive: true, delayMs: 1200);
            FullSpeed.EndAfter(TimeSpan.FromSeconds(1));
        }
        else
        {
            ExecuteStartupCommand(args);
        }
    }

    private readonly Queue<long> _recentErrors = new();

    /// <summary>
    /// 某个按钮或后台任务出错时记日志并继续：托盘程序管着剪贴板和同步，不该因为一次点击失败整个退出。
    /// 10 秒内连着出错超过 5 次说明已经停不下来，交给系统结束。
    /// </summary>
    private void InstallCrashHandlers()
    {
        DispatcherUnhandledException += (_, e) =>
        {
            LogCrash("界面", e.Exception);
            var now = Environment.TickCount64;
            _recentErrors.Enqueue(now);
            while (_recentErrors.Count > 0 && now - _recentErrors.Peek() > 10_000) _recentErrors.Dequeue();
            if (_recentErrors.Count > 5) return;
            e.Handled = true;
            if (_recentErrors.Count == 1)
                try { ShowTrayNotification("刚才的操作没有完成", e.Exception.Message, isError: true); } catch { }
        };
        AppDomain.CurrentDomain.UnhandledException += (_, e) => LogCrash("致命", e.ExceptionObject as Exception);
        TaskScheduler.UnobservedTaskException += (_, e) =>
        {
            LogCrash("后台", e.Exception);
            e.SetObserved();
        };
    }

    private static void LogCrash(string where, Exception? ex)
    {
        try
        {
            Directory.CreateDirectory(Paths.IfboardDataDir);
            var file = Path.Combine(Paths.IfboardDataDir, "error.log");
            if (File.Exists(file) && new FileInfo(file).Length > 512 * 1024) File.Delete(file);
            File.AppendAllText(file, $"{DateTime.Now:yyyy-MM-dd HH:mm:ss} v{Paths.AppVersion} [{where}] {ex}\n\n");
        }
        catch
        {
            // 写不了日志也不能再抛
        }
    }

    private TransferWindow? _transferWindow;
    private ClipPanelWindow? _clipPanel;
    private bool _clipPanelToggling;

    /// <summary>启动后在屏幕外预创建并预热剪贴板面板（不抢焦点、不闪烁）</summary>
    private void PrewarmClipPanel()
    {
        if (_isExplicitExit || _clipPanel != null || !Features.ClipboardEnabled()) return;
        try
        {
            _clipPanel = new ClipPanelWindow();
            _clipPanel.Prewarm();
        }
        catch
        {
            // 预热失败不阻塞启动，首次打开时按需创建
        }
    }

    private void SyncClipboardFeatureRuntime(AppSettings settings)
    {
        ClipboardSyncService.SetLocalMonitor(settings.ClipboardFeatureEnabled, Dispatcher);
        if (settings.ClipboardFeatureEnabled)
        {
            if (_clipPanel == null)
                Dispatcher.BeginInvoke(PrewarmClipPanel, DispatcherPriority.ApplicationIdle);
        }
        else
        {
            CloseClipPanelIfOpen();
        }
        ApplyHotkeys(settings);
    }

    public void CloseClipPanelIfOpen()
    {
        if (_clipPanel == null) return;
        try
        {
            _clipPanel.AllowClose = true;
            _clipPanel.Close();
        }
        catch { }
        _clipPanel = null;
    }

    public void ShowClipPanel()
    {
        if (_isExplicitExit || _clipPanelToggling || !Features.ClipboardEnabled()) return;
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
            _clipPanel.ShowPanel();
        }
        finally
        {
            _clipPanelToggling = false;
        }
    }

    /// <summary>打开（或切到）传输文件窗口；staged 为「发送到」带来的待发文件</summary>
    public void ShowTransferWindow(IReadOnlyCollection<string>? staged)
    {
        var settings = AppSettingsService.Load();
        if (!Features.TransferEnabled(settings))
        {
            ShowTrayNotification("文件传输已关闭", "如需收发文件，请在「Ifboard 控制中心 → 同步与传输」中开启文件传输。");
            return;
        }
        if (!ClipboardSyncService.IsPaired)
        {
            ShowTrayNotification("尚未配对设备", "请先在「Ifboard 控制中心 → 同步与传输」中完成配对。");
            ShowMainWindow();
            return;
        }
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

    public void CloseTransferWindowIfOpen()
    {
        if (_transferWindow == null) return;
        try { _transferWindow.Close(); } catch { }
        _transferWindow = null;
    }

    /// <summary>同步开关、剪贴板开关、配对状态或同步配置变化后，同步刷新运行时状态、跳转列表和系统「发送到」入口</summary>
    public void RefreshFeatureEntries()
    {
        var settings = AppSettingsService.Load();
        SyncClipboardFeatureRuntime(settings);
        if (!Features.ConnectionNeeded(settings))
            ClipboardSyncService.Stop();
        else if (ClipboardSyncService.Current == null)
            _ = StartClipboardSyncThenTrimAsync();
        if (!Features.TransferAvailable(settings))
            CloseTransferWindowIfOpen();
        _mainWindow?.RefreshHotkeyUi();
        ConfigureJumpList(settings);
        _ = Task.Run(() => Features.SyncSendToShortcut(settings, allowRemoveOutsideInstallDir: true));
    }

    public void ShowMainWindow() => ShowMainWindow(startGrammarDownload: false);

    public void ShowMainWindow(bool startGrammarDownload)
    {
        _trimCts?.Cancel();
        _releaseTimer?.Stop();
        FullSpeed.Begin();
        FullSpeed.EndAfter(TimeSpan.FromSeconds(3));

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
                    ShowTrayNotification("Ifboard 后台运行中", "任务将在后台继续，完成后发送通知。");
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
        ClipboardSyncService.SetLocalMonitor(false, Dispatcher);
        DisposeHotkeys();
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

    /// <summary>已经有一份在运行时把命令转告给它，返回 true；没有（或权限不同，看不到）时返回 false，照常启动</summary>
    internal static bool ForwardIfRunning(string[] args)
    {
        try
        {
            if (!Mutex.TryOpenExisting(MutexName, out var running)) return false;
            running.Dispose();
        }
        catch
        {
            return false;
        }
        AllowSetForegroundWindow(AsfwAny); // 现在是用户刚点的这个进程能抢到前台，把资格让给那一份
        ForwardArgsToExistingInstance(args);
        return true;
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

    private void ConfigureJumpList(AppSettings? settings = null)
    {
        try
        {
            var exePath = Process.GetCurrentProcess().MainModule?.FileName ?? Environment.ProcessPath;
            if (string.IsNullOrEmpty(exePath)) return;

            settings ??= AppSettingsService.Load();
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
            if (Features.TransferAvailable(settings))
            {
                jumpList.JumpItems.Add(new JumpTask
                {
                    Title = "传输文件（手机 ⇄ 电脑）",
                    Description = "选择设备，发送或接收文件",
                    ApplicationPath = exePath,
                    Arguments = "--transfer",
                    IconResourcePath = exePath,
                    CustomCategory = "快捷操作"
                });
            }
            if (Features.DictSyncAvailable(settings))
            {
                jumpList.JumpItems.Add(new JumpTask
                {
                    Title = "立即同步词库与设置",
                    Description = "同步本机词频、个人设置与短语到其他设备",
                    ApplicationPath = exePath,
                    Arguments = "--sync",
                    IconResourcePath = exePath,
                    CustomCategory = "快捷操作"
                });
            }
            jumpList.JumpItems.Add(new JumpTask
            {
                Title = "切换：陶土橙皮肤",
                Description = "应用默认暖纸陶土橙候选窗",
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
                Title = "重新部署",
                Description = "重新加载输入方案、词库与外观皮肤",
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
            Text = "Ifboard",
            Visible = AppSettingsService.Load().ShowTrayIcon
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
        WarmPaperPalette.ApplyToResources(Resources, settings);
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

        var hasFeatureItem = false;
        void AddFeatureItem(MenuItem item)
        {
            if (!hasFeatureItem)
            {
                menu.Items.Add(MakeSep());
                hasFeatureItem = true;
            }
            menu.Items.Add(item);
        }

        if (Features.TransferAvailable(settings))
            AddFeatureItem(MakeItem("传输文件…" + HotkeySuffix(Hotkeys.Transfer, settings), () => ShowTransferWindow(null)));
        if (Features.ClipPanelAvailable(settings))
            AddFeatureItem(MakeItem("剪贴板面板" + HotkeySuffix(Hotkeys.Clip, settings), ShowClipPanel));
        if (Features.DictSyncAvailable(settings))
            AddFeatureItem(MakeItem("立即同步词库与设置", () => _ = RunTrayWebDavSyncAsync(), isEnabled: !busy));
        if (Features.ClipSyncAvailable(settings))
        {
            AddFeatureItem(MakeItem(
                settings.ClipboardSyncEnabled ? $"剪贴板同步：{ClipboardSyncService.Status}" : "剪贴板同步（手机 ⇄ 电脑）",
                () => _ = ToggleClipboardSyncAsync(), isChecked: settings.ClipboardSyncEnabled));
        }

        menu.Items.Add(MakeSep());
        menu.Items.Add(MakeItem("重新部署", () => _ = SafeDeployFromTrayAsync(), isEnabled: !busy));
        menu.Items.Add(MakeSep());
        menu.Items.Add(MakeItem("退出 Ifboard", ExitApplication));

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

        menuHost.Show();

        // 用物理像素摆到光标下：几块屏幕缩放不同时，先换算成 WPF 单位再摆会跑到别的屏幕上
        var hostHwnd = new WindowInteropHelper(menuHost).EnsureHandle();
        SetWindowPos(hostHwnd, -1, pt.X - 1, pt.Y - 1, 0, 0, 0x0001 | 0x0010); // NOSIZE | NOACTIVATE
        AllowSetForegroundWindow(AsfwAny);
        SetForegroundWindow(hostHwnd);

        menu.PlacementTarget = menuHost;
        menu.Placement = PlacementMode.MousePoint;
        menu.IsOpen = true;
    }

    private DispatcherTimer? _balloonTimer;

    /// <summary>设置里开关任务栏右下角的 Ifboard 图标，马上生效</summary>
    public void ApplyTrayIconVisible(bool visible)
    {
        _balloonTimer?.Stop();
        if (_trayIcon != null) _trayIcon.Visible = visible;
    }

    /// <summary>
    /// 系统通知要挂在图标上才弹得出来：图标平时藏着时，先露出来弹通知，过一会儿再藏回去。
    /// </summary>
    private void ShowBalloon(int timeoutMs, string title, string text, WinForms.ToolTipIcon icon)
    {
        if (!Dispatcher.CheckAccess())
        {
            Dispatcher.BeginInvoke(() => ShowBalloon(timeoutMs, title, text, icon));
            return;
        }
        if (_trayIcon == null || _isExplicitExit) return;

        if (!_trayIcon.Visible) _trayIcon.Visible = true;
        _trayIcon.ShowBalloonTip(timeoutMs, title, text, icon);

        if (_balloonTimer == null)
        {
            _balloonTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(12) };
            _balloonTimer.Tick += (_, _) =>
            {
                // 用户正好点开了图标菜单：等下一轮再藏
                if (_trayMenu is { IsOpen: true }) return;
                _balloonTimer.Stop();
                if (_trayIcon != null) _trayIcon.Visible = AppSettingsService.Load().ShowTrayIcon;
            };
        }
        _balloonTimer.Stop();
        _balloonTimer.Start();
    }

    public void ShowTrayNotification(string title, string message, bool isError = false)
    {
        if (_isExplicitExit) return;
        Dispatcher.BeginInvoke(() =>
        {
            ShowBalloon(
                isError ? 4000 : 3000,
                title,
                message,
                isError ? WinForms.ToolTipIcon.Error : WinForms.ToolTipIcon.Info
            );
        });
    }

    private void StartBackgroundMaintenance()
    {
        // 每 1 分钟检查一次纯内存调度条件，确保固定时间点（HH:mm）与短间隔（30 分钟）准时触发
        _autoBgTimer = new DispatcherTimer { Interval = TimeSpan.FromMinutes(1) };
        _autoBgTimer.Tick += (_, _) => _ = TryAutoDailySyncAsync();
        _autoBgTimer.Tick += (_, _) => PinSync.Check(TimeSpan.FromMinutes(30));
        _autoBgTimer.Start();
        ClipboardSyncService.CloudFilesChanged += OnCloudFilesChanged;
        PinSync.Restore();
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

    /// <summary>自动同步失败后隔一阵再试，免得断网时每分钟重连一次；睡眠唤醒后网络还没好也靠它重试</summary>
    private static readonly TimeSpan AutoSyncRetryDelay = TimeSpan.FromMinutes(10);
    private long _autoSyncRetryAtTick;

    private async Task TryAutoDailySyncAsync()
    {
        if (_isExplicitExit || Environment.TickCount64 < _autoSyncRetryAtTick) return;
        var settings = AppSettingsService.Load();
        if (!Features.SyncEnabled(settings)) return;

        var cfg = WebDavService.LoadConfig();
        if (!WebDavService.IsAnySyncConfigured(cfg, settings))
            return;

        var appVersion = typeof(App).Assembly.GetName().Version?.ToString() ?? "";
        var lastSyncMs = Math.Max(settings.LastSyncUnixMs, cfg.LastSyncUnixMs);
        var isMetered = settings.AutoSyncWifiOnly && SyncPolicy.IsMeteredNetwork();
        if (!SyncPolicy.ShouldAutoSync(settings, lastSyncMs, DateTimeOffset.Now, isMetered, appVersion))
            return;
        // 同步会让输入法暂停输入：等用户空闲了再做，计时器每分钟会再来看
        if (!UserIdle.IdleEnoughForSync)
            return;

        if (!await OperationGate.WaitAsync(0))
            return;

        try
        {
            await WebDavService.SyncUserDbAsync(cfg);
            await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshExternalState());
        }
        catch
        {
            _autoSyncRetryAtTick = Environment.TickCount64 + (long)AutoSyncRetryDelay.TotalMilliseconds;
        }
        finally
        {
            OperationGate.Release();
            ScheduleHiddenWindowRelease();
            ScheduleTrayTrim(aggressive: false, delayMs: 400);
        }
    }

    // 中转通知「别的设备写入了词库 / 设置」：等用户空闲再同步，两次至少隔 4 小时；
    // 这次同步的上传不再通知别的设备（CloudStore.Quiet），否则几台设备会一直互相触发
    private static readonly TimeSpan NotifySyncCooldown = TimeSpan.FromHours(4);
    private DateTime _lastNotifySyncUtc = DateTime.MinValue;
    private int _notifySyncPending;

    private void OnCloudFilesChanged()
    {
        var settings = AppSettingsService.Load();
        if (_isExplicitExit || !CloudStore.Available || !Features.SyncEnabled(settings)) return;
        if (!settings.AutoSyncDaily || settings.PendingRestoreSyncChoice) return;
        if (settings.AutoSyncWifiOnly && SyncPolicy.IsMeteredNetwork()) return;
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
                // 用户在打字就往后推，直到键盘鼠标闲置够久
                while (!_isExplicitExit && UserIdle.Elapsed is var idle && idle < UserIdle.SyncThreshold)
                    await Task.Delay(UserIdle.SyncThreshold - idle + TimeSpan.FromSeconds(5));
                var latest = AppSettingsService.Load();
                if (_isExplicitExit || !Features.SyncEnabled(latest) || latest.PendingRestoreSyncChoice) return;
                if (!await OperationGate.WaitAsync(0)) return;
                try
                {
                    _lastNotifySyncUtc = DateTime.UtcNow;
                    using var quiet = CloudStore.Quiet();
                    await WebDavService.SyncUserDbAsync(WebDavService.LoadConfig());
                    await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshExternalState());
                }
                catch
                {
                    // 后台同步失败静默忽略，下次通知或自动同步再来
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
        if (DateTime.UtcNow < WebDavService.LightFilesIgnoreUntilUtc) return;
        var s = AppSettingsService.Load();
        if (_isExplicitExit || !Features.SyncEnabled(s) || !s.AutoSyncDaily || s.PendingRestoreSyncChoice) return;
        // 记事本或编辑器保存可能连发几次事件：合并成一次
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
                    WebDavService.LightFilesIgnoreUntilUtc = DateTime.MaxValue;
                    var res = await WebDavService.SyncLightAsync(cts.Token);
                    if (res != null && res.Downloaded > 0)
                        await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshExternalState());
                }
                finally
                {
                    WebDavService.LightFilesIgnoreUntilUtc = DateTime.UtcNow.AddSeconds(3);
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
        var settings = AppSettingsService.Load();
        if (!Features.SyncEnabled(settings))
        {
            ShowBalloon(2500, "Ifboard", "同步总开关已关闭。", WinForms.ToolTipIcon.Info);
            return;
        }
        if (settings.PendingRestoreSyncChoice)
        {
            ShowBalloon(3000, "Ifboard", "刚导入过备份，请在控制中心选择以云端还是以备份为准。", WinForms.ToolTipIcon.Info);
            await Dispatcher.InvokeAsync(ShowMainWindow);
            return;
        }

        if (!await OperationGate.WaitAsync(0))
        {
            ShowBalloon(2500, "Ifboard", "当前已有任务正在执行，请稍后再试。", WinForms.ToolTipIcon.Info);
            return;
        }

        try
        {
            var cfg = WebDavService.LoadConfig();
            if (!WebDavService.IsAnySyncConfigured(cfg, settings))
            {
                ShowBalloon(3000, "Ifboard", "尚未配置云同步方式，请在控制中心完成设置。", WinForms.ToolTipIcon.Info);
                await Dispatcher.InvokeAsync(ShowMainWindow);
                return;
            }

            var res = await WebDavService.SyncUserDbAsync(cfg);
            var settingsPart = (res.SettingsUploaded > 0 || res.SettingsDownloaded > 0)
                ? $"；设置上传 {res.SettingsUploaded} 项，拉取 {res.SettingsDownloaded} 项"
                : "";
            if (res.CompletionsSynced) settingsPart += "（含常用语）";
            if (res.ImportedDicts is { } imp && (imp.Uploaded > 0 || imp.Downloaded > 0 || imp.Deleted > 0 || imp.MetadataUpdated > 0))
                settingsPart += $"；导入词库 +{imp.Uploaded}/↓{imp.Downloaded}";
            else if (!string.IsNullOrWhiteSpace(res.ImportedDictError))
                settingsPart += "；导入词库同步失败";
            ShowBalloon(
                3000,
                $"Ifboard 同步完成（{res.Via}）",
                $"词库上传 {res.Uploaded} 份，合并下载 {res.Downloaded} 份{settingsPart}",
                WinForms.ToolTipIcon.Info
            );
            await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshExternalState());
        }
        catch (Exception ex)
        {
            ShowBalloon(4000, "Ifboard 同步失败", ex.Message, WinForms.ToolTipIcon.Error);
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
            ShowBalloon(2500, "Ifboard", "当前已有部署或同步任务正在执行，请稍后再试。", WinForms.ToolTipIcon.Info);
            return;
        }

        try
        {
            var settings = AppSettingsService.Load();
            settings.WeaselTheme = kind;
            settings.SkinId = null;
            AppSettingsService.Save(settings);
            WeaselSkinService.WriteWeaselCustomYaml(settings);
            await RimeProcessService.DeployOrThrowAsync();
            await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshExternalState());
        }
        catch (Exception ex)
        {
            ShowBalloon(3500, "Ifboard 切换皮肤失败", ex.Message, WinForms.ToolTipIcon.Error);
        }
        finally
        {
            OperationGate.Release();
            ScheduleHiddenWindowRelease();
            ScheduleTrayTrim(aggressive: false, delayMs: 400);
        }
    }

    /// <summary>
    /// 安装程序在编译词库之前调用：把启动时会补的配置先补好，词库只编译一次。
    /// 不然控制中心第一次启动会再编译一遍，那十来秒里打字全是英文字母
    /// </summary>
    private static void PrepareForInstall(bool firstInstall)
    {
        try
        {
            var settings = AppSettingsService.Load();
            if (firstInstall && !File.Exists(Paths.SettingsFile))
            {
                settings.FirstGuidePending = true;
                AppSettingsService.Save(settings);
            }
            if (!ImeIconCustomOk(settings)) WeaselSkinService.WriteWeaselCustomYaml(settings);
            RimeConfigService.EnsureSelectAllInstalled();
            WanxiangDictService.Repair();
        }
        catch
        {
            // 没补上也不影响安装，控制中心启动时会再补
        }
    }

    private static bool ImeIconCustomOk(AppSettings settings)
    {
        if (!File.Exists(Paths.WeaselCustomYaml)) return false;
        var text = File.ReadAllText(Paths.WeaselCustomYaml, Encoding.UTF8);
        return text.Contains($"show_notifications: {(settings.ShowAsciiSwitchTip ? "true" : "false")}", StringComparison.OrdinalIgnoreCase) &&
               text.Contains("style/display_tray_icon: false", StringComparison.OrdinalIgnoreCase) &&
               !SkinStyle.NeedsImportedCustomRepair(settings, text);
    }

    private void EnsureImeIconCustomConfigOnStartup(AppSettings settings)
    {
        try
        {
            var wantedTip = settings.ShowAsciiSwitchTip ? "true" : "false";
            var customOk = ImeIconCustomOk(settings);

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
            var changed = RimeConfigService.EnsureSelectAllInstalled();
            if (!changed && !WanxiangDictService.NeedsRepair()) return;
            await OperationGate.WaitAsync();
            try
            {
                try { changed |= await Task.Run(() => WanxiangDictService.Repair()); }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { /* 下次启动再试 */ }
                if (changed) await RimeProcessService.DeployAsync();
            }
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
            ShowBalloon(2500, "Ifboard", "当前已有部署或同步任务正在执行，请稍后再试。", WinForms.ToolTipIcon.Info);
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
            await RimeProcessService.DeployOrThrowAsync();
            await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshImeIconChecksFromSettings(settings));
            ShowBalloon(
                2500,
                "Ifboard 任务栏「中 / 英」图标设置已更新",
                settings.ShowTaskbarImeIcon ? "已开启任务栏右下角「中 / 英」状态图标。" : "已关闭任务栏右下角「中 / 英」状态图标。",
                WinForms.ToolTipIcon.Info
            );
        }
        catch (Exception ex)
        {
            ShowBalloon(3500, "Ifboard 更新图标设置失败", ex.Message, WinForms.ToolTipIcon.Error);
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
        RefreshFeatureEntries();
        ScheduleTrayTrim(aggressive: true, delayMs: 15000);
        await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshClipboardSyncUi());
        ShowBalloon(
            2500,
            settings.ClipboardSyncEnabled ? "剪贴板同步已开启" : "剪贴板同步已关闭",
            settings.ClipboardSyncEnabled ? status : "手机与电脑之间不再同步复制内容。",
            WinForms.ToolTipIcon.Info);
    }

    private async Task ToggleAsciiSwitchTipFromTrayAsync()
    {
        if (!await OperationGate.WaitAsync(0))
        {
            ShowBalloon(2500, "Ifboard", "当前已有部署或同步任务正在执行，请稍后再试。", WinForms.ToolTipIcon.Info);
            return;
        }

        try
        {
            var settings = AppSettingsService.Load();
            settings.ShowAsciiSwitchTip = !settings.ShowAsciiSwitchTip;
            AppSettingsService.Save(settings);
            WeaselSkinService.WriteWeaselCustomYaml(settings);
            await RimeProcessService.DeployOrThrowAsync();
            await Dispatcher.InvokeAsync(() => _mainWindow?.RefreshImeIconChecksFromSettings(settings));
            ShowBalloon(
                2500,
                "Ifboard 切换「中 / 英」浮动提示设置已更新",
                settings.ShowAsciiSwitchTip ? "已开启：切换中英文、换输入方案时会在光标旁提示。" : "已关闭切换时的光标旁提示。",
                WinForms.ToolTipIcon.Info
            );
        }
        catch (Exception ex)
        {
            ShowBalloon(3500, "Ifboard 更新浮动提示设置失败", ex.Message, WinForms.ToolTipIcon.Error);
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
            ShowBalloon(2500, "Ifboard", "当前已有任务正在执行，请稍后再试。", WinForms.ToolTipIcon.Info);
            return;
        }

        try
        {
            await RimeProcessService.DeployOrThrowAsync();
            ShowBalloon(2500, "Ifboard", "已重新部署生效。", WinForms.ToolTipIcon.Info);
        }
        catch (Exception ex)
        {
            ShowBalloon(3500, "Ifboard 部署失败", ex.Message, WinForms.ToolTipIcon.Error);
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
                        WarmPaperPalette.ApplyToResources(Resources, settings);
                        _mainWindow?.RefreshSystemThemePreview();
                        TitleBarTheme.ApplyAll(settings.UiMode);
                    });

                    if (SkinStyle.Active(settings) == null && settings.WeaselTheme == ThemePresetKind.SystemAccent && settings.AutoFollowSystemAccentTray)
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
