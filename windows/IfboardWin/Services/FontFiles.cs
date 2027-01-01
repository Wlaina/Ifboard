using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32;

namespace IfboardWin.Services;

/// <summary>皮肤用到的字体：读字体文件里的名字、看这台电脑装没装、只给当前用户安装</summary>
public static class FontFiles
{
    /// <summary>Families：这个文件对应的所有家族名（各语言、旧式和新式都算）</summary>
    public sealed record FontInfo(IReadOnlyList<string> Families, string FullName, int Weight, bool Italic, bool OpenTypeCff);

    public static bool IsFontName(string name) =>
        Path.GetExtension(name).ToLowerInvariant() is ".ttf" or ".otf" or ".ttc";

    // ---------------------------------------------------------------- 字体文件里的名字

    /// <summary>读不懂就返回 null（不是字体，或者文件坏了）</summary>
    public static FontInfo? ReadInfo(byte[] d)
    {
        try
        {
            var head = 0;
            var tag = U32(d, 0);
            if (tag == 0x74746366) { head = (int)U32(d, 12); tag = U32(d, head); } // ttcf：看第一个
            if (tag is not (0x00010000 or 0x4F54544F or 0x74727565)) return null;
            int name = 0, os2 = 0, count = U16(d, head + 4);
            for (var i = 0; i < count; i++)
            {
                var rec = head + 12 + i * 16;
                var t = U32(d, rec);
                if (t == 0x6E616D65) name = checked((int)U32(d, rec + 8));
                else if (t == 0x4F532F32) os2 = checked((int)U32(d, rec + 8));
            }
            if (name == 0) return null;
            var families = new List<string>();
            var full = "";
            int n = U16(d, name + 2), store = name + U16(d, name + 4);
            for (var i = 0; i < n; i++)
            {
                var rec = name + 6 + i * 12;
                int platform = U16(d, rec), id = U16(d, rec + 6), len = U16(d, rec + 8), at = store + U16(d, rec + 10);
                if (id is not (1 or 4 or 16 or 21) || at + len > d.Length) continue;
                var text = platform is 0 or 3 ? Encoding.BigEndianUnicode.GetString(d, at, len)
                    : platform == 1 && U16(d, rec + 2) == 0 ? Encoding.Latin1.GetString(d, at, len) : "";
                text = SkinImport.CleanText(text, 80);
                if (text.Length == 0) continue;
                if (id == 4) { if (full.Length == 0 || platform == 3 && U16(d, rec + 4) == 0x409) full = text; }
                else if (!families.Contains(text, StringComparer.OrdinalIgnoreCase)) families.Add(text);
            }
            if (families.Count == 0) return null;
            var weight = os2 > 0 ? U16(d, os2 + 4) : 400;
            var italic = os2 > 0 && (U16(d, os2 + 62) & 1) != 0;
            return new FontInfo(families, full.Length > 0 ? full : families[0], weight is > 0 and <= 1000 ? weight : 400, italic, tag == 0x4F54544F);
        }
        catch (Exception ex) when (ex is IndexOutOfRangeException or ArgumentException or OverflowException)
        {
            return null;
        }
    }

    private static int U16(byte[] d, int p) => d[p] << 8 | d[p + 1];
    private static uint U32(byte[] d, int p) => (uint)(d[p] << 24 | d[p + 1] << 16 | d[p + 2] << 8 | d[p + 3]);

    // ---------------------------------------------------------------- 名字对得上吗

    private static readonly string[] StyleWords =
    [
        "condensed", "semicondensed", "extracondensed", "narrow", "expanded", "regular", "normal", "book", "light",
        "thin", "ultralight", "extralight", "medium", "semibold", "demibold", "bold", "heavy", "black"
    ];

    /// <summary>「D-DIN」和「D-DIN Condensed」算同一种：只多了宽窄、粗细的字眼</summary>
    public static bool SameFamily(string wanted, string actual)
    {
        static string Core(string s)
        {
            var words = s.Trim().Split(' ', StringSplitOptions.RemoveEmptyEntries).ToList();
            while (words.Count > 1 && StyleWords.Contains(words[^1].ToLowerInvariant())) words.RemoveAt(words.Count - 1);
            return string.Join(' ', words);
        }
        return string.Equals(wanted.Trim(), actual.Trim(), StringComparison.OrdinalIgnoreCase)
               || string.Equals(Core(wanted), Core(actual), StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>一条字体配置：家族名、可选粗细、以及生效的 Unicode 码点范围（与引擎 d2d.cpp 一致）</summary>
    public sealed record FaceSpec(string Family, int? Weight, uint First = 0, uint Last = 0x10FFFF)
    {
        public bool IsFullRange => First == 0 && Last >= 0x10FFFF;
        public bool Covers(int codePoint) => (uint)codePoint >= First && (uint)codePoint <= Last;
        public bool CoversAny(string text)
        {
            foreach (var rune in text.EnumerateRunes())
                if (Covers(rune.Value)) return true;
            return false;
        }
    }

    private static readonly HashSet<string> FontStyleOrStretchTags = new(StringComparer.OrdinalIgnoreCase)
    {
        "normal", "italic", "oblique",
        "undefined", "ultra_condensed", "extra_condensed", "condensed", "semi_condensed",
        "normal_stretch", "medium_stretch", "semi_expanded", "expanded", "extra_expanded", "ultra_expanded"
    };

    private static int? ParseWeightTag(string tag) =>
        tag.Trim().ToLowerInvariant().Replace("ultra_", "extra_").Replace("demi_", "semi_") switch
        {
            "thin" => 100, "extra_light" => 200, "light" => 300, "semi_light" => 350, "normal" => 400, "medium" => 500,
            "semi_bold" => 600, "bold" => 700, "extra_bold" => 800, "black" or "heavy" or "extra_black" => 900, _ => null
        };

    private static bool IsHexToken(string s) => s.Length > 0 && s.All(Uri.IsHexDigit);

    private static uint ParseHexOr(string s, uint fallback) =>
        uint.TryParse(s, System.Globalization.NumberStyles.AllowHexSpecifier, System.Globalization.CultureInfo.InvariantCulture, out var v) ? v : fallback;

    /// <summary>拆开「PingFang SC:bold, Segoe UI:30:39, SimSun:20000:2ffff」：家族名、粗细及生效码点范围</summary>
    public static IEnumerable<FaceSpec> ParseFaceSpecs(string? faces)
    {
        foreach (var part in (faces ?? "").Split(','))
        {
            var bits = part.Split(':');
            var family = bits[0].Trim();
            if (family.Length == 0) continue;
            int? weight = null;
            var rangeParts = new List<string>();
            foreach (var raw in bits.Skip(1))
            {
                var token = raw.Trim();
                var w = ParseWeightTag(token);
                if (w != null)
                {
                    weight = w;
                    continue;
                }
                if (FontStyleOrStretchTags.Contains(token)) continue;
                // 与引擎 styleorweight 正则一致：含非十六进制字符的修饰符不作为码点范围
                if (token.Length == 0 || IsHexToken(token)) rangeParts.Add(token);
            }
            uint first = 0, last = 0x10FFFF;
            if (rangeParts.Count == 1)
            {
                first = rangeParts[0].Length == 0 ? 0u : ParseHexOr(rangeParts[0], 0u);
            }
            else if (rangeParts.Count >= 2)
            {
                first = rangeParts[0].Length == 0 ? 0u : ParseHexOr(rangeParts[0], 0u);
                last = rangeParts[1].Length == 0 ? 0x10FFFFu : ParseHexOr(rangeParts[1], 0x10FFFFu);
            }
            yield return new FaceSpec(family, weight, first, last);
        }
    }

    /// <summary>拆开「PingFang SC:bold, Segoe UI:30:39」：家族名，加上要的粗细（没写是 null）</summary>
    public static IEnumerable<(string Family, int? Weight)> ParseFaces(string? faces) =>
        ParseFaceSpecs(faces).Select(f => (f.Family, f.Weight));

    // ---------------------------------------------------------------- 这台电脑装了哪些

    /// <summary>所有已装字体的家族名。直接问 DirectWrite，和候选窗用的是同一份名单；问不到时返回空</summary>
    public static HashSet<string> InstalledFamilies()
    {
        var names = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        try { ReadDirectWrite(names); } catch { }
        if (names.Count > 0) return names;
        // 只在问不到时才用 GDI+：它的名单在程序开着期间不更新，删掉的字体会一直以为还在
        try
        {
            foreach (var f in new System.Drawing.Text.InstalledFontCollection().Families) names.Add(f.Name);
        }
        catch { }
        return names;
    }

    [DllImport("dwrite.dll")]
    private static extern int DWriteCreateFactory(int type, in Guid iid, [MarshalAs(UnmanagedType.Interface)] out IDWriteFactory factory);

    [ComImport, Guid("b859ee5a-d838-4b5b-a2e8-1adc7d93db48"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IDWriteFactory
    {
        void GetSystemFontCollection(out IDWriteFontCollection fonts, [MarshalAs(UnmanagedType.Bool)] bool checkForUpdates);
    }

    [ComImport, Guid("a84cee02-3eea-4eee-a827-87c1a02a0fcc"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IDWriteFontCollection
    {
        [PreserveSig] uint GetFontFamilyCount();
        void GetFontFamily(uint index, out IDWriteFontFamily family);
    }

    [ComImport, Guid("da20d8ef-812a-4c43-9802-62ec4abd7add"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IDWriteFontFamily
    {
        void GetFontCollection(out IntPtr collection);
        [PreserveSig] uint GetFontCount();
        void GetFont(uint index, out IDWriteFont font);
        void GetFamilyNames(out IDWriteLocalizedStrings names);
    }

    [ComImport, Guid("acd16696-8c14-4f5d-877e-fe3fc1d32737"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IDWriteFont
    {
        void GetFontFamily(out IntPtr family);
        [PreserveSig] int GetWeight();
        [PreserveSig] int GetStretch();
        [PreserveSig] int GetStyle();
        [PreserveSig] [return: MarshalAs(UnmanagedType.Bool)] bool IsSymbolFont();
        void GetFaceNames(out IntPtr names);
        void GetInformationalStrings(int id, out IntPtr strings, [MarshalAs(UnmanagedType.Bool)] out bool exists);
        [PreserveSig] int GetSimulations();
        [PreserveSig] void GetMetrics(IntPtr metrics);
        void HasCharacter(uint code, [MarshalAs(UnmanagedType.Bool)] out bool exists);
    }

    [ComImport, Guid("08256209-099a-4b34-b86d-c22b110e7771"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IDWriteLocalizedStrings
    {
        [PreserveSig] uint GetCount();
        void FindLocaleName([MarshalAs(UnmanagedType.LPWStr)] string name, out uint index, [MarshalAs(UnmanagedType.Bool)] out bool exists);
        void GetLocaleNameLength(uint index, out uint length);
        void GetLocaleName(uint index, [Out, MarshalAs(UnmanagedType.LPArray)] char[] name, uint size);
        void GetStringLength(uint index, out uint length);
        void GetString(uint index, [Out, MarshalAs(UnmanagedType.LPArray)] char[] text, uint size);
    }

    /// <summary>能选来当候选字体的一种。Name 写进配置，Label 给人看（有中文名就用中文名）</summary>
    public sealed record Choice(string Name, string Label, ChineseSupport Chinese);

    public enum ChineseSupport { Full, Partial, None }

    /// <summary>名字里有逗号、冒号、引号的，配置里没法写</summary>
    public static bool UsableName(string name) => name.Length is > 0 and <= 100 && !name.Any(c => c is ',' or ':' or '"' or '\\' || char.IsControl(c));

    /// <summary>可以选的字体：中文齐全的在前，图标字体不列。读不到时返回空</summary>
    public static List<Choice> Choices()
    {
        var list = new List<Choice>();
        try
        {
            EachFamily((names, family) =>
            {
                string? Pick(string locale) => names.FirstOrDefault(n => n.Locale.Equals(locale, StringComparison.OrdinalIgnoreCase)).Name;
                var name = Pick("en-us") ?? names.FirstOrDefault().Name;
                if (name == null || !UsableName(name) || family.GetFontCount() == 0) return;
                family.GetFont(0, out var font);
                try
                {
                    if (font.IsSymbolFont()) return;
                    bool Has(char c) { font.HasCharacter(c, out var yes); return yes; }
                    // 「的」繁简日文都有，「们」只有简体有
                    var chinese = !Has('的') ? ChineseSupport.None : Has('们') ? ChineseSupport.Full : ChineseSupport.Partial;
                    if (chinese == ChineseSupport.None && !Has('a')) return;
                    list.Add(new Choice(name, Pick("zh-cn") ?? name, chinese));
                }
                finally { Marshal.ReleaseComObject(font); }
            });
        }
        catch { }
        return Sort(list);
    }

    internal static List<Choice> Sort(IEnumerable<Choice> list)
    {
        var zh = StringComparer.Create(System.Globalization.CultureInfo.GetCultureInfo("zh-CN"), true);
        return list.DistinctBy(c => c.Name, StringComparer.OrdinalIgnoreCase).OrderBy(c => c.Chinese).ThenBy(c => c.Label, zh).ToList();
    }

    private static void ReadDirectWrite(HashSet<string> into, bool asNewProgram = false) =>
        EachFamily((names, _) => { foreach (var n in names) into.Add(n.Name); }, asNewProgram);

    /// <param name="asNewProgram">false：直接看现在装了哪些；true：看系统字体服务记着的那份，新开的程序拿到的就是它，更新得慢一些</param>
    private static void EachFamily(Action<List<(string Locale, string Name)>, IDWriteFontFamily> visit, bool asNewProgram = false)
    {
        Marshal.ThrowExceptionForHR(DWriteCreateFactory(asNewProgram ? 1 : 0, typeof(IDWriteFactory).GUID, out var factory));
        factory.GetSystemFontCollection(out var fonts, !asNewProgram);
        var count = fonts.GetFontFamilyCount();
        for (uint i = 0; i < count; i++)
        {
            fonts.GetFontFamily(i, out var family);
            family.GetFamilyNames(out var names);
            var all = new List<(string, string)>();
            for (uint k = 0, n = names.GetCount(); k < n; k++)
            {
                names.GetLocaleNameLength(k, out var localeLen);
                var locale = new char[localeLen + 1];
                names.GetLocaleName(k, locale, localeLen + 1);
                names.GetStringLength(k, out var len);
                var buf = new char[len + 1];
                names.GetString(k, buf, len + 1);
                all.Add((new string(locale, 0, (int)localeLen), new string(buf, 0, (int)len)));
            }
            visit(all, family);
            Marshal.ReleaseComObject(names);
            Marshal.ReleaseComObject(family);
        }
        Marshal.ReleaseComObject(fonts);
        Marshal.ReleaseComObject(factory);
    }

    // ---------------------------------------------------------------- 只给当前用户安装

    private const string SystemFontsKey = @"Software\Microsoft\Windows NT\CurrentVersion\Fonts";
    // 单测和界面测试会换成自己的位置，不碰真的
    internal static string FontsKey = SystemFontsKey;
    internal static string UserFontsDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Microsoft", "Windows", "Fonts");
    private const string OwnPrefix = "Ifboard-";

    [DllImport("gdi32.dll", CharSet = CharSet.Unicode)]
    private static extern int AddFontResourceW(string path);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr SendMessageTimeoutW(IntPtr hwnd, uint msg, IntPtr w, IntPtr l, uint flags, uint timeout, out IntPtr result);

    /// <summary>装一个字体文件；文件名由字体自己的名字生成，不用压缩包里的</summary>
    public static void InstallForCurrentUser(byte[] data, FontInfo info)
    {
        var dir = UserFontsDir;
        Directory.CreateDirectory(dir);
        var path = Path.Combine(dir, FileNameFor(info));
        if (!File.Exists(path) || !File.ReadAllBytes(path).AsSpan().SequenceEqual(data))
        {
            if (File.Exists(path)) path = Path.Combine(dir, Path.GetFileNameWithoutExtension(path) + "-" + Guid.NewGuid().ToString("N")[..6] + Path.GetExtension(path));
            File.WriteAllBytes(path, data);
        }
        using (var key = Registry.CurrentUser.CreateSubKey(FontsKey))
            key.SetValue($"{info.FullName} ({(info.OpenTypeCff ? "OpenType" : "TrueType")})", path);
        if (AddFontResourceW(path) == 0) throw new InvalidOperationException($"Windows 没有接受字体「{info.FullName}」。");
    }

    // ---------------------------------------------------------------- 删掉自己装的

    [DllImport("gdi32.dll", CharSet = CharSet.Unicode)]
    private static extern bool RemoveFontResourceW(string path);

    /// <summary>导入皮肤时由 Ifboard 装上的一个字体</summary>
    public sealed record OwnFont(string ValueName, string Path, long Size, FontInfo Info);

    private static readonly Dictionary<string, (long Size, DateTime Time, FontInfo? Info)> ReadCache = new(StringComparer.OrdinalIgnoreCase);

    /// <summary>只认自己起的文件名、放在当前用户字体目录里的；用户自己装的字体不会算进来</summary>
    private static bool IsOwn(string path) =>
        IsFontName(path) && Path.GetFileName(path).StartsWith(OwnPrefix, StringComparison.OrdinalIgnoreCase)
        && string.Equals(Path.GetDirectoryName(path), UserFontsDir, StringComparison.OrdinalIgnoreCase);

    /// <summary>Ifboard 装过、现在还在的字体</summary>
    public static List<OwnFont> InstalledByUs()
    {
        var list = new List<OwnFont>();
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(FontsKey);
            foreach (var name in key?.GetValueNames() ?? [])
            {
                if (key!.GetValue(name) is not string path || !IsOwn(path)) continue;
                var file = new FileInfo(path);
                if (!file.Exists) continue;
                FontInfo? info;
                lock (ReadCache)
                {
                    if (!ReadCache.TryGetValue(path, out var had) || had.Size != file.Length || had.Time != file.LastWriteTimeUtc)
                        ReadCache[path] = had = (file.Length, file.LastWriteTimeUtc, ReadInfo(File.ReadAllBytes(path)));
                    info = had.Info;
                }
                if (info != null) list.Add(new OwnFont(name, path, file.Length, info));
            }
        }
        catch { }
        return list;
    }

    /// <summary>从 Windows 里去掉这几个字体，再删文件。返回还被占着、没删掉的文件数</summary>
    public static int Uninstall(IReadOnlyCollection<OwnFont> fonts)
    {
        using (var key = Registry.CurrentUser.OpenSubKey(FontsKey, writable: true))
            foreach (var f in fonts)
            {
                if (!IsOwn(f.Path)) continue;
                for (var i = 0; i < 8 && RemoveFontResourceW(f.Path); i++) { } // 装过几次就要去掉几次；要在去掉登记之前做
                if (key?.GetValue(f.ValueName) is string path && string.Equals(path, f.Path, StringComparison.OrdinalIgnoreCase)) key.DeleteValue(f.ValueName, false);
            }
        NotifyFontsChanged();
        WaitUntilGone(fonts);
        return DeleteLeftovers();
    }

    /// <summary>Windows 要过一会儿才把字体从名单里去掉。文件删得比它早，名单里会一直留着一个空名字，重新导入时就以为字体还在</summary>
    private static void WaitUntilGone(IReadOnlyCollection<OwnFont> fonts)
    {
        for (var i = 0; i < 50; i++)
        {
            var names = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            try { ReadDirectWrite(names); ReadDirectWrite(names, asNewProgram: true); } catch { return; }
            if (!fonts.Any(f => f.Info.Families.Any(names.Contains))) return;
            Thread.Sleep(100);
        }
    }

    /// <summary>已经从 Windows 里去掉、当时却被占着没删成的字体文件，再删一次。每次启动也会做</summary>
    public static int DeleteLeftovers()
    {
        try
        {
            if (!Directory.Exists(UserFontsDir)) return 0;
            var used = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            using (var key = Registry.CurrentUser.OpenSubKey(FontsKey))
                foreach (var name in key?.GetValueNames() ?? [])
                    if (key!.GetValue(name) is string path) used.Add(Path.GetFileName(path));
            var left = 0;
            foreach (var path in Directory.GetFiles(UserFontsDir, OwnPrefix + "*"))
            {
                if (!IsOwn(path) || used.Contains(Path.GetFileName(path))) continue;
                try { File.Delete(path); }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { left++; }
            }
            return left;
        }
        catch { return 0; } // 登记表读不到就什么都不删
    }

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode)]
    private static extern int RegQueryInfoKeyW(Microsoft.Win32.SafeHandles.SafeRegistryHandle key, IntPtr cls, IntPtr clsLen, IntPtr reserved,
        IntPtr subKeys, IntPtr maxSubKey, IntPtr maxClass, IntPtr values, IntPtr maxName, IntPtr maxValue, IntPtr security, out long lastWrite);

    /// <summary>这个时间之后电脑上装过或删过字体（开着的引擎要重新启动才认得）</summary>
    public static bool ChangedSince(DateTime time)
    {
        foreach (var root in new[] { Registry.CurrentUser, Registry.LocalMachine })
        {
            try
            {
                using var key = root.OpenSubKey(SystemFontsKey);
                if (key != null && RegQueryInfoKeyW(key.Handle, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, out var ft) == 0 && DateTime.FromFileTime(ft) > time) return true;
            }
            catch { }
        }
        return false;
    }

    /// <summary>告诉开着的程序字体变了（装完一批后调一次）</summary>
    public static void NotifyFontsChanged() =>
        SendMessageTimeoutW(0xFFFF, 0x001D, 0, 0, 0x0002, 1000, out _);

    internal static string FileNameFor(FontInfo info)
    {
        var safe = new string(info.FullName.Select(c => char.IsLetterOrDigit(c) || c is '-' or ' ' ? c : '_').ToArray()).Trim();
        return OwnPrefix + (safe.Length > 60 ? safe[..60] : safe) + (info.OpenTypeCff ? ".otf" : ".ttf");
    }
}
