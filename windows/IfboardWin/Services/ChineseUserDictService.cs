using System.IO;
using System.Text;
using System.Text.RegularExpressions;

namespace IfboardWin.Services;

/// <summary>
/// 查看、删除中文里打过的词（与安卓端 ChineseUserDict.kt 行为一致）：
///  · 读：sync/&lt;本机&gt;/&lt;词库&gt;.userdb.txt，只列两个字以上且含汉字的词；
///  · 删：往临时目录 ifboard-delete 写一份负次数快照（c=-(count+1)），让引擎 /sync 合并，用完即删临时目录。
/// </summary>
public static partial class ChineseUserDictService
{
    public const string Suffix = ".userdb.txt";
    public const string DeleteDirName = "ifboard-delete";

    public sealed record Word(string Text, int Count);
    internal sealed record Row(string Db, string Code, string Text, int Count);

    [GeneratedRegex(@"c=(-?\d+)", RegexOptions.CultureInvariant)]
    private static partial Regex CountRegex();

    public static string OwnDir(string? syncRoot = null, string? deviceId = null)
    {
        var root = string.IsNullOrWhiteSpace(syncRoot) ? WebDavService.GetSyncRoot() : syncRoot;
        var id = string.IsNullOrWhiteSpace(deviceId) ? WebDavService.ResolveDeviceId(root) : deviceId;
        return Path.Combine(root, id);
    }

    /// <summary>快照还没有，或本地 .userdb 在上次导出之后又变过（超过 60 秒）</summary>
    public static bool IsStale(string rimeUserDir, string ownDir)
    {
        if (!Directory.Exists(rimeUserDir)) return false;
        var dbs = Directory.EnumerateDirectories(rimeUserDir, "*.userdb")
            .Where(d => !string.Equals(Path.GetFileName(d), "ifb_learn.userdb", StringComparison.OrdinalIgnoreCase))
            .ToList();
        if (dbs.Count == 0) return false;

        foreach (var db in dbs)
        {
            var snap = Path.Combine(ownDir, Path.GetFileName(db) + ".txt");
            if (!File.Exists(snap)) return true;
            DateTime latestChanged = DateTime.MinValue;
            try
            {
                foreach (var f in Directory.EnumerateFiles(db))
                {
                    var wt = File.GetLastWriteTimeUtc(f);
                    if (wt > latestChanged) latestChanged = wt;
                }
            }
            catch
            {
                continue;
            }
            if (File.GetLastWriteTimeUtc(snap).AddSeconds(60) < latestChanged)
                return true;
        }
        return false;
    }

    public static IReadOnlyList<Word> List(string ownDir)
    {
        var counts = new Dictionary<string, int>(StringComparer.Ordinal);
        foreach (var row in Rows(ownDir))
        {
            if (row.Count <= 0) continue;
            if (!counts.TryGetValue(row.Text, out var prev) || row.Count > prev)
                counts[row.Text] = row.Count;
        }
        return counts
            .Select(kv => new Word(kv.Key, kv.Value))
            .OrderByDescending(w => w.Count)
            .ThenBy(w => w.Text, StringComparer.Ordinal)
            .ToList();
    }

    internal static List<Row> Rows(string ownDir)
    {
        var list = new List<Row>();
        if (!Directory.Exists(ownDir)) return list;

        foreach (var file in Directory.EnumerateFiles(ownDir, "*" + Suffix))
        {
            var fileName = Path.GetFileName(file);
            if (string.Equals(fileName, "ifb_learn" + Suffix, StringComparison.OrdinalIgnoreCase))
                continue;
            var db = fileName[..^Suffix.Length];
            try
            {
                foreach (var line in File.ReadLines(file, Encoding.UTF8))
                {
                    if (line.Length == 0 || line[0] == '#') continue;
                    var p = line.Split('\t');
                    if (p.Length < 3 || !IsChineseWord(p[1])) continue;
                    var m = CountRegex().Match(p[2]);
                    var count = m.Success && int.TryParse(m.Groups[1].Value, out var c) ? c : 0;
                    list.Add(new Row(db, p[0], p[1], count));
                }
            }
            catch
            {
                // 单个快照文件可读失败时跳过
            }
        }
        return list;
    }

    /// <summary>单字谈不上「学到」，只列两个字以上且包含汉字的词</summary>
    internal static bool IsChineseWord(string s)
    {
        if (string.IsNullOrEmpty(s)) return false;
        var count = 0;
        var hasIdeograph = false;
        foreach (var rune in s.EnumerateRunes())
        {
            count++;
            if (IsCjkIdeograph(rune.Value)) hasIdeograph = true;
        }
        return count >= 2 && hasIdeograph;
    }

    private static bool IsCjkIdeograph(int cp) =>
        (cp >= 0x4E00 && cp <= 0x9FFF)       // CJK Unified Ideographs
        || (cp >= 0x3400 && cp <= 0x4DBF)    // CJK Extension A
        || (cp >= 0xF900 && cp <= 0xFAFF)    // CJK Compatibility Ideographs
        || (cp >= 0x20000 && cp <= 0x2A6DF)  // CJK Extension B
        || (cp >= 0x2A700 && cp <= 0x2B73F)  // CJK Extension C
        || (cp >= 0x2B740 && cp <= 0x2B81F)  // CJK Extension D
        || (cp >= 0x2B820 && cp <= 0x2CEAF)  // CJK Extension E
        || (cp >= 0x2CEB0 && cp <= 0x2EBEF)  // CJK Extension F
        || (cp >= 0x2F800 && cp <= 0x2FA1F)  // CJK Compatibility Supplement
        || (cp >= 0x30000 && cp <= 0x3134F)  // CJK Extension G
        || (cp >= 0x31350 && cp <= 0x323AF)  // CJK Extension H
        || cp == 0x3006 || cp == 0x3007;     // 〆 / 〇

    /// <summary>写出负次数快照（墓碑）到临时目录，供 Rime /sync 合并删除</summary>
    public static int WriteTombstones(string ownDir, string targetDir, string text)
    {
        var hits = Rows(ownDir).Where(r => r.Text == text && r.Count > 0).ToList();
        if (hits.Count == 0) return 0;

        Directory.CreateDirectory(targetDir);
        foreach (var grp in hits.GroupBy(r => r.Db, StringComparer.Ordinal))
        {
            var srcFile = Path.Combine(ownDir, grp.Key + Suffix);
            var header = File.Exists(srcFile)
                ? File.ReadLines(srcFile, Encoding.UTF8).TakeWhile(l => l.StartsWith('#')).ToList()
                : [];
            var tickLine = header.FirstOrDefault(l => l.StartsWith("#@/tick\t", StringComparison.Ordinal));
            var tick = tickLine != null ? tickLine["#@/tick\t".Length..].Trim() : "1";

            var sb = new StringBuilder();
            foreach (var h in header) sb.Append(h).Append('\n');
            foreach (var r in grp)
                sb.Append($"{r.Code}\t{r.Text}\tc={-(r.Count + 1)} d=0 t={tick}\n");

            File.WriteAllText(Path.Combine(targetDir, grp.Key + Suffix), sb.ToString(), new UTF8Encoding(false));
        }
        return hits.Count;
    }

    /// <summary>写入负次数快照 → 触发引擎同步合并 → 立刻清理临时目录 → 确认已移除</summary>
    public static async Task<bool> DeleteAsync(
        string syncRoot,
        string deviceId,
        string text,
        Func<Task<int>>? rimeSync = null)
    {
        var ownDir = Path.Combine(syncRoot, deviceId);
        var tempDir = Path.Combine(syncRoot, DeleteDirName);
        var sync = rimeSync ?? RimeProcessService.SyncAsync;
        // 引擎可能还攒着刚打的几次没写盘，合并后次数会比快照里大，这时按新次数再删一次
        for (var i = 0; i < 2; i++)
        {
            try
            {
                if (WriteTombstones(ownDir, tempDir, text) == 0) return i > 0;
                await sync();
            }
            finally
            {
                try
                {
                    if (Directory.Exists(tempDir))
                        Directory.Delete(tempDir, recursive: true);
                }
                catch
                {
                    // 清理失败时不阻塞返回
                }
            }
        }
        return List(ownDir).All(w => w.Text != text);
    }
}
