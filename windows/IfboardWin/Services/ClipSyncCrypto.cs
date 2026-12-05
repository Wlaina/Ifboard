using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace IfboardWin.Services;

/// <summary>
/// 剪贴板同步 v3（1.3.7 起）：钥匙来自随机配对码，与 WebDAV 账号无关；必须与 Android 端 ClipSyncCrypto.kt 逐字节一致。
/// root = HMAC("ifboard-pair-v3", P)，enc = HMAC(root,"cloud")，disc = HMAC(root,"disc")，auth = HMAC(root,"auth")，
/// fp = HMAC(root,"fp") 前 4 字节（仅界面核对）。
/// </summary>
public sealed class ClipSyncKeys
{
    public const int SecretLen = 15;

    public byte[] Enc { get; }
    public byte[] Disc { get; }
    public byte[] Auth { get; }
    /// <summary>Cloudflare 中转的房间号 = hex(HMAC(root, "room"))；中转只看得到它，反推不出其他钥匙</summary>
    public string Room { get; }
    public string Fingerprint { get; }
    /// <summary>Cloudflare 文件存储（词库 / 设置）的内容与文件名钥匙 = HMAC(root, "store")，见 CloudStore</summary>
    public byte[] Store { get; }
    /// <summary>Cloudflare 文件存储的访问口令 = hex(HMAC(root, "token"))；中转只保存它的 SHA-256</summary>
    public string Token { get; }

    private ClipSyncKeys(byte[] enc, byte[] disc, byte[] auth, string room, string fp, byte[] store, string token)
    {
        Enc = enc; Disc = disc; Auth = auth; Room = room; Fingerprint = fp; Store = store; Token = token;
    }

    public static ClipSyncKeys FromSecret(byte[] secret)
    {
        if (secret.Length != SecretLen) throw new ArgumentException("bad pairing secret");
        var root = Hmac("ifboard-pair-v3"u8.ToArray(), secret);
        var enc = Hmac(root, "cloud"u8.ToArray());
        var disc = Hmac(root, "disc"u8.ToArray());
        var auth = Hmac(root, "auth"u8.ToArray());
        var room = Convert.ToHexString(Hmac(root, "room"u8.ToArray())).ToLowerInvariant();
        var fp = Convert.ToHexString(Hmac(root, "fp"u8.ToArray()), 0, 4).ToLowerInvariant();
        var store = Hmac(root, "store"u8.ToArray());
        var token = Convert.ToHexString(Hmac(root, "token"u8.ToArray())).ToLowerInvariant();
        CryptographicOperations.ZeroMemory(root);
        return new ClipSyncKeys(enc, disc, auth, room, fp, store, token);
    }

    public static byte[] Hmac(byte[] key, byte[] data) => HMACSHA256.HashData(key, data);

    public static byte[] Hmac(byte[] key, params byte[][] parts)
    {
        using var h = IncrementalHash.CreateHMAC(HashAlgorithmName.SHA256, key);
        foreach (var p in parts) h.AppendData(p);
        return h.GetHashAndReset();
    }
}

/// <summary>配对码：Crockford Base32，24 位，显示为 XXXX-XXXX-…；输入时容错大小写、空格、横线、O/I/L</summary>
public static class PairingCode
{
    private const string Alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    public const int Length = 24;

    public static byte[] Generate() => RandomNumberGenerator.GetBytes(ClipSyncKeys.SecretLen);

    public static string Format(byte[] secret)
    {
        var sb = new StringBuilder();
        int buf = 0, bits = 0;
        foreach (var b in secret)
        {
            buf = (buf << 8) | b;
            bits += 8;
            while (bits >= 5)
            {
                bits -= 5;
                sb.Append(Alphabet[(buf >> bits) & 31]);
            }
            buf &= (1 << bits) - 1;
        }
        var raw = sb.ToString();
        return string.Join("-", Enumerable.Range(0, raw.Length / 4).Select(i => raw.Substring(i * 4, 4)));
    }

    public static byte[]? Parse(string input)
    {
        var chars = input.ToUpperInvariant().Where(c => !char.IsWhiteSpace(c) && c != '-')
            .Select(c => c switch { 'O' => '0', 'I' or 'L' => '1', _ => c }).ToArray();
        if (chars.Length != Length) return null;
        var outBuf = new byte[ClipSyncKeys.SecretLen];
        int buf = 0, bits = 0, n = 0;
        foreach (var c in chars)
        {
            var v = Alphabet.IndexOf(c);
            if (v < 0) return null;
            buf = (buf << 5) | v;
            bits += 5;
            if (bits >= 8)
            {
                bits -= 8;
                outBuf[n++] = (byte)(buf >> bits);
                buf &= (1 << bits) - 1;
            }
        }
        return outBuf;
    }
}

/// <summary>
/// 局域网握手（电脑 = 服务端 S，手机 = 客户端 C），每帧 4 字节大端长度 + 内容：
///   A S→C "IFS3"|Qs(65)|ns(16)；B C→S "IFC3"|Qc(65)|nc(16)|HMAC(auth,"C"|A|B前85字节)；K S→C "IFK3"|HMAC(auth,"S"|A|B)
///   Z = ECDH P-256 x 坐标；prk = HMAC(auth,Z)；th = SHA256(A|B)；c2s = HMAC(prk,"c2s"|th)，s2c = HMAC(prk,"s2c"|th)
/// </summary>
public static class ClipHandshake
{
    public static readonly byte[] MagicS = "IFS3"u8.ToArray();
    public static readonly byte[] MagicC = "IFC3"u8.ToArray();
    public static readonly byte[] MagicK = "IFK3"u8.ToArray();
    public const int PubLen = 65;
    public const int ALen = 4 + PubLen + 16;
    public const int BLen = 4 + PubLen + 16 + 32;
    public const int KLen = 4 + 32;

    public static byte[] MacC(byte[] auth, byte[] a, byte[] bPrefix) => ClipSyncKeys.Hmac(auth, "C"u8.ToArray(), a, bPrefix);

    public static byte[] MacS(byte[] auth, byte[] a, byte[] b) => ClipSyncKeys.Hmac(auth, "S"u8.ToArray(), a, b);

    public static (byte[] C2S, byte[] S2C) SessionKeys(byte[] auth, byte[] z, byte[] a, byte[] b)
    {
        var prk = ClipSyncKeys.Hmac(auth, z);
        byte[] th;
        using (var h = IncrementalHash.CreateHash(HashAlgorithmName.SHA256))
        {
            h.AppendData(a);
            h.AppendData(b);
            th = h.GetHashAndReset();
        }
        var c2s = ClipSyncKeys.Hmac(prk, "c2s"u8.ToArray(), th);
        var s2c = ClipSyncKeys.Hmac(prk, "s2c"u8.ToArray(), th);
        CryptographicOperations.ZeroMemory(prk);
        return (c2s, s2c);
    }

    public static ECDiffieHellman NewKey() => ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);

    public static byte[] EncodePub(ECDiffieHellman k)
    {
        var q = k.ExportParameters(false).Q;
        var outBuf = new byte[PubLen];
        outBuf[0] = 4;
        q.X!.CopyTo(outBuf, 1 + 32 - q.X!.Length);
        q.Y!.CopyTo(outBuf, 33 + 32 - q.Y!.Length);
        return outBuf;
    }

    /// <summary>对方公钥不合法（不在曲线上等）时抛 CryptographicException</summary>
    public static byte[] Agree(ECDiffieHellman k, byte[] peerPub)
    {
        if (peerPub.Length != PubLen || peerPub[0] != 4) throw new CryptographicException("bad point");
        using var peer = ECDiffieHellman.Create(new ECParameters
        {
            Curve = ECCurve.NamedCurves.nistP256,
            Q = new ECPoint { X = peerPub[1..33], Y = peerPub[33..65] }
        });
        return k.DeriveRawSecretAgreement(peer.PublicKey);
    }
}

/// <summary>会话信道：两个方向各一把钥匙，nonce = 4 字节 0 + 8 字节递增计数器（不随帧发送）。调用方负责串行化读 / 写。</summary>
public sealed class SecureChannel : IDisposable
{
    private static readonly byte[] Aad = "IFBS3"u8.ToArray();
    private const int TagLen = 16;
    private readonly AesGcm _send;
    private readonly AesGcm _recv;
    private long _sendCtr;
    private long _recvCtr;

    public SecureChannel(byte[] sendKey, byte[] recvKey)
    {
        _send = new AesGcm(sendKey, TagLen);
        _recv = new AesGcm(recvKey, TagLen);
    }

    private static byte[] Nonce(long ctr)
    {
        var n = new byte[12];
        System.Buffers.Binary.BinaryPrimitives.WriteInt64BigEndian(n.AsSpan(4), ctr);
        return n;
    }

    /// <summary>ciphertext || tag(16)</summary>
    public byte[] Seal(byte[] plain)
    {
        var outBuf = new byte[plain.Length + TagLen];
        _send.Encrypt(Nonce(_sendCtr++), plain, outBuf.AsSpan(0, plain.Length), outBuf.AsSpan(plain.Length), Aad);
        return outBuf;
    }

    public byte[]? Open(byte[] sealedData)
    {
        if (sealedData.Length < TagLen) return null;
        var len = sealedData.Length - TagLen;
        var plain = new byte[len];
        try
        {
            _recv.Decrypt(Nonce(_recvCtr), sealedData.AsSpan(0, len), sealedData.AsSpan(len), plain, Aad);
        }
        catch (CryptographicException)
        {
            return null;
        }
        _recvCtr++;
        return plain;
    }

    public void Dispose()
    {
        _send.Dispose();
        _recv.Dispose();
    }
}

public static class ClipSyncCrypto
{
    private static readonly byte[] Aad = "IFBC1"u8.ToArray();
    private const int NonceLen = 12;
    private const int TagLen = 16;

    public static byte[] RandomBytes(int n) => RandomNumberGenerator.GetBytes(n);

    /// <summary>nonce(12) || ciphertext || tag(16)，与 Java AES/GCM/NoPadding 输出排布一致</summary>
    public static byte[] Seal(byte[] key, byte[] plain)
    {
        var nonce = RandomBytes(NonceLen);
        var ct = new byte[plain.Length];
        var tag = new byte[TagLen];
        using var gcm = new AesGcm(key, TagLen);
        gcm.Encrypt(nonce, plain, ct, tag, Aad);
        var outBuf = new byte[NonceLen + ct.Length + TagLen];
        nonce.CopyTo(outBuf, 0);
        ct.CopyTo(outBuf, NonceLen);
        tag.CopyTo(outBuf, NonceLen + ct.Length);
        return outBuf;
    }

    /// <summary>解密失败（密钥不同 / 被篡改）返回 null</summary>
    public static byte[]? Open(byte[] key, byte[] sealedData)
    {
        if (sealedData.Length < NonceLen + TagLen) return null;
        try
        {
            var nonce = sealedData.AsSpan(0, NonceLen);
            var ctLen = sealedData.Length - NonceLen - TagLen;
            var ct = sealedData.AsSpan(NonceLen, ctLen);
            var tag = sealedData.AsSpan(NonceLen + ctLen, TagLen);
            var plain = new byte[ctLen];
            using var gcm = new AesGcm(key, TagLen);
            gcm.Decrypt(nonce, ct, tag, plain, Aad);
            return plain;
        }
        catch (CryptographicException)
        {
            return null;
        }
    }
}

/// <summary>明文消息：一行 JSON 头 + '\n' + 正文字节</summary>
public sealed class ClipMessage
{
    public JsonObject Header { get; }
    public byte[] Body { get; }

    public ClipMessage(JsonObject header, byte[]? body = null)
    {
        Header = header;
        Body = body ?? [];
    }

    public string Op => Header["op"]?.GetValue<string>() ?? "";

    public string? Str(string key) => Header[key] is JsonValue v && v.TryGetValue<string>(out var s) ? s : null;

    public long Long(string key) => Header[key] is JsonValue v && v.TryGetValue<long>(out var l) ? l : 0L;

    public byte[] Encode()
    {
        var head = Encoding.UTF8.GetBytes(Header.ToJsonString());
        var buf = new byte[head.Length + 1 + Body.Length];
        head.CopyTo(buf, 0);
        buf[head.Length] = (byte)'\n';
        Body.CopyTo(buf, head.Length + 1);
        return buf;
    }

    public static ClipMessage? Decode(byte[] plain)
    {
        var nl = Array.IndexOf(plain, (byte)'\n');
        if (nl <= 0) return null;
        try
        {
            var header = JsonNode.Parse(Encoding.UTF8.GetString(plain, 0, nl)) as JsonObject;
            if (header == null) return null;
            return new ClipMessage(header, plain.AsSpan(nl + 1).ToArray());
        }
        catch
        {
            return null;
        }
    }

    /// <summary>多条内容打包（从旧到新）：每条 = 4 字节大端长度 + 该条 Encode() 的字节</summary>
    public static byte[] EncodeBatch(IEnumerable<ClipMessage> items)
    {
        using var ms = new MemoryStream();
        foreach (var it in items)
        {
            var b = it.Encode();
            var len = new byte[4];
            System.Buffers.Binary.BinaryPrimitives.WriteInt32BigEndian(len, b.Length);
            ms.Write(len);
            ms.Write(b);
        }
        return ms.ToArray();
    }

    public static List<ClipMessage> DecodeBatch(byte[] body)
    {
        var list = new List<ClipMessage>();
        var off = 0;
        while (off + 4 <= body.Length)
        {
            var n = System.Buffers.Binary.BinaryPrimitives.ReadInt32BigEndian(body.AsSpan(off, 4));
            off += 4;
            if (n <= 0 || off + n > body.Length) break;
            var m = Decode(body.AsSpan(off, n).ToArray());
            if (m != null) list.Add(m);
            off += n;
        }
        return list;
    }

    public static ClipMessage Of(string op, IEnumerable<KeyValuePair<string, object?>>? fields = null, byte[]? body = null)
    {
        var h = new JsonObject { ["op"] = op };
        if (fields != null)
            foreach (var (k, v) in fields)
                h[k] = v switch
                {
                    null => null,
                    string s => JsonValue.Create(s),
                    long l => JsonValue.Create(l),
                    int i => JsonValue.Create(i),
                    bool b => JsonValue.Create(b),
                    _ => JsonValue.Create(v.ToString())
                };
        return new ClipMessage(h, body);
    }
}
