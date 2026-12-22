using System.Runtime.InteropServices;

namespace IfboardWin.Services;

/// <summary>
/// 用户多久没碰键盘鼠标了。自动同步要跑 IfboardDeployer /sync，期间输入法暂停输入，
/// 所以只在用户空闲时做，免得打字打到一半被打断。
/// </summary>
public static class UserIdle
{
    /// <summary>空闲这么久才做后台的完整同步</summary>
    public static readonly TimeSpan SyncThreshold = TimeSpan.FromMinutes(3);

    [StructLayout(LayoutKind.Sequential)]
    private struct LastInputInfo
    {
        public uint cbSize;
        public uint dwTime;
    }

    [DllImport("user32.dll")]
    private static extern bool GetLastInputInfo(ref LastInputInfo plii);

    /// <summary>距离最后一次键盘 / 鼠标输入的时间；读不到时按「一直空闲」处理，不挡同步</summary>
    public static TimeSpan Elapsed
    {
        get
        {
            var info = new LastInputInfo { cbSize = (uint)Marshal.SizeOf<LastInputInfo>() };
            if (!GetLastInputInfo(ref info)) return TimeSpan.MaxValue;
            // dwTime 和 Environment.TickCount 一样是 32 位毫秒计数，约 49.7 天回绕一次，按无符号相减即可
            var ms = unchecked((uint)Environment.TickCount - info.dwTime);
            return TimeSpan.FromMilliseconds(ms);
        }
    }

    public static bool IdleEnoughForSync => Elapsed >= SyncThreshold;
}
