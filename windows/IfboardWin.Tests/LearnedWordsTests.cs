using System.IO;
using System.Text;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class LearnedWordsTests : IDisposable
{
    private readonly string _tempDir;

    public LearnedWordsTests()
    {
        _tempDir = Path.Combine(Path.GetTempPath(), "ifb-learned-test-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(_tempDir);
    }

    public void Dispose()
    {
        try { Directory.Delete(_tempDir, recursive: true); } catch { }
    }

    [Fact]
    public void BlockFileIsRegisteredInSharedSyncAndTreatsHeaderOnlyAsEmpty()
    {
        var shared = SettingsSyncEngine.Scopes.Single(s => s.Subdir == "shared");
        Assert.Contains("ifb_learn_block.txt", shared.Files);

        var headerOnly = Encoding.UTF8.GetBytes("# comment\n\n# another\n");
        var withWord = Encoding.UTF8.GetBytes("# comment\nifboard\n");
        Assert.True(SettingsSyncEngine.IsEffectivelyEmpty("ifb_learn_block.txt", headerOnly));
        Assert.False(SettingsSyncEngine.IsEffectivelyEmpty("ifb_learn_block.txt", withWord));
    }

    [Fact]
    public void ListBlockAndClearLearnedWordsAcrossSyncSnapshots()
    {
        var dev1 = Path.Combine(_tempDir, "sync", "PC-1");
        var dev2 = Path.Combine(_tempDir, "sync", "Android-1");
        Directory.CreateDirectory(dev1);
        Directory.CreateDirectory(dev2);

        File.WriteAllText(
            Path.Combine(dev1, "ifb_learn.userdb.txt"),
            "# Rime user dictionary\n" +
            "ifboard \tIfboard\tc=5 d=1 t=1\n" +
            "weasel \tWeasel\tc=2 d=1 t=1\n" +
            "deleted \tDeleted\tc=-1 d=1 t=1\n",
            new UTF8Encoding(false));

        File.WriteAllText(
            Path.Combine(dev2, "ifb_learn.userdb.txt"),
            "# Rime user dictionary\n" +
            "ifboard \tifboard\tc=8 d=1 t=1\n" +
            "kotlin \tKotlin\tc=4 d=1 t=1\n",
            new UTF8Encoding(false));

        var list = LearnedWordsService.ListLearned(_tempDir);
        Assert.Equal(3, list.Count);
        Assert.Equal("ifboard", list[0].Word);
        Assert.Equal(8, list[0].Count);
        Assert.Equal("Kotlin", list[1].Word);
        Assert.Equal(4, list[1].Count);
        Assert.Equal("Weasel", list[2].Word);
        Assert.Equal(2, list[2].Count);

        // 单个删除（大小写不敏感）
        var added = LearnedWordsService.BlockWords(_tempDir, ["IFBOARD"]);
        Assert.Equal(1, added);
        Assert.Contains("ifboard", LearnedWordsService.ReadBlocked(_tempDir));

        var afterSingle = LearnedWordsService.ListLearned(_tempDir);
        Assert.Equal(["Kotlin", "Weasel"], afterSingle.Select(x => x.Word).ToArray());

        // 全部清除
        var cleared = LearnedWordsService.ClearAllLearned(_tempDir);
        Assert.Equal(2, cleared);
        Assert.Empty(LearnedWordsService.ListLearned(_tempDir));
        var blocked = LearnedWordsService.ReadBlocked(_tempDir);
        Assert.Contains("ifboard", blocked);
        Assert.Contains("kotlin", blocked);
        Assert.Contains("weasel", blocked);
    }
}
