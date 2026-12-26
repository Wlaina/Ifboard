using System.Diagnostics;
using System.IO;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class StaleEngineTests
{
    [Fact]
    public void RecognisesRenamedEngineFiles()
    {
        Assert.True(StaleEngine.IsLeftover("ifboardtsf.dll.old.0"));
        Assert.True(StaleEngine.IsLeftover("ifboardtsfARM64X.dll.old.3"));
        Assert.False(StaleEngine.IsLeftover("ifboardtsf.dll"));
        Assert.False(StaleEngine.IsLeftover("weasel.dll.old.0"));
    }

    [Fact]
    public void NamesAreShortAndUnique()
    {
        var names = StaleEngine.Names(["微信", " Google Chrome", "Google Chrome", "", "IfboardEngine", "记事本", "Excel", "QQ"]);
        Assert.Equal(["微信", "Google Chrome", "记事本", "Excel", "QQ"], names);
        Assert.Equal("微信、Google Chrome、记事本、Excel 等 5 个程序", StaleEngine.Describe(names));
        Assert.Equal("微信", StaleEngine.Describe(["微信"]));
        Assert.Equal(["Claude", "微信"], StaleEngine.Names(["claude.exe", "微信", "ifboardengine.exe"]));
    }

    [Fact]
    public void AskingTheSystemNeverThrows()
    {
        var clock = Stopwatch.StartNew();
        Assert.NotNull(StaleEngine.Programs());
        Assert.True(clock.Elapsed.TotalSeconds < 10);
    }
}
