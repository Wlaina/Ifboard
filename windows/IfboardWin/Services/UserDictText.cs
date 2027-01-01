using System.Buffers.Binary;
using System.Globalization;
using System.IO;
using System.Text;
using System.Text.RegularExpressions;

namespace IfboardWin.Services;

/// <summary>
/// 认各种来源的词库文本，规则与安卓端 ifboard/UserDictText.kt 一致（改一边要改另一边）。
/// 网上的词库写法很多：「词 pin'yin 词频」「词&lt;Tab&gt;pin yin&lt;Tab&gt;词频」「'pin'yin 词」、Rime 的 .dict.yaml、
/// 只有词没有拼音的词表。都整理成「词 + 一个个音节」。
/// 编码不是拼音的（音形、五笔码表）和别家输入法的自定义短语（「aaod=1,腌」「aaod,1=腌」）单独交出去，按原来的编码打。
/// </summary>
public sealed partial class UserDictText
{
    public sealed record Entry(string Word, IReadOnlyList<string> Syllables);

    /// <summary>要按原样打出 Code 才出来的字词。Position 是词库指定的候选位置，没写为 0</summary>
    public sealed record Coded(string Code, string Text, int Position, double Weight = 0);

    /// <param name="Words">能用的拼音词数</param>
    /// <param name="Bad">编码认不出来的条数</param>
    /// <param name="Codes">自带编码的字词数</param>
    public sealed record Report(int Words, int Bad, int Codes);

    private const int MaxPhrase = 200;
    private readonly Dictionary<int, string> _readings;
    private readonly HashSet<string> _valid;

    private UserDictText(Dictionary<int, string> readings, IEnumerable<string> syllables)
    {
        _readings = readings;
        // 不带元音的「音节」（m、ng 等）两边引擎认法不同，不用
        _valid = syllables.Where(s => s.AsSpan().IndexOfAny("aeiouv") >= 0).ToHashSet(StringComparer.Ordinal);
    }

    /// <summary>从雾凇字表读「字 → 最常用的读音」和全部音节</summary>
    public static UserDictText From(IEnumerable<string> charTable)
    {
        var best = new Dictionary<int, (string Code, long Weight)>();
        var syllables = new HashSet<string>(StringComparer.Ordinal);
        foreach (var line in charTable)
        {
            var cols = line.Split('\t');
            if (cols.Length < 2 || !IsWord(cols[0]) || Length(cols[0]) != 1) continue;
            var code = cols[1].Trim();
            var weight = cols.Length > 2 && long.TryParse(cols[2].Trim(), out var w) ? w : 0;
            syllables.Add(code);
            var cp = char.ConvertToUtf32(cols[0], 0);
            if (!best.TryGetValue(cp, out var old) || weight > old.Weight) best[cp] = (code, weight);
        }
        return new UserDictText(best.ToDictionary(p => p.Key, p => p.Value.Code), syllables);
    }

    private string? Fix(string raw)
    {
        var s = raw.ToLowerInvariant().Replace("ü", "v").Replace("u:", "v").TrimEnd('0', '1', '2', '3', '4', '5');
        if (_valid.Contains(s)) return s;
        return s switch { "lue" => "lve", "nue" => "nve", _ => null };
    }

    /// <summary>没有分隔的「nihao」：按字数切成一个个音节</summary>
    private List<string>? Split(string code, int count)
    {
        if (count == 0) return code.Length == 0 ? [] : null;
        for (var n = Math.Min(6, code.Length); n >= 1; n--)
        {
            if (Fix(code[..n]) is not { } head) continue;
            if (Split(code[n..], count - 1) is { } rest) return [head, .. rest];
        }
        return null;
    }

    private List<string>? ParseCode(List<string> tokens, int chars)
    {
        var parts = tokens.SelectMany(t => t.Split('\'')).Where(t => t.Length > 0).ToList();
        if (parts.Count == 0) return null;
        if (parts.Count == chars)
        {
            var fixedParts = parts.Select(Fix).ToList();
            return fixedParts.Contains(null) ? null : fixedParts.ConvertAll(p => p!);
        }
        return parts.Count == 1 ? Split(parts[0].ToLowerInvariant(), chars) : null;
    }

    private List<string>? Guess(string word)
    {
        var result = new List<string>();
        foreach (var r in word.EnumerateRunes())
        {
            if (!_readings.TryGetValue(r.Value, out var py) || !_valid.Contains(py)) return null;
            result.Add(py);
        }
        return result;
    }

    private static string[] Tokens(string line) =>
        line.Split([' ', '\t', ',', '\u00A0', '\u3000', '\r', '\n'], StringSplitOptions.RemoveEmptyEntries);

    /// <summary>一行里没有能认的词返回 null；有词但编码不是拼音或带未合并规格，音节为空</summary>
    public Entry? ParseLine(string line)
    {
        var trimmed = line.Trim();
        if (trimmed.Length == 0 || IsIniSection(trimmed)) return null;
        var tokens = Tokens(trimmed);
        var at = Array.FindIndex(tokens, IsWord);
        if (at < 0) return null;
        var word = tokens[at];
        // 数字（词频，可能写成 1e-05）不是编码；括号规格、单位等额外词元不能悄悄删掉
        var codes = new List<string>();
        for (var i = 0; i < tokens.Length; i++)
        {
            if (i == at) continue;
            var t = tokens[i];
            if (PureNumber().IsMatch(t)) continue;
            if ((char.IsLetter(t[0]) || t[0] == '\'') && t.All(c => c <= 0x2E80))
                codes.Add(t);
            else
                return new Entry(word, []);
        }
        return new Entry(word, (codes.Count == 0 ? Guess(word) : ParseCode(codes, Length(word))) ?? []);
    }

    /// <summary>编码不是拼音的一行：「腌 aaod 100」「aaod 腌 腌臜」</summary>
    private static List<Coded> ParseTable(string line)
    {
        var tokens = Tokens(line);
        var codes = tokens.Where(t => TableCode().IsMatch(t)).ToList();
        if (codes.Count != 1) return [];
        var code = codes[0].ToLowerInvariant();
        if (tokens.Any(t => !t.Any(char.IsDigit) && !IsWord(t) && !t.Equals(code, StringComparison.OrdinalIgnoreCase))) return [];
        var number = tokens.LastOrDefault(t => char.IsDigit(t[0]));
        var weight = double.TryParse(number, NumberStyles.Float, CultureInfo.InvariantCulture, out var w) ? w : 0;
        return tokens.Where(IsWord).Select(t => new Coded(code, t, 0, weight)).ToList();
    }

    /// <summary>逐行整理：拼音词交给 sink，自带编码的交给 codeSink</summary>
    public Report Convert(IEnumerable<string> lines, Action<Coded> codeSink, Action<Entry> sink)
    {
        int ok = 0, codes = 0, bad = 0, i = -1;
        var header = false;
        foreach (var raw in lines)
        {
            i++;
            var line = raw.TrimStart('\uFEFF').TrimEnd();
            // Rime 词典开头的 --- … ... 是说明，不是词
            if (line == "---" && i < 200) header = true;
            else if (line == "...") header = false;
            else if (!header && line.Length > 0 && line[0] != '#' && line[0] != ';')
            {
                var trimmed = line.Trim();
                if (IsIniSection(trimmed)) continue;
                if (ParsePhrase(line) is { } phrase)
                {
                    codes++;
                    codeSink(phrase);
                    continue;
                }
                if (ParseLine(line) is not { } entry)
                {
                    if (ContainsHan(trimmed)) bad++;
                    continue;
                }
                if (entry.Syllables.Count == 0)
                {
                    var table = ParseTable(line);
                    if (table.Count == 0) bad++;
                    codes += table.Count;
                    table.ForEach(codeSink);
                }
                else
                {
                    ok++;
                    sink(entry);
                }
            }
        }
        return new Report(ok, bad, codes);
    }

    /// <summary>自定义短语里的一行。内容可以是任何文字；#$ 开头的是对方输入法的函数，用不了</summary>
    public static Coded? ParsePhrase(string line)
    {
        if (!line.Contains('=')) return null;
        var m = CodeFirstPhrase().Match(line);
        if (!m.Success) m = SogouPhrase().Match(line);
        if (!m.Success) return null;
        var text = m.Groups[3].Value;
        if (text.StartsWith("#$", StringComparison.Ordinal) || text.Length > MaxPhrase || text.Contains('\t')) return null;
        return new Coded(m.Groups[1].Value.ToLowerInvariant(), text.TrimEnd(), int.Parse(m.Groups[2].Value, CultureInfo.InvariantCulture));
    }

    /// <summary>排成 ifb_codes.txt 的样子：按编码、位置、词频排好，引擎在文件里直接二分查找，所以编码要按字节序排</summary>
    public static string CodeTable(IEnumerable<Coded> entries, string place)
    {
        var sb = new StringBuilder("#\t").Append(place).Append('\n');
        var seen = new HashSet<(string, string)>();
        foreach (var c in entries.OrderBy(c => c.Code, StringComparer.Ordinal)
                     .ThenBy(c => c.Position == 0 ? 2 : c.Position).ThenByDescending(c => c.Weight))
            if (seen.Add((c.Code, c.Text)))
                sb.Append(c.Code).Append('\t').Append(c.Position).Append('\t').Append(c.Text).Append('\n');
        return sb.ToString();
    }

    /// <summary>存在词库旁边的那份：「编码&lt;Tab&gt;位置&lt;Tab&gt;词频&lt;Tab&gt;内容」</summary>
    public static string CodeLine(Coded c) => string.Create(CultureInfo.InvariantCulture, $"{c.Code}\t{c.Position}\t{c.Weight}\t{c.Text}");

    public static Coded? ParseCodeLine(string line)
    {
        var p = line.Split('\t', 4);
        if (p.Length != 4 || !int.TryParse(p[1], out var pos)) return null;
        return new Coded(p[0], p[3], pos, double.TryParse(p[2], NumberStyles.Float, CultureInfo.InvariantCulture, out var w) ? w : 0);
    }

    private static int Length(string s) => s.EnumerateRunes().Count();

    private static bool IsHan(int c) =>
        c is >= 0x4E00 and <= 0x9FFF or >= 0x3400 and <= 0x4DBF or >= 0x20000 and <= 0x3FFFF or >= 0xF900 and <= 0xFAFF or 0x3005 or 0x3007;

    private static bool IsIniSection(string trimmed) =>
        trimmed.Length >= 2 && trimmed[0] == '[' && trimmed[^1] == ']' &&
        trimmed.IndexOf(']') == trimmed.Length - 1 && !trimmed.Contains('\t');

    private static bool ContainsHan(string s) => s.EnumerateRunes().Any(r => IsHan(r.Value));

    /// <summary>全是汉字的才算词</summary>
    internal static bool IsWord(string s) => s.Length > 0 && s.EnumerateRunes().All(r => IsHan(r.Value));

    /// <summary>老词库常是 GBK 或 UTF-16，按内容认编码</summary>
    public static string Decode(byte[] bytes)
    {
        if (bytes is [0xFF, 0xFE, ..]) return Encoding.Unicode.GetString(bytes, 2, bytes.Length - 2);
        if (bytes is [0xFE, 0xFF, ..]) return Encoding.BigEndianUnicode.GetString(bytes, 2, bytes.Length - 2);
        try
        {
            return new UTF8Encoding(false, true).GetString(bytes);
        }
        catch (DecoderFallbackException)
        {
            Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);
            return Encoding.GetEncoding("GB18030").GetString(bytes);
        }
    }

    // ---------------------------------------------------------------- 搜狗细胞词库 .scel

    private const int ScelGroups = 0x120, ScelPinyin = 0x1540;

    public static bool IsScel(ReadOnlySpan<byte> d) =>
        d.Length > ScelPinyin + 4 && d[0] == 0x40 && d[1] == 0x15 && d[4] is 0x44 or 0x45 && d[5] == 0x43 && d[6] == 0x53;

    /// <summary>把 .scel 读成「词&lt;Tab&gt;pin yin」一行行。文件是别人给的，长度全部核对，坏了就报错，不会读过头</summary>
    public static List<string> ReadScel(byte[] data)
    {
        if (!IsScel(data)) throw new InvalidDataException("不是搜狗的细胞词库");
        var at = ScelPinyin;
        int U16()
        {
            if (at + 2 > data.Length) throw new InvalidDataException("词库文件不完整");
            var v = BinaryPrimitives.ReadUInt16LittleEndian(data.AsSpan(at));
            at += 2;
            return v;
        }
        string Text(int bytes)
        {
            if ((bytes & 1) != 0 || at + bytes > data.Length) throw new InvalidDataException("词库文件不完整");
            var s = Encoding.Unicode.GetString(data, at, bytes);
            at += bytes;
            return s;
        }
        var groups = BinaryPrimitives.ReadInt32LittleEndian(data.AsSpan(ScelGroups));
        var syllableCount = BinaryPrimitives.ReadInt32LittleEndian(data.AsSpan(at));
        at += 4;
        var syllables = new Dictionary<int, string>();
        for (var i = 0; i < syllableCount; i++)
        {
            var index = U16();
            syllables[index] = Text(U16());
        }
        var lines = new List<string>();
        for (var g = 0; g < groups; g++)
        {
            var words = U16();
            var indexes = U16() / 2;
            var code = new string[indexes];
            for (var i = 0; i < indexes; i++)
            {
                var index = U16();
                // 表外的编号是单个字母：编号减去表长就是第几个字母
                code[i] = syllables.TryGetValue(index, out var s) ? s
                    : index - syllableCount is >= 0 and < 26 and var letter ? ((char)('a' + letter)).ToString() : "?";
            }
            for (var i = 0; i < words; i++)
            {
                var word = Text(U16());
                var extra = U16();
                if (at + extra > data.Length) throw new InvalidDataException("词库文件不完整");
                at += extra;
                // 有的词库不带拼音表：只留词，注音交给字表
                lines.Add(syllables.Count == 0 ? word : word + "\t" + string.Join(' ', code));
            }
        }
        return lines;
    }

    /// <summary>纯数字词频（含科学计数法），避免把 0.5g 等规格误当成词频丢弃</summary>
    [GeneratedRegex(@"^[+-]?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?$")]
    private static partial Regex PureNumber();

    /// <summary>码表里的编码：一串不分隔的字母，五笔、音形最多也就几码</summary>
    [GeneratedRegex("^[A-Za-z;]{1,8}$")]
    private static partial Regex TableCode();

    // 百度、小鹤、手心等「编码=位置,内容」；搜狗「编码,位置=内容」
    [GeneratedRegex(@"^\s*([A-Za-z][A-Za-z0-9;']{0,31})\s*=\s*([0-9]{1,3})\s*[,，]\s*(\S.*)$")]
    private static partial Regex CodeFirstPhrase();

    [GeneratedRegex(@"^\s*([A-Za-z][A-Za-z0-9;']{0,31})\s*[,，]\s*([0-9]{1,3})\s*=\s*(\S.*)$")]
    private static partial Regex SogouPhrase();
}
