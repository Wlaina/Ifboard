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
            var rawText = File.ReadAllText(Paths.DefaultCustomYaml, Encoding.UTF8).TrimStart('\uFEFF');
            var lines = rawText.Replace("\r\n", "\n").Split('\n');
            // 这几项是「有这一行才算打开」，文件在就不能沿用默认的 true
            var text = string.Join('\n', lines.Where(l => !l.TrimStart().StartsWith('#')));
            prefs.TabPageFlip = text.Contains("accept: Tab, send: Page_Down", StringComparison.Ordinal);
            prefs.CommaPeriodPageFlip = text.Contains("accept: period, send: Page_Down", StringComparison.Ordinal);
            prefs.MinusEqualPageFlip = !text.Contains("accept: equal, send: equal", StringComparison.Ordinal);
            prefs.BracketPageFlip = text.Contains("accept: bracketright, send: Page_Down", StringComparison.Ordinal);
            prefs.SemicolonQuoteSelect = text.Contains("accept: semicolon, send: 2", StringComparison.Ordinal);
            prefs.ExpandCandidates = !text.Contains(ExpandCandidatesKey + ": false", StringComparison.Ordinal);
            ReadHotkeys(text, prefs);
            ReadShiftSwitch(text, prefs);
            foreach (var raw in lines)
            {
                var line = raw.Trim();
                if (line.StartsWith("menu/page_size:", StringComparison.OrdinalIgnoreCase) &&
                    int.TryParse(line["menu/page_size:".Length..].Split('#')[0].Trim(), out var ps))
                {
                    prefs.PageSize = Math.Clamp(ps, 5, 9);
                }
            }

            if (ParseSchemaList(rawText) is { Count: > 0 } schemas)
                ApplySchemaListToPrefs(schemas, prefs);
        }

        // 墨奇音形和用户自己的方案没有模糊音、语法模型这些项，设置从雾凇 / 小鹤的补丁里读
        var candidates = new List<string>();
        if (RimeSchemaCatalog.Find(prefs.PrimarySchema) is { } known && known.Id != RimeSchemaCatalog.Moqi)
            candidates.Add(RimeSchemaCatalog.CustomFile(known.Id));
        candidates.Add(Paths.RimeIceCustomYaml);
        candidates.Add(Paths.FlypyCustomYaml);
        var activeYaml = candidates.FirstOrDefault(File.Exists);

        if (activeYaml != null)
        {
            var txt = File.ReadAllText(activeYaml, Encoding.UTF8);
            ParseFuzzyPinyinIntoPrefs(txt, prefs);
            prefs.GrammarEnabled = txt.Contains("language: wanxiang-lts-zh-hans", StringComparison.Ordinal);
            prefs.AsciiAutoSpace = txt.Contains(AsciiAutoSpaceProcessor, StringComparison.Ordinal);
            prefs.ArrowsSelectHorizontally = !txt.Contains(LinearArrowsKey + ": false", StringComparison.Ordinal);
            prefs.KeepHighlightOnBack = txt.Contains(KeepHighlightKey + ": true", StringComparison.Ordinal);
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
        foreach (var id in RimeSchemaCatalog.OtherDoublePinyin.Where(RimeSchemaCatalog.Installed))
        {
            var path = RimeSchemaCatalog.CustomFile(id);
            var existing = File.Exists(path) ? File.ReadAllText(path, Encoding.UTF8) : null;
            File.WriteAllText(path, BuildDoublePinyinCustomYaml(prefs, existing), new UTF8Encoding(false));
        }
        SyncShiftIntoSchemas(prefs, Paths.RimeUserDir);
    }

    private const string ShiftKeyPath = "ascii_composer/switch_key/";

    /// <summary>方案自己写了 switch_key（自己导入的虎码、音形方案里常见）</summary>
    private static readonly System.Text.RegularExpressions.Regex OwnSwitchKey = new(
        @"^ascii_composer:[^\n]*\n(?:[ \t]+[^\n]*\n|[ \t]*#[^\n]*\n|[ \t]*\n)*?[ \t]+switch_key:", System.Text.RegularExpressions.RegexOptions.Multiline);

    /// <summary>
    /// 方案自带的 Shift 设定会盖过总设置，「单按 Shift 不切换」对它就不起作用。给这些方案的补丁里也写上同样的选择。
    /// 返回 true 表示有文件改动，需要重新部署。
    /// </summary>
    internal static bool SyncShiftIntoSchemas(RimePreferences prefs, string rimeDir)
    {
        if (!Directory.Exists(rimeDir)) return false;
        var changed = false;
        foreach (var file in Directory.GetFiles(rimeDir, "*.schema.yaml"))
        {
            try
            {
                if (!OwnSwitchKey.IsMatch(File.ReadAllText(file, Encoding.UTF8).Replace("\r\n", "\n") + "\n")) continue;
                var custom = Path.Combine(rimeDir, Path.GetFileName(file).Replace(".schema.yaml", ".custom.yaml"));
                var before = File.Exists(custom) ? File.ReadAllText(custom, Encoding.UTF8) : "";
                var after = WithShift(before, prefs);
                if (after == null || after == before) continue;
                File.WriteAllText(custom, after, new UTF8Encoding(false));
                changed = true;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                // 一个方案写不了不影响其他方案
            }
        }
        return changed;
    }

    /// <summary>在方案补丁里写上两个 Shift 的设定，其余内容不动；认不出 patch: 时返回 null，不乱改</summary>
    internal static string? WithShift(string yaml, RimePreferences prefs)
    {
        var nl = yaml.Contains("\r\n") ? "\r\n" : "\n";
        var text = System.Text.RegularExpressions.Regex.Replace(yaml,
            @"^[ \t]+[""']?" + ShiftKeyPath + @"Shift_[LR][""']?:[^\n]*(?:\n|\z)", "", System.Text.RegularExpressions.RegexOptions.Multiline);
        var lines = $"  {ShiftKeyPath}Shift_L: {(prefs.ShiftLeftSwitch ? prefs.ShiftComposing : "noop")}{nl}" +
                    $"  {ShiftKeyPath}Shift_R: {(prefs.ShiftRightSwitch ? prefs.ShiftComposing : "noop")}{nl}";
        if (string.IsNullOrWhiteSpace(text)) return "patch:" + nl + lines;
        var m = System.Text.RegularExpressions.Regex.Match(text, @"^patch:[ \t]*(?:#[^\r\n]*)?(?:\r?\n|\z)", System.Text.RegularExpressions.RegexOptions.Multiline);
        if (!m.Success) return null;
        // 沿用原来的缩进，不然整个文件会读不出来
        var indent = System.Text.RegularExpressions.Regex.Match(text[(m.Index + m.Length)..], @"^([ \t]+)[^\s#]", System.Text.RegularExpressions.RegexOptions.Multiline);
        if (indent.Success) lines = lines.Replace("  " + ShiftKeyPath, indent.Groups[1].Value + ShiftKeyPath);
        var head = m.Value.EndsWith('\n') ? "" : nl;
        return text.Insert(m.Index + m.Length, head + lines);
    }

    /// <summary>启用或关闭万象语法模型配置（下载完成后自动启用、卸载后自动关闭，避免缺文件时引用悬挂）</summary>
    public static void SetGrammarEnabled(bool enabled)
    {
        var prefs = LoadPreferences();
        prefs.GrammarEnabled = enabled && GrammarModelService.IsLocalModelValid();
        ApplyPreferences(prefs);
    }

    /// <summary>引擎自己读的开关，不是 Rime 原有的</summary>
    private const string ExpandCandidatesKey = "ifboard/expand_candidates";
    private const string LinearArrowsKey = "ifboard/linear_arrows";
    private const string KeepHighlightKey = "ifboard/keep_highlight_on_back";

    private static readonly string[] ShiftStyles = ["commit_code", "commit_text", "clear"];

    /// <summary>
    /// 1.6 关掉 Shift 切换时顺手把 Caps Lock 也写成了 noop，结果开着大写时空格、回车、退格、Esc 全都没反应，
    /// 字母卡在候选窗里。升级后改回正常的处理：大写直接上屏，关掉大写回到中文。只动 Ifboard 自己生成的文件
    /// </summary>
    internal static string FixCapsLock(string yaml) =>
        !yaml.StartsWith("# Generated by Ifboard", StringComparison.Ordinal) ? yaml
        : System.Text.RegularExpressions.Regex.Replace(yaml, @"^([ \t]+(?:ascii_composer/switch_key/)?Caps_Lock:[ \t]*)noop\b", "$1clear",
            System.Text.RegularExpressions.RegexOptions.Multiline);

    /// <summary>读「单按 Shift」的设置；旧版写成整段 ascii_composer，也认得。没写过就是雾凇默认的左 Shift</summary>
    internal static void ReadShiftSwitch(string text, RimePreferences prefs)
    {
        string? Read(string key)
        {
            var m = System.Text.RegularExpressions.Regex.Match(text, $@"(?:^|/|\s){key}:\s*[""']?([a-z_]+)",
                System.Text.RegularExpressions.RegexOptions.Multiline);
            return m.Success ? m.Groups[1].Value : null;
        }
        var left = Read("Shift_L");
        var right = Read("Shift_R");
        if (left != null) prefs.ShiftLeftSwitch = left != "noop";
        if (right != null) prefs.ShiftRightSwitch = right != "noop";
        prefs.ShiftComposing = new[] { left, right }.FirstOrDefault(s => ShiftStyles.Contains(s)) ?? "commit_code";
    }

    internal static void ReadHotkeys(string text, RimePreferences prefs)
    {
        prefs.ForgetKey = ReadKey(text, "send: Control+Delete");
        prefs.AsciiModeKey = ReadKey(text, "toggle: ascii_mode");
        prefs.AsciiPunctKey = ReadKey(text, "toggle: ascii_punct");
        prefs.TraditionalKey = ReadKey(text, "toggle: traditionalization");
        prefs.FullShapeKey = ReadKey(text, "toggle: full_shape");
        prefs.EmojiKey = ReadKey(text, "toggle: emoji");
        var menu = System.Text.RegularExpressions.Regex.Match(text, @"^\s*switcher/hotkeys:\s*\[([^\]]*)\]",
            System.Text.RegularExpressions.RegexOptions.Multiline);
        if (menu.Success) prefs.MenuKey = Chord.FromRime(menu.Groups[1].Value.Split(',')[0])?.ToString() ?? "";
    }

    /// <summary>从 key_binder 的规则里读回一个快捷键；没有这一条就是没设。Ctrl+Space 是固定的，不算自己设的</summary>
    private static string ReadKey(string text, string action)
    {
        foreach (System.Text.RegularExpressions.Match m in System.Text.RegularExpressions.Regex.Matches(
                     text, @"accept: ([^,\s]+), " + System.Text.RegularExpressions.Regex.Escape(action) + @"\b"))
            if (m.Groups[1].Value != "Control+space" && Chord.FromRime(m.Groups[1].Value) is { } chord)
                return chord.ToString();
        return "";
    }

    private static void AppendKey(StringBuilder sb, string key, string when, string action)
    {
        if (Chord.Parse(key) is not { } chord) return;
        foreach (var name in chord.RimeNames())
            sb.AppendLine($"    - {{ when: {when}, accept: {name}, {action} }}");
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

    private static void AppendSelectAllPatch(
        StringBuilder sb,
        RimePreferences prefs,
        string schemaId,
        IReadOnlyList<string>? extraFilters = null,
        IReadOnlyList<string>? extraPacks = null)
    {
        sb.AppendLine("  # 打拼音时 Ctrl+A 全选拼音，退格一次删光");
        sb.AppendLine(SelectAllLua.PatchLine);
        sb.AppendLine("  # 自学习新词（英文模式下打的词也学、含数字词条补全不被选字打断）+ 个人补全词条");
        sb.AppendLine(LearnLua.ProcessorPatchLine);
        sb.AppendLine(LearnLua.SegmentorPatchLine);
        if (extraFilters is { Count: > 0 })
            sb.AppendLine("  engine/filters/+: [ " + string.Join(", ", new[] { LearnLua.Filter, SelectAllLua.Filter }.Concat(extraFilters)) + " ]");
        else
            sb.AppendLine(CombinedFilterPatchLine);
        sb.AppendLine("  # 自己导入的词库，和其中自带编码的字词");
        if (extraPacks is { Count: > 0 })
            sb.AppendLine("  translator/packs/+: [ " + string.Join(", ", new[] { UserDictService.Pack }.Concat(extraPacks)) + " ]");
        else
            sb.AppendLine(UserDictService.PackPatchLine);
        sb.AppendLine(UserDictService.CodesPatchLine(schemaId));
        sb.AppendLine(FuzzyLua.PatchLine);
        sb.AppendLine($"  {FuzzyLua.PreferOriginalKey}: {(prefs.FuzzyPreferOriginal ? "true" : "false")}");
        sb.AppendLine("  # 候选栏：方向键左右选词；退格改选时高亮是否停在原来的词上");
        sb.AppendLine($"  {LinearArrowsKey}: {(prefs.ArrowsSelectHorizontally ? "true" : "false")}");
        sb.AppendLine($"  {KeepHighlightKey}: {(prefs.KeepHighlightOnBack ? "true" : "false")}");
    }

    /// <summary>engine/filters/+ 只能有一行：自学习过滤器排在前面，全选拼音的显示过滤器也能作用到补全候选上</summary>
    private const string CombinedFilterPatchLine =
        "  engine/filters/+: [ " + LearnLua.Filter + ", " + SelectAllLua.Filter + " ]";

    /// <summary>写出自学习的 Lua（过滤器 + 英文模式/数字前缀处理器 + 数字前缀分段器）和个人补全词条占位文件</summary>
    private static void WriteLearnLua()
    {
        var dir = Path.Combine(Paths.RimeUserDir, "lua");
        Directory.CreateDirectory(dir);
        File.WriteAllText(Path.Combine(dir, LearnLua.FileName), LearnLua.Source, new UTF8Encoding(false));
        File.WriteAllText(Path.Combine(dir, LearnLua.ProcessorFileName), LearnLua.ProcessorSource, new UTF8Encoding(false));
        File.WriteAllText(Path.Combine(dir, LearnLua.RankFileName), LearnLua.RankSource, new UTF8Encoding(false));
        File.WriteAllText(Path.Combine(dir, LearnLua.SegmentorFileName), LearnLua.SegmentorSource.Replace("\r\n", "\n"), new UTF8Encoding(false));
        File.WriteAllText(Path.Combine(dir, UserDictService.CodesLuaName), UserDictService.CodesLuaSource, new UTF8Encoding(false));
        File.WriteAllText(Path.Combine(dir, FuzzyLua.FileName), FuzzyLua.Source, new UTF8Encoding(false));
        File.WriteAllText(Path.Combine(dir, ContextLua.FileName), ContextLua.Source, new UTF8Encoding(false));
        LearnLua.EnsureCompletionsPlaceholder();
    }

    private static bool FileDiffers(string path, string content) =>
        !File.Exists(path) || File.ReadAllText(path, Encoding.UTF8).Replace("\r\n", "\n") != content;

    /// <summary>
    /// 官方注音方案打简体时，会在每个词后面再写一遍繁体（「这个〔這個〕」），只留一种。返回有没有改
    /// </summary>
    internal static bool QuietBopomofo(string rimeDir)
    {
        var path = Path.Combine(rimeDir, "bopomofo.schema.yaml");
        if (!File.Exists(path)) return false;
        var text = File.ReadAllText(path, Encoding.UTF8);
        var quiet = System.Text.RegularExpressions.Regex.Replace(
            text, @"(\nzh_hans:\r?\n(?:  .*\n)*?  tips: )all(?=\r?\n)", "$1none");
        if (quiet == text) return false;
        File.WriteAllText(path, quiet, new UTF8Encoding(false));
        return true;
    }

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
            FileDiffers(Path.Combine(luaDir, LearnLua.ProcessorFileName), LearnLua.ProcessorSource) ||
            FileDiffers(Path.Combine(luaDir, LearnLua.RankFileName), LearnLua.RankSource) ||
            FileDiffers(Path.Combine(luaDir, UserDictService.CodesLuaName), UserDictService.CodesLuaSource) ||
            FileDiffers(Path.Combine(luaDir, FuzzyLua.FileName), FuzzyLua.Source) ||
            FileDiffers(Path.Combine(luaDir, ContextLua.FileName), ContextLua.Source) ||
            FileDiffers(Path.Combine(luaDir, LearnLua.SegmentorFileName), LearnLua.SegmentorSource.Replace("\r\n", "\n")))
        {
            WriteLearnLua();
            luaChanged = true;
        }
        LearnLua.EnsureCompletionsPlaceholder();
        if (QuietBopomofo(Paths.RimeUserDir)) luaChanged = true;
        // 英文模式自动空格的脚本也要和自学习配合（吞掉的字母要告诉它）：已经装了的就更新
        var autoSpacePath = Path.Combine(luaDir, "ifb_ascii_autospace.lua");
        if (File.Exists(autoSpacePath) && FileDiffers(autoSpacePath, AsciiAutoSpaceLua.Source.Replace("\r\n", "\n")))
        {
            WriteAsciiAutoSpaceLua();
            luaChanged = true;
        }

        var patched = false;
        foreach (var yaml in new[] { Paths.RimeIceCustomYaml, Paths.FlypyCustomYaml }
                     .Concat(RimeSchemaCatalog.OtherDoublePinyin.Select(RimeSchemaCatalog.CustomFile)))
        {
            if (!File.Exists(yaml)) continue;
            var txt = File.ReadAllText(yaml, Encoding.UTF8);
            if (txt.Contains(SelectAllLua.Processor, StringComparison.Ordinal) &&
                txt.Contains(SelectAllLua.Filter, StringComparison.Ordinal) &&
                txt.Contains(LearnLua.Processor, StringComparison.Ordinal) &&
                txt.Contains(LearnLua.Segmentor, StringComparison.Ordinal) &&
                txt.Contains(LinearArrowsKey, StringComparison.Ordinal) &&
                txt.Contains(UserDictService.CodesFilter, StringComparison.Ordinal) &&
                txt.Contains(FuzzyLua.Filter, StringComparison.Ordinal) &&
                txt.Contains(LearnLua.Filter, StringComparison.Ordinal)) continue;
            var m = System.Text.RegularExpressions.Regex.Match(txt, @"^patch:[ \t]*\r?\n", System.Text.RegularExpressions.RegexOptions.Multiline);
            if (!m.Success) continue;
            var nl = txt.Contains("\r\n") ? "\r\n" : "\n";
            var add = "";
            if (!txt.Contains(SelectAllLua.Processor, StringComparison.Ordinal))
                add += "  # 打拼音时 Ctrl+A 全选拼音，退格一次删光" + nl + SelectAllLua.PatchLine + nl;
            if (!txt.Contains(LearnLua.Processor, StringComparison.Ordinal))
                add += "  # 自学习新词（英文模式下打的词也学、含数字词条补全不被选字打断）+ 个人补全词条" + nl + LearnLua.ProcessorPatchLine + nl;
            if (!txt.Contains(LearnLua.Segmentor, StringComparison.Ordinal))
                add += LearnLua.SegmentorPatchLine + nl;
            // 1.6 之前的配置没有这一行：升级后用新的默认方式（左右选词）
            if (!txt.Contains(LinearArrowsKey, StringComparison.Ordinal))
                add += "  " + LinearArrowsKey + ": true" + nl;
            if (!txt.Contains(FuzzyLua.Filter, StringComparison.Ordinal))
            {
                txt = FuzzyLua.ShiftCodes(txt);
                add += FuzzyLua.PatchLine.Replace("\n", nl) + nl;
            }
            if (!txt.Contains(UserDictService.CodesFilter, StringComparison.Ordinal))
                add += "  # 自己导入的词库，和其中自带编码的字词" + nl + UserDictService.PackPatchLine + nl +
                       UserDictService.CodesPatchLine(Path.GetFileName(yaml).Replace(".custom.yaml", "")) + nl;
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
        if (File.Exists(Paths.DefaultCustomYaml))
        {
            var old = File.ReadAllText(Paths.DefaultCustomYaml, Encoding.UTF8);
            var fixedText = FixCapsLock(old);
            if (fixedText != old)
            {
                File.WriteAllText(Paths.DefaultCustomYaml, fixedText, new UTF8Encoding(false));
                patched = true;
            }
        }
        // 新导入的方案、同步下来的设置，都让 Shift 跟总设置一致
        if (File.Exists(Paths.DefaultCustomYaml)) patched |= SyncShiftIntoSchemas(LoadPreferences(), Paths.RimeUserDir);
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

    /// <summary>「再留一套」留的是哪个方案</summary>
    internal static string SecondarySchema(string primary) =>
        primary == RimeSchemaCatalog.RimeIce ? RimeSchemaCatalog.Flypy : RimeSchemaCatalog.RimeIce;

    /// <summary>将 schema_list 同步到 RimePreferences：完整保留用户手选的所有附加方案，不再丢弃已知目录内的方案</summary>
    internal static void ApplySchemaListToPrefs(IReadOnlyList<string> schemas, RimePreferences prefs)
    {
        if (schemas.Count == 0) return;
        prefs.PrimarySchema = schemas[0];
        var secondary = SecondarySchema(schemas[0]);
        prefs.KeepBothSchemas = schemas.Contains(secondary, StringComparer.Ordinal);
        prefs.ExtraSchemas = schemas.Skip(1)
            .Distinct(StringComparer.Ordinal)
            .Where(s => !string.Equals(s, schemas[0], StringComparison.Ordinal) &&
                        !string.Equals(s, secondary, StringComparison.Ordinal))
            .ToList();
    }

    private static readonly System.Text.RegularExpressions.Regex SchemaListHeadRegex =
        new(@"^(\s*)[""']?schema_list[""']?:\s*(#.*)?$", System.Text.RegularExpressions.RegexOptions.CultureInvariant);

    private static readonly System.Text.RegularExpressions.Regex SchemaListItemRegex =
        new(@"^\s*-\s*\{?\s*schema:\s*([^\s#},]+)", System.Text.RegularExpressions.RegexOptions.CultureInvariant);

    private static readonly System.Text.RegularExpressions.Regex PatchHeadRegex =
        new(@"^patch:\s*(#.*)?$", System.Text.RegularExpressions.RegexOptions.CultureInvariant);

    private static (int Start, int End)? FindSchemaListRange(List<string> lines)
    {
        var head = lines.FindIndex(l => SchemaListHeadRegex.IsMatch(l));
        if (head < 0) return null;
        var indent = SchemaListHeadRegex.Match(lines[head]).Groups[1].Value.Length;
        var last = head;
        for (var i = head + 1; i < lines.Count; i++)
        {
            var line = lines[i];
            var t = line.Trim();
            if (t.Length == 0 || t[0] == '#') continue;
            var ind = line.Length - line.TrimStart().Length;
            if (ind > indent || (ind == indent && t[0] == '-'))
                last = i;
            else
                break;
        }
        return (head, last);
    }

    /// <summary>读出 YAML 中的 schema_list；没有这一段时返回 null</summary>
    internal static List<string>? ParseSchemaList(string text)
    {
        if (string.IsNullOrWhiteSpace(text)) return null;
        var lines = text.TrimStart('\uFEFF').Replace("\r\n", "\n").Split('\n').ToList();
        var range = FindSchemaListRange(lines);
        if (range == null) return null;
        var list = new List<string>();
        var seen = new HashSet<string>(StringComparer.Ordinal);
        for (var i = range.Value.Start + 1; i <= range.Value.End; i++)
        {
            var m = SchemaListItemRegex.Match(lines[i]);
            if (!m.Success) continue;
            var id = m.Groups[1].Value.Trim('"', '\'');
            if (!string.IsNullOrEmpty(id) && seen.Add(id))
                list.Add(id);
        }
        return list;
    }

    /// <summary>
    /// 只替换 default.custom.yaml 中的 schema_list，其他设置与注释原样保留。
    /// 遇到 schema_list/+、schema_list/@0、单行列表或无法识别的写法返回 null，避免弄坏用户自定义配置。
    /// </summary>
    internal static string? WithSchemaList(string text, IReadOnlyList<string> ids)
    {
        var clean = ids.Where(s => !string.IsNullOrWhiteSpace(s)).Distinct(StringComparer.Ordinal).ToList();
        if (clean.Count == 0) return null;

        if (string.IsNullOrWhiteSpace(text))
        {
            var sb = new StringBuilder();
            sb.Append("patch:\n  schema_list:\n");
            foreach (var id in clean)
                sb.Append("    - schema: ").Append(id).Append('\n');
            return sb.ToString();
        }

        var nl = text.Contains("\r\n", StringComparison.Ordinal) ? "\r\n" : "\n";
        var lines = text.TrimStart('\uFEFF').Replace("\r\n", "\n").Split('\n').ToList();
        if (lines.Any(l =>
            {
                var t = l.TrimStart();
                return !t.StartsWith('#') && l.Contains("schema_list", StringComparison.Ordinal) && !SchemaListHeadRegex.IsMatch(l);
            }))
        {
            return null;
        }

        var range = FindSchemaListRange(lines);
        if (range != null)
        {
            var indent = SchemaListHeadRegex.Match(lines[range.Value.Start]).Groups[1].Value;
            if (indent.Length == 0) return null;
            lines.RemoveRange(range.Value.Start, range.Value.End - range.Value.Start + 1);
            var replacement = new List<string>(clean.Count + 1) { $"{indent}schema_list:" };
            foreach (var id in clean)
                replacement.Add($"{indent}  - schema: {id}");
            lines.InsertRange(range.Value.Start, replacement);
            return string.Join(nl, lines);
        }

        var patch = lines.FindIndex(l => PatchHeadRegex.IsMatch(l));
        if (patch < 0) return null;
        var itemIndent = "  ";
        for (var i = patch + 1; i < lines.Count; i++)
        {
            var l = lines[i];
            if (string.IsNullOrWhiteSpace(l) || l.TrimStart().StartsWith('#')) continue;
            var spaces = new string(l.TakeWhile(c => c == ' ').ToArray());
            if (spaces.Length > 0) itemIndent = spaces;
            break;
        }
        var block = new List<string>(clean.Count + 1) { $"{itemIndent}schema_list:" };
        foreach (var id in clean)
            block.Add($"{itemIndent}  - schema: {id}");
        lines.InsertRange(patch + 1, block);
        return string.Join(nl, lines);
    }

    /// <summary>依次从 default.custom.yaml、default.yaml、引擎共享目录 default.yaml 读取已启用方案列表</summary>
    public static List<string> LoadEnabledSchemas(string? rimeDir = null, string? sharedDir = null)
    {
        var userDir = rimeDir ?? Paths.RimeUserDir;
        static List<string>? TryRead(string path) =>
            File.Exists(path) ? ParseSchemaList(File.ReadAllText(path, Encoding.UTF8)) : null;

        var fromCustom = TryRead(Path.Combine(userDir, "default.custom.yaml"));
        if (fromCustom != null) return fromCustom;

        var fromUserDefault = TryRead(Path.Combine(userDir, "default.yaml"));
        if (fromUserDefault != null) return fromUserDefault;

        var engineData = sharedDir ?? (Paths.FindEngineDir() is { } eng ? Path.Combine(eng, "data") : null);
        if (!string.IsNullOrWhiteSpace(engineData))
        {
            var fromShared = TryRead(Path.Combine(engineData, "default.yaml"));
            if (fromShared != null) return fromShared;
        }
        return [];
    }

    /// <summary>仅更新 default.custom.yaml 的 schema_list（不改无关设置）；遇到无法识别的自定义写法返回 false</summary>
    public static bool SaveEnabledSchemas(IReadOnlyList<string> ids, string? rimeDir = null)
    {
        if (ids == null || ids.Count == 0)
            throw new ArgumentException("启用方案列表不能为空。", nameof(ids));

        var userDir = rimeDir ?? Paths.RimeUserDir;
        var path = Path.Combine(userDir, "default.custom.yaml");
        var existing = File.Exists(path) ? File.ReadAllText(path, Encoding.UTF8) : "";
        var updated = WithSchemaList(existing, ids);
        if (updated == null) return false;
        SafeFileReplacer.WriteTextAtomically(path, updated);
        return true;
    }

    /// <summary>写进 schema_list 的方案，第一个是默认方案</summary>
    internal static List<string> SchemaList(RimePreferences prefs)
    {
        var ids = new List<string> { prefs.PrimarySchema };
        if (prefs.KeepBothSchemas) ids.Add(SecondarySchema(prefs.PrimarySchema));
        ids.AddRange(prefs.ExtraSchemas);
        return ids.Distinct().ToList();
    }

    private static void WriteDefaultCustomYaml(RimePreferences prefs) =>
        File.WriteAllText(Paths.DefaultCustomYaml, BuildDefaultCustomYaml(prefs), new UTF8Encoding(false));

    internal static string BuildDefaultCustomYaml(RimePreferences prefs)
    {
        var sb = new StringBuilder();
        sb.AppendLine("# Generated by Ifboard Desktop");
        sb.AppendLine("patch:");
        sb.AppendLine("  schema_list:");
        foreach (var id in SchemaList(prefs))
            sb.AppendLine($"    - schema: {id}");
        sb.AppendLine();
        sb.AppendLine($"  menu/page_size: {Math.Clamp(prefs.PageSize, 5, 9)}");
        sb.AppendLine();

        sb.AppendLine("  # 横排候选按 ↓：展开后面几页，还是翻页");
        sb.AppendLine($"  {ExpandCandidatesKey}: {(prefs.ExpandCandidates ? "true" : "false")}");
        sb.AppendLine();

        sb.AppendLine("  # 单按 Shift 切换中英文：noop = 不切换");
        sb.AppendLine($"  ascii_composer/switch_key/Shift_L: {(prefs.ShiftLeftSwitch ? prefs.ShiftComposing : "noop")}");
        sb.AppendLine($"  ascii_composer/switch_key/Shift_R: {(prefs.ShiftRightSwitch ? prefs.ShiftComposing : "noop")}");
        sb.AppendLine();

        if (prefs.MenuKey != "F4")
        {
            sb.AppendLine("  # 方案选单换了快捷键，F4 和 Ctrl+` 不再使用");
            sb.AppendLine($"  switcher/hotkeys: [ {string.Join(", ", Chord.Parse(prefs.MenuKey)?.RimeNames() ?? [])} ]");
            sb.AppendLine();
        }

        const string bindings = "  key_binder/bindings/+:";
        sb.AppendLine(bindings);
        sb.AppendLine("    - { when: always, accept: Control+space, toggle: ascii_mode }");
        AppendKey(sb, prefs.AsciiModeKey, "always", "toggle: ascii_mode");
        AppendKey(sb, prefs.TraditionalKey, "always", "toggle: traditionalization");
        AppendKey(sb, prefs.AsciiPunctKey, "always", "toggle: ascii_punct");
        AppendKey(sb, prefs.FullShapeKey, "always", "toggle: full_shape");
        AppendKey(sb, prefs.EmojiKey, "always", "toggle: emoji");
        if (prefs.TabPageFlip)
        {
            sb.AppendLine("    - { when: has_menu, accept: Tab, send: Page_Down }");
            sb.AppendLine("    - { when: has_menu, accept: Shift+Tab, send: Page_Up }");
        }
        else
        {
            // 雾凇的 default.yaml 里 Tab 也固定翻页，同样要写一条原样送回才关得掉
            sb.AppendLine("    - { when: has_menu, accept: Tab, send: Tab }");
            sb.AppendLine("    - { when: has_menu, accept: Shift+Tab, send: Shift+Tab }");
        }
        if (prefs.CommaPeriodPageFlip)
        {
            sb.AppendLine("    - { when: paging, accept: comma, send: Page_Up }");
            sb.AppendLine("    - { when: has_menu, accept: period, send: Page_Down }");
        }
        if (!prefs.MinusEqualPageFlip)
        {
            // 雾凇的 default.yaml 里 - = 固定翻页：后写的规则优先，原样送回就等于取消
            sb.AppendLine("    - { when: has_menu, accept: minus, send: minus }");
            sb.AppendLine("    - { when: has_menu, accept: equal, send: equal }");
        }
        if (prefs.BracketPageFlip)
        {
            sb.AppendLine("    - { when: has_menu, accept: bracketleft, send: Page_Up }");
            sb.AppendLine("    - { when: has_menu, accept: bracketright, send: Page_Down }");
        }
        if (prefs.SemicolonQuoteSelect)
        {
            sb.AppendLine("    - { when: has_menu, accept: semicolon, send: 2 }");
            sb.AppendLine("    - { when: has_menu, accept: apostrophe, send: 3 }");
        }
        AppendKey(sb, prefs.ForgetKey, "has_menu", "send: Control+Delete");
        if (prefs.BracketPageFlip)
        {
            sb.AppendLine("  # [ ] 用来翻页，就不再取词的首字、末字");
            sb.AppendLine("  key_binder/select_first_character: \"none\"");
            sb.AppendLine("  key_binder/select_last_character: \"none\"");
        }
        return sb.ToString();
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

    // ---------------------------------------------------------------- 模糊音（11 组，与安卓 RimeFuzzy.kt 双向互通）

    private const string RuleZcsToFlat = "derive/^([zcs])h/$1/";
    // 只有 g k h zh ch sh 才既有 uan 又有 uang；不限定的话小鹤里 juan 会占用 jiang 的编码
    private const string RuleUangToUan = "derive/^([gkhzcs]h?)uang$/$1uan/";
    private const string RuleUanToUang = "derive/^([gkhzcs]h?)uan$/$1uang/";
    private const string RuleZcsToRetro = "derive/^([zcs])([^h])/$1h$2/";

    private static readonly HashSet<string> ManagedFuzzyRules = new(StringComparer.Ordinal)
    {
        RuleZcsToFlat,
        RuleZcsToRetro,
        "derive/^zh/z/",
        "derive/^z([^h])/zh$1/",
        "derive/^ch/c/",
        "derive/^c([^h])/ch$1/",
        "derive/^sh/s/",
        "derive/^s([^h])/sh$1/",
        "derive/^l/n/",
        "derive/^n/l/",
        "derive/^f/h/",
        "derive/^h/f/",
        "derive/^l/r/",
        "derive/^r/l/",
        "derive/(^|[^iu])ang$/$1an/",
        "derive/(^|[^iu])an$/$1ang/",
        "derive/ang$/an/",
        "derive/an$/ang/",
        "derive/eng$/en/",
        "derive/en$/eng/",
        "derive/ing$/in/",
        "derive/in$/ing/",
        "derive/iang$/ian/",
        "derive/ian$/iang/",
        RuleUangToUan,
        RuleUanToUang,
        "derive/uang$/uan/",
        "derive/uan$/uang/"
    };

    internal static bool IsManagedFuzzyRule(string ruleExpr) =>
        ManagedFuzzyRules.Contains(NormalizeFuzzyRule(ruleExpr));

    /// <summary>
    /// 按选中的模糊音组生成 Rime derive 规则（与安卓 RimeFuzzy.kt 完全一致）：
    /// z/zh、c/ch、s/sh 全开时输出合并形式以兼容旧版；an/ang 使用 (^|[^iu]) 避免串扰 ian/iang、uan/uang。
    /// </summary>
    internal static List<string> BuildFuzzyRules(RimePreferences prefs)
    {
        var rules = new List<string>();
        if (prefs.FuzzyZZh && prefs.FuzzyCCh && prefs.FuzzySSh)
        {
            rules.Add(RuleZcsToFlat);
            rules.Add(RuleZcsToRetro);
        }
        else
        {
            if (prefs.FuzzyZZh) { rules.Add("derive/^zh/z/"); rules.Add("derive/^z([^h])/zh$1/"); }
            if (prefs.FuzzyCCh) { rules.Add("derive/^ch/c/"); rules.Add("derive/^c([^h])/ch$1/"); }
            if (prefs.FuzzySSh) { rules.Add("derive/^sh/s/"); rules.Add("derive/^s([^h])/sh$1/"); }
        }
        if (prefs.FuzzyNL) { rules.Add("derive/^l/n/"); rules.Add("derive/^n/l/"); }
        if (prefs.FuzzyFH) { rules.Add("derive/^f/h/"); rules.Add("derive/^h/f/"); }
        if (prefs.FuzzyRL) { rules.Add("derive/^l/r/"); rules.Add("derive/^r/l/"); }
        if (prefs.FuzzyAnAng) { rules.Add("derive/(^|[^iu])ang$/$1an/"); rules.Add("derive/(^|[^iu])an$/$1ang/"); }
        if (prefs.FuzzyEnEng) { rules.Add("derive/eng$/en/"); rules.Add("derive/en$/eng/"); }
        if (prefs.FuzzyInIng) { rules.Add("derive/ing$/in/"); rules.Add("derive/in$/ing/"); }
        if (prefs.FuzzyIanIang) { rules.Add("derive/iang$/ian/"); rules.Add("derive/ian$/iang/"); }
        if (prefs.FuzzyUanUang) { rules.Add(RuleUangToUan); rules.Add(RuleUanToUang); }
        return rules;
    }

    /// <summary>
    /// 从 *.custom.yaml 解析 11 组模糊音与原音优先开关（忽略注释行，兼容旧版三合一平翘舌规则与经典 an/ang 规则）。
    /// </summary>
    internal static void ParseFuzzyPinyinIntoPrefs(string yamlText, RimePreferences prefs)
    {
        prefs.FuzzyZZh = false;
        prefs.FuzzyCCh = false;
        prefs.FuzzySSh = false;
        prefs.FuzzyNL = false;
        prefs.FuzzyFH = false;
        prefs.FuzzyRL = false;
        prefs.FuzzyAnAng = false;
        prefs.FuzzyEnEng = false;
        prefs.FuzzyInIng = false;
        prefs.FuzzyIanIang = false;
        prefs.FuzzyUanUang = false;
        prefs.FuzzyPreferOriginal = false;

        if (string.IsNullOrWhiteSpace(yamlText)) return;

        var found = new HashSet<string>(StringComparer.Ordinal);
        var beforeRe = new System.Text.RegularExpressions.Regex(@"^\s*[""']?speller/algebra/@before\s+\d+[""']?:\s*(.+?)\s*$");
        var headRe = new System.Text.RegularExpressions.Regex(@"^(\s*)[""']?speller/algebra(?:/\+)?[""']?:\s*(#.*)?$");
        var itemRe = new System.Text.RegularExpressions.Regex(@"^\s*-\s+(.+?)\s*$");

        var lines = yamlText.TrimStart('\uFEFF').Replace("\r\n", "\n").Split('\n');
        for (var i = 0; i < lines.Length; i++)
        {
            var line = lines[i];
            var trimmed = line.TrimStart();
            if (trimmed.Length == 0 || trimmed[0] == '#') continue;

            var bm = beforeRe.Match(line);
            if (bm.Success)
            {
                found.Add(NormalizeFuzzyRule(bm.Groups[1].Value));
                continue;
            }

            var hm = headRe.Match(line);
            if (hm.Success)
            {
                var baseIndent = hm.Groups[1].Value.Length;
                for (var j = i + 1; j < lines.Length; j++)
                {
                    var cur = lines[j];
                    var t = cur.Trim();
                    if (t.Length == 0 || t[0] == '#') continue;
                    var ind = cur.Length - cur.TrimStart().Length;
                    if (ind > baseIndent || (ind == baseIndent && t[0] == '-'))
                    {
                        var im = itemRe.Match(cur);
                        if (im.Success) found.Add(NormalizeFuzzyRule(im.Groups[1].Value));
                        i = j;
                    }
                    else
                    {
                        break;
                    }
                }
            }
        }

        if (found.Contains(RuleZcsToFlat) || found.Contains(RuleZcsToRetro))
        {
            prefs.FuzzyZZh = true;
            prefs.FuzzyCCh = true;
            prefs.FuzzySSh = true;
        }
        if (found.Contains("derive/^zh/z/") || found.Contains("derive/^z([^h])/zh$1/")) prefs.FuzzyZZh = true;
        if (found.Contains("derive/^ch/c/") || found.Contains("derive/^c([^h])/ch$1/")) prefs.FuzzyCCh = true;
        if (found.Contains("derive/^sh/s/") || found.Contains("derive/^s([^h])/sh$1/")) prefs.FuzzySSh = true;
        if (found.Contains("derive/^l/n/") || found.Contains("derive/^n/l/")) prefs.FuzzyNL = true;
        if (found.Contains("derive/^f/h/") || found.Contains("derive/^h/f/")) prefs.FuzzyFH = true;
        if (found.Contains("derive/^l/r/") || found.Contains("derive/^r/l/")) prefs.FuzzyRL = true;
        if (found.Contains("derive/(^|[^iu])ang$/$1an/") || found.Contains("derive/(^|[^iu])an$/$1ang/") ||
            found.Contains("derive/ang$/an/") || found.Contains("derive/an$/ang/"))
            prefs.FuzzyAnAng = true;
        if (found.Contains("derive/eng$/en/") || found.Contains("derive/en$/eng/")) prefs.FuzzyEnEng = true;
        if (found.Contains("derive/ing$/in/") || found.Contains("derive/in$/ing/")) prefs.FuzzyInIng = true;
        if (found.Contains("derive/iang$/ian/") || found.Contains("derive/ian$/iang/")) prefs.FuzzyIanIang = true;
        if (found.Contains(RuleUangToUan) || found.Contains(RuleUanToUang) ||
            found.Contains("derive/uang$/uan/") || found.Contains("derive/uan$/uang/")) prefs.FuzzyUanUang = true;

        prefs.FuzzyPreferOriginal = ParseFuzzyPreferOriginal(yamlText);
    }

    /// <summary>
    /// 解析 ifb_fuzzy/prefer_original 开关（支持平铺键与嵌套块写法，忽略注释行；未显式写为 true 时默认关闭）。
    /// </summary>
    internal static bool ParseFuzzyPreferOriginal(string yamlText)
    {
        if (string.IsNullOrWhiteSpace(yamlText)) return false;

        var flatRe = new System.Text.RegularExpressions.Regex(
            @"^\s*[""']?ifb_fuzzy/prefer_original[""']?:\s*(.+?)\s*$");
        var blockHeadRe = new System.Text.RegularExpressions.Regex(
            @"^(\s*)[""']?ifb_fuzzy[""']?:\s*(#.*)?$");
        var nestedKeyRe = new System.Text.RegularExpressions.Regex(
            @"^(\s*)[""']?prefer_original[""']?:\s*(.+?)\s*$");

        var lines = yamlText.TrimStart('\uFEFF').Replace("\r\n", "\n").Split('\n');
        var preferOriginal = false;
        for (var i = 0; i < lines.Length; i++)
        {
            var line = lines[i];
            var trimmed = line.TrimStart();
            if (trimmed.Length == 0 || trimmed[0] == '#') continue;

            var fm = flatRe.Match(line);
            if (fm.Success)
            {
                preferOriginal = string.Equals(NormalizeFuzzyRule(fm.Groups[1].Value), "true", StringComparison.OrdinalIgnoreCase);
                continue;
            }

            var bm = blockHeadRe.Match(line);
            if (bm.Success)
            {
                var baseIndent = bm.Groups[1].Value.Length;
                int? childIndent = null;
                for (var j = i + 1; j < lines.Length; j++)
                {
                    var cur = lines[j];
                    var t = cur.Trim();
                    if (t.Length == 0 || t[0] == '#') continue;
                    var ind = cur.Length - cur.TrimStart().Length;
                    if (ind <= baseIndent) break;
                    childIndent ??= ind;
                    if (ind == childIndent)
                    {
                        var nm = nestedKeyRe.Match(cur);
                        if (nm.Success)
                            preferOriginal = string.Equals(NormalizeFuzzyRule(nm.Groups[2].Value), "true", StringComparison.OrdinalIgnoreCase);
                    }
                    i = j;
                }
            }
        }
        return preferOriginal;
    }

    private static string StripInlineComment(string raw)
    {
        var s = raw.Trim();
        var inSingle = false;
        var inDouble = false;
        for (var i = 0; i < s.Length; i++)
        {
            var ch = s[i];
            if (ch == '\'' && !inDouble) inSingle = !inSingle;
            else if (ch == '"' && !inSingle) inDouble = !inDouble;
            else if (ch == '#' && !inSingle && !inDouble && (i == 0 || char.IsWhiteSpace(s[i - 1])))
                return s[..i].Trim();
        }
        return s;
    }

    private static string NormalizeFuzzyRule(string raw)
    {
        var s = StripInlineComment(raw);
        if (s.Length >= 2 && ((s[0] == '"' && s[^1] == '"') || (s[0] == '\'' && s[^1] == '\'')))
            s = s[1..^1].Trim();
        return s;
    }

    private enum SchemaPatchKind { RimeIce, Flypy, OtherDoublePinyin }

    private sealed class PreservedPatchData
    {
        public List<string> ExtraFilters { get; } = [];
        public List<string> ExtraPacks { get; } = [];
        public List<string> ExtraAlgebraRules { get; } = [];
        public List<List<string>> ExtraEntries { get; } = [];
    }

    private static readonly string[] FlypyBuiltinAlgebraRules =
    [
        "derive/^([jqxy])u$/$1v/",
        "derive/^([aoe])([ioun])$/$1$1$2/",
        "xform/^([aoe])(ng)?$/$1$1$2/",
        "xform/iu$/Ⓠ/",
        "xform/(.)ei$/$1Ⓦ/",
        "xform/uan$/Ⓡ/",
        "xform/[uv]e$/Ⓣ/",
        "xform/un$/Ⓨ/",
        "xform/^sh/Ⓤ/",
        "xform/^ch/Ⓘ/",
        "xform/^zh/Ⓥ/",
        "xform/uo$/Ⓞ/",
        "xform/ie$/Ⓟ/",
        "xform/(.)i?ong$/$1Ⓢ/",
        "xform/ing$|uai$/Ⓚ/",
        "xform/(.)ai$/$1Ⓓ/",
        "xform/(.)en$/$1Ⓕ/",
        "xform/(.)eng$/$1Ⓖ/",
        "xform/[iu]ang$/Ⓛ/",
        "xform/(.)ang$/$1Ⓗ/",
        "xform/ian$/Ⓜ/",
        "xform/(.)an$/$1Ⓙ/",
        "xform/(.)ou$/$1Ⓩ/",
        "xform/[iu]a$/Ⓧ/",
        "xform/iao$/Ⓝ/",
        "xform/(.)ao$/$1Ⓒ/",
        "xform/ui$/Ⓥ/",
        "xform/in$/Ⓑ/",
        "xlit/ⓆⓌⓇⓉⓎⓊⒾⓄⓅⓈⒹⒻⒼⒽⒿⓀⓁⓏⓍⒸⓋⒷⓃⓂ/qwrtyuiopsdfghjklzxcvbnm/"
    ];

    private static readonly HashSet<string> FlypyBuiltinAlgebraRuleSet =
        new(FlypyBuiltinAlgebraRules.Prepend("erase/^xx$/"), StringComparer.Ordinal);

    private static int LeadingIndentLength(string line)
    {
        var n = 0;
        while (n < line.Length && (line[n] == ' ' || line[n] == '\t')) n++;
        return n;
    }

    private static List<string> ReindentEntry(List<string> lines, int sourceBaseIndent)
    {
        var result = new List<string>(lines.Count);
        foreach (var line in lines)
        {
            if (string.IsNullOrWhiteSpace(line))
            {
                result.Add("");
                continue;
            }
            var strip = Math.Min(LeadingIndentLength(line), sourceBaseIndent);
            result.Add("  " + line[strip..]);
        }
        return result;
    }

    private static List<string> ParseYamlListItems(string inlineVal, List<string> rawEntry)
    {
        var items = new List<string>();
        var cleanedInline = StripInlineComment(inlineVal);
        if (cleanedInline.Length >= 2 && cleanedInline[0] == '[' && cleanedInline[^1] == ']')
        {
            var inner = cleanedInline[1..^1];
            var cur = new StringBuilder();
            var inSingle = false;
            var inDouble = false;
            foreach (var ch in inner)
            {
                if (ch == '\'' && !inDouble) { inSingle = !inSingle; cur.Append(ch); }
                else if (ch == '"' && !inSingle) { inDouble = !inDouble; cur.Append(ch); }
                else if (ch == ',' && !inSingle && !inDouble)
                {
                    var item = cur.ToString().Trim();
                    if (item.Length > 0) items.Add(item);
                    cur.Clear();
                }
                else cur.Append(ch);
            }
            var last = cur.ToString().Trim();
            if (last.Length > 0) items.Add(last);
            return items;
        }

        var itemRe = new System.Text.RegularExpressions.Regex(@"^\s*-\s+(.+?)\s*$");
        for (var k = 1; k < rawEntry.Count; k++)
        {
            var m = itemRe.Match(rawEntry[k]);
            if (!m.Success) continue;
            var item = StripInlineComment(m.Groups[1].Value);
            if (item.Length > 0) items.Add(item);
        }
        return items;
    }

    /// <summary>剥离嵌套 ifb_fuzzy: 块中的 prefer_original，保留块内其余自定义键；若无其余键则返回 null</summary>
    private static List<string>? StripNestedPreferOriginal(List<string> entryLines)
    {
        if (entryLines.Count <= 1) return null;
        var baseIndent = LeadingIndentLength(entryLines[0]);
        var childIndent = -1;
        for (var k = 1; k < entryLines.Count; k++)
        {
            var t = entryLines[k].Trim();
            if (t.Length == 0 || t[0] == '#') continue;
            var ind = LeadingIndentLength(entryLines[k]);
            if (ind > baseIndent) { childIndent = ind; break; }
        }
        if (childIndent < 0) return null;

        var keyRe = new System.Text.RegularExpressions.Regex(
            @"^\s*(?:""([^""]+)""|'([^']+)'|([^:\s#][^:]*?))\s*:(?:\s+(.*?)|\s*)$");
        var kept = new List<string> { entryLines[0] };
        var hasContent = false;
        var i = 1;
        while (i < entryLines.Count)
        {
            var line = entryLines[i];
            var t = line.Trim();
            if (t.Length == 0 || t[0] == '#') { i++; continue; }
            var ind = LeadingIndentLength(line);
            if (ind != childIndent)
            {
                kept.Add(line);
                hasContent = true;
                i++;
                continue;
            }
            var last = i;
            var next = i + 1;
            while (next < entryLines.Count)
            {
                var nt = entryLines[next].Trim();
                if (nt.Length == 0 || nt[0] == '#') { next++; continue; }
                var nind = LeadingIndentLength(entryLines[next]);
                if (nind > childIndent || (nind == childIndent && nt[0] == '-'))
                {
                    last = next;
                    next++;
                }
                else break;
            }
            var km = keyRe.Match(line);
            var key = km.Success
                ? (km.Groups[1].Success ? km.Groups[1].Value
                    : km.Groups[2].Success ? km.Groups[2].Value
                    : km.Groups[3].Value).Trim()
                : "";
            if (key != "prefer_original")
            {
                for (var k = i; k <= last; k++) kept.Add(entryLines[k]);
                hasContent = true;
            }
            i = last + 1;
        }
        return hasContent ? kept : null;
    }

    /// <summary>
    /// 从已有的 *.custom.yaml 提取非 Ifboard 受管的第三方 / 用户自定义配置项，重写方案补丁时原样保留。
    /// </summary>
    private static PreservedPatchData ExtractPreservedPatchData(
        string? existingYaml,
        SchemaPatchKind kind,
        bool emitWanxiangGrammar)
    {
        var data = new PreservedPatchData();
        if (string.IsNullOrWhiteSpace(existingYaml)) return data;

        var lines = existingYaml.TrimStart('\uFEFF').Replace("\r\n", "\n").Split('\n');
        var patchRe = new System.Text.RegularExpressions.Regex(@"^patch:[ \t]*(?:#.*)?$");
        var patchIdx = -1;
        for (var k = 0; k < lines.Length; k++)
        {
            if (patchRe.IsMatch(lines[k])) { patchIdx = k; break; }
        }
        if (patchIdx < 0) return data;

        var patchEnd = lines.Length;
        var childIndent = -1;
        for (var k = patchIdx + 1; k < lines.Length; k++)
        {
            var t = lines[k].Trim();
            if (t.Length == 0 || t[0] == '#') continue;
            var ind = LeadingIndentLength(lines[k]);
            if (ind == 0) { patchEnd = k; break; }
            if (childIndent < 0) childIndent = ind;
        }
        if (childIndent < 0) return data;

        var existingHasWanxiangGrammar = existingYaml.Contains("language: wanxiang-lts-zh-hans", StringComparison.Ordinal);
        var entryKeyRe = new System.Text.RegularExpressions.Regex(
            @"^\s*(?:""([^""]+)""|'([^']+)'|([^:\s#][^:]*?))\s*:(?:\s+(.*?)|\s*)$");
        var beforeAlgebraRe = new System.Text.RegularExpressions.Regex(@"^speller/algebra/@before\s+\d+$");
        var beforeFilterRe = new System.Text.RegularExpressions.Regex(@"^engine/filters/@before\s+\d+$");
        var beforeProcessorRe = new System.Text.RegularExpressions.Regex(@"^engine/processors/@before\s+\d+$");
        var beforeSegmentorRe = new System.Text.RegularExpressions.Regex(@"^engine/segmentors/@before\s+\d+$");

        var i = patchIdx + 1;
        while (i < patchEnd)
        {
            var line = lines[i];
            var t = line.Trim();
            if (t.Length == 0 || t[0] == '#') { i++; continue; }
            if (LeadingIndentLength(line) != childIndent) { i++; continue; }

            var last = i;
            var next = i + 1;
            while (next < patchEnd)
            {
                var nt = lines[next].Trim();
                if (nt.Length == 0 || nt[0] == '#') { next++; continue; }
                var nind = LeadingIndentLength(lines[next]);
                if (nind > childIndent || (nind == childIndent && nt[0] == '-'))
                {
                    last = next;
                    next++;
                }
                else
                {
                    break;
                }
            }

            var rawEntry = new List<string>(last - i + 1);
            for (var k = i; k <= last; k++) rawEntry.Add(lines[k]);
            i = last + 1;

            var km = entryKeyRe.Match(rawEntry[0]);
            if (!km.Success)
            {
                data.ExtraEntries.Add(ReindentEntry(rawEntry, childIndent));
                continue;
            }

            var key = (km.Groups[1].Success ? km.Groups[1].Value
                : km.Groups[2].Success ? km.Groups[2].Value
                : km.Groups[3].Value).Trim();
            var inlineVal = km.Groups[4].Success ? km.Groups[4].Value : "";
            var normVal = NormalizeFuzzyRule(inlineVal);

            if (key is "schema/icon" or "schema/zhung_icon" or "schema/ascii_icon"
                or "schema/half_icon" or "schema/full_icon"
                or "translator/enable_correction"
                or LinearArrowsKey or KeepHighlightKey
                or FuzzyLua.PreferOriginalKey
                or "switches")
                continue;

            if (key == "grammar")
            {
                var isWanxiangBlock = rawEntry.Any(l => l.Contains("wanxiang-lts-zh-hans", StringComparison.Ordinal));
                if (!isWanxiangBlock && !emitWanxiangGrammar)
                    data.ExtraEntries.Add(ReindentEntry(rawEntry, childIndent));
                continue;
            }
            if (key is "translator/contextual_suggestions" or "translator/max_homophones")
            {
                var isManagedVal = (key == "translator/contextual_suggestions" && normVal == "false")
                    || (key == "translator/max_homophones" && normVal == "8");
                if (!emitWanxiangGrammar && !existingHasWanxiangGrammar && !isManagedVal)
                    data.ExtraEntries.Add(ReindentEntry(rawEntry, childIndent));
                continue;
            }

            if (key == "translator/preedit_format" && kind != SchemaPatchKind.RimeIce)
                continue;

            if (beforeProcessorRe.IsMatch(key) &&
                normVal is AsciiAutoSpaceProcessor or SelectAllLua.Processor or LearnLua.Processor)
                continue;
            if (beforeSegmentorRe.IsMatch(key) && normVal == LearnLua.Segmentor)
                continue;
            if (beforeFilterRe.IsMatch(key) &&
                normVal is FuzzyLua.Filter or UserDictService.CodesFilter)
                continue;

            if (key == "engine/filters/+")
            {
                foreach (var item in ParseYamlListItems(inlineVal, rawEntry))
                {
                    var norm = NormalizeFuzzyRule(item);
                    if (norm is LearnLua.Filter or SelectAllLua.Filter) continue;
                    if (!data.ExtraFilters.Contains(item, StringComparer.Ordinal))
                        data.ExtraFilters.Add(item);
                }
                continue;
            }
            if (key == "translator/packs/+")
            {
                foreach (var item in ParseYamlListItems(inlineVal, rawEntry))
                {
                    var norm = NormalizeFuzzyRule(item);
                    if (norm == UserDictService.Pack) continue;
                    if (!data.ExtraPacks.Contains(item, StringComparer.Ordinal))
                        data.ExtraPacks.Add(item);
                }
                continue;
            }

            if (key == "ifb_fuzzy")
            {
                var stripped = StripNestedPreferOriginal(ReindentEntry(rawEntry, childIndent));
                if (stripped != null) data.ExtraEntries.Add(stripped);
                continue;
            }

            if (kind == SchemaPatchKind.RimeIce && key == "speller/algebra/+")
            {
                foreach (var item in ParseYamlListItems(inlineVal, rawEntry))
                {
                    if (IsManagedFuzzyRule(item)) continue;
                    if (!data.ExtraAlgebraRules.Contains(item, StringComparer.Ordinal))
                        data.ExtraAlgebraRules.Add(item);
                }
                continue;
            }
            if (kind == SchemaPatchKind.Flypy && key == "speller/algebra")
            {
                foreach (var item in ParseYamlListItems(inlineVal, rawEntry))
                {
                    var norm = NormalizeFuzzyRule(item);
                    if (IsManagedFuzzyRule(norm) || FlypyBuiltinAlgebraRuleSet.Contains(norm)) continue;
                    if (!data.ExtraAlgebraRules.Contains(item, StringComparer.Ordinal))
                        data.ExtraAlgebraRules.Add(item);
                }
                continue;
            }
            if (kind == SchemaPatchKind.Flypy && beforeAlgebraRe.IsMatch(key) && IsManagedFuzzyRule(inlineVal))
                continue;
            if (kind == SchemaPatchKind.OtherDoublePinyin && beforeAlgebraRe.IsMatch(key))
            {
                if (!IsManagedFuzzyRule(inlineVal))
                {
                    var cleaned = StripInlineComment(inlineVal).Trim();
                    if (cleaned.Length > 0 && !data.ExtraAlgebraRules.Contains(cleaned, StringComparer.Ordinal))
                        data.ExtraAlgebraRules.Add(cleaned);
                }
                continue;
            }

            data.ExtraEntries.Add(ReindentEntry(rawEntry, childIndent));
        }

        return data;
    }

    private static void AppendExtraPatchEntries(StringBuilder sb, List<List<string>> extraEntries)
    {
        if (extraEntries.Count == 0) return;
        sb.AppendLine();
        sb.AppendLine("  # 保留的自定义 / 第三方设置");
        foreach (var entry in extraEntries)
            foreach (var line in entry)
                sb.AppendLine(line);
    }

    private static void WriteRimeIceCustomYaml(RimePreferences prefs)
    {
        var existing = File.Exists(Paths.RimeIceCustomYaml) ? File.ReadAllText(Paths.RimeIceCustomYaml, Encoding.UTF8) : null;
        File.WriteAllText(Paths.RimeIceCustomYaml, BuildRimeIceCustomYaml(prefs, existing), new UTF8Encoding(false));
    }

    internal static string BuildRimeIceCustomYaml(RimePreferences prefs) =>
        BuildRimeIceCustomYaml(prefs, null);

    internal static string BuildRimeIceCustomYaml(RimePreferences prefs, string? existingYaml)
    {
        var emitGrammar = prefs.GrammarEnabled && GrammarModelService.IsLocalModelValid();
        var preserved = ExtractPreservedPatchData(existingYaml, SchemaPatchKind.RimeIce, emitGrammar);
        var sb = new StringBuilder();
        sb.AppendLine("# Generated by Ifboard Desktop");
        sb.AppendLine("patch:");
        AppendIconPatchIfPresent(sb);

        if (emitGrammar)
            AppendGrammarPatch(sb);
        sb.AppendLine($"  translator/enable_correction: {(prefs.EnableCorrection ? "true" : "false")}");
        AppendAsciiAutoSpacePatch(sb, prefs);
        AppendSelectAllPatch(sb, prefs, RimeSchemaCatalog.RimeIce, preserved.ExtraFilters, preserved.ExtraPacks);
        AppendSwitches(sb, prefs);

        var fuzzyRules = BuildFuzzyRules(prefs);
        if (fuzzyRules.Count > 0 || preserved.ExtraAlgebraRules.Count > 0)
        {
            sb.AppendLine("  speller/algebra/+:");
            foreach (var r in fuzzyRules)
                sb.AppendLine($"    - {r}");
            foreach (var r in preserved.ExtraAlgebraRules)
                sb.AppendLine($"    - {r}");
        }

        AppendExtraPatchEntries(sb, preserved.ExtraEntries);
        return sb.ToString();
    }

    private static void WriteFlypyCustomYaml(RimePreferences prefs)
    {
        var existing = File.Exists(Paths.FlypyCustomYaml) ? File.ReadAllText(Paths.FlypyCustomYaml, Encoding.UTF8) : null;
        File.WriteAllText(Paths.FlypyCustomYaml, BuildFlypyCustomYaml(prefs, existing), new UTF8Encoding(false));
    }

    internal static string BuildFlypyCustomYaml(RimePreferences prefs) =>
        BuildFlypyCustomYaml(prefs, null);

    internal static string BuildFlypyCustomYaml(RimePreferences prefs, string? existingYaml)
    {
        var emitGrammar = prefs.GrammarEnabled && GrammarModelService.IsLocalModelValid();
        var preserved = ExtractPreservedPatchData(existingYaml, SchemaPatchKind.Flypy, emitGrammar);
        var sb = new StringBuilder();
        sb.AppendLine("# Generated by Ifboard Desktop");
        sb.AppendLine("patch:");
        AppendIconPatchIfPresent(sb);

        if (emitGrammar)
            AppendGrammarPatch(sb);
        sb.AppendLine($"  translator/enable_correction: {(prefs.EnableCorrection ? "true" : "false")}");
        AppendAsciiAutoSpacePatch(sb, prefs);
        AppendSelectAllPatch(sb, prefs, RimeSchemaCatalog.Flypy, preserved.ExtraFilters, preserved.ExtraPacks);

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
        foreach (var r in BuildFuzzyRules(prefs))
            sb.AppendLine($"    - {r}");
        foreach (var r in FlypyBuiltinAlgebraRules)
            sb.AppendLine($"    - {r}");
        foreach (var r in preserved.ExtraAlgebraRules)
            sb.AppendLine($"    - {r}");

        AppendExtraPatchEntries(sb, preserved.ExtraEntries);
        return sb.ToString();
    }

    /// <summary>
    /// 小鹤之外的双拼补丁。模糊音要排在拼写规则最前面（先派生拼音、再换算成双拼键位），
    /// 所以逐条插到列表开头，不用像小鹤那样把整张键位表抄一遍。
    /// </summary>
    internal static string BuildDoublePinyinCustomYaml(RimePreferences prefs) =>
        BuildDoublePinyinCustomYaml(prefs, null);

    internal static string BuildDoublePinyinCustomYaml(RimePreferences prefs, string? existingYaml)
    {
        var emitGrammar = prefs.GrammarEnabled && GrammarModelService.IsLocalModelValid();
        var preserved = ExtractPreservedPatchData(existingYaml, SchemaPatchKind.OtherDoublePinyin, emitGrammar);
        var sb = new StringBuilder();
        sb.AppendLine("# Generated by Ifboard Desktop");
        sb.AppendLine("patch:");
        AppendIconPatchIfPresent(sb);
        if (emitGrammar)
            AppendGrammarPatch(sb);
        sb.AppendLine($"  translator/enable_correction: {(prefs.EnableCorrection ? "true" : "false")}");
        AppendAsciiAutoSpacePatch(sb, prefs);
        AppendSelectAllPatch(sb, prefs, RimeSchemaCatalog.Flypy, preserved.ExtraFilters, preserved.ExtraPacks);
        AppendSwitches(sb, prefs);
        if (prefs.KeepRawFlypyPreedit)
        {
            sb.AppendLine("  # 输入栏显示按下的双拼字母，不展开成全拼");
            sb.AppendLine("  translator/preedit_format:");
            sb.AppendLine("    - xform/(?<=[A-Z])\\s(?=[A-Z])//");
            sb.AppendLine();
        }
        var rules = BuildFuzzyRules(prefs).Concat(preserved.ExtraAlgebraRules).ToList();
        for (var i = 0; i < rules.Count; i++)
            sb.AppendLine($"  speller/algebra/@before {i.ToString(rules.Count > 10 ? "00" : "0")}: {rules[i]}");
        AppendExtraPatchEntries(sb, preserved.ExtraEntries);
        return sb.ToString();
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
