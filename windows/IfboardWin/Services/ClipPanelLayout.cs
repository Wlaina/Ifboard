namespace IfboardWin.Services;

/// <summary>剪贴板面板的布局：在屏幕哪里弹出、固定的条目放在哪一边、面板多大、方向键怎么走</summary>
public static class ClipPanelLayout
{
    public const string Right = "right", Left = "left", Top = "top", Bottom = "bottom";
    public const string Small = "small", Standard = "standard", Large = "large";

    /// <summary>固定专区并排放时的宽度，和它跟「最近」之间的空隙</summary>
    public const double PinWidth = 292, Gap = 14;

    public static string Place(string? saved) => saved is Left or Top or Bottom ? saved : Right;
    public static string Size(string? saved) => saved is Small or Large ? saved : Standard;

    public const string Cursor = "cursor";

    /// <summary>面板在哪里弹出：鼠标旁，或当前屏幕的固定位置</summary>
    public static readonly (string Tag, string Label)[] Spots =
    [
        (Cursor, "鼠标旁边（默认）"), ("center", "屏幕中间"),
        ("top-left", "左上角"), ("top", "上方中间"), ("top-right", "右上角"),
        ("left", "左侧中间"), ("right", "右侧中间"),
        ("bottom-left", "左下角"), ("bottom", "下方中间"), ("bottom-right", "右下角")
    ];

    public static string Spot(string? saved) => Spots.Any(s => s.Tag == saved) ? saved! : Cursor;

    /// <summary>
    /// 窗口左上角的位置，单位是物理像素。工作区不含任务栏，所以贴着下边也不会被它盖住。
    /// 放不下时优先保证左上角看得见。
    /// </summary>
    public static (double X, double Y) Origin(string spot, (double L, double T, double R, double B) work, double w, double h, double cursorX, double cursorY)
    {
        double x, y;
        if (spot == Cursor)
        {
            x = cursorX - 20;
            y = cursorY + 12 + h > work.B ? cursorY - h - 12 : cursorY + 12;
        }
        else
        {
            x = spot.EndsWith("left") ? work.L : spot.EndsWith("right") ? work.R - w : (work.L + work.R - w) / 2;
            y = spot.StartsWith("top") ? work.T : spot.StartsWith("bottom") ? work.B - h : (work.T + work.B - h) / 2;
        }
        return (Math.Max(work.L, Math.Min(x, work.R - w)), Math.Max(work.T, Math.Min(y, work.B - h)));
    }

    public static bool SideBySide(string place) => place is Right or Left;

    /// <summary>窗口大小；没有固定的条目，或者固定的放在上下时，只要「最近」那么宽</summary>
    public static (double Width, double Height) WindowSize(string place, string size, bool hasPins)
    {
        var (recent, height) = size switch
        {
            Small => (400d, 480d),
            Large => (620d, 800d),
            _ => (494d, 640d)
        };
        return (hasPins && SideBySide(place) ? recent + Gap + PinWidth : recent, height);
    }

    /// <summary>左右两栏时上下键只在本栏里走；上下排列时两块连着走，从一块的末尾进到另一块</summary>
    public static (bool OnPins, int Index) Step(string place, bool onPins, int index, int delta, int recent, int pins)
    {
        var count = onPins ? pins : recent;
        if (SideBySide(place) || recent == 0 || pins == 0)
            return (onPins, count == 0 ? -1 : Math.Clamp(index + delta, 0, count - 1));
        var pinsFirst = place == Top;
        var first = pinsFirst ? pins : recent;
        var at = Math.Clamp((onPins == pinsFirst ? 0 : first) + index + delta, 0, recent + pins - 1);
        return at < first ? (pinsFirst, at) : (!pinsFirst, at - first);
    }

    /// <summary>按 ← 或 → 该到哪一块；上下排列时两个键都是换到另一块</summary>
    public static bool Sideways(string place, bool onPins, bool rightKey) => place switch
    {
        Right => rightKey,
        Left => !rightKey,
        _ => !onPins
    };
}
