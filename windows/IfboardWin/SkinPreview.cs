using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Effects;
using IfboardWin.Models;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>导入皮肤的预览：按引擎的排版规则画一个候选窗（字号、间距、圆角、阴影都是真实大小）</summary>
internal static class SkinPreview
{
    /// <summary>卡片缩略图用的几种主要颜色</summary>
    public static WeaselColorSchemeSpec Spec(ImportedSkin skin, bool dark)
    {
        var c = SkinStyle.ResolveColors(dark ? skin.Dark : skin.Light);
        // 皮肤不要边框或边框全透明时，缩略图也别画出一圈
        var border = SkinStyle.OwnInt(skin, "layout/border_width") == 0 || c["border_color"].A == 0 ? c["back_color"] : c["border_color"];
        return new WeaselColorSchemeSpec("", skin.Name, c["back_color"], border, c["candidate_text_color"], c["label_color"],
            c["comment_text_color"], c["hilited_candidate_back_color"], c["hilited_candidate_text_color"], c["hilited_label_color"], c["hilited_comment_text_color"]);
    }

    public static FrameworkElement Build(AppSettings settings, ImportedSkin skin, bool dark, IReadOnlyList<string> candidates)
    {
        var c = SkinStyle.ResolveColors(dark ? skin.Dark : skin.Light);
        var style = SkinStyle.Resolve(settings, skin).ToDictionary(p => p.Key, p => p.Value);
        int Int(string key, int fallback) => style.TryGetValue(key, out var v) && int.TryParse(v, out var n) ? n : fallback;
        string Text(string key, string fallback) => style.GetValueOrDefault(key, fallback);

        // 没写的用引擎自己的默认值；下面几行 Math.Max 和引擎的修正一致
        int pad = Int("layout/hilite_padding", 2), padX = Int("layout/hilite_padding_x", pad), padY = Int("layout/hilite_padding_y", pad);
        int marginX = Math.Max(padX, Int("layout/margin_x", 12)), marginY = Math.Max(padY, Int("layout/margin_y", 12));
        var type = Text("layout/type", Text("horizontal", "false") == "true" ? "horizontal" : "vertical");
        if (type == "vertical_text" || Text("vertical_text", "false") == "true" || Text("text_orientation", "") == "vertical") type = "vertical";
        var horizontal = type == "horizontal";
        var gap = Math.Max(Int("layout/candidate_spacing", 5), (horizontal ? padX : padY) * 2);
        var inline = Text("inline_preedit", "true") == "true";
        var hiliteGap = Int("layout/hilite_spacing", 4);
        if (!inline) hiliteGap = Math.Max(hiliteGap, padX);
        double Px(string key, int pt) => Math.Max(1, Int(key, pt)) * 96.0 / 72;

        var face = Text("font_face", SkinStyle.FallbackFont);
        TextBlock Block(string text, Color color, string size, string font, bool show = true)
        {
            var rawFace = Text(font, face);
            return new()
            {
                Text = text,
                FontFamily = Family(rawFace, text),
                FontWeight = Weight(rawFace),
                FontSize = Px(size, 14),
                Foreground = new SolidColorBrush(color),
                VerticalAlignment = VerticalAlignment.Center,
                Visibility = show ? Visibility.Visible : Visibility.Collapsed
            };
        }

        var corner = Int("layout/corner_radius", 4);
        var round = Int("layout/round_corner", 4);
        var flush = marginX <= padX || marginY <= padY;

        var list = new StackPanel { Orientation = horizontal ? Orientation.Horizontal : Orientation.Vertical };
        var format = Text("label_format", "%s.");
        for (var i = 0; i < candidates.Count; i++)
        {
            var on = i == 0;
            var label = Block(format.Replace("%s", (i + 1).ToString()), c[on ? "hilited_label_color" : "label_color"], "label_font_point", "label_font_face", Int("label_font_point", 14) > 0);
            label.Margin = new Thickness(0, 0, hiliteGap, 0);
            var row = new StackPanel { Orientation = Orientation.Horizontal };
            row.Children.Add(label);
            row.Children.Add(Block(candidates[i], c[on ? "hilited_candidate_text_color" : "candidate_text_color"], "font_point", "font_face"));
            var block = new Border
            {
                Background = new SolidColorBrush(c[on ? "hilited_candidate_back_color" : "candidate_back_color"]),
                Padding = new Thickness(padX, padY, padX, padY),
                Child = row,
                Margin = horizontal ? new Thickness(i == 0 ? 0 : gap - padX * 2, 0, 0, 0) : new Thickness(0, i == 0 ? 0 : gap - padY * 2, 0, 0)
            };
            Round(block, ResolveCandidateCornerRadius(i, candidates.Count, horizontal, inline, corner, round, flush));
            list.Children.Add(block);
        }

        var body = new StackPanel();
        if (!inline)
        {
            var preedit = Block("shu'ru'fa", c["hilited_text_color"], "font_point", "font_face");
            preedit.HorizontalAlignment = HorizontalAlignment.Left;
            preedit.Margin = new Thickness(padX, padY, padX, Math.Max(0, Int("layout/spacing", 10) - padY));
            body.Children.Add(preedit);
        }
        body.Children.Add(list);

        var border = Int("layout/border_width", 3);
        var window = new Border
        {
            Background = new SolidColorBrush(c["back_color"]),
            BorderBrush = border > 0 ? new SolidColorBrush(c["border_color"]) : Brushes.Transparent,
            BorderThickness = new Thickness(border),
            Padding = new Thickness(marginX - padX, marginY - padY, marginX - padX, marginY - padY),
            Child = body
        };
        Round(window, new CornerRadius(corner));

        var host = new Grid { HorizontalAlignment = HorizontalAlignment.Left, VerticalAlignment = VerticalAlignment.Top, Margin = new Thickness(0, 0, 22, 14) };
        var shadow = c["shadow_color"];
        var blur = Int("layout/shadow_radius", 0);
        if (blur > 0 && shadow.A > 0)
        {
            double dx = Int("layout/shadow_offset_x", 4), dy = Int("layout/shadow_offset_y", 4);
            var under = new Border
            {
                Background = new SolidColorBrush(Color.FromRgb(c["back_color"].R, c["back_color"].G, c["back_color"].B)),
                Effect = new DropShadowEffect
                {
                    Color = Color.FromRgb(shadow.R, shadow.G, shadow.B), Opacity = shadow.A / 255.0, BlurRadius = blur * 2,
                    ShadowDepth = Math.Sqrt(dx * dx + dy * dy), Direction = Math.Atan2(-dy, dx) * 180 / Math.PI
                }
            };
            Round(under, new CornerRadius(corner));
            if (c["back_color"].A == 255) host.Children.Add(under);
        }
        host.Children.Add(window);
        return host;
    }

    /// <summary>计算候选块四角圆角：非贴边时四角均匀使用高亮圆角（胶囊），真正贴边时与引擎 Hemispherical 规则一致</summary>
    internal static CornerRadius ResolveCandidateCornerRadius(int index, int count, bool horizontal, bool inlinePreedit, int outerCorner, int highlightCorner, bool flush)
    {
        if (!flush) return new CornerRadius(highlightCorner);
        double r = Math.Max(0, outerCorner);
        if (count <= 1)
        {
            return inlinePreedit ? new CornerRadius(r) : new CornerRadius(0, 0, r, r);
        }
        if (horizontal)
        {
            if (index == 0) return inlinePreedit ? new CornerRadius(r, 0, 0, r) : new CornerRadius(0, 0, 0, r);
            if (index == count - 1) return inlinePreedit ? new CornerRadius(0, r, r, 0) : new CornerRadius(0, 0, r, 0);
            return new CornerRadius(0);
        }
        if (index == 0) return inlinePreedit ? new CornerRadius(r, r, 0, 0) : new CornerRadius(0);
        if (index == count - 1) return new CornerRadius(0, 0, r, r);
        return new CornerRadius(0);
    }

    /// <summary>圆角最多到半高/半宽，和引擎一样；同时保留贴边直角的 0 值角</summary>
    private static void Round(Border b, CornerRadius radius)
    {
        b.CornerRadius = radius;
        b.SizeChanged += (_, e) =>
        {
            var max = Math.Min(e.NewSize.Width, e.NewSize.Height) / 2;
            b.CornerRadius = new CornerRadius(
                Math.Min(radius.TopLeft, max),
                Math.Min(radius.TopRight, max),
                Math.Min(radius.BottomRight, max),
                Math.Min(radius.BottomLeft, max));
        };
    }

    /// <summary>按引擎码点范围规则筛选出真正作用于这段预览文本的字体链（避免 SimSun:20000:2ffff 等生僻字回退污染中文预览）</summary>
    internal static string ResolvePreviewFontFamilies(string faces, string sampleText)
    {
        var list = new List<string>();
        foreach (var spec in FontFiles.ParseFaceSpecs(faces))
        {
            if (!string.IsNullOrEmpty(sampleText) && !spec.CoversAny(sampleText)) continue;
            // WPF FontFamily 中 # 是 URI 分隔符，去掉避免误解析
            var family = spec.Family.Replace("#", "").Trim();
            if (family.Length > 0 && !list.Contains(family, StringComparer.OrdinalIgnoreCase)) list.Add(family);
        }
        if (list.Count == 0) list.Add(SkinStyle.FallbackFont);
        return string.Join(", ", list);
    }

    /// <summary>与引擎 d2d.cpp ParseFontFace 一致：从整条字体串取有效粗细</summary>
    internal static int ResolvePreviewFontWeight(string faces) =>
        FontFiles.ParseFaceSpecs(faces).LastOrDefault(f => f.Weight != null)?.Weight ?? 400;

    private static FontFamily Family(string faces, string sampleText) => new(ResolvePreviewFontFamilies(faces, sampleText));

    private static FontWeight Weight(string faces) => FontWeight.FromOpenTypeWeight(ResolvePreviewFontWeight(faces));
}
