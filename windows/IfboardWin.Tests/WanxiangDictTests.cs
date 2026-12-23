using System.IO;
using System.Text;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public class WanxiangDictTests
{
    private static string Convert(string text, bool dedupe)
    {
        using var output = new MemoryStream();
        WanxiangDictService.Convert("zi", new MemoryStream(Encoding.UTF8.GetBytes(text)), output, dedupe);
        var all = Encoding.UTF8.GetString(output.ToArray());
        return all[(all.IndexOf("...\n", StringComparison.Ordinal) + 4)..];
    }

    [Fact]
    public void TonesAreRemovedLikeRimeIce()
    {
        Assert.Equal("ni hao", WanxiangDictService.StripTone("nǐ hǎo"));
        Assert.Equal("lv nve lve ju", WanxiangDictService.StripTone("lǜ nüè lüè jū"));
        Assert.Equal("m ng hm", WanxiangDictService.StripTone("m\u0304 ňg hm"));
    }

    [Fact]
    public void MergesReadingsThatOnlyDifferInTone()
    {
        const string src = "---\nname: zi\n...\n啊\ta\t759839\n啊\tā\t11024\n阿\tā\t11249\n#x\ty\t1\n宜乎\tyí hū\t10s\n鼻塞\tbí sāi\t100\t鼻塞(sè)\n";
        Assert.Equal("啊\ta\t759839\n阿\ta\t11249\n宜乎\tyi hu\t10\n鼻塞\tbi sai\t100\n", Convert(src, true));
        Assert.Contains("啊\ta\t11024\n", Convert(src, false));
    }

    [Fact]
    public void SyllablesWithoutVowelsAreSpelledLikeRimeIce()
    {
        const string src = "---\n...\n嗯\tń\t7\n嗯\tńg\t4\n嗯嗯\tńg ń\t3\n哼\thèng\t9\n哼\thng\t1\n呣\tḿ\t2\n能\tnéng\t5\n";
        var once = Convert(src, true);
        Assert.Equal("嗯\ten\t7\n嗯嗯\ten en\t3\n哼\theng\t9\n呣\tmu\t2\n能\tneng\t5\n", once);
        Assert.Equal(once, Convert("---\n...\n" + once, true));
    }

    [Fact]
    public void OldDictionariesAreRepairedOnce()
    {
        var dir = Directory.CreateTempSubdirectory("ifbwx").FullName;
        try
        {
            Directory.CreateDirectory(Path.Combine(dir, "wanxiang_dicts"));
            string F(string n) => Path.Combine(dir, "wanxiang_dicts", n + ".dict.yaml");
            foreach (var n in new[] { "zi", "jichu", "cuoyin", "duoyin", "diming", "mingren", "yiren" })
                File.WriteAllText(F(n), $"---\nname: {n}\nversion: \"18.4.1\"\nsort: by_weight\n...\n嗯\tng\t4\n你\tni\t9\n");
            Assert.True(WanxiangDictService.NeedsRepair(dir));
            Assert.False(WanxiangDictService.Repair(dir, dir)); // 没在用万象，不用部署
            Assert.False(WanxiangDictService.NeedsRepair(dir));
            Assert.EndsWith("name: jichu\nversion: \"18.4.1\"\nsort: by_weight\n...\n嗯\ten\t4\n你\tni\t9\n", File.ReadAllText(F("jichu")));
        }
        finally { Directory.Delete(dir, true); }
    }

    [Fact]
    public void MainDictOnlyReplacesImportTables()
    {
        const string src = "# Rime dictionary\r\n---\r\nname: rime_ice\r\nimport_tables:\r\n  - cn_dicts/8105 # 字表\r\n...\r\n\r\nA\tA\r\n";
        var result = WanxiangDictService.BuildMainDict(src);
        Assert.StartsWith(WanxiangDictService.Marker, result);
        Assert.Contains("name: rime_ice\nimport_tables:\n  - wanxiang_dicts/zi\n  - wanxiang_dicts/jichu\n", result);
        Assert.EndsWith("  - wanxiang_dicts/yiren\n...\n\nA\tA\n", result);
        Assert.DoesNotContain("cn_dicts", result);
        Assert.Throws<InvalidOperationException>(() => WanxiangDictService.BuildMainDict("name: x\n"));
    }
}

/// <summary>用真实词典核对（设了环境变量才跑）：IFB_WANXIANG_SRC 原词典目录，IFB_WANXIANG_OUT 参考结果目录</summary>
public class WanxiangRealDataTests
{
    [Fact]
    public void MatchesReferenceConversion()
    {
        var src = Environment.GetEnvironmentVariable("IFB_WANXIANG_SRC");
        var expected = Environment.GetEnvironmentVariable("IFB_WANXIANG_OUT");
        if (string.IsNullOrEmpty(src) || string.IsNullOrEmpty(expected)) return;
        foreach (var name in new[] { "zi", "jichu", "cuoyin", "duoyin", "diming", "mingren", "yiren" })
        {
            using var input = File.OpenRead(Path.Combine(src, name + ".dict.yaml"));
            using var output = new MemoryStream();
            WanxiangDictService.Convert(name, input, output, dedupe: name != "jichu");
            Assert.True(output.ToArray().AsSpan().SequenceEqual(File.ReadAllBytes(Path.Combine(expected, name + ".dict.yaml"))), name);
        }
    }
}
