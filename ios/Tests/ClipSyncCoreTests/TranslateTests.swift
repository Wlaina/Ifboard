import XCTest
@testable import ClipSyncCore

final class TranslateTests: XCTestCase {
    private func body(_ r: URLRequest) -> String { String(data: r.httpBody ?? Data(), encoding: .utf8) ?? "" }
    private func json(_ r: URLRequest) -> [String: Any] {
        (try? JSONSerialization.jsonObject(with: r.httpBody ?? Data())) as? [String: Any] ?? [:]
    }

    func testShownLanguages() {
        XCTAssertEqual(TranslateLang.shown(saved: nil).count, 9)
        XCTAssertEqual(TranslateLang.shown(saved: "hu,zh-CN,it").map(\.code), ["zh-CN", "hu", "it"])
        XCTAssertEqual(TranslateLang.shown(saved: "zh-CN").count, 9, "只剩一种时用默认的")
        XCTAssertEqual(TranslateLang.shown(saved: TranslateLang.all.map(\.code).joined(separator: ",")).count, TranslateLang.maxShown)
        XCTAssertEqual(Set(TranslateLang.all.map(\.code)).count, TranslateLang.all.count)
    }

    func testFormEscapes() throws {
        let c = try XCTUnwrap(TranslateAPI.google("a+b & 你=1", from: "zh-CN", to: "en"))
        XCTAssertEqual(body(c.request), "q=a%2Bb%20%26%20%E4%BD%A0%3D1")
        XCTAssertEqual(c.request.url?.host, "translate.googleapis.com")
        XCTAssertTrue(c.request.url!.absoluteString.contains("sl=zh-CN&tl=en"))
        let m = try XCTUnwrap(try TranslateAPI.myMemory("1+1", from: "en", to: "hu"))
        XCTAssertTrue(m.request.url!.absoluteString.contains("q=1%2B1"))
    }

    func testParseGoogleMicrosoftYandex() throws {
        let g = try XCTUnwrap(TranslateAPI.google("x", from: "en", to: "zh-CN"))
        XCTAssertEqual(try g.parse(Data(#"[[["你好。","Hello.",null],["再见","Bye",null]],null,"en"]"#.utf8)), "你好。再见")
        XCTAssertThrowsError(try g.parse(Data("<html>".utf8)))
        XCTAssertEqual(try TranslateAPI.microsoftText(Data(#"[{"translations":[{"text":"Hi","to":"en"}]}]"#.utf8)), "Hi")
        let y = try XCTUnwrap(TranslateAPI.yandex("x", from: "zh-TW", to: "ru"))
        XCTAssertTrue(body(y.request).hasPrefix("lang=zh-ru&"))
        XCTAssertEqual(try y.parse(Data(#"{"code":200,"text":["a","b"]}"#.utf8)), "ab")
    }

    func testMyMemoryNeverReturnsItsWarnings() throws {
        let m = try XCTUnwrap(try TranslateAPI.myMemory("hi", from: "en", to: "zh-CN"))
        XCTAssertEqual(try m.parse(Data(#"{"responseData":{"translatedText":"你好"},"responseStatus":200}"#.utf8)), "你好")
        for bad in [
            #"{"responseData":{"translatedText":"MYMEMORY WARNING: YOU USED ALL"},"responseStatus":200}"#,
            #"{"responseData":{"translatedText":"INVALID LANGUAGE"},"responseStatus":"403"}"#,
            #"{"responseData":{"translatedText":"x"},"quotaFinished":true,"responseStatus":200}"#,
        ] {
            XCTAssertThrowsError(try m.parse(Data(bad.utf8)))
        }
        XCTAssertThrowsError(try TranslateAPI.myMemory(String(repeating: "字", count: 200), from: "zh-CN", to: "en"))
    }

    func testDeepLOfficialAndDeepLX() throws {
        let free = try XCTUnwrap(try TranslateAPI.deepl("你", from: "zh-CN", to: "en", key: "k:fx", address: ""))
        XCTAssertEqual(free.request.url?.absoluteString, "https://api-free.deepl.com/v2/translate")
        XCTAssertEqual(json(free.request)["source_lang"] as? String, "ZH")
        XCTAssertEqual(json(free.request)["target_lang"] as? String, "EN-US")
        XCTAssertEqual(try free.parse(Data(#"{"translations":[{"text":"You"}]}"#.utf8)), "You")
        let x = try XCTUnwrap(try TranslateAPI.deepl("你", from: "zh-CN", to: "en", key: "", address: "https://dlx.example.com"))
        XCTAssertEqual(x.request.url?.absoluteString, "https://dlx.example.com/translate")
        XCTAssertNil(x.request.value(forHTTPHeaderField: "Authorization"))
        XCTAssertEqual(try x.parse(Data(#"{"code":200,"data":"You"}"#.utf8)), "You")
        // 名字里带 deepl.com 的别家域名不能当成官方
        let fake = try XCTUnwrap(try TranslateAPI.deepl("你", from: "zh-CN", to: "en", key: "", address: "https://deepl.com.example.org"))
        XCTAssertEqual(fake.request.url?.path, "/translate")
        XCTAssertThrowsError(try TranslateAPI.deepl("你", from: "zh-CN", to: "en", key: "", address: "")) {
            XCTAssertEqual(($0 as? TranslateError)?.needsSetup, true)
        }
    }

    func testBaidu() throws {
        // 百度文档里的例子
        XCTAssertEqual(TranslateAPI.baiduSign(id: "2015063000000001", text: "apple", salt: "1435660288", key: "12345678"),
                       "f89f9594663708c1605f3d736d01d2d4")
        let c = try XCTUnwrap(try TranslateAPI.baidu("apple", from: "en", to: "zh-CN", id: "1", key: "k", salt: "2"))
        XCTAssertEqual(try c.parse(Data(#"{"trans_result":[{"src":"a","dst":"苹果"},{"src":"b","dst":"梨"}]}"#.utf8)), "苹果\n梨")
        XCTAssertThrowsError(try c.parse(Data(#"{"error_code":"54001","error_msg":"Invalid Sign"}"#.utf8))) {
            XCTAssertEqual(($0 as? TranslateError)?.message, "百度翻译的密钥不对")
        }
    }

    func testAiUrl() {
        XCTAssertEqual(AiEndpoint.normalizeUrl(" api.deepseek.com/v1/chat/completions/ "), "https://api.deepseek.com/v1")
        XCTAssertEqual(AiEndpoint.normalizeUrl("192.168.1.5:11434/v1"), "http://192.168.1.5:11434/v1")
        XCTAssertEqual(AiEndpoint.normalizeUrl("localhost:11434/v1/models"), "http://localhost:11434/v1")
        XCTAssertNil(AiEndpoint.normalizeUrl("http://example.com/v1"), "公网地址不能明文发密钥")
        XCTAssertNil(AiEndpoint.normalizeUrl("  "))
        XCTAssertFalse(AiEndpoint.isLanHost("10.example.com"))
        XCTAssertEqual(AiEndpoint.shortName("https://api.moonshot.cn/v1"), "Kimi")
        XCTAssertEqual(AiEndpoint.shortName("https://my.ai/v1"), "my.ai")
    }

    func testAiRequestAndReply() throws {
        let cfg = AiEndpoint.Config(url: "https://api.deepseek.com/v1", model: "m", key: "k")
        let r = try XCTUnwrap(AiEndpoint.chatRequest(cfg, system: "s", user: "u", extras: true))
        XCTAssertEqual(r.url?.absoluteString, "https://api.deepseek.com/v1/chat/completions")
        XCTAssertEqual(r.value(forHTTPHeaderField: "Authorization"), "Bearer k")
        XCTAssertNotNil(json(r)["thinking"])
        XCTAssertNil(json(try XCTUnwrap(AiEndpoint.chatRequest(cfg, system: "s", user: "u", extras: false)))["thinking"])
        let reply = Data(#"{"choices":[{"message":{"content":"<think>嗯\n</think>\n“Hello”"}}]}"#.utf8)
        XCTAssertEqual(AiEndpoint.parseReply(reply), "Hello")
        XCTAssertEqual(AiEndpoint.parseReply(reply, source: "“你好”"), "“Hello”", "原文有引号就留着")
        XCTAssertNil(AiEndpoint.parseReply(Data("{}".utf8)))
        XCTAssertEqual(AiEndpoint.parseModels(Data(#"{"data":[{"id":"models/b"},{"id":"a"},{"id":"a"}]}"#.utf8)), ["a", "b"])
    }
}
