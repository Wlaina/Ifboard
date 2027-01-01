using System.Diagnostics;
using System.Net.Http;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using IfboardWin.Models;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// 同步向导（规格 A）：
/// · 支持主同步方式：Cloudflare 云中转 / 自建中继服务器 / WebDAV / OneDrive / 仅局域网；
/// · 换方式绝不删除其他方式已经填好的配置；点进去看一眼直接关闭什么都不变；
/// · 只有「测试并保存成功 / 部署成功 / 确认保存」时才写入 ifb_sync_method；
/// · Cloudflare 令牌仅留存内存，部署结束或关窗立即清空。
/// </summary>
public sealed class SyncWizardWindow : Window
{
    private enum Step { Role, JoinInvite, ChooseMethod, ConfigCloudflare, ConfigSelfHosted, SelfHostedKey, ConfigWebDav, ConfigOneDrive, Backup, Done }

    /// <summary>打开同步向导；如果用户实际保存了改动返回 true</summary>
    public static bool Run(Window? owner, bool startAtMethodSelect = false, string? directMethod = null)
    {
        var w = new SyncWizardWindow(owner, startAtMethodSelect, directMethod);
        w.ShowDialog();
        return w._changed;
    }

    private readonly StackPanel _body = new();
    private readonly TextBlock _stepBadge = new();
    private readonly TextBlock _titleText = new();
    private readonly TextBlock _subtitleText = new();
    private readonly StackPanel _footer = new() { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };

    private CancellationTokenSource? _opCts;
    private PasswordBox? _activeTokenBox;
    private string? _verifiedServer;
    private bool _changed;
    private string _selectedPrimary = SyncPolicy.MethodCloudflare;
    private IReadOnlyList<RelayDeployer.Account>? _pendingAccounts;
    private ComboBox? _accountCombo;

    private SyncWizardWindow(Window? owner, bool startAtMethodSelect, string? directMethod)
    {
        Title = "同步向导";
        Owner = owner;
        Width = 600;
        SizeToContent = SizeToContent.Height;
        MaxHeight = 780;
        ResizeMode = ResizeMode.NoResize;
        Theme.WindowReveal.Attach(this);
        WindowStartupLocation = owner != null ? WindowStartupLocation.CenterOwner : WindowStartupLocation.CenterScreen;
        Background = (Brush)FindResource("WpCanvasBrush");
        Foreground = (Brush)FindResource("WpTextBrush");
        FontFamily = (FontFamily)FindResource("WpUiFont");

        _stepBadge.FontSize = 12;
        _stepBadge.Foreground = (Brush)FindResource("WpBrandInkBrush");
        _stepBadge.Margin = new Thickness(0, 0, 0, 4);

        _titleText.FontFamily = (FontFamily)FindResource("WpSerifFont");
        _titleText.FontSize = 22;
        _titleText.FontWeight = FontWeights.Medium;
        _titleText.Margin = new Thickness(0, 0, 0, 4);

        _subtitleText.FontSize = 13;
        _subtitleText.Foreground = (Brush)FindResource("WpMutedBrush");
        _subtitleText.TextWrapping = TextWrapping.Wrap;
        _subtitleText.Margin = new Thickness(0, 0, 0, 16);

        var scroll = new ScrollViewer
        {
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
            MaxHeight = 540,
            Content = _body
        };

        var root = new DockPanel { Margin = new Thickness(26, 22, 26, 22) };
        var header = new StackPanel();
        header.Children.Add(_stepBadge);
        header.Children.Add(_titleText);
        header.Children.Add(_subtitleText);
        DockPanel.SetDock(header, Dock.Top);
        DockPanel.SetDock(_footer, Dock.Bottom);
        _footer.Margin = new Thickness(0, 18, 0, 0);

        root.Children.Add(header);
        root.Children.Add(_footer);
        root.Children.Add(scroll);
        Content = root;

        Closed += (_, _) =>
        {
            _opCts?.Cancel();
            ClearTokenBox();
        };

        _selectedPrimary = SyncPolicy.ResolvePrimaryMethod();

        if (directMethod == SyncPolicy.MethodCloudflare)
            ShowStep(Step.ConfigCloudflare);
        else if (directMethod == SyncPolicy.MethodSelfHosted)
            ShowStep(Step.ConfigSelfHosted);
        else if (directMethod == SyncPolicy.MethodWebDav)
            ShowStep(Step.ConfigWebDav);
        else if (directMethod == SyncPolicy.MethodOneDrive)
            ShowStep(Step.ConfigOneDrive);
        else if (startAtMethodSelect)
            ShowStep(Step.ChooseMethod);
        else
            ShowStep(Step.Role);
    }

    private void ClearTokenBox()
    {
        if (_activeTokenBox != null)
        {
            _activeTokenBox.Clear();
            _activeTokenBox = null;
        }
        _pendingAccounts = null;
        _accountCombo = null;
    }

    private void EnsurePairedOnCommit()
    {
        if (!ClipboardSyncService.IsPaired)
            ClipboardSyncService.GeneratePairing();
    }

    private void CommitPrimaryMethod(string method, Action<AppSettings>? extraMutate = null)
    {
        var s = AppSettingsService.Load();
        s.SyncMethod = method;
        if (s.SyncBackup == method)
            s.SyncBackup = SyncPolicy.BackupNone;
        extraMutate?.Invoke(s);
        AppSettingsService.Save(s);

        // 保存后立即断开旧连接。即使在备用页关窗，主窗口也会按新配置启动同步。
        ClipboardSyncService.Stop();
        _selectedPrimary = method;
        _changed = true;
    }

    private void ShowStep(Step step)
    {
        _opCts?.Cancel();
        ClearTokenBox();
        _body.Children.Clear();
        _footer.Children.Clear();

        switch (step)
        {
            case Step.Role: BuildRoleStep(); break;
            case Step.JoinInvite: BuildJoinInviteStep(); break;
            case Step.ChooseMethod: BuildChooseMethodStep(); break;
            case Step.ConfigCloudflare: BuildCloudflareStep(); break;
            case Step.ConfigSelfHosted:
                _stepBadge.Text = "主同步 · 自建中继服务器";
                _titleText.Text = "连接自建中继服务器";
                _subtitleText.Text = "只填服务器域名，例如 relay.example.com。默认使用 HTTPS，验证通过后再填写访问密钥。";
                AddRelayAddress(selfHosted: true);
                AddFooterButton("上一步", primary: false, isCancel: false, onClick: () => ShowStep(Step.ChooseMethod));
                AddFooterButton("取消", primary: false, isCancel: true, onClick: Close);
                break;
            case Step.SelfHostedKey: BuildSelfHostedKeyStep(_verifiedServer!); break;
            case Step.ConfigWebDav: BuildWebDavStep(); break;
            case Step.ConfigOneDrive: BuildOneDriveStep(); break;
            case Step.Backup: BuildBackupStep(); break;
            case Step.Done: BuildDoneStep(); break;
        }
    }

    // ---------------------------------------------------------------- 第 1 步：开始

    private void BuildRoleStep()
    {
        _stepBadge.Text = "第 1 步 · 开始";
        _titleText.Text = "配置多设备同步";
        _subtitleText.Text = "词库、个人设置、剪贴板和文件均在本机加密后同步。未保存的更改不会生效。";

        _body.Children.Add(MakeChoiceCard(
            "选择或更换同步方式",
            "支持 Cloudflare、自建中转、WebDAV、OneDrive 和局域网。切换后保留已有配置。",
            "选择方式",
            primary: true,
            onClick: () => ShowStep(Step.ChooseMethod)));

        _body.Children.Add(MakeChoiceCard(
            "加入已有设备",
            "扫码或粘贴配对信息，加入已有同步组。",
            "加入",
            primary: false,
            onClick: () => ShowStep(Step.JoinInvite)));

        AddFooterButton("关闭", primary: false, isCancel: true, onClick: Close);
    }

    private void BuildJoinInviteStep()
    {
        _stepBadge.Text = "第 1 步 · 加入已有设备";
        _titleText.Text = "加入已有的设备";
        _subtitleText.Text = "在手机或另一台电脑的「Ifboard → 同步 → 查看配对信息」里复制内容粘贴进来。带地址时会自动选择对应的中继。只有配对码也认。";

        _body.Children.Add(MakeChoiceCard(
            "让手机来扫",
            "使用已配对的手机扫码并确认授权。",
            "显示二维码",
            primary: true,
            onClick: () => { if (JoinWindow.ShowCode(this, gives: false)) FinishJoined(); }));

        var box = MakeTextBox("", mono: true);
        InputMethod.SetIsInputMethodEnabled(box, false);
        var err = MakeHint("", isError: true);
        err.Visibility = Visibility.Collapsed;

        var card = MakeCard();
        var col = new StackPanel();
        col.Children.Add(MakeFieldLabel("配对信息（配对码@中转地址 或 24 位配对码）"));
        col.Children.Add(box);
        col.Children.Add(err);
        card.Child = col;
        _body.Children.Add(card);

        AddFooterButton("上一步", primary: false, isCancel: false, onClick: () => ShowStep(Step.Role));
        AddFooterButton("保存并继续", primary: true, isCancel: false, onClick: async () =>
        {
            if (JoinTicket.LooksLike(box.Text))
            {
                if (JoinWindow.UseTicket(this, box.Text)) FinishJoined();
                return;
            }
            var parsed = SyncInvite.Parse(box.Text);
            if (parsed == null)
            {
                err.Text = "格式不对：应为 24 位配对码，或「配对码@中转地址」。";
                err.Visibility = Visibility.Visible;
                return;
            }
            if (parsed.Relay != null && SyncInvite.IsSelfHosted(parsed.Relay))
            {
                _opCts?.Cancel();
                _opCts = new CancellationTokenSource();
                try
                {
                    if (!await RelayDeployer.CheckAddressAsync(parsed.Relay, _opCts.Token))
                    {
                        err.Text = "无法连接自建中继，请检查地址和访问密钥。原配置未更改。";
                        err.Visibility = Visibility.Visible;
                        return;
                    }
                }
                catch (OperationCanceledException) { return; }
            }

            ClipboardSyncService.SetPairing(parsed.Code);
            if (!string.IsNullOrWhiteSpace(parsed.Relay))
            {
                var method = SyncInvite.IsSelfHosted(parsed.Relay) ? SyncPolicy.MethodSelfHosted : SyncPolicy.MethodCloudflare;
                CommitPrimaryMethod(method, s => SyncPolicy.SelectRelay(s, parsed.Relay));
                ShowStep(Step.Backup);
            }
            else
            {
                _changed = true;
                ShowStep(Step.ChooseMethod);
            }
        });

        Dispatcher.BeginInvoke(() => box.Focus());
    }

    /// <summary>扫码加入时已经全部设好，向导不用再往下走</summary>
    private void FinishJoined()
    {
        _changed = true;
        Close();
    }

    // ---------------------------------------------------------------- 第 2 步：主同步方式

    private void BuildChooseMethodStep()
    {
        var current = SyncPolicy.ResolvePrimaryMethod();
        var s = AppSettingsService.Load();
        var dav = WebDavService.LoadConfig();
        var isPaired = ClipboardSyncService.IsPaired;
        var odReady = OneDriveService.Current != null;

        _stepBadge.Text = "第 2 步 · 选择主同步方式";
        _titleText.Text = "选择一种主同步方式";
        _subtitleText.Text = $"当前方式：{SyncPolicy.MethodDisplayName(current)}。切换后保留原有账号和地址。";

        string StatusTag(string method)
        {
            var isCur = method == current;
            var configured = method == SyncPolicy.MethodLan
                ? isPaired
                : SyncPolicy.IsMethodConfigured(method, s, dav, isPaired, odReady);
            if (isCur && configured) return "（当前使用 · 已配好）";
            if (isCur) return "（当前使用）";
            if (configured) return "（已有配置，可直接切换）";
            return "";
        }

        _body.Children.Add(MakeChoiceCard(
            "Cloudflare 云中转" + StatusTag(SyncPolicy.MethodCloudflare),
            "使用个人 Cloudflare 账号部署，支持跨网络实时同步。",
            "配置 Cloudflare",
            primary: current == SyncPolicy.MethodCloudflare,
            onClick: () => ShowStep(Step.ConfigCloudflare)));

        _body.Children.Add(MakeChoiceCard(
            "自建中继服务器" + StatusTag(SyncPolicy.MethodSelfHosted),
            "通过自建中转服务器跨网络同步剪贴板、词库、设置和文件。",
            "填写中继地址",
            primary: current == SyncPolicy.MethodSelfHosted,
            onClick: () => ShowStep(Step.ConfigSelfHosted)));

        _body.Children.Add(MakeChoiceCard(
            "WebDAV" + StatusTag(SyncPolicy.MethodWebDav),
            "支持 Koofr、坚果云、Nextcloud、群晖等 WebDAV 服务，同步词库、设置和备份。",
            "配置 WebDAV",
            primary: current == SyncPolicy.MethodWebDav,
            onClick: () => ShowStep(Step.ConfigWebDav)));

        _body.Children.Add(MakeChoiceCard(
            "OneDrive" + StatusTag(SyncPolicy.MethodOneDrive),
            "使用微软账号登录，仅访问 OneDrive 应用文件夹中的 Ifboard/ 目录。",
            "配置 OneDrive",
            primary: current == SyncPolicy.MethodOneDrive,
            onClick: () => ShowStep(Step.ConfigOneDrive)));

        _body.Children.Add(MakeChoiceCard(
            "仅局域网" + StatusTag(SyncPolicy.MethodLan),
            "不上传任何数据到云端，只在同一个 Wi-Fi / 局域网内加密互通剪贴板与文件。",
            "使用仅局域网",
            primary: current == SyncPolicy.MethodLan,
            onClick: () =>
            {
                EnsurePairedOnCommit();
                CommitPrimaryMethod(SyncPolicy.MethodLan);
                ShowStep(Step.Backup);
            }));

        AddFooterButton("上一步", primary: false, isCancel: false, onClick: () => ShowStep(Step.Role));
        AddFooterButton("取消", primary: false, isCancel: true, onClick: Close);
    }

    // ---------------------------------------------------------------- 配置：Cloudflare

    private void BuildCloudflareStep()
    {
        _stepBadge.Text = "主同步 · Cloudflare 云中转";
        _titleText.Text = "配置 Cloudflare 云中转";
        _subtitleText.Text = "部署成功或确认已有地址后生效。取消将保留原设置。";

        var deployCard = MakeCard();
        var dCol = new StackPanel();
        dCol.Children.Add(MakeSectionHeading("方式一：一键自动部署"));
        dCol.Children.Add(MakeHint("1. 注册或登录 Cloudflare。\n2. 打开令牌页面，核对权限后创建并复制令牌。\n3. 粘贴令牌并选择「开始部署」。令牌仅用于本次部署，用后清除。"));

        var linkRow = new WrapPanel { Margin = new Thickness(0, 8, 0, 10) };
        var signUpBtn = MakeButton("注册 Cloudflare", primary: false);
        signUpBtn.Margin = new Thickness(0, 0, 8, 0);
        signUpBtn.Click += (_, _) => OpenUrl(RelayDeployer.SignUpUrl);
        var tokenPageBtn = MakeButton("打开令牌页面", primary: false);
        tokenPageBtn.Click += (_, _) => OpenUrl(RelayDeployer.TokenUrl);
        linkRow.Children.Add(signUpBtn);
        linkRow.Children.Add(tokenPageBtn);
        dCol.Children.Add(linkRow);

        dCol.Children.Add(MakeFieldLabel("Cloudflare 令牌（仅本次部署使用，用完立即清空）"));
        var tokenBox = new PasswordBox { Margin = new Thickness(0, 0, 0, 8) };
        if (TryFindResource("WarmPasswordBoxStyle") is Style pbs) tokenBox.Style = pbs;
        InputMethod.SetIsInputMethodEnabled(tokenBox, false);
        _activeTokenBox = tokenBox;
        dCol.Children.Add(tokenBox);

        var accountPanel = new StackPanel { Visibility = Visibility.Collapsed, Margin = new Thickness(0, 2, 0, 8) };
        accountPanel.Children.Add(MakeFieldLabel("请选择部署账号"));
        var accountCombo = new ComboBox { DisplayMemberPath = "Name", Padding = new Thickness(8, 6, 8, 6) };
        _accountCombo = accountCombo;
        accountPanel.Children.Add(accountCombo);
        dCol.Children.Add(accountPanel);

        var statusText = MakeHint("");
        statusText.Visibility = Visibility.Collapsed;
        var deployBtnRow = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 4, 0, 4) };
        var deployBtn = MakeButton("开始部署", primary: true);
        var skipWaitBtn = MakeButton("继续，稍后自动连接", primary: false);
        skipWaitBtn.Margin = new Thickness(8, 0, 0, 0);
        skipWaitBtn.Visibility = Visibility.Collapsed;
        deployBtnRow.Children.Add(deployBtn);
        deployBtnRow.Children.Add(skipWaitBtn);
        dCol.Children.Add(deployBtnRow);
        dCol.Children.Add(statusText);
        deployCard.Child = dCol;
        _body.Children.Add(deployCard);

        var useUrlBtn = AddRelayAddress(selfHosted: false, deployBtn);

        deployBtn.Click += async (_, _) =>
        {
            var token = tokenBox.Password.Trim();
            if (token.Length == 0)
            {
                statusText.Text = "请先粘贴 Cloudflare 令牌。";
                statusText.Foreground = (Brush)FindResource("WpErrorBrush");
                statusText.Visibility = Visibility.Visible;
                return;
            }

            deployBtn.IsEnabled = false;
            useUrlBtn.IsEnabled = false;
            statusText.Foreground = (Brush)FindResource("WpTextSecondaryBrush");
            statusText.Visibility = Visibility.Visible;

            _opCts?.Cancel();
            _opCts = new CancellationTokenSource();
            var ct = _opCts.Token;

            using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(30) };
            var script = RelayDeployer.LoadEmbeddedScript();
            var deployer = new RelayDeployer(token, script, http);
            token = "";
            var keepTokenForAccountPick = false;

            try
            {
                RelayDeployer.Account chosen;
                if (_pendingAccounts != null && accountCombo.SelectedItem is RelayDeployer.Account picked)
                {
                    chosen = picked;
                }
                else
                {
                    statusText.Text = "正在验证令牌…";
                    var accounts = await deployer.GetAccountsAsync(ct);
                    if (accounts.Count > 1)
                    {
                        _pendingAccounts = accounts;
                        accountCombo.ItemsSource = accounts;
                        accountCombo.SelectedIndex = 0;
                        accountPanel.Visibility = Visibility.Visible;
                        statusText.Text = "选择账号后再次点击「开始部署」。";
                        keepTokenForAccountPick = true;
                        return;
                    }
                    chosen = accounts[0];
                }

                var deployedUrl = await deployer.DeployAsync(
                    chosen,
                    msg => Dispatcher.BeginInvoke(() => statusText.Text = msg),
                    ct);

                deployer.ClearToken();
                tokenBox.Clear();
                _pendingAccounts = null;

                EnsurePairedOnCommit();
                CommitPrimaryMethod(SyncPolicy.MethodCloudflare, s => s.RelayUrl = deployedUrl);

                statusText.Text = "部署成功！正在等待新地址生效（通常几秒到半分钟）…";
                skipWaitBtn.Visibility = Visibility.Visible;
                var skipWait = false;
                RoutedEventHandler onSkip = (_, _) =>
                {
                    skipWait = true;
                    _opCts?.Cancel();
                };
                skipWaitBtn.Click += onSkip;
                try
                {
                    var up = false;
                    for (var i = 0; i < 30 && !ct.IsCancellationRequested; i++)
                    {
                        if (await deployer.IsUpAsync(deployedUrl, ct))
                        {
                            up = true;
                            break;
                        }
                        await Task.Delay(1000, ct);
                    }
                    if (up)
                    {
                        statusText.Text = "云中转已生效！";
                        statusText.Foreground = (Brush)FindResource("WpSageBrush");
                        await Task.Delay(400, CancellationToken.None);
                    }
                }
                catch (OperationCanceledException) when (skipWait)
                {
                }
                finally
                {
                    skipWaitBtn.Click -= onSkip;
                }

                ShowStep(Step.Backup);
            }
            catch (OperationCanceledException)
            {
                statusText.Text = "已取消部署。";
            }
            catch (Exception ex)
            {
                statusText.Text = ex.Message;
                statusText.Foreground = (Brush)FindResource("WpErrorBrush");
            }
            finally
            {
                deployer.ClearToken();
                if (!keepTokenForAccountPick)
                    tokenBox.Clear();
                deployBtn.IsEnabled = true;
                useUrlBtn.IsEnabled = true;
                skipWaitBtn.Visibility = Visibility.Collapsed;
            }
        };

        AddFooterButton("上一步", primary: false, isCancel: false, onClick: () => ShowStep(Step.ChooseMethod));
        AddFooterButton("取消", primary: false, isCancel: true, onClick: Close);
    }

    private Button AddRelayAddress(bool selfHosted, Button? deployBtn = null)
    {
        var manualCard = MakeCard();
        var mCol = new StackPanel();
        mCol.Children.Add(MakeSectionHeading(selfHosted ? "服务器域名" : "方式二：使用已有的中转地址"));
        if (!selfHosted) mCol.Children.Add(MakeHint("如果你之前已经部署过中转，直接填网址并测试保存（例如 https://ifboard-relay.xxx.workers.dev）。"));
        var settings = AppSettingsService.Load();
        var existingUrl = selfHosted
            ? _verifiedServer ?? (settings.SelfHostedRelayUrl ?? "").Split("/ifboard/")[0]
            : settings.RelayUrl ?? "";
        var urlRow = new Grid { Margin = new Thickness(0, 8, 0, 0) };
        urlRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        urlRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var urlBox = MakeTextBox(existingUrl, mono: true);
        InputMethod.SetIsInputMethodEnabled(urlBox, false);
        var useUrlBtn = MakeButton(selfHosted ? "验证服务器" : "测试并保存", primary: selfHosted);
        useUrlBtn.IsDefault = selfHosted;
        useUrlBtn.Margin = new Thickness(8, 0, 0, 0);
        Grid.SetColumn(urlBox, 0);
        Grid.SetColumn(useUrlBtn, 1);
        urlRow.Children.Add(urlBox);
        urlRow.Children.Add(useUrlBtn);
        var urlStatus = MakeHint("");
        urlStatus.Visibility = Visibility.Collapsed;
        urlStatus.Margin = new Thickness(0, 8, 0, 0);
        mCol.Children.Add(urlRow);
        mCol.Children.Add(urlStatus);
        manualCard.Child = mCol;
        _body.Children.Add(manualCard);

        useUrlBtn.Click += async (_, _) =>
        {
            var raw = urlBox.Text.Trim().TrimEnd('/');
            var url = selfHosted ? SyncInvite.ServerOrigin(raw) : ClipboardSyncService.NormalizeRelayUrl(raw);
            if (url == null || SyncInvite.IsSelfHosted(url))
            {
                urlStatus.Text = selfHosted ? "请输入域名及可选端口，不含路径和密钥。公网服务器须使用 HTTPS。" : "请检查中继地址和所选同步方式。";
                urlStatus.Foreground = (Brush)FindResource("WpErrorBrush");
                urlStatus.Visibility = Visibility.Visible;
                return;
            }
            var normalizedHttps = selfHosted ? url : "http" + url[2..];
            useUrlBtn.IsEnabled = false;
            urlBox.IsReadOnly = true;
            if (deployBtn != null) deployBtn.IsEnabled = false;
            urlStatus.Text = selfHosted ? "正在验证服务器…" : "正在测试云中转连接…";
            urlStatus.Foreground = (Brush)FindResource("WpTextSecondaryBrush");
            urlStatus.Visibility = Visibility.Visible;
            _opCts?.Cancel();
            _opCts = new CancellationTokenSource();
            try
            {
                var ct = _opCts.Token;
                var ok = await RelayDeployer.CheckAddressAsync(normalizedHttps, ct, serverOnly: selfHosted);
                ct.ThrowIfCancellationRequested();
                if (!ok)
                {
                    urlStatus.Text = selfHosted ? "未能验证 Ifboard 中继，请检查域名、网络和服务器版本。" : "无法连接，请核对地址或等待部署完成后重试。";
                    urlStatus.Foreground = (Brush)FindResource("WpErrorBrush");
                    return;
                }
                if (selfHosted)
                {
                    _verifiedServer = normalizedHttps;
                    ShowStep(Step.SelfHostedKey);
                    return;
                }

                EnsurePairedOnCommit();
                CommitPrimaryMethod(SyncPolicy.MethodCloudflare, s => SyncPolicy.SelectRelay(s, normalizedHttps));
                ShowStep(Step.Backup);
            }
            catch (OperationCanceledException)
            {
                urlStatus.Text = "已取消测试。";
            }
            catch (Exception ex)
            {
                urlStatus.Text = "连接失败：" + ex.Message;
                urlStatus.Foreground = (Brush)FindResource("WpErrorBrush");
            }
            finally
            {
                useUrlBtn.IsEnabled = true;
                urlBox.IsReadOnly = false;
                if (deployBtn != null) deployBtn.IsEnabled = true;
            }
        };

        return useUrlBtn;
    }

    private void BuildSelfHostedKeyStep(string server)
    {
        _stepBadge.Text = "主同步 · 自建中继服务器";
        _titleText.Text = "填写访问密钥";
        _subtitleText.Text = $"已验证 {server}。请输入服务器上的 IFBOARD_KEY 值，密钥验证通过后才会保存。";

        var saved = (AppSettingsService.Load().SelfHostedRelayUrl ?? "").TrimEnd('/');
        var prefix = server + "/ifboard/";
        var savedKey = saved.StartsWith(prefix, StringComparison.Ordinal) ? saved[prefix.Length..] : "";
        var box = new PasswordBox { Margin = new Thickness(0, 0, 0, 8) };
        if (TryFindResource("WarmPasswordBoxStyle") is Style style) box.Style = style;
        InputMethod.SetIsInputMethodEnabled(box, false);
        _activeTokenBox = box;
        _body.Children.Add(MakeFieldLabel(savedKey.Length == 0 ? "访问密钥" : "访问密钥（留空使用此服务器已保存的密钥）"));
        _body.Children.Add(box);
        var status = MakeHint("", isError: true);
        _body.Children.Add(status);

        AddFooterButton("上一步", primary: false, isCancel: false, onClick: () => ShowStep(Step.ConfigSelfHosted));
        AddFooterButton("取消", primary: false, isCancel: true, onClick: Close);
        var save = AddFooterButton("验证密钥并保存", primary: true, isCancel: false, onClick: () => { });
        save.Click += async (_, _) =>
        {
            var key = box.Password.Trim();
            var url = SyncInvite.SelfHostedUrl(server, key.Length == 0 ? savedKey : key);
            if (url == null)
            {
                status.Text = "请输入 64 位访问密钥，只包含数字和小写字母 a 到 f。";
                return;
            }

            save.IsEnabled = box.IsEnabled = false;
            status.Text = "正在验证密钥…";
            status.Foreground = (Brush)FindResource("WpTextSecondaryBrush");
            _opCts = new CancellationTokenSource();
            var ct = _opCts.Token;
            try
            {
                var ok = await RelayDeployer.CheckAddressAsync(url, ct);
                ct.ThrowIfCancellationRequested();
                if (!ok)
                {
                    status.Text = "密钥验证失败，请检查密钥和网络。原配置未更改。";
                    status.Foreground = (Brush)FindResource("WpErrorBrush");
                    return;
                }

                EnsurePairedOnCommit();
                CommitPrimaryMethod(SyncPolicy.MethodSelfHosted, s => SyncPolicy.SelectRelay(s, url));
                ShowStep(Step.Backup);
            }
            catch (OperationCanceledException) { }
            finally
            {
                save.IsEnabled = box.IsEnabled = true;
            }
        };
        Dispatcher.BeginInvoke(() => box.Focus());
    }

    // ---------------------------------------------------------------- 配置：WebDAV

    private void BuildWebDavStep()
    {
        _stepBadge.Text = "主同步 · WebDAV";
        _titleText.Text = "配置 WebDAV 同步";
        _subtitleText.Text = "支持坚果云、Koofr、Nextcloud 和群晖等服务。测试并保存后生效，保留已有配置。";

        var cfg = WebDavService.LoadConfig();
        var (card, readConfig, status) = BuildWebDavFormCard(cfg, "WizMainDavProv");
        _body.Children.Add(card);

        AddFooterButton("上一步", primary: false, isCancel: false, onClick: () => ShowStep(Step.ChooseMethod));
        AddFooterButton("取消", primary: false, isCancel: true, onClick: Close);
        var saveBtn = AddFooterButton("测试并保存", primary: true, isCancel: false, onClick: () => { });
        saveBtn.Click += async (_, _) =>
        {
            var next = readConfig();
            var urlCheck = SyncPolicy.ValidateWebDavUrl(next.Url);
            if (!urlCheck.IsValid)
            {
                status.Text = urlCheck.ErrorMessage ?? "WebDAV 服务器地址无效。";
                status.Foreground = (Brush)FindResource("WpErrorBrush");
                status.Visibility = Visibility.Visible;
                return;
            }

            saveBtn.IsEnabled = false;
            status.Text = "正在测试 WebDAV 连接…";
            status.Foreground = (Brush)FindResource("WpTextSecondaryBrush");
            status.Visibility = Visibility.Visible;
            _opCts?.Cancel();
            _opCts = new CancellationTokenSource();
            try
            {
                await WebDavService.TestConnectionAsync(next, _opCts.Token);
                WebDavService.SaveConfig(next);
                CommitPrimaryMethod(SyncPolicy.MethodWebDav);
                ShowStep(Step.Backup);
            }
            catch (OperationCanceledException)
            {
                status.Text = "已取消测试。";
            }
            catch (Exception ex)
            {
                status.Text = "连接失败：" + ex.Message;
                status.Foreground = (Brush)FindResource("WpErrorBrush");
            }
            finally
            {
                saveBtn.IsEnabled = true;
            }
        };
    }

    // ---------------------------------------------------------------- 配置：OneDrive

    private void BuildOneDriveStep()
    {
        _stepBadge.Text = "主同步 · OneDrive";
        _titleText.Text = "配置 OneDrive 同步";
        _subtitleText.Text = "仅访问 OneDrive 应用文件夹中的 Ifboard/ 目录。测试并保存后生效。";

        var card = MakeCard();
        var col = new StackPanel();
        var od = OneDriveService.Current;
        var acctText = MakeSectionHeading(od != null ? $"当前已登录：{od.Account}" : "尚未登录微软账号");
        var hint = MakeHint("请在浏览器中输入验证码，各设备需使用同一微软账号。");
        var status = MakeHint("");
        status.Visibility = Visibility.Collapsed;

        var btnRow = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 12, 0, 4) };
        var loginBtn = MakeButton(od != null ? "重新登录 / 切换账号" : "登录 OneDrive", primary: od == null);
        btnRow.Children.Add(loginBtn);

        col.Children.Add(acctText);
        col.Children.Add(hint);
        col.Children.Add(btnRow);
        col.Children.Add(status);
        card.Child = col;
        _body.Children.Add(card);

        var saveBtn = AddFooterButton("测试并保存", primary: true, isCancel: false, onClick: () => { });
        saveBtn.IsEnabled = OneDriveService.Current != null;

        loginBtn.Click += (_, _) =>
        {
            if (OneDriveService.Current != null)
                OneDriveService.Logout();
            OneDriveLoginWindow.Run(this);
            var cur = OneDriveService.Current;
            acctText.Text = cur != null ? $"当前已登录：{cur.Account}" : "尚未登录微软账号";
            loginBtn.Content = cur != null ? "重新登录 / 切换账号" : "登录 OneDrive";
            saveBtn.IsEnabled = cur != null;
            if (cur != null)
            {
                status.Text = "登录成功。选择「测试并保存」启用 OneDrive 主同步。";
                status.Foreground = (Brush)FindResource("WpSageBrush");
                status.Visibility = Visibility.Visible;
            }
        };

        saveBtn.Click += async (_, _) =>
        {
            saveBtn.IsEnabled = false;
            status.Text = "正在测试 OneDrive 应用目录读写…";
            status.Foreground = (Brush)FindResource("WpTextSecondaryBrush");
            status.Visibility = Visibility.Visible;
            _opCts?.Cancel();
            _opCts = new CancellationTokenSource();
            try
            {
                await WebDavService.TestOneDriveSyncAsync(_opCts.Token);
                CommitPrimaryMethod(SyncPolicy.MethodOneDrive);
                ShowStep(Step.Backup);
            }
            catch (OperationCanceledException)
            {
                status.Text = "已取消测试。";
            }
            catch (Exception ex)
            {
                status.Text = "测试失败：" + ex.Message;
                status.Foreground = (Brush)FindResource("WpErrorBrush");
            }
            finally
            {
                saveBtn.IsEnabled = OneDriveService.Current != null;
            }
        };

        _footer.Children.Clear();
        AddFooterButton("上一步", primary: false, isCancel: false, onClick: () => ShowStep(Step.ChooseMethod));
        AddFooterButton("取消", primary: false, isCancel: true, onClick: Close);
        _footer.Children.Add(saveBtn);
    }

    // ---------------------------------------------------------------- 第 3 步：备用同步（可选）

    private void BuildBackupStep()
    {
        var primary = SyncPolicy.ResolvePrimaryMethod();
        var currentBackup = SyncPolicy.ResolveBackupMethod();
        _stepBadge.Text = "第 3 步 · 备用同步（可选）";
        _titleText.Text = "配置备用同步（可跳过）";
        _subtitleText.Text = $"主同步：{SyncPolicy.MethodDisplayName(primary)}。主同步不可用时自动使用备用方式，平时每 7 天同步一次。";

        var segCard = MakeCard();
        var segCol = new StackPanel();
        segCol.Children.Add(MakeFieldLabel("选择备用方式"));
        var segHost = new Border { HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 4, 0, 6) };
        if (TryFindResource("SegmentHostStyle") is Style shs) segHost.Style = shs;
        var segPanel = new StackPanel { Orientation = Orientation.Horizontal };
        var rNone = MakeSegRadio("不使用", "WizBackupMode");
        var rDav = MakeSegRadio("WebDAV", "WizBackupMode");
        var rOd = MakeSegRadio("OneDrive", "WizBackupMode");
        segPanel.Children.Add(rNone);
        if (primary != SyncPolicy.MethodWebDav) segPanel.Children.Add(rDav);
        if (primary != SyncPolicy.MethodOneDrive) segPanel.Children.Add(rOd);
        segHost.Child = segPanel;
        segCol.Children.Add(segHost);
        segCard.Child = segCol;
        _body.Children.Add(segCard);

        var cfg = WebDavService.LoadConfig();
        var (davCard, readDav, davStatus) = BuildWebDavFormCard(cfg, "WizBakDavProv");
        _body.Children.Add(davCard);

        var odCard = MakeCard();
        var odCol = new StackPanel();
        var odLabel = MakeSectionHeading(OneDriveService.Current != null ? $"已登录：{OneDriveService.Current.Account}" : "尚未登录 OneDrive");
        var odBtn = MakeButton(OneDriveService.Current != null ? "切换账号" : "登录 OneDrive", primary: false);
        odBtn.HorizontalAlignment = HorizontalAlignment.Left;
        odBtn.Margin = new Thickness(0, 8, 0, 0);
        var odStatus = MakeHint("");
        odStatus.Visibility = Visibility.Collapsed;
        odBtn.Click += (_, _) =>
        {
            if (OneDriveService.Current != null) OneDriveService.Logout();
            OneDriveLoginWindow.Run(this);
            odLabel.Text = OneDriveService.Current != null ? $"已登录：{OneDriveService.Current.Account}" : "尚未登录 OneDrive";
        };
        odCol.Children.Add(odLabel);
        odCol.Children.Add(MakeHint("备用同步会存到 OneDrive 应用目录下的 Ifboard/ 文件夹。"));
        odCol.Children.Add(odBtn);
        odCol.Children.Add(odStatus);
        odCard.Child = odCol;
        _body.Children.Add(odCard);

        void UpdateVisibility()
        {
            davCard.Visibility = rDav.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
            odCard.Visibility = rOd.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        }
        rNone.Checked += (_, _) => UpdateVisibility();
        rDav.Checked += (_, _) => UpdateVisibility();
        rOd.Checked += (_, _) => UpdateVisibility();

        if (currentBackup == SyncPolicy.BackupWebDav && primary != SyncPolicy.MethodWebDav) rDav.IsChecked = true;
        else if (currentBackup == SyncPolicy.BackupOneDrive && primary != SyncPolicy.MethodOneDrive) rOd.IsChecked = true;
        else rNone.IsChecked = true;
        UpdateVisibility();

        AddFooterButton("跳过", primary: false, isCancel: false, onClick: () => ShowStep(Step.Done));
        var saveBtn = AddFooterButton("保存并继续", primary: true, isCancel: false, onClick: () => { });
        saveBtn.Click += async (_, _) =>
        {
            if (rNone.IsChecked == true)
            {
                var s = AppSettingsService.Load();
                if (s.SyncBackup != SyncPolicy.BackupNone)
                {
                    s.SyncBackup = SyncPolicy.BackupNone;
                    AppSettingsService.Save(s);
                    _changed = true;
                }
                ShowStep(Step.Done);
                return;
            }

            saveBtn.IsEnabled = false;
            _opCts?.Cancel();
            _opCts = new CancellationTokenSource();
            try
            {
                if (rDav.IsChecked == true)
                {
                    var next = readDav();
                    var urlCheck = SyncPolicy.ValidateWebDavUrl(next.Url);
                    if (!urlCheck.IsValid)
                    {
                        davStatus.Text = urlCheck.ErrorMessage ?? "WebDAV 地址无效。";
                        davStatus.Foreground = (Brush)FindResource("WpErrorBrush");
                        davStatus.Visibility = Visibility.Visible;
                        return;
                    }
                    davStatus.Text = "正在测试 WebDAV 连接…";
                    davStatus.Foreground = (Brush)FindResource("WpTextSecondaryBrush");
                    davStatus.Visibility = Visibility.Visible;
                    await WebDavService.TestConnectionAsync(next, _opCts.Token);
                    WebDavService.SaveConfig(next);
                    var s = AppSettingsService.Load();
                    s.SyncBackup = SyncPolicy.BackupWebDav;
                    AppSettingsService.Save(s);
                    _changed = true;
                    ShowStep(Step.Done);
                }
                else if (rOd.IsChecked == true)
                {
                    if (OneDriveService.Current == null)
                    {
                        odStatus.Text = "请先登录 OneDrive 账号。";
                        odStatus.Foreground = (Brush)FindResource("WpErrorBrush");
                        odStatus.Visibility = Visibility.Visible;
                        return;
                    }
                    odStatus.Text = "正在测试 OneDrive 连接…";
                    odStatus.Foreground = (Brush)FindResource("WpTextSecondaryBrush");
                    odStatus.Visibility = Visibility.Visible;
                    await WebDavService.TestOneDriveSyncAsync(_opCts.Token);
                    var s = AppSettingsService.Load();
                    s.SyncBackup = SyncPolicy.BackupOneDrive;
                    AppSettingsService.Save(s);
                    _changed = true;
                    ShowStep(Step.Done);
                }
            }
            catch (OperationCanceledException)
            {
            }
            catch (Exception ex)
            {
                var targetStatus = rDav.IsChecked == true ? davStatus : odStatus;
                targetStatus.Text = "测试失败：" + ex.Message;
                targetStatus.Foreground = (Brush)FindResource("WpErrorBrush");
                targetStatus.Visibility = Visibility.Visible;
            }
            finally
            {
                saveBtn.IsEnabled = true;
            }
        };
    }

    // ---------------------------------------------------------------- 第 4 步：完成

    private void BuildDoneStep()
    {
        _stepBadge.Text = "第 4 步 · 完成";
        _titleText.Text = "同步已准备就绪";

        var settings = AppSettingsService.Load();
        var primary = SyncPolicy.ResolvePrimaryMethod(settings);
        var backup = SyncPolicy.ResolveBackupMethod(settings);

        _subtitleText.Text = backup == SyncPolicy.BackupNone
            ? $"主同步：{SyncPolicy.MethodDisplayName(primary)}。其他方式的已有配置均已保留。"
            : $"主同步：{SyncPolicy.MethodDisplayName(primary)} · 备用同步：{SyncPolicy.BackupDisplayName(backup)}。";

        var code = ClipboardSyncService.CurrentPairingCode();
        var fp = ClipboardSyncService.PairingFingerprint();
        if (code != null)
        {
            var relayForInvite = SyncPolicy.IsRelay(primary) ? SyncPolicy.RelayAddress(settings) : null;
            var invite = SyncInvite.Format(code, relayForInvite);
            var hasRelay = invite.Contains('@');
            var card = MakeCard();
            var col = new StackPanel();
            col.Children.Add(MakeSectionHeading(hasRelay ? "给其他设备的配对信息" : "给其他设备的配对码"));
            col.Children.Add(MakeHint(hasRelay
                ? "在手机或其他电脑的同步向导里选「加入已有设备」，粘贴下面这串内容即可一次填好配对码和中转地址。"
                : "在手机或其他电脑里输入下面的配对码即可建立加密连接。"));

            var box = MakeTextBox(invite, mono: true);
            box.IsReadOnly = true;
            box.FontSize = hasRelay ? 14 : 19;
            box.HorizontalContentAlignment = HorizontalAlignment.Center;
            box.Margin = new Thickness(0, 8, 0, 8);
            InputMethod.SetIsInputMethodEnabled(box, false);

            var copyHint = MakeHint($"钥匙指纹：{fp}（切勿公开分享或截图给他人）");
            void DoCopy()
            {
                if (ClipboardSyncService.CopySensitiveText(invite))
                {
                    copyHint.Text = $"已复制，不记录、不参与同步 · 密钥指纹：{fp}";
                    copyHint.Foreground = (Brush)FindResource("WpSageBrush");
                }
            }
            box.CommandBindings.Add(new CommandBinding(
                ApplicationCommands.Copy,
                (_, e) => { DoCopy(); e.Handled = true; },
                (_, e) => { e.CanExecute = true; e.Handled = true; }));

            var copyBtn = MakeButton(hasRelay ? "复制配对信息" : "复制配对码", primary: false);
            copyBtn.Margin = new Thickness(10, 0, 0, 0);
            var qrBtn = MakeButton("显示二维码", primary: false);
            qrBtn.Click += (_, _) => JoinWindow.ShowCode(this, gives: true);
            var btns = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 6, 0, 0) };
            btns.Children.Add(qrBtn);
            btns.Children.Add(copyBtn);
            copyBtn.Click += (_, _) => DoCopy();

            col.Children.Add(box);
            col.Children.Add(copyHint);
            col.Children.Add(btns);
            card.Child = col;
            _body.Children.Add(card);
        }

        CheckBox? enableClipCheck = null;
        if (ClipboardSyncService.IsPaired && settings.ClipboardFeatureEnabled)
        {
            var optCard = MakeCard();
            var row = new DockPanel();
            enableClipCheck = new CheckBox { IsChecked = true, VerticalAlignment = VerticalAlignment.Center };
            if (TryFindResource("PillSwitchStyle") is Style sw) enableClipCheck.Style = sw;
            DockPanel.SetDock(enableClipCheck, Dock.Right);
            var txt = new StackPanel { Margin = new Thickness(0, 0, 14, 0) };
            txt.Children.Add(new TextBlock { Text = "开启剪贴板同步（手机 ⇄ 电脑）", FontSize = 14 });
            txt.Children.Add(MakeHint("完成后立刻启动剪贴板和文件传输的加密连接。"));
            row.Children.Add(enableClipCheck);
            row.Children.Add(txt);
            optCard.Child = row;
            _body.Children.Add(optCard);
        }

        AddFooterButton("完成", primary: true, isCancel: false, onClick: async () =>
        {
            var s = AppSettingsService.Load();
            s.SyncWizardPrompted = true;
            if (enableClipCheck?.IsChecked == true && !s.ClipboardSyncEnabled)
            {
                s.ClipboardSyncEnabled = true;
                _changed = true;
            }
            AppSettingsService.Save(s);
            if (Features.ConnectionNeeded(s))
                await ClipboardSyncService.StartAsync(Dispatcher);
            DialogResult = true;
        });
    }

    // ---------------------------------------------------------------- WebDAV 表单复用

    private (Border Card, Func<WebDavConfig> ReadConfig, TextBlock Status) BuildWebDavFormCard(WebDavConfig cfg, string radioGroup)
    {
        var card = MakeCard();
        var col = new StackPanel();

        var segHost = new Border { HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 0, 0, 10) };
        if (TryFindResource("SegmentHostStyle") is Style shs) segHost.Style = shs;
        var segPanel = new StackPanel { Orientation = Orientation.Horizontal };
        var rKoofr = MakeSegRadio("Koofr", radioGroup);
        var rJgy = MakeSegRadio("坚果云", radioGroup);
        var rCustom = MakeSegRadio("自定义", radioGroup);
        segPanel.Children.Add(rKoofr);
        segPanel.Children.Add(rJgy);
        segPanel.Children.Add(rCustom);
        segHost.Child = segPanel;
        col.Children.Add(MakeFieldLabel("WebDAV 服务商（Koofr、坚果云、Nextcloud / 群晖等）"));
        col.Children.Add(segHost);

        var urlBox = MakeTextBox(cfg.Url, mono: true);
        var dirBox = MakeTextBox(string.IsNullOrWhiteSpace(cfg.Dir) ? "Ifboard" : cfg.Dir, mono: false);
        var userBox = MakeTextBox(cfg.User, mono: false);
        var passBox = new PasswordBox { Password = cfg.Password };
        if (TryFindResource("WarmPasswordBoxStyle") is Style pbs) passBox.Style = pbs;

        var httpWarn = MakeHint("提示：使用 http:// 时密码会明文传输，仅建议在可信的家庭/局域网内使用。", isError: true);
        httpWarn.Visibility = Visibility.Collapsed;

        void UpdateUrlWarning()
        {
            var check = SyncPolicy.ValidateWebDavUrl(urlBox.Text);
            if (check.IsPlaintextLanWarning)
            {
                httpWarn.Text = "提醒：当前为局域网 http:// 地址，账号与密码会明文传输，建议尽量改用 https://。";
                httpWarn.Foreground = (Brush)FindResource("WpAmberBrush");
                httpWarn.Visibility = Visibility.Visible;
            }
            else if (!check.IsValid && !string.IsNullOrWhiteSpace(urlBox.Text))
            {
                httpWarn.Text = check.ErrorMessage ?? "";
                httpWarn.Foreground = (Brush)FindResource("WpErrorBrush");
                httpWarn.Visibility = Visibility.Visible;
            }
            else
            {
                httpWarn.Visibility = Visibility.Collapsed;
            }
        }

        var trimmed = (cfg.Url ?? "").Trim().TrimEnd('/');
        if (trimmed.Equals(WebDavConfig.KoofrUrl.TrimEnd('/'), StringComparison.OrdinalIgnoreCase)) rKoofr.IsChecked = true;
        else if (trimmed.Equals(WebDavConfig.JianguoyunUrl.TrimEnd('/'), StringComparison.OrdinalIgnoreCase)) rJgy.IsChecked = true;
        else rCustom.IsChecked = true;

        var syncing = false;
        rKoofr.Checked += (_, _) => { if (!syncing) { syncing = true; urlBox.Text = WebDavConfig.KoofrUrl; syncing = false; UpdateUrlWarning(); } };
        rJgy.Checked += (_, _) => { if (!syncing) { syncing = true; urlBox.Text = WebDavConfig.JianguoyunUrl; syncing = false; UpdateUrlWarning(); } };
        urlBox.TextChanged += (_, _) =>
        {
            if (syncing) return;
            syncing = true;
            var u = urlBox.Text.Trim().TrimEnd('/');
            if (u.Equals(WebDavConfig.KoofrUrl.TrimEnd('/'), StringComparison.OrdinalIgnoreCase)) rKoofr.IsChecked = true;
            else if (u.Equals(WebDavConfig.JianguoyunUrl.TrimEnd('/'), StringComparison.OrdinalIgnoreCase)) rJgy.IsChecked = true;
            else rCustom.IsChecked = true;
            syncing = false;
            UpdateUrlWarning();
        };
        UpdateUrlWarning();

        var row1 = new Grid { Margin = new Thickness(0, 4, 0, 8) };
        row1.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row1.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(12) });
        row1.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(130) });
        var pUrl = new StackPanel(); pUrl.Children.Add(MakeFieldLabel("服务器地址")); pUrl.Children.Add(urlBox);
        var pDir = new StackPanel(); pDir.Children.Add(MakeFieldLabel("文件夹名")); pDir.Children.Add(dirBox);
        Grid.SetColumn(pUrl, 0); Grid.SetColumn(pDir, 2);
        row1.Children.Add(pUrl); row1.Children.Add(pDir);
        col.Children.Add(row1);
        col.Children.Add(httpWarn);

        var row2 = new Grid { Margin = new Thickness(0, 4, 0, 8) };
        row2.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row2.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(12) });
        row2.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        var pUser = new StackPanel(); pUser.Children.Add(MakeFieldLabel("账号（邮箱或用户名）")); pUser.Children.Add(userBox);
        var pPass = new StackPanel(); pPass.Children.Add(MakeFieldLabel("密码 / 应用专用密码")); pPass.Children.Add(passBox);
        Grid.SetColumn(pUser, 0); Grid.SetColumn(pPass, 2);
        row2.Children.Add(pUser); row2.Children.Add(pPass);
        col.Children.Add(row2);

        var status = MakeHint("");
        status.Visibility = Visibility.Collapsed;
        col.Children.Add(status);
        card.Child = col;

        WebDavConfig Read() => new()
        {
            Url = urlBox.Text.Trim(),
            Dir = string.IsNullOrWhiteSpace(dirBox.Text) ? "Ifboard" : dirBox.Text.Trim(),
            User = userBox.Text.Trim(),
            Password = passBox.Password,
            LastSyncUnixMs = cfg.LastSyncUnixMs
        };

        return (card, Read, status);
    }

    // ---------------------------------------------------------------- UI 构造辅助

    private Border MakeCard() => new()
    {
        Background = (Brush)FindResource("WpCardBgBrush"),
        BorderBrush = (Brush)FindResource("WpGlassBorderBrush"),
        BorderThickness = new Thickness(1),
        CornerRadius = new CornerRadius(16),
        Padding = new Thickness(16, 14, 16, 14),
        Margin = new Thickness(0, 0, 0, 12)
    };

    private Border MakeChoiceCard(string title, string desc, string btnText, bool primary, Action onClick)
    {
        var card = MakeCard();
        var grid = new Grid();
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var left = new StackPanel { Margin = new Thickness(0, 0, 14, 0), VerticalAlignment = VerticalAlignment.Center };
        left.Children.Add(new TextBlock { Text = title, FontSize = 15, FontWeight = FontWeights.SemiBold, Margin = new Thickness(0, 0, 0, 4) });
        left.Children.Add(MakeHint(desc));

        var btn = MakeButton(btnText, primary);
        btn.VerticalAlignment = VerticalAlignment.Center;
        btn.Click += (_, _) => onClick();

        Grid.SetColumn(left, 0);
        Grid.SetColumn(btn, 1);
        grid.Children.Add(left);
        grid.Children.Add(btn);
        card.Child = grid;
        return card;
    }

    private TextBlock MakeSectionHeading(string text) => new()
    {
        Text = text,
        FontSize = 14.5,
        FontWeight = FontWeights.SemiBold,
        Margin = new Thickness(0, 0, 0, 6)
    };

    private TextBlock MakeFieldLabel(string text) => new()
    {
        Text = text,
        FontSize = 12.5,
        Foreground = (Brush)FindResource("WpTextSecondaryBrush"),
        Margin = new Thickness(2, 0, 0, 4)
    };

    private TextBlock MakeHint(string text, bool isError = false) => new()
    {
        Text = text,
        FontSize = 12.5,
        TextWrapping = TextWrapping.Wrap,
        LineHeight = 18,
        Foreground = (Brush)FindResource(isError ? "WpErrorBrush" : "WpMutedBrush")
    };

    private TextBox MakeTextBox(string text, bool mono)
    {
        var box = new TextBox { Text = text };
        if (TryFindResource("WarmTextBoxStyle") is Style s) box.Style = s;
        if (mono)
        {
            box.FontFamily = (FontFamily)FindResource("WpMonoFont");
            box.FontSize = 12.5;
        }
        return box;
    }

    private RadioButton MakeSegRadio(string content, string group)
    {
        var r = new RadioButton { Content = content, GroupName = group };
        if (TryFindResource("SegmentRadioStyle") is Style s) r.Style = s;
        return r;
    }

    private Button MakeButton(string text, bool primary)
    {
        var b = new Button { Content = text };
        if (TryFindResource(primary ? "BrandButtonStyle" : "GhostButtonStyle") is Style s) b.Style = s;
        return b;
    }

    private Button AddFooterButton(string text, bool primary, bool isCancel, Action onClick)
    {
        var b = MakeButton(text, primary);
        b.Margin = new Thickness(10, 0, 0, 0);
        b.IsDefault = primary;
        b.IsCancel = isCancel;
        b.Click += (_, _) => onClick();
        _footer.Children.Add(b);
        return b;
    }

    private static void OpenUrl(string url)
    {
        try { Process.Start(new ProcessStartInfo(url) { UseShellExecute = true }); }
        catch { }
    }
}
