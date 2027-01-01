using System.IO;
using IfboardWin;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class FirstGuideTests
{
    [Fact]
    public void 默认不弹_只有安装程序认出全新安装才弹()
    {
        Assert.False(new AppSettings().FirstGuidePending);
        // 老用户的设置文件里没有这一项，读出来也是不弹
        Assert.False(System.Text.Json.JsonSerializer.Deserialize<AppSettings>("""{"SyncWizardPrompted":false}""")!.FirstGuidePending);
    }

    [Fact]
    public void 恢复备份不会让引导再弹一次()
    {
        var merged = BackupService.MergeRestoredSettings(new AppSettings(), new AppSettings { FirstGuidePending = true });
        Assert.False(merged.FirstGuidePending);
    }

    [Fact]
    public void 每种自带双拼都写了打你好的按键()
    {
        foreach (var o in RimeSchemaCatalog.All.Where(o => o.Category == SchemaCategory.DoublePinyin))
        {
            Assert.Equal(FirstGuideWindow.Kind.Double, FirstGuideWindow.KindOf(o.Id));
            Assert.Equal(4, FirstGuideWindow.KeysForHello(o.Id)!.Length);
        }
        Assert.Equal("nihao", FirstGuideWindow.KeysForHello("rime_ice"));
        Assert.Null(FirstGuideWindow.KeysForHello("stroke"));
        Assert.Equal(FirstGuideWindow.Kind.Full, FirstGuideWindow.KindOf("rime_ice"));
        Assert.Equal(FirstGuideWindow.Kind.Other, FirstGuideWindow.KindOf("ifb_moqi_xh"));
        Assert.Equal(FirstGuideWindow.Kind.Other, FirstGuideWindow.KindOf("别处导入的方案"));
    }

    [Theory]
    [InlineData("", null)]
    [InlineData("niha", null)]
    [InlineData("nihao", null)]            // 正在打拼音，框里先出现字母，不能急着说错
    [InlineData("nihao ", "若显示字母")]
    [InlineData("你好", "输入测试通过")]
    [InlineData("nihao 你好", "输入测试通过")]
    public void 试打的提示(string text, string? expected)
    {
        var said = FirstGuideWindow.Judge(text, "nihao");
        if (expected == null) Assert.Null(said); else Assert.Contains(expected, said);
    }

    private static string Root([System.Runtime.CompilerServices.CallerFilePath] string f = "") =>
        Path.GetDirectoryName(Path.GetDirectoryName(f))!;

    [Fact]
    public void 新安装默认打开切换提示_安装脚本不覆盖老用户的()
    {
        var yaml = File.ReadAllText(Path.Combine(Root(), "scripts", "public-defaults", "weasel.custom.yaml"));
        var s = new AppSettings();
        WeaselSkinService.ReadIntoSettings(yaml, s);
        Assert.True(s.ShowAsciiSwitchTip);
        var post = File.ReadAllText(Path.Combine(Root(), "scripts", "post-install.ps1"));
        var keep = post[post.IndexOf("$preserveIfExists = @(", StringComparison.Ordinal)..];
        Assert.Contains("\"weasel.custom.yaml\"", keep[..keep.IndexOf(')')]);
        // 是不是全新安装，要在复制默认配置之前判断
        Assert.True(post.IndexOf("$firstInstall =", StringComparison.Ordinal) < post.IndexOf("Get-ChildItem -Path $stageSrc", StringComparison.Ordinal));
    }
}
