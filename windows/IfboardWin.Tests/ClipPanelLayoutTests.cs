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
