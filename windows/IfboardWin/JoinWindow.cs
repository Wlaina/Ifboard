using System.Collections;
using System.IO;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Threading;
using IfboardWin.Services;
using IfboardWin.Theme;
using QRCoder;

namespace IfboardWin;

/// <summary>
/// 扫码配对：显示二维码给手机扫，或者用上粘贴来的二维码内容。连上以后由有配对信息的那台点「允许」，再问要不要把设置搬过来。
/// 与安卓端 JoinActivity.kt 一致。
/// </summary>
internal sealed class JoinWindow : Window
{
    /// <summary>显示二维码。gives：这台给配对信息；false 是这台想加入。这台的配对或设置变了时返回 true</summary>
    public static bool ShowCode(Window? owner, bool gives) => Open(owner, w =>
    {
        if (!gives && ClipboardSyncService.IsPaired) w.ConfirmReplace(() => w.ShowPage(false));
        else w.ShowPage(gives && ClipboardSyncService.IsPaired);
    });

    /// <summary>粘贴来的二维码内容，和手机扫到一样处理</summary>
    public static bool UseTicket(Window? owner, string text) => Open(owner, w => w.OnTicket(text));

    private static bool Open(Window? owner, Action<JoinWindow> start)
    {
        var w = new JoinWindow(owner);
        w.Loaded += (_, _) => start(w);
        w.ShowDialog();
        if (w._login != null) SyncWizardWindow.Run(owner, directMethod: w._login);
        return w._changed;
    }

    private const string Expired = "这个二维码已经过期。请在那台设备上点「换一个码」。";
    private const string Unreachable = "无法连接。请检查二维码是否失效，以及两台设备是否连接同一 Wi-Fi。" +
        "有的 Wi-Fi（酒店、公司、访客网络）不让设备互相连接，这时请改用粘贴配对信息。";

    private readonly StackPanel _panel = new() { Margin = new Thickness(28, 24, 28, 24) };
    private readonly CancellationTokenSource _cts = new();
    private JoinSession? _session;
    private bool _changed;
    private bool _locked;
    private string? _login;

    private JoinWindow(Window? owner)
    {
        Title = "扫码配对";
        Owner = owner;
        Width = 480;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.NoResize;
        WindowReveal.Attach(this);
        WindowStartupLocation = owner != null ? WindowStartupLocation.CenterOwner : WindowStartupLocation.CenterScreen;
        SetResourceReference(BackgroundProperty, "WpCanvasBrush");
        SetResourceReference(ForegroundProperty, "WpTextBrush");
        SetResourceReference(FontFamilyProperty, "WpUiFont");
        Content = _panel;
        // 换到一半关掉会留下半套设置
        Closing += (_, e) => e.Cancel = _locked;
        Closed += (_, _) =>
        {
            _cts.Cancel();
            _session?.Close();
        };
    }

    // ---------------------------------------------------------------- 页面

    private void Page(string title, string note)
    {
        _panel.Children.Clear();
        var t = new TextBlock { Text = title, FontSize = 22, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 8) };
        if (TryFindResource("WpSerifFont") is FontFamily f) t.FontFamily = f;
        _panel.Children.Add(t);
        if (note.Length > 0) Note(note);
    }

    private TextBlock Note(string text, bool error = false)
    {
        var t = new TextBlock { Text = text, FontSize = 13, LineHeight = 20, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 12) };
        t.SetResourceReference(TextBlock.ForegroundProperty, error ? "WpErrorBrush" : "WpTextSecondaryBrush");
        _panel.Children.Add(t);
        return t;
    }

    private void Card(string title, string text)
    {
        var col = new StackPanel();
        col.Children.Add(new TextBlock { Text = title, FontSize = 16, FontWeight = FontWeights.SemiBold, Margin = new Thickness(0, 0, 0, 4) });
        var d = new TextBlock { Text = text, FontSize = 13, LineHeight = 20, TextWrapping = TextWrapping.Wrap };
        d.SetResourceReference(TextBlock.ForegroundProperty, "WpTextSecondaryBrush");
        col.Children.Add(d);
        var b = new Border { Child = col, CornerRadius = new CornerRadius(24), BorderThickness = new Thickness(1), Padding = new Thickness(20, 16, 20, 16), Margin = new Thickness(0, 0, 0, 14) };
        b.SetResourceReference(Border.BackgroundProperty, "WpCardBgBrush");
        b.SetResourceReference(Border.BorderBrushProperty, "WpGlassBorderBrush");
        _panel.Children.Add(b);
    }

    private StackPanel Buttons(params (string Text, bool Primary, Action OnClick)[] buttons)
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 6, 0, 0) };
        foreach (var (text, primary, onClick) in buttons)
        {
            var b = new Button { Content = text, Margin = new Thickness(10, 0, 0, 0) };
            if (TryFindResource(primary ? "BrandButtonStyle" : "GhostButtonStyle") is Style s) b.Style = s;
            b.Click += (_, _) => onClick();
            row.Children.Add(b);
        }
        _panel.Children.Add(row);
        return row;
    }

    private void Failed(string why)
    {
        Page("没有连上", why);
        Buttons(("关闭", true, Close));
    }

    private async void Go(Func<CancellationToken, Task> work)
    {
        try
        {
            await work(_cts.Token);
        }
        catch (OperationCanceledException)
        {
            // 窗口关了
        }
        catch (Exception e) when (!_cts.IsCancellationRequested)
        {
            _session?.Close();
            Failed(e is JoinFlow.LostException ? "和那台设备的连接断开了，请重新来一次。" : "连接出错了，请重新来一次。");
        }
        catch (Exception)
        {
            // 窗口已经关了，没有地方显示
        }
    }

    // ---------------------------------------------------------------- 连接

    private void OnTicket(string text)
    {
        var t = JoinTicket.Parse(text, out var problem);
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        if (t == null) Failed(problem == JoinTicket.Problem.TooNew ? "另一台设备的版本较新，请先更新本机 Ifboard。" : "内容不完整，请重新复制一次。");
        // 差十分钟以上才不试：两台设备的钟可能不一样准
        else if (t.Expired(now - 10 * 60_000)) Failed(Expired);
        else if (!t.Gives && !ClipboardSyncService.IsPaired) Failed("请先在一台设备上选择「这是第一台设备」并完成配置。");
        else if (t.Gives && ClipboardSyncService.IsPaired) ConfirmReplace(() => Connect(t));
        else Connect(t);
    }

    private void ConfirmReplace(Action onYes)
    {
        Page("更换配对信息？", "更换后将断开与原设备组的同步连接。");
        Buttons(("取消", false, Close), ("继续", true, onYes));
    }

    private void Connect(JoinTicket t)
    {
        Page("正在连接…", "两台设备要在同一个 Wi-Fi 里，或者已经在用 Cloudflare 中转。");
        Go(async ct =>
        {
            var s = await JoinLink.ConnectAsync(t, JoinFlow.Hello(ClipboardSyncService.SelfName), ct);
            if (s == null)
            {
                Failed(t.Expired(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()) ? Expired : Unreachable);
                return;
            }
            _session = s;
            await (t.Gives ? JoinPeerAsync(s, ct) : GivePeerAsync(s, ct));
        });
    }

    private void ShowPage(bool gives)
    {
        Page(gives ? "用新手机扫这个码" : "用设置好的手机扫这个码",
            gives ? "请在新设备的「同步向导」中选择「已有同步设备 → 扫一扫」。"
                : "在已经设置好的手机上打开 Ifboard 的「同步向导」，选「添加设备」，再点「扫一扫」。");
        var settings = AppSettingsService.Load();
        // 只有免费中转的地址能放进二维码；自建中继的地址里有访问密钥
        var relay = gives && SyncPolicy.ResolvePrimaryMethod(settings) == SyncPolicy.MethodCloudflare &&
                    ClipboardSyncService.NormalizeRelayUrl(settings.RelayUrl) is { } u && u.StartsWith("wss://", StringComparison.Ordinal) && !SyncInvite.IsSelfHosted(u)
            ? "https://" + u[6..] : null;
        Go(async ct =>
        {
            using var host = new JoinLink.Host(ClipSyncCrypto.RandomBytes(15), gives, JoinFlow.Hello(ClipboardSyncService.SelfName), relay);
            var ticket = host.Ticket();
            if (ticket.Lan.Count == 0 && relay == null)
            {
                Failed("请将两台设备连接至同一网络后重试。");
                return;
            }
            var text = ticket.Text();
            _panel.Children.Add(QrBox(text));
            var left = Note("");
            left.TextAlignment = TextAlignment.Center;
            left.FontSize = 15;
            Note("二维码仅限本人设备使用，请勿分享。使用一次、超过 5 分钟或关闭窗口后失效。");
            var copied = Note("另一台设备不能扫码（比如也是电脑）：点「复制」，粘贴到那台的「输入配对信息」里。");
            Buttons(
                ("复制", false, () => copied.Text = ClipboardSyncService.CopySensitiveText(text)
                    ? "配对信息已复制，请在另一台设备上粘贴。此内容不记录、不参与同步。"
                    : "复制失败，请再点一次。"),
                ("关闭", true, Close));

            var end = DateTime.UtcNow.AddMinutes(JoinTicket.ValidMinutes);
            void Tick() => left.Text = $"还有 {(end - DateTime.UtcNow is { Ticks: > 0 } r ? r : TimeSpan.Zero):m\\:ss}";
            Tick();
            var clock = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(500) };
            clock.Tick += (_, _) => Tick();
            clock.Start();
            JoinSession? s;
            try { s = await host.WaitAsync(TimeSpan.FromMinutes(JoinTicket.ValidMinutes), ct); }
            finally { clock.Stop(); }
            if (s == null)
            {
                Page("这个码已经作废", "为了安全，二维码只在 5 分钟里有效。");
                Buttons(("关闭", false, Close), ("换一个码", true, () => ShowPage(gives)));
                return;
            }
            _session = s;
            Activate();
            await (gives ? GivePeerAsync(s, ct) : JoinPeerAsync(s, ct));
        });
    }

    // ---------------------------------------------------------------- 给配对信息

    private async Task GivePeerAsync(JoinSession s, CancellationToken ct)
    {
        var answer = new TaskCompletionSource<bool>();
        Page($"让「{s.PeerName}」加入？", "授权后，该设备可访问同步的剪贴板、词库和文件。");
        Card($"核对数字  {s.Code}", "请核对两台设备上的数字。数字不一致或设备非本人所有时，请拒绝。");
        Buttons(("不允许", false, () => answer.TrySetResult(false)), ("允许", true, () => answer.TrySetResult(true)));
        bool ok;
        try { ok = await answer.Task.WaitAsync(JoinFlow.Decide, ct); }
        catch (TimeoutException) { ok = false; }
        var code = ClipboardSyncService.CurrentPairingCode();
        if (!ok || code == null)
        {
            await JoinFlow.DenyAsync(s);
            Close();
            return;
        }
        Page("正在加入…", "");
        var settings = AppSettingsService.Load();
        var method = SyncPolicy.ResolvePrimaryMethod(settings);
        var relay = SyncPolicy.IsRelay(method) && ClipboardSyncService.NormalizeRelayUrl(SyncPolicy.RelayAddress(settings)) is { } u ? "http" + u[2..] : null;
        bool joined;
        try
        {
            joined = await JoinFlow.AllowAsync(s, new JoinFlow.Invite(code, relay, method), ct);
        }
        catch (IOException)
        {
            s.Close();
            // 配对信息可能已经送到，只是回话没收到
            Page("连接断开了", $"请在「{s.PeerName}」上确认是否已加入，未加入时可重试。");
            Buttons(("关闭", true, Close));
            return;
        }
        if (!joined)
        {
            s.Close();
            Failed($"「{s.PeerName}」没有加入成功，原因看那台设备上的提示。");
            return;
        }
        Page($"「{s.PeerName}」已经加入", "等待对方选择是否迁移设置，请勿关闭此窗口。");
        var st = Note("");
        var moved = await JoinFlow.ServeAsync(s,
            (kind, _) => MoveSettings.PackAsync(kind == JoinFlow.Full, ct),
            p => st.Text = p == 0 ? "正在整理设置和词库…" : $"正在搬过去 {p}%", ct);
        ct.ThrowIfCancellationRequested();
        Page("完成", moved ? $"设置已经搬到「{s.PeerName}」。" : $"「{s.PeerName}」已经加入同步。");
        Buttons(("完成", true, Close));
    }

    // ---------------------------------------------------------------- 加入

    private async Task JoinPeerAsync(JoinSession s, CancellationToken ct)
    {
        Page($"等「{s.PeerName}」点「允许」", "请看那台设备的屏幕。");
        Card($"核对数字  {s.Code}", "两边显示的数字应该一样。");
        if (await JoinFlow.WaitInviteAsync(s, ct) is not { } invite)
        {
            s.Close();
            Failed("那台设备没有允许加入。");
            return;
        }
        Page("正在加入…", "");
        string? login;
        try
        {
            login = await AcceptAsync(invite, ct);
        }
        catch (InvalidOperationException e)
        {
            await JoinFlow.JoinedAsync(s, false, ct);
            s.Close();
            Failed(e.Message);
            return;
        }
        _changed = true;
        try
        {
            await JoinFlow.JoinedAsync(s, true, ct);
        }
        catch (IOException)
        {
            s.Close();
            Done(login, $"已加入同步，与「{s.PeerName}」的连接中断，设置未迁移。", "可通过备份与恢复迁移设置。");
            return;
        }
        await AskMoveAsync(s, login, ct);
    }

    /// <summary>换上配对信息。返回还要在这台上登录的同步方式</summary>
    private async Task<string?> AcceptAsync(JoinFlow.Invite i, CancellationToken ct)
    {
        var method = i.Method is SyncPolicy.MethodCloudflare or SyncPolicy.MethodSelfHosted or SyncPolicy.MethodWebDav or SyncPolicy.MethodOneDrive ? i.Method : SyncPolicy.MethodLan;
        if (SyncPolicy.IsRelay(method))
        {
            if (i.Relay == null) throw new InvalidOperationException("未收到中转地址，原配置已保留。");
            if (!await RelayDeployer.CheckAddressAsync(i.Relay, ct)) throw new InvalidOperationException("无法连接中转服务器，原配置已保留。请检查网络后重试。");
        }
        if (ClipboardSyncService.CurrentPairingCode() != i.Code) ClipboardSyncService.SetPairing(i.Code);
        var s = AppSettingsService.Load();
        string? login = null;
        if (SyncPolicy.IsRelay(method))
        {
            if (method == SyncPolicy.MethodSelfHosted) s.SelfHostedRelayUrl = i.Relay;
            else s.RelayUrl = i.Relay;
        }
        else if (method != SyncPolicy.MethodLan && !SyncPolicy.IsMethodConfigured(method, s, WebDavService.LoadConfig(), true, OneDriveService.Current != null))
        {
            login = method;
            method = SyncPolicy.MethodLan;
        }
        s.SyncMethod = method;
        if (s.SyncBackup == method) s.SyncBackup = SyncPolicy.BackupNone;
        s.SyncFeatureEnabled = true;
        s.ClipboardSyncEnabled = true;
        s.SyncWizardPrompted = true;
        AppSettingsService.Save(s);
        ClipboardSyncService.Stop();
        if (Features.ConnectionNeeded(s)) await ClipboardSyncService.StartAsync(Dispatcher);
        return login;
    }

    private async Task AskMoveAsync(JoinSession s, string? login, CancellationToken ct)
    {
        var full = s.PeerPlat == "windows";
        var answer = new TaskCompletionSource<bool>();
        Page("已经加入", $"要把「{s.PeerName}」上的设置也搬过来吗？只搬这一次，以后各用各的。");
        Card("会搬过来", full
            ? "将覆盖本机输入方案、模糊音、皮肤、主色、短语、导入词库和已学习词条。操作前自动备份，支持撤销。"
            : "迁移模糊音、拼音方案、主色、同步时间、已学习词条、短语和个人补全词条。合并时保留本机词条。");
        var row = Buttons(("跳过", false, () => answer.TrySetResult(false)), ("搬过来", true, () => answer.TrySetResult(true)));
        if (!await answer.Task.WaitAsync(ct))
        {
            await JoinFlow.ByeAsync(s);
            Done(login, "已加入同步。");
            return;
        }
        _panel.Children.Remove(row);
        var st = Note("那台设备正在整理设置和词库，可能要一会儿…");
        try
        {
            var data = await JoinFlow.FetchAsync(s, full ? JoinFlow.Full : JoinFlow.Shared, p => st.Text = $"正在搬过来 {p}%", ct);
            await JoinFlow.ByeAsync(s);
            st.Text = "正在应用设置，请勿关闭窗口…";
            _locked = true;
            var left = await MoveSettings.ApplyAsync(full, data, CancellationToken.None);
            WarmPaperPalette.ApplyToResources(System.Windows.Application.Current.Resources, AppSettingsService.Load());
            _locked = false;
            Done(login, left.Count == 0 ? "设置已经搬过来了。" : $"设置已经搬过来，除了：{string.Join("、", left)}。",
                "可在「备份与恢复」中撤销迁移。");
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            _locked = false;
            s.Close();
            if (e is MoveSettings.HalfwayException)
                Done(login, $"已加入同步，部分设置迁移失败：{e.Message}", "可在「备份与恢复」中撤销迁移。");
            else
                Done(login, $"已加入同步，设置迁移失败：{e.Message}", "可通过备份与恢复迁移设置。");
        }
        finally
        {
            _locked = false;
        }
    }

    private void Done(string? login, string text, string more = "")
    {
        Page("完成", more.Length == 0 ? text : text + "\n" + more);
        if (login == null)
        {
            Buttons(("完成", true, Close));
            return;
        }
        var name = SyncPolicy.MethodDisplayName(login);
        Note($"对方使用 {name}，跨网络同步需登录同一账号。");
        Buttons(("以后再说", false, Close), ($"登录 {name}", true, () =>
        {
            _login = login;
            Close();
        }));
    }

    // ---------------------------------------------------------------- 二维码

    /// <summary>白底黑码，深色模式也一样，不然有的相机认不出</summary>
    internal static FrameworkElement QrBox(string text)
    {
        List<BitArray> m;
        using (var gen = new QRCodeGenerator())
        using (var data = gen.CreateQrCode(text, QRCodeGenerator.ECCLevel.M)) m = data.ModuleMatrix;
        // 四周已经带 4 格白边；每行连着的黑格画成一条，不留接缝
        var g = new StreamGeometry();
        using (var c = g.Open())
            for (var y = 0; y < m.Count; y++)
                for (var x = 0; x < m[y].Length; x++)
                {
                    if (!m[y][x]) continue;
                    var from = x;
                    while (x + 1 < m[y].Length && m[y][x + 1]) x++;
                    c.BeginFigure(new Point(from, y), true, true);
                    c.PolyLineTo([new(x + 1, y), new(x + 1, y + 1), new(from, y + 1)], false, false);
                }
        g.Freeze();
        var cell = Math.Max(4, 280 / m.Count);
        var path = new System.Windows.Shapes.Path
        {
            Data = Scaled(g, cell), Fill = Brushes.Black, Width = m.Count * cell, Height = m.Count * cell, SnapsToDevicePixels = true
        };
        RenderOptions.SetEdgeMode(path, EdgeMode.Aliased);
        var box = new Border
        {
            Child = path, Background = Brushes.White, CornerRadius = new CornerRadius(24),
            HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 4, 0, 12)
        };
        AutomationProperties.SetName(box, "配对二维码");
        return box;
    }

    private static Geometry Scaled(Geometry g, double cell)
    {
        var c = g.Clone();
        c.Transform = new ScaleTransform(cell, cell);
        c.Freeze();
        return c;
    }
}
