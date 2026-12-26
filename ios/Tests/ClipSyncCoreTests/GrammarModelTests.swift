import CryptoKit
import XCTest
@testable import ClipSyncCore

/// 语法模型：两个下载源的格式、下载后的核对、装没装的判断
final class GrammarModelTests: XCTestCase {
    private var dir: URL!

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("gram-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: dir)
    }

    func testParseGitHub() {
        let json = """
        {"assets":[{"name":"other.gram","size":1},
        {"name":"wanxiang-lts-zh-hans.gram","size":383997996,"digest":"sha256:ab12","updated_at":"2026-12-22T01:02:03Z",
        "browser_download_url":"https://github.com/x/y.gram"}]}
        """
        let r = GrammarModel.parseGitHub(Data(json.utf8))
        XCTAssertEqual(383_997_996, r?.size)
        XCTAssertEqual("ab12", r?.sha256)
        XCTAssertEqual("https://github.com/x/y.gram", r?.url.absoluteString)
        XCTAssertNil(GrammarModel.parseGitHub(Data("{\"assets\":[]}".utf8)))
    }

    func testParseCNB() {
        let sha = String(repeating: "a", count: 64)
        func json(_ algo: String) -> Data {
            Data("""
            {"release":{"assets":[{"name":"wanxiang-lts-zh-hans.gram","path":"/amzxyz/f.gram","size_in_byte":5,
            "hash_algo":"\(algo)","hash_value":"\(sha)","updated_at":"t"}]}}
            """.utf8)
        }
        let r = GrammarModel.parseCNB(json("sha256"))
        XCTAssertEqual("https://cnb.cool/amzxyz/f.gram", r?.url.absoluteString)
        XCTAssertEqual(sha, r?.sha256)
        // 没有能核对的校验值就不下
        XCTAssertNil(GrammarModel.parseCNB(json("md5")))
    }

    func testVerify() throws {
        let good = Data("Rime::Grammar/1.0".utf8) + Data(repeating: 7, count: 3_000_000)
        let url = dir.appendingPathComponent("m")
        try good.write(to: url)
        let sha = SHA256.hash(data: good).map { String(format: "%02x", $0) }.joined()
        XCTAssertTrue(try GrammarModel.verify(url, sha256: sha))
        XCTAssertFalse(try GrammarModel.verify(url, sha256: String(repeating: "0", count: 64)))
        // 下到的是网页之类的，校验值对也不算
        let html = Data("<html>login</html>".utf8)
        try html.write(to: url)
        XCTAssertFalse(try GrammarModel.verify(url, sha256: SHA256.hash(data: html).map { String(format: "%02x", $0) }.joined()))
    }

    func testStampAndDelete() throws {
        XCTAssertEqual("", GrammarModel.stamp(in: dir))
        XCTAssertFalse(GrammarModel.isInstalled(in: dir))
        try Data("Rime::Grammar/1.0".utf8).write(to: GrammarModel.file(in: dir))
        XCTAssertTrue(GrammarModel.isInstalled(in: dir))
        XCTAssertNotEqual("", GrammarModel.stamp(in: dir))
        GrammarModel.delete(in: dir)
        XCTAssertFalse(GrammarModel.isInstalled(in: dir))
    }
}
