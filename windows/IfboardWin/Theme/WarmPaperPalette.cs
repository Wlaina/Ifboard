using System.Windows;
using System.Windows.Media;
using IfboardWin.Models;
using IfboardWin.Services;

namespace IfboardWin.Theme;

/// <summary>
/// 暖纸色板，和安卓版的设置同一套：奶油色画布，卡片靠色块分层，不用描边和阴影；主色可以换（<see cref="Accent"/>）。
/// 深浅和主色都没变时直接跳过，避免每次打开菜单都替换全部画刷、让整窗重新解析资源。
/// </summary>
public static class WarmPaperPalette
{
    public const string CardLight = "#EFE9DE", CardDark = "#282623";
    public const string TextLight = "#141413", TextDark = "#FAF9F5";

    private static (bool Dark, Accent.Tones Tones)? _applied;
    private static ResourceDictionary? _appliedTo;

    public static bool IsDarkActive(UiThemeMode mode) => mode switch
    {
        UiThemeMode.Dark => true,
        UiThemeMode.Light => false,
        _ => SystemThemeService.IsWindowsDarkMode()
    };

    public static void ApplyToResources(ResourceDictionary res, AppSettings settings)
    {
        var dark = IsDarkActive(settings.UiMode);
        var tones = Accent.Resolve(settings, dark);
        if (_applied == (dark, tones) && ReferenceEquals(_appliedTo, res)) return;
        _applied = (dark, tones);
        _appliedTo = res;

        SetBrush(res, "WpCanvasBrush", dark ? "#181715" : "#FAF9F5");
        SetBrush(res, "WpSidebarBrush", dark ? "#1E1D1B" : "#F6F3EC"); // 左边一列比右边深一点点，看得出是一整条
        SetBrush(res, "WpSurfaceBrush", dark ? "#1F1E1B" : "#FAF9F5");
        SetBrush(res, "WpCardBgBrush", dark ? CardDark : CardLight);
        SetBrush(res, "WpCardSubtleBrush", dark ? "#23211E" : "#F4F0E7");
        SetBrush(res, "WpGlassBgBrush", dark ? "#1F1E1B" : "#FAF9F5");
        SetBrush(res, "WpGlassBorderBrush", dark ? "#34312D" : "#E6DFD8");
        SetBrush(res, "WpNavPillBgBrush", dark ? "#12FFFFFF" : "#0D141413");
        SetBrush(res, "WpTextBrush", dark ? TextDark : TextLight);
        SetBrush(res, "WpTextSecondaryBrush", dark ? "#D5D2C9" : "#3D3D3A");
        SetBrush(res, "WpMutedBrush", dark ? "#B0ADA4" : "#5C5A54");
        SetBrush(res, "WpDividerBrush", dark ? "#3A3732" : "#DFD7CA");
        SetBrush(res, "WpBorderStrongBrush", dark ? "#45413B" : "#D3CABD");
        SetBrush(res, "WpInputBgBrush", dark ? "#1C1B19" : "#FAF9F5");
        SetBrush(res, "WpBrandBrush", tones.Fill);
        SetBrush(res, "WpOnBrandBrush", tones.On);
        SetBrush(res, "WpBrandInkBrush", tones.Ink);
        // 鼠标移上去：往文字色靠一点，深浅色下都看得出变化
        SetBrush(res, "WpBrandHoverBrush", SystemThemeService.Blend(tones.Fill, ParseColor(dark ? TextDark : TextLight), 0.12));
        SetBrush(res, "WpBrandSoftBrush", WithAlpha(tones.Fill, dark ? (byte)0x33 : (byte)0x21));
        SetBrush(res, "WpSageBrush", dark ? "#7FBF8C" : "#4E8A5B");
        SetBrush(res, "WpSageSoftBrush", dark ? "#307FBF8C" : "#224E8A5B");
        SetBrush(res, "WpErrorBrush", dark ? "#ED8079" : "#C64545");
        SetBrush(res, "WpErrorSoftBrush", dark ? "#30ED8079" : "#14C64545");
        SetBrush(res, "WpAmberBrush", dark ? "#E8A55A" : "#B0742A");
        SetBrush(res, "WpAmberSoftBrush", dark ? "#24E8A55A" : "#1FB0742A");
        SetBrush(res, "WpSwitchOffTrackBrush", dark ? "#45413B" : "#D3CABD");
        SetBrush(res, "WpSwitchThumbBrush", "#FFFFFF");
        SetBrush(res, "WpSegmentOnBrush", dark ? "#45413B" : "#FFFFFF");

        // 分类图标的颜色：同一组一样，深色模式下暗一点
        foreach (var (key, hue) in new[] { ("WpHueKeysBrush", "#4F7CAC"), ("WpHueLookBrush", "#8468B0"), ("WpHueSyncBrush", "#B98324"), ("WpHueHelpBrush", "#6B6E73") })
            SetBrush(res, key, dark ? SystemThemeService.Blend(ParseColor(hue), Colors.Black, 0.12) : ParseColor(hue));

        // 背景色晕很淡：先保证文字清晰
        SetGlowBrush(res, "WpGlow1Brush", WithAlpha(tones.Fill, dark ? (byte)0x18 : (byte)0x1C));
        SetGlowBrush(res, "WpGlow2Brush", ParseColor(dark ? "#107D8B6A" : "#167D8B6A"));
        SetGlowBrush(res, "WpGlow3Brush", ParseColor(dark ? "#0ED6AA68" : "#14D6AA68"));
    }

    private static Color WithAlpha(Color c, byte a) => Color.FromArgb(a, c.R, c.G, c.B);

    public static Color ParseColor(string hex) =>
        (Color)ColorConverter.ConvertFromString(hex);

    private static void SetGlowBrush(ResourceDictionary res, string key, Color centerColor)
    {
        var edge = Color.FromArgb(0, centerColor.R, centerColor.G, centerColor.B);
        var brush = new RadialGradientBrush(centerColor, edge);
        brush.Freeze();
        res[key] = brush;
    }

    private static void SetBrush(ResourceDictionary res, string key, string hex) => SetBrush(res, key, ParseColor(hex));

    private static void SetBrush(ResourceDictionary res, string key, Color color)
    {
        var brush = new SolidColorBrush(color);
        brush.Freeze();
        res[key] = brush;
    }
}
