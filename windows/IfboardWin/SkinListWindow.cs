using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using IfboardWin.Models;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>已导入的皮肤：每个装了哪些字体、占多少，删除时皮肤和字体一起删</summary>
public sealed class SkinListWindow : Window
{
    private readonly MainWindow _main;
    private readonly StackPanel _rows = new();

    internal Func<string, bool> Confirm;
    internal Func<Task>? StopEngine; // 界面测试用
    internal Task Filled { get; private set; }

    internal SkinListWindow(MainWindow main)
    {
        _main = main;
        Title = "已导入的皮肤";
        Width = 520;
        SizeToContent = SizeToContent.Height;
        MaxHeight = 620;
        ResizeMode = ResizeMode.NoResize;
        Theme.WindowReveal.Attach(this);
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = (Brush)FindResource("WpCanvasBrush");
        Foreground = (Brush)FindResource("WpTextBrush");
        FontFamily = (FontFamily)FindResource("WpUiFont");
        Confirm = text => MessageBox.Show(this, text, "删除皮肤", MessageBoxButton.OKCancel, MessageBoxImage.Question) == MessageBoxResult.OK;
        Content = new ScrollViewer { VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Content = new Border { Padding = new Thickness(20, 16, 20, 10), Child = _rows } };
        Filled = FillAsync();
    }

    internal static string Megabytes(IEnumerable<FontFiles.OwnFont> fonts) => $"{Math.Max(0.1, fonts.Sum(f => f.Size) / 1048576.0):0.#} MB";

    private static string Names(IEnumerable<FontFiles.OwnFont> fonts) => string.Join("、", fonts.Select(f => f.Info.FullName));

    private async Task FillAsync()
    {
        var own = await Task.Run(FontFiles.InstalledByUs);
        var s = _main.CurrentSettings;
        var dark = Theme.WarmPaperPalette.IsDarkActive(s.UiMode);
        _rows.Children.Clear();
        foreach (var skin in s.Skins ?? [])
        {
            var fonts = own.Where(f => SkinStyle.UsesFont(skin, f.Info)).ToList();
            AddRow(skin, MainWindow.MiniCandidate(SkinPreview.Spec(skin, dark)), skin.Name + (skin.Id == s.SkinId ? "（正在用）" : ""), skin.Author,
                fonts.Count > 0 ? $"装的字体：{Names(fonts)}（{Megabytes(fonts)}）" : "没有装字体");
        }
        var unused = SkinStyle.PlanRemoval(s, null, own).Delete;
        if (unused.Count > 0)
            AddRow(null, null, "没有皮肤在用的字体", null, $"以前导入皮肤时装的：{Names(unused)}（{Megabytes(unused)}）");
        if (_rows.Children.Count == 0 && IsLoaded) Close(); // 删完了，没什么可看的
    }

    private void AddRow(ImportedSkin? skin, UIElement? mini, string title, string? author, string detail)
    {
        TextBlock Text(string text, string brush, double size) => new()
        {
            Text = text, FontSize = size, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 3), Foreground = (Brush)FindResource(brush)
        };
        var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(mini == null ? 0 : 14, 0, 12, 0) };
        info.Children.Add(Text(title, "WpTextBrush", 14));
        if (!string.IsNullOrEmpty(author)) info.Children.Add(Text("作者：" + author, "WpMutedBrush", 12));
        info.Children.Add(Text(detail, "WpMutedBrush", 12));

        var delete = new Button { Content = "删除", VerticalAlignment = VerticalAlignment.Center, Style = (Style)FindResource("GhostButtonStyle") };
        System.Windows.Automation.AutomationProperties.SetName(delete, "删除 " + title);
        delete.Click += async (_, _) => await DeleteAsync(skin);

        var row = new DockPanel();
        DockPanel.SetDock(delete, Dock.Right);
        row.Children.Add(delete);
        if (mini != null)
        {
            DockPanel.SetDock(mini, Dock.Left);
            ((FrameworkElement)mini).VerticalAlignment = VerticalAlignment.Center;
            row.Children.Add(mini);
        }
        row.Children.Add(info);
        _rows.Children.Add(new Border { Style = (Style)FindResource("CardStyle"), Padding = new Thickness(16, 14, 16, 14), Margin = new Thickness(0, 0, 0, 10), Child = row });
    }

    /// <summary>删之前说清楚会动到什么</summary>
    internal static string Question(AppSettings s, ImportedSkin? skin, SkinStyle.Removal plan)
    {
        var lines = new List<string>();
        if (skin != null) lines.Add($"删除皮肤「{skin.Name}」？" + (skin.Id == s.SkinId ? "将恢复原内置皮肤。" : ""));
        else lines.Add($"删除这些字体？{Names(plan.Delete)}（{Megabytes(plan.Delete)}）");
        if (skin != null && plan.Delete.Count > 0) lines.Add($"同时删除随皮肤安装的字体：{Names(plan.Delete)}（{Megabytes(plan.Delete)}）。其他程序也将无法使用这些字体。");
        if (plan.Keep.Count > 0) lines.Add($"{Names(plan.Keep)} 正由其他皮肤使用，将予以保留。");
        if (plan.ResetsPicked) lines.Add("当前候选字体将重置为「跟随皮肤」。");
        if (plan.Delete.Count > 0) lines.Add("输入法可能会断开一两秒。");
        if (skin != null) lines.Add("保留原皮肤文件，可重新导入。");
        return string.Join("\n\n", lines);
    }

    internal async Task DeleteAsync(ImportedSkin? skin)
    {
        var s = _main.CurrentSettings;
        var plan = SkinStyle.PlanRemoval(s, skin, await Task.Run(FontFiles.InstalledByUs));
        if (!Confirm(Question(s, skin, plan))) return;
        _rows.IsEnabled = false;
        try
        {
            var note = await _main.RemoveSkinAsync(skin, StopEngine);
            _main.ShowToast(note ?? "其他任务正在进行，请稍后删除");
            await (Filled = FillAsync());
        }
        finally { _rows.IsEnabled = true; }
    }
}
