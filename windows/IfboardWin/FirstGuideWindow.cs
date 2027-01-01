using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>全新安装后第一次打开时的短引导：怎么打字 → 试打一下 → 要不要配同步。每步都能跳过，关掉就不再出现。</summary>
public sealed class FirstGuideWindow : Window
{
    /// <summary>返回 true 表示想现在就配置同步</summary>
    /// <param name="applySchema">换成指定的输入方案；成功返回 null，失败返回给用户看的话</param>
    public static bool Run(Window owner, string currentSchema, bool askSync, Func<string, Task<string?>> applySchema)
    {
        var w = new FirstGuideWindow(owner, currentSchema, askSync, applySchema);
        w.ShowDialog();
        return w._wantsSync;
    }

    private readonly TextBlock _badge = new() { FontSize = 12, Margin = new Thickness(0, 0, 0, 4) };
    private readonly TextBlock _title = new() { FontSize = 22, FontWeight = FontWeights.Medium, Margin = new Thickness(0, 0, 0, 4) };
    private readonly TextBlock _subtitle = new() { FontSize = 13, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 16) };
    private readonly StackPanel _body = new();
    private readonly StackPanel _footer = new() { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 18, 0, 0) };

    private readonly Func<string, Task<string?>> _applySchema;
    private readonly bool _askSync;
    private string _schema;
    private bool _wantsSync;

    private FirstGuideWindow(Window owner, string currentSchema, bool askSync, Func<string, Task<string?>> applySchema)
    {
        _schema = currentSchema;
        _askSync = askSync;
        _applySchema = applySchema;
        Title = "欢迎使用 Ifboard";
        Owner = owner;
        Width = 520;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Theme.WindowReveal.Attach(this);
        Background = (Brush)FindResource("WpCanvasBrush");
        Foreground = (Brush)FindResource("WpTextBrush");
        FontFamily = (FontFamily)FindResource("WpUiFont");
        _badge.Foreground = (Brush)FindResource("WpBrandInkBrush");
        _title.FontFamily = (FontFamily)FindResource("WpSerifFont");
        _subtitle.Foreground = (Brush)FindResource("WpMutedBrush");

        var root = new StackPanel { Margin = new Thickness(26, 22, 26, 22) };
        foreach (var part in new UIElement[] { _badge, _title, _subtitle, _body, _footer }) root.Children.Add(part);
        Content = root;
        ShowTyping();
    }

    private void Begin(int step, string title, string subtitle)
    {
        _badge.Text = $"第 {step} 步，共 {(_askSync ? 3 : 2)} 步";
        _title.Text = title;
        _subtitle.Text = subtitle;
        _body.Children.Clear();
        _footer.Children.Clear();
    }

    // ---------------------------------------------------------------- 1 平时怎么打字

    internal enum Kind { Full, Double, Other }

    internal static Kind KindOf(string schema) =>
        schema == RimeSchemaCatalog.RimeIce ? Kind.Full
        : RimeSchemaCatalog.Find(schema)?.Category == SchemaCategory.DoublePinyin ? Kind.Double
        : Kind.Other;

    private void ShowTyping()
    {
        Begin(1, "选择输入方案", "默认全拼，可在「输入方案」中更改。");
        var kind = KindOf(_schema);

        var seg = new StackPanel { Orientation = Orientation.Horizontal };
        RadioButton Choice(string text, Kind k)
        {
            var r = new RadioButton { Content = text, GroupName = "GuideKind", IsChecked = k == kind, Style = (Style)FindResource("SegmentRadioStyle"), MinWidth = 84 };
            seg.Children.Add(r);
            return r;
        }
        var full = Choice("全拼", Kind.Full);
        var dbl = Choice("双拼", Kind.Double);
        var other = Choice("其他", Kind.Other);
        _body.Children.Add(new Border { Style = (Style)FindResource("SegmentHostStyle"), Child = seg, HorizontalAlignment = HorizontalAlignment.Left });

        var list = new ComboBox { DisplayMemberPath = "Name", Margin = new Thickness(0, 14, 0, 0), Width = 220, HorizontalAlignment = HorizontalAlignment.Left };
        var hint = Hint("");
        hint.Margin = new Thickness(0, 10, 0, 0);
        _body.Children.Add(list);
        _body.Children.Add(hint);

        void Refresh()
        {
            var k = dbl.IsChecked == true ? Kind.Double : other.IsChecked == true ? Kind.Other : Kind.Full;
            var options = RimeSchemaCatalog.All.Where(o => KindOf(o.Id) == k && (o.Id == _schema || RimeSchemaCatalog.Installed(o.Id))).ToList();
            list.Visibility = k == Kind.Full ? Visibility.Collapsed : Visibility.Visible;
            list.ItemsSource = options;
            list.SelectedItem = options.FirstOrDefault(o => o.Id == _schema) ?? options.FirstOrDefault(o => o.Id == RimeSchemaCatalog.Flypy) ?? options.FirstOrDefault();
            hint.Text = k switch
            {
                Kind.Full => "输入完整拼音，例如 nihao → 你好。",
                Kind.Double => "每字两键，请选择双拼方案。",
                _ => "可在「输入方案」中下载五笔、仓颉、注音等方案。"
            };
        }
        full.Checked += (_, _) => Refresh();
        dbl.Checked += (_, _) => Refresh();
        other.Checked += (_, _) => Refresh();
        Refresh();

        AddButton("跳过", false, ShowTry);
        Button next = null!;
        next = AddButton("下一步", true, async () =>
        {
            var id = full.IsChecked == true ? RimeSchemaCatalog.RimeIce : (list.SelectedItem as RimeSchemaCatalog.Option)?.Id ?? _schema;
            if (id == _schema) { ShowTry(); return; }
            _body.IsEnabled = false;
            foreach (Button b in _footer.Children) b.IsEnabled = false;
            next.Content = "正在切换…";
            var error = await _applySchema(id);
            if (!IsLoaded) return;
            if (error == null)
            {
                _schema = id;
                ShowTry();
                return;
            }
            _body.IsEnabled = true;
            foreach (Button b in _footer.Children) b.IsEnabled = true;
            next.Content = "再试一次";
            hint.Text = error;
            hint.Foreground = (Brush)FindResource("WpErrorBrush");
        });
        next.Focus();
    }

    // ---------------------------------------------------------------- 2 试打

    /// <summary>用这个方案打「你好」要按的键（各种双拼都用真引擎核对过）；没有把握的方案返回 null</summary>
    internal static string? KeysForHello(string schema) => schema switch
    {
        RimeSchemaCatalog.RimeIce or "luna_pinyin" => "nihao",
        RimeSchemaCatalog.Flypy => "nihc",
        "double_pinyin" or "double_pinyin_mspy" or "double_pinyin_sogou" or "double_pinyin_abc" => "nihk",
        "double_pinyin_ziguang" => "nihq",
        "double_pinyin_jiajia" => "nihd",
        _ => null
    };

    /// <summary>输入框里现在的内容说明了什么：null = 还没看出来</summary>
    internal static string? Judge(string text, string? keys)
    {
        if (text.Contains("你好", StringComparison.Ordinal)) return "输入测试通过。";
        // 正在打拼音时，框里也会先出现字母；字母后面跟着空格才说明没有变成汉字
        return keys != null && text.Contains(keys + " ", StringComparison.OrdinalIgnoreCase)
            ? "若显示字母，请按 Win + 空格切换至 Ifboard，再按 Shift 切换至中文。"
            : null;
    }

    private void ShowTry()
    {
        var keys = KeysForHello(_schema);
        Begin(2, "输入测试", keys != null ? $"在输入框中依次按 {string.Join(" ", keys.ToCharArray())}，再按空格。" : "请在输入框中输入「你好」。");
        var box = new TextBox { Style = (Style)FindResource("WarmTextBoxStyle"), FontSize = 18, MaxLength = 200 };
        _body.Children.Add(box);
        const string tips = "打不出中文时，按 Win + 空格 切到 Ifboard。\n平时按 Shift 切换中英文，按 F4 换输入方案。";
        var hint = Hint(tips);
        hint.Margin = new Thickness(0, 12, 0, 0);
        _body.Children.Add(hint);
        box.TextChanged += (_, _) =>
        {
            var said = Judge(box.Text, keys);
            var done = box.Text.Contains("你好", StringComparison.Ordinal);
            hint.Text = said == null ? tips : done ? said + "\n平时按 Shift 切换中英文，按 F4 换输入方案。" : said;
            hint.Foreground = (Brush)FindResource(done ? "WpSageBrush" : "WpMutedBrush");
        };
        AddButton("上一步", false, ShowTyping);
        AddButton(_askSync ? "下一步" : "完成", true, () => { if (_askSync) ShowSync(); else Close(); }, isDefault: false);
        Dispatcher.BeginInvoke(() => box.Focus());
    }

    // ---------------------------------------------------------------- 3 同步

    private void ShowSync()
    {
        Begin(3, "要和手机同步吗？", "在电脑和手机之间加密同步词库、个人设置、剪贴板及文件。");
        _body.Children.Add(Hint("单设备可跳过，稍后可在「同步与传输」中设置。"));
        AddButton("以后再说", false, Close);
        AddButton("现在配置", true, () => { _wantsSync = true; Close(); });
    }

    // ---------------------------------------------------------------- 小部件

    private TextBlock Hint(string text) => new()
    {
        Text = text,
        FontSize = 12.5,
        LineHeight = 19,
        TextWrapping = TextWrapping.Wrap,
        Foreground = (Brush)FindResource("WpMutedBrush")
    };

    private Button AddButton(string text, bool primary, Action onClick, bool isDefault = true)
    {
        var b = new Button
        {
            Content = text,
            Margin = new Thickness(10, 0, 0, 0),
            IsDefault = primary && isDefault,
            Style = (Style)FindResource(primary ? "BrandButtonStyle" : "GhostButtonStyle")
        };
        b.Click += (_, _) => onClick();
        _footer.Children.Add(b);
        return b;
    }
}
