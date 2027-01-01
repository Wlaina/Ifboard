using System.IO;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class ImportedDictSyncTests : IDisposable
{
    private readonly string _root = Directory.CreateTempSubdirectory("ifb-impdict-sync-").FullName;

    public void Dispose()
    {
        try { if (Directory.Exists(_root)) Directory.Delete(_root, recursive: true); } catch { }
    }

    private string Sub(params string[] parts)
    {
        var path = Path.Combine([_root, .. parts]);
        Directory.CreateDirectory(path);
        return path;
    }

    private sealed class CountingMemStore : SettingsSyncEngine.IRemoteStore
    {
        public Dictionary<string, SettingsSyncEngine.RemoteBlob> Files { get; } = new(StringComparer.Ordinal);
        public int BlobPutCount { get; private set; }
        public int BlobGetCount { get; private set; }
        public Action<string>? BeforePut { get; set; }

        public Task EnsureDirAsync(string relPath, CancellationToken ct) => Task.CompletedTask;

        public Task<SettingsSyncEngine.RemoteBlob?> GetWithMetaAsync(string relPath, CancellationToken ct)
        {
            if (relPath.StartsWith(ImportedDictSyncService.NamespaceDir + "/" + ImportedDictSyncService.BlobsDir + "/", StringComparison.Ordinal))
                BlobGetCount++;
            return Task.FromResult(Files.GetValueOrDefault(relPath));
        }

        public Task PutAsync(string relPath, byte[] bytes, string contentType, CancellationToken ct)
        {
            BeforePut?.Invoke(relPath);
            if (relPath.StartsWith(ImportedDictSyncService.NamespaceDir + "/" + ImportedDictSyncService.BlobsDir + "/", StringComparison.Ordinal))
                BlobPutCount++;
            Files[relPath] = new SettingsSyncEngine.RemoteBlob(bytes.ToArray(), DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            return Task.CompletedTask;
        }

        private IEnumerable<string> Under(string rel) =>
            Files.Keys
                .Where(k => rel.Length == 0 || k.StartsWith(rel + "/", StringComparison.Ordinal))
                .Select(k => rel.Length == 0 ? k : k[(rel.Length + 1)..]);

        public Task<IReadOnlyList<string>> ListNamesAsync(string relPath, CancellationToken ct) =>
            Task.FromResult<IReadOnlyList<string>>(Under(relPath).Where(k => !k.Contains('/')).ToList());

        public Task<IReadOnlyList<string>> ListDirsAsync(string relPath, CancellationToken ct) =>
            Task.FromResult<IReadOnlyList<string>>(Under(relPath).Where(k => k.Contains('/')).Select(k => k[..k.IndexOf('/')]).Distinct().ToList());

        public Task DeleteAsync(string relPath, CancellationToken ct)
        {
            Files.Remove(relPath);
            return Task.CompletedTask;
        }
    }

    private static byte[] Utf8(string s) => new UTF8Encoding(false).GetBytes(s);

    private static void WriteDictFile(string dir, string fileName, string content, long mtimeMs)
    {
        Directory.CreateDirectory(dir);
        var path = Path.Combine(dir, fileName);
        File.WriteAllBytes(path, Utf8(content));
        File.SetLastWriteTimeUtc(path, DateTimeOffset.FromUnixTimeMilliseconds(mtimeMs).UtcDateTime);
    }

    // ---------------------------------------------------------------- 1. 独立开关默认关闭且不随同步和备份传播

    [Fact]
    public async Task ToggleDefaultsOffAndNeverPropagatesViaBackupOrSettingsSync()
    {
        var dataA = Sub("a", "data");
        var rimeA = Sub("a", "rime");
        var dictsA = Sub("a", "dicts");
        var dataB = Sub("b", "data");
        var rimeB = Sub("b", "rime");

        var prefsA = Path.Combine(dataA, "imported_dict_sync_prefs.json");
        var prefsB = Path.Combine(dataB, "imported_dict_sync_prefs.json");

        // 默认关闭
        Assert.False(ImportedDictSyncService.IsEnabled(prefsA));
        Assert.False(ImportedDictSyncService.IsEnabled(prefsB));
        Assert.Equal(0L, ImportedDictSyncService.GetLastSyncUnixMs(prefsA));

        // 源机开启并记录同步时间
        ImportedDictSyncService.SetEnabled(true, prefsA);
        ImportedDictSyncService.RecordLastSync("WebDAV", 1_700_000_000_000L, prefsA);
        Assert.True(ImportedDictSyncService.IsEnabled(prefsA));
        Assert.Equal("WebDAV", ImportedDictSyncService.GetLastSyncVia(prefsA));

        // 准备词库和进度文件
        File.WriteAllText(Path.Combine(dictsA, "术语.txt"), "量子\tliang zi\n");
        File.WriteAllText(Path.Combine(dataB, "imported_dict_sync_state.json"), "{\"version\":1}");
        File.WriteAllText(Path.Combine(dataB, "imported_dict_sync_state_cf.json"), "{\"version\":1}");
        File.WriteAllText(Path.Combine(dataB, "imported_dict_sync_state_od.json"), "{\"version\":1}");
        File.WriteAllText(Path.Combine(dataB, "imported_dict_sync_state_self_abc.json"), "{\"version\":1}");

        // 创建备份包：绝不含 imported_dict_sync_prefs.json，app/settings.json 也不含该开关
        var (zipBytes, _) = BackupService.CreateBackupZipBytes(rimeA, null, null, new AppSettings(), "PC-A", dictsDir: dictsA, includeImportedDicts: true);
        using (var zip = new ZipArchive(new MemoryStream(zipBytes), ZipArchiveMode.Read))
        {
            var names = zip.Entries.Select(e => e.FullName).ToList();
            Assert.DoesNotContain(names, n => n.Contains("imported_dict_sync_prefs", StringComparison.OrdinalIgnoreCase));
            using var sr = new StreamReader(zip.GetEntry("app/settings.json")!.Open(), Encoding.UTF8);
            var settingsJson = sr.ReadToEnd();
            Assert.DoesNotContain("ImportedDict", settingsJson.Replace("BackupImportedDicts", "", StringComparison.OrdinalIgnoreCase), StringComparison.OrdinalIgnoreCase);
        }

        // 目标机恢复备份：独立开关保持默认关闭（不随备份传播），同步进度被清理
        await BackupService.ImportBackupZipBytesAsync(zipBytes, rimeB, dataB, null, new AppSettings(), _ => { });
        Assert.False(ImportedDictSyncService.IsEnabled(prefsB));
        Assert.False(File.Exists(Path.Combine(dataB, "imported_dict_sync_state.json")));
        Assert.False(File.Exists(Path.Combine(dataB, "imported_dict_sync_state_cf.json")));
        Assert.False(File.Exists(Path.Combine(dataB, "imported_dict_sync_state_od.json")));
        Assert.False(File.Exists(Path.Combine(dataB, "imported_dict_sync_state_self_abc.json")));

        // 即使目标机原本已开启开关，ClearSyncProgress 也只清进度而不删本机开关
        ImportedDictSyncService.SetEnabled(true, prefsB);
        File.WriteAllText(Path.Combine(dataB, "imported_dict_sync_state.json"), "{\"version\":1}");
        WebDavService.ClearSyncProgress(dataB);
        Assert.True(ImportedDictSyncService.IsEnabled(prefsB));
        Assert.False(File.Exists(Path.Combine(dataB, "imported_dict_sync_state.json")));

        // 设置同步与 MoveSettings 均不包含开关文件
        var allSyncFiles = SettingsSyncEngine.Scopes.SelectMany(s => s.Files).ToList();
        Assert.DoesNotContain(allSyncFiles, f => f.Contains("imported_dict", StringComparison.OrdinalIgnoreCase));
        Assert.False(MoveSettings.Accepts("_imported_dicts_win/manifest.json"));
        Assert.False(MoveSettings.Accepts("imported_dict_sync_prefs.json"));
    }

    // ---------------------------------------------------------------- 2. 独立 Windows 命名空间与防安卓二进制混写

    [Fact]
    public async Task UsesIsolatedWindowsNamespaceAndBlocksAndroidLibImeBinary()
    {
        var store = new CountingMemStore();
        var dictsA = Sub("ns", "a", "dicts");
        var stateA = Path.Combine(Sub("ns", "a"), "state.json");
        var bakA = Sub("ns", "a", "bak");

        WriteDictFile(dictsA, "医学.txt", "阿司匹林\ta si pi lin\n", 1000L);
        WriteDictFile(dictsA, "五笔.codes", "aaaa\t0\t10\t工\n", 1000L);
        WriteDictFile(dictsA, "坏二进制.txt", "placeholder", 1000L);
        // 写入含 NUL 的伪造 LibIME 二进制内容，验证本机扫描不会上传污染云端
        File.WriteAllBytes(Path.Combine(dictsA, "坏二进制.txt"), [0x4C, 0x49, 0x42, 0x00, 0xFF, 0xFE, 0x01]);

        var resA = await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 2000L);
        Assert.Equal(2, resA.Uploaded);
        Assert.Equal(1, resA.Skipped);
        Assert.Contains(resA.WarningList, w => w.Contains("坏二进制"));

        // 所有远端路径均在 _imported_dicts_win/ 下，绝不触碰安卓 _imported_dicts/
        Assert.All(store.Files.Keys, k => Assert.StartsWith("_imported_dicts_win/", k));
        Assert.DoesNotContain(store.Files.Keys, k => k.StartsWith("_imported_dicts/", StringComparison.Ordinal));

        // 校验 manifest 明确声明 platform=windows, format=rime-text-v1
        var manifestText = Encoding.UTF8.GetString(store.Files["_imported_dicts_win/manifest.json"].Bytes);
        using (var doc = JsonDocument.Parse(manifestText))
        {
            Assert.Equal("windows", doc.RootElement.GetProperty("platform").GetString());
            Assert.Equal("rime-text-v1", doc.RootElement.GetProperty("format").GetString());
        }

        // 若远端清单被混入安卓 LibIME 清单（含 dictSha256），应直接报错拒绝，不改动本机
        var androidStore = new CountingMemStore();
        var androidManifest = """
            {
              "version": 1,
              "updatedAtMs": 3000,
              "dicts": {
                "安卓词库": {
                  "name": "安卓词库",
                  "revision": 1,
                  "dictSha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                  "dictSize": 128,
                  "dictBlob": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef.bin",
                  "enabled": true
                }
              }
            }
            """;
        androidStore.Files["_imported_dicts_win/manifest.json"] = new(Utf8(androidManifest), 3000L);
        var dictsB = Sub("ns", "b", "dicts");
        var stateB = Path.Combine(Sub("ns", "b"), "state.json");
        var bakB = Sub("ns", "b", "bak");

        var ex = await Assert.ThrowsAsync<InvalidOperationException>(() =>
            ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, androidStore, "PC-B", nowMs: 4000L));
        Assert.Contains("LibIME", ex.Message);
        Assert.Empty(Directory.GetFiles(dictsB));

        // 即使伪造了 Windows manifest，但 blob 实际内容为 LibIME 二进制（含 NUL），下载校验也必须拒绝写入
        var fakeBin = new byte[] { 0x00, 0x01, 0xFF, 0x88, 0x42 };
        var fakeSha = SettingsSyncEngine.Sha256Hex(fakeBin);
        var fakeBlobStore = new CountingMemStore();
        var winManifestWithBin = new ImportedDictSyncService.RemoteManifest(
            Version: 1,
            Platform: "windows",
            Format: "rime-text-v1",
            UpdatedAtMs: 5000L,
            Dicts: new Dictionary<string, ImportedDictSyncService.RemoteDictEntry>
            {
                ["伪装库"] = new(
                    Name: "伪装库",
                    Revision: 1,
                    WordsSha256: fakeSha,
                    WordsSize: fakeBin.Length,
                    WordsBlob: $"{fakeSha}.bin",
                    Enabled: true,
                    UpdatedAtMs: 5000L)
            });
        fakeBlobStore.Files["_imported_dicts_win/manifest.json"] = new(ImportedDictSyncService.SerializeManifest(winManifestWithBin), 5000L);
        fakeBlobStore.Files[$"_imported_dicts_win/blobs/{fakeSha}.bin"] = new(fakeBin, 5000L);

        var resBin = await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, fakeBlobStore, "PC-B", nowMs: 6000L);
        Assert.Equal(0, resBin.Downloaded);
        Assert.Equal(1, resBin.Skipped);
        Assert.False(File.Exists(Path.Combine(dictsB, "伪装库.txt")));
    }

    // ---------------------------------------------------------------- 3. 双向增量同步：纯拼音/纯编码/混合/启停零流量

    [Fact]
    public async Task SyncsWordsCodesMixedAndToggleWithoutReuploadingBlobs()
    {
        var store = new CountingMemStore();
        var dictsA = Sub("bi", "a", "dicts");
        var stateA = Path.Combine(Sub("bi", "a"), "state.json");
        var bakA = Sub("bi", "a", "bak");
        var dictsB = Sub("bi", "b", "dicts");
        var stateB = Path.Combine(Sub("bi", "b"), "state.json");
        var bakB = Sub("bi", "b", "bak");

        WriteDictFile(dictsA, "地名.txt", "布达佩斯\tbu da pei si\n", 1000L);
        WriteDictFile(dictsA, "音形.codes.off", "aaod\t1\t0\t腌\n", 1000L);
        WriteDictFile(dictsA, "混合.txt", "你好\tni hao\n", 1000L);
        WriteDictFile(dictsA, "混合.codes", "nh\t1\t5\t你好世界\n", 1000L);

        var rA1 = await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 2000L);
        Assert.Equal(3, rA1.Uploaded);
        Assert.Equal(4, store.BlobPutCount); // 2 txt + 2 codes

        var rB1 = await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 2100L);
        Assert.Equal(3, rB1.Downloaded);
        Assert.True(rB1.ChangedLocal);
        Assert.True(rB1.NeedsEngineReload);
        var listB = UserDictService.List(dictsB);
        Assert.Equal(3, listB.Count);
        Assert.True(listB.Single(d => d.Name == "地名").Enabled);
        Assert.False(listB.Single(d => d.Name == "音形").Enabled);
        Assert.Equal((1, 1), (listB.Single(d => d.Name == "混合").Words, listB.Single(d => d.Name == "混合").Codes));

        // 在 B 端停用「混合」并启用「音形」：应零 blob 传输
        var putsBefore = store.BlobPutCount;
        var getsBefore = store.BlobGetCount;
        UserDictService.SetEnabled("混合", false, dictsB);
        UserDictService.SetEnabled("音形", true, dictsB);

        var rB2 = await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 3000L);
        Assert.Equal(2, rB2.MetadataUpdated);
        Assert.Equal(putsBefore, store.BlobPutCount);
        Assert.Equal(getsBefore, store.BlobGetCount);

        var rA2 = await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 3100L);
        Assert.Equal(2, rA2.MetadataUpdated);
        Assert.True(rA2.NeedsEngineReload);
        Assert.Equal(putsBefore, store.BlobPutCount);
        Assert.Equal(getsBefore, store.BlobGetCount);

        var listA = UserDictService.List(dictsA);
        Assert.False(listA.Single(d => d.Name == "混合").Enabled);
        Assert.True(listA.Single(d => d.Name == "音形").Enabled);
    }

    // ---------------------------------------------------------------- 4. 冲突保护与优先保留用户数据

    [Fact]
    public async Task ConflictPreservesUserDataWithBackupsAndNonEmptyMerge()
    {
        var store = new CountingMemStore();
        var dictsA = Sub("cf", "a", "dicts");
        var stateA = Path.Combine(Sub("cf", "a"), "state.json");
        var bakA = Sub("cf", "a", "bak");
        var dictsB = Sub("cf", "b", "dicts");
        var stateB = Path.Combine(Sub("cf", "b"), "state.json");
        var bakB = Sub("cf", "b", "bak");

        // 初始同步基线
        WriteDictFile(dictsA, "常用.txt", "原始词\tyuan shi ci\n", 1000L);
        await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 1100L);
        await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 1200L);

        // 场景 1：A 与 B 同时改了「常用.txt」，A 较新先上传，B 同步时被 A 覆盖但必须保留 B 的本地备份
        WriteDictFile(dictsA, "常用.txt", "A的新词\ta de xin ci\n", 5000L);
        await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 5100L);

        WriteDictFile(dictsB, "常用.txt", "B的旧改\tb de jiu gai\n", 3000L);
        var rB = await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 5200L);
        Assert.Equal(1, rB.Downloaded);
        Assert.Equal(1, rB.BackedUp);
        Assert.Equal("A的新词\ta de xin ci\n", File.ReadAllText(Path.Combine(dictsB, "常用.txt")));
        var localBaks = Directory.GetFiles(bakB, "常用.*.local.txt.bak");
        Assert.Single(localBaks);
        Assert.Equal("B的旧改\tb de jiu gai\n", File.ReadAllText(localBaks[0]));

        // 场景 2：双端并发修改且 B 较新，B 胜出上传的同时把远端 A 的旧版也备份到 bakB
        WriteDictFile(dictsA, "常用.txt", "A的第二版\ta de er ban\n", 7000L);
        await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 7100L);

        WriteDictFile(dictsB, "常用.txt", "B的最新版\tb de zui xin\n", 9000L);
        var rB2 = await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 9100L);
        Assert.Equal(1, rB2.Uploaded);
        Assert.Equal(1, rB2.BackedUp);
        var remoteBaks = Directory.GetFiles(bakB, "常用.*.remote.txt.bak");
        Assert.Single(remoteBaks);
        Assert.Equal("A的第二版\ta de er ban\n", File.ReadAllText(remoteBaks[0]));

        // 场景 3：无基线首次合并，一端只有 .txt、另一端只有 .codes -> 非空合并保留双方数据
        var store2 = new CountingMemStore();
        var d1 = Sub("merge", "1", "dicts");
        var s1 = Path.Combine(Sub("merge", "1"), "state.json");
        var b1 = Sub("merge", "1", "bak");
        var d2 = Sub("merge", "2", "dicts");
        var s2 = Path.Combine(Sub("merge", "2"), "state.json");
        var b2 = Sub("merge", "2", "bak");

        WriteDictFile(d1, "专业.txt", "拼音词\tpin yin ci\n", 1000L);
        await ImportedDictSyncService.SyncAsync(d1, s1, b1, store2, "PC-1", nowMs: 1100L);

        WriteDictFile(d2, "专业.codes", "zy\t1\t0\t专业编码\n", 1200L);
        var rMerge = await ImportedDictSyncService.SyncAsync(d2, s2, b2, store2, "PC-2", nowMs: 1300L);
        Assert.Equal(1, rMerge.Downloaded);
        Assert.Equal(1, rMerge.Uploaded);
        Assert.True(File.Exists(Path.Combine(d2, "专业.txt")));
        Assert.True(File.Exists(Path.Combine(d2, "专业.codes")));
    }

    // ---------------------------------------------------------------- 5. 墓碑防复活、改后保留、删后重导、目录丢失恢复

    [Fact]
    public async Task TombstonePreventsResurrectionAllowsReimportAndProtectsLocalEdits()
    {
        var store = new CountingMemStore();
        var dictsA = Sub("tb", "a", "dicts");
        var stateA = Path.Combine(Sub("tb", "a"), "state.json");
        var bakA = Sub("tb", "a", "bak");
        var dictsB = Sub("tb", "b", "dicts");
        var stateB = Path.Combine(Sub("tb", "b"), "state.json");
        var bakB = Sub("tb", "b", "bak");
        var dictsC = Sub("tb", "c", "dicts");
        var stateC = Path.Combine(Sub("tb", "c"), "state.json");
        var bakC = Sub("tb", "c", "bak");

        WriteDictFile(dictsA, "临时.txt", "旧词\tjiu ci\n", 1000L);
        WriteDictFile(dictsA, "要改的.txt", "原词\tyuan ci\n", 1000L);
        await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 1100L);
        await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 1200L);

        // C 从未同步过，但本地持有同哈希旧副本
        WriteDictFile(dictsC, "临时.txt", "旧词\tjiu ci\n", 1000L);

        // A 删除两个词库 -> 写入墓碑
        File.Delete(Path.Combine(dictsA, "临时.txt"));
        File.Delete(Path.Combine(dictsA, "要改的.txt"));
        var rDel = await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 2000L);
        Assert.Equal(2, rDel.Deleted);

        // B 未改动「临时」（跟随删除且先留本地备份），但更新了「要改的」（晚于删除时间 -> 非破坏性保留并重生）
        WriteDictFile(dictsB, "要改的.txt", "更新词\tgeng xin ci\n", 3000L);
        var blocked = Path.Combine(bakB, "blocked");
        Directory.CreateDirectory(bakB);
        File.WriteAllText(blocked, "not a directory");
        var failed = await ImportedDictSyncService.SyncAsync(dictsB, stateB, blocked, store, "PC-B", nowMs: 3050L);
        Assert.Equal(0, failed.Deleted);
        Assert.Equal(0, failed.BackedUp);
        Assert.True(File.Exists(Path.Combine(dictsB, "临时.txt")));
        var rB = await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 3100L);
        Assert.Equal(1, rB.Deleted);
        Assert.Equal(1, failed.Uploaded);
        Assert.Equal(0, rB.Uploaded);
        Assert.Equal(1, rB.BackedUp);
        Assert.False(File.Exists(Path.Combine(dictsB, "临时.txt")));
        Assert.Single(Directory.GetFiles(bakB, "临时.*.local.txt.bak"));
        Assert.True(File.Exists(Path.Combine(dictsB, "要改的.txt")));

        // 未同步过的 C 持有与墓碑同哈希旧副本 -> 不复活也不强删本机
        var rC = await ImportedDictSyncService.SyncAsync(dictsC, stateC, bakC, store, "PC-C", nowMs: 3200L);
        Assert.True(File.Exists(Path.Combine(dictsC, "临时.txt")));
        Assert.Contains(rC.WarningList, w => w.Contains("临时"));

        // A 在同步墓碑后主动重新导入「临时」-> 允许重生上传
        WriteDictFile(dictsA, "临时.txt", "重导词\tchong dao ci\n", 4000L);
        var rRe = await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 4100L);
        Assert.Equal(1, rRe.Uploaded);
        var rB2 = await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 4200L);
        Assert.Equal(1, rB2.Downloaded);
        Assert.Equal("重导词\tchong dao ci\n", File.ReadAllText(Path.Combine(dictsB, "临时.txt")));

        // 整个词库目录被删（丢失）但 state 仍在 -> 不误判成批量删除，而是从云端恢复全部词库
        Directory.Delete(dictsB, recursive: true);
        var rRecover = await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 5000L);
        Assert.Equal(0, rRecover.Deleted);
        Assert.Equal(2, rRecover.Downloaded);
        Assert.True(File.Exists(Path.Combine(dictsB, "临时.txt")));
        Assert.True(File.Exists(Path.Combine(dictsB, "要改的.txt")));
    }

    // ---------------------------------------------------------------- 6. 并发 CAS、空文件保护、安全校验与限额

    [Fact]
    public async Task CasConflictBlocksStaleManifestOverwriteAndEmptyFileRestoresFromCloud()
    {
        var store = new CountingMemStore();
        var dictsA = Sub("cas", "a", "dicts");
        var stateA = Path.Combine(Sub("cas", "a"), "state.json");
        var bakA = Sub("cas", "a", "bak");
        var dictsB = Sub("cas", "b", "dicts");
        var stateB = Path.Combine(Sub("cas", "b"), "state.json");
        var bakB = Sub("cas", "b", "bak");

        WriteDictFile(dictsA, "词库1.txt", "一\tyi\n", 1000L);
        await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 1100L);

        // 模拟 B 在上传 blob 期间，A 并发更新了 manifest.json -> CAS 必须阻断并抛错，且保留 A 的最新 manifest
        WriteDictFile(dictsB, "词库2.txt", "二\ter\n", 2000L);
        var injected = false;
        store.BeforePut = rel =>
        {
            if (!injected && rel.StartsWith("_imported_dicts_win/blobs/", StringComparison.Ordinal))
            {
                injected = true;
                var concurrentManifest = ImportedDictSyncService.SerializeManifest(
                    new ImportedDictSyncService.RemoteManifest(UpdatedAtMs: 9999L, Dicts: new()));
                store.Files["_imported_dicts_win/manifest.json"] = new(concurrentManifest, 9999L);
            }
        };

        var ex = await Assert.ThrowsAsync<InvalidOperationException>(() =>
            ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 2100L));
        Assert.Contains("其他设备已更新", ex.Message);
        Assert.Contains("9999", Encoding.UTF8.GetString(store.Files["_imported_dicts_win/manifest.json"].Bytes));
        store.BeforePut = null;

        // 空文件保护：本机 0 字节文件绝不上传覆盖云端，若云端有存活版则自动恢复
        var storeEmpty = new CountingMemStore();
        var dEmptyA = Sub("empty", "a", "dicts");
        var sEmptyA = Path.Combine(Sub("empty", "a"), "state.json");
        var bEmptyA = Sub("empty", "a", "bak");
        var dEmptyB = Sub("empty", "b", "dicts");
        var sEmptyB = Path.Combine(Sub("empty", "b"), "state.json");
        var bEmptyB = Sub("empty", "b", "bak");

        WriteDictFile(dEmptyA, "保护.txt", "重要词\tzhong yao ci\n", 1000L);
        await ImportedDictSyncService.SyncAsync(dEmptyA, sEmptyA, bEmptyA, storeEmpty, "PC-A", nowMs: 1100L);

        File.WriteAllBytes(Path.Combine(dEmptyB, "保护.txt"), []);
        File.WriteAllBytes(Path.Combine(dEmptyB, "仅本机空.txt"), []);
        var rEmpty = await ImportedDictSyncService.SyncAsync(dEmptyB, sEmptyB, bEmptyB, storeEmpty, "PC-B", nowMs: 1200L);
        Assert.Equal(1, rEmpty.Downloaded);
        Assert.Equal(1, rEmpty.Skipped);
        Assert.Equal("重要词\tzhong yao ci\n", File.ReadAllText(Path.Combine(dEmptyB, "保护.txt")));
        Assert.DoesNotContain("仅本机空", Encoding.UTF8.GetString(storeEmpty.Files["_imported_dicts_win/manifest.json"].Bytes));
    }

    [Fact]
    public async Task ValidatesNamesHashesLimitsAndDuplicateToggles()
    {
        // 非法名称拦截（路径穿越、Windows 保留名、协议保留名、控制字符）
        Assert.False(ImportedDictSyncService.IsValidDictName(""));
        Assert.False(ImportedDictSyncService.IsValidDictName("../escape"));
        Assert.False(ImportedDictSyncService.IsValidDictName("a/b"));
        Assert.False(ImportedDictSyncService.IsValidDictName("a\\b"));
        Assert.False(ImportedDictSyncService.IsValidDictName("CON"));
        Assert.False(ImportedDictSyncService.IsValidDictName("nul.dict"));
        Assert.False(ImportedDictSyncService.IsValidDictName("code_place"));
        Assert.False(ImportedDictSyncService.IsValidDictName("bad:name"));
        Assert.True(ImportedDictSyncService.IsValidDictName("医学专业词库-v2"));

        // 同名词库残留双份启停文件 -> 选非空启用并清理重复副本；超限词库跳过
        var store = new CountingMemStore();
        var dicts = Sub("lim", "a", "dicts");
        var state = Path.Combine(Sub("lim", "a"), "state.json");
        var bak = Sub("lim", "a", "bak");

        WriteDictFile(dicts, "双份.txt", "有效\tyou xiao\n", 2000L);
        WriteDictFile(dicts, "双份.txt.off", "旧版\tjiu ban\n", 1000L);
        WriteDictFile(dicts, "超大.txt", new string('a', 512), 2000L);

        var tightLimits = new ImportedDictSyncService.Limits(MaxWordsFileBytes: 128, MaxDictCount: 5);
        var res = await ImportedDictSyncService.SyncAsync(dicts, state, bak, store, "PC-A", nowMs: 3000L, limits: tightLimits);
        Assert.Equal(1, res.Uploaded);
        Assert.Equal(1, res.Skipped);
        Assert.True(File.Exists(Path.Combine(dicts, "双份.txt")));
        Assert.False(File.Exists(Path.Combine(dicts, "双份.txt.off")));

        // 篡改远端 blob 哈希 -> 拒绝下载且不污染目标目录
        var blobKey = store.Files.Keys.Single(k => k.StartsWith("_imported_dicts_win/blobs/", StringComparison.Ordinal));
        store.Files[blobKey] = new(Utf8("被篡改的内容\n"), 4000L);
        var dictsB = Sub("lim", "b", "dicts");
        var stateB = Path.Combine(Sub("lim", "b"), "state.json");
        var bakB = Sub("lim", "b", "bak");
        var resTamper = await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 4100L);
        Assert.Equal(0, resTamper.Downloaded);
        Assert.Equal(1, resTamper.Skipped);
        Assert.False(File.Exists(Path.Combine(dictsB, "双份.txt")));
    }

    [Fact]
    public async Task DuplicateToggleFilePreservesPrimaryContentWhenRemoteDisablesAndStrategiesWork()
    {
        var store = new CountingMemStore();
        var dictsA = Sub("dup", "a", "dicts");
        var stateA = Path.Combine(Sub("dup", "a"), "state.json");
        var bakA = Sub("dup", "a", "bak");
        var dictsB = Sub("dup", "b", "dicts");
        var stateB = Path.Combine(Sub("dup", "b"), "state.json");
        var bakB = Sub("dup", "b", "bak");

        WriteDictFile(dictsA, "双份.txt", "新版\txin ban\n", 2000L);
        await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 2100L);
        await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 2200L);

        // B 本地异常残留一份旧的 .off，同时 A 在云端停用了该词库 -> B 应保留主文件内容转为 .off，而非用旧 .off 覆盖
        WriteDictFile(dictsB, "双份.txt.off", "脏旧版\tzang jiu ban\n", 1000L);
        UserDictService.SetEnabled("双份", false, dictsA);
        await ImportedDictSyncService.SyncAsync(dictsA, stateA, bakA, store, "PC-A", nowMs: 3000L);

        var rB = await ImportedDictSyncService.SyncAsync(dictsB, stateB, bakB, store, "PC-B", nowMs: 3100L);
        Assert.Equal(1, rB.MetadataUpdated);
        Assert.False(File.Exists(Path.Combine(dictsB, "双份.txt")));
        Assert.Equal("新版\txin ban\n", File.ReadAllText(Path.Combine(dictsB, "双份.txt.off")));

        // 冲突策略 PreferRemote：以云端为准并备份本地不同内容
        WriteDictFile(dictsB, "双份.txt.off", "本地改动\tben di gai dong\n", 9000L);
        var rPreferRemote = await ImportedDictSyncService.SyncAsync(
            dictsB, stateB, bakB, store, "PC-B", nowMs: 9100L,
            strategy: SettingsSyncEngine.ConflictStrategy.PreferRemote);
        Assert.Equal(1, rPreferRemote.Downloaded);
        Assert.Equal(1, rPreferRemote.BackedUp);
        Assert.Equal("新版\txin ban\n", File.ReadAllText(Path.Combine(dictsB, "双份.txt.off")));
    }

    // ---------------------------------------------------------------- 7. 只同步导入词库动作调度与回落

    [Fact]
    public async Task SyncImportedDictsOnlyFallbackRespectsCancelAndRecordsVia()
    {
        var dummyPrimary = new ImportedDictSyncService.SyncResult(Uploaded: 1);
        var dummyBackup = new ImportedDictSyncService.SyncResult(Downloaded: 2);
        string? recordedVia = null;

        // 主通道成功
        var ok = await WebDavService.ExecuteImportedDictsWithFallbackAsync(
            hasPrimary: true,
            hasBackup: true,
            runPrimary: _ => Task.FromResult(dummyPrimary),
            runBackup: _ => throw new InvalidOperationException("should not run"),
            recordLastSync: v => recordedVia = v,
            primaryVia: "Cloudflare",
            backupVia: "WebDAV",
            backupFallbackVia: "备用 WebDAV");
        Assert.Equal("Cloudflare", ok.Via);
        Assert.Equal("Cloudflare", recordedVia);

        // 主通道失败回落备用
        recordedVia = null;
        var fb = await WebDavService.ExecuteImportedDictsWithFallbackAsync(
            hasPrimary: true,
            hasBackup: true,
            runPrimary: _ => Task.FromException<ImportedDictSyncService.SyncResult>(new InvalidOperationException("down")),
            runBackup: _ => Task.FromResult(dummyBackup),
            recordLastSync: v => recordedVia = v,
            primaryVia: "OneDrive",
            backupVia: "WebDAV",
            backupFallbackVia: "备用 WebDAV");
        Assert.Equal("备用 WebDAV", fb.Via);
        Assert.Equal("备用 WebDAV", recordedVia);
        Assert.Equal(2, fb.Downloaded);

        // 取消绝不触发备用回落
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        var backupCalls = 0;
        await Assert.ThrowsAsync<OperationCanceledException>(() =>
            WebDavService.ExecuteImportedDictsWithFallbackAsync(
                hasPrimary: true,
                hasBackup: true,
                runPrimary: ct => { ct.ThrowIfCancellationRequested(); return Task.FromResult(dummyPrimary); },
                runBackup: _ => { backupCalls++; return Task.FromResult(dummyBackup); },
                recordLastSync: _ => { },
                ct: cts.Token));
        Assert.Equal(0, backupCalls);
    }
}
