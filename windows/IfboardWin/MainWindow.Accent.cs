using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using IfboardWin.Services;
using IfboardWin.Theme;

namespace IfboardWin;

/// <summary>「主题与颜色」页里的主色：平时只露一行，点「更多颜色」展开全部，样子和安卓版一致</summary>
public partial class MainWindow
{
    private const int CollapsedAccentCount = 9;
    private bool _accentExpanded;
    private Border? _customPicker;

    private void BuildAccentPicker()
    {
        var dark = WarmPaperPalette.IsDarkActive(_settings.UiMode);
        var current = Accent.Of(_settings.Accent);
        AccentBox.Children.Clear();

        if (_accentExpanded)
        {
            foreach (var group in Accent.All.GroupBy(a => a.Group))
            {
                var title = new TextBlock { Text = group.Key, FontSize = 12.5, Margin = new Thickness(2, 6, 0, 8) };
                title.SetResourceReference(TextBlock.ForegroundProperty, "WpMutedBrush");
                AccentBox.Children.Add(title);
                AccentBox.Children.Add(Row(group));
            }
        }
        else
        {
            // 正在用的一定要看得见，其余按顺序补几个
            var shown = Accent.All.Where(a => a.Id is not (Accent.Custom or Accent.FollowWindows)).Take(CollapsedAccentCount).ToList();
            if (!shown.Contains(current)) shown.Insert(0, current);
            if (current.Id != Accent.Custom) shown.Add(Accent.Of(Accent.Custom));
            AccentBox.Children.Add(Row(shown));
        }

        _customPicker = new Border { Margin = new Thickness(0, 2, 0, 6), Visibility = Visibility.Collapsed };
        AccentBox.Children.Add(_customPicker);
        if (current.Id == Accent.Custom) ShowCustomPicker();

        var more = new Button
        {
            Style = (Style)FindResource("TextButtonStyle"),
            Content = _accentExpanded ? "收起" : "更多颜色",
            MinHeight = 30,
            Padding = new Thickness(10, 0, 10, 0),
            Margin = new Thickness(-8, 0, 0, 0),
            HorizontalAlignment = HorizontalAlignment.Left
        };
        more.Click += (_, _) => { _accentExpanded = !_accentExpanded; BuildAccentPicker(); };
        AccentBox.Children.Add(more);

        WrapPanel Row(IEnumerable<Accent> accents)
        {
            var row = new WrapPanel { Margin = new Thickness(0, 0, 0, 4) };
            foreach (var a in accents) row.Children.Add(Swatch(a));
            return row;
        }

        RadioButton Swatch(Accent a)
        {
            var tones = a.TonesFor(_settings.AccentColor, dark);
            var dot = new RadioButton
            {
                Style = (Style)FindResource("AccentSwatchStyle"),
                GroupName = "Accent",
                Tag = a.Id,
                ToolTip = a.Name,
                Background = Frozen(tones.Fill),
                Foreground = Frozen(tones.On),
                // 这两个的颜色会变，光看色块认不出来，中间放个字
                Content = a.Id switch { Accent.Custom => "调", Accent.FollowWindows => "W", _ => "" },
                IsChecked = a.Id == current.Id
            };
            AutomationProperties.SetName(dot, $"主色：{a.Name}");
            dot.Checked += (_, _) =>
            {
                _settings.Accent = a.Id;
                ApplyAccent();
                Motion.Pop(dot, 0.82);
                if (a.Id == Accent.Custom) ShowCustomPicker();
                else if (_customPicker != null) _customPicker.Visibility = Visibility.Collapsed;
                AppSettingsService.Save(_settings);
                ShowToast("已保存");
            };
            return dot;
        }
    }

    private void ApplyAccent()
    {
        WarmPaperPalette.ApplyToResources(System.Windows.Application.Current.Resources, _settings);
        ApplyNativeTitleBarTheme();
    }

    private void ShowCustomPicker()
    {
        if (_customPicker == null) return;
        var start = Accent.TryParse(_settings.AccentColor) ?? Accent.TryParse(Accent.Of(Accent.DefaultId).Seed)!.Value;
        var picker = new ColorPicker(start);
        picker.ColorChanged += c =>
        {
            _settings.AccentColor = Accent.Hex(c);
            ApplyAccent();
            var swatch = AccentBox.Children.OfType<WrapPanel>().SelectMany(p => p.Children.OfType<RadioButton>())
                .FirstOrDefault(r => r.Tag as string == Accent.Custom);
            if (swatch == null) return;
            var t = Accent.Resolve(_settings, WarmPaperPalette.IsDarkActive(_settings.UiMode));
            swatch.Background = Frozen(t.Fill);
            swatch.Foreground = Frozen(t.On);
        };
        // 拖动时只换颜色，松手才写文件
        picker.Committed += () => { AppSettingsService.Save(_settings); ShowToast("已保存"); };
        _customPicker.Child = picker;
        _customPicker.Visibility = Visibility.Visible;
    }
}
