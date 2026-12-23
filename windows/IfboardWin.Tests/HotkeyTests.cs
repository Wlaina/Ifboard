using System.IO;
using System.Runtime.CompilerServices;
using System.Text.Json;
using System.Text.RegularExpressions;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class HotkeyTests
{
    private static string Source(string name, [CallerFilePath] string here = "") =>
        File.ReadAllText(Path.Combine(Path.GetDirectoryName(here)!, "..", "IfboardWin", name));

    private static Chord C(string s) => Chord.Parse(s) ?? throw new ArgumentException(s);
    private static HotkeyAction A(string id) => Hotkeys.Find(id)!;

    [Theory]
    [InlineData("Alt+V")]
    [InlineData("Ctrl+Alt+Shift+F12")]
    [InlineData("Ctrl+.")]
    [InlineData("Ctrl+-")]
    [InlineData("Ctrl+=")]
    [InlineData("Ctrl+`")]
    [InlineData("Alt+小键盘5")]
    [InlineData("Alt+←")]
    [InlineData("F4")]
    public void ChordTextRoundTrips(string text) => Assert.Equal(text, C(text).ToString());

    [Theory]
    [InlineData("")]
    [InlineData("Ctrl+")]
    [InlineData("Ctrl+不存在")]
    [InlineData(null)]
    public void UnknownTextIsNoChord(string? text) => Assert.Null(Chord.Parse(text));

    [Fact]
    public void EveryKeyRoundTripsThroughBothForms()
    {
        for (var vk = 1; vk < 256; vk++)
            foreach (var shift in new[] { false, true })
            {
                var c = new Chord(true, false, shift, vk);
                if (!c.IsKnown) continue;
                Assert.Equal(c, Chord.Parse(c.ToString()));
                foreach (var name in c.RimeNames()) Assert.Equal(c, Chord.FromRime(name));
            }
    }

    [Fact]
    public void RimeNamesCoverShiftAndCapsLock()
    {
        Assert.Equal(["Control+Shift+F", "Control+Shift+f"], C("Ctrl+Shift+F").RimeNames());
        Assert.Equal(["Control+Shift+dollar", "Control+Shift+4"], C("Ctrl+Shift+4").RimeNames());
        Assert.Equal(["Control+d", "Control+D"], C("Ctrl+D").RimeNames());
        Assert.Equal(["Control+period"], C("Ctrl+.").RimeNames());
        Assert.Equal(["F4"], C("F4").RimeNames());
    }

    [Fact]
    public void DefaultsNeverClashAndPassTheirOwnRules()
    {
        var s = new AppSettings();
        var p = new RimePreferences();
        foreach (var a in Hotkeys.All)
        {
            // RimePreferences 里的默认值和清单里写的默认键必须是同一个
            if (!a.Global) Assert.Equal(a.Default, Hotkeys.GetRime(p, a.Id));
            if (Chord.Parse(a.Default) is { } c) Assert.Null(Hotkeys.Reject(a, c, s, p));
            else Assert.Equal("", a.Default);
        }
        Assert.Equal(Hotkeys.All.Count, Hotkeys.All.Select(a => a.Id).Distinct().Count());
    }

    [Fact]
    public void OldSettingsKeepAltV()
    {
        var old = JsonSerializer.Deserialize<AppSettings>("{}")!;
        Assert.Equal(C("Alt+V"), Hotkeys.Get(A(Hotkeys.Clip), old, new RimePreferences()));
    }

    [Fact]
    public void ChangedClearedAndRestoredSurviveSaving()
    {
        var s = new AppSettings();
        Hotkeys.SetGlobal(s, A(Hotkeys.Clip), C("Ctrl+Alt+Q"));
        Hotkeys.SetGlobal(s, A(Hotkeys.Transfer), null);
        s = JsonSerializer.Deserialize<AppSettings>(JsonSerializer.Serialize(s))!;
        Assert.Equal(C("Ctrl+Alt+Q"), Hotkeys.Get(A(Hotkeys.Clip), s, new()));
        Assert.Null(Hotkeys.Get(A(Hotkeys.Transfer), s, new()));

        // 恢复默认就不再留记录
        Hotkeys.SetGlobal(s, A(Hotkeys.Clip), C("Alt+V"));
        Assert.False(s.Hotkeys!.ContainsKey(Hotkeys.Clip));

        s.Hotkeys[Hotkeys.Clip] = "乱写的";
        Assert.Equal(C("Alt+V"), Hotkeys.Get(A(Hotkeys.Clip), s, new()));
    }

    [Fact]
    public void BackupKeepsHotkeys()
    {
        var s = new AppSettings();
        Hotkeys.SetGlobal(s, A(Hotkeys.Main), C("Ctrl+Alt+I"));
        var merged = BackupService.MergeRestoredSettings(new AppSettings(), BackupService.SanitizeSettingsForBackup(s));
        Assert.Equal(C("Ctrl+Alt+I"), Hotkeys.Get(A(Hotkeys.Main), merged, new()));
    }

    [Theory]
    [InlineData(Hotkeys.Clip, "V")]          // 打字会误触
    [InlineData(Hotkeys.Clip, "Shift+V")]
    [InlineData(Hotkeys.Clip, "F5")]
    [InlineData(Hotkeys.Clip, "Ctrl+C")]     // 各种软件都在用
    [InlineData(Hotkeys.Clip, "Ctrl+Space")]
    [InlineData(Hotkeys.Clip, "Alt+F4")]
    [InlineData(Hotkeys.Clip, "Alt+Shift+T")] // 已经给了传输文件
    [InlineData(Hotkeys.Clip, "Ctrl+Shift+F")] // 已经给了简繁
    [InlineData(Hotkeys.Clip, "Ctrl+Shift+3")]
    [InlineData(Hotkeys.Trad, "Alt+J")]      // 引擎收不到 Alt 组合键
    [InlineData(Hotkeys.Trad, "J")]
    [InlineData(Hotkeys.Trad, "Shift+J")]
    [InlineData(Hotkeys.Trad, "Ctrl+`")]     // 用 F4 时 Ctrl+` 也是方案选单
    [InlineData(Hotkeys.Trad, "Ctrl+.")]
    public void BadChordsAreRejected(string id, string chord) =>
        Assert.NotNull(Hotkeys.Reject(A(id), C(chord), new AppSettings(), new RimePreferences()));

    [Theory]
    [InlineData(Hotkeys.Clip, "Ctrl+Shift+V")]
    [InlineData(Hotkeys.Clip, "F13")]
    [InlineData(Hotkeys.Main, "Ctrl+Alt+I")]
    [InlineData(Hotkeys.Menu, "Ctrl+`")]
    [InlineData(Hotkeys.Full, "F9")]
    public void GoodChordsPass(string id, string chord) =>
        Assert.Null(Hotkeys.Reject(A(id), C(chord), new AppSettings(), new RimePreferences()));

    [Fact]
    public void RimeKeysReadBackExactlyAsWritten()
    {
        var p = new RimePreferences
        {
            AsciiModeKey = "Ctrl+Shift+K", AsciiPunctKey = "Ctrl+/", TraditionalKey = "", FullShapeKey = "F9",
            EmojiKey = "Ctrl+Shift+4", MenuKey = "Ctrl+Shift+;", ForgetKey = "Ctrl+D"
        };
        var back = new RimePreferences();
        RimeConfigService.ReadHotkeys(RimeConfigService.BuildDefaultCustomYaml(p), back);
        foreach (var a in Hotkeys.All.Where(a => !a.Global))
            Assert.Equal(Hotkeys.GetRime(p, a.Id), Hotkeys.GetRime(back, a.Id));

        back = new RimePreferences();
        RimeConfigService.ReadHotkeys(RimeConfigService.BuildDefaultCustomYaml(new RimePreferences { MenuKey = "" }), back);
        Assert.Equal("", back.MenuKey);
    }

    [Fact]
    public void DefaultYamlLeavesSchemaMenuAloneAndReadsOldFiles()
    {
        Assert.DoesNotContain("switcher/hotkeys", RimeConfigService.BuildDefaultCustomYaml(new RimePreferences()));
        var back = new RimePreferences();
        RimeConfigService.ReadHotkeys("""
              key_binder/bindings/+:
                - { when: always, accept: Control+space, toggle: ascii_mode }
                - { when: always, accept: Control+Shift+F, toggle: traditionalization }
                - { when: always, accept: Control+Shift+f, toggle: traditionalization }
                - { when: always, accept: Control+period, toggle: ascii_punct }
                - { when: has_menu, accept: Control+k, send: Control+Delete }
            """, back);
        Assert.Equal(("", "Ctrl+.", "Ctrl+Shift+F", "F4", "Ctrl+K"),
            (back.AsciiModeKey, back.AsciiPunctKey, back.TraditionalKey, back.MenuKey, back.ForgetKey));
    }

    [Fact]
    public void CtrlSpaceAlwaysSwitchesEvenWithEverythingOff()
    {
        var yaml = RimeConfigService.BuildDefaultCustomYaml(new RimePreferences
        {
            ShiftLeftSwitch = false, AsciiPunctKey = "", TraditionalKey = "", TabPageFlip = false,
            CommaPeriodPageFlip = false, MinusEqualPageFlip = true, BracketPageFlip = false, SemicolonQuoteSelect = false
        });
        Assert.Contains("accept: Control+space, toggle: ascii_mode", yaml);
        Assert.Contains("ascii_composer/switch_key/Shift_L: noop", yaml);
        Assert.Contains("ascii_composer/switch_key/Shift_R: noop", yaml);
        // 词库自带的按键表里 Tab 固定翻页，关掉时要写一条盖过它
        Assert.Contains("accept: Tab, send: Tab }", yaml);
        Assert.DoesNotContain("send: Page_Down", yaml);
    }

    [Theory]
    [InlineData(false, false, "commit_code")]
    [InlineData(true, false, "commit_text")]
    [InlineData(false, true, "clear")]
    [InlineData(true, true, "commit_code")]
    public void ShiftSwitchRoundTrips(bool left, bool right, string style)
    {
        var yaml = RimeConfigService.BuildDefaultCustomYaml(new RimePreferences
        {
            ShiftLeftSwitch = left, ShiftRightSwitch = right, ShiftComposing = style
        });
        var back = new RimePreferences();
        RimeConfigService.ReadShiftSwitch(yaml, back);
        Assert.Equal((left, right, style), (back.ShiftLeftSwitch, back.ShiftRightSwitch, back.ShiftComposing));
    }

    [Fact]
    public void OldShiftSettingIsKeptOnUpgrade()
    {
        // 1.6.x 打开「只用 Ctrl+Space 切换中英文」写的是整段
        var off = new RimePreferences();
        RimeConfigService.ReadShiftSwitch("patch:\n  ascii_composer:\n    good_old_caps_lock: true\n    switch_key:\n" +
            "      Caps_Lock: noop\n      Shift_L: noop\n      Shift_R: noop\n", off);
        Assert.False(off.ShiftLeftSwitch || off.ShiftRightSwitch);
        // 没动过的人保持雾凇默认：左 Shift 切换、字母上屏
        var untouched = new RimePreferences();
        RimeConfigService.ReadShiftSwitch("patch:\n  menu/page_size: 5\n", untouched);
        Assert.Equal((true, false, "commit_code"), (untouched.ShiftLeftSwitch, untouched.ShiftRightSwitch, untouched.ShiftComposing));
    }

    [Theory]
    [InlineData("\n")]
    [InlineData("\r\n")]
    public void OldCapsLockNoopIsRepairedOnUpgrade(string nl)
    {
        string Y(string caps, string head) => string.Join(nl, head, "patch:", "  ascii_composer:", "    good_old_caps_lock: true",
            "    switch_key:", "      Caps_Lock: " + caps, "      Shift_L: noop", "      Control_L: noop", "");
        const string ours = "# Generated by Ifboard Desktop";
        Assert.Equal(Y("clear", ours), RimeConfigService.FixCapsLock(Y("noop", ours)));
        Assert.Equal(Y("commit_code", ours), RimeConfigService.FixCapsLock(Y("commit_code", ours)));
        // 用户自己手写的文件不碰
        Assert.Equal(Y("noop", "# mine"), RimeConfigService.FixCapsLock(Y("noop", "# mine")));
    }

    [Fact]
    public void ImportedSchemaFollowsShiftSetting()
    {
        var dir = Directory.CreateTempSubdirectory("ifb").FullName;
        try
        {
            string P(string n) => Path.Combine(dir, n);
            File.WriteAllText(P("own.schema.yaml"), "schema:\n  schema_id: own\nascii_composer:\n  good_old_caps_lock: true\n  # 切换\n  switch_key:\n    Shift_L: commit_code\n    Shift_R: inline_ascii\n");
            File.WriteAllText(P("own.custom.yaml"), "patch:\n    \"menu/page_size\": 7\n");
            File.WriteAllText(P("own2.schema.yaml"), "schema:\r\n  schema_id: own2\r\nascii_composer:\r\n  switch_key:\r\n    Shift_L: commit_code\r\n");
            File.WriteAllText(P("plain.schema.yaml"), "schema:\n  schema_id: plain\nengine:\n  processors:\n    - ascii_composer\n");
            File.WriteAllText(P("preset.schema.yaml"), "ascii_composer:\n  import_preset: default\nkey_binder:\n  switch_key: x\n");
            var off = new RimePreferences { ShiftLeftSwitch = false, ShiftRightSwitch = false };

            Assert.True(RimeConfigService.SyncShiftIntoSchemas(off, dir));
            var own = File.ReadAllText(P("own.custom.yaml"));
            Assert.Equal("patch:\n    ascii_composer/switch_key/Shift_L: noop\n    ascii_composer/switch_key/Shift_R: noop\n    \"menu/page_size\": 7\n", own);
            Assert.StartsWith("patch:\n  ascii_composer/switch_key/Shift_L: noop\n", File.ReadAllText(P("own2.custom.yaml")));
            Assert.False(File.Exists(P("plain.custom.yaml")) || File.Exists(P("preset.custom.yaml")));
            // 再来一次不改文件，就不会每次启动都重新部署
            Assert.False(RimeConfigService.SyncShiftIntoSchemas(off, dir));
            // 改成右 Shift，只换那两行
            Assert.True(RimeConfigService.SyncShiftIntoSchemas(new RimePreferences { ShiftLeftSwitch = false, ShiftRightSwitch = true, ShiftComposing = "clear" }, dir));
            Assert.Equal(own.Replace("Shift_R: noop", "Shift_R: clear"), File.ReadAllText(P("own.custom.yaml")));
            Assert.Null(RimeConfigService.WithShift("customization:\n  a: 1\n", off));
        }
        finally { Directory.Delete(dir, true); }
    }

    [Fact]
    public void EveryActionHasExactlyOneRow()
    {
        var ids = Regex.Matches(Source("MainWindow.xaml"), "ActionId=\"([^\"]+)\"").Select(m => m.Groups[1].Value).ToList();
        Assert.Equal(Hotkeys.All.Select(a => a.Id).Order(), ids.Order());
    }

    [Fact]
    public void EveryGlobalActionDoesSomething()
    {
        var app = Source("App.Hotkeys.cs");
        foreach (var f in typeof(Hotkeys).GetFields().Where(f => f is { IsLiteral: true } && A((string)f.GetRawConstantValue()!).Global))
            Assert.Contains($"case Hotkeys.{f.Name}:", app);
    }

    [Fact]
    public void SwitchedOffFeaturesGiveTheirKeysBack()
    {
        var s = new AppSettings { ClipboardFeatureEnabled = false, SyncFeatureEnabled = false };
        foreach (var id in new[] { Hotkeys.Clip, Hotkeys.Plain, Hotkeys.Pin1, Hotkeys.Pin2, Hotkeys.Pin3, Hotkeys.Transfer, Hotkeys.Sync, Hotkeys.ClipSync })
            Assert.False(Hotkeys.Available(id, s), id);
        Assert.True(Hotkeys.Available(Hotkeys.Main, s));
    }
}
