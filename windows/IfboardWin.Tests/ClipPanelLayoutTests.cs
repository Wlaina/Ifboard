using IfboardWin.Services;
using Xunit;
using L = IfboardWin.Services.ClipPanelLayout;

namespace IfboardWin.Tests;

public class ClipPanelLayoutTests
{
    [Fact]
    public void UnknownValuesFallBackToTheDefault()
    {
        Assert.Equal("right", L.Place(null));
        Assert.Equal("right", L.Place("middle"));
        Assert.Equal("top", L.Place("top"));
        Assert.Equal("standard", L.Size(""));
    }

    [Theory]
    [InlineData("small")]
    [InlineData("standard")]
    [InlineData("large")]
    public void PanelIsNarrowUnlessPinsSitBesideRecent(string size)
    {
        var narrow = L.WindowSize("right", size, hasPins: false).Width;
        Assert.Equal(narrow, L.WindowSize("top", size, hasPins: true).Width);
        Assert.Equal(narrow, L.WindowSize("bottom", size, hasPins: true).Width);
        Assert.Equal(narrow + L.Gap + L.PinWidth, L.WindowSize("right", size, hasPins: true).Width);
        Assert.Equal(narrow + L.Gap + L.PinWidth, L.WindowSize("left", size, hasPins: true).Width);
    }

    private static readonly (double, double, double, double) Work = (100, 50, 2020, 1130);

    [Theory]
    [InlineData("center", 760, 340)]
    [InlineData("top-left", 100, 50)]
    [InlineData("top", 760, 50)]
    [InlineData("top-right", 1420, 50)]
    [InlineData("left", 100, 340)]
    [InlineData("right", 1420, 340)]
    [InlineData("bottom-left", 100, 630)]
    [InlineData("bottom", 760, 630)]
    [InlineData("bottom-right", 1420, 630)]
    public void FixedSpotsIgnoreTheMouse(string spot, double x, double y)
    {
        Assert.Equal((x, y), L.Origin(spot, Work, 600, 500, 5, 5));
        Assert.Equal((x, y), L.Origin(spot, Work, 600, 500, 1900, 1000));
    }

    [Fact]
    public void NextToTheMouseStaysOnScreen()
    {
        Assert.Equal((480d, 312d), L.Origin("cursor", Work, 600, 500, 500, 300));
        Assert.Equal((1420d, 488d), L.Origin("cursor", Work, 600, 500, 2000, 1000)); // 下面放不下就放到鼠标上面
        Assert.Equal((100d, 50d), L.Origin("cursor", Work, 600, 1200, 90, 600));
    }

    [Fact]
    public void UnknownSpotMeansNextToTheMouse()
    {
        Assert.Equal("cursor", L.Spot(null));
        Assert.Equal("cursor", L.Spot("somewhere"));
        Assert.All(L.Spots, s => Assert.Equal(s.Tag, L.Spot(s.Tag)));
    }

    [Fact]
    public void DefaultKeepsTheSizeEveryoneIsUsedTo() => Assert.Equal((800d, 640d), L.WindowSize("right", "standard", true));

    [Fact]
    public void ArrowsWalkFromOneBlockIntoTheOther()
    {
        // 固定的 2 条在上面，最近的 3 条在下面
        Assert.Equal((true, 1), L.Step("top", false, 0, -1, recent: 3, pins: 2));
        Assert.Equal((false, 0), L.Step("top", true, 1, 1, 3, 2));
        Assert.Equal((true, 0), L.Step("top", true, 0, -1, 3, 2));
        Assert.Equal((false, 2), L.Step("top", true, 0, 5, 3, 2));
        // 固定的在下面
        Assert.Equal((true, 0), L.Step("bottom", false, 2, 1, 3, 2));
        Assert.Equal((false, 2), L.Step("bottom", true, 0, -1, 3, 2));
        Assert.Equal((true, 1), L.Step("bottom", true, 1, 1, 3, 2));
    }

    [Fact]
    public void ArrowsStayInTheirColumnSideBySide()
    {
        Assert.Equal((false, 2), L.Step("right", false, 2, 1, 3, 2));
        Assert.Equal((true, 0), L.Step("left", true, 0, -1, 3, 2));
        Assert.Equal((false, 0), L.Step("top", false, 0, -1, 3, 0));
        Assert.Equal((false, -1), L.Step("right", false, -1, 1, 0, 0));
    }

    [Fact]
    public void LeftAndRightFollowWhereThePinsAre()
    {
        Assert.True(L.Sideways("right", false, rightKey: true));
        Assert.False(L.Sideways("right", true, rightKey: false));
        Assert.True(L.Sideways("left", false, rightKey: false));
        Assert.False(L.Sideways("left", true, rightKey: true));
        Assert.True(L.Sideways("bottom", false, rightKey: true));
        Assert.False(L.Sideways("top", true, rightKey: true));
    }
}
