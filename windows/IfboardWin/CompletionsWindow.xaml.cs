using System.Collections.ObjectModel;
using System.IO;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Media3D;
using System.Windows.Threading;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// 常用语编辑窗口：
/// 列表 + 搜索 + 拖动/键盘排序 + 添加/编辑弹窗（支持多行、触发字母、实时校验）+ 删除可撤销（Ctrl+Z）+ 批量导入导出；
/// 底层仍读写原 ifb_completions.txt 格式，与手机端和 ifb_learn.lua 完全兼容。
/// </summary>
public partial class CompletionsWindow : Window
{
    private sealed class RowVm
    {
        public required CompletionsService.Entry Entry { get; init; }
        public string DisplayValue => CompletionsService.FormatSingleLine(Entry.Value);
        public string TriggerHint => Entry.HasExplicitTrigger
            ? $"触发：{Entry.Trigger}"
            : $"自动触发：前 4 位（{(Entry.Value.Length >= 4 ? Entry.Value[..4].ToLowerInvariant() : Entry.Value.ToLowerInvariant())}）";
    }

    private sealed record DeletedRecord(CompletionsService.Entry Entry, int Index);

    private readonly ObservableCollection<RowVm> _visible = [];
    private List<CompletionsService.Entry> _all = [];
    private string _baseText = "";
    private readonly Stack<DeletedRecord> _undoStack = new();
    private readonly DispatcherTimer _reorderHintTimer = new() { Interval = TimeSpan.FromSeconds(3) };

    private Point _dragStartPoint;
    private RowVm? _dragCandidate;
    private ListBoxItem? _dropIndicatorItem;

    public CompletionsWindow()
    {
        InitializeComponent();
        Theme.WindowReveal.Attach(this);
        EntryList.ItemsSource = _visible;
        _reorderHintTimer.Tick += (_, _) =>
        {
            _reorderHintTimer.Stop();
            ReorderHintBanner.Visibility = Visibility.Collapsed;
        };
        PreviewKeyDown += Window_PreviewKeyDown;
        Loaded += (_, _) => LoadEntries();
    }

    private void Window_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Z && Keyboard.Modifiers == ModifierKeys.Control && _undoStack.Count > 0)
        {
            UndoDelete();
            e.Handled = true;
            return;
        }

        // Alt 组合键在 WPF 中落到 Key.System，实际方向键在 SystemKey 里
        var key = e.Key == Key.System ? e.SystemKey : e.Key;
        if (Keyboard.Modifiers == ModifierKeys.Alt && (key == Key.Up || key == Key.Down))
        {
            if (EntryList.SelectedItem is not RowVm vm) return;
            e.Handled = true;
            if (!CanReorder(out var reason))
            {
                ShowReorderHint(reason!);
                return;
            }
            var from = _all.IndexOf(vm.Entry);
            var to = key == Key.Up ? from - 1 : from + 1;
            MoveEntryOrder(from, to);
        }
    }

    private bool CanReorder(out string? reason)
    {
        if (!string.IsNullOrWhiteSpace(SearchBox.Text))
        {
            reason = "正在搜索，清空搜索框后才能调整顺序。";
            return false;
        }
        reason = null;
        return true;
    }

    private void ShowReorderHint(string message)
    {
        ReorderHintText.Text = message;
        ReorderHintBanner.Visibility = Visibility.Visible;
        _reorderHintTimer.Stop();
        _reorderHintTimer.Start();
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
            MessageBox.Show(this, $"没能保存：{ex.Message}\n\n改动还留在窗口里，稍后再改一次就会重新保存。", "常用语",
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

        if (q.Length == 0)
        {
            _reorderHintTimer.Stop();
            ReorderHintBanner.Visibility = Visibility.Collapsed;
        }

        if (_visible.Count == 0)
        {
            EmptyHint.Text = _all.Count > 0
                ? "没有找到匹配的常用语"
                : "暂无常用语\n点击「添加常用语」新建";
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

    private void EntryList_PreviewMouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        _dragCandidate = null;
        if (e.ClickCount != 1) return;
        var source = e.OriginalSource as DependencyObject;
        // 点在编辑/删除按钮上时不触发拖动
        if (FindAncestor<ButtonBase>(source) != null) return;
        if (FindAncestor<ListBoxItem>(source) is { DataContext: RowVm vm })
        {
            _dragStartPoint = e.GetPosition(EntryList);
            _dragCandidate = vm;
        }
    }

    private void EntryList_PreviewMouseLeftButtonUp(object sender, MouseButtonEventArgs e) =>
        _dragCandidate = null;

    private void EntryList_PreviewMouseMove(object sender, MouseEventArgs e)
    {
        if (e.LeftButton != MouseButtonState.Pressed || _dragCandidate == null)
        {
            _dragCandidate = null;
            return;
        }

        var pos = e.GetPosition(EntryList);
        if (Math.Abs(pos.X - _dragStartPoint.X) < SystemParameters.MinimumHorizontalDragDistance &&
            Math.Abs(pos.Y - _dragStartPoint.Y) < SystemParameters.MinimumVerticalDragDistance)
        {
            return;
        }

        var dragging = _dragCandidate;
        _dragCandidate = null;

        if (!CanReorder(out var reason))
        {
            ShowReorderHint(reason!);
            return;
        }
        if (_all.Count < 2) return;

        try
        {
            DragDrop.DoDragDrop(EntryList, new DataObject(typeof(RowVm), dragging), DragDropEffects.Move);
        }
        finally
        {
            ClearDropIndicator();
        }
    }

    private void EntryList_DragOver(object sender, DragEventArgs e)
    {
        if (!e.Data.GetDataPresent(typeof(RowVm)) || !CanReorder(out _))
        {
            e.Effects = DragDropEffects.None;
            ClearDropIndicator();
            e.Handled = true;
            return;
        }

        e.Effects = DragDropEffects.Move;
        e.Handled = true;

        // 拖到列表顶部或底部边缘时自动缓慢滚动
        var listPos = e.GetPosition(EntryList);
        if (FindDescendant<ScrollViewer>(EntryList) is { } sv)
        {
            if (listPos.Y < 28) sv.LineUp();
            else if (listPos.Y > EntryList.ActualHeight - 28) sv.LineDown();
        }

        var (_, indicatorItem, indicatorTag) = ResolveDropPosition(e);
        SetDropIndicator(indicatorItem, indicatorTag);
    }

    private void EntryList_DragLeave(object sender, DragEventArgs e)
    {
        var p = e.GetPosition(EntryList);
        if (p.X < 0 || p.Y < 0 || p.X > EntryList.ActualWidth || p.Y > EntryList.ActualHeight)
            ClearDropIndicator();
    }

    private void EntryList_Drop(object sender, DragEventArgs e)
    {
        ClearDropIndicator();
        if (!e.Data.GetDataPresent(typeof(RowVm))) return;
        if (!CanReorder(out var reason))
        {
            ShowReorderHint(reason!);
            e.Handled = true;
            return;
        }
        if (e.Data.GetData(typeof(RowVm)) is not RowVm draggedVm) return;

        var fromIndex = _all.IndexOf(draggedVm.Entry);
        if (fromIndex < 0) return;

        var (insertIndex, _, _) = ResolveDropPosition(e);
        var toIndex = CompletionsService.ResolveDropTargetIndex(fromIndex, insertIndex, _all.Count);
        e.Handled = true;
        MoveEntryOrder(fromIndex, toIndex);
    }

    private (int InsertIndex, ListBoxItem? IndicatorItem, string? IndicatorTag) ResolveDropPosition(DragEventArgs e)
    {
        var hovered = FindAncestor<ListBoxItem>(e.OriginalSource as DependencyObject);
        if (hovered != null)
        {
            var idx = EntryList.ItemContainerGenerator.IndexFromContainer(hovered);
            if (idx >= 0)
            {
                var relY = e.GetPosition(hovered).Y;
                var after = relY >= hovered.ActualHeight / 2.0;
                return (after ? idx + 1 : idx, hovered, after ? "DropAfter" : "DropBefore");
            }
        }

        // 落在最后一条下方的空白区域时插到末尾
        if (_visible.Count > 0 &&
            EntryList.ItemContainerGenerator.ContainerFromIndex(_visible.Count - 1) is ListBoxItem last)
        {
            return (_visible.Count, last, "DropAfter");
        }
        return (_visible.Count, null, null);
    }

    private void SetDropIndicator(ListBoxItem? item, string? tag)
    {
        if (_dropIndicatorItem != null && !ReferenceEquals(_dropIndicatorItem, item))
            _dropIndicatorItem.Tag = null;
        _dropIndicatorItem = item;
        if (item != null) item.Tag = tag;
    }

    private void ClearDropIndicator()
    {
        if (_dropIndicatorItem != null)
        {
            _dropIndicatorItem.Tag = null;
            _dropIndicatorItem = null;
        }
    }

    private void MoveEntryOrder(int fromIndex, int toIndex)
    {
        if (fromIndex < 0 || fromIndex >= _all.Count ||
            toIndex < 0 || toIndex >= _all.Count ||
            fromIndex == toIndex)
        {
            return;
        }

        var moved = _all[fromIndex];
        var nextAll = CompletionsService.MoveEntry(_all, fromIndex, toIndex);
        string merged;
        try
        {
            // 基线与当前列表条数一致时按原行槽位重排，让注释行与认不出的行留在原处
            merged = CompletionsService.Parse(_baseText).Count == _all.Count
                ? CompletionsService.ApplyReorder(_baseText, fromIndex, toIndex)
                : CompletionsService.ApplyEdit(_baseText, nextAll);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            MessageBox.Show(this, $"没能保存顺序：{ex.Message}\n\n请稍后再试。", "常用语",
                MessageBoxButton.OK, MessageBoxImage.Warning);
            return;
        }

        _baseText = merged;
        _all = CompletionsService.Parse(merged);
        ApplyFilter();

        var targetVm = _visible.FirstOrDefault(v =>
            v.Entry.Value == moved.Value && (v.Entry.Trigger ?? "") == (moved.Trigger ?? ""))
            ?? (toIndex < _visible.Count ? _visible[toIndex] : null);
        if (targetVm != null)
        {
            EntryList.SelectedItem = targetVm;
            EntryList.ScrollIntoView(targetVm);
            // 重建容器后聚焦到移动项，方便连续按 Alt+↑ / Alt+↓
            Dispatcher.BeginInvoke(DispatcherPriority.Loaded, () =>
            {
                if (EntryList.ItemContainerGenerator.ContainerFromItem(targetVm) is ListBoxItem item)
                    item.Focus();
            });
        }
    }

    private static T? FindAncestor<T>(DependencyObject? current) where T : DependencyObject
    {
        while (current != null)
        {
            if (current is T match) return match;
            // TextBlock 里的 Run 不是 Visual，要先走逻辑树回到 Visual 再查可视树
            current = current is Visual or Visual3D
                ? VisualTreeHelper.GetParent(current)
                : LogicalTreeHelper.GetParent(current);
        }
        return null;
    }

    private static T? FindDescendant<T>(DependencyObject? root) where T : DependencyObject
    {
        if (root == null) return null;
        var count = VisualTreeHelper.GetChildrenCount(root);
        for (var i = 0; i < count; i++)
        {
            var child = VisualTreeHelper.GetChild(root, i);
            if (child is T match) return match;
            if (FindDescendant<T>(child) is { } nested) return nested;
        }
        return null;
    }

    private void DeleteEntry_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: RowVm vm }) return;
        var idx = _all.IndexOf(vm.Entry);
        if (idx < 0) return;

        _all.RemoveAt(idx);
        _undoStack.Push(new DeletedRecord(vm.Entry, idx));
        SaveEntries();

        UndoText.Text = $"已删除「{CompletionsService.FormatSingleLine(vm.Entry.Value)}」";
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
            UndoText.Text = $"已恢复「{CompletionsService.FormatSingleLine(rec.Entry.Value)}」（还可再撤销 {_undoStack.Count} 条）";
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
            Title = "批量导入常用语",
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
            Title = "导出常用语",
            Filter = "文本文件 (*.txt)|*.txt",
            FileName = "ifb_completions.txt"
        };
        if (dlg.ShowDialog(this) != true) return;
        try
        {
            File.WriteAllText(dlg.FileName, CompletionsService.Serialize(_all), new UTF8Encoding(false));
            MessageBox.Show(this, $"已导出 {_all.Count} 条常用语。", "导出完成", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, $"导出失败：{ex.Message}", "导出失败", MessageBoxButton.OK, MessageBoxImage.Error);
        }
    }

    /// <summary>添加 / 编辑单条常用语的专属窗口（支持多行、触发字母与实时校验）</summary>
    private CompletionsService.Entry? ShowEditorDialog(CompletionsService.Entry? existing)
    {
        var isEdit = existing != null;
        var dlg = new Window
        {
            Title = isEdit ? "编辑常用语" : "添加常用语",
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
            Text = isEdit ? "编辑常用语" : "添加常用语",
            FontFamily = (FontFamily)FindResource("WpSerifFont"),
            FontSize = 20,
            FontWeight = FontWeights.Medium,
            Margin = new Thickness(0, 0, 0, 14)
        });

        panel.Children.Add(new TextBlock
        {
            Text = "内容（例如邮箱、网址、常用地址；回车可换行，Ctrl+Enter 保存）",
            Style = (Style)FindResource("FieldLabelStyle")
        });
        var valBox = new TextBox
        {
            Text = existing?.Value ?? "",
            Style = (Style)FindResource("WarmTextBoxStyle"),
            AcceptsReturn = true,
            TextWrapping = TextWrapping.Wrap,
            MaxLines = 6,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            VerticalContentAlignment = VerticalAlignment.Top,
            Margin = new Thickness(0, 0, 0, 12)
        };
        panel.Children.Add(valBox);

        panel.Children.Add(new TextBlock
        {
            Text = "触发字母（单行英文/邮箱可留空；中文、短内容或多行必填，如 mail）",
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

        void TryCommit()
        {
            var check = CompletionsService.Validate(valBox.Text, trigBox.Text, _all, existing);
            if (!check.IsValid) return;
            var trig = trigBox.Text.Trim();
            var val = CompletionsService.DecodeNewlines(CompletionsService.NormalizeNewlines(valBox.Text.Trim()));
            result = new CompletionsService.Entry(val, trig.Length == 0 ? null : trig.ToLowerInvariant());
            dlg.DialogResult = true;
        }

        valBox.TextChanged += (_, _) => RefreshValidation();
        trigBox.TextChanged += (_, _) => RefreshValidation();
        okBtn.Click += (_, _) => TryCommit();
        // 内容框开启了回车换行，所以统一用 Ctrl+Enter 快捷保存
        dlg.PreviewKeyDown += (_, e) =>
        {
            if (e.Key == Key.Enter && Keyboard.Modifiers == ModifierKeys.Control)
            {
                e.Handled = true;
                TryCommit();
            }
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
