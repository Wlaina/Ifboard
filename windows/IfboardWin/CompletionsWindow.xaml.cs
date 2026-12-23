using System.Collections.ObjectModel;
using System.IO;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// 个人补全词条编辑窗口（第 15 条）：
/// 列表 + 搜索 + 添加/编辑弹窗（词条、触发字母、实时校验）+ 删除可撤销（Ctrl+Z）+ 批量导入导出；
/// 底层仍读写原 ifb_completions.txt 格式，与手机端和 ifb_learn.lua 完全兼容。
/// </summary>
public partial class CompletionsWindow : Window
{
    private sealed class RowVm
    {
        public required CompletionsService.Entry Entry { get; init; }
        public string Value => Entry.Value;
        public string TriggerHint => Entry.HasExplicitTrigger
            ? $"触发：{Entry.Trigger}"
            : $"自动触发：前 4 位（{(Entry.Value.Length >= 4 ? Entry.Value[..4].ToLowerInvariant() : Entry.Value.ToLowerInvariant())}）";
    }

    private sealed record DeletedRecord(CompletionsService.Entry Entry, int Index);

    private readonly ObservableCollection<RowVm> _visible = [];
    private List<CompletionsService.Entry> _all = [];
    private string _baseText = "";
    private readonly Stack<DeletedRecord> _undoStack = new();

    public CompletionsWindow()
    {
        InitializeComponent();
        Theme.WindowReveal.Attach(this);
        EntryList.ItemsSource = _visible;
        PreviewKeyDown += (_, e) =>
        {
            if (e.Key == Key.Z && Keyboard.Modifiers == ModifierKeys.Control && _undoStack.Count > 0)
            {
                UndoDelete();
                e.Handled = true;
            }
        };
        Loaded += (_, _) => LoadEntries();
    }

    private void LoadEntries()
    {
        LearnLua.EnsureCompletionsPlaceholder();
        _baseText = CompletionsService.ReadText();
        _all = CompletionsService.Parse(_baseText);
        ApplyFilter();
    }

    private void SaveEntries()
    {
        string merged;
        try
        {
            merged = CompletionsService.ApplyEdit(_baseText, _all);
        }
        catch (Exception ex) when (ex is System.IO.IOException or UnauthorizedAccessException)
        {
            ApplyFilter();
            MessageBox.Show(this, $"没能保存：{ex.Message}\n\n改动还留在窗口里，稍后再改一次就会重新保存。", "个人补全词条",
                MessageBoxButton.OK, MessageBoxImage.Warning);
            return;
        }
        _baseText = merged;
        // 开着窗口时同步下来的词也一起显示
        foreach (var e in CompletionsService.Parse(merged))
            if (!_all.Any(x => x.Value == e.Value && (x.Trigger ?? "") == (e.Trigger ?? "")))
                _all.Add(e);
        ApplyFilter();
    }

    private void ApplyFilter()
    {
        var q = SearchBox.Text?.Trim() ?? "";
        _visible.Clear();
        foreach (var e in _all)
        {
            if (q.Length > 0 &&
                !e.Value.Contains(q, StringComparison.OrdinalIgnoreCase) &&
                !(e.Trigger?.Contains(q, StringComparison.OrdinalIgnoreCase) == true))
            {
                continue;
            }
            _visible.Add(new RowVm { Entry = e });
        }

        CountText.Text = _all.Count == 0
            ? "共 0 条"
            : (q.Length > 0 ? $"显示 {_visible.Count} / {_all.Count} 条" : $"共 {_all.Count} 条");

        if (_visible.Count == 0)
        {
            EmptyHint.Text = _all.Count > 0
                ? "没有找到匹配的词条"
                : "还没有个人补全词条\n点右上角「添加词条」把常用邮箱、地址加进来";
            EmptyHint.Visibility = Visibility.Visible;
        }
        else
        {
            EmptyHint.Visibility = Visibility.Collapsed;
        }
        ExportBtn.IsEnabled = _all.Count > 0;
    }

    private void SearchBox_TextChanged(object sender, TextChangedEventArgs e) => ApplyFilter();

    private void Add_Click(object sender, RoutedEventArgs e)
    {
        var created = ShowEditorDialog(existing: null);
        if (created == null) return;
        _all.Add(created);
        SaveEntries();
    }

    private void EditEntry_Click(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: RowVm vm })
            EditEntry(vm.Entry);
    }

    private void EntryList_MouseDoubleClick(object sender, MouseButtonEventArgs e)
    {
        if (EntryList.SelectedItem is RowVm vm)
            EditEntry(vm.Entry);
    }

    private void EditEntry(CompletionsService.Entry original)
    {
        var updated = ShowEditorDialog(existing: original);
        if (updated == null) return;
        var idx = _all.IndexOf(original);
        if (idx >= 0) _all[idx] = updated;
        SaveEntries();
    }

    private void DeleteEntry_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: RowVm vm }) return;
        var idx = _all.IndexOf(vm.Entry);
        if (idx < 0) return;

        _all.RemoveAt(idx);
        _undoStack.Push(new DeletedRecord(vm.Entry, idx));
        SaveEntries();

        UndoText.Text = $"已删除「{vm.Entry.Value}」";
        UndoBanner.Visibility = Visibility.Visible;
    }

    private void UndoDelete_Click(object sender, RoutedEventArgs e) => UndoDelete();

    private void UndoDelete()
    {
        if (_undoStack.Count == 0) return;
        var rec = _undoStack.Pop();
        var insertIdx = Math.Clamp(rec.Index, 0, _all.Count);
        _all.Insert(insertIdx, rec.Entry);
        SaveEntries();

        if (_undoStack.Count > 0)
            UndoText.Text = $"已恢复「{rec.Entry.Value}」（还可再撤销 {_undoStack.Count} 条）";
        else
            UndoBanner.Visibility = Visibility.Collapsed;
    }

    private void DismissUndo_Click(object sender, RoutedEventArgs e)
    {
        _undoStack.Clear();
        UndoBanner.Visibility = Visibility.Collapsed;
    }

    private void Import_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "批量导入个人补全词条",
            Filter = "文本文件 (*.txt)|*.txt|所有文件 (*.*)|*.*"
        };
        if (dlg.ShowDialog(this) != true) return;
        try
        {
            var raw = File.ReadAllText(dlg.FileName, Encoding.UTF8);
            var (merged, stats) = CompletionsService.MergeImport(_all, raw);
            _all = merged;
            SaveEntries();
            MessageBox.Show(
                this,
                $"导入完成：新增 {stats.Added} 条，跳过 {stats.SkippedDuplicates} 条重复、{stats.SkippedInvalid} 条无效行。",
                "批量导入",
                MessageBoxButton.OK,
                MessageBoxImage.Information);
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, $"导入失败：{ex.Message}", "批量导入", MessageBoxButton.OK, MessageBoxImage.Error);
        }
    }

    private void Export_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new Microsoft.Win32.SaveFileDialog
        {
            Title = "导出个人补全词条",
            Filter = "文本文件 (*.txt)|*.txt",
            FileName = "ifb_completions.txt"
        };
        if (dlg.ShowDialog(this) != true) return;
        try
        {
            File.WriteAllText(dlg.FileName, CompletionsService.Serialize(_all), new UTF8Encoding(false));
            MessageBox.Show(this, $"已导出 {_all.Count} 条词条。", "导出完成", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, $"导出失败：{ex.Message}", "导出失败", MessageBoxButton.OK, MessageBoxImage.Error);
        }
    }

    /// <summary>添加 / 编辑单条补全词条的专属窗口（实时校验词条与触发字母）</summary>
    private CompletionsService.Entry? ShowEditorDialog(CompletionsService.Entry? existing)
    {
        var isEdit = existing != null;
        var dlg = new Window
        {
            Title = isEdit ? "编辑补全词条" : "添加补全词条",
            Owner = this,
            Width = 480,
            SizeToContent = SizeToContent.Height,
            ResizeMode = ResizeMode.NoResize,
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            Background = (Brush)FindResource("WpCanvasBrush"),
            Foreground = (Brush)FindResource("WpTextBrush"),
            FontFamily = (FontFamily)FindResource("WpUiFont"),
            ShowInTaskbar = false
        };

        var panel = new StackPanel { Margin = new Thickness(24, 20, 24, 20) };
        panel.Children.Add(new TextBlock
        {
            Text = isEdit ? "编辑补全词条" : "添加补全词条",
            FontFamily = (FontFamily)FindResource("WpSerifFont"),
            FontSize = 20,
            FontWeight = FontWeights.Medium,
            Margin = new Thickness(0, 0, 0, 14)
        });

        panel.Children.Add(new TextBlock
        {
            Text = "词条内容（例如邮箱、网址、常用地址）",
            Style = (Style)FindResource("FieldLabelStyle")
        });
        var valBox = new TextBox
        {
            Text = existing?.Value ?? "",
            Style = (Style)FindResource("WarmTextBoxStyle"),
            Margin = new Thickness(0, 0, 0, 12)
        };
        panel.Children.Add(valBox);

        panel.Children.Add(new TextBlock
        {
            Text = "触发字母（可选；英文/邮箱可留空，中文或短词条必填，如 mail）",
            Style = (Style)FindResource("FieldLabelStyle")
        });
        var trigBox = new TextBox
        {
            Text = existing?.Trigger ?? "",
            Style = (Style)FindResource("WarmTextBoxStyle"),
            FontFamily = (FontFamily)FindResource("WpMonoFont"),
            Margin = new Thickness(0, 0, 0, 10)
        };
        InputMethod.SetIsInputMethodEnabled(trigBox, false);
        panel.Children.Add(trigBox);

        var feedbackText = new TextBlock
        {
            FontSize = 12.5,
            TextWrapping = TextWrapping.Wrap,
            Margin = new Thickness(2, 0, 2, 14),
            MinHeight = 34
        };
        panel.Children.Add(feedbackText);

        var btnRow = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
        var cancelBtn = new Button
        {
            Content = "取消",
            Style = (Style)FindResource("GhostButtonStyle"),
            IsCancel = true,
            Margin = new Thickness(0, 0, 10, 0)
        };
        var okBtn = new Button
        {
            Content = isEdit ? "保存修改" : "添加",
            Style = (Style)FindResource("BrandButtonStyle"),
            IsDefault = true
        };
        btnRow.Children.Add(cancelBtn);
        btnRow.Children.Add(okBtn);
        panel.Children.Add(btnRow);

        CompletionsService.Entry? result = null;

        void RefreshValidation()
        {
            var check = CompletionsService.Validate(valBox.Text, trigBox.Text, _all, existing);
            okBtn.IsEnabled = check.IsValid;
            if (!check.IsValid)
            {
                feedbackText.Text = check.Error ?? "";
                feedbackText.Foreground = (Brush)FindResource("WpErrorBrush");
            }
            else if (!string.IsNullOrEmpty(check.Warning))
            {
                feedbackText.Text = $"{check.PreviewText}\n{check.Warning}";
                feedbackText.Foreground = (Brush)FindResource("WpAmberBrush");
            }
            else
            {
                feedbackText.Text = check.PreviewText ?? "";
                feedbackText.Foreground = (Brush)FindResource("WpSageBrush");
            }
        }

        valBox.TextChanged += (_, _) => RefreshValidation();
        trigBox.TextChanged += (_, _) => RefreshValidation();
        okBtn.Click += (_, _) =>
        {
            var check = CompletionsService.Validate(valBox.Text, trigBox.Text, _all, existing);
            if (!check.IsValid) return;
            var trig = trigBox.Text.Trim();
            result = new CompletionsService.Entry(valBox.Text.Trim(), trig.Length == 0 ? null : trig.ToLowerInvariant());
            dlg.DialogResult = true;
        };

        dlg.Content = panel;
        dlg.Loaded += (_, _) =>
        {
            RefreshValidation();
            valBox.Focus();
            valBox.SelectAll();
        };

        return dlg.ShowDialog() == true ? result : null;
    }
}
