using System.IO;
using System.Reflection;
using System.Text;

namespace IfboardWin.Services;

/// <summary>
/// 自学习新词 + 个人补全词条（和安卓共用同一份 Lua：仓库 ifboard/data/lua/，编译时作为嵌入资源带进来）。
///   · ifb_learn：过滤器，上屏的英文 / 字母数字词记进 ifb_learn.userdb（随词库同步），打过两次后打前几个字母就提示；
///     同时读 ifb_completions.txt 里的个人词条（邮箱等），打到前 4 个字母就提示。
///   · ifb_learn_processor：英文模式下直接打出的词也学（放在 ascii_composer 之前，只看不拦）。
/// </summary>
internal static class LearnLua
{
    public const string FileName = "ifb_learn.lua";
    public const string ProcessorFileName = "ifb_learn_processor.lua";
    public const string Filter = "lua_filter@*ifb_learn";
    public const string Processor = "lua_processor@*ifb_learn_processor";
    /// <summary>
    /// 插在第 3 个处理器之前：补丁键按字母序应用，在「@before 0 自动空格」「@before 1 全选拼音」之后，
    /// 落在 ascii_composer 之前（英文模式的按键在 ascii_composer 那里就交给应用了）
    /// </summary>
    public const string ProcessorPatchLine = "  engine/processors/@before 2: " + Processor;
    public const string CompletionsFile = "ifb_completions.txt";
    public const string BlockFile = "ifb_learn_block.txt";

    public const string CompletionsHeader =
        "# Ifboard 个人补全词条（电脑与安卓共用，随设置同步）\n" +
        "# 每行一条，打到前 4 个字母就会出现在候选里，例如邮箱地址。\n" +
        "# 也可以写「缩写 = 内容」（或用 Tab 隔开），打出缩写就提示内容，例如：\n" +
        "# mail = someone@example.com\n";

    public const string BlockHeader =
        "# Ifboard 已屏蔽的自学习词（电脑与安卓共用，随设置同步）\n" +
        "# 每行一个词（不区分大小写），列入后不再补全，也不会再重新学习。\n";

    private static string? _source, _processorSource;
    public static string Source => _source ??= Read(FileName);
    public static string ProcessorSource => _processorSource ??= Read(ProcessorFileName);

    private static string Read(string name)
    {
        using var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("IfboardWin.Lua." + name)
                      ?? throw new FileNotFoundException("缺少嵌入的 Lua 资源", name);
        using var r = new StreamReader(s, new UTF8Encoding(false));
        return r.ReadToEnd().Replace("\r\n", "\n");
    }

    public static void EnsureCompletionsPlaceholder()
    {
        var p = Path.Combine(Paths.RimeUserDir, CompletionsFile);
        if (!File.Exists(p)) File.WriteAllText(p, CompletionsHeader, new UTF8Encoding(false));
    }
}
