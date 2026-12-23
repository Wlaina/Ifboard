using System.Drawing;
using IfboardWin.Theme;
using Xunit;

namespace IfboardWin.Tests;

public class RenderGuardTests
{
    [Fact]
    public void OnlyAnAllWhiteWindowCountsAsBlank()
    {
        using var bmp = new Bitmap(800, 600);
        using var g = Graphics.FromImage(bmp);
        g.Clear(Color.White);
        g.FillRectangle(Brushes.Black, 0, 0, 800, 30); // 标题栏是系统画的，一直都在
        Assert.True(RenderGuard.AllWhite(bmp));
        g.FillRectangle(Brushes.Gray, 300, 300, 40, 12); // 画出了一行字
        Assert.False(RenderGuard.AllWhite(bmp));
        g.Clear(Color.FromArgb(0xFA, 0xF9, 0xF5));
        Assert.False(RenderGuard.AllWhite(bmp));
    }
}
