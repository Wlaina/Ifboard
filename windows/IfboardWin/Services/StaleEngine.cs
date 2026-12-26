using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;

namespace IfboardWin.Services;

/// <summary>
/// 更新后哪些程序还在用旧版的输入法文件。Windows 不让换掉正在用的文件，安装时只能把旧的改名成
/// 「….dll.old.0」，那些程序要重开才会用上新的；在那之前新功能对它们不起作用。
/// </summary>
public static class StaleEngine
{
    /// <summary>引擎安装时改的名字（WeaselSetup/imesetup.cpp）</summary>
    internal static bool IsLeftover(string fileName) =>
        Regex.IsMatch(fileName, @"^ifboardtsf.*\.(dll|ime)\.old\.\d$", RegexOptions.IgnoreCase);

    /// <summary>正用着旧文件的程序，给人看的名字，去掉重复；没有就是空的。要问系统，放后台线程调用</summary>
    public static IReadOnlyList<string> Programs()
    {
        try
        {
            var windows = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
            // 32 位程序看到的 System32 会被换成 SysWOW64，控制中心是 64 位的，两个都直接写
            var files = new[] { "System32", "SysWOW64" }
                .Select(d => Path.Combine(windows, d)).Where(Directory.Exists)
                .SelectMany(d => Directory.EnumerateFiles(d, "ifboardtsf*.old.*"))
                .Where(f => IsLeftover(Path.GetFileName(f))).ToArray();
            return files.Length == 0 ? [] : Names(UsersOf(files));
        }
        catch (Exception e)
        {
            Debug.WriteLine($"StaleEngine: {e.Message}");
            return [];
        }
    }

    /// <summary>Ifboard 自己不算；系统的后台程序说不出名字也关不掉，合成一句「重启电脑」由界面写</summary>
    internal static IReadOnlyList<string> Names(IEnumerable<string> raw) =>
        raw.Select(Tidy).Where(n => n.Length > 0 && !n.StartsWith("Ifboard", StringComparison.OrdinalIgnoreCase))
            .Distinct(StringComparer.CurrentCultureIgnoreCase).ToList();

    /// <summary>没写名字的程序只有文件名：claude.exe 显示成 Claude</summary>
    private static string Tidy(string name)
    {
        name = name.Trim();
        if (!name.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)) return name;
        name = name[..^4];
        return name.Length > 0 ? char.ToUpper(name[0]) + name[1..] : name;
    }

    /// <summary>「Chrome、微信、记事本」，多了就写「等 9 个」</summary>
    public static string Describe(IReadOnlyList<string> names, int show = 4) =>
        names.Count <= show ? string.Join("、", names) : $"{string.Join("、", names.Take(show))} 等 {names.Count} 个程序";

    private static List<string> UsersOf(string[] files)
    {
        var names = new List<string>();
        if (RmStartSession(out var session, 0, Guid.NewGuid().ToString("N")) != 0) return names;
        try
        {
            if (RmRegisterResources(session, (uint)files.Length, files, 0, null, 0, null) != 0) return names;
            uint count = 0;
            uint reasons = 0;
            var code = RmGetList(session, out var needed, ref count, null, ref reasons);
            // 问数量和取名单之间可能又开了新程序，多留几个位置，还不够就再来一次
            for (var i = 0; code == ErrorMoreData && i < 3; i++)
            {
                var list = new RmProcessInfo[needed + 8];
                count = (uint)list.Length;
                code = RmGetList(session, out needed, ref count, list, ref reasons);
                if (code == 0) names.AddRange(list.Take((int)count).Select(p => p.AppName ?? ""));
            }
        }
        finally
        {
            RmEndSession(session);
        }
        return names;
    }

    private const int ErrorMoreData = 234;

    [StructLayout(LayoutKind.Sequential)]
    private struct RmUniqueProcess
    {
        public int ProcessId;
        public System.Runtime.InteropServices.ComTypes.FILETIME StartTime;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct RmProcessInfo
    {
        public RmUniqueProcess Process;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 256)] public string AppName;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 64)] public string ServiceShortName;
        public uint ApplicationType;
        public uint AppStatus;
        public uint SessionId;
        [MarshalAs(UnmanagedType.Bool)] public bool Restartable;
    }

    [DllImport("rstrtmgr.dll", CharSet = CharSet.Unicode)]
    private static extern int RmStartSession(out uint session, int flags, string key);

    [DllImport("rstrtmgr.dll")]
    private static extern int RmEndSession(uint session);

    [DllImport("rstrtmgr.dll", CharSet = CharSet.Unicode)]
    private static extern int RmRegisterResources(uint session, uint files, string[] names, uint apps, RmUniqueProcess[]? processes, uint services, string[]? serviceNames);

    [DllImport("rstrtmgr.dll")]
    private static extern int RmGetList(uint session, out uint needed, ref uint count, [In, Out] RmProcessInfo[]? list, ref uint reasons);
}
