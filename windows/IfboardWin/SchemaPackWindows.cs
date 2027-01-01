using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// 导入方案包后或集中管理时的方案勾选弹窗：
/// 默认只勾选 1 套推荐主方案，支持自由多选、仅选推荐、全选或取消勾选，保留包外手选方案与无关设置。
/// </summary>
public sealed class SchemaPackPickWindow : Window
{
    private readonly List<CheckBox> _checks = [];
    private readonly Button _okBtn;
    private readonly bool _isAfterImport;
    private HashSet<string>? _result;

    public static HashSet<string>? Pick(
        Window? owner,
        SchemaPackService.ImportedPack pack,
        IReadOnlyList<string> selectableSchemas,
        IReadOnlyCollection<string> initialSelected,
        string? recommendedSchema,
        bool isAfterImport,
        Func<string, string>? nameResolver = null)
    {
        var win = new SchemaPackPickWindow(
            owner, pack, selectableSchemas, initialSelected, recommendedSchema, isAfterImport, nameResolver);
        win.ShowDialog();
        return win._result;
    }

    private SchemaPackPickWindow(
        Window? owner,
        SchemaPackService.ImportedPack pack,
        IReadOnlyList<string> selectableSchemas,
        IReadOnlyCollection<string> initialSelected,
        string? recommendedSchema,
        bool isAfterImport,
        Func<string, string>? nameResolver)
    {
        _isAfterImport = isAfterImport;
        Title = isAfterImport ? $"选择要启用的方案 — {pack.Name}" : $"管理启用方案 — {pack.Name}";
        Owner = owner;
        Width = 540;
        SizeToContent = SizeToContent.Height;
        MaxHeight = 640;
        ResizeMode = ResizeMode.NoResize;
        Theme.WindowReveal.Attach(this);
        WindowStartupLocation = owner != null ? WindowStartupLocation.CenterOwner : WindowStartupLocation.CenterScreen;
        Background = (Brush)FindResource("WpCanvasBrush");
        Foreground = (Brush)FindResource("WpTextBrush");
        FontFamily = (FontFamily)FindResource("WpUiFont");

        var resolveName = nameResolver ?? (id => SchemaPackService.DisplaySchemaName(id));
        var selectedSet = new HashSet<string>(initialSelected, StringComparer.OrdinalIgnoreCase);

        var root = new DockPanel { Margin = new Thickness(24, 20, 24, 20) };

        var header = new StackPanel { Margin = new Thickness(0, 0, 0, 14) };
        header.Children.Add(new TextBlock
        {
            Text = isAfterImport ? $"已导入「{pack.Name}」" : $"「{pack.Name}」的输入方案",
            FontFamily = (FontFamily)FindResource("WpSerifFont"),
            FontSize = 21,
            FontWeight = FontWeights.Medium,
            TextWrapping = TextWrapping.Wrap
        });
        header.Children.Add(new TextBlock
        {
            Text = isAfterImport
                ? "勾选要启用的方案。取消勾选将停用对应方案。"
                : "取消勾选可停用方案。至少保留一个输入方案。",
            FontSize = 12.5,
            Foreground = (Brush)FindResource("WpMutedBrush"),
            TextWrapping = TextWrapping.Wrap,
            Margin = new Thickness(0, 5, 0, 0)
        });
        DockPanel.SetDock(header, Dock.Top);
        root.Children.Add(header);

        var footer = new DockPanel { Margin = new Thickness(0, 16, 0, 0) };
        var leftActions = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
        var rightActions = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };

        if (selectableSchemas.Count > 1)
        {
            var selectAllBtn = new Button
            {
                Style = (Style)FindResource("TextButtonStyle"),
                Content = "全选",
                MinHeight = 30,
                Padding = new Thickness(10, 0, 10, 0),
                Margin = new Thickness(0, 0, 4, 0)
            };
            selectAllBtn.Click += (_, _) =>
            {
                foreach (var cb in _checks) cb.IsChecked = true;
                UpdateOkButtonText();
            };
            leftActions.Children.Add(selectAllBtn);

            if (!string.IsNullOrWhiteSpace(recommendedSchema) &&
                selectableSchemas.Any(s => s.Equals(recommendedSchema, StringComparison.OrdinalIgnoreCase)))
            {
                var onlyRecBtn = new Button
                {
                    Style = (Style)FindResource("TextButtonStyle"),
                    Content = "仅选主方案",
                    MinHeight = 30,
                    Padding = new Thickness(10, 0, 10, 0),
                    Margin = new Thickness(0, 0, 4, 0)
                };
                onlyRecBtn.Click += (_, _) =>
                {
                    foreach (var cb in _checks)
                        cb.IsChecked = (cb.Tag as string)?.Equals(recommendedSchema, StringComparison.OrdinalIgnoreCase) == true;
                    UpdateOkButtonText();
                };
                leftActions.Children.Add(onlyRecBtn);
            }

            var clearBtn = new Button
            {
                Style = (Style)FindResource("TextButtonStyle"),
                Content = "全不选",
                MinHeight = 30,
                Padding = new Thickness(10, 0, 10, 0)
            };
            clearBtn.Click += (_, _) =>
            {
                foreach (var cb in _checks) cb.IsChecked = false;
                UpdateOkButtonText();
            };
            leftActions.Children.Add(clearBtn);
        }

        var cancelBtn = new Button
        {
            Style = (Style)FindResource("GhostButtonStyle"),
            Content = isAfterImport ? "暂不启用" : "取消",
            Margin = new Thickness(0, 0, 8, 0),
            IsCancel = true
        };
        cancelBtn.Click += (_, _) => Close();

        _okBtn = new Button
        {
            Style = (Style)FindResource("BrandButtonStyle"),
            Content = "确定",
            IsDefault = true
        };
        _okBtn.Click += (_, _) =>
        {
            _result = new HashSet<string>(
                _checks.Where(c => c.IsChecked == true && c.Tag is string).Select(c => (string)c.Tag),
                StringComparer.OrdinalIgnoreCase);
            Close();
        };

        rightActions.Children.Add(cancelBtn);
        rightActions.Children.Add(_okBtn);
        DockPanel.SetDock(rightActions, Dock.Right);
        footer.Children.Add(rightActions);
        footer.Children.Add(leftActions);
        DockPanel.SetDock(footer, Dock.Bottom);
        root.Children.Add(footer);

        var wrap = new WrapPanel { Margin = new Thickness(4, 6, 4, 2) };
        foreach (var id in selectableSchemas)
        {
            var display = resolveName(id);
            var isRec = !string.IsNullOrWhiteSpace(recommendedSchema) &&
                        id.Equals(recommendedSchema, StringComparison.OrdinalIgnoreCase);
            var label = isAfterImport && isRec && selectableSchemas.Count > 1
                ? $"{display}（推荐）"
                : display;

            var cb = new CheckBox
            {
                Style = (Style)FindResource("ChipCheckStyle"),
                Content = label,
                ToolTip = display.Equals(id, StringComparison.OrdinalIgnoreCase) ? id : $"{display}（{id}）",
                Tag = id,
                IsChecked = selectedSet.Contains(id)
            };
            cb.Checked += (_, _) => UpdateOkButtonText();
            cb.Unchecked += (_, _) => UpdateOkButtonText();
            _checks.Add(cb);
            wrap.Children.Add(cb);
        }

        var card = new Border
        {
            Style = (Style)FindResource("CardStyle"),
            Padding = new Thickness(14, 12, 14, 8),
            Margin = new Thickness(0),
            Child = new ScrollViewer
            {
                MaxHeight = 320,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
                Content = wrap
            }
        };
        root.Children.Add(card);

        Content = root;
        UpdateOkButtonText();
    }

    private void UpdateOkButtonText()
    {
        var count = _checks.Count(c => c.IsChecked == true);
        if (_isAfterImport)
            _okBtn.Content = count > 0 ? $"启用所选（{count}）" : "仅导入不启用";
        else
            _okBtn.Content = count > 0 ? $"保存（已选 {count}）" : "停用本包方案";
    }
}

/// <summary>
/// 已导入方案包集中管理窗口：
/// 展示所有已导入方案包（含自动兼容识别的旧版白霜拼音），支持多选调整启用方案、一键停用与安全整包移除。
/// </summary>
public sealed class SchemaPackManagerWindow : Window
{
    private readonly MainWindow _main;
    private readonly StackPanel _rows = new();
    private readonly TextBlock _emptyText;

    internal Func<string, string, bool> Confirm;

    internal SchemaPackManagerWindow(MainWindow main)
    {
        _main = main;
        Title = "已导入方案包";
        Width = 600;
        SizeToContent = SizeToContent.Height;
        MaxHeight = 680;
        ResizeMode = ResizeMode.NoResize;
        Theme.WindowReveal.Attach(this);
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = (Brush)FindResource("WpCanvasBrush");
        Foreground = (Brush)FindResource("WpTextBrush");
        FontFamily = (FontFamily)FindResource("WpUiFont");
        Confirm = (title, message) =>
            MessageBox.Show(this, message, title, MessageBoxButton.OKCancel, MessageBoxImage.Question) == MessageBoxResult.OK;

        var root = new DockPanel { Margin = new Thickness(24, 20, 24, 20) };

        var header = new StackPanel { Margin = new Thickness(0, 0, 0, 14) };
        header.Children.Add(new TextBlock
        {
            Text = "已导入方案包",
            FontFamily = (FontFamily)FindResource("WpSerifFont"),
            FontSize = 22,
            FontWeight = FontWeights.Medium
        });
        header.Children.Add(new TextBlock
        {
            Text = "移除方案包时保留共享文件、已修改的文件和个人词库。",
            FontSize = 12.5,
            Foreground = (Brush)FindResource("WpMutedBrush"),
            TextWrapping = TextWrapping.Wrap,
            Margin = new Thickness(0, 5, 0, 0)
        });
        DockPanel.SetDock(header, Dock.Top);
        root.Children.Add(header);

        var footer = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            HorizontalAlignment = HorizontalAlignment.Right,
            Margin = new Thickness(0, 12, 0, 0)
        };
        var closeBtn = new Button
        {
            Style = (Style)FindResource("GhostButtonStyle"),
            Content = "关闭",
            IsCancel = true
        };
        closeBtn.Click += (_, _) => Close();
        footer.Children.Add(closeBtn);
        DockPanel.SetDock(footer, Dock.Bottom);
        root.Children.Add(footer);

        _emptyText = new TextBlock
        {
            Text = "当前没有已导入的方案包。",
            FontSize = 13,
            Foreground = (Brush)FindResource("WpMutedBrush"),
            Margin = new Thickness(4, 12, 4, 12),
            Visibility = Visibility.Collapsed
        };

        var bodyStack = new StackPanel();
        bodyStack.Children.Add(_rows);
        bodyStack.Children.Add(_emptyText);

        root.Children.Add(new ScrollViewer
        {
            MaxHeight = 460,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            Content = bodyStack
        });

        Content = root;
        RefreshList();
    }

    /// <summary>生成方案包卡片摘要文案（供界面展示与单元测试复用）</summary>
    internal static string BuildPackSummary(
        SchemaPackService.ImportedPack pack,
        IReadOnlyCollection<string> enabledSchemas,
        Func<string, string>? displayName = null)
    {
        var resolve = displayName ?? (id => SchemaPackService.DisplaySchemaName(id));
        var enabledSet = new HashSet<string>(enabledSchemas, StringComparer.OrdinalIgnoreCase);
        var selectable = SchemaPackService.SelectableSchemasForDesktop(pack.Schemas, enabledSchemas);
        var enabledInPack = selectable.Where(id => enabledSet.Contains(id)).ToList();

        var schemaPart = enabledInPack.Count > 0
            ? $"已启用 {enabledInPack.Count} / {selectable.Count} 套：{string.Join("、", enabledInPack.Take(3).Select(resolve))}{(enabledInPack.Count > 3 ? " 等" : "")}"
            : $"未启用（共 {selectable.Count} 套方案）";

        return $"{schemaPart} · 记录 {pack.Files.Count} 个文件";
    }

    /// <summary>生成整包移除前的确认说明文案（清清楚楚列出停用方案、删除/恢复/保留统计）</summary>
    internal static string BuildRemovalConfirmMessage(
        SchemaPackService.PackRemovalPlan plan,
        Func<string, string>? displayName = null)
    {
        var resolve = displayName ?? (id => SchemaPackService.DisplaySchemaName(id));
        var lines = new List<string>();
        var head = $"确定要整包移除方案包「{plan.Pack.Name}」？";
        if (plan.Pack.Legacy)
            head += "（兼容识别的旧版方案包）";
        lines.Add(head);

        if (plan.SchemasToDisable.Count > 0)
            lines.Add($"将自动停用：{string.Join("、", plan.SchemasToDisable.Select(resolve))}。");

        var stats = new List<string> { $"删除 {plan.DeleteCount} 个文件" };
        if (plan.RestoreCount > 0)
            stats.Add($"从备份恢复 {plan.RestoreCount} 个原有文件");
        if (plan.KeepCount > 0)
            stats.Add($"保留 {plan.KeepCount} 个文件");
        lines.Add("本次操作将" + string.Join("，", stats) + "。");

        if (plan.KeepCount > 0)
        {
            var keepDetails = new List<string>();
            if (plan.KeepSharedCount > 0) keepDetails.Add($"共享文件 {plan.KeepSharedCount} 个");
            if (plan.KeepModifiedCount > 0) keepDetails.Add($"个人修改 {plan.KeepModifiedCount} 个");
            if (plan.KeepPersonalCount > 0) keepDetails.Add($"个人配置/词库 {plan.KeepPersonalCount} 个");
            if (plan.KeepPreexistingCount > 0) keepDetails.Add($"导入前原有文件 {plan.KeepPreexistingCount} 个");
            if (keepDetails.Count > 0)
                lines.Add("保留明细：" + string.Join("、", keepDetails) + "。");
        }

        lines.Add("共享文件、个人修改以及 *.custom.yaml、user.dict.yaml 等个人数据不会被删除；若中途出错会自动完整回滚。");
        return string.Join("\n\n", lines);
    }

    private void RefreshList()
    {
        _rows.Children.Clear();
        var packs = SchemaPackService.ListImportedPacks();
        var enabled = _main.CurrentEnabledSchemas();
        var enabledSet = new HashSet<string>(enabled, StringComparer.OrdinalIgnoreCase);

        _emptyText.Visibility = packs.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

        foreach (var pack in packs)
        {
            var selectable = SchemaPackService.SelectableSchemasForDesktop(pack.Schemas, enabled);
            var enabledInPack = selectable.Where(id => enabledSet.Contains(id)).ToList();

            var titleRow = new StackPanel { Orientation = Orientation.Horizontal };
            titleRow.Children.Add(new TextBlock
            {
                Text = pack.Name,
                FontSize = 15,
                FontWeight = FontWeights.SemiBold,
                VerticalAlignment = VerticalAlignment.Center
            });

            if (pack.Legacy)
            {
                var badgeText = new TextBlock
                {
                    Text = "旧版兼容",
                    FontSize = 11,
                    Foreground = (Brush)FindResource("WpBrandInkBrush")
                };
                titleRow.Children.Add(new Border
                {
                    Style = (Style)FindResource("BadgeStyle"),
                    Margin = new Thickness(8, 0, 0, 0),
                    Padding = new Thickness(7, 2, 7, 2),
                    Child = badgeText
                });
            }
            else if (pack.ImportedAtMs > 0)
            {
                var time = DateTimeOffset.FromUnixTimeMilliseconds(pack.ImportedAtMs).LocalDateTime.ToString("yyyy-MM-dd HH:mm");
                titleRow.Children.Add(new TextBlock
                {
                    Text = $"导入于 {time}",
                    FontSize = 11.5,
                    Foreground = (Brush)FindResource("WpMutedBrush"),
                    Margin = new Thickness(10, 0, 0, 0),
                    VerticalAlignment = VerticalAlignment.Center
                });
            }

            var detailText = new TextBlock
            {
                Text = BuildPackSummary(pack, enabled),
                FontSize = 12.5,
                Foreground = (Brush)FindResource("WpMutedBrush"),
                TextWrapping = TextWrapping.Wrap,
                Margin = new Thickness(0, 5, 0, 0)
            };

            var actions = new WrapPanel { Margin = new Thickness(0, 12, 0, 0) };

            var pickBtn = new Button
            {
                Style = (Style)FindResource("GhostButtonStyle"),
                Content = "选择方案",
                MinHeight = 30,
                Padding = new Thickness(12, 0, 12, 0),
                FontSize = 12.5,
                Margin = new Thickness(0, 0, 8, 4),
                IsEnabled = selectable.Count > 0
            };
            pickBtn.Click += async (_, _) => await PickSchemasAsync(pack);

            var disableBtn = new Button
            {
                Style = (Style)FindResource("GhostButtonStyle"),
                Content = "全部停用",
                MinHeight = 30,
                Padding = new Thickness(12, 0, 12, 0),
                FontSize = 12.5,
                Margin = new Thickness(0, 0, 8, 4),
                IsEnabled = enabledInPack.Count > 0
            };
            disableBtn.Click += async (_, _) => await DisablePackAsync(pack);

            var removeBtn = new Button
            {
                Style = (Style)FindResource("DangerButtonStyle"),
                Content = "整包移除",
                MinHeight = 30,
                Padding = new Thickness(12, 0, 12, 0),
                FontSize = 12.5,
                Margin = new Thickness(0, 0, 0, 4)
            };
            removeBtn.Click += async (_, _) => await RemovePackAsync(pack);

            actions.Children.Add(pickBtn);
            actions.Children.Add(disableBtn);
            actions.Children.Add(removeBtn);

            var cardBody = new StackPanel();
            cardBody.Children.Add(titleRow);
            cardBody.Children.Add(detailText);
            cardBody.Children.Add(actions);

            _rows.Children.Add(new Border
            {
                Style = (Style)FindResource("CardStyle"),
                Padding = new Thickness(16, 14, 16, 12),
                Margin = new Thickness(0, 0, 0, 10),
                Child = cardBody
            });
        }
    }

    private async Task PickSchemasAsync(SchemaPackService.ImportedPack pack)
    {
        var enabled = _main.CurrentEnabledSchemas();
        var selectable = SchemaPackService.SelectableSchemasForDesktop(pack.Schemas, enabled);
        var currentInPack = selectable.Where(id => enabled.Contains(id, StringComparer.OrdinalIgnoreCase)).ToList();
        var recommended = SchemaPackService.DefaultSchemaToEnable(selectable, pack.SourceFileName);

        var chosen = SchemaPackPickWindow.Pick(
            this, pack, selectable, currentInPack, recommended, isAfterImport: false);
        if (chosen == null) return;

        _rows.IsEnabled = false;
        try
        {
            var err = await _main.ApplyPackSchemaSelectionAsync(pack, chosen);
            if (err != null)
                MessageBox.Show(this, err, "无法更新方案", MessageBoxButton.OK, MessageBoxImage.Warning);
            RefreshList();
        }
        finally
        {
            _rows.IsEnabled = true;
        }
    }

    private async Task DisablePackAsync(SchemaPackService.ImportedPack pack)
    {
        _rows.IsEnabled = false;
        try
        {
            var err = await _main.DisablePackSchemasAsync(pack);
            if (err != null)
                MessageBox.Show(this, err, "无法停用方案包", MessageBoxButton.OK, MessageBoxImage.Warning);
            RefreshList();
        }
        finally
        {
            _rows.IsEnabled = true;
        }
    }

    private async Task RemovePackAsync(SchemaPackService.ImportedPack pack)
    {
        var enabled = _main.CurrentEnabledSchemas();
        var plan = SchemaPackService.PlanPackRemoval(pack.Id, currentEnabledOverride: enabled);
        if (plan == null)
        {
            RefreshList();
            return;
        }
        if (plan.BlockedReason != null)
        {
            MessageBox.Show(this, plan.BlockedReason, "无法移除方案包", MessageBoxButton.OK, MessageBoxImage.Warning);
            return;
        }

        if (!Confirm("整包移除方案包", BuildRemovalConfirmMessage(plan)))
            return;

        _rows.IsEnabled = false;
        try
        {
            var outcome = await _main.RemoveImportedPackAsync(pack.Id);
            if (outcome == null)
            {
                MessageBox.Show(this, "其他任务正在进行，请稍后重试。", "无法移除方案包", MessageBoxButton.OK, MessageBoxImage.Information);
            }
            else if (!outcome.Ok)
            {
                MessageBox.Show(this, outcome.Error!, "移除失败", MessageBoxButton.OK, MessageBoxImage.Error);
            }
            RefreshList();
        }
        finally
        {
            _rows.IsEnabled = true;
        }
    }
}
