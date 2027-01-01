using System.IO;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class OneDriveAndBackupTests
{
    private sealed class FakeOneDriveClient : IOneDriveStoreClient
    {
        public Dictionary<string, (byte[] Bytes, long LastMod)> Files { get; } = new(StringComparer.OrdinalIgnoreCase);
        public HashSet<string> Folders { get; } = new(StringComparer.OrdinalIgnoreCase);

        public Task EnsureFolderPathAsync(string folderPath, CancellationToken ct)
        {
            Folders.Add(folderPath.Trim('/'));
            return Task.CompletedTask;
        }

        public Task UploadAsync(string filePath, byte[] data, CancellationToken ct)
        {
            var norm = filePath.Trim('/');
            Files[norm] = (data.ToArray(), DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            var slash = norm.LastIndexOf('/');
            if (slash > 0) Folders.Add(norm[..slash]);
            return Task.CompletedTask;
        }

        public Task<(byte[] Bytes, long LastModifiedMs)?> DownloadPathWithMetaAsync(string filePath, CancellationToken ct)
        {
            var norm = filePath.Trim('/');
            return Task.FromResult(Files.TryGetValue(norm, out var v) ? ((byte[], long)?)v : null);
        }

        public Task<IReadOnlyList<IOneDriveStoreClient.Entry>> ListEntriesAsync(string folderPath, CancellationToken ct)
        {
            var prefix = folderPath.Trim('/') + "/";
            var outList = new List<IOneDriveStoreClient.Entry>();
            var subDirs = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

            foreach (var kv in Files)
            {
                if (!kv.Key.StartsWith(prefix, StringComparison.OrdinalIgnoreCase)) continue;
                var rest = kv.Key[prefix.Length..];
                var slash = rest.IndexOf('/');
                if (slash < 0)
                    outList.Add(new(kv.Key, rest, false, kv.Value.Bytes.Length, kv.Value.LastMod));
                else
                    subDirs.Add(rest[..slash]);
            }
            foreach (var d in Folders)
            {
                if (!d.StartsWith(prefix, StringComparison.OrdinalIgnoreCase)) continue;
                var rest = d[prefix.Length..];
                var seg = rest.Contains('/') ? rest[..rest.IndexOf('/')] : rest;
                if (seg.Length > 0) subDirs.Add(seg);
            }
            foreach (var d in subDirs)
                outList.Add(new(prefix + d, d, true, 0, 0));

            return Task.FromResult<IReadOnlyList<IOneDriveStoreClient.Entry>>(outList);
        }

        public Task DeletePathAsync(string path, CancellationToken ct)
        {
            Files.Remove(path.Trim('/'));
            return Task.CompletedTask;
        }
    }

    [Fact]
    public async Task OneDriveRemoteStoreUsesIfboardRootWithWebDavLayout()
    {
        var fake = new FakeOneDriveClient();
        var store = new OneDriveRemoteStore(fake);

        await store.EnsureDirAsync("PC-A", CancellationToken.None);
        await store.PutAsync("PC-A/rime_ice.userdb.txt", "hello"u8.ToArray(), "text/plain", CancellationToken.None);
        await store.PutAsync("_settings/shared/ifb_completions.txt", "mail = a@b.com\n"u8.ToArray(), "text/plain", CancellationToken.None);

        Assert.True(fake.Files.ContainsKey("Ifboard/PC-A/rime_ice.userdb.txt"));
        Assert.True(fake.Files.ContainsKey("Ifboard/_settings/shared/ifb_completions.txt"));

        var dirs = await store.ListDirsAsync("", CancellationToken.None);
        Assert.Contains("PC-A", dirs);
        Assert.Contains("_settings", dirs);

        var names = await store.ListNamesAsync("PC-A", CancellationToken.None);
        Assert.Equal(new[] { "rime_ice.userdb.txt" }, names);

        var blob = await store.GetWithMetaAsync("PC-A/rime_ice.userdb.txt", CancellationToken.None);
        Assert.NotNull(blob);
        Assert.Equal("hello", Encoding.UTF8.GetString(blob!.Bytes));

        await store.DeleteAsync("PC-A/rime_ice.userdb.txt", CancellationToken.None);
        Assert.Null(await store.GetWithMetaAsync("PC-A/rime_ice.userdb.txt", CancellationToken.None));
    }

    [Fact]
    public async Task BackupExcludesSecretsDeviceIdAndLargeModelsAndRestoreSetsChoiceFlag()
    {
        var tmp = Path.Combine(Path.GetTempPath(), $"ifb-bak-test-{Guid.NewGuid():N}");
        var rimeA = Path.Combine(tmp, "rimeA");
        var syncA = Path.Combine(tmp, "syncA");
        var rimeB = Path.Combine(tmp, "rimeB");
        var dataB = Path.Combine(tmp, "dataB");
        var syncB = Path.Combine(tmp, "syncB");
        Directory.CreateDirectory(rimeA);
        Directory.CreateDirectory(Path.Combine(syncA, "dev-A"));
        Directory.CreateDirectory(Path.Combine(rimeA, "wanxiang_dicts"));
        Directory.CreateDirectory(dataB);

        try
        {
            // 源机器文件（包含敏感和大模型文件）
            File.WriteAllText(Path.Combine(rimeA, "default.custom.yaml"), "patch:\n  menu/page_size: 7\n");
            File.WriteAllText(Path.Combine(rimeA, "installation.yaml"), "installation_id: secret-device-id\n");
            File.WriteAllBytes(Path.Combine(rimeA, "wanxiang-lts-zh-hans.gram"), new byte[1024]);
            File.WriteAllText(Path.Combine(rimeA, "wanxiang_dicts", "zi.dict.yaml"), "big dict");
            File.WriteAllText(Path.Combine(rimeA, LearnLua.CompletionsFile), "gm = alice@example.com\n");
            File.WriteAllText(Path.Combine(syncA, "dev-A", "rime_ice.userdb.txt"), "ni\t你\tc=5 d=1 t=1\n");

            var srcSettings = new AppSettings
            {
                FontPoint = 15,
                ClipSyncDeviceId = "pc-secret-A",
                ClipPairProtected = "DPAPI-SECRET-A",
                LastSyncUnixMs = 999999999,
                LastSyncVia = "Cloudflare"
            };

            var (zipBytes, summary) = BackupService.CreateBackupZipBytes(rimeA, syncA, "dev-A", srcSettings, "AlicePC", new DateTime(2026, 12, 20, 10, 30, 0));
            Assert.Equal("windows-AlicePC-20261220-1030.zip", summary.FileName);

            // 校验 ZIP 内容：绝不含设备号、密钥、大模型
            using (var zip = new ZipArchive(new MemoryStream(zipBytes), ZipArchiveMode.Read))
            {
                var entries = zip.Entries.Select(e => e.FullName).ToList();
                Assert.Contains("rime/default.custom.yaml", entries);
                Assert.Contains("rime/ifb_completions.txt", entries);
                Assert.Contains("userdb/rime_ice.userdb.txt", entries);
                Assert.DoesNotContain(entries, e => e.Contains("installation.yaml"));
                Assert.DoesNotContain(entries, e => e.Contains(".gram"));
                Assert.DoesNotContain(entries, e => e.Contains("wanxiang_dicts"));

                using var sr = new StreamReader(zip.GetEntry("app/settings.json")!.Open(), Encoding.UTF8);
                var savedInZip = JsonSerializer.Deserialize<AppSettings>(sr.ReadToEnd())!;
                Assert.Equal(15, savedInZip.FontPoint);
                Assert.Null(savedInZip.ClipSyncDeviceId);
                Assert.Null(savedInZip.ClipPairProtected);
                Assert.Equal(0, savedInZip.LastSyncUnixMs);
            }

            // 目标机器已有自己的设备号、密钥和旧同步进度文件
            File.WriteAllText(Path.Combine(dataB, "settings_sync_state.json"), "{\"version\":1}");
            File.WriteAllText(Path.Combine(dataB, "settings_sync_state_cf.json"), "{\"version\":1}");
            var localB = new AppSettings
            {
                FontPoint = 12,
                ClipSyncDeviceId = "pc-local-B",
                ClipPairProtected = "DPAPI-SECRET-B",
                SyncMethod = SyncPolicy.MethodOneDrive,
                RelayUrl = "https://keep-me.workers.dev"
            };
            AppSettings? savedB = null;

            var res = await BackupService.ImportBackupZipBytesAsync(
                zipBytes, rimeB, dataB, syncB, localB, s => savedB = s);

            Assert.True(res.RestoredFiles >= 2);
            Assert.Equal(1, res.MergedUserDbFiles);
            // 没打过字的新电脑：要先有这个文件夹，引擎才会把搬来的词合进去
            Assert.True(Directory.Exists(Path.Combine(rimeB, "rime_ice.userdb")));
            Assert.NotNull(savedB);
            Assert.Equal(15, savedB!.FontPoint);
            // 保留本机设备号、密钥与同步配置
            Assert.Equal("pc-local-B", savedB.ClipSyncDeviceId);
            Assert.Equal("DPAPI-SECRET-B", savedB.ClipPairProtected);
            Assert.Equal(SyncPolicy.MethodOneDrive, savedB.SyncMethod);
            Assert.Equal("https://keep-me.workers.dev", savedB.RelayUrl);
            // 清空同步进度并置首同步询问标志
            Assert.True(savedB.PendingRestoreSyncChoice);
            Assert.Equal(0, savedB.LastSyncUnixMs);
            Assert.False(File.Exists(Path.Combine(dataB, "settings_sync_state.json")));
            Assert.False(File.Exists(Path.Combine(dataB, "settings_sync_state_cf.json")));
        }
        finally
        {
            try { if (Directory.Exists(tmp)) Directory.Delete(tmp, recursive: true); } catch { }
        }
    }

    [Fact]
    public async Task ImportedDictsTravelWithTheBackup()
    {
        var root = Path.Combine(Path.GetTempPath(), "ifb-dicts-" + Guid.NewGuid().ToString("N"));
        try
        {
            string New(params string[] p) => Directory.CreateDirectory(Path.Combine([root, .. p])).FullName;
            var (rimeA, dictsA, rimeB, dataB) = (New("a", "rime"), New("a", "dicts"), New("b", "rime"), New("b", "data"));
            var dictsB = New("b", "data", "dicts");
            File.WriteAllText(Path.Combine(dictsA, "地名.txt"), "布达佩斯\tbu da pei si\n");
            File.WriteAllText(Path.Combine(dictsA, "五笔.codes.off"), "aaaa\t工\n");
            File.WriteAllText(Path.Combine(dictsA, "code_place"), "second");
            File.WriteAllText(Path.Combine(dictsA, "x.part"), "半截文件");
            File.WriteAllText(Path.Combine(dictsB, "地名.txt.off"), "旧的\tjiu de\n");

            var (zip, sum) = BackupService.CreateBackupZipBytes(rimeA, null, null, new AppSettings(), "PC", dictsDir: dictsA, includeImportedDicts: true);
            Assert.True(sum.IncludesImportedDicts);
            var res = await BackupService.ImportBackupZipBytesAsync(zip, rimeB, dataB, null, new AppSettings(), _ => { });
            Assert.True(res.ImportedDictsRestored);

            Assert.Equal(["code_place", "五笔.codes.off", "地名.txt"],
                Directory.GetFiles(dictsB).Select(f => Path.GetFileName(f)!).Order(StringComparer.Ordinal));
            var list = UserDictService.List(dictsB);
            Assert.True(list.Single(d => d.Name == "地名").Enabled);
            Assert.False(list.Single(d => d.Name == "五笔").Enabled);
        }
        finally
        {
            try { Directory.Delete(root, recursive: true); } catch { }
        }
    }

    [Fact]
    public async Task CloudBackupRetainsAtMostThreePerDeviceAndRejectsOver20Mb()
    {
        var fakeOd = new FakeOneDriveClient();
        var store = new OneDriveRemoteStore(fakeOd);

        // 先放一份其他设备的备份，确认不会被误删
        await store.PutAsync("_backups/android-Phone-20261201-0800.zip", [1, 2, 3], "application/zip", CancellationToken.None);

        var times = new[]
        {
            new DateTime(2026, 12, 20, 9, 0, 0),
            new DateTime(2026, 12, 20, 10, 0, 0),
            new DateTime(2026, 12, 20, 11, 0, 0),
            new DateTime(2026, 12, 20, 12, 0, 0)
        };
        foreach (var t in times)
        {
            var name = BackupService.BuildBackupFileName("MyPC", t);
            var sum = new BackupService.BackupSummary(1, 3, name, ["app/settings.json"]);
            await BackupService.UploadBackupToStoreAsync(store, [1, 2, 3], sum, "MyPC");
        }

        var listed = await BackupService.ListCloudBackupsFromStoreAsync(store);
        var names = listed.Select(x => x.FileName).ToList();
        Assert.DoesNotContain("android-Phone-20261201-0800.zip", names); // 手机的备份这里用不了
        Assert.DoesNotContain("windows-MyPC-20261220-0900.zip", names);
        Assert.Equal(3, names.Count(n => n.StartsWith("windows-MyPC-", StringComparison.Ordinal)));

        // 超过 20 MB 抛 BackupTooLargeException
        var oversized = new byte[BackupService.MaxCloudBackupBytes + 1];
        var bigSum = new BackupService.BackupSummary(1, oversized.Length, "windows-MyPC-20261220-1300.zip", []);
        await Assert.ThrowsAsync<BackupService.BackupTooLargeException>(() =>
            BackupService.UploadBackupToStoreAsync(store, oversized, bigSum, "MyPC"));
    }

    [Fact]
    public void SettingsSyncConflictStrategyHonorsPreferRemoteAndPreferLocal()
    {
        var local = "patch:\n  menu/page_size: 5\n"u8.ToArray();
        var remote = "patch:\n  menu/page_size: 9\n"u8.ToArray();

        // 即使本地时间戳更新，PreferRemote（以云端为准）也必须下载远端
        var dRemote = SettingsSyncEngine.Decide("default.custom.yaml", local, localMtimeMs: 9000, remote, remoteEffectiveMtimeMs: 1000, lastSync: null, SettingsSyncEngine.ConflictStrategy.PreferRemote);
        Assert.Equal(SettingsSyncEngine.SyncDecision.DownloadWithBackup, dRemote);

        // 即使远端时间戳更新，PreferLocal（以备份为准）也必须上传本地
        var dLocal = SettingsSyncEngine.Decide("default.custom.yaml", local, localMtimeMs: 1000, remote, remoteEffectiveMtimeMs: 9000, lastSync: null, SettingsSyncEngine.ConflictStrategy.PreferLocal);
        Assert.Equal(SettingsSyncEngine.SyncDecision.UploadConflict, dLocal);
    }

    [Fact]
    public async Task SwitchingSelfHostedServersMergesCompletionsOnFirstSync()
    {
        var root = Directory.CreateTempSubdirectory("ifb-relay-state");
        try
        {
            var key = new string('a', 64);
            var url = $"https://a.example.org/ifboard/{key}";
            using var a = new CloudStore(url, "room", [], "token", "dev");
            using var b = new CloudStore($"https://b.example.org/ifboard/{key}", "room", [], "token", "dev");
            using var other = new CloudStore(url, "other", [], "token", "dev");
            using var cf = new CloudStore("https://a.workers.dev", "room", [], "token", "dev");
            Assert.DoesNotContain(key, a.SettingsStateName);
            Assert.NotEqual(a.SettingsStateName, other.SettingsStateName);
            Assert.Equal("settings_sync_state_cf.json", cf.SettingsStateName);
            Assert.True(BackupService.IsForbiddenBackupPath(a.SettingsStateName));

            var dir = root.CreateSubdirectory("rime").FullName;
            var file = Path.Combine(dir, LearnLua.CompletionsFile);
            var stateA = Path.Combine(root.FullName, a.SettingsStateName);
            var stateB = Path.Combine(root.FullName, b.SettingsStateName);
            File.WriteAllText(file, "local = 本机\n");
            await SettingsSyncEngine.SyncAllAsync(dir, stateA, new OneDriveRemoteStore(new FakeOneDriveClient()), "dev");
            var previous = File.ReadAllText(stateA);

            var second = new OneDriveRemoteStore(new FakeOneDriveClient());
            var path = $"_settings/shared/{LearnLua.CompletionsFile}";
            await second.PutAsync(path, "remote = 远端\n"u8.ToArray(), "text/plain", CancellationToken.None);
            await SettingsSyncEngine.SyncAllAsync(dir, stateB, second, "dev", only: WebDavService.LightFiles);

            Assert.Equal(new[] { "local = 本机", "remote = 远端" }, File.ReadAllLines(file).Order(StringComparer.Ordinal));
            Assert.Equal(File.ReadAllBytes(file), (await second.GetWithMetaAsync(path, CancellationToken.None))!.Bytes);
            Assert.Equal(previous, File.ReadAllText(stateA));

            WebDavService.ClearSyncProgress(root.FullName);
            Assert.Empty(root.GetFiles());
        }
        finally { root.Delete(true); }
    }

    [Fact]
    public async Task CompletionsEditedOnTwoComputersAreMergedLineByLine()
    {
        var root = Directory.CreateTempSubdirectory("ifb-merge").FullName;
        try
        {
            var store = new OneDriveRemoteStore(new FakeOneDriveClient());
            string Dir(string n) => Directory.CreateDirectory(Path.Combine(root, n)).FullName;
            var a = Dir("a"); var b = Dir("b");
            var sa = Path.Combine(Dir("sa"), "state.json"); var sb = Path.Combine(Dir("sb"), "state.json");
            var name = LearnLua.CompletionsFile;
            Task Sync(string d, string s, string id) =>
                SettingsSyncEngine.SyncAllAsync(d, s, store, id, only: WebDavService.LightFiles);
            File.WriteAllText(Path.Combine(a, name), "mail = one@x.com\naddr = 上海\n");
            await Sync(a, sa, "A"); await Sync(b, sb, "B");
            File.WriteAllText(Path.Combine(a, name), "mail = one@x.com\nfroma = aaa\n");
            File.WriteAllText(Path.Combine(b, name), "mail = one@x.com\naddr = 上海\nfromb = bbb\n");
            await Sync(a, sa, "A"); await Sync(b, sb, "B"); await Sync(a, sa, "A");
            var want = new[] { "froma = aaa", "fromb = bbb", "mail = one@x.com" };
            Assert.Equal(want, File.ReadAllLines(Path.Combine(a, name)).Order(StringComparer.Ordinal));
            Assert.Equal(want, File.ReadAllLines(Path.Combine(b, name)).Order(StringComparer.Ordinal));
        }
        finally { Directory.Delete(root, true); }
    }

    [Fact]
    public async Task RestoreThatFailsHalfwayLeavesEverythingAsItWas()
    {
        var root = Directory.CreateTempSubdirectory("ifb-restore").FullName;
        try
        {
            var src = Directory.CreateDirectory(Path.Combine(root, "src")).FullName;
            var dst = Directory.CreateDirectory(Path.Combine(root, "dst")).FullName;
            File.WriteAllText(Path.Combine(src, "default.custom.yaml"), "patch:\n  menu/page_size: 7\n");
            File.WriteAllText(Path.Combine(dst, "default.custom.yaml"), "patch:\n  menu/page_size: 5\n");
            var (zip, _) = BackupService.CreateBackupZipBytes(src, Path.Combine(root, "sync"), "d", new AppSettings { FontPoint = 20 }, "PC", DateTime.Now);
            var calls = 0;
            AppSettings? last = null;
            await Assert.ThrowsAsync<IOException>(() => BackupService.ImportBackupZipBytesAsync(
                zip, dst, Path.Combine(root, "data"), null, new AppSettings { FontPoint = 11 },
                s => { if (calls++ == 0) throw new IOException("磁盘已满"); last = s; }));
            Assert.Contains("page_size: 5", File.ReadAllText(Path.Combine(dst, "default.custom.yaml")));
            Assert.Equal(11, last!.FontPoint);
            Assert.Empty(Directory.GetFiles(dst, "*.ifb*"));
        }
        finally { Directory.Delete(root, true); }
    }
}
