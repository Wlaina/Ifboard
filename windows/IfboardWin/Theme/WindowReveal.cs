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
