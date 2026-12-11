using System.IO;
using System.Text;
using IfboardWin.Models;

namespace IfboardWin.Services;

public static class RimeConfigService
{
    public static RimePreferences LoadPreferences()
    {
        var prefs = new RimePreferences();

        if (File.Exists(Paths.DefaultCustomYaml))
        {
            var lines = File.ReadAllLines(Paths.DefaultCustomYaml, Encoding.UTF8);
            var schemas = new List<string>();
            bool inSchemaList = false;
            foreach (var raw in lines)
            {
                var line = raw.Trim();
                if (line.StartsWith("schema_list:", StringComparison.OrdinalIgnoreCase))
                {
                    inSchemaList = true;
                    continue;
                }
                if (inSchemaList)
                {
                    if (line.StartsWith("- schema:", StringComparison.OrdinalIgnoreCase))
                    {
                        var id = line["- schema:".Length..].Split('#')[0].Trim();
                        if (!string.IsNullOrEmpty(id)) schemas.Add(id);
                        continue;
                    }
                    if (!string.IsNullOrEmpty(line) && !line.StartsWith("#"))
                        inSchemaList = false;
                }

                if (line.StartsWith("menu/page_size:", StringComparison.OrdinalIgnoreCase) &&
                    int.TryParse(line["menu/page_size:".Length..].Split('#')[0].Trim(), out var ps))
                {
                    prefs.PageSize = Math.Clamp(ps, 5, 9);
                }
                else if (line.Contains("Shift_L: noop", StringComparison.Ordinal))
                {
                    prefs.CtrlSpaceOnlySwitch = true;
                }
                else if (line.Contains("accept: Tab, send: Page_Down", StringComparison.Ordinal))
                {
                    prefs.TabPageFlip = true;
                }
            }

            if (schemas.Count > 0)
            {
                prefs.PrimarySchema = schemas[0] == "double_pinyin_flypy" ? "double_pinyin_flypy" : "rime_ice";
                prefs.KeepBothSchemas = schemas.Contains("rime_ice") && schemas.Contains("double_pinyin_flypy");
            }
        }

        var primaryCustomYaml = prefs.PrimarySchema == "rime_ice"
            ? Paths.RimeIceCustomYaml
            : Paths.FlypyCustomYaml;
        var fallbackCustomYaml = prefs.PrimarySchema == "rime_ice"
            ? Paths.FlypyCustomYaml
            : Paths.RimeIceCustomYaml;
        var activeYaml = File.Exists(primaryCustomYaml)
            ? primaryCustomYaml
            : (File.Exists(fallbackCustomYaml) ? fallbackCustomYaml : null);

        if (activeYaml != null)
        {
            var txt = File.ReadAllText(activeYaml, Encoding.UTF8);
            prefs.FuzzyEnEng = txt.Contains("derive/eng$/en/", StringComparison.Ordinal);
            prefs.FuzzyInIng = txt.Contains("derive/ing$/in/", StringComparison.Ordinal);
            prefs.FuzzyZhChSh = txt.Contains("derive/^([zcs])h/$1/", StringComparison.Ordinal);
            prefs.GrammarEnabled = txt.Contains("language: wanxiang-lts-zh-hans", StringComparison.Ordinal);
            prefs.AsciiAutoSpace = txt.Contains(AsciiAutoSpaceProcessor, StringComparison.Ordinal);
            if (txt.Contains("translator/enable_correction: false", StringComparison.Ordinal))
                prefs.EnableCorrection = false;
            else if (txt.Contains("translator/enable_correction: true", StringComparison.Ordinal))
                prefs.EnableCorrection = true;
        }
        else
        {
            prefs.GrammarEnabled = GrammarModelService.IsLocalModelValid();
        }

        if (File.Exists(Paths.FlypyCustomYaml))
        {
            var flypyTxt = File.ReadAllText(Paths.FlypyCustomYaml, Encoding.UTF8);
            prefs.KeepRawFlypyPreedit = flypyTxt.Contains("translator/preedit_format:", StringComparison.Ordinal);
            prefs.AsciiPunctDefault |= AsciiPunctResetOn(flypyTxt);
        }
        if (File.Exists(Paths.RimeIceCustomYaml))
            prefs.AsciiPunctDefault |= AsciiPunctResetOn(File.ReadAllText(Paths.RimeIceCustomYaml, Encoding.UTF8));

        return prefs;
    }

    public static void ApplyPreferences(RimePreferences prefs)
    {
        Directory.CreateDirectory(Paths.RimeUserDir);
        EnsureCustomPhrasePlaceholders();
        WriteDefaultCustomYaml(prefs);
        PatchDefaultYamlTabBinding(prefs.TabPageFlip);
        WriteAsciiAutoSpaceLua();
        WriteSelectAllLua();
        WriteLearnLua();
        WriteRimeIceCustomYaml(prefs);
        WriteFlypyCustomYaml(prefs);
    }

    /// <summary>启用或关闭万象语法模型配置（下载完成后自动启用、卸载后自动关闭，避免缺文件时引用悬挂）</summary>
    public static void SetGrammarEnabled(bool enabled)
    {
        var prefs = LoadPreferences();
        prefs.GrammarEnabled = enabled && GrammarModelService.IsLocalModelValid();
        ApplyPreferences(prefs);
    }

    private const string AsciiAutoSpaceProcessor = "lua_processor@*ifb_ascii_autospace";

    /// <summary>配置里 ascii_punct 开关是否写了 reset: 1（中文输入默认英文标点）；只看这一项，不会读到下一个开关的 reset</summary>
    private static bool AsciiPunctResetOn(string yaml) =>
        System.Text.RegularExpressions.Regex.IsMatch(yaml,
            @"name:\s*ascii_punct\s*\r?\n(?:[ \t]+(?=[^ \t\-\r\n])(?!reset:)[^\r\n]*\r?\n)*?[ \t]+reset:\s*1\b");

    /// <summary>两个方案共用的开关补丁：中文 / 英文标点默认值按设置写</summary>
    private static void AppendSwitches(StringBuilder sb, RimePreferences prefs)
    {
        sb.AppendLine("  switches:");
        sb.AppendLine("    - name: ascii_mode");
        sb.AppendLine("      states: [ 中, Ａ ]");
        sb.AppendLine("      reset: 0");
        sb.AppendLine("    - name: ascii_punct");
        sb.AppendLine("      states: [ ¥, $ ]");
        // 默认中文标点；设置里勾选「中文输入默认用英文标点」时为 1（Ctrl+. 都可临时切换）
        sb.AppendLine($"      reset: {(prefs.AsciiPunctDefault ? 1 : 0)}");
        sb.AppendLine("    - name: traditionalization");
        sb.AppendLine("      states: [ 简, 繁 ]");
        sb.AppendLine("    - name: emoji");
        sb.AppendLine("      states: [ 💀, 😄 ]");
        sb.AppendLine("      reset: 1");
        sb.AppendLine("    - name: full_shape");
        sb.AppendLine("      states: [ 半角, 全角 ]");
        sb.AppendLine("    - name: search_single_char");
        sb.AppendLine("      states: [正常, 单字]");
        sb.AppendLine("      abbrev: [词, 单]");
        sb.AppendLine();
    }

    /// <summary>写出英文模式自动空格的 Lua 处理器（是否启用由方案补丁决定）</summary>
    private static void WriteAsciiAutoSpaceLua()
    {
        var dir = Path.Combine(Paths.RimeUserDir, "lua");
        Directory.CreateDirectory(dir);
        File.WriteAllText(Path.Combine(dir, "ifb_ascii_autospace.lua"), AsciiAutoSpaceLua.Source, new UTF8Encoding(false));
    }

    /// <summary>写出「打拼音时 Ctrl+A 全选拼音」的 Lua 处理器（始终启用）</summary>
    private static void WriteSelectAllLua()
    {
        var dir = Path.Combine(Paths.RimeUserDir, "lua");
        Directory.CreateDirectory(dir);
        File.WriteAllText(Path.Combine(dir, SelectAllLua.FileName), SelectAllLua.Source, new UTF8Encoding(false));
        File.WriteAllText(Path.Combine(dir, SelectAllLua.FilterFileName), SelectAllLua.FilterSource, new UTF8Encoding(false));
    }

    private static void AppendSelectAllPatch(StringBuilder sb)
    {
        sb.AppendLine("  # 打拼音时 Ctrl+A 全选拼音，退格一次删光");
        sb.AppendLine(SelectAllLua.PatchLine);
        sb.AppendLine("  # 自学习新词（英文模式下打的词也学）+ 个人补全词条 ifb_completions.txt");
        sb.AppendLine(LearnLua.ProcessorPatchLine);
        sb.AppendLine(CombinedFilterPatchLine);
    }

    /// <summary>engine/filters/+ 只能有一行：自学习过滤器排在前面，全选拼音的显示过滤器也能作用到补全候选上</summary>
    private const string CombinedFilterPatchLine =
        "  engine/filters/+: [ " + LearnLua.Filter + ", " + SelectAllLua.Filter + " ]";

    /// <summary>写出自学习的 Lua（过滤器 + 英文模式处理器）和个人补全词条占位文件</summary>
    private static void WriteLearnLua()
    {
        var dir = Path.Combine(Paths.RimeUserDir, "lua");
        Directory.CreateDirectory(dir);
        File.WriteAllText(Path.Combine(dir, LearnLua.FileName), LearnLua.Source, new UTF8Encoding(false));
        File.WriteAllText(Path.Combine(dir, LearnLua.ProcessorFileName), LearnLua.ProcessorSource, new UTF8Encoding(false));
        LearnLua.EnsureCompletionsPlaceholder();
    }

    private static bool FileDiffers(string path, string content) =>
        !File.Exists(path) || File.ReadAllText(path, Encoding.UTF8).Replace("\r\n", "\n") != content;

    /// <summary>
    /// 启动时自愈：Lua 文件缺失 / 过期就重写；方案补丁里没有这个处理器就在 patch: 下补一行。
    /// 返回 true 表示改动了方案补丁，需要重新部署。
    /// </summary>
    public static bool EnsureSelectAllInstalled()
    {
        if (!Directory.Exists(Paths.RimeUserDir)) return false;
        var luaPath = Path.Combine(Paths.RimeUserDir, "lua", SelectAllLua.FileName);
        var filterPath = Path.Combine(Paths.RimeUserDir, "lua", SelectAllLua.FilterFileName);
        var luaChanged = !File.Exists(luaPath) || File.ReadAllText(luaPath, Encoding.UTF8) != SelectAllLua.Source
                         || !File.Exists(filterPath) || File.ReadAllText(filterPath, Encoding.UTF8) != SelectAllLua.FilterSource;
        if (luaChanged) WriteSelectAllLua();

        var luaDir = Path.Combine(Paths.RimeUserDir, "lua");
        if (FileDiffers(Path.Combine(luaDir, LearnLua.FileName), LearnLua.Source) ||
            FileDiffers(Path.Combine(luaDir, LearnLua.ProcessorFileName), LearnLua.ProcessorSource))
        {
            WriteLearnLua();
            luaChanged = true;
        }
        LearnLua.EnsureCompletionsPlaceholder();
        // 英文模式自动空格的脚本也要和自学习配合（吞掉的字母要告诉它）：已经装了的就更新
        var autoSpacePath = Path.Combine(luaDir, "ifb_ascii_autospace.lua");
        if (File.Exists(autoSpacePath) && FileDiffers(autoSpacePath, AsciiAutoSpaceLua.Source.Replace("\r\n", "\n")))
        {
            WriteAsciiAutoSpaceLua();
            luaChanged = true;
        }

        var patched = false;
        foreach (var yaml in new[] { Paths.RimeIceCustomYaml, Paths.FlypyCustomYaml })
        {
            if (!File.Exists(yaml)) continue;
            var txt = File.ReadAllText(yaml, Encoding.UTF8);
            if (txt.Contains(SelectAllLua.Processor, StringComparison.Ordinal) &&
                txt.Contains(SelectAllLua.Filter, StringComparison.Ordinal) &&
                txt.Contains(LearnLua.Processor, StringComparison.Ordinal) &&
                txt.Contains(LearnLua.Filter, StringComparison.Ordinal)) continue;
            var m = System.Text.RegularExpressions.Regex.Match(txt, @"^patch:[ \t]*\r?\n", System.Text.RegularExpressions.RegexOptions.Multiline);
            if (!m.Success) continue;
            var nl = txt.Contains("\r\n") ? "\r\n" : "\n";
            var add = "";
            if (!txt.Contains(SelectAllLua.Processor, StringComparison.Ordinal))
                add += "  # 打拼音时 Ctrl+A 全选拼音，退格一次删光" + nl + SelectAllLua.PatchLine + nl;
            if (!txt.Contains(LearnLua.Processor, StringComparison.Ordinal))
                add += "  # 自学习新词（英文模式下打的词也学）+ 个人补全词条 ifb_completions.txt" + nl + LearnLua.ProcessorPatchLine + nl;
            // engine/filters/+ 只能出现一次：已有这一行就把缺的过滤器插进列表，没有就补一整行
            var filtersLine = System.Text.RegularExpressions.Regex.Match(txt, @"^([ \t]*engine/filters/\+:[ \t]*\[)[ \t]*",
                System.Text.RegularExpressions.RegexOptions.Multiline);
            var missing = new List<string>();
            if (!txt.Contains(LearnLua.Filter, StringComparison.Ordinal)) missing.Add(LearnLua.Filter);
            if (!txt.Contains(SelectAllLua.Filter, StringComparison.Ordinal)) missing.Add(SelectAllLua.Filter);
            if (missing.Count > 0)
            {
                if (filtersLine.Success)
                    txt = txt.Remove(filtersLine.Index, filtersLine.Length)
                        .Insert(filtersLine.Index, filtersLine.Groups[1].Value + " " + string.Join(", ", missing) + ", ");
                else
                    add += "  engine/filters/+: [ " + string.Join(", ", missing) + " ]" + nl;
            }
            m = System.Text.RegularExpressions.Regex.Match(txt, @"^patch:[ \t]*\r?\n", System.Text.RegularExpressions.RegexOptions.Multiline);
            txt = txt.Insert(m.Index + m.Length, add);
            File.WriteAllText(yaml, txt, new UTF8Encoding(false));
            patched = true;
        }
        // Lua 内容变了也要重新部署，Rime 才会重新加载脚本
        return patched || luaChanged;
    }

    private static void AppendAsciiAutoSpacePatch(StringBuilder sb, RimePreferences prefs)
    {
        if (!prefs.AsciiAutoSpace) return;
        sb.AppendLine("  # 英文模式下「.」「,」后自动加空格");
        sb.AppendLine($"  engine/processors/@before 0: {AsciiAutoSpaceProcessor}");
    }

    public static void EnsureCustomPhrasePlaceholders()
    {
        if (Directory.Exists(Paths.RimeUserDir)) LearnLua.EnsureCompletionsPlaceholder();
        foreach (var fileName in new[] { "custom_phrase.txt", "custom_phrase_double.txt" })
        {
            var p = Path.Combine(Paths.RimeUserDir, fileName);
            if (!File.Exists(p))
            {
                File.WriteAllText(
                    p,
                    "# Rime table\n# encoding: utf-8\n# 格式：词条<Tab>编码<Tab>权重（可自行追加常用短语）\n",
                    new UTF8Encoding(false)
                );
            }
        }
    }

    /// <summary>
    /// 从云端拉取设置后，确保桌面端依赖的支撑文件与 default.yaml Tab 规则与当前配置一致。
    /// </summary>
    public static void EnsurePostSyncSupportFiles()
    {
        EnsureCustomPhrasePlaceholders();
        var prefs = LoadPreferences();
        PatchDefaultYamlTabBinding(prefs.TabPageFlip);
        EnsureSelectAllInstalled();
        if (prefs.AsciiAutoSpace)
            WriteAsciiAutoSpaceLua();
    }

    private static void WriteDefaultCustomYaml(RimePreferences prefs)
    {
        var secondary = prefs.PrimarySchema == "rime_ice" ? "double_pinyin_flypy" : "rime_ice";
        var sb = new StringBuilder();
        sb.AppendLine("# Generated by Ifboard Desktop");
        sb.AppendLine("patch:");
        sb.AppendLine("  schema_list:");
        sb.AppendLine($"    - schema: {prefs.PrimarySchema}");
        if (prefs.KeepBothSchemas)
            sb.AppendLine($"    - schema: {secondary}");
        sb.AppendLine();
        sb.AppendLine($"  menu/page_size: {Math.Clamp(prefs.PageSize, 5, 9)}");
        sb.AppendLine();

        if (prefs.CtrlSpaceOnlySwitch)
        {
            sb.AppendLine("  # 屏蔽单按 Shift / Ctrl 误触切换中英，统一使用 Ctrl+Space");
            sb.AppendLine("  ascii_composer:");
            sb.AppendLine("    good_old_caps_lock: true");
            sb.AppendLine("    switch_key:");
            sb.AppendLine("      Caps_Lock: noop");
            sb.AppendLine("      Shift_L: noop");
            sb.AppendLine("      Shift_R: noop");
            sb.AppendLine("      Control_L: noop");
            sb.AppendLine("      Control_R: noop");
            sb.AppendLine();
        }

        sb.AppendLine("  key_binder/bindings/+:");
        if (prefs.CtrlSpaceOnlySwitch)
            sb.AppendLine("    - { when: always, accept: Control+space, toggle: ascii_mode }");
        sb.AppendLine("    - { when: always, accept: Control+Shift+F, toggle: traditionalization }");
        sb.AppendLine("    - { when: always, accept: Control+Shift+f, toggle: traditionalization }");
        sb.AppendLine("    - { when: always, accept: Control+period, toggle: ascii_punct }");
        if (prefs.TabPageFlip)
        {
            sb.AppendLine("    - { when: has_menu, accept: Tab, send: Page_Down }");
            sb.AppendLine("    - { when: has_menu, accept: Shift+Tab, send: Page_Up }");
        }
        sb.AppendLine("    - { when: paging, accept: comma, send: Page_Up }");
        sb.AppendLine("    - { when: has_menu, accept: period, send: Page_Down }");

        File.WriteAllText(Paths.DefaultCustomYaml, sb.ToString(), new UTF8Encoding(false));
    }

    /// <summary>
    /// 雾凇默认 default.yaml 中 { when: composing, accept: Tab, send: Shift+Right } 会先拦截 Tab 键，
    /// 当用户开启「Tab / Shift+Tab 翻页」时需注释掉该规则以避免吞掉翻页事件。
    /// </summary>
    public static void PatchDefaultYamlTabBinding(bool enableTabFlip)
    {
        if (!File.Exists(Paths.DefaultYaml)) return;
        var content = File.ReadAllText(Paths.DefaultYaml, Encoding.UTF8);
        const string activeRule = "- { when: composing, accept: Tab, send: Shift+Right }";
        const string commentedRule = "# - { when: composing, accept: Tab, send: Shift+Right }  # disabled by Ifboard Tab paging";

        if (enableTabFlip && content.Contains(activeRule, StringComparison.Ordinal) &&
            !content.Contains(commentedRule, StringComparison.Ordinal))
        {
            content = content.Replace(activeRule, commentedRule, StringComparison.Ordinal);
            File.WriteAllText(Paths.DefaultYaml, content, new UTF8Encoding(false));
        }
        else if (!enableTabFlip && content.Contains(commentedRule, StringComparison.Ordinal))
        {
            content = content.Replace(commentedRule, activeRule, StringComparison.Ordinal);
            File.WriteAllText(Paths.DefaultYaml, content, new UTF8Encoding(false));
        }
    }

    private static void WriteRimeIceCustomYaml(RimePreferences prefs)
    {
        var sb = new StringBuilder();
        sb.AppendLine("# Generated by Ifboard Desktop");
        sb.AppendLine("patch:");
        AppendIconPatchIfPresent(sb);

        if (prefs.GrammarEnabled && GrammarModelService.IsLocalModelValid())
            AppendGrammarPatch(sb);
        sb.AppendLine($"  translator/enable_correction: {(prefs.EnableCorrection ? "true" : "false")}");
        AppendAsciiAutoSpacePatch(sb, prefs);
        AppendSelectAllPatch(sb);
        AppendSwitches(sb, prefs);

        if (prefs.FuzzyEnEng || prefs.FuzzyInIng || prefs.FuzzyZhChSh)
        {
            sb.AppendLine("  speller/algebra/+:");
            if (prefs.FuzzyZhChSh)
            {
                sb.AppendLine("    - derive/^([zcs])h/$1/");
                sb.AppendLine("    - derive/^([zcs])([^h])/$1h$2/");
            }
            if (prefs.FuzzyEnEng)
            {
                sb.AppendLine("    - derive/eng$/en/");
                sb.AppendLine("    - derive/en$/eng/");
            }
            if (prefs.FuzzyInIng)
            {
                sb.AppendLine("    - derive/ing$/in/");
                sb.AppendLine("    - derive/in$/ing/");
            }
        }

        File.WriteAllText(Paths.RimeIceCustomYaml, sb.ToString(), new UTF8Encoding(false));
    }

    private static void WriteFlypyCustomYaml(RimePreferences prefs)
    {
        var sb = new StringBuilder();
        sb.AppendLine("# Generated by Ifboard Desktop");
        sb.AppendLine("patch:");
        AppendIconPatchIfPresent(sb);

        if (prefs.GrammarEnabled && GrammarModelService.IsLocalModelValid())
            AppendGrammarPatch(sb);
        sb.AppendLine($"  translator/enable_correction: {(prefs.EnableCorrection ? "true" : "false")}");
        AppendAsciiAutoSpacePatch(sb, prefs);
        AppendSelectAllPatch(sb);

        AppendSwitches(sb, prefs);

        if (prefs.KeepRawFlypyPreedit)
        {
            sb.AppendLine("  # 保持输入栏显示紧凑双拼编码而非展开为全拼");
            sb.AppendLine("  translator/preedit_format:");
            sb.AppendLine("    - xform/(?<=[A-Z])\\s(?=[A-Z])//");
            sb.AppendLine();
        }

        sb.AppendLine("  speller/algebra:");
        sb.AppendLine("    - erase/^xx$/");
        if (prefs.FuzzyZhChSh)
        {
            sb.AppendLine("    - derive/^([zcs])h/$1/");
            sb.AppendLine("    - derive/^([zcs])([^h])/$1h$2/");
        }
        if (prefs.FuzzyEnEng)
        {
            sb.AppendLine("    - derive/eng$/en/");
            sb.AppendLine("    - derive/en$/eng/");
        }
        if (prefs.FuzzyInIng)
        {
            sb.AppendLine("    - derive/ing$/in/");
            sb.AppendLine("    - derive/in$/ing/");
        }
        sb.AppendLine("    - derive/^([jqxy])u$/$1v/");
        sb.AppendLine("    - derive/^([aoe])([ioun])$/$1$1$2/");
        sb.AppendLine("    - xform/^([aoe])(ng)?$/$1$1$2/");
        sb.AppendLine("    - xform/iu$/Ⓠ/");
        sb.AppendLine("    - xform/(.)ei$/$1Ⓦ/");
        sb.AppendLine("    - xform/uan$/Ⓡ/");
        sb.AppendLine("    - xform/[uv]e$/Ⓣ/");
        sb.AppendLine("    - xform/un$/Ⓨ/");
        sb.AppendLine("    - xform/^sh/Ⓤ/");
        sb.AppendLine("    - xform/^ch/Ⓘ/");
        sb.AppendLine("    - xform/^zh/Ⓥ/");
        sb.AppendLine("    - xform/uo$/Ⓞ/");
        sb.AppendLine("    - xform/ie$/Ⓟ/");
        sb.AppendLine("    - xform/(.)i?ong$/$1Ⓢ/");
        sb.AppendLine("    - xform/ing$|uai$/Ⓚ/");
        sb.AppendLine("    - xform/(.)ai$/$1Ⓓ/");
        sb.AppendLine("    - xform/(.)en$/$1Ⓕ/");
        sb.AppendLine("    - xform/(.)eng$/$1Ⓖ/");
        sb.AppendLine("    - xform/[iu]ang$/Ⓛ/");
        sb.AppendLine("    - xform/(.)ang$/$1Ⓗ/");
        sb.AppendLine("    - xform/ian$/Ⓜ/");
        sb.AppendLine("    - xform/(.)an$/$1Ⓙ/");
        sb.AppendLine("    - xform/(.)ou$/$1Ⓩ/");
        sb.AppendLine("    - xform/[iu]a$/Ⓧ/");
        sb.AppendLine("    - xform/iao$/Ⓝ/");
        sb.AppendLine("    - xform/(.)ao$/$1Ⓒ/");
        sb.AppendLine("    - xform/ui$/Ⓥ/");
        sb.AppendLine("    - xform/in$/Ⓑ/");
        sb.AppendLine("    - xlit/ⓆⓌⓇⓉⓎⓊⒾⓄⓅⓈⒹⒻⒼⒽⒿⓀⓁⓏⓍⒸⓋⒷⓃⓂ/qwrtyuiopsdfghjklzxcvbnm/");

        File.WriteAllText(Paths.FlypyCustomYaml, sb.ToString(), new UTF8Encoding(false));
    }

    private static void AppendIconPatchIfPresent(StringBuilder sb)
    {
        if (!File.Exists(Path.Combine(Paths.RimeUserDir, "icons", "cn.ico"))) return;
        sb.AppendLine("  schema/icon: \"icons/cn.ico\"");
        sb.AppendLine("  schema/zhung_icon: \"icons/cn.ico\"");
        sb.AppendLine("  schema/ascii_icon: \"icons/en.ico\"");
        sb.AppendLine("  schema/half_icon: \"icons/half.ico\"");
        sb.AppendLine("  schema/full_icon: \"icons/full.ico\"");
        sb.AppendLine();
    }

    private static void AppendGrammarPatch(StringBuilder sb)
    {
        sb.AppendLine("  grammar:");
        sb.AppendLine("    language: wanxiang-lts-zh-hans");
        sb.AppendLine("    collocation_max_length: 6");
        sb.AppendLine("    collocation_min_length: 3");
        sb.AppendLine("    collocation_penalty: -14");
        sb.AppendLine("    non_collocation_penalty: -6");
        sb.AppendLine("    weak_collocation_penalty: -100");
        sb.AppendLine("    rear_penalty: -20");
        sb.AppendLine("  translator/contextual_suggestions: false");
        sb.AppendLine("  translator/max_homophones: 8");
        sb.AppendLine();
    }
}
