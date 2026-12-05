import CryptoKit
import Foundation
#if canImport(Security)
import Security
#endif

/// v3 配对码派生钥匙（与安卓 `ClipSyncCrypto.kt`、Windows `ClipSyncCrypto.cs` 逐字节兼容）：
///   P     = 15 字节随机数（120 位），界面上显示为 24 位 Crockford Base32 配对码
///   root  = HMAC-SHA256(key = "ifboard-pair-v3", P)
///   enc   = HMAC-SHA256(root, "cloud")  网盘 / OneDrive 中转内容的 AES-256-GCM 密钥
///   disc  = HMAC-SHA256(root, "disc")   局域网发现的请求 / 回应校验
///   auth  = HMAC-SHA256(root, "auth")   局域网握手认证
///   room  = HMAC-SHA256(root, "room")   Cloudflare 中转的房间号（64 位小写十六进制）
///   fp    = HMAC-SHA256(root, "fp") 前 4 字节小写十六进制，仅用于界面核对两端是否同一把钥匙
///   store = HMAC-SHA256(root, "store")  Cloudflare 文件存储（词库 / 设置）的内容与文件名密钥
///   token = HMAC-SHA256(root, "token")  Cloudflare 文件存储的访问口令（64 位小写十六进制）
public struct ClipSyncKeys: Equatable {
    public static let secretLen = 15
    private static let rootLabel = Data("ifboard-pair-v3".utf8)

    public let enc: Data
    public let disc: Data
    public let auth: Data
    /// Cloudflare 中转的房间号 = hex(HMAC(root, "room"))；中转只看得到它，反推不出其他钥匙
    public let room: String
    public let fingerprint: String
    /// Cloudflare 文件存储（词库 / 设置）的内容与文件名密钥 = HMAC(root, "store")（32 字节）
    public let store: Data
    /// Cloudflare 文件存储的访问口令 = hex(HMAC(root, "token"))（64 位小写十六进制）
    public let token: String

    public enum KeyError: Error, LocalizedError {
        case badSecretLength

        public var errorDescription: String? {
            switch self {
            case .badSecretLength:
                return "配对密钥长度必须为 15 字节"
            }
        }
    }

    public static func fromSecret(_ secret: Data) throws -> ClipSyncKeys {
        guard secret.count == secretLen else { throw KeyError.badSecretLength }
        var root = hmac(key: rootLabel, data: secret)
        defer { root.resetBytes(in: 0..<root.count) }
        let enc = hmac(key: root, data: Data("cloud".utf8))
        let disc = hmac(key: root, data: Data("disc".utf8))
        let auth = hmac(key: root, data: Data("auth".utf8))
        let room = hmac(key: root, data: Data("room".utf8)).map { String(format: "%02x", $0) }.joined()
        let fpBytes = hmac(key: root, data: Data("fp".utf8)).prefix(4)
        let fp = fpBytes.map { String(format: "%02x", $0) }.joined()
        let store = hmac(key: root, data: Data("store".utf8))
        let token = hmac(key: root, data: Data("token".utf8)).map { String(format: "%02x", $0) }.joined()
        return ClipSyncKeys(
            enc: enc,
            disc: disc,
            auth: auth,
            room: room,
            fingerprint: fp,
            store: store,
            token: token
        )
    }

    public static func hmac(key: Data, data: Data) -> Data {
        let symKey = SymmetricKey(data: key)
        let mac = HMAC<SHA256>.authenticationCode(for: data, using: symKey)
        return Data(mac)
    }

    public static func hmac(key: Data, parts: Data...) -> Data {
        let symKey = SymmetricKey(data: key)
        var hasher = HMAC<SHA256>(key: symKey)
        for part in parts {
            hasher.update(data: part)
        }
        return Data(hasher.finalize())
    }
}

/// 配对码：Crockford Base32（不含 I L O U，输入时大小写、空格、横线、易混字母均可容错）
public enum PairingCode {
    private static let alphabet: [Character] = Array("0123456789ABCDEFGHJKMNPQRSTVWXYZ")
    private static let lookup: [Character: Int] = {
        var map: [Character: Int] = [:]
        for (idx, ch) in alphabet.enumerated() {
            map[ch] = idx
        }
        return map
    }()

    public static let length = 24

    public static func generate() -> Data {
        ClipSyncCrypto.randomBytes(ClipSyncKeys.secretLen)
    }

    public static func format(_ secret: Data) -> String {
        var chars: [Character] = []
        chars.reserveCapacity(length)
        var buf: UInt32 = 0
        var bits = 0
        for b in secret {
            buf = (buf << 8) | UInt32(b)
            bits += 8
            while bits >= 5 {
                bits -= 5
                let idx = Int((buf >> bits) & 31)
                chars.append(alphabet[idx])
            }
        }
        var groups: [String] = []
        groups.reserveCapacity(6)
        var i = 0
        while i < chars.count {
            let end = min(i + 4, chars.count)
            groups.append(String(chars[i..<end]))
            i = end
        }
        return groups.joined(separator: "-")
    }

    /// 解析失败（长度不对、含非法字符）返回 nil
    public static func parse(_ input: String) -> Data? {
        var normalized: [Character] = []
        normalized.reserveCapacity(length)
        for ch in input.uppercased() {
            if ch.isWhitespace || ch == "-" { continue }
            switch ch {
            case "O": normalized.append("0")
            case "I", "L": normalized.append("1")
            default: normalized.append(ch)
            }
        }
        guard normalized.count == length else { return nil }
        var out = Data(count: ClipSyncKeys.secretLen)
        var buf: UInt32 = 0
        var bits = 0
        var n = 0
        for ch in normalized {
            guard let v = lookup[ch] else { return nil }
            buf = (buf << 5) | UInt32(v)
            bits += 5
            if bits >= 8 {
                bits -= 8
                out[n] = UInt8((buf >> bits) & 0xff)
                n += 1
            }
        }
        return n == ClipSyncKeys.secretLen ? out : nil
    }
}

/// 局域网握手（电脑 = 服务端 S，手机 = 客户端 C），每一帧都是 4 字节大端长度 + 内容：
///   A  S→C  "IFS3" | Qs(65) | ns(16)
///   B  C→S  "IFC3" | Qc(65) | nc(16) | HMAC(auth, "C" | A | B 的前 85 字节)
///   K  S→C  "IFK3" | HMAC(auth, "S" | A | B)
///   Z = ECDH(P-256) 的 x 坐标；prk = HMAC(auth, Z)；th = SHA256(A | B)
///   c2s = HMAC(prk, "c2s" | th)，s2c = HMAC(prk, "s2c" | th)
public enum ClipHandshake {
    public static let magicS = Data("IFS3".utf8)
    public static let magicC = Data("IFC3".utf8)
    public static let magicK = Data("IFK3".utf8)
    public static let pubLen = 65
    public static let aLen = 4 + pubLen + 16
    public static let bLen = 4 + pubLen + 16 + 32
    public static let kLen = 4 + 32

    public enum HandshakeError: Error {
        case badPoint
    }

    public static func macC(auth: Data, a: Data, bPrefix: Data) -> Data {
        ClipSyncKeys.hmac(key: auth, parts: Data("C".utf8), a, bPrefix)
    }

    public static func macS(auth: Data, a: Data, b: Data) -> Data {
        ClipSyncKeys.hmac(key: auth, parts: Data("S".utf8), a, b)
    }

    /// 返回 (c2s, s2c)
    public static func sessionKeys(auth: Data, z: Data, a: Data, b: Data) -> (c2s: Data, s2c: Data) {
        var prk = ClipSyncKeys.hmac(key: auth, data: z)
        defer { prk.resetBytes(in: 0..<prk.count) }
        var sha = SHA256()
        sha.update(data: a)
        sha.update(data: b)
        let th = Data(sha.finalize())
        let c2s = ClipSyncKeys.hmac(key: prk, parts: Data("c2s".utf8), th)
        let s2c = ClipSyncKeys.hmac(key: prk, parts: Data("s2c".utf8), th)
        return (c2s, s2c)
    }

    public static func newKeyPair() -> P256.KeyAgreement.PrivateKey {
        P256.KeyAgreement.PrivateKey()
    }

    /// 未压缩点 04 | X(32) | Y(32)
    public static func encodePub(_ kp: P256.KeyAgreement.PrivateKey) -> Data {
        kp.publicKey.x963Representation
    }

    /// 对方公钥不合法（不在曲线上等）时抛异常；返回 32 字节原始 x 坐标
    public static func agree(privateKey: P256.KeyAgreement.PrivateKey, peerPub: Data) throws -> Data {
        guard peerPub.count == pubLen, peerPub[peerPub.startIndex] == 0x04 else {
            throw HandshakeError.badPoint
        }
        let pub = try P256.KeyAgreement.PublicKey(x963Representation: peerPub)
        let shared = try privateKey.sharedSecretFromKeyAgreement(with: pub)
        return shared.withUnsafeBytes { Data($0) }
    }

    /// 常时间字节数组比较，用于校验 HMAC
    public static func constantTimeEqual(_ lhs: Data, _ rhs: Data) -> Bool {
        guard lhs.count == rhs.count else { return false }
        var diff: UInt8 = 0
        for (a, b) in zip(lhs, rhs) {
            diff |= (a ^ b)
        }
        return diff == 0
    }
}

/// 会话信道：两个方向各一把钥匙，nonce = 4 字节 0 + 8 字节大端递增计数器（不随帧发送）。
/// 每一帧只能按顺序被接受一次：重放、丢帧、乱序注入都会解密失败。
public final class SecureChannel {
    private static let aad = Data("IFBS3".utf8)
    private static let tagLen = 16

    private let sendKey: SymmetricKey
    private let recvKey: SymmetricKey
    private let sendLock = NSLock()
    private let recvLock = NSLock()
    private var sendCtr: UInt64 = 0
    private var recvCtr: UInt64 = 0

    public init(sendKey: Data, recvKey: Data) {
        self.sendKey = SymmetricKey(data: sendKey)
        self.recvKey = SymmetricKey(data: recvKey)
    }

    private static func makeNonce(_ ctr: UInt64) throws -> AES.GCM.Nonce {
        var bytes = Data(count: 12)
        var be = ctr.bigEndian
        withUnsafeBytes(of: &be) { raw in
            bytes.replaceSubrange(4..<12, with: raw)
        }
        return try AES.GCM.Nonce(data: bytes)
    }

    /// 返回 ciphertext || tag(16)（不含 nonce）
    public func seal(_ plain: Data) throws -> Data {
        sendLock.lock()
        defer { sendLock.unlock() }
        let nonce = try Self.makeNonce(sendCtr)
        let box = try AES.GCM.seal(plain, using: sendKey, nonce: nonce, authenticating: Self.aad)
        sendCtr &+= 1
        var out = Data(capacity: box.ciphertext.count + box.tag.count)
        out.append(box.ciphertext)
        out.append(box.tag)
        return out
    }

    /// 解密失败（密钥不同 / 乱序 / 重放 / 篡改）返回 nil，且不推进接收计数器
    public func open(_ sealed: Data) -> Data? {
        guard sealed.count >= Self.tagLen else { return nil }
        recvLock.lock()
        defer { recvLock.unlock() }
        do {
            let nonce = try Self.makeNonce(recvCtr)
            let split = sealed.count - Self.tagLen
            let ct = sealed.prefix(split)
            let tag = sealed.suffix(Self.tagLen)
            let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: ct, tag: tag)
            let plain = try AES.GCM.open(box, using: recvKey, authenticating: Self.aad)
            recvCtr &+= 1
            return plain
        } catch {
            return nil
        }
    }
}

/// 静态加密工具（用于 WebDAV / OneDrive 云端中转）：nonce(12) || ciphertext || tag(16)，AAD = "IFBC1"
public enum ClipSyncCrypto {
    private static let aad = Data("IFBC1".utf8)
    private static let nonceLen = 12
    private static let tagLen = 16

    public static func randomBytes(_ count: Int) -> Data {
        guard count > 0 else { return Data() }
        var bytes = [UInt8](repeating: 0, count: count)
        #if canImport(Security)
        let status = SecRandomCopyBytes(kSecRandomDefault, count, &bytes)
        if status == errSecSuccess {
            return Data(bytes)
        }
        #endif
        var rng = SystemRandomNumberGenerator()
        for i in 0..<count {
            bytes[i] = UInt8.random(in: 0...255, using: &rng)
        }
        return Data(bytes)
    }

    /// nonce(12) || ciphertext || tag(16)
    public static func seal(key: Data, plain: Data) throws -> Data {
        let nonceData = randomBytes(nonceLen)
        let nonce = try AES.GCM.Nonce(data: nonceData)
        let box = try AES.GCM.seal(plain, using: SymmetricKey(data: key), nonce: nonce, authenticating: aad)
        var out = Data(capacity: nonceLen + box.ciphertext.count + box.tag.count)
        out.append(nonceData)
        out.append(box.ciphertext)
        out.append(box.tag)
        return out
    }

    /// 解密失败（密钥不同 / 被篡改）返回 nil
    public static func open(key: Data, sealed: Data) -> Data? {
        guard sealed.count >= nonceLen + tagLen else { return nil }
        do {
            let box = try AES.GCM.SealedBox(combined: sealed)
            return try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: aad)
        } catch {
            return nil
        }
    }

    /// SHA-256 十六进制哈希（小写），格式与安卓/Windows 的 `HashOf(mime, data)` 一致：`SHA256(mime + "\n" + data)`
    public static func contentHash(mime: String, data: Data) -> String {
        var sha = SHA256()
        sha.update(data: Data((mime + "\n").utf8))
        sha.update(data: data)
        return sha.finalize().map { String(format: "%02x", $0) }.joined()
    }

    public static func hexLower(_ data: Data) -> String {
        data.map { String(format: "%02x", $0) }.joined()
    }
}

/// 明文消息：一行 JSON 头 + 换行符 (0x0A) + 正文字节（文字为 UTF-8，图片为 PNG/JPEG 等原始字节）
public struct ClipMessage {
    private static let newline: UInt8 = 0x0A

    public let header: [String: Any]
    public let body: Data

    public init(header: [String: Any], body: Data = Data()) {
        self.header = header
        self.body = body
    }

    public var op: String {
        str("op") ?? ""
    }

    public func str(_ key: String) -> String? {
        header[key] as? String
    }

    public func long(_ key: String) -> Int64 {
        if let n = header[key] as? Int64 { return n }
        if let n = header[key] as? Int { return Int64(n) }
        if let n = header[key] as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID() {
            return n.int64Value
        }
        if let s = header[key] as? String, let v = Int64(s) {
            return v
        }
        return 0
    }

    public func bool(_ key: String) -> Bool {
        if let b = header[key] as? Bool { return b }
        if let n = header[key] as? NSNumber, CFGetTypeID(n) == CFBooleanGetTypeID() {
            return n.boolValue
        }
        return false
    }

    public func encode() -> Data {
        let jsonData = (try? JSONSerialization.data(withJSONObject: header, options: [])) ?? Data("{}".utf8)
        var out = Data(capacity: jsonData.count + 1 + body.count)
        out.append(jsonData)
        out.append(Self.newline)
        out.append(body)
        return out
    }

    public static func decode(_ plain: Data) -> ClipMessage? {
        guard let nlIdx = plain.firstIndex(of: newline), nlIdx > plain.startIndex else {
            return nil
        }
        let headerData = plain[plain.startIndex..<nlIdx]
        guard let obj = try? JSONSerialization.jsonObject(with: headerData, options: []),
              let dict = obj as? [String: Any] else {
            return nil
        }
        let bodyStart = plain.index(after: nlIdx)
        let body = bodyStart < plain.endIndex ? Data(plain[bodyStart..<plain.endIndex]) : Data()
        return ClipMessage(header: dict, body: body)
    }

    /// 多条内容打包（从旧到新）：每条 = 4 字节大端长度 + 该条 encode() 的字节；与安卓/Windows 端一致
    public static func encodeBatch(_ items: [ClipMessage]) -> Data {
        var out = Data()
        for item in items {
            let encoded = item.encode()
            var len = UInt32(encoded.count).bigEndian
            withUnsafeBytes(of: &len) { out.append(contentsOf: $0) }
            out.append(encoded)
        }
        return out
    }

    public static func decodeBatch(_ body: Data) -> [ClipMessage] {
        var out: [ClipMessage] = []
        let bytes = [UInt8](body)
        var off = 0
        while off + 4 <= bytes.count {
            let n = (Int(bytes[off]) << 24)
                | (Int(bytes[off + 1]) << 16)
                | (Int(bytes[off + 2]) << 8)
                | Int(bytes[off + 3])
            off += 4
            if n <= 0 || off + n > bytes.count { break }
            let slice = Data(bytes[off..<(off + n)])
            if let msg = decode(slice) {
                out.append(msg)
            }
            off += n
        }
        return out
    }

    public static func of(_ op: String, fields: [String: Any?] = [:], body: Data = Data()) -> ClipMessage {
        var dict: [String: Any] = ["op": op]
        for (k, v) in fields {
            guard let value = v else { continue }
            dict[k] = value
        }
        return ClipMessage(header: dict, body: body)
    }
}
