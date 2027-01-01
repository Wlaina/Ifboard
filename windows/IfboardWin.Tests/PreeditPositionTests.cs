using System.IO;
using System.Runtime.ExceptionServices;
using System.Text.Json;
using System.Windows;
using System.Windows.Controls;
using System.Xml.Linq;
using IfboardWin.Models;
using IfboardWin.Services;
using IfboardWin.Theme;
using Xunit;

namespace IfboardWin.Tests;

/// <summary>拼音位置设置：旧配置兼容、皮肤样式解析、Firefox 覆盖、切换皮肤保持、即时预览与搜索。</summary>
public class PreeditPositionTests
{
    private static ImportedSkin MakeSkin(string id, string? inlinePreedit)
    {
        var style = new Dictionary<string, string>
        {
            ["font_point"] = "13",
            ["layout/corner_radius"] = "10"
        };
        if (inlinePreedit != null)
            style["inline_preedit"] = inlinePreedit;

        return new ImportedSkin
        {
            Id = id,
            Name = $"皮肤-{id}",
            Light = new() { ["back_color"] = "0xFFFFFFFF", ["text_color"] = "0x111111FF", ["hilited_text_color"] = "0x0066CCFF" },
            Dark = new() { ["back_color"] = "0x202020FF", ["text_color"] = "0xF0F0F0FF", ["hilited_text_color"] = "0x66AAFFFF" },
            Style = style
        };
    }

    private static Dictionary<string, string> TopPatchLines(string yaml) => yaml.Split('\n')
        .Select(l => l.TrimEnd('\r'))
        .Where(l => l.StartsWith("  ") && !l.StartsWith("   ") && l.Contains(": "))
        .Select(l => l.Trim().Split(": ", 2))
        .ToDictionary(a => a[0], a => a[1]);

    private static void RunInSta(Action action)
    {
        Exception? error = null;
        var thread = new Thread(() =>
        {
            try { action(); }
            catch (Exception ex) { error = ex; }
        });
        thread.SetApartmentState(ApartmentState.STA);
        thread.Start();
        thread.Join();
        if (error != null)
            ExceptionDispatchInfo.Capture(error).Throw();
    }

    private static IEnumerable<string> CollectTexts(DependencyObject root)
    {
        if (root is TextBlock tb)
        {
            yield return tb.Text;
            yield break;
        }
        foreach (var child in LogicalTreeHelper.GetChildren(root).OfType<DependencyObject>())
            foreach (var text in CollectTexts(child))
                yield return text;
    }

    private static string ReadMainWindowXaml()
    {
        var dir = AppContext.BaseDirectory;
        while (dir != null)
        {
            var candidate = Path.Combine(dir, "IfboardWin", "MainWindow.xaml");
            if (File.Exists(candidate)) return File.ReadAllText(candidate);
            dir = Path.GetDirectoryName(dir);
        }
        throw new FileNotFoundException("未找到 IfboardWin/MainWindow.xaml");
    }

    [Fact]
    public void DefaultAndLegacySettings_FallbackToFollowSkin_AndSurviveRoundTrip()
    {
        Assert.Equal(PreeditPosition.FollowSkin, new AppSettings().PreeditPosition);

        // 旧版配置不含 PreeditPosition 字段，反序列化默认兼容为跟随皮肤
        var legacy = JsonSerializer.Deserialize<AppSettings>("{\"WeaselTheme\":2,\"FontPoint\":14}")!;
        Assert.Equal(PreeditPosition.FollowSkin, legacy.PreeditPosition);

        // 非法枚举值安全回退为跟随皮肤
        Assert.Equal(PreeditPosition.FollowSkin, SkinStyle.NormalizePreeditPosition((PreeditPosition)99));
        var invalid = new AppSettings { PreeditPosition = (PreeditPosition)99 };
        Assert.True(SkinStyle.ResolveInlinePreedit(invalid, null));
        Assert.False(SkinStyle.ResolveInlinePreedit(invalid, MakeSkin("cand", "false")));

        // 三态保存、重新读取 weasel.custom.yaml 以及备份恢复均保持原值
        foreach (var mode in new[] { PreeditPosition.FollowSkin, PreeditPosition.Inline, PreeditPosition.CandidateWindow })
        {
            var settings = new AppSettings { PreeditPosition = mode };
            var json = JsonSerializer.Serialize(settings);
            var reloaded = JsonSerializer.Deserialize<AppSettings>(json)!;
            var yaml = WeaselSkinService.BuildCustomYaml(settings);
            WeaselSkinService.ReadIntoSettings(yaml, reloaded);
            Assert.Equal(mode, reloaded.PreeditPosition);

            var sanitized = BackupService.SanitizeSettingsForBackup(settings);
            Assert.Equal(mode, sanitized.PreeditPosition);
            Assert.Equal(mode, BackupService.MergeRestoredSettings(new AppSettings(), sanitized).PreeditPosition);
        }

        // 恢复不含该字段的旧备份时回到跟随皮肤
        Assert.Equal(
            PreeditPosition.FollowSkin,
            BackupService.MergeRestoredSettings(new AppSettings { PreeditPosition = PreeditPosition.CandidateWindow }, new AppSettings()).PreeditPosition);
    }

    [Theory]
    [InlineData(PreeditPosition.FollowSkin, null, true)]
    [InlineData(PreeditPosition.FollowSkin, "true", true)]
    [InlineData(PreeditPosition.FollowSkin, "false", false)]
    [InlineData(PreeditPosition.FollowSkin, "no", false)]
    [InlineData(PreeditPosition.FollowSkin, "0", false)]
    [InlineData(PreeditPosition.Inline, null, true)]
    [InlineData(PreeditPosition.Inline, "true", true)]
    [InlineData(PreeditPosition.Inline, "false", true)]
    [InlineData(PreeditPosition.CandidateWindow, null, false)]
    [InlineData(PreeditPosition.CandidateWindow, "true", false)]
    [InlineData(PreeditPosition.CandidateWindow, "false", false)]
    public void ResolveInlinePreedit_HandlesSkinDeclarationAndManualOverride(
        PreeditPosition mode, string? skinInlinePreedit, bool expectedInline)
    {
        var skin = MakeSkin("s1", skinInlinePreedit);
        var settings = new AppSettings { PreeditPosition = mode, Skins = [skin], SkinId = skin.Id };

        Assert.Equal(expectedInline, SkinStyle.ResolveInlinePreedit(settings, skin));

        // 内置皮肤（skin == null）默认按 inline_preedit = true 处理
        var expectedBuiltIn = mode != PreeditPosition.CandidateWindow;
        Assert.Equal(expectedBuiltIn, SkinStyle.ResolveInlinePreedit(new AppSettings { PreeditPosition = mode }, null));
    }

    [Theory]
    [InlineData(PreeditPosition.FollowSkin, false, null, true, "true")]
    [InlineData(PreeditPosition.CandidateWindow, false, null, true, "false")]
    [InlineData(PreeditPosition.FollowSkin, true, "false", true, "false")]
    [InlineData(PreeditPosition.Inline, true, "false", true, "true")]
    [InlineData(PreeditPosition.CandidateWindow, true, "true", true, "false")]
    [InlineData(PreeditPosition.FollowSkin, false, null, false, "true")]
    [InlineData(PreeditPosition.CandidateWindow, false, null, false, "false")]
    [InlineData(PreeditPosition.FollowSkin, true, "false", false, "false")]
    [InlineData(PreeditPosition.Inline, true, "false", false, "true")]
    public void BuildCustomYaml_OutputsStyleAndFirefoxOverride(
        PreeditPosition mode,
        bool useImportedSkin,
        string? skinInlinePreedit,
        bool disableAppForcedAscii,
        string expectedInline)
    {
        var skin = MakeSkin("s1", skinInlinePreedit);
        var settings = new AppSettings
        {
            PreeditPosition = mode,
            DisableAppForcedAscii = disableAppForcedAscii,
            Skins = useImportedSkin ? [skin] : null,
            SkinId = useImportedSkin ? skin.Id : null
        };

        var yaml = WeaselSkinService.BuildCustomYaml(settings);
        var lines = TopPatchLines(yaml);

        Assert.Equal(expectedInline, lines["style/inline_preedit"]);
        Assert.Single(yaml.Split('\n').Where(l => l.TrimStart().StartsWith("style/inline_preedit:", StringComparison.Ordinal)));

        var doc = Assert.IsType<Dictionary<string, object?>>(MiniYaml.Parse(yaml));
        var patch = Assert.IsType<Dictionary<string, object?>>(doc["patch"]);

        if (disableAppForcedAscii)
        {
            var appOptions = Assert.IsType<Dictionary<string, object?>>(patch["app_options"]);
            var firefox = Assert.IsType<Dictionary<string, object?>>(appOptions["firefox.exe"]);
            Assert.Equal(expectedInline, firefox["inline_preedit"]);
        }
        else
        {
            // 关闭禁用强制英文时，只精准覆盖 firefox.exe，不覆盖整个 app_options 节点
            Assert.False(patch.ContainsKey("app_options"));
            Assert.Equal(expectedInline, patch["app_options/firefox.exe/inline_preedit"]);
        }
    }

    [Fact]
    public void SwitchingSkinsAndChangingSizes_DoesNotResetManualPreeditPosition()
    {
        var skinCand = MakeSkin("cand", "false");
        var skinInline = MakeSkin("inline", "true");
        var settings = new AppSettings
        {
            PreeditPosition = PreeditPosition.Inline,
            Skins = [skinCand, skinInline],
            SkinId = skinCand.Id
        };

        // 调整皮肤尺寸后在导入皮肤与内置皮肤之间反复切换，手动设置保持不变
        SkinStyle.Store(settings, skinCand, 15, 12, LayoutDensity.Standard);
        Assert.Equal("true", TopPatchLines(WeaselSkinService.BuildCustomYaml(settings))["style/inline_preedit"]);

        settings.SkinId = skinInline.Id;
        Assert.Equal(PreeditPosition.Inline, settings.PreeditPosition);
        Assert.Equal("true", TopPatchLines(WeaselSkinService.BuildCustomYaml(settings))["style/inline_preedit"]);

        settings.SkinId = null;
        settings.WeaselTheme = ThemePresetKind.WarmAmber;
        Assert.Equal(PreeditPosition.Inline, settings.PreeditPosition);
        Assert.Equal("true", TopPatchLines(WeaselSkinService.BuildCustomYaml(settings))["style/inline_preedit"]);

        // 手动设为候选窗内后切换皮肤同样保持候选窗内
        settings.PreeditPosition = PreeditPosition.CandidateWindow;
        settings.SkinId = skinInline.Id;
        Assert.Equal(PreeditPosition.CandidateWindow, settings.PreeditPosition);
        Assert.Equal("false", TopPatchLines(WeaselSkinService.BuildCustomYaml(settings))["style/inline_preedit"]);

        settings.SkinId = null;
        Assert.Equal(PreeditPosition.CandidateWindow, settings.PreeditPosition);
        Assert.Equal("false", TopPatchLines(WeaselSkinService.BuildCustomYaml(settings))["style/inline_preedit"]);

        // 设为跟随皮肤后切换皮肤则按各自皮肤样式生效
        settings.PreeditPosition = PreeditPosition.FollowSkin;
        settings.SkinId = skinCand.Id;
        Assert.Equal("false", TopPatchLines(WeaselSkinService.BuildCustomYaml(settings))["style/inline_preedit"]);
        settings.SkinId = null;
        Assert.Equal("true", TopPatchLines(WeaselSkinService.BuildCustomYaml(settings))["style/inline_preedit"]);
    }

    [Fact]
    public void Preview_ReflectsPreeditPositionImmediately_ForBuiltInAndImportedSkins()
    {
        Assert.Contains("输入框内", MainWindow.PreviewHeaderText(true));
        Assert.Contains("候选窗内", MainWindow.PreviewHeaderText(false));

        RunInSta(() =>
        {
            var (light, _) = WeaselSkinService.GetTerracottaSchemes();

            var builtInInline = MainWindow.BuildCandidateWindow(light, 5, 14, 7, compact: true, inlinePreedit: true);
            Assert.DoesNotContain("shu'ru'fa", CollectTexts(builtInInline));

            var builtInCand = MainWindow.BuildCandidateWindow(light, 5, 14, 7, compact: true, inlinePreedit: false);
            Assert.Contains("shu'ru'fa", CollectTexts(builtInCand));

            var skinCand = MakeSkin("cand", "false");
            var settings = new AppSettings { PreeditPosition = PreeditPosition.FollowSkin, Skins = [skinCand], SkinId = skinCand.Id };
            Assert.Contains("shu'ru'fa", CollectTexts(SkinPreview.Build(settings, skinCand, false, ["输入法", "输入"])));

            settings.PreeditPosition = PreeditPosition.Inline;
            Assert.DoesNotContain("shu'ru'fa", CollectTexts(SkinPreview.Build(settings, skinCand, false, ["输入法", "输入"])));

            var skinInline = MakeSkin("inline", "true");
            settings.Skins = [skinInline];
            settings.SkinId = skinInline.Id;
            settings.PreeditPosition = PreeditPosition.CandidateWindow;
            Assert.Contains("shu'ru'fa", CollectTexts(SkinPreview.Build(settings, skinInline, false, ["输入法", "输入"])));
        });
    }

    [Fact]
    public void LookPageXaml_UsesExistingSegmentStyle_WithoutDuplication_AndMatchesSearch()
    {
        var doc = XDocument.Parse(ReadMainWindowXaml());
        XNamespace wpf = "http://schemas.microsoft.com/winfx/2006/xaml/presentation";
        XNamespace x = "http://schemas.microsoft.com/winfx/2006/xaml";
        XNamespace theme = "clr-namespace:IfboardWin.Theme";

        var pageLook = doc.Descendants(wpf + "StackPanel")
            .Single(e => (string?)e.Attribute(x + "Name") == "PageLook");
        var pageCandidates = doc.Descendants(wpf + "StackPanel")
            .Single(e => (string?)e.Attribute(x + "Name") == "PageCandidates");

        var rowElem = pageLook.Descendants(theme + "SettingRow")
            .Single(e => (string?)e.Attribute(x + "Name") == "PreeditPositionRow");
        Assert.Equal("拼音位置", (string?)rowElem.Attribute("Title"));
        Assert.DoesNotContain(pageCandidates.Descendants(theme + "SettingRow"), e => (string?)e.Attribute("Title") == "拼音位置");

        var host = rowElem.Descendants(wpf + "Border").Single();
        Assert.Equal("{StaticResource SegmentHostStyle}", (string?)host.Attribute("Style"));

        var radios = host.Descendants(wpf + "RadioButton").ToList();
        Assert.Equal(3, radios.Count);
        Assert.Equal(new[] { "跟随皮肤", "输入框内", "候选窗内" }, radios.Select(r => (string?)r.Attribute("Content") ?? ""));
        Assert.All(radios, r =>
        {
            Assert.Equal("{StaticResource SegmentRadioStyle}", (string?)r.Attribute("Style"));
            Assert.Equal("PreeditPosition", (string?)r.Attribute("GroupName"));
        });

        var title = (string?)rowElem.Attribute("Title") ?? "";
        var hint = (string?)rowElem.Attribute("Hint") ?? "";
        var keywords = (string?)rowElem.Attribute("Keywords") ?? "";

        RunInSta(() =>
        {
            var row = new SettingRow { Title = title, Hint = hint, Keywords = keywords };
            foreach (var query in new[] { "拼音位置", "拼音", "跟随皮肤", "输入框内", "候选窗内", "行内", "inline", "preedit", "inline_preedit", "pywz" })
                Assert.Contains(query, row.SearchText, StringComparison.Ordinal);
        });
    }
}
