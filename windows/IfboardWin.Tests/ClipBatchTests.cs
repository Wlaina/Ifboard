using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class ClipBatchTests
{
    private sealed record Item(string Id, string? Batch = null);

    private static readonly List<Item> OneCopy = [new("t1"), new("a", "B"), new("b", "B"), new("c", "B")];

    private static string Missed(List<Item> history, string? last, params string[]? got) =>
        string.Join(",", ClipBatch.Missed(history, i => i.Id, i => i.Batch, last, got?.ToHashSet()).Select(i => i.Id));

    [Theory]
    [InlineData(0, 5)]
    [InlineData(-3, 5)]
    [InlineData(1, 1)]
    [InlineData(20, 20)]
    [InlineData(9999, 50)]
    public void LimitIsAlwaysUsable(int saved, int used) => Assert.Equal(used, ClipBatch.Normalize(saved));

    [Fact]
    public void WholeBatchIsResentWhenPhoneWasAway()
    {
        Assert.Equal("a,b,c", Missed(OneCopy, "t1"));
        // 电脑重启过、或手机上次收到的早就不在记录里了：以前只会补最后一张
        Assert.Equal("a,b,c", Missed(OneCopy, "unknown"));
        Assert.Equal("a,b,c", Missed(OneCopy, "unknown", null));
    }

    [Fact]
    public void EarlierOnesAreResentWhenTheLastArrivedFirstViaRelay() =>
        Assert.Equal("a,b", Missed(OneCopy, "c", "c"));

    [Fact]
    public void NothingIsSentTwice()
    {
        Assert.Equal("", Missed(OneCopy, "c", "a", "b", "c"));
        Assert.Equal("b", Missed(OneCopy, "a", "a", "c"));
        // 旧版手机不说收到过哪些：不能每次连上都重发
        Assert.Equal("", Missed(OneCopy, "c", null));
    }

    [Fact]
    public void SingleItemsKeepTheOldRule()
    {
        List<Item> h = [new("1"), new("2"), new("3")];
        Assert.Equal("2,3", Missed(h, "1"));
        Assert.Equal("3", Missed(h, "unknown"));
        Assert.Equal("", Missed(h, "3"));
        Assert.Equal("", Missed([], "3"));
    }

    [Fact]
    public void OldBatchIsLeftAloneOnceSomethingNewerWasCopied() =>
        Assert.Equal("t2", Missed([.. OneCopy, new("t2")], "unknown"));
}
