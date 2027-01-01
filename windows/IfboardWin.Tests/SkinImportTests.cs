using System.IO;
using System.IO.Compression;
using System.Text;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class SkinImportTests
{
    // 和网上常见的皮肤包一个写法：引号键、行尾注释、重复键、嵌套和「/」路径混用
    private const string Sample = """
        # 示例皮肤
        customization:
          generator: "Weasel::UIStyleSettings"
        patch:
          show_notifications: true        # 不能带进来
          style/display_tray_icon: true
          global_ascii: true
          app_options:
            cmd.exe: { ascii_mode: true }
          "preset_color_schemes/+":
            demo_dark:
              name: "Demo Dark"
              color_format: rgba
              back_color: 0x202020FF
              text_color: 0xF5F5F7
              hilited_candidate_back_color: 0x0A84FF
              hilited_candidate_label_color: 0xFFFFFF
              shadow_color: 0x00000088
            demo_light:
              author: 某人
              name: "Demo Light"
              color_format: rgba
              back_color: 0xFFFFFF           # 白
              text_color: 0x000000
              hilited_candidate_back_color: 0x007AFF
              text_color: 0x1D1D1F
          style:
            color_scheme: demo_light
            color_scheme_dark: demo_dark
            font_face: "Foo Sans,Microsoft YaHei, Segoe UI"
            font_point: 11
            label_font_face: "Bar,Foo Sans"
            label_font_point: 8
            comment_font_point: 10
            label_format: "%s"
            antialias_mode: force_dword
            fullscreen: true
            mark_text: ""
            layout:
              border: 0
              max_width: 1200
              margin_x: 8
              margin_y: 5
              hilite_padding: 3
              corner_radius: 20
              round_corner: 20
              shadow_offset_y: 2
        """;

    private static AppSettings With(ImportedSkin skin) => new() { Skins = [skin], SkinId = skin.Id };

    private static Dictionary<string, string> Lines(string yaml) => yaml.Split('\n').Select(l => l.TrimEnd())
        .Where(l => l.StartsWith("  ") && !l.StartsWith("   ") && l.Contains(": ")).Select(l => l.Trim().Split(": ", 2)).ToDictionary(a => a[0], a => a[1]);

    [Fact]
    public void Parse_TakesOnlyColorsFontsAndLayout()
    {
        var s = SkinImport.Parse(Sample, "x");
        Assert.Equal("Demo", s.Name);
        Assert.Equal("某人", s.Author);
        Assert.Equal("0xFFFFFFFF", s.Light["back_color"]);
        Assert.Equal("0x1D1D1FFF", s.Light["text_color"]); // 重复的键以后写的为准
        Assert.Equal("0x00000088", s.Dark["shadow_color"]);
        Assert.Equal("0xFFFFFFFF", s.Dark["hilited_label_color"]);
        Assert.Equal("0", s.Style["layout/border_width"]);
        Assert.Equal("", s.Style["mark_text"]);
        Assert.False(s.Style.ContainsKey("antialias_mode"));
        Assert.DoesNotContain(s.Style.Keys, k => k.Contains("tray") || k.Contains("fullscreen") || k.Contains("scheme"));

        var yaml = WeaselSkinService.BuildCustomYaml(With(s));
        var l = Lines(yaml);
        Assert.Equal("false", l["show_notifications"]);
        Assert.Equal("false", l["style/display_tray_icon"]);
        Assert.DoesNotContain("global_ascii", yaml);
        Assert.DoesNotContain("cmd.exe", yaml);
        Assert.Equal("ifb_skin_light", l["style/color_scheme"]);
        Assert.Equal("ifb_skin_dark", l["style/color_scheme_dark"]);
        Assert.Equal("11", l["style/font_point"]);
        Assert.Equal("8", l["style/label_font_point"]);
        Assert.Equal("20", l["style/layout/corner_radius"]);
        Assert.Equal("\"%s\"", l["style/label_format"]);
        Assert.Equal("\"Bar,Foo Sans,Microsoft YaHei\"", l["style/label_font_face"]);
        Assert.Equal("true", l["style/horizontal"]);
        Assert.Equal("\"horizontal\"", l["style/layout/type"]);
        Assert.Equal("0", l["style/layout/border"]);
        Assert.Equal("0", l["style/layout/border_width"]);
        Assert.Equal("3", l["style/layout/hilite_padding_x"]);
        Assert.Equal("3", l["style/layout/hilite_padding_y"]);
        Assert.Equal("20", l["style/layout/round_corner_ex"]);
        Assert.Equal("20", l["style/layout/hilited_corner_radius"]);
        // 皮肤没写的间距不替它做主，留给引擎默认
        Assert.False(l.ContainsKey("style/layout/spacing"));
    }

    [Fact]
    public void BuiltInSkin_WritesTheSameValuesAsBefore()
    {
        var l = Lines(WeaselSkinService.BuildCustomYaml(new AppSettings()));
        var expect = new Dictionary<string, string>
        {
            ["style/color_scheme"] = "claude_terracotta", ["style/color_scheme_dark"] = "claude_terracotta_dark",
            ["style/horizontal"] = "true", ["style/inline_preedit"] = "true", ["show_notifications"] = "false",
            ["style/display_tray_icon"] = "false", ["style/font_point"] = "12", ["style/label_font_point"] = "11",
            ["style/comment_font_point"] = "11", ["style/layout/border_width"] = "1", ["style/layout/margin_x"] = "8",
            ["style/layout/margin_y"] = "4", ["style/layout/spacing"] = "8", ["style/layout/candidate_spacing"] = "14",
            ["style/layout/hilite_spacing"] = "4", ["style/layout/hilite_padding"] = "4", ["style/layout/hilite_padding_x"] = "7",
            ["style/layout/hilite_padding_y"] = "2", ["style/layout/corner_radius"] = "7", ["style/layout/round_corner"] = "5"
        };
        Assert.Equal(expect.OrderBy(p => p.Key), l.OrderBy(p => p.Key));
        l = Lines(WeaselSkinService.BuildCustomYaml(new AppSettings { Density = LayoutDensity.Standard, FontPoint = 18, CornerRadius = 0, WeaselTheme = ThemePresetKind.WarmAmber }));
        Assert.Equal(("10", "7", "11", "18", "6", "9", "4", "17", "2"), (l["style/layout/margin_x"], l["style/layout/margin_y"], l["style/layout/spacing"],
            l["style/layout/candidate_spacing"], l["style/layout/hilite_padding"], l["style/layout/hilite_padding_x"], l["style/layout/hilite_padding_y"],
            l["style/label_font_point"], l["style/layout/round_corner"]));
    }

    [Fact]
    public void Skin_SurvivesOtherChanges_AndKeepsBuiltInChoices()
    {
        var s = With(SkinImport.Parse(Sample, "x"));
        s.WeaselTheme = ThemePresetKind.WarmAmber;
        s.FontPoint = 15;
        s.Density = LayoutDensity.Standard;
        s.ShowAsciiSwitchTip = true;
        // 重启、升级、重新部署：设置存成 JSON 再读回来，并从实际生效的配置里核对一遍
        var yaml = WeaselSkinService.BuildCustomYaml(s);
        var again = System.Text.Json.JsonSerializer.Deserialize<AppSettings>(System.Text.Json.JsonSerializer.Serialize(s))!;
        WeaselSkinService.ReadIntoSettings(yaml, again);
        Assert.Equal(yaml, WeaselSkinService.BuildCustomYaml(again));
        Assert.Equal((ThemePresetKind.WarmAmber, 15, LayoutDensity.Standard, 7, true), (again.WeaselTheme, again.FontPoint, again.Density, again.CornerRadius, again.ShowAsciiSwitchTip));
        // 备份里也带着
        Assert.Equal(s.SkinId, SkinStyle.Active(BackupService.MergeRestoredSettings(new AppSettings(), BackupService.SanitizeSettingsForBackup(s)))!.Id);
        // 换回内置皮肤，原来的字号间距都在
        again.SkinId = null;
        var l = Lines(WeaselSkinService.BuildCustomYaml(again));
        Assert.Equal(("ifboard_warm_amber", "15", "10"), (l["style/color_scheme"], l["style/font_point"], l["style/layout/margin_x"]));
        // 皮肤没了（文件被改坏）也不会写出空配色
        again.SkinId = "gone";
        Assert.Equal("ifboard_warm_amber", Lines(WeaselSkinService.BuildCustomYaml(again))["style/color_scheme"]);
    }

    [Fact]
    public void UserChanges_WinOverSkin_AndCanGoBack()
    {
        var skin = SkinImport.Parse(Sample, "x");
        var s = With(skin);
        SkinStyle.Store(s, skin, 14, 10, LayoutDensity.Standard);
        var l = Lines(WeaselSkinService.BuildCustomYaml(s));
        Assert.Equal(("14", "11", "13", "10", "10", "10"), (l["style/font_point"], l["style/label_font_point"], l["style/comment_font_point"],
            l["style/layout/corner_radius"], l["style/layout/round_corner"], l["style/layout/margin_x"]));
        Assert.Equal(12, s.FontPoint); // 内置皮肤的不受影响
        SkinStyle.Store(s, skin, 11, 20, null);
        Assert.False(SkinStyle.Changed(skin));
        Assert.Equal("8", Lines(WeaselSkinService.BuildCustomYaml(s))["style/layout/margin_x"]);
    }

    [Fact]
    public void ColorOnlySkin_UsesControlCenterLayout()
    {
        var skin = SkinImport.Parse("patch:\n  preset_color_schemes/abc: {back_color: 0x112233, text_color: '#fff', name: ABC}\n  style/color_scheme: abc\n", "x");
        Assert.Equal("0x332211FF", skin.Light["back_color"]); // 没写格式时和引擎一样按 abgr
        Assert.Equal(skin.Light, skin.Dark);
        var s = With(skin);
        SkinStyle.Store(s, skin, 16, 3, LayoutDensity.Standard);
        Assert.Equal((16, 3, LayoutDensity.Standard), (s.FontPoint, s.CornerRadius, s.Density));
        var l = Lines(WeaselSkinService.BuildCustomYaml(s));
        Assert.Equal(("16", "3", "10", "1"), (l["style/font_point"], l["style/layout/corner_radius"], l["style/layout/margin_x"], l["style/layout/border_width"]));
    }

    [Theory]
    [InlineData("0x12345678", "rgba", 0x12345678u)]
    [InlineData("0x12345678", "argb", 0x34567812u)]
    [InlineData("0x12345678", null, 0x78563412u)]
    [InlineData("#123", "rgba", 0x112233FFu)]
    [InlineData("0x1234", "rgba", 0x11223344u)]
    [InlineData("255", "argb", 0x0000FFFFu)]
    public void ParseColor_MatchesEngine(string text, string? format, uint want) => Assert.Equal(want, SkinImport.ParseColor(text, format));

    [Theory]
    [InlineData("0x12345")]
    [InlineData("red")]
    [InlineData("0xGGGGGG")]
    [InlineData("-1")]
    [InlineData("")]
    public void ParseColor_RejectsBadValues(string text) => Assert.Null(SkinImport.ParseColor(text, "rgba"));

    [Theory]
    [InlineData("label_format", "%s%s", null)]
    [InlineData("label_format", "%n", null)]
    [InlineData("label_format", "%d.", null)]
    [InlineData("label_format", "%s.", "%s.")]
    [InlineData("layout/type", "vertical+fullscreen", null)]
    [InlineData("antialias_mode", "force_dword", null)]
    [InlineData("layout/margin_x", "-8", "8")]
    [InlineData("layout/margin_x", "99999999999", "100")]
    [InlineData("layout/max_width", "5", null)]
    [InlineData("font_point", "abc", null)]
    [InlineData("horizontal", "maybe", null)]
    [InlineData("app_options", "x", null)]
    [InlineData("font_face", "A\"B\\C,, D", "ABC,D")]
    public void CleanStyle_KeepsEngineSafe(string key, string value, string? want) => Assert.Equal(want, SkinImport.CleanStyle(key, value));

    [Fact]
    public void TamperedSettings_CannotInjectYaml()
    {
        var skin = SkinImport.Parse(Sample, "x");
        skin.Name = "a\"\n  show_notifications: true\n#";
        skin.Light["back_color"] = "0x0\n  evil: 1";
        skin.Style["font_face"] = "x\"\n  evil: 1";
        skin.Style["evil"] = "1";
        var yaml = WeaselSkinService.BuildCustomYaml(With(skin));
        var tree = Assert.IsType<Dictionary<string, object?>>(MiniYaml.Parse(yaml));
        var patch = Assert.IsType<Dictionary<string, object?>>(tree["patch"]);
        Assert.Equal("false", patch["show_notifications"]);
        Assert.DoesNotContain(patch.Keys, k => k.Contains("evil"));
    }

    [Theory]
    [InlineData("")]
    [InlineData("hello")]
    [InlineData("patch:\n  schema_list: [a]\n")]
    [InlineData("patch:\n  style/color_scheme: nowhere\n")]
    [InlineData("patch:\n  style/font_point: 12\n")]
    [InlineData("patch:\n\tstyle: 1\n")]
    [InlineData("patch:\n  style: {color_scheme: \"a\n")]
    [InlineData("patch:\n  style:\n      a: 1\n   b: 2\n")]
    [InlineData("patch:\n  preset_color_schemes/a: {back_color: red}\n  style/color_scheme: a\n")]
    public void BadFiles_GiveReadableMessage(string yaml)
    {
        var ex = Assert.Throws<SkinFormatException>(() => SkinImport.Parse(yaml, "x"));
        Assert.Matches("[\u4e00-\u9fff]", ex.Message);
        Assert.DoesNotContain("Exception", ex.Message);
    }

    [Fact]
    public void Garbage_NeverEscapesAsOtherException()
    {
        var rnd = new Random(7);
        const string bits = "ab: {}[],\"'#\n\n  -|>&*!%\\x\t";
        for (var i = 0; i < 20000; i++)
        {
            var t = i % 2 == 0
                ? new string(Enumerable.Range(0, rnd.Next(60)).Select(_ => bits[rnd.Next(bits.Length)]).ToArray())
                : Sample.Remove(rnd.Next(Sample.Length - 40), rnd.Next(40)).Insert(rnd.Next(900), bits[rnd.Next(bits.Length)].ToString());
            try { WeaselSkinService.BuildCustomYaml(With(SkinImport.Parse(t, "x"))); }
            catch (SkinFormatException) { }
        }
    }

    [Fact]
    public void Yaml_CommonForms()
    {
        var d = (Dictionary<string, object?>)MiniYaml.Parse("""
            %YAML 1.2
            ---
            "a/b": 'it''s'
            c: x # y
            url: http://a:b
            list:
            - 1
            - k: v
              m: n
            flow: {p: 1, q: [2, "3,4"],
              r: ~}
            text: |
              l1
                l2
            fold: >
              a
              b
            esc: "\u4f60\t\"好\""
            e:
            last: z
            ...
            ignored: 1
            """)!;
        Assert.Equal("it's", d["a/b"]);
        Assert.Equal("x", d["c"]);
        Assert.Equal("http://a:b", d["url"]);
        var list = (List<object?>)d["list"]!;
        Assert.Equal("1", list[0]);
        Assert.Equal("n", ((Dictionary<string, object?>)list[1]!)["m"]);
        var flow = (Dictionary<string, object?>)d["flow"]!;
        Assert.Equal("3,4", ((List<object?>)flow["q"]!)[1]);
        Assert.Null(flow["r"]);
        Assert.Equal("l1\n  l2", d["text"]);
        Assert.Equal("a b", d["fold"]);
        Assert.Equal("你\t\"好\"", d["esc"]);
        Assert.Null(d["e"]);
        Assert.Equal("z", d["last"]);
        Assert.False(d.ContainsKey("ignored"));
    }

    private static string Zip(Action<ZipArchive> fill)
    {
        var path = Path.Combine(Path.GetTempPath(), $"ifb-skin-{Guid.NewGuid():N}.zip");
        using var z = ZipFile.Open(path, ZipArchiveMode.Create);
        fill(z);
        return path;
    }

    private static void Add(ZipArchive z, string name, byte[] data)
    {
        using var s = z.CreateEntry(name).Open();
        s.Write(data);
    }

    private static void WithZip(Action<ZipArchive> fill, Action<string> test)
    {
        var p = Zip(fill);
        try { test(p); } finally { File.Delete(p); }
    }

    [Fact]
    public void Zip_ReadsNestedYaml_AndNeverWritesEntries()
    {
        var marker = $"evil-{Guid.NewGuid():N}.yaml";
        WithZip(z =>
        {
            Add(z, "../../" + marker, "patch: {}"u8.ToArray());
            Add(z, "run.exe", new byte[10]);
            Add(z, "pack/weasel.custom.yaml", Encoding.UTF8.GetBytes(Sample));
            Add(z, "pack/fonts/Foo.ttf", FakeFont("Foo Sans", 400));
            Add(z, "pack/fonts/broken.ttf", new byte[30]);
        }, p =>
        {
            var r = SkinImport.Load(p);
            Assert.Equal("Demo", r.Skin.Name);
            var f = Assert.Single(r.Fonts);
            Assert.Equal("Foo Sans", f.Info.Families[0]);
            Assert.Equal(FakeFont("Foo Sans", 400), SkinImport.ReadPackedFont(p, f));
            Assert.False(File.Exists(Path.GetFullPath(Path.Combine(Path.GetTempPath(), "../../", marker))));
        });
    }

    [Fact]
    public void Zip_LimitsAndBadArchives()
    {
        WithZip(z => { for (var i = 0; i < 600; i++) z.CreateEntry($"{i}.txt"); }, p => Assert.Contains("太多", Assert.Throws<SkinFormatException>(() => SkinImport.Load(p)).Message));
        WithZip(z => Add(z, "a.txt", [1]), p => Assert.Contains("没有皮肤配置", Assert.Throws<SkinFormatException>(() => SkinImport.Load(p)).Message));
        WithZip(z => Add(z, "a.yaml", new byte[2_000_000]), p => Assert.Contains("太大", Assert.Throws<SkinFormatException>(() => SkinImport.Load(p)).Message));
        var bad = Path.Combine(Path.GetTempPath(), $"ifb-skin-{Guid.NewGuid():N}.zip");
        File.WriteAllBytes(bad, new byte[100]);
        try { Assert.Contains("打不开", Assert.Throws<SkinFormatException>(() => SkinImport.Load(bad)).Message); } finally { File.Delete(bad); }
        Assert.Throws<SkinFormatException>(() => SkinImport.Load(bad));
    }

    /// <summary>只有名字表和粗细的最小字体，够测名字怎么读</summary>
    internal static byte[] FakeFont(string family, int weight = 400)
    {
        var text = Encoding.BigEndianUnicode.GetBytes(family);
        var ms = new MemoryStream();
        void W16(int v) { ms.WriteByte((byte)(v >> 8)); ms.WriteByte((byte)v); }
        void W32(uint v) { W16((int)(v >> 16)); W16((int)(v & 0xFFFF)); }
        W32(0x00010000); W16(2); W16(0); W16(0); W16(0);
        W32(0x4F532F32); W32(0); W32(44); W32(78);
        W32(0x6E616D65); W32(0); W32(122); W32((uint)(18 + text.Length));
        W16(4); W16(0); W16(weight); for (var i = 0; i < 72; i += 2) W16(0);
        W16(0); W16(1); W16(18); W16(3); W16(1); W16(0x409); W16(1); W16(text.Length); W16(0);
        ms.Write(text);
        return ms.ToArray();
    }

    [Fact]
    public void Fonts_MatchByFamily_AndPickRegular()
    {
        Assert.True(FontFiles.SameFamily("D-DIN", "D-DIN Condensed"));
        Assert.True(FontFiles.SameFamily("pingfang sc", "PingFang SC"));
        Assert.False(FontFiles.SameFamily("D-DIN", "D-DIN Exp"));
        Assert.False(FontFiles.SameFamily("PingFang SC", "PingFang TC"));

        var skin = SkinImport.Parse(Sample, "x");
        Assert.Equal(["Foo Sans", "Bar"], SkinStyle.MissingFonts(skin, new HashSet<string> { "Microsoft YaHei" }));
        Assert.Empty(SkinStyle.MissingFonts(skin, new HashSet<string> { "Foo Sans", "Bar Condensed" }));

        SkinImport.PackedFont P(string family, int w) => new($"{family}{w}", FontFiles.ReadInfo(FakeFont(family, w))!, 1);
        var packed = new[] { P("Foo Sans", 100), P("Foo Sans", 400), P("Foo Sans", 700), P("Bar Condensed", 400), P("Other", 400) };
        var picked = SkinStyle.FontsToInstall(skin, packed, ["Foo Sans", "Bar"]);
        Assert.Equal(["Foo Sans400", "Bar Condensed400"], picked.Select(p => p.Entry));
        skin.Style["font_face"] = "Foo Sans:bold";
        Assert.Equal("Foo Sans700", SkinStyle.FontsToInstall(skin, packed, ["Foo Sans"])[0].Entry);
        Assert.Equal("Ifboard-Foo Sans.ttf", FontFiles.FileNameFor(packed[1].Info));
        Assert.Equal("Ifboard-______a.ttf", FontFiles.FileNameFor(new FontFiles.FontInfo(["x"], @"..\..\a", 400, false, false)));
    }

    [Fact]
    public void Fonts_InstalledListComesFromSystem() => Assert.Contains("Microsoft YaHei", FontFiles.InstalledFamilies());

    [Fact]
    public void Fonts_TruncatedFilesAreIgnored()
    {
        var f = FakeFont("Foo Sans", 400);
        for (var n = 0; n < f.Length; n++) FontFiles.ReadInfo(f[..n]);
    }
}
