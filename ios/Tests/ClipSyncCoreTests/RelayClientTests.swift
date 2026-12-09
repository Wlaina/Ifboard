import XCTest
@testable import ClipSyncCore

/// 中转地址规范化与连接地址：与安卓 ClipRelay.normalize、Windows NormalizeRelayUrl 一致
final class RelayClientTests: XCTestCase {
    func testNormalize() {
        XCTAssertEqual("wss://relay.example.workers.dev", RelayClient.normalize("https://relay.example.workers.dev/"))
        XCTAssertEqual("wss://relay.example.workers.dev", RelayClient.normalize("  relay.example.workers.dev  "))
        XCTAssertEqual("ws://127.0.0.1:8787", RelayClient.normalize("http://127.0.0.1:8787"))
        XCTAssertEqual("wss://a.b", RelayClient.normalize("wss://a.b//"))
        XCTAssertNil(RelayClient.normalize(""))
        XCTAssertNil(RelayClient.normalize("   "))
        XCTAssertNil(RelayClient.normalize(nil))
    }

    func testEndpointURL() {
        let room = String(repeating: "ab", count: 32)
        XCTAssertEqual(
            "wss://a.b/v1/\(room)?dev=is0123456789",
            RelayClient.endpointURL(base: "wss://a.b", room: room, dev: "is0123456789")
        )
        // 设备号里的特殊字符要转义，不能把查询串弄坏
        XCTAssertEqual(
            "wss://a.b/v1/\(room)?dev=a%26b%3Dc",
            RelayClient.endpointURL(base: "wss://a.b", room: room, dev: "a&b=c")
        )
    }

    func testParseXferNotice() {
        let xid = "00112233445566778899aabbccddeeff"
        XCTAssertEqual(RelayClient.parseXferNotice("xfer \(xid)"), xid)
        XCTAssertEqual(RelayClient.parseXferNotice("xfer  \(xid)\n"), xid)
        XCTAssertNil(RelayClient.parseXferNotice("xfer "))
        XCTAssertNil(RelayClient.parseXferNotice("xfer"))
        XCTAssertNil(RelayClient.parseXferNotice("replayed"))
        XCTAssertNil(RelayClient.parseXferNotice("files"))
        XCTAssertNil(RelayClient.parseXferNotice("pong"))
    }
}
