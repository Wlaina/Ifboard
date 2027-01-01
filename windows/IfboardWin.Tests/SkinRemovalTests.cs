using System.IO;
using IfboardWin.Models;
using IfboardWin.Services;
using Microsoft.Win32;
using Xunit;

namespace IfboardWin.Tests;

/// <summary>删导入的皮肤：字体一起删，但不碰别的皮肤在用的、不碰用户自己装的。登记表和目录都是临时的</summary>
public sealed class SkinRemovalTests : IDisposable
{
    private readonly string _root = @"Software\IfbTest-" + Guid.NewGuid().ToString("N");
    private readonly string _dir = Path.Combine(Path.GetTempPath(), "ifb-fonts-" + Guid.NewGuid().ToString("N"));
    private readonly (string Key, string Dir) _old = (FontFiles.FontsKey, FontFiles.UserFontsDir);

    public SkinRemovalTests()
    {
        Directory.CreateDirectory(_dir);
        Registry.CurrentUser.CreateSubKey(_root).Dispose();
        FontFiles.FontsKey = _root;
        FontFiles.UserFontsDir = _dir;
    }

    public void Dispose()
    {
        (FontFiles.FontsKey, FontFiles.UserFontsDir) = _old;
        Registry.CurrentUser.DeleteSubKeyTree(_root, false);
        Directory.Delete(_dir, true);
    }

    private string Put(string file, string family, bool register = true)
    {
        var path = Path.Combine(_dir, file);
        File.WriteAllBytes(path, SkinImportTests.FakeFont(family));
        if (register) using (var key = Registry.CurrentUser.CreateSubKey(_root)) key.SetValue(family + " (TrueType)", path);
        return path;
    }

    private string[] Registered() { using var key = Registry.CurrentUser.OpenSubKey(_root); return key!.GetValueNames().Order().ToArray(); }

    private static ImportedSkin Skin(string id, string font, string? label = null)
    {
        var k = new ImportedSkin { Id = id, Name = "皮肤" + id, Style = { ["font_face"] = font } };
        if (label != null) k.Style["label_font_face"] = label;
        return k;
    }

    private static string[] Names(IEnumerable<FontFiles.OwnFont> f) => f.Select(x => x.Info.Families[0]).Order().ToArray();

    [Fact]
    public void 只认自己装的字体()
    {
        Put("Ifboard-Foo.ttf", "Foo");
        Put("Mine.ttf", "Mine"); // 用户自己装的
        Put("Ifboard-Old.ttf", "Old", register: false);
        File.WriteAllText(Path.Combine(_dir, "Ifboard-Bad.ttf"), "不是字体");
        using (var key = Registry.CurrentUser.CreateSubKey(_root))
        {
            key.SetValue("Bad", Path.Combine(_dir, "Ifboard-Bad.ttf"));
            key.SetValue("Gone", Path.Combine(_dir, "Ifboard-Gone.ttf"));
            key.SetValue("Elsewhere", Path.Combine(Path.GetTempPath(), "Ifboard-Else.ttf"));
            key.SetValue("System", "arial.ttf");
        }
        Assert.Equal(["Foo"], Names(FontFiles.InstalledByUs()));
    }

    [Fact]
    public void 别的皮肤还在用的留下()
    {
        foreach (var f in new[] { "Foo", "Bar", "Baz" }) Put($"Ifboard-{f}.ttf", f);
        var own = FontFiles.InstalledByUs();
        var a = Skin("a", "Foo, Microsoft YaHei", "Bar:bold");
        var s = new AppSettings { Skins = [a, Skin("b", "Foo")] };

        var plan = SkinStyle.PlanRemoval(s, a, own);
        Assert.Equal(["Bar"], Names(plan.Delete));
        Assert.Equal(["Foo"], Names(plan.Keep));
        Assert.Equal(["Baz"], Names(SkinStyle.PlanRemoval(s, null, own).Delete)); // 没有皮肤在用的
        Assert.Empty(SkinStyle.PlanRemoval(s, null, own).Keep);
    }

    [Theory]
    [InlineData("Foo", true)]
    [InlineData("KaiTi", false)]
    [InlineData(null, false)]
    public void 候选字体正好是要删的才改回去(string? picked, bool resets)
    {
        Put("Ifboard-Foo.ttf", "Foo");
        var a = Skin("a", "Foo");
        Assert.Equal(resets, SkinStyle.PlanRemoval(new AppSettings { Skins = [a], CandidateFont = picked }, a, FontFiles.InstalledByUs()).ResetsPicked);
    }

    [Fact]
    public void 删字体_登记和文件都没了_别的不动()
    {
        var foo = Put("Ifboard-Foo.ttf", "Foo");
        var bar = Put("Ifboard-Bar.ttf", "Bar");
        var mine = Put("Mine.ttf", "Mine");
        Assert.Equal(0, FontFiles.Uninstall(FontFiles.InstalledByUs().Where(f => f.Path == foo).ToList()));
        Assert.False(File.Exists(foo));
        Assert.True(File.Exists(bar) && File.Exists(mine));
        Assert.Equal(["Bar (TrueType)", "Mine (TrueType)"], Registered());
    }

    [Fact]
    public void 文件被占着_先取消登记_放开后再删()
    {
        var foo = Put("Ifboard-Foo.ttf", "Foo");
        var own = FontFiles.InstalledByUs();
        using (new FileStream(foo, FileMode.Open, FileAccess.Read, FileShare.Read)) Assert.Equal(1, FontFiles.Uninstall(own));
        Assert.True(File.Exists(foo));
        Assert.Empty(Registered());
        Assert.Empty(FontFiles.InstalledByUs());
        Assert.Equal(0, FontFiles.DeleteLeftovers());
        Assert.False(File.Exists(foo));
    }

    [Fact]
    public void 清理时不碰还登记着的和用户自己的()
    {
        var foo = Put("Ifboard-Foo.ttf", "Foo");
        var mine = Put("Mine.ttf", "Mine", register: false);
        var note = Path.Combine(_dir, "Ifboard-readme.txt");
        File.WriteAllText(note, "x");
        Assert.Equal(0, FontFiles.DeleteLeftovers());
        Assert.True(File.Exists(foo) && File.Exists(mine) && File.Exists(note));
    }

    [Fact]
    public void 问的话说清楚要删什么()
    {
        Put("Ifboard-Foo.ttf", "Foo");
        Put("Ifboard-Bar.ttf", "Bar");
        var a = Skin("a", "Foo", "Bar");
        var s = new AppSettings { Skins = [a, Skin("b", "Bar")], SkinId = "a", CandidateFont = "Foo" };
        var text = SkinListWindow.Question(s, a, SkinStyle.PlanRemoval(s, a, FontFiles.InstalledByUs()));
        foreach (var part in new[] { "「皮肤a」", "恢复原内置皮肤", "同时删除随皮肤安装的字体：Foo", "Bar 正由其他皮肤使用", "重置为「跟随皮肤」", "重新导入" }) Assert.Contains(part, text);

        var plain = Skin("c", "Microsoft YaHei");
        var t2 = SkinListWindow.Question(s, plain, SkinStyle.PlanRemoval(s, plain, FontFiles.InstalledByUs()));
        Assert.DoesNotContain("字体", t2);
        Assert.DoesNotContain("断开", t2);
    }
}
