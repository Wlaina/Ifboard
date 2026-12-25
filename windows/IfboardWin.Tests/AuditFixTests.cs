using System.IO;
using System.Text;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;
using static IfboardWin.Services.SettingsSyncEngine;

namespace IfboardWin.Tests;

/// <summary>1.6.0 审查里修过的问题，防止再犯</summary>
public class AuditFixTests
{
    private static byte[] U(string s) => new UTF8Encoding(false).GetBytes(s);
    private static LocalSyncRecord Rec(byte[] b) => new(Sha256Hex(b), 1, 1);
    private const string F = LearnLua.BlockFile;

    private static readonly byte[] Words = U(LearnLua.BlockHeader + "foo\nbar\n");
    private static readonly byte[] Cleared = U(LearnLua.BlockHeader + LearnLua.ClearedMark + "\n");
    private static readonly byte[] Fresh = U(LearnLua.BlockHeader);

    [Fact]
    public void ClearedListIsSentInsteadOfPullingOldWordsBack()
    {
        Assert.Equal(SyncDecision.UploadConflict, Decide(F, Cleared, 5, Words, 1, Rec(Words)));
        Assert.Equal(SyncDecision.DownloadWithBackup, Decide(F, Words, 1, Cleared, 5, Rec(Words)));
    }

    [Fact]
    public void FreshInstallStillPullsFromCloud()
    {
        Assert.Equal(SyncDecision.Download, Decide(F, Fresh, 9, Words, 1, null));
        Assert.Equal(SyncDecision.Download, Decide(F, Fresh, 9, Words, 1, Rec(Words)));
        // 没同步过的设备即使写着已清空，也不能清掉云端
        Assert.Equal(SyncDecision.Download, Decide(F, Cleared, 9, Words, 1, null));
    }

    [Fact]
    public void ClearingHereKeepsWordsAddedElsewhere()
    {
        var remote = U(LearnLua.BlockHeader + "foo\nbar\nnew\n");
        Assert.True(ShouldMerge(F, Cleared, remote, Rec(Words)));
        var merged = CompletionsService.Merge(Encoding.UTF8.GetString(Words), Encoding.UTF8.GetString(Cleared), Encoding.UTF8.GetString(remote));
        Assert.Equal(["new"], LearnedWordsService.ParseBlocked(merged));
        Assert.DoesNotContain(LearnLua.ClearedMark, merged);
        Assert.False(ShouldMerge(F, Fresh, remote, Rec(Words)));
    }

    [Fact]
    public void OldHeadersAreUnifiedWhenMerging()
    {
        const string old = "# Ifboard 已屏蔽的自学习词（电脑与安卓共用，随设置同步）\n# 每行一个词（不区分大小写），列入后不再补全，也不会再重新学习。\na\n";
        const string android = "# Ifboard 已屏蔽的自学习词（安卓与电脑共用，随设置同步）\n# 每行一个词（不区分大小写），列入后不再补全，也不会再重新学习。\nb\n";
        Assert.Equal(LearnLua.BlockHeader + "a\nb\n", CompletionsService.Merge(null, old, android));
    }

    [Fact]
    public void BomOnlyLineDoesNotBreakMerge()
    {
        Assert.Equal("a\nb\n", CompletionsService.Merge(null, "a\n", "b\n\uFEFF\n"));
    }

    [Fact]
    public void RestoringLastForgottenWordLeavesClearedMark()
    {
        var dir = Directory.CreateTempSubdirectory("ifb_audit").FullName;
        try
        {
            LearnedWordsService.BlockWords(dir, ["小时"]);
            Assert.False(IsCleared(F, File.ReadAllBytes(Path.Combine(dir, F))));
            LearnedWordsService.UnblockWord(dir, "小时");
            Assert.True(IsCleared(F, File.ReadAllBytes(Path.Combine(dir, F))));
            LearnedWordsService.BlockWords(dir, ["时机"]);
            Assert.DoesNotContain(LearnLua.ClearedMark, File.ReadAllText(Path.Combine(dir, F)));
        }
        finally { Directory.Delete(dir, true); }
    }

    [Fact]
    public void DeletingLastCompletionMarksCleared()
    {
        var dir = Directory.CreateTempSubdirectory("ifb_audit").FullName;
        try
        {
            CompletionsService.ApplyEdit(LearnLua.CompletionsHeader, [], dir);
            Assert.False(IsCleared(LearnLua.CompletionsFile, File.ReadAllBytes(CompletionsService.FilePath(dir))));
            var text = CompletionsService.ApplyEdit(LearnLua.CompletionsHeader, [new("someone@example.com", "mail")], dir);
            CompletionsService.ApplyEdit(text, [], dir);
            Assert.True(IsCleared(LearnLua.CompletionsFile, File.ReadAllBytes(CompletionsService.FilePath(dir))));
            Assert.Empty(CompletionsService.Load(dir));
        }
        finally { Directory.Delete(dir, true); }
    }

    private sealed class FlakyStore(Dictionary<string, byte[]> files, string failOn) : IRemoteStore
    {
        public Task EnsureDirAsync(string p, CancellationToken ct) => Task.CompletedTask;
        public Task<RemoteBlob?> GetWithMetaAsync(string p, CancellationToken ct) =>
            p.EndsWith(failOn, StringComparison.Ordinal) ? throw new IOException("断网")
                : Task.FromResult(files.TryGetValue(p, out var b) ? new RemoteBlob(b, 1) : null);
        public Task PutAsync(string p, byte[] b, string t, CancellationToken ct) { files[p] = b; return Task.CompletedTask; }
        public Task<IReadOnlyList<string>> ListNamesAsync(string p, CancellationToken ct) => Task.FromResult<IReadOnlyList<string>>([]);
        public Task<IReadOnlyList<string>> ListDirsAsync(string p, CancellationToken ct) => Task.FromResult<IReadOnlyList<string>>([]);
        public Task DeleteAsync(string p, CancellationToken ct) => Task.CompletedTask;
    }

    [Fact]
    public async Task ProgressIsSavedWhenNetworkDropsHalfway()
    {
        var dir = Directory.CreateTempSubdirectory("ifb_audit").FullName;
        try
        {
            var state = Path.Combine(dir, "state.json");
            File.WriteAllText(Path.Combine(dir, "default.custom.yaml"), "patch:\n  menu/page_size: 7\n");
            await Assert.ThrowsAsync<IOException>(() => SyncAllAsync(dir, state, new FlakyStore([], "rime_ice.custom.yaml"), "PC"));
            Assert.True(LoadState(state).ContainsKey("windows/default.custom.yaml"));
        }
        finally { Directory.Delete(dir, true); }
    }

    [Theory]
    [InlineData("\"D:\\\\RimeSync\"", @"D:\RimeSync")]
    [InlineData("'D:\\RimeSync' # 说明", @"D:\RimeSync")]
    [InlineData("D:\\C#\\sync", @"D:\C#\sync")]
    [InlineData("D:/a b # 说明", "D:/a b")]
    [InlineData("'it''s'", "it's")]
    public void YamlValuesAreUnquoted(string raw, string expected) => Assert.Equal(expected, Paths.UnquoteYaml(raw));

    [Fact]
    public void RelativeSyncDirStartsFromRimeFolder()
    {
        Assert.Equal(@"C:\Users\x\Rime\sync", Paths.ResolveSyncDir("sync", @"C:\Users\x\Rime"));
        Assert.Equal(@"D:\s", Paths.ResolveSyncDir(@"D:\s", @"C:\Users\x\Rime"));
    }

    [Fact]
    public void EngineNextToAppWinsAndIncompleteFoldersAreSkipped()
    {
        var root = Directory.CreateTempSubdirectory("ifb_engine").FullName;
        try
        {
            string Make(string name, params string[] files)
            {
                var dir = Directory.CreateDirectory(Path.Combine(root, name)).FullName;
                foreach (var f in files) File.WriteAllText(Path.Combine(dir, f), "");
                return dir;
            }
            var installed = Make("installed", "IfboardEngine.exe", "IfboardDeployer.exe");
            var broken = Make("broken", "IfboardEngine.exe");
            var app = Make("app");

            // 编译目录里没有 engine：用已安装的；缺文件的那份不算
            Assert.Equal(installed, Paths.FindEngineDir(app, [broken, installed]));
            Assert.Null(Paths.FindEngineDir(app, [broken]));
            // 正式安装：旁边的 engine 优先
            var own = Make(Path.Combine("app", "engine"), "IfboardEngine.exe", "IfboardDeployer.exe");
            Assert.Equal(own, Paths.FindEngineDir(app, [installed]));
        }
        finally { Directory.Delete(root, true); }
    }

    /// <summary>安装脚本、安装包和引擎里写着同一组名字，改了一处忘了另一处就会装不上</summary>
    [Fact]
    public void InstallerNamesMatchTheApp()
    {
        var windows = AppContext.BaseDirectory;
        while (!File.Exists(Path.Combine(windows, "installer", "IfboardSetup.iss"))) windows = Path.GetDirectoryName(windows)!;
        var iss = File.ReadAllText(Path.Combine(windows, "installer", "IfboardSetup.iss"));
        var post = File.ReadAllText(Path.Combine(windows, "scripts", "post-install.ps1"));

        Assert.Contains($"#define MyAppVersion \"{Paths.AppVersion}\"", iss);
        Assert.Contains($"distribution_version: {Paths.AppVersion}", post);
        // 对已有的注册表项用 New-Item -Force 会清空整项：1.6.3 及以前每次安装都把别的软件的开机启动抹掉
        Assert.DoesNotMatch(@"New-Item[^\r\n]*(\$runKey|HK(CU|LM):)[^\r\n]*-Force", post);
        foreach (var text in new[] { iss, post })
        {
            Assert.Contains(Paths.EngineProcess + ".exe", text);
            Assert.Contains(Paths.DeployerProcess + ".exe", text);
            Assert.Contains("{60352C7F-29FB-5003-8B8D-8FDC8636120F}", text);
        }
        Assert.DoesNotContain("weasel-0.17.4", iss);
    }

    [Fact]
    public async Task ForeignBackupIsRejectedBeforeTouchingAnything()
    {
        var dir = Directory.CreateTempSubdirectory("ifb_audit").FullName;
        try
        {
            using var ms = new MemoryStream();
            using (var zip = new System.IO.Compression.ZipArchive(ms, System.IO.Compression.ZipArchiveMode.Create, true))
            using (var w = new StreamWriter(zip.CreateEntry("external/data/rime/x.txt").Open())) w.Write("x");
            var saved = false;
            await Assert.ThrowsAsync<InvalidOperationException>(() => BackupService.ImportBackupZipBytesAsync(
                ms.ToArray(), Path.Combine(dir, "rime"), Path.Combine(dir, "data"), null, new AppSettings(), _ => saved = true));
            Assert.False(saved);
        }
        finally { Directory.Delete(dir, true); }
    }

    [Fact]
    public void TransferAloneKeepsConnectionButNotClipSync()
    {
        // 没配对时两者都不需要连接
        var s = new AppSettings { SyncFeatureEnabled = true, FileTransferEnabled = true, ClipboardSyncEnabled = false, ClipPairProtected = null };
        Assert.False(Features.ConnectionNeeded(s));
        s.ClipPairProtected = Convert.ToBase64String(System.Security.Cryptography.ProtectedData.Protect(
            new byte[32], null, System.Security.Cryptography.DataProtectionScope.CurrentUser));
        if (!ClipboardSyncService.IsPairedIn(s)) return; // 密文格式以后变了就由配对测试覆盖
        Assert.True(Features.ConnectionNeeded(s));
        Assert.False(Features.ClipSyncActive(s));
        s.FileTransferEnabled = false;
        Assert.False(Features.ConnectionNeeded(s));
    }

    [Fact]
    public void DefaultCustomYamlCarriesNewKeyOptions()
    {
        var on = RimeConfigService.BuildDefaultCustomYaml(new RimePreferences
        {
            SemicolonQuoteSelect = true, BracketPageFlip = true, MinusEqualPageFlip = false, CommaPeriodPageFlip = true, ForgetKey = "Ctrl+D"
        });
        Assert.Contains("semicolon", on);
        Assert.Contains("bracketleft", on);
        Assert.Contains("accept: minus, send: minus", on); // 原样送回 = 取消雾凇自带的翻页
        Assert.Contains("Control+d", on);
        Assert.DoesNotContain("Control+d", RimeConfigService.BuildDefaultCustomYaml(new RimePreferences()));
        Assert.Contains("ifboard/expand_candidates: true", RimeConfigService.BuildDefaultCustomYaml(new RimePreferences()));
        Assert.Contains("ifboard/expand_candidates: false",
            RimeConfigService.BuildDefaultCustomYaml(new RimePreferences { ExpandCandidates = false }));
    }

    [Theory]
    [InlineData("\n")]
    [InlineData("\r\n")]
    public void BopomofoShowsOneScriptOnly(string nl)
    {
        var dir = Directory.CreateTempSubdirectory("ifb").FullName;
        try
        {
            Assert.False(RimeConfigService.QuietBopomofo(dir));
            var file = Path.Combine(dir, "bopomofo.schema.yaml");
            File.WriteAllText(file, "reverse_lookup:\n  tips: all\n\nzh_hans:\n  option_name: zh_hans\n  tips: all\n  x: 1\n\nzh_hant_hk:\n  tips: none\n".Replace("\n", nl));
            Assert.True(RimeConfigService.QuietBopomofo(dir));
            Assert.Equal("reverse_lookup:\n  tips: all\n\nzh_hans:\n  option_name: zh_hans\n  tips: none\n  x: 1\n\nzh_hant_hk:\n  tips: none\n".Replace("\n", nl), File.ReadAllText(file));
            Assert.False(RimeConfigService.QuietBopomofo(dir));
        }
        finally { Directory.Delete(dir, true); }
    }

    /// 关学习库之前必须先回收查询游标，否则打字途中同步会让整个输入法闪退
    [Fact]
    public void LearnDbReleasesCursorsBeforeClosing()
    {
        var body = LearnLua.Source[LearnLua.Source.IndexOf("local function close_db()", StringComparison.Ordinal)..];
        var gc = body.IndexOf("collectgarbage()", StringComparison.Ordinal);
        Assert.InRange(gc, 0, body.IndexOf("M.db:close()", StringComparison.Ordinal));
    }
}
