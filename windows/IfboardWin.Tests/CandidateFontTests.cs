using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

/// <summary>「候选字体」：默认跟随皮肤，选了以后三处字体都换，字号和皮肤不受影响</summary>
public class CandidateFontTests
{
    private static ImportedSkin Skin() => new()
    {
        Id = "abc", Name = "示例",
        Light = new() { ["back_color"] = "0xFFFFFFFF" }, Dark = new() { ["back_color"] = "0x000000FF" },
        Style = new() { ["font_face"] = "Foo Sans:bold", ["label_font_face"] = "Bar", ["font_point"] = "11", ["label_font_point"] = "8" }
    };

    private static AppSettings With(string? font, bool skin) =>
        new() { CandidateFont = font, Skins = [Skin()], SkinId = skin ? "abc" : null };

    private static Dictionary<string, string> Style(AppSettings s) =>
        WeaselSkinService.BuildCustomYaml(s).Split('\n').Select(l => l.Trim()).Where(l => l.StartsWith("style/"))
            .ToDictionary(l => l[..l.IndexOf(": ", StringComparison.Ordinal)], l => l[(l.IndexOf(": ", StringComparison.Ordinal) + 2)..]);

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("  ")]
    public void 默认跟随皮肤(string? font)
    {
        Assert.DoesNotContain("font_face", WeaselSkinService.BuildCustomYaml(With(font, false))); // 内置皮肤还是一个字都不写
        var l = Style(With(font, true));
        Assert.Equal("\"Foo Sans:bold,Microsoft YaHei\"", l["style/font_face"]);
        Assert.Equal("\"Bar,Microsoft YaHei\"", l["style/label_font_face"]);
        Assert.False(l.ContainsKey("style/comment_font_face"));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void 选了字体_三处都换_别的不动(bool skin)
    {
        var before = Style(With(null, skin));
        var after = Style(With("KaiTi", skin));
        foreach (var k in SkinImport.FontKeys) { Assert.Equal("\"KaiTi,Microsoft YaHei\"", after["style/" + k]); before.Remove("style/" + k); after.Remove("style/" + k); }
        Assert.Equal(before.OrderBy(p => p.Key), after.OrderBy(p => p.Key));
    }

    [Fact]
    public void 选微软雅黑不写两遍() => Assert.Equal("\"Microsoft YaHei\"", Style(With("Microsoft YaHei", true))["style/font_face"]);

    [Theory]
    [InlineData("A, B")]
    [InlineData("A:bold")]
    [InlineData("A\"\n  evil: 1")]
    [InlineData("A\\B")]
    public void 名字写不进配置的当没选(string bad)
    {
        Assert.Null(SkinStyle.PickedFont(With(bad, false)));
        Assert.Equal(WeaselSkinService.BuildCustomYaml(With(null, true)), WeaselSkinService.BuildCustomYaml(With(bad, true)));
    }

    [Fact]
    public void 换皮肤和改大小都不影响选的字体()
    {
        var s = With("KaiTi", true);
        SkinStyle.Store(s, SkinStyle.Active(s), 14, 8, LayoutDensity.Standard);
        s.SkinId = null;
        Assert.Equal("KaiTi", s.CandidateFont);
        Assert.Equal("\"KaiTi,Microsoft YaHei\"", Style(s)["style/font_face"]);
    }

    [Fact]
    public void 备份和恢复都带着()
    {
        var saved = BackupService.SanitizeSettingsForBackup(With("KaiTi", false));
        Assert.Equal("KaiTi", saved.CandidateFont);
        Assert.Equal("KaiTi", BackupService.MergeRestoredSettings(new AppSettings(), saved).CandidateFont);
        Assert.Null(BackupService.MergeRestoredSettings(With("KaiTi", false), new AppSettings()).CandidateFont);
    }

    [Fact]
    public void 列表里中文齐全的排前面_重复的只留一个()
    {
        var list = FontFiles.Sort([
            new("Arial", "Arial", FontFiles.ChineseSupport.None), new("SimSun", "宋体", FontFiles.ChineseSupport.Full),
            new("MingLiU", "細明體", FontFiles.ChineseSupport.Partial), new("KaiTi", "楷体", FontFiles.ChineseSupport.Full), new("kaiti", "楷体", FontFiles.ChineseSupport.Full)]);
        Assert.Equal(["KaiTi", "SimSun", "MingLiU", "Arial"], list.Select(c => c.Name));
    }

    [Fact]
    public void 能读到这台电脑的字体()
    {
        var list = FontFiles.Choices();
        Assert.NotEmpty(list);
        Assert.All(list, c => Assert.True(FontFiles.UsableName(c.Name) && c.Label.Length > 0));
        var all = FontFiles.InstalledFamilies();
        Assert.All(list, c => Assert.Contains(c.Name, all));
        Assert.DoesNotContain(list, c => c.Name is "Segoe MDL2 Assets" or "Wingdings"); // 图标字体打不出字
        if (list.FirstOrDefault(c => c.Name == "Microsoft YaHei") is { } yahei) Assert.Equal(FontFiles.ChineseSupport.Full, yahei.Chinese);
        if (list.FirstOrDefault(c => c.Name == "Arial") is { } arial) Assert.Equal(FontFiles.ChineseSupport.None, arial.Chinese);
    }

    [Fact]
    public void 能看出字体有没有变过()
    {
        Assert.True(FontFiles.ChangedSince(new DateTime(2000, 1, 1)));
        Assert.False(FontFiles.ChangedSince(DateTime.Now.AddDays(1)));
    }
}
