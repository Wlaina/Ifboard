using IfboardWin.Services;

namespace IfboardWin;

public static class Program
{
    /// <summary>
    /// 平时 Ifboard 已经在托盘里运行，再点图标只是叫它把窗口拿出来。
    /// 这种情况不用先把整套界面资源读进来，直接转告就退出，窗口出来得更快。
    /// </summary>
    [STAThread]
    public static void Main(string[] args)
    {
        FullSpeed.Begin();
        if (App.ForwardIfRunning(Elevation.StripFlag(args))) return;
        var app = new App();
        app.InitializeComponent();
        app.Run();
    }
}
