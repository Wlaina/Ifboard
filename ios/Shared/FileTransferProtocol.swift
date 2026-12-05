import CryptoKit
import Foundation

/// v3 文件互传协议核心（纯 Foundation + CryptoKit，供主 App、Share Extension 与 `ClipSyncCore` 单元测试共用）：
/// 严格对齐安卓 `ClipSync.kt` 与 Windows `FileTransfer.cs` / `Cloud.cs` / `Devices.cs`，不改动任何协议字段。
///
/// 局域网消息流程（复用 v3 加密信道，每条消息都携带会话随机数 `s` / `c`）：
/// - 发送方 `fbeg{id, name, size, sha, mime, to?, fromName?}` → 接收方 `fok{id, off, why?}`（`off < 0` 拒收）
/// - 发送方 `fdat{id, off}` + 正文（≤ 512 KiB）→ 接收方 `fack{id, off}`（发送方最多领先 6 块）
/// - 发送方 `fend{id}` → 接收方校验整文件 SHA-256 后回复 `fdone{id, ok, file?, relay?, online?}`
///
/// OneDrive 跨网络文件通道（`Files.ReadWrite.AppFolder`）：
/// - `blob/{id}.bin`：重复 `[4 字节大端长度][AES-GCM 密封的 ≤ 4 MiB 明文块]`（AAD = `IFBC1`）
/// - `ev/{ts:14位}_{from}_{id}.ifb`：密封后的 `file{id, name, size, sha, mime, from, fromName, to, blob, ts}` 事件
public enum FileTransferProtocol {
    /// 局域网单块上限：512 KiB（与安卓 `CHUNK`、Windows `ChunkSize` 一致）
    public static let chunkSize: Int = 512 * 1024
    /// 局域网滑动窗口最大领先块数：6 块（3 MiB）
    public static let windowChunks: Int = 6
    /// 单步响应超时（等 `fok` / 等 `fack` 窗口释放）：30 秒
    public static let stepTimeoutSec: TimeInterval = 30.0
    /// `fend` 后等待对方落盘与校验的超时：120 秒
    public static let doneTimeoutSec: TimeInterval = 120.0
    /// 未续传 `.part` 临时文件过期清理周期：7 天
    public static let partExpireSec: TimeInterval = 7 * 24 * 60 * 60
    /// 接收文件前检查的磁盘最小预留空间：64 MiB
    public static let minFreeReserveBytes: Int64 = 64 * 1024 * 1024

    /// OneDrive 加密块大小：4 MiB（与安卓 `CLOUD_CHUNK`、Windows `CloudChunk` 一致）
    public static let cloudChunkSize: Int = 4 * 1024 * 1024
    /// OneDrive 上传会话分片大小：2.5 MiB（必须是 320 KiB 的整数倍，对齐安卓 `UPLOAD_CHUNK`）
    public static let cloudUploadChunkSize: Int = 327_680 * 8
    /// OneDrive 简单 PUT 上限：4 MB（超过走 `createUploadSession`）
    public static let cloudSimpleUploadMaxBytes: Int = 4_000_000
    /// OneDrive 加密块帧最小合法密文长度（nonce 12 + tag 16 + ≥ 1 字节明文）
    public static let cloudMinSealedFrameBytes: Int = 29
    /// OneDrive 加密块帧最大合法密文长度
    public static let cloudMaxSealedFrameBytes: Int = cloudChunkSize + 64

    /// WebDAV 兜底单次总大小上限：20 MiB（对齐安卓 `MAX_DAV_ITEM`）
    public static let davFallbackMaxTotalBytes: Int64 = 20 * 1024 * 1024

    /// 文件名最大长度（字符数）
    public static let maxFileNameLength: Int = 120
    /// 传输文件 ID 长度（取 SHA-256 前 24 位小写十六进制，用于断点续传匹配）
    public static let transferIdLength: Int = 24
    /// 合法 `fbeg.id` 最短长度
    public static let minTransferIdLength: Int = 16
    /// 设备改名最大长度（与安卓、Windows `RenameDevice` 一致）
    public static let maxDeviceNameLength: Int = 40

    // MARK: 文件名清洗与重名处理

    /// 清洗文件名：去掉路径分隔符（防路径穿越 `../`）、控制字符与非法字符，去掉首尾点与空白，截断到 120 字符。
    /// 同时兼容安卓 `ClipSync.safeFileName` 与 Windows `ClipboardSyncService.SafeFileName`。
    public static func safeFileName(_ raw: String) -> String {
        let unified = raw.replacingOccurrences(of: "\\", with: "/")
        let lastComponent: String
        if let slashIdx = unified.lastIndex(of: "/") {
            lastComponent = String(unified[unified.index(after: slashIdx)...])
        } else {
            lastComponent = unified
        }

        let forbidden: Set<Character> = ["<", ">", ":", "\"", "|", "?", "*"]
        var cleanedScalars = String.UnicodeScalarView()
        cleanedScalars.reserveCapacity(lastComponent.unicodeScalars.count)
        for scalar in lastComponent.unicodeScalars {
            let v = scalar.value
            if v < 0x20 || v == 0x7F {
                cleanedScalars.append("_")
            } else {
                let ch = Character(scalar)
                if forbidden.contains(ch) {
                    cleanedScalars.append("_")
                } else {
                    cleanedScalars.append(scalar)
                }
            }
        }

        var result = String(cleanedScalars)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        while result.hasPrefix(".") {
            result.removeFirst()
        }
        while result.hasSuffix(".") || result.hasSuffix(" ") {
            result.removeLast()
        }

        if result.count > maxFileNameLength {
            result = String(result.prefix(maxFileNameLength))
            while result.hasSuffix(".") || result.hasSuffix(" ") {
                result.removeLast()
            }
        }
        return result.isEmpty ? "file" : result
    }

    /// 拆分文件名为 `(主干名, 带点的扩展名)`；无扩展名或以点开头且无其他点时扩展名为空。
    public static func splitFileName(_ name: String) -> (stem: String, ext: String) {
        guard let dot = name.lastIndex(of: "."), dot != name.startIndex else {
            return (name, "")
        }
        let stem = String(name[..<dot])
        let ext = String(name[dot...])
        return (stem, ext)
    }

    /// 重名处理：若 `desired` 已存在，则按 `name (1).ext`、`name (2).ext` ... 递增，最多 9999 次后回退随机后缀。
    /// 与安卓 `publishDownload`、Windows `UniqueTarget` 规则一致。
    public static func uniqueFileName(
        desired: String,
        exists: (String) -> Bool,
        fallbackSuffix: () -> String = { UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased() }
    ) -> String {
        let clean = safeFileName(desired)
        if !exists(clean) {
            return clean
        }
        let (stem, ext) = splitFileName(clean)
        for i in 1...9999 {
            let candidate = "\(stem) (\(i))\(ext)"
            if !exists(candidate) {
                return candidate
            }
        }
        return "\(stem) (\(fallbackSuffix()))\(ext)"
    }

    /// 生成目标目录下不重名的最终文件 URL
    public static func uniqueTargetURL(in directory: URL, fileName: String) -> URL {
        let fm = FileManager.default
        let chosen = uniqueFileName(desired: fileName) { candidate in
            fm.fileExists(atPath: directory.appendingPathComponent(candidate).path)
        }
        return directory.appendingPathComponent(chosen)
    }

    // MARK: 校验与断点续传辅助

    /// 从整文件 SHA-256 小写十六进制派生传输 ID（前 24 位），同一文件重发时 ID 一致以便续传
    public static func transferId(fromSha256 sha256Hex: String) -> String {
        String(sha256Hex.lowercased().prefix(transferIdLength))
    }

    /// 判断字符串是否为小写十六进制字符
    public static func isLowercaseHex(_ value: String) -> Bool {
        guard !value.isEmpty else { return false }
        for b in value.utf8 {
            let isDigit = (b >= 0x30 && b <= 0x39)
            let isLowerHex = (b >= 0x61 && b <= 0x66)
            if !isDigit && !isLowerHex { return false }
        }
        return true
    }

    /// 校验 `fbeg` 参数合法性（对齐安卓 `beginIncoming` 与 Windows `BeginIncomingAsync`）
    public static func validateIncomingBegin(id: String, sha: String, size: Int64) -> Bool {
        let lowerSha = sha.lowercased()
        guard id.count >= minTransferIdLength, isLowercaseHex(id) else { return false }
        guard lowerSha.count == 64, isLowercaseHex(lowerSha) else { return false }
        guard size >= 0 else { return false }
        return true
    }

    /// 计算断点续传偏移量：
    /// - 若已有 `.part` 大小在 `0...expectedSize` 之间，则从已有长度继续接收；
    /// - 若已有 `.part` 大于 `expectedSize`，说明临时文件不匹配或损坏，需删除并归零重传。
    public static func resolveResumeOffset(
        existingPartSize: Int64,
        expectedTotalSize: Int64
    ) -> (offset: Int64, shouldResetPart: Bool) {
        guard expectedTotalSize >= 0 else { return (0, true) }
        if existingPartSize <= 0 {
            return (0, false)
        }
        if existingPartSize > expectedTotalSize {
            return (0, true)
        }
        return (existingPartSize, false)
    }

    /// 校验可用磁盘空间是否足够接收文件
    public static func hasSufficientDiskSpace(
        availableBytes: Int64,
        totalSize: Int64,
        resumeOffset: Int64,
        requiresCopyToFinal: Bool = false
    ) -> Bool {
        let remaining = max(0, totalSize - max(0, resumeOffset))
        let extraCopy = requiresCopyToFinal ? max(0, totalSize) : 0
        let required = remaining + extraCopy + minFreeReserveBytes
        return availableBytes >= required
    }

    // MARK: 局域网文件消息构造与解析

    public struct FileBeginMessage: Equatable {
        public let id: String
        public let name: String
        public let size: Int64
        public let sha: String
        public let mime: String
        public let to: String?
        public let fromName: String?

        public init(
            id: String,
            name: String,
            size: Int64,
            sha: String,
            mime: String,
            to: String? = nil,
            fromName: String? = nil
        ) {
            self.id = id
            self.name = name
            self.size = size
            self.sha = sha.lowercased()
            self.mime = mime
            self.to = to
            self.fromName = fromName
        }

        public func toClipMessage(sNonce: String, cNonce: String) -> ClipMessage {
            var fields: [String: Any?] = [
                "s": sNonce,
                "c": cNonce,
                "id": id,
                "name": name,
                "size": size,
                "sha": sha,
                "mime": mime,
            ]
            if let to, !to.isEmpty {
                fields["to"] = to
            }
            if let fromName, !fromName.isEmpty {
                fields["fromName"] = fromName
            }
            return ClipMessage.of("fbeg", fields: fields)
        }

        public static func parse(_ msg: ClipMessage) -> FileBeginMessage? {
            guard msg.op == "fbeg", let id = msg.str("id") else { return nil }
            let size = msg.long("size")
            let sha = (msg.str("sha") ?? "").lowercased()
            let name = FileTransferProtocol.safeFileName(msg.str("name") ?? "file")
            let mime = msg.str("mime") ?? "application/octet-stream"
            let to = msg.str("to")
            let fromName = msg.str("fromName")
            return FileBeginMessage(
                id: id,
                name: name,
                size: size,
                sha: sha,
                mime: mime,
                to: to,
                fromName: fromName
            )
        }
    }

    public struct FileOkMessage: Equatable {
        public let id: String
        public let offset: Int64
        public let why: String?

        public init(id: String, offset: Int64, why: String? = nil) {
            self.id = id
            self.offset = offset
            self.why = why
        }

        public func toClipMessage(sNonce: String, cNonce: String) -> ClipMessage {
            var fields: [String: Any?] = [
                "s": sNonce,
                "c": cNonce,
                "id": id,
                "off": offset,
            ]
            if let why, !why.isEmpty {
                fields["why"] = why
            }
            return ClipMessage.of("fok", fields: fields)
        }

        public static func parse(_ msg: ClipMessage) -> FileOkMessage? {
            guard msg.op == "fok", let id = msg.str("id") else { return nil }
            return FileOkMessage(id: id, offset: msg.long("off"), why: msg.str("why"))
        }
    }

    public struct FileDataMessage: Equatable {
        public let id: String
        public let offset: Int64
        public let data: Data

        public init(id: String, offset: Int64, data: Data) {
            self.id = id
            self.offset = offset
            self.data = data
        }

        public func toClipMessage(sNonce: String, cNonce: String) -> ClipMessage {
            ClipMessage.of(
                "fdat",
                fields: ["s": sNonce, "c": cNonce, "id": id, "off": offset],
                body: data
            )
        }

        public static func parse(_ msg: ClipMessage) -> FileDataMessage? {
            guard msg.op == "fdat", let id = msg.str("id") else { return nil }
            return FileDataMessage(id: id, offset: msg.long("off"), data: msg.body)
        }
    }

    public struct FileAckMessage: Equatable {
        public let id: String
        public let offset: Int64

        public init(id: String, offset: Int64) {
            self.id = id
            self.offset = offset
        }

        public func toClipMessage(sNonce: String, cNonce: String) -> ClipMessage {
            ClipMessage.of("fack", fields: ["s": sNonce, "c": cNonce, "id": id, "off": offset])
        }

        public static func parse(_ msg: ClipMessage) -> FileAckMessage? {
            guard msg.op == "fack", let id = msg.str("id") else { return nil }
            return FileAckMessage(id: id, offset: msg.long("off"))
        }
    }

    public struct FileEndMessage: Equatable {
        public let id: String

        public init(id: String) {
            self.id = id
        }

        public func toClipMessage(sNonce: String, cNonce: String) -> ClipMessage {
            ClipMessage.of("fend", fields: ["s": sNonce, "c": cNonce, "id": id])
        }

        public static func parse(_ msg: ClipMessage) -> FileEndMessage? {
            guard msg.op == "fend", let id = msg.str("id") else { return nil }
            return FileEndMessage(id: id)
        }
    }

    public struct FileDoneMessage: Equatable {
        public let id: String
        public let ok: Bool
        public let file: String?
        public let relayed: Bool
        public let targetOnline: Bool

        public init(
            id: String,
            ok: Bool,
            file: String? = nil,
            relayed: Bool = false,
            targetOnline: Bool = false
        ) {
            self.id = id
            self.ok = ok
            self.file = file
            self.relayed = relayed
            self.targetOnline = targetOnline
        }

        public func toClipMessage(sNonce: String, cNonce: String) -> ClipMessage {
            var fields: [String: Any?] = [
                "s": sNonce,
                "c": cNonce,
                "id": id,
                "ok": ok,
            ]
            if let file, !file.isEmpty {
                fields["file"] = file
            }
            if relayed {
                fields["relay"] = true
                fields["online"] = targetOnline
            }
            return ClipMessage.of("fdone", fields: fields)
        }

        public static func parse(_ msg: ClipMessage) -> FileDoneMessage? {
            guard msg.op == "fdone", let id = msg.str("id") else { return nil }
            let ok = msg.bool("ok") || msg.str("ok") == "true"
            let relayed = msg.bool("relay") || msg.str("relay") == "true"
            let online = msg.bool("online") || msg.str("online") == "true"
            return FileDoneMessage(
                id: id,
                ok: ok,
                file: msg.str("file"),
                relayed: relayed,
                targetOnline: online
            )
        }
    }

    // MARK: OneDrive 跨网络文件事件与加密块编解码

    public struct CloudFileEvent: Equatable {
        public let id: String
        public let name: String
        public let size: Int64
        public let sha: String
        public let mime: String
        public let from: String
        public let fromName: String
        public let to: String
        public let blob: String
        public let timestampMs: Int64

        public init(
            id: String,
            name: String,
            size: Int64,
            sha: String,
            mime: String,
            from: String,
            fromName: String,
            to: String,
            blob: String,
            timestampMs: Int64
        ) {
            self.id = id
            self.name = name
            self.size = size
            self.sha = sha.lowercased()
            self.mime = mime
            self.from = from
            self.fromName = fromName
            self.to = to
            self.blob = blob
            self.timestampMs = timestampMs
        }

        public func toClipMessage() -> ClipMessage {
            ClipMessage.of(
                "file",
                fields: [
                    "id": id,
                    "name": name,
                    "size": size,
                    "sha": sha,
                    "mime": mime,
                    "from": from,
                    "fromName": fromName,
                    "to": to,
                    "blob": blob,
                    "ts": timestampMs,
                ]
            )
        }

        public static func parse(_ msg: ClipMessage) -> CloudFileEvent? {
            guard msg.op == "file",
                  let id = msg.str("id"), !id.isEmpty,
                  let to = msg.str("to"), !to.isEmpty,
                  let rawBlob = msg.str("blob"), !rawBlob.isEmpty else {
                return nil
            }
            return CloudFileEvent(
                id: id,
                name: FileTransferProtocol.safeFileName(msg.str("name") ?? "file"),
                size: msg.long("size"),
                sha: (msg.str("sha") ?? "").lowercased(),
                mime: msg.str("mime") ?? "application/octet-stream",
                from: msg.str("from") ?? "",
                fromName: msg.str("fromName") ?? "设备",
                to: to,
                blob: FileTransferProtocol.safeFileName(rawBlob),
                timestampMs: msg.long("ts")
            )
        }
    }

    public static func oneDriveEventName(timestampMs: Int64, from: String, id: String) -> String {
        String(format: "%014lld_%@_%@.ifb", timestampMs, from, id)
    }

    public static func parseOneDriveEventName(_ name: String) -> (timestampMs: Int64, from: String, id: String)? {
        guard name.hasSuffix(".ifb") else { return nil }
        let stem = String(name.dropLast(4))
        let parts = stem.split(separator: "_", omittingEmptySubsequences: false)
        guard parts.count == 3,
              let ts = Int64(parts[0]),
              !parts[1].isEmpty,
              !parts[2].isEmpty else {
            return nil
        }
        return (ts, String(parts[1]), String(parts[2]))
    }

    public enum CloudBlobError: Error, LocalizedError, Equatable {
        case cancelled
        case invalidFormat
        case truncated
        case decryptFailed
        case checksumMismatch
        case sizeMismatch

        public var errorDescription: String? {
            switch self {
            case .cancelled: return "已取消"
            case .invalidFormat: return "云端文件格式错误"
            case .truncated: return "云端文件不完整"
            case .decryptFailed: return "解密失败（钥匙不同？）"
            case .checksumMismatch: return "校验不通过"
            case .sizeMismatch: return "文件大小不一致"
            }
        }
    }

    /// 流式分块加密源文件为 OneDrive `blob/*.bin` 格式（`[4 字节大端长度][AES-GCM 密封块]`），
    /// 同时计算原文件 SHA-256 与总字节数。内存峰值仅约 1 个分块（默认 4 MiB，Share Extension 可传入更小块大小如 512 KiB 或 1 MiB）。
    public static func encryptFileToCloudBlob(
        inputURL: URL,
        outputURL: URL,
        encKey: Data,
        chunkSize: Int = cloudChunkSize,
        onProgress: ((Int64) -> Void)? = nil,
        isCancelled: (() -> Bool)? = nil
    ) throws -> (totalBytes: Int64, sha256Hex: String) {
        let effectiveChunk = max(1, min(chunkSize, cloudChunkSize))
        let fm = FileManager.default
        if fm.fileExists(atPath: outputURL.path) {
            try fm.removeItem(at: outputURL)
        }
        fm.createFile(atPath: outputURL.path, contents: nil)

        let reader = try FileHandle(forReadingFrom: inputURL)
        defer { try? reader.close() }
        let writer = try FileHandle(forWritingTo: outputURL)
        defer { try? writer.close() }

        var sha = SHA256()
        var totalBytes: Int64 = 0

        while true {
            if isCancelled?() == true {
                throw CloudBlobError.cancelled
            }
            var plainChunk = Data()
            try autoreleasepool {
                while plainChunk.count < effectiveChunk {
                    let want = effectiveChunk - plainChunk.count
                    guard let piece = try reader.read(upToCount: want), !piece.isEmpty else {
                        break
                    }
                    plainChunk.append(piece)
                }
            }
            if plainChunk.isEmpty {
                break
            }
            try autoreleasepool {
                sha.update(data: plainChunk)
                totalBytes += Int64(plainChunk.count)
                let sealed = try ClipSyncCrypto.seal(key: encKey, plain: plainChunk)
                var lenBE = UInt32(sealed.count).bigEndian
                let lenData = withUnsafeBytes(of: &lenBE) { Data($0) }
                try writer.write(contentsOf: lenData)
                try writer.write(contentsOf: sealed)
            }
            onProgress?(totalBytes)
            if plainChunk.count < effectiveChunk {
                break
            }
        }

        let digestHex = sha.finalize().map { String(format: "%02x", $0) }.joined()
        return (totalBytes, digestHex)
    }

    /// 流式解密 OneDrive `blob/*.bin` 文件并校验整文件 SHA-256（可选同时校验大小）
    public static func decryptCloudBlobToFile(
        inputURL: URL,
        outputURL: URL,
        encKey: Data,
        expectedSha256: String,
        expectedSize: Int64? = nil,
        onProgress: ((Int64) -> Void)? = nil,
        isCancelled: (() -> Bool)? = nil
    ) throws -> Int64 {
        let fm = FileManager.default
        if fm.fileExists(atPath: outputURL.path) {
            try fm.removeItem(at: outputURL)
        }
        fm.createFile(atPath: outputURL.path, contents: nil)

        let reader = try FileHandle(forReadingFrom: inputURL)
        defer { try? reader.close() }
        let writer = try FileHandle(forWritingTo: outputURL)
        defer { try? writer.close() }

        var sha = SHA256()
        var totalPlain: Int64 = 0

        while true {
            if isCancelled?() == true {
                throw CloudBlobError.cancelled
            }
            let header = try readExact(from: reader, count: 4)
            if header.isEmpty {
                break
            }
            guard header.count == 4 else {
                throw CloudBlobError.truncated
            }
            let n = (Int(header[0]) << 24)
                | (Int(header[1]) << 16)
                | (Int(header[2]) << 8)
                | Int(header[3])
            guard n >= cloudMinSealedFrameBytes && n <= cloudMaxSealedFrameBytes else {
                throw CloudBlobError.invalidFormat
            }
            let sealed = try readExact(from: reader, count: n)
            guard sealed.count == n else {
                throw CloudBlobError.truncated
            }
            try autoreleasepool {
                guard let plain = ClipSyncCrypto.open(key: encKey, sealed: sealed) else {
                    throw CloudBlobError.decryptFailed
                }
                sha.update(data: plain)
                try writer.write(contentsOf: plain)
                totalPlain += Int64(plain.count)
            }
            onProgress?(totalPlain)
        }

        let actualSha = sha.finalize().map { String(format: "%02x", $0) }.joined()
        guard actualSha == expectedSha256.lowercased() else {
            throw CloudBlobError.checksumMismatch
        }
        if let expectedSize, expectedSize >= 0, totalPlain != expectedSize {
            throw CloudBlobError.sizeMismatch
        }
        return totalPlain
    }

    private static func readExact(from handle: FileHandle, count: Int) throws -> Data {
        var out = Data()
        out.reserveCapacity(count)
        while out.count < count {
            let need = count - out.count
            guard let chunk = try handle.read(upToCount: need), !chunk.isEmpty else {
                break
            }
            out.append(chunk)
        }
        return out
    }

    // MARK: 设备表 (`peers`) 与改名

    public struct Peer: Codable, Equatable, Identifiable {
        public let id: String
        public let name: String
        public let plat: String
        public let online: Bool
        public let seen: Int64
        public let hub: Bool

        public init(id: String, name: String, plat: String, online: Bool, seen: Int64, hub: Bool) {
            self.id = id
            self.name = name
            self.plat = plat
            self.online = online
            self.seen = seen
            self.hub = hub
        }

        public var platformLabel: String {
            if hub || plat == "windows" { return "电脑" }
            if plat == "ios" { return "iPhone" }
            return "安卓"
        }

        public func withOnline(_ isOnline: Bool) -> Peer {
            Peer(id: id, name: name, plat: plat, online: isOnline, seen: seen, hub: hub)
        }
    }

    /// 解析 Windows 广播的 `peers` JSON 数组（同时兼容 Bool 与字符串 `"true"`）
    public static func parsePeersJSON(_ data: Data) -> [Peer] {
        guard let arr = (try? JSONSerialization.jsonObject(with: data, options: [])) as? [[String: Any]] else {
            return []
        }
        var out: [Peer] = []
        for obj in arr {
            guard let id = obj["id"] as? String, !id.isEmpty else { continue }
            let name = (obj["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            let plat = (obj["plat"] as? String) ?? "android"
            let online = boolValue(obj["online"])
            let seen = int64Value(obj["seen"])
            let hub = boolValue(obj["hub"])
            out.append(Peer(
                id: id,
                name: (name?.isEmpty == false) ? name! : "设备",
                plat: plat,
                online: online,
                seen: seen,
                hub: hub
            ))
        }
        return out
    }

    public static func encodePeersJSON(_ peers: [Peer]) -> Data {
        let arr: [[String: Any]] = peers.map { p in
            [
                "id": p.id,
                "name": p.name,
                "plat": p.plat,
                "online": p.online,
                "seen": p.seen,
                "hub": p.hub,
            ]
        }
        return (try? JSONSerialization.data(withJSONObject: arr, options: [])) ?? Data("[]".utf8)
    }

    public static func makeRenameMessage(
        sNonce: String,
        cNonce: String,
        deviceId: String,
        newName: String
    ) -> ClipMessage {
        let clean = String(newName.trimmingCharacters(in: .whitespacesAndNewlines).prefix(maxDeviceNameLength))
        return ClipMessage.of("rename", fields: ["s": sNonce, "c": cNonce, "id": deviceId, "name": clean])
    }

    private static func boolValue(_ raw: Any?) -> Bool {
        if let b = raw as? Bool { return b }
        if let n = raw as? NSNumber, CFGetTypeID(n) == CFBooleanGetTypeID() { return n.boolValue }
        if let s = raw as? String { return s.lowercased() == "true" }
        return false
    }

    private static func int64Value(_ raw: Any?) -> Int64 {
        if let i = raw as? Int64 { return i }
        if let i = raw as? Int { return Int64(i) }
        if let n = raw as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID() { return n.int64Value }
        if let s = raw as? String, let v = Int64(s) { return v }
        return 0
    }

    // MARK: MIME 类型与格式化

    public static func mimeType(forFileName name: String) -> String {
        let ext = splitFileName(name).ext.lowercased()
        switch ext {
        case ".png": return "image/png"
        case ".jpg", ".jpeg": return "image/jpeg"
        case ".gif": return "image/gif"
        case ".webp": return "image/webp"
        case ".heic", ".heif": return "image/heic"
        case ".mp4", ".m4v": return "video/mp4"
        case ".mov": return "video/quicktime"
        case ".mp3": return "audio/mpeg"
        case ".m4a": return "audio/mp4"
        case ".wav": return "audio/wav"
        case ".pdf": return "application/pdf"
        case ".txt", ".log", ".md": return "text/plain"
        case ".json": return "application/json"
        case ".zip": return "application/zip"
        case ".doc": return "application/msword"
        case ".docx": return "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        case ".xls": return "application/vnd.ms-excel"
        case ".xlsx": return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        case ".ppt": return "application/vnd.ms-powerpoint"
        case ".pptx": return "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        default: return "application/octet-stream"
        }
    }

    public static func formatByteCount(_ bytes: Int64) -> String {
        let b = Double(max(0, bytes))
        if b < 1024 { return "\(max(0, bytes)) B" }
        if b < 1024 * 1024 { return String(format: "%.1f KB", b / 1024.0) }
        if b < 1024 * 1024 * 1024 { return String(format: "%.1f MB", b / (1024.0 * 1024.0)) }
        return String(format: "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
    }

    public static func formatSpeed(_ bytesPerSecond: Double) -> String {
        guard bytesPerSecond.isFinite && bytesPerSecond > 0 else { return "" }
        if bytesPerSecond < 1024 { return String(format: "%.0f B/s", bytesPerSecond) }
        if bytesPerSecond < 1024 * 1024 { return String(format: "%.1f KB/s", bytesPerSecond / 1024.0) }
        return String(format: "%.1f MB/s", bytesPerSecond / (1024.0 * 1024.0))
    }

    /// 传输速度估算器（基于最近滑动样本，平滑且无除零）
    public struct SpeedEstimator {
        private var samples: [(time: TimeInterval, bytes: Int64)] = []
        private let windowSec: TimeInterval

        public init(windowSec: TimeInterval = 2.0) {
            self.windowSec = max(0.3, windowSec)
        }

        public mutating func reset() {
            samples.removeAll(keepingCapacity: true)
        }

        @discardableResult
        public mutating func record(bytes: Int64, at timestamp: TimeInterval) -> Double {
            samples.append((timestamp, bytes))
            let cutoff = timestamp - windowSec
            while samples.count > 2 && samples[1].time < cutoff {
                samples.removeFirst()
            }
            guard let first = samples.first, let last = samples.last else { return 0 }
            let dt = last.time - first.time
            guard dt >= 0.05 else { return 0 }
            let db = last.bytes - first.bytes
            guard db > 0 else { return 0 }
            return Double(db) / dt
        }
    }
}
