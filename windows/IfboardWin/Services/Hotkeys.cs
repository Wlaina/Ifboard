using IfboardWin.Models;

namespace IfboardWin.Services;

/// <summary>一个组合键。存成「Ctrl+Shift+T」这样的文字；标点按美式键盘的位置写。</summary>
public readonly record struct Chord(bool Ctrl, bool Alt, bool Shift, int Vk)
{
    /// <summary>键码、显示和保存用的名字、Rime 键名、按住 Shift 时的 Rime 键名（没有就是 null）</summary>
    private static readonly (int Vk, string Name, string Rime, string? Shifted)[] Keys = BuildKeys();

    private static (int, string, string, string?)[] BuildKeys()
    {
        var list = new List<(int, string, string, string?)>
        {
            (0x20, "Space", "space", null), (0x09, "Tab", "Tab", null), (0x0D, "Enter", "Return", null),
            (0x08, "Backspace", "BackSpace", null), (0x2E, "Delete", "Delete", null), (0x2D, "Insert", "Insert", null),
            (0x24, "Home", "Home", null), (0x23, "End", "End", null),
            (0x21, "PageUp", "Page_Up", null), (0x22, "PageDown", "Page_Down", null),
            (0x25, "←", "Left", null), (0x26, "↑", "Up", null), (0x27, "→", "Right", null), (0x28, "↓", "Down", null),
            (0xBA, ";", "semicolon", "colon"), (0xBB, "=", "equal", "plus"), (0xBC, ",", "comma", "less"),
            (0xBD, "-", "minus", "underscore"), (0xBE, ".", "period", "greater"), (0xBF, "/", "slash", "question"),
            (0xC0, "`", "grave", "asciitilde"), (0xDB, "[", "bracketleft", "braceleft"),
            (0xDC, "\\", "backslash", "bar"), (0xDD, "]", "bracketright", "braceright"), (0xDE, "'", "apostrophe", "quotedbl")
        };
        for (var c = 'A'; c <= 'Z'; c++) list.Add((c, c.ToString(), char.ToLowerInvariant(c).ToString(), c.ToString()));
        string[] top = ["parenright", "exclam", "at", "numbersign", "dollar", "percent", "asciicircum", "ampersand", "asterisk", "parenleft"];
        for (var d = 0; d <= 9; d++)
        {
            list.Add(('0' + d, d.ToString(), d.ToString(), top[d]));
            list.Add((0x60 + d, $"小键盘{d}", $"KP_{d}", null));
        }
        for (var f = 1; f <= 24; f++) list.Add((0x6F + f, $"F{f}", $"F{f}", null));
        return [.. list];
    }

    public bool IsFunctionKey => Vk is >= 0x70 and <= 0x87;
    public bool IsKnown => Name.Length > 0;

    private string Name
    {
        get
        {
            var vk = Vk;
            return Array.Find(Keys, k => k.Vk == vk).Name ?? "";
        }
    }

    public IReadOnlyList<string> Parts()
    {
        var parts = new List<string>(4);
        if (Ctrl) parts.Add("Ctrl");
        if (Alt) parts.Add("Alt");
        if (Shift) parts.Add("Shift");
        parts.Add(Name);
        return parts;
    }

    public override string ToString() => string.Join("+", Parts());

    public static Chord? Parse(string? text)
    {
        if (string.IsNullOrWhiteSpace(text)) return null;
        bool ctrl = false, alt = false, shift = false;
        var rest = text.Trim();
        while (true)
        {
            if (rest.StartsWith("Ctrl+", StringComparison.OrdinalIgnoreCase)) { ctrl = true; rest = rest[5..]; }
            else if (rest.StartsWith("Alt+", StringComparison.OrdinalIgnoreCase)) { alt = true; rest = rest[4..]; }
            else if (rest.StartsWith("Shift+", StringComparison.OrdinalIgnoreCase)) { shift = true; rest = rest[6..]; }
            else break;
        }
        var key = Array.Find(Keys, k => string.Equals(k.Name, rest, StringComparison.OrdinalIgnoreCase));
        return key.Name == null ? null : new Chord(ctrl, alt, shift, key.Vk);
    }

    /// <summary>
    /// 写进 Rime 配置的键名，第一个是标准写法。按住 Shift 时引擎送来的是上档字符（F、#），
    /// 开着大写锁定又会变回下档，所以两种都写。
    /// </summary>
    public IReadOnlyList<string> RimeNames()
    {
        var vk = Vk;
        var key = Array.Find(Keys, k => k.Vk == vk);
        var prefix = (Ctrl ? "Control+" : "") + (Alt ? "Alt+" : "") + (Shift ? "Shift+" : "");
        if (key.Shifted == null) return [prefix + key.Rime];
        if (Shift) return [prefix + key.Shifted, prefix + key.Rime];
        // Ctrl+D 在开着大写锁定时送来的是 D
        return vk is >= 'A' and <= 'Z' ? [prefix + key.Rime, prefix + key.Shifted] : [prefix + key.Rime];
    }

    public static Chord? FromRime(string? name)
    {
        if (string.IsNullOrWhiteSpace(name)) return null;
        var parts = name.Trim().Split('+');
        bool ctrl = false, alt = false, shift = false;
        foreach (var p in parts[..^1])
        {
            if (p == "Control") ctrl = true;
            else if (p == "Alt") alt = true;
            else if (p == "Shift") shift = true;
            else return null;
        }
        var last = parts[^1];
        var key = Array.Find(Keys, k => k.Rime == last || k.Shifted == last);
        return key.Name == null ? null : new Chord(ctrl, alt, shift, key.Vk);
    }
}

/// <summary>一项可以自己定快捷键的功能</summary>
/// <param name="Global">true：任何软件里都能按，由控制中心登记；false：写进输入法配置，只在用 Ifboard 打字时有效</param>
/// <param name="Default">默认组合键，空表示默认不设</param>
public sealed record HotkeyAction(string Id, string Name, string Default, bool Global);

/// <summary>全部可自定义的快捷键：有哪些、默认是什么、能不能用、和谁冲突</summary>
public static class Hotkeys
{
    public const string Clip = "clip", Transfer = "transfer", Plain = "plain", Pin1 = "pin1", Pin2 = "pin2", Pin3 = "pin3",
        Sync = "sync", ClipSync = "clipsync", Main = "main", Deploy = "deploy", Restart = "restart";
    public const string Ascii = "ime.ascii", Punct = "ime.punct", Trad = "ime.trad", Full = "ime.full", Emoji = "ime.emoji",
        Menu = "ime.menu", Forget = "ime.forget";

    public static readonly IReadOnlyList<HotkeyAction> All =
    [
        new(Clip, "剪贴板面板", "Alt+V", true),
        new(Transfer, "传输文件", "Alt+Shift+T", true),
        new(Plain, "粘贴为纯文本", "", true),
        new(Pin1, "粘贴第 1 个固定条目", "", true),
        new(Pin2, "粘贴第 2 个固定条目", "", true),
        new(Pin3, "粘贴第 3 个固定条目", "", true),
        new(Sync, "立即同步词库与设置", "", true),
        new(ClipSync, "开关剪贴板同步", "", true),
        new(Main, "打开控制中心", "", true),
        new(Deploy, "重新部署", "", true),
        new(Restart, "重启输入法", "", true),
        new(Ascii, "切换中英文", "", false),
        new(Punct, "切换中英文标点", "Ctrl+.", false),
        new(Trad, "切换简体 / 繁体", "Ctrl+Shift+F", false),
        new(Full, "切换全角 / 半角", "", false),
        new(Emoji, "开关表情候选", "", false),
        new(Menu, "方案选单", "F4", false),
        new(Forget, "忘记候选词", "", false)
    ];

    public static HotkeyAction? Find(string id) => All.FirstOrDefault(a => a.Id == id);

    /// <summary>这项现在用的组合键；关掉了是 null。存的内容认不出来就用默认的</summary>
    public static Chord? Get(HotkeyAction action, AppSettings settings, RimePreferences? rime = null)
    {
        if (!action.Global) return Chord.Parse(GetRime(rime ?? RimeConfigService.LoadPreferences(), action.Id));
        if (settings.Hotkeys?.TryGetValue(action.Id, out var text) == true)
        {
            if (string.IsNullOrEmpty(text)) return null;
            if (Chord.Parse(text) is { } custom) return custom;
        }
        return Chord.Parse(action.Default);
    }

    /// <summary>和默认一样就不存，以后改默认键时能跟着变</summary>
    public static void SetGlobal(AppSettings settings, HotkeyAction action, Chord? chord)
    {
        settings.Hotkeys ??= [];
        if (chord == Chord.Parse(action.Default)) settings.Hotkeys.Remove(action.Id);
        else settings.Hotkeys[action.Id] = chord?.ToString() ?? "";
    }

    public static string GetRime(RimePreferences p, string id) => id switch
    {
        Ascii => p.AsciiModeKey,
        Punct => p.AsciiPunctKey,
        Trad => p.TraditionalKey,
        Full => p.FullShapeKey,
        Emoji => p.EmojiKey,
        Menu => p.MenuKey,
        Forget => p.ForgetKey,
        _ => ""
    };

    public static void SetRime(RimePreferences p, string id, string value)
    {
        switch (id)
        {
            case Ascii: p.AsciiModeKey = value; break;
            case Punct: p.AsciiPunctKey = value; break;
            case Trad: p.TraditionalKey = value; break;
            case Full: p.FullShapeKey = value; break;
            case Emoji: p.EmojiKey = value; break;
            case Menu: p.MenuKey = value; break;
            case Forget: p.ForgetKey = value; break;
        }
    }

    /// <summary>对应的功能开着、配好了才登记；关掉的功能不占着按键，设置里也不显示</summary>
    public static bool Available(string id, AppSettings s) => id switch
    {
        Clip or Plain or Pin1 or Pin2 or Pin3 => Features.ClipboardEnabled(s),
        Transfer => Features.TransferAvailable(s),
        Sync => Features.DictSyncAvailable(s),
        ClipSync => Features.ClipSyncAvailable(s),
        _ => true
    };

    /// <summary>已经有固定用途的键：打字时的按键，以及各种软件都在用的编辑键</summary>
    private static readonly Dictionary<string, string> Taken = new(StringComparer.Ordinal)
    {
        ["Ctrl+Space"] = "切换中英文", ["Ctrl+Backspace"] = "删除前一个音节", ["Ctrl+Delete"] = "忘记候选词",
        ["Ctrl+Shift+3"] = "切换中英文标点", ["Ctrl+Shift+4"] = "切换简体 / 繁体", ["Ctrl+A"] = "全选", ["Ctrl+C"] = "复制", ["Ctrl+V"] = "粘贴", ["Ctrl+X"] = "剪切", ["Ctrl+Z"] = "撤销",
        ["Ctrl+Y"] = "重做", ["Ctrl+S"] = "保存", ["Ctrl+Enter"] = "发送或换行", ["Ctrl+Tab"] = "切换标签页",
        ["Ctrl+Shift+Tab"] = "切换标签页", ["Ctrl+←"] = "移动光标", ["Ctrl+→"] = "移动光标", ["Ctrl+Shift+←"] = "选中文字",
        ["Ctrl+Shift+→"] = "选中文字", ["Ctrl+Home"] = "移动光标", ["Ctrl+End"] = "移动光标",
        ["Alt+F4"] = "关闭窗口", ["Alt+Tab"] = "切换窗口", ["Alt+Shift+Tab"] = "切换窗口", ["Ctrl+Alt+Tab"] = "切换窗口",
        ["Alt+Space"] = "窗口菜单", ["Ctrl+Alt+Delete"] = "Windows 安全选项"
    };

    /// <summary>这个组合键能不能给这项用；能用返回 null，不能用返回给人看的原因</summary>
    public static string? Reject(HotkeyAction action, Chord chord, AppSettings settings, RimePreferences rime)
    {
        if (!chord.IsKnown) return "这个键不能用，换一个试试";
        if (action.Global)
        {
            if (!chord.Ctrl && !chord.Alt && chord.Vk < 0x7C) // F13 以上普通键盘没有，单独按也不会误触
                return "请带上 Ctrl 或 Alt，不然平时打字会误触";
        }
        else
        {
            if (chord.Alt) return "打字时的快捷键不能带 Alt，请用 Ctrl 或 F 键";
            if (!chord.Ctrl && !chord.IsFunctionKey) return "请带上 Ctrl，或者用 F 键";
        }
        if (action.Id != Menu && rime.MenuKey == "F4" && chord is { Ctrl: true, Alt: false, Vk: 0xC0 }) return $"{chord} 已经用来「打开方案选单」，换一个吧";
        if (Taken.TryGetValue(chord.ToString(), out var use)) return $"{chord} 已经用来「{use}」，换一个吧";
        foreach (var other in All)
        {
            if (other.Id == action.Id) continue;
            if (Get(other, settings, rime) == chord) return $"{chord} 已经给了「{other.Name}」，先改掉那一项再用";
        }
        return null;
    }
}
