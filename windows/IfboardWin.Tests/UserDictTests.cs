using System.IO;
using System.Text;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

/// <summary>用例和安卓端 UserDictTextTest.kt 对应，两边认出来的结果要一样</summary>
public class UserDictTests : IDisposable
{
    private readonly string _dir = Directory.CreateTempSubdirectory("ifbdict").FullName;
    private static readonly UserDictText T = UserDictText.From(
        ["你\tni\t100", "好\thao\t90", "好\thao4\t1", "西\txi\t5", "安\tan\t5", "先\txian\t9", "绿\tlv\t3", "略\tlve\t3", "嗯\tng\t3"]);

    public void Dispose() => Directory.Delete(_dir, true);

    private static string? Read(string line) => T.ParseLine(line) is { } e ? e.Word + "|" + string.Join(' ', e.Syllables) : null;

    [Theory]
    [InlineData("你好 ni'hao 1000")]
    [InlineData("你好\tni hao\t5")]
    [InlineData("'ni'hao 你好")]
    [InlineData("你好 nihao")]
    [InlineData("你好,ni hao,3")]
    [InlineData("你好")]
    [InlineData("你好\tNi Hao\t1e-05")]
    [InlineData("你好 ni3 hao3")]
    public void ReadsTheUsualFormats(string line) => Assert.Equal("你好|ni hao", Read(line));

    [Fact]
    public void FixesSpelling()
    {
        Assert.Equal("西安|xi an", Read("西安 xian 1"));
        Assert.Equal("绿|lv", Read("绿 lü"));
        Assert.Equal("略|lve", Read("略 lue"));
    }

    [Fact]
    public void ShapeCodesKeepTheirCode()
    {
        var words = new List<UserDictText.Entry>();
        var codes = new List<UserDictText.Coded>();
        var r = T.Convert(["你 nirx", "好\thcnz\t20", "xifk 西 先", "你 ni'xx'y"], codes.Add, words.Add);
        Assert.Empty(words);
        Assert.Equal((4, 1), (r.Codes, r.Bad));
        Assert.Equal(["nirx你", "hcnz好", "xifk西", "xifk先"], codes.Select(c => c.Code + c.Text));
        Assert.Equal(20, codes[1].Weight);
    }

    [Fact]
    public void ImportsUtf16PhrasesAndSwitchesThem()
    {
        var file = Path.Combine(_dir, "小鹤音形单字.ini");
        File.WriteAllText(file, "[小鹤音形单字]\r\naaod=1,腌\r\naao=1,腌\r\nni=2,你\r\nyx,1=me@example.com\r\n; 注释\r\nsj=1,#$datetime\r\n", Encoding.Unicode);
        var (store, rime) = (Path.Combine(_dir, "store"), Path.Combine(_dir, "rime"));
        var (name, r) = UserDictService.Import(file, store, T);
        Assert.Equal((0, 4), (r.Words, r.Codes));
        UserDictService.Rebuild(store, rime, "auto");
        var codes = Path.Combine(rime, "ifb_codes.txt");
        Assert.Equal("#\tauto\naao\t1\t腌\naaod\t1\t腌\nni\t2\t你\nyx\t1\tme@example.com\n", File.ReadAllText(codes));
        Assert.False(File.Exists(Path.Combine(rime, "ifb_user.dict.yaml")));

        UserDictService.SetEnabled(name, false, store);
        Assert.False(UserDictService.List(store).Single().Enabled);
        UserDictService.Rebuild(store, rime, "auto");
        Assert.False(File.Exists(codes));
        UserDictService.SetEnabled(name, true, store);
        Assert.Equal(new UserDictService.Dict(name, true, 0, 4), UserDictService.List(store).Single());
    }

    [Fact]
    public void PinyinWordsGoIntoThePack()
    {
        var file = Path.Combine(_dir, "a.dict.yaml");
        File.WriteAllBytes(file, Encoding.UTF8.GetBytes("# 说明\n---\nname: 你好\n...\n你好\tni hao\t1\nabc 1\n"));
        var (name, r) = UserDictService.Import(file, Path.Combine(_dir, "s"), T);
        Assert.Equal(("a", 1, 0), (name, r.Words, r.Codes));
        UserDictService.Rebuild(Path.Combine(_dir, "s"), Path.Combine(_dir, "r"), "auto");
        var pack = File.ReadAllText(Path.Combine(_dir, "r", "ifb_user.dict.yaml"));
        Assert.Contains("name: ifb_user\n", pack);
        Assert.EndsWith("...\n你好\tni hao\t1000\n", pack);
    }

    [Fact]
    public void ReadsScel()
    {
        static byte[] U(int v) => [(byte)v, (byte)(v >> 8)];
        static byte[] S(string s) => [.. U(s.Length * 2), .. Encoding.Unicode.GetBytes(s)];
        var d = new byte[0x1540];
        new byte[] { 0x40, 0x15, 0, 0, 0x44, 0x43, 0x53, 1 }.CopyTo(d, 0);
        d[0x120] = 1;
        byte[] all = [.. d, 2, 0, 0, 0, .. U(0), .. S("ni"), .. U(1), .. S("hao"),
            .. U(1), .. U(4), .. U(0), .. U(1), .. S("你好"), .. U(2), 9, 9];
        Assert.Equal(["你好\tni hao"], UserDictText.ReadScel(all));
        Assert.Throws<InvalidDataException>(() => UserDictText.ReadScel(all[..^4]));
    }

    [Fact]
    public void DecodesOldEncodings()
    {
        Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);
        Assert.Equal("你好", UserDictText.Decode(Encoding.GetEncoding("GBK").GetBytes("你好")));
        Assert.Equal("你好", UserDictText.Decode(Encoding.UTF8.GetBytes("你好")));
    }

    [Fact]
    public void SchemasLoadThePackOnce()
    {
        var yaml = RimeConfigService.BuildRimeIceCustomYaml(new RimePreferences());
        Assert.Single(System.Text.RegularExpressions.Regex.Matches(yaml, "translator/packs/"));
        Assert.Contains("engine/filters/@before 8: lua_filter@*ifb_codes", yaml);
        Assert.Contains("engine/filters/@before 6: lua_filter@*ifb_codes", RimeConfigService.BuildFlypyCustomYaml(new RimePreferences()));
    }

    [Fact]
    public void DrugEntriesWithSpecsReportBadInsteadOfSilentSkipOrStripping()
    {
        var words = new List<UserDictText.Entry>();
        var codes = new List<UserDictText.Coded>();
        var r = T.Convert(
            [
                "[药品词库]",
                "# 注释",
                "你好\tni hao\t1",
                "abc 1",
                "sj=1,#$datetime",
                "阿莫西林胶囊(0.25g)\ta mo xi lin jiao nang\t100",
                "阿莫西林胶囊（0.25g）",
                "维生素B12片",
                "0.9%氯化钠注射液\tlv hua na zhu she ye",
                "你好 (0.25g)",
                "你好 0.5g"
            ],
            codes.Add,
            words.Add);

        Assert.Equal(1, r.Words);
        Assert.Equal(0, r.Codes);
        Assert.Equal(6, r.Bad);
        Assert.Equal(["你好"], words.Select(w => w.Word));
    }

    [Fact]
    public void ImportingOnlyDrugSpecEntriesReportsBadError()
    {
        var file = Path.Combine(_dir, "药品.txt");
        File.WriteAllText(file, "阿莫西林胶囊(0.25g)\ta mo xi lin jiao nang\n维生素B12片\n", new UTF8Encoding(false));
        var ex = Assert.Throws<InvalidDataException>(() => UserDictService.Import(file, Path.Combine(_dir, "store"), T));
        Assert.Equal("认不出这份词库的编码", ex.Message);
    }
}
