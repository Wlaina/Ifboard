using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// 同步配对：查看本机配对信息（配对码 或 配对码@中转地址） / 输入其他设备的配对信息。
/// 复制时标记为敏感内容，不进入 Windows 剪贴板历史，也不会同步到其他设备。
/// </summary>
public sealed class PairingWindow : Window
{
    /// <summary>显示配对信息（只读；已有中转地址时自动拼成 配对码@中转地址）</summary>
    public static void ShowCode(Window? owner, string code, string? fingerprint, string? relayUrl = null)
    {
        var invite = SyncInvite.Format(code, relayUrl);
        var hasRelay = invite.Contains('@');
        var w = new PairingWindow(hasRelay ? "本机配对信息" : "本机配对码", owner);
        w.AddText(hasRelay
            ? "在另一台设备上选择「输入配对信息」，粘贴配对码和中转地址。\n配对信息仅限本人设备使用，请勿分享。"
            : "在另一台设备上选择「输入配对信息」并输入配对码。\n配对信息仅限本人设备使用，请勿分享。");
        var box = w.CodeBox(invite, readOnly: true, wide: hasRelay);
        w.AddText($"钥匙指纹：{fingerprint}（各设备显示的指纹相同，才说明配对成功）", muted: true);
        var copyHint = w.AddText("", muted: true);
        copyHint.Visibility = Visibility.Collapsed;

        void DoCopy()
        {
            if (ClipboardSyncService.CopySensitiveText(invite))
            {
                copyHint.Text = "已复制，不记录、不参与同步";
                copyHint.Foreground = (Brush)w.FindResource("WpSageBrush");
            }
            else
            {
                copyHint.Text = "复制失败，请稍后重试或手动抄写";
                copyHint.Foreground = (Brush)w.FindResource("WpErrorBrush");
            }
            copyHint.Visibility = Visibility.Visible;
        }

        // Ctrl+C 也走敏感复制，避免进剪贴板历史
        box.CommandBindings.Add(new CommandBinding(
            ApplicationCommands.Copy,
            (_, e) => { DoCopy(); e.Handled = true; },
            (_, e) => { e.CanExecute = true; e.Handled = true; }));

        var qr = false;
        w.AddButtons(
            ("显示二维码", false, () => { qr = true; w.DialogResult = true; }),
            (hasRelay ? "复制配对信息" : "复制配对码", false, DoCopy),
            ("完成", true, () => w.DialogResult = true));
        w.Loaded += (_, _) => box.Focus();
        w.ShowDialog();
        if (qr) JoinWindow.ShowCode(owner, gives: true);
    }

    /// <summary>输入配对信息（支持 配对码@中转地址 或 仅配对码）；取消返回 null。扫码加入的已经在里面办完，joined 为 true</summary>
    public static SyncInvite.Parsed? AskInvite(Window? owner, out bool joined)
    {
        Func<bool>? join = null;
        var w = new PairingWindow("输入配对信息", owner);
        w.AddText("粘贴配对信息或使用已配对的手机扫码。\n支持完整配对信息或 24 位配对码，不区分大小写，可省略连字符。");
        var box = w.CodeBox("", readOnly: false, wide: true);
        var err = w.AddText("", muted: true);
        SyncInvite.Parsed? result = null;
        w.AddButtons(
            ("显示二维码", false, () => { join = () => JoinWindow.ShowCode(owner, gives: false); w.DialogResult = false; }),
            ("取消", false, () => w.DialogResult = false),
            ("确定", true, () =>
            {
                if (JoinTicket.LooksLike(box.Text))
                {
                    var text = box.Text;
                    join = () => JoinWindow.UseTicket(owner, text);
                    w.DialogResult = false;
                    return;
                }
                var parsed = SyncInvite.Parse(box.Text);
                if (parsed == null)
                {
                    err.Text = SyncInvite.IsDeviceId(box.Text)
                        ? "设备号无法用于配对。请在另一台设备上选择「复制配对信息」。"
                        : "格式不对：应为 24 位配对码，或「配对码@中转地址」。";
                    err.Foreground = (Brush)w.FindResource("WpErrorBrush");
                    return;
                }
                result = parsed;
                w.DialogResult = true;
            }));
        w.Loaded += (_, _) => box.Focus();
        var ok = w.ShowDialog() == true;
        joined = join?.Invoke() == true;
        return ok ? result : null;
    }

    private readonly StackPanel _panel = new() { Margin = new Thickness(24, 20, 24, 20), MaxWidth = 540 };

    private PairingWindow(string title, Window? owner)
    {
        Title = title;
        Owner = owner;
        SizeToContent = SizeToContent.WidthAndHeight;
        ResizeMode = ResizeMode.NoResize;
        Theme.WindowReveal.Attach(this);
        WindowStartupLocation = owner != null ? WindowStartupLocation.CenterOwner : WindowStartupLocation.CenterScreen;
        Background = (Brush)FindResource("WpCanvasBrush");
        Foreground = (Brush)FindResource("WpTextBrush");
        FontFamily = (FontFamily)FindResource("WpUiFont");
        Content = _panel;
    }

    private TextBlock AddText(string text, bool muted = false)
    {
        var t = new TextBlock
        {
            Text = text,
            TextWrapping = TextWrapping.Wrap,
            Margin = new Thickness(0, 0, 0, 10),
            Foreground = (Brush)FindResource(muted ? "WpMutedBrush" : "WpTextSecondaryBrush")
        };
        _panel.Children.Add(t);
        return t;
    }

    private TextBox CodeBox(string text, bool readOnly, bool wide)
    {
        var box = new TextBox
        {
            Text = text,
            IsReadOnly = readOnly,
            FontSize = wide ? 15 : 21,
            FontFamily = (FontFamily)FindResource("WpMonoFont"),
            HorizontalContentAlignment = HorizontalAlignment.Center,
            MaxLength = 512,
            Margin = new Thickness(0, 4, 0, 12),
            MinWidth = wide ? 460 : 400
        };
        if (TryFindResource("WarmTextBoxStyle") is Style st) box.Style = st;
        // 关掉中文输入法，避免拼音把字母转成汉字
        InputMethod.SetIsInputMethodEnabled(box, false);
        if (readOnly)
        {
            box.CommandBindings.Add(new CommandBinding(
                ApplicationCommands.Cut,
                (_, _) => { },
                (_, e) => { e.CanExecute = false; e.Handled = true; }));
            box.ContextMenu = null;
        }
        _panel.Children.Add(box);
        return box;
    }

    private void AddButtons(params (string Text, bool Primary, Action OnClick)[] buttons)
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
        foreach (var (text, primary, onClick) in buttons)
        {
            var b = new Button
            {
                Content = text,
                Margin = new Thickness(10, 0, 0, 0),
                IsDefault = primary,
                IsCancel = text == "取消"
            };
            if (TryFindResource(primary ? "BrandButtonStyle" : "GhostButtonStyle") is Style s) b.Style = s;
            b.Click += (_, _) => onClick();
            row.Children.Add(b);
        }
        _panel.Children.Add(row);
    }
}
