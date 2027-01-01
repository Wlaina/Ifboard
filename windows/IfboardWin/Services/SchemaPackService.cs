using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace IfboardWin.Services;

/// <summary>
/// 本地导入方案包管理服务（与安卓端 RimeSchemas.kt 对齐）：
/// · 导入 zip / yaml 方案包并记录清单（ifb_imported_packs.json），覆盖前自动备份到 ifb_import_backup/，中途异常自动回滚；
/// · 导入后默认仅选中 1 套主方案，支持自由多选、按包集中管理与停用，完整保留手选方案与无关设置；
/// · 整包移除前按文件精确规划：保留共享文件（含跨包/内置/官方目录/传递依赖）、用户个人修改与个人数据（*.custom.yaml、user.dict.yaml 等），
///   导入前已存在且未被改动的文件自动从备份还原，移除中途出错完整回滚；
/// · 自动兼容未记录清单的旧版白霜拼音方案包（基于 pack.txt 清单识别与安全整包移除）。
/// </summary>
public static class SchemaPackService
{
    public const string PacksManifest = "ifb_imported_packs.json";
    public const string BackupRoot = "ifb_import_backup";
    public const string LegacyRimeFrostId = "legacy_rime_frost";
    public const string LegacyRimeFrostName = "白霜拼音";

    private const string SchemaSuffix = ".schema.yaml";
    private const long MaxTotalBytes = 600L * 1024 * 1024;
    private const int MaxFiles = 5000;

    public sealed class ImportedPackFile
    {
        [JsonPropertyName("path")] public string Path { get; set; } = "";
        [JsonPropertyName("sha256")] public string Sha256 { get; set; } = "";
        [JsonPropertyName("existedBefore")] public bool ExistedBefore { get; set; }
        [JsonPropertyName("backupRelPath")] public string? BackupRelPath { get; set; }
    }

    public sealed class ImportedPack
    {
        [JsonPropertyName("id")] public string Id { get; set; } = "";
        [JsonPropertyName("name")] public string Name { get; set; } = "";
        [JsonPropertyName("sourceFileName")] public string SourceFileName { get; set; } = "";
        [JsonPropertyName("importedAtMs")] public long ImportedAtMs { get; set; }
        [JsonPropertyName("schemas")] public List<string> Schemas { get; set; } = [];
        [JsonPropertyName("files")] public List<ImportedPackFile> Files { get; set; } = [];
        [JsonPropertyName("backupDir")] public string? BackupDir { get; set; }
        [JsonPropertyName("legacy")] public bool Legacy { get; set; }
    }

    private sealed class ImportedPacksStore
    {
        [JsonPropertyName("version")] public int Version { get; set; } = 1;
        [JsonPropertyName("packs")] public List<ImportedPack> Packs { get; set; } = [];
    }

    public enum PackFileAction
    {
        Delete,
        RestoreBackup,
        KeepShared,
        KeepModified,
        KeepPersonal,
        KeepPreexisting
    }

    public sealed record PlannedPackFile(
        string Path,
        PackFileAction Action,
        string? BackupRelPath = null);

    public sealed record PackRemovalPlan(
        ImportedPack Pack,
        List<string> SchemasToDisable,
        List<string> NextEnabled,
        List<PlannedPackFile> Files,
        string? BlockedReason = null)
    {
        public int DeleteCount => Files.Count(f => f.Action == PackFileAction.Delete);
        public int RestoreCount => Files.Count(f => f.Action == PackFileAction.RestoreBackup);
        public int KeepSharedCount => Files.Count(f => f.Action == PackFileAction.KeepShared);
        public int KeepModifiedCount => Files.Count(f => f.Action == PackFileAction.KeepModified);
        public int KeepPersonalCount => Files.Count(f => f.Action == PackFileAction.KeepPersonal);
        public int KeepPreexistingCount => Files.Count(f => f.Action == PackFileAction.KeepPreexisting);
        public int KeepCount => Files.Count(f =>
            f.Action is PackFileAction.KeepShared or PackFileAction.KeepModified
                or PackFileAction.KeepPersonal or PackFileAction.KeepPreexisting);
    }

    public sealed record PackRemovalOutcome(
        string RemovedPackName,
        List<string> DisabledSchemas,
        int DeletedFiles = 0,
        int RestoredFiles = 0,
        int KeptFiles = 0,
        string? Error = null)
    {
        public bool Ok => Error == null;
    }

    public sealed record ImportPackResult(
        List<string> Schemas,
        int FileCount,
        int BackedUpCount,
        List<string> Skipped,
        ImportedPack Pack,
        string? DefaultSchema,
        bool Reimport = false);

    public sealed record PackSelectionOutcome(
        List<string> NextEnabled,
        string? Error = null)
    {
        public bool Ok => Error == null;
    }

    private static readonly JsonSerializerOptions PackJsonOptions = new()
    {
        PropertyNameCaseInsensitive = true,
        WriteIndented = true
    };

    private static readonly HashSet<string> AllowedExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        ".yaml", ".txt", ".lua", ".json", ".ocd2", ".db", ".gram", ".bin"
    };

    private static readonly HashSet<string> PackHelperOnly = new(
        RimeSchemaCatalog.HelperOnly.Concat(["melt_eng_t9"]),
        StringComparer.OrdinalIgnoreCase);

    private static readonly HashSet<string> ProtectedExactPaths = new(StringComparer.OrdinalIgnoreCase)
    {
        "installation.yaml",
        "user.yaml",
        "default.yaml",
        "default.custom.yaml",
        "weasel.yaml",
        "weasel.custom.yaml",
        "squirrel.yaml",
        "squirrel.custom.yaml",
        PacksManifest,
        "ifb_private",
        "ifb_learn.txt",
        LearnLua.CompletionsFile,
        LearnLua.BlockFile,
        UserDictService.Pack + ".dict.yaml",
        "ifb_codes.txt",
        "lua/lunar.db",
        "wanxiang-lts-zh-hans.gram",
        "wanxiang-lts-zh-hans.gram.part",
        "rime_ice.dict.yaml.ifb_orig"
    };

    private static readonly HashSet<string> ProtectedTopDirs = new(StringComparer.OrdinalIgnoreCase)
    {
        "build", "sync", BackupRoot, "wanxiang_dicts", "icons"
    };

    private static readonly HashSet<string> RimeIceSharedCnDicts = new(
        RimeIceDictUpdater.DictFiles.Select(f => "cn_dicts/" + f),
        StringComparer.OrdinalIgnoreCase);

    private static readonly Dictionary<string, string> PlainSchemaNames = new(StringComparer.OrdinalIgnoreCase)
    {
        ["stroke"] = "五笔画",
        ["luna_pinyin"] = "明月拼音（繁体）"
    };

    /// <summary>旧版白霜拼音方案包的文件清单（对应历史未记录清单的白霜包 pack.txt，已排除受保护文件与非导入扩展名）</summary>
    private static readonly Dictionary<string,string> LegacyFrostHashes = new(StringComparer.OrdinalIgnoreCase)
    {
        ["opencc/s2t.json"] = "710bb970e406d9c0a3dd33c609248686cf1c5578d064b7b7fc89e70fbb9ea75d",
        ["opencc/TWPhrasesRev.ocd2"] = "5f8526ecc80a352a876fb8a6750111bd78465355b606b502fb018a57ba7e102c",
        ["opencc/HKVariantsRevPhrases.ocd2"] = "0fd9bc1f9e9250224b0737e320a850fc630f37b7c475a1dcb1081416ade13efa",
        ["opencc/TSCharacters.ocd2"] = "85291e0173e972bbca58c848fb90b3bb41c79674cb61a75645e01bd884ad5927",
        ["opencc/STCharacters.ocd2"] = "4c7398b4ceedf9b58b5ea77cdd911bc7807c50c7491111dc9b4073c68ad5a2bb",
        ["opencc/chinese_english.txt"] = "51730e3383a480c3f8bc11ca12972e65babbb7b6c7f489d41c364954552f6e61",
        ["opencc/TWVariantsRev.ocd2"] = "663471398c79400db4485df5e92b709ac174c5e393f4fe0e3d5b02034024d609",
        ["opencc/others.txt"] = "1b6970521ac7271a5af26de12583484b565dd0a0819b50a542139c0a959fe71f",
        ["opencc/tw2t.json"] = "046fbdf089388d11d51e5ac415e82564ff71b6e9add008cce7488e845d798c57",
        ["opencc/t2jp.json"] = "4fb22429d63173715fec30524111ec141c0577b66c9f090513ea8bac4741ad77",
        ["opencc/english_chinese.txt"] = "8f6d9731c1fd2461933539c2f9f7067614e64fd49dba025006376fb169e26f9c",
        ["opencc/emoji.txt"] = "bcff9976943d17d1d8783c9339e89c01d4e1ce57de4f3e56801472488b49c4b0",
        ["opencc/hk2t.json"] = "1e5df53815d42a9ff5a1c6333b3987c072e27a27376d33f1864dc7b302751bb1",
        ["opencc/STPhrases.ocd2"] = "5e8d8289beacc7d4ab7baa7193ebb589f3d5a956449ed9c81ccff431ae503f6e",
        ["opencc/moqi_chaifen.txt"] = "29560e316be7b09d2f6694e9593d6e0237de31726b443169c7ceb5e9ae609df1",
        ["opencc/tw2sp.json"] = "d107837817e7704cec83a9ff7b876c289eb0ae752722c790c9bf967509c9eaa6",
        ["opencc/s2tw.json"] = "67ce1f5aa3d6b21ebb523084b40e66f80bec27bb2dc6b540d44dac2e27f7194e",
        ["opencc/TWVariantsRevPhrases.ocd2"] = "ea51dde3e45fdaf9349473ae19b3567fe5da59b01aeff2f4e9eae50c9baf2c24",
        ["opencc/TWVariants.ocd2"] = "390f07a1867ad56aa60a7af23b6e4b3acc96ea48d893c06ede3dffb1c576c2bc",
        ["opencc/s2twp.json"] = "72d187574510542be608c862d5359d29480ee61f137082df8a06d74f7bcfc79c",
        ["opencc/JPShinjitaiPhrases.ocd2"] = "e3d06b628271327797fa57528a7eef8830f4a1f153e1c5a588f89d77831f7259",
        ["opencc/JPShinjitaiCharacters.ocd2"] = "970d1ff54460ed4ef3c0e7dab7cd176c917ded0aaeef4299e77de32d94995914",
        ["opencc/s2hk.json"] = "3708e756ea01783e9cf6b3cce527580810b3d539b8c7fcc3594dd1517aa05bff",
        ["opencc/chinese_english.json"] = "388ed1e14e3f6d8eeeb8399f96c83af0a8f147368614361a25b8b76235011182",
        ["opencc/TSPhrases.ocd2"] = "edafc46f5c3eca61a754c78e47117e7c73995cacd6c99aadcb8a219d7ae3e53d",
        ["opencc/t2hk.json"] = "a8531beb7430fe1afed0294a893af529c7b7fd2ad41567b5daccb8399c8ef2f0",
        ["opencc/JPVariantsRev.ocd2"] = "9f4fcdd369741ae7421d7e6d906681e133389be88ee146e214ee24c27ab8bab2",
        ["opencc/tw2s.json"] = "fd3e758691a87c9246d081612021c7f9186ce7abe845cd4eff3e7326c300434d",
        ["opencc/jp2t.json"] = "3f9b091520ba0d55ecfe6fca719a672bb2691b1eb9b0c0a43a4aa4326b15fd9e",
        ["opencc/HKVariantsRev.ocd2"] = "87d4483565860dc96ea5af26f0716864966c4600cc03d5dde73b9487d826021a",
        ["opencc/moqi_chaifen_all.txt"] = "c3981371ea1b940ee8bf5df54a3e3d6def101e00d15ea5c8e4e1097b62b572fa",
        ["opencc/hk2s.json"] = "eb651448d8b536d6131e53e254e8ca2c158c9ced50fd55ee88a76e606dd32efa",
        ["opencc/TWPhrases.ocd2"] = "14ce3a5beded4e387f571ff6aa0473d631c02b6e9af019960c87e1cd278640c5",
        ["opencc/HKVariants.ocd2"] = "62750cb79eef18a407030b05bd4abe0e102bec2254d04b2d2310792f44519321",
        ["opencc/moqi_chaifen_all.json"] = "d1dcf08ece8738fac3857ccfe8754868dbe532d2ef19864f595a0d478a318510",
        ["opencc/emoji.json"] = "79fe3b878625d8f96d70aeb6c4d1929ab2a582f8b935d309125b6ccffd799602",
        ["opencc/martian.json"] = "6802624b74b37ece410a1ef4685e74aacaff972adeb060bcbaed2158846ba2e2",
        ["opencc/martian.txt"] = "04d5d186f61bea663613fab400b28e6b9f6bab63595adf8aaab7972105e29858",
        ["opencc/t2tw.json"] = "11495bf144cd932a9568810822a5af0fbba2db9c2e06a2bb2871583423fac24a",
        ["opencc/moqi_chaifen.json"] = "cc245cb866eea7bd642672ed434ade37b62334f4630d0aabd8a6ccd21d66bf93",
        ["opencc/t2s.json"] = "b818534194f27c2d95f01001edb0a5ec49b9050119892cb30a0504bb202cc07c",
        ["opencc/JPVariants.ocd2"] = "e7f9daaa4bee07cbc70a3e186bdb42f2f4fb300df895a1cfd472c4fde0d52831",
        ["cn_dicts_common/chengyu.dict.yaml"] = "ea17e86244acdcce79387f15fe7ee4fa72a7b69cb2dfe9d30a28fdf3d3a001c3",
        ["cn_dicts_common/4jian_no_conflict.dict.yaml"] = "4f69b3d852e9b90b552c920299343db1bc7aee227ed50835afbd0b6e0c4fa67e",
        ["cn_dicts_common/changcijian.dict.yaml"] = "b33b3b71ed6be9e2b75e0b5cd83f0e76532f6e06b2c7dded0a8230d0101dcf89",
        ["cn_dicts_common/jian.dict.yaml"] = "cfe08a58c80c2d2e4521ef58f108c900cb4a1c4127aa73f4b6b2f9b745433795",
        ["cn_dicts_common/changcijian3.dict.yaml"] = "06007c6d88d64ca2ef2018ee11aca1ab33a4f7847bad422c9b01022f372f8cf4",
        ["cn_dicts_common/user.dict.yaml"] = "117d33030ece05908a5dc134da93e58692aaeaf0445a68c359542bd62ceac990",
        ["cn_dicts_common/word.dict.yaml"] = "633c9831c8097f2582043525b5902de8991755bcf851281cbac14329a748f99e",
        ["cn_dicts_cell/food.dict.yaml"] = "1423b4aa5a421145454dff855c0c3a4b2a8540ec3e45dea95ace3870f2996cd7",
        ["cn_dicts_cell/geography.dict.yaml"] = "f78cec3f88f6bbcb8970c6174d68819df16d0f1a7731fa8ecf30f7e15602b956",
        ["cn_dicts_cell/inputmethod.dict.yaml"] = "20008c6997112c269061d45572d353df5b9bd83c47bbd1c5bc35ccf64c7855f6",
        ["cn_dicts_cell/music.dict.yaml"] = "0b5822b6ca5ce738b50bdb524cebc86b74a733cc0afe47426c24ec97b6d65c33",
        ["cn_dicts_cell/computer.dict.yaml"] = "a92fe61d48b53d1d20f1e66be4ca83ac2e8be0caa1fa3f383c5c15de6cb7d5ea",
        ["cn_dicts_cell/media.dict.yaml"] = "028f3513a33290f1d8b97b215775238294a0086af0e7d675a449ba220609f220",
        ["cn_dicts_cell/place.dict.yaml"] = "38dd1c72c4119f47a607fc542c528b54ead9c819cfbd5f7f508f8b4be1aae88b",
        ["cn_dicts_cell/literature.dict.yaml"] = "80d0c4fe33384c2b42f131a6ef464cb3ef7e2523b7e141412bc7afa5ca997e75",
        ["cn_dicts_cell/game.dict.yaml"] = "f14a8646d3cf53ef17c9fe552080f363448c2cac96033a97eedc83e23222e160",
        ["cn_dicts_cell/exthot.dict.yaml"] = "d5f8bda70bb621f82ed85e4e8dbe8386c81effb856ff82ebb5c708d18ae993c1",
        ["cn_dicts_cell/name.dict.yaml"] = "b441604785132741bbdabd4dbacc1efbedff23fc313fd67ccfa9d4f37a467616",
        ["cn_dicts_cell/medication.dict.yaml"] = "f58f41c6167aac2c34fe73f6eeacc00693d27d5adb16b8d977acfd33fa76172f",
        ["cn_dicts_cell/name2.dict.yaml"] = "556cf9fa06032a6b41fb0727eed1e93dd739a6fde6c48a4d90b00a9a9272e5b4",
        ["cn_dicts_cell/history.dict.yaml"] = "ef2a7e08e9d2729d36d1e24cbd3f3444cca1b0eb4fae11cc0e0f925cf1525305",
        ["cn_dicts_cell/chess2.dict.yaml"] = "94c37cc0ace9c67caed6f30866eb06f765aa5a6df31bff8d4f1599ce5b33073f",
        ["cn_dicts_cell/animal.dict.yaml"] = "c57169a197638b25dc550496418ba3e1732ea3fdba981eb566f4b6b98a306479",
        ["cn_dicts_cell/chess.dict.yaml"] = "2233505702dd3223fa7c73ead8f15da3541cd9047516fa834e1e5d7c022b6568",
        ["cn_dicts_cell/idiom.dict.yaml"] = "341d777d4fd077ddb534e47f8ba27a8dd80d085fd0b847548a97a6666d644113",
        ["cn_dicts_cell/sport.dict.yaml"] = "4e48defd9ab1cd99e1a439af7a8e75b95a05a148411f5b8dd2120eaddfed19e4",
        ["cn_dicts_cell/composite.dict.yaml"] = "a5f872f95f07028b5085667dc6ededfd02215e5431d6dfec0efa197e6f6445a3",
        ["cn_dicts_cell/luna.dict.yaml"] = "23a6706dfae9cc6cd850735ef5fbc36a6c3fb20221f47384ca889c5e17a28744",
        ["cn_dicts_cell/shulihua.dict.yaml"] = "87fd06c33065443f68a16ab2faa3f12ec0c42b4cd582a1b18001bc5b599d008e",
        ["cn_dicts_cell/industry_product.dict.yaml"] = "83bac41f9c637d5653772a4a20665cd10f73ac1762cc3a979b236a65a6c8d8e0",
        ["cn_dicts_wb/chars.dict.yaml"] = "c2adeceb8b670d6e33798517a432b479bf657df312eae6b2be88cc1a7eb0ad92",
        ["cn_dicts_wb/words.dict.yaml"] = "fa489d4e9d5d77dde5c631c73aa3731e91032ab9d54c8f3dc5a3169fa00167f2",
        ["cn_dicts/GB18030-2022.dict.yaml"] = "cb1b9cb35eeb06dd04264b87d1312be7141209b118ba811e5298a9fd70e77acd",
        ["cn_dicts/others.dict.yaml"] = "b89363f56ec592480d8d8c010f538a7ab14a5737423c5be58ed523f87a37e258",
        ["cn_dicts/41448.dict.yaml"] = "b2115eae3aea58190424c22825f6aea12f781ae23ea82b62cd951c41f6d576d5",
        ["cn_dicts/base.dict.yaml"] = "db5825b653107eb349627d39ae74833208e06d52eb0231ce10c3bb59b94e4f86",
        ["cn_dicts/corrections.dict.yaml"] = "18161a6286a8751da2cae0777eafba3b8b4957dbacbe31ce2b3bfac90478cc2a",
        ["cn_dicts/ext.dict.yaml"] = "44b78e4feb8a3b302298844061626aa4e2194901b8ed4ee6acec84261b6aa90d",
        ["cn_dicts/8105.dict.yaml"] = "5a6bb545d07140406208728aeed70706e84279daeee132f10b069cd6387a042a",
        ["cn_dicts/tencent.dict.yaml"] = "55b1b1f32980d24a595e8a94a288f7896c84950622a34f2081d1147045ddceb7",
        ["lua/reduce_english_filter.lua"] = "8e54d48fc8b3e736dc416bfabc219ab05def58dc3e05dfa06943a65d3046e567",
        ["lua/corrector.lua"] = "72345d13063bae787b9986980b2ab09eeecc23583bb1f772479c89f6d41ef9b7",
        ["lua/t9_preedit.lua"] = "5cc4b77f35f2aee89edb3c28ccd8249225f7938f88066b7f2e5f1b1db3f70849",
        ["lua/en_spacer.lua"] = "29fdc5fc80de2c22b3e245c1dcf68ea3698598e000b9e702e3dacdb233c1d084",
        ["lua/unicode.lua"] = "d5ab0cfe8a168054ccb4c83d72b4b111a70fe5f93d58f69f9079b9ab010ee0d7",
        ["lua/number_translator.lua"] = "3baa0bc8cad962e31f1d453c69b096fdeca62027c71f7c1b7585a5e5a2698aca",
        ["lua/force_gc.lua"] = "f7d81ed64bec582902ececb28984a2ef6bc92e7f0e05c835ceb3726a8a53e005",
        ["lua/select_character.lua"] = "1cae7cdef89957ff1d32e49a68cfa43f2843668119aebfc3123733de225e46fc",
        ["lua/aux_lookup_filter.lua"] = "99478fa3c93be8c438f0eed49a6cef0d7bffcb108219f44587c96fffca517ce0",
        ["lua/debuger.lua"] = "833af467f40a6c84332788ae0e8ab18b761da5d81972b6f35492f5ec6ce15a65",
        ["lua/v_filter.lua"] = "6eaa3500db026aaa7f170467f38639ad4722d2a2a38eca8ffa59dc4af625f0a0",
        ["lua/cn_en_spacer.lua"] = "e86db835af06561b8d3bc90b15b88f81d1d187f49ae99d353af401eb09bd2f2e",
        ["lua/autocap_filter.lua"] = "8b1cb8d836d0e544cc63278f31ab0c6e32a877083972535aa88049b4a6b37663",
        ["lua/date_translator.lua"] = "e618d7ff9ef4cb1262b44e31904dcd3bc712884e4f6e5daac5d38114e6351884",
        ["lua/search.lua"] = "ba4c95c0c1f76aed4efe4653f8bae4fda0be9312a44433d80d2197136c653744",
        ["lua/lunar.lua"] = "c3240878a2d44b52dc19b53c012f5d5fbadcc86e23d8ec16e15a8cf980c25a77",
        ["lua/is_in_user_dict.lua"] = "48ec0d1cb5ec11c06ea821ae42c13ebc610832c5bf3d1281e9a95179b0fcb824",
        ["lua/moqi_stroke.lua"] = "f2c9bb34d6b7247cb2ba86af8f3e877898671b1427133958603cc3860ccb1665",
        ["lua/calc_translator.lua"] = "e772a2b152d4d031b0c92967f1689596c176dc14b3edb6193a7152afa11eeb09",
        ["lua/long_word_filter.lua"] = "f024cec6fe1a0e3396eac7450dc41f8e6df13c6735ba64615778e3416dcfcd81",
        ["lua/pin_cand_filter.lua"] = "37a87d9c57a6f80ae4a2d4d68f57f5dec43787a50aed92277e0eb569834c4837",
        ["lua/calculator.lua"] = "c17bbfcdd8bcb256f3df3610dfa8d846b0c096ac7caaa9b7cf4d65540a57c2dc",
        ["lua/cold_word_drop/hide_words.lua"] = "ed5f33580994938de1570e99bacb98a0218b2bde46f310185b709eaa94103d6a",
        ["lua/cold_word_drop/debug_checker.lua"] = "e485a62613a37c21e34db3eb68d679862813fa71172cacf9bd53cf0015719c80",
        ["lua/cold_word_drop/turndown_freq_words.lua"] = "60efe33feae59d52560f6b761b2bc4c5005e6b9245f8caa380a0e459bf837ea6",
        ["lua/cold_word_drop/filter.lua"] = "d5469caf8a38493ce4079fd6e745a7521ab35bb4040f12aa94472f783de8b23a",
        ["lua/cold_word_drop/processor.lua"] = "5f0243e0398cf413a82baeaeec80b7f36d75b755382aeb8611ce21affa61c106",
        ["lua/cold_word_drop/drop_words.lua"] = "c16144a30a0942b6394b443ff1c4f890b931fe76c13e4dd3b9e52057d6a512a2",
        ["lua/cold_word_drop/string.lua"] = "a5a14665aaa0ba5c81b12da2e1bdf1e5bf0ce12fe754754ccf77f6e90ae35973",
        ["lua/cold_word_drop/metatable.lua"] = "ef67b7e498a391f836b13ff411cc35ddba43c012cee3ad5f941ff35994f7d5d6",
        ["lua/cold_word_drop/debugtool.lua"] = "7bdef824a72236a2512bd770e64f3545d33758925af4fa92493d51ff01a83890",
        ["lua/aux_code/log.lua"] = "ab9e9750d9e93b03147ec5951db5aced81fea621688a719c4b279bb082b7695d",
        ["lua/aux_code/moqi_aux_code.txt"] = "2c8976793b99b2a033b7c0c2bd40ee03cd517fc7962ada8c0ceebf90f3fa8db4",
        ["en_dicts/cn_en_ziguang.txt"] = "ada4bb4491224961bc5574e55303bc9923523d4940c88bd9001cebedf112e9cf",
        ["en_dicts/cn_en.txt"] = "9ac6ee7628d1ad9348f5d7a89bce95bcd2c03b889e9301303b27381b3e93480a",
        ["en_dicts/cn_en_sogou.txt"] = "ded6e67752447fea127140a5049efd4870d4673deaf56110be30852e4c3c6780",
        ["en_dicts/en.dict.yaml"] = "67dfaaeeee2c32e4fab549c40f16296bf59c95b682246888f14301aca9c6d1dd",
        ["en_dicts/cn_en_flypy.txt"] = "57320b5165e5e3766c7c79f5ec2a711b37c5131a3bc89ab65dc85b8b1c55225a",
        ["en_dicts/en_ext.dict.yaml"] = "78addbe6525b84c99a1d576c9d8fec2684ec7df7fb2ab47990471f8ec1d5f533",
        ["en_dicts/cn_en_abc.txt"] = "d3d80e868d74a8c96acce9f82434d173974496047e85979d9fdef0539b36bede",
        ["en_dicts/cn_en_double_pinyin.txt"] = "dc2b8f3212ac349e1b0cfbbc7ff9f890ebd53123901f89d2e80c9fa3dd493443",
        ["en_dicts/cn_en_mspy.txt"] = "b546fdac1616da289965ee1fb48ef8195d1ab396d6ad9b5a158a727aeca3c780",
        ["symbols_v.yaml"] = "359e1b9076586e7399a77fe2fc4ce3eed6c0bfb1072da17f2e2b29aa3bae38bc",
        ["rime_frost.schema.yaml"] = "ed70f7668ea71056940296ef85110ad23e0c5422a64b29a25df6203f50250a43",
        ["rime_frost_double_pinyin_ziguang.schema.yaml"] = "2d2fa90cfdf7489ee36a3e6efa22c2efdff5b77e919cd496219183740d1b7f2d",
        ["cangjie5.dict.yaml"] = "ed6be3a21a7929bf9378cf7455b2896c1f91e71baa280f24bc8692579db54ebd",
        ["cangjie5_express.schema.yaml"] = "674aa262e71cc51d19e7db423f8cd060ff392887f7efb086c2611e7c66da90bc",
        ["rime_frost_stroke_t9.schema.yaml"] = "83ef90da58e2c4d56493b020a6e77c081f57ca5c835eb077cb3da3f1b2416c83",
        ["radical_pinyin.schema.yaml"] = "00625c226eec7a61e0782c2d4c8a351b355b1260bd788c458cc59c8a38d543f7",
        ["bopomofo.schema.yaml"] = "b98e3fbd6f63a3c8a2aeb5a81727a22f7b25c869c0e8b328af2565a8cae7c4f7",
        ["melt_eng_algebra.yaml"] = "6624d6d568093820be3ceb1ff3e4bf87e71cb04c6bbcc72ca0d22dfabbd192a9",
        ["stroke.schema.yaml"] = "cddbbed314503f5cba657cb90869d51b2a8a9b6e623b52c871f71083b3ad7deb",
        ["bopomofo_tw.schema.yaml"] = "ef570ad2ea771b34edebd7cd71f66a460651b858edb9160b4c195d8ef5876fdd",
        ["melt_eng.dict.yaml"] = "e23bd4ea294d5e04e7b50fbd160fb253e489f44f28c2b8911af276d96db04973",
        ["rime_frost_wubi86.dict.yaml"] = "fe92d92eef1c6f6c89cb28919b4451013f8ec5f02a816814c5c6485bc267dbcb",
        ["radical_pinyin.dict.yaml"] = "bb86e942591886a5c04354e848a0386a0d009cab81f923023a170362ffdc26e1",
        ["zh-moqi.gram"] = "7b9a593ce9f58bd538048cef11f825c3cd86307030552726d58785dd87d98ae9",
        ["bopomofo_express.schema.yaml"] = "7c19d1bd857acdd7b8df0a6d8c6bc129e3f3280831e39bd35a3cb8ada10734e3",
        ["rime_frost_moqi_single_xh.schema.yaml"] = "5e5dad8be350a6c0610cb248b8ad902b4b25b95e46055c3e31c340eced5f9d5d",
        ["stroke.dict.yaml"] = "db0b3459545f0299728e14271431b025b58ea530f4d5bf49b7a89dcaf2b9650b",
        ["rime_frost_double_pinyin_sogou.schema.yaml"] = "7e13b285d9b267c021ff6a0d7775559e0d7709f376d7d676462d93a977f744bd",
        ["radical_pinyin_algebra.yaml"] = "9a4d80b93c9e9ba5687dc1a6c2821010d2e799486339632d91c123a8b75e8ecf",
        ["rime_frost_double_pinyin.schema.yaml"] = "a02c2a9b23db4441da08d9f22906d9892388988b7af25ca6584ade9750970f58",
        ["melt_eng_algebra_common.yaml"] = "821e7e80e889f5e51983364d4e81cd96975f236aaf65639b93603c64a1207ee5",
        ["luna_pinyin.dict.yaml"] = "b29382382d2c036f1d5f3e67fe977de3bc3aa868eae64169fd1478b1e2f7ca26",
        ["rime_frost.dict.yaml"] = "962db9bfbcc4ba0aa18e5c6aab4c5c8ad72d4cb9cdc192738079db79da0fc63e",
        ["melt_eng_t9.schema.yaml"] = "5317efc0fed25c7b6b5fbe769f8ae16d2e6b8e40276a95d2a6452a3de3ed3a64",
        ["rime_frost_14key.schema.yaml"] = "f041ef55d269a724ef299d9df125c8fa4c2ae84073db54ea5752b2a8db7010f8",
        ["rime_frost_moqi_single_xh.dict.yaml"] = "0b3f6dd2e1ba3829e38e48a8438ef16de9cd93980c77a39e77976aa0245ebea4",
        ["rime_frost_t9.schema.yaml"] = "17e0c9d838bc6cab199eb25bfe392ee44974aecb19ed5446a29716257dbd979c",
        ["rime_frost_aux.schema.yaml"] = "da7fb6962b6bb882241266005670e061823563bb2774c4c102776ec61888c8ae",
        ["rime_frost_wubi86.schema.yaml"] = "8bb055a87a63d40333921472fddf5898b2d4f4999178fba3672826aaac0f138e",
        ["punctuation.yaml"] = "d6f89592149098f0a2d0ed3e5c83f49adb6226cdf1d967b0bc0d293f4e5c496a",
        ["melt_eng.schema.yaml"] = "096337d6d74bf204f981cd154dad70dcfb9e6ef481a05132d91233347c68a1ef",
        ["rime_frost_double_pinyin_flypy.schema.yaml"] = "e8a11757ae1226515488508799dae6da1b4f687c3fc0003249f9259ce5dc5507",
        ["rime_frost_double_pinyin_abc.schema.yaml"] = "f2534c67f42f4d5d541604641d5ab6f6679cdb91bb7f9c3a22ef92af3ad4ebb6",
        ["symbols.yaml"] = "f12ee3a61bb9739c29fe6ba12890c5c9c50ca38f63ce9c85e1a16e223ae0b04f",
        ["essay.txt"] = "24a536267efc0b6c732d647415f13fe72ae8dd6b862410b734d2dfc41ff9ba21",
        ["rime_frost_aux.dict.yaml"] = "4856e1955ca6cc1eec04ae23a8235a6e47eee5e761333d9007e836e49d590e3b",
        ["cangjie5.schema.yaml"] = "302edc73029942b1f76515c3c44025ce3e067501d6f07ff02648979087fe2474",
        ["rime_frost_double_pinyin_mspy.schema.yaml"] = "2699322fb25dae7d8b702ad5a3d2d1b95ceee732c7efac808dc861661e86013c",
        ["key_bindings.yaml"] = "5c484257cccbab899bc874dfeb9257ce7190c99fee3abc33321767c8dac56af9",
    };
    internal static readonly string[] LegacyRimeFrostFileList = LegacyFrostHashes.Keys.ToArray();

    internal static readonly HashSet<string> LegacyRimeFrostFiles =
        new(LegacyRimeFrostFileList, StringComparer.OrdinalIgnoreCase);

    internal static readonly HashSet<string> LegacyRimeFrostSignatures = new(StringComparer.OrdinalIgnoreCase)
    {
        "rime_frost.schema.yaml",
        "rime_frost_double_pinyin.schema.yaml",
        "rime_frost_double_pinyin_flypy.schema.yaml",
        "rime_frost_double_pinyin_abc.schema.yaml",
        "rime_frost_double_pinyin_mspy.schema.yaml",
        "rime_frost_double_pinyin_sogou.schema.yaml",
        "rime_frost_double_pinyin_ziguang.schema.yaml",
        "rime_frost_14key.schema.yaml",
        "rime_frost_t9.schema.yaml",
        "rime_frost_stroke_t9.schema.yaml",
        "rime_frost_wubi86.schema.yaml",
        "rime_frost_moqi_single_xh.schema.yaml",
        "rime_frost_aux.schema.yaml"
    };

    private static readonly HashSet<string> LegacyFrostSchemaIds = new(
        LegacyRimeFrostSignatures.Select(s => s[..^SchemaSuffix.Length]),
        StringComparer.OrdinalIgnoreCase);

    private static readonly Regex StemBranchRegex = new(@"[-_ ]?(main|master)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex StemVersionRegex = new(@"[-_ ]?v?\d+(?:\.\d+)*(?:[-_ ]?[a-z0-9]+)?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex StemNonWordRegex = new(@"[^A-Za-z0-9\u4e00-\u9fa5]+", RegexOptions.CultureInvariant);
    private static readonly Regex ZipBranchSuffixRegex = new(@"[-_ ](main|master)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

    private static readonly string[] VariantKeywords =
        ["double_pinyin", "_t9", "_14key", "_18key", "stroke", "express", "_tw", "_aux"];

    internal static string NormalizeRelPath(string? path)
    {
        if (string.IsNullOrWhiteSpace(path)) return "";
        var parts = path.Replace('\\', '/')
            .Split('/', StringSplitOptions.RemoveEmptyEntries)
            .Where(s => s != ".");
        return string.Join('/', parts);
    }

    private static string ToOsPath(string baseDir, string relPath) =>
        Path.Combine(baseDir, relPath.Replace('/', Path.DirectorySeparatorChar));

    private static string Sha256Hex(byte[] bytes) =>
        Convert.ToHexString(SHA256.HashData(bytes)).ToLowerInvariant();

    private static string Sha256File(string filePath)
    {
        using var fs = File.OpenRead(filePath);
        return Convert.ToHexString(SHA256.HashData(fs)).ToLowerInvariant();
    }

    private static string? ResolveSharedDir(string? sharedDir)
    {
        if (!string.IsNullOrWhiteSpace(sharedDir)) return sharedDir;
        var eng = Paths.FindEngineDir();
        return string.IsNullOrWhiteSpace(eng) ? null : Path.Combine(eng, "data");
    }

    /// <summary>设备自身的状态、菜单、个人数据与包管理元数据，绝不从方案包覆盖</summary>
    internal static bool IsProtected(string path)
    {
        var norm = NormalizeRelPath(path);
        if (norm.Length == 0) return true;
        var segments = norm.Split('/');
        var top = segments[0];
        var name = segments[^1];

        if (ProtectedExactPaths.Contains(norm) || ProtectedTopDirs.Contains(top))
            return true;

        if (segments.Any(s => s.EndsWith(".userdb", StringComparison.OrdinalIgnoreCase) ||
                              s.Contains(".userdb.", StringComparison.OrdinalIgnoreCase)))
            return true;

        if (name.StartsWith("custom_phrase", StringComparison.OrdinalIgnoreCase) &&
            name.EndsWith(".txt", StringComparison.OrdinalIgnoreCase))
            return true;

        if (name.StartsWith(".ifboard_", StringComparison.OrdinalIgnoreCase) ||
            name.EndsWith(SafeFileReplacer.TempSuffix, StringComparison.OrdinalIgnoreCase) ||
            name.EndsWith(SafeFileReplacer.OldSuffix, StringComparison.OrdinalIgnoreCase))
            return true;

        return false;
    }

    /// <summary>移除方案包时绝不删除的个人数据与自定义配置</summary>
    internal static bool IsPersonalData(string path)
    {
        var norm = NormalizeRelPath(path);
        if (IsProtected(norm)) return true;
        var slash = norm.LastIndexOf('/');
        var name = slash >= 0 ? norm[(slash + 1)..] : norm;
        return name.EndsWith(".custom.yaml", StringComparison.OrdinalIgnoreCase) ||
               name.Equals("user.dict.yaml", StringComparison.OrdinalIgnoreCase);
    }

    private static bool IsTouchOnlyId(string schemaId) =>
        SchemaCatalogService.IsTouchOnlySchema(new SchemaCatalogService.CatalogSchemaEntry
        {
            Id = schemaId,
            Name = schemaId
        });

    /// <summary>方案显示名（优先简体别名、方案 YAML 内 name 字段、目录名称，最后回退 ID）</summary>
    public static string DisplaySchemaName(
        string schemaId,
        string? rimeDir = null,
        string? sharedDir = null,
        IReadOnlyList<SchemaCatalogService.CatalogSchemaEntry>? catalogOverride = null)
    {
        if (string.IsNullOrWhiteSpace(schemaId)) return "";
        if (PlainSchemaNames.TryGetValue(schemaId, out var plain)) return plain;

        var userDir = rimeDir ?? Paths.RimeUserDir;
        var userSchema = Path.Combine(userDir, schemaId + SchemaSuffix);
        if (SchemaCatalogService.ReadSchemaName(userSchema) is { Length: > 0 } fromUser)
            return fromUser == "朙月拼音" ? PlainSchemaNames["luna_pinyin"] : fromUser;

        var shared = ResolveSharedDir(sharedDir);
        if (!string.IsNullOrWhiteSpace(shared))
        {
            var sharedSchema = Path.Combine(shared, schemaId + SchemaSuffix);
            if (SchemaCatalogService.ReadSchemaName(sharedSchema) is { Length: > 0 } fromShared)
                return fromShared == "朙月拼音" ? PlainSchemaNames["luna_pinyin"] : fromShared;
        }

        if (RimeSchemaCatalog.Find(schemaId) is { } builtin)
            return builtin.Name;

        var catalog = catalogOverride ?? SchemaCatalogService.LoadCatalog();
        var catName = catalog.FirstOrDefault(c => c.Id.Equals(schemaId, StringComparison.OrdinalIgnoreCase))?.Name;
        if (!string.IsNullOrWhiteSpace(catName)) return catName;

        return schemaId;
    }

    /// <summary>
    /// 电脑端在方案包勾选窗里展示的可选方案：默认过滤掉未启用的触屏专用方案（九键、14 键等），
    /// 若某个触屏方案已在当前启用列表中则仍展示以便用户停用；全部被过滤时回退展示原列表。
    /// </summary>
    public static List<string> SelectableSchemasForDesktop(
        IReadOnlyList<string> packSchemas,
        IReadOnlyCollection<string>? currentEnabled = null)
    {
        if (packSchemas.Count == 0) return [];
        var enabledSet = currentEnabled != null
            ? new HashSet<string>(currentEnabled, StringComparer.OrdinalIgnoreCase)
            : new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        var desktop = packSchemas
            .Where(id => !IsTouchOnlyId(id) || enabledSet.Contains(id))
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToList();

        return desktop.Count > 0
            ? desktop
            : packSchemas.Distinct(StringComparer.OrdinalIgnoreCase).ToList();
    }

    /// <summary>导入方案包后默认只勾选 1 套主方案（优先桌面可用主方案）</summary>
    public static string? DefaultSchemaToEnable(IReadOnlyList<string> schemas, string sourceFileName = "")
    {
        if (schemas.Count == 0) return null;
        var candidates = SelectableSchemasForDesktop(schemas);
        if (candidates.Count == 1) return candidates[0];

        var stem = NormalizePackStem(sourceFileName);
        if (stem.Length > 0)
        {
            var exact = candidates.FirstOrDefault(id => id.Equals(stem, StringComparison.OrdinalIgnoreCase));
            if (exact != null) return exact;

            var pref = candidates
                .Where(id => id.Length >= 4 && stem.StartsWith(id.ToLowerInvariant(), StringComparison.Ordinal))
                .OrderByDescending(id => id.Length)
                .FirstOrDefault();
            if (pref != null) return pref;
        }

        // 若某方案 ID 是包内其他多个方案的前缀（如 rime_frost -> rime_frost_double_pinyin 等），视为该包主方案
        var bestRoot = candidates
            .Select(id => new
            {
                Id = id,
                Score = candidates.Count(other =>
                    !other.Equals(id, StringComparison.OrdinalIgnoreCase) &&
                    other.StartsWith(id + "_", StringComparison.OrdinalIgnoreCase))
            })
            .Where(x => x.Score > 0)
            .OrderByDescending(x => x.Score)
            .ThenBy(x => x.Id.Length)
            .ThenBy(x => x.Id, StringComparer.OrdinalIgnoreCase)
            .FirstOrDefault();
        if (bestRoot != null) return bestRoot.Id;

        var primaryCandidate = candidates.FirstOrDefault(id =>
        {
            var lower = id.ToLowerInvariant();
            return RimeSchemaCatalog.Find(id) == null &&
                   !VariantKeywords.Any(k => lower.Contains(k, StringComparison.Ordinal));
        });
        return primaryCandidate ?? candidates[0];
    }

    /// <summary>
    /// 导入完成弹出方案选择器时的初始勾选集合：
    /// · 首次导入该包：默认仅勾选 1 套推荐主方案（可由用户继续多选）；
    /// · 重装已导入包且之前已手选过该包方案：保留原有手选方案。
    /// </summary>
    public static HashSet<string> InitialSelectionAfterImport(
        IReadOnlyList<string> packSchemas,
        IReadOnlyCollection<string> currentEnabled,
        string? defaultSchema,
        bool reimport = false)
    {
        var packSet = new HashSet<string>(packSchemas, StringComparer.OrdinalIgnoreCase);
        var selected = currentEnabled.Where(packSet.Contains).ToHashSet(StringComparer.OrdinalIgnoreCase);
        if (reimport && selected.Count > 0) return selected;
        var first = !string.IsNullOrWhiteSpace(defaultSchema) && packSet.Contains(defaultSchema)
            ? defaultSchema : DefaultSchemaToEnable(packSchemas);
        if (!string.IsNullOrWhiteSpace(first)) selected.Add(first);
        return selected;
    }

    /// <summary>将某个方案包内的勾选状态合并到全局启用列表；保留包外所有手选方案顺序，结果为空时返回 null</summary>
    public static List<string>? ApplyPackSelection(
        IReadOnlyList<string> currentEnabled,
        IEnumerable<string> packSchemas,
        ISet<string> chosenFromPack)
    {
        var packList = packSchemas.Where(s => !string.IsNullOrWhiteSpace(s)).ToList();
        var packSet = new HashSet<string>(packList, StringComparer.OrdinalIgnoreCase);
        var chosen = new HashSet<string>(
            chosenFromPack.Where(id => packSet.Contains(id)),
            StringComparer.OrdinalIgnoreCase);

        var next = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        // 先按原顺序保留非本包方案以及本包仍被勾选的方案
        foreach (var id in currentEnabled)
        {
            if (string.IsNullOrWhiteSpace(id)) continue;
            if (!packSet.Contains(id) || chosen.Contains(id))
            {
                if (seen.Add(id)) next.Add(id);
            }
        }

        // 再追加本包中新勾选的方案
        foreach (var id in packList)
        {
            if (chosen.Contains(id) && seen.Add(id))
                next.Add(id);
        }

        return next.Count > 0 ? next : null;
    }

    /// <summary>更新指定方案包的启用方案（只改 default.custom.yaml 的 schema_list，保留手选方案与无关设置）</summary>
    public static PackSelectionOutcome UpdatePackEnabledSchemas(
        ImportedPack pack,
        ISet<string> chosenFromPack,
        string? rimeDir = null,
        string? sharedDir = null,
        IReadOnlyList<string>? fallbackCurrentEnabled = null)
    {
        var userDir = rimeDir ?? Paths.RimeUserDir;
        var current = RimeConfigService.LoadEnabledSchemas(userDir, sharedDir);
        if (current.Count == 0 && fallbackCurrentEnabled is { Count: > 0 })
            current = [.. fallbackCurrentEnabled];

        var next = ApplyPackSelection(current, pack.Schemas, chosenFromPack);
        if (next == null)
            return new PackSelectionOutcome([], "至少保留一个输入方案，请先启用其他方案");

        if (next.SequenceEqual(current, StringComparer.Ordinal))
            return new PackSelectionOutcome(next);

        if (!RimeConfigService.SaveEnabledSchemas(next, userDir))
            return new PackSelectionOutcome([], "检测到自定义配置，请在 default.custom.yaml 中手动调整 schema_list");

        return new PackSelectionOutcome(next);
    }

    /// <summary>一键停用指定方案包内的全部方案（不删除文件，至少保留一套其他方案）</summary>
    public static PackSelectionOutcome DisablePackSchemas(
        ImportedPack pack,
        string? rimeDir = null,
        string? sharedDir = null,
        IReadOnlyList<string>? fallbackCurrentEnabled = null) =>
        UpdatePackEnabledSchemas(pack, new HashSet<string>(StringComparer.OrdinalIgnoreCase), rimeDir, sharedDir, fallbackCurrentEnabled);

    private static string NormalizePackStem(string? fileName)
    {
        if (string.IsNullOrWhiteSpace(fileName)) return "";
        var baseName = Path.GetFileName(fileName.Trim());
        if (baseName.EndsWith(".zip", StringComparison.OrdinalIgnoreCase))
            baseName = baseName[..^4];
        if (baseName.EndsWith(SchemaSuffix, StringComparison.OrdinalIgnoreCase))
            baseName = baseName[..^SchemaSuffix.Length];
        else if (baseName.EndsWith(".yaml", StringComparison.OrdinalIgnoreCase))
            baseName = baseName[..^5];

        baseName = baseName.Trim();
        if (baseName.Length == 0) return "";
        baseName = StemBranchRegex.Replace(baseName, "");
        baseName = StemVersionRegex.Replace(baseName, "");
        baseName = StemNonWordRegex.Replace(baseName, "_");
        return baseName.Trim('_').ToLowerInvariant();
    }

    private static string DerivePackName(string sourceFileName, IReadOnlyList<string> schemas, string rootDir)
    {
        if (schemas.Any(id => LegacyFrostSchemaIds.Contains(id)))
        {
            var stem = NormalizePackStem(sourceFileName);
            if (stem.Length == 0 || stem.Contains("frost", StringComparison.OrdinalIgnoreCase) ||
                sourceFileName.Contains("白霜", StringComparison.Ordinal))
            {
                return LegacyRimeFrostName;
            }
        }

        var cleanFile = string.IsNullOrWhiteSpace(sourceFileName) ? "" : Path.GetFileName(sourceFileName.Trim());
        if (cleanFile.EndsWith(SchemaSuffix, StringComparison.OrdinalIgnoreCase))
        {
            var id = cleanFile[..^SchemaSuffix.Length];
            return SchemaCatalogService.ReadSchemaName(Path.Combine(rootDir, id + SchemaSuffix)) ?? id;
        }
        if (cleanFile.EndsWith(".zip", StringComparison.OrdinalIgnoreCase))
        {
            var stripped = ZipBranchSuffixRegex.Replace(cleanFile[..^4], "").Trim();
            if (stripped.Length > 0) return stripped;
        }

        var primary = DefaultSchemaToEnable(schemas, sourceFileName);
        if (!string.IsNullOrWhiteSpace(primary))
            return SchemaCatalogService.ReadSchemaName(Path.Combine(rootDir, primary + SchemaSuffix)) ?? primary;

        return cleanFile.Length > 0 ? cleanFile : "导入方案包";
    }

    private static bool IsSamePack(ImportedPack existing, string newName, string sourceFileName, IReadOnlyList<string> newSchemas)
    {
        var newSet = new HashSet<string>(newSchemas, StringComparer.OrdinalIgnoreCase);
        var oldSet = new HashSet<string>(existing.Schemas, StringComparer.OrdinalIgnoreCase);
        if (newSet.Count > 0 && newSet.SetEquals(oldSet)) return true;

        var newIsFrost = newSet.Any(id => LegacyFrostSchemaIds.Contains(id));
        var oldIsFrost = existing.Id.Equals(LegacyRimeFrostId, StringComparison.OrdinalIgnoreCase) ||
                         oldSet.Any(id => LegacyFrostSchemaIds.Contains(id));
        if (newIsFrost && oldIsFrost) return true;

        var a = NormalizePackStem(string.IsNullOrWhiteSpace(existing.SourceFileName) ? existing.Name : existing.SourceFileName);
        var b = NormalizePackStem(string.IsNullOrWhiteSpace(sourceFileName) ? newName : sourceFileName);
        return a.Length > 0 && a.Equals(b, StringComparison.OrdinalIgnoreCase) && newSet.Overlaps(oldSet);
    }

    private static List<ImportedPack> LoadStoredPacks(string userDir)
    {
        var path = Path.Combine(userDir, PacksManifest);
        if (!File.Exists(path)) return [];
        try
        {
            var raw = File.ReadAllText(path, Encoding.UTF8).TrimStart('\uFEFF');
            var store = JsonSerializer.Deserialize<ImportedPacksStore>(raw, PackJsonOptions);
            return store?.Packs ?? [];
        }
        catch
        {
            return [];
        }
    }

    internal static void SaveStoredPacks(string userDir, List<ImportedPack> packs)
    {
        var path = Path.Combine(userDir, PacksManifest);
        var text = JsonSerializer.Serialize(new ImportedPacksStore { Version = 1, Packs = packs }, PackJsonOptions);
        SafeFileReplacer.WriteTextAtomically(path, text);
    }

    /// <summary>列出所有已导入的方案包（自动兼容未记录清单的旧版白霜拼音方案包）</summary>
    public static List<ImportedPack> ListImportedPacks(
        string? rimeDir = null,
        string? sharedDir = null,
        IReadOnlyList<SchemaCatalogService.CatalogSchemaEntry>? catalogOverride = null)
    {
        var userDir = rimeDir ?? Paths.RimeUserDir;
        if (!Directory.Exists(userDir)) return [];

        var stored = new List<ImportedPack>();
        foreach (var pack in LoadStoredPacks(userDir))
        {
            var presentSchemas = pack.Schemas
                .Where(id => File.Exists(Path.Combine(userDir, id + SchemaSuffix)))
                .Distinct(StringComparer.OrdinalIgnoreCase)
                .ToList();
            if (presentSchemas.Count == 0 && !pack.Files.Any(f =>
                {
                    var rel = NormalizeRelPath(f.Path);
                    return rel.Length > 0 && File.Exists(ToOsPath(userDir, rel));
                })) continue;

            stored.Add(new ImportedPack
            {
                Id = pack.Id,
                Name = pack.Name,
                SourceFileName = pack.SourceFileName,
                ImportedAtMs = pack.ImportedAtMs,
                Schemas = presentSchemas,
                Files = pack.Files,
                BackupDir = pack.BackupDir,
                Legacy = pack.Legacy
            });
        }

        var hasFrostPack = stored.Any(p =>
            p.Id.Equals(LegacyRimeFrostId, StringComparison.OrdinalIgnoreCase) ||
            p.Schemas.Any(id => LegacyFrostSchemaIds.Contains(id)));

        var legacyFrost = hasFrostPack ? null : DetectLegacyRimeFrostPack(userDir, stored);
        if (legacyFrost != null) stored.Add(legacyFrost);
        return stored;
    }

    /// <summary>兼容旧版白霜包：根据 pack.txt 文件清单检测磁盘上残留/已装的旧白霜方案包</summary>
    internal static ImportedPack? DetectLegacyRimeFrostPack(
        string userDir,
        IReadOnlyList<ImportedPack>? existingPacks = null)
    {
        if (!Directory.Exists(userDir)) return null;
        if (!LegacyRimeFrostSignatures.Any(sig => File.Exists(Path.Combine(userDir, sig))))
            return null;

        var ownedByOtherPacks = new HashSet<string>(
            (existingPacks ?? []).SelectMany(p => p.Schemas),
            StringComparer.OrdinalIgnoreCase);

        var presentFiles = LegacyRimeFrostFileList
            .Where(rel => File.Exists(ToOsPath(userDir, rel)))
            .Select(rel => new ImportedPackFile
            {
                Path = rel,
                Sha256 = LegacyFrostHashes[rel],
                ExistedBefore = false,
                BackupRelPath = null
            })
            .ToList();

        var presentSchemas = presentFiles
            .Select(f => f.Path)
            .Where(p => !p.Contains('/') && p.EndsWith(SchemaSuffix, StringComparison.OrdinalIgnoreCase))
            .Select(p => p[..^SchemaSuffix.Length])
            .Where(id => !PackHelperOnly.Contains(id) && !ownedByOtherPacks.Contains(id))
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .OrderBy(id => id, StringComparer.OrdinalIgnoreCase)
            .ToList();

        if (presentSchemas.Count == 0) return null;

        return new ImportedPack
        {
            Id = LegacyRimeFrostId,
            Name = LegacyRimeFrostName,
            SourceFileName = "rime-frost",
            ImportedAtMs = 0L,
            Schemas = presentSchemas,
            Files = presentFiles,
            BackupDir = null,
            Legacy = true
        };
    }

    private static string UniqueBackupDir(string userDir)
    {
        var baseName = DateTime.Now.ToString("yyyyMMdd-HHmmss", CultureInfo.InvariantCulture);
        var candidate = Path.Combine(userDir, BackupRoot, baseName);
        var idx = 1;
        while (Directory.Exists(candidate) || File.Exists(candidate))
        {
            candidate = Path.Combine(userDir, BackupRoot, $"{baseName}_{idx}");
            idx++;
        }
        return candidate;
    }

    // ---------------------------------------------------------------- 导入与安全回滚

    /// <summary>从本地 .zip 方案包或单个 .yaml / .schema.yaml 导入方案并记录方案包清单</summary>
    public static ImportPackResult ImportFromFile(
        string sourcePath,
        string? rimeDir = null,
        Action<string>? onBeforeWrite = null)
    {
        if (string.IsNullOrWhiteSpace(sourcePath) || !File.Exists(sourcePath))
            throw new FileNotFoundException("找不到要导入的方案文件。", sourcePath);

        var targetDir = rimeDir ?? Paths.RimeUserDir;
        var staging = Path.Combine(Path.GetTempPath(), $"ifb-import-schema-{Guid.NewGuid():N}");
        Directory.CreateDirectory(staging);

        try
        {
            if (sourcePath.EndsWith(".zip", StringComparison.OrdinalIgnoreCase))
            {
                ExtractZipSafely(sourcePath, staging);
            }
            else
            {
                var name = Path.GetFileName(sourcePath);
                if (!AllowedExtensions.Contains(Path.GetExtension(name)))
                    throw new InvalidOperationException("只支持导入 .zip 方案包或 .schema.yaml / .yaml 文件。");
                File.Copy(sourcePath, Path.Combine(staging, name), overwrite: true);
            }

            return InstallFromStaging(staging, targetDir, Path.GetFileName(sourcePath), onBeforeWrite);
        }
        finally
        {
            try { if (Directory.Exists(staging)) Directory.Delete(staging, recursive: true); } catch { }
        }
    }

    private static void ExtractZipSafely(string zipPath, string destDir)
    {
        var rootFull = Path.GetFullPath(destDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)
                       + Path.DirectorySeparatorChar;
        long total = 0;
        var count = 0;
        var buf = new byte[64 * 1024];

        using var zip = ZipFile.OpenRead(zipPath);
        foreach (var e in zip.Entries)
        {
            if (string.IsNullOrEmpty(e.Name) || e.FullName.EndsWith('/') || e.FullName.EndsWith('\\'))
                continue;

            var dest = Path.GetFullPath(Path.Combine(destDir, e.FullName.Replace('\\', '/')));
            if (!dest.StartsWith(rootFull, StringComparison.OrdinalIgnoreCase))
                throw new InvalidDataException($"方案包里包含不安全路径：{e.FullName}");

            if (!AllowedExtensions.Contains(Path.GetExtension(dest)) &&
                !Path.GetFileName(dest).Equals("rime_ice.dict.yaml.ifb_orig", StringComparison.OrdinalIgnoreCase))
                continue;

            if (++count > MaxFiles)
                throw new InvalidDataException("方案包里的文件数量超过上限。");

            Directory.CreateDirectory(Path.GetDirectoryName(dest)!);
            using var input = e.Open();
            using var output = File.Create(dest);
            int n;
            while ((n = input.Read(buf, 0, buf.Length)) > 0)
            {
                total += n;
                if (total > MaxTotalBytes)
                    throw new InvalidDataException("方案包解压后体积过大。");
                output.Write(buf, 0, n);
            }
        }
    }

    /// <summary>
    /// 把已解包的方案安装进用户目录：
    /// · 同名且内容不同的旧文件先备份到 ifb_import_backup/&lt;时间&gt;/；
    /// · 记录每个文件的 SHA-256、导入前是否存在与备份路径；
    /// · 任意一步出错自动完整回滚所有文件、空目录与清单。
    /// </summary>
    internal static ImportPackResult InstallFromStaging(
        string stagingDir,
        string userDir,
        string sourceFileName = "",
        Action<string>? onBeforeWrite = null)
    {
        var schemaFiles = Directory.GetFiles(stagingDir, "*" + SchemaSuffix, SearchOption.AllDirectories);
        if (schemaFiles.Length == 0)
            throw new InvalidDataException("没有找到输入方案文件（*.schema.yaml）。");

        // GitHub 打包的 zip 外面常套一层文件夹：以最浅的 *.schema.yaml 所在目录为根
        var root = schemaFiles
            .OrderBy(p => Path.GetRelativePath(stagingDir, p).Count(c => c == Path.DirectorySeparatorChar || c == '/'))
            .ThenBy(p => p, StringComparer.OrdinalIgnoreCase)
            .Select(Path.GetDirectoryName)
            .First()!;

        Directory.CreateDirectory(userDir);

        var ids = Directory.GetFiles(root, "*" + SchemaSuffix, SearchOption.TopDirectoryOnly)
            .Select(p => Path.GetFileName(p)[..^SchemaSuffix.Length])
            .Where(id => !string.IsNullOrWhiteSpace(id) && !PackHelperOnly.Contains(id))
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .OrderBy(id => id, StringComparer.OrdinalIgnoreCase)
            .ToList();

        var packName = DerivePackName(sourceFileName, ids, root);
        var existingStored = LoadStoredPacks(userDir);
        var matchedPrev = existingStored.FirstOrDefault(p => IsSamePack(p, packName, sourceFileName, ids));
        var reimport = matchedPrev != null || (ids.Contains("rime_frost", StringComparer.OrdinalIgnoreCase) &&
            DetectLegacyRimeFrostPack(userDir, existingStored) != null);
        var prevFilesByPath = matchedPrev?.Files
            .Where(f => !string.IsNullOrWhiteSpace(f.Path))
            .GroupBy(f => NormalizeRelPath(f.Path), StringComparer.OrdinalIgnoreCase)
            .ToDictionary(g => g.Key, g => g.First(), StringComparer.OrdinalIgnoreCase)
            ?? new Dictionary<string, ImportedPackFile>(StringComparer.OrdinalIgnoreCase);

        var backupDir = UniqueBackupDir(userDir);
        var backupDirRel = NormalizeRelPath(Path.GetRelativePath(userDir, backupDir));
        var manifestPath = Path.Combine(userDir, PacksManifest);
        var prevManifestBytes = File.Exists(manifestPath) ? File.ReadAllBytes(manifestPath) : null;

        var files = 0;
        var backedUp = 0;
        var skipped = new List<string>();
        var createdFiles = new List<string>();
        var createdDirs = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var overwrittenPairs = new List<(string TargetPath, string BackupPath)>();
        var newRecords = new Dictionary<string, ImportedPackFile>(StringComparer.OrdinalIgnoreCase);
        var userFull = Path.GetFullPath(userDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);

        void TrackNewParentDirs(string targetPath)
        {
            var cur = Path.GetDirectoryName(targetPath);
            while (!string.IsNullOrEmpty(cur))
            {
                var curFull = Path.GetFullPath(cur).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
                if (curFull.Equals(userFull, StringComparison.OrdinalIgnoreCase) || Directory.Exists(curFull))
                    break;
                createdDirs.Add(curFull);
                cur = Path.GetDirectoryName(curFull);
            }
        }

        try
        {
            // 配套文件先写，*.schema.yaml 最后落地
            var allSrc = Directory.GetFiles(root, "*", SearchOption.AllDirectories)
                .OrderBy(p => p.EndsWith(SchemaSuffix, StringComparison.OrdinalIgnoreCase) ? 1 : 0)
                .ThenBy(p => p, StringComparer.OrdinalIgnoreCase)
                .ToList();

            foreach (var src in allSrc)
            {
                var rel = NormalizeRelPath(Path.GetRelativePath(root, src));
                if (rel.Length == 0 || IsProtected(rel))
                {
                    skipped.Add(rel);
                    continue;
                }

                onBeforeWrite?.Invoke(rel);
                var target = ToOsPath(userDir, rel);
                var srcBytes = File.ReadAllBytes(src);
                var srcSha = Sha256Hex(srcBytes);
                prevFilesByPath.TryGetValue(rel, out var prevRec);

                if (File.Exists(target))
                {
                    var curBytes = File.ReadAllBytes(target);
                    if (curBytes.Length == srcBytes.Length && curBytes.AsSpan().SequenceEqual(srcBytes))
                    {
                        newRecords[rel] = prevRec != null && matchedPrev != null && !matchedPrev.Legacy
                            ? new ImportedPackFile
                            {
                                Path = rel,
                                Sha256 = srcSha,
                                ExistedBefore = prevRec.ExistedBefore,
                                BackupRelPath = prevRec.BackupRelPath
                            }
                            : new ImportedPackFile
                            {
                                Path = rel,
                                Sha256 = srcSha,
                                ExistedBefore = true,
                                BackupRelPath = null
                            };
                        continue;
                    }

                    var bak = ToOsPath(backupDir, rel);
                    SafeFileReplacer.WriteBytesAtomically(bak, curBytes);
                    overwrittenPairs.Add((target, bak));
                    SafeFileReplacer.WriteBytesAtomically(target, srcBytes);
                    backedUp++;
                    files++;

                    var bakRel = NormalizeRelPath(Path.GetRelativePath(userDir, bak));
                    if (prevRec != null && matchedPrev != null && !matchedPrev.Legacy)
                    {
                        // 重装同一包时保留最初导入前的 existedBefore 与最早备份，防止丢失原始回滚点
                        newRecords[rel] = new ImportedPackFile
                        {
                            Path = rel,
                            Sha256 = srcSha,
                            ExistedBefore = prevRec.ExistedBefore,
                            BackupRelPath = prevRec.BackupRelPath ?? (prevRec.ExistedBefore ? bakRel : null)
                        };
                    }
                    else
                    {
                        newRecords[rel] = new ImportedPackFile
                        {
                            Path = rel,
                            Sha256 = srcSha,
                            ExistedBefore = true,
                            BackupRelPath = bakRel
                        };
                    }
                }
                else
                {
                    TrackNewParentDirs(target);
                    SafeFileReplacer.WriteBytesAtomically(target, srcBytes);
                    createdFiles.Add(target);
                    files++;

                    newRecords[rel] = prevRec != null && matchedPrev != null && !matchedPrev.Legacy
                        ? new ImportedPackFile
                        {
                            Path = rel,
                            Sha256 = srcSha,
                            ExistedBefore = prevRec.ExistedBefore,
                            BackupRelPath = prevRec.BackupRelPath
                        }
                        : new ImportedPackFile
                        {
                            Path = rel,
                            Sha256 = srcSha,
                            ExistedBefore = false,
                            BackupRelPath = null
                        };
                }
            }

            // 合并同一旧包里仍在磁盘上的其余文件记录，确保整包移除时能一并妥善处理
            if (matchedPrev != null)
            {
                foreach (var oldRec in matchedPrev.Files)
                {
                    var rel = NormalizeRelPath(oldRec.Path);
                    if (rel.Length > 0 && !newRecords.ContainsKey(rel) && File.Exists(ToOsPath(userDir, rel)))
                        newRecords[rel] = oldRec;
                }
            }

            var mergedSchemas = ids
                .Concat((matchedPrev?.Schemas ?? []).Where(id => File.Exists(Path.Combine(userDir, id + SchemaSuffix))))
                .Distinct(StringComparer.OrdinalIgnoreCase)
                .OrderBy(id => id, StringComparer.OrdinalIgnoreCase)
                .ToList();

            var packId = matchedPrev != null && !matchedPrev.Id.Equals(LegacyRimeFrostId, StringComparison.OrdinalIgnoreCase)
                ? matchedPrev.Id
                : $"{(NormalizePackStem(string.IsNullOrWhiteSpace(sourceFileName) ? packName : sourceFileName) is { Length: > 0 } slug ? slug : "pack")}_{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()}";

            var pack = new ImportedPack
            {
                Id = packId,
                Name = packName,
                SourceFileName = !string.IsNullOrWhiteSpace(sourceFileName)
                    ? sourceFileName
                    : matchedPrev?.SourceFileName ?? "",
                ImportedAtMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                Schemas = mergedSchemas,
                Files = newRecords.Values.ToList(),
                BackupDir = backedUp > 0 ? backupDirRel : matchedPrev?.BackupDir,
                Legacy = false
            };

            var updatedPacks = existingStored
                .Where(p => matchedPrev == null || !p.Id.Equals(matchedPrev.Id, StringComparison.OrdinalIgnoreCase))
                .Append(pack)
                .ToList();
            SaveStoredPacks(userDir, updatedPacks);

            return new ImportPackResult(
                Schemas: ids,
                FileCount: files,
                BackedUpCount: backedUp,
                Skipped: skipped,
                Pack: pack,
                DefaultSchema: DefaultSchemaToEnable(ids, sourceFileName),
                Reimport: reimport);
        }
        catch
        {
            // 安全回滚：恢复所有被覆盖的旧文件、删除新建文件与空目录、删本次备份、还原清单
            for (var i = overwrittenPairs.Count - 1; i >= 0; i--)
            {
                var (targetPath, bakPath) = overwrittenPairs[i];
                try
                {
                    if (File.Exists(bakPath))
                        SafeFileReplacer.WriteBytesAtomically(targetPath, File.ReadAllBytes(bakPath));
                }
                catch { }
            }
            for (var i = createdFiles.Count - 1; i >= 0; i--)
            {
                try { if (File.Exists(createdFiles[i])) File.Delete(createdFiles[i]); } catch { }
            }
            foreach (var dir in createdDirs.OrderByDescending(d => d.Length))
            {
                try
                {
                    if (Directory.Exists(dir) && !Directory.EnumerateFileSystemEntries(dir).Any())
                        Directory.Delete(dir);
                }
                catch { }
            }
            try { if (Directory.Exists(backupDir)) Directory.Delete(backupDir, recursive: true); } catch { }
            try
            {
                if (prevManifestBytes != null) SafeFileReplacer.WriteBytesAtomically(manifestPath, prevManifestBytes);
                else if (File.Exists(manifestPath)) File.Delete(manifestPath);
            }
            catch { }
            throw;
        }
    }

    // ---------------------------------------------------------------- 安全整包移除规划与事务执行

    public static PackRemovalPlan? PlanPackRemoval(
        string packId,
        string? rimeDir = null,
        string? sharedDir = null,
        IReadOnlyList<SchemaCatalogService.CatalogSchemaEntry>? catalogOverride = null,
        IReadOnlyList<string>? currentEnabledOverride = null)
    {
        var userDir = rimeDir ?? Paths.RimeUserDir;
        var resolvedShared = ResolveSharedDir(sharedDir);
        var catalog = catalogOverride ?? SchemaCatalogService.LoadCatalog();
        var allPacks = ListImportedPacks(userDir, resolvedShared, catalog);
        var pack = allPacks.FirstOrDefault(p => p.Id.Equals(packId, StringComparison.OrdinalIgnoreCase));
        if (pack == null) return null;

        var currentEnabled = currentEnabledOverride != null
            ? [.. currentEnabledOverride]
            : RimeConfigService.LoadEnabledSchemas(userDir, resolvedShared);

        var otherPacks = allPacks.Where(p => !p.Id.Equals(pack.Id, StringComparison.OrdinalIgnoreCase)).ToList();
        var otherPackFiles = new HashSet<string>(
            otherPacks.SelectMany(p => p.Files.Select(f => NormalizeRelPath(f.Path))),
            StringComparer.OrdinalIgnoreCase);
        var otherPackSchemas = new HashSet<string>(
            otherPacks.SelectMany(p => p.Schemas),
            StringComparer.OrdinalIgnoreCase);

        var packSchemaSet = new HashSet<string>(pack.Schemas, StringComparer.OrdinalIgnoreCase);
        var catalogFilesAll = new HashSet<string>(
            catalog.SelectMany(c => c.Files.Select(f => NormalizeRelPath(f.Path))),
            StringComparer.OrdinalIgnoreCase);
        var installedOtherCatalogFiles = new HashSet<string>(
            catalog
                .Where(c => File.Exists(Path.Combine(userDir, c.Id + SchemaSuffix)) &&
                            (pack.Legacy ||
                             !packSchemaSet.Contains(c.Id) ||
                             pack.Files.Any(f => NormalizeRelPath(f.Path).Equals(c.Id + SchemaSuffix, StringComparison.OrdinalIgnoreCase) && f.ExistedBefore)))
                .SelectMany(c => c.Files.Select(f => NormalizeRelPath(f.Path))),
            StringComparer.OrdinalIgnoreCase);

        var backupRootFull = Path.GetFullPath(Path.Combine(userDir, BackupRoot))
            .TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar) + Path.DirectorySeparatorChar;

        var planned = new Dictionary<string, PlannedPackFile>(StringComparer.OrdinalIgnoreCase);

        foreach (var rawRec in pack.Files)
        {
            var rel = NormalizeRelPath(rawRec.Path);
            if (rel.Length == 0 || rel.Contains("..", StringComparison.Ordinal) || rel.Contains(':'))
                continue;
            var target = ToOsPath(userDir, rel);
            if (!File.Exists(target)) continue;

            if (IsPersonalData(rel))
            {
                planned[rel] = new PlannedPackFile(rel, PackFileAction.KeepPersonal);
                continue;
            }

            // 万象词库主入口受保护，绝不随第三方方案包删掉
            if (rel.Equals("rime_ice.dict.yaml", StringComparison.OrdinalIgnoreCase))
            {
                var isWanxiang = false;
                try
                {
                    isWanxiang = File.ReadLines(target, Encoding.UTF8)
                        .Take(5)
                        .Any(l => l.StartsWith(WanxiangDictService.Marker, StringComparison.Ordinal));
                }
                catch { }
                if (isWanxiang)
                {
                    planned[rel] = new PlannedPackFile(rel, PackFileAction.KeepShared);
                    continue;
                }
            }

            var currentSha = "";
            if (!string.IsNullOrEmpty(rawRec.Sha256))
            {
                try { currentSha = Sha256File(target); } catch { }
                if (!currentSha.Equals(rawRec.Sha256, StringComparison.OrdinalIgnoreCase))
                {
                    planned[rel] = new PlannedPackFile(rel, PackFileAction.KeepModified);
                    continue;
                }
            }

            if (rawRec.ExistedBefore)
            {
                var bakRel = string.IsNullOrWhiteSpace(rawRec.BackupRelPath)
                    ? null
                    : NormalizeRelPath(rawRec.BackupRelPath);
                var bakSafe = false;
                if (!string.IsNullOrEmpty(bakRel))
                {
                    var bakFull = Path.GetFullPath(ToOsPath(userDir, bakRel));
                    bakSafe = File.Exists(bakFull) && bakFull.StartsWith(backupRootFull, StringComparison.OrdinalIgnoreCase);
                }

                var neededByNewerPack = otherPacks.Any(other =>
                    other.ImportedAtMs > pack.ImportedAtMs &&
                    other.Files.Any(f =>
                        NormalizeRelPath(f.Path).Equals(rel, StringComparison.OrdinalIgnoreCase) &&
                        (string.IsNullOrEmpty(f.Sha256) || f.Sha256.Equals(currentSha, StringComparison.OrdinalIgnoreCase))));

                if (neededByNewerPack)
                    planned[rel] = new PlannedPackFile(rel, PackFileAction.KeepShared);
                else if (bakSafe)
                    planned[rel] = new PlannedPackFile(rel, PackFileAction.RestoreBackup, bakRel);
                else
                    planned[rel] = new PlannedPackFile(rel, PackFileAction.KeepPreexisting);
                continue;
            }

            if (otherPackFiles.Contains(rel) || installedOtherCatalogFiles.Contains(rel))
            {
                planned[rel] = new PlannedPackFile(rel, PackFileAction.KeepShared);
                continue;
            }

            if (pack.Legacy)
            {
                // 旧版白霜包缺少安装前备份与哈希：与共享目录、内置方案、雾凇主词典或官方清单重叠的文件保守保留
                var inShared = !string.IsNullOrWhiteSpace(resolvedShared) && File.Exists(ToOsPath(resolvedShared, rel));
                var isBuiltinSchema = !rel.Contains('/') &&
                                      rel.EndsWith(SchemaSuffix, StringComparison.OrdinalIgnoreCase) &&
                                      RimeSchemaCatalog.Find(rel[..^SchemaSuffix.Length]) != null;
                if (inShared || isBuiltinSchema || RimeIceSharedCnDicts.Contains(rel) || catalogFilesAll.Contains(rel))
                {
                    planned[rel] = new PlannedPackFile(rel, PackFileAction.KeepShared);
                    continue;
                }
            }

            planned[rel] = new PlannedPackFile(rel, PackFileAction.Delete);
        }

        // 传递依赖扫描：若任何非本包保留文件或已保留文件仍引用某个待删文件，则转为保留
        PreserveReferencedFiles(userDir, planned);

        // 仅停用移除后确实不再可用的方案（内置或被保留的方案不强制停用）
        var removedSchemaIds = new HashSet<string>(
            planned.Values
                .Where(op => op.Action == PackFileAction.Delete &&
                             !op.Path.Contains('/') &&
                             op.Path.EndsWith(SchemaSuffix, StringComparison.OrdinalIgnoreCase))
                .Select(op => op.Path[..^SchemaSuffix.Length])
                .Where(id => (string.IsNullOrWhiteSpace(resolvedShared) || !File.Exists(Path.Combine(resolvedShared, id + SchemaSuffix))) &&
                             !otherPackSchemas.Contains(id)),
            StringComparer.OrdinalIgnoreCase);

        var schemasToDisable = currentEnabled.Where(id => removedSchemaIds.Contains(id)).ToList();
        var nextEnabled = currentEnabled.Where(id => !removedSchemaIds.Contains(id)).ToList();
        var blocked = schemasToDisable.Count > 0 && nextEnabled.Count == 0
            ? "至少保留一个输入方案，请先启用其他方案后再移除该方案包"
            : null;

        return new PackRemovalPlan(
            Pack: pack,
            SchemasToDisable: schemasToDisable,
            NextEnabled: nextEnabled,
            Files: planned.Values.ToList(),
            BlockedReason: blocked);
    }

    private static bool IsReferenceTextFile(string rel)
    {
        var lower = rel.ToLowerInvariant();
        return lower.EndsWith(".yaml", StringComparison.Ordinal) ||
               lower.EndsWith(".json", StringComparison.Ordinal) ||
               lower.EndsWith(".lua", StringComparison.Ordinal);
    }

    private static string StripComments(string rel, string raw)
    {
        var text = raw.Replace("\r\n", "\n");
        var lower = rel.ToLowerInvariant();
        if (lower.EndsWith(".yaml", StringComparison.Ordinal))
        {
            return string.Join('\n', text.Split('\n').Select(line =>
            {
                var idx = line.IndexOf('#');
                return idx >= 0 ? line[..idx] : line;
            }));
        }
        if (lower.EndsWith(".lua", StringComparison.Ordinal))
        {
            return string.Join('\n', text.Split('\n').Select(line =>
            {
                var idx = line.IndexOf("--", StringComparison.Ordinal);
                return idx >= 0 ? line[..idx] : line;
            }));
        }
        return text;
    }

    private static bool FileIsReferenced(string rel, List<string> texts)
    {
        if (texts.Count == 0) return false;
        var lower = rel.ToLowerInvariant();
        var slash = rel.LastIndexOf('/');
        var fileName = slash >= 0 ? rel[(slash + 1)..] : rel;
        var patterns = new List<Regex>(4);

        static Regex TokenRegex(string literal) =>
            new($@"(?<![A-Za-z0-9_/-]){Regex.Escape(literal)}(?![A-Za-z0-9_/-])",
                RegexOptions.CultureInvariant | RegexOptions.IgnoreCase);

        if (lower.EndsWith(SchemaSuffix, StringComparison.Ordinal))
        {
            var id = fileName[..^SchemaSuffix.Length];
            // 同名词典的 name、dictionary 不是方案依赖。
            patterns.Add(new Regex($@"(?im)(?:^\s*-\s+|\b(?:schema|schema_id|dependencies)\s*:\s*|[\[,]\s*)[""']?{Regex.Escape(id)}(?![A-Za-z0-9_/-])"));
            patterns.Add(new Regex($@"(?i)(?<![A-Za-z0-9_-]){Regex.Escape(id)}\.schema\b"));
        }
        else if (lower.EndsWith(".dict.yaml", StringComparison.Ordinal))
        {
            var relNoExt = rel[..^".dict.yaml".Length];
            var stem = fileName[..^".dict.yaml".Length];
            patterns.Add(TokenRegex(relNoExt));
            if (rel.Contains('/'))
            {
                patterns.Add(new Regex(
                    $@"(?m)(?:^\s*-\s*|dictionary:\s*|packs:\s*\[[^\]]*|import_tables:[^\n]*){Regex.Escape(stem)}(?![A-Za-z0-9_/-])",
                    RegexOptions.CultureInvariant | RegexOptions.IgnoreCase));
            }
            else
            {
                patterns.Add(TokenRegex(stem));
            }
        }
        else if (lower.EndsWith(".lua", StringComparison.Ordinal))
        {
            var modPath = (rel.StartsWith("lua/", StringComparison.OrdinalIgnoreCase) ? rel[4..] : rel)[..^4];
            var modDot = modPath.Replace('/', '.');
            patterns.Add(TokenRegex(modPath));
            if (!modDot.Equals(modPath, StringComparison.OrdinalIgnoreCase))
            {
                patterns.Add(new Regex(
                    $@"(?<![A-Za-z0-9_.]){Regex.Escape(modDot)}(?![A-Za-z0-9_.])",
                    RegexOptions.CultureInvariant | RegexOptions.IgnoreCase));
            }
            patterns.Add(TokenRegex(fileName));
        }
        else if (lower.EndsWith(".txt", StringComparison.Ordinal))
        {
            // Rime table_translator（如 user_dict: en_dicts/cn_en）常省略 .txt 后缀
            var relNoExt = rel[..^4];
            patterns.Add(TokenRegex(rel));
            patterns.Add(TokenRegex(fileName));
            if (relNoExt.Length >= 4)
                patterns.Add(TokenRegex(relNoExt));
        }
        else if (lower.EndsWith(".json", StringComparison.Ordinal) || lower.EndsWith(".ocd2", StringComparison.Ordinal))
        {
            patterns.Add(TokenRegex(rel));
            patterns.Add(TokenRegex(fileName));
        }
        else if (lower.EndsWith(".yaml", StringComparison.Ordinal))
        {
            var relNoExt = rel[..^5];
            patterns.Add(TokenRegex(rel));
            patterns.Add(TokenRegex(relNoExt));
        }
        else if (lower.EndsWith(".gram", StringComparison.Ordinal))
        {
            var relNoExt = rel[..^5];
            patterns.Add(TokenRegex(rel));
            patterns.Add(TokenRegex(relNoExt));
        }
        else
        {
            patterns.Add(TokenRegex(rel));
        }

        return texts.Any(text => patterns.Any(re => re.IsMatch(text)));
    }

    private static void PreserveReferencedFiles(string userDir, Dictionary<string, PlannedPackFile> planned)
    {
        var deleteCandidates = new HashSet<string>(
            planned.Values.Where(op => op.Action == PackFileAction.Delete).Select(op => op.Path),
            StringComparer.OrdinalIgnoreCase);
        if (deleteCandidates.Count == 0) return;

        var refTexts = new List<string>();
        var seenSources = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        void AddSource(string rel, string filePath)
        {
            if (!IsReferenceTextFile(rel) || !File.Exists(filePath) || !seenSources.Add(rel)) return;
            try
            {
                string raw;
                var info = new FileInfo(filePath);
                if (rel.EndsWith(".dict.yaml", StringComparison.OrdinalIgnoreCase) && info.Length > 64 * 1024)
                    raw = string.Join('\n', File.ReadLines(filePath, Encoding.UTF8).Take(120));
                else
                    raw = File.ReadAllText(filePath, Encoding.UTF8);

                if (!string.IsNullOrWhiteSpace(raw))
                    refTexts.Add(StripComments(rel, raw));
            }
            catch { }
        }

        // 1. 扫描磁盘上所有非待删的引用源文件（跳过 build/sync/备份/.userdb 目录）
        void Walk(string dir)
        {
            IEnumerable<string> subDirs;
            try { subDirs = Directory.EnumerateDirectories(dir); } catch { return; }
            foreach (var sub in subDirs)
            {
                var name = Path.GetFileName(sub);
                if (name.Equals("build", StringComparison.OrdinalIgnoreCase) ||
                    name.Equals("sync", StringComparison.OrdinalIgnoreCase) ||
                    name.Equals(BackupRoot, StringComparison.OrdinalIgnoreCase) ||
                    name.EndsWith(".userdb", StringComparison.OrdinalIgnoreCase))
                    continue;
                Walk(sub);
            }

            IEnumerable<string> dirFiles;
            try { dirFiles = Directory.EnumerateFiles(dir); } catch { return; }
            foreach (var f in dirFiles)
            {
                var rel = NormalizeRelPath(Path.GetRelativePath(userDir, f));
                if (rel.Equals(PacksManifest, StringComparison.OrdinalIgnoreCase) ||
                    rel.Equals("default.custom.yaml", StringComparison.OrdinalIgnoreCase) ||
                    deleteCandidates.Contains(rel) || !IsReferenceTextFile(rel)) continue;

                var sourcePath = f;
                if (planned.TryGetValue(rel, out var op) &&
                    op.Action == PackFileAction.RestoreBackup &&
                    !string.IsNullOrEmpty(op.BackupRelPath))
                {
                    var bak = ToOsPath(userDir, op.BackupRelPath);
                    if (File.Exists(bak)) sourcePath = bak;
                }
                AddSource(rel, sourcePath);
            }
        }
        Walk(userDir);

        // 2. 不动点传播：被保留文件引用的待删文件转为保留，并继续传播
        for (var round = 0; round < 6; round++)
        {
            var changed = false;
            var curDeletes = planned.Values.Where(op => op.Action == PackFileAction.Delete).ToList();
            foreach (var op in curDeletes)
            {
                if (!FileIsReferenced(op.Path, refTexts)) continue;
                planned[op.Path] = op with { Action = PackFileAction.KeepShared };
                AddSource(op.Path, ToOsPath(userDir, op.Path));
                changed = true;
            }
            if (!changed) break;
        }
    }

    /// <summary>整包移除已导入的方案包；任意步骤失败自动完整回滚全部文件与配置</summary>
    public static PackRemovalOutcome RemoveImportedPack(
        string packId,
        string? rimeDir = null,
        string? sharedDir = null,
        IReadOnlyList<SchemaCatalogService.CatalogSchemaEntry>? catalogOverride = null,
        IReadOnlyList<string>? currentEnabledOverride = null,
        Func<IReadOnlyList<string>, bool>? saveEnabledOverride = null,
        Action<PlannedPackFile>? onBeforeApplyOp = null)
    {
        var userDir = rimeDir ?? Paths.RimeUserDir;
        var resolvedShared = ResolveSharedDir(sharedDir);
        var plan = PlanPackRemoval(packId, userDir, resolvedShared, catalogOverride, currentEnabledOverride);
        if (plan == null)
            return new PackRemovalOutcome("", [], Error: "未找到该方案包");
        if (plan.BlockedReason != null)
            return new PackRemovalOutcome(plan.Pack.Name, [], Error: plan.BlockedReason);

        var defaultCustomPath = Path.Combine(userDir, "default.custom.yaml");
        var prevDefaultCustomBytes = File.Exists(defaultCustomPath) ? File.ReadAllBytes(defaultCustomPath) : null;
        if (plan.SchemasToDisable.Count > 0 && saveEnabledOverride == null && File.Exists(defaultCustomPath))
        {
            if (RimeConfigService.WithSchemaList(File.ReadAllText(defaultCustomPath, Encoding.UTF8), plan.NextEnabled) == null)
            {
                return new PackRemovalOutcome(
                    plan.Pack.Name,
                    [],
                    Error: "检测到自定义配置，请在 default.custom.yaml 中手动移除该方案包内的方案");
            }
        }

        var manifestPath = Path.Combine(userDir, PacksManifest);
        var prevManifestBytes = File.Exists(manifestPath) ? File.ReadAllBytes(manifestPath) : null;
        var rollbackDir = Path.Combine(userDir, BackupRoot, $".rm_rollback_{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()}_{Guid.NewGuid():N}");
        var undoStack = new List<(string TargetPath, string SnapPath)>();
        var touchedDirs = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        var mutatingOps = plan.Files
            .Where(op => op.Action is PackFileAction.Delete or PackFileAction.RestoreBackup)
            // 先处理顶层方案文件，再处理配套文件
            .OrderByDescending(op => !op.Path.Contains('/') && op.Path.EndsWith(SchemaSuffix, StringComparison.OrdinalIgnoreCase) ? 1 : 0)
            .ToList();

        try
        {
            foreach (var op in mutatingOps)
            {
                onBeforeApplyOp?.Invoke(op);
                var target = ToOsPath(userDir, op.Path);
                if (!File.Exists(target)) continue;

                var snap = ToOsPath(rollbackDir, op.Path);
                SafeFileReplacer.WriteBytesAtomically(snap, File.ReadAllBytes(target));
                undoStack.Add((target, snap));

                if (op.Action == PackFileAction.Delete)
                {
                    File.Delete(target);
                    if (File.Exists(target))
                        throw new IOException($"无法删除文件：{op.Path}");
                    if (Path.GetDirectoryName(target) is { } parent)
                        touchedDirs.Add(parent);
                }
                else if (op.Action == PackFileAction.RestoreBackup)
                {
                    if (string.IsNullOrWhiteSpace(op.BackupRelPath))
                        throw new IOException($"缺少备份路径：{op.Path}");
                    var bakFile = ToOsPath(userDir, op.BackupRelPath);
                    if (!File.Exists(bakFile))
                        throw new IOException($"备份文件不存在：{op.BackupRelPath}");
                    SafeFileReplacer.WriteBytesAtomically(target, File.ReadAllBytes(bakFile));
                }
            }

            if (plan.SchemasToDisable.Count > 0)
            {
                var saved = saveEnabledOverride != null
                    ? saveEnabledOverride(plan.NextEnabled)
                    : RimeConfigService.SaveEnabledSchemas(plan.NextEnabled, userDir);
                if (!saved)
                    throw new InvalidOperationException("检测到自定义配置，请在 default.custom.yaml 中手动移除该方案包内的方案");
            }

            var remainingStored = LoadStoredPacks(userDir)
                .Where(p => !p.Id.Equals(plan.Pack.Id, StringComparison.OrdinalIgnoreCase))
                .ToList();
            if (remainingStored.Count == 0)
            {
                if (File.Exists(manifestPath))
                {
                    File.Delete(manifestPath);
                    if (File.Exists(manifestPath))
                        throw new IOException("无法更新方案包清单");
                }
            }
            else
            {
                SaveStoredPacks(userDir, remainingStored);
            }
        }
        catch (Exception ex)
        {
            // 安全回滚全部文件变更与配置
            for (var i = undoStack.Count - 1; i >= 0; i--)
            {
                var (targetPath, snapPath) = undoStack[i];
                try
                {
                    if (File.Exists(snapPath))
                        SafeFileReplacer.WriteBytesAtomically(targetPath, File.ReadAllBytes(snapPath));
                }
                catch { }
            }
            try
            {
                if (prevDefaultCustomBytes != null) SafeFileReplacer.WriteBytesAtomically(defaultCustomPath, prevDefaultCustomBytes);
                else if (File.Exists(defaultCustomPath)) File.Delete(defaultCustomPath);
            }
            catch { }
            try
            {
                if (prevManifestBytes != null) SafeFileReplacer.WriteBytesAtomically(manifestPath, prevManifestBytes);
                else if (File.Exists(manifestPath)) File.Delete(manifestPath);
            }
            catch { }
            try { if (Directory.Exists(rollbackDir)) Directory.Delete(rollbackDir, recursive: true); } catch { }

            return new PackRemovalOutcome(
                plan.Pack.Name,
                [],
                Error: $"移除失败，已安全回滚：{ex.Message}");
        }

        // 提交成功后的辅助清理（不影响移除结果）
        try { if (Directory.Exists(rollbackDir)) Directory.Delete(rollbackDir, recursive: true); } catch { }
        CleanupBuildArtifacts(userDir, mutatingOps);
        CleanupDefaultGeneratedCustomYamls(userDir, plan);
        CleanupEmptySubdirs(userDir, touchedDirs);
        CleanupConsumedBackups(userDir, mutatingOps);

        return new PackRemovalOutcome(
            RemovedPackName: plan.Pack.Name,
            DisabledSchemas: plan.SchemasToDisable,
            DeletedFiles: plan.DeleteCount,
            RestoredFiles: plan.RestoreCount,
            KeptFiles: plan.KeepCount);
    }

    private static void CleanupBuildArtifacts(string userDir, List<PlannedPackFile> mutatingOps)
    {
        try
        {
            var buildDir = Path.Combine(userDir, "build");
            if (!Directory.Exists(buildDir)) return;

            var stems = mutatingOps
                .Where(op => op.Path.EndsWith(SchemaSuffix, StringComparison.OrdinalIgnoreCase) ||
                             op.Path.EndsWith(".dict.yaml", StringComparison.OrdinalIgnoreCase))
                .Select(op =>
                {
                    var name = op.Path[(op.Path.LastIndexOf('/') + 1)..];
                    return name.EndsWith(".dict.yaml", StringComparison.OrdinalIgnoreCase)
                        ? name[..^".dict.yaml".Length]
                        : name[..^SchemaSuffix.Length];
                })
                .Distinct(StringComparer.OrdinalIgnoreCase)
                .ToList();

            if (stems.Count == 0) return;

            foreach (var file in Directory.GetFiles(buildDir))
            {
                var name = Path.GetFileName(file);
                if (stems.Any(s => name.StartsWith(s + ".", StringComparison.OrdinalIgnoreCase)))
                {
                    try { File.Delete(file); } catch { }
                }
            }
        }
        catch { }
    }

    private static void CleanupDefaultGeneratedCustomYamls(string userDir, PackRemovalPlan plan)
    {
        try
        {
            foreach (var op in plan.Files)
            {
                if (op.Action != PackFileAction.Delete ||
                    op.Path.Contains('/') ||
                    !op.Path.EndsWith(SchemaSuffix, StringComparison.OrdinalIgnoreCase))
                    continue;

                var id = op.Path[..^SchemaSuffix.Length];
                var customPath = Path.Combine(userDir, id + ".custom.yaml");
                if (!File.Exists(customPath)) continue;
                var txt = File.ReadAllText(customPath, Encoding.UTF8);
                if (txt.Contains(SettingsSyncEngine.WindowsDefaultMarker, StringComparison.Ordinal) ||
                    txt.Contains(SettingsSyncEngine.AndroidDefaultMarker, StringComparison.Ordinal))
                {
                    try { File.Delete(customPath); } catch { }
                }
            }
        }
        catch { }
    }

    private static void CleanupEmptySubdirs(string userDir, HashSet<string> touchedDirs)
    {
        try
        {
            var userFull = Path.GetFullPath(userDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            foreach (var dir in touchedDirs.OrderByDescending(d => d.Length))
            {
                var cur = dir;
                while (!string.IsNullOrEmpty(cur))
                {
                    var curFull = Path.GetFullPath(cur).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
                    if (curFull.Equals(userFull, StringComparison.OrdinalIgnoreCase) || !Directory.Exists(curFull))
                        break;
                    if (Directory.EnumerateFileSystemEntries(curFull).Any())
                        break;
                    Directory.Delete(curFull);
                    cur = Path.GetDirectoryName(curFull);
                }
            }
        }
        catch { }
    }

    private static void CleanupConsumedBackups(string userDir, List<PlannedPackFile> mutatingOps)
    {
        try
        {
            var stillReferenced = new HashSet<string>(
                LoadStoredPacks(userDir)
                    .SelectMany(p => p.Files)
                    .Select(f => NormalizeRelPath(f.BackupRelPath))
                    .Where(p => p.Length > 0),
                StringComparer.OrdinalIgnoreCase);

            var backupRootFull = Path.GetFullPath(Path.Combine(userDir, BackupRoot))
                .TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            var backupRootPrefix = backupRootFull + Path.DirectorySeparatorChar;

            foreach (var op in mutatingOps)
            {
                if (op.Action != PackFileAction.RestoreBackup || string.IsNullOrWhiteSpace(op.BackupRelPath))
                    continue;
                var bakRel = NormalizeRelPath(op.BackupRelPath);
                if (stillReferenced.Contains(bakRel)) continue;

                var bakFull = Path.GetFullPath(ToOsPath(userDir, bakRel));
                if (!bakFull.StartsWith(backupRootPrefix, StringComparison.OrdinalIgnoreCase) || !File.Exists(bakFull))
                    continue;

                File.Delete(bakFull);
                var cur = Path.GetDirectoryName(bakFull);
                while (!string.IsNullOrEmpty(cur))
                {
                    var curFull = Path.GetFullPath(cur).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
                    if (curFull.Equals(backupRootFull, StringComparison.OrdinalIgnoreCase) || !Directory.Exists(curFull))
                        break;
                    if (Directory.EnumerateFileSystemEntries(curFull).Any())
                        break;
                    Directory.Delete(curFull);
                    cur = Path.GetDirectoryName(curFull);
                }
            }
        }
        catch { }
    }
}
