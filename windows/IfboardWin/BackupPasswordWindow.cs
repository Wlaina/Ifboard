using System.Security.Cryptography;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// 备份加密选项与恢复密码输入小窗口。
/// 样式沿用控制中心主题画刷、WarmPasswordBoxStyle 与 24 圆角卡片，深浅色模式下均保持清晰对比。
/// </summary>
public static class BackupPasswordWindow
{
    public sealed record BackupOptions(bool IncludeSecrets, string? Password);

    /// <summary>
    /// 备份前询问是否加密带上配对、同步密码与登录信息。
    /// 返回 null 表示用户取消（不执行任何备份操作）。
    /// </summary>
    public static BackupOptions? AskBackupOptions(
        Window? owner,
        string title = "备份选项",
        bool includeImportedDicts = BackupService.DefaultBackupImportedDicts,
        bool cloud = false)
    {
        // 没配对也没登录过，没什么好问的
        if (BackupSecrets.CollectFromMachine(AppSettingsService.Load()).IsEmpty) return new BackupOptions(false, null);
        BackupOptions? result = null;
        var dlg = CreateDialogWindow(owner, title, width: 460);

        var root = new StackPanel { Margin = new Thickness(24, 20, 24, 20) };
        root.Children.Add(new TextBlock
        {
            Text = title,
            FontFamily = (FontFamily)dlg.FindResource("WpSerifFont"),
            FontSize = 19,
            FontWeight = FontWeights.Medium,
            Foreground = (Brush)dlg.FindResource("WpTextBrush"),
            Margin = new Thickness(0, 0, 0, 12)
        });

        var card = new Border
        {
            Background = (Brush)dlg.FindResource("WpCardBgBrush"),
            CornerRadius = new CornerRadius(24),
            Padding = new Thickness(18, 16, 18, 16),
            Margin = new Thickness(0, 0, 0, 16)
        };
        var cardPanel = new StackPanel();

        var includeCheck = new CheckBox
        {
            Content = new TextBlock
            {
                Text = "包含配对、同步密码和登录信息",
                FontSize = 14,
                FontWeight = FontWeights.Medium,
                Foreground = (Brush)dlg.FindResource("WpTextBrush"),
                TextWrapping = TextWrapping.Wrap
            },
            IsChecked = false,
            Cursor = Cursors.Hand,
            Foreground = (Brush)dlg.FindResource("WpTextBrush")
        };
        cardPanel.Children.Add(includeCheck);

        cardPanel.Children.Add(new TextBlock
        {
            Text = "凭据使用备份密码加密。忘记密码后需重新登录。",
            Style = (Style)dlg.FindResource("HintTextStyle"),
            Margin = new Thickness(0, 6, 0, 0)
        });

        cardPanel.Children.Add(new TextBlock
        {
            Text = BackupService.ExportDictNotice(includeImportedDicts, cloud),
            Style = (Style)dlg.FindResource("HintTextStyle"),
            Margin = new Thickness(0, 6, 0, 0)
        });

        var pwdPanel = new StackPanel
        {
            Visibility = Visibility.Collapsed,
            Margin = new Thickness(0, 14, 0, 0)
        };
        pwdPanel.Children.Add(new TextBlock
        {
            Text = "设密码",
            Style = (Style)dlg.FindResource("FieldLabelStyle")
        });
        var passBox1 = new PasswordBox
        {
            Style = (Style)dlg.FindResource("WarmPasswordBoxStyle"),
            Margin = new Thickness(0, 0, 0, 10)
        };
        pwdPanel.Children.Add(passBox1);

        pwdPanel.Children.Add(new TextBlock
        {
            Text = "再输一次",
            Style = (Style)dlg.FindResource("FieldLabelStyle")
        });
        var passBox2 = new PasswordBox
        {
            Style = (Style)dlg.FindResource("WarmPasswordBoxStyle"),
            Margin = new Thickness(0, 0, 0, 8)
        };
        pwdPanel.Children.Add(passBox2);

        var reasonText = new TextBlock
        {
            Foreground = (Brush)dlg.FindResource("WpErrorBrush"),
            FontSize = 12.5,
            TextWrapping = TextWrapping.Wrap,
            Visibility = Visibility.Collapsed
        };
        pwdPanel.Children.Add(reasonText);

        cardPanel.Children.Add(pwdPanel);
        card.Child = cardPanel;
        root.Children.Add(card);

        var footer = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            HorizontalAlignment = HorizontalAlignment.Right
        };
        var cancelBtn = new Button
        {
            Content = "取消",
            Style = (Style)dlg.FindResource("GhostButtonStyle"),
            IsCancel = true,
            Margin = new Thickness(0, 0, 10, 0)
        };
        var okBtn = new Button
        {
            Content = "备份",
            Style = (Style)dlg.FindResource("BrandButtonStyle"),
            IsDefault = true
        };
        footer.Children.Add(cancelBtn);
        footer.Children.Add(okBtn);
        root.Children.Add(footer);

        void UpdateValidation()
        {
            var include = includeCheck.IsChecked == true;
            pwdPanel.Visibility = include ? Visibility.Visible : Visibility.Collapsed;
            if (!include)
            {
                reasonText.Text = "";
                reasonText.Visibility = Visibility.Collapsed;
                okBtn.IsEnabled = true;
                return;
            }

            var p1 = passBox1.Password;
            var p2 = passBox2.Password;
            string? reason = null;
            if (p1.Length == 0)
                reason = $"请输入至少 {BackupSecrets.MinPasswordLength} 个字符的密码。";
            else if (p1.Length < BackupSecrets.MinPasswordLength)
                reason = $"密码至少需要 {BackupSecrets.MinPasswordLength} 个字符。";
            else if (p2.Length == 0)
                reason = "请再输一次密码以确认。";
            else if (!string.Equals(p1, p2, StringComparison.Ordinal))
                reason = "两次输入的密码不一致。";

            if (reason != null)
            {
                reasonText.Text = reason;
                reasonText.Visibility = Visibility.Visible;
                okBtn.IsEnabled = false;
            }
            else
            {
                reasonText.Text = "";
                reasonText.Visibility = Visibility.Collapsed;
                okBtn.IsEnabled = true;
            }
        }

        includeCheck.Checked += (_, _) =>
        {
            UpdateValidation();
            passBox1.Focus();
        };
        includeCheck.Unchecked += (_, _) => UpdateValidation();
        passBox1.PasswordChanged += (_, _) => UpdateValidation();
        passBox2.PasswordChanged += (_, _) => UpdateValidation();

        okBtn.Click += (_, _) =>
        {
            UpdateValidation();
            if (!okBtn.IsEnabled) return;
            var include = includeCheck.IsChecked == true;
            result = new BackupOptions(include, include ? passBox1.Password : null);
            dlg.DialogResult = true;
        };

        UpdateValidation();
        dlg.Content = root;
        return dlg.ShowDialog() == true ? result : null;
    }

    /// <summary>
    /// 恢复时发现备份包内含加密凭据：要求输入密码解开，或选择跳过这部分、或取消整次恢复。
    /// 密码验证通过并解开后才会关闭窗口返回载荷；取消则不修改任何本机文件。
    /// </summary>
    public static RestoreSecretsDecision AskRestorePassword(Window? owner, byte[] secretsBlob, bool? includesImportedDicts = null)
    {
        var decision = new RestoreSecretsDecision(Cancel: true, Payload: null);
        var dlg = CreateDialogWindow(owner, "输入备份密码", width: 460);

        var root = new StackPanel { Margin = new Thickness(24, 20, 24, 20) };
        root.Children.Add(new TextBlock
        {
            Text = "输入备份密码",
            FontFamily = (FontFamily)dlg.FindResource("WpSerifFont"),
            FontSize = 19,
            FontWeight = FontWeights.Medium,
            Foreground = (Brush)dlg.FindResource("WpTextBrush"),
            Margin = new Thickness(0, 0, 0, 8)
        });
        var restoreHint = "输入备份密码将覆盖本机配对、同步密码和登录信息。跳过则保留本机凭据。";
        if (includesImportedDicts.HasValue)
            restoreHint += "\n" + BackupService.RestoreDictNotice(includesImportedDicts.Value);
        root.Children.Add(new TextBlock
        {
            Text = restoreHint,
            Style = (Style)dlg.FindResource("HintTextStyle"),
            Margin = new Thickness(0, 0, 0, 14)
        });

        var card = new Border
        {
            Background = (Brush)dlg.FindResource("WpCardBgBrush"),
            CornerRadius = new CornerRadius(24),
            Padding = new Thickness(18, 16, 18, 16),
            Margin = new Thickness(0, 0, 0, 16)
        };
        var cardPanel = new StackPanel();
        cardPanel.Children.Add(new TextBlock
        {
            Text = "备份密码",
            Style = (Style)dlg.FindResource("FieldLabelStyle")
        });
        var passBox = new PasswordBox
        {
            Style = (Style)dlg.FindResource("WarmPasswordBoxStyle"),
            Margin = new Thickness(0, 0, 0, 8)
        };
        cardPanel.Children.Add(passBox);

        var statusText = new TextBlock
        {
            Foreground = (Brush)dlg.FindResource("WpErrorBrush"),
            FontSize = 12.5,
            TextWrapping = TextWrapping.Wrap,
            Visibility = Visibility.Collapsed
        };
        cardPanel.Children.Add(statusText);
        card.Child = cardPanel;
        root.Children.Add(card);

        var footer = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            HorizontalAlignment = HorizontalAlignment.Right
        };
        var cancelBtn = new Button
        {
            Content = "取消",
            Style = (Style)dlg.FindResource("GhostButtonStyle"),
            IsCancel = true,
            Margin = new Thickness(0, 0, 10, 0)
        };
        var skipBtn = new Button
        {
            Content = "跳过这部分",
            Style = (Style)dlg.FindResource("GhostButtonStyle"),
            Margin = new Thickness(0, 0, 10, 0)
        };
        var restoreBtn = new Button
        {
            Content = "恢复",
            Style = (Style)dlg.FindResource("BrandButtonStyle"),
            IsDefault = true
        };
        footer.Children.Add(cancelBtn);
        footer.Children.Add(skipBtn);
        footer.Children.Add(restoreBtn);
        root.Children.Add(footer);

        var verifying = false;
        var closed = false;
        dlg.Closed += (_, _) => closed = true;

        void SetStatusMessage(string text, bool isError)
        {
            statusText.Text = text;
            statusText.Foreground = (Brush)dlg.FindResource(isError ? "WpErrorBrush" : "WpMutedBrush");
            statusText.Visibility = string.IsNullOrEmpty(text) ? Visibility.Collapsed : Visibility.Visible;
        }

        void SetBusy(bool busy)
        {
            verifying = busy;
            passBox.IsEnabled = !busy;
            restoreBtn.IsEnabled = !busy;
            skipBtn.IsEnabled = !busy;
            cancelBtn.IsEnabled = !busy;
        }

        skipBtn.Click += (_, _) =>
        {
            if (verifying) return;
            decision = new RestoreSecretsDecision(Cancel: false, Payload: null);
            dlg.DialogResult = true;
        };

        restoreBtn.Click += async (_, _) =>
        {
            if (verifying) return;
            var pwd = passBox.Password;
            if (pwd.Length == 0)
            {
                SetStatusMessage("请输入备份密码。", isError: true);
                passBox.Focus();
                return;
            }

            SetBusy(true);
            SetStatusMessage("正在验证密码…", isError: false);
            try
            {
                // 600,000 次 PBKDF2 放到后台线程，避免点击「恢复」时界面短暂停顿
                var payload = await Task.Run(() =>
                {
                    var plain = BackupSecrets.Open(secretsBlob, pwd);
                    if (plain == null) return null;
                    try
                    {
                        return BackupSecrets.ParsePayload(plain);
                    }
                    finally
                    {
                        CryptographicOperations.ZeroMemory(plain);
                    }
                });

                if (closed) return;
                if (payload == null)
                {
                    SetBusy(false);
                    SetStatusMessage("密码不对", isError: true);
                    passBox.SelectAll();
                    passBox.Focus();
                    return;
                }

                decision = new RestoreSecretsDecision(Cancel: false, Payload: payload);
                dlg.DialogResult = true;
            }
            catch (System.IO.InvalidDataException)
            {
                if (closed) return;
                SetBusy(false);
                SetStatusMessage("加密数据已损坏，无法解开；可点「跳过这部分」只恢复其他配置。", isError: true);
            }
        };

        dlg.Loaded += (_, _) => passBox.Focus();
        dlg.Content = root;
        return dlg.ShowDialog() == true ? decision : new RestoreSecretsDecision(Cancel: true, Payload: null);
    }

    private static Window CreateDialogWindow(Window? owner, string title, double width)
    {
        var w = new Window
        {
            Title = title,
            Owner = owner,
            Width = width,
            SizeToContent = SizeToContent.Height,
            ResizeMode = ResizeMode.NoResize,
            WindowStartupLocation = owner != null ? WindowStartupLocation.CenterOwner : WindowStartupLocation.CenterScreen,
            ShowInTaskbar = false
        };
        Theme.WindowReveal.Attach(w);
        w.Background = (Brush)w.FindResource("WpCanvasBrush");
        w.Foreground = (Brush)w.FindResource("WpTextBrush");
        w.FontFamily = (FontFamily)w.FindResource("WpUiFont");
        return w;
    }
}
