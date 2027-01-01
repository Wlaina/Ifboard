using System.IO;
using System.Reflection;
using System.Text;

namespace IfboardWin.Services;

/// <summary>
/// 自己导入的词库：全拼和各种双拼都能打，做法与安卓端 ifboard/UserDicts.kt 一致。
/// 每份词库整理后存在 %LocalAppData%\Ifboard\dicts（「名字.txt」是拼音词，「名字.codes」是自带编码的字词，停用时加 .off）；
/// 启用的合成一份 Rime 附加词库包 ifb_user.dict.yaml（主词库不用重编）和 ifb_codes.txt（交给 ifb_codes.lua，打出完整编码就出来）。
/// </summary>
public static class UserDictService
{
    public const string Pack = "ifb_user";
    public const string CodesLuaName = "ifb_codes.lua";
    public const string CodesFilter = "lua_filter@*ifb_codes";
    public const string PackPatchLine = "  translator/packs/+: [ " + Pack + " ]";
    internal const string CodesFile = "ifb_codes.txt";
    internal const string PlaceFile = "code_place";
    internal const string OffExt = ".off";
    /// <summary>比一般生词靠前、比常用词靠后</summary>
    private const int Weight = 1000;
    private const long MaxFileBytes = 200L << 20;

    public static readonly string[] Places = ["auto", "first", "second"];

    public sealed record Dict(string Name, bool Enabled, int Words, int Codes);

    internal static string Dir => Path.Combine(Paths.IfboardDataDir, "dicts");

    private static string? _lua;
    public static string CodesLuaSource
    {
        get
        {
            if (_lua != null) return _lua;
            using var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("IfboardWin.Lua." + CodesLuaName)
                          ?? throw new FileNotFoundException("缺少嵌入的 Lua 资源", CodesLuaName);
            using var r = new StreamReader(s, new UTF8Encoding(false));
            return _lua = r.ReadToEnd().Replace("\r\n", "\n");
        }
    }

    /// <summary>
    /// 插在 Emoji 之前，和安卓的方案一样：置顶词、英文降权之后，Emoji、简繁、去重之前。
    /// 补丁按键名的顺序打，「@before 0」的 ifb_fuzzy 先插进去，所以位置要把它算上
    /// </summary>
    public static string CodesPatchLine(string schemaId) =>
        $"  engine/filters/@before {(schemaId == RimeSchemaCatalog.RimeIce ? 8 : 6)}: {CodesFilter}";

    /// <summary>存词库的文件夹里认得的文件：a.txt、a.codes、关掉的 a.txt.off，和编码词的位置</summary>
    internal static bool IsStored(string file)
    {
        if (string.IsNullOrEmpty(file)) return false;
        if (file == PlaceFile) return true;
        return IsDictContentFile(file);
    }

    /// <summary>是否是实际手动导入的词库内容文件（.txt / .txt.off / .codes / .codes.off，不含孤立的 code_place）</summary>
    internal static bool IsDictContentFile(string file)
    {
        if (string.IsNullOrEmpty(file)) return false;
        var f = file.EndsWith(OffExt, StringComparison.Ordinal) ? file[..^OffExt.Length] : file;
        if (f.EndsWith(".txt", StringComparison.Ordinal)) return f.Length > ".txt".Length;
        if (f.EndsWith(".codes", StringComparison.Ordinal)) return f.Length > ".codes".Length;
        return false;
    }

    /// <summary>同一份词库开、关状态互换后的文件名</summary>
    internal static string Opposite(string path) =>
        path.EndsWith(OffExt, StringComparison.Ordinal) ? path[..^OffExt.Length] : path + OffExt;

    public static List<Dict> List() => List(Dir);

    internal static List<Dict> List(string dir)
    {
        if (!Directory.Exists(dir)) return [];
        var names = Directory.GetFiles(dir)
            .Select(f => Path.GetFileName(f)!)
            .Select(f => f.EndsWith(OffExt, StringComparison.Ordinal) ? f[..^OffExt.Length] : f)
            .Where(f => f.EndsWith(".txt", StringComparison.Ordinal) || f.EndsWith(".codes", StringComparison.Ordinal))
            .Select(f => Path.GetFileNameWithoutExtension(f)).Distinct(StringComparer.OrdinalIgnoreCase)
            .Order(StringComparer.CurrentCulture);
        return names.Select(n =>
        {
            var (words, codes) = (Find(dir, n, ".txt"), Find(dir, n, ".codes"));
            return new Dict(n, !(words ?? codes)!.EndsWith(OffExt, StringComparison.Ordinal), Lines(words), Lines(codes));
        }).ToList();
    }

    private static string? Find(string dir, string name, string ext) =>
        new[] { name + ext, name + ext + OffExt }.Select(f => Path.Combine(dir, f)).FirstOrDefault(File.Exists);

    private static int Lines(string? path) => path == null ? 0 : File.ReadLines(path).Count();

    public static string Place
    {
        get
        {
            var f = Path.Combine(Dir, PlaceFile);
            var v = File.Exists(f) ? File.ReadAllText(f).Trim() : "auto";
            return Places.Contains(v) ? v : "auto";
        }
        set
        {
            Directory.CreateDirectory(Dir);
            File.WriteAllText(Path.Combine(Dir, PlaceFile), Places.Contains(value) ? value : "auto");
            // 引擎每次按键都现查码表，重写完立即生效，不用部署
            WriteCodes(Dir, Paths.RimeUserDir, value);
        }
    }

    /// <summary>读一份词库存进来，还没有交给引擎；什么都没认出来时抛出说明</summary>
    public static (string Name, UserDictText.Report Report) Import(string file) => Import(file, Dir, Parser());

    internal static (string Name, UserDictText.Report Report) Import(string file, string dir, UserDictText parser)
    {
        if (new FileInfo(file).Length > MaxFileBytes) throw new InvalidDataException("文件太大了，不像是词库");
        var bytes = File.ReadAllBytes(file);
        IEnumerable<string> lines = UserDictText.IsScel(bytes)
            ? UserDictText.ReadScel(bytes)
            : UserDictText.Decode(bytes).Split('\n');
        var words = new StringBuilder();
        var codes = new StringBuilder();
        var report = parser.Convert(lines,
            c => codes.Append(UserDictText.CodeLine(c)).Append('\n'),
            e => words.Append(e.Word).Append('\t').AppendJoin(' ', e.Syllables).Append('\n'));
        if (report.Words == 0 && report.Codes == 0)
            throw new InvalidDataException(report.Bad > 0 ? "认不出这份词库的编码" : "文件里没有找到词");
        Directory.CreateDirectory(dir);
        var name = SafeName(file);
        Delete(name, dir);
        if (report.Words > 0) File.WriteAllText(Path.Combine(dir, name + ".txt"), words.ToString(), new UTF8Encoding(false));
        if (report.Codes > 0) File.WriteAllText(Path.Combine(dir, name + ".codes"), codes.ToString(), new UTF8Encoding(false));
        return (name, report);
    }

    internal static string SafeName(string file)
    {
        var name = Path.GetFileNameWithoutExtension(file);
        if (name.EndsWith(".dict", StringComparison.OrdinalIgnoreCase)) name = name[..^5];
        name = name.Trim(' ', '.');
        return name.Length == 0 ? "词库" : name.Length > 60 ? name[..60] : name;
    }

    public static void Delete(string name) => Delete(name, Dir);

    private static void Delete(string name, string dir)
    {
        foreach (var ext in new[] { ".txt", ".codes" })
            while (Find(dir, name, ext) is { } f) File.Delete(f);
    }

    public static void SetEnabled(string name, bool on) => SetEnabled(name, on, Dir);

    internal static void SetEnabled(string name, bool on, string dir)
    {
        foreach (var ext in new[] { ".txt", ".codes" })
            if (Find(dir, name, ext) is { } f)
                File.Move(f, Path.Combine(dir, name + ext + (on ? "" : OffExt)), true);
    }

    private static UserDictText Parser()
    {
        var file = new[] { Paths.RimeUserDir, Path.Combine(Paths.FindEngineDir() ?? "", "data") }
            .Select(d => Path.Combine(d, "cn_dicts", "8105.dict.yaml")).FirstOrDefault(File.Exists)
                   ?? throw new FileNotFoundException("找不到雾凇字表，请先重新部署一次");
        return UserDictText.From(File.ReadLines(file));
    }

    /// <summary>把启用的词库写给引擎。之后要重新部署</summary>
    public static void Rebuild() => Rebuild(Dir, Paths.RimeUserDir, Place);

    internal static void Rebuild(string dir, string rimeDir, string place)
    {
        WriteCodes(dir, rimeDir, place);
        var target = Path.Combine(rimeDir, Pack + ".dict.yaml");
        var files = Directory.Exists(dir) ? Directory.GetFiles(dir, "*.txt") : [];
        if (files.Length == 0)
        {
            File.Delete(target);
            var table = Path.Combine(rimeDir, "build", Pack + ".table.bin");
            if (File.Exists(table)) File.Delete(table);
            return;
        }
        Directory.CreateDirectory(rimeDir);
        var tmp = target + ".part";
        using (var w = new StreamWriter(tmp, false, new UTF8Encoding(false)) { NewLine = "\n" })
        {
            w.WriteLine("# Ifboard 自动生成：「导入词库」里的词。改这个文件没有用，会被覆盖");
            w.WriteLine($"---\nname: {Pack}\nversion: \"{DateTime.UtcNow:yyyyMMddHHmmss}\"\nsort: by_weight\n...");
            foreach (var line in files.Order(StringComparer.Ordinal).SelectMany(File.ReadLines))
                w.WriteLine($"{line}\t{Weight}");
        }
        File.Move(tmp, target, true);
    }

    private static void WriteCodes(string dir, string rimeDir, string place)
    {
        var target = Path.Combine(rimeDir, CodesFile);
        var entries = (Directory.Exists(dir) ? Directory.GetFiles(dir, "*.codes") : []).Order(StringComparer.Ordinal)
            .SelectMany(File.ReadLines).Select(UserDictText.ParseCodeLine).OfType<UserDictText.Coded>().ToList();
        if (entries.Count == 0)
        {
            if (File.Exists(target)) File.Delete(target);
            return;
        }
        Directory.CreateDirectory(rimeDir);
        File.WriteAllText(target + ".part", UserDictText.CodeTable(entries, place), new UTF8Encoding(false));
        File.Move(target + ".part", target, true);
    }
}
