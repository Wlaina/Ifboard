using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// 「检查更新与同步」一键检查窗口（规格 E）：
/// 逐项显示软件、雾凇词库、万象词库、语法模型、已下载方案与同步的结果，并提供「全部更新」。
/// </summary>
public sealed class CheckAllUpdatesWindow : Window
{
    private readonly StackPanel _listPanel = new();
    private readonly Dictionary<string, (TextBlock Detail, Border Badge, TextBlock BadgeText, Button ActionBtn)> _rows = new();
    private readonly Button _updateAllBtn;
    private readonly Button _recheckBtn;
    private readonly Button _closeBtn;
    private List<UpdateAllService.CheckItem> _items = [];
    private CancellationTokenSource? _cts;
    private bool _busy;

    public bool AnyChanged { get; private set; }

    public static bool Run(Window? owner)
    {
        var w = new CheckAllUpdatesWindow(owner);
        w.ShowDialog();
        return w.AnyChanged;
    }

    private CheckAllUpdatesWindow(Window? owner)
    {
        Title = "检查更新与同步";
        Owner = owner;
        Width = 600;
        SizeToContent = SizeToContent.Height;
        MaxHeight = 720;
        ResizeMode = ResizeMode.NoResize;
        Theme.WindowReveal.Attach(this);
        WindowStartupLocation = owner != null ? WindowStartupLocation.CenterOwner : WindowStartupLocation.CenterScreen;
        Background = (Brush)FindResource("WpCanvasBrush");
        Foreground = (Brush)FindResource("WpTextBrush");
        FontFamily = (FontFamily)FindResource("WpUiFont");

        var root = new DockPanel { Margin = new Thickness(24, 20, 24, 20) };

        var header = new StackPanel { Margin = new Thickness(0, 0, 0, 14) };
        header.Children.Add(new TextBlock
        {
            Text = "检查更新与同步",
            FontFamily = (FontFamily)FindResource("WpSerifFont"),
            FontSize = 22,
            FontWeight = FontWeights.Medium
        });
        header.Children.Add(new TextBlock
        {
            Text = "依次检查软件、词库、语法模型和已下载方案，并执行一次同步。所有下载均校验摘要，失败会自动回滚。",
            FontSize = 12.5,
            Foreground = (Brush)FindResource("WpMutedBrush"),
            TextWrapping = TextWrapping.Wrap,
            Margin = new Thickness(0, 4, 0, 0)
        });
        DockPanel.SetDock(header, Dock.Top);

        var footer = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            HorizontalAlignment = HorizontalAlignment.Right,
            Margin = new Thickness(0, 16, 0, 0)
        };
        _recheckBtn = MakeBtn("重新检查", primary: false);
        _updateAllBtn = MakeBtn("全部更新", primary: true);
        _updateAllBtn.Visibility = Visibility.Collapsed;
        _closeBtn = MakeBtn("关闭", primary: false);
        _closeBtn.IsCancel = true;

        _recheckBtn.Margin = new Thickness(0, 0, 8, 0);
        _updateAllBtn.Margin = new Thickness(0, 0, 8, 0);
        _recheckBtn.Click += async (_, _) => await RunCheckAsync();
        _updateAllBtn.Click += async (_, _) => await RunUpdateAllAsync();
        _closeBtn.Click += (_, _) => Close();

        footer.Children.Add(_recheckBtn);
        footer.Children.Add(_updateAllBtn);
        footer.Children.Add(_closeBtn);
        DockPanel.SetDock(footer, Dock.Bottom);

        var card = new Border
        {
            Background = (Brush)FindResource("WpCardBgBrush"),
            BorderBrush = (Brush)FindResource("WpGlassBorderBrush"),
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(18),
            Padding = new Thickness(16, 8, 16, 8),
            Child = _listPanel
        };

        root.Children.Add(header);
        root.Children.Add(footer);
        root.Children.Add(card);
        Content = root;

        Closed += (_, _) => _cts?.Cancel();
        Loaded += async (_, _) => await RunCheckAsync();
    }

    private void EnsureRow(UpdateAllService.CheckItem item)
    {
        if (_rows.ContainsKey(item.Key)) return;

        var rowBorder = new Border
        {
            BorderBrush = (Brush)FindResource("WpDividerBrush"),
            BorderThickness = new Thickness(0, _rows.Count == 0 ? 0 : 1, 0, 0),
            Padding = new Thickness(0, 10, 0, 10)
        };
        var grid = new Grid();
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var left = new StackPanel { Margin = new Thickness(0, 0, 12, 0), VerticalAlignment = VerticalAlignment.Center };
        left.Children.Add(new TextBlock { Text = item.Title, FontSize = 14, FontWeight = FontWeights.SemiBold });
        var detail = new TextBlock
        {
            Text = item.Detail,
            FontSize = 12,
            Foreground = (Brush)FindResource("WpMutedBrush"),
            TextWrapping = TextWrapping.Wrap,
            Margin = new Thickness(0, 2, 0, 0)
        };
        left.Children.Add(detail);

        var right = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
        var badgeText = new TextBlock { Text = "等待", FontSize = 12 };
        var badge = new Border
        {
            CornerRadius = new CornerRadius(12),
            Padding = new Thickness(10, 4, 10, 4),
            Background = (Brush)FindResource("WpGlassBgBrush"),
            Child = badgeText
        };
        var actionBtn = MakeBtn("查看", primary: false);
        actionBtn.MinHeight = 28;
        actionBtn.Padding = new Thickness(10, 0, 10, 0);
        actionBtn.FontSize = 12;
        actionBtn.Margin = new Thickness(8, 0, 0, 0);
        actionBtn.Visibility = Visibility.Collapsed;
        actionBtn.Click += (_, _) =>
        {
            if (actionBtn.Tag is string url && !string.IsNullOrEmpty(url))
            {
                try { Process.Start(new ProcessStartInfo(url) { UseShellExecute = true }); } catch { }
            }
        };

        right.Children.Add(badge);
        right.Children.Add(actionBtn);

        Grid.SetColumn(left, 0);
        Grid.SetColumn(right, 1);
        grid.Children.Add(left);
        grid.Children.Add(right);
        rowBorder.Child = grid;
        _listPanel.Children.Add(rowBorder);
        _rows[item.Key] = (detail, badge, badgeText, actionBtn);
    }

    private void UpdateRowUi(UpdateAllService.CheckItem item)
    {
        EnsureRow(item);
        var (detail, badge, badgeText, actionBtn) = _rows[item.Key];
        detail.Text = item.Detail;

        var (label, bg, fg) = item.State switch
        {
            UpdateAllService.ItemState.Checking => ("检查中", "WpAmberSoftBrush", "WpAmberBrush"),
            UpdateAllService.ItemState.UpToDate => ("已是最新", "WpSageSoftBrush", "WpSageBrush"),
            UpdateAllService.ItemState.Synced => ("已同步", "WpSageSoftBrush", "WpSageBrush"),
            UpdateAllService.ItemState.UpdateAvailable => ("有更新", "WpBrandSoftBrush", "WpBrandInkBrush"),
            UpdateAllService.ItemState.NotInstalled => ("未安装", "WpGlassBgBrush", "WpMutedBrush"),
            UpdateAllService.ItemState.Skipped => ("已跳过", "WpGlassBgBrush", "WpMutedBrush"),
            UpdateAllService.ItemState.Failed => ("失败", "WpErrorSoftBrush", "WpErrorBrush"),
            _ => ("等待", "WpGlassBgBrush", "WpMutedBrush")
        };

        badgeText.Text = label;
        badge.SetResourceReference(Border.BackgroundProperty, bg);
        badgeText.SetResourceReference(TextBlock.ForegroundProperty, fg);

        if (!string.IsNullOrEmpty(item.ActionUrl))
        {
            actionBtn.Content = "下载页";
            actionBtn.Tag = item.ActionUrl;
            actionBtn.Visibility = Visibility.Visible;
        }
        else
        {
            actionBtn.Visibility = Visibility.Collapsed;
        }
    }

    private async Task RunCheckAsync()
    {
        if (_busy) return;
        _busy = true;
        _recheckBtn.IsEnabled = false;
        _updateAllBtn.Visibility = Visibility.Collapsed;
        _cts?.Cancel();
        _cts = new CancellationTokenSource();

        try
        {
            await App.OperationGate.WaitAsync(_cts.Token);
            try
            {
                _items = await UpdateAllService.RunAllChecksAsync(
                    it => Dispatcher.BeginInvoke(() => UpdateRowUi(it)),
                    ct: _cts.Token);
                if (_items.Any(i => i.State == UpdateAllService.ItemState.Synced))
                    AnyChanged = true;
            }
            finally
            {
                App.OperationGate.Release();
            }

            foreach (var it in _items) UpdateRowUi(it);
            var canUpdateCount = _items.Count(i => i.CanAutoUpdate);
            if (canUpdateCount > 0)
            {
                _updateAllBtn.Content = $"全部更新（{canUpdateCount} 项）";
                _updateAllBtn.Visibility = Visibility.Visible;
                _updateAllBtn.IsEnabled = true;
            }
        }
        catch (OperationCanceledException)
        {
        }
        finally
        {
            _busy = false;
            _recheckBtn.IsEnabled = true;
        }
    }

    private async Task RunUpdateAllAsync()
    {
        if (_busy) return;
        _busy = true;
        _recheckBtn.IsEnabled = false;
        _updateAllBtn.IsEnabled = false;
        _cts?.Cancel();
        _cts = new CancellationTokenSource();

        try
        {
            await App.OperationGate.WaitAsync(_cts.Token);
            try
            {
                var (ok, _) = await UpdateAllService.UpdateAllAvailableAsync(
                    _items,
                    it => Dispatcher.BeginInvoke(() => UpdateRowUi(it)),
                    _cts.Token);
                if (ok > 0) AnyChanged = true;
            }
            finally
            {
                App.OperationGate.Release();
            }

            foreach (var it in _items) UpdateRowUi(it);
            var remain = _items.Count(i => i.CanAutoUpdate);
            _updateAllBtn.Visibility = remain > 0 ? Visibility.Visible : Visibility.Collapsed;
            if (remain > 0) _updateAllBtn.Content = $"重试更新（{remain} 项）";
        }
        catch (OperationCanceledException)
        {
        }
        finally
        {
            _busy = false;
            _recheckBtn.IsEnabled = true;
            _updateAllBtn.IsEnabled = true;
        }
    }

    private Button MakeBtn(string text, bool primary)
    {
        var b = new Button { Content = text };
        if (TryFindResource(primary ? "BrandButtonStyle" : "GhostButtonStyle") is Style s) b.Style = s;
        return b;
    }
}
