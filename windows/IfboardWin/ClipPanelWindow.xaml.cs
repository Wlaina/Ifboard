using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// Alt+V 呼出的全设备剪贴板面板（类似 Win+V）：本机与各手机复制的内容按时间列出，
/// 点一下（或 Enter）就放进剪贴板并粘贴到原来的窗口；顶部「立即同步」以防自动同步漏掉。
/// </summary>
public partial class ClipPanelWindow : Window
{
    public sealed class Row
    {
        public required ClipEntry Entry { get; init; }
        public string Preview { get; init; } = "";
        public BitmapImage? Thumb { get; init; }
        public string Meta { get; init; } = "";
        public Visibility TextVisibility => Thumb == null ? Visibility.Visible : Visibility.Collapsed;
        public Visibility ImageVisibility => Thumb != null ? Visibility.Visible : Visibility.Collapsed;
    }

    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern bool GetCursorPos(out POINT p);
    [DllImport("user32.dll")] private static extern uint SendInput(uint n, INPUT[] inputs, int size);
    [DllImport("user32.dll")] private static extern IntPtr MonitorFromPoint(POINT pt, uint flags);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern bool GetMonitorInfo(IntPtr hMon, ref MONITORINFO mi);

    [StructLayout(LayoutKind.Sequential)] private struct POINT { public int X, Y; }
    [StructLayout(LayoutKind.Sequential)] private struct RECT { public int L, T, R, B; }
    [StructLayout(LayoutKind.Sequential)]
    private struct MONITORINFO { public int cbSize; public RECT Monitor, Work; public uint Flags; }
    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT { public uint type; public KEYBDINPUT ki; public long pad; }
    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT { public ushort wVk, wScan; public uint dwFlags, time; public IntPtr extra; }

    private IntPtr _target;
    private bool _pasting;

    public ClipPanelWindow()
    {
        InitializeComponent();
        ClipHistory.Changed += OnHistoryChanged;
        ClipboardSyncService.StatusChanged += OnStatus;
        Deactivated += (_, _) => { if (!_pasting) HidePanel(); };
        PreviewKeyDown += (_, e) =>
        {
            if (e.Key == Key.Escape) { HidePanel(); e.Handled = true; }
            else if (e.Key == Key.Tab) { MoveSelection(Keyboard.Modifiers.HasFlag(ModifierKeys.Shift) ? -1 : 1); e.Handled = true; }
        };
    }

    /// <summary>在鼠标附近弹出；记住当前前台窗口，选中后粘贴回去</summary>
    public void ShowAtCursor()
    {
        _target = GetForegroundWindow();
        SearchBox.Text = "";
        Refresh();
        OnStatus(ClipboardSyncService.Status);
        if (GetCursorPos(out var pt))
        {
            var src = PresentationSource.FromVisual(this) ?? (System.Windows.Application.Current.MainWindow != null ? PresentationSource.FromVisual(System.Windows.Application.Current.MainWindow) : null);
            var helper = new WindowInteropHelper(this);
            helper.EnsureHandle();
            var dpi = VisualTreeHelperDpi();
            var mi = new MONITORINFO { cbSize = Marshal.SizeOf<MONITORINFO>() };
            GetMonitorInfo(MonitorFromPoint(pt, 2), ref mi);
            var w = Width * dpi;
            var h = Height * dpi;
            var x = Math.Min(Math.Max(pt.X - 20, mi.Work.L), mi.Work.R - w);
            var y = pt.Y + 12 + h > mi.Work.B ? pt.Y - h - 12 : pt.Y + 12;
            y = Math.Max(y, mi.Work.T);
            Left = x / dpi;
            Top = y / dpi;
            _ = src;
        }
        _closing = false;
        App.ForceForegroundWindow(this);
        Animate(show: true);
        List.Focus();
        if (List.Items.Count > 0)
        {
            List.SelectedIndex = 0;
            (List.ItemContainerGenerator.ContainerFromIndex(0) as ListBoxItem)?.Focus();
        }
    }

    private bool _closing;

    /// <summary>收起（带淡出动画）；再按一次 Alt+V 也走这里</summary>
    public void HidePanel()
    {
        if (!IsVisible || _closing) return;
        _closing = true;
        Animate(show: false, () =>
        {
            if (_closing) Hide();
            _closing = false;
        });
    }

    /// <summary>弹出：淡入 + 从上方轻微下滑放大；收起：快速淡出</summary>
    private void Animate(bool show, Action? done = null)
    {
        var ease = new CubicEase { EasingMode = show ? EasingMode.EaseOut : EasingMode.EaseIn };
        var dur = TimeSpan.FromMilliseconds(show ? 170 : 100);
        var fade = new DoubleAnimation(show ? 0 : Root.Opacity, show ? 1 : 0, dur) { EasingFunction = ease };
        if (done != null) fade.Completed += (_, _) => done();
        Root.BeginAnimation(OpacityProperty, fade);
        RootShift.BeginAnimation(System.Windows.Media.TranslateTransform.YProperty, new DoubleAnimation(show ? -8 : 0, show ? 0 : -6, dur) { EasingFunction = ease });
        var scale = new DoubleAnimation(show ? 0.97 : 1, show ? 1 : 0.98, dur) { EasingFunction = ease };
        RootScale.BeginAnimation(System.Windows.Media.ScaleTransform.ScaleXProperty, scale);
        RootScale.BeginAnimation(System.Windows.Media.ScaleTransform.ScaleYProperty, scale);
    }

    /// <summary>Tab / Shift+Tab：在条目间循环切换</summary>
    private void MoveSelection(int delta)
    {
        var n = List.Items.Count;
        if (n == 0) return;
        var i = List.SelectedIndex < 0 ? (delta > 0 ? 0 : n - 1) : ((List.SelectedIndex + delta) % n + n) % n;
        List.SelectedIndex = i;
        List.ScrollIntoView(List.Items[i]);
        List.UpdateLayout();
        (List.ItemContainerGenerator.ContainerFromIndex(i) as ListBoxItem)?.Focus();
    }

    private double VisualTreeHelperDpi()
    {
        try { return System.Windows.Media.VisualTreeHelper.GetDpi(this).DpiScaleX; } catch { return 1.0; }
    }

    private void OnStatus(string s) => Dispatcher.BeginInvoke(() =>
    {
        var svc = ClipboardSyncService.Current;
        StatusText.Text = svc == null ? "剪贴板同步未开启（只记录本机复制）" : s;
        SyncButton.IsEnabled = svc != null;
    });

    private void OnHistoryChanged() => Dispatcher.BeginInvoke(() => { if (IsVisible) Refresh(); });

    private void Refresh()
    {
        var q = SearchBox.Text.Trim();
        var rows = new List<Row>();
        foreach (var e in ClipHistory.Snapshot())
        {
            if (q.Length > 0)
            {
                var hay = e.IsText ? e.Text : e.IsFile ? Path.GetFileName(e.FilePath!) : "图片";
                if (!hay.Contains(q, StringComparison.OrdinalIgnoreCase) && !e.FromName.Contains(q, StringComparison.OrdinalIgnoreCase)) continue;
            }
            rows.Add(new Row
            {
                Entry = e,
                Preview = e.IsText ? Shorten(e.Text) : e.IsFile ? "📄 " + Path.GetFileName(e.FilePath!) : "",
                Thumb = e.IsImage ? Thumb(e.Data) : null,
                Meta = (e.Pinned ? "📌 " : "") + e.FromName + " · " + Ago(e.Ts)
            });
        }
        List.ItemsSource = rows;
        EmptyHint.Visibility = rows.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        if (rows.Count > 0 && List.SelectedIndex < 0) List.SelectedIndex = 0;
    }

    private static string Shorten(string t)
    {
        t = t.Replace("\r\n", "\n").Trim();
        return t.Length > 300 ? t[..300] + "…" : t;
    }

    private static BitmapImage? Thumb(byte[] data)
    {
        try
        {
            var img = new BitmapImage();
            img.BeginInit();
            img.CacheOption = BitmapCacheOption.OnLoad;
            img.DecodePixelHeight = 120;
            img.StreamSource = new MemoryStream(data);
            img.EndInit();
            img.Freeze();
            return img;
        }
        catch
        {
            return null;
        }
    }

    private static string Ago(long ms)
    {
        var d = DateTimeOffset.UtcNow - DateTimeOffset.FromUnixTimeMilliseconds(ms);
        if (d.TotalMinutes < 1) return "刚刚";
        if (d.TotalHours < 1) return $"{(int)d.TotalMinutes} 分钟前";
        if (d.TotalDays < 1) return $"{(int)d.TotalHours} 小时前";
        return DateTimeOffset.FromUnixTimeMilliseconds(ms).LocalDateTime.ToString("M月d日 HH:mm");
    }

    // ---------------------------------------------------------------- actions

    private async void Use(Row? r)
    {
        if (r == null) return;
        if (!ClipboardSyncService.PutOnClipboard(r.Entry))
        {
            StatusText.Text = r.Entry.IsFile ? "文件已不存在" : "写入剪贴板失败，请重试";
            return;
        }
        ClipHistory.Touch(r.Entry);
        _pasting = true;
        // 粘贴时立即收起（不等动画），尽快把焦点还给原窗口
        Root.BeginAnimation(OpacityProperty, null);
        Root.Opacity = 0;
        Hide();
        _pasting = false;
        if (_target == IntPtr.Zero) return;
        SetForegroundWindow(_target);
        await Task.Delay(90);
        SendCtrlV();
    }

    private static void SendCtrlV()
    {
        const ushort VK_CONTROL = 0x11, VK_V = 0x56, VK_MENU = 0x12;
        const uint KEYUP = 0x0002;
        var inputs = new[]
        {
            // 先松开 Alt（用 Alt+V 呼出后可能还按着），再 Ctrl+V
            Key(VK_MENU, KEYUP), Key(VK_CONTROL, 0), Key(VK_V, 0), Key(VK_V, KEYUP), Key(VK_CONTROL, KEYUP)
        };
        SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>());

        static INPUT Key(ushort vk, uint flags) => new() { type = 1, ki = new KEYBDINPUT { wVk = vk, dwFlags = flags } };
    }

    private void List_MouseLeftButtonUp(object sender, MouseButtonEventArgs e)
    {
        if ((e.OriginalSource as FrameworkElement)?.DataContext is Row r) Use(r);
    }

    private void List_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        var r = List.SelectedItem as Row;
        switch (e.Key)
        {
            case Key.Enter:
                Use(r);
                e.Handled = true;
                break;
            case Key.Delete when r != null:
                ClipHistory.Remove(r.Entry);
                Refresh();
                e.Handled = true;
                break;
            default:
                // 直接打字：跳到搜索框
                if (e.Key is >= Key.A and <= Key.Z or >= Key.D0 and <= Key.D9 && Keyboard.Modifiers == ModifierKeys.None)
                    SearchBox.Focus();
                break;
        }
    }

    protected override void OnMouseRightButtonUp(MouseButtonEventArgs e)
    {
        base.OnMouseRightButtonUp(e);
        if ((e.OriginalSource as FrameworkElement)?.DataContext is not Row r) return;
        var menu = new ContextMenu();
        var pin = new MenuItem { Header = r.Entry.Pinned ? "取消置顶" : "置顶" };
        pin.Click += (_, _) => { ClipHistory.TogglePin(r.Entry); Refresh(); };
        var del = new MenuItem { Header = "删除" };
        del.Click += (_, _) => { ClipHistory.Remove(r.Entry); Refresh(); };
        var clear = new MenuItem { Header = "清空（保留置顶）" };
        clear.Click += (_, _) => { ClipHistory.ClearUnpinned(); Refresh(); };
        menu.Items.Add(pin);
        menu.Items.Add(del);
        menu.Items.Add(new Separator());
        menu.Items.Add(clear);
        _pasting = true; // 打开右键菜单时面板会失去焦点，不要因此隐藏
        menu.Closed += (_, _) => { _pasting = false; Activate(); };
        menu.IsOpen = true;
        e.Handled = true;
    }

    private void SearchBox_TextChanged(object sender, TextChangedEventArgs e) => Refresh();

    private void SearchBox_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Down && List.Items.Count > 0)
        {
            List.SelectedIndex = 0;
            (List.ItemContainerGenerator.ContainerFromIndex(0) as ListBoxItem)?.Focus();
            e.Handled = true;
        }
        else if (e.Key == Key.Enter)
        {
            Use(List.SelectedItem as Row ?? (List.Items.Count > 0 ? List.Items[0] as Row : null));
            e.Handled = true;
        }
    }

    private async void SyncButton_Click(object sender, RoutedEventArgs e)
    {
        if (ClipboardSyncService.Current is not { } svc) return;
        SyncButton.IsEnabled = false;
        StatusText.Text = "正在同步…";
        try { StatusText.Text = await svc.SyncNowAsync(); }
        catch (Exception ex) { StatusText.Text = "同步失败：" + ex.Message; }
        finally { SyncButton.IsEnabled = true; }
    }
}
