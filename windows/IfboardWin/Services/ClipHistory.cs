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
    internal string Hash { get; init; } = "";

    private string? _textCache;

    public bool IsText => FilePath == null && Mime.StartsWith("text/", StringComparison.Ordinal);
    public bool IsImage => FilePath == null && Mime.StartsWith("image/", StringComparison.Ordinal);
    public bool IsFile => FilePath != null;
    public string Text => IsText ? (_textCache ??= Encoding.UTF8.GetString(Data)) : "";
}

/// <summary>
/// 全设备剪贴板历史（Alt+V 面板用）：本机复制的和手机同步过来的都在这里，最新在前，最多 60 条。
/// 只放在内存里——和 Windows 自带的 Win+V 一样，退出 Ifboard 就清空，不把复制过的密码之类写到硬盘上。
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

    public static void Add(string id, string mime, byte[] data, string? filePath, string fromId, string fromName, long ts)
    {
        if (filePath == null && data.Length == 0) return;
        if (filePath == null && mime.StartsWith("image/", StringComparison.Ordinal) && data.Length > MaxImageBytes) return;
        var hash = filePath != null
            ? "file:" + filePath.ToLowerInvariant()
            : Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(mime + "\n").Concat(data).ToArray()));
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
                    FromId = fromId, FromName = fromName, Ts = ts, Pinned = old.Pinned, Hash = hash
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
            while (Items.Count > MaxItems)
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
        lock (Lock) Items.Remove(e);
        Raise();
    }

    public static void TogglePin(ClipEntry e)
    {
        lock (Lock) e.Pinned = !e.Pinned;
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
