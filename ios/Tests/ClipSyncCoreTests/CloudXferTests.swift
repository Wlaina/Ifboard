import Foundation
import XCTest
@testable import ClipSyncCore

/// 云中转跨网络传文件格式向量（由 Node 生成；与安卓 `CloudXferTest.kt`、Windows 用同一组向量）
final class CloudXferTests: XCTestCase {
    private let xid = "00112233445566778899aabbccddeeff"

    private var store: Data {
        unhex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
    }

    private func unhex(_ string: String) -> Data {
        let chars = Array(string)
        var data = Data(capacity: chars.count / 2)
        var i = 0
        while i + 1 < chars.count {
            let byteStr = String(chars[i...(i + 1)])
            data.append(UInt8(byteStr, radix: 16)!)
            i += 2
        }
        return data
    }

    func testOpensChunksSealedByNode() throws {
        let c0 = unhex("a0a1a2a3a4a5a6a7a8a9aaabaf7e1e4224b9669f0109e8a6635ab4ac11c22a76f7c5620ff47b48ed5f9b3270c4f8a90a917eded4d1df1d1610a4")
        let opened0 = try XCTUnwrap(CloudStore.open(key: store, aad: CloudXfer.chunkAad(xid: xid, index: 0), sealed: c0))
        XCTAssertEqual(String(data: opened0, encoding: .utf8), "Ifboard cloud transfer chunk 0")

        // 块号算进 AAD：换位置必须解不开
        XCTAssertNil(CloudStore.open(key: store, aad: CloudXfer.chunkAad(xid: xid, index: 1), sealed: c0))

        // 空块也能正常解开为空字节
        let c1Empty = unhex("b0b1b2b3b4b5b6b7b8b9babb5274c77d77b04483c94653f32ed1b74d")
        let opened1 = try XCTUnwrap(CloudStore.open(key: store, aad: CloudXfer.chunkAad(xid: xid, index: 1), sealed: c1Empty))
        XCTAssertEqual(opened1, Data())
    }

    func testOpensManifestSealedByNode() throws {
        let sealed = unhex(
            "c0c1c2c3c4c5c6c7c8c9cacb7b6a51454d49ba7ce0b09980088ed8667d42d10d0fd12b8e1ff67d3c004a478e85aff6c610b92660ac29317c9fa247a5af0bbe17b7ef9a3b6290a5384d7215697558a911cbb515d607b7222fc47b3df52d278895e43414bd9b4dd125d07821f3a2b546c6723af8c93369a76c3cea2fafed64b64547d3d2872b48354c9a0f8220581533766de62bfb491757035d2fcc0f97411886e465a74a20ce335f4730d8c509269f1f11d48109ce65023d08c7c8c775b62f5eace672bec0e525827c7d07869ccb46976d9e9e9a7141867dab1d3eabb7fbb4f50e686e53677dcc1709822cb4141618c823ef16f827dd2d32e609be5385d7f42e11f7c99ac4e2511563496bbf6cc4249c46706e00cec82178363dad5d2ece6de5"
        )
        let m = try XCTUnwrap(CloudXfer.openManifest(store: store, sealed: sealed))
        XCTAssertEqual(m.xid, xid)
        XCTAssertEqual(m.name, "测试.txt")
        XCTAssertEqual(m.size, 30)
        XCTAssertEqual(m.sha, "9108ce6f421b46a463a2b5cd89f733202a88ce004e6ca854e189ebd107e88217")
        XCTAssertEqual(m.chunks, 2)
        XCTAssertEqual(m.from, "ad0011223344")
        XCTAssertEqual(m.fromName, "小米 14")
        XCTAssertEqual(m.to, ["pc01"])
        XCTAssertEqual(m.ts, 1_796_800_000_000)

        // 错误密钥或篡改密文必须解不开
        let otherStore = Data(repeating: 0xAA, count: 32)
        XCTAssertNil(CloudXfer.openManifest(store: otherStore, sealed: sealed))
        var tampered = sealed
        tampered[tampered.count - 1] ^= 0x01
        XCTAssertNil(CloudXfer.openManifest(store: store, sealed: tampered))
    }

    func testManifestRoundTripAndChunkCount() throws {
        let m = CloudXfer.Manifest(
            xid: xid,
            name: "a b.zip",
            size: 5,
            sha: "ab",
            mime: "application/zip",
            chunks: 1,
            from: "me",
            fromName: "我",
            to: ["x", "y"],
            ts: 7
        )
        let sealed = try CloudXfer.sealManifest(store: store, manifest: m)
        XCTAssertEqual(CloudXfer.openManifest(store: store, sealed: sealed), m)

        XCTAssertEqual(CloudXfer.chunkCount(size: 0), 1)
        XCTAssertEqual(CloudXfer.chunkCount(size: Int64(CloudXfer.chunkSize)), 1)
        XCTAssertEqual(CloudXfer.chunkCount(size: Int64(CloudXfer.chunkSize) + 1), 2)
        XCTAssertEqual(CloudXfer.chunkCount(size: CloudXfer.maxFileBytes), 25)
    }

    func testNewXidAndPendingListParsing() throws {
        let a = CloudXfer.newXid()
        let b = CloudXfer.newXid()
        XCTAssertEqual(a.count, 32)
        XCTAssertTrue(FileTransferProtocol.isLowercaseHex(a))
        XCTAssertNotEqual(a, b)

        let payload = Data("""
        {
          "xfers": [
            {"xid": "\(xid)", "ts": 1796800000000, "chunks": 2, "size": 12345}
          ],
          "used": 12345,
          "quota": 314572800
        }
        """.utf8)
        let parsed = try CloudXfer.parsePendingResponse(data: payload)
        XCTAssertEqual(parsed.used, 12345)
        XCTAssertEqual(parsed.quota, 314_572_800)
        XCTAssertEqual(parsed.xfers, [
            CloudXfer.Pending(xid: xid, ts: 1_796_800_000_000, chunks: 2, size: 12345),
        ])
    }
}
