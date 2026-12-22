using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using IfboardWin.Services;

namespace IfboardWin.Theme;

/// <summary>
/// 设置行右边的快捷键：平时显示键帽，点一下开始录制，按下新的组合键就算数。
/// 录制时 Esc 取消、单按 Backspace 或 Delete 关掉。改动交给 <see cref="ChordPicked"/> 判断，返回的文字是不能用的原因。
/// </summary>
public class HotkeyBox : StackPanel
{
    public static readonly DependencyProperty ActionIdProperty =
        DependencyProperty.Register(nameof(ActionId), typeof(string), typeof(HotkeyBox), new PropertyMetadata(""));

    /// <summary>Services/Hotkeys.cs 里的 Id</summary>
    public string ActionId { get => (string)GetValue(ActionIdProperty); set => SetValue(ActionIdProperty, value); }

    public HotkeyAction Action => Hotkeys.Find(ActionId) ?? throw new InvalidOperationException("没有这项快捷键：" + ActionId);

    /// <summary>录到新的组合键（null 是关掉）；返回不能用的原因，能用返回 null</summary>
    public Func<HotkeyBox, Chord?, string?>? ChordPicked { get; set; }

    /// <summary>开始 / 结束录制</summary>
    public Action<bool>? RecordingChanged { get; set; }

    private readonly StackPanel _caps = new() { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
    private readonly Button _button = new();
    private readonly Button _clear = new() { Content = "关掉" };
    private readonly Button _reset = new() { Content = "恢复默认" };
    private readonly TextBlock _message = new()
    {
        FontSize = 12.5, TextWrapping = TextWrapping.Wrap, MaxWidth = 340, Margin = new Thickness(0, 6, 4, 0),
        HorizontalAlignment = HorizontalAlignment.Right, TextAlignment = TextAlignment.Right, Visibility = Visibility.Collapsed
    };

    private Chord? _chord;
    private bool _recording;
    private bool _ctrl, _alt, _shift, _win;
    private int _mainKey;
    private IntPtr _hook;
    private readonly HookProc _hookProc;

    public HotkeyBox()
    {
        _hookProc = OnHook;
        VerticalAlignment = VerticalAlignment.Center;
        _button.Content = _caps;
        _button.SetResourceReference(StyleProperty, "HotkeyButtonStyle");
        _button.Click += (_, _) => { if (_recording) Stop(); else Start(); };
        _button.LostKeyboardFocus += (_, _) => Stop();
        IsVisibleChanged += (_, _) => { if (!IsVisible) Stop(); };
        foreach (var b in new[] { _clear, _reset })
        {
            b.SetResourceReference(StyleProperty, "TextButtonStyle");
            b.VerticalAlignment = VerticalAlignment.Center;
        }
        _clear.Click += (_, _) => Pick(null);
        _reset.Click += (_, _) => Pick(Chord.Parse(Action.Default));

        var row = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
        row.Children.Add(_reset);
        row.Children.Add(_clear);
        row.Children.Add(_button);
        Children.Add(row);
        Children.Add(_message);
    }

    /// <summary>显示现在的组合键；warning 是一直留着的提醒（例如被别的程序占用）</summary>
    public void Show(Chord? chord, string? warning = null)
    {
        _chord = chord;
        if (!_recording) Render();
        SetMessage(warning, error: true);
    }

    public void SetMessage(string? text, bool error)
    {
        _message.Text = text ?? "";
        _message.Visibility = string.IsNullOrEmpty(text) ? Visibility.Collapsed : Visibility.Visible;
        _message.SetResourceReference(TextBlock.ForegroundProperty, error ? "WpErrorBrush" : "WpAmberBrush");
    }

    private void Render()
    {
        if (_chord is { } c) SetCaps(c.Parts());
        else SetText("点这里设置", "WpMutedBrush");
        _clear.Visibility = _chord == null ? Visibility.Collapsed : Visibility.Visible;
        _reset.Visibility = Action.Default.Length == 0 || _chord == Chord.Parse(Action.Default) ? Visibility.Collapsed : Visibility.Visible;
        AutomationProperties.SetName(_button, $"{Action.Name}：{_chord?.ToString() ?? "没有设置"}");
        AutomationProperties.SetAutomationId(_button, "Hotkey_" + ActionId);
        AutomationProperties.SetAutomationId(_clear, "HotkeyClear_" + ActionId);
        AutomationProperties.SetAutomationId(_reset, "HotkeyReset_" + ActionId);
        _button.ToolTip = "点一下，再按新的组合键";
    }

    private void SetCaps(IEnumerable<string> parts)
    {
        _caps.Children.Clear();
        foreach (var part in parts)
        {
            var text = new TextBlock { Text = part };
            text.SetResourceReference(StyleProperty, "KeyCapTextStyle");
            var cap = new Border { Child = text, Margin = new Thickness(2.5, 0, 2.5, 0) };
            cap.SetResourceReference(StyleProperty, "KeyCapStyle");
            _caps.Children.Add(cap);
        }
    }

    private void SetText(string text, string brush)
    {
        _caps.Children.Clear();
        var t = new TextBlock { Text = text, FontSize = 13, Margin = new Thickness(6, 0, 6, 0), VerticalAlignment = VerticalAlignment.Center };
        t.SetResourceReference(TextBlock.ForegroundProperty, brush);
        _caps.Children.Add(t);
    }

    private void Start()
    {
        _recording = true;
        RecordingChanged?.Invoke(true);
        SetMessage("Esc 取消，单按 Backspace 关掉", error: false);
        _message.SetResourceReference(TextBlock.ForegroundProperty, "WpMutedBrush");
        _button.Tag = "recording";
        _clear.Visibility = _reset.Visibility = Visibility.Collapsed;
        _button.Focus();
        _ctrl = _alt = _shift = _win = false;
        _mainKey = 0;
        _hook = SetWindowsHookEx(13, _hookProc, GetModuleHandle(null), 0);
        ShowHeld();
    }

    private void Stop()
    {
        if (!_recording) return;
        _recording = false;
        if (_hook != IntPtr.Zero) UnhookWindowsHookEx(_hook);
        _hook = IntPtr.Zero;
        _button.Tag = null;
        SetMessage(null, error: false);
        Render();
        RecordingChanged?.Invoke(false);
    }

    private void Pick(Chord? chord)
    {
        Stop();
        var problem = ChordPicked?.Invoke(this, chord);
        if (problem != null) SetMessage(problem, error: true);
    }

    private void ShowHeld()
    {
        var parts = new List<string>();
        if (_ctrl) parts.Add("Ctrl");
        if (_alt) parts.Add("Alt");
        if (_shift) parts.Add("Shift");
        if (_win) parts.Add("Win");
        if (parts.Count == 0) { SetText("按下新的快捷键", "WpBrandInkBrush"); return; }
        parts.Add("…");
        SetCaps(parts);
    }

    /// <summary>
    /// 只在录制的几秒里先接住全部按键：别的程序已经占用的组合键、Win 组合键平时到不了这个窗口，
    /// 按了像没反应，还会顺手执行别人的功能。等主键松开才结束，免得按得久一点就把刚设好的功能触发了。
    /// </summary>
    private IntPtr OnHook(int code, IntPtr wParam, IntPtr lParam)
    {
        if (code < 0 || !_recording) return CallNextHookEx(_hook, code, wParam, lParam);
        var vk = Marshal.ReadInt32(lParam);
        var down = wParam.ToInt32() is 0x100 or 0x104;
        switch (vk)
        {
            case 0xA2 or 0xA3 or 0x11: _ctrl = down; break;
            case 0xA4 or 0xA5 or 0x12: _alt = down; break;
            case 0xA0 or 0xA1 or 0x10: _shift = down; break;
            case 0x5B or 0x5C: _win = down; break;
            default:
                if (down && _mainKey == 0)
                {
                    _mainKey = vk;
                    var (chord, win) = (new Chord(_ctrl, _alt, _shift, vk), _win);
                    if (chord.IsKnown && !win) SetCaps(chord.Parts());
                    _picked = () => Finish(chord, win);
                }
                else if (!down && vk == _mainKey && _picked is { } done)
                {
                    _picked = null;
                    Dispatcher.BeginInvoke(done);
                }
                return 1;
        }
        if (_mainKey == 0) ShowHeld();
        return 1;
    }

    private Action? _picked;

    private void Finish(Chord chord, bool win)
    {
        if (!_recording) return;
        if (win)
        {
            Stop();
            SetMessage("带 Win 的组合键归 Windows 管，请用 Ctrl、Alt 或 Shift", error: true);
            return;
        }
        if (chord is { Ctrl: false, Alt: false, Shift: false })
        {
            if (chord.Vk == 0x1B) { Stop(); return; }
            if (chord.Vk is 0x08 or 0x2E) { Pick(null); return; }
        }
        Pick(chord);
    }

    private delegate IntPtr HookProc(int code, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr SetWindowsHookEx(int id, HookProc proc, IntPtr module, uint thread);

    [DllImport("user32.dll")]
    private static extern bool UnhookWindowsHookEx(IntPtr hook);

    [DllImport("user32.dll")]
    private static extern IntPtr CallNextHookEx(IntPtr hook, int code, IntPtr wParam, IntPtr lParam);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr GetModuleHandle(string? name);

    [DllImport("user32.dll")]
    private static extern int GetKeyboardLayoutList(int n, IntPtr[]? list);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern int ToUnicodeEx(uint vk, uint scan, byte[] state, System.Text.StringBuilder buf, int n, uint flags, IntPtr hkl);

    /// <summary>很多欧洲键盘用 Ctrl+Alt（右 Alt）打 @ € 这类符号：装了这样的键盘布局时，返回会被占掉的那个字符</summary>
    public static string? AltGrChar(Chord c)
    {
        if (!c.Ctrl || !c.Alt) return null;
        var layouts = new IntPtr[GetKeyboardLayoutList(0, null)];
        GetKeyboardLayoutList(layouts.Length, layouts);
        var state = new byte[256];
        state[0x11] = state[0x12] = 0x80;
        if (c.Shift) state[0x10] = 0x80;
        foreach (var hkl in layouts)
        {
            var buf = new System.Text.StringBuilder(8);
            // 第 3 位：不改动键盘自己的死键状态
            var n = ToUnicodeEx((uint)c.Vk, 0, state, buf, buf.Capacity, 4, hkl);
            if (n > 0 && !char.IsControl(buf[0])) return buf.ToString(0, n);
        }
        return null;
    }
}
