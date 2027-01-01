using System.Buffers.Binary;
using System.IO;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class BackupSecretsTests
{
    private static bool ContainsBytes(byte[] haystack, byte[] needle) =>
        needle.Length > 0 && haystack.AsSpan().IndexOf(needle) >= 0;

    private static bool ContainsUtf8(byte[] haystack, string needle) =>
        ContainsBytes(haystack, Encoding.UTF8.GetBytes(needle));

    [Fact]
    public void SealAndOpenRoundTrip()
    {
        var plain = Encoding.UTF8.GetBytes("{\"v\":1,\"platform\":\"windows\",\"pair\":\"ABCD-EFGH-JKLM-NPQR-STVW-XYZ2\"}");
        var blob = BackupSecrets.Seal(plain, "strong-pass-123");

        Assert.Equal(5 + 4 + 16 + 12 + plain.Length + 16, blob.Length);
        Assert.Equal("IFBS1", Encoding.ASCII.GetString(blob, 0, 5));
        Assert.Equal(BackupSecrets.DefaultIterations, BinaryPrimitives.ReadInt32BigEndian(blob.AsSpan(5, 4)));

        var opened = BackupSecrets.Open(blob, "strong-pass-123");
        Assert.NotNull(opened);
        Assert.Equal(plain, opened);

        // 空明文也应支持封开
        var emptyBlob = BackupSecrets.Seal([], "strong-pass-123", new byte[16], new byte[12], 1000);
        var openedEmpty = BackupSecrets.Open(emptyBlob, "strong-pass-123");
        Assert.NotNull(openedEmpty);
        Assert.Empty(openedEmpty!);
    }

    [Fact]
    public void OpenWithWrongPasswordReturnsNull()
    {
        var plain = "secret-payload"u8.ToArray();
        var blob = BackupSecrets.Seal(plain, "correct-password");

        Assert.Null(BackupSecrets.Open(blob, "wrong-password"));
        Assert.Null(BackupSecrets.Open(blob, "correct-passwor"));
        Assert.Null(BackupSecrets.Open(blob, ""));
    }

    [Fact]
    public void OpenWithTamperedByteReturnsNull()
    {
        var plain = "hello-ifboard-secrets"u8.ToArray();
        var salt = Enumerable.Range(0, 16).Select(i => (byte)i).ToArray();
        var iv = Enumerable.Range(16, 12).Select(i => (byte)i).ToArray();
        // 使用较低迭代次数覆盖多个偏移位置，确保篡改任意字节都能被 GCM 认证拦截
        var blob = BackupSecrets.Seal(plain, "pass1234", salt, iv, 1000);

        // 篡改迭代次数（仍在 1..5000000 内，触发 AAD 与密钥校验失败）、salt、iv、密文、tag
        int[] offsets = [8, 9, 24, 25, 36, 37, 37 + plain.Length / 2, blob.Length - 16, blob.Length - 1];
        foreach (var idx in offsets)
        {
            var copy = blob.ToArray();
            copy[idx] ^= 0x01;
            Assert.Null(BackupSecrets.Open(copy, "pass1234"));
        }
    }

    [Fact]
    public void OpenWithMalformedFormatThrowsInvalidDataException()
    {
        // 空或长度不足（最小 53 字节）
        Assert.Throws<InvalidDataException>(() => BackupSecrets.Open([], "pass1234"));
        Assert.Throws<InvalidDataException>(() => BackupSecrets.Open(new byte[52], "pass1234"));

        var salt = new byte[16];
        var iv = new byte[12];
        var valid = BackupSecrets.Seal("ok"u8.ToArray(), "pass1234", salt, iv, 1000);

        // 魔数损坏
        var badMagic = valid.ToArray();
        badMagic[0] = (byte)'X';
        Assert.Throws<InvalidDataException>(() => BackupSecrets.Open(badMagic, "pass1234"));

        // 迭代次数 = 0
        var zeroIter = valid.ToArray();
        BinaryPrimitives.WriteInt32BigEndian(zeroIter.AsSpan(5, 4), 0);
        Assert.Throws<InvalidDataException>(() => BackupSecrets.Open(zeroIter, "pass1234"));

        // 迭代次数 < 0
        var negIter = valid.ToArray();
        BinaryPrimitives.WriteInt32BigEndian(negIter.AsSpan(5, 4), -1);
        Assert.Throws<InvalidDataException>(() => BackupSecrets.Open(negIter, "pass1234"));

        // 迭代次数超过 5000000
        var hugeIter = valid.ToArray();
        BinaryPrimitives.WriteInt32BigEndian(hugeIter.AsSpan(5, 4), 5_000_001);
        Assert.Throws<InvalidDataException>(() => BackupSecrets.Open(hugeIter, "pass1234"));
    }

    [Fact]
    public void ChinesePasswordWorks()
    {
        var plain = "中文明文内容：测试跨设备恢复"u8.ToArray();
        var pwd = "我的中文备份密码！2026";
        var blob = BackupSecrets.Seal(plain, pwd);

        var opened = BackupSecrets.Open(blob, pwd);
        Assert.NotNull(opened);
        Assert.Equal(plain, opened);
        Assert.Null(BackupSecrets.Open(blob, "我的中文备份密码！2025"));
    }

    [Fact]
    public void DeterministicSealMatchesFormatHeaderForCrossPlatformVector()
    {
        // 预留的确定性入口测试：固定 salt、iv 与迭代次数可直接与安卓端向量比对
        var plain = "test-vector"u8.ToArray();
        var salt = new byte[16];
        var iv = new byte[12];
        for (var i = 0; i < salt.Length; i++) salt[i] = (byte)(i + 1);
        for (var i = 0; i < iv.Length; i++) iv[i] = (byte)(0xA0 + i);

        var blob1 = BackupSecrets.Seal(plain, "vector-pass", salt, iv, 1000);
        var blob2 = BackupSecrets.Seal(plain, "vector-pass", salt, iv, 1000);

        Assert.Equal(blob1, blob2);
        Assert.Equal("IFBS1"u8.ToArray(), blob1[..5]);
        Assert.Equal(1000, BinaryPrimitives.ReadInt32BigEndian(blob1.AsSpan(5, 4)));
        Assert.Equal(salt, blob1[9..25]);
        Assert.Equal(iv, blob1[25..37]);
        Assert.Equal(plain, BackupSecrets.Open(blob1, "vector-pass"));
    }

    /// <summary>安卓的 BackupSecretsTest 里是同一份样例</summary>
    [Fact]
    public void FormatIsTheSameAsOnAndroid()
    {
        var salt = Enumerable.Range(0, 16).Select(i => (byte)i).ToArray();
        var iv = Enumerable.Range(100, 12).Select(i => (byte)i).ToArray();
        var blob = BackupSecrets.Seal("{\"v\":1}"u8.ToArray(), "备份密码1", salt, iv, 1000);
        Assert.Equal(
            "4946425331000003e8000102030405060708090a0b0c0d0e0f6465666768696a6b6c6d6e6f9a6089d1e0902504d9680c5c0eb86e4134b255d0c62162",
            Convert.ToHexString(blob).ToLowerInvariant());
    }

    [Fact]
    public void NothingToAskWhenSyncWasNeverSetUp()
    {
        Assert.True(BackupSecrets.BuildPayload(new AppSettings(), null, new WebDavConfig(), null).IsEmpty);
        Assert.False(BackupSecrets.BuildPayload(new AppSettings(), "2345-6789-ABCD-EFGH-JKLM-NPQR", null, null).IsEmpty);
    }

    [Fact]
    public void BackupWithoutSecretsHasNoSecretsEntryAndNoPairingCode()
    {
        var tmp = Directory.CreateTempSubdirectory("ifb-sec-off-").FullName;
        try
        {
            var rime = Directory.CreateDirectory(Path.Combine(tmp, "rime")).FullName;
            File.WriteAllText(Path.Combine(rime, "default.custom.yaml"), "patch:\n  menu/page_size: 7\n");

            const string pairCode = "ABCD-EFGH-JKLM-NPQR-STVW-XYZ2";
            var settings = new AppSettings
            {
                FontPoint = 16,
                ClipSyncDeviceId = "pc-source-device-99",
                ClipPairProtected = "DPAPI-OPAQUE-PAIR-BLOB",
                SelfHostedRelayUrl = "https://relay.example.org/ifboard/super-secret-relay-key"
            };

            var (zipBytes, summary) = BackupService.CreateBackupZipBytes(
                rime, null, "dev-src", settings, "SrcPC", new DateTime(2026, 12, 28, 21, 0, 0));

            Assert.False(summary.HasSecrets);
            Assert.Null(BackupSecrets.TryReadSecretsBlob(zipBytes));
            Assert.False(ContainsUtf8(zipBytes, pairCode));
            Assert.False(ContainsUtf8(zipBytes, "DPAPI-OPAQUE-PAIR-BLOB"));
            Assert.False(ContainsUtf8(zipBytes, "super-secret-relay-key"));
            Assert.False(ContainsUtf8(zipBytes, "pc-source-device-99"));

            using var zip = new ZipArchive(new MemoryStream(zipBytes), ZipArchiveMode.Read);
            Assert.Null(zip.GetEntry(BackupSecrets.EntryName));

            using var mr = new StreamReader(zip.GetEntry("manifest.json")!.Open(), Encoding.UTF8);
            var manifestText = mr.ReadToEnd();
            using var mdoc = JsonDocument.Parse(manifestText);
            Assert.False(mdoc.RootElement.TryGetProperty("has_secrets", out _));
            Assert.DoesNotContain(BackupSecrets.EntryName, manifestText);
        }
        finally
        {
            try { Directory.Delete(tmp, recursive: true); } catch { }
        }
    }

    [Fact]
    public void BackupWithSecretsEncryptsCredentialsAndOmitsDeviceIdFromPayload()
    {
        var tmp = Directory.CreateTempSubdirectory("ifb-sec-on-").FullName;
        try
        {
            var rime = Directory.CreateDirectory(Path.Combine(tmp, "rime")).FullName;
            File.WriteAllText(Path.Combine(rime, "default.custom.yaml"), "patch:\n  menu/page_size: 7\n");

            const string backupPwd = "my-backup-pass-2026";
            const string pairCode = "ABCD-EFGH-JKLM-NPQR-STVW-XYZ2";
            const string selfRelay = "https://relay.example.org/ifboard/secret-instance-key-123456";
            const string davPass = "dav-super-secret-pass";
            const string odToken = "{\"cid\":\"custom-cid-001\",\"rt\":\"refresh-token-xyz-987\",\"acct\":\"user@example.com\"}";
            const string srcDeviceId = "pc-unique-src-id-777";

            var settings = new AppSettings
            {
                FontPoint = 18,
                ClipSyncDeviceId = srcDeviceId,
                ClipPairProtected = "DPAPI-MUST-NOT-LEAK",
                SyncMethod = SyncPolicy.MethodSelfHosted,
                SyncBackup = SyncPolicy.BackupWebDav,
                RelayUrl = "https://worker.example.workers.dev",
                SelfHostedRelayUrl = selfRelay,
                OneDriveClientId = "custom-cid-001"
            };
            var dav = new WebDavConfig
            {
                Url = "https://dav.example.com/dav",
                User = "alice@example.com",
                Password = davPass,
                Dir = "IfboardCustom",
                LastSyncUnixMs = 123456789L
            };

            var payload = BackupSecrets.BuildPayload(settings, pairCode, dav, odToken);
            var (zipBytes, summary) = BackupService.CreateBackupZipBytes(
                rime, null, "dev-src", settings, "SrcPC", new DateTime(2026, 12, 28, 21, 5, 0),
                secrets: payload, secretsPassword: backupPwd);

            Assert.True(summary.HasSecrets);

            // 直接在 zip 原始字节里搜不到配对码、密码、令牌与设备号
            string[] mustNotAppear = [pairCode, backupPwd, davPass, "refresh-token-xyz-987", "secret-instance-key-123456", "DPAPI-MUST-NOT-LEAK", srcDeviceId];
            foreach (var secret in mustNotAppear)
                Assert.False(ContainsUtf8(zipBytes, secret), $"ZIP 原始字节中不应出现敏感内容：{secret}");

            using (var zip = new ZipArchive(new MemoryStream(zipBytes), ZipArchiveMode.Read))
            {
                Assert.NotNull(zip.GetEntry(BackupSecrets.EntryName));

                // 解压每个条目，确认里面都没有明文配对码或备份密码
                foreach (var entry in zip.Entries)
                {
                    using var es = entry.Open();
                    using var buf = new MemoryStream();
                    es.CopyTo(buf);
                    var raw = buf.ToArray();
                    foreach (var secret in mustNotAppear)
                        Assert.False(ContainsUtf8(raw, secret), $"条目 {entry.FullName} 不应包含敏感明文");
                }

                // manifest.json 只标 has_secrets: true，files 中不列 secrets.bin
                using var mr = new StreamReader(zip.GetEntry("manifest.json")!.Open(), Encoding.UTF8);
                using var mdoc = JsonDocument.Parse(mr.ReadToEnd());
                Assert.True(mdoc.RootElement.GetProperty("has_secrets").GetBoolean());
                var files = mdoc.RootElement.GetProperty("files").EnumerateArray().Select(e => e.GetString()).ToList();
                Assert.DoesNotContain(BackupSecrets.EntryName, files);
            }

            // 解开 secrets.bin 校验明文 JSON：包含全部凭据，但绝不含设备号
            var secretsBlob = BackupSecrets.TryReadSecretsBlob(zipBytes);
            Assert.NotNull(secretsBlob);
            Assert.Null(BackupSecrets.Open(secretsBlob!, "wrong-pass"));

            var plainBytes = BackupSecrets.Open(secretsBlob!, backupPwd);
            Assert.NotNull(plainBytes);
            var plainJson = Encoding.UTF8.GetString(plainBytes!);
            Assert.DoesNotContain(srcDeviceId, plainJson);
            Assert.DoesNotContain("ClipSyncDeviceId", plainJson, StringComparison.OrdinalIgnoreCase);
            Assert.DoesNotContain("installation.yaml", plainJson, StringComparison.OrdinalIgnoreCase);
            Assert.DoesNotContain("relay-devices.txt", plainJson, StringComparison.OrdinalIgnoreCase);

            var parsed = BackupSecrets.ParsePayload(plainBytes!);
            Assert.Equal(1, parsed.Version);
            Assert.Equal("windows", parsed.Platform);
            Assert.Equal(pairCode, parsed.Pair);
            Assert.Equal(selfRelay, parsed.SelfHostedRelayUrl);
            Assert.Equal(SyncPolicy.MethodSelfHosted, parsed.SyncMethod);
            Assert.Equal(SyncPolicy.BackupWebDav, parsed.SyncBackup);
            Assert.Equal("https://worker.example.workers.dev", parsed.RelayUrl);
            Assert.Equal("custom-cid-001", parsed.OneDriveClientId);
            Assert.Equal(odToken, parsed.OneDrive);
            Assert.NotNull(parsed.WebDav);
            Assert.Equal("https://dav.example.com/dav", parsed.WebDav!.Url);
            Assert.Equal("alice@example.com", parsed.WebDav.User);
            Assert.Equal(davPass, parsed.WebDav.Password);
            Assert.Equal("IfboardCustom", parsed.WebDav.Dir);
        }
        finally
        {
            try { Directory.Delete(tmp, recursive: true); } catch { }
        }
    }

    [Fact]
    public void OmittedOptionalFieldsAreNotWrittenToSecretsJson()
    {
        var payload = BackupSecrets.BuildPayload(new AppSettings(), pairingCode: null, webDav: new WebDavConfig(), oneDriveTokenJson: null);
        var json = Encoding.UTF8.GetString(BackupSecrets.SerializePayload(payload));

        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        Assert.Equal(1, root.GetProperty("v").GetInt32());
        Assert.Equal("windows", root.GetProperty("platform").GetString());
        Assert.False(root.TryGetProperty("pair", out _));
        Assert.False(root.TryGetProperty("selfHostedRelayUrl", out _));
        Assert.False(root.TryGetProperty("webdav", out _));
        Assert.False(root.TryGetProperty("onedrive", out _));
        Assert.False(root.TryGetProperty("syncMethod", out _));
        Assert.False(root.TryGetProperty("syncBackup", out _));
        Assert.False(root.TryGetProperty("relayUrl", out _));
        Assert.False(root.TryGetProperty("oneDriveClientId", out _));
    }

    [Fact]
    public async Task RestoreSkipKeepsLocalCredentialsAndRestoreDecryptedAppliesBackupKeepingLocalDeviceId()
    {
        var tmp = Directory.CreateTempSubdirectory("ifb-sec-restore-").FullName;
        try
        {
            var rimeA = Directory.CreateDirectory(Path.Combine(tmp, "rimeA")).FullName;
            File.WriteAllText(Path.Combine(rimeA, "default.custom.yaml"), "patch:\n  menu/page_size: 9\n");

            const string backupPwd = "restore-pass-888";
            const string backupPair = "2345-6789-ABCD-EFGH-JKLM-NPQR";
            const string backupSelfRelay = "https://from-a.example.org/ifboard/key-from-a";
            const string backupOd = "{\"cid\":\"cid-a\",\"rt\":\"rt-from-a\",\"acct\":\"a@example.com\"}";

            var settingsA = new AppSettings
            {
                FontPoint = 19,
                ClipSyncDeviceId = "pc-device-A",
                SyncMethod = SyncPolicy.MethodSelfHosted,
                SyncBackup = SyncPolicy.BackupOneDrive,
                RelayUrl = "https://relay-a.workers.dev",
                SelfHostedRelayUrl = backupSelfRelay,
                OneDriveClientId = "cid-a"
            };
            var davA = new WebDavConfig
            {
                Url = "https://dav-a.example.com/dav",
                User = "user-a",
                Password = "pass-a",
                Dir = "IfboardA",
                LastSyncUnixMs = 987654321L
            };
            var payloadA = BackupSecrets.BuildPayload(settingsA, backupPair, davA, backupOd);
            var (zipBytes, _) = BackupService.CreateBackupZipBytes(
                rimeA, null, "dev-A", settingsA, "PC-A",
                secrets: payloadA, secretsPassword: backupPwd);

            // 场景 1：恢复时选择「跳过这部分」——本机配对和同步方式完全不变
            var rimeSkip = Directory.CreateDirectory(Path.Combine(tmp, "rimeSkip")).FullName;
            var dataSkip = Directory.CreateDirectory(Path.Combine(tmp, "dataSkip")).FullName;
            var localB1 = new AppSettings
            {
                FontPoint = 12,
                ClipSyncDeviceId = "pc-local-B",
                ClipPairProtected = "DPAPI-LOCAL-B",
                SyncMethod = SyncPolicy.MethodWebDav,
                SyncBackup = SyncPolicy.BackupNone,
                RelayUrl = "https://local-b.workers.dev",
                SelfHostedRelayUrl = "https://local-b.example.org/ifboard/key-b",
                OneDriveClientId = "cid-local-b"
            };
            AppSettings? savedSkip = null;
            string? pairCalledSkip = null;
            WebDavConfig? davCalledSkip = null;
            string? odCalledSkip = null;

            var skipRes = await BackupService.ImportBackupZipBytesAsync(
                zipBytes, rimeSkip, dataSkip, null, localB1,
                s => savedSkip = s,
                restoredSecrets: null,
                savePairing: p => pairCalledSkip = p,
                saveWebDav: d => davCalledSkip = d,
                saveOneDrive: o => odCalledSkip = o);

            Assert.False(skipRes.SecretsRestored);
            Assert.NotNull(savedSkip);
            Assert.Equal(19, savedSkip!.FontPoint);
            Assert.Equal("pc-local-B", savedSkip.ClipSyncDeviceId);
            Assert.Equal("DPAPI-LOCAL-B", savedSkip.ClipPairProtected);
            Assert.Equal(SyncPolicy.MethodWebDav, savedSkip.SyncMethod);
            Assert.Equal(SyncPolicy.BackupNone, savedSkip.SyncBackup);
            Assert.Equal("https://local-b.workers.dev", savedSkip.RelayUrl);
            Assert.Equal("https://local-b.example.org/ifboard/key-b", savedSkip.SelfHostedRelayUrl);
            Assert.Equal("cid-local-b", savedSkip.OneDriveClientId);
            Assert.Null(pairCalledSkip);
            Assert.Null(davCalledSkip);
            Assert.Null(odCalledSkip);

            // 场景 2：输入密码解开后恢复——换成备份里的配对与同步方式，但设备号仍是本机的
            var secretsBlob = BackupSecrets.TryReadSecretsBlob(zipBytes);
            Assert.NotNull(secretsBlob);
            var decryptedBytes = BackupSecrets.Open(secretsBlob!, backupPwd);
            Assert.NotNull(decryptedBytes);
            var decryptedPayload = BackupSecrets.ParsePayload(decryptedBytes!);

            var rimeApply = Directory.CreateDirectory(Path.Combine(tmp, "rimeApply")).FullName;
            var dataApply = Directory.CreateDirectory(Path.Combine(tmp, "dataApply")).FullName;
            var localB2 = new AppSettings
            {
                FontPoint = 12,
                ClipSyncDeviceId = "pc-local-B",
                ClipPairProtected = "DPAPI-LOCAL-B",
                SyncMethod = SyncPolicy.MethodWebDav,
                SyncBackup = SyncPolicy.BackupNone,
                RelayUrl = "https://local-b.workers.dev",
                SelfHostedRelayUrl = "https://local-b.example.org/ifboard/key-b",
                OneDriveClientId = "cid-local-b"
            };
            AppSettings? savedApply = null;
            string? pairCalledApply = null;
            WebDavConfig? davCalledApply = null;
            string? odCalledApply = null;

            var applyRes = await BackupService.ImportBackupZipBytesAsync(
                zipBytes, rimeApply, dataApply, null, localB2,
                s => savedApply = s,
                restoredSecrets: decryptedPayload,
                savePairing: p => pairCalledApply = p,
                saveWebDav: d => davCalledApply = d,
                saveOneDrive: o => odCalledApply = o);

            Assert.True(applyRes.SecretsRestored);
            Assert.NotNull(savedApply);
            Assert.Equal(19, savedApply!.FontPoint);
            // 设备号绝不被覆盖
            Assert.Equal("pc-local-B", savedApply.ClipSyncDeviceId);
            // 同步方式换成了备份里的
            Assert.Equal(SyncPolicy.MethodSelfHosted, savedApply.SyncMethod);
            Assert.Equal(SyncPolicy.BackupOneDrive, savedApply.SyncBackup);
            Assert.Equal("https://relay-a.workers.dev", savedApply.RelayUrl);
            Assert.Equal(backupSelfRelay, savedApply.SelfHostedRelayUrl);
            Assert.Equal("cid-a", savedApply.OneDriveClientId);
            // 配对、WebDAV、OneDrive 均已交给保存回调重新落盘，且 WebDAV 同步时间戳已清零
            Assert.Equal(backupPair, pairCalledApply);
            Assert.NotNull(davCalledApply);
            Assert.Equal("https://dav-a.example.com/dav", davCalledApply!.Url);
            Assert.Equal("user-a", davCalledApply.User);
            Assert.Equal("pass-a", davCalledApply.Password);
            Assert.Equal("IfboardA", davCalledApply.Dir);
            Assert.Equal(0, davCalledApply.LastSyncUnixMs);
            Assert.Equal(backupOd, odCalledApply);
        }
        finally
        {
            try { Directory.Delete(tmp, recursive: true); } catch { }
        }
    }

    private static async Task WithDirsAsync(Func<string, string, Task> body)
    {
        var tmp = Directory.CreateTempSubdirectory("ifb-sec-").FullName;
        try { await body(Directory.CreateDirectory(Path.Combine(tmp, "rime")).FullName, Directory.CreateDirectory(Path.Combine(tmp, "data")).FullName); }
        finally { Directory.Delete(tmp, recursive: true); }
    }

    /// <summary>备份里没有的登录也清掉，和安卓一样整组换</summary>
    [Fact]
    public Task MissingLoginsAreClearedAsAGroup() => WithDirsAsync(async (rime, data) =>
    {
        var from = new AppSettings { FontPoint = 19, SyncMethod = SyncPolicy.MethodWebDav };
        var payload = BackupSecrets.BuildPayload(from, null, null, null);
        var (zip, _) = BackupService.CreateBackupZipBytes(rime, null, "dev-A", from, "PC-A");
        AppSettings? saved = null;
        var dav = new List<WebDavConfig?>();
        var od = new List<string?>();
        await BackupService.ImportBackupZipBytesAsync(zip, rime, data, null, new AppSettings { ClipPairProtected = "LOCAL" },
            s => saved = s, restoredSecrets: payload, saveWebDav: dav.Add, saveOneDrive: od.Add);
        Assert.Null(saved!.ClipPairProtected);
        Assert.Null(Assert.Single(dav));
        Assert.Null(Assert.Single(od));
    });

    /// <summary>没换成的恢复不能冲掉上一份「换回」</summary>
    [Fact]
    public Task UndoIsOnlyKeptWhenSomethingIsReplaced() => WithDirsAsync(async (rime, data) =>
    {
        var kept = 0;
        var payload = BackupSecrets.BuildPayload(new AppSettings(), "x", null, null);
        await Assert.ThrowsAnyAsync<Exception>(() => BackupService.ImportBackupZipBytesAsync([1, 2, 3], rime, data, null, new AppSettings(),
            _ => { }, restoredSecrets: payload, beforeSecrets: () => kept++));
        Assert.Equal(0, kept);
        var (zip, _) = BackupService.CreateBackupZipBytes(rime, null, "dev-A", new AppSettings(), "PC-A");
        await BackupService.ImportBackupZipBytesAsync(zip, rime, data, null, new AppSettings(),
            _ => Assert.Equal(1, kept), restoredSecrets: payload, beforeSecrets: () => kept++);
        Assert.Equal(1, kept);
    });

    /// <summary>手机的备份：不用输密码就说清楚，硬塞进来也不动本机</summary>
    [Fact]
    public Task PhoneBackupIsRefused() => WithDirsAsync(async (rime, data) =>
    {
        using var ms = new MemoryStream();
        using (var z = new System.IO.Compression.ZipArchive(ms, System.IO.Compression.ZipArchiveMode.Create, true))
            foreach (var n in new[] { "metadata.json", BackupSecrets.EntryName })
                using (var w = new StreamWriter(z.CreateEntry(n).Open())) w.Write("{}");
        Assert.Contains("安卓备份", Assert.Throws<InvalidOperationException>(() => BackupSecrets.TryReadSecretsBlob(ms.ToArray())).Message);
        var phone = BackupSecrets.ParsePayload("{\"v\":1,\"platform\":\"android\"}"u8.ToArray());
        var saved = false;
        await Assert.ThrowsAsync<InvalidOperationException>(() => BackupService.ImportBackupZipBytesAsync(ms.ToArray(), rime, data, null, new AppSettings(),
            _ => saved = true, restoredSecrets: phone));
        Assert.False(saved);
    });
}
