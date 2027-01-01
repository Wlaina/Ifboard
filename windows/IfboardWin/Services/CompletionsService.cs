using System.IO;
using System.Text;
using System.Text.RegularExpressions;

namespace IfboardWin.Services;

/// <summary>
/// 个人补全词条（ifb_completions.txt）解析、校验、序列化与批量导入导出。
/// 文件格式与 ifboard/data/lua/ifb_learn.lua 保持 100% 兼容：
///   · 注释与空行以 # 开头保留；
///   · 显式触发词写为「trigger = value」（读取同时兼容「trigger\tvalue」）；
///   · 无显式触发词直接写「value」（打到前 4 个字母自动提示）。
/// </summary>
public static class CompletionsService
{
    public const int MinTriggerLength = 2;
    public const int MaxTriggerLength = 32;
    public const int MinDirectTriggerPrefix = 4;
    /// <summary>单行文件里用来保存内容换行的分隔符（三端共用约定）</summary>
    public const char LineSeparator = '\u2028';

    private static readonly Regex TriggerRegex = new(@"^[A-Za-z][A-Za-z0-9\-_'@\.]*$", RegexOptions.Compiled);

    /// <summary>写入文件前把各种换行换成 U+2028，保证文件仍是一行一条</summary>
    public static string EncodeNewlines(string value) =>
        value.Replace("\r\n", "\u2028", StringComparison.Ordinal)
             .Replace('\n', '\u2028')
             .Replace('\r', '\u2028');

    /// <summary>读出后把 U+2028 还原成 \n</summary>
    public static string DecodeNewlines(string value) =>
        value.Replace(LineSeparator, '\n');

    /// <summary>把编辑框里的 \r\n / \r 统一成 \n，避免不同换行符影响查重与比较</summary>
    public static string NormalizeNewlines(string value) =>
        value.Replace("\r\n", "\n", StringComparison.Ordinal).Replace('\r', '\n');

    /// <summary>列表和提示里的单行展示：换行处显示「 ⏎ 」</summary>
    public static string FormatSingleLine(string value) =>
        DecodeNewlines(NormalizeNewlines(value)).Replace("\n", " ⏎ ");

    public sealed record Entry(string Value, string? Trigger)
    {
        public bool HasExplicitTrigger => !string.IsNullOrWhiteSpace(Trigger);

        /// <summary>实际用于匹配的触发串（小写）</summary>
        public string EffectiveTrigger => (HasExplicitTrigger ? Trigger!.Trim() : Value.Trim()).ToLowerInvariant();
    }

    public sealed record ValidationResult(bool IsValid, string? Error, string? Warning, string? PreviewText);

    public static string FilePath(string? rimeDir = null) =>
        Path.Combine(rimeDir ?? Paths.RimeUserDir, LearnLua.CompletionsFile);

    private static Entry? TryParseLine(string rawLine)
    {
        var s = rawLine.Trim();
        if (s.Length == 0 || s.StartsWith('#')) return null;

        // 「缩写<Tab>内容」或「缩写 = 内容」
        string? trig = null;
        string? val = null;

        var tabIdx = s.IndexOf('\t');
        if (tabIdx > 0)
        {
            var left = s[..tabIdx].Trim();
            var right = s[(tabIdx + 1)..].Trim();
            if (left.Length > 0 && right.Length > 0)
            {
                trig = left;
                val = right;
            }
        }
        if (trig == null)
        {
            var eqIdx = s.IndexOf(" = ", StringComparison.Ordinal);
            if (eqIdx > 0)
            {
                var left = s[..eqIdx].Trim();
                var right = s[(eqIdx + 3)..].Trim();
                if (left.Length > 0 && right.Length > 0)
                {
                    trig = left;
                    val = right;
                }
            }
        }

        if (trig != null && val != null)
            return new Entry(DecodeNewlines(val), trig.ToLowerInvariant());
        return new Entry(DecodeNewlines(s), null);
    }

    /// <summary>解析 ifb_completions.txt 文本（与 ifb_learn.lua 的 reload_manual 逻辑逐行一致）</summary>
    public static List<Entry> Parse(string? text)
    {
        var list = new List<Entry>();
        if (string.IsNullOrEmpty(text)) return list;

        var raw = text.TrimStart('\uFEFF');
        // 只能按 \r\n / \n 拆行，不能按 U+2028 拆（U+2028 代表单条内容里的换行）
        foreach (var rawLine in raw.Split(["\r\n", "\n"], StringSplitOptions.None))
        {
            if (TryParseLine(rawLine) is { } entry)
                list.Add(entry);
        }

        return list;
    }

    /// <summary>序列化回 ifb_completions.txt，保留标准头部注释</summary>
    public static string Serialize(IEnumerable<Entry> entries, string? header = null)
    {
        var sb = new StringBuilder();
        var hdr = header ?? LearnLua.CompletionsHeader;
        if (!string.IsNullOrEmpty(hdr))
        {
            sb.Append(hdr.Replace("\r\n", "\n"));
            if (!hdr.EndsWith('\n')) sb.Append('\n');
        }
        foreach (var e in entries)
        {
            var val = EncodeNewlines((e.Value ?? "").Trim());
            if (val.Length == 0) continue;
            var trig = e.Trigger?.Trim();
            if (!string.IsNullOrEmpty(trig))
                sb.Append(trig.ToLowerInvariant()).Append(" = ").Append(val).Append('\n');
            else
                sb.Append(val).Append('\n');
        }
        return sb.ToString();
    }

    public static List<Entry> Load(string? rimeDir = null)
    {
        var path = FilePath(rimeDir);
        if (!File.Exists(path)) return [];
        return Parse(File.ReadAllText(path, Encoding.UTF8));
    }

    private static string? MergeKey(string rawLine)
    {
        var s = rawLine.Trim().Trim('\uFEFF');
        if (s.Length == 0) return null;
        if (s.StartsWith('#')) return "#\0" + s;
        if (TryParseLine(s) is not { } e) return null;
        return $"{e.Trigger?.ToLowerInvariant() ?? ""}\0{e.Value}";
    }

    private static List<string> LinesOf(string? text)
    {
        var t = (text ?? "").TrimStart('\uFEFF').Replace("\r\n", "\n");
        if (t.EndsWith('\n')) t = t[..^1];
        return t.Length == 0 ? [] : [.. t.Split('\n').Select(NormalizeHeader)];
    }

    /// <summary>旧版两端的头部文字不一样，合并时会各留一份；先统一成现在的写法</summary>
    private static string NormalizeHeader(string line)
    {
        if (!line.StartsWith('#')) return line;
        if (line.StartsWith("# Ifboard 已屏蔽的", StringComparison.Ordinal)) return LearnLua.BlockHeader.Split('\n')[0];
        if (line.StartsWith("# 每行一个词（不区分大小写），列入后不再", StringComparison.Ordinal)) return LearnLua.BlockHeader.Split('\n')[1];
        return line.Replace("（电脑与安卓共用", "（安卓与电脑共用", StringComparison.Ordinal);
    }

    private static bool IsMark(string line) => line.Trim() == LearnLua.ClearedMark;

    private static bool IsWord(string line) => line.Trim() is { Length: > 0 } s && !s.StartsWith('#');

    /// <summary>用户刚改完词表：一条不剩就写上「已清空」，有词就去掉这一行</summary>
    public static string WithClearedMark(string text)
    {
        var lines = LinesOf(text).Where(l => !IsMark(l)).ToList();
        if (!lines.Any(IsWord)) lines.Add(LearnLua.ClearedMark);
        return string.Join('\n', lines) + "\n";
    }

    /// <summary>是用户故意清空的词表（不是刚装好、还没有词）</summary>
    public static bool IsCleared(string text)
    {
        var lines = LinesOf(text);
        return lines.Any(IsMark) && !lines.Any(IsWord);
    }

    /// <summary>
    /// 按行三方合并，与安卓 CompletionsStore.merge 一致：baseText 是改动前，mine 是改动后，current 是磁盘或云端上现在的。
    /// 两边各自的新增、删除、修改都保留；同一条两边改得不一样时两条都留下。baseText 为 null 时只增不减。
    /// </summary>
    public static string Merge(string? baseText, string mine, string current)
    {
        static HashSet<string> Keys(IEnumerable<string> lines) =>
            lines.Select(MergeKey).OfType<string>().ToHashSet(StringComparer.Ordinal);
        var mineLines = LinesOf(mine);
        var currentLines = LinesOf(current);
        var baseLines = LinesOf(baseText);
        var baseKeys = Keys(baseLines);
        // 只有对面拖过顺序：按对面的顺序来，不然会被这边没动过的顺序盖回去
        if (baseLines.Count > 0)
        {
            var common = Keys(baseLines);
            common.IntersectWith(Keys(mineLines));
            common.IntersectWith(Keys(currentLines));
            List<string> Order(List<string> lines) =>
                lines.Where(IsWord).Select(MergeKey).OfType<string>().Where(common.Contains).Distinct().ToList();
            var was = Order(baseLines);
            if (Order(mineLines).SequenceEqual(was) && !Order(currentLines).SequenceEqual(was))
                (mineLines, currentLines) = (currentLines, mineLines);
        }
        var mineKeys = Keys(mineLines);
        var currentKeys = Keys(currentLines);
        var result = mineLines
            .Where(l => MergeKey(l) is not { } k || currentKeys.Contains(k) || !baseKeys.Contains(k))
            .Concat(currentLines.Where(l => MergeKey(l) is { } k && !baseKeys.Contains(k) && !mineKeys.Contains(k)));
        var merged = result.ToList();
        if (merged.Any(IsWord)) merged.RemoveAll(IsMark);
        return string.Join('\n', merged) + "\n";
    }

    public static string ReadText(string? rimeDir = null)
    {
        var path = FilePath(rimeDir);
        return File.Exists(path) ? File.ReadAllText(path, Encoding.UTF8) : LearnLua.CompletionsHeader;
    }

    /// <summary>
    /// 把窗口里的改动并进磁盘上现在的内容：窗口开着时云端同步下来的词不会被盖掉，文件里的注释也留着。
    /// baseText 是窗口上次读到的全文；返回写好的全文。
    /// </summary>
    public static string ApplyEdit(string baseText, IEnumerable<Entry> entries, string? rimeDir = null)
    {
        var comments = LinesOf(baseText).Where(l => l.Trim().StartsWith('#')).ToList();
        var mine = Serialize(entries, comments.Count > 0 ? string.Join('\n', comments) + "\n" : null);
        var merged = Merge(baseText, mine, ReadText(rimeDir));
        // 本来有词（或早就清空过）而现在一条不剩，才算用户清空；窗口打开又关上不算
        if (Parse(baseText).Count > 0 || IsCleared(baseText)) merged = WithClearedMark(merged);
        var path = FilePath(rimeDir);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        SettingsSyncEngine.WriteAtomically(path, new UTF8Encoding(false).GetBytes(merged), 0L);
        return merged;
    }

    /// <summary>把列表里第 fromIndex 条移到 toIndex；索引越界或相同时返回原顺序副本</summary>
    public static List<Entry> MoveEntry(IReadOnlyList<Entry> entries, int fromIndex, int toIndex)
    {
        var result = new List<Entry>(entries);
        if (fromIndex < 0 || fromIndex >= result.Count ||
            toIndex < 0 || toIndex >= result.Count ||
            fromIndex == toIndex)
        {
            return result;
        }
        var item = result[fromIndex];
        result.RemoveAt(fromIndex);
        result.Insert(toIndex, item);
        return result;
    }

    /// <summary>把拖放插入槽位（移除前 0..count）换算成移除后的目标索引（0..count-1）</summary>
    public static int ResolveDropTargetIndex(int fromIndex, int insertIndex, int count)
    {
        if (count <= 0) return 0;
        var target = fromIndex < insertIndex ? insertIndex - 1 : insertIndex;
        return Math.Clamp(target, 0, count - 1);
    }

    /// <summary>
    /// 把原文里第 fromIndex 条常用语移到第 toIndex 条的位置（仅计可解析条目）。
    /// 注释行、空行与认不出的行留在原来的行号不动，条目按新顺序填回原槽位并保留原写法。
    /// </summary>
    public static string ReorderText(string? text, int fromIndex, int toIndex)
    {
        if (string.IsNullOrEmpty(text)) return text ?? "";

        var raw = text.TrimStart('\uFEFF');
        var nl = raw.Contains("\r\n", StringComparison.Ordinal) ? "\r\n" : "\n";
        var hasTrailingNewline = raw.EndsWith('\n');
        var body = raw;
        if (body.EndsWith("\r\n", StringComparison.Ordinal)) body = body[..^2];
        else if (body.EndsWith('\n')) body = body[..^1];

        var lines = body.Split(["\r\n", "\n"], StringSplitOptions.None);
        var slots = new List<int>();
        for (var i = 0; i < lines.Length; i++)
        {
            if (TryParseLine(lines[i]) != null)
                slots.Add(i);
        }

        if (fromIndex < 0 || fromIndex >= slots.Count ||
            toIndex < 0 || toIndex >= slots.Count ||
            fromIndex == toIndex)
        {
            return text;
        }

        var slotLines = new List<string>(slots.Count);
        foreach (var idx in slots) slotLines.Add(lines[idx]);

        var moved = slotLines[fromIndex];
        slotLines.RemoveAt(fromIndex);
        slotLines.Insert(toIndex, moved);

        for (var i = 0; i < slots.Count; i++)
            lines[slots[i]] = slotLines[i];

        return string.Join(nl, lines) + (hasTrailingNewline ? nl : "");
    }

    /// <summary>
    /// 把调整后的顺序写回磁盘：注释行、空行与认不出的行留在原处，同时合并期间云端同步进来的改动。
    /// </summary>
    public static string ApplyReorder(string baseText, int fromIndex, int toIndex, string? rimeDir = null)
    {
        var reordered = ReorderText(baseText, fromIndex, toIndex);
        var merged = Merge(baseText, reordered, ReadText(rimeDir));
        var path = FilePath(rimeDir);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        SettingsSyncEngine.WriteAtomically(path, new UTF8Encoding(false).GetBytes(merged), 0L);
        return merged;
    }

    public static void Save(IEnumerable<Entry> entries, string? rimeDir = null)
    {
        var path = FilePath(rimeDir);
        var dir = Path.GetDirectoryName(path);
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
        var content = Serialize(entries);
        SettingsSyncEngine.WriteAtomically(path, new UTF8Encoding(false).GetBytes(content), 0L);
    }

    /// <summary>实时校验添加 / 编辑窗口的常用语与触发字母</summary>
    public static ValidationResult Validate(
        string? rawValue,
        string? rawTrigger,
        IReadOnlyList<Entry>? existing = null,
        Entry? editingOriginal = null)
    {
        var val = DecodeNewlines(NormalizeNewlines((rawValue ?? "").Trim()));
        var trig = (rawTrigger ?? "").Trim();

        if (val.Length == 0)
            return new(false, "请填写常用语内容（例如邮箱、常用地址或固定短语）。", null, null);
        if (val.Contains('\t'))
            return new(false, "内容不能包含 Tab 制表符。", null, null);

        var isMultiline = val.Contains('\n');
        var displayVal = FormatSingleLine(val);
        string? warning = null;
        string preview;

        if (trig.Length > 0)
        {
            if (trig.Length < MinTriggerLength)
                return new(false, $"触发字母至少需要 {MinTriggerLength} 个字符（例如 gm、wx）。", null, null);
            if (trig.Length > MaxTriggerLength)
                return new(false, $"触发字母不能超过 {MaxTriggerLength} 个字符。", null, null);
            if (!TriggerRegex.IsMatch(trig))
                return new(false, "触发字母须以英文字母开头，只能包含字母、数字和 - _ ' @ .（不能有空格或中文）。", null, null);

            var lowerTrig = trig.ToLowerInvariant();
            preview = lowerTrig.Length >= 3
                ? $"输入「{lowerTrig[..3]}」或完整「{lowerTrig}」时，候选将提示：{displayVal}"
                : $"输入「{lowerTrig}」时，候选将提示：{displayVal}";
        }
        else
        {
            // 多行内容没法靠正文前 4 个字母匹配，必须填写触发字母
            if (isMultiline)
                return new(false, "多行内容需设置触发字母", null, null);
            // 未填写触发字母：直接以内容本身前 4 位匹配，须为字母开头的英文/邮箱等
            if (val.Length <= MinDirectTriggerPrefix)
                return new(false, "未填触发字母时，内容长度需要超过 4 个字符；较短内容请填写「触发字母」。", null, null);
            var prefix = val[..MinDirectTriggerPrefix];
            if (!TriggerRegex.IsMatch(prefix))
                return new(false, "中文或符号开头的内容请填写「触发字母」（例如 mail、addr），否则无法按字母触发。", null, null);
            preview = $"输入前 4 位「{prefix.ToLowerInvariant()}」时，候选将提示：{displayVal}";
        }

        if (existing != null)
        {
            var normTrig = trig.Length > 0 ? trig.ToLowerInvariant() : null;
            foreach (var item in existing)
            {
                if (editingOriginal != null && ReferenceEquals(item, editingOriginal)) continue;
                if (string.Equals(DecodeNewlines(NormalizeNewlines(item.Value)), val, StringComparison.Ordinal) &&
                    string.Equals(item.Trigger ?? "", normTrig ?? "", StringComparison.OrdinalIgnoreCase))
                {
                    return new(false, "已存在完全相同的常用语和触发字母。", null, null);
                }
                if (normTrig != null && string.Equals(item.Trigger, normTrig, StringComparison.OrdinalIgnoreCase))
                {
                    warning = $"提示：触发字母「{normTrig}」已对应「{FormatSingleLine(item.Value)}」，输入时两条会一起出现在候选里。";
                }
            }
        }

        return new(true, null, warning, preview);
    }

    public sealed record ImportResult(int Added, int SkippedDuplicates, int SkippedInvalid);

    /// <summary>批量导入文本（跳过重复与无效项），返回合并后的新列表与统计</summary>
    public static (List<Entry> Merged, ImportResult Stats) MergeImport(IReadOnlyList<Entry> current, string rawText)
    {
        var merged = new List<Entry>(current);
        var seen = new HashSet<string>(
            current.Select(KeyOf),
            StringComparer.OrdinalIgnoreCase);

        var added = 0;
        var dup = 0;
        var invalid = 0;

        foreach (var candidate in Parse(rawText))
        {
            var check = Validate(candidate.Value, candidate.Trigger);
            if (!check.IsValid)
            {
                invalid++;
                continue;
            }
            var clean = new Entry(candidate.Value.Trim(), string.IsNullOrWhiteSpace(candidate.Trigger) ? null : candidate.Trigger.Trim().ToLowerInvariant());
            if (!seen.Add(KeyOf(clean)))
            {
                dup++;
                continue;
            }
            merged.Add(clean);
            added++;
        }

        return (merged, new ImportResult(added, dup, invalid));
    }

    private static string KeyOf(Entry e) => $"{e.Trigger ?? ""}\t{e.Value}";
}
