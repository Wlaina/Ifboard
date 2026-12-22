using System.Text;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class ClipPanelTests
{
    private static ClipEntry E(string text, long ts, long pinTs = 0, string from = "电脑") => new()
    {
        Id = text, Mime = "text/plain", Data = Encoding.UTF8.GetBytes(text), FromId = "", FromName = from,
        Ts = ts, Pinned = pinTs > 0, PinTs = pinTs, Hash = text
    };

    [Fact]
    public void RecentIsNewestFirstAndNeverContainsPinned()
    {
        var (recent, pinned) = ClipHistory.Split([E("旧", 1), E("固定", 99, 5), E("新", 3)], "");
        Assert.Equal(["新", "旧"], recent.Select(e => e.Text));
        Assert.Equal(["固定"], pinned.Select(e => e.Text));
    }

    [Fact]
    public void UsingAPinnedEntryDoesNotReorderThePinnedColumn()
    {
        var a = E("甲", 1, pinTs: 10);
        var b = E("乙", 2, pinTs: 20);
        Assert.Equal(["乙", "甲"], ClipHistory.Split([a, b], "").Pinned.Select(e => e.Text));
        a.Ts = 1000; // 用过、再次复制都会更新这个时间
        Assert.Equal(["乙", "甲"], ClipHistory.Split([a, b], "").Pinned.Select(e => e.Text));
    }

    [Fact]
    public void SearchFiltersBothColumnsByTextOrDevice()
    {
        ClipEntry[] all = [E("Hello", 1), E("别的", 2, from: "vivo x60"), E("say hello", 3, pinTs: 1)];
        var (recent, pinned) = ClipHistory.Split(all, " hello ");
        Assert.Equal(["Hello"], recent.Select(e => e.Text));
        Assert.Equal(["say hello"], pinned.Select(e => e.Text));
        Assert.Equal(["别的"], ClipHistory.Split(all, "VIVO").Recent.Select(e => e.Text));
    }
}
