using System.IO;
using System.Text;
using System.Text.RegularExpressions;
using Xunit;
using IfboardWin.Models;
using IfboardWin.Services;

namespace IfboardWin.Tests;

/// <summary>模糊音原音优先（ifb_fuzzy.lua + ifb_fuzzy/prefer_original）：默认关闭、显式开启生效、兼容旧配置并保留第三方设置</summary>
public class FuzzyOrderTests
{
    private static RimePreferences AllGroups() => new()
    {
        FuzzyZZh = true, FuzzyCCh = true, FuzzySSh = true, FuzzyNL = true, FuzzyFH = true, FuzzyRL = true,
        FuzzyAnAng = true, FuzzyEnEng = true, FuzzyInIng = true, FuzzyIanIang = true, FuzzyUanUang = true
    };

    [Fact]
    public void EverySchemaPutsItFirst()
    {
        Assert.False(new RimePreferences().FuzzyPreferOriginal);
        foreach (var yaml in new[]
                 {
                     RimeConfigService.BuildRimeIceCustomYaml(new RimePreferences()),
                     RimeConfigService.BuildFlypyCustomYaml(new RimePreferences()),
                     RimeConfigService.BuildDoublePinyinCustomYaml(AllGroups())
                 })
        {
            Assert.Contains("  engine/filters/@before 0: lua_filter@*ifb_fuzzy", yaml);
            Assert.Contains("  ifb_fuzzy/prefer_original: false", yaml);
            Assert.DoesNotContain("ifb_fuzzy/prefer_original: true", yaml);
            Assert.Equal(yaml.IndexOf(FuzzyLua.Filter, StringComparison.Ordinal), yaml.LastIndexOf(FuzzyLua.Filter, StringComparison.Ordinal));
        }
    }

    [Fact]
    public void OldConfigsMoveTheCodesFilterBackByOne()
    {
        Assert.Equal("patch:\r\n  engine/filters/@before 8: lua_filter@*ifb_codes\r\n",
            FuzzyLua.ShiftCodes("patch:\r\n  engine/filters/@before 7: lua_filter@*ifb_codes\r\n"));
        Assert.Equal("  engine/filters/@before 6: lua_filter@*ifb_codes",
            FuzzyLua.ShiftCodes("  engine/filters/@before 5: lua_filter@*ifb_codes"));
        const string mine = "  engine/filters/@before 7: lua_filter@*my_filter";
        Assert.Equal(mine, FuzzyLua.ShiftCodes(mine));
    }

    [Fact]
    public void LuaKnowsEveryGroup()
    {
        // 单独开任何一组，写进方案的规则里至少有一条是 Lua 认得的
        static bool IsFuzzyGroupProp(System.Reflection.PropertyInfo p) =>
            p.Name.StartsWith("Fuzzy", StringComparison.Ordinal)
            && p.Name is not nameof(RimePreferences.FuzzyZhChSh) and not nameof(RimePreferences.FuzzyPreferOriginal)
            && p.PropertyType == typeof(bool);

        foreach (var p in typeof(RimePreferences).GetProperties().Where(IsFuzzyGroupProp))
        {
            var prefs = new RimePreferences();
            foreach (var q in typeof(RimePreferences).GetProperties().Where(q => IsFuzzyGroupProp(q) && q.CanWrite))
                q.SetValue(prefs, false);
            p.SetValue(prefs, true);
            Assert.Contains(RimeConfigService.BuildFuzzyRules(prefs), r => FuzzyLua.Source.Contains("[\"" + r + "\"]"));
        }
        Assert.Contains(RimeConfigService.BuildFuzzyRules(AllGroups()), r => r == "derive/^([zcs])h/$1/" && FuzzyLua.Source.Contains("[\"" + r + "\"]"));
    }

    [Fact]
    public void PreferOriginalSwitchRoundTripsIndependentlyAndKeepsFuzzyGroupsWhenOff()
    {
        // 关闭原音优先时，旧模糊音组仍然生成且不写入 prefer_original: true
        var groupsOnly = new RimePreferences
        {
            FuzzyZZh = true,
            FuzzyAnAng = true,
            FuzzyPreferOriginal = false
        };
        foreach (var yaml in new[]
                 {
                     RimeConfigService.BuildRimeIceCustomYaml(groupsOnly),
                     RimeConfigService.BuildFlypyCustomYaml(groupsOnly),
                     RimeConfigService.BuildDoublePinyinCustomYaml(groupsOnly)
                 })
        {
            Assert.Contains("  ifb_fuzzy/prefer_original: false", yaml);
            Assert.DoesNotContain("ifb_fuzzy/prefer_original: true", yaml);
            Assert.Contains("derive/^zh/z/", yaml);
            Assert.Contains("derive/(^|[^iu])ang$/$1an/", yaml);

            var parsed = new RimePreferences { FuzzyPreferOriginal = true };
            RimeConfigService.ParseFuzzyPinyinIntoPrefs(yaml, parsed);
            Assert.False(parsed.FuzzyPreferOriginal);
            Assert.True(parsed.FuzzyZZh);
            Assert.True(parsed.FuzzyAnAng);
        }

        // 显式开启原音优先时，写入 ifb_fuzzy/prefer_original: true 并能正确回读
        var preferOn = new RimePreferences
        {
            FuzzyNL = true,
            FuzzyPreferOriginal = true
        };
        foreach (var yaml in new[]
                 {
                     RimeConfigService.BuildRimeIceCustomYaml(preferOn),
                     RimeConfigService.BuildFlypyCustomYaml(preferOn),
                     RimeConfigService.BuildDoublePinyinCustomYaml(preferOn)
                 })
        {
            Assert.Contains("  ifb_fuzzy/prefer_original: true", yaml);
            Assert.Contains("derive/^l/n/", yaml);

            var parsed = new RimePreferences();
            RimeConfigService.ParseFuzzyPinyinIntoPrefs(yaml, parsed);
            Assert.True(parsed.FuzzyPreferOriginal);
            Assert.True(parsed.FuzzyNL);
        }

        // 独立开关：未勾选任何模糊音组时，单独开启原音优先也能独立保存与回读
        var independentOnly = new RimePreferences { FuzzyPreferOriginal = true };
        Assert.False(independentOnly.HasAnyFuzzy);
        var independentYaml = RimeConfigService.BuildRimeIceCustomYaml(independentOnly);
        Assert.Contains("  ifb_fuzzy/prefer_original: true", independentYaml);
        Assert.DoesNotContain("speller/algebra/+:", independentYaml);

        var parsedIndependent = new RimePreferences();
        RimeConfigService.ParseFuzzyPinyinIntoPrefs(independentYaml, parsedIndependent);
        Assert.True(parsedIndependent.FuzzyPreferOriginal);
        Assert.False(parsedIndependent.HasAnyFuzzy);
    }

    [Fact]
    public void LegacyConfigWithoutPreferOriginalKeyDefaultsToOffAndParsesVariants()
    {
        // 旧配置只有 lua_filter@*ifb_fuzzy 与模糊音规则，没有 ifb_fuzzy/prefer_original 键
        const string legacyYaml = """
        # Generated by Ifboard Desktop
        patch:
          engine/filters/@before 0: lua_filter@*ifb_fuzzy
          # ifb_fuzzy/prefer_original: true
          speller/algebra/+:
            - derive/^([zcs])h/$1/
            - derive/^([zcs])([^h])/$1h$2/
            - derive/ang$/an/
        """;
        var prefs = new RimePreferences { FuzzyPreferOriginal = true };
        RimeConfigService.ParseFuzzyPinyinIntoPrefs(legacyYaml, prefs);
        Assert.False(prefs.FuzzyPreferOriginal);
        Assert.True(prefs.FuzzyZZh);
        Assert.True(prefs.FuzzyCCh);
        Assert.True(prefs.FuzzySSh);
        Assert.True(prefs.FuzzyAnAng);

        // 平铺引号 + 行内注释
        Assert.True(RimeConfigService.ParseFuzzyPreferOriginal("patch:\n  \"ifb_fuzzy/prefer_original\": true # 原音优先\n"));
        Assert.False(RimeConfigService.ParseFuzzyPreferOriginal("patch:\n  ifb_fuzzy/prefer_original: false # true\n"));

        // 嵌套 YAML 块写法
        Assert.True(RimeConfigService.ParseFuzzyPreferOriginal("patch:\n  ifb_fuzzy:\n    other: 1\n    prefer_original: true\n"));
        Assert.False(RimeConfigService.ParseFuzzyPreferOriginal("patch:\n  ifb_fuzzy:\n    prefer_original: false\n"));

        // 无关第三方键与更深层嵌套不能误判
        Assert.False(RimeConfigService.ParseFuzzyPreferOriginal("patch:\n  other_plugin/prefer_original: true\n  other:\n    prefer_original: true\n"));
        Assert.False(RimeConfigService.ParseFuzzyPreferOriginal("patch:\n  ifb_fuzzy:\n    nested:\n      prefer_original: true\n"));
    }

    [Fact]
    public void RimeIcePreservesThirdPartySettingsAndRemainsIdempotent()
    {
        const string existing = """
        # Generated by Ifboard Desktop
        patch:
          translator/enable_correction: false
          engine/filters/@before 0: lua_filter@*ifb_fuzzy
          engine/filters/@after 0: lua_filter@*third_party_filter
          engine/filters/+: [ lua_filter@*ifb_learn, lua_filter@*my_ext_filter ]
          translator/packs/+: [ ifb_user, my_custom_pack ]
          ifb_fuzzy:
            prefer_original: true
            custom_option: 42
          punctuator/half_shape:
            # 保留块内注释
            "/": "、"
          speller/auto_select: true
          engine/translators/+:
            - lua_translator@*my_date
          speller/algebra/+:
            - derive/^zh/z/
            - derive/^z([^h])/zh$1/
            - abbrev/^([a-z]).+$/$1/
        """;

        var prefs = new RimePreferences
        {
            FuzzyZZh = false,
            FuzzyNL = true,
            FuzzyPreferOriginal = false
        };

        var once = RimeConfigService.BuildRimeIceCustomYaml(prefs, existing);
        Assert.Contains("  ifb_fuzzy/prefer_original: false", once);
        Assert.DoesNotContain("prefer_original: true", once);
        Assert.DoesNotContain("derive/^zh/z/", once);
        Assert.Contains("    - derive/^l/n/", once);
        Assert.Contains("    - abbrev/^([a-z]).+$/$1/", once);
        Assert.Contains("  engine/filters/@after 0: lua_filter@*third_party_filter", once);
        Assert.Contains("  engine/filters/+: [ lua_filter@*ifb_learn, lua_filter@*ifb_select_all_filter, lua_filter@*my_ext_filter ]", once);
        Assert.Contains("  translator/packs/+: [ ifb_user, my_custom_pack ]", once);
        Assert.Single(Regex.Matches(once, @"engine/filters/\+:"));
        Assert.Single(Regex.Matches(once, @"translator/packs/\+:"));
        Assert.Contains("  punctuator/half_shape:", once);
        Assert.Contains("    \"/\": \"、\"", once);
        Assert.Contains("  speller/auto_select: true", once);
        Assert.Contains("  engine/translators/+:", once);
        Assert.Contains("    - lua_translator@*my_date", once);
        Assert.Contains("  ifb_fuzzy:", once);
        Assert.Contains("    custom_option: 42", once);

        // 再次保存应完全幂等，不重复追加也不丢失任何第三方项
        var twice = RimeConfigService.BuildRimeIceCustomYaml(prefs, once);
        Assert.Equal(once, twice);

        // 关闭全部模糊音组后，第三方 speller/algebra/+ 规则仍然保留
        var noFuzzy = RimeConfigService.BuildRimeIceCustomYaml(new RimePreferences(), once);
        Assert.Contains("  speller/algebra/+:", noFuzzy);
        Assert.Contains("    - abbrev/^([a-z]).+$/$1/", noFuzzy);
        Assert.DoesNotContain("derive/^l/n/", noFuzzy);
    }

    [Fact]
    public void DoublePinyinSchemasPreserveThirdPartySettingsWithoutKeyCollisions()
    {
        const string existingFlypy = """
        # Generated by Ifboard Desktop
        patch:
          ifb_fuzzy/prefer_original: false
          engine/filters/+: [ lua_filter@*ifb_learn, lua_filter@*flypy_third_party ]
          speller/auto_select: true
          speller/algebra:
            - erase/^xx$/
            - derive/^zh/z/
            - derive/^z([^h])/zh$1/
            - derive/^([jqxy])u$/$1v/
            - derive/^v/u/
        """;

        var flypyPrefs = new RimePreferences { FuzzyZZh = false, FuzzyPreferOriginal = true };
        var flypyOnce = RimeConfigService.BuildFlypyCustomYaml(flypyPrefs, existingFlypy);
        Assert.Contains("  ifb_fuzzy/prefer_original: true", flypyOnce);
        Assert.DoesNotContain("derive/^zh/z/", flypyOnce);
        Assert.Contains("    - derive/^v/u/", flypyOnce);
        Assert.Contains("  speller/auto_select: true", flypyOnce);
        Assert.Contains("lua_filter@*flypy_third_party", flypyOnce);
        Assert.Single(Regex.Matches(flypyOnce, Regex.Escape("derive/^([jqxy])u$/$1v/")));
        Assert.Equal(flypyOnce, RimeConfigService.BuildFlypyCustomYaml(flypyPrefs, flypyOnce));

        const string existingOtherDp = """
        # Generated by Ifboard Desktop
        patch:
          ifb_fuzzy/prefer_original: true
          speller/auto_select: true
          speller/algebra/@before 0: derive/^v/u/
          speller/algebra/@before 1: derive/^zh/z/
          speller/algebra/@before 2: derive/^z([^h])/zh$1/
        """;

        var dpPrefs = new RimePreferences { FuzzyNL = true, FuzzyPreferOriginal = false };
        var dpOnce = RimeConfigService.BuildDoublePinyinCustomYaml(dpPrefs, existingOtherDp);
        Assert.Contains("  ifb_fuzzy/prefer_original: false", dpOnce);
        Assert.DoesNotContain("derive/^zh/z/", dpOnce);
        Assert.Contains("  speller/algebra/@before 0: derive/^l/n/", dpOnce);
        Assert.Contains("  speller/algebra/@before 1: derive/^n/l/", dpOnce);
        Assert.Contains("  speller/algebra/@before 2: derive/^v/u/", dpOnce);
        Assert.Contains("  speller/auto_select: true", dpOnce);
        Assert.Equal(dpOnce, RimeConfigService.BuildDoublePinyinCustomYaml(dpPrefs, dpOnce));
    }

    [Fact]
    public void ControlCenterUiExposesIndependentPreferOriginalSwitch()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        string? appDir = null;
        while (dir != null)
        {
            var candidate = Path.Combine(dir.FullName, "IfboardWin");
            if (File.Exists(Path.Combine(candidate, "MainWindow.xaml"))) { appDir = candidate; break; }
            dir = dir.Parent;
        }
        if (appDir == null) return;

        var xaml = File.ReadAllText(Path.Combine(appDir, "MainWindow.xaml"), Encoding.UTF8);
        var code = File.ReadAllText(Path.Combine(appDir, "MainWindow.xaml.cs"), Encoding.UTF8);
        Assert.Contains("x:Name=\"FuzzyPreferOriginalCheck\"", xaml);
        Assert.Contains("FuzzyPreferOriginalCheck.IsChecked = _rimePrefs.FuzzyPreferOriginal;", code);
        Assert.Contains("FuzzyPreferOriginal = FuzzyPreferOriginalCheck.IsChecked == true,", code);
    }
}
