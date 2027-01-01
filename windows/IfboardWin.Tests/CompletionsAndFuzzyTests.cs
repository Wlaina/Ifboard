using System.IO;
using System.Text;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class CompletionsAndFuzzyTests
{
    [Fact]
    public void CompletionsParseSerializeAndImportPreserveFormat()
    {
        const string sample = """
        # comment line
        alice@example.com
        gm = alice.work@gmail.com
        addr	北京市朝阳区测试路 1 号
        """;

        var list = CompletionsService.Parse(sample);
        Assert.Equal(3, list.Count);
        Assert.Null(list[0].Trigger);
        Assert.Equal("alice@example.com", list[0].Value);
        Assert.Equal("gm", list[1].Trigger);
        Assert.Equal("alice.work@gmail.com", list[1].Value);
        Assert.Equal("addr", list[2].Trigger);
        Assert.Equal("北京市朝阳区测试路 1 号", list[2].Value);

        var serialized = CompletionsService.Serialize(list);
        Assert.Contains("alice@example.com\n", serialized);
        Assert.Contains("gm = alice.work@gmail.com\n", serialized);
        Assert.Contains("addr = 北京市朝阳区测试路 1 号\n", serialized);

        // 批量导入去重与跳过无效行
        var (merged, stats) = CompletionsService.MergeImport(list, "gm = alice.work@gmail.com\nwx = my_wechat_id\n中文无触发\n");
        Assert.Equal(1, stats.Added);
        Assert.Equal(1, stats.SkippedDuplicates);
        Assert.Equal(1, stats.SkippedInvalid);
        Assert.Equal(4, merged.Count);
    }

    [Fact]
    public void CompletionsValidationCatchesBadInputsAndWarnsOnSharedTrigger()
    {
        var existing = new List<CompletionsService.Entry>
        {
            new("a@example.com", "gm")
        };

        Assert.False(CompletionsService.Validate("", null).IsValid);
        Assert.False(CompletionsService.Validate("测试中文", null).IsValid); // 中文必须有触发字母
        Assert.False(CompletionsService.Validate("abc", null).IsValid);       // 长度 ≤ 4 无触发字母无效
        Assert.False(CompletionsService.Validate("测试中文", "a").IsValid);    // 触发字母 < 2 位
        Assert.False(CompletionsService.Validate("测试中文", "1abc").IsValid); // 非字母开头
        Assert.False(CompletionsService.Validate("a@example.com", "gm", existing).IsValid); // 完全重复

        var shared = CompletionsService.Validate("b@example.com", "gm", existing);
        Assert.True(shared.IsValid);
        Assert.NotNull(shared.Warning);

        var direct = CompletionsService.Validate("someone@example.com", "", existing);
        Assert.True(direct.IsValid);
        Assert.Contains("some", direct.PreviewText);
    }

    [Fact]
    public void AllElevenFuzzyPinyinGroupsRoundTripInRimeIceAndDoublePinyin()
    {
        var prefs = new RimePreferences
        {
            FuzzyZZh = true,
            FuzzyCCh = false,
            FuzzySSh = true,
            FuzzyNL = true,
            FuzzyFH = true,
            FuzzyRL = true,
            FuzzyAnAng = true,
            FuzzyEnEng = true,
            FuzzyInIng = true,
            FuzzyIanIang = true,
            FuzzyUanUang = true
        };

        var iceYaml = RimeConfigService.BuildRimeIceCustomYaml(prefs);
        Assert.Contains("derive/^zh/z/", iceYaml);
        Assert.DoesNotContain("derive/^ch/c/", iceYaml);
        Assert.Contains("derive/^sh/s/", iceYaml);
        Assert.Contains("derive/^l/n/", iceYaml);
        Assert.Contains("derive/^f/h/", iceYaml);
        Assert.Contains("derive/^l/r/", iceYaml);
        Assert.Contains("derive/(^|[^iu])ang$/$1an/", iceYaml);
        Assert.Contains("derive/eng$/en/", iceYaml);
        Assert.Contains("derive/ing$/in/", iceYaml);
        Assert.Contains("derive/iang$/ian/", iceYaml);
        Assert.Contains("derive/^([gkhzcs]h?)uang$/$1uan/", iceYaml);

        var parsedIce = new RimePreferences();
        RimeConfigService.ParseFuzzyPinyinIntoPrefs(iceYaml, parsedIce);
        Assert.True(parsedIce.FuzzyZZh);
        Assert.False(parsedIce.FuzzyCCh);
        Assert.True(parsedIce.FuzzySSh);
        Assert.True(parsedIce.FuzzyNL);
        Assert.True(parsedIce.FuzzyFH);
        Assert.True(parsedIce.FuzzyRL);
        Assert.True(parsedIce.FuzzyAnAng);
        Assert.True(parsedIce.FuzzyEnEng);
        Assert.True(parsedIce.FuzzyInIng);
        Assert.True(parsedIce.FuzzyIanIang);
        Assert.True(parsedIce.FuzzyUanUang);

        // 双拼 @before 写法同样往返一致
        var dpYaml = RimeConfigService.BuildDoublePinyinCustomYaml(prefs);
        var parsedDp = new RimePreferences();
        RimeConfigService.ParseFuzzyPinyinIntoPrefs(dpYaml, parsedDp);
        Assert.True(parsedDp.FuzzyZZh);
        Assert.False(parsedDp.FuzzyCCh);
        Assert.True(parsedDp.FuzzyUanUang);
    }

    [Fact]
    public void LegacyThreeSwitchFuzzyFormatAndLegacyAnAngAreRecognizedAndCommentsIgnored()
    {
        const string legacyYaml = """
        patch:
          speller/algebra/+:
            # - derive/^f/h/
            - derive/^([zcs])h/$1/
            - derive/^([zcs])([^h])/$1h$2/
            - derive/ang$/an/
            - derive/eng$/en/
        """;

        var prefs = new RimePreferences();
        RimeConfigService.ParseFuzzyPinyinIntoPrefs(legacyYaml, prefs);

        Assert.True(prefs.FuzzyZZh);
        Assert.True(prefs.FuzzyCCh);
        Assert.True(prefs.FuzzySSh);
        Assert.True(prefs.FuzzyZhChSh);
        Assert.True(prefs.FuzzyAnAng);
        Assert.True(prefs.FuzzyEnEng);
        Assert.False(prefs.FuzzyFH);       // 注释行不能误认
        Assert.False(prefs.FuzzyInIng);
        Assert.False(prefs.FuzzyIanIang);  // legacy ang$/an 不能串扰 ian/iang
        Assert.False(prefs.FuzzyUanUang);  // legacy ang$/an 不能串扰 uan/uang
        Assert.False(prefs.FuzzyPreferOriginal); // 旧配置未显式开启原音优先时默认关闭
    }

    [Fact]
    public void WindowsUiContainsNoTouchOnlyFeaturesOrNetdiskLabel()
    {
        // 从测试 bin 目录向上定位 MainWindow.xaml 做静态防回归检查
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        string? mainXamlPath = null;
        while (dir != null)
        {
            var candidate = Path.Combine(dir.FullName, "IfboardWin", "MainWindow.xaml");
            if (File.Exists(candidate)) { mainXamlPath = candidate; break; }
            dir = dir.Parent;
        }
        if (mainXamlPath == null) return;

        var xaml = File.ReadAllText(mainXamlPath, Encoding.UTF8);
        string[] forbidden = ["滑行输入", "按键下滑", "误触纠正", "长按空格", "分体键盘", "键盘高度", "九键", "14 键", "14键", "磁贴", "网盘"];
        foreach (var word in forbidden)
            Assert.DoesNotContain(word, xaml);
    }

    [Fact]
    public void MergeKeepsBothSidesEdits()
    {
        var merged = CompletionsService.Merge(
            "# 说明\nmail = a@x.com\nhello world one\nold = gone\n",
            "# 说明\nmail = b@x.com\nhello world one\nold = gone\nnew1 = mine\n",
            "# 说明\nmail = a@x.com\nold = gone\nnew2 = cloud\n");
        Assert.Equal("# 说明\nmail = b@x.com\nold = gone\nnew1 = mine\nnew2 = cloud\n", merged);
        Assert.Equal("a = 1\nb = 2\n", CompletionsService.Merge(null, "a = 1\n", "b = 2\n"));
    }

    [Fact]
    public void EditingWhileCloudAddsAWordKeepsBothAndTheComments()
    {
        var dir = Directory.CreateTempSubdirectory("ifb-comp").FullName;
        try
        {
            var path = CompletionsService.FilePath(dir);
            File.WriteAllText(path, "# 我的备注\nmail = a@x.com\n");
            var text = CompletionsService.ReadText(dir);
            var list = CompletionsService.Parse(text);
            File.AppendAllText(path, "cloud = 云端加的\n");
            list.Add(new CompletionsService.Entry("本机加的", "local"));
            var merged = CompletionsService.ApplyEdit(text, list, dir);
            Assert.Equal("# 我的备注\nmail = a@x.com\nlocal = 本机加的\ncloud = 云端加的\n", merged);
            Assert.Equal(merged, File.ReadAllText(path));
        }
        finally { Directory.Delete(dir, true); }
    }

    [Fact]
    public void MultilineEntries_RoundTripWithLineSeparatorAndValidateTrigger()
    {
        var entries = new List<CompletionsService.Entry>
        {
            new("北京市朝阳区\r\n测试路 1 号\r收件人：张三", "addr"),
            new("第一行\n\n第三行", "sig"),
            new("alice@example.com", null)
        };

        var serialized = CompletionsService.Serialize(entries, header: "");
        // 文件仍然一行一条，内容换行存成 U+2028，不写成字面量 \n
        var rawLines = serialized.TrimEnd('\n').Split('\n');
        Assert.Equal(3, rawLines.Length);
        Assert.Equal("addr = 北京市朝阳区\u2028测试路 1 号\u2028收件人：张三", rawLines[0]);
        Assert.Equal("sig = 第一行\u2028\u2028第三行", rawLines[1]);
        Assert.Equal("alice@example.com", rawLines[2]);
        Assert.DoesNotContain("\\n", serialized);

        var parsed = CompletionsService.Parse(serialized);
        Assert.Equal(3, parsed.Count);
        Assert.Equal("北京市朝阳区\n测试路 1 号\n收件人：张三", parsed[0].Value);
        Assert.Equal("addr", parsed[0].Trigger);
        Assert.Equal("第一行\n\n第三行", parsed[1].Value);
        Assert.Equal("sig", parsed[1].Trigger);
        Assert.Equal("alice@example.com", parsed[2].Value);
        Assert.Null(parsed[2].Trigger);

        // 列表单行展示把换行显示成「 ⏎ 」
        Assert.Equal("第一行 ⏎ 第二行", CompletionsService.FormatSingleLine("第一行\r\n第二行"));

        // 多行必须填触发字母；有触发字母合法；Tab 仍不允许
        var noTrigger = CompletionsService.Validate("hello world\nsecond line", "");
        Assert.False(noTrigger.IsValid);
        Assert.Equal("多行内容需设置触发字母", noTrigger.Error);

        var withTrigger = CompletionsService.Validate("hello world\r\nsecond line", "hw");
        Assert.True(withTrigger.IsValid);

        var withTab = CompletionsService.Validate("a\tb\nc", "ab");
        Assert.False(withTab.IsValid);
    }

    [Fact]
    public void Merge_PreservesMultilineEntriesWithoutLossOrDuplicates()
    {
        const string baseText = "# 说明\naddr = 第一行\u2028第二行\n";
        const string mine = "# 说明\naddr = 第一行\u2028第二行\nsig = 祝好\u2028张三\n";
        const string current = "# 说明\naddr\t第一行\u2028第二行\nbank = 户名\u2028卡号\nsig = 祝好\u2028张三\n";

        var merged = CompletionsService.Merge(baseText, mine, current);
        var entries = CompletionsService.Parse(merged);

        Assert.Equal(3, entries.Count);
        Assert.Equal(("addr", "第一行\n第二行"), (entries[0].Trigger, entries[0].Value));
        Assert.Equal(("sig", "祝好\n张三"), (entries[1].Trigger, entries[1].Value));
        Assert.Equal(("bank", "户名\n卡号"), (entries[2].Trigger, entries[2].Value));

        // 无基线合并时两边都有同一条多行条目也不会重复
        var noBase = CompletionsService.Merge(null, "sig = 祝好\u2028张三\n", "sig = 祝好\u2028张三\n");
        Assert.Single(CompletionsService.Parse(noBase));
    }

    [Fact]
    public void ReorderPureFunctions_KeepCommentsAndBlanksInPlace()
    {
        var list = new List<CompletionsService.Entry>
        {
            new("a@x.com", "a"),
            new("b@x.com", "b"),
            new("c@x.com", "c")
        };

        var movedUp = CompletionsService.MoveEntry(list, 2, 0);
        Assert.Equal(["c", "a", "b"], movedUp.Select(e => e.Trigger));
        Assert.Equal(["a", "b", "c"], list.Select(e => e.Trigger)); // 原列表不被修改
        Assert.Equal(["a", "b", "c"], CompletionsService.MoveEntry(list, -1, 1).Select(e => e.Trigger));

        // 拖放目标槽位换算
        Assert.Equal(1, CompletionsService.ResolveDropTargetIndex(0, 2, 4));
        Assert.Equal(2, CompletionsService.ResolveDropTargetIndex(0, 3, 4));
        Assert.Equal(1, CompletionsService.ResolveDropTargetIndex(3, 1, 4));
        Assert.Equal(1, CompletionsService.ResolveDropTargetIndex(1, 2, 4)); // 紧挨着自己的下方不算移动

        // 注释行、空行留在原行号，多行条目与 Tab 分隔原样保留
        const string text = "# 头部说明\n\na = 第一条\n# 中间分组\nb\t第二行一\u2028第二行二\nc = 第三条\n# 尾部备注\n";
        var reordered = CompletionsService.ReorderText(text, 2, 0);
        const string expected = "# 头部说明\n\nc = 第三条\n# 中间分组\na = 第一条\nb\t第二行一\u2028第二行二\n# 尾部备注\n";
        Assert.Equal(expected, reordered);

        // 越界或原地移动原样返回
        Assert.Equal(text, CompletionsService.ReorderText(text, 1, 1));
        Assert.Equal(text, CompletionsService.ReorderText(text, 0, 99));
    }

    [Fact]
    public void ApplyReorder_PersistsOrderAndMergesCloudAdditions()
    {
        var dir = Directory.CreateTempSubdirectory("ifb-reorder").FullName;
        try
        {
            var path = CompletionsService.FilePath(dir);
            const string initial = "# 头部\na = 一\n# 中间\nb = 二\nc = 三\n";
            File.WriteAllText(path, initial);
            var baseText = CompletionsService.ReadText(dir);

            // 模拟打开窗口期间云端同步下来一条新常用语
            File.AppendAllText(path, "cloud = 云端\u2028新条\n");

            var merged = CompletionsService.ApplyReorder(baseText, 2, 0, dir);
            Assert.Equal("# 头部\nc = 三\n# 中间\na = 一\nb = 二\ncloud = 云端\u2028新条\n", merged);
            Assert.Equal(merged, File.ReadAllText(path));
        }
        finally { Directory.Delete(dir, true); }
    }

    [Fact]
    public void Merge_KeepsTheOrderOfWhoeverReordered()
    {
        const string was = "aa = 1\nbb = 2\ncc = 3\n";
        const string reordered = "cc = 3\naa = 1\nbb = 2\n";
        const string added = was + "dd = 4\n";
        string[] Values(string text) => CompletionsService.Parse(text).Select(e => e.Value).ToArray();
        Assert.Equal(["3", "1", "2", "4"], Values(CompletionsService.Merge(was, reordered, added)));
        Assert.Equal(["3", "1", "2", "4"], Values(CompletionsService.Merge(was, added, reordered)));
    }
}
