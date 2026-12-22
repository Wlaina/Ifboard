using System.IO;
using System.Text.Json;
using IfboardWin.Models;
using Xunit;

namespace IfboardWin.Tests;

/// <summary>任务栏的 Ifboard 图标平时藏着，藏着时不能把人困住</summary>
public class TrayIconTests
{
    private static string Source(params string[] parts)
    {
        var windows = AppContext.BaseDirectory;
        while (!File.Exists(Path.Combine(windows, "installer", "IfboardSetup.iss"))) windows = Path.GetDirectoryName(windows)!;
        return File.ReadAllText(Path.Combine([windows, "IfboardWin", .. parts]));
    }

    [Fact]
    public void HiddenByDefaultAndForSettingsSavedByOlderVersions()
    {
        Assert.False(new AppSettings().ShowTrayIcon);
        Assert.False(JsonSerializer.Deserialize<AppSettings>("{\"ShowTaskbarImeIcon\":true}")!.ShowTrayIcon);
        Assert.True(JsonSerializer.Deserialize<AppSettings>(JsonSerializer.Serialize(new AppSettings { ShowTrayIcon = true }))!.ShowTrayIcon);
    }

    [Fact]
    public void NotificationsNeverBypassTheHiddenIconHandling()
    {
        // 图标藏着时直接调 ShowBalloonTip 什么都不会弹：全部要走 ShowBalloon
        var app = Source("App.xaml.cs");
        Assert.Equal(2, app.Split(".ShowBalloonTip(").Length);
        Assert.DoesNotContain("_trayIcon?.ShowBalloonTip", app);
    }

    [Fact]
    public void EverythingInTheIconMenuIsAlsoInTheControlCenter()
    {
        var xaml = Source("MainWindow.xaml");
        foreach (var title in new[] { "传输文件", "打开剪贴板面板（Alt+V）", "立即同步词库与设置", "剪贴板同步（手机 ⇄ 电脑）", "退出 Ifboard", "任务栏显示 Ifboard 图标" })
            Assert.Contains($"Title=\"{title}\"", xaml);
        Assert.Contains("QuickDeployBtn", xaml);
    }
}
