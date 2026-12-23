using System.Collections.ObjectModel;
using System.Windows;
using System.Windows.Controls;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// 管理自动学到的词：分「中文」「英文」「已忘记」三页，前两页可以删除，第三页可以恢复。
/// · 中文：来自 Rime 用户词库快照（ChineseUserDictService），删除靠负次数快照合并；
/// · 英文：来自 ifb_learn 快照（LearnedWordsService），删除后写入共享屏蔽表，跨设备同步不会恢复。
/// </summary>
public partial class LearnedWordsWindow : Window
{
    private sealed class WordRow
    {
        public required string Word { get; init; }
        public required int Count { get; init; }
        public bool Forgotten { get; init; }
        public string Detail => $"用过 {Count} 次";
        public Visibility DetailVisibility => Forgotten ? Visibility.Collapsed : Visibility.Visible;
        public Visibility DeleteVisibility => Forgotten ? Visibility.Collapsed : Visibility.Visible;
        public Visibility RestoreVisibility => Forgotten ? Visibility.Visible : Visibility.Collapsed;
    }

    private readonly ObservableCollection<WordRow> _visible = new();
    private List<WordRow> _all = new();
    private bool _isChinese = true;
    private bool _isForgotten;
    private bool _deleting;
    private int _loadSeq;

    public LearnedWordsWindow()
    {
        InitializeComponent();
        Theme.WindowReveal.Attach(this);
        WordList.ItemsSource = _visible;
        Loaded += (_, _) => SwitchTab(chinese: true);
    }

    private void LangTab_Checked(object sender, RoutedEventArgs e)
    {
        if (!IsLoaded) return;
        SwitchTab(chinese: TabChineseRadio.IsChecked == true, forgotten: TabForgottenRadio.IsChecked == true);
    }

    private void SwitchTab(bool chinese, bool forgotten = false)
    {
        _isChinese = chinese;
        _isForgotten = forgotten;
        TabHintText.Text = forgotten
            ? "选词时按 Ctrl+Delete 忘记的词，还有在「英文」页删掉的词。它们不再出现在候选里，点「恢复」就能重新用。"
            : chinese
            ? "打过的中文词会越用越靠前。删掉后不再优先出现，其他设备同步后也会删掉；以后再打会重新学。"
            : "英文和字母数字词打过 2 次就会出现在补全里。删掉后不再学习，其他设备同步后也一样。";
        _all = [];
        ApplyFilter();
        _ = ReloadAsync(allowStaleSync: chinese);
    }

    private async Task ReloadAsync(bool allowStaleSync)
    {
        var seq = ++_loadSeq;
        var zh = _isChinese;
        var forgotten = _isForgotten;
        CountText.Text = "正在读取…";
        EmptyHint.Visibility = Visibility.Collapsed;

        if (forgotten)
        {
            var words = await Task.Run(() => LearnedWordsService.ReadBlocked(Paths.RimeUserDir)
                .OrderBy(w => w, StringComparer.CurrentCultureIgnoreCase)
                .Select(w => new WordRow { Word = w, Count = 0, Forgotten = true }).ToList());
            if (seq != _loadSeq || !_isForgotten) return;
            _all = words;
            ApplyFilter();
            return;
        }

        var syncRoot = WebDavService.GetSyncRoot();
        var deviceId = WebDavService.ResolveDeviceId(syncRoot);
        var ownDir = ChineseUserDictService.OwnDir(syncRoot, deviceId);

        var loaded = await Task.Run(() => LoadRows(zh, syncRoot, ownDir));
        if (seq != _loadSeq || zh != _isChinese || _isForgotten) return;
        _all = loaded;
        ApplyFilter();

        if (zh && allowStaleSync && await Task.Run(() => ChineseUserDictService.IsStale(Paths.RimeUserDir, ownDir)))
        {
            if (seq != _loadSeq || !_isChinese) return;
            CountText.Text = "正在整理最近打的词…";
            await App.OperationGate.WaitAsync();
            try
            {
                await RimeProcessService.SyncAsync();
            }
            catch
            {
                // 导出失败时保留已有列表
            }
            finally
            {
                App.OperationGate.Release();
            }

            if (seq != _loadSeq || !_isChinese) return;
            _all = await Task.Run(() => LoadRows(true, syncRoot, ownDir));
            ApplyFilter();
        }
    }

    private static List<WordRow> LoadRows(bool chinese, string syncRoot, string ownDir)
    {
        if (chinese)
        {
            return ChineseUserDictService.List(ownDir)
                .Select(w => new WordRow { Word = w.Text, Count = w.Count })
                .ToList();
        }

        return LearnedWordsService.ListLearned(Paths.RimeUserDir, syncRoot)
            .Select(w => new WordRow { Word = w.Word, Count = w.Count })
            .ToList();
    }

    private void ApplyFilter()
    {
        var query = FilterBox.Text?.Trim() ?? "";
        _visible.Clear();
        foreach (var item in _all)
        {
            if (query.Length > 0 && !item.Word.Contains(query, StringComparison.OrdinalIgnoreCase))
                continue;
            _visible.Add(item);
        }

        var canClear = !_isChinese && !_isForgotten && _all.Count > 0;
        ClearAllBtn.Visibility = canClear ? Visibility.Visible : Visibility.Collapsed;
        ClearAllBtn.IsEnabled = canClear && !_deleting;
        CountText.Text = _all.Count == 0
            ? "共 0 个词"
            : (query.Length > 0 ? $"显示 {_visible.Count} / {_all.Count} 个" : _isForgotten ? $"共 {_all.Count} 个词" : $"共 {_all.Count} 个词，常用的在前");

        if (_visible.Count == 0)
        {
            EmptyHint.Text = _all.Count > 0
                ? "没有找到匹配的词"
                : _isForgotten
                    ? "没有忘记过的词\n选词时把高亮移到不想要的词上，按 Ctrl+Delete"
                : (_isChinese
                    ? "还没有中文词\n打几句话再回来看看"
                    : "还没有英文词\n常打的新词（如 Ifboard）会自动记在这里");
            EmptyHint.Visibility = Visibility.Visible;
        }
        else
        {
            EmptyHint.Visibility = Visibility.Collapsed;
        }
    }

    private void FilterBox_TextChanged(object sender, TextChangedEventArgs e) => ApplyFilter();

    private void Refresh_Click(object sender, RoutedEventArgs e) => _ = ReloadAsync(allowStaleSync: _isChinese);

    private async void DeleteWord_Click(object sender, RoutedEventArgs e)
    {
        if (_deleting) return;
        if (sender is not Button { Tag: string word } || string.IsNullOrWhiteSpace(word)) return;

        _deleting = true;
        var zh = _isChinese;
        RefreshBtn.IsEnabled = false;
        ClearAllBtn.IsEnabled = false;
        if (zh) CountText.Text = $"正在删除「{word}」…";

        try
        {
            bool ok;
            if (zh)
            {
                var syncRoot = WebDavService.GetSyncRoot();
                var deviceId = WebDavService.ResolveDeviceId(syncRoot);
                await App.OperationGate.WaitAsync();
                try
                {
                    ok = await ChineseUserDictService.DeleteAsync(syncRoot, deviceId, word);
                }
                finally
                {
                    App.OperationGate.Release();
                }
            }
            else
            {
                LearnedWordsService.BlockWords(Paths.RimeUserDir, [word]);
                ok = true;
            }

            if (zh == _isChinese && !_isForgotten)
            {
                if (ok)
                {
                    _all.RemoveAll(x => string.Equals(x.Word, word, zh ? StringComparison.Ordinal : StringComparison.OrdinalIgnoreCase));
                    ApplyFilter();
                }
                else
                {
                    ApplyFilter();
                    if (IsLoaded) MessageBox.Show(this, $"没能删掉「{word}」，请稍后再试。", "学到的词", MessageBoxButton.OK, MessageBoxImage.Warning);
                }
            }
        }
        catch (Exception ex)
        {
            if (zh == _isChinese) ApplyFilter();
            if (IsLoaded) MessageBox.Show(this, $"删除失败：{ex.Message}", "学到的词", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
        finally
        {
            _deleting = false;
            RefreshBtn.IsEnabled = true;
            ClearAllBtn.IsEnabled = !_isChinese && !_isForgotten && _all.Count > 0;
        }
    }

    private void RestoreWord_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: string word } || string.IsNullOrWhiteSpace(word)) return;
        try
        {
            LearnedWordsService.UnblockWord(Paths.RimeUserDir, word);
            if (!_isForgotten) return;
            _all.RemoveAll(x => string.Equals(x.Word, word, StringComparison.OrdinalIgnoreCase));
            ApplyFilter();
        }
        catch (Exception ex)
        {
            if (IsLoaded)
                if (IsLoaded) MessageBox.Show(this, $"恢复失败：{ex.Message}", "学到的词", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }

    private void ClearAll_Click(object sender, RoutedEventArgs e)
    {
        if (_isChinese || _isForgotten || _all.Count == 0 || _deleting) return;
        var res = MessageBox.Show(
            this,
            $"确定清除全部 {_all.Count} 个英文词吗？\n\n清除后这些词以后都不再学习和补全，并会同步到其他设备。中文词不受影响。",
            "清除全部英文词",
            MessageBoxButton.YesNo,
            MessageBoxImage.Warning);
        if (res != MessageBoxResult.Yes) return;

        try
        {
            LearnedWordsService.ClearAllLearned(Paths.RimeUserDir, WebDavService.GetSyncRoot());
            _all.Clear();
            ApplyFilter();
        }
        catch (Exception ex)
        {
            if (IsLoaded) MessageBox.Show(this, $"清除失败：{ex.Message}", "学到的词", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }
}
