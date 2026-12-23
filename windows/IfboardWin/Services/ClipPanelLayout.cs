namespace IfboardWin.Services;

/// <summary>剪贴板面板的布局：固定的条目放在哪一边、面板多大、方向键怎么走</summary>
public static class ClipPanelLayout
{
    public const string Right = "right", Left = "left", Top = "top", Bottom = "bottom";
    public const string Small = "small", Standard = "standard", Large = "large";

    /// <summary>固定专区并排放时的宽度，和它跟「最近」之间的空隙</summary>
    public const double PinWidth = 292, Gap = 14;

    public static string Place(string? saved) => saved is Left or Top or Bottom ? saved : Right;
    public static string Size(string? saved) => saved is Small or Large ? saved : Standard;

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
