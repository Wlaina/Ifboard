using System.IO;
using System.Runtime.InteropServices;
using System.Text;

namespace IfboardWin.Services;

/// <summary>读出资源管理器（或桌面）里正选中的文件：按「传输文件」快捷键时直接放进待发送</summary>
public static class ExplorerSelection
{
    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern int GetClassName(IntPtr h, StringBuilder s, int n);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr FindWindowEx(IntPtr parent, IntPtr after, string cls, string? title);

    [ComImport, Guid("6D5140C1-7436-11CE-8034-00AA006009FA"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IServiceProvider
    {
        [PreserveSig] int QueryService(in Guid service, in Guid riid, [MarshalAs(UnmanagedType.IUnknown)] out object? obj);
    }

    [ComImport, Guid("00000114-0000-0000-C000-000000000046"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IOleWindow
    {
        [PreserveSig] int GetWindow(out IntPtr hwnd);
    }

    private static readonly Guid SidTopLevelBrowser = new("4C96BE40-915C-11CF-99D3-00AA004AE837");
    private static readonly Guid IidShellBrowser = new("000214E2-0000-0000-C000-000000000046");

    /// <summary>前台窗口不是资源管理器、没选文件或读不出来时返回空</summary>
    public static IReadOnlyList<string> Get(IntPtr foreground)
    {
        var cls = new StringBuilder(64);
        if (GetClassName(foreground, cls, cls.Capacity) == 0) return [];
        var name = cls.ToString();
        var desktop = name is "Progman" or "WorkerW";
        if (!desktop && name is not ("CabinetWClass" or "ExploreWClass")) return [];
        try
        {
            if (Type.GetTypeFromProgID("Shell.Application") is not { } type || Activator.CreateInstance(type) is not { } shell) return [];
            dynamic windows = ((dynamic)shell).Windows();
            if (desktop)
            {
                // SWC_DESKTOP = 8，SWFO_NEEDDISPATCH = 1
                object loc = 0, root = Type.Missing;
                int hwnd = 0;
                dynamic? view = windows.FindWindowSW(ref loc, ref root, 8, out hwnd, 1);
                return view == null ? [] : Paths(view);
            }
            // Windows 11 一个窗口有多个标签页，句柄都一样：第一个 ShellTabWindowClass 是正在看的那页
            var activeTab = FindWindowEx(foreground, IntPtr.Zero, "ShellTabWindowClass", null);
            foreach (dynamic? w in windows)
            {
                if (w is null || (long)w.HWND != foreground.ToInt64()) continue;
                if (activeTab != IntPtr.Zero && TabOf(w) != activeTab) continue;
                return Paths(w);
            }
        }
        catch (Exception e) when (e is COMException or InvalidCastException or ArgumentException
                                      or Microsoft.CSharp.RuntimeBinder.RuntimeBinderException)
        {
            // 读不出选中的文件就只打开窗口
        }
        return [];
    }

    private static IntPtr TabOf(object window)
    {
        if (window is not IServiceProvider sp) return IntPtr.Zero;
        if (sp.QueryService(SidTopLevelBrowser, IidShellBrowser, out var browser) != 0 || browser is not IOleWindow ole) return IntPtr.Zero;
        return ole.GetWindow(out var hwnd) == 0 ? hwnd : IntPtr.Zero;
    }

    private static List<string> Paths(dynamic window)
    {
        var list = new List<string>();
        foreach (dynamic item in window.Document.SelectedItems())
            if (item.Path is string p && File.Exists(p)) list.Add(p); // 文件夹和「此电脑」这类发不了
        return list;
    }
}
