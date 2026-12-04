using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// 剪贴板同步配对：查看本机配对码 / 输入其他设备的配对码。纯代码构建，沿用暖纸主题资源。
/// 配对码就是同步的钥匙：只在本窗口里显示，不放进剪贴板（避免进入剪贴板历史或被同步出去）。
/// </summary>
public sealed class PairingWindow : Window
{
    /// <summary>显示配对码（只读）</summary>
    public static void ShowCode(Window? owner, string code, string? fingerprint)
    {
        var w = new PairingWindow("本机配对码", owner);
        w.AddText("在手机「Ifboard 设置 → 剪贴板同步配对 → 输入配对码」里输入下面这串字符。\n它就是同步的钥匙：不要截图分享、不要发给别人。");
        var box = w.CodeBox(code, readOnly: true);
        w.AddText($"钥匙指纹：{fingerprint}（各设备显示的指纹相同，才说明配对成功）", muted: true);
        w.AddButtons(("完成", true, () => w.DialogResult = true));
        w.Loaded += (_, _) => box.Focus();
        w.ShowDialog();
    }

    /// <summary>输入配对码；返回解析后的配对码文本（格式已校验），取消返回 null</summary>
    public static string? AskCode(Window? owner)
    {
        var w = new PairingWindow("输入配对码", owner);
        w.AddText("在已配对的手机上打开「Ifboard 设置 → 剪贴板同步配对 → 查看本机配对码」，把 24 位配对码输入到这里（不区分大小写，横线可省略）。");
        var box = w.CodeBox("", readOnly: false);
        var err = w.AddText("", muted: true);
        string? result = null;
        w.AddButtons(
            ("确定", true, () =>
            {
                if (PairingCode.Parse(box.Text) == null)
                {
                    err.Text = "格式不对：应为 24 位字母和数字。";
                    err.Foreground = (Brush)w.FindResource("WpErrorBrush");
                    return;
                }
                result = box.Text;
                w.DialogResult = true;
            }),
            ("取消", false, () => w.DialogResult = false));
        w.Loaded += (_, _) => box.Focus();
        return w.ShowDialog() == true ? result : null;
    }

    private readonly StackPanel _panel = new() { Margin = new Thickness(24, 20, 24, 20), MaxWidth = 460 };

    private PairingWindow(string title, Window? owner)
    {
        Title = title;
        Owner = owner;
        SizeToContent = SizeToContent.WidthAndHeight;
        ResizeMode = ResizeMode.NoResize;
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

    private TextBox CodeBox(string text, bool readOnly)
    {
        var box = new TextBox
        {
            Text = text,
            IsReadOnly = readOnly,
            FontSize = 22,
            FontFamily = (FontFamily)FindResource("WpMonoFont"),
            HorizontalContentAlignment = HorizontalAlignment.Center,
            CharacterCasing = CharacterCasing.Upper,
            MaxLength = 40,
            Margin = new Thickness(0, 4, 0, 12),
            MinWidth = 400
        };
        if (TryFindResource("WarmTextBoxStyle") is Style st) box.Style = st;
        // 配对码只有字母和数字：关掉中文输入法，否则拼音会把字母转成汉字
        System.Windows.Input.InputMethod.SetIsInputMethodEnabled(box, false);
        // 只读时禁止复制到剪贴板：配对码不该进入剪贴板历史
        if (readOnly)
        {
            box.CommandBindings.Add(new System.Windows.Input.CommandBinding(System.Windows.Input.ApplicationCommands.Copy, (_, _) => { }, (_, e) => { e.CanExecute = false; e.Handled = true; }));
            box.CommandBindings.Add(new System.Windows.Input.CommandBinding(System.Windows.Input.ApplicationCommands.Cut, (_, _) => { }, (_, e) => { e.CanExecute = false; e.Handled = true; }));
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
            var b = new Button { Content = text, Margin = new Thickness(10, 0, 0, 0), IsDefault = primary, IsCancel = !primary };
            if (TryFindResource(primary ? "BrandButtonStyle" : "GhostButtonStyle") is Style s) b.Style = s;
            b.Click += (_, _) => onClick();
            row.Children.Add(b);
        }
        _panel.Children.Add(row);
    }
}
