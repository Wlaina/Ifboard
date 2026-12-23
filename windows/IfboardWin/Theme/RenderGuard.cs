using System.Drawing;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Threading;

namespace IfboardWin.Theme;

/// <summary>
/// 显卡驱动出毛病时，WPF 窗口会是一整片白，什么都看不见。窗口显示后看一眼画出来没有，
/// 没有就改用软件绘制（多占一点处理器，但能用）。只在这次运行里有效，下次启动再试显卡。
/// </summary>
public static class RenderGuard
{
    [DllImport("user32.dll")]
    private static extern bool PrintWindow(nint hwnd, nint hdc, uint flags);

    [DllImport("user32.dll")]
    private static extern bool GetWindowRect(nint hwnd, out Rect rect);

    [StructLayout(LayoutKind.Sequential)]
    private struct Rect { public int Left, Top, Right, Bottom; }

    private const uint RenderFullContent = 2;

    private static bool Software => RenderOptions.ProcessRenderMode == RenderMode.SoftwareOnly;

    private static bool _fine;

    /// <summary>程序启动时挂一次，之后打开的窗口都会检查</summary>
    public static void Install() =>
        EventManager.RegisterClassHandler(typeof(Window), FrameworkElement.LoadedEvent,
            new RoutedEventHandler((s, _) => Watch((Window)s)));

    /// <summary>等第一帧画完（约半秒）再看</summary>
    public static void Watch(Window window)
    {
        if (Software || _fine) return;
        var timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(450) };
        timer.Tick += (_, _) =>
        {
            if (WindowReveal.IsHidden(window)) return; // 第一帧还没画完，下一轮再看，免得把它当成白屏
            timer.Stop();
            try
            {
                if (Software || !window.IsVisible || window.WindowState == WindowState.Minimized || window.Opacity < 1) return;
                if (IsBlank(new WindowInteropHelper(window).Handle)) RenderOptions.ProcessRenderMode = RenderMode.SoftwareOnly;
                else _fine = true; // 显卡画得出来就不用每次开窗口都再截一次图
            }
            catch
            {
                // 看不了就当正常
            }
        };
        timer.Start();
    }

    /// <summary>窗口内容还是一整片白（没画出来）</summary>
    internal static bool IsBlank(nint hwnd)
    {
        if (hwnd == nint.Zero || !GetWindowRect(hwnd, out var r)) return false;
        int w = r.Right - r.Left, h = r.Bottom - r.Top;
        if (w < 200 || h < 150) return false;
        using var bmp = new Bitmap(w, h, System.Drawing.Imaging.PixelFormat.Format32bppRgb);
        using (var g = Graphics.FromImage(bmp))
        {
            var dc = g.GetHdc();
            try { if (!PrintWindow(hwnd, dc, RenderFullContent)) return false; }
            finally { g.ReleaseHdc(dc); }
        }
        return AllWhite(bmp);
    }

    /// <summary>除去标题栏和边框，抽样的点全是纯白才算没画出来（正常界面的底色是奶油色或深色，也总有文字和边线）</summary>
    internal static bool AllWhite(Bitmap bmp)
    {
        int left = bmp.Width / 20, top = bmp.Height / 8;
        for (var y = top; y < bmp.Height - left; y += 9)
            for (var x = left; x < bmp.Width - left; x += 9)
                if ((bmp.GetPixel(x, y).ToArgb() & 0xFFFFFF) != 0xFFFFFF) return false;
        return true;
    }
}
