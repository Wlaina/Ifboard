namespace IfboardWin.Services;

/// <summary>一次复制好几个文件时的规则：最多同步几个、断开过的手机要补发哪些</summary>
public static class ClipBatch
{
    public const int DefaultLimit = 5;
    public const int MaxLimit = 50;
    public static readonly int[] Choices = [1, 3, 5, 10, 20, 30, 50];

    /// <summary>设置文件里写了 0 或离谱的数也不能出问题</summary>
    public static int Normalize(int limit) => limit <= 0 ? DefaultLimit : Math.Min(limit, MaxLimit);

    /// <summary>
    /// 要补发给一台设备的记录（<paramref name="history"/> 从旧到新）：它上次收到的那条之后的全部；
    /// 不认识它的记录时只补最新一条。最新一条是和别的文件一起复制的，就把那一批里它没收到的也补上。
    /// </summary>
    /// <param name="got">它说自己收到过的编号；旧版手机不带，为 null</param>
    public static List<T> Missed<T>(IReadOnlyList<T> history, Func<T, string> id, Func<T, string?> batch, string? last, ISet<string>? got)
    {
        if (history.Count == 0) return [];
        var idx = -1;
        for (var i = 0; i < history.Count; i++)
            if (id(history[i]) == last) idx = i;
        var from = idx >= 0 ? idx + 1 : history.Count - 1;
        var newest = batch(history[^1]);
        // 旧版手机没说收到过哪些：认得它的进度时照旧，不然每次连上都会重发整批
        var fillBatch = newest != null && (got != null || idx < 0);
        var list = new List<T>();
        for (var i = 0; i < history.Count; i++)
        {
            var it = history[i];
            if (i < from && !(fillBatch && batch(it) == newest)) continue;
            if (id(it) == last || got?.Contains(id(it)) == true) continue;
            list.Add(it);
        }
        return list;
    }

    public static HashSet<string>? ParseGot(string? s) =>
        s == null ? null : s.Split(',', StringSplitOptions.RemoveEmptyEntries).ToHashSet();
}
