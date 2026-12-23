using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Threading;
using IfboardWin.Services;

namespace IfboardWin.Theme;

/// <summary>
/// 窗口第一次出现时不闪：WPF 是先把空窗口摆上来，再画内容，中间会露出一块白底、标题栏也会先白再变色。
/// 这里先把窗口遮住（系统照常画它，只是不显示），标题栏颜色定好、第一帧画完再露出来。
/// </summary>
public static class WindowReveal
{
    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(nint hwnd, int attr, ref int value, int size);

    [DllImport("dwmapi.dll")]
    private static extern int DwmFlush();

    private const int Cloak = 13; // DWMWA_CLOAK

    private static readonly HashSet<Window> Hidden = [];

    /// <summary>窗口还遮着，没露出来</summary>
    public static bool IsHidden(Window window) => Hidden.Contains(window);

    /// <summary>在窗口的构造函数里调用</summary>
    public static void Attach(Window window)
    {
        window.SourceInitialized += (_, _) =>
        {
            TitleBarTheme.Apply(window, AppSettingsService.Load().UiMode);
            Set(window, true);
            // 第一帧迟迟没画完（显卡忙、驱动异常）也不能一直藏着
            var fallback = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(1500) };
            fallback.Tick += (_, _) => { fallback.Stop(); Set(window, false); };
            fallback.Start();
            window.ContentRendered += (_, _) =>
            {
                fallback.Stop();
                Set(window, false);
            };
        };
        // 点关闭只是藏起来，再打开时系统也会先摆一帧白底：藏起来以后重新遮上，下次画好再露
        window.IsVisibleChanged += (_, _) =>
        {
            if (!window.IsVisible)
                window.Dispatcher.BeginInvoke(() => { if (!window.IsVisible) Set(window, true); }, DispatcherPriority.ApplicationIdle);
            else if (window.IsLoaded && IsHidden(window))
                RevealAfterFrames(window);
        };
        window.Closed += (_, _) => Hidden.Remove(window);
    }

    /// <summary>看到内容真的画出来了再露；最多等半秒，画不出来交给 RenderGuard 处理</summary>
    private static void RevealAfterFrames(Window window)
    {
        var frames = 0;
        var started = Environment.TickCount64;
        void Tick(object? sender, EventArgs e)
        {
            if (Environment.TickCount64 - started < 500)
            {
                if (++frames < 3) return;
                try { if (RenderGuard.IsBlank(new WindowInteropHelper(window).Handle)) return; } catch { }
            }
            System.Windows.Media.CompositionTarget.Rendering -= Tick;
            try { _ = DwmFlush(); } catch { } // 等桌面把这一帧合成进去
            Set(window, false);
        }
        System.Windows.Media.CompositionTarget.Rendering += Tick;
    }

    private static void Set(Window window, bool on)
    {
        if (on) Hidden.Add(window);
        else if (!Hidden.Remove(window)) return;
        var hwnd = new WindowInteropHelper(window).Handle;
        if (hwnd == nint.Zero) return;
        var value = on ? 1 : 0;
        try { _ = DwmSetWindowAttribute(hwnd, Cloak, ref value, sizeof(int)); } catch { }
    }
}
