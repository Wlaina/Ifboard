using System.Runtime.InteropServices;
using System.Text;

namespace IfboardWin.Services;

/// <summary>
/// 安装包若是「以管理员身份运行」的，装完拉起的控制中心也会带着管理员权限，
/// Windows 就不让普通程序往它的窗口里拖文件。发现这种情况时借用桌面的普通权限重开一次。
/// </summary>
public static class Elevation
{
    /// <summary>重开时带上，避免万一又拿到管理员权限时反复重开</summary>
    public const string RelaunchedFlag = "--relaunched";

    public static string[] StripFlag(string[] args) => args.Where(a => a != RelaunchedFlag).ToArray();

    /// <summary>已经用普通权限重开、当前进程应当退出时返回 true；不需要或做不到时返回 false，照常运行</summary>
    public static bool RelaunchAsNormalUser(string[] args)
    {
        if (args.Contains(RelaunchedFlag)) return false;
        IntPtr token = default, primary = default, shell = default, env = default;
        try
        {
            if (TokenType(GetCurrentProcess()) != TokenElevationTypeFull) return false;
            var exe = Environment.ProcessPath;
            if (string.IsNullOrEmpty(exe)) return false;

            GetWindowThreadProcessId(GetShellWindow(), out var pid);
            if (pid == 0) return false;
            shell = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid);
            // 桌面本身也是管理员权限时，重开也降不下来
            if (shell == default || TokenType(shell) == TokenElevationTypeFull) return false;
            if (!OpenProcessToken(shell, TOKEN_DUPLICATE | TOKEN_QUERY, out token)) return false;
            if (!DuplicateTokenEx(token, TOKEN_FOR_LAUNCH, default, SecurityImpersonation, TokenPrimary, out primary)) return false;

            var line = new StringBuilder(BuildCommandLine(exe, args.Append(RelaunchedFlag)));
            var si = new STARTUPINFO { cb = Marshal.SizeOf<STARTUPINFO>() };
            // 环境变量要用登录用户自己的：沿用管理员进程的，APPDATA 等会指到管理员账户那边，读不到用户的词库和设置
            if (!CreateEnvironmentBlock(out env, primary, false)) env = default;
            if (!CreateProcessWithTokenW(primary, 0, exe, line, env == default ? 0 : CREATE_UNICODE_ENVIRONMENT, env, System.IO.Path.GetDirectoryName(exe), ref si, out var pi))
                return false;
            CloseHandle(pi.hThread);
            CloseHandle(pi.hProcess);
            return true;
        }
        catch
        {
            return false;
        }
        finally
        {
            if (env != default) DestroyEnvironmentBlock(env);
            if (primary != default) CloseHandle(primary);
            if (token != default) CloseHandle(token);
            if (shell != default) CloseHandle(shell);
        }
    }

    /// <summary>按 Windows 的规则拼命令行：引号前和末尾的反斜杠要翻倍</summary>
    public static string BuildCommandLine(string exe, IEnumerable<string> args)
    {
        var sb = new StringBuilder("\"").Append(exe).Append('"');
        foreach (var a in args)
        {
            sb.Append(" \"");
            var slashes = 0;
            foreach (var c in a)
            {
                if (c == '\\') { slashes++; continue; }
                sb.Append('\\', c == '"' ? slashes * 2 + 1 : slashes).Append(c);
                slashes = 0;
            }
            sb.Append('\\', slashes * 2).Append('"');
        }
        return sb.ToString();
    }

    /// <summary>对方是管理员权限而自己不是：Windows 不让往它的窗口里发按键，替不了用户粘贴</summary>
    public static bool BlocksInput(uint pid)
    {
        if (pid == 0 || TokenType(GetCurrentProcess()) == TokenElevationTypeFull) return false;
        var h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid);
        if (h == default) return false;
        try { return TokenType(h) == TokenElevationTypeFull; }
        finally { CloseHandle(h); }
    }

    private static int TokenType(IntPtr process)
    {
        if (!OpenProcessToken(process, TOKEN_QUERY, out var t)) return 0;
        try { return GetTokenInformation(t, TokenElevationTypeClass, out var v, sizeof(int), out _) ? v : 0; }
        finally { CloseHandle(t); }
    }

    private const uint PROCESS_QUERY_LIMITED_INFORMATION = 0x1000;
    private const uint TOKEN_DUPLICATE = 0x2, TOKEN_QUERY = 0x8;
    // ASSIGN_PRIMARY | DUPLICATE | QUERY | ADJUST_DEFAULT | ADJUST_SESSIONID
    private const uint TOKEN_FOR_LAUNCH = 0x1 | 0x2 | 0x8 | 0x80 | 0x100;
    private const int CREATE_UNICODE_ENVIRONMENT = 0x400;
    private const int TokenElevationTypeClass = 18, TokenElevationTypeFull = 2;
    private const int SecurityImpersonation = 2, TokenPrimary = 1;

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct STARTUPINFO
    {
        public int cb;
        public string? lpReserved, lpDesktop, lpTitle;
        public int dwX, dwY, dwXSize, dwYSize, dwXCountChars, dwYCountChars, dwFillAttribute, dwFlags;
        public short wShowWindow, cbReserved2;
        public IntPtr lpReserved2, hStdInput, hStdOutput, hStdError;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PROCESS_INFORMATION { public IntPtr hProcess, hThread; public int dwProcessId, dwThreadId; }

    [DllImport("userenv.dll", SetLastError = true)] private static extern bool CreateEnvironmentBlock(out IntPtr env, IntPtr token, bool inherit);
    [DllImport("userenv.dll")] private static extern bool DestroyEnvironmentBlock(IntPtr env);
    [DllImport("kernel32.dll")] private static extern IntPtr GetCurrentProcess();
    [DllImport("kernel32.dll")] private static extern IntPtr OpenProcess(uint access, bool inherit, uint pid);
    [DllImport("kernel32.dll")] private static extern bool CloseHandle(IntPtr h);
    [DllImport("user32.dll")] private static extern IntPtr GetShellWindow();
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint pid);
    [DllImport("advapi32.dll")] private static extern bool OpenProcessToken(IntPtr process, uint access, out IntPtr token);
    [DllImport("advapi32.dll")] private static extern bool GetTokenInformation(IntPtr token, int cls, out int value, int len, out int ret);
    [DllImport("advapi32.dll")] private static extern bool DuplicateTokenEx(IntPtr token, uint access, IntPtr attrs, int level, int type, out IntPtr dup);
    [DllImport("advapi32.dll", CharSet = CharSet.Unicode)]
    private static extern bool CreateProcessWithTokenW(IntPtr token, int logonFlags, string app, StringBuilder cmd, int flags,
        IntPtr env, string? dir, ref STARTUPINFO si, out PROCESS_INFORMATION pi);
}
