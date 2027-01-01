using System.Windows;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

/// <summary>macOS 皮肤导入后的配置转换与预览一致性回归测试：无边框白线、首选胶囊圆角、字体回退与码点范围。</summary>
public class MacOsSkinParityTests
{
    private const string MacOsSkinYaml = """
        patch:
          preset_color_schemes:
            macos_light:
              name: "macOS Light"
              color_format: rgba
              back_color: 0xFFFFFF
              text_color: 0x1D1D1F
              hilited_candidate_back_color: 0x007AFF
              hilited_candidate_text_color: 0xFFFFFF
              hilited_candidate_label_color: 0xFFFFFF
            macos_dark:
              name: "macOS Dark"
              color_format: rgba
              back_color: 0x202020
              text_color: 0xF5F5F7
              hilited_candidate_back_color: 0x0A84FF
              hilited_candidate_text_color: 0xFFFFFF
              hilited_candidate_label_color: 0xFFFFFF
          style:
            color_scheme: macos_light
            color_scheme_dark: macos_dark
            horizontal: true
            inline_preedit: true
            font_face: "PingFang SC, SimSun:20000:2ffff, Microsoft YaHei"
            label_font_face: "SF Pro, PingFang SC"
            font_point: 14
            label_font_point: 11
            layout:
              border: 0
              margin_x: 8
              margin_y: 5
              hilite_padding: 3
              corner_radius: 20
              round_corner: 20
        """;

    private static AppSettings With(ImportedSkin skin) => new() { Skins = [skin], SkinId = skin.Id };

    private static Dictionary<string, string> TopPatchLines(string yaml) => yaml.Split('\n').Select(l => l.TrimEnd())
        .Where(l => l.StartsWith("  ") && !l.StartsWith("   ") && l.Contains(": "))
        .Select(l => l.Trim().Split(": ", 2))
        .ToDictionary(a => a[0], a => a[1]);

    private static Dictionary<string, string> SchemeLines(string yaml, string schemeId)
    {
        var map = new Dictionary<string, string>();
        var inBlock = false;
        var header = $"  preset_color_schemes/{schemeId}:";
        foreach (var raw in yaml.Split('\n'))
        {
            var line = raw.TrimEnd('\r');
            if (line == header) { inBlock = true; continue; }
            if (!inBlock) continue;
            if (!line.StartsWith("    ")) break;
            var kv = line.Trim().Split(": ", 2);
            if (kv.Length == 2) map[kv[0]] = kv[1];
        }
        return map;
    }

    [Fact]
    public void BorderlessMacOsSkin_WritesCanonicalKeysAndTransparentBorderColor()
    {
        var skin = SkinImport.Parse(MacOsSkinYaml, "macos");
        var yaml = WeaselSkinService.BuildCustomYaml(With(skin));
        var lines = TopPatchLines(yaml);

        // 同时覆写 border 与 border_width，防止默认 weasel.yaml 的 style/layout/border 残留绘出白线
        Assert.Equal("0", lines["style/layout/border_width"]);
        Assert.Equal("0", lines["style/layout/border"]);

        // 显式展开 hilite_padding 为 x/y，并同步写出 hilited_corner_radius / round_corner_ex / layout/type
        Assert.Equal("3", lines["style/layout/hilite_padding"]);
        Assert.Equal("3", lines["style/layout/hilite_padding_x"]);
        Assert.Equal("3", lines["style/layout/hilite_padding_y"]);
        Assert.Equal("20", lines["style/layout/corner_radius"]);
        Assert.Equal("20", lines["style/layout/round_corner_ex"]);
        Assert.Equal("20", lines["style/layout/round_corner"]);
        Assert.Equal("20", lines["style/layout/hilited_corner_radius"]);
        Assert.Equal("\"horizontal\"", lines["style/layout/type"]);

        // 无边框皮肤在生成的配色中写入全透明 border_color 作双保险，且不污染 ImportedSkin 原始数据
        Assert.Equal("0x00000000", SchemeLines(yaml, SkinStyle.LightId)["border_color"]);
        Assert.Equal("0x00000000", SchemeLines(yaml, SkinStyle.DarkId)["border_color"]);
        Assert.False(skin.Dark.ContainsKey("border_color"));
    }

    [Fact]
    public void FontFace_HasNoSpaceAfterComma_ForDirectWriteFallback()
    {
        var skin = SkinImport.Parse(MacOsSkinYaml, "macos");
        // 模拟老用户 settings.json 中残留的带空格写法，重新生成配置时也应自动清洗
        skin.Style["label_font_face"] = "SF Pro, PingFang SC";
        var yaml = WeaselSkinService.BuildCustomYaml(With(skin));
        var lines = TopPatchLines(yaml);

        Assert.Equal("\"PingFang SC,SimSun:20000:2ffff,Microsoft YaHei\"", lines["style/font_face"]);
        Assert.Equal("\"SF Pro,PingFang SC,Microsoft YaHei\"", lines["style/label_font_face"]);
        Assert.DoesNotContain(", ", lines["style/font_face"]);
        Assert.DoesNotContain(", ", lines["style/label_font_face"]);
    }

    [Fact]
    public void RoundCornerExAlias_AndPartialHilitePadding_ArePreserved()
    {
        const string yaml = """
            patch:
              preset_color_schemes/m:
                back_color: 0x202020
                text_color: 0xFFFFFF
              style:
                color_scheme: m
                layout:
                  border_width: 0
                  round_corner_ex: 16
                  hilited_corner_radius: 14
                  margin_x: 8
                  margin_y: 6
                  hilite_padding: 4
                  hilite_padding_x: 6
            """;
        var skin = SkinImport.Parse(yaml, "m");
        Assert.Equal("16", skin.Style["layout/corner_radius"]);
        Assert.Equal("14", skin.Style["layout/round_corner"]);

        var outYaml = WeaselSkinService.BuildCustomYaml(With(skin));
        var lines = TopPatchLines(outYaml);
        Assert.Equal("16", lines["style/layout/corner_radius"]);
        Assert.Equal("16", lines["style/layout/round_corner_ex"]);
        Assert.Equal("14", lines["style/layout/round_corner"]);
        Assert.Equal("14", lines["style/layout/hilited_corner_radius"]);
        // 已单独写的 hilite_padding_x 保持 6，未写的 hilite_padding_y 由 hilite_padding 补为 4
        Assert.Equal("6", lines["style/layout/hilite_padding_x"]);
        Assert.Equal("4", lines["style/layout/hilite_padding_y"]);
    }

    [Fact]
    public void PreviewFont_HonorsUnicodeRanges_AndDoesNotLeakSerifFallback()
    {
        const string faces = "PingFang SC, SimSun:20000:2ffff, Times New Roman:30:39, Microsoft YaHei";
        var specs = FontFiles.ParseFaceSpecs(faces).ToList();
        Assert.Equal(4, specs.Count);
        Assert.Equal((0x20000u, 0x2FFFFu), (specs[1].First, specs[1].Last));
        Assert.Equal((0x30u, 0x39u), (specs[2].First, specs[2].Last));

        // 普通中文候选不应命中 SimSun:20000:2ffff 或 Times New Roman:30:39
        Assert.Equal("PingFang SC, Microsoft YaHei", SkinPreview.ResolvePreviewFontFamilies(faces, "你好"));
        // 数字序号应命中 Times New Roman:30:39，且仍排除 SimSun:20000:2ffff
        Assert.Equal("PingFang SC, Times New Roman, Microsoft YaHei", SkinPreview.ResolvePreviewFontFamilies(faces, "1."));
        // 含 # 或全部范围都不覆盖时安全回退到微软雅黑
        Assert.Equal("Microsoft YaHei", SkinPreview.ResolvePreviewFontFamilies("SimSun:20000:2ffff", "你好"));
        Assert.Equal("FooBar, Microsoft YaHei", SkinPreview.ResolvePreviewFontFamilies("Foo#Bar, Microsoft YaHei", "你好"));
        // 粗细解析匹配引擎整串解析语义
        Assert.Equal(500, SkinPreview.ResolvePreviewFontWeight("D-DIN,PingFang SC:medium,Microsoft YaHei"));
    }

    [Fact]
    public void RangeRestrictedMicrosoftYaHei_StillGetsFullFallback()
    {
        var skin = new ImportedSkin
        {
            Id = "r1",
            Name = "Range",
            Light = new() { ["back_color"] = "0xFFFFFFFF" },
            Dark = new() { ["back_color"] = "0x000000FF" },
            Style = new() { ["font_face"] = "PingFang SC,Microsoft YaHei:20:7f" }
        };
        var lines = TopPatchLines(WeaselSkinService.BuildCustomYaml(With(skin)));
        Assert.Equal("\"PingFang SC,Microsoft YaHei:20:7f,Microsoft YaHei\"", lines["style/font_face"]);
    }

    [Fact]
    public void PreviewCandidateCorners_MatchCapsuleAndFlushEngineRules()
    {
        // 悬浮胶囊：margin > padding，四角圆角一致
        Assert.Equal(new CornerRadius(20), SkinPreview.ResolveCandidateCornerRadius(0, 5, horizontal: true, inlinePreedit: true, outerCorner: 20, highlightCorner: 20, flush: false));
        Assert.Equal(new CornerRadius(10), SkinPreview.ResolveCandidateCornerRadius(2, 5, horizontal: true, inlinePreedit: true, outerCorner: 12, highlightCorner: 10, flush: false));

        // 真正贴边（flush）：水平 inline_preedit 下首选左圆右直、末项左直右圆、中间四角直角
        Assert.Equal(new CornerRadius(12, 0, 0, 12), SkinPreview.ResolveCandidateCornerRadius(0, 5, horizontal: true, inlinePreedit: true, outerCorner: 12, highlightCorner: 8, flush: true));
        Assert.Equal(new CornerRadius(0), SkinPreview.ResolveCandidateCornerRadius(2, 5, horizontal: true, inlinePreedit: true, outerCorner: 12, highlightCorner: 8, flush: true));
        Assert.Equal(new CornerRadius(0, 12, 12, 0), SkinPreview.ResolveCandidateCornerRadius(4, 5, horizontal: true, inlinePreedit: true, outerCorner: 12, highlightCorner: 8, flush: true));
        Assert.Equal(new CornerRadius(12), SkinPreview.ResolveCandidateCornerRadius(0, 1, horizontal: true, inlinePreedit: true, outerCorner: 12, highlightCorner: 8, flush: true));
    }

    [Fact]
    public void StartupRepair_DetectsLegacyImportedCustomYamlOnly()
    {
        var skin = SkinImport.Parse(MacOsSkinYaml, "macos");
        var settings = With(skin);
        var freshYaml = WeaselSkinService.BuildCustomYaml(settings);

        Assert.False(SkinStyle.NeedsImportedCustomRepair(settings, freshYaml));
        Assert.False(SkinStyle.NeedsImportedCustomRepair(new AppSettings(), freshYaml));

        // 旧版缺少 style/layout/border 或字体带逗号空格时触发一次自愈重部署
        var legacyNoBorder = freshYaml.Replace("  style/layout/border: 0\r\n", "").Replace("  style/layout/border: 0\n", "");
        Assert.True(SkinStyle.NeedsImportedCustomRepair(settings, legacyNoBorder));

        var legacySpacedFont = freshYaml.Replace("PingFang SC,SimSun", "PingFang SC, SimSun");
        Assert.True(SkinStyle.NeedsImportedCustomRepair(settings, legacySpacedFont));
    }
}
