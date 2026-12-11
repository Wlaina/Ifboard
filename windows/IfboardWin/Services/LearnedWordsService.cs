using System.IO;
using System.Text;
using System.Text.RegularExpressions;

namespace IfboardWin.Services;

/// <summary>
/// 管理自动学到的词：从 Rime 同步快照（sync/*/ifb_learn.userdb.txt）读取词条与次数，
/// 删除 / 全部清除时写入共享屏蔽表 ifb_learn_block.txt（跨设备同步后不会恢复）。
/// </summary>
public static partial class LearnedWordsService
{
    public sealed record LearnedWordEntry(string Word, int Count);

    [GeneratedRegex(@"c=(-?\d+)", RegexOptions.CultureInvariant)]
    private static partial Regex CountRegex();

    public static HashSet<string> ParseBlocked(string? text)
    {
        var set = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        if (string.IsNullOrEmpty(text)) return set;
        foreach (var raw in text.Split('\n'))
        {
            var s = raw.Trim();
            if (s.Length == 0 || s.StartsWith('#')) continue;
            set.Add(s.ToLowerInvariant());
        }
        return set;
    }

    public static HashSet<string> ReadBlocked(string rimeUserDir)
    {
        var path = Path.Combine(rimeUserDir, LearnLua.BlockFile);
        if (!File.Exists(path)) return new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        try
        {
            return ParseBlocked(File.ReadAllText(path, Encoding.UTF8));
        }
        catch
        {
            return new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        }
    }

    public static void WriteBlocked(string rimeUserDir, IEnumerable<string> words)
    {
        Directory.CreateDirectory(rimeUserDir);
        var sorted = words
            .Select(w => w.Trim().ToLowerInvariant())
            .Where(w => w.Length > 0)
            .Distinct(StringComparer.Ordinal)
            .OrderBy(w => w, StringComparer.Ordinal)
            .ToList();

        var sb = new StringBuilder(LearnLua.BlockHeader);
        foreach (var w in sorted)
        {
            sb.Append(w).Append('\n');
        }

        var path = Path.Combine(rimeUserDir, LearnLua.BlockFile);
        SettingsSyncEngine.WriteAtomically(path, new UTF8Encoding(false).GetBytes(sb.ToString()), 0L);
    }

    /// <summary>
    /// 解析 Rime 用户目录 sync/*/ifb_learn.userdb.txt 中未被屏蔽的学词条目（按使用次数降序）。
    /// </summary>
    public static IReadOnlyList<LearnedWordEntry> ListLearned(string rimeUserDir)
    {
        var blocked = ReadBlocked(rimeUserDir);
        var syncDir = Path.Combine(rimeUserDir, "sync");
        if (!Directory.Exists(syncDir)) return [];

        var merged = new Dictionary<string, (string Word, int Count)>(StringComparer.OrdinalIgnoreCase);
        foreach (var devDir in Directory.EnumerateDirectories(syncDir))
        {
            var file = Path.Combine(devDir, "ifb_learn.userdb.txt");
            if (!File.Exists(file)) continue;
            try
            {
                foreach (var line in File.ReadLines(file, Encoding.UTF8))
                {
                    if (line.Length == 0 || line[0] == '#') continue;
                    var parts = line.Split('\t');
                    if (parts.Length < 3) continue;
                    var word = parts[1].Trim();
                    if (word.Length == 0) continue;
                    var m = CountRegex().Match(parts[2]);
                    if (!m.Success || !int.TryParse(m.Groups[1].Value, out var count) || count <= 0) continue;
                    var key = word.ToLowerInvariant();
                    if (blocked.Contains(key)) continue;

                    if (!merged.TryGetValue(key, out var prev) || count > prev.Count)
                    {
                        merged[key] = (word, count);
                    }
                    else if (count == prev.Count && word.Any(char.IsUpper) && !prev.Word.Any(char.IsUpper))
                    {
                        merged[key] = (word, count);
                    }
                }
            }
            catch
            {
                // 单个快照文件可读失败时跳过，不影响其他设备快照
            }
        }

        return merged.Values
            .OrderByDescending(x => x.Count)
            .ThenBy(x => x.Word, StringComparer.OrdinalIgnoreCase)
            .Select(x => new LearnedWordEntry(x.Word, x.Count))
            .ToList();
    }

    public static int BlockWords(string rimeUserDir, IEnumerable<string> words)
    {
        var toAdd = words
            .Select(w => w.Trim().ToLowerInvariant())
            .Where(w => w.Length > 0)
            .Distinct(StringComparer.Ordinal)
            .ToList();
        if (toAdd.Count == 0) return 0;

        var existing = ReadBlocked(rimeUserDir);
        var added = 0;
        foreach (var w in toAdd)
        {
            if (existing.Add(w)) added++;
        }
        WriteBlocked(rimeUserDir, existing);
        return added;
    }

    public static int ClearAllLearned(string rimeUserDir)
    {
        var all = ListLearned(rimeUserDir);
        if (all.Count == 0) return 0;
        BlockWords(rimeUserDir, all.Select(e => e.Word));
        return all.Count;
    }
}
