using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Threading;
using IfboardWin.Models;
using IfboardWin.Services;
using IfboardWin.Theme;

namespace IfboardWin;

public partial class MainWindow : Window
{

    private static readonly string[] SampleCandidates = ["输入法", "输入", "书", "数", "舒", "树", "输", "属", "术"];

    private AppSettings _settings = new();
    private RimePreferences _rimePrefs = new();
    private WebDavConfig _webDav = new();
    private GrammarRemoteInfo? _cachedRemoteGrammar;
    private CancellationTokenSource? _grammarDownloadCts;
    private bool _grammarBannerDismissed;
    private bool _pendingAutoDownloadGrammar;

    private bool _isBindingUi;
    private bool _isSyncingProvider;
    private bool _isSyncingBakProvider;
    private bool _passwordVisible;
    private bool _isOperationBusy;
    private int _fontPoint = 12;
    private string _selectedPrimarySchema = RimeSchemaCatalog.RimeIce;
    private readonly List<RadioButton> _schemaRadios = [];

    // 自动保存：改动后停顿一会儿再写配置并部署，连续拨动只部署一次
    private readonly DispatcherTimer _rimeApplyTimer = new() { Interval = TimeSpan.FromMilliseconds(900) };
    private readonly DispatcherTimer _skinApplyTimer = new() { Interval = TimeSpan.FromMilliseconds(700) };
    private bool _rimePending;
    private bool _skinPending;

    private readonly DispatcherTimer _toastTimer = new() { Interval = TimeSpan.FromMilliseconds(1500) };
    private readonly DispatcherTimer _glowTimer = new() { Interval = TimeSpan.FromMilliseconds(125) };
    private double _glowPhase;
    private Storyboard? _statusPulse;
    private StackPanel? _currentPage;
    private bool _wizardPromptChecked;

    public bool IsOperationBusy => _isOperationBusy || _rimePending || _skinPending;

    /// <summary>App 真正释放窗口时置位；平时点关闭只是隐藏，下次打开秒开</summary>
    public bool ReleaseRequested { get; private set; }

    public MainWindow()
    {
        InitializeComponent();
        _rimeApplyTimer.Tick += async (_, _) => { _rimeApplyTimer.Stop(); await ApplyRimeNowAsync(); };
        _skinApplyTimer.Tick += async (_, _) => { _skinApplyTimer.Stop(); await ApplySkinNowAsync(); };
        _toastTimer.Tick += (_, _) => { _toastTimer.Stop(); HideToast(); };

        _currentPage = PageCommon;
        // 内容在窗口出来之前就填好，免得先看到一眼默认值再跳成自己的设置
        LoadAllStateIntoUi();
        UpdateRowSeparators();
        WindowReveal.Attach(this);
        Loaded += (_, _) =>
        {
            ShowPage(0, animate: false);
            // 次要信息（微软拼音检测、系统取色）放到首帧之后，窗口先出来
            Dispatcher.BeginInvoke(async () =>
            {
                await RefreshSystemAsyncState();
                UpdateGlowAnimation();
                if (_pendingAutoDownloadGrammar)
                {
                    _pendingAutoDownloadGrammar = false;
                    NavigateToDictAndDownloadGrammar();
                }
                else
                {
                    MaybeShowFirstGuide();
                }
            }, DispatcherPriority.Background);
        };
        Activated += (_, _) => { UpdateGlowAnimation(); if (IsLoaded) RefreshHomeRow(); _ = RefreshStaleEngineAsync(); };
        Deactivated += (_, _) => UpdateGlowAnimation();
        IsVisibleChanged += (_, _) => UpdateGlowAnimation();
        _glowTimer.Tick += (_, _) => MoveGlow();
    }

    /// <summary>由 App 调用：真正关闭并释放窗口</summary>
    public void ReleaseNow()
    {
        ReleaseRequested = true;
        Close();
    }

    public void RefreshExternalState() => LoadAllStateIntoUi();

    public void RefreshImeIconChecksFromSettings(AppSettings? external = null)
    {
        if (external != null)
        {
            _settings.ShowTaskbarImeIcon = external.ShowTaskbarImeIcon;
            _settings.ShowAsciiSwitchTip = external.ShowAsciiSwitchTip;
            _settings.ShowTrayIcon = external.ShowTrayIcon;
        }

        var prev = _isBindingUi;
        _isBindingUi = true;
        try
        {
            ShowTaskbarImeIconCheck.IsChecked = _settings.ShowTaskbarImeIcon;
            ShowAsciiSwitchTipCheck.IsChecked = _settings.ShowAsciiSwitchTip;
            ShowTrayIconCheck.IsChecked = _settings.ShowTrayIcon;
        }
        finally
        {
            _isBindingUi = prev;
        }
    }

    public void RefreshSystemThemePreview()
    {
        ApplyNativeTitleBarTheme();
        BuildSkinCards();
        BuildAccentPicker();
        UpdateSkinPreview();
    }

    private void LoadAllStateIntoUi()
    {
        _isBindingUi = true;
        try
        {
            _settings = AppSettingsService.Load();
            _rimePrefs = RimeConfigService.LoadPreferences();
            _webDav = WebDavService.LoadConfig();
            SetRowAvailable(UndoLoginRow, BackupSecrets.CanUndo);

            WarmPaperPalette.ApplyToResources(System.Windows.Application.Current.Resources, _settings);
            ApplyNativeTitleBarTheme();

            var devId = Paths.ReadInstallationId();
            DeviceBadgeText.Text = string.IsNullOrWhiteSpace(devId) ? $"v{Paths.AppVersion}" : $"v{Paths.AppVersion} · {devId}";
            DeviceBadgeText.ToolTip = DeviceBadgeText.Text;
            UndoMoveRow.Visibility = File.Exists(MoveSettings.UndoFile) ? Visibility.Visible : Visibility.Collapsed;
            AboutVersionText.Text = $"v{Paths.AppVersion}";

            // 同步与剪贴板总开关
            SyncFeatureCheck.IsChecked = _settings.SyncFeatureEnabled;
            ClipboardFeatureCheck.IsChecked = _settings.ClipboardFeatureEnabled;
            BackupImportedDictsCheck.IsChecked = _settings.BackupImportedDicts;

            // 自动同步间隔下拉选项（仅首次填充）
            if (AutoSyncIntervalCombo.Items.Count == 0)
            {
                foreach (var mins in SyncPolicy.AllowedIntervalMinutes)
                    AutoSyncIntervalCombo.Items.Add(new ComboBoxItem { Content = SyncPolicy.IntervalDisplayName(mins), Tag = mins });
            }
            var normInterval = SyncPolicy.NormalizeIntervalMin(_settings.AutoSyncIntervalMin);
            AutoSyncIntervalCombo.SelectedItem = AutoSyncIntervalCombo.Items.OfType<ComboBoxItem>()
                .FirstOrDefault(i => i.Tag is int m && m == normInterval) ?? AutoSyncIntervalCombo.Items[0];

            var isTimesMode = string.Equals(_settings.AutoSyncMode, SyncPolicy.AutoModeTimes, StringComparison.OrdinalIgnoreCase);
            AutoSyncModeIntervalRadio.IsChecked = !isTimesMode;
            AutoSyncModeTimesRadio.IsChecked = isTimesMode;
            if (!AutoSyncTimesBox.IsKeyboardFocused) AutoSyncTimesBox.Text = _settings.AutoSyncTimes ?? "";
            AutoSyncWifiOnlyCheck.IsChecked = _settings.AutoSyncWifiOnly;

            // WebDAV（主表单与备用表单同步填充）
            DavUrlBox.Text = _webDav.Url;
            DavDirBox.Text = _webDav.Dir;
            DavUserBox.Text = _webDav.User;
            DavPassBox.Password = _webDav.Password;
            DavPassVisibleBox.Text = _webDav.Password;
            SyncProviderRadioFromUrl(_webDav.Url);
            UpdateWebDavUrlWarning(_webDav.Url, DavUrlWarningText);

            BakDavUrlBox.Text = _webDav.Url;
            BakDavDirBox.Text = _webDav.Dir;
            BakDavUserBox.Text = _webDav.User;
            BakDavPassBox.Password = _webDav.Password;
            SyncBakProviderRadioFromUrl(_webDav.Url);
            UpdateWebDavUrlWarning(_webDav.Url, BakDavWarnText);

            var lastSyncMs = Math.Max(_settings.LastSyncUnixMs, _webDav.LastSyncUnixMs);
            LastSyncText.Text = lastSyncMs > 0
                ? $"上次同步 {DateTimeOffset.FromUnixTimeMilliseconds(lastSyncMs).LocalDateTime:MM-dd HH:mm} · {WebDavService.LastSyncVia(_settings)}"
                : "尚未同步";
            DailyAutoSyncCheck.IsChecked = _settings.AutoSyncDaily;
            FileTransferEnabledCheck.IsChecked = _settings.FileTransferEnabled;
            RefreshClipboardSyncUi();
            RefreshSyncFeatureUi();
            RefreshClipboardFeatureUi();
            Host?.ApplyHotkeys(_settings); // 导入备份、同步下来的设置也从这里进来
            RefreshHotkeyUi();
            AutoCheckUpdateCheck.IsChecked = _settings.AutoCheckUpdate;

            var hasSavedPass = !string.IsNullOrWhiteSpace(_webDav.User) && !string.IsNullOrWhiteSpace(_webDav.Password);
            var showLegacy = !hasSavedPass && WebDavService.TryReadLegacyConfig() != null;
            LegacyImportBanner.Visibility = showLegacy ? Visibility.Visible : Visibility.Collapsed;

            // 输入方案（五类折叠分组）
            _selectedPrimarySchema = _rimePrefs.PrimarySchema;
            BuildSchemaChoices(_rimePrefs.PrimarySchema);
            RefreshImportedPacksRow();
            RefreshPinyinDictUi();
            KeepBothSchemasCheck.IsChecked = _rimePrefs.KeepBothSchemas;
            PageSize5Radio.IsChecked = _rimePrefs.PageSize <= 5;
            PageSize7Radio.IsChecked = _rimePrefs.PageSize is > 5 and <= 7;
            PageSize9Radio.IsChecked = _rimePrefs.PageSize > 7;
            GrammarEnabledCheck.IsChecked = _rimePrefs.GrammarEnabled;

            // 11 组模糊音
            FuzzyZZhCheck.IsChecked = _rimePrefs.FuzzyZZh;
            FuzzyCChCheck.IsChecked = _rimePrefs.FuzzyCCh;
            FuzzySShCheck.IsChecked = _rimePrefs.FuzzySSh;
            FuzzyNLCheck.IsChecked = _rimePrefs.FuzzyNL;
            FuzzyFHCheck.IsChecked = _rimePrefs.FuzzyFH;
            FuzzyRLCheck.IsChecked = _rimePrefs.FuzzyRL;
            FuzzyAnAngCheck.IsChecked = _rimePrefs.FuzzyAnAng;
            FuzzyEnEngCheck.IsChecked = _rimePrefs.FuzzyEnEng;
            FuzzyInIngCheck.IsChecked = _rimePrefs.FuzzyInIng;
            FuzzyIanIangCheck.IsChecked = _rimePrefs.FuzzyIanIang;
            FuzzyUanUangCheck.IsChecked = _rimePrefs.FuzzyUanUang;
            FuzzyPreferOriginalCheck.IsChecked = _rimePrefs.FuzzyPreferOriginal;

            KeepRawFlypyCheck.IsChecked = _rimePrefs.KeepRawFlypyPreedit;
            ShiftOffRadio.IsChecked = !_rimePrefs.ShiftLeftSwitch && !_rimePrefs.ShiftRightSwitch;
            ShiftLeftRadio.IsChecked = _rimePrefs.ShiftLeftSwitch && !_rimePrefs.ShiftRightSwitch;
            ShiftRightRadio.IsChecked = !_rimePrefs.ShiftLeftSwitch && _rimePrefs.ShiftRightSwitch;
            ShiftBothRadio.IsChecked = _rimePrefs.ShiftLeftSwitch && _rimePrefs.ShiftRightSwitch;
            ShiftCodeRadio.IsChecked = _rimePrefs.ShiftComposing == "commit_code";
            ShiftTextRadio.IsChecked = _rimePrefs.ShiftComposing == "commit_text";
            ShiftClearRadio.IsChecked = _rimePrefs.ShiftComposing == "clear";
            UpdateShiftRow();
            TabPageFlipCheck.IsChecked = _rimePrefs.TabPageFlip;
            MinusEqualPageCheck.IsChecked = _rimePrefs.MinusEqualPageFlip;
            CommaPeriodPageCheck.IsChecked = _rimePrefs.CommaPeriodPageFlip;
            BracketPageCheck.IsChecked = _rimePrefs.BracketPageFlip;
            ArrowsHorizontalRadio.IsChecked = _rimePrefs.ArrowsSelectHorizontally;
            ArrowsVerticalRadio.IsChecked = !_rimePrefs.ArrowsSelectHorizontally;
            ExpandCandidatesCheck.IsChecked = _rimePrefs.ExpandCandidates;
            ExpandCandidatesRow.IsEnabled = _rimePrefs.ArrowsSelectHorizontally;
            SemicolonSelectCheck.IsChecked = _rimePrefs.SemicolonQuoteSelect;
            KeepHighlightCheck.IsChecked = _rimePrefs.KeepHighlightOnBack;
            EnableCorrectionCheck.IsChecked = _rimePrefs.EnableCorrection;
            AsciiAutoSpaceCheck.IsChecked = _rimePrefs.AsciiAutoSpace;
            AsciiPunctDefaultCheck.IsChecked = _rimePrefs.AsciiPunctDefault;

            // 外观
            UiAutoRadio.IsChecked = _settings.UiMode == UiThemeMode.Auto;
            UiLightRadio.IsChecked = _settings.UiMode == UiThemeMode.Light;
            UiDarkRadio.IsChecked = _settings.UiMode == UiThemeMode.Dark;
            AnimatedGlowCheck.IsChecked = _settings.AnimatedBackground;

            BindSkinSizes();
            BindPreeditPosition();
            FillFontCombo();
            _ = LoadFontChoicesAsync();
            _ = RefreshSkinListRowAsync();

            AutoAccentTrayCheck.IsChecked = _settings.AutoFollowSystemAccentTray;
            AutoStartCheck.IsChecked = AppSettingsService.IsAutoStartEnabled();
            DisableForcedAsciiCheck.IsChecked = _settings.DisableAppForcedAscii;
            RefreshImeIconChecksFromSettings(_settings);

            RefreshLocalGrammarCard();
            BuildSkinCards();
            BuildAccentPicker();
            UpdateSkinPreview();
            RefreshSkinFontNote();
            RefreshHomeRow();
        }
        finally
        {
            _isBindingUi = false;
        }
    }

    private async Task RefreshSystemAsyncState()
    {
        var hasMs = await RimeProcessService.IsMicrosoftPinyinPresentAsync();
        if (hasMs)
        {
            MsPinyinRow.Hint = "检测到微软拼音，切换快捷键可能冲突。";
            RemoveMsPinyinBtn.IsEnabled = true;
            RemoveMsPinyinBtn.Content = "移除微软拼音";
        }
        else
        {
            MsPinyinRow.Hint = "简体中文仅保留 Ifboard。";
            RemoveMsPinyinBtn.IsEnabled = false;
            RemoveMsPinyinBtn.Content = "已移除";
        }
    }

    #region 导航、搜索、动效

    // 两个数组一一对应，顺序就是左边一列从上到下
    private StackPanel[] Pages => [PageCommon, PageSchema, PageDict, PageKeys, PageShortcuts, PageLook, PageCandidates, PageClipboard, PageSync, PageBackup, PageAdvanced, PageAbout];
    private RadioButton[] NavItems => [NavCommon, NavSchema, NavDict, NavKeys, NavShortcuts, NavLook, NavCandidates, NavClipboard, NavSync, NavBackup, NavAdvanced, NavAbout];

    private void NavTab_Checked(object sender, RoutedEventArgs e)
    {
        if (!IsLoaded) return;
        var index = Array.IndexOf(NavItems, sender);
        if (index >= 0) ShowPage(index, animate: true);
    }

    private void ShowPage(int index, bool animate)
    {
        SearchBox.Text = ""; // 从搜索结果点进来的，左边换回分类

        var pages = Pages;
        var target = pages[index];
        var changed = !ReferenceEquals(_currentPage, target);
        for (var i = 0; i < pages.Length; i++)
            pages[i].Visibility = i == index ? Visibility.Visible : Visibility.Collapsed;
        _currentPage = target;
        TopTitle.Text = PageTitle(target)?.Text ?? "";
        ContentScroll.ScrollToTop();
        MoveNavIndicator(index, animate);
        if (animate && changed) Motion.EnterPage(target);
    }

    private static TextBlock? PageTitle(StackPanel page) => page.Children.OfType<TextBlock>().FirstOrDefault();

    /// <summary>大标题滚走以后，顶上的小标题和细线慢慢出来</summary>
    private void ContentScroll_ScrollChanged(object sender, ScrollChangedEventArgs e)
    {
        const double fade = 20;
        var y = ContentScroll.VerticalOffset;
        TopLine.Opacity = Math.Clamp(y / fade, 0, 1);
        var title = _currentPage == null ? null : PageTitle(_currentPage);
        TopTitle.Opacity = title == null ? 0 : Math.Clamp((y - title.ActualHeight * 0.55) / fade, 0, 1);
    }

    /// <summary>左边一列滚到某一项时上下多留一点，不然选中的圆角和焦点框会贴着边被切掉</summary>
    private void NavHost_RequestBringIntoView(object sender, RequestBringIntoViewEventArgs e)
    {
        if (!e.TargetRect.IsEmpty || e.TargetObject is not FrameworkElement item) return;
        e.Handled = true;
        item.BringIntoView(new Rect(0, -6, item.ActualWidth, item.ActualHeight + 12));
    }

    private void MoveNavIndicator(int index, bool animate)
    {
        var item = NavItems[index];
        NavList.UpdateLayout();
        var y = item.TranslatePoint(new Point(0, 0), NavHost).Y;
        if (!animate || !Motion.Enabled)
        {
            NavIndicator.BeginAnimation(HeightProperty, null);
            NavIndicatorShift.BeginAnimation(TranslateTransform.YProperty, null);
            NavIndicator.Height = item.Height;
            NavIndicatorShift.Y = y;
        }
        else
        {
            var spring = new SpringEase();
            NavIndicator.BeginAnimation(HeightProperty, new DoubleAnimation(item.Height, SpringEase.Duration) { EasingFunction = spring });
            NavIndicatorShift.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(y, SpringEase.Duration) { EasingFunction = spring });
        }
        item.BringIntoView();
    }

    /// <summary>去掉「（钥匙 …）」这种排查用的后缀，给人看的地方短一点</summary>
    private static string ShortClipStatus(string status) =>
        status.IndexOf('（') is var i and > 0 ? status[..i] : status;

    /// <summary>左边最上面那一行：引擎在不在跑，剪贴板同步到哪一步</summary>
    private void RefreshHomeRow()
    {
        var problem = Paths.FindEngine() == null ? "输入引擎安装不完整"
            : RimeProcessService.IsEngineRunning() ? null : "输入法没有运行";
        HomeTitleText.Text = problem ?? "输入法已就绪";
        HomeNoteText.Text = problem != null ? "请在「兼容与排查」中重启输入引擎"
            : Features.ClipSyncActive(_settings) ? $"剪贴板同步：{ShortClipStatus(ClipboardSyncService.Status)}" : "启动、任务栏和试打";
        HomeNoteText.ToolTip = HomeNoteText.Text;
    }

    /// <summary>
    /// 背景三团色晕缓慢漂移，30 秒一个来回。每动一下整个窗口都要重画，所以一秒只动 8 次（每次不到 2 像素，看不出来）；
    /// 用计时器而不用 Storyboard：Storyboard 暂停后时钟还在空转，收进托盘也占处理器。
    /// </summary>
    private void UpdateGlowAnimation()
    {
        var run = _settings.AnimatedBackground && SystemParameters.ClientAreaAnimation && IsActive && IsVisible;
        if (run == _glowTimer.IsEnabled) return;
        if (run) _glowTimer.Start();
        else _glowTimer.Stop();
    }

    private void MoveGlow()
    {
        _glowPhase = (_glowPhase + _glowTimer.Interval.TotalSeconds / 30) % 1;
        var k = (1 - Math.Cos(_glowPhase * 2 * Math.PI)) / 2;
        Put(Glow1, 90, 60);
        Put(Glow2, -80, 70);
        Put(Glow3, 70, -60);

        void Put(System.Windows.Shapes.Ellipse glow, double dx, double dy)
        {
            var t = (TranslateTransform)glow.RenderTransform;
            t.X = dx * k;
            t.Y = dy * k;
        }
    }

    private void AnimatedGlow_Click(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi) return;
        _settings.AnimatedBackground = AnimatedGlowCheck.IsChecked == true;
        AppSettingsService.Save(_settings);
        UpdateGlowAnimation();
        ShowToast("已保存");
    }

    private IEnumerable<SettingRow> AllRows(Panel root) =>
        LogicalTreeHelper.GetChildren(root).OfType<DependencyObject>().SelectMany(Descend);

    private static IEnumerable<SettingRow> Descend(DependencyObject node)
    {
        if (node is SettingRow row)
        {
            yield return row;
            yield break;
        }
        foreach (var child in LogicalTreeHelper.GetChildren(node).OfType<DependencyObject>())
            foreach (var r in Descend(child))
                yield return r;
    }

    private static IEnumerable<Border> DescendCards(DependencyObject node)
    {
        if (node is Border b && b.Child is Panel)
            yield return b;
        foreach (var child in LogicalTreeHelper.GetChildren(node).OfType<DependencyObject>())
            foreach (var c in DescendCards(child))
                yield return c;
    }

    /// <summary>每张卡片里最后一个可见的行不画分隔线</summary>
    private void UpdateRowSeparators()
    {
        foreach (var page in Pages)
        {
            foreach (var card in DescendCards(page))
            {
                if (card.Child is not Panel panel) continue;
                var rows = panel.Children.OfType<SettingRow>().ToList();
                if (rows.Count == 0) continue;
                var lastVisible = rows.LastOrDefault(r => r.Visibility == Visibility.Visible);
                foreach (var r in rows)
                    r.ShowSeparator = !ReferenceEquals(r, lastVisible);
            }
        }
    }

    private static void SetRowAvailable(SettingRow row, bool available) =>
        row.Visibility = available ? Visibility.Visible : Visibility.Collapsed;

    /// <summary>这一行在页面里现在看得见吗：自己或外层任何一块被收起来（功能没开），就不该被搜出来</summary>
    private static bool IsRowShown(SettingRow row, StackPanel page)
    {
        for (DependencyObject? cur = row; cur != null && !ReferenceEquals(cur, page); cur = LogicalTreeHelper.GetParent(cur))
            if (cur is UIElement { Visibility: not Visibility.Visible }) return false;
        return true;
    }

    /// <summary>边输入边搜：结果列在左边，点一条就打开那一页并让那一行亮一下</summary>
    private void SearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (!IsLoaded) return;
        var q = SearchBox.Text.Trim().ToLowerInvariant();
        SearchResults.Children.Clear();
        var searching = q.Length > 0;
        SearchResults.Visibility = searching ? Visibility.Visible : Visibility.Collapsed;
        NavHost.Visibility = searching ? Visibility.Collapsed : Visibility.Visible;
        if (!searching) return;

        NavScroll.ScrollToTop();
        var pages = Pages;
        // 标题就对得上的排前面，其余按页面顺序
        var hits = pages.SelectMany((page, i) => AllRows(page).Where(r => IsRowShown(r, page) && r.SearchText.Contains(q, StringComparison.Ordinal))
                .Select(r => (Row: r, Index: i)))
            .OrderBy(h => h.Row.Title.Contains(q, StringComparison.OrdinalIgnoreCase) ? 0 : 1)
            .ToList();
        foreach (var (row, index) in hits)
        {
            var name = new TextBlock { Text = row.Title, FontSize = 14, TextWrapping = TextWrapping.Wrap };
            var where = new TextBlock { Text = PageTitle(pages[index])?.Text, FontSize = 12, Margin = new Thickness(0, 1, 0, 0) };
            where.SetResourceReference(TextBlock.ForegroundProperty, "WpMutedBrush");
            var text = new StackPanel();
            text.Children.Add(name);
            text.Children.Add(where);
            var item = new Button { Style = (Style)FindResource("ResultRowStyle"), Content = text };
            AutomationProperties_SetName(item, $"{row.Title}，{where.Text}");
            item.Click += (_, _) => OpenRow(row, index);
            SearchResults.Children.Add(item);
        }
        if (hits.Count > 0) return;
        var empty = new TextBlock { Text = "未找到相关设置", FontSize = 13, Margin = new Thickness(10, 10, 0, 0), TextWrapping = TextWrapping.Wrap };
        empty.SetResourceReference(TextBlock.ForegroundProperty, "WpMutedBrush");
        SearchResults.Children.Add(empty);
    }

    /// <summary>搜索框里：回车打开第一条，向下键走到结果里，Esc 清空</summary>
    private void SearchBox_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        var first = SearchResults.Children.OfType<Button>().FirstOrDefault();
        switch (e.Key)
        {
            case Key.Escape:
                SearchBox.Text = "";
                break;
            case Key.Enter when first != null:
                first.RaiseEvent(new RoutedEventArgs(System.Windows.Controls.Primitives.ButtonBase.ClickEvent));
                break;
            case Key.Down when first != null:
                first.Focus();
                break;
            default:
                return;
        }
        e.Handled = true;
    }

    private void OpenRow(SettingRow row, int pageIndex)
    {
        SearchBox.Text = "";
        if (NavItems[pageIndex].IsChecked == true) ShowPage(pageIndex, animate: false);
        else NavItems[pageIndex].IsChecked = true;
        for (var cur = LogicalTreeHelper.GetParent(row); cur != null; cur = LogicalTreeHelper.GetParent(cur))
            if (cur is Expander fold) fold.IsExpanded = true;
        Dispatcher.BeginInvoke(() => FlashRow(row), DispatcherPriority.Loaded);
    }

    private void FlashRow(SettingRow row)
    {
        row.BringIntoView();
        row.IsFlashing = true;
        var t = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(1100) };
        t.Tick += (_, _) => { t.Stop(); row.IsFlashing = false; };
        t.Start();
    }

    private void GoSyncPage_Click(object sender, RoutedEventArgs e) => NavSync.IsChecked = true;

    #endregion

    #region 状态胶囊与 Toast

    private void SetStatus(string message, bool isBusy = false, bool isError = false, double? progressPercent = null, string detail = "")
    {
        StatusBannerText.Text = message;
        StatusPill.ToolTip = string.IsNullOrEmpty(detail) ? message : $"{message}\n{detail}";
        StatusDetailText.Text = detail;

        var dotBrushKey = isError ? "WpErrorBrush" : (isBusy ? "WpAmberBrush" : "WpSageBrush");
        StatusDot.SetResourceReference(System.Windows.Shapes.Shape.FillProperty, dotBrushKey);

        // 进行中：琥珀色小圆点呼吸闪烁
        if (isBusy)
        {
            if (_statusPulse == null)
            {
                var a = new DoubleAnimation(1, 0.35, TimeSpan.FromMilliseconds(700)) { AutoReverse = true };
                _statusPulse = new Storyboard { RepeatBehavior = RepeatBehavior.Forever };
                Storyboard.SetTarget(a, StatusDot);
                Storyboard.SetTargetProperty(a, new PropertyPath(OpacityProperty));
                _statusPulse.Children.Add(a);
                _statusPulse.Begin(this, true);
            }
        }
        else if (_statusPulse != null)
        {
            _statusPulse.Stop(this);
            _statusPulse = null;
            StatusDot.Opacity = 1;
        }

        if (progressPercent.HasValue)
        {
            GlobalProgressBar.Visibility = Visibility.Visible;
            GlobalProgressBar.IsIndeterminate = progressPercent.Value < 0;
            if (progressPercent.Value >= 0)
                GlobalProgressBar.Value = Math.Clamp(progressPercent.Value, 0, 100);
        }
        else
        {
            GlobalProgressBar.IsIndeterminate = false; // 藏起来后它的动画也会一直转
            GlobalProgressBar.Visibility = Visibility.Collapsed;
        }
    }

    /// <summary>底部浮出玻璃胶囊提示，1.5 秒后淡出</summary>
    internal void ShowToast(string text, bool isError = false, bool sticky = false)
    {
        ToastText.Text = text;
        ToastDot.SetResourceReference(System.Windows.Shapes.Shape.FillProperty, isError ? "WpErrorBrush" : (sticky ? "WpAmberBrush" : "WpSageBrush"));
        var spring = new SpringEase();
        ToastShift.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(0, TimeSpan.FromMilliseconds(320)) { EasingFunction = spring });
        ToastHost.BeginAnimation(OpacityProperty, new DoubleAnimation(1, TimeSpan.FromMilliseconds(200)));
        _toastTimer.Stop();
        if (!sticky)
        {
            _toastTimer.Interval = TimeSpan.FromMilliseconds(isError ? 3200 : 1500);
            _toastTimer.Start();
        }
    }

    private void HideToast()
    {
        ToastShift.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(12, TimeSpan.FromMilliseconds(250)));
        ToastHost.BeginAnimation(OpacityProperty, new DoubleAnimation(0, TimeSpan.FromMilliseconds(250)));
    }

    #endregion

    #region 互斥任务

    private async Task<bool> RunExclusiveAsync(Func<Task> action)
    {
        if (_isOperationBusy || !await App.OperationGate.WaitAsync(0))
        {
            SetStatus("另一项任务还在进行，请稍候…", isBusy: true);
            return false;
        }

        _isOperationBusy = true;
        SetBusyButtons(true);
        try
        {
            await action();
        }
        finally
        {
            _isOperationBusy = false;
            SetBusyButtons(false);
            App.OperationGate.Release();
            if (!IsVisible && System.Windows.Application.Current is App app)
                app.ScheduleHiddenWindowRelease();
        }
        return true;
    }

    private void SetBusyButtons(bool busy)
    {
        var enabled = !busy;
        QuickDeployBtn.IsEnabled = enabled;
        ImportSchemaBtn.IsEnabled = enabled;
        SyncNowBtn.IsEnabled = enabled;
        SyncImportedDictsNowBtn.IsEnabled = enabled;
        SyncUserDictsShortcutBtn.IsEnabled = enabled;
        ImportedDictSyncCheck.IsEnabled = enabled;
        TestDavBtn.IsEnabled = enabled;
        TestOneDriveBtn.IsEnabled = enabled;
        BakDavSaveBtn.IsEnabled = enabled;
        BakOneDriveTestBtn.IsEnabled = enabled;
        BackupImportedDictsCheck.IsEnabled = enabled;
        ExportLocalBackupBtn.IsEnabled = enabled;
        ImportLocalBackupBtn.IsEnabled = enabled;
        BackupCloudBtn.IsEnabled = enabled;
        RestoreCloudBtn.IsEnabled = enabled;
        CheckAllUpdatesBtn.IsEnabled = enabled;
        CheckDictUpdateBtn.IsEnabled = enabled;
        CheckGrammarBtn.IsEnabled = enabled;
        DictRimeIceRadio.IsEnabled = enabled;
        DictWanxiangRadio.IsEnabled = enabled;
        DeleteWanxiangBtn.IsEnabled = enabled;
        ImportDictBtn.IsEnabled = enabled;
        ImportSkinBtn.IsEnabled = enabled;
        UserDictList.IsEnabled = enabled;
        DownloadGrammarBtn.IsEnabled = enabled;
        BannerDownloadGrammarBtn.IsEnabled = enabled;
        DeleteGrammarBtn.IsEnabled = enabled && (GrammarModelService.IsLocalModelValid() || GrammarModelService.GetPendingPartSizeBytes() > 0);
        RemoveMsPinyinBtn.IsEnabled = enabled && RemoveMsPinyinBtn.Content as string != "已移除";
        RestartWeaselBtn.IsEnabled = enabled;
        CheckAppUpdateBtn.IsEnabled = enabled;
    }

    private async void QuickDeploy_Click(object sender, RoutedEventArgs e)
    {
        if (_rimePending) { _rimeApplyTimer.Stop(); await ApplyRimeNowAsync(); return; }
        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在重新部署…", isBusy: true, progressPercent: -1);
                var code = await RimeProcessService.DeployAsync();
                SetStatus(code == 0 ? "部署完成" : $"部署结束（返回码 {code}）", isError: code != 0, detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast(code == 0 ? "已重新部署" : $"部署返回码 {code}", isError: code != 0);
            }
            catch (Exception ex)
            {
                SetStatus($"部署失败：{ex.Message}", isError: true);
                ShowToast("部署失败", isError: true);
            }
        });
    }

    private void MinimizeToTray_Click(object sender, RoutedEventArgs e) => Close();

    #endregion

    #region 输入方案（自动保存）

    /// <summary>按五类折叠分组列出输入方案：全拼 / 双拼（含小鹤）/ 形码 / 注音与方言 / 自己导入的（已自动过滤触屏专用方案）</summary>
    private void BuildSchemaChoices(string primary)
    {
        _selectedPrimarySchema = primary;
        var wanxiang = WanxiangDictService.IsActive();
        SchemaCategoriesPanel.Children.Clear();
        _schemaRadios.Clear();

        var groups = SchemaCatalogService.BuildCategorizedSchemas(primary, wanxiang);
        SchemaCategory[] order =
        [
            SchemaCategory.FullPinyin,
            SchemaCategory.DoublePinyin,
            SchemaCategory.ShapeCode,
            SchemaCategory.BopomofoDialect,
            SchemaCategory.CustomImported
        ];

        foreach (var cat in order)
        {
            var items = groups[cat];
            var containsActive = items.Any(x => x.Id == primary);
            var installedCount = items.Count(x => x.Installed);
            var downloadableCount = items.Count(x => !x.Installed && x.Downloadable);

            var headerPanel = new StackPanel { Orientation = Orientation.Horizontal };
            headerPanel.Children.Add(new TextBlock
            {
                Text = RimeSchemaCatalog.CategoryTitle(cat),
                FontSize = 13.5,
                FontWeight = FontWeights.SemiBold,
                VerticalAlignment = VerticalAlignment.Center
            });
            var countSummary = downloadableCount > 0
                ? $"（已装 {installedCount} · 可下载 {downloadableCount}）"
                : $"（{installedCount}）";
            var countText = new TextBlock
            {
                Text = countSummary,
                FontSize = 12,
                Margin = new Thickness(6, 0, 0, 0),
                VerticalAlignment = VerticalAlignment.Center
            };
            countText.SetResourceReference(TextBlock.ForegroundProperty, "WpMutedBrush");
            headerPanel.Children.Add(countText);
            if (containsActive)
            {
                var activeName = items.First(x => x.Id == primary).Name;
                var activeText = new TextBlock { Text = $"当前：{activeName}", FontSize = 11.5 };
                activeText.SetResourceReference(TextBlock.ForegroundProperty, "WpBrandInkBrush");
                headerPanel.Children.Add(new Border
                {
                    Style = (Style)FindResource("BadgeStyle"),
                    Margin = new Thickness(8, 0, 0, 0),
                    Padding = new Thickness(8, 2, 8, 2),
                    Child = activeText
                });
            }

            var contentStack = new StackPanel { Margin = new Thickness(4, 8, 0, 4) };
            var installedWrap = new WrapPanel();
            foreach (var item in items.Where(x => x.Installed))
            {
                var radio = new RadioButton
                {
                    Style = (Style)FindResource("ChipRadioStyle"),
                    GroupName = "PrimarySchema",
                    Content = item.Name,
                    ToolTip = string.IsNullOrWhiteSpace(item.Note) ? item.Id : item.Note,
                    Tag = item.Id,
                    IsChecked = item.Id == primary
                };
                radio.Checked += (s, ev) =>
                {
                    if (s is RadioButton { Tag: string id }) _selectedPrimarySchema = id;
                    RimeControl_Changed(s, ev);
                };
                _schemaRadios.Add(radio);
                installedWrap.Children.Add(radio);
            }
            if (installedWrap.Children.Count > 0)
                contentStack.Children.Add(installedWrap);

            // 可下载的方案（来自 schemas.json，已过滤触屏专用）
            var pendingDownloads = items.Where(x => !x.Installed && x.Downloadable && x.CatalogEntry != null).ToList();
            foreach (var item in pendingDownloads)
            {
                var row = new Grid { Margin = new Thickness(0, 4, 0, 4) };
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

                var info = new StackPanel { Margin = new Thickness(0, 0, 10, 0), VerticalAlignment = VerticalAlignment.Center };
                var sizeText = item.TotalSizeBytes > 0 ? $" · {item.TotalSizeBytes / 1024d / 1024d:F1} MB" : "";
                var licText = string.IsNullOrWhiteSpace(item.License) ? "" : $" · {item.License}";
                info.Children.Add(new TextBlock { Text = item.Name, FontSize = 13, FontWeight = FontWeights.SemiBold });
                info.Children.Add(new TextBlock
                {
                    Text = $"{item.Note}{sizeText}{licText}".Trim(' ', '·'),
                    Style = (Style)FindResource("HintTextStyle"),
                    FontSize = 11.5
                });

                var dlBtn = new Button
                {
                    Style = (Style)FindResource("GhostButtonStyle"),
                    Content = "下载安装",
                    MinHeight = 30,
                    Padding = new Thickness(12, 0, 12, 0),
                    FontSize = 12,
                    VerticalAlignment = VerticalAlignment.Center
                };
                var entry = item.CatalogEntry!;
                dlBtn.Click += async (_, _) => await DownloadCatalogSchemaAsync(entry);

                Grid.SetColumn(info, 0);
                Grid.SetColumn(dlBtn, 1);
                row.Children.Add(info);
                row.Children.Add(dlBtn);
                contentStack.Children.Add(row);
            }

            if (items.Count == 0)
            {
                contentStack.Children.Add(new TextBlock
                {
                    Text = cat == SchemaCategory.CustomImported
                        ? "暂未导入自定义方案，可点击下方「导入方案…」添加 .zip 或 .schema.yaml。"
                        : "当前暂无可下载或已安装的方案。",
                    Style = (Style)FindResource("HintTextStyle"),
                    FontSize = 12
                });
            }

            var expander = new Expander
            {
                Header = headerPanel,
                Content = contentStack,
                IsExpanded = containsActive,
                Margin = new Thickness(0, 2, 0, 6)
            };
            SchemaCategoriesPanel.Children.Add(expander);
        }
    }

    private async Task DownloadCatalogSchemaAsync(SchemaCatalogService.CatalogSchemaEntry entry)
    {
        await RunExclusiveAsync(async () =>
        {
            try
            {
                var prog = new Progress<string>(msg => SetStatus(msg, isBusy: true, progressPercent: -1));
                await SchemaCatalogService.DownloadAndInstallAsync(entry, progress: prog);
                SetStatus($"正在部署方案「{entry.Name}」…", isBusy: true, progressPercent: -1);
                await RimeProcessService.DeployOrThrowAsync();
                BuildSchemaChoices(_selectedPrimarySchema);
                SetStatus($"已安装方案「{entry.Name}」", detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast($"已安装「{entry.Name}」");
            }
            catch (Exception ex)
            {
                SetStatus($"安装方案失败：{ex.Message}", isError: true);
                ShowToast("安装方案失败，已自动回滚", isError: true);
            }
        });
    }

    internal List<string> CurrentEnabledSchemas()
    {
        var enabled = RimeConfigService.LoadEnabledSchemas();
        return enabled.Count > 0 ? enabled : RimeConfigService.SchemaList(_rimePrefs);
    }

    private void RefreshImportedPacksRow()
    {
        var packs = SchemaPackService.ListImportedPacks();
        SetRowAvailable(ImportedPacksRow, packs.Count > 0);
        if (packs.Count > 0)
        {
            var enabledSet = new HashSet<string>(CurrentEnabledSchemas(), StringComparer.OrdinalIgnoreCase);
            var enabledCount = packs.Sum(p => p.Schemas.Count(s => enabledSet.Contains(s)));
            var names = string.Join("、", packs.Take(3).Select(p => p.Name));
            if (packs.Count > 3) names += " 等";
            ImportedPacksRow.Hint = enabledCount > 0
                ? $"共 {packs.Count} 个方案包（{names}），当前已启用 {enabledCount} 套方案。"
                : $"共 {packs.Count} 个方案包（{names}），当前未启用，可随时多选启用或安全整包移除。";
        }
        UpdateRowSeparators();
    }

    private void SyncSchemaStateFromDisk()
    {
        var enabled = RimeConfigService.LoadEnabledSchemas();
        if (enabled.Count > 0)
            RimeConfigService.ApplySchemaListToPrefs(enabled, _rimePrefs);

        _isBindingUi = true;
        try
        {
            _selectedPrimarySchema = _rimePrefs.PrimarySchema;
            KeepBothSchemasCheck.IsChecked = _rimePrefs.KeepBothSchemas;
            BuildSchemaChoices(_rimePrefs.PrimarySchema);
            RefreshImportedPacksRow();
        }
        finally
        {
            _isBindingUi = false;
        }
    }

    private async Task FlushPendingRimeChangesAsync()
    {
        if (!_rimePending) return;
        _rimeApplyTimer.Stop();
        await ApplyRimeNowAsync();
    }

    private async void ManageSchemaPacks_Click(object sender, RoutedEventArgs e)
    {
        await FlushPendingRimeChangesAsync();
        new SchemaPackManagerWindow(this) { Owner = this }.ShowDialog();
        SyncSchemaStateFromDisk();
    }

    internal async Task<string?> ApplyPackSchemaSelectionAsync(
        SchemaPackService.ImportedPack pack,
        HashSet<string> chosen)
    {
        await FlushPendingRimeChangesAsync();
        string? error = null;
        var ran = await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus($"正在更新「{pack.Name}」的启用方案…", isBusy: true, progressPercent: -1);
                var outcome = SchemaPackService.UpdatePackEnabledSchemas(
                    pack,
                    chosen,
                    fallbackCurrentEnabled: RimeConfigService.SchemaList(_rimePrefs));
                if (!outcome.Ok)
                {
                    error = outcome.Error;
                    SetStatus(error ?? "更新方案失败", isError: true);
                    return;
                }

                await RimeProcessService.DeployOrThrowAsync();
                SyncSchemaStateFromDisk();
                var summary = chosen.Count > 0
                    ? $"已启用「{pack.Name}」中的 {chosen.Count} 套方案"
                    : $"已停用「{pack.Name}」中的全部方案";
                SetStatus(summary, detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast(summary);
            }
            catch (Exception ex)
            {
                error = ex.Message;
                SetStatus($"更新方案失败：{ex.Message}", isError: true);
                ShowToast("更新方案失败", isError: true);
            }
        });
        return ran ? error : "其他任务正在进行，请稍后重试";
    }

    internal Task<string?> DisablePackSchemasAsync(SchemaPackService.ImportedPack pack) =>
        ApplyPackSchemaSelectionAsync(pack, new HashSet<string>(StringComparer.OrdinalIgnoreCase));

    internal async Task<SchemaPackService.PackRemovalOutcome?> RemoveImportedPackAsync(string packId)
    {
        await FlushPendingRimeChangesAsync();
        SchemaPackService.PackRemovalOutcome? outcome = null;
        var ran = await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在安全移除方案包…", isBusy: true, progressPercent: -1);
                var currentEnabled = CurrentEnabledSchemas();
                outcome = await Task.Run(() => SchemaPackService.RemoveImportedPack(
                    packId,
                    currentEnabledOverride: currentEnabled));

                if (!outcome.Ok)
                {
                    SetStatus(outcome.Error ?? "移除方案包失败", isError: true);
                    ShowToast("移除失败，已回滚", isError: true);
                    return;
                }

                await RimeProcessService.DeployOrThrowAsync();
                SyncSchemaStateFromDisk();
                var msg = $"已移除「{outcome.RemovedPackName}」（删 {outcome.DeletedFiles} / 还原 {outcome.RestoredFiles} / 留 {outcome.KeptFiles}）";
                SetStatus(msg, detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast($"已移除「{outcome.RemovedPackName}」");
            }
            catch (Exception ex)
            {
                outcome = new SchemaPackService.PackRemovalOutcome("", [], Error: ex.Message);
                SetStatus($"移除方案包失败：{ex.Message}", isError: true);
                ShowToast("移除方案包失败", isError: true);
            }
        });
        return ran ? outcome : null;
    }

    private async void ImportSchema_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "导入自定义输入方案",
            Filter = "Rime 方案包或配置 (*.zip;*.yaml)|*.zip;*.yaml|所有文件 (*.*)|*.*"
        };
        if (dlg.ShowDialog(this) != true) return;

        await FlushPendingRimeChangesAsync();

        SchemaPackService.ImportPackResult? imported = null;
        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在导入方案文件…", isBusy: true, progressPercent: -1);
                imported = await Task.Run(() => SchemaPackService.ImportFromFile(dlg.FileName));
            }
            catch (Exception ex)
            {
                SetStatus($"导入方案失败：{ex.Message}", isError: true);
                ShowToast("导入失败", isError: true);
            }
        });
        if (imported == null) return;

        var currentEnabled = CurrentEnabledSchemas();
        var selectable = SchemaPackService.SelectableSchemasForDesktop(imported.Schemas, currentEnabled);
        HashSet<string>? chosen = null;
        if (selectable.Count > 0)
        {
            var initial = SchemaPackService.InitialSelectionAfterImport(selectable, currentEnabled, imported.DefaultSchema, imported.Reimport);
            chosen = SchemaPackPickWindow.Pick(
                this,
                imported.Pack,
                selectable,
                initial,
                imported.DefaultSchema,
                isAfterImport: true);
        }

        if (chosen != null)
        {
            var err = await ApplyPackSchemaSelectionAsync(imported.Pack, chosen);
            if (err != null)
                MessageBox.Show(this, $"方案文件已导入，但未能更新启用列表：{err}", "导入提示", MessageBoxButton.OK, MessageBoxImage.Warning);
            return;
        }

        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在部署已导入方案…", isBusy: true, progressPercent: -1);
                await RimeProcessService.DeployOrThrowAsync();
                SyncSchemaStateFromDisk();
                SetStatus($"已导入「{imported.Pack.Name}」（{imported.FileCount} 个文件，未改动当前启用方案）",
                    detail: string.Join("、", imported.Schemas));
                ShowToast($"已导入「{imported.Pack.Name}」");
            }
            catch (Exception ex)
            {
                SyncSchemaStateFromDisk();
                SetStatus($"部署失败：{ex.Message}", isError: true);
                ShowToast("部署失败", isError: true);
            }
        });
    }

    private RimePreferences CollectRimePrefsFromUi() => new()
    {
        PrimarySchema = _schemaRadios.FirstOrDefault(r => r.IsChecked == true)?.Tag as string ?? _selectedPrimarySchema,
        ExtraSchemas = _rimePrefs.ExtraSchemas,
        KeepBothSchemas = KeepBothSchemasCheck.IsChecked == true,
        PageSize = PageSize9Radio.IsChecked == true ? 9 : (PageSize7Radio.IsChecked == true ? 7 : 5),
        FuzzyZZh = FuzzyZZhCheck.IsChecked == true,
        FuzzyCCh = FuzzyCChCheck.IsChecked == true,
        FuzzySSh = FuzzySShCheck.IsChecked == true,
        FuzzyNL = FuzzyNLCheck.IsChecked == true,
        FuzzyFH = FuzzyFHCheck.IsChecked == true,
        FuzzyRL = FuzzyRLCheck.IsChecked == true,
        FuzzyAnAng = FuzzyAnAngCheck.IsChecked == true,
        FuzzyEnEng = FuzzyEnEngCheck.IsChecked == true,
        FuzzyInIng = FuzzyInIngCheck.IsChecked == true,
        FuzzyIanIang = FuzzyIanIangCheck.IsChecked == true,
        FuzzyUanUang = FuzzyUanUangCheck.IsChecked == true,
        FuzzyPreferOriginal = FuzzyPreferOriginalCheck.IsChecked == true,
        KeepRawFlypyPreedit = KeepRawFlypyCheck.IsChecked == true,
        ShiftLeftSwitch = ShiftLeftRadio.IsChecked == true || ShiftBothRadio.IsChecked == true,
        ShiftRightSwitch = ShiftRightRadio.IsChecked == true || ShiftBothRadio.IsChecked == true,
        ShiftComposing = ShiftTextRadio.IsChecked == true ? "commit_text" : ShiftClearRadio.IsChecked == true ? "clear" : "commit_code",
        TabPageFlip = TabPageFlipCheck.IsChecked == true,
        MinusEqualPageFlip = MinusEqualPageCheck.IsChecked == true,
        CommaPeriodPageFlip = CommaPeriodPageCheck.IsChecked == true,
        BracketPageFlip = BracketPageCheck.IsChecked == true,
        ExpandCandidates = ExpandCandidatesCheck.IsChecked == true,
        ArrowsSelectHorizontally = ArrowsVerticalRadio.IsChecked != true,
        SemicolonQuoteSelect = SemicolonSelectCheck.IsChecked == true,
        KeepHighlightOnBack = KeepHighlightCheck.IsChecked == true,
        // 快捷键页录好就写进 _rimePrefs 了
        ForgetKey = _rimePrefs.ForgetKey,
        AsciiModeKey = _rimePrefs.AsciiModeKey,
        AsciiPunctKey = _rimePrefs.AsciiPunctKey,
        TraditionalKey = _rimePrefs.TraditionalKey,
        FullShapeKey = _rimePrefs.FullShapeKey,
        EmojiKey = _rimePrefs.EmojiKey,
        MenuKey = _rimePrefs.MenuKey,
        GrammarEnabled = GrammarEnabledCheck.IsChecked == true,
        EnableCorrection = EnableCorrectionCheck.IsChecked == true,
        AsciiAutoSpace = AsciiAutoSpaceCheck.IsChecked == true,
        AsciiPunctDefault = AsciiPunctDefaultCheck.IsChecked == true
    };

    /// <summary>不用 Shift 切换时，「打到一半按 Shift」就没有意义，收起来</summary>
    private void UpdateShiftRow() =>
        ShiftComposingRow.Visibility = ShiftOffRadio.IsChecked == true ? Visibility.Collapsed : Visibility.Visible;

    private void ShiftSwitch_Changed(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        UpdateShiftRow();
        RimeControl_Changed(sender, e);
    }

    private void RimeControl_Changed(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        if (ReferenceEquals(sender, GrammarEnabledCheck) &&
            GrammarEnabledCheck.IsChecked == true &&
            !GrammarModelService.IsLocalModelValid())
        {
            _isBindingUi = true;
            try { GrammarEnabledCheck.IsChecked = false; }
            finally { _isBindingUi = false; }
            SetStatus("尚未安装语法模型，请先在「词库与联想」页下载（下载后会自动启用）");
            ShowToast("请先下载语法模型", isError: false);
            return;
        }
        ExpandCandidatesRow.IsEnabled = ArrowsVerticalRadio.IsChecked != true; // 按 ↓ 展开只在左右键选词时有
        UpdateSkinPreview(); // 候选个数会影响预览
        _rimePending = true;
        _rimeApplyTimer.Stop();
        _rimeApplyTimer.Start();
        SetStatus("有改动，马上保存…", isBusy: true);
    }

    private int _lastDeployCode;

    private async Task ApplyRimeNowAsync()
    {
        if (!_rimePending) return;
        var ran = await RunExclusiveAsync(async () =>
        {
            _rimePending = false;
            try
            {
                ShowToast("已保存，正在部署…", sticky: true);
                SetStatus("正在部署输入方案…", isBusy: true, progressPercent: -1);
                _rimePrefs = CollectRimePrefsFromUi();
                RimeConfigService.ApplyPreferences(_rimePrefs);
                var code = _lastDeployCode = await RimeProcessService.DeployAsync();
                SetStatus(code == 0 ? "已生效" : $"已保存，部署返回码 {code}", isError: code != 0, detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast(code == 0 ? "已生效" : $"部署返回码 {code}", isError: code != 0);
            }
            catch (Exception ex)
            {
                SetStatus($"保存失败：{ex.Message}", isError: true);
                ShowToast("保存失败", isError: true);
            }
        });
        // 有别的任务占着：稍后再试，不丢改动
        if (!ran) { _rimePending = true; _rimeApplyTimer.Interval = TimeSpan.FromMilliseconds(1500); _rimeApplyTimer.Start(); }
        else _rimeApplyTimer.Interval = TimeSpan.FromMilliseconds(900);
    }

    private void ReloadState_Click(object sender, RoutedEventArgs e)
    {
        LoadAllStateIntoUi();
        ShowToast("已重新读取");
        SetStatus("已从磁盘重新读取设置");
    }

    private void AppOptionCheck_Changed(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        _settings.AutoSyncDaily = DailyAutoSyncCheck.IsChecked == true;
        _settings.AutoCheckUpdate = AutoCheckUpdateCheck.IsChecked == true;
        AppSettingsService.Save(_settings);
        ShowToast("已保存");
    }

    private void ShowTrayIconCheck_Click(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        _settings.ShowTrayIcon = ShowTrayIconCheck.IsChecked == true;
        AppSettingsService.Save(_settings);
        (System.Windows.Application.Current as App)?.ApplyTrayIconVisible(_settings.ShowTrayIcon);
        ShowToast("已保存");
    }

    private void ExitApp_Click(object sender, RoutedEventArgs e) =>
        (System.Windows.Application.Current as App)?.ExitApplication();

    private bool _imeIconChanged;

    /// <summary>和皮肤走同一条排队保存：部署途中再点也算数，不会弹回去</summary>
    private void ImeIconSetting_Click(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        if (ReferenceEquals(sender, ShowTaskbarImeIconCheck))
        {
            _settings.ShowTaskbarImeIcon = ShowTaskbarImeIconCheck.IsChecked == true;
            _imeIconChanged = true;
        }
        else
        {
            _settings.ShowAsciiSwitchTip = ShowAsciiSwitchTipCheck.IsChecked == true;
        }
        AppSettingsService.Save(_settings);
        ScheduleSkinApply();
    }

    #endregion

    #region 外观与皮肤（自动保存）

    private UiThemeMode SelectedUiModeFromRadios()
    {
        if (UiLightRadio.IsChecked == true) return UiThemeMode.Light;
        if (UiDarkRadio.IsChecked == true) return UiThemeMode.Dark;
        return UiThemeMode.Auto;
    }

    private ThemePresetKind SelectedSkinFromRadios()
    {
        foreach (var child in SkinCardsPanel.Children)
            if (child is RadioButton { IsChecked: true, Tag: ThemePresetKind kind }) return kind;
        return _settings.WeaselTheme; // 正用着导入的皮肤：记住原来选的内置皮肤
    }

    private PreeditPosition SelectedPreeditPositionFromRadios()
    {
        if (PreeditInlineRadio.IsChecked == true) return PreeditPosition.Inline;
        if (PreeditCandidateRadio.IsChecked == true) return PreeditPosition.CandidateWindow;
        return PreeditPosition.FollowSkin;
    }

    private void BindPreeditPosition()
    {
        var prev = _isBindingUi;
        _isBindingUi = true;
        try
        {
            var mode = SkinStyle.NormalizePreeditPosition(_settings.PreeditPosition);
            PreeditFollowSkinRadio.IsChecked = mode == PreeditPosition.FollowSkin;
            PreeditInlineRadio.IsChecked = mode == PreeditPosition.Inline;
            PreeditCandidateRadio.IsChecked = mode == PreeditPosition.CandidateWindow;
        }
        finally { _isBindingUi = prev; }
    }

    private void PreeditPosition_Changed(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        var next = SelectedPreeditPositionFromRadios();
        if (next == _settings.PreeditPosition) return;
        _settings.PreeditPosition = next;
        UpdateSkinPreview();
        ScheduleSkinApply();
    }

    /// <summary>字号、圆角、间距三个选项显示当前皮肤实际用的值</summary>
    private void BindSkinSizes()
    {
        var prev = _isBindingUi;
        _isBindingUi = true;
        try
        {
            var skin = SkinStyle.Active(_settings);
            _fontPoint = Math.Clamp(SkinStyle.FontPoint(_settings, skin), SkinStyle.FontMin(skin), SkinStyle.FontMax(skin));
            FontValueText.Text = $"{_fontPoint} pt";
            CornerSlider.Maximum = SkinStyle.CornerMax(skin);
            CornerSlider.Value = Math.Clamp(SkinStyle.Corner(_settings, skin), 0, SkinStyle.CornerMax(skin));
            CornerValueText.Text = $"{(int)CornerSlider.Value} px";
            var density = SkinStyle.Density(_settings, skin);
            DensityFollowRadio.Visibility = SkinStyle.OwnsSpacing(skin) ? Visibility.Visible : Visibility.Collapsed;
            DensityFollowRadio.IsChecked = density == null;
            DensityCompactRadio.IsChecked = density == LayoutDensity.Compact;
            DensityStandardRadio.IsChecked = density == LayoutDensity.Standard;
            ResetSkinSizesBtn.Visibility = SkinStyle.Changed(skin) ? Visibility.Visible : Visibility.Collapsed;
        }
        finally { _isBindingUi = prev; }
    }

    private void StoreSkinSizes()
    {
        var skin = SkinStyle.Active(_settings);
        SkinStyle.Store(_settings, skin, _fontPoint, (int)CornerSlider.Value,
            DensityFollowRadio.IsChecked == true ? null : DensityStandardRadio.IsChecked == true ? LayoutDensity.Standard : LayoutDensity.Compact);
        ResetSkinSizesBtn.Visibility = SkinStyle.Changed(skin) ? Visibility.Visible : Visibility.Collapsed;
    }

    private void SkinCard_Checked(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        _settings.SkinId = (sender as FrameworkElement)?.Tag as string;
        _settings.WeaselTheme = SelectedSkinFromRadios();
        SkinSwitched();
    }

    private void SkinSwitched()
    {
        BindSkinSizes();
        UpdateSkinPreview();
        RefreshSkinFontNote();
        ScheduleSkinApply();
    }

    private void ResetSkinSizes_Click(object sender, RoutedEventArgs e)
    {
        if (SkinStyle.Active(_settings) is not { } skin) return;
        skin.FontPoint = null;
        skin.CornerRadius = null;
        skin.Density = null;
        SkinSwitched();
    }

    private HashSet<string>? _installedFonts;

    // ---- 候选字体 ----

    /// <summary>下拉框里的一行；Name 空 = 跟随皮肤</summary>
    internal sealed record FontItem(string? Name, string Label, string Note, FontFamily Face)
    {
        public override string ToString() => Label; // 读屏软件念的
    }

    private static readonly FontFamily UiFace = new("Microsoft YaHei UI, Segoe UI");
    private List<FontFiles.Choice> _fontChoices = [];
    private bool _fontsLoaded, _fontPicked;

    /// <summary>按读到的字体重新列一遍；还没读完，或者选的那个已经不在了，也要显示出来</summary>
    private void FillFontCombo()
    {
        var picked = SkinStyle.PickedFont(_settings);
        var items = new List<FontItem> { new(null, "跟随皮肤", "", UiFace) };
        items.AddRange(_fontChoices.Select(c => new FontItem(c.Name, c.Label,
            c.Chinese switch { FontFiles.ChineseSupport.Full => "", FontFiles.ChineseSupport.Partial => "中文不全", _ => "不含中文" },
            new FontFamily($"{c.Name}, Microsoft YaHei UI"))));
        if (picked != null && !items.Any(i => string.Equals(i.Name, picked, StringComparison.OrdinalIgnoreCase)))
            items.Insert(1, new FontItem(picked, picked, _fontsLoaded ? "没装" : "", UiFace));

        var prev = _isBindingUi;
        _isBindingUi = true;
        try
        {
            CandFontCombo.ItemsSource = items;
            CandFontCombo.SelectedItem = items.First(i => string.Equals(i.Name, picked, StringComparison.OrdinalIgnoreCase));
        }
        finally { _isBindingUi = prev; }
    }

    private async Task LoadFontChoicesAsync()
    {
        var fresh = await Task.Run(FontFiles.Choices);
        if (fresh.Count == 0 || (_fontsLoaded && fresh.SequenceEqual(_fontChoices))) return;
        _fontChoices = fresh;
        _fontsLoaded = true;
        FillFontCombo();
    }

    /// <summary>每次点开都重新看一眼，刚装的字体不用重开控制中心就能选</summary>
    private void CandFontCombo_DropDownOpened(object? sender, EventArgs e) => _ = LoadFontChoicesAsync();

    private void CandFontCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded || CandFontCombo.SelectedItem is not FontItem item) return;
        if (string.Equals(item.Name, SkinStyle.PickedFont(_settings), StringComparison.OrdinalIgnoreCase)) return;
        _settings.CandidateFont = item.Name;
        _fontPicked = true;
        UpdateSkinPreview();
        RefreshSkinFontNote();
        ScheduleSkinApply();
    }

    /// <summary>当前皮肤缺字体时说清楚缺哪个</summary>
    private async void RefreshSkinFontNote()
    {
        if (SkinStyle.Active(_settings) is not { } skin) { SkinFontNote.Visibility = Visibility.Collapsed; return; }
        if (SkinStyle.PickedFont(_settings) != null)
        {
            // 皮肤的字体没用上，说清楚去哪里改回来
            SkinFontNoteText.Text = "已指定候选字体。如需使用皮肤字体，请将「候选字体」设为「跟随皮肤」。";
            SkinFontNote.Visibility = SkinImport.FontKeys.Any(skin.Style.ContainsKey) ? Visibility.Visible : Visibility.Collapsed;
            return;
        }
        _installedFonts ??= await Task.Run(FontFiles.InstalledFamilies);
        if (SkinStyle.Active(_settings) != skin || SkinStyle.PickedFont(_settings) != null) return;
        var missing = _installedFonts.Count == 0 ? [] : SkinStyle.MissingFonts(skin, _installedFonts);
        SkinFontNoteText.Text = $"缺少字体：{string.Join("、", missing)}。现在用微软雅黑代替，装上字体后重新打开控制中心就会用上。";
        SkinFontNote.Visibility = missing.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private async void ImportSkin_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "导入候选窗皮肤",
            Filter = "小狼毫皮肤 (*.zip;*.yaml)|*.zip;*.yaml;*.yml|所有文件 (*.*)|*.*"
        };
        if (dlg.ShowDialog(this) != true) return;
        await ImportSkinAsync(dlg.FileName, SkinFontWindow.Ask);
    }

    internal async Task ImportSkinAsync(string path, Func<Window, string, string, double, bool> askFonts)
    {
        var imported = false;
        var fontError = "";
        var ran = await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在读皮肤…", isBusy: true, progressPercent: -1);
                if ((_settings.Skins?.Count ?? 0) >= SkinImport.MaxSkins)
                    throw new SkinFormatException($"最多保留 {SkinImport.MaxSkins} 个导入皮肤，请先删除部分皮肤。");
                var (result, installed) = await Task.Run(() =>
                {
                    var baseFile = Paths.FindEngineDir() is { } dir ? System.IO.Path.Combine(dir, "data", "weasel.yaml") : null;
                    return (SkinImport.Load(path, baseFile != null && System.IO.File.Exists(baseFile) ? System.IO.File.ReadAllText(baseFile) : null), FontFiles.InstalledFamilies());
                });
                _installedFonts = installed;
                var missing = installed.Count == 0 ? [] : SkinStyle.MissingFonts(result.Skin, installed);
                var fonts = SkinStyle.FontsToInstall(result.Skin, result.Fonts, missing);
                if (fonts.Count > 0 && askFonts(this, string.Join("、", missing), string.Join("、", fonts.Select(f => f.Info.FullName)), fonts.Sum(f => f.Size) / 1048576.0))
                {
                    SetStatus("正在安装字体…", isBusy: true, progressPercent: -1);
                    try
                    {
                        _installedFonts = await Task.Run(() =>
                        {
                            foreach (var f in fonts)
                                FontFiles.InstallForCurrentUser(SkinImport.ReadPackedFont(path, f) ?? throw new System.IO.InvalidDataException("压缩包里的字体读不出来。"), f.Info);
                            FontFiles.NotifyFontsChanged();
                            return FontFiles.InstalledFamilies();
                        });
                        await RimeProcessService.StopEngineAsync(); // 重新启动后候选窗才认得新字体
                    }
                    catch (Exception ex) { fontError = ex.Message; }
                }

                // 同一个皮肤再导入一次就是更新，不多出一张卡片
                _settings.Skins ??= [];
                var old = _settings.Skins.FindIndex(k => k.Name == result.Skin.Name && k.Author == result.Skin.Author);
                if (old >= 0) { result.Skin.Id = _settings.Skins[old].Id; _settings.Skins[old] = result.Skin; }
                else _settings.Skins.Add(result.Skin);
                _settings.SkinId = result.Skin.Id;
                AppSettingsService.Save(_settings);
                imported = true;
            }
            catch (Exception ex)
            {
                SetStatus("皮肤导入失败", isError: true);
                MessageBox.Show(this, ex is SkinFormatException ? ex.Message : "读这个文件时出了问题：" + ex.Message, "导入皮肤", MessageBoxButton.OK, MessageBoxImage.Warning);
            }
        });
        if (!ran) { ShowToast("其他任务正在进行，请稍后导入"); return; }
        if (!imported) return;
        BuildSkinCards();
        SkinSwitched();
        await RefreshSkinListRowAsync();
        if (fontError.Length > 0)
            MessageBox.Show(this, "皮肤已导入，字体安装失败，暂用微软雅黑。\n" + fontError, "导入皮肤", MessageBoxButton.OK, MessageBoxImage.Information);
    }

    // ---- 已导入的皮肤 ----

    internal AppSettings CurrentSettings => _settings;

    private void SkinList_Click(object sender, RoutedEventArgs e) => new SkinListWindow(this) { Owner = this }.ShowDialog();

    /// <summary>有导入的皮肤，或者还留着以前装的字体，才显示这一行</summary>
    private async Task RefreshSkinListRowAsync()
    {
        var own = await Task.Run(FontFiles.InstalledByUs);
        var count = _settings.Skins?.Count ?? 0;
        SetRowAvailable(SkinListRow, count > 0 || own.Count > 0);
        var size = SkinListWindow.Megabytes(own);
        SkinListRow.Hint = count == 0 ? $"已无导入皮肤，仍有残留字体（{size}）。"
            : own.Count == 0 ? $"{count} 个。" : $"{count} 个，装的字体占 {size}。";
    }

    /// <summary>删掉皮肤和它装的字体；skin 是 null 时只删没有皮肤在用的字体。返回要告诉用户的话，null = 现在忙，没有删</summary>
    internal async Task<string?> RemoveSkinAsync(ImportedSkin? skin, Func<Task>? stopEngine = null)
    {
        bool restyle = false, fontsGone = false;
        var note = "已删除";
        var ran = await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在删除…", isBusy: true, progressPercent: -1);
                var plan = SkinStyle.PlanRemoval(_settings, skin, await Task.Run(FontFiles.InstalledByUs));
                if (skin != null)
                {
                    _settings.Skins?.RemoveAll(k => k.Id == skin.Id);
                    if (_settings.SkinId == skin.Id) { _settings.SkinId = null; restyle = true; }
                }
                if (plan.ResetsPicked) { _settings.CandidateFont = null; restyle = true; }
                AppSettingsService.Save(_settings);

                if (plan.Delete.Count > 0)
                {
                    fontsGone = true;
                    if (await Task.Run(() => FontFiles.Uninstall(plan.Delete)) > 0)
                    {
                        // 多半是候选窗正用着：停一下引擎让它放开，下面会再开
                        await (stopEngine ?? RimeProcessService.StopEngineAsync)();
                        var left = await Task.Run(FontFiles.DeleteLeftovers);
                        if (!restyle) await RimeProcessService.EnsureEngineRunningAsync();
                        if (left > 0) note = "已删除。有字体文件还被占着，下次启动 Ifboard 时会自动删掉";
                    }
                }
                SetStatus("已删除", detail: DateTime.Now.ToString("HH:mm:ss"));
            }
            catch (Exception ex)
            {
                note = "未完全删除：" + ex.Message;
                SetStatus(note, isError: true);
            }
        });
        if (!ran) return null;
        BuildSkinCards();
        if (fontsGone)
        {
            _installedFonts = null;
            await LoadFontChoicesAsync();
        }
        FillFontCombo();
        await RefreshSkinListRowAsync();
        if (restyle) SkinSwitched();
        return note;
    }

    private void UiModeRadio_Checked(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        _settings.UiMode = SelectedUiModeFromRadios();
        WarmPaperPalette.ApplyToResources(System.Windows.Application.Current.Resources, _settings);
        ApplyNativeTitleBarTheme();
        AppSettingsService.Save(_settings);
        BuildSkinCards();
        BuildAccentPicker();
        ShowToast("已保存");
    }

    private void ApplyNativeTitleBarTheme() => TitleBarTheme.ApplyAll(_settings.UiMode);

    private void ScheduleSkinApply()
    {
        _skinPending = true;
        _skinApplyTimer.Stop();
        _skinApplyTimer.Start();
        SetStatus("有改动，马上保存…", isBusy: true);
    }

    private void SkinControl_Changed(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        StoreSkinSizes();
        UpdateSkinPreview();
        ScheduleSkinApply();
    }

    private void SkinSlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (!IsLoaded) return;
        CornerValueText.Text = $"{(int)CornerSlider.Value} px";
        if (_isBindingUi) return;
        StoreSkinSizes();
        UpdateSkinPreview();
        ScheduleSkinApply();
    }

    private void FontStep_Click(object sender, RoutedEventArgs e)
    {
        var skin = SkinStyle.Active(_settings);
        var next = Math.Clamp(_fontPoint + (ReferenceEquals(sender, FontPlusBtn) ? 1 : -1), SkinStyle.FontMin(skin), SkinStyle.FontMax(skin));
        if (next == _fontPoint) return;
        _fontPoint = next;
        FontValueText.Text = $"{_fontPoint} pt";
        StoreSkinSizes();
        UpdateSkinPreview();
        ScheduleSkinApply();
    }

    private async Task ApplySkinNowAsync()
    {
        if (!_skinPending) return;
        var ran = await RunExclusiveAsync(async () =>
        {
            _skinPending = false;
            try
            {
                ShowToast("已保存，正在部署…", sticky: true);
                SetStatus("正在部署…", isBusy: true, progressPercent: -1);
                _settings.WeaselTheme = SelectedSkinFromRadios();
                _settings.PreeditPosition = SelectedPreeditPositionFromRadios();
                StoreSkinSizes();
                _settings.AutoFollowSystemAccentTray = AutoAccentTrayCheck.IsChecked == true;
                _settings.DisableAppForcedAscii = DisableForcedAsciiCheck.IsChecked == true;

                AppSettingsService.Save(_settings);
                if (_imeIconChanged)
                {
                    _imeIconChanged = false;
                    var show = _settings.ShowTaskbarImeIcon;
                    await Task.Run(() => RimeProcessService.ApplyTaskbarImeIconState(show));
                }
                WeaselSkinService.WriteWeaselCustomYaml(_settings);
                if (_fontPicked)
                {
                    _fontPicked = false;
                    // 引擎启动以后才装的字体，它要重新启动才认得
                    if (RimeProcessService.EngineStartTime() is { } since && FontFiles.ChangedSince(since)) await RimeProcessService.StopEngineAsync();
                }
                var code = await RimeProcessService.DeployAsync();
                SetStatus(code == 0 ? "已生效" : $"已保存，部署返回码 {code}", isError: code != 0, detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast(code == 0 ? "已生效" : $"部署返回码 {code}", isError: code != 0);
            }
            catch (Exception ex)
            {
                SetStatus($"保存失败：{ex.Message}", isError: true);
                ShowToast("保存失败", isError: true);
            }
        });
        if (!ran) { _skinPending = true; _skinApplyTimer.Interval = TimeSpan.FromMilliseconds(1500); _skinApplyTimer.Start(); }
        else _skinApplyTimer.Interval = TimeSpan.FromMilliseconds(700);
    }

    private void AutoStartCheck_Click(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        var on = AutoStartCheck.IsChecked == true;
        if (AppSettingsService.SetAutoStart(on))
        {
            ShowToast(on ? "开机会自动启动" : "开机不再自动启动");
            return;
        }
        AutoStartCheck.IsChecked = AppSettingsService.IsAutoStartEnabled();
        ShowToast("开机启动设置失败，请检查系统权限", isError: true);
    }

    private void RefreshSystemColor_Click(object sender, RoutedEventArgs e)
    {
        BuildSkinCards();
        UpdateSkinPreview();
        if (SkinStyle.Active(_settings) == null && SelectedSkinFromRadios() == ThemePresetKind.SystemAccent)
            ScheduleSkinApply();
        else
            ShowToast("已重新取色");
    }

    private static SolidColorBrush Frozen(Color c)
    {
        var b = new SolidColorBrush(c);
        b.Freeze();
        return b;
    }

    /// <summary>皮肤缩略图</summary>
    internal static Border MiniCandidate(WeaselColorSchemeSpec spec)
    {
        var mini = new Border
        {
            Width = 150,
            CornerRadius = new CornerRadius(7),
            BorderThickness = new Thickness(1),
            Background = Frozen(spec.BackColor),
            BorderBrush = Frozen(spec.BorderColor),
            Padding = new Thickness(8, 6, 8, 7)
        };
        var col = new StackPanel();
        col.Children.Add(new TextBlock { Text = "ni'hao", FontSize = 10.5, Foreground = Frozen(spec.HilitedBackColor), Margin = new Thickness(0, 0, 0, 4) });
        var line = new StackPanel { Orientation = Orientation.Horizontal };
        line.Children.Add(new Border
        {
            CornerRadius = new CornerRadius(5),
            Background = Frozen(spec.HilitedBackColor),
            Padding = new Thickness(6, 1, 6, 2),
            Child = new TextBlock { Text = "1.你好", FontSize = 12, Foreground = Frozen(spec.HilitedTextColor) }
        });
        line.Children.Add(new TextBlock { Text = "2.拟好", FontSize = 12, Margin = new Thickness(7, 1, 0, 0), Foreground = Frozen(spec.TextColor) });
        col.Children.Add(line);
        mini.Child = col;
        return mini;
    }

    /// <summary>皮肤卡片：每张卡片本身就是一个迷你候选窗缩略图</summary>
    private void BuildSkinCards()
    {
        var dark = WarmPaperPalette.IsDarkActive(_settings.UiMode);
        void Fill(RadioButton radio, WeaselColorSchemeSpec spec, string name)
        {
            var card = new StackPanel();
            card.Children.Add(MiniCandidate(spec));
            var label = new TextBlock { Text = name, FontSize = 12.5, Margin = new Thickness(2, 8, 0, 0) };
            label.SetResourceReference(TextBlock.ForegroundProperty, "WpTextSecondaryBrush");
            label.MaxWidth = 146;
            label.HorizontalAlignment = HorizontalAlignment.Left;
            label.TextTrimming = TextTrimming.CharacterEllipsis;
            card.Children.Add(label);
            radio.Content = card;
            AutomationProperties_SetName(radio, name);
        }

        var active = SkinStyle.Active(_settings);
        void BuiltIn(RadioButton radio, ThemePresetKind kind, string name)
        {
            // 内置卡片用枚举值做 Tag，避免被下面按 string Tag 清理导入皮肤卡片的循环误删
            radio.Tag = kind;
            var (light, darkSpec) = WeaselSkinService.ResolveActiveSchemes(kind);
            Fill(radio, dark ? darkSpec : light, name);
            radio.IsChecked = active == null && _settings.WeaselTheme == kind;
        }

        var prev = _isBindingUi;
        _isBindingUi = true;
        try
        {
            BuiltIn(SkinTerracottaRadio, ThemePresetKind.ClaudeTerracotta, "陶土橙（默认）");
            BuiltIn(SkinSystemAccentRadio, ThemePresetKind.SystemAccent, "跟随 Windows 主体色");
            BuiltIn(SkinAmberRadio, ThemePresetKind.WarmAmber, "暖纸琥珀");
            BuiltIn(SkinMistBlueRadio, ThemePresetKind.MistBlue, "雾蓝");
            BuiltIn(SkinPineGreenRadio, ThemePresetKind.PineGreen, "松针绿");
            BuiltIn(SkinRosePinkRadio, ThemePresetKind.RosePink, "玫粉");
            BuiltIn(SkinGrapePurpleRadio, ThemePresetKind.GrapePurple, "葡萄紫");
            BuiltIn(SkinLakeTealRadio, ThemePresetKind.LakeTeal, "湖水青");
            BuiltIn(SkinGraphiteGrayRadio, ThemePresetKind.GraphiteGray, "石墨灰");
            for (var i = SkinCardsPanel.Children.Count - 1; i >= 0; i--)
                if (SkinCardsPanel.Children[i] is RadioButton { Tag: string }) SkinCardsPanel.Children.RemoveAt(i);
            foreach (var skin in _settings.Skins ?? [])
            {
                var radio = new RadioButton { Style = (Style)FindResource("SkinCardStyle"), GroupName = "SkinPreset", Tag = skin.Id };
                radio.Checked += SkinCard_Checked;
                Fill(radio, SkinPreview.Spec(skin, dark), skin.Name);
                SkinCardsPanel.Children.Add(radio);
                radio.IsChecked = active == skin;
            }
        }
        finally { _isBindingUi = prev; }
    }

    private static void AutomationProperties_SetName(DependencyObject d, string name) =>
        System.Windows.Automation.AutomationProperties.SetName(d, name);

    /// <summary>候选窗预览：拼音位置与候选个数，随字号、圆角、间距、皮肤实时变化（浅色 / 深色并排）</summary>
    private void UpdateSkinPreview()
    {
        var accent = SystemThemeService.GetWindowsAccentColor();
        AccentSwatchDot.Fill = Frozen(accent);
        AccentHexText.Text = $"#{accent.R:X2}{accent.G:X2}{accent.B:X2}";

        var activeSkin = SkinStyle.Active(_settings);
        var inlinePreedit = SkinStyle.ResolveInlinePreedit(_settings, activeSkin);

        if (activeSkin is { } skin)
        {
            var shown = PageSize9Radio.IsChecked == true ? 9 : (PageSize7Radio.IsChecked == true ? 7 : 5);
            CandPreviewHost.Child = BuildSkinPreviewPair(skin, shown, inlinePreedit);
            LookPreviewHost.Child = BuildSkinPreviewPair(skin, shown, inlinePreedit);
            return;
        }

        var kind = SelectedSkinFromRadios();
        var (light, dark) = WeaselSkinService.ResolveActiveSchemes(kind);
        var count = PageSize9Radio.IsChecked == true ? 9 : (PageSize7Radio.IsChecked == true ? 7 : 5);
        var fontPx = Math.Clamp(_fontPoint * 1.18, 12, 22);
        var radius = Math.Clamp((int)CornerSlider.Value, 0, 14);
        var compact = DensityCompactRadio.IsChecked == true;

        CandPreviewHost.Child = BuildPreviewPair(light, dark, count, fontPx, radius, compact, inlinePreedit);
        LookPreviewHost.Child = BuildPreviewPair(light, dark, count, fontPx, radius, compact, inlinePreedit);
        if (SkinStyle.PickedFont(_settings) is not { } font) return;
        foreach (var host in new[] { CandPreviewHost, LookPreviewHost })
            foreach (var window in ((StackPanel)host.Child).Children.OfType<WrapPanel>())
                System.Windows.Documents.TextElement.SetFontFamily(window, new FontFamily($"{font}, {SkinStyle.FallbackFont}"));
    }

    internal static string PreviewHeaderText(bool inlinePreedit) =>
        inlinePreedit ? "候选窗预览 · 浅色 / 深色 · 拼音在输入框内" : "候选窗预览 · 浅色 / 深色 · 拼音在候选窗内";

    private FrameworkElement BuildPreviewPair(WeaselColorSchemeSpec light, WeaselColorSchemeSpec dark, int count, double fontPx, int radius, bool compact, bool inlinePreedit) =>
        PreviewPair(
            BuildCandidateWindow(light, count, fontPx, radius, compact, inlinePreedit),
            BuildCandidateWindow(dark, count, fontPx, radius, compact, inlinePreedit),
            inlinePreedit);

    private FrameworkElement BuildSkinPreviewPair(ImportedSkin skin, int count, bool inlinePreedit) => PreviewPair(
        SkinPreview.Build(_settings, skin, false, SampleCandidates[..count]),
        SkinPreview.Build(_settings, skin, true, SampleCandidates[..count]),
        inlinePreedit);

    private static FrameworkElement PreviewPair(FrameworkElement light, FrameworkElement dark, bool inlinePreedit)
    {
        var root = new StackPanel();
        var head = new TextBlock { Text = PreviewHeaderText(inlinePreedit), FontSize = 12.5, Margin = new Thickness(0, 0, 0, 10) };
        head.SetResourceReference(TextBlock.ForegroundProperty, "WpMutedBrush");
        root.Children.Add(head);
        var wrap = new WrapPanel();
        wrap.Children.Add(light);
        wrap.Children.Add(dark);
        root.Children.Add(wrap);
        return root;
    }

    internal static Border BuildCandidateWindow(WeaselColorSchemeSpec spec, int count, double fontPx, int radius, bool compact, bool inlinePreedit = true)
    {
        var box = new Border
        {
            Background = Frozen(spec.BackColor),
            BorderBrush = Frozen(spec.BorderColor),
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(radius),
            Padding = compact ? new Thickness(10, 6, 10, 7) : new Thickness(13, 9, 13, 10),
            Margin = new Thickness(0, 0, 12, 8),
            HorizontalAlignment = HorizontalAlignment.Left
        };
        var col = new StackPanel();
        if (!inlinePreedit)
        {
            col.Children.Add(new TextBlock
            {
                Text = "shu'ru'fa",
                FontSize = Math.Max(10.5, fontPx - 1.5),
                Foreground = Frozen(spec.HilitedBackColor),
                Margin = new Thickness(0, 0, 0, compact ? 4 : 6)
            });
        }
        var line = new StackPanel { Orientation = Orientation.Horizontal };
        for (var i = 0; i < count; i++)
        {
            var label = new TextBlock { Text = $"{i + 1}.", FontSize = Math.Max(10, fontPx - 2), Margin = new Thickness(0, 0, 3, 0), VerticalAlignment = VerticalAlignment.Center };
            var text = new TextBlock { Text = SampleCandidates[i], FontSize = fontPx, VerticalAlignment = VerticalAlignment.Center };
            var item = new StackPanel { Orientation = Orientation.Horizontal };
            item.Children.Add(label);
            item.Children.Add(text);
            if (i == 0)
            {
                label.Foreground = Frozen(spec.HilitedLabelColor);
                text.Foreground = Frozen(spec.HilitedTextColor);
                line.Children.Add(new Border
                {
                    Background = Frozen(spec.HilitedBackColor),
                    CornerRadius = new CornerRadius(Math.Max(2, radius - 2)),
                    Padding = compact ? new Thickness(6, 1.5, 6, 2) : new Thickness(8, 3, 8, 4),
                    Margin = new Thickness(0, 0, 8, 0),
                    Child = item
                });
            }
            else
            {
                label.Foreground = Frozen(spec.LabelColor);
                text.Foreground = Frozen(spec.TextColor);
                item.Margin = new Thickness(0, 0, 9, 0);
                line.Children.Add(item);
            }
        }
        col.Children.Add(line);
        box.Child = col;
        return box;
    }

    #endregion

    #region 剪贴板总开关与同步

    private void RefreshClipboardFeatureUi()
    {
        var s = AppSettingsService.Load();
        ClipboardFeatureCheck.IsChecked = s.ClipboardFeatureEnabled;
        ClipboardBodyPanel.Visibility = s.ClipboardFeatureEnabled ? Visibility.Visible : Visibility.Collapsed;
        ClipboardSyncSectionOnClipPage.Visibility = s.SyncFeatureEnabled ? Visibility.Visible : Visibility.Collapsed;
        ClipboardPageStatusText.Text = Features.ClipSyncActive(s) ? ShortClipStatus(ClipboardSyncService.Status) : "未开启";
        BindClipMaxFiles(s);
        BindClipPanelSpot(s);
        CheckTagged(ClipPinPlaceHost, ClipPanelLayout.Place(s.ClipPinPlace));
        CheckTagged(ClipPanelSizeHost, ClipPanelLayout.Size(s.ClipPanelSize));
        SetRowAvailable(ClipMaxFilesRow, Features.ClipSyncActive(s));
        UpdateRowSeparators();
    }

    private void ClipboardFeatureCheck_Click(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        var s = AppSettingsService.Load();
        s.ClipboardFeatureEnabled = ClipboardFeatureCheck.IsChecked == true;
        AppSettingsService.Save(s);
        _settings.ClipboardFeatureEnabled = s.ClipboardFeatureEnabled;
        RefreshClipboardFeatureUi();
        RefreshSyncFeatureUi();
        (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
        ShowToast(s.ClipboardFeatureEnabled ? "已开启剪贴板功能" : "已关闭剪贴板功能");
    }

    private void CheckTagged(System.Windows.Controls.Panel host, string tag)
    {
        var wasBinding = _isBindingUi;
        _isBindingUi = true;
        foreach (var r in host.Children.OfType<System.Windows.Controls.RadioButton>()) r.IsChecked = r.Tag as string == tag;
        _isBindingUi = wasBinding;
    }

    private void BindClipPanelSpot(AppSettings s)
    {
        var wasBinding = _isBindingUi;
        _isBindingUi = true;
        if (ClipPanelSpotCombo.Items.Count == 0)
            foreach (var (tag, label) in ClipPanelLayout.Spots)
                ClipPanelSpotCombo.Items.Add(new ComboBoxItem { Content = label, Tag = tag });
        ClipPanelSpotCombo.SelectedIndex = Array.FindIndex(ClipPanelLayout.Spots, x => x.Tag == ClipPanelLayout.Spot(s.ClipPanelSpot));
        _isBindingUi = wasBinding;
    }

    private void ClipPanelSpotCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded || ClipPanelSpotCombo.SelectedItem is not ComboBoxItem { Tag: string tag } item) return;
        var s = AppSettingsService.Load();
        s.ClipPanelSpot = tag;
        AppSettingsService.Save(s);
        _settings.ClipPanelSpot = tag;
        ShowToast("面板弹出位置：" + item.Content);
    }

    private void ClipPinPlace_Changed(object sender, RoutedEventArgs e) =>
        SaveClipPanel(sender, (s, tag) => s.ClipPinPlace = tag, "固定的条目放在");

    private void ClipPanelSize_Changed(object sender, RoutedEventArgs e) =>
        SaveClipPanel(sender, (s, tag) => s.ClipPanelSize = tag, "面板大小：");

    private void SaveClipPanel(object sender, Action<AppSettings, string> set, string toast)
    {
        if (_isBindingUi || !IsLoaded || sender is not System.Windows.Controls.RadioButton { Tag: string tag } radio) return;
        var s = AppSettingsService.Load();
        set(s, tag);
        AppSettingsService.Save(s);
        set(_settings, tag);
        ShowToast(toast + radio.Content);
    }

    private void BindClipMaxFiles(AppSettings s)
    {
        var limit = ClipBatch.Normalize(s.ClipMaxFiles);
        var wasBinding = _isBindingUi;
        _isBindingUi = true;
        ClipMaxFilesCombo.Items.Clear();
        // 设置文件里手动写的数（比如 8）也照样列出来
        foreach (var n in ClipBatch.Choices.Append(limit).Distinct().Order())
        {
            var item = new ComboBoxItem { Content = n == ClipBatch.DefaultLimit ? $"{n} 个（默认）" : $"{n} 个", Tag = n };
            ClipMaxFilesCombo.Items.Add(item);
            if (n == limit) ClipMaxFilesCombo.SelectedItem = item;
        }
        _isBindingUi = wasBinding;
    }

    private void ClipMaxFilesCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded || ClipMaxFilesCombo.SelectedItem is not ComboBoxItem { Tag: int n }) return;
        var s = AppSettingsService.Load();
        s.ClipMaxFiles = n;
        AppSettingsService.Save(s);
        _settings.ClipMaxFiles = n;
        ShowToast($"一次最多同步 {n} 个文件");
    }

    private void OpenClipPanel_Click(object sender, RoutedEventArgs e) =>
        (System.Windows.Application.Current as App)?.ShowClipPanel();

    private void SyncFeatureCheck_Click(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        var s = AppSettingsService.Load();
        s.SyncFeatureEnabled = SyncFeatureCheck.IsChecked == true;
        AppSettingsService.Save(s);
        _settings.SyncFeatureEnabled = s.SyncFeatureEnabled;
        RefreshSyncFeatureUi();
        RefreshClipboardFeatureUi();
        (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
        ShowToast(s.SyncFeatureEnabled ? "已开启同步功能" : "已关闭同步功能（配置已保留）");
    }

    private void UpdateWebDavUrlWarning(string? url, TextBlock warnText)
    {
        var check = SyncPolicy.ValidateWebDavUrl(url);
        if (check.IsPlaintextLanWarning)
        {
            warnText.Text = "提醒：局域网 http:// 地址会以明文传输账号密码，请仅在可信局域网内使用，建议改用 https://。";
            warnText.SetResourceReference(TextBlock.ForegroundProperty, "WpAmberBrush");
            warnText.Visibility = Visibility.Visible;
        }
        else if (!check.IsValid && !string.IsNullOrWhiteSpace(url))
        {
            warnText.Text = check.ErrorMessage ?? "";
            warnText.SetResourceReference(TextBlock.ForegroundProperty, "WpErrorBrush");
            warnText.Visibility = Visibility.Visible;
        }
        else
        {
            warnText.Visibility = Visibility.Collapsed;
        }
    }

    private void SyncProviderRadioFromUrl(string url)
    {
        _isSyncingProvider = true;
        try
        {
            var trimmed = url.Trim().TrimEnd('/');
            if (trimmed.Equals(WebDavConfig.KoofrUrl.TrimEnd('/'), StringComparison.OrdinalIgnoreCase))
                ProviderKoofrRadio.IsChecked = true;
            else if (trimmed.Equals(WebDavConfig.JianguoyunUrl.TrimEnd('/'), StringComparison.OrdinalIgnoreCase))
                ProviderJgyRadio.IsChecked = true;
            else
                ProviderCustomRadio.IsChecked = true;
        }
        finally
        {
            _isSyncingProvider = false;
        }
    }

    private void ProviderRadio_Checked(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || _isSyncingProvider || !IsLoaded) return;
        _isSyncingProvider = true;
        try
        {
            if (ProviderKoofrRadio.IsChecked == true)
                DavUrlBox.Text = WebDavConfig.KoofrUrl;
            else if (ProviderJgyRadio.IsChecked == true)
                DavUrlBox.Text = WebDavConfig.JianguoyunUrl;
        }
        finally
        {
            _isSyncingProvider = false;
        }
        UpdateWebDavUrlWarning(DavUrlBox.Text, DavUrlWarningText);
    }

    private void DavField_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (_isBindingUi || _isSyncingProvider || !IsLoaded) return;
        SyncProviderRadioFromUrl(DavUrlBox.Text);
        UpdateWebDavUrlWarning(DavUrlBox.Text, DavUrlWarningText);
    }

    private void SyncBakProviderRadioFromUrl(string url)
    {
        _isSyncingBakProvider = true;
        try
        {
            var trimmed = url.Trim().TrimEnd('/');
            if (trimmed.Equals(WebDavConfig.KoofrUrl.TrimEnd('/'), StringComparison.OrdinalIgnoreCase))
                BakDavKoofrRadio.IsChecked = true;
            else if (trimmed.Equals(WebDavConfig.JianguoyunUrl.TrimEnd('/'), StringComparison.OrdinalIgnoreCase))
                BakDavJgyRadio.IsChecked = true;
            else
                BakDavCustomRadio.IsChecked = true;
        }
        finally
        {
            _isSyncingBakProvider = false;
        }
    }

    private void BakDavProvider_Checked(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || _isSyncingBakProvider || !IsLoaded) return;
        _isSyncingBakProvider = true;
        try
        {
            if (BakDavKoofrRadio.IsChecked == true)
                BakDavUrlBox.Text = WebDavConfig.KoofrUrl;
            else if (BakDavJgyRadio.IsChecked == true)
                BakDavUrlBox.Text = WebDavConfig.JianguoyunUrl;
        }
        finally
        {
            _isSyncingBakProvider = false;
        }
        UpdateWebDavUrlWarning(BakDavUrlBox.Text, BakDavWarnText);
    }

    private void BakDavUrlBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (_isBindingUi || _isSyncingBakProvider || !IsLoaded) return;
        SyncBakProviderRadioFromUrl(BakDavUrlBox.Text);
        UpdateWebDavUrlWarning(BakDavUrlBox.Text, BakDavWarnText);
    }

    private void BackupMethodRadio_Checked(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        var chosen = BackupWebDavRadio.IsChecked == true ? SyncPolicy.BackupWebDav
            : BackupOneDriveRadio.IsChecked == true ? SyncPolicy.BackupOneDrive
            : SyncPolicy.BackupNone;

        var s = AppSettingsService.Load();
        s.SyncBackup = chosen;
        AppSettingsService.Save(s);
        _settings.SyncBackup = chosen;
        RefreshSyncFeatureUi();
        (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
        ShowToast(chosen == SyncPolicy.BackupNone ? "已关闭备用同步" : $"备用同步已设为 {SyncPolicy.BackupDisplayName(chosen)}");
    }

    private async void SaveBackupWebDav_Click(object sender, RoutedEventArgs e)
    {
        await RunExclusiveAsync(async () =>
        {
            try
            {
                var cfg = new WebDavConfig
                {
                    Url = BakDavUrlBox.Text.Trim(),
                    Dir = string.IsNullOrWhiteSpace(BakDavDirBox.Text) ? "Ifboard" : BakDavDirBox.Text.Trim(),
                    User = BakDavUserBox.Text.Trim(),
                    Password = BakDavPassBox.Password,
                    LastSyncUnixMs = _webDav.LastSyncUnixMs
                };
                var urlCheck = SyncPolicy.ValidateWebDavUrl(cfg.Url);
                if (!urlCheck.IsValid)
                    throw new InvalidOperationException(urlCheck.ErrorMessage);

                SetStatus("正在测试备用 WebDAV 连接…", isBusy: true, progressPercent: -1);
                var msg = await WebDavService.TestConnectionAsync(cfg);
                WebDavService.SaveConfig(cfg);
                _webDav = cfg;

                var s = AppSettingsService.Load();
                s.SyncBackup = SyncPolicy.BackupWebDav;
                AppSettingsService.Save(s);
                _settings = s;

                LoadAllStateIntoUi();
                (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
                SetStatus(msg, detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast("备用 WebDAV 已保存并测试通过");
            }
            catch (Exception ex)
            {
                SetStatus($"备用 WebDAV 测试失败：{ex.Message}", isError: true);
                ShowToast("连接失败", isError: true);
            }
        });
    }

    private void TogglePassword_Click(object sender, RoutedEventArgs e)
    {
        _passwordVisible = !_passwordVisible;
        if (_passwordVisible)
        {
            DavPassVisibleBox.Text = DavPassBox.Password;
            DavPassBox.Visibility = Visibility.Collapsed;
            DavPassVisibleBox.Visibility = Visibility.Visible;
            TogglePassBtn.Content = "隐藏";
        }
        else
        {
            DavPassBox.Password = DavPassVisibleBox.Text;
            DavPassVisibleBox.Visibility = Visibility.Collapsed;
            DavPassBox.Visibility = Visibility.Visible;
            TogglePassBtn.Content = "显示";
        }
    }

    private WebDavConfig CollectWebDavFromUi()
    {
        _webDav.Url = DavUrlBox.Text.Trim();
        _webDav.Dir = string.IsNullOrWhiteSpace(DavDirBox.Text) ? "Ifboard" : DavDirBox.Text.Trim();
        _webDav.User = DavUserBox.Text.Trim();
        _webDav.Password = _passwordVisible ? DavPassVisibleBox.Text : DavPassBox.Password;
        return _webDav;
    }

    private void ImportLegacyWebDav_Click(object sender, RoutedEventArgs e)
    {
        var legacy = WebDavService.TryReadLegacyConfig();
        if (legacy == null)
        {
            ShowToast("没有找到可用的旧配置", isError: true);
            return;
        }

        _isBindingUi = true;
        try
        {
            DavUrlBox.Text = legacy.Url;
            DavDirBox.Text = legacy.Dir;
            DavUserBox.Text = legacy.User;
            DavPassBox.Password = legacy.Password;
            DavPassVisibleBox.Text = legacy.Password;
            SyncProviderRadioFromUrl(legacy.Url);
            WebDavService.SaveConfig(legacy);
            _webDav = legacy;
            LegacyImportBanner.Visibility = Visibility.Collapsed;
            RefreshSyncFeatureUi();
            (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
            ShowToast("已填入并加密保存");
        }
        finally
        {
            _isBindingUi = false;
        }
    }

    private async void TestWebDav_Click(object sender, RoutedEventArgs e)
    {
        await RunExclusiveAsync(async () =>
        {
            try
            {
                var cfg = CollectWebDavFromUi();
                var urlCheck = SyncPolicy.ValidateWebDavUrl(cfg.Url);
                if (!urlCheck.IsValid)
                    throw new InvalidOperationException(urlCheck.ErrorMessage);
                SetStatus("正在连接 WebDAV…", isBusy: true, progressPercent: -1);
                var msg = await WebDavService.TestConnectionAsync(cfg);
                WebDavService.SaveConfig(cfg);
                RefreshSyncFeatureUi();
                (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
                SetStatus(msg, detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast("已保存，WebDAV 连接正常");
            }
            catch (Exception ex)
            {
                SetStatus($"WebDAV 连接失败：{ex.Message}", isError: true);
                ShowToast("连接失败", isError: true);
            }
        });
    }

    private async void TestOneDrive_Click(object sender, RoutedEventArgs e)
    {
        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在测试 OneDrive 连接…", isBusy: true, progressPercent: -1);
                var msg = await WebDavService.TestOneDriveSyncAsync();
                RefreshSyncFeatureUi();
                (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
                SetStatus(msg, detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast("OneDrive 连接正常");
            }
            catch (Exception ex)
            {
                SetStatus($"OneDrive 测试失败：{ex.Message}", isError: true);
                ShowToast("连接失败", isError: true);
            }
        });
    }

    /// <summary>导入备份后第一次同步前的冲突询问对话框：以云端为准（推荐） / 以备份为准 / 取消</summary>
    private SettingsSyncEngine.ConflictStrategy? AskRestoreConflictChoice()
    {
        SettingsSyncEngine.ConflictStrategy? chosen = null;
        var dlg = new Window
        {
            Title = "导入备份后的首次同步",
            Owner = this,
            Width = 460,
            SizeToContent = SizeToContent.Height,
            ResizeMode = ResizeMode.NoResize,
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            Background = (Brush)FindResource("WpCanvasBrush"),
            Foreground = (Brush)FindResource("WpTextBrush"),
            FontFamily = (FontFamily)FindResource("WpUiFont"),
            ShowInTaskbar = false
        };
        var panel = new StackPanel { Margin = new Thickness(24, 20, 24, 20) };
        panel.Children.Add(new TextBlock
        {
            Text = "首次同步以哪边为准？",
            FontFamily = (FontFamily)FindResource("WpSerifFont"),
            FontSize = 19,
            FontWeight = FontWeights.Medium,
            Margin = new Thickness(0, 0, 0, 8)
        });
        panel.Children.Add(new TextBlock
        {
            Text = "本机刚从备份恢复。为防止较旧的备份覆盖云端最新修改，请选择本次同步冲突时的优先方向：",
            Style = (Style)FindResource("HintTextStyle"),
            Margin = new Thickness(0, 0, 0, 16)
        });

        var remoteBtn = new Button
        {
            Content = "以云端为准（推荐）",
            Style = (Style)FindResource("BrandButtonStyle"),
            HorizontalAlignment = HorizontalAlignment.Stretch,
            Margin = new Thickness(0, 0, 0, 8),
            IsDefault = true
        };
        var localBtn = new Button
        {
            Content = "以备份为准（用本机备份覆盖云端）",
            Style = (Style)FindResource("GhostButtonStyle"),
            HorizontalAlignment = HorizontalAlignment.Stretch,
            Margin = new Thickness(0, 0, 0, 8)
        };
        var cancelBtn = new Button
        {
            Content = "先不同步",
            Style = (Style)FindResource("TextButtonStyle"),
            HorizontalAlignment = HorizontalAlignment.Right,
            IsCancel = true
        };
        remoteBtn.Click += (_, _) => { chosen = SettingsSyncEngine.ConflictStrategy.PreferRemote; dlg.DialogResult = true; };
        localBtn.Click += (_, _) => { chosen = SettingsSyncEngine.ConflictStrategy.PreferLocal; dlg.DialogResult = true; };

        panel.Children.Add(remoteBtn);
        panel.Children.Add(localBtn);
        panel.Children.Add(cancelBtn);
        dlg.Content = panel;
        return dlg.ShowDialog() == true ? chosen : null;
    }

    private async void SyncNow_Click(object sender, RoutedEventArgs e)
    {
        var curSettings = AppSettingsService.Load();
        var strategy = SettingsSyncEngine.ConflictStrategy.Default;
        if (curSettings.PendingRestoreSyncChoice)
        {
            var picked = AskRestoreConflictChoice();
            if (picked == null) return;
            strategy = picked.Value;
        }

        await RunExclusiveAsync(async () =>
        {
            try
            {
                var cfg = WebDavService.LoadConfig();
                if (SyncPolicy.ResolvePrimaryMethod(curSettings, cfg, ClipboardSyncService.IsPaired, OneDriveService.Current != null) == SyncPolicy.MethodWebDav)
                {
                    cfg = CollectWebDavFromUi();
                    WebDavService.SaveConfig(cfg);
                }
                var prog = new Progress<string>(msg => SetStatus(msg, isBusy: true, progressPercent: -1));
                var res = await WebDavService.SyncUserDbAsync(cfg, prog, CancellationToken.None, strategy);

                if (curSettings.PendingRestoreSyncChoice)
                {
                    var latest = AppSettingsService.Load();
                    latest.PendingRestoreSyncChoice = false;
                    AppSettingsService.Save(latest);
                }

                if (res.SettingsDownloaded > 0 || curSettings.PendingRestoreSyncChoice || res.ImportedDicts?.ChangedLocal == true)
                    LoadAllStateIntoUi();
                else
                    _settings = AppSettingsService.Load();

                LastSyncText.Text = $"上次同步 {DateTime.Now:MM-dd HH:mm} · {res.Via}";
                var others = res.OtherDevices.Count > 0 ? string.Join("、", res.OtherDevices) : "无";
                var settingsSummary = (res.SettingsUploaded > 0 || res.SettingsDownloaded > 0)
                    ? $" · 设置 +{res.SettingsUploaded}/↓{res.SettingsDownloaded}"
                    : "";
                if (res.CompletionsSynced) settingsSummary += " · 常用语已同步";
                if (res.ImportedDicts is { } imp)
                {
                    if (imp.Uploaded > 0 || imp.Downloaded > 0 || imp.Deleted > 0 || imp.MetadataUpdated > 0)
                        settingsSummary += $" · 导入词库 +{imp.Uploaded}/↓{imp.Downloaded}";
                    if (imp.BackedUp > 0)
                        settingsSummary += $"（冲突备份 {imp.BackedUp} 份）";
                }
                else if (!string.IsNullOrWhiteSpace(res.ImportedDictError))
                {
                    settingsSummary += $" · 导入词库同步失败：{res.ImportedDictError}";
                }
                SetStatus($"同步完成（{res.Via}）：词库上传 {res.Uploaded} 份，合并 {res.Downloaded} 份{settingsSummary}", detail: $"其他设备：{others}");
                ShowToast($"同步完成（{res.Via}）· 词库 +{res.Uploaded}/↓{res.Downloaded}{settingsSummary}");
                RefreshSyncFeatureUi();
            }
            catch (Exception ex)
            {
                SetStatus($"同步失败：{ex.Message}", isError: true);
                ShowToast("同步失败", isError: true);
            }
        });
    }

    private void ImportedDictSyncCheck_Click(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        var on = ImportedDictSyncCheck.IsChecked == true;
        ImportedDictSyncService.SetEnabled(on);
        RefreshSyncFeatureUi();
        ShowToast(on ? "已开启手动导入词库云同步（仅本机生效）" : "已关闭手动导入词库云同步");
    }

    private async void SyncImportedDictsNow_Click(object sender, RoutedEventArgs e)
    {
        if (!ImportedDictSyncService.IsEnabled())
        {
            ShowToast("请先开启「同步手动导入词库」开关", isError: true);
            return;
        }

        var curSettings = AppSettingsService.Load();
        var strategy = SettingsSyncEngine.ConflictStrategy.Default;
        if (curSettings.PendingRestoreSyncChoice)
        {
            var picked = AskRestoreConflictChoice();
            if (picked == null) return;
            strategy = picked.Value;
        }

        await RunExclusiveAsync(async () =>
        {
            try
            {
                var cfg = WebDavService.LoadConfig();
                if (SyncPolicy.ResolvePrimaryMethod(curSettings, cfg, ClipboardSyncService.IsPaired, OneDriveService.Current != null) == SyncPolicy.MethodWebDav)
                {
                    cfg = CollectWebDavFromUi();
                    WebDavService.SaveConfig(cfg);
                }
                var prog = new Progress<string>(msg => SetStatus(msg, isBusy: true, progressPercent: -1));
                var res = await WebDavService.SyncImportedDictsOnlyAsync(cfg, prog, CancellationToken.None, strategy);
                if (res.ChangedLocal)
                    RefreshPinyinDictUi();
                RefreshSyncFeatureUi();

                var summary = res.FormatSummary();
                SetStatus(summary, detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast(summary);
            }
            catch (Exception ex)
            {
                SetStatus($"导入词库同步失败：{ex.Message}", isError: true);
                ShowToast("导入词库同步失败", isError: true);
            }
        });
    }

    // ---------------------------------------------------------------- 自动同步时间（规格 C）

    private void AutoSyncControl_Changed(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        var s = AppSettingsService.Load();
        s.AutoSyncDaily = DailyAutoSyncCheck.IsChecked == true;
        s.AutoSyncMode = AutoSyncModeTimesRadio.IsChecked == true ? SyncPolicy.AutoModeTimes : SyncPolicy.AutoModeInterval;
        s.AutoSyncWifiOnly = AutoSyncWifiOnlyCheck.IsChecked == true;
        AppSettingsService.Save(s);
        _settings = s;
        RefreshAutoSyncSubRows();
        ShowToast("已保存");
    }

    private void AutoSyncIntervalCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        if (AutoSyncIntervalCombo.SelectedItem is not ComboBoxItem { Tag: int mins }) return;
        var s = AppSettingsService.Load();
        s.AutoSyncIntervalMin = SyncPolicy.NormalizeIntervalMin(mins);
        AppSettingsService.Save(s);
        _settings = s;
        ShowToast($"已设为{SyncPolicy.IntervalDisplayName(s.AutoSyncIntervalMin)}");
    }

    private void AutoSyncTimesBox_LostFocus(object sender, RoutedEventArgs e) => SaveAutoSyncTimes(showToastOnOk: false);

    private void SaveAutoSyncTimes_Click(object sender, RoutedEventArgs e) => SaveAutoSyncTimes(showToastOnOk: true);

    private void SaveAutoSyncTimes(bool showToastOnOk)
    {
        if (_isBindingUi || !IsLoaded) return;
        var raw = AutoSyncTimesBox.Text.Trim();
        if (raw.Length == 0)
        {
            var sEmpty = AppSettingsService.Load();
            sEmpty.AutoSyncTimes = "";
            AppSettingsService.Save(sEmpty);
            _settings = sEmpty;
            if (showToastOnOk) ShowToast("已清空固定时间");
            return;
        }
        var (ok, _, norm, err) = SyncPolicy.ParseAndValidateTimes(raw);
        if (!ok)
        {
            SetStatus(err ?? "固定时间格式不对", isError: true);
            if (showToastOnOk) ShowToast(err ?? "格式不对", isError: true);
            return;
        }
        var s = AppSettingsService.Load();
        s.AutoSyncTimes = norm;
        AppSettingsService.Save(s);
        _settings = s;
        AutoSyncTimesBox.Text = norm;
        if (showToastOnOk) ShowToast($"已保存固定时间：{norm}");
    }

    private void RefreshAutoSyncSubRows()
    {
        var on = DailyAutoSyncCheck.IsChecked == true;
        var isTimes = AutoSyncModeTimesRadio.IsChecked == true;
        SetRowAvailable(AutoSyncModeRow, on);
        SetRowAvailable(AutoSyncIntervalRow, on && !isTimes);
        SetRowAvailable(AutoSyncTimesRow, on && isTimes);
        SetRowAvailable(AutoSyncWifiOnlyRow, on);
        UpdateRowSeparators();
    }

    // ---------------------------------------------------------------- 本地与云端备份恢复（规格 D）

    private void BackupImportedDicts_Changed(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        var on = BackupImportedDictsCheck.IsChecked == true;
        var s = AppSettingsService.Load();
        s.BackupImportedDicts = on;
        AppSettingsService.Save(s);
        _settings = s;
        SetStatus(on
            ? "已开启「备份手动导入词库」（本地与云端备份均生效）"
            : "已关闭「备份手动导入词库」（本地与云端备份均不包含导入词库）");
    }

    private async void ExportLocalBackup_Click(object sender, RoutedEventArgs e)
    {
        var includeImportedDicts = AppSettingsService.Load().BackupImportedDicts;
        var opts = BackupPasswordWindow.AskBackupOptions(this, "导出本地备份", includeImportedDicts, cloud: false);
        if (opts == null) return;

        var dlg = new Microsoft.Win32.SaveFileDialog
        {
            Title = "导出本地备份",
            Filter = "Ifboard 备份包 (*.zip)|*.zip",
            FileName = BackupService.BuildBackupFileName()
        };
        if (dlg.ShowDialog(this) != true) return;

        await RunExclusiveAsync(async () =>
        {
            try
            {
                var prog = new Progress<string>(msg => SetStatus(msg, isBusy: true, progressPercent: -1));
                var summary = await BackupService.ExportLocalFileAsync(
                    dlg.FileName, prog, secretsPassword: opts.Password, includeImportedDicts: includeImportedDicts);
                var extra = (summary.IncludesImportedDicts ? "，已包含手动导入词库" : "，不含手动导入词库")
                    + (summary.HasSecrets ? "，已加密保存配对与登录信息" : "");
                SetStatus($"本地备份完成：共 {summary.FileCount} 项（{summary.ZipBytes / 1024d:F0} KB{extra}）", detail: dlg.FileName);
                ShowToast("已导出本地备份");
            }
            catch (Exception ex)
            {
                SetStatus($"导出失败：{ex.Message}", isError: true);
                ShowToast("导出失败", isError: true);
            }
        });
    }

    private async void ImportLocalBackup_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "选择要导入的备份文件",
            Filter = "Ifboard 备份包 (*.zip)|*.zip"
        };
        if (dlg.ShowDialog(this) != true) return;

        var confirm = MessageBox.Show(
            this,
            "将从备份恢复方案、模糊音、皮肤、自定义短语与词频。\n若备份未包含手动导入词库，将保留本机现有词库。\n本机设备号始终保留；若备份包带了加密的配对、同步密码和登录，下一步可输入密码一起恢复或跳过。\n同步进度会清空并在下次同步前询问以哪边为准，覆盖前会在本机自动留一份备份，确定继续？",
            "从本地文件导入",
            MessageBoxButton.YesNo,
            MessageBoxImage.Question);
        if (confirm != MessageBoxResult.Yes) return;

        await RunExclusiveAsync(async () =>
        {
            try
            {
                var prog = new Progress<string>(msg => SetStatus(msg, isBusy: true, progressPercent: -1));
                var res = await BackupService.ImportLocalFileAsync(dlg.FileName, prog, onSecretsWithDictInfo: AskRestoreSecretsWithDictInfo);
                LoadAllStateIntoUi();
                if (res.SecretsRestored) await ApplyRestoredSecretsRuntimeAsync();
                var dictNote = res.ImportedDictsRestored ? "，已替换手动导入词库" : "，已保留本机手动导入词库";
                SetStatus($"导入完成：恢复 {res.RestoredFiles} 个配置与 {res.MergedUserDbFiles} 份词库{dictNote}（下次同步前将询问以哪边为准）", detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast("已从本地备份恢复");
            }
            catch (OperationCanceledException)
            {
                SetStatus("已取消导入");
            }
            catch (Exception ex)
            {
                await ReloadAfterFailedRestoreAsync();
                SetStatus($"导入失败：{ex.Message}", isError: true);
                ShowToast("导入失败", isError: true);
            }
        });
    }

    private async void UndoMove_Click(object sender, RoutedEventArgs e)
    {
        if (MessageBox.Show(this,
                "将还原迁移前的设置、主色和短语，保留已合并的词条。\n确认还原？",
                "撤销设置迁移", MessageBoxButton.YesNo, MessageBoxImage.Question) != MessageBoxResult.Yes) return;
        await RunExclusiveAsync(async () =>
        {
            try
            {
                await MoveSettings.UndoAsync(new Progress<string>(msg => SetStatus(msg, isBusy: true, progressPercent: -1)));
                LoadAllStateIntoUi();
                SetStatus("已撤销设置迁移", detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast("已还原");
            }
            catch (Exception ex)
            {
                await ReloadAfterFailedRestoreAsync();
                SetStatus($"还原失败：{ex.Message}", isError: true);
                ShowToast("还原失败", isError: true);
            }
        });
    }

    private async void BackupToCloud_Click(object sender, RoutedEventArgs e)
    {
        var includeImportedDicts = AppSettingsService.Load().BackupImportedDicts;
        var opts = BackupPasswordWindow.AskBackupOptions(this, "备份到云端", includeImportedDicts, cloud: true);
        if (opts == null) return;

        await RunExclusiveAsync(async () =>
        {
            try
            {
                var prog = new Progress<string>(msg => SetStatus(msg, isBusy: true, progressPercent: -1));
                var (summary, channel) = await BackupService.BackupToCloudAsync(
                    prog, secretsPassword: opts.Password, includeImportedDicts: includeImportedDicts);
                var dictNote = summary.IncludesImportedDicts ? "，已包含手动导入词库" : "，不含手动导入词库";
                var secNote = summary.HasSecrets ? "，已加密保存配对与登录信息" : "";
                SetStatus($"已备份到 {channel}：{summary.FileName}（{summary.ZipBytes / 1024d:F0} KB，单设备最多保留 3 份{dictNote}{secNote}）", detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast($"已备份到 {channel}");
            }
            catch (BackupService.BackupTooLargeException ex)
            {
                SetStatus(ex.Message, isError: true);
                MessageBox.Show(this, ex.Message, "备份包超过云端限制", MessageBoxButton.OK, MessageBoxImage.Warning);
            }
            catch (Exception ex)
            {
                SetStatus($"云端备份失败：{ex.Message}", isError: true);
                ShowToast("云端备份失败", isError: true);
            }
        });
    }

    private async void RestoreFromCloud_Click(object sender, RoutedEventArgs e)
    {
        List<BackupService.CloudBackupItem>? items = null;
        var channel = "";
        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在读取云端备份列表…", isBusy: true, progressPercent: -1);
                var listed = await BackupService.ListCloudBackupsAsync();
                items = listed.Items;
                channel = listed.Channel;
                SetStatus($"已读取 {channel} 上的 {items.Count} 份云端备份");
            }
            catch (Exception ex)
            {
                SetStatus($"读取云端备份失败：{ex.Message}", isError: true);
                ShowToast("读取失败", isError: true);
            }
        });

        if (items == null) return;
        if (items.Count == 0)
        {
            MessageBox.Show(this, $"云端（{channel}）的 _backups/ 目录暂无备份。", "从云端恢复", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }

        var chosen = ShowCloudBackupPicker(items, channel);
        if (chosen == null) return;

        await RunExclusiveAsync(async () =>
        {
            try
            {
                var prog = new Progress<string>(msg => SetStatus(msg, isBusy: true, progressPercent: -1));
                var res = await BackupService.RestoreFromCloudAsync(chosen.FileName, prog, onSecretsWithDictInfo: AskRestoreSecretsWithDictInfo);
                LoadAllStateIntoUi();
                if (res.SecretsRestored) await ApplyRestoredSecretsRuntimeAsync();
                var dictNote = res.ImportedDictsRestored ? "，已替换手动导入词库" : "，已保留本机手动导入词库";
                SetStatus($"已从 {channel} 恢复 {res.RestoredFiles} 个配置与 {res.MergedUserDbFiles} 份词库{dictNote}", detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast("已从云端备份恢复");
            }
            catch (OperationCanceledException)
            {
                SetStatus("已取消恢复");
            }
            catch (Exception ex)
            {
                await ReloadAfterFailedRestoreAsync();
                SetStatus($"云端恢复失败：{ex.Message}", isError: true);
                ShowToast("恢复失败", isError: true);
            }
        });
    }

    private async void UndoLogin_Click(object sender, RoutedEventArgs e)
    {
        await RunExclusiveAsync(async () =>
        {
            try
            {
                BackupSecrets.Undo();
                LoadAllStateIntoUi();
                await ApplyRestoredSecretsRuntimeAsync();
                SetStatus("已还原原有配对和登录信息");
                ShowToast("已还原");
            }
            catch (Exception ex)
            {
                await ReloadAfterFailedRestoreAsync();
                SetStatus($"还原失败：{ex.Message}", isError: true);
            }
        });
    }

    private RestoreSecretsDecision AskRestoreSecretsWithDictInfo(byte[] secretsBlob, bool includesImportedDicts) =>
        Dispatcher.Invoke(() => BackupPasswordWindow.AskRestorePassword(this, secretsBlob, includesImportedDicts));

    /// <summary>最后一步才失败时（多半是重新部署），设置和配对已经换了：这里不重读，下次存设置会把旧的盖回去</summary>
    private async Task ReloadAfterFailedRestoreAsync()
    {
        try
        {
            LoadAllStateIntoUi();
            await ApplyRestoredSecretsRuntimeAsync();
        }
        catch (Exception)
        {
            // 要让用户看到的是前面那个错误
        }
    }

    private async Task ApplyRestoredSecretsRuntimeAsync()
    {
        // 恢复了新的配对或中转配置后，重启连接让剪贴板同步与云中转立即切到新钥匙
        if (Features.ConnectionNeeded())
            await RestartClipSyncAfterPairingAsync();
        else
        {
            ClipboardSyncService.Stop();
            RefreshClipboardSyncUi();
        }
        (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
    }

    private BackupService.CloudBackupItem? ShowCloudBackupPicker(List<BackupService.CloudBackupItem> items, string channel)
    {
        BackupService.CloudBackupItem? picked = null;
        var dlg = new Window
        {
            Title = $"从云端恢复（{channel}）",
            Owner = this,
            Width = 480,
            Height = 400,
            ResizeMode = ResizeMode.NoResize,
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            Background = (Brush)FindResource("WpCanvasBrush"),
            Foreground = (Brush)FindResource("WpTextBrush"),
            FontFamily = (FontFamily)FindResource("WpUiFont"),
            ShowInTaskbar = false
        };
        var root = new DockPanel { Margin = new Thickness(22, 18, 22, 18) };
        var top = new StackPanel { Margin = new Thickness(0, 0, 0, 12) };
        top.Children.Add(new TextBlock { Text = "选择一份云端备份", FontFamily = (FontFamily)FindResource("WpSerifFont"), FontSize = 19, FontWeight = FontWeights.Medium });
        top.Children.Add(new TextBlock
        {
            Text = "恢复时会保留本机设备号；若备份未包含手动导入词库，将保留本机现有词库；若带了加密的配对与登录，会再询问备份密码。覆盖前自动留一份本机备份，下次同步前会先询问以哪边为准。",
            Style = (Style)FindResource("HintTextStyle"),
            Margin = new Thickness(0, 4, 0, 0)
        });
        DockPanel.SetDock(top, Dock.Top);

        var footer = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 14, 0, 0) };
        var cancelBtn = new Button { Content = "取消", Style = (Style)FindResource("GhostButtonStyle"), IsCancel = true, Margin = new Thickness(0, 0, 8, 0) };
        var okBtn = new Button { Content = "恢复所选备份", Style = (Style)FindResource("BrandButtonStyle"), IsDefault = true };
        footer.Children.Add(cancelBtn);
        footer.Children.Add(okBtn);
        DockPanel.SetDock(footer, Dock.Bottom);

        var listBox = new ListBox
        {
            ItemsSource = items,
            DisplayMemberPath = nameof(BackupService.CloudBackupItem.DisplayLabel),
            SelectedIndex = 0,
            ItemContainerStyle = (Style)FindResource("WarmListItemStyle"),
            Background = (Brush)FindResource("WpCardBgBrush"),
            BorderBrush = (Brush)FindResource("WpGlassBorderBrush"),
            BorderThickness = new Thickness(1),
            Padding = new Thickness(6)
        };
        okBtn.Click += (_, _) =>
        {
            if (listBox.SelectedItem is BackupService.CloudBackupItem item)
            {
                picked = item;
                dlg.DialogResult = true;
            }
        };

        root.Children.Add(top);
        root.Children.Add(footer);
        root.Children.Add(listBox);
        dlg.Content = root;
        return dlg.ShowDialog() == true ? picked : null;
    }

    private bool _clipStatusHooked;

    public void RefreshClipboardSyncUi()
    {
        var s = AppSettingsService.Load();
        var on = s.ClipboardSyncEnabled;
        ClipboardSyncCheck.IsChecked = on;
        FileTransferEnabledCheck.IsChecked = s.FileTransferEnabled;
        UpdateClipStatus(Features.ClipSyncActive(s) ? ClipboardSyncService.Status : "未开启", Features.ClipSyncActive(s));
        RefreshOneDriveUi();
        RefreshPairingUi();
        RefreshRelayUi();
        RefreshSyncFeatureUi();
        RefreshClipboardFeatureUi();
        if (!_clipStatusHooked)
        {
            _clipStatusHooked = true;
            ClipboardSyncService.StatusChanged += OnClipStatusChanged;
            Closed += (_, _) => ClipboardSyncService.StatusChanged -= OnClipStatusChanged;
        }
    }

    private void OnClipStatusChanged(string status) => Dispatcher.BeginInvoke(() =>
    {
        var latest = AppSettingsService.Load();
        var active = Features.ClipSyncActive(latest);
        UpdateClipStatus(active ? status : "未开启", active);
        ClipboardPageStatusText.Text = active ? ShortClipStatus(status) : "未开启";
        RefreshRelayUi();
        RefreshSyncFeatureUi();
    });

    private void RefreshSyncFeatureUi()
    {
        var s = AppSettingsService.Load();
        var cfg = WebDavService.LoadConfig();
        _settings = s;
        _webDav = cfg;

        SyncFeatureCheck.IsChecked = s.SyncFeatureEnabled;
        SyncBodyPanel.Visibility = s.SyncFeatureEnabled ? Visibility.Visible : Visibility.Collapsed;
        PendingRestoreBanner.Visibility = s.SyncFeatureEnabled && s.PendingRestoreSyncChoice ? Visibility.Visible : Visibility.Collapsed;

        var isPaired = ClipboardSyncService.IsPaired;
        var odReady = OneDriveService.Current != null;
        var primary = SyncPolicy.ResolvePrimaryMethod(s, cfg, isPaired, odReady);
        var backup = SyncPolicy.ResolveBackupMethod(s, cfg, isPaired, odReady);
        var primaryConfigured = primary == SyncPolicy.MethodLan
            ? isPaired
            : SyncPolicy.IsMethodConfigured(primary, s, cfg, isPaired, odReady);

        // 主同步状态胶囊
        var primaryTitle = SyncPolicy.MethodDisplayName(primary);
        if (primaryConfigured)
        {
            PrimarySyncStatusText.Text = SyncPolicy.IsRelay(primary) && ClipboardSyncService.RelayConnected
                ? $"{primaryTitle} · 已连接"
                : $"{primaryTitle} · 已配好";
            PrimarySyncBadge.SetResourceReference(Border.BackgroundProperty, "WpSageSoftBrush");
            PrimarySyncStatusText.SetResourceReference(TextBlock.ForegroundProperty, "WpSageBrush");
        }
        else
        {
            PrimarySyncStatusText.Text = $"{primaryTitle} · 未配置";
            PrimarySyncBadge.SetResourceReference(Border.BackgroundProperty, "WpGlassBgBrush");
            PrimarySyncStatusText.SetResourceReference(TextBlock.ForegroundProperty, "WpTextSecondaryBrush");
        }

        // 只显示当前主同步的卡片，其余方式隐藏（规格 A8）
        SyncCardCloudflare.Visibility = SyncPolicy.IsRelay(primary) ? Visibility.Visible : Visibility.Collapsed;
        RelayTitle.Text = primaryTitle;
        RelaySetupButton.Content = primary == SyncPolicy.MethodSelfHosted ? "配置中继地址…" : "一键部署…";
        RelayUrlBox.Visibility = primary == SyncPolicy.MethodSelfHosted ? Visibility.Collapsed : Visibility.Visible;
        SyncCardWebDav.Visibility = primary == SyncPolicy.MethodWebDav ? Visibility.Visible : Visibility.Collapsed;
        SyncCardOneDrive.Visibility = primary == SyncPolicy.MethodOneDrive ? Visibility.Visible : Visibility.Collapsed;
        SyncCardLan.Visibility = primary == SyncPolicy.MethodLan ? Visibility.Visible : Visibility.Collapsed;

        // 备用同步折叠行（排除与主同步相同的方式）
        var prevBind = _isBindingUi;
        _isBindingUi = true;
        try
        {
            BackupWebDavRadio.Visibility = primary == SyncPolicy.MethodWebDav ? Visibility.Collapsed : Visibility.Visible;
            BackupOneDriveRadio.Visibility = primary == SyncPolicy.MethodOneDrive ? Visibility.Collapsed : Visibility.Visible;
            BackupNoneRadio.IsChecked = backup == SyncPolicy.BackupNone;
            BackupWebDavRadio.IsChecked = backup == SyncPolicy.BackupWebDav;
            BackupOneDriveRadio.IsChecked = backup == SyncPolicy.BackupOneDrive;
            BackupWebDavPanel.Visibility = backup == SyncPolicy.BackupWebDav ? Visibility.Visible : Visibility.Collapsed;
            BackupOneDrivePanel.Visibility = backup == SyncPolicy.BackupOneDrive ? Visibility.Visible : Visibility.Collapsed;

            var bakConfigured = backup != SyncPolicy.BackupNone && SyncPolicy.IsMethodConfigured(backup, s, cfg, isPaired, odReady);
            BackupSyncHeaderText.Text = backup == SyncPolicy.BackupNone
                ? "备用同步：未设置"
                : $"备用同步：{SyncPolicy.BackupDisplayName(backup)}（{(bakConfigured ? "已配好" : "待填写")}）";
        }
        finally
        {
            _isBindingUi = prevBind;
        }

        var canCloudBackup = primary != SyncPolicy.MethodLan && primaryConfigured;
        var canDictSync = Features.DictSyncAvailable(s, cfg);
        var importedPrefs = ImportedDictSyncService.LoadPrefs();
        var prevImportBind = _isBindingUi;
        _isBindingUi = true;
        try
        {
            ImportedDictSyncCheck.IsChecked = importedPrefs.Enabled;
        }
        finally
        {
            _isBindingUi = prevImportBind;
        }
        var showImportedSyncNow = canDictSync && importedPrefs.Enabled;
        var lastImportedPrefix = importedPrefs.LastSyncUnixMs > 0
            ? $"上次同步 {DateTimeOffset.FromUnixTimeMilliseconds(importedPrefs.LastSyncUnixMs).LocalDateTime:MM-dd HH:mm}" +
              (!string.IsNullOrWhiteSpace(importedPrefs.LastSyncVia) ? $" · {importedPrefs.LastSyncVia}" : "") + "；"
            : "";
        SyncImportedDictsNowRow.Hint = $"{lastImportedPrefix}只同步手动导入的词库，不触发词频和设置同步。";
        SyncUserDictsShortcutRow.Hint = $"{lastImportedPrefix}仅在 Windows 电脑之间同步，不与安卓混用。";

        SetRowAvailable(SyncNowRow, canDictSync);
        SetRowAvailable(SyncImportedDictsNowRow, showImportedSyncNow);
        SetRowAvailable(SyncUserDictsShortcutRow, showImportedSyncNow);
        SetRowAvailable(SyncPageClipRow, Features.ClipboardEnabled(s));
        SetRowAvailable(TransferEntryRow, Features.TransferAvailable(s));
        SetRowAvailable(ClipSyncStatusRow, Features.ClipSyncActive(s) || isPaired);
        CloudBackupSection.Visibility = s.SyncFeatureEnabled && canCloudBackup ? Visibility.Visible : Visibility.Collapsed;
        RefreshHomeRow();
        RefreshAutoSyncSubRows();
        UpdateRowSeparators();
    }

    /// <summary>全新安装后第一次打开时的短引导；从旧版升级上来的不弹</summary>
    private void MaybeShowFirstGuide()
    {
        if (_wizardPromptChecked) return;
        _wizardPromptChecked = true;

        var s = AppSettingsService.Load();
        if (!s.FirstGuidePending) return;

        var syncConfigured = ClipboardSyncService.IsPaired
            || !string.IsNullOrWhiteSpace(s.RelayUrl)
            || !string.IsNullOrWhiteSpace(s.SelfHostedRelayUrl)
            || WebDavService.IsBackupConfigured()
            || OneDriveService.Current != null
            || s.ClipboardSyncEnabled;

        // 先记下「看过了」：中途关掉也不再弹
        foreach (var x in new[] { s, _settings })
        {
            x.FirstGuidePending = false;
            x.SyncWizardPrompted = true;
        }
        AppSettingsService.Save(s);
        if (FirstGuideWindow.Run(this, _rimePrefs.PrimarySchema, askSync: !syncConfigured, ApplyGuideSchemaAsync))
            RunSyncWizard(startAtMethodSelect: false);
    }

    /// <summary>引导里选了输入方案：和在「输入方案」页点选走同一条路。成功返回 null</summary>
    private async Task<string?> ApplyGuideSchemaAsync(string id)
    {
        // 刚装好时后台可能还在编译词库，等它做完
        for (var i = 0; i < 120 && (_isOperationBusy || App.OperationGate.CurrentCount == 0); i++) await Task.Delay(500);
        var before = _rimePrefs.PrimarySchema;
        _isBindingUi = true;
        try { BuildSchemaChoices(id); }
        finally { _isBindingUi = false; }
        _rimeApplyTimer.Stop();
        _rimePending = true;
        _lastDeployCode = -1;
        await ApplyRimeNowAsync();
        if (_lastDeployCode == 0) return null;
        _isBindingUi = true;
        try { BuildSchemaChoices(before); }
        finally { _isBindingUi = false; }
        return "切换失败。可重试或稍后在「输入方案」中切换。";
    }

    private void RunSyncWizard(bool startAtMethodSelect, string? directMethod = null)
    {
        if (!SyncWizardWindow.Run(this, startAtMethodSelect, directMethod)) return;
        LoadAllStateIntoUi();
        (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
        ShowToast("同步配置已更新");
    }

    private void OpenSyncWizard_Click(object sender, RoutedEventArgs e) => RunSyncWizard(startAtMethodSelect: true);

    private void QuickDeployRelay_Click(object sender, RoutedEventArgs e) => RunSyncWizard(startAtMethodSelect: false, directMethod: SyncPolicy.ResolvePrimaryMethod());

    private void FileTransferEnabled_Click(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        var s = AppSettingsService.Load();
        s.FileTransferEnabled = FileTransferEnabledCheck.IsChecked == true;
        AppSettingsService.Save(s);
        _settings.FileTransferEnabled = s.FileTransferEnabled;
        RefreshSyncFeatureUi();
        (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
        ShowToast(s.FileTransferEnabled ? "已开启文件传输" : "已关闭文件传输");
    }

    private void RefreshOneDriveUi()
    {
        var od = OneDriveService.Current;
        var statusTxt = od != null ? "已登录 " + od.Account : "未登录";
        var btnTxt = od != null ? "退出登录" : "登录";
        OneDriveStatusText.Text = statusTxt;
        OneDriveButton.Content = btnTxt;
        BakOneDriveStatusText.Text = statusTxt;
        BakOneDriveBtn.Content = btnTxt;
        var cid = AppSettingsService.Load().OneDriveClientId ?? "";
        if (!OneDriveClientIdBox.IsKeyboardFocused) OneDriveClientIdBox.Text = cid;
    }

    private void OneDriveButton_Click(object sender, RoutedEventArgs e)
    {
        if (OneDriveService.Current != null)
        {
            if (MessageBox.Show(this, "退出 OneDrive 后，使用 OneDrive 的同步功能将暂停，但其他同步方式不受影响。确定退出？", "退出 OneDrive",
                    MessageBoxButton.OKCancel, MessageBoxImage.Question) == MessageBoxResult.OK)
                OneDriveService.Logout();
        }
        else
        {
            SaveOneDriveClientId();
            if (string.IsNullOrWhiteSpace(OneDriveService.ClientId()))
            {
                MessageBox.Show(this, "请先在下面填写 OneDrive 应用 ID（在 Azure 注册应用后得到）。", "Ifboard", MessageBoxButton.OK, MessageBoxImage.Information);
                return;
            }
            OneDriveLoginWindow.Run(this);
        }
        RefreshOneDriveUi();
        RefreshSyncFeatureUi();
        (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
    }

    private void SaveOneDriveClientId()
    {
        var settings = AppSettingsService.Load();
        var v = OneDriveClientIdBox.Text.Trim();
        if ((settings.OneDriveClientId ?? "") == v) return;
        settings.OneDriveClientId = v.Length == 0 ? null : v;
        AppSettingsService.Save(settings);
    }

    private void OneDriveClientIdBox_LostFocus(object sender, RoutedEventArgs e) => SaveOneDriveClientId();

    private void RefreshRelayUi()
    {
        var settings = AppSettingsService.Load();
        var url = SyncPolicy.RelayAddress(settings) ?? "";
        if (!RelayUrlBox.IsKeyboardFocused) RelayUrlBox.Text = settings.RelayUrl ?? "";
        RelayStatusText.Text = url.Length == 0 ? "未设置"
            : ClipboardSyncService.NormalizeRelayUrl(url) == null ? "地址格式不对"
            : ClipboardSyncService.RelayConnected ? "已连接"
            : "未连接";
    }

    private async void RelayUrlBox_LostFocus(object sender, RoutedEventArgs e)
    {
        var settings = AppSettingsService.Load();
        var v = RelayUrlBox.Text.Trim();
        if ((settings.RelayUrl ?? "") == v) return;
        if (v.Contains("/ifboard/"))
        {
            RelayUrlBox.Text = settings.RelayUrl ?? "";
            ShowToast("请在更换同步方式中选择自建中继服务器");
            return;
        }
        settings.RelayUrl = v.Length == 0 ? null : v;
        AppSettingsService.Save(settings);
        if (Features.ConnectionNeeded(settings)) await ClipboardSyncService.StartAsync(Dispatcher);
        RefreshClipboardSyncUi();
        (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
    }

    private void UpdateClipStatus(string text, bool on)
    {
        ClipSyncStatusText.Text = text;
        string key;
        if (!on) key = "WpMutedBrush";
        else if (text.Contains("失败") || text.Contains("错误")) key = "WpErrorBrush";
        else if (text.Contains("连接中") || text.Contains("正在")) key = "WpAmberBrush";
        else key = "WpSageBrush";
        ClipSyncDot.SetResourceReference(System.Windows.Shapes.Shape.FillProperty, key);
    }

    private void RefreshPairingUi()
    {
        var fp = ClipboardSyncService.PairingFingerprint();
        var txt = fp != null ? $"已配对 · 指纹 {fp}" : "未配对";
        PairStatusText.Text = txt;
        PairStatusTextDav.Text = txt;
        PairStatusTextOd.Text = txt;
        PairStatusTextLan.Text = txt;
        PairShowButton.IsEnabled = fp != null;
    }

    private void PairShow_Click(object sender, RoutedEventArgs e)
    {
        var code = ClipboardSyncService.CurrentPairingCode();
        if (code == null) return;
        var s = AppSettingsService.Load();
        var relay = SyncPolicy.IsRelay(SyncPolicy.ResolvePrimaryMethod(s)) ? SyncPolicy.RelayAddress(s) : null;
        PairingWindow.ShowCode(this, code, ClipboardSyncService.PairingFingerprint(), relay);
    }

    private async void PairInput_Click(object sender, RoutedEventArgs e)
    {
        var parsed = PairingWindow.AskInvite(this, out var joined);
        if (joined)
        {
            LoadAllStateIntoUi();
            RefreshClipboardSyncUi();
            (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
        }
        if (parsed == null) return;
        if (parsed.Relay != null && SyncInvite.IsSelfHosted(parsed.Relay) &&
            !await RelayDeployer.CheckAddressAsync(parsed.Relay))
        {
            ShowToast("无法连接自建中继，请检查地址和访问密钥。原配置未更改。");
            return;
        }

        var fp = ClipboardSyncService.SetPairing(parsed.Code);
        if (fp == null) return;
        var savedRelay = false;
        if (!string.IsNullOrWhiteSpace(parsed.Relay))
        {
            var settings = AppSettingsService.Load();
            SyncPolicy.SelectRelay(settings, parsed.Relay);
            AppSettingsService.Save(settings);
            savedRelay = true;
        }
        await RestartClipSyncAfterPairingAsync();
        (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
        ShowToast(savedRelay ? $"已配对并保存中转地址，钥匙指纹 {fp}" : $"已配对，钥匙指纹 {fp}");
    }

    private async void PairGenerate_Click(object sender, RoutedEventArgs e)
    {
        if (ClipboardSyncService.IsPaired &&
            MessageBox.Show(this, "旧配对码会立即失效，所有手机都要重新输入新配对码才能继续同步。确定生成？", "生成新配对码",
                MessageBoxButton.OKCancel, MessageBoxImage.Warning) != MessageBoxResult.OK)
            return;
        var code = ClipboardSyncService.GeneratePairing();
        await RestartClipSyncAfterPairingAsync();
        (System.Windows.Application.Current as App)?.RefreshFeatureEntries();
        var s = AppSettingsService.Load();
        var relay = SyncPolicy.IsRelay(SyncPolicy.ResolvePrimaryMethod(s)) ? SyncPolicy.RelayAddress(s) : null;
        PairingWindow.ShowCode(this, code, ClipboardSyncService.PairingFingerprint(), relay);
    }

    /// <summary>换了配对码：正在运行的同步用的是旧钥匙，重启一次</summary>
    private async Task RestartClipSyncAfterPairingAsync()
    {
        if (Features.ConnectionNeeded())
            await ClipboardSyncService.StartAsync(Dispatcher);
        RefreshClipboardSyncUi();
    }

    private void OpenTransferButton_Click(object sender, RoutedEventArgs e) =>
        ((App)System.Windows.Application.Current).ShowTransferWindow(null);

    private async void ClipboardSyncCheck_Click(object sender, RoutedEventArgs e)
    {
        if (System.Windows.Application.Current is App app)
            await app.ToggleClipboardSyncAsync();
        RefreshClipboardSyncUi();
    }

    #endregion

    #region 词库：万象语法模型与短语

    private void SetGrammarBadge(string text, string bgKey, string fgKey)
    {
        GrammarBadge.SetResourceReference(Border.BackgroundProperty, bgKey);
        GrammarBadgeText.SetResourceReference(TextBlock.ForegroundProperty, fgKey);
        GrammarBadgeText.Text = text;
    }

    private void RefreshLocalGrammarCard()
    {
        var valid = GrammarModelService.IsLocalModelValid();
        var size = GrammarModelService.GetLocalModelSizeBytes();
        var partSize = GrammarModelService.GetPendingPartSizeBytes();
        var meta = GrammarModelService.ReadLocalMeta();

        var installed = GrammarModelService.InstalledKind();
        // 没选过就跟着装着的那个
        var pick = _grammarPick ?? installed ?? GrammarKind.Wanxiang;
        var switching = installed != null && installed != pick;
        var was = _isBindingUi;
        _isBindingUi = true;
        try
        {
            GrammarWanxiangRadio.IsChecked = pick == GrammarKind.Wanxiang;
            GrammarQwenRadio.IsChecked = pick == GrammarKind.Qwen;
            ContextCheck.IsChecked = valid && ContextLua.Enabled;
        }
        finally { _isBindingUi = was; }
        ContextRow.IsEnabled = valid;
        ContextRow.Hint = valid ? "" : "需先安装语法模型。";
        GrammarKindRow.Hint = GrammarKindHint(pick);

        var showBanner = !valid && !_grammarBannerDismissed;
        GrammarOptionalBanner.Visibility = showBanner ? Visibility.Visible : Visibility.Collapsed;

        if (valid)
        {
            SetGrammarBadge($"已就绪 · {size / 1024d / 1024d:F0} MB", "WpSageSoftBrush", "WpSageBrush");
            var shaTip = meta?.Sha256 is { Length: >= 12 } s ? $"SHA-256 {s[..12]}…" : "本地已安装";
            var dateTip = !string.IsNullOrWhiteSpace(meta?.UpdatedAt) ? $" · 构建于 {meta.UpdatedAt}" : "";
            GrammarDetailText.Text = switching
                ? $"当前使用{GrammarModelService.NameOf(installed!.Value)}。下载完成后将切换至{GrammarModelService.NameOf(pick)}并删除原模型。"
                : $"当前模型：{GrammarModelService.NameOf(pick)}，校验通过（{shaTip}{dateTip}）。";
            DeleteGrammarBtn.IsEnabled = true;
            DownloadGrammarBtn.Content = switching
                ? $"换成{GrammarModelService.NameOf(pick)}（{GrammarModelService.SizeOf(pick)}）"
                : "重新下载";
        }
        else if (partSize > 0)
        {
            SetGrammarBadge($"已下载 {partSize / 1024d / 1024d:F0} MB", "WpAmberSoftBrush", "WpAmberBrush");
            GrammarDetailText.Text = "存在未完成的下载，可选择「继续下载语法模型」恢复进度。";
            DeleteGrammarBtn.IsEnabled = true;
            DownloadGrammarBtn.Content = "继续下载语法模型";
            BannerDownloadGrammarBtn.Content = "继续下载语法模型（已缓存，断点续传）";
        }
        else
        {
            SetGrammarBadge("未安装（可选）", "WpGlassBgBrush", "WpTextSecondaryBrush");
            GrammarDetailText.Text = "语法模型未安装。下载后自动启用并重新部署。";
            DeleteGrammarBtn.IsEnabled = false;
            DownloadGrammarBtn.Content = $"下载{GrammarModelService.NameOf(pick)}（{GrammarModelService.SizeOf(pick)}）";
            BannerDownloadGrammarBtn.Content = "去选一个下载";
        }
    }

    private void SyncScope_Click(object sender, RoutedEventArgs e) => System.Windows.MessageBox.Show(
        this,
        "会同步\n· 剪贴板（打开时）\n· 学到的词、不再显示的词\n· 常用语、自定义短语\n" +
        "· 输入方案的设置，比如模糊音、候选个数（只在电脑之间）\n" +
        "· 手动导入词库（开启独立开关后，仅在 Windows 电脑之间同步）\n\n" +
        "不参与同步\n· 候选窗皮肤和字体\n· 快捷键、开机启动、手动导入词库同步开关等本机设置\n\n" +
        "主词库和语法模型需在新设备上另行下载。",
        "同步范围", MessageBoxButton.OK, MessageBoxImage.Information);

    /// <summary>选中、但不一定已经装上的模型；null 是还没动过，跟着装着的那个</summary>
    private GrammarKind? _grammarPick;

    private static string GrammarKindHint(GrammarKind kind)
    {
        var wanxiangDict = WanxiangDictService.IsActive();
        return kind == GrammarKind.Qwen
            ? "约 20 MB，建议搭配雾凇词库。由 LufsX 制作（GPL-3.0），从 GitHub 下载。" +
              (wanxiangDict ? "建议为万象词库搭配万象模型。" : "")
            : "推荐搭配万象词库，约 366 MB，支持国内镜像。作者 amzxyz。";
    }

    private void GrammarKind_Changed(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        _grammarPick = GrammarQwenRadio.IsChecked == true ? GrammarKind.Qwen : GrammarKind.Wanxiang;
        _cachedRemoteGrammar = null;
        RefreshLocalGrammarCard();
    }

    private async void ContextCheck_Changed(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        var on = ContextCheck.IsChecked == true;
        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在重新部署…", isBusy: true, progressPercent: -1);
                RimeConfigService.EnsureSelectAllInstalled();
                ContextLua.Set(on);
                await RimeProcessService.DeployOrThrowAsync();
                SetStatus(on ? "已打开「根据上文调整候选顺序」" : "已关闭「根据上文调整候选顺序」");
            }
            catch (Exception ex)
            {
                SetStatus($"更改失败：{ex.Message}", isError: true);
            }
            RefreshLocalGrammarCard();
        });
    }

    /// <summary>跳转到「词库与联想」页并开始可选语法模型下载（供安装后勾选项复用）</summary>
    public void NavigateToDictAndDownloadGrammar()
    {
        if (!IsLoaded)
        {
            _pendingAutoDownloadGrammar = true;
            return;
        }
        NavDict.IsChecked = true;
        if (!GrammarModelService.IsLocalModelValid())
            _ = StartGrammarDownloadAsync();
    }

    /// <summary>两个模型差十几倍，先让人自己挑</summary>
    private void BannerDownloadGrammar_Click(object sender, RoutedEventArgs e)
    {
        NavDict.IsChecked = true;
        Dispatcher.BeginInvoke(() => GrammarKindRow.BringIntoView(), System.Windows.Threading.DispatcherPriority.Background);
    }

    private bool _staleEngineDismissed;
    private DateTime _staleEngineCheckedAt;

    /// <summary>更新后还挂着旧输入法文件的程序，写出名字来，不然新功能时有时无让人摸不着头脑</summary>
    private async Task RefreshStaleEngineAsync(bool force = false)
    {
        if (!force && (_staleEngineDismissed || DateTime.UtcNow - _staleEngineCheckedAt < TimeSpan.FromSeconds(20))) return;
        _staleEngineCheckedAt = DateTime.UtcNow;
        var names = await Task.Run(StaleEngine.Programs);
        StaleEngineBanner.Visibility = names.Count > 0 && !_staleEngineDismissed ? Visibility.Visible : Visibility.Collapsed;
        if (names.Count > 0)
            StaleEngineText.Text = $"{StaleEngine.Describe(names)}。以上程序仍在使用旧版输入引擎。" +
                "请重新打开相关程序或重启电脑。";
    }

    private async void CheckStaleEngine_Click(object sender, RoutedEventArgs e)
    {
        await RefreshStaleEngineAsync(force: true);
        if (StaleEngineBanner.Visibility != Visibility.Visible) ShowToast("已全部更新");
    }

    private void DismissStaleEngine_Click(object sender, RoutedEventArgs e)
    {
        _staleEngineDismissed = true;
        StaleEngineBanner.Visibility = Visibility.Collapsed;
    }

    private void DismissGrammarBanner_Click(object sender, RoutedEventArgs e)
    {
        _grammarBannerDismissed = true;
        GrammarOptionalBanner.Visibility = Visibility.Collapsed;
    }

    private async void CheckGrammar_Click(object sender, RoutedEventArgs e)
    {
        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在查询最新的语法模型…", isBusy: true, progressPercent: -1);
                var pick = _grammarPick ?? GrammarModelService.InstalledKind() ?? GrammarKind.Wanxiang;
                _cachedRemoteGrammar = await GrammarModelService.FetchRemoteInfoAsync(pick);
                var hasUpd = GrammarModelService.HasUpdateAvailable(_cachedRemoteGrammar);
                var sizeMb = _cachedRemoteGrammar.SizeBytes / 1024d / 1024d;
                if (hasUpd)
                {
                    GrammarDetailText.Text = $"{(GrammarModelService.InstalledKind() is { } now && now != pick ? "可切换至" + GrammarModelService.NameOf(pick) : "有新版本")}：{sizeMb:F0} MB，更新于 {_cachedRemoteGrammar.UpdatedAt}（{_cachedRemoteGrammar.Source}）。";
                    DownloadGrammarBtn.Content = GrammarModelService.IsLocalModelValid()
                        ? GrammarModelService.InstalledKind() == pick ? "更新到最新版" : $"换成{GrammarModelService.NameOf(pick)}（{GrammarModelService.SizeOf(pick)}）"
                        : $"下载{GrammarModelService.NameOf(pick)}（{GrammarModelService.SizeOf(pick)}）";
                    SetStatus("语法模型有新版本", detail: _cachedRemoteGrammar.UpdatedAt);
                    ShowToast("有新版本");
                }
                else
                {
                    GrammarDetailText.Text = $"已是最新版（{sizeMb:F0} MB，更新于 {_cachedRemoteGrammar.UpdatedAt}）。";
                    SetStatus("语法模型已是最新");
                    ShowToast("已是最新版");
                }
            }
            catch (Exception ex)
            {
                SetStatus($"检查失败：{ex.Message}", isError: true);
                ShowToast("检查失败", isError: true);
            }
        });
    }

    private async void DownloadGrammar_Click(object sender, RoutedEventArgs e) =>
        await StartGrammarDownloadAsync();

    private async Task StartGrammarDownloadAsync()
    {
        await RunExclusiveAsync(async () =>
        {
            _grammarDownloadCts?.Cancel();
            _grammarDownloadCts = new CancellationTokenSource();

            DownloadGrammarBtn.IsEnabled = false;
            BannerDownloadGrammarBtn.IsEnabled = false;
            CheckGrammarBtn.IsEnabled = false;
            DeleteGrammarBtn.IsEnabled = false;
            CancelGrammarBtn.Visibility = Visibility.Visible;

            try
            {
                var progress = new Progress<(long Downloaded, long Total, double BytesPerSec, string Stage)>(p =>
                {
                    var pct = p.Total > 0 ? Math.Clamp(p.Downloaded * 100.0 / p.Total, 0, 100) : -1;
                    var speedTxt = p.BytesPerSec > 0 ? $"{p.BytesPerSec / 1024d / 1024d:F1} MB/s" : "";
                    var ratioTxt = p.Total > 0 ? $"已下载 {p.Downloaded / 1024d / 1024d:N0} / {p.Total / 1024d / 1024d:N0} MB" : "";
                    SetStatus(string.IsNullOrEmpty(ratioTxt) ? p.Stage : ratioTxt, isBusy: true, progressPercent: pct, detail: $"{p.Stage} {speedTxt}".Trim());
                    if (!string.IsNullOrEmpty(ratioTxt)) GrammarDetailText.Text = $"{ratioTxt}　{speedTxt}";
                });

                await GrammarModelService.DownloadAndInstallAsync(_cachedRemoteGrammar, progress, _grammarDownloadCts.Token,
                    kind: _grammarPick ?? GrammarModelService.InstalledKind() ?? GrammarKind.Wanxiang);
                _grammarPick = null;
                _rimePrefs = RimeConfigService.LoadPreferences();
                _isBindingUi = true;
                try { GrammarEnabledCheck.IsChecked = _rimePrefs.GrammarEnabled; }
                finally { _isBindingUi = false; }
                RefreshLocalGrammarCard();
                SetStatus("语法模型已下载、自动启用并部署生效", detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast("语法模型已启用");
                if (!IsVisible && System.Windows.Application.Current is App okApp)
                    okApp.ShowTrayNotification("语法模型已就绪", "下载、校验、自动启用和部署都已完成。");
            }
            catch (OperationCanceledException)
            {
                RefreshLocalGrammarCard();
                SetStatus("下载已暂停，进度已保留");
                ShowToast("已暂停，进度已保留");
            }
            catch (Exception ex)
            {
                RefreshLocalGrammarCard();
                SetStatus($"下载失败：{ex.Message}", isError: true);
                ShowToast("下载失败", isError: true);
                if (!IsVisible && System.Windows.Application.Current is App errApp)
                    errApp.ShowTrayNotification("语法模型下载中断", ex.Message, isError: true);
            }
            finally
            {
                DownloadGrammarBtn.IsEnabled = true;
                BannerDownloadGrammarBtn.IsEnabled = true;
                CheckGrammarBtn.IsEnabled = true;
                DeleteGrammarBtn.IsEnabled = GrammarModelService.IsLocalModelValid() || GrammarModelService.GetPendingPartSizeBytes() > 0;
                CancelGrammarBtn.Visibility = Visibility.Collapsed;
            }
        });
    }

    private void CancelGrammar_Click(object sender, RoutedEventArgs e) => _grammarDownloadCts?.Cancel();

    private async void DeleteGrammar_Click(object sender, RoutedEventArgs e)
    {
        var answer = System.Windows.MessageBox.Show(
            this,
            $"会暂停输入法服务，删除本地语法模型（{GrammarModelService.GetLocalModelSizeBytes() / 1024d / 1024d:F0} MB）和没下完的缓存，然后重新部署。删除后输入法仍可正常使用，需要时可随时再下载。",
            "卸载语法模型",
            MessageBoxButton.YesNo,
            MessageBoxImage.Warning);
        if (answer != MessageBoxResult.Yes) return;

        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在卸载语法模型…", isBusy: true, progressPercent: -1);
                await GrammarModelService.DeleteLocalModelAsync();
                _rimePrefs = RimeConfigService.LoadPreferences();
                _isBindingUi = true;
                try { GrammarEnabledCheck.IsChecked = _rimePrefs.GrammarEnabled; }
                finally { _isBindingUi = false; }
                RefreshLocalGrammarCard();
                SetStatus("语法模型已卸载");
                ShowToast("已卸载");
            }
            catch (Exception ex)
            {
                SetStatus($"卸载失败：{ex.Message}", isError: true);
                ShowToast("卸载失败", isError: true);
            }
        });
    }

    /// <summary>按磁盘上的真实状态显示当前词库，并同步更新「关于」与方案文案</summary>
    private void RefreshPinyinDictUi()
    {
        var prev = _isBindingUi;
        _isBindingUi = true;
        try
        {
            var wanxiang = WanxiangDictService.IsActive();
            DictWanxiangRadio.IsChecked = wanxiang;
            DictRimeIceRadio.IsChecked = !wanxiang;
            SetRowAvailable(DeleteWanxiangRow, !wanxiang && WanxiangDictService.IsDownloaded());
            PinyinDictRow.Hint = wanxiang
                ? "当前使用万象词库，建议搭配语法模型（amzxyz，CC BY 4.0，已移除声调）"
                : "切换至万象需下载约 26 MB，已学词保留。";
            LicenseDictRun.Text = wanxiang
                ? "词库与方案：万象拼音词库（amzxyz，CC BY 4.0）与全拼、多种双拼方案"
                : "词库与方案：雾凇拼音 rime-ice（全拼、多种双拼、英文混输）";
            if (AppUpdateInfoText.Text.StartsWith("自带输入引擎", StringComparison.Ordinal))
            {
                AppUpdateInfoText.Text = wanxiang
                    ? "自带输入引擎、全拼与多种双拼方案（当前使用万象词库），可选下载万象语法模型。"
                    : "自带输入引擎、雾凇词库与多种双拼方案，可选下载万象词库与语法模型。";
            }
            BuildSchemaChoices(_rimePrefs.PrimarySchema);
            BuildUserDictRows();
            UpdateRowSeparators();
        }
        finally { _isBindingUi = prev; }
    }

    /// <summary>列出自己导入的词库，每份能停用、删除</summary>
    private void BuildUserDictRows()
    {
        UserDictList.Children.Clear();
        var dicts = UserDictService.List();
        foreach (var d in dicts)
        {
            var toggle = new CheckBox { Style = (Style)FindResource("PillSwitchStyle"), IsChecked = d.Enabled, Margin = new Thickness(12, 0, 0, 0) };
            var delete = new Button { Style = (Style)FindResource("GhostButtonStyle"), Content = "删除" };
            toggle.Click += async (_, _) =>
            {
                var on = toggle.IsChecked == true;
                await ChangeUserDictsAsync(() => UserDictService.SetEnabled(d.Name, on), on ? $"已启用「{d.Name}」" : $"已停用「{d.Name}」");
            };
            delete.Click += async (_, _) =>
            {
                if (MessageBox.Show(this, $"删除「{d.Name}」？保留原文件，可重新导入。", "删除词库",
                        MessageBoxButton.OKCancel, MessageBoxImage.Question) != MessageBoxResult.OK) return;
                await ChangeUserDictsAsync(() => UserDictService.Delete(d.Name), $"已删除「{d.Name}」");
            };
            var buttons = new StackPanel { Orientation = Orientation.Horizontal };
            buttons.Children.Add(delete);
            buttons.Children.Add(toggle);
            UserDictList.Children.Add(new Theme.SettingRow { Title = d.Name, Hint = DictSize(d.Words, d.Codes), Content = buttons });
        }
        CodePlaceRow.Visibility = dicts.Any(d => d.Enabled && d.Codes > 0) ? Visibility.Visible : Visibility.Collapsed;
        var place = UserDictService.Place;
        foreach (var r in new[] { CodePlaceAutoRadio, CodePlaceFirstRadio, CodePlaceSecondRadio }) r.IsChecked = (string)r.Tag == place;
    }

    private static string DictSize(int words, int codes) => (words, codes) switch
    {
        (_, 0) => $"{words} 个词",
        (0, _) => $"{codes} 个字词，要打完整的编码",
        _ => $"{words} 个词，另有 {codes} 个要打完整的编码"
    };

    private async void ImportDict_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "导入词库",
            Filter = "词库 (*.scel;*.txt;*.ini;*.yaml)|*.scel;*.txt;*.ini;*.yaml;*.yml|所有文件 (*.*)|*.*",
            Multiselect = true
        };
        if (dlg.ShowDialog(this) != true) return;
        var done = "";
        await ChangeUserDictsAsync(() =>
        {
            int words = 0, codes = 0;
            foreach (var f in dlg.FileNames)
            {
                UserDictText.Report r;
                try { r = UserDictService.Import(f).Report; }
                catch (Exception ex) when (ex is not OutOfMemoryException) { throw new InvalidDataException($"「{Path.GetFileName(f)}」{ex.Message}", ex); }
                words += r.Words;
                codes += r.Codes;
            }
            done = $"已导入 {DictSize(words, codes)}";
        }, null, () => done);
    }

    private async Task ChangeUserDictsAsync(Action change, string? done, Func<string>? doneLater = null)
    {
        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在处理词库…", isBusy: true, progressPercent: -1);
                try { await Task.Run(change); }
                finally { await Task.Run(UserDictService.Rebuild); } // 一次选了几个、后面的失败时，前面的照样能用
                await RimeProcessService.DeployOrThrowAsync();
                var text = doneLater?.Invoke() ?? done!;
                SetStatus(text, detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast(text);
            }
            catch (Exception ex)
            {
                SetStatus($"词库配置失败：{ex.Message}", isError: true);
                ShowToast("词库配置失败", isError: true);
            }
        });
        RefreshPinyinDictUi();
    }

    private void CodePlace_Changed(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded || sender is not RadioButton { Tag: string place }) return;
        try { UserDictService.Place = place; }
        catch (Exception ex) { SetStatus($"更改失败：{ex.Message}", isError: true); }
    }

    private async void PinyinDict_Changed(object sender, RoutedEventArgs e)
    {
        if (_isBindingUi || !IsLoaded) return;
        var toWanxiang = DictWanxiangRadio.IsChecked == true;
        if (toWanxiang == WanxiangDictService.IsActive()) return;
        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus(toWanxiang ? "正在切换至万象词库…" : "正在切换至雾凇词库…", isBusy: true, progressPercent: -1);
                if (toWanxiang)
                {
                    var progress = new Progress<(long Done, string Stage)>(p =>
                        SetStatus(p.Stage, isBusy: true,
                            progressPercent: p.Done < WanxiangDictService.DownloadSize ? p.Done * 100.0 / WanxiangDictService.DownloadSize : -1,
                            detail: $"{p.Done / 1024d / 1024d:F0} / {WanxiangDictService.DownloadSize / 1024d / 1024d:F0} MB"));
                    await WanxiangDictService.EnableAsync(progress, CancellationToken.None);
                }
                else await WanxiangDictService.DisableAsync(delete: false);
                var name = toWanxiang ? "万象" : "雾凇";
                SetStatus($"已切换至{name}词库", detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast($"已切换至{name}词库");
            }
            catch (Exception ex)
            {
                SetStatus($"切换词库失败：{ex.Message}", isError: true);
                ShowToast("切换词库失败，仍用原来的词库", isError: true);
            }
        });
        // 有别的任务占着或失败时，按钮回到真实状态
        RefreshPinyinDictUi();
    }

    private async void DeleteWanxiang_Click(object sender, RoutedEventArgs e)
    {
        await RunExclusiveAsync(async () =>
        {
            try
            {
                await WanxiangDictService.DisableAsync(delete: true);
                ShowToast("已删除万象词库文件");
            }
            catch (Exception ex) { SetStatus($"删除失败：{ex.Message}", isError: true); }
        });
        RefreshPinyinDictUi();
    }

    private void CheckAllUpdates_Click(object sender, RoutedEventArgs e)
    {
        if (CheckAllUpdatesWindow.Run(this))
            LoadAllStateIntoUi();
    }

    private async void CheckDictUpdate_Click(object sender, RoutedEventArgs e)
    {
        var isWanxiang = WanxiangDictService.IsActive();
        await RunExclusiveAsync(async () =>
        {
            try
            {
                if (isWanxiang)
                {
                    SetStatus("正在检查万象词库更新…", isBusy: true, progressPercent: -1);
                    var remote = await WanxiangDictService.CheckUpdateAsync();
                    if (!WanxiangDictService.HasUpdateAvailable(remote))
                    {
                        SetStatus($"万象词库已是最新（v{remote.Version}）");
                        ShowToast("万象词库已是最新");
                        return;
                    }
                    var ask = MessageBox.Show(this, $"发现新版万象词库 v{remote.Version}，现在下载并更新吗？（校验摘要，失败会自动回滚）",
                        "更新万象词库", MessageBoxButton.YesNo, MessageBoxImage.Question);
                    if (ask != MessageBoxResult.Yes) return;
                    var prog = new Progress<(long Done, string Stage)>(p => SetStatus(p.Stage, isBusy: true, progressPercent: -1));
                    await WanxiangDictService.UpdateFromReleaseAsync(remote, prog);
                    SetStatus($"万象词库已更新到 v{remote.Version}", detail: DateTime.Now.ToString("HH:mm:ss"));
                    ShowToast($"万象词库已更新到 v{remote.Version}");
                }
                else
                {
                    SetStatus("正在检查雾凇词库更新…", isBusy: true, progressPercent: -1);
                    var remote = await RimeIceDictUpdater.CheckUpdateAsync();
                    if (!RimeIceDictUpdater.HasUpdateAvailable(remote))
                    {
                        SetStatus($"雾凇词库已是最新（{remote.TagName}）");
                        ShowToast("雾凇词库已是最新");
                        return;
                    }
                    var ask = MessageBox.Show(this, $"更新雾凇词库至 {remote.TagName}？下载大小 {remote.TotalBytes / 1048576.0:0.#} MB。\n\n仅更新官方词库，保留设置和已学习词条。",
                        "更新雾凇词库", MessageBoxButton.YesNo, MessageBoxImage.Question);
                    if (ask != MessageBoxResult.Yes) return;
                    var prog = new Progress<string>(msg => SetStatus(msg, isBusy: true, progressPercent: -1));
                    await RimeIceDictUpdater.UpdateFromReleaseAsync(remote, prog);
                    SetStatus($"雾凇词库已更新（{remote.TagName}）", detail: DateTime.Now.ToString("HH:mm:ss"));
                    ShowToast("雾凇词库已更新");
                }
            }
            catch (Exception ex)
            {
                SetStatus($"词库没更新成：{NetErrors.Describe(ex)}", isError: true);
                ShowToast("词库更新失败", isError: true);
            }
        });
    }

    private void OpenRimeFolder_Click(object sender, RoutedEventArgs e)
    {
        Directory.CreateDirectory(Paths.RimeUserDir);
        OpenExternal("explorer.exe", $"\"{Paths.RimeUserDir}\"");
    }

    private void EditFullPhrase_Click(object sender, RoutedEventArgs e) => OpenPhraseFile("custom_phrase.txt");

    private void EditDoublePhrase_Click(object sender, RoutedEventArgs e) => OpenPhraseFile("custom_phrase_double.txt");

    private void EditCompletions_Click(object sender, RoutedEventArgs e)
    {
        var win = new CompletionsWindow { Owner = this };
        win.ShowDialog();
    }

    private void ManageLearnedWords_Click(object sender, RoutedEventArgs e)
    {
        var win = new LearnedWordsWindow { Owner = this };
        win.ShowDialog();
    }

    /// <summary>用系统默认程序打开；没有关联程序或被拦住时提示一句</summary>
    private void OpenExternal(string target, string? arguments = null)
    {
        try
        {
            Process.Start(new ProcessStartInfo(target, arguments ?? "") { UseShellExecute = true });
        }
        catch (Exception ex)
        {
            ShowToast("打不开：" + ex.Message, isError: true);
        }
    }

    private void OpenPhraseFile(string fileName)
    {
        RimeConfigService.EnsureCustomPhrasePlaceholders();
        var path = Path.Combine(Paths.RimeUserDir, fileName);
        OpenExternal(path);
    }

    #endregion

    #region 高级与关于

    private async void RemoveMsPinyin_Click(object sender, RoutedEventArgs e)
    {
        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在移除微软拼音…", isBusy: true, progressPercent: -1);
                var removed = await RimeProcessService.RemoveMicrosoftPinyinAsync();
                await RefreshSystemAsyncState();
                var msg = removed switch
                {
                    RimeProcessService.MsPinyinRemoval.Removed => "已移除微软拼音",
                    RimeProcessService.MsPinyinRemoval.OnlyOne => "中文下只有微软拼音一个输入法，没有移除。先在 Windows 设置里添加 Ifboard",
                    _ => "没有检测到微软拼音"
                };
                SetStatus(msg);
                ShowToast(msg);
            }
            catch (Exception ex)
            {
                SetStatus($"移除失败：{ex.Message}", isError: true);
                ShowToast("移除失败", isError: true);
            }
        });
    }

    private async void RestartWeasel_Click(object sender, RoutedEventArgs e)
    {
        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在重启输入法服务…", isBusy: true, progressPercent: -1);
                await RimeProcessService.StopEngineAsync();
                await RimeProcessService.EnsureEngineRunningAsync();
                SetStatus("输入法服务已重启", detail: DateTime.Now.ToString("HH:mm:ss"));
                ShowToast("已重启");
            }
            catch (Exception ex)
            {
                SetStatus($"重启失败：{ex.Message}", isError: true);
                ShowToast("重启失败", isError: true);
            }
        });
    }

    private async void CheckAppUpdate_Click(object sender, RoutedEventArgs e)
    {
        string? pendingUrl = null;
        string? pendingMsg = null;

        await RunExclusiveAsync(async () =>
        {
            try
            {
                SetStatus("正在检查新版本…", isBusy: true, progressPercent: -1);
                var (_, msg, url) = await WebDavService.CheckAppReleaseAsync();
                AppUpdateInfoText.Text = msg;
                SetStatus(msg);
                pendingUrl = url;
                pendingMsg = msg;
                if (string.IsNullOrEmpty(url)) ShowToast("已是最新版");
            }
            catch (Exception ex)
            {
                SetStatus($"检查失败：{ex.Message}", isError: true);
                ShowToast("检查失败", isError: true);
            }
        });

        if (!string.IsNullOrEmpty(pendingUrl))
        {
            var open = System.Windows.MessageBox.Show(this, $"{pendingMsg}\n\n打开 GitHub 发布页？", "Ifboard 新版本",
                MessageBoxButton.YesNo, MessageBoxImage.Information);
            if (open == MessageBoxResult.Yes)
                OpenExternal(pendingUrl);
        }
    }

    private void OpenGithub_Click(object sender, RoutedEventArgs e) =>
        OpenExternal(WebDavService.ProjectHomeUrl);

    #endregion

    protected override void OnClosing(System.ComponentModel.CancelEventArgs e)
    {
        // 关窗前把还没来得及部署的改动立刻写下去
        if (!e.Cancel && (_rimePending || _skinPending))
        {
            _rimeApplyTimer.Stop();
            _skinApplyTimer.Stop();
            if (_rimePending) _ = ApplyRimeNowAsync();
            if (_skinPending) _ = ApplySkinNowAsync();
        }
        base.OnClosing(e);
    }
}
