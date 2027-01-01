using System.IO;
using System.Text;
using System.Windows.Media;
using IfboardWin.Models;

namespace IfboardWin.Services;

public static class WeaselSkinService
{
    internal sealed record AccentPreset(
        ThemePresetKind Kind,
        string LightId,
        string DisplayName,
        string EnglishName,
        Color Accent)
    {
        public string DarkId => LightId + "_dark";
    }

    internal static readonly IReadOnlyList<AccentPreset> ExtraPresets =
    [
        new(ThemePresetKind.MistBlue, "ifboard_mist_blue", "雾蓝", "Mist Blue", Color.FromRgb(0x4A, 0x7F, 0xB5)),
        new(ThemePresetKind.PineGreen, "ifboard_pine_green", "松针绿", "Pine Green", Color.FromRgb(0x4F, 0x80, 0x60)),
        new(ThemePresetKind.RosePink, "ifboard_rose_pink", "玫粉", "Rose Pink", Color.FromRgb(0xD0, 0x70, 0x8C)),
        new(ThemePresetKind.GrapePurple, "ifboard_grape_purple", "葡萄紫", "Grape Purple", Color.FromRgb(0x84, 0x66, 0xB8)),
        new(ThemePresetKind.LakeTeal, "ifboard_lake_teal", "湖水青", "Lake Teal", Color.FromRgb(0x2F, 0x8F, 0x94)),
        new(ThemePresetKind.GraphiteGray, "ifboard_graphite_gray", "石墨灰", "Graphite Gray", Color.FromRgb(0x5E, 0x5E, 0x5A))
    ];

    private static AccentPreset? FindPreset(ThemePresetKind kind)
    {
        foreach (var p in ExtraPresets)
            if (p.Kind == kind) return p;
        return null;
    }

    private static AccentPreset? FindPresetById(string id)
    {
        foreach (var p in ExtraPresets)
            if (string.Equals(p.LightId, id, StringComparison.Ordinal)) return p;
        return null;
    }

    private static (WeaselColorSchemeSpec Light, WeaselColorSchemeSpec Dark) BuildPresetSchemes(AccentPreset p) =>
        SystemThemeService.BuildAccentSchemes(
            p.Accent,
            lightId: p.LightId,
            lightName: $"{p.DisplayName}／{p.EnglishName}",
            darkId: p.DarkId,
            darkName: $"{p.DisplayName}·暗色／{p.EnglishName} Dark",
            preserveLowSaturation: true,
            ensureWcagContrast: true);

    public static (WeaselColorSchemeSpec Light, WeaselColorSchemeSpec Dark) GetTerracottaSchemes() =>
    (
        new WeaselColorSchemeSpec(
            Id: "claude_terracotta",
            Name: "陶土橙／Terracotta",
            BackColor: Color.FromRgb(0xFA, 0xF9, 0xF5),
            BorderColor: Color.FromRgb(0xE6, 0xE2, 0xD6),
            TextColor: Color.FromRgb(0x14, 0x14, 0x13),
            LabelColor: Color.FromRgb(0x8C, 0x87, 0x7B),
            CommentColor: Color.FromRgb(0x9E, 0x98, 0x8B),
            HilitedBackColor: Color.FromRgb(0xD9, 0x77, 0x57),
            HilitedTextColor: Colors.White,
            HilitedLabelColor: Color.FromRgb(0xFF, 0xE8, 0xDF),
            HilitedCommentColor: Color.FromRgb(0xFF, 0xE8, 0xDF)
        ),
        new WeaselColorSchemeSpec(
            Id: "claude_terracotta_dark",
            Name: "陶土橙·暗色／Terracotta Dark",
            BackColor: Color.FromRgb(0x26, 0x26, 0x24),
            BorderColor: Color.FromRgb(0x3D, 0x3C, 0x38),
            TextColor: Color.FromRgb(0xEC, 0xE9, 0xE0),
            LabelColor: Color.FromRgb(0x8C, 0x87, 0x7B),
            CommentColor: Color.FromRgb(0x8C, 0x87, 0x7B),
            HilitedBackColor: Color.FromRgb(0xD9, 0x77, 0x57),
            HilitedTextColor: Colors.White,
            HilitedLabelColor: Color.FromRgb(0xFF, 0xE8, 0xDF),
            HilitedCommentColor: Color.FromRgb(0xFF, 0xE8, 0xDF)
        )
    );

    public static (WeaselColorSchemeSpec Light, WeaselColorSchemeSpec Dark) GetWarmAmberSchemes() =>
    (
        new WeaselColorSchemeSpec(
            Id: "ifboard_warm_amber",
            Name: "暖纸琥珀／Warm Paper Amber",
            BackColor: Color.FromRgb(0xF9, 0xF5, 0xEB),
            BorderColor: Color.FromRgb(0xE2, 0xD7, 0xC1),
            TextColor: Color.FromRgb(0x22, 0x1B, 0x12),
            LabelColor: Color.FromRgb(0x8A, 0x7B, 0x63),
            CommentColor: Color.FromRgb(0x9A, 0x8B, 0x74),
            HilitedBackColor: Color.FromRgb(0xB8, 0x6B, 0x22),
            HilitedTextColor: Colors.White,
            HilitedLabelColor: Color.FromRgb(0xFF, 0xF1, 0xDE),
            HilitedCommentColor: Color.FromRgb(0xFF, 0xF1, 0xDE)
        ),
        new WeaselColorSchemeSpec(
            Id: "ifboard_warm_amber_dark",
            Name: "暖纸琥珀·暗色／Warm Paper Amber Dark",
            BackColor: Color.FromRgb(0x22, 0x1E, 0x19),
            BorderColor: Color.FromRgb(0x3D, 0x35, 0x2B),
            TextColor: Color.FromRgb(0xF3, 0xEC, 0xDF),
            LabelColor: Color.FromRgb(0x9B, 0x8F, 0x7E),
            CommentColor: Color.FromRgb(0x9B, 0x8F, 0x7E),
            HilitedBackColor: Color.FromRgb(0xD9, 0x82, 0x2B),
            HilitedTextColor: Color.FromRgb(0x14, 0x12, 0x0F),
            HilitedLabelColor: Color.FromRgb(0x2D, 0x23, 0x16),
            HilitedCommentColor: Color.FromRgb(0x2D, 0x23, 0x16)
        )
    );

    public static (WeaselColorSchemeSpec Light, WeaselColorSchemeSpec Dark) ResolveActiveSchemes(ThemePresetKind kind) => kind switch
    {
        ThemePresetKind.SystemAccent => SystemThemeService.BuildSystemAccentSchemes(),
        ThemePresetKind.WarmAmber => GetWarmAmberSchemes(),
        ThemePresetKind.ClaudeTerracotta => GetTerracottaSchemes(),
        _ => FindPreset(kind) is { } preset ? BuildPresetSchemes(preset) : GetTerracottaSchemes()
    };

    public static void ReadCurrentIntoSettings(AppSettings settings)
    {
        if (!File.Exists(Paths.WeaselCustomYaml)) return;
        ReadIntoSettings(File.ReadAllText(Paths.WeaselCustomYaml, Encoding.UTF8), settings);
    }

    internal static void ReadIntoSettings(string text, AppSettings settings)
    {
        // 正用着导入的皮肤时，文件里的字号、圆角、间距是皮肤的，不能当成用户给内置皮肤选的
        var imported = text.Contains("style/color_scheme: " + SkinStyle.LightId, StringComparison.Ordinal);

        foreach (var rawLine in text.Split('\n'))
        {
            var line = rawLine.Trim();
            if (imported && line.StartsWith("style/", StringComparison.OrdinalIgnoreCase)) continue;
            if (line.StartsWith("style/color_scheme:", StringComparison.OrdinalIgnoreCase))
            {
                var scheme = line["style/color_scheme:".Length..].Trim();
                settings.WeaselTheme = scheme switch
                {
                    "ifboard_system_accent" => ThemePresetKind.SystemAccent,
                    "ifboard_warm_amber" => ThemePresetKind.WarmAmber,
                    _ => FindPresetById(scheme)?.Kind ?? ThemePresetKind.ClaudeTerracotta
                };
            }
            else if (line.StartsWith("style/font_point:", StringComparison.OrdinalIgnoreCase) &&
                     int.TryParse(line["style/font_point:".Length..].Trim(), out var fp))
            {
                settings.FontPoint = Math.Clamp(fp, 10, 18);
            }
            else if (line.StartsWith("style/layout/corner_radius:", StringComparison.OrdinalIgnoreCase) &&
                     int.TryParse(line["style/layout/corner_radius:".Length..].Trim(), out var cr))
            {
                settings.CornerRadius = Math.Clamp(cr, 0, 14);
            }
            else if (line.StartsWith("style/layout/margin_y:", StringComparison.OrdinalIgnoreCase) &&
                     int.TryParse(line["style/layout/margin_y:".Length..].Trim(), out var my))
            {
                settings.Density = my <= 5 ? LayoutDensity.Compact : LayoutDensity.Standard;
            }
            else if (line.StartsWith("show_notifications:", StringComparison.OrdinalIgnoreCase))
            {
                var val = line["show_notifications:".Length..].Trim();
                settings.ShowAsciiSwitchTip = string.Equals(val, "true", StringComparison.OrdinalIgnoreCase);
            }
        }
    }

    public static void WriteWeaselCustomYaml(AppSettings settings)
    {
        Directory.CreateDirectory(Paths.RimeUserDir);
        File.WriteAllText(Paths.WeaselCustomYaml, BuildCustomYaml(settings), new UTF8Encoding(false));
    }

    /// <summary>整份重新生成；导入的皮肤存在设置里，每次都合进来，所以改别的选项不会把它冲掉</summary>
    internal static string BuildCustomYaml(AppSettings settings)
    {
        var terracotta = GetTerracottaSchemes();
        var sysAccent = SystemThemeService.BuildSystemAccentSchemes();
        var amber = GetWarmAmberSchemes();
        var skin = SkinStyle.Active(settings);

        var (activeLight, activeDark) = skin != null ? (SkinStyle.LightId, SkinStyle.DarkId) : settings.WeaselTheme switch
        {
            ThemePresetKind.SystemAccent => (sysAccent.Light.Id, sysAccent.Dark.Id),
            ThemePresetKind.WarmAmber => (amber.Light.Id, amber.Dark.Id),
            ThemePresetKind.ClaudeTerracotta => (terracotta.Light.Id, terracotta.Dark.Id),
            _ => FindPreset(settings.WeaselTheme) is { } preset
                ? (preset.LightId, preset.DarkId)
                : (terracotta.Light.Id, terracotta.Dark.Id)
        };

        var sb = new StringBuilder();
        sb.AppendLine("# Generated by Ifboard Desktop");
        sb.AppendLine("patch:");
        var inlinePreedit = SkinStyle.ResolveInlinePreedit(settings, skin);
        var inlineValue = inlinePreedit ? "true" : "false";
        if (settings.DisableAppForcedAscii)
        {
            sb.AppendLine("  # 清空默认在终端/编辑器强制英文规则，切换窗口始终维持当前输入状态");
            sb.AppendLine("  app_options:");
            sb.AppendLine("    firefox.exe:");
            sb.AppendLine($"      inline_preedit: {inlineValue}");
            sb.AppendLine();
        }
        else
        {
            sb.AppendLine("  # 覆盖默认配置中 firefox.exe 的行内拼音设置，与当前拼音位置保持一致");
            sb.AppendLine($"  app_options/firefox.exe/inline_preedit: {inlineValue}");
            sb.AppendLine();
        }
        sb.AppendLine($"  style/color_scheme: {activeLight}");
        sb.AppendLine($"  style/color_scheme_dark: {activeDark}");
        sb.AppendLine($"  show_notifications: {(settings.ShowAsciiSwitchTip ? "true" : "false")}");
        // 任务栏「中 / 英」由系统输入指示器显示（见 RimeProcessService.ApplyTaskbarImeIconState），
        // 引擎自带的托盘图标始终关闭，避免开启时出现两个重复的「中 / 英」图标
        sb.AppendLine("  style/display_tray_icon: false");
        var resolved = SkinStyle.Resolve(settings, skin);
        foreach (var (key, value) in resolved)
            sb.AppendLine($"  style/{key}: {SkinStyle.YamlValue(value)}");
        sb.AppendLine();

        if (skin != null)
        {
            var borderless = resolved.Any(p => p.Key == "layout/border_width" && p.Value == "0");
            SkinStyle.AppendScheme(sb, SkinStyle.LightId, skin, skin.Light, borderless);
            SkinStyle.AppendScheme(sb, SkinStyle.DarkId, skin, skin.Dark, borderless);
        }
        AppendScheme(sb, terracotta.Light, "羊皮暖白底色 + 陶土橙高亮");
        AppendScheme(sb, terracotta.Dark, "暖炭黑底色 + 陶土橙高亮");
        AppendScheme(sb, sysAccent.Light, "自动采集 Windows 系统主体色（浅色自动配色）");
        AppendScheme(sb, sysAccent.Dark, "自动采集 Windows 系统主体色（深色自动配色）");
        AppendScheme(sb, amber.Light, "暖纸琥珀浅色方案");
        AppendScheme(sb, amber.Dark, "暖纸琥珀深色方案");
        foreach (var preset in ExtraPresets)
        {
            var (light, dark) = BuildPresetSchemes(preset);
            AppendScheme(sb, light, $"{preset.DisplayName}浅色方案");
            AppendScheme(sb, dark, $"{preset.DisplayName}深色方案");
        }
        return sb.ToString();
    }

    private static void AppendScheme(StringBuilder sb, WeaselColorSchemeSpec s, string comment)
    {
        sb.AppendLine($"  preset_color_schemes/{s.Id}:");
        sb.AppendLine($"    name: \"{s.Name}\"");
        sb.AppendLine("    author: \"Ifboard\"");
        sb.AppendLine("    color_format: rgba");
        sb.AppendLine($"    # {comment}");
        sb.AppendLine($"    back_color: {ToRgbaHex(s.BackColor, 0xFF)}");
        sb.AppendLine($"    border_color: {ToRgbaHex(s.BorderColor, 0xFF)}");
        sb.AppendLine($"    text_color: {ToRgbaHex(s.TextColor, 0xFF)}");
        sb.AppendLine($"    label_color: {ToRgbaHex(s.LabelColor, 0xFF)}");
        sb.AppendLine($"    comment_text_color: {ToRgbaHex(s.CommentColor, 0xFF)}");
        sb.AppendLine($"    candidate_text_color: {ToRgbaHex(s.TextColor, 0xFF)}");
        sb.AppendLine($"    hilited_text_color: {ToRgbaHex(s.HilitedBackColor, 0xFF)}");
        sb.AppendLine($"    hilited_back_color: {ToRgbaHex(s.BackColor, 0x00)}");
        sb.AppendLine("    hilited_mark_color: 0x00000000");
        sb.AppendLine($"    hilited_candidate_back_color: {ToRgbaHex(s.HilitedBackColor, 0xFF)}");
        sb.AppendLine($"    hilited_candidate_border_color: {ToRgbaHex(s.HilitedBackColor, 0xFF)}");
        sb.AppendLine($"    hilited_candidate_text_color: {ToRgbaHex(s.HilitedTextColor, 0xFF)}");
        sb.AppendLine($"    hilited_label_color: {ToRgbaHex(s.HilitedLabelColor, 0xFF)}");
        sb.AppendLine($"    hilited_comment_text_color: {ToRgbaHex(s.HilitedCommentColor, 0xFF)}");
        sb.AppendLine();
    }

    private static string ToRgbaHex(Color c, byte alpha) =>
        $"0x{c.R:X2}{c.G:X2}{c.B:X2}{alpha:X2}";
}
