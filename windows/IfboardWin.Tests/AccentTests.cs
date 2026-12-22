using System.Windows.Media;
using IfboardWin.Models;
using IfboardWin.Theme;
using Xunit;

namespace IfboardWin.Tests;

public class AccentTests
{
    [Fact]
    public void EveryAccentStaysReadableInLightAndDark()
    {
        foreach (var dark in new[] { false, true })
        {
            var card = WarmPaperPalette.ParseColor(dark ? WarmPaperPalette.CardDark : WarmPaperPalette.CardLight);
            // 自己调的最容易出问题：和卡片一样的颜色、纯黑、纯白
            var customs = new[] { "#EFE9DE", "#282623", "#000000", "#FFFFFF", "#FFFF00" };
            foreach (var a in Accent.All)
            foreach (var custom in a.Id == Accent.Custom ? customs : ["#CC785C"])
            {
                var t = a.TonesFor(custom, dark);
                Assert.True(Accent.Contrast(t.Fill, card) >= 1.4, $"{a.Name} {custom} 按钮看不清");
                Assert.True(Accent.Contrast(t.On, t.Fill) >= 2.9, $"{a.Name} {custom} 按钮上的字看不清");
                Assert.True(Accent.Contrast(t.Ink, card) >= (a.InkLight.Length > 0 ? 4 : 4.5), $"{a.Name} {custom} 文字看不清");
            }
        }
    }

    [Fact]
    public void DefaultAccentMatchesAndroid()
    {
        var t = Accent.Resolve(new AppSettings(), dark: false);
        Assert.Equal(("#CC785C", "#FFFFFF", "#A9583E"), (Accent.Hex(t.Fill), Accent.Hex(t.On), Accent.Hex(t.Ink)));
    }

    [Fact]
    public void UnknownAccentFallsBackToDefault() => Assert.Equal(Accent.DefaultId, Accent.Of("nope").Id);

    [Fact]
    public void ColorPickerRoundTrips()
    {
        foreach (var hex in new[] { "#CC785C", "#4F7CAC", "#000000", "#FFFFFF", "#FF0000", "#00FF7F", "#8468B0" })
        {
            var (h, s, v) = ColorPicker.ToHsv(Accent.TryParse(hex)!.Value);
            Assert.Equal(hex, Accent.Hex(ColorPicker.FromHsv(h, s, v)));
        }
        Assert.Null(Accent.TryParse("#12345"));
        Assert.Null(Accent.TryParse("zzzzzz"));
    }

    [Fact]
    public void SpringStartsAtZeroOvershootsAndSettles()
    {
        var e = new SpringEase();
        Assert.Equal(0, e.Ease(0), 6);
        Assert.Equal(1, e.Ease(1), 6);
        Assert.True(Enumerable.Range(1, 99).Max(i => e.Ease(i / 100d)) is > 1.05 and < 1.15);
    }
}
