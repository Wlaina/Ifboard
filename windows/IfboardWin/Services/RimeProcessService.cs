using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using Microsoft.Win32;

namespace IfboardWin.Services;

public static class RimeProcessService
{
    private const string MsPinyinTip =
        "0804:{81D4E9C9-1D3B-41BC-9E6C-4B40BF79E35E}{FA550B04-5AD7-411F-A5AC-CA038EC515D7}";

    public static bool IsEngineRunning()
    {
        var found = Process.GetProcessesByName(Paths.EngineProcess);
        foreach (var p in found) p.Dispose();
        return found.Length > 0;
    }

    public static async Task EnsureEngineRunningAsync()
    {
        if (IsEngineRunning())
            return;

        var server = Paths.FindEngine();
        if (server == null || !File.Exists(server))
            return;

        Process.Start(new ProcessStartInfo
        {
            FileName = server,
            WorkingDirectory = Path.GetDirectoryName(server)!,
            UseShellExecute = true
        });
        await Task.Delay(900);
    }

    /// <summary>引擎是什么时候启动的；没开着或问不到时是 null</summary>
    public static DateTime? EngineStartTime()
    {
        try
        {
            var all = Process.GetProcessesByName(Paths.EngineProcess);
            try { return all.Length > 0 ? all.Min(p => p.StartTime) : null; }
            finally { foreach (var p in all) p.Dispose(); }
        }
        catch { return null; }
    }

    public static async Task StopEngineAsync()
    {
        var server = Paths.FindEngine();
        if (server != null && File.Exists(server) && Process.GetProcessesByName(Paths.EngineProcess).Length > 0)
        {
            try
            {
                using var p = Process.Start(new ProcessStartInfo
                {
                    FileName = server,
                    Arguments = "/quit",
                    WorkingDirectory = Path.GetDirectoryName(server)!,
                    UseShellExecute = false,
                    CreateNoWindow = true
                });
                p?.WaitForExit(3000);
            }
            catch
            {
                // 回退到强制结束进程
            }
        }

        await Task.Delay(300);
        foreach (var name in new[] { Paths.DeployerProcess, Paths.EngineProcess })
        {
            foreach (var proc in Process.GetProcessesByName(name))
            {
                try { proc.Kill(); proc.WaitForExit(1500); } catch { }
                finally { proc.Dispose(); }
            }
        }
        await Task.Delay(250);
    }

    public static async Task<int> RunDeployerAsync(string argument, int timeoutMs = 45000)
    {
        var deployer = Paths.FindDeployer()
            ?? throw new InvalidOperationException("没有找到 Ifboard 的输入引擎，请重新运行一次安装程序。");

        await EnsureEngineRunningAsync();

        return await Task.Run(() =>
        {
            using var p = Process.Start(new ProcessStartInfo
            {
                FileName = deployer,
                Arguments = argument,
                WorkingDirectory = Path.GetDirectoryName(deployer)!,
                UseShellExecute = false,
                CreateNoWindow = true
            }) ?? throw new InvalidOperationException("无法启动 Ifboard 部署工具。");

            if (!p.WaitForExit(timeoutMs))
            {
                try { p.Kill(); } catch { }
                throw new TimeoutException($"部署工具（{argument}）执行超时（{timeoutMs / 1000} 秒）。");
            }
            return p.ExitCode;
        });
    }

    public static Task<int> DeployAsync()
    {
        // 方案不管是下载、导入还是手动放进来的，都在这里让它的 Shift 跟总设置一致
        if (File.Exists(Paths.DefaultCustomYaml))
            RimeConfigService.SyncShiftIntoSchemas(RimeConfigService.LoadPreferences(), Paths.RimeUserDir);
        return RunDeployerAsync("/deploy", 300000); // 换词库后要重新编译，旧电脑上可能要一两分钟
    }

    /// <summary>部署并检查结果：引擎报失败时抛出说明，调用方才不会显示「已生效」</summary>
    public static async Task DeployOrThrowAsync()
    {
        var code = await DeployAsync();
        if (code != 0)
            throw new InvalidOperationException($"部署失败（返回码 {code}），更改未生效。请在控制中心选择「重新部署」。");
    }

    public static Task<int> SyncAsync() => RunDeployerAsync("/sync", 30000);

    public static Task<bool> IsMicrosoftPinyinPresentAsync()
    {
        return Task.FromResult(IsMicrosoftPinyinPresentFromRegistry());
    }

    private static bool IsMicrosoftPinyinPresentFromRegistry()
    {
        try
        {
            using var profileKey = Microsoft.Win32.Registry.CurrentUser.OpenSubKey(@"Control Panel\International\User Profile");
            if (profileKey == null) return false;

            foreach (var subName in profileKey.GetSubKeyNames())
            {
                if (!subName.StartsWith("zh", StringComparison.OrdinalIgnoreCase)) continue;
                using var langKey = profileKey.OpenSubKey(subName);
                if (langKey == null) continue;
                foreach (var valName in langKey.GetValueNames())
                {
                    if (string.Equals(valName, MsPinyinTip, StringComparison.OrdinalIgnoreCase))
                        return true;
                }
            }
            return false;
        }
        catch
        {
            return false;
        }
    }

    public enum MsPinyinRemoval { Removed, NotFound, OnlyOne }

    /// <summary>从所有中文语言里移除微软拼音。某个语言下只剩它一个输入法时不删，免得那个语言打不了字</summary>
    public static Task<MsPinyinRemoval> RemoveMicrosoftPinyinAsync() => Task.Run(() =>
    {
        var script = $@"
$ErrorActionPreference = 'Stop'
$langs = Get-WinUserLanguageList
$removed = $false; $only = $false
foreach ($l in $langs) {{
    if ($l.LanguageTag -notlike 'zh*') {{ continue }}
    $tip = @($l.InputMethodTips) | Where-Object {{ $_ -eq '{MsPinyinTip}' }} | Select-Object -First 1
    if (-not $tip) {{ continue }}
    if ($l.InputMethodTips.Count -le 1) {{ $only = $true; continue }}
    [void]$l.InputMethodTips.Remove($tip); $removed = $true
}}
if ($removed) {{ Set-WinUserLanguageList $langs -Force; 'REMOVED' }} elseif ($only) {{ 'ONLY' }} else {{ 'NONE' }}";
        var (output, error) = RunPowerShell(script);
        if (output.Contains("REMOVED", StringComparison.Ordinal)) return MsPinyinRemoval.Removed;
        if (output.Contains("ONLY", StringComparison.Ordinal)) return MsPinyinRemoval.OnlyOne;
        if (output.Contains("NONE", StringComparison.Ordinal)) return MsPinyinRemoval.NotFound;
        var reason = error.Split('\n').Select(l => l.Trim()).FirstOrDefault(l => l.Length > 0);
        throw new InvalidOperationException(reason ?? "系统没有返回结果，请到 Windows 设置的「语言和区域」里手动移除。");
    });

    private static (string Output, string Error) RunPowerShell(string script)
    {
        using var p = Process.Start(new ProcessStartInfo
        {
            FileName = "powershell.exe",
            Arguments = $"-NoProfile -NonInteractive -ExecutionPolicy Bypass -Command \"{script.Replace("\"", "\\\"")}\"",
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
            CreateNoWindow = true
        }) ?? throw new InvalidOperationException("无法启动 PowerShell。");

        // 两路一起读：只读一路时另一路写满会互相等死
        var stdout = p.StandardOutput.ReadToEndAsync();
        var stderr = p.StandardError.ReadToEndAsync();
        if (!p.WaitForExit(30000))
        {
            try { p.Kill(entireProcessTree: true); } catch { }
            throw new TimeoutException("系统 30 秒没有响应。");
        }
        return (stdout.GetAwaiter().GetResult(), stderr.GetAwaiter().GetResult());
    }

    private const string LangBarRegPath = @"Software\Microsoft\CTF\LangBar";
    private static readonly Guid ClsidTfLangBarMgr = new("ebb08c45-6c4a-4fdc-ae53-4eb8c4c7db8e");

    // 取值与 Windows SDK ctfutb.h 保持一致（10.0.26100.0）
    private const uint TF_SFT_HIDDEN = 0x00000008;
    private const uint TF_SFT_EXTRAICONSONMINIMIZED = 0x00000200;
    private const uint TF_SFT_NOEXTRAICONSONMINIMIZED = 0x00000400;

    [ComImport]
    [Guid("87955690-e627-11d2-8ddb-00105a2799b5")]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface ITfLangBarMgr
    {
        [PreserveSig]
        int AdviseEventSink([MarshalAs(UnmanagedType.Interface)] object pSink, nint hwnd, uint dwFlags, out uint pdwCookie);
        [PreserveSig]
        int UnadviseEventSink(uint dwCookie);
        [PreserveSig]
        int GetThreadMarshalInterface(uint dwThreadId, uint dwType, ref Guid riid, [MarshalAs(UnmanagedType.IUnknown)] out object ppunk);
        [PreserveSig]
        int GetThreadLangBarItemMgr(uint dwThreadId, [MarshalAs(UnmanagedType.IUnknown)] out object pplbi, out uint pdwThreadid);
        [PreserveSig]
        int GetInputProcessorProfiles(uint dwThreadId, [MarshalAs(UnmanagedType.IUnknown)] out object ppaip, out uint pdwThreadid);
        [PreserveSig]
        int RestoreLastFocus(out uint dwThreadId, int fPrev);
        [PreserveSig]
        int SetModalInput([MarshalAs(UnmanagedType.Interface)] object pSink, uint dwThreadId, uint dwFlags);
        [PreserveSig]
        int ShowFloating(uint dwFlags);
        [PreserveSig]
        int GetShowFloatingStatus(out uint pdwFlags);
    }

    /// <summary>
    /// 控制 Windows 任务栏右下角输入指示器中的「中 / 英」输入模式图标。
    /// Windows 11 的新版输入指示器总会显示 TSF 输入模式按钮，ITfLangBarMgr::ShowFloating 对它无效，
    /// 且本机实测不接受 MINIMIZED / DOCK，只接受 SHOWNORMAL 与 HIDDEN。
    /// 因此隐藏 = 切到「桌面语言栏」模式并将语言栏设为 HIDDEN | NOEXTRAICONS；
    /// 显示 = 关闭「桌面语言栏」，恢复系统默认输入指示器。两步均可逆，且保留用户原有的切换模式设置。
    /// </summary>
    public static void ApplyTaskbarImeIconState(bool show)
    {
        try
        {
            using var key = Registry.CurrentUser.CreateSubKey(LangBarRegPath, writable: true);
            if (key != null)
            {
                // 语言栏本体始终保持隐藏，避免关闭新版指示器后在桌面上浮出旧式语言栏
                key.SetValue("ShowStatus", 3, RegistryValueKind.DWord);
                key.SetValue("ExtraIconsOnMinimized", show ? 1 : 0, RegistryValueKind.DWord);
            }
        }
        catch
        {
            // 忽略注册表受限异常，继续尝试 COM 接口控制
        }

        // 先把旧式语言栏设为隐藏，再切换指示器模式，避免切换瞬间浮出语言栏
        RunInSta(() =>
        {
            object? comObj = null;
            try
            {
                var mgrType = Type.GetTypeFromCLSID(ClsidTfLangBarMgr);
                if (mgrType == null) return;
                comObj = Activator.CreateInstance(mgrType);
                if (comObj is not ITfLangBarMgr mgr) return;
                _ = mgr.ShowFloating(TF_SFT_HIDDEN |
                                     (show ? TF_SFT_EXTRAICONSONMINIMIZED : TF_SFT_NOEXTRAICONSONMINIMIZED));
            }
            catch
            {
                // 部分精简或远程会话环境不支持 TSF COM 时静默忽略
            }
            finally
            {
                if (comObj != null && Marshal.IsComObject(comObj))
                {
                    try { Marshal.FinalReleaseComObject(comObj); } catch { }
                }
            }
        });

        if (IsLegacyLanguageBarEnabled() == !show)
            return;

        var legacyBar = show ? string.Empty : " -UseLegacyLanguageBar";
        var script =
            "$o = Get-WinLanguageBarOption; " +
            "if ($o.IsLegacySwitchingMode) { Set-WinLanguageBarOption -UseLegacySwitchMode" + legacyBar + " } " +
            "else { Set-WinLanguageBarOption" + legacyBar + " }; 'OK'";
        try
        {
            RunPowerShell(script);
        }
        catch
        {
            // PowerShell 不可用时静默忽略
        }
    }

    /// <summary>
    /// 查询任务栏「中 / 英」输入模式图标当前是否可见（即未启用「桌面语言栏」隐藏模式）。
    /// </summary>
    public static bool IsTaskbarImeIconVisible() => IsLegacyLanguageBarEnabled() != true;

    /// <summary>
    /// 读取「使用桌面语言栏」开关：Set-WinLanguageBarOption 将其保存在
    /// HKCU\Control Panel\Desktop\UserPreferencesMask 第 6 字节的最低位（本机实测）。
    /// </summary>
    private static bool? IsLegacyLanguageBarEnabled()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"Control Panel\Desktop");
            if (key?.GetValue("UserPreferencesMask") is byte[] mask && mask.Length > 5)
                return (mask[5] & 0x01) != 0;
        }
        catch
        {
            // 读取失败时交由调用方按未知处理
        }
        return null;
    }

    private static void RunInSta(Action action)
    {
        if (Thread.CurrentThread.GetApartmentState() == ApartmentState.STA)
        {
            action();
            return;
        }

        var thread = new Thread(() => action())
        {
            IsBackground = true
        };
        thread.SetApartmentState(ApartmentState.STA);
        thread.Start();
        thread.Join(3000);
    }
}
