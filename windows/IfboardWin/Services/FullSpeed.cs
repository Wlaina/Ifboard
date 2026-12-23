using System.Runtime.InteropServices;
using System.Windows.Threading;

namespace IfboardWin.Services;

/// <summary>
/// 开窗口这一两秒请 Windows 给全速。
/// Windows 11 会把还没露出窗口的程序当成后台，在大小核处理器上放到小核慢慢跑，
/// 控制中心启动时正好是这种状态，实测要多花一倍多的时间。窗口画完就还给系统管，不多耗电。
/// </summary>
public static class FullSpeed
{
    [StructLayout(LayoutKind.Sequential)]
    private struct PowerThrottling
    {
        public uint Version;
        public uint ControlMask;
        public uint StateMask;
    }

    private const int ProcessPowerThrottling = 4;
    private const uint ExecutionSpeed = 1;

    [DllImport("kernel32.dll")]
    private static extern bool SetProcessInformation(nint process, int infoClass, ref PowerThrottling info, int size);

    [DllImport("kernel32.dll")]
    private static extern nint GetCurrentProcess();

    private static DispatcherTimer? _timer;

    public static void Begin() => Set(ExecutionSpeed);

    /// <summary>要在界面线程上调用；<paramref name="after"/> 之后交还给系统</summary>
    public static void EndAfter(TimeSpan after)
    {
        _timer?.Stop();
        _timer = new DispatcherTimer { Interval = after };
        _timer.Tick += (_, _) =>
        {
            _timer?.Stop();
            Set(0);
        };
        _timer.Start();
    }

    // 控制位写上、状态位为 0 = 不许限速；控制位为 0 = 由系统决定。旧系统不认识这一项，调用失败也无妨
    private static void Set(uint control)
    {
        try
        {
            var info = new PowerThrottling { Version = 1, ControlMask = control, StateMask = 0 };
            _ = SetProcessInformation(GetCurrentProcess(), ProcessPowerThrottling, ref info, Marshal.SizeOf<PowerThrottling>());
        }
        catch
        {
            // 只影响快慢
        }
    }
}
