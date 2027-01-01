using System.IO;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class ImportedDictBackupTests
{
    private sealed class MemRemoteStore : SettingsSyncEngine.IRemoteStore
    {
        public Dictionary<string, byte[]> Files { get; } = new(StringComparer.OrdinalIgnoreCase);

        public Task EnsureDirAsync(string relPath, CancellationToken ct) => Task.CompletedTask;

        public Task<SettingsSyncEngine.RemoteBlob?> GetWithMetaAsync(string relPath, CancellationToken ct) =>
            Task.FromResult(Files.TryGetValue(relPath, out var bytes)
                ? new SettingsSyncEngine.RemoteBlob(bytes, 1L)
                : null);

        public Task PutAsync(string relPath, byte[] bytes, string contentType, CancellationToken ct)
        {
            Files[relPath] = bytes.ToArray();
            return Task.CompletedTask;
        }

        public Task<IReadOnlyList<string>> ListNamesAsync(string relPath, CancellationToken ct)
        {
            var prefix = string.IsNullOrEmpty(relPath) ? "" : relPath.Trim('/') + "/";
            var names = Files.Keys
                .Where(k => k.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
                .Select(k => k[prefix.Length..])
                .Where(rest => !rest.Contains('/'))
                .ToList();
            return Task.FromResult<IReadOnlyList<string>>(names);
        }

        public Task<IReadOnlyList<string>> ListDirsAsync(string relPath, CancellationToken ct) =>
            Task.FromResult<IReadOnlyList<string>>([]);

        public Task DeleteAsync(string relPath, CancellationToken ct)
        {
            Files.Remove(relPath);
            return Task.CompletedTask;
        }
    }

    private static byte[] BuildZip(params (string Name, string? Content)[] entries)
    {
        using var ms = new MemoryStream();
        using (var zip = new ZipArchive(ms, ZipArchiveMode.Create, leaveOpen: true))
        {
            foreach (var (name, content) in entries)
            {
                var entry = zip.CreateEntry(name, CompressionLevel.Optimal);
                if (content == null) continue;
                using var s = entry.Open();
                var bytes = new UTF8Encoding(false).GetBytes(content);
                s.Write(bytes, 0, bytes.Length);
            }
        }
        return ms.ToArray();
    }

    private static bool ContainsUtf8(byte[] haystack, string needle) =>
        needle.Length > 0 && haystack.AsSpan().IndexOf(Encoding.UTF8.GetBytes(needle)) >= 0;

    [Fact]
    public void SwitchDefaultsToOffAndIsLocalOnlyAcrossBackupAndRestore()
    {
        Assert.False(BackupService.DefaultBackupImportedDicts);
        Assert.False(new AppSettings().BackupImportedDicts);

        // 旧版 settings.json 不含 BackupImportedDicts 字段时反序列化默认关闭
        var fromLegacyJson = JsonSerializer.Deserialize<AppSettings>("{\"FontPoint\":14}")!;
        Assert.False(fromLegacyJson.BackupImportedDicts);

        // 脱敏导出不携带本机词库备份开关
        var sanitized = BackupService.SanitizeSettingsForBackup(new AppSettings { FontPoint = 16, BackupImportedDicts = true });
        Assert.Equal(16, sanitized.FontPoint);
        Assert.False(sanitized.BackupImportedDicts);

        // 恢复时严格保留本机开关，不被备份覆盖
        var mergedKeepOn = BackupService.MergeRestoredSettings(
            new AppSettings { BackupImportedDicts = true },
            new AppSettings { FontPoint = 18, BackupImportedDicts = false });
        Assert.True(mergedKeepOn.BackupImportedDicts);
        Assert.Equal(18, mergedKeepOn.FontPoint);

        var mergedKeepOff = BackupService.MergeRestoredSettings(
            new AppSettings { BackupImportedDicts = false },
            new AppSettings { FontPoint = 18, BackupImportedDicts = true });
        Assert.False(mergedKeepOff.BackupImportedDicts);
    }

    [Fact]
    public async Task DisabledSwitchNeverLeaksSourcesDerivedFilesOrSyncHistoryCopies()
    {
        var root = Directory.CreateTempSubdirectory("ifb-dict-noleak-").FullName;
        try
        {
            var rime = Directory.CreateDirectory(Path.Combine(root, "rime")).FullName;
            var dicts = Directory.CreateDirectory(Path.Combine(root, "data", "dicts")).FullName;
            var sync = Path.Combine(rime, "sync");
            var ownSync = Directory.CreateDirectory(Path.Combine(sync, "dev-A")).FullName;
            var otherSync = Directory.CreateDirectory(Path.Combine(sync, "dev-Old")).FullName;
            Directory.CreateDirectory(Path.Combine(rime, "build"));

            // 常规配置与正常用户词频快照（必须照常保留）
            File.WriteAllText(Path.Combine(rime, "default.custom.yaml"), "patch:\n  menu/page_size: 7\n");
            File.WriteAllText(Path.Combine(rime, "rime_ice.custom.yaml"), "patch:\n  translator/enable_correction: false\n");
            File.WriteAllText(Path.Combine(rime, "custom_phrase.txt"), "常用短语\tcydy\t1\n");
            File.WriteAllText(Path.Combine(rime, LearnLua.CompletionsFile), "mail = alice@example.com\n");
            File.WriteAllText(Path.Combine(rime, LearnLua.BlockFile), "blockedword\n");
            File.WriteAllText(Path.Combine(ownSync, "rime_ice.userdb.txt"), "ni hao\t你好\tc=5 d=1 t=1\n");
            File.WriteAllText(Path.Combine(ownSync, "ifb_learn.userdb.txt"), "ifboard\tifboard\tc=3 d=1 t=1\n");

            // 1) 手动导入词库源文件与临时文件
            const string secretWord1 = "机密医学词条ALPHA";
            const string secretWord2 = "机密停用词条BETA";
            const string secretCode = "机密形码词条GAMMA";
            File.WriteAllText(Path.Combine(dicts, "医学私库.txt"), $"{secretWord1}\tji mi\n");
            File.WriteAllText(Path.Combine(dicts, "停用私库.txt.off"), $"{secretWord2}\tji mi\n");
            File.WriteAllText(Path.Combine(dicts, "私密码表.codes"), $"zzzz\t{secretCode}\n");
            File.WriteAllText(Path.Combine(dicts, "停用码表.codes.off"), "yyyy\t机密停用码\n");
            File.WriteAllText(Path.Combine(dicts, "code_place"), "second");
            File.WriteAllText(Path.Combine(dicts, "半成品.txt.part"), "机密半成品");

            // 2) Rime 派生文件、派生临时文件及自定义补丁
            File.WriteAllText(Path.Combine(rime, "ifb_user.dict.yaml"), $"---\nname: ifb_user\n...\n{secretWord1}\tji mi\t1000\n");
            File.WriteAllText(Path.Combine(rime, "ifb_user.dict.yaml.part"), $"partial-{secretWord1}");
            File.WriteAllText(Path.Combine(rime, "ifb_codes.txt"), $"#\tsecond\nzzzz\t1\t{secretCode}\n");
            File.WriteAllText(Path.Combine(rime, "ifb_codes.txt.part"), $"partial-{secretCode}");
            File.WriteAllText(Path.Combine(rime, "ifb_user.custom.yaml"), $"patch:\n  # {secretWord1}\n");
            File.WriteAllBytes(Path.Combine(rime, "build", "ifb_user.table.bin"), Encoding.UTF8.GetBytes(secretWord1));

            // 3) sync 历史副本（本机与历史设备目录）
            File.WriteAllText(Path.Combine(ownSync, "ifb_user.userdb.txt"), $"ji mi\t{secretWord1}\tc=2 d=1 t=1\n");
            File.WriteAllText(Path.Combine(ownSync, "ifb_user.dict.yaml"), $"sync-copy-{secretWord1}\n");
            File.WriteAllText(Path.Combine(ownSync, "ifb_codes.txt"), $"sync-copy-{secretCode}\n");
            File.WriteAllText(Path.Combine(ownSync, "ifb_user.custom.yaml"), $"sync-copy-custom-{secretWord1}\n");
            File.WriteAllText(Path.Combine(otherSync, "ifb_user.userdb.txt"), $"old-dev-{secretWord1}\n");

            // 默认参数即关闭（即使 settings 里是 true，显式默认开关也不应泄漏）
            var settings = new AppSettings { FontPoint = 15, BackupImportedDicts = true };
            var (zipBytes, summary) = BackupService.CreateBackupZipBytes(
                rime, sync, "dev-A", settings, "TestPC", new DateTime(2026, 12, 31, 10, 0, 0),
                dictsDir: dicts);

            Assert.False(summary.IncludesImportedDicts);
            Assert.False(summary.DictsLeftOut);

            string[] secrets = [secretWord1, secretWord2, secretCode, "医学私库", "停用私库", "私密码表", "停用码表", "机密半成品", "ifb_user.dict.yaml", "ifb_user.userdb.txt", "ifb_user.custom.yaml", "ifb_codes.txt"];
            foreach (var s in secrets)
                Assert.False(ContainsUtf8(zipBytes, s), $"ZIP 原始字节不应泄漏：{s}");

            using (var zip = new ZipArchive(new MemoryStream(zipBytes), ZipArchiveMode.Read))
            {
                var names = zip.Entries.Select(e => e.FullName).ToList();
                Assert.Contains("rime/default.custom.yaml", names);
                Assert.Contains("rime/rime_ice.custom.yaml", names);
                Assert.Contains("rime/custom_phrase.txt", names);
                Assert.Contains("rime/ifb_completions.txt", names);
                Assert.Contains("rime/ifb_learn_block.txt", names);
                Assert.Contains("userdb/rime_ice.userdb.txt", names);
                Assert.Contains("userdb/ifb_learn.userdb.txt", names);
                Assert.Contains("app/settings.json", names);

                Assert.DoesNotContain(names, n => n.StartsWith("dicts/", StringComparison.OrdinalIgnoreCase));
                Assert.DoesNotContain(names, n => n.Contains("ifb_user", StringComparison.OrdinalIgnoreCase));
                Assert.DoesNotContain(names, n => n.Contains("ifb_codes", StringComparison.OrdinalIgnoreCase));

                foreach (var entry in zip.Entries)
                {
                    using var sr = new StreamReader(entry.Open(), Encoding.UTF8);
                    var text = sr.ReadToEnd();
                    foreach (var s in secrets)
                        Assert.DoesNotContain(s, text);
                }

                using var mr = new StreamReader(zip.GetEntry("manifest.json")!.Open(), Encoding.UTF8);
                using var mdoc = JsonDocument.Parse(mr.ReadToEnd());
                Assert.False(mdoc.RootElement.GetProperty("includes_imported_dicts").GetBoolean());

                using var setReader = new StreamReader(zip.GetEntry("app/settings.json")!.Open(), Encoding.UTF8);
                var savedSettings = JsonSerializer.Deserialize<AppSettings>(setReader.ReadToEnd())!;
                Assert.False(savedSettings.BackupImportedDicts);
            }

            // 同一份无词库备份上传到云端存储也保持不含词库
            var store = new MemRemoteStore();
            await BackupService.UploadBackupToStoreAsync(store, zipBytes, summary, "TestPC");
            var uploaded = store.Files[$"{BackupService.CloudBackupDir}/{summary.FileName}"];
            Assert.False(BackupService.InspectBackup(uploaded).IncludesImportedDicts);
        }
        finally
        {
            try { Directory.Delete(root, recursive: true); } catch { }
        }
    }

    [Fact]
    public async Task EnabledSwitchIncludesStoredDictsSkipsTempsAndCloudLimitMentionsSwitch()
    {
        var root = Directory.CreateTempSubdirectory("ifb-dict-on-").FullName;
        try
        {
            var rime = Directory.CreateDirectory(Path.Combine(root, "rime")).FullName;
            var dicts = Directory.CreateDirectory(Path.Combine(root, "dicts")).FullName;
            File.WriteAllText(Path.Combine(rime, "default.custom.yaml"), "patch:\n  menu/page_size: 7\n");
            File.WriteAllText(Path.Combine(dicts, "专业词.txt"), "量子纠缠\tliang zi jiu chan\n");
            File.WriteAllText(Path.Combine(dicts, "停用词.txt.off"), "停用\tting yong\n");
            File.WriteAllText(Path.Combine(dicts, "五笔.codes"), "aaaa\t工\n");
            File.WriteAllText(Path.Combine(dicts, "code_place"), "first");
            File.WriteAllText(Path.Combine(dicts, "空文件.txt"), "");
            File.WriteAllText(Path.Combine(dicts, "temp.txt.part"), "part");
            File.WriteAllText(Path.Combine(dicts, "temp.txt.ifbtmp"), "ifbtmp");
            File.WriteAllText(Path.Combine(dicts, "temp.txt.ifbold"), "ifbold");
            File.WriteAllText(Path.Combine(dicts, "temp.tmp"), "tmp");

            var (zipBytes, summary) = BackupService.CreateBackupZipBytes(
                rime, null, null, new AppSettings { BackupImportedDicts = true }, "PC",
                dictsDir: dicts, includeImportedDicts: true);

            Assert.True(summary.IncludesImportedDicts);
            Assert.True(BackupService.InspectBackup(zipBytes).IncludesImportedDicts);

            using (var zip = new ZipArchive(new MemoryStream(zipBytes), ZipArchiveMode.Read))
            {
                var dictEntries = zip.Entries
                    .Select(e => e.FullName)
                    .Where(n => n.StartsWith("dicts/", StringComparison.OrdinalIgnoreCase))
                    .Order(StringComparer.Ordinal)
                    .ToList();
                Assert.Equal(["dicts/code_place", "dicts/专业词.txt", "dicts/五笔.codes", "dicts/停用词.txt.off"], dictEntries);

                using var mr = new StreamReader(zip.GetEntry("manifest.json")!.Open(), Encoding.UTF8);
                using var mdoc = JsonDocument.Parse(mr.ReadToEnd());
                Assert.True(mdoc.RootElement.GetProperty("includes_imported_dicts").GetBoolean());
            }

            // 开启词库备份且云端超限时，异常文案应提示关闭「备份手动导入词库」或改用本地导出
            var store = new MemRemoteStore();
            var oversized = new byte[BackupService.MaxCloudBackupBytes + 1];
            var bigWithDicts = new BackupService.BackupSummary(1, oversized.Length, "windows-PC-20261231-1000.zip", ["dicts/专业词.txt"])
            {
                IncludesImportedDicts = true
            };
            var exWith = await Assert.ThrowsAsync<BackupService.BackupTooLargeException>(() =>
                BackupService.UploadBackupToStoreAsync(store, oversized, bigWithDicts, "PC"));
            Assert.True(exWith.IncludesImportedDicts);
            Assert.Contains("备份手动导入词库", exWith.Message);

            var bigWithoutDicts = new BackupService.BackupSummary(1, oversized.Length, "windows-PC-20261231-1001.zip", ["app/settings.json"])
            {
                IncludesImportedDicts = false
            };
            var exWithout = await Assert.ThrowsAsync<BackupService.BackupTooLargeException>(() =>
                BackupService.UploadBackupToStoreAsync(store, oversized, bigWithoutDicts, "PC"));
            Assert.False(exWithout.IncludesImportedDicts);
            Assert.DoesNotContain("备份手动导入词库", exWithout.Message);
        }
        finally
        {
            try { Directory.Delete(root, recursive: true); } catch { }
        }
    }

    [Fact]
    public async Task RestoringBackupWithoutImportedDictsPreservesLocalDictsEvenIfTampered()
    {
        var root = Directory.CreateTempSubdirectory("ifb-dict-preserve-").FullName;
        try
        {
            var rime = Directory.CreateDirectory(Path.Combine(root, "rime")).FullName;
            var data = Directory.CreateDirectory(Path.Combine(root, "data")).FullName;
            var dicts = Directory.CreateDirectory(Path.Combine(data, "dicts")).FullName;
            var sync = Directory.CreateDirectory(Path.Combine(root, "sync")).FullName;

            // 本机已有词库、分类位置与派生文件
            File.WriteAllText(Path.Combine(dicts, "本机词库.txt"), "本机保留词\tben ji\n");
            File.WriteAllText(Path.Combine(dicts, "本机停用.codes.off"), "aaaa\t工\n");
            File.WriteAllText(Path.Combine(dicts, "code_place"), "first");
            File.WriteAllText(Path.Combine(rime, "ifb_user.dict.yaml"), "local-derived-yaml\n");
            File.WriteAllText(Path.Combine(rime, "ifb_codes.txt"), "local-derived-codes\n");
            File.WriteAllText(Path.Combine(rime, "default.custom.yaml"), "patch:\n  menu/page_size: 5\n");

            // 构造声称 includes_imported_dicts=false、但恶意夹带词库/派生文件/sync 历史副本的备份包
            var tamperedZip = BuildZip(
                ("manifest.json", """{"version":1,"platform":"windows","includes_imported_dicts":false,"files":["rime/default.custom.yaml","app/settings.json"]}"""),
                ("rime/default.custom.yaml", "patch:\n  menu/page_size: 9\n"),
                ("rime/ifb_user.dict.yaml", "injected-derived-yaml\n"),
                ("rime/ifb_codes.txt", "injected-derived-codes\n"),
                ("rime/ifb_user.custom.yaml", "patch:\n  injected: true\n"),
                ("dicts/恶意注入.txt", "恶意\te yi\n"),
                ("dicts/本机词库.txt", "被篡改\tbei cuan gai\n"),
                ("dicts/code_place", "second"),
                ("userdb/ifb_user.userdb.txt", "e yi\t恶意\tc=9 d=1 t=1\n"),
                ("app/settings.json", """{"FontPoint":17,"BackupImportedDicts":false}""")
            );

            Assert.False(BackupService.InspectBackup(tamperedZip).IncludesImportedDicts);
            AppSettings? saved = null;
            var res = await BackupService.ImportBackupZipBytesAsync(
                tamperedZip, rime, data, sync,
                new AppSettings { FontPoint = 12, BackupImportedDicts = true },
                s => saved = s);

            Assert.False(res.ImportedDictsRestored);
            Assert.Equal(0, res.MergedUserDbFiles);
            Assert.Equal(17, saved!.FontPoint);
            Assert.True(saved.BackupImportedDicts); // 保留本机开关

            // 常规配置正常恢复
            Assert.Contains("menu/page_size: 9", File.ReadAllText(Path.Combine(rime, "default.custom.yaml")));

            // 本机词库与派生文件毫发无损，恶意夹带项全部被拦截
            Assert.Equal("本机保留词\tben ji\n", File.ReadAllText(Path.Combine(dicts, "本机词库.txt")));
            Assert.Equal("aaaa\t工\n", File.ReadAllText(Path.Combine(dicts, "本机停用.codes.off")));
            Assert.Equal("first", File.ReadAllText(Path.Combine(dicts, "code_place")));
            Assert.Equal("local-derived-yaml\n", File.ReadAllText(Path.Combine(rime, "ifb_user.dict.yaml")));
            Assert.Equal("local-derived-codes\n", File.ReadAllText(Path.Combine(rime, "ifb_codes.txt")));
            Assert.False(File.Exists(Path.Combine(dicts, "恶意注入.txt")));
            Assert.False(File.Exists(Path.Combine(rime, "ifb_user.custom.yaml")));
            Assert.False(Directory.Exists(Path.Combine(rime, "ifb_user.userdb")));
        }
        finally
        {
            try { Directory.Delete(root, recursive: true); } catch { }
        }
    }

    [Fact]
    public async Task LegacyBackupCompatibilityPreservesWhenAbsentAndRestoresWhenPresent()
    {
        var root = Directory.CreateTempSubdirectory("ifb-dict-legacy-").FullName;
        try
        {
            var rime = Directory.CreateDirectory(Path.Combine(root, "rime")).FullName;
            var data = Directory.CreateDirectory(Path.Combine(root, "data")).FullName;
            var dicts = Directory.CreateDirectory(Path.Combine(data, "dicts")).FullName;

            File.WriteAllText(Path.Combine(dicts, "现有词库.txt"), "现有\txian you\n");
            File.WriteAllText(Path.Combine(dicts, "code_place"), "first");
            File.WriteAllText(Path.Combine(rime, "ifb_user.dict.yaml"), "existing-yaml\n");
            File.WriteAllText(Path.Combine(rime, "ifb_codes.txt"), "existing-codes\n");

            // 1. 旧版备份无 includes_imported_dicts，且包内只有孤立 code_place 和临时文件 -> 判定 PreserveLocal，不丢现有词库
            var legacyWithoutDicts = BuildZip(
                ("manifest.json", """{"version":1,"platform":"windows","files":["rime/default.custom.yaml","app/settings.json"]}"""),
                ("rime/default.custom.yaml", "patch:\n  menu/page_size: 8\n"),
                ("dicts/code_place", "second"),
                ("dicts/half.txt.part", "half"),
                ("app/settings.json", """{"FontPoint":14}""")
            );
            Assert.False(BackupService.InspectBackup(legacyWithoutDicts).IncludesImportedDicts);
            var resKeep = await BackupService.ImportBackupZipBytesAsync(
                legacyWithoutDicts, rime, data, null, new AppSettings(), _ => { });
            Assert.False(resKeep.ImportedDictsRestored);
            Assert.Equal("现有\txian you\n", File.ReadAllText(Path.Combine(dicts, "现有词库.txt")));
            Assert.Equal("first", File.ReadAllText(Path.Combine(dicts, "code_place")));
            Assert.Equal("existing-yaml\n", File.ReadAllText(Path.Combine(rime, "ifb_user.dict.yaml")));
            Assert.Contains("menu/page_size: 8", File.ReadAllText(Path.Combine(rime, "default.custom.yaml")));

            // 2. 旧版备份无 includes_imported_dicts，但含有真实 dicts/*.txt -> 兼容恢复，替换旧词库并清掉旧派生包
            var legacyWithDicts = BuildZip(
                ("manifest.json", """{"version":1,"platform":"windows","files":["dicts/老词库.txt","dicts/code_place","app/settings.json"]}"""),
                ("dicts/老词库.txt", "老词\tlao ci\n"),
                ("dicts/code_place", "second"),
                ("app/settings.json", """{"FontPoint":15}""")
            );
            Assert.True(BackupService.InspectBackup(legacyWithDicts).IncludesImportedDicts);
            var planWithSources = BackupService.AnalyzeRestoreDicts(legacyWithDicts);
            Assert.Equal(BackupService.RestoreDictMode.RestoreLegacy, planWithSources.Mode);
            Assert.True(planWithSources.HasDictSources);

            var resLegacy = await BackupService.ImportBackupZipBytesAsync(
                legacyWithDicts, rime, data, null, new AppSettings(), _ => { });
            Assert.True(resLegacy.ImportedDictsRestored);
            Assert.False(File.Exists(Path.Combine(dicts, "现有词库.txt")));
            Assert.Equal("老词\tlao ci\n", File.ReadAllText(Path.Combine(dicts, "老词库.txt")));
            Assert.Equal("second", File.ReadAllText(Path.Combine(dicts, "code_place")));
            Assert.False(File.Exists(Path.Combine(rime, "ifb_user.dict.yaml")));
            Assert.False(File.Exists(Path.Combine(rime, "ifb_codes.txt")));

            // 3. 旧版备份仅含派生文件（无 dicts/*） -> 兼容恢复派生文件，且 AnalyzeRestoreDicts.HasDictSources 为 false 防止 Rebuild 抹掉
            var legacyDerivedOnly = BuildZip(
                ("manifest.json", """{"version":1,"platform":"windows","files":["rime/ifb_user.dict.yaml","app/settings.json"]}"""),
                ("rime/ifb_user.dict.yaml", "legacy-derived-only\n"),
                ("app/settings.json", """{"FontPoint":16}""")
            );
            var planDerivedOnly = BackupService.AnalyzeRestoreDicts(legacyDerivedOnly);
            Assert.Equal(BackupService.RestoreDictMode.RestoreLegacy, planDerivedOnly.Mode);
            Assert.False(planDerivedOnly.HasDictSources);

            var resDerived = await BackupService.ImportBackupZipBytesAsync(
                legacyDerivedOnly, rime, data, null, new AppSettings(), _ => { });
            Assert.True(resDerived.ImportedDictsRestored);
            Assert.Empty(Directory.GetFiles(dicts));
            Assert.Equal("legacy-derived-only\n", File.ReadAllText(Path.Combine(rime, "ifb_user.dict.yaml")));
        }
        finally
        {
            try { Directory.Delete(root, recursive: true); } catch { }
        }
    }

    [Fact]
    public async Task ReplaceAllReplacesClearsEmptyUndoStateAndRollsBackOnFailure()
    {
        var root = Directory.CreateTempSubdirectory("ifb-dict-replace-").FullName;
        try
        {
            var rime = Directory.CreateDirectory(Path.Combine(root, "rime")).FullName;
            var data = Directory.CreateDirectory(Path.Combine(root, "data")).FullName;
            var dicts = Directory.CreateDirectory(Path.Combine(data, "dicts")).FullName;

            File.WriteAllText(Path.Combine(dicts, "旧词库.txt"), "旧词\tjiu ci\n");
            File.WriteAllText(Path.Combine(dicts, "同名.txt.off"), "停用版\tting yong\n");
            File.WriteAllText(Path.Combine(dicts, "code_place"), "first");
            File.WriteAllText(Path.Combine(rime, "ifb_user.dict.yaml"), "stale-yaml\n");
            File.WriteAllText(Path.Combine(rime, "ifb_codes.txt"), "stale-codes\n");

            // 1. 中途保存设置失败 -> 事务完整回滚，原有词库与派生文件不丢
            var emptyExplicitZip = BuildZip(
                ("manifest.json", """{"version":1,"platform":"windows","includes_imported_dicts":true,"files":["app/settings.json"]}"""),
                ("app/settings.json", """{"FontPoint":20}""")
            );
            var calls = 0;
            await Assert.ThrowsAsync<IOException>(() => BackupService.ImportBackupZipBytesAsync(
                emptyExplicitZip, rime, data, null, new AppSettings { FontPoint = 12 },
                _ => { if (calls++ == 0) throw new IOException("磁盘已满"); }));
            Assert.Equal("旧词\tjiu ci\n", File.ReadAllText(Path.Combine(dicts, "旧词库.txt")));
            Assert.Equal("停用版\tting yong\n", File.ReadAllText(Path.Combine(dicts, "同名.txt.off")));
            Assert.Equal("stale-yaml\n", File.ReadAllText(Path.Combine(rime, "ifb_user.dict.yaml")));
            Assert.Equal("stale-codes\n", File.ReadAllText(Path.Combine(rime, "ifb_codes.txt")));

            // 2. 显式包含词库且含双态重复条目（异常包）-> 自动去重只留启用态，并清掉旧词库与旧派生文件
            var dualStateZip = BuildZip(
                ("manifest.json", """{"version":1,"platform":"windows","includes_imported_dicts":true,"files":["dicts/同名.txt.off","dicts/同名.txt","app/settings.json"]}"""),
                ("dicts/同名.txt.off", "关\tguan\n"),
                ("dicts/同名.txt", "开\tkai\n"),
                ("app/settings.json", """{"FontPoint":19}""")
            );
            var resDual = await BackupService.ImportBackupZipBytesAsync(
                dualStateZip, rime, data, null, new AppSettings(), _ => { });
            Assert.True(resDual.ImportedDictsRestored);
            Assert.Equal(["同名.txt"], Directory.GetFiles(dicts).Select(f => Path.GetFileName(f)!).Order(StringComparer.Ordinal));
            Assert.Equal("开\tkai\n", File.ReadAllText(Path.Combine(dicts, "同名.txt")));
            Assert.False(File.Exists(Path.Combine(rime, "ifb_user.dict.yaml")));
            Assert.False(File.Exists(Path.Combine(rime, "ifb_codes.txt")));

            // 3. 显式包含词库但为空（例如 0 词库机器的撤销快照）-> 干净清空本机词库与派生文件
            File.WriteAllText(Path.Combine(rime, "ifb_user.dict.yaml"), "rebuilt-yaml\n");
            var resEmpty = await BackupService.ImportBackupZipBytesAsync(
                emptyExplicitZip, rime, data, null, new AppSettings(), _ => { });
            Assert.True(resEmpty.ImportedDictsRestored);
            Assert.Empty(Directory.GetFiles(dicts));
            Assert.False(File.Exists(Path.Combine(rime, "ifb_user.dict.yaml")));
        }
        finally
        {
            try { Directory.Delete(root, recursive: true); } catch { }
        }
    }

    [Fact]
    public async Task PathClassificationCloudNameSafetyInspectionAndNoticesWork()
    {
        // 源文件、派生文件、临时文件与 sync 历史副本识别
        Assert.True(BackupService.IsImportedDictBackupPath("dicts/医学.txt"));
        Assert.True(BackupService.IsImportedDictBackupPath("dicts\\五笔.codes.off"));
        Assert.True(BackupService.IsImportedDictBackupPath("dicts/code_place"));
        Assert.True(BackupService.IsImportedDictBackupPath("rime/ifb_user.dict.yaml"));
        Assert.True(BackupService.IsImportedDictBackupPath("rime/ifb_codes.txt"));
        Assert.True(BackupService.IsImportedDictBackupPath("rime/ifb_user.custom.yaml"));
        Assert.True(BackupService.IsImportedDictBackupPath("userdb/ifb_user.userdb.txt"));
        Assert.True(BackupService.IsImportedDictBackupPath("sync/dev-A/ifb_user.dict.yaml"));
        Assert.True(BackupService.IsImportedDictBackupPath("sync/dev-A/ifb_codes.txt"));
        Assert.True(BackupService.IsImportedDictBackupPath("rime/sync/dev-A/ifb_user.userdb.txt"));
        Assert.True(BackupService.IsImportedDictBackupPath("ifb_user.userdb/000001.ldb"));

        // 非手动导入词库文件不得误判
        Assert.False(BackupService.IsImportedDictBackupPath("rime/default.custom.yaml"));
        Assert.False(BackupService.IsImportedDictBackupPath("rime/rime_ice.custom.yaml"));
        Assert.False(BackupService.IsImportedDictBackupPath("rime/custom_phrase.txt"));
        Assert.False(BackupService.IsImportedDictBackupPath("rime/ifb_completions.txt"));
        Assert.False(BackupService.IsImportedDictBackupPath("rime/ifb_learn_block.txt"));
        Assert.False(BackupService.IsImportedDictBackupPath("rime/lua/ifb_codes.lua"));
        Assert.False(BackupService.IsImportedDictBackupPath("userdb/rime_ice.userdb.txt"));
        Assert.False(BackupService.IsImportedDictBackupPath("userdb/ifb_learn.userdb.txt"));

        // 临时文件在开关开启时也必须跳过
        Assert.True(BackupService.ShouldSkipForImportedDicts("dicts/a.txt.part", includeImportedDicts: true));
        Assert.True(BackupService.ShouldSkipForImportedDicts("dicts/a.txt.ifbtmp", includeImportedDicts: true));
        Assert.True(BackupService.ShouldSkipForImportedDicts("rime/ifb_user.dict.yaml.part", includeImportedDicts: true));
        Assert.True(BackupService.ShouldSkipForImportedDicts("rime/ifb_codes.txt.ifbtmp", includeImportedDicts: true));
        Assert.False(BackupService.ShouldSkipForImportedDicts("dicts/a.txt", includeImportedDicts: true));
        Assert.True(BackupService.ShouldSkipForImportedDicts("dicts/a.txt", includeImportedDicts: false));

        // 路径安全与云端备份文件名安全校验
        Assert.True(BackupService.IsForbiddenBackupPath("rime/a\0b.yaml"));
        Assert.True(BackupService.IsForbiddenBackupPath("C:/evil.yaml"));
        Assert.True(BackupService.IsForbiddenBackupPath("rime/../evil.yaml"));
        Assert.True(BackupService.IsForbiddenBackupPath("rime/./evil.yaml"));
        Assert.True(BackupService.IsForbiddenBackupPath("rime//evil.yaml"));
        Assert.False(BackupService.IsForbiddenBackupPath("rime/default.custom.yaml"));

        Assert.True(BackupService.IsSafeCloudBackupName("windows-MyPC-20261231-1030.zip"));
        Assert.False(BackupService.IsSafeCloudBackupName("windows-../evil-20261231-1030.zip"));
        Assert.False(BackupService.IsSafeCloudBackupName("windows-a/b.zip"));
        Assert.False(BackupService.IsSafeCloudBackupName("windows-a\\b.zip"));
        Assert.False(BackupService.IsSafeCloudBackupName("android-Phone-20261231-1030.zip"));
        Assert.False(BackupService.IsSafeCloudBackupName("windows-MyPC.txt"));

        var store = new MemRemoteStore();
        await store.PutAsync("_backups/windows-MyPC-20261231-1030.zip", [1], "application/zip", CancellationToken.None);
        await store.PutAsync("_backups/windows-..bad-20261231-1031.zip", [1], "application/zip", CancellationToken.None);
        await store.PutAsync("_backups/android-Phone-20261231-1032.zip", [1], "application/zip", CancellationToken.None);
        var listed = await BackupService.ListCloudBackupsFromStoreAsync(store);
        Assert.Equal(["windows-MyPC-20261231-1030.zip"], listed.Select(x => x.FileName));

        // InspectBackup 兼容 camelCase 与拒绝安卓备份
        var camelZip = BuildZip(
            ("manifest.json", """{"version":1,"platform":"windows","includesImportedDicts":true,"files":[]}"""),
            ("app/settings.json", "{}")
        );
        var camelInspect = BackupService.InspectBackup(camelZip);
        Assert.True(camelInspect.IncludesImportedDicts);
        Assert.True(camelInspect.ManifestIncludesImportedDicts);

        var androidZip = BuildZip(("metadata.json", "{}"));
        Assert.Throws<InvalidOperationException>(() => BackupService.InspectBackup(androidZip));

        // 弹窗文案
        Assert.Contains("不包含", BackupService.ExportDictNotice(includeImportedDicts: false, cloud: false));
        Assert.Contains("云端上限", BackupService.ExportDictNotice(includeImportedDicts: true, cloud: true));
        Assert.Contains("保留", BackupService.RestoreDictNotice(includesImportedDicts: false));
        Assert.Contains("替换", BackupService.RestoreDictNotice(includesImportedDicts: true));
    }
}
