using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using IfboardWin.Models;
using IfboardWin.Services;

namespace IfboardWin.Theme;

/// <summary>让每个窗口的系统标题栏跟着界面的深浅色走，不然深色界面顶上会顶着一条白</summary>
public static class TitleBarTheme
{
    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(nint hwnd, int attr, ref int value, int size);

    /// <summary>程序启动时挂一次，之后打开的任何窗口都会自动套上</summary>
    public static void Install() =>
        EventManager.RegisterClassHandler(typeof(Window), FrameworkElement.LoadedEvent,
            new RoutedEventHandler((s, _) => Apply((Window)s, AppSettingsService.Load().UiMode)));

    /// <summary>切换主题后刷新已经打开的窗口</summary>
    public static void ApplyAll(UiThemeMode mode)
    {
        foreach (Window w in System.Windows.Application.Current.Windows) Apply(w, mode);
    }

    public static void Apply(Window window, UiThemeMode mode)
    {
        try
        {
            if (window.WindowStyle == WindowStyle.None) return;
            var hwnd = new WindowInteropHelper(window).Handle;
            if (hwnd == nint.Zero) return;
            var dark = WarmPaperPalette.IsDarkActive(mode);
            var useDark = dark ? 1 : 0;
            _ = DwmSetWindowAttribute(hwnd, 20, ref useDark, sizeof(int)); // DWMWA_USE_IMMERSIVE_DARK_MODE
            var caption = dark ? 0x0015 << 16 | 0x1718 : 0x00F5F9FA; // 和画布同色，COLORREF 0x00BBGGRR
            _ = DwmSetWindowAttribute(hwnd, 35, ref caption, sizeof(int));
        }
        catch
        {
            // 旧系统不支持就保持原样
        }
    }
}
