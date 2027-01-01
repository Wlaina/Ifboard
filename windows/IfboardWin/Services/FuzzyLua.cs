using System.IO;
using System.Reflection;
using System.Text;
using System.Text.RegularExpressions;

namespace IfboardWin.Services;

/// <summary>
/// 开着模糊音且显式开启「原音优先」（ifb_fuzzy/prefer_original: true）时，本来就读这个音的字词排前面，模糊来的跟在后面（和安卓共用 ifboard/data/lua/ifb_fuzzy.lua）。
/// 未开启原音优先或没开模糊音时它什么都不做，所以全拼和双拼一直带着，开关模糊音不用再动过滤器位置。
/// </summary>
internal static class FuzzyLua
{
    public const string FileName = "ifb_fuzzy.lua";
    public const string Filter = "lua_filter@*ifb_fuzzy";
    /// <summary>方案显式配置为 true 时才开启原音优先，默认关闭</summary>
    public const string PreferOriginalKey = "ifb_fuzzy/prefer_original";
    /// <summary>放在最前面：要赶在 corrector 把拼音注释清掉之前</summary>
    public const string PatchLine = "  # 模糊音：原音优先（默认关闭）\n  engine/filters/@before 0: " + Filter;

    private static string? _source;
    public static string Source
    {
        get
        {
            if (_source != null) return _source;
            using var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("IfboardWin.Lua." + FileName)
                          ?? throw new FileNotFoundException("缺少嵌入的 Lua 资源", FileName);
            using var r = new StreamReader(s, new UTF8Encoding(false));
            return _source = r.ReadToEnd().Replace("\r\n", "\n");
        }
    }

    /// <summary>
    /// 旧配置里 ifb_codes 的位置是按没有这个过滤器时数的：前面多了一个，跟着往后挪一位，不然会跑到英文降权前面。
    /// 只在补上这个过滤器时调用一次
    /// </summary>
    public static string ShiftCodes(string yaml) => Regex.Replace(yaml,
        @"^([ \t]*engine/filters/@before )([57])(:[ \t]*" + Regex.Escape(UserDictService.CodesFilter) + ")",
        m => m.Groups[1].Value + (m.Groups[2].Value == "7" ? "8" : "6") + m.Groups[3].Value, RegexOptions.Multiline);
}
