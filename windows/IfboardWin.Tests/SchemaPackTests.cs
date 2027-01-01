using System.IO;
using System.IO.Compression;
using System.Text;
using IfboardWin.Models;
using IfboardWin.Services;
using Xunit;

namespace IfboardWin.Tests;

public sealed class SchemaPackTests : IDisposable
{
    private readonly string _root = Path.Combine(Path.GetTempPath(), $"ifb-pack-test-{Guid.NewGuid():N}");
    private readonly string _rimeDir;
    private readonly string _sharedDir;

    public SchemaPackTests()
    {
        _rimeDir = Path.Combine(_root, "rime");
        _sharedDir = Path.Combine(_root, "shared");
        Directory.CreateDirectory(_rimeDir);
        Directory.CreateDirectory(_sharedDir);
    }

    public void Dispose()
    {
        try { if (Directory.Exists(_root)) Directory.Delete(_root, recursive: true); } catch { }
    }

    private string WriteFile(string baseDir, string relPath, string content)
    {
        var full = Path.Combine(baseDir, relPath.Replace('/', Path.DirectorySeparatorChar));
        Directory.CreateDirectory(Path.GetDirectoryName(full)!);
        File.WriteAllText(full, content, new UTF8Encoding(false));
        return full;
    }

    private string CreateZip(string fileName, Dictionary<string, string> entries)
    {
        var zipPath = Path.Combine(_root, fileName);
        Directory.CreateDirectory(Path.GetDirectoryName(zipPath)!);
        using var zip = ZipFile.Open(zipPath, ZipArchiveMode.Create);
        foreach (var (rel, content) in entries)
        {
            var entry = zip.CreateEntry(rel);
            using var writer = new StreamWriter(entry.Open(), new UTF8Encoding(false));
            writer.Write(content);
        }
        return zipPath;
    }

    [Fact]
    public void DefaultSchemaToEnablePicksOnePrimaryAndSupportsMultiSelect()
    {
        List<string> frostSchemas =
        [
            "bopomofo",
            "cangjie5",
            "rime_frost",
            "rime_frost_14key",
            "rime_frost_double_pinyin",
            "rime_frost_double_pinyin_flypy",
            "rime_frost_t9",
            "stroke"
        ];

        // 电脑端过滤未启用的触屏方案，默认仅勾选 1 套主方案 rime_frost
        var selectable = SchemaPackService.SelectableSchemasForDesktop(frostSchemas, ["rime_ice"]);
        Assert.DoesNotContain("rime_frost_t9", selectable);
        Assert.DoesNotContain("rime_frost_14key", selectable);
        Assert.Equal("rime_frost", SchemaPackService.DefaultSchemaToEnable(frostSchemas, "rime-frost-main.zip"));

        // 首次导入默认仅勾选 1 个主方案
        var initial = SchemaPackService.InitialSelectionAfterImport(selectable, ["rime_ice", "double_pinyin_flypy"], "rime_frost");
        Assert.Equal(["rime_frost"], initial.Order().ToList());

        // 用户可多选多个方案，且完整保留原本手选方案与顺序
        var merged = SchemaPackService.ApplyPackSelection(
            ["rime_ice", "double_pinyin_flypy", "my_handpicked"],
            frostSchemas,
            new HashSet<string>(["rime_frost", "rime_frost_double_pinyin_flypy", "stroke"], StringComparer.OrdinalIgnoreCase));
        Assert.Equal(
            ["rime_ice", "double_pinyin_flypy", "my_handpicked", "rime_frost", "rime_frost_double_pinyin_flypy", "stroke"],
            merged);

        // 重装同一包时保留用户之前手选的多套方案
        var shared = SchemaPackService.InitialSelectionAfterImport(selectable, ["stroke"], "rime_frost");
        Assert.True(shared.SetEquals(["stroke", "rime_frost"]));
        var onlyFlypy = SchemaPackService.InitialSelectionAfterImport(selectable, ["rime_frost_double_pinyin_flypy"], "rime_frost", reimport: true);
        Assert.True(onlyFlypy.SetEquals(["rime_frost_double_pinyin_flypy"]));
        var reinstalledInitial = SchemaPackService.InitialSelectionAfterImport(selectable, merged!, "rime_frost", reimport: true);
        Assert.Equal(["rime_frost", "rime_frost_double_pinyin_flypy", "stroke"], reinstalledInitial.Order().ToList());

        // 若某触屏方案已被手动启用，桌面列表仍展示它以便用户停用
        var withEnabledTouch = SchemaPackService.SelectableSchemasForDesktop(frostSchemas, ["rime_ice", "rime_frost_t9"]);
        Assert.Contains("rime_frost_t9", withEnabledTouch);
        Assert.DoesNotContain("rime_frost_14key", withEnabledTouch);
    }

    [Fact]
    public void EnableDisablePackPreservesHandpickedSchemasAndUnrelatedSettings()
    {
        const string defaultCustom = """
            # User custom header
            patch:
              schema_list:
                - schema: rime_ice
                - schema: double_pinyin_flypy
                - schema: stroke
                - schema: my_custom
              menu/page_size: 8
              ifboard/expand_candidates: false
              ascii_composer/switch_key/Shift_L: noop
              key_binder/bindings/+:
                - { when: always, accept: Control+period, toggle: ascii_punct }
            """;
        WriteFile(_rimeDir, "default.custom.yaml", defaultCustom);

        var zip = CreateZip("demo-pack-main.zip", new Dictionary<string, string>
        {
            ["demo-pack-main/demo.schema.yaml"] = "schema:\n  schema_id: demo\n  name: 示例全拼\n",
            ["demo-pack-main/demo_flypy.schema.yaml"] = "schema:\n  schema_id: demo_flypy\n  name: 示例双拼\n",
            ["demo-pack-main/demo.dict.yaml"] = "name: demo\n...\n测试\tce shi\n"
        });

        var imported = SchemaPackService.ImportFromFile(zip, _rimeDir);
        Assert.Equal("demo", imported.DefaultSchema);

        // 多选启用包内 2 个方案
        var enabledRes = SchemaPackService.UpdatePackEnabledSchemas(
            imported.Pack,
            new HashSet<string>(["demo", "demo_flypy"], StringComparer.OrdinalIgnoreCase),
            _rimeDir,
            _sharedDir);
        Assert.True(enabledRes.Ok);
        Assert.Equal(["rime_ice", "double_pinyin_flypy", "stroke", "my_custom", "demo", "demo_flypy"], enabledRes.NextEnabled);

        // 验证无关设置与注释丝毫未变
        var afterEnableText = File.ReadAllText(Path.Combine(_rimeDir, "default.custom.yaml"), Encoding.UTF8);
        Assert.Contains("# User custom header", afterEnableText);
        Assert.Contains("menu/page_size: 8", afterEnableText);
        Assert.Contains("ifboard/expand_candidates: false", afterEnableText);
        Assert.Contains("ascii_composer/switch_key/Shift_L: noop", afterEnableText);
        Assert.Contains("accept: Control+period, toggle: ascii_punct", afterEnableText);

        // RimeConfigService 同步回 RimePreferences 时保留所有手选方案（包括已知目录里的 stroke）
        var prefs = new RimePreferences();
        RimeConfigService.ApplySchemaListToPrefs(RimeConfigService.LoadEnabledSchemas(_rimeDir, _sharedDir), prefs);
        Assert.Equal("rime_ice", prefs.PrimarySchema);
        Assert.True(prefs.KeepBothSchemas);
        Assert.Equal(["stroke", "my_custom", "demo", "demo_flypy"], prefs.ExtraSchemas);
        Assert.Equal(["rime_ice", "double_pinyin_flypy", "stroke", "my_custom", "demo", "demo_flypy"], RimeConfigService.SchemaList(prefs));

        // 一键停用整包方案：手选方案与无关设置完全不受影响
        var disableRes = SchemaPackService.DisablePackSchemas(imported.Pack, _rimeDir, _sharedDir);
        Assert.True(disableRes.Ok);
        Assert.Equal(["rime_ice", "double_pinyin_flypy", "stroke", "my_custom"], disableRes.NextEnabled);
        var afterDisableText = File.ReadAllText(Path.Combine(_rimeDir, "default.custom.yaml"), Encoding.UTF8);
        Assert.Contains("menu/page_size: 8", afterDisableText);
        Assert.Contains("accept: Control+period, toggle: ascii_punct", afterDisableText);
    }

    [Fact]
    public void CustomSchemaListPatchSyntaxIsNotOverwrittenAndLastSchemaCannotBeDisabled()
    {
        const string customAppend = "patch:\n  schema_list/+:\n    - schema: demo\n";
        WriteFile(_rimeDir, "default.custom.yaml", customAppend);
        Assert.Null(RimeConfigService.WithSchemaList(customAppend, ["rime_ice"]));

        var zip = CreateZip("solo.zip", new Dictionary<string, string>
        {
            ["solo.schema.yaml"] = "schema:\n  schema_id: solo\n  name: 单独方案\n"
        });
        var imported = SchemaPackService.ImportFromFile(zip, _rimeDir);

        // 自定义 schema_list/+ 写法拒绝改写，原文件不变
        var res = SchemaPackService.UpdatePackEnabledSchemas(
            imported.Pack,
            new HashSet<string>(["solo"], StringComparer.OrdinalIgnoreCase),
            _rimeDir,
            _sharedDir,
            fallbackCurrentEnabled: ["rime_ice"]);
        Assert.False(res.Ok);
        Assert.Contains("自定义配置", res.Error);
        Assert.Equal(customAppend, File.ReadAllText(Path.Combine(_rimeDir, "default.custom.yaml"), Encoding.UTF8));

        // 仅剩包内唯一启用方案时，不允许全部停用或整包移除
        WriteFile(_rimeDir, "default.custom.yaml", "patch:\n  schema_list:\n    - schema: solo\n");
        var disableSolo = SchemaPackService.DisablePackSchemas(imported.Pack, _rimeDir, _sharedDir);
        Assert.False(disableSolo.Ok);
        Assert.Contains("至少保留一个", disableSolo.Error);

        var removeSolo = SchemaPackService.RemoveImportedPack(imported.Pack.Id, _rimeDir, _sharedDir);
        Assert.False(removeSolo.Ok);
        Assert.Contains("至少保留一个", removeSolo.Error);
        Assert.True(File.Exists(Path.Combine(_rimeDir, "solo.schema.yaml")));
    }

    [Fact]
    public void ImportSkipsProtectedFilesRejectsZipSlipAndRollsBackOnError()
    {
        WriteFile(_rimeDir, "default.custom.yaml", "patch:\n  schema_list:\n    - schema: rime_ice\n");
        WriteFile(_rimeDir, "custom_phrase.txt", "我的短语\tmd\t1\n");
        WriteFile(_rimeDir, "ifb_completions.txt", "mail = me@example.com\n");
        WriteFile(_rimeDir, "rime_ice.dict.yaml.ifb_orig", "ORIGINAL_ICE_DICT");
        WriteFile(_rimeDir, "existing.yaml", "BEFORE_IMPORT");

        // Zip-Slip 拦截
        var evilZip = CreateZip("evil.zip", new Dictionary<string, string>
        {
            ["../escape.schema.yaml"] = "bad"
        });
        Assert.Throws<InvalidDataException>(() => SchemaPackService.ImportFromFile(evilZip, _rimeDir));

        // 受保护文件不被覆盖
        var protectedZip = CreateZip("prot.zip", new Dictionary<string, string>
        {
            ["pkg/demo.schema.yaml"] = "schema:\n  schema_id: demo\n  name: Demo\n",
            ["pkg/default.custom.yaml"] = "HACKED",
            ["pkg/custom_phrase.txt"] = "HACKED",
            ["pkg/ifb_completions.txt"] = "HACKED",
            ["pkg/rime_ice.dict.yaml.ifb_orig"] = "HACKED",
            ["pkg/README.md"] = "ignored",
            ["pkg/existing.yaml"] = "NEW_VAL"
        });

        // 模拟写入中途出错 -> 必须回滚覆盖文件和新建文件
        Assert.Throws<IOException>(() => SchemaPackService.ImportFromFile(protectedZip, _rimeDir, onBeforeWrite: rel =>
        {
            if (rel.Equals("demo.schema.yaml", StringComparison.OrdinalIgnoreCase))
                throw new IOException("模拟磁盘写入失败");
        }));

        Assert.Equal("BEFORE_IMPORT", File.ReadAllText(Path.Combine(_rimeDir, "existing.yaml"), Encoding.UTF8));
        Assert.False(File.Exists(Path.Combine(_rimeDir, "demo.schema.yaml")));
        Assert.False(File.Exists(Path.Combine(_rimeDir, SchemaPackService.PacksManifest)));

        // 正常导入：受保护文件保持原样，existing.yaml 产生备份
        var ok = SchemaPackService.ImportFromFile(protectedZip, _rimeDir);
        Assert.Equal(["demo"], ok.Schemas);
        Assert.Equal(1, ok.BackedUpCount);
        Assert.Contains("default.custom.yaml", ok.Skipped);
        Assert.Contains("custom_phrase.txt", ok.Skipped);
        Assert.Contains("ifb_completions.txt", ok.Skipped);
        Assert.Contains("rime_ice.dict.yaml.ifb_orig", ok.Skipped);
        Assert.Equal("我的短语\tmd\t1\n", File.ReadAllText(Path.Combine(_rimeDir, "custom_phrase.txt"), Encoding.UTF8));
        Assert.Equal("ORIGINAL_ICE_DICT", File.ReadAllText(Path.Combine(_rimeDir, "rime_ice.dict.yaml.ifb_orig"), Encoding.UTF8));
        Assert.Equal("NEW_VAL", File.ReadAllText(Path.Combine(_rimeDir, "existing.yaml"), Encoding.UTF8));
    }

    [Fact]
    public void SafePackRemovalRestoresBackupKeepsSharedPersonalAndModifiedAndRollsBackOnFailure()
    {
        WriteFile(_rimeDir, "default.custom.yaml",
            "patch:\n  schema_list:\n    - schema: rime_ice\n    - schema: demo\n  menu/page_size: 7\n");
        // 雾凇主方案引用 en_dicts/cn_en（无 .txt 后缀）和 opencc/shared.json
        WriteFile(_rimeDir, "rime_ice.schema.yaml",
            "schema:\n  schema_id: rime_ice\n  name: 雾凇拼音\ncn_en:\n  user_dict: en_dicts/cn_en\nemoji:\n  opencc_config: shared.json\n");
        // 万象词库主入口
        WriteFile(_rimeDir, "rime_ice.dict.yaml", $"{WanxiangDictService.Marker} 18.4.1\nname: rime_ice\n");
        // 导入前原有文件
        WriteFile(_rimeDir, "shared_orig.yaml", "ORIG_CONTENT");

        var zip = CreateZip("demo_pack.zip", new Dictionary<string, string>
        {
            ["demo.schema.yaml"] = "schema:\n  schema_id: demo\n  name: 演示方案\ntranslator:\n  dictionary: demo\n",
            ["demo_extra.schema.yaml"] = "schema:\n  schema_id: demo_extra\n  name: 演示扩展\n",
            ["demo.dict.yaml"] = "name: demo\n...\n词\tci\n",
            ["lua/demo_only.lua"] = "return {}\n",
            ["shared_orig.yaml"] = "PACK_CONTENT",
            ["en_dicts/cn_en.txt"] = "AI\tai\n",
            ["opencc/shared.json"] = "{\"segmentation\":{\"dict\":{\"file\":\"shared_dict.txt\"}}}",
            ["opencc/shared_dict.txt"] = "a\tb\n",
            ["cn_dicts_common/user.dict.yaml"] = "name: user\n...\n自定义\tzi ding yi\n",
            ["demo.custom.yaml"] = "patch:\n  menu/page_size: 9\n",
            ["rime_ice.dict.yaml"] = "PACK_RIME_ICE_DICT"
        });

        var imported = SchemaPackService.ImportFromFile(zip, _rimeDir);
        Assert.Equal(2, imported.BackedUpCount); // shared_orig.yaml + rime_ice.dict.yaml

        // 重新把 rime_ice.dict.yaml 标记为万象，且用户修改了 demo.dict.yaml
        WriteFile(_rimeDir, "rime_ice.dict.yaml", $"{WanxiangDictService.Marker} 18.4.1\nname: rime_ice\n");
        WriteFile(_rimeDir, "demo.dict.yaml", "name: demo\n...\n用户加词\tyong hu jia ci\n");
        // 给 demo_extra 放一个默认自动生成补丁（应清理），保留 demo.custom.yaml（个人修改，绝不删）
        WriteFile(_rimeDir, "demo_extra.custom.yaml", $"{SettingsSyncEngine.WindowsDefaultMarker}\npatch:\n");
        WriteFile(_rimeDir, "build/demo.table.bin", "compiled");

        var plan = SchemaPackService.PlanPackRemoval(imported.Pack.Id, _rimeDir, _sharedDir);
        Assert.NotNull(plan);
        Assert.Null(plan!.BlockedReason);

        var byPath = plan.Files.ToDictionary(f => f.Path, f => f.Action, StringComparer.OrdinalIgnoreCase);
        Assert.Equal(SchemaPackService.PackFileAction.Delete, byPath["demo.schema.yaml"]);
        Assert.Equal(SchemaPackService.PackFileAction.Delete, byPath["demo_extra.schema.yaml"]);
        Assert.Equal(SchemaPackService.PackFileAction.Delete, byPath["lua/demo_only.lua"]);
        Assert.Equal(SchemaPackService.PackFileAction.RestoreBackup, byPath["shared_orig.yaml"]);
        Assert.Equal(SchemaPackService.PackFileAction.KeepModified, byPath["demo.dict.yaml"]);
        Assert.Equal(SchemaPackService.PackFileAction.KeepPersonal, byPath["cn_dicts_common/user.dict.yaml"]);
        Assert.Equal(SchemaPackService.PackFileAction.KeepPersonal, byPath["demo.custom.yaml"]);
        Assert.Equal(SchemaPackService.PackFileAction.KeepShared, byPath["rime_ice.dict.yaml"]);
        Assert.Equal(SchemaPackService.PackFileAction.KeepShared, byPath["en_dicts/cn_en.txt"]);
        Assert.Equal(SchemaPackService.PackFileAction.KeepShared, byPath["opencc/shared.json"]);
        Assert.Equal(SchemaPackService.PackFileAction.KeepShared, byPath["opencc/shared_dict.txt"]);
        Assert.Equal(["demo"], plan.SchemasToDisable);
        Assert.Equal(["rime_ice"], plan.NextEnabled);

        // 确认文案清晰包含关键说明
        var confirmText = SchemaPackManagerWindow.BuildRemovalConfirmMessage(plan, id => id == "demo" ? "演示方案" : id);
        Assert.Contains("「demo_pack」", confirmText);
        Assert.Contains("演示方案", confirmText);
        Assert.Contains("从备份恢复", confirmText);
        Assert.Contains("个人修改", confirmText);
        Assert.Contains("自动完整回滚", confirmText);

        // 先测试移除中途失败回滚
        var opCount = 0;
        var failed = SchemaPackService.RemoveImportedPack(
            imported.Pack.Id,
            _rimeDir,
            _sharedDir,
            onBeforeApplyOp: _ =>
            {
                if (++opCount == 2) throw new IOException("模拟文件被占用");
            });
        Assert.False(failed.Ok);
        Assert.Contains("已安全回滚", failed.Error);
        Assert.True(File.Exists(Path.Combine(_rimeDir, "demo.schema.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "demo_extra.schema.yaml")));
        Assert.Equal("PACK_CONTENT", File.ReadAllText(Path.Combine(_rimeDir, "shared_orig.yaml"), Encoding.UTF8));
        Assert.Contains("demo", RimeConfigService.LoadEnabledSchemas(_rimeDir, _sharedDir));

        // 正式执行安全整包移除
        var removed = SchemaPackService.RemoveImportedPack(imported.Pack.Id, _rimeDir, _sharedDir);
        Assert.True(removed.Ok);
        Assert.Equal(["demo"], removed.DisabledSchemas);
        Assert.False(File.Exists(Path.Combine(_rimeDir, "demo.schema.yaml")));
        Assert.False(File.Exists(Path.Combine(_rimeDir, "demo_extra.schema.yaml")));
        Assert.False(File.Exists(Path.Combine(_rimeDir, "lua", "demo_only.lua")));
        Assert.False(Directory.Exists(Path.Combine(_rimeDir, "lua"))); // 空子目录已清理
        Assert.False(File.Exists(Path.Combine(_rimeDir, "build", "demo.table.bin")));
        Assert.False(File.Exists(Path.Combine(_rimeDir, "demo_extra.custom.yaml"))); // 默认自动生成补丁已清理

        // 还原、保留与个人配置均完好
        Assert.Equal("ORIG_CONTENT", File.ReadAllText(Path.Combine(_rimeDir, "shared_orig.yaml"), Encoding.UTF8));
        Assert.Contains("用户加词", File.ReadAllText(Path.Combine(_rimeDir, "demo.dict.yaml"), Encoding.UTF8));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "demo.custom.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "cn_dicts_common", "user.dict.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "en_dicts", "cn_en.txt")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "opencc", "shared.json")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "opencc", "shared_dict.txt")));
        Assert.StartsWith(WanxiangDictService.Marker, File.ReadAllText(Path.Combine(_rimeDir, "rime_ice.dict.yaml"), Encoding.UTF8));

        // default.custom.yaml 仅移除 demo，保留 rime_ice 和 menu/page_size: 7
        Assert.Equal(["rime_ice"], RimeConfigService.LoadEnabledSchemas(_rimeDir, _sharedDir));
        Assert.Contains("menu/page_size: 7", File.ReadAllText(Path.Combine(_rimeDir, "default.custom.yaml"), Encoding.UTF8));
        Assert.Empty(SchemaPackService.ListImportedPacks(_rimeDir, _sharedDir));
    }

    [Fact]
    public void MultiPackSharedFilesArePreservedWhenOnePackIsRemoved()
    {
        WriteFile(_rimeDir, "default.custom.yaml", "patch:\n  schema_list:\n    - schema: rime_ice\n");
        WriteFile(_rimeDir, "common_pre.yaml", "BEFORE_BOTH");

        var zipA = CreateZip("pack_a.zip", new Dictionary<string, string>
        {
            ["alpha.schema.yaml"] = "schema:\n  schema_id: alpha\n  name: Alpha\n",
            ["shared_dict.dict.yaml"] = "name: shared_dict\n...\n甲\tjia\n",
            ["common_pre.yaml"] = "SHARED_V2"
        });
        var zipB = CreateZip("pack_b.zip", new Dictionary<string, string>
        {
            ["beta.schema.yaml"] = "schema:\n  schema_id: beta\n  name: Beta\n",
            ["shared_dict.dict.yaml"] = "name: shared_dict\n...\n甲\tjia\n",
            ["common_pre.yaml"] = "SHARED_V2"
        });

        var a = SchemaPackService.ImportFromFile(zipA, _rimeDir);
        // 确保 B 的导入时间戳晚于 A
        Thread.Sleep(15);
        var b = SchemaPackService.ImportFromFile(zipB, _rimeDir);

        var planA = SchemaPackService.PlanPackRemoval(a.Pack.Id, _rimeDir, _sharedDir);
        Assert.NotNull(planA);
        var mapA = planA!.Files.ToDictionary(f => f.Path, f => f.Action, StringComparer.OrdinalIgnoreCase);
        Assert.Equal(SchemaPackService.PackFileAction.Delete, mapA["alpha.schema.yaml"]);
        Assert.Equal(SchemaPackService.PackFileAction.KeepShared, mapA["shared_dict.dict.yaml"]);
        Assert.Equal(SchemaPackService.PackFileAction.KeepShared, mapA["common_pre.yaml"]);

        var outcomeA = SchemaPackService.RemoveImportedPack(a.Pack.Id, _rimeDir, _sharedDir);
        Assert.True(outcomeA.Ok);
        Assert.False(File.Exists(Path.Combine(_rimeDir, "alpha.schema.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "shared_dict.dict.yaml")));
        Assert.Equal("SHARED_V2", File.ReadAllText(Path.Combine(_rimeDir, "common_pre.yaml"), Encoding.UTF8));

        var remaining = SchemaPackService.ListImportedPacks(_rimeDir, _sharedDir);
        Assert.Single(remaining);
        Assert.Equal(b.Pack.Id, remaining[0].Id);
    }

    [Fact]
    public void LegacyRimeFrostPackMatchesPackTxtAndRemovesSafelyKeepingSharedAndPersonal()
    {
        // 验证旧白霜清单与 pack.txt 对齐（164 个可导入非受保护文件，不含 default.yaml / LICENSE / README.md / scripts/*.py）
        Assert.Equal(164, SchemaPackService.LegacyRimeFrostFileList.Length);
        Assert.Contains("rime_frost.schema.yaml", SchemaPackService.LegacyRimeFrostFiles);
        Assert.Contains("cn_dicts_common/user.dict.yaml", SchemaPackService.LegacyRimeFrostFiles);
        Assert.Contains("zh-moqi.gram", SchemaPackService.LegacyRimeFrostFiles);
        Assert.DoesNotContain("default.yaml", SchemaPackService.LegacyRimeFrostFiles);
        Assert.DoesNotContain("LICENSE", SchemaPackService.LegacyRimeFrostFiles);
        Assert.DoesNotContain("README.md", SchemaPackService.LegacyRimeFrostFiles);
        Assert.DoesNotContain("scripts/discover_new_words.py", SchemaPackService.LegacyRimeFrostFiles);

        // 模拟老用户目录：无 ifb_imported_packs.json，已有雾凇 + 旧白霜文件 + 个人配置
        WriteFile(_rimeDir, "default.custom.yaml",
            "patch:\n  schema_list:\n    - schema: rime_ice\n    - schema: stroke\n    - schema: rime_frost\n  menu/page_size: 6\n");
        WriteFile(_rimeDir, "rime_ice.schema.yaml",
            "schema:\n  schema_id: rime_ice\n  name: 雾凇拼音\ndependencies:\n  - melt_eng\ntranslators:\n  - lua_translator@*date_translator\ncn_en:\n  user_dict: en_dicts/cn_en\nemoji:\n  opencc_config: emoji.json\npunctuator:\n  symbols:\n    __include: symbols_v:/symbols\n");
        WriteFile(_rimeDir, "rime_ice.dict.yaml", "name: rime_ice\nimport_tables:\n  - cn_dicts/8105\n  - cn_dicts/base\n");
        WriteFile(_sharedDir, "essay.txt", "shared essay");
        WriteFile(_sharedDir, "stroke.schema.yaml", "schema:\n  schema_id: stroke\n  name: 五笔画\n");

        // 写入部分代表性旧白霜文件（覆盖独有文件、共享文件、内置方案、个人词库与自定义补丁）
        WriteFile(_rimeDir, "rime_frost.schema.yaml", "schema:\n  schema_id: rime_frost\n  name: 白霜拼音\n");
        WriteFile(_rimeDir, "rime_frost.dict.yaml", "name: rime_frost\n");
        WriteFile(_rimeDir, "rime_frost_double_pinyin_flypy.schema.yaml", "schema:\n  schema_id: rime_frost_double_pinyin_flypy\n  name: 白霜小鹤\n");
        WriteFile(_rimeDir, "rime_frost_t9.schema.yaml", "schema:\n  schema_id: rime_frost_t9\n  name: 白霜九键\n");
        WriteFile(_rimeDir, "cn_dicts_cell/food.dict.yaml", "food");
        WriteFile(_rimeDir, "lua/t9_preedit.lua", "return {}");
        WriteFile(_rimeDir, "zh-moqi.gram", "gram");
        WriteFile(_rimeDir, "cn_dicts/8105.dict.yaml", "8105");
        WriteFile(_rimeDir, "cn_dicts/base.dict.yaml", "base");
        WriteFile(_rimeDir, "stroke.schema.yaml", "schema:\n  schema_id: stroke\n  name: 五笔画\ntranslator:\n  dictionary: stroke\n");
        WriteFile(_rimeDir, "stroke.dict.yaml", "name: stroke\n");
        WriteFile(_rimeDir, "melt_eng.schema.yaml", "schema:\n  schema_id: melt_eng\ntranslator:\n  dictionary: melt_eng\n");
        WriteFile(_rimeDir, "melt_eng.dict.yaml", "name: melt_eng\nimport_tables:\n  - en_dicts/en\n");
        WriteFile(_rimeDir, "en_dicts/en.dict.yaml", "name: en\n");
        WriteFile(_rimeDir, "en_dicts/cn_en.txt", "VSCode\tvscode\n");
        WriteFile(_rimeDir, "opencc/emoji.json", "{\"file\":\"emoji.txt\"}");
        WriteFile(_rimeDir, "opencc/emoji.txt", "笑\t😄\n");
        WriteFile(_rimeDir, "symbols_v.yaml", "symbols:\n");
        WriteFile(_rimeDir, "lua/date_translator.lua", "return {}");
        WriteFile(_rimeDir, "essay.txt", "essay");
        WriteFile(_rimeDir, "cn_dicts_common/user.dict.yaml", "my personal words");
        WriteFile(_rimeDir, "rime_frost.custom.yaml", "patch:\n  switches:\n");

        // 自动识别为旧版白霜包
        var packs = SchemaPackService.ListImportedPacks(_rimeDir, _sharedDir);
        var legacy = Assert.Single(packs);
        Assert.Equal(SchemaPackService.LegacyRimeFrostId, legacy.Id);
        Assert.Equal(SchemaPackService.LegacyRimeFrostName, legacy.Name);
        Assert.True(legacy.Legacy);
        Assert.Contains("rime_frost", legacy.Schemas);
        Assert.DoesNotContain("melt_eng", legacy.Schemas);

        var summary = SchemaPackManagerWindow.BuildPackSummary(legacy, ["rime_ice", "stroke", "rime_frost"], id => id);
        Assert.Contains("已启用", summary);

        // 整包移除旧白霜
        // 使用本测试的精简旧包摘要，避免把手写样本当成用户修改过的文件。
        foreach (var record in legacy.Files)
        {
            Assert.NotEmpty(record.Sha256);
            record.Sha256 = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(
                File.ReadAllBytes(Path.Combine(_rimeDir, record.Path)))).ToLowerInvariant();
        }
        SchemaPackService.SaveStoredPacks(_rimeDir, [legacy]);
        var outcome = SchemaPackService.RemoveImportedPack(legacy.Id, _rimeDir, _sharedDir);
        Assert.True(outcome.Ok);
        Assert.Equal(["rime_frost"], outcome.DisabledSchemas);

        // 白霜独有文件全部移除
        Assert.False(File.Exists(Path.Combine(_rimeDir, "rime_frost.schema.yaml")));
        Assert.False(File.Exists(Path.Combine(_rimeDir, "rime_frost.dict.yaml")));
        Assert.False(File.Exists(Path.Combine(_rimeDir, "rime_frost_double_pinyin_flypy.schema.yaml")));
        Assert.False(File.Exists(Path.Combine(_rimeDir, "rime_frost_t9.schema.yaml")));
        Assert.False(File.Exists(Path.Combine(_rimeDir, "cn_dicts_cell", "food.dict.yaml")));
        Assert.False(File.Exists(Path.Combine(_rimeDir, "lua", "t9_preedit.lua")));
        Assert.False(File.Exists(Path.Combine(_rimeDir, "zh-moqi.gram")));

        // 共享文件与内置依赖全部保留
        Assert.True(File.Exists(Path.Combine(_rimeDir, "cn_dicts", "8105.dict.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "cn_dicts", "base.dict.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "stroke.schema.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "stroke.dict.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "melt_eng.schema.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "melt_eng.dict.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "en_dicts", "en.dict.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "en_dicts", "cn_en.txt")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "opencc", "emoji.json")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "opencc", "emoji.txt")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "symbols_v.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "lua", "date_translator.lua")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "essay.txt")));

        // 个人词库、个人配置与无关设置完整保留
        Assert.True(File.Exists(Path.Combine(_rimeDir, "cn_dicts_common", "user.dict.yaml")));
        Assert.True(File.Exists(Path.Combine(_rimeDir, "rime_frost.custom.yaml")));
        Assert.Equal(["rime_ice", "stroke"], RimeConfigService.LoadEnabledSchemas(_rimeDir, _sharedDir));
        Assert.Contains("menu/page_size: 6", File.ReadAllText(Path.Combine(_rimeDir, "default.custom.yaml"), Encoding.UTF8));
        Assert.Empty(SchemaPackService.ListImportedPacks(_rimeDir, _sharedDir));
    }

    [Fact]
    public void ReimportingRimeFrostUpgradesLegacyDetectionWithoutDuplicates()
    {
        WriteFile(_rimeDir, "rime_frost.schema.yaml", "schema:\n  schema_id: rime_frost\n  name: 白霜拼音\n");
        var before = SchemaPackService.ListImportedPacks(_rimeDir, _sharedDir);
        Assert.Single(before);
        Assert.True(before[0].Legacy);

        var zip = CreateZip("rime-frost-v2.zip", new Dictionary<string, string>
        {
            ["rime_frost.schema.yaml"] = "schema:\n  schema_id: rime_frost\n  name: 白霜拼音\n# v2\n",
            ["rime_frost_double_pinyin_flypy.schema.yaml"] = "schema:\n  schema_id: rime_frost_double_pinyin_flypy\n  name: 白霜小鹤\n"
        });

        var res = SchemaCatalogService.ImportFromFile(zip, _rimeDir);
        Assert.Equal("rime_frost", res.DefaultSchema);
        Assert.NotNull(res.Pack);
        Assert.False(res.Pack!.Legacy);

        var after = SchemaPackService.ListImportedPacks(_rimeDir, _sharedDir);
        Assert.Single(after);
        Assert.False(after[0].Legacy);
        Assert.Equal(SchemaPackService.LegacyRimeFrostName, after[0].Name);
    }
}
