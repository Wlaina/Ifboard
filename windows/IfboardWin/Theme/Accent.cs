using System.Windows.Media;
using IfboardWin.Models;
using IfboardWin.Services;

namespace IfboardWin.Theme;

/// <summary>界面主色，名字、颜色和分组都与安卓版（AppAccent）一致。只换按钮、开关、图标这些点缀，底色和文字不变</summary>
/// <param name="InkLight">手调过的浅色文字色；空的按 <paramref name="Seed"/> 算</param>
public sealed record Accent(string Id, string Name, string Group, string Seed = "", string InkLight = "", string InkDark = "")
{
    public const string DefaultId = "coral";
    public const string FollowWindows = "windows";
    public const string Custom = "custom";

    /// <summary>Fill：按钮和打开的开关；On：放在上面的字；Ink：当文字、图标用</summary>
    public readonly record struct Tones(Color Fill, Color On, Color Ink);

    public static readonly IReadOnlyList<Accent> All =
    [
        new(FollowWindows, "跟随 Windows", "动态取色和自己调"),
        new(Custom, "自己调", "动态取色和自己调"),

        new("coral", "珊瑚", "暖色", "#CC785C", "#A9583E", "#E0957B"),
        new("brick", "砖红", "暖色", "#B4483C"),
        new("orange", "橘橙", "暖色", "#D2712B"),
        new("amber", "琥珀", "暖色", "#B0742A", "#85540F", "#E8A55A"),
        new("honey", "蜜黄", "暖色", "#E0B341"),
        new("sakura", "樱粉", "暖色", "#E08FA4"),
        new("rose", "玫红", "暖色", "#B85A7A", "#963C5E", "#E297B1"),
        new("berry", "莓紫", "暖色", "#96416F"),

        new("olive", "橄榄", "冷色", "#7C8540"),
        new("green", "松绿", "冷色", "#5C8A5E", "#40683F", "#94C295"),
        new("mint", "薄荷", "冷色", "#6FBF9F"),
        new("teal", "青瓷", "冷色", "#3D8D7F", "#2A6E62", "#6CC2B2"),
        new("sky", "天青", "冷色", "#3A94BD"),
        new("blue", "雾蓝", "冷色", "#4F7CAC", "#355F8C", "#93B8DF"),
        new("indigo", "靛蓝", "冷色", "#4A5BB0"),
        new("violet", "藤紫", "冷色", "#8468B0", "#65499A", "#B9A4DE"),

        new("graphite", "石墨", "中性", "#6B6E73"),
        new("slate", "青灰", "中性", "#61758A"),
        new("cocoa", "可可", "中性", "#80604F"),
        new("sand", "沙色", "中性", "#B39B7A"),
    ];

    public static Accent Of(string? id) => All.FirstOrDefault(a => a.Id == id) ?? All.First(a => a.Id == DefaultId);

    public static Tones Resolve(AppSettings s, bool dark) => Of(s.Accent).TonesFor(s.AccentColor, dark);

    public Tones TonesFor(string? customColor, bool dark)
    {
        var card = Parse(dark ? WarmPaperPalette.CardDark : WarmPaperPalette.CardLight);
        var text = Parse(dark ? WarmPaperPalette.TextDark : WarmPaperPalette.TextLight);
        var seed = Id switch
        {
            FollowWindows => SystemThemeService.Opaque(SystemThemeService.GetWindowsAccentColor()),
            Custom => TryParse(customColor) ?? Parse(Of(DefaultId).Seed),
            _ => Parse(Seed)
        };
        // 自己调的颜色可能和卡片几乎一样，拉开一点，不然按钮和开关看不见
        var fill = Legible(seed, card, text, 1.4);
        var ink = dark ? InkDark : InkLight;
        return new Tones(
            fill,
            Contrast(Colors.White, fill) >= 2.9 ? Colors.White : Parse("#1B1A18"),
            ink.Length > 0 ? Parse(ink) : Legible(seed, card, text, 4.5));
    }

    /// <summary>认 #RRGGBB 和 RRGGBB，别的返回 null</summary>
    public static Color? TryParse(string? hex)
    {
        var h = hex?.Trim().TrimStart('#') ?? "";
        if (h.Length != 6 || !int.TryParse(h, System.Globalization.NumberStyles.HexNumber, null, out var v)) return null;
        return Color.FromRgb((byte)(v >> 16), (byte)(v >> 8), (byte)v);
    }

    public static string Hex(Color c) => $"#{c.R:X2}{c.G:X2}{c.B:X2}";

    public static double Contrast(Color a, Color b)
    {
        var x = Luminance(a);
        var y = Luminance(b);
        return (Math.Max(x, y) + 0.05) / (Math.Min(x, y) + 0.05);
    }

    private static Color Parse(string hex) => WarmPaperPalette.ParseColor(hex);

    private static double Luminance(Color c)
    {
        static double Lin(byte v)
        {
            var s = v / 255d;
            return s <= 0.04045 ? s / 12.92 : Math.Pow((s + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * Lin(c.R) + 0.7152 * Lin(c.G) + 0.0722 * Lin(c.B);
    }

    /// <summary>把颜色往文字色靠，直到放在底色上对比度够</summary>
    private static Color Legible(Color color, Color on, Color text, double ratio)
    {
        for (var i = 0; i <= 10; i++)
        {
            var c = SystemThemeService.Blend(color, text, i / 10d);
            if (Contrast(c, on) >= ratio) return c;
        }
        return text;
    }
}
