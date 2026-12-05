import CryptoKit
import Foundation
import XCTest
@testable import ClipSyncCore

/// 文件互传 v3 协议与 OneDrive 云端分块编解码单元测试（只使用构造假数据）
final class FileTransferProtocolTests: XCTestCase {
    private let testSecret = Data((0..<15).map { UInt8(($0 * 17 + 3) & 0xff) })

    func testProtocolConstantsMatchAndroidAndWindows() {
        XCTAssertEqual(FileTransferProtocol.chunkSize, 512 * 1024)
        XCTAssertEqual(FileTransferProtocol.windowChunks, 6)
        XCTAssertEqual(FileTransferProtocol.stepTimeoutSec, 30.0)
        XCTAssertEqual(FileTransferProtocol.doneTimeoutSec, 120.0)
        XCTAssertEqual(FileTransferProtocol.cloudChunkSize, 4 * 1024 * 1024)
        XCTAssertEqual(FileTransferProtocol.cloudUploadChunkSize % 327_680, 0)
        XCTAssertEqual(FileTransferProtocol.cloudUploadChunkSize, 327_680 * 8)
        XCTAssertEqual(FileTransferProtocol.davFallbackMaxTotalBytes, 20 * 1024 * 1024)
        XCTAssertEqual(FileTransferProtocol.transferIdLength, 24)
        XCTAssertEqual(FileTransferProtocol.minTransferIdLength, 16)
    }

    func testSafeFileNameStripsPathsIllegalCharsAndLimitsLength() {
        XCTAssertEqual(FileTransferProtocol.safeFileName("../../etc/passwd"), "passwd")
        XCTAssertEqual(FileTransferProtocol.safeFileName("C:\\Users\\Alice\\report:2026*.pdf"), "report_2026_.pdf")
        XCTAssertEqual(FileTransferProtocol.safeFileName("  ..hidden.txt..  "), "hidden.txt")
        XCTAssertEqual(FileTransferProtocol.safeFileName("..."), "file")
        XCTAssertEqual(FileTransferProtocol.safeFileName("   "), "file")
        XCTAssertEqual(FileTransferProtocol.safeFileName(""), "file")
        XCTAssertEqual(FileTransferProtocol.safeFileName("a\u{0000}b\u{001F}c<d>e\"f|g?h*i.png"), "a_b_c_d_e_f_g_h_i.png")
        XCTAssertEqual(FileTransferProtocol.safeFileName("中文照片 2026.heic"), "中文照片 2026.heic")

        let overlong = String(repeating: "a", count: 150) + ".txt"
        let cleaned = FileTransferProtocol.safeFileName(overlong)
        XCTAssertLessThanOrEqual(cleaned.count, 120)
        XCTAssertEqual(cleaned.count, 120)
    }

    func testUniqueFileNameHandlesDuplicatesAndExtensions() {
        var existing: Set<String> = ["photo.jpg", "photo (1).jpg", "photo (2).jpg"]
        let next = FileTransferProtocol.uniqueFileName(desired: "photo.jpg") { existing.contains($0) }
        XCTAssertEqual(next, "photo (3).jpg")

        existing.insert("README")
        XCTAssertEqual(
            FileTransferProtocol.uniqueFileName(desired: "README") { existing.contains($0) },
            "README (1)"
        )

        existing.insert("backup.tar.gz")
        XCTAssertEqual(
            FileTransferProtocol.uniqueFileName(desired: "backup.tar.gz") { existing.contains($0) },
            "backup.tar (1).gz"
        )

        // 无冲突直接返回清洗后的原名
        XCTAssertEqual(
            FileTransferProtocol.uniqueFileName(desired: "../fresh.pdf") { existing.contains($0) },
            "fresh.pdf"
        )
    }

    func testValidateIncomingBegin() {
        let validSha = String(repeating: "a", count: 64)
        let validId = String(validSha.prefix(24))
        XCTAssertTrue(FileTransferProtocol.validateIncomingBegin(id: validId, sha: validSha, size: 0))
        XCTAssertTrue(FileTransferProtocol.validateIncomingBegin(id: String(repeating: "0", count: 16), sha: validSha.uppercased(), size: 12345))

        // ID 太短 / 含非小写十六进制
        XCTAssertFalse(FileTransferProtocol.validateIncomingBegin(id: "0123456789abcde", sha: validSha, size: 10))
        XCTAssertFalse(FileTransferProtocol.validateIncomingBegin(id: "ABCDEF0123456789", sha: validSha, size: 10))
        XCTAssertFalse(FileTransferProtocol.validateIncomingBegin(id: "zzzzzzzzzzzzzzzz", sha: validSha, size: 10))
        // SHA 长度不对 / 非法字符
        XCTAssertFalse(FileTransferProtocol.validateIncomingBegin(id: validId, sha: "1234", size: 10))
        XCTAssertFalse(FileTransferProtocol.validateIncomingBegin(id: validId, sha: String(repeating: "g", count: 64), size: 10))
        // 负大小
        XCTAssertFalse(FileTransferProtocol.validateIncomingBegin(id: validId, sha: validSha, size: -1))
    }

    func testResumeOffsetAndDiskSpaceChecks() {
        XCTAssertEqual(FileTransferProtocol.resolveResumeOffset(existingPartSize: 0, expectedTotalSize: 1000).offset, 0)
        XCTAssertFalse(FileTransferProtocol.resolveResumeOffset(existingPartSize: 0, expectedTotalSize: 1000).shouldResetPart)

        let partial = FileTransferProtocol.resolveResumeOffset(existingPartSize: 512, expectedTotalSize: 1000)
        XCTAssertEqual(partial.offset, 512)
        XCTAssertFalse(partial.shouldResetPart)

        let complete = FileTransferProtocol.resolveResumeOffset(existingPartSize: 1000, expectedTotalSize: 1000)
        XCTAssertEqual(complete.offset, 1000)
        XCTAssertFalse(complete.shouldResetPart)

        let overflow = FileTransferProtocol.resolveResumeOffset(existingPartSize: 1500, expectedTotalSize: 1000)
        XCTAssertEqual(overflow.offset, 0)
        XCTAssertTrue(overflow.shouldResetPart)

        let reserve = FileTransferProtocol.minFreeReserveBytes
        XCTAssertTrue(FileTransferProtocol.hasSufficientDiskSpace(availableBytes: reserve + 1000, totalSize: 2000, resumeOffset: 1000))
        XCTAssertFalse(FileTransferProtocol.hasSufficientDiskSpace(availableBytes: reserve + 999, totalSize: 2000, resumeOffset: 1000))
        XCTAssertFalse(FileTransferProtocol.hasSufficientDiskSpace(availableBytes: reserve + 1500, totalSize: 2000, resumeOffset: 1000, requiresCopyToFinal: true))
    }

    func testLanXferMessagesRoundTripOverSecureChannel() throws {
        let k1 = Data(repeating: 0x11, count: 32)
        let k2 = Data(repeating: 0x22, count: 32)
        let sender = SecureChannel(sendKey: k1, recvKey: k2)
        let receiver = SecureChannel(sendKey: k2, recvKey: k1)

        let sNonce = "serverNonce123"
        let cNonce = "clientNonce456"
        let sha = String(repeating: "9", count: 64)
        let id = FileTransferProtocol.transferId(fromSha256: sha)
        XCTAssertEqual(id.count, 24)

        // 1. fbeg
        let beg = FileTransferProtocol.FileBeginMessage(
            id: id,
            name: "demo.pdf",
            size: 1048576,
            sha: sha,
            mime: "application/pdf",
            to: "ad1234567890",
            fromName: "TestPhone"
        )
        let sealedBeg = try sender.seal(beg.toClipMessage(sNonce: sNonce, cNonce: cNonce).encode())
        let decodedBegMsg = try XCTUnwrap(ClipMessage.decode(try XCTUnwrap(receiver.open(sealedBeg))))
        XCTAssertEqual(decodedBegMsg.str("s"), sNonce)
        XCTAssertEqual(decodedBegMsg.str("c"), cNonce)
        XCTAssertEqual(FileTransferProtocol.FileBeginMessage.parse(decodedBegMsg), beg)

        // 2. fok（续传偏移与拒收）
        let okResume = FileTransferProtocol.FileOkMessage(id: id, offset: 524288)
        let sealedOk = try receiver.seal(okResume.toClipMessage(sNonce: sNonce, cNonce: cNonce).encode())
        let parsedOk = FileTransferProtocol.FileOkMessage.parse(try XCTUnwrap(ClipMessage.decode(try XCTUnwrap(sender.open(sealedOk)))))
        XCTAssertEqual(parsedOk, okResume)

        let okReject = FileTransferProtocol.FileOkMessage(id: id, offset: -1, why: "手机存储空间不足")
        let sealedReject = try receiver.seal(okReject.toClipMessage(sNonce: sNonce, cNonce: cNonce).encode())
        let parsedReject = FileTransferProtocol.FileOkMessage.parse(try XCTUnwrap(ClipMessage.decode(try XCTUnwrap(sender.open(sealedReject)))))
        XCTAssertEqual(parsedReject, okReject)

        // 3. fdat + fack
        let payload = Data((0..<4096).map { UInt8($0 & 0xff) })
        let dat = FileTransferProtocol.FileDataMessage(id: id, offset: 524288, data: payload)
        let sealedDat = try sender.seal(dat.toClipMessage(sNonce: sNonce, cNonce: cNonce).encode())
        let parsedDat = FileTransferProtocol.FileDataMessage.parse(try XCTUnwrap(ClipMessage.decode(try XCTUnwrap(receiver.open(sealedDat)))))
        XCTAssertEqual(parsedDat, dat)

        let ack = FileTransferProtocol.FileAckMessage(id: id, offset: 528384)
        let sealedAck = try receiver.seal(ack.toClipMessage(sNonce: sNonce, cNonce: cNonce).encode())
        let parsedAck = FileTransferProtocol.FileAckMessage.parse(try XCTUnwrap(ClipMessage.decode(try XCTUnwrap(sender.open(sealedAck)))))
        XCTAssertEqual(parsedAck, ack)

        // 4. fend + fdone (relay)
        let end = FileTransferProtocol.FileEndMessage(id: id)
        let sealedEnd = try sender.seal(end.toClipMessage(sNonce: sNonce, cNonce: cNonce).encode())
        let parsedEnd = FileTransferProtocol.FileEndMessage.parse(try XCTUnwrap(ClipMessage.decode(try XCTUnwrap(receiver.open(sealedEnd)))))
        XCTAssertEqual(parsedEnd, end)

        let done = FileTransferProtocol.FileDoneMessage(id: id, ok: true, file: "demo.pdf", relayed: true, targetOnline: false)
        let sealedDone = try receiver.seal(done.toClipMessage(sNonce: sNonce, cNonce: cNonce).encode())
        let parsedDone = FileTransferProtocol.FileDoneMessage.parse(try XCTUnwrap(ClipMessage.decode(try XCTUnwrap(sender.open(sealedDone)))))
        XCTAssertEqual(parsedDone, done)
    }

    func testCloudFileEventAndEventNameRoundTrip() throws {
        let name = FileTransferProtocol.oneDriveEventName(timestampMs: 1700000000123, from: "is0102030405", id: "abcdef0123456789")
        XCTAssertEqual(name, "01700000000123_is0102030405_abcdef0123456789.ifb")

        let parsed = try XCTUnwrap(FileTransferProtocol.parseOneDriveEventName(name))
        XCTAssertEqual(parsed.timestampMs, 1700000000123)
        XCTAssertEqual(parsed.from, "is0102030405")
        XCTAssertEqual(parsed.id, "abcdef0123456789")
        XCTAssertNil(FileTransferProtocol.parseOneDriveEventName("bad_name.txt"))

        let ev = FileTransferProtocol.CloudFileEvent(
            id: "abcdef0123456789",
            name: "clip.mp4",
            size: 9876543,
            sha: String(repeating: "f", count: 64),
            mime: "video/mp4",
            from: "is0102030405",
            fromName: "My iPhone",
            to: "pc1122334455",
            blob: "abcdef0123456789.bin",
            timestampMs: 1700000000123
        )
        let encoded = ev.toClipMessage().encode()
        let decoded = try XCTUnwrap(ClipMessage.decode(encoded))
        XCTAssertEqual(FileTransferProtocol.CloudFileEvent.parse(decoded), ev)
    }

    func testCloudBlobStreamEncryptDecryptMultiChunkAndTamperDetection() throws {
        let keys = try ClipSyncKeys.fromSecret(testSecret)
        let tmpDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("ifb-xfer-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmpDir) }

        // 1. 多块文件（使用较小分块 1024 字节测试跨多块流式加密/解密与大端 4 字节帧头格式）
        let srcURL = tmpDir.appendingPathComponent("src.bin")
        let encURL = tmpDir.appendingPathComponent("enc.bin")
        let dstURL = tmpDir.appendingPathComponent("dst.bin")
        let original = Data((0..<3500).map { UInt8(($0 * 31 + 7) & 0xff) })
        try original.write(to: srcURL)

        let (total, sha) = try FileTransferProtocol.encryptFileToCloudBlob(
            inputURL: srcURL,
            outputURL: encURL,
            encKey: keys.enc,
            chunkSize: 1024
        )
        XCTAssertEqual(total, Int64(original.count))
        XCTAssertEqual(sha.count, 64)

        // 核验首帧 4 字节大端长度 == 12(nonce) + 1024(ciphertext) + 16(tag) = 1052
        let encData = try Data(contentsOf: encURL)
        let firstLen = (Int(encData[0]) << 24) | (Int(encData[1]) << 16) | (Int(encData[2]) << 8) | Int(encData[3])
        XCTAssertEqual(firstLen, 1024 + 28)

        let decodedSize = try FileTransferProtocol.decryptCloudBlobToFile(
            inputURL: encURL,
            outputURL: dstURL,
            encKey: keys.enc,
            expectedSha256: sha,
            expectedSize: total
        )
        XCTAssertEqual(decodedSize, total)
        XCTAssertEqual(try Data(contentsOf: dstURL), original)

        // 2. 篡改密文应报 decryptFailed
        var tampered = encData
        tampered[10] ^= 0xff
        let badURL = tmpDir.appendingPathComponent("bad.bin")
        try tampered.write(to: badURL)
        XCTAssertThrowsError(try FileTransferProtocol.decryptCloudBlobToFile(
            inputURL: badURL,
            outputURL: dstURL,
            encKey: keys.enc,
            expectedSha256: sha
        )) { err in
            XCTAssertEqual(err as? FileTransferProtocol.CloudBlobError, .decryptFailed)
        }

        // 3. 错误 SHA-256 应报 checksumMismatch
        XCTAssertThrowsError(try FileTransferProtocol.decryptCloudBlobToFile(
            inputURL: encURL,
            outputURL: dstURL,
            encKey: keys.enc,
            expectedSha256: String(repeating: "0", count: 64)
        )) { err in
            XCTAssertEqual(err as? FileTransferProtocol.CloudBlobError, .checksumMismatch)
        }

        // 4. 0 字节空文件往返
        let emptySrc = tmpDir.appendingPathComponent("empty.bin")
        let emptyEnc = tmpDir.appendingPathComponent("empty.enc")
        let emptyDst = tmpDir.appendingPathComponent("empty.dst")
        try Data().write(to: emptySrc)
        let (emptyLen, emptySha) = try FileTransferProtocol.encryptFileToCloudBlob(
            inputURL: emptySrc,
            outputURL: emptyEnc,
            encKey: keys.enc
        )
        XCTAssertEqual(emptyLen, 0)
        XCTAssertEqual(emptySha, "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
        let decryptedEmpty = try FileTransferProtocol.decryptCloudBlobToFile(
            inputURL: emptyEnc,
            outputURL: emptyDst,
            encKey: keys.enc,
            expectedSha256: emptySha,
            expectedSize: 0
        )
        XCTAssertEqual(decryptedEmpty, 0)
    }

    func testPeersParsingAndRenameMessage() throws {
        let json = """
        [
          {"id":"pc01","name":"WorkPC","plat":"windows","online":true,"seen":1700000001000,"hub":true},
          {"id":"ad02","name":"Mi14","plat":"android","online":false,"seen":1700000000000,"hub":false},
          {"id":"is03","name":"MyPhone","plat":"ios","online":true,"seen":1700000002000,"hub":false}
        ]
        """
        let peers = FileTransferProtocol.parsePeersJSON(Data(json.utf8))
        XCTAssertEqual(peers.count, 3)
        XCTAssertTrue(peers[0].hub)
        XCTAssertEqual(peers[0].platformLabel, "电脑")
        XCTAssertEqual(peers[1].platformLabel, "安卓")
        XCTAssertEqual(peers[2].platformLabel, "iPhone")

        let reencoded = FileTransferProtocol.encodePeersJSON(peers)
        XCTAssertEqual(FileTransferProtocol.parsePeersJSON(reencoded), peers)

        let renameMsg = FileTransferProtocol.makeRenameMessage(
            sNonce: "s1",
            cNonce: "c1",
            deviceId: "is03",
            newName: "  " + String(repeating: "名", count: 50) + "  "
        )
        XCTAssertEqual(renameMsg.op, "rename")
        XCTAssertEqual(renameMsg.str("id"), "is03")
        XCTAssertEqual(renameMsg.str("name")?.count, 40)
    }

    func testSpeedEstimatorAndFormatting() {
        var estimator = FileTransferProtocol.SpeedEstimator(windowSec: 2.0)
        XCTAssertEqual(estimator.record(bytes: 0, at: 10.0), 0)
        let rate = estimator.record(bytes: 1_048_576, at: 11.0)
        XCTAssertEqual(rate, 1_048_576, accuracy: 1.0)
        XCTAssertEqual(FileTransferProtocol.formatSpeed(rate), "1.0 MB/s")
        XCTAssertEqual(FileTransferProtocol.formatByteCount(1536), "1.5 KB")
    }
}
