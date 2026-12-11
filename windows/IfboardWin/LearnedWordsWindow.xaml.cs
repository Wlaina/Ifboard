using System.Collections.ObjectModel;
using System.Windows;
using System.Windows.Controls;
using IfboardWin.Services;

namespace IfboardWin;

/// <summary>
/// 管理自动学到的词：展示 sync/*/ifb_learn.userdb.txt 中未屏蔽的词条，
/// 支持单个删除或全部清除（写入共享屏蔽表 ifb_learn_block.txt）。
/// </summary>
public partial class LearnedWordsWindow : Window
{
    private sealed class WordRow
    {
        public required string Word { get; init; }
        public required int Count { get; init; }
        public string Detail => $"使用 {Count} 次";
    }

    private readonly ObservableCollection<WordRow> _visible = new();
    private List<LearnedWordsService.LearnedWordEntry> _all = new();

    public LearnedWordsWindow()
    {
        InitializeComponent();
        WordList.ItemsSource = _visible;
        Reload();
    }

    private void Reload()
    {
        _all = LearnedWordsService.ListLearned(Paths.RimeUserDir).ToList();
        ApplyFilter();
    }

    private void ApplyFilter()
    {
        var query = FilterBox.Text?.Trim() ?? "";
        _visible.Clear();
        foreach (var item in _all)
        {
            if (query.Length > 0 && !item.Word.Contains(query, StringComparison.OrdinalIgnoreCase))
                continue;
            _visible.Add(new WordRow { Word = item.Word, Count = item.Count });
        }

        ClearAllBtn.IsEnabled = _all.Count > 0;
        CountText.Text = _all.Count == 0
            ? "共 0 个词"
            : (query.Length > 0 ? $"显示 {_visible.Count} / {_all.Count} 个" : $"共 {_all.Count} 个词");

        if (_visible.Count == 0)
        {
            EmptyHint.Text = _all.Count == 0
                ? "还没有可显示的学词条目。\n本机刚学到的新词会在下一次同步导出快照后出现在这里。"
                : "没有匹配的词条。";
            EmptyHint.Visibility = Visibility.Visible;
        }
        else
        {
            EmptyHint.Visibility = Visibility.Collapsed;
        }
    }

    private void FilterBox_TextChanged(object sender, TextChangedEventArgs e) => ApplyFilter();

    private void Refresh_Click(object sender, RoutedEventArgs e) => Reload();

    private void DeleteWord_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: string word } || string.IsNullOrWhiteSpace(word)) return;
        try
        {
            LearnedWordsService.BlockWords(Paths.RimeUserDir, [word]);
            _all.RemoveAll(x => string.Equals(x.Word, word, StringComparison.OrdinalIgnoreCase));
            ApplyFilter();
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, $"写入屏蔽表失败：{ex.Message}", "学到的词", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }

    private void ClearAll_Click(object sender, RoutedEventArgs e)
    {
        if (_all.Count == 0) return;
        var res = MessageBox.Show(
            this,
            $"确定要把这 {_all.Count} 个学到的词全部加入共享屏蔽表吗？\n\n屏蔽后它们将不再参与补全或重新学习，下次同步后其他设备也会生效。",
            "清除全部学到的词",
            MessageBoxButton.YesNo,
            MessageBoxImage.Warning);
        if (res != MessageBoxResult.Yes) return;

        try
        {
            LearnedWordsService.ClearAllLearned(Paths.RimeUserDir);
            _all.Clear();
            ApplyFilter();
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, $"清除失败：{ex.Message}", "学到的词", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }
}
