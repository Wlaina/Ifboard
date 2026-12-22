using System.IO;
using System.Security.Cryptography;
using System.Text;

namespace IfboardWin.Services;

/// <summary>剪贴板面板里的一条记录（来自本机或任一手机）</summary>
public sealed class ClipEntry
{
    public required string Id { get; init; }
    public required string Mime { get; init; }
    /// <summary>文字（UTF-8）或图片的原始字节；文件条目为空</summary>
    public byte[] Data { get; init; } = [];
    /// <summary>文件条目：本机路径</summary>
    public string? FilePath { get; init; }
    public required string FromId { get; init; }
    public required string FromName { get; init; }
    public long Ts { get; set; }
    public bool Pinned { get; set; }
    /// <summary>固定的时间：固定专区按它排，用过、再次复制都不会让条目换位置</summary>
    public long PinTs { get; set; }
    internal string Hash { get; init; } = "";

    private string? _textCache;

    public bool IsText => FilePath == null && Mime.StartsWith("text/", StringComparison.Ordinal);
    public bool IsImage => FilePath == null && Mime.StartsWith("image/", StringComparison.Ordinal);
    public bool IsFile => FilePath != null;
    public string Text => IsText ? (_textCache ??= Encoding.UTF8.GetString(Data)) : "";
}

/// <summary>
/// 全设备剪贴板历史（Alt+V 面板用）：本机复制的和手机同步过来的都在这里，最新在前，最多 60 条。
/// 只放在内存里——和 Windows 自带的 Win+V 一样，退出 Ifboard 就清空，不把复制过的密码之类写到硬盘上；
/// 例外是置顶的文字：由 PinSync 加密保存，并和手机同步。
/// </summary>
public static class ClipHistory
{
    private const int MaxItems = 60;
    /// <summary>单条图片超过这个大小只记录不保留原图（避免常驻内存过大）</summary>
    private const int MaxImageBytes = 8 * 1024 * 1024;

    private static readonly object Lock = new();
    private static readonly List<ClipEntry> Items = new();

    /// <summary>历史有变化（任意线程触发）</summary>
    public static event Action? Changed;

    public static List<ClipEntry> Snapshot()
    {
        lock (Lock) return Items.OrderByDescending(i => i.Pinned).ThenByDescending(i => i.Ts).ToList();
    }

    /// <summary>面板的两栏：最近（新的在前，不含固定的）和固定（后固定的在前）；query 不空时只留匹配的</summary>
    public static (List<ClipEntry> Recent, List<ClipEntry> Pinned) Split(IEnumerable<ClipEntry> items, string query)
    {
        var q = query.Trim();
        var hit = items.Where(e => q.Length == 0
            || (e.IsText ? e.Text : e.IsFile ? Path.GetFileName(e.FilePath!) : "图片").Contains(q, StringComparison.OrdinalIgnoreCase)
            || e.FromName.Contains(q, StringComparison.OrdinalIgnoreCase)).ToList();
        return (hit.Where(e => !e.Pinned).OrderByDescending(e => e.Ts).ToList(),
                hit.Where(e => e.Pinned).OrderByDescending(e => e.PinTs).ToList());
    }

    public static void Add(string id, string mime, byte[] data, string? filePath, string fromId, string fromName, long ts)
    {
        if (filePath == null && data.Length == 0) return;
        if (filePath == null && mime.StartsWith("image/", StringComparison.Ordinal) && data.Length > MaxImageBytes) return;
        var hash = filePath != null
            ? "file:" + filePath.ToLowerInvariant()
            : HashOf(mime, data);
        lock (Lock)
        {
            // 同样的内容再次复制：移到最前，保留置顶
            var old = Items.FirstOrDefault(i => i.Hash == hash);
            if (old != null)
            {
                Items.Remove(old);
                Items.Add(new ClipEntry
                {
                    Id = old.Id, Mime = old.Mime, Data = old.Data, FilePath = old.FilePath,
                    FromId = fromId, FromName = fromName, Ts = ts, Pinned = old.Pinned, PinTs = old.PinTs, Hash = hash
                });
            }
            else
            {
                Items.Add(new ClipEntry
                {
                    Id = id, Mime = mime, Data = data, FilePath = filePath,
                    FromId = fromId, FromName = fromName, Ts = ts, Hash = hash
                });
            }
            // 超出上限：删最旧的未置顶项
            while (Items.Count(i => !i.Pinned) > MaxItems)
            {
                var victim = Items.Where(i => !i.Pinned).OrderBy(i => i.Ts).FirstOrDefault();
                if (victim == null) break;
                Items.Remove(victim);
            }
        }
        Raise();
    }

    /// <summary>从面板里选中用过：移到最前</summary>
    public static void Touch(ClipEntry e)
    {
        lock (Lock) e.Ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        Raise();
    }

    public static void Remove(ClipEntry e)
    {
        bool pinned;
        lock (Lock)
        {
            // 同一内容再次复制后面板里拿着的可能是旧对象
            var cur = Items.FirstOrDefault(i => i.Hash == e.Hash) ?? e;
            pinned = cur.Pinned;
            Items.Remove(cur);
        }
        Raise();
        if (pinned && e.IsText) PinSync.Record(e.Text, pinned: false, deleted: true);
    }

    public static void TogglePin(ClipEntry e)
    {
        bool pinned;
        lock (Lock)
        {
            var cur = Items.FirstOrDefault(i => i.Hash == e.Hash) ?? e;
            pinned = cur.Pinned = !cur.Pinned;
            cur.PinTs = pinned ? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() : 0;
        }
        Raise();
        if (e.IsText) PinSync.Record(e.Text, pinned);
    }

    private static string HashOf(string mime, byte[] data) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(mime + "\n").Concat(data).ToArray()));

    /// <summary>按保存或同步来的文档更新置顶项：别处置顶的加进来，别处取消或删掉的跟着变</summary>
    internal static void ApplyPins(PinDoc doc)
    {
        lock (Lock)
        {
            var have = new HashSet<string>();
            foreach (var e in Items.Where(i => i.IsText).ToList())
            {
                var key = PinDoc.Key(e.Text);
                if (!doc.Items.TryGetValue(key, out var r)) continue;
                have.Add(key);
                if (r.Pinned)
                {
                    e.Pinned = true;
                    e.PinTs = r.Ts;
                }
                else if (e.Pinned)
                {
                    if (r.Deleted) Items.Remove(e);
                    else e.Pinned = false;
                }
            }
            foreach (var (key, r) in doc.Items)
            {
                if (!r.Pinned || have.Contains(key)) continue;
                var data = Encoding.UTF8.GetBytes(r.Text!);
                Items.Add(new ClipEntry
                {
                    Id = "pin" + key[..12], Mime = "text/plain", Data = data, FromId = "", FromName = "已固定",
                    Ts = r.Ts, Pinned = true, PinTs = r.Ts, Hash = HashOf("text/plain", data)
                });
            }
        }
        Raise();
    }

    /// <summary>清空（保留置顶项）</summary>
    public static void ClearUnpinned()
    {
        lock (Lock) Items.RemoveAll(i => !i.Pinned);
        Raise();
    }

    private static void Raise()
    {
        try { Changed?.Invoke(); } catch { }
    }
}
