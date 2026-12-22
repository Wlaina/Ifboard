using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows.Threading;
using IfboardWin.Models;
using IfboardWin.Services;
using WinForms = System.Windows.Forms;

namespace IfboardWin;

/// <summary>任何软件里都能按的快捷键：按设置登记，按下后执行对应功能</summary>
public partial class App
{
    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool RegisterHotKey(IntPtr hWnd, int id, uint mods, uint vk);

    [DllImport("user32.dll")]
    private static extern bool UnregisterHotKey(IntPtr hWnd, int id);

    private const uint ModAlt = 1, ModControl = 2, ModShift = 4, ModNoRepeat = 0x4000;

    /// <summary>只收 WM_HOTKEY 的消息窗口（不初始化 WPF 渲染，常驻零开销）</summary>
    private sealed class HotkeyHost : WinForms.NativeWindow
    {
        private const int WM_HOTKEY = 0x0312;
        private readonly Action<int> _onHotkey;

        public HotkeyHost(Action<int> onHotkey)
        {
            _onHotkey = onHotkey;
            CreateHandle(new WinForms.CreateParams { Caption = "IfboardHotkey", Parent = new IntPtr(-3) });
        }

        protected override void WndProc(ref WinForms.Message m)
        {
            if (m.Msg == WM_HOTKEY) _onHotkey(m.WParam.ToInt32());
            base.WndProc(ref m);
        }
    }

    private HotkeyHost? _hotkeyHost;
    /// <summary>已登记的：id 是 Hotkeys.All 里的位置 + 1</summary>
    private readonly Dictionary<int, Chord> _registeredHotkeys = [];
    /// <summary>别的程序占着、没登记上的</summary>
    private readonly Dictionary<string, Chord> _blockedHotkeys = [];
    private readonly HashSet<string> _blockedNotified = [];
    private bool _hotkeysSuspended;

    /// <summary>别的程序占着这项的快捷键</summary>
    public bool IsHotkeyBlocked(string id) => _blockedHotkeys.ContainsKey(id);

    /// <summary>按设置重新登记，只动有变化的；在界面线程调用</summary>
    public void ApplyHotkeys(AppSettings settings, bool notify = true)
    {
        if (_isExplicitExit) return;
        var wanted = new Dictionary<int, Chord>();
        if (!_hotkeysSuspended)
        {
            for (var i = 0; i < Hotkeys.All.Count; i++)
            {
                var action = Hotkeys.All[i];
                if (action.Global && Hotkeys.Available(action.Id, settings) && Hotkeys.Get(action, settings) is { } chord)
                    wanted[i + 1] = chord;
            }
        }

        foreach (var (id, chord) in _registeredHotkeys.ToList())
        {
            if (wanted.TryGetValue(id, out var same) && same == chord) continue;
            UnregisterHotKey(_hotkeyHost!.Handle, id);
            _registeredHotkeys.Remove(id);
        }
        if (!_hotkeysSuspended) _blockedHotkeys.Clear();
        if (wanted.Count == 0) return;

        // 消息窗口建在界面线程上，同步响应 WM_HOTKEY 可直接承接系统授予的前台切换权限
        _hotkeyHost ??= new HotkeyHost(OnHotkey);
        foreach (var (id, chord) in wanted)
        {
            if (_registeredHotkeys.ContainsKey(id)) continue;
            if (RegisterHotKey(_hotkeyHost.Handle, id, Mods(chord), (uint)chord.Vk))
            {
                _registeredHotkeys[id] = chord;
                continue;
            }
            var action = Hotkeys.All[id - 1];
            _blockedHotkeys[action.Id] = chord;
            if (notify && _blockedNotified.Add(action.Id + chord))
                ShowTrayNotification($"{chord} 被占用", $"另一个程序已经占用了 {chord}。可以在「控制中心 → 快捷键」给「{action.Name}」换一个。");
        }
    }

    /// <summary>试着登记一下，看有没有被别的程序占着</summary>
    public bool CanRegisterHotkey(Chord chord)
    {
        const int probe = 0x1000;
        _hotkeyHost ??= new HotkeyHost(OnHotkey);
        if (!RegisterHotKey(_hotkeyHost.Handle, probe, Mods(chord), (uint)chord.Vk)) return false;
        UnregisterHotKey(_hotkeyHost.Handle, probe);
        return true;
    }

    private static uint Mods(Chord c) => ModNoRepeat | (c.Alt ? ModAlt : 0) | (c.Ctrl ? ModControl : 0) | (c.Shift ? ModShift : 0);

    /// <summary>在设置里录新快捷键时先全部放开，不然按下旧的会直接执行</summary>
    public void SuspendHotkeys(bool suspend)
    {
        if (_hotkeysSuspended == suspend) return;
        _hotkeysSuspended = suspend;
        ApplyHotkeys(AppSettingsService.Load(), notify: false);
    }

    private void DisposeHotkeys()
    {
        if (_hotkeyHost == null) return;
        foreach (var id in _registeredHotkeys.Keys) UnregisterHotKey(_hotkeyHost.Handle, id);
        _registeredHotkeys.Clear();
        _hotkeyHost.DestroyHandle();
        _hotkeyHost = null;
    }

    /// <summary>菜单里跟在名字后面的「（Alt+V）」，没设就不写</summary>
    private static string HotkeySuffix(string id, AppSettings settings) =>
        Hotkeys.Find(id) is { } action && Hotkeys.Get(action, settings) is { } chord ? $"（{chord}）" : "";

    private void OnHotkey(int id)
    {
        if (id < 1 || id > Hotkeys.All.Count || _isExplicitExit) return;
        var action = Hotkeys.All[id - 1].Id;
        var target = GetForegroundWindow();
        // 主键被热键吃掉了，原窗口只看到 Alt 按下又松开，会去激活菜单栏
        ClipPanelWindow.MaskLoneAlt();
        try
        {
            switch (action)
            {
                case Hotkeys.Clip: ShowClipPanel(); break;
                case Hotkeys.Transfer: ShowTransferWindow(ExplorerSelection.Get(target)); break;
                case Hotkeys.Plain: _ = PastePlainAsync(target); break;
                case Hotkeys.Pin1: _ = PastePinnedAsync(target, 0); break;
                case Hotkeys.Pin2: _ = PastePinnedAsync(target, 1); break;
                case Hotkeys.Pin3: _ = PastePinnedAsync(target, 2); break;
                case Hotkeys.Sync: _ = RunTrayWebDavSyncAsync(); break;
                case Hotkeys.ClipSync: _ = ToggleClipboardSyncAsync(); break;
                case Hotkeys.Main: ShowMainWindow(); break;
                case Hotkeys.Deploy: _ = SafeDeployFromTrayAsync(); break;
                case Hotkeys.Restart: _ = RestartImeAsync(); break;
            }
        }
        catch (Exception ex)
        {
            ShowTrayNotification("快捷键没有执行成功", ex.Message, isError: true);
        }
    }

    private async Task PastePlainAsync(IntPtr target)
    {
        string text;
        try { text = WinForms.Clipboard.GetText(WinForms.TextDataFormat.UnicodeText); }
        catch (ExternalException) { text = ""; }
        if (text.Length == 0)
        {
            ShowTrayNotification("没有可以粘贴的文字", "剪贴板里现在不是文字。");
            return;
        }
        // 当成自己写的：原来标了「不要记录」的内容（比如密码管理器复制的）不会因此进历史和同步
        await PasteEntryAsync(target, new ClipEntry
        {
            Id = "", Mime = "text/plain", Data = Encoding.UTF8.GetBytes(text), FromId = "", FromName = ""
        });
    }

    private async Task PastePinnedAsync(IntPtr target, int index)
    {
        var pinned = ClipHistory.Split(ClipHistory.Snapshot(), "").Pinned;
        if (index >= pinned.Count)
        {
            ShowTrayNotification($"还没有第 {index + 1} 个固定条目", "在剪贴板面板里右键一条内容就能固定，固定区从上往下数。");
            return;
        }
        await PasteEntryAsync(target, pinned[index]);
    }

    private async Task PasteEntryAsync(IntPtr target, ClipEntry entry)
    {
        if (!ClipboardSyncService.PutOnClipboard(entry))
        {
            ShowTrayNotification("没有粘贴成功", entry.IsFile ? "这个文件已经不在了。" : "剪贴板正被别的程序占用，请再按一次。");
            return;
        }
        GetWindowThreadProcessId(target, out var pid);
        if (Elevation.BlocksInput(pid))
        {
            ShowTrayNotification("已复制，请自己按 Ctrl+V", "这个窗口是用管理员身份打开的，Windows 不允许 Ifboard 替你粘贴。");
            return;
        }
        // 等手指离开快捷键，不然 Ctrl+V 会变成 Ctrl+Shift+V 之类
        await ClipPanelWindow.WaitModifiersReleasedAsync();
        if (GetForegroundWindow() == target) ClipPanelWindow.SendCtrlV();
    }

    private async Task RestartImeAsync()
    {
        var engine = Paths.FindEngine();
        if (engine == null || !File.Exists(engine))
        {
            ShowTrayNotification("没有找到输入法", "请重新安装 Ifboard。", isError: true);
            return;
        }
        if (!await OperationGate.WaitAsync(0))
        {
            ShowTrayNotification("Ifboard", "当前已有任务正在执行，请稍后再试。");
            return;
        }
        try
        {
            await Task.Run(RimeProcessService.StopEngineAsync);
            await RimeProcessService.EnsureEngineRunningAsync();
            ShowTrayNotification("Ifboard", "输入法已重启。");
        }
        finally
        {
            OperationGate.Release();
        }
    }
}
