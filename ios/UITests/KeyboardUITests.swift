import XCTest

/// 在模拟器里用真的 Ifboard 键盘打字。键盘先由 ios-ui.yml 写进系统的键盘列表。
final class KeyboardUITests: XCTestCase {
    private let app = XCUIApplication()

    override func setUp() {
        continueAfterFailure = true
    }

    // MARK: 工具

    @discardableResult
    private func open(_ settings: String = "", kind: String = "text") -> XCUIElement {
        app.terminate()
        app.launchEnvironment = ["IFB_TYPING": kind, "IFB_SET": settings]
        app.launch()
        let field = self.field
        XCTAssertTrue(field.waitForExistence(timeout: 30), "输入框没出来")
        if !key("空格").waitForExistence(timeout: 12) {
            field.tap()
            XCTAssertTrue(key("空格").waitForExistence(timeout: 12), "Ifboard 键盘没弹出来")
        }
        usleep(1_200_000)
        return field
    }

    private var field: XCUIElement { app.descendants(matching: .any)["typing"].firstMatch }
    private var text: String { (field.value as? String) ?? "" }

    private func key(_ name: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", name)).firstMatch
    }

    private func tap(_ names: String...) {
        for n in names {
            let k = key(n)
            guard k.exists else { XCTFail("没有这个键：\(n)"); return }
            k.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        }
    }

    private func type(_ s: String) {
        for c in s { tap(c == " " ? "空格" : String(c)) }
    }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func expect(_ want: String, _ note: String, line: UInt = #line) {
        usleep(500_000)
        XCTAssertEqual(text, want, note, line: line)
    }

    // MARK: 用例

    func testDump() {
        app.launchEnvironment = ["IFB_TYPING": "text"]
        app.launch()
        sleep(6)
        field.tap()
        sleep(4)
        shot("dump")
        let a = XCTAttachment(string: app.debugDescription)
        a.name = "tree"
        a.lifetime = .keepAlways
        add(a)
        print(app.debugDescription)
    }

    func testPinyin() {
        open()
        type("nihao")
        usleep(800_000)
        shot("pinyin")
        type(" ")
        expect("你好", "全拼")
    }

    /// 每种字母键盘：键在不在、能不能打出字，并留一张截图
    private func board(_ schema: String, _ keys: [String], want: String, line: UInt = #line) {
        open("ifboard.rime.schema_id=\(schema)")
        shot("\(schema)-空")
        for k in keys { tap(k) }
        usleep(800_000)
        shot("\(schema)-输入中")
        if text != want { tap("空格") }
        expect(want, schema, line: line)
    }

    func testT9() {
        board("t9", ["6，MNO", "4，GHI", "4，GHI", "2，ABC", "6，MNO"], want: "你好")
        // 左列点选音节：94664 → zhong
        tap("9，WXYZ", "4，GHI", "6，MNO", "6，MNO", "4，GHI")
        usleep(600_000)
        tap("zhong")
        usleep(600_000)
        shot("t9-选了音节")
        tap("重输")
        expect("你好", "重输应该清掉编码")
    }

    func testPinyin14() { board("ifb_pinyin_14", ["BN", "UI", "GH", "AS", "OP"], want: "你好") }
    func testPinyin18() { board("ifb_pinyin_18", ["BN", "IO", "H", "A", "IO"], want: "你好") }
    func testZhuyin() { board("bopomofo", ["ㄋ", "ㄧ", "ˇ", "ㄏ", "ㄠ", "ˇ"], want: "你好") }
    func testCangjie() { board("cangjie5", ["日", "月"], want: "明") }
    func testWubi() { board("wubi86", ["w", "q", "v", "b"], want: "你好") }
    func testStroke() { board("stroke", ["横"], want: "一") }
    func testJyutping() { board("jyut6ping3", ["n", "e", "i", "h", "o", "u"], want: "你好") }
    func testMoqi() { board("ifb_moqi_xh", ["n", "i", "h", "c"], want: "你好") }
    func testLuna() { board("luna_pinyin", ["n", "i", "h", "a", "o"], want: "你好") }
}
