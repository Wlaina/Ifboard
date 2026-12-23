using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// OneDrive 登录（设备代码流程）：显示验证码 → 用户在浏览器打开 microsoft.com/devicelogin 输入 → 自动完成。
/// 纯代码构建的小窗口，沿用暖纸主题资源。
/// </summary>
public sealed class OneDriveLoginWindow : Window
{
    private readonly TextBlock _code = new() { FontSize = 30, FontWeight = FontWeights.SemiBold, Margin = new Thickness(0, 14, 0, 6), HorizontalAlignment = HorizontalAlignment.Center };
    private readonly TextBlock _status = new() { TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 8, 0, 14) };
    private readonly Button _open = new() { Content = "复制验证码并打开网页", IsEnabled = false };
    private readonly CancellationTokenSource _cts = new();
    private OneDriveService.DeviceCode? _dc;

    /// <summary>打开登录窗口；登录成功返回 true</summary>
    public static bool Run(Window? owner)
    {
        var w = new OneDriveLoginWindow { Owner = owner };
        return w.ShowDialog() == true;
    }

    private OneDriveLoginWindow()
    {
        Title = "登录 OneDrive";
        SizeToContent = SizeToContent.WidthAndHeight;
        ResizeMode = ResizeMode.NoResize;
        Theme.WindowReveal.Attach(this);
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = (Brush)FindResource("WpCanvasBrush");
        Foreground = (Brush)FindResource("WpTextBrush");
        FontFamily = (FontFamily)FindResource("WpUiFont");

        var intro = new TextBlock
        {
            Text = "跨网络同步用你的 OneDrive「应用/Ifboard」文件夹中转加密后的内容，不会读写其他文件。\n" +
                   "点下面的按钮，在打开的网页里粘贴验证码，并登录微软账号（电脑和每台手机登录同一个账号）。",
            TextWrapping = TextWrapping.Wrap,
            MaxWidth = 420,
            Foreground = (Brush)FindResource("WpTextSecondaryBrush")
        };
        _status.MaxWidth = 420;
        _status.Foreground = (Brush)FindResource("WpMutedBrush");
        _status.Text = "正在向微软申请验证码…";
        _code.Foreground = (Brush)FindResource("WpBrandBrush");
        _code.FontFamily = (FontFamily)FindResource("WpMonoFont");
        _code.Text = "······";
        if (TryFindResource("BrandButtonStyle") is Style b1) _open.Style = b1;
        var cancel = new Button { Content = "取消", IsCancel = true, Margin = new Thickness(10, 0, 0, 0) };
        if (TryFindResource("GhostButtonStyle") is Style b2) cancel.Style = b2;
        _open.Click += (_, _) => OpenBrowser();
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
        buttons.Children.Add(_open);
        buttons.Children.Add(cancel);
        var panel = new StackPanel { Margin = new Thickness(24, 20, 24, 20) };
        panel.Children.Add(intro);
        panel.Children.Add(_code);
        panel.Children.Add(_status);
        panel.Children.Add(buttons);
        Content = panel;

        Loaded += async (_, _) => await LoginAsync();
        Closed += (_, _) => _cts.Cancel();
    }

    private void OpenBrowser()
    {
        if (_dc == null) return;
        try { Clipboard.SetText(_dc.UserCode); } catch { }
        try { Process.Start(new ProcessStartInfo(_dc.VerificationUri) { UseShellExecute = true }); } catch { }
        _status.Text = "验证码已复制。在网页里粘贴、登录并同意授权，完成后这里会自动继续…";
    }

    private async Task LoginAsync()
    {
        try
        {
            _dc = await OneDriveService.BeginLoginAsync(_cts.Token);
            _code.Text = _dc.UserCode;
            _open.IsEnabled = true;
            _status.Text = $"验证码 {_dc.UserCode}，15 分钟内有效。网址：{_dc.VerificationUri}";
            var svc = await OneDriveService.CompleteLoginAsync(_dc, _cts.Token);
            ClipboardSyncService.Current?.KickCloud();
            MessageBox.Show(this, $"已登录 OneDrive：{svc.Account}\n不在同一网络时，剪贴板和文件会经 OneDrive 加密中转。", "Ifboard",
                MessageBoxButton.OK, MessageBoxImage.Information);
            DialogResult = true;
        }
        catch (OperationCanceledException)
        {
            // 用户关掉窗口
        }
        catch (Exception e)
        {
            _status.Text = "登录失败：" + e.Message;
            _status.Foreground = (Brush)FindResource("WpErrorBrush");
            _open.IsEnabled = false;
        }
    }
}
