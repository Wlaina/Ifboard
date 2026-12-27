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
        XCTAssertNil(RelayClient.normalize("https://"))
        XCTAssertNil(RelayClient.normalize("ftp://a.b"))
        XCTAssertNil(RelayClient.normalize("https://user@a.b"))
        XCTAssertNil(RelayClient.normalize("https://a.b?x=1"))
        XCTAssertEqual("wss://a.b", RelayClient.normalize("Https://a.b/health"))
    }

    func testPlainAddressesAreOnlyAcceptedOnTheLan() {
        for ok in ["http://192.168.1.20:9854", "ws://10.0.0.8:9854", "http://nas.local:9854", "http://nas:9854",
                   "http://100.100.1.2:9854", "http://[fd00::8]:9854", "https://relay.example.com"] {
            XCTAssertNotNil(RelayClient.normalize(ok), ok)
        }
        for bad in ["http://relay.example.com", "HTTP://relay.example.com:8080", "ws://relay.example.com",
                    "http://203.0.113.5:9854", "http://3405803781:9854"] {
            XCTAssertNil(RelayClient.normalize(bad), bad)
        }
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

    func testConfirmTimeoutFormula() {
        XCTAssertEqual(RelayClient.confirmTimeout(bytes: 0), 8.0, accuracy: 0.001)
        XCTAssertEqual(RelayClient.confirmTimeout(bytes: 50_000), 9.0, accuracy: 0.001)
        XCTAssertEqual(RelayClient.confirmTimeout(bytes: 500_000), 18.0, accuracy: 0.001)
    }
}
