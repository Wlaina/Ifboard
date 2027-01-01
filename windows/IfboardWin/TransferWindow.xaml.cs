using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Runtime.CompilerServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using IfboardWin.Services;
using XferState = IfboardWin.Services.ClipboardSyncService.XferState;

namespace IfboardWin;

/// <summary>
/// 传输文件：左边选设备（在线 / 离线都能选，离线的排队等它连上），右边拖文件或点「选择文件」发送，下面是收发记录。
/// 资源管理器「发送到 → Ifboard」打开时，文件先暂存在这里，点选设备后再按「发送」。
/// </summary>
public partial class TransferWindow : Window
{
    private sealed class DeviceRow
    {
        public required string Id { get; init; }
        public required string Name { get; init; }
        public required string Detail { get; init; }
        public required Brush DotBrush { get; init; }
        public bool Selectable { get; init; }
        public bool Online { get; init; }
    }

    public sealed class XferRow : INotifyPropertyChanged
    {
        public required string Key { get; init; }
        public bool Outgoing { get; init; }
        public string Arrow => Outgoing ? "↑" : "↓";

        private string _name = "";
        public string Name { get => _name; set => Set(ref _name, value); }

        private string _detail = "";
        public string Detail { get => _detail; set => Set(ref _detail, value); }

        private double _percent;
        public double Percent { get => _percent; set => Set(ref _percent, value); }

        private XferState _state;
        public XferState State
        {
            get => _state;
            set
            {
                Set(ref _state, value);
                OnChanged(nameof(BarVisibility));
                OnChanged(nameof(CancelVisibility));
            }
        }

        public string? Path { get; set; }
        public Visibility BarVisibility => State == XferState.Running ? Visibility.Visible : Visibility.Collapsed;
        public Visibility CancelVisibility => State == XferState.Queued && Outgoing ? Visibility.Visible : Visibility.Collapsed;

        public event PropertyChangedEventHandler? PropertyChanged;
        private void OnChanged([CallerMemberName] string? n = null) => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(n));

        private void Set<T>(ref T field, T value, [CallerMemberName] string? n = null)
        {
            if (EqualityComparer<T>.Default.Equals(field, value)) return;
            field = value;
            OnChanged(n);
        }
    }

    /// <summary>窗口关掉后记录仍保留，再次打开能看到刚才的收发</summary>
    private static readonly ObservableCollection<XferRow> Rows = new();
    private static bool _hooked;

    private readonly List<string> _staged = new();
    private string? _selectedId;

    public TransferWindow(IEnumerable<string>? staged = null)
    {
        InitializeComponent();
        Theme.WindowReveal.Attach(this);
        XferList.ItemsSource = Rows;
        if (staged != null) _staged.AddRange(staged.Where(p => !string.IsNullOrWhiteSpace(p)));
        HookEvents();
        ClipboardSyncService.DevicesChanged += OnDevicesChanged;
        ClipboardSyncService.StatusChanged += OnStatusChanged;
        Closed += (_, _) =>
        {
            ClipboardSyncService.DevicesChanged -= OnDevicesChanged;
            ClipboardSyncService.StatusChanged -= OnStatusChanged;
            Rows.CollectionChanged -= OnRowsChanged;
        };
        DragEnter += OnDragOver;
        DragOver += OnDragOver;
        DragLeave += (_, _) => DropZone.BorderBrush = (Brush)FindResource("WpBorderStrongBrush");
        Drop += OnDrop;
        Rows.CollectionChanged += OnRowsChanged;
        RefreshDevices();
        ClipboardSyncService.RefreshDeviceCards();
        UpdateStaged();
        UpdateEmptyHint();
        OnStatusChanged(ClipboardSyncService.Status);
    }

    /// <summary>传输事件在窗口打开前就要记录（例如托盘里拖进来的发送），所以静态挂一次</summary>
    public static void HookEvents()
    {
        if (_hooked) return;
        _hooked = true;
        ClipboardSyncService.TransferUpdated += p => System.Windows.Application.Current?.Dispatcher.BeginInvoke(() => Apply(p));
    }

    private static void Apply(ClipboardSyncService.XferProgress p)
    {
        var row = Rows.FirstOrDefault(r => r.Key == p.Key);
        if (row == null)
        {
            if (p.State == XferState.Failed && p.Message == "已取消") return;
            row = new XferRow { Key = p.Key, Outgoing = p.Outgoing };
            Rows.Insert(0, row);
            while (Rows.Count > 200) Rows.RemoveAt(Rows.Count - 1);
        }
        row.Name = p.Name;
        row.State = p.State;
        if (p.Path != null) row.Path = p.Path;
        row.Percent = p.Total > 0 ? p.Done * 100.0 / p.Total : 0;
        var dir = p.Outgoing ? "发到 " : "来自 ";
        var size = FormatBytes(p.Total);
        row.Detail = p.State switch
        {
            XferState.Running => $"{dir}{p.Peer} · {FormatBytes(p.Done)} / {size}" + (p.Message != null ? " · " + p.Message : ""),
            XferState.Queued => $"{dir}{p.Peer} · {size} · {p.Message ?? "排队中"}",
            XferState.Done => $"{dir}{p.Peer} · {size} · {p.Message ?? "完成"}",
            XferState.Relayed => $"{dir}{p.Peer} · {size} · {p.Message ?? "已交给电脑转发"}",
            _ => $"{dir}{p.Peer} · {p.Message ?? "失败"}"
        };
    }

    private static string FormatBytes(long b)
    {
        if (b < 1024) return $"{b} B";
        double v = b / 1024.0;
        string[] u = ["KB", "MB", "GB", "TB"];
        var i = 0;
        while (v >= 1024 && i < u.Length - 1) { v /= 1024; i++; }
        return $"{v:0.#} {u[i]}";
    }

    private void UpdateEmptyHint() =>
        EmptyHint.Visibility = Rows.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

    private bool _hadService;

    private void OnStatusChanged(string s) => Dispatcher.BeginInvoke(() =>
    {
        var running = ClipboardSyncService.Current != null;
        SyncStatusText.Text = running ? "状态：" + s : "未连接：" + (s is "" or "未开启" ? "请在控制中心的「同步与传输」页检查配对和文件传输开关" : s);
        // 冷启动时窗口比同步服务先打开：服务就绪（或停止）后刷新设备列表
        if (running != _hadService)
        {
            _hadService = running;
            RefreshDevices();
        }
    });

    private void OnRowsChanged(object? sender, System.Collections.Specialized.NotifyCollectionChangedEventArgs e) => UpdateEmptyHint();

    private void OnDevicesChanged() => Dispatcher.BeginInvoke(RefreshDevices);

    private void RefreshDevices()
    {
        var svc = ClipboardSyncService.Current;
        var peers = svc?.Devices() ?? [];
        var sage = (Brush)FindResource("WpSageBrush");
        var muted = (Brush)FindResource("WpMutedBrush");
        var rows = peers.Select(p => new DeviceRow
        {
            Id = p.Id,
            Name = p.IsSelf ? $"{p.Name}（本机）" : p.Name,
            Detail = p.IsSelf ? "电脑 · 收到的文件存到 下载\\Ifboard"
                : p.Online ? "在线 · 局域网" : "离线 · " + Ago(p.LastSeenMs),
            DotBrush = p.Online ? sage : muted,
            Selectable = !p.IsSelf,
            Online = p.Online
        }).ToList();
        DeviceList.ItemsSource = rows;
        // 保持原来的选择；没选过时，只有一台手机就默认选它，否则选第一台在线的
        var pick = rows.FirstOrDefault(r => r.Id == _selectedId && r.Selectable)
                   ?? (rows.Count(r => r.Selectable) == 1 ? rows.First(r => r.Selectable) : rows.FirstOrDefault(r => r.Selectable && r.Online));
        DeviceList.SelectedItem = pick;
        UpdateTarget();
    }

    private static string Ago(long ms)
    {
        if (ms <= 0) return "很久以前在线";
        var d = DateTimeOffset.UtcNow - DateTimeOffset.FromUnixTimeMilliseconds(ms);
        if (d.TotalMinutes < 1) return "刚刚在线";
        if (d.TotalHours < 1) return $"{(int)d.TotalMinutes} 分钟前在线";
        if (d.TotalDays < 1) return $"{(int)d.TotalHours} 小时前在线";
        return $"{(int)d.TotalDays} 天前在线";
    }

    private void DeviceList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (DeviceList.SelectedItem is DeviceRow r) _selectedId = r.Id;
        UpdateTarget();
    }

    private DeviceRow? Selected => DeviceList.SelectedItem as DeviceRow;

    private void UpdateTarget()
    {
        var r = Selected;
        var running = ClipboardSyncService.Current != null;
        PickButton.IsEnabled = r is { Selectable: true } && running;
        if (r is { Selectable: false })
        {
            TargetTitle.Text = "本机：" + r.Name.Replace("（本机）", "");
            TargetDetail.Text = "右键可重命名本机，名称将同步至所有手机。请在左侧选择接收设备。";
        }
        else if (r == null)
        {
            TargetTitle.Text = DeviceList.Items.Count <= 1 ? "暂无已连接的手机" : "选择左侧的设备";
            TargetDetail.Text = DeviceList.Items.Count <= 1
                ? "请在手机端「同步与传输」中完成配对。"
                : "";
        }
        else
        {
            TargetTitle.Text = "发送到：" + r.Name;
            TargetDetail.Text = r.Online
                ? "对方在线，文件马上发出。"
                : ClipboardSyncService.RelayXferReady
                    ? "对方不在局域网：文件经云中转加密发出，对方联网后自动接收。"
                : ClipboardSyncService.CloudReady
                    ? "对方不在局域网：文件经 OneDrive 加密发出，对方联网后自动下载。"
                    : "对方离线：文件先排队，等它连上电脑时自动发过去（已传的部分会续传）。配好 Cloudflare 云中转或登录 OneDrive 后可跨网络发送。";
        }
        UpdateStaged();
    }

    private void UpdateStaged()
    {
        if (_staged.Count == 0)
        {
            DropHint.Text = "拖入待发送文件";
            SendStagedButton.Visibility = Visibility.Collapsed;
            return;
        }
        DropHint.Text = _staged.Count == 1
            ? $"待发送：{Path.GetFileName(_staged[0])}"
            : $"待发送：{Path.GetFileName(_staged[0])} 等 {_staged.Count} 个文件";
        SendStagedButton.Visibility = Visibility.Visible;
        SendStagedButton.IsEnabled = Selected is { Selectable: true } && ClipboardSyncService.Current != null;
        SendStagedButton.Content = Selected is { Selectable: true } ? $"发送到 {Selected.Name}" : "发送";
    }

    /// <summary>从「发送到」再次打开时追加待发文件</summary>
    public void Stage(IEnumerable<string> paths)
    {
        foreach (var p in paths)
            if (!_staged.Contains(p, StringComparer.OrdinalIgnoreCase)) _staged.Add(p);
        UpdateStaged();
    }

    private void Send(IEnumerable<string> paths)
    {
        var r = Selected;
        if (r is not { Selectable: true })
        {
            MessageBox.Show(this, "请先在左侧选一台手机。", "Ifboard", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }
        ClipboardSyncService.EnqueueSend(paths, r.Id);
    }

    private void PickButton_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new Microsoft.Win32.OpenFileDialog { Multiselect = true, Title = "选择要发送的文件" };
        if (dlg.ShowDialog(this) == true) Send(dlg.FileNames);
    }

    private void SendStagedButton_Click(object sender, RoutedEventArgs e)
    {
        if (_staged.Count == 0 || Selected == null) return;
        var files = _staged.ToList();
        _staged.Clear();
        UpdateStaged();
        Send(files);
    }

    private void OnDragOver(object sender, DragEventArgs e)
    {
        var ok = e.Data.GetDataPresent(DataFormats.FileDrop);
        e.Effects = ok ? DragDropEffects.Copy : DragDropEffects.None;
        if (ok) DropZone.BorderBrush = (Brush)FindResource("WpBrandBrush");
        e.Handled = true;
    }

    private void OnDrop(object sender, DragEventArgs e)
    {
        DropZone.BorderBrush = (Brush)FindResource("WpBorderStrongBrush");
        if (e.Data.GetData(DataFormats.FileDrop) is not string[] files || files.Length == 0) return;
        if (Selected is not { Selectable: true })
        {
            Stage(files);
            return;
        }
        Send(files);
    }

    private void CancelButton_Click(object sender, RoutedEventArgs e)
    {
        if ((sender as FrameworkElement)?.Tag is string key && ClipboardSyncService.CancelQueued(key))
        {
            var row = Rows.FirstOrDefault(r => r.Key == key);
            if (row != null) Rows.Remove(row);
        }
    }

    private void ClearButton_Click(object sender, RoutedEventArgs e)
    {
        foreach (var r in Rows.Where(r => r.State is XferState.Done or XferState.Relayed or XferState.Failed).ToList())
            Rows.Remove(r);
    }

    private void OpenFolderButton_Click(object sender, RoutedEventArgs e)
    {
        var dir = ClipboardSyncService.ReceivedDir();
        try
        {
            Directory.CreateDirectory(dir);
            Process.Start("explorer.exe", $"\"{dir}\"");
        }
        catch
        {
            // 打不开资源管理器：忽略
        }
    }

    private void XferList_MouseDoubleClick(object sender, MouseButtonEventArgs e)
    {
        if (XferList.SelectedItem is XferRow { Path: { } p } && File.Exists(p))
            try { Process.Start("explorer.exe", $"/select,\"{p}\""); } catch { }
    }

    private void RenameMenuItem_Click(object sender, RoutedEventArgs e)
    {
        if (Selected is not { } r || ClipboardSyncService.Current is not { } svc) return;
        var current = r.Name.Replace("（本机）", "");
        var name = Prompt("给设备改名", $"新名字会同步到所有设备。留空则恢复默认名字。", current);
        if (name == null) return;
        svc.RenameDevice(r.Id, name);
        RefreshDevices();
    }

    /// <summary>简单的单行输入框；取消返回 null</summary>
    private string? Prompt(string title, string hint, string initial)
    {
        var box = new TextBox { Text = initial, Margin = new Thickness(0, 10, 0, 14), MinWidth = 300, Padding = new Thickness(8, 6, 8, 6) };
        if (TryFindResource("WarmTextBoxStyle") is Style tbStyle) box.Style = tbStyle;
        var ok = new Button { Content = "确定", IsDefault = true, MinWidth = 80 };
        var cancel = new Button { Content = "取消", IsCancel = true, MinWidth = 80, Margin = new Thickness(10, 0, 0, 0) };
        if (TryFindResource("BrandButtonStyle") is Style b1) ok.Style = b1;
        if (TryFindResource("GhostButtonStyle") is Style b2) cancel.Style = b2;
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
        buttons.Children.Add(ok);
        buttons.Children.Add(cancel);
        var panel = new StackPanel { Margin = new Thickness(20) };
        panel.Children.Add(new TextBlock { Text = hint, TextWrapping = TextWrapping.Wrap, Foreground = (Brush)FindResource("WpTextSecondaryBrush") });
        panel.Children.Add(box);
        panel.Children.Add(buttons);
        var dlg = new Window
        {
            Title = title, Owner = this, Content = panel, SizeToContent = SizeToContent.WidthAndHeight,
            ResizeMode = ResizeMode.NoResize, WindowStartupLocation = WindowStartupLocation.CenterOwner,
            Background = (Brush)FindResource("WpCanvasBrush"), Foreground = (Brush)FindResource("WpTextBrush"), ShowInTaskbar = false
        };
        ok.Click += (_, _) => dlg.DialogResult = true;
        dlg.Loaded += (_, _) => { box.Focus(); box.SelectAll(); };
        return dlg.ShowDialog() == true ? box.Text : null;
    }

    private void ForgetMenuItem_Click(object sender, RoutedEventArgs e)
    {
        if (Selected is not { Online: false } r) return;
        ClipboardSyncService.Current?.ForgetDevice(r.Id);
        _selectedId = null;
        RefreshDevices();
    }
}
