using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Text;
using IfboardWin.Models;

namespace IfboardWin.Services;

/// <summary>
/// 导入小狼毫皮肤（.zip / .yaml）：只取配色、字体和排版，其余（通知、托盘图标、app_options 等）一律不要。
/// 包里的东西只在内存里读，不解压、不运行；写进配置前每个值都要过一遍白名单。
/// </summary>
public static class SkinImport
{
    public const int MaxSkins = 30;
    private const int MaxYamlBytes = 512 * 1024;
    private const int MaxEntries = 500;
    private const long MaxZipBytes = 300L * 1024 * 1024;
    private const int MaxFontBytes = 48 * 1024 * 1024;
    private const long MaxTotalBytes = 400L * 1024 * 1024;

    /// <summary>Fonts：包里带的字体（在压缩包里的位置和名字），要装的时候再读</summary>
    public sealed record Result(ImportedSkin Skin, IReadOnlyList<PackedFont> Fonts);
    public sealed record PackedFont(string Entry, FontFiles.FontInfo Info, long Size);

    // ---------------------------------------------------------------- 白名单

    public static readonly string[] ColorKeys =
    [
        "back_color", "shadow_color", "prevpage_color", "nextpage_color", "text_color", "candidate_text_color",
        "candidate_back_color", "border_color", "hilited_text_color", "hilited_back_color",
        "hilited_candidate_text_color", "hilited_candidate_back_color", "hilited_candidate_shadow_color",
        "hilited_shadow_color", "candidate_shadow_color", "candidate_border_color", "hilited_candidate_border_color",
        "label_color", "hilited_label_color", "comment_text_color", "hilited_comment_text_color", "hilited_mark_color"
    ];

    /// <summary>「间距」选紧凑 / 舒适时要一起换掉的键</summary>
    public static readonly string[] SpacingKeys =
    [
        "layout/margin_x", "layout/margin_y", "layout/spacing", "layout/candidate_spacing",
        "layout/hilite_spacing", "layout/hilite_padding", "layout/hilite_padding_x", "layout/hilite_padding_y"
    ];

    private static readonly Dictionary<string, (int Min, int Max)> IntKeys = new()
    {
        ["font_point"] = (6, 48), ["label_font_point"] = (0, 48), ["comment_font_point"] = (0, 48),
        ["candidate_abbreviate_length"] = (0, 200),
        ["layout/min_width"] = (0, 2000), ["layout/max_width"] = (0, 5000),
        ["layout/min_height"] = (0, 2000), ["layout/max_height"] = (0, 5000),
        ["layout/border_width"] = (0, 20), ["layout/margin_x"] = (0, 100), ["layout/margin_y"] = (0, 100),
        ["layout/spacing"] = (0, 100), ["layout/candidate_spacing"] = (0, 200),
        ["layout/hilite_spacing"] = (0, 100), ["layout/hilite_padding"] = (0, 100),
        ["layout/hilite_padding_x"] = (0, 100), ["layout/hilite_padding_y"] = (0, 100),
        ["layout/round_corner"] = (0, 60), ["layout/corner_radius"] = (0, 60),
        ["layout/shadow_radius"] = (0, 60), ["layout/shadow_offset_x"] = (-60, 60), ["layout/shadow_offset_y"] = (-60, 60),
        ["layout/linespacing"] = (0, 400), ["layout/baseline"] = (0, 400)
    };

    private static readonly HashSet<string> BoolKeys =
    [
        "horizontal", "inline_preedit", "vertical_text", "vertical_text_left_to_right",
        "vertical_text_with_wrap", "vertical_auto_reverse", "vertical_right_to_left"
    ];

    // 全屏排版和会让引擎出错的 force_dword 不收
    private static readonly Dictionary<string, string[]> EnumKeys = new()
    {
        ["preedit_type"] = ["composition", "preview", "preview_all"],
        ["antialias_mode"] = ["default", "cleartype", "grayscale", "aliased"],
        ["hover_type"] = ["none", "semi_hilite", "hilite"],
        ["text_orientation"] = ["horizontal", "vertical"],
        ["layout/align_type"] = ["top", "center", "bottom"],
        ["layout/type"] = ["vertical", "horizontal", "vertical_text"]
    };

    public static readonly string[] FontKeys = ["font_face", "label_font_face", "comment_font_face"];

    private static readonly Dictionary<string, string> Aliases = new()
    {
        ["layout/border"] = "layout/border_width",
        ["layout/hilited_corner_radius"] = "layout/round_corner",
        ["layout/round_corner_ex"] = "layout/corner_radius"
    };

    /// <summary>检查一个排版项；不认识或值不合适返回 null。写配置时也走这里，坏掉的设置文件不会带进引擎</summary>
    public static string? CleanStyle(string key, string? value)
    {
        value = value?.Trim();
        if (value == null) return null;
        if (IntKeys.TryGetValue(key, out var range))
        {
            if (!double.TryParse(value, NumberStyles.Float, CultureInfo.InvariantCulture, out var d) || !double.IsFinite(d)) return null;
            // 边距写成负数在小狼毫里是「不显示候选窗」，当成正数
            if (range.Min >= 0) d = Math.Abs(d);
            var n = (int)Math.Clamp(Math.Round(d), range.Min, range.Max);
            // 最大宽高小到放不下字，就当没有限制
            if (key is "layout/max_width" or "layout/max_height" && n is > 0 and < 60) return null;
            return n.ToString(CultureInfo.InvariantCulture);
        }
        if (BoolKeys.Contains(key))
            return value.ToLowerInvariant() switch { "true" or "yes" or "on" or "1" => "true", "false" or "no" or "off" or "0" => "false", _ => null };
        if (EnumKeys.TryGetValue(key, out var allowed)) return allowed.Contains(value) ? value : null;
        if (FontKeys.Contains(key))
        {
            // 小狼毫引擎 d2d.cpp 按逗号直接拆分且不裁剪前导空格，逗号后不能加空格，否则后续回退字体全部失效
            var fonts = value.Split(',').Select(f => CleanText(f, 80).Replace("\"", "").Replace("\\", "").Trim()).Where(f => f.Length > 0).Take(12);
            var joined = string.Join(",", fonts);
            return joined.Length > 0 ? joined : null;
        }
        // 引擎把它当格式串用：最多一个 %s，不能有别的 %
        if (key == "label_format")
            return value.Length <= 16 && value.Replace("%s", "").IndexOf('%') < 0 && value.Split("%s").Length <= 2 ? CleanText(value, 16) : null;
        return key == "mark_text" ? CleanText(value, 4) : null;
    }

    public static string CleanText(string? s, int max)
    {
        var t = new string((s ?? "").Where(c => !char.IsControl(c) && !char.IsSurrogate(c)).ToArray()).Trim();
        return t.Length > max ? t[..max].Trim() : t;
    }

    /// <summary>和引擎一样的颜色写法：# 或 0x 开头的 3/4/6/8 位，或十进制；不带透明度时不透明。返回 RRGGBBAA</summary>
    public static uint? ParseColor(string? text, string? format)
    {
        text = text?.Trim();
        if (string.IsNullOrEmpty(text)) return null;
        var hex = text[0] == '#' ? text[1..] : text.StartsWith("0x", StringComparison.OrdinalIgnoreCase) ? text[2..] : null;
        uint v;
        bool opaque;
        if (hex != null)
        {
            if (hex.Length is 3 or 4) hex = string.Concat(hex.Select(c => new string(c, 2)));
            if (hex.Length is not (6 or 8) || !uint.TryParse(hex, NumberStyles.AllowHexSpecifier, CultureInfo.InvariantCulture, out v)) return null;
            opaque = hex.Length == 6;
        }
        else
        {
            if (!uint.TryParse(text, NumberStyles.None, CultureInfo.InvariantCulture, out v)) return null;
            opaque = v <= 0xFFFFFF;
        }
        if (format == "rgba") return opaque ? v << 8 | 0xFF : v;
        var alpha = opaque ? 0xFF : v >> 24;
        uint a = v >> 16 & 0xFF, g = v >> 8 & 0xFF, b = v & 0xFF;
        return format == "argb" ? a << 24 | g << 16 | b << 8 | alpha : b << 24 | g << 16 | a << 8 | alpha;
    }

    // ---------------------------------------------------------------- 读文件

    /// <param name="baseYaml">引擎自带的 weasel.yaml；皮肤只写了配色名字、没带配色时从里面找</param>
    public static Result Load(string path, string? baseYaml = null)
    {
        var info = new FileInfo(path);
        if (!info.Exists) throw new SkinFormatException("找不到这个文件。");
        var ext = info.Extension.ToLowerInvariant();
        var name = Path.GetFileNameWithoutExtension(path);
        if (ext is ".yaml" or ".yml")
        {
            if (info.Length > MaxYamlBytes) throw new SkinFormatException("这个文件太大了，不像是皮肤配置。");
            return new Result(Parse(Decode(File.ReadAllBytes(path)), name, baseYaml), []);
        }
        if (ext != ".zip") throw new SkinFormatException("支持小狼毫 .zip 和 .yaml 格式。其他压缩包请先解压后选择 .yaml 文件。");
        if (info.Length > MaxZipBytes) throw new SkinFormatException("这个压缩包太大了，不像是皮肤包。");

        try
        {
            using var zip = ZipFile.OpenRead(path);
            if (zip.Entries.Count > MaxEntries) throw new SkinFormatException("这个压缩包里的文件太多了，不像是皮肤包。");
            long budget = MaxTotalBytes;
            var skin = LoadYaml(zip, name, baseYaml, ref budget);
            var fonts = new List<PackedFont>();
            foreach (var e in zip.Entries.Where(e => FontFiles.IsFontName(e.Name)))
            {
                var data = ReadEntry(e, MaxFontBytes, ref budget);
                if (data != null && FontFiles.ReadInfo(data) is { } fi) fonts.Add(new PackedFont(e.FullName, fi, data.Length));
            }
            return new Result(skin, fonts);
        }
        catch (Exception ex) when (ex is InvalidDataException or NotSupportedException)
        {
            throw new SkinFormatException("这个压缩包打不开，可能没有下载完整，或者设了密码。");
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            throw new SkinFormatException("文件读取失败，请检查文件占用情况。");
        }
    }

    private static ImportedSkin LoadYaml(ZipArchive zip, string name, string? baseYaml, ref long budget)
    {
        // 名字最像皮肤的排在前面；第一个能用的就是它
        var yamls = zip.Entries
            .Where(e => e.Name.EndsWith(".yaml", StringComparison.OrdinalIgnoreCase) || e.Name.EndsWith(".yml", StringComparison.OrdinalIgnoreCase))
            .OrderBy(e => e.Name.ToLowerInvariant() switch { "weasel.custom.yaml" => 0, "weasel.yaml" => 1, _ => 2 })
            .ThenBy(e => e.FullName.Length).Take(20).ToList();
        if (yamls.Count == 0) throw new SkinFormatException("这个压缩包里没有皮肤配置（.yaml 文件）。");
        SkinFormatException? first = null;
        foreach (var e in yamls)
        {
            var data = ReadEntry(e, MaxYamlBytes, ref budget);
            if (data == null) { first ??= new SkinFormatException("包里的配置文件太大了，不像是皮肤配置。"); continue; }
            try { return Parse(Decode(data), name, baseYaml); }
            catch (SkinFormatException ex) { first ??= ex; }
        }
        throw first!;
    }

    /// <summary>按实际解压出来的大小算，不信压缩包自己写的；超过限制返回 null</summary>
    internal static byte[]? ReadEntry(ZipArchiveEntry e, int max, ref long budget)
    {
        if (e.Length > max) return null;
        using var s = e.Open();
        using var ms = new MemoryStream();
        var buf = new byte[81920];
        int n;
        while ((n = s.Read(buf, 0, buf.Length)) > 0)
        {
            if ((budget -= n) < 0) throw new SkinFormatException("这个压缩包解开后太大了，没有导入。");
            if (ms.Length + n > max) return null;
            ms.Write(buf, 0, n);
        }
        return ms.ToArray();
    }

    public static byte[]? ReadPackedFont(string zipPath, PackedFont font)
    {
        using var zip = ZipFile.OpenRead(zipPath);
        long budget = MaxFontBytes;
        return zip.GetEntry(font.Entry) is { } e ? ReadEntry(e, MaxFontBytes, ref budget) : null;
    }

    private static string Decode(byte[] data)
    {
        if (data.Length >= 2 && (data[0], data[1]) is (0xFF, 0xFE)) return Encoding.Unicode.GetString(data, 2, data.Length - 2);
        if (data.Length >= 2 && (data[0], data[1]) is (0xFE, 0xFF)) return Encoding.BigEndianUnicode.GetString(data, 2, data.Length - 2);
        try { return new UTF8Encoding(false, true).GetString(data); }
        catch (DecoderFallbackException)
        {
            Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);
            return Encoding.GetEncoding("GB18030").GetString(data);
        }
    }

    // ---------------------------------------------------------------- 解析

    public static ImportedSkin Parse(string yaml, string fallbackName, string? baseYaml = null)
    {
        var root = Tree(yaml);
        var style = root.GetValueOrDefault("style") as Dictionary<string, object?>;
        var schemes = root.GetValueOrDefault("preset_color_schemes") as Dictionary<string, object?>;
        if (style == null && schemes == null) throw new SkinFormatException("这个文件里没有皮肤：既没有配色，也没有排版。");

        var lightName = style?.GetValueOrDefault("color_scheme") as string;
        var darkName = style?.GetValueOrDefault("color_scheme_dark") as string;
        lightName ??= darkName ?? schemes?.FirstOrDefault(p => p.Value is Dictionary<string, object?>).Key;
        if (lightName == null) throw new SkinFormatException("未找到有效的皮肤配色。");

        Dictionary<string, object?>? builtIn = null;
        Dictionary<string, object?> Scheme(string id)
        {
            if (schemes?.GetValueOrDefault(id) is Dictionary<string, object?> own) return own;
            if (baseYaml != null) builtIn ??= Tree(baseYaml).GetValueOrDefault("preset_color_schemes") as Dictionary<string, object?>;
            return builtIn?.GetValueOrDefault(id) as Dictionary<string, object?>
                   ?? throw new SkinFormatException($"皮肤要用的配色「{CleanText(id, 40)}」不在这个文件里。");
        }

        var light = Scheme(lightName);
        var skin = new ImportedSkin
        {
            Id = Guid.NewGuid().ToString("N")[..8],
            Light = Colors(light),
            Dark = Colors(darkName != null ? Scheme(darkName) : light),
            Author = CleanText(light.GetValueOrDefault("author") as string, 40) is { Length: > 0 } a ? a : null
        };
        if (!skin.Light.ContainsKey("back_color") && !skin.Light.ContainsKey("text_color") && !skin.Light.ContainsKey("hilited_candidate_back_color"))
            throw new SkinFormatException("这个文件里的配色读不出颜色，没有导入。");

        skin.Name = SkinName(light.GetValueOrDefault("name") as string ?? lightName, darkName != null && darkName != lightName);
        if (skin.Name.Length == 0) skin.Name = CleanText(fallbackName, 40) is { Length: > 0 } n ? n : "导入的皮肤";

        if (style != null) Collect(style, "", skin.Style);
        return skin;
    }

    /// <summary>浅深两套一起导入时，名字里的 Light / 浅色就不留了</summary>
    private static string SkinName(string raw, bool pair)
    {
        var name = CleanText(raw, 40);
        if (!pair) return name;
        var t = System.Text.RegularExpressions.Regex.Replace(name, @"[\s_\-·(（]*(light|浅色|亮色)[)）]?$", "", System.Text.RegularExpressions.RegexOptions.IgnoreCase).Trim();
        return t.Length > 0 ? t : name;
    }

    private static Dictionary<string, string> Colors(Dictionary<string, object?> scheme)
    {
        var format = (scheme.GetValueOrDefault("color_format") as string)?.Trim().ToLowerInvariant();
        var map = new Dictionary<string, string>();
        void Take(string from, string to)
        {
            if (!map.ContainsKey(to) && ParseColor(scheme.GetValueOrDefault(from) as string, format) is { } c) map[to] = $"0x{c:X8}";
        }
        foreach (var k in ColorKeys) Take(k, k);
        Take("hilited_candidate_label_color", "hilited_label_color"); // 有的皮肤这样写，引擎只认后一个
        return map;
    }

    private static void Collect(Dictionary<string, object?> node, string prefix, Dictionary<string, string> into)
    {
        foreach (var (k, v) in node)
        {
            var key = prefix + k;
            if (key == "layout" && v is Dictionary<string, object?> layout) { Collect(layout, "layout/", into); continue; }
            if (v is not string s && v is not null) continue;
            var target = Aliases.GetValueOrDefault(key, key);
            // 空着的 mark_text / label_format 也是一种设置
            if (CleanStyle(target, v as string ?? (target is "mark_text" or "label_format" ? "" : null)) is { } ok) into[target] = ok;
        }
    }

    /// <summary>把 patch 里的「a/b/c」写法和整份配置都还原成一棵树</summary>
    private static Dictionary<string, object?> Tree(string yaml)
    {
        if (MiniYaml.Parse(yaml) is not Dictionary<string, object?> doc)
            throw new SkinFormatException("这个文件不是小狼毫的皮肤配置。");
        var root = new Dictionary<string, object?>();
        switch (doc.GetValueOrDefault("patch"))
        {
            case Dictionary<string, object?> one:
                foreach (var p in one) Put(root, p.Key, p.Value);
                break;
            case List<object?> many:
                foreach (var p in many.OfType<Dictionary<string, object?>>().SelectMany(m => m)) Put(root, p.Key, p.Value);
                break;
            default:
                foreach (var p in doc) Put(root, p.Key, p.Value);
                break;
        }
        return root;
    }

    private static void Put(Dictionary<string, object?> root, string path, object? value)
    {
        var parts = path.Split('/', StringSplitOptions.RemoveEmptyEntries).Where(p => p is not ("+" or "=")).ToArray();
        if (parts.Length is 0 or > 8) return;
        var node = root;
        foreach (var p in parts[..^1])
        {
            if (node.GetValueOrDefault(p) is not Dictionary<string, object?> next) node[p] = next = new Dictionary<string, object?>();
            node = next;
        }
        Merge(node, parts[^1], value);
    }

    private static void Merge(Dictionary<string, object?> node, string key, object? value)
    {
        if (value is Dictionary<string, object?> add)
        {
            if (node.GetValueOrDefault(key) is not Dictionary<string, object?> old) node[key] = old = new Dictionary<string, object?>();
            foreach (var (k, v) in add) Put(old, k, v);
        }
        else node[key] = value;
    }
}
